package build.raft.app

import build.raft.app.resources.*
import build.raft.app.data.AgentActivitySubscriptions
import build.raft.app.data.AgentActivityDetailKindClaudeRootPrivileges
import build.raft.app.data.AgentActivityDetailKindRuntimeUnavailable
import build.raft.app.data.AgentBlockedState
import build.raft.app.data.statusLabelRes
import build.raft.app.data.AgentRuntimeErrorCode
import build.raft.app.data.LikelyOnlineAgentStatusLabel
import build.raft.app.data.MovingAgentStatusLabel
import build.raft.app.data.NeutralAgentStatusLabel
import build.raft.app.data.isAgentMovingDisplay
import build.raft.app.data.isComputerOfflineBlocked
import build.raft.app.data.SharedServerMemberStatus
import build.raft.app.data.SharedServerMemberStatusSnapshot
import build.raft.app.data.truncateAgentToolLabel
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.model.AgentAttention
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentReadiness
import build.raft.app.model.AgentSpawnFailure
import build.raft.app.model.AgentStatus
import build.raft.app.model.AgentToolStuck
import build.raft.app.model.AgentWakeCrashLoop
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.attentionReadinessOrNull
import build.raft.app.model.storedStartFailureAttentionOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import build.raft.app.data.defaultNowMillis
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull

internal data class RaftAgentStatusIndicatorState(
    val status: AgentStatus?,
    val color: Color,
    val label: String,
    /** External agents only: `lastSeenAt` carried through for presence resolution (task #410). */
    val lastSeenAt: String? = null,
    /** True when the dot renders the external-agent token rather than managed liveness. */
    val external: Boolean,
    /** agent:activity `detailKind` behind [label] ("starting", "compacting_context", ...). */
    val detailKind: String? = null,
    /** Normalized tool name when [label] is a client-built tool label. */
    val activityToolName: String? = null,
    /** The agent's runtime id (web `agent.runtime`); null when unknown. */
    val runtime: String? = null,
    /** The agent's configured model id (web `agent.model`); null when unknown. */
    val model: String? = null,
    /** Why automatic wakes are paused, with [detailKind] `wake_crash_loop_blocked`. */
    val wakeCrashLoop: AgentWakeCrashLoop? = null,
    /** The agent is stuck on one tool call (latest agent:activity frame); null when not. */
    val toolStuck: AgentToolStuck? = null,
    /**
     * The code of the runtime error an Error [status] shows (web `activityErrorCode`, #13985): its
     * title is catalog copy every viewer reads, so it survives [withoutActivityDetail].
     */
    val errorCode: AgentRuntimeErrorCode? = null,
    /**
     * A guess, not a fact: no presence fact, lifecycle `active` (see
     * [build.raft.app.data.likelyOnlineMemberStatusOrNull]). Green, labelled "Likely online";
     * [status] stays null so nothing reads it as a server-sent Online.
     */
    val likelyOnline: Boolean = false,
    /**
     * The server runs this agent nowhere (web `AgentDisplayState.blocked`, botiverse/slock #13575):
     * [status] is Error and [label] the English words; [localizedMemberStatusLabel] says why in
     * this locale on every surface, whatever the agent last did.
     */
    val blocked: AgentBlockedState? = null,
    /** Live failed-start reason (`agent:activity` `spawnFailure.reason`, slock #15282). */
    val spawnFailureReason: String? = null,
    /** Live or synthesized failed-start carrier (slock #17124, #17133). */
    val spawnFailure: AgentSpawnFailure? = null,
    /** Stored failed-start reason (`GET /agents` `lastRuntimeError.spawnFailureReason`, slock #15282). */
    val lastRuntimeErrorSpawnFailureReason: String? = null,
    /** Stored failed-start message (`GET /agents` `lastRuntimeError.message`, slock #17124). */
    val lastRuntimeErrorMessage: String? = null,
    /** Raw lifecycle status (`active` / `inactive` / `stopped`) from the authoritative profile. */
    val lifecycleStatus: String? = null,
    /** True while this personal assistant is paused. */
    val paused: Boolean = false,
    /** The agent's Computer id from the roster, for live sign-in status / in-place Sign in. */
    val machineId: String? = null,
    /** The agent's Computer display name from the roster, for sign-in detail copy. */
    val machineName: String? = null,
    /** The agent's display name (or handle), for sign-in detail copy. */
    val agentDisplayName: String? = null,
    /** Server-composed readiness from `GET /api/agents` (already trimmed per viewer). */
    val readiness: AgentReadiness? = null,
    /** Why this agent needs a person on every status dot (web `AgentDisplayState.attention`, slock #17124). */
    val attention: AgentAttention? = null,
    /** Older daemon idle credential hold (`agent:activity` `credentialHold`, botiverse/slock #13276). */
    val credentialHold: AgentCredentialHoldReason? = null,
    /** The agent's Raft credential is refused and could not be renewed (`raftCredentialHold`, slock #18895). */
    val raftCredentialRefused: Boolean = false,
    /** The daemon holds this agent's deliveries on any activity or coarse state (botiverse/slock #16333). */
    val deliveryHold: AgentDeliveryHold? = null,
    /**
     * Positive count of running Workers on this agent's current Computer (`runningWorkers`,
     * botiverse/slock #16819). For another server's agent in a joint channel, normalized to 1
     * with [runningWorkersPresenceOnly] = true.
     */
    val runningWorkers: Int? = null,
    /** Another server's agent (joint channel): only presence is known, never the count. */
    val runningWorkersPresenceOnly: Boolean = false,
    /** Live service tier reported by the agent's active session (`serviceTier`, botiverse/slock #16868). */
    val serviceTier: String? = null,
    /** Live applied reasoning effort reported by the agent's active session (`appliedReasoningEffort`, botiverse/slock #18001). */
    val appliedReasoningEffort: String? = null,
    /** Human creator user id from the roster, for edit-permission checks on retired-runtime notices. */
    val creatorUserId: String? = null,
    /** True when [status] comes from a carried-over pre-reconnect presence fact (not a fresh live event). */
    val carriedOver: Boolean = false,
    /**
     * Web `AgentDisplayState.moving` (botiverse/slock #19917): true when the agent is moving to
     * another Computer or the cloud and no higher-priority live work or attention state comes first.
     */
    val moving: Boolean = false,
    /** Raw authoritative `agent.moving` flag from `/agents` or `agent:migration-updated`. */
    val agentMoving: Boolean = false,
)

