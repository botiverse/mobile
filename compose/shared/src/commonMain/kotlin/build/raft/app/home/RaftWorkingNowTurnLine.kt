package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import build.raft.app.base.BridgeModule
import build.raft.app.compat.pager.Pager
import build.raft.app.data.AGENT_RUNNING_TURN_MAX_CONCURRENT_READS
import build.raft.app.data.AgentRunningTurnLoadResult
import build.raft.app.data.AgentRunningTurnReader
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.RaftAgentActivityPushSignal
import build.raft.app.data.RaftFreshnessEvent
import build.raft.app.data.RaftFreshnessSignal
import build.raft.app.data.RaftLiveAgentActivityItem
import build.raft.app.data.RaftProcessForegroundGate
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RealAgentActivityOverviewRepository
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.isLiveWorkActivity
import build.raft.app.data.repeatWhileProcessForeground
import build.raft.app.data.toAgentRunningTurnLoadResult
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.members.membersActivityOverviewPlainTriggerText
import build.raft.app.members.membersWorkerSpanText
import build.raft.app.members.reminders.agentProfileAccessOf
import build.raft.app.members.reminders.canReadAgentActivity
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.serverPermissionsForRole
import build.raft.app.resources.*
import build.raft.app.settings.homeSearchMemberDetailPageData
import build.raft.app.shell.openRaftPage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Semaphore

internal const val RaftWorkingNowTurnLineTag = "working-now-turn"
internal const val RAFT_WORKING_NOW_TURN_TICK_MS = 15_000L

/**
 * Web `hasOwnTurn` (`WorkingNowList.tsx`, `slock#19525`): true when the agent itself is running a
 * turn (`working`, `thinking`, or typing), false when it is only busy through Workers (`online`
 * with `runningWorkers > 0`).
 */
internal fun RaftLiveAgentActivityItem.hasOwnWorkTurn(typing: Boolean): Boolean =
    typing || status.isLiveWorkActivity()

/**
 * Stable data source for the Working Now trigger/duration line (`slock#19525`), attached to
 * [RaftWorkingNowSource] so [LocalRaftWorkingNow] carries zero volatile state. Permissions and
 * readers are only observed while the popover is actually open.
 */
internal class RaftWorkingNowTurnSource(
    val serverId: String,
    val loadCurrentTurn: suspend (MemberId) -> AgentRunningTurnLoadResult,
    val activitySignals: Flow<RaftAgentActivityPushSignal> = emptyFlow(),
    val freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
    /** Observed only inside an open Working Now row so roster updates never recompose the shell. */
    val serverMembersStateFlow: StateFlow<SharedServerMembersState>? = null,
    /** Direct permission check override (tests) or roster-backed evaluator when [serverMembersStateFlow] is provided. */
    val canReadActivityForRoster: (agentId: String, membersState: SharedServerMembersState?) -> Boolean,
    val resolveAgentNameForRoster: (agentId: String, membersState: SharedServerMembersState?) -> String? = { _, _ -> null },
    val concurrencyLimit: Semaphore = Semaphore(AGENT_RUNNING_TURN_MAX_CONCURRENT_READS),
    val foreground: StateFlow<Boolean> = RaftProcessForegroundGate.foreground,
    val nowMillis: () -> Long = ::defaultNowMillis,
    val durationTickIntervalMillis: Long = RAFT_WORKING_NOW_TURN_TICK_MS,
)

/**
 * Evaluates whether the viewer can read [agentId]'s Activity summaries from the current roster and
 * session snapshot (`slock#19525` `canReadAgentActivity`).
 */
internal fun evaluateWorkingNowCanReadActivity(
    serverId: String,
    agentId: String,
    membersState: SharedServerMembersState?,
    currentUserId: String?,
    sessionServerRole: String?,
): Boolean {
    val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return false
    val cleanAgent = agentId.trim().takeIf { it.isNotEmpty() } ?: return false
    val entry = membersState?.entryFor(ServerId(cleanServer)) ?: return false
    val agent =
        entry.membersById[cleanAgent]?.takeIf { it.kind == MemberKind.Agent }
            ?: entry.members.firstOrNull { it.kind == MemberKind.Agent && it.id.value == cleanAgent }
            ?: return false
    val editAgents =
        serverPermissionsForRole(sessionServerRole).canManageSettings ||
            (entry.server?.id?.value == cleanServer && entry.server?.permissions?.canManageSettings == true)
    return canReadAgentActivity(
        agentProfileAccessOf(
            agent = agent,
            currentUserId = currentUserId,
            currentServerId = cleanServer,
            editAgents = editAgents,
        )
    )
}

/**
 * Stable [RaftWorkingNowTurnSource] for the given [serverId]; never collects volatile flows in the
 * caller so it is safe to embed in [LocalRaftWorkingNow] (`staticCompositionLocalOf`).
 */
@Composable
internal fun rememberRaftWorkingNowTurnSource(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
): RaftWorkingNowTurnSource? {
    val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return remember(sharedStores, storeScope, cleanServer) {
        val repo =
            RealAgentActivityOverviewRepository(
                networkClient = sharedStores.networkClient(storeScope),
                serverIdOverride = ServerId(cleanServer),
            )
        val serverMembersStore = sharedStores.serverMembersStore(storeScope)
        val semaphore = Semaphore(AGENT_RUNNING_TURN_MAX_CONCURRENT_READS)
        RaftWorkingNowTurnSource(
            serverId = cleanServer,
            loadCurrentTurn = { agentId ->
                repo.loadTurns(
                    priority = DataRequestPriority.Background,
                    agentId = agentId,
                    limit = 1,
                ).toAgentRunningTurnLoadResult()
            },
            activitySignals = sharedStores.agentActivityPushSignals.events,
            freshness = RaftFreshnessSignal.events,
            serverMembersStateFlow = serverMembersStore.state,
            canReadActivityForRoster = { agentId, membersState ->
                val session = sharedStores.authStore.readInMemorySessionSnapshot()?.session
                val role = session?.servers?.firstOrNull { it.id.trim() == cleanServer }?.role
                evaluateWorkingNowCanReadActivity(
                    serverId = cleanServer,
                    agentId = agentId,
                    membersState = membersState,
                    currentUserId = session?.user?.id,
                    sessionServerRole = role,
                )
            },
            resolveAgentNameForRoster = { targetAgentId, membersState ->
                val clean = targetAgentId.trim()
                membersState
                    ?.entryFor(ServerId(cleanServer))
                    ?.membersById
                    ?.get(clean)
                    ?.let { profile -> profile.displayName.ifBlank { profile.handle } }
            },
            concurrencyLimit = semaphore,
        )
    }
}

