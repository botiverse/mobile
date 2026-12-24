package build.raft.app.settings

import build.raft.app.data.RAFT_SERVER_LIST_REUSE_MILLIS
import build.raft.app.data.encodeInviteTokenSegment
import build.raft.app.data.artifactWebUrl
import build.raft.app.data.updatedAgentIdOrNull
import build.raft.app.get
import build.raft.app.resources.*
import build.raft.app.sharedSettingsResolvedWebBaseUrl
import build.raft.app.thread.RaftPendingArtifactLink
import build.raft.app.thread.RaftPendingExternalInviteLink
import build.raft.app.thread.RaftPendingMessageLink
import build.raft.app.thread.dispatch
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.traceId
import build.raft.app.data.raftProcessRealtimeOwnerGeneration
import build.raft.app.data.raftShellOwnsProcessRealtime
import build.raft.app.data.noteRaftShellRealtimeServer
import build.raft.app.data.raftProcessRealtimeSessionDemand
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.repeatWhileProcessForeground
import androidx.compose.ui.input.key.key
import build.raft.app.shell.AppShellChildPagePrewarmPolicy
import build.raft.app.shell.AppShellPhoneBottomBarKeys
import build.raft.app.AppShellSendPromptHostState
import build.raft.app.HomeMessageOpenRequest
import build.raft.app.MemberDetailIdentity
import build.raft.app.agents.RaftAgentDmDraftPreset
import build.raft.app.agents.RaftAgentDmLinkExecutionHost
import build.raft.app.agents.RaftPendingAgentDmLink
import build.raft.app.agents.RaftPendingSetupDialogLink
import build.raft.app.agents.RaftSetupDialog
import build.raft.app.agents.RaftSetupDialogLinkExecutionHost
import build.raft.app.agents.executeRaftAgentDmLink
import build.raft.app.agents.executeRaftSetupDialogLink
import build.raft.app.agents.switchToRaftLinkServer
import build.raft.app.openSettingsComputersPage
import build.raft.app.thread.threadComposerDraftKey
import build.raft.app.toThreadLaunchConversationIdentity
import build.raft.app.agents.shouldLoadMembersForAgentDmLink
import build.raft.app.data.ChannelRepository
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.OpenedDirectMessageAuthority
import build.raft.app.data.RealChannelRepository
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.raftFallbackDateTimeContext
import build.raft.app.shell.openRaftPage
import build.raft.app.shell.withRaftClearToShellRoot
import build.raft.app.thread.openRaftMessageLinkNotFoundPage
import build.raft.app.shell.PrewarmAdmissionGate
import build.raft.app.RaftAdaptivePaneState
import build.raft.app.shell.RaftAppDestination
import build.raft.app.shell.RaftAppShellNetworkBannerGate
import build.raft.app.shell.RaftAppShellNetworkStatus
import build.raft.app.shell.RaftAppShellRootBackHandler
import build.raft.app.RaftArtifactOpenTrace
import build.raft.app.shell.RaftLinkNavigator
import build.raft.app.shell.RaftLinkOpenIntent
import build.raft.app.shell.RaftNavigationTopPageCheck
import build.raft.app.RaftPendingDownloadCenterLaunch
import build.raft.app.RaftPendingSendPromptLink
import build.raft.app.shell.RaftServerMenuSurface
import build.raft.app.shell.RaftServerMenusOpen
import build.raft.app.shell.RaftShellNavigationIntake
import build.raft.app.shell.RaftPendingServerPickerLink
import build.raft.app.shell.RAFT_DOCUMENT_SHELL
import build.raft.app.optBoolean
import build.raft.app.shell.RaftShellNavigationIntakeHost
import build.raft.app.shell.RaftSetupBlockedShellNavigationIntakeHost
import build.raft.app.shell.RaftWideNavHistories
import build.raft.app.shell.SharedForegroundBannerStore
import build.raft.app.ThreadRouteIdentity
import build.raft.app.shell.appShellComputersPrewarmServerId
import build.raft.app.shell.appShellIsMoreChildTab
import build.raft.app.shell.appShellPhonePrimaryTabKey
import build.raft.app.shell.awaitStablePrewarmGeneration
import build.raft.app.thread.threadViewerIsGuest
import build.raft.app.data.selectedConversationWhenShellReturns
import build.raft.app.shell.AppShellHomePushSelection
import build.raft.app.data.RaftHostNetworkEvents
import build.raft.app.data.RaftAppUpdateEvents
import build.raft.app.data.RaftChatLayoutPreferenceEvents
import build.raft.app.data.RaftRealtimeEvents
import build.raft.app.data.MyMessageAlignmentPreference
import build.raft.app.data.ChatLayoutPreferenceSnapshotRuntimeAuthority
import build.raft.app.data.SharedAuthDataSource
import build.raft.app.data.SharedAuthGateIntent
import build.raft.app.data.SharedAuthGateState
import build.raft.app.data.SharedAuthGateViewModel
import build.raft.app.data.SharedAuthResult
import build.raft.app.data.SelectedServerStore
import build.raft.app.data.SharedActivityStore
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedHomeStore
import build.raft.app.network.raftNetworkKmmRecoveryEnvironmentId
import build.raft.app.ServerSetupAdmissionMemory
import build.raft.app.data.SharedComputersIntent
import build.raft.app.data.SharedComputersStore
import build.raft.app.data.WindowNavigationAction
import build.raft.app.data.WindowNavigationIntent
import build.raft.app.data.WindowNavigationReadiness
import build.raft.app.data.hasCompletedTasksSnapshot
import build.raft.app.data.realtime.realtimeProcessDesiredSession
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedHomeShellIntent
import build.raft.app.data.SharedHomeShellStore
import build.raft.app.data.RealtimeGuardedDomainEventSinks
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.AgentProfileRefreshCoalescer
import build.raft.app.data.isAgentCreatedRefresh
import build.raft.app.data.isAgentProfileUpdate
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.ReadReceiptOwner
import build.raft.app.data.SharedAgentDetailIntent
import build.raft.app.data.SharedAgentDetailStore
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.model.MemberId
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.openExternalInvitePage
import build.raft.app.openRaftArtifactViewerPage
import build.raft.app.openServerJoinPage
import build.raft.app.shell.raftAdaptiveNavRailActive
import build.raft.app.raftLogInfo
import build.raft.app.raftLogger
import build.raft.app.shell.raftResolveNavigationTopPageRoute
import build.raft.app.shell.raftServerMenuToClose
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.data.realtime.GeneratedRealtimeContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import build.raft.app.compat.ui.withKuiklyIdleContext
import androidx.compose.foundation.layout.size
import build.raft.app.compat.pager.Pager
import build.raft.app.data.AppBadgeCount
import build.raft.app.data.HomeServerActivityUnreadProjection
import build.raft.app.data.RaftServerNotificationLevels
import build.raft.app.data.RaftStaleReadRecoverySignals
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

private const val AppUpdateNotificationRefreshIntervalMs = 30L * 60L * 1000L

internal data class AppShellBadgeEmission(
    val count: Int,
    val source: String,
    val isStale: Boolean,
)

/**
 * Emits an initial `0L`, then increments whenever the process returns to the foreground
 * (`false -> true`) or a foreground badge sync settles. Combined into the app-badge flow so
 * `bridge.appBadge(computed)` re-reconciles a stale OS launcher / SpringBoard badge on warm
 * foreground return even when Kotlin's computed count stays `0 -> 0`.
 */
internal fun appShellForegroundReconcileEpochFlow(
    appForeground: Flow<Boolean>,
    foregroundSyncSettled: StateFlow<Long> = MutableStateFlow(0L),
): Flow<Long> =
    flow {
        var epoch = 0L
        emit(epoch)
        val foregroundReturns =
            flow {
                var previousForeground: Boolean? = null
                appForeground.collect { foreground ->
                    val returned = foreground && previousForeground == false
                    previousForeground = foreground
                    if (returned) emit(Unit)
                }
            }
        val settledSignals = foregroundSyncSettled.drop(1).map { Unit }
        merge(foregroundReturns, settledSignals).collect {
            epoch += 1L
            emit(epoch)
        }
    }

internal fun appShellBadgeEmissionFlow(
    homeBadgeFlow: Flow<Pair<AppBadgeCount, HomeServerActivityUnreadProjection>>,
    activityUnreadSummaryFlow: Flow<build.raft.app.data.ActivityUnreadSummaryProjection>,
    notificationLevelsFlow: Flow<Map<String, RaftServerNotificationLevels>>,
    foregroundReconcileEpochFlow: Flow<Long>,
    useActivityProjection: Boolean,
    readyServerId: String?,
    serverActivityExpectedOwner: ReadReceiptOwner?,
    versionedBadgeFlow: Flow<build.raft.app.data.VersionedBadgePublicState> =
        MutableStateFlow(build.raft.app.data.VersionedBadgePublicState()),
): Flow<AppShellBadgeEmission> =
    combine(
        homeBadgeFlow.distinctUntilChanged(),
        activityUnreadSummaryFlow,
        notificationLevelsFlow,
        foregroundReconcileEpochFlow,
        versionedBadgeFlow.distinctUntilChanged(),
    ) { (fallback, serverActivityUnread), activityUnreadSummary, notificationLevelsByServer, reconcileEpoch, versionedBadge ->
        val emission =
            if (useActivityProjection && versionedBadge.hasFullSnapshot) {
                AppShellBadgeEmission(
                    count = versionedBadge.effectiveTotal.coerceAtLeast(0),
                    source = build.raft.app.data.raftAppBadgeSourceWire(versionedBadge.lastSource),
                    isStale = false,
                )
            } else {
                val currentServerCount =
                    if (useActivityProjection && activityUnreadSummary.hasValue) {
                        activityUnreadSummary.totalUnreadCount
                    } else {
                        fallback.count
                    }
                AppShellBadgeEmission(
                    count =
                        build.raft.app.data.raftAppBadgeAcrossServers(
                            currentServerId = readyServerId,
                            currentServerCount = currentServerCount,
                            otherServerCounts = serverActivityUnread.countsForAccountOf(serverActivityExpectedOwner),
                            serverPushMuted = serverActivityUnread.serverPushMutedForAccountOf(serverActivityExpectedOwner),
                            levels =
                                notificationLevelsByServer
                                    .filterValues { it.serverLevelKnown }
                                    .mapValues { it.value.server }
                        ),
                    source =
                        if (useActivityProjection && activityUnreadSummary.hasValue) {
                            build.raft.app.data.AppBadgeSource.ACTIVITY_UNREAD_SUMMARY.wire
                        } else {
                            fallback.source.wire
                        },
                    isStale =
                        if (useActivityProjection && activityUnreadSummary.hasValue) {
                            activityUnreadSummary.freshness != build.raft.app.data.ActivityUnreadSummaryFreshness.Fresh
                        } else {
                            fallback.isStale
                        }
                )
            }
        emission to reconcileEpoch
    }.distinctUntilChanged().map { it.first }

// Moved verbatim out of RaftAppShellReadyContent, which hit the JVM 64 KB method size limit.
@Composable
internal fun AppShellNotificationBadgeEffects(
    readySession: StoredAuthSession?,
    readyServerId: String?,
    homeShellStore: SharedHomeShellStore,
    homeState: SharedHomeState,
    activityUnreadSummaryFlow: Flow<build.raft.app.data.ActivityUnreadSummaryProjection>,
    authoritativeHomeStartAllowed: Boolean,
    serverActivityExpectedOwner: ReadReceiptOwner?,
    bridge: build.raft.app.base.BridgeModule,
    sharedStores: RaftSharedStoreProvider,
) {
    // Every server's level (the badge leaves out `none` servers) and the account settings, once per
    // signed-in account; realtime `notification_prefs:updated` keeps them current afterwards.
    val notificationAccountUserId = readySession?.user?.id?.takeIf { it.isNotBlank() }
    LaunchedEffect(notificationAccountUserId) {
        if (notificationAccountUserId == null) return@LaunchedEffect
        if (build.raft.app.data.RaftNotificationAccountSettingsStore.ownerUserId != notificationAccountUserId) {
            build.raft.app.data.RaftNotificationLevelStore.clear()
            build.raft.app.data.RaftNotificationAccountSettingsStore.clear()
            build.raft.app.data.RaftNotificationChannelNames.clear()
            // What another account's Free servers hid is not this account's to show.
            build.raft.app.data.RaftHiddenHistoryStore.clear()
            build.raft.app.data.RaftNotificationAccountSettingsStore.ownerUserId = notificationAccountUserId
        }
        build.raft.app.data.RaftNotificationAccountSettingsStore.load(build.raft.app.data.DataRequestPriority.Background)
    }
    // The selected server's explicit channel / thread levels, for the sidebar and thread menus' labels.
    LaunchedEffect(notificationAccountUserId, readyServerId) {
        val serverId = readyServerId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (notificationAccountUserId == null) return@LaunchedEffect
        build.raft.app.data.RaftNotificationLevelStore.refresh(serverId, build.raft.app.data.DataRequestPriority.Background)
    }
    // Forward the badge to the host directly from store flows so app / macOS Dock badges stay live
    // even while the shell is covered (Android) or hidden/minimized (macOS) with zero shell recompositions.
    // The selected server's live Activity projection plus every other server's Activity unread,
    // without servers set to `none` (slock docs/contracts/notifications.md §1.4).
    LaunchedEffect(
        homeShellStore,
        activityUnreadSummaryFlow,
        authoritativeHomeStartAllowed,
        readySession?.user?.id,
        readyServerId,
        serverActivityExpectedOwner,
        sharedStores,
    ) {
        val homeBadgeFlow =
            homeShellStore.state
                .map { it.home.appBadgeCount to it.home.serverActivityUnread }
        val foregroundReconcileEpochFlow =
            appShellForegroundReconcileEpochFlow(
                appForeground = RaftStaleReadRecoverySignals.foreground,
                foregroundSyncSettled = sharedStores.foregroundBadgeReconcileEpoch,
            )
        appShellBadgeEmissionFlow(
            homeBadgeFlow = homeBadgeFlow,
            activityUnreadSummaryFlow = activityUnreadSummaryFlow,
            notificationLevelsFlow = build.raft.app.data.RaftNotificationLevelStore.state,
            foregroundReconcileEpochFlow = foregroundReconcileEpochFlow,
            useActivityProjection = authoritativeHomeStartAllowed && readySession != null,
            readyServerId = readyServerId,
            serverActivityExpectedOwner = serverActivityExpectedOwner,
            versionedBadgeFlow = build.raft.app.data.RaftVersionedBadgeStore.state,
        ).collect { emission ->
            bridge.appBadge(
                count = emission.count,
                source = emission.source,
                isStale = emission.isStale,
            )
        }
    }
    // Sync top pinned channels / DMs to the host launcher icon dynamic shortcut menu, and recent
    // writable conversations to the OS Share Sheet Direct Share surface. The label of a DM without
    // a name is resolved here, in composition, so a language change syncs the launcher menu again.
    val directMessageShortcutTitle = stringResource(Res.string.thread_direct_message_title)
    LaunchedEffect(homeState.content, readySession, authoritativeHomeStartAllowed, directMessageShortcutTitle) {
        if (!authoritativeHomeStartAllowed || readySession == null) {
            bridge.syncDesktopShortcuts(emptyList())
            return@LaunchedEffect
        }
        val content = homeState.content as? SharedHomeContentState.Content
        if (content != null) {
            val shortcuts =
                build.raft.app.data.extractTopPinnedDesktopShortcuts(
                    content.snapshot,
                    directMessageFallbackTitle = directMessageShortcutTitle,
                    maxCount = 4
                )
            bridge.syncDesktopShortcuts(shortcuts)
            val contentOwnedBySession =
                content.snapshot.currentMember.id.value == readySession.user.id &&
                    content.session.user.id == readySession.user.id &&
                    readySession.servers.any { it.id == content.snapshot.server.id.value }
            if (!content.isDurableIdentityCache && contentOwnedBySession) {
                val shareSuggestions =
                    build.raft.app.data.extractRecentShareSuggestions(snapshot = content.snapshot)
                build.raft.app.data.RaftShareSuggestionsHostProvider.publish(
                    accountId = readySession.user.id,
                    serverId = content.snapshot.server.id.value,
                    suggestions = shareSuggestions
                )
            }
        }
    }
    LaunchedEffect(sharedStores.activityUnreadSummaryStore, readyServerId, authoritativeHomeStartAllowed) {
        if (!authoritativeHomeStartAllowed) return@LaunchedEffect
        val serverId = readyServerId?.trim()?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        sharedStores.activityUnreadSummaryStore.ensure(ServerId(serverId), reason = "app_shell_server_ready")
    }
}

