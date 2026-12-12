package build.raft.app.agents

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.agentLoungeDmAgentId
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentVoiceCallee
import build.raft.app.data.CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedAgentVoiceCallStore
import build.raft.app.data.SharedComputersState
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.codexRealtimeVoiceCallEntryEligibility
import build.raft.app.data.loungeAgentDisplayName
import build.raft.app.data.rememberServerFeatureLatched
import build.raft.app.data.selectComputerServerSlice
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.membersComputerId
import build.raft.app.members.rememberRaftMemberAvatarWireValue
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.nav.LocalRaftStackPageInMotion
import build.raft.app.thread.RaftThreadScreenPayload
import kotlinx.coroutines.flow.StateFlow

// "Call" entry points for Codex Realtime voice calls (#wg-mobile-sync:#480), mirroring slock
// `packages/web/src/features/agent/agentVoiceCallEntry.ts`: the agent profile header and the 1:1 agent DM header.

/** web `isMachineOffline`: true only when [machineId] matches a known Computer that is not online. */
internal fun isComputerOfflineForVoiceCall(
    machineId: String?,
    machines: List<ComputerSummary>,
): Boolean {
    val cleanId = machineId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val machine = machines.firstOrNull { it.id == cleanId } ?: return false
    return machine.status != ComputerStatus.Online
}

/** True when [machineId]'s Computer says it takes Codex Realtime calls (`codexRealtimeVoice`, live state). */
internal fun computerTakesCodexRealtimeCalls(
    machineId: String?,
    machines: List<ComputerSummary>,
): Boolean {
    val cleanId = machineId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return machines.any { it.id == cleanId && it.codexRealtimeVoice }
}

/**
 * The agent's runtime: an authoritative (non-seed) detail's runtime as is (even null, so a cleared runtime
 * never falls back to a stale roster value), else the seed's, else the roster's [MemberProfile.roleDescription].
 */
internal fun resolveAgentRuntimeForVoiceCall(
    detail: AgentDetailSnapshot?,
    member: MemberProfile?,
): String? {
    val summary = detail?.summary
    if (detail != null && !detail.fromSeed && summary != null) {
        return summary.runtime
    }
    return summary?.runtime ?: member?.takeIf { it.kind == MemberKind.Agent }?.roleDescription
}

/** web: the viewer may call an agent they may manage: owner/admin, or its creator. */
internal fun viewerMayCallAgent(
    serverRole: String?,
    viewerUserId: String?,
    agentCreatorUserId: String?,
): Boolean {
    val role = serverRole?.trim()?.lowercase()
    if (role == "owner" || role == "admin") return true
    val viewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return agentCreatorUserId?.trim() == viewer
}

/**
 * A callback that starts a voice call to the agent, or null when "Call" stays hidden
 * ([codexRealtimeVoiceCallEntryEligibility]).
 */
@Composable
internal fun rememberAgentVoiceCallAction(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    serverRole: String?,
    canManageAgent: Boolean,
    agentId: String?,
    agentName: String?,
    avatarWireValue: String?,
    deletedAt: String?,
    managedByAppInstallId: String?,
    agentStatus: String?,
    machineId: String?,
    computerOffline: Boolean,
    computerTakesCalls: Boolean,
    agentRuntime: String?,
): (() -> Unit)? {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val featureEnabled =
        rememberServerFeatureLatched(
            flags = sharedStores.serverFeatureFlags,
            serverId = cleanServerId?.let(::ServerId),
            key = CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY,
        )
    val cleanAgentId = agentId?.trim()?.takeIf { it.isNotEmpty() }
    val eligible =
        codexRealtimeVoiceCallEntryEligibility(
            featureEnabled = featureEnabled,
            serverId = cleanServerId,
            serverRole = serverRole,
            canManageAgent = canManageAgent,
            agentId = cleanAgentId,
            deletedAt = deletedAt,
            managedByAppInstallId = managedByAppInstallId,
            agentStatus = agentStatus,
            machineId = machineId,
            computerOffline = computerOffline,
            computerTakesCalls = computerTakesCalls,
            agentRuntime = agentRuntime,
        )
    if (!eligible || cleanServerId == null || cleanAgentId == null) return null
    val resolvedName = agentName?.trim()?.takeIf { it.isNotEmpty() } ?: cleanAgentId
    return remember(sharedStores, storeScope, cleanServerId, cleanAgentId, resolvedName, avatarWireValue) {
        {
            sharedStores.agentVoiceCallStore.startCall(
                agent = AgentVoiceCallee(id = cleanAgentId, name = resolvedName, avatarWireValue = avatarWireValue),
                serverId = cleanServerId,
                events = sharedStores.agentVoiceCallEventSource(storeScope),
            )
        }
    }
}

