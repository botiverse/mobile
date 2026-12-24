package build.raft.app.model

import kotlinx.serialization.Serializable

/**
 * What a running agent is waiting on right now: the `liveWait` carrier of `agent:activity`,
 * `GET /agents` and `GET /agents/:id` (shared `AgentLiveWaitSnapshot`, botiverse/slock #19834
 * 32964a7e36, packages/shared/src/index.ts). Read it through `SharedServerMembersStore.agentLiveWaitFlow`.
 *
 * It reaches every server member, so it holds tool names, counts, times and an opaque call id only,
 * never command text or a tool's input.
 *
 * Every `...AtMs` / `sinceMs` is on the server's clock, as is [serverNowMs] (when the server sent this).
 * [receivedAtMonotonicMs] is this device's monotonic clock at receipt, so an age is
 * `serverNowMs - start` plus the monotonic time since receipt; the device's wall clock is never used.
 */
@Serializable
data class AgentLiveWait(
    /** What the turn itself waits on; null after the turn, while it streams, or for a kind this app does not know. */
    val phase: AgentLiveWaitPhase? = null,
    /** False when the runtime cannot report sub-agents: then no count means "unknown", not 0. */
    val subagentsReported: Boolean,
    /** The runtime's own background work, during and after a turn. Raft Workers are not in it. */
    val background: AgentLiveWaitBackground? = null,
    /** The turn is over and only [background] is waited for. Older Computers never say so: false is not "in a turn". */
    val turnEnded: Boolean = false,
    val serverNowMs: Long,
    val receivedAtMonotonicMs: Long,
)

/** Shared `AgentLiveWaitPhase`; its kinds are additive-only. */
@Serializable
sealed interface AgentLiveWaitPhase {
    /** When the phase began (server clock). */
    val sinceMs: Long

    @Serializable
    data class Tool(
        /** Normalized tool name, e.g. `bash`. */
        val toolName: String,
        /** Shared `AgentActivityDetailKind`, kept as sent, e.g. `running_command`. */
        val toolDetailKind: String,
        /** Opaque id of the oldest open call; matches `AgentActivityRecentStep.callId` of the running turn. */
        val callId: String? = null,
        /** Start of the oldest open call. */
        override val sinceMs: Long,
        /** Open calls, at least 1. */
        val openCount: Int,
        /** The runtime does not report what a running call prints, so nothing may be said about its output. */
        val outputUnreported: Boolean = false,
        /** Since when the call printed nothing (sent from 60 s on); always null with [outputUnreported]. */
        val quietSinceMs: Long? = null,
    ) : AgentLiveWaitPhase

    @Serializable
    data class WaitingModel(override val sinceMs: Long) : AgentLiveWaitPhase

    @Serializable
    data class Compacting(override val sinceMs: Long) : AgentLiveWaitPhase

    @Serializable
    data class Retrying(override val sinceMs: Long) : AgentLiveWaitPhase
}

/** Shared `AgentLiveWaitBackground`: a bucket with nothing running is absent. */
@Serializable
data class AgentLiveWaitBackground(
    val subagents: AgentBackgroundTaskBucket? = null,
    val commands: AgentBackgroundTaskBucket? = null,
    val remoteTasks: AgentBackgroundTaskBucket? = null,
)

/** Shared `AgentBackgroundTaskBucket`. */
@Serializable
data class AgentBackgroundTaskBucket(
    val count: Int,
    /** Start of the oldest running task (server clock). */
    val oldestStartedAtMs: Long,
)

/**
 * The `liveWait` of one `GET /agents` answer, on its way from the parser to the presence registry.
 * All carriers are equal: the server stamps a new time on every answer, and that alone must not make
 * an unchanged roster look changed (republish, durable write). Never read it from a stored profile.
 */
class AgentLiveWaitReadBack(val liveWait: AgentLiveWait? = null) {
    override fun equals(other: Any?): Boolean = other is AgentLiveWaitReadBack

    override fun hashCode(): Int = 0
}