/**
 * Non-composition live navigation state holder for [RaftAppShellReadyContent] and
 * [AppShellExternalLinkNavigationEffects]. Reads live store `StateFlow`s directly so a covered
 * app shell (whose Compose recomposer and `collectAsStateWhileStarted` collectors paused) still
 * resolves sessions, server switches, directories, and realtime reconciliation cleanly.
 */
internal class AppShellLiveNavigationState(
    val sharedStores: RaftSharedStoreProvider,
    val storeScope: RaftShellStoreScope,
    val authGateViewModel: SharedAuthGateViewModel,
    val selectedServerStore: SelectedServerStore,
    val homeStore: SharedHomeStore,
    val homeActivityStore: SharedActivityStore,
    val homeShellStore: SharedHomeShellStore,
    val authDataSource: SharedAuthDataSource,
    val foregroundBannerStore: SharedForegroundBannerStore,
    val pager: Pager,
    val bridge: build.raft.app.base.BridgeModule,
    val appShellAgentDetailStore: SharedAgentDetailStore,
    private val latestComposedServerIdState: State<String?>,
    private val latestSetupAdmissionAllowsHomeState: State<Boolean>,
    private val latestSetupAdmissionBlocksHomeState: State<Boolean>,
    private val latestPageVisibleState: State<Boolean>,
    val realtimeConnectionFamilyIdState: MutableState<String?>,
    val pendingRealtimeAuthRefreshReasonState: MutableState<String?>,
    val pendingRealtimeAuthRefreshPreviousFamilyIdState: MutableState<String?>,
    val realtimeReconciledOwnerGenerationState: MutableState<Long>,
    /** Home's selection held while a conversation pushed from Home slides in (#proj-mobile:#603). */
    val homePushSelection: AppShellHomePushSelection? = null,
) {
    fun liveReadySession(): StoredAuthSession? =
        (authGateViewModel.state.value as? SharedAuthGateState.Ready)?.session

    fun liveReadyServerId(): String? =
        selectedServerStore.selectedServerId.value?.trim()?.takeIf(String::isNotBlank)
            ?: liveReadySession()?.currentServerId?.trim()?.takeIf(String::isNotBlank)

    fun liveNavigationStoreScope(targetServerId: String? = null): RaftShellStoreScope {
        val liveHomeServerId =
            (homeStore.state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id?.value
        return RaftShellStoreScope.create(
            shellInstanceId = storeScope.shellInstanceId,
            initialServerId =
                appShellNavigationServerId(
                    selectedServerId = targetServerId ?: selectedServerStore.selectedServerId.value,
                    renderedHomeServerId = liveHomeServerId,
                    scopeInitialServerId = storeScope.initialServerId,
                ),
        )
    }

    fun liveAuthoritativeHomeStartAllowed(): Boolean {
        val liveGate = authGateViewModel.state.value
        val liveSession = (liveGate as? SharedAuthGateState.Ready)?.session
        val liveServer = liveReadyServerId()
        val env = sharedStores.apiEnvironmentStore.current()
        val envId = raftNetworkKmmRecoveryEnvironmentId(env.key, env.apiBaseUrl)
        val accountId = liveSession?.user?.id?.trim().orEmpty()
        val previouslyAdmitted =
            !liveServer.isNullOrBlank() &&
                accountId.isNotBlank() &&
                ServerSetupAdmissionMemory.contains(ServerSetupAdmissionMemory.key(envId, accountId, liveServer))
        return appShellLiveNavigationHomeStartAllowed(
            authGateState = liveGate,
            liveServerId = liveServer,
            composedServerId = latestComposedServerIdState.value,
            composedSetupAdmissionAllowsHome = latestSetupAdmissionAllowsHomeState.value,
            composedSetupAdmissionBlocksHome = latestSetupAdmissionBlocksHomeState.value,
            serverPreviouslyAdmitted = previouslyAdmitted,
            shellPageVisible = latestPageVisibleState.value,
        )
    }

    fun liveMessageLinkSessionReady(): Boolean =
        liveAuthoritativeHomeStartAllowed() && liveReadySession() != null

    /** [RaftShellNavigationIntakeHost.pageLinkSessionReady]: live auth gate only, no composition state. */
    fun livePageLinkSessionReady(): Boolean = appShellLivePageLinkSessionReady(authGateViewModel.state.value)

    fun liveNavigationReadiness(): WindowNavigationReadiness? {
        if (!liveAuthoritativeHomeStartAllowed()) return null
        val liveSession = liveReadySession()
        val liveHomeState = homeStore.state.value
        val content = liveHomeState.content as? SharedHomeContentState.Content
        val liveServerId = liveReadyServerId()
        return WindowNavigationReadiness(
            knownServerIds = liveSession?.servers.orEmpty().mapTo(linkedSetOf()) { server -> server.id },
            canonicalServerId = liveSession?.currentServerId,
            homeSnapshotServerId = content?.snapshot?.server?.id?.value,
            homeSessionServerId = content?.session?.currentServerId,
            conversationDirectory = appShellLiveConversationDirectory(homeStore, homeActivityStore, liveServerId),
        )
    }

    fun reconcileLiveRealtimeForServer(targetServerId: String?) {
        appShellReconcileRealtimeNow(
            sharedStores = sharedStores,
            bridge = bridge,
            storeScope = storeScope,
            appShellAgentDetailStore = appShellAgentDetailStore,
            processRealtimeAuthority = sharedStores.processRealtimeAuthority().value,
            selectedServerId = targetServerId,
            realtimeConnectionFamilyIdState = realtimeConnectionFamilyIdState,
            pendingRealtimeAuthRefreshReasonState = pendingRealtimeAuthRefreshReasonState,
            pendingRealtimeAuthRefreshPreviousFamilyIdState = pendingRealtimeAuthRefreshPreviousFamilyIdState,
            realtimeReconciledOwnerGenerationState = realtimeReconciledOwnerGenerationState,
        )
    }
}

/**
 * Reconciles the host's realtime session for [selectedServerId] against the live process
 * authority. Shared by both [AppShellExternalLinkNavigationEffects]'s composition effect and
 * covered-shell cross-server activation so switching servers while inside a conversation connects
 * the new server's realtime socket without waiting for the shell to recompose.
 */
internal fun appShellReconcileRealtimeNow(
    sharedStores: RaftSharedStoreProvider,
    bridge: build.raft.app.base.BridgeModule,
    storeScope: RaftShellStoreScope,
    appShellAgentDetailStore: SharedAgentDetailStore,
    processRealtimeAuthority: build.raft.app.data.RealtimeScopeAuthority?,
    selectedServerId: String?,
    realtimeConnectionFamilyIdState: MutableState<String?>,
    pendingRealtimeAuthRefreshReasonState: MutableState<String?>,
    pendingRealtimeAuthRefreshPreviousFamilyIdState: MutableState<String?>,
    realtimeReconciledOwnerGenerationState: MutableState<Long>,
) {
    val multiSessionRealtime = raftMultiServerRealtimeEnabled()
    val normalizedServerId = selectedServerId?.trim()?.takeIf(String::isNotBlank)
    normalizedServerId?.let { serverId ->
        raftProcessRealtimeSessionDemand.claim(storeScope.shellInstanceId, serverId)
    }
    if (
        !multiSessionRealtime &&
        !raftShellOwnsProcessRealtime(storeScope.shellInstanceId, raftMultiShellHostEnabled())
    ) {
        bridge.log(
            "app_shell_realtime_reconcile_skip reason=background_window " +
                "serverId=${normalizedServerId.orEmpty()}"
        )
        pendingRealtimeAuthRefreshReasonState.value?.let { reason ->
            pendingRealtimeAuthRefreshReasonState.value = null
            pendingRealtimeAuthRefreshPreviousFamilyIdState.value = null
            bridge.realtimeAuthRefreshFinished(reason, success = true)
        }
        return
    }
    realtimeReconciledOwnerGenerationState.value = raftProcessRealtimeOwnerGeneration()
    if (!multiSessionRealtime) {
        noteRaftShellRealtimeServer(normalizedServerId.takeIf { raftMultiShellHostEnabled() })
    }
    val environment = sharedStores.apiEnvironmentStore.current()
    val desired =
        if (multiSessionRealtime) {
            realtimeProcessDesiredSession(
                authority = processRealtimeAuthority,
                environmentId = environment.apiBaseUrl,
                socketUrl = environment.socketBaseUrl,
                currentServerId = normalizedServerId,
                serverIdsFor = { granted ->
                    raftProcessRealtimeSessionDemand.desiredServerIds(
                        grantedServerIds = granted,
                        selectedServerId = normalizedServerId,
                        nowMillis = defaultNowMillis(),
                        enabled = true,
                    )
                },
            )
        } else {
            realtimeProcessDesiredSession(
                authority = processRealtimeAuthority,
                environmentId = environment.apiBaseUrl,
                socketUrl = environment.socketBaseUrl,
                currentServerId = normalizedServerId,
            )
        }
    realtimeConnectionFamilyIdState.value = desired?.connectionFamilyId
    appShellAgentDetailStore.dispatch(SharedAgentDetailIntent.ResetAgentActivitySeq)
    bridge.realtimeReconcile(
        serverIds = desired?.serverIds.orEmpty(),
        accessToken = desired?.accessToken.orEmpty(),
        environmentId = desired?.environmentId.orEmpty(),
        socketUrl = desired?.socketUrl ?: environment.socketBaseUrl,
        forceReconnect = false,
        disconnectReason = GeneratedRealtimeContract.DisconnectReason.AuthInvalid,
        authorityScopeLeaseId = processRealtimeAuthority?.witness?.scopeLeaseId.orEmpty(),
        authorityPrincipalId = processRealtimeAuthority?.witness?.principalId.orEmpty(),
        authorityAuthGeneration = processRealtimeAuthority?.witness?.authGeneration ?: 0L,
        authorityConnectionFamilyId = processRealtimeAuthority?.witness?.connectionFamilyId.orEmpty(),
        multiSession = multiSessionRealtime,
    )
    val familyId = desired?.connectionFamilyId
    pendingRealtimeAuthRefreshReasonState.value?.let { reason ->
        if (
            pendingRealtimeAuthRefreshPreviousFamilyIdState.value == null ||
            pendingRealtimeAuthRefreshPreviousFamilyIdState.value != familyId
        ) {
            pendingRealtimeAuthRefreshReasonState.value = null
            pendingRealtimeAuthRefreshPreviousFamilyIdState.value = null
            bridge.realtimeAuthRefreshFinished(reason, success = true)
            bridge.log(
                "shared_realtime_auth_refresh_success reason=$reason " +
                    "serverCount=${desired?.serverIds?.size ?: 0}"
            )
        }
    }
}

/**
 * Executes an Activity-tab notification open outside composition (even while AppShell is covered
 * by a conversation page): switches servers if needed, selects Activity, and pops covering pages
 * back to the live shell root so the user sees the Activity tab immediately.
 */
internal suspend fun appShellOpenNotificationActivityTarget(
    targetServerId: String,
    authGateViewModel: SharedAuthGateViewModel,
    selectedServerStore: SelectedServerStore,
    authDataSource: SharedAuthDataSource,
    homeShellStore: SharedHomeShellStore,
    foregroundBannerStore: SharedForegroundBannerStore,
    pager: Pager,
    bridge: build.raft.app.base.BridgeModule,
    liveNavigationStoreScope: (String?) -> RaftShellStoreScope,
    onSelectActivityTab: (serverId: String) -> Unit,
    onReconcileRealtime: (serverId: String) -> Unit,
    serverUnavailableMessage: String,
    signInMessage: String,
    homePushSelection: AppShellHomePushSelection? = null,
): Boolean {
    val liveSession = (authGateViewModel.state.value as? SharedAuthGateState.Ready)?.session ?: return false
    if (liveSession.servers.none { it.id == targetServerId }) {
        bridge.logWarn("notification_open_activity_drop reason=unknown_server targetServerId=$targetServerId")
        return true
    }
    foregroundBannerStore.incomingNavigation.closeAll()
    val currentServerId =
        selectedServerStore.selectedServerId.value?.trim()?.takeIf(String::isNotBlank)
            ?: liveSession.currentServerId
    if (currentServerId != targetServerId) {
        when (val result = authDataSource.selectServer(targetServerId)) {
            is SharedAuthResult.Success -> {
                // A held Home selection names the old server's conversation (#proj-mobile:#603).
                // Cancelled only once the switch succeeded: a failed switch returns without a pop,
                // and the conversation still sliding in must keep its selection. On the same
                // server, the pop below ends the push as Undone, which drops the held actions.
                homePushSelection?.cancel("notification_activity_open")
                authGateViewModel.dispatch(SharedAuthGateIntent.ServerReady(result.data))
                homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedConversation(null))
                homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.SelectServer(targetServerId)))
                onReconcileRealtime(targetServerId)
            }
            is SharedAuthResult.Failure -> {
                bridge.logWarn("notification_open_activity_drop reason=${result.code.name} targetServerId=$targetServerId")
                bridge.errorToast(serverUnavailableMessage, result.traceId)
                return true
            }
            SharedAuthResult.Unauthenticated -> {
                bridge.logWarn("notification_open_activity_drop reason=unauthenticated targetServerId=$targetServerId")
                bridge.toast(signInMessage)
                return true
            }
        }
    }
    onSelectActivityTab(targetServerId)
    pager.popToAppShellRoot(storeScope = liveNavigationStoreScope(targetServerId))
    bridge.log("notification_open_activity_done targetServerId=$targetServerId")
    return true
}