/** React parity: external agents caption as "External" (agentStore.ts resolveAgentDisplayState). */
internal const val ExternalAgentStatusLabel = "External"

/**
 * task #410: web `EXTERNAL_AGENT_ONLINE_WINDOW_MS` parity — an external agent
 * is "online" while `now - lastSeenAt < 120s`, otherwise "last active". Server
 * emits `lastSeenAt` on `GET /agents*` and pushes `agent:seen`; this seam is
 * the single place that rule is evaluated so list rows and the detail badge
 * can never disagree.
 */
internal const val ExternalAgentOnlineWindowMillis: Long = 120_000L

internal fun isExternalAgentSeenOnline(
    lastSeenAt: String?,
    nowEpochMillis: Long?
): Boolean {
    val seen = parseExternalAgentTimestampOrNull(lastSeenAt) ?: return false
    val now = nowEpochMillis ?: return false
    return now - seen < ExternalAgentOnlineWindowMillis
}

internal typealias RaftAgentStatusResolver = (String?) -> Flow<RaftAgentStatusIndicatorState?>

internal val EmptyRaftAgentStatusResolver: RaftAgentStatusResolver = { flowOf(null) }

internal fun raftScopedAgentStatusResolver(
    serverMembersStore: SharedServerMembersStore?,
    serverId: String?
): RaftAgentStatusResolver {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotBlank() }
        ?: return EmptyRaftAgentStatusResolver
    return raftAgentStatusResolver(serverMembersStore, cleanServerId)
}

internal fun raftAgentStatusResolver(
    serverMembersStore: SharedServerMembersStore?,
    serverId: String?
): RaftAgentStatusResolver {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotBlank() }?.let(::ServerId)
        ?: return EmptyRaftAgentStatusResolver
    return { memberId ->
        if (serverMembersStore == null) {
            flowOf(null)
        } else {
            RaftAgentStatusFlow(
                initial = serverMembersStore.currentMemberStatus(cleanServerId, memberId)?.toRaftAgentStatusIndicatorState(),
                upstream =
                    serverMembersStore
                        .memberStatusFlow(cleanServerId, memberId)
                        .map { status -> status?.toRaftAgentStatusIndicatorState() }
            )
        }
    }
}

/**
 * Snapshot-backed [RaftAgentStatusResolver] hoisted once per screen (#proj-mobile:#553): rows read
 * via Compose `derivedStateOf` with zero per-row coroutines while non-Compose callers invoking this
 * resolver as a function still receive the underlying `Flow`.
 */
@Stable
internal class SnapshotBackedRaftAgentStatusResolver(
    private val delegate: RaftAgentStatusResolver,
    private val serverMembersStore: SharedServerMembersStore,
    private val serverId: ServerId,
    private val statusSnapshotState: State<SharedServerMemberStatusSnapshot>,
) : (String?) -> Flow<RaftAgentStatusIndicatorState?> {
    override fun invoke(memberId: String?): Flow<RaftAgentStatusIndicatorState?> = delegate(memberId)

    fun read(memberId: String?): RaftAgentStatusIndicatorState? {
        // Subscribe this derivedStateOf to the single hoisted server status snapshot State.
        statusSnapshotState.value
        return serverMembersStore.currentMemberStatus(serverId, memberId)?.toRaftAgentStatusIndicatorState()
    }
}

