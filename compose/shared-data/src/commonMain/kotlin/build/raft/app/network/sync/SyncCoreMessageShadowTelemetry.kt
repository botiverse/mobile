package build.raft.app.network.sync

import build.raft.app.model.ConversationKind
import build.raft.app.model.Message
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Fleet report of the App's Sync Core message shadow compare (#raft-architecture:#79), next to the
 * `sync_core_shadow ...` diagnostics line [SyncCoreMessageShadowObserver] writes for every realtime
 * message.
 *
 * Same event as the web's shadow compare (botiverse/slock packages/web/src/store/messageMergeShadow.ts,
 * flag `message_sync_core_shadow_web_v0`): [SyncCoreShadowTraceName], with the web's `outcome`
 * values (`active`, `summary`, `diverged`, `error`) and field names (`match_count`, `diverged_count`,
 * `error_count`, `compared_count`, `dropped_count`, `diff_fields`, `diff_count`, `error_name`,
 * `signature_seen`, `sample_rate`), so one query reads both. The trace sender adds `clientPlatform`,
 * `appVersion` and `app_build` to every event. What the App compares is not what the web compares
 * (the web: its TypeScript merge against the Kotlin merge; the App: its legacy realtime decode against
 * the canonical decode), so every App event carries `compare_kind` = [SyncCoreShadowCompareKind] and
 * the App's own result name in `shadow_result`; `diff_fields` holds the App's field names.
 *
 * - Parity is counted, never sent one by one: a `summary` with the counts of a window goes out when the
 *   app goes to the background ([flushSummary]) or, at the next compare, once the window is
 *   [SyncCoreShadowSummaryIntervalMillis] old. Windows hold counts of their own (not running totals),
 *   so summing `match_count` over summaries counts every compare once.
 * - Each non-parity result is one event (`diverged` or `error`) with its type, `message_id` and
 *   `conversation_kind`. At most [SyncCoreShadowMaxPerSignature] events per signature (result, face,
 *   fields) and [SyncCoreShadowMaxEventsPerWindow] in all per window; the rest are counted in the next
 *   summary's `suppressed_count`.
 * - One `active` per process, at its first compare (as the web's per page), outside the caps.
 * - Ids and closed sets only: message id, field names, enum names and counts. Never content, names or
 *   anything else from the payload.
 * - Never throws; a failure here cannot reach the realtime path.
 */
const val SyncCoreShadowTraceName = "slock.web.message_merge_shadow"
const val SyncCoreShadowCompareKind = "realtime_decode"
const val SyncCoreShadowMaxPerSignature = 5
const val SyncCoreShadowMaxEventsPerWindow = 50
const val SyncCoreShadowSummaryIntervalMillis = 60 * 60_000L

/** Why a summary closed its window (`summary_reason`). */
enum class SyncCoreShadowSummaryReason(val wireName: String) {
    Background("background"),
    Interval("interval"),
}

class SyncCoreMessageShadowTelemetry(
    /** The server the events are sent under; null drops them (counts stay for the next summary). */
    private val currentServerId: () -> String?,
    private val emit: (serverId: String, name: String, attrs: JsonObject) -> Unit,
    private val nowMillis: () -> Long,
    private val summaryIntervalMillis: Long = SyncCoreShadowSummaryIntervalMillis,
    private val maxPerSignature: Int = SyncCoreShadowMaxPerSignature,
    private val maxEventsPerWindow: Int = SyncCoreShadowMaxEventsPerWindow,
) {
    private val lock = SynchronizedObject()
    private var activeSent = false
    private var windowStartMillis = NoWindow
    private var matchCount = 0L
    private var divergedCount = 0L
    private var errorCount = 0L
    private var suppressedCount = 0L
    private var eventsInWindow = 0
    private val signatureCounts = HashMap<String, Int>()

    /** Counts one compare and returns at once; a non-parity result may queue one event. */
    fun record(outcome: MessageShadowOutcome, message: Message) {
        try {
            // Read only when something is to be sent: parity alone never looks the server up.
            val server = lazy(LazyThreadSafetyMode.NONE) { currentServerId()?.trim()?.takeIf { it.isNotEmpty() } }
            val out = ArrayList<JsonObject>(3)
            synchronized(lock) {
                val now = nowMillis()
                if (windowStartMillis != NoWindow && now - windowStartMillis >= summaryIntervalMillis && server.value != null) {
                    closeWindowLocked(now, SyncCoreShadowSummaryReason.Interval)?.let(out::add)
                }
                if (windowStartMillis == NoWindow) windowStartMillis = now
                val result = outcome.resultCategory()
                when (result) {
                    ResultCategory.Match -> matchCount += 1
                    ResultCategory.Diverged -> divergedCount += 1
                    ResultCategory.Error -> errorCount += 1
                }
                if (!activeSent && server.value != null) {
                    activeSent = true
                    out += withTotalsLocked(mapOf("outcome" to JsonPrimitive("active"), "sample_rate" to JsonPrimitive(1)))
                }
                if (result != ResultCategory.Match) {
                    val signature = outcome.signature()
                    val seen = (signatureCounts[signature] ?: 0) + 1
                    signatureCounts[signature] = seen
                    if (seen > maxPerSignature || eventsInWindow >= maxEventsPerWindow || server.value == null) {
                        suppressedCount += 1
                    } else {
                        eventsInWindow += 1
                        out += withTotalsLocked(outcome.eventAttrs(message, seen))
                    }
                }
            }
            if (out.isNotEmpty()) server.value?.let { id -> out.forEach { emit(id, SyncCoreShadowTraceName, it) } }
        } catch (_: Throwable) {
            // Telemetry never reaches the realtime path.
        }
    }

    /** Sends the open window's `summary` (the app went to the background). Nothing when nothing was compared. */
    fun flushSummary(reason: SyncCoreShadowSummaryReason = SyncCoreShadowSummaryReason.Background) {
        try {
            val serverId = currentServerId()?.trim()?.takeIf { it.isNotEmpty() } ?: return
            val summary = synchronized(lock) { closeWindowLocked(nowMillis(), reason) } ?: return
            emit(serverId, SyncCoreShadowTraceName, summary)
        } catch (_: Throwable) {
            // Telemetry never reaches the realtime path.
        }
    }

    private fun comparedLocked(): Long = matchCount + divergedCount + errorCount

    private fun withTotalsLocked(attrs: Map<String, JsonPrimitive>): JsonObject =
        JsonObject(
            attrs + mapOf(
                "compare_kind" to JsonPrimitive(SyncCoreShadowCompareKind),
                "compared_count" to JsonPrimitive(comparedLocked()),
                // The App compares every message it decodes: nothing is queued, so nothing is dropped.
                "dropped_count" to JsonPrimitive(0),
            ),
        )

    private fun closeWindowLocked(now: Long, reason: SyncCoreShadowSummaryReason): JsonObject? {
        if (windowStartMillis == NoWindow || comparedLocked() == 0L) return null
        val summary =
            withTotalsLocked(
                mapOf(
                    "outcome" to JsonPrimitive("summary"),
                    "sample_rate" to JsonPrimitive(1),
                    "match_count" to JsonPrimitive(matchCount),
                    "diverged_count" to JsonPrimitive(divergedCount),
                    "error_count" to JsonPrimitive(errorCount),
                    "suppressed_count" to JsonPrimitive(suppressedCount),
                    "window_ms" to JsonPrimitive((now - windowStartMillis).coerceAtLeast(0L)),
                    "summary_reason" to JsonPrimitive(reason.wireName),
                ),
            )
        windowStartMillis = NoWindow
        matchCount = 0L
        divergedCount = 0L
        errorCount = 0L
        suppressedCount = 0L
        eventsInWindow = 0
        signatureCounts.clear()
        return summary
    }

    private companion object {
        const val NoWindow = Long.MIN_VALUE
    }
}

private enum class ResultCategory { Match, Diverged, Error }

private fun MessageShadowOutcome.resultCategory(): ResultCategory =
    when (this) {
        MessageShadowOutcome.Parity -> ResultCategory.Match
        is MessageShadowOutcome.Divergent, is MessageShadowOutcome.EnvelopeRoundTripDivergent -> ResultCategory.Diverged
        is MessageShadowOutcome.DecodeFailed,
        is MessageShadowOutcome.ProjectionRejected,
        is MessageShadowOutcome.EnvelopeDecodeFailed -> ResultCategory.Error
    }

/** The App's result name, as in the `sync_core_shadow result=` diagnostics line. */
private fun MessageShadowOutcome.shadowResultName(): String =
    when (this) {
        MessageShadowOutcome.Parity -> "parity"
        is MessageShadowOutcome.DecodeFailed -> "decode_failed"
        is MessageShadowOutcome.Divergent -> "divergent"
        is MessageShadowOutcome.ProjectionRejected -> "projection_rejected"
        is MessageShadowOutcome.EnvelopeDecodeFailed -> "envelope_decode_failed"
        is MessageShadowOutcome.EnvelopeRoundTripDivergent -> "envelope_roundtrip_divergent"
    }

private fun MessageShadowOutcome.faceOrNull(): ProductionFace? =
    when (this) {
        MessageShadowOutcome.Parity -> null
        is MessageShadowOutcome.DecodeFailed -> face
        is MessageShadowOutcome.Divergent -> face
        is MessageShadowOutcome.ProjectionRejected -> face
        is MessageShadowOutcome.EnvelopeDecodeFailed -> face
        is MessageShadowOutcome.EnvelopeRoundTripDivergent -> face
    }

/** Field names only (closed sets of the compare / the decoder's required keys), sorted for a stable signature. */
private fun MessageShadowOutcome.fieldNames(): List<String> =
    when (this) {
        is MessageShadowOutcome.Divergent -> fields.sorted()
        is MessageShadowOutcome.EnvelopeRoundTripDivergent -> fields.sorted()
        is MessageShadowOutcome.DecodeFailed -> missingOrInvalidRequiredFields.sorted()
        else -> emptyList()
    }

private fun MessageShadowOutcome.signature(): String =
    "${shadowResultName()}|${faceOrNull()?.wireName().orEmpty()}|${fieldNames().joinToString(",")}"

private fun ProductionFace.wireName(): String =
    when (this) {
        ProductionFace.MessageNew -> "message_new"
        ProductionFace.EnrichedUpdated -> "enriched_updated"
        ProductionFace.TaskStatusUpdated -> "task_status_updated"
    }

/** The conversation the message is in, as a closed set; `unknown` when the payload did not say. */
private fun Message.shadowConversationKind(): String =
    when (conversationContext?.channelKind) {
        ConversationKind.Channel -> "channel"
        ConversationKind.Joint -> "joint"
        ConversationKind.Thread -> "thread"
        ConversationKind.DirectMessage -> "dm"
        ConversationKind.Inbox -> "inbox"
        ConversationKind.System -> "system"
        ConversationKind.Task -> "task"
        null -> if (parentMessageId != null) "thread" else "unknown"
    }

private fun MessageShadowOutcome.eventAttrs(message: Message, seen: Int): Map<String, JsonPrimitive> =
    buildMap {
        val diverged = resultCategory() == ResultCategory.Diverged
        put("outcome", JsonPrimitive(if (diverged) "diverged" else "error"))
        put("shadow_result", JsonPrimitive(shadowResultName()))
        faceOrNull()?.let { put("face", JsonPrimitive(it.wireName())) }
        val fields = fieldNames()
        if (diverged) {
            put("diff_fields", JsonPrimitive(fields.joinToString(",")))
            put("diff_count", JsonPrimitive(fields.size))
        } else {
            put("error_name", JsonPrimitive(shadowResultName()))
            if (this@eventAttrs is MessageShadowOutcome.DecodeFailed) {
                put("missing_fields", JsonPrimitive(fields.joinToString(",")))
            }
        }
        put("message_id", JsonPrimitive(message.id.value))
        put("conversation_kind", JsonPrimitive(message.shadowConversationKind()))
        put("signature_seen", JsonPrimitive(seen))
        put("sample_rate", JsonPrimitive(1))
    }
