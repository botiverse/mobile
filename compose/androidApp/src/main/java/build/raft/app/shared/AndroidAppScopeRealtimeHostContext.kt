package build.raft.app.shared

import android.content.Context
import build.raft.app.R
import build.raft.app.core.data.auth.AndroidAuthApiFactory
import build.raft.app.core.data.auth.AndroidAppScopeMMKV
import build.raft.app.core.data.auth.androidMMKVAuthKeyValueStore
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.data.DataResult
import build.raft.app.data.KeyValueAuthSessionStore
import build.raft.app.data.NOTIFICATION_ENABLED_PREFERENCE_KEY
import build.raft.app.data.PUSH_DELIVERY_STATUS_REFRESH_INTERVAL_MILLIS
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.SharedAuthTokenProvider
import build.raft.app.data.SharedRaftAuthTransport
import build.raft.app.data.RaftAuthApiClient
import build.raft.app.data.RaftAndroidPushRegistrationBridge
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftPushDeliveryAppState
import build.raft.app.data.RaftPushDeliverySuppressReason
import build.raft.app.data.RaftPushDeliveryTransport
import build.raft.app.data.buildSystemUnreadNotificationRequestFromPush
import build.raft.app.data.normalizePushDeliveryCategory
import build.raft.app.data.normalizePushDeliveryId
import build.raft.app.data.postAndroidAppScopeEvent
import build.raft.app.data.pushDeliveryCategoryKindHint
import build.raft.app.data.realtime.RealtimeAuth
import build.raft.app.data.realtime.RealtimeConnectionState
import build.raft.app.data.realtime.RealtimeConnectRequest
import build.raft.app.data.realtime.RealtimeConnectionWitnessToken
import build.raft.app.data.realtime.RealtimeSocketConnectionContext
import build.raft.app.data.realtime.RaftRealtimeAppScopePolicy
import build.raft.app.data.realtime.RaftRealtimeHostContext
import build.raft.app.data.realtime.RaftRealtimeNotifyContract
import build.raft.app.data.realtime.SessionRealtimeRepository
import build.raft.app.data.realtime.SocketIoRealtimeClient
import build.raft.app.data.realtime.raftRealtimeSocketTransport
import build.raft.app.data.realtime.realtimeRawPayloadJson
import build.raft.app.model.ChannelId
import build.raft.app.push.AndroidFcmReachabilityController
import build.raft.app.push.AndroidPushDeliveryTracker
import build.raft.app.push.FcmReachabilityStatus
import build.raft.app.push.RaftPlayServicesAvailability
import build.raft.app.push.androidSocketBackgroundSkipSuppressReason
import build.raft.app.model.ConversationKind
import build.raft.app.model.Message
import build.raft.app.model.NotificationPushReceived
import build.raft.app.model.NotificationRetracted
import build.raft.app.model.NotificationNoticeReceived
import build.raft.app.data.RaftNotificationRetract
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerId
import com.tencent.mmkv.MMKV
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class AndroidAppScopeRealtimeHostContext private constructor(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val sessionStore: RaftAuthSessionStore,
    private val repository: SessionRealtimeRepository,
    val client: SocketIoRealtimeClient
) : RaftRealtimeHostContext {
    // Task #167: same signal iOS posts. Shared consumers (the durable message canary, agent-activity seq) need
    // to know a new socket started before they see its frames.
    // Task #168: frames also carry the epoch of the socket that is current when they are fanned out, so the
    // canary does not depend on the signal reaching it first. 0 = this socket posted no signal.
    @Volatile private var currentPresenceTransportEpoch = 0L

    // The delivery-status answer expires (PUSH_DELIVERY_STATUS_MAX_AGE_MILLIS), so a socket that keeps
    // receiving in the background must keep it fresh: once per connect, then periodically while it is up.
    // Declared before the connected subscription, whose listener uses them.
    private val pushDeliveryStatusRefreshLock = Any()
    private var pushDeliveryStatusRefreshJob: Job? = null

    private val connectedSubscription =
        client.observeConnected { context ->
            postPresenceTransportConnected(context)
            startPushDeliveryStatusRefresh()
        }

    private fun startPushDeliveryStatusRefresh() {
        synchronized(pushDeliveryStatusRefreshLock) {
            pushDeliveryStatusRefreshJob?.cancel()
            pushDeliveryStatusRefreshJob =
                scope.launch {
                    RaftAndroidPushRegistrationBridge.refreshDeliveryStatus(reason = "realtime_connected")
                    while (isActive) {
                        delay(PUSH_DELIVERY_STATUS_REFRESH_INTERVAL_MILLIS)
                        val state = client.state
                        if (state != RealtimeConnectionState.Connected && state != RealtimeConnectionState.RoomsJoined) {
                            break
                        }
                        RaftAndroidPushRegistrationBridge.refreshDeliveryStatus(reason = "realtime_periodic")
                    }
                }
        }
    }

    private val roomsJoinedSubscription =
        client.observeRoomsJoined { context -> postRealtimeRoomsJoined(context) }

    private val channelJoinAckSubscription =
        client.observeChannelJoinAck { context, channelId, joined -> postRealtimeChannelJoinAck(context, channelId, joined) }

    private fun postPresenceTransportConnected(context: RealtimeSocketConnectionContext) {
        currentPresenceTransportEpoch = 0L
        val witness = context.witness
        if (witness.scopeLeaseId.isBlank()) return
        val epoch = presenceTransportEpochs.incrementAndGet()
        currentPresenceTransportEpoch = epoch
        log("presence_transport_connected serverId=${context.serverId.value} presenceEpoch=$epoch")
        postAndroidAppScopeEvent(
            eventName = RaftRealtimeNotifyContract.EventName,
            eventData =
                JSONObject()
                    .put(RaftRealtimeNotifyContract.KeyAction, RaftRealtimeNotifyContract.ActionPresenceTransportConnected)
                    .put(RaftRealtimeNotifyContract.KeyServerId, context.serverId.value)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityScopeLeaseId, witness.scopeLeaseId)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityPrincipalId, witness.principalId)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityAuthGeneration, witness.authGeneration)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityConnectionFamilyId, witness.connectionFamilyId)
                    .put(RaftRealtimeNotifyContract.KeyPresenceTransportEpoch, epoch)
        )
    }

    /** Task #168: same epoch as this socket's connected signal and frames; none if that signal was skipped. */
    private fun postRealtimeRoomsJoined(context: RealtimeSocketConnectionContext) {
        val epoch = currentPresenceTransportEpoch.takeIf { it > 0L } ?: return
        val witness = context.witness
        log("realtime_rooms_joined serverId=${context.serverId.value} presenceEpoch=$epoch")
        postAndroidAppScopeEvent(
            eventName = RaftRealtimeNotifyContract.EventName,
            eventData =
                JSONObject()
                    .put(RaftRealtimeNotifyContract.KeyAction, RaftRealtimeNotifyContract.ActionRealtimeRoomsJoined)
                    .put(RaftRealtimeNotifyContract.KeyServerId, context.serverId.value)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityScopeLeaseId, witness.scopeLeaseId)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityPrincipalId, witness.principalId)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityAuthGeneration, witness.authGeneration)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityConnectionFamilyId, witness.connectionFamilyId)
                    .put(RaftRealtimeNotifyContract.KeyPresenceTransportEpoch, epoch)
        )
    }

    /**
     * Task #14c: the server's answer to a `join:channel` of this socket (`channel:joined` / `channel:join_denied`),
     * with the same epoch as this socket's connected signal and frames; none if that signal was skipped.
     */
    private fun postRealtimeChannelJoinAck(context: RealtimeSocketConnectionContext, channelId: String, joined: Boolean) {
        val epoch = currentPresenceTransportEpoch.takeIf { it > 0L } ?: return
        val witness = context.witness
        log("realtime_channel_join_ack serverId=${context.serverId.value} channelId=$channelId joined=$joined presenceEpoch=$epoch")
        postAndroidAppScopeEvent(
            eventName = RaftRealtimeNotifyContract.EventName,
            eventData =
                JSONObject()
                    .put(
                        RaftRealtimeNotifyContract.KeyAction,
                        if (joined) {
                            RaftRealtimeNotifyContract.ActionRealtimeChannelJoined
                        } else {
                            RaftRealtimeNotifyContract.ActionRealtimeChannelJoinDenied
                        },
                    )
                    .put(RaftRealtimeNotifyContract.KeyServerId, context.serverId.value)
                    .put(RaftRealtimeNotifyContract.KeyChannelId, channelId)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityScopeLeaseId, witness.scopeLeaseId)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityPrincipalId, witness.principalId)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityAuthGeneration, witness.authGeneration)
                    .put(RaftRealtimeNotifyContract.KeyAuthorityConnectionFamilyId, witness.connectionFamilyId)
                    .put(RaftRealtimeNotifyContract.KeyPresenceTransportEpoch, epoch)
        )
    }

    override val state: RealtimeConnectionState
        get() = client.state

    override val currentHorizon: String?
        get() = client.currentCursor().horizon

    override suspend fun connect(
        serverId: ServerId,
        accessToken: String,
        lastSeq: Long,
        witness: RealtimeConnectionWitnessToken,
    ): DataResult<Unit> = connect(serverId, accessToken, lastSeq, witness, horizon = null)

    override suspend fun connect(
        serverId: ServerId,
        accessToken: String,
        lastSeq: Long,
        witness: RealtimeConnectionWitnessToken,
        horizon: String?,
    ): DataResult<Unit> {
        client.connect(
            RealtimeConnectRequest(
                auth =
                    RealtimeAuth(
                        token = accessToken,
                        serverId = serverId
                    ),
                lastSeq = lastSeq,
                witness = witness,
                horizon = horizon,
            )
        )
        return DataResult.Content(Unit)
    }

    internal fun stopPushDeliveryStatusRefresh() {
        synchronized(pushDeliveryStatusRefreshLock) {
            pushDeliveryStatusRefreshJob?.cancel()
            pushDeliveryStatusRefreshJob = null
        }
    }

    internal fun ensurePushDeliveryStatusRefresh() {
        val state = client.state
        if (state != RealtimeConnectionState.Connected && state != RealtimeConnectionState.RoomsJoined) {
            return
        }
        synchronized(pushDeliveryStatusRefreshLock) {
            if (pushDeliveryStatusRefreshJob?.isActive == true) return
            startPushDeliveryStatusRefresh()
        }
    }

    override fun disconnect() {
        stopPushDeliveryStatusRefresh()
        repository.disconnect()
    }

    override fun emitRoomCommand(eventName: String, payload: String, force: Boolean) {
        client.emitRoomCommand(eventName = eventName, payload = payload, force = force)
    }

    override fun emitAgentActivitySubscription(eventName: String, agentIds: List<String>) {
        client.emitAgentActivitySubscription(eventName, agentIds)
    }

    override fun emitHeartbeatScopes(channelIds: List<String>) {
        client.emitHeartbeatScopes(channelIds)
    }

    override fun observeEvents(listener: (RealtimeEvent) -> Unit): RealtimeSubscription =
        repository.observeEvents(listener)

    override fun observeRawEvents(
        listener: (
            context: RealtimeSocketConnectionContext,
            eventName: String,
            rawPayload: String,
            transportEpoch: Long?,
        ) -> Unit
    ): RealtimeSubscription =
        client.observeRawEvents { context, eventName, rawPayload ->
            // Task #168: bind the epoch here, on the socket thread inside the transport fence, where the
            // connected listener of this socket has already run and no later socket's can have. Read later on
            // main, an old socket's frame could pick up a newer epoch and be appended as current.
            listener(
                context,
                eventName,
                rawPayload.toRealtimeRawPayloadString(),
                currentPresenceTransportEpoch.takeIf { it > 0L },
            )
        }

    override fun log(message: String) {
        RaftAppLog.d(LOG_TAG, message)
    }

    override fun fanOutRawRealtimeEvent(
        serverId: ServerId,
        witness: RealtimeConnectionWitnessToken,
        eventName: String,
        rawPayload: String,
        transportEpoch: Long?,
    ) {
        // task #354: raw server events (potentially multi-MiB) go to the
        // dedicated ingest topic consumed only by the canonical AppShell
        // store owner, so a large payload is decoded once instead of once
        // per open page. Lifecycle/action signals keep the broadcast topic.
        // The epoch was bound when the socket thread received the frame (observeRawEvents), not read now.
        postAndroidAppScopeEvent(
            eventName = RaftRealtimeNotifyContract.RawIngestEventName,
            eventData =
                realtimeNotifyPayload(serverId, witness, eventName, rawPayload)
                    .also { payload ->
                        transportEpoch
                            ?.takeIf { it > 0L }
                            ?.let { payload.put(RaftRealtimeNotifyContract.KeyPresenceTransportEpoch, it) }
                    }
        )
    }

    override fun emitPresenceActivity(active: Boolean) {
        client.emitPresenceActivity(active)
    }

    /** Another device read the conversation: close what this tray shows of it (contract §5). */
    override fun onNotificationRetracted(event: NotificationRetracted) {
        // Dispatched onto the shared serialized notification queue off the main thread so
        // groupingLock contention and NotificationManager Binder IPCs never stall the UI thread,
        // while keeping strict FIFO order with fallback notification posts.
        notificationQueue.enqueue {
            retractNotification(appContext, event)
        }
    }

    /**
     * A reminder, account notice or test (contract §4.1, no message) on a device FCM does not reach:
     * the same gates as a message (switch, foreground, FCM delivering), posted under its `groupKey`;
     * a tap opens the app (Activity).
     */
    override suspend fun maybePostBackgroundNotificationNotice(event: NotificationNoticeReceived, isAppInForeground: Boolean) {
        notificationQueue.enqueueAndAwait {
            postBackgroundNotificationNotice(
                appContext = appContext,
                sessionStore = sessionStore,
                event = event,
                isAppInForeground = isAppInForeground,
            )
        }
    }

    override suspend fun maybePostBackgroundUnreadNotification(
        serverId: ServerId,
        event: NotificationPushReceived,
        isAppInForeground: Boolean
    ) {
        notificationQueue.enqueueAndAwait {
            maybePostBackgroundUnreadNotification(
                appContext = appContext,
                sessionStore = sessionStore,
                serverId = serverId,
                event = event,
                isAppInForeground = isAppInForeground
            )
        }
    }

    override fun dispatchRealtime(block: suspend () -> Unit) {
        scope.launch {
            block()
        }
    }

    companion object {
        private const val LOG_TAG = "SlockKuiklyRealtime"
        // The realtime socket's own lines (realtime_kmp ..., auth_refresh_failed).
        private const val REALTIME_SOCKET_LOG_TAG = "SlockRealtime"

        // Process-wide: a rebuilt host context must not restart at 1 and reuse an epoch a durable window
        // already committed under (that would read as the same connection).
        private val presenceTransportEpochs = AtomicLong(0L)

        // Single-lane FIFO queue on AndroidUnreadNotificationPoster's background executor so realtime
        // retracts and fallback notification posts never run on Main.immediate and stay strictly ordered.
        private val notificationQueue: AndroidRealtimeNotificationQueue by lazy {
            AndroidRealtimeNotificationQueue(
                scope = CoroutineScope(SupervisorJob() + AndroidUnreadNotificationPoster.backgroundDispatcher),
                onError = { error ->
                    RaftAppLog.w(
                        LOG_TAG,
                        "realtime_notification_queue_failed errorType=${error::class.simpleName ?: "unknown"}"
                    )
                },
            )
        }

        fun create(
            context: Context,
            scope: CoroutineScope,
            pinnedServerId: ServerId? = null
        ): AndroidAppScopeRealtimeHostContext {
            val appContext = context.applicationContext
            // The socket refresh path prepares and replays refresh attempts through this store, so
            // its attempt diagnostics (reuse, age) must reach the logs like the shared store's do.
            val sessionStore =
                KeyValueAuthSessionStore(
                    store = androidMMKVAuthKeyValueStore(appContext),
                    diagnosticsLogger = { message -> RaftAppLog.w(LOG_TAG, "shared_auth_session $message") },
                    criticalDiagnosticsLogger = { message ->
                        RaftAppLog.authCritical(LOG_TAG, "shared_auth_session $message")
                    }
                )
            val apiBaseUrl = AndroidAuthApiFactory.currentBaseUrl(appContext)
            val socketUrl = AndroidAuthApiFactory.currentSocketBaseUrl(appContext)
            // Realtime runs on the common Kotlin Socket.IO client (:realtime-socket, OkHttp engine;
            // docs/realtime-kmp-socket-client.md). Its connection lifecycle lines are always kept.
            val transport =
                raftRealtimeSocketTransport(socketUrl, clientKind = "mobile") { message, verbose ->
                    if (verbose) RaftAppLog.d(REALTIME_SOCKET_LOG_TAG, message) else RaftAppLog.w(REALTIME_SOCKET_LOG_TAG, message)
                }
            val client =
                SocketIoRealtimeClient(
                    transport = transport,
                    logger = { message ->
                        RaftAppLog.d(LOG_TAG, message)
                    },
                    warningLogger = { message -> RaftAppLog.w(REALTIME_SOCKET_LOG_TAG, message) },
                )
            val repository =
                SessionRealtimeRepository(
                    store = sessionStore,
                    client = client,
                    pinnedServerId = pinnedServerId,
                    tokenProvider =
                        SharedAuthTokenProvider(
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
                )
            return AndroidAppScopeRealtimeHostContext(
                appContext = appContext,
                scope = scope,
                sessionStore = sessionStore,
                repository = repository,
                client = client
            )
        }

        fun shouldPostBackgroundUnreadNotification(
            hasAttachedConsumers: Boolean,
            preferenceEnabled: Boolean,
            isAppInForeground: Boolean,
            remotePushActive: Boolean = false
        ): Boolean =
            RaftRealtimeAppScopePolicy.shouldPostBackgroundUnreadNotification(
                hasAttachedConsumers = hasAttachedConsumers,
                preferenceEnabled = preferenceEnabled,
                isAppInForeground = isAppInForeground,
                remotePushActive = remotePushActive
            )

        fun backgroundUnreadNotificationConversationKind(message: Message): ConversationKind? =
            RaftRealtimeAppScopePolicy.backgroundUnreadNotificationConversationKind(message)

        private fun realtimeNotifyPayload(
            serverId: ServerId,
            witness: RealtimeConnectionWitnessToken,
            eventName: String,
            rawPayload: Any?,
        ): JSONObject =
            JSONObject()
                .put(RaftRealtimeNotifyContract.KeyServerId, serverId.value)
                .put(RaftRealtimeNotifyContract.KeyAuthorityScopeLeaseId, witness.scopeLeaseId)
                .put(RaftRealtimeNotifyContract.KeyAuthorityPrincipalId, witness.principalId)
                .put(RaftRealtimeNotifyContract.KeyAuthorityAuthGeneration, witness.authGeneration)
                .put(RaftRealtimeNotifyContract.KeyAuthorityConnectionFamilyId, witness.connectionFamilyId)
                .put(RaftRealtimeNotifyContract.KeyEventName, eventName)
                .put(RaftRealtimeNotifyContract.KeyRawPayload, rawPayload.toRealtimeRawPayloadString())

        private fun Any?.toRealtimeRawPayloadString(): String = realtimeRawPayloadJson(this)

        private fun retractNotification(appContext: Context, event: NotificationRetracted) {
            val closed =
                AndroidUnreadNotificationPoster.retract(
                    appContext,
                    RaftNotificationRetract(
                        serverId = event.serverId.value,
                        groupKey = event.groupKey,
                        conversationId = event.conversationId,
                        throughSeq = event.throughSeq
                    )
                )
            RaftAppLog.i(LOG_TAG, "notification_retract source=socket serverId=${event.serverId.value} closed=$closed")
        }

        private suspend fun postBackgroundNotificationNotice(
            appContext: Context,
            sessionStore: RaftAuthSessionStore,
            event: NotificationNoticeReceived,
            isAppInForeground: Boolean
        ) {
            val deliveryId = normalizePushDeliveryId(event.deliveryId)
            val appState =
                if (isAppInForeground) RaftPushDeliveryAppState.Foreground else RaftPushDeliveryAppState.Background
            val accountId =
                if (deliveryId != null) runCatching { sessionStore.readSession()?.user?.id }.getOrNull() else null
            if (deliveryId != null) {
                AndroidPushDeliveryTracker.recordReceived(
                    context = appContext,
                    deliveryId = deliveryId,
                    serverId = event.serverId.value,
                    transport = RaftPushDeliveryTransport.MobileSocket,
                    appState = appState,
                    category = normalizePushDeliveryCategory(category = event.category),
                    accountId = accountId,
                )
            }
            if (event.phoneAlert == false) {
                if (deliveryId != null) {
                    AndroidPushDeliveryTracker.recordPresented(
                        context = appContext,
                        deliveryId = deliveryId,
                        serverId = event.serverId.value,
                        transport = RaftPushDeliveryTransport.MobileSocket,
                        appState = appState,
                        presented = false,
                        suppressReason = RaftPushDeliverySuppressReason.PhoneAlertFalse,
                        accountId = accountId,
                    )
                }
                RaftAppLog.w(
                    LOG_TAG,
                    "background_notice_skip reason=phone_alert_false serverId=${event.serverId.value} category=${event.category}"
                )
                return
            }
            val preferenceEnabled = isUnreadNotificationPreferenceEnabled(appContext)
            val remotePushActive =
                isRemotePushActive(
                    appContext,
                    sessionStore,
                    NotificationPushReceived(
                        serverId = event.serverId,
                        kind = build.raft.app.model.ConversationKind.Channel,
                        messageId = build.raft.app.model.MessageId(event.notificationId ?: event.groupKey),
                        title = event.title,
                        body = event.body,
                        tag = event.groupKey
                    )
                )
            if (!shouldPostBackgroundUnreadNotification(false, preferenceEnabled, isAppInForeground, remotePushActive)) {
                if (deliveryId != null) {
                    AndroidPushDeliveryTracker.recordPresented(
                        context = appContext,
                        deliveryId = deliveryId,
                        serverId = event.serverId.value,
                        transport = RaftPushDeliveryTransport.MobileSocket,
                        appState = appState,
                        presented = false,
                        suppressReason =
                            androidSocketBackgroundSkipSuppressReason(
                                preferenceEnabled = preferenceEnabled,
                                isAppInForeground = isAppInForeground,
                                remotePushActive = remotePushActive,
                                phoneAlert = event.phoneAlert,
                            ),
                        accountId = accountId,
                    )
                }
                RaftAppLog.w(
                    LOG_TAG,
                    "background_notice_skip reason=${backgroundUnreadNotificationSkipReason(false, preferenceEnabled, isAppInForeground, remotePushActive)} " +
                        "serverId=${event.serverId.value} category=${event.category}"
                )
                return
            }
            val request =
                org.json.JSONObject()
                    .put("serverId", event.serverId.value)
                    .put("groupKey", event.groupKey)
                    .put("category", event.category)
                    .put("title", event.title.ifBlank { appContext.getString(R.string.app_name) })
                    .put("body", event.body)
                    .put("notificationKey", event.notificationId ?: event.groupKey)
                    .put("messageId", event.notificationId ?: event.groupKey)
                    .put("silent", event.silent == true)
                    .put("route", event.routeJson.orEmpty())
                    .put("subtitle", event.subtitle.orEmpty())
                    .put("deliveryId", event.deliveryId.orEmpty())
                    .apply {
                        if (!event.deliveryId.isNullOrBlank()) {
                            put("deliveryTransport", RaftPushDeliveryTransport.MobileSocket.wire)
                            put("deliveryOccurredAtMs", System.currentTimeMillis())
                        }
                    }
                    .let { with(AndroidUnreadNotificationPoster) { it.putRaftNotificationLocalization(event.localization) } }
            val result = AndroidUnreadNotificationPoster.postUnreadNotification(appContext, request)
            if (deliveryId != null) {
                AndroidPushDeliveryTracker.recordPosterOutcome(
                    context = appContext,
                    deliveryId = deliveryId,
                    serverId = event.serverId.value,
                    transport = RaftPushDeliveryTransport.MobileSocket,
                    appState = appState,
                    result = result,
                    accountId = accountId,
                )
            }
            RaftAppLog.w(
                LOG_TAG,
                "background_notice_result code=${result["code"]} status=${result["status"]} serverId=${event.serverId.value} category=${event.category}"
            )
        }

        private suspend fun maybePostBackgroundUnreadNotification(
            appContext: Context,
            sessionStore: RaftAuthSessionStore,
            serverId: ServerId,
            event: NotificationPushReceived,
            isAppInForeground: Boolean
        ) {
            // While foregrounded, SettingsHomePage owns mobile_socket received/presented/opened
            // reporting for message notifications via the in-app banner path (avoid double reporting).
            val deliveryId = if (!isAppInForeground) normalizePushDeliveryId(event.deliveryId) else null
            val accountId =
                if (deliveryId != null) runCatching { sessionStore.readSession()?.user?.id }.getOrNull() else null
            if (deliveryId != null) {
                AndroidPushDeliveryTracker.recordReceived(
                    context = appContext,
                    deliveryId = deliveryId,
                    serverId = event.serverId.value,
                    transport = RaftPushDeliveryTransport.MobileSocket,
                    appState = RaftPushDeliveryAppState.Background,
                    category =
                        normalizePushDeliveryCategory(
                            category = event.category,
                            kind = event.kind.pushDeliveryCategoryKindHint(),
                            mentioned = event.mentioned == true,
                        ),
                    accountId = accountId,
                )
            }
            if (event.phoneAlert == false) {
                if (deliveryId != null) {
                    AndroidPushDeliveryTracker.recordPresented(
                        context = appContext,
                        deliveryId = deliveryId,
                        serverId = event.serverId.value,
                        transport = RaftPushDeliveryTransport.MobileSocket,
                        appState = RaftPushDeliveryAppState.Background,
                        presented = false,
                        suppressReason = RaftPushDeliverySuppressReason.PhoneAlertFalse,
                        accountId = accountId,
                    )
                }
                RaftAppLog.w(
                    LOG_TAG,
                    "background_unread_notification_skip reason=phone_alert_false serverId=${serverId.value} messageId=${event.messageId.value}"
                )
                return
            }
            val preferenceEnabled = isUnreadNotificationPreferenceEnabled(appContext)
            val hasAttachedConsumers = false
            // notification:push reaches every server's events over this one socket: decide by the
            // event's server, not the socket's selected [serverId].
            val remotePushActive = isRemotePushActive(appContext, sessionStore, event)
            RaftAppLog.w(
                LOG_TAG,
                "background_unread_notification_candidate serverId=${serverId.value} messageId=${event.messageId.value} preference_enabled=$preferenceEnabled foreground=$isAppInForeground eventServerId=${event.serverId.value} remote_push_active=$remotePushActive"
            )
            if (!shouldPostBackgroundUnreadNotification(hasAttachedConsumers, preferenceEnabled, isAppInForeground, remotePushActive)) {
                if (deliveryId != null) {
                    AndroidPushDeliveryTracker.recordPresented(
                        context = appContext,
                        deliveryId = deliveryId,
                        serverId = event.serverId.value,
                        transport = RaftPushDeliveryTransport.MobileSocket,
                        appState = RaftPushDeliveryAppState.Background,
                        presented = false,
                        suppressReason =
                            androidSocketBackgroundSkipSuppressReason(
                                preferenceEnabled = preferenceEnabled,
                                isAppInForeground = isAppInForeground,
                                remotePushActive = remotePushActive,
                                phoneAlert = event.phoneAlert,
                            ),
                        accountId = accountId,
                    )
                }
                RaftAppLog.w(
                    LOG_TAG,
                    "background_unread_notification_skip reason=${backgroundUnreadNotificationSkipReason(hasAttachedConsumers, preferenceEnabled, isAppInForeground, remotePushActive)} serverId=${serverId.value} messageId=${event.messageId.value}"
                )
                return
            }
            val request =
                buildSystemUnreadNotificationRequestFromPush(
                    push = event,
                    isVisibleThread = false,
                    isAppInForeground = isAppInForeground
                )
            if (request == null) {
                if (deliveryId != null) {
                    AndroidPushDeliveryTracker.recordPresented(
                        context = appContext,
                        deliveryId = deliveryId,
                        serverId = event.serverId.value,
                        transport = RaftPushDeliveryTransport.MobileSocket,
                        appState = RaftPushDeliveryAppState.Background,
                        presented = false,
                        suppressReason = RaftPushDeliverySuppressReason.Unknown,
                        accountId = accountId,
                    )
                }
                RaftAppLog.w(
                    LOG_TAG,
                    "background_unread_notification_skip reason=policy serverId=${serverId.value} messageId=${event.messageId.value}"
                )
                return
            }
            val result = AndroidUnreadNotificationPoster.postUnreadNotification(appContext, request)
            if (deliveryId != null) {
                AndroidPushDeliveryTracker.recordPosterOutcome(
                    context = appContext,
                    deliveryId = deliveryId,
                    serverId = event.serverId.value,
                    transport = RaftPushDeliveryTransport.MobileSocket,
                    appState = RaftPushDeliveryAppState.Background,
                    result = result,
                    accountId = accountId,
                )
            }
            RaftAppLog.w(
                LOG_TAG,
                "background_unread_notification_result code=${result["code"]} status=${result["status"]} serverId=${serverId.value} messageId=${event.messageId.value}"
            )
        }


        /**
         * Decides whether the background Socket.IO path should skip posting a local notification
         * because remote FCM push is actively delivering.
         *
         * - When [fcmProbeEnabled] (`mobile_fcm_probe_v0`) is OFF (or server returned 404): exact
         *   pre-probe behavior (`!fcmUnavailable && !directGmsKeepAliveOverrideActive && policyRemotePushActive`).
         * - When [fcmProbeEnabled] is ON (`#proj-mobile:#379`, Tenny rule `msg=85eae7f0`): skipping
         *   local Socket.IO notifications requires **probed FCM reachability**
         *   ([FcmReachabilityStatus.Reachable]), NOT merely `fcmRegistered == true`. Whenever FCM
         *   is probed [FcmReachabilityStatus.Unreachable] (or still [FcmReachabilityStatus.Unknown]
         *   / [FcmReachabilityStatus.Probing]), local notifications are NOT suppressed; if FCM also
         *   delivers the same message, [AndroidUnreadNotificationPoster] deduplicates by `messageId`
         *   with `setOnlyAlertOnce(true)`.
         */
        internal fun shouldTreatRemotePushAsActive(
            fcmUnavailable: Boolean,
            directGmsKeepAliveOverrideActive: Boolean,
            policyRemotePushActive: Boolean,
            fcmProbeEnabled: Boolean = false,
            fcmReachability: FcmReachabilityStatus = FcmReachabilityStatus.Unknown,
        ): Boolean {
            if (fcmUnavailable || directGmsKeepAliveOverrideActive || !policyRemotePushActive) return false
            if (fcmProbeEnabled && fcmReachability != FcmReachabilityStatus.Reachable) return false
            return true
        }

        /**
         * FCM delivers this server's tray notifications (the server's stored delivery-status answer for
         * this environment, user and installation says fcmActive for the event's server), so posting here
         * would show a duplicate. Any unknown input, or a read failure, keeps the local post.
         *
         * When Play services is absent, OR the user opted into the direct-install GMS keep-alive
         * override, OR `mobile_fcm_probe_v0` is enabled without probed [FcmReachabilityStatus.Reachable],
         * local realtime notifications still post; if FCM also delivers the same message,
         * [AndroidUnreadNotificationPoster] deduplicates by messageId with `setOnlyAlertOnce(true)`.
         */
        private suspend fun isRemotePushActive(
            appContext: Context,
            sessionStore: RaftAuthSessionStore,
            event: NotificationPushReceived
        ): Boolean =
            try {
                val fcmUnavailable = RaftPlayServicesAvailability.isFcmUnavailable(appContext)
                val directGmsOverrideActive =
                    !fcmUnavailable && AndroidRealtimeKeepAliveController.isDirectGmsKeepAliveOverrideActive(appContext)
                val fcmProbeEnabled =
                    !fcmUnavailable && AndroidFcmReachabilityController.isFeatureEnabled(appContext)
                val fcmReachability =
                    if (fcmProbeEnabled) {
                        AndroidFcmReachabilityController.currentReachabilityStatus()
                    } else {
                        FcmReachabilityStatus.Unknown
                    }
                val policyRemotePushActive =
                    if (
                        fcmUnavailable ||
                        directGmsOverrideActive ||
                        (fcmProbeEnabled && fcmReachability != FcmReachabilityStatus.Reachable)
                    ) {
                        false
                    } else {
                        RaftRealtimeAppScopePolicy.isRemotePushActive(
                            serverId = event.serverId,
                            environmentId = AndroidAuthApiFactory.currentBaseUrl(appContext),
                            currentUserId = sessionStore.readSession()?.user?.id,
                            installationId = RaftAndroidPushRegistrationBridge.installationIdOrNull(),
                            deliveryStatus = RaftAndroidPushRegistrationBridge.storedDeliveryStatusOrNull(),
                            nowMillis = System.currentTimeMillis()
                        )
                    }
                shouldTreatRemotePushAsActive(
                    fcmUnavailable = fcmUnavailable,
                    directGmsKeepAliveOverrideActive = directGmsOverrideActive,
                    policyRemotePushActive = policyRemotePushActive,
                    fcmProbeEnabled = fcmProbeEnabled,
                    fcmReachability = fcmReachability,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                RaftAppLog.w(
                    LOG_TAG,
                    "background_unread_notification_remote_push_check_failed errorType=${error::class.simpleName ?: "unknown"}"
                )
                false
            }

        private fun backgroundUnreadNotificationSkipReason(
            hasAttachedConsumers: Boolean,
            preferenceEnabled: Boolean,
            isAppInForeground: Boolean,
            remotePushActive: Boolean
        ): String =
            RaftRealtimeAppScopePolicy.backgroundUnreadNotificationSkipReason(
                hasAttachedConsumers = hasAttachedConsumers,
                preferenceEnabled = preferenceEnabled,
                isAppInForeground = isAppInForeground,
                remotePushActive = remotePushActive
            )

        private fun isUnreadNotificationPreferenceEnabled(context: Context): Boolean =
            RaftNotificationAlertsPreference.isEnabled(context)
    }
}

/**
 * Single-lane FIFO notification work queue. Preserves strict submission order across non-suspend
 * retractions ([enqueue]) and suspend fallback posts ([enqueueAndAwait]) even when a post suspends
 * mid-flight (for example while reading the auth session), without blocking the caller's thread.
 */
internal class AndroidRealtimeNotificationQueue(
    scope: CoroutineScope,
    private val onError: (Throwable) -> Unit = {},
) {
    private class Entry(
        val block: suspend () -> Unit,
        val completion: CompletableDeferred<Unit>?,
    )

    private val channel = Channel<Entry>(Channel.UNLIMITED)

    init {
        scope.launch {
            try {
                for (entry in channel) {
                    try {
                        entry.block()
                        entry.completion?.complete(Unit)
                    } catch (cancel: CancellationException) {
                        entry.completion?.cancel(cancel)
                        if (!isActive) throw cancel
                    } catch (error: Throwable) {
                        entry.completion?.complete(Unit)
                        onError(error)
                    }
                }
            } finally {
                channel.close()
                while (true) {
                    val remaining = channel.tryReceive().getOrNull() ?: break
                    remaining.completion?.cancel()
                }
            }
        }
    }

    fun enqueue(block: suspend () -> Unit) {
        channel.trySend(Entry(block = block, completion = null))
    }

    suspend fun enqueueAndAwait(block: suspend () -> Unit) {
        val completion = CompletableDeferred<Unit>()
        if (channel.trySend(Entry(block = block, completion = completion)).isSuccess) {
            completion.await()
        }
    }
}
