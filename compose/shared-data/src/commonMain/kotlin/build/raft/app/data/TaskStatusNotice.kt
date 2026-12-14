package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The structure of a task status line in a task's conversation ("✅ Cody moved #7 "…" to Done",
 * "Cody moved #7 to Backlog: <reason>"), carried as the system message's `actionMetadata`
 * (botiverse/slock #19041, `docs/contracts/system-notice.md`,
 * `packages/shared/src/taskStatusNotice.ts`). Facts only, no copy: a client words the line in its
 * reader's language from its own catalog.
 *
 * The row's `content` stays the record: the one English line `formatTaskStatusLine` writes. A
 * reader shows `content` ([readTaskStatusNotice] returns null) for another kind, another `version`,
 * a status it does not know, or anything it cannot read. `version` changes only for a change an
 * older reader must not misread; a new optional field does not change it, and unknown keys are
 * ignored.
 */

/** `actionMetadata.kind` of a task status line (the stored spelling; never rename it). */
const val TASK_STATUS_NOTICE_KIND: String = "task-status"

/** The metadata shape this reader knows. */
const val TASK_STATUS_NOTICE_VERSION: Int = 1

/** The statuses this version names. Any other status: the client shows `content`. */
enum class TaskStatusNoticeStatus(
    val wire: String,
    val recordLabel: String,
    val glyph: String?,
) {
    Backlog("backlog", "Backlog", null),
    Todo("todo", "Todo", "📝"),
    InProgress("in_progress", "In Progress", "🔄"),
    InReview("in_review", "In Review", "👀"),
    Done("done", "Done", "✅"),
    Closed("closed", "Closed", "🚫"),
    ;

    companion object {
        fun fromWire(value: String?): TaskStatusNoticeStatus? = entries.firstOrNull { it.wire == value }
    }
}

/** Wire status names in contract order (`TASK_STATUS_NOTICE_STATUSES`). */
val TASK_STATUS_NOTICE_STATUSES: List<String> = TaskStatusNoticeStatus.entries.map { it.wire }

/** Limits a reader enforces (past them the notice reads as invalid: the client shows `content`). */
object TaskStatusNoticeLimits {
    /** Code points of the title, as the line shows it (the Server writes its one-line summary, at most 80). */
    const val MAX_TITLE_LENGTH: Int = 500

    /** Code points of the backlog reason (one line; the write refuses more than 500). */
    const val MAX_BACKLOG_REASON_LENGTH: Int = 500

    /** Code points of the actor's fallback name. */
    const val MAX_FALLBACK_LENGTH: Int = 500

    val maxTitleLength: Int get() = MAX_TITLE_LENGTH
    val maxBacklogReasonLength: Int get() = MAX_BACKLOG_REASON_LENGTH
    val maxFallbackLength: Int get() = MAX_FALLBACK_LENGTH
}

val TASK_STATUS_NOTICE_LIMITS: TaskStatusNoticeLimits = TaskStatusNoticeLimits

/** `TaskStatusNoticeActor.kind`: only a person (`user`) or an agent (`agent`). */
enum class TaskStatusNoticeActorKind(val wire: String, val entityKind: ActionCardSpecEntityKind) {
    User("user", ActionCardSpecEntityKind.User),
    Agent("agent", ActionCardSpecEntityKind.Agent),
    ;

    companion object {
        fun fromWire(value: String?): TaskStatusNoticeActorKind? = entries.firstOrNull { it.wire == value }
    }
}

/** Who moved the task: an entity reference, named as the reader knows them now, else by [fallback]. */
data class TaskStatusNoticeActor(
    val kind: TaskStatusNoticeActorKind,
    val id: String,
    val serverId: String? = null,
    val fallback: String,
) {
    fun toEntityRef(): ActionCardSpecEntityRef =
        ActionCardSpecEntityRef(kind = kind.entityKind, id = id, serverId = serverId, fallback = fallback)
}

/** `TaskStatusNoticeMetadata` (kind and version are fixed). */
data class TaskStatusNotice(
    val taskNumber: Long,
    val actor: TaskStatusNoticeActor,
    /** The status the task moved to. */
    val status: TaskStatusNoticeStatus,
    /** The title as the line shows it. A Backlog line does not show it; it is here all the same. */
    val title: String,
    /** A move to Backlog only: what would bring the task back, one line. */
    val backlogReason: String? = null,
) {
    val kind: String get() = TASK_STATUS_NOTICE_KIND
    val version: Int get() = TASK_STATUS_NOTICE_VERSION
}

private val TaskStatusNoticeLowerUuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

private fun String.isTaskStatusLowerUuid(): Boolean = length == 36 && TaskStatusNoticeLowerUuid.matches(this)

private fun String.isTaskStatusOneLine(): Boolean =
    none { it == '\r' || it == '\n' || it == '\u0085' || it == '\u2028' || it == '\u2029' }

private fun Char.isJsTrimWhitespace(): Boolean =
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

private fun JsonElement?.boundedTaskStatusText(maxCodePoints: Int): String? {
    val value = cardString() ?: return null
    if (value.all { it.isJsTrimWhitespace() }) return null
    if (!value.isTaskStatusOneLine()) return null
    if (cardCodePoints(value) > maxCodePoints) return null
    return value
}

