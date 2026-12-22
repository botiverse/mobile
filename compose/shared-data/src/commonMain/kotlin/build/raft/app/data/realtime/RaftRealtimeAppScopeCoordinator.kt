package build.raft.app.data.realtime

import build.raft.app.RaftCoreInternalApi

import build.raft.app.data.DataResult
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.RaftEnhancedNotifyCenter
import build.raft.app.data.RaftEnhancedNotifyEvent
import build.raft.app.data.RaftEnhancedNotifyEventBus
import build.raft.app.model.ChannelId
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.MessageNew
import build.raft.app.model.NotificationPushReceived
import build.raft.app.model.NotificationRetracted
import build.raft.app.model.NotificationNoticeReceived
import build.raft.app.data.RaftNotificationPushDedupe
import build.raft.app.data.raftDedupeKey
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerId
import build.raft.app.optString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

interface RaftRealtimeAppScopeConnection {
    val state: RealtimeConnectionState
    val currentHorizon: String?
        get() = null

    suspend fun connect(
        serverId: ServerId,
        accessToken: String,
        lastSeq: Long,
        witness: RealtimeConnectionWitnessToken,
    ): DataResult<Unit>

    suspend fun connect(
        serverId: ServerId,
        accessToken: String,
        lastSeq: Long,
        witness: RealtimeConnectionWitnessToken,
        horizon: String?,
    ): DataResult<Unit> = connect(serverId, accessToken, lastSeq, witness)

    fun disconnect()
    fun emitRoomCommand(eventName: String, payload: String, force: Boolean = false)

    /**
     * Emits `agent:activity:subscribe` / `agent:activity:unsubscribe` `{ agentIds }` on the current socket.
     * Never queued for a later socket: shared re-sends its whole set on every (re)connect.
     */
    fun emitAgentActivitySubscription(eventName: String, agentIds: List<String>) = Unit

    /**
     * Emits `heartbeat:scopes` `{ channelIds }` on the current socket (botiverse/slock #18418).
     * Hosts remember the latest list and re-emit on every (re)connect.
     */
    fun emitHeartbeatScopes(channelIds: List<String>) = Unit

    /**
     * `presence:activity` (slock docs/contracts/notifications.md §5): whether the user is using the
     * app now (foreground). The connection re-sends it on every connect and as a heartbeat.
     */
    fun emitPresenceActivity(active: Boolean) = Unit
    fun observeEvents(listener: (RealtimeEvent) -> Unit): RealtimeSubscription
    /**
     * [transportEpoch] (task #168): the epoch of the socket that delivered the frame, bound on the socket
     * thread before the frame enters any queue; null when that socket posted no transport signal.
     */
    fun observeRawEvents(
        listener: (
            context: RealtimeSocketConnectionContext,
            eventName: String,
            rawPayload: String,
            transportEpoch: Long?,
        ) -> Unit
    ): RealtimeSubscription
}

interface RaftRealtimeAppScopeSink {
    fun log(message: String)
    fun fanOutRawRealtimeEvent(
        serverId: ServerId,
        witness: RealtimeConnectionWitnessToken,
        eventName: String,
        rawPayload: String,
        transportEpoch: Long?,
    )
    suspend fun maybePostBackgroundUnreadNotification(
        serverId: ServerId,
        event: NotificationPushReceived,
        isAppInForeground: Boolean
    )

    /** A conversation was read on some device: close the tray notifications it covers. */
    fun onNotificationRetracted(event: NotificationRetracted) = Unit

    /** A reminder / notice / test notification (no message) for the tray of a device without FCM. */
    suspend fun maybePostBackgroundNotificationNotice(event: NotificationNoticeReceived, isAppInForeground: Boolean) = Unit
}

interface RaftRealtimeHostContext : RaftRealtimeAppScopeConnection, RaftRealtimeAppScopeSink {
    val enhancedNotifyBus: RaftEnhancedNotifyEventBus?
        get() = RaftEnhancedNotifyCenter

    val realtimeEngine: RaftRealtimeAppScopeEngine
        get() = RaftRealtimeAppScopeEngine()

