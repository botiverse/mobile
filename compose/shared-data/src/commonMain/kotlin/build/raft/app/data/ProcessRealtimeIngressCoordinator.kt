package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.reportRealtimeEventDropped
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.data.realtime.GeneratedRealtimeContract
import build.raft.app.data.realtime.RealtimeCursorPolicy
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RaftRealtimeNotifyContract
import build.raft.app.data.realtime.realtimeProcessDesiredSession
import build.raft.app.host.HostRealtimeCapability
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.ServerDeleted
import build.raft.app.model.ServerId
import build.raft.app.model.ServerMembershipRemoved
import build.raft.app.model.ActivityChanged
import build.raft.app.model.ActivityDoneUpdated
import build.raft.app.model.ServerFeaturesChanged
import build.raft.app.model.ServerPlanUpdated
import build.raft.app.model.ServerAppearanceUpdated
import build.raft.app.optLong
import build.raft.app.optString
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Process-lifetime adapter for the normal native realtime topic. It owns no authority, queue, dedup, or
 * repository state: every frame carries the native connection witness and is resolved through the existing
 * authority provider before entering the existing process domain owner. Android raw ingest intentionally
 * remains on the AppShell-only task #354 boundary until its separate migration contract is approved.
 */
@RaftCoreInternalApi class ProcessRealtimeIngressCoordinator(
    private val events: RaftRealtimeEvents,
    private val authorityProvider: RealtimeAuthorityProvider,
    private val authorityFlow: kotlinx.coroutines.flow.StateFlow<RealtimeScopeAuthority?>,
    private val domainOwner: SharedRealtimeDomainEventOwner,
    private val authStore: RaftAuthSessionStore,
    private val environmentStore: SharedApiEnvironmentStore,
    private val mapper: RealtimeEventMapper,
    private val nativeHost: ProcessRealtimeNativeHost,
    private val scope: CoroutineScope,
    private val onPresenceTransportConnected: suspend (RealtimeGrantRecord, Long) -> Unit = { _, _ -> },
    private val onRoomsJoined: suspend (RealtimeGrantRecord, Long) -> Unit = { _, _ -> },
    /**
     * Task #14c: the server answered a `join:channel` on the socket of the epoch (`joined` = `channel:joined`,
     * else `channel:join_denied`) for the channel id. Same witness / epoch checks as [onRoomsJoined].
     */
    private val onChannelJoinAck: suspend (RealtimeGrantRecord, Long, String, Boolean) -> Unit = { _, _, _, _ -> },
    /**
     * Data-layer plan, Tenny rule 2: an accepted `server:membership_removed` / `server:deleted` for the
     * grant's server. The account lost the server, so its cached timelines (memory + durable) go.
     */
    private val onServerAccessLost: suspend (RealtimeGrantRecord) -> Unit = {},
    /** Every event the domain owner accepted, with the grant it was accepted under (after the owner ran). */
    private val onAccepted: suspend (RealtimeGrantRecord, RealtimeEvent) -> Unit = { _, _ -> },
    /**
     * Phase 3 multi-session realtime: the windows' claims. With [multiSessionEnabled] on, every reconcile
     * (token rotation included) sends [RaftRealtimeSessionDemand.desiredServerIds], the same set the shell
     * reconcile sends, and a claim or release re-reconciles. Off: the single current server, as before.
     */
    private val sessionDemand: RaftRealtimeSessionDemand = raftProcessRealtimeSessionDemand,
    private val multiSessionEnabled: () -> Boolean = { false },
    private val nowMillis: () -> Long = ::defaultNowMillis,
    /** Where a dropped event is reported (`realtime_event_dropped …`); the mapper reports its own drops. */
    private val diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
) {
    /** Whether the last reconcile was a multi-session one, so turning the setting off reverts the set once. */
    @Volatile
    private var lastReconcileMultiSession = false

    /**
     * Wakes the reconcile when the next hidden window's grace runs out, so its server leaves the set on
     * time instead of at the next unrelated claim, visibility change or token rotation. Multi-session only.
     */
    @Volatile
    private var hiddenGraceExpiryJob: Job? = null

    fun start() {
        // kotlinx JsonObject is immutable: hand the event to the coroutine without a defensive copy.
        events.addListener { event -> scope.launch { accept(event) } }
        scope.launch {
            authorityFlow.collect { authority -> reconcile(authority) }
        }
        scope.launch {
            // A window opened, closed or came to the front: re-reconcile the set. Never with the setting
            // off (behaviour unchanged), except once right after it was turned off, to drop the extra servers.
            sessionDemand.revision.drop(1).collect {
                if (multiSessionEnabled() || lastReconcileMultiSession) reconcile(authorityFlow.value)
            }
        }
    }

    private suspend fun reconcile(authority: RealtimeScopeAuthority?) {
        val environment = environmentStore.current()
        val selectedServerId = authStore.readSession()?.selectedServerId
        val multiSession = multiSessionEnabled()
        val grantedServerIds = authority?.grantsByServer?.keys.orEmpty()
        val desired =
            if (multiSession) {
                realtimeProcessDesiredSession(
                    authority = authority,
                    environmentId = environment.apiBaseUrl,
                    socketUrl = environment.socketBaseUrl,
                    currentServerId = selectedServerId,
                    serverIdsFor = { granted ->
                        sessionDemand.desiredServerIds(granted, selectedServerId, nowMillis(), enabled = true)
                    },
                )
            } else {
                realtimeProcessDesiredSession(
                    authority = authority,
                    environmentId = environment.apiBaseUrl,
                    socketUrl = environment.socketBaseUrl,
                    currentServerId = raftProcessRealtimeServerId(selectedServerId, grantedServerIds),
                )
            }
        lastReconcileMultiSession = multiSession
        nativeHost.reconcile(authority, desired, environment.socketBaseUrl, multiSession)
        scheduleHiddenGraceExpiry(multiSession)
    }

    private fun scheduleHiddenGraceExpiry(multiSession: Boolean) {
        hiddenGraceExpiryJob?.cancel()
        hiddenGraceExpiryJob = null
        if (!multiSession) return
        val now = nowMillis()
        val expiresAt = sessionDemand.nextHiddenGraceExpiryMillis(now) ?: return
        hiddenGraceExpiryJob =
            scope.launch {
                delay((expiresAt - now).coerceAtLeast(0L))
                // Bumps the revision: the collector in start() reconciles and schedules the next expiry.
                sessionDemand.notifyHiddenGraceElapsed()
            }
    }

    private suspend fun accept(eventData: JsonObject) {
        val action = eventData.optString(RaftRealtimeNotifyContract.KeyAction)
        // Host control actions share the normal realtime topic with raw frames on iOS
        // (and with transport signals on Android and desktop); shell listeners consume them, not server-frame ingress.
        if (
            action == RaftRealtimeNotifyContract.ActionAppLifecycle ||
            action == RaftRealtimeNotifyContract.ActionAuthRefreshRequired
        ) {
            return
        }
        val channelJoinAck =
            when (action) {
                RaftRealtimeNotifyContract.ActionRealtimeChannelJoined -> true
                RaftRealtimeNotifyContract.ActionRealtimeChannelJoinDenied -> false
                else -> null
            }
        val transportSignal: (suspend (RealtimeGrantRecord, Long) -> Unit)? =
            when {
                action == RaftRealtimeNotifyContract.ActionPresenceTransportConnected -> onPresenceTransportConnected
                action == RaftRealtimeNotifyContract.ActionRealtimeRoomsJoined -> onRoomsJoined
                channelJoinAck != null -> {
                    // Task #14c: a join ack names exactly one channel; without it the signal says nothing.
                    val channelId =
                        eventData
                            .optString(RaftRealtimeNotifyContract.KeyChannelId)
                            .takeIf { it.isNotEmpty() && it == it.trim() }
                            ?: return
                    val signal: suspend (RealtimeGrantRecord, Long) -> Unit =
                        { grant, epoch -> onChannelJoinAck(grant, epoch, channelId, channelJoinAck) }
                    signal
                }
                else -> null
            }
        if (transportSignal != null) {
            val serverId =
                eventData
                    .optString(RaftRealtimeNotifyContract.KeyServerId)
                    .trim()
                    .takeIf(String::isNotEmpty)
                    ?: return
            val transportEpoch =
                eventData
                    .optLong(RaftRealtimeNotifyContract.KeyPresenceTransportEpoch, 0L)
                    .takeIf { it > 0L }
                    ?: return
            val witness = eventData.processRealtimeWitnessOrNull() ?: return
            val grant = authorityProvider.resolve(witness, serverId) ?: return
            transportSignal(grant, transportEpoch)
            return
        }
        val event = decode(eventData) ?: return
        val envelopeServerId =
            eventData.optString(RaftRealtimeNotifyContract.KeyServerId).trim().takeIf(String::isNotEmpty)
        val payloadServerId = event.serverIdHint()?.value
        if (
            envelopeServerId != null &&
            payloadServerId != null &&
            envelopeServerId != payloadServerId &&
            // A user-room event about another of the member's servers, on this server's socket.
            event !is ServerAppearanceUpdated
        ) {
            reportRealtimeEventDropped(eventData.processEventName(), "server_mismatch", diagnostics = diagnostics)
            return
        }
        val serverId =
            envelopeServerId ?: payloadServerId ?: run {
                reportRealtimeEventDropped(eventData.processEventName(), "no_server_id", diagnostics = diagnostics)
                return
            }
        val witness = eventData.processRealtimeWitnessOrNull() ?: return
        val grant = authorityProvider.resolve(witness, serverId) ?: return
        val accepted =
            if (event is ServerMembershipRemoved || event is ServerDeleted) {
                domainOwner.acceptTerminalProcessMutation(
                    grant = grant,
                    event = event,
                    source = "process_normal_realtime",
                    runTerminalIfCurrentGrant = authorityProvider::runTerminalIfCurrentGrant,
                    terminalMutation = {
                        val session = authStore.readSession()
                        if (session?.selectedServerId == serverId) {
                            authStore.updateSelectedServer(serverId = null, serverSlug = null)
                        }
                    },
                )
            } else {
                domainOwner.acceptProcessMutation(
                    grant,
                    event,
                    source = "process_normal_realtime",
                    presenceTransportEpoch =
                        eventData
                            .optLong(RaftRealtimeNotifyContract.KeyPresenceTransportEpoch, 0L)
                            .takeIf { it > 0L },
                )
            }
        if (!accepted) return
        onAccepted(grant, event)
        if (event is ServerMembershipRemoved || event is ServerDeleted) {
            onServerAccessLost(grant)
        }
        RealtimeCursorPolicy.appliedSeqForEvent(event)
            .takeIf { it > 0L }
            ?.let { appliedSeq ->
                nativeHost.advanceCursor(serverId, appliedSeq, grant)
            }
        if (event is ServerMembershipRemoved || event is ServerDeleted) {
            nativeHost.disconnect(
                serverId,
                if (event is ServerDeleted) {
                    GeneratedRealtimeContract.DisconnectReason.ServerDeleted
                } else {
                    GeneratedRealtimeContract.DisconnectReason.ServerMembershipRemoved
                },
            )
        }
    }

    private fun decode(eventData: JsonObject): RealtimeEvent? {
        val eventName = eventData.processEventName()
        val rawPayload = eventData.optString(RaftRealtimeNotifyContract.KeyRawPayload).trim()
        if (eventName.isEmpty() || rawPayload.isEmpty()) {
            reportRealtimeEventDropped(
                eventName = eventName,
                reason = if (eventName.isEmpty()) "envelope_no_event_name" else "envelope_no_payload",
                keys = eventData.keys,
                diagnostics = diagnostics,
            )
            return null
        }
        // A null here was already reported by the mapper (`realtime_event_dropped … reason=decode|unmapped`).
        return mapper.map(eventName, rawPayload)
    }

    private fun JsonObject.processEventName(): String =
        optString(RaftRealtimeNotifyContract.KeyEventName).trim()
}

