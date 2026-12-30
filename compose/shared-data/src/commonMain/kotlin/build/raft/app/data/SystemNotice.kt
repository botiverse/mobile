package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentFailedTurnRefusalCategory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/*
 * The generic notice of a person-visible system message (botiverse/slock #19029,
 * `docs/contracts/system-notice.md`, `packages/shared/src/systemNotice.ts`): the row's
 * `actionMetadata` carries its words line by line in every display locale Raft has them in, so the
 * App shows the row in its reader's language with no catalog of its own:
 *
 *   {kind: "system-notice", version: 1, lines: [{key, text: {en, zh-cn, …}, params}]}
 *
 * A line is the action card's Msg ([ActionCardSpecMsg]: `{name}` placeholders, `{{` / `}}` literal
 * braces) whose params may also be typed values the client formats itself: a duration and a time.
 * The row's `content` stays the record (one English body); the App shows it for another kind or
 * version and for any line it cannot read ([readSystemNotice] returns null). No client regex.
 */

/** `SYSTEM_NOTICE_KIND`: the system message's `actionMetadata.kind` (the stored spelling). */
const val SYSTEM_NOTICE_KIND: String = "system-notice"

/** `SYSTEM_NOTICE_VERSION`: the metadata shape this reader knows. */
const val SYSTEM_NOTICE_VERSION: Int = 1

/** `SYSTEM_NOTICE_LIMITS`: a notice past them reads as invalid (the App shows `content`). */
object SystemNoticeLimits {
    const val MAX_LINES: Int = 8
    const val MAX_PARAMS: Int = 8

    /** Code points of one locale's template. */
    const val MAX_TEMPLATE_LENGTH: Int = 500

    /** Code points of a string param, and of an entity reference's fallback. */
    const val MAX_STRING_PARAM_LENGTH: Int = 500
}

/** `SystemNoticeMsgParam`: the action card's params (a string, an integer, an entity) or a typed value. */
sealed interface SystemNoticeParam {
    data class Text(val value: String) : SystemNoticeParam

    data class Integer(val value: Long) : SystemNoticeParam

    data class Entity(val ref: ActionCardSpecEntityRef) : SystemNoticeParam

    /** `{type: "duration", ms}`: a length of time, formatted in the reader's locale. */
    data class Duration(val ms: Long) : SystemNoticeParam

    /** `{type: "time", epochMs}`: a moment, formatted in the reader's locale and time zone. */
    data class Time(val epochMs: Long) : SystemNoticeParam
}

/** `SystemNoticeLine`: one display line. [text] holds `en` always and the display locales the reader keeps. */
data class SystemNoticeLine(
    val key: String,
    val text: Map<String, String>,
    val params: Map<String, SystemNoticeParam> = emptyMap(),
)

/**
 * What a system notice is about, when a client can open it (botiverse/slock `#19465` `fd01b335`,
 * `docs/contracts/system-notice.md`): one reminder of an agent (`ownerAgentId`'s). Optional; an
 * older reader ignores it.
 */
sealed interface SystemNoticeSubject {
    data class Reminder(
        val reminderId: String,
        val ownerAgentId: String,
    ) : SystemNoticeSubject

    /**
     * What a `agent.turn_refused` history-only notice is about (botiverse/slock #20313 / #triage:#1037):
     * the agent, its opaque turn ID (shown only to managers), optional closed refusal category, and
     * whether partial output was produced before refusal.
     */
    data class AgentTurnRefused(
        val agentId: String,
        val turnId: String,
        val refusalCategory: AgentFailedTurnRefusalCategory? = null,
        val partialOutput: Boolean,
    ) : SystemNoticeSubject
}

/** `SystemNoticeMetadata` (kind and version are fixed): line i is the row's `content` line i in the reader's language. */
data class SystemNotice(
    val lines: List<SystemNoticeLine>,
    val subject: SystemNoticeSubject? = null,
)

private val SystemNoticeKey = Regex("^systemNotice(\\.[A-Za-z0-9_]{1,64}){1,6}$")
private val SystemNoticeParamName = Regex("^[a-zA-Z][a-zA-Z0-9_]{0,31}$")
private val SystemNoticeLocaleKey = Regex("^[a-z]{2,3}(-[a-z0-9]{2,8})?$")
private val SystemNoticeLowerUuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

