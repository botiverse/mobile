package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnRefusalCategory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/*
 * The structure of a Worker's ended / undelegated record (`system_subtype` `worker.ended`),
 * carried as the system message's `actionMetadata` (botiverse/slock #19399,
 * `docs/contracts/system-notice.md`, `packages/shared/src/workerEndedNotice.ts`).
 * Facts only, no copy: a client words the line in its reader's language from its own catalog.
 *
 * The row's `content` stays the exact English record and `systemParts` stays intact. A reader
 * shows `content` ([readWorkerEndedNotice] returns null) for another kind, another `version`,
 * an unknown event or end reason, or anything it cannot read. Unknown keys are ignored.
 */

/** `actionMetadata.kind` of a Worker ended/undelegated record (stored spelling; never rename). */
const val WORKER_ENDED_NOTICE_KIND: String = "worker-ended"

/** The metadata shape this reader knows. */
const val WORKER_ENDED_NOTICE_VERSION: Int = 1

/** Limits a reader enforces (past them the notice reads as invalid: the client shows `content`). */
object WorkerEndedNoticeLimits {
    /** Code points of the Worker name (`w3`, ...). */
    const val MAX_WORKER_LENGTH: Int = 64

    /** Code points of a bare handle (`parent.fallback`, `stoppedBy`, `waitingOn`). */
    const val MAX_HANDLE_LENGTH: Int = 500

    /** Code points of the bounded ending note text. */
    const val MAX_NOTE_LENGTH: Int = 500

    val maxWorkerLength: Int get() = MAX_WORKER_LENGTH
    val maxHandleLength: Int get() = MAX_HANDLE_LENGTH
    val maxNoteLength: Int get() = MAX_NOTE_LENGTH
}

val WORKER_ENDED_NOTICE_LIMITS: WorkerEndedNoticeLimits = WorkerEndedNoticeLimits

/** Closed set of Worker end reasons (`WORKER_EVENT_END_REASONS` in shared `workerConstants.ts`). */
enum class WorkerEndedNoticeEndReason(val wire: String) {
    Exited("exited"),
    Stopped("stopped"),
    ParentRestarted("parent_restarted"),
    DaemonShutdown("daemon_shutdown"),
    StartFailed("start_failed"),
    Done("done"),
    CouldNotFinish("could_not_finish"),
    WaitingOn("waiting_on"),
    StoppedBy("stopped_by"),
    StoppedByPerson("stopped_by_person"),
    Expired("expired"),
    TurnFailed("turn_failed"),
    ;

    companion object {
        fun fromWire(value: String?): WorkerEndedNoticeEndReason? = entries.firstOrNull { it.wire == value }
    }
}

/** The parent agent whose Worker ended or handed back the conversation (`kind` is always `"agent"`). */
data class WorkerEndedNoticeParent(
    val id: String,
    val serverId: String? = null,
    val fallback: String,
) {
    val kind: String get() = "agent"

    fun toJsonObject(): JsonObject =
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive("agent"))
                put("id", JsonPrimitive(id))
                serverId?.let { put("serverId", JsonPrimitive(it)) }
                put("fallback", JsonPrimitive(fallback))
            }
        )
}

/** `WorkerEndedNoticeMetadata` (kind and version are fixed). */
sealed interface WorkerEndedNotice {
    val kind: String get() = WORKER_ENDED_NOTICE_KIND
    val version: Int get() = WORKER_ENDED_NOTICE_VERSION
    val event: String
    val worker: String
    val parent: WorkerEndedNoticeParent

    fun toJsonObject(): JsonObject

