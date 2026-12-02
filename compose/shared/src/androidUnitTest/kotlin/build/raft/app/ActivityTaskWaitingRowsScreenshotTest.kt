package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxTaskConversation
import build.raft.app.data.TaskWaitingAssignedBy
import build.raft.app.data.TaskWaitingOnYou
import build.raft.app.data.TaskWaitingVia
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.thread.key
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * `task_waiting_on_you_v0` Activity task rows in the compact layout (web `TaskWaitingStatus`): where
 * the line has room (480dp), a task waiting on the reader keeps the "Waiting on you" chip in its
 * status colour while an ordinary task row beside it shows only the status pixel. On a 390dp phone
 * the chip's word would leave the message less than its place and sender with 4em more (raft-ui
 * 0.109.5 `InboxItemStatus`, slock #17783), and on a 320dp phone the row's content box is under
 * 320dp (web `@max-[320px]/inbox-item-row`): the waiting chip is its pixel. Verify / record as
 * [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h360dp-xxhdpi")
class ActivityTaskWaitingRowsScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun waitingRowsPhoneLight() = capture("screens.activity.task-waiting-rows", RaftAppAppearance.Light)

    @Test
    fun waitingRowsPhoneDark() = capture("screens.activity.task-waiting-rows.dark", RaftAppAppearance.Dark)

    @Test
    @Config(qualifiers = "w480dp-h360dp-xxhdpi")
    fun waitingRowsRoomyLight() = capture("screens.activity.task-waiting-rows.w480", RaftAppAppearance.Light)

    @Test
    @Config(qualifiers = "w320dp-h360dp-xxhdpi")
    fun waitingRowsNarrowPhoneLight() = capture("screens.activity.task-waiting-rows.w320", RaftAppAppearance.Light)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftTheme(
                    appearance = if (appearance == RaftAppAppearance.Dark) RaftAppearance.Dark else RaftAppearance.Light,
                    scale = RaftScale.Compact,
                    pointerInput = RaftPointerInput.Touch,
                ) {
                    WaitingRows()
                }
            }
        }
}

private const val WaitingSince = "2026-10-21T15:30:00Z"

private fun waitingTaskRow(
    key: String,
    title: String,
    number: Int,
    status: TaskStatus,
    unread: Int,
    preview: String,
    sender: String,
    waiting: TaskWaitingOnYou?,
): InboxItem =
    InboxItem(
        key = "thread:$key",
        kind = InboxItemKind.Thread,
        channelId = ChannelId(key),
        channelName = "general",
        unreadCount = unread,
        firstUnreadMessageId = if (unread > 0) MessageId("first-$key") else null,
        threadChannelId = ChannelId(key),
        parentChannelId = ChannelId("mobile"),
        parentChannelName = "mobile",
        parentChannelKind = ConversationKind.Channel,
        parentMessagePreview = "#mobile:#$number $title",
        latestActivityPreview = preview,
        latestActivitySenderName = sender,
        latestActivitySenderId = "agent-${sender.lowercase()}",
        latestActivitySenderKind = MemberKind.Agent,
        latestActivityAt = "2026-10-21T15:40:00Z",
        isFollowing = true,
        taskNumber = number,
        taskStatus = status,
        taskConversation = InboxTaskConversation(taskId = TaskId("task-$key"), taskTitle = title),
        taskWaiting = waiting,
    )

@Composable
private fun WaitingRows() {
    val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 8 * 60,
            todayEpochDay = raftEpochDayForDate(2026, 10, 22),
            nowEpochMillis = 1_792_635_000_000L,
        )
    val assigned =
        waitingTaskRow(
            "conv-1", "Review the release notes", 51, TaskStatus.InReview, 2,
            "Can you check the wording before we ship?", "Lagoon",
            TaskWaitingOnYou(
                since = WaitingSince,
                via = TaskWaitingVia.Assign,
                assignedBy = TaskWaitingAssignedBy(MemberKind.Agent, "agent-lagoon", "Lagoon"),
                reason = "Need your call on the wording",
            ),
        )
    val ordinary =
        waitingTaskRow("conv-2", "Task v2 conversation header", 46, TaskStatus.InProgress, 0, "Header bar is in, goldens recorded.", "Volta", null)
    val claimed =
        waitingTaskRow(
            "conv-3", "Fix the share sheet crash", 52, TaskStatus.InProgress, 0,
            "Repro steps are in the thread.", "Scout",
            TaskWaitingOnYou(since = WaitingSince, via = TaskWaitingVia.Claim),
        )
    val context =
        ActivityConversationListContext(
            currentMemberId = "user-me",
            channelSymbolsByChannelId = mapOf("mobile" to "#"),
            taskWaitingEnabled = true,
        )
    Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
        listOf(assigned, ordinary, claimed).forEachIndexed { index, item ->
            ActivityConversationListRow(
                item = item,
                model = item.activityConversationRowModel(context, InboxFilter.All),
                divider = index > 0,
                selected = false,
                timeContext = timeContext,
                agentStatusResolver = EmptyRaftAgentStatusResolver,
                canMarkDone = true,
                openGestureKey = item.key,
                captureMenuAnchor = false,
                onOpen = {},
                onOpenMenu = {},
                modifier = Modifier.fillMaxWidth(),
                onSwipeDone = {},
            )
        }
    }
}
