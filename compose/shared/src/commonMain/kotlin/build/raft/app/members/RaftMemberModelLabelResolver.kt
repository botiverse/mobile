package build.raft.app.members

import build.raft.app.data.EnsureServerModelLabelCatalog
import build.raft.app.data.RaftDisplayPreferenceRuntime
import build.raft.app.data.RaftModelLabelCatalogs
import build.raft.app.data.ServerModelLabelCatalog
import build.raft.app.data.SharedServerMembersProfileSnapshot
import build.raft.app.data.memberOrigin
import build.raft.app.label
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.SharedServerMembersState
import build.raft.app.model.MemberServerRef
import build.raft.app.model.ServerId
import build.raft.app.model.getModelLabel
import build.raft.app.origin
import build.raft.app.raftComputerMachineId
import build.raft.app.thread.label
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Screen-level Compose Snapshot backing for [RaftMemberModelLabelResolver] (#proj-mobile:#553).
 * Collected once at the screen owner so per-row model labels and author facts use Compose
 * `derivedStateOf` without spawning per-row `combine`/`collectAsState` coroutines.
 */
@Stable
internal class RaftMemberModelLabelSnapshotSource(
    private val serverMembersStore: SharedServerMembersStore,
    private val serverId: ServerId,
    private val knownServers: List<MemberServerRef>,
    private val membersSnapshotState: State<SharedServerMembersProfileSnapshot>,
    private val catalogState: State<ServerModelLabelCatalog?>,
) {
    fun readModelLabel(memberId: String?): String? {
        membersSnapshotState.value
        val catalog = catalogState.value
        return serverMembersStore
            .currentScopedMemberProfileOrNull(serverId, memberId)
            ?.authorRowModelLabel(serverId, catalog)
    }

    fun readAuthorFacts(memberId: String?): RaftMemberAuthorFacts? {
        membersSnapshotState.value
        return serverMembersStore
            .currentScopedMemberProfileOrNull(serverId, memberId)
            ?.authorFacts(serverId, knownServers)
    }
}

/**
 * Resolves the agent model label shown in the message header (task #392,
 * port of Web PR #7545). Mirrors `RaftMemberAvatarResolver`: the model is
 * not on the message wire (same as Web — `messages` has no model field), so
 * it is looked up live from the members directory by `senderId`, exactly as
 * Web reads `store.agents[senderId].model`.
 *
 * Returns `null` for humans, system senders, agents whose roster/profile
 * carries no `model`, and whenever the store is absent — the header renders
 * nothing rather than a raw id.
 */
@Stable
internal class RaftMemberModelLabelResolver(
    private val currentLabel: (String?) -> String?,
    private val labelFlow: (String?) -> Flow<String?>,
    private val currentAuthorFacts: (String?) -> RaftMemberAuthorFacts? = { null },
    private val authorFactsFlow: (String?) -> Flow<RaftMemberAuthorFacts?> = { flowOf(null) },
    internal val serverId: String? = null,
    internal val snapshotSource: RaftMemberModelLabelSnapshotSource? = null,
) {
    fun current(memberId: String?): String? = currentLabel(memberId)

    operator fun invoke(memberId: String?): Flow<String?> = labelFlow(memberId)

    fun currentFacts(memberId: String?): RaftMemberAuthorFacts? = currentAuthorFacts(memberId)

    fun facts(memberId: String?): Flow<RaftMemberAuthorFacts?> = authorFactsFlow(memberId)
}

/**
 * What the message author row reads about its sender from the members directory besides the model
 * (dm:@artin:#120, web MessageItem botiverse/slock #14629): the description (directory first, so a
 * live `message:new`, which omits `senderDescription`, shows it too) and whether the sender is a
 * Guest of the viewed server.
 */
internal data class RaftMemberAuthorFacts(
    val description: String? = null,
    val viewerServerGuest: Boolean = false,
    /**
     * A sender from another server ([memberOrigin], web `useSenderOrigin`): the servers to name, the
     * viewed server left out. The first one's tile goes on the avatar's corner; empty for this
     * server's people and agents (and for an external sender whose server was not named).
     */
    val originServers: List<build.raft.app.model.MemberServerRef> = emptyList(),
)

internal val EmptyRaftMemberModelLabelResolver =
    RaftMemberModelLabelResolver(
        currentLabel = { null },
        labelFlow = { flowOf(null) }
    )

internal fun raftMemberModelLabelResolver(
    serverMembersStore: SharedServerMembersStore?,
    serverId: String?,
    knownServers: List<MemberServerRef> = emptyList(),
    snapshotSource: RaftMemberModelLabelSnapshotSource? = null,
): RaftMemberModelLabelResolver {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotBlank() }?.let(::ServerId)
        ?: return EmptyRaftMemberModelLabelResolver
    return RaftMemberModelLabelResolver(
        serverId = cleanServerId.value,
        snapshotSource = snapshotSource,
        currentLabel = { memberId ->
            serverMembersStore
                ?.state
                ?.value
                ?.currentMemberModelLabel(cleanServerId, memberId)
        },
        labelFlow = { memberId ->
            if (serverMembersStore == null) {
                flowOf(null)
            } else {
                combine(
                    serverMembersStore.memberProfileFlow(cleanServerId, memberId),
                    RaftModelLabelCatalogs.catalogFlow(cleanServerId.value)
                ) { profile, catalog ->
                    profile?.authorRowModelLabel(cleanServerId, catalog)
                }.distinctUntilChanged()
            }
        },
        currentAuthorFacts = { memberId ->
            serverMembersStore?.state?.value?.memberProfile(cleanServerId, memberId)?.authorFacts(cleanServerId, knownServers)
        },
        authorFactsFlow = { memberId ->
            if (serverMembersStore == null) {
                flowOf(null)
            } else {
                serverMembersStore
                    .memberProfileFlow(cleanServerId, memberId)
                    .map { profile -> profile?.authorFacts(cleanServerId, knownServers) }
                    .distinctUntilChanged()
            }
        },
    )
}

