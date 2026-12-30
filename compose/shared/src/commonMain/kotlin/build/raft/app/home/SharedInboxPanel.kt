package build.raft.app

import build.raft.app.components.enabled
import build.raft.app.components.rememberRaftRealtimePagePullToRefreshMode
import build.raft.app.components.silent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import build.raft.app.model.avatarWireValueForAvatarSlot
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.artifactWebUrl
import build.raft.designsystem.haptics.rememberRaftHaptics
import build.raft.designsystem.components.RaftHeaderStatusTitleDefaults
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.shell.AppShellScrollToTopRequestFence
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.RaftAppShellBodyTopBanner
import build.raft.app.shell.RaftAppShellScope
import build.raft.app.shell.rememberRaftAppShellScope
import build.raft.app.shell.rememberRaftHeaderSyncStatusUi
import build.raft.app.shell.rememberRaftWebPageOpener
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.currentServerSlug
import build.raft.app.thread.dispatch
import build.raft.app.thread.formatTimestampLabel
import build.raft.app.thread.icon
import build.raft.app.thread.iconName
import build.raft.app.thread.localizedLabel
import build.raft.app.thread.mobileThreadPageSize
import build.raft.app.thread.productActivityItemKind
import build.raft.app.thread.threadUserFacingErrorLabels
import build.raft.app.thread.toConversationOpenSourceMessageIdentity
import build.raft.app.toConversationOpenSourceMessageIdentity
import build.raft.app.base.BridgeModule
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.ACTIVITY_PINS_FEATURE_FLAG_KEY
import build.raft.app.data.ACTIVITY_PINS_MAX
import build.raft.app.data.ActivityPinRow
import build.raft.app.data.ActivityPinsCollapsedRepository
import build.raft.app.data.PinActivityOutcome
import build.raft.app.data.ActivityGroupedEntry
import build.raft.app.data.PinnedConversationArtifacts
import build.raft.app.data.groupActivityListWithPins
import build.raft.app.data.ActivityDoneCommitTrigger
import build.raft.app.data.ActivityDoneTraceEvent
import build.raft.app.data.ActivityFilterChoice
import build.raft.app.data.ActivityFilterPreferenceRepository
import build.raft.app.data.ActivityReappearCause
import build.raft.app.data.ActivityReplyThreadPrewarmMarker
import build.raft.app.data.ActivitySeqChange
import build.raft.app.data.activityDoneTraceRowKind
import build.raft.app.data.activityMonotonicClock
import build.raft.app.data.RaftStaleReadRecoverySignals
import build.raft.app.data.ActivityUnreadSummaryProjection
import build.raft.app.data.ActivityUpdateTrackingState
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftReadToggleNotice
import build.raft.app.data.ActionCardCloseOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.RaftIntegrationsActionsPushApiClient
import build.raft.app.data.RaftIntegrationsActionsPushNetworkApi
import build.raft.app.data.isAmbiguousActionCloseTransportFailure
import build.raft.app.data.SharedToAnswerState
import build.raft.app.data.ToAnswerEnded
import build.raft.app.data.ToAnswerItem
import build.raft.app.data.ToAnswerStatus
import build.raft.app.data.ToAnswerWaitingIndex
import build.raft.app.data.waitingIndexForServer
import build.raft.app.data.shownActivityFilterChoice
import build.raft.app.data.showsUnread
import build.raft.app.data.isTaskConversation
import build.raft.app.data.RaftActivityAction
import build.raft.app.data.RaftActivityActionSurface
import build.raft.app.data.RaftActivityMarkAction
import build.raft.app.data.RaftActivityReplyLayout
import build.raft.app.data.RaftProductEvents
import build.raft.app.data.HomeThreadUnfollowPhase
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.SharedHomeContentState
import androidx.compose.runtime.Immutable
import build.raft.designsystem.gesture.LocalRaftScrollInProgress
import build.raft.designsystem.gesture.raftHoldsHorizontalDragsWhileScrolling
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.app.shell.raftSideColumnActive
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.RaftRealtimeEvents
import build.raft.app.data.activityVisibleSummaryCounts
import build.raft.app.data.hasUnopenableInternalJointParentSource
import build.raft.app.data.isUnfollowedActivityThread
import build.raft.app.data.isFollowedActivityThread
import build.raft.app.data.MOBILE_ACTIVITY_STABLE_ORDER_FEATURE_FLAG_KEY
import build.raft.app.data.RealConversationRepository
import build.raft.app.data.RealInboxRepository
import build.raft.app.data.RealChannelRepository
import build.raft.app.data.RealMemberRepository
import build.raft.app.data.RealReadReceiptRepository
import build.raft.app.data.NetworkRaftThreadApi
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedActivityIntent
import build.raft.app.data.SharedActivityStore
import build.raft.app.data.SharedActivityPendingDeferredHide
import build.raft.app.data.ChannelLoungeAgent
import build.raft.app.data.loungeAgentDisplayName
import build.raft.app.data.SharedActivitySenderProfile
import build.raft.app.data.SharedActivityPresentationCheckpoint
import build.raft.app.data.SharedActivityPresentationStore
import build.raft.app.data.SharedActivityState
import build.raft.app.data.listsUnfollowedActivityThreads
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.mergedSharedConversationDirectoryState
import build.raft.app.data.realtime.RaftRealtimeNotifyContract
import build.raft.app.data.toSharedConversationDirectoryState
import build.raft.app.iconName
import build.raft.app.localizedLabel
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.app.data.activityPendingUpdateIncrement
import build.raft.app.data.activityPendingUpdateMarkers
import build.raft.app.data.activityUpdatePresentation
import build.raft.app.data.activityUpdateRevisionMessageId
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.markdown.traceMarkdownSection
import build.raft.app.markdown.traceMarkdownSectionNonComposable
import build.raft.app.members.LocalRaftMemberAppBotResolver
import build.raft.app.members.iconName
import build.raft.app.members.localizedLabel
import build.raft.app.members.rememberRaftMemberAppBotResolver
import build.raft.app.members.rememberRaftMemberAvatarResolver
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadConversation
import build.raft.app.model.threadIdentity
import build.raft.app.model.topLevelThreadId
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import build.raft.designsystem.components.RaftPullToRefresh
import build.raft.app.components.RaftSlotIcon
import build.raft.app.components.raftHeaderRefreshIndicatorVisible
import build.raft.app.components.rememberRaftDelayedIndicatorVisible
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.designsystem.components.RaftToast
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftConversationKindGlyph
import build.raft.designsystem.components.RaftConversationKindIcon
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftFilterChip
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftPickerTriggerButton
import build.raft.designsystem.components.raftClickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.key
import build.raft.app.compat.pager.Pager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import build.raft.app.data.RaftAgentLounges
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.runningFold
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlin.time.TimeSource
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftEmptyStateDefaults
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.theme.raftComponentTokens
import build.raft.designsystem.theme.raftControlMetrics


@Composable
internal fun SharedHomeActivityScreen(
    bridge: BridgeModule,
    authStore: RaftAuthSessionStore,
    routeVisibleTick: Int = 0,
    active: Boolean = true,
    onOpenMessage: (HomeMessageOpenRequest) -> Unit,
    onClose: (() -> Unit)? = null,
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    includeTopSafeArea: Boolean = true,
    timeContext: RaftTimeContext? = null,
    shellScope: RaftAppShellScope = rememberRaftAppShellScope(),
    storeScope: RaftShellStoreScope = RaftShellStoreScope.Legacy,
    // task #383: secondary-route pages (ComposeHomeActivityPage) never see a
    // Kuikly pageDidAppear on app foreground, so they opt into refreshing on
    // the app-scope appLifecycle resume/show broadcast. Shell surfaces leave
    // this off: the app shell owns foreground reconciliation there.
    refreshOnAppLifecycleResume: Boolean = false,
    // task #45: when the adaptive workspace drives the detail pane, its
    // selection identity (threadId) is the source of truth for the row
    // highlight; a stale checkpoint key must not resurface.
    externalSelectedThreadId: String? = null,
    /** Artifact id open beside the wide Activity list (web `object:artifact:<id>` highlight); null when none. */
    externalSelectedArtifactId: String? = null,
    /**
     * Wide split-pane Artifact opener: when non-null, clicking an Activity Artifact row opens in
     * the right detail pane beside the Activity list instead of pushing a full-screen window page.
     */
    onOpenArtifact: ((target: ArtifactLinkTarget, storeScope: RaftShellStoreScope?, conversationId: String?) -> Boolean)? = null,
    /**
     * True while the wide list-detail host owns the selection: then a null
     * [externalSelectedThreadId] and [externalSelectedArtifactId] mean nothing is open beside the
     * list, and the row highlight clears with it (the detail closed by Back or ×). On a phone the panel keeps its own.
     */
    externalSelectionOwned: Boolean = false,
    /**
     * Whether the conversation [externalSelectedThreadId] names was opened from this Activity surface
     * (a row, a link, Back), not left beside the list by another tab (Chat's conversation in the
     * shared slot, RaftRailPlaces.kt). The reopen on arrival counts only that as something open.
     * Null: any [externalSelectedThreadId] counts.
     */
    externalSelectionOpenedHere: Boolean? = null,
    // Activity hosted as an app-shell bottom tab: main-tab header.
    mainTab: Boolean = false,
    // App-shell bottom-tab double tap generation (AppShellTabScrollToTopRequests.activity).
    scrollToTopRequest: Int = 0,
    /**
     * The Activity surface's visits ([rememberActivityArrivalVisits]) when the host keeps them above
     * a list that can leave composition (the wide split's collapsed list); null keeps one here.
     */
    arrivalVisits: ActivityArrivalVisits? = null,
    /**
     * Whether the Activity visit goes on (mobile #499): the tab is still the selected one, also while a
     * page opened from it (the phone's conversation) covers it and [active] is false. The rows read in
     * Unread stay listed, read, until the visit ends. Defaults to [active] (a host with no cover).
     */
    visitActive: Boolean = active,
    modifier: Modifier = Modifier
) {
    val pager = LocalActivity.current.getPager() as Pager
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val networkClient = remember(sharedStores, storeScope) { sharedStores.networkClient(storeScope) }
    val selectedServerStore = remember(sharedStores, storeScope) { sharedStores.selectedServerStore(storeScope) }
    val repository =
        remember(authStore, networkClient) {
            RealInboxRepository(
                sessionStore = authStore,
                networkClient = networkClient,
                logger = { message -> bridge.log("shared_activity $message") },
                warningLogger = { message -> bridge.log("shared_activity_warning $message") }
            )
        }
    val readReceiptRepository =
        remember(authStore, networkClient) {
            RealReadReceiptRepository(
                sessionStore = authStore,
                networkClient = networkClient,
                logger = { message -> bridge.log("shared_activity_read $message") },
                warningLogger = { message -> bridge.log("shared_activity_read_warning $message") }
            )
        }
    val conversationRepository =
        remember(authStore, networkClient, selectedServerStore, sharedStores) {
            RealConversationRepository(
                sessionStore = authStore,
                networkClient = networkClient,
                routeServerIdProvider = { selectedServerStore.selectedServerId.value },
                warningLogger = { message -> bridge.log("shared_activity_thread_warning $message") },
                onThreadUnfollowed = { serverId, threadId ->
                    sharedStores.followedTaskUnreadStore.markConversationUnfollowed(serverId.value, threadId)
                },
            )
        }
    val memberRepository =
        remember(authStore, networkClient) {
            RealMemberRepository(
                sessionStore = authStore,
                networkClient = networkClient,
                logger = { message -> bridge.log("shared_activity_member $message") },
                warningLogger = { message -> bridge.log("shared_activity_member_warning $message") }
            )
        }
    // task #399: DM-parent thread rows resolve their peer name through the
    // Home DM list; this repository feeds the activity store's hydrate.
    val channelRepository =
        remember(authStore, networkClient) {
            RealChannelRepository(
                sessionStore = authStore,
                networkClient = networkClient,
                warningLogger = { message -> bridge.log("shared_activity_channel_warning $message") }
            )
        }
    val replyThreadPrewarmDataSource =
        remember(
            authStore,
            selectedServerStore,
            networkClient,
            conversationRepository,
            sharedStores.threadMessageStore,
            sharedStores.threadPayloadStore,
            sharedStores.threadPendingSendJournal,
            sharedStores.apiEnvironmentStore
        ) {
            SharedThreadDataSource(
                networkApi = NetworkRaftThreadApi(networkClient),
                sessionStore = authStore,
                pendingSendJournal = sharedStores.threadPendingSendJournal,
                selectedServerStore = selectedServerStore,
                conversationRepository = conversationRepository,
                messageStore = sharedStores.threadMessageStore,
                cacheEnvironmentIdProvider = {
                    sharedStores.apiEnvironmentStore.current().apiBaseUrl
                },
                apiEnvironmentIdProvider = {
                    sharedStores.apiEnvironmentStore.current().apiBaseUrl
                },
                replyCacheIdentityAuthority = {
                    sharedStores.captureThreadReplyCacheIdentity(storeScope)
                },
                replyCacheIdentityTransitionWaiter = { transitionAnchor ->
                    sharedStores.awaitThreadReplyCacheIdentityTransition(storeScope, transitionAnchor)
                },
                payloadStore = sharedStores.threadPayloadStore,
                durableLastKnownReader = sharedStores.threadDurableLastKnownReader,
                enteredScopeSnapshotLoader = sharedStores.threadEnteredScopeSnapshotLoader,
                durablePageExtender = sharedStores.threadDurablePageExtender,
                threadPageSizeProvider = { serverId ->
                    sharedStores.serverFeatureFlags.snapshotFor(serverId).mobileThreadPageSize()
                },
                diagnosticsLogger = { message -> bridge.log("shared_activity_thread_prewarm $message") },
                isUnifiedMessageStoreEnabled = sharedStores::isUnifiedMessageStoreEnabled,
                isThreadOpenGapHoldEnabled = sharedStores::isThreadOpenGapHoldEnabled,
                isThreadMergeSyncCoreEnabled = sharedStores::isThreadMergeSyncCoreEnabled,
                isThreadRepliesSyncCoreEnabled = sharedStores::isThreadRepliesSyncCoreEnabled,
                isDurableReadBlockedByReLoginReconcile = sharedStores::isDurableReadBlockedByReLoginReconcile,
                onIngestChannelSummaries = sharedStores::ingestChannelSummaryPreviewsAsync,
                onReplyThreadMaterialized = sharedStores::clearStaleThreadPreviewsOnMaterializedIdAsync,
            )
        }
    // task #436: this call site left the store's diagnostics logger at its no-op
    // default, so the activity feed's load lifecycle was unobservable in shipped
    // builds.
    //
    // The store is shared: SettingsHomePage resolves the same instance for the
    // same shellInstanceId, and updateRuntimeIntegrations overwrites on non-null
    // (last write wins). Injecting a second identity here would silently replace
    // the one already established there and would not be restored when this page
    // closes. Both call sites therefore go through one factory, and it keeps the
    // identity SettingsHomePage already ships so existing consumers see no change.
    val activityDiagnosticsLogger = remember { sharedActivityStoreDiagnosticsLogger() }
    val activityStore =
        remember(
            storeScope,
            authStore,
            repository,
            readReceiptRepository,
            conversationRepository,
            memberRepository,
            channelRepository,
            replyThreadPrewarmDataSource
        ) {
            sharedStores.getOrCreateHomeActivityStore(
                scope = storeScope,
                inboxRepository = repository,
                readReceiptRepository = readReceiptRepository,
                conversationRepository = conversationRepository,
                memberRepository = memberRepository,
                channelRepository = channelRepository,
                prewarmReplyThread = replyThreadPrewarmDataSource::prewarmReplyThread,
                replyThreadContentCached = replyThreadPrewarmDataSource::hasCurrentReplyThreadContent,
                diagnosticsLogger = activityDiagnosticsLogger
            )
        }
    val panelInactiveFlow = remember { MutableStateFlow(!active) }
    val panelActiveFlow = remember { MutableStateFlow(active) }
    SideEffect {
        panelInactiveFlow.value = !active
        panelActiveFlow.value = active
    }
    val activityStateFlow =
        remember(activityStore) {
            activityStore.state.deferWhile(RaftScrollFrameSignal.homeScrolling, enabled = panelInactiveFlow)
        }
    val state by activityStateFlow.collectAsState(activityStore.state.value)
    val activitySummaryServerId =
        remember(state.ownerServerId, state.snapshot?.server?.id?.value) {
            ServerId(state.ownerServerId ?: state.snapshot?.server?.id?.value.orEmpty())
        }
    val activitySummaryFlow =
        remember(sharedStores.activityUnreadSummaryStore, activitySummaryServerId) {
            sharedStores.activityUnreadSummaryStore
                .projectionFlow(activitySummaryServerId)
                .deferWhile(RaftScrollFrameSignal.homeScrolling, enabled = panelInactiveFlow)
        }
    val activitySummary by activitySummaryFlow.collectAsState(
        sharedStores.activityUnreadSummaryStore.currentProjection(activitySummaryServerId)
    )
    val projectedState =
        remember(state, activitySummary) {
            projectActivityStateWithProcessSummary(state, activitySummary)
        }
    val safeOpenProjectedState =
        remember(projectedState) {
            projectActivityStateWithoutUnopenableInternalJointRows(projectedState)
        }
    val diagnosticOverrideRevision by
        ProcessDiagnosticFeatureFlagOverrides.registry
            .revisionFor(MOBILE_ACTIVITY_STABLE_ORDER_FEATURE_FLAG_KEY)
            .collectAsState()
    val stableOrderEnabledAtRouteEntry =
        remember(activityStore, state.ownerUserId, activitySummaryServerId, diagnosticOverrideRevision) {
            val serverEffective =
                sharedStores.serverFeatureFlags.isEnabled(
                    activitySummaryServerId,
                    MOBILE_ACTIVITY_STABLE_ORDER_FEATURE_FLAG_KEY
                )
            resolveActivityStableOrderEnabled(
                registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                serverEffective = serverEffective,
                environmentId = sharedStores.apiEnvironmentStore.current().apiBaseUrl,
                accountId = state.ownerUserId.orEmpty(),
                serverId = activitySummaryServerId.value,
            )
        }
    val sharedHomeStore = remember(sharedStores, storeScope) {
        sharedStores.sharedHomeStore(storeScope)
    }
    val scopedMembersStore = remember(sharedStores, storeScope) { sharedStores.serverMembersStore(storeScope) }
    // Selector over the Home content: only the pins, mutes and DM peers of this server reach the list.
    // Null while Home has not produced them yet (see nextActivityConversationListContext) so pinned-scope
    // baseline detection waits for real pins; the Activity list itself renders immediately on frame 0 from
    // state.snapshot and enriches mute/DM/channel-glyph decorations in place once Home arrives.
    val liveMembersFactsSource =
        remember(scopedMembersStore, activitySummaryServerId) {
            val serverId = activitySummaryServerId.value
            if (serverId.isBlank()) {
                Triple(emptyMap<String, String>(), emptyMap<String, String>(), emptyMap<String, build.raft.app.model.MemberProfile>()) to
                    flowOf(Triple(emptyMap(), emptyMap(), emptyMap()))
            } else {
                fun extractFacts(
                    membersState: build.raft.app.data.SharedServerMembersState,
                ): Triple<Map<String, String>, Map<String, String>, Map<String, build.raft.app.model.MemberProfile>> {
                    val names = LinkedHashMap<String, String>()
                    val avatars = LinkedHashMap<String, String>()
                    val byId = LinkedHashMap<String, build.raft.app.model.MemberProfile>()
                    membersState.entriesByServerId[serverId]?.members?.forEach { member ->
                        val id = member.id.value.trim()
                        if (id.isNotEmpty()) byId[id] = member
                        if (member.kind != build.raft.app.model.MemberKind.Agent) return@forEach
                        val name =
                            loungeAgentDisplayName(member.displayName)
                                ?: loungeAgentDisplayName(member.handle)
                        if (name != null) names[id] = name
                        val avatar = member.avatarWireValueForAvatarSlot()
                        if (!avatar.isNullOrBlank()) avatars[id] = avatar
                    }
                    return Triple(names, avatars, byId)
                }
                val initial = extractFacts(scopedMembersStore.state.value)
                val flow =
                    scopedMembersStore.state
                        .map(::extractFacts)
                        .distinctUntilChanged()
                        .deferWhile(RaftScrollFrameSignal.homeScrolling, enabled = panelInactiveFlow)
                initial to flow
            }
        }
    val liveMembersFacts by liveMembersFactsSource.second.collectAsState(liveMembersFactsSource.first)
    val liveAgentNames = liveMembersFacts.first
    val liveAgentAvatars = liveMembersFacts.second
    val liveMembersById = liveMembersFacts.third
    val knownLoungesByServer by RaftAgentLounges.lounges.collectAsState()
    val knownLoungesForServer = knownLoungesByServer[activitySummaryServerId.value]
    val conversationListContextSource =
        remember(sharedHomeStore, activitySummaryServerId) {
            val serverId = activitySummaryServerId.value
            if (serverId.isBlank()) {
                ActivityConversationListContext.Empty to flowOf(ActivityConversationListContext.Empty)
            } else if (sharedHomeStore == null) {
                val unavailable = nextActivityConversationListContext(null, null, serverId)
                unavailable to flowOf(unavailable)
            } else {
                val initial = nextActivityConversationListContext(null, sharedHomeStore.state.value.content, serverId)
                val base =
                    sharedHomeStore.state
                        .map { homeState -> homeState.content }
                        .distinctUntilChanged()
                        .runningFold(initial) { previous, content ->
                            nextActivityConversationListContext(previous, content, serverId)
                        }
                        .distinctUntilChanged()
                initial to base.deferWhile(RaftScrollFrameSignal.homeScrolling, enabled = panelInactiveFlow)
            }
        }
    val conversationListContext by
        conversationListContextSource.second.collectAsState(conversationListContextSource.first)
    val conversationListPending = conversationListContext == null
    val conversationListAgentStatusResolver =
        rememberRaftScopedAgentStatusResolver(scopedMembersStore, activitySummaryServerId.value)
    // Activity faces (senders, DM peers) load from this server's member directory, like Home DM rows.
    val activityAvatarServerId = activitySummaryServerId.value.takeIf { it.isNotBlank() }
    val activityMemberAvatarResolver =
        rememberRaftMemberAvatarResolver(
            serverId = activityAvatarServerId,
            serverMembersStore = scopedMembersStore,
        )
    val activityAvatarSource =
        remember(activityMemberAvatarResolver, activityAvatarServerId) {
            ActivityAvatarSource(
                memberAvatarResolver = activityMemberAvatarResolver,
                cacheServerId = activityAvatarServerId,
            )
        }
    // Web InboxContextMenu: a channel row's menu mutes or unmutes that channel's activity, read
    // from and written through the Home sidebar state of this server (the same intent as Home's
    // long-press).
    val activityMuteSource =
        remember(sharedHomeStore, activitySummaryServerId) {
            val serverId = activitySummaryServerId.value
            sharedHomeStore?.state
                ?.map { homeState -> homeState.content.activityMuteByChannelId(serverId) }
                ?.distinctUntilChanged()
                ?: flowOf(emptyMap())
        }
    val activityMuteByChannelId by activityMuteSource.collectAsState(emptyMap())
    val channelMute =
        remember(sharedHomeStore, activityMuteByChannelId) {
            sharedHomeStore?.let { store ->
                ActivityChannelMuteControl(activityMuteByChannelId) { channelId, muted ->
                    store.dispatch(SharedHomeIntent.SetChannelActivityMuted(channelId, muted))
                }
            }
        }
    val serverFlagRevision by sharedStores.serverFeatureFlags.snapshotRevision.collectAsState()
    val taskWaitingOnYouEnabled =
        remember(sharedStores, activitySummaryServerId, serverFlagRevision) {
            sharedStores.serverFeatureFlags.isTaskWaitingOnYouEnabled(activitySummaryServerId)
        }
    val toAnswerEnabled =
        remember(sharedStores, activitySummaryServerId, serverFlagRevision) {
            sharedStores.serverFeatureFlags.isToAnswerListEnabled(activitySummaryServerId)
        }
    val activityPinsOverrideRevision by
        ProcessDiagnosticFeatureFlagOverrides.registry
            .revisionFor(ACTIVITY_PINS_FEATURE_FLAG_KEY)
            .collectAsState()
    val activityPinsEnabled =
        remember(sharedStores, activitySummaryServerId, serverFlagRevision, activityPinsOverrideRevision) {
            sharedStores.serverFeatureFlags.isActivityPinsEnabled(activitySummaryServerId)
        }
    val activityPinsState by sharedStores.activityPinsStore.state.collectAsState()
    val pinsCollapsedRepository = remember { ActivityPinsCollapsedRepository(raftSharedPreferenceStore()) }
    var pinsCollapsed by remember(activitySummaryServerId) {
        mutableStateOf(pinsCollapsedRepository.read(activitySummaryServerId.value))
    }
    var pinsExpanded by remember(activitySummaryServerId) { mutableStateOf(false) }
    val pinsScope = rememberCoroutineScope()
    val pinsFullMessage = stringResource(Res.string.activity_pins_full, ACTIVITY_PINS_MAX)
    val pinFailedMessage = stringResource(Res.string.activity_pins_pin_failed)
    val unpinFailedMessage = stringResource(Res.string.activity_pins_unpin_failed)
    val pinMoveFailedMessage = stringResource(Res.string.activity_pins_move_failed)
    val pinnedToastMessage = stringResource(Res.string.activity_pins_pinned_toast)
    LaunchedEffect(sharedStores.activityPinsStore, activitySummaryServerId, activityPinsEnabled) {
        val serverId = activitySummaryServerId.value
        if (activityPinsEnabled && serverId.isNotBlank()) {
            sharedStores.activityPinsStore.ensureLoaded(serverId)
        } else {
            sharedStores.activityPinsStore.onFlagStateChanged(
                serverId = serverId.takeIf { it.isNotBlank() },
                enabled = false,
            )
        }
    }
    LaunchedEffect(activityPinsEnabled, safeOpenProjectedState.selectedFilter) {
        if (activityPinsEnabled && safeOpenProjectedState.selectedFilter == InboxFilter.Pinned) {
            activityStore.dispatch(SharedActivityIntent.SetFilter(InboxFilter.All))
        }
    }
    val activityReplyLineEnabled =
        rememberActivityReplyLineFlag(
            serverFeatureFlags = sharedStores.serverFeatureFlags,
            environmentId = sharedStores.apiEnvironmentStore.current().apiBaseUrl,
            accountId = state.ownerUserId.orEmpty(),
            serverId = activitySummaryServerId.value,
        )
    val activityArtifactTreeEnabled =
        rememberActivityArtifactTreeFlag(
            serverFeatureFlags = sharedStores.serverFeatureFlags,
            environmentId = sharedStores.apiEnvironmentStore.current().apiBaseUrl,
            accountId = state.ownerUserId.orEmpty(),
            serverId = activitySummaryServerId.value,
        )
    val filterPreferences = remember { ActivityFilterPreferenceRepository(raftSharedPreferenceStore()) }
    var toAnswerChosen by remember(activitySummaryServerId) {
        mutableStateOf(filterPreferences.readIsToAnswerChosen(activitySummaryServerId.value))
    }
    val toAnswerState by sharedStores.toAnswerStore.state.collectAsState()
    var toAnswerPullRefreshing by remember(activitySummaryServerId) { mutableStateOf(false) }
    val toAnswerScope = rememberCoroutineScope()
    val showingToAnswer =
        shownActivityFilterChoice(
            inboxFilter = safeOpenProjectedState.selectedFilter,
            toAnswerChosen = toAnswerChosen,
            toAnswerEnabled = toAnswerEnabled,
            activityPinsEnabled = activityPinsEnabled,
        ) == ActivityFilterChoice.ToAnswer
    LaunchedEffect(sharedStores.toAnswerStore, activitySummaryServerId, toAnswerEnabled) {
        val serverId = activitySummaryServerId.value
        if (toAnswerEnabled && serverId.isNotBlank()) {
            sharedStores.toAnswerStore.ensureLoaded(serverId)
        } else {
            sharedStores.toAnswerStore.onFlagStateChanged(
                serverId = serverId.takeIf { it.isNotBlank() },
                enabled = false,
            )
        }
    }
    // #proj-mobile:#500: store-owned outcome-tracked RaftFreshnessGate catches up "To answer"
    // silently (Background priority) on foreground return, socket reconnect, and network recovery.
    val toAnswerFreshnessToken = remember { Any() }
    LaunchedEffect(sharedStores.toAnswerStore, toAnswerFreshnessToken, activitySummaryServerId, toAnswerEnabled, active) {
        val serverId = activitySummaryServerId.value.takeIf { toAnswerEnabled && it.isNotBlank() }
        sharedStores.toAnswerStore.observeFreshness(
            token = toAnswerFreshnessToken,
            serverId = serverId,
            visible = active && toAnswerEnabled && serverId != null,
        )
    }
    DisposableEffect(sharedStores.toAnswerStore, toAnswerFreshnessToken) {
        onDispose {
            sharedStores.toAnswerStore.stopObservingFreshness(toAnswerFreshnessToken)
        }
    }
    val listedTaskIds =
        remember(safeOpenProjectedState.items) {
            safeOpenProjectedState.items.mapNotNullTo(mutableSetOf()) { it.taskConversation?.taskId }
        }
    val liveTasksByIdSource =
        remember(sharedStores.tasksDataStore, listedTaskIds) {
            if (listedTaskIds.isEmpty()) {
                emptyMap<TaskId, TaskSummary>() to flowOf(emptyMap<TaskId, TaskSummary>())
            } else {
                val initial = sharedStores.tasksDataStore.canonicalTasksSnapshot().filterKeys { it in listedTaskIds }
                val base =
                    sharedStores.tasksDataStore
                        .canonicalTasksFlow()
                        .map { tasks -> tasks.filterKeys { it in listedTaskIds } }
                        .distinctUntilChanged()
                initial to base.deferWhile(RaftScrollFrameSignal.homeScrolling, enabled = panelInactiveFlow)
            }
        }
    val liveTasksById by liveTasksByIdSource.second.collectAsState(liveTasksByIdSource.first)
    val toAnswerWaitingIndex =
        remember(
            toAnswerEnabled,
            activitySummaryServerId,
            toAnswerState.status,
            toAnswerState.serverId,
            toAnswerState.items,
            toAnswerState.ended,
        ) {
            if (!toAnswerEnabled) {
                ToAnswerWaitingIndex.Empty
            } else {
                toAnswerState.waitingIndexForServer(activitySummaryServerId.value)
            }
        }
    // t5/#419 A3: user-initiated opens resolve against the real conversation directory
    // (flow-based single source, #240) with the snapshot's real server id — the resolver is
    // the only exit; Pending is an explainable failure, never a guessed channel-shaped nav.
    val conversationDirectoryFlow =
        remember(sharedStores, state.snapshot?.server?.id) {
            val base =
                state.snapshot?.server?.id
                    ?.let { serverId -> sharedStores.conversationIdentityProvider(storeScope)?.observeServer(serverId) }
                    ?: flowOf(SharedConversationDirectoryState())
            base.deferWhile(RaftScrollFrameSignal.homeScrolling, enabled = panelInactiveFlow)
        }
    val conversationDirectory by conversationDirectoryFlow.collectAsState(SharedConversationDirectoryState())
    val activeServerPins =
        if (activityPinsEnabled && activityPinsState.serverId == activitySummaryServerId.value) {
            activityPinsState.pins
        } else {
            emptyList()
        }
    val activityConversationDirectory = remember(state.snapshot, state.dmPeerNames, activeServerPins) {
        val baseSnapshot = state.snapshot
        val supplemented =
            if (baseSnapshot != null && activeServerPins.isNotEmpty()) {
                val existingKeys = baseSnapshot.items.mapTo(HashSet(baseSnapshot.items.size)) { it.key }
                val extraPinItems = activeServerPins.mapNotNull { pin -> pin.item.takeIf { it.key !in existingKeys } }
                if (extraPinItems.isNotEmpty()) baseSnapshot.copy(items = baseSnapshot.items + extraPinItems) else baseSnapshot
            } else {
                baseSnapshot
            }
        supplemented?.toSharedConversationDirectoryState(dmPeerNames = state.dmPeerNames)
            ?: SharedConversationDirectoryState()
    }
    val openConversationDirectory = remember(activityConversationDirectory, conversationDirectory) {
        listOf(activityConversationDirectory, conversationDirectory).mergedSharedConversationDirectoryState()
    }
    val fallbackDirectoryDmPeers =
        remember(conversationDirectory, liveMembersById, activitySummaryServerId) {
            val serverId = activitySummaryServerId.value
            if (serverId.isBlank()) {
                emptyMap()
            } else {
                buildMap {
                    conversationDirectory.projectionsByCanonicalId.values.forEach { projection ->
                        if (projection.serverId.trim() != serverId) return@forEach
                        if (projection.conversationKind != build.raft.app.model.ConversationKind.DirectMessage) return@forEach
                        val channelId = projection.canonicalChannelId.trim().takeIf { it.isNotEmpty() } ?: return@forEach
                        val peerId = projection.peerIdentity?.memberId?.value?.trim()?.takeIf { it.isNotEmpty() }
                        val liveMember = peerId?.let { liveMembersById[it] }
                        val peerIsAgent =
                            liveMember?.kind == build.raft.app.model.MemberKind.Agent ||
                                projection.peerIdentity?.kind == build.raft.app.model.MemberKind.Agent
                        val avatar = liveMember?.avatarWireValueForAvatarSlot() ?: projection.avatarWireValue
                        val displayName =
                            liveMember?.displayName?.trim()?.takeIf { it.isNotEmpty() }
                                ?: projection.title.trim().takeIf { it.isNotEmpty() }
                        put(
                            channelId,
                            ActivityConversationDmPeer(
                                peerId = peerId,
                                peerIsAgent = peerIsAgent,
                                avatarWireValue = avatar,
                                displayName = displayName,
                                activityMuted = projection.activityNotificationPreference.activityMuted,
                            ),
                        )
                    }
                }
            }
        }
    val baseConversationListContext =
        remember(
            conversationListContext,
            knownLoungesForServer,
            liveAgentNames,
            liveAgentAvatars,
            fallbackDirectoryDmPeers,
        ) {
            (conversationListContext ?: ActivityConversationListContext.Empty)
                .withKnownLounges(knownLoungesForServer)
                .withLiveAgentNames(liveAgentNames)
                .withLiveAgentAvatars(liveAgentAvatars)
                .withFallbackDmPeers(fallbackDirectoryDmPeers)
        }
    val dmPeersByPeerId =
        remember(baseConversationListContext.dmPeersByChannelId) {
            buildActivityDmPeersByPeerId(baseConversationListContext.dmPeersByChannelId)
        }
    val effectiveLatestRepliesState =
        if (activityReplyLineEnabled) state.latestRepliesState else build.raft.app.data.ActivityLatestRepliesState()
    val conversationList =
        remember(
            baseConversationListContext,
            dmPeersByPeerId,
            conversationListAgentStatusResolver,
            liveTasksById,
            taskWaitingOnYouEnabled,
            toAnswerWaitingIndex,
            activityReplyLineEnabled,
            activityArtifactTreeEnabled,
            effectiveLatestRepliesState,
            state.ownerUserId,
        ) {
            ActivityConversationListPresentation(
                context =
                    baseConversationListContext.copy(
                        serverId = baseConversationListContext.serverId ?: activitySummaryServerId.value.takeIf { it.isNotBlank() },
                        currentMemberId = baseConversationListContext.currentMemberId ?: state.ownerUserId?.takeIf { it.isNotBlank() },
                        liveTasksById = liveTasksById,
                        taskWaitingEnabled = taskWaitingOnYouEnabled,
                        toAnswerWaitingIndex = toAnswerWaitingIndex,
                        activityReplyLineEnabled = activityReplyLineEnabled,
                        activityArtifactTreeEnabled = activityArtifactTreeEnabled,
                        latestRepliesState = effectiveLatestRepliesState,
                    ),
                agentStatusResolver = conversationListAgentStatusResolver,
                dmPeersByPeerId = dmPeersByPeerId,
            )
        }
    val activeDraftRecordsFlow =
        remember(sharedStores.composerDraftPersistSlice) {
            sharedStores.composerDraftPersistSlice.activeDraftRecordsState
                .deferWhile(RaftScrollFrameSignal.homeScrolling, enabled = panelInactiveFlow)
        }
    val activeDraftRecords by activeDraftRecordsFlow.collectAsState(
        sharedStores.composerDraftPersistSlice.activeDraftRecordsState.value
    )
    val draftProjection =
        remember(activeDraftRecords, openConversationDirectory) {
            activeDraftRecords.toSharedThreadComposerDraftProjection(openConversationDirectory)
        }
    val conversationNotReadyMessage = stringResource(Res.string.inbox_error_conversation_not_ready)
    val latestActive by rememberUpdatedState(active)
    LaunchedEffect(activityStore) {
        // task #436: the probe must run from a COMMITTED effect, not from a
        // remember calculation. Composition can be abandoned or retried, so a
        // composition-time side effect can emit for a page that never mounts and
        // never dispatches a load — which would make the control claim "mounted"
        // for a path that did not run. Emitted immediately before the initial
        // dispatch so probe-then-start is a fixed order.
        //
        // Positive evidence only: seeing it proves the channel delivered at this
        // level in this build. A missing line — this one or any other — means
        // "not observed": delivery crosses two bounded queues that drop silently,
        // so it never establishes that the load failed to start or to terminate.
        activityDiagnosticsLogger("store_load domain=activity phase=probe channel=live")
        activityStore.dispatch(SharedActivityIntent.LoadInitial)
    }
    LaunchedEffect(sharedStores.activityUnreadSummaryStore, activitySummaryServerId) {
        if (activitySummaryServerId.value.isNotBlank()) {
            sharedStores.activityUnreadSummaryStore.ensure(
                activitySummaryServerId,
                reason = "activity_route_attach"
            )
        }
    }
    LaunchedEffect(sharedHomeStore, state.snapshot, state.dmPeerNames) {
        val snapshot = state.snapshot ?: return@LaunchedEffect
        if (!latestActive) {
            RaftScrollFrameSignal.awaitHomeScrollSettled(cancelWhen = panelActiveFlow)
        }
        sharedHomeStore?.supplementConversationIdentity(snapshot, dmPeerNames = state.dmPeerNames)
    }
    // Task #60: the app-shell Activity tab stays composed (keep-alive) while another tab is
    // selected, and it still receives every shell pageDidAppear tick. Refreshing then cost a
    // Foreground-lane inbox load plus a full Activity/Home identity republish on every return
    // from background for a list nobody sees; the `active` edge below refreshes it on entry.
    // botiverse/slock #11792: the row's Mark as Unread found nothing to mark; say why.
    val markUnreadNothingMessage by rememberUpdatedState(stringResource(Res.string.home_action_mark_unread_nothing))
    LaunchedEffect(activityStore) {
        activityStore.readToggleNotices.collect { notice ->
            when (notice) {
                RaftReadToggleNotice.MarkUnreadNothing -> bridge.toast(markUnreadNothingMessage)
            }
        }
    }
    val latestToAnswerEnabled by rememberUpdatedState(toAnswerEnabled)
    val latestActivityServerId by rememberUpdatedState(activitySummaryServerId.value)
    LaunchedEffect(routeVisibleTick) {
        if (activityPageDidAppearShouldRefresh(routeVisibleTick, active = latestActive)) {
            activityStore.dispatch(SharedActivityIntent.Refresh)
            if (latestToAnswerEnabled && latestActivityServerId.isNotBlank()) {
                sharedStores.toAnswerStore.load(latestActivityServerId, surfaceUpdating = true)
            }
        }
    }
    if (refreshOnAppLifecycleResume) {
        val realtimeEvents = remember(sharedStores) { RaftRealtimeEvents(sharedStores.eventBus) }
        DisposableEffect(realtimeEvents, activityStore) {
            val subscription =
                realtimeEvents.addListener { data ->
                    if (
                        activityAppLifecycleResumeShouldRefresh(
                            action = data.optString(RaftRealtimeNotifyContract.KeyAction),
                            lifecycleEvent = data.optString(RaftRealtimeNotifyContract.KeyLifecycleEvent)
                        )
                    ) {
                        bridge.log("shared_activity_app_lifecycle_resume_refresh")
                        activityStore.dispatch(SharedActivityIntent.Refresh)
                        if (latestToAnswerEnabled && latestActivityServerId.isNotBlank()) {
                            sharedStores.toAnswerStore.load(latestActivityServerId, surfaceUpdating = true)
                        }
                    }
                }
            onDispose { realtimeEvents.removeListener(subscription) }
        }
    }
    // Every entry into the kept-alive Activity tab (tab switch, rail, return from a pushed page)
    // refreshes once; nothing fires while another tab is shown. The shell's SetSelectedTab and
    // the pageDidAppear tick may dispatch in the same frame: the store joins those into one load
    // (ActivityRefreshCoalesceWindowMillis) and supersedes a stale one instead of swallowing it.
    ActivitySurfaceVisitEffects(activityStore, active = active, visitActive = visitActive) {
        bridge.log("shared_activity_entry_refresh source=active_edge")
        if (latestToAnswerEnabled && latestActivityServerId.isNotBlank()) {
            sharedStores.toAnswerStore.load(latestActivityServerId, surfaceUpdating = true)
        }
    }
    val lastOpenedStore = remember { ActivityLastOpenedStore(raftSharedPreferenceStore()) }
    val latestToAnswerServerId by rememberUpdatedState(
        activitySummaryServerId.value.ifBlank { state.snapshot?.server?.id?.value.orEmpty() }
    )
    val latestToAnswerConversationDirectory by rememberUpdatedState(openConversationDirectory)
    val latestToAnswerDetailSelection by rememberUpdatedState(externalSelectedThreadId to externalSelectedArtifactId)
    val latestToAnswerOnOpenMessage by rememberUpdatedState(onOpenMessage)
    val latestToAnswerNotReadyMessage by rememberUpdatedState(conversationNotReadyMessage)
    val toAnswerOpenCoordinator =
        remember(toAnswerScope, networkClient, sharedStores.toAnswerStore, bridge) {
            ToAnswerOpenCoordinator(
                scope = toAnswerScope,
                currentServerId = { latestToAnswerServerId },
                currentConversationDirectory = { latestToAnswerConversationDirectory },
                currentDetailSelection = { latestToAnswerDetailSelection },
                loadChannelPlace = { serverId, channelId ->
                    networkClient.fetchToAnswerChannelPlace(serverId, channelId)
                },
                onResolved = { item, serverId, request ->
                    request.adaptiveDetailThreadId()?.let { openedThreadId ->
                        sharedStores.toAnswerStore.setOpened(serverId, item.messageId, openedThreadId)
                    }
                    latestToAnswerOnOpenMessage(request)
                },
                onPending = { item, reason ->
                    bridge.logWarn(
                        "to_answer_open_request_pending reason=$reason " +
                            "messageId=${item.messageId} conversationType=${item.conversation.type}"
                    )
                    bridge.toast(latestToAnswerNotReadyMessage)
                },
                diagnosticsLogger = bridge::log,
            )
        }
    LaunchedEffect(activitySummaryServerId, toAnswerOpenCoordinator) {
        toAnswerOpenCoordinator.cancelPending()
    }
    DisposableEffect(toAnswerOpenCoordinator) {
        onDispose { toAnswerOpenCoordinator.cancelPending() }
    }
    // Every open (a picked row, or the reopen on arrival below) is the one to reopen next time.
    val openActivityItemWithMode: (InboxItem, Boolean) -> Unit = { item, automatic ->
        toAnswerOpenCoordinator.cancelPending()
        sharedStores.toAnswerStore.clearOpened()
        // Every opened row (also the one the wide layout shows beside the list) joins the rows
        // retained for this visit: read in Unread, it stays listed until the user moves on.
        activityStore.dispatch(SharedActivityIntent.RowOpened(item, automatic = automatic))
        lastOpenedStore.write(activitySummaryServerId.value, item.key)
        state.snapshot?.let { snapshot ->
            sharedHomeStore?.supplementConversationIdentity(snapshot, dmPeerNames = state.dmPeerNames)
        }
        when (
            val resolution =
                item.toHomeMessageOpenRequest(
                    serverId = state.snapshot?.server?.id?.value.orEmpty(),
                    conversationDirectory = openConversationDirectory,
                    diagnosticsLogger = bridge::log
                )
        ) {
            is ConversationOpenResolution.Resolved -> onOpenMessage(resolution.request)
            is ConversationOpenResolution.Pending -> {
                bridge.logWarn(
                    "activity_open_request_pending reason=${resolution.reason} " +
                        "itemKey=${item.key} kind=${item.kind.name}"
                )
                bridge.toast(conversationNotReadyMessage)
            }
        }
    }
    val openActivityItem: (InboxItem) -> Unit = { item -> openActivityItemWithMode(item, false) }
    val latestPinsFullMessage by rememberUpdatedState(pinsFullMessage)
    val latestPinFailedMessage by rememberUpdatedState(pinFailedMessage)
    val latestUnpinFailedMessage by rememberUpdatedState(unpinFailedMessage)
    val latestPinMoveFailedMessage by rememberUpdatedState(pinMoveFailedMessage)
    val latestPinnedToastMessage by rememberUpdatedState(pinnedToastMessage)
    val activityPinsUiState =
        if (activityPinsEnabled) {
            val serverId = activitySummaryServerId.value
            ActivityPinsUiState(
                enabled = true,
                pins = activeServerPins,
                collapsed = pinsCollapsed,
                expanded = pinsExpanded,
                onCollapsedChange = { nextCollapsed ->
                    pinsCollapsed = nextCollapsed
                    pinsExpanded = false
                    pinsCollapsedRepository.write(serverId, nextCollapsed)
                },
                onExpandedChange = { nextExpanded ->
                    pinsCollapsed = false
                    pinsExpanded = nextExpanded
                },
                onTogglePin = { item, pinned, outOfView ->
                    if (serverId.isNotBlank()) {
                        pinsScope.launch {
                            if (pinned) {
                                if (!sharedStores.activityPinsStore.unpinRow(serverId, item)) {
                                    bridge.toast(latestUnpinFailedMessage)
                                }
                            } else {
                                when (sharedStores.activityPinsStore.pinRow(serverId, item)) {
                                    PinActivityOutcome.Full -> bridge.toast(latestPinsFullMessage)
                                    PinActivityOutcome.Failed -> bridge.toast(latestPinFailedMessage)
                                    PinActivityOutcome.Pinned ->
                                        if (outOfView) bridge.toast(latestPinnedToastMessage)
                                }
                            }
                        }
                    }
                },
                onReorder = { orderedKeys ->
                    if (serverId.isNotBlank()) {
                        pinsScope.launch {
                            if (!sharedStores.activityPinsStore.reorder(serverId, orderedKeys)) {
                                bridge.toast(latestPinMoveFailedMessage)
                            }
                        }
                    }
                },
                onUnpinPlaceholder = { item ->
                    if (serverId.isNotBlank()) {
                        pinsScope.launch {
                            if (sharedStores.activityPinsStore.unpinPlaceholder(serverId, item) == false) {
                                bridge.toast(latestUnpinFailedMessage)
                            }
                        }
                    }
                },
                onCaptureObjectPinForUndo = { item ->
                    sharedStores.activityPinsStore.rememberPinForUndo(serverId, item)
                },
                onOpenPlaceholder = { pin ->
                    openActivityItemWithMode(pin.item, false)
                },
            )
        } else {
            ActivityPinsUiState.Disabled
        }
    val openToAnswerItem: (ToAnswerItem) -> Unit = { item ->
        toAnswerOpenCoordinator.open(item)
    }
    val toAnswerActionsApi =
        remember(networkClient) {
            RaftIntegrationsActionsPushApiClient(RaftIntegrationsActionsPushNetworkApi(networkClient))
        }
    val closingToAnswer = remember(activitySummaryServerId) { ToAnswerClosingState() }
    val closingToAnswerIds = closingToAnswer.ids
    val copyLinkCopiedMessage = stringResource(Res.string.artifacts_menu_link_copied)
    val copyLinkFailedMessage = stringResource(Res.string.thread_error_copy_link)
    val closeCardFailedMessage = stringResource(Res.string.thread_action_card_execute_failed)
    val copyToAnswerLink: (ToAnswerItem) -> Unit = { item ->
        val webBaseUrl = sharedStores.apiEnvironmentStore.current().webUrl
        val snapshotSlug = state.snapshot?.server?.slug?.takeIf { it.isNotBlank() }
        fun copyWithSlug(slug: String?) {
            val permalink = toAnswerMessagePermalink(slug, item, webBaseUrl)
            if (permalink != null) {
                bridge.copyToPasteboard(permalink)
                bridge.toast(copyLinkCopiedMessage)
            } else {
                bridge.toast(copyLinkFailedMessage)
            }
        }
        if (snapshotSlug != null) {
            copyWithSlug(snapshotSlug)
        } else {
            toAnswerScope.launch {
                copyWithSlug(authStore.readSession()?.currentServerSlug())
            }
        }
    }
    val closeToAnswerCard: (ToAnswerItem) -> Unit = { item ->
        val messageId = item.messageId
        val originServerId = activitySummaryServerId.value.takeIf { it.isNotBlank() }
        if (messageId !in sharedStores.toAnswerStore.state.value.ended && closingToAnswer.tryStart(messageId)) {
            sharedStores.threadSendScope.launch {
                var handedToStoreEnded = false
                try {
                    handedToStoreEnded =
                        closeToAnswerCardAndRecover(
                            item = item,
                            originServerId = originServerId,
                            currentServerId = {
                                (activityStore.state.value.ownerServerId
                                    ?: activityStore.state.value.snapshot?.server?.id?.value)
                                    ?.takeIf { it.isNotBlank() }
                                    ?: latestActivityServerId.takeIf { it.isNotBlank() }
                            },
                            readStoreState = { sharedStores.toAnswerStore.state.value },
                            closeCard = { id, serverOverride ->
                                toAnswerActionsApi.closeQuestionActionCard(id, serverIdOverride = serverOverride)
                            },
                            rereadCard = { id, channelId, serverOverride ->
                                toAnswerActionsApi.rereadActionCard(
                                    messageId = id,
                                    channelId = channelId,
                                    serverIdOverride = serverOverride,
                                )
                            },
                            endRow = { id, ended -> sharedStores.toAnswerStore.endRow(id, ended) },
                            showToast = { message -> bridge.toast(message) },
                            closeCardFailedMessage = closeCardFailedMessage,
                        )
                } finally {
                    if (!handedToStoreEnded) {
                        closingToAnswer.remove(messageId)
                    }
                }
            }
        }
    }
    val activeServerToAnswerState =
        if (toAnswerEnabled && toAnswerState.serverId == activitySummaryServerId.value) {
            toAnswerState
        } else {
            SharedToAnswerState()
        }
    LaunchedEffect(closingToAnswer, activeServerToAnswerState.ended, activeServerToAnswerState.items) {
        closingToAnswer.reconcile(activeServerToAnswerState)
    }
    val toAnswerUiState =
        if (toAnswerEnabled) {
            val serverId = activitySummaryServerId.value
            ActivityToAnswerUiState(
                enabled = true,
                selected = showingToAnswer,
                state = activeServerToAnswerState,
                pullRefreshing = toAnswerPullRefreshing,
                closingMessageIds = closingToAnswerIds,
                onSelect = {
                    if (activityStore.state.value.selectedFilter != InboxFilter.All) {
                        activityStore.dispatch(SharedActivityIntent.SetFilter(InboxFilter.All))
                    }
                    toAnswerChosen = true
                    filterPreferences.writeChoice(serverId, ActivityFilterChoice.ToAnswer)
                    if (serverId.isNotBlank() && sharedStores.toAnswerStore.state.value.status == ToAnswerStatus.Idle) {
                        sharedStores.toAnswerStore.load(serverId)
                    }
                },
                onRetry = {
                    if (serverId.isNotBlank()) {
                        sharedStores.toAnswerStore.load(serverId)
                    }
                },
                onPullRefresh = {
                    if (serverId.isNotBlank() && !toAnswerPullRefreshing) {
                        toAnswerPullRefreshing = true
                        toAnswerScope.launch {
                            try {
                                sharedStores.toAnswerStore.loadNow(serverId)
                            } finally {
                                toAnswerPullRefreshing = false
                            }
                        }
                    }
                },
                onSilentRefresh = {
                    if (serverId.isNotBlank()) {
                        sharedStores.toAnswerStore.requestSilentPull(serverId)
                    }
                },
                onOpenItem = openToAnswerItem,
                onCopyLink = copyToAnswerLink,
                onCloseCard = closeToAnswerCard,
            )
        } else {
            ActivityToAnswerUiState.Disabled
        }
    // Wide layout (the list-detail host owns the selection): once per visit, after the list loads,
    // reopen the conversation opened last time on this server when it is still listed and nothing
    // Activity opened is open beside the list (ActivityArrivalReopen.kt; another tab's conversation
    // left in the shared slot does not count, [externalSelectionOpenedHere]). Not a pick: no
    // MarkRead, no prewarm.
    // The visit is the host's when it holds them ([arrivalVisits]): the wide list leaves composition
    // while collapsed beside an open conversation, and a visit remembered here would start afresh
    // when Back brings the list back, reopening what Back just closed (mobile #193).
    val visit =
        remember(arrivalVisits, activitySummaryServerId) {
            arrivalVisits?.of(activitySummaryServerId.value) ?: ActivityArrivalVisit()
        }
    val arrivalItems = safeOpenProjectedState.snapshot?.items
    val arrivalLoaded = state.loaded && arrivalItems != null && !conversationListPending && !showingToAnswer
    ActivityArrivalReopenEffect(visit = visit, active = active, loaded = arrivalLoaded) {
        val item =
            activityArrivalReopenTarget(
                wide = externalSelectionOwned,
                somethingOpen =
                    (externalSelectedThreadId != null && externalSelectionOpenedHere != false) ||
                        !externalSelectedArtifactId.isNullOrBlank(),
                items = arrivalItems.orEmpty(),
                lastOpenedKey = lastOpenedStore.read(activitySummaryServerId.value),
                liveItems = activityStore.state.value.snapshot?.items,
            ) ?: return@ActivityArrivalReopenEffect
        bridge.log("shared_activity_arrival_reopen kind=${item.kind.name} unread=${item.unreadCount}")
        openActivityItemWithMode(item, true)
    }
    // web: pinning or unpinning while Pinned is shown reloads it (the server resolves the pins).
    val pinnedScopeReloadEdge = remember(activitySummaryServerId) { ActivityPinnedScopeReloadEdge() }
    val latestSelectedFilter by rememberUpdatedState(state.selectedFilter)
    val sidebarPins = conversationListContext?.pinnedRefs
    LaunchedEffect(pinnedScopeReloadEdge, sidebarPins) {
        if (pinnedScopeReloadEdge.onPins(sidebarPins, latestSelectedFilter)) {
            bridge.log("shared_activity_pinned_scope_reload reason=pins_changed")
            activityStore.dispatch(SharedActivityIntent.Refresh)
        }
    }
    // web: Saved lists the threads followed through a save, so a save or unsave the server accepted
    // while Saved is shown reloads it (web savedStore `writeRevision`).
    val savedScopeReloadEdge = remember(activitySummaryServerId) { ActivitySavedScopeReloadEdge() }
    val savedWriteRevision by sharedStores.homeSavedStateCache.writeRevision.collectAsState()
    LaunchedEffect(savedScopeReloadEdge, savedWriteRevision) {
        if (savedScopeReloadEdge.onSavedWrite(savedWriteRevision, latestSelectedFilter)) {
            bridge.log("shared_activity_saved_scope_reload reason=saved_changed")
            activityStore.dispatch(SharedActivityIntent.Refresh)
        }
    }
    // botiverse/slock #11273: a DM row with an App Bot shows the Bot badge after the name.
    val activityAppBotResolver =
        rememberRaftMemberAppBotResolver(scopedMembersStore, activitySummaryServerId.value)
    CompositionLocalProvider(
        LocalActivityAvatarSource provides activityAvatarSource,
        LocalRaftMemberAppBotResolver provides activityAppBotResolver,
        // An Artifact row opens the in-app viewer from the Activity tab's child page, whose own
        // page data has no shell scope (RaftArtifactViewerPage.kt).
        LocalRaftArtifactOpenStoreScope provides storeScope,
    ) {
    SharedActivityPanelContent(
        state = safeOpenProjectedState,
        onOpenItem = openActivityItem,
        onOpenArtifact = onOpenArtifact,
        onArtifactRowOpened = { item ->
            toAnswerOpenCoordinator.cancelPending()
            sharedStores.toAnswerStore.clearOpened()
            activityStore.dispatch(SharedActivityIntent.RowOpened(item))
            lastOpenedStore.write(activitySummaryServerId.value, item.key)
        },
        onClose = onClose,
        onIntent = { intent ->
            if (intent is SharedActivityIntent.SetFilter) {
                toAnswerChosen = false
                filterPreferences.writeChoice(activitySummaryServerId.value, ActivityFilterChoice.Inbox(intent.filter))
            }
            activityStore.dispatch(intent)
        },
        bottomContentPadding = bottomContentPadding,
        topSafeAreaPadding = shellScope.topInset(includeTopSafeArea),
        timeContext = timeContext,
        draftProjection = draftProjection,
        stableOrderEnabled = stableOrderEnabledAtRouteEntry,
        stableOrderDecisionRevision = diagnosticOverrideRevision,
        presentationStore = activityStore.presentationStore,
        foregroundEpoch = activitySummary.lastForegroundEpoch,
        active = active,
        prewarmActive = active,
        externalSelectedThreadId = externalSelectedThreadId,
        externalSelectedArtifactId = externalSelectedArtifactId,
        externalSelectionOwned = externalSelectionOwned,
        mainTab = mainTab,
        conversationList = conversationList,
        channelMute = channelMute,
        conversationListPending = conversationListPending,
        scrollToTopRequest = scrollToTopRequest,
        toAnswerUiState = toAnswerUiState,
        activityPinsUiState = activityPinsUiState,
        modifier = modifier
    )
    }
}