/** Code points, as the shared reader counts lengths (`Array.from(value).length`). */
private fun String.codePointLength(): Int {
    var count = 0
    var i = 0
    while (i < length) {
        val c = this[i]
        i += if (c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return count
}

private fun JsonElement?.nonNegativeInteger(): Long? = cardSafeInteger()?.takeIf { it >= 0 }

private fun readSystemNoticeParam(value: JsonElement): SystemNoticeParam? {
    value.cardString()?.let { return if (it.codePointLength() <= SystemNoticeLimits.MAX_STRING_PARAM_LENGTH) SystemNoticeParam.Text(it) else null }
    if (value is JsonPrimitive) return value.cardSafeInteger()?.let { SystemNoticeParam.Integer(it) }
    val obj = value as? JsonObject ?: return null
    val type = obj["type"]
    when {
        type == null -> Unit
        type.cardString() == "duration" -> return obj["ms"].nonNegativeInteger()?.let { SystemNoticeParam.Duration(it) }
        type.cardString() == "time" -> return obj["epochMs"].nonNegativeInteger()?.let { SystemNoticeParam.Time(it) }
        // A typed param this reader does not know refuses the line (it cannot say it).
        else -> return null
    }
    val kind = ActionCardSpecEntityKind.entries.firstOrNull { it.wire == obj["kind"].cardString() } ?: return null
    val id = obj["id"].cardString()?.takeIf { SystemNoticeLowerUuid.matches(it) } ?: return null
    val rawServerId = obj["serverId"]
    val serverId =
        if (rawServerId == null) null else rawServerId.cardString()?.takeIf { SystemNoticeLowerUuid.matches(it) } ?: return null
    val fallback =
        obj["fallback"].cardString()?.takeIf { it.isNotBlank() && it.codePointLength() <= SystemNoticeLimits.MAX_STRING_PARAM_LENGTH } ?: return null
    return SystemNoticeParam.Entity(ActionCardSpecEntityRef(kind = kind, id = id, serverId = serverId, fallback = fallback))
}

/** A template is usable when it parses and every placeholder has a param. */
private fun usableSystemNoticeTemplate(value: JsonElement?, params: Map<String, SystemNoticeParam>): String? {
    val template = value.cardString() ?: return null
    if (template.isEmpty() || template.codePointLength() > SystemNoticeLimits.MAX_TEMPLATE_LENGTH) return null
    val tokens = actionCardTemplateTokens(template) ?: return null
    return template.takeIf { tokens.all { token -> token !is TemplateToken.Param || params.containsKey(token.name) } }
}

private fun readSystemNoticeLine(value: JsonElement): SystemNoticeLine? {
    val obj = value as? JsonObject ?: return null
    val key = obj["key"].cardString()?.takeIf { SystemNoticeKey.matches(it) } ?: return null
    val params = LinkedHashMap<String, SystemNoticeParam>()
    val rawParams = obj["params"]
    if (rawParams != null) {
        val record = rawParams as? JsonObject ?: return null
        if (record.containsKey("__proto__") || record.size > SystemNoticeLimits.MAX_PARAMS) return null
        for ((name, raw) in record) {
            if (!SystemNoticeParamName.matches(name)) return null
            params[name] = readSystemNoticeParam(raw) ?: return null
        }
    }
    val rawText = obj["text"] as? JsonObject ?: return null
    val english = usableSystemNoticeTemplate(rawText["en"], params) ?: return null
    val text = LinkedHashMap<String, String>()
    text["en"] = english
    for ((locale, template) in rawText) {
        if (locale == "en") continue
        // A locale this reader does not know, or a template it cannot fill, is dropped: that reader gets English.
        if (!SystemNoticeLocaleKey.matches(locale) || locale !in ACTION_CARD_SPEC_LOCALES) continue
        usableSystemNoticeTemplate(template, params)?.let { text[locale] = it }
    }
    return SystemNoticeLine(key = key, text = text, params = params)
}

private const val SystemNoticeMaxSubjectIdLength: Int = 200

/**
 * `readSystemNoticeSubject` (`packages/shared/src/systemNotice.ts`): a system notice's `subject`,
 * read on its own (the lines need not read: a reader may still open what a notice in `content` is
 * about). Returns null for another `actionMetadata` kind, no subject, an unknown subject kind, or
 * a malformed one; never a reason to refuse the notice.
 */
fun readSystemNoticeSubject(actionMetadata: JsonElement?): SystemNoticeSubject? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].cardString() != SYSTEM_NOTICE_KIND) return null
    val subject = metadata["subject"] as? JsonObject ?: return null
    return when (subject["kind"].cardString()) {
        "reminder" -> {
            val reminderId = subject["reminderId"].cardString()?.takeIf { it.isNotEmpty() && it.length <= SystemNoticeMaxSubjectIdLength } ?: return null
            val ownerAgentId = subject["ownerAgentId"].cardString()?.takeIf { it.isNotEmpty() && it.length <= SystemNoticeMaxSubjectIdLength } ?: return null
            SystemNoticeSubject.Reminder(reminderId = reminderId, ownerAgentId = ownerAgentId)
        }
        "agent_turn_refused" -> {
            val agentId = subject["agentId"].cardString()?.takeIf { SystemNoticeLowerUuid.matches(it) } ?: return null
            val turnId = subject["turnId"].cardString()?.takeIf { SystemNoticeLowerUuid.matches(it) } ?: return null
            val partialOutput =
                (subject["partialOutput"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return null
            val rawCategory = subject["refusalCategory"]
            val refusalCategory =
                when {
                    rawCategory == null || rawCategory is JsonNull -> null
                    rawCategory.cardString() != null -> AgentFailedTurnRefusalCategory.fromWireOrNull(rawCategory.cardString())
                    else -> return null
                }
            SystemNoticeSubject.AgentTurnRefused(
                agentId = agentId,
                turnId = turnId,
                refusalCategory = refusalCategory,
                partialOutput = partialOutput,
            )
        }
        else -> null
    }
}

/**
 * `readSystemNotice`, rule for rule: the notice in a system message's `actionMetadata`; null for
 * anything else, another version, no lines or more than [SystemNoticeLimits.MAX_LINES], or any
 * line it cannot read (the App then shows the row's `content`). Lenient only where the reader
 * loses nothing: an unknown or unusable non-English locale is dropped, an unknown or malformed
 * subject is dropped, unknown keys are ignored.
 */
fun readSystemNotice(actionMetadata: JsonElement?): SystemNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].cardString() != SYSTEM_NOTICE_KIND) return null
    val version = metadata["version"]
    if (version.cardString() != null || version.cardSafeInteger() != SYSTEM_NOTICE_VERSION.toLong()) return null
    val rawLines = metadata["lines"] as? kotlinx.serialization.json.JsonArray ?: return null
    if (rawLines.isEmpty() || rawLines.size > SystemNoticeLimits.MAX_LINES) return null
    val parsedLines = rawLines.map { readSystemNoticeLine(it) ?: return null }
    return SystemNotice(lines = parsedLines, subject = readSystemNoticeSubject(metadata))
}