/**
 * Inputs for resolving the 1:1 agent DM header Call action (#proj-mobile:#637). Constructed only
 * when the page is a 1:1 agent DM on a non-blank server so non-DM conversations never subscribe to
 * members, computers or voice feature-flag stores.
 */
@Stable
internal data class ThreadDmAgentVoiceCallSource(
    val dmAgentId: String,
    val titleFallback: String,
    val sharedStores: RaftSharedStoreProvider,
    val storeScope: RaftShellStoreScope,
    val serverId: String,
    val serverRole: String?,
    val viewerUserId: String?,
    val serverMembersStore: SharedServerMembersStore?,
    val memberAvatarResolver: RaftMemberAvatarResolver,
)

/**
 * Pure gate before any Compose store subscription: returns a [ThreadDmAgentVoiceCallSource] only
 * for a 1:1 agent DM with a non-blank server ID, and null for channels, human DMs, lounges, reply
 * threads and task conversations.
 */
internal fun threadDmAgentVoiceCallSourceOrNull(
    payload: RaftThreadScreenPayload,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    serverRole: String?,
    viewerUserId: String?,
    serverMembersStore: SharedServerMembersStore?,
    memberAvatarResolver: RaftMemberAvatarResolver,
): ThreadDmAgentVoiceCallSource? {
    if (payload.surfaceKind != RaftThreadSurfaceKind.DirectMessage) return null
    val dmAgentId = payload.agentLoungeDmAgentId()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return ThreadDmAgentVoiceCallSource(
        dmAgentId = dmAgentId,
        titleFallback = payload.title,
        sharedStores = sharedStores,
        storeScope = storeScope,
        serverId = cleanServerId,
        serverRole = serverRole,
        viewerUserId = viewerUserId,
        serverMembersStore = serverMembersStore,
        memberAvatarResolver = memberAvatarResolver,
    )
}

/**
 * The Call action of a 1:1 agent DM header; null for channels, human DMs, lounges, reply threads, task
 * conversations and agents the viewer can't call.
 */
@Composable
internal fun rememberThreadDmAgentVoiceCallAction(
    payload: RaftThreadScreenPayload,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    serverRole: String?,
    viewerUserId: String?,
    serverMembersStore: SharedServerMembersStore?,
    memberAvatarResolver: RaftMemberAvatarResolver,
): (() -> Unit)? {
    val source =
        threadDmAgentVoiceCallSourceOrNull(
            payload = payload,
            sharedStores = sharedStores,
            storeScope = storeScope,
            serverId = serverId,
            serverRole = serverRole,
            viewerUserId = viewerUserId,
            serverMembersStore = serverMembersStore,
            memberAvatarResolver = memberAvatarResolver,
        ) ?: return null
    return rememberThreadDmAgentVoiceCallAction(source)
}

/**
 * Composes the members, computers, avatar and feature-flag subscriptions solely for a confirmed
 * 1:1 agent DM ([ThreadDmAgentVoiceCallSource]). Intended to be invoked inside the isolated header
 * slot so store emissions never invalidate the enclosing thread body (#proj-mobile:#637).
 */
