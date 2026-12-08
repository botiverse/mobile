package build.raft.app.data.realtime

import build.raft.app.data.PUSH_DELIVERY_STATUS_MAX_AGE_MILLIS
import build.raft.app.data.RaftPushDeliveryStatus
import build.raft.app.data.normalizedPushEnvironmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.Message
import build.raft.app.model.MessageNew
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerId

object RaftRealtimeNotifyContract {
    const val EventName = GeneratedRealtimeContract.Notify.EventName

    /**
     * task #354: raw server realtime events (the potentially multi-MiB
     * fanout) travel on this dedicated topic to the single canonical
     * AppShell/store ingest listener only. Page surfaces keep observing
     * [EventName] for the small lifecycle/action signals, so a large event
     * is decoded exactly once instead of once per open page (the Kuikly
     * bridge parses per listener). Only the Android host publishes here;
     * iOS ingress keeps posting raw events on [EventName].
     */
    const val RawIngestEventName = GeneratedRealtimeContract.Notify.EventName + ".rawIngest"
    const val RoomsEventName = GeneratedRealtimeContract.Notify.RoomsEventName
    const val ActionJoinChannel = GeneratedRealtimeContract.RoomAction.JoinChannel
    const val ActionLeaveChannel = GeneratedRealtimeContract.RoomAction.LeaveChannel
    const val ActionRejoinChannel = GeneratedRealtimeContract.RoomAction.RejoinChannel

    /**
     * Shared [build.raft.app.data.AgentActivitySubscriptions] asks the host to emit
     * `agent:activity:subscribe` / `agent:activity:unsubscribe` `{ agentIds }` on [KeyServerId]'s socket.
     * [KeyAgentIds] is a JSON array of at most `RealtimeSocketEvents.AgentActivitySubscribeMaxIds` ids.
     */
    const val ActionAgentActivitySubscribe = GeneratedRealtimeContract.RoomAction.AgentActivitySubscribe
    const val ActionAgentActivityUnsubscribe = GeneratedRealtimeContract.RoomAction.AgentActivityUnsubscribe
    const val KeyAgentIds = "agentIds"
    /**
     * Per-visible-scope heartbeat seq registration (botiverse/slock #18418): tells the host to emit
     * `heartbeat:scopes` `{ channelIds }` on [KeyServerId]'s socket (at most
     * `RealtimeSocketEvents.HeartbeatScopesMaxIds` ids; may be empty when no conversation is visible).
     */
    const val ActionHeartbeatScopes = GeneratedRealtimeContract.RoomAction.HeartbeatScopes
    const val KeyChannelIds = "channelIds"
    const val KeyAction = GeneratedRealtimeContract.PayloadKey.Action
    const val KeyChannelId = GeneratedRealtimeContract.PayloadKey.ChannelId
    const val KeyServerId = GeneratedRealtimeContract.PayloadKey.ServerId
    const val KeyEventName = GeneratedRealtimeContract.PayloadKey.EventName
    const val KeyRawPayload = GeneratedRealtimeContract.PayloadKey.RawPayload
    const val KeyAuthorityScopeLeaseId = "authorityScopeLeaseId"
    const val KeyAuthorityPrincipalId = "authorityPrincipalId"
    const val KeyAuthorityAuthGeneration = "authorityAuthGeneration"
    const val KeyAuthorityConnectionFamilyId = "authorityConnectionFamilyId"
    const val ActionPresenceTransportConnected = "presenceTransportConnected"
    /**
     * The server sent `rooms:joined` on the socket of [KeyPresenceTransportEpoch]: it has (re)subscribed that
     * connection to all of its rooms, so frames of that epoch from here on cover every joined room.
     */
    const val ActionRealtimeRoomsJoined = "realtimeRoomsJoined"

    /**
     * Task #14c: the server acknowledged a `join:channel` for [KeyChannelId] on the socket of
     * [KeyPresenceTransportEpoch] (`channel:joined`: that socket is now in `channel:<id>`). Posted by the host
     * with the socket's own epoch, like [ActionRealtimeRoomsJoined].
     */
    const val ActionRealtimeChannelJoined = "realtimeChannelJoined"

    /** Task #14c: the server refused a `join:channel` for [KeyChannelId] (`channel:join_denied`) on that socket. */
    const val ActionRealtimeChannelJoinDenied = "realtimeChannelJoinDenied"
    const val KeyPresenceTransportEpoch = "presenceTransportEpoch"
    const val ActionAppLifecycle = "appLifecycle"
    const val ActionAuthRefreshRequired = "authRefreshRequired"
    const val LifecycleVisibleResume = "resume"
    const val LifecycleVisibleShow = "show"
    const val LifecycleHiddenPause = "pause"
    const val LifecycleHidden = "hide"
    const val LifecycleHiddenKeepAlive = "hide_keep_alive"
    const val KeyLifecycleEvent = "event"
    const val KeyForegroundEpoch = "foregroundEpoch"
    const val KeyPageName = "pageName"
    const val KeyShellInstanceId = "shellInstanceId"
}

