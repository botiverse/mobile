package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The structure of a channel rename line ("@alice renamed this channel from #old-name to
 * #new-name."), carried as the system message's `actionMetadata` (botiverse/slock #19388,
 * `docs/contracts/system-notice.md`, `packages/shared/src/channelRenameNotice.ts`). Facts only, no
 * copy: a client words the line in its reader's language from its own catalog.
 *
 * The row's `content` stays the exact English record. A reader shows `content`
 * ([readChannelRenameNotice] returns null) for another kind, another `version`, or anything it
 * cannot read. Unknown keys are ignored.
 */

/** `actionMetadata.kind` of a channel rename line (the stored spelling; never rename it). */
const val CHANNEL_RENAME_NOTICE_KIND: String = "channel-rename"

/** The metadata shape this reader knows. */
const val CHANNEL_RENAME_NOTICE_VERSION: Int = 1

/** Limits a reader enforces (past them the notice reads as invalid: the client shows `content`). */
object ChannelRenameNoticeLimits {
    /** Code points of the old or new channel name (without leading `#`). */
    const val MAX_CHANNEL_NAME_LENGTH: Int = 500

    /** Code points of the actor's fallback handle. */
    const val MAX_FALLBACK_LENGTH: Int = 500

    val maxChannelNameLength: Int get() = MAX_CHANNEL_NAME_LENGTH
    val maxFallbackLength: Int get() = MAX_FALLBACK_LENGTH
}

val CHANNEL_RENAME_NOTICE_LIMITS: ChannelRenameNoticeLimits = ChannelRenameNoticeLimits

/** `ChannelRenameNoticeActor.kind`: only a person (`user`) or an agent (`agent`). */
enum class ChannelRenameNoticeActorKind(val wire: String, val entityKind: ActionCardSpecEntityKind) {
    User("user", ActionCardSpecEntityKind.User),
    Agent("agent", ActionCardSpecEntityKind.Agent),
    ;

    companion object {
        fun fromWire(value: String?): ChannelRenameNoticeActorKind? = entries.firstOrNull { it.wire == value }
    }
}

/** Who renamed the channel: an entity reference, named as the reader knows them now, else by [fallback]. */
data class ChannelRenameNoticeActor(
    val kind: ChannelRenameNoticeActorKind,
    val id: String,
    val serverId: String? = null,
    val fallback: String,
) {
    fun toEntityRef(): ActionCardSpecEntityRef =
        ActionCardSpecEntityRef(kind = kind.entityKind, id = id, serverId = serverId, fallback = fallback)
}

/** `ChannelRenameNoticeMetadata` (kind and version are fixed). */
data class ChannelRenameNotice(
    val actor: ChannelRenameNoticeActor,
    /** Previous channel name, without leading `#`. */
    val oldName: String,
    /** New channel name, without leading `#`. */
    val newName: String,
) {
    val kind: String get() = CHANNEL_RENAME_NOTICE_KIND
    val version: Int get() = CHANNEL_RENAME_NOTICE_VERSION
}

private val ChannelRenameLowerUuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

private fun String.isChannelRenameLowerUuid(): Boolean = length == 36 && ChannelRenameLowerUuid.matches(this)

private fun String.isChannelRenameOneLine(): Boolean =
    none { it == '\r' || it == '\n' || it == '\u0085' || it == '\u2028' || it == '\u2029' }

private fun Char.isChannelRenameJsWhitespace(): Boolean =
    this == ' ' ||
        this == '\t' ||
        this == '\n' ||
        this == '\r' ||
        this == '\u000B' ||
        this == '\u000C' ||
        this == '\u00A0' ||
        this == '\u1680' ||
        this in '\u2000'..'\u200A' ||
        this == '\u2028' ||
        this == '\u2029' ||
        this == '\u202F' ||
        this == '\u205F' ||
        this == '\u3000' ||
        this == '\uFEFF'

