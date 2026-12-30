package build.raft.app.shared

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import build.raft.app.AndroidCodexRealtimeCallService
import build.raft.app.core.data.auth.AndroidAuthApiFactory
import build.raft.app.core.data.auth.androidMMKVAuthKeyValueStore
import build.raft.app.core.data.diagnostics.RaftAndroidLocalDiagnostics
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.core.data.diagnostics.RaftMainThreadStallWatchdog
import build.raft.app.core.data.diagnostics.RaftResumeFrameProbe
import build.raft.app.core.data.network.AndroidNetworkPrewarmController
import build.raft.app.data.realtime.SocketIoRealtimeClient
import build.raft.app.data.KeyValueAuthSessionStore
import build.raft.app.data.SharedAuthTokenProvider
import build.raft.app.data.SharedRaftAuthTransport
import build.raft.app.data.ProcessRaftHostNetworkState
import build.raft.app.data.RaftAndroidPushRegistrationBridge
import build.raft.app.data.RaftAuthApiClient
import build.raft.app.data.RaftHostNetworkNotifyContract
import build.raft.app.data.RaftProductEvents
import build.raft.app.data.RaftPushDeliveryAppState
import build.raft.app.data.RaftRatingPrompt
import build.raft.app.data.RaftRealtimeMaxSessions
import build.raft.app.data.updateRaftHostVisibility
import build.raft.app.data.postAndroidAppScopeEvent
import build.raft.app.data.realtime.GeneratedRealtimeContract
import build.raft.app.data.realtime.RealtimeConnectionState
import build.raft.app.data.realtime.RaftRealtimeNotifyContract
import build.raft.app.data.realtime.RealtimeConnectionWitnessToken
import build.raft.app.data.realtime.RealtimeRuntimeCursorIdentity
import build.raft.app.data.realtime.RaftRealtimeAppScopePolicy
import build.raft.app.data.realtime.RaftRealtimeAppScopeRuntime
import build.raft.app.data.realtime.bootstrapRealtime
import build.raft.app.data.realtime.realtimeRuntimeCursorAdvanceDecision
import build.raft.app.model.ConversationKind
import build.raft.app.model.Message
import build.raft.app.model.ServerId
import build.raft.app.network.updateRaftProcessNetworkVisibility
import build.raft.app.push.AndroidFcmReachabilityController
import build.raft.app.push.AndroidPushDeliveryTracker
import build.raft.app.push.androidNetworkSnapshotFrom
import build.raft.app.push.queryActiveAndroidNetworkSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

internal object AndroidAppScopeRealtimeOwner {
    private const val LOG_TAG = "SlockKuiklyRealtime"
    private const val ForegroundReconnectAfterBackgroundMillis = 5L * 60L * 1000L
    private const val RealtimeOwnerReplaceGraceMillis = 1_500L
    /** Multi-session: how long a server that left the desired set keeps its socket for a quick return. */
    private const val MultiSessionUndesiredGraceMillis = 10_000L
    private const val ProcessRealtimeOwnerId = "process-realtime-host-owner"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val connectivityIoDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val connectivityScope = CoroutineScope(SupervisorJob() + connectivityIoDispatcher)

    private var realtimeClient: SocketIoRealtimeClient? = null
    private var realtimeHostContext: AndroidAppScopeRealtimeHostContext? = null
    private var realtimeRuntime: RaftRealtimeAppScopeRuntime? = null
    private var realtimeConnectionWitness: RealtimeConnectionWitnessToken? = null
    private var realtimeConnectJob: Job? = null
    private var multiSessionRegistry: AndroidRealtimeSessionRegistry<MultiSessionRuntime>? = null
    private var multiSessionIdentity: MultiSessionIdentity? = null
    /**
     * Servers the process keeps a realtime session for. Single-session mode holds at most one;
     * multi-session reconcile ([reconcileFromSharedRequest] with multiSession = true) holds the whole
     * desired set. Only reconcile and session-end paths change it; getters never prune.
     */
    private var currentDesiredServerIds: Set<ServerId> = emptySet()
    /** Mode of the last reconcile; multi-session keeps every desired runtime instead of evicting others. */
    private var multiSessionReconcile = false
    /**
     * Multi-session: the first server of the last reconcile (shared sends the front window's server first).
     * In the background with keep-alive only this one may reconnect; the others stay suspended.
     */
    private var multiSessionPrimaryServerId: ServerId? = null
    @Volatile private var appVisibility: AppVisibility = AppVisibility.Background
    @Volatile private var installedApplicationContext: Context? = null
    private var lastHiddenAtMillis: Long? = null
    @Volatile
    private var backgroundKeepAliveEnabled = false
        set(value) {
            if (field == value) return
            field = value
            // Keep-alive changes whether the hidden process needs the network callback.
            syncDefaultNetworkCallback(source = if (value) "keep_alive_enabled" else "keep_alive_disabled")
        }
    @Volatile private var networkCallbackCoordinator: AndroidAsyncNetworkCallbackCoordinator? = null
    private val hiddenNetworkCallbackCounter = AndroidHiddenNetworkCallbackCounter()
    private var processLifecycleInstalled = false
    @Volatile private var hostNetworkOnline: Boolean? = null
    @Volatile private var productAppOpenPending = false

    private val defaultBackgroundGraceScheduler =
        AndroidRealtimeReleaseScheduler { delayMillis, block ->
            val job =
                scope.launch {
                    delay(delayMillis)
                    block()
                }
            AndroidRealtimePendingRelease { job.cancel() }
        }

    @Volatile
    internal var backgroundGraceScheduler: AndroidRealtimeReleaseScheduler = defaultBackgroundGraceScheduler

    private val backgroundGraceController =
        AndroidBackgroundGraceController(
            graceMillis = BackgroundRealtimeGraceMillis,
            scheduler =
                AndroidRealtimeReleaseScheduler { delayMillis, block ->
                    backgroundGraceScheduler.schedule(delayMillis, block)
                },
            onGraceExpired = {
                scope.launch {
                    RaftAppLog.d(
                        LOG_TAG,
                        "app_scope_lifecycle event=background_grace_expired visibility=$appVisibility " +
                            "fgs_active=${RaftBackgroundConnectionService.active} " +
                            "voice_call_fgs_active=${AndroidCodexRealtimeCallService.active}"
                    )
                    syncRealtimeReconnectPolicy()
                }
            },
        )

    private fun isBackgroundForegroundServiceActive(): Boolean =
        RaftBackgroundConnectionService.active || AndroidCodexRealtimeCallService.active

    internal fun resetBackgroundGraceForTests() {
        backgroundGraceController.cancelGrace()
        backgroundGraceScheduler = defaultBackgroundGraceScheduler
    }

    private fun takePendingProductAppOpen() {
        if (!productAppOpenPending) return
        productAppOpenPending = false
        RaftProductEvents.onAppForeground()
    }

    /** An activity received a new launch intent (onNewIntent): what it says about this open. */
    fun onActivityNewIntent(intent: Intent?) {
        RaftProductEvents.onAppOpenSignal(intent.raftAppOpenSignal())
        installedApplicationContext?.let { context ->
            AndroidPushDeliveryTracker.recordOpenedFromIntent(
                context = context,
                intent = intent,
                appState = RaftPushDeliveryAppState.Background,
            )
        }
    }

    private val processVisibilityTracker =
        AndroidProcessVisibilityTracker { foreground, foregroundEpoch ->
            val retired = updateRaftProcessNetworkVisibility(foreground)
            RaftAppLog.d(
                LOG_TAG,
                "app_scope_network_lifecycle foreground=$foreground epoch=$foregroundEpoch " +
                    "retiredRequests=$retired"
            )
            if (foreground) {
                // Product analytics: app_opened (cold / back after the 30-minute session gap) waits
                // for the activity's resume, after onNewIntent delivered a notification tap.
                productAppOpenPending = true
                // Rating prompt: today is an active day (counted once per local day), off main so
                // foreground return never blocks Frame 1 on preference I/O.
                scope.launch(Dispatchers.IO) {
                    RaftRatingPrompt.onAppForeground()
                }
                RaftResumeFrameProbe.onAppShown()
                RaftAndroidWebViewWarmup.onAppShown()
                AndroidDynamicShortcutCoordinator.onAppForegrounded()
                flushHiddenNetworkCallbackSummary()
                installedApplicationContext?.let { context ->
                    onAppShown(context, source = "process_activity_started")
                    AndroidFcmReachabilityController.onAppForegrounded(context)
                    // Back in front: register the default-network callback and read current status
                    // off the main thread on the serialized connectivity IO lane so foreground resume
                    // never blocks Frame 1 on ConnectivityManager Binder IPCs.
                    val coordinator = networkCallbackCoordinator
                    if (coordinator != null) {
                        coordinator.onForeground(source = "app_shown")
                    } else {
                        publishCurrentNetworkStatus(context, source = "app_shown")
                    }
                }
                // Keeps the FCM delivery-status answer fresh for the background tray decision.
                RaftAndroidPushRegistrationBridge.refreshDeliveryStatus(reason = "app_foreground")
                // The OS permission rides the registration (osPermission): a change made in system
                // settings while the app was away re-registers, so the server stops (or resumes)
                // alerting this device (slock docs/contracts/notifications.md §3.1). Off-main so
                // foreground return does not block the first frame on NotificationManager IPC.
                installedApplicationContext?.let { context ->
                    scope.launch(Dispatchers.IO) {
                        RaftNotificationPermissionReporter.report(context)
                    }
                }
            } else {
                takePendingProductAppOpen()
                RaftProductEvents.onAppBackground()
                RaftRatingPrompt.onAppBackground()
                RaftResumeFrameProbe.onAppHidden()
                RaftMainThreadStallWatchdog.onAppHidden()
                RaftAndroidWebViewWarmup.onAppHidden()
                onAppHidden(source = "process_activity_stopped")
                installedApplicationContext?.let { context ->
                    AndroidFcmReachabilityController.onAppBackgrounded(context)
                }
                val coordinator = networkCallbackCoordinator
                if (coordinator != null) {
                    // Off-main on the serialized connectivity IO lane: evaluate the no-Play-services
                    // background connection service first (no-op on Play services devices), then
                    // unregister the network callback if no background connection needs it so the
                    // cached process can be frozen (Hands a8cd6426).
                    coordinator.onBackground(source = "app_hidden")
                } else {
                    installedApplicationContext?.let { context ->
                        connectivityScope.launch {
                            AndroidRealtimeKeepAliveController.onAppBackgrounded(context)
                        }
                    }
                }
            }
        }