/** `systemNotice.agentStopHung.stuck` / `.agentPage`: the `runtime_stop_hung` owner notice's lines (slock#19363). */
const val SYSTEM_NOTICE_AGENT_STOP_HUNG_STUCK_KEY: String = "systemNotice.agentStopHung.stuck"
const val SYSTEM_NOTICE_AGENT_STOP_HUNG_PAGE_KEY: String = "systemNotice.agentStopHung.agentPage"

/**
 * The agent a `runtime_stop_hung` notice sends its reader to: the `agent` of its `stuck` line, when
 * the notice also carries the `Agent page:` line (the server leaves that line out when it has no
 * page address, and the App then shows no link). Null for any other notice.
 */
fun SystemNotice.stopHungAgentPage(): ActionCardSpecEntityRef? {
    if (lines.none { it.key == SYSTEM_NOTICE_AGENT_STOP_HUNG_PAGE_KEY }) return null
    val stuck = lines.firstOrNull { it.key == SYSTEM_NOTICE_AGENT_STOP_HUNG_STUCK_KEY } ?: return null
    val agent = (stuck.params["agent"] as? SystemNoticeParam.Entity)?.ref ?: return null
    return agent.takeIf { it.kind == ActionCardSpecEntityKind.Agent }
}

// ---------------------------------------------------------------------------
// Rendering.