    /** A Worker finished, paused waiting on someone, or stopped (`event: "ended"`). */
    data class Ended(
        override val worker: String,
        override val parent: WorkerEndedNoticeParent,
        val reason: WorkerEndedNoticeEndReason,
        /** Bare handle without `@`; valid only for `stopped_by` / `stopped_by_person`. */
        val stoppedBy: String? = null,
        /** Bare handle without `@`; valid only for `waiting_on`. */
        val waitingOn: String? = null,
        /** Set to `"ModelRefusedError"` when `reason == TurnFailed` was caused by a safety check. */
        val failureClass: String? = null,
        /** Optional closed safety-policy category; valid only when [failureClass] == `"ModelRefusedError"`. */
        val refusalCategory: AgentFailedTurnRefusalCategory? = null,
        /** Non-negative safe integer duration in milliseconds. */
        val durationMs: Long,
        /** Bounded ending note text (multiline allowed, <= 500 code points); null when no note. */
        val note: String? = null,
        /** True when the note was cut at [WorkerEndedNoticeLimits.MAX_NOTE_LENGTH]; valid only when [note] != null. */
        val noteTruncated: Boolean = false,
        /** Non-negative safe integer count of messages handed back to the parent. */
        val handedBack: Long,
    ) : WorkerEndedNotice {
        override val event: String get() = "ended"

        override fun toJsonObject(): JsonObject =
            JsonObject(
                buildMap {
                    put("kind", JsonPrimitive(WORKER_ENDED_NOTICE_KIND))
                    put("version", JsonPrimitive(WORKER_ENDED_NOTICE_VERSION))
                    put("event", JsonPrimitive("ended"))
                    put("worker", JsonPrimitive(worker))
                    put("parent", parent.toJsonObject())
                    put("reason", JsonPrimitive(reason.wire))
                    stoppedBy?.let { put("stoppedBy", JsonPrimitive(it)) }
                    waitingOn?.let { put("waitingOn", JsonPrimitive(it)) }
                    failureClass?.let { put("failureClass", JsonPrimitive(it)) }
                    refusalCategory?.let { put("refusalCategory", JsonPrimitive(it.wireValue)) }
                    put("durationMs", JsonPrimitive(durationMs))
                    note?.let { put("note", JsonPrimitive(it)) }
                    if (noteTruncated) put("noteTruncated", JsonPrimitive(true))
                    put("handedBack", JsonPrimitive(handedBack))
                }
            )
    }

    /** A Worker handed a conversation back (`event: "undelegated"`). */
    data class Undelegated(
        override val worker: String,
        override val parent: WorkerEndedNoticeParent,
        /** Non-negative safe integer duration the Worker held the conversation; null when unknown. */
        val heldMs: Long? = null,
    ) : WorkerEndedNotice {
        override val event: String get() = "undelegated"

        override fun toJsonObject(): JsonObject =
            JsonObject(
                buildMap {
                    put("kind", JsonPrimitive(WORKER_ENDED_NOTICE_KIND))
                    put("version", JsonPrimitive(WORKER_ENDED_NOTICE_VERSION))
                    put("event", JsonPrimitive("undelegated"))
                    put("worker", JsonPrimitive(worker))
                    put("parent", parent.toJsonObject())
                    heldMs?.let { put("heldMs", JsonPrimitive(it)) }
                }
            )
    }
}

private val WorkerEndedLowerUuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

private fun String.isWorkerEndedLowerUuid(): Boolean = length == 36 && WorkerEndedLowerUuid.matches(this)

private fun String.isWorkerEndedOneLine(): Boolean =
    none { it == '\r' || it == '\n' || it == '\u0085' || it == '\u2028' || it == '\u2029' }

private fun Char.isWorkerEndedJsWhitespace(): Boolean =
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

private fun JsonElement?.boundedWorkerName(): String? {
    val value = cardString() ?: return null
    if (value.isEmpty()) return null
    if (value.any { it.isWorkerEndedJsWhitespace() }) return null
    if ('\u0000' in value) return null
    if (!value.isWorkerEndedOneLine()) return null
    if (cardCodePoints(value) > WorkerEndedNoticeLimits.MAX_WORKER_LENGTH) return null
    return value
}

private fun JsonElement?.boundedWorkerHandle(): String? {
    val value = cardString() ?: return null
    if (value.all { it.isWorkerEndedJsWhitespace() }) return null
    if (value.dropWhile { it.isWorkerEndedJsWhitespace() }.startsWith("@")) return null
    if ('\u0000' in value) return null
    if (!value.isWorkerEndedOneLine()) return null
    if (cardCodePoints(value) > WorkerEndedNoticeLimits.MAX_HANDLE_LENGTH) return null
    return value
}

private fun JsonElement?.boundedWorkerNote(): String? {
    val value = cardString() ?: return null
    if (value.all { it.isWorkerEndedJsWhitespace() }) return null
    if ('\u0000' in value) return null
    if (cardCodePoints(value) > WorkerEndedNoticeLimits.MAX_NOTE_LENGTH) return null
    return value
}

private fun JsonElement?.nonNegWorkerSafeInt(): Long? {
    if (cardString() != null) return null
    return cardSafeInteger()?.takeIf { it >= 0L }
}