    /**
     * Records the host's in-memory visibility bit immediately (so Frame 1 readers of
     * `isRaftHostVisible` see the live state) without firing the `ActionAppLifecycle` event bus
     * broadcast yet; callers pair this with [onHostVisibilityChanged] after Frame 1 draws
     * (#proj-mobile:#269).
     */
    fun markHostVisibilityState(
        visibility: AndroidHostVisibility,
        shellInstanceId: String = "",
    ) {
        updateRaftHostVisibility(
            shellInstanceId = shellInstanceId,
            visible = visibility == AndroidHostVisibility.Visible,
        )
    }

    fun onHostVisibilityChanged(
        visibility: AndroidHostVisibility,
        shellInstanceId: String = "",
        pageName: String = RaftCmpActivity.PAGE_APP_SHELL,
        source: String = "unknown"
    ) {
        val lifecycleForegroundEpoch = processVisibilityTracker.currentForegroundEpoch()
        publishHostVisibility(
            visibility = visibility,
            shellInstanceId = shellInstanceId,
            pageName = pageName,
            lifecycleForegroundEpoch = lifecycleForegroundEpoch
        )
        RaftAppLog.d(
            LOG_TAG,
            "app_scope_host_visibility event=${visibility.wireValue} source=$source " +
                "page=${normalizedAndroidLifecyclePageName(pageName)} epoch=$lifecycleForegroundEpoch"
        )
    }

    fun install(context: Context) {
        val appContext = context.applicationContext
        installedApplicationContext = appContext
        installProcessLifecycle(appContext)
        val createdCoordinator =
            synchronized(this) {
                if (networkCallbackCoordinator != null) return
                var current: ConnectivityManager.NetworkCallback? = null
                val registration =
                    AndroidDefaultNetworkCallbackRegistration(
                        register = {
                            val connectivityManager =
                                appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                                    ?: throw IllegalStateException("connectivity_service_unavailable")
                            val callback = defaultNetworkCallback(appContext)
                            connectivityManager.registerDefaultNetworkCallback(callback)
                            current = callback
                        },
                        unregister = {
                            val callback = current
                            current = null
                            if (callback != null) {
                                val connectivityManager =
                                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                                connectivityManager?.unregisterNetworkCallback(callback)
                            }
                        },
                    )
                AndroidAsyncNetworkCallbackCoordinator(
                    ioScope = connectivityScope,
                    registration = registration,
                    isWanted = {
                        AndroidDefaultNetworkCallbackPolicy.shouldBeRegistered(
                            foreground = appVisibility == AppVisibility.Foreground,
                            backgroundKeepAliveEnabled = backgroundKeepAliveEnabled,
                            backgroundConnectionServiceActive = RaftBackgroundConnectionService.active,
                        )
                    },
                    queryOnline = { appContext.isHostNetworkOnline() },
                    onOnlineStatus = { online, source ->
                        emitHostNetworkStatus(
                            context = appContext,
                            online = online,
                            source = source,
                            force = true,
                        )
                    },
                    onAppBackgrounded = { AndroidRealtimeKeepAliveController.onAppBackgrounded(appContext) },
                    onTransition = ::handleNetworkCallbackTransition,
                ).also { networkCallbackCoordinator = it }
            }
        createdCoordinator.sync(source = "install")
        createdCoordinator.queryStatus(source = "network_callback_initial")
    }

    /** A fresh callback per registration: one the system has seen is never registered twice. */
    private fun defaultNetworkCallback(appContext: Context): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                countNetworkCallback(AndroidNetworkCallbackKind.Available)
                onNetworkAvailable(appContext)
                val capabilities =
                    runCatching {
                        (appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
                            ?.getNetworkCapabilities(network)
                    }.getOrNull()
                AndroidFcmReachabilityController.onNetworkChanged(
                    context = appContext,
                    snapshot = androidNetworkSnapshotFrom(network, capabilities),
                    source = "network_available",
                )
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                countNetworkCallback(AndroidNetworkCallbackKind.Capabilities)
                onNetworkCapabilitiesChanged(appContext, networkCapabilities)
                AndroidFcmReachabilityController.onNetworkChanged(
                    context = appContext,
                    snapshot = androidNetworkSnapshotFrom(network, networkCapabilities),
                    source = "network_capabilities_changed",
                )
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                countNetworkCallback(AndroidNetworkCallbackKind.LinkProperties)
                onNetworkDnsConfigurationMaybeChanged(appContext, linkProperties)
            }

