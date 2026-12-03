package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.MemberKind
import build.raft.app.model.TaskStatus
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadMessageSourceTaskDoneFoldTestTag
import build.raft.app.thread.ThreadMessageSourceTaskItem
import build.raft.app.thread.raftMessageBodyTextStyle
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Web parity (`botiverse/slock#18027`): channel and DM message source task lists fold Done and
 * Closed tasks behind one `"N completed"` row while any task remains open, expanding in place on
 * tap, and show every row unfolded when all tasks are completed or all tasks are open.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h800dp")
class ThreadMessageSourceTaskFoldUiTest {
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

    private fun task(
        id: String,
        number: Int,
        title: String,
        status: TaskStatus,
        assigneeIsViewer: Boolean = false,
    ): ThreadMessageSourceTaskItem =
        ThreadMessageSourceTaskItem(
            taskId = id,
            taskNumber = number,
            title = title,
            status = status,
            replyCount = 0,
            assigneeId = if (assigneeIsViewer) "user-viewer" else "agent-1",
            assigneeKind = if (assigneeIsViewer) MemberKind.Human else MemberKind.Agent,
            assigneeName = if (assigneeIsViewer) "Artin" else "Juno",
            assigneeIsViewer = assigneeIsViewer,
        )

    private val openTasks =
        listOf(
            task("t-41", 41, "Ship build", TaskStatus.InProgress),
            task("t-42", 42, "Verify rollout", TaskStatus.Todo, assigneeIsViewer = true),
        )

    private val completedTasks =
        listOf(
            task("t-39", 39, "Update changelog", TaskStatus.Done),
            task("t-40", 40, "Cancel old flag", TaskStatus.Closed),
            task("t-43", 43, "Run smoke check", TaskStatus.Done),
            task("t-44", 44, "Archive draft", TaskStatus.Closed),
        )

