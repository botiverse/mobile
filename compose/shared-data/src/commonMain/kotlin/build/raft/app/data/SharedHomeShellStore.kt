package build.raft.app.data

import build.raft.app.data.realtime.RaftRealtimeConnectionCauses
import build.raft.app.model.Message
import build.raft.app.model.MessageNew
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.RealtimeEvent
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

const val SharedHomeShellDestinationSearch = "search"
const val SharedHomeShellDestinationActivity = "activity"
const val SharedHomeShellDestinationSaved = "saved"

data class SharedHomeShellState(
    val home: SharedHomeState = SharedHomeState(),
    val activity: SharedActivityState = SharedActivityState(),
    val searchSaved: SharedHomeSearchSavedState = SharedHomeSearchSavedState(),
    val destination: String? = null,
    val selectedTab: String? = null,
    val selectedConversationId: String? = null,
    val primarySurfaceVisible: Boolean = false
) {
    val notifications: List<SharedHomeNotification>
        get() = home.notifications

    val isActivityVisible: Boolean
        get() = destination == SharedHomeShellDestinationActivity || selectedTab == "activity"
}

sealed interface SharedHomeShellIntent {
    data object Start : SharedHomeShellIntent
    data object ForegroundRefresh : SharedHomeShellIntent
    data class SetSurfaceVisible(val visible: Boolean) : SharedHomeShellIntent
    data object OpenActivity : SharedHomeShellIntent
    data object OpenSaved : SharedHomeShellIntent
    data object OpenSearch : SharedHomeShellIntent
    data object CloseSecondaryDestination : SharedHomeShellIntent
    data class SetSelectedTab(val tab: String) : SharedHomeShellIntent
    data class SetSelectedConversation(val conversationId: String?) : SharedHomeShellIntent
    data class SelectTopAction(val action: SharedHomeTopAction) : SharedHomeShellIntent
    data class DismissNotification(val id: String) : SharedHomeShellIntent
    data class ApplyRealtimeEvent(val serverId: String, val event: RealtimeEvent) : SharedHomeShellIntent
    data class ApplyBackgroundServerUnreadEvent(val serverId: String, val event: RealtimeEvent) : SharedHomeShellIntent
    data class Home(val intent: SharedHomeIntent) : SharedHomeShellIntent
    data class Activity(val intent: SharedActivityIntent) : SharedHomeShellIntent
    data class SearchSaved(val intent: SharedHomeSearchSavedIntent) : SharedHomeShellIntent
}

