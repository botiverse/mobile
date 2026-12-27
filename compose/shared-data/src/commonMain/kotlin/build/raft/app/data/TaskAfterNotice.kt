package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/*
 * The structure of a task dependency line in a task's conversation (`actionMetadata.kind`:
 * `"task-after"`, botiverse/slock `#19962` / `#19969`, `packages/shared/src/taskAfterNotice.ts`).
 * Facts only: clients render the sentence in the reader's language while the stored `content`
 * remains the English record.
 *
 * A reader returns null (falling back to stored `content`) for another kind, another version,
 * an unknown event, or any invalid/unexpected field.
 */

/** `actionMetadata.kind` of a task dependency line (stored wire spelling; never rename). */
const val TASK_AFTER_NOTICE_KIND: String = "task-after"

/** Metadata shape version this reader supports. */
const val TASK_AFTER_NOTICE_VERSION: Int = 1

/** What happened to the dependency of the task whose conversation received this notice. */
enum class TaskAfterNoticeEvent(val wire: String) {
    Unblocked("unblocked"),
    Closed("closed"),
    Deleted("deleted"),
    Added("added"),
    Removed("removed"),
    ;

    companion object {
        fun fromWire(value: String?): TaskAfterNoticeEvent? = entries.firstOrNull { it.wire == value }
    }
}

/** Limits enforced by [readTaskAfterNotice] (matching `TASK_AFTER_NOTICE_LIMITS`). */
object TaskAfterNoticeLimits {
    const val MAX_TITLE_LENGTH: Int = 500
    const val MAX_FALLBACK_LENGTH: Int = 500
}

/** `TaskAfterNoticeActor.kind`: only a person (`user`) or an agent (`agent`). */
enum class TaskAfterNoticeActorKind(val wire: String, val entityKind: ActionCardSpecEntityKind) {
    User("user", ActionCardSpecEntityKind.User),
    Agent("agent", ActionCardSpecEntityKind.Agent),
    ;

    companion object {
        fun fromWire(value: String?): TaskAfterNoticeActorKind? = entries.firstOrNull { it.wire == value }
    }
}

/** Who added or removed the dependency (resolved from local roster first, else [fallback]). */
data class TaskAfterNoticeActor(
    val kind: TaskAfterNoticeActorKind,
    val id: String,
    val fallback: String,
) {
    fun toEntityRef(): ActionCardSpecEntityRef =
        ActionCardSpecEntityRef(kind = kind.entityKind, id = id, serverId = null, fallback = fallback)
}

/** Parsed `task-after` v1 notice structure. */
data class TaskAfterNotice(
    val event: TaskAfterNoticeEvent,
    val taskNumber: Long,
    val title: String,
    val afterTaskNumber: Long,
    val afterTitle: String,
    val actor: TaskAfterNoticeActor? = null,
    val canStart: Boolean = false,
) {
    val kind: String get() = TASK_AFTER_NOTICE_KIND
    val version: Int get() = TASK_AFTER_NOTICE_VERSION
}

private val TaskAfterNoticeLowerUuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

private fun String.isTaskAfterLowerUuid(): Boolean = length == 36 && TaskAfterNoticeLowerUuid.matches(this)

private fun String.isTaskAfterOneLine(): Boolean =
    none { it == '\r' || it == '\n' || it == '\u0085' || it == '\u2028' || it == '\u2029' }

private fun Char.isTaskAfterJsTrimWhitespace(): Boolean =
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

private fun JsonElement?.boundedTaskAfterText(maxCodePoints: Int): String? {
    val value = cardString() ?: return null
    if (value.all { it.isTaskAfterJsTrimWhitespace() }) return null
    if (!value.isTaskAfterOneLine()) return null
    if (cardCodePoints(value) > maxCodePoints) return null
    return value
}

private fun readTaskAfterNoticeActor(value: JsonElement?): TaskAfterNoticeActor? {
    val obj = value as? JsonObject ?: return null
    val kind = TaskAfterNoticeActorKind.fromWire(obj["kind"].cardString()) ?: return null
    val id = obj["id"].cardString()?.takeIf { it.isTaskAfterLowerUuid() } ?: return null
    val fallback = obj["fallback"].boundedTaskAfterText(TaskAfterNoticeLimits.MAX_FALLBACK_LENGTH) ?: return null
    return TaskAfterNoticeActor(kind = kind, id = id, fallback = fallback)
}

/**
 * `readTaskAfterNotice`, rule for rule matching `packages/shared/src/taskAfterNotice.ts`:
 * returns null for any other kind/version, unknown event, invalid actor/canStart combination, or
 * malformed text/numbers (clients then display the stored English `content`).
 */