internal fun resolveActivityStableOrderEnabled(
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverEffective: Boolean,
    environmentId: String,
    accountId: String,
    serverId: String,
): Boolean =
    registry.decide(
        key = MOBILE_ACTIVITY_STABLE_ORDER_FEATURE_FLAG_KEY,
        serverEffective = serverEffective,
        scope =
            DiagnosticFeatureFlagScope(
                environmentId = environmentId.trim().trimEnd('/'),
                accountId = accountId,
                serverId = serverId,
            ),
    ).finalEffective

internal fun sharedInboxShouldPrewarmArtifactViewer(active: Boolean, items: List<InboxItem>): Boolean =
    active && items.any { it.kind == InboxItemKind.Object }

/**
 * Resolves the Activity row key highlighted by the wide split detail host: an open Artifact matches
 * its object row by canonical id (`object:artifact:<id>`), otherwise an open conversation matches
 * its row by `threadId`.
 */
internal fun activityExternalSelectedItemKey(
    items: List<InboxItem>,
    externalSelectedThreadId: String?,
    externalSelectedArtifactId: String? = null,
    artifactHomeEntries: List<ActivityGroupedEntry.ArtifactHome> = emptyList(),
): String? {
    val artifactId = externalSelectedArtifactId?.trim()?.takeIf { it.isNotEmpty() }
    if (artifactId != null) {
        val canonical = build.raft.app.data.artifactCanonicalId(artifactId)
        return items.firstOrNull { item ->
            item.kind == InboxItemKind.Object &&
                item.activityObject?.objectId?.let { build.raft.app.data.artifactCanonicalId(it) } == canonical
        }?.key
    }
    val threadId = externalSelectedThreadId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    items.firstOrNull { item ->
        item.kind != InboxItemKind.Object &&
            ((item.isTaskConversation && item.threadChannelId?.value == threadId) ||
                item.toConversationSummary().threadId.value == threadId)
    }?.let { return it.key }
    val matchingHome = artifactHomeEntries.firstOrNull { it.home.channelId == threadId } ?: return null
    return if (matchingHome.home.kind == "dm") "dm:${matchingHome.home.channelId}" else "channel:${matchingHome.home.channelId}"
}

internal fun activityPageDidAppearShouldRefresh(routeVisibleTick: Int, active: Boolean = true): Boolean =
    routeVisibleTick > 0 && active

/**
 * The Activity panel's inactive -> active edge. The first composition is not an entry (its
 * mount-time LoadInitial loads), so a panel composed while active does not refresh twice, and one
 * composed hidden (kept alive, prewarmed, rebuilt by a server switch) refreshes on its first
 * entry. Plain state, not snapshot state: the edge is read and written only by the effect.
 */
internal class ActivityTabEntryRefreshEdge(initiallyActive: Boolean) {
    private var wasActive = initiallyActive

    /** Records [active]: [ActivityTabActiveEdge.Entered] exactly on inactive -> active. */
    fun onActiveChanged(active: Boolean): ActivityTabActiveEdge {
        val edge =
            when {
                active && !wasActive -> ActivityTabActiveEdge.Entered
                !active && wasActive -> ActivityTabActiveEdge.Left
                else -> ActivityTabActiveEdge.None
            }
        wasActive = active
        return edge
    }
}

internal enum class ActivityTabActiveEdge { Entered, Left, None }

/**
 * What the panel tells the store when it leaves sight (mobile #499, web `activityVisit`): covered by a
 * page while the visit goes on ([visitActive], e.g. the phone's conversation a row opened) keeps the
 * rows read in Unread; leaving the tab or route ends the visit and lets them go.
 */
internal fun activitySurfaceLeftIntent(visitActive: Boolean): SharedActivityIntent =
    if (visitActive) SharedActivityIntent.SurfaceCovered else SharedActivityIntent.SurfaceHidden

/**
 * The Activity panel's shown / hidden edges, told to [activityStore]. Every entry into the kept-alive
 * Activity tab (tab switch, rail, return from a pushed page) refreshes once, then runs [onEntered];
 * nothing fires while another tab is shown. The shell's SetSelectedTab and the pageDidAppear tick may
 * dispatch in the same frame: the store joins those into one load (ActivityRefreshCoalesceWindowMillis)
 * and supersedes a stale one instead of swallowing it. Leaving sight while [visitActive] (a page
 * pushed over the tab) keeps the rows read this visit; the visit ends when [visitActive] turns false
 * (mobile #499, web `activityVisit`).
 */
@Composable
internal fun ActivitySurfaceVisitEffects(
    activityStore: SharedActivityStore,
    active: Boolean,
    visitActive: Boolean,
    onEntered: () -> Unit = {},
) {
    val entryRefreshEdge = remember { ActivityTabEntryRefreshEdge(initiallyActive = active) }
    val visitEndEdge = remember { ActivityVisitEndEdge() }
    val latestVisitActive by rememberUpdatedState(visitActive)
    val latestOnEntered by rememberUpdatedState(onEntered)
    // `inbox_row_position_v1`: the store's shown state comes from here (the mount and every edge),
    // not from the loads the panel asks for (its mount-time LoadInitial runs while composed hidden).
    LaunchedEffect(activityStore, active) {
        activityStore.dispatch(SharedActivityIntent.SurfaceActive(active))
    }
    LaunchedEffect(active) {
        when (entryRefreshEdge.onActiveChanged(active)) {
            ActivityTabActiveEdge.Entered -> {
                visitEndEdge.onEntered()
                activityStore.dispatch(SharedActivityIntent.Refresh)
                latestOnEntered()
            }
            ActivityTabActiveEdge.Left -> activityStore.dispatch(visitEndEdge.onLeft(latestVisitActive))
            ActivityTabActiveEdge.None -> Unit
        }
    }
    LaunchedEffect(activityStore, visitActive) {
        if (visitEndEdge.onVisitActiveChanged(visitActive)) activityStore.dispatch(SharedActivityIntent.SurfaceHidden)
    }
}

/**
 * The end of a visit the list was covered in: when [onLeft] covered it (a page over the tab) and
 * `visitActive` then turns false (another tab), [onVisitActiveChanged] is true once, so the store
 * hears [SharedActivityIntent.SurfaceHidden]. Leaving the tab straight away already sent it.
 */
internal class ActivityVisitEndEdge {
    private var covered = false

    /** The list left sight: what to tell the store ([activitySurfaceLeftIntent]). */
    fun onLeft(visitActive: Boolean): SharedActivityIntent {
        covered = visitActive
        return activitySurfaceLeftIntent(visitActive)
    }

    /** The list is shown again: no longer covered. */
    fun onEntered() {
        covered = false
    }

    fun onVisitActiveChanged(visitActive: Boolean): Boolean {
        if (visitActive || !covered) return false
        covered = false
        return true
    }
}

/**
 * task #383: app-foreground resume arrives as the app-scope appLifecycle
 * broadcast ("resume" on Android, "show" on iOS) rather than as a Kuikly
 * pageDidAppear, so secondary-route surfaces match on those two wire values.
 */
internal fun activityAppLifecycleResumeShouldRefresh(action: String, lifecycleEvent: String): Boolean =
    action == RaftRealtimeNotifyContract.ActionAppLifecycle &&
        (
            lifecycleEvent == RaftRealtimeNotifyContract.LifecycleVisibleResume ||
                lifecycleEvent == RaftRealtimeNotifyContract.LifecycleVisibleShow
            )

internal data class ActivityRefreshPresentation(
    val headerRefreshing: Boolean,
    val pullRefreshing: Boolean
)

/**
 * Single diagnostics identity for the shared activity store (task #436).
 *
 * `SharedInboxPanel` and `SettingsHomePage` resolve the same store instance for
 * the same shellInstanceId, and `updateRuntimeIntegrations` overwrites the
 * logger on non-null. Two identities would mean whichever composed last wins,
 * with no restore on close. Every call site must use this factory.
 *
 * The tag/prefix are the ones `SettingsHomePage` already shipped, so wiring the
 * previously-unlogged call site does not change what existing consumers grep.
 */