class SharedHomeShellStore(
    homeState: StateFlow<SharedHomeState>,
    activityState: StateFlow<SharedActivityState>,
    searchSavedState: StateFlow<SharedHomeSearchSavedState>,
    private val dispatchHome: (SharedHomeIntent) -> Unit,
    /** Visibility-driven Home refresh; may join a load the same foreground transition launched. */
    private val dispatchHomeVisibleRefresh: () -> Unit = { dispatchHome(SharedHomeIntent.ForegroundRefresh) },
    private val acceptHome: suspend (SharedHomeIntent) -> Unit = { intent -> dispatchHome(intent) },
    private val dispatchActivity: (SharedActivityIntent) -> Unit,
    private val acceptActivityRealtime: suspend (SharedActivityIntent) -> Unit = { intent -> dispatchActivity(intent) },
    private val dispatchSearchSaved: (SharedHomeSearchSavedIntent) -> Unit,
    private val refreshActivitySummary: (serverId: String?, reason: String) -> Unit = { _, _ ->
        dispatchActivity(SharedActivityIntent.Refresh)
    },
    private val resetActivity: () -> Unit = {},
    private val diagnosticsLogger: (String) -> Unit = {},
    private val scope: CoroutineScope,
    /** As [SharedHomeStore]'s: the selected conversation skips Activity unread only while it is seen. */
    private val selectedConversationSeen: () -> Boolean = { RaftHostInUse.isInUse },
    /** Process-wide freshness signal (#wg-mobile-feedback:#274 Phase 2). */
    private val freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
    private val freshnessNowMillis: () -> Long = ::raftForegroundGateNowMillis,
    private val freshnessLiveConnectionToken: (serverId: String) -> Long? =
        RaftRealtimeConnectionCauses::liveConnectionToken,
    /**
     * Outcome-reporting refresh hooks used by [freshnessGate] (`trackOutcome = true`) so a failed
     * catch-up never consumes the 10 s coalesce window (#wg-mobile-feedback:#273/#274).
     */
    private val refreshHomeForFreshness: (suspend () -> Boolean)? = null,
    private val refreshActivityForFreshness: (suspend () -> Boolean)? = null,
    private val refreshActivityForSilentPull: (suspend () -> Boolean)? = null,
    /**
     * Warm foreground return while Home is not the visible destination (Activity / Saved / Search):
     * trigger a throttled `/servers/unread-summary` refresh on multi-server accounts so other
     * servers' reads on Web/Desktop clear `serverActivityUnread[otherServer]`.
     */
    private val refreshHiddenServerActivityUnread: () -> Unit = {},
    /**
     * Shared random `afterDrop` reconnect jitter scheduler (`#wg-mobile-sync:#543` / `#proj-o11y:#79`):
     * when non-null, unsolicited-drop reconnect catch-ups (`event.afterDrop == true`) join one
     * shared delay batch with Activity unread summary and followed-task unread instead of firing
     * immediately on reconnect.
     */
    private val afterDropCatchUpScheduler: RaftAfterDropCatchUpScheduler? = null,
    /**
     * Re-reads `GET /servers` on an explicit user Home silent pull-to-refresh when the cached
     * session still marks the active server as a guest, returning true when the session's server
     * list was reloaded so Home syncs the updated role (#proj-mobile:#750). Never called for
     * automatic foreground/reconnect catch-ups.
     */
    private val refreshServerRoleIfGuestOnSilentPull: (suspend (serverId: String) -> Boolean)? = null,
) {
    private val freshnessLock = SynchronizedObject()
    private val freshnessGate =
        RaftFreshnessGate(
            foreground = false,
            reconnect = true,
            nowMillis = freshnessNowMillis,
            trackOutcome = true,
            liveConnectionToken = freshnessLiveConnectionToken,
        )
    private var freshnessObserveJob: Job? = null
    private var freshnessCatchUpJob: Job? = null
    private var freshnessServerId: String? = null
    private var freshnessHostVisible: Boolean = false
    private var freshnessCatchUpInFlight: Boolean = false
    private var pendingAfterDropServerId: String? = null
    private var pendingAfterDropToken: Long = 0L

    private companion object {
        private val nextAfterDropInstanceLock = SynchronizedObject()
        private var nextAfterDropInstanceSeq: Long = 0L

        private fun nextAfterDropSource(): String =
            synchronized(nextAfterDropInstanceLock) {
                nextAfterDropInstanceSeq += 1L
                "home_shell:$nextAfterDropInstanceSeq"
            }
    }

    private val afterDropSource: String = nextAfterDropSource()
    private var onFreshnessCatchUpTriggered: (
        trigger: RaftFreshnessTrigger,
        serverId: String,
        tab: String,
        destination: String?,
    ) -> Unit = { _, _, _, _ -> }

    private var observedHomeServerId: String? = homeState.value.activeHomeServerId()
    private var pendingSavedSummaryRefreshServerId: String? = null

    private val _homeCatchUpInFlight = MutableStateFlow(false)
    private var homeCatchUpGeneration: Long = 0L

    /** True while a Home freshness catch-up or silent pull is in flight (#proj-mobile:#653). */
    val homeCatchUpInFlight: StateFlow<Boolean> = _homeCatchUpInFlight.asStateFlow()

    private val _state =
        MutableStateFlow(
            SharedHomeShellState(
                home = homeState.value,
                activity = activityState.value,
                searchSaved = searchSavedState.value
            )
        )
    val state: StateFlow<SharedHomeShellState> = _state.asStateFlow()

    private val jobs =
        listOf(
            scope.launch {
                homeState.collect { home ->
                    val previousServerId = observedHomeServerId
                    val nextServerId = home.activeHomeServerId()
                    val summariesCanRefresh = home.canRefreshHomeBadgeSummaries()
                    observedHomeServerId = nextServerId ?: previousServerId
                    _state.value = _state.value.copy(home = home)
                    if (nextServerId != null && previousServerId != nextServerId) {
                        if (previousServerId != null) {
                            // The Activity store shows the new server's cached feed and refetches
                            // it on every switch, including back to a server seen before.
                            dispatchActivity(SharedActivityIntent.ServerSelected(nextServerId))
                            dispatchSearchSaved(SharedHomeSearchSavedIntent.ClearSavedSummary)
                            refreshActivitySummary(nextServerId, "server_switch")
                        }
                        if (summariesCanRefresh) {
                            pendingSavedSummaryRefreshServerId = null
                            if (previousServerId == null) {
                                refreshBadgeSummaries(nextServerId, "server_ready")
                            } else {
                                refreshSavedSummary()
                            }
                        } else {
                            pendingSavedSummaryRefreshServerId = nextServerId
                        }
                    } else if (
                        nextServerId != null &&
                            pendingSavedSummaryRefreshServerId == nextServerId &&
                            summariesCanRefresh
                    ) {
                        pendingSavedSummaryRefreshServerId = null
                        refreshSavedSummary()
                    }
                }
            },
            scope.launch {
                activityState.collect { activity ->
                    _state.value = _state.value.copy(activity = activity)
                }
            },
            scope.launch {
                searchSavedState.collect { searchSaved ->
                    _state.value = _state.value.copy(searchSaved = searchSaved)
                }
            }
        )

    fun dispatch(intent: SharedHomeShellIntent) {
        if (intent.shouldLogHomeShellDispatch()) {
            diagnosticsLogger(
                "home_shell_dispatch intent=${intent.toSharedHomeShellIntentDiagnosticsLabel()} " +
                    "destination=${_state.value.destination ?: "_"} surfaceVisible=${_state.value.primarySurfaceVisible} " +
                    "selectedConversation=${_state.value.selectedConversationId ?: "_"} " +
                    "home=${_state.value.home.toSharedHomeShellHomeSummary()}"
            )
        }
        when (intent) {
            SharedHomeShellIntent.Start -> {
                diagnosticsLogger("home_shell_forward_home intent=hydrate:start source=shell_start")
                dispatchHome(SharedHomeIntent.Start)
            }
            SharedHomeShellIntent.ForegroundRefresh -> refreshVisibleHomeDestination()
            is SharedHomeShellIntent.SetSurfaceVisible -> setSurfaceVisible(intent.visible)
            SharedHomeShellIntent.OpenActivity -> openDestination(SharedHomeShellDestinationActivity)
            SharedHomeShellIntent.OpenSaved -> openDestination(SharedHomeShellDestinationSaved)
            SharedHomeShellIntent.OpenSearch -> openDestination(SharedHomeShellDestinationSearch)
            SharedHomeShellIntent.CloseSecondaryDestination -> {
                _state.value = _state.value.copy(destination = null)
                recheckFreshnessVisibility()
            }
            is SharedHomeShellIntent.SetSelectedTab -> setSelectedTab(intent.tab)
            is SharedHomeShellIntent.SetSelectedConversation -> {
                _state.value = _state.value.copy(selectedConversationId = intent.conversationId)
                // task #299: the home store keeps its own selectedConversationId
                // which the realtime merge uses to suppress unread increments for
                // the "active" conversation. Leaving a conversation only clears
                // the shell field, so forward the clear or the last opened
                // conversation would never accrue unread again.
                if (intent.conversationId == null) {
                    dispatchHome(SharedHomeIntent.ClearSelectedConversation)
                }
            }
            is SharedHomeShellIntent.SelectTopAction ->
                dispatchHome(SharedHomeIntent.SelectTopAction(intent.action))
            is SharedHomeShellIntent.DismissNotification ->
                dispatchHome(SharedHomeIntent.DismissNotification(intent.id))
            is SharedHomeShellIntent.ApplyRealtimeEvent -> applyRealtimeEvent(intent.serverId, intent.event)
            is SharedHomeShellIntent.ApplyBackgroundServerUnreadEvent ->
                dispatchHome(SharedHomeIntent.ApplyBackgroundServerUnreadEvent(intent.serverId, intent.event))
            is SharedHomeShellIntent.Home -> dispatchHomeIntent(intent.intent)
            is SharedHomeShellIntent.Activity ->
                if (intent.intent == SharedActivityIntent.SilentPull) {
                    requestSilentPull(preferSilentActivity = true)
                } else {
                    dispatchActivity(intent.intent)
                }
            is SharedHomeShellIntent.SearchSaved -> dispatchSearchSaved(intent.intent)
        }
    }

    fun reset() {
        resetActivity()
        val droppedAfterDrop: String? =
            synchronized(freshnessLock) {
                freshnessCatchUpJob?.cancel()
                freshnessCatchUpJob = null
                freshnessCatchUpInFlight = false
                val pending = pendingAfterDropServerId
                pendingAfterDropServerId = null
                pendingAfterDropToken += 1L
                homeCatchUpGeneration += 1L
                _homeCatchUpInFlight.value = false
                freshnessServerId = null
                freshnessHostVisible = false
                freshnessGate.reset()
                pending
            }
        if (droppedAfterDrop != null) {
            afterDropCatchUpScheduler?.cancel(afterDropSource, droppedAfterDrop)
        }
        _state.value =
            _state.value.copy(
                destination = null,
                selectedTab = null,
                selectedConversationId = null,
                primarySurfaceVisible = false
            )
    }

    /**
     * Binds the shell's Home / DMs / Activity routes to the store-owned outcome-tracked
     * [RaftFreshnessGate] (#wg-mobile-feedback:#274 Phase 2). Lazily collects [freshness] while
     * active; triggers while hidden or on another tab (e.g. More, Tasks) are held and drained as
     * soon as an eligible route is visible again.
     */
    fun setFreshnessScope(
        serverId: String?,
        visible: Boolean,
        onTriggered: (
            trigger: RaftFreshnessTrigger,
            serverId: String,
            tab: String,
            destination: String?,
        ) -> Unit = { _, _, _, _ -> },
    ) {
        val normalizedServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        var cancelAfterDropServerId: String? = null
        val drained: Pair<RaftFreshnessTrigger, String>? =
            synchronized(freshnessLock) {
                val previousServerId = freshnessServerId
                val wasRouteVisible = isFreshnessRouteVisibleLocked()
                freshnessServerId = normalizedServerId
                freshnessHostVisible = visible
                onFreshnessCatchUpTriggered = onTriggered
                if (freshnessObserveJob?.isActive != true) {
                    freshnessObserveJob =
                        scope.launch {
                            freshness.collect { event ->
                                onFreshnessEvent(event)
                            }
                        }
                }
                if (previousServerId != null && normalizedServerId != previousServerId) {
                    val droppedAfterDrop = pendingAfterDropServerId
                    if (droppedAfterDrop != null) {
                        pendingAfterDropServerId = null
                        pendingAfterDropToken += 1L
                        freshnessCatchUpInFlight = false
                        cancelAfterDropServerId = droppedAfterDrop
                    }
                    if (!freshnessCatchUpInFlight) {
                        freshnessGate.reset()
                    }
                }
                val nowRouteVisible = isFreshnessRouteVisibleLocked()
                if (!wasRouteVisible && nowRouteVisible && normalizedServerId != null) {
                    freshnessGate.onVisibilityChanged(visible = true, serverId = normalizedServerId)?.let { trigger ->
                        freshnessCatchUpInFlight = true
                        trigger to normalizedServerId
                    }
                } else {
                    null
                }
            }
        if (cancelAfterDropServerId != null) {
            afterDropCatchUpScheduler?.cancel(afterDropSource, cancelAfterDropServerId)
        }
        if (drained != null) {
            startFreshnessCatchUp(drained.first, drained.second)
        }
    }

    fun stopFreshnessObserver() {
        var cancelAfterDropServerId: String? = null
        synchronized(freshnessLock) {
            freshnessObserveJob?.cancel()
            freshnessObserveJob = null
            freshnessHostVisible = false
            freshnessServerId = null
            onFreshnessCatchUpTriggered = { _, _, _, _ -> }
            val droppedAfterDrop = pendingAfterDropServerId
            if (droppedAfterDrop != null) {
                pendingAfterDropServerId = null
                pendingAfterDropToken += 1L
                freshnessCatchUpInFlight = false
                cancelAfterDropServerId = droppedAfterDrop
            }
            if (!freshnessCatchUpInFlight) {
                freshnessGate.reset()
            }
        }
        if (cancelAfterDropServerId != null) {
            afterDropCatchUpScheduler?.cancel(afterDropSource, cancelAfterDropServerId)
        }
    }

    private fun isFreshnessRouteVisibleLocked(): Boolean {
        if (!freshnessHostVisible || freshnessServerId == null) return false
        val current = _state.value
        return isHomeShellFreshnessRouteEligible(current.selectedTab, current.destination)
    }

    private fun recheckFreshnessVisibility() {
        val drained: Pair<RaftFreshnessTrigger, String>? =
            synchronized(freshnessLock) {
                val serverId = freshnessServerId ?: return
                if (!isFreshnessRouteVisibleLocked()) return
                freshnessGate.onVisibilityChanged(visible = true, serverId = serverId)?.let { trigger ->
                    freshnessCatchUpInFlight = true
                    trigger to serverId
                }
            }
        if (drained != null) {
            startFreshnessCatchUp(drained.first, drained.second)
        }
    }

    /**
     * Silent pull-to-refresh on Home / Activity (#proj-mobile:#512): shares [freshnessGate]
     * (10 s debounce counting realtime pushes and foreground/reconnect catch-up) and runs the
     * exact same silent catch-up hook as `#500` / `#274`.
     */
    fun requestSilentPull(preferSilentActivity: Boolean = false) {
        var cancelAfterDropServerId: String? = null
        var pullTrigger = RaftFreshnessTrigger.Foreground
        val started: String? =
            synchronized(freshnessLock) {
                val serverId = freshnessServerId ?: return
                if (!isFreshnessRouteVisibleLocked()) return
                val pendingDrop = pendingAfterDropServerId
                if (pendingDrop == serverId) {
                    // Promote the waiting afterDrop reconnect into an immediate pull catch-up:
                    // freshnessGate is already inFlight for this reconnect, so we never drop it
                    // even if a realtime push arrived within the 10 s debounce window.
                    pendingAfterDropServerId = null
                    pendingAfterDropToken += 1L
                    cancelAfterDropServerId = pendingDrop
                    pullTrigger = RaftFreshnessTrigger.Reconnect
                    serverId
                } else {
                    if (pendingDrop != null) {
                        pendingAfterDropServerId = null
                        pendingAfterDropToken += 1L
                        freshnessCatchUpInFlight = false
                        cancelAfterDropServerId = pendingDrop
                        freshnessGate.onCatchUpCompleted(succeeded = false, visible = false)
                    }
                    if (!freshnessGate.tryStartSilentPull(serverId)) return@synchronized null
                    freshnessCatchUpInFlight = true
                    serverId
                }
            }
        if (cancelAfterDropServerId != null) {
            afterDropCatchUpScheduler?.cancel(afterDropSource, cancelAfterDropServerId)
        }
        if (started != null) {
            startFreshnessCatchUp(
                trigger = pullTrigger,
                serverId = started,
                silentPull = true,
                preferSilentActivity = preferSilentActivity,
            )
        }
    }

    private fun onAfterDropExternallyCancelled(targetServerId: String, expectedToken: Long) {
        val followUp: Pair<RaftFreshnessTrigger, String>? =
            synchronized(freshnessLock) {
                if (pendingAfterDropServerId != targetServerId || pendingAfterDropToken != expectedToken) return
                pendingAfterDropServerId = null
                freshnessCatchUpInFlight = false
                val currentServerId = freshnessServerId
                val visible = currentServerId != null && isFreshnessRouteVisibleLocked()
                val next = freshnessGate.onCatchUpCompleted(succeeded = false, visible = visible)
                if (next != null && currentServerId != null) {
                    freshnessCatchUpInFlight = true
                    next to currentServerId
                } else {
                    null
                }
            }
        if (followUp != null) {
            startFreshnessCatchUp(followUp.first, followUp.second)
        }
    }

    private fun onFreshnessEvent(event: RaftFreshnessEvent) {
        val scheduler = afterDropCatchUpScheduler
        val delayedAfterDrop = event.trigger == RaftFreshnessTrigger.Reconnect && event.afterDrop && scheduler != null
        var cancelAfterDropServerId: String? = null
        var scheduleAfterDrop = false
        var scheduledToken = 0L
        val fired: Pair<RaftFreshnessTrigger, String>? =
            synchronized(freshnessLock) {
                val serverId = freshnessServerId ?: return
                val visible = isFreshnessRouteVisibleLocked()
                val pendingDrop = pendingAfterDropServerId
                if (pendingDrop != null) {
                    val acceptedBefore = freshnessGate.acceptedEventCount()
                    val trigger = freshnessGate.onEvent(event, serverId, visible = visible)
                    if (freshnessGate.acceptedEventCount() == acceptedBefore) {
                        // Ignored event (e.g., duplicate transportEpoch from rooms:joined after
                        // connected, another server's Reconnect, Foreground, or socket-down
                        // NetworkRestored): keep the waiting afterDrop catch-up intact.
                        return@synchronized null
                    }
                    if (!visible) {
                        // Route is hidden and freshnessGate already recorded the new trigger as
                        // pending; release the waiting afterDrop timer and preserve force=true if
                        // it was for the same server.
                        pendingAfterDropServerId = null
                        pendingAfterDropToken += 1L
                        freshnessCatchUpInFlight = false
                        cancelAfterDropServerId = pendingDrop
                        if (pendingDrop == serverId) {
                            freshnessGate.deferInFlightUntilVisible(
                                trigger = RaftFreshnessTrigger.Reconnect,
                                force = true,
                                serverId = serverId,
                            )
                        } else {
                            freshnessGate.onCatchUpCompleted(succeeded = false, visible = false)
                        }
                        return@synchronized null
                    }
                    if (delayedAfterDrop && pendingDrop == serverId) {
                        // Newer afterDrop reconnect for the same server: absorb it into the
                        // waiting batch so only one catch-up fires when the timer completes.
                        val promoted = freshnessGate.onCatchUpCompleted(succeeded = false, visible = true)
                        if (promoted != null) {
                            freshnessCatchUpInFlight = true
                            pendingAfterDropServerId = serverId
                            pendingAfterDropToken += 1L
                            scheduledToken = pendingAfterDropToken
                            scheduleAfterDrop = true
                            return@synchronized promoted to serverId
                        }
                        pendingAfterDropServerId = null
                        pendingAfterDropToken += 1L
                        freshnessCatchUpInFlight = false
                        cancelAfterDropServerId = pendingDrop
                        return@synchronized null
                    }
                    // Immediate event (non-afterDrop Reconnect or NetworkRestored) or server
                    // mismatch: cancel the delayed wait and run immediately.
                    pendingAfterDropServerId = null
                    pendingAfterDropToken += 1L
                    cancelAfterDropServerId = pendingDrop
                    val immediate = trigger ?: freshnessGate.onCatchUpCompleted(succeeded = false, visible = true)
                    if (immediate != null) {
                        freshnessCatchUpInFlight = true
                        return@synchronized immediate to serverId
                    }
                    freshnessCatchUpInFlight = false
                    return@synchronized null
                }
                val trigger = freshnessGate.onEvent(event, serverId, visible = visible) ?: return@synchronized null
                freshnessCatchUpInFlight = true
                if (delayedAfterDrop && trigger == RaftFreshnessTrigger.Reconnect) {
                    pendingAfterDropServerId = serverId
                    pendingAfterDropToken += 1L
                    scheduledToken = pendingAfterDropToken
                    scheduleAfterDrop = true
                }
                trigger to serverId
            }
        if (cancelAfterDropServerId != null) {
            scheduler?.cancel(afterDropSource, cancelAfterDropServerId)
        }
        if (fired != null) {
            if (scheduleAfterDrop) {
                val targetServerId = fired.second
                val token = scheduledToken
                scheduler?.schedule(
                    source = afterDropSource,
                    serverId = targetServerId,
                    onCancelled = { onAfterDropExternallyCancelled(targetServerId, token) },
                ) {
                    val runNow =
                        synchronized(freshnessLock) {
                            if (pendingAfterDropServerId != targetServerId || pendingAfterDropToken != token) {
                                false
                            } else {
                                pendingAfterDropServerId = null
                                val sameServer = freshnessServerId == targetServerId
                                val stillVisible = sameServer && isFreshnessRouteVisibleLocked()
                                if (!stillVisible) {
                                    freshnessCatchUpInFlight = false
                                    if (sameServer) {
                                        freshnessGate.deferInFlightUntilVisible(
                                            trigger = RaftFreshnessTrigger.Reconnect,
                                            force = true,
                                            serverId = targetServerId,
                                        )
                                    } else {
                                        freshnessGate.onCatchUpCompleted(succeeded = false, visible = false)
                                    }
                                }
                                stillVisible
                            }
                        }
                    if (runNow) {
                        startFreshnessCatchUp(RaftFreshnessTrigger.Reconnect, targetServerId)
                    }
                }
            } else {
                startFreshnessCatchUp(fired.first, fired.second)
            }
        }
    }

    private fun startFreshnessCatchUp(
        trigger: RaftFreshnessTrigger,
        serverId: String,
        silentPull: Boolean = false,
        preferSilentActivity: Boolean = false,
    ) {
        val current = _state.value
        val tab = normalizedHomeShellFreshnessTab(current.selectedTab)
        val destination = current.destination
        val callback = synchronized(freshnessLock) { onFreshnessCatchUpTriggered }
        callback(trigger, serverId, tab, destination)
        freshnessCatchUpJob =
            scope.launch {
                var succeeded = false
                try {
                    succeeded = runFreshnessCatchUp(tab, destination, silentPull = silentPull, preferSilentActivity = preferSilentActivity)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    succeeded = false
                } finally {
                    completeFreshnessCatchUp(succeeded)
                }
            }
    }

    private suspend fun runFreshnessCatchUp(
        tab: String,
        destination: String?,
        silentPull: Boolean = false,
        preferSilentActivity: Boolean = false,
    ): Boolean {
        val refreshActivity =
            preferSilentActivity ||
                destination == SharedHomeShellDestinationActivity ||
                (destination == null && tab == "activity")
        return if (refreshActivity) {
            val activityHook =
                if (silentPull) {
                    refreshActivityForSilentPull ?: refreshActivityForFreshness
                } else {
                    refreshActivityForFreshness
                }
            activityHook?.invoke() ?: run {
                dispatchActivity(SharedActivityIntent.Refresh)
                true
            }
        } else {
            val generation =
                synchronized(freshnessLock) {
                    homeCatchUpGeneration += 1L
                    _homeCatchUpInFlight.value = true
                    homeCatchUpGeneration
                }
            try {
                if (silentPull) {
                    val targetServerId = observedHomeServerId ?: freshnessServerId
                    if (!targetServerId.isNullOrBlank()) {
                        val reloaded =
                            runCatchingPreservingCancellation {
                                refreshServerRoleIfGuestOnSilentPull?.invoke(targetServerId)
                            }.getOrNull() == true
                        if (reloaded) {
                            dispatchHome(SharedHomeIntent.SyncSessionServers)
                        }
                    }
                }
                val ok =
                    refreshHomeForFreshness?.invoke() ?: run {
                        dispatchHomeVisibleRefresh()
                        true
                    }
                refreshSavedSummary()
                if (silentPull) {
                    refreshActivitySummary(observedHomeServerId ?: freshnessServerId, "silent_home_pull")
                }
                ok
            } finally {
                synchronized(freshnessLock) {
                    if (homeCatchUpGeneration == generation) {
                        _homeCatchUpInFlight.value = false
                    }
                }
            }
        }
    }

    private fun completeFreshnessCatchUp(succeeded: Boolean) {
        val followUp: Pair<RaftFreshnessTrigger, String>? =
            synchronized(freshnessLock) {
                if (!freshnessCatchUpInFlight) return
                freshnessCatchUpInFlight = false
                val serverId = freshnessServerId
                val nextTrigger =
                    freshnessGate.onCatchUpCompleted(
                        succeeded = succeeded,
                        visible = serverId != null && isFreshnessRouteVisibleLocked(),
                    )
                if (serverId == null && freshnessObserveJob == null) {
                    freshnessGate.reset()
                    null
                } else if (nextTrigger != null && serverId != null) {
                    freshnessCatchUpInFlight = true
                    nextTrigger to serverId
                } else {
                    null
                }
            }
        if (followUp != null) {
            startFreshnessCatchUp(followUp.first, followUp.second)
        }
    }

    suspend fun acceptRealtimeEvent(serverId: String, event: RealtimeEvent) {
        if (event.notesHomeShellRealtimeSync()) {
            synchronized(freshnessLock) {
                if (freshnessServerId == null || freshnessServerId == serverId) {
                    freshnessGate.noteRealtimeSync()
                }
            }
        }
        acceptHome(SharedHomeIntent.ApplyRealtimeEvent(serverId, event))
        val current = _state.value
        if (current.isActivityVisible) {
            acceptActivityRealtime(
                SharedActivityIntent.ApplyRealtimeEvent(
                    event = event,
                    allowLocalPatch = current.home.allowsLocalActivityPatch(event),
                    activeConversationId = current.selectedConversationId?.takeIf { selectedConversationSeen() },
                    activityMuted = current.home.isPastActivityMute(event)
                )
            )
        } else {
            // Off the primary surface too: a list that owns the badge (`inbox_row_position_v1`)
            // counts it; any other drops it there, as before (the store reads primarySurfaceVisible).
            acceptActivityRealtime(
                SharedActivityIntent.ApplyRealtimeSummaryEvent(
                    event = event,
                    activeConversationId = current.selectedConversationId?.takeIf { selectedConversationSeen() },
                    activityMuted = current.home.isPastActivityMute(event),
                    primarySurfaceVisible = event is PerReceiverReadStateChanged || current.primarySurfaceVisible
                )
            )
        }
    }

    suspend fun acceptBackgroundServerUnreadEvent(serverId: String, event: RealtimeEvent) {
        acceptHome(SharedHomeIntent.ApplyBackgroundServerUnreadEvent(serverId, event))
    }

    fun clear() {
        val droppedAfterDrop: String? =
            synchronized(freshnessLock) {
                freshnessObserveJob?.cancel()
                freshnessObserveJob = null
                freshnessCatchUpJob?.cancel()
                freshnessCatchUpJob = null
                val pending = pendingAfterDropServerId
                pendingAfterDropServerId = null
                pendingAfterDropToken += 1L
                freshnessCatchUpInFlight = false
                homeCatchUpGeneration += 1L
                _homeCatchUpInFlight.value = false
                freshnessHostVisible = false
                freshnessServerId = null
                onFreshnessCatchUpTriggered = { _, _, _, _ -> }
                freshnessGate.reset()
                pending
            }
        if (droppedAfterDrop != null) {
            afterDropCatchUpScheduler?.cancel(afterDropSource, droppedAfterDrop)
        }
        jobs.forEach(Job::cancel)
    }

    private fun setSelectedTab(tab: String) {
        val previousTab = _state.value.selectedTab
        _state.value = _state.value.copy(selectedTab = tab)
        if (tab == "activity" && previousTab != "activity") {
            dispatchActivity(SharedActivityIntent.Refresh)
        }
        recheckFreshnessVisibility()
    }

    private fun setSurfaceVisible(visible: Boolean) {
        _state.value = _state.value.copy(primarySurfaceVisible = visible)
        diagnosticsLogger("home_shell_forward_home intent=SetSurfaceVisible:$visible source=surface_visible")
        dispatchHome(SharedHomeIntent.SetSurfaceVisible(visible))
    }

    private fun openDestination(destination: String) {
        val hadSelection = _state.value.selectedConversationId != null
        _state.value =
            _state.value.copy(
                destination = destination,
                selectedConversationId = null
            )
        if (hadSelection) {
            dispatchHome(SharedHomeIntent.ClearSelectedConversation)
        }
        when (destination) {
            SharedHomeShellDestinationActivity -> dispatchActivity(SharedActivityIntent.Refresh)
            SharedHomeShellDestinationSaved -> dispatchSearchSaved(SharedHomeSearchSavedIntent.OpenSaved)
            SharedHomeShellDestinationSearch -> dispatchSearchSaved(SharedHomeSearchSavedIntent.OpenSearch)
        }
        recheckFreshnessVisibility()
    }

    private fun refreshVisibleHomeDestination() {
        when (val destination = _state.value.destination) {
            SharedHomeShellDestinationActivity -> {
                dispatchActivity(SharedActivityIntent.Refresh)
                refreshHiddenServerActivityUnread()
            }
            SharedHomeShellDestinationSaved -> {
                dispatchSearchSaved(SharedHomeSearchSavedIntent.RefreshSaved)
                refreshHiddenServerActivityUnread()
            }
            SharedHomeShellDestinationSearch -> {
                dispatchSearchSaved(SharedHomeSearchSavedIntent.RefreshSearch)
                refreshHiddenServerActivityUnread()
            }
            null ->
                if (_state.value.selectedTab == "activity") {
                    dispatchActivity(SharedActivityIntent.Refresh)
                    refreshHiddenServerActivityUnread()
                } else {
                    dispatchHomeVisibleRefresh()
                    refreshSavedSummary()
                }
            else -> {
                dispatchHomeVisibleRefresh()
                refreshSavedSummary()
            }
        }
    }

    private fun applyRealtimeEvent(serverId: String, event: RealtimeEvent) {
        if (event.notesHomeShellRealtimeSync()) {
            synchronized(freshnessLock) {
                if (freshnessServerId == null || freshnessServerId == serverId) {
                    freshnessGate.noteRealtimeSync()
                }
            }
        }
        dispatchHome(SharedHomeIntent.ApplyRealtimeEvent(serverId, event))
        val current = _state.value
        if (current.isActivityVisible) {
            dispatchActivity(
                SharedActivityIntent.ApplyRealtimeEvent(
                    event = event,
                    allowLocalPatch = current.home.allowsLocalActivityPatch(event),
                    activeConversationId = current.selectedConversationId?.takeIf { selectedConversationSeen() },
                    activityMuted = current.home.isPastActivityMute(event)
                )
            )
        } else {
            dispatchActivity(
                SharedActivityIntent.ApplyRealtimeSummaryEvent(
                    event = event,
                    activeConversationId = current.selectedConversationId?.takeIf { selectedConversationSeen() },
                    activityMuted = current.home.isPastActivityMute(event),
                    primarySurfaceVisible = event is PerReceiverReadStateChanged || current.primarySurfaceVisible
                )
            )
        }
    }

    private fun refreshSavedSummary() {
        dispatchSearchSaved(SharedHomeSearchSavedIntent.RefreshSaved)
    }

    private fun refreshBadgeSummaries(serverId: String?, reason: String) {
        refreshActivitySummary(serverId, reason)
        refreshSavedSummary()
    }

    private fun dispatchHomeIntent(intent: SharedHomeIntent) {
        diagnosticsLogger(
            "home_shell_forward_home intent=${intent.toSharedHomeShellHomeIntentDiagnosticsLabel()} " +
                "source=home_wrapper"
        )
        dispatchHome(intent)
        if (intent == SharedHomeIntent.Refresh) {
            refreshBadgeSummaries(observedHomeServerId, "manual_home_refresh")
        }
    }
}

