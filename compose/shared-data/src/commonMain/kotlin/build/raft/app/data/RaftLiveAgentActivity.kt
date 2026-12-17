package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.AgentStatus
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/**
 * An agent of the current server that its presence fact says is thinking or working right now
 * (the input of the Web's `liveAgentActivityStore`): its id, name and face from the server's
 * member directory.
 */
data class RaftWorkingAgent(
    val agentId: String,
    val name: String,
    val avatarWireValue: String?,
    val status: AgentStatus,
    /** Positive count when this entry comes from `workerBusyAgentsFlow` (botiverse/slock #16819). */
    val runningWorkers: Int = 0,
    /** True when the viewer (peer or Guest, slock #17190) sees Workers as presence-only. */
    val runningWorkersPresenceOnly: Boolean = false,
)

/**
 * One row of "Working now" (Web `LiveAgentActivityItem`, raft-design people-and-agents/working-agents.md):
 * an agent at work, in the order the agents started. [idleSince] is set while it has gone idle and
 * is still listed for [RaftLiveAgentIdleGraceMillis] in case it picks up again.
 *
 * Parity with `botiverse/slock#19329`: a working/thinking row stays until a later state settles it
 * (idle, online, offline, or removed from `/agents`). A 90 s timer cannot stand in for that state
 * because the server treats unchanged 60 s daemon heartbeats as replays and does not rebroadcast
 * them, so an agent busy in one long tool call would drop off while the sidebar still says working.
 */
data class RaftLiveAgentActivityItem(
    val agentId: String,
    val name: String,
    val avatarWireValue: String?,
    val status: AgentStatus,
    val startedAt: Long,
    val idleSince: Long? = null,
    /** Positive count when this workspace-summary row represents an agent busy only through its Workers (#16819). */
    val runningWorkers: Int = 0,
    /** True when the viewer (peer or Guest, slock #17190) sees Workers as presence-only. */
    val runningWorkersPresenceOnly: Boolean = false,
)

/**
 * Web `LIVE_AGENT_IDLE_GRACE_MS`: an agent that goes idle stays listed this long. Agents go idle
 * between steps and pick up again a moment later; without the grace their faces would leave and
 * come back many times a minute (DS: "faces change only when someone starts or stops").
 */
const val RaftLiveAgentIdleGraceMillis: Long = 5_000L

/** Thinking and working are "at work" (Web `isLiveWorkActivity`); every other state settles the agent. */
@RaftCoreInternalApi fun AgentStatus?.isLiveWork(): Boolean = this == AgentStatus.Working || this == AgentStatus.Thinking

/**
 * The next "Working now" list (Web `applyStatusActivityEvent` + `settleLiveAgentActivityNotWorking`,
 * `botiverse/slock#19329`):
 * - an agent still at work keeps its row and its place, with its latest name, face and state;
 * - an agent no longer at work (idle/online/offline, or dropped on `/agents` reload) stays for the
 *   idle grace, then leaves;
 * - an agent that starts is added at the end, so the stack changes only when someone starts or stops;
 * - an agent picking up again within the grace keeps its place.
 */
fun reduceLiveAgentActivity(
    previous: List<RaftLiveAgentActivityItem>,
    working: List<RaftWorkingAgent>,
    now: Long,
): List<RaftLiveAgentActivityItem> {
    val workingById = working.filter { it.status.isLiveWork() }.associateBy { it.agentId }
    val kept =
        previous.mapNotNull { item ->
            val agent = workingById[item.agentId]
            when {
                agent != null ->
                    item.copy(
                        name = agent.name,
                        avatarWireValue = agent.avatarWireValue,
                        status = agent.status,
                        idleSince = null,
                    )
                item.idleSince == null -> item.copy(idleSince = now)
                now - item.idleSince < RaftLiveAgentIdleGraceMillis -> item
                else -> null
            }
        }
    val listed = kept.mapTo(HashSet()) { it.agentId }
    val started =
        workingById.values
            .filter { it.agentId !in listed }
            .map { agent ->
                RaftLiveAgentActivityItem(
                    agentId = agent.agentId,
                    name = agent.name,
                    avatarWireValue = agent.avatarWireValue,
                    status = agent.status,
                    startedAt = now,
                )
            }
    return kept + started
}

/**
 * When [this] row leaves on its own (Web `liveAgentActivityExpiry`, `botiverse/slock#19329`):
 * only when its idle grace runs out; null while at work.
 */
private fun RaftLiveAgentActivityItem.expiry(): Long? =
    idleSince?.let { it + RaftLiveAgentIdleGraceMillis }

/** Drops the rows whose idle grace has run out (Web `pruneExpiredLiveAgentActivityItems`). */
fun pruneLiveAgentActivity(items: List<RaftLiveAgentActivityItem>, now: Long): List<RaftLiveAgentActivityItem> =
    items.filter { item -> item.expiry()?.let { now < it } ?: true }

/** When the next row leaves on its own; null when no row will (Web `nextLiveAgentActivityExpiry`). */
fun nextLiveAgentActivityExpiry(items: List<RaftLiveAgentActivityItem>): Long? =
    items.mapNotNull { it.expiry() }.minOrNull()