private val activityPullDiagnosticsLogger: (String) -> Unit by lazy { sharedActivityStoreDiagnosticsLogger() }

/**
 * Hands f6c3f3a6: a pull released past the threshold that started no refresh is logged with its
 * reason (see RaftPullToRefreshController.onPullIgnored); before, such a pull left no line at all.
 */
internal fun logActivityPullIgnored(reason: String) {
    activityPullDiagnosticsLogger("store_load domain=activity phase=pull_ignored reason=$reason source=pull_indicator")
}

internal fun sharedActivityStoreDiagnosticsLogger(): (String) -> Unit {
    val delegate = raftLogger("SlockHomeActivity", "shared_home_activity")
    return { message -> delegate(stampSharedActivityDiagnosticsSequence(message)) }
}

/**
 * Stamping is separated from delivery so the uniqueness contract can be tested
 * deterministically. Exercised through the logger it cannot be: a full queue
 * drops lines, so a duplicated number could be hidden by one of the pair being
 * dropped and the test would pass on a broken counter.
 */
internal fun stampSharedActivityDiagnosticsSequence(message: String): String =
    "seq=${sharedActivityDiagnosticsSequence.incrementAndGet()} $message"

/**
 * Allocation-order sequence stamped on every line this logger emits (task #436).
 *
 * Without it these diagnostics can only *falsify* a stuck load, never confirm
 * one: delivery crosses two bounded queues, so a missing terminal line has two
 * explanations — never emitted, or emitted and dropped — and the reader cannot
 * separate them. That leaves the instrument unable to answer the question it
 * was built for.
 *
 * READ THE SET, NOT THE ARRIVAL ORDER. The number is allocated here, *before*
 * the queues, which is what makes a drop visible at all — a dropped line still
 * consumed its number, so its value is absent from the set. But allocation and
 * enqueue are not one atomic step, and these lines are emitted from several
 * coroutines, so a thread can take a number and be suspended while a later
 * number is enqueued ahead of it. Logcat may therefore show 2 before 1.
 *
 * Interpretation, over the sorted set of observed values:
 *
 *   gap in the set   -> something was dropped; absence is unattributable
 *   set contiguous   -> nothing dropped in that window, so a missing line
 *                       really was never emitted
 *
 * Reordering cannot hide a drop: numbers are unique, so a missing value is
 * missing whatever order the survivors arrive in. It can only cause a *false*
 * gap — a number still in flight when observation stopped — which fails safe
 * (the round is discarded, never wrongly confirmed). Hence a quiescence period
 * before judging a gap.
 *
 * This still does not close the tail: a line emitted after the last observed
 * one and then dropped leaves a contiguous set. Only a subsequent record
 * closes that, which is an operator-side seal, not a property of this counter.
 *
 * Deliberately module-scoped rather than per-logger: both call sites build a
 * logger, and two independent counters would make the sets uncomparable.
 */
private val sharedActivityDiagnosticsSequence = atomic(0L)

internal fun activityHasDisplayedSnapshotContent(
    state: SharedActivityState,
    @Suppress("UNUSED_PARAMETER") conversationListPending: Boolean = false,
    toAnswerUiState: ActivityToAnswerUiState = ActivityToAnswerUiState.Disabled,
): Boolean =
    if (toAnswerUiState.showing) {
        toAnswerUiState.state.items.isNotEmpty()
    } else {
        state.snapshot != null
    }

/**
 * Which refresh chrome the Activity page asks for (ticket 67609860, artin 10-28). Once the active
 * filter already has a cached snapshot rendered on screen ([hasDisplayedContent]), background
 * refreshes stay silent in the header; when no content is displayed yet, the header indicator may
 * show after [rememberRaftDelayedIndicatorVisible], and a user pull owns the pull indicator alone
 * (artin task #22).
 */
internal fun activityRefreshPresentation(
    headerRefreshing: Boolean,
    pullRefreshing: Boolean,
    hasDisplayedContent: Boolean = false,
): ActivityRefreshPresentation =
    ActivityRefreshPresentation(
        headerRefreshing =
            !hasDisplayedContent &&
                raftHeaderRefreshIndicatorVisible(refreshing = headerRefreshing, pullRefreshing = pullRefreshing),
        pullRefreshing = pullRefreshing
    )

internal fun projectActivityStateWithProcessSummary(
    state: SharedActivityState,
    activitySummary: ActivityUnreadSummaryProjection
): SharedActivityState {
    val snapshot = state.snapshot
    if (
        snapshot == null ||
        state.selectedFilter != InboxFilter.All ||
        !activitySummary.hasValue ||
        state.hasActivePendingDeferredHide() ||
        snapshot.items.any { item -> item.hasUnopenableInternalJointParentSource() }
    ) {
        return state
    }
    // The process summary includes the object rows (workspace Artifacts); the snapshot's totals are
    // the conversations' alone, as the server sends them.
    val objectCounts = snapshot.objectCounts
    return state.copy(
        snapshot =
            snapshot.copy(
                totalUnreadCount = (activitySummary.totalUnreadCount - (objectCounts?.objectUnreadCount ?: 0)).coerceAtLeast(0),
                totalCount = (activitySummary.totalCount - (objectCounts?.objectCount ?: 0)).coerceAtLeast(0)
            )
    )
}

// Presentation-only stop-loss. Canonical/persisted Activity state remains
// untouched; a typed joint reply row whose own source parent is an internal
// storage identity is hidden because the Activity resolver refuses that same
// source tuple. Counts are derived from the identical filtered set, and a
// later member-visible local tuple naturally reappears in its original order.
internal fun projectActivityStateWithoutUnopenableInternalJointRows(
    state: SharedActivityState
): SharedActivityState {
    val snapshot = state.snapshot ?: return state
    val suppressed = snapshot.items.filter { item -> item.hasUnopenableInternalJointParentSource() }
    if (suppressed.isEmpty()) return state
    val visibleItems = snapshot.items.filterNot { item -> item.hasUnopenableInternalJointParentSource() }
    val (visibleUnreadCount, visibleTotalCount) = snapshot.activityVisibleSummaryCounts()
    return state.copy(
        snapshot =
            snapshot.copy(
                items = visibleItems,
                totalCount = visibleTotalCount,
                totalUnreadCount = visibleUnreadCount
            )
    )
}

@Composable
internal fun SharedHomeActivityScreen(
    state: SharedActivityState,
    onIntent: (SharedActivityIntent) -> Unit,
    onOpenItem: (InboxItem) -> Unit,
    onClose: (() -> Unit)? = null,
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    includeTopSafeArea: Boolean = true,
    timeContext: RaftTimeContext? = null,
    shellScope: RaftAppShellScope = rememberRaftAppShellScope(),
    draftProjection: SharedThreadComposerDraftProjection = SharedThreadComposerDraftProjection.Empty,
    stableOrderEnabled: Boolean = true,
    stableOrderDecisionRevision: Long = 0L,
    presentationStore: SharedActivityPresentationStore = remember { SharedActivityPresentationStore() },
    foregroundEpoch: Long,
    modifier: Modifier = Modifier,
    externalSelectedThreadId: String? = null,
    externalSelectedArtifactId: String? = null,
    onOpenArtifact: ((target: ArtifactLinkTarget, storeScope: RaftShellStoreScope?, conversationId: String?) -> Boolean)? = null,
    /**
     * True while the wide list-detail host owns the selection: then a null
     * [externalSelectedThreadId] and [externalSelectedArtifactId] mean nothing is open beside the
     * list, and the row highlight clears with it (the detail closed by Back or ×). On a phone the panel keeps its own.
     */
    externalSelectionOwned: Boolean = false,
    mainTab: Boolean = false,
    conversationList: ActivityConversationListPresentation = ActivityConversationListPresentation(),
    channelMute: ActivityChannelMuteControl? = null,
    toAnswerUiState: ActivityToAnswerUiState = ActivityToAnswerUiState.Disabled,
) {
    SharedActivityPanelContent(
        state = state,
        onOpenItem = onOpenItem,
        onOpenArtifact = onOpenArtifact,
        onClose = onClose,
        onIntent = onIntent,
        bottomContentPadding = bottomContentPadding,
        topSafeAreaPadding = shellScope.topInset(includeTopSafeArea),
        timeContext = timeContext,
        draftProjection = draftProjection,
        stableOrderEnabled = stableOrderEnabled,
        stableOrderDecisionRevision = stableOrderDecisionRevision,
        presentationStore = presentationStore,
        foregroundEpoch = 0L,
        externalSelectedThreadId = externalSelectedThreadId,
        externalSelectedArtifactId = externalSelectedArtifactId,
        externalSelectionOwned = externalSelectionOwned,
        mainTab = mainTab,
        conversationList = conversationList,
        channelMute = channelMute,
        toAnswerUiState = toAnswerUiState,
        modifier = modifier
    )
}

@Composable
internal fun SharedHomeActivityPanel(
    snapshot: InboxSnapshot,
    selectedFilter: InboxFilter = InboxFilter.All,
    onOpenItem: (InboxItem) -> Unit = {},
    onClose: (() -> Unit)? = null,
    bottomContentPadding: Dp = RaftAppSpacing.Lg,
    includeTopSafeArea: Boolean = false,
    pullRefreshing: Boolean = false,
    timeContext: RaftTimeContext? = null,
    shellScope: RaftAppShellScope = rememberRaftAppShellScope(),
    draftProjection: SharedThreadComposerDraftProjection = SharedThreadComposerDraftProjection.Empty,
    stableOrderEnabled: Boolean = true,
    stableOrderDecisionRevision: Long = 0L,
    presentationStore: SharedActivityPresentationStore = remember { SharedActivityPresentationStore() },
    foregroundEpoch: Long,
    modifier: Modifier = Modifier,
    externalSelectedThreadId: String? = null,
    externalSelectedArtifactId: String? = null,
    onOpenArtifact: ((target: ArtifactLinkTarget, storeScope: RaftShellStoreScope?, conversationId: String?) -> Boolean)? = null,
    /**
     * True while the wide list-detail host owns the selection: then a null
     * [externalSelectedThreadId] and [externalSelectedArtifactId] mean nothing is open beside the
     * list, and the row highlight clears with it (the detail closed by Back or ×). On a phone the panel keeps its own.
     */
    externalSelectionOwned: Boolean = false,
    conversationList: ActivityConversationListPresentation = ActivityConversationListPresentation(),
    channelMute: ActivityChannelMuteControl? = null,
    toAnswerUiState: ActivityToAnswerUiState = ActivityToAnswerUiState.Disabled,
) {
    // #192 trace scope extension: wrap the Inbox panel render. The Inbox is
    // recomposed on every state snapshot change; this marker tells us how much
    // wall-time the panel render itself costs on the UI thread (excluding
    // inner List measure which we'd add separately if this shows hot).
    traceMarkdownSection(RaftInboxTraceNames.PANEL_RENDER, snapshot.items.size) {
        SharedActivityPanelContent(
            state =
                SharedActivityState(
                    selectedFilter = selectedFilter,
                    snapshot = snapshot,
                    loaded = true,
                    pullRefreshing = pullRefreshing,
                ),
            onOpenItem = onOpenItem,
            onOpenArtifact = onOpenArtifact,
            onClose = onClose,
            onIntent = {},
            bottomContentPadding = bottomContentPadding,
            topSafeAreaPadding = shellScope.topInset(includeTopSafeArea),
            timeContext = timeContext,
            draftProjection = draftProjection,
            stableOrderEnabled = stableOrderEnabled,
            stableOrderDecisionRevision = stableOrderDecisionRevision,
            presentationStore = presentationStore,
            foregroundEpoch = foregroundEpoch,
            externalSelectedThreadId = externalSelectedThreadId,
            externalSelectedArtifactId = externalSelectedArtifactId,
            externalSelectionOwned = externalSelectionOwned,
            conversationList = conversationList,
            channelMute = channelMute,
            toAnswerUiState = toAnswerUiState,
            modifier = modifier
        )
    }
}

