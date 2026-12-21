package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.AgentStatus
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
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
 * runs out. An agent whose turn failed leaves at once ([clearFailed]).
 */
@RaftCoreInternalApi class LiveAgentActivityTimeline {
    var items: List<RaftLiveAgentActivityItem> = emptyList()
        private set

    private var working: List<RaftWorkingAgent> = emptyList()

    /**
     * Agents cleared by a failed turn while presence still said working, and when. The failure can
     * arrive before the agent's own "online", so that old "working" is not listed again until
     * presence settles, or for [RaftLiveAgentIdleGraceMillis] at most: an agent that still says
     * working by then really is.
     */
    private val failedAt = mutableMapOf<String, Long>()

    fun apply(working: List<RaftWorkingAgent>, now: Long): List<RaftLiveAgentActivityItem> {
        this.working = working
        return refresh(now)
    }

    /** Web `clearAgent` (botiverse/slock#19729): [agentId]'s turn failed, so its row skips the idle grace. */
    fun clearFailed(agentId: String, now: Long): List<RaftLiveAgentActivityItem> {
        items = items.filter { it.agentId != agentId }
        failedAt[agentId] = now
        return refresh(now)
    }

    /** The list at [now]: rows whose idle grace ran out leave, cleared agents still at work return. */
    fun refresh(now: Long): List<RaftLiveAgentActivityItem> {
        val atWork = working.filter { it.status.isLiveWork() }.mapTo(HashSet()) { it.agentId }
        failedAt.entries.removeAll { (agentId, at) -> agentId !in atWork || now - at >= RaftLiveAgentIdleGraceMillis }
        items = reduceLiveAgentActivity(pruneLiveAgentActivity(items, now), working.filter { it.agentId !in failedAt }, now)
        return items
    }

    /** When the list next changes on its own; null when it will not. */
    fun nextChangeAt(): Long? =
        listOfNotNull(
            nextLiveAgentActivityExpiry(items),
            failedAt.values.minOrNull()?.let { it + RaftLiveAgentIdleGraceMillis },
        ).minOrNull()
}

/**
 * "Working now" over [working] (the server's agents at work): each change goes through
 * [LiveAgentActivityTimeline.apply], each agent in [failed] through
 * [LiveAgentActivityTimeline.clearFailed], and an idle row is pruned when its idle grace runs out.
 */
@RaftCoreInternalApi fun liveAgentActivityFlow(
    working: Flow<List<RaftWorkingAgent>>,
    failed: Flow<String> = emptyFlow(),
    now: () -> Long = ::defaultNowMillis,
): Flow<List<RaftLiveAgentActivityItem>> =
    channelFlow {
        val timeline = LiveAgentActivityTimeline()
        merge(
            working.map { agents -> { timeline.apply(agents, now()) } },
            failed.map { agentId -> { timeline.clearFailed(agentId, now()) } },
        ).collectLatest { change ->
            send(change())
            while (true) {
                val next = timeline.nextChangeAt() ?: break
                // The Web prunes 50ms after the moment too.
                delay((next - now()).coerceAtLeast(0L) + 50L)
                send(timeline.refresh(now()))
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

    /** (server, agent) of each new failed turn; nothing to clear while nobody watches the list. */
    private val failedAgents =
        MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Takes [agentId] off [serverId]'s list at once, without the idle grace: its turn just failed
     * (Web `clearAgent`, botiverse/slock#19729). Workers it still runs keep it in the workspace list.
     */
    fun clearFailedAgent(serverId: String, agentId: String) {
        failedAgents.tryEmit(serverId.trim() to agentId.trim())
    }

    /** Agents whose own status is thinking or working (used by channel "working here"). */
    fun itemsFlow(serverId: String): StateFlow<List<RaftLiveAgentActivityItem>> {
        val key = serverId.trim()
        return synchronized(lock) {
            flows.getOrPut(key) {
                val failed = failedAgents.filter { it.first == key }.map { it.second }
                liveAgentActivityFlow(workingAgents(key), failed, now)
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