/**
 * "Working now" timeline over authoritative presence facts: working/thinking rows stay until a
 * later presence/roster update settles them, and idle rows leave when [RaftLiveAgentIdleGraceMillis]
 * runs out.
 */
@RaftCoreInternalApi class LiveAgentActivityTimeline {
    var items: List<RaftLiveAgentActivityItem> = emptyList()
        private set

    fun apply(working: List<RaftWorkingAgent>, now: Long): List<RaftLiveAgentActivityItem> {
        prune(now)
        items = reduceLiveAgentActivity(items, working, now)
        return items
    }

    fun prune(now: Long): List<RaftLiveAgentActivityItem> {
        items = pruneLiveAgentActivity(items, now)
        return items
    }
}

/**
 * "Working now" over [working] (the server's agents at work): each change goes through
 * [LiveAgentActivityTimeline.apply], and an idle row is pruned when its idle grace runs out.
 */
@RaftCoreInternalApi fun liveAgentActivityFlow(
    working: Flow<List<RaftWorkingAgent>>,
    now: () -> Long = ::defaultNowMillis,
): Flow<List<RaftLiveAgentActivityItem>> =
    channelFlow {
        val timeline = LiveAgentActivityTimeline()
        working.collectLatest { agents ->
            send(timeline.apply(agents, now()))
            while (true) {
                val expiry = nextLiveAgentActivityExpiry(timeline.items) ?: break
                // The Web prunes 50ms after the moment too.
                delay((expiry - now()).coerceAtLeast(0L) + 50L)
                send(timeline.prune(now()))
            }
        }
    }.distinctUntilChanged()

/**
 * Web `useWorkingNowItems` (botiverse/slock #16819): combines the own-work live rows with agents
 * busy only through their Workers that are not already listed. Used ONLY for the workspace
 * "Working now" summary/popover — never for a channel's "working here" line.
 */
@RaftCoreInternalApi fun mergeWorkingNowWithWorkerBusy(
    liveItems: List<RaftLiveAgentActivityItem>,
    workerBusy: List<RaftWorkingAgent>,
): List<RaftLiveAgentActivityItem> {
    if (workerBusy.isEmpty()) return liveItems
    val listed = liveItems.mapTo(HashSet()) { it.agentId }
    val extra =
        workerBusy.mapNotNull { agent ->
            val count = normalizeAgentRunningWorkers(agent.runningWorkers) ?: return@mapNotNull null
            if (agent.agentId in listed) return@mapNotNull null
            RaftLiveAgentActivityItem(
                agentId = agent.agentId,
                name = agent.name,
                avatarWireValue = agent.avatarWireValue,
                status = AgentStatus.Online,
                startedAt = 0L,
                runningWorkers = if (agent.runningWorkersPresenceOnly) 1 else count,
                runningWorkersPresenceOnly = agent.runningWorkersPresenceOnly,
            )
        }
    return if (extra.isEmpty()) liveItems else liveItems + extra
}

/**
 * Who is working right now, per server (Web `liveAgentActivityStore`), for the summary at the top
 * of the window and on the Home bar. Shared by every surface that shows it, so the order the
 * agents started in survives a page being rebuilt. Reads only what the app already has: the
 * server's presence facts (`agent:activity_state`, `agent:activity`) and its member directory.
 */
class SharedLiveAgentActivityStore @RaftCoreInternalApi constructor(
    private val scope: CoroutineScope,
    private val workingAgents: (serverId: String) -> Flow<List<RaftWorkingAgent>>,
    private val workerBusyAgents: (serverId: String) -> Flow<List<RaftWorkingAgent>> = { flowOf(emptyList()) },
    private val now: () -> Long = ::defaultNowMillis,
) {
    private val lock = SynchronizedObject()
    private val flows = mutableMapOf<String, StateFlow<List<RaftLiveAgentActivityItem>>>()
    private val workspaceFlows = mutableMapOf<String, StateFlow<List<RaftLiveAgentActivityItem>>>()

    /** Agents whose own status is thinking or working (used by channel "working here"). */
    fun itemsFlow(serverId: String): StateFlow<List<RaftLiveAgentActivityItem>> {
        val key = serverId.trim()
        return synchronized(lock) {
            flows.getOrPut(key) {
                liveAgentActivityFlow(workingAgents(key), now)
                    // A page swap keeps the list (and its order); nobody watching for a while drops it.
                    .stateIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 30_000L), emptyList())
            }
        }
    }

    /**
     * Workspace "Working now" summary and popover (Web `useWorkingNowItems`, #16819): own-work
     * live rows plus agents busy only through their Workers.
     */
    fun workspaceItemsFlow(serverId: String): StateFlow<List<RaftLiveAgentActivityItem>> {
        val key = serverId.trim()
        return synchronized(lock) {
            workspaceFlows.getOrPut(key) {
                combine(itemsFlow(key), workerBusyAgents(key)) { liveItems, workerBusy ->
                    mergeWorkingNowWithWorkerBusy(liveItems, workerBusy)
                }
                    .distinctUntilChanged()
                    .stateIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 30_000L), emptyList())
            }
        }
    }
}