/**
 * Executes an installed-App notification open outside composition (even while AppShell is covered
 * by a conversation page): switches servers if needed, clears stale pages from the previous server,
 * and opens the Marketplace detail page for [appId].
 */
internal suspend fun appShellOpenNotificationAppTarget(
    targetServerId: String,
    appId: String,
    authGateViewModel: SharedAuthGateViewModel,
    selectedServerStore: SelectedServerStore,
    authDataSource: SharedAuthDataSource,
    homeShellStore: SharedHomeShellStore,
    foregroundBannerStore: SharedForegroundBannerStore,
    pager: Pager,
    bridge: build.raft.app.base.BridgeModule,
    liveNavigationStoreScope: (String?) -> RaftShellStoreScope,
    onDismissServerMenu: () -> Unit,
    onReconcileRealtime: (serverId: String) -> Unit,
    serverUnavailableMessage: String,
    signInMessage: String,
    homePushSelection: AppShellHomePushSelection? = null,
): Boolean {
    val liveSession = (authGateViewModel.state.value as? SharedAuthGateState.Ready)?.session ?: return false
    if (liveSession.servers.none { it.id == targetServerId }) {
        bridge.logWarn("notification_open_app_drop reason=unknown_server targetServerId=$targetServerId")
        return true
    }
    foregroundBannerStore.incomingNavigation.closeAll()
    val currentServerId =
        selectedServerStore.selectedServerId.value?.trim()?.takeIf(String::isNotBlank)
            ?: liveSession.currentServerId
    var switchedServer = false
    if (currentServerId != targetServerId) {
        when (val result = authDataSource.selectServer(targetServerId)) {
            is SharedAuthResult.Success -> {
                switchedServer = true
                // A held Home selection names the old server's conversation (#proj-mobile:#603).
                homePushSelection?.cancel("notification_app_open")
                authGateViewModel.dispatch(SharedAuthGateIntent.ServerReady(result.data))
                homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedConversation(null))
                homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.SelectServer(targetServerId)))
                onReconcileRealtime(targetServerId)
            }
            is SharedAuthResult.Failure -> {
                bridge.logWarn("notification_open_app_drop reason=${result.code.name} targetServerId=$targetServerId")
                bridge.errorToast(serverUnavailableMessage, result.traceId)
                return true
            }
            SharedAuthResult.Unauthenticated -> {
                bridge.logWarn("notification_open_app_drop reason=unauthenticated targetServerId=$targetServerId")
                bridge.toast(signInMessage)
                return true
            }
        }
    }
    onDismissServerMenu()
    val clearToShellRoot =
        appShellShouldClearToShellRoot(
            switchedServer = switchedServer,
            targetServerId = targetServerId,
            hostTopPage = pager.host?.navigator?.topPage(),
        )
    pager.openSettingsMarketplacePage(
        storeScope = liveNavigationStoreScope(targetServerId),
        installedAppId = appId,
        clearToShellRoot = clearToShellRoot,
    )
    bridge.log("notification_open_app_done targetServerId=$targetServerId appId=$appId clearToShellRoot=$clearToShellRoot")
    return true
}

/**
 * Executes an agent-DM link open (`/s/<slug>/agent/<agentId>?intent=dm` or
 * `/s/<slug>/members?profile=agent:<agentId>&intent=dm`, `botiverse/slock#19070`) outside
 * composition via [executeRaftAgentDmLink].
 */
internal suspend fun appShellOpenAgentDmLink(
    taken: RaftPendingAgentDmLink,
    liveNav: AppShellLiveNavigationState,
    navigationIntake: RaftShellNavigationIntake,
    onDismissServerMenu: () -> Unit,
    serverUnavailableMessage: String,
    signInMessage: String,
    draftPresetText: (RaftAgentDmDraftPreset) -> String,
) {
    val sharedStores = liveNav.sharedStores
    val storeScope = liveNav.storeScope
    val bridge = liveNav.bridge
    val pager = liveNav.pager
    val lazyChannelRepository = lazy {
        RealChannelRepository(
            sessionStore = sharedStores.authStore(storeScope),
            networkClient = sharedStores.networkClient(storeScope),
            warningLogger = { message -> bridge.logWarn("agent_dm_link_channel_repository $message") },
        )
    }
    executeRaftAgentDmLink(
        taken = taken,
        host =
            object : RaftAgentDmLinkExecutionHost {
                override fun currentSession(): StoredAuthSession? = liveNav.liveReadySession()

                override fun currentSelectedServerId(): String? = liveNav.liveReadyServerId()

                override suspend fun selectServer(targetServerId: String): SharedAuthResult<StoredAuthSession> =
                    liveNav.authDataSource.selectServer(targetServerId)

                override fun onServerSwitched(updatedSession: StoredAuthSession, targetServerId: String) {
                    liveNav.homePushSelection?.cancel("agent_dm_link_open")
                    liveNav.authGateViewModel.dispatch(SharedAuthGateIntent.ServerReady(updatedSession))
                    liveNav.homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedConversation(null))
                    liveNav.homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.SelectServer(targetServerId)))
                    liveNav.reconcileLiveRealtimeForServer(targetServerId)
                }

                override fun onServerSwitchFailed(result: SharedAuthResult.Failure, targetServerId: String) {
                    bridge.logWarn("agent_dm_link_drop reason=${result.code.name} targetServerId=$targetServerId")
                    bridge.errorToast(serverUnavailableMessage, result.traceId)
                }

                override fun onUnauthenticated(targetServerId: String) {
                    bridge.logWarn("agent_dm_link_drop reason=unauthenticated targetServerId=$targetServerId")
                    bridge.toast(signInMessage)
                }

                override fun onDismissServerMenu() = onDismissServerMenu()

                override fun openServerNotFound() {
                    pager.openRaftMessageLinkNotFoundPage(liveNav.liveNavigationStoreScope())
                }

                override suspend fun awaitServerMembers(serverId: ServerId): List<MemberProfile> {
                    val membersStore = sharedStores.serverMembersStore(storeScope)
                    val entry = membersStore.currentServerMembersEntry(serverId)
                    if (shouldLoadMembersForAgentDmLink(entry)) {
                        runCatchingPreservingCancellation {
                            membersStore.refreshMembers(
                                serverId = serverId,
                                priority = DataRequestPriority.Foreground,
                                force = false,
                                reason = "agent_dm_link",
                            )
                        }
                    }
                    return membersStore.currentServerMembers(serverId)
                }

                override fun homeSnapshotFor(serverId: ServerId): HomeSnapshot? =
                    liveNav.homeStore.snapshotFor(serverId)

                override suspend fun supplementOpenedDirectMessage(
                    authority: OpenedDirectMessageAuthority,
                    conversation: HomeDirectMessageRow,
                ) {
                    liveNav.homeStore.supplementOpenedDirectMessage(authority, conversation)
                }

                override fun channelRepository(): ChannelRepository = lazyChannelRepository.value

                override fun enqueueDirectMessageNavigation(intent: WindowNavigationIntent): Boolean =
                    navigationIntake.enqueue(intent)

                override fun fillEmptyDirectMessageDraft(
                    targetServerId: String,
                    conversation: HomeDirectMessageRow,
                    preset: RaftAgentDmDraftPreset,
                ): Boolean =
                    sharedStores.composerDraftPersistSlice.fillEmptyDraftText(
                        draftKey = agentDmLinkComposerDraftKey(conversation),
                        text = draftPresetText(preset),
                        serverId = targetServerId,
                    )

                override fun openFallbackAgentProfile(
                    targetServerId: String,
                    agentId: String,
                    agent: MemberProfile?,
                    switchedServer: Boolean,
                    reason: String,
                ) {
                    val identity =
                        MemberDetailIdentity(
                            memberId = MemberId(agentId),
                            kind = MemberKind.Agent,
                            sourceServerId = ServerId(targetServerId),
                        )
                    val pageData = homeSearchMemberDetailPageData(identity, raftFallbackDateTimeContext())
                    if (pageData == null) {
                        bridge.logWarn(
                            "agent_dm_link_fallback_skip reason=invalid_page_data fallbackReason=$reason " +
                                "targetServerId=$targetServerId agentId=$agentId"
                        )
                        return
                    }
                    if (agent != null) {
                        val seedMember = agent.copy(serverId = agent.serverId ?: ServerId(targetServerId))
                        liveNav.appShellAgentDetailStore.dispatch(SharedAgentDetailIntent.SeedDetailFromMember(seedMember))
                    }
                    val clearToShellRoot =
                        appShellShouldClearToShellRoot(
                            switchedServer = switchedServer,
                            targetServerId = targetServerId,
                            hostTopPage = pager.host?.navigator?.topPage(),
                        )
                    pager.openRaftPage(
                        pageName = MEMBER_DETAIL_PAGE,
                        pageData = pageData.withRaftClearToShellRoot(clearToShellRoot),
                        storeScopeOverride = liveNav.liveNavigationStoreScope(targetServerId),
                    )
                    bridge.log(
                        "agent_dm_link_fallback reason=$reason id=${taken.id} source=${taken.source} " +
                            "targetServerId=$targetServerId agentId=$agentId clearToShellRoot=$clearToShellRoot"
                    )
                }

                override fun log(message: String) = bridge.log(message)
            },
    )
}

/**
 * The composer draft key of [conversation]'s root composer: the key the DM's thread page reads
 * its draft from (built as the Share-to-Raft handoff builds it), or null when it can't be built.
 */
internal fun agentDmLinkComposerDraftKey(conversation: HomeDirectMessageRow): String? =
    buildStandaloneConversationThreadLaunchPayload(
        conversation = conversation.toThreadLaunchConversationIdentity(),
        timeContext = null,
    )?.threadComposerDraftKey()

/**
 * Executes a setup-dialog link (`/s/<slug>/…?dialog=add-computer|create-agent`,
 * `botiverse/slock#19569`) outside composition via [executeRaftSetupDialogLink]: the server's
 * native Computers page, which opens Add Computer or Create Agent once it has loaded.
 */
/** The shell's side of [executeRaftSetupDialogLink] and [switchToRaftLinkServer]. */
internal fun appShellSetupDialogLinkExecutionHost(
    liveNav: AppShellLiveNavigationState,
    onDismissServerMenu: () -> Unit,
    serverUnavailableMessage: String,
    signInMessage: String,
): RaftSetupDialogLinkExecutionHost {
    val bridge = liveNav.bridge
    val pager = liveNav.pager
    return object : RaftSetupDialogLinkExecutionHost {
        override fun currentSession(): StoredAuthSession? = liveNav.liveReadySession()

        override fun currentSelectedServerId(): String? = liveNav.liveReadyServerId()

        override suspend fun selectServer(targetServerId: String): SharedAuthResult<StoredAuthSession> =
            liveNav.authDataSource.selectServer(targetServerId)

        override fun onServerSwitched(updatedSession: StoredAuthSession, targetServerId: String) {
            liveNav.homePushSelection?.cancel("setup_dialog_link_open")
            liveNav.authGateViewModel.dispatch(SharedAuthGateIntent.ServerReady(updatedSession))
            liveNav.homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedConversation(null))
            liveNav.homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.SelectServer(targetServerId)))
            liveNav.reconcileLiveRealtimeForServer(targetServerId)
        }

        override fun onServerSwitchFailed(result: SharedAuthResult.Failure, targetServerId: String) {
            bridge.logWarn("setup_dialog_link_drop reason=${result.code.name} targetServerId=$targetServerId")
            bridge.errorToast(serverUnavailableMessage, result.traceId)
        }

        override fun onUnauthenticated(targetServerId: String) {
            bridge.logWarn("setup_dialog_link_drop reason=unauthenticated targetServerId=$targetServerId")
            bridge.toast(signInMessage)
        }

        override fun onDismissServerMenu() = onDismissServerMenu()

        override fun openServerNotFound() {
            pager.openRaftMessageLinkNotFoundPage(liveNav.liveNavigationStoreScope())
        }

        override fun openComputers(targetServerId: String, dialog: RaftSetupDialog?, switchedServer: Boolean) {
            pager.openSettingsComputersPage(
                storeScope = liveNav.liveNavigationStoreScope(targetServerId),
                openAddComputer = dialog == RaftSetupDialog.AddComputer,
                openCreateAgent = dialog == RaftSetupDialog.CreateAgent,
            )
        }

        override fun log(message: String) = bridge.log(message)
    }
}