internal fun SharedServerMembersState.currentMemberModelLabel(
    serverId: ServerId?,
    memberId: String?
): String? = memberProfile(serverId, memberId)?.authorRowModelLabel(serverId, RaftModelLabelCatalogs.currentCatalog(serverId?.value))

/**
 * The model the message author row names (web MessageItem `agentModelLabelText`): this server's
 * agents only, never a personal assistant's (nor an App Bot's, [modelLabel]).
 */
internal fun build.raft.app.model.MemberProfile.authorRowModelLabel(
    viewerServerId: ServerId?,
    catalog: ServerModelLabelCatalog? = null
): String? {
    if (!assistantOwnerUserId.isNullOrBlank()) return null
    if (isFromAnotherServer(viewerServerId)) return null
    return modelLabel(viewerServerId = viewerServerId?.value, catalog = catalog)
}

/** The author row's directory facts about [this] sender, as seen from [viewerServerId]. */
internal fun build.raft.app.model.MemberProfile.authorFacts(
    viewerServerId: ServerId?,
    knownServers: List<MemberServerRef> = emptyList(),
): RaftMemberAuthorFacts {
    val origin = memberOrigin(this, viewerServerId?.value, knownServers)
    return RaftMemberAuthorFacts(
        description = description?.trim()?.takeIf { it.isNotEmpty() },
        // web `isViewerServerGuest`: a Guest label is a fact of the viewed server only.
        viewerServerGuest =
            kind == build.raft.app.model.MemberKind.Human &&
                (serverRole ?: effectiveChannelRole)?.trim()?.lowercase() == "guest" &&
                !origin.external,
        originServers = if (origin.external) origin.servers else emptyList(),
    )
}

/**
 * The one "from another server" rule ([memberOrigin], #4656): a joint roster's `serverId` is only
 * the person's first source, so `inViewerServer` decides when the server sent it.
 */
private fun build.raft.app.model.MemberProfile.isFromAnotherServer(viewerServerId: ServerId?): Boolean =
    memberOrigin(this, viewerServerId?.value).external

internal fun build.raft.app.model.MemberProfile.modelLabel(
    viewerServerId: String? = null,
    catalog: ServerModelLabelCatalog? = null
): String? {
    if (kind != build.raft.app.model.MemberKind.Agent) return null
    // An App Bot runs no model: `agents.model` keeps the column default (botiverse/slock #11273
    // MessageItem `isAppBotSender`). Its row carries the Bot badge instead.
    if (!managedByAppInstallId.isNullOrBlank()) return null
    val rawModel = model?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val runtimeId = roleDescription.orEmpty()
    val resolvedCatalog = catalog ?: RaftModelLabelCatalogs.catalog(serverId?.value ?: viewerServerId)
    val catalogLabel = resolvedCatalog?.label(raftComputerMachineId(), runtimeId, rawModel)
    if (!catalogLabel.isNullOrBlank()) return catalogLabel
    return getModelLabel(runtimeId = runtimeId, modelId = rawModel)
}

