package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/*
 * The structure of a task-wording line in a task's conversation ("✏️ Cody renamed #7 to "…"",
 * "✏️ Cody edited the description of #7 "…""), carried as the system message's `actionMetadata`
 * (botiverse/slock `packages/shared/src/taskAmendNotice.ts`, #18333 / #proj-mobile:#559). The
 * English text stays the record; the App reads this to show the line in the reader's language
 * and to fold a run of edits by the same actor on the same task using the Server's `foldKey`.
 */

/** `TASK_AMEND_NOTICE_KIND`: the system message's `actionMetadata.kind` (the stored spelling). */
const val TASK_AMEND_NOTICE_KIND: String = "task-amend"

/** What a task-amend edit changed. At least one is true. */
data class TaskAmendNoticeChanged(
    val title: Boolean,
    val description: Boolean,
)

/** `TaskAmendNoticeMetadata`. */
data class TaskAmendNotice(
    val taskNumber: Int,
    /** Who edited the task. */
    val actor: TaskAssignmentNoticeParty,
    /** What the edit changed. At least one is true. */
    val changed: TaskAmendNoticeChanged,
    /** The title after the edit, in full (display shortens it to 80 characters). */
    val title: String,
    /** Server-defined fold key: lines with the same key fold into one when adjacent. */
    val foldKey: String,
)

/** `taskAmendFoldKey`: one actor's edits of one task. */
fun taskAmendFoldKey(
    taskNumber: Int,
    actor: TaskAssignmentNoticeParty,
): String = "$TASK_AMEND_NOTICE_KIND:$taskNumber:${actor.type.wireValue}:${actor.id}"

private const val TaskAmendTitleMaxChars = 80
private val TaskAmendWhitespacePattern = Regex("""\s+""")

/** Web `shortTitle` / Server `summarizeForSystemMessage`: single line, at most 80 characters. */
fun summarizeTaskAmendTitle(title: String): String {
    val single = title.replace(TaskAmendWhitespacePattern, " ").trim()
    return if (single.length <= TaskAmendTitleMaxChars) {
        single
    } else {
        "${single.substring(0, TaskAmendTitleMaxChars - 1).trimEnd()}…"
    }
}

private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonElement?.strictBooleanOrNull(): Boolean? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

/** `readTaskAmendNotice`, rule for rule: the task-wording line's structure, null for anything else. */
fun readTaskAmendNotice(actionMetadata: JsonElement?): TaskAmendNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].stringOrNull() != TASK_AMEND_NOTICE_KIND) return null
    val taskNumber = (metadata["taskNumber"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
    val title = metadata["title"].stringOrNull() ?: return null
    val actor = readTaskAssignmentNoticeParty(metadata["actor"]) ?: return null
    val changedObj = metadata["changed"] as? JsonObject ?: return null
    val titleChanged = changedObj["title"].strictBooleanOrNull() == true
    val descriptionChanged = changedObj["description"].strictBooleanOrNull() == true
    if (!titleChanged && !descriptionChanged) return null
    val taskNumberInt = taskNumber.toInt()
    val foldKey = metadata["foldKey"].stringOrNull()?.takeIf { it.isNotEmpty() } ?: taskAmendFoldKey(taskNumberInt, actor)
    return TaskAmendNotice(
        taskNumber = taskNumberInt,
        actor = actor,
        changed = TaskAmendNoticeChanged(title = titleChanged, description = descriptionChanged),
        title = title,
        foldKey = foldKey,
    )
}

/*
 * The notice travels on a projected message as metadata strings, like `TaskAssignmentNotice`,
 * and is read back where the line is drawn and where adjacent system messages fold.
 */
private const val AmendMetadataPrefix = "taskAmend."
private const val AmendMetadataTaskNumber = "${AmendMetadataPrefix}taskNumber"
private const val AmendMetadataTitleChanged = "${AmendMetadataPrefix}changedTitle"
private const val AmendMetadataDescriptionChanged = "${AmendMetadataPrefix}changedDescription"
private const val AmendMetadataTitle = "${AmendMetadataPrefix}title"
private const val AmendMetadataFoldKey = "${AmendMetadataPrefix}foldKey"
private const val AmendActorPrefix = "${AmendMetadataPrefix}actor"

/** Whether [key] is one of the notice's metadata strings (left out of a system line's details). */
@RaftCoreInternalApi fun isTaskAmendNoticeMetadataKey(key: String): Boolean = key.startsWith(AmendMetadataPrefix)

/** The metadata strings the notice projects to. */
fun TaskAmendNotice.toMessageMetadata(): Map<String, String> =
    buildMap {
        put(AmendMetadataTaskNumber, taskNumber.toString())
        put("${AmendActorPrefix}Type", actor.type.wireValue)
        put("${AmendActorPrefix}Id", actor.id)
        actor.name?.let { put("${AmendActorPrefix}Name", it) }
        actor.displayName?.let { put("${AmendActorPrefix}DisplayName", it) }
        put(AmendMetadataTitleChanged, if (changed.title) "1" else "0")
        put(AmendMetadataDescriptionChanged, if (changed.description) "1" else "0")
        put(AmendMetadataTitle, title)
        put(AmendMetadataFoldKey, foldKey)
    }

/** The notice a projected message's metadata carries; null for any other message. */
fun taskAmendNoticeOf(metadata: Map<String, String>): TaskAmendNotice? {
    val taskNumber = metadata[AmendMetadataTaskNumber]?.toIntOrNull() ?: return null
    val actorType = TaskAssignmentPartyType.fromWire(metadata["${AmendActorPrefix}Type"]) ?: return null
    val actorId = metadata["${AmendActorPrefix}Id"]?.takeIf { it.isNotEmpty() } ?: return null
    val actor =
        TaskAssignmentNoticeParty(
            type = actorType,
            id = actorId,
            name = metadata["${AmendActorPrefix}Name"]?.takeIf { it.isNotEmpty() },
            displayName = metadata["${AmendActorPrefix}DisplayName"]?.takeIf { it.isNotEmpty() },
        )
    val titleChanged = metadata[AmendMetadataTitleChanged] == "1"
    val descriptionChanged = metadata[AmendMetadataDescriptionChanged] == "1"
    if (!titleChanged && !descriptionChanged) return null
    val title = metadata[AmendMetadataTitle] ?: return null
    val foldKey = metadata[AmendMetadataFoldKey]?.takeIf { it.isNotEmpty() } ?: taskAmendFoldKey(taskNumber, actor)
    return TaskAmendNotice(
        taskNumber = taskNumber,
        actor = actor,
        changed = TaskAmendNoticeChanged(title = titleChanged, description = descriptionChanged),
        title = title,
        foldKey = foldKey,
    )
}