internal suspend fun appShellOpenSetupDialogLink(
    taken: RaftPendingSetupDialogLink,
    liveNav: AppShellLiveNavigationState,
    onDismissServerMenu: () -> Unit,
    serverUnavailableMessage: String,
    signInMessage: String,
) {
    executeRaftSetupDialogLink(
        taken = taken,
        host = appShellSetupDialogLinkExecutionHost(liveNav, onDismissServerMenu, serverUnavailableMessage, signInMessage),
    )
}

/** Opens a taken `/servers` link as the choose-or-create server page (the server menu's Create server). */
internal fun appShellOpenServerPickerLink(
    taken: RaftPendingServerPickerLink,
    liveNav: AppShellLiveNavigationState,
    onDismissServerMenu: () -> Unit,
) {
    val pager = liveNav.pager
    val bridge = liveNav.bridge
    onDismissServerMenu()
    if (pager.host?.navigator?.topPage()?.pageName == AUTH_CHOOSE_SERVER_PAGE) {
        bridge.log("server_picker_link_open_skipped reason=already_on_top id=${taken.id} source=${taken.source}")
    } else {
        bridge.log("server_picker_link_open id=${taken.id} source=${taken.source}")
        pager.openAuthChooseServerPage(
            storeScope = liveNav.liveNavigationStoreScope(null),
            documentShell = pager.pageData.params.optBoolean(RAFT_DOCUMENT_SHELL, false),
        )
    }
}

/**
 * Runs [navigationIntake] while the shell shows the current server's setup instead of Home:
 * `RaftAppShellReadyContent` returns at its setup admission gate before
 * [AppShellExternalLinkNavigationEffects], whose effect is the Home host's intake run. Without this
 * no intake ran there, so a setup-dialog link tapped after another one switched to a server with
 * no computers (the recap's "Create agent" after "Add computer") was never taken
 * ([RaftSetupBlockedShellNavigationIntakeHost]).
 */
@Composable
@NonRestartableComposable
internal fun AppShellSetupBlockedLinkIntakeEffect(
    liveNav: AppShellLiveNavigationState,
    navigationIntake: RaftShellNavigationIntake,
    onDismissServerMenu: () -> Unit,
    serverUnavailableMessage: String,
    signInMessage: String,
) {
    val latestOnDismissServerMenu by rememberUpdatedState(onDismissServerMenu)
    val latestServerUnavailableMessage by rememberUpdatedState(serverUnavailableMessage)
    val latestSignInMessage by rememberUpdatedState(signInMessage)
    LaunchedEffect(navigationIntake, liveNav) {
        navigationIntake.run(
            RaftSetupBlockedShellNavigationIntakeHost(
                signedIn = liveNav::livePageLinkSessionReady,
                openSetupDialog = { taken ->
                    appShellOpenSetupDialogLink(
                        taken = taken,
                        liveNav = liveNav,
                        onDismissServerMenu = latestOnDismissServerMenu,
                        serverUnavailableMessage = latestServerUnavailableMessage,
                        signInMessage = latestSignInMessage,
                    )
                },
                openServerPicker = { taken ->
                    appShellOpenServerPickerLink(taken = taken, liveNav = liveNav, onDismissServerMenu = latestOnDismissServerMenu)
                },
                closeCover = { liveNav.foregroundBannerStore.incomingNavigation.closeAll() },
                switchToServer = { serverSlug ->
                    switchToRaftLinkServer(
                        serverSlug = serverSlug,
                        host =
                            appShellSetupDialogLinkExecutionHost(
                                liveNav = liveNav,
                                onDismissServerMenu = latestOnDismissServerMenu,
                                serverUnavailableMessage = latestServerUnavailableMessage,
                                signInMessage = latestSignInMessage,
                            ),
                    )
                },
                shellId = liveNav.storeScope.shellInstanceId,
                observeLive = { wake -> liveNav.authGateViewModel.state.collect { wake() } },
                logger = liveNav.bridge::log,
            )
        )
    }
}

// Moved verbatim out of RaftAppShellReadyContent (JVM method size; #4802, task #102).
@Composable
@NonRestartableComposable
internal fun AppShellExternalLinkNavigationEffects(
    liveNav: AppShellLiveNavigationState,
    adaptivePane: RaftAdaptivePaneState,
    desktopModeOnLargeScreenState: MutableState<Boolean>,
    processRealtimeAuthorityState: State<build.raft.app.data.RealtimeScopeAuthority?>,
    canonicalFinalSelectedServerId: String?,
    linkNavigator: RaftLinkNavigator,
    navigationIntake: RaftShellNavigationIntake,
    authoritativeHomeStartAllowed: Boolean,
    realtimeAuthorityConnectTickState: MutableState<Int>,
    realtimeShellForegroundTickState: MutableState<Int>,
    latestNavigationReadinessState: State<() -> WindowNavigationReadiness?>,
    latestNavigationPerformState: State<suspend (WindowNavigationAction) -> Unit>,
    latestResolveMessageLinkState: State<suspend (RaftPendingMessageLink) -> WindowNavigationIntent?>,
    onSelectActivityTab: (serverId: String) -> Unit,
    onDismissServerMenu: () -> Unit,
    serverUnavailableMessage: String,
    signInMessage: String,
    sendPromptHostState: AppShellSendPromptHostState,
) {
    val sharedStores = liveNav.sharedStores
    val pager = liveNav.pager
    val bridge = liveNav.bridge
    val storeScope = liveNav.storeScope
    val authGateViewModel = liveNav.authGateViewModel
    val selectedServerStore = liveNav.selectedServerStore
    val homeStore = liveNav.homeStore
    val homeActivityStore = liveNav.homeActivityStore
    val foregroundBannerStore = liveNav.foregroundBannerStore
    val processRealtimeAuthority by processRealtimeAuthorityState
    val realtimeAuthorityConnectTick by realtimeAuthorityConnectTickState
    val realtimeShellForegroundTick by realtimeShellForegroundTickState
    val latestNavigationReadiness by latestNavigationReadinessState
    val latestNavigationPerform by latestNavigationPerformState
    val latestResolveMessageLink by latestResolveMessageLinkState
    val latestOnSelectActivityTab by rememberUpdatedState(onSelectActivityTab)
    val latestOnDismissServerMenu by rememberUpdatedState(onDismissServerMenu)
    val latestOpenNotificationActivityTarget by rememberUpdatedState<suspend (String) -> Boolean> { targetServerId ->
        appShellOpenNotificationActivityTarget(
            targetServerId = targetServerId,
            authGateViewModel = liveNav.authGateViewModel,
            selectedServerStore = liveNav.selectedServerStore,
            authDataSource = liveNav.authDataSource,
            homeShellStore = liveNav.homeShellStore,
            foregroundBannerStore = liveNav.foregroundBannerStore,
            pager = liveNav.pager,
            bridge = liveNav.bridge,
            liveNavigationStoreScope = liveNav::liveNavigationStoreScope,
            onSelectActivityTab = latestOnSelectActivityTab,
            onReconcileRealtime = liveNav::reconcileLiveRealtimeForServer,
            serverUnavailableMessage = serverUnavailableMessage,
            signInMessage = signInMessage,
            homePushSelection = liveNav.homePushSelection,
        )
    }
    val latestOpenNotificationAppTarget by rememberUpdatedState<suspend (String, String) -> Boolean> { targetServerId, appId ->
        appShellOpenNotificationAppTarget(
            targetServerId = targetServerId,
            appId = appId,
            authGateViewModel = liveNav.authGateViewModel,
            selectedServerStore = liveNav.selectedServerStore,
            authDataSource = liveNav.authDataSource,
            homeShellStore = liveNav.homeShellStore,
            foregroundBannerStore = liveNav.foregroundBannerStore,
            pager = liveNav.pager,
            bridge = liveNav.bridge,
            liveNavigationStoreScope = liveNav::liveNavigationStoreScope,
            onDismissServerMenu = latestOnDismissServerMenu,
            onReconcileRealtime = liveNav::reconcileLiveRealtimeForServer,
            serverUnavailableMessage = serverUnavailableMessage,
            signInMessage = signInMessage,
            homePushSelection = liveNav.homePushSelection,
        )
    }
    val latestOpenArtifactLink by rememberUpdatedState<(RaftPendingArtifactLink) -> Unit> { taken ->
        RaftArtifactOpenTrace.tap("deep_link", taken.target.id)
        if (!pager.openRaftArtifactViewerPage(taken.target, liveNav.liveNavigationStoreScope(null))) {
            RaftArtifactOpenTrace.mark("browser_fallback", "reason=no_page_scope")
            linkNavigator.open(artifactWebUrl(sharedStores.apiEnvironmentStore.current().webUrl, taken.target), RaftLinkOpenIntent.RaftWebPage)
        }
    }
    val latestNavigationAccountId by rememberUpdatedState { liveNav.liveReadySession()?.user?.id?.takeIf(String::isNotBlank) }
    // An external channel invite link: its page, which reads the invite for this account.
    val latestOpenExternalInviteLink by rememberUpdatedState<(RaftPendingExternalInviteLink) -> Unit> { taken ->
        if (!pager.openExternalInvitePage(taken.token, liveNav.liveNavigationStoreScope(null))) {
            bridge.log("external_invite_link_open result=browser_fallback reason=no_page_scope")
            linkNavigator.open(
                sharedSettingsResolvedWebBaseUrl(sharedStores.apiEnvironmentStore.current().webUrl) +
                    "/external-invite/" + taken.token.encodeInviteTokenSegment()
            )
        }
    }
    // A server join link (`/join/{token}`), tapped in a message or opened from outside: the join
    // page, which reads the link and joins for this account.
    val latestOpenServerJoinLink by rememberUpdatedState<(RaftPendingExternalInviteLink) -> Unit> { taken ->
        if (!pager.openServerJoinPage(taken.token, liveNav.liveNavigationStoreScope(null))) {
            bridge.log("server_join_link_open result=browser_fallback reason=no_page_scope")
            linkNavigator.open(
                sharedSettingsResolvedWebBaseUrl(sharedStores.apiEnvironmentStore.current().webUrl) +
                    "/join/" + taken.token.encodeInviteTokenSegment(),
                RaftLinkOpenIntent.RaftWebPage,
            )
        }
    }
    val latestOpenSendPromptLink by rememberUpdatedState<(RaftPendingSendPromptLink) -> Unit> { taken ->
        val serverId =
            selectedServerStore.selectedServerId.value?.takeIf(String::isNotBlank)
                ?: liveNav.liveReadySession()?.currentServerId?.takeIf(String::isNotBlank)
                ?: canonicalFinalSelectedServerId?.takeIf(String::isNotBlank)
        sendPromptHostState.open(serverId = serverId, prompt = taken.link.prompt)
    }
    val latestOpenDataExportLink by rememberUpdatedState<suspend (RaftPendingDataExportLink) -> Unit> { taken ->
        val session = liveNav.liveReadySession()
        val webBaseUrl = sharedStores.apiEnvironmentStore.current().webUrl
        for (serverId in raftDataExportFlagServerIdsToPrefetch(taken.link, session)) {
            val id = ServerId(serverId)
            if (!sharedStores.serverFeatureFlags.snapshotFor(id).resolved) {
                runCatchingPreservingCancellation { sharedStores.serverFeatureFlags.prefetch(id) }
            }
        }
        when (
            val action =
                resolveRaftDataExportLinkAction(
                    link = taken.link,
                    session = session,
                    webBaseUrl = webBaseUrl,
                    isFlagEnabledForServer = { id ->
                        sharedStores.serverFeatureFlags.isDataExportEnabled(ServerId(id))
                    },
                )
        ) {
            is RaftDataExportLinkAction.OpenSettingsWebView -> {
                bridge.log(
                    "data_export_link_open target=webview hasServer=${action.serverId != null} source=${taken.source}"
                )
                pager.openSettingsDataPrivacyPage(
                    storeScope = liveNav.liveNavigationStoreScope(action.serverId),
                    exportId = action.exportId,
                    serverId = action.serverId,
                )
            }
            is RaftDataExportLinkAction.OpenWebFallback -> {
                bridge.log(
                    "data_export_link_open target=browser reason=flag_off_or_unresolved source=${taken.source}"
                )
                linkNavigator.open(action.url, RaftLinkOpenIntent.RaftWebPageInBrowser)
            }
        }
    }
    val dmDraftPresetHello = stringResource(Res.string.agent_dm_draft_preset_hello)
    val latestOpenAgentDmLink by rememberUpdatedState<suspend (RaftPendingAgentDmLink) -> Unit> { taken ->
        appShellOpenAgentDmLink(
            taken = taken,
            liveNav = liveNav,
            navigationIntake = navigationIntake,
            onDismissServerMenu = latestOnDismissServerMenu,
            serverUnavailableMessage = serverUnavailableMessage,
            signInMessage = signInMessage,
            draftPresetText = { preset ->
                when (preset) {
                    RaftAgentDmDraftPreset.Hello -> dmDraftPresetHello
                }
            },
        )
    }
    val latestOpenSetupDialogLink by rememberUpdatedState<suspend (RaftPendingSetupDialogLink) -> Unit> { taken ->
        appShellOpenSetupDialogLink(
            taken = taken,
            liveNav = liveNav,
            onDismissServerMenu = latestOnDismissServerMenu,
            serverUnavailableMessage = serverUnavailableMessage,
            signInMessage = signInMessage,
        )
    }
    // `/servers` (the 2026 recap's "Create server", a link in a message): the app's own
    // choose-or-create server page, as the server menu's Create server opens it.
    val latestOpenServerPickerLink by rememberUpdatedState<(RaftPendingServerPickerLink) -> Unit> { taken ->
        appShellOpenServerPickerLink(taken = taken, liveNav = liveNav, onDismissServerMenu = latestOnDismissServerMenu)
    }
    val latestOpenDownloadCenter by rememberUpdatedState<(RaftPendingDownloadCenterLaunch) -> Unit> { taken ->
        val topPageName = pager.host?.navigator?.topPage()?.pageName
        if (topPageName == SETTINGS_STORAGE_PAGE) {
            bridge.log("download_center_open_skipped reason=already_on_top source=${taken.source}")
        } else {
            bridge.log("download_center_open source=${taken.source}")
            pager.openSettingsStoragePage(liveNav.liveNavigationStoreScope(null))
        }
    }
    val latestNavigationTopPageCheck by rememberUpdatedState {
        val currentDesktopMode = desktopModeOnLargeScreenState.value
        val wideSplitPaneActive =
            raftAdaptiveNavRailActive(
                desktopModeEnabled = currentDesktopMode,
                paneState = adaptivePane,
            )
        val hostNavigator = pager.host?.navigator
        val hostTopPage = hostNavigator?.topPage()
        val fallbackRoute = foregroundBannerStore.visibleRouteIdentity()
        val resolved =
            raftResolveNavigationTopPageRoute(
                wideSplitPaneActive = wideSplitPaneActive,
                hostTopPage = hostTopPage,
                fallbackVisibleRoute = { fallbackRoute },
            )
        val hasStringPayload =
            (hostTopPage?.pageData?.get("payload") as? kotlinx.serialization.json.JsonPrimitive)?.isString == true
        val diagnostics =
            "wideSplitPane=$wideSplitPaneActive desktopMode=$currentDesktopMode " +
                "paneLayout=${adaptivePane.layout.name} hostNull=${pager.host == null} " +
                "hostTopPage=${hostTopPage?.pageName ?: "null"} " +
                "hostTopHasPayload=$hasStringPayload hostTopKeys=${hostTopPage?.pageData?.size ?: 0} " +
                "fallbackInstance=${fallbackRoute?.instanceKey.orEmpty()}"
        RaftNavigationTopPageCheck(route = resolved, diagnostics = diagnostics)
    }
    val latestFocusTopConversationMessage by rememberUpdatedState<(HomeMessageOpenRequest, String) -> Unit> { request, source ->
        val messageId = request.anchorMessageId?.trim()?.takeIf(String::isNotBlank) ?: return@rememberUpdatedState
        val result =
            foregroundBannerStore.topPageFocus.dispatch(
                targetRoute = request.conversationIdentity.resolveThreadRouteIdentity(),
                messageId = messageId,
                source = source,
            )
        bridge.log(
            "window_navigation_top_page_focus source=$source " +
                "threadId=${request.conversationIdentity.threadId.value} " +
                "focusedMessageId=$messageId " +
                "delivery=${if (result?.deliveredImmediately == true) "immediate" else if (result != null) "pending" else "dropped"} " +
                "nonce=${result?.request?.nonce ?: 0L}"
        )
    }
    LaunchedEffect(navigationIntake, authGateViewModel, selectedServerStore, homeStore, homeActivityStore) {
        navigationIntake.run(
            object : RaftShellNavigationIntakeHost {
                override fun messageLinkSessionReady(): Boolean = liveNav.liveMessageLinkSessionReady()

                override fun pageLinkSessionReady(): Boolean = liveNav.livePageLinkSessionReady()

                override suspend fun resolveMessageLink(taken: RaftPendingMessageLink): WindowNavigationIntent? =
                    latestResolveMessageLink(taken)

                override fun openArtifactLink(taken: RaftPendingArtifactLink) = latestOpenArtifactLink(taken)

                override fun openExternalInviteLink(taken: RaftPendingExternalInviteLink) = latestOpenExternalInviteLink(taken)

                override fun openServerJoinLink(taken: RaftPendingExternalInviteLink) = latestOpenServerJoinLink(taken)

                override fun openSendPromptLink(taken: RaftPendingSendPromptLink) = latestOpenSendPromptLink(taken)

                override suspend fun openDataExportLink(taken: RaftPendingDataExportLink) = latestOpenDataExportLink(taken)

                override suspend fun openAgentDmLink(taken: RaftPendingAgentDmLink) = latestOpenAgentDmLink(taken)

                override suspend fun openSetupDialogLink(taken: RaftPendingSetupDialogLink) = latestOpenSetupDialogLink(taken)

                override fun openServerPickerLink(taken: RaftPendingServerPickerLink) = latestOpenServerPickerLink(taken)

                override fun openDownloadCenter(taken: RaftPendingDownloadCenterLaunch) = latestOpenDownloadCenter(taken)

                override fun currentAccountId(): String? = latestNavigationAccountId()

                override fun shellInstanceId(): String = storeScope.shellInstanceId

                override fun readiness(): WindowNavigationReadiness? = latestNavigationReadiness()

                override fun topPageRoute(): ThreadRouteIdentity? = latestNavigationTopPageCheck().route

                override fun checkTopPage(): RaftNavigationTopPageCheck = latestNavigationTopPageCheck()

                override fun focusTopConversationMessage(request: HomeMessageOpenRequest, source: String) =
                    latestFocusTopConversationMessage(request, source)

                override suspend fun closeIncomingNavigationCover(): Boolean = foregroundBannerStore.incomingNavigation.closeAll()

                override suspend fun observeLiveUpdates(wake: () -> Unit) {
                    coroutineScope {
                        launch { authGateViewModel.state.collect { wake() } }
                        launch { selectedServerStore.selectedServerId.collect { wake() } }
                        launch { homeStore.state.collect { wake() } }
                        launch { homeStore.observeConversationDirectories().collect { wake() } }
                        launch { homeActivityStore.state.collect { wake() } }
                        // Readiness also reads the shell's composed state (server, setup admission,
                        // page visible), which the flows above do not cover: wake when it flips.
                        launch { snapshotFlow { liveNav.liveMessageLinkSessionReady() }.collect { wake() } }
                    }
                }

                override suspend fun openNotificationActivityTarget(serverId: String): Boolean =
                    latestOpenNotificationActivityTarget(serverId)

                override suspend fun openNotificationAppTarget(serverId: String, appId: String): Boolean =
                    latestOpenNotificationAppTarget(serverId, appId)

                override suspend fun perform(action: WindowNavigationAction) = latestNavigationPerform(action)

                override fun log(message: String) = bridge.log(message)
            }
        )
    }
    LaunchedEffect(
        processRealtimeAuthority?.witness?.connectionFamilyId,
        processRealtimeAuthority?.accessToken,
        realtimeAuthorityConnectTick,
        // Task #366: realtime follows the current server, so a server switch
        // must re-reconcile (disconnect old, connect new). Without this key the
        // effect only re-ran on auth-family/token/tick changes.
        canonicalFinalSelectedServerId,
        authoritativeHomeStartAllowed,
        realtimeShellForegroundTick,
    ) {
        if (!authoritativeHomeStartAllowed) return@LaunchedEffect
        appShellReconcileRealtimeNow(
            sharedStores = sharedStores,
            bridge = bridge,
            storeScope = storeScope,
            appShellAgentDetailStore = liveNav.appShellAgentDetailStore,
            processRealtimeAuthority = processRealtimeAuthority,
            selectedServerId = canonicalFinalSelectedServerId,
            realtimeConnectionFamilyIdState = liveNav.realtimeConnectionFamilyIdState,
            pendingRealtimeAuthRefreshReasonState = liveNav.pendingRealtimeAuthRefreshReasonState,
            pendingRealtimeAuthRefreshPreviousFamilyIdState = liveNav.pendingRealtimeAuthRefreshPreviousFamilyIdState,
            realtimeReconciledOwnerGenerationState = liveNav.realtimeReconciledOwnerGenerationState,
        )
    }
}

