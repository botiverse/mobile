package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/*
 * Inline generative UI in a message, Phase 1 (`#wg-mobile-sync:#524`,
 * `docs/contracts/message-gen-ui.md`, botiverse/slock #18954 / #18957 / #18981):
 *
 * - Stored on `messages.action_metadata` with `kind == "message-ui"`, `version == 1`,
 *   `registryVersion == "raft-message-ui@1"`, `source` (<= 32 KiB UTF-8), `sourceHash`
 *   (64 lowercase hex chars), and `snapshot` (`protocolVersion == 2`, `root`).
 * - Unlike `message-card`, `message-ui` never replaces or suppresses the message's text: the
 *   message's Markdown text is always drawn above, and this reader only decides what goes in the
 *   generated view slot under it when `message_gen_ui_v0` is enabled for the active server.
 * - Mobile Phase 1 renders natively in Compose without any WebView or WASM sandbox: the stored
 *   first-frame `snapshot` is treated as untrusted input and validated into a closed, safe tree
 *   ([validateMessageUiSnapshot]) enforcing an explicit HTML/Chart tag allowlist, zero raw HTML
 *   interpretation, strict `https://`-only link validation, and hard traversal bounds on depth,
 *   node count, and total text length.
 */

/** `actionMetadata.kind` of a message with a generated view (`MESSAGE_UI_KIND`; never rename). */
@RaftCoreInternalApi const val MESSAGE_UI_KIND: String = "message-ui"

/** `actionMetadata.version` supported by this reader (`MESSAGE_UI_VERSION`). */
@RaftCoreInternalApi const val MESSAGE_UI_VERSION: Int = 1

/** Host identity in Sprout's Host Manifest (`MESSAGE_UI_HOST_ID`). */
@RaftCoreInternalApi const val MESSAGE_UI_HOST_ID: String = "raft"

/** Component registry version supported by this reader (`MESSAGE_UI_REGISTRY_VERSION`). */
@RaftCoreInternalApi const val MESSAGE_UI_REGISTRY_VERSION: String = "raft-message-ui@1"

/** Sprout `StaticTreeSnapshot` protocol version (`protocolVersion: 2`). */
@RaftCoreInternalApi const val MESSAGE_UI_SNAPSHOT_PROTOCOL_VERSION: Int = 2

/** Maximum `source` size in UTF-8 bytes (`MESSAGE_UI_LIMITS.maxSourceBytes`, 32 KiB). */
@RaftCoreInternalApi const val MESSAGE_UI_MAX_SOURCE_BYTES: Int = 32 * 1024

/** Maximum serialized `snapshot` size in UTF-8 bytes (`MESSAGE_UI_LIMITS.maxSnapshotBytes`, 256 KiB). */
@RaftCoreInternalApi const val MESSAGE_UI_MAX_SNAPSHOT_BYTES: Int = 256 * 1024

/** Hard L5 traversal bound on snapshot element nesting depth (root is depth 0). */
@RaftCoreInternalApi const val MAX_SNAPSHOT_DEPTH: Int = 32

/** Hard L5 traversal bound on total snapshot element nodes visited. */
@RaftCoreInternalApi const val MAX_SNAPSHOT_NODES: Int = 2_000

/** Hard L5 traversal bound on accumulated text characters across the snapshot. */
@RaftCoreInternalApi const val MAX_SNAPSHOT_TEXT_CHARS: Int = 32_768

private const val MAX_SNAPSHOT_RAW_JSON_CHARS: Int = 1024 * 1024
private const val MessageUiMetadataKey: String = "messageUi.json"
private const val MESSAGE_UI_CACHE_SIZE: Int = 64
private val SOURCE_HASH_REGEX = Regex("^[0-9a-f]{64}$")

/** Whether [key] is the projected `Message.metadata` key carrying a `message-ui` payload. */
@RaftCoreInternalApi fun isMessageUiMetadataKey(key: String): Boolean = key == MessageUiMetadataKey

/** Fast O(1) check whether a projected message's [metadata] carries a `message-ui` payload. */
@RaftCoreInternalApi fun hasMessageUiMetadata(metadata: Map<String, String>): Boolean =
    MessageUiMetadataKey in metadata

/**
 * Projects a wire `actionMetadata` with `kind == "message-ui"` onto `Message.metadata` so both
 * live and SQLite-cached messages retain the full generated view envelope (readable or unsupported).
 */
@RaftCoreInternalApi fun WireActionCardMetadata.messageUiMetadata(): Map<String, String> {
    if (kind != MESSAGE_UI_KIND) return emptyMap()
    val raw =
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(MESSAGE_UI_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                source?.let { put("source", it) }
                sourceHash?.let { put("sourceHash", it) }
                registryVersion?.let { put("registryVersion", it) }
                snapshot?.let { put("snapshot", it) }
            },
        )
    return mapOf(MessageUiMetadataKey to raw.toString())
}

/** Stored `snapshot` envelope of a generated view (`MessageUiSnapshot`). */
@RaftCoreInternalApi data class MessageUiSnapshot(
    val protocolVersion: Int,
    val stateSeq: Int,
    val root: JsonElement,
    val messageId: String? = null,
    val sourceHash: String? = null,
)

/** Stored `action_metadata` of a message with a generated view (`MessageUiMetadata`). */
@RaftCoreInternalApi data class MessageUiMetadata(
    val version: Int = MESSAGE_UI_VERSION,
    val source: String,
    val sourceHash: String,
    val registryVersion: String,
    val snapshot: MessageUiSnapshot,
)

/**
 * Result of reading `actionMetadata` for the generated view slot (web `ReadMessageUi`):
 * - [View]: supported version and registry; ready for untrusted-snapshot validation.
 * - [Unsupported]: `kind == "message-ui"`, but newer version, unknown registry, or invalid outer shape.
 */