object RaftRealtimeRoomJoinedChannelAction {
    const val None = "none"
    const val Join = "join"
    const val Rejoin = "rejoin"
    const val Leave = "leave"
}

data class RaftRealtimeOwnedSession(
    val serverId: ServerId,
    val accessToken: String,
    val lastSeq: Long,
    val epoch: String = DefaultMessageSeqEpoch
)

data class RaftRealtimeConnectPlan(
    val sessionChanged: Boolean,
    val resumeSeq: Long,
    val epoch: String,
    val rebaseline: Boolean = false
)

class RaftRealtimeAppScopeState {
    private val joinedChannels = linkedSetOf<ChannelId>()
    /**
     * Sync Core Step 0 (`dm:@artin:#190`): bounded LRU of `(serverId -> appliedLastSeq)` retained
     * across same-principal server switches so returning to a visited server runs incremental
     * `sync:resume` instead of resetting to 0. Strictly cleared on principal change or session end.
     */
    private val savedSeqByServer = LinkedHashMap<ServerId, Long>()

    var serverId: ServerId? = null
        private set
    var accessToken: String? = null
        private set
    var lastSeq: Long = 0L
        private set
    var epoch: String = DefaultMessageSeqEpoch
        private set

    private var sessionKey: String? = null
    private var principalId: String? = null
    private var epochGeneration: Long = 0L

    val joinedChannelCount: Int
        get() = joinedChannels.size

    fun ownedSession(): RaftRealtimeOwnedSession? {
        val ownedServerId = serverId ?: return null
        val ownedAccessToken = accessToken?.takeIf { it.isNotBlank() } ?: return null
        return RaftRealtimeOwnedSession(
            serverId = ownedServerId,
            accessToken = ownedAccessToken,
            lastSeq = lastSeq,
            epoch = epoch
        )
    }

    fun isSameSession(serverId: ServerId, accessToken: String): Boolean =
        this.serverId == serverId && sessionKey == sessionKey(accessToken, serverId)

    fun prepareConnect(
        serverId: ServerId,
        accessToken: String,
        requestedLastSeq: Long,
        rebaseline: Boolean = false,
        principalId: String = "",
    ): RaftRealtimeConnectPlan {
        val cleanPrincipalId = principalId.trim().takeIf { it.isNotBlank() }
        val nextSessionKey = sessionKey(accessToken, serverId)
        val principalChanged =
            this.principalId != null && cleanPrincipalId != null && this.principalId != cleanPrincipalId
        val sameKnownPrincipal =
            this.principalId != null && cleanPrincipalId != null && this.principalId == cleanPrincipalId
        val serverChanged = this.serverId != null && this.serverId != serverId
        val sessionChanged =
            when {
                serverChanged -> true
                principalChanged -> true
                this.principalId != null && cleanPrincipalId != null -> false
                else -> sessionKey != null && sessionKey != nextSessionKey
            }
        if (principalChanged) {
            savedSeqByServer.clear()
        }
        if (sameKnownPrincipal && serverChanged) {
            this.serverId?.let { outgoing ->
                if (lastSeq > 0L) rememberServerSeq(outgoing, lastSeq)
            }
        }
        if (rebaseline) {
            savedSeqByServer.remove(serverId)
        }
        if (sessionChanged) {
            lastSeq = 0L
            joinedChannels.clear()
        }
        if (sessionChanged || rebaseline) {
            epoch = nextEpoch()
            lastSeq = 0L
        }
        val restoredServerSeq =
            if (sameKnownPrincipal && serverChanged && !rebaseline) {
                savedSeqByServer[serverId] ?: 0L
            } else {
                0L
            }
        val resumeSeq =
            when {
                rebaseline -> 0L
                sessionChanged && sameKnownPrincipal && serverChanged ->
                    maxOf(requestedLastSeq.coerceAtLeast(0L), restoredServerSeq)
                sessionChanged -> 0L
                else -> maxOf(requestedLastSeq.coerceAtLeast(0L), lastSeq)
            }
        sessionKey = nextSessionKey
        this.principalId = cleanPrincipalId ?: if (sessionChanged) null else this.principalId
        this.serverId = serverId
        this.accessToken = accessToken
        lastSeq = resumeSeq
        return RaftRealtimeConnectPlan(
            sessionChanged = sessionChanged,
            resumeSeq = resumeSeq,
            epoch = epoch,
            rebaseline = rebaseline || (sessionChanged && resumeSeq == 0L)
        )
    }

    fun updateFromEvent(event: RealtimeEvent) {
        lastSeq = RealtimeCursorPolicy.updateAppliedSeq(lastSeq, event)
    }