// Moved verbatim out of RaftAppShellReadyContent (JVM method size; #4802, task #102).
@Composable
@NonRestartableComposable
internal fun AppShellServerMenuEffects(
    pageVisibleTick: Int,
    selectedTabState: MutableState<String>,
    serverMenuState: build.raft.designsystem.components.RaftMobileNavServerPopoverState,
    serverPageOriginState: MutableState<String?>,
    serverTabFocusPendingState: MutableState<Boolean>,
    serverTabFocusOnPageReturnState: MutableState<Boolean>,
    railInlineSecondaryDestinationState: MutableState<String?>,
    bridge: build.raft.app.base.BridgeModule,
    authDataSource: SharedAuthDataSource,
    serverDrawerProgrammaticCloseFenceState: MutableState<((String) -> Unit)?>,
    homeShellStore: SharedHomeShellStore,
    homeState: SharedHomeState,
    readyServerId: String?,
    wideNavHistoriesState: MutableState<RaftWideNavHistories>,
    serverMenuArtifactsShown: Boolean,
    activePhoneTabKeys: List<String> = AppShellPhoneBottomBarKeys,
) {
    var selectedTab by selectedTabState
    var serverPageOrigin by serverPageOriginState
    var serverTabFocusPending by serverTabFocusPendingState
    var serverTabFocusOnPageReturn by serverTabFocusOnPageReturnState
    var railInlineSecondaryDestination by railInlineSecondaryDestinationState
    var serverDrawerProgrammaticCloseFence by serverDrawerProgrammaticCloseFenceState
    var wideNavHistories by wideNavHistoriesState
    LaunchedEffect(serverMenuArtifactsShown, readyServerId) {
        if (serverMenuArtifactsShown) return@LaunchedEffect
        val serverId = readyServerId ?: return@LaunchedEffect
        wideNavHistories = wideNavHistories.withoutSurface(serverId, AppShellRailArtifactsKey)
        if (railInlineSecondaryDestination == AppShellRailArtifactsKey) railInlineSecondaryDestination = null
    }

    // artin 10-23: a server switch that ends without the server's Home (dropped load, error,
    // timeout) says so once (web ServerSwitcherMenu `switchFailed`); the list is already back.
    val serverSwitchFailedMessage = stringResource(Res.string.home_server_switch_failed)
    val serverSwitchFailuresShown = remember { longArrayOf(homeState.serverSwitchState.failureCount) }
    LaunchedEffect(homeState.serverSwitchState.failureCount) {
        val failures = homeState.serverSwitchState.failureCount
        if (failures > serverSwitchFailuresShown[0]) bridge.toast(serverSwitchFailedMessage)
        serverSwitchFailuresShown[0] = failures
    }
    // artin 10-23: the Home switcher dropdown and the server panel never show together; the one
    // opened last stays.
    val serverMenusOpenBefore = remember { RaftServerMenusOpen() }
    LaunchedEffect(serverMenuState.open, homeState.serverSwitcherExpanded) {
        val now = RaftServerMenusOpen(panel = serverMenuState.open, homeSwitcher = homeState.serverSwitcherExpanded)
        when (raftServerMenuToClose(before = serverMenusOpenBefore.copy(), now = now)) {
            RaftServerMenuSurface.Panel -> serverMenuState.dismiss()
            RaftServerMenuSurface.HomeSwitcher -> {
                serverDrawerProgrammaticCloseFence?.invoke("server_panel")
                homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.DismissServerSwitcher))
            }
            null -> Unit
        }
        serverMenusOpenBefore.panel = now.panel
        serverMenusOpenBefore.homeSwitcher = now.homeSwitcher
    }
    // The server panel lists the account's servers as they are now: one joined from a link, on the
    // web or on another device shows without opening the full list first. The stored list shows at
    // once; the reloaded one replaces it when it comes. #proj-mobile:#503: a list fetched (with its
    // order) in the last RAFT_SERVER_LIST_REUSE_MILLIS (15 s), usually by the restore that just
    // confirmed the session, is taken instead of asking again; a server joined elsewhere inside those
    // seconds shows on a later open, not this one.
    LaunchedEffect(serverMenuState.open) {
        if (!serverMenuState.open) return@LaunchedEffect
        homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.SyncSessionServers))
        val reloaded =
            runCatchingPreservingCancellation {
                authDataSource.loadServers(reuseFetchedWithinMillis = RAFT_SERVER_LIST_REUSE_MILLIS)
            }.getOrNull()
        bridge.log("app_shell_server_menu_servers_reload result=${if (reloaded is SharedAuthResult.Success) "success" else "skipped"}")
        if (reloaded is SharedAuthResult.Success) {
            homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.SyncSessionServers))
        }
    }
    // A server page's origin lives only while a server page shows; a deep link to one finds none
    // and goes back to the bar's primary tab.
    LaunchedEffect(selectedTab, activePhoneTabKeys) {
        if (!appShellIsMoreChildTab(selectedTab, activePhoneTabKeys)) serverPageOrigin = null
    }
    // Computers is a page of its own: when the shell shows again after it, focus the server tab.
    LaunchedEffect(pageVisibleTick) {
        if (serverTabFocusOnPageReturn) {
            serverTabFocusOnPageReturn = false
            serverTabFocusPending = true
        }
    }
}