            override fun onLost(network: Network) {
                countNetworkCallback(AndroidNetworkCallbackKind.Lost)
                onNetworkLost(appContext)
                AndroidFcmReachabilityController.onNetworkChanged(
                    context = appContext,
                    snapshot = queryActiveAndroidNetworkSnapshot(appContext),
                    source = "network_lost",
                )
            }
        }

    /**
     * Registers the default-network callback while [AndroidDefaultNetworkCallbackPolicy] wants it (in
     * front, or hidden with a background connection) and unregisters it otherwise, serialized off
     * the main thread.
     */
    internal fun syncDefaultNetworkCallback(source: String) {
        networkCallbackCoordinator?.sync(source = source)
    }

    /**
     * Called whenever [RaftBackgroundConnectionService.active] or [AndroidCodexRealtimeCallService.active]
     * transitions (start requested, promoted, failed, timed out, stopped, destroyed). Keeps the
     * network callback, background grace timer, and realtime socket reconnect policy strictly in
     * sync even when [backgroundKeepAliveEnabled] did not change.
     */
    internal fun onBackgroundServiceStateChanged(source: String = "unknown") {
        backgroundGraceController.onForegroundServiceActiveChanged(isBackgroundForegroundServiceActive())
        syncDefaultNetworkCallback(source = source)
        scope.launch {
            syncRealtimeReconnectPolicy()
            RaftAppLog.d(
                LOG_TAG,
                "app_scope_lifecycle event=background_service_state_changed source=$source " +
                    "visibility=$appVisibility fgs_active=${RaftBackgroundConnectionService.active} " +
                    "voice_call_fgs_active=${AndroidCodexRealtimeCallService.active}"
            )
        }
    }

    private fun handleNetworkCallbackTransition(transition: AndroidNetworkCallbackTransition, source: String) {
        if (transition == AndroidNetworkCallbackTransition.Unregistered) flushHiddenNetworkCallbackSummary()
        when (transition) {
            AndroidNetworkCallbackTransition.Unchanged -> Unit
            AndroidNetworkCallbackTransition.Registered,
            AndroidNetworkCallbackTransition.Unregistered ->
                RaftAppLog.d(
                    LOG_TAG,
                    "app_scope_lifecycle event=network_callback_${transition.name.lowercase()} source=$source " +
                        "visibility=$appVisibility keep_alive=$backgroundKeepAliveEnabled"
                )
            AndroidNetworkCallbackTransition.RegisterFailed,
            AndroidNetworkCallbackTransition.UnregisterFailed ->
                RaftAppLog.w(
                    LOG_TAG,
                    "app_scope_lifecycle event=network_callback_${transition.name.lowercase()} source=$source"
                )
        }
    }

    private fun countNetworkCallback(kind: AndroidNetworkCallbackKind) {
        hiddenNetworkCallbackCounter
            .record(kind, hidden = appVisibility != AppVisibility.Foreground, nowMillis = SystemClock.elapsedRealtime())
            ?.let { RaftAppLog.i(LOG_TAG, it) }
    }

    private fun flushHiddenNetworkCallbackSummary() {
        hiddenNetworkCallbackCounter.flush(SystemClock.elapsedRealtime())?.let { RaftAppLog.i(LOG_TAG, it) }
    }

    private fun installProcessLifecycle(context: Context) {
        val application = context as? Application ?: return
        synchronized(this) {
            if (processLifecycleInstalled) return
            application.registerActivityLifecycleCallbacks(
                object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                        // A fresh launch (not a restore) says how the app is being opened.
                        if (savedInstanceState == null) {
                            RaftProductEvents.onAppOpenSignal(activity.intent.raftAppOpenSignal())
                            val openAppState =
                                if (processVisibilityTracker.currentForegroundEpoch() == 0L) {
                                    RaftPushDeliveryAppState.ColdStart
                                } else {
                                    RaftPushDeliveryAppState.Background
                                }
                            AndroidPushDeliveryTracker.recordOpenedFromIntent(
                                context = activity.applicationContext,
                                intent = activity.intent,
                                appState = openAppState,
                            )
                        }
                    }

                    override fun onActivityStarted(activity: Activity) {
                        processVisibilityTracker.onActivityStarted()
                    }

                    override fun onActivityResumed(activity: Activity) {
                        takePendingProductAppOpen()
                    }

                    override fun onActivityPaused(activity: Activity) = Unit

                    override fun onActivityStopped(activity: Activity) {
                        processVisibilityTracker.onActivityStopped(activity.isChangingConfigurations)
                    }

                    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                    override fun onActivityDestroyed(activity: Activity) = Unit
                }
            )
            processLifecycleInstalled = true
            RaftAppLog.d(LOG_TAG, "app_scope_lifecycle event=process_lifecycle_installed")
        }
    }

    private fun onAppShown(
        context: Context,
        source: String = "unknown"
    ) {
        val shownAtMillis = System.currentTimeMillis()
        val multiSessionEnabled = multiServerRealtimeEnabled()
        val hiddenAtMillis = lastHiddenAtMillis
        lastHiddenAtMillis = null
        backgroundGraceController.onForeground()
        appVisibility = AppVisibility.Foreground
        syncRealtimeReconnectPolicy()
        if (multiSessionEnabled) {
            currentMultiSessionRuntimes().forEach { it.runtime.onAppShown() }
        } else {
            realtimeRuntime?.onAppShown()
        }
        RaftAppLog.d(
            LOG_TAG,
            "app_scope_lifecycle event=shown source=$source joined_rooms=${joinedChannelCount()}"
        )
        AndroidNetworkPrewarmController.prewarmForegroundConnection(
            context = context.applicationContext,
            source = source
        )
        if (shouldForceReconnectAfterLongBackground(hiddenAtMillis, shownAtMillis)) {
            if (multiSessionEnabled) {
                // Every desired session, not only the primary one that may have kept reconnecting.
                val registry = multiSessionRegistry
                longBackgroundReconnectServers(currentDesiredServerIds, hiddenAtMillis, shownAtMillis)
                    .mapNotNull { serverId -> registry?.runtime(serverId) }
                    .forEach { holder -> reconnectMultiSession(holder, "long_background") }
                return
            }
            val runtime = realtimeRuntime
            val ownedSession = runtime?.ownedSession()
            if (runtime != null && ownedSession != null) {
                RaftAppLog.d(
                    LOG_TAG,
                    "foreground_reconnect_request reason=long_background source=$source " +
                        "backgroundMs=${shownAtMillis - (hiddenAtMillis ?: shownAtMillis)} " +
                        "serverId=${ownedSession.serverId.value}"
                )
                val witness = realtimeConnectionWitness ?: return
                reconnectOwnedSession(
                    context = context.applicationContext,
                    serverId = ownedSession.serverId,
                    accessToken = ownedSession.accessToken,
                    state = RealtimeConnectionState.Disconnected,
                    witness = witness,
                )
                return
            }
        }
        healthCheckRealtimeConnection(
            context = context.applicationContext,
            allowBackground = true,
            reason = "app_shown"
        )
    }

    private fun onAppHidden(
        source: String = "unknown"
    ) {
        val multiSessionEnabled = multiServerRealtimeEnabled()
        appVisibility = AppVisibility.Background
        lastHiddenAtMillis = System.currentTimeMillis()
        if (!backgroundKeepAliveEnabled && RaftBackgroundConnectionService.active) {
            // The no-Play-services background connection service is up: it exists to keep this connection
            // alive, so a keep-alive dropped by a transient disconnect (server switch, page release) while
            // visible must not suspend reconnects now that the app is hidden.
            backgroundKeepAliveEnabled = true
            RaftAppLog.d(
                LOG_TAG,
                "background_keep_alive_enabled source=background_connection_service_on_hidden"
            )
        }
        backgroundGraceController.onBackground(foregroundServiceActive = isBackgroundForegroundServiceActive())
        syncRealtimeReconnectPolicy()
        if (multiSessionEnabled) {
            currentMultiSessionRuntimes().forEach { it.runtime.onAppHidden() }
        } else {
            realtimeRuntime?.onAppHidden()
        }
        RaftAppLog.d(
            LOG_TAG,
            "app_scope_lifecycle event=hidden source=$source joined_rooms=${joinedChannelCount()} " +
                "grace_active=${backgroundGraceController.graceActive}"
        )
        AndroidNetworkPrewarmController.cancel(reason = source)
    }

    private fun publishHostVisibility(
        visibility: AndroidHostVisibility,
        shellInstanceId: String,
        pageName: String,
        lifecycleForegroundEpoch: Long
    ) {
        updateRaftHostVisibility(
            shellInstanceId = shellInstanceId,
            visible = visibility == AndroidHostVisibility.Visible
        )
        postAndroidAppScopeEvent(
            eventName = RaftRealtimeNotifyContract.EventName,
            eventData =
                JSONObject()
                    .put(RaftRealtimeNotifyContract.KeyAction, RaftRealtimeNotifyContract.ActionAppLifecycle)
                    .put(RaftRealtimeNotifyContract.KeyLifecycleEvent, visibility.wireValue)
                    .put(RaftRealtimeNotifyContract.KeyForegroundEpoch, lifecycleForegroundEpoch)
                    .put(
                        RaftRealtimeNotifyContract.KeyPageName,
                        normalizedAndroidLifecyclePageName(pageName)
                    )
                    .put(RaftRealtimeNotifyContract.KeyShellInstanceId, shellInstanceId)
        )
    }

    fun enableBackgroundKeepAlive(
        context: Context,
        source: String = "unknown"
    ) {
        backgroundKeepAliveEnabled = true
        val appContext = context.applicationContext
        scope.launch {
            if (!backgroundKeepAliveEnabled) return@launch
            syncRealtimeReconnectPolicy()
            RaftAppLog.d(
                LOG_TAG,
                "background_keep_alive_enabled source=$source visibility=$appVisibility joined_rooms=${joinedChannelCount()}"
            )
            if (realtimeReconnectAllowed()) {
                healthCheckRealtimeConnection(
                    context = appContext,
                    allowBackground = true,
                    reason = "background_keep_alive"
                )
            }
        }
    }

    fun publishCurrentNetworkStatus(
        context: Context,
        source: String = "unknown"
    ) {
        val appContext = context.applicationContext
        connectivityScope.launch {
            emitHostNetworkStatus(
                context = appContext,
                online = appContext.isHostNetworkOnline(),
                source = source,
                force = true
            )
        }
    }

    /** Whether this process holds a realtime session to keep alive (read-only; never prunes state). */
    fun hasRealtimeOwnerSession(): Boolean =
        if (multiServerRealtimeEnabled()) {
            multiSessionRegistry != null && currentDesiredServerIds.isNotEmpty()
        } else {
            realtimeRuntime?.ownedSession() != null
        }

    /**
     * The realtime session registry for the feedback diagnostics summary: per server its owners, release
     * grace, client state, resume cursor and joined room count. No tokens, no witness ids.
     */
    fun realtimeSessionDiagnosticsText(): String {
        val registry = multiSessionRegistry
        val sessions =
            registry?.snapshots().orEmpty().mapNotNull { snapshot ->
                val holder = registry?.runtime(snapshot.serverId) ?: return@mapNotNull null
                AndroidRealtimeSessionDiagnostic(
                    serverId = snapshot.serverId,
                    owners = snapshot.owners,
                    releasePending = snapshot.releasePending,
                    desired = snapshot.serverId in currentDesiredServerIds,
                    clientState = holder.client.state.diagnosticName(),
                    lastSeq = holder.runtime.lastSeq,
                    joinedRoomCount = holder.runtime.joinedChannelCount
                )
            }
        return formatAndroidRealtimeSessionDiagnostics(
            multiSession = multiSessionReconcile,
            visibility = appVisibility.name,
            backgroundKeepAlive = backgroundKeepAliveEnabled,
            primaryServerId = multiSessionPrimaryServerId,
            sessions = sessions,
            parkedResumeSeqs = registry?.parkedResumeSeqs().orEmpty()
        )
    }

    /** The state's name only: a Failed state's message stays out of the summary. */
    private fun RealtimeConnectionState.diagnosticName(): String = this::class.simpleName ?: "Unknown"

    fun disableBackgroundKeepAlive(reason: String = "unknown") {
        if (!backgroundKeepAliveEnabled) return
        backgroundKeepAliveEnabled = false
        scope.launch {
            syncRealtimeReconnectPolicy()
            RaftAppLog.d(
                LOG_TAG,
                "background_keep_alive_disabled reason=$reason visibility=$appVisibility"
            )
        }
    }

    fun connectFromSharedRequest(
        context: Context,
        serverId: ServerId,
        accessToken: String,
        shellInstanceId: String,
        requestedLastSeq: Long,
        forceReconnect: Boolean,
        witness: RealtimeConnectionWitnessToken,
    ) {
        if (serverId.value.isBlank() || accessToken.isBlank()) {
            RaftAppLog.w(
                LOG_TAG,
                "connect_skip reason=blank_request serverId=${serverId.value} has_access_token=${accessToken.isNotBlank()}"
            )
            return
        }
        realtimeConnectionWitness = witness
        RaftAppLog.w(
            LOG_TAG,
            "connect_request source=shared serverId=${serverId.value} shellInstanceId=$shellInstanceId " +
                "lastSeq=$requestedLastSeq forceReconnect=$forceReconnect multiSession=${multiServerRealtimeEnabled()}"
        )
        if (multiServerRealtimeEnabled()) {
            connectMultiSession(
                context = context.applicationContext,
                serverId = serverId,
                accessToken = accessToken,
                shellInstanceId = shellInstanceId,
                requestedLastSeq = requestedLastSeq,
                forceReconnect = forceReconnect,
                witness = witness,
                keepOtherServers = multiSessionReconcile,
            )
            return
        }
        val runtime = bootstrapRealtime(context.applicationContext)
        realtimeConnectJob?.cancel()
        realtimeConnectJob =
            scope.launch {
                try {
                    val result =
                        runtime.connect(
                            serverId = serverId,
                            accessToken = accessToken,
                            requestedLastSeq = requestedLastSeq,
                            forceReconnect = forceReconnect,
                            witness = witness,
                        )
                } finally {
                    realtimeConnectJob = null
                }
            }
    }

    fun reconcileFromSharedRequest(
        context: Context,
        serverIds: Set<String>,
        accessToken: String,
        environmentId: String,
        socketUrl: String,
        forceReconnect: Boolean,
        disconnectReason: String,
        witness: RealtimeConnectionWitnessToken,
        multiSession: Boolean = false,
    ) {
        if (multiSession) {
            reconcileMultiSessionFromSharedRequest(
                context = context,
                serverIds = serverIds,
                accessToken = accessToken,
                environmentId = environmentId,
                socketUrl = socketUrl,
                forceReconnect = forceReconnect,
                disconnectReason = disconnectReason,
                witness = witness,
            )
            return
        }
        multiSessionReconcile = false
        val selection = selectAndroidCurrentRealtimeServer(serverIds)
        if (selection.rejectedMultipleServers) {
            clearMultiSessionState("multiple_current_servers")
            RaftAppLog.w(
                LOG_TAG,
                "process_reconcile result=rejected reason=multiple_current_servers " +
                    "serverCount=${selection.normalizedServerCount}"
            )
            return
        }
        val desiredServerId = selection.serverId
        if (desiredServerId == null) {
            clearForEmptyReconcile(disconnectReason)
            return
        }
        if (!hasValidProcessAuthority(accessToken, environmentId, witness)) {
            RaftAppLog.w(LOG_TAG, "process_reconcile_skip reason=invalid_authority serverCount=1")
            clearForInvalidAuthority()
            return
        }
        val identityUpdate = applyProcessIdentity(accessToken, environmentId, socketUrl, witness)
        val identityChanged = identityUpdate.identityChanged
        val bindingReplaced = identityUpdate.bindingReplaced
        val registry = multiSessionRegistry(context.applicationContext)
        val liveRuntime = registry.runtime(desiredServerId)
        val parkedCursor = if (liveRuntime == null) registry.takeParkedCursor(desiredServerId) else null
        connectMultiSession(
            context = context.applicationContext,
            serverId = desiredServerId,
            accessToken = accessToken,
            shellInstanceId = ProcessRealtimeOwnerId,
            requestedLastSeq = liveRuntime?.runtime?.lastSeq ?: parkedCursor?.lastSeq ?: 0L,
            forceReconnect = forceReconnect || identityChanged,
            witness = witness,
            parkStaleCursors = !identityChanged,
            requestedHorizon = parkedCursor?.horizon,
        )
        RaftAppLog.d(
            LOG_TAG,
            "process_reconcile result=applied serverCount=1 serverId=${desiredServerId.value} " +
                "identityChanged=$identityChanged bindingReplaced=$bindingReplaced " +
                "forceReconnect=$forceReconnect"
        )
    }

    /**
     * Multi-session reconcile: keep one runtime per desired server. Servers that left the set are
     * released after [MultiSessionUndesiredGraceMillis]; their cursor is parked for a later return.
     */
    private fun reconcileMultiSessionFromSharedRequest(
        context: Context,
        serverIds: Set<String>,
        accessToken: String,
        environmentId: String,
        socketUrl: String,
        forceReconnect: Boolean,
        disconnectReason: String,
        witness: RealtimeConnectionWitnessToken,
    ) {
        multiSessionReconcile = true
        val desired = normalizeAndroidDesiredRealtimeServers(serverIds)
        val validAuthority = hasValidProcessAuthority(accessToken, environmentId, witness)
        if (desired.isEmpty() && !multiSessionEmptyDesiredReleasesWithGrace(validAuthority, multiSessionRegistry != null)) {
            clearForEmptyReconcile(disconnectReason)
            return
        }
        if (!validAuthority) {
            RaftAppLog.w(LOG_TAG, "process_reconcile_skip reason=invalid_authority serverCount=${desired.size}")
            clearForInvalidAuthority()
            return
        }
        val identityUpdate = applyProcessIdentity(accessToken, environmentId, socketUrl, witness)
        // Set before the registry creates runtimes, so a new client starts with its own reconnect policy.
        multiSessionPrimaryServerId = desired.firstOrNull()
        val registry = multiSessionRegistry(context.applicationContext)
        // An empty set (no server left to show) releases every server after the same grace as one that
        // left the set, instead of dropping them all at once; signing out still clears at once (above).
        val result =
            registry.reconcileDesired(
                desired = desired,
                ownerId = ProcessRealtimeOwnerId,
                undesiredGraceMillis = MultiSessionUndesiredGraceMillis
            )
        currentDesiredServerIds = result.desiredServerIds
        syncRealtimeReconnectPolicy()
        result.desired.forEach { desiredRuntime ->
            startMultiSessionConnect(
                holder = desiredRuntime.runtime,
                accessToken = accessToken,
                shellInstanceId = ProcessRealtimeOwnerId,
                requestedLastSeq =
                    if (desiredRuntime.created) {
                        desiredRuntime.parkedResumeSeq ?: 0L
                    } else {
                        desiredRuntime.runtime.runtime.lastSeq
                    },
                forceReconnect = forceReconnect || identityUpdate.identityChanged,
                witness = witness,
                requestedHorizon = if (desiredRuntime.created) desiredRuntime.parkedHorizon else null,
            )
        }
        RaftAndroidLocalDiagnostics.recordLog(
            "info",
            LOG_TAG,
            androidMultiSessionReconcileDiagnosticLine(
                result = result,
                primaryServerId = multiSessionPrimaryServerId,
                cap = RaftRealtimeMaxSessions
            )
        )
        RaftAppLog.d(
            LOG_TAG,
            "process_reconcile result=applied mode=multi serverCount=${desired.size} " +
                "identityChanged=${identityUpdate.identityChanged} " +
                "bindingReplaced=${identityUpdate.bindingReplaced} forceReconnect=$forceReconnect"
        )
    }

    private fun clearForEmptyReconcile(disconnectReason: String) {
        backgroundGraceController.cancelGrace()
        multiSessionRegistry?.disconnectAll(disconnectReason)
        multiSessionRegistry = null
        multiSessionIdentity = null
        currentDesiredServerIds = emptySet()
        multiSessionPrimaryServerId = null
        realtimeConnectionWitness = null
        backgroundKeepAliveEnabled = false
        RaftAppLog.d(LOG_TAG, "process_reconcile result=cleared reason=$disconnectReason")
    }

    private fun clearForInvalidAuthority() {
        backgroundGraceController.cancelGrace()
        multiSessionRegistry?.disconnectAll("invalid_process_authority")
        multiSessionRegistry = null
        multiSessionIdentity = null
        currentDesiredServerIds = emptySet()
        multiSessionPrimaryServerId = null
        realtimeConnectionWitness = null
    }

    private fun hasValidProcessAuthority(
        accessToken: String,
        environmentId: String,
        witness: RealtimeConnectionWitnessToken,
    ): Boolean =
        accessToken.isNotBlank() &&
            environmentId.isNotBlank() &&
            witness.scopeLeaseId.isNotBlank() &&
            witness.principalId.isNotBlank() &&
            witness.authGeneration > 0L &&
            witness.connectionFamilyId.isNotBlank()

    private class ProcessIdentityUpdate(val identityChanged: Boolean, val bindingReplaced: Boolean)

    private fun applyProcessIdentity(
        accessToken: String,
        environmentId: String,
        socketUrl: String,
        witness: RealtimeConnectionWitnessToken,
    ): ProcessIdentityUpdate {
        val nextIdentity =
            MultiSessionIdentity(
                socketUrl = socketUrl.trim(),
                environmentId = environmentId.trim().trimEnd('/'),
                principalId = witness.principalId,
                authGeneration = witness.authGeneration,
                connectionFamilyId = witness.connectionFamilyId,
                accessToken = accessToken,
            )
        val previousIdentity = multiSessionIdentity
        val identityChanged = previousIdentity != null && previousIdentity != nextIdentity
        // task #333 / #proj-mobile:#312: binding = the durable env/account identity
        // (socketUrl, environmentId, principalId). Silent token rotation bumps
        // authGeneration, connectionFamilyId (rebuilt by RealtimeAuthorityRegistry.rebuildForAuth),
        // and accessToken on the SAME binding — a credential refresh, not an identity
        // replacement. Only a real binding change may disconnect-all with
        // process_identity_replaced; a credential rotation just reconnects the live
        // runtime with the new token and witness while keeping joined channel rooms.
        val bindingReplaced =
            previousIdentity != null && !previousIdentity.sameBindingAs(nextIdentity)
        if (bindingReplaced) {
            // Also drops every parked resume cursor: they belong to the replaced identity.
            multiSessionRegistry?.disconnectAll("process_identity_replaced")
            multiSessionRegistry = null
        }
        multiSessionIdentity = nextIdentity
        realtimeConnectionWitness = witness
        return ProcessIdentityUpdate(identityChanged = identityChanged, bindingReplaced = bindingReplaced)
    }

    fun advanceResumeCursorFromSharedRequest(
        serverId: ServerId,
        appliedSeq: Long,
        witness: RealtimeConnectionWitnessToken,
    ): Boolean {
        if (appliedSeq <= 0L) return false
        val holder = multiSessionRegistry?.runtime(serverId) ?: return false
        val currentWitness = holder.witness ?: return false
        val decision =
            realtimeRuntimeCursorAdvanceDecision(
                currentIdentity =
                    RealtimeRuntimeCursorIdentity(
                        serverId = serverId.value,
                        scopeLeaseId = currentWitness.scopeLeaseId,
                        principalId = currentWitness.principalId,
                        authGeneration = currentWitness.authGeneration,
                        connectionFamilyId = currentWitness.connectionFamilyId,
                    ),
                requestIdentity =
                    RealtimeRuntimeCursorIdentity(
                        serverId = serverId.value,
                        scopeLeaseId = witness.scopeLeaseId,
                        principalId = witness.principalId,
                        authGeneration = witness.authGeneration,
                        connectionFamilyId = witness.connectionFamilyId,
                    ),
                currentSeq = holder.runtime.lastSeq,
                appliedSeq = appliedSeq,
            )
        if (!decision.shouldAdvance) {
            RaftAppLog.w(
                LOG_TAG,
                "cursor_advance_skip reason=${decision.reason} serverId=${serverId.value} appliedSeq=$appliedSeq"
            )
            return false
        }
        val ownedSession = holder.runtime.ownedSession() ?: return false
        if (ownedSession.serverId != serverId) return false
        val nextSeq = holder.runtime.advanceAppliedSeqForHost(decision.resumeSeq)
        RaftAppLog.d(
            LOG_TAG,
            "cursor_advance result=applied serverId=${serverId.value} requestedSeq=$appliedSeq resumeSeq=$nextSeq"
        )
        return true
    }

    fun onNetworkAvailable(context: Context) {
        RaftAppLog.d(
            LOG_TAG,
            "app_scope_lifecycle event=network_available visibility=$appVisibility keep_alive=$backgroundKeepAliveEnabled"
        )
        val appContext = context.applicationContext
        // A new default network (Wi-Fi <-> cellular, a VPN switched on or off) is announced even
        // when the app was already online: its DNS may resolve the API host again (task #150).
        emitHostNetworkStatus(
            context = appContext,
            online = appContext.isHostNetworkOnline(),
            source = "network_available",
            force = true
        )
        healthCheckRealtimeConnection(
            context = appContext,
            allowBackground = backgroundGraceController.graceActive || isBackgroundForegroundServiceActive(),
            reason = "network_available"
        )
        if (appVisibility == AppVisibility.Foreground) {
            AndroidNetworkPrewarmController.prewarmForegroundConnection(
                context = appContext,
                source = "network_available"
            )
        }
    }

    @Volatile
    private var lastDnsConfiguration: String? = null

    /**
     * Task #150: a DNS change on the same network (Private DNS switched, new DNS servers) can make
     * the API host resolvable again without any onAvailable. Announce it like a new network so the
     * shared reachability gate stops short-circuiting at once. Only DNS-relevant properties count,
     * so routine address/route updates do not re-announce.
     */
    fun onNetworkDnsConfigurationMaybeChanged(context: Context, linkProperties: LinkProperties) {
        val dnsConfiguration = linkProperties.dnsConfigurationSignature()
        val previous = lastDnsConfiguration
        lastDnsConfiguration = dnsConfiguration
        if (previous == null || previous == dnsConfiguration) return
        RaftAppLog.d(LOG_TAG, "app_scope_lifecycle event=network_dns_configuration_changed")
        val appContext = context.applicationContext
        emitHostNetworkStatus(
            context = appContext,
            online = appContext.isHostNetworkOnline(),
            source = "dns_configuration_changed",
            force = true
        )
    }

    /**
     * The callback is registered with registerDefaultNetworkCallback, so [capabilities] always
     * describe the current default network. Use them directly instead of re-reading
     * activeNetwork, which can briefly report the previous or no network during a Wi-Fi/cellular
     * handover and turn a validation hiccup into an Offline signal (Hands, artin 2026-10-22).
     */
    fun onNetworkCapabilitiesChanged(context: Context, capabilities: NetworkCapabilities) {
        val appContext = context.applicationContext
        emitHostNetworkStatus(
            context = appContext,
            online = capabilities.isHostNetworkOnline(),
            source = "network_capabilities_changed"
        )
    }

    fun onNetworkLost(context: Context) {
        RaftAppLog.d(
            LOG_TAG,
            "app_scope_lifecycle event=network_lost visibility=$appVisibility"
        )
        val appContext = context.applicationContext
        // onLost carries no capabilities and names the network that went away. Another network
        // may already be the default by now, so re-read the active network here rather than
        // assuming Offline; if none is up yet, the next onAvailable/onCapabilitiesChanged corrects it.
        emitHostNetworkStatus(
            context = appContext,
            online = appContext.isHostNetworkOnline(),
            source = "network_lost"
        )
    }

    private fun healthCheckRealtimeConnection(
        context: Context,
        allowBackground: Boolean,
        reason: String
    ) {
        if (appVisibility != AppVisibility.Foreground && !allowBackground) {
            RaftAppLog.d(
                LOG_TAG,
                "realtime_health_check_skip reason=app_background trigger=$reason"
            )
            return
        }
        if (multiServerRealtimeEnabled()) {
            // Multi-session in the background (FGS keep-alive): only the primary session may reconnect.
            val runtimes =
                currentMultiSessionRuntimes().filter { holder ->
                    realtimeReconnectAllowedFor(holder.serverId)
                }
            if (runtimes.isEmpty()) {
                RaftAppLog.d(LOG_TAG, "realtime_health_check_skip reason=no_multi_session trigger=$reason")
                return
            }
            runtimes.forEach { holder -> healthCheckMultiSession(holder, reason) }
            return
        }
        val client = realtimeClient
        val runtime = realtimeRuntime
        val ownedSession = runtime?.ownedSession()
        if (client == null || ownedSession == null) {
            RaftAppLog.d(
                LOG_TAG,
                "realtime_health_check_missing_owner_session trigger=$reason"
            )
            return
        }
        val serverId = ownedSession.serverId
        if (client.checkHeartbeatSilence()) {
            RaftAppLog.d(
                LOG_TAG,
                "realtime_health_check_reconnect reason=heartbeat_silent trigger=$reason serverId=${serverId.value}"
            )
            return
        }
        when (val state = client.state) {
            RealtimeConnectionState.Disconnected,
            is RealtimeConnectionState.Failed -> {
                val witness = realtimeConnectionWitness ?: return
                reconnectOwnedSession(context, serverId, ownedSession.accessToken, state, witness)
            }
            RealtimeConnectionState.Connected,
            RealtimeConnectionState.RoomsJoined -> {
                RaftAppLog.d(
                    LOG_TAG,
                    "realtime_health_check_skip reason=already_connected trigger=$reason state=${state::class.simpleName} serverId=${serverId.value}"
                )
            }
            RealtimeConnectionState.Connecting ->
                RaftAppLog.d(
                    LOG_TAG,
                    "realtime_health_check_skip reason=connecting trigger=$reason serverId=${serverId.value}"
                )
        }
    }

    fun disconnectForSessionEnd(
        reason: String,
        serverId: ServerId? = null,
        shellInstanceId: String = "",
        explicitClose: Boolean = false
    ) {
        val cleanReason = reason.takeIf { it.isNotBlank() } ?: "shared_disconnect"
        if (!RaftRealtimeAppScopePolicy.isSessionEndDisconnectReason(cleanReason)) {
            RaftAppLog.w(
                LOG_TAG,
                "disconnect_ignored reason=$cleanReason"
            )
            return
        }
        if (multiServerRealtimeEnabled()) {
            val registry = multiSessionRegistry ?: return
            if (cleanReason in ProcessWideDisconnectReasons) {
                backgroundGraceController.cancelGrace()
                registry.disconnectAll(cleanReason)
                multiSessionRegistry = null
                multiSessionIdentity = null
                currentDesiredServerIds = emptySet()
                multiSessionPrimaryServerId = null
                backgroundKeepAliveEnabled = false
                realtimeConnectionWitness = null
                return
            }
            val targetServerId = serverId ?: return
            if (cleanReason in ServerTerminalDisconnectReasons) {
                // Also drops the server's parked resume cursor.
                registry.disconnectServer(targetServerId, cleanReason)
                currentDesiredServerIds = currentDesiredServerIds - targetServerId
                if (!multiSessionReconcile && currentDesiredServerIds.isEmpty()) {
                    // Single-session: losing the one current server ends the process session. This
                    // used to happen as a side effect of the next currentMultiSessionRuntimes read
                    // (syncRealtimeReconnectPolicy below); it is explicit now that reads are pure.
                    clearMultiSessionState("missing_current_server_reconnect_policy")
                }
            } else {
                registry.release(
                    serverId = targetServerId,
                    shellInstanceId = shellInstanceId,
                    mode =
                        if (explicitClose) {
                            AndroidRealtimeOwnerReleaseMode.ExplicitClose
                        } else {
                            AndroidRealtimeOwnerReleaseMode.ReplaceGrace
                        }
                )
            }
            backgroundKeepAliveEnabled = false
            syncRealtimeReconnectPolicy()
            return
        }
        realtimeConnectJob?.cancel()
        realtimeConnectJob = null
        val disconnected = realtimeRuntime?.disconnectForSessionEnd(cleanReason) ?: run {
            realtimeClient?.disconnect()
            true
        }
        if (!disconnected) return
        if (shouldDisposeRuntimeForSessionEnd(cleanReason)) {
            realtimeClient = null
            realtimeHostContext = null
            realtimeRuntime = null
        }
        realtimeConnectionWitness = null
        backgroundGraceController.cancelGrace()
        backgroundKeepAliveEnabled = false
    }

    fun releaseRealtimeOwner(
        serverId: ServerId,
        shellInstanceId: String,
        explicitClose: Boolean
    ): Boolean {
        if (!multiServerRealtimeEnabled()) return false
        val registry = multiSessionRegistry ?: return false
        return registry.release(
            serverId = serverId,
            shellInstanceId = shellInstanceId,
            mode =
                if (explicitClose) {
                    AndroidRealtimeOwnerReleaseMode.ExplicitClose
                } else {
                    AndroidRealtimeOwnerReleaseMode.ReplaceGrace
                }
        )
    }

    private fun connectMultiSession(
        context: Context,
        serverId: ServerId,
        accessToken: String,
        shellInstanceId: String,
        requestedLastSeq: Long,
        forceReconnect: Boolean,
        witness: RealtimeConnectionWitnessToken,
        keepOtherServers: Boolean = false,
        parkStaleCursors: Boolean = false,
        requestedHorizon: String? = null,
    ) {
        val registry = multiSessionRegistry(context)
        val holder =
            if (keepOtherServers) {
                // Multi-session reconcile owns every server under the process owner id, so the next
                // reconcile that leaves this server out releases it too (a shell id would pin it).
                currentDesiredServerIds = currentDesiredServerIds + serverId
                registry.acquire(serverId = serverId, shellInstanceId = ProcessRealtimeOwnerId)
            } else {
                currentDesiredServerIds = setOf(serverId)
                registry.acquireCurrent(
                    serverId = serverId,
                    shellInstanceId = shellInstanceId,
                    disconnectReason = GeneratedRealtimeContract.DisconnectReason.ServerRemoved,
                    parkStaleCursors = parkStaleCursors,
                )
            }
        startMultiSessionConnect(
            holder = holder,
            accessToken = accessToken,
            shellInstanceId = shellInstanceId,
            requestedLastSeq = requestedLastSeq,
            forceReconnect = forceReconnect,
            witness = witness,
            requestedHorizon = requestedHorizon,
        )
    }

    private fun startMultiSessionConnect(
        holder: MultiSessionRuntime,
        accessToken: String,
        shellInstanceId: String,
        requestedLastSeq: Long,
        forceReconnect: Boolean,
        witness: RealtimeConnectionWitnessToken,
        requestedHorizon: String? = null,
    ) {
        val serverId = holder.serverId
        val requestedIdentity =
            MultiSessionConnectIdentity(
                accessToken = accessToken,
                scopeLeaseId = witness.scopeLeaseId,
                principalId = witness.principalId,
                authGeneration = witness.authGeneration,
                connectionFamilyId = witness.connectionFamilyId,
            )
        val witnessChanged = holder.witness != null && holder.witness != witness
        val effectiveForceReconnect = forceReconnect || witnessChanged
        if (!effectiveForceReconnect && holder.requestedIdentity == requestedIdentity && holder.connectJob?.isActive == true) {
            RaftAppLog.d(LOG_TAG, "multi_session_connect_skip reason=duplicate_in_flight serverId=${serverId.value}")
            return
        }
        holder.requestedIdentity = requestedIdentity
        holder.witness = witness
        holder.connectJob?.cancel()
        holder.connectJob =
            scope.launch {
                try {
                    val result =
                        holder.runtime.connect(
                            serverId = serverId,
                            accessToken = accessToken,
                            requestedLastSeq = requestedLastSeq,
                            forceReconnect = effectiveForceReconnect,
                            witness = witness,
                            horizon = requestedHorizon,
                        )
                    RaftAppLog.d(
                        LOG_TAG,
                        "multi_session_connect_result serverId=${serverId.value} shellInstanceId=$shellInstanceId " +
                            "result=${result::class.simpleName}"
                    )
                } finally {
                    holder.connectJob = null
                }
            }
    }

    private fun multiSessionRegistry(context: Context): AndroidRealtimeSessionRegistry<MultiSessionRuntime> {
        multiSessionRegistry?.let { return it }
        val appContext = context.applicationContext
        return AndroidRealtimeSessionRegistry(
            createRuntime = { serverId ->
                val hostContext =
                    AndroidAppScopeRealtimeHostContext.create(
                        context = appContext,
                        scope = scope,
                        pinnedServerId = serverId
                    )
                hostContext.client.setReconnectAllowed(realtimeReconnectAllowedFor(serverId))
                val runtime = bootstrapRealtime(hostContext)
                syncRuntimeVisibility(runtime, appVisibility)
                MultiSessionRuntime(serverId, hostContext.client, hostContext, runtime)
            },
            disconnectRuntime = { serverId, holder, reason ->
                holder.connectJob?.cancel()
                holder.connectJob = null
                holder.runtime.disconnectForSessionEnd(GeneratedRealtimeContract.DisconnectReason.ServerRemoved)
                holder.runtime.dispose()
                RaftAppLog.d(
                    LOG_TAG,
                    "multi_session_disconnect serverId=${serverId.value} reason=$reason"
                )
            },
            releaseScheduler =
                AndroidRealtimeReleaseScheduler { delayMillis, block ->
                    val job = scope.launch {
                        delay(delayMillis)
                        block()
                    }
                    AndroidRealtimePendingRelease { job.cancel() }
                },
            replaceGraceMillis = RealtimeOwnerReplaceGraceMillis,
            resumeSeqOf = { holder -> holder.runtime.lastSeq },
            resumeHorizonOf = { holder -> holder.runtime.currentHorizon },
        ).also { multiSessionRegistry = it }
    }

    private fun healthCheckMultiSession(holder: MultiSessionRuntime, reason: String) {
        val ownedSession = holder.runtime.ownedSession() ?: return
        if (holder.client.checkHeartbeatSilence()) return
        when (val state = holder.client.state) {
            RealtimeConnectionState.Disconnected,
            is RealtimeConnectionState.Failed -> {
                reconnectMultiSession(holder, "health_check_$reason")
            }
            RealtimeConnectionState.Connected,
            RealtimeConnectionState.RoomsJoined,
            RealtimeConnectionState.Connecting ->
                RaftAppLog.d(
                    LOG_TAG,
                    "multi_session_health_check_skip trigger=$reason state=${state::class.simpleName} " +
                        "serverId=${holder.serverId.value}"
                )
        }
    }

    /**
     * The runtimes of the desired servers. A pure read: pruning happens only in reconcile and
     * session-end paths (a runtime in its release grace window is not desired and not returned).
     */
    private fun currentMultiSessionRuntimes(): List<MultiSessionRuntime> {
        val registry = multiSessionRegistry ?: return emptyList()
        return currentDesiredServerIds.mapNotNull(registry::runtime)
    }

    private fun clearMultiSessionState(reason: String) {
        backgroundGraceController.cancelGrace()
        multiSessionRegistry?.disconnectAll(reason)
        multiSessionRegistry = null
        multiSessionIdentity = null
        currentDesiredServerIds = emptySet()
        multiSessionPrimaryServerId = null
        realtimeConnectionWitness = null
        backgroundKeepAliveEnabled = false
    }

    private fun reconnectMultiSession(holder: MultiSessionRuntime, reason: String) {
        val ownedSession = holder.runtime.ownedSession() ?: return
        val witness = holder.witness ?: return
        holder.connectJob?.cancel()
        holder.connectJob =
            scope.launch {
                try {
                    val result =
                        holder.runtime.connect(
                            serverId = ownedSession.serverId,
                            accessToken = ownedSession.accessToken,
                            requestedLastSeq = holder.runtime.lastSeq,
                            forceReconnect = true,
                            witness = witness,
                        )
                    RaftAppLog.d(
                        LOG_TAG,
                        "multi_session_reconnect_result reason=$reason serverId=${ownedSession.serverId.value} " +
                            "result=${result::class.simpleName}"
                    )
                } finally {
                    holder.connectJob = null
                }
            }
    }

    private fun joinedChannelCount(): Int =
        if (multiServerRealtimeEnabled()) {
            currentMultiSessionRuntimes().sumOf { it.runtime.joinedChannelCount }
        } else {
            realtimeRuntime?.joinedChannelCount ?: 0
        }

    private fun multiServerRealtimeEnabled(): Boolean = true

    private fun bootstrapRealtime(context: Context): RaftRealtimeAppScopeRuntime {
        realtimeRuntime?.let { return it }
        val hostContext = AndroidAppScopeRealtimeHostContext.create(context.applicationContext, scope)
        hostContext.client.setReconnectAllowed(realtimeReconnectAllowed())
        val runtime = bootstrapRealtime(hostContext)
        syncRuntimeVisibility(runtime, appVisibility)
        realtimeClient = hostContext.client
        realtimeHostContext = hostContext
        realtimeRuntime = runtime
        return runtime
    }

    private fun reconnectOwnedSession(
        context: Context,
        serverId: ServerId,
        accessToken: String,
        state: RealtimeConnectionState,
        witness: RealtimeConnectionWitnessToken,
    ) {
        val runtime = bootstrapRealtime(context.applicationContext)
        realtimeConnectJob?.cancel()
        realtimeConnectJob =
            scope.launch {
                try {
                    val result =
                        runtime.connect(
                            serverId = serverId,
                            accessToken = accessToken,
                            requestedLastSeq = runtime.lastSeq,
                            forceReconnect = true,
                            witness = witness,
                        )
                    RaftAppLog.d(
                        LOG_TAG,
                        "foreground_reconnect_result state=${state::class.simpleName} serverId=${serverId.value} result=${result::class.simpleName}"
                    )
                } finally {
                    realtimeConnectJob = null
                }
            }
    }

    private fun emitHostNetworkStatus(
        @Suppress("UNUSED_PARAMETER") context: Context,
        online: Boolean,
        source: String,
        force: Boolean = false
    ) {
        scope.launch {
            if (!force && hostNetworkOnline == online) return@launch
            hostNetworkOnline = online
            // Info level, written straight to local diagnostics: RaftAppLog.d/i are dropped in release
            // builds unless verbose logging is on, and these transitions are what feedback zips need
            // to explain an offline banner.
            RaftAndroidLocalDiagnostics.recordLog(
                "info",
                LOG_TAG,
                "app_scope_lifecycle event=host_network_status online=$online source=$source"
            )
            ProcessRaftHostNetworkState.update(online)
            postAndroidAppScopeEvent(
                eventName = RaftHostNetworkNotifyContract.EventName,
                eventData =
                    JSONObject()
                        .put(
                            RaftHostNetworkNotifyContract.KeyStatus,
                            if (online) {
                                RaftHostNetworkNotifyContract.StatusOnline
                            } else {
                                RaftHostNetworkNotifyContract.StatusOffline
                            }
                        )
                        .put(RaftHostNetworkNotifyContract.KeyOnline, online)
                        .put(RaftHostNetworkNotifyContract.KeySource, source)
            )
        }
    }

    private fun Context.isHostNetworkOnline(): Boolean =
        runCatching {
            val connectivityManager =
                getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return@runCatching false
            val activeNetwork = connectivityManager.activeNetwork ?: return@runCatching false
            val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return@runCatching false
            capabilities.isHostNetworkOnline()
        }.getOrDefault(false)

    private fun NetworkCapabilities.isHostNetworkOnline(): Boolean =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    internal fun shouldPostBackgroundUnreadNotification(
        hasAttachedConsumers: Boolean,
        preferenceEnabled: Boolean,
        isAppInForeground: Boolean,
        remotePushActive: Boolean = false
    ): Boolean =
        AndroidAppScopeRealtimeHostContext.shouldPostBackgroundUnreadNotification(
            hasAttachedConsumers = hasAttachedConsumers,
            preferenceEnabled = preferenceEnabled,
            isAppInForeground = isAppInForeground,
            remotePushActive = remotePushActive
        )

    internal fun backgroundUnreadNotificationConversationKind(message: Message): ConversationKind? =
        AndroidAppScopeRealtimeHostContext.backgroundUnreadNotificationConversationKind(message)

    internal fun shouldForceReconnectAfterLongBackground(
        hiddenAtMillis: Long?,
        shownAtMillis: Long
    ): Boolean {
        val hiddenAt = hiddenAtMillis ?: return false
        if (shownAtMillis <= hiddenAt) return false
        return shownAtMillis - hiddenAt >= ForegroundReconnectAfterBackgroundMillis
    }

    internal fun syncRuntimeVisibility(
        runtime: RaftRealtimeAppScopeRuntime,
        visibility: AppVisibility
    ) {
        when (visibility) {
            AppVisibility.Foreground -> runtime.onAppShown()
            AppVisibility.Background -> runtime.onAppHidden()
        }
    }

    private fun realtimeReconnectAllowed(): Boolean =
        realtimeReconnectAllowed(
            visibility = appVisibility,
            backgroundKeepAliveEnabled = backgroundKeepAliveEnabled,
            backgroundConnectionServiceActive = RaftBackgroundConnectionService.active,
            backgroundGraceActive = backgroundGraceController.graceActive,
            voiceCallServiceActive = AndroidCodexRealtimeCallService.active,
        )

    /**
     * Background realtime reconnect policy (`#wg-mobile-feedback:#381`, mirroring `#6502`
     * [AndroidDefaultNetworkCallbackPolicy]):
     *
     * Without an active foreground service ([backgroundConnectionServiceActive] or
     * [voiceCallServiceActive]), Android freezes cached processes while FCM delivers background
     * notifications on GMS. Keeping sockets open beyond the short [BackgroundRealtimeGraceMillis]
     * switch grace only wastes CPU/battery and risks cached-process kills. Conversely, whenever
     * an FGS IS actively running, keep-alive stays allowed even if [backgroundKeepAliveEnabled]
     * transiently flips false (e.g. direct-install GMS override with the legacy switch off).
     */
    internal fun realtimeReconnectAllowed(
        visibility: AppVisibility,
        @Suppress("UNUSED_PARAMETER") backgroundKeepAliveEnabled: Boolean = false,
        backgroundConnectionServiceActive: Boolean = false,
        backgroundGraceActive: Boolean = false,
        voiceCallServiceActive: Boolean = false,
    ): Boolean =
        visibility == AppVisibility.Foreground ||
            backgroundGraceActive ||
            backgroundConnectionServiceActive ||
            voiceCallServiceActive

    /** Single-session (flag off): every client follows [realtimeReconnectAllowed]. Multi-session: see [multiSessionReconnectAllowed]. */
    private fun realtimeReconnectAllowedFor(serverId: ServerId): Boolean =
        if (multiSessionReconcile) {
            multiSessionReconnectAllowed(
                serverId = serverId,
                primaryServerId = multiSessionPrimaryServerId,
                visibility = appVisibility,
                backgroundKeepAliveEnabled = backgroundKeepAliveEnabled,
                backgroundConnectionServiceActive = RaftBackgroundConnectionService.active,
                backgroundGraceActive = backgroundGraceController.graceActive,
                voiceCallServiceActive = AndroidCodexRealtimeCallService.active,
            )
        } else {
            realtimeReconnectAllowed()
        }

    private fun syncRealtimeReconnectPolicy() {
        val backgroundConnectionServiceActive = RaftBackgroundConnectionService.active
        val voiceCallServiceActive = AndroidCodexRealtimeCallService.active
        val backgroundGraceActive = backgroundGraceController.graceActive
        val reconnectAllowed =
            realtimeReconnectAllowed(
                visibility = appVisibility,
                backgroundKeepAliveEnabled = backgroundKeepAliveEnabled,
                backgroundConnectionServiceActive = backgroundConnectionServiceActive,
                backgroundGraceActive = backgroundGraceActive,
                voiceCallServiceActive = voiceCallServiceActive,
            )
        if (reconnectAllowed) {
            realtimeHostContext?.ensurePushDeliveryStatusRefresh()
        } else {
            realtimeHostContext?.stopPushDeliveryStatusRefresh()
        }
        if (multiSessionReconcile) {
            realtimeClient?.setReconnectAllowed(reconnectAllowed)
            // Every runtime the registry holds, the ones in their release grace too: hidden, they must not
            // reconnect on their own unless they are the primary one with an active FGS, inside the short
            // background grace window, or during an active voice call FGS.
            val runtimes = multiSessionRegistry?.runtimes().orEmpty()
            runtimes.forEach { holder ->
                val holderAllowed =
                    multiSessionReconnectAllowed(
                        serverId = holder.serverId,
                        primaryServerId = multiSessionPrimaryServerId,
                        visibility = appVisibility,
                        backgroundKeepAliveEnabled = backgroundKeepAliveEnabled,
                        backgroundConnectionServiceActive = backgroundConnectionServiceActive,
                        backgroundGraceActive = backgroundGraceActive,
                        voiceCallServiceActive = voiceCallServiceActive,
                    )
                if (holderAllowed) {
                    holder.hostContext.ensurePushDeliveryStatusRefresh()
                } else {
                    holder.hostContext.stopPushDeliveryStatusRefresh()
                }
            }
            applyMultiSessionReconnectPolicy(
                clients = runtimes.map { holder -> holder.serverId to holder.client },
                primaryServerId = multiSessionPrimaryServerId,
                visibility = appVisibility,
                backgroundKeepAliveEnabled = backgroundKeepAliveEnabled,
                backgroundConnectionServiceActive = backgroundConnectionServiceActive,
                backgroundGraceActive = backgroundGraceActive,
                voiceCallServiceActive = voiceCallServiceActive,
            )
            return
        }
        if (reconnectAllowed) {
            currentMultiSessionRuntimes().forEach { it.hostContext.ensurePushDeliveryStatusRefresh() }
        } else {
            currentMultiSessionRuntimes().forEach { it.hostContext.stopPushDeliveryStatusRefresh() }
        }
        applyRealtimeReconnectPolicy(
            clients =
                buildList {
                    realtimeClient?.let(::add)
                    currentMultiSessionRuntimes().forEach { add(it.client) }
                },
            visibility = appVisibility,
            backgroundKeepAliveEnabled = backgroundKeepAliveEnabled,
            backgroundConnectionServiceActive = backgroundConnectionServiceActive,
            backgroundGraceActive = backgroundGraceActive,
            voiceCallServiceActive = voiceCallServiceActive,
        )
    }

    internal fun applyRealtimeReconnectPolicy(
        clients: Iterable<SocketIoRealtimeClient>,
        visibility: AppVisibility,
        backgroundKeepAliveEnabled: Boolean = false,
        backgroundConnectionServiceActive: Boolean = false,
        backgroundGraceActive: Boolean = false,
        voiceCallServiceActive: Boolean = false,
    ) {
        val allowed =
            realtimeReconnectAllowed(
                visibility = visibility,
                backgroundKeepAliveEnabled = backgroundKeepAliveEnabled,
                backgroundConnectionServiceActive = backgroundConnectionServiceActive,
                backgroundGraceActive = backgroundGraceActive,
                voiceCallServiceActive = voiceCallServiceActive,
            )
        clients.forEach { client -> client.setReconnectAllowed(allowed) }
    }

    /**
     * Multi-session background policy: in the foreground (or during the short [BackgroundRealtimeGraceMillis]
     * switch grace, or an active voice call FGS) every session stays allowed; in the background past
     * grace only the primary session stays allowed and ONLY while [backgroundConnectionServiceActive] is true.
     */
    internal fun multiSessionReconnectAllowed(
        serverId: ServerId,
        primaryServerId: ServerId?,
        visibility: AppVisibility,
        @Suppress("UNUSED_PARAMETER") backgroundKeepAliveEnabled: Boolean = false,
        backgroundConnectionServiceActive: Boolean = false,
        backgroundGraceActive: Boolean = false,
        voiceCallServiceActive: Boolean = false,
    ): Boolean =
        visibility == AppVisibility.Foreground ||
            backgroundGraceActive ||
            voiceCallServiceActive ||
            (backgroundConnectionServiceActive && serverId == primaryServerId)

    internal fun applyMultiSessionReconnectPolicy(
        clients: Iterable<Pair<ServerId, SocketIoRealtimeClient>>,
        primaryServerId: ServerId?,
        visibility: AppVisibility,
        backgroundKeepAliveEnabled: Boolean = false,
        backgroundConnectionServiceActive: Boolean = false,
        backgroundGraceActive: Boolean = false,
        voiceCallServiceActive: Boolean = false,
    ) {
        clients.forEach { (serverId, client) ->
            client.setReconnectAllowed(
                multiSessionReconnectAllowed(
                    serverId = serverId,
                    primaryServerId = primaryServerId,
                    visibility = visibility,
                    backgroundKeepAliveEnabled = backgroundKeepAliveEnabled,
                    backgroundConnectionServiceActive = backgroundConnectionServiceActive,
                    backgroundGraceActive = backgroundGraceActive,
                    voiceCallServiceActive = voiceCallServiceActive,
                )
            )
        }
    }

    /** Back after [ForegroundReconnectAfterBackgroundMillis] or more: force-reconnect every desired server. */
    internal fun longBackgroundReconnectServers(
        desiredServerIds: Collection<ServerId>,
        hiddenAtMillis: Long?,
        shownAtMillis: Long
    ): List<ServerId> =
        if (shouldForceReconnectAfterLongBackground(hiddenAtMillis, shownAtMillis)) desiredServerIds.toList() else emptyList()

    /**
     * Multi-session reconcile with no desired server: with a valid authority and live sessions they are released
     * after the undesired grace like any server that left the set; otherwise (signed out, nothing held) clear.
     */
    internal fun multiSessionEmptyDesiredReleasesWithGrace(validAuthority: Boolean, hasRegistry: Boolean): Boolean =
        validAuthority && hasRegistry

    internal fun shouldDisposeRuntimeForSessionEnd(reason: String): Boolean =
        reason == GeneratedRealtimeContract.DisconnectReason.ApiEnvironmentChanged

    internal enum class AppVisibility {
        Foreground,
        Background
    }

    private data class MultiSessionRuntime(
        val serverId: ServerId,
        val client: SocketIoRealtimeClient,
        val hostContext: AndroidAppScopeRealtimeHostContext,
        val runtime: RaftRealtimeAppScopeRuntime,
        var connectJob: Job? = null,
        var witness: RealtimeConnectionWitnessToken? = null,
        var requestedIdentity: MultiSessionConnectIdentity? = null,
    )

    private data class MultiSessionConnectIdentity(
        val accessToken: String,
        val scopeLeaseId: String,
        val principalId: String,
        val authGeneration: Long,
        val connectionFamilyId: String,
    )

    internal data class MultiSessionIdentity(
        val environmentId: String,
        val socketUrl: String,
        val principalId: String,
        val authGeneration: Long,
        val connectionFamilyId: String,
        val accessToken: String,
    ) {
        // task #333 / #proj-mobile:#312: binding = the durable env/account socket identity.
        // authGeneration, connectionFamilyId, and accessToken rotate on every silent token
        // refresh on the SAME binding — they must not be treated as a binding swap.
        fun sameBindingAs(other: MultiSessionIdentity): Boolean =
            environmentId == other.environmentId &&
                socketUrl == other.socketUrl &&
                principalId == other.principalId
    }

    private val ProcessWideDisconnectReasons =
        setOf(
            GeneratedRealtimeContract.DisconnectReason.AuthInvalid,
            GeneratedRealtimeContract.DisconnectReason.Logout,
            GeneratedRealtimeContract.DisconnectReason.ProcessTeardown,
            GeneratedRealtimeContract.DisconnectReason.ApiEnvironmentChanged
        )

    private val ServerTerminalDisconnectReasons =
        setOf(
            GeneratedRealtimeContract.DisconnectReason.ServerDeleted,
            GeneratedRealtimeContract.DisconnectReason.ServerMembershipRemoved,
            GeneratedRealtimeContract.DisconnectReason.ServerRemoved
        )

    private fun Context.sharedRealtimeAuthTokenProvider(
        sessionStore: KeyValueAuthSessionStore
    ): SharedAuthTokenProvider {
        val apiBaseUrl = AndroidAuthApiFactory.currentBaseUrl(this)
        return SharedAuthTokenProvider(
            sessionStore = sessionStore,
            authApi =
                RaftAuthApiClient(
                    SharedRaftAuthTransport(
                        baseUrl = apiBaseUrl,
                        warningLogger = { message -> RaftAppLog.w(LOG_TAG, message) }
                    )
                ),
            clockMillis = { System.currentTimeMillis() },
            logger = { message -> RaftAppLog.auth(LOG_TAG, message) },
            warningLogger = { message -> RaftAppLog.w(LOG_TAG, message) },
            criticalLogger = { message -> RaftAppLog.authCritical(LOG_TAG, message) }
        )
    }
}