    fun dispatchRealtime(block: suspend () -> Unit)
}

data class RaftRealtimeAppScopeConnectDecision(
    val shouldConnect: Boolean,
    val resumeSeq: Long,
    val sessionChanged: Boolean,
    // Diagnostic string, never absent: "" means "nothing to log". Kept non-null
    // like the sibling decision types because it crosses the KNOI bridge, where a
    // Kotlin null map value materializes as JS `undefined` (not null) and defeats
    // host-side `!== null` guards.
    val logMessage: String
)

data class RaftRealtimeAppScopeRoomCommandDecision(
    val shouldEmit: Boolean,
    val eventName: String?,
    val payload: String?,
    val channelId: ChannelId?,
    val joinedChannelAction: String,
    val logMessage: String
)

data class RaftRealtimeAppScopeRawDecision(
    val shouldFanOut: Boolean,
    val serverId: ServerId?,
    val eventName: String,
    val rawPayload: String,
    val logMessage: String
)

data class RaftRealtimeAppScopeMappedDecision(
    val serverId: ServerId?,
    val eventName: String,
    val logMessage: String,
    val roomCommandDecision: RaftRealtimeAppScopeRoomCommandDecision?,
    val shouldPostBackgroundUnreadNotification: Boolean,
    val isAppInForeground: Boolean
)

/**
 * C/NAPI-friendly app-scope realtime state machine.
 *
 * This class intentionally does not depend on Android Context, Kuikly Pager,
 * or platform socket classes. Android can wrap it with the
 * higher-level coordinator below.
 */
class RaftRealtimeAppScopeEngine {
    private val state = RaftRealtimeAppScopeState()
    private var appVisibility: RaftRealtimeAppVisibility = RaftRealtimeAppVisibility.Background

    val joinedChannelCount: Int
        get() = state.joinedChannelCount

    val lastSeq: Long
        get() = state.lastSeq

    val serverId: ServerId?
        get() = state.serverId

    val isAppInForeground: Boolean
        get() = appVisibility == RaftRealtimeAppVisibility.Foreground

    fun ownedSession(): RaftRealtimeOwnedSession? =
        state.ownedSession()

    fun onAppShown() {
        appVisibility = RaftRealtimeAppVisibility.Foreground
    }

    fun onAppHidden() {
        appVisibility = RaftRealtimeAppVisibility.Background
    }

    fun advanceAppliedSeqForHost(seq: Long): Long {
        state.advanceAppliedSeq(seq)
        return state.lastSeq
    }

    fun connectDecisionForHost(
        serverIdValue: String,
        accessToken: String,
        requestedLastSeq: Long,
        forceReconnect: Boolean,
        connectionStateName: String
    ): RaftRealtimeAppScopeConnectDecision =
        connectDecision(
            serverId = ServerId(serverIdValue),
            accessToken = accessToken,
            requestedLastSeq = requestedLastSeq,
            forceReconnect = forceReconnect,
            currentStateLabel = connectionStateName,
            isConnectionActive = connectionStateName in ActiveConnectionStateNames
        )

    fun connectDecision(
        serverId: ServerId,
        accessToken: String,
        requestedLastSeq: Long,
        forceReconnect: Boolean,
        currentState: RealtimeConnectionState,
        principalId: String = "",
    ): RaftRealtimeAppScopeConnectDecision =
        connectDecision(
            serverId = serverId,
            accessToken = accessToken,
            requestedLastSeq = requestedLastSeq,
            forceReconnect = forceReconnect,
            currentStateLabel = currentState::class.simpleName ?: "unknown",
            isConnectionActive =
                currentState == RealtimeConnectionState.Connected ||
                    currentState == RealtimeConnectionState.RoomsJoined ||
                    currentState == RealtimeConnectionState.Connecting,
            principalId = principalId,
        )