@Composable
internal fun SharedActivityPanelContent(
    state: SharedActivityState,
    onOpenItem: (InboxItem) -> Unit,
    onClose: (() -> Unit)?,
    onIntent: (SharedActivityIntent) -> Unit,
    bottomContentPadding: Dp,
    topSafeAreaPadding: Dp,
    timeContext: RaftTimeContext?,
    draftProjection: SharedThreadComposerDraftProjection,
    stableOrderEnabled: Boolean,
    stableOrderDecisionRevision: Long,
    presentationStore: SharedActivityPresentationStore,
    foregroundEpoch: Long,
    modifier: Modifier = Modifier,
    externalSelectedThreadId: String? = null,
    externalSelectedArtifactId: String? = null,
    onOpenArtifact: ((target: ArtifactLinkTarget, storeScope: RaftShellStoreScope?, conversationId: String?) -> Boolean)? = null,
    onArtifactRowOpened: ((InboxItem) -> Unit)? = null,
    /**
     * True while the wide list-detail host owns the selection: then a null
     * [externalSelectedThreadId] and [externalSelectedArtifactId] mean nothing is open beside the
     * list, and the row highlight clears with it (the detail closed by Back or ×). On a phone the panel keeps its own.
     */
    externalSelectionOwned: Boolean = false,
    mainTab: Boolean = false,
    conversationList: ActivityConversationListPresentation = ActivityConversationListPresentation(),
    channelMute: ActivityChannelMuteControl? = null,
    /** True while Home's conversation list context is still computing; never blocks frame-0 snapshot rendering. */
    conversationListPending: Boolean = false,
    scrollToTopRequest: Int = 0,
    active: Boolean = true,
    prewarmActive: Boolean = active,
    toAnswerUiState: ActivityToAnswerUiState = ActivityToAnswerUiState.Disabled,
    activityPinsUiState: ActivityPinsUiState = ActivityPinsUiState.Disabled,
) {
    // task #232 (#2224 review blocker 1): the panel owns per-filter scroll
    // states, so it must also own title-tap scroll-to-top — a caller-held
    // LazyListState attaches to no list here and dies silently (the parameter
    // was removed so that wiring cannot come back). The title tap targets the
    // SAME state object the selected filter's list renders with, via
    // [activityScrollToTopTarget] (mapping unit-tested).
    // One retained scroll state per filter. Explicit calls (not a
    // loop over the experimental LazyListState constructor): the filter
    // set is a closed enum of seven, and this list is index-aligned with
    // InboxFilter.entries (All/Unread/Mentions/Pinned/Saved/Tasks/Artifacts entry order).
    val serverScrollKey = state.ownerServerId ?: state.snapshot?.server?.id?.value
    val activityUpdating =
        if (toAnswerUiState.showing) {
            (toAnswerUiState.state.catchUpRefreshing || toAnswerUiState.state.visibilityRefreshing) &&
                toAnswerUiState.state.loaded
        } else {
            (state.catchUpRefreshing || state.silentPullRefreshing || state.visibilityRefreshing) &&
                state.snapshot != null
        }
    val activityPullRefreshing =
        if (toAnswerUiState.showing) toAnswerUiState.pullRefreshing else state.pullRefreshing
    val activityHeaderServerId = serverScrollKey ?: toAnswerUiState.state.serverId
    val pageListStates =
        key(serverScrollKey) {
            listOf(
                rememberLazyListState(),
                rememberLazyListState(),
                rememberLazyListState(),
                rememberLazyListState(),
                rememberLazyListState(),
                rememberLazyListState(),
                rememberLazyListState(),
            )
        }
    val toAnswerListState = key(serverScrollKey) { rememberLazyListState() }
    // Hoisted to the panel so outside-tap dismissal covers the Header and FilterBar above the list,
    // and switching tabs (`active = false`) or filters closes any open swipe row immediately.
    val swipeHostState = remember { ActivitySwipeListHostState() }
    var filterMenuExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (!active) {
            swipeHostState.close()
            filterMenuExpanded = false
        }
    }
    LaunchedEffect(state.selectedFilter, toAnswerUiState.showing) {
        swipeHostState.close()
    }
    val scrollToTopScope = rememberCoroutineScope()
    // Head tap and bottom-tab re-tap both scroll the selected filter's page back to the top, like the
    // other tabs (the unread walk was removed, artin 2026-10-23).
    // Once it lands, the list is parked at the top and keepTopIfParked holds it there across changes.
    suspend fun scrollSelectedPageToTop() {
        swipeHostState.close()
        if (toAnswerUiState.showing) {
            toAnswerListState.animateScrollToTopExpressive()
        } else {
            activityScrollToTopTarget(state.selectedFilter, pageListStates).animateScrollToTopExpressive()
        }
    }
    // System Back on the Activity tab clears a non-All filter (the chip's x) before it leaves the tab. It
    // yields to whatever sits on top: an open detail beside the list, the filter menu, an open swipe row.
    RaftBackHandler(
        enabled =
            activityBackClearsFilter(
                active = active,
                mainTab = mainTab,
                selectedFilter = state.selectedFilter,
                toAnswerShowing = toAnswerUiState.showing,
                detailOpen = externalSelectedThreadId != null || externalSelectedArtifactId != null,
                filterMenuExpanded = filterMenuExpanded,
            ),
        label = "activity-filter-clear",
        blocksBackSwipe = false,
    ) {
        swipeHostState.flushBeforeFilterChange()
        onIntent(SharedActivityIntent.SetFilter(InboxFilter.All))
        scrollToTopScope.launch {
            activityScrollToTopTarget(InboxFilter.All, pageListStates).animateScrollToTopExpressive()
        }
    }
    // Bottom-tab double tap targets the same list the title tap does (the selected filter's page).
    val scrollToTopRequestFence = remember { AppShellScrollToTopRequestFence(scrollToTopRequest) }
    LaunchedEffect(scrollToTopRequest) {
        if (scrollToTopRequestFence.consume(scrollToTopRequest)) {
            scrollSelectedPageToTop()
        }
    }
    val headerTotalCount = state.activityHeaderCounts().first
    val headerTotalUnreadCount = rememberActivityHeaderUnreadCount(state, activityHeaderServerId)
    val headerSubtitleOverride =
        if (toAnswerUiState.showing) {
            toAnswerHeaderSubtitle(toAnswerUiState.count)
        } else {
            null
        }
    Column(
        modifier =
            swipeHostState.geometry
                .trackPanel(modifier.fillMaxSize().background(RaftColor.SurfaceWhite))
                .activitySwipeCloseOnOutsideDown(
                    geometry = swipeHostState.geometry,
                    openRow = { swipeHostState.openRow },
                    onChange = { swipeHostState.updateOpenRow(it) },
                )
    ) {
        SharedActivityHeaderWithSyncStatus(
            serverId = activityHeaderServerId,
            updating = activityUpdating,
            pullRefreshing = activityPullRefreshing,
            // Object rows (workspace Artifacts) count apart from the conversations' (web ThreadsInbox),
            // and a row hidden behind the 8 s Undo toast is already projected out at the store.
            totalCount = headerTotalCount,
            totalUnreadCount = headerTotalUnreadCount,
            onClose = onClose,
            mainTab = mainTab,
            topSafeAreaPadding = topSafeAreaPadding,
            onTitleClick = {
                scrollToTopScope.launch { scrollSelectedPageToTop() }
            },
            subtitleOverride = headerSubtitleOverride,
            toAnswerEnabled = toAnswerUiState.enabled,
            toAnswerCount = toAnswerUiState.count,
            onSelectUnreadFilter =
                if (toAnswerUiState.enabled && !toAnswerUiState.showing) {
                    {
                        swipeHostState.flushBeforeFilterChange()
                        onIntent(SharedActivityIntent.SetFilter(InboxFilter.Unread))
                    }
                } else {
                    null
                },
            onSelectToAnswerFilter =
                if (toAnswerUiState.enabled && !toAnswerUiState.showing) {
                    {
                        swipeHostState.flushBeforeFilterChange()
                        toAnswerUiState.onSelect()
                    }
                } else {
                    null
                },
        )
        RaftAppShellBodyTopBanner(topLevelPage = mainTab)
        // Task #164 (stdrc O2): under the head, above the filters; the rows and counts stay.
        // While the read warehouse is only behind (`state.stale`) there is no notice (artin): the
        // rows keep the last good result and update silently once a fresh read lands.
        if (!toAnswerUiState.showing && state.unavailable && state.snapshot != null) {
            RaftReadWarehouseUnavailableNotice(stringResource(Res.string.activity_unavailable_notice))
        }
        // slock #11383 (stdrc option A): the filter is a menu now, so the swipe-between-filters
        // pager (task #232) went with the segmented control it paged: a horizontal swipe is the
        // rows' own (Done / Read), and one filter's list is composed at a time. Each filter
        // keeps its own scroll state, keyed below so a switch starts that filter's list afresh
        // as its pager page did.
        SharedActivityFilterBar(
            selectedFilter = state.selectedFilter,
            totalUnreadCount = state.activityConversationUnreadCount(),
            onFilterSelected = { nextFilter ->
                swipeHostState.flushBeforeFilterChange()
                onIntent(SharedActivityIntent.SetFilter(nextFilter))
            },
            onMarkAllRead = {
                swipeHostState.close()
                RaftProductEvents.activityMark(RaftActivityMarkAction.ReadAll)
                onIntent(SharedActivityIntent.MarkAllRead)
            },
            menuExpanded = filterMenuExpanded,
            onMenuExpandedChange = { expanded ->
                if (expanded) swipeHostState.close()
                filterMenuExpanded = expanded
            },
            toAnswerEnabled = toAnswerUiState.enabled,
            toAnswerSelected = toAnswerUiState.showing,
            toAnswerCount = toAnswerUiState.count,
            onToAnswerSelected = {
                swipeHostState.flushBeforeFilterChange()
                toAnswerUiState.onSelect()
            },
            activityPinsEnabled = activityPinsUiState.enabled,
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (toAnswerUiState.showing) {
                val toAnswerSelectedMessageId =
                    toAnswerSelectedMessageId(
                        items = toAnswerUiState.state.items,
                        opened = toAnswerUiState.state.opened,
                        externalSelectedThreadId = externalSelectedThreadId,
                        externalSelectedArtifactId = externalSelectedArtifactId,
                        externalSelectionOwned = externalSelectionOwned,
                    )
                ActivityToAnswerList(
                    state = toAnswerUiState.state,
                    pullRefreshing = toAnswerUiState.pullRefreshing,
                    timeContext = timeContext,
                    listState = toAnswerListState,
                    bottomContentPadding = bottomContentPadding,
                    onOpenItem = toAnswerUiState.onOpenItem,
                    onRetry = toAnswerUiState.onRetry,
                    onPullRefresh = toAnswerUiState.onPullRefresh,
                    onSilentRefresh = toAnswerUiState.onSilentRefresh,
                    modifier = Modifier.fillMaxSize(),
                    selectedMessageId = toAnswerSelectedMessageId,
                    onCopyLink = toAnswerUiState.onCopyLink,
                    onCloseCard = toAnswerUiState.onCloseCard,
                    closingMessageIds = toAnswerUiState.closingMessageIds,
                    active = active,
                    serverPublicPageLive = conversationList.context.serverPublicPageLive,
                )
            } else {
                key(state.selectedFilter) {
                    if (state.snapshot != null) {
                        CompositionLocalProvider(LocalRaftArtifactOpenInColumn provides (onOpenArtifact != null)) {
                            SharedActivityBodyContent(
                                active = active,
                                prewarmActive = prewarmActive,
                                state = state,
                                onOpenItem = onOpenItem,
                                onOpenArtifact = onOpenArtifact,
                                onArtifactRowOpened = onArtifactRowOpened,
                                onIntent = onIntent,
                                bottomContentPadding = bottomContentPadding,
                                timeContext = timeContext,
                                listState = activityScrollToTopTarget(state.selectedFilter, pageListStates),
                                draftProjection = draftProjection,
                                presentationAccountId = state.ownerUserId.orEmpty(),
                                stableOrderEnabled = stableOrderEnabled,
                                stableOrderDecisionRevision = stableOrderDecisionRevision,
                                presentationStore = presentationStore,
                                foregroundEpoch = foregroundEpoch,
                                externalSelectedThreadId = externalSelectedThreadId,
                                externalSelectedArtifactId = externalSelectedArtifactId,
                                externalSelectionOwned = externalSelectionOwned,
                                conversationList = conversationList,
                                channelMute = channelMute,
                                swipeHostState = swipeHostState,
                                activityPinsUiState = activityPinsUiState,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    } else {
                        SharedActivityStateBody(
                            title = stringResource(Res.string.common_loading),
                            detail = "",
                            loading = true,
                            bottomContentPadding = bottomContentPadding
                        )
                    }
                }
            }
        }
    }
}

/**
 * Whether system Back on Activity first clears the filter back to All. Only the Activity tab itself
 * (visible, nothing opened beside or over it) with a filter other than All, or the To answer list.
 */
internal fun activityBackClearsFilter(
    active: Boolean,
    mainTab: Boolean,
    selectedFilter: InboxFilter,
    toAnswerShowing: Boolean,
    detailOpen: Boolean,
    filterMenuExpanded: Boolean,
): Boolean =
    active && mainTab && !detailOpen && !filterMenuExpanded &&
        (toAnswerShowing || selectedFilter != InboxFilter.All)

/**
 * The list the Activity title tap must scroll: the one the selected filter's
 * list renders with. Index-aligned with [InboxFilter.entries] exactly like the
 * per-filter `pageListStates` list — this seam
 * exists so a unit test ([ActivityScrollToTopTargetTest]) pins the mapping;
 * the tap→scroll wiring itself lives ten lines from the states it targets and
 * cannot be re-cut from a call site (#2224 review blocker 1: the previous
 * design had callers hand in a LazyListState that attached to nothing).
 */
internal fun <T> activityScrollToTopTarget(
    selectedFilter: InboxFilter,
    pageStates: List<T>,
): T = pageStates[InboxFilter.entries.indexOf(selectedFilter).coerceAtLeast(0)]

@Composable
private fun SharedActivityBodyContent(
    active: Boolean,
    state: SharedActivityState,
    onOpenItem: (InboxItem) -> Unit,
    onIntent: (SharedActivityIntent) -> Unit,
    bottomContentPadding: Dp,
    timeContext: RaftTimeContext?,
    listState: LazyListState,
    draftProjection: SharedThreadComposerDraftProjection,
    presentationAccountId: String,
    stableOrderEnabled: Boolean,
    stableOrderDecisionRevision: Long,
    presentationStore: SharedActivityPresentationStore,
    foregroundEpoch: Long,
    externalSelectedThreadId: String? = null,
    externalSelectedArtifactId: String? = null,
    onOpenArtifact: ((target: ArtifactLinkTarget, storeScope: RaftShellStoreScope?, conversationId: String?) -> Boolean)? = null,
    onArtifactRowOpened: ((InboxItem) -> Unit)? = null,
    /**
     * True while the wide list-detail host owns the selection: then a null
     * [externalSelectedThreadId] and [externalSelectedArtifactId] mean nothing is open beside the
     * list, and the row highlight clears with it (the detail closed by Back or ×). On a phone the panel keeps its own.
     */
    externalSelectionOwned: Boolean = false,
    conversationList: ActivityConversationListPresentation = ActivityConversationListPresentation(),
    channelMute: ActivityChannelMuteControl? = null,
    swipeHostState: ActivitySwipeListHostState? = null,
    activityPinsUiState: ActivityPinsUiState = ActivityPinsUiState.Disabled,
    prewarmActive: Boolean = active,
    modifier: Modifier = Modifier
) {
    val snapshot = state.snapshot
    val userFacingErrorLabels = threadUserFacingErrorLabels()
    Box(modifier = modifier) {
        when {
            snapshot == null && state.loading ->
                SharedActivityStateBody(
                    title = stringResource(Res.string.common_loading),
                    detail = "",
                    loading = true,
                    bottomContentPadding = bottomContentPadding
                )
            snapshot == null && state.errorCode != null ->
                SharedActivityRefreshableStateBody(
                    title = stringResource(Res.string.inbox_error_load_activity),
                    // botiverse/slock #12066: `503 rw_unconfigured` says Activity is temporarily unavailable.
                    detail =
                        if (state.unavailable) {
                            stringResource(Res.string.activity_unavailable_notice)
                        } else {
                            userFacingErrorLabels.forErrorCode(state.errorCode)
                                ?: userFacingErrorLabels.generic()
                        },
                    actionLabel = if (state.refreshing || state.loading) "…" else stringResource(Res.string.common_retry),
                    onAction = { onIntent(SharedActivityIntent.Refresh) },
                    refreshing = state.refreshing,
                    pullRefreshing = state.pullRefreshing,
                    onRefresh = { onIntent(SharedActivityIntent.PullRefresh) },
                    onSilentRefresh = { onIntent(SharedActivityIntent.SilentPull) },
                    bottomContentPadding = bottomContentPadding,
                    listState = listState
                )
            snapshot == null ->
                SharedActivityRefreshableStateBody(
                    title = stringResource(Res.string.inbox_state_activity_empty),
                    detail = state.selectedFilter.localizedEmptyCopy(),
                    refreshing = state.refreshing,
                    pullRefreshing = state.pullRefreshing,
                    onRefresh = { onIntent(SharedActivityIntent.PullRefresh) },
                    onSilentRefresh = { onIntent(SharedActivityIntent.SilentPull) },
                    bottomContentPadding = bottomContentPadding,
                    listState = listState
                )
            snapshot.items.isEmpty() && !(state.selectedFilter == InboxFilter.All && activityPinsUiState.enabled && activityPinsUiState.pins.isNotEmpty()) ->
                SharedActivityRefreshableStateBody(
                    title =
                        when (state.selectedFilter) {
                            InboxFilter.Mentions -> stringResource(Res.string.inbox_state_no_mentions)
                            InboxFilter.Unread -> stringResource(Res.string.inbox_state_no_unread_chats)
                            InboxFilter.All -> stringResource(Res.string.inbox_state_activity_empty)
                            InboxFilter.Pinned -> stringResource(Res.string.inbox_state_no_pinned)
                            InboxFilter.Saved -> stringResource(Res.string.inbox_state_no_saved)
                            InboxFilter.Tasks -> stringResource(Res.string.inbox_state_no_tasks)
                            InboxFilter.Artifacts -> stringResource(Res.string.inbox_state_no_artifacts)
                        },
                    detail = state.selectedFilter.localizedEmptyCopy(),
                    refreshing = state.refreshing,
                    pullRefreshing = state.pullRefreshing,
                    onRefresh = { onIntent(SharedActivityIntent.PullRefresh) },
                    onSilentRefresh = { onIntent(SharedActivityIntent.SilentPull) },
                    bottomContentPadding = bottomContentPadding,
                    listState = listState
                )
            else ->
                SharedActivityList(
                    active = active,
                    prewarmActive = prewarmActive,
                    snapshot = remember(snapshot, draftProjection) {
                        snapshot.withComposerDraftProjection(draftProjection)
                    },
                    selectedFilter = state.selectedFilter,
                    senderProfiles = state.senderProfiles,
                    dmPeerNames = state.dmPeerNames,
                    refreshing = state.refreshing,
                    pullRefreshing = state.pullRefreshing,
                    loadingMore = state.loadingMore,
                    loadMoreErrorCode = state.loadMoreErrorCode,
                    onOpenItem = onOpenItem,
                    onOpenArtifact = onOpenArtifact,
                    onArtifactRowOpened = onArtifactRowOpened,
                    onIntent = onIntent,
                    bottomContentPadding = bottomContentPadding,
                    timeContext = timeContext,
                    listState = listState,
                    presentationAccountId = presentationAccountId,
                    stableOrderEnabled = stableOrderEnabled,
                    stableOrderDecisionRevision = stableOrderDecisionRevision,
                    presentationStore = presentationStore,
                    foregroundEpoch = foregroundEpoch,
                    externalSelectedThreadId = externalSelectedThreadId,
                    externalSelectedArtifactId = externalSelectedArtifactId,
                    externalSelectionOwned = externalSelectionOwned,
                    conversationList = conversationList,
                    channelMute = channelMute,
                    swipeHostState = swipeHostState,
                    activityPinsUiState = activityPinsUiState,
                )
        }
    }
}

/**
 * The header's unread count: null (nothing shown) until a list has been read or restored. A filter
 * with no saved page empties the list until the server answers; the header keeps the last known
 * count meanwhile (web ThreadsInbox `useSettledValue`), per server and account.
 */
@Composable
internal fun rememberActivityHeaderUnreadCount(state: SharedActivityState, serverId: String?): Int? {
    val lastKnown = remember(serverId, state.ownerUserId) { arrayOfNulls<Int>(1) }
    state.activityHeaderUnreadCountOrNull()?.let { lastKnown[0] = it }
    return lastKnown[0]
}

/**
 * Isolates [rememberRaftHeaderSyncStatusUi] (`ProcessRaftHostNetworkState`,
 * `ProcessRaftSocketDowntime`) from [SharedInboxPanel] so socket reconnect and network-online
 * transitions during foreground return only recompose the Activity header, never the filter bar
 * or conversation list (#proj-mobile:#687).
 */
@Composable
private fun SharedActivityHeaderWithSyncStatus(
    serverId: String?,
    updating: Boolean,
    pullRefreshing: Boolean,
    totalCount: Int,
    totalUnreadCount: Int?,
    onClose: (() -> Unit)?,
    topSafeAreaPadding: Dp,
    onTitleClick: (() -> Unit)?,
    mainTab: Boolean,
    subtitleOverride: String?,
    toAnswerEnabled: Boolean,
    toAnswerCount: Int,
    onSelectUnreadFilter: (() -> Unit)?,
    onSelectToAnswerFilter: (() -> Unit)?,
) {
    val headerStatus =
        rememberRaftHeaderSyncStatusUi(
            serverId = serverId,
            updating = updating,
            pullRefreshing = pullRefreshing,
        )
    SharedActivityHeader(
        totalCount = totalCount,
        totalUnreadCount = totalUnreadCount,
        onClose = onClose,
        topSafeAreaPadding = topSafeAreaPadding,
        refreshing = false,
        headerStatus = headerStatus.text,
        headerStatusShowDelayMillis = headerStatus.showDelayMillis,
        onTitleClick = onTitleClick,
        mainTab = mainTab,
        subtitleOverride = subtitleOverride,
        toAnswerEnabled = toAnswerEnabled,
        toAnswerCount = toAnswerCount,
        onSelectUnreadFilter = onSelectUnreadFilter,
        onSelectToAnswerFilter = onSelectToAnswerFilter,
    )
}

/** The Activity head. A null [totalUnreadCount] is not known yet: the counts' line stays, empty. */
@Composable
internal fun SharedActivityHeader(
    @Suppress("UNUSED_PARAMETER") totalCount: Int = 0,
    totalUnreadCount: Int?,
    onClose: (() -> Unit)?,
    topSafeAreaPadding: Dp,
    refreshing: Boolean,
    headerStatus: String? = null,
    headerStatusShowDelayMillis: Long = RaftHeaderStatusTitleDefaults.ShowDelayMillis,
    onTitleClick: (() -> Unit)? = null,
    mainTab: Boolean = false,
    subtitleOverride: String? = null,
    toAnswerEnabled: Boolean = false,
    toAnswerCount: Int = 0,
    onSelectUnreadFilter: (() -> Unit)? = null,
    onSelectToAnswerFilter: (() -> Unit)? = null,
) {
    val unreadSubtitle =
        if (totalUnreadCount == null) RaftHeaderBlankSubtitle else activityHeaderUnreadSubtitle(totalUnreadCount)
    val interactiveCounts =
        subtitleOverride == null &&
            toAnswerEnabled &&
            onSelectUnreadFilter != null &&
            onSelectToAnswerFilter != null
    val subtitle =
        when {
            subtitleOverride != null -> subtitleOverride
            totalUnreadCount == null -> unreadSubtitle
            toAnswerEnabled && toAnswerCount > 0 ->
                "$unreadSubtitle · ${stringResource(Res.string.activity_header_to_answer_count, toAnswerCount)}"
            else -> unreadSubtitle
        }
    val subtitleMetaColor =
        if (mainTab && RaftTheme.scale != RaftScale.Wide && !raftSideColumnActive()) {
            RaftTheme.colors.foregroundOnFrameMuted
        } else {
            RaftColor.ForegroundHint
        }
    val subtitleContent: (@Composable () -> Unit)? =
        if (interactiveCounts) {
            {
                if (totalUnreadCount == null) {
                    Text(
                        text = unreadSubtitle,
                        modifier = Modifier.raftHeaderSubtitleSemantics(unreadSubtitle),
                        style = RaftType.Caption,
                        maxLines = 1,
                    )
                } else {
                    ActivityHeaderFilterSubtitle(
                        unreadText = unreadSubtitle,
                        toAnswerCount = toAnswerCount,
                        onSelectUnreadFilter = onSelectUnreadFilter,
                        onSelectToAnswerFilter = onSelectToAnswerFilter,
                        color = subtitleMetaColor,
                    )
                }
            }
        } else {
            null
        }
    val nativeNavBarActive = LocalRaftNativeNavBar.current != null
    val effectiveSubtitleContent = subtitleContent.takeUnless { nativeNavBarActive }
    val nativeSubtitle = subtitle.takeUnless { it == RaftHeaderBlankSubtitle }
    val nativeOnSubtitleClick: (() -> Unit)? =
        if (interactiveCounts && totalUnreadCount != null) {
            if (toAnswerCount > 0) onSelectToAnswerFilter else onSelectUnreadFilter
        } else {
            null
        }
    val headerModifier = Modifier.testTag("inbox-header")
    if (mainTab && RaftTheme.scale == RaftScale.Wide) {
        // The wide layout's Activity column (web TabRootBar from `md` up, "the same head as every
        // panel": raft-ui PanelSectionHeader): on the canvas, not the phone tab root's frame, with
        // the title and the counts on one line. 56 with a finger, 44 under a mouse or trackpad.
        RaftTopPageHeader(
            title = stringResource(Res.string.tab_activity),
            subtitle = subtitle,
            subtitleContent = effectiveSubtitleContent,
            nativeSubtitle = nativeSubtitle,
            nativeOnSubtitleClick = nativeOnSubtitleClick,
            backgroundColor = RaftColor.Canvas,
            modifier = headerModifier,
            topSafeAreaOverride = topSafeAreaPadding,
            // The column's margin, the toolbar's and the rows' edge (raft-design lists.md, One edge).
            contentStartPadding = activityColumnMargin(RaftScale.Wide, RaftTheme.pointerInput),
            contentEndPadding = activityColumnMargin(RaftScale.Wide, RaftTheme.pointerInput),
            titleStyle = RaftType.Headline,
            refreshing = refreshing,
            headerStatus = headerStatus,
            headerStatusShowDelayMillis = headerStatusShowDelayMillis,
            onTitleClick = onTitleClick,
            showBodyTopBanner = false,
            subtitleInline = true,
        )
        return
    }
    if (mainTab) {
        // App-shell tab head: raft-ui top-level page, the frame layer with the page's name and the
        // stats line, no icon sticker and no back arrow. The title starts on the 16dp phone margin,
        // the edge of the filter tray and of the rows below it.
        RaftTopPageHeader(
            title = stringResource(Res.string.tab_activity),
            subtitle = subtitle,
            subtitleContent = effectiveSubtitleContent,
            nativeSubtitle = nativeSubtitle,
            nativeOnSubtitleClick = nativeOnSubtitleClick,
            modifier = headerModifier,
            topSafeAreaOverride = topSafeAreaPadding,
            contentStartPadding = 16.dp,
            titleStyle = RaftMainTabHeaderTitleStyle,
            refreshing = refreshing,
            headerStatus = headerStatus,
            headerStatusShowDelayMillis = headerStatusShowDelayMillis,
            onTitleClick = onTitleClick,
            showBodyTopBanner = false,
        )
        return
    }
    // web ThreadsInbox head: raft-ui PanelHeader with the phone Back.
    RaftPanelBackHeader(
        title = stringResource(Res.string.home_nav_activity),
        subtitle = subtitle,
        subtitleContent = effectiveSubtitleContent,
        nativeSubtitle = nativeSubtitle,
        nativeOnSubtitleClick = nativeOnSubtitleClick,
        onBack = onClose,
        modifier = headerModifier,
        topSafeArea = topSafeAreaPadding,
        refreshing = refreshing,
        headerStatus = headerStatus,
        headerStatusShowDelayMillis = headerStatusShowDelayMillis,
        onTitleClick = onTitleClick,
    )
}

/**
 * web Mark all read: a ghost button; when the toolbar is narrower than 30rem (480dp) it keeps
 * only its CheckCheck icon (`@max-[30rem]:size-8`), so the Filter button and its chip keep their room.
 */
@Composable
private fun SharedActivityMarkAllReadButton(iconOnly: Boolean, onClick: () -> Unit) {
    val label = stringResource(Res.string.inbox_action_mark_all_read)
    if (iconOnly) {
        RaftIconButton(
            onClick = onClick,
            tooltip = label,
            variant = RaftButtonVariant.Ghost,
        ) {
            RaftContentLucideIcon(RaftLucideIconName.CheckCheck, size = 16.dp)
        }
    } else {
        RaftButton(
            text = label,
            onClick = onClick,
            variant = RaftButtonVariant.Ghost,
        )
    }
}

/**
 * The Activity toolbar's height, its seam included (web ActivityFilterRow, `PaneRow phone="list"`,
 * botiverse/slock #18377, #triage:#781): on a phone, where nothing sits beside it, raft-design's
 * list toolbar line (49); on the wide layout, where the list sits beside the conversation it
 * opens, the head height every pane shares ([build.raft.designsystem.theme.RaftControlMetrics.headHeight]:
 * 48 by touch, 44 with a mouse), as the strips under a conversation's head
 * ([build.raft.app.channel.channelPaneRowHeight]), so their seams join.
 */
internal fun activityFilterBarHeight(scale: RaftScale, pointerInput: RaftPointerInput): Dp =
    if (scale == RaftScale.Wide) {
        raftControlMetrics(scale, pointerInput).headHeight
    } else {
        raftComponentTokens(scale, pointerInput).listToolbarHeight
    }

/**
 * The Activity column's margin, where its toolbar and its rows start (raft-design lists.md, One
 * edge; raft-ui `listColumnMargin`: `[--column-margin:20px] md:pointer-fine:[--column-margin:
 * var(--page-inset)]`): 20 on a phone, with a finger or a mouse, and on the wide layout with a
 * finger; 16 only on the wide layout under a mouse or trackpad.
 */
internal fun activityColumnMargin(scale: RaftScale, pointerInput: RaftPointerInput): Dp =
    if (scale == RaftScale.Wide && pointerInput == RaftPointerInput.Fine) 16.dp else 20.dp

/** web `@max-[30rem]` on the toolbar's content box: the row less its [edge] on both sides. */
internal fun activityMarkAllReadIconOnly(toolbarWidth: Dp, edge: Dp = 16.dp): Boolean = toolbarWidth - edge * 2 < 480.dp

@Composable
private fun activityHeaderUnreadSubtitle(totalUnreadCount: Int): String =
    // Web `thread.header.subtitle` (botiverse/slock #18642): unread count only (no "in progress").
    stringResource(
        if (totalUnreadCount == 1) Res.string.activity_header_unread_count_one else Res.string.activity_header_unread_count_other,
        totalUnreadCount,
    )

/**
 * Interactive Activity header counts when `to_answer_list` is enabled (web `ThreadsInbox.tsx`,
 * botiverse/slock #18642): `{unreadCount} unread` chooses Unread, and when [toAnswerCount] > 0,
 * ` · {toAnswerCount} to answer` chooses To answer. Styled as plain header meta text (no link
 * underline or accent ink).
 */
@Composable
private fun ActivityHeaderFilterSubtitle(
    unreadText: String,
    toAnswerCount: Int,
    onSelectUnreadFilter: () -> Unit,
    onSelectToAnswerFilter: () -> Unit,
    color: Color = RaftColor.ForegroundHint,
) {
    val toAnswerText =
        if (toAnswerCount > 0) stringResource(Res.string.activity_header_to_answer_count, toAnswerCount) else null
    val countShape = RoundedCornerShape(2.dp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = unreadText,
            modifier =
                Modifier
                    .testTag("inbox-header-count-unread")
                    .raftClickable(
                        onClick = onSelectUnreadFilter,
                        role = Role.Button,
                        shape = countShape,
                        tier = RaftHoverTier.Subtle,
                    ),
            style = RaftType.Caption,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (toAnswerText != null) {
            Text(
                text = " · ",
                style = RaftType.Caption,
                color = color,
                maxLines = 1,
            )
            Text(
                text = toAnswerText,
                modifier =
                    Modifier
                        .testTag("inbox-header-count-toAnswer")
                        .raftClickable(
                            onClick = onSelectToAnswerFilter,
                            role = Role.Button,
                            shape = countShape,
                            tier = RaftHoverTier.Subtle,
                        ),
                style = RaftType.Caption,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The Activity toolbar (slock #11383, stdrc option A on 10-26): one Filter button whose menu
 * offers All / Unread / Mentions / Pinned, the current one checked; when the filter isn't
 * All a chip beside the button names it and its × goes back to All. Mark all read keeps the
 * row's end. [menuExpanded] / [onMenuExpandedChange] let a screenshot hold the menu open.
 */
@Composable
internal fun SharedActivityFilterBar(
    selectedFilter: InboxFilter,
    totalUnreadCount: Int,
    onFilterSelected: (InboxFilter) -> Unit,
    onMarkAllRead: () -> Unit,
    menuExpanded: Boolean = false,
    onMenuExpandedChange: (Boolean) -> Unit = {},
    toAnswerEnabled: Boolean = false,
    toAnswerSelected: Boolean = false,
    toAnswerCount: Int = 0,
    onToAnswerSelected: (() -> Unit)? = null,
    activityPinsEnabled: Boolean = false,
) {
    // web inbox toolbar: a 1dp seam inside it, its controls centred. On a phone raft-design's
    // list toolbar line (49: a 32dp button 8dp from the top and from the seam); on the wide layout
    // the pane head height (48 by touch, 44 under a mouse), its seam on the conversation's strips.
    val toolbarHeight = activityFilterBarHeight(RaftTheme.scale, RaftTheme.pointerInput)
    // Its sides are the list column's margin (web `px-(--column-margin)`): 20, and 16 only on the
    // wide layout under a mouse or trackpad.
    val edge = activityColumnMargin(RaftTheme.scale, RaftTheme.pointerInput)
    val showingToAnswer = toAnswerEnabled && toAnswerSelected
    // Test tags are the web's data-testid, so the visual comparison pairs the two by name.
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(toolbarHeight).background(RaftColor.SurfaceWhite).testTag("inbox-toolbar")) {
        val markAllReadIconOnly = activityMarkAllReadIconOnly(maxWidth, edge)
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(toolbarHeight - RaftAppStroke.Thin)
                    .raftSafeAreaHorizontalPadding()
                    .padding(horizontal = edge),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                // Never push Mark all read off the row; 16dp keeps the gap (web gap-4): the filter
                // chip's × takes taps 10dp past the chip's end (raft-ui 0.73 FilterChip).
                modifier = Modifier.weight(1f, fill = false).padding(end = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(Modifier.testTag("inbox-filter-button")) {
                    RaftPickerTriggerButton(
                        text = stringResource(Res.string.activity_filter_button),
                        onClick = { onMenuExpandedChange(!menuExpanded) },
                        leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.ListFilter, size = 14.dp) },
                    )
                    RaftDropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { onMenuExpandedChange(false) },
                    ) {
                        ActivityFilterMenuRows(
                            selectedFilter = selectedFilter,
                            onPick = { filter ->
                                onMenuExpandedChange(false)
                                onFilterSelected(filter)
                            },
                            toAnswerEnabled = toAnswerEnabled,
                            toAnswerSelected = showingToAnswer,
                            toAnswerCount = toAnswerCount,
                            onPickToAnswer = {
                                onMenuExpandedChange(false)
                                onToAnswerSelected?.invoke()
                            },
                            activityPinsEnabled = activityPinsEnabled,
                        )
                    }
                }
                if (showingToAnswer) {
                    val chipLabel = stringResource(Res.string.activity_filter_to_answer)
                    val chipText = if (toAnswerCount > 0) "$chipLabel $toAnswerCount" else chipLabel
                    RaftFilterChip(
                        text = chipText,
                        onRemove = { onFilterSelected(InboxFilter.All) },
                        removeLabel = stringResource(Res.string.activity_filter_clear),
                        modifier = Modifier.weight(1f, fill = false).testTag("inbox-filter-chip"),
                        leadingIcon = { RaftContentLucideIcon(ActivityToAnswerFilterIcon, size = 14.dp) },
                    )
                } else if (selectedFilter != InboxFilter.All) {
                    RaftFilterChip(
                        text = selectedFilter.localizedLabel(),
                        onRemove = { onFilterSelected(InboxFilter.All) },
                        removeLabel = stringResource(Res.string.activity_filter_clear),
                        modifier = Modifier.weight(1f, fill = false),
                        leadingIcon = { RaftContentLucideIcon(selectedFilter.iconName(), size = 14.dp) },
                    )
                }
            }
            if (!showingToAnswer && totalUnreadCount > 0) {
                SharedActivityMarkAllReadButton(iconOnly = markAllReadIconOnly, onClick = onMarkAllRead)
            }
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(RaftAppStroke.Thin)
                    .background(RaftColor.BorderSeam)
                    .align(Alignment.BottomCenter)
        )
    }
}

/** The Filter menu's rows: read filters, personal scopes (Pinned when pins off, Saved), then object types (Tasks, Artifacts). */
internal fun InboxFilter.startsActivityFilterMenuGroup(activityPinsEnabled: Boolean = false): Boolean =
    (if (activityPinsEnabled) this == InboxFilter.Saved else this == InboxFilter.Pinned) ||
        this == InboxFilter.Tasks

@Composable
internal fun ActivityFilterMenuRows(
    selectedFilter: InboxFilter,
    onPick: (InboxFilter) -> Unit,
    toAnswerEnabled: Boolean = false,
    toAnswerSelected: Boolean = false,
    toAnswerCount: Int = 0,
    onPickToAnswer: (() -> Unit)? = null,
    activityPinsEnabled: Boolean = false,
) {
    InboxFilter.entries.forEach { filter ->
        if (activityPinsEnabled && filter == InboxFilter.Pinned) return@forEach
        if (filter.startsActivityFilterMenuGroup(activityPinsEnabled)) RaftMenuSeparator()
        RaftMenuItem(
            text = filter.localizedLabel(),
            onClick = { onPick(filter) },
            checked = !toAnswerSelected && filter == selectedFilter,
            leadingIcon = { RaftContentLucideIcon(filter.iconName(), size = 16.dp) },
        )
        if (filter == InboxFilter.Mentions && toAnswerEnabled) {
            RaftMenuItem(
                text = stringResource(Res.string.activity_filter_to_answer),
                onClick = { onPickToAnswer?.invoke() },
                modifier = Modifier.testTag("inbox-filter-toAnswer"),
                checked = toAnswerSelected,
                leadingIcon = { RaftContentLucideIcon(ActivityToAnswerFilterIcon, size = 16.dp) },
                shortcut = toAnswerCount.takeIf { it > 0 }?.toString(),
            )
        }
    }
}

@Composable
internal fun SharedActivityList(
    active: Boolean,
    snapshot: InboxSnapshot,
    selectedFilter: InboxFilter,
    senderProfiles: Map<String, SharedActivitySenderProfile>,
    dmPeerNames: Map<String, String> = emptyMap(),
    refreshing: Boolean,
    pullRefreshing: Boolean,
    loadingMore: Boolean,
    loadMoreErrorCode: String?,
    onOpenItem: (InboxItem) -> Unit,
    onIntent: (SharedActivityIntent) -> Unit,
    bottomContentPadding: Dp,
    timeContext: RaftTimeContext?,
    listState: LazyListState = rememberLazyListState(),
    presentationAccountId: String,
    stableOrderEnabled: Boolean,
    stableOrderDecisionRevision: Long,
    presentationStore: SharedActivityPresentationStore,
    foregroundEpoch: Long,
    externalSelectedThreadId: String? = null,
    externalSelectedArtifactId: String? = null,
    onOpenArtifact: ((target: ArtifactLinkTarget, storeScope: RaftShellStoreScope?, conversationId: String?) -> Boolean)? = null,
    onArtifactRowOpened: ((InboxItem) -> Unit)? = null,
    /**
     * True while the wide list-detail host owns the selection: then a null
     * [externalSelectedThreadId] and [externalSelectedArtifactId] mean nothing is open beside the
     * list, and the row highlight clears with it (the detail closed by Back or ×). On a phone the panel keeps its own.
     */
    externalSelectionOwned: Boolean = false,
    conversationList: ActivityConversationListPresentation = ActivityConversationListPresentation(),
    channelMute: ActivityChannelMuteControl? = null,
    swipeHostState: ActivitySwipeListHostState? = null,
    activityPinsUiState: ActivityPinsUiState = ActivityPinsUiState.Disabled,
    prewarmActive: Boolean = active,
) {
    val presentationServerId = snapshot.server.id.value
    val presentationOwnerIdentity =
        activityPresentationOwnerIdentity(
            accountId = presentationAccountId,
            serverId = presentationServerId,
            filter = selectedFilter,
        )
    val panelFirstRenderMark = remember { TimeSource.Monotonic.markNow() }
    var firstRenderLogged by remember { mutableStateOf(false) }
    val resumeFirstRenderMark = remember(foregroundEpoch) { TimeSource.Monotonic.markNow() }
    var resumeFirstRenderLogged by remember(foregroundEpoch) { mutableStateOf(false) }
    val restoredPresentation =
        remember(presentationStore, presentationAccountId, presentationServerId, selectedFilter) {
            if (stableOrderEnabled) {
                presentationStore.restoreOrCreate(
                    accountId = presentationAccountId,
                    serverId = presentationServerId,
                    filter = selectedFilter,
                    canonicalItems = snapshot.items
                )
            } else {
                presentationStore.clearOwner(presentationAccountId, presentationServerId)
                SharedActivityPresentationCheckpoint(
                    presentedItems = snapshot.items,
                    updateTracking = ActivityUpdateTrackingState(selectedFilter).recordSnapshot(selectedFilter, snapshot.items)
                )
            }
        }
    var activeMenuItem by remember { mutableStateOf<InboxItem?>(null) }
    var activeMenuHideDone by remember { mutableStateOf(false) }
    var activeMenuArtifactHomeCompanions by remember { mutableStateOf<List<InboxItem>>(emptyList()) }
    var menuAnchor by remember { mutableStateOf<RaftPopoverAnchor?>(null) }
    var selectedItemKey by remember(presentationStore, presentationAccountId, presentationServerId, selectedFilter) {
        mutableStateOf(restoredPresentation.selectedItemKey)
    }
    var updateTracking by remember(presentationStore, presentationAccountId, presentationServerId, selectedFilter) {
        mutableStateOf(restoredPresentation.updateTracking)
    }
    var revealRequest by remember(selectedFilter) { mutableStateOf(0) }
    val presentedItemsState =
        remember(presentationStore, presentationAccountId, presentationServerId, selectedFilter) {
            mutableStateOf(restoredPresentation.presentedItems)
        }
    var presentedItems by presentedItemsState
    val presentationGenerationState =
        remember(presentationStore, presentationAccountId, presentationServerId, selectedFilter) {
            mutableStateOf(restoredPresentation.presentationGeneration)
        }
    var presentationGeneration by presentationGenerationState
    var pullRefreshInFlight by remember(presentationStore, presentationAccountId, presentationServerId, selectedFilter) {
        mutableStateOf(restoredPresentation.pullRefreshInFlight)
    }
    var appliedStableOrderDecision by
        remember(presentationStore, presentationAccountId, presentationServerId, selectedFilter) {
            mutableStateOf(ActivityStableOrderDecisionVersion(stableOrderEnabled, stableOrderDecisionRevision))
        }
    fun savePresentation() {
        if (!stableOrderEnabled) return
        presentationStore.save(
            accountId = presentationAccountId,
            serverId = presentationServerId,
            filter = selectedFilter,
            checkpoint =
                SharedActivityPresentationCheckpoint(
                    presentedItems = presentedItems,
                    updateTracking = updateTracking,
                    presentationGeneration = presentationGeneration,
                    pullRefreshInFlight = pullRefreshInFlight,
                    selectedItemKey = selectedItemKey
                )
        )
    }
    val latestOnIntent by rememberUpdatedState(onIntent)
    // Viewport recovery (#997) is only armed right after the panel becomes
    // active again (returning from read navigation) or the app returns to the
    // foreground, and disarms as soon as the reader starts scrolling. A data
    // change that arrives mid-scroll must never move the viewport (task #436).
    var viewportRecoveryArmed by remember { mutableStateOf(active) }
    // Task #47: the entry session owns the top edge until the reader moves the
    // list (see ActivityEntryTopAnchorOwner for owner + fence). Declared before
    // the canonical-snapshot effect so activation arms it before that effect runs.
    val entryTopAnchorOwner = remember(listState) { ActivityEntryTopAnchorOwner() }
    // The rows that arrived (new, or with new activity) above a scrolled reader
    // (activityPillKeysAfterChange); the pill shows only while one of them is laid out
    // above the viewport (activityNewRowsAboveViewport).
    val newActivityAboveKeysState =
        remember(presentationStore, presentationAccountId, presentationServerId, selectedFilter) {
            mutableStateOf(emptySet<String>())
        }
    var newActivityAboveKeys by newActivityAboveKeysState
    LaunchedEffect(active, foregroundEpoch, presentationOwnerIdentity) {
        if (active) {
            viewportRecoveryArmed = true
            entryTopAnchorOwner.arm()
        } else {
            entryTopAnchorOwner.retire()
        }
    }
    LaunchedEffect(listState, active) {
        if (!active) return@LaunchedEffect
        snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling -> if (scrolling) viewportRecoveryArmed = false }
    }
    RaftScrollFrameSignalEffect(list = "activity") { active && listState.isScrollInProgress }
    LaunchedEffect(listState, active) {
        if (!active) return@LaunchedEffect
        entryTopAnchorOwner.fenceUserScroll(snapshotFlow { listState.isScrollInProgress })
    }
    // "At the top" is the web's (ThreadsInbox `scrollTop < 50`): within [ActivityNearTopThreshold].
    val nearTopPx = with(LocalDensity.current) { ActivityNearTopThreshold.roundToPx() }
    // The day headings' clock, read when a change lands (settleTopEdge's head signature).
    val headTimeContext by rememberUpdatedState(currentRaftDateTimeContext(timeContext))
    // The reader reached the top themselves: nothing new is hidden above any more.
    // Keyed on presentationOwnerIdentity & newActivityAboveKeysState so switching servers never
    // leaves this collector clearing the previous server's MutableState, and reading
    // newActivityAboveKeysState.value inside snapshotFlow clears immediately even if already near top.
    LaunchedEffect(listState, active, nearTopPx, presentationOwnerIdentity, newActivityAboveKeysState) {
        if (!active) return@LaunchedEffect
        snapshotFlow { listState.activityNearTop(nearTopPx) && newActivityAboveKeysState.value.isNotEmpty() }
            .collect { shouldClear -> if (shouldClear) newActivityAboveKeysState.value = emptySet() }
    }
    fun shouldAnchorTop(pullRefreshOwnsTop: Boolean, genuineTopUpdate: Boolean): Boolean =
        activityShouldAnchorTopOnCanonicalSnapshot(
            entryOwnerArmed = entryTopAnchorOwner.armed,
            pullRefreshOwnsTop = pullRefreshOwnsTop,
            parkedAtTop = listState.activityNearTop(nearTopPx),
            scrollInProgress = listState.isScrollInProgress,
            genuineTopUpdate = genuineTopUpdate,
            followParkedTop = !stableOrderEnabled,
        )
    // Same snapshot as the list change: the next measure pass applies both, so
    // LazyList cannot first re-anchor on the old head key and no delayed job exists.
    // [anchorTop] decides the ORDER (adopt the canonical rows now); the POSITION follows the root
    // rule in every mode: a list parked at the top stays at the top (keepTopIfParked, b205bd89).
    // The head compared is the laid-out one (rows and day heading, activityListHeadSignature): LazyList
    // anchors on the first laid-out key, which with day headings is a heading.
    fun settleTopEdge(previousItems: List<InboxItem>, nextItems: List<InboxItem>, anchorTop: Boolean) {
        fun head(items: List<InboxItem>) =
            activityListHeadSignature(items.filterNot { it.hasUnopenableInternalJointParentSource() }, headTimeContext)
        val keptTop = listState.keepTopIfParked(head(previousItems), head(nextItems), nearTopPx)
        if (keptTop) {
            // Feedback zip: where LazyList would have carried the list (the old head's new index).
            val previousHead = previousItems.firstOrNull()?.key
            raftLogInfo(
                "SlockHomeActivity",
                "activity_keep_top_pin fromIndex=${nextItems.indexOfFirst { it.key == previousHead }} anchorTop=$anchorTop"
            )
        }
        if (anchorTop || keptTop) listState.requestScrollToItem(0)
        // The pill counts only rows that arrived (new, or with new activity), never rows the
        // reader scrolled past that a reorder moved above the old head.
        val listAtTopNow = anchorTop || keptTop || listState.activityNearTop(nearTopPx)
        val pillKeys = activityPillKeysAfterChange(newActivityAboveKeys, previousItems, nextItems, listAtTop = listAtTopNow)
        if (pillKeys != newActivityAboveKeys) newActivityAboveKeys = pillKeys
    }
    LaunchedEffect(presentedItems, active, viewportRecoveryArmed) {
        if (!active || !viewportRecoveryArmed || listState.isScrollInProgress) return@LaunchedEffect
        val visibleItemKeys =
            listState.layoutInfo.visibleItemsInfo.mapNotNull { itemInfo ->
                itemInfo.key as? String
            }
        if (
            activityListShouldRecoverVisibleContent(
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                visibleItemKeys = visibleItemKeys,
                currentItemKeys = presentedItems.map(InboxItem::key)
            )
        ) {
            viewportRecoveryArmed = false
            updateTracking = updateTracking.consumePending()
            savePresentation()
            listState.scrollToItem(0)
        }
    }
    // Selection-tracking LaunchedEffects live below `groupedActivityResult` so they also recognize
    // synthetic `ArtifactHome` conversation keys when `activity_artifact_tree_v0` is active.
    // task #45: persist the selected row key with the presentation checkpoint so
    // remounting the panel (e.g. an inline rail destination covering it) keeps
    // the highlight instead of resetting to unselected.
    LaunchedEffect(selectedItemKey) {
        savePresentation()
    }
    LaunchedEffect(
        presentationOwnerIdentity,
        selectedFilter,
        snapshot.items,
        refreshing,
        pullRefreshing,
        stableOrderEnabled,
        stableOrderDecisionRevision,
        active,
    ) {
        if (!active) return@LaunchedEffect
        val nextStableOrderDecision =
            ActivityStableOrderDecisionVersion(stableOrderEnabled, stableOrderDecisionRevision)
        if (appliedStableOrderDecision != nextStableOrderDecision) {
            presentationStore.clearOwner(presentationAccountId, presentationServerId)
            val anchorTop =
                shouldAnchorTop(
                    pullRefreshOwnsTop = pullRefreshing,
                    genuineTopUpdate =
                        activityHasNewTopRow(presentedItems.map(InboxItem::key), snapshot.items.map(InboxItem::key)),
                )
            val previousPresentedItems = presentedItems
            val canonicalCheckpoint =
                activityCanonicalCheckpointAfterStableOrderDecisionChange(
                    selectedFilter = selectedFilter,
                    canonicalItems = snapshot.items,
                    previousPresentedItems = presentedItems,
                    previousPresentationGeneration = presentationGeneration,
                )
            presentedItems = canonicalCheckpoint.presentedItems
            updateTracking = canonicalCheckpoint.updateTracking
            presentationGeneration = canonicalCheckpoint.presentationGeneration
            pullRefreshInFlight = false
            appliedStableOrderDecision = nextStableOrderDecision
            settleTopEdge(previousPresentedItems, canonicalCheckpoint.presentedItems, anchorTop)
            if (stableOrderEnabled) {
                presentationStore.save(
                    accountId = presentationAccountId,
                    serverId = presentationServerId,
                    filter = selectedFilter,
                    checkpoint = canonicalCheckpoint,
                )
            }
            return@LaunchedEffect
        }
        if (pullRefreshing) {
            pullRefreshInFlight = true
        }
        val pullRefreshCompleted = pullRefreshInFlight && !pullRefreshing
        val pullRefreshOwnsTop = pullRefreshing || pullRefreshCompleted
        if (!stableOrderEnabled) {
            val previousPresentedItems = presentedItems
            val nextPresentedItems =
                activityItemsAfterCanonicalSnapshot(
                    stableOrderEnabled = false,
                    pendingCount = 0,
                    pullRefreshCompleted = false,
                    presentedItems = presentedItems,
                    canonicalItems = snapshot.items
                )
            presentationGeneration =
                activityNextPresentationGeneration(
                    currentGeneration = presentationGeneration,
                    presentedItems = presentedItems,
                    nextPresentedItems = nextPresentedItems
                )
            presentedItems = nextPresentedItems
            updateTracking =
                ActivityUpdateTrackingState(selectedFilter)
                    .recordSnapshot(selectedFilter, snapshot.items)
            pullRefreshInFlight = pullRefreshing
            settleTopEdge(
                previousPresentedItems,
                nextPresentedItems,
                anchorTop =
                    shouldAnchorTop(
                        pullRefreshOwnsTop = pullRefreshOwnsTop,
                        genuineTopUpdate =
                            activityHasNewTopRow(
                                previousPresentedItems.map(InboxItem::key),
                                nextPresentedItems.map(InboxItem::key),
                            ),
                    ),
            )
            return@LaunchedEffect
        }
        var nextTracking =
            updateTracking
                .recordSnapshot(selectedFilter, snapshot.items)
                .reconcileCanonicalSnapshot(
                    nextFilter = selectedFilter,
                    currentItems = snapshot.items
                )
        val previousPresentedItems = presentedItems
        // An owned top edge adopts the canonical order now instead of withholding
        // the new head rows behind the "new updates" button.
        val anchorTop =
            shouldAnchorTop(
                pullRefreshOwnsTop = pullRefreshOwnsTop,
                genuineTopUpdate =
                    nextTracking.pendingCount > 0 ||
                        activityHasNewTopRow(presentedItems.map(InboxItem::key), snapshot.items.map(InboxItem::key)),
            )
        val nextPresentedItems =
            if (anchorTop) {
                snapshot.items
            } else {
                activityItemsAfterCanonicalSnapshot(
                    stableOrderEnabled = true,
                    pendingCount = nextTracking.pendingCount,
                    pullRefreshCompleted = pullRefreshCompleted,
                    presentedItems = presentedItems,
                    canonicalItems = snapshot.items
                )
            }
        presentationGeneration =
            activityNextPresentationGeneration(
                currentGeneration = presentationGeneration,
                presentedItems = presentedItems,
                nextPresentedItems = nextPresentedItems
            )
        presentedItems = nextPresentedItems
        if (anchorTop) {
            nextTracking = nextTracking.consumePending()
        }
        if (pullRefreshCompleted) {
            nextTracking = nextTracking.consumePending()
            pullRefreshInFlight = false
        }
        updateTracking = nextTracking
        settleTopEdge(previousPresentedItems, nextPresentedItems, anchorTop)
        savePresentation()
    }
    LaunchedEffect(selectedFilter, revealRequest) {
        if (revealRequest > 0) {
            listState.animateScrollToTopExpressive()
        }
    }
    // artin #111: a backgrounded app warms nothing; going to the background drops what is still queued.
    val appForeground by RaftStaleReadRecoverySignals.foreground.collectAsState()
    LaunchedEffect(listState, selectedFilter, snapshot.server.id, presentedItems, active, appForeground) {
        if (!active) return@LaunchedEffect
        if (!appForeground) {
            onIntent(SharedActivityIntent.DetachPrewarmViewport)
            return@LaunchedEffect
        }
        val activityItemsByKey = presentedItems.associateBy(InboxItem::key)
        snapshotFlow {
            // In display order (top first), which [activityVisiblePrewarmMarkers] keeps within unread and read rows.
            listState.layoutInfo.visibleItemsInfo
                .mapNotNull { itemInfo ->
                    itemInfo.key as? String
                }
        }
            .distinctUntilChanged()
            .collect { visibleItemKeys ->
                val serverId = snapshot.server.id.value
                val visibleItems = visibleItemKeys.mapNotNull { key -> activityItemsByKey[key] }
                onIntent(
                    SharedActivityIntent.PrewarmVisibleReplyThreads(
                        activityVisiblePrewarmMarkers(visibleItems, serverId).toSet()
                    )
                )
            }
    }
    DisposableEffect(listState) {
        onDispose {
            latestOnIntent(SharedActivityIntent.DetachPrewarmViewport)
        }
    }
    val showLoadMoreFooter = snapshot.hasMore || loadingMore || loadMoreErrorCode != null
    val currentPresentationOwnerIdentityState = rememberUpdatedState(presentationOwnerIdentity)
    // Freeze the item/key/content triplet for one LazyColumn composition. Reading the mutable
    // presentedItems list independently from the count-key lambda and the row-content lambda can
    // bind a node to the new key while its content/callback still belongs to the old index during
    // an immediate-canonical reorder (Hands e3866a35/acb153fa).
    // #224: drawn from the Store's list now, in the presented order: a row the Store dropped is never
    // drawn from the presented copy, which the effect above updates a frame after the Store emits.
    val storeItems = snapshot.items
    val renderedItems =
        remember(presentedItems, storeItems) {
            activityDrawnItems(presentedItems, storeItems).filterNot { item -> item.hasUnopenableInternalJointParentSource() }
        }
    val renderedPresentationGeneration = presentationGeneration
    val renderedPresentationOwnerIdentity = presentationOwnerIdentity
    LaunchedEffect(renderedItems.isNotEmpty()) {
        if (!firstRenderLogged && renderedItems.isNotEmpty()) {
            firstRenderLogged = true
            raftLogInfo(
                "SlockForegroundPerf",
                "first_render elapsedMs=${panelFirstRenderMark.elapsedNow().inWholeMilliseconds} serverId=$presentationServerId items=${renderedItems.size} basis=per_cold_start"
            )
        }
    }
    LaunchedEffect(renderedItems.isNotEmpty(), foregroundEpoch) {
        if (foregroundEpoch != 0L && !resumeFirstRenderLogged && renderedItems.isNotEmpty()) {
            resumeFirstRenderLogged = true
            raftLogInfo(
                "SlockForegroundPerf",
                "resume_first_render elapsedMs=${resumeFirstRenderMark.elapsedNow().inWholeMilliseconds} epoch=$foregroundEpoch serverId=$presentationServerId items=${renderedItems.size} basis=per_resume"
            )
        }
    }
    // Rule L swipe-to-Done, and a thread's Unfollow (raft-design #790): the row is hidden while its undo
    // toast is up; the Done or Unfollow itself is committed when the window ends (ActivityConversationSwipe.kt).
    // A sent Done stays out of the list here until the Store has dropped the row (#224).
    var swipeDoneUndo by remember { mutableStateOf(ActivitySwipeDoneUndoState()) }
    // Threads unfollowed here while this list is shown stay out of it (web `unfollowedKeys`), though a
    // filter that lists unfollowed threads (All, Pinned) keeps them; one followed again shows again.
    val committedUnfollows = remember(presentationOwnerIdentity) { ActivityCommittedUnfollowHolder() }
    val committedUnfollowState = committedUnfollows.state
    var objectUndo by remember { mutableStateOf(ActivityObjectUndoState()) }
    var pendingObjectPinRestore by remember { mutableStateOf<Map<String, () -> Unit>>(emptyMap()) }
    val openArtifactWebPage = rememberRaftWebPageOpener()
    val activityObjectWebBaseUrl =
        remember { RaftSharedStoreRegistry.currentOrNull()?.apiEnvironmentStore?.current()?.webUrl.orEmpty() }
    val artifactOpensInColumn = onOpenArtifact != null || LocalRaftArtifactOpenInColumn.current
    // Workspace Artifacts: an object row opens the in-app viewer (in the wide right split pane
    // when [onOpenArtifact] is supplied, else as a full-screen window page); the web page in the
    // browser only when no page can open from here. Activity is no conversation: no `hostConversation`.
    val activityArtifactOpener =
        rememberRaftArtifactOpener(
            conversationId = null,
            openPageOverride = onOpenArtifact,
            openInColumn = artifactOpensInColumn,
        ) { openArtifactWebPage(artifactWebUrl(activityObjectWebBaseUrl, it)) }
    // An Artifact row on screen: boot the in-app viewer's web page ahead of a tap — only while
    // Activity itself is active, so a token refresh while covered by a Thread does not construct
    // and load a hidden WebView on the main thread (#wg-mobile-feedback:#257, Hands 45eccbd9).
    RaftArtifactViewerPrewarm(
        enabled = sharedInboxShouldPrewarmArtifactViewer(active = active && prewarmActive, items = presentedItemsState.value),
        conversationId = null,
        openInColumn = artifactOpensInColumn,
    )
    var swipeEndUndo by remember { mutableStateOf(ActivitySwipeEndUndoState()) }
    // raft-design #785: one row's swipe buttons open at a time; a tap elsewhere (including the
    // panel Header / FilterBar when hoisted), a scroll, Back, tab switch, the long-press menu or
    // opening another row closes it (ActivityConversationSwipe.kt).
    val ownedSwipeHostState = remember { ActivitySwipeListHostState() }
    val effectiveSwipeHost = swipeHostState ?: ownedSwipeHostState
    val ownsOutsideDismiss = swipeHostState == null
    // Single list-level exit map shared by DisposableEffect(presentationOwnerIdentity) and per-row
    // DisposableEffect(controller) so mid-animation flushes commit each row once without double-committing.
    var pendingRowExits by remember { mutableStateOf(ActivityRowExitState()) }
    // Day headings (web slock #13030) by the live clock: they turn at the person's midnight.
    val listTimeContext = currentRaftDateTimeContext(timeContext)
    val listToday = listTimeContext?.activityTodayEpochDay()
    val listOffsetMinutes = listTimeContext?.localOffsetMinutes
    // #224: the one place the list is computed: the rows drawn from the Store's list now, minus the rows
    // the person marked Done (swipeDoneUndo) or unfollowed here (committedUnfollowState, evaluated against
    // storeItems so neither the Store dispatch hop nor presentedItems lag flashes the row), read together.
    val exitingCompanionKeys =
        remember(pendingRowExits) {
            pendingRowExits.exitingCompanionKeys()
        }
    val hiddenPinnedKeys =
        remember(swipeDoneUndo, pendingRowExits, exitingCompanionKeys, committedUnfollowState) {
            buildSet {
                swipeDoneUndo.pending?.item?.key?.let(::add)
                swipeDoneUndo.pending?.companionArtifacts?.forEach { add(it.key) }
                addAll(swipeDoneUndo.sentDone.keys)
                addAll(pendingRowExits.exitingByKey.keys)
                addAll(exitingCompanionKeys)
                addAll(committedUnfollowState.committedKeys)
            }
        }
    val visiblePins =
        remember(activityPinsUiState.enabled, activityPinsUiState.pins, hiddenPinnedKeys) {
            if (activityPinsUiState.enabled) {
                visibleActivityPins(activityPinsUiState.pins, hiddenPinnedKeys)
            } else {
                emptyList()
            }
        }
    val showPinnedGroup =
        activityPinsUiState.enabled && selectedFilter == InboxFilter.All && visiblePins.isNotEmpty()
    // Keep a reader parked near the top on index 0 when the Pinned group first appears (first pin
    // or initial GET /api/activity/pins settling after cached rows), before LazyColumn measures and
    // re-anchors on the old day heading key (`#proj-chat:#78`).
    val previousShowPinnedGroupRef =
        remember(presentationOwnerIdentity, selectedFilter) {
            booleanArrayOf(showPinnedGroup)
        }
    SideEffect {
        val previousShowPinnedGroup = previousShowPinnedGroupRef[0]
        if (previousShowPinnedGroup != showPinnedGroup) {
            previousShowPinnedGroupRef[0] = showPinnedGroup
            if (activityShouldKeepTopOnPinnedGroupAppear(previousShowPinnedGroup, showPinnedGroup)) {
                listState.keepTopIfParked(
                    previousHeadKey = false,
                    nextHeadKey = true,
                    nearTopPx = nearTopPx,
                )
            }
        }
    }
    val visiblePinnedKeySet =
        remember(visiblePins) {
            if (visiblePins.isEmpty()) emptySet() else visiblePins.mapTo(HashSet(visiblePins.size)) { it.key }
        }
    val artifactTreeActive =
        conversationList.context.activityArtifactTreeEnabled && selectedFilter != InboxFilter.Artifacts
    val openItemKeyForArtifactTree = if (artifactTreeActive) selectedItemKey else null
    val groupedActivityResult =
        remember(
            renderedItems,
            storeItems,
            swipeDoneUndo,
            exitingCompanionKeys,
            committedUnfollowState,
            selectedFilter,
            activityPinsUiState.enabled,
            visiblePinnedKeySet,
            visiblePins,
            artifactTreeActive,
            openItemKeyForArtifactTree,
            conversationList.context.mutedChannelIds,
        ) {
            val baseListed =
                activitySwipeListedItems(renderedItems, swipeDoneUndo, committedUnfollowState, storeItems = storeItems)
                    .let { rows ->
                        if (exitingCompanionKeys.isEmpty()) rows else rows.filterNot { it.key in exitingCompanionKeys }
                    }
            val listed =
                withoutPinnedActivityRows(
                    items = baseListed,
                    pinnedKeys = visiblePinnedKeySet,
                    onAll = selectedFilter == InboxFilter.All && activityPinsUiState.enabled,
                )
            if (!artifactTreeActive) {
                listed to null
            } else {
                val grouped =
                    groupActivityListWithPins(
                        items = listed,
                        pinnedItems = if (showPinnedGroup) visiblePins.map { it.item } else emptyList(),
                        enabled = true,
                        isArtifactsFilter = false,
                        openItemKey = openItemKeyForArtifactTree,
                        isChannelMuted = { it in conversationList.context.mutedChannelIds },
                    )
                listed to grouped
            }
        }
    val artifactHomeEntries: List<ActivityGroupedEntry.ArtifactHome> =
        remember(groupedActivityResult) {
            groupedActivityResult.second?.entries?.filterIsInstance<ActivityGroupedEntry.ArtifactHome>().orEmpty()
        }
    val artifactHomeSyntheticKeys: Set<String> =
        remember(artifactHomeEntries) {
            if (artifactHomeEntries.isEmpty()) {
                emptySet()
            } else {
                artifactHomeEntries.mapTo(HashSet(artifactHomeEntries.size)) { entry ->
                    if (entry.home.kind == "dm") "dm:${entry.home.channelId}" else "channel:${entry.home.channelId}"
                }
            }
        }
    LaunchedEffect(presentedItems, artifactHomeSyntheticKeys, active) {
        if (!active) return@LaunchedEffect
        val selected = selectedItemKey
        if (selected != null && selected !in artifactHomeSyntheticKeys && presentedItems.none { it.key == selected }) {
            selectedItemKey = null
        }
    }
    // task #45: when the adaptive workspace owns a selection, the row highlight
    // must track THAT conversation or Artifact (including synthetic ArtifactHome conversations).
    LaunchedEffect(
        presentedItems,
        artifactHomeEntries,
        externalSelectedThreadId,
        externalSelectedArtifactId,
        externalSelectionOwned,
        active,
    ) {
        if (!active) return@LaunchedEffect
        val hasExternalTarget =
            !externalSelectedArtifactId.isNullOrBlank() || !externalSelectedThreadId.isNullOrBlank()
        if (!hasExternalTarget) {
            if (externalSelectionOwned && selectedItemKey != null) {
                selectedItemKey = null
            }
            return@LaunchedEffect
        }
        val nextKey =
            activityExternalSelectedItemKey(
                items = presentedItems,
                externalSelectedThreadId = externalSelectedThreadId,
                externalSelectedArtifactId = externalSelectedArtifactId,
                artifactHomeEntries = artifactHomeEntries,
            )
        if (selectedItemKey != nextKey) {
            selectedItemKey = nextKey
        }
    }
    val pinnedArtifactAttachments: Map<String, PinnedConversationArtifacts> =
        groupedActivityResult.second?.pinnedAttachments ?: emptyMap()
    val companionArtifactsByParentKey: Map<String, List<InboxItem>> =
        remember(groupedActivityResult) {
            val grouped = groupedActivityResult.second ?: return@remember emptyMap()
            buildMap {
                grouped.pinnedAttachments.forEach { (key, att) ->
                    if (att.allArtifacts.isNotEmpty()) put(key, att.allArtifacts)
                }
                grouped.entries.forEach { entry ->
                    if (entry is ActivityGroupedEntry.Conversation && entry.allArtifacts.isNotEmpty()) {
                        put(entry.key, entry.allArtifacts)
                    }
                }
            }
        }
    val conversationListEntries =
        remember(groupedActivityResult, listToday, listOffsetMinutes) {
            val (listed, grouped) = groupedActivityResult
            if (grouped != null) {
                activityGroupedConversationListEntries(grouped.entries, listTimeContext)
            } else {
                activityConversationListEntries(listed, listTimeContext)
            }
        }
    val panelClock = remember { activityMonotonicClock() }
    LaunchedEffect(committedUnfollows, storeItems, committedUnfollowState) {
        committedUnfollows.observe(storeItems)
    }
    // A sent Done is forgotten once the Store's list has dropped the row (or shows it newer, or the hold ran out).
    LaunchedEffect(storeItems, swipeDoneUndo.sentDone) {
        while (swipeDoneUndo.sentDone.isNotEmpty()) {
            val observed = swipeDoneUndo.observe(storeItems, panelClock())
            if (observed !== swipeDoneUndo) swipeDoneUndo = observed
            val expiry = observed.nextSentDoneExpiryMillis() ?: break
            delay((expiry - panelClock()).coerceAtLeast(1L))
        }
    }
    // LazyColumn key order as laid out, for the pill.
    val lazyItemKeys =
        remember(showPinnedGroup, activityPinsUiState.collapsed, conversationListEntries) {
            activityLazyColumnItemKeys(
                showPinnedGroup = showPinnedGroup,
                pinnedGroupCollapsed = activityPinsUiState.collapsed,
                conversationListEntries = conversationListEntries,
            )
        }
    val lazyItemKeysState = rememberUpdatedState(lazyItemKeys)
    val newActivityAboveCount by
        remember(listState, newActivityAboveKeysState) {
            derivedStateOf {
                activityNewRowsAboveViewportCount(
                    newRowKeys = newActivityAboveKeysState.value,
                    lazyItemKeys = lazyItemKeysState.value,
                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                )
            }
        }
    // A landed row scrolled into view is seen: it leaves the pill's count.
    // Keyed on presentationOwnerIdentity & newActivityAboveKeysState so switching servers always
    // binds to the active server's state instead of mutating the previous server's abandoned state.
    LaunchedEffect(listState, active, presentationOwnerIdentity, newActivityAboveKeysState) {
        if (!active) return@LaunchedEffect
        snapshotFlow {
            val currentKeys = newActivityAboveKeysState.value
            if (currentKeys.isEmpty()) {
                currentKeys
            } else {
                val visible = listState.layoutInfo.visibleItemsInfo.mapNotNullTo(mutableSetOf()) { it.key as? String }
                activityUnseenNewRowKeys(currentKeys, visible)
            }
        }
            .distinctUntilChanged()
            .collect { unseen ->
                if (unseen != newActivityAboveKeysState.value) newActivityAboveKeysState.value = unseen
            }
    }
    // Row gestures resolve the committed item at commit time (see activityItemForCommittedGesture).
    val latestPinsUiState by rememberUpdatedState(activityPinsUiState)
    fun committedRowItem(renderedItemKey: String): InboxItem? =
        activityItemForCommittedGesture(
            renderedItemKey = renderedItemKey,
            renderedPresentationOwnerIdentity = renderedPresentationOwnerIdentity,
            renderedPresentationGeneration = renderedPresentationGeneration,
            currentItems = presentedItemsState.value,
            currentPresentationOwnerIdentity = currentPresentationOwnerIdentityState.value,
            currentPresentationGeneration = presentationGenerationState.value,
        ) ?: latestPinsUiState.pinRowFor(renderedItemKey)?.item
    val latestReplyLineEnabled by rememberUpdatedState(conversationList.context.activityReplyLineEnabled)
    fun openRow(renderedItemKey: String) {
        if (pendingRowExits.isExiting(renderedItemKey)) return
        val pinRow = latestPinsUiState.pinRowFor(renderedItemKey)
        val currentItem = committedRowItem(renderedItemKey) ?: return
        val isPlaceholderPin = pinRow?.placeholder == true
        // Tiers are the only reply layout (slock #19536); `reply_layout` is sent only while the replies show.
        val productReplyLayout = if (latestReplyLineEnabled) RaftActivityReplyLayout.Tiers else null
        // Workspace Artifacts (v1): an object row opens its page on the web (environment web URL),
        // and reading it is the row's Read, as opening it in Raft would be.
        val objectRow = currentItem.activityObject
        if (currentItem.kind == InboxItemKind.Object && objectRow != null) {
            RaftProductEvents.activityItemOpen(currentItem.kind.productActivityItemKind(), replyLayout = productReplyLayout)
            selectedItemKey = currentItem.key
            if (!isPlaceholderPin) {
                currentItem.activityOpenReadIntent()?.let(onIntent)
            }
            // An Activity row always opens the latest version (web #15600, `artifactActivityTarget`):
            // a comment written on an older version is located in the comment list, not by pinning it.
            val target = ArtifactLinkTarget(objectRow.objectId, null)
            val header =
                objectRow.title?.takeIf { it.isNotBlank() }?.let { title ->
                    RaftArtifactViewerHeader(
                        id = objectRow.objectId,
                        title = title,
                        kind = ArtifactKind.fromWire(objectRow.artifactKind),
                        version = objectRow.latestVersion,
                    )
                }
            onArtifactRowOpened?.invoke(currentItem)
            activityArtifactOpener.open(target, header, "activity_row")
            return
        }
        RaftProductEvents.activityItemOpen(currentItem.kind.productActivityItemKind(), replyLayout = productReplyLayout)
        selectedItemKey = currentItem.key
        if (!isPlaceholderPin) {
            onIntent(
                SharedActivityIntent.PrewarmActivityTail(
                    activityReplyThreadPrewarmNextAfterClick(
                        // The next row the person sees.
                        items = activityRowsInDisplayOrder(conversationListEntries),
                        clickedKey = currentItem.key,
                        serverId = snapshot.server.id.value
                    )
                )
            )
            currentItem.activityOpenReadIntent()?.let(onIntent)
        }
        if (isPlaceholderPin && latestPinsUiState.onOpenPlaceholder != null) {
            latestPinsUiState.onOpenPlaceholder?.invoke(pinRow!!)
        } else {
            onOpenItem(currentItem)
        }
    }
    // #proj-mobile:#743: a finger down on a resting row loads its message at once. One that only stops a
    // fling opens nothing, so it asks for nothing.
    fun prewarmPressedRow(renderedItemKey: String) {
        if (listState.isScrollInProgress) return
        val marker = committedRowItem(renderedItemKey)?.toActivityPrewarmMarker(snapshot.server.id.value) ?: return
        onIntent(SharedActivityIntent.PrewarmPressedRow(marker))
    }
    fun openArtifactItem(artifact: InboxItem) {
        val objectRow = artifact.activityObject ?: return
        val productReplyLayout = if (latestReplyLineEnabled) RaftActivityReplyLayout.Tiers else null
        RaftProductEvents.activityItemOpen(artifact.kind.productActivityItemKind(), replyLayout = productReplyLayout)
        selectedItemKey = artifact.key
        artifact.activityOpenReadIntent()?.let(onIntent)
        val target = ArtifactLinkTarget(objectRow.objectId, null)
        val header =
            objectRow.title?.takeIf { it.isNotBlank() }?.let { title ->
                RaftArtifactViewerHeader(
                    id = objectRow.objectId,
                    title = title,
                    kind = ArtifactKind.fromWire(objectRow.artifactKind),
                    version = objectRow.latestVersion,
                )
            }
        onArtifactRowOpened?.invoke(artifact)
        activityArtifactOpener.open(target, header, "activity_row")
    }
    fun openArtifactMenu(artifact: InboxItem, anchor: RaftPopoverAnchor) {
        RaftProductEvents.activityActionSelected(RaftActivityAction.OpenMenu, RaftActivityActionSurface.RowMenu)
        effectiveSwipeHost.close()
        activeMenuItem = artifact
        activeMenuHideDone = true
        activeMenuArtifactHomeCompanions = emptyList()
        menuAnchor = anchor
    }
    fun openArtifactHomeMenu(entry: ActivityGroupedEntry.ArtifactHome, anchor: RaftPopoverAnchor) {
        val synthetic = entry.home.toSyntheticConversationItem(entry.sortAt)
        RaftProductEvents.activityActionSelected(RaftActivityAction.OpenMenu, RaftActivityActionSurface.RowMenu)
        effectiveSwipeHost.close()
        activeMenuItem = synthetic
        activeMenuHideDone = false
        activeMenuArtifactHomeCompanions = entry.artifacts
        menuAnchor = anchor
    }
    fun openRowMenu(renderedItemKey: String, anchor: RaftPopoverAnchor) {
        if (pendingRowExits.isExiting(renderedItemKey)) return
        val currentItem = committedRowItem(renderedItemKey) ?: return
        RaftProductEvents.activityActionSelected(RaftActivityAction.OpenMenu, RaftActivityActionSurface.RowMenu)
        effectiveSwipeHost.close()
        activeMenuItem = currentItem
        activeMenuHideDone = false
        activeMenuArtifactHomeCompanions = emptyList()
        menuAnchor = anchor
    }
    val latestCanonicalSnapshot by rememberUpdatedState(presentationServerId to snapshot.items)
    fun reportSwipeDoneReappeared(
        pending: ActivityPendingSwipeDone,
        cause: ActivityReappearCause,
        seqChanged: ActivitySeqChange,
    ) {
        val rowKind = pending.item.activityDoneTraceRowKind() ?: return
        val (currentServerId, _) = latestCanonicalSnapshot
        latestOnIntent(
            SharedActivityIntent.ReportDoneTrace(
                event =
                    ActivityDoneTraceEvent.ItemReappeared(
                        cause = cause,
                        rowKind = rowKind,
                        wasUnreadAtClick = pending.wasUnreadAtClick,
                        msSinceClick = (panelClock() - pending.clickedAtMillis).coerceAtLeast(0L),
                        seqChanged = seqChanged,
                    ),
                serverId = pending.listOwnerServerId ?: currentServerId,
            )
        )
    }
    /** Commits [pending]; returns the row to keep hidden in `sentDone` while the Store drops it, or null. */
    fun commitSwipeDone(
        pending: ActivityPendingSwipeDone,
        trigger: ActivityDoneCommitTrigger,
    ): InboxItem? {
        val (currentServerId, canonicalItems) = latestCanonicalSnapshot
        val sameServer = pending.listOwnerServerId == null || pending.listOwnerServerId == currentServerId
        val current = if (sameServer) canonicalItems.firstOrNull { it.key == pending.item.key } else null
        var effectiveTrigger = trigger
        if (pending.action == ActivitySwipeDeferredAction.Done && effectiveTrigger != ActivityDoneCommitTrigger.SystemLine) {
            if (
                sameServer &&
                    activitySwipeDoneHasNewArtifactNews(
                        pending = pending,
                        storeItems = canonicalItems,
                        pinnedKeys = visiblePinnedKeySet,
                        onAll = selectedFilter == InboxFilter.All && activityPinsUiState.enabled,
                        enabled = artifactTreeActive,
                        mutedChannelIds = conversationList.context.mutedChannelIds,
                    )
            ) {
                return null
            }
            val decision = evaluateActivitySwipeDone(pending.item, current)
            if (decision is ActivitySwipeDoneDecision.CallOff) {
                if (current != null && activitySwipeDoneOnlySystemLine(pending.item, current)) {
                    effectiveTrigger = ActivityDoneCommitTrigger.SystemLine
                } else {
                    reportSwipeDoneReappeared(pending, decision.cause, decision.seqChanged)
                    return null
                }
            }
        }
        return when (val intent = activitySwipeDeferredCommitIntent(pending, current, trigger = effectiveTrigger, nowMillis = panelClock())) {
            null -> null
            is SharedActivityIntent.MarkDone -> {
                RaftProductEvents.activityMark(RaftActivityMarkAction.Done)
                latestOnIntent(intent)
                if (activityDoneRemovesStoreRow(intent.item)) {
                    if (effectiveTrigger == ActivityDoneCommitTrigger.SystemLine && current != null) current else intent.item
                } else {
                    null
                }
            }
            is SharedActivityIntent.UnfollowThread -> {
                // Kept out of this list in the same write that ends its toast; settled deterministically
                // by the Store's live state or mutation settlement callback (never a wall-clock timer).
                val unfollowedKey = pending.item.key
                committedUnfollows.dispatch(unfollowedKey)
                latestOnIntent(
                    intent.copy(
                        onSettled = { keepCommitted ->
                            committedUnfollows.settle(unfollowedKey, keepCommitted)
                        }
                    )
                )
                null
            }
            else -> {
                latestOnIntent(intent)
                null
            }
        }
    }
    val latestSelectedFilter by rememberUpdatedState(selectedFilter)
    fun syncPendingDeferredHide(pending: ActivityPendingSwipeDone?) {
        latestOnIntent(
            SharedActivityIntent.ProjectPendingDeferredHide(
                pending?.let {
                    SharedActivityPendingDeferredHide(
                        itemKey = it.item.key,
                        removesCountRow =
                            it.action == ActivitySwipeDeferredAction.Done ||
                                !latestSelectedFilter.listsUnfollowedActivityThreads,
                    )
                }
            )
        )
    }
    fun applySwipeDone(
        transition: ActivitySwipeDoneTransition,
        trigger: ActivityDoneCommitTrigger,
    ) {
        // #224: the committed row moves from the toast's hold to the sent-Done hold in this one state
        // write; it is never let go before the Store has dropped it.
        val committed = transition.commit
        val sentItem = if (committed != null) commitSwipeDone(committed, trigger) else null
        val nowMs = panelClock()
        var next =
            if (sentItem != null) {
                transition.state.doneSent(sentItem, nowMs)
            } else {
                transition.state
            }
        if (committed != null && committed.action == ActivitySwipeDeferredAction.Done && committed.companionArtifacts.isNotEmpty() && sentItem != null) {
            committed.companionArtifacts.forEach { companion ->
                latestOnIntent(
                    SharedActivityIntent.MarkDone(
                        item = companion,
                        listOwnerUserId = committed.listOwnerUserId,
                        listOwnerServerId = committed.listOwnerServerId,
                    )
                )
                next = next.doneSent(companion, nowMs)
            }
        }
        swipeDoneUndo = next
        syncPendingDeferredHide(next.pending)
    }
    fun objectGroupDone(
        items: List<InboxItem>,
        listOwnerUserId: String? = presentationAccountId.takeIf { it.isNotEmpty() },
        listOwnerServerId: String? = presentationServerId,
        showUndoToast: Boolean = true,
    ) {
        if (items.isEmpty()) return
        swipeEndUndo = swipeEndUndo.dismiss()
        val flushTrigger =
            if (showUndoToast) ActivityDoneCommitTrigger.NextRow else ActivityDoneCommitTrigger.PageHidden
        if (swipeDoneUndo.pending != null) {
            applySwipeDone(swipeDoneUndo.flush(), flushTrigger)
        }
        objectUndo = objectUndo.flushUnfollow { latestOnIntent(SharedActivityIntent.UnfollowObject(it)) }
        pendingObjectPinRestore =
            if (showUndoToast && latestPinsUiState.enabled) {
                buildMap {
                    items.forEach { art ->
                        latestPinsUiState.onCaptureObjectPinForUndo(art)?.let { restore -> put(art.key, restore) }
                    }
                }
            } else {
                emptyMap()
            }
        RaftProductEvents.activityMark(RaftActivityMarkAction.Done)
        val nowMs = panelClock()
        var nextDone = swipeDoneUndo
        items.forEach { art ->
            latestOnIntent(
                SharedActivityIntent.MarkDone(
                    item = art,
                    listOwnerUserId = listOwnerUserId,
                    listOwnerServerId = listOwnerServerId,
                )
            )
            if (art.activityObject != null) nextDone = nextDone.doneSent(art, nowMs)
        }
        swipeDoneUndo = nextDone
        if (showUndoToast) {
            objectUndo = objectUndo.doneGroup(items)
        }
    }
    // Workspace Artifacts: an object row's Done goes out at once (web `markObjectRowDone`); its
    // toast's Undo sends `undone`. Its Unfollow waits for its toast to end and is only sent then.
    fun objectRowDone(
        item: InboxItem,
        listOwnerUserId: String? = presentationAccountId.takeIf { it.isNotEmpty() },
        listOwnerServerId: String? = presentationServerId,
        showUndoToast: Boolean = true,
    ) {
        swipeEndUndo = swipeEndUndo.dismiss()
        val flushTrigger =
            if (showUndoToast) ActivityDoneCommitTrigger.NextRow else ActivityDoneCommitTrigger.PageHidden
        if (swipeDoneUndo.pending != null) {
            applySwipeDone(swipeDoneUndo.flush(), flushTrigger)
        }
        objectUndo = objectUndo.flushUnfollow { latestOnIntent(SharedActivityIntent.UnfollowObject(it)) }
        pendingObjectPinRestore =
            if (showUndoToast && latestPinsUiState.enabled) {
                latestPinsUiState.onCaptureObjectPinForUndo(item)?.let { restore -> mapOf(item.key to restore) }.orEmpty()
            } else {
                emptyMap()
            }
        RaftProductEvents.activityMark(RaftActivityMarkAction.Done)
        latestOnIntent(
            SharedActivityIntent.MarkDone(
                item = item,
                listOwnerUserId = listOwnerUserId,
                listOwnerServerId = listOwnerServerId,
            )
        )
        if (item.activityObject != null) swipeDoneUndo = swipeDoneUndo.doneSent(item, panelClock())
        if (showUndoToast) {
            objectUndo = objectUndo.done(item)
        }
    }
    fun objectRowUnfollow(item: InboxItem, fromOwnerDisposal: Boolean = false) {
        swipeEndUndo = swipeEndUndo.dismiss()
        if (swipeDoneUndo.pending != null) {
            applySwipeDone(
                swipeDoneUndo.flush(),
                if (fromOwnerDisposal) ActivityDoneCommitTrigger.PageHidden else ActivityDoneCommitTrigger.NextRow,
            )
        }
        objectUndo = objectUndo.flushUnfollow { latestOnIntent(SharedActivityIntent.UnfollowObject(it)) }
        objectUndo = objectUndo.unfollow(item)
    }
    // raft-design #790: a thread's Unfollow (swipe button or menu) takes the row out at once and is only
    // sent when its toast ends; Undo sends nothing and shows the row again as it was.
    fun deferThreadUnfollow(
        item: InboxItem,
        listOwnerUserId: String? = presentationAccountId.takeIf { it.isNotEmpty() },
        listOwnerServerId: String? = presentationServerId,
        fromOwnerDisposal: Boolean = false,
    ) {
        // Web #11687: the thread's unread leaves Home now, while the request waits for the toast.
        latestOnIntent(SharedActivityIntent.ProjectThreadUnfollow(item, HomeThreadUnfollowPhase.Unfollowed))
        swipeEndUndo = swipeEndUndo.dismiss()
        objectUndo = objectUndo.flushUnfollow { latestOnIntent(SharedActivityIntent.UnfollowObject(it)) }
        applySwipeDone(
            swipeDoneUndo.swipe(
                item,
                ActivitySwipeDeferredAction.Unfollow,
                listOwnerUserId = listOwnerUserId,
                listOwnerServerId = listOwnerServerId,
            ),
            trigger = if (fromOwnerDisposal) ActivityDoneCommitTrigger.PageHidden else ActivityDoneCommitTrigger.NextRow,
        )
    }
    fun runSwipeEndCommand(command: ActivitySwipeEndCommand) {
        when (command) {
            is ActivitySwipeEndCommand.Activity -> latestOnIntent(command.intent)
            is ActivitySwipeEndCommand.ChannelMute -> channelMute?.onToggle?.invoke(command.channelId, command.muted)
        }
    }
    // The row menu's items and the row's screen-reader actions (raft-design #776 / #777): one write each,
    // with the menu's analytics. Done and Unfollow take the row out of the list, so on every route they
    // wait out the swipe's Undo toast (web #12107, Raft DS › Feedback, "Confirming").
    fun commitRowAction(
        item: InboxItem,
        actionId: String,
        listOwnerUserId: String? = presentationAccountId.takeIf { it.isNotEmpty() },
        listOwnerServerId: String? = presentationServerId,
        fromOwnerDisposal: Boolean = false,
        clickedAtMillis: Long? = null,
        capturedCompanionArtifacts: List<InboxItem>? = null,
    ) {
        if (item.kind == InboxItemKind.Object && actionId == "done") {
            return objectRowDone(
                item = item,
                listOwnerUserId = listOwnerUserId,
                listOwnerServerId = listOwnerServerId,
                showUndoToast = !fromOwnerDisposal,
            )
        }
        if (item.kind == InboxItemKind.Object && actionId == "unfollow-object") {
            return objectRowUnfollow(item, fromOwnerDisposal = fromOwnerDisposal)
        }
        if (actionId == "pin-activity" || actionId == "unpin-activity") {
            val pinning = actionId == "pin-activity"
            val outOfView =
                activityPinFeedbackOutOfView(
                    pinnedGroupCollapsed = latestPinsUiState.collapsed,
                    isAllFilter = selectedFilter == InboxFilter.All,
                    nearTop = listState.activityNearTop(nearTopPx),
                )
            latestPinsUiState.onTogglePin(item, !pinning, outOfView)
            return
        }
        if (actionId == "done" && latestPinsUiState.pinRowFor(item.key)?.placeholder == true) {
            latestPinsUiState.onUnpinPlaceholder(item)
            return
        }
        if (actionId == "unfollow-thread") {
            return deferThreadUnfollow(item, listOwnerUserId, listOwnerServerId, fromOwnerDisposal = fromOwnerDisposal)
        }
        if (actionId == "done") {
            // One toast at a time: an end swipe's or object's toast gives way (waiting Unfollow commits first).
            swipeEndUndo = swipeEndUndo.dismiss()
            objectUndo = objectUndo.flushUnfollow { latestOnIntent(SharedActivityIntent.UnfollowObject(it)) }
            val companions =
                capturedCompanionArtifacts?.takeIf { it.isNotEmpty() }
                    ?: companionArtifactsByParentKey[item.key].orEmpty()
            val knownFrontiers =
                if (artifactTreeActive) {
                    activityKnownArtifactFrontiersForParent(item, snapshot.items)
                } else {
                    emptyMap()
                }
            applySwipeDone(
                swipeDoneUndo.swipe(
                    item = item,
                    listOwnerUserId = listOwnerUserId,
                    listOwnerServerId = listOwnerServerId,
                    clickedAtMillis = clickedAtMillis ?: panelClock(),
                    companionArtifacts = companions,
                    knownArtifactFrontiers = knownFrontiers,
                ),
                trigger = if (fromOwnerDisposal) ActivityDoneCommitTrigger.PageHidden else ActivityDoneCommitTrigger.NextRow,
            )
            return
        }
        if (actionId == "toggle-read") {
            val unreadCompanions = companionArtifactsByParentKey[item.key].orEmpty().filter { it.unreadCount > 0 }
            if (item.showsUnread || unreadCompanions.isNotEmpty()) {
                if (item.showsUnread) {
                    val write = activityRowActionWrite(item, actionId)
                    write.markAction?.let(RaftProductEvents::activityMark)
                    runSwipeEndCommand(write.command)
                } else {
                    RaftProductEvents.activityMark(RaftActivityMarkAction.Read)
                }
                unreadCompanions.forEach { art ->
                    latestOnIntent(SharedActivityIntent.MarkRead(art, fromOpen = false))
                }
                return
            }
        }
        val write = activityRowActionWrite(item, actionId)
        write.markAction?.let(RaftProductEvents::activityMark)
        runSwipeEndCommand(write.command)
    }
    fun commitPendingRowExit(pending: ActivityPendingRowExit, fromOwnerDisposal: Boolean = false) {
        commitRowAction(
            item = pending.item,
            actionId = pending.actionId,
            listOwnerUserId = pending.listOwnerUserId,
            listOwnerServerId = pending.listOwnerServerId,
            fromOwnerDisposal = fromOwnerDisposal,
            clickedAtMillis = pending.clickedAtMillis,
            capturedCompanionArtifacts = pending.companionArtifacts.takeIf { it.isNotEmpty() },
        )
    }
    fun completePendingRowExit(key: String) {
        val (nextExits, pending) = pendingRowExits.complete(key)
        pendingRowExits = nextExits
        if (pending != null) commitPendingRowExit(pending)
    }
    fun flushAllPendingForOwnerChange() {
        val (clearedExits, flushedExits) = pendingRowExits.flushAll()
        pendingRowExits = clearedExits
        flushedExits.forEach { pending -> commitPendingRowExit(pending, fromOwnerDisposal = true) }
        // Leaving: a waiting Unfollow is sent now rather than lost; a Done already stands.
        objectUndo = objectUndo.flushUnfollow { latestOnIntent(SharedActivityIntent.UnfollowObject(it)) }
        if (swipeDoneUndo.pending != null) {
            applySwipeDone(swipeDoneUndo.flush(), ActivityDoneCommitTrigger.PageHidden)
        }
        swipeEndUndo = swipeEndUndo.dismiss()
        effectiveSwipeHost.close()
    }
    fun startSwipeDone(renderedItemKey: String): Boolean {
        if (pendingRowExits.isExiting(renderedItemKey)) return false
        val currentItem = committedRowItem(renderedItemKey) ?: return false
        val companions = companionArtifactsByParentKey[currentItem.key].orEmpty()
        pendingRowExits =
            pendingRowExits.start(
                item = currentItem,
                actionId = "done",
                mode = ActivityRowExitMode.Swipe,
                ownerIdentity = renderedPresentationOwnerIdentity,
                listOwnerUserId = presentationAccountId.takeIf { it.isNotEmpty() },
                listOwnerServerId = presentationServerId,
                clickedAtMillis = panelClock(),
                companionArtifacts = companions,
            )
        return true
    }
    fun startSwipeEndExit(renderedItemKey: String, action: ActivitySwipeEndAction): Boolean {
        if (pendingRowExits.isExiting(renderedItemKey)) return false
        val currentItem = committedRowItem(renderedItemKey) ?: return false
        val liveAction = currentItem.activitySwipeEndAction(channelMute?.mutedByChannelId.orEmpty()) ?: return false
        if (liveAction != action || !activitySwipeEndActionRemovesRow(liveAction)) return false
        pendingRowExits =
            pendingRowExits.start(
                item = currentItem,
                actionId = liveAction.menuActionId,
                mode = ActivityRowExitMode.Swipe,
                ownerIdentity = renderedPresentationOwnerIdentity,
                listOwnerUserId = presentationAccountId.takeIf { it.isNotEmpty() },
                listOwnerServerId = presentationServerId,
            )
        return true
    }
    // The swipe's Unfollow / Mute Activity button: Unfollow was captured at gesture commit into
    // pendingRowExits and finishes via completePendingRowExit; Mute writes immediately with Undo
    // (and must never prematurely commit a same-frame Done exit on the same row).
    fun finishSwipeEnd(renderedItemKey: String, action: ActivitySwipeEndAction) {
        if (activitySwipeEndActionRemovesRow(action)) {
            if (pendingRowExits.isExiting(renderedItemKey)) {
                completePendingRowExit(renderedItemKey)
            }
            return
        }
        if (pendingRowExits.isExiting(renderedItemKey)) return
        val currentItem = committedRowItem(renderedItemKey) ?: return
        val liveAction = currentItem.activitySwipeEndAction(channelMute?.mutedByChannelId.orEmpty()) ?: return
        if (liveAction != action) return
        // One toast at a time: a waiting Done or Unfollow is committed now rather than lost.
        objectUndo = objectUndo.flushUnfollow { latestOnIntent(SharedActivityIntent.UnfollowObject(it)) }
        if (swipeDoneUndo.pending != null) {
            applySwipeDone(swipeDoneUndo.flush(), ActivityDoneCommitTrigger.NextRow)
        }
        runSwipeEndCommand(activitySwipeEndApplyCommand(currentItem, liveAction))
        swipeEndUndo = swipeEndUndo.swipe(currentItem, liveAction)
    }
    // raft-design #793: the swipe toward the end marks the row read, or unread when it is read, through
    // the menu's Mark as read / unread write and analytics. No toast, no Undo: the row stays in place
    // (in Unread too: the store keeps a row read this visit listed until the user moves on), and
    // swiping again switches it back.
    fun swipeRowToggleRead(renderedItemKey: String) {
        if (pendingRowExits.isExiting(renderedItemKey)) return
        val currentItem = committedRowItem(renderedItemKey) ?: return
        val unreadCompanions = companionArtifactsByParentKey[currentItem.key].orEmpty().filter { it.unreadCount > 0 }
        if (currentItem.activitySwipeStartButton(hasUnreadAttachedArtifacts = unreadCompanions.isNotEmpty()) == null) return
        if (currentItem.showsUnread || unreadCompanions.isNotEmpty()) {
            RaftProductEvents.activityMark(RaftActivityMarkAction.Read)
            if (currentItem.showsUnread) {
                latestOnIntent(SharedActivityIntent.MarkRead(currentItem, fromOpen = false))
            }
            unreadCompanions.forEach { art ->
                latestOnIntent(SharedActivityIntent.MarkRead(art, fromOpen = false))
            }
            return
        }
        RaftProductEvents.activityMark(activityReadToggleMarkAction(currentItem))
        latestOnIntent(activityReadToggleIntent(currentItem))
    }
    fun runRowAction(item: InboxItem, actionId: String) {
        val clickedAtMillis = if (actionId == "done") panelClock() else null
        if (activityRowActionRemovesRow(actionId)) {
            val visibleInList = listState.layoutInfo.visibleItemsInfo.any { info -> info.key == item.key }
            if (pendingRowExits.isExiting(item.key)) {
                if (!visibleInList) completePendingRowExit(item.key)
                return
            }
            if (item.key in lazyItemKeys && visibleInList) {
                val companions = if (actionId == "done") companionArtifactsByParentKey[item.key].orEmpty() else emptyList()
                pendingRowExits =
                    pendingRowExits.start(
                        item = item,
                        actionId = actionId,
                        mode = ActivityRowExitMode.Collapse,
                        ownerIdentity = renderedPresentationOwnerIdentity,
                        listOwnerUserId = presentationAccountId.takeIf { it.isNotEmpty() },
                        listOwnerServerId = presentationServerId,
                        clickedAtMillis = clickedAtMillis,
                        companionArtifacts = companions,
                    )
                return
            }
        }
        commitRowAction(item, actionId, clickedAtMillis = clickedAtMillis)
    }
    // A screen-reader action on a rendered row: resolved against the live row like a tap, and only while
    // the row still offers it (its menu would list it). Screen-reader custom actions are not recorded in
    // activity_action_selected (Nova, #proj-mobile:7e5fdb23).
    fun runLiveRowAction(
        renderedItemKey: String,
        actionId: String,
        onBeforeRun: (() -> Unit)? = null,
    ) {
        if (pendingRowExits.isExiting(renderedItemKey)) return
        val currentItem = committedRowItem(renderedItemKey) ?: return
        val allowedActions =
            activityContextMenuActionIds(
                item = currentItem,
                mutedByChannelId = channelMute?.mutedByChannelId.orEmpty(),
                activityPinsEnabled = latestPinsUiState.enabled,
                isPinned = latestPinsUiState.isPinned(currentItem),
            )
        if (actionId !in allowedActions) return
        onBeforeRun?.invoke()
        effectiveSwipeHost.close()
        runRowAction(currentItem, actionId)
    }
    fun accessibilityRowAction(renderedItemKey: String, actionId: String) {
        runLiveRowAction(renderedItemKey, actionId)
    }
    // The row's Done button (web InboxRowDone: on hover with a mouse or trackpad, at rest in the wide layout by touch):
    // the menu's Done, with the same Undo toast, as on the web; recorded as row_button before the outcome write.
    fun rowDoneButton(renderedItemKey: String) {
        runLiveRowAction(renderedItemKey, "done") {
            RaftProductEvents.activityActionSelected(RaftActivityAction.Done, RaftActivityActionSurface.RowButton)
        }
    }
    fun undoSwipeEnd(token: Long) {
        val transition = swipeEndUndo.undo(token)
        swipeEndUndo = transition.state
        transition.reverse?.let { swiped -> runSwipeEndCommand(activitySwipeEndUndoCommand(swiped.item, swiped.action)) }
    }
    val swipeDonePendingToken = swipeDoneUndo.pending?.token
    LaunchedEffect(swipeDonePendingToken) {
        val token = swipeDonePendingToken ?: return@LaunchedEffect
        delay(ActivitySwipeDoneUndoWindowMillis)
        applySwipeDone(swipeDoneUndo.expire(token), ActivityDoneCommitTrigger.ToastClosed)
    }
    // Parity with web activitySwipeActions.ts (#proj-o11y:#53): newer activity or an un-catchable
    // frontier move during the 8 s Undo wait calls the Done off immediately instead of leaving the
    // row hidden under a toast that says it is done.
    LaunchedEffect(
        snapshot.items,
        swipeDoneUndo.pending,
        visiblePinnedKeySet,
        selectedFilter,
        activityPinsUiState.enabled,
        artifactTreeActive,
        conversationList.context.mutedChannelIds,
    ) {
        val pending = swipeDoneUndo.pending ?: return@LaunchedEffect
        if (pending.action != ActivitySwipeDeferredAction.Done) return@LaunchedEffect
        val sameServer = pending.listOwnerServerId == null || pending.listOwnerServerId == presentationServerId
        if (!sameServer) return@LaunchedEffect
        if (
            activitySwipeDoneHasNewArtifactNews(
                pending = pending,
                storeItems = snapshot.items,
                pinnedKeys = visiblePinnedKeySet,
                onAll = selectedFilter == InboxFilter.All && activityPinsUiState.enabled,
                enabled = artifactTreeActive,
                mutedChannelIds = conversationList.context.mutedChannelIds,
            )
        ) {
            val nextUndo = swipeDoneUndo.undo(pending.token)
            swipeDoneUndo = nextUndo
            syncPendingDeferredHide(nextUndo.pending)
            return@LaunchedEffect
        }
        val current = snapshot.items.firstOrNull { it.key == pending.item.key } ?: return@LaunchedEffect
        val decision =
            evaluateActivitySwipeDone(pending.item, current) as? ActivitySwipeDoneDecision.CallOff
                ?: return@LaunchedEffect
        if (activitySwipeDoneOnlySystemLine(pending.item, current)) {
            applySwipeDone(swipeDoneUndo.expire(pending.token), ActivityDoneCommitTrigger.SystemLine)
            return@LaunchedEffect
        }
        reportSwipeDoneReappeared(pending, decision.cause, decision.seqChanged)
        val nextUndo = swipeDoneUndo.undo(pending.token)
        swipeDoneUndo = nextUndo
        syncPendingDeferredHide(nextUndo.pending)
    }
    val swipeEndPendingToken = swipeEndUndo.pending?.token
    LaunchedEffect(swipeEndPendingToken) {
        val token = swipeEndPendingToken ?: return@LaunchedEffect
        delay(ActivitySwipeDoneUndoWindowMillis)
        swipeEndUndo = swipeEndUndo.expire(token)
    }
    // A new account, server or filter (or leaving Activity) commits a waiting Done instead of losing it,
    // drops an Unfollow / Mute toast (its write already stands) and closes an open row.
    val objectUndoToken = objectUndo.pending?.token
    LaunchedEffect(objectUndoToken) {
        val token = objectUndoToken ?: return@LaunchedEffect
        delay(ActivitySwipeDoneUndoWindowMillis)
        objectUndo = objectUndo.expire(token) { latestOnIntent(SharedActivityIntent.UnfollowObject(it)) }
    }
    val latestFlushAllPendingForOwnerChange by rememberUpdatedState<() -> Unit> {
        flushAllPendingForOwnerChange()
    }
    DisposableEffect(effectiveSwipeHost) {
        val callback: () -> Unit = { latestFlushAllPendingForOwnerChange() }
        effectiveSwipeHost.beforeFilterChangeFlush = callback
        onDispose {
            if (effectiveSwipeHost.beforeFilterChangeFlush === callback) {
                effectiveSwipeHost.beforeFilterChangeFlush = null
            }
        }
    }
    DisposableEffect(presentationOwnerIdentity) {
        onDispose {
            // Commit any row mid-exit animation (swipe Done, swipe Unfollow, or non-swipe collapse)
            // before flushing Undo queues so leaving Activity or switching servers/filters never drops it.
            flushAllPendingForOwnerChange()
        }
    }
    // Switching away from the Activity tab (keep-alive inactive) or backgrounding the app commits a
    // waiting Done/Unfollow (parity with web visibilitychange/pagehide) and closes any open swipe row or menu.
    LaunchedEffect(active, appForeground) {
        if (!active || !appForeground) {
            if (swipeDoneUndo.pending != null || pendingRowExits.exitingByKey.isNotEmpty() || objectUndo.pending != null) {
                flushAllPendingForOwnerChange()
            } else {
                effectiveSwipeHost.close()
            }
            if (activeMenuItem != null) activeMenuItem = null
        }
    }
    // The open row left the list (Done, a filter, a refresh): nothing stays open, nor holds Back.
    // Any exiting row dropped from the list is committed rather than discarded so Done/Unfollow is never lost.
    LaunchedEffect(lazyItemKeys) {
        effectiveSwipeHost.updateOpenRow(effectiveSwipeHost.openRow.retain(lazyItemKeys))
        val (retainedExits, droppedExits) = pendingRowExits.retainOrCommitDropped(lazyItemKeys)
        if (retainedExits != pendingRowExits) pendingRowExits = retainedExits
        droppedExits.forEach(::commitPendingRowExit)
    }
    // Scrolling the list closes the open row.
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (scrolling && effectiveSwipeHost.openRow.key != null) effectiveSwipeHost.close()
            }
    }
    // System Back closes an open row first (AGENTS.md Kuikly Back Handling Rule); the row menu, composed
    // later, still wins while it is up.
    RaftBackHandler(enabled = active && effectiveSwipeHost.openRow.key != null, label = "activity-swipe-row-open") {
        effectiveSwipeHost.close()
    }
    // The pointerInput coroutine deliberately keeps the callback from its DOWN generation. Read
    // the backing MutableState objects at commit time so the old callback sees an order change
    // immediately, even before the next recomposition updates or cancels its pointerInput node.
    val listContainerModifier =
        if (ownsOutsideDismiss) {
            effectiveSwipeHost.geometry
                .trackPanel(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite))
                .activitySwipeCloseOnOutsideDown(
                    geometry = effectiveSwipeHost.geometry,
                    openRow = { effectiveSwipeHost.openRow },
                    onChange = { effectiveSwipeHost.updateOpenRow(it) },
                )
        } else {
            Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)
        }
    Box(modifier = listContainerModifier) {
        val pullMode = rememberRaftRealtimePagePullToRefreshMode()
        RaftPullToRefresh(
            isRefreshing = pullRefreshing,
            onRefresh = { onIntent(SharedActivityIntent.PullRefresh) },
            modifier = Modifier.fillMaxSize(),
            enabled = pullMode.enabled,
            silent = pullMode.silent,
            onSilentRefresh = { onIntent(SharedActivityIntent.SilentPull) },
            onPullIgnored = ::logActivityPullIgnored,
        ) {
            // A touch while the list still flings only stops it: neither a row's swipe nor the filter
            // pager takes that gesture (artin, #proj-mobile:34aed863; iOS / RecyclerView behaviour).
            val listScrolling = remember(listState) { { listState.isScrollInProgress } }
            val latestCompletePendingRowExit by rememberUpdatedState<(String) -> Unit> { key ->
                completePendingRowExit(key)
            }
            val rowLayout = activityRowLayout
            CompositionLocalProvider(LocalRaftScrollInProgress provides listScrolling) {
                LazyColumn(
                    state = listState,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .raftHoldsHorizontalDragsWhileScrolling(listScrolling)
                            // web inbox scroller `py-1` and the list's own `py-1 gap-0.5`: 8dp above the first
                            // row, rows 2dp apart with no line between them, on a phone as on the wide layout.
                            .padding(top = rowLayout.listTop),
                    verticalArrangement = Arrangement.spacedBy(rowLayout.rowGap),
                ) {
                    if (showPinnedGroup) {
                        activityPinnedGroupItems(
                            pins = visiblePins,
                            collapsed = activityPinsUiState.collapsed,
                            onCollapsedChange = activityPinsUiState.onCollapsedChange,
                            expanded = activityPinsUiState.expanded,
                            onExpandedChange = activityPinsUiState.onExpandedChange,
                            onReorder = activityPinsUiState.onReorder,
                            onDragStarted = {
                                activeMenuItem = null
                                effectiveSwipeHost.close()
                            },
                            background = RaftColor.SurfaceWhite,
                            horizontalPadding = rowLayout.contentEdge,
                            rowGap = rowLayout.rowGap,
                        ) { pin, pinModifier, isDragging ->
                            val item = pin.item
                            val baseModel =
                                remember(item, conversationList, selectedFilter, senderProfiles, dmPeerNames) {
                                    item.activityConversationRowModel(
                                        context = conversationList.context,
                                        selectedFilter = selectedFilter,
                                        senderProfiles = senderProfiles,
                                        dmPeerNames = dmPeerNames,
                                        dmPeersByPeerId = conversationList.dmPeersByPeerId,
                                    )
                                }
                            val model =
                                rememberActivityRowChannelOverlay(
                                    item = item,
                                    model = baseModel,
                                    serverId = conversationList.context.serverId ?: presentationServerId,
                                    serverPublicPageLive = conversationList.context.serverPublicPageLive,
                                )
                            val pinnedAttached = pinnedArtifactAttachments[item.key]
                            val pinnedVisibleArtifacts = pinnedAttached?.artifacts.orEmpty()
                            val pinnedSelectedArtifactKey =
                                selectedItemKey?.takeIf { key -> pinnedVisibleArtifacts.any { it.key == key } }
                            ActivityConversationListRow(
                                item = item,
                                model = model,
                                divider = false,
                                selected = selectedItemKey == item.key,
                                menuOpen = activeMenuItem?.key == item.key,
                                timeContext = timeContext,
                                agentStatusResolver = conversationList.agentStatusResolver,
                                canMarkDone = item.activityShowsDoneAction(),
                                openGestureKey =
                                    remember(item, renderedPresentationGeneration, renderedPresentationOwnerIdentity) {
                                        "pinned:${item.activityOpenGestureKey(renderedPresentationGeneration, renderedPresentationOwnerIdentity)}"
                                    },
                                captureMenuAnchor = !listState.isScrollInProgress && !isDragging,
                                onOpen = { if (!isDragging) openRow(item.key) },
                                onPressed = { if (!isDragging && !pin.placeholder) prewarmPressedRow(item.key) },
                                onOpenMenu = { anchor -> if (!isDragging) openRowMenu(item.key, anchor) },
                                onSwipeDoneStart = if (pin.placeholder) null else ({ startSwipeDone(item.key) }),
                                onSwipeDone = {
                                    if (pin.placeholder) {
                                        latestPinsUiState.onUnpinPlaceholder(item)
                                    } else {
                                        completePendingRowExit(item.key)
                                    }
                                },
                                onRowDone = {
                                    if (pin.placeholder) {
                                        latestPinsUiState.onUnpinPlaceholder(item)
                                    } else {
                                        rowDoneButton(item.key)
                                    }
                                },
                                swipeEndAction = if (pin.placeholder) null else item.activitySwipeEndAction(channelMute?.mutedByChannelId.orEmpty()),
                                onSwipeEndStart = { action -> startSwipeEndExit(item.key, action) },
                                onSwipeEndAction = { action -> finishSwipeEnd(item.key, action) },
                                onSwipeToggleRead = if (pin.placeholder) null else ({ swipeRowToggleRead(item.key) }),
                                accessibilityActionIds =
                                    activityContextMenuActionIds(
                                        item = item,
                                        mutedByChannelId = channelMute?.mutedByChannelId.orEmpty(),
                                        activityPinsEnabled = activityPinsUiState.enabled,
                                        isPinned = true,
                                    ),
                                onAccessibilityAction = { actionId -> accessibilityRowAction(item.key, actionId) },
                                swipeOpenSide = effectiveSwipeHost.openRow.openSide(item.key),
                                onSwipeOpenChange = { side ->
                                    effectiveSwipeHost.updateOpenRow(
                                        if (active || side == null) {
                                            effectiveSwipeHost.openRow.change(item.key, side)
                                        } else {
                                            effectiveSwipeHost.openRow.close()
                                        }
                                    )
                                },
                                onSwipeOpenRowPlaced = { coords -> effectiveSwipeHost.geometry.onOpenRowPlaced(item.key, coords) },
                                swipeStateKey = "pinned|$renderedPresentationOwnerIdentity|${item.key}",
                                exiting = pendingRowExits.isCollapseExiting(item.key, renderedPresentationOwnerIdentity),
                                onExitCollapsed = { completePendingRowExit(item.key) },
                                onInFlightExitDisposed = { completePendingRowExit(item.key) },
                                layout = rowLayout,
                                dated = true,
                                placeholder = pin.placeholder,
                                attachedArtifacts = pinnedVisibleArtifacts,
                                effectiveRowTime = pinnedAttached?.sortAt?.takeIf(String::isNotBlank),
                                selectedArtifactKey = pinnedSelectedArtifactKey,
                                artifactSenderProfiles = senderProfiles,
                                artifactJointChannelIds = conversationList.context.jointChannelIds,
                                suppressAttachedMentionMarker = selectedFilter == InboxFilter.Mentions,
                                onOpenArtifact = if (pinnedVisibleArtifacts.isNotEmpty()) ({ art -> if (!isDragging) openArtifactItem(art) }) else null,
                                onOpenArtifactMenu = if (pinnedVisibleArtifacts.isNotEmpty()) ({ art, anchor -> if (!isDragging) openArtifactMenu(art, anchor) }) else null,
                                modifier = pinModifier.testTag("inbox-pinned-row"),
                            )
                        }
                    }
                    // One compact row per conversation (web ThreadsInbox `layout="list"`).
                    // TODO(dark-mode): these rows paint with RaftTheme.colors (foreground, lineHairline, infoSoft)
                    // over the panel's fixed RaftColor.SurfaceWhite background; migrate the panel surface to a
                    // theme token with the rest of Activity's dark-mode pass.
                    conversationListEntries.forEach { entry ->
                        when (entry) {
                            // On the panel's own surface, so no row shows through the stuck heading.
                            is ActivityConversationListEntry.DayHeading ->
                                activityDayHeadingItem(
                                    if (showPinnedGroup && entry.first) entry.copy(first = false) else entry,
                                    RaftColor.SurfaceWhite,
                                    horizontalPadding = rowLayout.contentEdge,
                                )
                            is ActivityConversationListEntry.Row -> item(key = entry.key, contentType = "activity_row") {
                                val item = entry.item
                                // Guarantees zero-drop even if LazyColumn disposes a collapsing row on the
                                // same frame before ActivitySwipeActionsBox recomposes with exiting = true.
                                DisposableEffect(item.key) {
                                    onDispose {
                                        latestCompletePendingRowExit(item.key)
                                    }
                                }
                                val baseModel =
                                    remember(item, conversationList, selectedFilter, senderProfiles, dmPeerNames) {
                                        item.activityConversationRowModel(
                                            context = conversationList.context,
                                            selectedFilter = selectedFilter,
                                            senderProfiles = senderProfiles,
                                            dmPeerNames = dmPeerNames,
                                            dmPeersByPeerId = conversationList.dmPeersByPeerId,
                                        )
                                    }
                                val model =
                                    rememberActivityRowChannelOverlay(
                                        item = item,
                                        model = baseModel,
                                        serverId = conversationList.context.serverId ?: presentationServerId,
                                        serverPublicPageLive = conversationList.context.serverPublicPageLive,
                                    )
                                val rowSelectedArtifactKey =
                                    selectedItemKey?.takeIf { key -> entry.attachedArtifacts.any { it.key == key } }
                                ActivityConversationListRow(
                                    item = item,
                                    model = model,
                                    divider = entry.divider,
                                    selected = selectedItemKey == item.key,
                                    menuOpen = activeMenuItem?.key == item.key,
                                    timeContext = timeContext,
                                    agentStatusResolver = conversationList.agentStatusResolver,
                                    canMarkDone = item.activityShowsDoneAction(),
                                    openGestureKey =
                                        remember(item, renderedPresentationGeneration, renderedPresentationOwnerIdentity) {
                                            item.activityOpenGestureKey(
                                                presentationGeneration = renderedPresentationGeneration,
                                                presentationOwnerIdentity = renderedPresentationOwnerIdentity,
                                            )
                                        },
                                    captureMenuAnchor = !listState.isScrollInProgress,
                                    onOpen = { openRow(item.key) },
                                    onPressed = { prewarmPressedRow(item.key) },
                                    onOpenMenu = { anchor -> openRowMenu(item.key, anchor) },
                                    onSwipeDoneStart = { startSwipeDone(item.key) },
                                    onSwipeDone = { completePendingRowExit(item.key) },
                                    onRowDone = { rowDoneButton(item.key) },
                                    swipeEndAction = item.activitySwipeEndAction(channelMute?.mutedByChannelId.orEmpty()),
                                    onSwipeEndStart = { action -> startSwipeEndExit(item.key, action) },
                                    onSwipeEndAction = { action -> finishSwipeEnd(item.key, action) },
                                    onSwipeToggleRead = { swipeRowToggleRead(item.key) },
                                    accessibilityActionIds =
                                        activityContextMenuActionIds(
                                            item = item,
                                            mutedByChannelId = channelMute?.mutedByChannelId.orEmpty(),
                                            activityPinsEnabled = activityPinsUiState.enabled,
                                            isPinned = activityPinsUiState.isPinned(item),
                                        ),
                                    onAccessibilityAction = { actionId -> accessibilityRowAction(item.key, actionId) },
                                    swipeOpenSide = effectiveSwipeHost.openRow.openSide(item.key),
                                    onSwipeOpenChange = { side ->
                                        effectiveSwipeHost.updateOpenRow(
                                            if (active || side == null) {
                                                effectiveSwipeHost.openRow.change(item.key, side)
                                            } else {
                                                effectiveSwipeHost.openRow.close()
                                            }
                                        )
                                    },
                                    onSwipeOpenRowPlaced = { coords -> effectiveSwipeHost.geometry.onOpenRowPlaced(item.key, coords) },
                                    swipeStateKey = "$renderedPresentationOwnerIdentity|${item.key}",
                                    exiting = pendingRowExits.isCollapseExiting(item.key, renderedPresentationOwnerIdentity),
                                    onExitCollapsed = { completePendingRowExit(item.key) },
                                    onInFlightExitDisposed = { completePendingRowExit(item.key) },
                                    layout = rowLayout,
                                    attachedArtifacts = entry.attachedArtifacts,
                                    effectiveRowTime = entry.effectiveRowTime,
                                    selectedArtifactKey = rowSelectedArtifactKey,
                                    artifactSenderProfiles = senderProfiles,
                                    artifactJointChannelIds = conversationList.context.jointChannelIds,
                                    suppressAttachedMentionMarker = selectedFilter == InboxFilter.Mentions,
                                    onOpenArtifact = if (entry.attachedArtifacts.isNotEmpty()) ::openArtifactItem else null,
                                    onOpenArtifactMenu = if (entry.attachedArtifacts.isNotEmpty()) ::openArtifactMenu else null,
                                    modifier = Modifier.testTag("inbox-row"),
                                )
                            }
                            is ActivityConversationListEntry.ArtifactHome -> item(key = entry.key, contentType = "activity_artifact_home_row") {
                                val homeEntry = entry.entry
                                val homeSelectedArtifactKey =
                                    selectedItemKey?.takeIf { key -> homeEntry.artifacts.any { it.key == key } }
                                val syntheticKey =
                                    if (homeEntry.home.kind == "dm") "dm:${homeEntry.home.channelId}" else "channel:${homeEntry.home.channelId}"
                                ActivityArtifactHomeRow(
                                    entry = homeEntry,
                                    context = conversationList.context,
                                    selectedFilter = selectedFilter,
                                    senderProfiles = senderProfiles,
                                    dmPeerNames = dmPeerNames,
                                    divider = entry.divider,
                                    selected = selectedItemKey == syntheticKey,
                                    selectedArtifactKey = homeSelectedArtifactKey,
                                    menuOpen = activeMenuItem?.key == syntheticKey && activeMenuArtifactHomeCompanions.isNotEmpty(),
                                    timeContext = timeContext,
                                    agentStatusResolver = conversationList.agentStatusResolver,
                                    openGestureKey = "artifact-home:${homeEntry.key}|owner:$renderedPresentationOwnerIdentity|presentation:$renderedPresentationGeneration",
                                    captureMenuAnchor = !listState.isScrollInProgress,
                                    onOpenHome = {
                                        val synthetic = homeEntry.home.toSyntheticConversationItem(homeEntry.sortAt)
                                        selectedItemKey = synthetic.key
                                        onOpenItem(synthetic)
                                    },
                                    onOpenHomeMenu = { anchor -> openArtifactHomeMenu(homeEntry, anchor) },
                                    onOpenArtifact = ::openArtifactItem,
                                    onOpenArtifactMenu = ::openArtifactMenu,
                                    onDoneArtifacts = { objectGroupDone(homeEntry.artifacts) },
                                    swipeOpenSide = effectiveSwipeHost.openRow.openSide(homeEntry.key),
                                    onSwipeOpenChange = { side ->
                                        effectiveSwipeHost.updateOpenRow(
                                            if (active || side == null) {
                                                effectiveSwipeHost.openRow.change(homeEntry.key, side)
                                            } else {
                                                effectiveSwipeHost.openRow.close()
                                            }
                                        )
                                    },
                                    onSwipeOpenRowPlaced = { coords -> effectiveSwipeHost.geometry.onOpenRowPlaced(homeEntry.key, coords) },
                                    swipeStateKey = "$renderedPresentationOwnerIdentity|${homeEntry.key}",
                                    layout = rowLayout,
                                )
                            }
                        }
                    }
                    if (showLoadMoreFooter) {
                        item(key = ACTIVITY_LOAD_MORE_ROW_KEY) {
                            val shouldRequest = activityShouldRequestLoadMore(
                                hasMore = snapshot.hasMore,
                                refreshing = refreshing,
                                loadingMore = loadingMore,
                                loadMoreErrorCode = loadMoreErrorCode
                            )
                            // The footer is the tail sentinel. Entering composition is a stronger and
                            // more portable signal than observing LazyList layoutInfo: the latter did not
                            // emit on the affected Kuikly/Android build, leaving the user at the end of
                            // the first page with neither a request nor failure feedback (task #539).
                            // Keep page appends stable so one composed footer cannot cascade through every
                            // remaining page. A refresh is different: it replaces the appended tail with
                            // the first page while this keyed footer can remain composed. Re-key on the
                            // refresh lifecycle so its terminal transition can request the lost tail again.
                            LaunchedEffect(refreshing) {
                                if (shouldRequest) {
                                    latestOnIntent(SharedActivityIntent.LoadMore)
                                }
                            }
                            when (activityLoadMoreFooterMode(loadingMore, loadMoreErrorCode)) {
                                ActivityLoadMoreFooterMode.Sentinel -> Spacer(Modifier.fillMaxWidth().height(1.dp))
                                ActivityLoadMoreFooterMode.Loading -> SharedActivityLoadingMoreRow()
                                ActivityLoadMoreFooterMode.Retry ->
                                    SharedActivityLoadMoreRetryRow(onClick = { onIntent(SharedActivityIntent.LoadMore) })
                            }
                        }
                    }
                    item { Spacer(Modifier.height(bottomContentPadding)) }
                }
            }
        }
        if (stableOrderEnabled && updateTracking.pendingCount > 0) {
            // web `thread.newUpdates`: a 32dp outline button.
            RaftButton(
                text = stringResource(
                    if (updateTracking.pendingCount == 1) Res.string.activity_updates_one else Res.string.activity_updates_many,
                    updateTracking.pendingCount
                ),
                onClick = {
                    // Retire exactly the snapshot represented by this button
                    // before scrolling. A later realtime arrival gets its own
                    // marker and remains actionable; animation completion never
                    // clears work that arrived after this click.
                    updateTracking = updateTracking.consumePending()
                    newActivityAboveKeys = emptySet()
                    presentationGeneration =
                        activityNextPresentationGeneration(
                            currentGeneration = presentationGeneration,
                            presentedItems = presentedItems,
                            nextPresentedItems = snapshot.items
                        )
                    presentedItems = snapshot.items
                    revealRequest += 1
                    savePresentation()
                },
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).testTag(ActivityNewUpdatesPillTag),
            )
        } else if (newActivityAboveCount > 0) {
            // Task #47: newer rows landed above a reader who had already scrolled;
            // the viewport stays theirs until they tap (explicit viewport replacement).
            // web `thread.newUpdates`: the count of those rows not seen yet.
            RaftButton(
                text = stringResource(
                    if (newActivityAboveCount == 1) Res.string.activity_updates_one else Res.string.activity_updates_many,
                    newActivityAboveCount
                ),
                onClick = {
                    newActivityAboveKeys = emptySet()
                    revealRequest += 1
                },
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).testTag(ActivityNewUpdatesPillTag),
            )
        }
        swipeDoneUndo.pending?.let { pending ->
            RaftToast(
                title =
                    when (pending.action) {
                        ActivitySwipeDeferredAction.Done -> stringResource(Res.string.activity_list_marked_done)
                        // raft-design responsive.md › Touch screens: the toast names the conversation.
                        ActivitySwipeDeferredAction.Unfollow -> {
                            val targetChannelId =
                                if (pending.item.kind == InboxItemKind.Thread) {
                                    pending.item.parentChannelId?.value ?: pending.item.channelId.value
                                } else {
                                    pending.item.channelId.value
                                }
                            val serverLounge = pending.item.loungeAgent
                            val contextLounge = conversationList.context.loungesByChannelId[targetChannelId]
                            val resolvedLoungeTitle =
                                resolveActivityLoungeTitle(
                                    serverLounge = serverLounge,
                                    contextLounge = contextLounge,
                                    loungesByChannelId = conversationList.context.loungesByChannelId,
                                    senderProfiles = senderProfiles,
                                    liveAgentNamesById = conversationList.context.liveAgentNamesById,
                                )
                            stringResource(
                                Res.string.activity_swipe_unfollowed_thread,
                                pending.item.activitySwipeConversationLabel(
                                    resolvedLoungeTitle = resolvedLoungeTitle,
                                    senderProfiles = senderProfiles,
                                    liveAgentNamesById = conversationList.context.liveAgentNamesById,
                                ),
                            )
                        }
                    },
                actionLabel = stringResource(Res.string.common_undo),
                onAction = {
                    if (pending.action == ActivitySwipeDeferredAction.Done && swipeDoneUndo.pending?.token == pending.token) {
                        reportSwipeDoneReappeared(pending, ActivityReappearCause.Undo, ActivitySeqChange.None)
                    }
                    if (pending.action == ActivitySwipeDeferredAction.Unfollow) {
                        latestOnIntent(SharedActivityIntent.ProjectThreadUnfollow(pending.item, HomeThreadUnfollowPhase.Restored))
                    }
                    val nextUndo = swipeDoneUndo.undo(pending.token)
                    swipeDoneUndo = nextUndo
                    syncPendingDeferredHide(nextUndo.pending)
                },
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = bottomContentPadding + 8.dp),
            )
        }
        objectUndo.pending?.let { pending ->
            val title = pending.item.activityObject?.title?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.artifacts_activity_untitled)
            RaftToast(
                title =
                    when (pending.action) {
                        ActivityObjectUndoAction.Done -> stringResource(Res.string.activity_list_marked_done)
                        ActivityObjectUndoAction.Unfollow -> stringResource(Res.string.activity_unfollowed_artifact, title)
                    },
                actionLabel = stringResource(Res.string.common_undo),
                onAction = {
                    objectUndo =
                        objectUndo.undo(pending.token) { undone ->
                            swipeDoneUndo = swipeDoneUndo.doneUndone(undone.key)
                            latestOnIntent(SharedActivityIntent.UndoObjectDone(undone))
                            val restore = pendingObjectPinRestore[undone.key]
                            if (restore != null) {
                                pendingObjectPinRestore = pendingObjectPinRestore - undone.key
                                restore.invoke()
                            }
                        }
                },
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = bottomContentPadding + 8.dp),
            )
        }
        swipeEndUndo.pending?.let { pending ->
            // raft-design responsive.md › Touch screens: the toast says what the button did, naming the conversation.
            val dmChannelId =
                if (pending.item.kind == InboxItemKind.Thread) {
                    pending.item.parentChannelId?.value ?: pending.item.channelId.value
                } else {
                    pending.item.channelId.value
                }
            val resolvedDmPeerName =
                conversationList.context.dmPeersByChannelId[dmChannelId]?.displayName?.takeIf { it.isNotBlank() }
                    ?: dmPeerNames[dmChannelId]?.takeIf { it.isNotBlank() }
            val serverLounge = pending.item.loungeAgent
            val contextLounge = conversationList.context.loungesByChannelId[dmChannelId]
            val resolvedLoungeTitle =
                resolveActivityLoungeTitle(
                    serverLounge = serverLounge,
                    contextLounge = contextLounge,
                    loungesByChannelId = conversationList.context.loungesByChannelId,
                    senderProfiles = senderProfiles,
                    liveAgentNamesById = conversationList.context.liveAgentNamesById,
                )
            val conversation =
                pending.item.activitySwipeConversationLabel(
                    resolvedDmPeerName = resolvedDmPeerName,
                    resolvedLoungeTitle = resolvedLoungeTitle,
                    senderProfiles = senderProfiles,
                    liveAgentNamesById = conversationList.context.liveAgentNamesById,
                )
            RaftToast(
                title =
                    when (pending.action) {
                        ActivitySwipeEndAction.UnfollowThread -> stringResource(Res.string.activity_swipe_unfollowed_thread, conversation)
                        ActivitySwipeEndAction.MuteActivity -> stringResource(Res.string.activity_swipe_muted_activity, conversation)
                    },
                actionLabel = stringResource(Res.string.common_undo),
                onAction = { undoSwipeEnd(pending.token) },
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, bottom = bottomContentPadding + 8.dp),
            )
        }
        activeMenuItem?.let { item ->
            val resolvedMenuAnchor = menuAnchor ?: return@let
            val mutedByChannelId = channelMute?.mutedByChannelId.orEmpty()
            val isPinned = activityPinsUiState.isPinned(item)
            val isArtifactHomeMenu = activeMenuArtifactHomeCompanions.isNotEmpty()
            val hasUnreadAttachedArtifacts =
                if (isArtifactHomeMenu) {
                    activeMenuArtifactHomeCompanions.any { it.unreadCount > 0 }
                } else {
                    companionArtifactsByParentKey[item.key].orEmpty().any { it.unreadCount > 0 }
                }
            val actionIds =
                activityContextMenuActionIds(
                    item = item,
                    mutedByChannelId = mutedByChannelId,
                    activityPinsEnabled = activityPinsUiState.enabled,
                    isPinned = isPinned,
                    hideDone = activeMenuHideDone,
                    headerOnlyArtifactHome = isArtifactHomeMenu,
                    hasUnreadAttachedArtifacts = hasUnreadAttachedArtifacts,
                )
            val labels =
                actionIds.associateWith { actionId ->
                    activityRowActionLabel(item, actionId, hasUnreadAttachedArtifacts = hasUnreadAttachedArtifacts)
                }
            RaftBaseMenuOverlay(
                anchor = resolvedMenuAnchor,
                items =
                    activityContextMenuItems(
                        item = item,
                        mutedByChannelId = mutedByChannelId,
                        activityPinsEnabled = activityPinsUiState.enabled,
                        isPinned = isPinned,
                        hideDone = activeMenuHideDone,
                        headerOnlyArtifactHome = isArtifactHomeMenu,
                        hasUnreadAttachedArtifacts = hasUnreadAttachedArtifacts,
                    ) { actionId -> labels.getValue(actionId) },
                selectedId = "",
                onDismiss = {
                    activeMenuItem = null
                    activeMenuHideDone = false
                    activeMenuArtifactHomeCompanions = emptyList()
                },
                onSelect = { id ->
                    activityRowMenuProductAction(item, id, hasUnreadAttachedArtifacts = hasUnreadAttachedArtifacts)?.let { action ->
                        RaftProductEvents.activityActionSelected(action, RaftActivityActionSurface.RowMenu)
                    }
                    if (isArtifactHomeMenu && id == "done") {
                        objectGroupDone(activeMenuArtifactHomeCompanions)
                    } else if (isArtifactHomeMenu && id == "toggle-read") {
                        RaftProductEvents.activityMark(RaftActivityMarkAction.Read)
                        activeMenuArtifactHomeCompanions
                            .filter { it.unreadCount > 0 }
                            .forEach { art -> latestOnIntent(SharedActivityIntent.MarkRead(art, fromOpen = false)) }
                    } else {
                        runRowAction(item, id)
                    }
                    activeMenuItem = null
                    activeMenuHideDone = false
                    activeMenuArtifactHomeCompanions = emptyList()
                }
            )
        }
    }
}

