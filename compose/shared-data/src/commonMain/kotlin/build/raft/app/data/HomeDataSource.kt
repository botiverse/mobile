package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.network.raftResponseTraceIdOrNull
import build.raft.app.resources.*
import build.raft.app.raftAvatarDiagnosticsSource
import build.raft.app.projectionRejectingDiagnosticsLogger
import build.raft.app.model.ServerId
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.MemberProfile
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageUpdated
import build.raft.app.model.PerReceiverNotificationPrefsChanged
import build.raft.app.model.PerReceiverPinnedChanged
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.SyncResumeResponse
import build.raft.app.model.TaskCreated
import build.raft.app.model.TaskUpdated
import build.raft.app.model.ThreadUpdated
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.time.TimeSource

private val homeApiJson = Json { ignoreUnknownKeys = true }

class SharedHomeDataSource(
    private val sessionStore: RaftAuthSessionStore,
    private val api: RaftHomeApi,
    announcementsApi: RaftAnnouncementsRemindersApi? = null,
    computersApi: RaftComputersApi? = null,
    private val appUpdateStatusProvider: (suspend () -> DataResult<SharedSettingsUpdateCheckSnapshot>)? = null,
    private val memberRepository: MemberRepository? = null,
    private val serverMembersStore: SharedServerMembersStore? = null,
    private val parseHome: (HomeNetworkPayload, StoredAuthSession) -> DataResult<HomeSnapshot>,
    private val diagnosticsLogger: (String) -> Unit = projectionRejectingDiagnosticsLogger,
    /**
     * Where Home response bodies are decoded. Production keeps them off the store thread on the
     * shared JSON lane; tests pass an inline dispatcher so a launched Home load does not resume
     * on a parse worker thread and race the test's own store writes.
     */
    parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher,
    private val channelAuthorityStore: SharedChannelAuthorityStore? = null,
    private val channelEntityStore: SharedChannelEntityStore? = null,
) {
    private fun resolveChannelAuthorityStore(): SharedChannelAuthorityStore? =
        channelAuthorityStore ?: RaftDataStoreRegistry.currentOrNull()?.channelAuthorityStore

    private fun resolveChannelEntityStore(): SharedChannelEntityStore? =
        channelEntityStore ?: RaftDataStoreRegistry.currentOrNull()?.channelEntityStore
    private val typedApi = RaftHomeApiClient(api, diagnosticsLogger, parseDispatcher)
    private val typedAnnouncementsApi = announcementsApi?.let(::RaftAnnouncementsRemindersApiClient)
    private val typedComputersApi = computersApi?.let(::RaftComputersApiClient)

    @RaftCoreInternalApi val projectsAgentStatusFromMemberStore: Boolean
        get() = serverMembersStore != null

    data class AgentDirectMessageStatusPatch(
        val snapshot: HomeSnapshot,
        val changed: Boolean,
        val directMessages: List<ConversationSummary> = emptyList()
    )

    /** `channels/unread?summary=1` for [serverId] alone (Home's followed-thread reconcile). */
    suspend fun channelUnreadSummary(
        serverId: ServerId,
        priority: DataRequestPriority
    ): DataResult<ChannelUnreadSummary> = typedApi.channelUnreadSummary(serverId, priority)

    /** `channels/dm?include=lounges` for [serverId] alone (`slock #16474` Lounge listing sync). */
    suspend fun directMessages(
        serverId: ServerId,
        priority: DataRequestPriority
    ): DataResult<HomeDirectMessagesWireResult> = typedApi.directMessages(serverId, priority)

    /** `servers/unread-summary` alone ([RaftHomeApiClient.serverUnreadSummary]). */
    suspend fun serverUnreadSummary(
        serverId: ServerId,
        priority: DataRequestPriority
    ): DataResult<List<ServerUnreadSummaryDto>> = typedApi.serverUnreadSummary(serverId, priority)

    suspend fun currentSessionSnapshot(): DataResult<build.raft.app.model.SessionSnapshot> {
        val session = sessionStore.readSession()
            ?: return DataResult.Error(ScreenError(code = "unauthenticated", retryable = false))
        return session.toSessionSnapshot()?.let { DataResult.Content(it) }
            ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)
    }

    suspend fun loadHome(
        serverId: ServerId? = null,
        priority: DataRequestPriority = DataRequestPriority.Visible,
        forceNetwork: Boolean = false
    ): DataResult<HomeSnapshot> {
        val session = sessionStore.readSession()
            ?: return DataResult.Error(ScreenError(code = "unauthenticated", retryable = false)).also {
                diagnosticsLogger("home_bootstrap_result result=error code=unauthenticated stage=session")
            }
        val resolvedServerId = serverId ?: session.currentServerId?.let(::ServerId)
            ?: return DataResult.Empty(EmptyReason.NoChannels).also {
                diagnosticsLogger("home_bootstrap_result result=empty code=no_server stage=resolve_server")
            }

        diagnosticsLogger("home_bootstrap_start priority=$priority serverSelected=true")
        val authorityStore = resolveChannelAuthorityStore()
        val authorityRequestToken = authorityStore?.captureRequestToken(resolvedServerId.value)
        val entityStore = resolveChannelEntityStore()
        val entityRequestToken = entityStore?.beginRequest(resolvedServerId.value)

        val payload =
            try {
                when (val payloadResult = typedApi.homePayload(resolvedServerId, priority)) {
                    is DataResult.Content -> payloadResult.data
                    is DataResult.Empty -> {
                        diagnosticsLogger("home_bootstrap_result result=empty code=${payloadResult.reason.name} stage=payload")
                        return DataResult.Empty(payloadResult.reason)
                    }
                    is DataResult.Error -> {
                        diagnosticsLogger("home_bootstrap_result result=error code=${payloadResult.error.code} stage=payload")
                        return DataResult.Error(payloadResult.error)
                    }
                    is DataResult.NoPermission -> {
                        diagnosticsLogger("home_bootstrap_result result=no_permission code=${payloadResult.blocker.code} stage=payload")
                        return DataResult.NoPermission(payloadResult.blocker)
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                diagnosticsLogger(
                    "home_bootstrap_exception errorType=${throwable.safeHomeDiagnosticsType()} mapped=home_network"
                )
                return DataResult.Error(ScreenError(code = "home_network", retryable = true))
            }
        if (authorityStore != null && authorityRequestToken != null) {
            authorityStore.writeWireChannelAnswers(authorityRequestToken, payload.channels)
        }
        val result = parseHome(payload, session)
        if (result is DataResult.Content) {
            if (entityStore != null && entityRequestToken != null) {
                entityStore.ingestServerChannels(
                    token = entityRequestToken,
                    entities = result.data.channels.mapNotNull { it.toCanonicalChannelEntity(result.data.server.id) },
                )
            }
            val directMessagePeerProfiles =
                payload.directMessagePeerProfiles(result.data.server.id, diagnosticsLogger)
            diagnosticsLogger(
                directMessagePeerProfiles.homeDirectMessageAvatarSeedDiagnostics(
                    serverId = result.data.server.id,
                    storeAvailable = serverMembersStore != null
                )
            )
            serverMembersStore?.seedProfiles(
                serverId = result.data.server.id,
                profiles = directMessagePeerProfiles,
                server = result.data.server
            )
        }
        diagnosticsLogger("home_bootstrap_result ${result.homeDiagnosticsSummary()} stage=parse")
        return result
    }

    suspend fun refreshAgentDirectMessageStatuses(
        snapshot: HomeSnapshot,
        priority: DataRequestPriority = DataRequestPriority.Background
    ): AgentDirectMessageStatusPatch {
        val store = serverMembersStore
            ?: return AgentDirectMessageStatusPatch(snapshot, changed = false)
        val serverId = snapshot.server.id
        when (
            val result =
                store.refreshMembersForHomeProjection(
                    serverId,
                    priority = priority,
                    reason = "home_agent_status_projection"
                )
        ) {
            is DataResult.Content ->
                diagnosticsLogger(
                    "home_agent_status_refresh_result serverId=${serverId.value} source=member_store result=content members=${store.currentServerMemberCount(serverId)}"
                )
            is DataResult.Empty ->
                diagnosticsLogger(
                    "home_agent_status_refresh_result serverId=${serverId.value} source=member_store result=empty reason=${result.reason}"
                )
            is DataResult.Error ->
                diagnosticsLogger(
                    "home_agent_status_refresh_result serverId=${serverId.value} source=member_store result=error code=${result.error.code}"
                )
            is DataResult.NoPermission ->
                diagnosticsLogger(
                    "home_agent_status_refresh_result serverId=${serverId.value} source=member_store result=no_permission code=${result.blocker.code}"
                )
        }
        return AgentDirectMessageStatusPatch(snapshot, changed = false)
    }

    suspend fun writeHomeSnapshot(snapshot: HomeSnapshot, source: String): Boolean =
        false

    suspend fun readCachedHome(serverId: ServerId? = null): DataResult<HomeSnapshot> =
        DataResult.Empty(EmptyReason.NoChannels)

    suspend fun loadNotifications(): DataResult<List<SharedHomeNotification>> =
        loadNotificationsFromSources(homeReload = false)

    /**
     * The notifications refresh that follows every Home load. With incremental sync on for the
     * server, the machine list already read (by a machines refresh: reconnect / foreground / the
     * Machines scope) is reused instead of reading `/servers/:id/machines` on each Home reload
     * (Tenny / Scout 10-27); the first one, or sync off, reads it as before.
     */
    @RaftCoreInternalApi suspend fun loadNotificationsAfterHomeLoad(): DataResult<List<SharedHomeNotification>> =
        loadNotificationsFromSources(homeReload = true)

    /**
     * The last machine list read, per account + server (sync-on Home reloads reuse it). Overwritten
     * by every network read; dropped by [dropHeldMachines] on any machine change, so a reuse never
     * outlives a change it did not read. Guarded by [heldMachinesLock] with [heldMachinesDrops].
     */
    private var lastMachines: Pair<String, ComputerListSummary>? = null

    /**
     * Bumped by every [dropHeldMachines]. A read that started before a drop may have been answered
     * before the change; it must not become the held list when it lands after the drop.
     */
    private var heldMachinesDrops = 0L
    private val heldMachinesLock = SynchronizedObject()

    /**
     * A machine changed (`machine:status` and the other Machines-scope pushes, sync `machine` rows,
     * the sync machines refresh): the next Home reload reads `/servers/:id/machines` again, and a
     * read already in flight is not held.
     */
    @RaftCoreInternalApi fun dropHeldMachines() {
        synchronized(heldMachinesLock) {
            heldMachinesDrops += 1
            lastMachines = null
        }
    }

    private suspend fun loadNotificationsFromSources(homeReload: Boolean): DataResult<List<SharedHomeNotification>> {
        val appUpdateNotifications =
            when (val appUpdateResult = loadAppUpdateNotification()) {
                is DataResult.Content -> listOfNotNull(appUpdateResult.data)
                is DataResult.Empty,
                is DataResult.Error,
                is DataResult.NoPermission -> emptyList()
            }
        return when (val machineResult = loadMachineNotifications(homeReload)) {
            is DataResult.Content -> DataResult.Content(appUpdateNotifications + machineResult.data)
            is DataResult.Empty -> DataResult.Content(appUpdateNotifications)
            is DataResult.Error ->
                if (appUpdateNotifications.isNotEmpty()) DataResult.Content(appUpdateNotifications) else machineResult
            is DataResult.NoPermission ->
                if (appUpdateNotifications.isNotEmpty()) DataResult.Content(appUpdateNotifications) else machineResult
        }
    }

    private suspend fun loadAppUpdateNotification(): DataResult<SharedHomeNotification?> {
        val provider = appUpdateStatusProvider ?: return DataResult.Empty(EmptyReason.NoSettingsAvailable)
        return when (val result = provider()) {
            is DataResult.Content -> DataResult.Content(result.data.toSharedHomeAppUpdateNotification())
            is DataResult.Empty -> DataResult.Content(null)
            is DataResult.Error -> DataResult.Error(result.error)
            is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
        }
    }

    private suspend fun loadMachineNotifications(homeReload: Boolean): DataResult<List<SharedHomeNotification>> {
        val client = typedComputersApi
            ?: return DataResult.Content(emptyList())
        val session = sessionStore.readSession()
            ?: return DataResult.Error(ScreenError(code = "unauthenticated", retryable = false))
        val serverId = session.currentServerId?.let(::ServerId)
            ?: return DataResult.Content(emptyList())
        val canManageMachines =
            session
                .toSessionSnapshot()
                ?.availableServers
                ?.firstOrNull { it.id == serverId }
                ?.permissions
                ?.canManageMachines == true
        if (!canManageMachines) return DataResult.Content(emptyList())
        val serverRole = session.servers.firstOrNull { it.id == serverId.value }?.role
        val currentUserId = session.user.id
        val cacheKey = "${session.user.id}|${serverId.value}"
        val syncCovers = homeReload && serverMembersStore?.incrementalSyncCovers(serverId) == true
        val (reusable, dropsAtRead) =
            synchronized(heldMachinesLock) {
                lastMachines?.takeIf { (key, _) -> syncCovers && key == cacheKey }?.second to heldMachinesDrops
            }
        if (reusable != null) {
            diagnosticsLogger("home_machine_notifications serverId=${serverId.value} source=held network=false reason=incremental_sync")
            return DataResult.Content(
                reusable.toSharedHomeMachineNotifications(
                    serverRole = serverRole,
                    currentUserId = currentUserId
                )
            )
        }
        return when (val result = client.machines(serverId)) {
            is DataResult.Content -> {
                synchronized(heldMachinesLock) {
                    if (heldMachinesDrops == dropsAtRead) lastMachines = cacheKey to result.data
                }
                DataResult.Content(
                    result.data.toSharedHomeMachineNotifications(
                        serverRole = serverRole,
                        currentUserId = currentUserId
                    )
                )
            }
            is DataResult.Empty -> DataResult.Content(emptyList())
            is DataResult.Error -> DataResult.Error(result.error)
            is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
        }
    }

    suspend fun dismissNotification(id: String): DataResult<AnnouncementCommandResult> {
        if (id.isLocalHomeNotificationId()) {
            return DataResult.Content(AnnouncementCommandResult(ok = true))
        }
        val client = typedAnnouncementsApi
            ?: return DataResult.Empty(EmptyReason.NoChannels)
        return client.dismissAnnouncement(id)
    }
}

@RaftCoreInternalApi fun RealtimeEvent.updatesHomeSnapshot(): Boolean =
    when (this) {
        is DirectMessageCreated,
        is MessageNew,
        is MessageUpdated,
        is build.raft.app.model.MessageHidden,
        is SyncResumeResponse,
        is ThreadUpdated,
        is TaskCreated,
        is TaskUpdated,
        is PerReceiverReadStateChanged,
        is PerReceiverNotificationPrefsChanged,
        is PerReceiverPinnedChanged -> true
        is MemberPresenceUpdated -> false
        // An edited thread reply only rewrites the parent's inline reply rows; no Home row changes.
        is build.raft.app.model.ThreadReplyUpdated -> false
        // The server's answer to this app's own agent activity subscribe: no Home row changes.
        is build.raft.app.model.AgentActivitySubscribed -> false
        // read_receipts_v0: other participants' read positions only decorate the open message list.
        is build.raft.app.model.ScopeReadUpdated -> false
        // Agent typing line: who is about to post only decorates the open conversation.
        is build.raft.app.model.AgentTypingUpdated -> false
        // Codex Realtime voice call sideband: only the caller's call card reads it.
        is build.raft.app.model.AgentCodexRealtimeEventReceived -> false
        // Agent failed-turn notice: active failed turns only decorate the open conversation.
        is build.raft.app.model.AgentTurnFailedUpdated,
        is build.raft.app.model.AgentTurnFailedCleared -> false
        // Conversation Worker status line: active Worker state only decorates the open thread/task.
        is build.raft.app.model.ConversationWorkerStateUpdated -> false
        // A web restart's result only concerns the open computer detail page (settings store).
        is build.raft.app.model.ComputerRestartDone -> false
        // Add Computer's pairing: only the open Add Computer sheet (settings store) reads it.
        is build.raft.app.model.ComputerPairingChanged -> false
        // A Computer's runtime sign-in: only the Computer page's runtime cards read it.
        is build.raft.app.model.RuntimeAuthUpdated,
        is build.raft.app.model.RuntimeAuthLoginEventPushed,
        is build.raft.app.model.RuntimeAuthLoginResultPushed -> false
        // A flag-refetch hint: the feature-flag refresher handles it; Home's rows do not change.
        is build.raft.app.model.ServerFeaturesChanged -> false
        // Object rows live in Activity only; the Activity store and the unread summary refetch on it.
        is build.raft.app.model.ActivityChanged -> false
        // Activity Done / undone lives in Activity only; no Home row changes.
        is build.raft.app.model.ActivityDoneUpdated -> false
        // Activity Pins updates live in SharedActivityPinsStore; no Home row changes.
        is build.raft.app.model.ActivityPinsUpdated -> false
        // Activity "To answer" list updates live in SharedToAnswerStore; no Home row changes.
        is build.raft.app.model.ToAnswerChanged -> false
        // Pending joint invites live in the Home notification center's own store, which reads them again.
        is build.raft.app.model.JointInvitesChanged -> false
        // Pending App permission updates light the Apps review dot (SharedAppPermissionUpdatesStore); no Home row.
        is build.raft.app.model.PermissionUpdatesChanged -> false
        // Seat-join-blocked notices live in SharedSeatJoinBlocksStore; no Home row changes.
        is build.raft.app.model.SeatJoinBlocksChanged -> false
        // Per-server rail & mobile navigation places update their own stores; no Home row changes.
        is build.raft.app.model.RailPlacesUpdated,
        is build.raft.app.model.MobilePlacesUpdated,
        is build.raft.app.model.RailPlacesAppsChanged -> false
        // The member's theme lives on the stored server (process realtime owner); Home's rows do not change.
        is build.raft.app.model.ServerAppearanceUpdated -> false
        // A person's new name / avatar is patched into the member directory (and the signed-in user's
        // own record) in place; Home rows read their faces and names from there, so no reload.
        is build.raft.app.model.UserProfileUpdated -> false
        // The feedback unread total lights the Settings / Feedback dots (RaftFeedbackUnreadStore); no Home row.
        is build.raft.app.model.ProductFeedbackUnreadUpdated -> false
        // A report's session-record answer is for the open report receipt only; no Home row.
        is build.raft.app.model.FeedbackReportSessionRecord -> false
        // A link card receipt hint: the card following that operation reads its status; no Home row.
        is build.raft.app.model.LinkCardOperationChanged -> false
        is build.raft.app.model.LinkCardChanged -> false
        // A joint channel's other-server agent: its resolved row (avatar fallback / deletedAt) changes; no Home row.
        is build.raft.app.model.ActorUpdated,
        is build.raft.app.model.ActorInvalidated -> false
        // Worker v1 nudge: only an open Agent Detail › Workers panel refreshes on it; no Home row.
        is build.raft.app.model.AgentWorkersChanged -> false
        // Agent migration state push: tracked in AgentMovingTracker + members stores; no Home reload.
        is build.raft.app.model.AgentMigrationUpdated -> false
        // Viewer channel authority change: handled by single-channel GET /channels/:id refresh in SharedChannelAuthorityStore.
        is build.raft.app.model.ChannelAuthorityUpdated -> false
        // "Collapse long messages" of one conversation (RaftMessageDisplayPrefsStore); no Home row.
        is build.raft.app.model.MessageDisplayPrefsChanged -> false
        // Thread notification level changes are thread follow/unfollow frames (`slock #16474`):
        // while Home is hidden they may change which Agent Lounges are listed or followed-thread unread.
        is build.raft.app.model.NotificationLevelChanged -> scope == "thread"
        // Account settings, retractions, and badge snapshots change no Home row; dedicated owners handle them.
        is build.raft.app.model.NotificationAccountSettingsChanged,
        is build.raft.app.model.NotificationRetracted,
        is build.raft.app.model.NotificationBadgeUpdated,
        is build.raft.app.model.NotificationNoticeReceived -> false
        is RealtimeRefreshRequired ->
            this.scope == RealtimeRefreshScope.Home ||
                this.scope == RealtimeRefreshScope.ChannelMembers ||
                this.scope == RealtimeRefreshScope.ServerMembers ||
                this.scope == RealtimeRefreshScope.Agents ||
                this.scope == RealtimeRefreshScope.Machines ||
                this.scope == RealtimeRefreshScope.Settings
        else -> false
    }

data class SharedHomeNotification(
    val id: String,
    val title: String,
    val body: String,
    val actionLabel: String = "View",
    val titleDesc: StringDesc? = null,
    val bodyDesc: StringDesc? = null,
    val actionLabelDesc: StringDesc? = null,
    val targetId: String? = null,
    val kind: SharedHomeNotificationKind = SharedHomeNotificationKind.Info,
    val icon: SharedHomeNotificationIcon = SharedHomeNotificationIcon.Default
)

enum class SharedHomeNotificationKind {
    Warning,
    Info,
    Error
}

enum class SharedHomeNotificationIcon {
    Default,
    WifiOff,
    CircleArrowUp,
    Info
}

@RaftCoreInternalApi fun String.isLocalHomeNotificationId(): Boolean =
    isMachineHomeNotificationId() ||
        isAppUpdateHomeNotificationId()

@RaftCoreInternalApi fun String.isMachineHomeNotificationId(): Boolean =
    startsWith("machine-offline:") ||
        startsWith("machine-outdated:") ||
        isComputerVersionGateHomeNotificationId()

/**
 * The computers a machine Home notice names (`machine-offline:<ids>`,
 * `machine-outdated:<latest>:<ids>`), ids comma-joined; empty for any other notice.
 */
@RaftCoreInternalApi fun raftMachineNoticeComputerIds(notificationId: String): List<String> {
    val ids =
        when {
            notificationId.startsWith("machine-offline:") -> notificationId.removePrefix("machine-offline:")
            notificationId.startsWith("machine-outdated:") -> notificationId.removePrefix("machine-outdated:").substringAfterLast(':')
            else -> return emptyList()
        }
    return ids.split(',').map(String::trim).filter(String::isNotEmpty).distinct()
}

@RaftCoreInternalApi fun String.isAppUpdateHomeNotificationId(): Boolean =
    startsWith(APP_UPDATE_HOME_NOTIFICATION_ID)

@RaftCoreInternalApi const val APP_UPDATE_HOME_NOTIFICATION_ID = "app-update:hands"

// task #831: how long the canonical Home load will wait on an auxiliary unread
// endpoint before rendering an honest partial (unread-less) state. Bounded so a
// slow/hung unread endpoint can never suspend channels/DMs; the next
// generation-fenced home refresh refills unread.
private const val HOME_UNREAD_ENRICHMENT_BUDGET_MS = 3_000L

@RaftCoreInternalApi fun SharedSettingsUpdateCheckSnapshot.toSharedHomeAppUpdateNotification(): SharedHomeNotification? {
    if (!supported || !updateAvailable || latestVersionCode <= 0L) return null
    if (currentVersionCode > 0L && latestVersionCode <= currentVersionCode) return null
    // Same version name, different build: name the current build too, or the notice reads
    // "1.13.0 … 1.13.0 (11300008)" without saying what changed.
    val sameVersionName = currentVersionLabel.isNotBlank() && currentVersionLabel.trim() == latestVersionLabel.trim()
    val currentBuildSuffix = if (sameVersionName && currentVersionCode > 0L) " ($currentVersionCode)" else ""
    val currentVersion = currentVersionLabel.ifBlank { "current build" } + currentBuildSuffix
    // A store lists a version name, not a build: name the build only when the names match.
    val nameOnly = storeChannel.isNotBlank() && !sameVersionName
    val latestVersion =
        latestVersionLabel
            .takeIf { it.isNotBlank() }
            ?.let { if (nameOnly) it else "$it ($latestVersionCode)" }
            ?: "version code $latestVersionCode"
    val localizedCurrentVersion =
        currentVersionLabel.ifBlank { currentVersionCode.takeIf { it > 0L }?.toString() ?: "—" } + currentBuildSuffix
    val localizedLatestVersion =
        latestVersionLabel
            .takeIf { it.isNotBlank() }
            ?.let { if (nameOnly) it else "$it ($latestVersionCode)" }
            ?: latestVersionCode.toString()
    val isReadyToComplete =
        transactionState == SharedSettingsUpdateTransactionState.ReadyToInstall ||
            transactionState == SharedSettingsUpdateTransactionState.InstallerOpened ||
            transactionState == SharedSettingsUpdateTransactionState.ReadyToRestart
    return SharedHomeNotification(
        id = APP_UPDATE_HOME_NOTIFICATION_ID,
        title = if (isReadyToComplete) "Update ready to install" else "App update available",
        body = "Current version $currentVersion. Latest version $latestVersion.",
        actionLabel = appUpdateNotificationActionLabel(),
        titleDesc =
            if (isReadyToComplete) {
                Res.string.home_notification_app_update_ready_title.desc()
            } else {
                Res.string.home_notification_app_update_title.desc()
            },
        bodyDesc = Res.string.home_notification_app_update_body.format(listOf(localizedCurrentVersion, localizedLatestVersion)),
        actionLabelDesc = appUpdateNotificationActionDesc(),
        targetId = APP_UPDATE_HOME_NOTIFICATION_ID,
        kind = SharedHomeNotificationKind.Info,
        icon = SharedHomeNotificationIcon.CircleArrowUp
    )
}

private fun SharedSettingsUpdateCheckSnapshot.appUpdateNotificationActionLabel(): String =
    when {
        transactionState == SharedSettingsUpdateTransactionState.ReadyToRestart -> "Restart to update"
        transactionState == SharedSettingsUpdateTransactionState.Checking ||
            transactionState == SharedSettingsUpdateTransactionState.Patching ||
            transactionState == SharedSettingsUpdateTransactionState.Downloading -> "Downloading"
        transactionState == SharedSettingsUpdateTransactionState.Installed -> "Installed"
        storeChannel.isNotBlank() -> "Update"
        else -> when (transactionState) {
            SharedSettingsUpdateTransactionState.ReadyToInstall,
            SharedSettingsUpdateTransactionState.InstallerOpened -> "Install"
            SharedSettingsUpdateTransactionState.Idle,
            SharedSettingsUpdateTransactionState.Failed,
            SharedSettingsUpdateTransactionState.Stale -> "Download"
            SharedSettingsUpdateTransactionState.Unknown ->
                actionLabel.takeIf { it.isNotBlank() }
                    ?: when (statusLabel.lowercase()) {
                        "downloading" -> "Downloading"
                        "install" -> "Install"
                        else -> "Download"
                    }
            else -> "Download"
        }
    }

private fun SharedSettingsUpdateCheckSnapshot.appUpdateNotificationActionDesc(): StringDesc? =
    appUpdateNotificationActionLabel().lowercase().let { action ->
        when (action) {
            "downloading" -> Res.string.home_notification_action_downloading.desc()
            "install" -> Res.string.app_update_install.desc()
            "restart to update" -> Res.string.app_update_restart_to_update.desc()
            "update" -> Res.string.app_update_update.desc()
            "download", "" -> Res.string.home_notification_action_download.desc()
            else -> null
        }
    }

private fun ComputerListSummary.toSharedHomeMachineNotifications(
    serverRole: String?,
    currentUserId: String?
): List<SharedHomeNotification> {
    val notifications = mutableListOf<SharedHomeNotification>()
    notifications += homeComputerVersionGateNotifications(machines, serverRole, currentUserId)
    val outdatedMachines =
        machines.filter { machine ->
            !machine.isComputer &&
                machine.status == ComputerStatus.Online &&
                isDaemonOutdated(machine.daemonVersion, latestDaemonVersion)
        }
    if (outdatedMachines.isNotEmpty()) {
        val sortedIds = outdatedMachines.map { it.id }.sorted()
        val names = outdatedMachines.joinToString(", ") { it.name }
        // Raft DS Status: "Update available", never "outdated daemon".
        notifications += SharedHomeNotification(
            id = "machine-outdated:${latestDaemonVersion ?: "unknown"}:${sortedIds.joinToString(",")}",
            title = "Update available for $names",
            body = "Stop it and reconnect to update.",
            actionLabel = "View",
            titleDesc =
                if (outdatedMachines.size == 1) {
                    Res.string.home_notification_machine_outdated_title_one.format(listOf(names))
                } else {
                    Res.string.home_notification_machine_outdated_title_many.format(listOf(names))
                },
            bodyDesc = Res.string.home_notification_machine_outdated_body.desc(),
            actionLabelDesc = Res.string.home_action_view.desc(),
            targetId = outdatedMachines.first().id,
            kind = SharedHomeNotificationKind.Warning,
            icon = SharedHomeNotificationIcon.CircleArrowUp
        )
    }
    return notifications
}

@RaftCoreInternalApi fun isDaemonOutdated(currentVersion: String?, latestVersion: String?): Boolean {
    val current = currentVersion.versionSegmentsOrNull() ?: return false
    val latest = latestVersion.versionSegmentsOrNull() ?: return false
    val width = maxOf(current.size, latest.size)
    for (index in 0 until width) {
        val left = current.getOrElse(index) { 0 }
        val right = latest.getOrElse(index) { 0 }
        if (left != right) return left < right
    }
    return false
}

private fun String?.versionSegmentsOrNull(): List<Int>? {
    val value = this?.trim()?.removePrefix("v")?.takeIf { it.isNotBlank() } ?: return null
    val segments = value.split('.', '-', '+').mapNotNull { segment ->
        segment.takeWhile { it.isDigit() }.takeIf { it.isNotBlank() }?.toIntOrNull()
    }
    return segments.takeIf { it.isNotEmpty() }
}

/**
 * Typed Home/Channels/DM boundary.
 *
 * Transport implementations may be platform-specific, but the typed client
 * below documents the canonical response roots: channels and DMs are root
 * arrays, the unread summary (`channels/unread?summary=1`) is a root object
 * `{channels, threadUnread}`, and server unread summary is a root array.
 * Guessed wrappers such as `items` or `data` are contract mismatches.
 */
interface RaftHomeApi {
    suspend fun channels(priority: DataRequestPriority): HomeNetworkResponse
    suspend fun directMessages(priority: DataRequestPriority): HomeNetworkResponse
    suspend fun channelUnreadCounts(priority: DataRequestPriority): HomeNetworkResponse
    suspend fun serverUnreadSummary(priority: DataRequestPriority): HomeNetworkResponse

    suspend fun channels(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
        channels(priority)

    suspend fun directMessages(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
        directMessages(priority)

    suspend fun channelUnreadCounts(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
        channelUnreadCounts(priority)

    suspend fun serverUnreadSummary(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
        serverUnreadSummary(priority)
}

data class HomeNetworkPayload(
    val serverId: ServerId,
    val channels: List<HomeChannelWireDto>,
    val directMessages: List<HomeDirectMessageWireDto>,
    val standaloneLounges: List<HomeStandaloneLoungeWireDto> = emptyList(),
    val directMessagesNamesLounges: Boolean = false,
    val unreadCounts: Map<ChannelId, Int>,
    /** `channels/unread?summary=1` scopes whose unread messages mention the user (`hasMention`). */
    val mentionedChannelIds: Set<ChannelId> = emptySet(),
    /** Followed threads with unread replies from the same summary, keyed by thread channel id value. */
    val followedThreadUnread: Map<String, HomeFollowedThreadUnread> = emptyMap(),
    /** Scopes the same summary reports marked unread with no count ([ChannelUnreadSummary.markedUnreadIds]). */
    val markedUnreadIds: Set<String> = emptySet(),
    /** Not-joined channels the same summary reports with new messages ([ChannelUnreadSummary.newMessageIds]). */
    val newMessageIds: Set<String> = emptySet(),
    /** The same summary's newest message per scope ([ChannelUnreadSummary.latestActivitySeqs]). */
    val unreadLatestActivitySeqs: Map<String, Long> = emptyMap(),
    /** The same summary's read state per scope ([ChannelUnreadSummary.readFrontiers]). */
    val unreadReadFrontiers: Map<String, ReadReceiptFrontier> = emptyMap(),
    val serverUnreadSummary: List<ServerUnreadSummaryDto>,
    /**
     * True when `/servers/unread-summary` itself completed and decoded. This
     * is intentionally independent from [unreadEnrichmentAvailable]: Activity
     * counts can advance when the summary succeeds even if the auxiliary
     * per-channel unread request fails.
     */
    val serverUnreadSummaryAvailable: Boolean = true,
    // task #831: false when the auxiliary unread endpoints were unavailable
    // (error/timeout/hung/contract-mismatch) so unreadCounts/serverUnreadSummary
    // are an honest empty, NOT an authoritative zero. Consumers must keep the
    // prior unread badges instead of clobbering them to read.
    val unreadEnrichmentAvailable: Boolean = true,
    /**
     * Task #164: an unread read (`channels/unread` or `servers/unread-summary`) came back as the
     * server's remembered body (`X-Raft-Stale`) or as `503 rw_overloaded`. The data that did
     * arrive is still here; the store decides whether it may replace what Home shows.
     */
    val unreadStale: Boolean = false,
    /** botiverse/slock #12066: an unread read failed with `503 rw_unconfigured`; implies [unreadStale]. */
    val unreadUnavailable: Boolean = false,
    /** The server's `Retry-After` on a stale or overloaded unread read; the first recovery read waits for it. */
    val unreadRetryAfterMillis: Long? = null
)

data class HomeNetworkResponse(
    val code: Int,
    val bodyText: String?,
    val errorBodyText: String? = null,
    val transportDiagnostics: String? = null,
    val responseHeaders: Map<String, List<String>> = emptyMap()
) {
    val isSuccessful: Boolean
        get() = code in 200..299

    /**
     * The server's `X-Trace-Id` for this request (validated); null when no response header carries
     * one (unanswered requests have no headers; `awaitMachineOperation` timeouts intentionally
     * preserve the initiating request's trace id).
     */
    val traceId: String?
        get() = responseHeaders.raftResponseTraceIdOrNull()
}

/** Server PR C (`slock#17390`): per-server read authority sequence header returned on read / read-all writes. */
@RaftCoreInternalApi const val RaftReadSeqHeader = "X-Raft-Read-Seq"

/**
 * Parses `X-Raft-Read-Seq` on a successful HTTP response as a non-negative base-10 integer;
 * returns `null` when unsuccessful, absent, blank, negative, or malformed.
 */
@RaftCoreInternalApi fun HomeNetworkResponse.raftReadSeq(): Long? {
    if (!isSuccessful) return null
    val raw =
        responseHeaders.entries
            .firstOrNull { (name, _) -> name.equals(RaftReadSeqHeader, ignoreCase = true) }
            ?.value
            ?.firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
    for (ch in raw) {
        if (ch !in '0'..'9') return null
    }
    return raw.toLongOrNull()?.takeIf { it >= 0L }
}

@RaftCoreInternalApi class RaftHomeApiClient(
    private val transport: RaftHomeApi,
    private val diagnosticsLogger: (String) -> Unit = {},
    private val parseDispatcher: CoroutineDispatcher = RaftJsonParseDispatcher
) {
    suspend fun homePayload(
        serverId: ServerId,
        priority: DataRequestPriority
    ): DataResult<HomeNetworkPayload> = supervisorScope {
        // task #831: the unread grace is measured from the concurrent launch, so
        // time already spent awaiting the canonical channels/DMs is deducted and
        // the total Home block stays ~max(canonical, budget), not canonical +
        // budget.
        val startMark = TimeSource.Monotonic.markNow()
        val channelsDeferred =
            async {
                requestHomeSection(
                    category = "channels",
                    contractCode = "home_channels_contract_mismatch",
                    serializer = ListSerializer(HomeChannelWireDto.serializer()),
                    errorTextDecoder = HomeNetworkResponse::homeChannelsRouteErrorTextOrNull
                ) {
                    transport.channels(serverId, priority)
                }
            }
        val directMessagesDeferred =
            async {
                requestHomeSection(
                    category = "direct_messages",
                    contractCode = "home_direct_messages_contract_mismatch",
                    serializer = HomeDirectMessagesWireResultSerializer,
                    errorTextDecoder = HomeNetworkResponse::homeDirectMessagesRouteErrorTextOrNull
                ) {
                    transport.directMessages(serverId, priority)
                }
            }
        val unreadCountsStale = HomeSectionStaleness()
        val unreadCountsDeferred =
            async {
                requestHomeSection(
                    category = "channel_unread_counts",
                    contractCode = "home_unread_counts_contract_mismatch",
                    serializer = ChannelUnreadSummaryWireDto.serializer(),
                    errorTextDecoder = HomeNetworkResponse::homeUnreadCountsRouteErrorTextOrNull,
                    staleness = unreadCountsStale
                ) {
                    transport.channelUnreadCounts(serverId, priority)
                }
            }
        val serverUnreadSummaryStale = HomeSectionStaleness()
        val serverUnreadSummaryDeferred =
            async {
                requestHomeSection(
                    category = "server_unread_summary",
                    contractCode = "home_server_unread_summary_contract_mismatch",
                    serializer = ListSerializer(ServerUnreadSummaryDto.serializer()),
                    errorTextDecoder = HomeNetworkResponse::homeServerUnreadSummaryRouteErrorTextOrNull,
                    staleness = serverUnreadSummaryStale
                ) {
                    transport.serverUnreadSummary(serverId, priority)
                }
            }

        // Canonical Home surface: channels and DMs are required. A failure/empty
        // here is the Home's terminal state, so it still aborts early.
        val channels =
            when (val result = channelsDeferred.await()) {
                is DataResult.Content -> result.data
                is DataResult.Empty -> return@supervisorScope DataResult.Empty(result.reason)
                is DataResult.Error -> return@supervisorScope DataResult.Error(result.error)
                is DataResult.NoPermission -> return@supervisorScope DataResult.NoPermission(result.blocker)
            }
        val directMessagesResult =
            when (val result = directMessagesDeferred.await()) {
                is DataResult.Content -> result.data
                is DataResult.Empty -> return@supervisorScope DataResult.Empty(result.reason)
                is DataResult.Error -> return@supervisorScope DataResult.Error(result.error)
                is DataResult.NoPermission -> return@supervisorScope DataResult.NoPermission(result.blocker)
            }
        val directMessages = directMessagesResult.dms
        val standaloneLounges = directMessagesResult.lounges

        // task #831: the auxiliary unread endpoints are enrichment, not canonical.
        // Under supervisorScope a failing unread request can no longer cancel the
        // Home load, and awaitBestEffortHomeSection bounds + abandons a hung one.
        // When any unread section is unavailable the payload is flagged so the
        // Store keeps the prior badges (never fake zero); the next
        // generation-fenced home refresh refills unread.
        val unreadCountsResult = unreadCountsDeferred.awaitBestEffortHomeSection(startMark)
        val serverUnreadSummaryResult = serverUnreadSummaryDeferred.awaitBestEffortHomeSection(startMark)
        val unreadEnrichmentAvailable =
            unreadCountsResult is DataResult.Content && serverUnreadSummaryResult is DataResult.Content
        val serverUnreadSummaryAvailable = serverUnreadSummaryResult is DataResult.Content
        val unreadSummary = (unreadCountsResult as? DataResult.Content)?.data?.toChannelUnreadSummary()
        val unreadCounts = unreadSummary?.unreadCounts ?: emptyMap()
        val serverUnreadSummary =
            (serverUnreadSummaryResult as? DataResult.Content)?.data
                ?: emptyList()

        DataResult.Content(
            HomeNetworkPayload(
                serverId = serverId,
                channels = channels,
                directMessages = directMessages,
                standaloneLounges = standaloneLounges,
                directMessagesNamesLounges = directMessagesResult.loungesPresent,
                unreadCounts = unreadCounts,
                mentionedChannelIds = unreadSummary?.mentionedChannelIds ?: emptySet(),
                followedThreadUnread = unreadSummary?.followedThreadUnread ?: emptyMap(),
                markedUnreadIds = unreadSummary?.markedUnreadIds ?: emptySet(),
                newMessageIds = unreadSummary?.newMessageIds ?: emptySet(),
                unreadLatestActivitySeqs = unreadSummary?.latestActivitySeqs ?: emptyMap(),
                unreadReadFrontiers = unreadSummary?.readFrontiers ?: emptyMap(),
                serverUnreadSummary = serverUnreadSummary,
                serverUnreadSummaryAvailable = serverUnreadSummaryAvailable,
                unreadEnrichmentAvailable = unreadEnrichmentAvailable,
                unreadStale = unreadCountsStale.stale || serverUnreadSummaryStale.stale,
                unreadUnavailable = unreadCountsStale.unconfigured || serverUnreadSummaryStale.unconfigured,
                unreadRetryAfterMillis =
                    listOfNotNull(unreadCountsStale.retryAfterMillis, serverUnreadSummaryStale.retryAfterMillis).maxOrNull()
            )
        )
    }

    /**
     * `servers/unread-summary` alone: every server's Activity unread for the launcher badge while Home
     * is hidden (feedback fb-52cc0499). A remembered (stale) answer comes back as an error so the
     * caller keeps the counts it has.
     */
    suspend fun serverUnreadSummary(
        serverId: ServerId,
        priority: DataRequestPriority
    ): DataResult<List<ServerUnreadSummaryDto>> {
        val staleness = HomeSectionStaleness()
        val result =
            requestHomeSection(
                category = "server_unread_summary",
                contractCode = "home_server_unread_summary_contract_mismatch",
                serializer = ListSerializer(ServerUnreadSummaryDto.serializer()),
                errorTextDecoder = HomeNetworkResponse::homeServerUnreadSummaryRouteErrorTextOrNull,
                staleness = staleness
            ) {
                transport.serverUnreadSummary(serverId, priority)
            }
        return if (result is DataResult.Content && staleness.stale) {
            DataResult.Error(ScreenError(code = "server_unread_summary_stale", retryable = true))
        } else {
            result
        }
    }

    /** `channels/dm?include=lounges` alone (`slock #16474` Lounge listing reconcile). */
    suspend fun directMessages(
        serverId: ServerId,
        priority: DataRequestPriority
    ): DataResult<HomeDirectMessagesWireResult> =
        requestHomeSection(
            category = "direct_messages",
            contractCode = "home_direct_messages_contract_mismatch",
            serializer = HomeDirectMessagesWireResultSerializer,
            errorTextDecoder = HomeNetworkResponse::homeDirectMessagesRouteErrorTextOrNull
        ) {
            transport.directMessages(serverId, priority)
        }

    /**
     * `channels/unread?summary=1` alone: Home's followed-thread reconcile after a reply into a thread the
     * snapshot does not know yet (web `followedThreadsRefresh`).
     */
    suspend fun channelUnreadSummary(
        serverId: ServerId,
        priority: DataRequestPriority
    ): DataResult<ChannelUnreadSummary> {
        val staleness = HomeSectionStaleness()
        return when (
            val result =
                requestHomeSection(
                    category = "channel_unread_counts",
                    contractCode = "home_unread_counts_contract_mismatch",
                    serializer = ChannelUnreadSummaryWireDto.serializer(),
                    errorTextDecoder = HomeNetworkResponse::homeUnreadCountsRouteErrorTextOrNull,
                    staleness = staleness
                ) {
                    transport.channelUnreadCounts(serverId, priority)
                }
        ) {
            is DataResult.Content ->
                DataResult.Content(
                    result.data.toChannelUnreadSummary().copy(stale = staleness.stale)
                )
            is DataResult.Empty -> DataResult.Empty(result.reason)
            is DataResult.Error -> DataResult.Error(result.error)
            is DataResult.NoPermission -> DataResult.NoPermission(result.blocker)
        }
    }

    /**
     * Awaits an auxiliary (non-canonical) home section without ever letting it
     * block or fail the canonical Home load (task #831): the wait is bounded by
     * the unread grace remaining since [startMark] (so it can't add on top of
     * the canonical fetch time), an erroring/timed-out section returns null, and
     * the still running request is abandoned so the enclosing supervisor scope
     * completes. Real cancellation of the caller is preserved. A null result
     * means "unread unavailable" — the caller flags the payload so badges are
     * kept, not zeroed.
     */
    private suspend fun <T> Deferred<DataResult<T>>.awaitBestEffortHomeSection(
        startMark: TimeSource.Monotonic.ValueTimeMark
    ): DataResult<T>? {
        val remainingMs = HOME_UNREAD_ENRICHMENT_BUDGET_MS - startMark.elapsedNow().inWholeMilliseconds
        if (remainingMs <= 0L) {
            cancel()
            return null
        }
        val result =
            try {
                withTimeoutOrNull(remainingMs) { await() }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                null
            }
        cancel()
        return result
    }

    private suspend fun <T> requestHomeSection(
        category: String,
        contractCode: String,
        serializer: KSerializer<T>,
        errorTextDecoder: (HomeNetworkResponse) -> String?,
        staleness: HomeSectionStaleness? = null,
        request: suspend () -> HomeNetworkResponse
    ): DataResult<T> {
        val response =
            try {
                request()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                diagnosticsLogger(
                    "home_endpoint category=$category result=exception errorType=${throwable.safeHomeDiagnosticsType()}"
                )
                throw throwable
            }
        if (staleness != null) {
            val staleReason = response.raftStaleReason()
            // botiverse/slock #12066: `503 rw_unconfigured` (no read warehouse on this server) also
            // keeps the counts shown, and says they are temporarily unavailable.
            staleness.unconfigured = response.isRwUnconfigured()
            staleness.stale = staleReason != null || response.isRwOverloaded() || response.isRateLimited() || staleness.unconfigured
            if (staleness.stale) staleness.retryAfterMillis = response.raftRetryAfterMillis()
            if (staleness.stale) {
                diagnosticsLogger(
                    "home_endpoint_stale category=$category code=${response.code} " +
                        "reason=${staleReason?.wireValue ?: when {
                            staleness.unconfigured -> RwUnconfiguredErrorCode
                            response.code == 429 -> RateLimitedErrorCode
                            response.code == 503 -> RwOverloadedErrorCode
                            else -> "unknown"
                        }}"
                )
            }
        }
        diagnosticsLogger(
            "home_network_body_received source=home_$category code=${response.code} " +
                "responseBytes=${response.bodyText?.encodeToByteArray()?.size ?: 0} hasBody=${response.bodyText != null}"
        )
        val parseStartedAt = TimeSource.Monotonic.markNow()
        diagnosticsLogger(
            "home_parse_start source=home_$category " +
                "responseBytes=${response.bodyText?.encodeToByteArray()?.size ?: 0} " +
                "dispatcher=$RAFT_JSON_PARSE_DISPATCHER_LABEL"
        )
        val result =
            withContext(parseDispatcher) {
                response.decodeHomeBody(
                    contractCode = contractCode,
                    serializer = serializer,
                    serverMessage = if (response.isSuccessful) null else errorTextDecoder(response)
                )
            }
        diagnosticsLogger(
            "home_parse_result source=home_$category ${result.homeDiagnosticsSummary()} " +
                "durationMs=${parseStartedAt.elapsedNow().inWholeMilliseconds} " +
                "dispatcher=$RAFT_JSON_PARSE_DISPATCHER_LABEL"
        )
        diagnosticsLogger(
            "home_endpoint category=$category code=${response.code} ${result.homeDiagnosticsSummary()}"
        )
        return result
    }
}

private fun <T> HomeNetworkResponse.decodeHomeBody(
    contractCode: String,
    serializer: KSerializer<T>,
    serverMessage: String?
): DataResult<T> {
    if (!isSuccessful) return toHomeApiFailure(serverMessage)
    val body = bodyText?.trim().orEmpty()
    if (body.isBlank()) return DataResult.Error(ScreenError(code = contractCode, retryable = false))
    return try {
        DataResult.Content(homeApiJson.decodeFromString(serializer, body))
    } catch (_: SerializationException) {
        DataResult.Error(ScreenError(code = contractCode, retryable = false))
    } catch (_: IllegalArgumentException) {
        DataResult.Error(ScreenError(code = contractCode, retryable = false))
    }
}

@RaftCoreInternalApi const val RAFT_NETWORK_LIFECYCLE_RETIRED_CODE: String = "network_request_lifecycle_retired"

@RaftCoreInternalApi fun HomeNetworkResponse.isLifecycleRetired(): Boolean =
    code == 0 && errorBodyText?.contains(RAFT_NETWORK_LIFECYCLE_RETIRED_CODE) == true

@RaftCoreInternalApi fun ScreenError.isLifecycleRetired(): Boolean =
    serverCode == RAFT_NETWORK_LIFECYCLE_RETIRED_CODE ||
        code == RAFT_NETWORK_LIFECYCLE_RETIRED_CODE

private fun <T> HomeNetworkResponse.toHomeApiFailure(serverMessage: String?): DataResult<T> =
    if (code == 401 || code == 403) {
        DataResult.NoPermission(PermissionBlocker(code = "home_http_$code", serverMessage = serverMessage))
    } else {
        DataResult.Error(
            ScreenError(
                code = "home_http_$code",
                retryable = true,
                serverMessage = serverMessage,
                serverCode =
                    RAFT_NETWORK_LIFECYCLE_RETIRED_CODE.takeIf { isLifecycleRetired() }
                        ?: RwOverloadedErrorCode.takeIf { isRwOverloaded() }
                        ?: RateLimitedErrorCode.takeIf { isRateLimited() }
                        ?: RwUnconfiguredErrorCode.takeIf { isRwUnconfigured() },
                retryAfterSeconds = raftRetryAfterSecondsIfOverloadedOrRateLimited()
            )
        )
    }

/** Task #164: whether one Home unread read was answered stale (header) or as `503 rw_overloaded`. */
private class HomeSectionStaleness {
    @kotlin.concurrent.Volatile
    var stale: Boolean = false

    @kotlin.concurrent.Volatile
    var retryAfterMillis: Long? = null

    /** The read failed with `503 rw_unconfigured` (botiverse/slock #12066). */
    @kotlin.concurrent.Volatile
    var unconfigured: Boolean = false
}

@Serializable
private data class HomeChannelsRouteErrorDto(val error: String? = null)

@Serializable
private data class HomeDirectMessagesRouteErrorDto(val error: String? = null)

@Serializable
private data class HomeUnreadCountsRouteErrorDto(val error: String? = null)

@Serializable
private data class HomeServerUnreadSummaryRouteErrorDto(val error: String? = null)

private fun HomeNetworkResponse.homeChannelsRouteErrorTextOrNull(): String? =
    homeRouteErrorTextOrNull(HomeChannelsRouteErrorDto.serializer()) { it.error }

private fun HomeNetworkResponse.homeDirectMessagesRouteErrorTextOrNull(): String? =
    homeRouteErrorTextOrNull(HomeDirectMessagesRouteErrorDto.serializer()) { it.error }

private fun HomeNetworkResponse.homeUnreadCountsRouteErrorTextOrNull(): String? =
    homeRouteErrorTextOrNull(HomeUnreadCountsRouteErrorDto.serializer()) { it.error }

private fun HomeNetworkResponse.homeServerUnreadSummaryRouteErrorTextOrNull(): String? =
    homeRouteErrorTextOrNull(HomeServerUnreadSummaryRouteErrorDto.serializer()) { it.error }

private fun <T> HomeNetworkResponse.homeRouteErrorTextOrNull(
    serializer: KSerializer<T>,
    text: (T) -> String?
): String? {
    val payload = bodyText?.takeIf { it.isNotBlank() }
        ?: errorBodyText?.takeIf { it.isNotBlank() }
        ?: return null
    return runCatching {
        text(homeApiJson.decodeFromString(serializer, payload))
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()
}

private fun DataResult<*>.homeDiagnosticsSummary(): String =
    when (this) {
        is DataResult.Content -> "result=content"
        is DataResult.Empty -> "result=empty code=${reason.name}"
        is DataResult.Error -> "result=error code=${error.code}"
        is DataResult.NoPermission -> "result=no_permission code=${blocker.code}"
    }

private fun List<MemberProfile>.homeDirectMessageAvatarSeedDiagnostics(
    serverId: ServerId,
    storeAvailable: Boolean
): String {
    val withAvatar = count { profile ->
        !profile.avatar?.wireValue.isNullOrBlank()
    }
    val sample =
        take(6)
            .joinToString(separator = ";") { profile ->
                val avatarWireValue = profile.avatar?.wireValue
                "member=${profile.id.value.take(64)}:" +
                    "avatar=${avatarWireValue.raftAvatarDiagnosticsSource()}"
            }
    return "home_dm_avatar_seed serverId=${serverId.value} store=$storeAvailable " +
        "peers=$size withAvatar=$withAvatar sample=$sample"
}

private fun Throwable.safeHomeDiagnosticsType(): String =
    this::class.simpleName?.takeIf { it.isNotBlank() } ?: "Throwable"