    private fun connectDecision(
        serverId: ServerId,
        accessToken: String,
        requestedLastSeq: Long,
        forceReconnect: Boolean,
        currentStateLabel: String,
        isConnectionActive: Boolean,
        principalId: String = "",
    ): RaftRealtimeAppScopeConnectDecision {
        if (!forceReconnect && state.isSameSession(serverId, accessToken)) {
            if (isConnectionActive) {
                return RaftRealtimeAppScopeConnectDecision(
                    shouldConnect = false,
                    resumeSeq = state.lastSeq,
                    sessionChanged = false,
                    logMessage = "connect_skip_active state=$currentStateLabel serverId=${serverId.value}"
                )
            }
            val logMessage = "connect_same_session_reconnect state=$currentStateLabel serverId=${serverId.value}"
            val connectPlan =
                state.prepareConnect(
                    serverId = serverId,
                    accessToken = accessToken,
                    requestedLastSeq = requestedLastSeq,
                    principalId = principalId,
                )
            return RaftRealtimeAppScopeConnectDecision(
                shouldConnect = true,
                resumeSeq = connectPlan.resumeSeq,
                sessionChanged = connectPlan.sessionChanged,
                logMessage = logMessage
            )
        }
        val connectPlan =
            state.prepareConnect(
                serverId = serverId,
                accessToken = accessToken,
                requestedLastSeq = requestedLastSeq,
                // A transport reconnect or same-principal token rotation must resume the same
                // authority session (keeping joined rooms and applied cursor). Environment/account
                // replacement creates a new runtime/session and resets through sessionChanged.
                rebaseline = false,
                principalId = principalId,
            )
        return RaftRealtimeAppScopeConnectDecision(
            shouldConnect = true,
            resumeSeq = connectPlan.resumeSeq,
            sessionChanged = connectPlan.sessionChanged,
            logMessage =
                "connect_start sessionChanged=${connectPlan.sessionChanged} " +
                    "resumeSeq=${connectPlan.resumeSeq} epoch=${connectPlan.epoch} " +
                    "rebaseline=${connectPlan.rebaseline} serverId=${serverId.value}"
        )
    }

    fun disconnectForSessionEnd(reason: String): Boolean {
        val cleanReason = reason.takeIf { it.isNotBlank() } ?: "shared_disconnect"
        if (!RaftRealtimeAppScopePolicy.isSessionEndDisconnectReason(cleanReason)) {
            return false
        }
        state.resetForSessionEnd()
        return true
    }

    fun joinChannelDecisionForHost(channelIdValue: String, reason: String): RaftRealtimeAppScopeRoomCommandDecision =
        joinChannelDecision(ChannelId(channelIdValue), reason)

    /**
     * Host-facing reset for hosts that scope an engine instance to room-command
     * bookkeeping only (iOS). Must be called wherever the host clears its own
     * session state, so stale joined-set entries cannot suppress joins on the
     * next session.
     */
    fun resetRoomStateForHost() {
        state.resetForSessionEnd()
    }

    fun roomCommandDecisionForHost(
        action: String,
        channelIdValue: String,
        reason: String
    ): RaftRealtimeAppScopeRoomCommandDecision =
        roomCommandDecision(action = action, channelId = ChannelId(channelIdValue), reason = reason)

    fun roomCommandDecision(
        action: String,
        channelId: ChannelId,
        reason: String = "notify"
    ): RaftRealtimeAppScopeRoomCommandDecision {
        if (channelId.value.isBlank()) {
            return RaftRealtimeAppScopeRoomCommandDecision(
                shouldEmit = false,
                eventName = null,
                payload = null,
                channelId = null,
                joinedChannelAction = RaftRealtimeRoomJoinedChannelAction.None,
                logMessage = "room_command_skip reason=missing_channel_id action=$action"
            )
        }
        return when (action) {
            RaftRealtimeNotifyContract.ActionJoinChannel -> joinChannelDecision(channelId, reason)
            RaftRealtimeNotifyContract.ActionRejoinChannel -> joinChannelDecision(channelId, reason, force = true)
            RaftRealtimeNotifyContract.ActionLeaveChannel -> leaveChannelDecision(channelId, reason)
            else ->
                RaftRealtimeAppScopeRoomCommandDecision(
                    shouldEmit = false,
                    eventName = null,
                    payload = null,
                    channelId = null,
                    joinedChannelAction = RaftRealtimeRoomJoinedChannelAction.None,
                    logMessage = "room_command_skip reason=unsupported_action action=$action"
                )
        }
    }