private fun JsonElement?.boundedChannelRenameToken(maxCodePoints: Int, forbiddenPrefix: String): String? {
    val value = cardString() ?: return null
    if (value.all { it.isChannelRenameJsWhitespace() }) return null
    if (value.dropWhile { it.isChannelRenameJsWhitespace() }.startsWith(forbiddenPrefix)) return null
    if (!value.isChannelRenameOneLine()) return null
    if (cardCodePoints(value) > maxCodePoints) return null
    return value
}

private fun readChannelRenameNoticeActor(value: JsonElement?): ChannelRenameNoticeActor? {
    val obj = value as? JsonObject ?: return null
    val kind = ChannelRenameNoticeActorKind.fromWire(obj["kind"].cardString()) ?: return null
    val id = obj["id"].cardString()?.takeIf { it.isChannelRenameLowerUuid() } ?: return null
    val rawServerId = obj["serverId"]
    val serverId =
        if (rawServerId == null) null else rawServerId.cardString()?.takeIf { it.isChannelRenameLowerUuid() } ?: return null
    val fallback = obj["fallback"].boundedChannelRenameToken(ChannelRenameNoticeLimits.MAX_FALLBACK_LENGTH, "@") ?: return null
    return ChannelRenameNoticeActor(kind = kind, id = id, serverId = serverId, fallback = fallback)
}

/**
 * `readChannelRenameNotice`, rule for rule: the rename line's structure from a message's
 * `actionMetadata`; null for anything else, another version, or a field it cannot read (the App
 * then shows the row's `content`).
 */
fun readChannelRenameNotice(actionMetadata: JsonElement?): ChannelRenameNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].cardString() != CHANNEL_RENAME_NOTICE_KIND) return null
    val version = metadata["version"]
    if (version.cardString() != null || version.cardSafeInteger() != CHANNEL_RENAME_NOTICE_VERSION.toLong()) return null
    val actor = readChannelRenameNoticeActor(metadata["actor"]) ?: return null
    val oldName = metadata["oldName"].boundedChannelRenameToken(ChannelRenameNoticeLimits.MAX_CHANNEL_NAME_LENGTH, "#") ?: return null
    val newName = metadata["newName"].boundedChannelRenameToken(ChannelRenameNoticeLimits.MAX_CHANNEL_NAME_LENGTH, "#") ?: return null
    if (oldName == newName) return null
    return ChannelRenameNotice(actor = actor, oldName = oldName, newName = newName)
}

/** The row's `content` for this structure: the exact English record line, the actor by fallback. */
fun channelRenameNoticeEnglish(notice: ChannelRenameNotice): String =
    "@${notice.actor.fallback} renamed this channel from #${notice.oldName} to #${notice.newName}."

/** The actor reference as the shared reader returns it. */
fun ChannelRenameNoticeActor.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(kind.wire))
            put("id", JsonPrimitive(id))
            serverId?.let { put("serverId", JsonPrimitive(it)) }
            put("fallback", JsonPrimitive(fallback))
        }
    )

/** The notice as its metadata JSON (`{kind, version, actor, oldName, newName}`). */
fun ChannelRenameNotice.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(CHANNEL_RENAME_NOTICE_KIND))
            put("version", JsonPrimitive(CHANNEL_RENAME_NOTICE_VERSION))
            put("actor", actor.toJsonObject())
            put("oldName", JsonPrimitive(oldName))
            put("newName", JsonPrimitive(newName))
        }
    )

private const val ChannelRenameNoticeMetadataKey = "channelRenameNotice.json"

/** Whether [key] is the notice's metadata string (left out of a system line's details). */
@RaftCoreInternalApi fun isChannelRenameNoticeMetadataKey(key: String): Boolean = key == ChannelRenameNoticeMetadataKey

/** The metadata string a channel rename notice projects to. */
fun ChannelRenameNotice.toMessageMetadata(): Map<String, String> = mapOf(ChannelRenameNoticeMetadataKey to toJsonObject().toString())

/** The notice a projected message's metadata carries; null for any other message (or one that no longer reads). */
fun channelRenameNoticeOf(metadata: Map<String, String>): ChannelRenameNotice? {
    val json = metadata[ChannelRenameNoticeMetadataKey] ?: return null
    return readChannelRenameNotice(runCatching { Json.parseToJsonElement(json) }.getOrNull())
}
