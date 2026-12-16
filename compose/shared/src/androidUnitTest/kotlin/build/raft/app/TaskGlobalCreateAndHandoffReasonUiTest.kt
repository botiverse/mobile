package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import build.raft.app.data.TaskCreateDraft
import build.raft.app.data.TaskDetailLoad
import build.raft.app.data.TaskHistoryEvent
import build.raft.app.data.TasksQueryState
import build.raft.app.data.TasksViewMode
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h800dp-xxhdpi")
class TaskGlobalCreateAndHandoffReasonUiTest {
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
    private val reef = MemberProfile(id = MemberId("agent-reef"), displayName = "Reef", handle = "Reef", kind = MemberKind.Agent)

    private val task =
        TaskSummary(
            id = TaskId("task-42"),
            title = "Ship global create & handoff reason",
            status = TaskStatus.Todo,
            taskNumber = 42,
            messageId = MessageId("msg-host"),
            channelId = ChannelId("channel-apps"),
            channelName = "proj-apps",
            updatedAtLabel = "2026-11-28T10:30:00Z",
            createdAt = "2026-11-28T10:30:00Z",
            conversationAnchored = true,
        )

    @Test
    @Config(qualifiers = "w1280dp-h900dp")
    fun tasksToolbarNewTaskButtonInvokesCallback() =
        runRobolectricComposeUiTest {
            var clicked = false
            setContent {
                Host {
                    SharedTasksQueryToolbar(
                        state = TasksQueryState(started = true),
                        scopeCounts = emptyMap(),
                        onIntent = {},
                        selectedMode = TasksViewMode.List,
                        onModeSelected = {},
                        openFilterId = null,
                        onFilterClick = {},
                        onNewTask = { clicked = true },
                    )
                }
            }
            waitForIdle()
            onNodeWithTag(SharedTasksQueryToolbarTags.NewTask).assertIsDisplayed().performClick()
            waitForIdle()
            assertTrue(clicked)
        }