    fun joinChannelDecision(
        channelId: ChannelId,
        reason: String = "direct",
        force: Boolean = false
    ): RaftRealtimeAppScopeRoomCommandDecision {
        if (channelId.value.isBlank()) {
            return RaftRealtimeAppScopeRoomCommandDecision(
                shouldEmit = false,
                eventName = null,
                payload = null,
                channelId = null,
                joinedChannelAction = RaftRealtimeRoomJoinedChannelAction.None,
                logMessage = "room_join_skip reason=missing_channel_id"
            )
        }
        // Foreground reconcile: local joined-set may say "joined" while the
        // server-side socket room membership was lost across background or
        // reconnect. force re-emits join:channel (server join is idempotent
        // and re-verifies access) while keeping the joined set accurate.
        val newlyJoined = state.markChannelJoined(channelId)
        if (!newlyJoined && !force) {
            return RaftRealtimeAppScopeRoomCommandDecision(
                shouldEmit = false,
                eventName = null,
                payload = null,
                channelId = null,
                joinedChannelAction = RaftRealtimeRoomJoinedChannelAction.None,
                logMessage = "room_join_skip reason=already_joined channelId=${channelId.value}"
            )
        }
        return RaftRealtimeAppScopeRoomCommandDecision(
            shouldEmit = true,
            eventName = RealtimeSocketEvents.JoinChannel,
            payload = channelId.value,
            channelId = channelId,
            joinedChannelAction =
                if (force) {
                    RaftRealtimeRoomJoinedChannelAction.Rejoin
                } else {
                    RaftRealtimeRoomJoinedChannelAction.Join
                },
            logMessage = "room_join_emit reason=$reason force=$force channelId=${channelId.value}"
        )
    }

    fun leaveChannelDecision(channelId: ChannelId, reason: String = "direct"): RaftRealtimeAppScopeRoomCommandDecision {
        if (channelId.value.isBlank()) {
            return RaftRealtimeAppScopeRoomCommandDecision(
                shouldEmit = false,
                eventName = null,
                payload = null,
                channelId = null,
                joinedChannelAction = RaftRealtimeRoomJoinedChannelAction.None,
                logMessage = "room_leave_skip reason=missing_channel_id"
            )
        }
        if (!state.markChannelLeft(channelId)) {
            return RaftRealtimeAppScopeRoomCommandDecision(
                shouldEmit = false,
                eventName = null,
                payload = null,
                channelId = null,
                joinedChannelAction = RaftRealtimeRoomJoinedChannelAction.None,
                logMessage = "room_leave_skip reason=not_joined channelId=${channelId.value}"
            )
        }
        return RaftRealtimeAppScopeRoomCommandDecision(
            shouldEmit = true,
            eventName = RealtimeSocketEvents.LeaveChannel,
            payload = channelId.value,
            channelId = channelId,
            joinedChannelAction = RaftRealtimeRoomJoinedChannelAction.Leave,
            logMessage = "room_leave_emit reason=$reason channelId=${channelId.value}"
        )
    }

    fun onMappedEvent(event: RealtimeEvent): RaftRealtimeAppScopeMappedDecision {
        val eventName = RaftRealtimeAppScopePolicy.nativeRealtimeEventName(event)
        val currentServerId =
            state.serverId
                ?: return RaftRealtimeAppScopeMappedDecision(
                    serverId = null,
                    eventName = eventName,
                    logMessage = "native_event_skip reason=missing_server event=$eventName",
                    roomCommandDecision = null,
                    shouldPostBackgroundUnreadNotification = false,
                    isAppInForeground = isAppInForeground
                )
        state.updateFromEvent(event)
        val roomCommandDecision =
            // slock#19646: another server's DM (it came through the user room) is not joined here.
            if (event is DirectMessageCreated && event.otherServerIdOrNull(currentServerId.value) == null) {
                joinChannelDecision(event.channelId, reason = "direct_message_created")
            } else {
                null
            }
        return RaftRealtimeAppScopeMappedDecision(
            serverId = currentServerId,
            eventName = eventName,
            logMessage = "",
            roomCommandDecision = roomCommandDecision,
            // task #459: the tray posts only from the server-qualified stream.
            shouldPostBackgroundUnreadNotification = event is NotificationPushReceived,
            isAppInForeground = isAppInForeground
        )
    }

