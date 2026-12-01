package build.raft.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxTaskConversation
import build.raft.app.data.TaskWaitingAssignedBy
import build.raft.app.data.TaskWaitingOnYou
import build.raft.app.data.TaskWaitingVia
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat24Hour
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.thread.key
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Robolectric UI tests for `task_waiting_on_you_v0` (botiverse/slock #16759) on
 * [ActivityConversationListRow]: wide badge, the phone's words (web at 390px) beside an ordinary
 * task row's pixel, the pixel in a row under 320dp, accessible detail name, live-task in-place
 * clearing, and flag-off suppression.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h800dp")
class ActivityTaskWaitingUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val sinceIso = "2026-11-26T10:00:00Z"
    private val nowContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            nowEpochMillis = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-26T10:05:00Z", 0)),
            timeFormat = RaftTimeFormat24Hour,
        )

    private fun waitingRow(waiting: TaskWaitingOnYou?): InboxItem =
        InboxItem(
            key = "thread:task-conv-1",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("task-conv-1"),
            channelName = "general",
            threadChannelId = ChannelId("task-conv-1"),
            parentChannelId = ChannelId("ch-1"),
            parentChannelName = "general",
            parentChannelKind = ConversationKind.Channel,
            latestActivityPreview = "Assigned for review",
            latestActivitySenderName = "Alice",
            latestActivitySenderKind = MemberKind.Human,
            latestActivityAt = sinceIso,
            taskNumber = 12,
            taskStatus = TaskStatus.InProgress,
            taskConversation = InboxTaskConversation(taskId = TaskId("task-1"), taskTitle = "Ship parity fix"),
            taskWaiting = waiting,
        )

    private fun ComposeUiTest.showTaskRow(
        scale: RaftScale,
        waiting: TaskWaitingOnYou?,
        liveTasksById: Map<TaskId, TaskSummary> = emptyMap(),
        taskWaitingEnabled: Boolean = true,
        rowWidth: Dp? = null,
    ) {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val row = waitingRow(waiting)
        val context =
            ActivityConversationListContext(
                currentMemberId = "user-me",
                channelSymbolsByChannelId = mapOf("ch-1" to "#"),
                liveTasksById = liveTasksById,
                taskWaitingEnabled = taskWaitingEnabled,
            )
        setContent {
            RaftTheme(
                appearance = RaftAppearance.Light,
                scale = scale,
                pointerInput = if (scale == RaftScale.Wide) RaftPointerInput.Fine else RaftPointerInput.Touch,
            ) {
                ActivityConversationListRow(
                    item = row,
                    model = row.activityConversationRowModel(context, InboxFilter.All),
                    divider = false,
                    selected = false,
                    timeContext = nowContext,
                    agentStatusResolver = EmptyRaftAgentStatusResolver,
                    canMarkDone = true,
                    openGestureKey = row.key,
                    captureMenuAnchor = false,
                    onOpen = {},
                    onOpenMenu = {},
                    modifier =
                        (if (rowWidth != null) Modifier.width(rowWidth) else Modifier.fillMaxWidth()).testTag("task-row"),
                    onSwipeDone = {},
                )
            }
        }
    }

    @Test
    fun wideRowShowsWaitingBadgeWithAssignDetailInAccessibleName() =
        runRobolectricComposeUiTest {
            showTaskRow(
                scale = RaftScale.Wide,
                waiting =
                    TaskWaitingOnYou(
                        since = sinceIso,
                        via = TaskWaitingVia.Assign,
                        assignedBy = TaskWaitingAssignedBy(MemberKind.Human, "u-alice", "Alice"),
                        reason = "Need your call on API shape",
                        reasonTruncated = true,
                    ),
            )
            onNodeWithTag(ActivityTaskWaitingMarkTag, useUnmergedTree = true)
                .assertExists()
                .assert(form(ActivityTaskWaitingForm.Words))
                .assertContentDescriptionContains("Waiting on you", substring = true)
                .assertContentDescriptionContains("In progress", substring = true)
                .assertContentDescriptionContains("Alice assigned it to you", substring = true)
                .assertContentDescriptionContains("5m ago", substring = true)
                .assertContentDescriptionContains("Need your call on API shape…", substring = true)
        }

    private fun form(expected: ActivityTaskWaitingForm) = SemanticsMatcher.expectValue(ActivityTaskWaitingFormKey, expected)

    @Test
    fun phoneRowShowsWaitingWordsWithFullWaitingAccessibleName() =
        runRobolectricComposeUiTest {
            // A 390dp phone: the row's content box is 350dp, so the chip keeps "Waiting on you".
            showTaskRow(
                scale = RaftScale.Compact,
                waiting =
                    TaskWaitingOnYou(
                        since = sinceIso,
                        via = TaskWaitingVia.Claim,
                    ),
            )
            onNodeWithTag(ActivityTaskWaitingMarkTag, useUnmergedTree = true)
                .assertExists()
                .assert(form(ActivityTaskWaitingForm.Words))
                .assertContentDescriptionContains("Waiting on you", substring = true)
                .assertContentDescriptionContains("You took it", substring = true)
                .assertContentDescriptionContains("5m ago", substring = true)
        }

    @Test
    fun phoneOrdinaryTaskRowKeepsOnlyTheStatusPixel() =
        runRobolectricComposeUiTest {
            showTaskRow(scale = RaftScale.Compact, waiting = null)
            onNodeWithTag(ActivityTaskWaitingMarkTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("In progress", useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Image))
        }

    @Test
    fun phoneRowAt360dpStillShowsWaitingWords() =
        runRobolectricComposeUiTest {
            // Content box 360 - 2 x 8 inset - 2 x 12 padding = 320dp: not under 320, the words stay.
            showTaskRow(
                scale = RaftScale.Compact,
                waiting = TaskWaitingOnYou(since = sinceIso, via = TaskWaitingVia.Claim),
                rowWidth = 360.dp,
            )
            onNodeWithTag(ActivityTaskWaitingMarkTag, useUnmergedTree = true).assert(form(ActivityTaskWaitingForm.Words))
        }

    @Test
    fun rowUnder320dpCollapsesWaitingToPixelKeepingAccessibleName() =
        runRobolectricComposeUiTest {
            // Content box 320 - 40 = 280dp (web `@max-[320px]/inbox-item-row`): only the pixel.
            showTaskRow(
                scale = RaftScale.Compact,
                waiting = TaskWaitingOnYou(since = sinceIso, via = TaskWaitingVia.Claim),
                rowWidth = 320.dp,
            )
            onNodeWithTag(ActivityTaskWaitingMarkTag, useUnmergedTree = true)
                .assert(form(ActivityTaskWaitingForm.Pixel))
                .assertContentDescriptionContains("Waiting on you", substring = true)
                .assertContentDescriptionContains("You took it", substring = true)
        }

    @Test
    fun waitingWordsThresholdMatchesWeb() {
        assertFalse(activityTaskStatusPixelOnlyForRow(350.dp))
        assertFalse(activityTaskStatusPixelOnlyForRow(320.dp))
        assertTrue(activityTaskStatusPixelOnlyForRow(319.dp))
        assertTrue(activityTaskStatusPixelOnlyForRow(280.dp))
    }

    @Test
    fun liveTaskDoneClearsWaitingBadgeInPlace() =
        runRobolectricComposeUiTest {
            val doneTask =
                TaskSummary(
                    id = TaskId("task-1"),
                    title = "Ship parity fix",
                    status = TaskStatus.Done,
                    assignee = MemberProfile(MemberId("user-me"), "Me", "me", MemberKind.Human),
                    updatedAtLabel = sinceIso,
                )
            showTaskRow(
                scale = RaftScale.Wide,
                waiting = TaskWaitingOnYou(since = sinceIso, via = TaskWaitingVia.System),
                liveTasksById = mapOf(TaskId("task-1") to doneTask),
            )
            onNodeWithTag(ActivityTaskWaitingMarkTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun flagOffHidesWaitingBadgeEvenWhenCachedRowHasWaiting() =
        runRobolectricComposeUiTest {
            showTaskRow(
                scale = RaftScale.Wide,
                waiting = TaskWaitingOnYou(since = sinceIso, via = TaskWaitingVia.System),
                taskWaitingEnabled = false,
            )
            onNodeWithTag(ActivityTaskWaitingMarkTag, useUnmergedTree = true).assertDoesNotExist()
        }
}
