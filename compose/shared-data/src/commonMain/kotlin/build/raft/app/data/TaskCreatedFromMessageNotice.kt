package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The structure of a task-created-from-message line in a source message's thread
 * ("📌 Alice created #general:#7 \"Fix login\" from this message", or multiple tasks
 * "📌 Alice created #general:#7 \"One\", #general:#8 \"Two\" from this message", or DM "#7"),
 * carried as the system message's `actionMetadata` (botiverse/slock #19394,
 * `docs/contracts/system-notice.md`, `packages/shared/src/taskCreatedFromMessageNotice.ts`).
 * Facts only, no copy: a client words the line in its reader's language from its own catalog.
 *
 * The row's `content` stays the exact English record. A reader shows `content`
 * ([readTaskCreatedFromMessageNotice] returns null) for another kind, another `version`, or
 * anything it cannot read. Unknown keys are ignored.
 */

/** `actionMetadata.kind` of a task-created-from-message line (stored spelling; never rename it). */
const val TASK_CREATED_FROM_MESSAGE_NOTICE_KIND: String = "task-created-from-message"

/** The metadata shape this reader knows. */
const val TASK_CREATED_FROM_MESSAGE_NOTICE_VERSION: Int = 1

/** Limits a reader enforces (past them the notice reads as invalid: the client shows `content`). */
object TaskCreatedFromMessageNoticeLimits {
    /** Maximum number of tasks carried in a single created-from-message notice. */
    const val MAX_TASKS: Int = 50

    /** Code points of each task title. */
    const val MAX_TITLE_LENGTH: Int = 500

    /** Code points of the channel name (without leading `#`), omitted for DMs. */
    const val MAX_CHANNEL_NAME_LENGTH: Int = 500

    /** Code points of the actor's fallback display name. */
    const val MAX_FALLBACK_LENGTH: Int = 500

    val maxTasks: Int get() = MAX_TASKS
    val maxTitleLength: Int get() = MAX_TITLE_LENGTH
    val maxChannelNameLength: Int get() = MAX_CHANNEL_NAME_LENGTH
    val maxFallbackLength: Int get() = MAX_FALLBACK_LENGTH
}

val TASK_CREATED_FROM_MESSAGE_NOTICE_LIMITS: TaskCreatedFromMessageNoticeLimits = TaskCreatedFromMessageNoticeLimits

/** `TaskCreatedFromMessageNoticeActor.kind`: only a person (`user`) or an agent (`agent`). */
enum class TaskCreatedFromMessageNoticeActorKind(val wire: String, val entityKind: ActionCardSpecEntityKind) {
    User("user", ActionCardSpecEntityKind.User),
    Agent("agent", ActionCardSpecEntityKind.Agent),
    ;

    companion object {
        fun fromWire(value: String?): TaskCreatedFromMessageNoticeActorKind? = entries.firstOrNull { it.wire == value }
    }
}

/** Who created the task(s): an entity reference, named as the reader knows them now, else by [fallback]. */
data class TaskCreatedFromMessageNoticeActor(
    val kind: TaskCreatedFromMessageNoticeActorKind,
    val id: String,
    val serverId: String? = null,
    val fallback: String,
) {
    fun toEntityRef(): ActionCardSpecEntityRef =
        ActionCardSpecEntityRef(kind = kind.entityKind, id = id, serverId = serverId, fallback = fallback)
}

/** One task created from the source message. */
data class TaskCreatedFromMessageNoticeItem(
    val taskNumber: Long,
    val title: String,
)

/** `TaskCreatedFromMessageNoticeMetadata` (kind and version are fixed). */
data class TaskCreatedFromMessageNotice(
    val actor: TaskCreatedFromMessageNoticeActor,
    /** Channel name without leading `#` (`#general:#7`); null for DM tasks (`#7`). */
    val channelName: String? = null,
    /** Non-empty list of tasks created from this message, in creation order. */
    val tasks: List<TaskCreatedFromMessageNoticeItem>,
) {
    val kind: String get() = TASK_CREATED_FROM_MESSAGE_NOTICE_KIND
    val version: Int get() = TASK_CREATED_FROM_MESSAGE_NOTICE_VERSION
}

private val TaskCreatedLowerUuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

private fun String.isTaskCreatedLowerUuid(): Boolean = length == 36 && TaskCreatedLowerUuid.matches(this)

private fun String.isTaskCreatedOneLine(): Boolean =
    none { it == '\r' || it == '\n' || it == '\u0085' || it == '\u2028' || it == '\u2029' }

private fun Char.isTaskCreatedJsWhitespace(): Boolean =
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

private fun JsonElement?.boundedTaskCreatedText(maxCodePoints: Int): String? {
    val value = cardString() ?: return null
    if (value.all { it.isTaskCreatedJsWhitespace() }) return null
    if (!value.isTaskCreatedOneLine()) return null
    if (cardCodePoints(value) > maxCodePoints) return null
    return value
}

private fun JsonElement?.boundedTaskCreatedChannelName(maxCodePoints: Int): String? {
    val value = boundedTaskCreatedText(maxCodePoints) ?: return null
    if (value.dropWhile { it.isTaskCreatedJsWhitespace() }.startsWith("#")) return null
    return value
}

