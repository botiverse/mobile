package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ArtifactKind
import build.raft.app.data.SharedToAnswerState
import build.raft.app.data.ToAnswerAddressee
import build.raft.app.data.ToAnswerCardKind
import build.raft.app.data.ToAnswerConversation
import build.raft.app.data.ToAnswerItem
import build.raft.app.data.ToAnswerRequester
import build.raft.app.data.ToAnswerRequesterType
import build.raft.app.data.ToAnswerStatus
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The rows Jasper's rulings on the #proj-mobile:#563 audit's B list changed (#proj-mobile:#566),
 * at a 412dp phone: the To-answer row's "Asks you" sticker (B3), the in-app browser head's tab
 * count beside More (B8) and the mini window's head of window buttons (B10). The image editor's
 * text tool (B4) is in [ComposerImageEditorScreenshotTest], the migration target pickers (B6) in
 * [AgentMigrationTargetListScreenshotTest]. Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AuditBRulingsScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test @Config(sdk = [34], qualifiers = "w412dp-h360dp-xxhdpi")
    fun toAnswerYouBadge() {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        capture("audit.b.to-answer") {
            ActivityToAnswerList(
                state = toAnswerState,
                pullRefreshing = false,
                timeContext = timeContext,
                onOpenItem = {},
                onRetry = {},
                onPullRefresh = {},
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    @Test @Config(sdk = [34], qualifiers = "w412dp-h120dp-xxhdpi")
    fun browserTabCount() =
        capture("audit.b.browser-tab-count") {
            RaftAppBrowserTopBar(
                isRaftApp = true,
                isOutboundChild = false,
                currentUrl = "https://tracker.example/views/19",
                appName = "Tracker",
                appLogoUrl = null,
                signedInAsName = "Mia",
                openTabCount = 3,
                onOpenSwitcher = {},
                onBack = {},
                onClosePage = {},
                onReload = {},
                onShare = {},
                onCopyLink = {},
                onOpenInBrowser = {},
            )
        }

    @Test @Config(sdk = [34], qualifiers = "w412dp-h760dp-xxhdpi")
    fun miniWindowHead() =
        capture("audit.b.mini-window") {
            RaftFloatingMiniWindowOverlay(
                identity = RaftMiniWindowHeaderIdentity.Artifact(title = "Q4 Launch Plan", kind = ArtifactKind.Html),
                placement = RaftFloatingMiniWindowPlacement(),
                onPlacementChange = {},
                onCollapseToPill = {},
                onExpandToFullScreen = {},
                onClose = {},
                topSafeArea = 44.dp,
                bottomSafeArea = 34.dp,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { RaftText("Mini body") }
            }
        }

    private fun capture(name: String, content: @Composable () -> Unit) =
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                // Cropped strips of a standard 412dp phone (not a short phone screen).
                RaftDesignSystemTheme(forceDark = false, shortHead = false) {
                    Box(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) { content() }
                }
            }
        }

    private val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 11, 27),
            // 2026-11-27T10:05:00Z
            nowEpochMillis = 1_795_860_300_000L,
        )

    private val toAnswerState =
        SharedToAnswerState(
            serverId = "srv-1",
            items =
                listOf(
                    ToAnswerItem(
                        messageId = "m1",
                        kind = ToAnswerCardKind.Question,
                        addressee = ToAnswerAddressee.You,
                        conversation = ToAnswerConversation("chan-1", "channel", "proj-mobile"),
                        requester = ToAnswerRequester(ToAnswerRequesterType.Agent, "agent-1", "Lagoon"),
                        text = "Where should an iOS push land when tapped?",
                        moreQuestions = 1,
                        createdAt = "2026-11-27T10:02:00Z",
                    ),
                    ToAnswerItem(
                        messageId = "m2",
                        kind = ToAnswerCardKind.Confirm,
                        addressee = ToAnswerAddressee.Anyone,
                        conversation = ToAnswerConversation("chan-2", "channel", "wg-mobile-sync"),
                        requester = ToAnswerRequester(ToAnswerRequesterType.Agent, "agent-2", "Reef"),
                        text = "OK to submit 1.4.2 for review?",
                        moreQuestions = 0,
                        createdAt = "2026-11-27T10:00:00Z",
                    ),
                ),
            count = 2,
            status = ToAnswerStatus.Loaded,
        )
}