internal enum class AndroidHostVisibility(val wireValue: String) {
    Visible("resume"),
    Hidden("pause")
}

internal fun normalizedAndroidLifecyclePageName(pageName: String): String =
    pageName.trim().ifBlank { RaftCmpActivity.PAGE_APP_SHELL }

/** Started-activity accounting is process visibility, not a page/pager lifecycle signal. */
internal class AndroidProcessVisibilityTracker(
    private val onVisibilityChanged: (foreground: Boolean, foregroundEpoch: Long) -> Unit
) {
    private var startedActivityCount = 0
    private var foreground = false
    private var foregroundEpoch = 0L

    @Synchronized
    fun onActivityStarted() {
        startedActivityCount += 1
        if (!foreground) {
            foreground = true
            foregroundEpoch += 1L
            onVisibilityChanged(true, foregroundEpoch)
        }
    }

    @Synchronized
    fun onActivityStopped(changingConfigurations: Boolean) {
        if (startedActivityCount > 0) startedActivityCount -= 1
        if (startedActivityCount == 0 && foreground && !changingConfigurations) {
            foreground = false
            onVisibilityChanged(false, foregroundEpoch)
        }
    }

    @Synchronized
    fun currentForegroundEpoch(): Long = foregroundEpoch
}

/**
 * How long realtime sockets stay connected after leaving foreground without an active foreground
 * service, so quick app switches (e.g. checking 2FA or copying a link) avoid disconnect/reconnect
 * churn (`#wg-mobile-feedback:#381`).
 */
