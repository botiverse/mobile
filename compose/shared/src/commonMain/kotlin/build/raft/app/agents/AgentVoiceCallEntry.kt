package build.raft.app.agents

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import build.raft.app.thread.RaftThreadScreenPayload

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
    val dmAgentId =
        if (payload.surfaceKind == RaftThreadSurfaceKind.DirectMessage) payload.agentLoungeDmAgentId() else null
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val membersState = serverMembersStore?.state?.collectAsState()?.value
    val memberProfile =
        remember(membersState, cleanServerId, dmAgentId) {
            if (cleanServerId != null && dmAgentId != null) {
                membersState?.entryFor(ServerId(cleanServerId))?.members?.firstOrNull { it.id.value == dmAgentId }
            } else {
                null
            }
        }
    val computersStore = remember(sharedStores, storeScope) { sharedStores.computersStore(storeScope) }
    val computersState by computersStore.state.collectAsState()
    val machines =
        remember(computersState, cleanServerId) {
            if (cleanServerId != null) computersState.selectComputerServerSlice(cleanServerId).machines else emptyList()
        }
    val machineId = memberProfile?.membersComputerId
    val resolvedAvatar = rememberRaftMemberAvatarWireValue(memberAvatarResolver, dmAgentId)
    val agentName =
        loungeAgentDisplayName(memberProfile?.displayName)
            ?: loungeAgentDisplayName(payload.title.trim().removePrefix("@"))
    return rememberAgentVoiceCallAction(
        sharedStores = sharedStores,
        storeScope = storeScope,
        serverId = cleanServerId,
        serverRole = serverRole,
        canManageAgent = viewerMayCallAgent(serverRole, viewerUserId, memberProfile?.agentCreatorUserId),
        agentId = dmAgentId,
        agentName = agentName,
        avatarWireValue = resolvedAvatar,
        deletedAt = memberProfile?.agentDeletedAt,
        managedByAppInstallId = memberProfile?.managedByAppInstallId,
        agentStatus = memberProfile?.agentLifecycleStatus,
        machineId = machineId,
        computerOffline = isComputerOfflineForVoiceCall(machineId, machines),
        computerTakesCalls = computerTakesCodexRealtimeCalls(machineId, machines),
        agentRuntime = resolveAgentRuntimeForVoiceCall(detail = null, member = memberProfile),
    )
}

/**
 * [AgentVoiceCallOverlayHost] on pushed pages outside the app shell (phone thread, member detail). Nothing
 * when the shell already mounts it.
 */
@Composable
internal fun StandaloneAgentVoiceCallOverlay() {
    if (LocalAgentVoiceCallHostMounted.current) return
    val store = remember { RaftSharedStoreRegistry.currentOrNull()?.agentVoiceCallStore }
    AgentVoiceCallOverlayHost(store = store)
}
