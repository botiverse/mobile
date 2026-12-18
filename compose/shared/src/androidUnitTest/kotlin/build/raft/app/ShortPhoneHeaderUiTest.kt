package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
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
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadPageHeader
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftSideColumnKeepOut
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phone header rule by orientation (artin 2026-12-18 #proj-mobile:158c7b17, replacing
 * raft-design #1644's `< 700dp` rule):
 * - In the phone layout, a screen held sideways (iPhone SE 667x375, iPhone Duo outer 678x466)
 *   uses a 48dp head (`RaftControlMetrics.MobilePhoneShortHead`) with 27dp `Sm` head avatar.
 * - Held upright, every phone (iPhone SE 375x667, iPhone Duo outer 466x678, standard 390x844)
 *   keeps the 56dp head and 35dp `Md` head avatar.
 * - When the title + subtitle do not fit vertically (e.g. Duo outer's 12pt side-column top inset
 *   leaving 35dp inside the 48dp head, or large Dynamic Type), the subtitle drops cleanly and
 *   only the title is shown.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
class ShortPhoneHeaderUiTest {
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
    @Config(sdk = [34], qualifiers = "w667dp-h375dp-land-xhdpi")
    fun iphoneSeSidewaysUses48DpHeaderAndKeepsSubtitleWhenItFits() =
        runRobolectricComposeUiTest {
            var resolvedHeadHeight = 0.dp
            var resolvedAvatar = RaftAvatarSize.Md
            var headerHeightDp = 0f
            setContent {
                val density = LocalDensity.current
                Host {
                    val controls = RaftTheme.controls
                    SideEffect {
                        resolvedHeadHeight = controls.headHeight
                        resolvedAvatar = controls.headAvatar
                    }
                    Box(Modifier.onGloballyPositioned { headerHeightDp = with(density) { it.size.height.toDp().value } }) {
                        SampleChannelHeader(applyTopSafeArea = false)
                    }
                }
            }
            assertEquals(48.dp, resolvedHeadHeight)
            assertEquals(RaftAvatarSize.Sm, resolvedAvatar)
            assertNearDp(48f, headerHeightDp, "iPhone SE sideways channel header height")
            onNodeWithText("proj-mobile").assertIsDisplayed()
            onNodeWithText("Mobile app releases and Duo layout").assertIsDisplayed()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w667dp-h375dp-land-xhdpi")
    fun iphoneSeSidewaysDropsSubtitleWhenLargeTextExceeds48DpHead() =
        runRobolectricComposeUiTest {
            setContent {
                val base = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.6f)) {
                    Host {
                        SampleChannelHeader(applyTopSafeArea = false)
                    }
                }
            }
            onNodeWithText("proj-mobile").assertIsDisplayed()
            onNodeWithText("Mobile app releases and Duo layout").assertDoesNotExist()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w678dp-h466dp-land-xhdpi")
    fun duoOuterSidewaysUses48DpTotalHeadAndDropsSubtitleWhenTopInsetLeaves35Dp() =
        runRobolectricComposeUiTest {
            var resolvedHeadHeight = 0.dp
            var headerHeightDp = 0f
            setContent {
                val density = LocalDensity.current
                Host {
                    val controls = RaftTheme.controls
                    SideEffect { resolvedHeadHeight = controls.headHeight }
                    RaftSideColumnScaffold(posture = duoOuterPosture) {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.onGloballyPositioned { headerHeightDp = with(density) { it.size.height.toDp().value } }) {
                                SampleChannelHeader(applyTopSafeArea = true)
                            }
                        }
                    }
                }
            }
            assertEquals(48.dp, resolvedHeadHeight)
            assertNearDp(48f, headerHeightDp, "Duo outer sideways total header height (12pt top inset inside 48pt)")
            onNodeWithText("proj-mobile").assertIsDisplayed()
            onNodeWithText("Mobile app releases and Duo layout").assertDoesNotExist()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w678dp-h466dp-land-xhdpi")
    fun duoOuterSidewaysPanelBackHeaderUses48DpTotalHeadAndDropsSubtitle() =
        runRobolectricComposeUiTest {
            var headerHeightDp = 0f
            setContent {
                val density = LocalDensity.current
                Host {
                    RaftSideColumnScaffold(posture = duoOuterPosture) {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.onGloballyPositioned { headerHeightDp = with(density) { it.size.height.toDp().value } }) {
                                RaftPanelBackHeader(
                                    title = "Drafts",
                                    subtitle = "3 unsent messages",
                                    onBack = {},
                                    topSafeArea = raftTopSafeAreaPadding(),
                                )
                            }
                        }
                    }
                }
            }
            assertNearDp(48f, headerHeightDp, "Duo outer sideways RaftPanelBackHeader height")
            onNodeWithText("Drafts").assertIsDisplayed()
            onNodeWithText("3 unsent messages").assertDoesNotExist()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w678dp-h466dp-land-xhdpi")
    fun duoOuterSidewaysArtifactsHomeUses48DpHeadAndDropsCountLine() =
        runRobolectricComposeUiTest {
            var resolvedHeadHeight = 0.dp
            setContent {
                Host {
                    val controls = RaftTheme.controls
                    SideEffect { resolvedHeadHeight = controls.headHeight }
                    RaftSideColumnScaffold(posture = duoOuterPosture) {
                        ArtifactsHomeScreen(
                            state = sampleArtifactsState(),
                            view = ArtifactsHomeView.List,
                            readerId = "u1",
                            serverName = "Northwind Labs",
                            wide = false,
                            onIntent = {},
                            onView = {},
                            onOpen = {},
                            onBack = {},
                        )
                    }
                }
            }
            assertEquals(48.dp, resolvedHeadHeight)
            onNodeWithText("Artifacts").assertIsDisplayed()
            onNodeWithTag(ArtifactsHomeTags.Count).assertDoesNotExist()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w667dp-h375dp-land-xhdpi")
    fun iphoneSeSidewaysArtifactsHomeUses48DpHeadAndKeepsCountLine() =
        runRobolectricComposeUiTest {
            var resolvedHeadHeight = 0.dp
            setContent {
                Host {
                    val controls = RaftTheme.controls
                    SideEffect { resolvedHeadHeight = controls.headHeight }
                    ArtifactsHomeScreen(
                        state = sampleArtifactsState(),
                        view = ArtifactsHomeView.List,
                        readerId = "u1",
                        serverName = "Northwind Labs",
                        wide = false,
                        onIntent = {},
                        onView = {},
                        onOpen = {},
                        onBack = {},
                    )
                }
            }
            assertEquals(48.dp, resolvedHeadHeight)
            onNodeWithText("Artifacts").assertIsDisplayed()
            onNodeWithTag(ArtifactsHomeTags.Count).assertIsDisplayed()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w667dp-h375dp-land-xhdpi")
    fun iphoneSeSidewaysArtifactViewerBarUses48DpHead() =
        runRobolectricComposeUiTest {
            var resolvedHeadHeight = 0.dp
            var contentTopDp = 0f
            setContent {
                val density = LocalDensity.current
                Host {
                    val controls = RaftTheme.controls
                    SideEffect { resolvedHeadHeight = controls.headHeight }
                    RaftArtifactViewerFrame(
                        title = "q4-launch-plan.html",
                        onBack = {},
                        actions = RaftArtifactViewerBarActions(onToggleDesktopMode = {}),
                        desktopMode = false,
                        pageDrawsBar = false,
                        topSafeAreaOverride = 0.dp,
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { coords ->
                                    contentTopDp = with(density) { coords.localToRoot(Offset.Zero).y.toDp().value }
                                },
                        )
                    }
                }
            }
            assertEquals(48.dp, resolvedHeadHeight)
            assertNearDp(48f, contentTopDp, "iPhone SE sideways Artifact viewer bar height")
        }

    @Test
    @Config(sdk = [34], qualifiers = "w667dp-h375dp-land-xhdpi")
    fun nestedThemeWithSameCompactScaleInheritsPinnedShortHead() =
        runRobolectricComposeUiTest {
            var innerHeadHeight = 0.dp
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Compact, shortHead = false) {
                    RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Compact) {
                        val controls = RaftTheme.controls
                        SideEffect { innerHeadHeight = controls.headHeight }
                    }
                }
            }
            assertEquals(56.dp, innerHeadHeight)
        }

    @Test
    @Config(sdk = [34], qualifiers = "w375dp-h667dp-xhdpi")
    fun iphoneSeUprightKeeps56DpHeader() =
        runRobolectricComposeUiTest {
            var resolvedHeadHeight = 0.dp
            var resolvedAvatar = RaftAvatarSize.Sm
            var headerHeightDp = 0f
            setContent {
                val density = LocalDensity.current
                Host {
                    val controls = RaftTheme.controls
                    SideEffect {
                        resolvedHeadHeight = controls.headHeight
                        resolvedAvatar = controls.headAvatar
                    }
                    Box(Modifier.onGloballyPositioned { headerHeightDp = with(density) { it.size.height.toDp().value } }) {
                        SampleChannelHeader(applyTopSafeArea = false)
                    }
                }
            }
            assertEquals(56.dp, resolvedHeadHeight)
            assertEquals(RaftAvatarSize.Md, resolvedAvatar)
            assertNearDp(56f, headerHeightDp, "iPhone SE upright channel header height")
            onNodeWithText("proj-mobile").assertIsDisplayed()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w466dp-h678dp-xhdpi")
    fun duoOuterUprightUses56DpTotalHead() =
        runRobolectricComposeUiTest {
            var resolvedHeadHeight = 0.dp
            var headerHeightDp = 0f
            setContent {
                val density = LocalDensity.current
                Host {
                    val controls = RaftTheme.controls
                    SideEffect { resolvedHeadHeight = controls.headHeight }
                    RaftSideColumnScaffold(posture = duoOuterPosture) {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.onGloballyPositioned { headerHeightDp = with(density) { it.size.height.toDp().value } }) {
                                SampleChannelHeader(applyTopSafeArea = true)
                            }
                        }
                    }
                }
            }
            assertEquals(56.dp, resolvedHeadHeight)
            assertNearDp(56f, headerHeightDp, "Duo outer upright total header height (12pt top inset inside 56pt)")
            onNodeWithText("proj-mobile").assertIsDisplayed()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
    fun standardPhoneKeeps56DpHeaderAndSubtitle() =
        runRobolectricComposeUiTest {
            var resolvedHeadHeight = 0.dp
            var resolvedAvatar = RaftAvatarSize.Sm
            var headerHeightDp = 0f
            setContent {
                val density = LocalDensity.current
                Host {
                    val controls = RaftTheme.controls
                    SideEffect {
                        resolvedHeadHeight = controls.headHeight
                        resolvedAvatar = controls.headAvatar
                    }
                    Box(Modifier.onGloballyPositioned { headerHeightDp = with(density) { it.size.height.toDp().value } }) {
                        SampleChannelHeader(applyTopSafeArea = false)
                    }
                }
            }
            assertEquals(56.dp, resolvedHeadHeight)
            assertEquals(RaftAvatarSize.Md, resolvedAvatar)
            assertNearDp(56f, headerHeightDp, "standard phone channel header height")
            onNodeWithText("proj-mobile").assertIsDisplayed()
            onNodeWithText("Mobile app releases and Duo layout").assertIsDisplayed()
        }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
            }
        CompositionLocalProvider(
            LocalActivity provides RaftPageActivity(pager),
            LocalThreadHeaderMenuEventBus provides QuietEventBus,
            LocalRaftTimeContextProvider provides RaftTimeContextProvider(shortPhoneTimeContext),
        ) {
            RaftDesignSystemTheme {
                Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                    content()
                }
            }
        }
    }

    @Composable
    private fun SampleChannelHeader(applyTopSafeArea: Boolean) {
        val payload =
            RaftThreadScreenPayload(
                instanceId = "short-phone-channel",
                sourceThreadId = "proj-mobile",
                title = "proj-mobile",
                subtitle = "Mobile app releases and Duo layout",
                status = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                selectedTab = "chat",
                showModeTabs = true,
                showSettingsAction = true,
            )
        ThreadPageHeader(
            payload = payload,
            headerDisplay =
                ThreadHeaderDisplayModel(
                    title = "proj-mobile",
                    subtitle = "Mobile app releases and Duo layout",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = "channel",
                ),
            applyTopSafeArea = applyTopSafeArea,
            onBack = {},
            onOpenInChannel = {},
            onOpenMemberProfile = {},
            onOpenSearch = {},
            onShowMembers = {},
            onShowSettings = {},
        )
    }

    private fun assertNearDp(expected: Float, actual: Float, label: String) {
        assertTrue(abs(expected - actual) <= 1f, "$label: expected ~${expected}dp, got ${actual}dp")
    }
}

private val duoOuterPosture =
    RaftSideColumnPosture(
        sideColumn = true,
        stripWidth = 56.dp,
        keepOut = listOf(RaftSideColumnKeepOut(top = 0.dp, bottom = 48.dp)),
        nativeTabBarHeight = 260.dp,
    )

private val shortPhoneTimeContext =
    RaftTimeContext(
        localOffsetMinutes = 0,
        todayEpochDay = raftEpochDayForDate(2026, 11, 18),
        nowEpochMillis = 1_794_996_000_000L,
    )

private fun sampleArtifactsState(): ArtifactsHomeState =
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
            ),
        counts = ArtifactsHomeCounts(total = 24, filtered = 24, relevant = 2),
    )