/** `SystemNoticeSegment`: text, an entity the client names, or a value the client formats. */
sealed interface SystemNoticeSegment {
    data class Text(val text: String) : SystemNoticeSegment

    data class Ref(val ref: ActionCardSpecEntityRef) : SystemNoticeSegment

    data class Duration(val ms: Long) : SystemNoticeSegment

    data class Time(val epochMs: Long) : SystemNoticeSegment
}

/** `pickSystemNoticeTemplate`: the reader's display locale's template, else English. */
fun pickSystemNoticeTemplate(line: SystemNoticeLine, displayLocale: String): String = line.text[displayLocale] ?: line.text.getValue("en")

/**
 * `renderSystemNoticeLine`: [line] in [displayLocale] (a contract locale key, [actionCardDisplayLocale];
 * any other reads English) with its params filled in. Adjacent text is merged and empty text
 * dropped; a placeholder with no param (only in a line that was never read) stays as written.
 */
fun renderSystemNoticeLine(line: SystemNoticeLine, displayLocale: String): List<SystemNoticeSegment> {
    val template = pickSystemNoticeTemplate(line, displayLocale)
    val segments = ArrayList<SystemNoticeSegment>()
    fun pushText(text: String) {
        if (text.isEmpty()) return
        val last = segments.lastOrNull()
        if (last is SystemNoticeSegment.Text) segments[segments.lastIndex] = SystemNoticeSegment.Text(last.text + text) else segments.add(SystemNoticeSegment.Text(text))
    }
    for (token in actionCardTemplateTokens(template) ?: listOf(TemplateToken.Text(template))) {
        when (token) {
            is TemplateToken.Text -> pushText(token.text)
            is TemplateToken.Param ->
                when (val param = line.params[token.name]) {
                    null -> pushText("{${token.name}}")
                    is SystemNoticeParam.Text -> pushText(param.value)
                    is SystemNoticeParam.Integer -> pushText(param.value.toString())
                    is SystemNoticeParam.Entity -> segments.add(SystemNoticeSegment.Ref(param.ref))
                    is SystemNoticeParam.Duration -> segments.add(SystemNoticeSegment.Duration(param.ms))
                    is SystemNoticeParam.Time -> segments.add(SystemNoticeSegment.Time(param.epochMs))
                }
        }
    }
    return segments
}

/** The unit and count `formatSystemNoticeDuration` shows a duration in. */
sealed interface SystemNoticeDurationParts {
    /** Under a minute: whole seconds, at least 1. */
    data class Seconds(val count: Long) : SystemNoticeDurationParts

    /** Under 90 minutes: whole minutes. */
    data class Minutes(val count: Long) : SystemNoticeDurationParts

    /** Else hours to one decimal: [tenths] of an hour (25 = 2.5 hours). */
    data class Hours(val tenths: Long) : SystemNoticeDurationParts
}

/** JavaScript `Math.round` for a non-negative value: halves round up. */
private fun roundHalfUp(value: Double): Long = kotlin.math.floor(value + 0.5).toLong()

/**
 * `formatSystemNoticeDuration`'s choice of unit: seconds under a minute, whole minutes under 90
 * minutes, else hours to one decimal. The words are the client's (its string catalogs).
 */
fun systemNoticeDurationParts(ms: Long): SystemNoticeDurationParts {
    if (ms < 60_000) return SystemNoticeDurationParts.Seconds(maxOf(1L, roundHalfUp(ms / 1000.0)))
    val minutes = roundHalfUp(ms / 60_000.0)
    if (minutes < 90) return SystemNoticeDurationParts.Minutes(minutes)
    return SystemNoticeDurationParts.Hours(roundHalfUp(minutes / 6.0))
}

// ---------------------------------------------------------------------------
// Back to JSON (the projected message's metadata string, and the shared vectors' `parsed`).

/** The notice as its metadata JSON (`{kind, version, lines, subject?}`), only what the reader kept. */
fun SystemNotice.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(SYSTEM_NOTICE_KIND))
            put("version", JsonPrimitive(SYSTEM_NOTICE_VERSION))
            put("lines", kotlinx.serialization.json.JsonArray(lines.map { it.toJsonObject() }))
            subject?.let { put("subject", it.toJsonObject()) }
        }
    )