/**
 * Activity prewarm is click-progressive: consuming row N arms only the next
 * eligible reply Thread. Warming the full tail after navigation competes with
 * the opened Thread's foreground work, especially while confirming a send.
 */
internal fun activityReplyThreadPrewarmNextAfterClick(
    items: List<InboxItem>,
    clickedKey: String,
    serverId: String
): List<ActivityReplyThreadPrewarmMarker> {
    val clickedIndex = items.indexOfFirst { item -> item.key == clickedKey }
    if (clickedIndex !in items.indices) return emptyList()
    return listOfNotNull(
        items
        .drop(clickedIndex + 1)
        .firstNotNullOfOrNull { item ->
            item.takeIf { it.unreadCount > 0 }?.toReplyThreadPrewarmMarker(serverId)
        }
    )
}

/**
 * Commits an Activity row gesture only while the exact rendered order generation still owns the
 * row key. Content-only updates for the same key are allowed and resolve to the newest canonical
 * item; any reorder/removal cancels the stale DOWN instead of retargeting its UP to another row.
 */
internal fun activityItemForCommittedGesture(
    renderedItemKey: String,
    renderedPresentationOwnerIdentity: String,
    renderedPresentationGeneration: Int,
    currentItems: List<InboxItem>,
    currentPresentationOwnerIdentity: String,
    currentPresentationGeneration: Int,
): InboxItem? {
    if (renderedPresentationOwnerIdentity != currentPresentationOwnerIdentity) return null
    if (renderedPresentationGeneration != currentPresentationGeneration) return null
    return currentItems.firstOrNull { item -> item.key == renderedItemKey }
}