@Composable
internal fun rememberRaftScopedAgentStatusResolver(
    serverMembersStore: SharedServerMembersStore?,
    serverId: String?,
): RaftAgentStatusResolver {
    val cleanServerId = remember(serverId) { serverId?.trim()?.takeIf { it.isNotBlank() }?.let(::ServerId) }
    if (serverMembersStore == null || cleanServerId == null) return EmptyRaftAgentStatusResolver
    val statusSnapshotState =
        key(serverMembersStore, cleanServerId) {
            val statusSnapshotFlow = remember { serverMembersStore.serverMemberStatusSnapshotFlow(cleanServerId) }
            val initialStatusSnapshot = remember { serverMembersStore.currentServerMemberStatusSnapshot(cleanServerId) }
            statusSnapshotFlow.collectAsState(initialStatusSnapshot)
        }
    return remember(serverMembersStore, cleanServerId, statusSnapshotState) {
        SnapshotBackedRaftAgentStatusResolver(
            delegate = raftAgentStatusResolver(serverMembersStore, cleanServerId.value),
            serverMembersStore = serverMembersStore,
            serverId = cleanServerId,
            statusSnapshotState = statusSnapshotState,
        )
    }
}

/**
 * A status flow that also carries the store's current value, so the dot paints the cached agent
 * status on its first frame instead of starting from null (data-layer plan step 3).
 */
internal class RaftAgentStatusFlow(
    val initial: RaftAgentStatusIndicatorState?,
    private val upstream: Flow<RaftAgentStatusIndicatorState?>
) : Flow<RaftAgentStatusIndicatorState?> by upstream

/**
 * While composed, asks [serverId]'s socket for the detailed `agent:activity` of [agentIds] (a screen that
 * shows their detail); released when the screen leaves or the ids change. See [AgentActivitySubscriptions].
 */
@Composable
internal fun RaftAgentActivitySubscriptionEffect(
    subscriptions: AgentActivitySubscriptions,
    serverId: String?,
    agentIds: List<String>,
) {
    DisposableEffect(subscriptions, serverId, agentIds) {
        val lease = serverId?.let { subscriptions.acquire(it, agentIds) }
        onDispose { lease?.release() }
    }
}

@Composable
internal fun rememberRaftAgentStatusIndicatorState(
    agentStatusResolver: RaftAgentStatusResolver,
    memberId: String?
): RaftAgentStatusIndicatorState? {
    val status =
        when {
            agentStatusResolver === EmptyRaftAgentStatusResolver -> null
            agentStatusResolver is SnapshotBackedRaftAgentStatusResolver ->
                remember(agentStatusResolver, memberId) {
                    derivedStateOf { agentStatusResolver.read(memberId) }
                }.value
            else ->
                // Keyed as a whole: `collectAsState` keeps its state across a new flow, so without the key the
                // first frame after the member changes would still paint the previous member's dot.
                key(agentStatusResolver, memberId) {
                    val statusFlow = remember { agentStatusResolver(memberId) }
                    statusFlow.collectAsState((statusFlow as? RaftAgentStatusFlow)?.initial).value
                }
        }
    // task #410: the external presence tier depends on `now` as well as the
    // fact. Re-resolve it whenever the live time context ticks (minute
    // boundary) or the underlying state changes, so "online" does not outlive
    // the 120s window without a new agent:seen.
    val liveNow = currentRaftTimeContextProvider?.current?.nowEpochMillis
    val base = status
    val holdUntilMs =
        base?.deliveryHold
            ?.takeIf { it.reason == AgentDeliveryHoldReason.ProviderLimit }
            ?.untilMs
    var holdClockFloorMs by remember(memberId, holdUntilMs) { mutableStateOf(Long.MIN_VALUE) }
    val nowForHold = maxOf(liveNow ?: defaultNowMillis(), holdClockFloorMs)
    val holdWaitMs =
        if (base != null && holdUntilMs != null && holdUntilMs > nowForHold) {
            holdUntilMs - nowForHold
        } else {
            null
        }
    if (holdWaitMs != null && holdWaitMs > 0L) {
        LaunchedEffect(memberId, holdUntilMs, holdWaitMs) {
            delay(holdWaitMs)
            holdClockFloorMs = maxOf(holdClockFloorMs, nowForHold + holdWaitMs)
        }
    }
    return when {
        base == null -> null
        base.external && base.lastSeenAt != null -> {
            val now = liveNow ?: defaultNowMillis()
            base.copy(color = if (isExternalAgentSeenOnline(base.lastSeenAt, now)) RaftColor.AccentLime else RaftColor.AccentCyan)
        }
        base.deliveryHold != null -> {
            val activeHold = base.activeDeliveryHold(nowMs = nowForHold)
            // Strip an expired ProviderLimit hold once our LaunchedEffect reaches untilMs so
            // downstream label surfaces (which read minute-granular RaftTimeContext) immediately
            // agree with the updated dot color instead of waiting up to 59s.
            val effectiveBase = if (activeHold == null && base.attention == null) base.copy(deliveryHold = null) else base
            val resolvedColor =
                when {
                    effectiveBase.attention != null -> RaftColor.AccentOrange
                    activeHold != null -> RaftColor.AccentOrange
                    effectiveBase.busyThroughWorkers(nowMs = nowForHold) != null -> RaftColor.BrandYellow
                    effectiveBase.moving -> RaftColor.BrandYellow
                    else ->
                        raftAgentManagedStatusColor(
                            status = effectiveBase.status,
                            presence = if (effectiveBase.likelyOnline) Presence.Active else effectiveBase.status?.presence ?: Presence.Offline,
                        )
                }
            if (resolvedColor == effectiveBase.color) effectiveBase else effectiveBase.copy(color = resolvedColor)
        }
        else -> base
    }
}