    fun onRawEvent(eventName: String, rawPayload: String): RaftRealtimeAppScopeRawDecision {
        val currentServerId =
            state.serverId
                ?: return RaftRealtimeAppScopeRawDecision(
                    shouldFanOut = false,
                    serverId = null,
                    eventName = eventName,
                    rawPayload = rawPayload,
                    logMessage = "native_raw_event_skip reason=missing_server eventName=$eventName"
                )
        return onRawEventForConnection(currentServerId.value, eventName, rawPayload)
    }

    fun onRawEventForConnection(
        connectionServerIdValue: String,
        eventName: String,
        rawPayload: String,
    ): RaftRealtimeAppScopeRawDecision {
        val gate = realtimePayloadServerGate(connectionServerIdValue, rawPayload)
        // A user-room event about another of the member's servers rides this server's socket.
        val userScopedOtherServer =
            gate.reason == "mismatch" && eventName in RealtimeSocketEvents.UserScopedServerEvents
        if (!gate.shouldAccept && !userScopedOtherServer) {
            return RaftRealtimeAppScopeRawDecision(
                shouldFanOut = false,
                serverId = null,
                eventName = eventName,
                rawPayload = rawPayload,
                logMessage =
                    "native_raw_event_skip reason=payload_server_${gate.reason} " +
                        "connectionServerId=${connectionServerIdValue.trim()} " +
                        "payloadServerId=${gate.payloadServerId} eventName=$eventName",
            )
        }
        return RaftRealtimeAppScopeRawDecision(
            shouldFanOut = true,
            serverId = ServerId(connectionServerIdValue.trim()),
            eventName = eventName,
            rawPayload = rawPayload,
            logMessage = "",
        )
    }

    companion object {
        const val StateConnected = "Connected"
        const val StateRoomsJoined = "RoomsJoined"
        const val StateConnecting = "Connecting"
        const val StateDisconnected = "Disconnected"
        const val StateFailed = "Failed"

        private val ActiveConnectionStateNames = setOf(StateConnected, StateRoomsJoined, StateConnecting)
    }
}

