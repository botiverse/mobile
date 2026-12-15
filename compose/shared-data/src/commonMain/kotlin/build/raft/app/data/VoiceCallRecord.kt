package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.Attachment
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlin.math.floor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/*
 * Shared contract for Codex Realtime DM voice call records (`#wg-live:#80` / `#wg-live:#81`,
 * botiverse/slock `packages/shared/src/voiceCallRecord.ts` & `packages/web/src/components/message/voiceCallRecordFormat.ts`):
 *
 * - Only the server writes `actionMetadata.kind == "voice-call-record"` and `messages.voice_call_id`.
 * - Full transcripts live strictly in the DM message body (`<= 8,000` chars, `transcriptLocation == "inline"`)
 *   or the same message's `call-transcript.txt` attachment (`> 8,000` chars, `transcriptLocation == "attachment"`),
 *   or absent (`transcriptLocation == "none"` / `hasTranscript == false`) for zero-speech calls.
 * - Both inline bodies and `.txt` attachments share one canonical line format:
 *   `[mm:ss] Speaker: text` (or `[h:mm:ss] Speaker: text` for calls >= 1 hour).
 */

/** `actionMetadata.kind` for a server-assembled DM voice call record (`VOICE_CALL_RECORD_KIND`). */
@RaftCoreInternalApi const val VOICE_CALL_RECORD_KIND: String = "voice-call-record"

/** `actionMetadata.version` supported by this reader (`VOICE_CALL_RECORD_VERSION`). */
@RaftCoreInternalApi const val VOICE_CALL_RECORD_VERSION: Int = 1

/** Canonical filename of the linked transcript attachment (`VOICE_CALL_RECORD_TRANSCRIPT_FILENAME`). */
@RaftCoreInternalApi const val VOICE_CALL_RECORD_TRANSCRIPT_FILENAME: String = "call-transcript.txt"

private const val VoiceCallRecordMetadataKey: String = "voiceCallRecord.json"

private val voiceCallRecordJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

private val TRANSCRIPT_LINE_REGEX = Regex("""^\[(\d{1,2}:\d{2}(?::\d{2})?)\]\s+([^:\r\n]+?):\s*(.*)$""")
private val LINE_BREAK_REGEX = Regex("""\r?\n""")

/** Where the canonical transcript text for a voice call record lives. */
@RaftCoreInternalApi enum class VoiceCallTranscriptLocation(val wireValue: String) {
    Inline("inline"),
    Attachment("attachment"),
    None("none"),
    ;

    companion object {
        fun fromWireOrNull(value: String?): VoiceCallTranscriptLocation? =
            when (value) {
                "inline" -> Inline
                "attachment" -> Attachment
                "none" -> None
                else -> null
            }
    }
}

/** Validated v1 `actionMetadata` of a DM voice call record (web `VoiceCallRecordMetadata`). */
@RaftCoreInternalApi data class VoiceCallRecordMetadata(
    val version: Int = VOICE_CALL_RECORD_VERSION,
    val callId: String,
    val startedAt: String,
    val endedAt: String,
    val durationSec: Int,
    val endReason: String,
    val interrupted: Boolean,
    val hasTranscript: Boolean,
    val transcriptLocation: VoiceCallTranscriptLocation,
    val callerLabel: String,
    val agentLabel: String,
    val turnCount: Int? = null,
    val truncated: Boolean = false,
) {
    /** True when the viewer can open the transcript reader for this call record. */
    val canOpenTranscript: Boolean
        get() = hasTranscript && transcriptLocation != VoiceCallTranscriptLocation.None
}

/** Speaker role resolved against `VoiceCallRecordMetadata.callerLabel` / `agentLabel`. */
@RaftCoreInternalApi enum class VoiceCallTranscriptRole {
    Caller,
    Agent,
    Unknown,
}

/** One parsed `[mm:ss] Speaker: text` turn from a voice call transcript. */
@RaftCoreInternalApi data class VoiceCallTranscriptTurn(
    val timestamp: String,
    val offsetSec: Int,
    val speaker: String,
    val role: VoiceCallTranscriptRole,
    val text: String,
)

/** Turn paired with its stable original index in the full parsed transcript list. */
@RaftCoreInternalApi data class IndexedVoiceCallTurn(
    val turn: VoiceCallTranscriptTurn,
    val originalIndex: Int,
)

/** Plain-text segment with case-insensitive search match highlight state. */
@RaftCoreInternalApi data class VoiceCallHighlightSegment(
    val text: String,
    val match: Boolean,
)