/**
 * Whether this state carries a known presence/status light rather than the neutral unknown
 * sentinel (`status = null`, `Presence.Offline`, `label = "—"`) emitted when no presence fact or
 * authoritative status exists (web `useAgentPresenceKnown`, botiverse/slock #17017).
 */
internal fun RaftAgentStatusIndicatorState.hasKnownPresenceDot(): Boolean =
    status != null ||
        external ||
        likelyOnline ||
        moving ||
        lastSeenAt != null ||
        blocked != null ||
        attention != null ||
        deliveryHold != null

internal fun RaftAgentStatusIndicatorState?.knownPresenceDotOrNull(): RaftAgentStatusIndicatorState? =
    this?.takeIf { it.hasKnownPresenceDot() }

/**
 * The coarse part only (dot color, status name): for surfaces that do not subscribe to an agent's
 * detailed `agent:activity` (Tenny, slock 968d102d), whose last detailed label could be stale.
 */
internal fun RaftAgentStatusIndicatorState.withoutActivityDetail(): RaftAgentStatusIndicatorState =
    copy(
        // A held, attention, or moving agent's words are its status, not an activity detail (web lists show them too).
        label = if (external || likelyOnline || blocked != null || attention != null || moving) label else status?.label ?: label,
        detailKind = null,
        activityToolName = null,
        wakeCrashLoop = null,
        toolStuck = null,
    )

internal fun SharedServerMemberStatus.toRaftAgentStatusIndicatorState(
    nowEpochMillis: Long? = null,
): RaftAgentStatusIndicatorState {
    val base =
        raftAgentStatusIndicatorState(
            status = status,
            presence = presence,
            statusLabel = statusLabel,
            external = external,
            lastSeenAt = lastSeenAt,
            nowEpochMillis = nowEpochMillis,
        ).copy(
            detailKind = detailKind,
            activityToolName = activityToolName,
            runtime = runtime,
            model = model,
            wakeCrashLoop = wakeCrashLoop,
            toolStuck = toolStuck,
            errorCode = errorCode,
            likelyOnline = likelyOnline,
            blocked = blocked,
            spawnFailureReason = spawnFailureReason,
            spawnFailure = spawnFailure,
            lastRuntimeErrorSpawnFailureReason = lastRuntimeErrorSpawnFailureReason,
            lastRuntimeErrorMessage = lastRuntimeErrorMessage,
            lifecycleStatus = lifecycleStatus,
            paused = paused,
            machineId = machineId,
            machineName = machineName,
            readiness = readiness,
            attention = attention,
            credentialHold = credentialHold,
            raftCredentialRefused = raftCredentialRefused,
            deliveryHold = deliveryHold,
            runningWorkers = runningWorkers,
            runningWorkersPresenceOnly = runningWorkersPresenceOnly,
            serviceTier = serviceTier,
            appliedReasoningEffort = appliedReasoningEffort,
            creatorUserId = creatorUserId,
            carriedOver = carriedOver,
            moving = moving,
            agentMoving = agentMoving,
        )
    // Web resolveAgentDisplayState (#17124): blocked readiness (except computer_offline) or an
    // offline non-stopped agent with a non-retryable stored failed start always paints the error light.
    val resolvedAttention =
        base.attention
            ?: if (!base.external && !base.paused && base.blocked == null) {
                base.readiness.attentionReadinessOrNull()
                    ?.let { AgentAttention.Readiness(readiness = it, runtimeId = base.runtime) }
                    ?: if (
                        !base.likelyOnline &&
                        base.status == AgentStatus.Offline &&
                        base.lifecycleStatus != "stopped" &&
                        !(base.readiness?.state == "blocked" && base.readiness.primary?.code == "computer_offline")
                    ) {
                        storedStartFailureAttentionOf(
                            lastRuntimeErrorSpawnFailureReason = base.lastRuntimeErrorSpawnFailureReason,
                            liveSpawnFailure = base.spawnFailure,
                            model = base.model,
                        )?.let { AgentAttention.StartFailure(spawnFailure = it) }
                    } else {
                        null
                    }
            } else {
                null
            }
    val nonMovingLabel =
        base.label.takeUnless { it == MovingAgentStatusLabel }
            ?: status?.label
            ?: presence.name
    if (resolvedAttention != null) {
        return when (resolvedAttention) {
            is AgentAttention.Readiness ->
                base.copy(
                    status = AgentStatus.Error,
                    color = RaftColor.AccentOrange,
                    label = nonMovingLabel,
                    likelyOnline = false,
                    moving = false,
                    attention = resolvedAttention,
                )
            is AgentAttention.StartFailure ->
                base.copy(
                    status = AgentStatus.Error,
                    color = RaftColor.AccentOrange,
                    likelyOnline = false,
                    moving = false,
                    detailKind = base.detailKind ?: AgentActivityDetailKindRuntimeUnavailable,
                    spawnFailureReason = resolvedAttention.spawnFailure.reason,
                    spawnFailure = resolvedAttention.spawnFailure,
                    label =
                        nonMovingLabel.takeIf { it.isNotBlank() && !it.equals("Offline", ignoreCase = true) }
                            ?: base.lastRuntimeErrorMessage?.takeIf { it.isNotBlank() }
                            ?: AgentStatus.Error.label,
                    attention = resolvedAttention,
                )
        }
    }
    // Web AgentActivityDot (botiverse/slock #16333, #16819, #19917): a held agent paints the error
    // light on every avatar and in the @mention list while its hold is active; otherwise an online
    // agent whose Workers are working, or an agent moving to another computer, paints the busy yellow light.
    val nowMs = nowEpochMillis ?: defaultNowMillis()
    val activeHold =
        if (deliveryHold != null) {
            base.copy(moving = false).activeDeliveryHold(nowMs = nowMs)
        } else {
            null
        }
    if (activeHold != null) return base.copy(color = RaftColor.AccentOrange, label = nonMovingLabel, moving = false)
    if (base.busyThroughWorkers(nowMs = nowMs) != null) return base.copy(color = RaftColor.BrandYellow, label = nonMovingLabel, moving = false)
    val movingActive =
        isAgentMovingDisplay(
            agentMoving = base.agentMoving || base.moving,
            status = base.status,
            external = base.external,
            appBot = false,
            deleted = false,
            paused = base.paused,
            blocked = base.blocked,
            attention = null,
            detailKind = base.detailKind,
            runningWorkers = base.runningWorkers,
            deliveryHold = activeHold,
            credentialHold = base.credentialHold,
            raftCredentialRefused = base.raftCredentialRefused,
            runtimeSignInNeeded =
                (base.status == null || base.status == AgentStatus.Offline || base.status == AgentStatus.Disconnected) &&
                    (base.spawnFailureReason == RuntimeLoginRequiredSpawnFailure || base.lastRuntimeErrorSpawnFailureReason == RuntimeLoginRequiredSpawnFailure),
            heldByOfflineComputer = base.readiness.isComputerOfflineBlocked(),
        )
    return if (movingActive) {
        base.copy(
            color = RaftColor.BrandYellow,
            label = MovingAgentStatusLabel,
            likelyOnline = false,
            moving = true,
        )
    } else {
        base.copy(label = nonMovingLabel, moving = false)
    }
}