class RaftRealtimeAppScopeCoordinator(
    private val connection: RaftRealtimeAppScopeConnection,
    private val sink: RaftRealtimeAppScopeSink,
    private val enhancedNotifyBus: RaftEnhancedNotifyEventBus? = RaftEnhancedNotifyCenter,
    private val engine: RaftRealtimeAppScopeEngine = RaftRealtimeAppScopeEngine()
) {
    private var enhancedNotifySubscription: RealtimeSubscription? = null

    init {
        installEnhancedNotifyBus()
    }

    val joinedChannelCount: Int
        get() = engine.joinedChannelCount

    val lastSeq: Long
        get() = engine.lastSeq

    val serverId: ServerId?
        get() = engine.serverId

    fun advanceAppliedSeqForHost(seq: Long): Long =
        engine.advanceAppliedSeqForHost(seq)

    val isAppInForeground: Boolean
        get() = engine.isAppInForeground

    fun ownedSession(): RaftRealtimeOwnedSession? =
        engine.ownedSession()

    fun onAppShown() {
        engine.onAppShown()
        connection.emitPresenceActivity(active = true)
    }

    fun onAppHidden() {
        engine.onAppHidden()
        connection.emitPresenceActivity(active = false)
    }

    private fun installEnhancedNotifyBus() {
        if (enhancedNotifySubscription != null) return
        enhancedNotifySubscription =
            enhancedNotifyBus?.observeNotifyEvents { event ->
                onEnhancedNotify(event)
            }
    }

    private var connectedWitness: RealtimeConnectionWitnessToken? = null

    val currentHorizon: String?
        get() = connection.currentHorizon

    suspend fun connect(
        serverId: ServerId,
        accessToken: String,
        requestedLastSeq: Long,
        forceReconnect: Boolean,
        witness: RealtimeConnectionWitnessToken,
        horizon: String? = null,
    ): DataResult<Unit> {
        val witnessChanged = connectedWitness != null && connectedWitness != witness
        val decision =
            engine.connectDecision(
                serverId = serverId,
                accessToken = accessToken,
                requestedLastSeq = requestedLastSeq,
                forceReconnect = forceReconnect || witnessChanged,
                currentState = connection.state,
                principalId = witness.principalId,
            )
        if (decision.logMessage.isNotEmpty()) sink.log(decision.logMessage)
        if (!decision.shouldConnect) {
            return DataResult.Content(Unit)
        }
        connectedWitness = witness
        val result =
            connection.connect(
                serverId = serverId,
                accessToken = accessToken,
                lastSeq = decision.resumeSeq,
                witness = witness,
                horizon = horizon?.takeIf { decision.resumeSeq > 0L },
            )
        sink.log(
            "connect_result serverId=${serverId.value} result=${result::class.simpleName} " +
                "lastSeq=${decision.resumeSeq} hasHorizon=${horizon != null && decision.resumeSeq > 0L} " +
                "session_changed=${decision.sessionChanged}"
        )
        return result
    }

    fun disconnectForSessionEnd(reason: String): Boolean {
        val cleanReason = reason.takeIf { it.isNotBlank() } ?: "shared_disconnect"
        if (!engine.disconnectForSessionEnd(cleanReason)) {
            sink.log("disconnect_ignored reason=$cleanReason")
            return false
        }
        connectedWitness = null
        connection.disconnect()
        sink.log("disconnect_requested reason=$cleanReason visibility=${if (isAppInForeground) "Foreground" else "Background"}")
        return true
    }

    fun onRoomCommand(
        action: String,
        channelId: ChannelId,
        reason: String = "notify"
    ): Boolean {
        val decision = engine.roomCommandDecision(action = action, channelId = channelId, reason = reason)
        sink.log(decision.logMessage)
        val eventName = decision.eventName ?: return false
        val payload = decision.payload ?: return false
        if (!decision.shouldEmit) return false
        connection.emitRoomCommand(
            eventName = eventName,
            payload = payload,
            force = decision.joinedChannelAction == RaftRealtimeRoomJoinedChannelAction.Rejoin
        )
        return true
    }

    fun onRoomCommand(
        action: String,
        channelIdValue: String?,
        reason: String = "notify"
    ): Boolean {
        val channelId = channelIdValue?.takeIf { it.isNotBlank() }?.let(::ChannelId)
        if (channelId == null) {
            sink.log("room_command_skip reason=missing_channel_id action=$action")
            return false
        }
        return onRoomCommand(action = action, channelId = channelId, reason = reason)
    }

    private fun onEnhancedNotify(event: RaftEnhancedNotifyEvent): Boolean {
        if (event.eventName != RaftRealtimeNotifyContract.RoomsEventName) return false
        val targetServerId =
            event.eventData.optString(RaftRealtimeNotifyContract.KeyServerId)
                .trim()
                .takeIf { it.isNotBlank() }
        val ownedServerId = engine.serverId?.value
        if (targetServerId == null) {
            sink.log("room_command_skip reason=missing_target_server ownedServerId=${ownedServerId.orEmpty()}")
            return false
        }
        if (targetServerId != ownedServerId) {
            sink.log("room_command_skip reason=server_mismatch targetServerId=$targetServerId ownedServerId=${ownedServerId.orEmpty()}")
            return false
        }
        val action = event.eventData.optString(RaftRealtimeNotifyContract.KeyAction)
        if (action == RaftRealtimeNotifyContract.ActionHeartbeatScopes) {
            val channelIds = event.eventData.heartbeatScopeChannelIds()
            connection.emitHeartbeatScopes(channelIds)
            sink.log("heartbeat_scopes_emit count=${channelIds.size}")
            return true
        }
        val subscriptionEventName = agentActivitySubscriptionEventName(action)
        if (subscriptionEventName != null) {
            val agentIds = event.eventData.agentActivitySubscriptionIds()
            if (agentIds.isEmpty()) return false
            connection.emitAgentActivitySubscription(subscriptionEventName, agentIds)
            sink.log("agent_activity_subscription_emit eventName=$subscriptionEventName count=${agentIds.size}")
            return true
        }
        return onRoomCommand(
            action = action,
            channelIdValue = event.eventData.optString(RaftRealtimeNotifyContract.KeyChannelId),
            reason = event.source
        )
    }

    suspend fun onMappedEvent(event: RealtimeEvent) {
        val decision = engine.onMappedEvent(event)
        if (decision.logMessage.isNotEmpty()) sink.log(decision.logMessage)
        val roomCommandDecision = decision.roomCommandDecision
        if (roomCommandDecision != null) {
            sink.log(roomCommandDecision.logMessage)
            val eventName = roomCommandDecision.eventName
            val payload = roomCommandDecision.payload
            if (roomCommandDecision.shouldEmit && eventName != null && payload != null) {
                connection.emitRoomCommand(
                    eventName = eventName,
                    payload = payload,
                    force = roomCommandDecision.joinedChannelAction == RaftRealtimeRoomJoinedChannelAction.Rejoin
                )
            }
        }
        if (event is NotificationRetracted) sink.onNotificationRetracted(event)
        if (event is NotificationNoticeReceived && RaftNotificationPushDedupe.firstForTray(event.raftDedupeKey())) {
            sink.maybePostBackgroundNotificationNotice(event, isAppInForeground = decision.isAppInForeground)
        }
        val currentServerId = decision.serverId ?: return
        // task #459: the tray posts from the server-qualified stream only —
        // message:new is a data-sync trigger and never reaches the poster.
        if (
            decision.shouldPostBackgroundUnreadNotification &&
            event is NotificationPushReceived &&
            RaftNotificationPushDedupe.firstForTray(event.raftDedupeKey())
        ) {
            sink.maybePostBackgroundUnreadNotification(
                serverId = currentServerId,
                event = event,
                isAppInForeground = decision.isAppInForeground
            )
        }
    }

    fun onRawEvent(
        context: RealtimeSocketConnectionContext,
        eventName: String,
        rawPayload: String,
        transportEpoch: Long? = null,
    ) {
        val decision = engine.onRawEventForConnection(context.serverId.value, eventName, rawPayload)
        if (decision.shouldFanOut) {
            sink.fanOutRawRealtimeEvent(
                serverId = context.serverId,
                witness = context.witness,
                eventName = decision.eventName,
                rawPayload = decision.rawPayload,
                transportEpoch = transportEpoch,
            )
        }
        if (decision.logMessage.isNotEmpty()) sink.log(decision.logMessage)
    }
}