/**
 * Home shell builder for [RaftWorkingNowSource] (extracted from `SettingsHomePage.kt` to keep
 * `RaftAppShellReadyContent` well below the JVM bytecode method-size limit).
 */
@Composable
internal fun rememberHomeRaftWorkingNowSource(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    readyServerId: String?,
    agentStatusResolver: RaftAgentStatusResolver,
    threadTimeContext: RaftTimeContext?,
    bridge: BridgeModule,
    pager: Pager,
): RaftWorkingNowSource? {
    val latestThreadTimeContext by rememberUpdatedState(threadTimeContext)
    val turnSource = rememberRaftWorkingNowTurnSource(sharedStores, storeScope, readyServerId)
    return remember(sharedStores, storeScope, readyServerId, agentStatusResolver, turnSource) {
        readyServerId?.trim()?.takeIf(String::isNotBlank)?.let { serverId ->
            RaftWorkingNowSource(
                serverId = serverId,
                items = sharedStores.liveAgentActivity(storeScope).workspaceItemsFlow(serverId),
                agentStatusResolver = agentStatusResolver,
                subscriptions = sharedStores.agentActivitySubscriptions,
                onOpenAgent = { agentId ->
                    val identity =
                        MemberDetailIdentity(
                            memberId = MemberId(agentId),
                            kind = MemberKind.Agent,
                            sourceServerId = ServerId(serverId),
                        )
                    val pageData = homeSearchMemberDetailPageData(identity, latestThreadTimeContext)
                    bridge.log("working_now_open_agent agentId=$agentId opened=${pageData != null}")
                    if (pageData != null) {
                        pager.openRaftPage(pageName = MEMBER_DETAIL_PAGE, pageData = pageData, storeScopeOverride = storeScope)
                    }
                },
                turnSource = turnSource,
            )
        }
    }
}

/**
 * Observes and formats the optional `"For 4m · @alice · #triage"` / `"For 4m · DM from @Martin"`
 * line for one open Working Now row (`WorkingNowTurnLine.tsx`, `slock#19525`).
 *
 * Returns null (issuing zero HTTP requests) when:
 * - [turnSource] is null,
 * - the agent is only busy through Workers (`!item.hasOwnWorkTurn(typing)`),
 * - the viewer cannot read this agent's Activity,
 * - no current running turn is available, or
 * - the running turn's trigger has no visible named place/sender (`Hidden`, `Unresolved`, unnamed legacy).
 */
@Composable
internal fun rememberWorkingNowTurnLine(
    item: RaftLiveAgentActivityItem,
    typing: Boolean,
    turnSource: RaftWorkingNowTurnSource?,
): String? {
    if (turnSource == null || !item.hasOwnWorkTurn(typing)) return null
    val fallbackMembersFlow = remember { MutableStateFlow<SharedServerMembersState?>(null) }
    val membersState by (turnSource.serverMembersStateFlow ?: fallbackMembersFlow).collectAsState()
    val canRead =
        remember(turnSource, item.agentId, membersState) {
            turnSource.canReadActivityForRoster(item.agentId, membersState)
        }
    if (!canRead) return null

    val scope = rememberCoroutineScope()
    val reader =
        remember(turnSource, item.agentId, scope) {
            AgentRunningTurnReader(
                serverId = turnSource.serverId,
                agentId = item.agentId,
                scope = scope,
                loadCurrentTurn = turnSource.loadCurrentTurn,
                activitySignals = turnSource.activitySignals,
                freshness = turnSource.freshness,
                concurrencyLimit = turnSource.concurrencyLimit,
                nowMillis = turnSource.nowMillis,
            )
        }
    DisposableEffect(reader) {
        reader.start()
        onDispose { reader.stop() }
    }
    val turn by reader.turn.collectAsState()
    val activeTurn = turn ?: return null

    var tickNowMillis by remember(reader, activeTurn.startedAtEpochMillis) {
        mutableLongStateOf(turnSource.nowMillis())
    }
    LaunchedEffect(reader, activeTurn.startedAtEpochMillis, turnSource.durationTickIntervalMillis) {
        tickNowMillis = turnSource.nowMillis()
        repeatWhileProcessForeground(
            intervalMillis = turnSource.durationTickIntervalMillis,
            foreground = turnSource.foreground,
        ) {
            tickNowMillis = turnSource.nowMillis()
        }
    }

    val triggerText =
        membersActivityOverviewPlainTriggerText(
            trigger = activeTurn.trigger,
            serverId = turnSource.serverId,
            resolveAgentName = { targetId -> turnSource.resolveAgentNameForRoster(targetId, membersState) },
        ) ?: return null
    val duration = membersWorkerSpanText((tickNowMillis - activeTurn.startedAtEpochMillis).coerceAtLeast(0L))
    return stringResource(Res.string.layout_working_now_turn, duration, triggerText)
}