private fun normalizedHomeShellFreshnessTab(selectedTab: String?): String =
    selectedTab?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "home"

private fun isHomeShellFreshnessRouteEligible(selectedTab: String?, destination: String?): Boolean =
    when (normalizedHomeShellFreshnessTab(selectedTab)) {
        "home" -> destination == null || destination == SharedHomeShellDestinationActivity
        "dms", "activity" -> true
        else -> false
    }

/**
 * Only realtime events that actually mutate Home or Activity state count as a recent sync for the
 * shell's silent-pull debounce gate. High-frequency presence/typing/worker/read-receipt frames must
 * not continuously reset the 10 s silent-pull window on active servers.
 */
private fun RealtimeEvent.notesHomeShellRealtimeSync(): Boolean =
    updatesHomeSnapshot() ||
        this is build.raft.app.model.ActivityChanged ||
        this is build.raft.app.model.ActivityDoneUpdated ||
        this is build.raft.app.model.NotificationPushReceived ||
        this is build.raft.app.model.NotificationRetracted ||
        this is build.raft.app.model.NotificationLevelChanged

private fun SharedHomeShellIntent.shouldLogHomeShellDispatch(): Boolean =
    when (this) {
        SharedHomeShellIntent.Start,
        SharedHomeShellIntent.ForegroundRefresh,
        is SharedHomeShellIntent.SetSurfaceVisible,
        SharedHomeShellIntent.OpenActivity,
        SharedHomeShellIntent.OpenSaved,
        SharedHomeShellIntent.OpenSearch,
        SharedHomeShellIntent.CloseSecondaryDestination,
        is SharedHomeShellIntent.SetSelectedTab,
        is SharedHomeShellIntent.SetSelectedConversation,
        is SharedHomeShellIntent.SelectTopAction,
        is SharedHomeShellIntent.DismissNotification -> true
        is SharedHomeShellIntent.ApplyRealtimeEvent,
        is SharedHomeShellIntent.ApplyBackgroundServerUnreadEvent,
        is SharedHomeShellIntent.Home,
        is SharedHomeShellIntent.Activity,
        is SharedHomeShellIntent.SearchSaved -> false
    }

