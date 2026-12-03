package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.KeyValueChatLayoutPreferenceStore
import build.raft.app.data.RaftDraftChannelPlace
import build.raft.app.data.RaftListPaneKind
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedToAnswerState
import build.raft.app.data.ToAnswerAddressee
import build.raft.app.data.ToAnswerCardKind
import build.raft.app.data.ToAnswerConversation
import build.raft.app.data.ToAnswerItem
import build.raft.app.data.ToAnswerOpened
import build.raft.app.data.ToAnswerRequester
import build.raft.app.data.ToAnswerRequesterType
import build.raft.app.data.ToAnswerStatus
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat24Hour
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.StringDesc
import build.raft.app.shell.LocalRaftPaneGridStore
import build.raft.app.shell.RaftAdaptiveListDetailSplit
import build.raft.app.shell.RaftListPaneWidths
import build.raft.app.shell.RaftPaneGridStore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Wide & narrow Activity "To answer" split-pane UI tests (`slock#18023`, under `to_answer_list`):
 * - Wide layout opens clicked "To answer" rows (channel, same-channel second card, DM, parentless
 *   thread resolved via `GET /channels/:id` fallback into a DM thread, and task via row menu Open)
 *   in the right detail pane beside the Activity list without pushing a full-screen route.
 * - Active/selected highlight tracks the exact opened card while its conversation stays in the
 *   right detail pane, moves cleanly between cards (including two cards in the same channel), and
 *   clears when another conversation or an Artifact takes the detail pane or when the detail closes.
 * - Narrow/phone layout preserves standalone navigation without split-pane highlight.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h900dp-mdpi")
class ActivityWideToAnswerSplitUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    private val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            nowEpochMillis = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-11-27T10:05:00Z", 0)),
            timeFormat = RaftTimeFormat24Hour,
        )

    private val snapshot =
        InboxSnapshot(
            server = ServerSummary(id = ServerId("srv-1"), name = "Northwind Labs"),
            items = emptyList(),
            totalCount = 0,
            totalUnreadCount = 0,
            hasMore = false,
        )

    private val items =
        listOf(
            ToAnswerItem(
                messageId = "m-chan-1",
                kind = ToAnswerCardKind.Question,
                addressee = ToAnswerAddressee.You,
                conversation = ToAnswerConversation("chan-1", "channel", "proj-mobile"),
                requester = ToAnswerRequester(ToAnswerRequesterType.Agent, "agent-1", "Lagoon"),
                text = "Ship wide To answer detail pane?",
                createdAt = "2026-11-27T10:04:00Z",
            ),
            ToAnswerItem(
                messageId = "m-chan-2",
                kind = ToAnswerCardKind.Confirm,
                addressee = ToAnswerAddressee.Anyone,
                conversation = ToAnswerConversation("chan-1", "channel", "proj-mobile"),
                requester = ToAnswerRequester(ToAnswerRequesterType.Agent, "agent-2", "Reef"),
                text = "Second question in same channel?",
                createdAt = "2026-11-27T10:03:00Z",
            ),
            ToAnswerItem(
                messageId = "m-dm-1",
                kind = ToAnswerCardKind.Question,
                addressee = ToAnswerAddressee.You,
                conversation = ToAnswerConversation("dm-1", "dm", "ava"),
                requester = ToAnswerRequester(ToAnswerRequesterType.User, "u-1", "Ava"),
                text = "Can you review this DM card?",
                createdAt = "2026-11-27T10:02:00Z",
            ),
            ToAnswerItem(
                messageId = "m-thread-orphan",
                kind = ToAnswerCardKind.Question,
                addressee = ToAnswerAddressee.You,
                conversation = ToAnswerConversation("thread-orphan", "thread", "thread-orphan"),
                requester = ToAnswerRequester(ToAnswerRequesterType.Agent, "agent-3", "Scout"),
                text = "Thread card without parent metadata?",
                createdAt = "2026-11-27T10:01:00Z",
            ),
            ToAnswerItem(
                messageId = "m-task-1",
                kind = ToAnswerCardKind.Confirm,
                addressee = ToAnswerAddressee.You,
                conversation = ToAnswerConversation("task-conv-1", "task", "task-conv-1"),
                requester = ToAnswerRequester(ToAnswerRequesterType.Agent, "agent-4", "Coral"),
                text = "Approve task rollout?",
                createdAt = "2026-11-27T10:00:00Z",
            ),
        )

    private val directory =
        SharedConversationDirectoryState(
            projectionsByCanonicalId =
                mapOf(
                    "dm-parent" to
                        SharedConversationDirectoryProjection(
                            serverId = "srv-1",
                            canonicalChannelId = "dm-parent",
                            aliases = setOf("dm-parent"),
                            conversationKind = ConversationKind.DirectMessage,
                            surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                            channelKind = RaftThreadSurfaceKind.DirectMessage,
                            title = "Ava",
                        ),
                ),
        )

    private var dualPane by mutableStateOf(true)
    private var detailRequest by mutableStateOf<HomeMessageOpenRequest?>(null)
    private var selectedThreadId by mutableStateOf<String?>(null)
    private var selectedArtifactId by mutableStateOf<String?>(null)
    private var toAnswerOpened by mutableStateOf<ToAnswerOpened?>(null)
    private val standalonePushed = mutableListOf<HomeMessageOpenRequest>()
    private val lookupCalls = mutableListOf<Pair<String, String>>()

    @BeforeTest
    fun setUp() {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        dualPane = true
        detailRequest = null
        selectedThreadId = null
        selectedArtifactId = null
        toAnswerOpened = null
        standalonePushed.clear()
        lookupCalls.clear()
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    private fun ComposeUiTest.mount(widthDp: Float = 1280f) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
            val widths = remember { RaftListPaneWidths(KeyValueChatLayoutPreferenceStore(InMemoryRaftKeyValueStore())) }
            val grid = remember { RaftPaneGridStore() }
            val scope = rememberCoroutineScope()
            val coordinator =
                remember(scope) {
                    ToAnswerOpenCoordinator(
                        scope = scope,
                        currentServerId = { "srv-1" },
                        currentConversationDirectory = { directory },
                        currentDetailSelection = { selectedThreadId to selectedArtifactId },
                        loadChannelPlace = { serverId, channelId ->
                            lookupCalls += serverId to channelId
                            if (channelId == "thread-orphan") {
                                RaftDraftChannelPlace(
                                    id = "thread-orphan",
                                    type = "thread",
                                    parentChannelId = "dm-parent",
                                    parentMessageId = "p-dm-1",
                                )
                            } else {
                                null
                            }
                        },
                        onResolved = { item, _, request ->
                            val threadId = request.adaptiveDetailThreadId()
                            if (threadId != null) {
                                toAnswerOpened = ToAnswerOpened(messageId = item.messageId, threadId = threadId)
                            }
                            if (dualPane) {
                                selectedArtifactId = null
                                detailRequest = request
                                selectedThreadId = threadId
                            } else {
                                standalonePushed += request
                            }
                        },
                        onPending = { _, _ -> },
                    )
                }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftPaneGridStore provides grid,
                LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
            ) {
                RaftDesignSystemTheme {
                    Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(widthDp.dp, 900.dp)) {
                        val hasSelection = dualPane && (selectedThreadId != null || selectedArtifactId != null)
                        RaftAdaptiveListDetailSplit(
                            kind = RaftListPaneKind.List,
                            widths = widths,
                            dualPane = dualPane,
                            active = true,
                            hasSelection = hasSelection,
                            detailBottomInset = 0.dp,
                            maxShare = 0.5f.takeIf { hasSelection },
                            listPane = {
                                Box(Modifier.fillMaxSize().testTag(LIST_TAG)) {
                                    SharedHomeActivityPanel(
                                        snapshot = snapshot,
                                        selectedFilter = InboxFilter.All,
                                        externalSelectedThreadId = if (selectedArtifactId != null) null else selectedThreadId,
                                        externalSelectedArtifactId = selectedArtifactId.takeIf { dualPane },
                                        externalSelectionOwned = dualPane,
                                        timeContext = timeContext,
                                        foregroundEpoch = 0L,
                                        toAnswerUiState =
                                            ActivityToAnswerUiState(
                                                enabled = true,
                                                selected = true,
                                                state =
                                                    SharedToAnswerState(
                                                        serverId = "srv-1",
                                                        items = items,
                                                        count = items.size,
                                                        status = ToAnswerStatus.Loaded,
                                                        opened = toAnswerOpened,
                                                    ),
                                                onOpenItem = { item -> coordinator.open(item) },
                                                onCopyLink = {},
                                                onCloseCard = {},
                                            ),
                                    )
                                }
                            },
                            detailPane = { detailModifier ->
                                val activeReq = detailRequest
                                if (selectedArtifactId != null) {
                                    Box(detailModifier.testTag("artifact-detail:$selectedArtifactId")) {
                                        BasicText("artifact:$selectedArtifactId")
                                    }
                                } else if (activeReq != null && selectedThreadId != null) {
                                    val kind = activeReq.conversationIdentity.kind.name
                                    val anchor = activeReq.anchorMessageId.orEmpty()
                                    Box(detailModifier.testTag("to-answer-detail:$selectedThreadId:$anchor")) {
                                        BasicText("detail:$kind:$selectedThreadId:$anchor")
                                    }
                                } else {
                                    Box(detailModifier.testTag(EMPTY_DETAIL_TAG)) {
                                        BasicText("empty-detail")
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun wideActivityToAnswerClickOpensInRightDetailPaneAndTracksSelectedRowAcrossAllConversationKinds() =
        runRobolectricComposeUiTest {
            mount(widthDp = 1280f)
            val rows = onAllNodesWithTag("to-answer-row")
            rows.assertCountEquals(5)
            onNodeWithTag(LIST_TAG, useUnmergedTree = true).assertExists()
            onNodeWithTag(EMPTY_DETAIL_TAG, useUnmergedTree = true).assertExists()
            for (i in 0 until 5) {
                rows[i].assertIsNotSelected()
            }

            // 1. Channel card opens in right detail pane beside Activity list with active row highlight.
            rows[0].performClick()
            waitForIdle()
            assertTrue(standalonePushed.isEmpty(), "wide click must open in right detail pane, not push full-screen")
            onNodeWithTag(LIST_TAG, useUnmergedTree = true).assertExists()
            onNodeWithTag("to-answer-detail:chan-1:m-chan-1", useUnmergedTree = true).assertExists()
            rows[0].assertIsSelected()
            rows[1].assertIsNotSelected()

            // 2. Second card in the SAME channel moves highlight to row 1 and focuses m-chan-2.
            rows[1].performClick()
            waitForIdle()
            onNodeWithTag("to-answer-detail:chan-1:m-chan-2", useUnmergedTree = true).assertExists()
            rows[0].assertIsNotSelected()
            rows[1].assertIsSelected()

            // 3. DM card opens as DirectMessage in right detail pane and moves highlight.
            rows[2].performClick()
            waitForIdle()
            assertEquals(ConversationKind.DirectMessage, detailRequest?.conversationIdentity?.kind)
            onNodeWithTag("to-answer-detail:dm-1:m-dm-1", useUnmergedTree = true).assertExists()
            rows[1].assertIsNotSelected()
            rows[2].assertIsSelected()

            // 4. Parentless thread card falls back to GET /channels/:id and opens DM thread in detail pane.
            rows[3].performClick()
            waitForIdle()
            assertEquals(listOf("srv-1" to "thread-orphan"), lookupCalls)
            assertEquals(ConversationKind.Thread, detailRequest?.conversationIdentity?.kind)
            assertEquals(ChannelId("dm-parent"), detailRequest?.conversationIdentity?.thread?.parentChannelId)
            assertEquals(MessageId("p-dm-1"), detailRequest?.conversationIdentity?.thread?.parentMessageId)
            assertEquals(RaftThreadSurfaceKind.DirectMessage, detailRequest?.conversationIdentity?.thread?.parentSurfaceKind)
            onNodeWithTag("to-answer-detail:thread-orphan:m-thread-orphan", useUnmergedTree = true).assertExists()
            rows[2].assertIsNotSelected()
            rows[3].assertIsSelected()

            // 5. Task card opened via long-press row menu -> Open shows in right detail pane and highlights.
            rows[4].performTouchInput { longClick() }
            waitForIdle()
            onNodeWithText("Open").performClick()
            waitForIdle()
            assertEquals(ConversationKind.Task, detailRequest?.conversationIdentity?.kind)
            onNodeWithTag("to-answer-detail:task-conv-1:m-task-1", useUnmergedTree = true).assertExists()
            rows[3].assertIsNotSelected()
            rows[4].assertIsSelected()

            // 6. Another conversation taking the detail pane clears highlight.
            runOnIdle { selectedThreadId = "chan-other" }
            waitForIdle()
            rows[4].assertIsNotSelected()

            // 7. Restoring task-conv-1 and opening an Artifact clears highlight too.
            runOnIdle {
                selectedThreadId = "task-conv-1"
                selectedArtifactId = "pt_alpha"
            }
            waitForIdle()
            rows[4].assertIsNotSelected()

            // 8. Closing detail pane leaves no row selected.
            runOnIdle {
                selectedArtifactId = null
                selectedThreadId = null
                detailRequest = null
            }
            waitForIdle()
            onNodeWithTag(EMPTY_DETAIL_TAG, useUnmergedTree = true).assertExists()
            for (i in 0 until 5) {
                rows[i].assertIsNotSelected()
            }
            assertTrue(standalonePushed.isEmpty())
        }

    @Test
    fun narrowActivityToAnswerTapPreservesStandaloneNavigationWithoutSplitHighlight() =
        runRobolectricComposeUiTest {
            dualPane = false
            mount(widthDp = 400f)

            val rows = onAllNodesWithTag("to-answer-row")
            rows.assertCountEquals(5)
            onNodeWithTag(EMPTY_DETAIL_TAG, useUnmergedTree = true).assertDoesNotExist()

            rows[0].performClick()
            waitForIdle()
            assertEquals(1, standalonePushed.size, "narrow tap must keep standalone navigation")
            assertEquals(ConversationKind.Channel, standalonePushed.single().conversationIdentity.kind)
            assertEquals(ChannelId("chan-1"), standalonePushed.single().conversationIdentity.channelId)
            assertEquals("m-chan-1", standalonePushed.single().anchorMessageId)
            rows[0].assertIsNotSelected()
        }

    private companion object {
        const val LIST_TAG = "wide-to-answer-list-pane"
        const val EMPTY_DETAIL_TAG = "wide-to-answer-empty-detail"
    }
}
