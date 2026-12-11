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
import build.raft.app.data.AgentContextView
import build.raft.app.data.AgentContextViewAnswer
import build.raft.app.data.AgentContextViewCompaction
import build.raft.app.data.AgentContextViewMessage
import build.raft.app.data.AgentContextViewMessageRole
import build.raft.app.data.AgentContextViewNamedRef
import build.raft.app.data.AgentContextViewPart
import build.raft.app.data.AgentContextViewSource
import build.raft.app.data.AgentContextViewSourceKind
import build.raft.app.data.AgentContextViewStatus
import build.raft.app.data.AgentContextViewStatusEntry
import build.raft.app.data.AgentContextViewStatusState
import build.raft.app.data.AgentContextViewTokens
import build.raft.app.data.AgentContextViewTrigger
import build.raft.app.data.AgentContextViewVerification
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
 * at a 412dp phone: the To-answer row's "Asks you" sticker (B3), the agent context's send step
 * (B7), the in-app browser head's tab count beside More (B8) and the mini window's head of window
 * buttons (B10). The image editor's text tool (B4) is in [ComposerImageEditorScreenshotTest], the
 * migration target pickers (B6) in [AgentMigrationTargetListScreenshotTest]. Verify / record as
 * [RaftRobolectricScreenshot].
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

    @Test @Config(sdk = [34], qualifiers = "w412dp-h1600dp-xxhdpi")
    fun contextSendStep() =
        capture("audit.b.context-send-step") {
            AgentContextViewPanelSurface(
                request = contextRequest,
                statusEntry = contextStatus,
                answer = AgentContextViewAnswer.Ok(contextView, rawJson = "{}"),
                viewedBy = null,
                retrying = false,
                isSidePanel = false,
                onClose = {},
                onRetry = {},
                onCopyRaw = {},
                onCopyText = {},
                onCopyCallId = {},
                timeContext = timeContext,
            )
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

    private val contextRequest =
        AgentContextViewRequest(
            agentId = "agent-1",
            messageId = "msg-1",
            agentName = "Lagoon",
            agentAvatarWireValue = null,
            messageBody = "Shipped the View Context panel with web parity.",
            createdAtLabel = "11:45",
            channelName = "wg-mobile-sync",
            serverId = "server-1",
            viewerUserId = "user-me",
        )

    private val contextStatus =
        AgentContextViewStatusEntry(
            status =
                AgentContextViewStatus(
                    runtime = "claude-code",
                    computer = AgentContextViewNamedRef("m-1", "Mac Studio"),
                    computerOwner = AgentContextViewNamedRef("u-owner", "Artin"),
                    retainedSince = "2026-11-01T00:00:00Z",
                    retentionDays = 30,
                    state = AgentContextViewStatusState.Available,
                ),
            atMillis = 1_000L,
        )

    private val contextView =
        AgentContextView(
            runtime = "claude-code",
            model = "claude-opus-4-6",
            sessionId = "sess-1",
            requestAt = "2026-11-26T11:44:00Z",
            messageId = "msg-1",
            tokens = AgentContextViewTokens(input = 1000L, cacheRead = 500L, total = 1500L),
            system = emptyList(),
            tools = emptyList(),
            messages =
                listOf(
                    AgentContextViewMessage(
                        role = AgentContextViewMessageRole.User,
                        parts = listOf(AgentContextViewPart.Text("Build View Context")),
                    ),
                    AgentContextViewMessage(
                        role = AgentContextViewMessageRole.Assistant,
                        parts =
                            listOf(
                                AgentContextViewPart.Text("Investigating the web contract."),
                                AgentContextViewPart.ToolUse(
                                    toolName = "Bash",
                                    toolUseId = "call-send",
                                    inputJson = "command: raft message send --target #wg-mobile-sync",
                                    flatArguments = listOf("command" to "raft message send --target #wg-mobile-sync"),
                                    summary = "raft message send",
                                ),
                            ),
                    ),
                ),
            compaction = AgentContextViewCompaction.None,
            trigger = AgentContextViewTrigger(messageIndex = 1, partIndex = 1, toolUseId = "call-send"),
            redactions = emptyMap(),
            source = AgentContextViewSource(kind = AgentContextViewSourceKind.Native, format = "anthropic", version = "1.25.15"),
            verification = AgentContextViewVerification.Verified,
        )
}