internal fun activityPresentationOwnerIdentity(
    accountId: String,
    serverId: String,
    filter: InboxFilter,
): String = "account:$accountId|server:$serverId|filter:${filter.wireValue}"

/**
 * Opening an unread row marks it read immediately, like web `handleOpen`
 * (botiverse/slock 1bb70cbeb, ThreadsInbox.tsx:830-833). The row passed here is
 * the committed gesture's current row (resolved by key against the live list),
 * so a reorder during navigation cannot redirect the read; the destination
 * store's own acknowledgement still follows and is idempotent.
 */
internal fun InboxItem.activityOpenReadIntent(): SharedActivityIntent? =
    // A row marked unread with no count (botiverse/slock #11795) is read on open too: that clears the mark.
    // So is a mention-only row (no count, an @ on a line the unread does not count, such as a task's
    // assignment receipt): the server keeps the @ until a read passes it (#raft-architecture:#67).
    if ((showsUnread || hasMention) && !isUnfollowedActivityThread && kind != InboxItemKind.MentionAction) {
        SharedActivityIntent.MarkRead(this, fromOpen = true)
    } else {
        null
    }

/**
 * Menu membership is a pure projection of the row's server-owned follow
 * state. Keeping this list as the production input to the Composable makes
 * the follow/unfollow and attention gates directly executable in tests.
 */