private fun readTaskStatusNoticeActor(value: JsonElement?): TaskStatusNoticeActor? {
    val obj = value as? JsonObject ?: return null
    val kind = TaskStatusNoticeActorKind.fromWire(obj["kind"].cardString()) ?: return null
    val id = obj["id"].cardString()?.takeIf { it.isTaskStatusLowerUuid() } ?: return null
    val rawServerId = obj["serverId"]
    val serverId =
        if (rawServerId == null) null else rawServerId.cardString()?.takeIf { it.isTaskStatusLowerUuid() } ?: return null
    val fallback = obj["fallback"].boundedTaskStatusText(TaskStatusNoticeLimits.MAX_FALLBACK_LENGTH) ?: return null
    return TaskStatusNoticeActor(kind = kind, id = id, serverId = serverId, fallback = fallback)
}

/**
 * `readTaskStatusNotice`, rule for rule: the status line's structure from a message's
 * `actionMetadata`; null for anything else, another version, a status this version does not name,
 * or a field it cannot read (the App then shows the row's `content`).
 */
fun readTaskStatusNotice(actionMetadata: JsonElement?): TaskStatusNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].cardString() != TASK_STATUS_NOTICE_KIND) return null
    val version = metadata["version"]
    if (version.cardString() != null || version.cardSafeInteger() != TASK_STATUS_NOTICE_VERSION.toLong()) return null
    val taskNumber = metadata["taskNumber"].cardSafeInteger()?.takeIf { it >= 1L } ?: return null
    val status = TaskStatusNoticeStatus.fromWire(metadata["status"].cardString()) ?: return null
    val actor = readTaskStatusNoticeActor(metadata["actor"]) ?: return null
    val title = metadata["title"].boundedTaskStatusText(TaskStatusNoticeLimits.MAX_TITLE_LENGTH) ?: return null
    val rawBacklogReason = metadata["backlogReason"]
    val backlogReason =
        if (rawBacklogReason == null) {
            null
        } else {
            if (status != TaskStatusNoticeStatus.Backlog) return null
            rawBacklogReason.boundedTaskStatusText(TaskStatusNoticeLimits.MAX_BACKLOG_REASON_LENGTH) ?: return null
        }
    return TaskStatusNotice(
        taskNumber = taskNumber,
        actor = actor,
        status = status,
        title = title,
        backlogReason = backlogReason,
    )
}

/**
 * The glyph a status line opens with, the same in every language (the record's: "✅" for Done);
 * null for Backlog, whose line has none.
 */
fun taskStatusNoticeGlyph(status: TaskStatusNoticeStatus): String? = status.glyph

/** [taskStatusNoticeGlyph] by wire status name; null for Backlog or an unknown status. */
fun taskStatusNoticeGlyph(status: String): String? = TaskStatusNoticeStatus.fromWire(status)?.glyph

/** The row's `content` for this structure: the English record line, the actor by fallback. */
fun taskStatusNoticeEnglish(notice: TaskStatusNotice): String {
    val actorName = notice.actor.fallback
    if (notice.status == TaskStatusNoticeStatus.Backlog) {
        return if (notice.backlogReason != null) {
            "$actorName moved #${notice.taskNumber} to ${notice.status.recordLabel}: ${notice.backlogReason}"
        } else {
            "$actorName moved #${notice.taskNumber} to ${notice.status.recordLabel}"
        }
    }
    val glyph = taskStatusNoticeGlyph(notice.status) ?: "📝"
    return "$glyph $actorName moved #${notice.taskNumber} \"${notice.title}\" to ${notice.status.recordLabel}"
}

// ---------------------------------------------------------------------------
// Back to JSON (the projected message's metadata string, and the shared vectors' `parsed`).

/** The actor reference as the shared reader returns it. */
fun TaskStatusNoticeActor.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(kind.wire))
            put("id", JsonPrimitive(id))
            serverId?.let { put("serverId", JsonPrimitive(it)) }
            put("fallback", JsonPrimitive(fallback))
        }
    )

/** The notice as its metadata JSON (`{kind, version, taskNumber, actor, status, title, backlogReason?}`). */
fun TaskStatusNotice.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(TASK_STATUS_NOTICE_KIND))
            put("version", JsonPrimitive(TASK_STATUS_NOTICE_VERSION))
            put("taskNumber", JsonPrimitive(taskNumber))
            put("actor", actor.toJsonObject())
            put("status", JsonPrimitive(status.wire))
            put("title", JsonPrimitive(title))
            backlogReason?.let { put("backlogReason", JsonPrimitive(it)) }
        }
    )

/*
 * The notice travels on a projected message as one metadata string (its JSON, as read), like a
 * generic system notice (SystemNotice.kt), and is read back where the line is drawn and grouped.
 */
private const val TaskStatusNoticeMetadataKey = "taskStatusNotice.json"

/** Whether [key] is the notice's metadata string (left out of a system line's details). */
@RaftCoreInternalApi fun isTaskStatusNoticeMetadataKey(key: String): Boolean = key == TaskStatusNoticeMetadataKey

/** The metadata string a task status notice projects to. */
fun TaskStatusNotice.toMessageMetadata(): Map<String, String> = mapOf(TaskStatusNoticeMetadataKey to toJsonObject().toString())

/** The notice a projected message's metadata carries; null for any other message (or one that no longer reads). */
fun taskStatusNoticeOf(metadata: Map<String, String>): TaskStatusNotice? {
    val json = metadata[TaskStatusNoticeMetadataKey] ?: return null
    return readTaskStatusNotice(runCatching { Json.parseToJsonElement(json) }.getOrNull())
}
