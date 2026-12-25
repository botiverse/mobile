package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentAttention
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentMigrationUpdated
import build.raft.app.model.AgentReadiness
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Shared detail kind for a server-paused agent after terminal failures (`OWN_OFFLINE_DETAIL_KINDS`,
 * botiverse/slock `utils/agentBlockedState.ts`).
 */
@RaftCoreInternalApi const val AgentActivityDetailKindTerminalFailurePaused = "terminal_failure_paused"

/**
 * Web `keepsOwnOfflineWords` (`utils/agentBlockedState.ts`, slock#19917): offline states whose
 * own words stay visible even while the Computer is offline or the agent is moving — a person
 * must start it manually.
 */
@RaftCoreInternalApi fun keepsOwnOfflineWords(detailKind: String?): Boolean =
    when (detailKind?.trim()) {
        AgentActivityDetailKindWakeCrashLoopBlocked,
        AgentActivityDetailKindTerminalFailurePaused -> true
        else -> false
    }

/** English fallback label for a moving agent (web `enFallback["activity.status.moving"]`). */
@RaftCoreInternalApi const val MovingAgentStatusLabel = "Moving"

/**
 * Result of applying one `agent:migration-updated` event in [AgentMovingTracker.takeMoveEvent]:
 * - [moving] == `true`: agent is now moving.
 * - [moving] == `false`: a move this session had seen running has now ended/canceled.
 * - [moving] == `null`: a move this session never saw running has ended/canceled — caller must
 *   re-read `GET /api/agents/:id` and settle via [AgentMovingTracker.settleMove] because another
 *   move may already be running.
 */
@RaftCoreInternalApi data class AgentMoveEventDecision(
    val serverId: String,
    val agentId: String,
    val moving: Boolean?,
)

/**
 * Tracks per-agent migration move events (`agent:migration-updated`) and reconciles them against
 * overlapping REST `/agents` and `/agents/:id` answers (web `packages/web/src/store/agentMoving.ts`,
 * botiverse/slock #19917):
 * - Events older than the latest revision seen for the same `migrationRef` are ignored.
 * - A running move marks all other refs for the same agent non-moving (one move at a time).
 * - Late terminal/cancel events for a ref already known non-moving never touch another running move.
 * - An in-flight list/detail response captured at `since = moveEventsSoFar()` never undoes a newer
 *   event; any later response IS believed so a missed socket push never leaves a row stuck.
 */
@RaftCoreInternalApi class AgentMovingTracker {
    private data class MoveRefEntry(
        val revision: Int,
        var moving: Boolean,
    )

    private data class SeenMoves(
        val moves: MutableMap<String, MoveRefEntry> = linkedMapOf(),
        var moving: Boolean? = null,
        var seq: Long = 0L,
    )

    private val lock = SynchronizedObject()
    private val seenByKey = mutableMapOf<Pair<String, String>, SeenMoves>()
    private var eventsTaken: Long = 0L

    /** Pass to [withMovesSince] / [settleMove] with the answer of a request started now. */
    fun moveEventsSoFar(): Long = synchronized(lock) { eventsTaken }

    fun takeMoveEvent(
        serverId: String,
        event: AgentMigrationUpdated,
    ): AgentMoveEventDecision? {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        val cleanAgent = event.agentId.value.trim().takeIf { it.isNotEmpty() } ?: return null
        val cleanRef = event.migrationRef.trim().takeIf { it.isNotEmpty() } ?: return null
        if (event.revision <= 0 || !isKnownAgentMigrationState(event.state)) return null
        val moving = isMovingMigrationState(event.state)
        return synchronized(lock) {
            val key = cleanServer to cleanAgent
            val seen = seenByKey.getOrPut(key) { SeenMoves() }
            val known = seen.moves[cleanRef]
            if (known != null && known.revision > event.revision) return@synchronized null
            // An agent makes one move at a time: a running one means the others are over.
            if (moving) {
                seen.moves.values.forEach { it.moving = false }
            }
            seen.moves[cleanRef] = MoveRefEntry(revision = event.revision, moving = moving)
            if (!moving && known != null && !known.moving) return@synchronized null
            seen.moving =
                when {
                    moving -> true
                    known != null -> false
                    else -> null
                }
            seen.seq = ++eventsTaken
            AgentMoveEventDecision(
                serverId = cleanServer,
                agentId = cleanAgent,
                moving = seen.moving,
            )
        }
    }

