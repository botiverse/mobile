package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.DataResult
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.RaftToAnswerApi
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.SharedToAnswerStore
import build.raft.app.data.TO_ANSWER_LIST_FEATURE_FLAG_KEY
import build.raft.app.data.ToAnswerAddressee
import build.raft.app.data.ToAnswerCardKind
import build.raft.app.data.ToAnswerConversation
import build.raft.app.data.ToAnswerConversationParent
import build.raft.app.data.ToAnswerItem
import build.raft.app.data.ToAnswerListResponse
import build.raft.app.data.ToAnswerRequester
import build.raft.app.data.ToAnswerRequesterType
import build.raft.app.data.ToAnswerStatus
import build.raft.app.data.toAnswerWaitingIndex
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.thread.ThreadInlineRepliesSurface
import build.raft.app.thread.ThreadInlineReplyPresentation
import build.raft.app.thread.ThreadMessageSourceTaskItem
import build.raft.app.thread.ThreadMessageSourceTaskList
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Robolectric Compose UI tests for waiting-question visibility outside the To answer filter
 * (KMP port of web `packages/web/tests/toAnswerWaitingMarks.behavior.test.tsx`, botiverse/slock #18642):
 * - Activity header drops "in progress" unconditionally; with `to_answer_list` on, shows clickable
 *   "{n} unread" and "{n} to answer" counts (hiding the second at 0).
 * - Activity rows, inline thread summaries, task chips/rows, and sidebar channel rows carry
 *   waiting marks driven by [ToAnswerWaitingIndex].
 * - [ToAnswerListLiveEffect] fetches only while `to_answer_list` is enabled and clears when turned off.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class ToAnswerWaitingMarksUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val designConv = ToAnswerConversation(id = "ch-design", type = "channel", name = "design")
    private val designParent = ToAnswerConversationParent(id = "ch-design", type = "channel", name = "design")
    private val releaseParent = ToAnswerConversationParent(id = "ch-release", type = "channel", name = "release-plan")

    private fun card(messageId: String, conversation: ToAnswerConversation): ToAnswerItem =
        ToAnswerItem(
            messageId = messageId,
            kind = ToAnswerCardKind.Question,
            addressee = ToAnswerAddressee.You,
            conversation = conversation,
            requester = ToAnswerRequester(ToAnswerRequesterType.Agent, "agent-1", "Lagoon"),
            text = "Which empty state?",
            moreQuestions = 0,
            createdAt = "2026-12-08T09:00:00.000Z",
        )

    private fun ComposeUiTest.setRaftContent(
        scale: RaftScale = RaftScale.Compact,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftTheme(
                    appearance = RaftAppearance.Light,
                    scale = scale,
                    pointerInput = RaftPointerInput.Touch,
                ) {
                    content()
                }
            }
        }
    }

    @Test
    fun activityHeaderFlagOffDropsInProgressAndShowsPlainUnreadOnly() =
        runRobolectricComposeUiTest {
            setRaftContent {
                SharedActivityHeader(
                    totalCount = 12,
                    totalUnreadCount = 4,
                    onClose = null,
                    topSafeAreaPadding = 0.dp,
                    refreshing = false,
                    mainTab = true,
                    toAnswerEnabled = false,
                    toAnswerCount = 3,
                )
            }

            onNodeWithText("4 unread").assertExists()
            onNodeWithText("in progress", substring = true).assertDoesNotExist()
            onNodeWithText("to answer", substring = true).assertDoesNotExist()
            onNodeWithTag("inbox-header-count-unread", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("inbox-header-count-toAnswer", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun activityHeaderFlagOnRendersClickableUnreadAndToAnswerCountsAndHidesAtZero() =
        runRobolectricComposeUiTest {
            var unreadPicked = 0
            var toAnswerPicked = 0
            var titleClicked = 0
            var toAnswerCount by mutableStateOf(2)

            setRaftContent {
                SharedActivityHeader(
                    totalCount = 12,
                    totalUnreadCount = 4,
                    onClose = null,
                    topSafeAreaPadding = 0.dp,
                    refreshing = false,
                    onTitleClick = { titleClicked += 1 },
                    mainTab = true,
                    toAnswerEnabled = true,
                    toAnswerCount = toAnswerCount,
                    onSelectUnreadFilter = { unreadPicked += 1 },
                    onSelectToAnswerFilter = { toAnswerPicked += 1 },
                )
            }

            onNodeWithText("in progress", substring = true).assertDoesNotExist()
            val unreadButton = onNodeWithTag("inbox-header-count-unread", useUnmergedTree = true)
            val toAnswerButton = onNodeWithTag("inbox-header-count-toAnswer", useUnmergedTree = true)
            unreadButton.assertTextEquals("4 unread")
            toAnswerButton.assertTextEquals("2 to answer")

            toAnswerButton.performClick()
            assertEquals(1, toAnswerPicked)
            assertEquals(0, titleClicked, "clicking count button must not trigger title click")

            unreadButton.performClick()
            assertEquals(1, unreadPicked)
            assertEquals(0, titleClicked)

            // At 0 to answer, the second segment disappears while "4 unread" stays clickable.
            runOnIdle { toAnswerCount = 0 }
            waitForIdle()
            onNodeWithTag("inbox-header-count-unread", useUnmergedTree = true).assertExists()
            onNodeWithTag("inbox-header-count-toAnswer", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("to answer", substring = true).assertDoesNotExist()
        }

    @Test
    fun activityHeaderUnderToAnswerFilterKeepsOwnSubtitleWithoutCountButtons() =
        runRobolectricComposeUiTest {
            setRaftContent(scale = RaftScale.Wide) {
                SharedActivityHeader(
                    totalCount = 12,
                    totalUnreadCount = 4,
                    onClose = null,
                    topSafeAreaPadding = 0.dp,
                    refreshing = false,
                    mainTab = true,
                    subtitleOverride = "2 cards waiting on you",
                    toAnswerEnabled = true,
                    toAnswerCount = 2,
                    onSelectUnreadFilter = {},
                    onSelectToAnswerFilter = {},
                )
            }

            onNodeWithText("2 cards waiting on you").assertExists()
            onNodeWithTag("inbox-header-count-unread", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("inbox-header-count-toAnswer", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun activityConversationRowShowsWaitingTagOnlyForConversationWithCards() =
        runRobolectricComposeUiTest {
            val designItem =
                InboxItem(
                    key = "channel:ch-design",
                    kind = InboxItemKind.Channel,
                    channelId = ChannelId("ch-design"),
                    channelName = "design",
                    lastMessagePreview = "a note",
                    lastMessageSenderName = "Alice",
                )
            val otherItem =
                InboxItem(
                    key = "channel:ch-research",
                    kind = InboxItemKind.Channel,
                    channelId = ChannelId("ch-research"),
                    channelName = "research",
                    lastMessagePreview = "another note",
                    lastMessageSenderName = "Bob",
                )
            val waitingIndex =
                toAnswerWaitingIndex(
                    items = listOf(card("q1", designConv)),
                    ended = emptyMap(),
                    serverId = "srv-1",
                )
            val context = ActivityConversationListContext(toAnswerWaitingIndex = waitingIndex)

            setRaftContent {
                Column {
                    ActivityConversationListRow(
                        item = designItem,
                        model = designItem.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = null,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = false,
                        openGestureKey = designItem.key,
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                    )
                    ActivityConversationListRow(
                        item = otherItem,
                        model = otherItem.activityConversationRowModel(context, InboxFilter.All),
                        divider = true,
                        selected = false,
                        timeContext = null,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = false,
                        openGestureKey = otherItem.key,
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                    )
                }
            }

            val tags = onAllNodesWithTag("conversation-card-waiting-on-you", useUnmergedTree = true)
            assertEquals(1, tags.fetchSemanticsNodes().size)
            tags[0].assert(hasAnyDescendant(hasText("Needs your answer")))
        }

    @Test
    fun inlineThreadRepliesSummaryShowsWaitingTagCount() =
        runRobolectricComposeUiTest {
            val presentation =
                ThreadInlineReplyPresentation(
                    replies =
                        listOf(
                            ReplyPreview(
                                messageId = "r1",
                                seq = 1L,
                                content = "Which?",
                                senderId = "agent-1",
                                senderType = "agent",
                                senderName = "Lagoon",
                                createdAt = "2026-12-08T09:00:00.000Z",
                            )
                        ),
                    replyCount = 6,
                    unreadCount = 0,
                    hasDraft = false,
                )

            setRaftContent {
                ThreadInlineRepliesSurface(
                    presentation = presentation,
                    participantsById = emptyMap(),
                    memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                    onOpenThread = {},
                    waitingCount = 2,
                )
            }

            onNodeWithTag("inline-thread-replies-waiting-on-you", useUnmergedTree = true)
                .assert(hasAnyDescendant(hasText("2 need your answer")))
        }

    @Test
    fun taskChipsAndCompactRowsShowWaitingTagForOwnConversationAndPreV2FallbackOnly() =
        runRobolectricComposeUiTest {
            val taskConv = ToAnswerConversation(id = "task-conv-7", type = "task", name = "task-7", parent = releaseParent)
            val hostThreadConv =
                ToAnswerConversation(
                    id = "host-thread",
                    type = "thread",
                    name = "",
                    parent = releaseParent,
                    parentMessageId = "msg-host",
                )
            val waitingIndex =
                toAnswerWaitingIndex(
                    items = listOf(card("q3", taskConv), card("q6", hostThreadConv)),
                    ended = emptyMap(),
                    serverId = "srv-1",
                )
            val v2TaskItem =
                ThreadMessageSourceTaskItem(
                    taskId = "task-7",
                    taskNumber = 7,
                    title = "Ship",
                    status = TaskStatus.Todo,
                    replyCount = 3,
                    assigneeId = null,
                    assigneeKind = null,
                    assigneeName = null,
                    assigneeIsViewer = false,
                    messageId = "msg-task-anchor",
                    conversationChannelId = "task-conv-7",
                )
            val preV2TaskItem =
                v2TaskItem.copy(
                    taskId = "task-legacy",
                    taskNumber = 8,
                    title = "Legacy",
                    replyCount = 0,
                    messageId = "msg-host",
                    conversationChannelId = null,
                )
            val v2OtherConvTaskItem =
                v2TaskItem.copy(
                    taskId = "task-other",
                    taskNumber = 9,
                    title = "Isolated",
                    replyCount = 0,
                    messageId = "msg-host",
                    conversationChannelId = "task-conv-other",
                )
            val compactTaskSummary =
                TaskSummary(
                    id = TaskId("task-7"),
                    title = "Ship compact",
                    status = TaskStatus.Todo,
                    taskNumber = 7,
                    channelId = ChannelId("ch-release"),
                    conversationChannelId = ChannelId("task-conv-7"),
                    conversationAnchored = true,
                    updatedAtLabel = "2026-12-08T09:00:00Z",
                )

            setRaftContent {
                CompositionLocalProvider(LocalToAnswerWaitingIndex provides waitingIndex) {
                    Column {
                        ThreadMessageSourceTaskList(
                            tasks = listOf(v2TaskItem, preV2TaskItem, v2OtherConvTaskItem),
                            memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                            agentStatusResolver = EmptyRaftAgentStatusResolver,
                            onOpenTask = {},
                        )
                        SharedTasksCompactRow(
                            task = compactTaskSummary,
                            variant = SharedTasksCompactRowVariant.Page,
                            narrow = true,
                            firstInGroup = true,
                            lastInGroup = true,
                            onClick = {},
                        )
                    }
                }
            }

            // 3 tags total: v2TaskItem, preV2TaskItem (0 replies), and compactTaskSummary (0 replies).
            // v2OtherConvTaskItem must NOT inherit msg-host's waiting card.
            val tags = onAllNodesWithTag("message-task-chip-waiting-on-you", useUnmergedTree = true)
            assertEquals(3, tags.fetchSemanticsNodes().size)
            tags[0].assert(hasAnyDescendant(hasText("Needs your answer")))
            tags[1].assert(hasAnyDescendant(hasText("Needs your answer")))
            tags[2].assert(hasAnyDescendant(hasText("Needs your answer")))
            onNodeWithContentDescription("Open task #7: Ship, Needs your answer").assertExists()
        }

    @Test
    fun sidebarChannelRowShowsSquareStatusMarkerWithAccessibleNameAndHidesAtZero() =
        runRobolectricComposeUiTest {
            var waiting by mutableStateOf(2)

            setRaftContent {
                Column {
                    HomeSidebarChannelRow(
                        name = "design",
                        symbol = "#",
                        toAnswerWaitingCount = waiting,
                    )
                    HomeSidebarChannelRow(
                        name = "research",
                        symbol = "#",
                        toAnswerWaitingCount = 0,
                    )
                }
            }

            val markers = onAllNodesWithTag("sidebar-to-answer-marker", useUnmergedTree = true)
            assertEquals(1, markers.fetchSemanticsNodes().size)
            markers[0].assertContentDescriptionEquals("2 need your answer")

            runOnIdle { waiting = 0 }
            waitForIdle()
            onNodeWithTag("sidebar-to-answer-marker", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun jointChannelTaskCardMatchesCanonicalIdAndSidebarMarksLocalParent() =
        runRobolectricComposeUiTest {
            val jointTaskConv =
                ToAnswerConversation(
                    id = "task-conv-local",
                    type = "task",
                    name = "task-7",
                    parent = designParent,
                    canonicalId = "task-conv-canonical",
                )
            val jointThreadConv =
                ToAnswerConversation(
                    id = "joint-thread-local",
                    type = "thread",
                    name = "thread-abc",
                    parent = designParent,
                    parentMessageId = "msg-joint-root",
                    canonicalId = "joint-thread-canonical",
                )
            val waitingIndex =
                toAnswerWaitingIndex(
                    items = listOf(card("q7", jointTaskConv), card("q8", jointThreadConv)),
                    ended = emptyMap(),
                    serverId = "srv-1",
                )
            val jointTaskChip =
                ThreadMessageSourceTaskItem(
                    taskId = "task-7",
                    taskNumber = 7,
                    title = "Ship joint",
                    status = TaskStatus.Todo,
                    replyCount = 0,
                    assigneeId = null,
                    assigneeKind = null,
                    assigneeName = null,
                    assigneeIsViewer = false,
                    messageId = "msg-task-anchor",
                    conversationChannelId = "task-conv-canonical",
                )

            setRaftContent {
                CompositionLocalProvider(LocalToAnswerWaitingIndex provides waitingIndex) {
                    Column {
                        ThreadMessageSourceTaskList(
                            tasks = listOf(jointTaskChip),
                            memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                            agentStatusResolver = EmptyRaftAgentStatusResolver,
                            onOpenTask = {},
                        )
                        HomeSidebarChannelRow(
                            name = "design",
                            symbol = "#",
                            toAnswerWaitingCount = waitingIndex.waitingInChannel("ch-design"),
                        )
                    }
                }
            }

            onNodeWithTag("message-task-chip-waiting-on-you", useUnmergedTree = true)
                .assert(hasAnyDescendant(hasText("Needs your answer")))
            onNodeWithTag("sidebar-to-answer-marker", useUnmergedTree = true)
                .assertContentDescriptionEquals("2 need your answer")
        }

    @Test
    fun appShellLiveEffectReadsOnlyWhileFlagIsOnAndClearsWhenFlagTurnsOff() =
        runRobolectricComposeUiTest {
            val serverId = ServerId("srv-1")
            var flagBody = """{"evaluations":[{"key":"$TO_ANSWER_LIST_FEATURE_FLAG_KEY","enabled":false}]}"""
            val flags =
                SharedServerFeatureFlags(
                    api =
                        object : RaftFeatureFlagsApi {
                            override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                                HomeNetworkResponse(code = 200, bodyText = flagBody)
                        }
                )
            runBlocking { flags.prefetch(serverId) }

            val reads = mutableListOf<ServerId>()
            val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val store =
                SharedToAnswerStore(
                    api =
                        object : RaftToAnswerApi {
                            override suspend fun listToAnswer(serverId: ServerId): DataResult<ToAnswerListResponse> {
                                reads += serverId
                                return DataResult.Content(
                                    ToAnswerListResponse(
                                        items = listOf(card("q1", designConv)),
                                        count = 1,
                                    )
                                )
                            }
                        },
                    scope = storeScope,
                    isFlagEnabled = { flags.isToAnswerListEnabled(it) },
                )

            try {
                setRaftContent {
                    ToAnswerListLiveEffect(
                        toAnswerStore = store,
                        serverFeatureFlags = flags,
                        serverId = serverId.value,
                    )
                }
                waitForIdle()
                assertTrue(reads.isEmpty(), "flag off: nothing read")
                assertEquals(ToAnswerStatus.Idle, store.state.value.status)

                flagBody = """{"evaluations":[{"key":"$TO_ANSWER_LIST_FEATURE_FLAG_KEY","enabled":true}]}"""
                runBlocking { flags.prefetch(serverId) }
                waitForIdle()
                assertEquals(1, reads.size, "flag on: reads once")
                assertEquals(ToAnswerStatus.Loaded, store.state.value.status)
                assertEquals(1, store.state.value.items.size)

                flagBody = """{"evaluations":[{"key":"$TO_ANSWER_LIST_FEATURE_FLAG_KEY","enabled":false}]}"""
                runBlocking { flags.prefetch(serverId) }
                waitForIdle()
                assertEquals(ToAnswerStatus.Idle, store.state.value.status, "flag turned off: list cleared")
                assertFalse(store.state.value.items.isNotEmpty())
            } finally {
                store.clear()
                storeScope.cancel()
            }
        }
}