/** Whether [key] is the projected `Message.metadata` key carrying a `voice-call-record` payload. */
@RaftCoreInternalApi fun isVoiceCallRecordMetadataKey(key: String): Boolean =
    key == VoiceCallRecordMetadataKey

/** Fast O(1) check whether a projected message's [metadata] carries a `voice-call-record` kind. */
@RaftCoreInternalApi fun hasVoiceCallRecordMetadata(metadata: Map<String, String>): Boolean =
    VoiceCallRecordMetadataKey in metadata

/** Fast structural check for `actionMetadata.kind == "voice-call-record"`. */
@RaftCoreInternalApi fun isVoiceCallRecordKind(actionMetadata: JsonElement?): Boolean {
    val obj = actionMetadata as? JsonObject ?: return false
    return obj.voiceStrictString("kind") == VOICE_CALL_RECORD_KIND
}

/**
 * Projects a wire `actionMetadata` with `kind == "voice-call-record"` onto `Message.metadata` so
 * live, realtime, canonical-sync, and SQLite-cached messages retain the full call-record payload.
 * Preserves any `kind == "voice-call-record"` envelope (including newer/malformed versions) so
 * grouping and edit-blocking still treat the row as a call record while [readVoiceCallRecordMetadata]
 * falls back cleanly to plain text if fields are invalid.
 */
@RaftCoreInternalApi fun WireActionCardMetadata.voiceCallRecordMetadata(): Map<String, String> {
    if (kind != VOICE_CALL_RECORD_KIND) return emptyMap()
    val raw =
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(VOICE_CALL_RECORD_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                callId?.let { put("callId", it) }
                startedAt?.let { put("startedAt", it) }
                endedAt?.let { put("endedAt", it) }
                durationSec?.let { put("durationSec", it) }
                endReason?.let { put("endReason", it) }
                interrupted?.let { put("interrupted", it) }
                hasTranscript?.let { put("hasTranscript", it) }
                transcriptLocation?.let { put("transcriptLocation", it) }
                turnCount?.let { put("turnCount", it) }
                callerLabel?.let { put("callerLabel", it) }
                agentLabel?.let { put("agentLabel", it) }
                truncated?.let { put("truncated", it) }
            },
        )
    val encoded =
        runCatching { raw.toString() }.getOrNull()
            ?: """{"kind":"$VOICE_CALL_RECORD_KIND"}"""
    return mapOf(VoiceCallRecordMetadataKey to encoded)
}

/**
 * Validate and project `actionMetadata` as a v1 [VoiceCallRecordMetadata].
 * Returns `null` if absent, another kind, or malformed (clients then fall back to rendering
 * `message.content` as ordinary text). Unknown keys are ignored cleanly.
 */
@RaftCoreInternalApi fun readVoiceCallRecordMetadata(actionMetadata: JsonElement?): VoiceCallRecordMetadata? {
    if (!isVoiceCallRecordKind(actionMetadata)) return null
    val obj = actionMetadata as JsonObject
    val version = obj.voiceStrictInt("version") ?: return null
    if (version != VOICE_CALL_RECORD_VERSION) return null
    val callId = obj.voiceStrictString("callId")?.takeIf { it.trim().isNotEmpty() } ?: return null
    val startedAt = obj.voiceStrictString("startedAt")
        ?.takeIf { parseRaftTimestampEpochMillisOrNull(it) != null }
        ?: return null
    val endedAt = obj.voiceStrictString("endedAt")
        ?.takeIf { parseRaftTimestampEpochMillisOrNull(it) != null }
        ?: return null
    val durationRaw = obj.voiceStrictFiniteNumber("durationSec") ?: return null
    if (durationRaw < 0.0) return null
    val endReason = obj.voiceStrictString("endReason")?.takeIf { it.trim().isNotEmpty() } ?: return null
    val interrupted = obj.voiceStrictBoolean("interrupted") ?: return null
    val hasTranscript = obj.voiceStrictBoolean("hasTranscript") ?: return null
    val transcriptLocation =
        VoiceCallTranscriptLocation.fromWireOrNull(obj.voiceStrictString("transcriptLocation"))
            ?: return null
    val callerLabel = obj.voiceStrictString("callerLabel") ?: return null
    val agentLabel = obj.voiceStrictString("agentLabel") ?: return null
    val truncatedElement = obj["truncated"]
    val truncated =
        when {
            truncatedElement == null || truncatedElement is JsonNull -> false
            else -> obj.voiceStrictBoolean("truncated") ?: return null
        }
    val turnCountElement = obj["turnCount"]
    val turnCount =
        when {
            turnCountElement == null || turnCountElement is JsonNull -> null
            else -> obj.voiceStrictInt("turnCount")?.takeIf { it >= 0 }
        }
    return VoiceCallRecordMetadata(
        version = version,
        callId = callId,
        startedAt = startedAt,
        endedAt = endedAt,
        durationSec = floor(durationRaw).toInt(),
        endReason = endReason,
        interrupted = interrupted,
        hasTranscript = hasTranscript,
        transcriptLocation = transcriptLocation,
        callerLabel = callerLabel,
        agentLabel = agentLabel,
        turnCount = turnCount,
        truncated = truncated,
    )
}

