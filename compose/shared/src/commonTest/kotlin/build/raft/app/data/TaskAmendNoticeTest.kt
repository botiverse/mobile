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

    @Test
    fun structuredTaskAssignmentLinesClassifyAsTaskUpdatesWhileHandoffsDoNotFold() {
        val wireJson = Json { ignoreUnknownKeys = true }
        fun assignmentMessage(
            id: String,
            body: String,
            actorJson: String,
            assigneeJson: String?,
            previousJson: String?,
            includePrevious: Boolean = true,
        ): RaftThreadMessageItem {
            val prevPart = if (includePrevious) ""","previousAssignee":${previousJson ?: "null"}""" else ""
            val metaJson =
                """{"kind":"task-assignment","taskNumber":7,"actor":$actorJson,"assignee":${assigneeJson ?: "null"}$prevPart}"""
            val wire = wireJson.decodeFromString(WireActionCardMetadata.serializer(), metaJson)
            return RaftThreadMessageItem(
                id = id,
                authorId = "system",
                authorName = "System",
                authorKind = "system",
                messageType = "system",
                body = body,
                timestampLabel = "2026-12-17T08:00:00Z",
                metadata = wire.toMessageItemMetadata(),
            )
        }

        val ada = """{"type":"agent","id":"3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b","name":"ada","displayName":"Ada"}"""
        val bob = """{"type":"user","id":"9b1d2c3e-4f5a-4b6c-8d7e-0f1a2b3c4d5e","name":"bob","displayName":"Bob"}"""

        val took = assignmentMessage("ta1", """📌 Ada took #7 "Ship it"""", ada, ada, null)
        val tookFrom = assignmentMessage("ta2", """📌 Ada took #7 "Ship it" from @bob""", ada, ada, bob)
        val released = assignmentMessage("ta3", """🔓 Ada released #7 "Ship it"""", ada, null, ada)
        val unassigned = assignmentMessage("ta4", """🔓 Ada unassigned #7 "Ship it"""", ada, null, bob)
        val legacyRecorded = assignmentMessage("ta5", """🔓 Ada unassigned #7 "Ship it"""", ada, null, null, includePrevious = false)
        val handoff = assignmentMessage("ta6", """📌 Ada assigned #7 "Ship it" to @bob""", ada, bob, ada)
        val statusInProgress =
            RaftThreadMessageItem(
                id = "ts1",
                authorId = "system",
                authorName = "System",
                authorKind = "system",
                messageType = "system",
                body = """🔄 Ada moved #7 "Ship it" to In Progress""",
                timestampLabel = "2026-12-17T08:00:01Z",
                metadata =
                    wireJson.decodeFromString(
                        WireActionCardMetadata.serializer(),
                        """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b","fallback":"Ada"},"status":"in_progress","title":"Ship it"}""",
                    ).toMessageItemMetadata(),
            )
        val plainTookWithoutMeta =
            RaftThreadMessageItem(
                id = "plain1",
                authorId = "system",
                authorName = "System",
                authorKind = "system",
                messageType = "system",
                body = """📌 Ada took #7 "Ship it"""",
                timestampLabel = "2026-12-17T08:00:02Z",
            )

        // All non-handoff structured task-assignment lines classify as TaskUpdate (including took/unassigned).
        assertEquals(ThreadSystemMessageCategory.TaskUpdate, took.threadSystemMessageCategory())
        assertEquals(ThreadSystemMessageCategory.TaskUpdate, tookFrom.threadSystemMessageCategory())
        assertEquals(ThreadSystemMessageCategory.TaskUpdate, released.threadSystemMessageCategory())
        assertEquals(ThreadSystemMessageCategory.TaskUpdate, unassigned.threadSystemMessageCategory())
        assertEquals(ThreadSystemMessageCategory.TaskUpdate, legacyRecorded.threadSystemMessageCategory())
        // Hand-offs render as cards and never fold.
        assertNull(handoff.threadSystemMessageCategory())
        // No English regex added for took without structured metadata.
        assertEquals(ThreadSystemMessageCategory.System, plainTookWithoutMeta.threadSystemMessageCategory())

        // Claim pair (took + moved to In Progress) folds as 2 pure TaskUpdates, not 1 TaskUpdate + 1 System.
        val claimFolds = threadSystemMessageFolds(listOf(took, statusInProgress))
        val claimSummary = assertNotNull(claimFolds[0] as? ThreadSystemMessageFold.Summary)
        assertNull(claimSummary.taskAmendSummary)
        assertEquals(listOf(ThreadSystemMessageCategory.TaskUpdate, ThreadSystemMessageCategory.TaskUpdate), claimSummary.categories)
        assertTrue(claimFolds[1] is ThreadSystemMessageFold.Member)

        // A hand-off card still breaks an adjacent run of task updates.
        assertEquals(listOf(null, null, null), threadSystemMessageFolds(listOf(took, handoff, statusInProgress)))
    }
}