@RaftCoreInternalApi sealed interface ReadMessageUi {
    data class View(val metadata: MessageUiMetadata) : ReadMessageUi
    data object Unsupported : ReadMessageUi
}

/** Whether [actionMetadata] carries `kind == "message-ui"`, readable or not (web `isMessageUiKind`). */
@RaftCoreInternalApi fun isMessageUiKind(actionMetadata: JsonElement?): Boolean {
    val obj = actionMetadata as? JsonObject ?: return false
    return obj.strictString("kind") == MESSAGE_UI_KIND
}

/**
 * Checks a view's `source` string (`messageUiSourceProblem`): non-blank, no NUL character, and at
 * most [MESSAGE_UI_MAX_SOURCE_BYTES] (32 KiB) of UTF-8. Returns an error message or `null` if valid.
 */
@RaftCoreInternalApi fun messageUiSourceProblem(source: String?): String? {
    if (source == null || source.trim().isEmpty()) {
        return "The view's source is empty; nothing was posted."
    }
    if ('\u0000' in source) {
        return "The view's source holds a NUL character, so it is not a text file; nothing was posted."
    }
    val bytes = source.encodeToByteArray().size
    if (bytes > MESSAGE_UI_MAX_SOURCE_BYTES) {
        return "The view's source is $bytes bytes; the limit is $MESSAGE_UI_MAX_SOURCE_BYTES (32 KiB)."
    }
    return null
}

/**
 * Reads `actionMetadata` as a generated view (web `readMessageUi`):
 * - Returns `null` when `kind != "message-ui"` (not a generated view).
 * - Returns [ReadMessageUi.Unsupported] when `kind == "message-ui"` but `version != 1`,
 *   `registryVersion != "raft-message-ui@1"`, `source` is missing/empty/NUL/> 32 KiB UTF-8,
 *   `sourceHash` is not 64 lowercase hex chars, or `snapshot` is missing / `protocolVersion != 2` /
 *   missing `root`.
 * - Returns [ReadMessageUi.View] when the outer contract matches; `snapshot.root` is still
 *   untrusted and MUST pass [validateMessageUiSnapshot] before rendering.
 */
@RaftCoreInternalApi fun readMessageUi(actionMetadata: JsonElement?): ReadMessageUi? {
    if (!isMessageUiKind(actionMetadata)) return null
    val obj = actionMetadata as JsonObject
    val version = obj.strictInt("version")
    if (version != MESSAGE_UI_VERSION) return ReadMessageUi.Unsupported
    val registryVersion = obj.strictString("registryVersion")
    if (registryVersion != MESSAGE_UI_REGISTRY_VERSION) return ReadMessageUi.Unsupported
    val source = obj.strictString("source")
    if (source == null || messageUiSourceProblem(source) != null) return ReadMessageUi.Unsupported
    val sourceHash = obj.strictString("sourceHash")
    if (sourceHash == null || !SOURCE_HASH_REGEX.matches(sourceHash)) return ReadMessageUi.Unsupported
    val snapshotObj = obj["snapshot"] as? JsonObject ?: return ReadMessageUi.Unsupported
    val protocolVersion = snapshotObj.strictInt("protocolVersion")
    if (protocolVersion != MESSAGE_UI_SNAPSHOT_PROTOCOL_VERSION) return ReadMessageUi.Unsupported
    val root = snapshotObj["root"]
    if (root == null || root is JsonNull) return ReadMessageUi.Unsupported
    val stateSeq = snapshotObj.strictInt("stateSeq") ?: 0
    return ReadMessageUi.View(
        MessageUiMetadata(
            version = version,
            source = source,
            sourceHash = sourceHash,
            registryVersion = registryVersion,
            snapshot =
                MessageUiSnapshot(
                    protocolVersion = protocolVersion,
                    stateSeq = stateSeq,
                    root = root,
                    messageId = snapshotObj.strictString("messageId"),
                    sourceHash = snapshotObj.strictString("sourceHash"),
                ),
        ),
    )
}

/** Reads [ReadMessageUi] from a projected message's [metadata]; `null` when not `message-ui`. */
@RaftCoreInternalApi fun readMessageUiFromMetadata(metadata: Map<String, String>): ReadMessageUi? =
    readCachedMessageUi(metadata)?.read

/** Combined outer contract read + L5 untrusted-snapshot validation for a projected message. */
@RaftCoreInternalApi sealed interface ResolvedMessageUi {
    data class Ready(
        val metadata: MessageUiMetadata,
        val tree: ValidatedMessageUiTree,
    ) : ResolvedMessageUi

    data object Unsupported : ResolvedMessageUi
    data object Failed : ResolvedMessageUi
}

private data class CachedMessageUiEntry(
    val read: ReadMessageUi,
    val resolved: ResolvedMessageUi,
)

private val messageUiCache = atomic(LinkedHashMap<String, CachedMessageUiEntry>())

private fun readCachedMessageUi(metadata: Map<String, String>): CachedMessageUiEntry? {
    val raw = metadata[MessageUiMetadataKey] ?: return null
    if (raw.length > MAX_SNAPSHOT_RAW_JSON_CHARS) {
        return CachedMessageUiEntry(
            read = ReadMessageUi.Unsupported,
            resolved = ResolvedMessageUi.Failed,
        )
    }
    val current = messageUiCache.value
    current[raw]?.let { return it }
    val element = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
    val read = readMessageUi(element) ?: return null
    val resolved =
        when (read) {
            ReadMessageUi.Unsupported -> ResolvedMessageUi.Unsupported
            is ReadMessageUi.View ->
                when (val validated = validateMessageUiSnapshot(read.metadata.snapshot)) {
                    is ValidatedMessageUiSnapshot.Ok -> ResolvedMessageUi.Ready(read.metadata, validated.tree)
                    ValidatedMessageUiSnapshot.Failed -> ResolvedMessageUi.Failed
                }
        }
    val entry = CachedMessageUiEntry(read = read, resolved = resolved)
    messageUiCache.update { existing ->
        LinkedHashMap(existing).apply {
            put(raw, entry)
            while (size > MESSAGE_UI_CACHE_SIZE) remove(keys.first())
        }
    }
    return entry
}

