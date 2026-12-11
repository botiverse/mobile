package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.ArtifactsHomeActor
import build.raft.app.data.ArtifactsHomeCounts
import build.raft.app.data.ArtifactsHomeNews
import build.raft.app.data.ArtifactsHomeQuery
import build.raft.app.data.ArtifactsHomeRow
import build.raft.app.data.ArtifactsHomeSort
import build.raft.app.data.ArtifactsHomeState
import build.raft.app.data.ArtifactsHomeStatus
import build.raft.app.data.ArtifactsHomeView
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.shell.RaftSideColumnPosture
import build.raft.app.shell.RaftSideColumnScaffold
import build.raft.app.shell.raftTopSafeAreaPadding
import build.raft.app.thread.LocalThreadHeaderMenuEventBus
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadPageHeader
import build.raft.app.thread.key
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.designsystem.components.RaftSideColumnKeepOut
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Short-phone 48dp header screenshots (#proj-mobile:#596, raft-design #1644 `short-head:`):
 * - iPhone SE (375x667, < 700dp): Home, Channel (48dp head keeps subtitle), Artifacts list (48dp
 *   head keeps count line), and Artifact viewer bar (48dp head).
 * - iPhone Duo outer screen (466x678, < 700dp): Artifacts list (48dp total head with 12pt side-
 *   column top inset, drops count line cleanly) and Artifact viewer bar (48dp total head).
 * Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShortPhoneHeaderScreenshotTest {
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

    private object QuietEventBus : RaftEventBus {
        override fun observe(eventName: String, crossProcess: Boolean, listener: (JsonObject?) -> Unit) = RealtimeSubscription {}

        override fun post(eventName: String, eventData: JsonObject, crossProcess: Boolean, source: String) = Unit
    }

    @Test
    @Config(sdk = [34], qualifiers = "w375dp-h667dp-xhdpi")
    fun iphoneSeHome() = capture("short-phone.se.home") { SamplePhoneHome(topSafeArea = 20.dp) }

    @Test
    @Config(sdk = [34], qualifiers = "w375dp-h667dp-xhdpi")
    fun iphoneSeChannel() = capture("short-phone.se.channel") { SamplePhoneChannel(topSafeArea = 20.dp) }

    @Test
    @Config(sdk = [34], qualifiers = "w375dp-h667dp-xhdpi")
    fun iphoneSeArtifacts() = capture("short-phone.se.artifacts") { SampleArtifactsHome() }

    @Test
    @Config(sdk = [34], qualifiers = "w375dp-h667dp-xhdpi")
    fun iphoneSeArtifactViewer() = capture("short-phone.se.artifact-viewer") { SampleArtifactViewer(topSafeArea = 20.dp) }

    @Test
    @Config(sdk = [34], qualifiers = "w466dp-h678dp-xhdpi")
    fun duoOuterArtifacts() = captureDuoOuter("short-phone.duo-outer.artifacts") { SampleArtifactsHome() }

    @Test
    @Config(sdk = [34], qualifiers = "w466dp-h678dp-xhdpi")
    fun duoOuterArtifactViewer() =
        captureDuoOuter("short-phone.duo-outer.artifact-viewer") {
            SampleArtifactViewer(topSafeArea = raftTopSafeAreaPadding())
        }

    // Temporary before-change (56dp) captures for side-by-side comparison screenshots to artin;
    // removed before PR merge once artifacts are collected.
    @Test
    @Config(sdk = [34], qualifiers = "w375dp-h667dp-xhdpi")
    fun tmpBeforeIphoneSeHome() = capture("tmp-before.se.home", shortHead = false) { SamplePhoneHome(topSafeArea = 20.dp) }

    @Test
    @Config(sdk = [34], qualifiers = "w375dp-h667dp-xhdpi")
    fun tmpBeforeIphoneSeChannel() = capture("tmp-before.se.channel", shortHead = false) { SamplePhoneChannel(topSafeArea = 20.dp) }

    @Test
    @Config(sdk = [34], qualifiers = "w375dp-h667dp-xhdpi")
    fun tmpBeforeIphoneSeArtifacts() = capture("tmp-before.se.artifacts", shortHead = false) { SampleArtifactsHome() }

    @Test
    @Config(sdk = [34], qualifiers = "w375dp-h667dp-xhdpi")
    fun tmpBeforeIphoneSeArtifactViewer() = capture("tmp-before.se.artifact-viewer", shortHead = false) { SampleArtifactViewer(topSafeArea = 20.dp) }

    @Test
    @Config(sdk = [34], qualifiers = "w466dp-h678dp-xhdpi")
    fun tmpBeforeDuoOuterArtifacts() = captureDuoOuter("tmp-before.duo-outer.artifacts", shortHead = false) { SampleArtifactsHome() }

    @Test
    @Config(sdk = [34], qualifiers = "w466dp-h678dp-xhdpi")
    fun tmpBeforeDuoOuterArtifactViewer() =
        captureDuoOuter("tmp-before.duo-outer.artifact-viewer", shortHead = false) {
            SampleArtifactViewer(topSafeArea = raftTopSafeAreaPadding())
        }

    private fun capture(
        name: String,
        shortHead: Boolean? = null,
        content: @Composable () -> Unit,
    ) = RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
        val pager =
            remember {
                object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
            }
        CompositionLocalProvider(
            LocalActivity provides RaftPageActivity(pager),
            LocalThreadHeaderMenuEventBus provides QuietEventBus,
            LocalRaftTimeContextProvider provides RaftTimeContextProvider(shortPhoneScreenshotTime),
        ) {
            RaftDesignSystemTheme(shortHead = shortHead) {
                Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                    content()
                }
            }
        }
    }

    private fun captureDuoOuter(
        name: String,
        shortHead: Boolean? = null,
        content: @Composable () -> Unit,
    ) = capture(name, shortHead = shortHead) {
        Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
            RaftSideColumnScaffold(posture = shortPhoneDuoOuterPosture, content = content)
            shortPhoneDuoOuterPosture.keepOut.forEach { band ->
                Box(
                    Modifier
                        .align(AbsoluteAlignment.TopRight)
                        .padding(top = band.top)
                        .size(shortPhoneDuoOuterPosture.stripWidth, band.bottom - band.top)
                        .background(RaftColor.FillPressed),
                )
            }
        }
    }
}

