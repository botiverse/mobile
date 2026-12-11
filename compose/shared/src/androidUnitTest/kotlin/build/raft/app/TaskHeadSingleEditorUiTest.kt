package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ScreenError
import build.raft.app.data.TaskAmendPatch
import build.raft.app.data.TaskAmendResult
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The task head's one editor (artin 2026-12-11), as the conversation page composes the head (its
 * first row): the pencil beside the title opens the title's field over the description's, both
 * prefilled; Save sends only what changed, both in one PATCH; Cancel sends nothing and puts the
 * head back; an empty title is refused before anything is sent; a refusal keeps the drafts with
 * the server's sentence.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class TaskHeadSingleEditorUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private val artin = MemberProfile(id = MemberId("user-artin"), displayName = "artin", handle = "artin", kind = MemberKind.Human)

    private val task =
        TaskSummary(
            id = TaskId("task-204"),
            title = "Ship Mobile 1.38.0",
            status = TaskStatus.InProgress,
            taskNumber = 204,
            channelId = ChannelId("channel-apps"),
            channelName = "proj-apps",
            creator = artin,
            description = "Cut the release branch and run the QA pass.",
            updatedAtLabel = "2026-12-09T11:14:00.000Z",
            createdAt = "2026-12-09T11:14:00.000Z",
            revision = 5L,
        )

    private val sent = mutableListOf<Pair<TaskAmendPatch, Long?>>()

    /** Mounts the head; [answer] is the server's answer to each save (the task as saved by default). */
    private fun ComposeUiTest.mount(
        task: TaskSummary = this@TaskHeadSingleEditorUiTest.task,
        answer: (TaskAmendPatch) -> TaskAmendResult = { patch -> TaskAmendResult.Saved(task.applied(patch)) },
    ): TaskHeadScrollState {
        val scrollState = TaskHeadScrollState()
        setContent {
            var current by remember { mutableStateOf(task) }
            Host {
                Box(Modifier.fillMaxSize()) {
                    TaskConversationHeadRoute(
                        task = current,
                        state = TaskConversationHeaderState(ChannelId("conv-204")),
                        details = TaskConversationDetailsState(),
                        statusUpdating = false,
                        assigneeCandidates = listOf(artin),
                        timeContext = null,
                        onUpdateStatus = {},
                        onAssign = {},
                        onOpenSource = {},
                        onOpenEarlierDiscussion = {},
                        scrollState = scrollState,
                        placement = TaskHeadPlacement.FirstRow,
                        onAmend = { patch, revision ->
                            sent += patch to revision
                            answer(patch).also { result -> if (result is TaskAmendResult.Saved) current = result.task }
                        },
                    )
                }
            }
        }
        waitForIdle()
        return scrollState
    }

    private fun ComposeUiTest.openEditor() {
        onNodeWithTag(TaskHeadEditTestTag, useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun thePencilOpensBothFieldsPrefilled() =
        runRobolectricComposeUiTest {
            mount()
            openEditor()

            onNodeWithTag(TaskHeadTitleInputTestTag, useUnmergedTree = true).assertTextEquals("Ship Mobile 1.38.0", includeEditableText = true)
            onNodeWithTag(TaskHeadDescriptionInputTestTag, useUnmergedTree = true)
                .assertTextEquals("Cut the release branch and run the QA pass.", includeEditableText = true)
            onNodeWithTag(TaskHeadEditSaveTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHeadEditCancelTestTag, useUnmergedTree = true).assertExists()
        }

    @Test
    fun saveSendsBothChangesInOnePatchAndCloses() =
        runRobolectricComposeUiTest {
            val scrollState = mount()
            openEditor()

            onNodeWithTag(TaskHeadTitleInputTestTag, useUnmergedTree = true).performTextReplacement("Ship Mobile 1.38.1")
            onNodeWithTag(TaskHeadDescriptionInputTestTag, useUnmergedTree = true).performTextReplacement("Hotfix for the call screen.")
            onNodeWithTag(TaskHeadEditSaveTestTag, useUnmergedTree = true).performClick()
            waitForIdle()

            assertEquals(listOf<Pair<TaskAmendPatch, Long?>>(TaskAmendPatch.TitleAndDescription("Ship Mobile 1.38.1", "Hotfix for the call screen.") to 5L), sent)
            assertFalse(scrollState.edit.isOpen)
            onNodeWithText("Ship Mobile 1.38.1").assertExists()
            onNodeWithTag(TaskHeadEditorTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun saveSendsOnlyWhatChanged() =
        runRobolectricComposeUiTest {
            mount()
            openEditor()
            onNodeWithTag(TaskHeadDescriptionInputTestTag, useUnmergedTree = true).performTextReplacement("Only this changed.")
            onNodeWithTag(TaskHeadEditSaveTestTag, useUnmergedTree = true).performClick()
            waitForIdle()

            assertEquals(listOf<Pair<TaskAmendPatch, Long?>>(TaskAmendPatch.Description("Only this changed.") to 5L), sent)
        }

    @Test
    fun cancelSendsNothingAndPutsTheHeadBack() =
        runRobolectricComposeUiTest {
            val scrollState = mount()
            openEditor()
            onNodeWithTag(TaskHeadTitleInputTestTag, useUnmergedTree = true).performTextReplacement("Something else")

            onNodeWithTag(TaskHeadEditCancelTestTag, useUnmergedTree = true).performClick()
            waitForIdle()

            assertTrue(sent.isEmpty())
            assertFalse(scrollState.edit.isOpen)
            onNodeWithText("Ship Mobile 1.38.0").assertExists()
            onNodeWithTag(TaskHeadEditTestTag, useUnmergedTree = true).assertExists()
        }

    @Test
    fun anEmptyTitleIsRefusedBeforeSending() =
        runRobolectricComposeUiTest {
            val scrollState = mount()
            openEditor()
            onNodeWithTag(TaskHeadTitleInputTestTag, useUnmergedTree = true).performTextReplacement("   ")
            onNodeWithTag(TaskHeadEditSaveTestTag, useUnmergedTree = true).performClick()
            waitForIdle()

            assertTrue(sent.isEmpty())
            assertTrue(scrollState.edit.isOpen)
            onNodeWithText("A task needs a title.", useUnmergedTree = true).assertExists()
        }

    @Test
    fun aRefusalKeepsTheDraftsWithTheServersSentence() =
        runRobolectricComposeUiTest {
            val refusal = ScreenError(code = "tasks_amend_403", retryable = false, serverMessage = "You must join this channel to modify tasks")
            val scrollState = mount(answer = { TaskAmendResult.Failed(refusal) })
            openEditor()
            onNodeWithTag(TaskHeadDescriptionInputTestTag, useUnmergedTree = true).performTextReplacement("Rewritten")
            onNodeWithTag(TaskHeadEditSaveTestTag, useUnmergedTree = true).performClick()
            waitForIdle()

            assertTrue(scrollState.edit.isOpen)
            onNodeWithText("You must join this channel to modify tasks", useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHeadDescriptionInputTestTag, useUnmergedTree = true).assertTextEquals("Rewritten", includeEditableText = true)
        }

    @Test
    fun aReadOnlyTaskHasNoPencil() =
        runRobolectricComposeUiTest {
            mount(task = task.copy(readOnlyReason = "historical_joint_task"))
            onNodeWithTag(TaskHeadEditTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) { RaftDesignSystemTheme { content() } }
    }
}

/** [this] task as the server saves [patch] (trimmed; a blank description removed). */
private fun TaskSummary.applied(patch: TaskAmendPatch): TaskSummary =
    when (patch) {
        is TaskAmendPatch.Title -> copy(title = patch.title.trim(), revision = (revision ?: 0L) + 1)
        is TaskAmendPatch.Description -> copy(description = patch.description.trim().ifEmpty { null }, revision = (revision ?: 0L) + 1)
        is TaskAmendPatch.TitleAndDescription ->
            copy(title = patch.title.trim(), description = patch.description.trim().ifEmpty { null }, revision = (revision ?: 0L) + 1)
    }