@RaftCoreInternalApi interface ProcessRealtimeNativeHost {
    fun reconcile(
        authority: RealtimeScopeAuthority?,
        desired: build.raft.app.data.realtime.RealtimeProcessDesiredSession?,
        fallbackSocketUrl: String,
        multiSession: Boolean,
    )

    fun advanceCursor(serverId: String, appliedSeq: Long, grant: RealtimeGrantRecord)

    fun disconnect(serverId: String, reason: String)
}

@RaftCoreInternalApi class BridgeProcessRealtimeNativeHost(
    private val bridge: HostRealtimeCapability,
) : ProcessRealtimeNativeHost {
    override fun reconcile(
        authority: RealtimeScopeAuthority?,
        desired: build.raft.app.data.realtime.RealtimeProcessDesiredSession?,
        fallbackSocketUrl: String,
        multiSession: Boolean,
    ) {
        bridge.realtimeReconcile(
            serverIds = desired?.serverIds.orEmpty(),
            accessToken = desired?.accessToken.orEmpty(),
            environmentId = desired?.environmentId.orEmpty(),
            socketUrl = desired?.socketUrl ?: fallbackSocketUrl,
            forceReconnect = false,
            disconnectReason = GeneratedRealtimeContract.DisconnectReason.AuthInvalid,
            authorityScopeLeaseId = authority?.witness?.scopeLeaseId.orEmpty(),
            authorityPrincipalId = authority?.witness?.principalId.orEmpty(),
            authorityAuthGeneration = authority?.witness?.authGeneration ?: 0L,
            authorityConnectionFamilyId = authority?.witness?.connectionFamilyId.orEmpty(),
            multiSession = multiSession,
        )
    }

    override fun advanceCursor(serverId: String, appliedSeq: Long, grant: RealtimeGrantRecord) {
        bridge.realtimeCursorAdvance(
            serverId = serverId,
            appliedSeq = appliedSeq,
            authorityScopeLeaseId = grant.scopeLeaseId,
            authorityPrincipalId = grant.principalId,
            authorityAuthGeneration = grant.authGeneration,
            authorityConnectionFamilyId = grant.connectionFamilyId,
        )
    }

    override fun disconnect(serverId: String, reason: String) {
        bridge.realtimeDisconnect(
            reason = reason,
            serverId = serverId,
            shellInstanceId = "process-realtime-host-owner",
            explicitClose = true,
        )
    }
}

