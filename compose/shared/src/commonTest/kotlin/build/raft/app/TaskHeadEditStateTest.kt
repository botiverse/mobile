package build.raft.app

import build.raft.app.data.ScreenError
import build.raft.app.data.TaskAmendPatch
import build.raft.app.data.TaskAmendResult
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The task head's one title and description editor (artin 2026-12-11; web `TaskHeadFieldEditor`, slock #14114). */
class TaskHeadEditStateTest {
    private val task =
        TaskSummary(
            id = TaskId("task-9"),
            title = "Old title",
            status = TaskStatus.Todo,
            taskNumber = 9,
            description = "Why it matters",
            revision = 7L,
            updatedAtLabel = "now",
        )

    private class Sender(private vararg val answers: TaskAmendResult) {
        val sent = mutableListOf<Pair<TaskAmendPatch, Long?>>()

        suspend fun send(patch: TaskAmendPatch, revision: Long?): TaskAmendResult {
            sent += patch to revision
            return answers[sent.size - 1]
        }
    }

    @Test
    fun theEditorOpensOnBothFields() {
        val edit = TaskHeadEditState()
        edit.open(task)
        assertTrue(edit.isOpen)
        assertEquals("Old title", edit.titleDraft)
        assertEquals("Why it matters", edit.descriptionDraft)

        // No description yet: its field opens empty (the placeholder shows).
        edit.open(task.copy(description = null))
        assertEquals("", edit.descriptionDraft)
    }

    @Test
    fun aSavedTitleClosesTheEditorAndSendsOnlyTheTitle() = runTest {
        val sender = Sender(TaskAmendResult.Saved(task.copy(title = "New title", revision = 8L)))
        val edit = TaskHeadEditState()
        edit.open(task)

        edit.onTitleChange("  New title ")
        edit.save(task, sender::send)

        assertEquals(listOf<Pair<TaskAmendPatch, Long?>>(TaskAmendPatch.Title("New title") to 7L), sender.sent)
        assertFalse(edit.isOpen)
        assertNull(edit.problem)
    }

    @Test
    fun onlyTheDescriptionChangedSendsOnlyTheDescription() = runTest {
        val sender = Sender(TaskAmendResult.Saved(task.copy(description = "Rewritten", revision = 8L)))
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onDescriptionChange("Rewritten ")
        edit.save(task, sender::send)
        assertEquals(listOf<Pair<TaskAmendPatch, Long?>>(TaskAmendPatch.Description("Rewritten") to 7L), sender.sent)
        assertFalse(edit.isOpen)
    }

    @Test
    fun bothChangedGoInOnePatch() = runTest {
        val sender = Sender(TaskAmendResult.Saved(task.copy(title = "New title", description = "Rewritten", revision = 8L)))
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onTitleChange("New title")
        edit.onDescriptionChange("Rewritten")
        edit.save(task, sender::send)
        assertEquals(
            listOf<Pair<TaskAmendPatch, Long?>>(TaskAmendPatch.TitleAndDescription("New title", "Rewritten") to 7L),
            sender.sent,
        )
        assertFalse(edit.isOpen)
    }

    @Test
    fun nothingChangedSendsNothingAndCloses() = runTest {
        val sender = Sender()
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onTitleChange(" Old title ")
        edit.save(task, sender::send)
        assertTrue(sender.sent.isEmpty())
        assertFalse(edit.isOpen)
    }

    @Test
    fun anEmptyTitleIsRefusedBeforeSending() = runTest {
        val sender = Sender()
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onTitleChange("   ")
        edit.onDescriptionChange("Rewritten")
        edit.save(task, sender::send)
        assertTrue(sender.sent.isEmpty())
        assertEquals(TaskHeadEditProblem.TitleRequired, edit.problem)
        assertTrue(edit.isOpen)
        // Typing in the title takes the warning away.
        edit.onTitleChange("T")
        assertNull(edit.problem)
    }

    @Test
    fun aRefusalKeepsTheDraftsWithTheServerSentence() = runTest {
        val refusal = ScreenError(code = "tasks_amend_403", retryable = false, serverMessage = "You must join this channel to modify tasks", traceId = "0123456789abcdef0123456789abcdef")
        val sender = Sender(TaskAmendResult.Failed(refusal))
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onDescriptionChange("Rewritten")

        edit.save(task, sender::send)

        assertTrue(edit.isOpen)
        assertEquals("Rewritten", edit.descriptionDraft)
        assertEquals(TaskHeadEditProblem.Failed(refusal), edit.problem)
        assertFalse(edit.busy)
    }

    @Test
    fun aBlankDescriptionIsSentToClearIt() = runTest {
        val sender = Sender(TaskAmendResult.Saved(task.copy(description = null, revision = 8L)))
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onDescriptionChange("  ")
        edit.save(task, sender::send)
        assertEquals(TaskAmendPatch.Description(""), sender.sent.single().first)
        assertFalse(edit.isOpen)
    }

    @Test
    fun cancelPutsTheTextBackAndSendsNothing() {
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onTitleChange("Something else")
        edit.cancel()
        assertFalse(edit.isOpen)
        edit.open(task)
        assertEquals("Old title", edit.titleDraft)
    }

    @Test
    fun someoneElsesChangeWarnsFirstThenTheNextSaveReplacesIt() = runTest {
        val sender = Sender(TaskAmendResult.Saved(task.copy(title = "Mine", revision = 9L)))
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onTitleChange("Mine")
        val theirs = task.copy(title = "Theirs", revision = 8L)

        edit.save(theirs, sender::send)
        assertEquals(TaskHeadEditProblem.Stale, edit.problem)
        assertTrue(sender.sent.isEmpty())

        edit.save(theirs, sender::send)
        assertEquals(TaskAmendPatch.Title("Mine") to 8L, sender.sent.single())
        assertFalse(edit.isOpen)
    }