/** Web InboxContextMenu `canMute`: which joined channels' activity is muted, and how to toggle it. */
@Immutable
internal data class ActivityChannelMuteControl(
    /** Joined channels of this server (Home sidebar), keyed by id: whether their activity is muted. */
    val mutedByChannelId: Map<String, Boolean>,
    val onToggle: (channelId: String, muted: Boolean) -> Unit,
)

/**
 * Web `canToggleActivityMute`: only joined channels and App-bot DMs whose type has a user-reachable
 * Activity mute (`activityMuteSupported`, or already `activityMuted` so a mute can never get stuck
 * after a bot is removed) are listed, so the menu's Mute / Unmute Activity and the end swipe never
 * offer a write the Home store would refuse.
 */
internal fun SharedHomeContentState?.activityMuteByChannelId(activityServerId: String): Map<String, Boolean> {
    val content = this as? SharedHomeContentState.Content ?: return emptyMap()
    if (activityServerId.isBlank() || content.snapshot.server.id.value != activityServerId) return emptyMap()
    return buildMap {
        content.snapshot.channels
            .filter { channel -> channel.joined && (channel.activityMuteSupported || channel.activityMuted) }
            .forEach { channel -> put(channel.channelId.value, channel.activityMuted) }
        content.snapshot.directMessages
            .filter { dm -> dm.activityMuteSupported || dm.activityMuted }
            .forEach { dm -> put(dm.channelId.value, dm.activityMuted) }
    }
}

internal fun activityContextMenuActionIds(
    item: InboxItem,
    mutedByChannelId: Map<String, Boolean> = emptyMap(),
    activityPinsEnabled: Boolean = false,
    isPinned: Boolean = false,
    hideDone: Boolean = false,
    headerOnlyArtifactHome: Boolean = false,
    hasUnreadAttachedArtifacts: Boolean = false,
): List<String> =
    buildList {
        val pinActionId =
            if (activityPinsEnabled && item.canPinInActivity()) {
                if (isPinned) "unpin-activity" else "pin-activity"
            } else {
                null
            }
        if (item.kind == InboxItemKind.Object) {
            // web InboxContextMenu: an object row has no Mark as unread (the contract has no such route).
            if (item.unreadCount > 0) add("toggle-read")
            if (!hideDone) add("done")
            if (pinActionId != null) add(pinActionId)
            if (item.activityObject?.isFollowing == true) add("unfollow-object")
            return@buildList
        }
        if (headerOnlyArtifactHome) {
            // Header-only ArtifactHome row: Mark as read only when unread (no Mark as unread), Done, Pin, Mute.
            if (item.unreadCount > 0 || hasUnreadAttachedArtifacts) add("toggle-read")
            if (!hideDone) add("done")
            if (pinActionId != null) add(pinActionId)
            if (item.kind == InboxItemKind.Channel || item.kind == InboxItemKind.DirectMessage) {
                when (mutedByChannelId[item.channelId.value]) {
                    true -> add("unmute-activity")
                    false -> add("mute-activity")
                    null -> Unit
                }
            }
            return@buildList
        }
        if (item.isUnfollowedActivityThread) {
            // Web InboxContextMenu: an unfollowed row has no read/unread toggle
            // (the server zeroes its attention) but keeps Done, Pin, then Follow.
            if (!hideDone) add("done")
            if (pinActionId != null) add(pinActionId)
            if (item.kind == InboxItemKind.Thread) add("follow-thread")
            return@buildList
        }
        add("toggle-read")
        if (!hideDone) add("done")
        if (pinActionId != null) add(pinActionId)
        if (item.isFollowedActivityThread) add("unfollow-thread")
        // Joined channels and mute-eligible DMs (App-bot DMs per server `activityMuteSupported`,
        // matching web `InboxContextMenu.tsx`); never threads, mentions, or uneligible DMs.
        if (item.kind == InboxItemKind.Channel || item.kind == InboxItemKind.DirectMessage) {
            when (mutedByChannelId[item.channelId.value]) {
                true -> add("unmute-activity")
                false -> add("mute-activity")
                null -> Unit
            }
        }
    }

/**
 * Web `InboxContextMenu.tsx` (menu order v4, botiverse/slock #16225 / `563672da5`): Mute / Unmute
 * Activity sits in its own group after read / done / follow, separated by a divider only when
 * preceded by another group.
 */
internal fun activityContextMenuActionDividerBefore(actionIds: List<String>, index: Int): Boolean =
    index > 0 && (actionIds[index] == "mute-activity" || actionIds[index] == "unmute-activity")

internal fun activityContextMenuItems(
    item: InboxItem,
    mutedByChannelId: Map<String, Boolean> = emptyMap(),
    activityPinsEnabled: Boolean = false,
    isPinned: Boolean = false,
    hideDone: Boolean = false,
    headerOnlyArtifactHome: Boolean = false,
    hasUnreadAttachedArtifacts: Boolean = false,
    labelForAction: (String) -> String,
): List<RaftBaseMenuItem> {
    val actionIds =
        activityContextMenuActionIds(
            item = item,
            mutedByChannelId = mutedByChannelId,
            activityPinsEnabled = activityPinsEnabled,
            isPinned = isPinned,
            hideDone = hideDone,
            headerOnlyArtifactHome = headerOnlyArtifactHome,
            hasUnreadAttachedArtifacts = hasUnreadAttachedArtifacts,
        )
    return actionIds.mapIndexed { index, actionId ->
        RaftBaseMenuItem(
            id = actionId,
            label = labelForAction(actionId),
            icon = activityRowActionIcon(item, actionId, hasUnreadAttachedArtifacts),
            dividerBefore = activityContextMenuActionDividerBefore(actionIds, index),
        )
    }
}

/** Maps an Activity row context-menu item id to its `activity_action_selected` value (`row_menu`). */
internal fun activityRowMenuProductAction(
    item: InboxItem,
    actionId: String,
    hasUnreadAttachedArtifacts: Boolean = false,
): RaftActivityAction? =
    when (actionId) {
        "toggle-read" -> if (item.showsUnread || hasUnreadAttachedArtifacts) RaftActivityAction.MarkRead else RaftActivityAction.MarkUnread
        "done" -> RaftActivityAction.Done
        "pin-activity" -> RaftActivityAction.Pin
        "unpin-activity" -> RaftActivityAction.Unpin
        "follow-thread" -> RaftActivityAction.Follow
        "unfollow-thread" -> RaftActivityAction.Unfollow
        "mute-activity" -> RaftActivityAction.Mute
        "unmute-activity" -> RaftActivityAction.Unmute
        "unfollow-object" -> RaftActivityAction.UnfollowArtifact
        else -> null
    }

/** What one row action ([activityContextMenuActionIds]) writes, and its `activity_mark` analytics value if any. */
internal data class ActivityRowActionWrite(
    val command: ActivitySwipeEndCommand,
    val markAction: RaftActivityMarkAction? = null,
)

/**
 * The write of the row menu's item [actionId] on [item]. The menu and the row's screen-reader actions
 * share it, and the swipe's buttons make the same writes ([activityReadToggleIntent],
 * [activitySwipeEndApplyCommand]).
 */
internal fun activityRowActionWrite(item: InboxItem, actionId: String): ActivityRowActionWrite =
    when (actionId) {
        "toggle-read" ->
            ActivityRowActionWrite(ActivitySwipeEndCommand.Activity(activityReadToggleIntent(item)), activityReadToggleMarkAction(item))
        "done" -> ActivityRowActionWrite(ActivitySwipeEndCommand.Activity(SharedActivityIntent.MarkDone(item)), RaftActivityMarkAction.Done)
        "follow-thread" -> ActivityRowActionWrite(ActivitySwipeEndCommand.Activity(SharedActivityIntent.FollowThread(item)))
        "unfollow-thread" -> ActivityRowActionWrite(ActivitySwipeEndCommand.Activity(SharedActivityIntent.UnfollowThread(item)))
        "mute-activity" -> ActivityRowActionWrite(ActivitySwipeEndCommand.ChannelMute(item.channelId.value, muted = true))
        "unmute-activity" -> ActivityRowActionWrite(ActivitySwipeEndCommand.ChannelMute(item.channelId.value, muted = false))
        "unfollow-object" -> ActivityRowActionWrite(ActivitySwipeEndCommand.Activity(SharedActivityIntent.UnfollowObject(item)))
        else -> error("unknown Activity row action: $actionId")
    }

/** The words of the row menu's item [actionId], also the row's screen-reader action of that name. */
@Composable
internal fun activityRowActionLabel(
    item: InboxItem,
    actionId: String,
    hasUnreadAttachedArtifacts: Boolean = false,
): String =
    when (actionId) {
        "toggle-read" ->
            if (item.showsUnread || hasUnreadAttachedArtifacts) {
                stringResource(Res.string.home_action_mark_as_read)
            } else {
                stringResource(Res.string.home_action_mark_as_unread)
            }
        "done" -> stringResource(Res.string.thread_action_mark_done)
        "pin-activity" -> stringResource(Res.string.activity_pins_pin)
        "unpin-activity" -> stringResource(Res.string.activity_pins_unpin)
        "follow-thread" -> stringResource(Res.string.thread_action_follow_thread)
        "unfollow-thread" -> stringResource(Res.string.thread_action_unfollow_thread)
        "mute-activity" -> stringResource(Res.string.activity_action_mute_activity)
        "unmute-activity" -> stringResource(Res.string.activity_action_unmute_activity)
        "unfollow-object" -> stringResource(Res.string.activity_action_unfollow_artifact)
        else -> error("unknown Activity row action: $actionId")
    }

/** The row menu item's icon (web InboxContextMenu; Read / Unread as on the swipe's button, #793). */
internal fun activityRowActionIcon(
    item: InboxItem,
    actionId: String,
    hasUnreadAttachedArtifacts: Boolean = false,
): RaftLucideIconName =
    when (actionId) {
        "toggle-read" -> if (item.showsUnread || hasUnreadAttachedArtifacts) RaftLucideIconName.MessageSquareCheck else RaftLucideIconName.MessageSquareDot
        "done" -> RaftLucideIconName.Check
        "pin-activity" -> RaftLucideIconName.Pin
        "unpin-activity" -> RaftLucideIconName.PinOff
        "follow-thread" -> RaftLucideIconName.FollowThread
        "unfollow-thread" -> RaftLucideIconName.UnfollowThread
        "unfollow-object" -> RaftLucideIconName.UnfollowArtifact
        "unmute-activity" -> RaftLucideIconName.Bell
        "mute-activity" -> RaftLucideIconName.BellOff
        else -> error("unknown Activity row action: $actionId")
    }

/** RFC 077: the assistant named next to this row's sender; never on system or mention-action rows. */
internal fun InboxItem.previewDelegatedBy(): MessageDelegatedBy? =
    latestDelegatedBy.takeIf { kind != InboxItemKind.MentionAction && !hasActivitySystemSender() }

internal fun InboxItem.activityPrimaryContentMuted(): Boolean =
    kind != InboxItemKind.System && unreadCount == 0

/**
 * Resolved sender identity for an Activity row's leading avatar.
 *
 * A thread surfaces its latest activity sender; a channel/DM surfaces its last message sender; a mention
 * action is treated as a system/app sender. Missing primary fields fall back
 * to the row's other sender fields — never to the thread parent author —
 * so the avatar always matches the byline shown in the row.
 */
internal data class ActivitySenderAvatarIdentity(
    val senderKind: MemberKind?,
    val avatarWireValue: String?,
    val label: String,
    val senderId: String? = null,
    /**
     * The row is a joint channel's (or a thread in one): its sender may live on the other server,
     * in neither of this server's rosters, and may be resolved through `POST /api/actors/resolve`.
     */
    val jointSurface: Boolean = false,
)

internal fun InboxItem.activitySenderAvatarIdentity(
    senderProfiles: Map<String, SharedActivitySenderProfile> = emptyMap()
): ActivitySenderAvatarIdentity {
    val senderKind: MemberKind?
    val senderId: String?
    val avatarWireValue: String?
    when (kind) {
        InboxItemKind.Thread -> {
            senderKind = latestActivitySenderKind ?: lastMessageSenderKind
            senderId = latestActivitySenderId ?: lastMessageSenderId
            avatarWireValue = latestActivitySenderAvatarWireValue ?: lastMessageSenderAvatarWireValue
        }
        InboxItemKind.MentionAction -> {
            senderKind = MemberKind.System
            senderId = null
            avatarWireValue = null
        }
        InboxItemKind.Channel,
        InboxItemKind.DirectMessage,
        InboxItemKind.Object,
        InboxItemKind.System -> {
            senderKind = lastMessageSenderKind ?: latestActivitySenderKind
            senderId = lastMessageSenderId ?: latestActivitySenderId
            avatarWireValue = lastMessageSenderAvatarWireValue ?: latestActivitySenderAvatarWireValue
        }
    }
    return ActivitySenderAvatarIdentity(
        senderKind = senderKind,
        avatarWireValue = avatarWireValue,
        label = senderDisplayName(senderProfiles).orEmpty(),
        senderId = senderId,
        jointSurface = isJointActivityRow(),
    )
}

/**
 * Web always offers Done, including on an unfollowed thread row (slock
 * 1bb70cbeb ThreadsInbox.tsx:375-392, InboxContextMenu.tsx:115-120): the server
 * keeps such a row in All until it is marked Done, so it must stay clearable.
 */
@Suppress("UnusedReceiverParameter")
internal fun InboxItem.activityShowsDoneAction(): Boolean = true

@Composable
internal fun Modifier.activityRowGestures(
    gestureKey: String,
    captureMenuAnchor: Boolean,
    onClick: () -> Unit,
    onOpenMenu: (RaftPopoverAnchor) -> Unit,
    /** raft-ui 0.20 InboxItem press: true from DOWN until the finger lifts or the gesture ends. */
    onPressedChange: (Boolean) -> Unit = {},
): Modifier {
    val rootAnchor = remember(gestureKey) { RaftLiveRootAnchorRef(identity = gestureKey) }
    val currentOnPressedChange by rememberUpdatedState(onPressedChange)
    // The long press that opens the row's menu buzzes, as a message's does (RaftHaptics, #proj-mobile #50).
    val haptics = rememberRaftHaptics()
    // Same identity as onOpenMenu itself, so the callbacks compare equal across recompositions as before.
    val openMenu =
        remember(haptics, onOpenMenu) {
            { anchor: RaftPopoverAnchor ->
                haptics.longPress()
                onOpenMenu(anchor)
            }
        }
    val gestureOwner =
        rememberRaftGestureOwner(
            surface = "activity-row",
            semanticIdentity = gestureKey,
            callbacks = ActivityRowGestureCallbacks(onClick, openMenu, onOpenMenu, rootAnchor)
        )
    val anchored =
        this
            .then(
                if (captureMenuAnchor) {
                    Modifier.raftCaptureLiveRootAnchor(rootAnchor)
                } else {
                    Modifier
                }
            )
    return anchored
        .raftGesturePointerInput(gestureOwner) { owner ->
            var gesture: RaftGestureSession<ActivityRowGestureCallbacks>? = null
            // raw-click: gesture-owner row (tap, 500ms long press for the menu, press state) that survives
            // lazy-slot reuse; raftClickable can't hold the owner token.
            detectTapGestures(
                // Preserve the authority that owned DOWN for this gesture. The semantic owner token
                // cancels a lazy-slot replacement, while ordinary recomposition does not tear down a
                // 500 ms long press.
                onPress = {
                    gesture = owner.beginGesture()
                    currentOnPressedChange(true)
                    try {
                        tryAwaitRelease()
                    } finally {
                        currentOnPressedChange(false)
                    }
                },
                onTap = { (gesture ?: owner.beginGesture()).currentCallbacksOrNull()?.onClick() },
                onLongPress = { localOffset ->
                    (gesture ?: owner.beginGesture()).currentCallbacksOrNull()?.let { callbacks ->
                        callbacks.rootAnchor
                            .resolve(RaftPopoverLocalPoint.Exact(localOffset))
                            ?.let(callbacks.onOpenMenu)
                    }
                }
            )
        }
        .raftGesturePointerInput(gestureOwner) { owner ->
            // Placed after detectTapGestures so it runs ahead of detectTapGestures on the Main
            // pass: right-click opens the Activity row's context menu at the cursor (without touch
            // haptic) and consumes the secondary press so detectTapGestures and Android Back
            // synthesis do not see it (#proj-mobile:#772).
            awaitEachGesture {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val press = event.changes.firstOrNull() ?: return@awaitEachGesture
                if (
                    press.type == PointerType.Touch ||
                        !event.buttons.isSecondaryPressed ||
                        !event.changes.all { it.changedToDown() }
                ) {
                    return@awaitEachGesture
                }
                val callbacks = owner.beginGesture().currentCallbacksOrNull() ?: return@awaitEachGesture
                event.changes.forEach { it.consume() }
                callbacks.rootAnchor
                    .resolve(RaftPopoverLocalPoint.Exact(press.position))
                    ?.let(callbacks.onContextMenu)
                while (true) {
                    val next = awaitPointerEvent(PointerEventPass.Main)
                    if (next.changes.any { it.changedToDownIgnoreConsumed() }) break
                    next.changes.forEach { it.consume() }
                    if (next.changes.none { it.pressed }) break
                }
            }
        }
}