private fun readWorkerEndedParent(value: JsonElement?): WorkerEndedNoticeParent? {
    val obj = value as? JsonObject ?: return null
    if (obj["kind"].cardString() != "agent") return null
    val id = obj["id"].cardString()?.takeIf { it.isWorkerEndedLowerUuid() } ?: return null
    val rawServerId = obj["serverId"]
    val serverId =
        if (rawServerId == null) null else rawServerId.cardString()?.takeIf { it.isWorkerEndedLowerUuid() } ?: return null
    val fallback = obj["fallback"].boundedWorkerHandle() ?: return null
    return WorkerEndedNoticeParent(id = id, serverId = serverId, fallback = fallback)
}

/**
 * `readWorkerEndedNotice`, rule for rule: the Worker ended / undelegated record's structure from
 * a message's `actionMetadata`; null for anything else, another version, an unknown event or end
 * reason, or a field it cannot read (the App then shows the row's `content`).
 */
fun readWorkerEndedNotice(actionMetadata: JsonElement?): WorkerEndedNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].cardString() != WORKER_ENDED_NOTICE_KIND) return null
    val version = metadata["version"]
    if (version.cardString() != null || version.cardSafeInteger() != WORKER_ENDED_NOTICE_VERSION.toLong()) return null
    val event = metadata["event"].cardString() ?: return null
    val worker = metadata["worker"].boundedWorkerName() ?: return null
    val parent = readWorkerEndedParent(metadata["parent"]) ?: return null

    if (event == "undelegated") {
        val rawHeldMs = metadata["heldMs"]
        val heldMs =
            if (rawHeldMs == null) {
                null
            } else {
                rawHeldMs.nonNegWorkerSafeInt() ?: return null
            }
        return WorkerEndedNotice.Undelegated(
            worker = worker,
            parent = parent,
            heldMs = heldMs,
        )
    }

    if (event != "ended") return null
    val reason = WorkerEndedNoticeEndReason.fromWire(metadata["reason"].cardString()) ?: return null
    val rawStoppedBy = metadata["stoppedBy"]
    val stoppedBy =
        if (rawStoppedBy == null) {
            null
        } else {
            if (reason != WorkerEndedNoticeEndReason.StoppedBy && reason != WorkerEndedNoticeEndReason.StoppedByPerson) return null
            rawStoppedBy.boundedWorkerHandle() ?: return null
        }
    val rawWaitingOn = metadata["waitingOn"]
    val waitingOn =
        if (rawWaitingOn == null) {
            null
        } else {
            if (reason != WorkerEndedNoticeEndReason.WaitingOn) return null
            rawWaitingOn.boundedWorkerHandle() ?: return null
        }
    val rawFailureClass = metadata["failureClass"]
    val failureClass =
        if (rawFailureClass == null) {
            null
        } else {
            val value = rawFailureClass.cardString() ?: return null
            if (reason != WorkerEndedNoticeEndReason.TurnFailed || value != AgentFailedTurnFailureClass.ModelRefusedError.wireValue) {
                return null
            }
            value
        }
    val rawRefusalCategory = metadata["refusalCategory"]
    val refusalCategory =
        if (rawRefusalCategory == null) {
            null
        } else {
            if (failureClass != AgentFailedTurnFailureClass.ModelRefusedError.wireValue) return null
            AgentFailedTurnRefusalCategory.fromWireOrNull(rawRefusalCategory.cardString()) ?: return null
        }
    val durationMs = metadata["durationMs"].nonNegWorkerSafeInt() ?: return null
    val rawNote = metadata["note"]
    val note =
        if (rawNote == null) {
            null
        } else {
            rawNote.boundedWorkerNote() ?: return null
        }
    val rawNoteTruncated = metadata["noteTruncated"]
    val noteTruncated =
        if (rawNoteTruncated == null) {
            false
        } else {
            val boolVal = (rawNoteTruncated as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            if (boolVal != true || note == null) return null
            true
        }
    val handedBack = metadata["handedBack"].nonNegWorkerSafeInt() ?: return null

    return WorkerEndedNotice.Ended(
        worker = worker,
        parent = parent,
        reason = reason,
        stoppedBy = stoppedBy,
        waitingOn = waitingOn,
        failureClass = failureClass,
        refusalCategory = refusalCategory,
        durationMs = durationMs,
        note = note,
        noteTruncated = noteTruncated,
        handedBack = handedBack,
    )
}

private fun formatEnglishWorkerEndedDuration(ms: Long): String {
    val roundedMinutes = ms / 60_000L + if (ms % 60_000L >= 30_000L) 1L else 0L
    val minutes = maxOf(1L, roundedMinutes)
    val hours = minutes / 60L
    val rest = minutes % 60L
    if (hours == 0L) return "${rest}m"
    return if (rest == 0L) "${hours}h" else "${hours}h${rest}m"
}