/** Decode and validate [VoiceCallRecordMetadata] from raw JSON text (ignoring unknown keys). */
@RaftCoreInternalApi fun readVoiceCallRecordMetadataFromJson(rawJson: String): VoiceCallRecordMetadata? {
    val element = runCatching { voiceCallRecordJson.parseToJsonElement(rawJson) }.getOrNull() ?: return null
    return readVoiceCallRecordMetadata(element)
}

/** Read and validate [VoiceCallRecordMetadata] from a projected `Message.metadata` map. */
@RaftCoreInternalApi fun readVoiceCallRecordMetadataFromMetadata(metadata: Map<String, String>): VoiceCallRecordMetadata? {
    val raw = metadata[VoiceCallRecordMetadataKey] ?: return null
    return readVoiceCallRecordMetadataFromJson(raw)
}

/** Format a call duration as `m:ss` (e.g. `4:18`, `0:12`) or `h:mm:ss` for >= 1 hour. */
@RaftCoreInternalApi fun formatVoiceCallDuration(durationSec: Int): String {
    val total = durationSec.coerceAtLeast(0)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) {
        "$hours:${minutes.pad2()}:${seconds.pad2()}"
    } else {
        "$minutes:${seconds.pad2()}"
    }
}

/** Format a per-turn offset as `mm:ss` or `h:mm:ss` for >= 1 hour. */
@RaftCoreInternalApi fun formatVoiceCallOffset(offsetSec: Int): String {
    val total = offsetSec.coerceAtLeast(0)
    val hours = total / 3600
    val minutes = (total % 3600) / 60
    val seconds = total % 60
    return if (hours > 0) {
        "$hours:${minutes.pad2()}:${seconds.pad2()}"
    } else {
        "${minutes.pad2()}:${seconds.pad2()}"
    }
}

private fun Int.pad2(): String = if (this < 10) "0$this" else toString()

private fun parseTimestampToSeconds(ts: String): Int {
    val parts = ts.split(':').map { it.toIntOrNull() ?: return 0 }
    if (parts.any { it < 0 }) return 0
    return when (parts.size) {
        3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
        2 -> parts[0] * 60 + parts[1]
        else -> 0
    }
}

/**
 * Parse canonical `[mm:ss] Speaker: text` (and `[h:mm:ss] Speaker: text`) lines from either an
 * inline message body or a downloaded `call-transcript.txt` attachment. Non-turn header/footer
 * lines are ignored cleanly.
 */
@RaftCoreInternalApi fun parseVoiceCallTranscript(
    rawText: String,
    callerLabel: String? = null,
    agentLabel: String? = null,
): List<VoiceCallTranscriptTurn> {
    if (rawText.isBlank()) return emptyList()
    val caller = callerLabel?.trim().orEmpty()
    val agent = agentLabel?.trim().orEmpty()
    val turns = mutableListOf<VoiceCallTranscriptTurn>()
    for (rawLine in LINE_BREAK_REGEX.split(rawText)) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        val match = TRANSCRIPT_LINE_REGEX.matchEntire(line) ?: continue
        val timestamp = match.groupValues[1]
        val speaker = match.groupValues[2].trim()
        val text = match.groupValues[3].trim()
        if (text.isEmpty()) continue
        val role =
            when {
                caller.isNotEmpty() && speaker == caller -> VoiceCallTranscriptRole.Caller
                agent.isNotEmpty() && speaker == agent -> VoiceCallTranscriptRole.Agent
                else -> VoiceCallTranscriptRole.Unknown
            }
        turns += VoiceCallTranscriptTurn(
            timestamp = timestamp,
            offsetSec = parseTimestampToSeconds(timestamp),
            speaker = speaker,
            role = role,
            text = text,
        )
    }
    return turns
}