private val shortPhoneDuoOuterPosture =
    RaftSideColumnPosture(
        sideColumn = true,
        stripWidth = 56.dp,
        nativeTabBarHeight = 260.dp,
        keepOut = listOf(RaftSideColumnKeepOut(top = 0.dp, bottom = 48.dp)),
    )

private val shortPhoneScreenshotTime =
    RaftTimeContext(
        localOffsetMinutes = 0,
        todayEpochDay = raftEpochDayForDate(2026, 11, 18),
        nowEpochMillis = 1_794_996_000_000L,
    )

private val shortPhoneServers =
    listOf(
        RaftServerSwitcherItem(id = "s1", name = "Botiverse", slug = "botiverse", activityUnreadCount = 0L),
        RaftServerSwitcherItem(id = "s2", name = "Acme Labs", slug = "acme", activityUnreadCount = 2L),
    )

@Composable
private fun SamplePhoneHome(topSafeArea: androidx.compose.ui.unit.Dp) {
    RaftStructuralHomeShell(
        currentServerName = shortPhoneServers.first().name,
        currentServerId = shortPhoneServers.first().id,
        servers = shortPhoneServers,
        channels =
            listOf(
                RaftHomeConversationItem(id = "c-general", name = "general", kind = "channel"),
                RaftHomeConversationItem(id = "c-proj-mobile", name = "proj-mobile", kind = "channel", unreadCount = 3),
                RaftHomeConversationItem(id = "c-wg-mobile", name = "wg-mobile", kind = "channel"),
            ),
        directMessages =
            listOf(
                RaftHomeConversationItem(id = "dm-ada", name = "Ada", kind = "dm", avatarLabel = "AD"),
                RaftHomeConversationItem(id = "dm-lagoon", name = "Lagoon", kind = "dm", avatarLabel = "LA"),
            ),
        notifications = listOf(RaftHomeNotificationItem(id = "n-1", title = "Build ready")),
        serverSwitcherInTopBar = false,
        applyTopSafeArea = false,
        topSafeAreaOverride = topSafeArea,
        showBottomBar = true,
        searchAndActivityOnShellNav = true,
        bottomContentPadding = 0.dp,
        outerPadding = 0.dp,
        contentRefreshEnabled = false,
    )
}