/**
 * Resolves and L5-validates the generated view carried on a projected message's [metadata].
 * Cached by serialized JSON so scrolling or recomposing a timeline never re-parses the tree.
 */
@RaftCoreInternalApi fun resolveMessageUiFromMetadata(metadata: Map<String, String>): ResolvedMessageUi? =
    readCachedMessageUi(metadata)?.resolved

// ============================================================================
// L5 Untrusted Snapshot Security Defenses (Rules A, B, C, D)
// ============================================================================

/**
 * Explicit allowlist of safe structural, typographic, list, table, and static-control HTML tags
 * (Rule A). Disallowed tags (`script`, `style`, `iframe`, `object`, `embed`, `svg`, `img`, `form`,
 * unknown custom components, etc.) have no entry here and are silently skipped.
 */
@RaftCoreInternalApi enum class MessageUiHtmlTag(val wire: String) {
    Div("div"),
    Section("section"),
    Article("article"),
    Header("header"),
    Footer("footer"),
    Nav("nav"),
    Main("main"),
    Aside("aside"),
    Details("details"),
    Summary("summary"),
    Fieldset("fieldset"),
    Legend("legend"),
    P("p"),
    Blockquote("blockquote"),
    Pre("pre"),
    Hr("hr"),
    Br("br"),
    H1("h1"),
    H2("h2"),
    H3("h3"),
    H4("h4"),
    H5("h5"),
    H6("h6"),
    Ul("ul"),
    Ol("ol"),
    Li("li"),
    Dl("dl"),
    Dt("dt"),
    Dd("dd"),
    Table("table"),
    Caption("caption"),
    Thead("thead"),
    Tbody("tbody"),
    Tfoot("tfoot"),
    Tr("tr"),
    Th("th"),
    Td("td"),
    Span("span"),
    Strong("strong"),
    B("b"),
    Em("em"),
    I("i"),
    U("u"),
    S("s"),
    Del("del"),
    Code("code"),
    Small("small"),
    Sub("sub"),
    Sup("sup"),
    Kbd("kbd"),
    Mark("mark"),
    Abbr("abbr"),
    Time("time"),
    A("a"),
    Label("label"),
    Output("output"),
    Button("button"),
    Input("input"),
    Select("select"),
    Option("option"),
    Textarea("textarea"),
    Progress("progress"),
    Meter("meter"),
    ;

    val isInline: Boolean
        get() =
            when (this) {
                Span, Strong, B, Em, I, U, S, Del, Code, Small, Sub, Sup, Kbd, Mark, Abbr, Time, A, Label, Output, Br -> true
                else -> false
            }

    companion object {
        private val byWire: Map<String, MessageUiHtmlTag> = entries.associateBy(MessageUiHtmlTag::wire)

        fun fromWire(tag: String): MessageUiHtmlTag? = byWire[tag]
    }
}

private const val HOST_CHART_TAG: String = "Chart"

@RaftCoreInternalApi enum class MessageUiLayoutDisplay {
    Default,
    Flex,
    Grid,
    None,
}

@RaftCoreInternalApi enum class MessageUiFlexDirection {
    Row,
    Column,
}

@RaftCoreInternalApi enum class MessageUiTextAlign {
    Start,
    Center,
    End,
}

/** Bounded, sanitized layout hints extracted from `props.style` without trusting arbitrary CSS. */
@RaftCoreInternalApi data class MessageUiSafeStyle(
    val display: MessageUiLayoutDisplay = MessageUiLayoutDisplay.Default,
    val flexDirection: MessageUiFlexDirection? = null,
    val flexWrap: Boolean = false,
    val gapDp: Float? = null,
    val paddingDp: Float? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val monospace: Boolean = false,
    val textAlign: MessageUiTextAlign? = null,
) {
    companion object {
        val Empty = MessageUiSafeStyle()
    }
}

/** First-frame static control attributes for `button`, `input`, `select`, `option`, `textarea`, `progress`, `meter`. */
@RaftCoreInternalApi data class MessageUiControlProps(
    val inputType: String? = null,
    val value: String? = null,
    val placeholder: String? = null,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val disabled: Boolean = false,
    val progressFraction: Float? = null,
)

/** Closed, L5-validated UI node tree — contains zero raw JSON, zero raw HTML, and only validated `https://` links. */
@RaftCoreInternalApi sealed interface ValidatedMessageUiNode {
    data class Text(val text: String) : ValidatedMessageUiNode

    data class Element(
        val tag: MessageUiHtmlTag,
        val style: MessageUiSafeStyle = MessageUiSafeStyle.Empty,
        val safeHttpsHref: String? = null,
        val controlProps: MessageUiControlProps? = null,
        val children: List<ValidatedMessageUiNode> = emptyList(),
    ) : ValidatedMessageUiNode

    data class Chart(
        val chart: MessageUiChartRead,
    ) : ValidatedMessageUiNode
}

@RaftCoreInternalApi data class ValidatedMessageUiTree(
    val root: ValidatedMessageUiNode?,
    val hasInteractiveEvents: Boolean,
)

@RaftCoreInternalApi sealed interface ValidatedMessageUiSnapshot {
    data class Ok(val tree: ValidatedMessageUiTree) : ValidatedMessageUiSnapshot
    data object Failed : ValidatedMessageUiSnapshot
}