private fun SharedHomeState.allowsLocalActivityPatch(event: RealtimeEvent): Boolean =
    when (event) {
        is MessageNew -> allowsLocalActivityPatch(event.message)
        else -> true
    }

private fun SharedHomeState.allowsLocalActivityPatch(message: Message): Boolean {
    val conversation = activityConversationOf(message) ?: return false
    if (!conversation.activityMuted) return true
    val muteFromSeq = conversation.muteFromSeq ?: return false
    val messageSeq = message.seq ?: return false
    return messageSeq < muteFromSeq
}

/**
 * The message is known to be past its conversation's Activity mute (web `isMessageInMutedActivityRange`):
 * muted with no start seq, or at or after it. Unknown (no Home list, conversation not listed, no seq
 * to place it) is not muted: [allowsLocalActivityPatch] is then false and the list is re-read.
 */
private fun SharedHomeState.isPastActivityMute(event: RealtimeEvent): Boolean {
    val message = (event as? MessageNew)?.message ?: return false
    val conversation = activityConversationOf(message) ?: return false
    if (!conversation.activityMuted) return false
    val muteFromSeq = conversation.muteFromSeq ?: return true
    val messageSeq = message.seq ?: return false
    return messageSeq >= muteFromSeq
}

private fun SharedHomeState.activityConversationOf(message: Message) =
    (content as? SharedHomeContentState.Content)?.snapshot?.let { snapshot ->
        val sourceChannelId =
            message.conversationContext?.parentChannelId?.value
                ?: message.channelId?.value
                ?: return@let null
        (snapshot.channels.asSequence() + snapshot.directMessages.asSequence())
            .firstOrNull { row ->
                row.channelId?.value == sourceChannelId || row.threadId.value == sourceChannelId
            }
    }