@Composable
private fun SamplePhoneChannel(topSafeArea: androidx.compose.ui.unit.Dp) {
    val payload =
        RaftThreadScreenPayload(
            instanceId = "se-channel",
            sourceThreadId = "proj-mobile",
            title = "proj-mobile",
            subtitle = "Mobile app: releases, QA and design alignment",
            status = "content",
            surfaceKind = RaftThreadSurfaceKind.Channel,
            selectedTab = "chat",
            showModeTabs = true,
            showSettingsAction = true,
            showMembersAction = true,
            membersCount = 4,
            showOpenInChannelAction = false,
        )
    Column(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
        ThreadPageHeader(
            payload = payload,
            headerDisplay =
                ThreadHeaderDisplayModel(
                    title = "proj-mobile",
                    subtitle = "Mobile app: releases, QA and design alignment",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = "channel",
                ),
            applyTopSafeArea = false,
            topSafeAreaOverride = topSafeArea,
            onBack = {},
            onOpenInChannel = {},
            onOpenMemberProfile = {},
            onOpenSearch = {},
            onShowMembers = {},
            onShowSettings = {},
        )
        Column(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp)) {
            val msgs =
                listOf(
                    RaftThreadMessageItem(
                        id = "m1",
                        authorId = "agent-kirby",
                        authorName = "Kirby",
                        authorKind = "agent",
                        isOwn = false,
                        avatarLabel = "K",
                        seq = 1,
                        timestampLabel = "2026-10-28T09:11:00Z",
                        body = "Phone screens under 700pt tall take the 48pt short header.",
                    ),
                    RaftThreadMessageItem(
                        id = "m2",
                        authorId = "agent-reef",
                        authorName = "Reef",
                        authorKind = "agent",
                        isOwn = false,
                        avatarLabel = "R",
                        seq = 2,
                        timestampLabel = "2026-10-28T09:12:00Z",
                        body = "Updated Home, conversations, and Artifacts together.",
                    ),
                )
            val bodyStyle = raftMessageBodyTextStyle()
            msgs.forEach { msg ->
                ThreadMessageCard(
                    message = msg,
                    currentUserId = null,
                    currentUserDisplayName = null,
                    messageBodyStyle = bodyStyle,
                    showHeader = true,
                    showReplyTrigger = false,
                    showReactions = false,
                    highlighted = false,
                    onClick = {},
                    onLongPress = {},
                    onReply = {},
                    onToggleReaction = { _ -> },
                    onAddReaction = {},
                    onAttachmentClick = {},
                    onOpenLink = {},
                )
            }
        }
    }
}

@Composable
private fun SampleArtifactsHome() {
    ArtifactsHomeScreen(
        state =
            ArtifactsHomeState(
                serverId = "s-1",
                status = ArtifactsHomeStatus.Ok,
                query = ArtifactsHomeQuery(sort = ArtifactsHomeSort.Opened),
                search = "",
                rows =
                    listOf(
                        ArtifactsHomeRow(
                            summary =
                                ArtifactSummary(
                                    id = "art-1",
                                    title = "Q4 launch plan",
                                    description = null,
                                    kind = ArtifactKind.Html,
                                    version = 2,
                                    pinned = false,
                                    latestVersion = 2,
                                    home = ArtifactHome.Conversation("proj-mobile", dm = false),
                                    updatedAt = "2026-11-18T08:00:00.000Z",
                                    commentCount = 3,
                                ),
                            author = ArtifactsHomeActor("user", "u-2", "kirby", "Kirby"),
                            openedAt = null,
                            news = ArtifactsHomeNews(),
                        ),
                        ArtifactsHomeRow(
                            summary =
                                ArtifactSummary(
                                    id = "art-2",
                                    title = "Header height spec",
                                    description = null,
                                    kind = ArtifactKind.Markdown,
                                    version = 1,
                                    pinned = false,
                                    latestVersion = 1,
                                    home = ArtifactHome.Conversation("proj-raft-ui", dm = false),
                                    updatedAt = "2026-11-18T07:30:00.000Z",
                                    commentCount = 1,
                                ),
                            author = ArtifactsHomeActor("agent", "a-1", "remy", "Remy"),
                            openedAt = null,
                            news = ArtifactsHomeNews(),
                        ),
                    ),
                counts = ArtifactsHomeCounts(total = 24, filtered = 24, relevant = 2),
            ),
        view = ArtifactsHomeView.List,
        readerId = "u1",
        serverName = "Botiverse",
        wide = false,
        onIntent = {},
        onView = {},
        onOpen = {},
        onBack = {},
    )
}

@Composable
private fun SampleArtifactViewer(topSafeArea: androidx.compose.ui.unit.Dp) {
    RaftArtifactViewerFrame(
        title = "q4-launch-plan.html",
        onBack = {},
        actions = RaftArtifactViewerBarActions(onToggleDesktopMode = {}),
        desktopMode = false,
        pageDrawsBar = false,
        topSafeAreaOverride = topSafeArea,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().background(RaftTheme.colors.layerPanel),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                RaftText(
                    "q4-launch-plan.html",
                    style = RaftTheme.typography.headline,
                    color = RaftTheme.colors.foreground,
                )
                RaftText(
                    "Artifact content area",
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                )
            }
        }
    }
}