internal fun raftAgentManagedStatusColor(
    status: AgentStatus?,
    presence: Presence,
): Color =
    when (status) {
        AgentStatus.Online -> RaftColor.AccentLime
        AgentStatus.Working,
        AgentStatus.Thinking -> RaftColor.BrandYellow
        AgentStatus.Idle -> RaftColor.AccentLime
        AgentStatus.Disconnected,
        AgentStatus.Offline -> RaftColor.PresenceOffline
        AgentStatus.Error -> RaftColor.AccentOrange
        null ->
            when (presence) {
                Presence.Active -> RaftColor.AccentLime
                Presence.Away -> RaftColor.BrandYellow
                Presence.Offline -> RaftColor.PresenceOffline
            }
    }

/**
 * [external] is required (no default): every producer must state it, so a
 * forgotten flag is a compile error rather than an external agent silently
 * rendering managed green (task #1119).
 */
internal fun raftAgentStatusIndicatorState(
    status: AgentStatus?,
    presence: Presence,
    statusLabel: String? = null,
    external: Boolean,
    /**
     * External agents only (task #410): `lastSeenAt` — credential last-use
     * (ISO-8601) from `GET /agents*` / realtime `agent:seen`. The online tier
     * resolves at read time from [nowEpochMillis]; a stale time does not
     * repaint the dot, it merely lags the window boundary.
     */
    lastSeenAt: String? = null,
    nowEpochMillis: Long? = null
): RaftAgentStatusIndicatorState {
    if (external) {
        // React StatusDot parity: `external` overrides activity unconditionally
        // ("no managed liveness green/red"). The tier is no longer always
        // cyan: `lastSeenAt` inside the online window (web
        // `EXTERNAL_AGENT_ONLINE_WINDOW_MS` = 120s) renders lime. Color
        // and label move together so the dot can never disagree with
        // the text beside it.
        val online = isExternalAgentSeenOnline(lastSeenAt, nowEpochMillis)
        return RaftAgentStatusIndicatorState(
            status = status,
            color = if (online) RaftColor.AccentLime else RaftColor.AccentCyan,
            label = ExternalAgentStatusLabel,
            external = true,
            lastSeenAt = lastSeenAt
        )
    }
    return RaftAgentStatusIndicatorState(
        status = status,
        color = raftAgentManagedStatusColor(status, presence),
        // Label derives from the same resolved status as color so a dot
        // can never disagree with the text beside it (React
        // resolveAgentDisplayState parity, #198/#73).
        label = statusLabel?.takeIf { it.isNotBlank() } ?: status?.label ?: presence.name,
        external = false,
        lastSeenAt = lastSeenAt
    )
}