/**
 * Validates a URL for `<a href="...">` inside a generated view (Rule C + web `messageUiLinkHref`):
 * - Trims leading/trailing whitespace.
 * - Rejects empty strings, control characters, internal whitespace, backslashes in authority, and
 *   userinfo credentials (`user:pw@`).
 * - Requires exact `https://` scheme with a non-empty valid host (rejects `http://`, `javascript:`,
 *   `data:`, `vbscript:`, `file:`, `intent:`, `raft:`, protocol-relative `//`, and relative paths).
 */
@RaftCoreInternalApi fun messageUiLinkHref(raw: String?): String? {
    val trimmed = raw?.trim() ?: return null
    if (trimmed.isEmpty() || trimmed.length > 2048) return null
    if (trimmed.any { ch -> ch.code <= 0x1F || ch.code == 0x7F || ch.isWhitespace() }) return null
    if (!trimmed.startsWith("https://", ignoreCase = true)) return null
    val afterScheme = trimmed.substring("https://".length)
    val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
    val authority = afterScheme.substring(0, authorityEnd)
    if (authority.isEmpty()) return null
    // Reject credentials (`https://user:pw@example.com/`) and authority backslash confusion.
    if ('@' in authority || '\\' in authority) return null
    if (!isValidHttpsAuthorityHostAndPort(authority)) return null
    return "https://$afterScheme"
}

private fun isValidHttpsAuthorityHostAndPort(authority: String): Boolean {
    val host: String
    val portText: String?
    if (authority.startsWith("[")) {
        val closeBracket = authority.indexOf(']')
        if (closeBracket <= 1) return false
        host = authority.substring(1, closeBracket)
        if (!host.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) return false
        val rest = authority.substring(closeBracket + 1)
        portText =
            when {
                rest.isEmpty() -> null
                rest.startsWith(":") -> rest.substring(1)
                else -> return false
            }
    } else {
        val colon = authority.indexOf(':')
        if (colon >= 0) {
            if (authority.indexOf(':', colon + 1) >= 0) return false
            host = authority.substring(0, colon)
            portText = authority.substring(colon + 1)
        } else {
            host = authority
            portText = null
        }
        if (host.isEmpty() || host.startsWith('.') || host.startsWith('-') || host.endsWith('-')) return false
        if (".." in host) return false
        if (!host.all { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '.' || ch.code > 0x7F }) return false
    }
    if (portText != null) {
        if (portText.isEmpty() || portText.length > 5 || !portText.all(Char::isDigit)) return false
        val port = portText.toIntOrNull() ?: return false
        if (port !in 1..65535) return false
    }
    return true
}

/**
 * Addresses of every `<a>` in a stored snapshot in tree order (`""` when missing or non-`https`),
 * never descending under a host component such as `<Chart>` (web `snapshotLinks` parity).
 */
@RaftCoreInternalApi fun snapshotLinks(root: JsonElement?): List<String> {
    val rootObj = root as? JsonObject ?: return emptyList()
    val links = mutableListOf<String>()
    fun visit(node: JsonObject, depth: Int) {
        if (depth > 64) return
        val tag = node.strictString("tag") ?: return
        if (tag.isEmpty() || tag[0] in 'A'..'Z') return
        if (tag == "a") {
            val href = (node["props"] as? JsonObject)?.strictString("href")
            links += messageUiLinkHref(href).orEmpty()
        }
        val children = node["children"] as? JsonArray ?: return
        for (child in children) {
            if (child is JsonObject) visit(child, depth + 1)
        }
    }
    visit(rootObj, 0)
    return links
}

private class SnapshotBoundsExceededException : RuntimeException()

/**
 * Validates untrusted [snapshot] against all 4 L5 defenses:
 * - Rule A: strict allowlist ([MessageUiHtmlTag] + `Chart`); unknown/disallowed tags are skipped.
 * - Rule B: zero raw HTML (`dangerouslySetInnerHTML` / `innerHTML` ignored; text children stay literals).
 * - Rule C: `<a href>` validated via [messageUiLinkHref] (`https://` only, no credentials/whitespace).
 * - Rule D: hard traversal limits ([MAX_SNAPSHOT_DEPTH] = 32, [MAX_SNAPSHOT_NODES] = 2000,
 *   [MAX_SNAPSHOT_TEXT_CHARS] = 32768); malformed structure or exceeded bounds degrade to [ValidatedMessageUiSnapshot.Failed].
 */