// Moved verbatim out of RaftAppShellReadyContent (JVM method size; #4802, task #102).
@Composable
@NonRestartableComposable
internal fun AppShellHomeStartEffects(
    pageVisible: Boolean,
    desktopModeOnLargeScreenState: MutableState<Boolean>,
    selectedTabState: MutableState<String>,
    bridge: build.raft.app.base.BridgeModule,
    adaptiveWorkspaceStore: build.raft.app.data.SharedAdaptiveWorkspaceStore,
    appShellCoroutineScope: kotlinx.coroutines.CoroutineScope,
    appUpdateEvents: RaftAppUpdateEvents,
    homeShellStore: SharedHomeShellStore,
    homeState: SharedHomeState,
    selectedHomeDestination: String?,
    readySession: StoredAuthSession?,
    readyServerId: String?,
    slackNavMode: Boolean,
    homePreviewServerId: String?,
    setupAdmissionAllowsHome: Boolean,
    authoritativeHomeStartAllowed: Boolean,
    cachedHomePreview: Boolean,
    latestAuthoritativeHomeStartAllowedState: State<Boolean>,
    homeSurfaceVisible: Boolean,
) {
    var desktopModeOnLargeScreen by desktopModeOnLargeScreenState
    var selectedTab by selectedTabState
    val latestAuthoritativeHomeStartAllowed by latestAuthoritativeHomeStartAllowedState
    val parentShouldStartHome =
        authoritativeHomeStartAllowed &&
        appShellParentShouldStartHome(
            pageVisible = pageVisible,
            selectedTab = selectedTab,
            selectedHomeDestination = selectedHomeDestination,
            readyServerId = readyServerId,
            readyAccountId = readySession?.user?.id,
            state = homeState,
            // task #94: the DMs tab renders the same home store; starting the parent home
            // store must not be gated on the literal "home" tab while Slack nav is active.
            homeLikeTabs = if (slackNavMode) setOf("dms") else emptySet()
        )
    LaunchedEffect(parentShouldStartHome, readyServerId, homeState.content, homeState.homeRealtimeDirty) {
        bridge.log(
            "app_shell_parent_home_start_check shouldStart=$parentShouldStartHome " +
                "selectedTab=$selectedTab homeDestination=${selectedHomeDestination.orEmpty()} " +
                "readyServerId=${readyServerId.orEmpty()} state=${sharedHomeContentRenderSummary(homeState.content)} " +
                "homeRealtimeDirty=${homeState.homeRealtimeDirty}"
        )
        if (parentShouldStartHome) {
            bridge.log(
                "app_shell_parent_home_start_dispatch readyServerId=${readyServerId.orEmpty()} " +
                    "state=${sharedHomeContentRenderSummary(homeState.content)}"
            )
            homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.Start))
        }
    }
    LaunchedEffect(
        homeSurfaceVisible,
        readyServerId,
        authoritativeHomeStartAllowed,
        setupAdmissionAllowsHome,
        cachedHomePreview
    ) {
        val delayMs = homeSurfaceVisibilityDispatchDelayMs(homeSurfaceVisible)
        val surfaceWaitMark = TimeSource.Monotonic.markNow()
        if (delayMs > 0L) {
            delay(delayMs)
        }
        homeShellStore.dispatch(
            SharedHomeShellIntent.SetSurfaceVisible(
                homeSurfaceVisible &&
                    (readyServerId ?: homePreviewServerId) != null &&
                    (setupAdmissionAllowsHome || cachedHomePreview)
            )
        )
        raftLogInfo(
            "SlockForegroundPerf",
            "surface_visible_wait plannedMs=$delayMs actualMs=${surfaceWaitMark.elapsedNow().inWholeMilliseconds} visible=$homeSurfaceVisible"
        )
    }
    // Home counts no realtime unread for its selected conversation. A conversation opened as a pushed page
    // (phone, or desktop mode off) is closed once this shell page is visible again, so clear the selection
    // then; a detail still shown inside the shell keeps its list selection.
    var appShellPageWasHidden by remember { mutableStateOf(false) }
    LaunchedEffect(pageVisible) {
        if (!pageVisible) {
            appShellPageWasHidden = true
            return@LaunchedEffect
        }
        if (!appShellPageWasHidden) return@LaunchedEffect
        appShellPageWasHidden = false
        val selection =
            adaptiveWorkspaceStore.snapshot().selectedConversationWhenShellReturns(desktopModeOnLargeScreen)
        bridge.log("app_shell_return_selection selected=${selection.orEmpty()}")
        homeShellStore.dispatch(SharedHomeShellIntent.SetSelectedConversation(selection))
    }
    LaunchedEffect(readyServerId, readySession?.accessToken, authoritativeHomeStartAllowed) {
        if (readyServerId.isNullOrBlank() || !authoritativeHomeStartAllowed) return@LaunchedEffect
        // Only while the app is in front: hidden, nothing is read; back in front one read if one came due.
        repeatWhileProcessForeground(intervalMillis = AppUpdateNotificationRefreshIntervalMs) {
            homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.RefreshNotifications))
        }
    }
    DisposableEffect(appUpdateEvents, latestAuthoritativeHomeStartAllowed) {
        val callbackRef =
            appUpdateEvents.addStatusListener {
                if (!latestAuthoritativeHomeStartAllowed) return@addStatusListener
                appShellCoroutineScope.launch {
                    homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.RefreshNotifications))
                }
            }
        onDispose {
            appUpdateEvents.removeStatusListener(callbackRef)
        }
    }
}

// Moved verbatim out of RaftAppShellReadyContent (JVM method size; #4802, task #102).
@Composable
@NonRestartableComposable
internal fun AppShellBackAndTasksEffects(
    selectedTabState: MutableState<String>,
    tasksSurfaceActive: Boolean,
    bridge: build.raft.app.base.BridgeModule,
    appShellServerMembersStore: SharedServerMembersStore,
    selectedHomeDestination: String?,
    tasksFirstRenderLoggedKeyState: MutableState<String?>,
    readyServerId: String?,
    tasksRoute: build.raft.app.data.SharedTasksRouteSession,
    tasksState: build.raft.app.data.TasksUiState,
    authoritativeHomeStartAllowed: Boolean,
    handleAppShellBackState: State<() -> Unit>,
) {
    var selectedTab by selectedTabState
    var tasksFirstRenderLoggedKey by tasksFirstRenderLoggedKeyState
    val handleAppShellBack by handleAppShellBackState
    RaftAppShellRootBackHandler(
        onLifecycleLog = { event ->
            bridge.log(
                "app_back_root_handler $event selectedTab=$selectedTab " +
                    "homeDestination=${selectedHomeDestination.orEmpty()}"
            )
        }
    ) { handleAppShellBack() }

    LaunchedEffect(tasksRoute, selectedTab, tasksSurfaceActive, authoritativeHomeStartAllowed) {
        if (tasksSurfaceActive && authoritativeHomeStartAllowed) {
            val hasSnapshot = tasksState.hasCompletedTasksSnapshot()
            bridge.performanceMarker(
                phase = "tasks_screen_enter",
                routeName = "kuikly_tasks",
                event = "instant",
                metadata =
                    mapOf(
                        "hasSnapshot" to hasSnapshot.toString(),
                        "refreshing" to tasksState.refreshing.toString(),
                        "filter" to tasksState.selectedFilter?.name.orEmpty()
                    )
            )
            tasksRoute.start()
        }
    }
    LaunchedEffect(selectedTab, tasksSurfaceActive, readyServerId, appShellServerMembersStore, authoritativeHomeStartAllowed) {
        if (!authoritativeHomeStartAllowed) return@LaunchedEffect
        val serverId = readyServerId?.takeIf { it.isNotBlank() }?.let(::ServerId)
            ?: return@LaunchedEffect
        if (tasksSurfaceActive) {
            appShellServerMembersStore.refreshMembers(serverId, DataRequestPriority.Visible)
        }
    }
    LaunchedEffect(selectedTab, tasksSurfaceActive, tasksState.loadState, tasksState.refreshing) {
        if (!tasksSurfaceActive) {
            tasksFirstRenderLoggedKey = null
            return@LaunchedEffect
        }
        val (result, taskCount) =
            when (val loadState = tasksState.loadState) {
                is ScreenLoadState.Content -> "content" to loadState.data.tasks.size
                is ScreenLoadState.Empty -> "empty:${loadState.reason.name}" to 0
                is ScreenLoadState.Error -> "error:${loadState.error.code}" to 0
                is ScreenLoadState.NoPermission -> "no_permission:${loadState.blocker.code}" to 0
                ScreenLoadState.Loading -> "loading" to 0
            }
        val key = "$result:$taskCount:${tasksState.refreshing}"
        if (tasksFirstRenderLoggedKey == key) {
            return@LaunchedEffect
        }
        tasksFirstRenderLoggedKey = key
        bridge.performanceMarker(
            phase = "tasks_first_render",
            routeName = "kuikly_tasks",
            event = "instant",
            metadata =
                mapOf(
                    "result" to result,
                    "tasks" to taskCount.toString(),
                    "refreshing" to tasksState.refreshing.toString()
                )
        )
        bridge.log("tasks_first_render result=$result tasks=$taskCount refreshing=${tasksState.refreshing}")
    }
}

// Moved verbatim out of RaftAppShellReadyContent (JVM method size; #4802, task #102).
@Composable
@NonRestartableComposable
internal fun AppShellChildPagePrewarmEffects(
    pageVisibleTick: Int,
    pager: Pager,
    selectedTabState: MutableState<String>,
    retainedAppShellTabsState: MutableState<Set<String>>,
    prewarmedAppShellTabsState: MutableState<Set<String>>,
    prewarmAdmissionGate: PrewarmAdmissionGate,
    childPagePrewarmPolicy: AppShellChildPagePrewarmPolicy,
    childTabShellId: String,
    bridge: build.raft.app.base.BridgeModule,
    appShellComputersStore: SharedComputersStore,
    homeState: SharedHomeState,
    readySession: StoredAuthSession?,
    readyServerId: String?,
    slackNavTabKeys: List<String>,
    slackNavMode: Boolean,
    authoritativeHomeStartAllowed: Boolean,
) {
    var selectedTab by selectedTabState
    var retainedAppShellTabs by retainedAppShellTabsState
    var prewarmedAppShellTabs by prewarmedAppShellTabsState
    val homeReadyForChildPagePrewarm =
        authoritativeHomeStartAllowed &&
            readyServerId != null &&
            homeState.content is SharedHomeContentState.Content
    val computersPrewarmServerId =
        appShellComputersPrewarmServerId(
            readyServerId = readyServerId,
            sessionReady = readySession != null && authoritativeHomeStartAllowed,
            homeContentReady = homeState.content is SharedHomeContentState.Content,
            viewerIsGuest = ((homeState.content as? SharedHomeContentState.Content)?.session ?: readySession).threadViewerIsGuest(readyServerId),
        )
    LaunchedEffect(
        selectedTab,
        pageVisibleTick,
        readyServerId,
        homeState.content,
        homeState.homeRealtimeDirty
    ) {
        prewarmAdmissionGate.invalidate("foreground_shell_state")
    }
    LaunchedEffect(
        homeReadyForChildPagePrewarm,
        childTabShellId,
        childPagePrewarmPolicy,
        authoritativeHomeStartAllowed,
        slackNavTabKeys,
    ) {
        if (!homeReadyForChildPagePrewarm || childPagePrewarmPolicy.maxControllers <= 0) {
            return@LaunchedEffect
        }
        // task #94: legacy prewarm targets (settings/tasks/members) are not child pages in
        // Slack-nav mode; prewarming them would mount native child hosts for tabs that have
        // no render slot. Slack-mode prewarm ordering is a follow-up.
        if (slackNavMode) {
            return@LaunchedEffect
        }
        while (prewarmedAppShellTabs.size < childPagePrewarmPolicy.maxControllers) {
            val tab =
                appShellChildPagePrewarmOrder(
                    activeChildTab = appShellActiveChildPagerTab(selectedTab, slackNavTabKeys),
                    retainedTabs = retainedAppShellTabs,
                    prewarmedTabs = prewarmedAppShellTabs
                ).firstOrNull() ?: return@LaunchedEffect
            val waitStart = TimeSource.Monotonic.markNow()
            val stableGeneration = awaitStablePrewarmGeneration(prewarmAdmissionGate)
            var committed = false
            withKuiklyIdleContext(pager.pagerId) {
                val lease = prewarmAdmissionGate.tryAcquire(stableGeneration)
                    ?: return@withKuiklyIdleContext
                try {
                    if (
                        tab != appShellActiveChildPagerTab(selectedTab, slackNavTabKeys) &&
                        tab !in retainedAppShellTabs &&
                        tab !in prewarmedAppShellTabs
                    ) {
                        committed = lease.commit {
                            prewarmedAppShellTabs = prewarmedAppShellTabs + tab
                        }
                    }
                } finally {
                    lease.release()
                }
            }
            if (committed) {
                bridge.log(
                    "app_shell_child_tab_idle_prewarm tab=$tab mode=${childPagePrewarmPolicy.mode} " +
                        "waitMs=${waitStart.elapsedNow().inWholeMilliseconds} selectedTab=$selectedTab " +
                        "retained=$retainedAppShellTabs prewarmed=$prewarmedAppShellTabs"
                )
            }
        }
    }
    // MEMBERS_COMPUTERS_IDLE_PREWARM_START
    LaunchedEffect(
        computersPrewarmServerId,
        readySession?.user?.id,
        readySession?.accessToken,
        appShellComputersStore,
        authoritativeHomeStartAllowed,
    ) {
        if (!authoritativeHomeStartAllowed) return@LaunchedEffect
        appShellComputersStore.reconcileOwner()
        val serverId = computersPrewarmServerId ?: return@LaunchedEffect
        while (true) {
            val stableGeneration = awaitStablePrewarmGeneration(prewarmAdmissionGate)
            var admitted = false
            withKuiklyIdleContext(pager.pagerId) {
                val lease = prewarmAdmissionGate.tryAcquire(stableGeneration)
                    ?: return@withKuiklyIdleContext
                try {
                    admitted = lease.commit {
                        appShellComputersStore.dispatch(
                            SharedComputersIntent.EnsureComputerPicker(
                                serverId = serverId,
                                priority = DataRequestPriority.Background
                            )
                        )
                    }
                } finally {
                    lease.release()
                }
            }
            if (admitted) {
                bridge.log("app_shell_computers_idle_prewarm serverId=$serverId priority=Background")
                return@LaunchedEffect
            }
        }
    }
}

// Moved verbatim out of RaftAppShellReadyContent (JVM method size; #4802, task #102).
@Composable
@NonRestartableComposable
internal fun AppShellRuntimeAuthorityEffects(
    desktopModeOnLargeScreenState: MutableState<Boolean>,
    chatLayoutPreferenceEvents: RaftChatLayoutPreferenceEvents,
    chatLayoutPreferenceRepository: build.raft.app.data.ChatLayoutPreferenceRepository,
    myMessageAlignmentState: MutableState<MyMessageAlignmentPreference>,
    compactConsecutiveMessagesState: MutableState<Boolean>,
    foregroundMessageBannersEnabledState: MutableState<Boolean>,
    serverDrawerEnabledState: MutableState<Boolean>,
    foregroundBannerStore: SharedForegroundBannerStore,
) {
    var desktopModeOnLargeScreen by desktopModeOnLargeScreenState
    var myMessageAlignment by myMessageAlignmentState
    var compactConsecutiveMessages by compactConsecutiveMessagesState
    var foregroundMessageBannersEnabled by foregroundMessageBannersEnabledState
    var serverDrawerEnabled by serverDrawerEnabledState
    val chatLayoutPreferenceSnapshotRuntimeAuthority =
        remember(foregroundBannerStore) {
            ChatLayoutPreferenceSnapshotRuntimeAuthority { chatLayout ->
                myMessageAlignment = chatLayout.myMessageAlignment
                desktopModeOnLargeScreen = chatLayout.desktopModeOnLargeScreen
                compactConsecutiveMessages = chatLayout.compactConsecutiveMessages
                foregroundMessageBannersEnabled = chatLayout.foregroundMessageBannersEnabled
                if (!chatLayout.foregroundMessageBannersEnabled) {
                    foregroundBannerStore.dismiss()
                }
                serverDrawerEnabled = chatLayout.serverDrawerEnabled
                    }
        }
    DisposableEffect(
        chatLayoutPreferenceEvents,
        chatLayoutPreferenceSnapshotRuntimeAuthority,
    ) {
        val snapshotSubscription =
            chatLayoutPreferenceEvents.addPreferenceListener { chatLayout ->
                chatLayoutPreferenceSnapshotRuntimeAuthority.applyProcessPreferenceChange(chatLayout)
            }
        onDispose {
            snapshotSubscription.close()
        }
    }
    LaunchedEffect(
        chatLayoutPreferenceRepository,
        chatLayoutPreferenceSnapshotRuntimeAuthority,
    ) {
        val chatLayout = chatLayoutPreferenceRepository.getChatLayoutPreference()
        chatLayoutPreferenceSnapshotRuntimeAuthority.seedFromRepository(chatLayout)
    }
}