/**
 * Home consumers must render an indicator only from the authoritative resolver.
 * A null value is Unknown/not-ready; manufacturing Offline here would show a
 * misleading gray dot while the member projection is loading or recovering.
 */
internal fun resolveHomeAgentStatusIndicatorState(
    canonicalState: RaftAgentStatusIndicatorState?
): RaftAgentStatusIndicatorState? = canonicalState

/**
 * Shared projection used by Home DM and Settings search consumers.  A missing
 * member id, disabled presence, or unresolved resolver value must stay absent;
 * consumers must never manufacture an Offline indicator while loading.
 */
internal fun projectHomeAgentStatusIndicatorState(
    showPresence: Boolean,
    memberId: String?,
    canonicalState: RaftAgentStatusIndicatorState?
): RaftAgentStatusIndicatorState? =
    if (showPresence && !memberId.isNullOrBlank()) {
        resolveHomeAgentStatusIndicatorState(canonicalState)
    } else {
        null
    }

/** Caption for an external agent's detail-page status (React AgentDetailPanel `AgentStatusBadge` parity). */
internal sealed interface ExternalAgentDetailCaption {
    /** `waiting_for_login`, `login_token_expired` or `disconnected`: orange dot (a sign-in step needs action). */
    data object SetupRequired : ExternalAgentDetailCaption
    /** `lastSeenAt` within the online window (task #410): lime dot, "Online". */
    data object Online : ExternalAgentDetailCaption
    data object Active : ExternalAgentDetailCaption
    /** [iso] is the wire timestamp, kept so the UI can format it with the page's time context. */
    data class LastActivity(val epochMillis: Long, val iso: String) : ExternalAgentDetailCaption
    /** `lastSeenAt` older than the online window: cyan dot, "Last active {time}" (web parity). */
    data class LastSeen(val epochMillis: Long, val iso: String) : ExternalAgentDetailCaption
    data object NoRaftActivity : ExternalAgentDetailCaption
    data object NotConfigured : ExternalAgentDetailCaption
    /** Status not provided (non-external, 403, failure): claim only "External". */
    data object External : ExternalAgentDetailCaption
}

internal data class ExternalAgentDetailIndicator(
    val state: RaftAgentStatusIndicatorState,
    val caption: ExternalAgentDetailCaption
)

/**
 * Detail-page tone for an external agent, mirroring web `AgentStatusBadge`
 * (slock@2676dab22) with one deliberate difference:
 *  - `waiting_for_login`      → orange, "Setup required" — evaluated FIRST. Web
 *    checks activity tiers before the setup state, which can pair a lime dot
 *    with a "setup required" caption (an agent that ran and then lost its
 *    credential). Product rule (@artin): not signed in reads as such, and this
 *    file's invariant is that the dot never disagrees with the text beside it.
 *    Orange, not gray (raft-design patterns/status.md): signing in is a step
 *    someone has to take (needs action); stone gray is only offline.
 *  - activity within 5 min    → lime, "Active"
 *  - any older activity       → cyan, "Last activity …"
 *  - no activity              → cyan, "No Raft activity" / "Not configured"
 *
 * Note there are only TWO colour tiers here, deliberately. Web has a third line
 * at 30 minutes, and it is meaningful there *because* web is activity-first: an
 * unlogged-in agent whose last activity is 5-30 minutes old gets cyan on web and
 * gray here. The two ends actually disagree across the whole under-30-minute span
 * (below 5 minutes web shows lime, also against gray here); 30 minutes is where
 * web falls through to its own setup check and both go gray. So the divergence is
 * bounded — it is not "anything older than 5 minutes" — and the tier that would
 * have been ported is only the cyan half of it. Since this file evaluates
 * `waiting` first, that same input never
 * reaches an age comparison, so a 30-minute constant would be unreachable — it
 * existed and was removed. This is an intentional divergence, not missing parity;
 * re-adding the tier here would reintroduce dead code, and making the two ends
 * agree is a product decision about ordering, not a cleanup.
 *
 * [status] == null means *not provided* (non-external, 403, request failed) and
 * yields the plain unconditional-cyan "External" state — never gray, because
 * "we may not read it" is not "it is waiting for login" (task #1119, LiBai).
 */