    /** The agent's record, requested after [since], settles what an unknown-ref end left open (`moving == null`). */
    fun settleMove(
        serverId: String,
        agentId: String,
        moving: Boolean,
        since: Long,
    ) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanAgent = agentId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            val seen = seenByKey[cleanServer to cleanAgent] ?: return
            if (seen.moving == null && seen.seq <= since) {
                seen.moving = moving
            }
        }
    }

    /**
     * Overlays events taken after [since] onto [members] returned by a REST fetch that started at
     * [since], so an answer already on its way never undoes a newer event.
     */
    fun withMovesSince(
        serverId: String,
        members: List<MemberProfile>,
        since: Long,
    ): List<MemberProfile> {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return members
        if (members.isEmpty()) return members
        return synchronized(lock) {
            if (eventsTaken == since) return@synchronized members
            var changed = false
            val updated =
                members.map { member ->
                    if (member.kind != MemberKind.Agent) {
                        member
                    } else {
                        val seen = seenByKey[cleanServer to member.id.value.trim()]
                        val override = seen?.takeIf { it.seq > since }?.moving
                        if (override != null && member.agentMoving != override) {
                            changed = true
                            member.copy(agentMoving = override)
                        } else {
                            member
                        }
                    }
                }
            if (changed) updated else members
        }
    }

    fun withMoveSince(
        serverId: String,
        member: MemberProfile,
        since: Long,
    ): MemberProfile {
        if (member.kind != MemberKind.Agent) return member
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return member
        return synchronized(lock) {
            if (eventsTaken == since) return@synchronized member
            val seen = seenByKey[cleanServer to member.id.value.trim()]
            val override = seen?.takeIf { it.seq > since }?.moving
            if (override != null && member.agentMoving != override) member.copy(agentMoving = override) else member
        }
    }

    fun clear(serverId: String? = null) {
        synchronized(lock) {
            if (serverId == null) {
                seenByKey.clear()
            } else {
                val cleanServer = serverId.trim()
                seenByKey.keys.removeAll { it.first == cleanServer }
            }
        }
    }
}

/** Whether [this] server-composed readiness marks the agent's Computer offline (`computer_offline`). */
@RaftCoreInternalApi fun AgentReadiness?.isComputerOfflineBlocked(): Boolean =
    this != null && state == "blocked" && primary?.code == "computer_offline"

/**
 * Web `movingDisplay` (`store/agentMoving.ts`, botiverse/slock #19917):
 * whether an agent's status reads "Moving" (on the busy light) in place of idle, offline, or no
 * state yet. What the agent is doing itself (`Working`, `Thinking`, `Error`, running Workers)
 * comes first (a two-pass move copies ahead while it still works), and so does any state that
 * needs a person (blocked, offline Computer, attention, held delivery/credential, sign-in needed,
 * paused wakes).
 */
@RaftCoreInternalApi fun isAgentMovingDisplay(
    agentMoving: Boolean,
    status: AgentStatus?,
    external: Boolean,
    appBot: Boolean,
    deleted: Boolean,
    paused: Boolean,
    blocked: AgentBlockedState?,
    attention: AgentAttention?,
    detailKind: String?,
    runningWorkers: Int?,
    deliveryHold: AgentDeliveryHold?,
    credentialHold: AgentCredentialHoldReason?,
    raftCredentialRefused: Boolean,
    runtimeSignInNeeded: Boolean,
    heldByOfflineComputer: Boolean = false,
): Boolean {
    if (!agentMoving || external || appBot || deleted || paused) return false
    if (blocked != null || heldByOfflineComputer || attention != null || normalizeAgentRunningWorkers(runningWorkers) != null) return false
    if (status != null && status != AgentStatus.Online && status != AgentStatus.Idle && status != AgentStatus.Offline && status != AgentStatus.Disconnected) {
        return false
    }
    if (keepsOwnOfflineWords(detailKind)) return false
    val isOnline = status == AgentStatus.Online || status == AgentStatus.Idle
    if (isOnline && (deliveryHold != null || credentialHold != null || raftCredentialRefused)) return false
    if (runtimeSignInNeeded) return false
    return true
}