internal const val BackgroundRealtimeGraceMillis: Long = 60_000L

/**
 * Deterministic, generation-fenced controller for the [BackgroundRealtimeGraceMillis] grace window.
 *
 * - Leaving foreground without an active FGS arms a single [graceMillis] timer and marks
 *   [graceActive] true.
 * - Returning to foreground, activating an FGS, or cancelling explicitly cancels the pending timer
 *   and bumps [generation], so any stale timer callback from an earlier background session cannot
 *   prematurely disconnect a later background session.
 */
internal class AndroidBackgroundGraceController(
    private val graceMillis: Long = BackgroundRealtimeGraceMillis,
    private val scheduler: AndroidRealtimeReleaseScheduler,
    private val onGraceExpired: () -> Unit,
) {
    private val lock = Any()
    private var generation = 0L
    private var pendingTimer: AndroidRealtimePendingRelease? = null

    @Volatile
    var graceActive: Boolean = false
        private set

    fun onForeground() {
        cancelGrace()
    }

    fun onBackground(foregroundServiceActive: Boolean) {
        if (foregroundServiceActive) {
            cancelGrace()
            return
        }
        val toCancel: AndroidRealtimePendingRelease?
        val armedGeneration: Long
        synchronized(lock) {
            generation += 1L
            armedGeneration = generation
            graceActive = true
            toCancel = pendingTimer
            pendingTimer = null
        }
        toCancel?.cancel()
        val handle =
            scheduler.schedule(graceMillis) {
                val shouldNotify =
                    synchronized(lock) {
                        if (generation != armedGeneration || !graceActive) {
                            false
                        } else {
                            graceActive = false
                            pendingTimer = null
                            true
                        }
                    }
                if (shouldNotify) {
                    onGraceExpired()
                }
            }
        val cancelNewlyScheduled =
            synchronized(lock) {
                if (generation != armedGeneration || !graceActive) {
                    true
                } else {
                    pendingTimer = handle
                    false
                }
            }
        if (cancelNewlyScheduled) {
            handle.cancel()
        }
    }

    fun onForegroundServiceActiveChanged(active: Boolean) {
        if (active) {
            cancelGrace()
        }
    }

    fun cancelGrace() {
        val toCancel =
            synchronized(lock) {
                generation += 1L
                graceActive = false
                pendingTimer.also { pendingTimer = null }
            }
        toCancel?.cancel()
    }
}

/** DNS servers plus the Private DNS mode and host: what decides whether a name resolves. */
private fun LinkProperties.dnsConfigurationSignature(): String =
    "servers=${dnsServers.joinToString(",") { it.hostAddress.orEmpty() }};" +
        "private=$isPrivateDnsActive:${privateDnsServerName.orEmpty()}"
