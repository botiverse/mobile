@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadSystemMessageCategory
import build.raft.app.thread.ThreadSystemMessageFold
import build.raft.app.thread.threadSystemMessageCategory
import build.raft.app.thread.threadSystemMessageFolds
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A task-wording line (`actionMetadata.kind: "task-amend"`), read and folded as botiverse/slock
 * #18333 (`packages/shared/src/taskAmendNotice.ts` + `packages/web/src/components/message/systemMessageGrouping.ts`)
 * specifies for #proj-mobile:#559.
 */
class TaskAmendNoticeTest {
    private val well = TaskAssignmentNoticeParty(TaskAssignmentPartyType.Agent, "agent-well", "well", "Well")
    private val cody = TaskAssignmentNoticeParty(TaskAssignmentPartyType.Agent, "agent-cody", "cody", "Cody")

    private fun partyJson(party: TaskAssignmentNoticeParty): String =
        """{"type":"${party.type.wireValue}","id":"${party.id}","name":"${party.name}","displayName":"${party.displayName}"}"""

    private fun amendJson(
        taskNumber: Int = 132,
        actor: TaskAssignmentNoticeParty = well,
        titleChanged: Boolean = true,
        descriptionChanged: Boolean = false,
        title: String = "Steps (19 Nov)",
        foldKey: String? = "task-amend:$taskNumber:${actor.type.wireValue}:${actor.id}",
    ): String {
        val foldKeyField = foldKey?.let { ""","foldKey":"$it"""" }.orEmpty()
        return """{"kind":"task-amend","taskNumber":$taskNumber,"actor":${partyJson(actor)},"changed":{"title":$titleChanged,"description":$descriptionChanged},"title":"$title"$foldKeyField}"""
    }

    private fun read(raw: String): TaskAmendNotice? = readTaskAmendNotice(Json.parseToJsonElement(raw))

    private fun projected(raw: String, coerceInputValues: Boolean = true): TaskAmendNotice? {
        val wire =
            Json {
                ignoreUnknownKeys = true
                this.coerceInputValues = coerceInputValues
            }.decodeFromString(WireActionCardMetadata.serializer(), raw)
        return taskAmendNoticeOf(wire.toMessageItemMetadata())
    }

    private fun amendMessage(
        id: String,
        title: String,
        actor: TaskAssignmentNoticeParty = well,
        taskNumber: Int = 132,
        titleChanged: Boolean = true,
        descriptionChanged: Boolean = false,
    ): RaftThreadMessageItem {
        val notice =
            TaskAmendNotice(
                taskNumber = taskNumber,
                actor = actor,
                changed = TaskAmendNoticeChanged(title = titleChanged, description = descriptionChanged),
                title = title,
                foldKey = taskAmendFoldKey(taskNumber, actor),
            )
        return RaftThreadMessageItem(
            id = id,
            authorId = "system",
            authorName = "System",
            authorKind = "system",
            messageType = "system",
            body = """✏️ ${actor.displayName} renamed #$taskNumber to "$title"""",
            metadata = notice.toMessageMetadata(),
            timestampLabel = "2026-12-05T07:00:00Z",
        )
    }

    @Test
    fun parsesAndProjectsTaskAmendMetadataWithFoldKeyFallback() {
        for (raw in listOf(
            amendJson(titleChanged = true, descriptionChanged = false, title = "New title"),
            amendJson(titleChanged = false, descriptionChanged = true, title = "Existing title"),
            amendJson(titleChanged = true, descriptionChanged = true, title = "Renamed + desc"),
            amendJson(titleChanged = true, descriptionChanged = false, title = "Derived key", foldKey = null),
        )) {
            val direct = assertNotNull(read(raw), raw)
            assertEquals("task-amend:132:agent:agent-well", direct.foldKey)
            assertEquals(direct, projected(raw, coerceInputValues = true), "coerce=true: $raw")
            assertEquals(direct, projected(raw, coerceInputValues = false), "coerce=false: $raw")
        }

        // Metadata keys are hidden from generic system-line detail expansion.
        val metadata = assertNotNull(read(amendJson())).toMessageMetadata()
        assertTrue(metadata.keys.all { isTaskAmendNoticeMetadataKey(it) })
    }

    @Test
    fun rejectsMalformedOrUnrelatedActionMetadata() {
        for (raw in listOf(
            """{"kind":"task-assignment","taskNumber":132,"actor":${partyJson(well)},"changed":{"title":true,"description":false},"title":"A"}""",
            """{"kind":"task-amend","taskNumber":"132","actor":${partyJson(well)},"changed":{"title":true,"description":false},"title":"A"}""",
            """{"kind":"task-amend","taskNumber":132,"actor":${partyJson(well)},"changed":{"title":false,"description":false},"title":"A"}""",
            """{"kind":"task-amend","taskNumber":132,"actor":{"type":"bot","id":"x"},"changed":{"title":true,"description":false},"title":"A"}""",
            """{"kind":"task-amend","taskNumber":132,"actor":${partyJson(well)},"changed":{"title":"true","description":false},"title":"A"}""",
            """{"kind":"task-amend","taskNumber":132,"actor":${partyJson(well)},"changed":{"title":true,"description":false}}""",
        )) {
            assertNull(read(raw), "expected null for: $raw")
            assertNull(projected(raw), "expected projected null for: $raw")
        }
    }

    @Test
    fun summarizesLongTitlesToSingleLine80Chars() {
        assertEquals("Short title", summarizeTaskAmendTitle("  Short\n\ttitle  "))
        val exact80 = "x".repeat(80)
        assertEquals(exact80, summarizeTaskAmendTitle(exact80))
        val long200 = "x".repeat(200)
        val shortened = summarizeTaskAmendTitle(long200)
        assertEquals(80, shortened.length)
        assertEquals("${"x".repeat(79)}…", shortened)
    }

    @Test
    fun sameFoldKeyRunProducesTaskAmendSummaryWithFinalTitleAndFallbackForMixedRuns() {
        // Rename-only run by same actor on same task folds with titleOnly = true and last message's title.
        val renameRun =
            listOf(
                amendMessage("m1", "Steps (18 Nov)"),
                amendMessage("m2", "Steps: 1) go"),
                amendMessage("m3", "Steps (19 Nov)"),
            )
        assertTrue(renameRun.all { it.threadSystemMessageCategory() == ThreadSystemMessageCategory.TaskUpdate })
        val renameFolds = threadSystemMessageFolds(renameRun)
        val renameSummary = assertNotNull(renameFolds[0] as? ThreadSystemMessageFold.Summary)
        val amendSummary = assertNotNull(renameSummary.taskAmendSummary)
        assertEquals("Well", amendSummary.actorName)
        assertEquals(132, amendSummary.taskNumber)
        assertEquals(3, amendSummary.count)
        assertTrue(amendSummary.titleOnly)
        assertEquals("Steps (19 Nov)", amendSummary.finalTitle)
        assertTrue(renameFolds[1] is ThreadSystemMessageFold.Member)
        assertTrue(renameFolds[2] is ThreadSystemMessageFold.Member)

        // Including a description edit marks titleOnly = false ("edited N times, now ...").
        val editedRun =
            listOf(
                amendMessage("e1", "First"),
                amendMessage("e2", "Final", titleChanged = false, descriptionChanged = true),
            )
        val editedSummary = assertNotNull((threadSystemMessageFolds(editedRun)[0] as? ThreadSystemMessageFold.Summary)?.taskAmendSummary)
        assertFalse(editedSummary.titleOnly)
        assertEquals(2, editedSummary.count)
        assertEquals("Final", editedSummary.finalTitle)

        // Different actor or task falls back to generic TaskUpdate group summary (no taskAmendSummary).
        val mixedActors = listOf(amendMessage("x1", "A", actor = well), amendMessage("x2", "B", actor = cody))
        val mixedSummary = assertNotNull(threadSystemMessageFolds(mixedActors)[0] as? ThreadSystemMessageFold.Summary)
        assertNull(mixedSummary.taskAmendSummary)
        assertEquals(listOf(ThreadSystemMessageCategory.TaskUpdate, ThreadSystemMessageCategory.TaskUpdate), mixedSummary.categories)

        // Legacy English amend lines without structured actionMetadata fold as plain System messages (no English parsing).
        val legacyRun =
            listOf(
                RaftThreadMessageItem(
                    id = "l1",
                    authorId = "system",
                    authorName = "System",
                    authorKind = "system",
                    messageType = "system",
                    body = """✏️ Well changed the title of #132 "Old A"""",
                    timestampLabel = "2026-12-05T06:00:00Z",
                ),
                RaftThreadMessageItem(
                    id = "l2",
                    authorId = "system",
                    authorName = "System",
                    authorKind = "system",
                    messageType = "system",
                    body = """✏️ Well changed the title of #132 "Old B"""",
                    timestampLabel = "2026-12-05T06:01:00Z",
                ),
            )
        val legacySummary = assertNotNull(threadSystemMessageFolds(legacyRun)[0] as? ThreadSystemMessageFold.Summary)
        assertNull(legacySummary.taskAmendSummary)
        assertEquals(listOf(ThreadSystemMessageCategory.System, ThreadSystemMessageCategory.System), legacySummary.categories)
    }
}