@RaftCoreInternalApi fun validateMessageUiSnapshot(snapshot: MessageUiSnapshot): ValidatedMessageUiSnapshot {
    if (snapshot.protocolVersion != MESSAGE_UI_SNAPSHOT_PROTOCOL_VERSION) {
        return ValidatedMessageUiSnapshot.Failed
    }
    val rootObj = snapshot.root as? JsonObject ?: return ValidatedMessageUiSnapshot.Failed
    var nodeCount = 0
    var textChars = 0
    var hasInteractiveEvents = false

    fun chargeText(length: Int) {
        if (length <= 0) return
        textChars += length
        if (textChars > MAX_SNAPSHOT_TEXT_CHARS) throw SnapshotBoundsExceededException()
    }

    fun inspectSkippedSubtreeBounds(obj: JsonObject, depth: Int) {
        if (depth > MAX_SNAPSHOT_DEPTH) throw SnapshotBoundsExceededException()
        nodeCount += 1
        if (nodeCount > MAX_SNAPSHOT_NODES) throw SnapshotBoundsExceededException()
        val childrenField = obj["children"]
        if (childrenField != null && childrenField !is JsonNull) {
            val arr = childrenField as? JsonArray ?: throw SnapshotBoundsExceededException()
            if (arr.size > MAX_SNAPSHOT_NODES * 2) throw SnapshotBoundsExceededException()
            for (child in arr) {
                when (child) {
                    is JsonObject -> inspectSkippedSubtreeBounds(child, depth + 1)
                    is JsonPrimitive -> {
                        if (child.isString) {
                            chargeText(child.content.length)
                        } else if (child !is JsonNull && child.booleanOrNull == null) {
                            val num = child.content.toDoubleOrNull()
                            if (num == null || !num.isFinite()) throw SnapshotBoundsExceededException()
                            chargeText(child.content.length)
                        }
                    }
                    else -> throw SnapshotBoundsExceededException()
                }
            }
        }
    }

    fun visitElement(obj: JsonObject, depth: Int): ValidatedMessageUiNode? {
        if (depth > MAX_SNAPSHOT_DEPTH) throw SnapshotBoundsExceededException()
        nodeCount += 1
        if (nodeCount > MAX_SNAPSHOT_NODES) throw SnapshotBoundsExceededException()

        val tag = obj.strictString("tag")?.takeIf { it.isNotEmpty() } ?: throw SnapshotBoundsExceededException()

        val propsField = obj["props"]
        val props: JsonObject? =
            when {
                propsField == null || propsField is JsonNull -> null
                propsField is JsonObject -> propsField
                else -> throw SnapshotBoundsExceededException()
            }

        val eventsField = obj["events"]
        val events: JsonObject? =
            when {
                eventsField == null || eventsField is JsonNull -> null
                eventsField is JsonObject -> eventsField
                else -> throw SnapshotBoundsExceededException()
            }

        val slotsField = obj["slots"]
        if (slotsField != null && slotsField !is JsonNull && slotsField !is JsonObject) {
            throw SnapshotBoundsExceededException()
        }

        val childrenField = obj["children"]
        val rawChildren: JsonArray? =
            when {
                childrenField == null || childrenField is JsonNull -> null
                childrenField is JsonArray -> {
                    if (childrenField.size > MAX_SNAPSHOT_NODES * 2) throw SnapshotBoundsExceededException()
                    childrenField
                }
                else -> throw SnapshotBoundsExceededException()
            }

        // Host component allowlist: only `Chart` in Phase 1 (`MESSAGE_UI_COMPONENT_POLICY`).
        if (tag == HOST_CHART_TAG) {
            // `Chart` draws its own marks and never renders children; still bound any stray children.
            rawChildren?.forEach { child ->
                when (child) {
                    is JsonObject -> inspectSkippedSubtreeBounds(child, depth + 1)
                    is JsonPrimitive -> if (child.isString) chargeText(child.content.length)
                    else -> throw SnapshotBoundsExceededException()
                }
            }
            return ValidatedMessageUiNode.Chart(readChartProps(props))
        }

        // Rule A: Strict HTML tag allowlist. Unknown/disallowed tags are silently skipped
        // (while still charging node/depth/text bounds so skipped subtrees cannot evade limits).
        val htmlTag = MessageUiHtmlTag.fromWire(tag)
        if (htmlTag == null) {
            rawChildren?.forEach { child ->
                when (child) {
                    is JsonObject -> inspectSkippedSubtreeBounds(child, depth + 1)
                    is JsonPrimitive -> {
                        if (child.isString) {
                            chargeText(child.content.length)
                        } else if (child !is JsonNull && child.booleanOrNull == null) {
                            val num = child.content.toDoubleOrNull()
                            if (num == null || !num.isFinite()) throw SnapshotBoundsExceededException()
                            chargeText(child.content.length)
                        }
                    }
                    else -> throw SnapshotBoundsExceededException()
                }
            }
            return null
        }

        if (events != null && events.any { (k, v) -> k.isNotBlank() && v !is JsonNull }) {
            hasInteractiveEvents = true
        }

        // Rule B: Explicitly ignore `dangerouslySetInnerHTML`, `innerHTML`, `outerHTML` — only
        // extract bounded layout hints and static control attributes.
        val safeStyle = extractSafeStyle(props?.get("style") as? JsonObject)
        val safeHttpsHref =
            if (htmlTag == MessageUiHtmlTag.A) {
                messageUiLinkHref(props?.strictString("href"))
            } else {
                null
            }
        val controlProps = extractControlProps(htmlTag, props, ::chargeText)

        val validatedChildren =
            if (rawChildren.isNullOrEmpty()) {
                emptyList()
            } else {
                buildList(rawChildren.size) {
                    for (child in rawChildren) {
                        when (child) {
                            is JsonNull -> Unit
                            is JsonPrimitive -> {
                                if (child.isString) {
                                    val text = child.content
                                    chargeText(text.length)
                                    if (text.isNotEmpty()) add(ValidatedMessageUiNode.Text(text))
                                } else if (child.booleanOrNull != null) {
                                    // JSX boolean children (`false` / `true`) render nothing.
                                } else {
                                    val num = child.content.toDoubleOrNull()
                                    if (num == null || !num.isFinite()) throw SnapshotBoundsExceededException()
                                    val text = child.content
                                    chargeText(text.length)
                                    add(ValidatedMessageUiNode.Text(text))
                                }
                            }
                            is JsonObject -> {
                                visitElement(child, depth + 1)?.let(::add)
                            }
                            else -> throw SnapshotBoundsExceededException()
                        }
                    }
                }
            }

        return ValidatedMessageUiNode.Element(
            tag = htmlTag,
            style = safeStyle,
            safeHttpsHref = safeHttpsHref,
            controlProps = controlProps,
            children = validatedChildren,
        )
    }

    return try {
        val rootNode = visitElement(rootObj, depth = 0)
        ValidatedMessageUiSnapshot.Ok(
            ValidatedMessageUiTree(
                root = rootNode,
                hasInteractiveEvents = hasInteractiveEvents,
            ),
        )
    } catch (_: SnapshotBoundsExceededException) {
        ValidatedMessageUiSnapshot.Failed
    }
}

