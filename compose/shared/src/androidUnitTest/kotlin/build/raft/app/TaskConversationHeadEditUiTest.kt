package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.SharedTasksRouteIntent
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.TaskDetailLoad
import build.raft.app.data.TaskSourceMessagePreview
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.designsystem.components.LocalRaftCopyHandler
import build.raft.designsystem.components.RaftCopyHandler
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The task head's two editors on a phone, laid out as the task conversation page lays them out
 * (the head the first row of a short conversation) and on the pending task page: tapping the Status chip opens the status menu and a pick dispatches the task
 * channel store's UpdateStatus; tapping the Assignee opens the picker and a pick dispatches
 * AssignTask (web TaskProperties' InlineBadgeEditors, slock staging 2d1156a89). A read-only task
 * has neither editor.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class TaskConversationHeadEditUiTest {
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

    private val dispatched = mutableListOf<SharedTasksRouteIntent>()

    private val artin = MemberProfile(id = MemberId("user-artin"), displayName = "artin", handle = "artin", kind = MemberKind.Human)
    private val lagoon = MemberProfile(id = MemberId("agent-lagoon"), displayName = "Lagoon", handle = "lagoon", kind = MemberKind.Agent)

    private val task =
        TaskSummary(
            id = TaskId("task-35"),
            title = "Task header controls do nothing when tapped",
            status = TaskStatus.InReview,
            taskNumber = 35,
            messageId = MessageId("msg-host"),
            channelId = ChannelId("channel-apps"),
            channelName = "proj-apps",
            assignee = artin,
            creator = MemberProfile(id = MemberId("app-father"), displayName = "AppFather", handle = "appfather", kind = MemberKind.Agent),
            updatedAtLabel = "2026-11-03T10:30:00Z",
            createdAt = "2026-11-03T10:30:00Z",
            hostMessageId = MessageId("msg-host"),
        )

    @Test
    fun onThePendingTaskPageTheStatusChipAndTheAssigneeWorkTheSameWay() =
        runRobolectricComposeUiTest {
            // As the app shows it: full screen in its own dialog window over the host page.
            setContent { Host { TaskPendingConversationWindow(onDismissRequest = {}) { PendingPage(task) } } }

            onNodeWithTag(TaskHeadStatusTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Closed").performClick()
            waitForIdle()
            onNodeWithTag(TaskHeadAssigneeTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Unassigned").performClick()
            waitForIdle()

            assertEquals(
                listOf(SharedTasksRouteIntent.UpdateStatus(task, TaskStatus.Closed), SharedTasksRouteIntent.AssignTask(task, null)),
                dispatched,
            )
        }

    @Test
    fun sourceTimestampUsesLocalTimeProviderWhenCallerPassesDaylessOrNullTimeContext() =
        runRobolectricComposeUiTest {
            val today = raftEpochDayForDate(2026, 11, 21)
            val provider =
                RaftTimeContextProvider(
                    RaftTimeContext(
                        localOffsetMinutes = -420,
                        todayEpochDay = today,
                        nowEpochMillis = null,
                    )
                )
            val taskWithSource =
                task.copy(
                    hostMessageId = null,
                    sourceMessageId = MessageId("msg-src"),
                    sourceMessageReported = true,
                )
            val details =
                TaskConversationDetailsState(
                    taskId = taskWithSource.id,
                    sourceMessageId = MessageId("msg-src"),
                    source =
                        TaskDetailLoad.Loaded(
                            TaskSourceMessagePreview(
                                messageId = MessageId("msg-src"),
                                author = artin,
                                firstLine = "Task detail check",
                                createdAt = "2026-11-21T21:26:57.189Z",
                            )
                        ),
                )
            var contextState by mutableStateOf<RaftTimeContext?>(
                RaftTimeContext(localOffsetMinutes = -420, todayEpochDay = null, nowEpochMillis = null)
            )
            setContent {
                Host {
                    CompositionLocalProvider(LocalRaftTimeContextProvider provides provider) {
                        val scrollState = remember { TaskHeadScrollState() }
                        TaskConversationHeadRoute(
                            task = taskWithSource,
                            state = TaskConversationHeaderState(ChannelId("conv-35")),
                            details = details,
                            statusUpdating = false,
                            assigneeCandidates = listOf(artin, lagoon),
                            timeContext = contextState,
                            onUpdateStatus = {},
                            onAssign = {},
                            onOpenSource = {},
                            onOpenEarlierDiscussion = {},
                            scrollState = scrollState,
                            placement = TaskHeadPlacement.FirstRow,
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText("14:26", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("2026-11-21T21:26:57.189Z", useUnmergedTree = true).assertDoesNotExist()

            // Null caller timeContext also resolves through LocalRaftTimeContextProvider DI.
            runOnIdle { contextState = null }
            waitForIdle()
            onNodeWithText("14:26", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("2026-11-21T21:26:57.189Z", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun longPressingTaskHeadTitleAndDescriptionOpensSelectTextSheetAndCopies() =
        runRobolectricComposeUiTest {
            val copied = mutableListOf<String>()
            val taskWithDescription =
                task.copy(
                    title = "Verify iOS card text copy",
                    description = "Line one of the task spec.\nLine two with details to copy.",
                )
            setContent {
                Host {
                    CompositionLocalProvider(LocalRaftCopyHandler provides RaftCopyHandler { copied += it }) {
                        val scrollState = remember { TaskHeadScrollState() }
                        TaskConversationHeadRoute(
                            task = taskWithDescription,
                            state = TaskConversationHeaderState(ChannelId("conv-35")),
                            details = TaskConversationDetailsState(),
                            statusUpdating = false,
                            assigneeCandidates = listOf(artin, lagoon),
                            timeContext = null,
                            onUpdateStatus = {},
                            onAssign = {},
                            onOpenSource = {},
                            onOpenEarlierDiscussion = {},
                            scrollState = scrollState,
                            placement = TaskHeadPlacement.FirstRow,
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithTag(TaskHeadTitleTestTag, useUnmergedTree = true).performTouchInput { longClick() }
            waitForIdle()
            onNodeWithTag("thread_message_selection_text", useUnmergedTree = true).assertExists()
            onNodeWithText("Copy", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf("Verify iOS card text copy"), copied)
            onNodeWithContentDescription("Close", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("thread_message_selection_text", useUnmergedTree = true).assertDoesNotExist()

            onNodeWithTag(TaskHeadDescriptionTestTag, useUnmergedTree = true).performTouchInput { longClick() }
            waitForIdle()
            onNodeWithTag("thread_message_selection_text", useUnmergedTree = true).assertExists()
            onNodeWithText("Copy", useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(
                listOf("Verify iOS card text copy", "Line one of the task spec.\nLine two with details to copy."),
                copied,
            )
        }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) { RaftDesignSystemTheme { content() } }
    }

    /**
     * ThreadPage's task conversation on a phone: the top bar, the head above the messages
     * ([TaskHeadPlacement.Page], no room: it holds the page's effects),
     * the messages with the head as their first row ([TaskHeadPlacement.FirstRow]; a short
     * conversation, so it is in view), and the head pulled down from the bar over them
     * ([TaskHeadPlacement.PullDown], up while the row is in view).
     */
    @Composable
    private fun ConversationPage(task: TaskSummary) {
        val scrollState = remember { TaskHeadScrollState() }
        val edits = remember { TaskHeadEdits { dispatched += it } }
        val route: @Composable (TaskHeadPlacement) -> Unit =
            remember(task) {
                { placement ->
                    TaskConversationHeadRoute(
                        task = task,
                        state = TaskConversationHeaderState(ChannelId("conv-35")),
                        details = TaskConversationDetailsState(),
                        statusUpdating = false,
                        assigneeCandidates = listOf(artin, lagoon),
                        timeContext = null,
                        onUpdateStatus = { edits.updateStatus(task, it) },
                        onAssign = { edits.assign(task, it) },
                        onOpenSource = {},
                        onOpenEarlierDiscussion = {},
                        scrollState = scrollState,
                        placement = placement,
                    )
                }
            }
        val headRow = rememberTaskConversationHeadRow(scrollState) { route(TaskHeadPlacement.FirstRow) }
        Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas).taskHeadFloatOutsidePress(scrollState)) {
            Box(Modifier.fillMaxWidth().height(56.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize()) {
                    route(TaskHeadPlacement.Page)
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth().nestedScroll(scrollState.connection),
                        reverseLayout = true,
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Top,
                    ) {
                        items(3) { index -> RaftText("Message $index", Modifier.padding(16.dp)) }
                        // Reversed: the last row is the top one, where the conversation begins.
                        item { TaskConversationHeadRowContent(headRow) }
                    }
                }
                route(TaskHeadPlacement.PullDown)
            }
        }
    }

    @Composable
    private fun PendingPage(task: TaskSummary) {
        val edits = remember { TaskHeadEdits { dispatched += it } }
        TaskPendingConversationPage(
            task = task,
            details = TaskHeadDetailsHandle(TaskConversationDetailsState(), null),
            members = listOf(artin, lagoon),
            timeContext = null,
            editable = true,
            statusUpdating = false,
            sending = false,
            errorText = null,
            joined = true,
            draft = "",
            onDraftChange = {},
            onBack = {},
            onSend = {},
            onJoin = {},
            onUpdateStatus = { edits.updateStatus(task, it) },
            onAssign = { edits.assign(task, it) },
        )
    }
}