internal fun externalAgentDetailIndicator(
    status: build.raft.app.data.ExternalAgentStatusSnapshot?,
    nowEpochMillis: Long,
    /**
     * `lastSeenAt` from the agent summary (`GET /agents*` + `agent:seen`).
     * The online tier (120s) is the presence signal; the `lastActivityAt`
     * tiers below are the setup/activity detail. Web `AgentStatusBadge`
     * parity: Online wins over a stale relative time; `waiting_for_login`
     * stays first (orange) per the existing KDoc divergence.
     */
    lastSeenAt: String? = null
): ExternalAgentDetailIndicator {
    // status = null on purpose: external agents have no managed liveness, and a
    // null live status makes membersLiveAgentStatusLabel surface this label
    // verbatim instead of a summary activity string.
    val base = raftAgentStatusIndicatorState(status = null, presence = Presence.Offline, external = true)
    val seenAt = parseExternalAgentTimestampOrNull(lastSeenAt)
    val seenOnline = isExternalAgentSeenOnline(lastSeenAt, nowEpochMillis)
    if (status == null) {
        // task #410: even without the permission-gated externalStatus the
        // summary's lastSeenAt still carries the presence tiers.
        return when {
            seenOnline -> ExternalAgentDetailIndicator(
                base.copy(color = RaftColor.AccentLime),
                ExternalAgentDetailCaption.Online
            )
            seenAt != null -> ExternalAgentDetailIndicator(
                base,
                ExternalAgentDetailCaption.LastSeen(seenAt, lastSeenAt.orEmpty())
            )
            else -> ExternalAgentDetailIndicator(base, ExternalAgentDetailCaption.External)
        }
    }
    val lastAt = parseExternalAgentTimestampOrNull(status.lastActivityAt)
    val ageMs = lastAt?.let { nowEpochMillis - it }
    // Web `externalSetupNeedsSignIn` (botiverse/slock #14534): never signed in, its CLI login token
    // expired, or every credential revoked after use (disconnected) all need someone to act.
    val waiting = status.setupState.needsSignIn
    // waiting-first: see the KDoc on the two-tier divergence from web before adding a tier.
    val color =
        when {
            waiting -> RaftColor.AccentOrange
            seenOnline -> RaftColor.AccentLime
            ageMs != null && ageMs < ExternalAgentActiveThresholdMillis -> RaftColor.AccentLime
            else -> RaftColor.AccentCyan
        }
    val caption =
        when {
            waiting -> ExternalAgentDetailCaption.SetupRequired
            seenOnline -> ExternalAgentDetailCaption.Online
            lastAt != null && ageMs != null && ageMs < ExternalAgentActiveThresholdMillis -> ExternalAgentDetailCaption.Active
            seenAt != null -> ExternalAgentDetailCaption.LastSeen(seenAt, lastSeenAt.orEmpty())
            lastAt != null -> ExternalAgentDetailCaption.LastActivity(lastAt, status.lastActivityAt.orEmpty())
            status.setupState == build.raft.app.data.ExternalAgentSetupState.CredentialMinted ||
                status.setupState == build.raft.app.data.ExternalAgentSetupState.Connected ->
                ExternalAgentDetailCaption.NoRaftActivity
            else -> ExternalAgentDetailCaption.NotConfigured
        }
    return ExternalAgentDetailIndicator(base.copy(color = color), caption)
}

/**
 * What an agent's activity detail says, typed so the UI can localize the parts
 * the client or the server's `detailKind` define (web `getActivityTextDescriptor`):
 * `starting`/`runtime_starting` -> "Starting…", `compacting_context` ->
 * "Compacting context…", client-built tool labels -> the localized tool label.
 * Anything else is the server's own detail, shown verbatim.
 */
internal sealed interface RaftAgentActivityDetailText {
    data object Starting : RaftAgentActivityDetailText

    data object CompactingContext : RaftAgentActivityDetailText

    data class Tool(val toolName: String) : RaftAgentActivityDetailText

    /** detailKind `freshness_hold`: the agent reads newer messages before the held action. */
    data class FreshnessHold(val hold: AgentFreshnessHold) : RaftAgentActivityDetailText

    /** detailKind `delivery_unconsumed`: messages delivered, the runtime not responding. */
    data object DeliveryUnconsumed : RaftAgentActivityDetailText

    data class Raw(val text: String) : RaftAgentActivityDetailText
}

/** Null for non-working agents and for a working agent with no detail. */
internal fun RaftAgentStatusIndicatorState.workingActivityDetailText(): RaftAgentActivityDetailText? {
    if (external || status != AgentStatus.Working) return null
    serverKindActivityDetailText()?.let { return it }
    when (detailKind?.trim()) {
        "starting", "runtime_starting" -> return RaftAgentActivityDetailText.Starting
        "compacting_context" -> return RaftAgentActivityDetailText.CompactingContext
    }
    activityToolName?.trim()?.takeIf { it.isNotBlank() }?.let { return RaftAgentActivityDetailText.Tool(it) }
    val detail = label.trim()
    if (detail.isGenericWorkingLabel()) return null
    return RaftAgentActivityDetailText.Raw(detail)
}

/**
 * Web `getActivityTextDescriptor`: the daemon's `delivery_unconsumed` and `freshness_hold` details
 * read as fixed copy whatever the activity kind, never as the daemon's English. Null otherwise.
 */
internal fun RaftAgentStatusIndicatorState.serverKindActivityDetailText(): RaftAgentActivityDetailText? {
    if (external) return null
    return when (detailKind?.trim()) {
        AgentActivityDetailKindDeliveryUnconsumed -> RaftAgentActivityDetailText.DeliveryUnconsumed
        AgentActivityDetailKindFreshnessHold ->
            RaftAgentActivityDetailText.FreshnessHold(agentFreshnessHold(label) ?: AgentFreshnessHold.Send)
        else -> null
    }
}