    @Test
    fun createTaskMessageDialogRequiresChannelAndSubmitsParsedDraft() =
        runRobolectricComposeUiTest {
            val submitted = mutableListOf<Triple<ChannelId, TaskCreateDraft, TaskStatus>>()
            val channels =
                listOf(
                    CreateTaskChannelOption(ChannelId("ch-eng"), "#engineering", "engineering"),
                    CreateTaskChannelOption(ChannelId("ch-mob"), "#proj-mobile", "proj-mobile"),
                )
            setContent {
                Host {
                    TaskCreateMessageDialog(
                        channels = channels,
                        defaultChannelId = null,
                        submitting = false,
                        errorText = null,
                        onDismiss = {},
                        onSubmit = { channelId, draft, status -> submitted += Triple(channelId, draft, status) },
                    )
                }
            }
            onNodeWithTag(TaskCreateMessageInputTestTag, useUnmergedTree = true).performTextInput("Fix sync\nCheck retries")
            waitForIdle()

            // Submitting without choosing a channel shows inline channel error and does not submit.
            onNodeWithText("Send and create task", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Pick a channel", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(emptyList(), submitted)

            // Picking a channel clears the error and submits title + description + Todo status.
            onNodeWithTag(TaskCreateMessageChannelTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("#proj-mobile", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Send and create task", useUnmergedTree = true).performClick()
            waitForIdle()

            assertEquals(
                listOf(Triple(ChannelId("ch-mob"), TaskCreateDraft("Fix sync", "Check retries"), TaskStatus.Todo)),
                submitted,
            )
        }

    @Test
    fun taskHistoryTimelineDisplaysHandoffReason() =
        runRobolectricComposeUiTest {
            val details =
                TaskConversationDetailsState(
                    taskId = task.id,
                    history =
                        TaskDetailLoad.Loaded(
                            listOf(
                                TaskHistoryEvent(
                                    id = "ev-handoff",
                                    eventType = "assignee_changed",
                                    actorType = "user",
                                    actorName = "artin",
                                    createdAt = "2026-11-28T10:35:00Z",
                                    payload =
                                        buildJsonObject {
                                            put("assigneeType", "agent")
                                            put("assigneeId", reef.id.value)
                                            put("reason", "Need Android verification")
                                        },
                                )
                            )
                        ),
                )
            setContent {
                Host {
                    Box(Modifier.fillMaxSize()) {
                        TaskConversationHeadRoute(
                            task = task,
                            state = TaskConversationHeaderState(ChannelId("conv-42")),
                            details = details,
                            statusUpdating = false,
                            assigneeCandidates = listOf(artin, reef),
                            timeContext = null,
                            onUpdateStatus = {},
                            onAssign = {},
                            onOpenSource = {},
                            onOpenEarlierDiscussion = {},
                            scrollState = remember { TaskHeadScrollState() },
                            placement = TaskHeadPlacement.FirstRow,
                            viewerUserId = artin.id.value,
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithText("History", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Assigned to Reef", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Need Android verification", useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun assigningToAnotherMemberAsksHandoffReasonWhileSelfAssignWritesImmediately() =
        runRobolectricComposeUiTest {
            val dispatched = mutableListOf<SharedTasksRouteIntent>()
            setContent {
                Host {
                    val edits = remember { TaskHeadEdits { dispatched += it } }
                    Box(Modifier.fillMaxSize()) {
                        TaskConversationHeadRoute(
                            task = task,
                            state = TaskConversationHeaderState(ChannelId("conv-42")),
                            details = TaskConversationDetailsState(),
                            statusUpdating = false,
                            assigneeCandidates = listOf(artin, reef),
                            timeContext = null,
                            onUpdateStatus = { edits.updateStatus(task, it) },
                            onAssign = { edits.assign(task, it) },
                            onAssignWithReason = { member, reason -> edits.assign(task, member, reason) },
                            onOpenSource = {},
                            onOpenEarlierDiscussion = {},
                            scrollState = remember { TaskHeadScrollState() },
                            placement = TaskHeadPlacement.FirstRow,
                            viewerUserId = artin.id.value,
                        )
                    }
                }
            }

            // Self-assign skips the handoff dialog.
            onNodeWithTag(TaskHeadAssigneeTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("artin", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(TaskHandoffReasonDialogTestTag, useUnmergedTree = true).assertDoesNotExist()
            assertEquals(listOf<SharedTasksRouteIntent>(SharedTasksRouteIntent.AssignTask(task, artin, null)), dispatched)

            // Assigning to another member opens the handoff dialog and dispatches with trimmed reason.
            onNodeWithTag(TaskHeadAssigneeTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Reef", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(TaskHandoffReasonDialogTestTag, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("What are you waiting on Reef for? (optional)", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(TaskHandoffReasonInputTestTag, useUnmergedTree = true).performTextInput("  verify Android build ")
            onNodeWithTag(TaskHandoffReasonConfirmTestTag, useUnmergedTree = true).performClick()
            waitForIdle()

            assertEquals(
                listOf<SharedTasksRouteIntent>(
                    SharedTasksRouteIntent.AssignTask(task, artin, null),
                    SharedTasksRouteIntent.AssignTask(task, reef, "verify Android build"),
                ),
                dispatched,
            )
            onNodeWithTag(TaskHandoffReasonDialogTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun handoffDialogWithAnswersFlagRequiresReasonAndSubmitsNormalizedAnswers() =
        runRobolectricComposeUiTest {
            val dispatched = mutableListOf<SharedTasksRouteIntent>()
            setContent {
                Host {
                    CompositionLocalProvider(LocalTaskHandbackAnswersEnabled provides true) {
                        val edits = remember { TaskHeadEdits { dispatched += it } }
                        Box(Modifier.fillMaxSize()) {
                            TaskConversationHeadRoute(
                                task = task,
                                state = TaskConversationHeaderState(ChannelId("conv-42")),
                                details = TaskConversationDetailsState(),
                                statusUpdating = false,
                                assigneeCandidates = listOf(artin, reef),
                                timeContext = null,
                                onUpdateStatus = { edits.updateStatus(task, it) },
                                onAssign = { edits.assign(task, it) },
                                onAssignWithReason = { member, reason -> edits.assign(task, member, reason) },
                                onAssignWithAnswers = { member, reason, answers -> edits.assign(task, member, reason, answers) },
                                onOpenSource = {},
                                onOpenEarlierDiscussion = {},
                                scrollState = remember { TaskHeadScrollState() },
                                placement = TaskHeadPlacement.FirstRow,
                                viewerUserId = artin.id.value,
                            )
                        }
                    }
                }
            }

            onNodeWithTag(TaskHeadAssigneeTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Reef", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag(TaskHandoffAddAnswerTestTag, useUnmergedTree = true).performClick()
            onNodeWithTag(TaskHandoffAddAnswerTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithTag("$TaskHandoffAnswerInputTestTag-0", useUnmergedTree = true).performTextInput("  Ship Friday ")
            onNodeWithTag("$TaskHandoffAnswerInputTestTag-1", useUnmergedTree = true).performTextInput("Wait for Monday")
            waitForIdle()

            // Submitting answers with a blank reason shows the inline error and refuses submit.
            onNodeWithTag(TaskHandoffReasonConfirmTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Say what you're waiting on them for, so the answers have a question.", useUnmergedTree = true)
                .assertIsDisplayed()
            assertEquals(emptyList(), dispatched)

            // Providing a reason clears the error and submits normalized answers.
            onNodeWithTag(TaskHandoffReasonInputTestTag, useUnmergedTree = true).performTextInput("When should we ship?")
            onNodeWithTag(TaskHandoffReasonConfirmTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(
                listOf<SharedTasksRouteIntent>(
                    SharedTasksRouteIntent.AssignTask(
                        task = task,
                        assignee = reef,
                        reason = "When should we ship?",
                        answers = listOf("Ship Friday", "Wait for Monday"),
                    ),
                ),
                dispatched,
            )
            onNodeWithTag(TaskHandoffReasonDialogTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) { RaftDesignSystemTheme { content() } }
    }
}