/**
 * Whether the wide rail shows its Assistant (web LeftRail `useRememberedAssistantShown`): the
 * phone Home row's rule ([build.raft.app.assistant.rememberAssistantEntryShown]), only while the
 * rail shows. When it goes (flag off, a guest, another server without it), its inline page closes
 * and the wide history's arrows never reopen it, as Artifacts. Kept out of
 * RaftAppShellReadyContent (JVM method size).
 */
@Composable
internal fun rememberAppShellRailAssistantShown(
    navRailActive: Boolean,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    session: StoredAuthSession?,
    serverId: String?,
    railInlineSecondaryDestinationState: MutableState<String?>,
    wideNavHistoriesState: MutableState<RaftWideNavHistories>,
): Boolean {
    if (!navRailActive) return false
    val store = remember(sharedStores, storeScope) { sharedStores.myAssistantStore(storeScope) }
    val memory = remember { build.raft.app.data.HomeAssistantEntryMemory(build.raft.app.data.raftSharedPreferenceStore()) }
    val server = serverId?.trim()?.takeIf(String::isNotEmpty)
    val shown =
        build.raft.app.assistant.rememberAssistantEntryShown(
            store = store,
            featureFlags = sharedStores.serverFeatureFlags,
            memory = memory,
            serverId = server,
            userId = session?.user?.id,
            serverRole = session?.servers?.firstOrNull { it.id == server }?.role,
        )
    var railInlineSecondaryDestination by railInlineSecondaryDestinationState
    var wideNavHistories by wideNavHistoriesState
    LaunchedEffect(shown, server) {
        if (shown || server == null) return@LaunchedEffect
        wideNavHistories = wideNavHistories.withoutSurface(server, AppShellRailAssistantKey)
        if (railInlineSecondaryDestination == AppShellRailAssistantKey) railInlineSecondaryDestination = null
    }
    return shown
}

// Moved verbatim out of RaftAppShellReadyContent (JVM method size; #4802, task #102).
@Composable
@NonRestartableComposable
internal fun AppShellRailTabOrderEffects(
    bridge: build.raft.app.base.BridgeModule,
    readySession: StoredAuthSession?,
    navRailActive: Boolean,
    railTabOrderStore: build.raft.app.data.SharedRailTabOrderStore,
    railTabOrderStateState: State<build.raft.app.data.SharedRailTabOrderState>,
) {
    val railTabOrderState by railTabOrderStateState
    val railTabOrderUser = readySession?.user
    LaunchedEffect(railTabOrderStore, railTabOrderUser?.id, railTabOrderUser?.railTabOrder) {
        if (railTabOrderUser != null) {
            railTabOrderStore.dispatch(
                build.raft.app.data.SharedRailTabOrderIntent.SessionLoaded(railTabOrderUser.id, railTabOrderUser.railTabOrder)
            )
        }
    }
    LaunchedEffect(railTabOrderStore, navRailActive) {
        railTabOrderStore.dispatch(build.raft.app.data.SharedRailTabOrderIntent.RailShown(navRailActive))
    }
    val railTabOrderSaveFailed = stringResource(Res.string.rail_tab_order_save_failed)
    LaunchedEffect(railTabOrderState.effect) {
        if (railTabOrderState.effect == build.raft.app.data.SharedRailTabOrderEffect.SaveFailed) {
            bridge.errorToast(railTabOrderSaveFailed, railTabOrderState.effectTraceId)
            railTabOrderStore.dispatch(build.raft.app.data.SharedRailTabOrderIntent.ConsumeEffect)
        }
    }
}

/**
 * Wires per-server rail places (`GET/PATCH /servers/:id/sidebar-order`, `rail_places:updated`,
 * `permission-updates:changed`, foreground/reconnect freshness, and conflict/error toasts;
 * botiverse/slock #16682 + #16684 + #16715, #wg-mobile-sync:#294). Gated behind `rail_places_v0`
 * ([enabled]): when OFF or unresolved, no per-server rail places are read, written, or updated.
 * Kept outside `RaftAppShellReadyContent` to preserve its JVM method-size budget.
 */
@Composable
@NonRestartableComposable
internal fun AppShellRailPlacesEffects(
    bridge: build.raft.app.base.BridgeModule,
    readySession: StoredAuthSession?,
    readyServerId: String?,
    navRailActive: Boolean,
    enabled: Boolean,
    sidebarOrder: build.raft.app.data.SettingsServerSidebarOrderSnapshot?,
    appShellRealtimeDomainEventOwner: build.raft.app.data.SharedRealtimeDomainEventOwner,
    railPlacesStore: build.raft.app.data.SharedRailPlacesStore,
    railPlacesStateState: State<build.raft.app.data.SharedRailPlacesState>,
) {
    val railPlacesState by railPlacesStateState
    val accountId = readySession?.user?.id
    val railPlacesActive = navRailActive && enabled
    LaunchedEffect(railPlacesStore, accountId) {
        railPlacesStore.setAccount(accountId)
    }
    LaunchedEffect(railPlacesStore, readyServerId, enabled) {
        railPlacesStore.setActiveServer(if (enabled) readyServerId else null)
    }
    LaunchedEffect(railPlacesStore, railPlacesActive) {
        railPlacesStore.setRailShown(railPlacesActive)
    }
    LaunchedEffect(railPlacesStore, readyServerId, sidebarOrder?.railPlaces, enabled) {
        if (!enabled) return@LaunchedEffect
        val serverId = readyServerId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        railPlacesStore.applySidebarOrderSnapshot(serverId, sidebarOrder?.railPlaces)
    }
    LaunchedEffect(railPlacesStore, railPlacesActive) {
        if (!railPlacesActive) return@LaunchedEffect
        build.raft.app.data.RaftFreshnessSignal.events.collect { event ->
            val targetServerId =
                when (event.trigger) {
                    build.raft.app.data.RaftFreshnessTrigger.Reconnect -> event.serverId ?: railPlacesStore.state.value.activeServerId
                    build.raft.app.data.RaftFreshnessTrigger.Foreground,
                    build.raft.app.data.RaftFreshnessTrigger.NetworkRestored -> {
                        val activeServerId = railPlacesStore.state.value.activeServerId
                        if (build.raft.app.data.realtime.ProcessRaftSocketDowntime.shouldReread(activeServerId)) activeServerId else null
                    }
                }
            if (!targetServerId.isNullOrBlank()) {
                railPlacesStore.reloadAsync(targetServerId)
            }
        }
    }
    DisposableEffect(appShellRealtimeDomainEventOwner, railPlacesStore, enabled) {
        if (!enabled) return@DisposableEffect onDispose {}
        val sink =
            build.raft.app.data.RealtimeGuardedActiveThreadSink { eventServerId, event ->
                when (event) {
                    is build.raft.app.model.RailPlacesUpdated -> {
                        if (event.serverId.value == eventServerId) {
                            railPlacesStore.applyRealtimeUpdated(event)
                        }
                    }
                    is build.raft.app.model.PermissionUpdatesChanged -> {
                        if (event.serverId.value == eventServerId) {
                            railPlacesStore.onPermissionUpdatesChanged(eventServerId)
                        }
                    }
                    is build.raft.app.model.RailPlacesAppsChanged -> {
                        if (event.serverId.value == eventServerId) {
                            railPlacesStore.onRailPlacesAppsChanged(eventServerId)
                        }
                    }
                    else -> Unit
                }
            }
        appShellRealtimeDomainEventOwner.registerGuardedActiveThreadSink(sink)
        onDispose { appShellRealtimeDomainEventOwner.unregisterGuardedActiveThreadSink(sink) }
    }
    val saveFailedText = stringResource(Res.string.rail_places_save_failed)
    val conflictText = stringResource(Res.string.rail_places_conflict)
    LaunchedEffect(railPlacesState.effect, enabled) {
        if (!enabled) return@LaunchedEffect
        when (val effect = railPlacesState.effect) {
            is build.raft.app.data.SharedRailPlacesEffect.SaveFailed -> {
                bridge.errorToast(saveFailedText, effect.traceId)
                railPlacesStore.consumeEffect()
            }
            is build.raft.app.data.SharedRailPlacesEffect.Conflict -> {
                bridge.toast(conflictText)
                railPlacesStore.consumeEffect()
            }
            null -> Unit
        }
    }
}

/**
 * Wires per-server mobile & native tablet/foldable navigation places
 * (`GET/PATCH /servers/:id/sidebar-order`, `mobile_places:updated`, `permission-updates:changed`,
 * foreground/reconnect freshness, conflict/error toasts, and phone default-tab landing;
 * botiverse/slock #16964, `#proj-mobile:#329`). Gated behind `tab_bar_places_v0` ([enabled],
 * always false on Desktop Compose). Kept outside `RaftAppShellReadyContent` to preserve its JVM
 * method-size budget.
 */
@Composable
@NonRestartableComposable
internal fun AppShellMobileRailPlacesEffects(
    bridge: build.raft.app.base.BridgeModule,
    readySession: StoredAuthSession?,
    readyServerId: String?,
    navRailActive: Boolean,
    enabled: Boolean,
    sidebarOrder: build.raft.app.data.SettingsServerSidebarOrderSnapshot?,
    appShellRealtimeDomainEventOwner: build.raft.app.data.SharedRealtimeDomainEventOwner,
    mobileRailPlacesStore: build.raft.app.data.SharedMobileRailPlacesStore,
    mobileRailPlacesStateState: State<build.raft.app.data.SharedMobileRailPlacesState>,
    activePhoneTabKeys: List<String>,
    artifactsEnabled: Boolean,
    isGuest: Boolean,
    hasExplicitInitialTab: Boolean,
    selectedTabState: MutableState<String>,
    retainedAppShellTabsState: MutableState<Set<String>>,
    userPickedTabServerIdState: MutableState<String?>,
    onSelectProgrammaticTab: (String) -> Unit,
    mobileAppTabOverlayVisible: Boolean = false,
) {
    val mobileRailPlacesState by mobileRailPlacesStateState
    val accountId = readySession?.user?.id
    val selectedTab by selectedTabState
    var retainedAppShellTabs by retainedAppShellTabsState
    val latestOnSelectProgrammaticTab by rememberUpdatedState(onSelectProgrammaticTab)
    LaunchedEffect(mobileRailPlacesStore, accountId) {
        mobileRailPlacesStore.setAccount(accountId)
    }
    LaunchedEffect(mobileRailPlacesStore, readyServerId, enabled) {
        mobileRailPlacesStore.setActiveServer(if (enabled) readyServerId else null)
    }
    LaunchedEffect(mobileRailPlacesStore, enabled) {
        mobileRailPlacesStore.setSurfaceActive(enabled)
    }
    LaunchedEffect(mobileRailPlacesStore, readyServerId, sidebarOrder?.mobilePlaces, enabled) {
        if (!enabled) return@LaunchedEffect
        val serverId = readyServerId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        mobileRailPlacesStore.applySidebarOrderSnapshot(serverId, sidebarOrder?.mobilePlaces)
    }
    LaunchedEffect(mobileRailPlacesStore, enabled) {
        if (!enabled) return@LaunchedEffect
        build.raft.app.data.RaftFreshnessSignal.events.collect { event ->
            val targetServerId =
                when (event.trigger) {
                    build.raft.app.data.RaftFreshnessTrigger.Reconnect ->
                        event.serverId ?: mobileRailPlacesStore.state.value.activeServerId
                    build.raft.app.data.RaftFreshnessTrigger.Foreground,
                    build.raft.app.data.RaftFreshnessTrigger.NetworkRestored -> {
                        val activeServerId = mobileRailPlacesStore.state.value.activeServerId
                        if (build.raft.app.data.realtime.ProcessRaftSocketDowntime.shouldReread(activeServerId)) activeServerId else null
                    }
                }
            if (!targetServerId.isNullOrBlank()) {
                mobileRailPlacesStore.reloadAsync(targetServerId)
            }
        }
    }
    DisposableEffect(appShellRealtimeDomainEventOwner, mobileRailPlacesStore, enabled) {
        if (!enabled) return@DisposableEffect onDispose {}
        val sink =
            build.raft.app.data.RealtimeGuardedActiveThreadSink { eventServerId, event ->
                when (event) {
                    is build.raft.app.model.MobilePlacesUpdated -> {
                        if (event.serverId.value == eventServerId) {
                            mobileRailPlacesStore.applyRealtimeUpdated(event)
                        }
                    }
                    is build.raft.app.model.PermissionUpdatesChanged -> {
                        if (event.serverId.value == eventServerId) {
                            mobileRailPlacesStore.onPermissionUpdatesChanged(eventServerId)
                        }
                    }
                    is build.raft.app.model.RailPlacesAppsChanged -> {
                        if (event.serverId.value == eventServerId) {
                            mobileRailPlacesStore.onRailPlacesAppsChanged(eventServerId)
                        }
                    }
                    else -> Unit
                }
            }
        appShellRealtimeDomainEventOwner.registerGuardedActiveThreadSink(sink)
        onDispose { appShellRealtimeDomainEventOwner.unregisterGuardedActiveThreadSink(sink) }
    }
    val saveFailedText = stringResource(Res.string.rail_places_save_failed)
    val conflictText = stringResource(Res.string.rail_places_conflict)
    LaunchedEffect(mobileRailPlacesState.effect, enabled) {
        if (!enabled) return@LaunchedEffect
        when (val effect = mobileRailPlacesState.effect) {
            is build.raft.app.data.SharedRailPlacesEffect.SaveFailed -> {
                bridge.errorToast(saveFailedText, effect.traceId)
                mobileRailPlacesStore.consumeEffect()
            }
            is build.raft.app.data.SharedRailPlacesEffect.Conflict -> {
                bridge.toast(conflictText)
                mobileRailPlacesStore.consumeEffect()
            }
            null -> Unit
        }
    }
    // Kirby §7: when initially entering a phone session with `tab_bar_places_v0` ON, land on the
    // 1st tab of the person's phone bar (not hardcoded "home") unless an explicit launch tab or
    // manual tap / server-switch carry already chose a tab. Switching servers in place keeps the
    // active tab (e.g. Activity), while unavailable promoted tabs (Artifacts off, or guest role on
    // Members/Computers/Apps) still clamp cleanly back to the 1st tab.
    var appliedDefaultServerId by remember(accountId) { mutableStateOf<String?>(null) }
    val activeSnapshotLoaded = mobileRailPlacesState.activeSnapshot != null
    LaunchedEffect(
        enabled,
        navRailActive,
        readyServerId,
        activeSnapshotLoaded,
        activePhoneTabKeys,
        artifactsEnabled,
        isGuest,
        selectedTab,
        mobileAppTabOverlayVisible,
    ) {
        if (!enabled || navRailActive) return@LaunchedEffect
        val serverId = readyServerId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val primaryTab = appShellPhonePrimaryTabKey(activePhoneTabKeys)
        val retained = retainedAppShellSelectedTab(selectedTab)
        if (!mobileAppTabOverlayVisible) {
            val selectedUnavailable =
                (retained == RaftAppDestination.Artifacts.id && !artifactsEnabled) ||
                    (isGuest && (retained == RaftAppDestination.Members.id || retained == RaftAppDestination.Computers.id || retained == RaftAppDestination.Apps.id))
            if (selectedUnavailable && retained != primaryTab) {
                latestOnSelectProgrammaticTab(primaryTab)
                if (build.raft.app.data.raftRailAppPlaceClientId(primaryTab) == null) {
                    retainedAppShellTabs = retainedAppShellTabs + primaryTab
                }
                return@LaunchedEffect
            }
        }
        if (
            build.raft.app.shell.appShellShouldApplyPhonePrimaryTabDefault(
                activeSnapshotLoaded = activeSnapshotLoaded,
                appliedDefaultServerId = appliedDefaultServerId,
                serverId = serverId,
                hasExplicitInitialTab = hasExplicitInitialTab,
                userPickedTabServerId = userPickedTabServerIdState.value,
            )
        ) {
            appliedDefaultServerId = serverId
            if (!mobileAppTabOverlayVisible && retained != primaryTab) {
                latestOnSelectProgrammaticTab(primaryTab)
                if (build.raft.app.data.raftRailAppPlaceClientId(primaryTab) == null) {
                    retainedAppShellTabs = retainedAppShellTabs + primaryTab
                }
            }
        }
    }
}