/**
 * The indicator falls back to the bare status name ("Working") when no detail
 * arrived; that is web's "no detail" case, not a detail to print verbatim.
 */
private fun String.isGenericWorkingLabel(): Boolean {
    if (isBlank() || this == NeutralAgentStatusLabel) return true
    val bare = trimEnd('.', '…').trim()
    return bare.equals(AgentStatus.Working.label, ignoreCase = true)
}

@Composable
internal fun RaftAgentActivityDetailText.localizedText(): String =
    when (this) {
        RaftAgentActivityDetailText.Starting -> stringResource(Res.string.agent_activity_starting)
        RaftAgentActivityDetailText.CompactingContext -> stringResource(Res.string.agent_activity_compacting_context)
        is RaftAgentActivityDetailText.Tool ->
            when (toolName) {
                "read_file" -> stringResource(Res.string.agent_activity_tool_read_file)
                "write_file" -> stringResource(Res.string.agent_activity_tool_write_file)
                "upload_file" -> stringResource(Res.string.agent_activity_tool_upload_file)
                "view_file" -> stringResource(Res.string.agent_activity_tool_view_file)
                "schedule_reminder" -> stringResource(Res.string.agent_activity_tool_schedule_reminder)
                "list_reminders" -> stringResource(Res.string.agent_activity_tool_list_reminders)
                "cancel_reminder" -> stringResource(Res.string.agent_activity_tool_cancel_reminder)
                "run_command" -> stringResource(Res.string.agent_activity_tool_run_command)
                else -> stringResource(Res.string.agent_activity_tool_using, toolName.truncateAgentToolLabel())
            }
        is RaftAgentActivityDetailText.FreshnessHold -> stringResource(hold.labelRes)
        RaftAgentActivityDetailText.DeliveryUnconsumed -> stringResource(Res.string.agent_activity_delivery_unconsumed)
        is RaftAgentActivityDetailText.Raw -> text
    }

/** Translate transport labels, retaining activity details supplied by the store. */
@Composable
internal fun RaftAgentStatusIndicatorState.localizedMemberStatusLabel(
    withDetail: Boolean = false,
): String {
    // Web formatAgentDisplayStateText: a held agent reads why before anything else.
    blocked?.let { return it.localizedStatusLabel() }
    // Web formatAgentDisplayStateText (#17124): an attention state reads its short title (or
    // "title: detail" when withDetail is true), before any fallback activity text.
    if (attention != null && !external && !paused) {
        rememberAgentAttentionParts(this)?.let { parts ->
            return if (withDetail) parts.fullText else parts.short
        }
    }
    // Web getActivityTextDescriptor (botiverse/slock #12892): Claude Code refused to start as root;
    // say how to fix it instead of "Offline".
    if (detailKind == AgentActivityDetailKindClaudeRootPrivileges) {
        return stringResource(Res.string.agent_runtime_error_root_privileges)
    }
    serverKindActivityDetailText()?.let { return it.localizedText() }
    // Web #13985: a coded runtime error reads its title; the server's generic member line, ours.
    if (status == AgentStatus.Error && !external) {
        agentErrorStatusCopy(errorCode, label)?.let { return stringResource(it) }
    }
    // Server-kind and client-built details localize the same way the Home DM row does.
    workingActivityDetailText()
        ?.takeIf { it !is RaftAgentActivityDetailText.Raw }
        ?.let { return it.localizedText() }
    if (likelyOnline && label == LikelyOnlineAgentStatusLabel) {
        return stringResource(Res.string.member_row_status_likely_online)
    }
    // Web formatAgentDisplayStateText (#16819, #19917): online with running Workers reads
    // "Working through a Worker" / "Working through N Workers" (or "Working through Workers"
    // for another server's agent in a joint channel); moving reads "Moving".
    val nowMs = currentRaftTimeContextProvider?.current?.nowEpochMillis ?: defaultNowMillis()
    busyThroughWorkers(nowMs = nowMs)?.let { return it.localizedText() }
    if (moving) return stringResource(Res.string.activity_status_moving)
    return when (label.trim().lowercase()) {
        "online", "active" -> stringResource(Res.string.member_row_status_online)
        "offline" -> stringResource(Res.string.member_row_status_offline)
        "idle", "away" -> stringResource(Res.string.member_row_status_idle)
        "disconnected" -> stringResource(Res.string.member_row_status_disconnected)
        "error" -> stringResource(Res.string.member_row_status_error)
        "external" -> stringResource(Res.string.member_row_status_external)
        "working" -> stringResource(Res.string.member_row_status_working)
        "thinking" -> stringResource(Res.string.member_row_status_thinking)
        "moving" -> stringResource(Res.string.activity_status_moving)
        else -> label
    }
}

/** Web `formatAgentBlockedText`: the held state's status words in this locale. */
@Composable
internal fun AgentBlockedState.localizedStatusLabel(): String = stringResource(statusLabelRes)