/** Find the `.txt` transcript attachment linked to a voice call record DM message. */
@RaftCoreInternalApi fun findVoiceCallTranscriptAttachment(attachments: List<Attachment>): Attachment? {
    if (attachments.isEmpty()) return null
    val exact = attachments.firstOrNull { it.name == VOICE_CALL_RECORD_TRANSCRIPT_FILENAME }
    if (exact != null) return exact
    return attachments.firstOrNull { it.mimeType.lowercase().startsWith("text/plain") }
}

/** Split plain text into matched/unmatched segments for case-insensitive literal search highlighting. */
@RaftCoreInternalApi fun splitVoiceCallHighlightSegments(
    text: String,
    rawQuery: String,
): List<VoiceCallHighlightSegment> {
    val query = rawQuery.trim()
    if (query.isEmpty() || text.isEmpty()) return listOf(VoiceCallHighlightSegment(text = text, match = false))
    val segments = mutableListOf<VoiceCallHighlightSegment>()
    var cursor = 0
    while (cursor < text.length) {
        val matchIdx = text.indexOf(query, startIndex = cursor, ignoreCase = true)
        if (matchIdx < 0) break
        if (matchIdx > cursor) {
            segments += VoiceCallHighlightSegment(text = text.substring(cursor, matchIdx), match = false)
        }
        val endIdx = (matchIdx + query.length).coerceAtMost(text.length)
        segments += VoiceCallHighlightSegment(text = text.substring(matchIdx, endIdx), match = true)
        cursor = endIdx
    }
    if (cursor < text.length) {
        segments += VoiceCallHighlightSegment(text = text.substring(cursor), match = false)
    }
    return if (segments.isNotEmpty()) segments else listOf(VoiceCallHighlightSegment(text = text, match = false))
}

/** Count non-overlapping case-insensitive literal occurrences of [rawQuery] in [text]. */
@RaftCoreInternalApi fun countVoiceCallHighlightMatches(
    text: String,
    rawQuery: String,
): Int {
    val query = rawQuery.trim()
    if (query.isEmpty() || text.isEmpty()) return 0
    var count = 0
    var cursor = 0
    while (cursor < text.length) {
        val matchIdx = text.indexOf(query, startIndex = cursor, ignoreCase = true)
        if (matchIdx < 0) break
        count += 1
        cursor = matchIdx + query.length
    }
    return count
}

/** Filter turns matching [rawQuery] across both speaker and spoken text, preserving original indices. */
@RaftCoreInternalApi fun filterVoiceCallTranscriptTurns(
    turns: List<IndexedVoiceCallTurn>,
    rawQuery: String,
): List<IndexedVoiceCallTurn> {
    val query = rawQuery.trim()
    if (query.isEmpty()) return turns
    return turns.filter { entry ->
        entry.turn.text.contains(query, ignoreCase = true) ||
            entry.turn.speaker.contains(query, ignoreCase = true)
    }
}

/** Count total search highlight matches across speaker + text (or raw text in plain-text fallback mode). */
@RaftCoreInternalApi fun totalVoiceCallTranscriptMatches(
    filteredTurns: List<IndexedVoiceCallTurn>,
    rawTranscriptText: String,
    hasUnparsedFallback: Boolean,
    rawQuery: String,
): Int {
    val query = rawQuery.trim()
    if (query.isEmpty()) return 0
    if (hasUnparsedFallback) {
        return countVoiceCallHighlightMatches(rawTranscriptText, query)
    }
    var sum = 0
    for (entry in filteredTurns) {
        sum += countVoiceCallHighlightMatches(entry.turn.speaker, query)
        sum += countVoiceCallHighlightMatches(entry.turn.text, query)
    }
    return sum
}

/** Format a single turn back into its canonical `[timestamp] Speaker: text` line for per-turn copy. */
@RaftCoreInternalApi fun formatVoiceCallTurnForCopy(turn: VoiceCallTranscriptTurn): String =
    "[${turn.timestamp}] ${turn.speaker}: ${turn.text}"

private fun JsonObject.voiceStrictString(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (primitive.isString) primitive.content else null
}

private fun JsonObject.voiceStrictBoolean(key: String): Boolean? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.booleanOrNull
}

private fun JsonObject.voiceStrictFiniteNumber(key: String): Double? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val value = primitive.content.toDoubleOrNull() ?: return null
    return value.takeIf { it.isFinite() }
}

private fun JsonObject.voiceStrictInt(key: String): Int? {
    val value = voiceStrictFiniteNumber(key) ?: return null
    if (value % 1.0 != 0.0 || value < Int.MIN_VALUE || value > Int.MAX_VALUE) return null
    return value.toInt()
}