private fun extractSafeStyle(styleObj: JsonObject?): MessageUiSafeStyle {
    if (styleObj == null || styleObj.isEmpty()) return MessageUiSafeStyle.Empty
    val display =
        when (styleObj.strictString("display")?.trim()?.lowercase()) {
            "none" -> MessageUiLayoutDisplay.None
            "flex", "inline-flex" -> MessageUiLayoutDisplay.Flex
            "grid", "inline-grid" -> MessageUiLayoutDisplay.Grid
            else -> MessageUiLayoutDisplay.Default
        }
    val flexDirection =
        when (styleObj.strictString("flexDirection")?.trim()?.lowercase()) {
            "row", "row-reverse" -> MessageUiFlexDirection.Row
            "column", "column-reverse" -> MessageUiFlexDirection.Column
            else -> null
        }
    val flexWrap =
        when (styleObj.strictString("flexWrap")?.trim()?.lowercase()) {
            "wrap", "wrap-reverse" -> true
            else -> false
        }
    val gapDp =
        (parseCssPx(styleObj["gap"]) ?: parseCssPx(styleObj["columnGap"]) ?: parseCssPx(styleObj["rowGap"]))
            ?.coerceIn(0f, 32f)
    val paddingDp = parseCssPx(styleObj["padding"])?.coerceIn(0f, 24f)
    val fontWeightRaw = styleObj["fontWeight"]
    val bold =
        when (val fw = (fontWeightRaw as? JsonPrimitive)?.content?.trim()?.lowercase()) {
            "bold", "semibold", "bolder", "600", "700", "800", "900" -> true
            else -> fw?.toIntOrNull()?.let { it >= 600 } == true
        }
    val italic = styleObj.strictString("fontStyle")?.trim()?.equals("italic", ignoreCase = true) == true
    val monospace = styleObj.strictString("fontFamily")?.contains("mono", ignoreCase = true) == true
    val textAlign =
        when (styleObj.strictString("textAlign")?.trim()?.lowercase()) {
            "center" -> MessageUiTextAlign.Center
            "right", "end" -> MessageUiTextAlign.End
            "left", "start" -> MessageUiTextAlign.Start
            else -> null
        }
    return MessageUiSafeStyle(
        display = display,
        flexDirection = flexDirection,
        flexWrap = flexWrap,
        gapDp = gapDp,
        paddingDp = paddingDp,
        bold = bold,
        italic = italic,
        monospace = monospace,
        textAlign = textAlign,
    )
}

private fun parseCssPx(value: JsonElement?): Float? {
    val prim = value as? JsonPrimitive ?: return null
    if (!prim.isString) {
        if (prim.booleanOrNull != null) return null
        return prim.content.toFloatOrNull()?.takeIf { it.isFinite() }
    }
    val text = prim.content.trim().lowercase()
    return when {
        text.endsWith("px") -> text.removeSuffix("px").trim().toFloatOrNull()?.takeIf { it.isFinite() }
        text.endsWith("rem") -> text.removeSuffix("rem").trim().toFloatOrNull()?.takeIf { it.isFinite() }?.times(16f)
        else -> text.toFloatOrNull()?.takeIf { it.isFinite() }
    }
}

private fun extractControlProps(
    tag: MessageUiHtmlTag,
    props: JsonObject?,
    chargeText: (Int) -> Unit,
): MessageUiControlProps? {
    if (
        tag != MessageUiHtmlTag.Button &&
            tag != MessageUiHtmlTag.Input &&
            tag != MessageUiHtmlTag.Select &&
            tag != MessageUiHtmlTag.Option &&
            tag != MessageUiHtmlTag.Textarea &&
            tag != MessageUiHtmlTag.Progress &&
            tag != MessageUiHtmlTag.Meter
    ) {
        return null
    }
    if (props == null) return MessageUiControlProps()
    val inputType = props.strictString("type")?.trim()?.lowercase()
    val rawValue = props.scalarText("value") ?: props.scalarText("defaultValue")
    val value =
        when {
            rawValue == null -> null
            inputType == "password" && rawValue.isNotEmpty() -> "•".repeat(rawValue.length.coerceAtMost(12))
            else -> rawValue
        }
    value?.let { chargeText(it.length) }
    val placeholder = props.strictString("placeholder")
    placeholder?.let { chargeText(it.length) }
    val checked = props.strictBoolean("checked") ?: props.strictBoolean("defaultChecked") ?: false
    val selected = props.strictBoolean("selected") ?: false
    val disabled = props.strictBoolean("disabled") ?: false
    val progressFraction =
        if (tag == MessageUiHtmlTag.Progress || tag == MessageUiHtmlTag.Meter || inputType == "range") {
            val numVal = props.finiteNumber("value") ?: props.finiteNumber("defaultValue")
            val min = props.finiteNumber("min") ?: 0.0
            val max = props.finiteNumber("max") ?: if (tag == MessageUiHtmlTag.Progress || tag == MessageUiHtmlTag.Meter) 1.0 else 100.0
            if (numVal != null && max > min) {
                ((numVal - min) / (max - min)).toFloat().coerceIn(0f, 1f)
            } else {
                null
            }
        } else {
            null
        }
    return MessageUiControlProps(
        inputType = inputType,
        value = value,
        placeholder = placeholder,
        checked = checked,
        selected = selected,
        disabled = disabled,
        progressFraction = progressFraction,
    )
}