@Composable
internal fun rememberThreadDmAgentVoiceCallAction(source: ThreadDmAgentVoiceCallSource): (() -> Unit)? =
    rememberThreadDmAgentVoiceCallActionForFlows(
        dmAgentId = source.dmAgentId,
        titleFallback = source.titleFallback,
        cleanServerId = source.serverId,
        serverRole = source.serverRole,
        viewerUserId = source.viewerUserId,
        membersStateFlow = source.serverMembersStore?.state,
        computersStateFlow = {
            remember(source.sharedStores, source.storeScope) { source.sharedStores.computersStore(source.storeScope) }.state
        },
        memberAvatarResolver = source.memberAvatarResolver,
        featureEnabled = { cleanServerId ->
            rememberServerFeatureLatched(
                flags = source.sharedStores.serverFeatureFlags,
                serverId = ServerId(cleanServerId),
                key = CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY,
            )
        },
        startCallFactory = { cleanServerId, cleanAgentId, resolvedName, avatarWireValue ->
            remember(source.sharedStores, source.storeScope, cleanServerId, cleanAgentId, resolvedName, avatarWireValue) {
                {
                    source.sharedStores.agentVoiceCallStore.startCall(
                        agent = AgentVoiceCallee(id = cleanAgentId, name = resolvedName, avatarWireValue = avatarWireValue),
                        serverId = cleanServerId,
                        events = source.sharedStores.agentVoiceCallEventSource(source.storeScope),
                    )
                }
            }
        },
    )

/**
 * Resolves the 1:1 agent DM Call action from state flows, gated before any store subscription
 * (#proj-mobile:#637). Returns null without collecting [membersStateFlow], [computersStateFlow],
 * [memberAvatarResolver] or [featureEnabled] for channels, human DMs, lounges, reply threads,
 * task conversations or blank server IDs.
 */
@Composable
internal fun rememberThreadDmAgentVoiceCallActionForPayload(
    payload: RaftThreadScreenPayload,
    serverId: String?,
    serverRole: String?,
    viewerUserId: String?,
    membersStateFlow: StateFlow<SharedServerMembersState>?,
    computersStateFlow: @Composable () -> StateFlow<SharedComputersState>,
    memberAvatarResolver: RaftMemberAvatarResolver,
    featureEnabled: @Composable (String) -> Boolean,
    transportSupported: Boolean = build.raft.app.data.CodexRealtimeTransportRegistry.isSupported(),
    startCallFactory: @Composable (
        cleanServerId: String,
        cleanAgentId: String,
        resolvedName: String,
        avatarWireValue: String?,
    ) -> (() -> Unit),
): (() -> Unit)? {
    if (payload.surfaceKind != RaftThreadSurfaceKind.DirectMessage) return null
    val dmAgentId = payload.agentLoungeDmAgentId()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return rememberThreadDmAgentVoiceCallActionForFlows(
        dmAgentId = dmAgentId,
        titleFallback = payload.title,
        cleanServerId = cleanServerId,
        serverRole = serverRole,
        viewerUserId = viewerUserId,
        membersStateFlow = membersStateFlow,
        computersStateFlow = computersStateFlow,
        memberAvatarResolver = memberAvatarResolver,
        featureEnabled = featureEnabled,
        transportSupported = transportSupported,
        startCallFactory = startCallFactory,
    )
}