private fun englishWorkerEndedReason(
    reason: WorkerEndedNoticeEndReason,
    stoppedBy: String?,
    parentMention: String,
    failureClass: String? = null,
    refusalCategory: AgentFailedTurnRefusalCategory? = null,
): String =
    when (reason) {
        WorkerEndedNoticeEndReason.Expired -> "expired"
        WorkerEndedNoticeEndReason.StoppedByPerson,
        WorkerEndedNoticeEndReason.StoppedBy ->
            if (stoppedBy != null) "stopped by @$stoppedBy" else "stopped by a person"
        WorkerEndedNoticeEndReason.Stopped -> "stopped by $parentMention"
        WorkerEndedNoticeEndReason.ParentRestarted -> "$parentMention restarted"
        WorkerEndedNoticeEndReason.DaemonShutdown -> "the Computer shut down"
        WorkerEndedNoticeEndReason.StartFailed -> "it couldn't start"
        WorkerEndedNoticeEndReason.CouldNotFinish -> "it couldn't finish"
        WorkerEndedNoticeEndReason.Done,
        WorkerEndedNoticeEndReason.WaitingOn,
        WorkerEndedNoticeEndReason.Exited -> "it hit an error"
        WorkerEndedNoticeEndReason.TurnFailed ->
            if (failureClass == AgentFailedTurnFailureClass.ModelRefusedError.wireValue) {
                when (refusalCategory) {
                    AgentFailedTurnRefusalCategory.Cyber -> "blocked by a cybersecurity safety check"
                    AgentFailedTurnRefusalCategory.Bio -> "blocked by a biosecurity safety check"
                    null -> "blocked by a safety check"
                }
            } else {
                "it hit an error"
            }
    }

/** The row's `content` for this structure: the exact English record line, the parent by fallback. */
fun workerEndedNoticeEnglish(notice: WorkerEndedNotice): String {
    val parent = "@${notice.parent.fallback}"
    return when (notice) {
        is WorkerEndedNotice.Undelegated -> {
            val held = notice.heldMs?.let { " after ${formatEnglishWorkerEndedDuration(it)}" }.orEmpty()
            "Worker ${notice.worker} of $parent handed this conversation back$held. $parent answers here again."
        }
        is WorkerEndedNotice.Ended -> {
            val duration = formatEnglishWorkerEndedDuration(notice.durationMs)
            val noteText =
                when {
                    notice.note == null -> "no note"
                    notice.noteTruncated ->
                        "${notice.note}\u2026 (cut at ${WorkerEndedNoticeLimits.MAX_NOTE_LENGTH} characters; the full note went to $parent)"
                    else -> notice.note
                }
            val head =
                when (notice.reason) {
                    WorkerEndedNoticeEndReason.Done ->
                        "Worker ${notice.worker} of $parent finished (ran $duration): $noteText"
                    WorkerEndedNoticeEndReason.CouldNotFinish ->
                        "Worker ${notice.worker} of $parent could not finish (ran $duration): $noteText"
                    WorkerEndedNoticeEndReason.WaitingOn ->
                        "Worker ${notice.worker} of $parent paused, waiting on ${notice.waitingOn?.let { "@$it" } ?: "someone else"} (ran $duration): $noteText"
                    else ->
                        "Worker ${notice.worker} of $parent stopped (${englishWorkerEndedReason(notice.reason, notice.stoppedBy, parent, notice.failureClass, notice.refusalCategory)}) after $duration: $noteText"
                }
            val handedBack =
                if (notice.handedBack > 0L) {
                    " · ${notice.handedBack} ${if (notice.handedBack == 1L) "message" else "messages"} handed back to $parent"
                } else {
                    ""
                }
            "$head$handedBack"
        }
    }
}

private const val WorkerEndedNoticeMetadataKey = "workerEndedNotice.json"

/** Whether [key] is the notice's metadata string (left out of a system line's details). */
@RaftCoreInternalApi fun isWorkerEndedNoticeMetadataKey(key: String): Boolean = key == WorkerEndedNoticeMetadataKey

/** The metadata string a worker-ended notice projects to. */
fun WorkerEndedNotice.toMessageMetadata(): Map<String, String> =
    mapOf(WorkerEndedNoticeMetadataKey to toJsonObject().toString())

/** The notice a projected message's metadata carries; null for any other message (or one that no longer reads). */
fun workerEndedNoticeOf(metadata: Map<String, String>): WorkerEndedNotice? {
    val json = metadata[WorkerEndedNoticeMetadataKey] ?: return null
    return readWorkerEndedNotice(runCatching { Json.parseToJsonElement(json) }.getOrNull())
}