/**
 * Hoists `serverMembersStore` and [RaftModelLabelCatalogs] collection + [EnsureServerModelLabelCatalog]
 * once at the screen owner (#proj-mobile:#553) so every message row reads via Compose
 * `derivedStateOf` with zero per-row coroutines.
 */
@Composable
internal fun rememberRaftMemberModelLabelResolver(
    serverMembersStore: SharedServerMembersStore?,
    serverId: String?,
    knownServers: List<MemberServerRef> = emptyList(),
): RaftMemberModelLabelResolver {
    val cleanServerId = remember(serverId) { serverId?.trim()?.takeIf { it.isNotBlank() }?.let(::ServerId) }
    if (serverMembersStore == null || cleanServerId == null) return EmptyRaftMemberModelLabelResolver
    EnsureServerModelLabelCatalog(cleanServerId.value)
    val membersSnapshotState =
        key(serverMembersStore, cleanServerId) {
            val membersSnapshotFlow = remember { serverMembersStore.serverMembersProfileSnapshotFlow(cleanServerId) }
            val initialMembersSnapshot = remember { serverMembersStore.currentServerMembersProfileSnapshot(cleanServerId) }
            membersSnapshotFlow.collectAsState(initialMembersSnapshot)
        }
    val catalogState =
        key(cleanServerId) {
            val catalogFlow = remember { RaftModelLabelCatalogs.catalogFlow(cleanServerId.value) }
            val initialCatalog = remember { RaftModelLabelCatalogs.currentCatalog(cleanServerId.value) }
            catalogFlow.collectAsState(initialCatalog)
        }
    return remember(serverMembersStore, cleanServerId, knownServers, membersSnapshotState, catalogState) {
        val snapshotSource =
            RaftMemberModelLabelSnapshotSource(
                serverMembersStore = serverMembersStore,
                serverId = cleanServerId,
                knownServers = knownServers,
                membersSnapshotState = membersSnapshotState,
                catalogState = catalogState,
            )
        raftMemberModelLabelResolver(
            serverMembersStore = serverMembersStore,
            serverId = cleanServerId.value,
            knownServers = knownServers,
            snapshotSource = snapshotSource,
        )
    }
}

@Composable
internal fun rememberRaftMemberModelLabel(
    modelLabelResolver: RaftMemberModelLabelResolver,
    memberId: String?,
    hoistedShowAgentModelName: Boolean? = null,
    ensureCatalog: Boolean = true,
): String? {
    if (modelLabelResolver === EmptyRaftMemberModelLabelResolver) return null
    val snapshotSource = modelLabelResolver.snapshotSource
    val label =
        if (snapshotSource != null) {
            remember(snapshotSource, memberId) {
                derivedStateOf { snapshotSource.readModelLabel(memberId) }
            }.value
        } else {
            if (ensureCatalog) {
                EnsureServerModelLabelCatalog(modelLabelResolver.serverId)
            }
            key(modelLabelResolver, memberId) {
                val labelFlowValue = remember { modelLabelResolver(memberId) }
                val initialLabel = remember { modelLabelResolver.current(memberId) }
                labelFlowValue.collectAsState(initialLabel).value
            }
        }
    if (label == null) return null
    // Settings > Appearance "Show agent model" (Web MessageItem `showAgentModelName`).
    val showAgentModelName = hoistedShowAgentModelName ?: RaftDisplayPreferenceRuntime.observeShowAgentModelName()
    return label.takeIf { showAgentModelName }
}

/** [RaftMemberAuthorFacts] of [memberId], live from the directory; null while nothing knows them. */
@Composable
internal fun rememberRaftMemberAuthorFacts(
    resolver: RaftMemberModelLabelResolver,
    memberId: String?
): RaftMemberAuthorFacts? {
    if (resolver === EmptyRaftMemberModelLabelResolver) return null
    val cleanMemberId = memberId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val snapshotSource = resolver.snapshotSource
    if (snapshotSource != null) {
        return remember(snapshotSource, cleanMemberId) {
            derivedStateOf { snapshotSource.readAuthorFacts(cleanMemberId) }
        }.value
    }
    return key(resolver, cleanMemberId) {
        val factsFlow = remember { resolver.facts(cleanMemberId) }
        val initialFacts = remember { resolver.currentFacts(cleanMemberId) }
        factsFlow.collectAsState(initialFacts).value
    }
}