// ============================================================================
// `<Chart>` Contract (`packages/web/src/components/message/messageUi/chartContract.ts`)
// ============================================================================

@RaftCoreInternalApi const val CHART_MAX_ROWS: Int = 500
@RaftCoreInternalApi const val CHART_MAX_SERIES: Int = 6
@RaftCoreInternalApi const val CHART_MIN_HEIGHT: Int = 120
@RaftCoreInternalApi const val CHART_MAX_HEIGHT: Int = 360
@RaftCoreInternalApi const val CHART_DEFAULT_HEIGHT: Int = 220
@RaftCoreInternalApi const val CHART_MAX_LABEL_LENGTH: Int = 120

@RaftCoreInternalApi val CHART_SIGNATURE: String =
    listOf(
        """type: "line" | "bar" | "area"""",
        "data: Array<Record<string, string | number>> (at most $CHART_MAX_ROWS rows)",
        "x: string (the key of each row's label)",
        "y: string | string[] (1 to $CHART_MAX_SERIES keys of numeric values, one series each)",
        "title?: string",
        "height?: number ($CHART_MIN_HEIGHT to $CHART_MAX_HEIGHT, default $CHART_DEFAULT_HEIGHT)",
        "stacked?: boolean (bar and area; values must not be negative)",
        "yLabel?: string",
        """format?: "number" | "percent" | "compact" (percent: 42 reads 42%)""",
    ).joinToString(", ")

@RaftCoreInternalApi enum class MessageUiChartType(val wire: String) {
    Line("line"),
    Bar("bar"),
    Area("area"),
    ;

    companion object {
        fun fromWire(value: String?): MessageUiChartType? = entries.firstOrNull { it.wire == value }
    }
}

@RaftCoreInternalApi enum class MessageUiChartFormat(val wire: String) {
    Number("number"),
    Percent("percent"),
    Compact("compact"),
    ;

    companion object {
        fun fromWire(value: String?): MessageUiChartFormat =
            entries.firstOrNull { it.wire == value } ?: Number
    }
}

@RaftCoreInternalApi data class MessageUiChartSeries(
    val key: String,
    val values: List<Double?>,
)

@RaftCoreInternalApi data class MessageUiChartSpec(
    val type: MessageUiChartType,
    val labels: List<String>,
    val series: List<MessageUiChartSeries>,
    val title: String?,
    val yLabel: String?,
    val height: Int,
    val stacked: Boolean,
    val format: MessageUiChartFormat,
    val totalRows: Int,
)

@RaftCoreInternalApi sealed interface MessageUiChartRead {
    data class Valid(val spec: MessageUiChartSpec) : MessageUiChartRead
    data class Invalid(val reason: String) : MessageUiChartRead
}

/**
 * Validates `<Chart>` props into [MessageUiChartSpec], or returns an English diagnostic sentence
 * explaining why the chart cannot be drawn (1:1 port of web `readChartProps` in `chartContract.ts`).
 */