@Composable
private fun rememberThreadDmAgentVoiceCallActionForFlows(
    dmAgentId: String,
    titleFallback: String,
    cleanServerId: String,
    serverRole: String?,
    viewerUserId: String?,
    membersStateFlow: StateFlow<SharedServerMembersState>?,
    computersStateFlow: @Composable () -> StateFlow<SharedComputersState>,
    memberAvatarResolver: RaftMemberAvatarResolver,
    featureEnabled: @Composable (String) -> Boolean,
    transportSupported: Boolean = build.raft.app.data.CodexRealtimeTransportRegistry.isSupported(),
    startCallFactory: @Composable (
        cleanServerId: String,
        cleanAgentId: String,
        resolvedName: String,
        avatarWireValue: String?,
    ) -> (() -> Unit),
): (() -> Unit)? {
    val membersState = membersStateFlow?.collectAsState()?.value
    val memberProfile =
        remember(membersState, cleanServerId, dmAgentId) {
            membersState?.entryFor(ServerId(cleanServerId))?.members?.firstOrNull { it.id.value == dmAgentId }
        }
    val computersState by computersStateFlow().collectAsState()
    val machines =
        remember(computersState, cleanServerId) {
            computersState.selectComputerServerSlice(cleanServerId).machines
        }
    val machineId = memberProfile?.membersComputerId
    val resolvedAvatar = rememberRaftMemberAvatarWireValue(memberAvatarResolver, dmAgentId)
    val agentName =
        loungeAgentDisplayName(memberProfile?.displayName)
            ?: loungeAgentDisplayName(titleFallback.trim().removePrefix("@"))
    val flagOn = featureEnabled(cleanServerId)
    val eligible =
        codexRealtimeVoiceCallEntryEligibility(
            featureEnabled = flagOn,
            serverId = cleanServerId,
            serverRole = serverRole,
            canManageAgent = viewerMayCallAgent(serverRole, viewerUserId, memberProfile?.agentCreatorUserId),
            agentId = dmAgentId,
            deletedAt = memberProfile?.agentDeletedAt,
            managedByAppInstallId = memberProfile?.managedByAppInstallId,
            agentStatus = memberProfile?.agentLifecycleStatus,
            machineId = machineId,
            computerOffline = isComputerOfflineForVoiceCall(machineId, machines),
            computerTakesCalls = computerTakesCodexRealtimeCalls(machineId, machines),
            agentRuntime = resolveAgentRuntimeForVoiceCall(detail = null, member = memberProfile),
            transportSupported = transportSupported,
        )
    if (!eligible) return null
    val resolvedName = agentName?.trim()?.takeIf { it.isNotEmpty() } ?: dmAgentId
    return startCallFactory(cleanServerId, dmAgentId, resolvedName, resolvedAvatar)
}

/**
 * [AgentVoiceCallOverlayHost] on pushed pages outside the app shell (phone thread, member detail). Nothing
 * when the shell already mounts it.
 *
 * #proj-mobile:#637: while idle during a push slide (`LocalRaftStackPageInMotion`), skip subscribing
 * and mounting the overlay host altogether; once settled, keep the host unmounted while idle until a
 * call actually exists (and once a call has appeared on this page, keep the host mounted through its
 * close so [AgentVoiceCallOverlayHost] clears floating position/state). If a call is already active
 * when the page pushes in, mount immediately so the floating card never disappears mid-slide.
 */
@Composable
internal fun StandaloneAgentVoiceCallOverlay() {
    if (LocalAgentVoiceCallHostMounted.current) return
    val store = remember { RaftSharedStoreRegistry.currentOrNull()?.agentVoiceCallStore }
    StandaloneAgentVoiceCallOverlay(store = store)
}

@Composable
internal fun StandaloneAgentVoiceCallOverlay(
    store: SharedAgentVoiceCallStore?,
    overlayContent: @Composable (SharedAgentVoiceCallStore) -> Unit = { AgentVoiceCallOverlayHost(store = it) },
) {
    if (LocalAgentVoiceCallHostMounted.current) return
    if (store == null) return
    var hadCall by remember(store) { mutableStateOf(store.call.value != null) }
    val inMotion = LocalRaftStackPageInMotion.current
    if (inMotion && store.call.value == null && !hadCall) return
    StandaloneAgentVoiceCallOverlayBody(
        store = store,
        hadCall = hadCall,
        onSawCall = { hadCall = true },
        overlayContent = overlayContent,
    )
}

@Composable
private fun StandaloneAgentVoiceCallOverlayBody(
    store: SharedAgentVoiceCallStore,
    hadCall: Boolean,
    onSawCall: () -> Unit,
    overlayContent: @Composable (SharedAgentVoiceCallStore) -> Unit,
) {
    val call by store.call.collectAsState()
    if (call != null && !hadCall) {
        SideEffect(onSawCall)
    }
    if (call == null && !hadCall) return
    overlayContent(store)
}