private fun JsonObject.processRealtimeWitnessOrNull(): RealtimeConnectionWitness? {
    val scopeLeaseId = optString(RaftRealtimeNotifyContract.KeyAuthorityScopeLeaseId).trim()
    val principalId = optString(RaftRealtimeNotifyContract.KeyAuthorityPrincipalId).trim()
    val authGeneration = optLong(RaftRealtimeNotifyContract.KeyAuthorityAuthGeneration, 0L)
    val connectionFamilyId = optString(RaftRealtimeNotifyContract.KeyAuthorityConnectionFamilyId).trim()
    if (scopeLeaseId.isEmpty() || principalId.isEmpty() || authGeneration <= 0L || connectionFamilyId.isEmpty()) {
        return null
    }
    return RealtimeConnectionWitness(
        scopeLeaseId = scopeLeaseId,
        principalId = principalId,
        authGeneration = authGeneration,
        connectionFamilyId = connectionFamilyId,
    )
}

private fun RealtimeEvent.serverIdHint(): ServerId? =
    when (this) {
        is RealtimeRefreshRequired -> serverId
        is ServerMembershipRemoved -> serverId
        is ServerDeleted -> serverId
        is ServerPlanUpdated -> serverId
        is ServerFeaturesChanged -> serverId
        is ActivityChanged -> serverId
        is ActivityDoneUpdated -> serverId
        is build.raft.app.model.ActivityPinsUpdated -> serverId
        is build.raft.app.model.ToAnswerChanged -> serverId
        is build.raft.app.model.JointInvitesChanged -> serverId
        is build.raft.app.model.PermissionUpdatesChanged -> serverId
        is build.raft.app.model.SeatJoinBlocksChanged -> serverId
        is build.raft.app.model.RailPlacesUpdated -> serverId
        is build.raft.app.model.MobilePlacesUpdated -> serverId
        is build.raft.app.model.RailPlacesAppsChanged -> serverId
        is ServerAppearanceUpdated -> serverId
        is build.raft.app.model.UserProfileUpdated -> serverId
        else -> null
    }
