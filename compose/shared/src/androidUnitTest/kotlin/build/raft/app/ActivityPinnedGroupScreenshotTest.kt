package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.ActivityPinRow
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxTaskConversation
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
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Phone-width Activity Pinned group (`screens.activity.pinned-group`, `#proj-chat:#78`,
 * `#triage:#1033`, `botiverse/slock#20217`):
 * - Pinned rows reuse the exact ordinary Activity row layout (35dp tile + corner badge, latest
 *   message preview, marks, and timestamp).
 * - Recent pinned rows (< 1h) show relative minutes ("15m"); earlier-day pinned rows show short
 *   dates ("Oct 20", "Oct 15") at rest since no day heading stands over them.
 * - Placeholder pins (no Activity row yet) show only name + marks (plus parent channel for threads
 *   and tasks), with no timestamp and no message line.
 * - Keeps the collapsible `"Pinned N ▾"` heading, `"Show 1 more"` + hidden unread badge past 5,
 *   and is followed by the Today heading and a regular Activity row for direct scale comparison.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h660dp-xxhdpi")
class ActivityPinnedGroupScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun activityPinnedGroupLight() = capture("screens.activity.pinned-group", RaftAppAppearance.Light)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(
            name = name,
            appearance = appearance,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager =
                remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                    }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftTheme(appearance = if (appearance == RaftAppAppearance.Dark) RaftAppearance.Dark else RaftAppearance.Light) {
                    ActivityPinnedGroupVisualContent()
                }
            }
        }
}