class RaftRealtimeAppScopeRuntime(
    private val coordinator: RaftRealtimeAppScopeCoordinator,
    connection: RaftRealtimeAppScopeConnection,
    dispatch: (suspend () -> Unit) -> Unit
) {
    private val eventSubscription: RealtimeSubscription =
        connection.observeEvents { event ->
            dispatch {
                coordinator.onMappedEvent(event)
            }
        }
    private val rawEventSubscription: RealtimeSubscription =
        connection.observeRawEvents { context, eventName, rawPayload, transportEpoch ->
            dispatch {
                coordinator.onRawEvent(context, eventName, rawPayload, transportEpoch)
            }
        }

    val joinedChannelCount: Int
        get() = coordinator.joinedChannelCount

    val lastSeq: Long
        get() = coordinator.lastSeq

    val serverId: ServerId?
        get() = coordinator.serverId

    fun advanceAppliedSeqForHost(seq: Long): Long =
        coordinator.advanceAppliedSeqForHost(seq)

    val isAppInForeground: Boolean
        get() = coordinator.isAppInForeground

    fun ownedSession(): RaftRealtimeOwnedSession? =
        coordinator.ownedSession()

    fun onAppShown() {
        coordinator.onAppShown()
    }

    fun onAppHidden() {
        coordinator.onAppHidden()
    }

    val currentHorizon: String?
        get() = coordinator.currentHorizon

    suspend fun connect(
        serverId: ServerId,
        accessToken: String,
        requestedLastSeq: Long,
        forceReconnect: Boolean,
        witness: RealtimeConnectionWitnessToken,
        horizon: String? = null,
    ): DataResult<Unit> =
        coordinator.connect(
            serverId = serverId,
            accessToken = accessToken,
            requestedLastSeq = requestedLastSeq,
            forceReconnect = forceReconnect,
            witness = witness,
            horizon = horizon,
        )

    fun disconnectForSessionEnd(reason: String): Boolean =
        coordinator.disconnectForSessionEnd(reason)

    fun dispose() {
        eventSubscription.close()
        rawEventSubscription.close()
    }
}