private fun SharedHomeShellIntent.toSharedHomeShellIntentDiagnosticsLabel(): String =
    when (this) {
        SharedHomeShellIntent.Start -> "Start"
        SharedHomeShellIntent.ForegroundRefresh -> "ForegroundRefresh"
        is SharedHomeShellIntent.SetSurfaceVisible -> "SetSurfaceVisible:$visible"
        SharedHomeShellIntent.OpenActivity -> "OpenActivity"
        SharedHomeShellIntent.OpenSaved -> "OpenSaved"
        SharedHomeShellIntent.OpenSearch -> "OpenSearch"
        SharedHomeShellIntent.CloseSecondaryDestination -> "CloseSecondaryDestination"
        is SharedHomeShellIntent.SetSelectedTab -> "SetSelectedTab:$tab"
        is SharedHomeShellIntent.SetSelectedConversation -> "SetSelectedConversation:${conversationId ?: "_"}"
        is SharedHomeShellIntent.SelectTopAction -> "SelectTopAction:$action"
        is SharedHomeShellIntent.DismissNotification -> "DismissNotification:$id"
        is SharedHomeShellIntent.ApplyRealtimeEvent -> "ApplyRealtimeEvent:$serverId"
        is SharedHomeShellIntent.ApplyBackgroundServerUnreadEvent -> "ApplyBackgroundServerUnreadEvent:$serverId"
        is SharedHomeShellIntent.Home -> "Home:${intent.toSharedHomeShellHomeIntentDiagnosticsLabel()}"
        is SharedHomeShellIntent.Activity -> "Activity"
        is SharedHomeShellIntent.SearchSaved -> "SearchSaved"
    }