@Composable
private fun ActivityPinnedGroupVisualContent() {
    val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 8 * 60,
            todayEpochDay = raftEpochDayForDate(2026, 10, 22),
            nowEpochMillis = 1_792_635_000_000L,
        )
    val pinnedTask =
        InboxItem(
            key = "thread:pin-task-1",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("pin-task-1"),
            channelName = "launch",
            unreadCount = 0,
            threadChannelId = ChannelId("pin-task-1"),
            parentChannelId = ChannelId("launch"),
            parentChannelName = "launch",
            parentChannelKind = ConversationKind.Channel,
            parentMessagePreview = "#launch:#18 Export crashes on files over 20MB when offline",
            latestActivityPreview = "Patch ready for review.",
            latestActivitySenderName = "Scout",
            latestActivitySenderKind = MemberKind.Agent,
            latestActivityAt = "2026-10-22T01:55:00Z",
            isFollowing = true,
            taskNumber = 18,
            taskStatus = TaskStatus.InReview,
            taskConversation = InboxTaskConversation(taskId = TaskId("task-18"), taskTitle = "Export crashes on files over 20MB when offline"),
        )
    val pinnedThreadLaunch =
        InboxItem(
            key = "thread:pin-thread-1",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("pin-thread-1"),
            channelName = "launch",
            unreadCount = 2,
            firstUnreadMessageId = MessageId("first-pin-thread-1"),
            threadChannelId = ChannelId("pin-thread-1"),
            parentChannelId = ChannelId("launch"),
            parentChannelName = "launch",
            parentChannelKind = ConversationKind.Channel,
            parentMessagePreview = "Launch checklist: everything that must land before freeze",
            latestActivityPreview = "Staging check is green, pricing copy still needs review.",
            latestActivitySenderName = "Lagoon",
            latestActivitySenderKind = MemberKind.Agent,
            latestActivityAt = "2026-10-20T09:30:00Z",
            isFollowing = true,
        )
    val pinnedChannelRelease =
        InboxItem(
            key = "channel:release-1-45",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("release-1-45"),
            channelName = "release-1-45",
            unreadCount = 0,
            lastMessageSenderName = "Volta",
            lastMessageSenderKind = MemberKind.Agent,
            lastMessagePreview = "Play production 100% live.",
            lastMessageAt = "2026-10-15T08:10:00Z",
        )
    val pinnedPlaceholderChannel =
        InboxItem(
            key = "channel:ops-quiet",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("ops-quiet"),
            channelName = "ops-quiet",
            unreadCount = 0,
            lastMessagePreview = "",
            lastMessageAt = null,
            latestActivityAt = null,
        )
    val pinnedPlaceholderThread =
        InboxItem(
            key = "thread:pin-thread-2",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("pin-thread-2"),
            channelName = "customers",
            unreadCount = 0,
            threadChannelId = ChannelId("pin-thread-2"),
            parentChannelId = ChannelId("customers"),
            parentChannelName = "customers",
            parentChannelKind = ConversationKind.Channel,
            parentMessagePreview = "Contract questions from Bluebird",
            latestActivityAt = null,
            lastMessageAt = null,
            isFollowing = true,
        )
    val pinnedHiddenAlerts =
        InboxItem(
            key = "channel:ops-alerts",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("ops-alerts"),
            channelName = "ops-alerts",
            unreadCount = 1,
            lastMessageSenderName = "Otto",
            lastMessageSenderKind = MemberKind.Agent,
            lastMessagePreview = "No new alerts in the last hour.",
            lastMessageAt = "2026-10-14T06:00:00Z",
        )
    val pins =
        listOf(
            ActivityPinRow(key = pinnedTask.key, item = pinnedTask, placeholder = false),
            ActivityPinRow(key = pinnedThreadLaunch.key, item = pinnedThreadLaunch, placeholder = false),
            ActivityPinRow(key = pinnedChannelRelease.key, item = pinnedChannelRelease, placeholder = false),
            ActivityPinRow(key = pinnedPlaceholderChannel.key, item = pinnedPlaceholderChannel, placeholder = true),
            ActivityPinRow(key = pinnedPlaceholderThread.key, item = pinnedPlaceholderThread, placeholder = true),
            ActivityPinRow(key = pinnedHiddenAlerts.key, item = pinnedHiddenAlerts, placeholder = false),
        )
    val todayRow =
        InboxItem(
            key = "channel:support",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("support"),
            channelName = "support",
            unreadCount = 2,
            lastMessageSenderName = "Otto",
            lastMessageSenderKind = MemberKind.Agent,
            lastMessagePreview = "Two new tickets about the invoice email, both answered.",
            lastMessageAt = "2026-10-22T02:04:00Z",
        )
    val context =
        ActivityConversationListContext(
            mutedChannelIds = setOf("ops-quiet"),
            channelSymbolsByChannelId =
                mapOf(
                    "launch" to "#",
                    "customers" to "#",
                    "release-1-45" to "#",
                    "ops-quiet" to "#",
                    "ops-alerts" to "#",
                    "support" to "#",
                ),
        )
    val layout = activityRowLayout
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(RaftTheme.colors.layerCanvas)
                .padding(top = layout.listTop),
        verticalArrangement = Arrangement.spacedBy(layout.rowGap),
    ) {
        ActivityPinnedGroup(
            pins = pins,
            collapsed = false,
            onCollapsedChange = {},
            expanded = false,
            onExpandedChange = {},
            onReorder = {},
            background = RaftTheme.colors.layerCanvas,
            horizontalPadding = layout.contentEdge,
            rowGap = layout.rowGap,
        ) { pin, pinModifier, _ ->
            ActivityConversationListRow(
                item = pin.item,
                model = pin.item.activityConversationRowModel(context, InboxFilter.All),
                divider = false,
                selected = false,
                timeContext = timeContext,
                agentStatusResolver = EmptyRaftAgentStatusResolver,
                canMarkDone = pin.item.activityShowsDoneAction(),
                openGestureKey = "pinned:${pin.item.key}",
                captureMenuAnchor = false,
                onOpen = {},
                onOpenMenu = {},
                layout = layout,
                dated = true,
                placeholder = pin.placeholder,
                modifier = pinModifier,
            )
        }
        ActivityDayHeading(
            label = ActivityDayLabel.Today,
            first = false,
            background = RaftTheme.colors.layerCanvas,
            horizontalPadding = layout.contentEdge,
        )
        ActivityConversationListRow(
            item = todayRow,
            model = todayRow.activityConversationRowModel(context, InboxFilter.All),
            divider = false,
            selected = false,
            timeContext = timeContext,
            agentStatusResolver = EmptyRaftAgentStatusResolver,
            canMarkDone = true,
            openGestureKey = todayRow.key,
            captureMenuAnchor = false,
            onOpen = {},
            onOpenMenu = {},
            layout = layout,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
