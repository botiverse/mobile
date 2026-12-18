package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/*
 * The structure of an assignment line in a task's conversation ("📌 Otter assigned #51 "…" to
 * @xxchan: <reason>", "📌 Otter took #51 …", "🔓 Otter unassigned #51 …"), carried as the system
 * message's `actionMetadata` (botiverse/slock `packages/shared/src/taskAssignmentNotice.ts`,
 * #13927, #15631). The text stays the record; the App reads this to draw every hand-off to someone
 * else (with or without a reason) as its actor's message with a card ([isTaskHandoff]) and to
 * resolve who held the task before and whether it goes back ([taskHandoffTimeline], web
 * `taskHandoffNotice.ts`).
 */

/** `TASK_ASSIGNMENT_NOTICE_KIND`: the system message's `actionMetadata.kind` (the stored spelling). */
const val TASK_ASSIGNMENT_NOTICE_KIND: String = "task-assignment"

/** `TASK_ASSIGN_ANSWERS_MAX`: maximum suggested answers on a hand-off (slock #19241). */
const val TASK_ASSIGN_ANSWERS_MAX: Int = 4

/** `TASK_ASSIGN_ANSWER_MAX_LENGTH`: max length of one suggested answer after trimming (slock #19241). */
const val TASK_ASSIGN_ANSWER_MAX_LENGTH: Int = 80

/** `TASK_ASSIGNMENT_NOTICE_LIMITS.maxTitleLength`: max Unicode code points of optional `title` (slock #19394). */
const val TASK_ASSIGNMENT_NOTICE_MAX_TITLE_LENGTH: Int = 500

/** `TaskAssignmentNoticeParty.type`. */
enum class TaskAssignmentPartyType(val wireValue: String) {
    User("user"),
    Agent("agent"),
    ;

    companion object {
        fun fromWire(value: String?): TaskAssignmentPartyType? = entries.firstOrNull { it.wireValue == value }
    }
}

/** `TaskAssignmentNoticeParty`: who changed the assignee, the new assignee, or who held it before. */
data class TaskAssignmentNoticeParty(
    val type: TaskAssignmentPartyType,
    val id: String,
    /** Handle (`@name`), when it could be resolved. */
    val name: String?,
    /** The name people read, when it could be resolved. */
    val displayName: String?,
)

/** `TaskAssignmentNoticeMetadata`. */
data class TaskAssignmentNotice(
    val taskNumber: Int,
    /** Who changed the assignee. */
    val actor: TaskAssignmentNoticeParty,
    /** The new assignee; null when the assignee was cleared. */
    val assignee: TaskAssignmentNoticeParty?,
    /** A hand-off to someone else: what the task waits on them for. */
    val reason: String? = null,
    /**
     * Who held the task before, when someone held it and it changed hands (botiverse/slock
     * #15631): with [actor] and [assignee], the three people a reassignment involves. Null when
     * nobody held it ([previousAssigneeRecorded] = true) or on lines written before it was
     * recorded ([previousAssigneeRecorded] = false).
     */
    val previousAssignee: TaskAssignmentNoticeParty? = null,
    /**
     * True when `previousAssignee` was explicitly recorded on the line (either a party or `null`
     * for nobody); false when absent (older lines before #15631), so [taskHandoffTimeline] falls
     * back to the latest earlier assignment or release line's holder.
     */
    val previousAssigneeRecorded: Boolean = previousAssignee != null,
    /**
     * Suggested one-tap answers attached to a hand-off (`slock#19241`: 1..4 short replies,
     * present only with a non-blank [reason]; empty on older lines or when none were given).
     */
    val answers: List<String> = emptyList(),
    /**
     * Optional one-line summary title (`slock#19394`, <= 500 Unicode code points): absent on older
     * lines or when malformed; clients prefer the live task list title and fall back to this so
     * claim/release/unassign lines and hand-off cards localize even before tasks finish loading.
     */
    val title: String? = null,
)

private val taskAssignmentNoticeJson = Json { ignoreUnknownKeys = true }

private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun Char.isTaskAssignmentJsWhitespace(): Boolean =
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