// Moved verbatim out of RaftAppShellReadyContent (JVM method size; #4802, task #102).
@Composable
@NonRestartableComposable
internal fun AppShellRealtimeSinkAndNetworkEffects(
    sharedStores: RaftSharedStoreProvider,
    bridge: build.raft.app.base.BridgeModule,
    appShellServerMembersStore: SharedServerMembersStore,
    appShellRealtimeDomainEventOwner: build.raft.app.data.SharedRealtimeDomainEventOwner,
    appShellAgentDetailStore: SharedAgentDetailStore,
    activeAppShellCanonicalFinalSinksState: MutableState<RealtimeGuardedDomainEventSinks?>,
    appShellCoroutineScope: kotlinx.coroutines.CoroutineScope,
    networkBannerGate: RaftAppShellNetworkBannerGate,
    realtimeEvents: RaftRealtimeEvents,
    hostNetworkEvents: RaftHostNetworkEvents,
    homeShellStore: SharedHomeShellStore,
    authGateViewModel: SharedAuthGateViewModel,
    latestReadySessionState: State<StoredAuthSession?>,
    membersAgentDetailRefreshKeyState: MutableState<Int>,
) {
    var activeAppShellCanonicalFinalSinks by activeAppShellCanonicalFinalSinksState
    val latestReadySession by latestReadySessionState
    var membersAgentDetailRefreshKey by membersAgentDetailRefreshKeyState
    val agentProfileRefreshCoalescer = remember(appShellCoroutineScope, appShellServerMembersStore) {
        AgentProfileRefreshCoalescer(
            scope = appShellCoroutineScope,
            jitterMillis = {
                kotlin.random.Random.nextLong(
                    0L,
                    AgentProfileRefreshCoalescer.DEFAULT_MAX_JITTER_MILLIS + 1L,
                )
            },
        ) { serverId, notStartedBefore ->
            appShellServerMembersStore.refreshAgents(
                serverId = build.raft.app.model.ServerId(serverId),
                reason = "realtime_${build.raft.app.data.realtime.RealtimeSocketEvents.AgentUpdated}",
                notStartedBefore = notStartedBefore,
            )
        }
    }
    DisposableEffect(agentProfileRefreshCoalescer) {
        onDispose { agentProfileRefreshCoalescer.cancelAll() }
    }
    DisposableEffect(
        appShellRealtimeDomainEventOwner,
        homeShellStore,
        bridge,
    ) {
        val sinks =
            RealtimeGuardedDomainEventSinks(
                applyHomeShell = { serverId, event ->
                    homeShellStore.acceptRealtimeEvent(serverId, event)
                },
                applyHomeUnreadProjection = { serverId, event ->
                    homeShellStore.acceptBackgroundServerUnreadEvent(serverId, event)
                },
                applyServerMembersRefresh = { serverId, event ->
                    if (event.scope == build.raft.app.model.RealtimeRefreshScope.Agents && event.reason == "agent:deleted") {
                        val agentId = event.subjectId?.takeIf { it.isNotBlank() }
                            ?: event.memberId?.value?.takeIf { it.isNotBlank() }
                        if (agentId != null) {
                            appShellServerMembersStore.markAgentDeleted(
                                serverId = build.raft.app.model.ServerId(serverId),
                                agentId = build.raft.app.model.MemberId(agentId)
                            )
                        }
                    }
                    // Server-membership/profile mutations must invalidate the in-session
                    // roster cache; otherwise updated fields (e.g. avatarUrl) stay stale
                    // until process restart. Agents/Machines scopes already refresh through
                    // their own projections (and `machine:status` triggers a coalesced
                    // `/agents` recovery at the process realtime owner level), so only
                    // ServerMembers pays for a full roster refetch — except agent:updated
                    // (a profile edit, e.g. a new avatar), which re-reads only the agents,
                    // as web re-reads /api/agents.
                    if (event.isAgentProfileUpdate() || event.isAgentCreatedRefresh()) {
                        agentProfileRefreshCoalescer.request(serverId)
                        // An open agent Profile shows `GET /agents/:id`, not the roster: it re-reads too.
                        if (event.isAgentProfileUpdate()) {
                            event.updatedAgentIdOrNull()?.let { agentId ->
                                sharedStores.agentUpdatedSignals.publish(serverId, agentId)
                            }
                        }
                    }
                    if (
                        event.scope == build.raft.app.model.RealtimeRefreshScope.ServerMembers &&
                        (
                            event.reason == build.raft.app.data.realtime.RealtimeSocketEvents.ServerMemberLeft ||
                                event.reason == build.raft.app.data.realtime.RealtimeSocketEvents.ServerMemberRemoved
                            )
                    ) {
                        // Data-layer plan step 3 (Tenny rule 2): a member who left / was removed
                        // leaves the cached roster (memory + durable) at once, before the refetch.
                        event.memberId?.value?.takeIf { it.isNotBlank() }?.let { memberId ->
                            appShellServerMembersStore.removeMember(
                                serverId = build.raft.app.model.ServerId(serverId),
                                memberId = build.raft.app.model.MemberId(memberId)
                            )
                        }
                    }
                    if (event.scope == build.raft.app.model.RealtimeRefreshScope.ServerMembers) {
                        appShellCoroutineScope.launch {
                            handleServerMembersRealtimeRefresh(
                                serverId = serverId,
                                event = event,
                                currentUserId = {
                                    sharedStores.authStore.readSession()?.user?.id ?: latestReadySession?.user?.id
                                },
                                reloadServers = {
                                    (sharedStores.authDataSource.loadServers() as? SharedAuthResult.Success)?.data
                                },
                                onServersReloaded = { reloaded ->
                                    applyReloadedSessionServers(
                                        reloaded = reloaded,
                                        latestReadySession = latestReadySession,
                                        homeShellStore = homeShellStore,
                                        authGateViewModel = authGateViewModel,
                                    )
                                },
                                refreshMembers = { targetServerId, force, reason ->
                                    appShellServerMembersStore.refreshMembers(
                                        serverId = targetServerId,
                                        priority = DataRequestPriority.Background,
                                        force = force,
                                        reason = reason,
                                    )
                                },
                                refreshMachines = { targetServerId, reason ->
                                    sharedStores.refreshMachinesForSync(
                                        serverId = targetServerId,
                                        reason = reason,
                                    )
                                },
                            )
                        }
                    }
                },
                applyAgentActivity = { event ->
                    // task #136: members-store applyPresence moved to the
                    // provider-installed presence sink (store lifetime, SSOT);
                    // only the page-scoped agent-detail dispatch stays here.
                    appShellAgentDetailStore.dispatch(
                        SharedAgentDetailIntent.ApplyAgentActivityUpdate(event)
                    )
                },
                requestMemberDetailRefresh = {
                    membersAgentDetailRefreshKey += 1
                },
                joinChannel = { channelId ->
                    realtimeEvents.joinChannel(channelId, latestReadySession?.currentServerId)
                },
                emitRouteMarker = { event ->
                    if (event.shouldEmitAppShellRouteMarker()) {
                        bridge.performanceMarker(
                            phase = event.performanceMarkerPhase(),
                            routeName = "kuikly_home",
                            event = "instant",
                            metadata =
                                mapOf(
                                    "type" to event.performanceMarkerName(),
                                    "activeThread" to "false"
                                )
                        )
                    }
                },
                log = raftLogger("SlockRealtimeDomain")
            )
        activeAppShellCanonicalFinalSinks = sinks
        appShellRealtimeDomainEventOwner.registerGuardedSinks(sinks)
        onDispose {
            if (activeAppShellCanonicalFinalSinks === sinks) {
                activeAppShellCanonicalFinalSinks = null
            }
            appShellRealtimeDomainEventOwner.unregisterGuardedSinks(sinks)
        }
    }

    DisposableEffect(hostNetworkEvents, networkBannerGate) {
        val callbackRef =
            hostNetworkEvents.addListener { signal ->
                appShellCoroutineScope.launch {
                    networkBannerGate.onHostStatus(
                        if (signal.online) {
                            RaftAppShellNetworkStatus.Online
                        } else {
                            RaftAppShellNetworkStatus.Offline
                        }
                    )
                }
            }
        onDispose { hostNetworkEvents.removeListener(callbackRef) }
    }
}

internal fun shouldDispatchReloadedSessionServerReady(
    reloaded: StoredAuthSession,
    latestReadySession: StoredAuthSession?,
    currentGateState: build.raft.app.data.SharedAuthGateState,
): Boolean {
    val currentGate = currentGateState as? build.raft.app.data.SharedAuthGateState.Ready ?: return false
    if (currentGate.phase == build.raft.app.data.SharedAuthReadyPhase.CachedRestorePending) return false
    val expectedUserId = latestReadySession?.user?.id ?: currentGate.session.user.id
    return reloaded.user.id == expectedUserId &&
        currentGate.session.user.id == reloaded.user.id &&
        !reloaded.selectedServerId.isNullOrBlank() &&
        reloaded.servers.any { it.id == reloaded.selectedServerId }
}

internal fun applyReloadedSessionServers(
    reloaded: StoredAuthSession,
    latestReadySession: StoredAuthSession?,
    homeShellStore: SharedHomeShellStore,
    authGateViewModel: SharedAuthGateViewModel,
) {
    val currentGateState = authGateViewModel.state.value
    val currentReady = currentGateState as? build.raft.app.data.SharedAuthGateState.Ready ?: return
    if (currentReady.session.user.id != reloaded.user.id) return
    homeShellStore.dispatch(SharedHomeShellIntent.Home(SharedHomeIntent.SyncSessionServers))
    if (shouldDispatchReloadedSessionServerReady(reloaded, latestReadySession, currentGateState)) {
        authGateViewModel.dispatch(SharedAuthGateIntent.ServerReady(reloaded))
    }
}

/**
 * Handles a realtime `ServerMembers` refresh hint. When `server:member-updated` targets the
 * signed-in user (e.g. a guest promoted to member, or a member demoted to guest), reloads the
 * server list first via `loadServers()` so the live session role updates before reloading the
 * member roster and computer list (#proj-mobile:#750).
 */
internal suspend fun handleServerMembersRealtimeRefresh(
    serverId: String,
    event: build.raft.app.model.RealtimeRefreshRequired,
    currentUserId: suspend () -> String?,
    reloadServers: suspend () -> StoredAuthSession?,
    onServersReloaded: (StoredAuthSession) -> Unit = {},
    refreshMembers: suspend (serverId: ServerId, force: Boolean, reason: String) -> Unit,
    refreshMachines: suspend (serverId: String, reason: String) -> Unit,
) {
    val reason = "realtime_${event.reason}"
    val updatedUserId = event.memberId?.value?.trim()?.takeIf { it.isNotEmpty() }
    val selfUserId =
        runCatchingPreservingCancellation { currentUserId()?.trim()?.takeIf { it.isNotEmpty() } }
            .getOrNull()
    val isOwnMemberUpdated =
        event.reason == build.raft.app.data.realtime.RealtimeSocketEvents.ServerMemberUpdated &&
            updatedUserId != null &&
            updatedUserId == selfUserId
    if (isOwnMemberUpdated) {
        val reloaded = runCatchingPreservingCancellation { reloadServers() }.getOrNull()
        if (reloaded != null) {
            onServersReloaded(reloaded)
        }
        refreshMembers(ServerId(serverId), true, reason)
        refreshMachines(serverId, reason)
    } else {
        refreshMembers(ServerId(serverId), false, reason)
    }
}