private fun SharedHomeIntent.toSharedHomeShellHomeIntentDiagnosticsLabel(): String =
    when (this) {
        SharedHomeIntent.Start -> "hydrate:start"
        SharedHomeIntent.Refresh -> "hydrate:refresh"
        SharedHomeIntent.ForegroundRefresh -> "hydrate:foreground"
        SharedHomeIntent.ToggleServerSwitcher -> "patch:server-switcher"
        SharedHomeIntent.DismissServerSwitcher -> "patch:server-switcher-dismiss"
        is SharedHomeIntent.ToggleServerDrawerSection -> "patch:server-drawer-toggle:${serverId.value}"
        is SharedHomeIntent.RetryServerDrawerSection -> "hydrate:server-drawer-retry:${serverId.value}"
        is SharedHomeIntent.SelectConversation -> "patch:select:$threadId"
        SharedHomeIntent.ClearSelectedConversation -> "patch:select:_"
        is SharedHomeIntent.SelectTopAction -> "patch:top-action:$action"
        is SharedHomeIntent.SelectServer -> "hydrate:server:$serverId"
        is SharedHomeIntent.ApplyRealtimeEvent -> "patch:realtime:$serverId"
        is SharedHomeIntent.ApplyBackgroundServerUnreadEvent -> "patch:background-unread:$serverId"
        SharedHomeIntent.RefreshNotifications -> "patch:notifications-refresh"
        is SharedHomeIntent.UpsertNotification -> "patch:notification:${notification.id}"
        is SharedHomeIntent.DismissNotification -> "patch:notification-dismiss:$id"
        is SharedHomeIntent.ChannelCreated -> "ensure:${channel.threadId.value}"
        is SharedHomeIntent.ChannelJoined -> "patch:joined:${channelId.value}"
        is SharedHomeIntent.ChannelMembershipEnded -> "remove:ended:${channelId.value}"
        is SharedHomeIntent.ChannelProfileUpdated -> "patch:channel-profile:${channelId.value}"
        is SharedHomeIntent.SetSurfaceVisible -> "patch:surface-visible:$visible"
        is SharedHomeIntent.TogglePinned -> "patch:pin:$conversationId"
        is SharedHomeIntent.CreateSidebarSection -> "patch:section-create:$name"
        is SharedHomeIntent.BulkMoveSidebarItems -> "patch:section-bulk-move:${entries.size}"
        is SharedHomeIntent.PlaceNewChannelInSidebar -> "patch:place-new-channel:$channelId"
        is SharedHomeIntent.UndoBulkMoveSidebarItems -> "patch:section-bulk-undo:${undo.size}"
        is SharedHomeIntent.RenameSidebarSection -> "patch:section-rename:$sectionId"
        is SharedHomeIntent.DeleteSidebarSection -> "patch:section-delete:$sectionId"
        is SharedHomeIntent.MoveConversationToSection -> "patch:section-move:$conversationId"
        is SharedHomeIntent.SetSidebarSectionSortMode -> "patch:section-sort:$sectionId"
        is SharedHomeIntent.SetPinnedSortMode -> "patch:pinned-sort:$mode"
        is SharedHomeIntent.SetChannelSortMode -> "patch:channel-sort:$mode"
        is SharedHomeIntent.SetJointChannelSortMode -> "patch:joint-channel-sort:$mode"
        is SharedHomeIntent.ReorderSidebar -> "patch:sidebar-order:${channelOrder?.size ?: 0}/${jointChannelOrder?.size ?: 0}/${dmOrder?.size ?: 0}/${pinnedOrder?.size ?: 0}"
        is SharedHomeIntent.ReorderServers -> "patch:server-order:${serverOrder.size}"
        SharedHomeIntent.SyncSessionServers -> "patch:session-servers"
        is SharedHomeIntent.MarkRead -> "patch:read:$conversationId"
        is SharedHomeIntent.MarkUnread -> "patch:unread:$conversationId"
        is SharedHomeIntent.MarkConversationReadAll -> "patch:read-all:$conversationId"
        is SharedHomeIntent.ProjectThreadUnfollow -> "patch:thread-unfollow:$threadChannelId:$phase"
        is SharedHomeIntent.NoteLoungeThreadFollowed -> "patch:lounge-thread-followed:${parentChannelId ?: threadChannelId ?: "_"}"
        is SharedHomeIntent.MarkFollowedThreadRead -> "patch:thread-read:$threadChannelId"
        is SharedHomeIntent.CloseDirectMessage -> "remove:dm:$conversationId"
        is SharedHomeIntent.ReopenClosedConversation -> "patch:reopen:$conversationId"
        is SharedHomeIntent.OwnMessagesSent -> "patch:own-sent:$serverId:${channelIds.size}"
        is SharedHomeIntent.ArchiveChannel -> "remove:archive:$conversationId"
        is SharedHomeIntent.LeaveChannel -> "remove:leave:$conversationId"
        is SharedHomeIntent.SetChannelActivityMuted -> "mute:$conversationId:$muted"
        is SharedHomeIntent.ApplyPerReceiverReadState -> "read_state:${update.serverId.value}:${update.channelId.value}:${update.version}"
        is SharedHomeIntent.ApplyPerReceiverNotificationPrefs -> "notification_prefs:${update.serverId.value}:${update.channelId.value}:${update.version}"
        is SharedHomeIntent.ApplyPerReceiverServerOrder -> "server_order:${update.serverId.value}:${update.version}"
        is SharedHomeIntent.ApplyPerReceiverPinned -> "pinned:${update.serverId.value}:${update.version}"
        is SharedHomeIntent.ApplyReadReceiptPrediction -> "read_prediction:${prediction.channelId.value}:${prediction.revision}"
        is SharedHomeIntent.ApplyReadReceiptFailure -> "read_failure:${request.channelId.value}:${request.revision}"
        is SharedHomeIntent.HydrateDirectMessagePreview -> "hydrate_dm_preview:${channelId.value}"
    }

