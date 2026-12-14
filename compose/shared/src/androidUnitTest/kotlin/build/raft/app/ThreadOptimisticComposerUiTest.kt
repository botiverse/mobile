package build.raft.app

import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftAuthSessionStore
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
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.LocalRaftMemberAppBotResolver
import build.raft.app.members.raftStaticMemberAppBotResolver
import build.raft.app.resources.StringDesc
import build.raft.app.settings.observe
import build.raft.app.thread.LocalThreadReverseLayout
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.RaftThreadTab
import build.raft.app.thread.ReplyParentAuthorityStatus
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadState
import build.raft.app.thread.SharedThreadViewModel
import build.raft.app.thread.ThreadAccessResolution
import build.raft.app.thread.ThreadComposerRestingHeight
import build.raft.app.thread.ThreadComposerRestingHeightPlaceholderTestTag
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadLatestJumpOutcome
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.ThreadLoadingOptimisticComposerHost
import build.raft.app.thread.ThreadNewerPageLoadOutcome
import build.raft.app.thread.ThreadRouteForegroundBannerSlot
import build.raft.app.thread.ThreadRouteMountPlan
import build.raft.app.thread.ThreadRouteScaffold
import build.raft.app.thread.ThreadRouteScaffoldStage
import build.raft.app.thread.dispatch
import build.raft.app.thread.ensureThreadComposerDraftStarted
import build.raft.app.thread.optimisticComposerChannelId
import build.raft.app.thread.rememberThreadDeferredLoadingScaffoldSlots
import build.raft.app.thread.rememberThreadPageContentScaffoldSlots
import build.raft.app.thread.resolvedAuxiliaryThreadId
import build.raft.app.thread.threadComposerDraftKey
import build.raft.app.thread.threadRouteMountPlan
import build.raft.app.thread.toRenderSlice
import build.raft.app.thread.toThreadTimelineSlice
import build.raft.app.threadComposerDraftKey
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

