package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE
import build.raft.app.data.RAFT_APP_LOGIN_MMKV_NAMESPACE
import build.raft.app.data.RAFT_AUTH_SESSION_MMKV_NAMESPACE
import build.raft.app.data.RAFT_DEVICE_STATE_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PENDING_OUTBOX_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadReverseLayout
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadChatTab
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadLatestJumpOutcome
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.ThreadMessagesList
import build.raft.app.thread.ThreadNewerPageLoadOutcome
import build.raft.app.thread.ThreadTaskHeadHost
import build.raft.app.thread.ThreadTaskHeadRenderSnapshot
import build.raft.app.thread.toThreadTimelineRenderConfig
import build.raft.app.thread.toThreadTimelineSlice
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftThemeId
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression and high-frequency switch verification for #proj-mobile:#686:
 * 1. Mounting all 3 placements (Page, FirstRow, PullDown) builds [TaskConversationHeadModel] and
 *    composes [TaskHeadContent] once (FirstRow only), keeps PullDown dormant while closed, defers
 *    assignee candidate sorting until the picker opens, and does not recompose FirstRow/PullDown
 *    on volatile page updates (message slice updates or keyboard toggles).
 * 2. Keeping [TaskConversationHeadRowContent] inside [ThreadChatTab]'s single [ThreadMessagesList]
 *    `LazyColumn` across `loading (0 messages) -> empty -> content` avoids `BoxWithConstraints`
 *    subcomposition and never destroys or rebuilds the task head node, while still routing `error`
 *    to the error state.
 * 3. Opening an empty task conversation with a tall description keeps the head pinned at top and
 *    does not surface the "Back to bottom" pill.
 * 4. Rapidly switching across 20 task conversations stays strictly at 1 head model/content build
 *    per task and 0 mid-open loading-to-messages head rebuilds.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class TaskConversationHeadPerformanceUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "task-head-performance-ui-test"
            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    private var previousLocale = StringDesc.localeType
    private var previousAppearance = RaftAppThemeState.appearance
    private var previousRaftTheme = RaftAppThemeState.raftTheme
    private var previousDecor = RaftAppThemeState.decor

    @BeforeTest
    fun setUp() {
        PagerManager.register(livePager)
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        previousAppearance = RaftAppThemeState.appearance
        previousRaftTheme = RaftAppThemeState.raftTheme
        previousDecor = RaftAppThemeState.decor
        // Seed the default server theme look before Frame 1 (matching production startup via
        // RaftAppAppearanceRuntime.ensureLoaded) so RaftSharedStoreProvider.followProcessServerTheme
        // does not asynchronously flip RaftThemeState.decor false -> true after Task 1's first frame.
        RaftAppThemeState.apply(RaftAppAppearance.Light)
        RaftAppThemeState.setRaftTheme(RaftThemeId.Raft, decor = true)
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        build.raft.app.image.raftInstallImageLoader()
        listOf(
            RAFT_AUTH_SESSION_MMKV_NAMESPACE,
            RaftLocalPreferenceStore.KuiklyNamespace,
            RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE,
            RAFT_PENDING_OUTBOX_MMKV_NAMESPACE,
            RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE,
            RAFT_DEVICE_STATE_MMKV_NAMESPACE,
            RAFT_APP_LOGIN_MMKV_NAMESPACE,
            SharedApiEnvironmentStore.Namespace,
        ).forEach { namespace ->
            val store = InMemoryRaftKeyValueStore()
            RaftSharedKeyValueStoreProvider.installAppScopeFactory(namespace) { store }
        }
    }

    @AfterTest
    fun tearDown() {
        PagerManager.unregister(livePager)
        StringDesc.localeType = previousLocale
        RaftAppThemeState.apply(previousAppearance)
        RaftAppThemeState.setRaftTheme(previousRaftTheme, previousDecor)
        RaftSharedStoreRegistry.clearForTests()
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
    }

    private class CountingProbe : TaskHeadCompositionProbe {
        val modelBuilt = mutableMapOf<TaskHeadPlacement, Int>()
        val contentComposed = mutableMapOf<TaskHeadPlacement, Int>()
        val candidatesOrdered = mutableMapOf<TaskHeadPlacement, Int>()

        override fun onModelBuilt(placement: TaskHeadPlacement) {
            modelBuilt[placement] = (modelBuilt[placement] ?: 0) + 1
        }

        override fun onContentComposed(placement: TaskHeadPlacement) {
            contentComposed[placement] = (contentComposed[placement] ?: 0) + 1
        }

        override fun onAssigneeCandidatesOrdered(placement: TaskHeadPlacement) {
            candidatesOrdered[placement] = (candidatesOrdered[placement] ?: 0) + 1
        }

        fun models(placement: TaskHeadPlacement): Int = modelBuilt[placement] ?: 0
        fun contents(placement: TaskHeadPlacement): Int = contentComposed[placement] ?: 0
        fun totalCandidatesOrdered(): Int = candidatesOrdered.values.sum()
    }

    private val artin = MemberProfile(id = MemberId("u-artin"), displayName = "artin", handle = "artin", kind = MemberKind.Human)
    private val lagoon = MemberProfile(id = MemberId("a-lagoon"), displayName = "Lagoon", handle = "lagoon", kind = MemberKind.Agent)

    private fun sampleTask(index: Int, description: String = "Check dedup and loading-to-content identity for task $index."): TaskSummary =
        TaskSummary(
            id = TaskId("task-$index"),
            title = "Perf task #$index",
            description = description,
            status = TaskStatus.InProgress,
            taskNumber = index,
            messageId = MessageId("msg-host-$index"),
            channelId = ChannelId("channel-mobile"),
            channelName = "proj-mobile",
            assignee = artin,
            creator = lagoon,
            updatedAtLabel = "2026-12-16T02:00:00Z",
            createdAt = "2026-12-16T02:00:00Z",
            hostMessageId = MessageId("msg-host-$index"),
        )

    private fun sampleSnapshot(task: TaskSummary): ThreadTaskHeadRenderSnapshot =
        ThreadTaskHeadRenderSnapshot(
            task = task,
            headerState = TaskConversationHeaderState(ChannelId("conv-${task.id.value}")),
            detailsState = TaskConversationDetailsState(),
            statusUpdating = false,
            membersSlice = SharedServerChannelMembersSlice(serverId = "srv-1", channelId = "channel-mobile", members = listOf(artin, lagoon)),
            timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = null, nowEpochMillis = null),
            editable = true,
            canWriteChannel = true,
            serverId = "srv-1",
            viewerUserId = artin.id.value,
            agentStatusResolver = null,
        )

    private fun sampleMessage(seq: Int, body: String): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = "m-$seq",
            authorId = artin.id.value,
            authorName = artin.displayName,
            seq = seq.toLong(),
            body = body,
            timestampLabel = "2026-12-16T02:00:${(seq % 60).toString().padStart(2, '0')}Z",
        )

    private fun taskPayload(
        instanceId: String,
        status: String,
        messages: List<RaftThreadMessageItem>,
        errorCode: String? = null,
    ): RaftThreadScreenPayload =
        RaftThreadScreenPayload(
            instanceId = instanceId,
            sourceThreadId = instanceId,
            streamChannelId = instanceId,
            channelKind = RaftTaskConversationChannelKind,
            status = status,
            messages = messages,
            errorCode = errorCode,
            originStatus = "none",
            canSend = true,
        )

    private fun noopEventBus(): RaftEventBus =
        object : RaftEventBus {
            override fun observe(
                eventName: String,
                crossProcess: Boolean,
                listener: (JsonObject?) -> Unit,
            ): RealtimeSubscription = RealtimeSubscription {}

            override fun post(eventName: String, eventData: JsonObject, crossProcess: Boolean, source: String) = Unit
        }

    @Composable
    private fun rememberTestTaskHeadHost(
        scrollState: TaskHeadScrollState,
        snapshot: ThreadTaskHeadRenderSnapshot?,
        keyboardUp: Boolean = false,
        hasTasksViewModel: Boolean = true,
        onDelete: (suspend (TaskSummary) -> ScreenError?)? = null,
    ): ThreadTaskHeadHost {
        val snapshotState = rememberUpdatedState(snapshot)
        val keyboardUpState = rememberUpdatedState(keyboardUp)
        val hasTasksViewModelState = rememberUpdatedState(hasTasksViewModel)
        val host =
            remember(scrollState, snapshotState, keyboardUpState, hasTasksViewModelState) {
                ThreadTaskHeadHost(
                    scrollState = scrollState,
                    snapshotState = snapshotState,
                    keyboardUpState = keyboardUpState,
                    hasTasksViewModelState = hasTasksViewModelState,
                )
            }
        SideEffect {
            host.onDelete = onDelete
        }
        return host
    }

    @Test
    fun threePlacementsBuildModelAndComposeContentOnceAndIgnoreUnrelatedPageUpdates() =
        runRobolectricComposeUiTest {
            val probe = CountingProbe()
            val scrollState = TaskHeadScrollState()
            val task = sampleTask(686)
            val initialSnapshot = sampleSnapshot(task)
            var parentRecomposeTick by mutableIntStateOf(0)
            var keyboardUp by mutableStateOf(false)
            var deleteConfirmed = false

            setContent {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalTaskHeadCompositionProbe provides probe,
                ) {
                    RaftDesignSystemTheme {
                        // Read volatile parent state as ThreadPage does on message arrival / keyboard change.
                        val tick = parentRecomposeTick
                        val host =
                            rememberTestTaskHeadHost(
                                scrollState = scrollState,
                                snapshot = initialSnapshot,
                                keyboardUp = keyboardUp,
                                hasTasksViewModel = true,
                                onDelete = {
                                    deleteConfirmed = true
                                    null
                                },
                            )
                        val pageSlot: @Composable () -> Unit = remember(host) { { host.Render(TaskHeadPlacement.Page) } }
                        val pullDownSlot: @Composable () -> Unit = remember(host) { { host.Render(TaskHeadPlacement.PullDown) } }
                        val firstRowSlot: @Composable () -> Unit = remember(host) { { host.Render(TaskHeadPlacement.FirstRow) } }
                        val headRow = rememberTaskConversationHeadRow(scrollState, firstRowSlot)

                        Box(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
                            Column(Modifier.fillMaxSize()) {
                                // Reference tick so this parent scope recomposes on every update.
                                if (tick >= 0) {
                                    pageSlot()
                                    TaskConversationHeadRowContent(headRow)
                                }
                            }
                            pullDownSlot()
                        }
                    }
                }
            }
            waitForIdle()

            // Initial open: only FirstRow builds the model and composes content; Page and PullDown do 0 model work.
            assertEquals(0, probe.models(TaskHeadPlacement.Page))
            assertEquals(0, probe.models(TaskHeadPlacement.PullDown))
            assertEquals(1, probe.models(TaskHeadPlacement.FirstRow))
            assertEquals(0, probe.contents(TaskHeadPlacement.PullDown))
            assertEquals(1, probe.contents(TaskHeadPlacement.FirstRow))
            assertEquals(0, probe.totalCandidatesOrdered())

            // Simulate 10 volatile parent recompositions (e.g. streaming messages + keyboard toggles).
            repeat(10) { step ->
                runOnIdle {
                    parentRecomposeTick += 1
                    keyboardUp = step % 2 == 0
                }
                waitForIdle()
            }
            assertEquals(0, probe.models(TaskHeadPlacement.Page))
            assertEquals(0, probe.models(TaskHeadPlacement.PullDown))
            assertEquals(1, probe.models(TaskHeadPlacement.FirstRow))
            assertEquals(0, probe.contents(TaskHeadPlacement.PullDown))
            assertEquals(1, probe.contents(TaskHeadPlacement.FirstRow))
            assertEquals(0, probe.totalCandidatesOrdered())

            // Opening PullDown lazily builds and composes it; closing hides it again.
            runOnIdle {
                keyboardUp = false
                scrollState.updateHeadInView(false)
                scrollState.toggleFloat()
            }
            waitForIdle()
            assertEquals(1, probe.models(TaskHeadPlacement.PullDown))
            assertTrue(probe.contents(TaskHeadPlacement.PullDown) >= 1)

            runOnIdle { scrollState.closeFloat() }
            waitForIdle()

            // Delete confirmation dialog still opens from Page placement and executes onDelete.
            runOnIdle { scrollState.deleteConfirming = true }
            waitForIdle()
            onNodeWithTag(TaskDeleteConfirmTestTag, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(TaskDeleteConfirmActionTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(true, deleteConfirmed)

            // Assignee candidates are only ordered when the assignee picker actually opens.
            onNodeWithTag(TaskHeadAssigneeTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(1, probe.totalCandidatesOrdered())
        }

    @Test
    fun taskConversationHeadModelMemberMapPreservesFirstMatchPrecedence() {
        val duplicateArtin = artin.copy(displayName = "Duplicate Artin")
        val task = sampleTask(688)
        val model =
            task.taskConversationHeadModel(
                state = TaskConversationHeaderState(ChannelId("conv-688")),
                details = TaskConversationDetailsState(),
                statusUpdating = false,
                members = listOf(artin, duplicateArtin, lagoon),
                timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = null, nowEpochMillis = null),
                serverId = "srv-1",
                viewerUserId = artin.id.value,
            )
        assertEquals("artin", model.assignee?.displayName)
        assertEquals("Lagoon", model.createdBy)
    }

    @Test
    fun threadChatTabKeepsTaskHeadMountedAcrossLoadingEmptyAndContentAndRendersError() =
        runRobolectricComposeUiTest {
            val probe = CountingProbe()
            val scrollState = TaskHeadScrollState()
            val task = sampleTask(701)
            val snapshot = sampleSnapshot(task)
            val eventBus = noopEventBus()
            var payload by mutableStateOf(taskPayload(instanceId = "task-conv-701", status = "loading", messages = emptyList()))
            var headMountCount = 0
            var headDisposeCount = 0

            setContent {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalThreadReverseLayout provides true,
                    LocalRaftSpinnerStillStep provides 0,
                    LocalTaskHeadCompositionProbe provides probe,
                ) {
                    RaftDesignSystemTheme {
                        val persistSlice =
                            remember {
                                SharedThreadComposerDraftPersistSlice(
                                    SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
                                )
                            }
                        val host = rememberTestTaskHeadHost(scrollState = scrollState, snapshot = snapshot)
                        val firstRowContent: @Composable () -> Unit =
                            remember(host) {
                                {
                                    DisposableEffect(Unit) {
                                        headMountCount += 1
                                        onDispose { headDisposeCount += 1 }
                                    }
                                    host.Render(TaskHeadPlacement.FirstRow)
                                }
                            }
                        val headRow = rememberTaskConversationHeadRow(scrollState, firstRowContent)
                        CompositionLocalProvider(LocalTaskConversationHeadRow provides headRow) {
                            Box(Modifier.fillMaxSize()) {
                                val currentPayload = payload
                                ThreadChatTab(
                                    threadInstanceKey = currentPayload.instanceId,
                                    routeActive = true,
                                    hostForeground = true,
                                    renderConfig = currentPayload.toThreadTimelineRenderConfig(),
                                    messageBodyTextStyle = TextStyle.Default,
                                    timelineSlice = currentPayload.toThreadTimelineSlice(),
                                    replyMetadataByParentId = emptyMap(),
                                    composerDraftPersistSlice = persistSlice,
                                    composerKeyboardInsetDp = 0f,
                                    linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()),
                                    highlightedMentions = emptySet(),
                                    onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                    onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                    onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                    onOpenMember = {},
                                    onMentionAuthor = {},
                                    onOpenMarkdownTag = { _, _ -> },
                                    onOpenMarkdownUrl = {},
                                    adaptiveEventBus = eventBus,
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()

            // Frame 1 (loading, 0 messages): head is mounted once inside ThreadChatTab's single ThreadMessagesList.
            assertEquals(1, headMountCount)
            assertEquals(0, headDisposeCount)
            assertEquals(1, probe.models(TaskHeadPlacement.FirstRow))
            assertEquals(1, probe.contents(TaskHeadPlacement.FirstRow))
            onNodeWithTag(TaskHeadTitleTestTag, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Loading…", useUnmergedTree = true).assertIsDisplayed()

            // Transition loading -> empty ("No messages yet"): head stays mounted with 0 disposes/rebuilds.
            runOnIdle {
                payload = taskPayload(instanceId = "task-conv-701", status = "empty", messages = emptyList())
            }
            waitForIdle()
            assertEquals(1, headMountCount)
            assertEquals(0, headDisposeCount)
            assertEquals(1, probe.models(TaskHeadPlacement.FirstRow))
            assertEquals(1, probe.contents(TaskHeadPlacement.FirstRow))
            onNodeWithTag(TaskHeadTitleTestTag, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("No messages yet", useUnmergedTree = true).assertIsDisplayed()

            // Transition empty -> messages loaded: head stays in the exact same LazyColumn item (0 disposes/rebuilds).
            runOnIdle {
                payload =
                    taskPayload(
                        instanceId = "task-conv-701",
                        status = "content",
                        messages =
                            listOf(
                                sampleMessage(1, "First reply in task"),
                                sampleMessage(2, "Second reply in task"),
                                sampleMessage(3, "Third reply in task"),
                            ),
                    )
            }
            waitForIdle()
            assertEquals(1, headMountCount)
            assertEquals(0, headDisposeCount)
            assertEquals(1, probe.models(TaskHeadPlacement.FirstRow))
            assertEquals(1, probe.contents(TaskHeadPlacement.FirstRow))
            onNodeWithTag(TaskHeadTitleTestTag, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("First reply in task", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Third reply in task", useUnmergedTree = true).assertIsDisplayed()

            // Transition to error state routes out of the list and displays the error view cleanly.
            runOnIdle {
                payload =
                    taskPayload(
                        instanceId = "task-conv-701",
                        status = "error",
                        messages = emptyList(),
                        errorCode = "network_error",
                    )
            }
            waitForIdle()
            onNodeWithText("Failed to load thread", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Retry", useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun emptyTaskWithTallDescriptionPinsHeadTopAndHidesBackToBottomPill() =
        runRobolectricComposeUiTest {
            val scrollState = TaskHeadScrollState()
            val tallDescription =
                (1..45).joinToString("\n\n") { line ->
                    "Detailed task specification paragraph $line covering rollout verification and acceptance checks."
                }
            val task = sampleTask(702, description = tallDescription)
            val snapshot = sampleSnapshot(task)
            var payload by mutableStateOf(taskPayload(instanceId = "task-conv-702", status = "empty", messages = emptyList()))

            setContent {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalThreadReverseLayout provides true,
                    LocalRaftSpinnerStillStep provides 0,
                ) {
                    RaftDesignSystemTheme {
                        val host = rememberTestTaskHeadHost(scrollState = scrollState, snapshot = snapshot)
                        val firstRowContent: @Composable () -> Unit = remember(host) { { host.Render(TaskHeadPlacement.FirstRow) } }
                        val headRow = rememberTaskConversationHeadRow(scrollState, firstRowContent)
                        CompositionLocalProvider(LocalTaskConversationHeadRow provides headRow) {
                            // Constrain height to 180dp so the task head strictly overflows the viewport.
                            Box(Modifier.fillMaxWidth().height(180.dp)) {
                                val currentPayload = payload
                                ThreadMessagesList(
                                    threadInstanceKey = currentPayload.instanceId,
                                    routeActive = true,
                                    hostForeground = true,
                                    renderConfig = currentPayload.toThreadTimelineRenderConfig(),
                                    messageBodyTextStyle = TextStyle.Default,
                                    timelineSlice = currentPayload.toThreadTimelineSlice(),
                                    replyMetadataByParentId = emptyMap(),
                                    activeReplyDraftParentMessageIds = emptySet(),
                                    composerKeyboardInsetDp = 0f,
                                    linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()),
                                    highlightedMentions = emptySet(),
                                    onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                    onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                    onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                    onOpenMember = {},
                                    onMentionAuthor = {},
                                    onOpenMarkdownTag = { _, _ -> },
                                    onOpenMarkdownUrl = {},
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()

            onNodeWithTag(TaskHeadTitleTestTag, useUnmergedTree = true).assertIsDisplayed()
            assertTrue(
                onAllNodesWithText("Jump to latest", substring = true, ignoreCase = true, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isEmpty(),
            )
            assertTrue(
                onAllNodesWithText("Back to bottom", substring = true, ignoreCase = true, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isEmpty(),
            )

            // When the first message lands, the list transitions from PinnedTop to FollowLatest and shows it.
            runOnIdle {
                payload =
                    taskPayload(
                        instanceId = "task-conv-702",
                        status = "content",
                        messages = listOf(sampleMessage(1, "First message after empty pin")),
                    )
            }
            waitForIdle()
            onNodeWithText("First message after empty pin", useUnmergedTree = true).assertIsDisplayed()
        }

    @Test
    fun rapidTaskConversationSwitchingKeepsSingleHeadBuildPerTaskAndZeroLoadingRebuilds() =
        runRobolectricComposeUiTest {
            val probe = CountingProbe()
            var activeTaskIndex by mutableIntStateOf(1)
            var payload by mutableStateOf(taskPayload(instanceId = "rapid-task-1", status = "loading", messages = emptyList()))
            var headMountCount = 0
            var headDisposeCount = 0

            setContent {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalThreadReverseLayout provides true,
                    LocalRaftSpinnerStillStep provides 0,
                    LocalTaskHeadCompositionProbe provides probe,
                ) {
                    RaftDesignSystemTheme {
                        val taskIndex = activeTaskIndex
                        val task = remember(taskIndex) { sampleTask(taskIndex) }
                        val snapshot = remember(task) { sampleSnapshot(task) }
                        val scrollState = remember(taskIndex) { TaskHeadScrollState() }
                        val host = rememberTestTaskHeadHost(scrollState = scrollState, snapshot = snapshot)

                        val pageSlot: @Composable () -> Unit = remember(host) { { host.Render(TaskHeadPlacement.Page) } }
                        val pullDownSlot: @Composable () -> Unit = remember(host) { { host.Render(TaskHeadPlacement.PullDown) } }
                        val firstRowContent: @Composable () -> Unit =
                            remember(host) {
                                {
                                    DisposableEffect(host) {
                                        headMountCount += 1
                                        onDispose { headDisposeCount += 1 }
                                    }
                                    host.Render(TaskHeadPlacement.FirstRow)
                                }
                            }
                        val headRow = rememberTaskConversationHeadRow(scrollState, firstRowContent)

                        Box(Modifier.fillMaxSize()) {
                            Column(Modifier.fillMaxSize()) {
                                pageSlot()
                                CompositionLocalProvider(LocalTaskConversationHeadRow provides headRow) {
                                    val currentPayload = payload
                                    ThreadMessagesList(
                                        threadInstanceKey = currentPayload.instanceId,
                                        routeActive = true,
                                        hostForeground = true,
                                        renderConfig = currentPayload.toThreadTimelineRenderConfig(),
                                        messageBodyTextStyle = TextStyle.Default,
                                        timelineSlice = currentPayload.toThreadTimelineSlice(),
                                        replyMetadataByParentId = emptyMap(),
                                        activeReplyDraftParentMessageIds = emptySet(),
                                        composerKeyboardInsetDp = 0f,
                                        linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()),
                                        highlightedMentions = emptySet(),
                                        onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                        onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                        onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                        onOpenMember = {},
                                        onMentionAuthor = {},
                                        onOpenMarkdownTag = { _, _ -> },
                                        onOpenMarkdownUrl = {},
                                    )
                                }
                            }
                            pullDownSlot()
                        }
                    }
                }
            }
            waitForIdle()

            // Simulate 20 rapid task opens, each transitioning loading (0 msgs) -> content (3 msgs) -> streaming update.
            val totalTasks = 20
            for (index in 1..totalTasks) {
                if (index > 1) {
                    runOnIdle {
                        activeTaskIndex = index
                        payload = taskPayload(instanceId = "rapid-task-$index", status = "loading", messages = emptyList())
                    }
                    waitForIdle()
                }
                runOnIdle {
                    payload =
                        taskPayload(
                            instanceId = "rapid-task-$index",
                            status = "content",
                            messages =
                                listOf(
                                    sampleMessage(index * 10 + 1, "Task $index msg 1"),
                                    sampleMessage(index * 10 + 2, "Task $index msg 2"),
                                    sampleMessage(index * 10 + 3, "Task $index msg 3"),
                                ),
                        )
                }
                waitForIdle()
                runOnIdle {
                    payload =
                        payload.copy(
                            messages = payload.messages + sampleMessage(index * 10 + 4, "Task $index streamed msg 4"),
                        )
                }
                waitForIdle()
            }

            // Strictly 1 model build & 1 content mount per task (never 3x per task, and 0 mid-open loading->content rebuilds).
            assertEquals(0, probe.models(TaskHeadPlacement.Page))
            assertEquals(0, probe.models(TaskHeadPlacement.PullDown))
            assertEquals(totalTasks, probe.models(TaskHeadPlacement.FirstRow))
            assertEquals(0, probe.contents(TaskHeadPlacement.PullDown))
            assertEquals(totalTasks, probe.contents(TaskHeadPlacement.FirstRow))
            assertEquals(0, probe.totalCandidatesOrdered())
            assertEquals(totalTasks, headMountCount)
            assertEquals(totalTasks - 1, headDisposeCount)
        }
}
