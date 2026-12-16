package build.raft.app

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.thread.key
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import java.time.Duration
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Verifies `#proj-mobile:#698` Part 2:
 * - Wide Activity rows narrower than 380dp wrap long previews to two lines (76dp), while 380dp+
 *   wide rows stay single-line (56dp).
 * - Phone / Compact Activity rows keep the `#proj-mobile:#372` two-line preview at all widths
 *   (including 390dp+).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w800dp-h600dp-xhdpi")
class ActivityNarrowPreviewUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val longRow =
        InboxItem(
            key = "thread:narrow-preview",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("narrow-preview"),
            channelName = "thread",
            threadChannelId = ChannelId("narrow-preview"),
            parentChannelId = ChannelId("mobile"),
            parentChannelName = "mobile",
            parentChannelKind = ConversationKind.Channel,
            parentMessageId = MessageId("parent-narrow"),
            parentMessagePreview = "Narrow tablet Activity row preview",
            latestActivityPreview =
                "This message is long enough to wrap onto a second line and keep going past the two-line clamp so a narrow list grows to 76dp and ellipsizes cleanly.",
            latestActivitySenderName = "Jasper",
            unreadCount = 3,
            hasMention = true,
        )

    private fun measureRowHeightDp(scale: RaftScale, listWidth: Dp): Int {
        var heightPx = -1
        var densityValue = 1f
        val activity = activities.launch()
        RaftAndroidSqlDatabaseContext.init(activity)
        activity.setContent {
            densityValue = LocalDensity.current.density
            RaftTheme(scale = scale) {
                Box(Modifier.width(listWidth).onSizeChanged { heightPx = it.height }) {
                    ActivityConversationListRow(
                        item = longRow,
                        model = longRow.activityConversationRowModel(ActivityConversationListContext(), InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = null,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = longRow.key,
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                    )
                }
            }
        }
        repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        return (heightPx / densityValue).roundToInt()
    }

    @Test
    fun wideRowUnder380dpWrapsToTwoLinesWhile380dpStaysSingleLineAndPhoneKeepsTwoLines() {
        assertEquals(76, measureRowHeightDp(RaftScale.Wide, 320.dp), "320dp wide list wraps preview to 2 lines (76dp)")
        assertEquals(76, measureRowHeightDp(RaftScale.Wide, 379.dp), "379dp wide list wraps preview to 2 lines (76dp)")
        assertEquals(56, measureRowHeightDp(RaftScale.Wide, 380.dp), "380dp wide list keeps 1-line preview (56dp)")
        assertEquals(76, measureRowHeightDp(RaftScale.Compact, 390.dp), "390dp phone keeps #372 2-line preview (76dp)")
    }
}
