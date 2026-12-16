package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies `#proj-mobile:#698` Part 2: wide Activity rows narrower than 380dp wrap long previews
 * to two lines (growing taller with content), while 380dp+ rows remain single-line.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w800dp-h600dp-xhdpi")
class ActivityNarrowPreviewUiTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    private val longPreviewItem =
        InboxItem(
            key = "channel:narrow-preview",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("narrow-preview"),
            channelName = "proj-mobile",
            unreadCount = 3,
            hasMention = true,
            lastMessageSenderName = "Jasper",
            lastMessageSenderKind = MemberKind.Agent,
            lastMessagePreview = "列表宽度小于默认的 380 时预览最多两行，第二行末尾省略，行高随之变高；380 及以上保持一行，首图与标题顶对齐。",
            lastMessageAt = "2026-10-22T02:07:00Z",
        )

    private val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 8 * 60,
            todayEpochDay = raftEpochDayForDate(2026, 10, 22),
            nowEpochMillis = 1_792_635_000_000L,
        )

    @Test
    fun wideRowUnder380dpWrapsToTwoLinesAndGrowsTallerThan380dpSingleLine() =
        runRobolectricComposeUiTest {
            var heightAt320Dp = 0f
            var heightAt380Dp = 0f
            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val density = LocalDensity.current
                val context =
                    remember {
                        ActivityConversationListContext(
                            channelSymbolsByChannelId = mapOf("narrow-preview" to "#"),
                        )
                    }
                val model = remember { longPreviewItem.activityConversationRowModel(context, InboxFilter.All) }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftTheme(scale = RaftScale.Wide, pointerInput = RaftPointerInput.Fine) {
                        RaftDesignSystemTheme(forceDark = false, pointerInput = RaftPointerInput.Fine) {
                            Box(
                                Modifier
                                    .width(320.dp)
                                    .onSizeChanged { heightAt320Dp = with(density) { it.height.toDp().value } }
                            ) {
                                ActivityConversationListRow(
                                    item = longPreviewItem,
                                    model = model,
                                    divider = false,
                                    selected = false,
                                    timeContext = timeContext,
                                    agentStatusResolver = EmptyRaftAgentStatusResolver,
                                    canMarkDone = true,
                                    openGestureKey = longPreviewItem.key,
                                    captureMenuAnchor = false,
                                    onOpen = {},
                                    onOpenMenu = {},
                                )
                            }
                            Box(
                                Modifier
                                    .width(380.dp)
                                    .onSizeChanged { heightAt380Dp = with(density) { it.height.toDp().value } }
                            ) {
                                ActivityConversationListRow(
                                    item = longPreviewItem,
                                    model = model,
                                    divider = false,
                                    selected = false,
                                    timeContext = timeContext,
                                    agentStatusResolver = EmptyRaftAgentStatusResolver,
                                    canMarkDone = true,
                                    openGestureKey = "${longPreviewItem.key}:380",
                                    captureMenuAnchor = false,
                                    onOpen = {},
                                    onOpenMenu = {},
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()
            assertTrue(
                heightAt320Dp > heightAt380Dp + 10f,
                "Expected 320dp row ($heightAt320Dp dp) to grow taller for a 2-line preview than 380dp 1-line row ($heightAt380Dp dp)",
            )
        }
}
