package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.normalizedNonDmChannelTypeOrNull

import build.raft.app.RaftScrollFrameSignal
import build.raft.app.shownAuthorName
import build.raft.app.RaftSidebarSortMode
import build.raft.app.isHomeExternalSectionChannel
import build.raft.app.base.putIfAbsent
import build.raft.app.model.ActivityDoneUpdated
import build.raft.app.model.ChannelCapabilities
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationPermissions
import build.raft.app.model.ConversationSummary
import build.raft.app.data.realtime.PerReceiverStateScope
import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.data.realtime.PerReceiverReadStateCheckpoint
import build.raft.app.data.realtime.PerReceiverReadStateFactResult
import build.raft.app.data.realtime.ProcessRaftSocketDowntime
import build.raft.app.data.realtime.shouldRereadWithSocketDown
import build.raft.app.network.sync.ReadStateSyncApplyResult
import build.raft.app.network.sync.ReadStateSyncEvent
import build.raft.app.network.sync.ReadStateSyncState
import build.raft.app.network.sync.ReadStateV1Fact
import build.raft.app.network.sync.ReadStateV1GenerationResult
import build.raft.app.network.sync.ReadStateV1PreparedPublication
import build.raft.app.network.sync.ReadStateV1ProductionCanary
import build.raft.app.network.sync.ReadStateV1ProductionDisposition
import build.raft.app.network.sync.ReadStateV1ProductionOwner
import build.raft.app.network.sync.SyncCoreLocalMessageWrite
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.network.sync.SyncCoreViewerStateWrite
import build.raft.app.network.sync.SyncCoreViewerStateWriteCoordinator
import build.raft.app.network.sync.SyncCoreViewerWriteSource
import build.raft.app.network.sync.reduceReadStateSyncState
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.NotificationLevelChanged
import build.raft.app.model.NotificationPushReceived
import build.raft.app.model.NotificationRetracted
import build.raft.app.model.PerReceiverNotificationPrefsChanged
import build.raft.app.model.PerReceiverPinnedChanged
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.model.Message
import build.raft.app.model.MessageType
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageUpdated
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.serverPermissionsForRole
import build.raft.app.model.SyncResumeResponse
import build.raft.app.model.ThreadUpdated
import build.raft.app.model.mentionsUser
import build.raft.app.model.messageStreamChannelId
import androidx.lifecycle.ViewModel
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.time.ComparableTimeMark
import kotlin.time.TimeSource

@RaftCoreInternalApi enum class SharedConversationIdentitySupplementSource(val precedence: Int) {
    Activity(10),
    Search(20),
    Saved(30),
    Tasks(40),
    ForegroundBanner(50),
    DirectMessageOpen(60)
}

@RaftCoreInternalApi data class OpenedDirectMessageAuthority(
    val serverId: ServerId,
    val accountId: MemberId
)

private data class HomeNotificationAuthority(
    val accountId: String?,
    val serverId: String?,
    val canManageMachines: Boolean
)

/**
 * Default burst window plus random 0–5 s spread (`1.5s..6.5s`, web `slock#19428` / `#triage:#909`)
 * for Home realtime `RealtimeRefreshScope.Machines` notification refreshes.
 */
@RaftCoreInternalApi fun defaultRealtimeMachineNotificationDelayMillis(): Long =
    AgentProfileRefreshCoalescer.DEFAULT_WINDOW_MILLIS +
        kotlin.random.Random.nextLong(
            0L,
            ComputersLiveRefreshCoordinator.DEFAULT_REALTIME_MAX_JITTER_MILLIS + 1L,
        )

/**
 * At most one realtime broadcast `Machines` notification re-read per Home store in this long;
 * events arriving during cooldown fold into one trailing re-read (web `slock#20050` /
 * `#triage:#888`, matching `ComputersLiveRefreshCoordinator.DEFAULT_MIN_REFRESH_INTERVAL_MILLIS`).
 */
@RaftCoreInternalApi const val DEFAULT_REALTIME_MACHINE_NOTIFICATION_MIN_INTERVAL_MILLIS = 15_000L

@RaftCoreInternalApi class SharedHomeStore(
    private val authStore: RaftAuthSessionStore,
    private var dataSource: SharedHomeDataSource,
    scope: CoroutineScope,
    private var diagnosticsLogger: (String) -> Unit = {},
    /**
     * Incremental sync's reload ledger: the Home read settles a Home reload a sync change asked
     * for, so a failed one is read again by the next pull (#proj-mobile:#112). Null: no sync.
     */
    private val syncReloads: RaftSyncReloadLedger? = null,
    private val presenceFlushDelayMillis: Long = 250L,
    /**
     * A server switch whose Home hasn't loaded by then stops waiting (artin 10-23: a switch spun
     * forever): the list un-dims and the UI shows the failure; a late load still lands.
     */
    private val serverSwitchTimeoutMillis: Long = SERVER_SWITCH_TIMEOUT_MS,
    /** Task #164: the backoff of the stale-unread recovery read; injectable for virtual time. */
    staleRecoveryDelayMillis: (attempt: Int, retryAfterMillis: Long?) -> Long =
        { attempt, retryAfter -> raftStaleRecoveryDelayMillis(attempt, retryAfter) },
    /**
     * #211: load the current server's sidebar-order snapshot. The store
     * calls this in parallel with the home payload load to populate the
     * `sidebarOrder` field on `HomeSnapshot`. Default is a no-op that
     * returns `DataResult.Empty(EmptyReason.NoSettingsAvailable)` so existing
     * test fixtures and callers that don't pass a real provider keep
     * compiling.
     */
    private var loadSidebarOrder: suspend (ServerId) -> DataResult<SettingsServerSidebarOrderSnapshot> = { _ ->
        DataResult.Empty(EmptyReason.NoSettingsAvailable)
    },
    /**
     * #211: PATCH the sidebar-order and return the persisted snapshot. Used
     * for both pin/unpin and pinned-sort-mode persistence with optimistic
     * update + rollback. Default is a no-op (returns `Empty`) so existing
     * tests keep compiling.
     */
    private var updateSidebarOrder: suspend (SettingsServerSidebarOrderUpdateRequest) -> DataResult<SettingsServerSidebarOrderSnapshot> = {
        DataResult.Empty(EmptyReason.NoSettingsAvailable)
    },
    private var loadServerOrder: suspend () -> DataResult<SettingsServerOrderSnapshot> = {
        DataResult.Empty(EmptyReason.NoSettingsAvailable)
    },
    private var updateServerOrder: suspend (SettingsServerOrderUpdateRequest) -> DataResult<SettingsServerOrderSnapshot> = {
        DataResult.Empty(EmptyReason.NoSettingsAvailable)
    },
    private var markChannelReadAll: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
        DataResult.Empty(EmptyReason.NoMessages)
    },
    private var markChannelUnread: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
        DataResult.Empty(EmptyReason.NoMessages)
    },
    private var markChannelUnreadForServer: (suspend (ServerId, ChannelId) -> DataResult<ReadReceiptResult>)? = null,
    /** Sidebar "Mark All as Read": `POST channels/:id/conversation-read-all` (channel + followed threads). */
    private var markConversationReadAll: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
        DataResult.Empty(EmptyReason.NoMessages)
    },
    private var archiveChannel: suspend (ChannelId) -> DataResult<ChannelArchiveResult> = {
        DataResult.Empty(EmptyReason.NoChannels)
    },
    /** Row menu Leave: `POST channels/:id/leave`, the call channel settings' Leave makes. */
    private var leaveChannel: suspend (ChannelId) -> DataResult<ChannelLeaveResult> = {
        DataResult.Empty(EmptyReason.NoChannels)
    },
    private var setChannelActivityMuted: suspend (ChannelId, Boolean) -> DataResult<ChannelActivityMuteSettings> = { _, _ ->
        DataResult.Empty(EmptyReason.NoChannels)
    },
    private val perReceiverStateVersionStore: PerReceiverStateVersionStore =
        PerReceiverStateVersionStore(InMemoryRaftKeyValueStore()),
    private var readReceiptCoordinator: ReadReceiptCoordinator? = null,
    private var readReceiptOwnerFactory: ((String, String) -> ReadReceiptOwner)? = null,
    private var readStateV1Canary: ReadStateV1ProductionCanary? = null,
    private var viewerStateWriteCoordinator: SyncCoreViewerStateWriteCoordinator? = null,
    /**
     * #211: callback invoked when a pin/unpin or pinned-sort-mode PATCH
     * fails. The host (SettingsHomePage) typically wires this to
     * `bridge.toast(...)` so the user sees a short error after the
     * optimistic update is rolled back. Default is a no-op so existing
     * tests keep compiling.
     */
    private var pinUpdateFailureCallback: (String) -> Unit = {},
    private var pinUpdateFailureWithTraceCallback: ((String, String?) -> Unit)? = null,
    /**
     * A `conversation-read-all` ack, as the read-state push the server also sends. The process host
     * hands it to the Activity stores and invalidates the Activity unread summary, so the Activity
     * badge follows the same versioned ingress as a socket receipt (web `applyReadStateUpdate`).
     */
    private var onConversationReadAllAcknowledged: (accountId: String, event: PerReceiverReadStateChanged) -> Unit =
        { _, _ -> },
    /**
     * A row-menu Leave succeeded: the host tells Activity the channel is gone, the hand-off channel
     * settings' Leave makes ([RaftSharedStoreProvider.publishChannelAccessLost]).
     */
    private var onChannelLeft: (ChannelId) -> Unit = {},
    private val persistSlices: List<MviPersistSlice<SharedHomeState, SharedHomeIntent>> = emptyList(),
    /**
     * #81: wall-clock source for [AppBadgeCount.lastUpdated]. Injected so
     * tests can pin a deterministic clock; production passes a
     * `System.currentTimeMillis` adapter. Use [Long] (not [kotlin.time.Instant])
     * per the datetime klib stability rule adopted in
     * `d56ed07d`; UI layer formats via `RaftTime` if needed.
     */
    private val nowMillis: () -> Long = { defaultNowMillis() },
    private val beforeRealtimeHomeStateCommit: () -> Unit = {},
    private val onReadReceiptPredictionOwnerEntered: () -> Unit = {},
    private val beforeNotificationPublicationCommit: suspend () -> Unit = {},
    private val conversationIdentityPublicationSink:
        (SharedConversationIdentityCandidatePublication) -> Unit = {},
    /**
     * Whether the selected conversation is in front of the person now (the shell visible and in use,
     * [raftHostShowsContent]). Only then does a live message into it skip unread: the page is reading
     * it. Left open in a hidden or idle window, it counts like any other row, as the server counts it.
     */
    private val selectedConversationSeen: () -> Boolean = { RaftHostInUse.isInUse },
    /**
     * Reply thread currently open in the wide side column alongside the selected conversation
     * (`#wg-mobile-sync:#257`), gated by [selectedConversationSeen] just like [SharedHomeState.selectedConversationId].
     */
    private val openSideThread: () -> AdaptiveOpenSideThread? = { null },
    /**
     * Waits for an active Home scroll to settle before launching background member/agent projection
     * refreshes (#wg-mobile-feedback:#271). Returns immediately when Home is not scrolling.
     */
    private val awaitBackgroundProjectionWindow: suspend () -> Unit = {
        RaftScrollFrameSignal.awaitHomeScrollSettled()
    },
    /**
     * `slock #16474` / `#16493`: whether `agent_lounge_v0` is enabled on [ServerId].
     * Gates unplaced-channel Lounge refresh and coalesced DM list sync for Lounges.
     */
    private val isAgentLoungeEnabled: (ServerId) -> Boolean = { false },
    /**
     * `slock #16474`: optional lookup for a thread/task conversation's parent channel from sibling
     * stores (Activity rows, tasks store) when Home itself has not seen the thread yet.
     */
    private val resolveExternalThreadParentChannelId: (ServerId, String) -> String? = { _, _ -> null },
    /** Coalesce window for Lounge listing DM-list refreshes (`slock #16474` `DM_LIST_READ_DELAY_MS`). */
    loungeDmListRefreshDelayMillis: Long = HOME_FOLLOWED_THREAD_REFRESH_DELAY_MS,
    /** Coalesce window for non-selected server `servers/unread-summary` refreshes. */
    backgroundServerActivityUnreadRefreshDelayMillis: Long = HOME_FOLLOWED_THREAD_REFRESH_DELAY_MS,
    /**
     * Unified Message Sync Engine Phase 1a (RFC v2 §1.2): invoked strictly on an authoritative full
     * server Home snapshot (`DataResult.Content`, never on partial/error/degraded/stale snapshots)
     * BEFORE publishing cached/new Home content, so removed private channels and their dependent
     * reply threads are evicted from durable storage before any UI can render them.
     */
    private val onAuthoritativeHomeSnapshot: (suspend (accountId: String, snapshot: HomeSnapshot) -> Unit)? = null,
    /**
     * Unified Message Sync Engine Phase 1b (RFC v9 §6.3 Guardrail 3):
     * When true for `(accountId, serverId)` (same-account re-login before authoritative channel
     * list reconciliation completes), suppresses restoring persisted cached Home content so revoked
     * channels are evicted BEFORE anything cached can be displayed.
     */
    private val shouldSuppressCachedPersistRestore: ((accountId: String, serverId: String) -> Boolean)? = null,
    private val socketDownForMillis: (serverId: String) -> Long? = ProcessRaftSocketDowntime::downForMillis,
    /**
     * `slock#19098`: optional lookup for a thread's cached parent message (author/type) from the
     * thread payload store so Home's unlisted-thread reload gate can judge non-authored threads
     * locally without a summary read.
     */
    private val resolveParentMessageForThread: (ServerId, String, String) -> ActivityKnownParentMessage? = { _, _, _ -> null },
    /**
     * `slock#19098` / `#19099`: targeted `GET /channels/:id/threads?parentMessageIds=...` lookup
     * returning `parentMessageId -> servedFollowed` (`Boolean?`), or `null` on failure. When null
     * (standalone unit tests), `Ask` degrades safely to the coalesced unread summary reload.
     */
    private val fetchChannelThreadSummaries: (
        suspend (ServerId, ChannelId, List<MessageId>) -> Map<String, Boolean?>?
    )? = null,
    /** Injectable jitter delay for `followed_not_listed_ask` summary batching (`[1500, 4000)` ms). */
    followedSummaryAskDelayMillis: () -> Long = ::defaultFollowedSummaryAskDelayMillis,
    /**
     * The process is in the foreground ([RaftProcessForegroundGate.foreground]). Hidden-Home
     * `/servers/unread-summary` refreshes never fire while the process is backgrounded.
     */
    private val appForeground: StateFlow<Boolean> = RaftProcessForegroundGate.foreground,
    /**
     * Delay before firing a realtime `RealtimeRefreshScope.Machines` broadcast notification refresh
     * (`machine:updated`, `machine:status`, `machine:capabilities`, `daemon:status`; web
     * `slock#19428` / `#triage:#909`). Default `{ 0L }` keeps standalone unit tests deterministic;
     * production wires [defaultRealtimeMachineNotificationDelayMillis] (`1.5s + 0–5s`) so Home
     * owners/admins do not hit `GET /servers/:id/machines` in lockstep.
     */
    private val realtimeMachineNotificationDelayMillis: () -> Long = { 0L },
    /**
     * Minimum interval between throttled realtime `RealtimeRefreshScope.Machines` notification
     * re-reads (web `slock#20050` / `#triage:#888`, `BROADCAST_REREAD_MIN_INTERVAL_MS = 15_000`).
     * Interactive upgrade pushes bypass this interval; reconnect bursts fold into at most one
     * `/machines` notification refresh every 15 s.
     */
    private val realtimeMachineNotificationMinIntervalMillis: Long =
        DEFAULT_REALTIME_MACHINE_NOTIFICATION_MIN_INTERVAL_MILLIS,
    /** Monotonic clock for [realtimeMachineNotificationMinIntervalMillis]; injectable for virtual time. */
    private val realtimeMachineNotificationTimeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    /**
     * Re-reads `GET /servers` on an explicit user Home pull-to-refresh / retry when the cached
     * session still marks the active server as a guest, so a guest promoted to member recovers
     * even if `server:member-updated` was missed (#proj-mobile:#750). Never called on background
     * or automatic foreground refreshes.
     */
    private val refreshServerRoleIfGuest: (suspend (String) -> StoredAuthSession?)? = null,
    /**
     * Optional recovery hook invoked only when a `loadsHome` dispatch arrives after [scope] became
     * inactive while this store is still the live registered owner (Hands cb002af1). Returns a live
     * replacement scope tracked by the owner, or null when the shell has been released/superseded so
     * no retired store resurrects or leaks coroutines.
     */
    private val recoverScope: ((SharedHomeStore) -> CoroutineScope?)? = null,
    /**
     * Optional process-wide [SharedChannelEntityStore] (`#proj-mobile:#778`). When provided,
     * Home ingests fetched channels into it, routes live profile/announcement patches to it,
     * overlays canonical entities onto Home projections, and observes external updates pushed by
     * other surfaces. When `null` (standalone unit tests), an internal store still provides
     * two-layer freshness without launching a background collector on the test scope.
     */
    private val channelEntityStore: SharedChannelEntityStore? = null,
) : SharedConversationIdentityProvider {
    @Volatile
    private var scope: CoroutineScope = scope
    private val scopeRecoveryLock = SynchronizedObject()
    private var lastLoggedInactiveScope: CoroutineScope? = null
    private var lifecycleAppForeground: Flow<Boolean>? = null
    private var lifecycleJob: Job? = null
    private val effectiveChannelEntityStore: SharedChannelEntityStore =
        channelEntityStore ?: SharedChannelEntityStore()
    private var channelEntityObserveJob: Job? = null
    private val _state = raftStoreState(SharedHomeState(), "SharedHomeStore")
    val state: StateFlow<SharedHomeState> = _state.asStateFlow()
    private val _readToggleNotices = MutableSharedFlow<RaftReadToggleNotice>(extraBufferCapacity = 4)

    /** One-shot notices of the row read toggles (the page shows them as a toast). */
    val readToggleNotices: SharedFlow<RaftReadToggleNotice> = _readToggleNotices.asSharedFlow()
    private val homeConversationIdentityStates = linkedMapOf<String, SharedConversationDirectoryState>()
    private val supplementalConversationIdentityStates =
        linkedMapOf<String, MutableMap<SharedConversationIdentitySupplementSource, SharedConversationDirectoryState>>()
    private val conversationIdentityStates =
        MutableStateFlow<Map<String, SharedConversationDirectoryState>>(emptyMap())
    private val conversationIdentityAccountByServer = linkedMapOf<String, String>()
    /** Published copy of [conversationIdentityAccountByServer] for synchronous off-store reads. */
    private val conversationIdentityOwners = MutableStateFlow<Map<String, String>>(emptyMap())
    /**
     * Candidate revision per server. Never reset (not on rebind, not on [clear]): the identity hub
     * keeps its rows across a Home rebind / token rotation and ignores any revision it has already
     * seen, so restarting at 1 would silently drop every later Home publication (step 4).
     */
    private val conversationIdentityRevisionByServer = linkedMapOf<String, Long>()

    private var loadJob: Job? = null
    private var loadOutcome: CompletableDeferred<Boolean>? = null
    /** Home loads running, by the switch request generation they load for. */
    private val loadsInFlightByGeneration = mutableMapOf<Long, Int>()
    private val loadsInFlightLock = SynchronizedObject()
    /** Ends a pending server switch after [serverSwitchTimeoutMillis]. */
    private var serverSwitchWatchdog: Job? = null
    /** Intent, wall-clock time, and hidden-dirty generation that launched [loadJob] through [dispatch]. */
    private var loadJobLaunchIntent: SharedHomeIntent? = null
    private var loadJobLaunchedAtMillis: Long = 0L
    private var loadJobLaunchedDirtySeq: Long = 0L
    /**
     * Home loads whose response is still in flight, keyed by token, valued by whether a realtime message
     * raised a local unread count meanwhile. The unread endpoints carry no message seq, so a response read
     * before that message cannot be told apart from one that counted it: such a load keeps the local unread
     * and one more load (sent after the message, which the server stored before pushing it) replaces it.
     */
    private val realtimeUnreadDirtyByLoad = mutableMapOf<Long, Boolean>()
    private val realtimeUnreadDirtyLock = SynchronizedObject()

    /**
     * Rows a realtime message advanced, by row key: a re-fetch from the lagging Home read model
     * may not include that message yet ([keepingNewerLocalMessagesFrom]). Held until a fetch
     * reaches the seq or [HOME_REPLICA_LAG_GUARD] passes.
     */
    private val realtimeRowGuards = mutableMapOf<String, HomeRealtimeRowGuard>()

    /**
     * Channels just created here: the Refresh right after a create reads a replica that may not have
     * them yet (lag p99 > 20 s), and a fetched list replaces the rows. Kept until a fetch lists them
     * or [HOME_REPLICA_LAG_GUARD] passes (tygg / artin 11-06).
     */
    private val createdChannelGuards = mutableListOf<HomeCreatedChannelGuard>()

    /**
     * Channels just joined here: the join's own `channel:members-updated` and the Refresh after it read a
     * replica that may still say not joined, and a fetched list replaces the rows. Kept until a fetch agrees
     * or [HOME_REPLICA_LAG_GUARD] passes.
     */
    private val joinedChannelGuards = mutableListOf<HomeJoinedChannelGuard>()
    private val realtimeRowGuardLock = SynchronizedObject()

    init {
        ensureChannelEntityObserver(scope)
    }

    private fun ensureChannelEntityObserver(targetScope: CoroutineScope) {
        val sharedStore = channelEntityStore ?: return
        if (!targetScope.isActive) return
        synchronized(scopeRecoveryLock) {
            if (channelEntityObserveJob?.isActive == true) return
            channelEntityObserveJob = launchChannelEntityObserver(targetScope, sharedStore)
        }
    }

    private fun launchChannelEntityObserver(
        targetScope: CoroutineScope,
        sharedStore: SharedChannelEntityStore,
    ): Job =
        targetScope.launch {
            sharedStore.state.collect { entityState ->
                applyCanonicalChannelEntities(entityState)
            }
        }
    private var nextHomeLoadToken = 0L
    /** Monotonic fence for non-cooperative loads that outlive an auth/session reset. */
    private val homeSessionGeneration = atomic(0L)
    private var agentDirectMessageStatusJob: Job? = null
    private var serverOrderLoadJob: Job? = null
    private var notificationRequestGeneration: Long = 0L
    private val notificationOwnerLock = SynchronizedObject()
    private var pendingRealtimeMachineNotificationsJob: Job? = null
    private var activeRealtimeMachineNotificationsJob: Job? = null
    private var pendingMachineNotificationsOnVisible: Boolean = false
    private var pendingMachineNotificationsBypassCooldownOnVisible: Boolean = false
    private var lastRealtimeMachineNotificationsStartedAt: ComparableTimeMark? = null
    private val contentByServer = linkedMapOf<ServerId, SharedHomeContentState.Content>()
    private val serverDrawerLoadJobs = linkedMapOf<ServerId, Job>()
    private val serverDrawerRequestGenerations = linkedMapOf<ServerId, Long>()
    // #211: serialize sidebar-order loads and mutations so a Pin/Unpin
    // arriving before the initial load resolves cannot PATCH from an empty
    // base snapshot and clobber any server-side pinned list.
    private val sidebarOrderMutex = Mutex()
    private val sidebarOrderByServer = linkedMapOf<ServerId, SettingsServerSidebarOrderSnapshot>()
    private val sidebarOrderStateLock = SynchronizedObject()
    private val sidebarOrderGenerationByServer = linkedMapOf<ServerId, Long>()
    private val sidebarOrderMutationsInFlightByServer = linkedMapOf<ServerId, Int>()
    private val sidebarPinChangeVersionByServer = linkedMapOf<ServerId, Long>()
    private val sidebarPinnedItemGenByServer =
        linkedMapOf<ServerId, MutableMap<SettingsServerSidebarPinnedItem, Long>>()
    private val sidebarHiddenDmGenByServer = linkedMapOf<ServerId, MutableMap<String, Long>>()
    private val sidebarFieldGensByServer = linkedMapOf<ServerId, SidebarOrderFieldGenerations>()
    private val lastSucceededPinnedWriteGenByServer = linkedMapOf<ServerId, Long>()
    private val lastSucceededHiddenDmWriteGenByServer = linkedMapOf<ServerId, Long>()
    private val sentPinnedByGenByServer =
        linkedMapOf<ServerId, MutableMap<Long, List<SettingsServerSidebarPinnedItem>>>()
    private val sentOrderByGenByServer =
        linkedMapOf<ServerId, MutableMap<Long, SettingsServerSidebarOrderSnapshot>>()
    private val pinTouchedDuringInFlightServers = linkedSetOf<ServerId>()
    private val queuedPerReceiverServerOrderByServer = linkedMapOf<ServerId, PerReceiverServerOrderUpdate>()
    private val queuedPerReceiverPinnedByServer = linkedMapOf<ServerId, PerReceiverPinnedUpdate>()
    private val pendingConflictReloadServers = linkedSetOf<ServerId>()

    private fun sidebarOrderGenerationFor(serverId: ServerId): Long =
        synchronized(sidebarOrderStateLock) {
            sidebarOrderGenerationByServer[serverId] ?: 0L
        }

    private fun hasInFlightSidebarOrderMutation(serverId: ServerId): Boolean =
        synchronized(sidebarOrderStateLock) {
            (sidebarOrderMutationsInFlightByServer[serverId] ?: 0) > 0
        }

    private fun bumpSidebarPinChangeVersionLocked(serverId: ServerId) {
        sidebarPinChangeVersionByServer[serverId] = (sidebarPinChangeVersionByServer[serverId] ?: 0L) + 1L
    }

    private fun beginSidebarOrderMutation(
        serverId: ServerId,
        pinnedItems: Collection<SettingsServerSidebarPinnedItem> = emptyList(),
        sentPinnedList: List<SettingsServerSidebarPinnedItem>? = null,
        sentOrderSnapshot: SettingsServerSidebarOrderSnapshot? = null,
        hiddenDmIds: Collection<String> = emptyList(),
        updateFields: (SidebarOrderFieldGenerations, Long) -> SidebarOrderFieldGenerations = { current, _ -> current },
    ): Long =
        synchronized(sidebarOrderStateLock) {
            val generation = (sidebarOrderGenerationByServer[serverId] ?: 0L) + 1L
            sidebarOrderGenerationByServer[serverId] = generation
            bumpSidebarPinChangeVersionLocked(serverId)
            sidebarOrderMutationsInFlightByServer[serverId] =
                (sidebarOrderMutationsInFlightByServer[serverId] ?: 0) + 1
            if (pinnedItems.isNotEmpty()) {
                val byItem = sidebarPinnedItemGenByServer.getOrPut(serverId) { linkedMapOf() }
                pinnedItems.forEach { item -> byItem[item] = generation }
            }
            if (sentPinnedList != null) {
                pinTouchedDuringInFlightServers.add(serverId)
                sentPinnedByGenByServer.getOrPut(serverId) { linkedMapOf() }[generation] = sentPinnedList
            }
            if (sentOrderSnapshot != null) {
                sentOrderByGenByServer.getOrPut(serverId) { linkedMapOf() }[generation] = sentOrderSnapshot
            }
            if (hiddenDmIds.isNotEmpty()) {
                val byDm = sidebarHiddenDmGenByServer.getOrPut(serverId) { linkedMapOf() }
                hiddenDmIds.forEach { dmId -> byDm[dmId] = generation }
            }
            val currentFields = sidebarFieldGensByServer[serverId] ?: SidebarOrderFieldGenerations()
            val nextFields = updateFields(currentFields, generation)
            if (nextFields != currentFields) {
                sidebarFieldGensByServer[serverId] = nextFields
            }
            generation
        }

    private fun noteLocalOnlySidebarOrderMutation(
        serverId: ServerId,
        hiddenDmIds: Collection<String> = emptyList(),
    ): Long =
        synchronized(sidebarOrderStateLock) {
            val generation = (sidebarOrderGenerationByServer[serverId] ?: 0L) + 1L
            sidebarOrderGenerationByServer[serverId] = generation
            bumpSidebarPinChangeVersionLocked(serverId)
            if (hiddenDmIds.isNotEmpty()) {
                val byDm = sidebarHiddenDmGenByServer.getOrPut(serverId) { linkedMapOf() }
                hiddenDmIds.forEach { dmId -> byDm[dmId] = generation }
            }
            generation
        }

    private fun noteSidebarOrderWriteSucceeded(
        serverId: ServerId,
        sessionGeneration: Long,
        generation: Long,
        wrotePinned: Boolean,
        wroteHiddenDms: Boolean,
    ) {
        synchronized(sidebarOrderStateLock) {
            if (sessionGeneration != homeSessionGeneration.value) return@synchronized
            if (wrotePinned) {
                val prev = lastSucceededPinnedWriteGenByServer[serverId] ?: 0L
                if (generation > prev) lastSucceededPinnedWriteGenByServer[serverId] = generation
            }
            if (wroteHiddenDms) {
                val prev = lastSucceededHiddenDmWriteGenByServer[serverId] ?: 0L
                if (generation > prev) lastSucceededHiddenDmWriteGenByServer[serverId] = generation
            }
        }
    }

    private fun canApplySidebarOrderWriteResponse(
        serverId: ServerId,
        sessionGeneration: Long,
        generation: Long,
    ): Boolean =
        synchronized(sidebarOrderStateLock) {
            if (sessionGeneration != homeSessionGeneration.value) return@synchronized false
            if (sidebarOrderGenerationByServer[serverId] != generation) return@synchronized false
            bumpSidebarPinChangeVersionLocked(serverId)
            true
        }

    private fun applyOrAdvanceSectionsVersionFromWriteResponse(
        serverId: ServerId,
        sessionGeneration: Long,
        generation: Long,
        responseOrder: SettingsServerSidebarOrderSnapshot,
    ) {
        if (canApplySidebarOrderWriteResponse(serverId, sessionGeneration, generation)) {
            applySidebarOrderLocally(serverId = serverId, next = responseOrder)
        } else if (sessionGeneration == homeSessionGeneration.value) {
            val currentOrder = currentLocalSidebarOrderFor(serverId)
            if (currentOrder != null && responseOrder.sectionsVersion > currentOrder.sectionsVersion) {
                applySidebarOrderLocally(
                    serverId = serverId,
                    next = currentOrder.copy(sectionsVersion = responseOrder.sectionsVersion),
                )
            }
        }
    }

    private fun markConflictReloadPending(serverId: ServerId, sessionGeneration: Long) {
        synchronized(sidebarOrderStateLock) {
            if (sessionGeneration == homeSessionGeneration.value) {
                pendingConflictReloadServers.add(serverId)
            }
        }
    }

    private suspend fun runSidebarOrderMutation(
        serverId: ServerId,
        sessionGeneration: Long,
        generation: Long,
        request: SettingsServerSidebarOrderUpdateRequest,
        onResult: suspend (DataResult<SettingsServerSidebarOrderSnapshot>) -> Unit,
    ) {
        try {
            val result = updateSidebarOrder(request)
            if (result is DataResult.Content || result is DataResult.Empty) {
                noteSidebarOrderWriteSucceeded(
                    serverId = serverId,
                    sessionGeneration = sessionGeneration,
                    generation = generation,
                    wrotePinned = request.pinned != null,
                    wroteHiddenDms = request.hiddenDmIds != null,
                )
            }
            onResult(result)
        } finally {
            finishSidebarOrderMutationAndReplay(serverId, sessionGeneration)
        }
    }

    private suspend fun finishSidebarOrderMutationAndReplay(
        serverId: ServerId,
        sessionGeneration: Long,
    ) {
        var replayServerOrder: PerReceiverServerOrderUpdate? = null
        var replayPinned: PerReceiverPinnedUpdate? = null
        var localPinTouched = false
        var runConflictReload = false
        synchronized(sidebarOrderStateLock) {
            if (sessionGeneration != homeSessionGeneration.value) return@synchronized
            val remaining = (sidebarOrderMutationsInFlightByServer[serverId] ?: 1) - 1
            if (remaining <= 0) {
                sidebarOrderMutationsInFlightByServer.remove(serverId)
                sentPinnedByGenByServer.remove(serverId)
                sentOrderByGenByServer.remove(serverId)
                localPinTouched = pinTouchedDuringInFlightServers.remove(serverId)
                replayServerOrder = queuedPerReceiverServerOrderByServer.remove(serverId)
                replayPinned = queuedPerReceiverPinnedByServer.remove(serverId)
                runConflictReload = pendingConflictReloadServers.remove(serverId)
            } else {
                sidebarOrderMutationsInFlightByServer[serverId] = remaining
            }
        }
        if (sessionGeneration != homeSessionGeneration.value) return
        replayServerOrder?.let { queued ->
            val currentLocal = currentLocalSidebarOrderFor(serverId)
            val replayedOrder =
                if (localPinTouched && currentLocal != null) {
                    queued.sidebarOrder.withCanonicalTypedPinned(currentLocal.typedPinnedOrLegacy())
                } else {
                    queued.sidebarOrder
                }
            applyPerReceiverServerOrder(queued.copy(sidebarOrder = replayedOrder))
        }
        replayPinned?.let { queued ->
            val mergedOrder =
                currentLocalSidebarOrderFor(serverId)
                    ?.withCanonicalTypedPinned(queued.sidebarOrder.typedPinnedOrLegacy())
                    ?: queued.sidebarOrder
            applyPerReceiverPinned(queued.copy(sidebarOrder = mergedOrder))
        }
        if (runConflictReload) {
            reloadSidebarOrderAfterConflict(serverId, sessionGeneration)
        }
    }
    private var channelActivityMuteRequestSeq: Long = 0L
    private val channelActivityMuteRequests = linkedMapOf<ChannelId, ChannelActivityMuteRequest>()
    private val backgroundUnreadByScope =
        linkedMapOf<BackgroundUnreadScopeKey, BackgroundUnreadScopeProjection>()
    private var homeSurfaceVisible: Boolean = true
    private var hiddenHomeSnapshotDirty: Boolean = false
    private var hiddenHomeSnapshotDirtySeq: Long = 0L

    /**
     * A sync change ([RealtimeRefreshRequired.supersedesInFlightLoad]) marked the hidden Home dirty:
     * becoming visible must read fresh, not join a load sent before the change (Tenny 10-27).
     */
    private var hiddenHomeSnapshotDirtyBySync: Boolean = false
    /** Task #164: the one pending recovery read while Home's unread is stale. */
    private val unreadStaleRecovery =
        RaftStaleReadRecovery(
            scope = scope,
            label = "home_unread",
            diagnosticsLogger = { diagnosticsLogger(it) },
            delayMillis = staleRecoveryDelayMillis,
            scopeProvider = { this.scope },
        )
    private val dismissedLocalNotificationIds = mutableSetOf<String>()
    private var readPredictionRevisions: Map<ChannelId, Long> = emptyMap()
    private val localOptimisticRowBaselines =
        linkedMapOf<HomeOptimisticRowBaselineKey, MutableMap<String, HomeOptimisticRowBaseline>>()
    // Process read predictions and local realtime message patches are concurrent producers.
    // Own both read/transform/publish sequences here so neither can publish from a stale state.
    private val readProjectionOwnerLock = SynchronizedObject()
    // A reply into a thread Home does not know reloads the summary once per window (web followedThreadsRefresh).
    private val followedRefreshTriggeredByNotListed = atomic(false)
    private val followedThreadUnreadRefresh =
        HomeCoalescedRefresh.withCoalescedCount(
            scopeProvider = { this.scope },
            isVisible = { homeSurfaceVisible },
        ) { coalesced ->
            refreshFollowedThreadUnread(coalesced)
        }
    private fun cancelFollowedThreadUnreadRefresh() {
        followedRefreshTriggeredByNotListed.value = false
        followedThreadUnreadRefresh.cancel()
    }
    // `slock#19098/#19099/#19108`: gates followed-thread reloads, batches `followed_not_listed_ask`
    // summary reads with `followedWhenQueued` protection, and remembers read followed threads.
    private val followedNotListedCoordinator =
        FollowedNotListedCoordinator(
            scope = scope,
            isVisible = { homeSurfaceVisible },
            currentServerId = {
                (_state.value.content as? SharedHomeContentState.Content)?.baseSnapshot?.server?.id?.value
            },
            summaryFetcher = fetchChannelThreadSummaries,
            reloadRequest = {
                followedRefreshTriggeredByNotListed.value = true
                followedThreadUnreadRefresh.request()
            },
            reloadRequestNow = {
                followedRefreshTriggeredByNotListed.value = true
                followedThreadUnreadRefresh.requestNow()
            },
            nextAskDelayMillis = followedSummaryAskDelayMillis,
            diagnosticsLogger = { diagnosticsLogger(it) },
            scopeProvider = { this.scope },
        )
    // `slock #16474` (`loungeFollowListing.ts`): coalesced `GET /channels/dm?include=lounges` read
    // keeping Agent Lounge `listed` state in sync on follow/unfollow frames and unplaced follows.
    private val loungeDmListLock = SynchronizedObject()
    private var loungeDmListGeneration: Long = 0L
    private val loungeDmListAskedFor = mutableSetOf<String>()
    private val loungeDmListRetried = mutableSetOf<String>()
    private val loungeDmListWaiting = mutableSetOf<String>()
    private var loungeDmListWaitingForEvent: Boolean = false
    private val knownThreadParents = mutableMapOf<String, String>()
    private val pendingThreadUnfollowParents = mutableMapOf<String, String>()
    private val threadNotificationPrefsVersions = mutableMapOf<String, Long>()
    private val loungeDmListRefresh =
        HomeCoalescedRefresh(scopeProvider = { this.scope }, delayMillis = loungeDmListRefreshDelayMillis) {
            refreshDirectMessagesForLoungeListing()
        }
    // requestUnreadCountsReconcile: the running visible reconcile (its token) and whether asks came in meanwhile.
    private val unreadReconcileLock = SynchronizedObject()
    private var unreadReconcileOwner: Any? = null
    private var unreadReconcilePending = false
    // requestHiddenServerActivityUnreadRefresh (store scope only).
    private var hiddenServerUnreadJob: Job? = null
    private var hiddenServerUnreadAsked = false
    private var hiddenServerUnreadLastStartedAtMillis: Long? = null
    // Coalesced `servers/unread-summary` refresh triggered by non-selected server realtime events
    // (runs whether Home is visible or hidden so `serverActivityUnread` stays accurate for badges).
    private val backgroundServerActivityUnreadRefresh =
        HomeCoalescedRefresh(scopeProvider = { this.scope }, delayMillis = backgroundServerActivityUnreadRefreshDelayMillis) {
            refreshServerActivityUnreadOnly()
        }

    fun snapshotFor(serverId: ServerId): HomeSnapshot? =
        (_state.value.content as? SharedHomeContentState.Content)
            ?.snapshot
            ?.takeIf { snapshot -> snapshot.server.id == serverId }

    /**
     * Resolves locally known thread follow state for [serverId] across live followed-thread unread,
     * session-remembered read followed threads (`slock#19108`), local unfollow overrides, and
     * served `followed_not_listed_ask` answers (`slock#19098/#19099`).
     */
    @RaftCoreInternalApi fun knownThreadFollow(
        serverId: ServerId,
        parentMessageId: String,
        threadChannelId: String,
    ): ActivityKnownThreadFollow {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return ActivityKnownThreadFollow.Unknown
        if (content.baseSnapshot.server.id != serverId) return ActivityKnownThreadFollow.Unknown
        val listed = threadChannelId in content.baseSnapshot.followedThreadUnread
        return followedNotListedCoordinator.knownThreadFollow(
            parentMessageId = parentMessageId,
            threadChannelId = threadChannelId,
            currentlyListed = listed,
        )
    }

    /**
     * Updates cached channel capabilities after [SharedChannelAuthorityStore] re-reads
     * `GET /channels/:id` for a `channel:authority-updated` event, keeping Home snapshots in
     * step without a full Home reload.
     */
    @RaftCoreInternalApi fun applyChannelAuthorityRefreshed(
        serverId: ServerId,
        channelId: ChannelId,
        capabilities: ChannelCapabilities,
    ) {
        scope.launch {
            val updatedActive =
                applyHomeSnapshotLocally(reconcileLounges = false) { snapshot ->
                    if (snapshot.server.id != serverId) {
                        snapshot
                    } else {
                        snapshot.withChannelCapabilities(channelId, capabilities)
                    }
                }
            if (!updatedActive) {
                val cached = contentByServer[serverId] ?: return@launch
                val nextSnapshot = cached.snapshot.withChannelCapabilities(channelId, capabilities)
                val nextBase = cached.baseSnapshot.withChannelCapabilities(channelId, capabilities)
                if (nextSnapshot != cached.snapshot || nextBase != cached.baseSnapshot) {
                    contentByServer[serverId] =
                        cached.copy(snapshot = nextSnapshot, baseSnapshot = nextBase)
                }
            }
        }
    }

    @RaftCoreInternalApi fun snapshotLookupFor(serverId: ServerId): HomeSnapshotLookup? =
        (_state.value.content as? SharedHomeContentState.Content)
            ?.takeIf { content -> content.snapshot.server.id == serverId }
            ?.let { content ->
                HomeSnapshotLookup(
                    snapshot = content.snapshot,
                    authoritative = !content.isDurableIdentityCache && !content.needsNetworkRefresh,
                )
            }

    /**
     * Bounded wait for an in-flight home load, returning the resulting snapshot when it belongs to
     * [serverId]. Lets cold-start readers (e.g. thread initial access, task #387) reuse the single
     * home fetch instead of issuing a duplicate network request; returns null when no load is
     * in flight or the deadline elapses first.
     */
    suspend fun awaitSnapshotFor(serverId: ServerId, timeoutMillis: Long): HomeSnapshot? {
        val deadline = kotlin.time.TimeSource.Monotonic.markNow()
        while (true) {
            snapshotFor(serverId)?.let { return it }
            val remaining = timeoutMillis - deadline.elapsedNow().inWholeMilliseconds
            if (remaining <= 0) return null
            val job = loadJob?.takeIf { it.isActive } ?: return null
            withTimeoutOrNull(remaining) { job.join() } ?: return null
        }
    }

    /**
     * Like [awaitSnapshotFor], but also reports whether the snapshot came from a live network
     * refresh rather than the durable identity cache or a refresh-pending state. When a non-
     * authoritative cached snapshot is present while a live [loadJob] is active (e.g. Android cold
     * restore after backgrounding), waits boundedly for the live refresh before returning.
     */
    @RaftCoreInternalApi suspend fun awaitSnapshotLookupFor(serverId: ServerId, timeoutMillis: Long): HomeSnapshotLookup? {
        val deadline = kotlin.time.TimeSource.Monotonic.markNow()
        while (true) {
            val lookup = snapshotLookupFor(serverId)
            if (lookup != null && lookup.authoritative) return lookup
            val remaining = timeoutMillis - deadline.elapsedNow().inWholeMilliseconds
            if (remaining <= 0) return lookup
            val job = loadJob?.takeIf { it.isActive } ?: return lookup
            withTimeoutOrNull(remaining) { job.join() } ?: return snapshotLookupFor(serverId) ?: lookup
        }
    }

    private var stateDiagnosticsReason: String = "unknown"
    private var stateDiagnosticsIntent: SharedHomeIntent? = null

    fun updateRuntimeIntegrations(
        dataSource: SharedHomeDataSource,
        diagnosticsLogger: (String) -> Unit = {},
        loadSidebarOrder: suspend (ServerId) -> DataResult<SettingsServerSidebarOrderSnapshot> = { _ ->
            DataResult.Empty(EmptyReason.NoSettingsAvailable)
        },
        updateSidebarOrder: suspend (SettingsServerSidebarOrderUpdateRequest) -> DataResult<SettingsServerSidebarOrderSnapshot> = {
            DataResult.Empty(EmptyReason.NoSettingsAvailable)
        },
        loadServerOrder: suspend () -> DataResult<SettingsServerOrderSnapshot> = {
            DataResult.Empty(EmptyReason.NoSettingsAvailable)
        },
        updateServerOrder: suspend (SettingsServerOrderUpdateRequest) -> DataResult<SettingsServerOrderSnapshot> = {
            DataResult.Empty(EmptyReason.NoSettingsAvailable)
        },
        markChannelReadAll: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
            DataResult.Empty(EmptyReason.NoMessages)
        },
        markChannelUnread: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
            DataResult.Empty(EmptyReason.NoMessages)
        },
        markChannelUnreadForServer: (suspend (ServerId, ChannelId) -> DataResult<ReadReceiptResult>)? = this.markChannelUnreadForServer,
        markConversationReadAll: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
            DataResult.Empty(EmptyReason.NoMessages)
        },
        archiveChannel: suspend (ChannelId) -> DataResult<ChannelArchiveResult> = {
            DataResult.Empty(EmptyReason.NoChannels)
        },
        leaveChannel: suspend (ChannelId) -> DataResult<ChannelLeaveResult> = {
            DataResult.Empty(EmptyReason.NoChannels)
        },
        setChannelActivityMuted: suspend (ChannelId, Boolean) -> DataResult<ChannelActivityMuteSettings> = { _, _ ->
            DataResult.Empty(EmptyReason.NoChannels)
        },
        readReceiptCoordinator: ReadReceiptCoordinator? = this.readReceiptCoordinator,
        readReceiptOwnerFactory: ((String, String) -> ReadReceiptOwner)? = this.readReceiptOwnerFactory,
        readStateV1Canary: ReadStateV1ProductionCanary? = this.readStateV1Canary,
        viewerStateWriteCoordinator: SyncCoreViewerStateWriteCoordinator? = this.viewerStateWriteCoordinator,
        pinUpdateFailureCallback: (String) -> Unit = {},
        pinUpdateFailureWithTraceCallback: ((String, String?) -> Unit)? = null,
        onConversationReadAllAcknowledged: (accountId: String, event: PerReceiverReadStateChanged) -> Unit =
            this.onConversationReadAllAcknowledged,
        onChannelLeft: (ChannelId) -> Unit = this.onChannelLeft
    ) {
        loadJob?.cancel()
        agentDirectMessageStatusJob?.cancel()
        supersedeNotificationRequests()
        serverDrawerLoadJobs.values.forEach { it.cancel() }
        serverDrawerLoadJobs.clear()
        serverDrawerRequestGenerations.clear()
        loadJob = null
        agentDirectMessageStatusJob = null
        this.dataSource = dataSource
        this.diagnosticsLogger = diagnosticsLogger
        this.loadSidebarOrder = loadSidebarOrder
        this.updateSidebarOrder = updateSidebarOrder
        this.loadServerOrder = loadServerOrder
        this.updateServerOrder = updateServerOrder
        this.markChannelReadAll = markChannelReadAll
        this.markChannelUnread = markChannelUnread
        this.markChannelUnreadForServer = markChannelUnreadForServer
        this.markConversationReadAll = markConversationReadAll
        this.archiveChannel = archiveChannel
        this.leaveChannel = leaveChannel
        this.setChannelActivityMuted = setChannelActivityMuted
        this.readReceiptCoordinator = readReceiptCoordinator
        this.readReceiptOwnerFactory = readReceiptOwnerFactory
        this.readStateV1Canary = readStateV1Canary
        this.viewerStateWriteCoordinator = viewerStateWriteCoordinator
        this.pinUpdateFailureCallback = pinUpdateFailureCallback
        this.pinUpdateFailureWithTraceCallback = pinUpdateFailureWithTraceCallback
        this.onConversationReadAllAcknowledged = onConversationReadAllAcknowledged
        this.onChannelLeft = onChannelLeft
        diagnosticsLogger("home_runtime_integrations_updated")
    }

    private fun resolveDispatchScope(intent: SharedHomeIntent): CoroutineScope {
        val current = scope
        if (current.isActive) return current
        var shouldLog = false
        var recoveredFlag = false
        val resolved =
            synchronized(scopeRecoveryLock) {
                val latest = scope
                if (latest.isActive) return@synchronized latest
                val recovered =
                    if (intent.loadsHome) {
                        recoverScope?.invoke(this)?.takeIf { it.isActive }
                    } else {
                        null
                    }
                if (recovered != null) {
                    scope = recovered
                    lastLoggedInactiveScope = null
                    lifecycleAppForeground?.let { flow ->
                        lifecycleJob?.cancel()
                        lifecycleJob = launchAppLifecycleCollector(recovered, flow)
                    }
                    channelEntityStore?.let { sharedStore ->
                        channelEntityObserveJob?.cancel()
                        channelEntityObserveJob = launchChannelEntityObserver(recovered, sharedStore)
                    }
                    recoveredFlag = true
                    shouldLog = true
                } else if (intent.loadsHome || lastLoggedInactiveScope !== latest) {
                    lastLoggedInactiveScope = latest
                    shouldLog = true
                }
                recovered ?: latest
            }
        if (shouldLog) {
            diagnosticsLogger(
                "home_dispatch_inactive_scope intent=${intent.toSharedHomeIntentDiagnosticsLabel()} " +
                    "loadsHome=${intent.loadsHome} recovered=$recoveredFlag " +
                    "state=${_state.value.toSharedHomeStateDiagnosticsSummary()}"
            )
        }
        return resolved
    }

    fun dispatch(intent: SharedHomeIntent) {
        when (intent) {
            is SharedHomeIntent.ApplyReadReceiptPrediction -> {
                applyReadReceiptPrediction(intent.prediction)
                return
            }
            is SharedHomeIntent.ApplyReadReceiptFailure -> {
                handleReadReceiptFailure(intent.request)
                return
            }
            else -> Unit
        }
        if (intent.loadsHome) {
            if (debounceInFlightHomeLoad(intent)) {
                return
            }
            val dispatchScope = resolveDispatchScope(intent)
            val scopeActive = dispatchScope.isActive
            diagnosticsLogger(
                "home_dispatch_launch_load intent=${intent.toSharedHomeIntentDiagnosticsLabel()} " +
                    "cancelPrevious=${loadJob != null} scopeActive=$scopeActive " +
                    "state=${_state.value.toSharedHomeStateDiagnosticsSummary()}"
            )
            loadJob?.cancel()
            loadOutcome?.complete(false)
            agentDirectMessageStatusJob?.cancel()
            agentDirectMessageStatusJob = null
            if (!scopeActive) {
                loadJob = null
                loadOutcome = null
                loadJobLaunchIntent = null
                return
            }
            ensureChannelEntityObserver(dispatchScope)
            loadJobLaunchIntent = intent
            loadJobLaunchedAtMillis = nowMillis()
            loadJobLaunchedDirtySeq = hiddenHomeSnapshotDirtySeq
            val outcome = CompletableDeferred<Boolean>()
            loadOutcome = outcome
            loadJob =
                dispatchScope.launch {
                    var succeeded = false
                    try {
                        succeeded = acceptLoadIntent(intent)
                    } finally {
                        outcome.complete(succeeded)
                    }
                }.also { launched ->
                    launched.invokeOnCompletion { outcome.complete(false) }
                }
        } else {
            val dispatchScope = resolveDispatchScope(intent)
            if (!dispatchScope.isActive) return
            ensureChannelEntityObserver(dispatchScope)
            dispatchScope.launch {
                accept(intent)
            }
        }
    }

    private fun debounceInFlightHomeLoad(intent: SharedHomeIntent): Boolean {
        if (!intent.debouncesInFlightHomeLoad) return false
        return coalesceIntoInFlightHomeLoad(intent.toSharedHomeIntentDiagnosticsLabel())
    }

    /**
     * Foreground refresh requested by app/page visibility (resume, pageDidAppear) rather than by a
     * data event.
     *
     * Task #60: one return from background dispatched `Start` (shell home start check) and
     * `ForegroundRefresh` (shell pageDidAppear) in the same frame. ForegroundRefresh cancelled the
     * Start load and launched an identical one, so every resume paid two Home bootstraps (channels,
     * DMs, unread, sidebar order) and two rounds of Home state publication. The visibility refresh
     * now joins a Start/ForegroundRefresh load launched moments ago: that load was launched by the
     * same foreground transition, so its requests already carry foreground-fresh data. Older loads
     * are still replaced. Event-driven reconciles keep using [dispatch], which always refetches.
     */
    fun dispatchVisibleForegroundRefresh() {
        if (coalesceForegroundRefreshIntoFreshLoad()) return
        dispatch(SharedHomeIntent.ForegroundRefresh)
    }

    /**
     * Launches (or joins a fresh in-flight) visibility foreground refresh and returns whether
     * that network load succeeded (`DataResult.Content` or `DataResult.Empty`). Used by
     * [SharedHomeShellStore]'s outcome-tracked [RaftFreshnessGate] (#wg-mobile-feedback:#274).
     */
    suspend fun refreshVisibleForegroundForFreshness(): Boolean {
        val (activeJob, activeOutcome) =
            scope.raftWithStoreScope {
                dispatchVisibleForegroundRefresh()
                loadJob to loadOutcome
            }
        activeJob?.join()
        return activeOutcome?.await() ?: false
    }

    private fun coalesceForegroundRefreshIntoFreshLoad(): Boolean {
        if (loadJob?.isActive != true) return false
        val launchIntent = loadJobLaunchIntent
        if (launchIntent != SharedHomeIntent.Start && launchIntent != SharedHomeIntent.ForegroundRefresh) return false
        val ageMillis = nowMillis() - loadJobLaunchedAtMillis
        if (ageMillis !in 0L..FOREGROUND_REFRESH_COALESCE_WINDOW_MILLIS) return false
        diagnosticsLogger(
            "home_load_debounce intent=${SharedHomeIntent.ForegroundRefresh.toSharedHomeIntentDiagnosticsLabel()} " +
                "reason=fresh_in_flight_load launchedBy=${launchIntent.toSharedHomeIntentDiagnosticsLabel()} " +
                "ageMs=$ageMillis"
        )
        return true
    }

    private fun coalesceIntoInFlightHomeLoad(intentLabel: String): Boolean {
        if (loadJob?.isActive != true) return false
        diagnosticsLogger(
            "home_load_debounce intent=$intentLabel " +
                "reason=in_flight_load"
        )
        return true
    }

    fun clear() {
        synchronized(scopeRecoveryLock) {
            channelEntityObserveJob?.cancel()
            channelEntityObserveJob = null
        }
        loadJob?.cancel()
        loadJob = null
        loadOutcome?.complete(false)
        loadOutcome = null
        supersedeNotificationRequests()
        agentDirectMessageStatusJob?.cancel()
        agentDirectMessageStatusJob = null
        serverDrawerLoadJobs.values.forEach { it.cancel() }
        serverDrawerLoadJobs.clear()
        serverDrawerRequestGenerations.clear()
        sidebarOrderByServer.clear()
        synchronized(sidebarOrderStateLock) {
            sidebarOrderGenerationByServer.clear()
            sidebarOrderMutationsInFlightByServer.clear()
            sidebarPinChangeVersionByServer.clear()
            sidebarPinnedItemGenByServer.clear()
            sidebarHiddenDmGenByServer.clear()
            sidebarFieldGensByServer.clear()
            lastSucceededPinnedWriteGenByServer.clear()
            lastSucceededHiddenDmWriteGenByServer.clear()
            sentPinnedByGenByServer.clear()
            sentOrderByGenByServer.clear()
            pinTouchedDuringInFlightServers.clear()
            queuedPerReceiverServerOrderByServer.clear()
            queuedPerReceiverPinnedByServer.clear()
            pendingConflictReloadServers.clear()
        }
        hiddenHomeSnapshotDirtyBySync = false
        hiddenHomeSnapshotDirtySeq = 0L
        loadJobLaunchedDirtySeq = 0L
        contentByServer.clear()
        backgroundUnreadByScope.clear()
        homeConversationIdentityStates.clear()
        supplementalConversationIdentityStates.clear()
        conversationIdentityAccountByServer.clear()
        conversationIdentityStates.value = emptyMap()
        conversationIdentityOwners.value = emptyMap()
        hiddenHomeSnapshotDirty = false
        cancelFollowedThreadUnreadRefresh()
        followedNotListedCoordinator.reset()
        backgroundServerActivityUnreadRefresh.cancel()
        resetLoungeListingState()
        synchronized(unreadReconcileLock) {
            unreadReconcileOwner = null
            unreadReconcilePending = false
        }
        hiddenServerUnreadJob?.cancel()
        hiddenServerUnreadJob = null
        hiddenServerUnreadAsked = false
        synchronized(readProjectionOwnerLock) {
            readPredictionRevisions = emptyMap()
            localOptimisticRowBaselines.clear()
        }
    }

    /**
     * Retires the current in-memory Home projection after an auth/session boundary.
     *
     * [clear] intentionally only retires jobs and auxiliary indexes for ordinary teardown. A
     * session reset must also replace the published state, otherwise the old account's rows stay
     * visible (and can suppress the successor account's first Home load). Durable identity
     * snapshots are owned by the persistence slice and are deliberately left untouched.
     */
    fun reset() {
        scope.raftRunOnStoreScope {
            resetOnStore()
        }
    }

    private fun resetOnStore() {
        homeSessionGeneration.incrementAndGet()
        clearRealtimeUnreadWatches()
        synchronized(realtimeRowGuardLock) {
            realtimeRowGuards.clear()
            createdChannelGuards.clear()
            joinedChannelGuards.clear()
        }
        if (channelEntityStore == null) {
            effectiveChannelEntityStore.clear()
        }
        clear()
        dismissedLocalNotificationIds.clear()
        homeSurfaceVisible = true
        _state.value = SharedHomeState()
    }

    suspend fun awaitRealtimeSettled() {
        while (true) {
            val observedLoad = loadJob
            val observedAgentStatus = agentDirectMessageStatusJob
            observedLoad?.join()
            observedAgentStatus?.join()
            if (loadJob === observedLoad && agentDirectMessageStatusJob === observedAgentStatus) return
        }
    }

    fun supplementConversationIdentity(
        snapshot: InboxSnapshot,
        dmPeerNames: Map<String, String> = emptyMap()
    ) {
        supplementConversationIdentity(
            serverId = snapshot.server.id,
            source = SharedConversationIdentitySupplementSource.Activity,
            items = snapshot.items,
            dmPeerNames = dmPeerNames
        )
    }

    fun supplementConversationIdentity(
        serverId: ServerId,
        source: SharedConversationIdentitySupplementSource,
        items: List<InboxItem>,
        dmPeerNames: Map<String, String> = emptyMap()
    ) {
        val serverKey = serverId.value
        supplementalConversationIdentityStates
            .getOrPut(serverKey) { linkedMapOf() }[source] =
            items.toSharedConversationDirectoryState(serverId, dmPeerNames, logger = diagnosticsLogger)
        publishConversationIdentity(serverKey)
    }

    /**
     * Publish the canonical row returned by POST /channels/dm before navigating to Thread.
     *
     * A newly created empty DM is not necessarily present in the current Home snapshot yet. The
     * route deliberately carries identity only, so Thread needs this repository-owned directory
     * candidate to render the peer header until Home refreshes. Home remains last-writer authority
     * in [publishConversationIdentity], and an auth/server change rejects the captured response.
     */
    suspend fun supplementOpenedDirectMessage(
        authority: OpenedDirectMessageAuthority,
        conversation: HomeDirectMessageRow
    ): Boolean {
        val currentSession = authStore.readSession()
        if (
            currentSession == null ||
            currentSession.user.id != authority.accountId.value ||
            currentSession.currentServerId != authority.serverId.value
        ) {
            diagnosticsLogger(
                "conversation_directory_dm_open_drop reason=authority_changed " +
                    "serverId=${authority.serverId.value} accountMatched=${currentSession?.user?.id == authority.accountId.value}"
            )
            return false
        }
        val projection = conversation.toSharedConversationDirectoryProjection(authority.serverId)
        if (
            projection == null ||
            projection.conversationKind != ConversationKind.DirectMessage ||
            projection.peerIdentity == null
        ) {
            diagnosticsLogger(
                "conversation_directory_dm_open_drop reason=invalid_projection " +
                    "serverId=${authority.serverId.value} channelId=${conversation.channelId.value}"
            )
            return false
        }

        val serverKey = authority.serverId.value
        val ownerChanged = bindConversationIdentityOwner(serverKey, authority.accountId.value)
        val sources = supplementalConversationIdentityStates.getOrPut(serverKey) { linkedMapOf() }
        val existing = sources[SharedConversationIdentitySupplementSource.DirectMessageOpen]
        sources[SharedConversationIdentitySupplementSource.DirectMessageOpen] =
            listOfNotNull(
                existing,
                listOf(projection).toSharedConversationDirectoryState(logger = diagnosticsLogger)
            ).mergedSharedConversationDirectoryState(logger = diagnosticsLogger)
        publishConversationIdentity(serverKey, forcePublication = ownerChanged)
        diagnosticsLogger(
            "conversation_directory_dm_open_accept " +
                "serverId=$serverKey channelId=${projection.canonicalChannelId}"
        )
        return true
    }

    override fun observeServer(serverId: ServerId): Flow<SharedConversationDirectoryState> =
        conversationIdentityStates
            .map { byServer -> byServer[serverId.value] ?: SharedConversationDirectoryState() }
            .distinctUntilChanged()

    /** Synchronous snapshot of [serverId]'s live conversation directory, without waiting on composition. */
    fun currentConversationDirectory(serverId: ServerId): SharedConversationDirectoryState =
        conversationIdentityStates.value[serverId.value] ?: SharedConversationDirectoryState()

    /** Live stream of per-server conversation directories for non-composition observers (e.g. covered shell intake). */
    fun observeConversationDirectories(): StateFlow<Map<String, SharedConversationDirectoryState>> =
        conversationIdentityStates.asStateFlow()

    override fun projectionFlow(
        serverId: ServerId,
        ids: Collection<String>
    ): Flow<Map<String, SharedConversationDirectoryProjection>> =
        observeServer(serverId)
            .map { state ->
                ids
                    .filter { it.isNotBlank() }
                    .associateWith { id -> state.resolve(id) }
                    .filterValues { it != null }
                    .mapValues { (_, value) -> value!! }
            }
            .distinctUntilChanged()

    override fun resolveProjection(
        serverId: ServerId,
        id: String
    ): SharedConversationDirectoryProjection? =
        conversationIdentityStates.value[serverId.value]?.resolve(id)

    /**
     * Owner-checked candidate lookup for [RaftKnownEntityResolver]: the in-memory Home/Activity
     * row for [id], only when this store collected [serverId]'s directory for [accountId].
     * Every server visited in this process keeps its rows, so switching back paints at once.
     */
    fun knownConversationCandidate(
        accountId: String,
        serverId: ServerId,
        id: String
    ): SharedConversationDirectoryProjection? {
        val account = accountId.trim().takeIf { it.isNotBlank() } ?: return null
        if (conversationIdentityOwners.value[serverId.value] != account) return null
        return resolveProjection(serverId, id)
    }

    private suspend fun acceptLoadIntent(intent: SharedHomeIntent): Boolean {
        var succeeded = false
        withStateDiagnosticsContext(intent) {
            succeeded =
                when (intent) {
                    SharedHomeIntent.Start ->
                        load(
                            _state.value.serverSwitchState,
                            showRefreshAffordance =
                                (_state.value.content as? SharedHomeContentState.Content)
                                    ?.needsNetworkRefresh
                                    ?: true,
                        )
                    SharedHomeIntent.Refresh -> {
                        val nextSwitch = _state.value.serverSwitchState.refresh()
                        reduceState(_state.value.copy(serverSwitchState = nextSwitch))
                        load(
                            nextSwitch,
                            showRefreshAffordance = true,
                        )
                    }
                    SharedHomeIntent.ForegroundRefresh ->
                        load(
                            _state.value.serverSwitchState,
                            showRefreshAffordance = false,
                        )
                    is SharedHomeIntent.SelectServer -> selectServerAndLoad(intent.serverId)
                    else -> {
                        accept(intent)
                        true
                    }
                }
        }
        return succeeded
    }

    private suspend fun selectServerAndLoad(serverId: String): Boolean {
        val currentServerId = (_state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id?.value
        reconcileNotificationAuthority(authStore.readSession(), serverId)
        supersedeServerDrawerRequest(ServerId(serverId))
        // A pending followed-thread reload belongs to the server being left; its result
        // would be dropped anyway, so don't spend the request.
        if (serverId != currentServerId) {
            cancelFollowedThreadUnreadRefresh()
            followedNotListedCoordinator.reset()
            backgroundServerActivityUnreadRefresh.cancel()
            resetLoungeListingState()
        }
        val nextSwitch =
            if (serverId == currentServerId) {
                _state.value.serverSwitchState.refresh()
            } else {
                _state.value.serverSwitchState.select(serverId)
            }
        startServerSwitchWatchdog(nextSwitch.pendingServerId)
        val nextDrawerIntent = _state.value.serverDrawerCommandIntent.transitionTo(false)
        nextDrawerIntent.supersededGeneration?.let { generation ->
            diagnosticsLogger("server_drawer_command_superseded generation=$generation")
        }
        reduceState(
            _state.value.copy(
                serverSwitcherExpanded = false,
                serverDrawer = _state.value.serverDrawer.copy(expanded = false, reorderMode = false),
                serverDrawerCommandIntent = nextDrawerIntent.intent,
                serverSwitchState = nextSwitch,
                selectedConversationId = null,
                selectedTopAction = null,
                // #81: clear badge on server switch so the host
                // stops showing a stale count from the previous
                // server before the new server's first
                // /servers/unread-summary arrives. See
                // AppBadgeCount.DISABLED semantics.
                appBadgeCount = AppBadgeCount.DISABLED
            )
        )
        return load(
            nextSwitch,
            showRefreshAffordance = true,
            commitRequestedServerSelection = true,
        )
    }

    suspend fun accept(intent: SharedHomeIntent) {
        scope.raftWithStoreScope {
            acceptOnStore(intent)
        }
    }

    private suspend fun acceptOnStore(intent: SharedHomeIntent) {
        ensureChannelEntityObserver(scope)
        withStateDiagnosticsContext(intent) {
            when (intent) {
            SharedHomeIntent.Start -> {
                load(
                    _state.value.serverSwitchState,
                    showRefreshAffordance =
                        (_state.value.content as? SharedHomeContentState.Content)
                            ?.needsNetworkRefresh
                            ?: true,
                )
            }
            SharedHomeIntent.Refresh -> {
                val targetServerId =
                    _state.value.serverSwitchState.selectedServerId ?: authStore.readSession()?.currentServerId
                if (!targetServerId.isNullOrBlank()) {
                    val reloaded =
                        runCatchingPreservingCancellation { refreshServerRoleIfGuest?.invoke(targetServerId) }
                            .getOrNull()
                    if (reloaded != null) {
                        syncSessionServers()
                    }
                }
                val nextSwitch = _state.value.serverSwitchState.refresh()
                reduceState(_state.value.copy(serverSwitchState = nextSwitch))
                load(
                    nextSwitch,
                    showRefreshAffordance = true,
                )
            }
            SharedHomeIntent.ForegroundRefresh -> {
                load(
                    _state.value.serverSwitchState,
                    showRefreshAffordance = false,
                )
            }
            SharedHomeIntent.ToggleServerSwitcher -> {
                val expanding = !_state.value.serverSwitcherExpanded
                val drawer =
                    if (expanding) {
                        openedServerDrawerState(authStore.readSession())
                    } else {
                        _state.value.serverDrawer.copy(expanded = false, reorderMode = false)
                    }
                val nextIntent = _state.value.serverDrawerCommandIntent.transitionTo(expanding)
                nextIntent.supersededGeneration?.let { generation ->
                    diagnosticsLogger("server_drawer_command_superseded generation=$generation")
                }
                reduceState(
                    _state.value.copy(
                        serverSwitcherExpanded = expanding,
                        serverDrawer = drawer,
                        serverDrawerCommandIntent = nextIntent.intent
                    )
                )
                if (expanding) {
                    launchServerOrderRefreshForOpenSwitcher()
                    val currentServerId =
                        (_state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id
                    drawer.expandedServerIds.forEach { serverId ->
                        if (drawer.sections[serverId]?.content == null || serverId != currentServerId) {
                            launchServerDrawerSectionLoad(serverId, force = false)
                        }
                    }
                }
            }
            SharedHomeIntent.DismissServerSwitcher -> {
                val nextIntent = _state.value.serverDrawerCommandIntent.transitionTo(false)
                nextIntent.supersededGeneration?.let { generation ->
                    diagnosticsLogger("server_drawer_command_superseded generation=$generation")
                }
                reduceState(
                    _state.value.copy(
                        serverSwitcherExpanded = false,
                        serverDrawer = _state.value.serverDrawer.copy(expanded = false, reorderMode = false),
                        serverDrawerCommandIntent = nextIntent.intent
                    )
                )
            }
            is SharedHomeIntent.ToggleServerDrawerSection ->
                toggleServerDrawerSection(intent.serverId)
            is SharedHomeIntent.RetryServerDrawerSection ->
                launchServerDrawerSectionLoad(intent.serverId, force = true)
            is SharedHomeIntent.SelectConversation ->
                reduceState(
                    _state.value.copy(
                        selectedConversationId = intent.threadId,
                        selectedTopAction = null
                    )
                )
            SharedHomeIntent.ClearSelectedConversation ->
                reduceState(_state.value.copy(selectedConversationId = null))
            is SharedHomeIntent.SelectTopAction ->
                reduceState(
                    _state.value.copy(
                        selectedConversationId = null,
                        selectedTopAction = intent.action
                    )
                )
            is SharedHomeIntent.ApplyRealtimeEvent ->
                applyRealtimeEvent(ServerId(intent.serverId), intent.event)
            is SharedHomeIntent.ApplyBackgroundServerUnreadEvent ->
                applyBackgroundServerUnreadEvent(ServerId(intent.serverId), intent.event)
            SharedHomeIntent.RefreshNotifications ->
                loadNotifications()
            is SharedHomeIntent.UpsertNotification ->
                upsertNotification(intent.notification)
            is SharedHomeIntent.DismissNotification ->
                dismissNotification(intent.id)
            is SharedHomeIntent.ChannelCreated ->
                reduceState(_state.value.withCreatedChannel(intent.channel))
            is SharedHomeIntent.ChannelJoined -> applyChannelJoined(intent)
            is SharedHomeIntent.ChannelMembershipEnded -> applyChannelMembershipEnded(intent)
            is SharedHomeIntent.ChannelProfileUpdated ->
                applyChannelProfileUpdated(intent)
            is SharedHomeIntent.SelectServer -> {
                selectServerAndLoad(intent.serverId)
            }
            is SharedHomeIntent.SetSurfaceVisible ->
                setHomeSurfaceVisible(intent.visible)
            is SharedHomeIntent.TogglePinned ->
                togglePinned(intent)
            is SharedHomeIntent.SetPinnedSortMode ->
                setPinnedSortMode(intent.mode)
            is SharedHomeIntent.SetChannelSortMode ->
                setChannelSortMode(intent.mode)
            is SharedHomeIntent.SetJointChannelSortMode ->
                setJointChannelSortMode(intent.mode)
            is SharedHomeIntent.CreateSidebarSection ->
                createSidebarSection(
                    name = intent.name,
                    emoji = intent.emoji,
                    moveConversationId = intent.moveConversationId,
                    moveConversationIds = intent.moveConversationIds,
                    insertBeforeSectionId = intent.insertBeforeSectionId,
                    newSectionId = intent.newSectionId,
                )
            is SharedHomeIntent.BulkMoveSidebarItems ->
                bulkMoveSidebarItems(intent.entries, intent.target)
            is SharedHomeIntent.PlaceNewChannelInSidebar ->
                placeNewChannelInSidebar(intent.channelId, intent.target)
            is SharedHomeIntent.UndoBulkMoveSidebarItems ->
                undoBulkMoveSidebarItems(intent.undo, intent.removeEmptySectionId, intent.serverId)
            is SharedHomeIntent.RenameSidebarSection ->
                renameSidebarSection(intent.sectionId, intent.name, intent.emoji)
            is SharedHomeIntent.DeleteSidebarSection ->
                deleteSidebarSection(intent.sectionId)
            is SharedHomeIntent.MoveConversationToSection ->
                moveConversationToSection(intent.conversationId, intent.sectionId)
            is SharedHomeIntent.SetSidebarSectionSortMode ->
                setSidebarSectionSortMode(intent.sectionId, intent.mode)
            is SharedHomeIntent.ReorderSidebar ->
                reorderSidebar(intent)
            is SharedHomeIntent.ReorderServers ->
                reorderServers(intent.serverOrder)
            SharedHomeIntent.SyncSessionServers ->
                syncSessionServers()
            is SharedHomeIntent.MarkRead ->
                markConversationRead(intent.conversationId)
            is SharedHomeIntent.MarkUnread ->
                markConversationUnread(intent.conversationId)
            is SharedHomeIntent.MarkConversationReadAll ->
                markConversationReadAll(intent.conversationId)
            is SharedHomeIntent.ProjectThreadUnfollow ->
                projectThreadUnfollow(intent.threadChannelId, intent.phase, intent.parentChannelId)
            is SharedHomeIntent.NoteLoungeThreadFollowed ->
                noteLoungeThreadFollowed(intent)
            is SharedHomeIntent.MarkFollowedThreadRead ->
                markFollowedThreadRead(intent.threadChannelId)
            is SharedHomeIntent.CloseDirectMessage ->
                closeDirectMessage(intent.conversationId)
            is SharedHomeIntent.ReopenClosedConversation ->
                reopenClosedConversation(intent.conversationId)
            is SharedHomeIntent.OwnMessagesSent -> {
                unhideDirectMessagesWithOwnReply(ServerId(intent.serverId), intent.channelIds)
                noteOwnSentConversationsForLoungeListing(
                    ServerId(intent.serverId),
                    intent.channelIds,
                    intent.loungeParentChannelId,
                )
            }
            is SharedHomeIntent.ArchiveChannel ->
                archiveConversationChannel(intent.conversationId)
            is SharedHomeIntent.LeaveChannel ->
                leaveConversationChannel(intent.conversationId)
            is SharedHomeIntent.SetChannelActivityMuted ->
                setConversationActivityMuted(intent.conversationId, intent.muted)
            is SharedHomeIntent.ApplyPerReceiverReadState ->
                if (applyPerReceiverReadState(intent.update).requiresReconcile()) {
                    scheduleReadStateReconcile()
                }
            is SharedHomeIntent.ApplyPerReceiverNotificationPrefs ->
                applyPerReceiverNotificationPrefs(intent.update)
            is SharedHomeIntent.ApplyPerReceiverServerOrder ->
                applyPerReceiverServerOrder(intent.update)
            is SharedHomeIntent.ApplyPerReceiverPinned ->
                applyPerReceiverPinned(intent.update)
            is SharedHomeIntent.ApplyReadReceiptPrediction ->
                applyReadReceiptPrediction(intent.prediction)
            is SharedHomeIntent.ApplyReadReceiptFailure ->
                handleReadReceiptFailure(intent.request)
            is SharedHomeIntent.HydrateDirectMessagePreview ->
                hydrateDirectMessagePreview(intent)
        }
        }
    }

    /**
     * Hydrates the identity-bound Home snapshot without starting a network request.
     *
     * Cold-start callers use this while the auth gate is still reconciling a cached session.
     * The follow-up [SharedHomeIntent.Start] is deliberately separate so an expired token cannot
     * make the first paint wait behind the auth refresh. The durable slice remains the sole cache
     * reader; no product content is transported through route/pageData.
    */
    @RaftCoreInternalApi suspend fun hydrateCachedHome(serverId: ServerId): Boolean =
        // Called from the app shell's LaunchedEffect (main thread): hop onto the store dispatcher
        // like dispatch() does, so the Loading write and the diagnostics context stay confined.
        scope.raftWithStoreScope {
            withStateDiagnosticsContext(SharedHomeIntent.Start) {
                hydrateCachedHomeForServer(serverId)
            }
            val content = _state.value.content as? SharedHomeContentState.Content ?: return@raftWithStoreScope false
            content.isDurableIdentityCache &&
                content.needsNetworkRefresh &&
                content.snapshot.server.id == serverId &&
                content.snapshot.currentMember.id.value == content.session.user.id
        }

    private suspend fun hydrateCachedHomeForServer(serverId: ServerId) {
        val session = authStore.readSession() ?: return
        val server = session.servers.firstOrNull { it.id == serverId.value } ?: return
        val sessionForServer =
            session.copy(
                selectedServerId = server.id,
                selectedServerSlug = server.slug
            )
        val current = _state.value.content as? SharedHomeContentState.Content
        if (
            current != null &&
                current.snapshot.server.id == serverId &&
                current.snapshot.currentMember.id.value == sessionForServer.user.id
        ) {
            return
        }
        reduceState(
            _state.value.copy(
                content = SharedHomeContentState.Loading(sessionForServer)
            )
        )
        diagnosticsLogger(
            "home_cached_hydrate_result serverId=${serverId.value} " +
                "content=${_state.value.content is SharedHomeContentState.Content}"
        )
    }

    private suspend fun withStateDiagnosticsContext(intent: SharedHomeIntent, block: suspend () -> Unit) {
        val previousReason = stateDiagnosticsReason
        val previousIntent = stateDiagnosticsIntent
        stateDiagnosticsReason = intent.toSharedHomeIntentDiagnosticsLabel()
        stateDiagnosticsIntent = intent
        try {
            block()
        } finally {
            stateDiagnosticsReason = previousReason
            stateDiagnosticsIntent = previousIntent
        }
    }

    private fun SharedHomeState.withCreatedChannel(channel: HomeChannelRow): SharedHomeState {
        val nextContent =
            when (val current = content) {
                is SharedHomeContentState.Content -> {
                    synchronized(realtimeRowGuardLock) {
                        createdChannelGuards +=
                            HomeCreatedChannelGuard(
                                current.baseSnapshot.server.id,
                                channel,
                                kotlin.time.TimeSource.Monotonic.markNow(),
                            )
                    }
                    contentFromDurableSnapshot(
                        snapshot =
                            current.baseSnapshot.copy(
                                channels =
                                    (current.baseSnapshot.channels.filterNot {
                                        it.threadId == channel.threadId ||
                                            it.channelId == channel.channelId
                                    } + channel)
                            ),
                        session = current.session,
                        contentRefreshing = false,
                        previousContent = current
                    )
                }
                else -> current
            }
        return copy(
            content = nextContent,
            selectedConversationId = channel.threadId.value,
            selectedTopAction = null
        )
    }

    private fun applyChannelJoined(intent: SharedHomeIntent.ChannelJoined) {
        val current = _state.value.content as? SharedHomeContentState.Content ?: return
        val serverId = current.baseSnapshot.server.id
        if (serverId.value != intent.serverId) return
        synchronized(realtimeRowGuardLock) {
            joinedChannelGuards.removeAll { it.channelId == intent.channelId }
            joinedChannelGuards +=
                HomeJoinedChannelGuard(serverId, intent.channelId, intent.rowIfMissing, kotlin.time.TimeSource.Monotonic.markNow())
        }
        applyHomeSnapshotLocally { it.withJoinedChannel(intent.channelId, intent.rowIfMissing) }
    }

    /** The person left or deleted [channelId]: no guard may bring back or re-mark its row on the next fetch. */
    private fun dropChannelGuards(channelId: ChannelId) {
        synchronized(realtimeRowGuardLock) {
            joinedChannelGuards.removeAll { it.channelId == channelId }
            createdChannelGuards.removeAll { it.channel.channelId == channelId }
        }
    }

    private fun applyChannelMembershipEnded(intent: SharedHomeIntent.ChannelMembershipEnded) {
        dropChannelGuards(intent.channelId)
        val conversationId = intent.channelId.value
        val selected =
            (_state.value.content as? SharedHomeContentState.Content)
                ?.snapshot
                ?.findHomeConversation(conversationId)
                ?.threadId
                ?.value
                ?.takeIf { it == _state.value.selectedConversationId }
        applyHomeSnapshotLocally {
            if (intent.keepListed) it.withHomeChannelLeft(conversationId) else it.withoutHomeConversation(conversationId)
        }
        if (!intent.keepListed && selected != null) {
            reduceState(_state.value.copy(selectedConversationId = null))
        }
    }

    private fun applyChannelProfileUpdated(intent: SharedHomeIntent.ChannelProfileUpdated) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val targetServerId = intent.serverId ?: current?.snapshot?.server?.id
        if (targetServerId != null) {
            effectiveChannelEntityStore.applyPatch(
                serverId = targetServerId,
                channelId = intent.channelId,
                patch =
                    ChannelEntityPatch(
                        name = intent.name,
                        description = intent.description,
                        updateDescription = intent.updateDescription,
                        channelType = intent.channelType,
                        visitorVisible = intent.guestVisible,
                    ),
            )
        }
        if (current != null && (targetServerId == null || current.snapshot.server.id == targetServerId)) {
            applyHomeSnapshotLocally(intentOverride = intent) { snapshot ->
                snapshot.withChannelProfile(
                    channelId = intent.channelId,
                    name = intent.name,
                    description = intent.description,
                    updateDescription = intent.updateDescription,
                    channelType = intent.channelType,
                    guestVisible = intent.guestVisible,
                )
            }
            val activeContent = _state.value.content as? SharedHomeContentState.Content
            if (
                activeContent != null &&
                activeContent.snapshot.server.id in _state.value.serverDrawer.sections &&
                _state.value.serverDrawer.sections[activeContent.snapshot.server.id]?.content?.snapshot != activeContent.snapshot
            ) {
                reduceState(
                    _state.value.copy(
                        serverDrawer =
                            _state.value.serverDrawer.withServerContent(
                                activeContent,
                                HomeServerDrawerLoadStatus.Loaded,
                            )
                    ),
                    reconcileLounges = false,
                )
            }
            return
        }
        if (targetServerId != null) {
            val cached = contentByServer[targetServerId] ?: return
            val nextSnapshot =
                cached.snapshot.withChannelProfile(
                    channelId = intent.channelId,
                    name = intent.name,
                    description = intent.description,
                    updateDescription = intent.updateDescription,
                    channelType = intent.channelType,
                    guestVisible = intent.guestVisible,
                )
            val nextBase =
                cached.baseSnapshot.withChannelProfile(
                    channelId = intent.channelId,
                    name = intent.name,
                    description = intent.description,
                    updateDescription = intent.updateDescription,
                    channelType = intent.channelType,
                    guestVisible = intent.guestVisible,
                )
            if (nextSnapshot != cached.snapshot || nextBase != cached.baseSnapshot) {
                updateConversationIdentity(nextBase)
                val nextCached = cached.copy(snapshot = nextSnapshot, baseSnapshot = nextBase)
                contentByServer[targetServerId] = nextCached
                if (targetServerId in _state.value.serverDrawer.sections) {
                    reduceState(
                        _state.value.copy(
                            serverDrawer =
                                _state.value.serverDrawer.withServerContent(
                                    nextCached,
                                    HomeServerDrawerLoadStatus.Loaded,
                                )
                        ),
                        reconcileLounges = false,
                    )
                }
            }
        }
    }

    private suspend fun applyRealtimeEvent(serverId: ServerId, event: RealtimeEvent) {
        val current = _state.value.content
        val currentContent = current as? SharedHomeContentState.Content
        val visibleServerId = currentContent?.snapshot?.server?.id
        if (visibleServerId != null && visibleServerId != serverId) {
            return
        }
        // User-room events (`notification:*`, `activity_done:updated`, `read_state:updated`) span
        // every server the account belongs to. When one arrives on the selected server's socket for
        // another server, leave this server's Home snapshot and dirty flag untouched and update the
        // other server's unread projection instead.
        val crossServerEventServerId =
            when (event) {
                is NotificationLevelChanged -> event.serverId
                is NotificationRetracted -> event.serverId
                is NotificationPushReceived -> event.serverId
                is ActivityDoneUpdated -> event.serverId
                is PerReceiverReadStateChanged -> event.serverId
                else -> null
            }
        if (crossServerEventServerId != null && visibleServerId != null && crossServerEventServerId != visibleServerId) {
            applyBackgroundServerUnreadEvent(crossServerEventServerId, event)
            return
        }
        val realtimeMessages = event.homeRealtimeMessages()
        rememberThreadParentsFromRealtime(event, realtimeMessages)
        // Task #59: the user's own message (from this or another device) unhides its DM even
        // while Home is hidden, so the row is there when the user comes back to Home.
        currentContent?.let { content ->
            val currentMemberId = MemberId(content.session.user.id)
            val ownRepliedDmIds = realtimeMessages.ownRepliedConversationIds(currentMemberId)
            if (ownRepliedDmIds.isNotEmpty()) unhideDirectMessagesWithOwnReply(serverId, ownRepliedDmIds)
            realtimeMessages.forEach { message ->
                if (
                    message.author.id == currentMemberId &&
                    message.author.kind == MemberKind.Human &&
                    message.messageType != MessageType.System &&
                    message.delegatedBy == null
                ) {
                    noteOwnMessageForLoungeListing(serverId, message)
                }
            }
        }
        // Agent Lounge v0: a message in a known Lounge (or in one of its threads) is its latest activity.
        realtimeMessages.forEach { message ->
            val channelId = message.channelId?.value
            if (channelId != null && RaftAgentLounges.lounge(serverId.value, channelId) != null) {
                RaftAgentLounges.noteActivity(serverId.value, channelId, message.timestampLabel)
            }
            val parentChannelId = message.conversationContext?.parentChannelId?.value
            if (parentChannelId != null && parentChannelId != channelId && RaftAgentLounges.lounge(serverId.value, parentChannelId) != null) {
                RaftAgentLounges.noteActivity(serverId.value, parentChannelId, message.timestampLabel)
            }
        }
        if (event is RealtimeRefreshRequired && event.scope == RealtimeRefreshScope.Machines) {
            // Visible: the Machines refresh below reads the list again. Hidden: the reload on
            // return must read it too, not reuse the held one (sync on, Tenny 10-27).
            dataSource.dropHeldMachines()
        }
        if (
            event is RealtimeRefreshRequired &&
            event.reason == build.raft.app.data.realtime.RealtimeSocketEvents.ChannelUpdated &&
            event.channelId != null &&
            event.channelAnnouncement != null
        ) {
            val targetServerId = event.serverId ?: serverId
            val targetChannelId = event.channelId
            val hasAnnouncement = event.channelAnnouncement.artifactId != null
            val isNonChannel =
                event.channelType.equals("dm", ignoreCase = true) ||
                    event.channelType.equals("thread", ignoreCase = true) ||
                    event.channelType.equals("task", ignoreCase = true) ||
                    currentContent?.snapshot?.directMessages?.any { it.channelId == targetChannelId } == true
            if (!isNonChannel) {
                effectiveChannelEntityStore.applyPatch(
                    serverId = targetServerId,
                    channelId = targetChannelId,
                    patch = ChannelEntityPatch(hasAnnouncement = hasAnnouncement),
                )
            }
            applyHomeSnapshotLocally { snapshot ->
                if (snapshot.server.id != targetServerId) {
                    snapshot
                } else {
                    snapshot.withChannelAnnouncementHint(targetChannelId, hasAnnouncement)
                }
            }
        }
        if (
            event is RealtimeRefreshRequired &&
            event.reason == build.raft.app.data.realtime.RealtimeSocketEvents.ChannelUpdated &&
            event.channelId != null &&
            (
                event.channelName != null ||
                    event.channelDescriptionPresent ||
                    event.channelType != null ||
                    event.channelGuestVisible != null
            )
        ) {
            val targetServerId = event.serverId ?: serverId
            val targetChannelId = event.channelId
            val isNonChannel =
                event.channelType.equals("dm", ignoreCase = true) ||
                    event.channelType.equals("thread", ignoreCase = true) ||
                    event.channelType.equals("task", ignoreCase = true) ||
                    currentContent?.snapshot?.directMessages?.any { it.channelId == targetChannelId } == true
            if (!isNonChannel) {
                effectiveChannelEntityStore.applyPatch(
                    serverId = targetServerId,
                    channelId = targetChannelId,
                    patch =
                        ChannelEntityPatch(
                            name = event.channelName,
                            description = event.channelDescription,
                            updateDescription = event.channelDescriptionPresent,
                            channelType = event.channelType,
                            visitorVisible = event.channelGuestVisible,
                        ),
                )
            }
            val persistIntent =
                SharedHomeIntent.ChannelProfileUpdated(
                    channelId = targetChannelId,
                    name = event.channelName,
                    description = event.channelDescription,
                    serverId = targetServerId,
                    updateDescription = event.channelDescriptionPresent,
                    channelType = event.channelType,
                    guestVisible = event.channelGuestVisible,
                )
            applyHomeSnapshotLocally(intentOverride = persistIntent) { snapshot ->
                if (snapshot.server.id != targetServerId) {
                    snapshot
                } else {
                    snapshot.withChannelProfile(
                        channelId = targetChannelId,
                        name = event.channelName,
                        description = event.channelDescription,
                        updateDescription = event.channelDescriptionPresent,
                        channelType = event.channelType,
                        guestVisible = event.channelGuestVisible,
                    )
                }
            }
        }
        if (!homeSurfaceVisible) {
            applyRealtimeEventWhileHomeHidden(serverId, event)
            return
        }
        if (event is RealtimeRefreshRequired) {
            applyRealtimeRefresh(event)
            return
        }
        if (event is MemberPresenceUpdated) return
        if (event is DirectMessageCreated) {
            // The new DM row only arrives through a Home reload. Launch it instead of running it
            // inline: this apply runs on the live realtime path (under the realtime authority
            // registry lock), so an inline bootstrap would hold every later realtime event behind
            // the Home network requests.
            val nextSwitch = _state.value.serverSwitchState.refresh()
            reduceState(_state.value.copy(serverSwitchState = nextSwitch))
            loadJob?.cancel()
            agentDirectMessageStatusJob?.cancel()
            agentDirectMessageStatusJob = null
            loadJobLaunchIntent = null
            val reloadIntent = SharedHomeIntent.ApplyRealtimeEvent(serverId.value, event)
            loadJob =
                scope.launch {
                    withStateDiagnosticsContext(reloadIntent) {
                        load(nextSwitch, showRefreshAffordance = false)
                    }
                }
            return
        }
        if (event is PerReceiverReadStateChanged) {
            applyPerReceiverReadStateChanged(serverId, event)
            return
        }
        if (event is PerReceiverNotificationPrefsChanged) {
            applyPerReceiverNotificationPrefsChanged(serverId, event)
            return
        }
        if (event is NotificationLevelChanged) {
            applyNotificationLevelChanged(serverId, event)
            return
        }
        if (event is PerReceiverPinnedChanged) {
            applyPerReceiverPinnedChanged(serverId, event)
            return
        }
        synchronized(readProjectionOwnerLock) {
            applyRealtimeHomeEventLocally(serverId, event)
        }
    }

    private suspend fun applyBackgroundServerUnreadEvent(serverId: ServerId, event: RealtimeEvent): Boolean {
        val current = _state.value
        val content = current.content as? SharedHomeContentState.Content ?: return false
        if (content.snapshot.server.id == serverId) return false
        if (content.session.servers.none { it.id == serverId.value }) return false
        val memberId = MemberId(content.session.user.id)
        return when (event) {
            is MessageNew -> {
                val updated = applyBackgroundUnreadMessages(serverId, memberId, listOf(event.message))
                if (updated) backgroundServerActivityUnreadRefresh.request()
                updated
            }
            is SyncResumeResponse -> {
                val updated = applyBackgroundUnreadMessages(serverId, memberId, event.messages)
                if (updated) backgroundServerActivityUnreadRefresh.request()
                updated
            }
            is NotificationRetracted -> {
                if (event.serverId != serverId) return false
                backgroundServerActivityUnreadRefresh.request()
                true
            }
            is NotificationPushReceived -> {
                if (event.serverId != serverId) return false
                backgroundServerActivityUnreadRefresh.request()
                true
            }
            is ActivityDoneUpdated -> {
                if (event.serverId != serverId) return false
                backgroundServerActivityUnreadRefresh.request()
                true
            }
            is NotificationLevelChanged -> {
                if (event.serverId != serverId) return false
                backgroundServerActivityUnreadRefresh.request()
                true
            }
            is PerReceiverReadStateChanged -> {
                if (event.serverId != null && event.serverId != serverId) return false
                var accepted = false
                event.scopes.forEach { scope ->
                    val productionOwner =
                        readReceiptOwnerFactory
                            ?.invoke(serverId.value, memberId.value)
                            ?.toReadStateV1ProductionOwner()
                    if (productionOwner != null) {
                        val disposition =
                            readStateV1Canary?.applyOwnerRealtime(
                                owner = productionOwner,
                                channelId = scope.scopeId.value,
                                readStateVersion = scope.readStateVersion,
                                maxReadSeq = scope.maxReadSeq,
                            )
                        if (disposition != null && disposition !is ReadStateV1ProductionDisposition.Legacy) {
                            return@forEach
                        }
                    }
                    accepted =
                        applyBackgroundReadState(
                        serverId = serverId,
                        memberId = memberId,
                        scope = scope
                    ) || accepted
                }
                if (accepted) {
                    if (homeSurfaceVisible) {
                        scheduleReadStateReconcile()
                    } else {
                        backgroundServerActivityUnreadRefresh.request()
                    }
                }
                accepted
            }
            else -> false
        }
    }

    private fun applyBackgroundUnreadMessages(
        serverId: ServerId,
        memberId: MemberId,
        messages: List<Message>
    ): Boolean {
        var increment = 0
        messages
            .distinctBy { it.id }
            .filter { it.author.id != memberId && it.countsUnread }
            .forEach { message ->
            val scopeId = message.channelId ?: ChannelId(message.threadId.value)
            val checkpoint = perReceiverStateVersionStore.readReadStateCheckpoint(serverId, memberId, scopeId)
            if (message.seq != null && message.seq <= checkpoint.maxReadSeq) return@forEach
            val key = BackgroundUnreadScopeKey(serverId, scopeId)
            val projection = backgroundUnreadByScope.getOrPut(key) { BackgroundUnreadScopeProjection() }
            // Already counted (live, then again in a `sync:resume` batch): seqs are server-global.
            if (message.seq != null && projection.countBySeq.containsKey(message.seq)) return@forEach
            val seq = message.seq
            if (seq == null) {
                projection.unknownSeqCount += 1
            } else {
                projection.countBySeq[seq] = (projection.countBySeq[seq] ?: 0) + 1
                projection.trimOldestBuckets()
            }
            increment += 1
        }
        if (increment == 0) return false
        val current = _state.value
        val previous = current.serverUnreadCounts[serverId.value] ?: 0
        return reduceState(
            current.copy(
                serverUnreadCounts =
                    current.serverUnreadCounts + (serverId.value to (previous + increment).coerceAtLeast(0))
            )
        )
    }

    private fun applyBackgroundReadState(
        serverId: ServerId,
        memberId: MemberId,
        scope: build.raft.app.model.PerReceiverReadStateScope
    ): Boolean {
        val incomingMaxReadSeq = scope.maxReadSeq ?: return false
        val factResult =
            perReceiverStateVersionStore.applyOrObserveReadStateFact(
                serverId = serverId,
                memberId = memberId,
                scopeId = scope.scopeId,
                incomingVersion = scope.readStateVersion,
                incomingMaxReadSeq = incomingMaxReadSeq
            )
        if (factResult != PerReceiverReadStateFactResult.Accepted) return false
        val key = BackgroundUnreadScopeKey(serverId, scope.scopeId)
        val projection = backgroundUnreadByScope[key] ?: return true
        val clearedUnread = projection.removeThrough(incomingMaxReadSeq)
        if (projection.isEmpty()) backgroundUnreadByScope.remove(key)
        if (clearedUnread == 0) return true
        val current = _state.value
        val previous = current.serverUnreadCounts[serverId.value] ?: 0
        return reduceState(
            current.copy(
                serverUnreadCounts =
                    current.serverUnreadCounts +
                        (serverId.value to (previous - clearedUnread).coerceAtLeast(0))
            )
        )
    }

    // RFC 041 wire events carry the scope facts but not the receiving member —
    // the server emits them to the caller's `user:<id>` room, so the member is
    // whoever this session is. Enrich with the current snapshot's identity and
    // hand each scope to the version-gated applier; a mismatched or stale
    // scope is a per-scope no-op there, never a batch failure.
    private suspend fun applyPerReceiverReadStateChanged(
        serverId: ServerId,
        event: PerReceiverReadStateChanged
    ) {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val memberId = content.snapshot.currentMember.id
        val eventServerId = event.serverId ?: serverId
        var needsReconcile = false
        event.scopes.forEach { scope ->
            val productionOwner =
                readReceiptOwnerFactory
                    ?.invoke(eventServerId.value, memberId.value)
                    ?.toReadStateV1ProductionOwner()
            if (productionOwner != null) {
                val disposition =
                    readStateV1Canary?.applyOwnerRealtime(
                        owner = productionOwner,
                        channelId = scope.scopeId.value,
                        readStateVersion = scope.readStateVersion,
                        maxReadSeq = scope.maxReadSeq,
                    )
                if (disposition != null && disposition !is ReadStateV1ProductionDisposition.Legacy) {
                    // ReadStateV1 owns the durable (version, maxReadSeq) cursor, but its fact carries
                    // neither the server's `unreadCount` nor `markedUnread`. Project those authoritative
                    // hints onto the Home row whenever ReadStateV1 accepted or matched this event.
                    if (
                        disposition is ReadStateV1ProductionDisposition.Selected &&
                            (
                                disposition.result == ReadStateV1GenerationResult.Committed ||
                                    disposition.result == ReadStateV1GenerationResult.Current
                                )
                    ) {
                        val effectiveMaxReadSeq =
                            if (scope.unreadCount == null) disposition.projectedFact?.maxReadSeq ?: scope.maxReadSeq else null
                        val changed =
                            synchronized(readProjectionOwnerLock) {
                                applyHomeSnapshotLocally { snapshot ->
                                    if (snapshot.server.id != eventServerId || snapshot.currentMember.id != memberId) {
                                        snapshot
                                    } else {
                                        snapshot.withPerReceiverReadState(
                                            update =
                                                PerReceiverReadStateUpdate(
                                                    serverId = eventServerId,
                                                    memberId = memberId,
                                                    channelId = scope.scopeId,
                                                    version = scope.readStateVersion,
                                                    maxReadSeq = effectiveMaxReadSeq,
                                                    unreadCount = scope.unreadCount,
                                                    markedUnread = scope.markedUnread,
                                                ),
                                            mutateReadStateMaxReadSeq = false,
                                        )
                                    }
                                }
                            }
                        if (changed && scope.unreadCount == null) {
                            needsReconcile = true
                        }
                    }
                    return@forEach
                }
            }
            val outcome =
                applyPerReceiverReadState(
                    PerReceiverReadStateUpdate(
                        serverId = eventServerId,
                        memberId = memberId,
                        channelId = scope.scopeId,
                        version = scope.readStateVersion,
                        maxReadSeq = scope.maxReadSeq,
                        unreadCount = scope.unreadCount,
                        markedUnread = scope.markedUnread
                    )
                )
            diagnosticsLogger(
                "per_receiver_read_state_apply serverId=${eventServerId.value} scopeId=${scope.scopeId.value} " +
                    "version=${scope.readStateVersion} maxReadSeq=${scope.maxReadSeq ?: -1} " +
                    "result=${outcome.diagnosticsName}"
            )
            needsReconcile = needsReconcile || outcome == HomeReadStateApplyOutcome.AcceptedNeedsReconcile
        }
        if (needsReconcile) scheduleReadStateReconcile()
    }

    private data class PreparedReadStateV1Hydrates(
        val snapshot: HomeSnapshot,
        val selectedAdjudication: Boolean = false,
        val publication: ReadStateV1PreparedPublication? = null,
        val projectionFact: ReadStateV1Fact? = null,
    )

    private suspend fun prepareReadStateV1Hydrates(snapshot: HomeSnapshot): PreparedReadStateV1Hydrates {
        val canary = readStateV1Canary ?: return PreparedReadStateV1Hydrates(snapshot)
        val owner =
            readReceiptOwnerFactory
                ?.invoke(snapshot.server.id.value, snapshot.currentMember.id.value)
                ?.toReadStateV1ProductionOwner()
                ?: return PreparedReadStateV1Hydrates(snapshot)
        val projectedFacts = mutableMapOf<ChannelId, ReadStateV1Fact?>()
        var selectedAdjudication = false
        var publication: ReadStateV1PreparedPublication? = null
        var projectionFact: ReadStateV1Fact? = null
        (snapshot.channels + snapshot.directMessages).forEach { row ->
            val hydrate = row.readStateV1Hydrate ?: return@forEach
            val channelId = row.channelId?.value ?: return@forEach
            when (val disposition = canary.prepareHydrate(owner, channelId, hydrate.readStateVersion, hydrate.maxReadSeq)) {
                is ReadStateV1ProductionDisposition.Selected -> {
                    selectedAdjudication = true
                    publication = disposition.preparedPublication
                    projectedFacts[ChannelId(channelId)] = disposition.projectedFact
                    if (disposition.requiresProjectionConfirmation && disposition.projectedFact != null) {
                        projectionFact = disposition.projectedFact
                    }
                }
                is ReadStateV1ProductionDisposition.SelectedFailure -> {
                    selectedAdjudication = true
                    publication = disposition.preparedPublication
                    projectedFacts[ChannelId(channelId)] = null
                }
                ReadStateV1ProductionDisposition.Legacy -> Unit
            }
        }
        if (projectedFacts.isEmpty() && !selectedAdjudication) return PreparedReadStateV1Hydrates(snapshot)
        return PreparedReadStateV1Hydrates(
            snapshot =
                snapshot.copy(
                    channels =
                        snapshot.channels.map { row ->
                            if (row.channelId !in projectedFacts) row
                            else row.copy(readStateMaxReadSeq = projectedFacts[row.channelId]?.maxReadSeq)
                        },
                    directMessages =
                        snapshot.directMessages.map { row ->
                            if (row.channelId !in projectedFacts) row
                            else row.copy(readStateMaxReadSeq = projectedFacts[row.channelId]?.maxReadSeq)
                        },
                ),
            selectedAdjudication = selectedAdjudication,
            publication = publication,
            projectionFact = projectionFact,
        )
    }

    @RaftCoreInternalApi fun applyReadStateV1Projection(owner: ReadStateV1ProductionOwner, fact: ReadStateV1Fact) {
        scope.raftRunOnStoreScope {
            applyReadStateV1ProjectionOnStore(owner, fact)
        }
    }

    private fun applyReadStateV1ProjectionOnStore(owner: ReadStateV1ProductionOwner, fact: ReadStateV1Fact) {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val currentOwner =
            readReceiptOwnerFactory
                ?.invoke(content.snapshot.server.id.value, content.snapshot.currentMember.id.value)
                ?.toReadStateV1ProductionOwner()
                ?: return
        if (currentOwner != owner) return
        readReceiptOwnerFactory
            ?.invoke(content.snapshot.server.id.value, content.snapshot.currentMember.id.value)
            ?.let { readOwner ->
                readReceiptCoordinator?.noteReadFrontier(
                    readOwner,
                    ChannelId(fact.channelId),
                    ReadReceiptFrontier(
                        fact.maxReadSeq,
                        fact.readStateVersion,
                        content.snapshot.isConversationMarkedUnread(fact.channelId)
                    )
                )
            }
        val changed = synchronized(readProjectionOwnerLock) {
            applyHomeSnapshotLocally { snapshot ->
                snapshot.withPerReceiverReadState(
                    PerReceiverReadStateUpdate(
                        serverId = snapshot.server.id,
                        memberId = snapshot.currentMember.id,
                        channelId = ChannelId(fact.channelId),
                        version = fact.readStateVersion,
                        maxReadSeq = fact.maxReadSeq,
                    )
                )
            }
        }
        if (changed) scheduleReadStateReconcile()
    }

    /**
     * Refreshes `/servers/unread-summary` on every background -> foreground return while Home is
     * hidden (e.g. Activity tab or pushed Thread) for multi-server accounts, so reads made on
     * Web/Desktop for non-selected servers clear `serverActivityUnread[otherServer]`. Started by
     * the host (not the constructor) so test scopes terminate cleanly.
     */
    @RaftCoreInternalApi fun followAppLifecycle(
        appForeground: Flow<Boolean> = this.appForeground,
    ): Job =
        synchronized(scopeRecoveryLock) {
            lifecycleAppForeground = appForeground
            lifecycleJob?.cancel()
            launchAppLifecycleCollector(scope, appForeground).also { lifecycleJob = it }
        }

    private fun launchAppLifecycleCollector(
        targetScope: CoroutineScope,
        appForeground: Flow<Boolean>,
    ): Job =
        targetScope.launch {
            var previous: Boolean? = null
            appForeground.collect { foreground ->
                val returned = foreground && previous == false
                previous = foreground
                if (!foreground) {
                    hiddenServerUnreadAsked = false
                    hiddenServerUnreadJob?.cancel()
                    hiddenServerUnreadJob = null
                } else if (returned) {
                    requestHiddenServerActivityUnreadRefreshIfMultiServerOnStore()
                }
            }
        }

    /**
     * Warm foreground return while Home is hidden on a multi-server account: schedule the
     * throttled `/servers/unread-summary` refresh alone (no full Home reload).
     */
    @RaftCoreInternalApi fun requestHiddenServerActivityUnreadRefreshIfMultiServer() {
        scope.launch { requestHiddenServerActivityUnreadRefreshIfMultiServerOnStore() }
    }

    private fun requestHiddenServerActivityUnreadRefreshIfMultiServerOnStore() {
        if (homeSurfaceVisible) return
        if (!appForeground.value) {
            diagnosticsLogger("home_hidden_server_unread_skip reason=app_background")
            return
        }
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        if (content.session.servers.size <= 1) return
        val serverId = content.baseSnapshot.server.id.value
        val downForMillis = socketDownForMillis(serverId)
        if (!shouldRereadWithSocketDown(downForMillis)) {
            diagnosticsLogger("home_hidden_server_unread_skip serverId=$serverId reason=socket_down downForMs=$downForMillis")
            return
        }
        // Warm foreground return can trigger both `followAppLifecycle` and `SharedHomeShellStore`'s
        // foreground refresh within the same resume tick; skip queuing a redundant trailing fetch
        // when a hidden summary refresh just started.
        val lastStarted = hiddenServerUnreadLastStartedAtMillis
        if (lastStarted != null && nowMillis() - lastStarted < HOME_HIDDEN_SERVER_UNREAD_COALESCE_WINDOW_MS) {
            return
        }
        requestHiddenServerActivityUnreadRefresh()
    }

    /**
     * Hidden Home: `servers/unread-summary` alone, for [SharedHomeState.serverActivityUnread] (the
     * launcher badge's other-server counts), leading + trailing at most once per
     * [HOME_HIDDEN_SERVER_UNREAD_REFRESH_MIN_INTERVAL_MS]. Stops once Home shows or the process
     * leaves foreground. Runs on the store scope.
     */
    private fun requestHiddenServerActivityUnreadRefresh() {
        if (!appForeground.value) {
            diagnosticsLogger("home_hidden_server_unread_skip reason=app_background")
            return
        }
        hiddenServerUnreadAsked = true
        if (hiddenServerUnreadJob?.isActive == true) return
        hiddenServerUnreadJob =
            scope.launch {
                while (hiddenServerUnreadAsked) {
                    val wait =
                        hiddenServerUnreadLastStartedAtMillis
                            ?.let { it + HOME_HIDDEN_SERVER_UNREAD_REFRESH_MIN_INTERVAL_MS - nowMillis() }
                            ?: 0L
                    if (wait > 0L) delay(wait)
                    hiddenServerUnreadAsked = false
                    if (homeSurfaceVisible || !appForeground.value) break
                    hiddenServerUnreadLastStartedAtMillis = nowMillis()
                    refreshServerActivityUnreadOnly()
                }
            }
    }

    private suspend fun refreshServerActivityUnreadOnly() {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val serverId = content.baseSnapshot.server.id
        val session = authStore.readSession() ?: return
        val owner = readReceiptOwnerFactory?.invoke(serverId.value, session.user.id) ?: return
        val result =
            try {
                dataSource.serverUnreadSummary(serverId, DataRequestPriority.Background)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                diagnosticsLogger("home_hidden_server_unread_refresh result=exception")
                return
            }
        val summaries = (result as? DataResult.Content)?.data
        if (summaries == null) {
            // Stale, failed or empty: keep the counts shown.
            diagnosticsLogger("home_hidden_server_unread_refresh result=unavailable")
            return
        }
        val now = _state.value
        val nowContent = now.content as? SharedHomeContentState.Content ?: return
        val liveOwner =
            authStore.readSession()?.let { live -> readReceiptOwnerFactory?.invoke(serverId.value, live.user.id) }
        if (nowContent.baseSnapshot.server.id != serverId || liveOwner != owner) return
        val nextServerUnreadCounts =
            if (summaries.isEmpty()) {
                now.serverUnreadCounts
            } else {
                now.serverUnreadCounts +
                    summaries.mapNotNull { summary ->
                        val id = summary.serverId.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        id to summary.unreadCount.coerceAtLeast(0)
                    }
            }
        reduceState(
            now.copy(
                serverUnreadCounts = nextServerUnreadCounts,
                serverActivityUnread =
                    HomeServerActivityUnreadProjection(
                        requestOwner = owner,
                        countsByServer = summaries.serverActivityUnreadCounts(),
                        serverPushMutedByServer = summaries.serverPushMutedByServer(),
                    )
            )
        )
        diagnosticsLogger("home_hidden_server_unread_refresh result=content servers=${summaries.size}")
    }

    private fun scheduleReadStateReconcile() {
        diagnosticsLogger("per_receiver_read_state_reconcile reason=incomplete_home_projection")
        dispatch(SharedHomeIntent.ForegroundRefresh)
    }

    /**
     * Activity changed unread counts Home cannot work out itself: a read-state fact Activity accepted
     * (Home and Activity share the checkpoints, so only the first taker sees it), Activity's Done or
     * Mark all read. Home reloads to take the server's counts.
     *
     * Storm fix (feedback fb-52cc0499): Activity reported every accepted read straight to
     * [SharedHomeIntent.ForegroundRefresh], so each thread opened from Activity cost a whole Home
     * bootstrap (channels, DMs, unread, unread summary, sidebar order; ~720 KB) while Home was not
     * even on screen (75 of them in 28 minutes). Hidden Home now does what it already does for the
     * realtime events it receives while hidden: mark itself dirty and read once when it shows again
     * ([setHomeSurfaceVisible]). Visible Home reloads at once; asks that arrive while that reload runs
     * fold into ONE reload after it, so the last ask still gets an answer read after it.
     *
     * Only Activity's callback comes here; Home's own read-state reconciles stay immediate. Callable
     * from any thread: the work runs on the store [scope] (serial), so it is ordered with
     * [setHomeSurfaceVisible] and load commits.
     */
    fun requestUnreadCountsReconcile(reason: String) {
        scope.launch { reconcileUnreadCountsOnStore(reason) }
    }

    private fun reconcileUnreadCountsOnStore(reason: String) {
        if (!homeSurfaceVisible) {
            val serverId = (_state.value.content as? SharedHomeContentState.Content)?.baseSnapshot?.server?.id
            if (serverId == null) {
                // Nothing loaded to correct; Home's own start reads the counts when it shows.
                diagnosticsLogger("per_receiver_read_state_reconcile_deferred reason=$reason detail=no_content")
                return
            }
            hiddenHomeSnapshotDirty = true
            hiddenHomeSnapshotDirtySeq += 1L
            diagnosticsLogger("per_receiver_read_state_reconcile_deferred reason=$reason detail=surface_hidden")
            markHomeRealtimeDirty(serverId, "read_state_reconcile")
            // The launcher badge sums every server's Activity unread from Home's state: keep that part
            // fresh while hidden with the light summary read (at most one per window).
            requestHiddenServerActivityUnreadRefresh()
            return
        }
        val token = Any()
        val launch =
            synchronized(unreadReconcileLock) {
                if (unreadReconcileOwner != null) {
                    unreadReconcilePending = true
                    false
                } else {
                    unreadReconcileOwner = token
                    unreadReconcilePending = false
                    true
                }
            }
        if (!launch) {
            diagnosticsLogger("per_receiver_read_state_reconcile_coalesced reason=$reason")
            return
        }
        diagnosticsLogger("per_receiver_read_state_reconcile reason=$reason")
        dispatch(SharedHomeIntent.ForegroundRefresh)
        val reconcileLoad = loadJob
        val follower =
            scope.launch {
                var handOff = false
                reconcileLoad?.join()
                while (true) {
                    val again =
                        synchronized(unreadReconcileLock) {
                            if (unreadReconcileOwner !== token) return@launch
                            if (unreadReconcilePending) {
                                unreadReconcilePending = false
                                true
                            } else {
                                unreadReconcileOwner = null
                                false
                            }
                        }
                    if (!again) return@launch
                    if (!homeSurfaceVisible) {
                        handOff = true
                        break
                    }
                    diagnosticsLogger("per_receiver_read_state_reconcile reason=coalesced_trailing")
                    dispatch(SharedHomeIntent.ForegroundRefresh)
                    loadJob?.join()
                }
                // Hidden meanwhile: the trailing ask becomes Home's dirty mark.
                if (handOff) {
                    synchronized(unreadReconcileLock) {
                        if (unreadReconcileOwner === token) unreadReconcileOwner = null
                    }
                    reconcileUnreadCountsOnStore("coalesced_trailing")
                }
            }
        // Runs even when the scope was cancelled before the follower started: never leave a dead owner.
        follower.invokeOnCompletion {
            synchronized(unreadReconcileLock) {
                if (unreadReconcileOwner === token) unreadReconcileOwner = null
            }
        }
    }

    private fun applyPerReceiverNotificationPrefsChanged(
        serverId: ServerId,
        event: PerReceiverNotificationPrefsChanged
    ) {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val memberId = content.snapshot.currentMember.id
        val eventServerId = event.serverId ?: serverId
        val applied =
            applyPerReceiverNotificationPrefs(
                PerReceiverNotificationPrefsUpdate(
                    serverId = eventServerId,
                    memberId = memberId,
                    channelId = event.scopeId,
                    version = event.prefsVersion,
                    preference = event.preference
                )
            )
        diagnosticsLogger(
            "per_receiver_notification_prefs_apply serverId=${eventServerId.value} scopeId=${event.scopeId.value} " +
                "version=${event.prefsVersion} muted=${event.preference.activityMuted} " +
                "result=${if (applied) "applied" else "skipped"}"
        )
    }

    private fun applyPerReceiverPinnedChanged(
        serverId: ServerId,
        event: PerReceiverPinnedChanged
    ) {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val eventServerId = event.serverId ?: serverId
        val update =
            PerReceiverPinnedUpdate(
                serverId = eventServerId,
                memberId = content.snapshot.currentMember.id,
                version = event.pinnedVersion,
                sidebarOrder =
                    content.snapshot.sidebarOrder
                        ?.withCanonicalTypedPinned(event.pinned)
                        ?: SettingsServerSidebarOrderSnapshot().withCanonicalTypedPinned(event.pinned)
            )
        val applied = applyPerReceiverPinned(update)
        diagnosticsLogger(
            "per_receiver_pinned_apply serverId=${eventServerId.value} " +
                "version=${event.pinnedVersion} pinned=${event.pinned.size} " +
                "result=${if (applied) "applied" else "skipped"}"
        )
    }

    private suspend fun applyRealtimeEventWhileHomeHidden(serverId: ServerId, event: RealtimeEvent) {
        when (event) {
            is NotificationLevelChanged -> {
                if (event.scope.equals("thread", ignoreCase = true) && event.serverId == serverId) {
                    val scopeId = event.scopeId.trim().takeIf { it.isNotEmpty() }
                    if (scopeId == null || acceptThreadNotificationPrefsVersion(scopeId, event.prefsVersion)) {
                        followedNotListedCoordinator.noteThreadFollowChanged(event.serverId.value, scopeId)
                    }
                }
            }
            is ThreadUpdated -> {
                val snapshot = (_state.value.content as? SharedHomeContentState.Content)?.baseSnapshot
                if (snapshot != null && snapshot.server.id == serverId) {
                    val threadId = event.threadChannelId.value
                    val parentChannelId =
                        event.parentChannelId?.value?.trim()?.takeIf(String::isNotEmpty)
                            ?: resolveThreadParentChannelId(snapshot, serverId, threadId)
                    val parentChannelType =
                        event.parentChannelType?.trim()?.takeIf(String::isNotEmpty)
                            ?: resolveParentChannelType(snapshot, parentChannelId)
                    followedNotListedCoordinator.noteReplyFollows(
                        miss =
                            FollowedThreadMiss(
                                parentMessageId = event.parentMessageId.value,
                                threadChannelId = threadId,
                                parentChannelId = parentChannelId,
                                parentChannelType = parentChannelType,
                                replyChannelType = event.latestReplyChannelType,
                                latestReply = event.latestReply?.toFollowedThreadReplyMessage(event),
                                isUnreadForViewer = false,
                            ),
                        viewerId = snapshot.currentMember.id.value,
                    )
                }
            }
            else -> Unit
        }
        when (event) {
            is RealtimeRefreshRequired -> {
                if (event.scope == RealtimeRefreshScope.Announcements) {
                    Unit
                } else if (event.scope == RealtimeRefreshScope.Machines) {
                    // Mirror web `slock#20050` `onVisibilityChange`: mark machine notifications owed
                    // while Home is hidden so returning inside the 15 s cooldown still waits out
                    // the remaining cooldown without triggering a full Home reload.
                    val bypassCooldown = !isThrottledRealtimeMachineNotificationReason(event.reason)
                    val cancelledPending =
                        synchronized(notificationOwnerLock) {
                            pendingMachineNotificationsOnVisible = true
                            if (bypassCooldown) {
                                pendingMachineNotificationsBypassCooldownOnVisible = true
                            }
                            val pendingJob = pendingRealtimeMachineNotificationsJob
                            pendingRealtimeMachineNotificationsJob = null
                            pendingJob
                        }
                    cancelledPending?.cancel()
                } else if (event.updatesHomeSnapshot()) {
                    hiddenHomeSnapshotDirty = true
                    hiddenHomeSnapshotDirtySeq += 1L
                    if (event.supersedesInFlightLoad) hiddenHomeSnapshotDirtyBySync = true
                    markHomeRealtimeDirty(serverId, "refresh:${event.scope}")
                }
            }
            is MemberPresenceUpdated -> Unit
            else -> {
                if (event.updatesHomeSnapshot()) {
                    hiddenHomeSnapshotDirty = true
                    hiddenHomeSnapshotDirtySeq += 1L
                    markHomeRealtimeDirty(serverId, event.homeRealtimeDirtyReason())
                }
            }
        }
    }

    private suspend fun setHomeSurfaceVisible(visible: Boolean) {
        val current = _state.value
        if (homeSurfaceVisible == visible) return
        homeSurfaceVisible = visible
        if (!visible) {
            val cancelledPending =
                synchronized(notificationOwnerLock) {
                    val pendingJob = pendingRealtimeMachineNotificationsJob
                    pendingRealtimeMachineNotificationsJob = null
                    if (pendingJob?.isPendingOrActive() == true) {
                        pendingMachineNotificationsOnVisible = true
                        pendingJob
                    } else {
                        null
                    }
                }
            cancelledPending?.cancel()
            return
        }
        // Task #164: a recovery read skipped while Home was hidden runs now.
        if (_state.value.unreadStale) {
            if (unreadStaleRecovery.armed) {
                unreadStaleRecovery.nudge("home_visible")
            } else {
                unreadStaleRecovery.schedule(retryAfterMillis = null) { recoverStaleHomeUnread() }
            }
        }
        if (visible && current.homeRealtimeDirty) {
            val currentContent = current.content as? SharedHomeContentState.Content
            if (hiddenHomeSnapshotDirty) {
                hiddenHomeSnapshotDirty = false
                val dirtySeq = hiddenHomeSnapshotDirtySeq
                val dirtyBySync = hiddenHomeSnapshotDirtyBySync
                hiddenHomeSnapshotDirtyBySync = false
                val inFlightPredatesDirty = loadJob?.isActive == true && loadJobLaunchedDirtySeq < dirtySeq
                if ((dirtyBySync || inFlightPredatesDirty) && loadJob?.isActive == true) {
                    // The in-flight load started before a hidden realtime/sync change arrived: replace
                    // it rather than joining a response that predates the unread/message change.
                    val reason = if (dirtyBySync) "visible_dirty_sync" else "visible_dirty_stale_load"
                    diagnosticsLogger("home_realtime_refresh_supersede scope=Home reason=$reason active=load")
                    loadJob?.cancel()
                    agentDirectMessageStatusJob?.cancel()
                    agentDirectMessageStatusJob = null
                } else if (coalesceIntoInFlightHomeLoad("visible_dirty_reconcile")) {
                    cancelFollowedThreadUnreadRefresh()
                    reduceState(
                        current.copy(
                            homeRealtimeDirty = false
                        )
                    )
                    flushPendingMachineNotificationsIfVisible()
                    return
                }
                val nextSwitch = current.serverSwitchState.refresh()
                cancelFollowedThreadUnreadRefresh()
                reduceState(
                    current.copy(
                        homeRealtimeDirty = false,
                        serverSwitchState = nextSwitch
                    )
                )
                load(
                    nextSwitch,
                    showRefreshAffordance = false,
                )
                return
            }
            val nextContent =
                currentContent?.let { content ->
                    content.copy(snapshot = content.baseSnapshot.preserveStableRowsFrom(content.snapshot))
                } ?: current.content
            reduceState(
                current.copy(
                    homeRealtimeDirty = false,
                    content = nextContent
                )
            )
            followedThreadUnreadRefresh.flushIfPending()
            flushPendingMachineNotificationsIfVisible()
            return
        }
        followedThreadUnreadRefresh.flushIfPending()
        flushPendingMachineNotificationsIfVisible()
    }

    private fun markHomeRealtimeDirty(serverId: ServerId, reason: String) {
        val current = _state.value
        if (current.homeRealtimeDirty) return
        diagnosticsLogger("home_realtime_dirty serverId=${serverId.value} reason=$reason")
        reduceState(current.copy(homeRealtimeDirty = true))
    }

    private fun applyRealtimeHomeEventLocally(serverId: ServerId, event: RealtimeEvent): Boolean {
        val current = _state.value
        val content = current.content as? SharedHomeContentState.Content ?: return false
        if (content.baseSnapshot.server.id != serverId) return false
        if (event is ThreadUpdated) return applyThreadUpdatedLocally(event)
        // `slock #16493`: replies in a Lounge thread (or an unplaced public channel thread while
        // Lounges are enabled) own their live unread from `message:new` because non-members are not
        // in the Lounge room while it is closed and never receive `thread:updated`.
        if (event is MessageNew && applyLoungeThreadReplyLocally(serverId, event.message)) {
            markRealtimeUnreadDirtyForInflightLoads()
            return true
        }
        val startedAt = kotlin.time.TimeSource.Monotonic.markNow()
        val messagePatch =
            when (event) {
                is MessageNew -> HomeRealtimeMessagePatch(messages = listOf(event.message), incrementUnread = true)
                is MessageUpdated -> HomeRealtimeMessagePatch(messages = listOf(event.message), incrementUnread = false)
                is SyncResumeResponse -> HomeRealtimeMessagePatch(messages = event.messages, incrementUnread = true)
                else -> null
            } ?: return false
        val updatedPatch =
            (event as? SyncResumeResponse)
                ?.updated
                ?.takeIf { it.isNotEmpty() }
                ?.let { HomeRealtimeMessagePatch(messages = it, incrementUnread = false) }
        val activeConversationId = current.seenSelectedConversationId()
        val nextSnapshot =
            content.snapshot
                .withRealtimeMessages(patch = messagePatch, activeConversationId = activeConversationId)
                .let { patched ->
                    if (updatedPatch != null) {
                        patched.withRealtimeMessages(patch = updatedPatch, activeConversationId = activeConversationId)
                    } else {
                        patched
                    }
                }
        if (nextSnapshot === content.snapshot || nextSnapshot == content.snapshot) {
            diagnosticsLogger(
                "store_merge_skip domain=home source=store_realtime reason=unchanged " +
                    "event=${event.toSharedHomeRealtimeEventDiagnosticsLabel()} durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
            return false
        }
        val nextBaseSnapshot =
            content.baseSnapshot
                .withRealtimeMessages(patch = messagePatch, activeConversationId = activeConversationId)
                .let { patched ->
                    if (updatedPatch != null) {
                        patched.withRealtimeMessages(patch = updatedPatch, activeConversationId = activeConversationId)
                    } else {
                        patched
                    }
                }
        recordRealtimeRowGuards(nextBaseSnapshot.server.id, nextBaseSnapshot.rowsWithNewerMessageThan(content.baseSnapshot))
        val nextContent =
            content.copy(
                snapshot = nextSnapshot,
                baseSnapshot = nextBaseSnapshot
            )
        val nextBadge = snapshotToBadgeCount(
            snapshot = nextBaseSnapshot,
            selectedServerId = nextBaseSnapshot.server.id,
            isStale = false
        )
        beforeRealtimeHomeStateCommit()
        val changed =
            reduceState(
                current.copy(
                    content = nextContent,
                    serverUnreadCounts = nextBaseSnapshot.serverUnreadCounts,
                    appBadgeCount = nextBadge
                )
            )
        if (changed && messagePatch.incrementUnread && nextBaseSnapshot.unreadTotal != content.baseSnapshot.unreadTotal) {
            markRealtimeUnreadDirtyForInflightLoads()
        }
        diagnosticsLogger(
            "store_merge domain=home source=store_realtime serverId=${serverId.value} " +
                "event=${event.toSharedHomeRealtimeEventDiagnosticsLabel()} messages=${messagePatch.messages.size} " +
                "incrementUnread=${messagePatch.incrementUnread} changed=$changed " +
                "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
        )
        return changed
    }

    /** `slock #16493` (`loungeThreadReply.ts::applyLoungeThreadReply`); caller holds [readProjectionOwnerLock]. */
    private fun applyLoungeThreadReplyLocally(serverId: ServerId, message: Message): Boolean {
        val current = _state.value
        val content = current.content as? SharedHomeContentState.Content ?: return false
        val (openConversationIds, openParentMessageId) = current.seenOpenConversations()
        val memberId = content.baseSnapshot.currentMember.id
        val decision =
            content.baseSnapshot.decideLoungeThreadReplyMessage(
                message = message,
                openConversationIds = openConversationIds,
                openParentMessageId = openParentMessageId,
                loungeFeatureEnabled = isAgentLoungeEnabled(serverId),
                acceptedMaxReadSeq = { threadId -> acceptedThreadMaxReadSeq(serverId, memberId, threadId) },
                pendingReadSeq = { threadId -> pendingThreadReadSeq(serverId, memberId, threadId) },
            )
        return when (decision) {
            HomeThreadReplyDecision.Ignore -> false
            HomeThreadReplyDecision.Refresh -> {
                val threadId = (message.channelId ?: ChannelId(message.threadId.value)).value
                diagnosticsLogger("home_lounge_thread_refresh_request threadId=$threadId")
                followedRefreshTriggeredByNotListed.value = true
                followedThreadUnreadRefresh.request()
                false
            }
            HomeThreadReplyDecision.Bump -> applyHomeSnapshotLocally { it.withLoungeThreadReplyMessage(message) }
            HomeThreadReplyDecision.MentionOnly -> false
        }
    }

    /** Web `socketBridge.ts` `threadUpdated` for the sidebar mark; caller holds [readProjectionOwnerLock]. */
    private fun applyThreadUpdatedLocally(event: ThreadUpdated): Boolean {
        val current = _state.value
        val content = current.content as? SharedHomeContentState.Content ?: return false
        val (openConversationIds, openParentMessageId) = current.seenOpenConversations()
        val serverId = content.baseSnapshot.server.id
        val memberId = content.baseSnapshot.currentMember.id
        val threadId = event.threadChannelId.value
        val decision =
            content.baseSnapshot.decideThreadReply(
                event = event,
                openConversationIds = openConversationIds,
                openParentMessageId = openParentMessageId,
                acceptedMaxReadSeq = { id -> acceptedThreadMaxReadSeq(serverId, memberId, id) },
                pendingReadSeq = { id -> pendingThreadReadSeq(serverId, memberId, id) },
            )
        if (threadId !in content.baseSnapshot.followedThreadUnread) {
            val parentChannelId =
                event.parentChannelId?.value?.trim()?.takeIf(String::isNotEmpty)
                    ?: resolveThreadParentChannelId(content.baseSnapshot, serverId, threadId)
            val parentChannelType =
                event.parentChannelType?.trim()?.takeIf(String::isNotEmpty)
                    ?: resolveParentChannelType(content.baseSnapshot, parentChannelId)
            val parentMessage =
                parentChannelId?.let { chId ->
                    resolveParentMessageForThread(serverId, chId, event.parentMessageId.value)
                }
            val missDecision =
                followedNotListedCoordinator.onUnlistedThreadReply(
                    miss =
                        FollowedThreadMiss(
                            parentMessageId = event.parentMessageId.value,
                            threadChannelId = threadId,
                            parentChannelId = parentChannelId,
                            parentChannelType = parentChannelType,
                            replyChannelType = event.latestReplyChannelType,
                            latestReply = event.latestReply?.toFollowedThreadReplyMessage(event),
                            isUnreadForViewer = decision == HomeThreadReplyDecision.Refresh,
                        ),
                    viewerId = memberId.value,
                    currentlyListed = false,
                    parentMessage = parentMessage,
                )
            if (missDecision == FollowedMissDecision.Reload || missDecision == FollowedMissDecision.Ask) {
                diagnosticsLogger(
                    "home_followed_thread_refresh_request threadId=$threadId decision=${missDecision.wireValue}"
                )
            }
            return false
        }
        return when (decision) {
            HomeThreadReplyDecision.Ignore -> false
            HomeThreadReplyDecision.Refresh -> {
                diagnosticsLogger("home_followed_thread_refresh_request threadId=$threadId")
                followedRefreshTriggeredByNotListed.value = true
                followedThreadUnreadRefresh.request()
                false
            }
            HomeThreadReplyDecision.MentionOnly -> applyHomeSnapshotLocally { it.withFollowedThreadMentionOnly(event) }
            HomeThreadReplyDecision.Bump ->
                applyHomeSnapshotLocally { it.withFollowedThreadReply(event) }.also { changed ->
                    if (changed) markRealtimeUnreadDirtyForInflightLoads()
                }
        }
    }

    private fun resolveParentChannelType(snapshot: HomeSnapshot, parentChannelId: String?): String? {
        val cleanId = parentChannelId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        snapshot.channels.firstOrNull { it.channelId.value == cleanId }?.let { row ->
            return row.channelType?.trim()?.takeIf(String::isNotEmpty)
                ?: if (row.kind == ConversationKind.Joint) "joint" else "channel"
        }
        snapshot.directMessages.firstOrNull { it.channelId.value == cleanId }?.let { row ->
            return row.channelType?.trim()?.takeIf(String::isNotEmpty) ?: "dm"
        }
        return null
    }

    private fun acceptedThreadMaxReadSeq(serverId: ServerId, memberId: MemberId, threadId: String): Long? {
        val checkpoint =
            perReceiverStateVersionStore.readReadStateCheckpoint(
                serverId = serverId,
                memberId = memberId,
                scopeId = ChannelId(threadId),
            )
        return checkpoint.maxReadSeq.takeIf { checkpoint.version > 0L }
    }

    private fun pendingThreadReadSeq(serverId: ServerId, memberId: MemberId, threadId: String): Long? {
        val owner = readReceiptOwnerFactory?.invoke(serverId.value, memberId.value) ?: return null
        val coordinator = readReceiptCoordinator ?: return null
        val channelId = ChannelId(threadId)
        val pending = coordinator.pendingReadSeqs(owner)[channelId]
        val acknowledged = coordinator.acknowledgedReadSeqs(owner)[channelId]
        return listOfNotNull(pending, acknowledged).maxOrNull()
    }

    /** The selected conversation while it is seen ([selectedConversationSeen]); null otherwise. */
    private fun SharedHomeState.seenSelectedConversationId(): String? =
        selectedConversationId?.takeIf { selectedConversationSeen() }

    /** Open conversations currently seen on screen: main detail plus any visible side thread. */
    private fun SharedHomeState.seenOpenConversations(): Pair<Set<String>, String?> {
        if (!selectedConversationSeen()) return emptySet<String>() to null
        val main = selectedConversationId?.trim()?.takeIf(String::isNotEmpty)
        val side = openSideThread()
        val ids =
            buildSet {
                if (main != null) add(main)
                if (side != null) addAll(side.conversationIds)
            }
        return ids to side?.parentMessageId
    }

    /** One `channels/unread?summary=1` read that replaces only the followed-thread mark. */
    private suspend fun refreshFollowedThreadUnread(coalesced: Int = 1) {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val serverId = content.baseSnapshot.server.id
        val accountId = content.baseSnapshot.currentMember.id
        val pendingReadOwner = readReceiptOwnerFactory?.invoke(serverId.value, accountId.value)
        val pendingReadsAtRequest =
            pendingReadOwner?.let { owner -> readReceiptCoordinator?.pendingReadSeqs(owner) }.orEmpty()
        val triggeredByNotListed = followedRefreshTriggeredByNotListed.getAndSet(false)
        val result =
            try {
                withInboxFetchReason(
                    reason = if (triggeredByNotListed) InboxFetchReason.RealtimeFallback else InboxFetchReason.Manual,
                    trigger =
                        if (triggeredByNotListed) {
                            InboxRefreshTriggerCount(
                                trigger = InboxRefreshTrigger.FollowedNotListed,
                                coalesced = coalesced,
                            )
                        } else {
                            null
                        },
                ) {
                    dataSource.channelUnreadSummary(serverId, DataRequestPriority.Background)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                diagnosticsLogger(
                    "home_followed_thread_refresh result=exception errorType=${throwable.safeHomeStoreDiagnosticsType()}"
                )
                return
            }
        val summary = (result as? DataResult.Content)?.data
        // Task #164: a remembered summary may predate the reply that asked for this read, and an
        // overload has none: both leave the marks as they are and raise the stale flag.
        if (summary?.stale == true || result.isRwOverloadedOrRateLimitedError) {
            diagnosticsLogger("home_followed_thread_refresh result=stale")
            markHomeUnreadStale(retryAfterMillis = (result as? DataResult.Error)?.error?.staleRetryAfterMillis)
            return
        }
        if (summary == null) {
            diagnosticsLogger("home_followed_thread_refresh result=unavailable")
            return
        }
        pendingReadOwner?.let { owner ->
            val coordinator = readReceiptCoordinator ?: return@let
            summary.readFrontiers.forEach { (id, frontier) ->
                coordinator.noteReadFrontier(owner, ChannelId(id), frontier)
            }
        }
        val followedParentIds = mutableListOf<String>()
        val changed =
            synchronized(readProjectionOwnerLock) {
                val now = _state.value.content as? SharedHomeContentState.Content ?: return@synchronized false
                if (now.baseSnapshot.server.id != serverId || now.baseSnapshot.currentMember.id != accountId) {
                    return@synchronized false
                }
                val pendingOverlay =
                    pendingReadOwner?.let { owner ->
                        readReceiptCoordinator?.pendingReadOverlay(owner, pendingReadsAtRequest)
                    }.orEmpty()
                val acknowledgedSeqs =
                    pendingReadOwner?.let { owner ->
                        readReceiptCoordinator?.acknowledgedReadSeqs(owner)
                    }.orEmpty()
                val threads =
                    projectFollowedThreadUnread(
                        served = summary.followedThreadUnread,
                        servedLatestActivitySeqs = summary.latestActivitySeqs,
                        servedReadFrontiers = summary.readFrontiers,
                        servedMarkedUnreadIds = summary.markedUnreadIds,
                        pendingUnfollows = pendingThreadUnfollows.keys,
                        pendingReadSeqs = pendingOverlay,
                        acknowledgedReadSeqs = acknowledgedSeqs,
                        currentFollowedThreadUnread = now.baseSnapshot.followedThreadUnread,
                        currentLatestActivitySeqs = now.baseSnapshot.unreadLatestActivitySeqs,
                        acceptedCheckpoint = { threadId ->
                            perReceiverStateVersionStore.readReadStateCheckpoint(
                                serverId = serverId,
                                memberId = accountId,
                                scopeId = ChannelId(threadId),
                            )
                        },
                    )
                rememberThreadParentsFromSummary(summary.followedThreadUnread)
                followedNotListedCoordinator.noteFollowedUnreadLoaded(
                    followedThreadUnread = summary.followedThreadUnread,
                    stale = false,
                    locallyUnfollowedThreadIds = pendingThreadUnfollows.keys,
                )
                summary.followedThreadUnread.forEach { (threadId, row) ->
                    if (threadId !in pendingThreadUnfollows) {
                        followedParentIds += row.parentChannelId.value
                    }
                }
                applyHomeSnapshotLocally {
                    it.withFollowedThreadUnread(
                        threads = threads,
                        latestActivitySeqs = summary.latestActivitySeqs,
                        readFrontiers = summary.readFrontiers,
                    )
                }
            }
        if (followedParentIds.isNotEmpty()) {
            noteFollowedParentsForLoungeListing(serverId, followedParentIds, localFollow = false)
        }
        diagnosticsLogger(
            "home_followed_thread_refresh result=content threads=${summary.followedThreadUnread.size} changed=$changed"
        )
    }

    /** Resets per-server Agent Lounge listing sync state (`slock #16474` `startOver`). */
    private fun resetLoungeListingState() {
        synchronized(loungeDmListLock) {
            loungeDmListGeneration += 1L
            loungeDmListAskedFor.clear()
            loungeDmListRetried.clear()
            loungeDmListWaiting.clear()
            loungeDmListWaitingForEvent = false
            knownThreadParents.clear()
            pendingThreadUnfollowParents.clear()
            threadNotificationPrefsVersions.clear()
        }
        loungeDmListRefresh.cancel()
    }

    private fun rememberThreadParentsFromRealtime(event: RealtimeEvent, messages: List<Message>) {
        var any = false
        synchronized(loungeDmListLock) {
            messages.forEach { message ->
                val context = message.conversationContext
                if (context?.channelKind == ConversationKind.Thread) {
                    val threadId = (message.channelId ?: ChannelId(message.threadId.value)).value.trim()
                    val parentId = context.parentChannelId?.value?.trim()
                    if (threadId.isNotEmpty() && !parentId.isNullOrEmpty()) {
                        knownThreadParents[threadId] = parentId
                        any = true
                    }
                }
            }
            if (event is ThreadUpdated) {
                val threadId = event.threadChannelId.value.trim()
                val parentId = event.parentChannelId?.value?.trim()
                if (threadId.isNotEmpty() && !parentId.isNullOrEmpty()) {
                    knownThreadParents[threadId] = parentId
                    any = true
                }
            }
        }
        if (any) Unit
    }

    private fun rememberThreadParentsFromSummary(followed: Map<String, HomeFollowedThreadUnread>) {
        if (followed.isEmpty()) return
        synchronized(loungeDmListLock) {
            followed.forEach { (threadId, row) ->
                val cleanThread = threadId.trim()
                val cleanParent = row.parentChannelId.value.trim()
                if (cleanThread.isNotEmpty() && cleanParent.isNotEmpty()) {
                    knownThreadParents[cleanThread] = cleanParent
                }
            }
        }
    }

    private fun resolveThreadParentChannelId(
        snapshot: HomeSnapshot,
        serverId: ServerId,
        threadChannelId: String,
        explicitParentChannelId: String? = null,
    ): String? {
        explicitParentChannelId?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        snapshot.followedThreadUnread[threadChannelId]?.parentChannelId?.value?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        synchronized(loungeDmListLock) {
            knownThreadParents[threadChannelId]?.takeIf { it.isNotEmpty() }?.let { return it }
            pendingThreadUnfollowParents[threadChannelId]?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return resolveExternalThreadParentChannelId(serverId, threadChannelId)?.trim()?.takeIf { it.isNotEmpty() }?.also { resolved ->
            synchronized(loungeDmListLock) { knownThreadParents[threadChannelId] = resolved }
        }
    }

    /**
     * Resolves task-conversation indirection for Lounge listing (`slock #16474` `listingChannel`):
     * a thread inside a task's conversation counts for the task's channel on the server.
     */
    private fun resolveListingChannelId(snapshot: HomeSnapshot, serverId: ServerId, channelId: String): String {
        val clean = channelId.trim()
        if (clean.isEmpty()) return clean
        if (
            snapshot.channels.any { it.channelId.value == clean } ||
            snapshot.directMessages.any { it.channelId.value == clean } ||
            snapshot.isKnownAgentLounge(clean)
        ) {
            return clean
        }
        val alreadyAsked = synchronized(loungeDmListLock) { clean in loungeDmListAskedFor }
        if (alreadyAsked) return clean
        val externalParent =
            snapshot.followedThreadUnread[clean]?.parentChannelId?.value?.trim()?.takeIf { it.isNotEmpty() }
                ?: resolveExternalThreadParentChannelId(serverId, clean)?.trim()?.takeIf { it.isNotEmpty() }
        return externalParent ?: clean
    }

    /**
     * Coalesced `GET /channels/dm?include=lounges` request (`slock #16474` `requestDmList`).
     * Only schedules when [HomeSnapshot.agentLoungeListingCouldChange] is true.
     * - [forIds] != null: each unplaced id is asked once on this server (retried at most once on failure).
     * - [forIds] == null: follow/unfollow event that may change listing each time (retried once on failure).
     */
    private fun requestDmListForLoungeListing(forIds: Set<String>?, answeredByLoad: Boolean = false) {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val snapshot = content.baseSnapshot
        if (!snapshot.agentLoungeListingCouldChange(isAgentLoungeEnabled(snapshot.server.id))) return
        val shouldRequest =
            synchronized(loungeDmListLock) {
                if (forIds != null) {
                    val fresh =
                        forIds.filter { id ->
                            id.isNotBlank() &&
                                !snapshot.isAgentLoungePlaced(id) &&
                                id !in loungeDmListAskedFor
                        }
                    if (fresh.isEmpty()) {
                        false
                    } else if (answeredByLoad) {
                        // #proj-mobile:#506: the Home load that found these parents unplaced read
                        // `channels/dm?include=lounges` itself a moment ago; asking again at once
                        // returned the same list (two identical requests back to back on every open).
                        loungeDmListAskedFor.addAll(fresh)
                        diagnosticsLogger("home_lounge_dm_list_refresh result=skipped reason=answered_by_load ids=${fresh.size}")
                        false
                    } else {
                        loungeDmListAskedFor.addAll(fresh)
                        loungeDmListWaiting.addAll(fresh)
                        true
                    }
                } else {
                    loungeDmListWaitingForEvent = true
                    true
                }
            }
        if (shouldRequest) {
            loungeDmListRefresh.request()
        }
    }

    private suspend fun refreshDirectMessagesForLoungeListing() {
        val (askedGeneration, waitingIds, forEvent) =
            synchronized(loungeDmListLock) {
                val ids = loungeDmListWaiting.toList()
                loungeDmListWaiting.clear()
                val eventFlag = loungeDmListWaitingForEvent
                loungeDmListWaitingForEvent = false
                Triple(loungeDmListGeneration, ids, eventFlag)
            }
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val serverId = content.baseSnapshot.server.id
        val accountId = content.baseSnapshot.currentMember.id
        if (!content.baseSnapshot.agentLoungeListingCouldChange(isAgentLoungeEnabled(serverId))) return
        val dmRequestSeq = RaftAgentLounges.nextFollowSequence()
        val result =
            try {
                dataSource.directMessages(serverId, DataRequestPriority.Background)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                diagnosticsLogger(
                    "home_lounge_dm_list_refresh result=exception errorType=${throwable.safeHomeStoreDiagnosticsType()}"
                )
                DataResult.Error(ScreenError(code = "home_lounge_dm_list_exception", retryable = true))
            }
        val parsed =
            (result as? DataResult.Content)?.data?.let { body ->
                parseDirectMessagesForHomeRefresh(body, diagnosticsLogger)
            }
        val currentGeneration = synchronized(loungeDmListLock) { loungeDmListGeneration }
        val nowContent = _state.value.content as? SharedHomeContentState.Content
        if (
            currentGeneration != askedGeneration ||
            nowContent == null ||
            nowContent.baseSnapshot.server.id != serverId ||
            nowContent.baseSnapshot.currentMember.id != accountId
        ) {
            return
        }
        if (parsed == null) {
            diagnosticsLogger("home_lounge_dm_list_refresh result=failed forEvent=$forEvent ids=${waitingIds.size}")
            var retryEvent = false
            synchronized(loungeDmListLock) {
                if (loungeDmListGeneration != askedGeneration) return@synchronized
                waitingIds.forEach { id ->
                    if (id !in loungeDmListRetried) {
                        loungeDmListRetried += id
                        loungeDmListAskedFor -= id
                    }
                }
                if (forEvent && nowContent.baseSnapshot.agentLoungeListingCouldChange(isAgentLoungeEnabled(serverId))) {
                    retryEvent = true
                }
            }
            if (retryEvent) {
                loungeDmListRefresh.request()
            }
            return
        }
        RaftAgentLounges.bindAccount(accountId.value)
        RaftAgentLounges.reconcileDirectMessages(
            serverId = serverId.value,
            directMessages = parsed.directMessages,
            standaloneLounges = parsed.standaloneLounges,
            namesLounges = parsed.namesLounges,
            requestSeq = dmRequestSeq,
        )
        val changed =
            synchronized(readProjectionOwnerLock) {
                applyHomeSnapshotLocally(reconcileLounges = false) { snapshot ->
                    snapshot.withDirectMessagesRefreshedForLoungeListing(parsed, serverId.value, dmRequestSeq)
                }
            }
        diagnosticsLogger(
            "home_lounge_dm_list_refresh result=content dms=${parsed.directMessages.size} " +
                "standaloneLounges=${parsed.standaloneLounges.size} namesLounges=${parsed.namesLounges} changed=$changed"
        )
    }

    /**
     * Marks any known Lounge among [parentIds] as `listed = true` locally and asks the DM list once
     * for any unplaced parent (`slock #16474` `noteFollowedIn`).
     */
    private fun noteFollowedParentsForLoungeListing(
        serverId: ServerId,
        parentIds: Collection<String>,
        localFollow: Boolean,
        allowWhileLoading: Boolean = false,
        dmListAnsweredByLoad: Boolean = false,
    ) {
        if (parentIds.isEmpty()) return
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        if (content.baseSnapshot.server.id != serverId) return
        val snapshot = content.baseSnapshot
        val resolvedIds =
            parentIds
                .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                .map { resolveListingChannelId(snapshot, serverId, it) }
                .distinct()
        if (resolvedIds.isEmpty()) return
        val knownLoungeIds = resolvedIds.filter { snapshot.isKnownAgentLounge(it) }.toSet()
        if (knownLoungeIds.isNotEmpty()) {
            knownLoungeIds.forEach { loungeId ->
                RaftAgentLounges.markListed(serverId.value, loungeId, localFollow = localFollow)
            }
            synchronized(readProjectionOwnerLock) {
                applyHomeSnapshotLocally(reconcileLounges = false) { it.withLoungesMarkedListed(knownLoungeIds) }
            }
        }
        if (!localFollow && !allowWhileLoading && loadJob?.isActive == true) return
        val latestSnapshot = (_state.value.content as? SharedHomeContentState.Content)?.baseSnapshot ?: snapshot
        val unplaced = resolvedIds.filterTo(linkedSetOf()) { !latestSnapshot.isAgentLoungePlaced(it) }
        if (unplaced.isNotEmpty()) {
            requestDmListForLoungeListing(forIds = unplaced, answeredByLoad = dmListAnsweredByLoad)
        }
    }

    /** `slock #16474` `noteOwnMessage`: an own message follows its thread / Lounge. */
    private fun noteOwnMessageForLoungeListing(serverId: ServerId, message: Message) {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        if (content.baseSnapshot.server.id != serverId) return
        val snapshot = content.baseSnapshot
        val channelId = message.channelId?.value?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val context = message.conversationContext
        if (context?.channelKind == ConversationKind.Thread) {
            val parent =
                resolveThreadParentChannelId(
                    snapshot = snapshot,
                    serverId = serverId,
                    threadChannelId = channelId,
                    explicitParentChannelId = context.parentChannelId?.value,
                )
            if (parent != null) {
                noteFollowedParentsForLoungeListing(serverId, listOf(parent), localFollow = true)
            } else {
                requestDmListForLoungeListing(forIds = setOf(channelId))
            }
            return
        }
        if (
            snapshot.channels.any { it.channelId.value == channelId } ||
            snapshot.directMessages.any { it.channelId.value == channelId }
        ) {
            return
        }
        if (snapshot.isKnownAgentLounge(channelId)) {
            noteFollowedParentsForLoungeListing(serverId, listOf(channelId), localFollow = true)
            return
        }
        if (context?.channelKind == ConversationKind.Task) {
            val parent =
                resolveThreadParentChannelId(
                    snapshot = snapshot,
                    serverId = serverId,
                    threadChannelId = channelId,
                    explicitParentChannelId = context.parentChannelId?.value,
                )
            if (parent != null) {
                noteFollowedParentsForLoungeListing(serverId, listOf(parent), localFollow = true)
            } else {
                requestDmListForLoungeListing(forIds = setOf(channelId))
            }
            return
        }
        if (context == null || context.channelKind == ConversationKind.Channel) {
            noteFollowedParentsForLoungeListing(serverId, listOf(channelId), localFollow = true)
        }
    }

    private fun noteOwnSentConversationsForLoungeListing(
        serverId: ServerId,
        channelIds: Set<String>,
        loungeParentChannelId: String?,
    ) {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        if (content.baseSnapshot.server.id != serverId) return
        val snapshot = content.baseSnapshot
        val explicitParent = loungeParentChannelId?.trim()?.takeIf { it.isNotEmpty() }
        if (explicitParent != null) {
            noteFollowedParentsForLoungeListing(serverId, listOf(explicitParent), localFollow = true)
            return
        }
        val knownLounges = channelIds.filter { snapshot.isKnownAgentLounge(it) }
        if (knownLounges.isNotEmpty()) {
            noteFollowedParentsForLoungeListing(serverId, knownLounges, localFollow = true)
        }
    }

    /** `slock #16474` `noteThreadFollowed`: a local follow marks a known Lounge listed or asks the DM list. */
    private fun noteLoungeThreadFollowed(intent: SharedHomeIntent.NoteLoungeThreadFollowed) {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val serverId = ServerId(intent.serverId)
        if (content.baseSnapshot.server.id != serverId) return
        val snapshot = content.baseSnapshot
        val threadId = intent.threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
        if (threadId != null) {
            followedNotListedCoordinator.noteLocalThreadFollow(threadId)
        }
        val parent =
            intent.parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
                ?: threadId?.let { resolveThreadParentChannelId(snapshot, serverId, it) }
        if (threadId != null && parent != null) {
            synchronized(loungeDmListLock) { knownThreadParents[threadId] = parent }
        }
        if (parent != null) {
            noteFollowedParentsForLoungeListing(serverId, listOf(parent), localFollow = true)
        } else {
            requestDmListForLoungeListing(forIds = null)
        }
    }

    private fun acceptThreadNotificationPrefsVersion(scopeId: String, incomingVersion: Long): Boolean {
        if (incomingVersion <= 0L) return true
        return synchronized(loungeDmListLock) {
            val previous = threadNotificationPrefsVersions[scopeId]
            if (previous != null && incomingVersion <= previous) {
                false
            } else {
                threadNotificationPrefsVersions[scopeId] = incomingVersion
                true
            }
        }
    }

    /**
     * `slock #16474` `noteThreadFollowFrame`: handles realtime `notification_prefs:updated`
     * with `type: "thread"` (cross-device or local follow/unfollow echo).
     * - Ignores non-thread scopes, other servers, and stale `prefsVersion`.
     * - Clears followed-thread unread immediately on unfollow (`muted` / `none`).
     * - Skips DM-list refresh for ordinary channels / DMs (0 reads).
     * - Requests coalesced DM-list refresh for a Lounge thread or an unplaced thread.
     */
    private fun applyNotificationLevelChanged(serverId: ServerId, event: NotificationLevelChanged) {
        if (!event.scope.equals("thread", ignoreCase = true)) return
        val content = _state.value.content as? SharedHomeContentState.Content ?: return
        val effectiveServerId = event.serverId
        if (content.baseSnapshot.server.id != effectiveServerId) return
        val scopeId = event.scopeId.trim().takeIf { it.isNotEmpty() }
        if (scopeId == null) {
            followedNotListedCoordinator.noteThreadFollowChanged(effectiveServerId.value, null)
            return
        }
        if (!acceptThreadNotificationPrefsVersion(scopeId, event.prefsVersion)) return
        followedNotListedCoordinator.noteThreadFollowChanged(effectiveServerId.value, scopeId)
        val unfollowed =
            event.level.equals("muted", ignoreCase = true) ||
                event.level.equals("none", ignoreCase = true)
        val snapshot = content.baseSnapshot
        val parent = resolveThreadParentChannelId(snapshot, effectiveServerId, scopeId)
        if (unfollowed) {
            synchronized(readProjectionOwnerLock) {
                applyHomeSnapshotLocally { it.withThreadUnfollowed(scopeId) }
            }
        }
        val effectiveParent = parent?.let { resolveListingChannelId(snapshot, effectiveServerId, it) }
        val isOrdinaryChannelOrDm =
            effectiveParent != null &&
                (
                    snapshot.channels.any { it.channelId.value == effectiveParent } ||
                        snapshot.directMessages.any { it.channelId.value == effectiveParent }
                    )
        if (isOrdinaryChannelOrDm) return
        diagnosticsLogger(
            "home_lounge_follow_frame scopeId=${scopeId.take(8)} level=${event.level} parent=${effectiveParent?.take(8) ?: "_"}"
        )
        requestDmListForLoungeListing(forIds = null)
    }

    private suspend fun applyRealtimeRefresh(event: RealtimeRefreshRequired) {
        when (event.scope) {
            RealtimeRefreshScope.Announcements -> {
                diagnosticsLogger("home_realtime_refresh_ignore scope=${event.scope} reason=${event.reason}")
            }
            RealtimeRefreshScope.Agents -> {
                diagnosticsLogger("home_realtime_refresh_lightweight scope=${event.scope} reason=${event.reason}")
                launchAgentDirectMessageStatusRefreshForCurrentSnapshot()
            }
            RealtimeRefreshScope.Machines -> {
                diagnosticsLogger("home_realtime_refresh_lightweight scope=${event.scope} reason=${event.reason}")
                // Off the live realtime apply path (see DirectMessageCreated in applyRealtimeEvent);
                // coalesced + jittered for broadcast storms (#triage:#909 / slock#19428).
                scheduleRealtimeMachineNotificationsRefresh(event.reason)
            }
            RealtimeRefreshScope.Home,
            RealtimeRefreshScope.ChannelMembers,
            RealtimeRefreshScope.ServerMembers,
            RealtimeRefreshScope.Settings,
            RealtimeRefreshScope.Reminders -> {
                launchCoalescedRealtimeHomeReload(event)
            }
        }
    }

    private fun launchCoalescedRealtimeHomeReload(event: RealtimeRefreshRequired) {
        val activeLoad = loadJob?.takeIf { it.isActive }
        if (activeLoad != null && event.supersedesInFlightLoad) {
            // Sync change: the active load may have been read before it; cancel it (its answer is
            // never published) and read again, as for DirectMessageCreated.
            diagnosticsLogger(
                "home_realtime_refresh_supersede scope=${event.scope} reason=${event.reason} active=load"
            )
            activeLoad.cancel()
            agentDirectMessageStatusJob?.cancel()
            agentDirectMessageStatusJob = null
        } else if (activeLoad != null) {
            diagnosticsLogger(
                "home_realtime_refresh_coalesce scope=${event.scope} reason=${event.reason} " +
                    "active=load"
            )
            return
        }
        diagnosticsLogger("home_realtime_refresh scope=${event.scope} reason=${event.reason}")
        val nextSwitch = _state.value.serverSwitchState.refresh()
        reduceState(_state.value.copy(serverSwitchState = nextSwitch))
        loadJobLaunchIntent = null
        loadJob =
            scope.launch {
                val previousReason = stateDiagnosticsReason
                stateDiagnosticsReason = "RealtimeRefresh"
                try {
                    load(
                        nextSwitch,
                        showRefreshAffordance = false
                    )
                } finally {
                    stateDiagnosticsReason = previousReason
                }
            }
    }

    private fun recordRealtimeRowGuards(serverId: ServerId, advanced: Map<String, Long>) {
        if (advanced.isEmpty()) return
        val now = kotlin.time.TimeSource.Monotonic.markNow()
        synchronized(realtimeRowGuardLock) {
            advanced.forEach { (key, seq) -> realtimeRowGuards[key] = HomeRealtimeRowGuard(serverId, seq, now) }
        }
    }

    /**
     * The guarded row keys for a fetch of [serverId] that answered [fetchedSeqs]; drops guards the
     * fetch reached, guards past [HOME_REPLICA_LAG_GUARD] and guards of another server.
     */
    private fun settleRealtimeRowGuards(serverId: ServerId, fetchedSeqs: Map<String, Long>): Set<String> =
        synchronized(realtimeRowGuardLock) {
            if (realtimeRowGuards.isEmpty()) return@synchronized emptySet()
            val guarded = realtimeRowGuards.filter { (key, guard) -> guard.guards(serverId, key, fetchedSeqs) }.keys.toSet()
            realtimeRowGuards.keys.retainAll(guarded)
            guarded
        }

    private fun beginRealtimeUnreadWatch(): Long =
        synchronized(realtimeUnreadDirtyLock) {
            val token = ++nextHomeLoadToken
            realtimeUnreadDirtyByLoad[token] = false
            token
        }

    private fun markRealtimeUnreadDirtyForInflightLoads() {
        synchronized(realtimeUnreadDirtyLock) {
            realtimeUnreadDirtyByLoad.keys.toList().forEach { token -> realtimeUnreadDirtyByLoad[token] = true }
        }
    }

    private fun isRealtimeUnreadDirty(token: Long): Boolean =
        synchronized(realtimeUnreadDirtyLock) { realtimeUnreadDirtyByLoad[token] == true }

    private fun endRealtimeUnreadWatch(token: Long): Boolean =
        synchronized(realtimeUnreadDirtyLock) { realtimeUnreadDirtyByLoad.remove(token) == true }

    /** Drop dirty marks of loads a session reset or server switch has orphaned. */
    private fun clearRealtimeUnreadWatches() {
        synchronized(realtimeUnreadDirtyLock) { realtimeUnreadDirtyByLoad.clear() }
    }

    /** Task #164: a read outside the Home load found the unread stale; the next fresh load clears it. */
    private fun markHomeUnreadStale(retryAfterMillis: Long? = null) {
        val current = _state.value
        if (!current.unreadStale) reduceState(current.copy(unreadStale = true))
        unreadStaleRecovery.schedule(retryAfterMillis = retryAfterMillis) { recoverStaleHomeUnread() }
    }

    /**
     * Task #164: while Home's unread is stale, one background recovery load is armed (backoff, see
     * [RaftStaleReadRecovery]); a load that reached fresh unread reads disarms it. A failed load
     * (channels / DMs) changes nothing.
     */
    private fun settleUnreadStaleRecovery(dataResult: DataResult<HomeSnapshot>, retryAfterMillis: Long?) {
        when {
            _state.value.unreadStale ->
                unreadStaleRecovery.schedule(retryAfterMillis) { recoverStaleHomeUnread() }
            dataResult is DataResult.Content -> unreadStaleRecovery.reset()
        }
    }

    /**
     * The recovery read: one Home load at background priority. Skipped while Home is hidden (made
     * visible, it reads at once) and while a load is in flight (its answer settles recovery). Returns
     * whether it started a load.
     */
    private fun recoverStaleHomeUnread(): Boolean {
        if (!_state.value.unreadStale) return false
        val skipReason =
            when {
                !homeSurfaceVisible -> "surface_hidden"
                loadJob?.isActive == true -> "load_in_flight"
                _state.value.content !is SharedHomeContentState.Content -> "no_content"
                else -> null
            }
        if (skipReason != null) {
            diagnosticsLogger("home_unread_stale_recovery_skip reason=$skipReason")
            // A load in flight settles recovery itself; otherwise nothing started.
            return skipReason == "load_in_flight"
        }
        diagnosticsLogger("home_unread_stale_recovery_load")
        val nextSwitch = _state.value.serverSwitchState.refresh()
        reduceState(_state.value.copy(serverSwitchState = nextSwitch))
        loadJobLaunchIntent = null
        loadJob =
            scope.launch {
                val previousReason = stateDiagnosticsReason
                stateDiagnosticsReason = "UnreadStaleRecovery"
                try {
                    load(nextSwitch, showRefreshAffordance = false, priority = DataRequestPriority.Background)
                } finally {
                    stateDiagnosticsReason = previousReason
                }
            }
        return true
    }

    private fun scheduleRealtimeUnreadReconcileLoad(
        round: Int,
        sessionGeneration: Long,
        accountId: String,
        serverId: String?,
    ) {
        if (round > MAX_REALTIME_UNREAD_RECONCILE_ROUNDS) {
            // The local counts stay as they are; the next ordinary load or foreground refresh reconciles.
            diagnosticsLogger("home_unread_reconcile_cap rounds=$MAX_REALTIME_UNREAD_RECONCILE_ROUNDS")
            return
        }
        val finishing = loadJob
        scope.launch {
            finishing?.join()
            // Re-check after the wait: a reset, account change or server switch meanwhile owns Home now,
            // and the message that marked the load belonged to the old session/server.
            val session = authStore.readSession()
            val content = _state.value.content as? SharedHomeContentState.Content
            val skipReason =
                when {
                    sessionGeneration != homeSessionGeneration.value -> "session_generation_changed"
                    session == null || session.user.id != accountId -> "account_changed"
                    serverId == null || session.currentServerId != serverId -> "server_changed"
                    content == null || content.snapshot.server.id.value != serverId -> "content_changed"
                    // A load already in flight was sent after the message too; it will replace the counts.
                    loadJob?.isActive == true -> "load_in_flight"
                    else -> null
                }
            if (skipReason != null) {
                diagnosticsLogger("home_unread_reconcile_skip round=$round reason=$skipReason")
                return@launch
            }
            diagnosticsLogger("home_unread_reconcile_load round=$round")
            val nextSwitch = _state.value.serverSwitchState.refresh()
            reduceState(_state.value.copy(serverSwitchState = nextSwitch))
            loadJobLaunchIntent = null
            loadJob =
                scope.launch {
                    val previousReason = stateDiagnosticsReason
                    stateDiagnosticsReason = "RealtimeUnreadReconcile"
                    try {
                        load(nextSwitch, showRefreshAffordance = false, realtimeUnreadRound = round)
                    } finally {
                        stateDiagnosticsReason = previousReason
                    }
                }
        }
    }

    private fun HomeServerDrawerState.withServerContent(
        content: SharedHomeContentState.Content,
        status: HomeServerDrawerLoadStatus
    ): HomeServerDrawerState {
        val serverId = content.snapshot.server.id
        val section = sections[serverId] ?: HomeServerDrawerSectionState(server = content.snapshot.server)
        return copy(
            sections =
                sections +
                    (serverId to
                        section.copy(
                            content = content,
                            normalizedContent =
                                homeServerDrawerNormalizedContentForSnapshot(
                                    previousSnapshot =
                                        section.content?.snapshot
                                            ?.takeIf { section.normalizedContent !== HomeServerDrawerNormalizedContent.Empty },
                                    nextSnapshot = content.snapshot,
                                    previousContent = section.normalizedContent
                                ),
                            status = status,
                            errorCode = null
                        ))
        )
    }

    private fun openedServerDrawerState(session: StoredAuthSession?): HomeServerDrawerState {
        val previous = _state.value.serverDrawer
        if (session == null) {
            pruneServerDrawerRuntimeState(emptySet())
            return previous.copy(expanded = true, sections = emptyMap(), expandedServerIds = emptySet())
        }
        val currentContent = _state.value.content as? SharedHomeContentState.Content
        val serverSummaries = session.servers.map { it.toServerSummary() }
        val availableServerIds = serverSummaries.mapTo(linkedSetOf()) { it.id }
        pruneServerDrawerRuntimeState(availableServerIds)
        val selectedServerId =
            currentContent?.snapshot?.server?.id
                ?: session.currentServerId?.let(::ServerId)
        val expandedServerIds =
            selectedServerId
                ?.takeIf { it in availableServerIds }
                ?.let(::setOf)
                ?: emptySet()
        val sections =
            serverSummaries.associate { server ->
                val cached =
                    currentContent?.takeIf { it.snapshot.server.id == server.id }
                        ?: contentByServer[server.id]
                val status =
                    when {
                        cached == null -> HomeServerDrawerLoadStatus.Unloaded
                        cached.snapshot.server.id == currentContent?.snapshot?.server?.id && cached.contentRefreshing ->
                            HomeServerDrawerLoadStatus.Refreshing
                        cached.snapshot.server.id == currentContent?.snapshot?.server?.id ->
                            HomeServerDrawerLoadStatus.Loaded
                        else -> HomeServerDrawerLoadStatus.Cached
                    }
                server.id to
                    HomeServerDrawerSectionState(
                        server = server,
                        content = cached,
                        normalizedContent =
                            previous.sections[server.id]?.normalizedContent
                                ?: cached?.takeIf { server.id == selectedServerId }
                                    ?.snapshot?.toHomeServerDrawerNormalizedContent()
                                ?: HomeServerDrawerNormalizedContent.Empty,
                        status = status,
                        requestGeneration = previous.sections[server.id]?.requestGeneration ?: 0L
                    )
            }
        return previous.copy(
            expanded = true,
            expandedServerIds = expandedServerIds,
            sections = sections
        )
    }

    private fun pruneServerDrawerRuntimeState(availableServerIds: Set<ServerId>) {
        serverDrawerLoadJobs.keys
            .filterNot { it in availableServerIds }
            .forEach { serverId -> serverDrawerLoadJobs.remove(serverId)?.cancel() }
        serverDrawerRequestGenerations.keys.removeAll { it !in availableServerIds }
        contentByServer.keys.removeAll { it !in availableServerIds }
        sidebarOrderByServer.keys.removeAll { it !in availableServerIds }
    }

    private fun HomeServerDrawerState.withSessionServers(session: StoredAuthSession): HomeServerDrawerState {
        val serverSummaries = session.servers.map { it.toServerSummary() }
        val availableServerIds = serverSummaries.mapTo(linkedSetOf()) { it.id }
        pruneServerDrawerRuntimeState(availableServerIds)
        return copy(
            expandedServerIds =
                (
                    expandedServerIds.firstOrNull { it in availableServerIds }
                        ?: session.currentServerId?.let(::ServerId)?.takeIf { it in availableServerIds }
                )
                    ?.let(::setOf)
                    ?: emptySet(),
            sections =
                serverSummaries.associate { server ->
                    val existing = sections[server.id]
                    val cached = existing?.content ?: contentByServer[server.id]
                    server.id to
                        if (existing != null) {
                            existing.copy(
                                server = server,
                                content = cached,
                                normalizedContent =
                                    cached?.snapshot?.let { snapshot ->
                                        homeServerDrawerNormalizedContentForSnapshot(
                                            previousSnapshot =
                                                existing.content?.snapshot
                                                    ?.takeIf {
                                                        existing.normalizedContent !== HomeServerDrawerNormalizedContent.Empty
                                                    },
                                            nextSnapshot = snapshot,
                                            previousContent = existing.normalizedContent
                                        )
                                    } ?: HomeServerDrawerNormalizedContent.Empty
                            )
                        } else {
                            HomeServerDrawerSectionState(
                                server = server,
                                content = cached,
                                normalizedContent =
                                    cached?.snapshot?.toHomeServerDrawerNormalizedContent()
                                        ?: HomeServerDrawerNormalizedContent.Empty,
                                status =
                                    if (cached == null) {
                                        HomeServerDrawerLoadStatus.Unloaded
                                    } else {
                                        HomeServerDrawerLoadStatus.Cached
                                    }
                            )
                        }
                }
        )
    }

    private fun toggleServerDrawerSection(serverId: ServerId) {
        val drawer = _state.value.serverDrawer
        if (!drawer.expanded || serverId !in drawer.sections) return
        if (serverId in drawer.expandedServerIds) {
            reduceState(
                _state.value.copy(
                    serverDrawer = drawer.copy(expandedServerIds = drawer.expandedServerIds - serverId)
                )
            )
            return
        }
        reduceState(
            _state.value.copy(
                serverDrawer = drawer.copy(expandedServerIds = setOf(serverId))
            )
        )
        val section = _state.value.serverDrawer.sections[serverId] ?: return
        val currentServerId =
            (_state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id
        if (section.content == null || serverId != currentServerId) {
            launchServerDrawerSectionLoad(serverId, force = false)
        }
    }

    /**
     * A foreground server selection owns fresher publication authority than any drawer preload
     * that started for the same server. Rotate the drawer generation before foreground loading so
     * even a non-cooperative older request can finish without overwriting [contentByServer] or the
     * conversation projection. The detached request is intentionally allowed to complete; every
     * terminal drawer publication path is fenced by [isCurrentServerDrawerRequest].
     */
    private fun supersedeServerDrawerRequest(serverId: ServerId) {
        val sectionGeneration = _state.value.serverDrawer.sections[serverId]?.requestGeneration
        val currentGeneration = serverDrawerRequestGenerations[serverId] ?: sectionGeneration ?: return
        serverDrawerRequestGenerations[serverId] = currentGeneration + 1L
        serverDrawerLoadJobs.remove(serverId)
    }

    private fun launchServerDrawerSectionLoad(serverId: ServerId, force: Boolean) {
        val drawer = _state.value.serverDrawer
        val section = drawer.sections[serverId] ?: return
        if (!drawer.expanded || serverId !in drawer.expandedServerIds) return
        if (section.status == HomeServerDrawerLoadStatus.Unavailable) return
        if (!force && serverDrawerLoadJobs[serverId]?.isActive == true) return

        val generation = (serverDrawerRequestGenerations[serverId] ?: section.requestGeneration) + 1L
        serverDrawerRequestGenerations[serverId] = generation
        serverDrawerLoadJobs.remove(serverId)?.cancel()
        val cached = section.content ?: contentByServer[serverId]
        val loadingSection =
            section.copy(
                content = cached,
                normalizedContent =
                    if (cached == null) {
                        HomeServerDrawerNormalizedContent.Empty
                    } else {
                        homeServerDrawerNormalizedContentForSnapshot(
                            previousSnapshot =
                                section.content?.snapshot
                                    ?.takeIf { section.normalizedContent !== HomeServerDrawerNormalizedContent.Empty },
                            nextSnapshot = cached.snapshot,
                            previousContent = section.normalizedContent
                        )
                    },
                status =
                    if (cached == null) {
                        HomeServerDrawerLoadStatus.Loading
                    } else {
                        HomeServerDrawerLoadStatus.Refreshing
                    },
                requestGeneration = generation,
                errorCode = null
            )
        reduceState(
            _state.value.copy(
                serverDrawer =
                    drawer.copy(
                        sections = drawer.sections + (serverId to loadingSection)
                    )
            )
        )
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                loadServerDrawerSection(serverId, generation)
            }
        serverDrawerLoadJobs[serverId] = job
        job.start()
    }

    private suspend fun loadServerDrawerSection(serverId: ServerId, generation: Long) {
        val session = authStore.readSession()
        if (session == null || session.servers.none { it.id == serverId.value }) {
            completeServerDrawerSectionError(serverId, generation, "server_unavailable")
            return
        }
        val drawerSidebarFence = captureSidebarOrderFetchFence(serverId)
        val preLoadEntityToken = effectiveChannelEntityStore.beginRequest(serverId.value)
        val homeResult =
            try {
                dataSource.loadHome(
                    serverId = serverId,
                    priority = DataRequestPriority.Background,
                    forceNetwork = false
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                diagnosticsLogger(
                    "home_server_drawer_load_failed serverId=${serverId.value} " +
                        "generation=$generation errorType=${throwable.safeHomeStoreDiagnosticsType()}"
                )
                completeServerDrawerSectionError(serverId, generation, "home_network")
                return
            }
        when (homeResult) {
            is DataResult.Content -> {
                if (homeResult.data.server.id != serverId) {
                    completeServerDrawerSectionError(serverId, generation, "server_mismatch")
                    return
                }
                effectiveChannelEntityStore.ingestServerChannels(
                    token = preLoadEntityToken,
                    entities = homeResult.data.channels.mapNotNull { it.toCanonicalChannelEntity(serverId) },
                )
                val fetchedSidebarOrder = loadServerDrawerSidebarOrder(serverId)
                if (!isCurrentServerDrawerRequest(serverId, generation)) return
                val sidebarOrder =
                    if (canApplyFetchedSidebarOrder(drawerSidebarFence, serverId)) {
                        fetchedSidebarOrder
                    } else {
                        currentLocalSidebarOrderFor(serverId) ?: fetchedSidebarOrder
                    }
                noteReadFrontiers(homeResult.data)
                val loaded = homeResult.data.withPendingReads(emptyMap())
                val content =
                    createHomeContent(
                        snapshot =
                            if (sidebarOrder != null && loaded.sidebarOrder != sidebarOrder) {
                                loaded.copy(sidebarOrder = sidebarOrder)
                            } else {
                                loaded
                            },
                        session = session,
                        contentRefreshing = false,
                        previousContent = contentByServer[serverId],
                        fromFetch = true,
                    )
                publishServerDrawerContent(serverId, generation, content)
            }
            is DataResult.Empty -> completeServerDrawerSectionEmpty(serverId, generation)
            is DataResult.Error -> completeServerDrawerSectionError(serverId, generation, homeResult.error.code)
            is DataResult.NoPermission ->
                completeServerDrawerSectionUnavailable(serverId, generation, homeResult.blocker.code)
        }
    }

    private suspend fun loadServerDrawerSidebarOrder(
        serverId: ServerId
    ): SettingsServerSidebarOrderSnapshot? =
        try {
            when (val result = loadSidebarOrder(serverId)) {
                is DataResult.Content -> result.data
                is DataResult.Empty,
                is DataResult.Error,
                is DataResult.NoPermission -> sidebarOrderByServer[serverId]
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            diagnosticsLogger(
                "home_server_drawer_sidebar_order_failed serverId=${serverId.value} " +
                    "errorType=${throwable.safeHomeStoreDiagnosticsType()}"
            )
            sidebarOrderByServer[serverId]
        }

    private fun isCurrentServerDrawerRequest(serverId: ServerId, generation: Long): Boolean =
        serverDrawerRequestGenerations[serverId] == generation &&
            _state.value.serverDrawer.sections[serverId]?.requestGeneration == generation

    private suspend fun publishServerDrawerContent(
        serverId: ServerId,
        generation: Long,
        content: SharedHomeContentState.Content
    ) {
        if (!isCurrentServerDrawerRequest(serverId, generation)) return
        val latestSession = authStore.readSession()
        if (latestSession == null || latestSession.servers.none { it.id == serverId.value }) {
            removeUnavailableServerDrawerSection(serverId, generation)
            return
        }
        content.snapshot.sidebarOrder?.let { sidebarOrderByServer[serverId] = it }
        contentByServer[serverId] = content
        updateConversationIdentity(content.baseSnapshot)
        val drawer = _state.value.serverDrawer
        val section = drawer.sections[serverId] ?: return
        reduceState(
            _state.value.copy(
                serverDrawer =
                    drawer.copy(
                        sections =
                            drawer.sections +
                                (serverId to
                                    section.copy(
                                        content = content,
                                        normalizedContent = content.snapshot.toHomeServerDrawerNormalizedContent(),
                                        status = HomeServerDrawerLoadStatus.Loaded,
                                        errorCode = null
                                    ))
                    )
            )
        )
        serverDrawerLoadJobs.remove(serverId)
    }

    private fun removeUnavailableServerDrawerSection(serverId: ServerId, generation: Long) {
        if (!isCurrentServerDrawerRequest(serverId, generation)) return
        serverDrawerLoadJobs.remove(serverId)
        serverDrawerRequestGenerations.remove(serverId)
        contentByServer.remove(serverId)
        sidebarOrderByServer.remove(serverId)
        val drawer = _state.value.serverDrawer
        val remainingSections = drawer.sections - serverId
        val fallbackExpandedServerId =
            (_state.value.content as? SharedHomeContentState.Content)
                ?.snapshot
                ?.server
                ?.id
                ?.takeIf { it in remainingSections }
        reduceState(
            _state.value.copy(
                serverDrawer =
                    drawer.copy(
                        expandedServerIds =
                            if (serverId in drawer.expandedServerIds) {
                                fallbackExpandedServerId?.let(::setOf) ?: emptySet()
                            } else {
                                drawer.expandedServerIds - serverId
                            },
                        sections = remainingSections
                    )
            )
        )
    }

    private fun completeServerDrawerSectionEmpty(serverId: ServerId, generation: Long) {
        if (!isCurrentServerDrawerRequest(serverId, generation)) return
        val drawer = _state.value.serverDrawer
        val section = drawer.sections[serverId] ?: return
        reduceState(
            _state.value.copy(
                serverDrawer =
                    drawer.copy(
                        sections =
                            drawer.sections +
                                (serverId to
                                    section.copy(
                                        status =
                                            if (section.content == null) {
                                                HomeServerDrawerLoadStatus.Empty
                                            } else {
                                                HomeServerDrawerLoadStatus.Cached
                                            },
                                        errorCode = null
                                    ))
                    )
            )
        )
        serverDrawerLoadJobs.remove(serverId)
    }

    private fun completeServerDrawerSectionError(serverId: ServerId, generation: Long, code: String) {
        if (!isCurrentServerDrawerRequest(serverId, generation)) return
        val drawer = _state.value.serverDrawer
        val section = drawer.sections[serverId] ?: return
        reduceState(
            _state.value.copy(
                serverDrawer =
                    drawer.copy(
                        sections =
                            drawer.sections +
                                (serverId to
                                    section.copy(
                                        status =
                                            if (section.content == null) {
                                                HomeServerDrawerLoadStatus.ErrorEmpty
                                            } else {
                                                HomeServerDrawerLoadStatus.ErrorWithCache
                                            },
                                        errorCode = code
                                    ))
                    )
            )
        )
        serverDrawerLoadJobs.remove(serverId)
    }

    private fun completeServerDrawerSectionUnavailable(serverId: ServerId, generation: Long, code: String) {
        if (!isCurrentServerDrawerRequest(serverId, generation)) return
        val drawer = _state.value.serverDrawer
        val section = drawer.sections[serverId] ?: return
        reduceState(
            _state.value.copy(
                serverDrawer =
                    drawer.copy(
                        sections =
                            drawer.sections +
                                (serverId to
                                    section.copy(
                                        status = HomeServerDrawerLoadStatus.Unavailable,
                                        errorCode = code
                                    ))
                    )
            )
        )
        serverDrawerLoadJobs.remove(serverId)
    }

    private fun launchAgentDirectMessageStatusRefreshForCurrentSnapshot() {
        val currentContent = _state.value.content as? SharedHomeContentState.Content ?: return
        launchAgentDirectMessageStatusRefresh(
            request = _state.value.serverSwitchState,
            snapshot = currentContent.baseSnapshot
        )
    }

    /**
     * Loads Home for [request]. A load that ends (not cancelled) while it is still the latest
     * request and its switch is still pending didn't bring the target's Home — its result was
     * dropped (the session or auth authority moved, a stale publication) or it threw — so the
     * switch fails instead of waiting forever (artin 10-23).
     */
    private suspend fun alignNonSwitchLoadRequestToSession(
        request: HomeServerSwitchState,
    ): HomeServerSwitchState {
        val sessionServerId = authStore.readSession()?.currentServerId?.trim()?.takeIf { it.isNotBlank() }
            ?: return request
        val latest = _state.value.serverSwitchState
        // If another load/switch already advanced past this request before it ran, leave state alone.
        if (latest.requestGeneration != request.requestGeneration) return request
        val previousContentServerId = (_state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id?.value
        val switchMismatch = latest.selectedServerId != null && latest.selectedServerId != sessionServerId
        val contentMismatch = previousContentServerId != null && previousContentServerId != sessionServerId
        if (!switchMismatch && !contentMismatch) return request

        serverSwitchWatchdog?.cancel()
        serverSwitchWatchdog = null
        cancelFollowedThreadUnreadRefresh()
        followedNotListedCoordinator.reset()
        backgroundServerActivityUnreadRefresh.cancel()
        resetLoungeListingState()
        val aligned = latest.alignToAuthoritativeServer(sessionServerId)
        diagnosticsLogger(
            "home_server_switch_aligned_to_session from=${latest.selectedServerId ?: previousContentServerId ?: "_"} " +
                "to=$sessionServerId generation=${aligned.requestGeneration}"
        )
        reduceState(
            _state.value.copy(
                serverSwitcherExpanded = false,
                serverDrawer = _state.value.serverDrawer.copy(expanded = false, reorderMode = false),
                serverSwitchState = aligned,
                selectedConversationId = null,
                selectedTopAction = null,
                appBadgeCount = AppBadgeCount.DISABLED,
            )
        )
        return aligned
    }

    private suspend fun load(
        request: HomeServerSwitchState,
        showRefreshAffordance: Boolean,
        realtimeUnreadRound: Int = 0,
        priority: DataRequestPriority = DataRequestPriority.Visible,
        commitRequestedServerSelection: Boolean = false,
    ): Boolean {
        val sessionGeneration = homeSessionGeneration.value
        val effectiveRequest =
            if (commitRequestedServerSelection) {
                request
            } else {
                alignNonSwitchLoadRequestToSession(request)
            }
        val generation = effectiveRequest.requestGeneration
        synchronized(loadsInFlightLock) {
            loadsInFlightByGeneration[generation] = (loadsInFlightByGeneration[generation] ?: 0) + 1
        }
        var othersInFlight = false
        var succeeded = false
        try {
            succeeded =
                loadUnsettled(
                    request = effectiveRequest,
                    showRefreshAffordance = showRefreshAffordance,
                    realtimeUnreadRound = realtimeUnreadRound,
                    priority = priority,
                    commitRequestedServerSelection = commitRequestedServerSelection,
                )
        } finally {
            othersInFlight =
                synchronized(loadsInFlightLock) {
                    val left = (loadsInFlightByGeneration[generation] ?: 1) - 1
                    if (left <= 0) loadsInFlightByGeneration.remove(generation) else loadsInFlightByGeneration[generation] = left
                    left > 0
                }
        }
        if (sessionGeneration != homeSessionGeneration.value) return false
        // Another load of the same request (a foreground refresh beside the switch) may still bring it.
        if (othersInFlight) return succeeded
        val latest = _state.value.serverSwitchState
        if (latest.pendingServerId != null && latest.requestGeneration == generation) {
            failPendingServerSwitch(reason = "load_ended")
        }
        return succeeded
    }

    private fun startServerSwitchWatchdog(targetServerId: String?) {
        serverSwitchWatchdog?.cancel()
        serverSwitchWatchdog = null
        if (targetServerId == null) return
        serverSwitchWatchdog =
            scope.launch {
                delay(serverSwitchTimeoutMillis)
                if (_state.value.serverSwitchState.pendingServerId == targetServerId) {
                    failPendingServerSwitch(reason = "timeout")
                }
            }
    }

    /** The pending switch is over without its Home: stop the spinner, un-dim the list, count it. */
    private fun failPendingServerSwitch(reason: String) {
        val latest = _state.value.serverSwitchState
        val target = latest.pendingServerId ?: return
        diagnosticsLogger("home_server_switch_failed reason=$reason serverId=$target generation=${latest.requestGeneration}")
        serverSwitchWatchdog?.cancel()
        serverSwitchWatchdog = null
        val content = _state.value.content
        reduceState(
            _state.value.copy(
                serverSwitchState = latest.fail(),
                content =
                    when (content) {
                        is SharedHomeContentState.Content -> content.copy(contentRefreshing = false)
                        is SharedHomeContentState.Loading -> content.asRefreshFailed("home_network")
                        else -> content
                    }
            )
        )
    }

    private suspend fun loadUnsettled(
        request: HomeServerSwitchState,
        showRefreshAffordance: Boolean,
        realtimeUnreadRound: Int,
        priority: DataRequestPriority,
        commitRequestedServerSelection: Boolean,
    ): Boolean {
        val sessionGeneration = homeSessionGeneration.value
        diagnosticsLogger("home_ui_load_start refreshAffordance=$showRefreshAffordance")
        val previous = _state.value.content
        reduceState(
            _state.value.copy(
                content = previous.asRefreshing(showRefreshAffordance = showRefreshAffordance)
            )
        )
        try {
            val session = authStore.readSession()
            if (sessionGeneration != homeSessionGeneration.value) return false
            if (session == null) {
                diagnosticsLogger("home_ui_error source=shared_home_load code=unauthenticated mapped=home_error_panel")
                reduceState(
                    _state.value.copy(
                        content = SharedHomeContentState.Error("unauthenticated"),
                        // #81: clear badge on logout. The underlying
                        // SharedHomeSnapshot.unreadTotal is preserved for
                        // other surfaces (Home / Inbox), but the selected-
                        // server badge projection must not show a count after
                        // the user logs out.
                        appBadgeCount = AppBadgeCount.DISABLED
                    )
                )
                return false
            }
            reduceState(
                _state.value.copy(
                    content = previous.asRefreshing(session, showRefreshAffordance)
                )
            )

            // Only an explicit `SelectServer` intent owns mutating the shell's selected server.
            // Non-switch loads (`Start`, `Refresh`, `ForegroundRefresh`, realtime) must follow the
            // authoritative session selection rather than overwriting it with a stale prior switch
            // (#proj-mobile:#407: creating server B after an earlier switch to A reverted back to A).
            val requestedServerId = if (commitRequestedServerSelection) request.selectedServerId else null
            requestedServerId?.let { serverId ->
                val server = session.servers.firstOrNull { it.id == serverId }
                authStore.updateSelectedServer(serverId = serverId, serverSlug = server?.slug)
            }

            val activeSession = authStore.readSession() ?: session
            if (sessionGeneration != homeSessionGeneration.value) return false
            val activeServerId = requestedServerId ?: activeSession.currentServerId
            val switchingServers =
                activeServerId != null &&
                    activeServerId != (previous as? SharedHomeContentState.Content)?.snapshot?.server?.id?.value
            reconcileNotificationAuthority(activeSession, activeServerId)
            reduceState(
                _state.value.copy(
                    content =
                        if (switchingServers) {
                            activeServerId
                                ?.let(::ServerId)
                                ?.let { serverId ->
                                    contentByServer[serverId]?.copy(
                                        session = activeSession,
                                        contentRefreshing = showRefreshAffordance
                                    )
                                }
                                ?: SharedHomeContentState.Loading(activeSession)
                        } else {
                            _state.value.content.asRefreshing(activeSession, showRefreshAffordance)
                        }
                )
            )
            markCachedHomeNetworkRefreshStarted()
            if (sessionGeneration != homeSessionGeneration.value) return false
            val activeServer = activeServerId?.let(::ServerId)
            return loadHomeFromNetwork(
                request = request,
                activeSession = activeSession,
                activeServer = activeServer,
                priority = priority,
                forceNetwork = false,
                refreshNotificationsAfterLoad = true,
                sessionGeneration = sessionGeneration,
                realtimeUnreadRound = realtimeUnreadRound,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            if (sessionGeneration != homeSessionGeneration.value) return false
            diagnosticsLogger(
                "home_ui_exception source=shared_home_load errorType=${throwable.safeHomeStoreDiagnosticsType()} mapped=${_state.value.content.refreshFailureMapping()} code=home_network"
            )
            reduceState(_state.value.copy(content = _state.value.content.asRefreshFailed("home_network")))
            return false
        }
    }

    private fun markCachedHomeNetworkRefreshStarted() {
        val current = _state.value.content as? SharedHomeContentState.Content ?: return
        if (!current.needsNetworkRefresh) return
        reduceState(
            _state.value.copy(
                content = current.copy(needsNetworkRefresh = false)
            )
        )
    }

    private suspend fun loadHomeFromNetwork(
        request: HomeServerSwitchState,
        activeSession: StoredAuthSession,
        activeServer: ServerId?,
        priority: DataRequestPriority,
        forceNetwork: Boolean,
        refreshNotificationsAfterLoad: Boolean,
        sessionGeneration: Long,
        realtimeUnreadRound: Int = 0,
    ): Boolean {
        val realtimeUnreadToken = beginRealtimeUnreadWatch()
        try {
            return loadHomeFromNetworkWatched(
                request = request,
                activeSession = activeSession,
                activeServer = activeServer,
                priority = priority,
                forceNetwork = forceNetwork,
                refreshNotificationsAfterLoad = refreshNotificationsAfterLoad,
                sessionGeneration = sessionGeneration,
                realtimeUnreadToken = realtimeUnreadToken,
            )
        } finally {
            // A message counted at any point while this load was in flight, including after its response
            // was frozen against the live counts, needs a load sent after it.
            if (endRealtimeUnreadWatch(realtimeUnreadToken) && sessionGeneration == homeSessionGeneration.value) {
                scheduleRealtimeUnreadReconcileLoad(
                    round = realtimeUnreadRound + 1,
                    sessionGeneration = sessionGeneration,
                    accountId = activeSession.user.id,
                    serverId = activeServer?.value ?: activeSession.currentServerId,
                )
            }
        }
    }

    private suspend fun loadHomeFromNetworkWatched(
        request: HomeServerSwitchState,
        activeSession: StoredAuthSession,
        activeServer: ServerId?,
        priority: DataRequestPriority,
        forceNetwork: Boolean,
        refreshNotificationsAfterLoad: Boolean,
        sessionGeneration: Long,
        realtimeUnreadToken: Long,
    ): Boolean {
        val activityUnreadRequestOwner =
            activeServer?.let { server ->
                readReceiptOwnerFactory?.invoke(server.value, activeSession.user.id)
            }
        // task #322: fire the sidebar-order fetch concurrently with the home request so
        // the pinned section can land in the same frame as the channel list instead of
        // being appended after it. `applySidebarOrderLocally` merges it on arrival; the
        // bounded await below only waits a short cap before publishing channels alone.
        val sidebarFetchFence =
            captureSidebarOrderFetchFence(activeServer ?: activeSession.currentServerId?.let(::ServerId))
        val sidebarOrderDeferred =
            activeServer?.let { serverId ->
                scope.async {
                    runCatching { loadSidebarOrder(serverId) }.getOrNull()
                }
            }
        val pendingReadOwner =
            (activeServer?.value ?: activeSession.currentServerId)?.let { server ->
                readReceiptOwnerFactory?.invoke(server, activeSession.user.id)
            }
        val pendingReadsAtRequest =
            pendingReadOwner?.let { owner -> readReceiptCoordinator?.pendingReadSeqs(owner) }.orEmpty()
        val syncReadServer = activeServer?.value ?: activeSession.currentServerId
        val syncReadTicket = syncReadServer?.let { syncReloads?.beginListRead(it, RaftSyncListRead.Home) }
        val preLoadEntityToken = syncReadServer?.let { effectiveChannelEntityStore.beginRequest(it) }
        val dmListRequestSeq = RaftAgentLounges.nextFollowSequence()
        val dataResult =
            try {
                dataSource.loadHome(serverId = activeServer, priority = priority, forceNetwork = forceNetwork)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                if (syncReadServer != null && syncReadTicket != null) {
                    syncReloads?.endListRead(syncReadServer, RaftSyncListRead.Home, syncReadTicket, RaftSyncSnapshotRead.Failed)
                }
                throw throwable
            }
        if (syncReadServer != null && syncReadTicket != null) {
            syncReloads?.endListRead(syncReadServer, RaftSyncListRead.Home, syncReadTicket, dataResult.syncSnapshotRead())
        }
        if (sessionGeneration != homeSessionGeneration.value) {
            diagnosticsLogger("home_network_result_drop reason=session_generation_changed")
            return false
        }
        val latestSession = authStore.readSession()
        val expectedServerId = activeServer?.value ?: activeSession.currentServerId
        if (
            latestSession == null ||
                latestSession.user.id != activeSession.user.id ||
                latestSession.currentServerId != expectedServerId
        ) {
            diagnosticsLogger(
                "home_network_result_drop reason=auth_authority_changed " +
                    "expectedAccount=${activeSession.user.id} actualAccount=${latestSession?.user?.id ?: "_"} " +
                    "expectedServer=${expectedServerId ?: "_"} actualServer=${latestSession?.currentServerId ?: "_"}"
            )
            return false
        }
        if (dataResult is DataResult.Content && preLoadEntityToken != null && dataResult.data.server.id.value == preLoadEntityToken.serverId) {
            effectiveChannelEntityStore.ingestServerChannels(
                token = preLoadEntityToken,
                entities = dataResult.data.channels.mapNotNull { it.toCanonicalChannelEntity(dataResult.data.server.id) },
            )
        }
        val activeServerId = expectedServerId?.let(::ServerId)
        val candidatePrevious = _state.value.content as? SharedHomeContentState.Content
        val previousContent =
            candidatePrevious?.takeIf {
                it.snapshot.server.id == activeServerId &&
                    it.session.user.id == activeSession.user.id &&
                    it.snapshot.currentMember.id.value == activeSession.user.id
            } ?: activeServerId?.let { contentByServer[it] }?.takeIf {
                it.session.user.id == activeSession.user.id &&
                    it.snapshot.currentMember.id.value == activeSession.user.id
            }
        (dataResult as? DataResult.Content)?.data?.let(::noteReadFrontiers)
        val preparedHydrates =
            (dataResult as? DataResult.Content)?.data?.let { snapshot ->
                prepareReadStateV1Hydrates(snapshot)
            }
        val fetchedSnapshot = preparedHydrates?.snapshot
        // Task #164: unread the server served from its remembered body (`X-Raft-Stale`, at most
        // 5 minutes old) never replaces counts Home already shows live; it is treated like the
        // unavailable unread of task #831 (frozen to the prior counts). It does fill a Home that
        // has no live counts yet (the durable cache's last-known hints are older than it).
        val keepShownUnreadOverStale =
            fetchedSnapshot != null &&
                fetchedSnapshot.unreadStale &&
                fetchedSnapshot.unreadEnrichmentAvailable &&
                previousContent != null &&
                previousContent.showsLiveUnread()
        val rawSnapshot =
            if (keepShownUnreadOverStale) {
                diagnosticsLogger("home_unread_keep_shown reason=stale_read")
                fetchedSnapshot?.copy(unreadEnrichmentAvailable = false)
            } else {
                fetchedSnapshot
            }
        // task #831: when the unread enrichment was unavailable, atomically
        // freeze ALL unread-bearing fields (per-row channel/DM unread, aggregate
        // total/source, server counts) to the prior committed baseline. Fresh
        // channel/DM identity + content still apply, but the committed snapshot
        // (and therefore the realtime unread delta baseline) is never reset to a
        // fake zero — otherwise the next realtime message would rebuild from 0
        // and clobber the real count. Only a truly available response
        // (including a real 200-empty) advances unread.
        // A realtime message raised a local unread count after this request was sent: the response may
        // predate it, so keep every unread-bearing field at the live counts and let the reconcile load
        // scheduled when this load ends replace them.
        val realtimeUnreadDirty = isRealtimeUnreadDirty(realtimeUnreadToken)
        val unreadGuardedSnapshot =
            if (rawSnapshot != null && !rawSnapshot.unreadEnrichmentAvailable && previousContent != null) {
                rawSnapshot.frozenUnreadFrom(previousContent.baseSnapshot)
            } else if (rawSnapshot != null && realtimeUnreadDirty && previousContent != null) {
                diagnosticsLogger("home_unread_keep_local reason=realtime_during_load")
                rawSnapshot.frozenUnreadFrom(previousContent.baseSnapshot)
            } else {
                rawSnapshot
            }
        // The Home read model lags the primary: a row older than a realtime message already applied
        // keeps the newer local message (and its unread), per row by `lastMessageSeq`.
        val freshSnapshot =
            unreadGuardedSnapshot?.let { fetched ->
                val guardedRowKeys = settleRealtimeRowGuards(fetched.server.id, fetched.rowMessageSeqs())
                fetched.keepingNewerLocalMessagesFrom(previousContent?.baseSnapshot, guardedRowKeys).also { merged ->
                    if (merged !== fetched) {
                        diagnosticsLogger("home_rows_keep_local reason=fetch_older_than_realtime guarded=${guardedRowKeys.size}")
                    }
                }
            }?.withPendingReads(pendingReadsAtRequest)
                ?.let { snapshot ->
                    snapshot.withNewerLocalLoungeFollows(snapshot.server.id.value, dmListRequestSeq)
                }
        // task #322: the sidebar-order fetch runs concurrently with the home request.
        // Wait a short cap for it before building the published content so the pinned
        // section lands in the same frame as the channel list; on timeout the home
        // content publishes channels alone and the deferred result merges under
        // `sidebarOrderMutex` when it resolves (same result, no second request).
        val earlySidebarOrder =
            runCatching {
                sidebarOrderDeferred?.let { deferred ->
                    withTimeoutOrNull(SIDEBAR_ORDER_FIRST_PAINT_WAIT_MS) { deferred.await() }
                }
            }.getOrNull()
        val (freshSnapshotWithSidebar, sidebarOrderResolvedOrSuperseded) =
            resolveHomeLoadSnapshotSidebarOrder(
                freshSnapshot = freshSnapshot,
                activeServer = activeServer,
                earlySidebarOrder = earlySidebarOrder,
                fence = sidebarFetchFence,
                previousContent = previousContent,
            )
        // On timeout or a non-Content early result, still reuse the in-flight deferred so
        // the late-arriving order merges under sidebarOrderMutex — the same request's
        // result, no second fetch, and any sidebar-order write dispatched meanwhile stays
        // authoritative.
        if (
            sidebarOrderDeferred != null &&
                !sidebarFetchFence.startedDuringMutation &&
                earlySidebarOrder == null &&
                !sidebarOrderResolvedOrSuperseded
        ) {
            sidebarOrderDeferred.let { deferred ->
                scope.launch {
                    val lateResult = deferred.await()
                    if (lateResult is DataResult.Content && activeServer != null) {
                        sidebarOrderMutex.withLock {
                            val current =
                                _state.value.content as? SharedHomeContentState.Content ?: return@withLock
                            if (
                                current.snapshot.server.id == activeServer &&
                                    canApplyFetchedSidebarOrder(sidebarFetchFence, activeServer)
                            ) {
                                applySidebarOrderLocally(
                                    serverId = current.snapshot.server.id,
                                    next = lateResult.data
                                )
                            }
                        }
                    }
                }
            }
        }
        val isLifecycleRetired = dataResult is DataResult.Error && dataResult.error.isLifecycleRetired()
        // RFC v2 §1.2 long-offline full-resync access reconciliation: run ONLY on an authoritative
        // full server snapshot (DataResult.Content with matching session/server) BEFORE publishing
        // content so removed private channels and dependent replies are evicted prior to rendering.
        val reconcileCallback = onAuthoritativeHomeSnapshot
        if (dataResult is DataResult.Content && freshSnapshot != null && reconcileCallback != null) {
            runCatching {
                reconcileCallback(activeSession.user.id, freshSnapshot)
            }.onFailure { error ->
                diagnosticsLogger(
                    "home_authoritative_scope_reconcile_failed server=${freshSnapshot.server.id.value} " +
                        "reason=${error::class.simpleName ?: "unknown"}",
                )
            }
        }
        val result =
            when (dataResult) {
                is DataResult.Content ->
                    createHomeContent(
                        snapshot = requireNotNull(freshSnapshotWithSidebar),
                        session = activeSession,
                        contentRefreshing = false,
                        previousContent = previousContent,
                        fromFetch = true,
                    ).keepingLastKnownRowHintsFrom(
                        previous = previousContent,
                        unreadFrozen = rawSnapshot?.unreadEnrichmentAvailable == false
                    )
                is DataResult.Empty -> SharedHomeContentState.Empty(activeSession)
                is DataResult.Error -> {
                    if (isLifecycleRetired) {
                        diagnosticsLogger(
                            "home_ui_retired source=shared_home_load code=${dataResult.error.code} " +
                                "pendingServerId=${_state.value.serverSwitchState.pendingServerId ?: "_"}"
                        )
                        when (val currentContent = _state.value.content) {
                            is SharedHomeContentState.Content -> currentContent.copy(contentRefreshing = false)
                            else -> currentContent
                        }
                    } else {
                        diagnosticsLogger(
                            "home_ui_error source=shared_home_load code=${dataResult.error.code} mapped=${_state.value.content.refreshFailureMapping()}"
                        )
                        _state.value.content.asRefreshFailed(
                            dataResult.error.code,
                            serverMessage = dataResult.error.serverMessage,
                            traceId = dataResult.error.traceId
                        )
                    }
                }
                is DataResult.NoPermission -> {
                    diagnosticsLogger(
                        "home_ui_error source=shared_home_load code=${dataResult.blocker.code} mapped=${_state.value.content.refreshFailureMapping()}"
                    )
                    _state.value.content.asRefreshFailed(
                        dataResult.blocker.code,
                        serverMessage = dataResult.blocker.serverMessage,
                        traceId = dataResult.blocker.traceId
                    )
                }
            }
        val resultServerId = (result as? SharedHomeContentState.Content)?.snapshot?.server?.id
            ?: activeServer
        val latestSwitch = _state.value.serverSwitchState
        if (sessionGeneration != homeSessionGeneration.value) {
            diagnosticsLogger("home_network_result_drop reason=session_generation_changed")
            return false
        }
        if (resultServerId == null || latestSwitch.isCurrent(request.requestGeneration, resultServerId)) {
            val liveActivityUnreadOwner =
                activeServer?.let { server ->
                    authStore.readSession()?.let { liveSession ->
                        readReceiptOwnerFactory?.invoke(server.value, liveSession.user.id)
                    }
                }
            val nextActivityUnread =
                if (
                    activityUnreadRequestOwner != null &&
                    activityUnreadRequestOwner == liveActivityUnreadOwner &&
                    // Task #164: while the read warehouse is behind (an overloaded or remembered
                    // summary) the known per-server Activity counts stay as they were. Any other
                    // unavailable summary still makes them unknown, as before.
                    !keepShownUnreadOverStale &&
                    !(fetchedSnapshot?.unreadStale == true && fetchedSnapshot.serverUnreadSummaryAvailable == false)
                ) {
                    HomeServerActivityUnreadProjection(
                        requestOwner = activityUnreadRequestOwner,
                        countsByServer = freshSnapshot?.serverActivityUnreadCounts.orEmpty(),
                        serverPushMutedByServer = freshSnapshot?.serverPushMutedByServer.orEmpty(),
                    )
                } else {
                    _state.value.serverActivityUnread
                }
        val nextContent = result
            // #81: derive the badge projection from the fresh snapshot.
            // - On success: source comes from the parser (SERVER_UNREAD_SUMMARY
            //   or CHANNEL_DM_FALLBACK), isStale is false, lastUpdated advances.
            // - On Error / NoPermission: keep last value but flip isStale = true
            //   so a future UI layer can hint staleness. lastUpdated MUST NOT
            //   advance.
            //
            // #82: derive `freshSnapshot` from the **original** data source
            // result (before the `asRefreshFailed` content transform). When
            // the previous state is `Content`, `asRefreshFailed` returns
            // `Content.copy(contentRefreshing = false)` — the failure case
            // therefore produces a transformed `result` whose snapshot is
            // non-null, and the old `(result as? Content)?.snapshot` check
            // would mis-classify the failure as a fresh success and skip
            // `isStale = true`. The original `dataResult` is the source of
            // truth for whether the network actually succeeded.
            // task #831: only a snapshot whose unread enrichment was actually
            // available may drive the badge to a fresh (possibly zero) value.
            // When channels/DMs are fresh but unread was unavailable
            // (error/timeout/hung/contract-mismatch), keep the prior badge and
            // only flip isStale — never zero it, or a slow/hung unread endpoint
            // would fake "all read".
            val unreadEnrichmentAvailable = freshSnapshot?.unreadEnrichmentAvailable == true
            val nextBadge =
                if (freshSnapshot != null && unreadEnrichmentAvailable) {
                    val next =
                        snapshotToBadgeCount(
                            snapshot = freshSnapshot,
                            selectedServerId = activeServer,
                            isStale = false,
                            nowMillis = nowMillis,
                        )
                    // #81: don't bump lastUpdated (and therefore the state
                    // itself) when the projection is structurally the same
                    // as the previous one. Avoids spurious state emissions
                    // for refresh-on-no-change paths.
                    if (next.copy(lastUpdated = 0L) == _state.value.appBadgeCount.copy(lastUpdated = 0L)) {
                        _state.value.appBadgeCount
                    } else {
                        next
                    }
                } else {
                    val previous = _state.value.appBadgeCount
                    previous.copy(isStale = true)
                }
            val nextState =
                _state.value.copy(
                    content = nextContent,
                    serverDrawer =
                        if (nextContent is SharedHomeContentState.Content) {
                            _state.value.serverDrawer.withServerContent(
                                nextContent,
                                HomeServerDrawerLoadStatus.Loaded
                            )
                        } else {
                            _state.value.serverDrawer
                        },
                    serverSwitchState =
                        when {
                            resultServerId == null -> latestSwitch
                            // Expected lifecycle retirement (e.g. screen lock / backgrounding) while a
                            // server switch was in flight is not a switch failure: stop the watchdog and
                            // clear pendingServerId without bumping failureCount, keeping selectedServerId
                            // so foreground reconcile loads the target server cleanly on unlock.
                            latestSwitch.pendingServerId != null &&
                                isLifecycleRetired &&
                                latestSwitch.isCurrent(request.requestGeneration, resultServerId) -> {
                                diagnosticsLogger(
                                    "home_server_switch_deferred reason=lifecycle_retired " +
                                        "serverId=${latestSwitch.pendingServerId} generation=${latestSwitch.requestGeneration}"
                                )
                                serverSwitchWatchdog?.cancel()
                                serverSwitchWatchdog = null
                                latestSwitch.complete(request.requestGeneration, resultServerId)
                            }
                            // The switch's own load failed: the switch failed (the UI says so once).
                            latestSwitch.pendingServerId != null &&
                                (dataResult is DataResult.Error || dataResult is DataResult.NoPermission) &&
                                latestSwitch.isCurrent(request.requestGeneration, resultServerId) -> {
                                diagnosticsLogger("home_server_switch_failed reason=load_error serverId=${latestSwitch.pendingServerId}")
                                serverSwitchWatchdog?.cancel()
                                serverSwitchWatchdog = null
                                latestSwitch.fail()
                            }
                            else -> {
                                if (latestSwitch.isCurrent(request.requestGeneration, resultServerId)) {
                                    serverSwitchWatchdog?.cancel()
                                    serverSwitchWatchdog = null
                                }
                                latestSwitch.complete(request.requestGeneration, resultServerId)
                            }
                        },
                    // task #831: keep the prior drawer unread when unread was
                    // unavailable, so a slow/hung unread endpoint can't blank the
                    // multi-server switcher badges. Only a fresh, available
                    // projection replaces them.
                    serverUnreadCounts =
                        if (freshSnapshot != null && unreadEnrichmentAvailable) {
                            freshSnapshot.serverUnreadCounts
                        } else {
                            _state.value.serverUnreadCounts
                        },
                    serverActivityUnread = nextActivityUnread,
                    appBadgeCount = nextBadge,
                    // Task #164: only a Home load that reached the unread reads decides; a
                    // failed load (channels / DMs) leaves the notice as it was.
                    unreadStale =
                        if (dataResult is DataResult.Content) {
                            fetchedSnapshot?.unreadStale == true
                        } else {
                            _state.value.unreadStale
                        },
                    unreadUnavailable =
                        if (dataResult is DataResult.Content) {
                            fetchedSnapshot?.unreadUnavailable == true
                        } else {
                            _state.value.unreadUnavailable
                        }
                )
            val authoritativeFollowedUnread =
                rawSnapshot
                    ?.takeIf { it.unreadEnrichmentAvailable && !it.unreadStale && !nextState.unreadStale }
                    ?.followedThreadUnread
            val published =
                if (preparedHydrates?.selectedAdjudication == true) {
                    val publication = preparedHydrates.publication
                    publication != null && readStateV1Canary?.completePreparedPublication(
                        publication = publication,
                        projectionFact = preparedHydrates.projectionFact,
                        publishContent = {
                            publishLoadedHomeState(
                                nextState = nextState,
                                freshSnapshot = freshSnapshot,
                                dmListRequestSeq = dmListRequestSeq,
                                authoritativeFollowedUnread = authoritativeFollowedUnread,
                            )
                        },
                    ) == true
                } else {
                    publishLoadedHomeState(
                        nextState = nextState,
                        freshSnapshot = freshSnapshot,
                        dmListRequestSeq = dmListRequestSeq,
                        authoritativeFollowedUnread = authoritativeFollowedUnread,
                    )
                    true
                }
            if (!published) {
                diagnosticsLogger("read_state_v1_home_publish rejected=stale_witness")
                return false
            }
            settleUnreadStaleRecovery(dataResult, fetchedSnapshot?.unreadRetryAfterMillis)
            if (isLifecycleRetired) {
                diagnosticsLogger("home_notifications_refresh_skip reason=lifecycle_retired")
            } else if (refreshNotificationsAfterLoad) {
                loadNotifications(afterHomeLoad = true)
            } else {
                diagnosticsLogger("home_notifications_refresh_skip reason=cached_refresh_already_loaded")
            }
            if (freshSnapshot != null) {
                launchAgentDirectMessageStatusRefresh(
                    request = request,
                    snapshot = freshSnapshot
                )
            }
            return dataResult is DataResult.Content || dataResult is DataResult.Empty
        }
        return false
    }

    private fun launchAgentDirectMessageStatusRefresh(
        request: HomeServerSwitchState,
        snapshot: HomeSnapshot
    ) {
        if (snapshot.directMessages.none { it.isAgentDirectMessage } && !dataSource.projectsAgentStatusFromMemberStore) return
        if (dataSource.projectsAgentStatusFromMemberStore) {
            diagnosticsLogger("home_agent_status_refresh_start source=member_store_projection")
        } else {
            diagnosticsLogger("home_agent_status_refresh_start source=legacy_direct_message_patch")
        }
        agentDirectMessageStatusJob?.cancel()
        agentDirectMessageStatusJob =
            scope.launch {
                awaitBackgroundProjectionWindow()
                val patch =
                    try {
                        dataSource.refreshAgentDirectMessageStatuses(snapshot, DataRequestPriority.Background)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (throwable: Throwable) {
                        diagnosticsLogger(
                            "home_agent_status_refresh_failed result=exception errorType=${throwable.safeHomeStoreDiagnosticsType()}"
                        )
                        return@launch
                    }
                if (!patch.changed) return@launch
                val latestSwitch = _state.value.serverSwitchState
                if (!latestSwitch.isCurrent(request.requestGeneration, patch.snapshot.server.id)) {
                    diagnosticsLogger(
                        "home_agent_status_refresh_result serverId=${patch.snapshot.server.id.value} ignored=true reason=stale_server"
                    )
                    return@launch
                }
                val currentContent = _state.value.content as? SharedHomeContentState.Content
                if (currentContent?.baseSnapshot?.server?.id != patch.snapshot.server.id) {
                    diagnosticsLogger(
                        "home_agent_status_refresh_result serverId=${patch.snapshot.server.id.value} ignored=true reason=inactive_content"
                    )
                    return@launch
                }
                diagnosticsLogger(
                    "home_agent_status_refresh_result serverId=${patch.snapshot.server.id.value} ignored=true reason=member_store_ssot"
                )
            }
    }

    private fun contentFromDurableSnapshot(
        snapshot: HomeSnapshot,
        session: StoredAuthSession,
        contentRefreshing: Boolean,
        previousContent: SharedHomeContentState.Content?
    ): SharedHomeContentState.Content {
        val content =
            createHomeContent(
                snapshot = snapshot,
                session = session,
                contentRefreshing = contentRefreshing,
                previousContent = previousContent,
                fromFetch = false,
            )
        commitDurableContent(content)
        return content
    }

    private fun publishLoadedHomeState(
        nextState: SharedHomeState,
        freshSnapshot: HomeSnapshot?,
        dmListRequestSeq: Long = Long.MAX_VALUE,
        authoritativeFollowedUnread: Map<String, HomeFollowedThreadUnread>? = null,
    ) {
        if (freshSnapshot != null) {
            // The server unread-summary is the canonical aggregate after
            // cold start/reconnect/refresh. Drop only the local count-only
            // deltas after the exact-witness destination has admitted the
            // final publication.
            //
            // task #831: but only when the unread enrichment was actually
            // available. If it was unavailable the snapshot froze unread to the
            // prior baseline, so the accumulated background deltas must be kept
            // — clearing them here would drop the very count we just preserved
            // and let the next realtime message rebuild from zero.
            if (freshSnapshot.unreadEnrichmentAvailable) {
                backgroundUnreadByScope.clear()
            }
            RaftAgentLounges.bindAccount(freshSnapshot.currentMember.id.value)
            RaftAgentLounges.reconcileDirectMessages(
                serverId = freshSnapshot.server.id.value,
                directMessages = freshSnapshot.directMessages,
                standaloneLounges = freshSnapshot.standaloneLounges,
                namesLounges = freshSnapshot.dmListNamesLounges,
                requestSeq = dmListRequestSeq,
            )
            rememberThreadParentsFromSummary(freshSnapshot.followedThreadUnread)
            if (authoritativeFollowedUnread != null) {
                val unfollowedSnapshot =
                    synchronized(readProjectionOwnerLock) { pendingThreadUnfollows.keys.toSet() }
                followedNotListedCoordinator.noteFollowedUnreadLoaded(
                    followedThreadUnread = authoritativeFollowedUnread,
                    stale = false,
                    locallyUnfollowedThreadIds = unfollowedSnapshot,
                )
            }
            (nextState.content as? SharedHomeContentState.Content)?.let(::commitDurableContent)
        }
        reduceState(nextState, reconcileLounges = freshSnapshot == null)
        if (freshSnapshot != null && freshSnapshot.unreadEnrichmentAvailable && freshSnapshot.followedThreadUnread.isNotEmpty()) {
            noteFollowedParentsForLoungeListing(
                serverId = freshSnapshot.server.id,
                parentIds = freshSnapshot.followedThreadUnread.values.map { it.parentChannelId.value },
                localFollow = false,
                allowWhileLoading = true,
                // A fresh snapshot is a network load, whose required DM read was `channels/dm?include=lounges`.
                dmListAnsweredByLoad = true,
            )
        }
    }

    private fun commitDurableContent(content: SharedHomeContentState.Content) {
        content.snapshot.sidebarOrder?.let { sidebarOrderByServer[content.snapshot.server.id] = it }
        contentByServer[content.baseSnapshot.server.id] = content
        updateConversationIdentity(content.baseSnapshot)
    }

    /**
     * task #831: returns this fresh snapshot with every unread-bearing field
     * (per-row channel/DM unread + mention counts, aggregate total/source, and
     * cross-server counts) replaced by [prior]'s values, matched by channel id.
     * Fresh channel/DM identity and content are kept. Used when the unread
     * enrichment was unavailable, so the committed snapshot — and the realtime
     * unread delta baseline built from it — freezes at the prior count instead
     * of a fake zero.
     */
    private fun HomeSnapshot.frozenUnreadFrom(prior: HomeSnapshot): HomeSnapshot {
        if (prior.server.id != server.id || prior.currentMember.id != currentMember.id) return this
        val priorChannels = prior.channels.associateBy { it.channelId }
        val priorDirectMessages = prior.directMessages.associateBy { it.channelId }
        return copy(
            channels =
                channels.map { row ->
                    val priorRow = priorChannels[row.channelId] ?: return@map row
                    row.copy(
                        unreadCount = priorRow.unreadCount,
                        unreadCountKnown = priorRow.unreadCountKnown,
                        mentionCount = priorRow.mentionCount,
                        mentionCountKnown = priorRow.mentionCountKnown,
                    )
                },
            directMessages =
                directMessages.map { row ->
                    val priorRow = priorDirectMessages[row.channelId] ?: return@map row
                    row.copy(
                        unreadCount = priorRow.unreadCount,
                        unreadCountKnown = priorRow.unreadCountKnown,
                        mentionCount = priorRow.mentionCount,
                        mentionCountKnown = priorRow.mentionCountKnown,
                    )
                },
            // server.unreadCount is itself an unread-bearing surface:
            // withRealtimeMessagesForStream derives nextServerUnreadCount from it,
            // so it must freeze to prior too or the next realtime message would
            // increment from a stale zero.
            server = server.copy(unreadCount = prior.server.unreadCount),
            unreadTotal = prior.unreadTotal,
            unreadSource = prior.unreadSource,
            serverUnreadCounts = prior.serverUnreadCounts,
            followedThreadUnread = prior.followedThreadUnread,
            markedUnreadIds = prior.markedUnreadIds,
            newMessageIds = prior.newMessageIds,
            unreadLatestActivitySeqs = prior.unreadLatestActivitySeqs,
        )
    }

    private fun createHomeContent(
        snapshot: HomeSnapshot,
        session: StoredAuthSession,
        contentRefreshing: Boolean,
        previousContent: SharedHomeContentState.Content?,
        fromFetch: Boolean,
    ): SharedHomeContentState.Content {
        val compatiblePreviousContent =
            previousContent?.takeIf {
                it.snapshot.server.id == snapshot.server.id &&
                    it.session.user.id == session.user.id &&
                    it.snapshot.currentMember.id == snapshot.currentMember.id
            }
        // Only a fetch can settle a guard: a local snapshot lists the guarded row because this store put it there.
        val guardedSnapshot =
            if (fromFetch) {
                synchronized(realtimeRowGuardLock) {
                    createdChannelGuards.removeAll { it.settledBy(snapshot) }
                    joinedChannelGuards.removeAll { it.settledBy(snapshot) }
                    snapshot
                        .withCreatedChannelsFrom(createdChannelGuards)
                        .withJoinedChannelsFrom(joinedChannelGuards)
                }
            } else {
                snapshot
            }.withCanonicalChannelEntities(effectiveChannelEntityStore.state.value)
        val strippedSnapshot = guardedSnapshot.withoutReadStateV1Hydrates()
        val sidebarOrder = strippedSnapshot.sidebarOrder ?: sidebarOrderByServer[strippedSnapshot.server.id]
            ?: compatiblePreviousContent?.baseSnapshot?.sidebarOrder
        val snapshotWithSidebarOrder =
            if (sidebarOrder != null && strippedSnapshot.sidebarOrder != sidebarOrder) {
                strippedSnapshot.copy(sidebarOrder = sidebarOrder)
            } else {
                strippedSnapshot
            }
        val baseSnapshot =
            snapshotWithSidebarOrder
                .withAcceptedReadStateCursors()
                .preserveStableRowsFrom(compatiblePreviousContent?.baseSnapshot)
        return SharedHomeContentState.Content(
            snapshot = baseSnapshot.preserveStableRowsFrom(compatiblePreviousContent?.snapshot),
            session = session,
            contentRefreshing = contentRefreshing,
            baseSnapshot = baseSnapshot
        )
    }

    private fun HomeSnapshot.withoutReadStateV1Hydrates(): HomeSnapshot =
        copy(
            channels = channels.map { row ->
                if (row.readStateV1Hydrate == null) row else row.copy(readStateV1Hydrate = null)
            },
            directMessages = directMessages.map { row ->
                if (row.readStateV1Hydrate == null) row else row.copy(readStateV1Hydrate = null)
            },
        )

    private fun HomeSnapshot.withAcceptedReadStateCursors(): HomeSnapshot {
        val productionOwner =
            readReceiptOwnerFactory
                ?.invoke(server.id.value, currentMember.id.value)
                ?.toReadStateV1ProductionOwner()

        fun selected(scopeId: ChannelId): Boolean =
            productionOwner != null && readStateV1Canary?.isSelected(productionOwner, scopeId.value) == true

        fun checkpoint(scopeId: ChannelId): PerReceiverReadStateCheckpoint =
            perReceiverStateVersionStore.readReadStateCheckpoint(
                serverId = server.id,
                memberId = currentMember.id,
                scopeId = scopeId
            )

        fun HomeChannelRow.withCheckpoint(): HomeChannelRow {
            if (selected(channelId)) return this
            val accepted = checkpoint(channelId)
            return if (accepted.version > 0L && readStateMaxReadSeq == null) {
                copy(readStateMaxReadSeq = accepted.maxReadSeq)
            } else {
                this
            }
        }

        fun HomeDirectMessageRow.withCheckpoint(): HomeDirectMessageRow {
            if (selected(channelId)) return this
            val accepted = checkpoint(channelId)
            return if (accepted.version > 0L && readStateMaxReadSeq == null) {
                copy(readStateMaxReadSeq = accepted.maxReadSeq)
            } else {
                this
            }
        }

        return copy(
            channels = channels.map { it.withCheckpoint() },
            directMessages = directMessages.map { it.withCheckpoint() }
        )
    }

    private fun isThrottledRealtimeMachineNotificationReason(reason: String?): Boolean {
        val normalized = reason?.trim().orEmpty().removePrefix("realtime_")
        return normalized != "sync_changes" &&
            normalized != build.raft.app.data.realtime.RealtimeSocketEvents.ComputerUpgradeProgress &&
            normalized != build.raft.app.data.realtime.RealtimeSocketEvents.ComputerUpgradeDone &&
            normalized != build.raft.app.data.realtime.RealtimeSocketEvents.MachineUpgradeRequest
    }

    private fun Job.isPendingOrActive(): Boolean = !isCompleted && !isCancelled

    private fun scheduleRealtimeMachineNotificationsRefresh(reason: String?) {
        launchRealtimeMachineNotificationsRefresh(throttled = isThrottledRealtimeMachineNotificationReason(reason))
    }

    private fun remainingRealtimeMachineNotificationCooldownMillisLocked(): Long {
        if (realtimeMachineNotificationMinIntervalMillis <= 0L) return 0L
        val lastStarted = lastRealtimeMachineNotificationsStartedAt ?: return 0L
        val elapsedMillis =
            (realtimeMachineNotificationTimeSource.markNow() - lastStarted)
                .inWholeMilliseconds
                .coerceAtLeast(0L)
        return (realtimeMachineNotificationMinIntervalMillis - elapsedMillis)
            .coerceIn(0L, realtimeMachineNotificationMinIntervalMillis)
    }

    private fun launchRealtimeMachineNotificationsRefresh(throttled: Boolean) {
        var toCancel: Job? = null
        val toStart =
            synchronized(notificationOwnerLock) {
                val existingPending = pendingRealtimeMachineNotificationsJob
                val existingPendingActive = existingPending?.isPendingOrActive() == true
                if (throttled && existingPendingActive) {
                    null
                } else {
                    if (existingPendingActive) {
                        toCancel = existingPending
                        pendingRealtimeMachineNotificationsJob = null
                    }
                    val remainingCooldownMillis =
                        if (throttled) remainingRealtimeMachineNotificationCooldownMillisLocked() else 0L
                    val baseDelayMillis =
                        if (throttled) realtimeMachineNotificationDelayMillis().coerceAtLeast(0L) else 0L
                    val delayMillis = maxOf(baseDelayMillis, remainingCooldownMillis)
                    lateinit var scheduled: Job
                    scheduled =
                        scope.launch(start = CoroutineStart.LAZY) {
                            var promotedToActive = false
                            try {
                                if (delayMillis > 0L) {
                                    delay(delayMillis)
                                }
                                val shouldRun =
                                    synchronized(notificationOwnerLock) {
                                        if (scheduled.isActive && pendingRealtimeMachineNotificationsJob === scheduled) {
                                            pendingRealtimeMachineNotificationsJob = null
                                            if (homeSurfaceVisible) {
                                                activeRealtimeMachineNotificationsJob = scheduled
                                                promotedToActive = true
                                                if (realtimeMachineNotificationMinIntervalMillis > 0L) {
                                                    lastRealtimeMachineNotificationsStartedAt =
                                                        realtimeMachineNotificationTimeSource.markNow()
                                                }
                                                true
                                            } else {
                                                pendingMachineNotificationsOnVisible = true
                                                false
                                            }
                                        } else {
                                            false
                                        }
                                    }
                                if (!shouldRun) return@launch
                                loadNotifications()
                            } finally {
                                synchronized(notificationOwnerLock) {
                                    if (pendingRealtimeMachineNotificationsJob === scheduled) {
                                        pendingRealtimeMachineNotificationsJob = null
                                    }
                                    if (promotedToActive && activeRealtimeMachineNotificationsJob === scheduled) {
                                        activeRealtimeMachineNotificationsJob = null
                                    }
                                }
                            }
                        }
                    if (scheduled.isPendingOrActive()) {
                        pendingRealtimeMachineNotificationsJob = scheduled
                        scheduled
                    } else {
                        null
                    }
                }
            }
        toCancel?.cancel()
        toStart?.start()
    }

    private fun flushPendingMachineNotificationsIfVisible() {
        val throttledFlush =
            synchronized(notificationOwnerLock) {
                if (homeSurfaceVisible && pendingMachineNotificationsOnVisible && pendingRealtimeMachineNotificationsJob?.isPendingOrActive() != true) {
                    pendingMachineNotificationsOnVisible = false
                    val bypassCooldown = pendingMachineNotificationsBypassCooldownOnVisible
                    pendingMachineNotificationsBypassCooldownOnVisible = false
                    // Mirror web `slock#20050` `onVisibilityChange`: if still inside the 15s broadcast
                    // cooldown (and no interactive upgrade bypassed it), schedule after remaining cooldown.
                    !bypassCooldown && remainingRealtimeMachineNotificationCooldownMillisLocked() > 0L
                } else {
                    null
                }
            } ?: return
        launchRealtimeMachineNotificationsRefresh(throttled = throttledFlush)
    }

    private fun cancelRealtimeMachineNotificationsLocked(
        includeActive: Boolean,
        resetCooldown: Boolean = includeActive,
    ): List<Job> {
        pendingMachineNotificationsOnVisible = false
        pendingMachineNotificationsBypassCooldownOnVisible = false
        val jobs = mutableListOf<Job>()
        pendingRealtimeMachineNotificationsJob?.let(jobs::add)
        pendingRealtimeMachineNotificationsJob = null
        if (resetCooldown) {
            lastRealtimeMachineNotificationsStartedAt = null
        }
        if (includeActive) {
            activeRealtimeMachineNotificationsJob?.let(jobs::add)
            activeRealtimeMachineNotificationsJob = null
        }
        return jobs
    }

    private suspend fun loadNotifications(afterHomeLoad: Boolean = false) {
        val (requestGeneration, cancelledPending) =
            synchronized(notificationOwnerLock) {
                val cancelled = cancelRealtimeMachineNotificationsLocked(includeActive = false)
                notificationRequestGeneration += 1L
                notificationRequestGeneration to cancelled
            }
        cancelledPending.forEach { it.cancel() }
        val requestAuthority = authStore.readSession().notificationAuthority()
        val result =
            if (afterHomeLoad) dataSource.loadNotificationsAfterHomeLoad() else dataSource.loadNotifications()
        val latestAuthority = authStore.readSession().notificationAuthority()
        beforeNotificationPublicationCommit()
        val commitResult =
            synchronized(notificationOwnerLock) {
                val latestGeneration = notificationRequestGeneration
                if (
                    requestGeneration != latestGeneration ||
                    requestAuthority != latestAuthority
                ) {
                    false to latestGeneration
                } else {
                    when (result) {
                        is DataResult.Content ->
                            reduceState(
                                _state.value.copy(
                                    notifications = result.data.filterNot { homeLocalNotificationDismissed(it.id, dismissedLocalNotificationIds) }
                                )
                            )
                        is DataResult.Empty ->
                            reduceState(_state.value.copy(notifications = emptyList()))
                        is DataResult.Error,
                        is DataResult.NoPermission -> Unit
                    }
                    true to latestGeneration
                }
            }
        if (!commitResult.first) {
            diagnosticsLogger(
                "home_notifications_publish_skip reason=stale_authority " +
                    "requestGeneration=$requestGeneration latestGeneration=${commitResult.second} " +
                    "requestServerId=${requestAuthority.serverId.orEmpty()} " +
                    "latestServerId=${latestAuthority.serverId.orEmpty()}"
            )
        }
    }

    private fun supersedeNotificationRequests() {
        val jobsToCancel =
            synchronized(notificationOwnerLock) {
                notificationRequestGeneration += 1L
                cancelRealtimeMachineNotificationsLocked(includeActive = true)
            }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun reconcileNotificationAuthority(
        session: StoredAuthSession?,
        targetServerId: String?
    ) {
        val jobsToCancel =
            synchronized(notificationOwnerLock) {
                notificationRequestGeneration += 1L
                val currentServerId =
                    (_state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id?.value
                val authority = session.notificationAuthority(targetServerId)
                val authorityChanged = currentServerId != authority.serverId || !authority.canManageMachines
                val cancelled =
                    cancelRealtimeMachineNotificationsLocked(
                        includeActive = true,
                        resetCooldown = authorityChanged,
                    )
                if (authorityChanged) {
                    val retained = _state.value.notifications.filterNot { it.id.isMachineHomeNotificationId() }
                    if (retained != _state.value.notifications) {
                        reduceState(_state.value.copy(notifications = retained))
                    }
                }
                cancelled
            }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun StoredAuthSession?.notificationAuthority(
        selectedServerId: String? = this?.currentServerId
    ): HomeNotificationAuthority {
        val normalizedServerId = selectedServerId?.trim()?.takeIf { it.isNotBlank() }
        val server = this?.servers?.firstOrNull { it.id == normalizedServerId }
        return HomeNotificationAuthority(
            accountId = this?.user?.id?.trim()?.takeIf { it.isNotBlank() },
            serverId = normalizedServerId,
            canManageMachines = server?.toServerSummary()?.permissions?.canManageMachines == true
        )
    }

    /**
     * #211: return the current sidebar-order snapshot, fetching it from the
     * server first if it has not been loaded yet. Holds [sidebarOrderMutex]
     * so a Pin/Unpin issued before the initial load completes cannot PATCH
     * from an empty base and clobber any existing server-side pinned list.
     * Returns `null` only if the load fails or there is no active content;
     * callers must treat `null` as "do not PATCH" and surface a user-visible
     * error.
     */
    private fun captureSidebarOrderFetchFence(serverId: ServerId?): SidebarOrderFetchFence =
        synchronized(sidebarOrderStateLock) {
            SidebarOrderFetchFence(
                serverId = serverId,
                generation = serverId?.let { sidebarOrderGenerationByServer[it] ?: 0L } ?: 0L,
                pinChangeVersion = serverId?.let { sidebarPinChangeVersionByServer[it] ?: 0L } ?: 0L,
                startedDuringMutation =
                    serverId != null && (sidebarOrderMutationsInFlightByServer[serverId] ?: 0) > 0,
            )
        }

    private fun canApplyFetchedSidebarOrder(
        fence: SidebarOrderFetchFence,
        targetServerId: ServerId?,
    ): Boolean =
        synchronized(sidebarOrderStateLock) {
            if (fence.startedDuringMutation) return@synchronized false
            val serverId = targetServerId ?: fence.serverId ?: return@synchronized false
            val expectedGen = if (serverId == fence.serverId) fence.generation else 0L
            val expectedPinVer = if (serverId == fence.serverId) fence.pinChangeVersion else 0L
            (sidebarOrderMutationsInFlightByServer[serverId] ?: 0) == 0 &&
                (sidebarOrderGenerationByServer[serverId] ?: 0L) == expectedGen &&
                (sidebarPinChangeVersionByServer[serverId] ?: 0L) == expectedPinVer
        }

    private fun currentLocalSidebarOrderFor(serverId: ServerId): SettingsServerSidebarOrderSnapshot? =
        (_state.value.content as? SharedHomeContentState.Content)
            ?.takeIf { it.snapshot.server.id == serverId }
            ?.snapshot
            ?.sidebarOrder
            ?: sidebarOrderByServer[serverId]
            ?: contentByServer[serverId]?.snapshot?.sidebarOrder

    private fun resolveHomeLoadSnapshotSidebarOrder(
        freshSnapshot: HomeSnapshot?,
        activeServer: ServerId?,
        earlySidebarOrder: DataResult<SettingsServerSidebarOrderSnapshot>?,
        fence: SidebarOrderFetchFence,
        previousContent: SharedHomeContentState.Content?,
    ): Pair<HomeSnapshot?, Boolean> {
        if (freshSnapshot == null) return null to false
        val snapshotServerId = freshSnapshot.server.id
        if (canApplyFetchedSidebarOrder(fence, snapshotServerId)) {
            if (earlySidebarOrder is DataResult.Content && activeServer == snapshotServerId) {
                sidebarOrderByServer[snapshotServerId] = earlySidebarOrder.data
                return freshSnapshot.copy(sidebarOrder = earlySidebarOrder.data) to true
            }
            return freshSnapshot to false
        }
        val authoritativeLocalOrder =
            currentLocalSidebarOrderFor(snapshotServerId) ?: previousContent?.baseSnapshot?.sidebarOrder
        val preserved =
            if (authoritativeLocalOrder != null && freshSnapshot.sidebarOrder != authoritativeLocalOrder) {
                freshSnapshot.copy(sidebarOrder = authoritativeLocalOrder)
            } else {
                freshSnapshot
            }
        return preserved to true
    }

    private suspend fun ensureSidebarOrderLoaded(
        expectedServerId: ServerId? = (_state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id,
    ): SettingsServerSidebarOrderSnapshot? {
        val serverId = expectedServerId ?: return null
        val current =
            (_state.value.content as? SharedHomeContentState.Content)?.takeIf { it.snapshot.server.id == serverId }
                ?: contentByServer[serverId]
                ?: return null
        val existing = current.snapshot.sidebarOrder ?: sidebarOrderByServer[serverId]
        if (existing != null) {
            if (current.snapshot.sidebarOrder == null) {
                applySidebarOrderLocally(serverId = serverId, next = existing)
            }
            return existing
        }
        return sidebarOrderMutex.withLock {
            val latest =
                (_state.value.content as? SharedHomeContentState.Content)?.takeIf { it.snapshot.server.id == serverId }
                    ?: contentByServer[serverId]
                    ?: return@withLock null
            val again = latest.snapshot.sidebarOrder ?: sidebarOrderByServer[serverId]
            if (again != null) {
                if (latest.snapshot.sidebarOrder == null) {
                    applySidebarOrderLocally(serverId = serverId, next = again)
                }
                return@withLock again
            }
            val fetchGeneration = sidebarOrderGenerationFor(serverId)
            val fetched = loadSidebarOrder(serverId)
            val concurrentLocal = currentLocalSidebarOrderFor(serverId)
            if (concurrentLocal != null && sidebarOrderGenerationFor(serverId) != fetchGeneration) {
                return@withLock concurrentLocal
            }
            if (fetched is DataResult.Content) {
                applySidebarOrderLocally(serverId = serverId, next = fetched.data)
                fetched.data
            } else {
                null
            }
        }
    }

    private fun applySidebarOrderLocally(
        serverId: ServerId,
        next: SettingsServerSidebarOrderSnapshot
    ): Boolean {
        sidebarOrderByServer[serverId] = next
        val current = _state.value.content as? SharedHomeContentState.Content
        if (current == null || current.snapshot.server.id != serverId) {
            val cached = contentByServer[serverId] ?: return false
            if (cached.snapshot.sidebarOrder == next && cached.baseSnapshot.sidebarOrder == next) {
                return false
            }
            val nextCached =
                cached.copy(
                    snapshot = cached.snapshot.copy(sidebarOrder = next),
                    baseSnapshot = cached.baseSnapshot.copy(sidebarOrder = next),
                )
            contentByServer[serverId] = nextCached
            if (serverId in _state.value.serverDrawer.sections) {
                reduceState(
                    _state.value.copy(
                        serverDrawer =
                            _state.value.serverDrawer.withServerContent(
                                nextCached,
                                HomeServerDrawerLoadStatus.Loaded
                            )
                    ),
                    intentOverride = SharedHomeIntent.Refresh
                )
                return true
            }
            return false
        }
        if (current.snapshot.sidebarOrder == next) return false
        val nextContent =
            current.copy(
                snapshot = current.snapshot.copy(sidebarOrder = next),
                baseSnapshot = current.baseSnapshot.copy(sidebarOrder = next)
            )
        contentByServer[serverId] = nextContent
        reduceState(
            _state.value.copy(
                content = nextContent,
                serverDrawer =
                    _state.value.serverDrawer.withServerContent(
                        nextContent,
                        HomeServerDrawerLoadStatus.Loaded
                    )
            ),
            intentOverride = SharedHomeIntent.Refresh
        )
        return true
    }

    private suspend fun applyHomeSessionLocally(session: StoredAuthSession) {
        // #466: these are server-ordering (metadata) changes only — persist onto the store's LATEST
        // session (keeping latest tokens) instead of whole-saving this state-captured snapshot, which
        // could clobber a token the coordinator rotated in between.
        var persisted: StoredAuthSession? = null
        authStore.updateMetadata(expectedAccountId = session.user.id) { latest ->
            latest.copy(
                servers = session.servers,
                selectedServerId = session.selectedServerId,
                selectedServerSlug = session.selectedServerSlug
            ).also { persisted = it }
        }
        // If the store no-op'd (session was cleared / switched to another account under the lock),
        // do NOT re-project the captured (now-stale) session into home state — that would revive a
        // session the persistence layer just correctly rejected. Only project the APPLIED session.
        val applied = persisted ?: return
        projectHomeSession(applied)
    }

    /**
     * The servers the account's stored session lists now (a server joined from a link, or one the
     * server list reload found): the server menu and the switcher show them without waiting for
     * the full list to open. Only the list is taken; the server Home shows stays selected.
     */
    private suspend fun syncSessionServers() {
        val current = _state.value.content.sessionOrNull() ?: return
        val stored = authStore.readSession() ?: return
        if (stored.user.id != current.user.id || stored.servers == current.servers) return
        diagnosticsLogger("home_session_servers_sync from=${current.servers.size} to=${stored.servers.size}")
        projectHomeSession(current.copy(servers = stored.servers))
    }

    private fun projectHomeSession(applied: StoredAuthSession) {
        val serversById = applied.servers.associateBy { it.id }
        fun SharedHomeContentState.Content.withFreshServerMetadata(): SharedHomeContentState.Content {
            val fresh = serversById[snapshot.server.id.value]
            val nextSnapshot =
                if (fresh != null) {
                    snapshot.copy(
                        server =
                            snapshot.server.copy(
                                name = fresh.name.ifBlank { snapshot.server.name },
                                avatarUrl = fresh.avatarUrl,
                                role = fresh.role,
                                hideHumansFromMembers = fresh.hideHumansFromMembers,
                                permissions = serverPermissionsForRole(fresh.role),
                            )
                    )
                } else {
                    snapshot
                }
            return copy(session = applied, snapshot = nextSnapshot)
        }
        contentByServer.entries.forEach { entry ->
            entry.setValue(entry.value.withFreshServerMetadata())
        }
        val current = _state.value.content
        val nextContent =
            when (current) {
                is SharedHomeContentState.Content -> current.withFreshServerMetadata()
                is SharedHomeContentState.Empty -> current.copy(session = applied)
                is SharedHomeContentState.Error -> current.copy(session = applied)
                is SharedHomeContentState.Loading -> current.copy(session = applied)
            }
        reduceState(
            _state.value.copy(
                content = nextContent,
                serverDrawer = _state.value.serverDrawer.withSessionServers(applied)
            )
        )
    }

    private fun StoredAuthSession.withServerOrder(serverOrder: List<String>): StoredAuthSession {
        if (servers.isEmpty()) return this
        val byId = servers.associateBy { it.id }
        val seen = linkedSetOf<String>()
        val cleaned =
            serverOrder
                .mapNotNull { id ->
                    val server = byId[id] ?: return@mapNotNull null
                    if (!seen.add(server.id)) return@mapNotNull null
                    server
                }
        val nextServers = cleaned + servers.filterNot { it.id in seen }
        return if (nextServers == servers) this else copy(servers = nextServers)
    }

    private suspend fun refreshServerOrderBeforeSwitcherOpen() {
        val previousSession = _state.value.content.sessionOrNull() ?: authStore.readSession() ?: return
        when (val result = loadServerOrder()) {
            is DataResult.Content -> {
                val orderedSession = previousSession.withServerOrder(result.data.serverOrder)
                if (orderedSession.servers != previousSession.servers) {
                    applyHomeSessionLocally(orderedSession)
                }
                diagnosticsLogger(
                    "home_server_order_load_result result=content count=${result.data.serverOrder.size} " +
                        "order=${result.data.serverOrder.serverOrderDiagnosticsValue()}"
                )
            }
            is DataResult.Empty ->
                diagnosticsLogger("home_server_order_load_result result=empty")
            is DataResult.Error ->
                diagnosticsLogger("home_server_order_load_result result=error code=${result.error.code}")
            is DataResult.NoPermission ->
                diagnosticsLogger("home_server_order_load_result result=no_permission code=${result.blocker.code}")
        }
    }

    private fun launchServerOrderRefreshForOpenSwitcher() {
        if (serverOrderLoadJob?.isActive == true) return
        serverOrderLoadJob =
            scope.launch {
                val previousReason = stateDiagnosticsReason
                stateDiagnosticsReason = "ServerOrderRefresh"
                try {
                    refreshServerOrderBeforeSwitcherOpen()
                } finally {
                    stateDiagnosticsReason = previousReason
                }
            }
    }

    private fun notifyPinUpdateFailure(message: String, traceId: String? = null) {
        pinUpdateFailureWithTraceCallback?.invoke(message, traceId) ?: pinUpdateFailureCallback(message)
    }

    private suspend fun togglePinned(intent: SharedHomeIntent.TogglePinned) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val serverId = current?.snapshot?.server?.id
        if (current == null || serverId == null) {
            notifyPinUpdateFailure("Unable to update pinned channels: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val accountId = current.snapshot.currentMember.id
        val loadedOrder = ensureSidebarOrderLoaded(serverId)
        if (loadedOrder == null) {
            notifyPinUpdateFailure("Unable to update pinned channels: sidebar order not loaded")
            return
        }
        if (sessionGeneration != homeSessionGeneration.value) return
        val latestSnapshot =
            (_state.value.content as? SharedHomeContentState.Content)
                ?.takeIf { it.snapshot.server.id == serverId && it.snapshot.currentMember.id == accountId }
                ?.snapshot
                ?: contentByServer[serverId]
                    ?.takeIf { it.snapshot.currentMember.id == accountId }
                    ?.snapshot
                ?: current.snapshot
        val previous = currentLocalSidebarOrderFor(serverId) ?: loadedOrder
        val target = latestSnapshot.pinnedToggleTarget(intent)
        val previousTypedPinned = previous.typedPinnedOrLegacy()
        val wasPinned =
            previousTypedPinned.any { it.matchesPinnedTarget(target) } ||
                previous.legacyPinnedContains(target)
        val previousPinnedIndex = previousTypedPinned.indexOfFirst { it.matchesPinnedTarget(target) }
        var next = previous.withToggledPinnedTarget(target)
        // task #512 (web parity): pinning a conversation removes its custom
        // section placement — web moveItemToPinned does the same so pinned and
        // sectioned states stay mutually exclusive. Only then does the PATCH
        // carry section fields (which require the OCC sectionsVersion).
        val removedPlacements =
            if (wasPinned) {
                emptyList()
            } else {
                previous.sectionPlacements.filter { placement ->
                    (placement.kind == SIDEBAR_SECTION_ITEM_KIND_CHANNEL && placement.id == target.conversationId) ||
                        (placement.kind == target.item.kind && placement.id == target.item.id)
                }
            }
        val nextPlacements =
            if (wasPinned) {
                previous.sectionPlacements
            } else {
                removeSidebarItemPlacement(
                    removeSidebarItemPlacement(
                        previous.sectionPlacements,
                        SIDEBAR_SECTION_ITEM_KIND_CHANNEL,
                        target.conversationId
                    ),
                    target.item.kind,
                    target.item.id
                )
            }
        if (nextPlacements != previous.sectionPlacements) {
            next = next.copy(sectionPlacements = nextPlacements)
        }
        val generation =
            beginSidebarOrderMutation(
                serverId = serverId,
                pinnedItems = listOf(target.item),
                sentPinnedList = next.typedPinnedOrLegacy(),
                sentOrderSnapshot = next,
            )
        applySidebarOrderLocally(serverId = serverId, next = next)
        val request = SettingsServerSidebarOrderUpdateRequest(
            pinned = next.pinned,
            sectionPlacements = nextPlacements.takeIf { it != previous.sectionPlacements },
            sectionsVersion = previous.sectionsVersion.takeIf { nextPlacements != previous.sectionPlacements }
        )
        runSidebarOrderMutation(serverId, sessionGeneration, generation, request) { result ->
            when (result) {
                is DataResult.Content ->
                    applyOrAdvanceSectionsVersionFromWriteResponse(serverId, sessionGeneration, generation, result.data)
                is DataResult.Empty -> Unit
                is DataResult.Error -> {
                    if (result.error.code == "http_409") {
                        markConflictReloadPending(serverId, sessionGeneration)
                    } else {
                        rollbackTogglePinnedIfLatest(
                            serverId = serverId,
                            sessionGeneration = sessionGeneration,
                            generation = generation,
                            target = target,
                            wasPinned = wasPinned,
                            previousPinnedIndex = previousPinnedIndex,
                            removedPlacements = removedPlacements,
                        )
                        if (sessionGeneration == homeSessionGeneration.value) {
                            notifyPinUpdateFailure("Unable to update pinned channels", result.error.traceId)
                        }
                    }
                }
                is DataResult.NoPermission -> {
                    rollbackTogglePinnedIfLatest(
                        serverId = serverId,
                        sessionGeneration = sessionGeneration,
                        generation = generation,
                        target = target,
                        wasPinned = wasPinned,
                        previousPinnedIndex = previousPinnedIndex,
                        removedPlacements = removedPlacements,
                    )
                    if (sessionGeneration == homeSessionGeneration.value) {
                        notifyPinUpdateFailure("Unable to update pinned channels", result.blocker.traceId)
                    }
                }
            }
        }
    }

    private fun rollbackTogglePinnedIfLatest(
        serverId: ServerId,
        sessionGeneration: Long,
        generation: Long,
        target: PinnedToggleTarget,
        wasPinned: Boolean,
        previousPinnedIndex: Int,
        removedPlacements: List<SettingsServerSidebarSectionPlacement>,
    ) {
        val shouldRevert =
            synchronized(sidebarOrderStateLock) {
                if (sessionGeneration != homeSessionGeneration.value) return@synchronized false
                val itemGen = sidebarPinnedItemGenByServer[serverId]?.get(target.item) ?: 0L
                val fieldGens = sidebarFieldGensByServer[serverId] ?: SidebarOrderFieldGenerations()
                val lastSucceededPinnedGen = lastSucceededPinnedWriteGenByServer[serverId] ?: 0L
                itemGen == generation &&
                    generation > lastSucceededPinnedGen &&
                    fieldGens.pinnedOrder < generation &&
                    fieldGens.sections < generation
            }
        if (!shouldRevert) return
        val currentOrder = currentLocalSidebarOrderFor(serverId) ?: return
        val restored =
            currentOrder.withRestoredPinnedTarget(
                target = target,
                wasPinned = wasPinned,
                previousPinnedIndex = previousPinnedIndex,
                removedPlacements = removedPlacements,
            )
        if (restored != currentOrder) {
            synchronized(sidebarOrderStateLock) {
                bumpSidebarPinChangeVersionLocked(serverId)
            }
            applySidebarOrderLocally(serverId = serverId, next = restored)
        }
    }

    private suspend fun setPinnedSortMode(mode: RaftSidebarSortMode) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val serverId = current?.snapshot?.server?.id
        if (serverId == null) {
            notifyPinUpdateFailure("Unable to update pinned sort mode: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val loadedOrder = ensureSidebarOrderLoaded(serverId)
        if (loadedOrder == null) {
            notifyPinUpdateFailure("Unable to update pinned sort mode: sidebar order not loaded")
            return
        }
        if (sessionGeneration != homeSessionGeneration.value) return
        val previous = currentLocalSidebarOrderFor(serverId) ?: loadedOrder
        if (previous.pinnedSortMode == mode.wireValue) return
        val previousMode = previous.pinnedSortMode
        val next = previous.copy(pinnedSortMode = mode.wireValue)
        val generation =
            beginSidebarOrderMutation(
                serverId = serverId,
                sentOrderSnapshot = next,
                updateFields = { fields, gen -> fields.copy(pinnedSortMode = gen) },
            )
        applySidebarOrderLocally(serverId = serverId, next = next)
        val request = SettingsServerSidebarOrderUpdateRequest(
            pinnedSortMode = mode.wireValue
        )
        runSidebarOrderMutation(serverId, sessionGeneration, generation, request) { result ->
            when (result) {
                is DataResult.Content ->
                    applyOrAdvanceSectionsVersionFromWriteResponse(serverId, sessionGeneration, generation, result.data)
                is DataResult.Empty -> Unit
                is DataResult.Error,
                is DataResult.NoPermission -> {
                    rollbackSidebarOrderFieldsIfLatest(serverId, sessionGeneration) { currentOrder, fields ->
                        if (fields.pinnedSortMode == generation) {
                            currentOrder.copy(pinnedSortMode = previousMode)
                        } else {
                            currentOrder
                        }
                    }
                    if (sessionGeneration == homeSessionGeneration.value) {
                        notifyPinUpdateFailure("Unable to update pinned sort mode", result.failureTraceIdOrNull())
                    }
                }
            }
        }
    }

    private suspend fun reorderSidebar(intent: SharedHomeIntent.ReorderSidebar) {
        val current = _state.value.content as? SharedHomeContentState.Content
        if (current == null) {
            notifyPinUpdateFailure("Unable to reorder sidebar: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val serverId = current.snapshot.server.id
        val accountId = current.snapshot.currentMember.id
        val loadedOrder = ensureSidebarOrderLoaded(serverId)
        if (loadedOrder == null) {
            notifyPinUpdateFailure("Unable to reorder sidebar: sidebar order not loaded")
            return
        }
        if (sessionGeneration != homeSessionGeneration.value) return
        val latestSnapshot =
            (_state.value.content as? SharedHomeContentState.Content)
                ?.takeIf { it.snapshot.server.id == serverId && it.snapshot.currentMember.id == accountId }
                ?.snapshot
                ?: contentByServer[serverId]
                    ?.takeIf { it.snapshot.currentMember.id == accountId }
                    ?.snapshot
                ?: current.snapshot
        val previous = currentLocalSidebarOrderFor(serverId) ?: loadedOrder
        // The External section's channels (web useSidebarDnd `isSidebarExternalSectionChannel`,
        // botiverse/slock #16042): joint and external channels and those connected to Slack.
        val jointChannelIds =
            latestSnapshot.channels
                .filter { it.isHomeExternalSectionChannel() }
                .map { it.threadId.value }
                .toSet()
        val knownChannelIds = latestSnapshot.channels.map { it.threadId.value }
        var next = previous
        if (intent.channelOrder != null) {
            val regularChannelIds = knownChannelIds.toSet() - jointChannelIds
            val cleanedOrder = intent.channelOrder.distinct().filter { it.isNotBlank() && it in regularChannelIds }
            if (cleanedOrder.isNotEmpty()) {
                val nextChannelOrder =
                    (cleanedOrder +
                        previous.channelOrder.filterNot { it in regularChannelIds } +
                        knownChannelIds.filterNot { it in cleanedOrder || it in previous.channelOrder })
                        .distinct()
                if (nextChannelOrder != previous.channelOrder || RaftSidebarSortMode.fromWireValue(previous.channelSortMode) != RaftSidebarSortMode.Manual) {
                    next = next.copy(
                        channelOrder = nextChannelOrder,
                        channelSortMode = RaftSidebarSortMode.Manual.wireValue
                    )
                }
            }
        }
        if (intent.jointChannelOrder != null) {
            val cleanedJoint = intent.jointChannelOrder.distinct().filter { it.isNotBlank() && it in jointChannelIds }
            if (cleanedJoint.isNotEmpty()) {
                // Joint channels share channelOrder with regular channels; the
                // sections render separately, so only the relative joint order
                // inside channelOrder matters.
                val nextChannelOrder =
                    (next.channelOrder.filterNot { it in jointChannelIds } + cleanedJoint +
                        jointChannelIds.filterNot { it in cleanedJoint })
                        .distinct()
                if (nextChannelOrder != next.channelOrder || RaftSidebarSortMode.fromWireValue(previous.jointChannelSortMode) != RaftSidebarSortMode.Manual) {
                    // Web keeps a separate Joint Channels sort mode; a manual
                    // joint reorder flips only that one.
                    next = next.copy(
                        channelOrder = nextChannelOrder,
                        jointChannelSortMode = RaftSidebarSortMode.Manual.wireValue
                    )
                }
            }
        }
        if (intent.dmOrder != null) {
            val knownDmIds = latestSnapshot.directMessages.map { it.threadId.value }.toSet()
            val cleanedDms = intent.dmOrder.distinct().filter { it.isNotBlank() && it in knownDmIds }
            if (cleanedDms.isNotEmpty()) {
                val nextDmOrder =
                    (cleanedDms + previous.dmOrder.filterNot { it in cleanedDms }).distinct()
                if (nextDmOrder != previous.dmOrder || RaftSidebarSortMode.fromWireValue(previous.dmSortMode) != RaftSidebarSortMode.Manual) {
                    next = next.copy(
                        dmOrder = nextDmOrder,
                        dmSortMode = RaftSidebarSortMode.Manual.wireValue
                    )
                }
            }
        }
        if (intent.pinnedOrder != null) {
            // The sort sheet orders the rows the Pinned section renders, keyed by row id: a
            // channel's id, but a pinned agent/human is a typed `{kind, id: memberId}` ref
            // whose row is its DM conversation (row id = the DM channel id) — or the member
            // itself while no DM exists. Resolve every row id back to its pinned ref
            // (web Sidebar.tsx resolvePinnedRefFromDragId) so DM rows keep their place
            // instead of being dropped and re-appended in their old order.
            val currentPinned = previous.typedPinnedOrLegacy()
            val requestedPinned =
                intent.pinnedOrder
                    .mapNotNull { rowId -> latestSnapshot.resolvePinnedRefForRow(rowId, currentPinned) }
                    .distinct()
            if (requestedPinned.isNotEmpty()) {
                val nextPinned = requestedPinned + currentPinned.filterNot { it in requestedPinned }
                if (nextPinned != currentPinned || RaftSidebarSortMode.fromWireValue(previous.pinnedSortMode) != RaftSidebarSortMode.Manual) {
                    next = next.withCanonicalTypedPinned(nextPinned)
                        .copy(pinnedSortMode = RaftSidebarSortMode.Manual.wireValue)
                }
            }
        }
        if (next == previous) return
        val changedChannelOrder = next.channelOrder != previous.channelOrder
        val changedChannelSort = changedChannelOrder || next.channelSortMode != previous.channelSortMode
        val changedJointSort = next.jointChannelSortMode != previous.jointChannelSortMode
        val changedDmOrder = next.dmOrder != previous.dmOrder
        val changedDmSort = changedDmOrder || next.dmSortMode != previous.dmSortMode
        val changedPinned = next.pinned != previous.pinned
        val changedPinnedSort = next.pinnedOrder != previous.pinnedOrder || next.pinnedSortMode != previous.pinnedSortMode
        val generation =
            beginSidebarOrderMutation(
                serverId = serverId,
                pinnedItems = if (changedPinned) next.typedPinnedOrLegacy() else emptyList(),
                sentPinnedList = if (changedPinned) next.typedPinnedOrLegacy() else null,
                sentOrderSnapshot = next,
                updateFields = { fields, gen ->
                    fields.copy(
                        channelOrder = if (changedChannelOrder) gen else fields.channelOrder,
                        channelSortMode = if (changedChannelSort) gen else fields.channelSortMode,
                        jointChannelSortMode = if (changedJointSort) gen else fields.jointChannelSortMode,
                        dmOrder = if (changedDmOrder) gen else fields.dmOrder,
                        dmSortMode = if (changedDmSort) gen else fields.dmSortMode,
                        pinnedOrder = if (changedPinned) gen else fields.pinnedOrder,
                        pinnedSortMode = if (changedPinnedSort) gen else fields.pinnedSortMode,
                    )
                },
            )
        applySidebarOrderLocally(serverId = serverId, next = next)
        val request = SettingsServerSidebarOrderUpdateRequest(
            channelOrder = next.channelOrder.takeIf { changedChannelOrder },
            channelSortMode = next.channelSortMode.takeIf { changedChannelSort },
            jointChannelSortMode = next.jointChannelSortMode.takeIf { changedJointSort },
            dmOrder = next.dmOrder.takeIf { changedDmOrder },
            dmSortMode = next.dmSortMode.takeIf { changedDmSort },
            pinned = next.pinned.takeIf { changedPinned },
            pinnedSortMode = next.pinnedSortMode.takeIf { changedPinnedSort }
        )
        runSidebarOrderMutation(serverId, sessionGeneration, generation, request) { result ->
            when (result) {
                is DataResult.Content ->
                    applyOrAdvanceSectionsVersionFromWriteResponse(serverId, sessionGeneration, generation, result.data)
                is DataResult.Empty -> Unit
                is DataResult.Error,
                is DataResult.NoPermission -> {
                    val lastSucceededPinnedGen =
                        synchronized(sidebarOrderStateLock) {
                            lastSucceededPinnedWriteGenByServer[serverId] ?: 0L
                        }
                    rollbackSidebarOrderFieldsIfLatest(serverId, sessionGeneration) { currentOrder, fields ->
                        var restored = currentOrder
                        if (changedChannelOrder && fields.channelOrder == generation) {
                            restored = restored.copy(channelOrder = previous.channelOrder)
                        }
                        if (changedChannelSort && fields.channelSortMode == generation) {
                            restored = restored.copy(channelSortMode = previous.channelSortMode)
                        }
                        if (changedJointSort && fields.jointChannelSortMode == generation) {
                            restored = restored.copy(jointChannelSortMode = previous.jointChannelSortMode)
                        }
                        if (changedDmOrder && fields.dmOrder == generation) {
                            restored = restored.copy(dmOrder = previous.dmOrder)
                        }
                        if (changedDmSort && fields.dmSortMode == generation) {
                            restored = restored.copy(dmSortMode = previous.dmSortMode)
                        }
                        if (
                            changedPinned &&
                                fields.pinnedOrder == generation &&
                                generation > lastSucceededPinnedGen &&
                                sidebarOrderGenerationFor(serverId) == generation
                        ) {
                            restored =
                                restored.copy(
                                    pinned = previous.pinned,
                                    pinnedChannelIds = previous.pinnedChannelIds,
                                    pinnedAgentIds = previous.pinnedAgentIds,
                                    pinnedOrder = previous.pinnedOrder,
                                )
                        }
                        if (changedPinnedSort && fields.pinnedSortMode == generation) {
                            restored = restored.copy(pinnedSortMode = previous.pinnedSortMode)
                        }
                        restored
                    }
                    if (sessionGeneration == homeSessionGeneration.value) {
                        notifyPinUpdateFailure("Unable to reorder sidebar", result.failureTraceIdOrNull())
                    }
                }
            }
        }
    }

    private suspend fun reorderServers(serverOrder: List<String>) {
        val previousSession = _state.value.content.sessionOrNull()
        if (previousSession == null) {
            notifyPinUpdateFailure("Unable to reorder servers: home not loaded")
            return
        }
        val optimisticSession = previousSession.withServerOrder(serverOrder)
        if (optimisticSession.servers == previousSession.servers) return
        applyHomeSessionLocally(optimisticSession)
        val optimisticOrder = optimisticSession.servers.map { it.id }
        diagnosticsLogger(
            "home_server_order_patch_start count=${optimisticOrder.size} " +
                "order=${optimisticOrder.serverOrderDiagnosticsValue()}"
        )
        when (val result = updateServerOrder(SettingsServerOrderUpdateRequest(optimisticOrder))) {
            is DataResult.Content -> {
                val savedSession = optimisticSession.withServerOrder(result.data.serverOrder)
                applyHomeSessionLocally(savedSession)
                diagnosticsLogger(
                    "home_server_order_patch_result result=content count=${result.data.serverOrder.size} " +
                        "order=${result.data.serverOrder.serverOrderDiagnosticsValue()}"
                )
            }
            is DataResult.Empty ->
                diagnosticsLogger("home_server_order_patch_result result=empty")
            is DataResult.Error,
            is DataResult.NoPermission -> {
                applyHomeSessionLocally(previousSession)
                diagnosticsLogger("home_server_order_patch_result result=error")
                notifyPinUpdateFailure("Unable to reorder servers", result.failureTraceIdOrNull())
            }
        }
    }

    private fun rollbackSidebarOrderFieldsIfLatest(
        serverId: ServerId,
        sessionGeneration: Long,
        restore: (SettingsServerSidebarOrderSnapshot, SidebarOrderFieldGenerations) -> SettingsServerSidebarOrderSnapshot,
    ) {
        val fields =
            synchronized(sidebarOrderStateLock) {
                if (sessionGeneration != homeSessionGeneration.value) return@synchronized null
                sidebarFieldGensByServer[serverId] ?: SidebarOrderFieldGenerations()
            } ?: return
        val currentOrder = currentLocalSidebarOrderFor(serverId) ?: return
        val restored = restore(currentOrder, fields)
        if (restored != currentOrder) {
            synchronized(sidebarOrderStateLock) {
                bumpSidebarPinChangeVersionLocked(serverId)
            }
            applySidebarOrderLocally(serverId = serverId, next = restored)
        }
    }

    private suspend fun setChannelSortMode(mode: RaftSidebarSortMode) {
        val serverId = (_state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id
        if (serverId == null) {
            notifyPinUpdateFailure("Unable to update channel sort mode: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val loadedOrder = ensureSidebarOrderLoaded(serverId)
        if (loadedOrder == null) {
            notifyPinUpdateFailure("Unable to update channel sort mode: sidebar order not loaded")
            return
        }
        if (sessionGeneration != homeSessionGeneration.value) return
        val previous = currentLocalSidebarOrderFor(serverId) ?: loadedOrder
        if (previous.channelSortMode == mode.wireValue) return
        val previousMode = previous.channelSortMode
        val next = previous.copy(channelSortMode = mode.wireValue)
        val generation =
            beginSidebarOrderMutation(
                serverId = serverId,
                sentOrderSnapshot = next,
                updateFields = { fields, gen -> fields.copy(channelSortMode = gen) },
            )
        applySidebarOrderLocally(serverId = serverId, next = next)
        val request = SettingsServerSidebarOrderUpdateRequest(channelSortMode = next.channelSortMode)
        runSidebarOrderMutation(serverId, sessionGeneration, generation, request) { result ->
            when (result) {
                is DataResult.Content ->
                    applyOrAdvanceSectionsVersionFromWriteResponse(serverId, sessionGeneration, generation, result.data)
                is DataResult.Empty -> Unit
                is DataResult.Error,
                is DataResult.NoPermission -> {
                    rollbackSidebarOrderFieldsIfLatest(serverId, sessionGeneration) { currentOrder, fields ->
                        if (fields.channelSortMode == generation) {
                            currentOrder.copy(channelSortMode = previousMode)
                        } else {
                            currentOrder
                        }
                    }
                    if (sessionGeneration == homeSessionGeneration.value) {
                        notifyPinUpdateFailure("Unable to update channel sort mode", result.failureTraceIdOrNull())
                    }
                }
            }
        }
    }

    private suspend fun setJointChannelSortMode(mode: RaftSidebarSortMode) {
        val serverId = (_state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id
        if (serverId == null) {
            notifyPinUpdateFailure("Unable to update joint channel sort mode: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val loadedOrder = ensureSidebarOrderLoaded(serverId)
        if (loadedOrder == null) {
            notifyPinUpdateFailure("Unable to update joint channel sort mode: sidebar order not loaded")
            return
        }
        if (sessionGeneration != homeSessionGeneration.value) return
        val previous = currentLocalSidebarOrderFor(serverId) ?: loadedOrder
        if (previous.jointChannelSortMode == mode.wireValue) return
        val previousMode = previous.jointChannelSortMode
        val next = previous.copy(jointChannelSortMode = mode.wireValue)
        val generation =
            beginSidebarOrderMutation(
                serverId = serverId,
                sentOrderSnapshot = next,
                updateFields = { fields, gen -> fields.copy(jointChannelSortMode = gen) },
            )
        applySidebarOrderLocally(serverId = serverId, next = next)
        val request = SettingsServerSidebarOrderUpdateRequest(jointChannelSortMode = next.jointChannelSortMode)
        runSidebarOrderMutation(serverId, sessionGeneration, generation, request) { result ->
            when (result) {
                is DataResult.Content ->
                    applyOrAdvanceSectionsVersionFromWriteResponse(serverId, sessionGeneration, generation, result.data)
                is DataResult.Empty -> Unit
                is DataResult.Error,
                is DataResult.NoPermission -> {
                    rollbackSidebarOrderFieldsIfLatest(serverId, sessionGeneration) { currentOrder, fields ->
                        if (fields.jointChannelSortMode == generation) {
                            currentOrder.copy(jointChannelSortMode = previousMode)
                        } else {
                            currentOrder
                        }
                    }
                    if (sessionGeneration == homeSessionGeneration.value) {
                        notifyPinUpdateFailure("Unable to update joint channel sort mode", result.failureTraceIdOrNull())
                    }
                }
            }
        }
    }

    // task #512: custom-section mutations (web channel-sections port). All of
    // them follow the setChannelSortMode pattern — optimistic local apply,
    // PATCH, rollback + toast on failure — with two section-specific rules
    // from web serverStore.updateSidebarOrder: the PATCH carries the OCC
    // sectionsVersion, and a 409 reloads the sidebar order instead of
    // rolling back to the (by definition stale) previous snapshot. Section
    // mutations serialize on sidebarSectionsMutex so back-to-back edits PATCH
    // with the version confirmed by the previous response (web's per-server
    // update queue).
    private val sidebarSectionsMutex = Mutex()

    private suspend fun reloadSidebarOrderAfterConflict(
        serverId: ServerId,
        sessionGeneration: Long = homeSessionGeneration.value,
    ) {
        sidebarOrderMutex.withLock {
            if (sessionGeneration != homeSessionGeneration.value) return@withLock
            val (canStartNow, reloadStartGen) =
                synchronized(sidebarOrderStateLock) {
                    val inFlight = (sidebarOrderMutationsInFlightByServer[serverId] ?: 0) > 0
                    if (inFlight) {
                        pendingConflictReloadServers.add(serverId)
                    }
                    (!inFlight) to (sidebarOrderGenerationByServer[serverId] ?: 0L)
                }
            if (!canStartNow) return@withLock
            when (val result = loadSidebarOrder(serverId)) {
                is DataResult.Content -> {
                    val shouldApply =
                        synchronized(sidebarOrderStateLock) {
                            if (sessionGeneration != homeSessionGeneration.value) {
                                false
                            } else if ((sidebarOrderMutationsInFlightByServer[serverId] ?: 0) > 0) {
                                pendingConflictReloadServers.add(serverId)
                                false
                            } else if ((sidebarOrderGenerationByServer[serverId] ?: 0L) != reloadStartGen) {
                                false
                            } else {
                                bumpSidebarPinChangeVersionLocked(serverId)
                                true
                            }
                        }
                    if (shouldApply) {
                        applySidebarOrderLocally(serverId = serverId, next = result.data)
                    }
                }
                is DataResult.Empty,
                is DataResult.Error,
                is DataResult.NoPermission -> Unit
            }
        }
    }

    private suspend fun mutateSidebarSections(
        failureMessage: String,
        mutate: (SettingsServerSidebarOrderSnapshot) -> SettingsServerSidebarOrderSnapshot?
    ) {
        val content = _state.value.content as? SharedHomeContentState.Content
        val serverId = content?.snapshot?.server?.id
        if (serverId == null) {
            notifyPinUpdateFailure("$failureMessage: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        sidebarSectionsMutex.withLock {
            val loadedOrder = ensureSidebarOrderLoaded(serverId)
            if (loadedOrder == null) {
                notifyPinUpdateFailure("$failureMessage: sidebar order not loaded")
                return@withLock
            }
            if (sessionGeneration != homeSessionGeneration.value) return@withLock
            val previous = currentLocalSidebarOrderFor(serverId) ?: loadedOrder
            val next = mutate(previous) ?: return@withLock
            val changedPinnedItems =
                (previous.typedPinnedOrLegacy().toSet() subtract next.typedPinnedOrLegacy().toSet()) +
                    (next.typedPinnedOrLegacy().toSet() subtract previous.typedPinnedOrLegacy().toSet())
            val generation =
                beginSidebarOrderMutation(
                    serverId = serverId,
                    pinnedItems = changedPinnedItems,
                    sentPinnedList = if (changedPinnedItems.isNotEmpty()) next.typedPinnedOrLegacy() else null,
                    sentOrderSnapshot = next,
                    updateFields = { fields, gen ->
                        fields.copy(
                            sections = gen,
                            pinnedOrder = if (changedPinnedItems.isNotEmpty()) gen else fields.pinnedOrder,
                        )
                    },
                )
            applySidebarOrderLocally(serverId = serverId, next = next)
            val request =
                SettingsServerSidebarOrderUpdateRequest(
                    customSections = next.customSections,
                    sectionOrder = next.sectionOrder,
                    sectionPlacements = next.sectionPlacements,
                    sectionsVersion = previous.sectionsVersion,
                    // MoveConversationToSection also unpins (web parity); when the
                    // mutation changed the pinned list the PATCH must carry it or
                    // the server keeps the conversation pinned.
                    pinned = next.pinned.takeIf { it != previous.pinned }
                )
            runSidebarOrderMutation(serverId, sessionGeneration, generation, request) { result ->
                when (result) {
                    is DataResult.Content ->
                        applyOrAdvanceSectionsVersionFromWriteResponse(serverId, sessionGeneration, generation, result.data)
                    is DataResult.Empty -> Unit
                    is DataResult.Error -> {
                        if (result.error.code == "http_409") {
                            markConflictReloadPending(serverId, sessionGeneration)
                        } else {
                            rollbackSidebarSectionsIfLatest(
                                serverId = serverId,
                                sessionGeneration = sessionGeneration,
                                generation = generation,
                                previous = previous,
                                pinnedChanged = changedPinnedItems.isNotEmpty(),
                            )
                            if (sessionGeneration == homeSessionGeneration.value) {
                                notifyPinUpdateFailure(failureMessage, result.error.traceId)
                            }
                        }
                    }
                    is DataResult.NoPermission -> {
                        rollbackSidebarSectionsIfLatest(
                            serverId = serverId,
                            sessionGeneration = sessionGeneration,
                            generation = generation,
                            previous = previous,
                            pinnedChanged = changedPinnedItems.isNotEmpty(),
                        )
                        if (sessionGeneration == homeSessionGeneration.value) {
                            notifyPinUpdateFailure(failureMessage, result.blocker.traceId)
                        }
                    }
                }
            }
        }
    }

    private fun rollbackSidebarSectionsIfLatest(
        serverId: ServerId,
        sessionGeneration: Long,
        generation: Long,
        previous: SettingsServerSidebarOrderSnapshot,
        pinnedChanged: Boolean,
    ) {
        val lastSucceededPinnedGen =
            synchronized(sidebarOrderStateLock) {
                lastSucceededPinnedWriteGenByServer[serverId] ?: 0L
            }
        rollbackSidebarOrderFieldsIfLatest(serverId, sessionGeneration) { currentOrder, fields ->
            if (fields.sections != generation) return@rollbackSidebarOrderFieldsIfLatest currentOrder
            val withSections =
                currentOrder.copy(
                    customSections = previous.customSections,
                    sectionOrder = previous.sectionOrder,
                    sectionPlacements = previous.sectionPlacements,
                )
            if (
                pinnedChanged &&
                    fields.pinnedOrder == generation &&
                    generation > lastSucceededPinnedGen &&
                    sidebarOrderGenerationFor(serverId) == generation
            ) {
                withSections.copy(
                    pinned = previous.pinned,
                    pinnedChannelIds = previous.pinnedChannelIds,
                    pinnedAgentIds = previous.pinnedAgentIds,
                    pinnedOrder = previous.pinnedOrder,
                )
            } else {
                withSections
            }
        }
    }

    /**
     * Web parity (Sidebar.tsx createCustomSection): the section is inserted
     * before [insertBeforeSectionId] (the section whose menu opened the
     * dialog) or appended, and the row whose menu opened it is moved straight
     * into the new section in the same PATCH.
     */
    private suspend fun createSidebarSection(
        name: String,
        emoji: String?,
        moveConversationId: String?,
        moveConversationIds: List<String> = emptyList(),
        insertBeforeSectionId: String?,
        newSectionId: String? = null,
    ) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return
        val trimmedEmoji = emoji?.trim()?.takeIf { it.isNotEmpty() }
        val snapshot = (_state.value.content as? SharedHomeContentState.Content)?.snapshot
        val idsToMove =
            buildList {
                moveConversationId?.takeIf { it.isNotBlank() }?.let(::add)
                moveConversationIds.forEach { id -> if (id.isNotBlank() && id !in this) add(id) }
            }
        mutateSidebarSections("Unable to create section") { previous ->
            val resolvedSectionId = newSectionId?.trim()?.takeIf { it.isNotEmpty() } ?: newSidebarSectionId()
            val section =
                SettingsServerSidebarCustomSection(
                    id = resolvedSectionId,
                    name = trimmedName,
                    emoji = trimmedEmoji,
                    sortMode = RaftSidebarSortMode.Manual.wireValue
                )
            val created =
                previous.copy(
                    customSections = previous.customSections + section,
                    sectionOrder =
                        insertSidebarSectionIntoOrder(
                            order = previous.sectionOrder,
                            customSections = previous.customSections,
                            sectionId = section.id,
                            insertBeforeSectionId = insertBeforeSectionId
                        )
                )
            if (idsToMove.isNotEmpty() && snapshot != null) {
                idsToMove.fold(created) { acc, conversationId ->
                    acc.withConversationInSection(snapshot, conversationId, section.id)
                }
            } else {
                created
            }
        }
    }

    private suspend fun bulkMoveSidebarItems(
        entries: List<SidebarBulkMoveEntry>,
        target: SidebarBulkMoveTarget,
    ) {
        if (entries.isEmpty()) return
        mutateSidebarSections("Unable to move selected conversations") { previous ->
            if (target is SidebarBulkMoveTarget.Custom && previous.customSections.none { it.id == target.sectionId }) {
                return@mutateSidebarSections null
            }
            val currentState =
                SidebarBulkMoveState(
                    sectionPlacements = previous.sectionPlacements,
                    pinned = previous.typedPinnedOrLegacy(),
                )
            val result = sidebarBulkMoveUpdate(currentState, entries, target)
            if (result.moved.isEmpty()) return@mutateSidebarSections null
            val withPinned =
                if (result.pinnedChanged) {
                    previous.withCanonicalTypedPinned(result.next.pinned)
                } else {
                    previous
                }
            withPinned.copy(sectionPlacements = result.next.sectionPlacements)
        }
    }

    private suspend fun placeNewChannelInSidebar(
        channelId: String,
        target: SidebarBulkMoveTarget,
    ) {
        if (channelId.isBlank() || target == SidebarBulkMoveTarget.Home) return
        mutateSidebarSections("Unable to place channel in sidebar") { previous ->
            val currentState =
                SidebarBulkMoveState(
                    sectionPlacements = previous.sectionPlacements,
                    pinned = previous.typedPinnedOrLegacy(),
                )
            val updated =
                newChannelSidebarPlacementUpdate(
                    state = currentState,
                    customSections = previous.customSections,
                    channelId = channelId,
                    target = target,
                ) ?: return@mutateSidebarSections null
            val withPinned =
                if (updated.pinned != currentState.pinned) {
                    previous.withCanonicalTypedPinned(updated.pinned)
                } else {
                    previous
                }
            withPinned.copy(sectionPlacements = updated.sectionPlacements)
        }
    }

    private suspend fun undoBulkMoveSidebarItems(
        undo: List<SidebarBulkMoveUndoEntry>,
        removeEmptySectionId: String? = null,
        expectedServerId: String? = null,
    ) {
        if (undo.isEmpty() && removeEmptySectionId == null) return
        val currentServerId = (_state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id?.value
        if (expectedServerId != null && currentServerId != expectedServerId) return
        mutateSidebarSections("Unable to undo move") { previous ->
            val currentState =
                SidebarBulkMoveState(
                    sectionPlacements = previous.sectionPlacements,
                    pinned = previous.typedPinnedOrLegacy(),
                )
            val restored = sidebarBulkMoveUndoUpdate(currentState, undo)
            val dropSection =
                removeEmptySectionId != null &&
                    restored.sectionPlacements.none { it.sectionId == removeEmptySectionId }
            val nextCustom =
                if (dropSection) {
                    previous.customSections.filterNot { it.id == removeEmptySectionId }
                } else {
                    previous.customSections
                }
            val nextOrder =
                if (dropSection) {
                    previous.sectionOrder.filterNot { it == removeEmptySectionId }
                } else {
                    previous.sectionOrder
                }
            previous
                .withCanonicalTypedPinned(restored.pinned)
                .copy(
                    customSections = nextCustom,
                    sectionOrder = nextOrder,
                    sectionPlacements = restored.sectionPlacements,
                )
        }
    }

    private suspend fun renameSidebarSection(sectionId: String, name: String, emoji: String?) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return
        val trimmedEmoji = emoji?.trim()?.takeIf { it.isNotEmpty() }
        mutateSidebarSections("Unable to rename section") { previous ->
            val section = previous.customSections.firstOrNull { it.id == sectionId } ?: return@mutateSidebarSections null
            if (section.name == trimmedName && section.emoji == trimmedEmoji) return@mutateSidebarSections null
            previous.copy(
                customSections =
                    previous.customSections.map { candidate ->
                        if (candidate.id == sectionId) candidate.copy(name = trimmedName, emoji = trimmedEmoji) else candidate
                    }
            )
        }
    }

    private suspend fun deleteSidebarSection(sectionId: String) {
        mutateSidebarSections("Unable to delete section") { previous ->
            if (previous.customSections.none { it.id == sectionId }) return@mutateSidebarSections null
            previous.copy(
                customSections = previous.customSections.filterNot { it.id == sectionId },
                sectionOrder = previous.sectionOrder.filter { it != sectionId },
                sectionPlacements = previous.sectionPlacements.filterNot { it.sectionId == sectionId }
            )
        }
    }

    private suspend fun setSidebarSectionSortMode(sectionId: String, mode: RaftSidebarSortMode) {
        mutateSidebarSections("Unable to update section sort mode") { previous ->
            val section = previous.customSections.firstOrNull { it.id == sectionId } ?: return@mutateSidebarSections null
            if (section.sortMode == mode.wireValue) return@mutateSidebarSections null
            previous.copy(
                customSections =
                    previous.customSections.map { candidate ->
                        if (candidate.id == sectionId) candidate.copy(sortMode = mode.wireValue) else candidate
                    }
            )
        }
    }

    private suspend fun moveConversationToSection(conversationId: String, sectionId: String?) {
        val snapshot = (_state.value.content as? SharedHomeContentState.Content)?.snapshot
        if (snapshot == null) {
            notifyPinUpdateFailure("Unable to move conversation to section: home not loaded")
            return
        }
        mutateSidebarSections("Unable to move conversation to section") { previous ->
            if (sectionId != null && previous.customSections.none { it.id == sectionId }) return@mutateSidebarSections null
            val moved = previous.withConversationInSection(snapshot, conversationId, sectionId)
            if (moved == previous) null else moved
        }
    }

    private suspend fun markConversationRead(conversationId: String) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val target = current?.snapshot?.findHomeConversation(conversationId)
        if (current == null || target == null) {
            notifyPinUpdateFailure("Unable to mark conversation read: home not loaded")
            return
        }
        // A mention-only row (count 0, web `mentionFlags`) is still worth a read: it clears the @.
        // So is a row marked unread with no count (botiverse/slock #11795): the read clears the mark.
        val marked = current.snapshot.isConversationMarkedUnread(conversationId)
        if (target.unreadCount <= 0 && target.mentionCount <= 0 && !marked) return
        val coordinator = readReceiptCoordinator
        val owner =
            readReceiptOwnerFactory?.invoke(
                current.snapshot.server.id.value,
                current.snapshot.currentMember.id.value
            )
        if (coordinator != null && owner != null) {
            val channelId = target.messageStreamChannelId()
            val knownSeq =
                listOfNotNull(target.lastMessageSeq, current.snapshot.unreadLatestActivitySeqs[channelId.value]).maxOrNull()
            applyReadReceiptPrediction(coordinator.markReadAll(owner, channelId, knownSeq))
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val serverId = current.snapshot.server.id
        val accountId = current.snapshot.currentMember.id
        val channelId = target.messageStreamChannelId()
        val cleared =
            HomeConversationReadAllClear(
                conversationId = conversationId,
                unreadCount = target.unreadCount,
                mentionCount = target.mentionCount,
                firstUnreadMessageId = target.firstUnreadMessageId,
                threads =
                    current.snapshot.followedThreadUnread[conversationId]
                        ?.let { mapOf(conversationId to it) }
                        .orEmpty(),
                markedUnread = marked,
                hasNew = target.hasNewIn(current.snapshot.newMessageIds),
            )
        applyHomeSnapshotLocally { it.withConversationUnread(conversationId, 0) }
        when (val result = markChannelReadAll(channelId)) {
            is DataResult.Content,
            is DataResult.Empty -> Unit
            is DataResult.Error,
            is DataResult.NoPermission -> {
                applyServerScopedHomeSnapshotDelta(sessionGeneration, serverId, accountId) { snapshot ->
                    snapshot.withConversationReadAllRestored(cleared)
                }
                if (sessionGeneration == homeSessionGeneration.value) {
                    notifyPinUpdateFailure("Unable to mark conversation read", result.failureTraceIdOrNull())
                }
            }
        }
    }

    @RaftCoreInternalApi fun applyReadReceiptPrediction(prediction: ReadReceiptPrediction) {
        scope.raftRunOnStoreScope {
            applyReadReceiptPredictionOnStore(prediction)
        }
    }

    private fun applyReadReceiptPredictionOnStore(prediction: ReadReceiptPrediction) {
        synchronized(readProjectionOwnerLock) {
            onReadReceiptPredictionOwnerEntered()
            val current = _state.value.content as? SharedHomeContentState.Content ?: return@synchronized
            if (!current.snapshot.matchesReadReceiptOwner(prediction.owner)) return@synchronized
            val previousRevision = readPredictionRevisions[prediction.channelId]
            if (previousRevision != null && previousRevision >= prediction.revision) return@synchronized
            readPredictionRevisions = readPredictionRevisions + (prediction.channelId to prediction.revision)
            applyHomeSnapshotLocally(
                transform = { snapshot ->
                    snapshot.withConversationUnread(prediction.channelId.value, 0)
                },
                intentOverride = SharedHomeIntent.ApplyReadReceiptPrediction(prediction)
            )
        }
    }

    @RaftCoreInternalApi fun handleReadReceiptFailure(request: ReadReceiptRequest) {
        scope.raftRunOnStoreScope {
            handleReadReceiptFailureOnStore(request)
        }
    }

    private fun handleReadReceiptFailureOnStore(request: ReadReceiptRequest) {
        val shouldRefresh =
            synchronized(readProjectionOwnerLock) {
                val current = _state.value.content as? SharedHomeContentState.Content ?: return@synchronized false
                if (!current.snapshot.matchesReadReceiptOwner(request.owner)) return@synchronized false
                if (readPredictionRevisions[request.channelId] != request.revision) return@synchronized false
                readPredictionRevisions = readPredictionRevisions - request.channelId
                true
            }
        if (shouldRefresh) dispatch(SharedHomeIntent.Refresh)
    }

    @RaftCoreInternalApi fun hydrateDirectMessagePreview(intent: SharedHomeIntent.HydrateDirectMessagePreview) {
        scope.raftRunOnStoreScope {
            hydrateDirectMessagePreviewOnStore(intent)
        }
    }

    private fun hydrateDirectMessagePreviewOnStore(intent: SharedHomeIntent.HydrateDirectMessagePreview) {
        val current = _state.value.content as? SharedHomeContentState.Content ?: return
        if (current.snapshot.server.id != intent.serverId) return
        if (intent.accountId.isNotBlank() && current.snapshot.currentMember.id.value != intent.accountId) return

        applyHomeSnapshotLocally(intentOverride = intent) { snapshot ->
            if (snapshot.server.id != intent.serverId) return@applyHomeSnapshotLocally snapshot
            if (intent.accountId.isNotBlank() && snapshot.currentMember.id.value != intent.accountId) return@applyHomeSnapshotLocally snapshot
            val targetDm = snapshot.directMessages.firstOrNull { it.matchesHomeConversation(intent.channelId.value) }
                ?: return@applyHomeSnapshotLocally snapshot

            if (!targetDm.lastMessagePreview.isNullOrBlank()) {
                return@applyHomeSnapshotLocally snapshot
            }

            val updatedDm = targetDm.copy(
                lastMessagePreview = intent.preview?.takeIf { it.isNotBlank() },
                lastMessageSenderName = intent.senderName?.takeIf { it.isNotBlank() },
                lastMessageAt = targetDm.lastMessageAt ?: intent.lastMessageAt,
                lastMessageId = targetDm.lastMessageId ?: intent.lastMessageId,
            )

            snapshot.copy(
                directMessages = snapshot.directMessages.map { row ->
                    if (row.matchesHomeConversation(intent.channelId.value)) updatedDm else row
                }
            )
        }
    }

    /**
     * Synchronous Sync Core local-write projection into Home (`dm:@artin:#189`).
     *
     * Projects top-level optimistic sends (0ms preview + unread clear), HTTP 200 confirmed sends
     * (canonical `id` + `seq` + row guard), cancelled/dismissed send rollbacks, and local edits,
     * retractions, or delete-for-me mutations onto the matching `(serverId, principalId)` Home
     * snapshot — whether it is currently active or cached in [contentByServer].
     */
    @RaftCoreInternalApi fun applyLocalMessageWrite(write: SyncCoreLocalMessageWrite) {
        scope.raftRunOnStoreScope {
            synchronized(readProjectionOwnerLock) {
                applyLocalMessageWriteLocked(write)
            }
        }
    }

    private fun applyLocalMessageWriteLocked(write: SyncCoreLocalMessageWrite) {
        val targetServerId = ServerId(write.owner.serverId)
        val principalId = write.owner.principalId
        val currentState = _state.value
        val activeContent =
            (currentState.content as? SharedHomeContentState.Content)?.takeIf {
                it.baseSnapshot.server.id == targetServerId &&
                    it.baseSnapshot.currentMember.id.value == principalId
            }
        val cachedContent =
            contentByServer[targetServerId]?.takeIf {
                it.baseSnapshot.server.id == targetServerId &&
                    it.baseSnapshot.currentMember.id.value == principalId
            }
        val primaryContent = activeContent ?: cachedContent ?: return
        val baselineKey = HomeOptimisticRowBaselineKey(targetServerId, write.streamChannelId)
        var markHomeDirty = false
        var recordGuards = false

        val transform: (HomeSnapshot) -> HomeSnapshot =
            when (write) {
                is SyncCoreLocalMessageWrite.OptimisticSendStaged -> {
                    // Reply-thread sends do not replace top-level channel/DM previews.
                    if (write.parentMessageId != null) return
                    val currentRow = primaryContent.baseSnapshot.findTopLevelConversationRow(write.streamChannelId)
                        ?: return
                    val baselines = localOptimisticRowBaselines.getOrPut(baselineKey) { linkedMapOf() }
                    baselines[write.localMessageId] =
                        HomeOptimisticRowBaseline(
                            localMessageId = write.localMessageId,
                            lastMessageId = currentRow.lastMessageId,
                            lastMessageSeq = currentRow.lastMessageSeq,
                            lastMessagePreview = currentRow.lastMessagePreview,
                            lastMessageAt = currentRow.lastMessageAt,
                            lastMessageSenderName = currentRow.lastMessageSenderName,
                        )
                    val senderName =
                        write.author.displayName.ifBlank { write.author.handle }.ifBlank { null }
                    val optimisticTransform: (HomeSnapshot) -> HomeSnapshot = { snapshot ->
                        snapshot
                            .withLocalOptimisticPreview(
                                streamChannelId = write.streamChannelId,
                                localMessageId = MessageId(write.localMessageId),
                                preview = write.body,
                                timestampLabel = write.timestampLabel,
                                senderName = senderName,
                            )
                            .withConversationUnread(write.streamChannelId.value, 0)
                    }
                    optimisticTransform
                }

                is SyncCoreLocalMessageWrite.SendConfirmed -> {
                    if (write.parentMessageId != null) return
                    localOptimisticRowBaselines.remove(baselineKey)
                    recordGuards = true
                    val patch =
                        HomeRealtimeMessagePatch(
                            messages = listOf(write.message),
                            incrementUnread = true,
                        )
                    val confirmedTransform: (HomeSnapshot) -> HomeSnapshot = { snapshot ->
                        snapshot
                            .withRealtimeMessages(
                                patch = patch,
                                activeConversationId = write.streamChannelId.value,
                            )
                            .withConversationUnread(write.streamChannelId.value, 0)
                    }
                    confirmedTransform
                }

                is SyncCoreLocalMessageWrite.OptimisticSendReverted -> {
                    val baselines = localOptimisticRowBaselines[baselineKey]
                    val baseline = baselines?.remove(write.localMessageId)
                    if (baselines != null && baselines.isEmpty()) {
                        localOptimisticRowBaselines.remove(baselineKey)
                    }
                    if (baseline == null) return
                    val revertTransform: (HomeSnapshot) -> HomeSnapshot = { snapshot ->
                        snapshot.withRevertedLocalOptimisticPreview(
                            streamChannelId = write.streamChannelId,
                            localMessageId = write.localMessageId,
                            baseline = baseline,
                        )
                    }
                    revertTransform
                }

                is SyncCoreLocalMessageWrite.MessageEdited -> {
                    val editTransform: (HomeSnapshot) -> HomeSnapshot = { snapshot ->
                        snapshot.withLocalLatestMessagePreviewPatch(
                            streamChannelId = write.streamChannelId,
                            messageId = write.messageId,
                            nextPreview = write.body,
                        )
                    }
                    editTransform
                }

                is SyncCoreLocalMessageWrite.MessageRetracted -> {
                    val retractTransform: (HomeSnapshot) -> HomeSnapshot = { snapshot ->
                        snapshot.withLocalLatestMessagePreviewPatch(
                            streamChannelId = write.streamChannelId,
                            messageId = write.messageId,
                            nextPreview = write.tombstoneBody,
                        )
                    }
                    retractTransform
                }

                is SyncCoreLocalMessageWrite.MessageHiddenForMe -> {
                    markHomeDirty = true
                    val hideTransform: (HomeSnapshot) -> HomeSnapshot = { snapshot ->
                        snapshot.withLocalLatestMessagePreviewPatch(
                            streamChannelId = write.streamChannelId,
                            messageId = write.messageId,
                            nextPreview = null,
                        )
                    }
                    hideTransform
                }

                is SyncCoreLocalMessageWrite.ActionCardUpdated -> return
            }

        fun transformContent(content: SharedHomeContentState.Content): SharedHomeContentState.Content? {
            val nextSnapshot = transform(content.snapshot)
            val nextBaseSnapshot = transform(content.baseSnapshot)
            if (nextSnapshot == content.snapshot && nextBaseSnapshot == content.baseSnapshot) return null
            if (recordGuards) {
                recordRealtimeRowGuards(
                    targetServerId,
                    nextBaseSnapshot.rowsWithNewerMessageThan(content.baseSnapshot),
                )
            }
            return content.copy(
                snapshot = nextSnapshot,
                baseSnapshot = nextBaseSnapshot,
            )
        }

        val nextActiveContent = activeContent?.let(::transformContent)
        val nextCachedContent =
            when {
                nextActiveContent != null -> nextActiveContent
                cachedContent != null -> transformContent(cachedContent)
                else -> null
            }
        if (nextCachedContent != null) {
            contentByServer[targetServerId] = nextCachedContent
        }
        val existingDrawerSection = currentState.serverDrawer.sections[targetServerId]
        val nextDrawerContent =
            when {
                existingDrawerSection?.content == null -> null
                nextCachedContent != null -> nextCachedContent
                else -> transformContent(existingDrawerSection.content)
            }
        val nextServerDrawer =
            if (existingDrawerSection != null && nextDrawerContent != null && nextDrawerContent != existingDrawerSection.content) {
                val updatedSection = existingDrawerSection.copy(content = nextDrawerContent)
                currentState.serverDrawer.copy(
                    sections = currentState.serverDrawer.sections + (targetServerId to updatedSection),
                )
            } else {
                currentState.serverDrawer
            }

        if (nextActiveContent != null) {
            updateConversationIdentity(nextActiveContent.baseSnapshot)
            beforeRealtimeHomeStateCommit()
            reduceState(
                currentState.copy(
                    content = nextActiveContent,
                    serverDrawer = nextServerDrawer,
                    serverUnreadCounts = nextActiveContent.baseSnapshot.serverUnreadCounts,
                    appBadgeCount =
                        snapshotToBadgeCount(
                            snapshot = nextActiveContent.baseSnapshot,
                            selectedServerId = nextActiveContent.baseSnapshot.server.id,
                            isStale = false,
                            nowMillis = nowMillis,
                        ),
                    homeRealtimeDirty = currentState.homeRealtimeDirty || markHomeDirty,
                ),
            )
        } else if (nextServerDrawer != currentState.serverDrawer) {
            reduceState(currentState.copy(serverDrawer = nextServerDrawer))
        }
    }

    /**
     * Synchronous Sync Core ViewerState local-write projection into Home (`dm:@artin:#191`).
     *
     * Projects cross-surface `MarkedUnread` (from Activity/Thread), `MarkedDone` (from Activity),
     * and `ThreadFollowChanged` onto the matching `(serverId, principalId)` Home snapshot across
     * active state and cached [contentByServer].
     */
    @RaftCoreInternalApi fun applyLocalViewerStateWrite(write: SyncCoreViewerStateWrite) {
        scope.raftRunOnStoreScope {
            applyLocalViewerStateWriteOnStore(write)
        }
    }

    private fun applyLocalViewerStateWriteOnStore(write: SyncCoreViewerStateWrite) {
        if (write is SyncCoreViewerStateWrite.ThreadFollowChanged) {
            if (write.following) {
                if (write.parentChannelId != null) {
                    dispatch(
                        SharedHomeIntent.NoteLoungeThreadFollowed(
                            serverId = write.owner.serverId,
                            parentChannelId = write.parentChannelId.value,
                            threadChannelId = write.channelId.value,
                        )
                    )
                } else if (write.taskId == null) {
                    val content = _state.value.content as? SharedHomeContentState.Content
                    if (content != null && content.baseSnapshot.server.id.value == write.owner.serverId) {
                        followedNotListedCoordinator.noteLocalThreadFollow(write.channelId.value)
                    }
                }
            }
            return
        }
        synchronized(readProjectionOwnerLock) {
            applyLocalViewerStateWriteLocked(write)
        }
    }

    private fun applyLocalViewerStateWriteLocked(write: SyncCoreViewerStateWrite) {
        val targetServerId = ServerId(write.owner.serverId)
        val principalId = write.owner.principalId
        val currentState = _state.value
        val activeContent =
            (currentState.content as? SharedHomeContentState.Content)?.takeIf {
                it.baseSnapshot.server.id == targetServerId &&
                    it.baseSnapshot.currentMember.id.value == principalId
            }
        val cachedContent =
            contentByServer[targetServerId]?.takeIf {
                it.baseSnapshot.server.id == targetServerId &&
                    it.baseSnapshot.currentMember.id.value == principalId
            }
        if (activeContent == null && cachedContent == null) return

        val transform: (HomeSnapshot) -> HomeSnapshot =
            when (write) {
                is SyncCoreViewerStateWrite.MarkedUnread -> {
                    if (write.source == SyncCoreViewerWriteSource.Home) return
                    val floorUnread = write.unreadCount.coerceAtLeast(1)
                    val markUnreadTransform: (HomeSnapshot) -> HomeSnapshot = { snapshot ->
                        val existing = snapshot.findTopLevelConversationRow(write.channelId)
                        when {
                            existing == null -> snapshot
                            write.markedUnread ->
                                snapshot.copy(markedUnreadIds = snapshot.markedUnreadIds + write.channelId.value)
                            else ->
                                snapshot.withConversationUnread(
                                    write.channelId.value,
                                    maxOf(existing.unreadCount, floorUnread),
                                )
                        }
                    }
                    markUnreadTransform
                }

                is SyncCoreViewerStateWrite.MarkedDone -> {
                    val markDoneTransform: (HomeSnapshot) -> HomeSnapshot = { snapshot ->
                        val cleared = snapshot.withConversationUnread(write.channelId.value, 0)
                        cleared.copy(markedUnreadIds = cleared.markedUnreadIds - write.channelId.value)
                    }
                    markDoneTransform
                }

                is SyncCoreViewerStateWrite.ReadPredicted,
                is SyncCoreViewerStateWrite.ReadAcknowledged,
                is SyncCoreViewerStateWrite.ReadFailed,
                is SyncCoreViewerStateWrite.ThreadFollowChanged -> return
            }

        fun transformContent(content: SharedHomeContentState.Content): SharedHomeContentState.Content? {
            val nextSnapshot = transform(content.snapshot)
            val nextBaseSnapshot = transform(content.baseSnapshot)
            if (nextSnapshot == content.snapshot && nextBaseSnapshot == content.baseSnapshot) return null
            return content.copy(snapshot = nextSnapshot, baseSnapshot = nextBaseSnapshot)
        }

        val nextActiveContent = activeContent?.let(::transformContent)
        val nextCachedContent =
            when {
                nextActiveContent != null -> nextActiveContent
                cachedContent != null -> transformContent(cachedContent)
                else -> null
            }
        if (nextCachedContent != null) {
            contentByServer[targetServerId] = nextCachedContent
        }
        val existingDrawerSection = currentState.serverDrawer.sections[targetServerId]
        val nextDrawerContent =
            when {
                existingDrawerSection?.content == null -> null
                nextCachedContent != null -> nextCachedContent
                else -> transformContent(existingDrawerSection.content)
            }
        val nextServerDrawer =
            if (existingDrawerSection != null && nextDrawerContent != null && nextDrawerContent != existingDrawerSection.content) {
                val updatedSection = existingDrawerSection.copy(content = nextDrawerContent)
                currentState.serverDrawer.copy(
                    sections = currentState.serverDrawer.sections + (targetServerId to updatedSection),
                )
            } else {
                currentState.serverDrawer
            }

        if (nextActiveContent != null) {
            updateConversationIdentity(nextActiveContent.baseSnapshot)
            beforeRealtimeHomeStateCommit()
            reduceState(
                currentState.copy(
                    content = nextActiveContent,
                    serverDrawer = nextServerDrawer,
                    serverUnreadCounts = nextActiveContent.baseSnapshot.serverUnreadCounts,
                    appBadgeCount =
                        snapshotToBadgeCount(
                            snapshot = nextActiveContent.baseSnapshot,
                            selectedServerId = nextActiveContent.baseSnapshot.server.id,
                            isStale = false,
                            nowMillis = nowMillis,
                        ),
                ),
            )
        } else if (nextServerDrawer != currentState.serverDrawer) {
            reduceState(currentState.copy(serverDrawer = nextServerDrawer))
        }
    }

    /**
     * What this network Home says about each scope's read state: the base of a read made from here on.
     * Without the summary the marks are unknown, so nothing is noted.
     */
    private fun noteReadFrontiers(snapshot: HomeSnapshot) {
        if (!snapshot.unreadEnrichmentAvailable) return
        val coordinator = readReceiptCoordinator ?: return
        val owner =
            readReceiptOwnerFactory?.invoke(snapshot.server.id.value, snapshot.currentMember.id.value) ?: return
        (snapshot.channels + snapshot.directMessages).forEach { row ->
            val hydrate = row.readStateV1Hydrate ?: return@forEach
            val maxReadSeq = hydrate.maxReadSeq ?: return@forEach
            coordinator.noteReadFrontier(
                owner,
                row.messageStreamChannelId(),
                ReadReceiptFrontier(maxReadSeq, hydrate.readStateVersion, row.isMarkedUnreadIn(snapshot.markedUnreadIds))
            )
        }
        snapshot.unreadReadFrontiers.forEach { (id, frontier) ->
            coordinator.noteReadFrontier(owner, ChannelId(id), frontier)
        }
    }

    /** Reads not yet acknowledged stay read in this network snapshot. See [withPendingReadOverlay]. */
    private fun HomeSnapshot.withPendingReads(atRequest: Map<ChannelId, Long>): HomeSnapshot {
        val coordinator = readReceiptCoordinator ?: return this
        val owner = readReceiptOwnerFactory?.invoke(server.id.value, currentMember.id.value) ?: return this
        return withPendingReadOverlay(coordinator.pendingReadOverlay(owner, atRequest))
    }

    private fun HomeSnapshot.matchesReadReceiptOwner(owner: ReadReceiptOwner): Boolean {
        val serverId = server.id.value
        val accountId = currentMember.id.value
        if (serverId != owner.serverId || accountId != owner.accountId) return false
        val ownerFactory = readReceiptOwnerFactory ?: return true
        return ownerFactory(serverId, accountId) == owner
    }

    /**
     * Web `messageStore.markConversationRead`: one `conversation-read-all` request reads the
     * conversation and its active followed threads. The row and its `[thread] N` mark clear at once;
     * a failed request puts back what this action cleared. The ack's scopes then flow to Activity as
     * the read-state push they are, and the followed-thread summary reloads (web
     * `loadFollowedThreads`).
     */
    private suspend fun markConversationReadAll(conversationId: String) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val target = current?.snapshot?.findHomeConversation(conversationId)
        if (current == null || target == null) {
            notifyPinUpdateFailure("Unable to mark conversation read: home not loaded")
            return
        }
        val channelId = target.messageStreamChannelId()
        val serverId = current.snapshot.server.id
        val accountId = current.snapshot.currentMember.id.value
        val clearedThreads =
            current.snapshot.followedThreadUnread.filterValues { it.parentChannelId == channelId }
        val marked = current.snapshot.isConversationMarkedUnread(conversationId)
        if (target.unreadCount <= 0 && target.mentionCount <= 0 && clearedThreads.isEmpty() && !marked) return
        val cleared =
            HomeConversationReadAllClear(
                conversationId = conversationId,
                unreadCount = target.unreadCount,
                mentionCount = target.mentionCount,
                firstUnreadMessageId = target.firstUnreadMessageId,
                threads = clearedThreads,
                markedUnread = marked
            )
        applyHomeSnapshotLocally { it.withConversationReadAllCleared(cleared) }
        when (val result = markConversationReadAll(channelId)) {
            is DataResult.Content -> {
                result.data.readSeq?.takeIf { it > 0L }?.let { readSeq ->
                    RaftVersionedBadgeStore.recordObservedReadSeq(
                        serverId = serverId.value,
                        readSeq = readSeq,
                    )
                }
                val scopes =
                    result.data.scopes.mapNotNull { scope ->
                        val version = scope.readStateVersion ?: return@mapNotNull null
                        PerReceiverReadStateScope(
                            scopeId = scope.channelId,
                            maxReadSeq = scope.maxReadSeq,
                            readStateVersion = version
                        )
                    }
                if (scopes.isNotEmpty()) {
                    onConversationReadAllAcknowledged(
                        accountId,
                        PerReceiverReadStateChanged(serverId = serverId, scopes = scopes)
                    )
                }
                followedThreadUnreadRefresh.request()
            }
            is DataResult.Empty -> followedThreadUnreadRefresh.request()
            is DataResult.Error,
            is DataResult.NoPermission -> {
                val now = _state.value.content as? SharedHomeContentState.Content
                if (now != null && now.snapshot.server.id == serverId && now.snapshot.currentMember.id.value == accountId) {
                    applyHomeSnapshotLocally { it.withConversationReadAllRestored(cleared) }
                }
                notifyPinUpdateFailure("Unable to mark conversation read", result.failureTraceIdOrNull())
            }
        }
    }

    /**
     * The unread each pending Unfollow cleared, by thread channel id, kept until it is confirmed or
     * restored. While pending, a reloaded followed-thread summary (which may predate the request, or
     * an Unfollow still waiting for its undo toast) does not bring the thread back.
     */
    private val pendingThreadUnfollows = mutableMapOf<String, HomeFollowedThreadUnread?>()

    private fun projectThreadUnfollow(
        threadChannelId: String,
        phase: HomeThreadUnfollowPhase,
        parentChannelId: String? = null,
    ) {
        val threadId = threadChannelId.trim().takeIf { it.isNotEmpty() } ?: return
        var requestDmListForLoungeUnfollow = false
        var applyCoordinator = true
        synchronized(readProjectionOwnerLock) {
            val content = _state.value.content as? SharedHomeContentState.Content
            when (phase) {
                HomeThreadUnfollowPhase.Unfollowed -> {
                    val cleared = content?.snapshot?.followedThreadUnread?.get(threadId)
                    // A second Unfollow while one is pending keeps the first one's count to restore.
                    if (threadId !in pendingThreadUnfollows || cleared != null) pendingThreadUnfollows[threadId] = cleared
                    val resolvedParent =
                        content?.let {
                            resolveThreadParentChannelId(
                                snapshot = it.baseSnapshot,
                                serverId = it.baseSnapshot.server.id,
                                threadChannelId = threadId,
                                explicitParentChannelId = parentChannelId ?: cleared?.parentChannelId?.value,
                            )
                        } ?: parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
                    if (resolvedParent != null) {
                        synchronized(loungeDmListLock) {
                            pendingThreadUnfollowParents[threadId] = resolvedParent
                            knownThreadParents[threadId] = resolvedParent
                        }
                    }
                    applyHomeSnapshotLocally { it.withThreadUnfollowed(threadId) }
                }
                HomeThreadUnfollowPhase.Confirmed -> {
                    pendingThreadUnfollows.remove(threadId)
                    val savedParent = synchronized(loungeDmListLock) { pendingThreadUnfollowParents.remove(threadId) }
                    if (content != null) {
                        val snapshot = content.baseSnapshot
                        val serverId = snapshot.server.id
                        val effectiveParent =
                            resolveThreadParentChannelId(
                                snapshot = snapshot,
                                serverId = serverId,
                                threadChannelId = threadId,
                                explicitParentChannelId = parentChannelId ?: savedParent,
                            )
                        if (effectiveParent != null) {
                            val listingId = resolveListingChannelId(snapshot, serverId, effectiveParent)
                            if (snapshot.isKnownAgentLounge(listingId)) {
                                requestDmListForLoungeUnfollow = true
                            }
                        }
                    }
                }
                HomeThreadUnfollowPhase.Restored -> {
                    synchronized(loungeDmListLock) { pendingThreadUnfollowParents.remove(threadId) }
                    if (threadId !in pendingThreadUnfollows) {
                        applyCoordinator = false
                        return@synchronized
                    }
                    val cleared = pendingThreadUnfollows.remove(threadId)
                    applyHomeSnapshotLocally { it.withThreadUnfollowRestored(threadId, cleared) }
                }
            }
        }
        if (applyCoordinator) {
            followedNotListedCoordinator.noteLocalThreadUnfollow(threadId, phase)
        }
        if (requestDmListForLoungeUnfollow) {
            requestDmListForLoungeListing(forIds = null)
        }
        diagnosticsLogger("home_thread_unfollow phase=$phase thread=${threadId.take(8)}")
    }

    private suspend fun markFollowedThreadRead(threadChannelId: String) {
        val threadId = threadChannelId.trim().takeIf { it.isNotEmpty() } ?: return
        val current = _state.value.content as? SharedHomeContentState.Content ?: return
        val cleared = current.snapshot.followedThreadUnread[threadId]
        val coordinator = readReceiptCoordinator
        val owner =
            readReceiptOwnerFactory?.invoke(
                current.snapshot.server.id.value,
                current.snapshot.currentMember.id.value
            )
        diagnosticsLogger("home_followed_thread_read thread=${threadId.take(8)} known=${cleared != null}")
        if (coordinator != null && owner != null) {
            // The prediction clears the thread (withConversationUnread(threadId, 0)) and settles itself.
            val knownSeq = current.snapshot.unreadLatestActivitySeqs[threadId]
            applyReadReceiptPrediction(coordinator.markReadAll(owner, ChannelId(threadId), knownSeq))
            return
        }
        applyHomeSnapshotLocally { it.withThreadUnfollowed(threadId) }
        when (markChannelReadAll(ChannelId(threadId))) {
            is DataResult.Content,
            is DataResult.Empty -> Unit
            is DataResult.Error,
            is DataResult.NoPermission -> applyHomeSnapshotLocally { it.withThreadUnfollowRestored(threadId, cleared) }
        }
    }

    private suspend fun markConversationUnread(conversationId: String) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val target = current?.snapshot?.findHomeConversation(conversationId)
        if (current == null || target == null) {
            notifyPinUpdateFailure("Unable to mark conversation unread: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val channelId = target.messageStreamChannelId()
        val serverId = current.snapshot.server.id
        val accountId = current.snapshot.currentMember.id
        val previousUnread = target.unreadCount
        val wasMarkedUnread = current.snapshot.isConversationMarkedUnread(conversationId)
        val nextUnread = previousUnread.takeIf { it > 0 } ?: 1
        val addedUnreadDelta = (nextUnread - previousUnread).coerceAtLeast(0)
        applyHomeSnapshotLocally { it.withConversationUnread(conversationId, nextUnread) }
        val readOwner = readReceiptOwnerFactory?.invoke(serverId.value, accountId.value)
        if (readOwner != null) readReceiptCoordinator?.settleReadsBeforeUnread(readOwner, channelId)
        val result = markChannelUnreadForServer?.invoke(serverId, channelId) ?: markChannelUnread(channelId)
        when (result) {
            is DataResult.Content -> {
                if (readOwner != null) readReceiptCoordinator?.noteUnreadAnswer(readOwner, channelId, result.data)
                // The read point may not have moved (a mark), or moved back: the next open must send its
                // read again (it is what clears the row on the server), not reuse an earlier acknowledgement.
                if (readOwner != null) readReceiptCoordinator?.forgetAcknowledged(readOwner, channelId)
                applyMarkUnreadOutcome(conversationId, serverId, accountId, previousUnread, result.data)
                val owner = readOwner?.toReadStateV1ProductionOwner()
                if (owner != null) {
                    readStateV1Canary?.applyMutationAck(
                        owner = owner,
                        channelId = channelId.value,
                        readStateVersion = result.data.readStateVersion,
                        maxReadSeq = result.data.maxReadSeq,
                    )
                }
                val markOutcome = result.data.markUnreadOutcome()
                if (readOwner != null && markOutcome != MarkUnreadOutcome.NothingToMark) {
                    SyncCoreLocalWriteOwner.orNull(
                        environmentId = readOwner.environmentId,
                        serverId = readOwner.serverId,
                        principalId = readOwner.accountId,
                    )?.let { writeOwner ->
                        val isDotOnly = markOutcome == MarkUnreadOutcome.Marked
                        viewerStateWriteCoordinator?.publish(
                            SyncCoreViewerStateWrite.MarkedUnread(
                                owner = writeOwner,
                                channelId = channelId,
                                unreadCount = if (isDotOnly) 0 else nextUnread,
                                markedUnread = isDotOnly,
                                source = SyncCoreViewerWriteSource.Home,
                            )
                        )
                    }
                }
            }
            is DataResult.Empty -> Unit
            is DataResult.Error,
            is DataResult.NoPermission -> {
                if (addedUnreadDelta > 0) {
                    applyServerScopedHomeSnapshotDelta(sessionGeneration, serverId, accountId) { snapshot ->
                        val row = snapshot.findHomeConversation(conversationId) ?: return@applyServerScopedHomeSnapshotDelta snapshot
                        if (row.unreadCount <= 0) return@applyServerScopedHomeSnapshotDelta snapshot
                        val restoredUnread = (row.unreadCount - addedUnreadDelta).coerceAtLeast(0)
                        val withUnread = snapshot.withConversationUnread(conversationId, restoredUnread)
                        if (wasMarkedUnread && restoredUnread == 0) {
                            withUnread.copy(markedUnreadIds = withUnread.markedUnreadIdsWith(conversationId, marked = true))
                        } else {
                            withUnread
                        }
                    }
                }
                if (sessionGeneration == homeSessionGeneration.value) {
                    notifyPinUpdateFailure("Unable to mark conversation unread", result.failureTraceIdOrNull())
                }
            }
        }
    }

    private suspend fun closeDirectMessage(conversationId: String) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val serverId = current?.snapshot?.server?.id
        if (current == null || serverId == null) {
            notifyPinUpdateFailure("Unable to close chat: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val accountId = current.snapshot.currentMember.id
        val loadedOrder = ensureSidebarOrderLoaded(serverId)
        if (loadedOrder == null) {
            notifyPinUpdateFailure("Unable to close chat: sidebar order not loaded")
            return
        }
        if (sessionGeneration != homeSessionGeneration.value) return
        val previous = currentLocalSidebarOrderFor(serverId) ?: loadedOrder
        if (conversationId in previous.hiddenDmIds) return
        val next = previous.copy(hiddenDmIds = previous.hiddenDmIds + conversationId)
        val generation =
            beginSidebarOrderMutation(
                serverId = serverId,
                sentOrderSnapshot = next,
                hiddenDmIds = listOf(conversationId),
            )
        applySidebarOrderLocally(serverId = serverId, next = next)
        val clearedSelection = _state.value.selectedConversationId == conversationId
        if (clearedSelection) {
            reduceState(_state.value.copy(selectedConversationId = null))
        }
        val request = SettingsServerSidebarOrderUpdateRequest(hiddenDmIds = next.hiddenDmIds)
        runSidebarOrderMutation(serverId, sessionGeneration, generation, request) { result ->
            when (result) {
                is DataResult.Content ->
                    applyOrAdvanceSectionsVersionFromWriteResponse(serverId, sessionGeneration, generation, result.data)
                is DataResult.Empty -> Unit
                is DataResult.Error,
                is DataResult.NoPermission -> {
                    val shouldRevert =
                        synchronized(sidebarOrderStateLock) {
                            sessionGeneration == homeSessionGeneration.value &&
                                sidebarHiddenDmGenByServer[serverId]?.get(conversationId) == generation &&
                                generation > (lastSucceededHiddenDmWriteGenByServer[serverId] ?: 0L)
                        }
                    if (shouldRevert) {
                        val currentOrder = currentLocalSidebarOrderFor(serverId)
                        if (currentOrder != null) {
                            val restored = currentOrder.withDirectMessagesUnhidden(setOf(conversationId))
                            if (restored !== currentOrder) {
                                synchronized(sidebarOrderStateLock) {
                                    bumpSidebarPinChangeVersionLocked(serverId)
                                }
                                applySidebarOrderLocally(serverId = serverId, next = restored)
                            }
                        }
                        restoreClearedSelectionIfStillOnServer(
                            sessionGeneration = sessionGeneration,
                            serverId = serverId,
                            accountId = accountId,
                            conversationId = conversationId,
                            clearedSelection = clearedSelection,
                        )
                    }
                    if (sessionGeneration == homeSessionGeneration.value) {
                        notifyPinUpdateFailure("Unable to close chat", result.failureTraceIdOrNull())
                    }
                }
            }
        }
    }

    private suspend fun reopenClosedConversation(conversationId: String) {
        val current = _state.value.content as? SharedHomeContentState.Content ?: return
        val serverId = current.snapshot.server.id
        val sessionGeneration = homeSessionGeneration.value
        val loadedOrder = ensureSidebarOrderLoaded(serverId) ?: return
        if (sessionGeneration != homeSessionGeneration.value) return
        val previous = currentLocalSidebarOrderFor(serverId) ?: loadedOrder
        val next = previous.withDirectMessagesUnhidden(setOf(conversationId))
        if (next === previous) return
        diagnosticsLogger("home_reopen_closed_conversation serverId=${serverId.value} id=${conversationId.take(8)}")
        val generation =
            beginSidebarOrderMutation(
                serverId = serverId,
                sentOrderSnapshot = next,
                hiddenDmIds = listOf(conversationId),
            )
        applySidebarOrderLocally(serverId = serverId, next = next)
        val request = SettingsServerSidebarOrderUpdateRequest(hiddenDmIds = next.hiddenDmIds)
        runSidebarOrderMutation(serverId, sessionGeneration, generation, request) { result ->
            when (result) {
                is DataResult.Content ->
                    applyOrAdvanceSectionsVersionFromWriteResponse(serverId, sessionGeneration, generation, result.data)
                is DataResult.Empty -> Unit
                // Best effort, as on the web: the row stays shown here; the next sidebar-order load agrees with the server.
                is DataResult.Error,
                is DataResult.NoPermission -> diagnosticsLogger("home_reopen_closed_conversation_failed serverId=${serverId.value}")
            }
        }
    }

    /**
     * Task #59: drop DMs the current user just replied in from the local `hiddenDmIds`. Local
     * only, no PATCH: the server removes them from the sender's hidden list itself on send, so
     * the next sidebar-order load agrees with this patch.
     */
    private fun unhideDirectMessagesWithOwnReply(serverId: ServerId, channelIds: Set<String>): Boolean {
        val content = _state.value.content as? SharedHomeContentState.Content ?: return false
        if (content.snapshot.server.id != serverId) return false
        val previous = content.snapshot.sidebarOrder ?: sidebarOrderByServer[serverId] ?: return false
        val next = previous.withDirectMessagesUnhidden(channelIds)
        if (next === previous) return false
        val unhiddenIds = (previous.hiddenDmIds.toSet() - next.hiddenDmIds.toSet())
        noteLocalOnlySidebarOrderMutation(serverId = serverId, hiddenDmIds = unhiddenIds)
        diagnosticsLogger(
            "home_dm_unhide_own_reply serverId=${serverId.value} " +
                "unhidden=${previous.hiddenDmIds.size - next.hiddenDmIds.size}"
        )
        return applySidebarOrderLocally(serverId = serverId, next = next)
    }

    private suspend fun archiveConversationChannel(conversationId: String) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val target = current?.snapshot?.findHomeConversation(conversationId)
        if (current == null || target == null) {
            notifyPinUpdateFailure("Unable to archive channel: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val serverId = current.snapshot.server.id
        val accountId = current.snapshot.currentMember.id
        val channelId = target.messageStreamChannelId()
        val originalChannelIndex = current.snapshot.channels.indexOfFirst { it.matchesHomeConversation(conversationId) }
        val originalDmIndex = current.snapshot.directMessages.indexOfFirst { it.matchesHomeConversation(conversationId) }
        dropChannelGuards(channelId)
        applyHomeSnapshotLocally { it.withoutHomeConversation(conversationId) }
        val clearedSelection = _state.value.selectedConversationId == conversationId
        if (clearedSelection) {
            reduceState(_state.value.copy(selectedConversationId = null))
        }
        when (val result = archiveChannel(channelId)) {
            is DataResult.Content,
            is DataResult.Empty -> Unit
            is DataResult.Error,
            is DataResult.NoPermission -> {
                applyServerScopedHomeSnapshotDelta(sessionGeneration, serverId, accountId) { snapshot ->
                    snapshot.withRestoredRemovedConversation(
                        conversationId = conversationId,
                        removedRow = target,
                        originalChannelIndex = originalChannelIndex,
                        originalDmIndex = originalDmIndex,
                    )
                }
                restoreClearedSelectionIfStillOnServer(
                    sessionGeneration = sessionGeneration,
                    serverId = serverId,
                    accountId = accountId,
                    conversationId = conversationId,
                    clearedSelection = clearedSelection,
                )
                if (sessionGeneration == homeSessionGeneration.value) {
                    notifyPinUpdateFailure("Unable to archive channel", result.failureTraceIdOrNull())
                }
            }
        }
    }

    /**
     * Row menu "Leave Channel" (web Sidebar -> channelStore.leaveChannel, botiverse/slock #11289),
     * after the confirmation. Optimistic like Archive: a public channel stays listed as not joined
     * (web `setLocalChannelMembership(false)`); a private or joint one leaves the list, since
     * coming back needs an invite. A failed leave restores the list and reports it.
     */
    private suspend fun leaveConversationChannel(conversationId: String) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val target = current?.snapshot?.findHomeConversation(conversationId) as? HomeChannelRow
        if (current == null || target == null) {
            notifyPinUpdateFailure("Unable to leave channel: home not loaded")
            return
        }
        val sessionGeneration = homeSessionGeneration.value
        val serverId = current.snapshot.server.id
        val accountId = current.snapshot.currentMember.id
        val channelId = target.messageStreamChannelId()
        val keepsListed = !target.leaveRevokesAccess()
        val originalChannelIndex = current.snapshot.channels.indexOfFirst { it.matchesHomeConversation(conversationId) }
        val previousJoined = target.joined
        val previousPermissions = target.permissions
        dropChannelGuards(channelId)
        applyHomeSnapshotLocally {
            if (keepsListed) it.withHomeChannelLeft(conversationId) else it.withoutHomeConversation(conversationId)
        }
        val clearedSelection = !keepsListed && _state.value.selectedConversationId == conversationId
        if (clearedSelection) {
            reduceState(_state.value.copy(selectedConversationId = null))
        }
        when (val result = leaveChannel(channelId)) {
            is DataResult.Content,
            is DataResult.Empty -> onChannelLeft(channelId)
            is DataResult.Error,
            is DataResult.NoPermission -> {
                applyServerScopedHomeSnapshotDelta(sessionGeneration, serverId, accountId) { snapshot ->
                    if (keepsListed) {
                        snapshot.withRestoredChannelLeave(
                            conversationId = conversationId,
                            previousJoined = previousJoined,
                            previousPermissions = previousPermissions,
                        )
                    } else {
                        snapshot.withRestoredRemovedConversation(
                            conversationId = conversationId,
                            removedRow = target,
                            originalChannelIndex = originalChannelIndex,
                            originalDmIndex = -1,
                        )
                    }
                }
                restoreClearedSelectionIfStillOnServer(
                    sessionGeneration = sessionGeneration,
                    serverId = serverId,
                    accountId = accountId,
                    conversationId = conversationId,
                    clearedSelection = clearedSelection,
                )
                if (sessionGeneration == homeSessionGeneration.value) {
                    notifyPinUpdateFailure("Unable to leave channel", result.failureTraceIdOrNull())
                }
            }
        }
    }

    private suspend fun setConversationActivityMuted(conversationId: String, muted: Boolean) {
        val current = _state.value.content as? SharedHomeContentState.Content
        val target = current?.snapshot?.findHomeConversation(conversationId)
        if (current == null || target == null) {
            notifyPinUpdateFailure("Unable to update channel notifications: home not loaded")
            return
        }
        // A muted conversation can always be unmuted, even once mute is no longer offered for it
        // (an App bot DM after the bot was removed), so a mute can never get stuck.
        if (!target.activityMuteSupported && !(target.activityMuted && !muted)) {
            notifyPinUpdateFailure("Unable to update channel notifications")
            return
        }
        if (target.activityMuted == muted) return
        val channelId = target.messageStreamChannelId()
        val previousSettings = target.toChannelActivityMuteSettings(channelId)
        val request =
            ChannelActivityMuteRequest(
                id = ++channelActivityMuteRequestSeq,
                muted = muted
            )
        channelActivityMuteRequests[channelId] = request
        applyChannelActivityMuteLocally(
            ChannelActivityMuteSettings(
                channelId = channelId,
                activityNotificationPreference =
                    target.activityNotificationPreference.copy(
                        activityMuted = muted,
                        muteFromSeq = if (muted) target.muteFromSeq else null
                    )
            )
        )
        when (val result = setChannelActivityMuted(channelId, muted)) {
            is DataResult.Content -> {
                val version = result.data.prefsVersion
                if (version == null || version <= 0L) {
                    if (channelActivityMuteRequests[channelId] == request) {
                        channelActivityMuteRequests.remove(channelId)
                        // A successful HTTP status without the per-receiver
                        // version is not durable authority. Drop the transient
                        // prediction instead of bypassing the shared gate.
                        applyChannelActivityMuteLocally(previousSettings)
                        notifyPinUpdateFailure("Unable to update channel notifications")
                    }
                } else {
                    val activeRequest = channelActivityMuteRequests[channelId]
                    if (activeRequest == request) {
                        val content = _state.value.content as? SharedHomeContentState.Content
                        val applied =
                            content?.let {
                                applyPerReceiverNotificationPrefs(
                                    PerReceiverNotificationPrefsUpdate(
                                        serverId = it.snapshot.server.id,
                                        memberId = it.snapshot.currentMember.id,
                                        channelId = channelId,
                                        version = version,
                                        preference = result.data.activityNotificationPreference
                                    )
                                )
                            } ?: false
                        diagnosticsLogger(
                            "per_receiver_notification_prefs_response_apply channelId=${channelId.value} " +
                                "version=$version muted=${result.data.activityMuted} " +
                                "result=${if (applied) "applied" else "skipped"}"
                        )
                    } else {
                        // The echo already resolved this request, or a newer
                        // prediction replaced it. Do not let the stale response
                        // briefly overwrite current UI; echoes remain
                        // independent version-gated inputs.
                        diagnosticsLogger(
                            "per_receiver_notification_prefs_response_superseded channelId=${channelId.value} " +
                                "version=$version muted=${result.data.activityMuted}"
                        )
                    }
                }
            }
            is DataResult.Empty -> {
                if (channelActivityMuteRequests[channelId] == request) {
                    channelActivityMuteRequests.remove(channelId)
                    applyChannelActivityMuteLocally(previousSettings)
                    notifyPinUpdateFailure("Unable to update channel notifications")
                }
            }
            is DataResult.Error,
            is DataResult.NoPermission -> {
                if (channelActivityMuteRequests[channelId] == request) {
                    channelActivityMuteRequests.remove(channelId)
                    applyChannelActivityMuteLocally(previousSettings)
                    notifyPinUpdateFailure("Unable to update channel notifications", result.failureTraceIdOrNull())
                }
            }
        }
    }

    private fun applyPerReceiverReadState(update: PerReceiverReadStateUpdate): HomeReadStateApplyOutcome {
        // RFC 041 §2.2: the version is monotonic per (kind, scope) — for
        // read_state the scope is the channel (server PR #4175 keeps the
        // counter on the per-(user, channel) cursor row), so the gate MUST
        // key on channelId or one channel's high version swallows another's.
        val current = _state.value.content as? SharedHomeContentState.Content
            ?: return HomeReadStateApplyOutcome.Skipped
        if (current.snapshot.server.id != update.serverId) return HomeReadStateApplyOutcome.Skipped
        if (current.snapshot.currentMember.id != update.memberId) return HomeReadStateApplyOutcome.Skipped
        val incomingMaxReadSeq = update.maxReadSeq ?: return HomeReadStateApplyOutcome.Skipped
        val factResult =
            perReceiverStateVersionStore.applyOrObserveReadStateFact(
                serverId = update.serverId,
                memberId = update.memberId,
                scopeId = update.channelId,
                incomingVersion = update.version,
                incomingMaxReadSeq = incomingMaxReadSeq
            )
        if (factResult == PerReceiverReadStateFactResult.Current || factResult == PerReceiverReadStateFactResult.Accepted) {
            readReceiptOwnerFactory?.invoke(update.serverId.value, update.memberId.value)?.let { owner ->
                readReceiptCoordinator?.noteReadFrontier(
                    owner,
                    update.channelId,
                    ReadReceiptFrontier(incomingMaxReadSeq, update.version, update.markedUnread)
                )
            }
        }
        if (factResult == PerReceiverReadStateFactResult.Current) {
            // Activity/Thread share checkpoints with Home, so Home may still hold stale unread counts
            // or a stale marked-unread flag even when the version/maxReadSeq fact is already Current.
            // Project the update directly onto Home so unread clears immediately without waiting on a
            // manual refresh; reconcile only if the row still needs a server count (unreadCount absent).
            val changed =
                applyHomeSnapshotLocally { snapshot ->
                    snapshot.withPerReceiverReadState(
                        update = update.copy(maxReadSeq = incomingMaxReadSeq)
                    )
                }
            val stillHasUncountedUnread =
                update.unreadCount == null &&
                    (_state.value.content as? SharedHomeContentState.Content)
                        ?.baseSnapshot
                        ?.findHomeConversation(update.channelId.value)
                        ?.unreadCount
                        ?.let { it > 0 } == true
            return if (changed && stillHasUncountedUnread) {
                HomeReadStateApplyOutcome.AcceptedNeedsReconcile
            } else {
                HomeReadStateApplyOutcome.Skipped
            }
        }
        if (factResult != PerReceiverReadStateFactResult.Accepted) {
            return HomeReadStateApplyOutcome.Skipped
        }
        applyHomeSnapshotLocally { snapshot ->
            snapshot.withPerReceiverReadState(
                update = update.copy(maxReadSeq = incomingMaxReadSeq)
            )
        }
        return HomeReadStateApplyOutcome.AcceptedNeedsReconcile
    }

    /**
     * botiverse/slock #11792 / #11795: Mark as Unread's answer. A rewind keeps the row's count (the
     * summary brings the exact one). A mark takes back the optimistic count and shows the dot; the
     * answer goes through the same version-ordered read state as its `read_state:updated`, so an
     * answer later than a newer read never brings the mark back. Nothing to mark takes the row back
     * as it was and says why. A 202 (pending) keeps the optimistic count, with no toast.
     */
    private fun applyMarkUnreadOutcome(
        conversationId: String,
        serverId: ServerId,
        accountId: MemberId,
        previousUnread: Int,
        result: ReadReceiptResult
    ) {
        val outcome = result.markUnreadOutcome()
        diagnosticsLogger("home_mark_unread_outcome conversationId=$conversationId outcome=${outcome.name}")
        // Pending (202): the optimistic count stays and the `read_state:updated` that follows corrects it.
        if (outcome == MarkUnreadOutcome.Counted || outcome == MarkUnreadOutcome.Pending) return
        val now = _state.value.content as? SharedHomeContentState.Content ?: return
        if (now.snapshot.server.id != serverId || now.snapshot.currentMember.id != accountId) return
        val optimisticUnread = previousUnread.takeIf { it > 0 } ?: 1
        applyHomeSnapshotLocally { snapshot ->
            val row = snapshot.findHomeConversation(conversationId) ?: return@applyHomeSnapshotLocally snapshot
            // Only the optimistic count goes back: a message that arrived meanwhile keeps its count.
            if (row.unreadCount != optimisticUnread) return@applyHomeSnapshotLocally snapshot
            snapshot
                .withConversationUnread(conversationId, previousUnread)
                .copy(markedUnreadIds = snapshot.markedUnreadIds)
        }
        when (outcome) {
            MarkUnreadOutcome.Marked -> {
                val version = result.readStateVersion
                val maxReadSeq = result.maxReadSeq
                if (version != null && maxReadSeq != null) {
                    val target = now.snapshot.findHomeConversation(conversationId)
                    applyPerReceiverReadState(
                        PerReceiverReadStateUpdate(
                            serverId = serverId,
                            memberId = accountId,
                            channelId = target?.messageStreamChannelId() ?: ChannelId(conversationId),
                            version = version,
                            maxReadSeq = maxReadSeq,
                            unreadCount = 0,
                            markedUnread = true
                        )
                    )
                }
            }
            MarkUnreadOutcome.NothingToMark -> _readToggleNotices.tryEmit(RaftReadToggleNotice.MarkUnreadNothing)
            MarkUnreadOutcome.Counted,
            MarkUnreadOutcome.Pending -> Unit
        }
    }

    private fun applyPerReceiverNotificationPrefs(update: PerReceiverNotificationPrefsUpdate): Boolean {
        if (!canApplyPerReceiverState(
                serverId = update.serverId,
                memberId = update.memberId,
                scope = PerReceiverStateScope.NotificationPrefs,
                version = update.version,
                scopeId = update.channelId
            )
        ) {
            return false
        }
        perReceiverStateVersionStore.recordApplied(
            serverId = update.serverId,
            memberId = update.memberId,
            scope = PerReceiverStateScope.NotificationPrefs,
            incomingVersion = update.version,
            scopeId = update.channelId
        )
        // A versioned authority fold resolves the local prediction. This also
        // covers an echo arriving before its PATCH response.
        channelActivityMuteRequests.remove(update.channelId)
        return applyChannelActivityMuteLocally(
            ChannelActivityMuteSettings(
                channelId = update.channelId,
                activityNotificationPreference = update.preference
            )
        )
    }

    /**
     * A mute set (or taken back) for a Home row; for an Agent Lounge, which no Home list holds, the
     * Lounge's own mute ([RaftAgentLounges]), which its sidebar row and page read.
     */
    private fun applyChannelActivityMuteLocally(settings: ChannelActivityMuteSettings): Boolean {
        val content = _state.value.content as? SharedHomeContentState.Content
        content?.snapshot?.server?.id?.value?.let { serverId ->
            RaftAgentLounges.applyActivityMute(serverId, settings.channelId.value, settings.activityNotificationPreference)
        }
        return applyHomeSnapshotLocally { snapshot -> snapshot.withChannelActivityMute(settings) }
    }

    private enum class RealtimeSidebarOrderGate {
        ApplyNow,
        SuppressedQueued,
        DropSupersededEcho,
    }

    private fun gatePerReceiverServerOrder(update: PerReceiverServerOrderUpdate): RealtimeSidebarOrderGate =
        synchronized(sidebarOrderStateLock) {
            val serverId = update.serverId
            if ((sidebarOrderMutationsInFlightByServer[serverId] ?: 0) <= 0) {
                return@synchronized RealtimeSidebarOrderGate.ApplyNow
            }
            val latestGen = sidebarOrderGenerationByServer[serverId] ?: 0L
            val sentByGen = sentOrderByGenByServer[serverId]
            val isSupersededOwnEcho =
                sentByGen != null &&
                    sentByGen.entries.any { (gen, sentOrder) ->
                        gen < latestGen && sentOrder == update.sidebarOrder
                    }
            if (isSupersededOwnEcho) {
                return@synchronized RealtimeSidebarOrderGate.DropSupersededEcho
            }
            val existing = queuedPerReceiverServerOrderByServer[serverId]
            if (existing == null || update.version >= existing.version) {
                queuedPerReceiverServerOrderByServer[serverId] = update
            }
            RealtimeSidebarOrderGate.SuppressedQueued
        }

    private fun gatePerReceiverPinned(update: PerReceiverPinnedUpdate): RealtimeSidebarOrderGate =
        synchronized(sidebarOrderStateLock) {
            val serverId = update.serverId
            if ((sidebarOrderMutationsInFlightByServer[serverId] ?: 0) <= 0) {
                return@synchronized RealtimeSidebarOrderGate.ApplyNow
            }
            val sentByGen = sentPinnedByGenByServer[serverId]
            val latestPinGen = sentByGen?.keys?.maxOrNull() ?: 0L
            val incomingPinned = update.sidebarOrder.typedPinnedOrLegacy()
            val isSupersededOwnEcho =
                sentByGen != null &&
                    sentByGen.entries.any { (gen, sentPinned) ->
                        gen < latestPinGen && sentPinned == incomingPinned
                    }
            if (isSupersededOwnEcho) {
                return@synchronized RealtimeSidebarOrderGate.DropSupersededEcho
            }
            val existing = queuedPerReceiverPinnedByServer[serverId]
            if (existing == null || update.version >= existing.version) {
                queuedPerReceiverPinnedByServer[serverId] = update
            }
            RealtimeSidebarOrderGate.SuppressedQueued
        }

    private fun applyPerReceiverServerOrder(update: PerReceiverServerOrderUpdate): Boolean {
        if (!canApplyPerReceiverState(
                serverId = update.serverId,
                memberId = update.memberId,
                scope = PerReceiverStateScope.ServerOrder,
                version = update.version
            )
        ) {
            return false
        }
        when (gatePerReceiverServerOrder(update)) {
            RealtimeSidebarOrderGate.SuppressedQueued -> {
                diagnosticsLogger(
                    "per_receiver_server_order_suppressed reason=local_mutation_in_flight_queued " +
                        "serverId=${update.serverId.value} version=${update.version}"
                )
                return false
            }
            RealtimeSidebarOrderGate.DropSupersededEcho -> {
                perReceiverStateVersionStore.recordApplied(
                    serverId = update.serverId,
                    memberId = update.memberId,
                    scope = PerReceiverStateScope.ServerOrder,
                    incomingVersion = update.version
                )
                diagnosticsLogger(
                    "per_receiver_server_order_suppressed reason=superseded_local_echo " +
                        "serverId=${update.serverId.value} version=${update.version}"
                )
                return false
            }
            RealtimeSidebarOrderGate.ApplyNow -> Unit
        }
        perReceiverStateVersionStore.recordApplied(
            serverId = update.serverId,
            memberId = update.memberId,
            scope = PerReceiverStateScope.ServerOrder,
            incomingVersion = update.version
        )
        return applySidebarOrderLocally(
            serverId = update.serverId,
            next = update.sidebarOrder
        )
    }

    private fun applyPerReceiverPinned(update: PerReceiverPinnedUpdate): Boolean {
        if (!canApplyPerReceiverState(
                serverId = update.serverId,
                memberId = update.memberId,
                scope = PerReceiverStateScope.Pinned,
                version = update.version
            )
        ) {
            return false
        }
        when (gatePerReceiverPinned(update)) {
            RealtimeSidebarOrderGate.SuppressedQueued -> {
                diagnosticsLogger(
                    "per_receiver_pinned_suppressed reason=local_mutation_in_flight_queued " +
                        "serverId=${update.serverId.value} version=${update.version}"
                )
                return false
            }
            RealtimeSidebarOrderGate.DropSupersededEcho -> {
                perReceiverStateVersionStore.recordApplied(
                    serverId = update.serverId,
                    memberId = update.memberId,
                    scope = PerReceiverStateScope.Pinned,
                    incomingVersion = update.version
                )
                diagnosticsLogger(
                    "per_receiver_pinned_suppressed reason=superseded_local_echo " +
                        "serverId=${update.serverId.value} version=${update.version}"
                )
                return false
            }
            RealtimeSidebarOrderGate.ApplyNow -> Unit
        }
        perReceiverStateVersionStore.recordApplied(
            serverId = update.serverId,
            memberId = update.memberId,
            scope = PerReceiverStateScope.Pinned,
            incomingVersion = update.version
        )
        synchronized(sidebarOrderStateLock) {
            bumpSidebarPinChangeVersionLocked(update.serverId)
        }
        return applySidebarOrderLocally(
            serverId = update.serverId,
            next = update.sidebarOrder
        )
    }

    private fun canApplyPerReceiverState(
        serverId: ServerId,
        memberId: MemberId,
        scope: PerReceiverStateScope,
        version: Long,
        scopeId: ChannelId? = null
    ): Boolean {
        if (version <= 0L) return false
        val content = _state.value.content as? SharedHomeContentState.Content ?: return false
        if (content.snapshot.server.id != serverId) return false
        if (content.snapshot.currentMember.id != memberId) return false
        return perReceiverStateVersionStore
            .decide(
                serverId = serverId,
                memberId = memberId,
                scope = scope,
                incomingVersion = version,
                scopeId = scopeId
            )
            .shouldApply
    }

    private fun applyCanonicalChannelEntities(entityState: ChannelEntityStoreState) {
        if (entityState.byChannel.isEmpty() && entityState.pendingPatches.isEmpty()) return
        val currentState = _state.value
        val activeContent = currentState.content as? SharedHomeContentState.Content
        val activeServerId = activeContent?.snapshot?.server?.id
        var nextActiveContent: SharedHomeContentState.Content? = null
        var nextDrawer = currentState.serverDrawer
        val updatedDrawerServers = mutableSetOf<ServerId>()

        if (activeContent != null && activeServerId != null) {
            val nextSnapshot = activeContent.snapshot.withCanonicalChannelEntities(entityState)
            val nextBase = activeContent.baseSnapshot.withCanonicalChannelEntities(entityState)
            if (nextSnapshot !== activeContent.snapshot || nextBase !== activeContent.baseSnapshot) {
                updateConversationIdentity(nextBase)
                val updated = activeContent.copy(snapshot = nextSnapshot, baseSnapshot = nextBase)
                contentByServer[activeServerId] = updated
                nextActiveContent = updated
                if (activeServerId in nextDrawer.sections) {
                    val status = nextDrawer.sections[activeServerId]?.status ?: HomeServerDrawerLoadStatus.Loaded
                    nextDrawer = nextDrawer.withServerContent(updated, status)
                    updatedDrawerServers += activeServerId
                }
            }
        }

        val cachedServerIds = contentByServer.keys.toList()
        for (serverId in cachedServerIds) {
            if (serverId == activeServerId) continue
            val cached = contentByServer[serverId] ?: continue
            val nextSnapshot = cached.snapshot.withCanonicalChannelEntities(entityState)
            val nextBase = cached.baseSnapshot.withCanonicalChannelEntities(entityState)
            if (nextSnapshot !== cached.snapshot || nextBase !== cached.baseSnapshot) {
                updateConversationIdentity(nextBase)
                val updated = cached.copy(snapshot = nextSnapshot, baseSnapshot = nextBase)
                contentByServer[serverId] = updated
                if (serverId in nextDrawer.sections) {
                    val status = nextDrawer.sections[serverId]?.status ?: HomeServerDrawerLoadStatus.Loaded
                    nextDrawer = nextDrawer.withServerContent(updated, status)
                    updatedDrawerServers += serverId
                }
            }
        }

        for ((serverId, section) in nextDrawer.sections) {
            if (serverId in updatedDrawerServers) continue
            val sectionContent = section.content ?: continue
            val nextSnapshot = sectionContent.snapshot.withCanonicalChannelEntities(entityState)
            val nextBase = sectionContent.baseSnapshot.withCanonicalChannelEntities(entityState)
            if (nextSnapshot !== sectionContent.snapshot || nextBase !== sectionContent.baseSnapshot) {
                val updated = sectionContent.copy(snapshot = nextSnapshot, baseSnapshot = nextBase)
                nextDrawer = nextDrawer.withServerContent(updated, section.status)
            }
        }

        if (nextActiveContent != null || nextDrawer != currentState.serverDrawer) {
            reduceState(
                currentState.copy(
                    content = nextActiveContent ?: currentState.content,
                    serverDrawer = nextDrawer,
                ),
                reconcileLounges = false,
            )
        }
    }

    private fun applyHomeSnapshotLocally(
        intentOverride: SharedHomeIntent? = null,
        reconcileLounges: Boolean = true,
        transform: (HomeSnapshot) -> HomeSnapshot
    ): Boolean {
        val current = _state.value.content as? SharedHomeContentState.Content ?: return false
        val nextSnapshot = transform(current.snapshot)
        val nextBaseSnapshot = transform(current.baseSnapshot)
        if (nextSnapshot == current.snapshot && nextBaseSnapshot == current.baseSnapshot) {
            return false
        }
        updateConversationIdentity(nextBaseSnapshot)
        val nextContent =
            current.copy(
                snapshot = nextSnapshot,
                baseSnapshot = nextBaseSnapshot
            )
        contentByServer[nextBaseSnapshot.server.id] = nextContent
        reduceState(
            _state.value.copy(
                content = nextContent,
                serverUnreadCounts = nextSnapshot.serverUnreadCounts,
                appBadgeCount =
                    snapshotToBadgeCount(
                        snapshot = nextBaseSnapshot,
                        selectedServerId = nextBaseSnapshot.server.id,
                        isStale = false,
                        nowMillis = nowMillis
                    )
            ),
            intentOverride = intentOverride,
            reconcileLounges = reconcileLounges,
        )
        return true
    }

    private fun applyServerScopedHomeSnapshotDelta(
        sessionGeneration: Long,
        serverId: ServerId,
        accountId: MemberId,
        transform: (HomeSnapshot) -> HomeSnapshot,
    ): Boolean {
        if (sessionGeneration != homeSessionGeneration.value) return false
        val activeContent = _state.value.content as? SharedHomeContentState.Content
        if (activeContent != null) {
            if (activeContent.snapshot.server.id == serverId && activeContent.snapshot.currentMember.id == accountId) {
                return applyHomeSnapshotLocally { snapshot ->
                    if (snapshot.server.id == serverId && snapshot.currentMember.id == accountId) {
                        transform(snapshot)
                    } else {
                        snapshot
                    }
                }
            }
        }
        val cached = contentByServer[serverId] ?: return false
        if (cached.snapshot.server.id != serverId || cached.snapshot.currentMember.id != accountId) return false
        val nextSnapshot = transform(cached.snapshot)
        val nextBase = transform(cached.baseSnapshot)
        if (nextSnapshot == cached.snapshot && nextBase == cached.baseSnapshot) return false
        updateConversationIdentity(nextBase)
        val nextCached = cached.copy(snapshot = nextSnapshot, baseSnapshot = nextBase)
        contentByServer[serverId] = nextCached
        val nextServerUnread = nextSnapshot.serverUnreadCounts[serverId.value]
        val updatedUnreadCounts =
            if (nextServerUnread != null) {
                _state.value.serverUnreadCounts + (serverId.value to nextServerUnread)
            } else {
                _state.value.serverUnreadCounts
            }
        val updatedDrawer =
            if (serverId in _state.value.serverDrawer.sections) {
                _state.value.serverDrawer.withServerContent(nextCached, HomeServerDrawerLoadStatus.Loaded)
            } else {
                _state.value.serverDrawer
            }
        if (updatedUnreadCounts != _state.value.serverUnreadCounts || updatedDrawer != _state.value.serverDrawer) {
            reduceState(
                _state.value.copy(
                    serverUnreadCounts = updatedUnreadCounts,
                    serverDrawer = updatedDrawer,
                ),
                reconcileLounges = false,
            )
        }
        return true
    }

    private fun restoreClearedSelectionIfStillOnServer(
        sessionGeneration: Long,
        serverId: ServerId,
        accountId: MemberId,
        conversationId: String,
        clearedSelection: Boolean,
    ) {
        if (!clearedSelection || sessionGeneration != homeSessionGeneration.value) return
        if (_state.value.selectedConversationId != null) return
        val active = _state.value.content as? SharedHomeContentState.Content ?: return
        if (active.snapshot.server.id == serverId && active.snapshot.currentMember.id == accountId) {
            reduceState(_state.value.copy(selectedConversationId = conversationId))
        }
    }

    private fun updateConversationIdentity(snapshot: HomeSnapshot) {
        val serverKey = snapshot.server.id.value
        val accountId = snapshot.currentMember.id.value
        val ownerChanged = bindConversationIdentityOwner(serverKey, accountId)
        homeConversationIdentityStates[serverKey] =
            snapshot.toSharedConversationDirectoryState(logger = diagnosticsLogger)
        publishConversationIdentity(serverKey, forcePublication = ownerChanged)
    }

    /**
     * A retained Home store can outlive an auth owner. Never merge rows collected for the old
     * account into the first candidate published for its successor, even when both accounts use
     * the same server id.
     *
     * The first bind of a server (no previous owner) is not an owner change: Activity / opened-DM
     * rows supplemented before Home's first snapshot belong to this session ([clear] / [reset]
     * drop them at sign-out), so they are kept. Dropping them made the bind re-publish a directory
     * without those rows, and their names fell back to raw handles until Activity re-supplemented.
     */
    private fun bindConversationIdentityOwner(serverKey: String, accountId: String): Boolean {
        val normalizedAccountId = accountId.trim()
        if (serverKey.isBlank() || normalizedAccountId.isBlank()) return false
        val previous = conversationIdentityAccountByServer[serverKey]
        if (previous == normalizedAccountId) return false
        if (previous != null) {
            homeConversationIdentityStates.remove(serverKey)
            supplementalConversationIdentityStates.remove(serverKey)
            conversationIdentityStates.value = conversationIdentityStates.value - serverKey
        }
        conversationIdentityAccountByServer[serverKey] = normalizedAccountId
        conversationIdentityOwners.value = conversationIdentityOwners.value + (serverKey to normalizedAccountId)
        return true
    }

    private fun publishConversationIdentity(serverKey: String, forcePublication: Boolean = false) {
        val supplements =
            supplementalConversationIdentityStates[serverKey]
                .orEmpty()
                .entries
                .sortedBy { it.key.precedence }
                .map { it.value }
        val merged =
            (supplements + listOfNotNull(homeConversationIdentityStates[serverKey]))
                .mergedSharedConversationDirectoryState(logger = diagnosticsLogger)
        val next = conversationIdentityStates.value + (serverKey to merged)
        val changed = next != conversationIdentityStates.value
        if (changed) {
            conversationIdentityStates.value = next
        }
        if (changed || forcePublication) {
            val accountId = conversationIdentityAccountByServer[serverKey]?.takeIf { it.isNotBlank() }
                ?: return
            val revision = (conversationIdentityRevisionByServer[serverKey] ?: 0L) + 1L
            conversationIdentityRevisionByServer[serverKey] = revision
            conversationIdentityPublicationSink(
                SharedConversationIdentityCandidatePublication(
                    serverId = ServerId(serverKey),
                    accountId = accountId,
                    revision = revision,
                    state = merged,
                )
            )
        }
    }

    private suspend fun dismissNotification(id: String) {
        val previous = _state.value.notifications
        val next = previous.filterNot { it.id == id }
        if (next == previous) return
        reduceState(_state.value.copy(notifications = next))
        val isLocalNotification = id.isLocalHomeNotificationId()
        if (isLocalNotification) {
            dismissedLocalNotificationIds += id
            return
        }
        when (dataSource.dismissNotification(id)) {
            is DataResult.Content,
            is DataResult.Empty -> Unit
            is DataResult.Error,
            is DataResult.NoPermission ->
                reduceState(_state.value.copy(notifications = previous))
        }
    }

    private fun upsertNotification(notification: SharedHomeNotification) {
        dismissedLocalNotificationIds.remove(notification.id)
        val previous = _state.value.notifications
        val next =
            if (previous.any { it.id == notification.id }) {
                previous.map { existing ->
                    if (existing.id == notification.id) notification else existing
                }
            } else {
                listOf(notification) + previous
            }
        reduceState(_state.value.copy(notifications = next))
    }

    private fun reduceState(
        nextState: SharedHomeState,
        intentOverride: SharedHomeIntent? = null,
        reconcileLounges: Boolean = true,
    ): Boolean {
        val previousState = _state.value
        val intent = intentOverride ?: stateDiagnosticsIntent
        val diagnosticsReason = intentOverride?.toSharedHomeIntentDiagnosticsLabel() ?: stateDiagnosticsReason
        val reducedState =
            if (intent == null || persistSlices.isEmpty()) {
                nextState
            } else {
                val suppressRestore =
                    shouldSuppressCachedPersistRestore?.let { predicate ->
                        val session = nextState.content.homeSessionOrNull() ?: previousState.content.homeSessionOrNull()
                        val accountId = session?.user?.id?.trim()?.takeIf { it.isNotEmpty() }
                        val serverId =
                            (nextState.content.homeServerIdOrNull()
                                ?: previousState.content.homeServerIdOrNull()
                                ?: session?.currentServerId?.let(::ServerId))?.value?.trim()?.takeIf { it.isNotEmpty() }
                        accountId != null && serverId != null && predicate(accountId, serverId)
                    } == true
                if (suppressRestore && nextState.content !is SharedHomeContentState.Content) {
                    nextState
                } else {
                    persistSlices.fold(nextState) { state, slice ->
                        slice.reduce(previous = previousState, intent = intent, reduced = state)
                    }
                }
            }
        val finalState =
            (reducedState.content as? SharedHomeContentState.Content)?.let { content ->
                reducedState.copy(
                    serverDrawer =
                        reducedState.serverDrawer.withServerContent(
                            content = content,
                            status =
                                if (content.contentRefreshing) {
                                    HomeServerDrawerLoadStatus.Refreshing
                                } else {
                                    HomeServerDrawerLoadStatus.Loaded
                                }
                        )
                )
            } ?: reducedState
        if (finalState == previousState) return false
        (finalState.content as? SharedHomeContentState.Content)?.let { content ->
            updateConversationIdentity(content.baseSnapshot)
            if (reconcileLounges) {
                val previousContent = previousState.content as? SharedHomeContentState.Content
                val dmListChanged =
                    previousContent == null ||
                        previousContent.baseSnapshot.server.id != content.baseSnapshot.server.id ||
                        previousContent.baseSnapshot.currentMember.id != content.baseSnapshot.currentMember.id ||
                        previousContent.baseSnapshot.directMessages !== content.baseSnapshot.directMessages ||
                        previousContent.baseSnapshot.standaloneLounges !== content.baseSnapshot.standaloneLounges
                if (dmListChanged) {
                    RaftAgentLounges.bindAccount(content.baseSnapshot.currentMember.id.value)
                    RaftAgentLounges.rememberDirectMessages(
                        content.baseSnapshot.server.id.value,
                        content.baseSnapshot.directMessages
                    )
                    RaftAgentLounges.rememberStandaloneLounges(
                        content.baseSnapshot.server.id.value,
                        content.baseSnapshot.standaloneLounges
                    )
                }
            }
            contentByServer[content.baseSnapshot.server.id] = content
            content.baseSnapshot.sidebarOrder?.let { sidebarOrder ->
                sidebarOrderByServer[content.baseSnapshot.server.id] = sidebarOrder
            }
        }
        _state.value = finalState
        if (intent != null) {
            persistSlices.forEach { slice ->
                slice.onTransition(previous = previousState, intent = intent, next = finalState)
            }
        }
        diagnosticsLogger(
            "shared_home_state_change reason=$diagnosticsReason " +
                "previous=${previousState.toSharedHomeStateDiagnosticsSummary()} " +
                "next=${finalState.toSharedHomeStateDiagnosticsSummary()}"
        )
        return true
    }

}

private val HomeDirectMessageRow.isAgentDirectMessage: Boolean
    get() =
        kind == ConversationKind.DirectMessage &&
            directMessagePeerType.equals("agent", ignoreCase = true)

class SharedHomeViewModel(
    authStore: RaftAuthSessionStore,
    dataSource: SharedHomeDataSource,
    diagnosticsLogger: (String) -> Unit = {},
    loadSidebarOrder: suspend (ServerId) -> DataResult<SettingsServerSidebarOrderSnapshot> = { _ ->
        DataResult.Empty(EmptyReason.NoSettingsAvailable)
    },
    updateSidebarOrder: suspend (SettingsServerSidebarOrderUpdateRequest) -> DataResult<SettingsServerSidebarOrderSnapshot> = {
        DataResult.Empty(EmptyReason.NoSettingsAvailable)
    },
    markChannelReadAll: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
        DataResult.Empty(EmptyReason.NoMessages)
    },
    markChannelUnread: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
        DataResult.Empty(EmptyReason.NoMessages)
    },
    archiveChannel: suspend (ChannelId) -> DataResult<ChannelArchiveResult> = {
        DataResult.Empty(EmptyReason.NoChannels)
    },
    pinUpdateFailureCallback: (String) -> Unit = {},
    pinUpdateFailureWithTraceCallback: ((String, String?) -> Unit)? = null,
    persistSlices: List<MviPersistSlice<SharedHomeState, SharedHomeIntent>> = emptyList()
) : ViewModel() {
    // Confine SharedHomeStore writes to RaftStoreThreading.dispatcher instead of viewModelScope
    // (which runs on Main and triggers `store_write_off_dispatcher` violations on secondary routes).
    private val storeScope = RaftStoreThreading.newScope()
    private val storeDelegate =
        lazy {
            SharedHomeStore(
                authStore = authStore,
                dataSource = dataSource,
                scope = storeScope,
                diagnosticsLogger = diagnosticsLogger,
                loadSidebarOrder = loadSidebarOrder,
                updateSidebarOrder = updateSidebarOrder,
                markChannelReadAll = markChannelReadAll,
                markChannelUnread = markChannelUnread,
                archiveChannel = archiveChannel,
                pinUpdateFailureCallback = pinUpdateFailureCallback,
                pinUpdateFailureWithTraceCallback = pinUpdateFailureWithTraceCallback,
                persistSlices = persistSlices,
                realtimeMachineNotificationDelayMillis = ::defaultRealtimeMachineNotificationDelayMillis,
            )
        }
    private val store: SharedHomeStore by storeDelegate
    val state: StateFlow<SharedHomeState>
        get() = store.state

    fun dispatch(intent: SharedHomeIntent) {
        store.dispatch(intent)
    }

    @RaftCoreInternalApi fun clear() {
        onCleared()
    }

    override fun onCleared() {
        val initializedStore = if (storeDelegate.isInitialized()) store else null
        storeScope.cancel()
        if (initializedStore != null) {
            // Run clear() on the serial store dispatcher so it executes strictly after any
            // in-flight storeScope task unwinds instead of mutating store maps from Main.
            CoroutineScope(RaftStoreThreading.dispatcher).launch {
                initializedStore.clear()
            }
        }
        super.onCleared()
    }
}

/**
 * #81: derive an [AppBadgeCount] from a freshly loaded snapshot. Centralized
 * so every code path (cached load, network load, realtime increment) goes
 * through the same provenance + freshness rules. KDoc mirrors [AppBadgeCount].
 */
@RaftCoreInternalApi fun snapshotToBadgeCount(
    snapshot: HomeSnapshot,
    selectedServerId: build.raft.app.model.ServerId?,
    isStale: Boolean = false,
    nowMillis: () -> Long = { defaultNowMillis() }
): AppBadgeCount =
    AppBadgeCount(
        count =
            when (snapshot.unreadSource) {
                AppBadgeSource.ACTIVITY_UNREAD_SUMMARY,
                AppBadgeSource.SERVER_UNREAD_SUMMARY -> snapshot.unreadTotal
                AppBadgeSource.DISABLED -> 0
                AppBadgeSource.CHANNEL_DM_FALLBACK,
                AppBadgeSource.UNKNOWN -> snapshot.unmutedUnreadTotal()
            },
        source = snapshot.unreadSource,
        selectedServerId = selectedServerId,
        lastUpdated = nowMillis(),
        isStale = isStale
    )

private fun HomeSnapshot.unmutedUnreadTotal(): Int =
    (channels.asSequence() + directMessages.asSequence())
        .filterNot { it.activityMuted }
        .sumOf { it.unreadCount.coerceAtLeast(0) }

private fun HomeSnapshot.findHomeConversation(conversationId: String): HomeConversationRow? =
    (channels + directMessages).firstOrNull { it.matchesHomeConversation(conversationId) }
        // Agent Lounge v0: a Lounge row's menu and page act on a conversation no list holds.
        ?: agentLoungeConversationRow(conversationId)

private data class SidebarOrderFieldGenerations(
    val channelOrder: Long = 0L,
    val channelSortMode: Long = 0L,
    val jointChannelSortMode: Long = 0L,
    val dmOrder: Long = 0L,
    val dmSortMode: Long = 0L,
    val pinnedOrder: Long = 0L,
    val pinnedSortMode: Long = 0L,
    val sections: Long = 0L,
)

private data class SidebarOrderFetchFence(
    val serverId: ServerId?,
    val generation: Long,
    val pinChangeVersion: Long,
    val startedDuringMutation: Boolean,
)

private data class PinnedToggleTarget(
    val conversationId: String,
    val item: SettingsServerSidebarPinnedItem
)

private fun HomeSnapshot.pinnedToggleTarget(intent: SharedHomeIntent.TogglePinned): PinnedToggleTarget {
    val conversationId = intent.conversationId
    val explicitKind = intent.pinnedKind?.trim()?.lowercase()
    val explicitId = intent.pinnedId?.trim()?.takeIf { it.isNotBlank() }
    if (explicitKind in setOf("channel", "agent", "human") && explicitId != null) {
        return PinnedToggleTarget(
            conversationId = conversationId,
            item = SettingsServerSidebarPinnedItem(kind = explicitKind.orEmpty(), id = explicitId)
        )
    }
    val directMessage =
        directMessages.firstOrNull { row ->
            row.threadId.value == conversationId || row.channelId.value == conversationId
        }
    val peerType = directMessage?.directMessagePeerType?.lowercase()
    val memberId = directMessage?.presenceMemberId?.value?.takeIf { it.isNotBlank() }
    val item =
        when (peerType) {
            "agent" -> memberId?.let { SettingsServerSidebarPinnedItem(kind = "agent", id = it) }
            "human", "user" -> memberId?.let { SettingsServerSidebarPinnedItem(kind = "human", id = it) }
            else -> null
        } ?: SettingsServerSidebarPinnedItem(kind = "channel", id = conversationId)
    return PinnedToggleTarget(conversationId = conversationId, item = item)
}

private fun SettingsServerSidebarOrderSnapshot.withToggledPinnedTarget(
    target: PinnedToggleTarget
): SettingsServerSidebarOrderSnapshot {
    val current = typedPinnedOrLegacy()
    val isPinned = current.any { it.matchesPinnedTarget(target) } || legacyPinnedContains(target)
    val withoutTarget = current.filterNot { it.matchesPinnedTarget(target) }
    val nextPinned = if (isPinned) withoutTarget else withoutTarget + target.item
    return withCanonicalTypedPinned(nextPinned)
}

private fun SettingsServerSidebarOrderSnapshot.withRestoredPinnedTarget(
    target: PinnedToggleTarget,
    wasPinned: Boolean,
    previousPinnedIndex: Int,
    removedPlacements: List<SettingsServerSidebarSectionPlacement>,
): SettingsServerSidebarOrderSnapshot {
    val current = typedPinnedOrLegacy()
    return if (!wasPinned) {
        val withoutTarget = current.filterNot { it.matchesPinnedTarget(target) }
        val knownSectionIds = customSections.map { it.id }.toSet()
        val restoredPlacements =
            removedPlacements.fold(sectionPlacements) { acc, placement ->
                val sectionStillExists = placement.sectionId in knownSectionIds
                val alreadyPlaced = acc.any { it.kind == placement.kind && it.id == placement.id }
                if (sectionStillExists && !alreadyPlaced) acc + placement else acc
            }
        withCanonicalTypedPinned(withoutTarget).copy(sectionPlacements = restoredPlacements)
    } else {
        if (current.any { it.matchesPinnedTarget(target) }) {
            this
        } else {
            val insertAt =
                if (previousPinnedIndex >= 0) {
                    previousPinnedIndex.coerceAtMost(current.size)
                } else {
                    current.size
                }
            val nextPinned = current.toMutableList().apply { add(insertAt, target.item) }
            withCanonicalTypedPinned(nextPinned)
        }
    }
}

/** task #512: unpin without toggling — used when a conversation moves into a custom section. */
/**
 * Place [conversationId] in custom section [sectionId] (null: back to its
 * default section). Web parity (Sidebar.tsx moveItemToCustomSection): moving
 * into a custom section unpins the conversation, so the pinned and sectioned
 * states stay mutually exclusive. The placement key follows the conversation
 * type — agent-peer DMs key by their agent member id (kind "agent"), everything
 * else by channel id (kind "channel") — matching web's movable-item derivation
 * and the UI's placement resolution.
 */
private fun SettingsServerSidebarOrderSnapshot.withConversationInSection(
    home: HomeSnapshot,
    conversationId: String,
    sectionId: String?
): SettingsServerSidebarOrderSnapshot {
    val pinnedTarget = home.pinnedToggleTarget(SharedHomeIntent.TogglePinned(conversationId))
    val wasPinned = typedPinnedOrLegacy().any { it.matchesPinnedTarget(pinnedTarget) } || legacyPinnedContains(pinnedTarget)
    val row = home.findHomeConversation(conversationId)
    val (placementKind, placementId) =
        sidebarSectionPlacementKindId(
            peerType = row?.directMessagePeerType,
            presenceMemberId = row?.presenceMemberId?.value,
            conversationId = conversationId
        )
    // Strip any legacy `channel:<conversationId>` alias when placing or removing an
    // agent DM keyed by `agent:<memberId>` (mirroring togglePinned's dual-key cleanup),
    // so an agent DM never accumulates both `channel:<dmId>` and `agent:<memberId>`
    // placements on the server.
    val cleanedPlacements =
        if (placementKind == SIDEBAR_SECTION_ITEM_KIND_AGENT) {
            removeSidebarItemPlacement(sectionPlacements, SIDEBAR_SECTION_ITEM_KIND_CHANNEL, conversationId)
        } else {
            sectionPlacements
        }
    val nextPlacements =
        if (sectionId == null) {
            removeSidebarItemPlacement(cleanedPlacements, placementKind, placementId)
        } else {
            moveSidebarItemToCustomSection(cleanedPlacements, placementKind, placementId, sectionId)
        }
    val next = if (sectionId != null && wasPinned) withoutPinnedTarget(pinnedTarget) else this
    return next.copy(sectionPlacements = nextPlacements)
}

private fun SettingsServerSidebarOrderSnapshot.withoutPinnedTarget(
    target: PinnedToggleTarget
): SettingsServerSidebarOrderSnapshot =
    withCanonicalTypedPinned(typedPinnedOrLegacy().filterNot { it.matchesPinnedTarget(target) })

@RaftCoreInternalApi fun SettingsServerSidebarOrderSnapshot.typedPinnedOrLegacy(): List<SettingsServerSidebarPinnedItem> {
    if (pinned.isNotEmpty()) return pinned
    val orderedIds =
        (pinnedOrder + pinnedChannelIds + pinnedAgentIds)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    return orderedIds.mapNotNull { id ->
        when {
            id in pinnedAgentIds -> SettingsServerSidebarPinnedItem(kind = "agent", id = id)
            id in pinnedChannelIds -> SettingsServerSidebarPinnedItem(kind = "channel", id = id)
            else -> null
        }
    }
}

private fun SettingsServerSidebarOrderSnapshot.legacyPinnedContains(target: PinnedToggleTarget): Boolean =
    target.conversationId in pinnedChannelIds ||
        (target.item.kind == "agent" && target.item.id in pinnedAgentIds) ||
        target.item.id in pinnedOrder ||
        target.conversationId in pinnedOrder

private fun SettingsServerSidebarPinnedItem.matchesPinnedTarget(target: PinnedToggleTarget): Boolean =
    kind == target.item.kind && id == target.item.id ||
        kind == "channel" && id == target.conversationId

/**
 * The pinned ref behind a Pinned-section row id: a ref whose own id is [rowId] (a channel,
 * or a member row shown before its DM exists), else the agent/human ref of the DM
 * conversation [rowId] names. Null for a row that is not pinned.
 */
@RaftCoreInternalApi fun HomeSnapshot.resolvePinnedRefForRow(
    rowId: String,
    pinned: List<SettingsServerSidebarPinnedItem>
): SettingsServerSidebarPinnedItem? {
    val id = rowId.trim().takeIf { it.isNotBlank() } ?: return null
    pinned.firstOrNull { it.id == id }?.let { return it }
    val directMessage =
        directMessages.firstOrNull { row -> row.threadId.value == id || row.channelId.value == id } ?: return null
    val memberId = directMessage.presenceMemberId?.value?.takeIf { it.isNotBlank() } ?: return null
    val kind =
        when (directMessage.directMessagePeerType?.trim()?.lowercase()) {
            "agent" -> "agent"
            "human", "user" -> "human"
            else -> null
        }
    return pinned.firstOrNull { ref -> ref.id == memberId && (kind == null || ref.kind == kind) }
}

private fun SettingsServerSidebarOrderSnapshot.withCanonicalTypedPinned(
    nextPinned: List<SettingsServerSidebarPinnedItem>
): SettingsServerSidebarOrderSnapshot =
    copy(
        pinned = nextPinned,
        pinnedChannelIds = nextPinned.filter { it.kind == "channel" }.map { it.id },
        pinnedAgentIds = nextPinned.filter { it.kind == "agent" }.map { it.id },
        pinnedOrder = nextPinned.map { it.id }
    )

private data class ChannelActivityMuteRequest(
    val id: Long,
    val muted: Boolean
)

private enum class SharedHomeChannelFoldEvent(val wireName: String) {
    Hydrate("hydrate"),
    HydrateDirectMessage("hydrate:dm"),
    Ensure("ensure"),
    Patch("patch"),
    Remove("remove"),
    TouchActivity("touch-activity"),
    Mute("mute")
}

private fun SharedHomeIntent.toSharedHomeIntentDiagnosticsLabel(): String =
    when (this) {
        SharedHomeIntent.Start -> "${SharedHomeChannelFoldEvent.Hydrate.wireName}:start"
        SharedHomeIntent.Refresh -> "${SharedHomeChannelFoldEvent.Hydrate.wireName}:refresh"
        SharedHomeIntent.ForegroundRefresh -> "${SharedHomeChannelFoldEvent.Hydrate.wireName}:foreground"
        SharedHomeIntent.ToggleServerSwitcher -> "${SharedHomeChannelFoldEvent.Patch.wireName}:server-switcher"
        SharedHomeIntent.DismissServerSwitcher -> "${SharedHomeChannelFoldEvent.Patch.wireName}:server-switcher-dismiss"
        is SharedHomeIntent.ToggleServerDrawerSection ->
            "${SharedHomeChannelFoldEvent.Patch.wireName}:server-drawer-toggle:${serverId.value}"
        is SharedHomeIntent.RetryServerDrawerSection ->
            "${SharedHomeChannelFoldEvent.Hydrate.wireName}:server-drawer-retry:${serverId.value}"
        is SharedHomeIntent.SelectConversation -> "${SharedHomeChannelFoldEvent.Patch.wireName}:select:$threadId"
        SharedHomeIntent.ClearSelectedConversation -> "${SharedHomeChannelFoldEvent.Patch.wireName}:select:_"
        is SharedHomeIntent.SelectTopAction -> "${SharedHomeChannelFoldEvent.Patch.wireName}:top-action:$action"
        is SharedHomeIntent.SelectServer -> "${SharedHomeChannelFoldEvent.Hydrate.wireName}:server:$serverId"
        is SharedHomeIntent.ApplyRealtimeEvent -> "${event.toSharedHomeChannelFoldEvent().wireName}:$serverId:${event.toSharedHomeRealtimeEventDiagnosticsLabel()}"
        is SharedHomeIntent.ApplyBackgroundServerUnreadEvent ->
            "${SharedHomeChannelFoldEvent.Patch.wireName}:background-unread:$serverId:${event.toSharedHomeRealtimeEventDiagnosticsLabel()}"
        SharedHomeIntent.RefreshNotifications -> "${SharedHomeChannelFoldEvent.Patch.wireName}:notifications-refresh"
        is SharedHomeIntent.UpsertNotification -> "${SharedHomeChannelFoldEvent.Patch.wireName}:notification:${notification.id}"
        is SharedHomeIntent.DismissNotification -> "${SharedHomeChannelFoldEvent.Patch.wireName}:notification-dismiss:$id"
        is SharedHomeIntent.ChannelCreated -> "${SharedHomeChannelFoldEvent.Ensure.wireName}:${channel.threadId.value}"
        is SharedHomeIntent.ChannelJoined -> "${SharedHomeChannelFoldEvent.Patch.wireName}:joined:${channelId.value}"
        is SharedHomeIntent.ChannelMembershipEnded -> "${SharedHomeChannelFoldEvent.Remove.wireName}:ended:${channelId.value}"
        is SharedHomeIntent.ChannelProfileUpdated ->
            "${SharedHomeChannelFoldEvent.Patch.wireName}:channel-profile:${channelId.value}"
        is SharedHomeIntent.SetSurfaceVisible -> "${SharedHomeChannelFoldEvent.Patch.wireName}:surface-visible:$visible"
        is SharedHomeIntent.TogglePinned -> "${SharedHomeChannelFoldEvent.Patch.wireName}:pin:$conversationId"
        is SharedHomeIntent.SetPinnedSortMode -> "${SharedHomeChannelFoldEvent.Patch.wireName}:pinned-sort:$mode"
        is SharedHomeIntent.SetChannelSortMode -> "${SharedHomeChannelFoldEvent.Patch.wireName}:channel-sort:$mode"
        is SharedHomeIntent.SetJointChannelSortMode -> "${SharedHomeChannelFoldEvent.Patch.wireName}:joint-channel-sort:$mode"
        is SharedHomeIntent.CreateSidebarSection -> "${SharedHomeChannelFoldEvent.Patch.wireName}:section-create:$name"
        is SharedHomeIntent.BulkMoveSidebarItems -> "${SharedHomeChannelFoldEvent.Patch.wireName}:section-bulk-move:${entries.size}"
        is SharedHomeIntent.PlaceNewChannelInSidebar -> "${SharedHomeChannelFoldEvent.Patch.wireName}:place-new-channel:$channelId"
        is SharedHomeIntent.UndoBulkMoveSidebarItems -> "${SharedHomeChannelFoldEvent.Patch.wireName}:section-bulk-undo:${undo.size}"
        is SharedHomeIntent.RenameSidebarSection -> "${SharedHomeChannelFoldEvent.Patch.wireName}:section-rename:$sectionId"
        is SharedHomeIntent.DeleteSidebarSection -> "${SharedHomeChannelFoldEvent.Patch.wireName}:section-delete:$sectionId"
        is SharedHomeIntent.MoveConversationToSection -> "${SharedHomeChannelFoldEvent.Patch.wireName}:section-move:$conversationId:${sectionId ?: "default"}"
        is SharedHomeIntent.SetSidebarSectionSortMode -> "${SharedHomeChannelFoldEvent.Patch.wireName}:section-sort:$sectionId:$mode"
        is SharedHomeIntent.ReorderSidebar -> "${SharedHomeChannelFoldEvent.Patch.wireName}:sidebar-order:${channelOrder?.size ?: 0}/${jointChannelOrder?.size ?: 0}/${dmOrder?.size ?: 0}/${pinnedOrder?.size ?: 0}"
        is SharedHomeIntent.ReorderServers -> "${SharedHomeChannelFoldEvent.Patch.wireName}:server-order:${serverOrder.size}"
        SharedHomeIntent.SyncSessionServers -> "${SharedHomeChannelFoldEvent.Patch.wireName}:session-servers"
        is SharedHomeIntent.MarkRead -> "${SharedHomeChannelFoldEvent.Patch.wireName}:read:$conversationId"
        is SharedHomeIntent.MarkUnread -> "${SharedHomeChannelFoldEvent.Patch.wireName}:unread:$conversationId"
        is SharedHomeIntent.MarkConversationReadAll -> "${SharedHomeChannelFoldEvent.Patch.wireName}:read-all:$conversationId"
        is SharedHomeIntent.ProjectThreadUnfollow -> "${SharedHomeChannelFoldEvent.Patch.wireName}:thread-unfollow:$threadChannelId:$phase"
        is SharedHomeIntent.NoteLoungeThreadFollowed -> "${SharedHomeChannelFoldEvent.Patch.wireName}:lounge-follow:${parentChannelId ?: threadChannelId ?: "_"}"
        is SharedHomeIntent.MarkFollowedThreadRead -> "${SharedHomeChannelFoldEvent.Patch.wireName}:thread-read:$threadChannelId"
        is SharedHomeIntent.CloseDirectMessage -> "${SharedHomeChannelFoldEvent.Remove.wireName}:dm:$conversationId"
        is SharedHomeIntent.ReopenClosedConversation -> "${SharedHomeChannelFoldEvent.Patch.wireName}:reopen:$conversationId"
        is SharedHomeIntent.OwnMessagesSent -> "${SharedHomeChannelFoldEvent.Patch.wireName}:own-sent:$serverId:${channelIds.size}"
        is SharedHomeIntent.ArchiveChannel -> "${SharedHomeChannelFoldEvent.Remove.wireName}:archive:$conversationId"
        is SharedHomeIntent.LeaveChannel -> "${SharedHomeChannelFoldEvent.Remove.wireName}:leave:$conversationId"
        is SharedHomeIntent.SetChannelActivityMuted -> "${SharedHomeChannelFoldEvent.Mute.wireName}:$conversationId:$muted"
        is SharedHomeIntent.ApplyPerReceiverReadState -> "read_state:${update.serverId.value}:${update.channelId.value}:${update.version}"
        is SharedHomeIntent.ApplyPerReceiverNotificationPrefs -> "notification_prefs:${update.serverId.value}:${update.channelId.value}:${update.version}"
        is SharedHomeIntent.ApplyPerReceiverServerOrder -> "server_order:${update.serverId.value}:${update.version}"
        is SharedHomeIntent.ApplyPerReceiverPinned -> "pinned:${update.serverId.value}:${update.version}"
        is SharedHomeIntent.ApplyReadReceiptPrediction -> "read_prediction:${prediction.channelId.value}:${prediction.revision}"
        is SharedHomeIntent.ApplyReadReceiptFailure -> "read_failure:${request.channelId.value}:${request.revision}"
        is SharedHomeIntent.HydrateDirectMessagePreview -> "hydrate_dm_preview:${channelId.value}"
    }

private fun RealtimeEvent.homeRealtimeMessages(): List<Message> =
    when (this) {
        is MessageNew -> listOf(message)
        is SyncResumeResponse -> messages
        else -> emptyList()
    }

/**
 * Task #59, the rule of botiverse/slock #10809: a chat message the signed-in human sent
 * themself (not a system line, not one their assistant sent for them) reopens the DM it is in,
 * or the DM whose thread it is in. Returns the conversation and, for a thread reply, its parent;
 * only DM and Agent Lounge ids are ever in `hiddenDmIds` (a closed Lounge reopens the same way,
 * web slock #13880), so any other candidate matches nothing.
 */
@RaftCoreInternalApi fun List<Message>.ownRepliedConversationIds(currentMemberId: MemberId): Set<String> =
    asSequence()
        .filter { message ->
            message.author.id == currentMemberId &&
                message.author.kind == MemberKind.Human &&
                message.messageType != MessageType.System &&
                message.delegatedBy == null
        }
        .flatMap { message ->
            sequenceOf(message.channelId?.value, message.conversationContext?.parentChannelId?.value)
        }
        .filterNotNull()
        .filter { it.isNotBlank() }
        .toSet()

/** Task #59: the same order without [channelIds] in `hiddenDmIds`; returns `this` when nothing changes. */
@RaftCoreInternalApi fun SettingsServerSidebarOrderSnapshot.withDirectMessagesUnhidden(
    channelIds: Set<String>
): SettingsServerSidebarOrderSnapshot {
    if (channelIds.isEmpty() || hiddenDmIds.none { it in channelIds }) return this
    return copy(hiddenDmIds = hiddenDmIds.filterNot { it in channelIds })
}

private fun RealtimeEvent.toSharedHomeChannelFoldEvent(): SharedHomeChannelFoldEvent =
    when (this) {
        is DirectMessageCreated -> SharedHomeChannelFoldEvent.HydrateDirectMessage
        is MessageNew,
        is MessageUpdated,
        is build.raft.app.model.MessageHidden,
        is SyncResumeResponse -> SharedHomeChannelFoldEvent.TouchActivity
        is RealtimeRefreshRequired -> SharedHomeChannelFoldEvent.Hydrate
        else -> SharedHomeChannelFoldEvent.Patch
    }

private fun RealtimeEvent.toSharedHomeRealtimeEventDiagnosticsLabel(): String =
    toString().substringBefore("(").takeIf { it.isNotBlank() } ?: "RealtimeEvent"

private fun SharedHomeState.toSharedHomeStateDiagnosticsSummary(): String =
    buildString {
        append("content=")
        append(content.toSharedHomeContentDiagnosticsSummary())
        append(" selectedConversation=")
        append(selectedConversationId ?: "_")
        append(" selectedTopAction=")
        append(selectedTopAction ?: "_")
        append(" serverSwitcherExpanded=")
        append(serverSwitcherExpanded)
        append(" switchSelected=")
        append(serverSwitchState.selectedServerId ?: "_")
        append(" homeRealtimeDirty=")
        append(homeRealtimeDirty)
        append(" notifications=")
        append(notifications.size)
        append(" badge=")
        append(appBadgeCount.count)
        append(":")
        append(appBadgeCount.source)
        append(":stale=")
        append(appBadgeCount.isStale)
    }

@RaftCoreInternalApi data class HomeRealtimeMessagePatch(
    val messages: List<Message>,
    val incrementUnread: Boolean
)

private data class BackgroundUnreadScopeKey(
    val serverId: ServerId,
    val scopeId: ChannelId
)

private data class BackgroundUnreadScopeProjection(
    val countBySeq: LinkedHashMap<Long, Int> = linkedMapOf(),
    var unknownSeqCount: Int = 0
) {
    fun removeThrough(maxReadSeq: Long): Int {
        var removed = 0
        val iterator = countBySeq.iterator()
        while (iterator.hasNext()) {
            val (seq, count) = iterator.next()
            if (seq <= maxReadSeq) {
                removed += count
                iterator.remove()
            }
        }
        // A missing seq cannot be proven read by a watermark. Keep those
        // counts until the canonical unread-summary replaces the projection.
        return removed
    }

    fun trimOldestBuckets() {
        while (countBySeq.size > BackgroundUnreadSeqBucketLimit) {
            countBySeq.entries.iterator().also { iterator ->
                if (iterator.hasNext()) {
                    val oldest = iterator.next()
                    unknownSeqCount += oldest.value
                    iterator.remove()
                }
            }
        }
    }

    fun isEmpty(): Boolean = countBySeq.isEmpty() && unknownSeqCount == 0
}

private const val BackgroundUnreadSeqBucketLimit = 256

// task #322: cap on how long the first home paint waits for the concurrent sidebar-order
// fetch before publishing channels alone. Kept short so a slow pinned-order endpoint
// can't delay the channel list; the sidebar still merges on arrival when it's late.
private const val SIDEBAR_ORDER_FIRST_PAINT_WAIT_MS = 300L

/** How long a server switch may wait for the target's Home before it fails (web: 5s; phones load slower). */
@RaftCoreInternalApi const val SERVER_SWITCH_TIMEOUT_MS = 15_000L

// Reconcile loads after realtime unread raced a Home load; past this the local counts stand until the next load.
private const val MAX_REALTIME_UNREAD_RECONCILE_ROUNDS = 3

/** fb-52cc0499: hidden Home reads `servers/unread-summary` for the launcher badge at most this often. */
@RaftCoreInternalApi const val HOME_HIDDEN_SERVER_UNREAD_REFRESH_MIN_INTERVAL_MS: Long = 10_000L
private const val HOME_HIDDEN_SERVER_UNREAD_COALESCE_WINDOW_MS: Long = 1_000L

/** Task #60: a ForegroundRefresh joins a Start/ForegroundRefresh load launched at most this long ago. */
@RaftCoreInternalApi const val FOREGROUND_REFRESH_COALESCE_WINDOW_MILLIS = 1_000L

private data class HomeRealtimeConversationPatch(
    val conversation: ConversationSummary,
    val unreadIncrement: Int
)

private data class HomeRealtimeChannelRowPatch(
    val conversation: HomeChannelRow,
    val unreadIncrement: Int
)

private data class HomeRealtimeDirectMessageRowPatch(
    val conversation: HomeDirectMessageRow,
    val unreadIncrement: Int
)

@RaftCoreInternalApi fun HomeSnapshot.withRealtimeMessages(
    patch: HomeRealtimeMessagePatch,
    activeConversationId: String?
): HomeSnapshot {
    if (patch.messages.isEmpty()) return this
    var next = this
    patch.messages
        .groupBy { message -> message.channelId ?: ChannelId(message.threadId.value) }
        .forEach { (streamChannelId, streamMessages) ->
            next =
                next.withRealtimeMessagesForStream(
                    streamChannelId = streamChannelId,
                    messages = streamMessages,
                    incrementUnread = patch.incrementUnread,
                    activeConversationId = activeConversationId
                )
        }
    return next
}

private fun HomeSnapshot.withRealtimeMessagesForStream(
    streamChannelId: ChannelId,
    messages: List<Message>,
    incrementUnread: Boolean,
    activeConversationId: String?
): HomeSnapshot {
    val latest = messages.maxByOrNull { it.seq ?: Long.MIN_VALUE } ?: return this
    val channelIndex = channels.indexOfFirst { it.messageStreamChannelId() == streamChannelId }
    val directMessageIndex =
        if (channelIndex < 0) {
            directMessages.indexOfFirst { it.messageStreamChannelId() == streamChannelId }
        } else {
            -1
        }
    if (channelIndex < 0 && directMessageIndex < 0) {
        return withRealtimeAgentLoungeMessages(streamChannelId, messages, latest, incrementUnread, activeConversationId)
    }
    return if (channelIndex >= 0) {
        val currentConversation = channels[channelIndex]
        val conversationPatch =
            currentConversation.withRealtimePreview(
                latest = latest,
                messages = messages,
                incrementUnread = incrementUnread,
                activeConversationId = activeConversationId,
                currentMemberId = currentMember.id.value
            )
        if (conversationPatch.conversation == currentConversation) return this
        val nextUnreadTotal = (unreadTotal + conversationPatch.unreadIncrement).coerceAtLeast(0)
        val nextServerUnreadCount = (server.unreadCount + conversationPatch.unreadIncrement).coerceAtLeast(0)
        copy(
            channels = channels.replaceAt(channelIndex, conversationPatch.conversation),
            server = server.copy(unreadCount = nextServerUnreadCount),
            unreadTotal = nextUnreadTotal,
            serverUnreadCounts = serverUnreadCounts + (server.id.value to nextServerUnreadCount)
        )
    } else {
        val currentConversation = directMessages[directMessageIndex]
        val conversationPatch =
            currentConversation.withRealtimePreview(
                latest = latest,
                messages = messages,
                incrementUnread = incrementUnread,
                activeConversationId = activeConversationId,
                currentMemberId = currentMember.id.value
            )
        if (conversationPatch.conversation == currentConversation) return this
        val nextUnreadTotal = (unreadTotal + conversationPatch.unreadIncrement).coerceAtLeast(0)
        val nextServerUnreadCount = (server.unreadCount + conversationPatch.unreadIncrement).coerceAtLeast(0)
        copy(
            directMessages = directMessages.replaceAt(directMessageIndex, conversationPatch.conversation),
            server = server.copy(unreadCount = nextServerUnreadCount),
            unreadTotal = nextUnreadTotal,
            serverUnreadCounts = serverUnreadCounts + (server.id.value to nextServerUnreadCount)
        )
    }
}

/**
 * Agent Lounge v0: a message in a Lounge (in no Home list) counts on the summary its agent's DM
 * row carries, as a channel row's would: not your own, not while it is open, each message once
 * (above the newest one counted), and an @ when an unread one mentions you.
 */
private fun HomeSnapshot.withRealtimeAgentLoungeMessages(
    streamChannelId: ChannelId,
    messages: List<Message>,
    latest: Message,
    incrementUnread: Boolean,
    activeConversationId: String?
): HomeSnapshot {
    val dmIndex = directMessages.indexOfFirst { it.lounge?.channelId == streamChannelId }
    val standaloneIndex =
        if (dmIndex < 0) standaloneLounges.indexOfFirst { it.lounge.channelId == streamChannelId } else -1
    if (dmIndex < 0 && standaloneIndex < 0) return this
    val lounge =
        if (dmIndex >= 0) directMessages[dmIndex].lounge ?: return this
        else standaloneLounges[standaloneIndex].lounge
    // Post-#proj-chat:#44 non-member model (`listed != null && !joined`): humans have no channel-level
    // Lounge unread (only followed-thread unread counted by server summaries), so skip local top-level
    // unread increments while still recording mention/last-message state.
    val nonMemberChannelUnreadOff = lounge.listed != null && !lounge.joined
    val rowSeq = lounge.lastMessageSeq
    val unreadCandidates =
        if (!incrementUnread || activeConversationId == streamChannelId.value) {
            emptyList()
        } else {
            messages
                .distinctBy { it.id }
                .filter { message ->
                    message.id != lounge.lastMessageId &&
                        message.author.id != currentMember.id &&
                        (rowSeq == null || message.seq == null || message.seq > rowSeq)
                }
        }
    val mentioned = unreadCandidates.any { message -> message.mentions.mentionsUser(currentMember.id.value) }
    val newer = rowSeq == null || latest.seq == null || latest.seq >= rowSeq
    val increment = if (nonMemberChannelUnreadOff) 0 else unreadCandidates.count { it.countsUnread }
    val nextLounge =
        lounge.copy(
            unreadCount = lounge.unreadCount + increment,
            mentionCount = if (mentioned) maxOf(lounge.mentionCount, 1) else lounge.mentionCount,
            lastMessageId = if (newer) latest.id else lounge.lastMessageId,
            lastMessageSeq = if (newer) latest.seq ?: rowSeq else rowSeq,
        )
    if (nextLounge == lounge) return this
    val nextServerUnreadCount = (server.unreadCount + increment).coerceAtLeast(0)
    return if (dmIndex >= 0) {
        copy(
            directMessages = directMessages.replaceAt(dmIndex, directMessages[dmIndex].copy(lounge = nextLounge)),
            server = server.copy(unreadCount = nextServerUnreadCount),
            unreadTotal = (unreadTotal + increment).coerceAtLeast(0),
            serverUnreadCounts = serverUnreadCounts + (server.id.value to nextServerUnreadCount)
        )
    } else {
        copy(
            standaloneLounges =
                standaloneLounges.replaceAt(
                    standaloneIndex,
                    standaloneLounges[standaloneIndex].copy(lounge = nextLounge)
                ),
            server = server.copy(unreadCount = nextServerUnreadCount),
            unreadTotal = (unreadTotal + increment).coerceAtLeast(0),
            serverUnreadCounts = serverUnreadCounts + (server.id.value to nextServerUnreadCount)
        )
    }
}

private fun HomeChannelRow.withRealtimePreview(
    latest: Message,
    messages: List<Message>,
    incrementUnread: Boolean,
    activeConversationId: String?,
    currentMemberId: String
): HomeRealtimeChannelRowPatch {
    val patch =
        toConversationSummary().withRealtimePreview(
            latest = latest,
            messages = messages,
            incrementUnread = incrementUnread,
            activeConversationId = activeConversationId,
            currentMemberId = currentMemberId
        )
    return HomeRealtimeChannelRowPatch(patch.conversation.toHomeChannelRow(), patch.unreadIncrement)
}

private fun HomeDirectMessageRow.withRealtimePreview(
    latest: Message,
    messages: List<Message>,
    incrementUnread: Boolean,
    activeConversationId: String?,
    currentMemberId: String
): HomeRealtimeDirectMessageRowPatch {
    val patch =
        toConversationSummary().withRealtimePreview(
            latest = latest,
            messages = messages,
            incrementUnread = incrementUnread,
            activeConversationId = activeConversationId,
            currentMemberId = currentMemberId
        )
    return HomeRealtimeDirectMessageRowPatch(patch.conversation.toHomeDirectMessageRow(), patch.unreadIncrement)
}

private fun ConversationSummary.withRealtimePreview(
    latest: Message,
    messages: List<Message>,
    incrementUnread: Boolean,
    activeConversationId: String?,
    currentMemberId: String
): HomeRealtimeConversationPatch {
    if (!incrementUnread && latest.id != lastMessageId) {
        return HomeRealtimeConversationPatch(this, unreadIncrement = 0)
    }
    val isActiveConversation =
        activeConversationId != null &&
            (
                threadId.value == activeConversationId ||
                    channelId?.value == activeConversationId ||
                    messageStreamChannelId().value == activeConversationId
                )
    // Exact catch-up (slock #10982) can deliver a message twice: live, then in a `sync:resume` batch.
    // A message is new for this row only above the row's `lastMessageSeq`; a seq-less one keeps the
    // previous id-only rule.
    val rowSeq = lastMessageSeq
    val unreadCandidates =
        if (!incrementUnread || isActiveConversation) {
            emptyList()
        } else {
            messages
                .distinctBy { it.id }
                .filter { message ->
                    message.id != lastMessageId &&
                        message.author.id.value != currentMemberId &&
                        (rowSeq == null || message.seq == null || message.seq > rowSeq)
                }
        }
    val unreadIncrement = unreadCandidates.count { it.countsUnread }
    // Web projects `hasMention` from the live messages it holds: a mention lights `@` even on a
    // history-only (`countsUnread == false`) notice (slock #16667).
    val mentioned = unreadCandidates.any { message -> message.mentions.mentionsUser(currentMemberId) }
    val withUnread =
        copy(
            mentionCount = if (mentioned) maxOf(mentionCount, 1) else mentionCount,
            mentionCountKnown = mentionCountKnown || mentioned,
            unreadCount = unreadCount + unreadIncrement,
            firstUnreadMessageId = firstUnreadMessageId ?: unreadCandidates.firstOrNull()?.id,
            unreadCountKnown = unreadCountKnown || unreadIncrement > 0
        )
    // A late or repeated message below the row's latest never replaces its preview (nor lowers
    // `lastMessageSeq`, which would let the next repeat count again).
    val next =
        if (rowSeq != null && latest.seq != null && latest.seq < rowSeq) {
            withUnread
        } else {
            withUnread.copy(
                lastMessageId = latest.id,
                lastMessageSeq = latest.seq ?: lastMessageSeq,
                lastMessagePreview = latest.body,
                lastMessageAt = latest.timestampLabel,
                lastMessageSenderName = latest.shownAuthorName()
            )
        }
    return HomeRealtimeConversationPatch(next, unreadIncrement)
}

private data class HomeOptimisticRowBaselineKey(
    val serverId: ServerId,
    val streamChannelId: ChannelId,
)

private data class HomeOptimisticRowBaseline(
    val localMessageId: String,
    val lastMessageId: MessageId?,
    val lastMessageSeq: Long?,
    val lastMessagePreview: String?,
    val lastMessageAt: String?,
    val lastMessageSenderName: String?,
)

private fun HomeSnapshot.findTopLevelConversationRow(streamChannelId: ChannelId): HomeConversationRow? =
    channels.firstOrNull { it.messageStreamChannelId() == streamChannelId }
        ?: directMessages.firstOrNull { it.messageStreamChannelId() == streamChannelId }

private fun HomeSnapshot.withLocalOptimisticPreview(
    streamChannelId: ChannelId,
    localMessageId: MessageId,
    preview: String,
    timestampLabel: String,
    senderName: String?,
): HomeSnapshot {
    val channelIndex = channels.indexOfFirst { it.messageStreamChannelId() == streamChannelId }
    if (channelIndex >= 0) {
        val row = channels[channelIndex]
        val updated =
            row.copy(
                lastMessageId = localMessageId,
                lastMessagePreview = preview,
                lastMessageAt = timestampLabel.ifBlank { row.lastMessageAt },
                lastMessageSenderName = senderName ?: row.lastMessageSenderName,
            )
        return if (updated == row) this else copy(channels = channels.replaceAt(channelIndex, updated))
    }
    val dmIndex = directMessages.indexOfFirst { it.messageStreamChannelId() == streamChannelId }
    if (dmIndex >= 0) {
        val row = directMessages[dmIndex]
        val updated =
            row.copy(
                lastMessageId = localMessageId,
                lastMessagePreview = preview,
                lastMessageAt = timestampLabel.ifBlank { row.lastMessageAt },
                lastMessageSenderName = senderName ?: row.lastMessageSenderName,
            )
        return if (updated == row) this else copy(directMessages = directMessages.replaceAt(dmIndex, updated))
    }
    return this
}

private fun HomeSnapshot.withRevertedLocalOptimisticPreview(
    streamChannelId: ChannelId,
    localMessageId: String,
    baseline: HomeOptimisticRowBaseline,
): HomeSnapshot {
    val channelIndex = channels.indexOfFirst { it.messageStreamChannelId() == streamChannelId }
    if (channelIndex >= 0) {
        val row = channels[channelIndex]
        if (row.lastMessageId?.value != localMessageId) return this
        val restored =
            row.copy(
                lastMessageId = baseline.lastMessageId,
                lastMessageSeq = baseline.lastMessageSeq,
                lastMessagePreview = baseline.lastMessagePreview,
                lastMessageAt = baseline.lastMessageAt,
                lastMessageSenderName = baseline.lastMessageSenderName,
            )
        return if (restored == row) this else copy(channels = channels.replaceAt(channelIndex, restored))
    }
    val dmIndex = directMessages.indexOfFirst { it.messageStreamChannelId() == streamChannelId }
    if (dmIndex >= 0) {
        val row = directMessages[dmIndex]
        if (row.lastMessageId?.value != localMessageId) return this
        val restored =
            row.copy(
                lastMessageId = baseline.lastMessageId,
                lastMessageSeq = baseline.lastMessageSeq,
                lastMessagePreview = baseline.lastMessagePreview,
                lastMessageAt = baseline.lastMessageAt,
                lastMessageSenderName = baseline.lastMessageSenderName,
            )
        return if (restored == row) this else copy(directMessages = directMessages.replaceAt(dmIndex, restored))
    }
    return this
}

private fun HomeSnapshot.withLocalLatestMessagePreviewPatch(
    streamChannelId: ChannelId,
    messageId: MessageId,
    nextPreview: String?,
): HomeSnapshot {
    val channelIndex = channels.indexOfFirst { it.messageStreamChannelId() == streamChannelId }
    if (channelIndex >= 0) {
        val row = channels[channelIndex]
        if (row.lastMessageId != messageId) return this
        val updated = row.copy(lastMessagePreview = nextPreview)
        return if (updated == row) this else copy(channels = channels.replaceAt(channelIndex, updated))
    }
    val dmIndex = directMessages.indexOfFirst { it.messageStreamChannelId() == streamChannelId }
    if (dmIndex >= 0) {
        val row = directMessages[dmIndex]
        if (row.lastMessageId != messageId) return this
        val updated = row.copy(lastMessagePreview = nextPreview)
        return if (updated == row) this else copy(directMessages = directMessages.replaceAt(dmIndex, updated))
    }
    return this
}

private fun SharedHomeContentState.toSharedHomeContentDiagnosticsSummary(): String =
    when (this) {
        is SharedHomeContentState.Loading ->
            "Loading(session=${session?.currentServerId ?: "_"})"
        is SharedHomeContentState.Empty ->
            "Empty(session=${session.currentServerId ?: "_"})"
        is SharedHomeContentState.Error ->
            "Error($code,session=${session?.currentServerId ?: "_"})"
        is SharedHomeContentState.Content ->
            "Content(server=${snapshot.server.id.value},channels=${snapshot.channels.size},dms=${snapshot.directMessages.size}," +
                "channelDrafts=${snapshot.channels.count { it.hasDraft }},dmDrafts=${snapshot.directMessages.count { it.hasDraft }}," +
                "refreshing=$contentRefreshing,unread=${snapshot.unreadTotal}:${snapshot.unreadSource})"
    }

@RaftCoreInternalApi fun HomeSnapshot.withConversationUnread(
    conversationId: String,
    unreadCount: Int
): HomeSnapshot {
    var delta = 0
    // Web `clearUnread`: reading a conversation drops its count and its mention flag together.
    fun HomeChannelRow.updated(): HomeChannelRow {
        if (!matchesHomeConversation(conversationId)) return this
        val nextUnread = unreadCount.coerceAtLeast(0)
        delta += nextUnread - this.unreadCount
        return copy(
            unreadCount = nextUnread,
            unreadCountKnown = true,
            firstUnreadMessageId = if (nextUnread > 0) firstUnreadMessageId else null,
            mentionCount = if (nextUnread > 0) mentionCount else 0
        )
    }
    fun HomeDirectMessageRow.updated(): HomeDirectMessageRow {
        if (!matchesHomeConversation(conversationId)) {
            // Agent Lounge v0: the Lounge's unread and @ live on its agent's DM row.
            val carried = this.lounge?.takeIf { it.channelId.value == conversationId } ?: return this
            val nextLoungeUnread = unreadCount.coerceAtLeast(0)
            delta += nextLoungeUnread - carried.unreadCount
            return copy(
                lounge = carried.copy(
                    unreadCount = nextLoungeUnread,
                    mentionCount = if (nextLoungeUnread > 0) carried.mentionCount else 0
                )
            )
        }
        val nextUnread = unreadCount.coerceAtLeast(0)
        delta += nextUnread - this.unreadCount
        return copy(
            unreadCount = nextUnread,
            unreadCountKnown = true,
            firstUnreadMessageId = if (nextUnread > 0) firstUnreadMessageId else null,
            mentionCount = if (nextUnread > 0) mentionCount else 0
        )
    }
    val nextChannels = channels.map { it.updated() }
    val nextDirectMessages = directMessages.map { it.updated() }
    val nextStandaloneLounges =
        standaloneLounges.map { row ->
            if (row.lounge.channelId.value != conversationId) {
                row
            } else {
                val nextLoungeUnread = unreadCount.coerceAtLeast(0)
                delta += nextLoungeUnread - row.lounge.unreadCount
                row.copy(
                    lounge =
                        row.lounge.copy(
                            unreadCount = nextLoungeUnread,
                            mentionCount = if (nextLoungeUnread > 0) row.lounge.mentionCount else 0,
                        )
                )
            }
        }
    // A read of a followed thread (its id is the conversation id) clears its part of the parent mark.
    val nextThreads =
        if (unreadCount <= 0) {
            followedThreadUnread - conversationId
        } else {
            followedThreadUnread
        }
    // A read (count 0) also clears the row's "marked unread" dot: the same write clears it on the server.
    val nextMarked = if (unreadCount <= 0) markedUnreadIdsWith(conversationId, marked = false) else markedUnreadIds
    // Web `applyReadStateProjection`: a count of 0 also drops the not-joined row's new dot.
    val nextNew = if (unreadCount <= 0) newMessageIdsWithout(conversationId) else newMessageIds
    if (delta == 0) {
        return copy(
            channels = nextChannels,
            directMessages = nextDirectMessages,
            standaloneLounges = nextStandaloneLounges,
            followedThreadUnread = nextThreads,
            markedUnreadIds = nextMarked,
            newMessageIds = nextNew
        )
    }
    val nextUnreadTotal = (unreadTotal + delta).coerceAtLeast(0)
    val nextServerUnreadCount = (server.unreadCount + delta).coerceAtLeast(0)
    return copy(
        channels = nextChannels,
        directMessages = nextDirectMessages,
        standaloneLounges = nextStandaloneLounges,
        followedThreadUnread = nextThreads,
        markedUnreadIds = nextMarked,
        newMessageIds = nextNew,
        server = server.copy(unreadCount = nextServerUnreadCount),
        unreadTotal = nextUnreadTotal,
        serverUnreadCounts = serverUnreadCounts + (server.id.value to nextServerUnreadCount)
    )
}

/**
 * Lowers each conversation with a read in [pendingSeqs] to what lies above that read, so a read the
 * server has not acknowledged does not come back as a badge. Only counts change: the read cursor stays
 * the server's, also with `sync_core_read_state_v1` on, until the ack brings a real version.
 *
 * Messages above the read still count. The seq distance to the newest message is only an upper bound
 * on them, not a count: seqs have gaps and not every message counts as unread, so the server's count
 * caps it. With no newest seq for the row the server's count stands, since hiding a
 * message nobody read is worse than a badge that stays until the ack. Mentions stay while anything is
 * left, as the summary does not say which message they are on.
 */
@RaftCoreInternalApi fun HomeSnapshot.withPendingReadOverlay(pendingSeqs: Map<ChannelId, Long>): HomeSnapshot {
    if (pendingSeqs.isEmpty()) return this
    var next = this
    for (row in channels + directMessages) {
        val channelId = row.messageStreamChannelId()
        val readSeq = pendingSeqs[channelId] ?: continue
        val latestSeq =
            listOfNotNull(row.lastMessageSeq, unreadLatestActivitySeqs[channelId.value]).maxOrNull() ?: continue
        val above = (latestSeq - readSeq).coerceAtLeast(0L)
        val unread = minOf(row.unreadCount.toLong(), above).toInt()
        // A row with no count and messages above the read stays as is: its @ may be on one of them.
        if (above == 0L || unread < row.unreadCount) next = next.withConversationUnread(channelId.value, unread)
    }
    for (threadId in followedThreadUnread.keys) {
        val readSeq = pendingSeqs[ChannelId(threadId)] ?: continue
        val latestSeq = unreadLatestActivitySeqs[threadId] ?: continue
        if (latestSeq <= readSeq) next = next.withConversationUnread(threadId, 0)
    }
    return next
}

/** What a sidebar "Mark All as Read" cleared, so a failed request can put exactly that back. */
@RaftCoreInternalApi data class HomeConversationReadAllClear(
    val conversationId: String,
    val unreadCount: Int,
    val mentionCount: Int,
    val firstUnreadMessageId: MessageId?,
    /** The followed threads under the conversation that were unread, keyed by thread channel id. */
    val threads: Map<String, HomeFollowedThreadUnread>,
    /** The row was marked unread with no count (its dot), put back if the read fails. */
    val markedUnread: Boolean = false,
    /** The row carried a `hasNew` dot (not joined), put back if the read fails. */
    val hasNew: Boolean = false,
)

/** The optimistic half of "Mark All as Read": the row and every followed thread under it read. */
@RaftCoreInternalApi fun HomeSnapshot.withConversationReadAllCleared(clear: HomeConversationReadAllClear): HomeSnapshot {
    val withRow = withConversationUnread(clear.conversationId, 0)
    if (clear.threads.isEmpty()) return withRow
    return withRow.copy(followedThreadUnread = withRow.followedThreadUnread - clear.threads.keys)
}

/**
 * Rollback for a failed "Mark All as Read" / "Mark as Read". Unread that arrived while the request
 * was in flight is kept on top of what the action cleared, and a thread the summary has re-listed
 * since is left as is.
 */
@RaftCoreInternalApi fun HomeSnapshot.withConversationReadAllRestored(clear: HomeConversationReadAllClear): HomeSnapshot {
    val row = findHomeConversation(clear.conversationId)
    val withCount =
        if (row == null) {
            this
        } else {
            withConversationUnread(clear.conversationId, row.unreadCount + clear.unreadCount)
        }
    val restoredMentions = clear.mentionCount
    val withRow =
        withCount.copy(
            channels =
                withCount.channels.map { channel ->
                    if (!channel.matchesHomeConversation(clear.conversationId)) {
                        channel
                    } else {
                        channel.copy(
                            mentionCount = channel.mentionCount + restoredMentions,
                            firstUnreadMessageId = clear.firstUnreadMessageId ?: channel.firstUnreadMessageId
                        )
                    }
                },
            directMessages =
                withCount.directMessages.map { dm ->
                    if (!dm.matchesHomeConversation(clear.conversationId)) {
                        val carried = dm.lounge?.takeIf { it.channelId.value == clear.conversationId }
                        if (carried == null || restoredMentions == 0) {
                            dm
                        } else {
                            dm.copy(lounge = carried.copy(mentionCount = carried.mentionCount + restoredMentions))
                        }
                    } else {
                        dm.copy(
                            mentionCount = dm.mentionCount + restoredMentions,
                            firstUnreadMessageId = clear.firstUnreadMessageId ?: dm.firstUnreadMessageId
                        )
                    }
                },
            standaloneLounges =
                if (restoredMentions == 0) {
                    withCount.standaloneLounges
                } else {
                    withCount.standaloneLounges.map { standalone ->
                        if (standalone.lounge.channelId.value != clear.conversationId) {
                            standalone
                        } else {
                            standalone.copy(
                                lounge = standalone.lounge.copy(mentionCount = standalone.lounge.mentionCount + restoredMentions)
                            )
                        }
                    }
                }
        )
    val withMark =
        if (clear.markedUnread) {
            withRow.copy(markedUnreadIds = withRow.markedUnreadIdsWith(clear.conversationId, marked = true))
        } else {
            withRow
        }
    val withNew =
        if (clear.hasNew) {
            val scopeId = row?.messageStreamChannelId()?.value ?: clear.conversationId
            withMark.copy(newMessageIds = withMark.newMessageIds + scopeId)
        } else {
            withMark
        }
    val missingThreads = clear.threads.filterKeys { it !in withNew.followedThreadUnread }
    if (missingThreads.isEmpty()) return withNew
    return withNew.copy(followedThreadUnread = withNew.followedThreadUnread + missingThreads)
}

/**
 * Whether the Home row of [conversationId] is marked unread with no count ([HomeSnapshot.markedUnreadIds],
 * botiverse/slock #11795). Keyed by the row's read scope (its message stream channel id).
 */
@RaftCoreInternalApi fun HomeSnapshot.isConversationMarkedUnread(conversationId: String): Boolean {
    if (markedUnreadIds.isEmpty()) return false
    val row = findHomeConversation(conversationId) ?: return conversationId in markedUnreadIds
    return row.isMarkedUnreadIn(markedUnreadIds)
}

@RaftCoreInternalApi fun HomeConversationRow.isMarkedUnreadIn(markedUnreadIds: Set<String>): Boolean =
    markedUnreadIds.isNotEmpty() &&
        (messageStreamChannelId().value in markedUnreadIds || channelId?.value in markedUnreadIds)

/** Whether this channel row has new messages it cannot count ([HomeSnapshot.newMessageIds], the summary's `hasNew`). */
@RaftCoreInternalApi fun HomeConversationRow.hasNewIn(newMessageIds: Set<String>): Boolean =
    newMessageIds.isNotEmpty() &&
        (messageStreamChannelId().value in newMessageIds || channelId?.value in newMessageIds)

/** [HomeSnapshot.newMessageIds] without [conversationId]'s scope: a read of the row clears its new dot. */
@RaftCoreInternalApi fun HomeSnapshot.newMessageIdsWithout(conversationId: String): Set<String> {
    if (newMessageIds.isEmpty()) return newMessageIds
    val row = findHomeConversation(conversationId)
    val keys = setOfNotNull(conversationId, row?.messageStreamChannelId()?.value, row?.channelId?.value)
    return if (newMessageIds.none { it in keys }) newMessageIds else newMessageIds - keys
}

/** [HomeSnapshot.markedUnreadIds] with [conversationId]'s read scope set or cleared. */
@RaftCoreInternalApi fun HomeSnapshot.markedUnreadIdsWith(conversationId: String, marked: Boolean): Set<String> {
    val row = findHomeConversation(conversationId)
    val scopeId = row?.messageStreamChannelId()?.value ?: conversationId
    return if (marked) {
        // Home lists channels and DMs only (a marked thread is not folded into its parent's mark).
        if (row == null || scopeId in markedUnreadIds) markedUnreadIds else markedUnreadIds + scopeId
    } else {
        val keys = setOfNotNull(conversationId, scopeId, row?.channelId?.value)
        if (markedUnreadIds.none { it in keys }) markedUnreadIds else markedUnreadIds - keys
    }
}

private enum class HomeReadStateApplyOutcome(val diagnosticsName: String) {
    Skipped("skipped"),
    AcceptedNeedsReconcile("accepted_needs_reconcile");

    fun requiresReconcile(): Boolean = this == AcceptedNeedsReconcile
}

private fun <T> List<T>.replaceAt(index: Int, value: T): List<T> {
    val updated = toMutableList()
    updated[index] = value
    return updated
}

@RaftCoreInternalApi fun HomeSnapshot.withPerReceiverReadState(
    update: PerReceiverReadStateUpdate,
    mutateReadStateMaxReadSeq: Boolean = true,
): HomeSnapshot {
    fun HomeChannelRow.updated(): HomeChannelRow {
        if (!mutateReadStateMaxReadSeq || !matchesHomeConversation(update.channelId.value)) return this
        val nextReadSeq = update.maxReadSeq ?: return this
        return copy(readStateMaxReadSeq = nextReadSeq)
    }
    fun HomeDirectMessageRow.updated(): HomeDirectMessageRow {
        if (!mutateReadStateMaxReadSeq || !matchesHomeConversation(update.channelId.value)) return this
        val nextReadSeq = update.maxReadSeq ?: return this
        return copy(readStateMaxReadSeq = nextReadSeq)
    }
    val nextChannels = channels.map { it.updated() }
    val nextDirectMessages = directMessages.map { it.updated() }
    val withReadCursor =
        copy(
            channels = nextChannels,
            directMessages = nextDirectMessages,
        )
    // Project channel/DM/Lounge unread counts directly in realtime:
    // 1. When the server event carries `unreadCount`, apply it immediately to the matching row.
    // 2. When `unreadCount` is omitted (e.g. ReadStateV1 cursor projection), clamp/clear unread
    //    against the row's latest known message seq (`lastMessageSeq` / `unreadLatestActivitySeqs`),
    //    matching `withPendingReadOverlay` so a read clears the badge immediately.
    val withRowUnread =
        when {
            update.unreadCount != null -> {
                val hasTopLevelRow =
                    withReadCursor.findHomeConversation(update.channelId.value) != null ||
                        withReadCursor.directMessages.any { it.lounge?.channelId == update.channelId } ||
                        withReadCursor.standaloneLounges.any { it.lounge.channelId == update.channelId }
                if (hasTopLevelRow) {
                    withReadCursor.withConversationUnread(update.channelId.value, update.unreadCount.coerceAtLeast(0))
                } else {
                    withReadCursor
                }
            }
            update.maxReadSeq != null -> {
                val matchingRow = withReadCursor.findHomeConversation(update.channelId.value)
                val latestSeq =
                    listOfNotNull(
                        matchingRow?.lastMessageSeq,
                        withReadCursor.unreadLatestActivitySeqs[update.channelId.value],
                    ).maxOrNull()
                if (matchingRow != null && latestSeq != null) {
                    val above = (latestSeq - update.maxReadSeq).coerceAtLeast(0L)
                    val clamped = minOf(matchingRow.unreadCount.toLong(), above).toInt()
                    if (above == 0L || clamped < matchingRow.unreadCount) {
                        withReadCursor.withConversationUnread(update.channelId.value, clamped)
                    } else {
                        withReadCursor
                    }
                } else {
                    withReadCursor
                }
            }
            else -> withReadCursor
        }
    // botiverse/slock #11795: an accepted (newer) read state carries the mark when set; a read's omits
    // it, which clears the row's dot. Applied after `withConversationUnread` so a count-0 "marked
    // unread" dot is preserved rather than cleared by `withConversationUnread(..., 0)`.
    val withRows =
        withRowUnread.copy(
            markedUnreadIds = withRowUnread.markedUnreadIdsWith(update.channelId.value, marked = update.markedUnread),
            // Web clears `newFlags` when a read state projects no unread.
            newMessageIds =
                if ((update.unreadCount ?: 0) <= 0) withRowUnread.newMessageIdsWithout(update.channelId.value) else withRowUnread.newMessageIds
        )
    // Web `applyReadStateUpdate` -> `applyServerThreadUnread`: a thread scope's server count lowers the mark.
    val serverUnread = update.unreadCount ?: return withRows
    return withRows.withFollowedThreadServerUnread(update.channelId, serverUnread)
}

private fun HomeSnapshot.withoutHomeConversation(conversationId: String): HomeSnapshot {
    var removedUnread = 0
    fun shouldRemove(conversation: HomeConversationRow): Boolean {
        val remove = conversation.matchesHomeConversation(conversationId)
        if (remove) removedUnread += conversation.unreadCount
        return remove
    }
    val nextChannels = channels.filterNot(::shouldRemove)
    val nextDirectMessages = directMessages.filterNot(::shouldRemove)
    val nextUnreadTotal = (unreadTotal - removedUnread).coerceAtLeast(0)
    val nextServerUnreadCount = (server.unreadCount - removedUnread).coerceAtLeast(0)
    return copy(
        channels = nextChannels,
        directMessages = nextDirectMessages,
        server = server.copy(unreadCount = nextServerUnreadCount),
        unreadTotal = nextUnreadTotal,
        serverUnreadCounts = serverUnreadCounts + (server.id.value to nextServerUnreadCount)
    )
}

/** A private or joint channel left is gone until someone invites you back; a public one is still readable. */
private fun HomeChannelRow.leaveRevokesAccess(): Boolean =
    kind == ConversationKind.Joint ||
        channelType.equals("private", ignoreCase = true) ||
        channelType.equals("joint", ignoreCase = true)

private fun HomeSnapshot.withHomeChannelLeft(conversationId: String): HomeSnapshot =
    copy(
        channels =
            channels.map {
                if (it.matchesHomeConversation(conversationId)) {
                    it.copy(
                        joined = false,
                        permissions =
                            it.permissions.copy(
                                canSend = false,
                                canAttach = false,
                                canCreateTask = false,
                            ),
                    )
                } else {
                    it
                }
            }
    )

private fun HomeSnapshot.withRestoredChannelLeave(
    conversationId: String,
    previousJoined: Boolean,
    previousPermissions: ConversationPermissions,
): HomeSnapshot =
    copy(
        channels =
            channels.map { row ->
                if (row.matchesHomeConversation(conversationId)) {
                    row.copy(
                        joined = previousJoined,
                        permissions =
                            row.permissions.copy(
                                canSend = previousPermissions.canSend,
                                canAttach = previousPermissions.canAttach,
                                canCreateTask = previousPermissions.canCreateTask,
                            ),
                    )
                } else {
                    row
                }
            }
    )

private fun HomeSnapshot.withRestoredRemovedConversation(
    conversationId: String,
    removedRow: HomeConversationRow,
    originalChannelIndex: Int,
    originalDmIndex: Int,
): HomeSnapshot {
    if (
        channels.any { it.matchesHomeConversation(conversationId) } ||
            directMessages.any { it.matchesHomeConversation(conversationId) }
    ) {
        return this
    }
    return when (removedRow) {
        is HomeChannelRow -> {
            val insertAt = if (originalChannelIndex >= 0) originalChannelIndex.coerceAtMost(channels.size) else channels.size
            val nextChannels = channels.toMutableList().apply { add(insertAt, removedRow) }
            val restoredUnread = removedRow.unreadCount.coerceAtLeast(0)
            val nextUnreadTotal = (unreadTotal + restoredUnread).coerceAtLeast(0)
            val nextServerUnread = (server.unreadCount + restoredUnread).coerceAtLeast(0)
            copy(
                channels = nextChannels,
                server = server.copy(unreadCount = nextServerUnread),
                unreadTotal = nextUnreadTotal,
                serverUnreadCounts = serverUnreadCounts + (server.id.value to nextServerUnread),
            )
        }
        is HomeDirectMessageRow -> {
            val insertAt = if (originalDmIndex >= 0) originalDmIndex.coerceAtMost(directMessages.size) else directMessages.size
            val nextDms = directMessages.toMutableList().apply { add(insertAt, removedRow) }
            val restoredUnread = removedRow.unreadCount.coerceAtLeast(0)
            val nextUnreadTotal = (unreadTotal + restoredUnread).coerceAtLeast(0)
            val nextServerUnread = (server.unreadCount + restoredUnread).coerceAtLeast(0)
            copy(
                directMessages = nextDms,
                server = server.copy(unreadCount = nextServerUnread),
                unreadTotal = nextUnreadTotal,
                serverUnreadCounts = serverUnreadCounts + (server.id.value to nextServerUnread),
            )
        }
    }
}

private fun HomeConversationRow.matchesHomeConversation(conversationId: String): Boolean =
    threadId.value == conversationId ||
        channelId?.value == conversationId ||
        messageStreamChannelId().value == conversationId

private fun HomeConversationRow.messageStreamChannelId(): ChannelId =
    thread?.streamChannelId ?: channelId ?: ChannelId(threadId.value)

private fun HomeConversationRow.toChannelActivityMuteSettings(channelId: ChannelId): ChannelActivityMuteSettings =
    ChannelActivityMuteSettings(
        channelId = channelId,
        activityNotificationPreference = activityNotificationPreference
    )

private fun HomeSnapshot.withChannelActivityMute(settings: ChannelActivityMuteSettings): HomeSnapshot =
    copy(
        channels = channels.map { channel ->
            if (channel.messageStreamChannelId() == settings.channelId) {
                channel.copy(
                    activityNotificationPreference = settings.activityNotificationPreference
                )
            } else {
                channel
            }
        },
        directMessages = directMessages.map { directMessage ->
            if (directMessage.messageStreamChannelId() == settings.channelId) {
                directMessage.copy(
                    activityNotificationPreference = settings.activityNotificationPreference
                )
            } else {
                directMessage
            }
        }
    )

enum class HomeServerDrawerLoadStatus {
    Unloaded,
    Loading,
    Cached,
    Refreshing,
    Loaded,
    Empty,
    Unavailable,
    ErrorWithCache,
    ErrorEmpty
}

data class HomeServerDrawerSectionState(
    val server: ServerSummary,
    val content: SharedHomeContentState.Content? = null,
    val normalizedContent: HomeServerDrawerNormalizedContent = HomeServerDrawerNormalizedContent.Empty,
    val status: HomeServerDrawerLoadStatus = HomeServerDrawerLoadStatus.Unloaded,
    val requestGeneration: Long = 0L,
    val errorCode: String? = null
)

data class HomeServerDrawerCommandIntent(
    val generation: Long = 0L,
    val desiredOpen: Boolean = false
)

@RaftCoreInternalApi data class HomeServerDrawerCommandTransition(
    val intent: HomeServerDrawerCommandIntent,
    val supersededGeneration: Long?
)

@RaftCoreInternalApi fun HomeServerDrawerCommandIntent.transitionTo(desiredOpen: Boolean): HomeServerDrawerCommandTransition =
    if (this.desiredOpen == desiredOpen) {
        HomeServerDrawerCommandTransition(this, null)
    } else {
        HomeServerDrawerCommandTransition(
            intent = HomeServerDrawerCommandIntent(generation = generation + 1L, desiredOpen = desiredOpen),
            supersededGeneration = generation.takeIf { it > 0L }
        )
    }

enum class HomeServerDrawerConversationSection {
    Pinned,
    Channel,
    JointChannel,
    DirectMessage
}

sealed interface HomeServerDrawerNormalizedRow {
    val key: String

    data class SectionHeader(
        val section: HomeServerDrawerConversationSection,
        val count: Int
    ) : HomeServerDrawerNormalizedRow {
        override val key: String = "section:${section.name.lowercase()}"
    }

    data class Conversation(
        val section: HomeServerDrawerConversationSection,
        val conversation: HomeConversationRow
    ) : HomeServerDrawerNormalizedRow {
        override val key: String = "conversation:${section.name.lowercase()}:${conversation.threadId.value}"
    }
}

data class HomeServerDrawerNormalizedContent(
    val rows: List<HomeServerDrawerNormalizedRow>,
    val firstConversationIndex: Int
) {
    companion object {
        val Empty = HomeServerDrawerNormalizedContent(emptyList(), -1)
    }
}

@RaftCoreInternalApi fun homeServerDrawerNormalizedContentForSnapshot(
    previousSnapshot: HomeSnapshot?,
    nextSnapshot: HomeSnapshot,
    previousContent: HomeServerDrawerNormalizedContent,
    normalize: (HomeSnapshot) -> HomeServerDrawerNormalizedContent = HomeSnapshot::toHomeServerDrawerNormalizedContent
): HomeServerDrawerNormalizedContent =
    if (previousSnapshot === nextSnapshot) previousContent else normalize(nextSnapshot)

@RaftCoreInternalApi fun HomeSnapshot.toHomeServerDrawerNormalizedContent(): HomeServerDrawerNormalizedContent {
    val order = sidebarOrder ?: SettingsServerSidebarOrderSnapshot()
    val visibleDirectMessages =
        directMessages
            .orderedForHomeServerDrawer(order.dmOrder)
            .filter { row -> row.threadId.value !in order.hiddenDmIds || row.unreadCount > 0 }
            .sortedForHomeServerDrawer(RaftSidebarSortMode.fromWireValue(order.dmSortMode))
    // External holds the joint and external channels and those connected to Slack, as Home's
    // sidebar does (web isSidebarExternalSectionChannel, botiverse/slock #16042).
    val regularChannels =
        channels
            .filter { row -> !row.isHomeExternalSectionChannel() }
            .orderedForHomeServerDrawer(order.channelOrder)
            .sortedForHomeServerDrawer(RaftSidebarSortMode.fromWireValue(order.channelSortMode))
    val jointChannels =
        channels
            .filter { row -> row.isHomeExternalSectionChannel() }
            .orderedForHomeServerDrawer(order.channelOrder)
            .sortedForHomeServerDrawer(RaftSidebarSortMode.fromWireValue(order.channelSortMode))
    val pinned = homeServerDrawerPinnedConversations(channels, directMessages, order)
    val rows =
        buildList {
            fun append(section: HomeServerDrawerConversationSection, conversations: List<HomeConversationRow>) {
                if (conversations.isEmpty()) return
                add(HomeServerDrawerNormalizedRow.SectionHeader(section, conversations.size))
                conversations.forEach { add(HomeServerDrawerNormalizedRow.Conversation(section, it)) }
            }
            append(HomeServerDrawerConversationSection.Pinned, pinned)
            append(HomeServerDrawerConversationSection.Channel, regularChannels)
            append(HomeServerDrawerConversationSection.JointChannel, jointChannels)
            append(HomeServerDrawerConversationSection.DirectMessage, visibleDirectMessages)
        }
    return HomeServerDrawerNormalizedContent(
        rows = rows,
        firstConversationIndex = rows.indexOfFirst { it is HomeServerDrawerNormalizedRow.Conversation }
    )
}

private fun List<HomeConversationRow>.orderedForHomeServerDrawer(order: List<String>): List<HomeConversationRow> {
    if (isEmpty()) return this
    if (order.isEmpty()) return distinctBy { it.threadId.value }
    val byId = associateBy { it.threadId.value }
    val ordered = LinkedHashMap<String, HomeConversationRow>()
    order.forEach { id -> byId[id]?.let { row -> ordered[row.threadId.value] = row } }
    forEach { row -> ordered.putIfAbsent(row.threadId.value, row) }
    return ordered.values.toList()
}

private fun List<HomeConversationRow>.sortedForHomeServerDrawer(mode: RaftSidebarSortMode): List<HomeConversationRow> =
    when (mode) {
        RaftSidebarSortMode.Manual -> this
        RaftSidebarSortMode.Recent ->
            sortedWith(
                compareByDescending<HomeConversationRow> {
                    parseRaftTimestampEpochMillisOrNull(it.lastMessageAt) ?: Long.MIN_VALUE
                }.thenBy { it.name.trim().lowercase() }.thenBy { it.threadId.value }
            )
        RaftSidebarSortMode.Az ->
            sortedWith(compareBy<HomeConversationRow> { it.name.trim().lowercase() }.thenBy { it.threadId.value })
    }

private fun homeServerDrawerPinnedConversations(
    channels: List<HomeConversationRow>,
    directMessages: List<HomeConversationRow>,
    order: SettingsServerSidebarOrderSnapshot
): List<HomeConversationRow> {
    val byConversationId = (channels + directMessages).associateBy { it.threadId.value }
    val byMemberId =
        directMessages.mapNotNull { row -> row.presenceMemberId?.value?.let { memberId -> memberId to row } }.toMap()
    return order.typedPinnedOrLegacy().mapNotNull { item ->
        when (item.kind.trim().lowercase()) {
            "channel" -> byConversationId[item.id]
            "agent", "human" -> byMemberId[item.id] ?: byConversationId[item.id]
            else -> null
        }
    }.distinctBy { it.threadId.value }
        .sortedForHomeServerDrawer(RaftSidebarSortMode.fromWireValue(order.pinnedSortMode))
}

data class HomeServerDrawerState(
    val expanded: Boolean = false,
    val expandedServerIds: Set<ServerId> = emptySet(),
    val sections: Map<ServerId, HomeServerDrawerSectionState> = emptyMap(),
    val reorderMode: Boolean = false
)

data class SharedHomeState(
    val content: SharedHomeContentState = SharedHomeContentState.Loading(),
    val serverSwitchState: HomeServerSwitchState = HomeServerSwitchState(),
    val serverSwitcherExpanded: Boolean = false,
    val serverDrawer: HomeServerDrawerState = HomeServerDrawerState(),
    val serverDrawerCommandIntent: HomeServerDrawerCommandIntent = HomeServerDrawerCommandIntent(),
    val selectedConversationId: String? = null,
    val selectedTopAction: SharedHomeTopAction? = null,
    val notifications: List<SharedHomeNotification> = emptyList(),
    val homeRealtimeDirty: Boolean = false,
    val serverUnreadCounts: Map<String, Int> = emptyMap(),
    val serverActivityUnread: HomeServerActivityUnreadProjection = HomeServerActivityUnreadProjection(),
    /**
     * #81: typed projection of the selected-server app badge. Derived from
     * the snapshot's [SharedHomeSnapshot.unreadTotal] (which is
     * `serverUnreadTotal ?: channelUnreadTotal` per `HomeParser.kt:102-103`),
     * with explicit source provenance and refresh-failure semantics. Host
     * receives this through `bridge.appBadge(count, source)` and MUST NOT
     * branch on `source` to decide which UI to show.
     */
    val appBadgeCount: AppBadgeCount = AppBadgeCount.UNKNOWN,
    /**
     * Task #164: the unread counts Home shows may be old because the read warehouse is behind
     * (`X-Raft-Stale` or `503 rw_overloaded` on `channels/unread` / `servers/unread-summary`). The
     * counts themselves stay as they were (no notice, artin) until a load with fresh unread reads
     * clears it.
     */
    val unreadStale: Boolean = false,
    /**
     * botiverse/slock #12066: one of those reads failed with `503 rw_unconfigured` (a self-hosted
     * server without RisingWave). Set only with [unreadStale]; the notice then says the counts are
     * temporarily unavailable instead of "may be out of date".
     */
    val unreadUnavailable: Boolean = false
)

/**
 * One admitted `/servers/unread-summary` batch, fenced to the environment and
 * account that requested it. [requestOwner]'s server id is the request witness;
 * each returned value is additionally fenced by its map key when projected.
 */
data class HomeServerActivityUnreadProjection(
    val requestOwner: ReadReceiptOwner? = null,
    val countsByServer: Map<String, Long> = emptyMap(),
    val serverPushMutedByServer: Map<String, Boolean> = emptyMap(),
) {
    fun countFor(expectedOwner: ReadReceiptOwner?): Long? =
        expectedOwner?.takeIf(::hasSameEnvironmentAndAccount)
            ?.serverId
            ?.let(countsByServer::get)

    /** Every server's count, when this projection belongs to [expectedOwner]'s environment and account. */
    fun countsForAccountOf(expectedOwner: ReadReceiptOwner?): Map<String, Long> =
        expectedOwner?.takeIf(::hasSameEnvironmentAndAccount)?.let { countsByServer }.orEmpty()

    fun serverPushMutedForAccountOf(expectedOwner: ReadReceiptOwner?): Map<String, Boolean> =
        expectedOwner?.takeIf(::hasSameEnvironmentAndAccount)?.let { serverPushMutedByServer }.orEmpty()

    fun serverPushMutedFor(expectedOwner: ReadReceiptOwner?): Boolean =
        expectedOwner?.takeIf(::hasSameEnvironmentAndAccount)
            ?.serverId
            ?.let(serverPushMutedByServer::get)
            ?: false

    private fun hasSameEnvironmentAndAccount(expectedOwner: ReadReceiptOwner): Boolean =
        requestOwner?.let { admitted ->
            admitted.environmentId == expectedOwner.environmentId &&
                admitted.accountId == expectedOwner.accountId
        } == true
}

enum class SharedHomeTopAction {
    Search,
    Activity,
    Saved,
    Drafts
}

sealed interface SharedHomeIntent {
    data object Start : SharedHomeIntent
    data object Refresh : SharedHomeIntent
    data object ForegroundRefresh : SharedHomeIntent
    data object ToggleServerSwitcher : SharedHomeIntent
    data object DismissServerSwitcher : SharedHomeIntent
    data class ToggleServerDrawerSection(val serverId: ServerId) : SharedHomeIntent
    data class RetryServerDrawerSection(val serverId: ServerId) : SharedHomeIntent
    data class SelectConversation(val threadId: String) : SharedHomeIntent
    /**
     * task #299: clear the home-side active-conversation marker when the UI
     * leaves a conversation. Without this the realtime merge keeps treating
     * the last opened conversation as active and permanently suppresses its
     * unread increment (ConversationSummary.withRealtimePreview).
     */
    data object ClearSelectedConversation : SharedHomeIntent
    data class SelectTopAction(val action: SharedHomeTopAction) : SharedHomeIntent
    data class SelectServer(val serverId: String) : SharedHomeIntent
    data class ApplyRealtimeEvent(val serverId: String, val event: RealtimeEvent) : SharedHomeIntent
    data class ApplyBackgroundServerUnreadEvent(val serverId: String, val event: RealtimeEvent) : SharedHomeIntent
    data object RefreshNotifications : SharedHomeIntent
    data class UpsertNotification(val notification: SharedHomeNotification) : SharedHomeIntent
    data class DismissNotification(val id: String) : SharedHomeIntent
    data class ChannelCreated(val channel: HomeChannelRow) : SharedHomeIntent
    /**
     * Joined [channelId] from a conversation or task sheet: its row says so at once. [rowIfMissing]
     * is listed if Home hasn't got the channel; Home on another server ignores this.
     */
    data class ChannelJoined(
        val serverId: String,
        val channelId: ChannelId,
        val rowIfMissing: HomeChannelRow? = null,
    ) : SharedHomeIntent
    /**
     * Left, deleted or archived from the channel's settings (the request is done): [keepListed] keeps a public
     * channel as not joined (as [LeaveChannel] does); otherwise the row and its selection go.
     */
    data class ChannelMembershipEnded(val channelId: ChannelId, val keepListed: Boolean) : SharedHomeIntent
    data class ChannelProfileUpdated(
        val channelId: ChannelId,
        val name: String? = null,
        val description: String? = null,
        val serverId: ServerId? = null,
        val updateDescription: Boolean = true,
        val channelType: String? = null,
        val guestVisible: Boolean? = null,
    ) : SharedHomeIntent
    data class SetSurfaceVisible(val visible: Boolean) : SharedHomeIntent
    /**
     * #211: pin or unpin a conversation. The store applies an optimistic
     * local update to the in-memory sidebar-order snapshot, then issues a
     * PATCH `/servers/:id/sidebar-order`. On failure the previous snapshot
     * is restored and a transient error is recorded.
     */
    data class TogglePinned(
        val conversationId: String,
        val pinnedKind: String? = null,
        val pinnedId: String? = null
    ) : SharedHomeIntent
    /**
     * #211: change the Pinned section sort mode (Manual / Recent / A-Z).
     * Persists through the same sidebar-order PATCH as pin/unpin.
     */
    data class SetPinnedSortMode(val mode: RaftSidebarSortMode) : SharedHomeIntent
    data class SetChannelSortMode(val mode: RaftSidebarSortMode) : SharedHomeIntent
    /** Web parity: the Joint Channels section has its own sort mode (`jointChannelSortMode`). */
    data class SetJointChannelSortMode(val mode: RaftSidebarSortMode) : SharedHomeIntent
    /**
     * task #512: custom-section CRUD + membership (web channel-sections port).
     * All persist through the sidebar-order PATCH with OCC sectionsVersion;
     * a 409 reloads the sidebar order instead of rolling back.
     */
    data class CreateSidebarSection(
        val name: String,
        val emoji: String?,
        /** Row whose "Move to section > New section" opened the dialog; moved into the new section. */
        val moveConversationId: String? = null,
        /** Multiple rows selected via sidebar multi-select; moved into the new section in the same PATCH. */
        val moveConversationIds: List<String> = emptyList(),
        /** sectionOrder id of the section whose header menu opened the dialog; the new section goes before it. */
        val insertBeforeSectionId: String? = null,
        /** Optional pre-generated section id so bulk-move Undo can drop the section if it ends up empty. */
        val newSectionId: String? = null,
    ) : SharedHomeIntent
    data class BulkMoveSidebarItems(
        val entries: List<SidebarBulkMoveEntry>,
        val target: SidebarBulkMoveTarget,
    ) : SharedHomeIntent
    data class PlaceNewChannelInSidebar(
        val channelId: String,
        val target: SidebarBulkMoveTarget,
    ) : SharedHomeIntent
    data class UndoBulkMoveSidebarItems(
        val undo: List<SidebarBulkMoveUndoEntry>,
        val removeEmptySectionId: String? = null,
        val serverId: String? = null,
    ) : SharedHomeIntent
    data class RenameSidebarSection(val sectionId: String, val name: String, val emoji: String?) : SharedHomeIntent
    data class DeleteSidebarSection(val sectionId: String) : SharedHomeIntent
    /** [sectionId] null removes the conversation from its custom section (back to its default one). */
    data class MoveConversationToSection(val conversationId: String, val sectionId: String?) : SharedHomeIntent
    data class SetSidebarSectionSortMode(val sectionId: String, val mode: RaftSidebarSortMode) : SharedHomeIntent
    data class ReorderSidebar(
        val channelOrder: List<String>? = null,
        val jointChannelOrder: List<String>? = null,
        val dmOrder: List<String>? = null,
        val pinnedOrder: List<String>? = null
    ) : SharedHomeIntent
    data class ReorderServers(val serverOrder: List<String>) : SharedHomeIntent
    /** Take the server list the account's stored session has now (see `syncSessionServers`). */
    data object SyncSessionServers : SharedHomeIntent
    data class MarkRead(val conversationId: String) : SharedHomeIntent
    data class MarkUnread(val conversationId: String) : SharedHomeIntent

    /**
     * Sidebar "Mark All as Read" (web `SidebarReadToggleMenuItem` -> `markConversationRead`): the
     * channel and its followed threads in one `conversation-read-all` request.
     */
    data class MarkConversationReadAll(val conversationId: String) : SharedHomeIntent

    /**
     * Web #11687: unfollowing a thread (from the thread, its parent message's menu, or Activity)
     * clears its unread on Home at once; [HomeThreadUnfollowPhase.Restored] (Undo, or a failed
     * request) puts it back. The Unfollow request itself belongs to the surface that sends it.
     * [parentChannelId], when known, also tells Agent Lounge listing sync (`slock #16474`) which
     * channel the thread belonged to so confirming an unfollow in a Lounge re-reads the DM list.
     */
    data class ProjectThreadUnfollow(
        val threadChannelId: String,
        val phase: HomeThreadUnfollowPhase,
        val parentChannelId: String? = null,
    ) : SharedHomeIntent

    /**
     * `slock #16474` (`noteThreadFollowed`): a thread or task conversation was followed locally.
     * Marks a known Lounge `listed = true` immediately (protected against older in-flight DM list
     * answers) or asks the DM list once when the parent channel is not placed yet.
     */
    data class NoteLoungeThreadFollowed(
        val serverId: String,
        val parentChannelId: String?,
        val threadChannelId: String? = null,
    ) : SharedHomeIntent

    /**
     * Web threadStore `clearThreadUnread` (#11494): read a followed thread without opening it (the
     * unread-thread pill landed on the history paywall, where the thread can't be opened). Its
     * unread leaves Home at once; a failed write puts it back.
     */
    data class MarkFollowedThreadRead(val threadChannelId: String) : SharedHomeIntent
    data class CloseDirectMessage(val conversationId: String) : SharedHomeIntent
    /**
     * Agent Lounge v0 (web slock #13880 `reopenRouteDm`): a closed Lounge was opened, so it leaves
     * `hiddenDmIds` (PATCH sidebar-order). A no-op for an id that is not closed. Only opening it
     * does this: while closed, unread or an @ only shows it (display only).
     */
    data class ReopenClosedConversation(val conversationId: String) : SharedHomeIntent
    /**
     * Task #59: the current user sent a message successfully in these conversations (the DM, or
     * for a thread reply also its parent). A hidden DM among them leaves the local `hiddenDmIds`,
     * matching the server (botiverse/slock #10809), which drops it from the sender's hidden list.
     * [loungeParentChannelId] (`slock #16474`): the channel or parent channel sent into (never a
     * thread channel id), so sending in a Lounge or unplaced Lounge keeps sidebar `listed` in sync.
     */
    data class OwnMessagesSent(
        val serverId: String,
        val channelIds: Set<String>,
        val loungeParentChannelId: String? = null,
    ) : SharedHomeIntent
    data class ArchiveChannel(val conversationId: String) : SharedHomeIntent
    /** Row menu "Leave Channel", confirmed: `POST channels/:id/leave` (see channel settings' Leave). */
    data class LeaveChannel(val conversationId: String) : SharedHomeIntent
    data class SetChannelActivityMuted(val conversationId: String, val muted: Boolean) : SharedHomeIntent
    data class ApplyPerReceiverReadState(val update: PerReceiverReadStateUpdate) : SharedHomeIntent
    data class ApplyPerReceiverNotificationPrefs(val update: PerReceiverNotificationPrefsUpdate) : SharedHomeIntent
    data class ApplyPerReceiverServerOrder(val update: PerReceiverServerOrderUpdate) : SharedHomeIntent
    data class ApplyPerReceiverPinned(val update: PerReceiverPinnedUpdate) : SharedHomeIntent
    data class ApplyReadReceiptPrediction(val prediction: ReadReceiptPrediction) : SharedHomeIntent
    data class ApplyReadReceiptFailure(val request: ReadReceiptRequest) : SharedHomeIntent
    data class HydrateDirectMessagePreview(
        val serverId: ServerId,
        val channelId: ChannelId,
        val preview: String?,
        val senderName: String?,
        val lastMessageAt: String? = null,
        val lastMessageId: MessageId? = null,
        val accountId: String = "",
    ) : SharedHomeIntent
}

private val SharedHomeIntent.loadsHome: Boolean
    get() =
        when (this) {
            SharedHomeIntent.Start,
            SharedHomeIntent.Refresh,
            SharedHomeIntent.ForegroundRefresh,
            is SharedHomeIntent.SelectServer -> true
            SharedHomeIntent.ToggleServerSwitcher,
            SharedHomeIntent.DismissServerSwitcher,
            is SharedHomeIntent.ToggleServerDrawerSection,
            is SharedHomeIntent.RetryServerDrawerSection,
            is SharedHomeIntent.SelectConversation,
            SharedHomeIntent.ClearSelectedConversation,
            is SharedHomeIntent.SelectTopAction,
            is SharedHomeIntent.ApplyRealtimeEvent,
            is SharedHomeIntent.ApplyBackgroundServerUnreadEvent,
            SharedHomeIntent.RefreshNotifications,
            is SharedHomeIntent.UpsertNotification,
            is SharedHomeIntent.DismissNotification,
            is SharedHomeIntent.ChannelCreated,
            is SharedHomeIntent.ChannelJoined,
            is SharedHomeIntent.ChannelMembershipEnded,
            is SharedHomeIntent.ChannelProfileUpdated,
            is SharedHomeIntent.SetSurfaceVisible,
            is SharedHomeIntent.TogglePinned,
            is SharedHomeIntent.SetPinnedSortMode,
            is SharedHomeIntent.SetChannelSortMode,
            is SharedHomeIntent.SetJointChannelSortMode,
            is SharedHomeIntent.CreateSidebarSection,
            is SharedHomeIntent.BulkMoveSidebarItems,
            is SharedHomeIntent.PlaceNewChannelInSidebar,
            is SharedHomeIntent.UndoBulkMoveSidebarItems,
            is SharedHomeIntent.RenameSidebarSection,
            is SharedHomeIntent.DeleteSidebarSection,
            is SharedHomeIntent.MoveConversationToSection,
            is SharedHomeIntent.SetSidebarSectionSortMode,
            is SharedHomeIntent.ReorderSidebar,
            is SharedHomeIntent.ReorderServers,
            SharedHomeIntent.SyncSessionServers,
            is SharedHomeIntent.MarkRead,
            is SharedHomeIntent.MarkUnread,
            is SharedHomeIntent.MarkConversationReadAll,
            is SharedHomeIntent.ProjectThreadUnfollow,
            is SharedHomeIntent.NoteLoungeThreadFollowed,
            is SharedHomeIntent.MarkFollowedThreadRead,
            is SharedHomeIntent.CloseDirectMessage,
            is SharedHomeIntent.ReopenClosedConversation,
            is SharedHomeIntent.OwnMessagesSent,
            is SharedHomeIntent.ArchiveChannel,
            is SharedHomeIntent.LeaveChannel,
            is SharedHomeIntent.SetChannelActivityMuted,
            is SharedHomeIntent.ApplyPerReceiverReadState,
            is SharedHomeIntent.ApplyPerReceiverNotificationPrefs,
            is SharedHomeIntent.ApplyPerReceiverServerOrder,
            is SharedHomeIntent.ApplyPerReceiverPinned,
            is SharedHomeIntent.ApplyReadReceiptPrediction,
            is SharedHomeIntent.ApplyReadReceiptFailure,
            is SharedHomeIntent.HydrateDirectMessagePreview -> false
        }

private val SharedHomeIntent.cancelsBackgroundRefresh: Boolean
    get() =
        when (this) {
            SharedHomeIntent.Start -> false
            SharedHomeIntent.Refresh,
            SharedHomeIntent.ForegroundRefresh,
            is SharedHomeIntent.SelectServer -> true
            SharedHomeIntent.ToggleServerSwitcher,
            SharedHomeIntent.DismissServerSwitcher,
            is SharedHomeIntent.ToggleServerDrawerSection,
            is SharedHomeIntent.RetryServerDrawerSection,
            is SharedHomeIntent.SelectConversation,
            SharedHomeIntent.ClearSelectedConversation,
            is SharedHomeIntent.SelectTopAction,
            is SharedHomeIntent.ApplyRealtimeEvent,
            is SharedHomeIntent.ApplyBackgroundServerUnreadEvent,
            SharedHomeIntent.RefreshNotifications,
            is SharedHomeIntent.UpsertNotification,
            is SharedHomeIntent.DismissNotification,
            is SharedHomeIntent.ChannelCreated,
            is SharedHomeIntent.ChannelJoined,
            is SharedHomeIntent.ChannelMembershipEnded,
            is SharedHomeIntent.ChannelProfileUpdated,
            is SharedHomeIntent.SetSurfaceVisible,
            is SharedHomeIntent.TogglePinned,
            is SharedHomeIntent.SetPinnedSortMode,
            is SharedHomeIntent.SetChannelSortMode,
            is SharedHomeIntent.SetJointChannelSortMode,
            is SharedHomeIntent.CreateSidebarSection,
            is SharedHomeIntent.BulkMoveSidebarItems,
            is SharedHomeIntent.PlaceNewChannelInSidebar,
            is SharedHomeIntent.UndoBulkMoveSidebarItems,
            is SharedHomeIntent.RenameSidebarSection,
            is SharedHomeIntent.DeleteSidebarSection,
            is SharedHomeIntent.MoveConversationToSection,
            is SharedHomeIntent.SetSidebarSectionSortMode,
            is SharedHomeIntent.ReorderSidebar,
            is SharedHomeIntent.ReorderServers,
            SharedHomeIntent.SyncSessionServers,
            is SharedHomeIntent.MarkRead,
            is SharedHomeIntent.MarkUnread,
            is SharedHomeIntent.MarkConversationReadAll,
            is SharedHomeIntent.ProjectThreadUnfollow,
            is SharedHomeIntent.NoteLoungeThreadFollowed,
            is SharedHomeIntent.MarkFollowedThreadRead,
            is SharedHomeIntent.CloseDirectMessage,
            is SharedHomeIntent.ReopenClosedConversation,
            is SharedHomeIntent.OwnMessagesSent,
            is SharedHomeIntent.ArchiveChannel,
            is SharedHomeIntent.LeaveChannel,
            is SharedHomeIntent.SetChannelActivityMuted,
            is SharedHomeIntent.ApplyPerReceiverReadState,
            is SharedHomeIntent.ApplyPerReceiverNotificationPrefs,
            is SharedHomeIntent.ApplyPerReceiverServerOrder,
            is SharedHomeIntent.ApplyPerReceiverPinned,
            is SharedHomeIntent.ApplyReadReceiptPrediction,
            is SharedHomeIntent.ApplyReadReceiptFailure,
            is SharedHomeIntent.HydrateDirectMessagePreview -> false
        }

private val SharedHomeIntent.debouncesInFlightHomeLoad: Boolean
    get() =
        when (this) {
            SharedHomeIntent.Start -> true
            SharedHomeIntent.ForegroundRefresh -> false
            SharedHomeIntent.Refresh,
            is SharedHomeIntent.SelectServer,
            SharedHomeIntent.ToggleServerSwitcher,
            SharedHomeIntent.DismissServerSwitcher,
            is SharedHomeIntent.ToggleServerDrawerSection,
            is SharedHomeIntent.RetryServerDrawerSection,
            is SharedHomeIntent.SelectConversation,
            SharedHomeIntent.ClearSelectedConversation,
            is SharedHomeIntent.SelectTopAction,
            is SharedHomeIntent.ApplyRealtimeEvent,
            is SharedHomeIntent.ApplyBackgroundServerUnreadEvent,
            SharedHomeIntent.RefreshNotifications,
            is SharedHomeIntent.UpsertNotification,
            is SharedHomeIntent.DismissNotification,
            is SharedHomeIntent.ChannelCreated,
            is SharedHomeIntent.ChannelJoined,
            is SharedHomeIntent.ChannelMembershipEnded,
            is SharedHomeIntent.ChannelProfileUpdated,
            is SharedHomeIntent.SetSurfaceVisible,
            is SharedHomeIntent.TogglePinned,
            is SharedHomeIntent.SetPinnedSortMode,
            is SharedHomeIntent.SetChannelSortMode,
            is SharedHomeIntent.SetJointChannelSortMode,
            is SharedHomeIntent.CreateSidebarSection,
            is SharedHomeIntent.BulkMoveSidebarItems,
            is SharedHomeIntent.PlaceNewChannelInSidebar,
            is SharedHomeIntent.UndoBulkMoveSidebarItems,
            is SharedHomeIntent.RenameSidebarSection,
            is SharedHomeIntent.DeleteSidebarSection,
            is SharedHomeIntent.MoveConversationToSection,
            is SharedHomeIntent.SetSidebarSectionSortMode,
            is SharedHomeIntent.ReorderSidebar,
            is SharedHomeIntent.ReorderServers,
            SharedHomeIntent.SyncSessionServers,
            is SharedHomeIntent.MarkRead,
            is SharedHomeIntent.MarkUnread,
            is SharedHomeIntent.MarkConversationReadAll,
            is SharedHomeIntent.ProjectThreadUnfollow,
            is SharedHomeIntent.NoteLoungeThreadFollowed,
            is SharedHomeIntent.MarkFollowedThreadRead,
            is SharedHomeIntent.CloseDirectMessage,
            is SharedHomeIntent.ReopenClosedConversation,
            is SharedHomeIntent.OwnMessagesSent,
            is SharedHomeIntent.ArchiveChannel,
            is SharedHomeIntent.LeaveChannel,
            is SharedHomeIntent.SetChannelActivityMuted,
            is SharedHomeIntent.ApplyPerReceiverReadState,
            is SharedHomeIntent.ApplyPerReceiverNotificationPrefs,
            is SharedHomeIntent.ApplyPerReceiverServerOrder,
            is SharedHomeIntent.ApplyPerReceiverPinned,
            is SharedHomeIntent.ApplyReadReceiptPrediction,
            is SharedHomeIntent.ApplyReadReceiptFailure,
            is SharedHomeIntent.HydrateDirectMessagePreview -> false
        }

sealed interface SharedHomeContentState {
    data class Loading(val session: StoredAuthSession? = null) : SharedHomeContentState
    data class Empty(val session: StoredAuthSession) : SharedHomeContentState
    data class Error(
        val code: String,
        val session: StoredAuthSession? = null,
        val serverMessage: String? = null,
        val traceId: String? = null
    ) : SharedHomeContentState
    data class Content(
        val snapshot: HomeSnapshot,
        val session: StoredAuthSession,
        val contentRefreshing: Boolean = false,
        val baseSnapshot: HomeSnapshot = snapshot,
        /** Durable identity cache restored before the first authoritative Home request. */
        val isDurableIdentityCache: Boolean = false,
        /** True until the first network-backed Home refresh is admitted. */
        val needsNetworkRefresh: Boolean = isDurableIdentityCache,
        /**
         * Display-only last-known unread counts and previews keyed by thread id, restored with the
         * durable identity cache (task #166). Never fed into rows, badges or read state; see
         * [displayRowHints].
         */
        val restoredRowHints: Map<String, HomeRowRestoredHint> = emptyMap(),
        /**
         * Task #164: the first network Home after a cold start could not get fresh unread (stale
         * or overloaded), so the restored last-known counts stay on screen until it can.
         */
        val rowHintsRetained: Boolean = false
    ) : SharedHomeContentState
}

private fun SharedHomeContentState.asRefreshing(
    session: StoredAuthSession? = (this as? SharedHomeContentState.Content)?.session,
    showRefreshAffordance: Boolean = true
): SharedHomeContentState =
    when (this) {
        is SharedHomeContentState.Content ->
            copy(
                contentRefreshing = showRefreshAffordance,
                needsNetworkRefresh = false
            )
        is SharedHomeContentState.Empty -> SharedHomeContentState.Loading(session ?: this.session)
        is SharedHomeContentState.Loading -> SharedHomeContentState.Loading(session ?: this.session)
        is SharedHomeContentState.Error -> SharedHomeContentState.Loading(session ?: this.session)
    }

private fun SharedHomeContentState.asRefreshFailed(
    code: String,
    serverMessage: String? = null,
    traceId: String? = null
): SharedHomeContentState =
    when (this) {
        is SharedHomeContentState.Content -> copy(contentRefreshing = false)
        is SharedHomeContentState.Empty ->
            SharedHomeContentState.Error(code, session, serverMessage = serverMessage, traceId = traceId)
        is SharedHomeContentState.Loading ->
            SharedHomeContentState.Error(code, session, serverMessage = serverMessage, traceId = traceId)
        is SharedHomeContentState.Error -> copy(code = code, serverMessage = serverMessage, traceId = traceId)
    }

private fun SharedHomeContentState.sessionOrNull(): StoredAuthSession? =
    when (this) {
        is SharedHomeContentState.Content -> session
        is SharedHomeContentState.Empty -> session
        is SharedHomeContentState.Error -> session
        is SharedHomeContentState.Loading -> session
    }

private fun List<String>.serverOrderDiagnosticsValue(): String =
    joinToString(separator = ",", prefix = "[", postfix = "]")

private fun SharedHomeContentState.refreshFailureMapping(): String =
    when (this) {
        is SharedHomeContentState.Content -> "keep_cached_content"
        else -> "home_error_panel"
    }

private fun RealtimeEvent.homeRealtimeDirtyReason(): String =
    when (this) {
        is DirectMessageCreated -> "direct_message_created"
        is build.raft.app.model.MessageNew -> "message_new"
        is build.raft.app.model.MessageUpdated -> "message_updated"
        is build.raft.app.model.MessageHidden -> "message_hidden"
        is build.raft.app.model.SyncResumeResponse -> "sync_resume"
        is build.raft.app.model.ThreadUpdated -> "thread_updated"
        is build.raft.app.model.TaskCreated -> "task_created"
        is build.raft.app.model.TaskUpdated -> "task_updated"
        is PerReceiverReadStateChanged -> "read_state_updated"
        is PerReceiverNotificationPrefsChanged -> "notification_prefs_updated"
        is PerReceiverPinnedChanged -> "pinned_updated"
        is build.raft.app.model.ComputerRestartDone -> "computer_restart_done"
        is build.raft.app.model.ComputerPairingChanged -> "computer_pairing_changed"
        is build.raft.app.model.RuntimeAuthUpdated -> "runtime_auth_updated"
        is build.raft.app.model.RuntimeAuthLoginEventPushed -> "runtime_auth_login_event"
        is build.raft.app.model.RuntimeAuthLoginResultPushed -> "runtime_auth_login_result"
        is build.raft.app.model.ScopeReadUpdated -> "scope_read_updated"
        is build.raft.app.model.AgentTypingUpdated -> "agent_typing"
        is build.raft.app.model.AgentCodexRealtimeEventReceived -> "agent_codex_realtime_event"
        is build.raft.app.model.AgentTurnFailedUpdated -> "agent_turn_failed"
        is build.raft.app.model.AgentTurnFailedCleared -> "agent_turn_failed_cleared"
        is build.raft.app.model.ConversationWorkerStateUpdated -> "conversation_worker_state"
        is build.raft.app.model.ServerFeaturesChanged -> "server_features_changed"
        is build.raft.app.model.ActivityChanged -> "activity_changed"
        // Never dirties Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.ActivityDoneUpdated -> "activity_done_updated"
        // Handled by SharedActivityPinsStore (updatesHomeSnapshot is false); named for diagnostics only.
        is build.raft.app.model.ActivityPinsUpdated -> "activity_pins_updated"
        // Handled by SharedToAnswerStore (updatesHomeSnapshot is false); named for diagnostics only.
        is build.raft.app.model.ToAnswerChanged -> "to_answer_changed"
        is build.raft.app.model.JointInvitesChanged -> "joint_invites_changed"
        is build.raft.app.model.PermissionUpdatesChanged -> "permission_updates_changed"
        is build.raft.app.model.SeatJoinBlocksChanged -> "seat_join_blocks_changed"
        is build.raft.app.model.RailPlacesUpdated -> "rail_places_updated"
        is build.raft.app.model.MobilePlacesUpdated -> "mobile_places_updated"
        is build.raft.app.model.RailPlacesAppsChanged -> "rail_places_apps_changed"
        is build.raft.app.model.ServerAppearanceUpdated -> "appearance_updated"
        // Never dirties Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.UserProfileUpdated -> "user_profile_updated"
        // Never dirties Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.ProductFeedbackUnreadUpdated -> "product_feedback_unread"
        // Never dirties Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.FeedbackReportSessionRecord -> "feedback_report_session_record"
        // Never dirties Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.LinkCardOperationChanged -> "link_card_operation_changed"
        is build.raft.app.model.LinkCardChanged -> "link_card_changed"
        is build.raft.app.model.ActorUpdated -> "actor_updated"
        is build.raft.app.model.ActorInvalidated -> "actor_invalidated"
        // Never dirties Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.AgentWorkersChanged -> "agent_workers_changed"
        // Never dirties Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.AgentMigrationUpdated -> "agent_migration_updated"
        // Never dirties Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.MessageDisplayPrefsChanged -> "message_display_prefs_updated"
        // Never dirties Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.AgentActivitySubscribed -> "agent_activity_subscribed"
        is build.raft.app.model.ThreadReplyUpdated -> "thread_reply_updated"
        // Never dirty Home (updatesHomeSnapshot is false); named for the diagnostics only.
        is build.raft.app.model.NotificationLevelChanged -> "notification_level_changed"
        is build.raft.app.model.NotificationAccountSettingsChanged -> "notification_account_settings_changed"
        is build.raft.app.model.NotificationRetracted -> "notification_retract"
        is build.raft.app.model.NotificationBadgeUpdated -> "notification_badge"
        is build.raft.app.model.NotificationNoticeReceived -> "notification_notice"
        // Handled by SharedChannelAuthorityStore (updatesHomeSnapshot is false); named for diagnostics only.
        is build.raft.app.model.ChannelAuthorityUpdated -> "channel_authority_updated"
        else -> "realtime"
    }

private fun Throwable.safeHomeStoreDiagnosticsType(): String =
    this::class.simpleName?.takeIf { it.isNotBlank() } ?: "Throwable"

/**
 * Home state for a pushed page, seeded with the store's CURRENT value (data-layer plan: pages never
 * start from an empty default). Collect it with `collectAsState()` so the first frame already has
 * the pin state and the conversation rows the store holds; a page without a Home store gets a fixed
 * empty state.
 */
@RaftCoreInternalApi fun SharedHomeStore?.homeStateForPage(): StateFlow<SharedHomeState> =
    this?.state ?: MutableStateFlow(SharedHomeState())

/** A channel just joined here, kept joined across fetches that don't say so yet. */
@RaftCoreInternalApi data class HomeJoinedChannelGuard(
    val serverId: ServerId,
    val channelId: ChannelId,
    val rowIfMissing: HomeChannelRow?,
    val at: kotlin.time.TimeSource.Monotonic.ValueTimeMark,
) {
    /** No longer needed: [snapshot] of this server lists the channel as joined, or the lag window passed. */
    fun settledBy(snapshot: HomeSnapshot): Boolean =
        at.elapsedNow() >= HOME_REPLICA_LAG_GUARD ||
            (snapshot.server.id == serverId && snapshot.channels.any { it.channelId == channelId && it.joined })
}

private fun HomeChannelRow.withJoinedMembership(): HomeChannelRow =
    copy(
        joined = true,
        permissions =
            permissions.copy(
                canSend = !archived,
                canAttach = !archived,
                canCreateTask = !archived,
            ),
    )

/** Result of looking up a server's Home snapshot along with whether it came from a live network fetch. */
@RaftCoreInternalApi data class HomeSnapshotLookup(
    val snapshot: HomeSnapshot,
    val authoritative: Boolean,
)

/** The row of [channelId] marked joined, or [rowIfMissing] listed when there is none; unchanged otherwise. */
@RaftCoreInternalApi fun HomeSnapshot.withJoinedChannel(channelId: ChannelId, rowIfMissing: HomeChannelRow?): HomeSnapshot {
    val existing = channels.firstOrNull { it.channelId == channelId }
    return when {
        existing == null && rowIfMissing != null ->
            copy(channels = channels + rowIfMissing.withJoinedMembership())
        existing == null -> this
        existing.joined &&
            existing.permissions.canSend == !existing.archived &&
            existing.permissions.canAttach == !existing.archived &&
            existing.permissions.canCreateTask == !existing.archived -> this
        else ->
            copy(channels = channels.map { if (it.channelId == channelId) it.withJoinedMembership() else it })
    }
}

/** This snapshot with the [guards] of its server applied. */
@RaftCoreInternalApi fun HomeSnapshot.withJoinedChannelsFrom(guards: List<HomeJoinedChannelGuard>): HomeSnapshot =
    guards
        .filter { it.serverId == server.id }
        .fold(this) { snapshot, guard -> snapshot.withJoinedChannel(guard.channelId, guard.rowIfMissing) }

/** How long a realtime-advanced Home row outranks an older fetched copy (replica lag p99 is > 20 s). */
@RaftCoreInternalApi val HOME_REPLICA_LAG_GUARD: kotlin.time.Duration = kotlin.time.Duration.parse("60s")

/** A channel created here, kept across fetches that don't list it yet. */
@RaftCoreInternalApi data class HomeCreatedChannelGuard(
    val serverId: ServerId,
    val channel: HomeChannelRow,
    val at: kotlin.time.TimeSource.Monotonic.ValueTimeMark,
) {
    /** No longer needed: [snapshot] of this server lists the channel, or the lag window passed. */
    fun settledBy(snapshot: HomeSnapshot): Boolean =
        at.elapsedNow() >= HOME_REPLICA_LAG_GUARD ||
            (snapshot.server.id == serverId && snapshot.channels.any { it.channelId == channel.channelId })
}

/** This snapshot plus the [guards] of its server's channels it doesn't list. */
@RaftCoreInternalApi fun HomeSnapshot.withCreatedChannelsFrom(guards: List<HomeCreatedChannelGuard>): HomeSnapshot {
    val missing =
        guards.filter { guard ->
            guard.serverId == server.id && channels.none { it.channelId == guard.channel.channelId }
        }
    return if (missing.isEmpty()) this else copy(channels = channels + missing.map { it.channel })
}

/**
 * Overlays canonical channel metadata from [entityState] (or pending pre-fetch patches) onto this
 * Home snapshot's channel rows while preserving per-screen/transient fields (unread/mention counts,
 * last message, read state, drafts, activity mute, viewer permissions/capabilities, and `joined`
 * membership state owned by join/leave guards and optimistic rollbacks).
 */
@RaftCoreInternalApi fun HomeSnapshot.withCanonicalChannelEntities(
    entityState: ChannelEntityStoreState,
): HomeSnapshot {
    if (channels.isEmpty() || (entityState.byChannel.isEmpty() && entityState.pendingPatches.isEmpty())) {
        return this
    }
    var changed = false
    val serverIdValue = server.id.value
    val nextChannels =
        channels.map { row ->
            val entity = entityState.entityOf(serverIdValue, row.channelId.value)
            val updated =
                if (entity != null) {
                    row.withCanonicalChannelEntity(entity)
                } else {
                    val pending = entityState.pendingPatchOf(serverIdValue, row.channelId.value)
                    if (pending != null) row.withPendingChannelPatch(pending) else row
                }
            if (updated !== row) {
                changed = true
            }
            updated
        }
    return if (!changed) this else copy(channels = nextChannels)
}

private fun HomeChannelRow.withCanonicalChannelEntity(entity: CanonicalChannelEntity): HomeChannelRow {
    val nextName =
        if (name.trim().removePrefix("#").trim() == entity.name) name else entity.name
    val nextSubtitle =
        if (subtitle?.trim()?.takeIf { it.isNotEmpty() } == entity.description) subtitle else entity.description
    val normalizedRowType =
        channelType.normalizedNonDmChannelTypeOrNull()
            ?: if (kind == ConversationKind.Joint) "joint" else "channel"
    val nextType = if (normalizedRowType == entity.channelType) channelType else entity.channelType
    val nextKind = entity.conversationKind
    val nextGuestVisible = entity.visitorVisible
    val nextArchived = entity.archived
    val nextHasExternalRelation = entity.hasExternalRelation
    val nextBridgeProvider =
        if (bridgeProvider?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } == entity.bridgeProvider) {
            bridgeProvider
        } else {
            entity.bridgeProvider
        }
    val nextBridgeSyncProblem = entity.bridgeSyncProblem
    val nextBridgeSyncReason = entity.bridgeSyncReason
    val nextHasAnnouncement = if (loungeAgentId.isNullOrBlank()) entity.hasAnnouncement else hasAnnouncement
    val nextJointChannelId = entity.jointChannelId
    val nextJointRole = entity.jointRole
    val nextJointPeerServerId = entity.jointPeerServerId
    val nextJointPeerServerName = entity.jointPeerServerName
    val nextJointPeerServerSlug = entity.jointPeerServerSlug
    val nextJointPeerStatus = entity.jointPeerStatus
    val nextJointServers = entity.jointServers
    val nextActiveJointServerIds = entity.activeJointServerIds
    val nextJointBillingLocked = entity.jointBillingLocked
    val nextJointOverLimitGraceEndsAt = entity.jointOverLimitGraceEndsAt
    val nextExternalFreezeAt = entity.externalFreezeAt
    val nextLoungeAgentId = entity.loungeAgentId ?: loungeAgentId
    val nextMemberCount = entity.memberCount ?: memberCount
    if (
        nextName == name &&
        nextSubtitle == subtitle &&
        nextType == channelType &&
        nextKind == kind &&
        nextGuestVisible == guestVisible &&
        nextArchived == archived &&
        nextHasExternalRelation == hasExternalRelation &&
        nextBridgeProvider == bridgeProvider &&
        nextBridgeSyncProblem == bridgeSyncProblem &&
        nextBridgeSyncReason == bridgeSyncReason &&
        nextHasAnnouncement == hasAnnouncement &&
        nextJointChannelId == jointChannelId &&
        nextJointRole == jointRole &&
        nextJointPeerServerId == jointPeerServerId &&
        nextJointPeerServerName == jointPeerServerName &&
        nextJointPeerServerSlug == jointPeerServerSlug &&
        nextJointPeerStatus == jointPeerStatus &&
        nextJointServers == jointServers &&
        nextActiveJointServerIds == activeJointServerIds &&
        nextJointBillingLocked == jointBillingLocked &&
        nextJointOverLimitGraceEndsAt == jointOverLimitGraceEndsAt &&
        nextExternalFreezeAt == externalFreezeAt &&
        nextLoungeAgentId == loungeAgentId &&
        nextMemberCount == memberCount
    ) {
        return this
    }
    return copy(
        name = nextName,
        subtitle = nextSubtitle,
        channelType = nextType,
        kind = nextKind,
        guestVisible = nextGuestVisible,
        archived = nextArchived,
        hasExternalRelation = nextHasExternalRelation,
        bridgeProvider = nextBridgeProvider,
        bridgeSyncProblem = nextBridgeSyncProblem,
        bridgeSyncReason = nextBridgeSyncReason,
        hasAnnouncement = nextHasAnnouncement,
        jointChannelId = nextJointChannelId,
        jointRole = nextJointRole,
        jointPeerServerId = nextJointPeerServerId,
        jointPeerServerName = nextJointPeerServerName,
        jointPeerServerSlug = nextJointPeerServerSlug,
        jointPeerStatus = nextJointPeerStatus,
        jointServers = nextJointServers,
        activeJointServerIds = nextActiveJointServerIds,
        jointBillingLocked = nextJointBillingLocked,
        jointOverLimitGraceEndsAt = nextJointOverLimitGraceEndsAt,
        externalFreezeAt = nextExternalFreezeAt,
        loungeAgentId = nextLoungeAgentId,
        memberCount = nextMemberCount,
    )
}

private fun HomeChannelRow.withPendingChannelPatch(pending: ChannelPendingPatchOverlay): HomeChannelRow {
    val nextName =
        when {
            pending.name == null -> name
            name.trim().removePrefix("#").trim() == pending.name -> name
            else -> pending.name
        }
    val nextSubtitle =
        if (pending.updateDescription) {
            if (subtitle?.trim()?.takeIf { it.isNotEmpty() } == pending.description) subtitle else pending.description
        } else {
            subtitle
        }
    val nextType = pending.channelType ?: channelType
    val nextKind =
        when (pending.channelType) {
            "joint" -> ConversationKind.Joint
            "channel",
            "private" -> ConversationKind.Channel
            else -> kind
        }
    val nextGuestVisible = pending.expectedVisitorVisibleFor(nextName) ?: guestVisible
    val nextArchived = pending.archived ?: archived
    val nextHasAnnouncement =
        if (loungeAgentId.isNullOrBlank()) (pending.hasAnnouncement ?: hasAnnouncement) else hasAnnouncement
    if (
        nextName == name &&
        nextSubtitle == subtitle &&
        nextType == channelType &&
        nextKind == kind &&
        nextGuestVisible == guestVisible &&
        nextArchived == archived &&
        nextHasAnnouncement == hasAnnouncement
    ) {
        return this
    }
    return copy(
        name = nextName,
        subtitle = nextSubtitle,
        channelType = nextType,
        kind = nextKind,
        guestVisible = nextGuestVisible,
        archived = nextArchived,
        hasAnnouncement = nextHasAnnouncement,
    )
}

/**
 * Updates `name`, optional `subtitle`, `channelType` (visibility), and `guestVisible` on the
 * matching channel row after a live `channel:updated` event or own channel settings mutation so
 * Home, `LocalRaftChannelKinds`, and persisted identity stay current even while Home reloads are
 * deferred.
 */
@RaftCoreInternalApi fun HomeSnapshot.withChannelProfile(
    channelId: ChannelId,
    name: String? = null,
    description: String? = null,
    updateDescription: Boolean = false,
    channelType: String? = null,
    guestVisible: Boolean? = null,
): HomeSnapshot {
    val cleanName = name?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }
    val cleanDescription = description?.trim()?.takeIf { it.isNotEmpty() }
    val cleanType = channelType.normalizedNonDmChannelTypeOrNull()
    if (cleanName == null && !updateDescription && cleanType == null && guestVisible == null) return this
    var changed = false
    val nextChannels =
        channels.map { row ->
            if (row.channelId != channelId) {
                row
            } else {
                val nextName = cleanName ?: row.name
                val nextSubtitle = if (updateDescription) cleanDescription else row.subtitle
                val nextType = cleanType ?: row.channelType
                val nextKind =
                    when (cleanType) {
                        "joint" -> ConversationKind.Joint
                        "channel",
                        "private" -> ConversationKind.Channel
                        else -> row.kind
                    }
                val nextGuestVisible =
                    when {
                        guestVisible != null -> guestVisible
                        cleanType == "private" && !nextName.removePrefix("#").equals("all", ignoreCase = true) -> false
                        else -> row.guestVisible
                    }
                if (
                    nextName == row.name &&
                    nextSubtitle == row.subtitle &&
                    nextType == row.channelType &&
                    nextKind == row.kind &&
                    nextGuestVisible == row.guestVisible
                ) {
                    row
                } else {
                    changed = true
                    row.copy(
                        name = nextName,
                        subtitle = nextSubtitle,
                        channelType = nextType,
                        kind = nextKind,
                        guestVisible = nextGuestVisible,
                    )
                }
            }
        }
    return if (!changed) this else copy(channels = nextChannels)
}

/**
 * Updates `hasAnnouncement` on the matching channel or DM row after a live `channel:updated`
 * event so opening that conversation reserves (or stops reserving) the 40dp strip immediately
 * even while Home reloads are deferred (slock #17116).
 */
@RaftCoreInternalApi fun HomeSnapshot.withChannelAnnouncementHint(
    channelId: ChannelId,
    hasAnnouncement: Boolean,
): HomeSnapshot {
    var changed = false
    val nextChannels =
        channels.map { row ->
            if (row.channelId == channelId && row.loungeAgentId.isNullOrBlank() && row.hasAnnouncement != hasAnnouncement) {
                changed = true
                row.copy(hasAnnouncement = hasAnnouncement)
            } else {
                row
            }
        }
    val nextDms =
        directMessages.map { row ->
            if (row.channelId == channelId && row.hasAnnouncement != hasAnnouncement) {
                changed = true
                row.copy(hasAnnouncement = hasAnnouncement)
            } else {
                row
            }
        }
    return if (!changed) this else copy(channels = nextChannels, directMessages = nextDms)
}

/**
 * Updates `channelCapabilities` on the matching channel row after a live
 * `channel:authority-updated` refetch.
 */
@RaftCoreInternalApi fun HomeSnapshot.withChannelCapabilities(
    channelId: ChannelId,
    capabilities: ChannelCapabilities,
): HomeSnapshot {
    var changed = false
    val nextChannels =
        channels.map { row ->
            if (row.channelId == channelId && row.channelCapabilities != capabilities) {
                changed = true
                row.copy(channelCapabilities = capabilities)
            } else {
                row
            }
        }
    return if (!changed) this else copy(channels = nextChannels)
}

@RaftCoreInternalApi data class HomeRealtimeRowGuard(
    val serverId: ServerId,
    val seq: Long,
    val at: kotlin.time.TimeSource.Monotonic.ValueTimeMark,
) {
    /** Still protects [key] against a fetch of [fetchServerId] that answered [fetchedSeqs]. */
    fun guards(fetchServerId: ServerId, key: String, fetchedSeqs: Map<String, Long>): Boolean {
        if (serverId != fetchServerId) return false
        if (at.elapsedNow() >= HOME_REPLICA_LAG_GUARD) return false
        val fetchedSeq = fetchedSeqs[key] ?: return true
        return fetchedSeq < seq
    }
}