/** Shared `readTaskAssignmentNoticeTitle` (`slock#19394`): optional single-line summary title within 500 code points, else null. */
private fun readTaskAssignmentNoticeTitle(value: JsonElement?): String? {
    val text = value.stringOrNull() ?: return null
    if (text.all { it.isTaskAssignmentJsWhitespace() }) return null
    if (text.any { it == '\r' || it == '\n' || it == '\u0085' || it == '\u2028' || it == '\u2029' }) return null
    if (cardCodePoints(text) > TASK_ASSIGNMENT_NOTICE_MAX_TITLE_LENGTH) return null
    return text
}

/**
 * Shared `readTaskAssignmentNoticeAnswers` (`slock#19241`): a non-empty JSON array where every
 * element is a non-blank string; any malformed list is dropped whole (not partially filtered).
 */
private fun readTaskAssignmentNoticeAnswers(value: JsonElement?): List<String> {
    val array = value as? JsonArray ?: return emptyList()
    if (array.isEmpty()) return emptyList()
    val parsed = ArrayList<String>(array.size)
    for (item in array) {
        val text = item.stringOrNull()?.takeIf { it.isNotBlank() } ?: return emptyList()
        parsed.add(text)
    }
    return parsed
}

/**
 * Web `drawnAnswers` (`slock#19242`): the server reads a stored list back without re-checking it,
 * so the card draws at most [TASK_ASSIGN_ANSWERS_MAX] non-blank answers within
 * [TASK_ASSIGN_ANSWER_MAX_LENGTH] characters.
 */
fun drawnTaskHandoffAnswers(answers: List<String>?): List<String> {
    if (answers.isNullOrEmpty()) return emptyList()
    return answers
        .asSequence()
        .filter { it.isNotBlank() && it.length <= TASK_ASSIGN_ANSWER_MAX_LENGTH }
        .take(TASK_ASSIGN_ANSWERS_MAX)
        .toList()
}

/**
 * Place of a tapped drawn [answer] in the hand-off's stored [offeredAnswers] list
 * (`0 until TASK_ASSIGN_ANSWERS_MAX`, web `TaskHandoffCardActions.tsx` `handleAnswerClick`,
 * `slock#19317` / `#wg-task-v2:#45`). Returns `null` when absent or past the server cap (so an
 * over-length stored entry skipped by [drawnTaskHandoffAnswers] preserves the remaining answers'
 * stored indices without ever sending an out-of-range index).
 */
fun taskHandoffAnswerIndexOrNull(offeredAnswers: List<String>?, answer: String): Int? {
    if (offeredAnswers.isNullOrEmpty()) return null
    val index = offeredAnswers.indexOf(answer)
    return index.takeIf { it in 0 until TASK_ASSIGN_ANSWERS_MAX }
}

/** Shared `readTaskAssignmentNoticeParty`: a party (`actor`, `assignee`, …) of a task line's structure; null when malformed. */
internal fun readTaskAssignmentNoticeParty(value: JsonElement?): TaskAssignmentNoticeParty? {
    val party = value as? JsonObject ?: return null
    val type = TaskAssignmentPartyType.fromWire(party["type"].stringOrNull()) ?: return null
    val id = party["id"].stringOrNull()?.takeIf { it.isNotEmpty() } ?: return null
    return TaskAssignmentNoticeParty(
        type = type,
        id = id,
        name = party["name"].stringOrNull()?.takeIf { it.isNotEmpty() },
        displayName = party["displayName"].stringOrNull()?.takeIf { it.isNotEmpty() },
    )
}