private fun readTaskCreatedActor(value: JsonElement?): TaskCreatedFromMessageNoticeActor? {
    val obj = value as? JsonObject ?: return null
    val kind = TaskCreatedFromMessageNoticeActorKind.fromWire(obj["kind"].cardString()) ?: return null
    val id = obj["id"].cardString()?.takeIf { it.isTaskCreatedLowerUuid() } ?: return null
    val rawServerId = obj["serverId"]
    val serverId =
        if (rawServerId == null) null else rawServerId.cardString()?.takeIf { it.isTaskCreatedLowerUuid() } ?: return null
    val fallback = obj["fallback"].boundedTaskCreatedText(TaskCreatedFromMessageNoticeLimits.MAX_FALLBACK_LENGTH) ?: return null
    return TaskCreatedFromMessageNoticeActor(kind = kind, id = id, serverId = serverId, fallback = fallback)
}

private fun readTaskCreatedItem(value: JsonElement?): TaskCreatedFromMessageNoticeItem? {
    val obj = value as? JsonObject ?: return null
    val rawNumber = obj["taskNumber"]
    if (rawNumber.cardString() != null) return null
    val taskNumber = rawNumber.cardSafeInteger()?.takeIf { it >= 1L } ?: return null
    val title = obj["title"].boundedTaskCreatedText(TaskCreatedFromMessageNoticeLimits.MAX_TITLE_LENGTH) ?: return null
    return TaskCreatedFromMessageNoticeItem(taskNumber = taskNumber, title = title)
}

/**
 * `readTaskCreatedFromMessageNotice`, rule for rule: the created-from-message line's structure
 * from a message's `actionMetadata`; null for anything else, another version, or a field it
 * cannot read (the App then shows the row's `content`).
 */
fun readTaskCreatedFromMessageNotice(actionMetadata: JsonElement?): TaskCreatedFromMessageNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].cardString() != TASK_CREATED_FROM_MESSAGE_NOTICE_KIND) return null
    val version = metadata["version"]
    if (version.cardString() != null || version.cardSafeInteger() != TASK_CREATED_FROM_MESSAGE_NOTICE_VERSION.toLong()) return null
    val actor = readTaskCreatedActor(metadata["actor"]) ?: return null
    val rawChannelName = metadata["channelName"]
    val channelName =
        if (rawChannelName == null) {
            null
        } else {
            rawChannelName.boundedTaskCreatedChannelName(TaskCreatedFromMessageNoticeLimits.MAX_CHANNEL_NAME_LENGTH) ?: return null
        }
    val rawTasks = metadata["tasks"] as? JsonArray ?: return null
    if (rawTasks.isEmpty() || rawTasks.size > TaskCreatedFromMessageNoticeLimits.MAX_TASKS) return null
    val tasks = ArrayList<TaskCreatedFromMessageNoticeItem>(rawTasks.size)
    for (rawItem in rawTasks) {
        val item = readTaskCreatedItem(rawItem) ?: return null
        tasks.add(item)
    }
    return TaskCreatedFromMessageNotice(
        actor = actor,
        channelName = channelName,
        tasks = tasks,
    )
}

/** Formats a task reference in a created-from-message notice (`#general:#7` or DM `#7`). */
fun formatTaskCreatedFromMessageRef(channelName: String?, taskNumber: Long): String =
    if (!channelName.isNullOrEmpty()) "#$channelName:#$taskNumber" else "#$taskNumber"

/** The row's `content` for this structure: the exact English record line, the actor by fallback. */
fun taskCreatedFromMessageNoticeEnglish(notice: TaskCreatedFromMessageNotice): String {
    val list =
        notice.tasks.joinToString(", ") { task ->
            "${formatTaskCreatedFromMessageRef(notice.channelName, task.taskNumber)} \"${task.title}\""
        }
    return "📌 ${notice.actor.fallback} created $list from this message"
}

/** The actor reference as the shared reader returns it. */
fun TaskCreatedFromMessageNoticeActor.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(kind.wire))
            put("id", JsonPrimitive(id))
            serverId?.let { put("serverId", JsonPrimitive(it)) }
            put("fallback", JsonPrimitive(fallback))
        }
    )

/** One task item as the shared reader returns it. */
fun TaskCreatedFromMessageNoticeItem.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("taskNumber", JsonPrimitive(taskNumber))
            put("title", JsonPrimitive(title))
        }
    )

/** The notice as its metadata JSON (`{kind, version, actor, channelName?, tasks}`). */
fun TaskCreatedFromMessageNotice.toJsonObject(): JsonObject =
    JsonObject(
        buildMap {
            put("kind", JsonPrimitive(TASK_CREATED_FROM_MESSAGE_NOTICE_KIND))
            put("version", JsonPrimitive(TASK_CREATED_FROM_MESSAGE_NOTICE_VERSION))
            put("actor", actor.toJsonObject())
            channelName?.let { put("channelName", JsonPrimitive(it)) }
            put("tasks", JsonArray(tasks.map { it.toJsonObject() }))
        }
    )

private const val TaskCreatedFromMessageNoticeMetadataKey = "taskCreatedFromMessageNotice.json"

/** Whether [key] is the notice's metadata string (left out of a system line's details). */
@RaftCoreInternalApi fun isTaskCreatedFromMessageNoticeMetadataKey(key: String): Boolean = key == TaskCreatedFromMessageNoticeMetadataKey

/** The metadata string a task-created-from-message notice projects to. */
fun TaskCreatedFromMessageNotice.toMessageMetadata(): Map<String, String> =
    mapOf(TaskCreatedFromMessageNoticeMetadataKey to toJsonObject().toString())

/** The notice a projected message's metadata carries; null for any other message (or one that no longer reads). */
fun taskCreatedFromMessageNoticeOf(metadata: Map<String, String>): TaskCreatedFromMessageNotice? {
    val json = metadata[TaskCreatedFromMessageNoticeMetadataKey] ?: return null
    return readTaskCreatedFromMessageNotice(runCatching { Json.parseToJsonElement(json) }.getOrNull())
}