@RaftCoreInternalApi fun readChartProps(props: JsonElement?): MessageUiChartRead {
    val obj = props as? JsonObject ?: return MessageUiChartRead.Invalid("no props")
    val type = MessageUiChartType.fromWire(obj.strictString("type"))
        ?: return MessageUiChartRead.Invalid("""type must be "line", "bar" or "area"""")
    val dataArray = obj["data"] as? JsonArray
    if (dataArray == null || dataArray.isEmpty()) {
        return MessageUiChartRead.Invalid("data must be a list of rows with at least one row")
    }
    val totalRows = dataArray.size
    val sliced = dataArray.take(CHART_MAX_ROWS)
    val rows = ArrayList<JsonObject>(sliced.size)
    for (entry in sliced) {
        val rowObj = entry as? JsonObject ?: return MessageUiChartRead.Invalid("every row of data must be an object")
        rows += rowObj
    }
    val x = obj.strictString("x")?.takeIf { it.isNotEmpty() }
        ?: return MessageUiChartRead.Invalid("x must be the key of each row's label")
    val yElement = obj["y"]
    val keys: List<String> =
        when (yElement) {
            is JsonPrimitive ->
                if (yElement.isString && yElement.content.isNotEmpty()) {
                    listOf(yElement.content)
                } else {
                    return MessageUiChartRead.Invalid("y must be a key, or a list of keys, of numeric values")
                }
            is JsonArray -> {
                if (yElement.isEmpty()) {
                    return MessageUiChartRead.Invalid("y must be a key, or a list of keys, of numeric values")
                }
                yElement.map { item ->
                    val prim = item as? JsonPrimitive
                    if (prim == null || !prim.isString || prim.content.isEmpty()) {
                        return MessageUiChartRead.Invalid("y must be a key, or a list of keys, of numeric values")
                    }
                    prim.content
                }
            }
            else -> return MessageUiChartRead.Invalid("y must be a key, or a list of keys, of numeric values")
        }
    if (keys.size > CHART_MAX_SERIES) {
        return MessageUiChartRead.Invalid("y takes at most $CHART_MAX_SERIES series")
    }
    if (keys.toSet().size != keys.size) {
        return MessageUiChartRead.Invalid("y names a key twice")
    }

    val series =
        keys.map { rawKey ->
            MessageUiChartSeries(
                key = rawKey.take(CHART_MAX_LABEL_LENGTH),
                values = rows.map { row -> if (rawKey in row) chartNumberOf(row[rawKey]) else null },
            )
        }
    val emptySeries = series.firstOrNull { one -> one.values.all { it == null } }
    if (emptySeries != null) {
        return MessageUiChartRead.Invalid("""no row has a number under "${emptySeries.key}"""")
    }

    val stacked = obj.strictBoolean("stacked") == true && type != MessageUiChartType.Line && series.size > 1
    if (stacked && series.any { one -> one.values.any { value -> value != null && value < 0.0 } }) {
        return MessageUiChartRead.Invalid("a stacked chart takes no negative values")
    }

    val height =
        obj.finiteNumber("height")
            ?.roundToInt()
            ?.coerceIn(CHART_MIN_HEIGHT, CHART_MAX_HEIGHT)
            ?: CHART_DEFAULT_HEIGHT
    val format = MessageUiChartFormat.fromWire(obj.strictString("format"))
    val labels =
        rows.map { row ->
            val raw = row[x]
            val text =
                when (raw) {
                    is JsonPrimitive ->
                        when {
                            raw.isString -> raw.content
                            raw.booleanOrNull == null && raw.content.toDoubleOrNull()?.isFinite() == true -> raw.content
                            else -> ""
                        }
                    else -> ""
                }
            text.take(CHART_MAX_LABEL_LENGTH)
        }
    return MessageUiChartRead.Valid(
        MessageUiChartSpec(
            type = type,
            labels = labels,
            series = series,
            title = chartCleanLabel(obj["title"]),
            yLabel = chartCleanLabel(obj["yLabel"]),
            height = height,
            stacked = stacked,
            format = format,
            totalRows = totalRows,
        ),
    )
}

/** Round axis values covering [min] to [max], about [count] of them (1:1 port of web `chartTicks`). */
@RaftCoreInternalApi fun chartTicks(min: Double, max: Double, count: Int = 4): List<Double> {
    if (!(max > min)) return listOf(min)
    val raw = (max - min) / count.coerceAtLeast(1)
    val magnitude = 10.0.pow(floor(log10(raw)))
    val step =
        listOf(1.0, 2.0, 2.5, 5.0, 10.0)
            .map { factor -> factor * magnitude }
            .firstOrNull { candidate -> candidate >= raw }
            ?: raw
    val first = floor(min / step) * step
    val ticks = ArrayList<Double>(12)
    var tick = first
    val limit = max + step - step * 1e-9
    while (tick < limit && ticks.size < 12) {
        ticks += roundToPrecision12(tick)
        tick += step
    }
    return ticks
}

/** Value axis domain (`ticks`, `low`, `high`) matching web `MessageUiChart.tsx` `valueDomain`. */
@RaftCoreInternalApi data class MessageUiChartDomain(
    val ticks: List<Double>,
    val low: Double,
    val high: Double,
)

@RaftCoreInternalApi fun messageUiChartDomain(spec: MessageUiChartSpec): MessageUiChartDomain {
    val values = ArrayList<Double>()
    if (spec.stacked) {
        for (row in spec.labels.indices) {
            values += spec.series.sumOf { one -> one.values[row] ?: 0.0 }
        }
    } else {
        for (one in spec.series) {
            for (value in one.values) {
                if (value != null) values += value
            }
        }
    }
    var low = values.minOrNull() ?: 0.0
    var high = values.maxOrNull() ?: 1.0
    if (spec.type != MessageUiChartType.Line || (low >= 0.0 && low < high * 0.6) || (high <= 0.0 && high > low * 0.6)) {
        low = minOf(0.0, low)
        high = maxOf(0.0, high)
    }
    if (low == high) {
        when {
            low == 0.0 -> high = 1.0
            low > 0.0 -> low = 0.0
            else -> high = 0.0
        }
    }
    val ticks = chartTicks(low, high)
    return MessageUiChartDomain(
        ticks = ticks,
        low = minOf(low, ticks.first()),
        high = maxOf(high, ticks.last()),
    )
}

private fun roundToPrecision12(value: Double): Double {
    if (!value.isFinite() || abs(value) < 1e-12) return 0.0
    val scalePower = 11.0 - floor(log10(abs(value)))
    return if (scalePower in -15.0..15.0) {
        val factor = 10.0.pow(scalePower)
        (value * factor).roundToLong() / factor
    } else {
        value
    }
}

private fun chartCleanLabel(value: JsonElement?): String? {
    val prim = value as? JsonPrimitive ?: return null
    if (!prim.isString) return null
    val trimmed = prim.content.trim()
    return if (trimmed.isNotEmpty()) trimmed.take(CHART_MAX_LABEL_LENGTH) else null
}

private fun chartNumberOf(value: JsonElement?): Double? {
    val prim = value as? JsonPrimitive ?: return null
    if (prim is JsonNull) return null
    if (!prim.isString) {
        if (prim.booleanOrNull != null) return null
        return prim.content.toDoubleOrNull()?.takeIf { it.isFinite() }
    }
    val trimmed = prim.content.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.endsWith('f', ignoreCase = true) || trimmed.endsWith('d', ignoreCase = true)) return null
    return trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
}

private fun JsonObject.strictString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.strictBoolean(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private fun JsonObject.strictInt(key: String): Int? =
    (this[key] as? JsonPrimitive)
        ?.takeIf { !it.isString && it.booleanOrNull == null }
        ?.content
        ?.toDoubleOrNull()
        ?.takeIf { it.isFinite() && it % 1.0 == 0.0 && it >= Int.MIN_VALUE && it <= Int.MAX_VALUE }
        ?.toInt()

private fun JsonObject.finiteNumber(key: String): Double? =
    (this[key] as? JsonPrimitive)
        ?.takeIf { !it.isString && it.booleanOrNull == null }
        ?.content
        ?.toDoubleOrNull()
        ?.takeIf { it.isFinite() }

private fun JsonObject.scalarText(key: String): String? {
    val prim = this[key] as? JsonPrimitive ?: return null
    if (prim is JsonNull) return null
    return when {
        prim.isString -> prim.content
        prim.booleanOrNull == null && prim.content.toDoubleOrNull()?.isFinite() == true -> prim.content
        else -> null
    }
}