fun bootstrapRealtime(
    connection: RaftRealtimeAppScopeConnection,
    sink: RaftRealtimeAppScopeSink,
    enhancedNotifyBus: RaftEnhancedNotifyEventBus? = RaftEnhancedNotifyCenter,
    engine: RaftRealtimeAppScopeEngine = RaftRealtimeAppScopeEngine(),
    dispatch: (suspend () -> Unit) -> Unit
): RaftRealtimeAppScopeRuntime {
    val coordinator =
        RaftRealtimeAppScopeCoordinator(
            connection = connection,
            sink = sink,
            enhancedNotifyBus = enhancedNotifyBus,
            engine = engine
        )
    return RaftRealtimeAppScopeRuntime(
        coordinator = coordinator,
        connection = connection,
        dispatch = dispatch
    )
}

fun bootstrapRealtime(hostContext: RaftRealtimeHostContext): RaftRealtimeAppScopeRuntime =
    bootstrapRealtime(
        connection = hostContext,
        sink = hostContext,
        enhancedNotifyBus = hostContext.enhancedNotifyBus,
        engine = hostContext.realtimeEngine,
        dispatch = hostContext::dispatchRealtime
    )

enum class RaftRealtimeAppVisibility {
    Foreground,
    Background
}

/** The socket event of a rooms-topic agent activity subscription action; null for any other action. */
@RaftCoreInternalApi fun agentActivitySubscriptionEventName(action: String): String? =
    when (action) {
        RaftRealtimeNotifyContract.ActionAgentActivitySubscribe -> RealtimeSocketEvents.AgentActivitySubscribe
        RaftRealtimeNotifyContract.ActionAgentActivityUnsubscribe -> RealtimeSocketEvents.AgentActivityUnsubscribe
        else -> null
    }

/** The non-blank, distinct ids of a subscription command's [RaftRealtimeNotifyContract.KeyAgentIds] (capped per emit). */
@RaftCoreInternalApi fun JsonObject.agentActivitySubscriptionIds(): List<String> =
    (this[RaftRealtimeNotifyContract.KeyAgentIds] as? JsonArray)
        .orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.contentOrNull?.trim() }
        .filter(String::isNotEmpty)
        .distinct()
        .take(RealtimeSocketEvents.AgentActivitySubscribeMaxIds)

/** The normalized, bounded channel ids of a `heartbeat_scopes` command's [RaftRealtimeNotifyContract.KeyChannelIds]. */
@RaftCoreInternalApi fun JsonObject.heartbeatScopeChannelIds(): List<String> =
    normalizeHeartbeatScopeChannelIds(
        (this[RaftRealtimeNotifyContract.KeyChannelIds] as? JsonArray)
            .orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.contentOrNull }
    )
