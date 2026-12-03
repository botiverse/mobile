package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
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
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.compat.ui.RaftHostImeInsets
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE
import build.raft.app.data.RAFT_APP_LOGIN_MMKV_NAMESPACE
import build.raft.app.data.RAFT_AUTH_SESSION_MMKV_NAMESPACE
import build.raft.app.data.RAFT_DEVICE_STATE_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PENDING_OUTBOX_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.SharedMembersChannelSuggestionSlice
import build.raft.app.data.SharedMembersMemberSuggestionSlice
import build.raft.app.data.stringDescLocaleType
import build.raft.app.nav.RaftMobilePageStackDisplay
import build.raft.app.nav.RaftPageStack
import build.raft.app.resources.StringDesc
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.shell.RaftAppShellScope
import build.raft.app.shell.RaftAppShellSurface
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.thread.LocalThreadImeFrameRecompositionProbe
import build.raft.app.thread.LocalThreadReverseLayout
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.RaftThreadTab
import build.raft.app.thread.ReplyParentAuthorityStatus
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.ThreadAccessResolution
import build.raft.app.thread.ThreadComposerRestingHeight
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadImeFrameRecompositionProbe
import build.raft.app.thread.ThreadLatestJumpOutcome
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadMessageHoverToolbarActions
import build.raft.app.thread.ThreadMessagesList
import build.raft.app.thread.ThreadNewerPageLoadOutcome
import build.raft.app.thread.ThreadRouteScaffold
import build.raft.app.thread.ensureThreadComposerDraftStarted
import build.raft.app.thread.rememberThreadPageContentScaffoldSlots
import build.raft.app.thread.resolvedAuxiliaryThreadId
import build.raft.app.thread.toThreadTimelineRenderConfig
import build.raft.app.thread.toThreadTimelineSlice
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * JVM CI regression gate for `#proj-mobile:#460` (Hands `a652a5ea`):
 * 1. On a 2-layer Nav3 stack (`RaftAppShellSurface` -> parent channel `THREAD_PAGE` -> reply
 *    `THREAD_PAGE`, both containing long multi-paragraph Markdown messages), driving 54 frames of
 *    `hostIme.imeBottomPx` (`0 -> 1158 -> 0`) must produce:
 *    - `0` recompositions of `RaftAppShellSurface`,
 *    - `0` recompositions of the covered parent channel (`ThreadPageContent`,
 *      `ThreadMessagesListContent`, and `ThreadMessageCardContent`),
 *    - `0` recompositions of the active reply thread's `ThreadMessagesListContent` and every
 *      visible `ThreadMessageCardContent`,
 *    - at most `2` recompositions of the active `rememberThreadPageContentScaffoldSlotsContent`
 *      (open/close `composerKeyboardUp` boolean edges only),
 *    - `0` `PixelCopy` (`onComposerPixelProbe`) invocations, and
 *    - `0` `thread_composer_layout_decision` / reversed-list viewport relayout dispatches.
 * 2. Restored Compose Strong Skipping (`@Immutable data class` `*Callbacks`,
 *    `ThreadMessageHoverToolbarActions`, `ThreadEventHandler`, `longPressGestureInstanceKey: String`)
 *    skips both `ThreadMessagesListContent` and direct `ThreadMessageCardContent` (with inline
 *    `ThreadMessageHoverToolbarActions` and freshly concatenated `String` gesture keys) on both
 *    `Touch` and `Fine` pointer modes when a parent recomposes with equal inputs.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ThreadImeFrameRecompositionTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-ime-frame-recomposition-gate"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        PagerManager.register(livePager)
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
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
        ThreadComposerRestingHeight.clearForTest()
        RaftSharedStoreRegistry.clearForTests()
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
    }

    @Test
    fun fiftyFourImeFramesOnTwoLayerNav3StackCauseZeroCardAndCoveredRecompositions() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val hostIme = RaftHostImeInsets()
            val probe = ThreadImeFrameRecompositionProbe()
            val logs = mutableListOf<String>()
            var pixelProbeCalls = 0
            val eventBus = noopEventBus()
            val parentMessages = longMarkdownMessages(prefix = "parent", count = 6)
            val replyMessages = longMarkdownMessages(prefix = "reply", count = 6)
            val parentPayload =
                RaftThreadScreenPayload(
                    instanceId = ParentInstanceKey,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    sourceThreadId = ParentChannelId,
                    streamChannelId = ParentChannelId,
                    status = "content",
                    title = "proj-mobile",
                    joined = true,
                    canSend = true,
                    showComposer = true,
                    messages = parentMessages,
                    composer = RaftThreadComposerPayload(instanceId = ParentInstanceKey, placeholder = "Message #proj-mobile"),
                )
            val replyPayload =
                RaftThreadScreenPayload(
                    instanceId = ReplyInstanceKey,
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    parentSurfaceKind = RaftThreadSurfaceKind.Channel,
                    parentChannelId = ParentChannelId,
                    parentMessageId = parentMessages.last().id,
                    originParentMessageId = parentMessages.last().id,
                    originStatus = "loaded",
                    originMessage = parentMessages.last(),
                    sourceThreadId = ReplyThreadId,
                    streamChannelId = ReplyThreadId,
                    status = "content",
                    title = "proj-mobile",
                    joined = true,
                    canSend = true,
                    showComposer = true,
                    messages = replyMessages,
                    composer = RaftThreadComposerPayload(instanceId = ReplyInstanceKey, placeholder = "Reply in thread"),
                )

            setContent {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalRaftHostImeInsets provides hostIme,
                    LocalThreadReverseLayout provides true,
                    LocalThreadImeFrameRecompositionProbe provides probe,
                ) {
                    RaftDesignSystemTheme {
                        RaftMobilePageStackDisplay(stack) { page ->
                            when {
                                page.args.pageName == RAFT_APP_SHELL_PAGE -> {
                                    RaftAppShellSurface(
                                        shellScope = RaftAppShellScope(
                                            topSafeArea = 44.dp,
                                            bottomSafeArea = 24.dp,
                                            bottomTabBarContentInset = 92.dp,
                                            bottomTabBarOverlaysContent = false,
                                        ),
                                        bottomTabs = listOf(
                                            RaftBottomTabItemPayload(key = "home", label = "Home", selected = true),
                                        ),
                                        onBottomTabSelected = {},
                                        showBottomTabs = true,
                                    ) {
                                        Box(Modifier.fillMaxSize())
                                    }
                                }
                                page.args.pageData["slot"] == JsonPrimitive("parent") -> {
                                    ThreadPageStackFixture(
                                        payload = parentPayload,
                                        eventBus = eventBus,
                                        onLog = { logs += it },
                                        onPixelProbe = { pixelProbeCalls += 1 },
                                    )
                                }
                                else -> {
                                    ThreadPageStackFixture(
                                        payload = replyPayload,
                                        eventBus = eventBus,
                                        onLog = { logs += it },
                                        onPixelProbe = { pixelProbeCalls += 1 },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            waitForIdle()

            // Push parent channel (layer 1), then reply thread (layer 2) — both stay measured in Nav3.
            runOnIdle {
                stack.open(
                    THREAD_PAGE,
                    JsonObject(mapOf("slot" to JsonPrimitive("parent"))),
                    from = stack.pages.last(),
                )
            }
            mainClock.advanceTimeBy(1_200)
            waitForIdle()
            runOnIdle {
                stack.open(
                    THREAD_PAGE,
                    JsonObject(mapOf("slot" to JsonPrimitive("reply"))),
                    from = stack.pages.last(),
                )
            }
            mainClock.advanceTimeBy(1_500)
            waitForIdle()

            // Sanity-check that real ThreadMessageCardContent rows actually mounted on the reply thread.
            assertTrue(
                probe.messageCardRecompositions.keys.any { it.startsWith("reply-") },
                "Expected visible reply ThreadMessageCardContent rows to mount before IME animation, got=${probe.messageCardRecompositions}",
            )

            probe.reset()
            logs.clear()

            // Drive 54 frames: 27 opening (0 -> 1158) + 27 closing (1158 -> 0).
            val rising = (1..27).map { step -> (1158 * step) / 27 }
            val falling = (26 downTo 0).map { step -> (1158 * step) / 27 }
            for (imePx in rising + falling) {
                runOnIdle { hostIme.imeBottomPx = imePx }
                Snapshot.sendApplyNotifications()
                mainClock.advanceTimeByFrame()
                waitForIdle()
            }

            assertEquals(
                0,
                probe.appShellSurfaceRecompositions,
                "Covered RaftAppShellSurface must not recompose across 54 IME frames",
            )
            assertEquals(
                0,
                probe.pageContentRecompositions[ParentInstanceKey] ?: 0,
                "Covered parent ThreadPageContent must not recompose across 54 IME frames",
            )
            assertEquals(
                0,
                probe.messagesListRecompositions[ParentInstanceKey] ?: 0,
                "Covered parent ThreadMessagesListContent must not recompose across 54 IME frames",
            )
            assertTrue(
                (probe.pageContentRecompositions[ReplyInstanceKey] ?: 0) <= 2,
                "Active reply ThreadPageContent may only flip on keyboard open/close edges (<=2), got=${probe.pageContentRecompositions[ReplyInstanceKey]}",
            )
            assertEquals(
                0,
                probe.messagesListRecompositions[ReplyInstanceKey] ?: 0,
                "Active reply ThreadMessagesListContent must not recompose across 54 IME frames",
            )
            assertEquals(
                0,
                probe.composerInsetEffectRecompositions[ParentInstanceKey] ?: 0,
                "Covered parent ThreadComposerInsetBottomAnchorEffect must not recompose across 54 IME frames",
            )
            assertEquals(
                0,
                probe.composerInsetEffectRecompositions[ReplyInstanceKey] ?: 0,
                "Active reply ThreadComposerInsetBottomAnchorEffect must not recompose across 54 IME frames",
            )
            val coveredParentCards = probe.messageCardRecompositions.filterKeys { it.startsWith("parent-") }
            assertEquals(
                0,
                coveredParentCards.values.sum(),
                "Covered parent ThreadMessageCardContent rows must not recompose across 54 IME frames, got=$coveredParentCards",
            )
            val alwaysVisibleBottomReplyId = replyMessages.last().id
            assertEquals(
                0,
                probe.messageCardRecompositions[alwaysVisibleBottomReplyId] ?: 0,
                "Always-visible bottom reply card ($alwaysVisibleBottomReplyId) must not recompose across 54 IME frames, got=${probe.messageCardRecompositions}",
            )
            // Rows above the shrunk viewport may be disposed by LazyColumn on open and re-mounted
            // once on close, but must never recompose per-frame across the 54-frame animation.
            val overComposedReplyCards = probe.messageCardRecompositions.filterValues { it > 1 }
            assertTrue(
                overComposedReplyCards.isEmpty(),
                "Reply ThreadMessageCardContent rows must compose at most once on viewport re-entry (never per IME frame), got=${probe.messageCardRecompositions}",
            )
            assertEquals(0, pixelProbeCalls, "Production PixelCopy probe must stay disabled across IME frames")
            val decisionLogs = logs.filter { it.startsWith("thread_composer_layout_decision") }
            assertTrue(
                decisionLogs.isEmpty(),
                "Reversed parked-bottom list must emit 0 layout decision logs during IME animation, got=${decisionLogs.size}",
            )
        }

    @Test
    fun threadMessagesListSkipsOnTouchPointer() = assertThreadMessagesListSkips(RaftPointerInput.Touch)

    @Test
    fun threadMessagesListSkipsOnFinePointer() = assertThreadMessagesListSkips(RaftPointerInput.Fine)

    @Test
    fun threadMessageCardSkipsWithInlineHoverToolbarAndFreshStringGestureKeyOnTouch() =
        assertThreadMessageCardSkips(RaftPointerInput.Touch)

    @Test
    fun threadMessageCardSkipsWithInlineHoverToolbarAndFreshStringGestureKeyOnFine() =
        assertThreadMessageCardSkips(RaftPointerInput.Fine)

    private fun assertThreadMessagesListSkips(pointerInput: RaftPointerInput) =
        runRobolectricComposeUiTest {
            val probe = ThreadImeFrameRecompositionProbe()
            var parentTick by mutableIntStateOf(0)
            var parentHostCompositions = 0
            val payload =
                RaftThreadScreenPayload(
                    instanceId = "skip-${pointerInput.name}",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    sourceThreadId = "ch-${pointerInput.name}",
                    streamChannelId = "ch-${pointerInput.name}",
                    status = "content",
                    title = "perf-skip",
                    joined = true,
                    canSend = true,
                    messages = longMarkdownMessages(prefix = "skip-${pointerInput.name}", count = 4),
                )

            setContent {
                val activity = remember(livePager) { RaftPageActivity(livePager) }
                val renderConfig = remember(payload) { payload.toThreadTimelineRenderConfig() }
                val timelineSlice = remember(payload) { payload.toThreadTimelineSlice() }
                val linkedTasksProjection = remember { ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()) }
                val stableHandler = remember { ThreadEventHandler { _, _, _, _, _, _ -> } }
                val stableOnLoadNewer: suspend () -> ThreadNewerPageLoadOutcome =
                    remember { { ThreadNewerPageLoadOutcome.Empty } }
                val stableOnJumpToLatest: suspend () -> ThreadLatestJumpOutcome =
                    remember { { ThreadLatestJumpOutcome.Landed } }
                CompositionLocalProvider(
                    LocalActivity provides activity,
                    LocalThreadReverseLayout provides true,
                    LocalThreadImeFrameRecompositionProbe provides probe,
                ) {
                    RaftTheme(appearance = RaftAppearance.Light, pointerInput = pointerInput) {
                        Box(Modifier.fillMaxSize()) {
                            RecomposeTriggerHost(readTick = { parentTick }) { tick ->
                                @Suppress("UNUSED_VARIABLE")
                                val activeTick = tick
                                parentHostCompositions += 1
                                ThreadMessagesList(
                                    threadInstanceKey = payload.instanceId,
                                    routeActive = true,
                                    hostForeground = true,
                                    renderConfig = renderConfig,
                                    messageBodyTextStyle = TextStyle.Default,
                                    timelineSlice = timelineSlice,
                                    replyMetadataByParentId = emptyMap(),
                                    activeReplyDraftParentMessageIds = emptySet(),
                                    composerKeyboardInsetDp = 0f,
                                    linkedTasksProjection = linkedTasksProjection,
                                    highlightedMentions = emptySet(),
                                    onThreadEvent = stableHandler,
                                    onLoadNewer = stableOnLoadNewer,
                                    onJumpToLatest = stableOnJumpToLatest,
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
            mainClock.advanceTimeBy(1_000)
            waitForIdle()

            assertTrue(
                probe.messageCardRecompositions.isNotEmpty(),
                "Expected ThreadMessageCardContent to mount for $pointerInput",
            )
            probe.reset()
            val parentCompositionsBefore = parentHostCompositions

            repeat(10) {
                runOnIdle { parentTick += 1 }
                waitForIdle()
            }

            assertEquals(
                10,
                parentHostCompositions - parentCompositionsBefore,
                "Parent host must have actually recomposed 10 times",
            )
            assertEquals(
                0,
                probe.messagesListRecompositions[payload.instanceId] ?: 0,
                "ThreadMessagesListContent must skip on $pointerInput across unrelated parent recompositions",
            )
            assertEquals(
                0,
                probe.messageCardRecompositions.values.sum(),
                "ThreadMessageCardContent must skip on $pointerInput across unrelated parent recompositions, got=${probe.messageCardRecompositions}",
            )
        }

    private fun assertThreadMessageCardSkips(pointerInput: RaftPointerInput) =
        runRobolectricComposeUiTest {
            val probe = ThreadImeFrameRecompositionProbe()
            var parentTick by mutableIntStateOf(0)
            var parentHostCompositions = 0
            val message = longMarkdownMessages(prefix = "card-${pointerInput.name}", count = 1).single()

            setContent {
                val activity = remember(livePager) { RaftPageActivity(livePager) }
                CompositionLocalProvider(
                    LocalActivity provides activity,
                    LocalThreadImeFrameRecompositionProbe provides probe,
                ) {
                    RaftTheme(appearance = RaftAppearance.Light, pointerInput = pointerInput) {
                        Box(Modifier.fillMaxSize()) {
                            RecomposeTriggerHost(readTick = { parentTick }) { tick ->
                                @Suppress("UNUSED_VARIABLE")
                                val activeTick = tick
                                parentHostCompositions += 1
                                // Construct a fresh String key and inline hoverToolbar on every parent
                                // recomposition — exactly as ThreadMessagesListItems does — to prove
                                // ThreadMessageCardData, ThreadMessageCardCallbacks,
                                // ThreadMessageHoverToolbarActions, and longPressGestureInstanceKey: String
                                // all preserve Strong Skipping.
                                val freshGestureKey = buildString { append("thread-page:"); append(message.id) }
                                val hoverToolbar =
                                    if (pointerInput == RaftPointerInput.Fine) {
                                        ThreadMessageHoverToolbarActions(
                                            reaction = true,
                                            reply = true,
                                            quote = true,
                                            forward = true,
                                            save = true,
                                            saved = false,
                                            more = true,
                                            onShowReactions = {},
                                            onQuote = {},
                                            onForward = {},
                                            onToggleSave = {},
                                        )
                                    } else {
                                        null
                                    }
                                ThreadMessageCard(
                                    message = message,
                                    messageBodyTextStyle = TextStyle.Default,
                                    onShowActions = {},
                                    onOpenMember = {},
                                    onOpenThread = {},
                                    onOpenTask = {},
                                    onOpenTaskStatusMenu = {},
                                    onToggleReaction = {},
                                    onOpenAttachment = {},
                                    onOpenMarkdownTag = { _, _ -> },
                                    onOpenMarkdownUrl = {},
                                    longPressGestureInstanceKey = freshGestureKey,
                                    hoverToolbar = hoverToolbar,
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()

            assertEquals(1, probe.messageCardRecompositions[message.id] ?: 0)
            probe.reset()
            val parentCompositionsBefore = parentHostCompositions

            repeat(10) {
                runOnIdle { parentTick += 1 }
                waitForIdle()
            }

            assertEquals(
                10,
                parentHostCompositions - parentCompositionsBefore,
                "Parent host must have actually recomposed 10 times",
            )
            assertEquals(
                0,
                probe.messageCardRecompositions[message.id] ?: 0,
                "ThreadMessageCardContent must skip on $pointerInput with inline hoverToolbar and fresh String key",
            )
        }

    @Composable
    private fun RecomposeTriggerHost(
        readTick: () -> Int,
        content: @Composable (Int) -> Unit,
    ) {
        content(readTick())
    }

    @Composable
    private fun ThreadPageStackFixture(
        payload: RaftThreadScreenPayload,
        eventBus: RaftEventBus,
        onLog: (String) -> Unit,
        onPixelProbe: () -> Unit,
    ) {
        val routeActive = LocalRaftPageActive.current
        val persistSlice =
            remember(payload.instanceId) {
                SharedThreadComposerDraftPersistSlice(
                    SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
                )
            }
        val draftViewModel =
            remember(payload.instanceId) {
                SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
            }
        val resolvedAuxId = remember(payload) { payload.resolvedAuxiliaryThreadId() }
        val baseComposer =
            remember(payload, resolvedAuxId) {
                payload
                    .resolveThreadComposer(displayName = payload.title)
                    .copy(streamChannelId = resolvedAuxId)
            }
        val composerSurface =
            remember(baseComposer, resolvedAuxId, payload.parentChannelId) {
                baseComposer
                    .toThreadComposerSurface(
                        channelId = resolvedAuxId.orEmpty(),
                        parentChannelId = payload.parentChannelId,
                    )
                    .withTaskV2()
            }
        val draftKey = remember(composerSurface) { composerSurface.threadComposerDraftKey() }
        remember(draftViewModel, baseComposer.instanceId, draftKey) {
            ensureThreadComposerDraftStarted(draftViewModel, baseComposer, draftKey)
        }
        val timelineSlice = remember(payload) { payload.toThreadTimelineSlice() }
        val headerDisplay =
            remember(payload) {
                ThreadHeaderDisplayModel(
                    title = payload.title,
                    subtitle = null,
                    surfaceKind = payload.surfaceKind,
                    channelKind = "channel",
                )
            }
        val linkedTasksProjection = remember { ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()) }
        val availableTabs = remember { listOf(RaftThreadTab.Chat) }
        val memberSuggestionsFlow = remember { flowOf(SharedMembersMemberSuggestionSlice()) }
        val channelSuggestionsFlow = remember { flowOf(SharedMembersChannelSuggestionSlice()) }
        val stableThreadEventHandler = remember { ThreadEventHandler { _, _, _, _, _, _ -> } }
        val stableComposerPixelProbe: suspend (Float, Float, Float, Float, Long) -> JSONObject? =
            remember(onPixelProbe) {
                { _, _, _, _, _ ->
                    onPixelProbe()
                    null
                }
            }
        val stableExportShareImage: suspend (build.raft.app.thread.ThreadShareCaptureRect?) -> JSONObject? =
            remember { { null } }
        val stableSaveShareImage: suspend (String) -> JSONObject? = remember { { null } }
        val stableOnLoadNewer: suspend () -> ThreadNewerPageLoadOutcome =
            remember { { ThreadNewerPageLoadOutcome.Empty } }
        val stableOnJumpToLatest: suspend () -> ThreadLatestJumpOutcome =
            remember { { ThreadLatestJumpOutcome.Landed } }
        val slots =
            rememberThreadPageContentScaffoldSlots(
                threadInstanceKey = payload.instanceId,
                routeActive = routeActive,
                hostForeground = true,
                payload = payload,
                messageBodyTextStyle = TextStyle.Default,
                timelineSlice = timelineSlice,
                accessResolution = ThreadAccessResolution.Resolved,
                canonicalAccessResolved = true,
                replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                writeActionsEnabled = true,
                replyMetadataByParentId = emptyMap(),
                headerDisplay = headerDisplay,
                composerSurface = composerSurface,
                baseComposerState = baseComposer,
                composerDraftViewModel = draftViewModel,
                composerDraftPersistSlice = persistSlice,
                resolvedAuxiliaryThreadId = resolvedAuxId,
                tasksViewModel = null,
                taskChannelId = null,
                taskIdentityOptions = emptyList(),
                linkedTasksProjection = linkedTasksProjection,
                filesViewModel = null,
                memberSuggestionsFlow = memberSuggestionsFlow,
                channelSuggestionsFlow = channelSuggestionsFlow,
                selectedTab = RaftThreadTab.Chat,
                availableTabs = availableTabs,
                onSelectedTabChanged = {},
                onSuggestionDemandChanged = {},
                forwardServerId = null,
                forwardTargetRepository = null,
                contentExtrasVisible = true,
                onOpenTaskSummary = { _, _ -> },
                onTasksIntent = {},
                onFilesAuthRequired = {},
                onOpenFilesAttachment = { _, _ -> },
                onDownloadFilesAttachment = {},
                onOpenMemberProfile = {},
                highlightedMentions = emptySet(),
                diagnosticsLogger = onLog,
                onComposerPixelProbe = stableComposerPixelProbe,
                onExportShareImage = stableExportShareImage,
                onSaveShareImage = stableSaveShareImage,
                adaptiveStoreScope = RaftShellStoreScope.Legacy,
                adaptiveEventBus = eventBus,
                onLoadNewer = stableOnLoadNewer,
                onJumpToLatest = stableOnJumpToLatest,
                onBack = {},
                onThreadEvent = stableThreadEventHandler,
                onComposerSendRequest = { ThreadComposerSendAdmission.Deferred },
                onComposerEvent = { _, _, _, _ -> },
            )
        ThreadRouteScaffold(slots)
    }

    private fun longMarkdownMessages(prefix: String, count: Int): List<RaftThreadMessageItem> =
        (1..count).map { index ->
            RaftThreadMessageItem(
                id = "$prefix-$index",
                authorId = "u1",
                authorName = "E40",
                seq = index.toLong(),
                timestampLabel = "2026-07-30T14:00:${(index % 60).toString().padStart(2, '0')}Z",
                body =
                    """
                    ### Performance analysis #$index

                    This **multi-paragraph** message exercises *Markdown* layout, inline `code()`, and [links](https://raft.build).

                    - Frame budget at 120Hz is `8.33ms`
                    - Recomposition should stay at `0` across all 54 IME animation frames
                    - Covered stack pages must remain isolated at the Nav3 boundary

                    > Keep heavy text layout out of per-frame recomposition.

                    ```kotlin
                    val effectiveImeBottomPx = if (!active) 0 else delegate?.effectiveImeBottomPx ?: imeBottomPx
                    ```
                    """.trimIndent(),
            )
        }

    private fun noopEventBus(): RaftEventBus =
        object : RaftEventBus {
            override fun observe(
                eventName: String,
                crossProcess: Boolean,
                listener: (JsonObject?) -> Unit,
            ): RealtimeSubscription = RealtimeSubscription {}

            override fun post(eventName: String, eventData: JsonObject, crossProcess: Boolean, source: String) = Unit
        }

    private companion object {
        const val ParentChannelId = "channel-proj-mobile"
        const val ParentInstanceKey = "channel:proj-mobile"
        const val ReplyThreadId = "thread-reply-ime"
        const val ReplyInstanceKey = "reply:thread-reply-ime"
    }
}