private fun SystemNoticeSubject.toJsonObject(): JsonObject =
    when (this) {
        is SystemNoticeSubject.Reminder ->
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("reminder"),
                    "reminderId" to JsonPrimitive(reminderId),
                    "ownerAgentId" to JsonPrimitive(ownerAgentId),
                )
            )
        is SystemNoticeSubject.AgentTurnRefused ->
            JsonObject(
                buildMap {
                    put("kind", JsonPrimitive("agent_turn_refused"))
                    put("agentId", JsonPrimitive(agentId))
                    put("turnId", JsonPrimitive(turnId))
                    refusalCategory?.let { put("refusalCategory", JsonPrimitive(it.wireValue)) }
                    put("partialOutput", JsonPrimitive(partialOutput))
                }
            )
    }

private fun SystemNoticeLine.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("key", JsonPrimitive(key))
            put("text", JsonObject(text.mapValues { JsonPrimitive(it.value) }))
            if (params.isNotEmpty()) put("params", JsonObject(params.mapValues { it.value.toJson() }))
        }
    )

/** A param as the shared reader returns it. */
fun SystemNoticeParam.toJson(): JsonElement =
    when (this) {
        is SystemNoticeParam.Text -> JsonPrimitive(value)
        is SystemNoticeParam.Integer -> JsonPrimitive(value)
        is SystemNoticeParam.Entity -> ref.toSystemNoticeJson()
        is SystemNoticeParam.Duration -> JsonObject(mapOf("type" to JsonPrimitive("duration"), "ms" to JsonPrimitive(ms)))
        is SystemNoticeParam.Time -> JsonObject(mapOf("type" to JsonPrimitive("time"), "epochMs" to JsonPrimitive(epochMs)))
    }

/** An entity reference as the shared reader returns it. */
fun ActionCardSpecEntityRef.toSystemNoticeJson(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(kind.wire))
            put("id", JsonPrimitive(id))
            serverId?.let { put("serverId", JsonPrimitive(it)) }
            put("fallback", JsonPrimitive(fallback))
        }
    )

/*
 * The notice travels on a projected message as one metadata string (its JSON, as read), like a
 * delegated-send receipt (AssistantDmCards.kt), and is read back where the line is drawn.
 */
private const val SystemNoticeMetadataKey = "systemNotice.json"
private const val SystemNoticeSubjectMetadataKey = "systemNoticeSubject.json"

/** Whether [key] is the notice's metadata string (left out of a system line's details). */
@RaftCoreInternalApi fun isSystemNoticeMetadataKey(key: String): Boolean =
    key == SystemNoticeMetadataKey || key == SystemNoticeSubjectMetadataKey

/** The metadata string a system notice projects to. */
fun SystemNotice.toMessageMetadata(): Map<String, String> = mapOf(SystemNoticeMetadataKey to toJsonObject().toString())

/** The metadata string a standalone system notice subject projects to when lines could not be parsed. */
fun SystemNoticeSubject.toMessageMetadata(): Map<String, String> =
    mapOf(
        SystemNoticeSubjectMetadataKey to
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive(SYSTEM_NOTICE_KIND),
                    "subject" to toJsonObject(),
                )
            ).toString()
    )

/** The notice a projected message's metadata carries; null for any other message (or one that no longer reads). */
fun systemNoticeOf(metadata: Map<String, String>): SystemNotice? {
    val json = metadata[SystemNoticeMetadataKey] ?: return null
    return readSystemNotice(runCatching { Json.parseToJsonElement(json) }.getOrNull())
}

/** The subject a projected system notice carries (even when its lines could not be parsed). */
fun systemNoticeSubjectOf(metadata: Map<String, String>): SystemNoticeSubject? {
    metadata[SystemNoticeMetadataKey]?.let { json ->
        readSystemNoticeSubject(runCatching { Json.parseToJsonElement(json) }.getOrNull())?.let { return it }
    }
    val subjectJson = metadata[SystemNoticeSubjectMetadataKey] ?: return null
    return readSystemNoticeSubject(runCatching { Json.parseToJsonElement(subjectJson) }.getOrNull())
}