/** `readTaskAssignmentNotice`, rule for rule: the assignment line's structure, null for anything else. */
fun readTaskAssignmentNotice(actionMetadata: JsonElement?): TaskAssignmentNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].stringOrNull() != TASK_ASSIGNMENT_NOTICE_KIND) return null
    val taskNumber = (metadata["taskNumber"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: return null
    val actor = readTaskAssignmentNoticeParty(metadata["actor"]) ?: return null
    val rawAssignee = metadata["assignee"]
    val assignee = if (rawAssignee is JsonNull) null else readTaskAssignmentNoticeParty(rawAssignee) ?: return null
    val title = readTaskAssignmentNoticeTitle(metadata["title"])
    val reason = metadata["reason"].stringOrNull()?.takeIf { it.isNotBlank() }
    val answers = if (reason != null) readTaskAssignmentNoticeAnswers(metadata["answers"]) else emptyList()
    // Null (nobody held it) stays apart from absent (an older line).
    val rawPrevious = metadata["previousAssignee"]
    val previousAssignee: TaskAssignmentNoticeParty?
    val previousAssigneeRecorded: Boolean
    when {
        rawPrevious is JsonNull -> {
            previousAssignee = null
            previousAssigneeRecorded = true
        }
        rawPrevious != null -> {
            val parsed = readTaskAssignmentNoticeParty(rawPrevious)
            previousAssignee = parsed
            previousAssigneeRecorded = parsed != null
        }
        else -> {
            previousAssignee = null
            previousAssigneeRecorded = false
        }
    }
    return TaskAssignmentNotice(
        taskNumber = taskNumber.toInt(),
        actor = actor,
        assignee = assignee,
        reason = reason,
        previousAssignee = previousAssignee,
        previousAssigneeRecorded = previousAssigneeRecorded,
        answers = answers,
        title = title,
    )
}

/** Web `sameParty`. */
fun TaskAssignmentNoticeParty.sameParty(other: TaskAssignmentNoticeParty?): Boolean =
    other != null && type == other.type && id == other.id

/**
 * Web `isTaskHandoff` (botiverse/slock #15631): the task went to someone other than whoever moved
 * it, with or without a reason. Claims ("took") and unassigns stay one-line events.
 */
val TaskAssignmentNotice.isTaskHandoff: Boolean
    get() = assignee != null && !assignee.sameParty(actor)

/** A hand-off (web `readTaskHandoffNotice`): the notice when [isTaskHandoff], else null. */
fun TaskAssignmentNotice?.asTaskHandoff(): TaskAssignmentNotice? = this?.takeIf { it.isTaskHandoff }

/** When the next assignment line handed the task straight back to the hand-off's actor (`slock#19242`). */
data class TaskHandoffReturned(
    val reason: String?,
)

/** A hand-off's place in its conversation's timeline (web `TaskHandoffTimeline`, #15631, #19242). */
data class TaskHandoffTimeline(
    /**
     * Who held the task before the hand-off: its line's `previousAssignee` (null: nobody), or for
     * a line written before that was recorded, the assignee of the latest earlier assignment or
     * release line here (null when there is none).
     */
    val previous: TaskAssignmentNoticeParty?,
    /**
     * The task goes back to whoever handed it to the actor: the latest earlier line here that gave
     * the task to the actor was made by the new assignee.
     */
    val back: Boolean,
    /**
     * No assignment line follows this hand-off here (and the loaded list is not a historical window
     * with newer messages past its end): whoever it gave the task to may still hold it.
     */
    val latest: Boolean = false,
    /**
     * Non-null when the immediately following assignment line gave the task straight back from its
     * new assignee to whoever handed it over, carrying that line's reason (null when it did not).
     */
    val returned: TaskHandoffReturned? = null,
)

/** One line of a task's conversation as [taskHandoffTimeline] reads it. */
data class TaskAssignmentTimelineLine(
    val messageId: String,
    /** The line's assignment notice; null for any other message (and for a non-system one). */
    val notice: TaskAssignmentNotice?,
)

/**
 * Web `taskHandoffTimeline` (#15631, #19242): for each hand-off in a task's conversation, who held
 * the task before it, whether it hands the task back, whether it is the latest assignment line,
 * and whether the next line handed the task straight back. [lines] are in timeline order.
 *
 * [hasNewer]: true when the list is a historical window that ends before the conversation does
 * (so its last hand-off may not be the latest).
 */
fun taskHandoffTimeline(
    lines: List<TaskAssignmentTimelineLine>,
    hasNewer: Boolean = false,
): Map<String, TaskHandoffTimeline> {
    val timeline = LinkedHashMap<String, TaskHandoffTimeline>()
    var holder: TaskAssignmentNoticeParty? = null
    // Who gave the task to whom, latest last.
    val given = mutableListOf<Pair<TaskAssignmentNoticeParty, TaskAssignmentNoticeParty>>()
    var openMessageId: String? = null
    var openNotice: TaskAssignmentNotice? = null
    for (line in lines) {
        val notice = line.notice ?: continue
        val prevOpenId = openMessageId
        val prevOpenNotice = openNotice
        if (prevOpenId != null && prevOpenNotice != null) {
            val prevEntry = timeline[prevOpenId]
            if (prevEntry != null) {
                val handedBack =
                    notice.actor.sameParty(prevOpenNotice.assignee) &&
                        notice.assignee?.sameParty(prevOpenNotice.actor) == true
                timeline[prevOpenId] =
                    prevEntry.copy(
                        latest = false,
                        returned = if (handedBack) TaskHandoffReturned(notice.reason) else null,
                    )
            }
            openMessageId = null
            openNotice = null
        }
        if (notice.isTaskHandoff) {
            val assignee = notice.assignee
            timeline[line.messageId] =
                TaskHandoffTimeline(
                    previous = if (notice.previousAssigneeRecorded) notice.previousAssignee else holder,
                    back = assignee != null && lastGivenBy(given, notice.actor)?.sameParty(assignee) == true,
                    latest = true,
                    returned = null,
                )
            openMessageId = line.messageId
            openNotice = notice
        }
        notice.assignee?.let { given += it to notice.actor }
        holder = notice.assignee
    }
    if (openMessageId != null && hasNewer) {
        timeline[openMessageId]?.let { entry ->
            timeline[openMessageId] = entry.copy(latest = false)
        }
    }
    return timeline
}

/** Who made the latest line here that gave the task to [party]; null when none did. */
private fun lastGivenBy(
    given: List<Pair<TaskAssignmentNoticeParty, TaskAssignmentNoticeParty>>,
    party: TaskAssignmentNoticeParty,
): TaskAssignmentNoticeParty? {
    for (i in given.indices.reversed()) {
        val (to, by) = given[i]
        if (to.sameParty(party)) return by
    }
    return null
}

/*
 * The notice travels on a projected message as metadata strings, like a channel announcement's
 * (ChannelAnnouncementApi.kt), and is read back where the line is drawn.
 */
private const val NoticeMetadataPrefix = "taskAssignment."
private const val NoticeMetadataTaskNumber = "${NoticeMetadataPrefix}taskNumber"
private const val NoticeMetadataTitle = "${NoticeMetadataPrefix}title"
private const val NoticeMetadataReason = "${NoticeMetadataPrefix}reason"
private const val NoticeMetadataAnswers = "${NoticeMetadataPrefix}answers"
private const val NoticeMetadataPreviousAssigneeNone = "${NoticeMetadataPrefix}previousAssigneeNone"
private const val ActorPrefix = "${NoticeMetadataPrefix}actor"
private const val AssigneePrefix = "${NoticeMetadataPrefix}assignee"
private const val PreviousAssigneePrefix = "${NoticeMetadataPrefix}previousAssignee"

/** Whether [key] is one of the notice's metadata strings (left out of a system line's details). */
@RaftCoreInternalApi fun isTaskAssignmentNoticeMetadataKey(key: String): Boolean = key.startsWith(NoticeMetadataPrefix)

private fun MutableMap<String, String>.putParty(prefix: String, party: TaskAssignmentNoticeParty) {
    put("${prefix}Type", party.type.wireValue)
    put("${prefix}Id", party.id)
    party.name?.let { put("${prefix}Name", it) }
    party.displayName?.let { put("${prefix}DisplayName", it) }
}

private fun Map<String, String>.party(prefix: String): TaskAssignmentNoticeParty? {
    val type = TaskAssignmentPartyType.fromWire(this["${prefix}Type"]) ?: return null
    val id = this["${prefix}Id"]?.takeIf { it.isNotEmpty() } ?: return null
    return TaskAssignmentNoticeParty(type, id, this["${prefix}Name"]?.takeIf { it.isNotEmpty() }, this["${prefix}DisplayName"]?.takeIf { it.isNotEmpty() })
}

/** The metadata strings the notice projects to (no assignee keys: the assignee was cleared). */
fun TaskAssignmentNotice.toMessageMetadata(): Map<String, String> =
    buildMap {
        put(NoticeMetadataTaskNumber, taskNumber.toString())
        title?.let { put(NoticeMetadataTitle, it) }
        putParty(ActorPrefix, actor)
        assignee?.let { putParty(AssigneePrefix, it) }
        reason?.let { put(NoticeMetadataReason, it) }
        if (reason != null && answers.isNotEmpty()) {
            put(NoticeMetadataAnswers, JsonArray(answers.map(::JsonPrimitive)).toString())
        }
        when {
            previousAssignee != null -> putParty(PreviousAssigneePrefix, previousAssignee)
            previousAssigneeRecorded -> put(NoticeMetadataPreviousAssigneeNone, "1")
        }
    }

/** The notice a projected message's metadata carries; null for any other message. */
fun taskAssignmentNoticeOf(metadata: Map<String, String>): TaskAssignmentNotice? {
    val taskNumber = metadata[NoticeMetadataTaskNumber]?.toIntOrNull() ?: return null
    val actor = metadata.party(ActorPrefix) ?: return null
    val previousParty = metadata.party(PreviousAssigneePrefix)
    val previousNone = metadata[NoticeMetadataPreviousAssigneeNone] == "1"
    val reason = metadata[NoticeMetadataReason]?.takeIf { it.isNotBlank() }
    val answers =
        if (reason != null) {
            metadata[NoticeMetadataAnswers]
                ?.takeIf { it.isNotBlank() }
                ?.let { raw -> runCatching { taskAssignmentNoticeJson.parseToJsonElement(raw) }.getOrNull() }
                ?.let(::readTaskAssignmentNoticeAnswers)
                .orEmpty()
        } else {
            emptyList()
        }
    val title = metadata[NoticeMetadataTitle]?.let { readTaskAssignmentNoticeTitle(JsonPrimitive(it)) }
    return TaskAssignmentNotice(
        taskNumber = taskNumber,
        actor = actor,
        assignee = metadata.party(AssigneePrefix),
        reason = reason,
        previousAssignee = previousParty,
        previousAssigneeRecorded = previousParty != null || previousNone,
        answers = answers,
        title = title,
    )
}

/**
 * What a claim, release, or unassign line says (the one-line notices [isTaskHandoff] leaves out).
 * The App draws it in the reader's language from the line's structure instead of its English text
 * (botiverse/slock #19078 `taskAssignmentNotice.ts`).
 */
enum class TaskAssignmentLineKind {
    /** "📌 Otter took #51 \"…\"": the actor took the task, nobody else held it. */
    Took,

    /** "📌 Otter took #51 \"…\" from Bob": the actor took it from [TaskAssignmentLine.other]. */
    TookFrom,

    /** "🔓 Otter released #51 \"…\"": the actor cleared a task they held themselves. */
    Released,

    /** "🔓 Otter unassigned #51 \"…\"": the actor cleared a task held by someone else (or nobody). */
    Unassigned,
}

/** A claim, release, or unassign line's parts. */
data class TaskAssignmentLine(
    val kind: TaskAssignmentLineKind,
    val taskNumber: Int,
    val actor: TaskAssignmentNoticeParty,
    /** Who held the task before, for [TaskAssignmentLineKind.TookFrom]. */
    val other: TaskAssignmentNoticeParty? = null,
    /** Optional task title carried by `task-assignment` metadata (`slock#19394`). */
    val title: String? = null,
)

/**
 * The claim, release, or unassign line this notice is; null for a hand-off to someone else (drawn
 * as a card) or a line written before `previousAssignee` was recorded ([previousAssigneeRecorded]
 * is false, so release cannot be distinguished from unassign and the previous holder is unknown;
 * the row keeps its stored English text).
 */
fun TaskAssignmentNotice.claimOrUnassignLine(): TaskAssignmentLine? {
    if (isTaskHandoff) return null
    if (!previousAssigneeRecorded) return null
    if (assignee == null) {
        val kind =
            if (previousAssignee?.sameParty(actor) == true) {
                TaskAssignmentLineKind.Released
            } else {
                TaskAssignmentLineKind.Unassigned
            }
        return TaskAssignmentLine(kind, taskNumber, actor, title = title)
    }
    val previous = previousAssignee?.takeIf { !it.sameParty(actor) }
    return if (previous != null) {
        TaskAssignmentLine(TaskAssignmentLineKind.TookFrom, taskNumber, actor, previous, title = title)
    } else {
        TaskAssignmentLine(TaskAssignmentLineKind.Took, taskNumber, actor, title = title)
    }
}
