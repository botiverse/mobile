package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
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
import build.raft.app.data.ArtifactsHomeRow
import build.raft.app.data.ArtifactsHomeState
import build.raft.app.data.ArtifactsHomeStatus
import build.raft.app.data.ArtifactsHomeView
import build.raft.app.data.ChannelAnnouncementKey
import build.raft.app.data.ChannelAnnouncementRepository
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.RaftChannelAnnouncementApi
import build.raft.app.data.SharedChannelAnnouncementStore
import build.raft.app.data.SharedChannelAuthorityStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelCapabilities
import build.raft.app.model.ChannelId
import build.raft.app.model.ChannelViewerAuthority
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric UI tests for Pin / Unpin from Artifacts Home tiles and list rows
 * (`#wg-mobile-sync:#618`, `botiverse/slock#20025`).
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ArtifactsHomePinMenuUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    private val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 12, 25),
            nowEpochMillis = 1_798_200_000_000L,
        )

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private class FakeAnnouncementApi(
        var pinnedId: String? = null,
        var pinnedTitle: String = "Existing rules",
        var failUpdate: Boolean = false,
        var failRead: Boolean = false,
    ) : RaftChannelAnnouncementApi {
        var readCalls = 0
        val updates = mutableListOf<String?>()

        override suspend fun read(serverId: ServerId, channelId: ChannelId, priority: DataRequestPriority): HomeNetworkResponse {
            readCalls += 1
            if (failRead) return HomeNetworkResponse(code = 500, bodyText = null)
            val body =
                if (pinnedId == null) {
                    """{"announcement":null}"""
                } else {
                    """{"announcement":{"artifactId":"$pinnedId","title":"$pinnedTitle","version":1,"updatedAt":"2026-12-25T09:00:00.000Z","updatedBy":{"type":"user","id":"u1","name":"Lagoon"},"note":null,"seen":true}}"""
                }
            return HomeNetworkResponse(code = 200, bodyText = body)
        }

        override suspend fun update(serverId: ServerId, channelId: ChannelId, artifactId: String?): HomeNetworkResponse {
            updates += artifactId
            if (failUpdate) {
                return HomeNetworkResponse(
                    code = 403,
                    bodyText = null,
                    errorBodyText = """{"error":"Permission denied to pin here."}""",
                )
            }
            pinnedId = artifactId
            val body =
                if (artifactId == null) {
                    """{"id":"${channelId.value}","announcement":null}"""
                } else {
                    """{"id":"${channelId.value}","announcement":{"artifactId":"$artifactId","title":"Launch plan","version":1,"updatedAt":"2026-12-25T09:05:00.000Z","updatedBy":{"type":"user","id":"u1","name":"Lagoon"},"note":null,"seen":true}}"""
                }
            return HomeNetworkResponse(code = 200, bodyText = body)
        }
    }

    private fun makeRow(
        id: String,
        title: String,
        home: ArtifactHome,
    ): ArtifactsHomeRow =
        ArtifactsHomeRow(
            summary =
                ArtifactSummary(
                    id = id,
                    title = title,
                    description = null,
                    kind = ArtifactKind.Markdown,
                    version = 1,
                    pinned = false,
                    latestVersion = 1,
                    home = home,
                    authorName = "Lagoon",
                    updatedAt = "2026-12-25T08:00:00.000Z",
                    settledShown = true,
                ),
            author = ArtifactsHomeActor(type = "user", id = "u1", name = "lagoon", displayName = "Lagoon"),
            openedAt = null,
            news = ArtifactsHomeNews(),
            fromAnotherServer = false,
        )

    private fun testHomeSnapshot(
        channels: List<HomeChannelRow> = emptyList(),
        directMessages: List<HomeDirectMessageRow> = emptyList(),
    ): HomeSnapshot =
        HomeSnapshot(
            server = ServerSummary(ServerId("srv-1"), "Raft"),
            currentMember = MemberProfile(id = MemberId("u1"), displayName = "Lagoon", handle = "lagoon", kind = MemberKind.Human),
            channels = channels,
            directMessages = directMessages,
            unreadTotal = 0,
        )

    private fun ComposeUiTest.mountHome(
        rows: List<ArtifactsHomeRow>,
        api: FakeAnnouncementApi,
        authorityStore: SharedChannelAuthorityStore,
        snapshot: HomeSnapshot,
        view: ArtifactsHomeView = ArtifactsHomeView.List,
        successToasts: MutableList<String> = mutableListOf(),
        errorToasts: MutableList<String> = mutableListOf(),
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
            val scope = rememberCoroutineScope()
            val store = remember(api) { SharedChannelAnnouncementStore(ChannelAnnouncementRepository(api), scope) }
            val strings = rememberArtifactPinLocalizedStrings()
            val pinHost =
                remember(store, authorityStore, snapshot) {
                    RaftArtifactPinHost(
                        serverId = "srv-1",
                        announcementStore = store,
                        channelAuthorityStore = authorityStore,
                        homeStateFlow = null,
                        fallbackHomeSnapshot = MutableStateFlow(snapshot),
                        workspaceArtifactsEnabled = { true },
                        featureFlagRevisionFlow = null,
                        scope = scope,
                        stringsProvider = { strings },
                        onSuccessToast = { successToasts += it },
                        onErrorToast = { msg, _ -> errorToasts += msg },
                    )
                }
            RaftDesignSystemTheme {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
                    LocalArtifactPinHost provides pinHost,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        ArtifactsHomeScreen(
                            state =
                                ArtifactsHomeState(
                                    status = ArtifactsHomeStatus.Ok,
                                    rows = rows,
                                    counts = ArtifactsHomeCounts(total = rows.size, filtered = rows.size, relevant = 0),
                                    settledEnabled = true,
                                ),
                            view = view,
                            readerId = "u1",
                            serverName = "Raft",
                            wide = false,
                            onIntent = {},
                            onView = {},
                            onOpen = {},
                            onBack = {},
                        )
                        pinHost.ConfirmDialog()
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.rightClick(tag: String) {
        onNodeWithTag(tag).performMouseInput {
            moveTo(Offset(width * 0.3f, height * 0.5f))
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        waitForIdle()
    }

    @Test
    fun listRowLazyReadsOnMenuOpenPinsDirectlyAndUnpinsWithConfirm() = runRobolectricComposeUiTest {
        val api = FakeAnnouncementApi(pinnedId = null)
        val authorityStore = SharedChannelAuthorityStore()
        authorityStore.writeSingleAnswer(
            authorityStore.captureRequestToken("srv-1"),
            ChannelId("ch-ops"),
            ChannelViewerAuthority(role = "admin", capabilities = ChannelCapabilities(editChannelMetadata = true), revision = 1L),
        )
        val snapshot =
            testHomeSnapshot(
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ch-ops"),
                            channelId = ChannelId("ch-ops"),
                            channelType = "channel",
                            kind = ConversationKind.Channel,
                            name = "ops",
                        ),
                    ),
            )
        val successToasts = mutableListOf<String>()
        val row = makeRow("pt_plan", "Launch plan", ArtifactHome.Conversation(name = "ops", dm = false, channelId = "ch-ops"))
        mountHome(listOf(row), api, authorityStore, snapshot, view = ArtifactsHomeView.List, successToasts = successToasts)

        // Lazy read: closed list row triggers zero reads.
        assertEquals(0, api.readCalls)

        // Open menu -> reads once, offers "Pin to #ops".
        rightClick(ArtifactsHomeTags.Row)
        onNodeWithTag(ArtifactsHomeTags.HomeMenu).assertIsDisplayed()
        onNodeWithTag(ArtifactsHomeTags.HomeMenuSettle).assertIsDisplayed()
        onNodeWithTag(ArtifactsHomeTags.HomeMenuPin).assertIsDisplayed()
        onNodeWithText("Pin to #ops").assertIsDisplayed()
        assertEquals(1, api.readCalls)

        // Click Pin -> pins directly with toast, no confirm dialog.
        onNodeWithTag(ArtifactsHomeTags.HomeMenuPin).performClick()
        waitForIdle()
        assertEquals(listOf<String?>("pt_plan"), api.updates)
        assertEquals(listOf("Pinned to #ops."), successToasts)

        // Reopen menu -> now offers "Unpin from #ops"; clicking opens Unpin confirm dialog with single `#ops`.
        rightClick(ArtifactsHomeTags.Row)
        onNodeWithText("Unpin from #ops").assertIsDisplayed()
        onNodeWithTag(ArtifactsHomeTags.HomeMenuPin).performClick()
        waitForIdle()
        val unpinBodyText =
            onNodeWithText("#ops", substring = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        kotlin.test.assertFalse("##ops" in unpinBodyText, "unpin dialog must not render double hash: $unpinBodyText")
        onNodeWithTag(ChannelAnnouncementTestTags.RemoveConfirm).assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(listOf<String?>("pt_plan", null), api.updates)
    }

    @Test
    fun tileMenuReplaceShowsConfirmDialogAndShowsErrorBannerOnRefusal() = runRobolectricComposeUiTest {
        val api = FakeAnnouncementApi(pinnedId = "pt_old", pinnedTitle = "Old rules", failUpdate = true)
        val authorityStore = SharedChannelAuthorityStore()
        authorityStore.writeSingleAnswer(
            authorityStore.captureRequestToken("srv-1"),
            ChannelId("ch-ops"),
            ChannelViewerAuthority(role = "admin", capabilities = ChannelCapabilities(editChannelMetadata = true), revision = 1L),
        )
        val snapshot =
            testHomeSnapshot(
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ch-ops"),
                            channelId = ChannelId("ch-ops"),
                            channelType = "channel",
                            kind = ConversationKind.Channel,
                            name = "ops",
                        ),
                    ),
            )
        val row = makeRow("pt_new", "Launch plan", ArtifactHome.Conversation(name = "ops", dm = false, channelId = "ch-ops"))
        mountHome(listOf(row), api, authorityStore, snapshot, view = ArtifactsHomeView.Grid)

        rightClick(ArtifactsHomeTags.Tile)
        onNodeWithText("Pin to #ops").assertIsDisplayed()
        onNodeWithTag(ArtifactsHomeTags.HomeMenuPin).performClick()
        waitForIdle()

        // Existing pin -> Replace confirmation dialog appears naming both Artifacts.
        onNodeWithTag(ChannelAnnouncementTestTags.ReplaceConfirm).assertIsDisplayed()
        val dialogBodyText =
            onNodeWithText("Old rules", substring = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString("") { it.text }
        kotlin.test.assertTrue("Launch plan" in dialogBodyText, "expected dialog body to name next artifact, got: $dialogBodyText")
        kotlin.test.assertTrue("#ops" in dialogBodyText, "expected dialog body to name #ops, got: $dialogBodyText")
        kotlin.test.assertFalse("##ops" in dialogBodyText, "replace dialog must not render double hash: $dialogBodyText")

        // Refused PATCH keeps dialog open with server error message.
        onNodeWithTag(ChannelAnnouncementTestTags.ReplaceConfirm).performClick()
        waitForIdle()
        onNodeWithText("Permission denied to pin here.").assertIsDisplayed()
        onNodeWithTag(ChannelAnnouncementTestTags.ReplaceConfirm).assertIsDisplayed()

        // Succeed on retry -> dialog closes.
        api.failUpdate = false
        onNodeWithTag(ChannelAnnouncementTestTags.ReplaceConfirm).performClick()
        waitForIdle()
        onNodeWithTag(ChannelAnnouncementTestTags.ReplaceConfirm).assertDoesNotExist()
        assertEquals(listOf<String?>("pt_new", "pt_new"), api.updates)
    }

    @Test
    fun dmArtifactPinsToDmAndNonEditorChannelOmitsPinItem() = runRobolectricComposeUiTest {
        val api = FakeAnnouncementApi(pinnedId = null)
        val authorityStore = SharedChannelAuthorityStore()
        authorityStore.writeSingleAnswer(
            authorityStore.captureRequestToken("srv-1"),
            ChannelId("ch-readonly"),
            ChannelViewerAuthority(role = "member", capabilities = ChannelCapabilities(editChannelMetadata = false), revision = 1L),
        )
        val snapshot =
            testHomeSnapshot(
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ch-readonly"),
                            channelId = ChannelId("ch-readonly"),
                            channelType = "channel",
                            kind = ConversationKind.Channel,
                            name = "readonly",
                        ),
                    ),
                directMessages =
                    listOf(
                        HomeDirectMessageRow(
                            threadId = ThreadId("dm-tenny"),
                            channelId = ChannelId("dm-tenny"),
                            name = "Tenny",
                        ),
                    ),
            )
        val successToasts = mutableListOf<String>()
        val dmRow = makeRow("pt_dm", "DM doc", ArtifactHome.Conversation(name = "dm:tenny", dm = true, peerDisplayName = "Tenny", channelId = "dm-tenny"))
        mountHome(listOf(dmRow), api, authorityStore, snapshot, successToasts = successToasts)

        rightClick(ArtifactsHomeTags.Row)
        onNodeWithText("Pin to DM with Tenny").assertIsDisplayed()
        onNodeWithTag(ArtifactsHomeTags.HomeMenuPin).performClick()
        waitForIdle()
        assertEquals(listOf("Pinned to DM with Tenny."), successToasts)
    }

    @Test
    fun nonEditorChannelOmitsPinItemFromArtifactsHomeMenu() = runRobolectricComposeUiTest {
        val api = FakeAnnouncementApi(pinnedId = null)
        val authorityStore = SharedChannelAuthorityStore()
        authorityStore.writeSingleAnswer(
            authorityStore.captureRequestToken("srv-1"),
            ChannelId("ch-readonly"),
            ChannelViewerAuthority(role = "member", capabilities = ChannelCapabilities(editChannelMetadata = false), revision = 1L),
        )
        val snapshot =
            testHomeSnapshot(
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ch-readonly"),
                            channelId = ChannelId("ch-readonly"),
                            channelType = "channel",
                            kind = ConversationKind.Channel,
                            name = "readonly",
                        ),
                    ),
            )
        val readOnlyRow = makeRow("pt_ro", "Readonly doc", ArtifactHome.Conversation(name = "readonly", dm = false, channelId = "ch-readonly"))
        mountHome(listOf(readOnlyRow), api, authorityStore, snapshot)
        rightClick(ArtifactsHomeTags.Row)
        onNodeWithTag(ArtifactsHomeTags.HomeMenu).assertIsDisplayed()
        onNodeWithTag(ArtifactsHomeTags.HomeMenuPin).assertDoesNotExist()
    }
}