fun readTaskAfterNotice(actionMetadata: JsonElement?): TaskAfterNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].cardString() != TASK_AFTER_NOTICE_KIND) return null
    val version = metadata["version"]
    if (version.cardString() != null || version.cardSafeInteger() != TASK_AFTER_NOTICE_VERSION.toLong()) return null
    val event = TaskAfterNoticeEvent.fromWire(metadata["event"].cardString()) ?: return null
    val taskNumber = metadata["taskNumber"].cardSafeInteger()?.takeIf { it >= 1L } ?: return null
    val afterTaskNumber = metadata["afterTaskNumber"].cardSafeInteger()?.takeIf { it >= 1L } ?: return null
    val title = metadata["title"].boundedTaskAfterText(TaskAfterNoticeLimits.MAX_TITLE_LENGTH) ?: return null
    val afterTitle = metadata["afterTitle"].boundedTaskAfterText(TaskAfterNoticeLimits.MAX_TITLE_LENGTH) ?: return null
    val actorPresent = "actor" in metadata
    val actor =
        when (event) {
            TaskAfterNoticeEvent.Added,
            TaskAfterNoticeEvent.Removed -> readTaskAfterNoticeActor(metadata["actor"]) ?: return null
            else -> {
                if (actorPresent) return null
                null
            }
        }
    val canStartPresent = "canStart" in metadata
    val canStart =
        if (!canStartPresent) {
            false
        } else {
            val rawCanStart = metadata["canStart"] as? JsonPrimitive ?: return null
            if (rawCanStart.isString || rawCanStart.booleanOrNull != true || event != TaskAfterNoticeEvent.Deleted) {
                return null
            }
            true
        }
    return TaskAfterNotice(
        event = event,
        taskNumber = taskNumber,
        title = title,
        afterTaskNumber = afterTaskNumber,
        afterTitle = afterTitle,
        actor = actor,
        canStart = canStart,
    )
}

/** English record sentence for [notice] (matching `taskAfterNoticeEnglish` first line). */
fun taskAfterNoticeEnglish(notice: TaskAfterNotice): String {
    val n = notice.taskNumber
    val a = notice.afterTaskNumber
    return when (notice.event) {
        TaskAfterNoticeEvent.Unblocked ->
            "\uD83D\uDD13 #$a \"${notice.afterTitle}\" is done, so #$n \"${notice.title}\" can start."
        TaskAfterNoticeEvent.Closed ->
            "\u26D4 #$a \"${notice.afterTitle}\" was closed without being done. #$n \"${notice.title}\" still starts after it and can't start: remove the dependency or close #$n."
        TaskAfterNoticeEvent.Deleted ->
            if (notice.canStart) {
                "\uD83D\uDDD1\uFE0F #$a \"${notice.afterTitle}\" was deleted, so #$n \"${notice.title}\" no longer starts after it. #$n can start."
            } else {
                "\uD83D\uDDD1\uFE0F #$a \"${notice.afterTitle}\" was deleted, so #$n \"${notice.title}\" no longer starts after it."
            }
        TaskAfterNoticeEvent.Added ->
            "${notice.actor!!.fallback} set #$n to start after #$a \"${notice.afterTitle}\"."
        TaskAfterNoticeEvent.Removed ->
            "${notice.actor!!.fallback} removed it: #$n no longer starts after #$a \"${notice.afterTitle}\"."
    }
}

fun TaskAfterNoticeActor.toJsonObject(): JsonObject =
    JsonObject(
        mapOf(
            "kind" to JsonPrimitive(kind.wire),
            "id" to JsonPrimitive(id),
            "fallback" to JsonPrimitive(fallback),
        )
    )

fun TaskAfterNotice.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(TASK_AFTER_NOTICE_KIND))
            put("version", JsonPrimitive(TASK_AFTER_NOTICE_VERSION))
            put("event", JsonPrimitive(event.wire))
            put("taskNumber", JsonPrimitive(taskNumber))
            put("title", JsonPrimitive(title))
            put("afterTaskNumber", JsonPrimitive(afterTaskNumber))
            put("afterTitle", JsonPrimitive(afterTitle))
            actor?.let { put("actor", it.toJsonObject()) }
            if (canStart) put("canStart", JsonPrimitive(true))
        }
    )

private const val TaskAfterNoticeMetadataKey = "taskAfterNotice.json"

/** Whether [key] is the notice's projected metadata string (excluded from raw system details). */
@RaftCoreInternalApi fun isTaskAfterNoticeMetadataKey(key: String): Boolean = key == TaskAfterNoticeMetadataKey

/** Projects [this] notice onto a message's metadata map. */
fun TaskAfterNotice.toMessageMetadata(): Map<String, String> = mapOf(TaskAfterNoticeMetadataKey to toJsonObject().toString())

/** Reads the [TaskAfterNotice] carried on a projected message's metadata map, or null. */
fun taskAfterNoticeOf(metadata: Map<String, String>): TaskAfterNotice? {
    val json = metadata[TaskAfterNoticeMetadataKey] ?: return null
    return readTaskAfterNotice(runCatching { Json.parseToJsonElement(json) }.getOrNull())
}