private data class ActivityRowGestureCallbacks(
    val onClick: () -> Unit,
    val onOpenMenu: (RaftPopoverAnchor) -> Unit,
    val onContextMenu: (RaftPopoverAnchor) -> Unit,
    val rootAnchor: RaftLiveRootAnchorRef
)

internal fun InboxItem.inboxItemOpenGestureKey(): String =
    // A stable remember-key for the row's gesture handlers. Derived from the row's own
    // identity fields — building an open request here would run the resolver per
    // composition for a value that only needs stability, not routing correctness.
    listOf(
        key,
        kind.name,
        channelId.value,
        threadChannelId?.value.orEmpty(),
        parentChannelId?.value.orEmpty(),
        parentMessageId?.value.orEmpty(),
        resolveInboxAnchorMessageId()?.value.orEmpty(),
        unreadCount.toString()
    ).joinToString("|")

internal fun InboxItem.activityOpenGestureKey(
    presentationGeneration: Int,
    presentationOwnerIdentity: String = "",
): String =
    // The Activity pointer owner follows the stable presented slot, not the
    // latest anchor/unread fields. The captured callback resolves newest content
    // through stable current-state holders; only a committed order generation
    // change may cancel a DOWN→UP gesture that started on this slot.
    "activity-open:$key|owner:$presentationOwnerIdentity|presentation:$presentationGeneration"

@Composable
internal fun SharedActivityFooterBadge(
    label: String,
    slot: SharedActivityFooterSlot,
    taskStatus: TaskStatus? = null,
    modifier: Modifier = Modifier
) {
    val visual = slot.badgeVisual(taskStatus)
    RaftBadge(
        text = label,
        modifier = modifier,
        appearance = RaftBadgeAppearance.Soft,
        variant = visual.variant,
        icon = visual.leadingIcon?.let { icon -> { RaftSlotIcon(icon) } }
    )
}

@Composable
private fun SharedActivityLoadingMoreRow() {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 2.dp, bottom = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = stringResource(Res.string.inbox_state_loading_more),
            style = RaftType.Caption.withRaftFontWeight(FontWeight.Bold).copy(color = RaftColor.TextMutedGray),
            color = RaftColor.TextMutedGray
        )
    }
}

@Composable
private fun SharedActivityLoadMoreRetryRow(onClick: () -> Unit) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 2.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            text = stringResource(Res.string.inbox_error_load_more),
            style = RaftType.Caption.withRaftFontWeight(FontWeight.Bold).copy(color = RaftColor.TextMutedGray),
            color = RaftColor.TextMutedGray,
            modifier = Modifier.padding(end = 8.dp)
        )
        RaftButton(
            text = stringResource(Res.string.common_retry),
            onClick = onClick
        )
    }
}

@Composable
private fun SharedActivityRefreshableStateBody(
    title: String,
    detail: String,
    actionLabel: String? = null,
    refreshing: Boolean,
    pullRefreshing: Boolean,
    onRefresh: () -> Unit,
    onSilentRefresh: () -> Unit = {},
    bottomContentPadding: Dp,
    listState: LazyListState,
    onAction: () -> Unit = {}
) {
    val pullMode = rememberRaftRealtimePagePullToRefreshMode()
    RaftPullToRefresh(
        isRefreshing = pullRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize(),
        enabled = pullMode.enabled,
        silent = pullMode.silent,
        onSilentRefresh = onSilentRefresh,
        onPullIgnored = ::logActivityPullIgnored,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "activity_state") {
                SharedActivityStateBody(
                    title = title,
                    detail = detail,
                    actionLabel = actionLabel,
                    bottomContentPadding = bottomContentPadding,
                    onAction = onAction,
                    modifier = Modifier.fillParentMaxSize()
                )
            }
        }
    }
}

@Composable
private fun SharedActivityStateBody(
    title: String,
    detail: String,
    loading: Boolean = false,
    actionLabel: String? = null,
    bottomContentPadding: Dp,
    onAction: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (loading) {
        RaftCenteredLoading(message = title)
        return
    }
    RaftEmptyState(
        title = title,
        description = detail,
        modifier = modifier.padding(bottom = bottomContentPadding).fillMaxSize(),
        icon = { RaftContentLucideIcon(RaftLucideIconName.Message, size = RaftEmptyStateDefaults.IconSize) },
        actions =
            actionLabel?.let { label ->
                {
                    RaftButton(
                        text = label,
                        onClick = onAction,
                        leadingIcon = { RaftSlotIcon(RaftLucideIconName.RefreshCw) },
                        size = RaftButtonSize.Md,
                    )
                }
            },
    )
}

@Composable
private fun InboxFilter.localizedLabel(): String =
    stringResource(
        when (this) {
            InboxFilter.All -> Res.string.activity_filter_all
            InboxFilter.Unread -> Res.string.activity_filter_unread
            InboxFilter.Mentions -> Res.string.activity_filter_mentions
            InboxFilter.Pinned -> Res.string.activity_filter_pinned
            InboxFilter.Saved -> Res.string.activity_filter_saved
            InboxFilter.Tasks -> Res.string.activity_filter_tasks
            InboxFilter.Artifacts -> Res.string.activity_filter_artifacts
        }
    )

/** web inbox filters' icons, shown alone when the labels don't fit (`in-data-icons-only:block`). */
internal fun InboxFilter.iconName(): RaftLucideIconName =
    when (this) {
        InboxFilter.All -> RaftLucideIconName.Inbox
        InboxFilter.Unread -> RaftLucideIconName.MessageSquareDot
        InboxFilter.Mentions -> RaftLucideIconName.AtSign
        InboxFilter.Pinned -> RaftLucideIconName.Pin
        InboxFilter.Saved -> RaftLucideIconName.Bookmark
        InboxFilter.Tasks -> RaftLucideIconName.ListTodo
        // web raft-ui `ArtifactIcon` (object-icons.tsx), drawn path for path.
        InboxFilter.Artifacts -> RaftLucideIconName.Artifact
    }

private fun InboxFilter.emptyCopy(): String =
    when (this) {
        InboxFilter.All -> "No unread conversations or mentions yet."
        InboxFilter.Unread -> "No unread conversations."
        InboxFilter.Mentions -> "No mentions yet."
        InboxFilter.Pinned -> "No pinned conversations."
        InboxFilter.Saved -> "No saved threads."
        InboxFilter.Tasks -> "No tasks here."
        InboxFilter.Artifacts -> "No Artifacts here."
    }

@Composable
private fun InboxFilter.localizedEmptyCopy(): String =
    stringResource(
        when (this) {
            InboxFilter.All -> Res.string.inbox_empty_all_detail
            InboxFilter.Unread -> Res.string.inbox_empty_unread_detail
            InboxFilter.Mentions -> Res.string.inbox_empty_mentions_detail
            InboxFilter.Pinned -> Res.string.inbox_empty_pinned_detail
            InboxFilter.Saved -> Res.string.inbox_empty_saved_detail
            InboxFilter.Tasks -> Res.string.inbox_empty_tasks_detail
            InboxFilter.Artifacts -> Res.string.inbox_empty_artifacts_detail
        }
    )

internal fun InboxItem.displayTitle(dmPeerNames: Map<String, String> = emptyMap()): String =
    when (kind) {
        InboxItemKind.Thread ->
            if (parentChannelKind == ConversationKind.DirectMessage) {
                dmPeerLabelOrFallback(dmPeerNames)
            } else {
                parentChannelName ?: channelName
            }
        InboxItemKind.DirectMessage, InboxItemKind.Channel, InboxItemKind.MentionAction, InboxItemKind.System -> channelName
        InboxItemKind.Object -> activityObject?.title.orEmpty()
    }.ifBlank { channelId.value }

@Composable
private fun resolveActivityLoungeTitle(
    serverLounge: ChannelLoungeAgent?,
    contextLounge: ActivityConversationLounge?,
    loungesByChannelId: Map<String, ActivityConversationLounge>,
    senderProfiles: Map<String, SharedActivitySenderProfile>,
    liveAgentNamesById: Map<String, String> = emptyMap(),
): String? =
    when {
        serverLounge != null ->
            agentLoungeTitle(
                serverLounge.resolveLiveDisplayName { agentId ->
                    loungeAgentDisplayName(liveAgentNamesById[agentId])
                        ?: loungeAgentDisplayName(senderProfiles[agentId]?.displayName)
                        ?: contextLounge?.takeIf { it.agentId == agentId }?.agentName?.let(::loungeAgentDisplayName)
                        ?: loungesByChannelId.values.firstOrNull { it.agentId == agentId && it.agentName.isNotBlank() }?.agentName?.let(::loungeAgentDisplayName)
                        ?: RaftAgentLounges.loungeOfAgentAnyServer(agentId)?.displayAgentName?.let(::loungeAgentDisplayName)
                },
            )
        contextLounge != null ->
            agentLoungeTitle(
                contextLounge.agentId.takeIf { it.isNotBlank() }?.let { agentId ->
                    loungeAgentDisplayName(liveAgentNamesById[agentId])
                        ?: loungeAgentDisplayName(senderProfiles[agentId]?.displayName)
                } ?: contextLounge.agentName,
            )
        else -> null
    }

internal fun InboxItem.channelLabel(
    dmPeerNames: Map<String, String> = emptyMap(),
    formatLoungeTitle: (String?) -> String = ::agentLoungeTitleNow,
    senderProfiles: Map<String, SharedActivitySenderProfile> = emptyMap(),
    liveAgentNamesById: Map<String, String> = emptyMap(),
): String {
    val serverLounge = loungeAgent
    fun ChannelLoungeAgent.liveLabel(targetChannelId: String): String =
        formatLoungeTitle(
            resolveLiveDisplayName { agentId ->
                loungeAgentDisplayName(liveAgentNamesById[agentId])
                    ?: loungeAgentDisplayName(senderProfiles[agentId]?.displayName)
                    ?: RaftAgentLounges.loungeOfAgentAnyServer(agentId)?.displayAgentName?.let(::loungeAgentDisplayName)
                    ?: RaftAgentLounges.loungeAnyServer(targetChannelId)?.takeIf { it.agentId == agentId }?.displayAgentName?.let(::loungeAgentDisplayName)
            },
        )
    return when (kind) {
        InboxItemKind.Object ->
            activityObject?.displayHomeText(
                formatLoungeTitle = formatLoungeTitle,
                senderProfiles = senderProfiles,
                liveAgentNamesById = liveAgentNamesById,
            ).orEmpty()
        InboxItemKind.DirectMessage -> "@${channelName.ifBlank { channelId.value }}"
        InboxItemKind.Thread ->
            if (parentChannelKind == ConversationKind.DirectMessage) {
                "@${dmPeerLabelOrFallback(dmPeerNames)}"
            } else {
                val targetId = (parentChannelId ?: channelId).value
                serverLounge?.liveLabel(targetId)
                    ?: agentLoungeLabelOrNull(targetId, formatLoungeTitle)
                    ?: "#${(parentChannelName ?: channelName).ifBlank { channelId.value }}"
            }
        InboxItemKind.MentionAction ->
            if (channelKind == ConversationKind.DirectMessage) {
                "@${channelName.ifBlank { channelId.value }}"
            } else {
                serverLounge?.liveLabel(channelId.value)
                    ?: agentLoungeLabelOrNull(channelId.value, formatLoungeTitle)
                    ?: "#${channelName.ifBlank { channelId.value }}"
            }
        InboxItemKind.Channel, InboxItemKind.System ->
            serverLounge?.liveLabel(channelId.value)
                ?: agentLoungeLabelOrNull(channelId.value, formatLoungeTitle)
                ?: "#${channelName.ifBlank { channelId.value }}"
    }
}

/**
 * task #399: peer name for a DM-parent thread row. `parentChannelName` is the
 * raw channel name and is not a reliable peer projection for DMs, so the Home
 * DM list name wins; the raw name is only a fail-soft fallback.
 */
internal fun InboxItem.dmPeerLabelOrFallback(dmPeerNames: Map<String, String>): String =
    parentChannelId?.let { dmPeerNames[it.value] }?.takeIf { it.isNotBlank() }
        ?: parentChannelName
        ?: channelName.ifBlank { channelId.value }

internal fun InboxItem.senderDisplayName(
    senderProfiles: Map<String, SharedActivitySenderProfile> = emptyMap()
): String? =
    if (kind == InboxItemKind.Thread) {
        latestActivitySenderId
            ?.let(senderProfiles::get)
            ?.displayName
            ?: latestActivitySenderName
            ?: lastMessageSenderId
                ?.let(senderProfiles::get)
                ?.displayName
            ?: lastMessageSenderName
    } else {
        lastMessageSenderId
            ?.let(senderProfiles::get)
            ?.displayName
            ?: lastMessageSenderName
            ?: latestActivitySenderId
                ?.let(senderProfiles::get)
                ?.displayName
            ?: latestActivitySenderName
    }

internal fun InboxItem.activityTimeLabel(timeContext: RaftTimeContext?): String =
    timeContext?.formatTimestampLabel(latestActivityAt ?: lastMessageAt)
        ?: latestActivityAt
        ?: lastMessageAt
        ?: ""

private fun InboxItem.previewText(
    threadFallback: String,
    actionFallback: String,
    conversationFallback: String
): String =
    when (kind) {
        InboxItemKind.Thread -> parentMessagePreview ?: latestActivityPreview ?: lastMessagePreview ?: threadFallback
        InboxItemKind.MentionAction -> lastMessagePreview ?: latestActivityPreview ?: actionFallback
        else -> lastMessagePreview ?: latestActivityPreview ?: conversationFallback
    }

internal fun InboxItem.primaryPreviewText(
    senderProfiles: Map<String, SharedActivitySenderProfile> = emptyMap()
): String =
    primaryActivityPreviewText(senderProfiles).fullText

internal fun InboxItem.secondaryPreviewText(
    senderProfiles: Map<String, SharedActivitySenderProfile> = emptyMap()
): String? =
    secondaryActivityPreviewText(senderProfiles)?.fullText

internal data class ActivityPreviewText(
    val senderName: String?,
    val body: String,
    /** RFC 077: rendered as "Alice (sent by Friday)" by the row ([delegatedPreviewSender]). */
    val delegatedBy: MessageDelegatedBy? = null
) {
    val fullText: String =
        if (senderName.isNullOrBlank()) {
            body
        } else {
            "$senderName: $body"
        }

    fun toAnnotatedString(): AnnotatedString =
        buildAnnotatedString {
            if (!senderName.isNullOrBlank()) {
                withStyle(raftSpanStyleForWeight(FontWeight.Bold)) {
                    append(senderName)
                    append(": ")
                }
            }
            append(body)
        }
}

internal fun InboxItem.primaryActivityPreviewText(
    senderProfiles: Map<String, SharedActivitySenderProfile> = emptyMap(),
    dmPeerNames: Map<String, String> = emptyMap(),
    threadFallback: String = "Thread update",
    actionFallback: String = "Action required",
    conversationFallback: String = "Conversation update"
): ActivityPreviewText =
    ActivityPreviewText(
        senderName =
            when {
                // task #399 飞书 shape: a DM-parent thread's first line is
                // "@peer: root preview" — the peer identity prefixes the root
                // preview instead of the latest-activity sender.
                kind == InboxItemKind.Thread &&
                    parentChannelKind == ConversationKind.DirectMessage ->
                    "@${dmPeerLabelOrFallback(dmPeerNames)}"
                kind == InboxItemKind.Thread || kind == InboxItemKind.MentionAction -> null
                else -> senderDisplayName(senderProfiles)
            },
        body = previewText(threadFallback, actionFallback, conversationFallback)
    )

internal fun InboxItem.secondaryActivityPreviewText(
    senderProfiles: Map<String, SharedActivitySenderProfile> = emptyMap(),
    threadFallback: String = "Thread update",
    actionFallback: String = "Action required",
    conversationFallback: String = "Conversation update"
): ActivityPreviewText? =
    latestActivityPreview
        ?.takeIf {
            kind == InboxItemKind.Thread && replyCount > 0 &&
                it != previewText(threadFallback, actionFallback, conversationFallback)
        }
        ?.let { preview ->
            ActivityPreviewText(senderName = senderDisplayName(senderProfiles), body = preview)
        }

internal enum class SharedActivityFooterSlot {
    Task,
    Replies,
    Mention,
    New,
    Unfollowed,
    Draft
}

internal data class SharedActivityFooterBadgeVisual(
    val variant: RaftBadgeVariant,
    val leadingIcon: RaftLucideIconName? = null
)

internal fun SharedActivityFooterSlot.badgeVisual(taskStatus: TaskStatus? = null): SharedActivityFooterBadgeVisual =
    when (this) {
        SharedActivityFooterSlot.Task -> {
            val status = taskStatus ?: TaskStatus.Todo
            val statusMeta = status.sharedTaskStatusChipMeta()
            val variant =
                when (status) {
                    // Backlog has no hue; an Unknown status reads neutral too.
                    TaskStatus.Backlog, TaskStatus.Unknown -> RaftBadgeVariant.Default
                    TaskStatus.Todo -> RaftBadgeVariant.Warning
                    TaskStatus.InProgress -> RaftBadgeVariant.Information
                    TaskStatus.InReview -> RaftBadgeVariant.Information
                    TaskStatus.Done -> RaftBadgeVariant.Success
                    TaskStatus.Closed -> RaftBadgeVariant.Muted
                }
            SharedActivityFooterBadgeVisual(
                variant = variant,
                leadingIcon = statusMeta.icon
            )
        }
        SharedActivityFooterSlot.Replies -> SharedActivityFooterBadgeVisual(RaftBadgeVariant.Default)
        SharedActivityFooterSlot.Mention -> SharedActivityFooterBadgeVisual(RaftBadgeVariant.Primary, RaftLucideIconName.AtSign)
        SharedActivityFooterSlot.New -> SharedActivityFooterBadgeVisual(RaftBadgeVariant.Accent)
        SharedActivityFooterSlot.Unfollowed ->
            SharedActivityFooterBadgeVisual(RaftBadgeVariant.Muted, RaftLucideIconName.BellOff)
        SharedActivityFooterSlot.Draft -> SharedActivityFooterBadgeVisual(RaftBadgeVariant.Default, RaftLucideIconName.Pencil)
    }

internal fun activityShouldRequestLoadMore(
    hasMore: Boolean,
    refreshing: Boolean,
    loadingMore: Boolean,
    loadMoreErrorCode: String?
): Boolean = hasMore && !refreshing && !loadingMore && loadMoreErrorCode == null

internal enum class ActivityLoadMoreFooterMode {
    Sentinel,
    Loading,
    Retry
}

internal fun activityLoadMoreFooterMode(
    loadingMore: Boolean,
    loadMoreErrorCode: String?
): ActivityLoadMoreFooterMode =
    when {
        loadMoreErrorCode != null -> ActivityLoadMoreFooterMode.Retry
        loadingMore -> ActivityLoadMoreFooterMode.Loading
        else -> ActivityLoadMoreFooterMode.Sentinel
    }

internal const val ACTIVITY_LOAD_MORE_ROW_KEY = "activity_load_more"

/**
 * True only when at least one activity row is visible and none of the visible
 * rows still exists. The load-more footer and the day headings are not activity rows, and an empty
 * visible set is a transient layout state; neither is evidence that the rows
 * the reader was looking at were removed.
 */
internal fun activityListShouldRecoverVisibleContent(
    firstVisibleItemIndex: Int,
    visibleItemKeys: List<String>,
    currentItemKeys: List<String>
): Boolean {
    if (firstVisibleItemIndex <= 0 || currentItemKeys.isEmpty()) return false
    val visibleRowKeys =
        visibleItemKeys.filter {
            it != ACTIVITY_LOAD_MORE_ROW_KEY &&
                it != ACTIVITY_PINNED_HEADING_ITEM_KEY &&
                it != ACTIVITY_PINNED_GROUP_ITEM_KEY &&
                !it.startsWith(ACTIVITY_DAY_GROUP_KEY_PREFIX)
        }
    if (visibleRowKeys.isEmpty()) return false
    val currentKeys = currentItemKeys.toSet()
    return visibleRowKeys.none(currentKeys::contains)
}

internal fun activityItemsPreservingPresentedOrder(
    presentedItems: List<InboxItem>,
    canonicalItems: List<InboxItem>
): List<InboxItem> {
    // Stable LazyColumn keys preserve node identity only when the business list
    // also preserves slots. Reordering the backing list between DOWN and UP can
    // otherwise let a new coordinate occupant receive the gesture on affected
    // Kuikly runtimes. Update fields in place and reveal canonical order later.
    if (presentedItems.isEmpty() || canonicalItems.isEmpty()) return presentedItems
    val canonicalByKey = canonicalItems.associateBy(InboxItem::key)
    return presentedItems.map { presented -> canonicalByKey[presented.key] ?: presented }
}

internal fun activityCanonicalCheckpointAfterStableOrderDecisionChange(
    selectedFilter: InboxFilter,
    canonicalItems: List<InboxItem>,
    previousPresentedItems: List<InboxItem>,
    previousPresentationGeneration: Int,
): SharedActivityPresentationCheckpoint =
    SharedActivityPresentationCheckpoint(
        presentedItems = canonicalItems,
        updateTracking =
            ActivityUpdateTrackingState(selectedFilter)
                .recordSnapshot(selectedFilter, canonicalItems),
        presentationGeneration =
            activityNextPresentationGeneration(
                currentGeneration = previousPresentationGeneration,
                presentedItems = previousPresentedItems,
                nextPresentedItems = canonicalItems,
            ),
        pullRefreshInFlight = false,
    )

internal data class ActivityStableOrderDecisionVersion(
    val enabled: Boolean,
    val revision: Long,
)

internal fun activityShouldAdoptCanonicalOrder(
    pendingCount: Int,
    pullRefreshCompleted: Boolean
): Boolean = pendingCount == 0 || pullRefreshCompleted

internal fun activityItemsAfterCanonicalSnapshot(
    stableOrderEnabled: Boolean,
    pendingCount: Int,
    pullRefreshCompleted: Boolean,
    presentedItems: List<InboxItem>,
    canonicalItems: List<InboxItem>
): List<InboxItem> {
    if (!stableOrderEnabled) return canonicalItems
    return if (activityShouldAdoptCanonicalOrder(pendingCount, pullRefreshCompleted)) {
        canonicalItems
    } else {
        // Realtime/background snapshots may advance content for a stable row,
        // and route-return/foreground reconciliation may confirm a self-authored
        // send, but neither owns its visible slot. Keep every presented key in
        // place and withhold new keys until explicit banner/PTR adoption.
        activityItemsPreservingPresentedOrder(presentedItems, canonicalItems)
    }
}

internal fun activityNextPresentationGeneration(
    currentGeneration: Int,
    presentedItems: List<InboxItem>,
    nextPresentedItems: List<InboxItem>
): Int =
    if (presentedItems.map(InboxItem::key) == nextPresentedItems.map(InboxItem::key)) {
        currentGeneration
    } else {
        currentGeneration + 1
    }

internal fun InboxItem.toConversationSummary(
    dmPeerNames: Map<String, String> = emptyMap()
): ConversationSummary {
    val streamChannelId = resolveInboxStreamChannelId()
    val parentId = parentMessageId
    val parentChannel = parentChannelId
    val stableThreadIdentity =
        if (kind == InboxItemKind.Thread && parentChannel != null && parentId != null) {
            threadIdentity(parentChannel, parentId)
        } else {
            null
        }
    return ConversationSummary(
        threadId = stableThreadIdentity ?: topLevelThreadId(channelId),
        channelId = if (kind == InboxItemKind.Thread) parentChannel else channelId,
        thread =
            if (kind == InboxItemKind.Thread && parentChannel != null && parentId != null) {
                ThreadConversation(
                    parentChannelId = parentChannel,
                    parentMessageId = parentId,
                    streamChannelId = streamChannelId,
                    parentSurfaceKind = parentChannelKind.threadParentSurfaceKindOrNull(),
                    parentChannelKind = parentChannelKind.threadChannelKindWireValue()
                )
            } else {
                null
            },
        kind =
            launchConversationKind(),
        name = displayTitle(dmPeerNames),
        subtitle = parentMessagePreview ?: lastMessagePreview ?: latestActivityPreview ?: stableThreadIdentity?.value,
        unreadCount = unreadCount,
        unreadCountKnown = true,
        mentionCount = if (hasMention) 1 else 0,
        mentionCountKnown = hasMention,
        lastMessageId = latestActivityMessageId ?: lastMessageId,
        firstUnreadMessageId = firstUnreadMessageId,
        lastMessagePreview = latestActivityPreview ?: lastMessagePreview,
        lastMessageAt = latestActivityAt ?: lastMessageAt,
        lastMessageSenderName = latestActivitySenderName ?: lastMessageSenderName
    )
}

/**
 * User-initiated row open (Activity/Search/Saved). The resolver is the ONLY exit — the
 * caller must supply the real server id and conversation directory, and must handle
 * [ConversationOpenResolution.Pending] as an explainable failure (loud log + toast, no
 * navigation). The previous Pending fallback rebuilt an identity directly, bypassing the
 * resolver's parent-kind qualification and misrouting null-parent-kind threads onto the
 * channel surface (#415, t5/#419 A3/A4); it is intentionally gone.
 */
internal fun InboxItem.toHomeMessageOpenRequest(
    serverId: String,
    conversationDirectory: SharedConversationDirectoryState,
    diagnosticsLogger: (String) -> Unit = {}
): ConversationOpenResolution =
    toTaskConversationOpenRequestOrNull()?.let(ConversationOpenResolution::Resolved)
        ?: resolveOpenRequest(
            serverId = serverId,
            sourceMessageIdentity = toConversationOpenSourceMessageIdentity(),
            conversationDirectory = conversationDirectory,
            diagnosticsLogger = diagnosticsLogger
        )

/**
 * Task v2: a task-conversation Activity row opens its conversation directly. Its
 * `threadChannelId` is already the reader's LOCAL conversation (the server resolves joint
 * projections), so no `POST /tasks/:id/conversation` is needed; the anchor is the thread rule's.
 */
internal fun InboxItem.toTaskConversationOpenRequestOrNull(): HomeMessageOpenRequest? {
    if (!isTaskConversation) return null
    val conversationId = threadChannelId?.takeIf { it.value.isNotBlank() } ?: return null
    return HomeMessageOpenRequest(
        conversationIdentity = taskConversationLaunchIdentity(conversationId),
        anchorMessageId = resolveInboxAnchorMessageId()?.value?.takeIf { it.isNotBlank() },
    )
}

private fun InboxItem.launchConversationKind(): ConversationKind =
    when (kind) {
        InboxItemKind.DirectMessage -> ConversationKind.DirectMessage
        InboxItemKind.Thread -> ConversationKind.Thread
        // Product default: user-initiated MentionAction opens the target as a channel,
        // this is not a parser fallback for unknown route kind strings.
        InboxItemKind.MentionAction -> channelKind ?: ConversationKind.Channel
        InboxItemKind.System, InboxItemKind.Object -> ConversationKind.System
        InboxItemKind.Channel -> parentChannelKind ?: ConversationKind.Channel
    }

/**
 * Resolves the To-Answer row's ended state from a `POST /actions/:id/close` outcome
 * (web `ToAnswerList.tsx`, botiverse/slock #18196, Tenny `#proj-apps:#144`):
 * when 200 carries `alreadyEnded = true`, the row reflects how the returned card actually ended
 * (e.g. `executed` + `executedByUserName`, `withdrawn`, `expired`) rather than marking it "Closed"
 * as if this press had ended it.
 */
internal fun toAnswerEndedFromCloseOutcome(outcome: ActionCardCloseOutcome): ToAnswerEnded =
    when (outcome) {
        is ActionCardCloseOutcome.AlreadyExecuted ->
            ToAnswerEnded(
                state = "executed",
                byName = outcome.card?.executedByUserName?.trim()?.takeIf { it.isNotEmpty() },
            )
        is ActionCardCloseOutcome.Closed -> {
            val ended = outcome.card?.takeIf { outcome.alreadyEnded }
            if (ended != null && !ended.isClosed) {
                val byName =
                    if (ended.isExecuted) {
                        ended.executedByUserName?.trim()?.takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                ToAnswerEnded(state = ended.state, byName = byName)
            } else {
                ToAnswerEnded(state = "closed")
            }
        }
    }

/**
 * Closes a To-Answer row against its captured [originServerId] (never leaking onto another server
 * after a mid-flight server switch), recovers ambiguous transport resets via a single card re-read
 * (Hands 4d56f4cf), and suppresses failure toasts when the user switched servers or realtime
 * already settled/removed the row. Returns true iff the row is now owned by the store's ended state.
 */
internal suspend fun closeToAnswerCardAndRecover(
    item: ToAnswerItem,
    originServerId: String?,
    currentServerId: () -> String?,
    readStoreState: () -> SharedToAnswerState,
    closeCard: suspend (MessageId, ServerId?) -> DataResult<ActionCardCloseOutcome>,
    rereadCard: suspend (MessageId, String?, ServerId?) -> build.raft.app.data.ThreadActionCard?,
    endRow: (String, ToAnswerEnded) -> Unit,
    showToast: (String) -> Unit,
    closeCardFailedMessage: String,
): Boolean {
    val messageId = item.messageId
    val serverOverride = originServerId?.takeIf { it.isNotBlank() }?.let(::ServerId)
    fun stillOnOriginServer(): Boolean =
        originServerId == null || currentServerId() == originServerId

    fun storeSettledRow(): Boolean {
        val state = readStoreState()
        if (originServerId != null && state.serverId != originServerId) return false
        return messageId in state.ended || state.items.none { row -> row.messageId == messageId }
    }

    fun toastIfStillRelevant(message: String) {
        if (stillOnOriginServer() && !storeSettledRow()) {
            showToast(message)
        }
    }

    return try {
        when (val result = closeCard(MessageId(messageId), serverOverride)) {
            is DataResult.Content -> {
                if (stillOnOriginServer()) {
                    endRow(messageId, toAnswerEndedFromCloseOutcome(result.data))
                    storeSettledRow()
                } else {
                    false
                }
            }
            is DataResult.NoPermission -> {
                toastIfStillRelevant(result.blocker.serverMessage?.takeIf { it.isNotBlank() } ?: closeCardFailedMessage)
                false
            }
            is DataResult.Error -> {
                val refreshed =
                    if (result.error.isAmbiguousActionCloseTransportFailure()) {
                        try {
                            rereadCard(
                                MessageId(messageId),
                                item.conversation.id.takeIf { it.isNotBlank() },
                                serverOverride,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            null
                        }
                    } else {
                        null
                    }
                if (refreshed != null && (refreshed.hasEnded || refreshed.isExecuted)) {
                    if (stillOnOriginServer()) {
                        endRow(
                            messageId,
                            toAnswerEndedFromCloseOutcome(ActionCardCloseOutcome.Closed(refreshed, alreadyEnded = true)),
                        )
                        storeSettledRow()
                    } else {
                        false
                    }
                } else {
                    toastIfStillRelevant(result.error.serverMessage?.takeIf { it.isNotBlank() } ?: closeCardFailedMessage)
                    false
                }
            }
            is DataResult.Empty -> {
                toastIfStillRelevant(closeCardFailedMessage)
                false
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        toastIfStillRelevant(closeCardFailedMessage)
        false
    }
}