private fun SharedHomeState.toSharedHomeShellHomeSummary(): String =
    when (val current = content) {
        is SharedHomeContentState.Loading -> "Loading(session=${current.session?.currentServerId ?: "_"})"
        is SharedHomeContentState.Empty -> "Empty(session=${current.session.currentServerId ?: "_"})"
        is SharedHomeContentState.Error -> "Error(${current.code},session=${current.session?.currentServerId ?: "_"})"
        is SharedHomeContentState.Content ->
            "Content(server=${current.snapshot.server.id.value},refreshing=${current.contentRefreshing}," +
                "channels=${current.snapshot.channels.size},dms=${current.snapshot.directMessages.size})"
    } + ":dirty=$homeRealtimeDirty"

private fun SharedHomeState.activeHomeServerId(): String? =
    when (val current = content) {
        is SharedHomeContentState.Content -> current.snapshot.server.id.value
        is SharedHomeContentState.Loading -> current.session?.currentServerId
        is SharedHomeContentState.Empty -> current.session.currentServerId
        is SharedHomeContentState.Error -> current.session?.currentServerId
    }

private fun SharedHomeState.canRefreshHomeBadgeSummaries(): Boolean =
    when (val current = content) {
        is SharedHomeContentState.Content -> !current.contentRefreshing
        is SharedHomeContentState.Empty -> true
        is SharedHomeContentState.Loading,
        is SharedHomeContentState.Error -> false
    }