    /** Someone else changed the description only: our title-only edit goes through, theirs stays. */
    @Test
    fun someoneElsesChangeToTheOtherFieldIsNotOverwritten() = runTest {
        val sender = Sender(TaskAmendResult.Saved(task.copy(title = "Mine", description = "Theirs", revision = 9L)))
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onTitleChange("Mine")
        val theirs = task.copy(description = "Theirs", revision = 8L)

        edit.save(theirs, sender::send)

        assertEquals(TaskAmendPatch.Title("Mine") to 8L, sender.sent.single())
        assertNull(edit.problem)
    }

    /**
     * Lagoon's review of #6737: the reader edits only the description while someone else changes
     * both. The stale warning, then the second save writes our description only, never the old
     * title back over theirs.
     */
    @Test
    fun anUntouchedFieldIsNeverWrittenBackAfterAStaleWarning() = runTest {
        val sender = Sender(TaskAmendResult.Saved(task.copy(title = "Theirs", description = "Mine", revision = 9L)))
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onDescriptionChange("Mine")
        val theirs = task.copy(title = "Theirs", description = "Their description", revision = 8L)

        edit.save(theirs, sender::send)
        assertEquals(TaskHeadEditProblem.Stale, edit.problem)
        assertTrue(sender.sent.isEmpty())

        edit.save(theirs, sender::send)
        assertEquals(TaskAmendPatch.Description("Mine") to 8L, sender.sent.single())
        assertFalse(edit.isOpen)
    }

    /** The same after a 409: the retry sends our description only, against the server's revision. */
    @Test
    fun anUntouchedFieldIsNeverWrittenBackAfterARevisionConflict() = runTest {
        val sender =
            Sender(
                TaskAmendResult.Stale(currentRevision = 11L),
                TaskAmendResult.Saved(task.copy(title = "Theirs", description = "Mine", revision = 12L)),
            )
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onDescriptionChange("Mine")

        edit.save(task, sender::send)
        assertEquals(TaskHeadEditProblem.Stale, edit.problem)
        assertEquals(TaskAmendPatch.Description("Mine") to 7L, sender.sent.single())

        // The 409's winner renamed the task; the reader never touched the title.
        val theirs = task.copy(title = "Theirs", revision = 11L)
        edit.save(theirs, sender::send)
        assertEquals(TaskAmendPatch.Description("Mine") to 11L, sender.sent.last())
        assertEquals(2, sender.sent.size)
        assertFalse(edit.isOpen)
    }

    /** A 409 race: the warning, then the retry goes against the revision the server reported. */
    @Test
    fun aRevisionConflictRetriesAgainstTheServersRevision() = runTest {
        val sender =
            Sender(
                TaskAmendResult.Stale(currentRevision = 11L),
                TaskAmendResult.Saved(task.copy(title = "Mine", description = "Also mine", revision = 12L)),
            )
        val edit = TaskHeadEditState()
        edit.open(task)
        edit.onTitleChange("Mine")
        edit.onDescriptionChange("Also mine")

        edit.save(task, sender::send)
        assertEquals(TaskHeadEditProblem.Stale, edit.problem)
        assertTrue(edit.isOpen)

        edit.save(task, sender::send)
        assertEquals(TaskAmendPatch.TitleAndDescription("Mine", "Also mine") to 11L, sender.sent.last())
        assertFalse(edit.isOpen)
    }

    @Test
    fun onePencilOnceTheDescriptionIsLoadedAndNotWhileOpen() {
        assertTrue(taskHeadEditOffered(canEdit = true, descriptionLoaded = true, editorOpen = false))
        assertFalse(taskHeadEditOffered(canEdit = false, descriptionLoaded = true, editorOpen = false))
        assertFalse(taskHeadEditOffered(canEdit = true, descriptionLoaded = false, editorOpen = false))
        assertFalse(taskHeadEditOffered(canEdit = true, descriptionLoaded = true, editorOpen = true))
    }

    @Test
    fun theCreatorOrAnOwnerOrAdminMayDelete() {
        val creator = build.raft.app.model.MemberProfile(build.raft.app.model.MemberId("user-1"), "Ana", "ana", build.raft.app.model.MemberKind.Human)
        val made = task.copy(creator = creator)
        assertTrue(made.canBeDeletedBy("user-1", "member"))
        assertFalse(made.canBeDeletedBy("user-2", "member"))
        assertTrue(made.canBeDeletedBy("user-2", "admin"))
        assertTrue(made.canBeDeletedBy("user-2", "owner"))
        assertFalse(made.copy(readOnlyReason = "historical_joint_task").canBeDeletedBy("user-1", "owner"))
        // Web useCanDeleteTask: never in a channel the reader may not write (not joined, archived).
        assertFalse(made.canBeDeletedBy("user-1", "member", canWriteChannel = false))
        assertFalse(made.canBeDeletedBy("user-2", "owner", canWriteChannel = false))
    }

    @Test
    fun onlyAnEditableTaskOffersTheEdit() {
        assertTrue(task.canAmendText())
        assertFalse(task.copy(isLegacy = true).canAmendText())
        assertFalse(task.copy(readOnlyReason = "historical_joint_task").canAmendText())
        assertFalse(task.canAmendText(canWriteChannel = false), "a channel the reader may not write")
    }
}
