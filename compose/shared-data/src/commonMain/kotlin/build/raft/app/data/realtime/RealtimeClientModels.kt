package build.raft.app.data.realtime

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId

data class RealtimeAuth(
    val token: String,
    val serverId: ServerId
)

data class RealtimeConnectionWitnessToken(
    val scopeLeaseId: String,
    val principalId: String,
    val authGeneration: Long,
    val connectionFamilyId: String,
)

val UnboundRealtimeConnectionWitnessToken =
    RealtimeConnectionWitnessToken(
        scopeLeaseId = "",
        principalId = "",
        authGeneration = 0L,
        connectionFamilyId = "",
    )

data class RealtimeSocketConnectionContext(
    val serverId: ServerId,
    val witness: RealtimeConnectionWitnessToken,
)

data class RealtimeConnectRequest(
    val auth: RealtimeAuth,
    val lastSeq: Long = 0,
    val witness: RealtimeConnectionWitnessToken = UnboundRealtimeConnectionWitnessToken,
    /**
     * Sync Core Step 0 (`dm:@artin:#190`): optional parked sync horizon paired with [lastSeq]
     * from an earlier connection to the same `(principalId, serverId)` so returning to a server
     * resumes incrementally with `sync:resume(lastSeq, sinceHorizon)` instead of cold-fetching.
     */
    val horizon: String? = null,
)

data class RealtimeChannelGap(
    val channelId: ChannelId,
    val sinceSeq: Long
)

data class RealtimeResumeRequest(
    val lastSeq: Long,
    val channelGaps: List<RealtimeChannelGap> = emptyList(),
    /** The held sync horizon, as text ([RealtimeSyncHorizon]); omitted when none is held. */
    val sinceHorizon: String? = null,
    /** Promises the server that `hasMore: true` triggers a visible-scope refresh instead of paging (`slock#18449`). */
    val catchUp: String? = RealtimeSyncHorizon.CatchUpRefreshValue,
    /**
     * Held server message IDs to probe for in-place changes (`slock#19142` / `#19146`), gated behind
     * `mobile_sync_resume_refresh_v0`. Only ever serialized when [sinceHorizon] is non-null and
     * the list is non-empty (at most [RealtimeSyncHorizon.RefreshIdsCap]).
     */
    val refreshIds: List<String> = emptyList(),
) {
    fun toWireMap(): Map<String, Any> =
        buildMap {
            put("lastSeq", lastSeq)
            sinceHorizon?.let { put(RealtimeSyncHorizon.SinceHorizonKey, it) }
            if (sinceHorizon != null && refreshIds.isNotEmpty()) {
                put(RealtimeSyncHorizon.RefreshIdsKey, refreshIds)
            }
            catchUp?.let { put(RealtimeSyncHorizon.CatchUpKey, it) }
            if (channelGaps.isNotEmpty()) {
                put(
                    "channelGaps",
                    channelGaps.map { gap ->
                        mapOf(
                            "channelId" to gap.channelId.value,
                            "sinceSeq" to gap.sinceSeq
                        )
                    }
                )
            }
        }
}

sealed interface RealtimeConnectionState {
    data object Disconnected : RealtimeConnectionState
    data object Connecting : RealtimeConnectionState
    data object Connected : RealtimeConnectionState
    data object RoomsJoined : RealtimeConnectionState
    data class Failed(val reason: String) : RealtimeConnectionState
}