    fun advanceAppliedSeq(seq: Long) {
        val nextSeq = seq.takeIf { it > 0L } ?: return
        lastSeq = maxOf(lastSeq, nextSeq)
    }

    fun markChannelJoined(channelId: ChannelId): Boolean {
        if (channelId.value.isBlank()) return false
        return joinedChannels.add(channelId)
    }

    fun markChannelLeft(channelId: ChannelId): Boolean {
        if (channelId.value.isBlank()) return false
        return joinedChannels.remove(channelId)
    }

    fun resetForSessionEnd() {
        serverId = null
        accessToken = null
        sessionKey = null
        principalId = null
        lastSeq = 0L
        savedSeqByServer.clear()
        epoch = nextEpoch()
        joinedChannels.clear()
    }

    private fun rememberServerSeq(target: ServerId, seq: Long) {
        savedSeqByServer.remove(target)
        savedSeqByServer[target] = seq
        while (savedSeqByServer.size > MAX_RETAINED_SERVER_CURSORS) {
            val oldest = savedSeqByServer.entries.firstOrNull()?.key ?: break
            savedSeqByServer.remove(oldest)
        }
    }

    private fun sessionKey(accessToken: String, serverId: ServerId): String =
        "$accessToken|${serverId.value}"

    private fun nextEpoch(): String {
        epochGeneration += 1L
        // Session epochs are app-scope in-memory guards. They are deliberately
        // distinct from persisted cursor epochs and must not be compared across domains.
        return "session-generation-$epochGeneration"
    }

    private companion object {
        const val MAX_RETAINED_SERVER_CURSORS = 16
    }
}

object RaftRealtimeAppScopePolicy {
    const val SkipReasonRemotePushActive = "remote_push_active"

    fun isSessionEndDisconnectReason(reason: String): Boolean =
        reason in GeneratedRealtimeContract.DisconnectReason.SessionEnd

    /**
     * Server push already delivers [serverId]'s tray notifications to this device, so the background
     * realtime path must not post a second copy. True when the stored delivery-status answer belongs to
     * the current environment, signed-in user and installation, is at most
     * [PUSH_DELIVERY_STATUS_MAX_AGE_MILLIS] old at [nowMillis], and says `fcmActive` for [serverId].
     * A server running the unified contract always answers `fcmActive: true` (§3.1); an older one may
     * answer false (rollout switch off, FCM not configured), and then the local post is the only one.
     * No answer, an old answer, a missing server or any mismatch reads false (post locally): a
     * possible duplicate beats a missed notification.
     */
    fun isRemotePushActive(
        serverId: ServerId,
        environmentId: String?,
        currentUserId: String?,
        installationId: String?,
        deliveryStatus: RaftPushDeliveryStatus?,
        nowMillis: Long
    ): Boolean {
        val status = deliveryStatus ?: return false
        val server = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return false
        val environment = normalizedPushEnvironmentId(environmentId) ?: return false
        val userId = currentUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val installation = installationId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (normalizedPushEnvironmentId(status.environmentId) != environment) return false
        if (status.userId.trim() != userId || status.installationId.trim() != installation) return false
        // A clock that moved backwards makes the age negative: that is unknown too.
        if (nowMillis - status.fetchedAtMillis !in 0..PUSH_DELIVERY_STATUS_MAX_AGE_MILLIS) return false
        return status.fcmActiveByServer[server] == true
    }

    fun shouldPostBackgroundUnreadNotification(
        hasAttachedConsumers: Boolean,
        preferenceEnabled: Boolean,
        isAppInForeground: Boolean,
        remotePushActive: Boolean = false
    ): Boolean =
        !hasAttachedConsumers && preferenceEnabled && !isAppInForeground && !remotePushActive

    fun backgroundUnreadNotificationSkipReason(
        hasAttachedConsumers: Boolean,
        preferenceEnabled: Boolean,
        isAppInForeground: Boolean,
        remotePushActive: Boolean = false
    ): String =
        when {
            hasAttachedConsumers -> "foreground_consumer"
            isAppInForeground -> "app_foreground"
            !preferenceEnabled -> "preference_disabled"
            remotePushActive -> SkipReasonRemotePushActive
            else -> "unknown"
        }

    fun backgroundUnreadNotificationConversationKind(message: Message): ConversationKind? =
        when {
            message.parentMessageId != null || message.threadChannelId != null -> ConversationKind.Thread
            message.channelId != null -> ConversationKind.Channel
            else -> null
        }

    fun nativeRealtimeEventName(event: RealtimeEvent): String =
        when (event) {
            is DirectMessageCreated -> "direct_message_created"
            is MessageNew -> "message_new"
            else -> event::class.simpleName ?: "unknown"
        }
}