    private fun ComposeUiTest.showMessage(
        message: RaftThreadMessageItem,
        tasks: List<ThreadMessageSourceTaskItem>,
        alignOwnMessageRight: Boolean = false,
        onOpenSourceTask: (String) -> Unit = {},
        onOpenThread: (String) -> Unit = {},
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    Column(Modifier.width(390.dp)) {
                        ThreadMessageCard(
                            message = message,
                            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                            sourceTasks = tasks,
                            onOpenSourceTask = onOpenSourceTask,
                            alignOwnMessageRight = alignOwnMessageRight,
                            messageAlignmentModeEnabled = alignOwnMessageRight,
                            timestampLabel = "10:30",
                            onShowActions = {},
                            onOpenMember = {},
                            onOpenThread = onOpenThread,
                            onOpenTask = {},
                            onOpenTaskStatusMenu = {},
                            onToggleReaction = {},
                            onOpenAttachment = {},
                            onOpenMarkdownTag = { _, _ -> },
                            onOpenMarkdownUrl = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun channelMessageFoldsCompletedTasksBehindRowAndExpandsInPlace() =
        runRobolectricComposeUiTest {
            val openedTasks = mutableListOf<String>()
            val openedThreads = mutableListOf<String>()
            val channelMessage =
                RaftThreadMessageItem(
                    id = "msg-channel",
                    authorId = "agent-1",
                    authorName = "Juno",
                    authorKind = "agent",
                    body = "Split into six tasks.",
                    timestampLabel = "2026-12-03T10:30:00Z",
                )

            showMessage(
                message = channelMessage,
                tasks = completedTasks + openTasks,
                onOpenSourceTask = { openedTasks += it },
                onOpenThread = { openedThreads += it },
            )

            // Open tasks stay visible; Done and Closed fold behind "4 completed".
            onNodeWithText("Ship build", useUnmergedTree = true).assertExists()
            onNodeWithText("Verify rollout", useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadMessageSourceTaskDoneFoldTestTag).assertExists()
            onNodeWithText("4 completed", useUnmergedTree = true).assertExists()
            onNodeWithText("Update changelog", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Cancel old flag", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Run smoke check", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Archive draft", useUnmergedTree = true).assertDoesNotExist()

            // Tapping the fold row opens the completed tasks in place without opening the thread.
            onNodeWithTag(ThreadMessageSourceTaskDoneFoldTestTag).performClick()
            waitForIdle()
            onNodeWithText("Update changelog", useUnmergedTree = true).assertExists()
            onNodeWithText("Cancel old flag", useUnmergedTree = true).assertExists()
            onNodeWithText("Run smoke check", useUnmergedTree = true).assertExists()
            onNodeWithText("Archive draft", useUnmergedTree = true).assertExists()

            // Tapping a revealed completed task opens it rather than the thread.
            onNodeWithText("Cancel old flag", useUnmergedTree = true).performClick()
            waitForIdle()
            runOnIdle {
                assertEquals(listOf("t-40"), openedTasks)
                assertEquals(emptyList(), openedThreads)
            }

            // Tapping the fold row again collapses completed tasks back.
            onNodeWithTag(ThreadMessageSourceTaskDoneFoldTestTag).performClick()
            waitForIdle()
            onNodeWithText("Update changelog", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Cancel old flag", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun dmMessageFoldsCompletedTasksWhileAnyTaskIsOpen() =
        runRobolectricComposeUiTest {
            val dmMessage =
                RaftThreadMessageItem(
                    id = "msg-dm",
                    authorId = "user-viewer",
                    authorName = "Artin",
                    authorKind = "human",
                    isOwnMessage = true,
                    body = "Tracking these in our DM.",
                    timestampLabel = "2026-12-03T10:35:00Z",
                )

            showMessage(
                message = dmMessage,
                tasks = completedTasks.take(2) + openTasks,
                alignOwnMessageRight = true,
            )

            onNodeWithText("Ship build", useUnmergedTree = true).assertExists()
            onNodeWithText("Verify rollout", useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadMessageSourceTaskDoneFoldTestTag).assertExists()
            onNodeWithText("2 completed", useUnmergedTree = true).assertExists()
            onNodeWithText("Update changelog", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Cancel old flag", useUnmergedTree = true).assertDoesNotExist()

            onNodeWithTag(ThreadMessageSourceTaskDoneFoldTestTag).performClick()
            waitForIdle()
            onNodeWithText("Update changelog", useUnmergedTree = true).assertExists()
            onNodeWithText("Cancel old flag", useUnmergedTree = true).assertExists()
        }

    @Test
    fun messageWithAllCompletedTasksDoesNotFold() =
        runRobolectricComposeUiTest {
            val message =
                RaftThreadMessageItem(
                    id = "msg-all-done",
                    authorId = "agent-1",
                    authorName = "Juno",
                    authorKind = "agent",
                    body = "Everything finished.",
                    timestampLabel = "2026-12-03T10:40:00Z",
                )

            showMessage(message = message, tasks = completedTasks)

            onNodeWithTag(ThreadMessageSourceTaskDoneFoldTestTag).assertDoesNotExist()
            onNodeWithText("Update changelog", useUnmergedTree = true).assertExists()
            onNodeWithText("Cancel old flag", useUnmergedTree = true).assertExists()
            onNodeWithText("Run smoke check", useUnmergedTree = true).assertExists()
            onNodeWithText("Archive draft", useUnmergedTree = true).assertExists()
        }

    @Test
    fun messageWithAllOpenTasksDoesNotFold() =
        runRobolectricComposeUiTest {
            val message =
                RaftThreadMessageItem(
                    id = "msg-all-open",
                    authorId = "agent-1",
                    authorName = "Juno",
                    authorKind = "agent",
                    body = "Still in flight.",
                    timestampLabel = "2026-12-03T10:45:00Z",
                )

            showMessage(message = message, tasks = openTasks)

            onNodeWithTag(ThreadMessageSourceTaskDoneFoldTestTag).assertDoesNotExist()
            onNodeWithText("Ship build", useUnmergedTree = true).assertExists()
            onNodeWithText("Verify rollout", useUnmergedTree = true).assertExists()
        }
}