/**
 * Robolectric Compose UI verification for optimistic first-frame composer rendering
 * (dm:@artin:#164, Hands 2f972fb1 / #wg-mobile-feedback:#285):
 * - [rememberThreadPageContentScaffoldSlots] renders the real interactive composer immediately
 *   while `accessResolution == Loading` (never the blank `ThreadComposerRestingHeightPlaceholder`),
 *   preserves focus and typed text across `Loading -> Resolved` without remounting, and swaps
 *   cleanly to Join / Archived / NoPermission while keeping the draft in the store if authority
 *   settles negatively.
 * - [rememberThreadDeferredLoadingScaffoldSlots] (cold `LoadingShell`) renders the real optimistic
 *   composer on Frame 1 inside the single persistent [ThreadRouteScaffold] composer slot so
 *   transitioning `LoadingShell -> FeatureSurfaces` (both non-empty channels and uncached empty
 *   DMs) preserves BOTH live editor focus (`assertIsFocused()`) and typed draft without detaching
 *   the editor, and omits the composer when the route is known unjoined / archived / locked / error.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ThreadOptimisticComposerUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-optimistic-composer-ui-test"
            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        ThreadComposerRestingHeight.clearForTest()
        PagerManager.register(livePager)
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
    fun threadPageContentShowsRealComposerWhileLoadingPreservesDraftOnResolveAndSwapsOnNegativeAuthority() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val persistSlice =
                SharedThreadComposerDraftPersistSlice(
                    SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
                )
            val draftViewModel = SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
            val eventBus = noopEventBus()
            val baseReplyPayload =
                RaftThreadScreenPayload(
                    instanceId = ReplyThreadId,
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    parentSurfaceKind = RaftThreadSurfaceKind.Channel,
                    parentChannelId = ParentChannelId,
                    parentMessageId = ParentMessageId,
                    originParentMessageId = ParentMessageId,
                    sourceThreadId = ReplyThreadId,
                    streamChannelId = ReplyThreadId,
                    status = "content",
                    title = "wg-mobile-feedback",
                    joined = false,
                    canSend = false,
                    showComposer = true,
                    messages =
                        listOf(
                            RaftThreadMessageItem(
                                id = "r1",
                                authorId = "u1",
                                authorName = "Artin",
                                body = "cached reply",
                            )
                        ),
                    composer = RaftThreadComposerPayload(instanceId = ReplyThreadId, placeholder = ReplyPlaceholder),
                )

            var uiPayload by mutableStateOf(baseReplyPayload)
            var uiAccess by mutableStateOf(ThreadAccessResolution.Loading)
            var uiWriteEnabled by mutableStateOf(false)
            var uiParentAuthority by mutableStateOf(ReplyParentAuthorityStatus.Resolving)

            setContent {
                val resolvedAuxId = uiPayload.resolvedAuxiliaryThreadId()
                val baseComposer =
                    remember(uiPayload) {
                        uiPayload
                            .resolveThreadComposer(displayName = uiPayload.title)
                            .copy(streamChannelId = resolvedAuxId)
                    }
                val composerSurface =
                    remember(baseComposer, resolvedAuxId) {
                        baseComposer
                            .toThreadComposerSurface(
                                channelId = resolvedAuxId.orEmpty(),
                                parentChannelId = uiPayload.parentChannelId,
                            )
                            .withTaskV2()
                    }
                val draftKey = remember(composerSurface) { composerSurface.threadComposerDraftKey() }
                remember(draftViewModel, baseComposer.instanceId, draftKey) {
                    ensureThreadComposerDraftStarted(draftViewModel, baseComposer, draftKey)
                }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        val slots =
                            rememberThreadPageContentScaffoldSlots(
                                threadInstanceKey = ReplyThreadId,
                                routeActive = true,
                                hostForeground = true,
                                payload = uiPayload,
                                messageBodyTextStyle = TextStyle.Default,
                                timelineSlice = uiPayload.toThreadTimelineSlice(),
                                accessResolution = uiAccess,
                                canonicalAccessResolved = uiAccess != ThreadAccessResolution.Loading,
                                replyParentAuthority = uiParentAuthority,
                                writeActionsEnabled = uiWriteEnabled,
                                replyMetadataByParentId = emptyMap(),
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "wg-mobile-feedback",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                                        channelKind = "channel",
                                    ),
                                composerSurface = composerSurface,
                                baseComposerState = baseComposer,
                                composerDraftViewModel = draftViewModel,
                                composerDraftPersistSlice = persistSlice,
                                resolvedAuxiliaryThreadId = resolvedAuxId,
                                tasksViewModel = null,
                                taskChannelId = null,
                                taskIdentityOptions = emptyList(),
                                linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap()),
                                filesViewModel = null,
                                memberSuggestionsFlow = flowOf(SharedMembersMemberSuggestionSlice()),
                                channelSuggestionsFlow = flowOf(SharedMembersChannelSuggestionSlice()),
                                selectedTab = RaftThreadTab.Chat,
                                availableTabs = listOf(RaftThreadTab.Chat),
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
                                onExportShareImage = { null },
                                onSaveShareImage = { null },
                                adaptiveStoreScope = RaftShellStoreScope.Legacy,
                                adaptiveEventBus = eventBus,
                                onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                onBack = {},
                                onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                onComposerSendRequest = { ThreadComposerSendAdmission.Deferred },
                                onComposerEvent = { action, value, asTask, _ ->
                                    if (action == "change") {
                                        draftViewModel.dispatch(
                                            SharedThreadComposerDraftIntent.Change(
                                                seedText = value,
                                                seedAsTask = asTask,
                                            )
                                        )
                                    }
                                },
                            )
                        ThreadRouteScaffold(slots)
                    }
                }
            }
            waitForIdle()

            // Frame 1 during Loading: real interactive composer is shown (NOT blank placeholder!).
            onNodeWithTag(ThreadComposerRestingHeightPlaceholderTestTag).assertDoesNotExist()
            onNodeWithText(ReplyPlaceholder, useUnmergedTree = true).assertIsDisplayed()
            onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("fast reply")
            waitForIdle()
            assertEquals("fast reply", draftViewModel.state.value.seedText)

            // Transition Loading -> Resolved: persistent scaffold slot keeps the same editor focused & typed text intact.
            uiPayload = baseReplyPayload.copy(joined = true, canSend = true)
            uiAccess = ThreadAccessResolution.Resolved
            uiWriteEnabled = true
            uiParentAuthority = ReplyParentAuthorityStatus.Writable
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("fast reply")

            // Negative authority (unjoined): swaps to Join footer while keeping draft in store.
            uiPayload = baseReplyPayload.copy(joined = false, canSend = false, joinLabel = "Join channel")
            uiParentAuthority = ReplyParentAuthorityStatus.Denied
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Join channel", useUnmergedTree = true).assertIsDisplayed()
            assertEquals("fast reply", draftViewModel.state.value.seedText)

            // Archived channel: swaps to Archived notice while preserving draft.
            uiPayload = baseReplyPayload.copy(joined = true, canSend = false, channelArchived = true)
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()
            assertEquals("fast reply", draftViewModel.state.value.seedText)

            // NoPermission: hides composer cleanly while preserving draft.
            uiPayload = baseReplyPayload.copy(joined = false, canSend = false, channelArchived = false)
            uiAccess = ThreadAccessResolution.NoPermission
            uiWriteEnabled = false
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()
            assertEquals("fast reply", draftViewModel.state.value.seedText)
        }

    @Test
    fun coldLoadingShellShowsOptimisticComposerOnFrame1MovesIntoFeatureSurfacesAndOmitsWhenBlocked() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val persistSlice =
                SharedThreadComposerDraftPersistSlice(
                    SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
                )
            val draftViewModel = SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
            val eventBus = noopEventBus()
            val coldPayload =
                RaftThreadScreenPayload(
                    instanceId = ChannelId,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    sourceThreadId = ChannelId,
                    streamChannelId = ChannelId,
                    status = "loading",
                    title = "general",
                    joined = true,
                    canSend = true,
                    showComposer = true,
                    composer = RaftThreadComposerPayload(instanceId = ChannelId, placeholder = ChannelPlaceholder),
                )
            var payloadState by mutableStateOf(coldPayload)
            var accessState by mutableStateOf(ThreadAccessResolution.Loading)
            var writeEnabled by mutableStateOf(false)
            var composerLocked by mutableStateOf(false)

            setContent {
                val timelineSlice = payloadState.toThreadTimelineSlice()
                val mountPlan = payloadState.threadRouteMountPlan(timelineSlice, accessState)
                val headerDisplay =
                    ThreadHeaderDisplayModel(
                        title = "general",
                        subtitle = null,
                        surfaceKind = RaftThreadSurfaceKind.Channel,
                        channelKind = "channel",
                    )
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                ) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        ThreadRouteScaffoldStage(
                            isLoadingShell = mountPlan == ThreadRouteMountPlan.LoadingShell,
                            loadingSlots = {
                                rememberThreadDeferredLoadingScaffoldSlots(
                                    payload = payloadState,
                                    displayModel = headerDisplay,
                                    memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                                    onBack = {},
                                    showLoadingIndicator = true,
                                    optimisticComposerHost =
                                        ThreadLoadingOptimisticComposerHost(
                                            accessResolution = accessState,
                                            replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                                            composerDraftViewModel = draftViewModel,
                                            composerLocked = composerLocked,
                                            onSendRequest = { ThreadComposerSendAdmission.Deferred },
                                            onEvent = { action, value, asTask, _ ->
                                                if (action == "change") {
                                                    draftViewModel.dispatch(
                                                        SharedThreadComposerDraftIntent.Change(
                                                            seedText = value,
                                                            seedAsTask = asTask,
                                                        )
                                                    )
                                                }
                                            },
                                        ),
                                )
                            },
                            featureSlots = {
                                val resolvedAuxId = payloadState.resolvedAuxiliaryThreadId()
                                val baseComposer =
                                    remember(payloadState) {
                                        payloadState
                                            .resolveThreadComposer(displayName = headerDisplay.title)
                                            .copy(streamChannelId = resolvedAuxId)
                                    }
                                val composerSurface =
                                    remember(baseComposer, resolvedAuxId) {
                                        baseComposer
                                            .toThreadComposerSurface(channelId = resolvedAuxId.orEmpty())
                                            .withTaskV2()
                                    }
                                val draftKey = remember(composerSurface) { composerSurface.threadComposerDraftKey() }
                                remember(draftViewModel, baseComposer.instanceId, draftKey) {
                                    ensureThreadComposerDraftStarted(draftViewModel, baseComposer, draftKey)
                                }
                                rememberThreadPageContentScaffoldSlots(
                                    threadInstanceKey = ChannelId,
                                    routeActive = true,
                                    hostForeground = true,
                                    payload = payloadState,
                                    messageBodyTextStyle = TextStyle.Default,
                                    timelineSlice = timelineSlice,
                                    accessResolution = accessState,
                                    canonicalAccessResolved = accessState == ThreadAccessResolution.Resolved,
                                    replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                                    writeActionsEnabled = writeEnabled,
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
                                    linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap()),
                                    filesViewModel = null,
                                    memberSuggestionsFlow = flowOf(SharedMembersMemberSuggestionSlice()),
                                    channelSuggestionsFlow = flowOf(SharedMembersChannelSuggestionSlice()),
                                    selectedTab = RaftThreadTab.Chat,
                                    availableTabs = listOf(RaftThreadTab.Chat),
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
                                    onExportShareImage = { null },
                                    onSaveShareImage = { null },
                                    adaptiveStoreScope = RaftShellStoreScope.Legacy,
                                    adaptiveEventBus = eventBus,
                                    onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                    onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                    onBack = {},
                                    onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                    onComposerSendRequest = { ThreadComposerSendAdmission.Deferred },
                                    onComposerEvent = { action, value, asTask, _ ->
                                        if (action == "change") {
                                            draftViewModel.dispatch(
                                                SharedThreadComposerDraftIntent.Change(
                                                    seedText = value,
                                                    seedAsTask = asTask,
                                                )
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    }
                }
            }
            waitForIdle()

            // Cold LoadingShell Frame 1: real composer is mounted immediately!
            assertEquals(
                ThreadRouteMountPlan.LoadingShell,
                payloadState.threadRouteMountPlan(payloadState.toThreadTimelineSlice(), accessState),
            )
            onNodeWithTag(ThreadComposerRestingHeightPlaceholderTestTag).assertDoesNotExist()
            onNodeWithText(ChannelPlaceholder, useUnmergedTree = true).assertIsDisplayed()
            onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("cold draft")
            waitForIdle()
            assertEquals("cold draft", draftViewModel.state.value.seedText)

            // Known blockers during LoadingShell omit the composer cleanly.
            payloadState = coldPayload.copy(joined = false)
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()

            payloadState = coldPayload.copy(joined = true, channelArchived = true)
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()

            payloadState = coldPayload.copy(joined = true, channelArchived = false)
            composerLocked = true
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()

            // Restore unblocked LoadingShell, focus editor, then transition LoadingShell -> FeatureSurfaces.
            composerLocked = false
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("cold draft")
            onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()

            payloadState =
                coldPayload.copy(
                    status = "content",
                    messages =
                        listOf(
                            RaftThreadMessageItem(
                                id = "m1",
                                authorId = "u1",
                                authorName = "Artin",
                                body = "loaded message",
                            )
                        ),
                )
            accessState = ThreadAccessResolution.Resolved
            writeEnabled = true
            waitForIdle()
            assertEquals(
                ThreadRouteMountPlan.FeatureSurfaces,
                payloadState.threadRouteMountPlan(payloadState.toThreadTimelineSlice(), accessState),
            )
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("cold draft")
            assertEquals("cold draft", draftViewModel.state.value.seedText)
        }

    @Test
    fun coldEmptyDmKeepsComposerFocusedAcrossLoadingShellToFeatureSurfaces() =
        runRobolectricComposeUiTest {
            // Regression for Hands 2f972fb1 (#wg-mobile-feedback:#285): entering an uncached empty
            // DM and tapping the optimistic composer while LoadingShell is visible must keep the
            // editor focused (never detaching FocusTargetNode / InputConnection) when network load
            // settles to canonical empty content and switches to FeatureSurfaces.
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val persistSlice =
                SharedThreadComposerDraftPersistSlice(
                    SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
                )
            val draftViewModel = SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
            val eventBus = noopEventBus()
            val coldDmPayload =
                RaftThreadScreenPayload(
                    instanceId = DmInstanceId,
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = DmChannelId,
                    streamChannelId = DmChannelId,
                    status = "loading",
                    title = "IT-fluence-root",
                    joined = true,
                    canSend = true,
                    showComposer = true,
                    composer = RaftThreadComposerPayload(instanceId = DmInstanceId, placeholder = DmPlaceholder),
                )
            var payloadState by mutableStateOf(coldDmPayload)
            var accessState by mutableStateOf(ThreadAccessResolution.Loading)
            var writeEnabled by mutableStateOf(false)

            setContent {
                val timelineSlice = payloadState.toThreadTimelineSlice()
                val mountPlan = payloadState.threadRouteMountPlan(timelineSlice, accessState)
                val headerDisplay =
                    ThreadHeaderDisplayModel(
                        title = "IT-fluence-root",
                        subtitle = null,
                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                        channelKind = "dm",
                    )
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        // Standalone phone ThreadPage has no ancestor RaftForegroundBannerHandoff;
                        // exercise both RaftForegroundBannerHost and static CompositionLocal
                        // provider transitions across LoadingShell -> FeatureSurfaces.
                        ThreadRouteScaffoldStage(
                            isLoadingShell = mountPlan == ThreadRouteMountPlan.LoadingShell,
                            loadingSlots = {
                                rememberThreadDeferredLoadingScaffoldSlots(
                                    payload = payloadState,
                                    displayModel = headerDisplay,
                                    memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                                    onBack = {},
                                    showLoadingIndicator = true,
                                    optimisticComposerHost =
                                        ThreadLoadingOptimisticComposerHost(
                                            accessResolution = accessState,
                                            replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                                            composerDraftViewModel = draftViewModel,
                                            onSendRequest = { ThreadComposerSendAdmission.Deferred },
                                            onEvent = { action, value, asTask, _ ->
                                                if (action == "change") {
                                                    draftViewModel.dispatch(
                                                        SharedThreadComposerDraftIntent.Change(
                                                            seedText = value,
                                                            seedAsTask = asTask,
                                                        )
                                                    )
                                                }
                                            },
                                        ),
                                )
                            },
                            featureSlots = {
                                val resolvedAuxId = payloadState.resolvedAuxiliaryThreadId()
                                val baseComposer =
                                    remember(payloadState) {
                                        payloadState
                                            .resolveThreadComposer(displayName = headerDisplay.title)
                                            .copy(streamChannelId = resolvedAuxId)
                                    }
                                val composerSurface =
                                    remember(baseComposer, resolvedAuxId) {
                                        baseComposer
                                            .toThreadComposerSurface(channelId = resolvedAuxId.orEmpty())
                                            .withTaskV2()
                                    }
                                val draftKey = remember(composerSurface) { composerSurface.threadComposerDraftKey() }
                                remember(draftViewModel, baseComposer.instanceId, draftKey) {
                                    ensureThreadComposerDraftStarted(draftViewModel, baseComposer, draftKey)
                                }
                                val featureAppBotResolver = remember { raftStaticMemberAppBotResolver(emptyMap()) }
                                rememberThreadPageContentScaffoldSlots(
                                    providedValues =
                                        arrayOf(
                                            LocalRaftMemberAppBotResolver provides featureAppBotResolver,
                                            LocalThreadReverseLayout provides true,
                                        ),
                                    foregroundBanner =
                                        ThreadRouteForegroundBannerSlot(
                                            banner = null,
                                            topSafeArea = 0.dp,
                                            onBannerClick = {},
                                            onBannerDismiss = {},
                                        ),
                                    threadInstanceKey = DmInstanceId,
                                    routeActive = true,
                                    hostForeground = true,
                                    payload = payloadState,
                                    messageBodyTextStyle = TextStyle.Default,
                                    timelineSlice = timelineSlice,
                                    accessResolution = accessState,
                                    canonicalAccessResolved = accessState == ThreadAccessResolution.Resolved,
                                    replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                                    writeActionsEnabled = writeEnabled,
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
                                    linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap()),
                                    filesViewModel = null,
                                    memberSuggestionsFlow = flowOf(SharedMembersMemberSuggestionSlice()),
                                    channelSuggestionsFlow = flowOf(SharedMembersChannelSuggestionSlice()),
                                    selectedTab = RaftThreadTab.Chat,
                                    availableTabs = listOf(RaftThreadTab.Chat),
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
                                    onExportShareImage = { null },
                                    onSaveShareImage = { null },
                                    adaptiveStoreScope = RaftShellStoreScope.Legacy,
                                    adaptiveEventBus = eventBus,
                                    onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                    onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                    onBack = {},
                                    onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                    onComposerSendRequest = { ThreadComposerSendAdmission.Deferred },
                                    onComposerEvent = { action, value, asTask, _ ->
                                        if (action == "change") {
                                            draftViewModel.dispatch(
                                                SharedThreadComposerDraftIntent.Change(
                                                    seedText = value,
                                                    seedAsTask = asTask,
                                                )
                                            )
                                        }
                                    },
                                )
                            },
                        )
                    }
                }
            }
            waitForIdle()

            // Tap composer while uncached DM is still in LoadingShell.
            assertEquals(
                ThreadRouteMountPlan.LoadingShell,
                payloadState.threadRouteMountPlan(payloadState.toThreadTimelineSlice(), accessState),
            )
            onNodeWithText(DmPlaceholder, useUnmergedTree = true).assertIsDisplayed()
            onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()

            // Network settles to canonical empty DM -> switches LoadingShell -> FeatureSurfaces.
            payloadState = coldDmPayload.copy(status = "content", messages = emptyList())
            accessState = ThreadAccessResolution.Resolved
            writeEnabled = true
            waitForIdle()
            assertEquals(
                ThreadRouteMountPlan.FeatureSurfaces,
                payloadState.threadRouteMountPlan(payloadState.toThreadTimelineSlice(), accessState),
            )

            // Focus must remain attached without tapping again, and typing works immediately.
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("hello agent")
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("hello agent")
            assertEquals("hello agent", draftViewModel.state.value.seedText)
        }

    @Test
    fun coldChannelWithSendKeyEnabledAndJointKeyRefinementKeepsImeSessionAliveOnLoad() =
        runRobolectricComposeUiTest {
            // Regression for dm:@artin:#178:
            // - Passing `composerSendKeyEnabled = true` in both LoadingShell and FeatureSurfaces
            //   avoids flipping `KeyboardOptions.imeAction` (`Default -> Send`) on load settle.
            // - `Modifier.composerReportsFocus` keeps a single stable `onFocusChanged` node across
            //   `autofocusOnOpen: null -> non-null` and registers the already-focused editor.
            // - Reading `composerDraftViewModel.state.value` synchronously prevents a 1-frame
            //   `collectAsState()` lag from flashing `ThreadComposerRestingHeightPlaceholder` when
            //   `jointChannelId` refines `expectedDraftKey` mid-session.
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val persistSlice =
                SharedThreadComposerDraftPersistSlice(
                    SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
                )
            val draftViewModel = SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
            val eventBus = noopEventBus()
            val coldPayload =
                RaftThreadScreenPayload(
                    instanceId = ChannelId,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    sourceThreadId = ChannelId,
                    streamChannelId = ChannelId,
                    status = "loading",
                    title = "general",
                    joined = true,
                    canSend = true,
                    showComposer = true,
                    composer = RaftThreadComposerPayload(instanceId = ChannelId, placeholder = ChannelPlaceholder),
                )
            var payloadState by mutableStateOf(coldPayload)
            var accessState by mutableStateOf(ThreadAccessResolution.Loading)
            var writeEnabled by mutableStateOf(false)
            var jointChannelIdState by mutableStateOf<String?>(null)
            var hostComposeView: View? = null
            var focusHolders: ComposerFocusHolders? = null
            var sessionStarts = 0
            var sessionDisposals = 0
            val countingInterceptor =
                countingPlatformTextInputInterceptor(
                    onStart = { sessionStarts += 1 },
                    onDispose = { sessionDisposals += 1 },
                )

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                val timelineSlice = payloadState.toThreadTimelineSlice()
                val mountPlan = payloadState.threadRouteMountPlan(timelineSlice, accessState)
                val headerDisplay =
                    ThreadHeaderDisplayModel(
                        title = "general",
                        subtitle = null,
                        surfaceKind = RaftThreadSurfaceKind.Channel,
                        channelKind = "channel",
                    )
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        RaftWindowFocusScope {
                            val holders = LocalComposerFocusHolders.current
                            SideEffect { focusHolders = holders }
                            InterceptPlatformTextInput(interceptor = countingInterceptor) {
                                ThreadRouteScaffoldStage(
                                    isLoadingShell = mountPlan == ThreadRouteMountPlan.LoadingShell,
                                    loadingSlots = {
                                        rememberThreadDeferredLoadingScaffoldSlots(
                                            payload = payloadState,
                                            displayModel = headerDisplay,
                                            memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                                            onBack = {},
                                            showLoadingIndicator = true,
                                            optimisticComposerHost =
                                                ThreadLoadingOptimisticComposerHost(
                                                    accessResolution = accessState,
                                                    replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                                                    composerDraftViewModel = draftViewModel,
                                                    composerInstanceId = ChannelId,
                                                    jointChannelId = jointChannelIdState,
                                                    composerSendKeyEnabled = true,
                                                    onSendRequest = { ThreadComposerSendAdmission.Deferred },
                                                    onEvent = { action, value, asTask, _ ->
                                                        if (action == "change") {
                                                            draftViewModel.dispatch(
                                                                SharedThreadComposerDraftIntent.Change(
                                                                    seedText = value,
                                                                    seedAsTask = asTask,
                                                                )
                                                            )
                                                        }
                                                    },
                                                ),
                                        )
                                    },
                                    featureSlots = {
                                        val resolvedAuxId = payloadState.resolvedAuxiliaryThreadId()
                                        val effectiveChannelId =
                                            resolvedAuxId ?: payloadState.optimisticComposerChannelId(resolvedAuxId)
                                        val baseComposer =
                                            remember(payloadState, effectiveChannelId, resolvedAuxId) {
                                                payloadState
                                                    .resolveThreadComposer(displayName = headerDisplay.title)
                                                    .copy(
                                                        instanceId = ChannelId,
                                                        streamChannelId = effectiveChannelId,
                                                        enabled = payloadState.canSend && resolvedAuxId != null,
                                                    )
                                            }
                                        val composerSurface =
                                            remember(baseComposer, effectiveChannelId, jointChannelIdState) {
                                                baseComposer
                                                    .toThreadComposerSurface(
                                                        channelId = effectiveChannelId.orEmpty(),
                                                        jointChannelId = jointChannelIdState,
                                                    )
                                                    .withTaskV2()
                                            }
                                        val draftKey = remember(composerSurface) { composerSurface.threadComposerDraftKey() }
                                        remember(draftViewModel, baseComposer.instanceId, draftKey) {
                                            ensureThreadComposerDraftStarted(draftViewModel, baseComposer, draftKey)
                                        }
                                        rememberThreadPageContentScaffoldSlots(
                                            threadInstanceKey = ChannelId,
                                            routeActive = true,
                                            hostForeground = true,
                                            payload = payloadState,
                                            messageBodyTextStyle = TextStyle.Default,
                                            timelineSlice = timelineSlice,
                                            accessResolution = accessState,
                                            canonicalAccessResolved = accessState == ThreadAccessResolution.Resolved,
                                            replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                                            writeActionsEnabled = writeEnabled,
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
                                            linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap()),
                                            filesViewModel = null,
                                            memberSuggestionsFlow = flowOf(SharedMembersMemberSuggestionSlice()),
                                            channelSuggestionsFlow = flowOf(SharedMembersChannelSuggestionSlice()),
                                            selectedTab = RaftThreadTab.Chat,
                                            availableTabs = listOf(RaftThreadTab.Chat),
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
                                            composerSendKeyEnabled = true,
                                            onExportShareImage = { null },
                                            onSaveShareImage = { null },
                                            adaptiveStoreScope = RaftShellStoreScope.Legacy,
                                            adaptiveEventBus = eventBus,
                                            onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                            onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                            onBack = {},
                                            onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                            onComposerSendRequest = { ThreadComposerSendAdmission.Deferred },
                                            onComposerEvent = { action, value, asTask, _ ->
                                                if (action == "change") {
                                                    draftViewModel.dispatch(
                                                        SharedThreadComposerDraftIntent.Change(
                                                            seedText = value,
                                                            seedAsTask = asTask,
                                                        )
                                                    )
                                                }
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            // Open IME during cold LoadingShell and type a draft.
            assertEquals(
                ThreadRouteMountPlan.LoadingShell,
                payloadState.threadRouteMountPlan(payloadState.toThreadTimelineSlice(), accessState),
            )
            onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertTrue(composeRoot.onCheckIsTextEditor())
            onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("typing before load")
            waitForIdle()
            assertEquals("typing before load", draftViewModel.state.value.seedText)

            // Messages arrive + joint channel metadata refines expectedDraftKey + FeatureSurfaces mounts.
            payloadState =
                coldPayload.copy(
                    status = "content",
                    messages =
                        listOf(
                            RaftThreadMessageItem(
                                id = "m1",
                                authorId = "u1",
                                authorName = "Artin",
                                body = "refreshed message",
                            )
                        ),
                )
            jointChannelIdState = "joint-channel-1"
            accessState = ThreadAccessResolution.Resolved
            writeEnabled = true
            waitForIdle()

            assertEquals(
                ThreadRouteMountPlan.FeatureSurfaces,
                payloadState.threadRouteMountPlan(payloadState.toThreadTimelineSlice(), accessState),
            )
            onNodeWithTag(ThreadComposerRestingHeightPlaceholderTestTag).assertDoesNotExist()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            assertEquals(1, sessionStarts, "IME session must never restart on LoadingShell -> FeatureSurfaces")
            assertEquals(0, sessionDisposals, "IME session must never be cancelled on message refresh")
            assertTrue(composeRoot.onCheckIsTextEditor())
            assertTrue(checkNotNull(focusHolders).holders.isNotEmpty(), "composerReportsFocus must register already-focused editor")
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("typing before load")
            assertEquals("typing before load", draftViewModel.state.value.seedText)

            // Continued typing works immediately on the surviving session.
            onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput(" and more")
            waitForIdle()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertEquals("typing before load and more", draftViewModel.state.value.seedText)
        }

    @Test
    fun coldReplyThreadPreservesImeSessionAcrossProgressiveLoadInstanceSwapAndDraftKeyRefinement() =
        runRobolectricComposeUiTest {
            // Regression for dm:@artin:#178 on reply threads:
            // 1. Cold pending reply thread starts in LoadingShell with `instanceId = pending`,
            //    `streamChannelId = null`, draft keyed on `parentChannelId`.
            // 2. Access resolves early -> switches to progressive FeatureSurfaces while
            //    `status == "loading"` (`resolvedAuxiliaryThreadId() == null`).
            // 3. Messages finish loading with canonical `streamChannelId` and swapped
            //    `payload.instanceId` -> refines `draftKey` (`parentChannelId -> streamChannelId`).
            // Across EVERY step the live editor and its PlatformTextInputSession must stay alive.
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val persistSlice =
                SharedThreadComposerDraftPersistSlice(
                    SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
                )
            val draftViewModel = SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
            val eventBus = noopEventBus()
            val pendingInstanceId = "shared-shell-thread-pending-$ParentMessageId"
            val stableComposerInstanceId = pendingInstanceId
            val coldPendingReplyPayload =
                RaftThreadScreenPayload(
                    instanceId = pendingInstanceId,
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    parentSurfaceKind = RaftThreadSurfaceKind.Channel,
                    parentChannelId = ParentChannelId,
                    parentMessageId = ParentMessageId,
                    originParentMessageId = ParentMessageId,
                    sourceThreadId = null,
                    streamChannelId = null,
                    status = "loading",
                    title = "wg-mobile-feedback",
                    joined = false,
                    canSend = false,
                    showComposer = true,
                    composer = RaftThreadComposerPayload(instanceId = pendingInstanceId, placeholder = ReplyPlaceholder),
                )
            var payloadState by mutableStateOf(coldPendingReplyPayload)
            var accessState by mutableStateOf(ThreadAccessResolution.Loading)
            var writeEnabled by mutableStateOf(false)
            var parentAuthority by mutableStateOf(ReplyParentAuthorityStatus.Resolving)
            var hostComposeView: View? = null
            var sessionStarts = 0
            var sessionDisposals = 0
            val countingInterceptor =
                countingPlatformTextInputInterceptor(
                    onStart = { sessionStarts += 1 },
                    onDispose = { sessionDisposals += 1 },
                )

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                val timelineSlice = payloadState.toThreadTimelineSlice()
                val mountPlan = payloadState.threadRouteMountPlan(timelineSlice, accessState)
                val headerDisplay =
                    ThreadHeaderDisplayModel(
                        title = "wg-mobile-feedback",
                        subtitle = null,
                        surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                        channelKind = "channel",
                    )
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        RaftWindowFocusScope {
                            InterceptPlatformTextInput(interceptor = countingInterceptor) {
                                ThreadRouteScaffoldStage(
                                    isLoadingShell = mountPlan == ThreadRouteMountPlan.LoadingShell,
                                    loadingSlots = {
                                        rememberThreadDeferredLoadingScaffoldSlots(
                                            payload = payloadState,
                                            displayModel = headerDisplay,
                                            memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                                            onBack = {},
                                            showLoadingIndicator = true,
                                            optimisticComposerHost =
                                                ThreadLoadingOptimisticComposerHost(
                                                    accessResolution = accessState,
                                                    replyParentAuthority = parentAuthority,
                                                    composerDraftViewModel = draftViewModel,
                                                    composerInstanceId = stableComposerInstanceId,
                                                    onSendRequest = { ThreadComposerSendAdmission.Deferred },
                                                    onEvent = { action, value, asTask, _ ->
                                                        if (action == "change") {
                                                            draftViewModel.dispatch(
                                                                SharedThreadComposerDraftIntent.Change(
                                                                    seedText = value,
                                                                    seedAsTask = asTask,
                                                                )
                                                            )
                                                        }
                                                    },
                                                ),
                                        )
                                    },
                                    featureSlots = {
                                        val resolvedAuxId = payloadState.resolvedAuxiliaryThreadId()
                                        val effectiveChannelId =
                                            resolvedAuxId ?: payloadState.optimisticComposerChannelId(resolvedAuxId)
                                        val baseComposer =
                                            remember(payloadState, effectiveChannelId, resolvedAuxId) {
                                                payloadState
                                                    .resolveThreadComposer(displayName = headerDisplay.title)
                                                    .copy(
                                                        instanceId = stableComposerInstanceId,
                                                        streamChannelId = effectiveChannelId,
                                                        enabled = payloadState.canSend && resolvedAuxId != null,
                                                    )
                                            }
                                        val composerSurface =
                                            remember(baseComposer, effectiveChannelId) {
                                                baseComposer
                                                    .toThreadComposerSurface(
                                                        channelId = effectiveChannelId.orEmpty(),
                                                        parentChannelId = payloadState.parentChannelId,
                                                    )
                                                    .withTaskV2()
                                            }
                                        val draftKey = remember(composerSurface) { composerSurface.threadComposerDraftKey() }
                                        remember(draftViewModel, baseComposer.instanceId, draftKey) {
                                            ensureThreadComposerDraftStarted(draftViewModel, baseComposer, draftKey)
                                        }
                                        rememberThreadPageContentScaffoldSlots(
                                            threadInstanceKey = pendingInstanceId,
                                            routeActive = true,
                                            hostForeground = true,
                                            payload = payloadState,
                                            messageBodyTextStyle = TextStyle.Default,
                                            timelineSlice = timelineSlice,
                                            accessResolution = accessState,
                                            canonicalAccessResolved = payloadState.status == "content",
                                            replyParentAuthority = parentAuthority,
                                            writeActionsEnabled = writeEnabled,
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
                                            linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap()),
                                            filesViewModel = null,
                                            memberSuggestionsFlow = flowOf(SharedMembersMemberSuggestionSlice()),
                                            channelSuggestionsFlow = flowOf(SharedMembersChannelSuggestionSlice()),
                                            selectedTab = RaftThreadTab.Chat,
                                            availableTabs = listOf(RaftThreadTab.Chat),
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
                                            onExportShareImage = { null },
                                            onSaveShareImage = { null },
                                            adaptiveStoreScope = RaftShellStoreScope.Legacy,
                                            adaptiveEventBus = eventBus,
                                            onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                            onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                            onBack = {},
                                            onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                            onComposerSendRequest = { ThreadComposerSendAdmission.Deferred },
                                            onComposerEvent = { action, value, asTask, _ ->
                                                if (action == "change") {
                                                    draftViewModel.dispatch(
                                                        SharedThreadComposerDraftIntent.Change(
                                                            seedText = value,
                                                            seedAsTask = asTask,
                                                        )
                                                    )
                                                }
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            // Stage 1: Cold LoadingShell -> open IME and start typing.
            assertEquals(
                ThreadRouteMountPlan.LoadingShell,
                payloadState.threadRouteMountPlan(payloadState.toThreadTimelineSlice(), accessState),
            )
            onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("reply before load")
            waitForIdle()
            assertEquals("reply before load", draftViewModel.state.value.seedText)

            // Stage 2: Parent access resolves before replies arrive -> progressive FeatureSurfaces
            // with `status == "loading"` and `resolvedAuxiliaryThreadId() == null`.
            accessState = ThreadAccessResolution.Resolved
            parentAuthority = ReplyParentAuthorityStatus.Writable
            writeEnabled = true
            payloadState = coldPendingReplyPayload.copy(joined = true, canSend = true)
            waitForIdle()
            assertEquals(
                ThreadRouteMountPlan.FeatureSurfaces,
                payloadState.threadRouteMountPlan(payloadState.toThreadTimelineSlice(), accessState),
            )
            onNodeWithTag(ThreadComposerRestingHeightPlaceholderTestTag).assertDoesNotExist()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertTrue(composeRoot.onCheckIsTextEditor())
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("reply before load")

            // Stage 3: Replies finish loading with canonical streamChannelId and swapped payload.instanceId.
            payloadState =
                coldPendingReplyPayload.copy(
                    instanceId = "shared-shell-thread-$ReplyThreadId",
                    sourceThreadId = ReplyThreadId,
                    streamChannelId = ReplyThreadId,
                    status = "content",
                    joined = true,
                    canSend = true,
                    messages =
                        listOf(
                            RaftThreadMessageItem(
                                id = "r1",
                                authorId = "u1",
                                authorName = "Artin",
                                body = "loaded reply",
                            )
                        ),
                    composer =
                        RaftThreadComposerPayload(
                            instanceId = "shared-shell-thread-$ReplyThreadId",
                            placeholder = ReplyPlaceholder,
                        ),
                )
            waitForIdle()
            onNodeWithTag(ThreadComposerRestingHeightPlaceholderTestTag).assertDoesNotExist()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            assertEquals(1, sessionStarts, "canonical reply resolution must not restart IME session")
            assertEquals(0, sessionDisposals, "canonical reply resolution must not cancel IME session")
            assertTrue(composeRoot.onCheckIsTextEditor())
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("reply before load")
            assertEquals("reply before load", draftViewModel.state.value.seedText)

            // Typing continues seamlessly without tapping again.
            onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput(" and after")
            waitForIdle()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertEquals("reply before load and after", draftViewModel.state.value.seedText)
        }

    @Test
    fun unresolvedNonReplyCanonicalAccessKeepsImeSessionAliveUntilWriteAuthorityResolves() =
        runRobolectricComposeUiTest {
            // Regression for dm:@artin:#178 (unknownCanonicalContentAccess):
            // A non-reply conversation (such as a task conversation waiting on parent channel
            // detail) can transition `accessResolution = Resolved` with
            // `canonicalAccessResolved = false, writeActionsEnabled = false` once messages load.
            // The optimistic composer must remain mounted across that pending-authority window so
            // an already-focused editor is not unmounted and its IME is not dismissed.
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val persistSlice =
                SharedThreadComposerDraftPersistSlice(
                    SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
                )
            val draftViewModel = SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
            val eventBus = noopEventBus()
            val coldPayload =
                RaftThreadScreenPayload(
                    instanceId = ChannelId,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    sourceThreadId = ChannelId,
                    streamChannelId = ChannelId,
                    status = "loading",
                    title = "general",
                    joined = true,
                    canSend = false,
                    showComposer = true,
                    composer = RaftThreadComposerPayload(instanceId = ChannelId, placeholder = ChannelPlaceholder),
                )
            var payloadState by mutableStateOf(coldPayload)
            var accessState by mutableStateOf(ThreadAccessResolution.Loading)
            var canonicalAccessResolved by mutableStateOf(false)
            var writeEnabled by mutableStateOf(false)
            var hostComposeView: View? = null
            var sessionStarts = 0
            var sessionDisposals = 0
            val countingInterceptor =
                countingPlatformTextInputInterceptor(
                    onStart = { sessionStarts += 1 },
                    onDispose = { sessionDisposals += 1 },
                )

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                val timelineSlice = payloadState.toThreadTimelineSlice()
                val mountPlan = payloadState.threadRouteMountPlan(timelineSlice, accessState)
                val headerDisplay =
                    ThreadHeaderDisplayModel(
                        title = "general",
                        subtitle = null,
                        surfaceKind = RaftThreadSurfaceKind.Channel,
                        channelKind = "channel",
                    )
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        RaftWindowFocusScope {
                            InterceptPlatformTextInput(interceptor = countingInterceptor) {
                                ThreadRouteScaffoldStage(
                                    isLoadingShell = mountPlan == ThreadRouteMountPlan.LoadingShell,
                                    loadingSlots = {
                                        rememberThreadDeferredLoadingScaffoldSlots(
                                            payload = payloadState,
                                            displayModel = headerDisplay,
                                            memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                                            onBack = {},
                                            showLoadingIndicator = true,
                                            optimisticComposerHost =
                                                ThreadLoadingOptimisticComposerHost(
                                                    accessResolution = accessState,
                                                    replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                                                    composerDraftViewModel = draftViewModel,
                                                    composerInstanceId = ChannelId,
                                                    onSendRequest = { ThreadComposerSendAdmission.Deferred },
                                                    onEvent = { action, value, asTask, _ ->
                                                        if (action == "change") {
                                                            draftViewModel.dispatch(
                                                                SharedThreadComposerDraftIntent.Change(
                                                                    seedText = value,
                                                                    seedAsTask = asTask,
                                                                )
                                                            )
                                                        }
                                                    },
                                                ),
                                        )
                                    },
                                    featureSlots = {
                                        val resolvedAuxId = payloadState.resolvedAuxiliaryThreadId()
                                        val effectiveChannelId =
                                            resolvedAuxId ?: payloadState.optimisticComposerChannelId(resolvedAuxId)
                                        val baseComposer =
                                            remember(payloadState, effectiveChannelId, resolvedAuxId) {
                                                payloadState
                                                    .resolveThreadComposer(displayName = headerDisplay.title)
                                                    .copy(
                                                        instanceId = ChannelId,
                                                        streamChannelId = effectiveChannelId,
                                                        enabled = payloadState.canSend && resolvedAuxId != null,
                                                    )
                                            }
                                        val composerSurface =
                                            remember(baseComposer, effectiveChannelId) {
                                                baseComposer
                                                    .toThreadComposerSurface(channelId = effectiveChannelId.orEmpty())
                                                    .withTaskV2()
                                            }
                                        val draftKey = remember(composerSurface) { composerSurface.threadComposerDraftKey() }
                                        remember(draftViewModel, baseComposer.instanceId, draftKey) {
                                            ensureThreadComposerDraftStarted(draftViewModel, baseComposer, draftKey)
                                        }
                                        rememberThreadPageContentScaffoldSlots(
                                            threadInstanceKey = ChannelId,
                                            routeActive = true,
                                            hostForeground = true,
                                            payload = payloadState,
                                            messageBodyTextStyle = TextStyle.Default,
                                            timelineSlice = timelineSlice,
                                            accessResolution = accessState,
                                            canonicalAccessResolved = canonicalAccessResolved,
                                            replyParentAuthority = ReplyParentAuthorityStatus.Writable,
                                            writeActionsEnabled = writeEnabled,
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
                                            linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap()),
                                            filesViewModel = null,
                                            memberSuggestionsFlow = flowOf(SharedMembersMemberSuggestionSlice()),
                                            channelSuggestionsFlow = flowOf(SharedMembersChannelSuggestionSlice()),
                                            selectedTab = RaftThreadTab.Chat,
                                            availableTabs = listOf(RaftThreadTab.Chat),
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
                                            onExportShareImage = { null },
                                            onSaveShareImage = { null },
                                            adaptiveStoreScope = RaftShellStoreScope.Legacy,
                                            adaptiveEventBus = eventBus,
                                            onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                            onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                            onBack = {},
                                            onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                            onComposerSendRequest = { ThreadComposerSendAdmission.Deferred },
                                            onComposerEvent = { action, value, asTask, _ ->
                                                if (action == "change") {
                                                    draftViewModel.dispatch(
                                                        SharedThreadComposerDraftIntent.Change(
                                                            seedText = value,
                                                            seedAsTask = asTask,
                                                        )
                                                    )
                                                }
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            // Open IME during LoadingShell and type a draft.
            onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("task draft")
            waitForIdle()

            // Stage 2: Timeline arrives with unattested membership (unknownCanonicalContentAccess).
            payloadState =
                coldPayload.copy(
                    status = "content",
                    joined = true,
                    canSend = false,
                    messages =
                        listOf(
                            RaftThreadMessageItem(
                                id = "m-task-1",
                                authorId = "u1",
                                authorName = "Artin",
                                body = "task body",
                            )
                        ),
                )
            accessState = ThreadAccessResolution.Resolved
            canonicalAccessResolved = false
            writeEnabled = false
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertTrue(composeRoot.onCheckIsTextEditor())
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("task draft")

            // Stage 3: Canonical access settles to writable.
            payloadState = payloadState.copy(canSend = true)
            canonicalAccessResolved = true
            writeEnabled = true
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
            assertEquals(1, sessionStarts)
            assertEquals(0, sessionDisposals)
            assertTrue(composeRoot.onCheckIsTextEditor())
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("task draft")
            assertEquals("task draft", draftViewModel.state.value.seedText)
        }

    @Test
    fun replyThreadKeepsOptimisticComposerMountedWhileParentPermissionResolvesAndCollapsesWhenParentArchivedOrReadOnly() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val persistSlice =
                SharedThreadComposerDraftPersistSlice(
                    SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
                )
            val draftViewModel = SharedThreadComposerDraftViewModel(persistSlices = listOf(persistSlice))
            val eventBus = noopEventBus()
            val replyPayload =
                RaftThreadScreenPayload(
                    instanceId = ReplyThreadId,
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    parentSurfaceKind = RaftThreadSurfaceKind.Channel,
                    parentChannelId = ParentChannelId,
                    parentMessageId = ParentMessageId,
                    originParentMessageId = ParentMessageId,
                    sourceThreadId = ReplyThreadId,
                    streamChannelId = ReplyThreadId,
                    status = "content",
                    title = "wg-mobile-feedback",
                    joined = false,
                    canSend = false,
                    showComposer = true,
                    messages =
                        listOf(
                            RaftThreadMessageItem(
                                id = "r1",
                                authorId = "u1",
                                authorName = "Artin",
                                body = "loaded reply while parent permission resolves",
                            )
                        ),
                    composer = RaftThreadComposerPayload(instanceId = ReplyThreadId, placeholder = ReplyPlaceholder),
                )

            // Replies have already resolved (`accessResolution == Resolved, writeActionsEnabled == false`)
            // while parent-channel permission is still `Resolving` -> `Unknown` -> `Writable`.
            var uiPayload by mutableStateOf(replyPayload)
            var uiAccess by mutableStateOf(ThreadAccessResolution.Resolved)
            var uiWriteEnabled by mutableStateOf(false)
            var uiParentAuthority by mutableStateOf(ReplyParentAuthorityStatus.Resolving)
            var uiKnownParentWritable by mutableStateOf<Boolean?>(null)
            var uiKnownParentArchived by mutableStateOf(false)

            setContent {
                val resolvedAuxId = uiPayload.resolvedAuxiliaryThreadId()
                val baseComposer =
                    remember(uiPayload, resolvedAuxId) {
                        uiPayload
                            .resolveThreadComposer(displayName = uiPayload.title)
                            .copy(
                                instanceId = ReplyThreadId,
                                streamChannelId = resolvedAuxId,
                                enabled = uiPayload.canSend && resolvedAuxId != null,
                            )
                    }
                val composerSurface =
                    remember(baseComposer, resolvedAuxId) {
                        baseComposer
                            .toThreadComposerSurface(
                                channelId = resolvedAuxId.orEmpty(),
                                parentChannelId = uiPayload.parentChannelId,
                            )
                            .withTaskV2()
                    }
                val draftKey = remember(composerSurface) { composerSurface.threadComposerDraftKey() }
                remember(draftViewModel, baseComposer.instanceId, draftKey) {
                    ensureThreadComposerDraftStarted(draftViewModel, baseComposer, draftKey)
                }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        val slots =
                            rememberThreadPageContentScaffoldSlots(
                                threadInstanceKey = ReplyThreadId,
                                routeActive = true,
                                hostForeground = true,
                                payload = uiPayload,
                                messageBodyTextStyle = TextStyle.Default,
                                timelineSlice = uiPayload.toThreadTimelineSlice(),
                                accessResolution = uiAccess,
                                canonicalAccessResolved = true,
                                replyParentAuthority = uiParentAuthority,
                                knownReplyParentWritable = uiKnownParentWritable,
                                knownReplyParentArchived = uiKnownParentArchived,
                                writeActionsEnabled = uiWriteEnabled,
                                replyMetadataByParentId = emptyMap(),
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "wg-mobile-feedback",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                                        channelKind = "channel",
                                    ),
                                composerSurface = composerSurface,
                                baseComposerState = baseComposer,
                                composerDraftViewModel = draftViewModel,
                                composerDraftPersistSlice = persistSlice,
                                resolvedAuxiliaryThreadId = resolvedAuxId,
                                tasksViewModel = null,
                                taskChannelId = null,
                                taskIdentityOptions = emptyList(),
                                linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = false, lookup = emptyMap()),
                                filesViewModel = null,
                                memberSuggestionsFlow = flowOf(SharedMembersMemberSuggestionSlice()),
                                channelSuggestionsFlow = flowOf(SharedMembersChannelSuggestionSlice()),
                                selectedTab = RaftThreadTab.Chat,
                                availableTabs = listOf(RaftThreadTab.Chat),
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
                                onExportShareImage = { null },
                                onSaveShareImage = { null },
                                adaptiveStoreScope = RaftShellStoreScope.Legacy,
                                adaptiveEventBus = eventBus,
                                onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                onBack = {},
                                onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                onComposerSendRequest = { ThreadComposerSendAdmission.Deferred },
                                onComposerEvent = { action, value, asTask, _ ->
                                    if (action == "change") {
                                        draftViewModel.dispatch(
                                            SharedThreadComposerDraftIntent.Change(
                                                seedText = value,
                                                seedAsTask = asTask,
                                            )
                                        )
                                    }
                                },
                            )
                        ThreadRouteScaffold(slots)
                    }
                }
            }
            waitForIdle()

            // Stage 1: Resolved content + parent authority Resolving -> real interactive composer mounted.
            onNodeWithTag(ThreadComposerRestingHeightPlaceholderTestTag).assertDoesNotExist()
            onNodeWithText(ReplyPlaceholder, useUnmergedTree = true).assertIsDisplayed()
            onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).performTextInput("thread reply draft")
            waitForIdle()
            assertEquals("thread reply draft", draftViewModel.state.value.seedText)

            // Stage 2: Initial Home lookup misses (`replyParentAuthority == Unknown`) ->
            // swaps to the explicit permissions notice instead of keeping a dead composer mounted, while preserving the draft.
            uiParentAuthority = ReplyParentAuthorityStatus.Unknown
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Checking permissions - sending is temporarily unavailable", useUnmergedTree = true).assertIsDisplayed()
            assertEquals("thread reply draft", draftViewModel.state.value.seedText)

            // Stage 3: Parent resolves Writable -> composer remounts and restores the typed draft.
            uiPayload = replyPayload.copy(joined = true, canSend = true)
            uiParentAuthority = ReplyParentAuthorityStatus.Writable
            uiWriteEnabled = true
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertTextContains("thread reply draft")

            // Stage 4: Known read-only parent channel while Resolving -> composer collapses immediately without notice flash.
            uiPayload = replyPayload
            uiWriteEnabled = false
            uiParentAuthority = ReplyParentAuthorityStatus.Resolving
            uiKnownParentWritable = false
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()
            assertEquals("thread reply draft", draftViewModel.state.value.seedText)

            // Stage 5: Known archived parent channel while Resolving -> composer stays hidden and Archived notice shows.
            uiKnownParentArchived = true
            waitForIdle()
            onNode(hasSetTextAction(), useUnmergedTree = true).assertDoesNotExist()
            assertEquals("thread reply draft", draftViewModel.state.value.seedText)
        }

    @Test
    fun deferredReplySendToastsAndPreservesDraftWhenParentAuthorityBecomesUnknownOrTimesOut() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val toasts = mutableListOf<String>()
            val bridge = BridgeModule()
            val testVmScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
            val dataSource =
                testSharedThreadDataSource(
                    networkApi = SharedThreadStoreTest.FakeThreadApi(),
                    sessionStore = InMemoryRaftAuthSessionStore(SharedThreadStoreTest.sampleSession()),
                    cacheEnvironmentIdProvider = { "https://api.raft.test" },
                    storeScope = testVmScope,
                )
            val replyPayload =
                RaftThreadScreenPayload(
                    instanceId = ReplyThreadId,
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    parentSurfaceKind = RaftThreadSurfaceKind.Channel,
                    parentChannelId = ParentChannelId,
                    parentMessageId = ParentMessageId,
                    originParentMessageId = ParentMessageId,
                    sourceThreadId = ReplyThreadId,
                    streamChannelId = ReplyThreadId,
                    status = "content",
                    title = "wg-mobile-feedback",
                    joined = false,
                    canSend = false,
                    showComposer = true,
                )
            val threadViewModel =
                SharedThreadViewModel(
                    dataSource = dataSource,
                    initialPayload = replyPayload,
                    scopeOverride = testVmScope,
                )
            val draftViewModel = SharedThreadComposerDraftViewModel()
            draftViewModel.dispatch(
                SharedThreadComposerDraftIntent.Start(
                    composer =
                        RaftThreadComposerPayload(
                            instanceId = ReplyThreadId,
                            seedText = "queued reply draft",
                            seedAsTask = false,
                        ),
                    draftKey = "reply:$ReplyThreadId",
                )
            )
            val pendingSendState =
                mutableStateOf<ThreadComposerSendRequest?>(
                    ThreadComposerSendRequest(
                        editorSessionId = 1L,
                        value = androidx.compose.ui.text.input.TextFieldValue("queued reply draft"),
                        asTask = false,
                    )
                )
            val renderSliceState =
                mutableStateOf(
                    SharedThreadState(payload = replyPayload)
                        .toRenderSlice()
                        .copy(
                            accessResolution = ThreadAccessResolution.Resolved,
                            writeActionsEnabled = false,
                            replyParentAuthority = ReplyParentAuthorityStatus.Resolving,
                        )
                )
            val externalShareRequested = mutableStateOf(false)
            val externalShareAuthority = mutableStateOf<build.raft.app.data.RaftExpectedAuthBinding?>(null)
            var timeoutMillis by mutableStateOf(10_000L)

            setContent {
                val performSendState = androidx.compose.runtime.rememberUpdatedState({ false })
                val handleSendState =
                    androidx.compose.runtime.rememberUpdatedState<(ThreadComposerSendRequest) -> ThreadComposerSendAdmission>(
                        { ThreadComposerSendAdmission.Rejected }
                    )
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(livePager)) {
                    build.raft.app.components.RaftDesignSystemTheme {
                        build.raft.app.thread.ThreadComposerDeferredSendEffects(
                            bridge = bridge,
                            dataSource = dataSource,
                            threadViewModel = threadViewModel,
                            composerDraftViewModel = draftViewModel,
                            threadInstanceKey = ReplyThreadId,
                            pendingOptimisticSendState = pendingSendState,
                            renderSliceState = renderSliceState,
                            threadLimitLocked = false,
                            renderedThread = replyPayload,
                            composerSurface = ThreadComposerSurface(channelId = ReplyThreadId, parentChannelId = ParentChannelId),
                            externalShareSendRequestedState = externalShareRequested,
                            externalShareExpectedAuthorityState = externalShareAuthority,
                            latestPerformComposerSendState = performSendState,
                            latestHandleComposerSendRequestState = handleSendState,
                            deferredSendTimeoutMillis = timeoutMillis,
                            onToast = { toasts += it },
                        )
                    }
                }
            }
            waitForIdle()
            // Still waiting while Resolving.
            assertTrue(pendingSendState.value != null)
            assertEquals(emptyList(), toasts)

            // Case 1: Resolving settles to Unknown -> deferred send aborts with permissions toast and preserves draft.
            runOnIdle {
                renderSliceState.value =
                    renderSliceState.value.copy(replyParentAuthority = ReplyParentAuthorityStatus.Unknown)
            }
            waitForIdle()
            assertEquals(null, pendingSendState.value)
            assertEquals(listOf("Checking permissions - sending is temporarily unavailable"), toasts)
            assertEquals("queued reply draft", draftViewModel.state.value.seedText)

            // Case 2: Resolving settles to Denied -> deferred send aborts with general send-failed toast and preserves draft.
            runOnIdle {
                toasts.clear()
                renderSliceState.value =
                    renderSliceState.value.copy(replyParentAuthority = ReplyParentAuthorityStatus.Denied)
                pendingSendState.value =
                    ThreadComposerSendRequest(
                        editorSessionId = 2L,
                        value = androidx.compose.ui.text.input.TextFieldValue("queued reply draft"),
                        asTask = false,
                    )
            }
            waitForIdle()
            assertEquals(null, pendingSendState.value)
            assertEquals(listOf("Couldn't send the message"), toasts)
            assertEquals("queued reply draft", draftViewModel.state.value.seedText)

            // Case 3: Resolving stays stuck past deferredSendTimeoutMillis -> aborts with permissions toast and preserves draft.
            runOnIdle {
                toasts.clear()
                timeoutMillis = 20L
                renderSliceState.value =
                    renderSliceState.value.copy(replyParentAuthority = ReplyParentAuthorityStatus.Resolving)
                pendingSendState.value =
                    ThreadComposerSendRequest(
                        editorSessionId = 3L,
                        value = androidx.compose.ui.text.input.TextFieldValue("queued reply draft"),
                        asTask = false,
                    )
            }
            waitForIdle()
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            mainClock.advanceTimeBy(100L)
            waitForIdle()
            assertEquals(null, pendingSendState.value)
            assertEquals(listOf("Checking permissions - sending is temporarily unavailable"), toasts)
            assertEquals("queued reply draft", draftViewModel.state.value.seedText)
            testVmScope.cancel()
        }

    private fun countingPlatformTextInputInterceptor(
        onStart: () -> Unit,
        onDispose: () -> Unit,
    ): PlatformTextInputInterceptor =
        object : PlatformTextInputInterceptor {
            override suspend fun interceptStartInputMethod(
                request: PlatformTextInputMethodRequest,
                nextHandler: PlatformTextInputSession,
            ): Nothing {
                onStart()
                try {
                    nextHandler.startInputMethod(request)
                } finally {
                    onDispose()
                }
            }
        }

    private fun dispatchWindowFocus(composeRoot: View, hasFocus: Boolean) {
        val viewRoot = checkNotNull(composeRoot.rootView.parent) { "composeRoot must be attached to a ViewRootImpl" }
        Shadow.extract<ShadowViewRootImpl>(viewRoot).callWindowFocusChanged(hasFocus)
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
        const val ChannelId = "channel-general"
        const val ChannelPlaceholder = "Message #general"
        const val ParentChannelId = "channel-wg"
        const val ParentMessageId = "m-parent"
        const val ReplyThreadId = "thread-52bdd7b9"
        const val ReplyPlaceholder = "Reply in thread"
        const val DmInstanceId = "dm:b8689d95"
        const val DmChannelId = "b8689d95"
        const val DmPlaceholder = "Message IT-fluence-root"
    }
}
