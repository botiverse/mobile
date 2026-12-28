package build.raft.app.data

import build.raft.app.network.RaftAuthMeSingleFlight
import build.raft.app.network.RaftProcessNetworkRequestLifetime
import build.raft.app.network.raftDeviceMonotonicClockSnapshotOrNull
import build.raft.app.shell.RaftBesideMemoryRepository
import build.raft.app.RaftComputersRackToolbarStore
import build.raft.app.image.raftClearAttachmentImageCaches
import build.raft.app.image.raftClearImageCaches
import build.raft.app.image.raftEvictAttachmentImageCaches
import build.raft.app.resources.raftSystemPreferredLanguageTagsOrEmpty
import build.raft.app.toJointConnectionsDurableRecord
import build.raft.app.toJointConnectionsSnapshot
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Loader
import build.raft.app.host.HostCapabilities
import build.raft.app.RaftComposerDraftUploads
import build.raft.app.SharedThreadComposerDraftAccount
import build.raft.app.SharedThreadComposerDraftAccountStore
import build.raft.app.SharedThreadComposerDraftAccounts
import build.raft.app.SharedThreadComposerDraftJournalCleanup
import build.raft.app.SharedThreadComposerDraftPersistSlice
import build.raft.app.SharedThreadComposerDraftPersistence
import build.raft.app.CoroutineThreadComposerDraftPersistenceScheduler
import build.raft.app.ChannelSettingsSnapshotCache
import build.raft.app.ChannelSettingsResourceSpec
import build.raft.app.normalizedNonDmChannelTypeOrNull
import build.raft.app.KeyValuePixelAvatarStore
import build.raft.app.ProcessAttachmentAuthScopes
import build.raft.app.ReplyCacheProvenance
import build.raft.app.isCurrentOrSuccessorForLocalSend
import build.raft.app.replyCacheOwnerScopeId
import build.raft.app.thread.SharedThreadMessageStore
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.sharedThreadTimelineOwnerScopeId
import build.raft.app.RaftPixelAvatarRuntime
import build.raft.app.RaftPlatformLogHint
import build.raft.app.shell.SharedForegroundBannerStore
import build.raft.app.data.realtime.MessageSeqEnvelope
import build.raft.app.data.realtime.RaftRealtimeConnectionCauses
import build.raft.app.data.realtime.MessageShadowObserver
import build.raft.app.data.realtime.MessageSeqRecoveryPolicy
import build.raft.app.data.realtime.MessageSeqRecoveryState
import build.raft.app.data.realtime.MessageSeqRepairBatch
import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.data.realtime.RaftRealtimeSessionHealth
import build.raft.app.data.realtime.RealtimeAppliedSeqCursorStore
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.refreshPixelAvatarsFromWeb
import build.raft.app.RaftLogLevel
import build.raft.app.raftAvatarImageCandidates
import build.raft.app.raftLogError
import build.raft.app.raftLogInfo
import build.raft.app.raftLogWarn
import build.raft.app.model.AgentActivitySubscribed
import build.raft.app.model.AgentCreated
import build.raft.app.model.ChannelId
import build.raft.app.model.ChannelViewerAuthority
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.Heartbeat
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.Message
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageUpdated
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.AgentStatus
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.ServerFeaturesChanged
import build.raft.app.model.ServerPlanUpdated
import build.raft.app.model.ServerAppearanceUpdated
import build.raft.app.model.UserProfileUpdated
import build.raft.app.model.ProductFeedbackUnreadUpdated
import build.raft.app.model.ServerNotificationPreferencesChanged
import build.raft.app.model.RaftServerThemeLook
import build.raft.app.model.SyncResumeResponse
import build.raft.app.model.TaskCreated
import build.raft.app.model.TaskDeleted
import build.raft.app.model.TaskId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageType
import build.raft.app.model.TaskSummary
import build.raft.app.model.TaskUpdated
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.RaftRequestScheduler
import build.raft.app.network.createPlatformRaftHttpExecutor
import build.raft.app.network.raftNetworkKmmRecoveryEnvironmentId
import build.raft.app.network.raftNetworkLogLevel
import build.raft.app.network.sync.AttachmentCommentsReadCacheV2
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.CanonicalFinalPreparedCommitStep
import build.raft.app.network.sync.CanonicalMessageFoldInput
import build.raft.app.network.sync.CanonicalMessageFoldKind
import build.raft.app.network.sync.CanonicalMessageV2BaselineCoordinator
import build.raft.app.network.sync.CanonicalMessageV2CanaryOutcome
import build.raft.app.network.sync.CanonicalMessageV2DurableLastKnownReader
import build.raft.app.network.sync.CanonicalMessageV2DurableAccessEvictor
import build.raft.app.network.sync.CanonicalMessageV2LocalWriteApplier
import build.raft.app.network.sync.SyncCoreLocalMessageWriteCoordinator
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.network.sync.SyncCoreViewerStateWrite
import build.raft.app.network.sync.SyncCoreViewerStateWriteCoordinator
import build.raft.app.network.sync.SyncCoreViewerWriteSource
import build.raft.app.network.sync.ThreadDurableAccessEvictor
import build.raft.app.network.sync.ThreadEnteredScopeSnapshotLoader
import build.raft.app.network.sync.ThreadDurablePageExtender
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.CanonicalMessageV2ProductionCanary
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.MessagePreviewIngestionCoordinator
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.toThreadMessageItem
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.LegacyRealtimeDedupKey
import build.raft.app.network.sync.PreparedCurrentGrantMessageCommitDisposition
import build.raft.app.network.sync.purgeSyncCoreMessagesV1Rows
import build.raft.app.network.sync.SqlDelightCanonicalMessageV2Store
import build.raft.app.network.sync.ThreadDurableLastKnownReader
import build.raft.app.network.sync.ReadStateV1ProductionCanary
import build.raft.app.network.sync.ReadStateV1DestinationPublication
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.ProcessReadStateV1DiagnosticOverride
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.app.network.sync.SqlDelightReadStateV1Store
import build.raft.app.network.sync.SyncCoreMessageShadowFoldLane
import build.raft.app.network.sync.SyncCoreMessageShadowObserver
import build.raft.app.network.sync.SyncCoreMessageShadowTelemetry
import build.raft.app.network.sync.SyncCoreReactionShadowLane
import build.raft.app.network.sync.PartitionDenialReason
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.time.Duration
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.coroutines.EmptyCoroutineContext

private const val SHARED_AUTH_LOG_TAG = "SlockSharedAuth"

// Pixel-avatar runtime refresh (task #352) waits out the startup window before
// fetching: first screen must not compete with this non-urgent request, and the
// per-client jitter keeps a web deploy from triggering a synchronized spike.
private const val PixelAvatarRefreshDelayMinMs = 10_000L
private const val PixelAvatarRefreshDelayMaxMs = 60_000L
private const val SharedCanonicalFinalSinkCapacity = 64
/** Diagnostics reason of the agents/Computers read after a switch no socket connect followed. */
private const val ServerSwitchCatchUpReason = "server_switch_catch_up"
/** Diagnostics reason of the periodic agents/Computers read while the app stays in front. */
private const val AgentStatusReconcileReason = "agent_status_reconcile"

private fun logSharedAuthDiagnostic(
    prefix: String,
    message: String,
    hint: RaftPlatformLogHint = RaftPlatformLogHint.None
) {
    val line = "$prefix $message"
    raftLogInfo(SHARED_AUTH_LOG_TAG, line, hint)
}

private fun sharedInfoLogger(
    tag: String,
    prefix: String = "",
    hint: RaftPlatformLogHint = RaftPlatformLogHint.None
): (String) -> Unit =
    { message ->
        raftLogInfo(tag, if (prefix.isBlank()) message else "$prefix $message", hint)
    }

/** One finished agent voice call to the client trace receiver ([AGENT_VOICE_CALL_ENDED_TRACE_EVENT]). */
private fun emitAgentVoiceCallEnded(summary: AgentVoiceCallEndSummary) {
    RaftClientTraceEvents.sender.emit(
        serverId = summary.serverId,
        name = AGENT_VOICE_CALL_ENDED_TRACE_EVENT,
        attrs = agentVoiceCallEndedTraceAttrs(summary),
    )
}

/** Warn, except routine request start/finish lines, which are info ([raftNetworkLogLevel]). */
private fun sharedNetworkLogger(tag: String, prefix: String): (String) -> Unit =
    { message ->
        val line = "$prefix $message"
        when (raftNetworkLogLevel(message)) {
            RaftLogLevel.Info -> raftLogInfo(tag, line)
            else -> raftLogWarn(tag, line)
        }
    }

private fun sharedWarnLogger(
    tag: String,
    prefix: String = "",
    hint: RaftPlatformLogHint = RaftPlatformLogHint.None
): (String) -> Unit =
    { message ->
        raftLogWarn(tag, if (prefix.isBlank()) message else "$prefix $message", hint)
    }

private fun sharedErrorLogger(tag: String, prefix: String = ""): (String) -> Unit =
    { message ->
        raftLogError(tag, if (prefix.isBlank()) message else "$prefix $message")
    }

internal const val ServerFeatureFlagRefreshIntervalMillis = 60_000L

/**
 * Reads the selected server's flags at once, then every [intervalMillis] while the app is in the
 * foreground ([RaftProcessForegroundGate]): hidden, it reads nothing; back in front it reads once at
 * once if a read came due meanwhile.
 */
internal suspend fun refreshSelectedServerFeatureFlags(
    intervalMillis: Long = ServerFeatureFlagRefreshIntervalMillis,
    wait: suspend (Long) -> Unit = { delay(it) },
    foreground: StateFlow<Boolean> = RaftProcessForegroundGate.foreground,
    nowMillis: () -> Long = ::raftForegroundGateNowMillis,
    refresh: suspend () -> Unit
) {
    require(intervalMillis > 0L) { "feature flag refresh interval must be positive" }
    repeatWhileProcessForeground(
        intervalMillis = intervalMillis,
        foreground = foreground,
        runImmediatelyOnStart = true,
        wait = wait,
        nowMillis = nowMillis,
        block = refresh,
    )
}

private const val ProcessRealtimeAuthorityScopeKey = "process-realtime-host"
private const val ProcessRealtimeAuthorityRegistrationId = "process-realtime-host-owner"

internal fun createSharedRealtimeAuthorityProvider(
    registry: RealtimeAuthorityRegistry,
    authStore: RaftAuthSessionStore,
    authEvents: RaftAuthSessionEventSource,
    currentEnvironmentId: () -> String,
    diagnosticsLogger: (String) -> Unit = {},
    canonicalFinalIntegration: RealtimeCanonicalFinalSinkIntegrationSeam? = null,
    // REQUIRED at the production creation seam: a provider that can publish
    // presence-capable grants must carry the binding-readiness hook —
    // test-only constructions use the RealtimeAuthorityProvider constructor
    // default directly.
    onAuthRevisionAdvanced: (RealtimeAuthRevision) -> Unit,
    // Production passes the typed account binding transition here (it then replaces
    // [onAuthRevisionAdvanced]); see processAccountBindingTransition.
    onAuthBindingAdvanced: ((RealtimeAuthRevision, RaftAuthSessionState) -> Unit)? = null,
): RealtimeAuthorityProvider =
    RealtimeAuthorityProvider(
        registry = registry,
        authStore = authStore,
        authEvents = authEvents,
        currentEnvironmentId = currentEnvironmentId,
        diagnosticsLogger = diagnosticsLogger,
        canonicalFinalIntegration = canonicalFinalIntegration,
        onAuthRevisionAdvanced = onAuthRevisionAdvanced,
        onAuthBindingAdvanced = onAuthBindingAdvanced,
    )

/**
 * The owner a realtime `channel:members-updated` acts for: the account of the grant it was admitted under
 * ([admission]), and only while the current auth binding ([context]) is still that grant's account AND
 * authority generation (the same check as the transport rebaseline). Otherwise null (a no-op): an account
 * switch racing the delivery never acts on the next account's lists.
 *
 * A null [admission] is a no-op too. That is the canonical-final surface delivery, which carries no grant and
 * so, like its presence and activity-unread writes, must not act; it only carries gateway-admitted message
 * frames, and a `channel:members-updated` (no message fold input) always takes the grant-admitted path.
 */
internal fun channelMembersUpdatedOwnerOrNull(
    context: ProcessPresenceAuthContext?,
    admission: RealtimePresenceAdmission?,
    serverId: String,
): AuthenticatedRouteOwner? {
    if (admission == null || context == null) return null
    if (context.accountId != admission.principalId || context.authorityGeneration != admission.authGeneration) return null
    val owner = context.ownerFor(serverId) ?: return null
    return AuthenticatedRouteOwner(owner.environmentId, owner.accountId, owner.serverId).normalizedOrNull()
}

/**
 * The provider's `channel:members-updated` apply: the owner is captured on the delivery path (see
 * [channelMembersUpdatedOwnerOrNull]); the reloads run off it in [scope] (network requests; a burst coalesces
 * per store), pinned to that owner, so an account switch before they run makes them a no-op.
 */
internal fun launchChannelMembersUpdated(
    scope: CoroutineScope,
    context: ProcessPresenceAuthContext?,
    admission: RealtimePresenceAdmission?,
    serverId: String,
    channelId: String?,
    stores: () -> List<SharedServerMembersStore>,
) {
    val owner = channelMembersUpdatedOwnerOrNull(context, admission, serverId) ?: return
    scope.launch {
        applyChannelMembersUpdated(
            stores(),
            ServerId(owner.serverId),
            channelId?.let(::ChannelId),
            expectedOwner = owner,
        )
    }
}

internal fun createSharedRealtimeDomainEventOwner(
    tasksDataStore: SharedTasksDataStore?,
    cursorStore: RealtimeAppliedSeqCursorStore?,
    authorityProvider: RealtimeAuthorityProvider,
    onAgentDeleted: (suspend (serverId: String, agentId: String) -> Unit)? = null,
    onChannelMembersUpdated: (suspend (serverId: String, channelId: String?, admission: RealtimePresenceAdmission?) -> Unit)? = null,
): SharedRealtimeDomainEventOwner =
    SharedRealtimeDomainEventOwner(
        tasksDataStore = tasksDataStore,
        onAgentDeleted = onAgentDeleted,
        onChannelMembersUpdated = onChannelMembersUpdated,
        cursorStore = cursorStore,
        runIfCurrentGrant = authorityProvider::runIfCurrentGrant,
        runWithCurrentMessageGrant = authorityProvider::runWithCurrentMessageGrant,
        canonicalFinalOwnerGateway = authorityProvider.canonicalFinalOwnerGatewayOrNull(),
    )

internal fun interface RaftSharedCanonicalFinalIntegrationFactory {
    fun create(
        scope: RaftSharedCanonicalFinalIntegrationFactoryScope,
    ): RealtimeCanonicalFinalSinkIntegrationSeam
}

/**
 * Production-owned dependencies for an optional canonical-final integration. The normal provider factory passes
 * no integration factory, so none of these dormant objects exist in production today. A bound host factory can
 * only ask this scope to compose the seam from the exact registry/auth/flags/directory/router graph created by the
 * one full [RaftSharedStoreProvider.create] call; it cannot replace the authority provider or any of its owners.
 */
internal class RaftSharedCanonicalFinalIntegrationFactoryScope internal constructor(
    val registry: RealtimeAuthorityRegistry,
    val authStore: KeyValueAuthSessionStore,
    val authEvents: RaftAuthSessionEventSource,
    val crossProcessAuthEvents: RaftAuthSessionEvents,
    val serverFeatureFlags: SharedServerFeatureFlags,
    val diagnosticsLogger: (String) -> Unit,
    val registrationDirectory: RealtimeCanonicalFinalSinkRegistrationDirectory,
    private val createLazyRouter: () -> RealtimeCanonicalFinalSinkLazyRouter,
) {
    fun createIntegration(t4FlagKey: String): RealtimeCanonicalFinalSinkIntegrationSeam =
        RealtimeCanonicalFinalSinkIntegrationSeam(
            snapshotForServer = { serverId -> serverFeatureFlags.snapshotFor(ServerId(serverId)) },
            registrationDirectory = registrationDirectory,
            t4FlagKey = t4FlagKey,
            lazyRouterFactory = createLazyRouter,
        )
}

internal data class RaftSharedStoreProviderRequest(
    val eventBus: RaftEventBus,
    val source: String,
    val host: HostCapabilities,
)

internal fun interface RaftSharedStoreProviderFactory {
    fun create(request: RaftSharedStoreProviderRequest): RaftSharedStoreProvider
}

internal class RaftSharedStoreFactoryBindingHandle internal constructor(
    internal val ownerToken: Any,
    internal val bindingToken: Any,
)

internal class RaftSharedStoreRegistryState<T : Any, A>(
    private val defaultFactory: (A) -> T,
    private val updateExisting: (T, A) -> Unit,
    private val onInstanceChanged: ((T?) -> Unit)? = null,
) {
    private data class BoundFactory<A, T : Any>(
        val token: Any,
        val factory: (A) -> T,
    )

    private val lock = SynchronizedObject()
    private val ownerToken = Any()
    private var boundFactory: BoundFactory<A, T>? = null

    /**
     * Written only under [lock]; read without it by [currentOrNull], so a UI thread asking whether
     * the store exists never waits behind a creation running on another thread (#113).
     */
    @Volatile
    private var instance: T? = null

    fun currentOrNull(): T? = instance

    fun bindFactoryBeforeFirstGet(factory: (A) -> T): RaftSharedStoreFactoryBindingHandle =
        synchronized(lock) {
            check(instance == null) { "shared store factory binding is sealed after first get" }
            val token = Any()
            boundFactory = BoundFactory(token = token, factory = factory)
            RaftSharedStoreFactoryBindingHandle(ownerToken = ownerToken, bindingToken = token)
        }

    fun unbindFactoryBeforeFirstGet(handle: RaftSharedStoreFactoryBindingHandle): Boolean =
        synchronized(lock) {
            if (instance != null || handle.ownerToken !== ownerToken) return@synchronized false
            val current = boundFactory ?: return@synchronized false
            if (current.token !== handle.bindingToken) return@synchronized false
            boundFactory = null
            true
        }

    fun get(arguments: A): T =
        synchronized(lock) {
            instance?.let { current ->
                updateExisting(current, arguments)
                return@synchronized current
            }
            create(arguments)
        }

    /**
     * The instance, created here when there is none, without [updateExisting]: for a creator off
     * the UI thread (the database launch gate), which leaves the per-caller update to its UI
     * thread's own [get] (#113).
     */
    fun getOrCreateWithoutUpdate(arguments: A): T =
        synchronized(lock) { instance ?: create(arguments) }

    private fun create(arguments: A): T {
        val created = (boundFactory?.factory ?: defaultFactory)(arguments)
        instance = created
        onInstanceChanged?.invoke(created)
        return created
    }

    /** Tests that build the provider (a page rendered whole) drop it again, so later tests start without one. */
    fun clearForTests() {
        synchronized(lock) {
            instance = null
            boundFactory = null
            onInstanceChanged?.invoke(null)
        }
    }
}

internal class RaftSharedStoreRegistryAccess<T : Any, A>(
    defaultFactory: (A) -> T,
    updateExisting: (T, A) -> Unit,
    onInstanceChanged: ((T?) -> Unit)? = null,
) {
    private val state = RaftSharedStoreRegistryState(defaultFactory, updateExisting, onInstanceChanged)

    fun currentOrNull(): T? = state.currentOrNull()

    fun bindFactoryBeforeFirstGet(factory: (A) -> T): RaftSharedStoreFactoryBindingHandle =
        state.bindFactoryBeforeFirstGet(factory)

    fun unbindFactoryBeforeFirstGet(handle: RaftSharedStoreFactoryBindingHandle): Boolean =
        state.unbindFactoryBeforeFirstGet(handle)

    fun get(arguments: A): T = state.get(arguments)

    fun getOrCreateWithoutUpdate(arguments: A): T = state.getOrCreateWithoutUpdate(arguments)

    fun clearForTests() = state.clearForTests()
}

internal class ProcessReadReceiptOwnerLifecycle(
    private val readCurrentOwners: suspend () -> Set<ReadReceiptOwner>,
    private val readVisibleOrActiveOwners: () -> Set<ReadReceiptOwner>,
    private val revokeOwner: (ReadReceiptOwner) -> Unit,
) {
    private var knownOwners: Set<ReadReceiptOwner> = emptySet()
    private var revokedOwners: Set<ReadReceiptOwner> = emptySet()

    suspend fun initialize() {
        knownOwners = readCurrentOwners()
        revokedOwners = revokedOwners - knownOwners
    }

    suspend fun reconcile() {
        val currentOwners = readCurrentOwners()
        val newlyRevoked = ((knownOwners + readVisibleOrActiveOwners()) - currentOwners) - revokedOwners
        newlyRevoked.forEach(revokeOwner)
        revokedOwners = (revokedOwners + newlyRevoked) - currentOwners
        knownOwners = currentOwners
    }
}

internal fun CoroutineScope.observeProcessReadReceiptAuthLifecycle(
    events: SharedFlow<AuthSessionEvent>,
    lifecycle: ProcessReadReceiptOwnerLifecycle,
) = launch {
    lifecycle.initialize()
    events.collect { event ->
        if (event is AuthSessionEvent.Authenticated || event is AuthSessionEvent.Cleared) {
            lifecycle.reconcile()
        }
    }
}

/**
 * Keys whose diagnostic override is resolved centrally inside [SharedServerFeatureFlags] rather
 * than by a dedicated consumer wrapper.
 *
 * `activity_pins_v0` and `mention_nicknames_v0` are read through [SharedServerFeatureFlags]
 * (`isActivityPinsEnabled` / `isMentionNicknamesEnabled`) across both Compose and non-Compose
 * stores (`SharedActivityPinsStore`, `SharedActivityStore`, shell-level flag refresh prefetch),
 * so resolving their process-local Diagnostics override centrally keeps every consumer consistent.
 *
 * All other keys in [DiagnosticFeatureFlagOverrideRegistry.supportedKeys]
 * (`sync_core_read_state_v1`, `mobile_activity_stable_order_v1`,
 * `thread_markdown_single_paragraph_light_v0`, `mobile_web_container_v1`,
 * `mobile_realtime_pull_refresh_off_v0`, `mobile_text_autospace_v0`,
 * `activity_reply_line_v0`, `agent_profile_v2`, `mobile_ios_native_text_input_v0`,
 * `video_send_compression_v0`, `reminder_runs_v0`, `agent_dm_policy_v0`,
 * `dictation_voice_processing_v0`) read raw server state via
 * [SharedServerFeatureFlags.isEnabled] and invoke [DiagnosticFeatureFlagOverrideRegistry.decide]
 * or `snapshot()` at their own consumer sites (including channel-exact `sync_core_read_state_v1`).
 * Applying the override centrally for them would double-apply decisions and overwrite recorded
 * `serverEffective` evidence with the overridden boolean.
 */
internal val SERVER_FEATURE_FLAG_CENTRAL_DIAGNOSTIC_OVERRIDE_KEYS: Set<String> =
    setOf(
        ACTIVITY_PINS_FEATURE_FLAG_KEY,
        MENTION_NICKNAMES_FEATURE_FLAG_KEY,
        TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY,
    )

internal fun createServerFeatureFlagDiagnosticOverride(
    registry: DiagnosticFeatureFlagOverrideRegistry,
    currentEnvironmentId: () -> String,
    currentAccountId: () -> String?,
    centralKeys: Set<String> = SERVER_FEATURE_FLAG_CENTRAL_DIAGNOSTIC_OVERRIDE_KEYS,
): ServerFeatureFlagDiagnosticOverride =
    ServerFeatureFlagDiagnosticOverride { serverId, key, serverEffective ->
        if (key !in centralKeys || key !in registry.supportedKeys) {
            return@ServerFeatureFlagDiagnosticOverride serverEffective
        }
        val normalizedEnv = currentEnvironmentId().trim().trimEnd('/')
        val normalizedAccount = currentAccountId()?.trim().orEmpty()
        val normalizedServer = serverId?.value?.trim().orEmpty()
        if (normalizedEnv.isNotEmpty() && normalizedAccount.isNotEmpty() && normalizedServer.isNotEmpty()) {
            registry.decide(
                key = key,
                serverEffective = serverEffective,
                scope =
                    DiagnosticFeatureFlagScope(
                        environmentId = normalizedEnv,
                        accountId = normalizedAccount,
                        serverId = normalizedServer,
                    ),
            ).finalEffective
        } else {
            val snapshot = registry.snapshot(key)
            if (!snapshot.entitled) {
                serverEffective
            } else {
                when (snapshot.mode) {
                    DiagnosticFeatureFlagOverrideMode.Server -> serverEffective
                    DiagnosticFeatureFlagOverrideMode.ForceOff -> false
                    DiagnosticFeatureFlagOverrideMode.ForceOn -> true
                }
            }
        }
    }

internal class RaftSharedStoreProvider private constructor(
    private val host: HostCapabilities,
    private val sqlDatabase: RaftSqlDatabase,
    private val authKeyValueStore: RaftKeyValueStore,
    private val sharedPreferenceStore: RaftKeyValueStore,
    /** Durable member avatar references shared by every members store (Hands dd79da45). */
    private val memberAvatarRefStore: RaftMemberAvatarRefStore,
    /** Durable joint-channel actor references shared by every members store (#proj-mobile:#290). */
    private val jointActorRefStore: RaftJointActorRefStore,
    /** Durable server rosters shared by every members store (data-layer plan step 3). */
    private val serverMembersDurableStore: RaftServerMembersDurableStore,
    private val apiEnvironmentKeyValueStore: RaftKeyValueStore,
    override val authStore: KeyValueAuthSessionStore,
    val authSessionEvents: RaftAuthSessionEvents,
    val authDataSource: SharedAuthDataSource,
    val authLossFunnel: SharedAuthLossFunnel,
    val authRuntimeCapabilityStore: SharedAuthRuntimeCapabilityStore,
    override val networkClient: RaftNetworkClient,
    override val serviceNoticeStore: ServiceNoticeStore,
    private val serverSignOutRetry: ServerSignOutRetryCoordinator,
    private val networkReachabilityGates: RaftHostReachabilityGates,
    /** The app's shared request scheduler: capped for a moment after a reconnect (#proj-mobile:#504). */
    private val networkRequestScheduler: RaftRequestScheduler,
    private val scopedNetworkClientFactory: (RaftAuthSessionStore) -> RaftNetworkClient,
    private val ownerScopedNetworkClientFactory: (RaftAuthSessionStore, String) -> RaftNetworkClient,
    override val serverFeatureFlags: SharedServerFeatureFlags,
    private val canonicalMessageV2Canary: CanonicalMessageV2ProductionCanary,
    private val canonicalMessageV2GenerationEngine: CanonicalMessageV2GenerationEngine,
    val localDataStore: ComposeLocalDataStore,
    internal val avatarCacheMetadataStore: RaftAvatarCacheMetadataStore,
    internal val avatarCacheCoordinator: RaftAvatarCacheCoordinator,
    override val avatarCacheRuntime: RaftAvatarCacheRuntime,
    internal val avatarMountedBinding: RaftAvatarMountedBinding,
    val agentDetailStore: SharedAgentDetailStore,
    val agentPanelTabOrderStore: SharedAgentPanelTabOrderStore,
    val tasksDataStore: SharedTasksDataStore,
    val serverMembersStore: SharedServerMembersStore,
    private val processServerMembersCore: ProcessServerMembersCore,
    private val agentMovingTracker: AgentMovingTracker,
    private val processMemberPresenceRegistry: ProcessMemberPresenceRegistry,
    val activityUnreadSummaryStore: ProcessActivityUnreadStore,
    /**
     * Shares one random `afterDrop` reconnect wait across Activity/Home (`SharedHomeShellStore`),
     * Activity unread summary (`ProcessActivityUnreadStore`), and followed-task unread
     * (`SharedFollowedTaskUnreadStore`) so they fire as one catch-up wave (`#wg-mobile-sync:#543`).
     */
    internal val afterDropCatchUpScheduler: RaftAfterDropCatchUpScheduler,
    private val presenceOwnerResolver: (String) -> ProcessServerMembersOwner?,
    private val presenceOwnerFlowResolver: (String) -> Flow<ProcessServerMembersOwner?>,
    private val presenceWriteResolver: (String) -> ProcessPresenceWrite?,
    private val replyCacheAuthContext: StateFlow<ProcessPresenceAuthContext?>,
    /** [replyCacheAuthContext], typed: destructive followers key on this (architecture review B). */
    private val accountBinding: StateFlow<RaftAccountBinding<ProcessPresenceAuthContext>>,
    private val memberPresenceRealtimeSink: (RealtimePresenceAdmission, MemberPresenceUpdated) -> Unit,
    /** Non-coarse `agent:activity` realtime signals for open Working Now rows (`slock#19525`). */
    internal val agentActivityPushSignals: RaftAgentActivityPushSignals = RaftAgentActivityPushSignals(),
    /** Process-wide local message-delete overlay (`slock#19515`, Undo-aware). */
    internal val localMessageDeleteOverlay: RaftLocalMessageDeleteOverlay = RaftLocalMessageDeleteOverlay(),
    val composerDraftPersistSlice: SharedThreadComposerDraftPersistSlice,
    private val activityPersistStorage: SharedActivityPersistStorage,
    private val activityPersistSlice: MviPersistSlice<SharedActivityState, SharedActivityIntent>,
    val homeSavedStateCache: SharedHomeSavedStateCache,
    /**
     * Offline-first resources (persistence audit item 4): every resource's durable rows, wiped once on
     * auth-terminal cleanup and per server on lost access. New resources need no cleanup wiring.
     */
    internal val offlineResourceCache: RaftOfflineResourceCache,
    /** Channel / thread member lists offline (rows only, never permission flags). */
    private val channelMembersOffline: SharedChannelMembersOffline,
    private val homeIdentityPersistSlice: MviPersistSlice<SharedHomeState, SharedHomeIntent>,
    override val apiEnvironmentStore: SharedApiEnvironmentStore,
    val eventBus: RaftEventBusRelay,
    val realtimeDomainEventOwner: SharedRealtimeDomainEventOwner,
    val realtimeAuthorityProvider: RealtimeAuthorityProvider,
    val messageTranslationStore: SharedMessageTranslationStore,
    val messageBodyFontSizeStore: SharedMessageBodyFontSizeStore,
    val threadMessageStore: SharedThreadMessageStore,
    val threadPayloadStore: SharedThreadPayloadStore,
    /** Offline cache read entry (task #1123): durable V2 last-known frame for thread screens. */
    internal val threadDurableLastKnownReader: ThreadDurableLastKnownReader,
    /** Offline cache write entry (task #1124): entered channel's REST page → V2 baseline. */
    internal val threadEnteredScopeSnapshotLoader: ThreadEnteredScopeSnapshotLoader,
    /** Offline cache paging entry (task #168): adjacent older / newer pages → the same V2 window. */
    internal val threadDurablePageExtender: ThreadDurablePageExtender,
    /** Lost-access eviction (data-layer plan, Tenny rule 2) for the same V2 partition. */
    internal val threadDurableAccessEvictor: ThreadDurableAccessEvictor,
    internal val threadPendingSendJournal: ThreadPendingSendJournal,
    internal val pendingOutboxStore: RaftPendingOutboxStore,
    internal val accountReLoginReconciliationGate: AccountReLoginReconciliationGate,
    internal val preservedOutboxReLoginCoordinator: PreservedOutboxReLoginCoordinator,
    private val signOutClearedLocalDataBindingsLock: SynchronizedObject,
    private val signOutClearedLocalDataBindings: MutableSet<Pair<String, String>>,
    private val lastRetiredAuthBindingRef: MutableStateFlow<ProcessPresenceAuthContext?>,
    val channelSettingsSnapshotCache: ChannelSettingsSnapshotCache,
    /** The header's `GET channels/{id}` detail as an offline resource (stand-in on a cold / offline open). */
    internal val storedConversationDetails: StoredConversationDetails,
    val foregroundReconciler: SharedForegroundReconciler,
    private val homeStoreScope: CoroutineScope,
    private val homeActivityStoreScope: CoroutineScope,
    val threadSendScope: CoroutineScope,
    /**
     * Process-wide canonical channel entity store (`#proj-mobile:#778`), sibling to
     * [channelAuthorityStore]: single source of truth for non-DM channel metadata across Home,
     * Thread headers, Channel Settings, Activity, Tasks, Search/Saved, and Artifacts.
     */
    override val channelEntityStore: SharedChannelEntityStore =
        SharedChannelEntityStore(
            logger = sharedInfoLogger("SlockChannelEntity", "channel_entity"),
        ),
) : RaftDataStoreProvider {
    /** Session-scoped SyncCore thread replies store (`#raft-architecture:#87`), backed by [threadDurableLastKnownReader]. */
    internal val syncCoreThreadRepliesStore: build.raft.app.network.sync.SyncCoreThreadRepliesStore?
        get() = threadDurableLastKnownReader.threadRepliesSyncStore

    /**
     * Composer attachment uploads, owned by their draft (server + conversation draft key) for the
     * life of the process rather than by the conversation page: leaving the conversation does not
     * stop them. Cancelled on remove / send, sign-out and lost server access; not persisted.
     */
    internal val composerDraftUploads = RaftComposerDraftUploads(threadSendScope)

    /** Failed-to-send messages for the currently bound account, surfaced in Drafts (`#proj-mobile:#579`). */
    internal val failedSendsSource: RaftFailedSendsSource =
        object : RaftFailedSendsSource {
            private fun readForBinding(
                binding: RaftAccountBinding<ProcessPresenceAuthContext>,
                serverId: String,
            ): List<ThreadPendingSendFailedListing> {
                val account = (binding as? RaftAccountBinding.SignedIn)?.account ?: return emptyList()
                return threadPendingSendJournal.listFailedSendsForServer(
                    environmentId = account.environmentId,
                    principalId = account.accountId,
                    serverId = serverId,
                )
            }

            override fun current(serverId: String): List<ThreadPendingSendFailedListing> =
                readForBinding(accountBinding.value, serverId)

            override fun observe(serverId: String): Flow<List<ThreadPendingSendFailedListing>> =
                combine(accountBinding, threadPendingSendJournal.changeVersion) { binding, _ ->
                    readForBinding(binding, serverId)
                }

            override fun dismiss(serverId: String, localId: String): Boolean {
                val account = (accountBinding.value as? RaftAccountBinding.SignedIn)?.account ?: return false
                val cleanServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return false
                val dismissed =
                    threadPendingSendJournal.dismissFailedSendForServer(
                        environmentId = account.environmentId,
                        principalId = account.accountId,
                        serverId = cleanServerId,
                        localId = localId,
                    )
                if (dismissed.isEmpty()) return false
                val owner =
                    build.raft.app.network.sync.SyncCoreLocalWriteOwner.orNull(
                        environmentId = account.environmentId,
                        serverId = cleanServerId,
                        principalId = account.accountId,
                    )
                if (owner != null) {
                    dismissed
                        .distinctBy { Triple(it.localId, it.streamChannelId, it.randomId) }
                        .forEach { item ->
                            val streamId = item.streamChannelId?.trim()?.takeIf { it.isNotBlank() } ?: return@forEach
                            localMessageWriteCoordinator.publish(
                                build.raft.app.network.sync.SyncCoreLocalMessageWrite.OptimisticSendReverted(
                                    owner = owner,
                                    streamChannelId = ChannelId(streamId),
                                    localMessageId = item.localId,
                                    randomId = item.randomId,
                                ),
                            )
                        }
                }
                return true
            }
        }
    /** `slock #16493`: `channel:joined` acks for open Agent Lounge tail catch-up. */
    internal val channelJoinedSignals = RaftChannelJoinedSignals()
    /**
     * Dedicated per-viewer channel authority store (`botiverse/slock#17055`): populated strictly
     * from per-viewer channel HTTP reads (`GET /channels`, `GET /channels/:id`, `POST /channels`)
     * and refreshed on `channel:authority-updated`.
     */
    override val channelAuthorityStore: SharedChannelAuthorityStore =
        SharedChannelAuthorityStore(
            scope = threadSendScope,
            fetchChannelAuthority = { serverId, channelId ->
                fetchChannelAuthorityForStore(serverId, channelId)
            },
            isChannelHeld = { serverId, channelId ->
                isChannelHeldInStores(serverId, channelId)
            },
            onAuthorityRefreshed = { serverId, channelId, authority ->
                applyChannelAuthorityRefreshedToHomeStores(serverId, channelId, authority)
            },
            logger = sharedInfoLogger("SlockChannelAuthority", "channel_authority"),
        )
    /**
     * Activity's "To answer" store (`botiverse/slock#17252/#17261`, behind `to_answer_list`):
     * holds open question/confirm/request cards from `GET /api/actions/to-answer`, kept live via
     * `to-answer:changed`, deadline expiry, and reconnect refetch.
     */
    internal val toAnswerStore: SharedToAnswerStore =
        SharedToAnswerStore(
            api = NetworkRaftToAnswerApi(networkClient),
            scope = threadSendScope,
            isFlagEnabled = { serverId -> serverFeatureFlags.isToAnswerListEnabled(serverId) },
            isServerActive = { serverId ->
                selectedServerStores.entries().any { (_, store) ->
                    store.currentServerId.value?.trim() == serverId
                }
            },
            logger = sharedInfoLogger("SlockToAnswer", "to_answer"),
        )
    /**
     * Activity's Pinned group store (`#proj-chat:#78`, behind `activity_pins_v0`):
     * holds the person's pinned Activity rows per server from `/api/activity/pins`, kept live via
     * `activity_pins:updated`, reconnect refetch, and local Activity mutations.
     */
    internal val activityPinsStore: SharedActivityPinsStore =
        SharedActivityPinsStore(
            repository = NetworkActivityPinsRepository(networkClient),
            scope = threadSendScope,
            isFlagEnabled = { serverId -> serverFeatureFlags.isActivityPinsEnabled(serverId) },
            isServerActive = { serverId ->
                selectedServerStores.entries().any { (_, store) ->
                    store.currentServerId.value?.trim() == serverId
                }
            },
            currentInboxItems = { serverId ->
                homeActivityStores.entries().firstNotNullOfOrNull { (_, store) ->
                    val st = store.state.value
                    if (st.loaded && st.ownerServerId == serverId) st.snapshot?.items else null
                }.orEmpty()
            },
            onThreadAutoFollowed = { serverId, threadChannelId ->
                homeActivityStores.entries().forEach { (_, store) ->
                    if (store.state.value.ownerServerId == serverId) {
                        store.dispatch(SharedActivityIntent.NoteThreadFollowedLocally(threadChannelId))
                    }
                }
            },
            logger = sharedInfoLogger("SlockActivityPins", "activity_pins"),
            channelEntityStore = channelEntityStore,
        )
    // task #166: display-only last-known unread counts and previews for the cached cold-start
    // Home. Declared first so every later initializer that builds the Home store sees it.
    private val homeRowHintPersistStorage = HomeRowHintPersistStorage(sharedPreferenceStore)
    /** Reads not yet acknowledged, per (environment, account, server, channel). Kept on sign-out, dropped with the server. */
    private val readReceiptPendingStore = ReadReceiptPendingStore(sharedPreferenceStore)
    /** Last-known workspace notification preference per (user, server); kept on sign-out, dropped with the server. */
    val settingsServerNotificationLastKnownStore = SettingsServerNotificationLastKnownStore(sharedPreferenceStore)
    private val searchPersonalizationRepository = PersistentSearchPersonalizationRepository(sharedPreferenceStore)
    private val homeRowHintPersistSlice =
        createSharedHomeRowHintPersistSlice(
            storage = homeRowHintPersistStorage,
            diagnosticsLogger = sharedInfoLogger("SlockHomePersist", "shared_home_row_hints"),
            failureLogger = sharedErrorLogger("SlockHomePersist", "shared_home_row_hints"),
            scrollDeferScope = threadSendScope,
        )
    private val selectedServerStores = RaftShellScopedStoreCache<SelectedServerStore>()
    private val selectedServerSelectionEpochStore =
        KeyValueSelectedServerSelectionEpochStore(sharedPreferenceStore)
    private val shellAuthStores = RaftShellScopedStoreCache<RaftShellAuthSessionStore>()
    private val shellNetworkClients = RaftShellScopedStoreCache<RaftNetworkClient>()
    private val conversationServerBindings = RaftShellScopedStoreCache<ConversationServerBindings>()
    private val shellServerMembersStores = RaftShellScopedStoreCache<SharedServerMembersStore>()
    private val liveAgentActivityStores = RaftShellScopedStoreCache<SharedLiveAgentActivityStore>()
    private val shellRealtimeDomainEventOwners = RaftShellScopedStoreCache<SharedRealtimeDomainEventOwner>()
    private val realtimeAuthorityRegistrations = RaftShellScopedStoreCache<String>()
    private val shellAgentDetailStores = RaftShellScopedStoreCache<SharedAgentDetailStore>()
    private val shellComputersStores = RaftShellScopedStoreCache<SharedComputersStore>()
    private val shellRuntimeAccountUsageStores = RaftShellScopedStoreCache<SharedRuntimeAccountUsageStore>()
    private val shellChannelAnnouncementStores = RaftShellScopedStoreCache<SharedChannelAnnouncementStore>()
    private val shellAgentMigrationReadHubs = RaftShellScopedStoreCache<AgentMigrationReadHub>()
    private val shellChannelConversionStores = RaftShellScopedStoreCache<SharedChannelConversionStore>()
    private val shellMyAssistantStores = RaftShellScopedStoreCache<SharedMyAssistantStore>()
    private val shellComputersRackToolbarStores = RaftShellScopedStoreCache<RaftComputersRackToolbarStore>()

    /** Durable machine lists shared by every shell's computers store (data-layer plan step 5). */
    private val computersDurableStore by lazy {
        RaftKeyedDurableSnapshotStore(
            storage = SqlDelightRaftDurableRowStorage(sqlDatabase, RaftComputersSnapshotScope),
            serializer = RaftComputersDurableRecord.serializer(),
            label = "server_computers",
            logger = sharedInfoLogger("SlockComputers", "computers_durable"),
        )
    }

    /**
     * App link previews of the messages on screen and the viewer's answers to their prompts
     * (artin #20 lane L): one per process, in memory for the session, keyed by viewer and Server.
     */
    private val appLinkPreviewStoreLazy = lazy {
        SharedAppLinkPreviewStore(
            api = NetworkRaftAppLinkPreviewApi(networkClient),
            scope = RaftStoreThreading.newScope(),
            resolveIcon = { icon -> resolveAppLinkIconUrl(icon, apiEnvironmentStore.current().apiBaseUrl) },
            diagnosticsLogger = sharedInfoLogger("SlockAppLinkPreviews", "shared_app_link_previews"),
            // As the server's read: Artifact links never take one of the first three App links.
            artifactHosts = { clientConfigStore.appHosts.value },
            offlineResource = offlineResourceCache.resource(AppLinkPreviewResourceSpec),
            currentAccountId = { currentAccountBindingOrNull()?.second ?: authStore.readCommittedSessionSnapshot()?.user?.id },
        )
    }
    val appLinkPreviewStore: SharedAppLinkPreviewStore by appLinkPreviewStoreLazy

    /**
     * Per-server in-memory cache of installed Raft App origins (`GET integrations/clients` +
     * installed entries of `GET integrations/marketplace`, #proj-workspace:#356 Decision #9).
     * Scoped by `(accountId, environmentKey, serverId)` and cleared on sign-out / account or
     * environment switches / server-access loss.
     */
    private val installedAppOriginsCacheLazy = lazy {
        val api =
            build.raft.app.NetworkRaftBrowserSignInApi(
                networkClient = networkClient,
                resolveLogoUrl = { logo -> resolveAppLinkIconUrl(logo, apiEnvironmentStore.current().apiBaseUrl) },
            )
        build.raft.app.RaftInstalledAppOriginsCache(
            fetchOrigins = api::fetchInstalledAppOrigins,
            scope = RaftStoreThreading.newScope(),
        )
    }
    internal val installedAppOriginsCache: build.raft.app.RaftInstalledAppOriginsCache by installedAppOriginsCacheLazy

    internal fun currentInstalledAppAccountIdSync(): String? =
        (currentAccountBindingOrNull()?.second ?: authStore.readCommittedSessionSnapshot()?.user?.id)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    internal suspend fun resolveInstalledAppAccountId(): String? =
        currentInstalledAppAccountIdSync()
            ?: authStore.readSession()?.user?.id?.trim()?.takeIf { it.isNotEmpty() }

    internal fun currentInstalledAppEnvironmentKey(): String {
        val env = apiEnvironmentStore.current()
        return "${env.webUrl}|${env.apiBaseUrl}"
    }

    internal fun currentInstalledAppScopeSync(serverId: String?): build.raft.app.RaftInstalledAppScope? {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val accountId = currentInstalledAppAccountIdSync() ?: return null
        return build.raft.app.RaftInstalledAppScope(
            accountId = accountId,
            environmentKey = currentInstalledAppEnvironmentKey(),
            serverId = cleanServerId,
        )
    }

    internal fun onInstalledAppAccountOrEnvironmentChanged(
        accountId: String?,
        environmentKey: String?,
    ) {
        if (installedAppOriginsCacheLazy.isInitialized()) {
            installedAppOriginsCache.onAccountOrEnvironmentChanged(accountId, environmentKey)
        }
    }

    internal fun invalidateInstalledAppOriginsCache() {
        if (installedAppOriginsCacheLazy.isInitialized()) {
            installedAppOriginsCache.clearAll()
        }
    }

    internal fun usableInstalledAppPlaceOn(
        serverId: String,
        originOrUrl: String,
    ): RaftRailPlaceApp? {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        val fromMobile =
            if (build.raft.app.shell.appShellTabBarPlacesEnabled(cleanServerId)) {
                mobileRailPlacesStore.usableAppOn(cleanServerId, originOrUrl)
            } else {
                null
            }
        if (fromMobile != null) return fromMobile
        return if (build.raft.app.shell.appShellRailPlacesEnabled(cleanServerId)) {
            railPlacesStore.usableAppOn(cleanServerId, originOrUrl)
        } else {
            null
        }
    }

    internal fun enrichInstalledAppOriginMatch(
        serverId: String,
        match: build.raft.app.RaftInstalledAppOriginMatch,
    ): build.raft.app.RaftInstalledAppOriginMatch {
        val placeApp = usableInstalledAppPlaceOn(serverId, match.origin) ?: return match
        val resolvedPlaceLogo =
            placeApp.iconUrl?.let { icon ->
                resolveAppLinkIconUrl(icon, apiEnvironmentStore.current().apiBaseUrl)
            }
        return match.copy(
            appName = match.appName?.trim()?.takeIf { it.isNotEmpty() } ?: placeApp.name,
            logoUrl = match.logoUrl?.trim()?.takeIf { it.isNotEmpty() } ?: resolvedPlaceLogo,
        )
    }

    internal fun installedAppOriginMatchFromPlaces(
        serverId: String,
        candidateOrigin: String,
    ): build.raft.app.RaftInstalledAppOriginMatch? {
        val placeApp = usableInstalledAppPlaceOn(serverId, candidateOrigin) ?: return null
        val logoUrl =
            placeApp.iconUrl?.let { icon ->
                resolveAppLinkIconUrl(icon, apiEnvironmentStore.current().apiBaseUrl)
            }
        return build.raft.app.RaftInstalledAppOriginMatch(
            origin = candidateOrigin,
            appName = placeApp.name,
            logoUrl = logoUrl,
        )
    }

    internal fun threadInstalledAppOriginResolver(
        accountId: String,
        serverId: String,
    ): build.raft.app.thread.ThreadInstalledAppOriginResolver {
        val cleanAccountId = accountId.trim()
        val cleanServerId = serverId.trim()
        return build.raft.app.thread.ThreadInstalledAppOriginResolver(
            lookupSync = { origin ->
                val scope =
                    build.raft.app.RaftInstalledAppScope(
                        accountId = cleanAccountId,
                        environmentKey = currentInstalledAppEnvironmentKey(),
                        serverId = cleanServerId,
                    )
                val cached = installedAppOriginsCache.lookupSync(scope, origin)
                when (cached) {
                    is build.raft.app.RaftInstalledAppSyncLookup.Matched ->
                        cached.copy(match = enrichInstalledAppOriginMatch(cached.serverId, cached.match))
                    else ->
                        installedAppOriginMatchFromPlaces(cleanServerId, origin)?.let { match ->
                            build.raft.app.RaftInstalledAppSyncLookup.Matched(match = match, serverId = cleanServerId)
                        } ?: cached
                }
            },
            lookupAsync = { origin ->
                val scope =
                    build.raft.app.RaftInstalledAppScope(
                        accountId = cleanAccountId,
                        environmentKey = currentInstalledAppEnvironmentKey(),
                        serverId = cleanServerId,
                    )
                installedAppOriginsCache.lookup(scope, origin)?.let { matched ->
                    enrichInstalledAppOriginMatch(cleanServerId, matched)
                } ?: installedAppOriginMatchFromPlaces(cleanServerId, origin)
            },
        )
    }

    /**
     * Deploy-level client config of the current API environment (`GET /api/public/client-config`):
     * Raft's own app hosts, which Artifact links are recognised on. Read on app start and on every
     * environment change, cached per environment on disk.
     */
    val clientConfigStore: SharedClientConfigStore by lazy {
        SharedClientConfigStore(
            api = NetworkRaftClientConfigApi(networkClient),
            preferences = sharedPreferenceStore,
            currentEnvironment = { apiEnvironmentStore.current().apiBaseUrl },
            environmentChanges = apiEnvironmentStore.state.map { it.apiBaseUrl },
            scope = threadSendScope,
            logger = sharedInfoLogger("SlockClientConfig", "client_config"),
        )
    }

    /**
     * Workspace Artifacts: the summaries of the Artifact links on screen (`POST /api/objects/summaries`),
     * batched and kept briefly, in memory for this viewer.
     */
    private val artifactSummaryStoreLazy = lazy {
        val clock = kotlin.time.TimeSource.Monotonic.markNow()
        SharedArtifactSummaryStore(
            api = NetworkRaftArtifactSummariesApi(networkClient),
            scope = RaftStoreThreading.newScope(),
            nowMillis = { clock.elapsedNow().inWholeMilliseconds },
            diagnosticsLogger = sharedInfoLogger("SlockArtifacts", "artifact_summaries"),
            offlineResource = offlineResourceCache.resource(ArtifactSummaryResourceSpec),
            currentAccountId = { currentAccountBindingOrNull()?.second ?: authStore.readCommittedSessionSnapshot()?.user?.id },
            channelEntityStore = channelEntityStore,
        )
    }
    val artifactSummaryStore: SharedArtifactSummaryStore by artifactSummaryStoreLazy

    /**
     * Workspace Artifacts: attachment-to-Artifact save lookup and Save as Artifact actions
     * (`GET /api/artifacts/attachment-saves`, `POST /api/artifacts/save-attachment`, Parity #8).
     */
    private val artifactAttachmentSavesStoreLazy = lazy {
        SharedArtifactAttachmentSavesStore(
            api = NetworkRaftArtifactAttachmentSavesApi(networkClient),
            scope = RaftStoreThreading.newScope(),
            appHostsProvider = { clientConfigStore.appHosts.value },
        )
    }
    val artifactAttachmentSavesStore: SharedArtifactAttachmentSavesStore by artifactAttachmentSavesStoreLazy

    /**
     * Workspace Artifacts: per-server pending review draft summaries (`GET /api/artifacts/review-drafts`,
     * botiverse/slock #18510 / #18514, `#proj-workspace:#508`) merged into the sidebar Drafts count and
     * Drafts panel.
     */
    private val artifactReviewDraftsStoreLazy = lazy {
        val clock = kotlin.time.TimeSource.Monotonic.markNow()
        SharedArtifactReviewDraftsStore(
            api = NetworkRaftArtifactReviewDraftsApi(networkClient),
            scope = RaftStoreThreading.newScope(),
            nowMillis = { clock.elapsedNow().inWholeMilliseconds },
            diagnosticsLogger = sharedInfoLogger("SlockArtifacts", "artifact_review_drafts"),
        )
    }
    val artifactReviewDraftsStore: SharedArtifactReviewDraftsStore by artifactReviewDraftsStoreLazy

    /**
     * Workspace Artifacts: the reader's own Follow / Unfollow answers shared across Artifacts Home
     * lists and message cards (`PUT`/`DELETE /api/artifacts/:id/subscription`, slock #16357).
     */
    private val artifactFollowStoreLazy = lazy {
        val dashboardApi = NetworkRaftArtifactsDashboardApi(networkClient)
        SharedArtifactFollowStore(
            setFollowingRequest = { serverId, artifactId, following ->
                dashboardApi.updateArtifactFollowing(serverId, artifactId, following)
            },
            onFollowUpdated = { serverId, artifactId, following ->
                if (artifactSummaryStoreLazy.isInitialized()) {
                    artifactSummaryStore.patchFollowing(serverId, artifactId, following)
                }
            },
        )
    }
    internal val artifactFollowStore: SharedArtifactFollowStore by artifactFollowStoreLazy

    private val artifactScreenshotDiskCache: CoilArtifactScreenshotDiskCache by lazy {
        CoilArtifactScreenshotDiskCache(sharedPreferenceStore)
    }

    /**
     * Workspace Artifacts: the publish check's screenshots on the Artifact cards on screen
     * (`GET /api/objects/artifact/{id}/files/{fileId}`), with per-(env, account, server) disk cache
     * backed by Coil's DiskCache (#proj-mobile:#294).
     */
    private val artifactScreenshotStoreLazy = lazy {
        val clock = kotlin.time.TimeSource.Monotonic.markNow()
        SharedArtifactScreenshotStore(
            fetcher = NetworkArtifactScreenshotFetcher(networkClient),
            scope = RaftStoreThreading.newScope(),
            nowMillis = { clock.elapsedNow().inWholeMilliseconds },
            diskCache = artifactScreenshotDiskCache,
            currentOwner = {
                val binding = currentAccountBindingOrNull()
                val env = binding?.first ?: apiEnvironmentStore.current().apiBaseUrl
                val accountId = binding?.second ?: authStore.readCommittedSessionSnapshot()?.user?.id
                if (env.isNotBlank() && !accountId.isNullOrBlank()) {
                    ArtifactScreenshotDiskOwner(environmentId = env, accountId = accountId)
                } else {
                    null
                }
            },
        )
    }
    val artifactScreenshotStore: SharedArtifactScreenshotStore by artifactScreenshotStoreLazy

    /**
     * Quote replies of the messages on screen that came without their resolved quotes (a live
     * `message:new`): `GET /api/messages/:id/resolved-quotes`, in memory for this viewer.
     */
    private val resolvedQuotesStoreLazy = lazy {
        SharedResolvedQuotesStore(
            api = NetworkRaftResolvedQuotesApi(networkClient),
            scope = RaftStoreThreading.newScope(),
            diagnosticsLogger = sharedInfoLogger("RaftQuoteReply"),
        )
    }
    val resolvedQuotesStore: SharedResolvedQuotesStore by resolvedQuotesStoreLazy

    /**
     * Agent View Context status cache (30s TTL per agent) and audited View Context / Context Access
     * grants repositories (botiverse/slock #12980, #13548, #13550, #14072, #14560).
     */
    private val agentContextViewStatusStoreLazy = lazy {
        AgentContextViewStatusStore(
            api = RaftAgentContextViewNetworkApi(networkClient),
        )
    }
    val agentContextViewStatusStore: AgentContextViewStatusStore by agentContextViewStatusStoreLazy

    fun agentContextViewRepository(scope: RaftShellStoreScope = RaftShellStoreScope.Legacy): AgentContextViewRepository =
        AgentContextViewRepository(
            api = RaftAgentContextViewNetworkApi(networkClient(scope)),
            statusStore = agentContextViewStatusStore,
        )

    fun agentContextViewGrantsRepository(
        scope: RaftShellStoreScope = RaftShellStoreScope.Legacy,
    ): AgentContextViewGrantsRepository =
        AgentContextViewGrantsRepository(
            api = RaftAgentContextViewNetworkApi(networkClient(scope)),
        )

    /**
     * In-memory LRU cache of resolved quoted message permalinks (#proj-mobile:#383), scoped by
     * `(accountUserId, serverId, channelId, messageId)` and cleared on sign-out / server-access loss.
     */
    internal val quotedPermalinkCache: build.raft.app.thread.ThreadQuotedPermalinkCache =
        build.raft.app.thread.ThreadQuotedPermalinkCache()

    /** Joint channel Connected-servers pages (data-layer plan step 5): memory + durable. */
    internal val jointConnectionsCache: build.raft.app.RaftJointConnectionsCache by lazy {
        RaftKeyedSnapshotCache(
            durable =
                RaftKeyedDurableSnapshotStore(
                    storage = SqlDelightRaftDurableRowStorage(sqlDatabase, build.raft.app.RaftJointConnectionsSnapshotScope),
                    serializer = build.raft.app.RaftJointConnectionsDurableRecord.serializer(),
                    label = "joint_connections",
                    maxRowsPerServer = JointConnectionsMaxPerServer,
                    maxRowsPerAccount = JointConnectionsMaxPerAccount,
                    maxRows = JointConnectionsMaxRows,
                    logger = sharedInfoLogger("SlockJointConnections", "joint_connections_durable"),
                ),
            toDurable = { snapshot -> snapshot.toJointConnectionsDurableRecord() },
            fromDurable = { record -> record.toJointConnectionsSnapshot() },
            maxPerServer = JointConnectionsMaxPerServer,
        )
    }

    /**
     * Agent detail pages (data-layer plan step 5): per-server LRU in memory, a whitelisted record on disk
     * (offline resource; never secrets) for a cold / offline open.
     */
    internal val agentDetailCache: RaftAgentDetailCache =
        raftAgentDetailCache(offlineResourceCache.resource(AgentDetailResourceSpec))

    /** Realtime `agent:updated` for open agent Profiles (they re-read `GET /agents/:id`). */
    internal val agentUpdatedSignals: RaftAgentUpdatedSignals = RaftAgentUpdatedSignals()

    /** Realtime `agent:workers:changed` for open Agent Detail › Workers panels. */
    internal val agentWorkersChangedSignals: RaftAgentWorkersChangedSignals = RaftAgentWorkersChangedSignals()
    internal val agentRemindersChangedSignals: RaftAgentRemindersChangedSignals = RaftAgentRemindersChangedSignals()

    /**
     * Realtime `channel:members-updated`: every members store reloads its held list or drops a stored one
     * ([channelId] null: every list of the server). [admission]: the grant the event was admitted under
     * (see [channelMembersUpdatedOwnerOrNull]).
     */
    internal suspend fun applyChannelMembersUpdated(
        serverId: String,
        channelId: String?,
        admission: RealtimePresenceAdmission?,
    ) {
        launchChannelMembersUpdated(
            scope = threadSendScope,
            context = replyCacheAuthContext.value,
            admission = admission,
            serverId = serverId,
            channelId = channelId,
            stores = ::allServerMembersStores,
        )
    }

    /**
     * Realtime `user:profile-updated` (botiverse/slock #12688): the person is patched in place in every
     * members store (their faces and names in messages, member lists, Home rows and profile cards read
     * from there), and in the stored user when it is the grant's own account ([principalId]), so the
     * account's own profile follows a change made on another device. No network read.
     */
    internal suspend fun applyUserProfileUpdated(principalId: String, event: UserProfileUpdated) {
        allServerMembersStores().forEach { store -> store.applyUserProfileUpdated(event) }
        authStore.applyRealtimeUserProfileUpdated(principalId, event)
    }

    /**
     * Realtime `actor:updated` (slock `actorResolveContract.ts`): an agent of another server, seen on
     * [serverId] through a joint channel, changed its name or avatar. Its resolved row is replaced in
     * every members store's joint-actor directory (each applies it only to its current owner's scope).
     */
    internal fun applyActorUpdated(serverId: String, event: build.raft.app.model.ActorUpdated) {
        val actor =
            ResolvedActor(
                kind = event.kind,
                id = event.id,
                homeServerId = event.homeServerId,
                name = event.name,
                displayName = event.displayName,
                avatarUrl = event.avatarUrl,
                gravatarHash = null,
            )
        allServerMembersStores().forEach { store -> store.jointActors?.applyActorUpdated(ServerId(serverId), actor) }
    }

    /**
     * Realtime `actor:invalidated` (slock #18482): a peer joint-channel agent was deleted. Drop
     * its cached row in every members store's joint-actor directory and re-resolve active refs so
     * clients learn `deletedAt`.
     */
    internal fun applyActorInvalidated(serverId: String, event: build.raft.app.model.ActorInvalidated) {
        val refs = event.actors.map { ActorResolveRef(it.kind, it.id) }
        if (refs.isEmpty()) return
        val targetServer = ServerId(serverId)
        allServerMembersStores().forEach { store -> store.jointActors?.applyActorInvalidated(targetServer, refs) }
    }

    /** Realtime `agent:deleted` for the current account: its cached detail page (memory and disk) goes. */
    internal suspend fun evictAgentDetail(serverId: String, agentId: String) {
        agentActivityOverviewCache.evictAgent(serverId, MemberId(agentId))
        val (environmentId, accountId) = currentAccountBindingOrNull() ?: return
        val owner = sharedAgentDetailOwner(environmentId, accountId, ServerId(serverId)) ?: return
        agentDetailCache.evict(owner.agentDetailCacheKey(MemberId(agentId)))
    }

    /**
     * Realtime `agent:migration-updated` (`botiverse/slock#19917`, updated in `#19923`):
     * - Consumes the event ONCE in the process-wide [agentMovingTracker] so multi-shell fan-out
     *   never double-consumes or drops revisions.
     * - Nudges any active shared [AgentMigrationReadHub] watcher for the agent.
     * - Updates `agentMoving` across all member stores when [AgentMovingTracker.takeMoveEvent]
     *   resolves `true`/`false`; on an unknown-ref end (`null`), reloads the server's agents list
     *   (matching web `agentRowSocket.ts` `reloadAgentsAfterServerChange`) so another running move
     *   (computer migration or server move) is never clobbered.
     */
    internal fun applyAgentMigrationUpdated(
        serverId: String,
        event: build.raft.app.model.AgentMigrationUpdated,
    ) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanAgentId = event.agentId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val targetServer = ServerId(cleanServerId)
        val targetAgent = MemberId(cleanAgentId)
        shellAgentMigrationReadHubs.entries().forEach { (_, hub) ->
            hub.onMigrationUpdated(targetServer, targetAgent)
        }
        val decision = agentMovingTracker.takeMoveEvent(cleanServerId, event) ?: return
        val resolvedMoving = decision.moving
        if (resolvedMoving != null) {
            allServerMembersStores().forEach { store ->
                store.applyAgentMovingFlag(targetServer, targetAgent, resolvedMoving)
            }
            return
        }
        val bindingBefore = currentAccountBindingOrNull()
        threadSendScope.launch {
            if (currentAccountBindingOrNull() != bindingBefore) return@launch
            allServerMembersStores().forEach { store ->
                runCatchingPreservingCancellation {
                    store.refreshMembers(
                        serverId = targetServer,
                        priority = DataRequestPriority.Background,
                        force = true,
                        reason = "agent_migration_updated",
                    )
                }
            }
        }
    }

    internal fun clearAgentMigrationReadHubs() {
        shellAgentMigrationReadHubs.entries().forEach { (_, hub) -> hub.clear() }
    }

    private suspend fun fetchChannelAuthorityForStore(
        serverId: String,
        channelId: String,
    ): ChannelViewerAuthority? {
        val response =
            networkClient.request(
                priority = DataRequestPriority.Visible,
                path = "channels/$channelId",
                serverIdOverride = ServerId(serverId),
            )
        if (!response.isSuccessful) return null
        val parsed = parseChannelViewerAuthority(response.bodyText.orEmpty()) ?: return null
        if (parsed.first.value != channelId) return null
        return parsed.second
    }

    private fun isChannelHeldInStores(serverId: String, channelId: String): Boolean {
        val targetServer = ServerId(serverId)
        if (
            homeStores.entries().any { (_, store) ->
                store.snapshotFor(targetServer)?.channels?.any { it.channelId.value == channelId } == true
            }
        ) {
            return true
        }
        return shellConversationIdentityHubs.entries().any { (_, hub) ->
            hub.resolveProjection(targetServer, channelId) != null
        }
    }

    private fun applyChannelAuthorityRefreshedToHomeStores(
        serverId: String,
        channelId: String,
        authority: ChannelViewerAuthority,
    ) {
        val targetServer = ServerId(serverId)
        val targetChannel = ChannelId(channelId)
        homeStores.entries().forEach { (_, store) ->
            store.applyChannelAuthorityRefreshed(targetServer, targetChannel, authority.capabilities)
        }
    }

    /**
     * What was open beside each conversation on the wide layout (RaftBesideMemory.kt), per person and server on this
     * device: one instance, so its reads and writes share one lock.
     */
    internal val besideMemoryRepository = RaftBesideMemoryRepository(sharedPreferenceStore)

    /** Per-(account, server) persisted Artifacts home filters and settled-seen state (#proj-workspace:#381). */
    internal val artifactsHomeFilterRepository = ArtifactsHomeFilterRepository(sharedPreferenceStore)
    internal val artifactsHomeSettledSeenRepository = ArtifactsHomeSettledSeenRepository(sharedPreferenceStore)

    init {
        // The phone Server menu no longer has a Recently used list: drop what it saved on this device.
        if (sharedPreferenceStore.getString(RetiredMobileRecentlyUsedIndexKey) != null) {
            RaftLastCountsPersistStorage(sharedPreferenceStore, RetiredMobileRecentlyUsedIndexKey).clearAll()
        }
    }

    /**
     * #proj-mobile:#604 Sync Core silent background prefetch (P1, behind
     * [MOBILE_SYNC_CORE_PREFETCH_V0_FEATURE_FLAG_KEY], default off): one queue per process, yielding
     * to [SharedThreadPayloadStore.foregroundLoadGate]. Thread pages reach it through the payload store.
     * An account / server binding change clears it (the owner key changes).
     */
    internal val syncCorePrefetchQueue: SyncCoreBackgroundPrefetchQueue =
        SyncCoreBackgroundPrefetchQueue(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            foregroundLoadGate = threadPayloadStore.foregroundLoadGate,
            enabled = { serverId ->
                serverFeatureFlags.isEnabled(ServerId(serverId), MOBILE_SYNC_CORE_PREFETCH_V0_FEATURE_FLAG_KEY)
            },
            diagnostics = sharedInfoLogger("SlockSyncCorePrefetch", "sync_core_prefetch"),
            flagRevision = serverFeatureFlags.snapshotRevision,
        ).also { queue -> threadPayloadStore.syncCorePrefetchQueue = queue }

    /**
     * Local per-account × per-server phone bottom-bar place tab count (1..4 places + Server = 2..5
     * tabs on both Android and iOS, defaulting to 4 + Server = 5 and persisted locally across restarts).
     */
    internal val mobilePhoneTabCountStore =
        build.raft.app.shell.MobilePhoneTabCountStore(preferenceStore = sharedPreferenceStore)

    /** Owner/server/agent-scoped LRU snapshot cache for Agent Activity Overview Frame-1 warm renders (#proj-mobile:#386). */
    internal val agentActivityOverviewCache = AgentActivityOverviewSnapshotCache()

    /** Owner/environment-scoped snapshot cache for Settings › Feedback ticket list Frame-1 warm renders (#proj-mobile:#386). */
    internal val feedbackTicketsListCache = SettingsFeedbackTicketsListCache()

    /** Owner/server/query-scoped LRU snapshot cache for Artifacts Home Frame-1 warm renders (#proj-mobile:#386). */
    internal val artifactsHomeSnapshotCache =
        ArtifactsHomeSnapshotCache(channelEntityStore = channelEntityStore)

    /** Process-wide channel rename stream for mounted stores (e.g. Artifacts Home). */
    private val _channelRenamedEvents =
        MutableSharedFlow<ChannelRenamedEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    internal val channelRenamedEvents: SharedFlow<ChannelRenamedEvent> = _channelRenamedEvents.asSharedFlow()

    /** Process-wide channel metadata stream (name, description, visibility, visitor visibility). */
    private val _channelMetadataUpdatedEvents =
        MutableSharedFlow<ChannelMetadataUpdatedEvent>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    internal val channelMetadataUpdatedEvents: SharedFlow<ChannelMetadataUpdatedEvent> =
        _channelMetadataUpdatedEvents.asSharedFlow()

    /**
     * #proj-mobile:#638: pre-seeds the [task] snapshot in [threadPayloadStore] before pushing a
     * task conversation from a surface that already holds [task] (Tasks tab, pending task
     * hand-off), so the pushed page builds its header on Frame 1 while leaving the authoritative
     * ref cache to the server fetch.
     */
    internal fun seedTaskConversationHeaderHint(
        serverId: String?,
        principalId: String?,
        conversationChannelId: ChannelId,
        task: build.raft.app.model.TaskSummary,
    ) {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val cleanPrincipalId = principalId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val cleanConversationId = conversationChannelId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanConversationChannelId = ChannelId(cleanConversationId)
        val matchesConversation =
            task.conversationChannelId == null ||
                task.conversationChannelId == cleanConversationChannelId ||
                build.raft.app.parseConversationKindOrNull(task.channelType) == ConversationKind.Joint
        if (!matchesConversation) return
        val key =
            build.raft.app.thread.SharedTaskConversationRefKey(
                environmentId = apiEnvironmentStore.current().apiBaseUrl,
                principalId = cleanPrincipalId,
                serverId = cleanServerId,
                conversationChannelId = cleanConversationId,
            )
        threadPayloadStore.seedTaskConversationHeaderHint(key = key, task = task)
    }

    /** The account's local data on sign-out and on server-access loss (see the class). */
    private val accountLocalData =
        AccountLocalData(
            homeSavedStateCache = homeSavedStateCache,
            offlineResourceCache = offlineResourceCache,
            homeRowHints = homeRowHintPersistStorage,
            activityFirstPages = activityPersistStorage,
            notificationPreferences = settingsServerNotificationLastKnownStore,
            messageEngine = canonicalMessageV2GenerationEngine,
            memberAvatarRefStore = memberAvatarRefStore,
            jointActorRefStore = jointActorRefStore,
            jointConnectionsCache = { jointConnectionsCache },
            agentDetailCache = agentDetailCache,
            replyWindowCache = threadDurableLastKnownReader.replyWindowCache,
            threadRepliesSyncStore = threadDurableLastKnownReader.threadRepliesSyncStore,
            threadPayloadStore = threadPayloadStore,
            clearViewerMemoryCaches = {
                // App link previews and consent answers, and Artifact summaries: per viewer, session only.
                if (appLinkPreviewStoreLazy.isInitialized()) appLinkPreviewStore.clearAll()
                if (installedAppOriginsCacheLazy.isInitialized()) installedAppOriginsCache.clearAll()
                if (artifactSummaryStoreLazy.isInitialized()) artifactSummaryStore.clearAll()
                if (artifactAttachmentSavesStoreLazy.isInitialized()) artifactAttachmentSavesStore.clearAll()
                if (artifactReviewDraftsStoreLazy.isInitialized()) artifactReviewDraftsStore.clearAll()
                if (artifactFollowStoreLazy.isInitialized()) artifactFollowStore.clearAll()
                if (artifactScreenshotStoreLazy.isInitialized()) artifactScreenshotStore.clearAll()
                artifactScreenshotDiskCache.clearAllAsync(threadSendScope)
                // Quote replies' resolved quotes, cached quoted permalinks, and composer quote metadata: per viewer, session only.
                if (resolvedQuotesStoreLazy.isInitialized()) resolvedQuotesStore.clearAll()
                if (agentContextViewStatusStoreLazy.isInitialized()) agentContextViewStatusStore.clearAll()
                if (taskReplyCountLoaderLazy.isInitialized()) taskReplyCountLoader.reset()
                quotedPermalinkCache.clear()
                build.raft.app.ThreadComposerQuoteMetaCache.clear()
                // The Artifact viewer's headers, floating windows, and kept WebViews (Tenny's cache rule 1).
                build.raft.app.RaftFloatingWindowCoordinator.process.clearAll()
                build.raft.app.RaftArtifactViewerMemory.clear()
                build.raft.app.raftWebViewKeepAliveClear()
                build.raft.app.raftPlatformDismissAllStandaloneArtifactWindows("auth_session_cleared")
                RaftModelLabelCatalogs.clear()
                // Non-thread screen warm caches (#proj-mobile:#386): cleared synchronously on sign-out.
                shellRuntimeAccountUsageStores.entries().forEach { (_, store) -> store.clearSync() }
                agentActivityOverviewCache.clear()
                feedbackTicketsListCache.clear()
                artifactsHomeSnapshotCache.clear()
                build.raft.app.settings.SettingsFeedbackTicketSummaryCache.clear()
                channelAuthorityStore.clear()
                channelEntityStore.clear()
                build.raft.app.data.realtime.RealtimeSyncResumeRefresh.resetAll()
            },
            logger = sharedInfoLogger("CanonicalMessageV2Store", "canonical_v2_access_evict"),
            besideMemory = besideMemoryRepository,
            artifactsHomeFilters = artifactsHomeFilterRepository,
            artifactsHomeSettledSeen = artifactsHomeSettledSeenRepository,
            mobilePhoneTabCount = mobilePhoneTabCountStore,
            pendingOutboxStore = pendingOutboxStore,
            reLoginReconciliationGate = accountReLoginReconciliationGate,
        )

    /**
     * Unified Message Sync Engine Phase 1b preview ingestion coordinator (`mobile_unified_message_store_v0`
     * retired in 1.41; always active): writes Activity & Channel summary previews into isolated
     * `messagePreviewEntity`.
     */
    internal val messagePreviewIngestionCoordinator =
        MessagePreviewIngestionCoordinator(
            engine = canonicalMessageV2GenerationEngine,
            nowMillis = ::defaultNowMillis,
            diagnosticsLogger = sharedInfoLogger("MessageSyncEngine", "message_sync_engine"),
        )

    /**
     * Unified Message Sync Engine is always enabled across all servers (`mobile_unified_message_store_v0`
     * retired in 1.41).
     */
    @Suppress("UNUSED_PARAMETER")
    internal fun isUnifiedMessageStoreEnabled(serverId: String? = null): Boolean = true

    /** #proj-mobile:#601: per-server `mobile_thread_open_gap_hold_v0` (default OFF). */
    internal fun isThreadOpenGapHoldEnabled(serverId: String? = null): Boolean =
        serverFeatureFlags.isThreadOpenGapHoldEnabled(serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId))

    /** #wg-mobile-feedback:#378: per-server `mobile_thread_merge_sync_core_v0` (default OFF). */
    internal fun isThreadMergeSyncCoreEnabled(serverId: String? = null): Boolean =
        serverFeatureFlags.isThreadMergeSyncCoreEnabled(serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId))

    /** #raft-architecture:#87: per-server `mobile_thread_replies_sync_core_v0` (default OFF). */
    internal fun isThreadRepliesSyncCoreEnabled(serverId: String? = null): Boolean =
        serverFeatureFlags.isThreadRepliesSyncCoreEnabled(serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId))

    /**
     * RFC v9 §6.3 Guardrail 3: returns true while `(environmentId, serverId, principalId)` is
     * awaiting post-re-login authoritative channel-list reconciliation before showing cached rows.
     */
    internal fun isDurableReadBlockedByReLoginReconcile(
        environmentId: String,
        serverId: String,
        principalId: String,
    ): Boolean = accountReLoginReconciliationGate.isReconciliationRequired(environmentId, serverId, principalId)

    /**
     * Ingests fresh server Activity (`InboxItem`) previews into isolated `messagePreviewEntity`.
     */
    internal fun ingestActivityPreviewsAsync(
        serverId: String,
        accountId: String,
        items: List<InboxItem>,
    ) {
        if (items.isEmpty()) return
        val environmentId = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
        if (environmentId.isEmpty() || serverId.isBlank() || accountId.isBlank()) return
        val partition =
            DurablePartitionKey(
                environmentId = environmentId,
                serverId = serverId.trim(),
                principalId = accountId.trim(),
                consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            )
        threadSendScope.launch {
            runCatchingPreservingCancellation {
                val expectedGen = canonicalMessageV2GenerationEngine.partitionGeneration(partition)
                messagePreviewIngestionCoordinator.ingestActivityItems(
                    partition = partition,
                    items = items,
                    expectedPartitionGeneration = expectedGen,
                    unifiedMessageStoreEnabled = true,
                )
            }
        }
    }

    /**
     * Reads a stored forwarded-bundle message directly from Sync Core (`dm:@artin:#194`) so
     * Forward Bundle Detail opens without an extra `messages/context` round-trip.
     */
    internal suspend fun readStoredForwardBundle(
        owner: AuthenticatedRouteOwner,
        channelId: ChannelId,
        messageId: MessageId,
    ): build.raft.app.model.ForwardMessageBundle? {
        val serverId = owner.serverId.trim()
        val principalId = owner.accountId.trim()
        val environmentId = owner.environmentId.trim().trimEnd('/')
        val cleanChannel = channelId.value.trim()
        val cleanMessage = messageId.value.trim()
        if (
            serverId.isEmpty() ||
            principalId.isEmpty() ||
            environmentId.isEmpty() ||
            cleanChannel.isEmpty() ||
            cleanMessage.isEmpty()
        ) {
            return null
        }
        val partition =
            DurablePartitionKey(
                environmentId = environmentId,
                serverId = serverId,
                principalId = principalId,
                consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            )
        val kinds = canonicalMessageV2GenerationEngine.baselinedScopeKinds(partition, cleanChannel)
        for (kind in kinds) {
            val scope = SyncScopeKey(partition = partition, scopeId = cleanChannel, scopeKind = kind)
            val fact = canonicalMessageV2GenerationEngine.readFactById(scope, cleanMessage) ?: continue
            val item = fact.envelope.toThreadMessageItem(currentUserId = principalId) ?: continue
            if (item.forwardBundle != null) return item.forwardBundle
        }
        return null
    }

    /**
     * Ingests fresh Channel thread summary (`ThreadSummary.latestReplies`) previews into isolated
     * `messagePreviewEntity`.
     */
    internal fun ingestChannelSummaryPreviewsAsync(
        provenance: ReplyCacheProvenance,
        projections: Collection<ThreadRepliesAcceptedProjection>,
    ) {
        if (projections.isEmpty()) return
        val environmentId = provenance.environmentId.trim().trimEnd('/')
        val serverId = provenance.serverId.trim()
        val principalId = provenance.principalId.trim()
        if (environmentId.isEmpty() || serverId.isEmpty() || principalId.isEmpty()) return
        val partition =
            DurablePartitionKey(
                environmentId = environmentId,
                serverId = serverId,
                principalId = principalId,
                consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            )
        threadSendScope.launch {
            runCatchingPreservingCancellation {
                val expectedGen = canonicalMessageV2GenerationEngine.partitionGeneration(partition)
                messagePreviewIngestionCoordinator.ingestChannelThreadSummaries(
                    partition = partition,
                    projections = projections,
                    expectedPartitionGeneration = expectedGen,
                    unifiedMessageStoreEnabled = true,
                )
            }
        }
    }

    /**
     * RFC v8 §7.1: when a reply thread resolves its materialized `localThreadChannelId` and it
     * differs from an earlier fallback `threadId`, atomically delete stale preview rows stored
     * under the old `threadId`.
     */
    internal fun clearStaleThreadPreviewsOnMaterializedIdAsync(
        provenance: ReplyCacheProvenance,
        oldThreadId: String,
        resolvedThreadId: String,
    ) {
        val staleScopeId =
            build.raft.messagesync.core.staleThreadPreviewScopeIdToDelete(
                previousThreadScopeId = oldThreadId,
                resolvedLocalThreadScopeId = resolvedThreadId,
            ) ?: return
        val environmentId = provenance.environmentId.trim().trimEnd('/')
        val serverId = provenance.serverId.trim()
        val principalId = provenance.principalId.trim()
        if (environmentId.isEmpty() || serverId.isEmpty() || principalId.isEmpty()) return
        val partition =
            DurablePartitionKey(
                environmentId = environmentId,
                serverId = serverId,
                principalId = principalId,
                consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            )
        threadSendScope.launch {
            runCatchingPreservingCancellation {
                canonicalMessageV2GenerationEngine.clearStaleThreadPreviewsOnMaterializedId(
                    partition = partition,
                    oldThreadScopeId = staleScopeId,
                    newThreadScopeId = resolvedThreadId.trim(),
                )
            }
        }
    }

    /**
     * Unified Message Sync Engine Phase 2a (RFC v9 §1.2): persists a confirmed viewer-private
     * `hiddenForMe` overlay into `messageViewerOverlayEntity` and notifies reactive scope observers.
     */
    internal fun recordHiddenForMeOverlayAsync(
        serverId: String,
        channelId: String,
        messageId: String,
    ) {
        val cleanServer = serverId.trim()
        val cleanChannel = channelId.trim()
        val cleanMessage = messageId.trim()
        if (cleanServer.isEmpty() || cleanChannel.isEmpty() || cleanMessage.isEmpty()) return
        localMessageDeleteOverlay.markHiddenForMe(cleanMessage)
        val session = authStore.readInMemorySessionSnapshot()?.session ?: return
        val accountId = session.user.id.trim().takeIf { it.isNotEmpty() } ?: return
        val environmentId = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
        if (environmentId.isEmpty()) return
        val partition =
            DurablePartitionKey(
                environmentId = environmentId,
                serverId = cleanServer,
                principalId = accountId,
                consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            )
        threadSendScope.launch {
            runCatchingPreservingCancellation {
                val expectedGen = canonicalMessageV2GenerationEngine.partitionGeneration(partition)
                val kinds = canonicalMessageV2GenerationEngine.baselinedScopeKinds(partition, cleanChannel)
                val targetKinds = if (kinds.isEmpty()) listOf("channel") else kinds
                targetKinds.forEach { kind ->
                    canonicalMessageV2GenerationEngine.recordHiddenForMeOverlay(
                        scope = SyncScopeKey(partition = partition, scopeId = cleanChannel, scopeKind = kind),
                        messageId = cleanMessage,
                        expectedPartitionGeneration = expectedGen,
                    )
                }
            }
        }
    }

    /**
     * RFC v9 §6.3 Guardrail 2a (Settings › Storage › "Clear local cache"):
     * Clears the active account's SQLite cache partitions while **preserving** MMKV `slockPendingOutbox`.
     */
    internal suspend fun clearLocalCacheForActiveAccount(): Boolean {
        val session = authStore.readSession()
        val binding = currentAccountBindingOrNull()
        val environmentId = binding?.first ?: apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
        val accountId = binding?.second ?: session?.user?.id?.trim().orEmpty()
        if (environmentId.isBlank() || accountId.isBlank()) return false
        val serverIds = session?.servers?.mapNotNull { it.id.trim().takeIf { id -> id.isNotEmpty() } }.orEmpty()
        return accountLocalData.clearLocalCacheForAccount(
            environmentId = environmentId,
            accountId = accountId,
            serverIds = serverIds,
        )
    }

    /**
     * RFC v9 §6.3 Guardrail 2b (Sign-out confirmation dialog with checked "Also clear local data"):
     * Wipes the signing-out account's SQLite partitions AND MMKV `slockPendingOutbox` before logout.
     */
    internal suspend fun clearAccountLocalDataForSignOut(sessionOverride: StoredAuthSession? = null): Boolean {
        val session = sessionOverride ?: authStore.readSession()
        val binding = currentAccountBindingOrNull()
        val environmentId = binding?.first ?: apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
        val accountId = binding?.second ?: session?.user?.id?.trim().orEmpty()
        if (environmentId.isBlank() || accountId.isBlank()) return false
        synchronized(signOutClearedLocalDataBindingsLock) {
            signOutClearedLocalDataBindings += (environmentId to accountId)
        }
        val serverIds = session?.servers?.mapNotNull { it.id.trim().takeIf { id -> id.isNotEmpty() } }.orEmpty()
        return accountLocalData.clearAccountLocalDataOnSignOut(
            environmentId = environmentId,
            accountId = accountId,
            serverIds = serverIds,
        )
    }

    /**
     * The process auth binding (environment, account) right now, for synchronous first-frame cache
     * reads; null before the binding is known.
     */
    internal fun currentAccountBindingOrNull(): Pair<String, String>? =
        replyCacheAuthContext.value?.let { context ->
            val environment = context.environmentId.trim().trimEnd('/').takeIf { it.isNotBlank() }
            val account = context.accountId.trim().takeIf { it.isNotBlank() }
            if (environment == null || account == null) null else environment to account
        }

    /**
     * #proj-mobile:#290: recently used server logos and member/joint-actor http(s) avatar URLs to
     * promote from Coil's disk cache into its memory cache at startup so frame 1 paints directly
     * from memory without flashing placeholders.
     */
    internal fun startupPrewarmAvatarUrls(
        maxMemberUrls: Int = 48,
        maxJointUrls: Int = 16,
    ): List<String> {
        val session = authStore.readCommittedSessionSnapshot() ?: return emptyList()
        val apiBaseUrl = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
        val accountId = session.user.id.trim().takeIf { it.isNotEmpty() } ?: return emptyList()
        val ownerKey = currentAccountBindingOrNull()?.let { (env, acc) -> "$env|$acc" } ?: "$apiBaseUrl|$accountId"
        val rawUrls = ArrayList<String>()
        val selectedId = session.currentServerId
        fun String?.addIfHttpOrRelative() {
            val clean = this?.trim()?.takeIf { it.isNotEmpty() } ?: return
            if (
                clean.startsWith("http://", ignoreCase = true) ||
                clean.startsWith("https://", ignoreCase = true) ||
                clean.startsWith("/api/avatars/", ignoreCase = true) ||
                clean.startsWith("/avatars/", ignoreCase = true)
            ) {
                rawUrls.add(clean)
            }
        }
        session.servers
            .sortedByDescending { it.id == selectedId }
            .forEach { server -> server.avatarUrl.addIfHttpOrRelative() }
        session.user.avatarUrl.addIfHttpOrRelative()
        rawUrls += memberAvatarRefStore.recentHttpAvatarUrls(maxMemberUrls, ownerKey = ownerKey)
        rawUrls += jointActorRefStore.recentHttpAvatarUrls(maxJointUrls, ownerKey = ownerKey)
        val resolved = LinkedHashSet<String>()
        for (raw in rawUrls) {
            val candidate = raftAvatarImageCandidates(raw, apiBaseUrl).firstOrNull() ?: continue
            if (candidate.startsWith("http://", ignoreCase = true) || candidate.startsWith("https://", ignoreCase = true)) {
                resolved += candidate
            }
        }
        return resolved.toList()
    }

    private fun allComputersStores(): List<SharedComputersStore> =
        shellComputersStores.entries().map { (_, store) -> store }.distinct()
    private val shellCreateAgentFormStores = RaftShellScopedStoreCache<SharedCreateAgentFormStore>()
    private val shellServerRuntimeCatalogRepositories = RaftShellScopedStoreCache<SharedServerRuntimeCatalogRepository>()
    private val shellServerModelLabelCatalogRepositories = RaftShellScopedStoreCache<SharedServerModelLabelCatalogRepository>()
    private val shellCreateAgentFormOwnerJobs = RaftShellScopedStoreCache<Job>()
    private val shellAuthLoginGenerations = RaftShellScopedStoreCache<SharedAuthLoginGeneration>()
    private val shellAuthLoginGenerationJobs = RaftShellScopedStoreCache<Job>()
    private val shellNavigationCoordinators = RaftShellScopedStoreCache<SharedWindowNavigationCoordinator>()
    private val shellForegroundBannerStores = RaftShellScopedStoreCache<SharedForegroundBannerStore>()
    private val shellConversationIdentityHubs =
        RaftShellScopedStoreCache<SharedConversationIdentityHub>()
    private val shellRealtimeRoomLeaseRegistries =
        RaftShellScopedStoreCache<SharedRealtimeRoomLeaseRegistry>()
    private val shellAdaptiveWorkspaceStores =
        RaftShellScopedStoreCache<SharedAdaptiveWorkspaceStore>()
    private val shellAdaptiveScrollAnchorStores =
        RaftShellScopedStoreCache<SharedAdaptiveScrollAnchorStore>()
    private val shellPeerReadReceiptStores =
        RaftShellScopedStoreCache<SharedPeerReadReceiptStore>()
    private val shellAgentTypingStores =
        RaftShellScopedStoreCache<SharedAgentTypingStore>()
    private val shellConversationWorkerStateStores =
        RaftShellScopedStoreCache<SharedConversationWorkerStateStore>()
    private val shellConversationFailedTurnStores =
        RaftShellScopedStoreCache<SharedConversationFailedTurnStore>()
    private val processReadReceiptLock = SynchronizedObject()
    private var processReadReceiptCoordinator: ReadReceiptCoordinator? = null
    private val processReadReceiptRepositories = mutableMapOf<ReadReceiptOwner, RealReadReceiptRepository>()
    private val homeStores = RaftShellScopedStoreCache<SharedHomeStore>()
    private val homeActivityStores = RaftShellScopedStoreCache<SharedActivityStore>()
    private val homeSearchSavedStoresLock = SynchronizedObject()
    private val homeSearchSavedStores = mutableMapOf<RaftShellStoreScope, MutableList<SharedHomeSearchSavedStore>>()
    private val homeStoreScopes = RaftShellScopedStoreCache<CoroutineScope>()
    private val homeActivityStoreScopes = RaftShellScopedStoreCache<CoroutineScope>()
    private val processReadStateV1Canary: ReadStateV1ProductionCanary by lazy {
        ReadStateV1ProductionCanary(
            isEnabledForServer = { owner, channelId ->
                val serverEffective =
                    serverFeatureFlags.isEnabled(ServerId(owner.serverId), SYNC_CORE_READ_STATE_V1_FEATURE_FLAG_KEY)
                ProcessReadStateV1DiagnosticOverride.controller
                    .decide(serverEffective, owner, channelId)
                    .finalEffective
            },
            store = SqlDelightReadStateV1Store(sqlDatabase, now = ::defaultNowMillis),
            onProjection = { _, _, _ -> },
            onProjectionWithEvidence = { owner, _, fact ->
                val currentHomeStores = homeStores.entries()
                val currentActivityStores = homeActivityStores.entries()
                currentHomeStores.forEach { (_, store) -> store.applyReadStateV1Projection(owner, fact) }
                currentActivityStores.forEach { (_, store) -> store.applyReadStateV1Projection(owner, fact) }
                ReadStateV1DestinationPublication(
                    homeStoreCount = currentHomeStores.size,
                    activityStoreCount = currentActivityStores.size,
                )
            },
            publicationGate = { owner, channelId, publish ->
                val serverEffective =
                    serverFeatureFlags.isEnabled(ServerId(owner.serverId), SYNC_CORE_READ_STATE_V1_FEATURE_FLAG_KEY)
                ProcessReadStateV1DiagnosticOverride.controller.runPublicationIfEffective(
                    serverEffective = serverEffective,
                    owner = owner,
                    channelId = channelId,
                    publish = publish,
                )
            },
            onRebaseline = { owner, _, channelId ->
                homeStores.entries().forEach { (_, store) -> store.dispatch(SharedHomeIntent.ForegroundRefresh) }
                homeActivityStores.entries().forEach { (_, store) ->
                    store.requestReadStateV1Rebaseline(owner, channelId)
                }
                sharedInfoLogger("ReadStateV1Canary", "rebaseline")("serverId=${owner.serverId}")
            },
            logger = sharedInfoLogger("ReadStateV1Canary", "production_canary"),
        ).also { canary ->
            ProcessReadStateV1DiagnosticOverride.controller.setOnChanged(canary::refreshEffectiveState)
        }
    }

    private suspend fun handlePresenceTransportConnected(
        grant: RealtimeGrantRecord,
        transportEpoch: Long
    ) {
        // Task #167: the durable message window must not append the new socket's frames after the old
        // tail. Only a current grant may move the epoch, so a late signal from a retired identity is ignored.
        realtimeAuthorityProvider.runIfCurrentGrant(grant) {
            realtimeDomainEventOwner.noteTransportEpoch(grant, transportEpoch)
            // A new socket has no agent activity subscriptions: ask for the open screens' agents again.
            agentActivitySubscriptions.onConnected(grant.serverId)
            // A new socket has no visible-scope heartbeat registration: re-send all active leased rooms.
            postCombinedHeartbeatScopes(grant.serverId)
            val afterDrop = RaftRealtimeConnectionCauses.connectedAfterDrop(grant.serverId)
            // #proj-mobile:#504: a reconnect after a drop sets off every page's catch-up at once.
            if (afterDrop) networkRequestScheduler.limitBackgroundFor()
            // #198: the socket is back (servers without `rooms:joined` send nothing later); pages of
            // this server re-check what they show. Its `rooms:joined` carries the same epoch: one catch-up.
            RaftFreshnessSignal.onReconnected(
                grant.serverId,
                transportEpoch,
                afterDrop = afterDrop,
            )
        }
        var rebaselineResult: ProcessPresenceTransportRebaselineResult? = null
        var rebaselineOwner: ProcessServerMembersOwner? = null
        val admitted =
            realtimeAuthorityProvider.runIfCurrentGrant(grant) {
                val context = replyCacheAuthContext.value
                if (
                    context == null ||
                    context.authorityGeneration != grant.authGeneration ||
                    context.accountId != grant.principalId
                ) {
                    return@runIfCurrentGrant
                }
                val owner = context.ownerFor(grant.serverId) ?: return@runIfCurrentGrant
                rebaselineOwner = owner
                rebaselineResult =
                    processMemberPresenceRegistry.rebaselineTransport(
                        owner = owner,
                        writeGeneration = context.writeGeneration,
                        transport =
                            ProcessPresenceTransportEpoch(
                                connectionFamilyId = grant.connectionFamilyId,
                                epoch = transportEpoch
                            )
                    )
            }
        val result = rebaselineResult
        if (
            !admitted ||
            result == null ||
            result == ProcessPresenceTransportRebaselineResult.Rejected
        ) {
            return
        }
        val owner = rebaselineOwner ?: return
        // Epoch + rebaseline above and the roster flight/cache retirement stay immediate; only the
        // roster refetch takes the reconnect jitter (Tenny 10-27, web #11453).
        val transport = ProcessPresenceTransportEpoch(connectionFamilyId = grant.connectionFamilyId, epoch = transportEpoch)
        // Decided once for this connect: the pull below and the roster refetch's scope (agents only).
        val syncOn = syncChangesPullAllowed(owner.serverId)
        val rosterDecision =
            presenceTransportRosterRefetch.onTransportRebaselined(
                owner = owner,
                transport = transport,
                rebaselineResult = result,
                agentsOnlyOnReconnect = syncOn,
            )
        if (!syncOn) return
        // Incremental sync (mobile_sync_changes_v0): what changed during the outage. A RE-connect
        // pull waits 0–2 s and its snapshot reloads (first sync, reset) take the roster's 0–20 s.
        val reconnect = rosterDecision != RaftReconnectRefetchDecision.Immediate
        // The connect right after a server switch is a reconnect (agents-only refetch) but not jittered.
        val jittered = reconnect && rosterDecision != RaftReconnectRefetchDecision.ImmediateAfterSwitch
        val fallback: (() -> Unit)? =
            if (reconnect) ({ presenceTransportRosterRefetch.onSyncPullFailed(owner, transport) }) else null
        val requested =
            requestSyncChangesPull(
                serverId = owner.serverId,
                trigger = "reconnect",
                jitterSnapshots = jittered,
                jitterPull = jittered,
                // A RE-connect refetched only agents: a pull that dropped the cursor gets the full
                // roster refetch back (a first failure keeps it and refetches nothing, #proj-mobile:#112).
                onFailed = fallback,
            )
        if (!requested) fallback?.invoke()
    }

    private val machinesSyncRefreshCoalescer: RaftRecentServerRefreshCoalescer by lazy {
        RaftRecentServerRefreshCoalescer(
            scope = threadSendScope,
            logger = sharedInfoLogger("SlockSync", "sync_changes"),
        )
    }

    /**
     * Incremental sync on: machine online status (`machine:status`) is not in the change log
     * (Scout 10-27), so a reconnect (after the jitter) and a foreground return read the machine
     * list again: every Computers list open for the server, and Home's machine notifications
     * (offline-computer alerts; read only for users who manage machines). Home reloads reuse what
     * this read ([SharedHomeDataSource.loadNotificationsAfterHomeLoad]).
     */
    internal suspend fun refreshMachinesForSync(
        serverId: String,
        reason: String,
        coalesceFreshWithin: Duration = Duration.ZERO,
        notStartedBefore: kotlin.time.ComparableTimeMark? = null,
    ): Boolean =
        refreshMachinesForSyncIfPermitted(
            serverId = serverId,
            reason = reason,
            coalesceFreshWithin = coalesceFreshWithin,
            notStartedBefore = notStartedBefore,
            isGuest = ::viewerIsServerGuest,
            coalescer = machinesSyncRefreshCoalescer,
            logger = sharedInfoLogger("SlockSync", "sync_changes"),
            onGuestSkipped = {
                syncComputersStores(serverId).forEach { store ->
                    if (store.hasLoadedOrObservedServer(serverId)) {
                        runCatchingPreservingCancellation { store.ensureComputerPickerForServer(serverId) }
                    }
                }
            },
        ) {
            val stores = syncComputersStores(serverId)
            var allSucceeded = true
            stores.forEach { store ->
                val ok =
                    runCatchingPreservingCancellation { store.reloadMachinesForSyncSucceeded(serverId) }
                        .getOrDefault(false)
                if (!ok) allSucceeded = false
            }
            refreshHomeMachineNotifications(serverId, reason)
            sharedInfoLogger("SlockSync", "sync_changes")(
                "sync_machines_refresh serverId=$serverId computersStores=${stores.size} ok=$allSucceeded reason=$reason"
            )
            allSucceeded
        }

    /**
     * Home's machine notifications of every shell showing [serverId]: a Machines-scope refresh, which
     * drops the machine list Home holds and (Home visible) reads it again; a hidden Home reads it on
     * its return reload.
     */
    private fun refreshHomeMachineNotifications(serverId: String, reason: String) {
        val activeScopes = scopesForServer(serverId).toSet()
        val event =
            RealtimeRefreshRequired(scope = RealtimeRefreshScope.Machines, reason = reason, serverId = ServerId(serverId))
        homeStores.entries().forEach { (scope, store) ->
            if (scope in activeScopes) store.dispatch(SharedHomeIntent.ApplyRealtimeEvent(serverId, event))
        }
    }

    /** A full-list refetch standing in for a failed incremental pull: always after the reconnect jitter. */
    internal fun scheduleSyncFallbackRefetch(serverId: String, source: String, refetch: suspend () -> Unit) {
        reconnectRefetchJitter.scheduleDelayed(serverId = serverId, source = source, refetch = refetch)
    }

    /** `GET /api/sync/changes` cursors per environment, account and server (same lifetime as the account caches). */
    private val syncCursorStore: RaftSyncCursorStore by lazy { RaftSyncCursorStore(sharedPreferenceStore) }

    /** Task list transport for `/sync/changes` `task` resnapshots and `tasks` reset reloads. */
    private val syncTasksDataSource: SharedTasksDataSource by lazy {
        SharedTasksDataSource(api = NetworkRaftTasksApi(networkClient))
    }

    /**
     * Micro-batched loader for `GET /api/tasks/channel/:channelId/reply-counts?taskIds=...`
     * (slock#19439): visible channel task rows whose `conversationReplyCount` was omitted ask here
     * instead of scanning every discussion on channel open.
     */
    private val taskReplyCountLoaderLazy = lazy {
        SharedTaskReplyCountLoader(
            scope = RaftStoreThreading.newScope(),
            fetchCounts = { serverId, channelId, taskIds ->
                syncTasksDataSource.loadChannelTaskReplyCounts(
                    serverId = serverId,
                    channelId = channelId,
                    taskIds = taskIds,
                    priority = DataRequestPriority.Background,
                )
            },
            applyCounts = { serverId, counts, expectedOwnerIdentity ->
                tasksDataStore.applyTaskConversationReplyCounts(
                    serverId = serverId,
                    counts = counts,
                    expectedOwnerIdentity = expectedOwnerIdentity,
                )
            },
            ownerIdentityProvider = {
                authStore.readSession()?.let { session ->
                    "${apiEnvironmentStore.current().apiBaseUrl.trimEnd('/')}|${session.user.id}"
                }
            },
        ).also { loader ->
            threadSendScope.launch {
                authStore.authSessionEvents.collect { event ->
                    when (event) {
                        is AuthSessionEvent.Authenticated,
                        is AuthSessionEvent.Cleared -> loader.reset()
                        is AuthSessionEvent.BindingMetadataChanged,
                        is AuthSessionEvent.TokensRotated -> Unit
                    }
                }
            }
        }
    }
    internal val taskReplyCountLoader: SharedTaskReplyCountLoader by taskReplyCountLoaderLazy

    /**
     * The sync reloads that failed, for the next pull to read again. Shared with the Home and
     * Activity stores, whose list reads settle the reloads sync dispatched to them.
     */
    private val syncReloadLedger: RaftSyncReloadLedger by lazy { RaftSyncReloadLedger() }

    private val syncChangesEngine: RaftSyncChangesEngine by lazy {
        RaftSyncChangesEngine(
            api =
                RaftSyncChangesNetworkApi(
                    networkClient,
                    // Always ask for each server's Activity rows (inbox_row) and saved_message
                    // incremental sync (#raft-architecture:#84).
                    capabilities = { setOf(SYNC_CAPABILITY_INBOX_ROW, SYNC_CAPABILITY_SAVED_MESSAGE) },
                ),
            cursors = syncCursorStore,
            sink =
                RaftSyncChangesStoreRouter(
                    targets = syncStoreTargets,
                    ledger = syncReloadLedger,
                    logger = sharedInfoLogger("SlockSync", "sync_changes"),
                ),
            // Same account and the server still selected by a shell: a server switch retires the pull.
            isCurrent = { scope ->
                currentSyncScope(scope.serverId) == scope && scopesForServer(scope.serverId).isNotEmpty()
            },
            snapshotJitterDelay = { delay(reconnectRefetchJitterMillis(kotlin.random.Random.Default)) },
            pullJitterDelay = {
                delay(
                    reconnectRefetchJitterMillis(
                        kotlin.random.Random.Default,
                        maxMillis = SYNC_CHANGES_RECONNECT_PULL_JITTER_MAX_MILLIS
                    )
                )
            },
            outerTimeoutMillis = SYNC_CHANGES_OUTER_SAFETY_TIMEOUT_MILLIS,
            logger = sharedInfoLogger("SlockSync", "sync_changes"),
            visibilitySnapshot = { RaftProcessNetworkRequestLifetime.coordinator.visibilitySnapshot() },
            deviceClockSnapshot = { raftDeviceMonotonicClockSnapshotOrNull() },
            captureRosterMovesWatermark = { agentMovingTracker.moveEventsSoFar() },
        )
    }

    /** Whether [requestSyncChangesPull] would pull [serverId] now (signed in, selected). */
    internal fun syncChangesPullAllowed(serverId: String): Boolean {
        val scope = currentSyncScope(serverId) ?: return false
        return scopesForServer(scope.serverId).isNotEmpty()
    }

    /** The one retry after a first transient pull failure, per scope (#proj-mobile:#112). */
    private val syncTransientRetry: RaftSyncTransientRetry by lazy {
        RaftSyncTransientRetry(
            scope = threadSendScope,
            logger = sharedInfoLogger("SlockSync", "sync_changes"),
            isForeground = { RaftStaleReadRecoverySignals.foreground.value },
        )
    }

    /** The waits a pull's answer asks for (`retryAfterMs`, a delayed `inboxReset`), per scope. */
    private val syncRetryAfter: RaftSyncRetryAfter by lazy {
        RaftSyncRetryAfter(
            scope = threadSendScope,
            isForeground = { RaftStaleReadRecoverySignals.foreground.value },
            logger = sharedInfoLogger("SlockSync", "sync_changes"),
        )
    }

    /**
     * One debounced pull (trigger `realtime`) for the realtime events Activity cannot settle from its
     * own read: a live message for a row it lacks, a `notification:retract` ([requestRealtimeSyncPull]).
     */
    private val syncRealtimePull: RaftSyncRealtimePull by lazy {
        RaftSyncRealtimePull(
            scope = threadSendScope,
            pull = { scope, trigger ->
                if (currentSyncScope(scope.serverId) == scope) launchSyncChangesPull(scope.serverId, trigger = trigger) else null
            },
            isForeground = { RaftStaleReadRecoverySignals.foreground.value },
            logger = sharedInfoLogger("SlockSync", "sync_changes"),
        )
    }

    /**
     * Activity could not settle a realtime event ([reason]) from its own read: one debounced pull of
     * [serverId] ([RaftSyncRealtimePull]). Only for a server a shell has selected, signed in (the
     * pull always asks for the inbox_row capability). Called under the Activity store's realtime
     * lock: it only queues.
     */
    internal fun requestRealtimeSyncPull(serverId: String, reason: String) {
        val scope = currentSyncScope(serverId) ?: return
        if (scopesForServer(scope.serverId).isEmpty()) return
        syncRealtimePull.request(scope, reason)
    }

    private val syncPullJobsLock = SynchronizedObject()
    private val syncPullJobs = mutableMapOf<String, MutableSet<Job>>()

    /**
     * Server switch (Tenny 10-27): only the selected server pulls. A pull of a server no shell
     * selects any more is cancelled, and so is its waiting transient retry (its cursor is only
     * written once a whole pull is done, so the next pull of that server asks for that pull's pages
     * again; applying them twice is harmless).
     */
    private fun cancelUnselectedSyncPulls() {
        val cancelled =
            synchronized(syncPullJobsLock) {
                syncPullJobs.filterKeys { scopesForServer(it).isEmpty() }.values.flatMap { it.toList() }
            }
        cancelled.forEach { it.cancel() }
        syncTransientRetry.cancelWhere(reason = "server_unselected") { scopesForServer(it.serverId).isEmpty() }
        syncRetryAfter.cancelWhere(reason = "server_unselected") { scopesForServer(it.serverId).isEmpty() }
        syncRealtimePull.cancelWhere(reason = "server_unselected") { scopesForServer(it.serverId).isEmpty() }
    }

    private val syncPullBindingGate = RaftSyncPullBindingGate()

    /** A pull asked for before the binding is known runs once the account is bound (review B, site 4). */
    private fun requestSyncChangesPullWhenBound(serverId: String, trigger: String) {
        if (requestSyncChangesPull(serverId, trigger = trigger)) return
        if (syncPullBindingGate.deferUntilBound(serverId, trigger, accountBinding.value)) {
            sharedInfoLogger("SlockSync", "sync_changes")(
                "sync_pull_deferred reason=binding_unknown server=$serverId trigger=$trigger"
            )
            // The binding may have become known in between: run now rather than wait for a change.
            runDeferredSyncPulls(accountBinding.value)
        }
    }

    private fun runDeferredSyncPulls(binding: RaftAccountBinding<ProcessPresenceAuthContext>) {
        syncPullBindingGate.onBinding(binding).forEach { pull ->
            requestSyncChangesPull(pull.serverId, trigger = pull.trigger)
        }
    }

    private fun currentSyncScope(serverId: String): RaftSyncScope? {
        val context = replyCacheAuthContext.value ?: return null
        return RaftSyncScope.of(context.environmentId, context.accountId, serverId)
    }

    /**
     * Pulls [serverId]'s changes since its cursor ([RaftSyncChangesEngine]) when it is a server a shell
     * has selected (other servers keep their summary fetch).
     * Triggers: socket (re)connect, foreground return, server select, realtime events Activity cannot
     * settle ([requestRealtimeSyncPull]). False when skipped.
     *
     * [onFailed] runs when the pull failed and dropped the cursor
     * ([RaftSyncPullResult.Failed.needsFullRefetchFallback]): the caller's full-list refetch it stood
     * in for (web client, Scout 10-27). A first transient failure on a cursor keeps it and does not
     * run [onFailed]: one retry pull 30–60 s later ([RaftSyncTransientRetry]) carries [onFailed] on,
     * unless a normal trigger pulls first (#proj-mobile:#112). A client-side failure (`cancelled`,
     * `gate_blocked`, `auth_refresh_failed`, #proj-mobile:#602) runs no [onFailed] and gets that one
     * retry too, with or without a cursor. The retry is scheduled and runs only in the foreground.
     * Callers must not refetch on their own
     * around this; a false return (no pull) is theirs to handle. [transientRetry]: this is that one
     * retry (it schedules none of its own).
     */
    internal fun requestSyncChangesPull(
        serverId: String,
        trigger: String,
        jitterSnapshots: Boolean = false,
        jitterPull: Boolean = false,
        onFailed: (() -> Unit)? = null,
        transientRetry: Boolean = false,
        onFinished: ((Boolean) -> Unit)? = null,
        onOutcome: ((RaftSyncPullOutcome?) -> Unit)? = null,
    ): Boolean = launchSyncChangesPull(serverId, trigger, jitterSnapshots, jitterPull, onFailed, transientRetry, onFinished, onOutcome) != null

    /** [requestSyncChangesPull], returning the pull's job (null when skipped). */
    private fun launchSyncChangesPull(
        serverId: String,
        trigger: String,
        jitterSnapshots: Boolean = false,
        jitterPull: Boolean = false,
        onFailed: (() -> Unit)? = null,
        transientRetry: Boolean = false,
        onFinished: ((Boolean) -> Unit)? = null,
        onOutcome: ((RaftSyncPullOutcome?) -> Unit)? = null,
    ): Job? {
        val scope = currentSyncScope(serverId) ?: return null
        if (scopesForServer(scope.serverId).isEmpty()) return null
        // A normal trigger pulling first makes a waiting retry moot (#proj-mobile:#112).
        if (!transientRetry) syncTransientRetry.onTriggerPull(scope)
        syncRetryAfter.onTriggerPull(scope)
        // It reads after every realtime hint so far: a waiting realtime pull is moot too.
        syncRealtimePull.onTriggerPull(scope)
        val finishedNotified = kotlinx.atomicfu.atomic(false)
        val notifyFinished: (Boolean, RaftSyncPullOutcome?) -> Unit = { ok, pullOutcome ->
            if (finishedNotified.compareAndSet(expect = false, update = true)) {
                onOutcome?.invoke(pullOutcome)
                onFinished?.invoke(ok)
            }
        }
        val job =
            threadSendScope.launch(start = CoroutineStart.LAZY) {
                var succeeded = false
                var pullOutcome: RaftSyncPullOutcome? = null
                // #proj-mobile:#602: a pull of this device's own return (any trigger, a reconnect caused
                // by the return included) gets the short transient retry; see RaftSyncTransientRetry.
                val startedOnForegroundReturn =
                    build.raft.app.network.RaftProcessForegroundReturn.returnedWithin(SYNC_CHANGES_FOREGROUND_RETURN_WINDOW_MILLIS)
                try {
                    val outcome = syncChangesEngine.pullWithOutcome(scope, trigger, jitterSnapshots, jitterPull)
                    val result = outcome.result
                    pullOutcome = outcome
                    succeeded = result is RaftSyncPullResult.Synced
                    when (result) {
                        is RaftSyncPullResult.Failed -> if (result.needsFullRefetchFallback) onFailed?.invoke()
                        // Stopped at the page cap with more waiting: go on in a follow-up pull, unless
                        // this pull left the cursor where it was (it would only ask the same again).
                        is RaftSyncPullResult.Synced ->
                            if (result.needsFollowUp) requestSyncChangesPull(scope.serverId, trigger = "truncated_follow_up")
                    }
                    // A first transient failure kept the cursor and refetched nothing: one retry 30–60 s
                    // later (2–5 s for a no-answer pull of a foreground return, #proj-mobile:#602), with
                    // this caller's fallback for when it fails again (#proj-mobile:#112).
                    // inbox_row capability: a held row (`retryAfterMs`) pulls again later; a delayed inboxReset
                    // retakes the Activity list then.
                    syncRetryAfter.onPullFinished(
                        scope,
                        result,
                        repull = {
                            if (currentSyncScope(scope.serverId) == scope) requestSyncChangesPull(scope.serverId, trigger = "retry_after")
                        },
                        reloadInbox = {
                            if (currentSyncScope(scope.serverId) == scope) {
                                syncStoreTargets.refreshActivity(scope.serverId, reason = "sync_inbox_reset_delayed")
                            }
                        },
                    )
                    syncTransientRetry.onPullFinished(
                        scope,
                        result,
                        wasRetry = transientRetry,
                        startedOnForegroundReturn = startedOnForegroundReturn,
                    ) {
                        if (currentSyncScope(scope.serverId) == scope) {
                            requestSyncChangesPull(scope.serverId, trigger = "transient_retry", onFailed = onFailed, transientRetry = true)
                        }
                    }
                } finally {
                    notifyFinished(succeeded, pullOutcome)
                    if (trigger == "foreground" || trigger == "server_selected") {
                        reportBadgeReconciledIfEligible(
                            serverId = scope.serverId,
                            syncOk = succeeded,
                            fromSyncChanges = true,
                        )
                    }
                }
            }
        synchronized(syncPullJobsLock) { syncPullJobs.getOrPut(scope.serverId) { mutableSetOf() } += job }
        job.invokeOnCompletion {
            synchronized(syncPullJobsLock) { syncPullJobs[scope.serverId]?.remove(job) }
            notifyFinished(false, null)
        }
        job.start()
        return job
    }

    internal fun refreshActivityForSyncFallback(serverId: String, reason: String) {
        syncStoreTargets.refreshActivity(serverId, reason)
    }

    internal suspend fun pullSyncChangesSucceeded(serverId: String, trigger: String): Boolean {
        val outcome = kotlinx.coroutines.CompletableDeferred<Boolean>()
        launchSyncChangesPull(serverId, trigger = trigger, onFinished = { outcome.complete(it) }) ?: return false
        return outcome.await()
    }

    private fun submitActivitySummaryFact(fact: ActivityUnreadSummaryFact) {
        activityUnreadSummaryStore.submitFact(fact)
        if (fact.authoritative && fact.source.startsWith("activity_canonical:")) {
            reportBadgeReconciledIfEligible(
                serverId = fact.serverId,
                syncOk = true,
                fromSyncChanges = false,
            )
        }
    }

    /**
     * #proj-mobile:#437: computes the current §1.4 cross-server app badge total (same formula as
     * `AppShellNotificationBadgeEffects` via [raftAppBadgeAcrossServers]), or `null` when neither
     * the Activity unread summary nor Home badge count has loaded yet.
     */
    internal fun computeCurrentAppBadgeActivityTotal(serverId: String): Int? {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        val summary = activityUnreadSummaryStore.currentProjection(ServerId(cleanServerId))
        val homeScope = scopesForServer(cleanServerId).firstOrNull()
        val homeState =
            homeScope?.let { homeStores.get(it)?.state?.value }
                ?: homeStores.entries().firstOrNull()?.second?.state?.value
        val fallback = homeState?.appBadgeCount ?: AppBadgeCount.UNKNOWN
        if (!summary.hasValue && fallback.source == AppBadgeSource.UNKNOWN) {
            return null
        }
        val currentServerCount =
            if (summary.hasValue) {
                summary.totalUnreadCount
            } else {
                fallback.count
            }
        val accountId =
            authStore.readCommittedSessionSnapshot()?.user?.id?.trim()?.takeIf { it.isNotEmpty() }
        val expectedOwner = accountId?.let { readReceiptOwner(cleanServerId, it) }
        val otherServerCounts = homeState?.serverActivityUnread?.countsForAccountOf(expectedOwner).orEmpty()
        val serverPushMuted = homeState?.serverActivityUnread?.serverPushMutedForAccountOf(expectedOwner).orEmpty()
        val levels =
            RaftNotificationLevelStore.state.value
                .filterValues { it.serverLevelKnown }
                .mapValues { it.value.server }
        return raftAppBadgeAcrossServers(
            currentServerId = cleanServerId,
            currentServerCount = currentServerCount,
            otherServerCounts = otherServerCounts,
            serverPushMuted = serverPushMuted,
            levels = levels,
        )
    }

    private val _foregroundBadgeReconcileEpoch = MutableStateFlow(0L)

    /** Increments whenever a foreground/canonical badge sync settles so the shell re-emits `bridge.appBadge`. */
    internal val foregroundBadgeReconcileEpoch: StateFlow<Long> = _foregroundBadgeReconcileEpoch.asStateFlow()

    /**
     * #proj-mobile:#437 / `#proj-notification:#9`: emits `mobile.badge.reconciled` once per
     * foreground once the first foreground sync settles. When `GET /api/me/badge` is active for
     * the current session, [versionedBadgeSync] owns `mobile.badge.reconciled` (and carries
     * `server_computed_at` / `version_gap_ms` / diagnostics counters); on older servers
     * (`404`/`405`/`501`), falls back to this legacy Activity reconciliation path.
     */
    internal fun reportBadgeReconciledIfEligible(
        serverId: String,
        syncOk: Boolean,
        fromSyncChanges: Boolean,
    ) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        if (versionedBadgeSync.ownsForegroundReconcile()) {
            if (syncOk && !RaftVersionedBadgeStore.state.value.hasFullSnapshot) {
                _foregroundBadgeReconcileEpoch.update { it + 1L }
            }
            return
        }
        if (
            !fromSyncChanges &&
            RaftBadgeTelemetry.currentForegroundLaunchKind() == RaftBadgeLaunchKind.Warm &&
            syncChangesPullAllowed(cleanServerId)
        ) {
            return
        }
        if (syncOk) {
            _foregroundBadgeReconcileEpoch.update { it + 1L }
        }
        if (RaftBadgeTelemetry.isCurrentForegroundReconciled()) return
        val total = computeCurrentAppBadgeActivityTotal(cleanServerId)
        if (total == null && syncOk) return
        RaftBadgeTelemetry.onForegroundSyncCompleted(
            serverId = cleanServerId,
            activityTotal = total ?: 0,
            syncOk = syncOk,
        )
    }

    private fun onVersionedBadgeReconcileSettled(settlement: VersionedBadgeReconcileSettlement) {
        val session = authStore.readCommittedSessionSnapshot()
        val activeServerId =
            session?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
                ?: session?.servers?.firstOrNull()?.id?.trim()?.takeIf { it.isNotEmpty() }
        when (settlement) {
            is VersionedBadgeReconcileSettlement.Applied -> {
                if (settlement.applied || settlement.reason == "foreground" || settlement.reason == "session_start") {
                    _foregroundBadgeReconcileEpoch.update { it + 1L }
                }
                if (!RaftBadgeTelemetry.isCurrentForegroundReconciled()) {
                    // Applying the snapshot releases holds and raises `lastSnapshotReadSeq`, so the
                    // hold / read-seq fields report the state captured just before it applied.
                    val diagnostics =
                        RaftVersionedBadgeStore.diagnosticsSnapshot(
                            activeServerId = activeServerId,
                            resetCounters = true,
                        ).withPreSnapshot(
                            pre = settlement.preSnapshot,
                            activeServerId = activeServerId,
                            holdsReleasedBySnapshot = settlement.holdsReleasedBySnapshot,
                        ).withReconcilingSnapshot(
                            snapshot = settlement.snapshot,
                            activeServerId = activeServerId,
                        )
                    RaftBadgeTelemetry.onForegroundSyncCompleted(
                        serverId = activeServerId,
                        activityTotal = settlement.effectiveTotal,
                        syncOk = true,
                        serverComputedAt = settlement.serverComputedAt,
                        versionedDiagnostics = diagnostics,
                        appliedComputedAtFallback = settlement.appliedComputedAtBefore,
                    )
                }
            }
            is VersionedBadgeReconcileSettlement.FallbackToLegacy -> {
                if (activeServerId != null) {
                    reportBadgeReconciledIfEligible(
                        serverId = activeServerId,
                        syncOk = true,
                        fromSyncChanges = false,
                    )
                }
            }
            is VersionedBadgeReconcileSettlement.TransientFailure -> {
                if (
                    (settlement.reason == "foreground" || settlement.reason == "session_start") &&
                    !RaftBadgeTelemetry.isCurrentForegroundReconciled()
                ) {
                    val badgeState = RaftVersionedBadgeStore.state.value
                    val fallbackTotal =
                        if (badgeState.hasFullSnapshot) {
                            badgeState.effectiveTotal
                        } else {
                            activeServerId?.let(::computeCurrentAppBadgeActivityTotal) ?: 0
                        }
                    val diagnostics =
                        RaftVersionedBadgeStore.diagnosticsSnapshot(
                            activeServerId = activeServerId,
                            resetCounters = true,
                        )
                    RaftBadgeTelemetry.onForegroundSyncCompleted(
                        serverId = activeServerId,
                        activityTotal = fallbackTotal,
                        syncOk = false,
                        serverComputedAt = null,
                        versionedDiagnostics = diagnostics,
                    )
                }
            }
        }
    }

    private fun syncServerMembersStores(serverId: String): List<SharedServerMembersStore> {
        val activeScopes = scopesForServer(serverId).toSet()
        return buildList {
            add(serverMembersStore)
            shellServerMembersStores.entries().forEach { (scope, store) -> if (scope in activeScopes) add(store) }
        }.distinct()
    }

    /**
     * The viewer's live role on [serverId] (`role` of `GET /api/servers`), read fresh from the
     * current session on every call so role changes (guest <-> member) take effect immediately.
     */
    internal suspend fun viewerServerRole(serverId: String): String? =
        authStore.readSession().serverRoleFor(serverId)

    /**
     * The viewer is a guest of [serverId] (`role` of `GET /api/servers`). slock answers a guest's
     * roster and machine lists 403 every time, so sync and background machine refreshes do not ask
     * for them (#proj-mobile:#269, #proj-mobile:#750); an unknown role still asks, and a 403 then
     * counts as not readable. Always read live from the current session (role can change).
     */
    internal suspend fun viewerIsServerGuest(serverId: String): Boolean =
        isGuestServerRole(viewerServerRole(serverId))

    /**
     * Re-reads `GET /servers` when the cached session still marks [serverId] as a guest so an
     * explicit user pull-to-refresh or Retry recovers from a missed `server:member-updated` event
     * without adding network traffic for non-guests or background refreshes (#proj-mobile:#750).
     */
    internal suspend fun refreshServerRoleIfGuest(serverId: String): StoredAuthSession? =
        refreshServerRoleIfGuest(
            serverId = serverId,
            currentRole = ::viewerServerRole,
            reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
        )

    private fun syncComputersStores(serverId: String): List<SharedComputersStore> {
        val activeScopes = scopesForServer(serverId).toSet()
        return shellComputersStores.entries().filter { (scope, _) -> scope in activeScopes }.map { it.second }.distinct()
    }

    /** Registers an active [SharedHomeSearchSavedStore] for [scope] to receive `saved_message` sync updates. */
    fun registerHomeSearchSavedStore(
        scope: RaftShellStoreScope,
        store: SharedHomeSearchSavedStore,
    ): () -> Unit {
        synchronized(homeSearchSavedStoresLock) {
            val stores = homeSearchSavedStores.getOrPut(scope) { mutableListOf() }
            if (stores.none { it === store }) stores += store
        }
        return {
            synchronized(homeSearchSavedStoresLock) {
                val stores = homeSearchSavedStores[scope]
                stores?.removeAll { it === store }
                if (stores != null && stores.isEmpty()) {
                    homeSearchSavedStores.remove(scope)
                }
            }
        }
    }

    private fun syncHomeSearchSavedStores(serverId: String): List<SharedHomeSearchSavedStore> {
        val activeScopes = scopesForServer(serverId).toSet()
        return synchronized(homeSearchSavedStoresLock) {
            homeSearchSavedStores
                .filterKeys { it in activeScopes }
                .values
                .flatten()
                .distinct()
        }
    }

    /** Local saved message IDs when an active Saved store holds a complete, non-reset snapshot. */
    fun localSavedMessageIdsOrNull(serverId: ServerId, userId: String): Set<String>? =
        syncHomeSearchSavedStores(serverId.value).firstNotNullOfOrNull { store ->
            store.localSavedMessageIdsOrNull(serverId, userId)
        }

    /** Optimistically notifies active Saved stores on [serverId] of a local save accepted by the server. */
    fun recordLocalMessageSaved(
        serverId: String,
        userId: String,
        messageId: MessageId,
        channelId: ChannelId,
        savedAt: String? = null,
    ) {
        syncHomeSearchSavedStores(serverId).forEach { store ->
            store.recordLocalSaveOptimistic(ServerId(serverId), userId, messageId, channelId, savedAt)
        }
    }

    /** Optimistically notifies active Saved stores on [serverId] of a local unsave accepted by the server. */
    fun recordLocalMessageUnsaved(
        serverId: String,
        userId: String,
        messageId: MessageId,
    ) {
        syncHomeSearchSavedStores(serverId).forEach { store ->
            store.recordLocalUnsaveOptimistic(ServerId(serverId), userId, messageId)
        }
    }

    /** The stores incremental sync writes into: every store of a shell showing the server, through its reducer. */
    private val syncStoreTargets: RaftSyncStoreTargets =
        object : RaftSyncStoreTargets {
            override fun rosterServer(serverId: String): ServerSummary? =
                syncServerMembersStores(serverId).firstNotNullOfOrNull { store ->
                    store.currentServerMembersEntry(ServerId(serverId))
                        .takeIf { it.status == SharedServerMembersLoadStatus.Loaded }
                        ?.server
                }

            override suspend fun supersedeRosterLoad(serverId: String, reason: String) {
                replyCacheAuthContext.value?.ownerFor(serverId)?.let { owner ->
                    processServerMembersCore.invalidate(owner = owner, reason = reason)
                }
            }

            override fun machineNames(serverId: String): Map<String, String> =
                syncComputersStores(serverId).firstNotNullOfOrNull { store ->
                    store.currentMachineNames(serverId).takeIf { it.isNotEmpty() }
                } ?: syncServerMembersStores(serverId).firstNotNullOfOrNull { store ->
                    store.currentServerMembers(ServerId(serverId)).knownComputerNames().takeIf { it.isNotEmpty() }
                }.orEmpty()

            override suspend fun applyRosterRows(
                serverId: String,
                upserts: List<MemberProfile>,
                deletes: List<Pair<MemberId, MemberKind>>
            ) {
                applyRosterRowsWithWatermark(serverId, upserts, deletes, movesAtRequest = null)
            }

            override suspend fun applyRosterRowsWithWatermark(
                serverId: String,
                upserts: List<MemberProfile>,
                deletes: List<Pair<MemberId, MemberKind>>,
                movesAtRequest: Long?,
            ) {
                syncServerMembersStores(serverId).forEach { store ->
                    store.applySyncedRosterRows(ServerId(serverId), upserts, deletes, movesAtRequest = movesAtRequest)
                }
            }

            override suspend fun recordSyncedDeletedAgents(
                serverId: String,
                deletedAgents: List<MemberProfile>
            ) {
                syncServerMembersStores(serverId).forEach { store ->
                    store.recordDeletedAgents(ServerId(serverId), deletedAgents)
                }
            }

            override suspend fun applyMachineRows(serverId: String, upserts: List<ComputerSummary>, deletes: Set<String>) {
                syncComputersStores(serverId).forEach { store -> store.applySyncedMachineRows(serverId, upserts, deletes) }
                // Home's machine notifications are built from the machine list: read it again (and
                // drop the copy sync-on Home reloads reuse).
                refreshHomeMachineNotifications(serverId, reason = "sync_changes")
            }

            override suspend fun applyChannelProfileRows(
                serverId: String,
                updates: List<RaftSyncChannelProfileUpdate>,
            ) {
                val targetServerId = ServerId(serverId)
                updates.forEach { update ->
                    applyChannelMetadataUpdated(
                        serverId = targetServerId,
                        channelId = update.channelId,
                        name = update.name,
                        description = update.description,
                        updateDescription = update.updateDescription,
                        channelType = update.channelType,
                        guestVisible = update.guestVisible,
                        archived = update.archived,
                    )
                }
            }

            override suspend fun applyChannelDeletes(
                serverId: String,
                channelIds: Set<ChannelId>,
            ) {
                val targetServerId = ServerId(serverId)
                channelIds.forEach { channelId ->
                    channelEntityStore.evictIfUnarchived(targetServerId, channelId)
                }
            }

            override fun refreshHome(serverId: String, reason: String) {
                val activeScopes = scopesForServer(serverId).toSet()
                val event =
                    RealtimeRefreshRequired(
                        scope = RealtimeRefreshScope.Home,
                        reason = reason,
                        serverId = ServerId(serverId),
                        supersedesInFlightLoad = true
                    )
                homeStores.entries().forEach { (scope, store) ->
                    if (scope in activeScopes) store.dispatch(SharedHomeIntent.ApplyRealtimeEvent(serverId, event))
                }
            }

            override fun refreshActivity(serverId: String, reason: String) {
                val activeScopes = scopesForServer(serverId).toSet()
                val event = build.raft.app.model.ActivityChanged(ServerId(serverId), source = reason)
                homeActivityStores.entries().forEach { (scope, store) ->
                    if (scope in activeScopes) store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(event))
                }
                activityUnreadSummaryStore.refresh(ServerId(serverId), reason = reason)
            }

            override suspend fun applyInboxRows(serverId: String, changes: List<RaftSyncInboxRowChange>): RaftSyncInboxRowsOutcome {
                val activeScopes = scopesForServer(serverId).toSet()
                val outcomes =
                    homeActivityStores.entries()
                        .filter { (scope, _) -> scope in activeScopes }
                        .map { (_, store) -> store.applySyncInboxRowsOnStore(serverId, changes) }
                // A store that could not take them reads its list through the `conversation` changes, as
                // before the capability (and so do the others: a duplicate read is harmless).
                val applied = outcomes.filterIsInstance<RaftSyncInboxRowsOutcome.Applied>()
                if (applied.isEmpty() || applied.size != outcomes.size) return RaftSyncInboxRowsOutcome.NotApplied
                // #proj-mobile:#163: every active Activity store applied `inbox_row` in place and
                // published updated unread counts via `onSummaryFact`; do not fire a redundant
                // `GET /api/channels/inbox?limit=1` summary poll here.
                return RaftSyncInboxRowsOutcome.Applied(applied.map { it.settledIds }.reduce { a, b -> a intersect b })
            }

            override suspend fun applyRemoteDone(serverId: String, channelId: String, doneFrontierSeq: String?): ActivityRemoteDoneOutcome {
                val activeScopes = scopesForServer(serverId).toSet()
                // Every store showing the server applies it; one that can't tell reads the lists (all of them).
                val outcomes =
                    homeActivityStores.entries()
                        .filter { (scope, _) -> scope in activeScopes }
                        .map { (_, store) -> store.applyRemoteDoneOnStore(channelId, doneFrontierSeq) }
                return when {
                    outcomes.isEmpty() || ActivityRemoteDoneOutcome.CannotTell in outcomes -> ActivityRemoteDoneOutcome.CannotTell
                    ActivityRemoteDoneOutcome.KeptNewerActivity in outcomes -> ActivityRemoteDoneOutcome.KeptNewerActivity
                    else -> ActivityRemoteDoneOutcome.Removed
                }
            }

            override suspend fun refreshChannelMembers(
                serverId: String,
                channelIds: Set<String>?,
                reason: String,
            ): RaftSyncChannelMembersRefreshResult {
                val failedChannelIds = LinkedHashSet<String>()
                for (store in syncServerMembersStores(serverId)) {
                    failedChannelIds += store.refreshLoadedChannelMembers(ServerId(serverId), channelIds, reason)
                }
                return if (failedChannelIds.isEmpty()) {
                    RaftSyncChannelMembersRefreshResult.AllSucceeded
                } else {
                    RaftSyncChannelMembersRefreshResult.FailedChannels(failedChannelIds)
                }
            }

            override suspend fun reloadRoster(serverId: String, reason: String): RaftSyncSnapshotRead {
                // slock refuses a guest `servers/:id/members` every time (routes/servers.ts:2516): not asked.
                if (viewerIsServerGuest(serverId)) return RaftSyncSnapshotRead.NotReadable
                // A forced load joins a roster flight already running, read before this change: retire
                // it first (generation bump, its late answer is dropped), then one fresh forced read
                // through the process roster core that every shell store publishes (Tenny 10-27).
                replyCacheAuthContext.value?.ownerFor(serverId)?.let { owner ->
                    processServerMembersCore.invalidate(owner = owner, reason = reason)
                }
                val results =
                    syncServerMembersStores(serverId).map { store ->
                        runCatchingPreservingCancellation {
                            store.refreshMembers(
                                serverId = ServerId(serverId),
                                priority = DataRequestPriority.Background,
                                force = true,
                                reason = reason
                            )
                        }.getOrNull()
                    }
                // A guest's `servers/:id/members` is a 403: not readable, not a failure (#proj-mobile:#112).
                return results.syncSnapshotRead()
            }

            override suspend fun applyMessageRows(serverId: String, messages: List<Message>) {
                // The open conversation pages of every shell showing the server, as a `message:updated`
                // reaches them (their reducer replaces the message by id; one not held is left alone).
                val activeScopes = scopesForServer(serverId).toSet()
                shellRealtimeDomainEventOwners.entries()
                    .filter { (scope, _) -> scope in activeScopes }
                    .forEach { (_, owner) ->
                        messages.forEach { message -> owner.deliverSyncedMessageUpdate(serverId, MessageUpdated(message)) }
                    }
            }

            override suspend fun applyMessageDeletes(serverId: String, messageIds: Set<String>) {
                if (messageIds.isEmpty()) return
                if (resolvedQuotesStoreLazy.isInitialized()) {
                    messageIds.forEach { id -> resolvedQuotesStore.invalidateQuotesOf(serverId, id) }
                }
                val activeScopes = scopesForServer(serverId).toSet()
                val events =
                    messageIds.map { id ->
                        build.raft.app.model.MessageHidden(
                            messageId = build.raft.app.model.MessageId(id),
                            channelId = ChannelId(""),
                            hiddenForMe = false,
                        )
                    }
                shellRealtimeDomainEventOwners.entries()
                    .filter { (scope, _) -> scope in activeScopes }
                    .forEach { (_, owner) ->
                        events.forEach { event -> owner.deliverSyncedMessageHidden(serverId, event) }
                    }
            }

            override suspend fun reloadMachines(serverId: String, reason: String): RaftSyncSnapshotRead {
                // A guest has no `viewMachines` (shared serverPermissions.ts:115; routes/servers.ts:3924): not asked.
                if (viewerIsServerGuest(serverId)) return RaftSyncSnapshotRead.NotReadable
                val stores = syncComputersStores(serverId)
                // No Computers store open for the server: nothing in memory to refresh, its first load reads the server.
                if (stores.isEmpty()) return RaftSyncSnapshotRead.Taken
                // A viewer without `viewMachines` gets a 403: not readable, as for the roster (#proj-mobile:#112).
                return stores
                    .map { store ->
                        runCatchingPreservingCancellation { store.reloadMachinesForSync(serverId) }.getOrNull()
                    }
                    .syncSnapshotRead()
            }

            override suspend fun applyTaskChanges(
                serverId: String,
                mutations: List<SharedSyncedTaskMutation>,
            ): Set<String> {
                if (mutations.isEmpty() || scopesForServer(serverId).isEmpty()) return emptySet()
                return tasksDataStore.applySyncedTaskChangesForCurrentOwner(serverId, mutations).conflictedChannelIds
            }

            override suspend fun dropChannelTasks(serverId: String, channelIds: Set<String>) {
                if (channelIds.isEmpty()) return
                channelIds.forEach { channelId -> tasksDataStore.dropChannelTasksForSync(serverId, channelId) }
            }

            override suspend fun refreshTasks(
                serverId: String,
                channelIds: Set<String>?,
                reason: String,
            ): Boolean {
                val targetServerId = ServerId(serverId)
                return tasksDataStore.refreshForSync(
                    serverId = serverId,
                    channelIds = channelIds,
                    isServerActive = { scopesForServer(serverId).isNotEmpty() },
                    fetchServerPage = {
                        when (
                            val page =
                                syncTasksDataSource.loadServerTasksPage(
                                    serverId = targetServerId,
                                    limit = TASKS_SERVER_PAGE_LIMIT,
                                    cursor = null,
                                    priority = DataRequestPriority.Background,
                                )
                        ) {
                            is TasksPageResult.Page ->
                                if (page.tasks.isEmpty()) {
                                    DataResult.Empty(EmptyReason.NoTasks)
                                } else {
                                    DataResult.Content(
                                        TaskSnapshot(
                                            tasks = page.tasks,
                                            summaryCounts = page.tasks.summaryCounts(),
                                        )
                                    )
                                }
                            TasksPageResult.InvalidCursor ->
                                DataResult.Error(ScreenError(code = "tasks_page_invalid_cursor", retryable = false))
                            is TasksPageResult.Error ->
                                if (page.code == "tasks_page_http_403") {
                                    DataResult.NoPermission(PermissionBlocker(code = page.code, traceId = page.traceId))
                                } else {
                                    DataResult.Error(ScreenError(code = page.code, retryable = true, traceId = page.traceId))
                                }
                        }
                    },
                    fetchChannelTasks = { channelId ->
                        syncTasksDataSource.loadChannelTasks(
                            serverId = targetServerId,
                            channelId = channelId,
                            filter = TaskFilter(),
                            priority = DataRequestPriority.Background,
                        )
                    },
                )
            }

            override suspend fun applySavedChanges(
                serverId: String,
                changes: List<RaftSyncSavedMessageChange>,
                savedReset: RaftSyncSavedReset?,
            ) {
                syncHomeSearchSavedStores(serverId).forEach { store ->
                    store.applySavedSyncChanges(serverId, changes, savedReset)
                }
            }

            override suspend fun onSavedFullReset(serverId: String) {
                syncHomeSearchSavedStores(serverId).forEach { store ->
                    store.onSavedFullReset(serverId)
                }
            }
        }

    /**
     * Full-list refetches after a socket RE-connect wait one uniform 0–20 s delay per client
     * ([RaftReconnectRefetchJitter]); first connects, sign-in and a server switch fetch at once.
     */
    private val reconnectRefetchJitter: RaftReconnectRefetchJitter by lazy {
        RaftReconnectRefetchJitter(
            scope = threadSendScope,
            logger = sharedInfoLogger("SlockRealtime", "reconnect_refetch_jitter"),
        )
    }

    /**
     * The user switched to [serverId] by bringing up its own shell window. That window's selection
     * may not change (a reused window already holds [serverId]), so the selection collector below
     * does not see the switch: tell the reconnect jitter directly, so the connect that follows
     * refetches at once ([RaftReconnectRefetchDecision.ImmediateAfterSwitch]).
     */
    internal fun noteServerSwitchedToWindow(serverId: String) {
        noteServerSelected(serverId, reason = "server_switch_window")
    }

    /**
     * The user switched to [serverId]. Its socket's connect normally follows and refetches at once
     * ([RaftReconnectRefetchDecision.ImmediateAfterSwitch]); when none follows (the server kept its own
     * socket connected while another server was in front), the jitter's catch-up reads the agents and
     * Computers again, so every list shows the status the agent's profile reads (Hands 46b6cebe).
     */
    private fun noteServerSelected(serverId: String, reason: String) {
        reconnectRefetchJitter.onServerSelected(serverId, reason = reason) {
            refreshServerLiveStatus(serverId, reason = ServerSwitchCatchUpReason)
        }
    }

    /**
     * `/agents` + the machine list of [serverId] in every store showing it, as a sync-on reconnect
     * does ([PresenceTransportRosterRefetch]): agent presence and machine status are not in the
     * change log. A read this store started repairs a status a missed push left stale.
     */
    private suspend fun refreshServerLiveStatus(
        serverId: String,
        reason: String,
        coalesceFreshWithin: Duration = Duration.ZERO,
    ) {
        coroutineScope {
            launch { refreshMachinesForSync(serverId, reason = reason, coalesceFreshWithin = coalesceFreshWithin) }
            serverMembersStoresShowing(serverId).forEach { store ->
                launch {
                    store.refreshAgents(
                        serverId = ServerId(serverId),
                        reason = reason,
                        coalesceFreshWithin = coalesceFreshWithin,
                    )
                }
            }
        }
    }

    /**
     * Web's 10-minute status reconcile while the app stays in front ([RaftAgentStatusReconcile]):
     * the same `/agents` + machine read, for each server on screen whose socket has connected.
     */
    private val agentStatusReconcile: RaftAgentStatusReconcile by lazy {
        RaftAgentStatusReconcile(
            scope = threadSendScope,
            foreground = RaftStaleReadRecoverySignals.foreground,
            serverIds = {
                selectedServerStores.entries()
                    .mapNotNull { (_, store) ->
                        store.selectedServerId.value?.trim()?.takeIf { it.isNotBlank() && !store.disposed.value }
                    }
                    .distinct()
                    .filter(reconnectRefetchJitter::hasConnected)
                    .filter(build.raft.app.data.realtime.ProcessRaftSocketDowntime::shouldReread)
            },
            reconcile = { serverId ->
                refreshServerLiveStatus(
                    serverId = serverId,
                    reason = AgentStatusReconcileReason,
                    coalesceFreshWithin = RECENT_LIVE_STATUS_REFRESH_COALESCE_WINDOW,
                )
            },
            logger = sharedInfoLogger("SlockRealtime", "agent_status_reconcile"),
        )
    }

    /** The process store and every shell store whose shell selects [serverId]. */
    private fun serverMembersStoresShowing(serverId: String): List<SharedServerMembersStore> {
        val activeScopes = scopesForServer(serverId).toSet()
        return buildList {
            add(serverMembersStore)
            shellServerMembersStores.entries().forEach { (scope, store) ->
                if (scope in activeScopes) add(store)
            }
        }.distinct()
    }

    /**
     * Stores actively showing [serverId] for `machine:status` agent-presence recovery: empty when
     * no non-disposed shell selects [serverId], avoiding background wakes of unselected servers,
     * and skipping the legacy process store when shell stores cover it and it has no loaded roster.
     */
    private fun activeServerMembersStoresForMachineStatus(serverId: String): List<SharedServerMembersStore> {
        val activeScopes = scopesForServer(serverId).toSet()
        if (activeScopes.isEmpty()) return emptyList()
        val shellStores =
            shellServerMembersStores.entries()
                .filter { (scope, _) -> scope in activeScopes }
                .map { it.second }
                .distinct()
        return buildList {
            addAll(shellStores)
            if (shellStores.isEmpty() || serverMembersStore.hasLoadedNonDurableRoster(ServerId(serverId))) {
                add(serverMembersStore)
            }
        }.distinct()
    }

    private val machineStatusAgentRefresher: MachineStatusAgentRefresher by lazy {
        MachineStatusAgentRefresher(
            scope = threadSendScope,
            storesForActiveServer = ::activeServerMembersStoresForMachineStatus,
            jitterMillis = { kotlin.random.Random.nextLong(0L, MachineStatusAgentRefresher.DEFAULT_MAX_JITTER_MILLIS + 1L) },
            logger = sharedInfoLogger("SlockPresence", "machine_status_agents_refresh"),
        )
    }

    private fun loadedOrObservedComputersServerIds(): Set<String> {
        val selectedByScope =
            selectedServerStores.entries()
                .mapNotNull { (scope, selectionStore) ->
                    if (selectionStore.disposed.value) return@mapNotNull null
                    val serverId = selectionStore.selectedServerId.value?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    scope to serverId
                }
                .toMap()
        return shellComputersStores.entries()
            .mapNotNullTo(LinkedHashSet()) { (scope, store) ->
                val serverId = selectedByScope[scope] ?: return@mapNotNullTo null
                serverId.takeIf { store.hasLoadedOrObservedServer(serverId) }
            }
    }

    private val computersLiveRefreshCoordinator: ComputersLiveRefreshCoordinator by lazy {
        ComputersLiveRefreshCoordinator(
            scope = threadSendScope,
            loadedOrObservedServerIds = ::loadedOrObservedComputersServerIds,
            hasLoadedOrObservedServer = { serverId ->
                syncComputersStores(serverId).any { it.hasLoadedOrObservedServer(serverId) }
            },
            hasActiveObservers = { serverId ->
                syncComputersStores(serverId).any { it.hasActiveObservers(serverId) }
            },
            refreshMachines = { serverId, reason, coalesceFreshWithin, notStartedBefore ->
                refreshMachinesForSync(
                    serverId = serverId,
                    reason = reason,
                    coalesceFreshWithin = coalesceFreshWithin,
                    notStartedBefore = notStartedBefore,
                )
            },
            syncChangesPullAllowed = ::syncChangesPullAllowed,
            pullSyncChanges = ::pullSyncChangesSucceeded,
            realtimeJitterMillis = {
                kotlin.random.Random.nextLong(
                    0L,
                    ComputersLiveRefreshCoordinator.DEFAULT_REALTIME_MAX_JITTER_MILLIS + 1L,
                )
            },
            onSilentPullCheckGuestRole = { serverId ->
                val reloaded = refreshServerRoleIfGuest(serverId)
                reloaded != null && !isGuestServerRole(reloaded.serverRoleFor(serverId))
            },
            logger = sharedInfoLogger("SlockComputers", "computers_live_refresh"),
        )
    }

    internal fun onMachineStatusRealtimeEvent(serverId: String) {
        machineStatusAgentRefresher.onMachineStatus(serverId)
    }

    internal fun onAgentListBroadcastRealtimeEvent(serverId: String, reason: String) {
        val normalizedReason = reason.trim().ifBlank { build.raft.app.data.realtime.RealtimeSocketEvents.AgentUpdated }
        machineStatusAgentRefresher.onAgentListBroadcast(serverId, reason = "realtime_$normalizedReason")
    }

    internal fun onMachinesRealtimeEvent(serverId: String, reason: String) {
        computersLiveRefreshCoordinator.onMachinesRealtimeEvent(serverId, reason)
    }

    internal fun onExternalForegroundRefreshStarted(
        serverId: String,
        returnBoundary: kotlin.time.ComparableTimeMark? = null,
    ): Any? =
        computersLiveRefreshCoordinator.onExternalForegroundRefreshStarted(serverId, returnBoundary)

    internal fun onExternalForegroundRefreshCompleted(serverId: String, token: Any?, succeeded: Boolean) {
        computersLiveRefreshCoordinator.onExternalForegroundRefreshCompleted(serverId, token, succeeded)
    }

    internal fun requestComputersSilentPull(serverId: String) {
        computersLiveRefreshCoordinator.requestSilentPull(serverId)
    }

    private val presenceTransportRosterRefetch: PresenceTransportRosterRefetch by lazy {
        PresenceTransportRosterRefetch(
            jitter = reconnectRefetchJitter,
            // A force caller otherwise joins any already-active pre-connect roster flight. Retire
            // that flight/cache once, before every shell joins the new current-transport request.
            invalidate = { owner, reason -> processServerMembersCore.invalidate(owner = owner, reason = reason) },
            storesForServer = ::serverMembersStoresShowing,
            isCurrentOwner = { owner -> replyCacheAuthContext.value?.ownerFor(owner.serverId) == owner },
            refreshMachines = { serverId -> refreshMachinesForSync(serverId, reason = PresenceTransportRosterRefetch.REASON) },
            refreshMachinesWithCoalesce = { serverId, coalesceFreshWithin, notStartedBefore ->
                refreshMachinesForSync(
                    serverId = serverId,
                    reason = PresenceTransportRosterRefetch.REASON,
                    coalesceFreshWithin = coalesceFreshWithin,
                    notStartedBefore = notStartedBefore,
                )
            },
            logger = sharedInfoLogger("SlockPresence", "presence_transport_rebaseline"),
            warnLogger = sharedWarnLogger("SlockPresence", "presence_transport_rebaseline"),
            retryScope = threadSendScope,
        )
    }

    private fun allServerMembersStores(): List<SharedServerMembersStore> =
        buildList {
            add(serverMembersStore)
            shellServerMembersStores.entries().forEach { (_, store) -> add(store) }
        }.distinct()

    /**
     * Data-layer plan step 3, members follow the presence auth binding:
     * - a retired binding (logout, account or environment switch; never a server switch or a token
     *   rotation, which keep the binding) drops every roster held in memory, so none stays readable
     *   by server id under the successor account;
     * - a newly bound account seeds each shell's selected server from the durable roster, so the
     *   cold-start first frames (Home rows, Members, Thread mentions) paint cached members before
     *   the directory refetch.
     */
    private fun installServerMembersBindingFollower() {
        threadSendScope.launch {
            var previous: ProcessPresenceAuthContext? = null
            accountBinding.collect { binding ->
                runDeferredSyncPulls(binding)
                // Typed (architecture review B, site 3): only a sign-out or another account retires
                // the rosters. Unknown (not read yet) and Corrupt (unreadable session) change nothing.
                val context =
                    when (binding) {
                        is RaftAccountBinding.SignedIn -> binding.account
                        RaftAccountBinding.SignedOut -> null
                        RaftAccountBinding.Unknown, is RaftAccountBinding.Corrupt -> return@collect
                    }
                val before = previous
                previous = context
                // Step 4: Home rows staged before this binding existed (cold start) are applied
                // now, for this environment + account only.
                if (context != null) {
                    shellConversationIdentityHubs.entries().forEach { (_, hub) -> hub.applyPendingCandidatesFor(context) }
                }
                val sameBinding =
                    before != null && context != null &&
                        before.environmentId == context.environmentId &&
                        before.accountId == context.accountId &&
                        before.writeGeneration == context.writeGeneration
                if (sameBinding) return@collect
                if (before != null) {
                    // Sign-out, account or environment switch: nothing waiting may run for the old
                    // binding, and the successor's first connects fetch at once.
                    val resetReason = if (context == null) "signed_out" else "binding_changed"
                    reconnectRefetchJitter.reset(reason = resetReason)
                    afterDropCatchUpScheduler.reset(reason = resetReason)
                    machinesSyncRefreshCoalescer.invalidateAll()
                    machineStatusAgentRefresher.cancelAll()
                    computersLiveRefreshCoordinator.cancelAll()
                    syncTransientRetry.cancelAll(reason = if (context == null) "signed_out" else "binding_changed")
                    syncRetryAfter.cancelAll(reason = if (context == null) "signed_out" else "binding_changed")
                    syncRealtimePull.cancelAll(reason = if (context == null) "signed_out" else "binding_changed")
                    allServerMembersStores().forEach { store ->
                        store.retireAccountData(
                            successorEnvironmentId = context?.environmentId,
                            successorAccountId = context?.accountId,
                            successorWriteGeneration = context?.writeGeneration
                        )
                    }
                    shellPeerReadReceiptStores.entries().forEach { (_, store) ->
                        store.dispatch(PeerReadReceiptIntent.BindOwner(null))
                    }
                }
                if (context != null) {
                    val selected =
                        selectedServerStores.entries()
                            .mapNotNull { (scope, store) ->
                                store.selectedServerId.value?.trim()?.takeIf { it.isNotBlank() }?.let { scope to it }
                            }
                    selected.forEach { (scope, serverId) ->
                        listOf(serverMembersStore, serverMembersStore(scope)).distinct().forEach { store ->
                            launch {
                                try {
                                    store.hydrateFromDurable(ServerId(serverId))
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (error: Throwable) {
                                    sharedWarnLogger("SlockServerMembers", "server_members_durable")(
                                        "seed_failed type=${error::class.simpleName ?: "unknown"}"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private var authSessionClearedSubscription: RealtimeSubscription? = null
    private var authSessionClearLogger: ((String) -> Unit)? = null
    private val activeAppShellPagerOwner = AppShellActivePagerOwner()
    private val serverThemeFollower =
        RaftServerThemeFollower(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
            apply = RaftAppAppearanceRuntime::applyServerThemeLook,
        )
    private val processRealtimeAuthorityFlow =
        realtimeAuthorityProvider.authorityFlow(ProcessRealtimeAuthorityScopeKey)

    /**
     * `server:features-changed` and every socket (re)connect refetch that Server's whole flag set
     * after a random 0-10 s ([ServerFeatureFlagChangeRefresher]); a failed refetch keeps the values.
     */
    private val serverFeatureFlagChangeRefresher: ServerFeatureFlagChangeRefresher by lazy {
        ServerFeatureFlagChangeRefresher(
            scope = threadSendScope,
            refetch = { serverId ->
                val environmentId = updateNetworkKmmRecoveryEnvironment()
                val snapshot =
                    serverFeatureFlags.prefetch(
                        serverId = serverId,
                        evaluationContext = environmentId,
                        forceRefresh = true,
                    )
                if (snapshot.resolved && !snapshot.fromClientConfig) {
                    threadSendScope.launch {
                        runCatching {
                            serverFeatureFlags.prefetchTraceSampling(
                                serverId = serverId,
                                evaluationContext = environmentId,
                                forceRefresh = true,
                            )
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            sharedWarnLogger("SlockFeatureFlags", "feature_flags")(
                                "trace_sampling_prefetch_failed server=${serverId.value} " +
                                    "reason=${error::class.simpleName ?: "unknown"}"
                            )
                        }
                    }
                }
            },
            logger = sharedInfoLogger("SlockFeatureFlags", "feature_flags"),
        )
    }

    /** The agents whose detailed `agent:activity` the open screens want, per server socket. */
    val agentActivitySubscriptions: AgentActivitySubscriptions by lazy {
        AgentActivitySubscriptions(
            scope = threadSendScope,
            send = { serverId, subscribe, agentIds ->
                RaftRealtimeEvents(eventBus).postAgentActivitySubscription(serverId, subscribe, agentIds)
            },
        )
    }

    /**
     * Who is working right now on each server (Live agent activity), from the presence facts and
     * members the shell's [serverMembersStore] already has; one per shell, like that store.
     */
    fun liveAgentActivity(scope: RaftShellStoreScope): SharedLiveAgentActivityStore =
        liveAgentActivityStores.getOrPut(scope) {
            val members = serverMembersStore(scope)
            SharedLiveAgentActivityStore(
                scope = threadSendScope,
                workingAgents = { serverId -> members.workingAgentsFlow(build.raft.app.model.ServerId(serverId)) },
                workerBusyAgents = { serverId -> members.workerBusyAgentsFlow(build.raft.app.model.ServerId(serverId)) },
            )
        }

    /**
     * The signed-in person's unread feedback replies summed over every Hands app (slock #14722,
     * #14732): the Settings and Feedback row dot. It holds each app's total from the merged list's
     * first page (`unread_by_source`, read on start / sign-in and every realtime (re)connect), and a
     * push or a ticket read replaces one app's ([RaftFeedbackUnreadStore]).
     */
    internal val feedbackUnread: RaftFeedbackUnreadStore by lazy {
        val logger = sharedInfoLogger("SlockFeedbackUnread")
        val clientKind = build.raft.app.raftFeedbackWebViewClientKind()
        val repository = NetworkSettingsFeedbackTicketsRepository(networkClient, clientKind, logger)
        RaftFeedbackUnreadStore(
            clientKind = clientKind,
            scope = threadSendScope,
            readTotal = repository::unreadTotal,
            logger = logger,
        )
    }

    /**
     * Unread followed task conversations for the Tasks tab/rail dot (`#triage:#757`, web
     * `slock#18014`): reads `GET /api/channels/threads/followed?unreadOnly=1` (no page limit) for
     * the active server, clears immediately on read-receipt prediction or unfollow, and refreshes
     * on realtime task-conversation replies and reconnect/foreground catch-up.
     */
    internal val followedTaskUnreadStore: SharedFollowedTaskUnreadStore by lazy {
        SharedFollowedTaskUnreadStore(
            dataSource = NetworkFollowedTaskUnreadDataSource(networkClient),
            scope = threadSendScope,
            isConversationSeenOpen = { serverId, conversationId ->
                raftConversationReadOnSight.isReading(conversationId) &&
                    homeStores.entries().any { (scope, store) ->
                        val content = store.state.value.content as? SharedHomeContentState.Content
                        content?.snapshot?.server?.id?.value == serverId &&
                            raftHostShowsContent(scope.shellInstanceId)
                    }
            },
            afterDropCatchUpScheduler = afterDropCatchUpScheduler,
        )
    }

    /** Normalized current API environment ID for owner-partitioned Sync Core local writes. */
    internal fun currentLocalWriteEnvironmentId(): String =
        apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')

    private val canonicalMessageV2LocalWriteApplier: CanonicalMessageV2LocalWriteApplier by lazy {
        CanonicalMessageV2LocalWriteApplier(
            generationEngine = canonicalMessageV2GenerationEngine,
            logger = canonicalMessageV2SelfTaggedLogger("CanonicalMessageV2LocalWrite"),
        )
    }

    /**
     * Process-wide Sync Core coordinator for local message writes (`dm:@artin:#188`, `dm:@artin:#189`):
     * fans out optimistic sends, HTTP 200 confirmed sends, cancelled/dismissed sends, edits,
     * retractions, and delete-for-me mutations synchronously to every Activity and Home store
     * matching `(environmentId, serverId, principalId)`, and folds confirmed writes asynchronously
     * into durable `CanonicalMessageV2` storage.
     */
    internal val localMessageWriteCoordinator: SyncCoreLocalMessageWriteCoordinator by lazy {
        SyncCoreLocalMessageWriteCoordinator(
            onWrite = { write ->
                if (currentLocalWriteEnvironmentId() == write.owner.environmentId) {
                    homeActivityStores.entries().forEach { (_, store) ->
                        store.applyLocalMessageWrite(write)
                    }
                    homeStores.entries().forEach { (_, store) ->
                        store.applyLocalMessageWrite(write)
                    }
                    threadSendScope.launch {
                        canonicalMessageV2LocalWriteApplier.apply(
                            write = write,
                            unifiedMessageStoreEnabled = true,
                        )
                    }
                }
            },
        )
    }

    /**
     * Process-wide Sync Core coordinator for local ViewerState writes (`dm:@artin:#191`):
     * unifies read predictions, read acknowledgements (single & conversation-read-all), read
     * failures, mark-unread, mark-done, and thread follow/unfollow across Home, Activity, Tasks,
     * `SharedFollowedTaskUnreadStore`, `ReadStateV1`, and OS notification dismissal under a strict
     * `(environmentId, serverId, principalId)` owner partition.
     */
    internal val viewerStateWriteCoordinator: SyncCoreViewerStateWriteCoordinator by lazy {
        SyncCoreViewerStateWriteCoordinator(
            onWrite = ::handleLocalViewerStateWrite,
        )
    }

    private fun handleLocalViewerStateWrite(write: SyncCoreViewerStateWrite) {
        if (currentLocalWriteEnvironmentId() != write.owner.environmentId) return
        when (write) {
            is SyncCoreViewerStateWrite.ReadPredicted -> {
                RaftConversationReadHost.conversationRead(write.owner.serverId, write.channelId.value)
                val resolvedTaskId = write.taskId ?: resolveTaskIdForConversation(write.owner.serverId, write.channelId)
                followedTaskUnreadStore.markConversationRead(write.owner.serverId, write.channelId, resolvedTaskId)
                threadSendScope.launch {
                    tasksDataStore.markTaskConversationRead(write.owner.serverId, write.channelId, resolvedTaskId)
                }
                homeStores.entries().forEach { (shellScope, store) ->
                    runOnStoreScope(homeStoreScopes.get(shellScope)) {
                        store.dispatch(SharedHomeIntent.ApplyReadReceiptPrediction(write.prediction))
                    }
                }
                homeActivityStores.entries().forEach { (shellScope, store) ->
                    runOnStoreScope(homeActivityStoreScopes.get(shellScope)) {
                        store.dispatch(SharedActivityIntent.ApplyReadReceiptPrediction(write.prediction))
                    }
                }
            }

            is SyncCoreViewerStateWrite.ReadAcknowledged -> {
                val readOwner = readReceiptOwner(write.owner.serverId, write.owner.principalId)
                if (write.readStateVersion != null && write.maxReadSeq != null) {
                    threadSendScope.launch {
                        processReadStateV1Canary.applyMutationAck(
                            owner = readOwner.toReadStateV1ProductionOwner(),
                            channelId = write.channelId.value,
                            readStateVersion = write.readStateVersion,
                            maxReadSeq = write.maxReadSeq,
                        )
                    }
                }
                if (write.succeeded) {
                    RaftConversationReadHost.conversationRead(write.owner.serverId, write.channelId.value)
                    val resolvedTaskId = write.taskId ?: resolveTaskIdForConversation(write.owner.serverId, write.channelId)
                    followedTaskUnreadStore.markConversationRead(write.owner.serverId, write.channelId, resolvedTaskId)
                    threadSendScope.launch {
                        tasksDataStore.markTaskConversationRead(write.owner.serverId, write.channelId, resolvedTaskId)
                    }
                }
                if (write.invalidateReason.isNotBlank()) {
                    activityUnreadSummaryStore.invalidate(
                        readOwner.toProcessActivityUnreadOwner(),
                        reason = write.invalidateReason,
                    )
                }
                val request = write.request
                val readStateEvent = write.readStateEvent
                homeActivityStores.entries().forEach { (shellScope, store) ->
                    runOnStoreScope(homeActivityStoreScopes.get(shellScope)) {
                        when {
                            request != null ->
                                store.dispatch(
                                    SharedActivityIntent.ApplyReadReceiptResult(
                                        request = request,
                                        succeeded = write.succeeded,
                                        maxReadSeq = write.maxReadSeq,
                                        readSeq = write.readSeq,
                                        readStateVersion = write.readStateVersion,
                                    )
                                )
                            readStateEvent != null ->
                                store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(readStateEvent))
                        }
                    }
                }
            }

            is SyncCoreViewerStateWrite.ReadFailed -> {
                val readOwner = readReceiptOwner(write.owner.serverId, write.owner.principalId)
                activityUnreadSummaryStore.invalidate(
                    readOwner.toProcessActivityUnreadOwner(),
                    reason = "read_failure:${write.request.revision}",
                )
                homeStores.entries().forEach { (shellScope, store) ->
                    runOnStoreScope(homeStoreScopes.get(shellScope)) {
                        store.dispatch(SharedHomeIntent.ApplyReadReceiptFailure(write.request))
                    }
                }
                homeActivityStores.entries().forEach { (shellScope, store) ->
                    runOnStoreScope(homeActivityStoreScopes.get(shellScope)) {
                        store.dispatch(SharedActivityIntent.ApplyReadReceiptFailure(write.request))
                    }
                }
            }

            is SyncCoreViewerStateWrite.MarkedUnread -> {
                val readOwner = readReceiptOwner(write.owner.serverId, write.owner.principalId)
                activityUnreadSummaryStore.invalidate(
                    readOwner.toProcessActivityUnreadOwner(),
                    reason = "local_mark_unread:${write.source.name.lowercase()}",
                )
                if (write.source != SyncCoreViewerWriteSource.Home) {
                    homeStores.entries().forEach { (shellScope, store) ->
                        runOnStoreScope(homeStoreScopes.get(shellScope)) {
                            store.applyLocalViewerStateWrite(write)
                        }
                    }
                }
                if (write.source != SyncCoreViewerWriteSource.Activity) {
                    homeActivityStores.entries().forEach { (shellScope, store) ->
                        runOnStoreScope(homeActivityStoreScopes.get(shellScope)) {
                            store.applyLocalViewerStateWrite(write)
                        }
                    }
                }
            }

            is SyncCoreViewerStateWrite.MarkedDone -> {
                RaftConversationReadHost.conversationRead(write.owner.serverId, write.channelId.value)
                val resolvedTaskId = write.taskId ?: resolveTaskIdForConversation(write.owner.serverId, write.channelId)
                followedTaskUnreadStore.markConversationRead(write.owner.serverId, write.channelId, resolvedTaskId)
                threadSendScope.launch {
                    tasksDataStore.markTaskConversationRead(write.owner.serverId, write.channelId, resolvedTaskId)
                }
                homeStores.entries().forEach { (shellScope, store) ->
                    runOnStoreScope(homeStoreScopes.get(shellScope)) {
                        store.applyLocalViewerStateWrite(write)
                    }
                }
            }

            is SyncCoreViewerStateWrite.ThreadFollowChanged -> {
                if (!write.following) {
                    val resolvedTaskId = write.taskId ?: resolveTaskIdForConversation(write.owner.serverId, write.channelId)
                    followedTaskUnreadStore.markConversationUnfollowed(write.owner.serverId, write.channelId, resolvedTaskId)
                    threadSendScope.launch {
                        tasksDataStore.markTaskConversationRead(write.owner.serverId, write.channelId, resolvedTaskId)
                    }
                } else if (write.parentChannelId != null || write.taskId == null) {
                    homeStores.entries().forEach { (shellScope, store) ->
                        runOnStoreScope(homeStoreScopes.get(shellScope)) {
                            store.applyLocalViewerStateWrite(write)
                        }
                    }
                }
            }
        }
    }

    /**
     * Publishes an HTTP 200 confirmed [ThreadMessagesPage] (such as a task first-send outside
     * `ThreadRoutePendingSender`) through [localMessageWriteCoordinator] (`dm:@artin:#189`).
     */
    internal fun publishConfirmedSentPageToSyncCore(
        serverId: String,
        streamChannelId: ChannelId,
        sentPage: ThreadMessagesPage,
        localMessageId: String? = null,
        randomId: String? = null,
        parentChannelId: ChannelId? = null,
        parentMessageId: MessageId? = null,
    ) {
        val wireSent = sentPage.messages.lastOrNull() ?: return
        val session = authStore.readInMemorySessionSnapshot()?.session ?: return
        val owner =
            build.raft.app.network.sync.SyncCoreLocalWriteOwner.orNull(
                environmentId = currentLocalWriteEnvironmentId(),
                serverId = serverId,
                principalId = session.user.id,
            ) ?: return
        val confirmedStreamId =
            wireSent.threadId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                ?: wireSent.channelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                ?: streamChannelId
        val confirmedAuthorName =
            wireSent.senderName?.takeIf { it.isNotBlank() }
                ?: session.user.displayName?.takeIf { it.isNotBlank() }
                ?: session.user.name?.takeIf { it.isNotBlank() }
                ?: "Member"
        val confirmedAuthor =
            MemberProfile(
                id = MemberId(wireSent.senderId.ifBlank { owner.principalId }),
                displayName = confirmedAuthorName,
                handle = session.user.name?.takeIf { it.isNotBlank() } ?: confirmedAuthorName,
                kind = MemberKind.Human,
                avatar = build.raft.app.model.AvatarReference.fromWireValue(session.user.avatarUrl),
            )
        val confirmedMessage =
            build.raft.app.model.Message(
                id = MessageId(wireSent.id),
                threadId = build.raft.app.model.ThreadId(confirmedStreamId.value),
                channelId = confirmedStreamId,
                threadChannelId = wireSent.threadId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
                seq = wireSent.seq,
                author = confirmedAuthor,
                timestampLabel = wireSent.createdAt.orEmpty(),
                body = wireSent.content,
                attachments = wireSent.attachments.map { it.toDomainAttachment() },
                senderMembershipStatus = wireSent.senderMembershipStatus,
                parentMessageId = parentMessageId,
                delegatedBy = wireSent.delegatedBy.toMessageDelegatedBy(),
                mentions = wireSent.mentions.toMessageMentions(),
            )
        localMessageWriteCoordinator.publish(
            build.raft.app.network.sync.SyncCoreLocalMessageWrite.SendConfirmed(
                owner = owner,
                streamChannelId = confirmedStreamId,
                localMessageId = localMessageId,
                randomId = randomId ?: wireSent.randomId,
                message = confirmedMessage,
                parentChannelId = parentChannelId,
                parentMessageId = parentMessageId,
                hasUnmodeledActionMetadata = wireSent.hasUnmodeledLocalSendMetadata(),
            )
        )
    }

    /**
     * Authoritative cross-server versioned badge reconciler (`#proj-notification:#9` Step 1, PR 2).
     * Fetches account-scoped `GET /api/me/badge` on cold launch, warm foreground return, realtime
     * reconnect, and `T = 30 s` hold expiry, applies realtime `notification:badge` snapshots under
     * the verified account grant, respects `Retry-After` rate-limit backoff, and falls back to the
     * legacy Activity badge path on older servers (`404`/`405`/`501`).
     */
    internal val versionedBadgeSync: RaftVersionedBadgeSyncController by lazy {
        RaftVersionedBadgeSyncController(
            api = NetworkRaftVersionedBadgeApi(networkClient),
            target = ProcessRaftVersionedBadgeTarget,
            scope = threadSendScope,
            foreground = RaftStaleReadRecoverySignals.foreground,
            nowEpochMillis = { ProcessRaftDatetimeFoundationOwner.nowEpochMillis() },
            onReconcileSettled = ::onVersionedBadgeReconcileSettled,
            logger = sharedInfoLogger("SlockVersionedBadge"),
        )
    }

    /**
     * Missed `appearance:updated` notices are not replayed: every socket (re)connect and every
     * return to the foreground reads the server's appearance again ([ServerAppearanceCatchUp]).
     */
    private val serverAppearanceCatchUp: ServerAppearanceCatchUp by lazy {
        val repository = NetworkServerAppearanceRepository(networkClient, authStore)
        ServerAppearanceCatchUp(
            scope = threadSendScope,
            load = { serverId -> repository.load(serverId) },
            logger = sharedInfoLogger("SlockServerTheme", "server_appearance_catch_up"),
        )
    }

    /**
     * The wide rail's tab order saved on the account (slock #10279): seeded by the session's
     * `GET auth/me`, read again on a return to the foreground while the rail shows, saved by a drop.
     */
    val railTabOrderStore: SharedRailTabOrderStore by lazy {
        SharedRailTabOrderStore(
            dataSource = NetworkRailTabOrderDataSource(networkClient),
            scope = RaftStoreThreading.newScope(),
            logger = sharedInfoLogger("SlockRailTabOrder", "rail_tab_order"),
        )
    }

    /**
     * Per-server rail places (`GET/PATCH /servers/:id/sidebar-order` + `rail_places:updated`,
     * botiverse/slock #16682 + #16684 + #16715): built-ins and installed App places after fixed
     * Chat & Activity.
     */
    val railPlacesStore: SharedRailPlacesStore by lazy {
        SharedRailPlacesStore(
            dataSource = NetworkRailPlacesDataSource(networkClient),
            scope = RaftStoreThreading.newScope(),
            logger = sharedInfoLogger("SlockRailPlaces", "rail_places"),
        )
    }

    /**
     * Per-server phone & native tablet/foldable navigation places
     * (`GET/PATCH /servers/:id/sidebar-order` + `mobile_places:updated`, botiverse/slock #16964,
     * `#proj-mobile:#329`): always enabled on Android & iOS and never enabled on Desktop Compose.
     */
    val mobileRailPlacesStore: SharedMobileRailPlacesStore by lazy {
        SharedMobileRailPlacesStore(
            dataSource = NetworkMobilePlacesDataSource(networkClient),
            scope = RaftStoreThreading.newScope(),
            logger = sharedInfoLogger("SlockMobilePlaces", "mobile_places"),
            isServerEnabled = { !build.raft.app.raftPlatformIsDesktop() },
        )
    }

    /**
     * Whether the assistant's otter shows over every page: an account setting (`auth/me`
     * `assistantOtterVisible`), read once per account by the otter or the owner's section.
     */
    val assistantOtterPrefsStore: SharedAssistantOtterPrefsStore by lazy {
        SharedAssistantOtterPrefsStore(
            dataSource = NetworkAssistantOtterPrefsDataSource(networkClient),
            scope = threadSendScope,
            logger = sharedInfoLogger("SlockAssistantOtterPrefs"),
        )
    }

    /**
     * Post-onboarding "How did you hear about Raft?" prompt (`referral_source_prompt_v0`, Parity #21a):
     * reads `/api/auth/me` lazily only when the server flag is ON, and keeps session-only dismissals
     * strictly in process memory.
     */
    val referralSourcePromptStore: SharedReferralSourcePromptStore by lazy {
        SharedReferralSourcePromptStore(
            dataSource = NetworkReferralSourcePromptDataSource(networkClient),
            scope = threadSendScope,
            logger = sharedInfoLogger("SlockReferralSourcePrompt"),
        ).also { store ->
            threadSendScope.launch {
                authStore.authSessionEvents.collect { event ->
                    if (event is AuthSessionEvent.Cleared) {
                        store.resetOnSignOut()
                    }
                }
            }
        }
    }

    private val agentVoiceCallRealtimeLock = SynchronizedObject()
    private val agentVoiceCallRealtimeListeners =
        mutableListOf<(serverId: String, event: build.raft.app.model.AgentCodexRealtimeEventReceived) -> Unit>()

    internal fun dispatchAgentCodexRealtimeEvent(
        serverId: String,
        event: build.raft.app.model.AgentCodexRealtimeEventReceived,
    ) {
        val snapshot = synchronized(agentVoiceCallRealtimeLock) { agentVoiceCallRealtimeListeners.toList() }
        snapshot.forEach { listener -> listener(serverId, event) }
    }

    /**
     * The app's one agent voice call (Codex Realtime, `codex_realtime_voice_v0`, #wg-mobile-sync:#480), kept
     * across shell tabs, pushed pages and server switches until hung up or closed; signing out ends it. Each
     * call takes its `agent:codex_realtime:event` frames from the process-wide realtime owner
     * ([agentVoiceCallEventSource]), deduplicated across sockets when multi-session is active. Its ICE (TURN)
     * servers are asked for right before each call (`…/codex-realtime/ice-servers`, #proj-mobile:#611); no
     * answer or a 404 means direct.
     */
    val agentVoiceCallStore: SharedAgentVoiceCallStore by lazy {
        val log = sharedInfoLogger("RaftAgentVoiceCall")
        SharedAgentVoiceCallStore(
            api = RaftAgentCodexRealtimeNetworkApi(networkClient),
            scope = threadSendScope,
            iceServerProvider = RaftCodexRealtimeIceServerNetworkProvider(networkClient, log),
            onEnded = ::emitAgentVoiceCallEnded,
            log = log,
        ).also { store ->
            threadSendScope.launch {
                authStore.authSessionEvents.collect { event ->
                    if (event is AuthSessionEvent.Cleared) {
                        store.resetOnSignOut()
                    }
                }
            }
        }
    }

    /**
     * Process-wide `agent:codex_realtime:event` source for one call on [callServerId]: receives frames
     * regardless of which server is currently selected in the shell (e.g. Activity cross-server dials or
     * mid-call server switches), while deduplicating multi-session fan-out to one connected socket.
     */
    fun agentVoiceCallEventSource(callServerId: String): AgentVoiceCallEventSource =
        AgentVoiceCallEventSource { sink ->
            val selector =
                AgentVoiceCallDeliverySocketSelector(
                    callServerId = callServerId,
                    isServerConnected = build.raft.app.data.realtime.ProcessRaftSocketDowntime::isConnected,
                )
            val listener: (String, build.raft.app.model.AgentCodexRealtimeEventReceived) -> Unit = { serverId, event ->
                if (selector.shouldAccept(serverId)) {
                    sink(event)
                }
            }
            synchronized(agentVoiceCallRealtimeLock) {
                agentVoiceCallRealtimeListeners += listener
            }
            ({
                synchronized(agentVoiceCallRealtimeLock) {
                    agentVoiceCallRealtimeListeners -= listener
                }
            })
        }

    /**
     * The account's personal dictation dictionary (#wg-live:#47, slock #17788): Settings › Voice
     * dictation and the composer's local learning. Account-level, so one per process.
     */
    val voiceDictationDictionaryStore: SharedVoiceDictationDictionaryStore by lazy {
        SharedVoiceDictationDictionaryStore(
            api = VoiceDictationDictionaryNetworkApi(networkClient),
            candidates = VoiceDictationDictionaryCandidateStore(sharedPreferenceStore),
            currentUserId = { authStore.readSession()?.user?.id },
            scope = threadSendScope,
            logger = sharedInfoLogger("RaftVoiceDictionary"),
            noticeSeen = VoiceDictationDictionaryNoticeSeenStore(sharedPreferenceStore),
        ).also { store ->
            threadSendScope.launch {
                authStore.authSessionEvents.collect { event ->
                    when (event) {
                        is AuthSessionEvent.Cleared -> store.onSignedOut()
                        is AuthSessionEvent.Authenticated -> store.onAuthenticated(authStore.readSession()?.user?.id)
                        else -> Unit
                    }
                }
            }
        }
    }

    /** The current API environment's id: the feature-flag evaluation context. */
    private fun updateNetworkKmmRecoveryEnvironment(): String {
        val environment = apiEnvironmentStore.current()
        return raftNetworkKmmRecoveryEnvironmentId(
            environmentKey = environment.key,
            apiBaseUrl = environment.apiBaseUrl
        )
    }

    /**
     * Canonical projection gateway injected into [RealtimeEventMapper]. It decodes each message frame ONCE,
     * runs the shadow-compare over that decode and emits divergence diagnostics without touching the store,
     * then returns the decoded carry for the shadow fold+persist lane. A provider-level singleton so all
     * mapper instances share one gateway.
     */
    /**
     * Fleet report of the shadow compare (#raft-architecture:#79): `slock.web.message_merge_shadow`, the
     * web's event, under the selected server. Its summary goes out when the app goes to the background.
     */
    private val messageShadowTelemetry: SyncCoreMessageShadowTelemetry =
        SyncCoreMessageShadowTelemetry(
            currentServerId = { authStore.readCommittedSessionSnapshot()?.currentServerId },
            emit = { serverId, name, attrs -> RaftClientTraceEvents.sender.emit(serverId, name, attrs) },
            nowMillis = { ProcessRaftDatetimeFoundationOwner.nowEpochMillis() },
        )

    val messageShadowObserver: MessageShadowObserver =
        SyncCoreMessageShadowObserver(
            diagnosticsLogger = sharedInfoLogger("SyncCoreShadow", "sync_core_shadow"),
            telemetry = messageShadowTelemetry,
        )

    /**
     * One ingest for every owner (message storage Phase 3a): its ordered worker and duplicate-delivery memory span
     * the process and shell entries. Declared before `init`, which installs the gateway that reads it.
     */
    private val canonicalMessageV2ResumeIngest: CanonicalMessageV2ResumeIngest by lazy {
        CanonicalMessageV2ResumeIngest(
            tracker = canonicalMessageV2Canary,
            generationEngine = canonicalMessageV2GenerationEngine,
            // Lines already start with `canonical_v2_resume`.
            logger = canonicalMessageV2SelfTaggedLogger("CanonicalMessageV2Resume"),
            dispatcher = RaftMessageDbDispatcher,
        )
    }

    private val canonicalMessageV2RealtimeIngest: CanonicalMessageV2RealtimeIngest by lazy {
        CanonicalMessageV2RealtimeIngest(
            tracker = canonicalMessageV2Canary,
            generationEngine = canonicalMessageV2GenerationEngine,
            // Lines already start with `canonical_v2_realtime`.
            logger = canonicalMessageV2SelfTaggedLogger("CanonicalMessageV2Realtime"),
            onConversationPoisoned = { partition, conversationId, cause ->
                threadPayloadStore.markConversationStale(
                    serverId = partition.serverId,
                    threadId = conversationId,
                    ownerScopeId =
                        sharedThreadTimelineOwnerScopeId(partition.environmentId, partition.principalId, partition.serverId),
                    cause = "realtime_poisoned:$cause",
                )
            },
        )
    }

    /**
     * 1.30 web-aligned Activity in-place + per-row position path (#proj-mobile:#163, Tenny cb559277):
     * default ON via `mobile_activity_inplace_v1`, which is the sole 1.30 off-switch.
     */
    private fun inboxInPlaceEnabled(serverId: String): Boolean =
        serverFeatureFlags.isActivityInPlaceEnabled(ServerId(serverId))

    /** Per-row position rule (#triage:#244 / #proj-mobile:#163); ships default-on together with [inboxInPlaceEnabled] in 1.30. */
    private fun inboxRowPositionEnabled(serverId: String): Boolean =
        serverFeatureFlags.isActivityInPlaceEnabled(ServerId(serverId))

    /** Incremental sync, which always carries Activity rows (inbox_row), allowed for [serverId]. */
    private fun syncInboxRowsEnabled(serverId: String): Boolean = syncChangesPullAllowed(serverId)

    /** `task_waiting_on_you_v0` enabled for [serverId] (botiverse/slock #16759 / #17085). */
    private fun taskWaitingOnYouEnabled(serverId: String): Boolean =
        serverFeatureFlags.isTaskWaitingOnYouEnabled(ServerId(serverId))

    /**
     * Effective `activity_reply_line_v0` (#wg-mobile-sync:#556) for [serverId], combining the
     * server flag with any entitled process-local Diagnostics override.
     */
    private fun activityReplyLineEnabled(serverId: String): Boolean =
        resolveEffectiveActivityReplyLineFlag(
            serverFeatureFlags = serverFeatureFlags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            serverId = serverId,
        )

    /** Local Home + ThreadPayload metadata for unlisted `thread:updated` frames (#proj-mobile:#163). */
    private fun knownThreadContextForActivity(
        scope: RaftShellStoreScope,
        serverId: String,
        threadChannelId: String,
        parentMessageId: String,
        parentChannelId: String?,
    ): ActivityUnlistedThreadContext {
        val homeSnapshot =
            (homeStores.get(scope)?.state?.value?.content as? SharedHomeContentState.Content)
                ?.snapshot
                ?.takeIf { it.server.id.value == serverId }
        val parentRow =
            if (homeSnapshot != null && !parentChannelId.isNullOrBlank()) {
                homeSnapshot.channels.firstOrNull { it.channelId.value == parentChannelId }
                    ?: homeSnapshot.directMessages.firstOrNull { it.channelId.value == parentChannelId }
            } else {
                null
            }
        val parentChannel =
            parentRow?.let { row ->
                val type =
                    row.channelType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                        ?: if (row.kind == ConversationKind.DirectMessage) "dm" else "channel"
                ActivityKnownParentChannel(
                    id = row.channelId?.value ?: row.threadId.value,
                    name = row.name,
                    type = type,
                    archived = row.archived,
                )
            }
        val cachedParent =
            if (!parentChannelId.isNullOrBlank()) {
                threadPayloadStore.cachedParentMessageForActivity(serverId, parentChannelId, parentMessageId)
            } else {
                null
            }
        val homeStore = homeStores.get(scope)
        val homeFollow =
            homeStore?.knownThreadFollow(
                serverId = ServerId(serverId),
                parentMessageId = parentMessageId,
                threadChannelId = threadChannelId,
            ) ?: ActivityKnownThreadFollow.Unknown
        val followedByPayload = cachedParent?.second == true
        val follow =
            when {
                homeFollow != ActivityKnownThreadFollow.Unknown -> homeFollow
                followedByPayload -> ActivityKnownThreadFollow.Followed
                else -> ActivityKnownThreadFollow.Unknown
            }
        return ActivityUnlistedThreadContext(
            follow = follow,
            parentChannel = parentChannel,
            parentMessage = cachedParent?.first,
        )
    }

    init {
        threadSendScope.launch {
            RaftProcessForegroundGate.foreground.collect { foreground ->
                if (!foreground) messageShadowTelemetry.flushSummary()
            }
        }
        // Minimum supported build: back in the foreground, read the gate flag again.
        RaftMinBuildGate.flagRefetch = { serverId -> serverFeatureFlagChangeRefresher.onForeground(serverId) }
        // Inbox refresh step 4, rule 6: with the flag on, a server whose Activity All list is loaded
        // takes its badge from that list instead of the summary read.
        // `inbox_row_position_v1`: while that list is shown it is the badge's only writer (no summary
        // read for any reason; the shown list reads itself on the return and on a refresh).
        activityUnreadSummaryStore.deriveBadgeFromList(
            derives = { owner ->
                inboxInPlaceEnabled(owner.serverId) &&
                    homeActivityStores.entries().any { (_, store) -> store.state.value.derivesBadgeFor(owner) }
            },
            owns = { owner ->
                inboxInPlaceEnabled(owner.serverId) &&
                    inboxRowPositionEnabled(owner.serverId) &&
                    activityListOwnsBadge(
                        owner = owner,
                        stores = homeActivityStores.entries(),
                        liveScopes = liveActivityRealtimeScopes(owner.serverId)
                    )
            }
        )
        // Message storage Phase 0a: the V1 shadow writers are gone and nothing ever read their rows, so drop
        // every surviving `sync-core.messages.v1` row once per start (idempotent; V2 and read-state untouched).
        threadSendScope.launch {
            runCatchingPreservingCancellation { purgeSyncCoreMessagesV1Rows(sqlDatabase) }
                .onFailure { throwable ->
                    sharedErrorLogger("SyncCoreV1Purge", "sync_core_v1_purge")(
                        "sync_core_v1_purge_failed error=${throwable::class.simpleName ?: "unknown"}",
                    )
                }
        }
        val processAuthTerminalGate = AuthSessionTerminalRouteGate()
        val processAuthTerminalSource =
            requireNotNull(authStore.authSessionTerminalSourceOrNull()) {
                "Production auth store must expose terminal revision authority"
            }
        suspend fun commitProcessAuthTerminalCleanup(expectedGeneration: Long) {
            val selectionReceipts = selectedServerStores.captureActiveServerSelectionReceipts()
            val committed =
                processAuthTerminalSource.runIfAuthSessionTerminalRevision(expectedGeneration) {
                    // Sign-out keeps the account's stored data (keyed by account; owner decision
                    // 2026-10-27) and resets every in-memory copy: see AccountLocalData.
                    // Fence deferred persist writes first so no in-flight write lands after sign-out.
                    (activityPersistSlice as? RaftScrollDeferredPersistControl)?.discardPending()
                    (homeIdentityPersistSlice as? RaftScrollDeferredPersistControl)?.discardPending()
                    (homeRowHintPersistSlice as? RaftScrollDeferredPersistControl)?.discardPending()
                    accountLocalData.onSignOut()
                    preservedOutboxReLoginCoordinator.clearPrompt()
                    // The signed-out account's attachment uploads and pending Download Center taps stop with it.
                    composerDraftUploads.cancelAll()
                    build.raft.app.RaftDownloadCenterLaunchInbox.Process.clear()
                    // Pending-send rows are retired by the identity-bound
                    // processPresenceBindingTransition hook.  This terminal
                    // route deliberately has no captured environment/principal
                    // authority, so it must not perform a database-wide sweep:
                    // a late terminal event could otherwise erase another
                    // account, environment, or successor generation.
                }
            if (committed) {
                // task #329: memoized per-member read flows are owner-bound recipes;
                // drop them on auth-terminal cleanup so a successor generation never
                // inherits cross-account member read edges.
                serverMembersStore.clearScopedReadCaches()
                shellServerMembersStores.entries().forEach { (_, store) ->
                    store.clearScopedReadCaches()
                }
                shellConversationIdentityHubs.entries().forEach { (_, hub) -> hub.clear() }
                channelAuthorityStore.clear()
                channelEntityStore.clear()
                toAnswerStore.clear()
                activityPinsStore.clear()
                shellPeerReadReceiptStores.entries().forEach { (_, store) ->
                    store.dispatch(PeerReadReceiptIntent.BindOwner(null))
                }
                clearActiveServerSelectionsIfUnchanged(selectionReceipts)
                val retiredBinding = lastRetiredAuthBindingRef.value
                runCatchingPreservingCancellation {
                    accountLocalData.fencePartitionsOnSignOut(
                        environmentId = retiredBinding?.environmentId,
                        accountId = retiredBinding?.accountId,
                    )
                }
                runCatchingPreservingCancellation { build.raft.app.raftClearWebViewAuthStorage() }
            }
        }
        updateNetworkKmmRecoveryEnvironment()
        installServerMembersBindingFollower()
        // Incremental sync: a foreground return (app lifecycle, not page visibility) pulls the
        // selected server's changes once (flag off: the shell's lifecycle path only, unchanged).
        foregroundReconciler.followAppLifecycle(
            appForeground = RaftStaleReadRecoverySignals.foreground,
            coversServer = ::syncChangesPullAllowed,
        )
        // Agent status pushes are best effort: read agents and Computers again every 10 minutes
        // while the app stays in front, as the web does (Hands c76f162d, 46b6cebe).
        agentStatusReconcile.start()
        // Computers single-source freshness (foreground, network-restored, active-observer reconnect):
        // shares machinesSyncRefreshCoalescer with foregroundReconciler so one return reads /machines once.
        computersLiveRefreshCoordinator.startFreshness(RaftFreshnessSignal.events)
        // Channel members freshness for actively observed slices (#wg-mobile-feedback:#274 Phase 1).
        serverMembersStore.startChannelMembersFreshness(threadSendScope)
        // A theme changed on another device while backgrounded: read the selected server's again.
        serverAppearanceCatchUp.followAppLifecycle(RaftStaleReadRecoverySignals.foreground) {
            authStore.readSession()?.currentServerId
        }
        // Another device may have reordered the rail's tabs while backgrounded: read them again.
        railTabOrderStore.followAppLifecycle(RaftStaleReadRecoverySignals.foreground)
        railPlacesStore.followAppLifecycle(RaftStaleReadRecoverySignals.foreground)
        mobileRailPlacesStore.followAppLifecycle(RaftStaleReadRecoverySignals.foreground)
        // App start: read this environment's client config (and again on each environment change).
        clientConfigStore.start()
        // While the global 503 primary_unavailable notice shows, run ONE lightweight signed-in probe
        // (GET /servers, once per attempt, paused in background and immediate on foreground resume).
        build.raft.app.shell.RaftServiceNoticeOverlayHost.bind(serviceNoticeStore)
        serviceNoticeStore.installProbe {
            val session = authStore.readSession()
            if (session == null || session.accessToken.isBlank()) {
                return@installProbe ServiceProbeResult.NoAnswer
            }
            val sharedClient = networkClient as? SharedRaftNetworkClient
                ?: return@installProbe ServiceProbeResult.NoAnswer
            val response =
                runCatchingPreservingCancellation { sharedClient.probePrimaryServers() }
                    .getOrElse { return@installProbe ServiceProbeResult.NoAnswer }
            when {
                response.code == 0 -> ServiceProbeResult.NoAnswer
                response.code == 503 ->
                    ServiceProbeResult.Unavailable(parseRetryAfterMillis(response.responseHeaders))
                else -> ServiceProbeResult.Answered
            }
        }
        // The feedback unread dot: read for whoever is signed in (now and after each sign-in); none signed out.
        feedbackUnread.follow(
            raftStoredSessionFlow(authStore.authSessionEvents) { authStore.readSession() }.map { it?.user?.id }
        )
        // Drop the Tasks tab unread dot on sign-out, account switch, or environment change (#triage:#757).
        threadSendScope.launch {
            var seenInitial = false
            var previousUserId: String? = null
            var previousEnvKey: String? = null
            combine(
                raftStoredSessionFlow(authStore.authSessionEvents) { authStore.readSession() }.map { it?.user?.id },
                apiEnvironmentStore.state.map { it.apiBaseUrl.trim().trimEnd('/') },
            ) { userId, envKey -> userId to envKey }
                .distinctUntilChanged()
                .collect { (userId, envKey) ->
                    if (seenInitial || userId == null) {
                        followedTaskUnreadStore.clear()
                    }
                    // Clear canonical channel entities on sign-out, account switch, or environment
                    // change, never on fresh sign-in (`null -> userId` within the same environment),
                    // which would race and drop the newly signed-in user's first `GET /channels`.
                    val shouldClearChannelEntities =
                        userId == null ||
                            (previousUserId != null && previousUserId != userId) ||
                            (previousEnvKey != null && previousEnvKey != envKey)
                    if (shouldClearChannelEntities) {
                        channelEntityStore.clear()
                    }
                    previousUserId = userId
                    previousEnvKey = envKey
                    seenInitial = true
                }
        }
        // #proj-mobile:#604: the background prefetch queue is dropped (in flight cancelled) on sign-out,
        // account or environment switch, auth generation change and server switch, at once rather than
        // on the next viewport submit.
        threadSendScope.launch {
            syncCorePrefetchClearSignals(
                binding =
                    replyCacheAuthContext.map { context ->
                        context?.let { Triple(it.environmentId, it.accountId, it.authorityGeneration) }
                    },
                serverId =
                    raftStoredSessionFlow(authStore.authSessionEvents) { authStore.readSession() }
                        .map { it?.currentServerId },
            ).collect { syncCorePrefetchQueue.clear() }
        }
        // Versioned badge SSOT (`#proj-notification:#9` Step 1, PR 2): reconcile `GET /api/me/badge`
        // on sign-in / cold launch, warm foreground return, reconnect, and `T = 30 s` hold expiry.
        versionedBadgeSync.followSession(
            combine(
                raftStoredSessionFlow(authStore.authSessionEvents) { authStore.readSession() }.map { it?.user?.id },
                apiEnvironmentStore.state.map { it.apiBaseUrl.trim().trimEnd('/') },
            ) { userId, envKey -> userId to envKey }
        )
        versionedBadgeSync.followAppLifecycle()
        versionedBadgeSync.followHoldExpiry()
        // Attach canonical/reaction shadow mutation to the dedicated process
        // owner. Shell owners are projection-only and never repeat this work.
        realtimeDomainEventOwner.installMessageShadowFoldLane(buildMessageShadowFoldLane())
        realtimeDomainEventOwner.installReactionShadowLane(buildReactionShadowLane())
        realtimeDomainEventOwner.installCanonicalMessageV2OwnerGateway(
            buildCanonicalMessageV2OwnerGateway(),
        )
        // Phase 3b: only the process owner saves the realtime applied seq, so only it stores resume replays.
        realtimeDomainEventOwner.installCanonicalMessageV2ResumeGateway(
            RealtimeResumeCanonicalMessageV2Gateway(
                canonicalMessageV2ResumeIngest,
                onMessageDelivered = ::recordThreadDeliveredMessage,
            ),
        )
        realtimeAuthorityProvider.start(threadSendScope)
        ProcessRealtimeIngressCoordinator(
            events = RaftRealtimeEvents(eventBus),
            authorityProvider = realtimeAuthorityProvider,
            authorityFlow = processRealtimeAuthorityFlow,
            domainOwner = realtimeDomainEventOwner,
            authStore = authStore,
            environmentStore = apiEnvironmentStore,
            mapper = RealtimeEventMapper(messageShadowObserver = messageShadowObserver),
            nativeHost = BridgeProcessRealtimeNativeHost(host),
            scope = threadSendScope,
            onPresenceTransportConnected = ::handlePresenceTransportConnected,
            // Data-layer plan, Tenny rule 2: removed from (or deleted) server -> drop that server's
            // timeline partition, in memory and on disk. Called only after the terminal mutation was
            // accepted under the then-current grant (the grant itself is revoked by that mutation).
            onServerAccessLost = { grant ->
                build.raft.app.data.realtime.ProcessRaftSocketDowntime.clearServer(grant.serverId)
                build.raft.app.data.realtime.RealtimeSyncResumeRefresh.resetServer(grant.serverId)
                reconnectRefetchJitter.dropServer(grant.serverId, reason = "server_access_lost")
                afterDropCatchUpScheduler.cancelServer(grant.serverId)
                machinesSyncRefreshCoalescer.invalidate(grant.serverId)
                machineStatusAgentRefresher.cancel(grant.serverId)
                computersLiveRefreshCoordinator.cancel(grant.serverId)
                // Minimum supported build: that server's gate reading no longer counts.
                RaftMinBuildGate.onServerLeft(ServerId(grant.serverId))
                threadPayloadStore.dropServer(grant.serverId)
                composerDraftUploads.dropServer(grant.serverId)
                readReceiptPendingStore.dropServer(grant.serverId, replyCacheAuthContext.value?.accountId)
                // Step 3: the server's members (memory in every shell, durable row, avatar refs).
                allServerMembersStores().forEach { store -> store.dropServer(ServerId(grant.serverId)) }
                // Step 4: the server's conversation identities (names, avatars, DM peers) in every shell.
                shellConversationIdentityHubs.entries().forEach { (_, hub) -> hub.dropServer(grant.serverId) }
                channelAuthorityStore.resetServer(grant.serverId)
                channelEntityStore.resetServer(grant.serverId)
                toAnswerStore.resetServer(grant.serverId)
                activityPinsStore.resetServer(grant.serverId)
                shellPeerReadReceiptStores.entries().forEach { (_, store) ->
                    if (store.state.value.owner?.serverId == grant.serverId) {
                        store.dispatch(PeerReadReceiptIntent.BindOwner(null))
                    }
                }
                // Step 5: machines, joint connections and agent details of that server.
                val lostAccountId = replyCacheAuthContext.value?.accountId
                allComputersStores().forEach { store -> store.dropServer(grant.serverId) }
                if (allComputersStores().isEmpty()) computersDurableStore.evictServer(grant.serverId, lostAccountId)
                jointConnectionsCache.dropServer(grant.serverId, lostAccountId)
                agentDetailCache.dropServer(grant.serverId, lostAccountId)
                agentActivityOverviewCache.dropServer(grant.serverId)
                artifactsHomeSnapshotCache.dropServer(grant.serverId)
                shellRuntimeAccountUsageStores.entries().forEach { (_, store) -> store.dropServerSync(grant.serverId) }
                // Tasks lists leave memory before the offline wipe below, so the offline mirror cannot store them again.
                tasksDataStore.dropServer(grant.serverId)
                if (taskReplyCountLoaderLazy.isInitialized()) taskReplyCountLoader.clearServer(grant.serverId)
                syncCursorStore.clearServer(grant.serverId, lostAccountId)
                syncTransientRetry.cancelWhere(reason = "server_access_lost") { it.serverId == grant.serverId }
                syncRetryAfter.cancelWhere(reason = "server_access_lost") { it.serverId == grant.serverId }
                syncRealtimePull.cancelWhere(reason = "server_access_lost") { it.serverId == grant.serverId }
                // #45: that server's recent searches and frequent people / channels.
                searchPersonalizationRepository.dropServer(grant.serverId, lostAccountId, nowMillis = defaultNowMillis())
                // #294: drop lost-server Artifact summaries, App link previews, and persisted Artifact screenshots
                // (using the shared disk cache instance so in-flight writes are fenced even before store init).
                if (artifactSummaryStoreLazy.isInitialized()) {
                    artifactSummaryStore.dropServer(grant.serverId)
                }
                if (artifactAttachmentSavesStoreLazy.isInitialized()) {
                    artifactAttachmentSavesStore.dropServer(grant.serverId)
                }
                if (artifactReviewDraftsStoreLazy.isInitialized()) {
                    artifactReviewDraftsStore.dropServer(grant.serverId)
                }
                if (artifactFollowStoreLazy.isInitialized()) {
                    artifactFollowStore.dropServer(grant.serverId)
                }
                if (appLinkPreviewStoreLazy.isInitialized()) {
                    appLinkPreviewStore.dropServer(grant.serverId)
                }
                if (installedAppOriginsCacheLazy.isInitialized()) {
                    installedAppOriginsCache.dropServer(grant.serverId)
                }
                quotedPermalinkCache.dropServer(grant.serverId, lostAccountId)
                val lostEnvironmentId = replyCacheAuthContext.value?.environmentId ?: apiEnvironmentStore.current().apiBaseUrl
                if (artifactScreenshotStoreLazy.isInitialized()) {
                    artifactScreenshotStore.dropServer(grant.serverId, lostAccountId, lostEnvironmentId)
                } else {
                    artifactScreenshotDiskCache.clearServer(grant.serverId, lostAccountId, lostEnvironmentId)
                }
                // Offline resources, Home hints, Activity pages, notification preferences, reply windows
                // and the stored messages of that server (they outlive sign-out, so they must go here).
                // Fence deferred scroll-coalesced persist slices before deleting from disk so an
                // in-flight or queued flush cannot resurrect the lost server (#wg-mobile-feedback:#271).
                (activityPersistSlice as? RaftScrollDeferredPersistControl)?.dropServer(grant.serverId, lostAccountId)
                (homeIdentityPersistSlice as? RaftScrollDeferredPersistControl)?.dropServer(grant.serverId, lostAccountId)
                (homeRowHintPersistSlice as? RaftScrollDeferredPersistControl)?.dropServer(grant.serverId, lostAccountId)
                accountLocalData.onServerAccessLost(
                    serverId = grant.serverId,
                    accountId = lostAccountId,
                    messagePartition = grant.durablePartition(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID),
                )
            },
            // Task #168: the durable message canary records which connection has its member rooms joined;
            // only a current grant may record it (as the transport epoch, #2991).
            onRoomsJoined = { grant, transportEpoch ->
                sharedInfoLogger("SlockRealtime", "rooms_joined")(
                    "serverId=${grant.serverId} transportEpoch=$transportEpoch"
                )
                realtimeAuthorityProvider.runIfCurrentGrant(grant) {
                    canonicalMessageV2Canary.noteRoomsJoined(
                        grant.durablePartition(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID),
                        transportEpoch,
                    )
                    // Task #164: realtime is back; a stale unread / Activity read tries again now.
                    RaftStaleReadRecoverySignals.onRealtimeRoomsJoined()
                    val afterDrop = RaftRealtimeConnectionCauses.connectedAfterDrop(grant.serverId)
                    // #198: pages and stores of this server re-check what they show; after a drop the app
                    // did not cause (a deploy), some of them spread that out.
                    RaftFreshnessSignal.onReconnected(
                        grant.serverId,
                        transportEpoch,
                        afterDrop = afterDrop,
                    )
                    // Missed `server:features-changed` notices are not replayed: refetch on every (re)connect.
                    serverFeatureFlagChangeRefresher.onReconnected(ServerId(grant.serverId))
                    // `to-answer:changed` is not replayed: refetch when the list is active and flag is on.
                    toAnswerStore.onRealtimeReconnected(grant.serverId)
                    // `activity_pins:updated` is not replayed: refetch when pins are active and flag is on.
                    activityPinsStore.onRealtimeReconnected(grant.serverId)
                    // Nor are `appearance:updated` ones: a theme changed elsewhere while offline.
                    serverAppearanceCatchUp.onReconnected(ServerId(grant.serverId))
                    // Nor are the feedback unread totals: read this app's again.
                    feedbackUnread.onReconnected()
                    // Nor are `notification:badge` frames: reconcile `GET /api/me/badge` on (re)connect.
                    versionedBadgeSync.onReconnected()
                    // Catch up any Activity unread summary foreground read skipped while the socket was down.
                    activityUnreadSummaryStore.onRealtimeReconnected(ServerId(grant.serverId), afterDrop = afterDrop)
                    // Safety net for `actor:invalidated` missed while offline (`slock#18482`):
                    // allow kept external joint-channel actors to re-resolve once on reconnect.
                    val reconnectedServer = ServerId(grant.serverId)
                    allServerMembersStores().forEach { store ->
                        store.jointActors?.onRoomsJoined(reconnectedServer, transportEpoch)
                    }
                    // Reads made offline go out now.
                    processReadReceiptCoordinator().replayPendingReads()
                }
            },
            onAccepted = { grant, event ->
                if (event is ServerFeaturesChanged && event.serverId.value == grant.serverId) {
                    serverFeatureFlagChangeRefresher.onFeaturesChanged(event.serverId, event.keys)
                }
                // web: `activity:changed` drops that server's kept object summaries (invalidateObjectSummaries).
                if (event is build.raft.app.model.ActivityChanged && artifactSummaryStoreLazy.isInitialized()) {
                    artifactSummaryStore.invalidateServer(event.serverId.value)
                }
            },
            // Task #14c: the server's answer to a `join:channel` (a reply thread's room): the canary may make a
            // later enter of that thread continuous. Only a current grant may record it.
            onChannelJoinAck = { grant, transportEpoch, channelId, joined ->
                sharedInfoLogger("SlockRealtime", "channel_join_ack")(
                    "serverId=${grant.serverId} transportEpoch=$transportEpoch channelId=$channelId joined=$joined"
                )
                realtimeAuthorityProvider.runIfCurrentGrant(grant) {
                    canonicalMessageV2Canary.noteChannelJoinAck(
                        grant.durablePartition(SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID),
                        channelId,
                        transportEpoch,
                        joined,
                    )
                    if (joined) {
                        channelJoinedSignals.publish(grant.serverId, channelId)
                    }
                }
            },
            // Phase 3: with multi-session realtime on, token rotation keeps every window's server.
            multiSessionEnabled = { build.raft.app.settings.raftMultiServerRealtimeEnabled() },
        ).start()
        RaftHostNetworkEvents(eventBus).addAuthoritativeOnlineListener {
            // Task #150: a new default network (e.g. a VPN switched on/off) may resolve the host
            // again; stop short-circuiting requests at once instead of waiting for the next probe.
            networkReachabilityGates.onNetworkAvailable()
            // #proj-mobile:#507: a refresh that failed offline is not replayed once the network is back.
            SharedAuthRefreshCoordinator.onNetworkAvailable()
            // #proj-mobile:#504: every page re-checks at once now; keep Background reads from
            // crowding out the ones that gate what shows.
            networkRequestScheduler.limitBackgroundFor()
            // #198: reads that failed while offline may succeed now; pages re-check what they show.
            RaftFreshnessSignal.onNetworkRestored()
            threadSendScope.launch {
                avatarCacheRuntime.recoverCurrentOwnerAfterNetworkAvailable()
            }
            processReadReceiptCoordinator().replayPendingReads()
        }
        // #proj-mobile:#172: time the OS reports no network is offline_ms, not disconnected_ms.
        // #proj-mobile:#653: also keep process-wide host network availability current for headers
        // (including pushed phone Thread screens outside RaftAppShellSurface).
        RaftHostNetworkEvents(eventBus).addListener { signal ->
            ProcessRaftHostNetworkState.update(signal.online)
            RaftRealtimeSessionHealth.onHostNetwork(signal.online)
        }
        // Reads a previous process could not send. A session not restored yet keeps them for the
        // first realtime connect.
        threadSendScope.launch { processReadReceiptCoordinator().replayPendingReads() }
        threadSendScope.launch {
            realtimeAuthorityProvider.registerScope(
                scopeKey = ProcessRealtimeAuthorityScopeKey,
                registrationId = ProcessRealtimeAuthorityRegistrationId,
            )
        }
        threadSendScope.launch {
            authStore.sessionInvalidations.collect {
                val receipts = selectedServerStores.captureActiveServerSelectionReceipts()
                val snapshot = processAuthTerminalSource.readAuthSessionTerminalSnapshot()
                val stillCurrent =
                    processAuthTerminalSource.runIfAuthSessionTerminalRevision(snapshot.generation) {}
                if (stillCurrent) {
                    build.raft.app.data.realtime.ProcessRaftSocketDowntime.reset()
                    shellConversationIdentityHubs.entries().forEach { (_, hub) -> hub.clear() }
                    channelAuthorityStore.clear()
                    channelEntityStore.clear()
                    toAnswerStore.clear()
                    activityPinsStore.clear()
                    clearActiveServerSelectionsIfUnchanged(receipts)
                }
                updateNetworkKmmRecoveryEnvironment()
            }
        }
        threadSendScope.launch {
            processAuthTerminalSource.authSessionTerminalEvents
                .onSubscription {
                    val snapshot = processAuthTerminalSource.readAuthSessionTerminalSnapshot()
                    if (processAuthTerminalGate.reconcile(snapshot)) {
                        commitProcessAuthTerminalCleanup(snapshot.generation)
                    }
                }
                .collect { event ->
                if (processAuthTerminalGate.admit(event) == null) {
                    return@collect
                }
                commitProcessAuthTerminalCleanup(event.generation)
            }
        }
    }

    /** Legacy/unowned shadow lane retained on the process owner. */
    private fun buildMessageShadowFoldLane(): SyncCoreMessageShadowFoldLane =
        SyncCoreMessageShadowFoldLane(
            logger = sharedInfoLogger("SyncCoreT0Shadow", "sync_core_t0_shadow"),
        )

    private fun buildReactionShadowLane(): SyncCoreReactionShadowLane =
        SyncCoreReactionShadowLane(
            logger = sharedInfoLogger("SyncCoreReactionShadow", "sync_core_reaction_shadow"),
        )

    /**
     * Task #168 step 3: the realtime path never requests the network; one gateway shape for every owner. Message
     * storage Phase 3a: every frame is stored (the canary only decides the head-segment claim).
     */
    private fun buildCanonicalMessageV2OwnerGateway(): CanonicalMessageV2OwnerGateway =
        RealtimeIngestCanonicalMessageV2OwnerGateway(
            ingest = canonicalMessageV2RealtimeIngest,
            canary = canonicalMessageV2Canary,
            onMessageDelivered = ::recordThreadDeliveredMessage,
        )

    /**
     * #proj-mobile:#601: a message realtime or a resume delivered for a conversation. The thread store
     * remembers the newest per conversation, so a retained memory frame or a durable frame that misses
     * it is known to be behind (SharedThreadPayloadStore.latestDeliveredMessage).
     */
    private fun recordThreadDeliveredMessage(
        partition: DurablePartitionKey,
        conversationId: String,
        messageId: String,
        seq: Long,
    ) {
        threadPayloadStore.recordDeliveredMessage(
            serverId = partition.serverId,
            threadId = conversationId,
            ownerScopeId = sharedThreadTimelineOwnerScopeId(partition.environmentId, partition.principalId, partition.serverId),
            messageId = messageId,
            seq = seq,
        )
    }


    /**
     * Task #168 step 3: whether the user is known NOT to be a member of (serverId, channelId), read from every
     * shell's conversation directory (the same projection #2994's room-leave rule reads). A row that says
     * joined anywhere, a channel the user joined from a page in any shell, or no row at all = member.
     */
    internal fun isKnownNonMemberConversation(serverId: String, channelId: String): Boolean {
        if (shellRealtimeRoomLeaseRegistries.entries().any { (_, registry) -> registry.isJoinedByUser(serverId, channelId) }) {
            return false
        }
        val projections = shellConversationIdentityHubs.entries().mapNotNull { (_, hub) ->
            hub.resolveProjection(ServerId(serverId), channelId)
        }
        return projections.isNotEmpty() && projections.none { it.joined }
    }

    val conversationIdentityProvider: SharedConversationIdentityProvider?
        get() = conversationIdentityProvider(RaftShellStoreScope.Legacy)

    val sharedHomeStore: SharedHomeStore?
        get() = sharedHomeStore(RaftShellStoreScope.Legacy)

    fun conversationIdentityProvider(scope: RaftShellStoreScope): SharedConversationIdentityProvider? =
        conversationIdentityHub(scope)

    private fun conversationIdentityHub(scope: RaftShellStoreScope): SharedConversationIdentityHub =
        shellConversationIdentityHubs.getOrPut(scope) {
            SharedConversationIdentityHub(
                diagnosticsLogger =
                    sharedInfoLogger("SlockConversationDirectory", "conversation_directory_hub"),
                channelEntityStore = channelEntityStore,
            )
        }

    internal suspend fun publishCanonicalConversationIdentity(
        scope: RaftShellStoreScope,
        provenance: ReplyCacheProvenance,
        detail: build.raft.app.model.ConversationSummary,
    ): Boolean {
        val current = captureThreadReplyCacheIdentity(scope) ?: return false
        if (!canPublishCanonicalConversationIdentity(current, provenance)) {
            sharedWarnLogger("SlockConversationDirectory", "conversation_directory_canonical_drop")(
                "reason=authority_changed serverId=${provenance.serverId}"
            )
            return false
        }
        return publishCanonicalConversationIdentityToHub(
            hub = conversationIdentityHub(scope),
            provenance = provenance,
            detail = detail,
        )
    }

    /**
     * The stored header detail of [channelIds] (offline resource) into this shell's identity hub, for a page
     * opened on a cold start or offline; the network's detail (when it arrives) replaces it, and a detail
     * already there is never overwritten. Returns how many were published.
     */
    internal suspend fun restoreStoredConversationIdentities(
        scope: RaftShellStoreScope,
        serverId: String,
        channelIds: Collection<String>,
    ): Int {
        val identity = captureThreadReplyCacheIdentity(scope) ?: return 0
        if (identity.serverId != serverId.trim()) return 0
        val owner =
            StoredConversationDetailOwner(
                environmentId = identity.environmentId,
                accountId = identity.principalId,
                serverId = identity.serverId,
                authGeneration = identity.authGeneration,
                selectionGeneration = identity.selectionGeneration,
            )
        var published = 0
        for (channelId in channelIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
            val detail = storedConversationDetails.read(owner, channelId) ?: continue
            // The account / selection may have moved while the row was read.
            if (captureThreadReplyCacheIdentity(scope) != identity) return published
            detail.toCanonicalChannelEntity(ServerId(identity.serverId))?.let { entity ->
                channelEntityStore.seedOffline(ServerId(identity.serverId), listOf(entity), onlyIfAbsent = true)
            }
            if (storedConversationDetails.restore(owner, channelId, conversationIdentityHub(scope), detail)) {
                published += 1
            }
        }
        return published
    }

    fun sharedHomeStore(scope: RaftShellStoreScope): SharedHomeStore? =
        homeStores.get(scope)

    /** In-memory candidate lookup for pushed pages' first frame (see [RaftKnownEntityResolver]). */
    internal fun knownEntityResolver(scope: RaftShellStoreScope): RaftKnownEntityResolver =
        raftKnownEntityResolver(
            identityHub = { conversationIdentityHub(scope) },
            homeStore = { sharedHomeStore(scope) },
            activityStore = { homeActivityStoreOrNull(scope) },
            serverMembersStore = { serverMembersStore(scope) },
        )

    /**
     * Returns the live shell owner scope for child navigation. A route's
     * initial server is a bootstrap hint and may be stale after an in-process
     * server switch; an existing selected-server store is authoritative.
     */
    internal fun currentNavigationStoreScope(scope: RaftShellStoreScope): RaftShellStoreScope =
        childNavigationStoreScope(scope, selectedServerStores.get(scope))

    /**
     * Synchronous first-frame read of the shell's selected server without creating a selection
     * store: the live selection when the shell has one, else the scope's bootstrap server.
     */
    internal fun currentSelectedServerIdOrNull(scope: RaftShellStoreScope): String? =
        (scope.conversationServerId ?: selectedServerStores.get(scope)?.currentServerId?.value ?: scope.initialServerId)
            ?.trim()
            ?.takeIf { it.isNotBlank() }

    fun selectedServerStore(scope: RaftShellStoreScope): SelectedServerStore =
        selectedServerStores.getOrPut(scope) {
            SelectedServerStore(
                scope = scope.windowScope(),
                selectionEpochStore = selectedServerSelectionEpochStore,
                environmentIdProvider = {
                    apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
                },
                onSelectionChanged = { serverId ->
                }
            ).also { selectionStore ->
                // Prefetch registered server feature flags whenever this shell selects a server, then
                // periodically refresh the same selection so operator variant changes propagate without
                // requiring a server reselect or process restart. collectLatest cancels the old loop before
                // a new selected server can publish into this shell's snapshot path.
                // The collector lives on threadSendScope (not the shell scope), so cancel it when the
                // store is disposed, or it would outlive an evicted shell selection store.
                threadSendScope.launch {
                    var previousServerId: String? = null
                    val prefetching = launch {
                        selectionStore.currentServerId.collectLatest { serverId ->
                            val cleanNext = serverId?.trim()?.takeIf { it.isNotEmpty() }
                            val cleanPrevious = previousServerId
                            if (cleanPrevious != null && cleanPrevious != cleanNext) {
                                val stillSelectedElsewhere =
                                    selectedServerStores.entries().any { (otherScope, otherStore) ->
                                        otherScope != scope &&
                                            otherStore.currentServerId.value?.trim() == cleanPrevious
                                    }
                                if (!stillSelectedElsewhere) {
                                    channelAuthorityStore.resetServer(cleanPrevious)
                                    toAnswerStore.resetServer(cleanPrevious)
                                    activityPinsStore.resetServer(cleanPrevious)
                                }
                            }
                            previousServerId = cleanNext
                            if (!serverId.isNullOrBlank()) {
                                // A server switch fetches at once: a roster refetch still waiting for
                                // the reconnect jitter of this server runs now, and the socket connect
                                // that follows the switch is not jittered (Hands 81ad5dae).
                                noteServerSelected(serverId, reason = "server_selected")
                                cancelUnselectedSyncPulls()
                                var syncPullRequested = false
                                refreshSelectedServerFeatureFlags {
                                    val environmentId = updateNetworkKmmRecoveryEnvironment()
                                    val targetServerId = ServerId(serverId)
                                    val snapshot =
                                        try {
                                            serverFeatureFlags.prefetch(
                                                serverId = targetServerId,
                                                evaluationContext = environmentId
                                            )
                                        } catch (cancellation: CancellationException) {
                                            throw cancellation
                                        } catch (error: Throwable) {
                                            sharedWarnLogger("SlockFeatureFlags", "feature_flags")(
                                                "prefetch_failed server=$serverId " +
                                                    "reason=${error::class.simpleName ?: "unknown"}"
                                            )
                                            ServerFeatureFlagSnapshot.Unresolved
                                        }
                                    // Legacy fallback only: GET /api/client-config already returns traceSample
                                    // in the same single HTTP request; older 404 servers still evaluate trace_sample.*
                                    // separately so observability latency never blocks product flags or sync pulls.
                                    if (snapshot.resolved && !snapshot.fromClientConfig) {
                                        threadSendScope.launch {
                                            runCatching {
                                                serverFeatureFlags.prefetchTraceSampling(
                                                    serverId = targetServerId,
                                                    evaluationContext = environmentId,
                                                )
                                            }.onFailure { error ->
                                                if (error is CancellationException) throw error
                                                sharedWarnLogger("SlockFeatureFlags", "feature_flags")(
                                                    "trace_sampling_prefetch_failed server=$serverId " +
                                                        "reason=${error::class.simpleName ?: "unknown"}"
                                                )
                                            }
                                        }
                                    }
                                    // Preload Activity pins at shell level once flags resolve so the
                                    // Pinned group and thread/task ⋯ menus know pin state immediately.
                                    if (serverFeatureFlags.isActivityPinsEnabled(targetServerId)) {
                                        activityPinsStore.ensureLoaded(serverId)
                                    } else {
                                        activityPinsStore.resetServer(serverId)
                                    }
                                    // Server select: one incremental pull once this server's flags are read.
                                    if (!syncPullRequested) {
                                        syncPullRequested = true
                                        requestSyncChangesPullWhenBound(serverId, trigger = "server_selected")
                                    }
                                }
                            }
                        }
                    }
                    // The selected server's runtime catalog, for every runtime label in this shell
                    // (its "(deprecated)" is that server's answer): the cached answer at once, then
                    // the server's, once per selection (one request per server in flight).
                    val runtimeCatalog = launch {
                        selectionStore.currentServerId.collectLatest { serverId ->
                            val clean = serverId?.trim()?.takeIf { it.isNotBlank() } ?: return@collectLatest
                            val repository = serverRuntimeCatalogRepository(scope)
                            repository.cached(clean)
                            repository.load(clean, DataRequestPriority.Background)
                        }
                    }
                    // The selected server's model-label catalog (slock #15780, web watchModelLabelCatalog):
                    // daemon-reported model labels per machine/runtime, shared across author rows, profiles,
                    // preview cards, members list, and computers pages.
                    val modelLabelCatalog = launch {
                        selectionStore.currentServerId.collectLatest { serverId ->
                            val clean = serverId?.trim()?.takeIf { it.isNotBlank() } ?: return@collectLatest
                            serverModelLabelCatalogRepository(scope).load(clean, DataRequestPriority.Background)
                        }
                    }
                    selectionStore.disposed.first { it }
                    prefetching.cancel()
                    runtimeCatalog.cancel()
                    modelLabelCatalog.cancel()
                }
            }
        }

    /**
     * The shell scopes showing [serverId] whose AppShell has its realtime sinks registered (a mounted,
     * ready window): only their Activity list gets the live events that keep a hidden list's badge.
     */
    private fun liveActivityRealtimeScopes(serverId: String): Set<RaftShellStoreScope> =
        scopesForServer(serverId).filterTo(mutableSetOf()) { scope ->
            shellRealtimeDomainEventOwners.get(scope)?.hasGuardedSinks == true
        }

    fun scopesForServer(serverId: String): List<RaftShellStoreScope> {
        val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return emptyList()
        return selectedServerStores.entries().mapNotNull { (scope, selectionStore) ->
            scope.takeIf { selectionStore.isSelected(normalizedServerId) && !selectionStore.disposed.value }
        }
    }

    /**
     * The session [scope] reads: a conversation page's names the server it was opened under
     * ([RaftShellStoreScope.conversationServerId]), any other page's the window's selected server.
     */
    fun authStore(scope: RaftShellStoreScope): RaftAuthSessionStore =
        conversationServerBinding(scope)?.authStore ?: windowAuthStore(scope)

    private fun conversationServerBinding(scope: RaftShellStoreScope): ConversationServerBinding? {
        val serverId = scope.conversationServerId ?: return null
        val windowScope = scope.windowScope()
        return conversationServerBindings
            .getOrPut(windowScope) {
                ConversationServerBindings(shellAuthStore(windowScope), scopedNetworkClientFactory)
            }.forServer(serverId)
    }

    /** The window's own session store. The window's shared stores use it, whichever page made them. */
    private fun windowAuthStore(scope: RaftShellStoreScope): RaftAuthSessionStore = shellAuthStore(scope)

    private fun shellAuthStore(scope: RaftShellStoreScope): RaftShellAuthSessionStore =
        shellAuthStores.getOrPut(scope) {
            RaftShellAuthSessionStore(
                delegate = authStore,
                selectedServerStore = selectedServerStore(scope),
                eventScope = threadSendScope,
                onProcessSessionCleared = {
                    // Sign-out: held `local_read` lowerings go now, as lowerings (slock #15197 follow-up).
                    homeActivityStores.entries().forEach { (_, store) -> store.flushHeldListRowsOnSignout() }
                    clearActiveShellServerSelections()
                }
            )
        }

    internal suspend fun captureThreadReplyCacheIdentity(
        scope: RaftShellStoreScope,
    ): ThreadReplyCacheIdentitySnapshot? {
        // start() is UNDISTPATCHED, but an actual host can ask Thread for its first payload before
        // the SharedFlow subscription finishes its initial suspend reconciliation. Only repair the
        // genuinely uninitialized/null binding here: a non-null mismatched environment/session must
        // remain fail-closed throughout the settings environment-change gap.
        if (replyCacheAuthContext.value == null && !realtimeAuthorityProvider.ensureCurrentAuthBinding()) {
            return null
        }
        val window =
            ThreadReplyCacheIdentityAuthority(
                sessionStore = authStore,
                selectedServerStore = selectedServerStore(scope),
                authContextProvider = { replyCacheAuthContext.value },
                environmentIdProvider = {
                    apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
                },
            ).capture()
        val conversation = conversationServerBinding(scope) ?: return window
        return conversation.identity(window)
    }

    internal suspend fun ensureCurrentAuthBinding(): Boolean =
        realtimeAuthorityProvider.ensureCurrentAuthBinding()

    /**
     * Synchronous identity-only owner used only while serializing a child
     * route. The destination still performs the full async session/generation
     * capture before any cache, network, or mutation work.
     */
    internal fun currentAuthenticatedRouteOwner(
        scope: RaftShellStoreScope,
    ): AuthenticatedRouteOwner? {
        val authContext = replyCacheAuthContext.value ?: return null
        val environmentId = apiEnvironmentStore.current().apiBaseUrl.normalizedEnvironmentId()
        if (environmentId.isBlank() || environmentId != authContext.environmentId.normalizedEnvironmentId()) {
            return null
        }
        val selectedServerStore = selectedServerStores.get(scope)
        val windowServerId =
            if (selectedServerStore != null) selectedServerStore.selectedServerId.value else scope.initialServerId
        val serverId = scope.conversationServerId ?: windowServerId ?: return null
        return AuthenticatedRouteOwner(
            environmentId = environmentId,
            accountId = authContext.accountId,
            serverId = serverId,
        ).normalizedOrNull()
    }

    /**
     * Synchronous viewer (userId, serverId, plan) for Frame-1 quoted-permalink cache and
     * `RaftQuotedPermalinkHistoryLimitedMemo` lookups without touching the session mutex.
     */
    internal fun currentQuotedPermalinkViewer(
        scope: RaftShellStoreScope,
    ): RaftQuotedPermalinkViewer? {
        val owner = currentAuthenticatedRouteOwner(scope) ?: return null
        val session = authStore.readCommittedSessionSnapshot()
        val plan =
            session
                ?.takeIf { it.user.id.trim() == owner.accountId }
                ?.servers
                ?.firstOrNull { it.id == owner.serverId }
                ?.plan
        return RaftQuotedPermalinkViewer(
            userId = owner.accountId,
            serverId = owner.serverId,
            plan = plan,
        )
    }

    /**
     * Synchronous generation-fenced candidate cache scope id matching
     * [AuthenticatedRouteAuthorityReceipt.candidateCacheScopeId] for lock-free Frame-1 peeks.
     * Fails closed (`null`) if the environment, account, server, or shell authority does not match.
     */
    internal fun currentAuthenticatedRouteCandidateCacheScopeId(
        scope: RaftShellStoreScope,
        owner: AuthenticatedRouteOwner,
    ): String? {
        val normalizedOwner = owner.normalizedOrNull() ?: return null
        val authContext = replyCacheAuthContext.value ?: return null
        val environmentId = apiEnvironmentStore.current().apiBaseUrl.normalizedEnvironmentId()
        if (
            environmentId != normalizedOwner.environmentId ||
            authContext.environmentId.normalizedEnvironmentId() != normalizedOwner.environmentId ||
            authContext.accountId.trim() != normalizedOwner.accountId
        ) {
            return null
        }
        val selectedStore = selectedServerStores.get(scope) ?: return null
        val selectionGeneration =
            selectedStore.peekSelectionGeneration(
                principalId = normalizedOwner.accountId,
                serverId = normalizedOwner.serverId,
            ) ?: return null
        return authenticatedRouteCandidateCacheScopeId(
            owner = normalizedOwner,
            authGeneration = authContext.authorityGeneration,
            selectionGeneration = selectionGeneration,
        )
    }

    /**
     * The member's look (theme + decorations) on this shell's selected server, from the stored
     * session: the persisted value at once on a cold start, then every change (server list
     * refresh, appearance-settings save, `appearance:updated`, server switch). Raft Yellow while
     * signed out. Not applied to the UI here.
     */
    fun serverThemeLookFlow(scope: RaftShellStoreScope): Flow<RaftServerThemeLook> =
        raftServerThemeLookFlow(
            sessions = raftStoredSessionFlow(authStore.authSessionEvents) { authStore.readSession() },
            selectedServerId = selectedServerStore(scope).selectedServerId,
        )

    /**
     * The process-level look: the stored session's own current server (the next launch's
     * default), for when no app shell is on screen (cold start before the shell, the login page
     * after a sign-out, which reads Raft Yellow).
     */
    internal fun processServerThemeLookFlow(): Flow<RaftServerThemeLook> =
        raftServerThemeLookFlow(
            sessions = raftStoredSessionFlow(authStore.authSessionEvents) { authStore.readSession() },
            selectedServerId = flowOf(null),
        )

    /**
     * Wires the viewer's `notification_prefs:updated` (server mode) push to a background, single-flight
     * refetch of that server's preference for the grant's account; the repository writes the last-known
     * copy on success, so the copy stays current while no Settings page is open.
     */
    internal fun installServerNotificationPreferencesRealtimeRefresh() {
        val repository =
            RealSettingsRepository(
                sessionStore = authStore,
                networkClient = networkClient,
                logger = sharedInfoLogger("SlockSettingsRepository", "server_notification_realtime_refresh"),
                warningLogger = sharedWarnLogger("SlockSettingsRepository", "server_notification_realtime_refresh"),
                serverNotificationLastKnownStore = settingsServerNotificationLastKnownStore,
            )
        val refresher =
            ServerNotificationPreferencesRealtimeRefresher(
                scope = RaftStoreThreading.newScope(),
                refresh = { principalId, serverId ->
                    repository.refreshServerNotificationPreferences(principalId, serverId)
                },
                logger = sharedInfoLogger("SlockSettingsRealtime", "server_notification_realtime_refresh"),
            )
        realtimeDomainEventOwner.installServerNotificationPreferencesSink(refresher::onEvent)
    }

    /** Wears the process-level look app-wide until an app shell takes over ([followServerTheme]). */
    internal fun followProcessServerTheme() {
        serverThemeFollower.follow(ProcessServerThemeFollowKey, processServerThemeLookFlow().flowOn(Dispatchers.Default))
    }

    /**
     * Wears the look of [scope]'s selected server app-wide from now on (the shell on screen):
     * server switches, sign-out, plan changes and `appearance:updated` follow through the stored
     * session. Session reads stay off the main thread; the look is applied on it.
     */
    internal fun followServerTheme(scope: RaftShellStoreScope) {
        serverThemeFollower.follow(scope, serverThemeLookFlow(scope).flowOn(Dispatchers.Default))
    }

    internal fun authenticatedRouteOwnerFlow(
        scope: RaftShellStoreScope,
    ): Flow<AuthenticatedRouteOwner?> =
        combine(
            apiEnvironmentStore.state,
            replyCacheAuthContext,
            scope.conversationServerId?.let { flowOf(it) } ?: selectedServerStore(scope).selectedServerId,
        ) { environment, authContext, serverId ->
            val environmentId = environment.apiBaseUrl.normalizedEnvironmentId()
            if (
                authContext == null ||
                environmentId.isBlank() ||
                environmentId != authContext.environmentId.normalizedEnvironmentId()
            ) {
                null
            } else {
                AuthenticatedRouteOwner(
                    environmentId = environmentId,
                    accountId = authContext.accountId,
                    serverId = serverId.orEmpty(),
                ).normalizedOrNull()
            }
        }.distinctUntilChanged()

    internal fun authenticatedRouteAuthorityGateway(
        scope: RaftShellStoreScope,
    ): AuthenticatedRouteAuthorityGateway =
        object : AuthenticatedRouteAuthorityGateway {
            override suspend fun capture(
                owner: AuthenticatedRouteOwner,
            ): AuthenticatedRouteAuthorityReceipt? =
                captureThreadReplyCacheIdentity(scope)
                    ?.toAuthenticatedRouteAuthorityReceipt(owner)

            override suspend fun isCurrent(
                receipt: AuthenticatedRouteAuthorityReceipt,
            ): Boolean =
                captureThreadReplyCacheIdentity(scope)
                    ?.matchesAuthenticatedRouteAuthority(receipt) == true

            override fun networkClient(
                receipt: AuthenticatedRouteAuthorityReceipt,
            ): RaftNetworkClient =
                networkClient(scope).boundTo(receipt.expectedAuthBinding)
        }

    internal suspend fun awaitThreadReplyCacheIdentityTransition(
        scope: RaftShellStoreScope,
        transitionAnchor: ThreadReplyCacheIdentityTransitionAnchor?,
    ): Boolean =
        awaitThreadReplyCacheIdentityTransition(
            authContext = replyCacheAuthContext,
            sessionStore = authStore,
            selectedServerStore = selectedServerStore(scope),
            transitionAnchor = transitionAnchor,
            environmentIdProvider = {
                apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
            },
        )

    /** The client [scope]'s requests go out with; its `X-Server-Id` follows [authStore]'s rule. */
    fun networkClient(scope: RaftShellStoreScope): RaftNetworkClient =
        conversationServerBinding(scope)?.networkClient ?: windowNetworkClient(scope)

    private fun windowNetworkClient(scope: RaftShellStoreScope): RaftNetworkClient =
        if (scope == RaftShellStoreScope.Legacy) {
            networkClient
        } else {
            shellNetworkClients.getOrPut(scope) {
                scopedNetworkClientFactory(windowAuthStore(scope))
            }
        }

    /**
     * Synchronous non-creating read of an existing [SharedServerMembersStore] holding [serverId]
     * for this shell (falling back to the process store without allocating a new shell store).
     */
    internal fun existingServerMembersStoreOrNull(
        scope: RaftShellStoreScope,
        serverId: ServerId,
    ): SharedServerMembersStore? {
        val shellStore = if (scope == RaftShellStoreScope.Legacy) null else shellServerMembersStores.get(scope)
        if (shellStore?.state?.value?.entryFor(serverId) != null) return shellStore
        if (serverMembersStore.state.value.entryFor(serverId) != null) return serverMembersStore
        return shellStore ?: serverMembersStore
    }

    /**
     * The roster's cached projection is server keyed, but mutations such as an
     * agent update do not carry a server override. AppShell therefore must use
     * a repository bound to its own shell session instead of the process
     * last-used selection.
     */
    fun serverMembersStore(scope: RaftShellStoreScope): SharedServerMembersStore =
        if (scope == RaftShellStoreScope.Legacy) {
            serverMembersStore
        } else {
            shellServerMembersStores.getOrPut(scope) {
                SharedServerMembersStore(
                    memberRepository =
                        RealMemberRepository(
                            sessionStore = windowAuthStore(scope),
                            networkClient = windowNetworkClient(scope),
                            logger = sharedInfoLogger("SlockServerMembers", "shell_server_members_repository")
                        ),
                    logger = sharedInfoLogger("SlockServerMembers"),
                    processCore = processServerMembersCore,
                    presenceRegistry = processMemberPresenceRegistry,
                    presenceOwner = { serverId -> presenceOwnerResolver(serverId.value) },
                    presenceOwnerFlow = { serverId -> presenceOwnerFlowResolver(serverId.value) },
                    viewerServerRole = { serverId ->
                        authStore.readCommittedSessionSnapshot()?.servers?.firstOrNull { it.id == serverId.value }?.role
                    },
                    viewerServerRoleFlow = { serverId ->
                        raftStoredSessionFlow(authStore.authSessionEvents) { authStore.readSession() }
                            .map { session -> session?.servers?.firstOrNull { it.id == serverId.value }?.role }
                            .distinctUntilChanged()
                    },
                    presenceWrite = { serverId -> presenceWriteResolver(serverId.value) },
                    processOwner = { serverId -> processServerMembersOwner(windowAuthStore(scope), serverId) },
                    avatarRefStore = memberAvatarRefStore,
                    jointActorRefStore = jointActorRefStore,
                    durableStore = serverMembersDurableStore,
                    channelMembersOffline = channelMembersOffline,
                    actorResolve = jointActorResolve(windowNetworkClient(scope)),
                    actorResolveScope = RaftStoreThreading.newScope(),
                    incrementalSyncCoversRoster = { serverId -> syncChangesPullAllowed(serverId.value) },
                    movingTracker = agentMovingTracker,
                ).also { store ->
                    store.startChannelMembersFreshness(threadSendScope)
                }
            }
        }

    private suspend fun processServerMembersOwner(
        sessionStore: RaftAuthSessionStore,
        serverId: ServerId
    ): ProcessServerMembersOwner? {
        val session = sessionStore.readSession() ?: return null
        val environmentId = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
        val accountId = session.user.id.trim()
        val normalizedServerId = serverId.value.trim()
        if (environmentId.isBlank() || accountId.isBlank() || normalizedServerId.isBlank()) return null
        return ProcessServerMembersOwner(environmentId, accountId, normalizedServerId)
    }

    fun realtimeDomainEventOwner(scope: RaftShellStoreScope): SharedRealtimeDomainEventOwner =
        shellRealtimeDomainEventOwners.getOrPut(scope) {
            createSharedRealtimeDomainEventOwner(
                tasksDataStore = null,
                cursorStore = null,
                authorityProvider = realtimeAuthorityProvider,
            ).also {
                // Canonical V2 admission remains shell/session bound, while
                // process-global task/cursor/presence mutation is owned only
                // by processRealtimeDomainEventOwner().
                it.installCanonicalMessageV2OwnerGateway(
                    buildCanonicalMessageV2OwnerGateway(),
                )
            }
        }

    fun processRealtimeDomainEventOwner(): SharedRealtimeDomainEventOwner = realtimeDomainEventOwner

    /**
     * Provider-owned authority flow for one mounted AppShell. Registration is
     * idempotent by shellInstanceId; callers only observe the flow and never
     * mint/rotate registry identities themselves.
     */
    fun realtimeAuthority(scope: RaftShellStoreScope): StateFlow<RealtimeScopeAuthority?> {
        val flow = realtimeAuthorityProvider.authorityFlow(scope.shellInstanceId)
        val registrationId =
            realtimeAuthorityRegistrations.getOrPut(scope) {
                "${scope.shellInstanceId}:${defaultNowMillis()}:${Random.nextLong()}"
            }
        threadSendScope.launch {
            realtimeAuthorityProvider.registerScope(scope.shellInstanceId, registrationId)
        }
        return flow
    }

    /**
     * Stable process transport authority. Native socket liveness is reconciled
     * from this lease; AppShell leases remain consumer/canonical-sink scopes.
     */
    fun processRealtimeAuthority(): StateFlow<RealtimeScopeAuthority?> = processRealtimeAuthorityFlow

    fun agentDetailStore(scope: RaftShellStoreScope): SharedAgentDetailStore =
        if (scope == RaftShellStoreScope.Legacy) {
            agentDetailStore
        } else {
            shellAgentDetailStores.getOrPut(scope) {
                SharedAgentDetailStore(
                    logger = sharedInfoLogger("SlockAgentDetail", "shell_agent_detail_store")
                )
            }
        }

    /**
     * One Computer projection per mounted shell. Home and secondary Search routes
     * must observe the same owner-fenced SharedComputersStore rather than creating
     * route-local copies of the machine directory.
     */
    /** Moves on login / session clear only, never on a token refresh; key client caches on it, not on tokens. */
    internal fun authLoginGeneration(scope: RaftShellStoreScope): SharedAuthLoginGeneration =
        shellAuthLoginGenerations.getOrPut(scope) {
            SharedAuthLoginGeneration().also { generation ->
                (windowAuthStore(scope) as? RaftAuthSessionEventSource)?.let { events ->
                    shellAuthLoginGenerationJobs.getOrPut(scope) {
                        threadSendScope.launch { events.authSessionEvents.collect(generation::onAuthSessionEvent) }
                    }
                }
            }
        }

    /** Message storage Phase 2c: where a message link or the agent overview offers the context pages it read. */
    internal fun messageContextPageSink(scope: RaftShellStoreScope): RaftMessageContextPageSink =
        DurableMessageContextPageSink(
            extender = threadDurablePageExtender,
            scope = threadSendScope,
            currentIdentity = {
                captureThreadReplyCacheIdentity(scope)?.let { identity ->
                    Triple(identity.environmentId, identity.principalId, identity.serverId)
                }
            },
            currentAccount = ::currentAccountBindingOrNull,
            logger = canonicalMessageV2SelfTaggedLogger("CanonicalMessageV2ContextPage"),
        )

    /** The computers cache owner for this shell's current session. */
    internal suspend fun computersOwner(scope: RaftShellStoreScope): SharedComputersOwner? =
        windowAuthStore(scope).readSession()?.let { session ->
            sharedComputersOwner(session, apiEnvironmentStore.current().apiBaseUrl, authLoginGeneration(scope).current())
        }

    /**
     * Synchronous Frame-1 computers cache owner from the committed session snapshot + live binding.
     * Returns null when signed out or when the live process auth binding disagrees with the committed
     * session / current API environment, preventing cross-account or cross-environment peeks.
     */
    internal fun computersOwnerSync(scope: RaftShellStoreScope): SharedComputersOwner? {
        val session = authStore.readCommittedSessionSnapshot() ?: return null
        val env = apiEnvironmentStore.current().apiBaseUrl
        val binding = currentAccountBindingOrNull()
        if (binding != null &&
            (binding.first.trim().trimEnd('/') != env.trim().trimEnd('/') ||
                binding.second.trim() != session.user.id.trim())
        ) {
            return null
        }
        return sharedComputersOwner(session, env, authLoginGeneration(scope).current())
    }

    /** Synchronous owner/environment cache key for Settings › Feedback tickets list. */
    internal fun feedbackTicketsListCacheKeySync(): FeedbackTicketsListCacheKey? {
        val env = apiEnvironmentStore.current().apiBaseUrl
        val binding = currentAccountBindingOrNull()
        val accountId =
            if (binding != null) {
                if (binding.first.trim().trimEnd('/') != env.trim().trimEnd('/')) return null
                binding.second
            } else {
                authStore.readCommittedSessionSnapshot()?.user?.id
            }
        return feedbackTicketsListCacheKey(env, accountId)
    }

    private suspend fun computersOwnerBinding(scope: RaftShellStoreScope): RaftAccountBinding<SharedComputersOwner> =
        windowAuthStore(scope).readAccountBinding { session ->
            sharedComputersOwner(session, apiEnvironmentStore.current().apiBaseUrl, authLoginGeneration(scope).current())
        }

    /**
     * Runtime account usage reads and refreshes for this shell (the computer detail's runtime
     * chips): one cache and one refresh window per shell, whichever page asks.
     */
    /**
     * The Computers page's toolbar (#proj-mobile:#60): one per shell window for the app session,
     * like the web's toolbar store, so the search and filters are still there when the page is
     * opened again; Group, Sort and View are kept on this device. Pure local state, no requests.
     */
    internal fun computersRackToolbarStore(scope: RaftShellStoreScope): RaftComputersRackToolbarStore =
        shellComputersRackToolbarStores.getOrPut(scope) {
            RaftComputersRackToolbarStore(KeyValueComputersRackPreferenceRepository(sharedPreferenceStore))
        }

    /**
     * Channel announcements of this shell scope (SharedChannelAnnouncementStore.kt): one store, so
     * the conversation's strip and the channel details read and write the same slice. Created by the
     * first page that shows one, and from then on fed by the shell's realtime owner whichever page is
     * open (as the web's socket bridge feeds its channel rows): an announcement changed while its
     * channel is closed is read when it opens.
     */
    internal fun channelAnnouncementStore(scope: RaftShellStoreScope): SharedChannelAnnouncementStore =
        shellChannelAnnouncementStores.getOrPut(scope) {
            SharedChannelAnnouncementStore(
                repository = ChannelAnnouncementRepository(NetworkRaftChannelAnnouncementApi(windowNetworkClient(scope))),
                scope = threadSendScope,
                logger = sharedInfoLogger("SlockChannelAnnouncement", "shared_channel_announcement"),
            ).also { store ->
                realtimeDomainEventOwner(scope).registerGuardedActiveThreadSink(
                    RealtimeGuardedActiveThreadSink { serverId, event -> store.dispatch(ChannelAnnouncementIntent.Realtime(serverId, event)) },
                )
            }
        }

    /** This scope's channel announcement store if a page made one (the Artifact viewer tells it what was seen). */
    internal fun existingChannelAnnouncementStore(scope: RaftShellStoreScope): SharedChannelAnnouncementStore? =
        shellChannelAnnouncementStores.get(scope)

    /**
     * Shared migration poll hub (`AgentMigrationReadHub`, `botiverse/slock#19917`): shares one
     * `GET /api/agents/:id/migration` poll loop per `(serverId, agentId)` across the DM header,
     * the profile status badge, and the profile's migration section.
     */
    internal fun agentMigrationReadHub(scope: RaftShellStoreScope): AgentMigrationReadHub =
        shellAgentMigrationReadHubs.getOrPut(scope) {
            AgentMigrationReadHub(
                dataSourceFactory = { targetServerId ->
                    RaftAgentControlsApi(windowNetworkClient(scope), serverIdOverride = targetServerId)
                },
                scope = threadSendScope,
                isHostVisible = { isRaftHostVisible(scope.shellInstanceId) },
            )
        }

    /**
     * Channel conversions of this shell scope (SharedChannelConversionStore.kt): the conversation's
     * conversion strip, one slice per channel shown.
     */
    internal fun channelConversionStore(scope: RaftShellStoreScope): SharedChannelConversionStore =
        shellChannelConversionStores.getOrPut(scope) {
            SharedChannelConversionStore(
                repository = ChannelConversionRepository(NetworkRaftChannelConversionApi(windowNetworkClient(scope))),
                scope = threadSendScope,
                logger = sharedInfoLogger("RaftChannelConversion", "shared_channel_conversion"),
            )
        }

    internal fun runtimeAccountUsageStore(scope: RaftShellStoreScope): SharedRuntimeAccountUsageStore =
        shellRuntimeAccountUsageStores.getOrPut(scope) {
            SharedRuntimeAccountUsageStore(
                client = RaftComputersApiClient(RaftComputersNetworkApi(windowNetworkClient(scope))),
                currentIdentity = { computersOwner(scope) },
                detachedScope = threadSendScope,
                currentIdentitySync = { computersOwnerSync(scope) },
            )
        }

    fun computersStore(scope: RaftShellStoreScope): SharedComputersStore =
        shellComputersStores.getOrPut(scope) {
            SharedComputersStore(
                computersApiClient = RaftComputersApiClient(RaftComputersNetworkApi(windowNetworkClient(scope))),
                scope = threadSendScope,
                logger = sharedInfoLogger("SlockComputers", "shell_computers"),
                ownerProvider = { computersOwner(scope) },
                // Typed (architecture review B, site 9): an unreadable session is not a sign-out.
                ownerBinding = { computersOwnerBinding(scope) },
                durableStore = computersDurableStore,
                serverRole = ::viewerServerRole,
            )
        }

    /**
     * The server runtime catalog (`GET servers/:id/runtimes`) of this shell scope: one repository,
     * so the create dialog, the Members page and the Computers pages share its per-server cache and
     * in-flight request.
     */
    internal fun serverRuntimeCatalogRepository(scope: RaftShellStoreScope): SharedServerRuntimeCatalogRepository =
        shellServerRuntimeCatalogRepositories.getOrPut(scope) {
            val shellAuthStore = windowAuthStore(scope)
            SharedServerRuntimeCatalogRepository(
                api = RaftServerRuntimeCatalogNetworkApi(windowNetworkClient(scope)),
                scope = threadSendScope,
                cache = ServerRuntimeCatalogCache(sharedPreferenceStore),
                scopeProvider = {
                    shellAuthStore.readSession()?.let { session ->
                        val environment = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
                        val account = session.user.id.trim()
                        if (environment.isBlank() || account.isBlank()) null else "$environment|$account"
                    }
                },
                logger = sharedInfoLogger("SlockRuntimeCatalog", "shared_server_runtime_catalog")
            )
        }

    /**
     * Makes [serverId]'s runtime catalog what its runtime labels read ([RaftRuntimeCatalogNames]):
     * its cached answer at once, then one Background request per server in this process
     * ([SharedServerRuntimeCatalogRepository.ensureLoaded]), through a shell showing that server
     * when there is one. For labels shown outside the pages that load the catalog themselves.
     */
    internal fun ensureServerRuntimeCatalog(serverId: String) {
        val clean = serverId.trim().takeIf { it.isNotBlank() } ?: return
        if (RaftRuntimeCatalogNames.catalog(clean)?.source == RuntimeCatalogSource.Server) return
        val repository = serverRuntimeCatalogRepository(scopesForServer(clean).firstOrNull() ?: RaftShellStoreScope.Legacy)
        threadSendScope.launch { repository.ensureLoaded(clean, DataRequestPriority.Background) }
    }

    /**
     * The server model-label catalog (`GET servers/:id/model-label-catalog`, slock #15780) of this
     * shell scope: shared by author rows, agent profiles, preview cards, and live-detect refreshes.
     */
    internal fun serverModelLabelCatalogRepository(scope: RaftShellStoreScope): SharedServerModelLabelCatalogRepository =
        shellServerModelLabelCatalogRepositories.getOrPut(scope) {
            SharedServerModelLabelCatalogRepository(
                api = RaftServerModelLabelCatalogNetworkApi(windowNetworkClient(scope)),
                scope = threadSendScope,
                logger = sharedInfoLogger("SlockModelLabelCatalog", "shared_server_model_label_catalog")
            )
        }

    override fun ensureServerModelLabelCatalog(serverId: String) {
        val clean = serverId.trim().takeIf { it.isNotBlank() } ?: return
        if (RaftModelLabelCatalogs.currentCatalog(clean) != null) return
        val repository = serverModelLabelCatalogRepository(scopesForServer(clean).firstOrNull() ?: RaftShellStoreScope.Legacy)
        threadSendScope.launch { repository.load(clean, DataRequestPriority.Background) }
    }

    override fun refreshServerModelLabelCatalogAfterLiveDetect(serverId: String) {
        val clean = serverId.trim().takeIf { it.isNotBlank() } ?: return
        val repository = serverModelLabelCatalogRepository(scopesForServer(clean).firstOrNull() ?: RaftShellStoreScope.Legacy)
        repository.refreshAfterLiveDetect(clean)
    }

    override fun currentLiveAgentActivity(serverId: ServerId, agentId: MemberId): AgentStatus? {
        val account = (accountBinding.value as? RaftAccountBinding.SignedIn)?.account ?: return null
        val owner = account.ownerFor(serverId.value) ?: return null
        val cleanAgentId = agentId.value.trim().takeIf { it.isNotEmpty() } ?: return null
        if (cleanAgentId in processMemberPresenceRegistry.carriedOverMemberIds(owner)) return null
        return processMemberPresenceRegistry.factFor(owner, cleanAgentId)?.agentStatus
    }

    fun createAgentFormStore(scope: RaftShellStoreScope): SharedCreateAgentFormStore =
        shellCreateAgentFormStores.getOrPut(scope) {
            val shellAuthStore = windowAuthStore(scope)
            val loginGeneration = authLoginGeneration(scope)
            val formLogger = sharedInfoLogger("SlockCreateAgentForm", "shared_create_agent_form_store")
            SharedCreateAgentFormStore(
                computersApiClient = RaftComputersApiClient(RaftComputersNetworkApi(windowNetworkClient(scope))),
                scope = threadSendScope,
                hostedRuntimeFlag = { serverId ->
                    serverFeatureFlags.isEnabled(serverId, ANTIPROTON_HOSTED_RUNTIME_FEATURE_FLAG_KEY)
                },
                canEditAgentsProvider = { serverId ->
                    val livePermissions =
                        (homeStores.get(scope)?.state?.value?.content as? SharedHomeContentState.Content)
                            ?.snapshot
                            ?.takeIf { it.server.id == serverId }
                            ?.server
                            ?.permissions
                    if (livePermissions != null) {
                        livePermissions.canManageSettings
                    } else {
                        shellAuthStore.readSession()
                            ?.servers
                            ?.firstOrNull { it.id == serverId.value }
                            ?.toServerSummary()
                            ?.permissions
                            ?.canManageSettings == true
                    }
                },
                canEditMachinesProvider = { serverId ->
                    val livePermissions =
                        (homeStores.get(scope)?.state?.value?.content as? SharedHomeContentState.Content)
                            ?.snapshot
                            ?.takeIf { it.server.id == serverId }
                            ?.server
                            ?.permissions
                    if (livePermissions != null) {
                        livePermissions.canManageMachines
                    } else {
                        shellAuthStore.readSession()
                            ?.servers
                            ?.firstOrNull { it.id == serverId.value }
                            ?.toServerSummary()
                            ?.permissions
                            ?.canManageMachines == true
                    }
                },
                ownerProvider = {
                    shellAuthStore.readSession()?.let { session ->
                        sharedCreateAgentFormOwner(
                            session = session,
                            environmentId = apiEnvironmentStore.current().apiBaseUrl,
                            loginGeneration = loginGeneration.current()
                        )
                    }
                },
                // Typed (architecture review B, site 9): an unreadable session is not a sign-out.
                ownerBinding = {
                    shellAuthStore.readAccountBinding { session ->
                        sharedCreateAgentFormOwner(
                            session = session,
                            environmentId = apiEnvironmentStore.current().apiBaseUrl,
                            loginGeneration = loginGeneration.current()
                        )
                    }
                },
                logger = formLogger,
                runtimeFormV2Loader = RuntimeFormV2Loader(
                    computers = RaftComputersNetworkApi(windowNetworkClient(scope)),
                    agents = RaftAgentsNetworkApi(windowNetworkClient(scope)),
                    logger = formLogger,
                    onLiveModelDetect = { sid -> serverModelLabelCatalogRepository(scope).refreshAfterLiveDetect(sid.value) }
                ),
                serverRuntimeCatalogs = serverRuntimeCatalogRepository(scope),
                lastConfigs = CreateAgentLastConfigRepository(sharedPreferenceStore)
            ).also { store ->
                (shellAuthStore as? RaftAuthSessionEventSource)?.let { events ->
                    shellCreateAgentFormOwnerJobs.getOrPut(scope) {
                        threadSendScope.launch {
                            events.authSessionEvents.collect { event ->
                                loginGeneration.onAuthSessionEvent(event)
                                store.reconcileOwner()
                            }
                        }
                    }
                }
            }
        }

    /**
     * Owns pending external navigation for one document/AppShell. Recreating the page must not
     * replay an already opened notification route, while closing the shell drops its queue.
     */
    fun windowNavigationCoordinator(scope: RaftShellStoreScope): SharedWindowNavigationCoordinator =
        shellNavigationCoordinators.getOrPut(scope) { SharedWindowNavigationCoordinator() }

    fun foregroundBannerStore(scope: RaftShellStoreScope): SharedForegroundBannerStore =
        shellForegroundBannerStores.getOrPut(scope) { SharedForegroundBannerStore(threadSendScope) }

    fun realtimeRoomLeaseRegistry(scope: RaftShellStoreScope): SharedRealtimeRoomLeaseRegistry =
        shellRealtimeRoomLeaseRegistries.getOrPut(scope) {
            SharedRealtimeRoomLeaseRegistry(
                shellInstanceId = scope.shellInstanceId,
                leaveAllowed = { serverId, roomId ->
                    realtimeRoomLeaveAllowed(conversationIdentityProvider(scope), serverId, roomId)
                },
                // Task #168: the socket stops receiving that room's frames; its offline-cache window must
                // not be appended onto any more.
                onLeave = canonicalMessageV2Canary::noteRoomLeft,
                // botiverse/slock #18418: keep the server's per-socket visible scopes list in sync so
                // heartbeat frames carry `scopeSeqs` for currently open conversations.
                onActiveRoomsChanged = { serverId, _ ->
                    postCombinedHeartbeatScopes(serverId)
                },
            )
        }

    private fun postCombinedHeartbeatScopes(serverId: String) {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty()) return
        val combined = linkedSetOf<String>()
        shellRealtimeRoomLeaseRegistries.entries().forEach { (_, registry) ->
            combined.addAll(registry.activeLeasedRoomIds(cleanServerId))
        }
        RaftRealtimeEvents(eventBus).postHeartbeatScopes(cleanServerId, combined.toList())
    }

    internal fun installSyncResumeRefreshHost() {
        build.raft.app.data.realtime.RealtimeSyncResumeRefresh.installHost(
            object : build.raft.app.data.realtime.SyncResumeRefreshHost {
                override fun isEnabled(serverId: String): Boolean {
                    val clean = serverId.trim().takeIf { it.isNotEmpty() } ?: return false
                    return serverFeatureFlags.isSyncResumeRefreshEnabled(ServerId(clean))
                }

                override fun snapshotHeldConversations(
                    serverId: String,
                ): List<build.raft.app.data.realtime.SyncResumeHeldConversation> {
                    val clean = serverId.trim()
                    if (clean.isEmpty()) return emptyList()
                    val visible = visibleConversationIds(clean)
                    val authContext = replyCacheAuthContext.value
                    val ownerScopeId =
                        authContext?.let { context ->
                            build.raft.app.sharedThreadTimelineOwnerScopeId(
                                environmentId = context.environmentId,
                                principalId = context.accountId,
                                serverId = clean,
                            )
                        }
                    return threadPayloadStore.snapshotHeldConversations(
                        serverId = clean,
                        visibleConversationIds = visible,
                        ownerScopeId = ownerScopeId,
                    )
                }

                override fun visibleConversationIds(serverId: String): Set<String> {
                    val clean = serverId.trim()
                    if (clean.isEmpty()) return emptySet()
                    val combined = linkedSetOf<String>()
                    shellRealtimeRoomLeaseRegistries.entries().forEach { (_, registry) ->
                        combined.addAll(registry.activeLeasedRoomIds(clean))
                    }
                    return combined
                }

                override fun holdLoadedConversationsForConnect(serverId: String, visibleConversationIds: Set<String>) {
                    threadPayloadStore.holdLoadedConversationsForConnect(serverId, visibleConversationIds)
                }

                override fun settleLoadedConversationsAfterResume(
                    serverId: String,
                    complete: Boolean,
                    coveredConversationIds: Set<String>?,
                ) {
                    threadPayloadStore.settleConnectInPlaceGapsAfterResume(
                        serverId = serverId,
                        complete = complete,
                        coveredConversationIds = coveredConversationIds,
                    )
                }

                override fun applyUpdatedRowsToCachedConversations(
                    serverId: String,
                    updated: List<build.raft.app.model.Message>,
                ) {
                    val clean = serverId.trim()
                    if (clean.isEmpty() || updated.isEmpty()) return
                    val currentUserId = replyCacheAuthContext.value?.accountId
                    val heldFacts =
                        if (isThreadMergeSyncCoreEnabled(clean)) {
                            build.raft.app.thread.ThreadHeldFactsMerge.SyncCore
                        } else {
                            build.raft.app.thread.ThreadHeldFactsMerge.Legacy
                        }
                    threadPayloadStore.applyUpdatedRowsToCachedConversations(
                        serverId = clean,
                        updated = updated,
                        currentUserId = currentUserId,
                        heldFacts = heldFacts,
                    )
                }

                override fun clearConnectInPlaceGapsForServer(serverId: String) {
                    threadPayloadStore.clearConnectInPlaceGapsForServer(serverId)
                }

                override fun clearAllConnectInPlaceGaps() {
                    threadPayloadStore.clearAllConnectInPlaceGaps()
                }
            }
        )
    }

    /**
     * "My assistant" per server for this shell (web `assistantClient.ts`): one read per person and
     * server whichever conversation asks, and the composer the assistant's otter lies on.
     */
    fun myAssistantStore(scope: RaftShellStoreScope): SharedMyAssistantStore =
        shellMyAssistantStores.getOrPut(scope) {
            SharedMyAssistantStore(
                api = RaftMyAssistantNetworkApi(windowNetworkClient(scope)),
                scope = threadSendScope,
                logger = sharedInfoLogger("SlockMyAssistant"),
                otterPrefs = assistantOtterPrefsStore,
            )
        }

    fun adaptiveWorkspaceStore(scope: RaftShellStoreScope): SharedAdaptiveWorkspaceStore =
        shellAdaptiveWorkspaceStores.getOrPut(scope) { SharedAdaptiveWorkspaceStore() }

    fun adaptiveScrollAnchorStore(scope: RaftShellStoreScope): SharedAdaptiveScrollAnchorStore =
        shellAdaptiveScrollAnchorStores.getOrPut(scope) { SharedAdaptiveScrollAnchorStore() }

    /** read_receipts_v0: other participants' read positions per scope, cached for this shell's owner. */
    fun peerReadReceiptStore(scope: RaftShellStoreScope): SharedPeerReadReceiptStore =
        shellPeerReadReceiptStores.getOrPut(scope) {
            SharedPeerReadReceiptStore(
                scope = threadSendScope,
                fetchHydrate = { owner, scopeId ->
                    fetchPeerReadReceiptHydrate(windowNetworkClient(scope), ServerId(owner.serverId), scopeId)
                },
                logger = sharedInfoLogger("SlockPeerReadReceipts", "peer_read_receipts"),
            )
        }

    /**
     * Agent typing line: who is about to post where, for this shell's selected server. Created by the
     * first conversation page and from then on fed by the shell's realtime owner whichever page is
     * open, as the web's socket bridge feeds its store.
     */
    fun agentTypingStore(scope: RaftShellStoreScope): SharedAgentTypingStore =
        shellAgentTypingStores.getOrPut(scope) {
            SharedAgentTypingStore(scope = threadSendScope, now = ::defaultNowMillis).also { store ->
                realtimeDomainEventOwner(scope).registerGuardedActiveThreadSink(
                    RealtimeGuardedActiveThreadSink { serverId, event -> store.consume(serverId, event) },
                )
            }
        }

    /**
     * Worker v1 conversation status line: tracks active Workers handling open thread/task
     * conversations for this shell, hydrated via `GET /conversations/worker-state` and updated via
     * `conversation:worker:state` only while `worker_v1` is ON for the server.
     */
    fun conversationWorkerStateStore(scope: RaftShellStoreScope): SharedConversationWorkerStateStore =
        shellConversationWorkerStateStores.getOrPut(scope) {
            SharedConversationWorkerStateStore(
                scope = threadSendScope,
                fetchStates = { serverId, target ->
                    fetchConversationWorkerState(windowNetworkClient(scope), serverId, target)
                },
                isEnabledForServer = { serverId ->
                    serverFeatureFlags.isWorkerV1Enabled(ServerId(serverId))
                },
                now = ::defaultNowMillis,
            ).also { store ->
                realtimeDomainEventOwner(scope).registerGuardedActiveThreadSink(
                    RealtimeGuardedActiveThreadSink { serverId, event -> store.consume(serverId, event) },
                )
            }
        }

    /**
     * Agent failed-turn notice & Retry (`failed_turn_notice`): tracks active failed turns for
     * open conversations, hydrated via `GET /channels/:id/failed-turns`, updated live via
     * `agent:turn_failed` / `agent:turn_failed_cleared`, with manual Retry and manager-only
     * diagnostic detail reads only while `failed_turn_notice` is ON for the server.
     */
    fun conversationFailedTurnStore(scope: RaftShellStoreScope): SharedConversationFailedTurnStore =
        shellConversationFailedTurnStores.getOrPut(scope) {
            SharedConversationFailedTurnStore(
                scope = threadSendScope,
                fetchNotices = { serverId, target ->
                    fetchConversationFailedTurns(windowNetworkClient(scope), serverId, target)
                },
                fetchDetail = { serverId, agentId, turnId ->
                    fetchAgentFailedTurnDetail(windowNetworkClient(scope), serverId, agentId, turnId)
                },
                dispatchRetry = { serverId, notice ->
                    retryAgentFailedTurn(windowNetworkClient(scope), serverId, notice)
                },
                dispatchDismiss = { serverId, notice ->
                    dismissAgentFailedTurn(windowNetworkClient(scope), serverId, notice)
                },
                isEnabledForServer = { serverId ->
                    serverFeatureFlags.isFailedTurnNoticeEnabled(ServerId(serverId))
                },
                isAutoResumeEnabledForServer = { serverId ->
                    serverFeatureFlags.isQuotaResetAutoResumeEnabled(ServerId(serverId))
                },
                // "Couldn't reply" never sits beside "1 agent working" (botiverse/slock#19729).
                onNewFailedTurn = { serverId, agentId ->
                    liveAgentActivity(scope).clearFailedAgent(serverId, agentId)
                },
                now = ::defaultNowMillis,
            ).also { store ->
                realtimeDomainEventOwner(scope).registerGuardedActiveThreadSink(
                    RealtimeGuardedActiveThreadSink { serverId, event -> store.consume(serverId, event) },
                )
            }
        }

    override fun createAuthDataSourceForCurrentEnvironment(
        avatarCacheNativeCache: RaftAvatarNativeCache
    ): SharedAuthDataSource =
        createSharedAuthDataSourceForCurrentEnvironment(
            apiEnvironmentStore = apiEnvironmentStore,
            authStore = authStore,
            avatarCacheRuntime = avatarCacheRuntime,
            avatarCacheNativeCache = avatarCacheNativeCache,
            serviceNoticeStore = serviceNoticeStore,
            serverSignOutRetry = serverSignOutRetry,
        )

    fun createAuthDataSourceForCurrentEnvironment(
        scope: RaftShellStoreScope,
        avatarCacheNativeCache: RaftAvatarNativeCache = UnsupportedRaftAvatarNativeCache
    ): SharedAuthDataSource =
        createSharedAuthDataSourceForCurrentEnvironment(
            apiEnvironmentStore = apiEnvironmentStore,
            authStore = windowAuthStore(scope),
            avatarCacheRuntime = avatarCacheRuntime,
            avatarCacheNativeCache = avatarCacheNativeCache,
            serviceNoticeStore = serviceNoticeStore,
            serverSignOutRetry = serverSignOutRetry,
        )

    fun markActiveAppShellPager(pagerId: String) {
        activeAppShellPagerOwner.markActive(pagerId)
    }

    fun isActiveAppShellPager(pagerId: String): Boolean =
        activeAppShellPagerOwner.isActive(pagerId)

    fun updateEventBus(nextEventBus: RaftEventBus, source: String) {
        eventBus.update(nextEventBus)
        authSessionEvents.updateEventBus(eventBus, source)
        authSessionClearLogger?.let(::installAuthSessionClearNotifyBridge)
    }

    fun getOrCreateHomeStore(
        scope: RaftShellStoreScope = RaftShellStoreScope.Legacy,
        dataSource: SharedHomeDataSource,
        loadSidebarOrder: suspend (ServerId) -> DataResult<SettingsServerSidebarOrderSnapshot> = { _ ->
            DataResult.Empty(EmptyReason.NoSettingsAvailable)
        },
        updateSidebarOrder: suspend (SettingsServerSidebarOrderUpdateRequest) -> DataResult<SettingsServerSidebarOrderSnapshot> = {
            DataResult.Empty(EmptyReason.NoSettingsAvailable)
        },
        loadServerOrder: suspend () -> DataResult<SettingsServerOrderSnapshot> = {
            DataResult.Empty(EmptyReason.NoSettingsAvailable)
        },
        updateServerOrder: suspend (SettingsServerOrderUpdateRequest) -> DataResult<SettingsServerOrderSnapshot> = {
            DataResult.Empty(EmptyReason.NoSettingsAvailable)
        },
        markChannelReadAll: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
            DataResult.Empty(EmptyReason.NoMessages)
        },
        markChannelUnread: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
            DataResult.Empty(EmptyReason.NoMessages)
        },
        markChannelUnreadForServer: (suspend (ServerId, ChannelId) -> DataResult<ReadReceiptResult>)? = null,
        markConversationReadAll: suspend (ChannelId) -> DataResult<ReadReceiptResult> = {
            DataResult.Empty(EmptyReason.NoMessages)
        },
        archiveChannel: suspend (ChannelId) -> DataResult<ChannelArchiveResult> = {
            DataResult.Empty(EmptyReason.NoChannels)
        },
        leaveChannel: suspend (ChannelId) -> DataResult<ChannelLeaveResult> = {
            DataResult.Empty(EmptyReason.NoChannels)
        },
        setChannelActivityMuted: suspend (ChannelId, Boolean) -> DataResult<ChannelActivityMuteSettings> = { _, _ ->
            DataResult.Empty(EmptyReason.NoChannels)
        },
        pinUpdateFailureCallback: (String) -> Unit = {},
        pinUpdateFailureWithTraceCallback: ((String, String?) -> Unit)? = null,
        diagnosticsLogger: (String) -> Unit = {}
    ): SharedHomeStore {
        homeStores.get(scope)?.let { store ->
            store.updateRuntimeIntegrations(
                dataSource = dataSource,
                diagnosticsLogger = diagnosticsLogger,
                loadSidebarOrder = loadSidebarOrder,
                updateSidebarOrder = updateSidebarOrder,
                loadServerOrder = loadServerOrder,
                updateServerOrder = updateServerOrder,
                markChannelReadAll = markChannelReadAll,
                markChannelUnread = markChannelUnread,
                markChannelUnreadForServer = markChannelUnreadForServer,
                markConversationReadAll = markConversationReadAll,
                archiveChannel = archiveChannel,
                leaveChannel = leaveChannel,
                setChannelActivityMuted = setChannelActivityMuted,
                readReceiptCoordinator = processReadReceiptCoordinator(),
                readReceiptOwnerFactory = ::readReceiptOwner,
                readStateV1Canary = processReadStateV1Canary,
                viewerStateWriteCoordinator = viewerStateWriteCoordinator,
                pinUpdateFailureCallback = pinUpdateFailureCallback,
                pinUpdateFailureWithTraceCallback = pinUpdateFailureWithTraceCallback,
                onConversationReadAllAcknowledged = ::publishConversationReadAllAck,
                onChannelLeft = { channelId -> publishChannelAccessLost(scope, channelId) }
            )
            return store
        }
        var createdNew = false
        val store =
            homeStores.getOrPut(scope) {
                createdNew = true
                SharedHomeStore(
                    authStore = windowAuthStore(scope),
                    dataSource = dataSource,
                    scope =
                        homeStoreScopes.getOrReplaceIf(scope, shouldReplace = { !it.isActive }) {
                            if (scope == RaftShellStoreScope.Legacy) homeStoreScope else RaftStoreThreading.newScope()
                        },
                diagnosticsLogger = diagnosticsLogger,
                syncReloads = syncReloadLedger,
                loadSidebarOrder = loadSidebarOrder,
                updateSidebarOrder = updateSidebarOrder,
                loadServerOrder = loadServerOrder,
                updateServerOrder = updateServerOrder,
                markChannelReadAll = markChannelReadAll,
                markChannelUnread = markChannelUnread,
                markChannelUnreadForServer = markChannelUnreadForServer,
                markConversationReadAll = markConversationReadAll,
                archiveChannel = archiveChannel,
                leaveChannel = leaveChannel,
                setChannelActivityMuted = setChannelActivityMuted,
                perReceiverStateVersionStore = PerReceiverStateVersionStore(sharedPreferenceStore),
                readReceiptCoordinator = processReadReceiptCoordinator(),
                readReceiptOwnerFactory = ::readReceiptOwner,
                readStateV1Canary = processReadStateV1Canary,
                viewerStateWriteCoordinator = viewerStateWriteCoordinator,
                pinUpdateFailureCallback = pinUpdateFailureCallback,
                pinUpdateFailureWithTraceCallback = pinUpdateFailureWithTraceCallback,
                onConversationReadAllAcknowledged = ::publishConversationReadAllAck,
                onChannelLeft = { channelId -> publishChannelAccessLost(scope, channelId) },
                selectedConversationSeen = { raftHostShowsContent(scope.shellInstanceId) },
                openSideThread = { adaptiveWorkspaceStore(scope).snapshot().openSideThreadMatch() },
                isAgentLoungeEnabled = { serverId ->
                    serverFeatureFlags.isEnabled(serverId, AGENT_LOUNGE_FEATURE_FLAG_KEY)
                },
                resolveExternalThreadParentChannelId = { serverId, threadChannelId ->
                    homeActivityStores.get(scope)?.state?.value
                        ?.takeIf { it.ownerServerId == serverId.value }
                        ?.items
                        ?.firstOrNull { it.threadChannelId?.value == threadChannelId }
                        ?.parentChannelId
                        ?.value
                        ?: tasksDataStore.parentChannelIdForTaskConversation(serverId.value, threadChannelId)
                },
                resolveParentMessageForThread = { serverId, parentChannelId, parentMessageId ->
                    threadPayloadStore.cachedParentMessageForActivity(serverId.value, parentChannelId, parentMessageId)?.first
                },
                fetchChannelThreadSummaries = { serverId, parentChannelId, parentMessageIds ->
                    fetchChannelThreadFollowedStates(
                        networkClient = windowNetworkClient(scope),
                        serverId = serverId,
                        parentChannelId = parentChannelId,
                        parentMessageIds = parentMessageIds,
                    )
                },
                // Identity first: the hint slice attaches to the durable content it restores.
                persistSlices = listOf(homeIdentityPersistSlice, homeRowHintPersistSlice),
                realtimeMachineNotificationDelayMillis = ::defaultRealtimeMachineNotificationDelayMillis,
                refreshServerRoleIfGuest = ::refreshServerRoleIfGuest,
                channelEntityStore = channelEntityStore,
                shouldSuppressCachedPersistRestore = { accountId, serverId ->
                    val environmentId = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
                    environmentId.isNotBlank() &&
                        accountReLoginReconciliationGate.isReconciliationRequired(
                            environmentId = environmentId,
                            serverId = serverId,
                            principalId = accountId,
                        )
                },
                onAuthoritativeHomeSnapshot = { accountId, snapshot ->
                    val environmentId = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
                    val context = replyCacheAuthContext.value
                    if (
                        environmentId.isNotBlank() &&
                        accountId.isNotBlank() &&
                        (context == null || (context.environmentId == environmentId && context.accountId == accountId))
                    ) {
                        val partition = DurablePartitionKey(
                            environmentId = environmentId,
                            serverId = snapshot.server.id.value,
                            principalId = accountId,
                            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
                        )
                        val evicted = threadDurableAccessEvictor.reconcileServerVisibleScopes(
                            partition = partition,
                            authoritativeVisibleScopeIds = snapshot.authoritativeVisibleScopeIds(),
                        )
                        accountReLoginReconciliationGate.markServerReconciled(
                            environmentId = environmentId,
                            serverId = snapshot.server.id.value,
                            principalId = accountId,
                        )
                        if (evicted.isNotEmpty()) {
                            val ownerScopeId = context?.let {
                                listOf(it.environmentId, it.accountId, snapshot.server.id.value, it.authorityGeneration.toString())
                                    .joinToString("\u001f")
                            }
                            evicted.forEach { evictedScope ->
                                if (ownerScopeId != null) {
                                    threadPayloadStore.evictConversation(
                                        serverId = snapshot.server.id.value,
                                        threadId = evictedScope.scopeId,
                                        ownerScopeId = ownerScopeId,
                                    )
                                }
                            }
                        }
                    }
                },
                conversationIdentityPublicationSink = publication@{ publication ->
                    // Capture the authority in the same synchronous turn as the Home state that
                    // produced this candidate. Looking it up later in a launched coroutine could
                    // re-endorse an old same-account row with a successor auth revision.
                    val environmentId = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
                    val context = replyCacheAuthContext.value
                    if (context == null) {
                        // Data-layer plan step 4: a cold start restores Home's durable rows before
                        // the auth binding exists. Home will not send the same rows again, so stage
                        // them; the binding follower applies them to the matching account only.
                        val hub = conversationIdentityHub(scope)
                        hub.stagePendingCandidate(
                            environmentId = environmentId,
                            accountId = publication.accountId,
                            serverId = publication.serverId.value,
                            revision = publication.revision,
                            next = publication.state,
                        )
                        // The binding may have landed between the read above and the stage.
                        replyCacheAuthContext.value?.let { bound -> hub.applyPendingCandidatesFor(bound) }
                        return@publication
                    }
                    if (
                        environmentId != context.environmentId ||
                        publication.accountId != context.accountId
                    ) {
                        return@publication
                    }
                    conversationIdentityHub(scope).publishCandidate(
                        authority =
                            SharedConversationIdentityAuthority(
                                environmentId = environmentId,
                                accountId = context.accountId,
                                serverId = publication.serverId.value,
                                authGeneration = context.authorityGeneration,
                            ),
                        revision = publication.revision,
                        next = publication.state,
                    )
                },
                recoverScope = { owner ->
                    if (scope == RaftShellStoreScope.Legacy) {
                        homeStoreScope.takeIf { it.isActive }
                    } else {
                        recoverOwnedShellStoreScope(
                            scope = scope,
                            owner = owner,
                            stores = homeStores,
                            scopes = homeStoreScopes,
                            newScope = { RaftStoreThreading.newScope() },
                        )
                    }
                },
            )
        }
        if (createdNew) {
            store.followAppLifecycle(RaftStaleReadRecoverySignals.foreground)
        }
        return store
    }

    /** The Activity store already created for [scope], or null; never creates one. */
    fun homeActivityStoreOrNull(scope: RaftShellStoreScope): SharedActivityStore? = homeActivityStores.get(scope)

    fun getOrCreateHomeActivityStore(
        scope: RaftShellStoreScope = RaftShellStoreScope.Legacy,
        inboxRepository: InboxRepository,
        readReceiptRepository: ReadReceiptRepository,
        conversationRepository: ConversationRepository,
        memberRepository: MemberRepository? = null,
        channelRepository: ChannelRepository? = null,
        prewarmReplyThread: (suspend (ActivityReplyThreadPrewarmMarker) -> DataResult<Unit>)? = null,
        replyThreadContentCached: (suspend (ActivityReplyThreadPrewarmMarker) -> Boolean)? = null,
        onUnreadCountsChanged: (() -> Unit)? = null,
        diagnosticsLogger: ((String) -> Unit)? = null
    ): SharedActivityStore {
        homeActivityStores.get(scope)
            ?.also { store ->
                store.updateRuntimeIntegrations(
                    authStore = windowAuthStore(scope),
                    inboxRepository = inboxRepository,
                    readReceiptRepository = readReceiptRepository,
                    conversationRepository = conversationRepository,
                    memberRepository = memberRepository,
                    serverMembersStore = serverMembersStore(scope),
                    tasksDataStore = tasksDataStore,
                    channelRepository = channelRepository,
                    persistSlices = listOf(activityPersistSlice),
                    readReceiptCoordinator = processReadReceiptCoordinator(),
                    readReceiptOwnerFactory = ::readReceiptOwner,
                    readStateV1Canary = processReadStateV1Canary,
                    viewerStateWriteCoordinator = viewerStateWriteCoordinator,
                    prewarmReplyThread = prewarmReplyThread,
                    replyThreadContentCached = replyThreadContentCached,
                    replyThreadFreshnessLedger = threadPayloadStore.freshnessLedger,
                    foregroundLoadGate = threadPayloadStore.foregroundLoadGate,
                    prewarmRateLimitPause = threadPayloadStore.prewarmRateLimitPause,
                    onUnreadCountsChanged = onUnreadCountsChanged,
                    onThreadUnfollowProjection = { intent -> homeStores.get(scope)?.dispatch(intent) },
                    onThreadFollowProjection = {},
                    onSummaryFact = ::submitActivitySummaryFact,
                    onSummaryInvalidated = activityUnreadSummaryStore::submitInvalidation,
                    diagnosticsLogger = diagnosticsLogger
                )
                return store
            }
        return homeActivityStores.getOrPut(scope) {
            SharedActivityStore(
                authStore = windowAuthStore(scope),
                inboxRepository = inboxRepository,
                readReceiptRepository = readReceiptRepository,
                conversationRepository = conversationRepository,
                memberRepository = memberRepository,
                serverMembersStore = serverMembersStore(scope),
                tasksDataStore = tasksDataStore,
                channelRepository = channelRepository,
                perReceiverStateVersionStore = PerReceiverStateVersionStore(sharedPreferenceStore),
                readReceiptCoordinator = processReadReceiptCoordinator(),
                readReceiptOwnerFactory = ::readReceiptOwner,
                readStateV1Canary = processReadStateV1Canary,
                persistSlices = listOf(activityPersistSlice),
                filterPreferences = ActivityFilterPreferenceRepository(sharedPreferenceStore),
                prewarmReplyThread = prewarmReplyThread ?: { DataResult.Empty(EmptyReason.NoMessages) },
                replyThreadContentCached = replyThreadContentCached ?: { false },
                replyThreadFreshnessLedger = threadPayloadStore.freshnessLedger,
                foregroundLoadGate = threadPayloadStore.foregroundLoadGate,
                prewarmRateLimitPause = threadPayloadStore.prewarmRateLimitPause,
                apiEnvironmentId = { apiEnvironmentStore.current().apiBaseUrl },
                onUnreadCountsChanged = onUnreadCountsChanged ?: {},
                onThreadUnfollowProjection = { intent -> homeStores.get(scope)?.dispatch(intent) },
                onThreadFollowProjection = {},
                viewerStateWriteCoordinator = viewerStateWriteCoordinator,
                onSummaryFact = ::submitActivitySummaryFact,
                onSummaryInvalidated = activityUnreadSummaryStore::submitInvalidation,
                onBadgeReleased = { serverId ->
                    activityUnreadSummaryStore.refresh(ServerId(serverId), reason = ActivityBadgeReleasedSummaryReason)
                },
                activityObjectsRepository = NetworkActivityObjectsRepository(windowNetworkClient(scope)),
                activityPinsStore = activityPinsStore,
                isActivityPinsEnabled = { sid -> serverFeatureFlags.isActivityPinsEnabled(ServerId(sid)) },
                hiddenRealtimeBackgroundRefreshIntervalMillis = ActivityHiddenRealtimeBackgroundRefreshIntervalMillis,
                syncReloads = syncReloadLedger,
                inboxInPlaceEnabled = ::inboxInPlaceEnabled,
                conversationsReadOnSight = raftConversationReadOnSight::readingChannels,
                subscribeReadOnSightLeft = raftConversationReadOnSight::addLeftListener,
                readOnSightThrough = raftConversationReadOnSight::readThrough,
                inPlaceCheckSink = RaftClientTraceEvents::emitInPlaceCheck,
                listRowLoweredSink = RaftClientTraceEvents::emitListRowLowered,
                activityDoneTraceSink = RaftClientTraceEvents::emitActivityDoneTrace,
                activityReadAllTraceSink = RaftClientTraceEvents::emitActivityReadAllSettled,
                jointRemoteReadSink = RaftClientTraceEvents::emitJointRemoteRead,
                listRecoverySink = RaftClientTraceEvents::emitListRecovery,
                listRecoverySampleRate = { serverId ->
                    resolveActiveServerTraceSampleRate(serverId, ActivityListRecoveryTraceName, TRACE_SAMPLE_ERROR_DEFAULT_RATE)
                },
                inboxRowPositionEnabled = ::inboxRowPositionEnabled,
                peopleActivityRowsEnabled = { serverId -> serverFeatureFlags.isPeopleActivityRowsEnabled(ServerId(serverId)) },
                activityReplyLineEnabled = ::activityReplyLineEnabled,
                onSyncPullHint = ::requestRealtimeSyncPull,
                syncInboxRowsEnabled = ::syncInboxRowsEnabled,
                knownThreadContext = { serverId, threadChannelId, parentMessageId, parentChannelId ->
                    knownThreadContextForActivity(scope, serverId, threadChannelId, parentMessageId, parentChannelId)
                },
                unreadFlipSink = RaftClientTraceEvents::emitActivityUnreadStateFlipped,
                taskWaitingOnYouEnabled = ::taskWaitingOnYouEnabled,
                onIngestActivityPreviews = ::ingestActivityPreviewsAsync,
                scope =
                    homeActivityStoreScopes.getOrReplaceIf(scope, shouldReplace = { !it.isActive }) {
                        if (scope == RaftShellStoreScope.Legacy) homeActivityStoreScope else RaftStoreThreading.newScope()
                    },
                diagnosticsLogger = diagnosticsLogger ?: {},
                channelEntityStore = channelEntityStore,
            )
        }
    }

    /**
     * A Home "Mark All as Read" ack reaches Activity the way the server's read-state push does: the
     * Activity unread summary is invalidated and each Activity store applies the versioned scopes
     * (web `markConversationRead` -> `applyReadStateUpdate`).
     */
    /**
     * The user no longer has [channelId] (left it, deleted or disconnected it): Activity's Unread
     * keeps rows read this visit, and a channel the user no longer has must not stay. Channel
     * settings and the Home row menu's Leave both hand off here.
     */
    fun publishChannelAccessLost(scope: RaftShellStoreScope, channelId: ChannelId) {
        homeActivityStoreOrNull(scope)?.dispatch(SharedActivityIntent.ChannelAccessLost(setOf(channelId.value)))
    }

    /**
     * Central process-level channel metadata SSOT applier invoked from all three authoritative
     * sources:
     * 1) live `channel:updated` realtime events carrying `name` / `description` / `type` / `visitorVisible`,
     * 2) own mobile channel settings mutations (profile save, visibility change, visitor visibility toggle),
     * 3) incremental sync `GET /api/sync/changes` `channel` upsert rows.
     *
     * Updates Home + server drawer, IdentityHub (canonical + candidate + pending) + StoredConversationDetails,
     * cached & open Thread payloads, Activity + Activity Pins, Tasks + offline lists, Artifacts Home
     * cache + summary cache, Saved/Search + offline list, and Channel Settings cache atomically.
     */
    internal fun applyChannelMetadataUpdated(
        serverId: ServerId,
        channelId: ChannelId,
        name: String? = null,
        description: String? = null,
        updateDescription: Boolean = false,
        channelType: String? = null,
        guestVisible: Boolean? = null,
        archived: Boolean? = null,
        hasAnnouncement: Boolean? = null,
    ) {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanChannelId = channelId.value.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanName = name?.trim()?.removePrefix("#")?.trim()?.takeIf { it.isNotEmpty() }
        val cleanDescription = description?.trim()?.takeIf { it.isNotEmpty() }
        val cleanType = channelType.normalizedNonDmChannelTypeOrNull()
        val normalizedServerId = ServerId(cleanServerId)
        val normalizedChannelId = ChannelId(cleanChannelId)
        channelEntityStore.applyPatch(
            serverId = normalizedServerId,
            channelId = normalizedChannelId,
            patch =
                ChannelEntityPatch(
                    name = cleanName,
                    description = cleanDescription,
                    updateDescription = updateDescription,
                    channelType = cleanType,
                    visitorVisible = guestVisible,
                    archived = archived,
                    hasAnnouncement = hasAnnouncement,
                ),
        )
        if (cleanName == null && !updateDescription && cleanType == null && guestVisible == null) return
        val oldName =
            if (cleanName != null) {
                homeStores.entries().firstNotNullOfOrNull { (_, store) ->
                    store.snapshotFor(normalizedServerId)?.channels?.firstOrNull { it.channelId == normalizedChannelId }?.name
                } ?: shellConversationIdentityHubs.entries().firstNotNullOfOrNull { (_, hub) ->
                    hub.resolveProjection(normalizedServerId, cleanChannelId)?.title
                }
            } else {
                null
            }
        _channelMetadataUpdatedEvents.tryEmit(
            ChannelMetadataUpdatedEvent(
                serverId = normalizedServerId,
                channelId = normalizedChannelId,
                name = cleanName,
                oldName = oldName,
                description = cleanDescription,
                updateDescription = updateDescription,
                channelType = cleanType,
                guestVisible = guestVisible,
            )
        )
        if (cleanName != null) {
            _channelRenamedEvents.tryEmit(
                ChannelRenamedEvent(
                    serverId = normalizedServerId,
                    channelId = normalizedChannelId,
                    name = cleanName,
                    oldName = oldName,
                    description = cleanDescription,
                    updateDescription = updateDescription,
                )
            )
        }
        val homeIntent =
            SharedHomeIntent.ChannelProfileUpdated(
                channelId = normalizedChannelId,
                name = cleanName,
                description = cleanDescription,
                serverId = normalizedServerId,
                updateDescription = updateDescription,
                channelType = cleanType,
                guestVisible = guestVisible,
            )
        homeStores.entries().forEach { (shellScope, store) ->
            runOnStoreScope(homeStoreScopes.get(shellScope)) {
                store.dispatch(homeIntent)
            }
        }
        shellConversationIdentityHubs.entries().forEach { (_, hub) ->
            hub.patchChannelProfile(
                serverId = normalizedServerId,
                channelId = normalizedChannelId,
                name = cleanName,
                description = cleanDescription,
                updateDescription = updateDescription,
                channelType = cleanType,
                guestVisible = guestVisible,
            )
        }
        threadPayloadStore.applyChannelMetadataUpdated(
            serverId = cleanServerId,
            channelId = cleanChannelId,
            name = cleanName,
            description = cleanDescription,
            updateDescription = updateDescription,
            channelType = cleanType,
        )
        if (cleanName != null || cleanType != null) {
            homeActivityStores.entries().forEach { (_, store) ->
                store.applyChannelMetadataUpdated(normalizedServerId, normalizedChannelId, newName = cleanName, channelType = cleanType)
            }
            activityPinsStore.applyChannelMetadataUpdated(normalizedServerId, normalizedChannelId, newName = cleanName, channelType = cleanType)
            tasksDataStore.applyChannelMetadataUpdated(normalizedServerId, normalizedChannelId, newName = cleanName, channelType = cleanType)
            artifactsHomeSnapshotCache.applyChannelMetadataUpdated(normalizedServerId, normalizedChannelId, newName = cleanName, channelType = cleanType)
            if (artifactSummaryStoreLazy.isInitialized()) {
                artifactSummaryStore.applyChannelMetadataUpdated(normalizedServerId, normalizedChannelId, newName = cleanName, channelType = cleanType)
            }
            syncHomeSearchSavedStores(cleanServerId).forEach { store ->
                store.applyChannelMetadataUpdated(normalizedServerId, normalizedChannelId, newName = cleanName, channelType = cleanType)
            }
            homeSavedStateCache.applyChannelMetadataUpdatedInMemory(cleanServerId, normalizedChannelId, newName = cleanName, channelType = cleanType)
        }
        channelSettingsSnapshotCache.applyChannelMetadataUpdated(
            serverId = normalizedServerId,
            channelId = normalizedChannelId,
            name = cleanName,
            description = cleanDescription,
            updateDescription = updateDescription,
            channelType = cleanType,
            guestVisible = guestVisible,
        )
        val accountId = currentAccountBindingOrNull()?.second ?: authStore.readCommittedSessionSnapshot()?.user?.id
        val environmentId = apiEnvironmentStore.current().apiBaseUrl
        if (!accountId.isNullOrBlank()) {
            threadSendScope.launch {
                runCatchingPreservingCancellation {
                    storedConversationDetails.update(
                        owner =
                            StoredConversationDetailOwner(
                                environmentId = environmentId,
                                accountId = accountId,
                                serverId = cleanServerId,
                            ),
                        channelId = cleanChannelId,
                    ) { summary ->
                        if (summary.kind == ConversationKind.DirectMessage || summary.channelType == "dm") {
                            summary
                        } else {
                            val nextName = cleanName ?: summary.name
                            val nextSubtitle = if (updateDescription) cleanDescription else summary.subtitle
                            val nextType = cleanType ?: summary.channelType
                            val nextKind =
                                when (cleanType) {
                                    "joint" -> ConversationKind.Joint
                                    "channel",
                                    "private" -> ConversationKind.Channel
                                    else -> summary.kind
                                }
                            val nextGuestVisible =
                                when {
                                    guestVisible != null -> guestVisible
                                    cleanType == "private" && !nextName.removePrefix("#").equals("all", ignoreCase = true) -> false
                                    else -> summary.guestVisible
                                }
                            if (
                                summary.name == nextName &&
                                summary.subtitle == nextSubtitle &&
                                summary.channelType == nextType &&
                                summary.kind == nextKind &&
                                summary.guestVisible == nextGuestVisible
                            ) {
                                summary
                            } else {
                                summary.copy(
                                    name = nextName,
                                    subtitle = nextSubtitle,
                                    channelType = nextType,
                                    kind = nextKind,
                                    guestVisible = nextGuestVisible,
                                )
                            }
                        }
                    }
                }
                if (cleanName != null || cleanType != null) {
                    runCatchingPreservingCancellation {
                        homeSavedStateCache.applyChannelMetadataUpdatedOnDisk(
                            cleanServerId,
                            accountId,
                            normalizedChannelId,
                            newName = cleanName,
                            channelType = cleanType,
                        )
                    }
                }
                runCatchingPreservingCancellation {
                    channelSettingsSnapshotCache.applyChannelMetadataUpdatedOnDisk(
                        accountId = accountId,
                        serverId = normalizedServerId,
                        channelId = normalizedChannelId,
                        name = cleanName,
                        description = cleanDescription,
                        updateDescription = updateDescription,
                        channelType = cleanType,
                        guestVisible = guestVisible,
                    )
                }
            }
        }
    }

    /**
     * Central process-level channel rename applier delegating to [applyChannelMetadataUpdated].
     */
    internal fun applyChannelRenamed(
        serverId: ServerId,
        channelId: ChannelId,
        name: String,
        description: String? = null,
        updateDescription: Boolean = false,
    ) = applyChannelMetadataUpdated(
        serverId = serverId,
        channelId = channelId,
        name = name,
        description = description,
        updateDescription = updateDescription,
    )

    private fun onTaskUpdatedRealtimeEvent(serverId: String, previous: TaskSummary?, task: TaskSummary) {
        homeActivityStores.entries().forEach { (shellScope, store) ->
            runOnStoreScope(homeActivityStoreScopes.get(shellScope)) {
                store.dispatch(
                    SharedActivityIntent.ReconcileTaskWaiting(
                        serverId = serverId,
                        task = task,
                        previous = previous,
                    )
                )
            }
        }
    }

    /**
     * Resolves a local task conversation channel ID to its canonical [TaskId] for read-clearing
     * (`#proj-mobile:#576`): consults `followedTaskUnreadStore` (which has all unread followed task
     * entries plus joint-channel local conversation mappings) first, then falls back to Activity's
     * currently loaded rows.
     */
    internal fun resolveTaskIdForConversation(serverId: String, conversationId: ChannelId): TaskId? =
        followedTaskUnreadStore.taskIdForConversation(serverId, conversationId)
            ?: homeActivityStores.entries().firstNotNullOfOrNull { (_, store) ->
                store.state.value
                    .takeIf { it.ownerServerId == serverId }
                    ?.items
                    ?.firstOrNull { it.isTaskConversation && it.threadChannelId == conversationId }
                    ?.taskConversation
                    ?.taskId
            }

    private fun publishConversationReadAllAck(accountId: String, event: PerReceiverReadStateChanged) {
        val serverId = event.serverId?.value ?: return
        val writeOwner =
            SyncCoreLocalWriteOwner.orNull(
                environmentId = currentLocalWriteEnvironmentId(),
                serverId = serverId,
                principalId = accountId,
            ) ?: return
        if (event.scopes.isEmpty()) {
            activityUnreadSummaryStore.invalidate(
                readReceiptOwner(serverId, accountId).toProcessActivityUnreadOwner(),
                reason = "conversation_read_all",
            )
            homeActivityStores.entries().forEach { (shellScope, store) ->
                runOnStoreScope(homeActivityStoreScopes.get(shellScope)) {
                    store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(event))
                }
            }
            return
        }
        event.scopes.forEachIndexed { index, scope ->
            viewerStateWriteCoordinator.publish(
                SyncCoreViewerStateWrite.ReadAcknowledged(
                    owner = writeOwner,
                    channelId = scope.scopeId,
                    succeeded = true,
                    readStateVersion = scope.readStateVersion,
                    maxReadSeq = scope.maxReadSeq,
                    readStateEvent = if (index == 0) event else null,
                    invalidateReason = if (index == 0) "conversation_read_all" else "",
                )
            )
        }
    }

    fun processReadReceiptCoordinator(): ReadReceiptCoordinator =
        synchronized(processReadReceiptLock) {
            processReadReceiptCoordinator
                ?: createProcessReadReceiptCoordinator().also { coordinator ->
                    processReadReceiptCoordinator = coordinator
                }
        }

    private fun createProcessReadReceiptCoordinator(): ReadReceiptCoordinator {
        val repository =
            RealReadReceiptRepository(
                sessionStore = authStore,
                networkClient = networkClient,
                logger = sharedInfoLogger("SlockReadReceipt", "process_read_receipt")
            )
        return ReadReceiptCoordinator(
            scope = threadSendScope,
            repository = repository,
            requestRunner = { request, _ ->
                val serverId = ServerId(request.owner.serverId)
                val ownerRepository = processReadReceiptRepository(request.owner)
                when (request) {
                    is ReadReceiptRequest.ToSeq ->
                        ownerRepository.markChannelReadToSeq(serverId, request.channelId, request.seq)
                    is ReadReceiptRequest.All ->
                        ownerRepository.markChannelReadAll(serverId, request.channelId)
                }
            },
            ownerValidator = { owner ->
                val session = authStore.readSession()
                apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/') == owner.environmentId &&
                    session != null &&
                    session.user.id == owner.accountId &&
                    session.servers.any { server -> server.id == owner.serverId }
            },
            pendingStore = readReceiptPendingStore,
            replayFrontierLoader = { owner ->
                processReadReceiptRepository(owner).loadFreshReadFrontiers(ServerId(owner.serverId))
            },
            onReplayDropped = { _, _ ->
                // Home was showing that read: the server's count comes back now.
                homeStores.entries().forEach { (shellScope, store) ->
                    runOnStoreScope(homeStoreScopes.get(shellScope)) { store.dispatch(SharedHomeIntent.Refresh) }
                }
            },
            ownerAccessLost = { owner ->
                val session = authStore.readSession()
                apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/') == owner.environmentId &&
                    session != null &&
                    session.user.id == owner.accountId &&
                    session.servers.isNotEmpty() &&
                    session.servers.none { server -> server.id == owner.serverId }
            },
            onPrediction = { prediction ->
                SyncCoreLocalWriteOwner.orNull(
                    environmentId = prediction.owner.environmentId,
                    serverId = prediction.owner.serverId,
                    principalId = prediction.owner.accountId,
                )?.let { writeOwner ->
                    viewerStateWriteCoordinator.publish(
                        SyncCoreViewerStateWrite.ReadPredicted(
                            owner = writeOwner,
                            channelId = prediction.channelId,
                            prediction = prediction,
                        )
                    )
                }
            },
            onResult = { request, result ->
                val content = result as? DataResult.Content
                SyncCoreLocalWriteOwner.orNull(
                    environmentId = request.owner.environmentId,
                    serverId = request.owner.serverId,
                    principalId = request.owner.accountId,
                )?.let { writeOwner ->
                    viewerStateWriteCoordinator.publish(
                        SyncCoreViewerStateWrite.ReadAcknowledged(
                            owner = writeOwner,
                            channelId = request.channelId,
                            request = request,
                            succeeded = result.isReadReceiptSuccess(),
                            readStateVersion = content?.data?.readStateVersion,
                            maxReadSeq = content?.data?.maxReadSeq,
                            readSeq = content?.data?.readSeq,
                            invalidateReason = "read_result:${request.revision}",
                        )
                    )
                }
                sharedInfoLogger("SlockReadReceipt", "process_read_receipt")(
                    "result owner=${request.owner.serverId}:${request.owner.accountId} " +
                        "channelId=${request.channelId.value} revision=${request.revision} " +
                        "result=${result::class.simpleName.orEmpty()}"
                )
            },
            onOwnerRevoked = { owner ->
                processReadStateV1Canary.revoke(owner.toReadStateV1ProductionOwner())
            },
            onFailure = { request, result ->
                SyncCoreLocalWriteOwner.orNull(
                    environmentId = request.owner.environmentId,
                    serverId = request.owner.serverId,
                    principalId = request.owner.accountId,
                )?.let { writeOwner ->
                    viewerStateWriteCoordinator.publish(
                        SyncCoreViewerStateWrite.ReadFailed(
                            owner = writeOwner,
                            channelId = request.channelId,
                            request = request,
                        )
                    )
                }
                sharedWarnLogger("SlockReadReceipt", "process_read_receipt")(
                    "failure owner=${request.owner.serverId}:${request.owner.accountId} " +
                        "channelId=${request.channelId.value} revision=${request.revision} " +
                        "result=${result::class.simpleName.orEmpty()}"
                )
            }
        )
    }

    /**
     * The read-receipt coordinator reports predictions/failures on its caller's thread (the thread
     * store's page scope: Kuikly's context thread before, the main thread under CMP). Home and
     * activity stores apply those intents synchronously, so hop onto the store's own scope (the
     * serial store dispatcher in production) instead of writing their state from that thread. The
     * serial dispatcher runs tasks in order, so a prediction still lands before its failure.
     */
    private fun runOnStoreScope(storeScope: CoroutineScope?, block: () -> Unit) {
        if (storeScope == null) block() else storeScope.launch { block() }
    }

    private fun processReadReceiptRepository(owner: ReadReceiptOwner): RealReadReceiptRepository =
        synchronized(processReadReceiptLock) {
            processReadReceiptRepositories.getOrPut(owner) {
                val ownerSessionStore = ReadReceiptOwnerAuthSessionStore(authStore, owner)
                RealReadReceiptRepository(
                    sessionStore = ownerSessionStore,
                    networkClient = ownerScopedNetworkClientFactory(ownerSessionStore, owner.environmentId),
                    logger = sharedInfoLogger("SlockReadReceipt", "process_read_receipt")
                )
            }
        }

    private suspend fun currentProcessReadReceiptOwners(): Set<ReadReceiptOwner> {
        val session = authStore.readSession() ?: return emptySet()
        val environmentId = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
        return session.servers.mapTo(linkedSetOf()) { server ->
            ReadReceiptOwner(environmentId, session.user.id, server.id)
        }
    }

    private fun visibleOrActiveProcessReadReceiptOwners(): Set<ReadReceiptOwner> =
        synchronized(processReadReceiptLock) { processReadReceiptRepositories.keys.toSet() } +
            listOfNotNull(processReadStateV1Canary.selectedOwner()?.toReadReceiptOwner())

    private fun revokeProcessReadReceiptOwner(owner: ReadReceiptOwner) {
        val coordinator = synchronized(processReadReceiptLock) {
            processReadReceiptRepositories.remove(owner)
            processReadReceiptCoordinator
        }
        if (coordinator != null) {
            coordinator.revoke(owner)
        } else {
            processReadStateV1Canary.revoke(owner.toReadStateV1ProductionOwner())
        }
    }

    internal fun hardClearProcessReadReceiptCoreForTeardown(): Boolean {
        if (homeStores.entries().isNotEmpty() || homeActivityStores.entries().isNotEmpty()) return false
        val coordinator =
            synchronized(processReadReceiptLock) {
                processReadReceiptRepositories.clear()
                processReadReceiptCoordinator
            }
        coordinator?.clear()
        processReadStateV1Canary.clear()
        return true
    }

    fun readReceiptOwner(
        serverId: String,
        accountId: String
    ): ReadReceiptOwner =
        ReadReceiptOwner(
            environmentId = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/'),
            accountId = accountId.trim(),
            serverId = serverId.trim()
        )

    private suspend fun clearActiveShellServerSelections() {
        reconcileOrClearActiveShellServerSelections(
            authStore = authStore,
            selectedServerStores = selectedServerStores,
        )
    }

    fun releaseShellStoreScope(scope: RaftShellStoreScope) {
        if (scope == RaftShellStoreScope.Legacy) return
        shellRealtimeRoomLeaseRegistries.remove(scope)?.clear()?.let { transitions ->
            RaftRealtimeEvents(eventBus).applyRoomTransitions(transitions)
        }
        shellAdaptiveWorkspaceStores.remove(scope)?.clear()
        realtimeAuthorityRegistrations.remove(scope)?.let { registrationId ->
            threadSendScope.launch {
                val released =
                    realtimeAuthorityProvider.releaseScope(scope.shellInstanceId, registrationId)
                // Evidence line for the subscription-holding audit: emitted at the point the
                // authority registry actually cleared the lease, not at call time. A missing
                // registration (already dead or never registered) reports result=missed.
                runCatching {
                    sharedInfoLogger("RealtimeAuthority", "realtime_authority")(
                        "realtime_authority_release result=${if (released) "ok" else "missed"} " +
                            "scope=${scope.shellInstanceId}"
                    )
                }
            }
        }
        selectedServerStores.get(scope)?.dispose()
        val (removedHomeStore, removedHomeScope) =
            releaseOwnedShellStoreScope(scope, homeStores, homeStoreScopes)
        removedHomeStore?.clear()
        removedHomeScope?.cancel()
        val (removedActivityStore, removedActivityScope) =
            releaseOwnedShellStoreScope(scope, homeActivityStores, homeActivityStoreScopes)
        removedActivityStore?.clear()
        removedActivityScope?.cancel()
        synchronized(homeSearchSavedStoresLock) {
            homeSearchSavedStores.remove(scope)
        }
        runCatching {
            sharedInfoLogger("SlockSharedStore", "shell_scope")(
                "shell_store_scope_released shell=${scope.shellInstanceId} " +
                    "hadHomeStore=${removedHomeStore != null} hadHomeScope=${removedHomeScope != null} " +
                    "hadActivityStore=${removedActivityStore != null} hadActivityScope=${removedActivityScope != null}"
            )
        }
        shellNetworkClients.remove(scope)
        conversationServerBindings.remove(scope)
        shellAuthStores.remove(scope)
        liveAgentActivityStores.remove(scope)
        shellServerMembersStores.remove(scope)?.let { store ->
            store.clearScopedReadCaches()
            store.dispose()
        }
        shellRealtimeDomainEventOwners.remove(scope)
        shellPeerReadReceiptStores.remove(scope)?.dispatch(PeerReadReceiptIntent.BindOwner(null))
        shellAgentTypingStores.remove(scope)?.close()
        shellConversationWorkerStateStores.remove(scope)?.close()
        shellConversationFailedTurnStores.remove(scope)?.close()
        shellAgentDetailStores.remove(scope)
        shellComputersStores.remove(scope)?.dispatch(SharedComputersIntent.Clear)
        shellRuntimeAccountUsageStores.remove(scope)?.clearSync()
        shellChannelAnnouncementStores.remove(scope)?.dispatch(ChannelAnnouncementIntent.Reset)
        shellAgentMigrationReadHubs.remove(scope)?.clear()
        shellChannelConversionStores.remove(scope)?.dispatch(ChannelConversionIntent.Reset)
        shellMyAssistantStores.remove(scope)
        shellComputersRackToolbarStores.remove(scope)
        shellCreateAgentFormOwnerJobs.remove(scope)?.cancel()
        shellAuthLoginGenerationJobs.remove(scope)?.cancel()
        shellAuthLoginGenerations.remove(scope)
        shellCreateAgentFormStores.remove(scope)
        shellServerRuntimeCatalogRepositories.remove(scope)
        shellServerModelLabelCatalogRepositories.remove(scope)
        shellNavigationCoordinators.remove(scope)?.clear()
        shellForegroundBannerStores.remove(scope)?.clear()
        shellConversationIdentityHubs.remove(scope)?.clear()
        selectedServerStores.remove(scope)
    }

    fun installAuthSessionClearNotifyBridge(logger: (String) -> Unit) {
        authSessionClearLogger = logger
        authSessionClearedSubscription?.let(authSessionEvents::removeSessionClearedListener)
        val scope = CoroutineScope(EmptyCoroutineContext)
        authSessionClearedSubscription =
            authSessionEvents.addSessionClearedListener { signal ->
                if (authSessionEvents.isLocalSource(signal)) {
                    return@addSessionClearedListener
                }
                logger("auth_session_clear_notify_received source=${signal.source} reason=${signal.reason}")
                scope.launch {
                    runCatchingPreservingCancellation {
                        authStore.clearSessionFromSessionClearedNotify(
                            reason = signal.reason,
                            previousSessionFingerprint = signal.previousSessionFingerprint
                        )
                    }.onSuccess { applied ->
                        logger(
                            "auth_session_clear_notify_result result=success applied=$applied " +
                                "source=${signal.source} reason=${signal.reason}"
                        )
                    }.onFailure { throwable ->
                        logger(
                            "auth_session_clear_notify_result result=failure source=${signal.source} " +
                                "reason=${signal.reason} error=${throwable.message.orEmpty()}"
                        )
                    }
                }
            }
    }

    companion object {
        fun create(
            eventBus: RaftEventBus,
            source: String,
            host: HostCapabilities,
            canonicalFinalIntegrationFactory: RaftSharedCanonicalFinalIntegrationFactory? = null,
        ): RaftSharedStoreProvider {
            val eventBusRelay = RaftEventBusRelay(eventBus)
            val syncEngineMetricsLogger = sharedInfoLogger("MessageSyncEngine", "message_sync_engine")
            build.raft.app.network.sync.MessageSyncEngineMetrics.installDiagnosticsLogger(syncEngineMetricsLogger)
            val pendingOutboxKeyValueStore =
                RaftSharedKeyValueStoreProvider.create(
                    namespace = RAFT_PENDING_OUTBOX_MMKV_NAMESPACE,
                    storageName = "pending outbox",
                ).store
            val pendingOutboxStore = RaftPendingOutboxStore(pendingOutboxKeyValueStore)
            val database = createRaftSqlDatabase()
            runCatching {
                val migrated = migrateLegacyOutboxFromCacheDatabase(
                    cacheDatabase = database,
                    outboxStore = pendingOutboxStore,
                )
                if (migrated.migratedOutboxCount > 0 || migrated.migratedPendingSendCount > 0) {
                    syncEngineMetricsLogger(
                        "legacy_outbox_migrated outbox=${migrated.migratedOutboxCount} " +
                            "pendingSends=${migrated.migratedPendingSendCount}",
                    )
                }
            }.onFailure { error ->
                syncEngineMetricsLogger(
                    "legacy_outbox_migration_failed reason=${error::class.simpleName ?: "unknown"}",
                )
            }
            val threadPendingSendJournal = ThreadPendingSendJournal(pendingOutboxStore)
            val relationalStore = SqlDelightRelationalStore(database)
            val localDataStore =
                RelationalComposeLocalDataStore(
                    store = relationalStore,
                    diagnosticsLogger = sharedInfoLogger("SlockLocalCache", "local_cache")
                )
            val authSessionEvents =
                RaftAuthSessionEvents(
                    eventBus = eventBusRelay,
                    source = source
                )
            val authKeyValueStoreBinding = RaftSharedAuthSessionKeyValueStoreProvider.create()
            val authKeyValueStore = authKeyValueStoreBinding.store
            logSharedAuthDiagnostic(
                "shared_auth_session",
                "auth_storage_scope scope=${authKeyValueStoreBinding.scope}"
            )
            val authStore =
                KeyValueAuthSessionStore(
                    store = authKeyValueStore,
                    diagnosticsLogger = { message ->
                        logSharedAuthDiagnostic("shared_auth_session", message)
                    },
                    criticalDiagnosticsLogger = { message ->
                        logSharedAuthDiagnostic(
                            "shared_auth_session",
                            message,
                            RaftPlatformLogHint.AuthCritical
                        )
                    }
                )
            val sharedPreferenceStoreBinding =
                RaftSharedKeyValueStoreProvider.create(
                    namespace = RaftLocalPreferenceStore.KuiklyNamespace,
                    storageName = "shared preference"
                )
            val sharedPreferenceStore = sharedPreferenceStoreBinding.store
            logSharedAuthDiagnostic(
                "shared_key_value",
                "storage_scope name=sharedPreference " +
                    "namespace=${RaftLocalPreferenceStore.KuiklyNamespace} " +
                    "scope=${sharedPreferenceStoreBinding.scope}"
            )
            // Shared with the environment indicator, which reads it without building this provider.
            val apiEnvironmentKeyValueStoreBinding = RaftAppScopeApiEnvironment.binding()
            val apiEnvironmentKeyValueStore = apiEnvironmentKeyValueStoreBinding.store
            logSharedAuthDiagnostic(
                "shared_key_value",
                "storage_scope name=apiEnvironment " +
                    "namespace=${SharedApiEnvironmentStore.Namespace} " +
                    "scope=${apiEnvironmentKeyValueStoreBinding.scope}"
            )
            val apiEnvironmentStore = RaftAppScopeApiEnvironment.store()
            // Content-addressed avatar keys are host-free only for the active environment's hosts.
            apiEnvironmentStore.current().let { RaftAvatarTrustedHosts.configure(it.apiBaseUrl, it.webUrl) }
            CoroutineScope(SupervisorJob()).launch {
                apiEnvironmentStore.state.collect {
                    RaftAvatarTrustedHosts.configure(it.apiBaseUrl, it.webUrl)
                    // Environment switch: no `auth/me` answer outlives it (the key has the base URL too).
                    RaftAuthMeSingleFlight.Process.clear()
                }
            }
            val offlineResourceCache =
                RaftOfflineResourceCache(
                    rows = SqlDelightRaftOfflineResourceRows(database),
                    environmentId = { apiEnvironmentStore.current().apiBaseUrl },
                    logger = sharedInfoLogger("SlockOfflineResources", "offline_resources"),
                )
            val channelEntityStore =
                SharedChannelEntityStore(
                    logger = sharedInfoLogger("SlockChannelEntity", "channel_entity"),
                )
            val tasksDataStore =
                SharedTasksDataStore(
                    ownerIdentityProvider = {
                        authStore.readSession()?.let { session ->
                            "${apiEnvironmentStore.current().apiBaseUrl.trimEnd('/')}|${session.user.id}"
                        }
                    },
                    currentServerIdProvider = {
                        authStore.readSession()?.currentServerId
                    },
                    offlineLists = SharedTasksOfflineLists(offlineResourceCache.resource(TaskListResourceSpec)),
                    channelEntityStore = channelEntityStore,
                )
            val localMessageDeleteOverlay = RaftLocalMessageDeleteOverlay()
            val agentActivityPushSignals = RaftAgentActivityPushSignals()
            CoroutineScope(SupervisorJob()).launch {
                authStore.authSessionEvents.collect { event ->
                    when (event) {
                        is AuthSessionEvent.Authenticated,
                        is AuthSessionEvent.Cleared -> {
                            tasksDataStore.clearOwnerData()
                            build.raft.app.members.reminders.ReminderAccessRegistry.clear()
                            localMessageDeleteOverlay.clearAll()
                        }
                        is AuthSessionEvent.BindingMetadataChanged,
                        is AuthSessionEvent.TokensRotated -> Unit
                    }
                }
            }
            val platformFileResolverBinding = RaftSharedPlatformFileResolverProvider.createBinding()
            val platformFileResolver = platformFileResolverBinding.resolver
            logSharedAuthDiagnostic(
                "shared_network_file_resolver",
                "storage_scope=${platformFileResolverBinding.scope}"
            )
            // #proj-mobile:#294: slock-avatar-render-v1 tables and startup prewarm are retired;
            // Coil's disk cache is the sole avatar byte/image cache.
            val avatarCacheMetadataStore: RaftAvatarCacheMetadataStore = NoOpRaftAvatarCacheMetadataStore
            val avatarCacheCoordinator =
                RaftAvatarCacheCoordinator(avatarCacheMetadataStore, ::defaultNowMillis)
            val avatarOwnerResolver: suspend (String?) -> RaftAvatarCacheOwner? = { requestedServerId ->
                raftCurrentAvatarCacheOwner(
                    environmentId = apiEnvironmentStore.current().apiBaseUrl,
                    session = authStore.readSession(),
                    requestedServerId = requestedServerId
                )
            }
            val avatarMountedBinding =
                RaftAvatarMountedBinding(
                    coordinator = avatarCacheCoordinator,
                    currentOwner = avatarOwnerResolver,
                    diagnostics =
                        { message ->
                            if ("result=ok" in message) {
                                raftLogInfo("SlockAvatar", "avatar_mounted_binding $message")
                            } else {
                                raftLogWarn("SlockAvatar", "avatar_mounted_binding $message")
                            }
                        }
                )
            val avatarCacheRuntime =
                RaftAvatarCacheRuntime(
                    coordinator = avatarCacheCoordinator,
                    currentOwner = avatarOwnerResolver,
                    mountedBinding = avatarMountedBinding,
                    logger = sharedWarnLogger("SlockAvatarCache", "avatar_cache_runtime")
                )
            CoroutineScope(SupervisorJob()).launch {
                authStore.authSessionEvents.collect { event ->
                    when (event) {
                        // A later sign-in may open the account deletion page, or ask for SSO, again.
                        is AuthSessionEvent.Cleared -> {
                            RaftAccountDeletionPendingSignal.Process.reset()
                            RaftSsoRequiredSignal.Process.reset()
                        }
                        is AuthSessionEvent.Authenticated,
                        is AuthSessionEvent.BindingMetadataChanged,
                        is AuthSessionEvent.TokensRotated -> Unit
                    }
                }
            }
            val networkWarningLogger = sharedNetworkLogger("SlockSharedNetwork", "shared_network")
            val networkRequestScheduler = RaftRequestScheduler()
            val networkExecutor = createPlatformRaftHttpExecutor(networkWarningLogger)
            val serviceNoticeStore =
                ServiceNoticeStore(
                    scope = RaftStoreThreading.newScope(),
                    foreground = RaftStaleReadRecoverySignals.foreground,
                    diagnosticsLogger = sharedInfoLogger("SlockServiceNotice", "service_notice"),
                )
            val serverSignOutRetry =
                ServerSignOutRetryCoordinator(
                    scope = RaftStoreThreading.newScope(),
                    sendLogout = { apiBaseUrl, refreshToken ->
                        // Direct unauthenticated POST /auth/logout with NO Authorization header so
                        // a retry can never revoke a subsequent user's Bearer session (#proj-deploy:#50).
                        val body =
                            kotlinx.serialization.json.buildJsonObject {
                                put("refreshToken", kotlinx.serialization.json.JsonPrimitive(refreshToken))
                            }.toString()
                        val executed =
                            networkExecutor.execute(
                                priority = build.raft.app.network.RaftRequestPriority.Foreground,
                                url = "${apiBaseUrl.trimEnd('/')}/auth/logout",
                                method = "POST",
                                headers = emptyMap(),
                                bodyText = body,
                                jsonBody = true,
                            )
                        AuthNetworkResponse(
                            code = executed.code,
                            bodyText = executed.bodyText?.takeUnless { it.isBlank() },
                            errorBodyText = executed.errorBodyText?.takeUnless { it.isBlank() },
                            responseHeaders = executed.responseHeaders,
                        )
                    },
                    serviceNoticeStore = serviceNoticeStore,
                    diagnosticsLogger = sharedInfoLogger(SHARED_AUTH_LOG_TAG, "server_sign_out_retry"),
                )
            val authDataSource =
                createSharedAuthDataSourceForCurrentEnvironment(
                    apiEnvironmentStore = apiEnvironmentStore,
                    authStore = authStore,
                    avatarCacheRuntime = avatarCacheRuntime,
                    serviceNoticeStore = serviceNoticeStore,
                    serverSignOutRetry = serverSignOutRetry,
                )
            val authLossFunnel =
                SharedAuthLossFunnel(
                    restoreSession = { authDataSource.restoreSession() },
                    clearSessionIfMatches = { session, reason, clearSource ->
                        authStore.clearSessionIfMatchesOutcome(
                            expectedAccountId = session.user.id,
                            expectedAccessToken = session.accessToken,
                            expectedRefreshToken = session.refreshToken,
                            reason = reason,
                            source = clearSource,
                        )
                    },
                    scope = CoroutineScope(SupervisorJob()),
                    diagnosticsLogger = sharedInfoLogger(SHARED_AUTH_LOG_TAG, "auth_loss_funnel")
                )
            val networkReachabilityGates = RaftHostReachabilityGates()
            val networkInFlightGets = RaftInFlightGetDedupe()
            val networkChannelDetailCoalescer = RaftChannelDetailGetCoalescer()
            val terminalAuthLossReporter: suspend (StoredAuthSession, String) -> Unit = { session, caller ->
                authLossFunnel.report(
                    AuthLossSignal(
                        source = caller,
                        tokenFingerprint = session.accessToken.authLossTokenFingerprint(),
                        capturedSession = session,
                    )
                ).await()
            }
            val scopedNetworkClientFactory: (RaftAuthSessionStore) -> RaftNetworkClient = { sessionStore ->
                SharedRaftNetworkClient(
                    sessionStore = sessionStore,
                    baseUrlProvider = { apiEnvironmentStore.current().apiBaseUrl },
                    warningLogger = networkWarningLogger,
                    criticalWarningLogger =
                        sharedWarnLogger(
                            "SlockSharedNetwork",
                            "shared_network",
                            RaftPlatformLogHint.AuthCritical
                        ),
                    terminalAuthLossReporter = terminalAuthLossReporter,
                    requestScheduler = networkRequestScheduler,
                    platformFileResolver = platformFileResolver,
                    executor = networkExecutor,
                    reachabilityGates = networkReachabilityGates,
                    inFlightGets = networkInFlightGets,
                    channelDetailCoalescer = networkChannelDetailCoalescer,
                    authMeFlight = RaftAuthMeSingleFlight.Process,
                    serviceNoticeStore = serviceNoticeStore,
                )
            }
            val ownerScopedNetworkClientFactory: (RaftAuthSessionStore, String) -> RaftNetworkClient =
                { sessionStore, ownerApiBaseUrl ->
                    SharedRaftNetworkClient(
                        sessionStore = sessionStore,
                        baseUrlProvider = { ownerApiBaseUrl },
                        warningLogger = networkWarningLogger,
                        criticalWarningLogger =
                            sharedWarnLogger(
                                "SlockSharedNetwork",
                                "shared_network",
                                RaftPlatformLogHint.AuthCritical
                            ),
                        terminalAuthLossReporter = terminalAuthLossReporter,
                        requestScheduler = networkRequestScheduler,
                        platformFileResolver = platformFileResolver,
                        executor = networkExecutor,
                        reachabilityGates = networkReachabilityGates,
                        inFlightGets = networkInFlightGets,
                        channelDetailCoalescer = networkChannelDetailCoalescer,
                        authMeFlight = RaftAuthMeSingleFlight.Process,
                        serviceNoticeStore = serviceNoticeStore,
                    )
                }
            val networkClient = scopedNetworkClientFactory(authStore)
            // Product analytics (RFC-067) sends through the shared client at Background priority.
            RaftProductEvents.bindTransport(networkClient)
            // Client trace events (`/api/web-traces`, as web): `activity:inplace_check`. A batch goes
            // out only while the session this client authenticates with is the account that recorded it,
            // and resolves the per-environment trace receiver dynamically from `apiEnvironmentStore`.
            RaftClientTraceEvents.bindTransport(
                networkClient = networkClient,
                apiBaseUrlProvider = { apiEnvironmentStore.current().apiBaseUrl },
                sessionAccount = { authStore.readSession()?.user?.id },
            )
            val messageBodyFontSizeStore =
                SharedMessageBodyFontSizeStore(
                    scope = RaftStoreThreading.newScope(),
                    diagnosticsLogger = sharedInfoLogger("SlockMessageBodyFontSize", "store"),
                    lastKnown = MessageBodyFontSizeLastKnownStore(sharedPreferenceStore),
                )
            val processServerMembersRepository =
                RealMemberRepository(
                    sessionStore = authStore,
                    networkClient = networkClient,
                    logger = sharedInfoLogger("SlockServerMembers", "process_server_members_repository")
                )
            val agentMovingTracker = AgentMovingTracker()
            var clearMigrationReadHubs: (() -> Unit)? = null
            val processServerMembersCore =
                ProcessServerMembersCore(
                    fetchMembers = processServerMembersRepository::getMembers,
                    fetchAgents = processServerMembersRepository::getServerAgents,
                    logger = sharedInfoLogger("SlockServerMembers", "process_server_members"),
                    movingEventsSoFar = agentMovingTracker::moveEventsSoFar,
                )
            // task #136 locked SSOT: ONE process registry, owner-scoped keys,
            // zero per-shell mirrors. The auth binding is an OBSERVABLE ATOMIC
            // process state (review blocker: a plain cached var froze read
            // flows at construction — pre-auth mounts stayed empty forever and
            // A→B account switches left mounted surfaces on A — and let late
            // old-auth events be attributed to the current account):
            //  - READ edges flatMapLatest over [presenceOwnerFlow], so every
            //    mounted flow rebinds automatically on login / account switch /
            //    environment change;
            //  - the WRITE edge freezes one atomic context snapshot per event
            //    delivery: between Cleared and the next Authenticated the
            //    context is null and late events are DROPPED, never re-read
            //    against the new account.
            val processMemberPresenceRegistry =
                ProcessMemberPresenceRegistry(rejectLogger = sharedInfoLogger("SlockPresence"))
            val presenceAuthContext = MutableStateFlow<ProcessPresenceAuthContext?>(null)
            // The same binding, typed (architecture review B): Unknown until the stored session is
            // read, then SignedIn / SignedOut / Corrupt. Followers that delete or retire data key on
            // this, never on presenceAuthContext being null (null is also "not known yet").
            val accountBinding =
                MutableStateFlow<RaftAccountBinding<ProcessPresenceAuthContext>>(RaftAccountBinding.Unknown)
            val resolvePresenceOwner: (String) -> ProcessServerMembersOwner? = { rawServerId ->
                presenceAuthContext.value?.ownerFor(rawServerId)
            }
            val resolvePresenceOwnerFlow: (String) -> Flow<ProcessServerMembersOwner?> = { rawServerId ->
                presenceAuthContext
                    .map { context -> context?.ownerFor(rawServerId) }
                    .distinctUntilChanged()
            }
            // Owner + generation frozen from ONE immutable context snapshot —
            // snapshot-driven store writes stamp the generation so a write
            // racing an auth clear is rejected inside the registry CAS.
            val resolvePresenceWrite: (String) -> ProcessPresenceWrite? = { rawServerId ->
                presenceAuthContext.value?.writeFor(rawServerId)
            }
            val resolveActivityUnreadOwner: (String) -> ProcessActivityUnreadOwner? = { rawServerId ->
                presenceAuthContext.value?.activityUnreadOwnerFor(rawServerId)
            }
            val resolveActivityUnreadOwnerFlow: (String) -> Flow<ProcessActivityUnreadOwner?> = { rawServerId ->
                presenceAuthContext
                    .map { context -> context?.activityUnreadOwnerFor(rawServerId) }
                    .distinctUntilChanged()
            }
            val processActivityUnreadRepository =
                ProcessActivityUnreadRepository(
                    sessionStore = authStore,
                    networkClient = networkClient,
                    logger = sharedInfoLogger("SlockActivityUnread", "process_activity_unread_repository"),
                    warningLogger = sharedWarnLogger("SlockActivityUnread", "process_activity_unread_repository")
                )
            val processActivityUnreadProjectionCache =
                ProcessActivityUnreadProjectionCache(
                    RaftSharedKeyValueStoreProvider.create(
                        namespace = RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE,
                        storageName = "Activity unread summary"
                    ).store
                )
            val afterDropCatchUpScheduler =
                RaftAfterDropCatchUpScheduler(
                    scope = CoroutineScope(SupervisorJob()),
                    logger = sharedInfoLogger("SlockRealtime", "after_drop_catch_up"),
                )
            var onActivityUnreadSettled: ((serverId: String, reason: String, syncOk: Boolean) -> Unit)? = null
            val activityUnreadSummaryStore =
                ProcessActivityUnreadStore(
                    fetchSummary = processActivityUnreadRepository::load,
                    ownerResolver = resolveActivityUnreadOwner,
                    ownerFlowResolver = resolveActivityUnreadOwnerFlow,
                    projectionCache = processActivityUnreadProjectionCache,
                    scope = CoroutineScope(SupervisorJob()),
                    realtimeMinIntervalMillis = ActivityUnreadRealtimeMinIntervalMillis,
                    logger = sharedInfoLogger("SlockActivityUnread", "process_activity_unread"),
                    onLoadSettled = { serverId, reason, syncOk ->
                        onActivityUnreadSettled?.invoke(serverId, reason, syncOk)
                    },
                    afterDropCatchUpScheduler = afterDropCatchUpScheduler,
                ).also { store -> store.followAppLifecycle() }
            // ONE sink instance shared by the legacy and every scoped realtime
            // owner — the single production presence write edge.
            val memberPresenceRealtimeSink =
                processMemberPresenceRealtimeSink(
                    currentPresenceAuthContext = { presenceAuthContext.value },
                    registry = processMemberPresenceRegistry,
                    diagnosticsLogger = sharedInfoLogger("SlockPresence", "presence_write_edge"),
                    onAccepted = { serverId, event ->
                        agentActivityPushSignals.publish(serverId, event)
                    },
                )
            val activityUnreadRealtimeSink =
                processActivityUnreadRealtimeSink(
                    currentAuthContext = { presenceAuthContext.value },
                    store = activityUnreadSummaryStore,
                    diagnosticsLogger = sharedInfoLogger("SlockActivityUnread", "process_activity_unread_realtime")
                )
            // Roster invalidation stays on typed auth events. Presence
            // context/clear does NOT live here: it is published exclusively
            // from the authority registry's authRevision stream (see the
            // collector installed right after the registry below), so the
            // context's authorityGeneration and its retired-then-published
            // registry writeGeneration always come from ONE coordinated
            // transition — a second writer here could interleave and publish
            // a torn (authority generation, registry generation) pair.
            // task #1133: last server evaluation of the offline-cache flag, so an offline cold start gates
            // like the last online session. Keyed by (environment, account, server) — not by token.
            val serverFeatureFlagLastKnown =
                ServerFeatureFlagLastKnownStore(
                    store = sharedPreferenceStore,
                    currentBinding = { presenceAuthContext.value?.toServerFeatureFlagLastKnownBinding() },
                )
            val serverFeatureFlags =
                SharedServerFeatureFlags(
                    api = RaftFeatureFlagsNetworkApi(networkClient),
                    diagnosticsLogger = sharedInfoLogger("SlockFeatureFlags", "feature_flags"),
                    diagnosticOverride =
                        createServerFeatureFlagDiagnosticOverride(
                            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                            currentEnvironmentId = {
                                presenceAuthContext.value?.environmentId?.takeIf { it.isNotBlank() }
                                    ?: apiEnvironmentStore.current().apiBaseUrl
                            },
                            currentAccountId = { presenceAuthContext.value?.accountId },
                        ),
                    lastKnown = serverFeatureFlagLastKnown,
                    // The Navigation 3 stack and iOS native navigation switches are read once at app
                    // launch: keep their last values.
                    onEvaluation = { serverId, key, enabled, _, variant, _, _ ->
                        // Minimum supported build: the gate follows every evaluation of its flag.
                        RaftMinBuildGate.recordServerEvaluation(serverId, key, enabled, variant)
                        build.raft.app.nav.RaftNav3StackFlag.recordServerEvaluation(sharedPreferenceStore, key, enabled, variant)
                        build.raft.app.nav.RaftIosNativeNavFlag.recordServerEvaluation(sharedPreferenceStore, key, enabled)
                        if (key == MOBILE_IOS_NATIVE_NAV_FEATURE_FLAG_KEY) RaftAppSettingsSnapshotReport.onIosNativeNavFlagRead()
                        if (key == MOBILE_FCM_PROBE_FEATURE_FLAG_KEY) RaftFcmProbeHost.onFeatureFlagChanged()
                    },
                )
            CoroutineScope(SupervisorJob()).launch {
                authStore.authSessionEvents.collect { event ->
                    when (event) {
                        is AuthSessionEvent.Authenticated ->
                            {
                                RaftShareSuggestionsHostProvider.clear("auth_session_authenticated")
                                ProcessDiagnosticFeatureFlagOverrides.registry.clearObservations()
                                agentMovingTracker.clear()
                                build.raft.app.agents.AgentRevealMoveSignals.clear()
                                clearMigrationReadHubs?.invoke()
                                processServerMembersCore.invalidateAll(reason = "authenticated")
                                activityUnreadSummaryStore.invalidateAll(reason = "authenticated")
                            }
                        is AuthSessionEvent.Cleared ->
                            {
                                RaftShareSuggestionsHostProvider.clear("auth_session_cleared")
                                RaftProductEvents.setSignedOut()
                                serverFeatureFlags.clearAll()
                                serverFeatureFlagLastKnown.clearAll()
                                RaftMinBuildGate.onSignedOut()
                                RaftEarlyAccessPolicyHost.onSignedOut()
                                ProcessDiagnosticFeatureFlagOverrides.registry.clearObservations()
                                RaftFcmProbeHost.onSignedOut()
                                RaftAuthMeSingleFlight.Process.clear()
                                agentMovingTracker.clear()
                                build.raft.app.agents.AgentRevealMoveSignals.clear()
                                clearMigrationReadHubs?.invoke()
                                processServerMembersCore.invalidateAll(reason = "cleared")
                                activityUnreadSummaryStore.invalidateAll(reason = "cleared")
                            }
                        is AuthSessionEvent.BindingMetadataChanged,
                        is AuthSessionEvent.TokensRotated -> Unit
                    }
                }
            }
            // Learned dictation terms stay with the signed-in account even before the dictionary store exists.
            CoroutineScope(SupervisorJob()).purgeVoiceDictationCandidatesOnAuth(sharedPreferenceStore, authStore.authSessionEvents) { authStore.readSession()?.user?.id }
            suspend fun syncEarlyAccessPolicy() {
                val session = runCatching { authStore.readSession() }.getOrNull() ?: return
                val serverIds =
                    buildList {
                        session.currentServerId?.trim()?.takeIf(String::isNotEmpty)?.let(::add)
                        session.servers.forEach { server ->
                            server.id.trim().takeIf(String::isNotEmpty)?.let(::add)
                        }
                    }
                RaftEarlyAccessPolicyHost.onPolicyChanged(serverFeatureFlags.earlyAccessPolicy(serverIds))
            }
            // An offline cold start may read last-known flags before the binding is known (they read
            // as defaults then); re-read them whenever the binding they are keyed by changes.
            CoroutineScope(SupervisorJob()).launch {
                accountBinding
                    .map { binding -> binding.accountOrNull?.toServerFeatureFlagLastKnownBinding() }
                    .distinctUntilChanged()
                    .collect {
                        serverFeatureFlags.onLastKnownBindingChanged()
                        syncEarlyAccessPolicy()
                        RaftFcmProbeHost.onFeatureFlagChanged()
                    }
            }
            CoroutineScope(SupervisorJob()).launch {
                serverFeatureFlags.snapshotRevision.collect {
                    syncEarlyAccessPolicy()
                    RaftFcmProbeHost.onFeatureFlagChanged()
                }
            }
            val attachmentCommentsReadCacheV2 = AttachmentCommentsReadCacheV2()
            val canonicalMessageV2Store =
                SqlDelightCanonicalMessageV2Store(
                    database,
                    now = ::defaultNowMillis,
                    logger = sharedInfoLogger("CanonicalMessageV2Store", "canonical_v2_retention"),
                    // Lines already start with `canonical_v2_partial_completed`.
                    factLogger = canonicalMessageV2SelfTaggedLogger("CanonicalMessageV2Store"),
                )
            val canonicalMessageV2GenerationEngine =
                CanonicalMessageV2GenerationEngine(
                    coordinator = CanonicalMessageV2BaselineCoordinator(),
                    store = canonicalMessageV2Store,
                    snapshotCommitObserver =
                        CanonicalMessageV2SnapshotCommitObserver(attachmentCommentsReadCacheV2::invalidateParent),
                )
            val canonicalMessageV2Canary =
                CanonicalMessageV2ProductionCanary(
                    generationEngine = canonicalMessageV2GenerationEngine,
                    // Lines already start with `canonical_v2_canary` (task #168: no doubled prefix).
                    logger = canonicalMessageV2SelfTaggedLogger("CanonicalMessageV2Canary"),
                )
            // Reply-preview windows are viewer-scoped thread state, not V2 facts: they live beside
            // the V2 partition (page key = server + principal + parent scope), so a network-only first
            // frame can use them as well.
            val threadReplyWindowCache =
                RaftThreadReplyWindowCache(
                    storage = SqlDelightRaftThreadReplyWindowStorage(database, ::defaultNowMillis),
                    scope = CoroutineScope(SupervisorJob()),
                    diagnosticsLogger = sharedInfoLogger("ThreadReplyWindowCache"),
                )
            val syncCoreThreadRepliesStore =
                build.raft.app.network.sync.SyncCoreThreadRepliesStore(
                    replyWindowCache = threadReplyWindowCache,
                    diagnosticsLogger = sharedInfoLogger("SyncCoreThreadRepliesStore"),
                )
            // Read side of the same partition the canary writes: same store instance, no
            // baseline-coordinator side effects (task #1123).
            val threadDurableLastKnownReader =
                CanonicalMessageV2DurableLastKnownReader(
                    store = canonicalMessageV2Store,
                    logger = sharedInfoLogger("ThreadDurableLastKnown", "thread_durable_last_known"),
                    replyWindowCache = threadReplyWindowCache,
                    threadRepliesSyncStore = syncCoreThreadRepliesStore,
                    previewKnownReplyCountFallback = canonicalMessageV2GenerationEngine::cachedPreviewKnownReplyCount,
                )
            val accountReLoginReconciliationGate = AccountReLoginReconciliationGate(sharedPreferenceStore)
            val preservedOutboxReLoginCoordinator =
                PreservedOutboxReLoginCoordinator(
                    journal = threadPendingSendJournal,
                    logger = syncEngineMetricsLogger,
                )
            val signOutClearedLocalDataBindingsLock = SynchronizedObject()
            val signOutClearedLocalDataBindings = LinkedHashSet<Pair<String, String>>()
            val lastRetiredAuthBindingRef = MutableStateFlow<ProcessPresenceAuthContext?>(null)
            // Parallel on purpose: sends, realtime ingest/decode and authority work are not store-state
            // writes. Only the stores built on RaftStoreThreading.newScope() (home, activity, translation,
            // font size) run on the serial store dispatcher; their dispatch() hops intents onto it.
            val threadSendScope = CoroutineScope(SupervisorJob())
            val realtimeAuthorityDiagnosticsLogger =
                sharedInfoLogger("RealtimeAuthority", "realtime_authority")
            val realtimeAuthorityRegistry =
                RealtimeAuthorityRegistry(
                    authRevisionStore = KeyValueRealtimeAuthRevisionStore(authKeyValueStore),
                    processInstanceId =
                        "mobile-${defaultNowMillis()}-${Random.nextLong()}",
                    diagnosticsLogger = realtimeAuthorityDiagnosticsLogger,
                )
            val canonicalFinalIntegration =
                canonicalFinalIntegrationFactory?.let { factory ->
                    val registrationDirectory = RealtimeCanonicalFinalSinkRegistrationDirectory()
                    val canonicalFinalScope = CoroutineScope(SupervisorJob())
                    factory.create(
                        RaftSharedCanonicalFinalIntegrationFactoryScope(
                            registry = realtimeAuthorityRegistry,
                            authStore = authStore,
                            authEvents = authStore,
                            crossProcessAuthEvents = authSessionEvents,
                            serverFeatureFlags = serverFeatureFlags,
                            diagnosticsLogger = realtimeAuthorityDiagnosticsLogger,
                            registrationDirectory = registrationDirectory,
                            createLazyRouter = {
                                RealtimeCanonicalFinalSinkLazyRouter(
                                    runIfCurrentGrant = realtimeAuthorityRegistry::runIfCurrentGrant,
                                    sidecarFactory = {
                                        RealtimeCanonicalFinalSinkSidecar(
                                            scope = canonicalFinalScope,
                                            capacity = SharedCanonicalFinalSinkCapacity,
                                            runIfCurrentGrant = realtimeAuthorityRegistry::runIfCurrentGrant,
                                            registrationDirectory = registrationDirectory,
                                        )
                                    },
                                )
                            },
                        ),
                    )
                }
            val realtimeAuthorityProvider =
                createSharedRealtimeAuthorityProvider(
                    registry = realtimeAuthorityRegistry,
                    authStore = authStore,
                    authEvents = authStore,
                    currentEnvironmentId = {
                        apiEnvironmentStore.current().apiBaseUrl.normalizedEnvironmentId()
                    },
                    diagnosticsLogger = realtimeAuthorityDiagnosticsLogger,
                    canonicalFinalIntegration = canonicalFinalIntegration,
                    // Presence binding readiness (task #136): the ONE writer of
                    // presenceAuthContext/clearAll, synchronous with every auth
                    // revision advance and ordered before grant publication —
                    // see processPresenceBindingTransition.
                    onAuthRevisionAdvanced = {},
                    onAuthBindingAdvanced =
                        processAccountBindingTransitionWithPendingSends(
                            presenceAuthContext = presenceAuthContext,
                            accountBinding = accountBinding,
                            registry = processMemberPresenceRegistry,
                            journal = threadPendingSendJournal,
                            currentEnvironmentId = {
                                apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
                            },
                            diagnosticsLogger = realtimeAuthorityDiagnosticsLogger,
                            onPreservedOutboxDetected = preservedOutboxReLoginCoordinator::onPreservedEntriesDetected,
                            onBindingRetiredExtra = { retired ->
                                serverFeatureFlags.clearAll()
                                syncCoreThreadRepliesStore.clearMemory()
                                agentMovingTracker.clear()
                                build.raft.app.agents.AgentRevealMoveSignals.clear()
                                clearMigrationReadHubs?.invoke()
                                lastRetiredAuthBindingRef.value = retired
                                val wasClearedOnSignOut =
                                    synchronized(signOutClearedLocalDataBindingsLock) {
                                        signOutClearedLocalDataBindings.remove(retired.environmentId to retired.accountId)
                                    }
                                if (!wasClearedOnSignOut) {
                                    accountReLoginReconciliationGate.markSignedOut(
                                        environmentId = retired.environmentId,
                                        principalId = retired.accountId,
                                    )
                                }
                            },
                        ),
                )
            // Pixel-avatar runtime table (task #352): apply the MMKV-cached document
            // synchronously (before first render), then fire-and-forget a refresh from the
            // deployed WEB app origin (webUrl, not the API base URL) — the same canonical
            // pixelAvatars.json the generator consumes. Bad data never crashes rendering;
            // the generated bundled table stays the fallback.
            val pixelAvatarStore = KeyValuePixelAvatarStore(sharedPreferenceStore)
            RaftPixelAvatarRuntime.applyRuntimeJson(pixelAvatarStore.readJson(), source = "cache")
            CoroutineScope(SupervisorJob()).launch {
                // Jittered delay: the refresh is not first-screen data (the cached/bundled
                // table is already applied above), so keep it off the startup window where
                // it would contend with channel/message fetches — and spread clients out
                // so a web deploy doesn't produce a synchronized fetch spike.
                delay(Random.nextLong(PixelAvatarRefreshDelayMinMs, PixelAvatarRefreshDelayMaxMs))
                refreshPixelAvatarsFromWeb(
                    networkClient = networkClient,
                    store = pixelAvatarStore,
                    webBaseUrl = apiEnvironmentStore.current().webUrl
                )
            }
            val memberAvatarRefStore = RaftMemberAvatarRefStore(sharedPreferenceStore)
            val jointActorRefStore = RaftJointActorRefStore(sharedPreferenceStore)
            val serverMembersDurableStore =
                RaftServerMembersDurableStore(
                    storage = SqlDelightRaftServerMembersDurableStorage(database),
                    logger = sharedInfoLogger("SlockServerMembers", "server_members_durable"),
                )
            lateinit var provider: RaftSharedStoreProvider
            val channelMembersOffline =
                SharedChannelMembersOffline(
                    resource = offlineResourceCache.resource(ChannelMembersResourceSpec),
                    logger = sharedInfoLogger("SlockOfflineResources", "channel_members_offline"),
                )
            val serverMembersStore =
                SharedServerMembersStore(
                    memberRepository = processServerMembersRepository,
                    logger = sharedInfoLogger("SlockServerMembers"),
                    processCore = processServerMembersCore,
                    presenceRegistry = processMemberPresenceRegistry,
                    presenceOwner = { serverId -> resolvePresenceOwner(serverId.value) },
                    presenceOwnerFlow = { serverId -> resolvePresenceOwnerFlow(serverId.value) },
                    viewerServerRole = { serverId ->
                        authStore.readCommittedSessionSnapshot()?.servers?.firstOrNull { it.id == serverId.value }?.role
                    },
                    viewerServerRoleFlow = { serverId ->
                        raftStoredSessionFlow(authStore.authSessionEvents) { authStore.readSession() }
                            .map { session -> session?.servers?.firstOrNull { it.id == serverId.value }?.role }
                            .distinctUntilChanged()
                    },
                    presenceWrite = { serverId -> resolvePresenceWrite(serverId.value) },
                    processOwner = { serverId ->
                        authStore.readSession()?.let { session ->
                            val environmentId = apiEnvironmentStore.current().apiBaseUrl.trim().trimEnd('/')
                            val accountId = session.user.id.trim()
                            val normalizedServerId = serverId.value.trim()
                            if (environmentId.isBlank() || accountId.isBlank() || normalizedServerId.isBlank()) {
                                null
                            } else {
                                ProcessServerMembersOwner(environmentId, accountId, normalizedServerId)
                            }
                        }
                    },
                    avatarRefStore = memberAvatarRefStore,
                    jointActorRefStore = jointActorRefStore,
                    durableStore = serverMembersDurableStore,
                    channelMembersOffline = channelMembersOffline,
                    actorResolve = jointActorResolve(networkClient),
                    actorResolveScope = RaftStoreThreading.newScope(),
                    incrementalSyncCoversRoster = { serverId -> provider.syncChangesPullAllowed(serverId.value) },
                    movingTracker = agentMovingTracker,
                )
            val foregroundReconciler =
                SharedForegroundReconciler(
                    authStore = authStore,
                    refreshMembers = { serverId ->
                        val shellScope = provider.scopesForServer(serverId.value).firstOrNull()
                        val targetStore = shellScope?.let(provider::serverMembersStore) ?: serverMembersStore
                        sharedInfoLogger("SlockForegroundReconcile", "shared_foreground_reconcile")(
                            "foreground_reconcile_member_owner serverId=${serverId.value} " +
                                "owner=${shellScope?.shellInstanceId ?: "legacy_fallback"}"
                        )
                        // Incremental sync (flag on): what changed while backgrounded comes row by row
                        // from the pull; only agent presence (not in the change log) is read again.
                        val fullRefresh: suspend () -> Unit = {
                            targetStore.refreshMembers(
                                serverId = serverId,
                                priority = DataRequestPriority.Background,
                                force = true,
                                reason = "foreground_reconcile"
                            )
                        }
                        val returnBoundary = kotlin.time.TimeSource.Monotonic.markNow()
                        // #proj-mobile:#602: a pull the user walked away from (the app left the foreground
                        // before it finished) is told apart from one that failed in the foreground.
                        val returnBackgroundEntries =
                            RaftProcessNetworkRequestLifetime.coordinator.visibilitySnapshot().backgroundEntryCount
                        val syncOutcome = kotlinx.coroutines.CompletableDeferred<Boolean>()
                        val pulled =
                            provider.requestSyncChangesPull(
                                serverId.value,
                                trigger = "foreground",
                                // Pull failed and dropped the cursor: the full refresh after all, through
                                // the jitter (a first transient failure does not, #proj-mobile:#112).
                                onFailed = {
                                    provider.scheduleSyncFallbackRefetch(serverId.value, "foreground_fallback") {
                                        fullRefresh()
                                        provider.refreshActivityForSyncFallback(serverId.value, "foreground_sync_fallback")
                                    }
                                },
                                onFinished = { ok -> syncOutcome.complete(ok) },
                                onOutcome = { outcome ->
                                    if (outcome != null) {
                                        RaftClientTraceEvents.emitForegroundSyncUpdated(
                                            serverId = serverId.value,
                                            telemetry =
                                                activityForegroundSyncUpdatedOf(
                                                    serverId = serverId.value,
                                                    durationMillis = returnBoundary.elapsedNow().inWholeMilliseconds,
                                                    outcome = outcome,
                                                    timestampMillis = ProcessRaftDatetimeFoundationOwner.nowEpochMillis(),
                                                    backgroundedDuring =
                                                        RaftProcessNetworkRequestLifetime.coordinator
                                                            .visibilitySnapshot().backgroundEntryCount != returnBackgroundEntries,
                                                ),
                                        )
                                    }
                                },
                            )
                        if (pulled) {
                            // Agent presence and machine status are not in the change log (no jitter here);
                            // share the 25 s coalesce window with reconnect refetch so both do not pull
                            // /agents and /machines back-to-back on the same foreground return, while
                            // [returnBoundary] prevents a pre-background read from suppressing this return.
                            val externalToken = provider.onExternalForegroundRefreshStarted(serverId.value, returnBoundary)
                            var foregroundOk = false
                            try {
                                var machinesOk = false
                                coroutineScope {
                                    launch {
                                        targetStore.refreshAgents(
                                            serverId = serverId,
                                            reason = "foreground_reconcile",
                                            coalesceFreshWithin = RECENT_LIVE_STATUS_REFRESH_COALESCE_WINDOW,
                                            notStartedBefore = returnBoundary,
                                        )
                                    }
                                    launch {
                                        machinesOk =
                                            provider.refreshMachinesForSync(
                                                serverId = serverId.value,
                                                reason = "foreground_reconcile",
                                                coalesceFreshWithin = RECENT_LIVE_STATUS_REFRESH_COALESCE_WINDOW,
                                                notStartedBefore = returnBoundary,
                                            )
                                    }
                                }
                                val syncOk = syncOutcome.await()
                                foregroundOk = syncOk && machinesOk
                            } finally {
                                provider.onExternalForegroundRefreshCompleted(serverId.value, externalToken, foregroundOk)
                            }
                        } else {
                            fullRefresh()
                        }
                    },
                    scope = CoroutineScope(SupervisorJob()),
                    diagnosticsLogger = sharedInfoLogger("SlockForegroundReconcile", "shared_foreground_reconcile")
                )
            // Write side of the same partition (task #1124): same canary (for "is this scope yours"),
            // same engine, the process-level network client the canary's own
            // snapshot loads use.
            val threadEnteredScopeSnapshotLoader =
                CanonicalMessageV2EnteredScopeLoader(
                    canary = canonicalMessageV2Canary,
                    generationEngine = canonicalMessageV2GenerationEngine,
                    fetcher =
                        CanonicalMessageV2RestSnapshotFetcher(
                            networkClient = networkClient,
                            logger = sharedInfoLogger("CanonicalMessageV2EnterSnapshot", "canonical_v2_enter_snapshot"),
                        ),
                    logger = canonicalMessageV2SelfTaggedLogger("CanonicalMessageV2EnterSnapshot"),
                    isKnownNonMember = { serverId, channelId -> provider.isKnownNonMemberConversation(serverId, channelId) },
                )
            // Paging write side (task #168): same canary, engine and network client as the enter
            // loader; extends the window that loader created, never creates one.
            val threadDurablePageExtender =
                CanonicalMessageV2AdjacentPageWriter(
                    canary = canonicalMessageV2Canary,
                    generationEngine = canonicalMessageV2GenerationEngine,
                    fetcher =
                        CanonicalMessageV2RestSnapshotFetcher(
                            networkClient = networkClient,
                            logger = sharedInfoLogger("CanonicalMessageV2AdjacentPage", "canonical_v2_adjacent_page"),
                        ),
                    // Lines already start with `canonical_v2_adjacent_page` / `canonical_v2_latest_page`: a prefix
                    // here doubled the latest-page line on device (task #168).
                    logger = canonicalMessageV2SelfTaggedLogger("CanonicalMessageV2AdjacentPage"),
                    isKnownNonMember = { serverId, channelId -> provider.isKnownNonMemberConversation(serverId, channelId) },
                )
            val storedConversationDetails =
                StoredConversationDetails(offlineResourceCache.resource(ConversationDetailResourceSpec))
            // V-102: composer drafts are stored per signed-in account (environment + user) and
            // deleted when that account's session ends; see SharedThreadComposerDraftAccounts.
            val composerDraftLogger = sharedInfoLogger("SlockComposerDraft")
            val composerDraftAccountStore =
                SharedThreadComposerDraftAccountStore(
                    base = sharedPreferenceStore,
                    liveAccount = { presenceAuthContext.value?.toComposerDraftAccount() },
                    diagnosticsLogger = composerDraftLogger
                )
            val composerDraftAccounts =
                SharedThreadComposerDraftAccounts(
                    base = sharedPreferenceStore,
                    store = composerDraftAccountStore,
                    persistenceFor = { view ->
                        SharedThreadComposerDraftPersistence(view, diagnosticsLogger = composerDraftLogger)
                    },
                    diagnosticsLogger = composerDraftLogger
                )
            val composerDraftPersistSlice =
                SharedThreadComposerDraftPersistSlice(
                    SharedThreadComposerDraftPersistence(
                        composerDraftAccountStore,
                        diagnosticsLogger = composerDraftLogger
                    ),
                    diagnosticsLogger = composerDraftLogger,
                    // Typed text is written off the main thread, at once after a quiet period and
                    // at most every 40 ms while typing (task #246: a crash right after typing).
                    scheduler =
                        CoroutineThreadComposerDraftPersistenceScheduler(
                            CoroutineScope(SupervisorJob() + Dispatchers.Default)
                        ),
                    // Account-scoped: nothing is read until the binding follower below binds an
                    // account (or finds nobody signed in), so "no drafts" is not known before.
                    recordsKnownAtStart = false
                )
            CoroutineScope(SupervisorJob()).launch {
                // Leftover crash-journal rows of internal 1.27 test builds, once per device (drop after 1.28).
                SharedThreadComposerDraftJournalCleanup.runOnce(sharedPreferenceStore, composerDraftLogger)
                composerDraftAccounts.onStoredSessionReadAtStart(authStore)
                // Typed: Unknown (not read yet) and Corrupt (unreadable) never delete drafts; only
                // SignedOut or another account does.
                accountBinding
                    .map { binding -> binding.map { context -> context.toComposerDraftAccount() } }
                    .distinctUntilChanged()
                    .collect { binding ->
                        runCatching { composerDraftAccounts.onAccountBinding(binding, composerDraftPersistSlice) }
                            .onFailure { error ->
                                composerDraftLogger(
                                    "thread_composer_draft_account_binding_failed " +
                                        "error=${error::class.simpleName.orEmpty()}"
                                )
                            }
                    }
            }
            val sharedActivityPersistStorage = SharedActivityPersistStorage(sharedPreferenceStore)
            provider = RaftSharedStoreProvider(
                host = host,
                sqlDatabase = database,
                authKeyValueStore = authKeyValueStore,
                sharedPreferenceStore = sharedPreferenceStore,
                memberAvatarRefStore = memberAvatarRefStore,
                jointActorRefStore = jointActorRefStore,
                serverMembersDurableStore = serverMembersDurableStore,
                apiEnvironmentKeyValueStore = apiEnvironmentKeyValueStore,
                authStore = authStore,
                authSessionEvents = authSessionEvents,
                authDataSource = authDataSource,
                authLossFunnel = authLossFunnel,
                authRuntimeCapabilityStore = SharedAuthRuntimeCapabilityStore(),
                networkClient = networkClient,
                serviceNoticeStore = serviceNoticeStore,
                serverSignOutRetry = serverSignOutRetry,
                networkReachabilityGates = networkReachabilityGates,
                networkRequestScheduler = networkRequestScheduler,
                scopedNetworkClientFactory = scopedNetworkClientFactory,
                ownerScopedNetworkClientFactory = ownerScopedNetworkClientFactory,
                serverFeatureFlags = serverFeatureFlags,
                canonicalMessageV2Canary = canonicalMessageV2Canary,
                canonicalMessageV2GenerationEngine = canonicalMessageV2GenerationEngine,
                localDataStore = localDataStore,
                avatarCacheMetadataStore = avatarCacheMetadataStore,
                avatarCacheCoordinator = avatarCacheCoordinator,
                avatarCacheRuntime = avatarCacheRuntime,
                avatarMountedBinding = avatarMountedBinding,
                agentDetailStore = SharedAgentDetailStore(
                    logger = sharedInfoLogger("SlockAgentDetail", "shared_agent_detail_store")
                ),
                agentPanelTabOrderStore =
                    SharedAgentPanelTabOrderStore(
                        cache = KeyValueAgentPanelTabOrderPreferenceRepository(sharedPreferenceStore)
                    ),
                tasksDataStore = tasksDataStore,
                serverMembersStore = serverMembersStore,
                processServerMembersCore = processServerMembersCore,
                agentMovingTracker = agentMovingTracker,
                processMemberPresenceRegistry = processMemberPresenceRegistry,
                activityUnreadSummaryStore = activityUnreadSummaryStore,
                afterDropCatchUpScheduler = afterDropCatchUpScheduler,
                presenceOwnerResolver = resolvePresenceOwner,
                presenceOwnerFlowResolver = resolvePresenceOwnerFlow,
                presenceWriteResolver = resolvePresenceWrite,
                replyCacheAuthContext = presenceAuthContext,
                accountBinding = accountBinding,
                memberPresenceRealtimeSink = memberPresenceRealtimeSink,
                agentActivityPushSignals = agentActivityPushSignals,
                localMessageDeleteOverlay = localMessageDeleteOverlay,
                composerDraftPersistSlice = composerDraftPersistSlice,
                activityPersistStorage = sharedActivityPersistStorage,
                activityPersistSlice =
                    createSharedActivityPersistSlice(
                        storage = sharedActivityPersistStorage,
                        diagnosticsLogger = sharedInfoLogger("SlockActivityPersist", "shared_activity_persist"),
                        failureLogger = sharedErrorLogger("SlockActivityPersist", "shared_activity_persist"),
                        scrollDeferScope = threadSendScope,
                    ),
                homeSavedStateCache =
                    SharedHomeSavedStateCache(
                        savedList = offlineResourceCache.resource(SavedListResourceSpec),
                        channelEntityStore = channelEntityStore,
                    ),
                offlineResourceCache = offlineResourceCache,
                channelMembersOffline = channelMembersOffline,
                homeIdentityPersistSlice =
                    createSharedHomeIdentityPersistSlice(
                        storage = SharedPreferencePersistStorage(sharedPreferenceStore),
                        diagnosticsLogger = sharedInfoLogger("SlockHomePersist", "shared_home_persist"),
                        failureLogger = sharedErrorLogger("SlockHomePersist", "shared_home_persist"),
                        scrollDeferScope = threadSendScope,
                    ),
                apiEnvironmentStore = apiEnvironmentStore,
                eventBus = eventBusRelay,
                realtimeDomainEventOwner =
                    createSharedRealtimeDomainEventOwner(
                        tasksDataStore = tasksDataStore,
                        cursorStore = RealtimeAppliedSeqCursorStore(sharedPreferenceStore),
                        authorityProvider = realtimeAuthorityProvider,
                        onAgentDeleted = { serverId, agentId -> provider.evictAgentDetail(serverId, agentId) },
                        onChannelMembersUpdated = { serverId, channelId, admission ->
                            provider.applyChannelMembersUpdated(serverId, channelId, admission)
                        },
                    ).also { owner ->
                        // task #136: agent presence flows straight into the
                        // process registry's owner partition for the realtime
                        // owner's whole lifetime — never only while a page has
                        // sinks; stores read the registry, zero mirrors. The
                        // ONE production write edge, admission-frozen (see
                        // processMemberPresenceRealtimeSink).
                        owner.installMemberPresenceSink(memberPresenceRealtimeSink)
                        owner.installActivityUnreadSink(activityUnreadRealtimeSink)
                        owner.installServerAppearanceSink { principalId, event ->
                            authStore.applyRealtimeServerAppearance(principalId, event)
                        }
                        owner.installUserProfileUpdatedSink { principalId, event ->
                            provider.applyUserProfileUpdated(principalId, event)
                        }
                        owner.installFeedbackUnreadSink { principalId, event ->
                            provider.feedbackUnread.applyRealtime(principalId, event)
                        }
                        owner.installNotificationBadgeSink { principalId, event ->
                            provider.versionedBadgeSync.applyRealtimeSnapshot(principalId, event.snapshot)
                        }
                        owner.installActorUpdatedSink { serverId, event ->
                            provider.applyActorUpdated(serverId, event)
                        }
                        owner.installActorInvalidatedSink { serverId, event ->
                            provider.applyActorInvalidated(serverId, event)
                        }
                        owner.installAgentWorkersChangedSink { serverId, event ->
                            provider.agentWorkersChangedSignals.publish(serverId, event)
                        }
                        owner.installAgentMigrationUpdatedSink { serverId, event ->
                            provider.applyAgentMigrationUpdated(serverId, event)
                        }
                        clearMigrationReadHubs = { provider.clearAgentMigrationReadHubs() }
                        owner.installAgentActivitySubscribedSink { serverId, event ->
                            provider.agentActivitySubscriptions.onSubscribed(serverId, event.agentIds)
                        }
                        owner.installMachineStatusSink { serverId, _ ->
                            provider.onMachineStatusRealtimeEvent(serverId)
                        }
                        owner.installMachinesRealtimeSink { serverId, event ->
                            provider.onMachinesRealtimeEvent(serverId, event.reason)
                        }
                        owner.installRemindersRealtimeSink { serverId, event ->
                            provider.agentRemindersChangedSignals.publish(serverId, event)
                        }
                        owner.installChannelProfileUpdatedSink { serverId, event ->
                            val channelId = event.channelId ?: return@installChannelProfileUpdatedSink
                            provider.applyChannelMetadataUpdated(
                                serverId = ServerId(serverId),
                                channelId = channelId,
                                name = event.channelName,
                                description = event.channelDescription,
                                updateDescription = event.channelDescriptionPresent,
                                channelType = event.channelType,
                                guestVisible = event.channelGuestVisible,
                                archived = event.channelArchived,
                                hasAnnouncement = event.channelAnnouncement?.let { !it.artifactId.isNullOrBlank() },
                            )
                        }
                        owner.installTaskUpdatedSink { serverId, previous, task ->
                            provider.onTaskUpdatedRealtimeEvent(serverId, previous, task)
                        }
                        owner.installTaskConversationIdResolver { serverId, conversationId ->
                            provider.resolveTaskIdForConversation(serverId, conversationId)
                        }
                        owner.installViewerAccountIdProvider {
                            provider.authStore.readCommittedSessionSnapshot()?.user?.id
                        }
                        owner.installChannelAuthorityUpdatedSink { serverId, event ->
                            provider.channelAuthorityStore.onChannelAuthorityUpdated(serverId, event)
                        }
                        owner.installToAnswerChangedSink { serverId, event ->
                            provider.toAnswerStore.onToAnswerChanged(serverId, event)
                        }
                        owner.installActivityPinsUpdatedSink { serverId, _ ->
                            provider.activityPinsStore.onActivityPinsUpdated(serverId)
                        }
                        owner.installAgentCodexRealtimeEventSink { serverId, event ->
                            provider.dispatchAgentCodexRealtimeEvent(serverId, event)
                        }
                    },
                realtimeAuthorityProvider = realtimeAuthorityProvider,
                messageTranslationStore =
                    SharedMessageTranslationStore(
                        authStore = authStore,
                        api = NetworkRaftMessageTranslationApi(networkClient),
                        scope = RaftStoreThreading.newScope(),
                        translationMode = {
                            KeyValueChatLayoutPreferenceStore(sharedPreferenceStore).readTranslationModeSync()
                        },
                        translationTargetLanguage = {
                            KeyValueChatLayoutPreferenceStore(sharedPreferenceStore).readTranslationTargetLanguageSync()
                        },
                        displayLanguage = {
                            KeyValueLocalePreferenceStore(sharedPreferenceStore)
                                .readLocaleSync()
                                .displayLanguageTag(raftSystemPreferredLanguageTagsOrEmpty())
                        },
                        diagnosticsLogger = sharedInfoLogger("SlockMessageTranslation", "shared_message_translation")
                    ),
                messageBodyFontSizeStore = messageBodyFontSizeStore,
                threadMessageStore = SharedThreadMessageStore(),
                threadPayloadStore = SharedThreadPayloadStore(CoroutineScope(SupervisorJob()), channelEntityStore = channelEntityStore),
                threadDurableLastKnownReader = threadDurableLastKnownReader,
                threadEnteredScopeSnapshotLoader = threadEnteredScopeSnapshotLoader,
                threadDurablePageExtender = threadDurablePageExtender,
                threadDurableAccessEvictor =
                    CanonicalMessageV2DurableAccessEvictor(
                        engine = canonicalMessageV2GenerationEngine,
                        logger = sharedInfoLogger("CanonicalMessageV2Store", "canonical_v2_access_evict"),
                    ),
                threadPendingSendJournal = threadPendingSendJournal,
                pendingOutboxStore = pendingOutboxStore,
                accountReLoginReconciliationGate = accountReLoginReconciliationGate,
                preservedOutboxReLoginCoordinator = preservedOutboxReLoginCoordinator,
                signOutClearedLocalDataBindingsLock = signOutClearedLocalDataBindingsLock,
                signOutClearedLocalDataBindings = signOutClearedLocalDataBindings,
                lastRetiredAuthBindingRef = lastRetiredAuthBindingRef,
                channelSettingsSnapshotCache =
                    ChannelSettingsSnapshotCache(
                        stored = offlineResourceCache.resource(ChannelSettingsResourceSpec),
                        storedDetails = storedConversationDetails,
                    ),
                storedConversationDetails = storedConversationDetails,
                foregroundReconciler = foregroundReconciler,
                homeStoreScope = RaftStoreThreading.newScope(),
                homeActivityStoreScope = RaftStoreThreading.newScope(),
                threadSendScope = threadSendScope,
                channelEntityStore = channelEntityStore,
            )
            return provider.also {
                onActivityUnreadSettled = { serverId, reason, syncOk ->
                    if (isForegroundOrInitialBadgeReconcileReason(reason)) {
                        provider.reportBadgeReconciledIfEligible(
                            serverId = serverId,
                            syncOk = syncOk,
                            fromSyncChanges = false,
                        )
                    }
                }
                provider.followProcessServerTheme()
                provider.installServerNotificationPreferencesRealtimeRefresh()
                provider.installSyncResumeRefreshHost()
                val pushLifecycleScope = CoroutineScope(SupervisorJob())
                RaftPushRegistrationLifecycle.observeSessionEvents(
                    source = authStore.authSessionEvents,
                    scope = pushLifecycleScope
                )
                pushLifecycleScope.observeProcessReadReceiptAuthLifecycle(
                    events = authStore.authSessionEvents,
                    lifecycle =
                        ProcessReadReceiptOwnerLifecycle(
                            readCurrentOwners = provider::currentProcessReadReceiptOwners,
                            readVisibleOrActiveOwners = provider::visibleOrActiveProcessReadReceiptOwners,
                            revokeOwner = provider::revokeProcessReadReceiptOwner,
                        ),
                )
                // #proj-desktop:#54 (Condition #4): foreground-only non-blocking token-age rotation
                // keeps ~13m refresh-token rotation cadence under both 15m and 24h access-token TTLs.
                val tokenAgeRotator =
                    SharedAccessTokenAgeRotator(
                        sessionStore = authStore,
                        authDataSource = authDataSource,
                        authSessionEvents = authStore.authSessionEvents,
                        foreground = RaftProcessForegroundGate.foreground,
                        logger = sharedInfoLogger(SHARED_AUTH_LOG_TAG, "token_age_rotation"),
                    )
                pushLifecycleScope.launch(Dispatchers.Default) {
                    tokenAgeRotator.run()
                }
            }
        }
    }
}

/**
 * #proj-mobile:#437: summary load reasons that correspond to initial cold launch or foreground
 * reconciliation when incremental sync-changes does not own the foreground trigger.
 */
private fun isForegroundOrInitialBadgeReconcileReason(reason: String): Boolean =
    reason == "app_foreground_return" ||
        reason == "app_shell_server_ready" ||
        reason == "app_shell_server_ready:owner_ready" ||
        reason.startsWith("app_shell_") ||
        reason == ActivityBadgeReleasedSummaryReason

/**
 * Converges the legitimate same-environment authority transition where durable principal B is
 * already committed while either the provider-owned immutable context or this shell's selected
 * server owner still names A. The caller must retire any previously published producer token before
 * invoking this waiter. Environment mismatches, missing sessions, missing contexts, disposed routes,
 * and sessions without a valid selected server are not repaired here and remain fail-closed.
 */
internal suspend fun awaitThreadReplyCacheIdentityTransition(
    authContext: StateFlow<ProcessPresenceAuthContext?>,
    sessionStore: RaftAuthSessionStore,
    selectedServerStore: SelectedServerStore,
    transitionAnchor: ThreadReplyCacheIdentityTransitionAnchor?,
    environmentIdProvider: () -> String,
    beforeSelectedServerReconcile: suspend () -> Unit = {},
): Boolean {
    while (true) {
        val environmentId = environmentIdProvider().trim().trimEnd('/')
        val session = sessionStore.readSession() ?: return false
        val principalId = session.user.id.trim().takeIf { it.isNotBlank() } ?: return false
        val observedContext = authContext.value ?: return false
        if (environmentId.isBlank() || observedContext.environmentId != environmentId) return false
        if (observedContext.accountId != principalId) {
            authContext.first { current -> current != observedContext }
            continue
        }
        if (selectedServerStore.disposed.value) return false

        val anchor = transitionAnchor ?: return false
        if (
            anchor.environmentId != environmentId ||
            anchor.principalId == principalId ||
            observedContext.authorityGeneration <= anchor.authGeneration
        ) {
            return false
        }

        // Capture remains strictly fail-closed on an A-owned route. Only after the old producer
        // token has been retired, session/context agree on B, and the retired A anchor proves this
        // exact account transition may the provider-owned readiness transition move the route to B.
        beforeSelectedServerReconcile()
        val selection =
            selectedServerStore.convergeReplyCacheAuthorityTransition(
                expectedPreviousOwner = anchor.principalId,
                session = session,
                authGeneration = observedContext.authorityGeneration,
            ) ?: return false
        if (selection.serverId.isNullOrBlank() || selectedServerStore.disposed.value) return false

        val confirmedEnvironmentId = environmentIdProvider().trim().trimEnd('/')
        val confirmedSession = sessionStore.readSession()
        val confirmedContext = authContext.value
        if (
            confirmedEnvironmentId == environmentId &&
            confirmedSession == session &&
            confirmedContext == observedContext
        ) {
            return true
        }
        // A concurrent environment/session/context transition invalidated the reconciliation.
        // Resample the whole provider-owned tuple; the next iteration preserves all fail-close gates.
    }
}

/**
 * Handles a possibly queued process-session invalidation without letting an older Cleared delivery
 * strand live shells on the departed principal. A non-null process session is authoritative: every
 * live shell is reconciled to it. Only a still-null session authorizes clearing active selections.
 */
internal suspend fun reconcileOrClearActiveShellServerSelections(
    authStore: RaftAuthSessionStore,
    selectedServerStores: RaftShellScopedStoreCache<SelectedServerStore>,
) {
    authStore.readSession()?.let { currentSession ->
        selectedServerStores.entries().forEach { (_, selectionStore) ->
            selectionStore.reconcile(currentSession)
        }
        return
    }
    selectedServerStores.clearActiveServerSelections()
    // Close the remaining check/clear race: if login completed while the fan-out was clearing
    // stores, immediately reconcile every live shell from the new process session.
    authStore.readSession()?.let { restoredSession ->
        selectedServerStores.entries().forEach { (_, selectionStore) ->
            selectionStore.reconcile(restoredSession)
        }
    }
}

internal fun createSharedAuthDataSourceForCurrentEnvironment(
    apiEnvironmentStore: SharedApiEnvironmentStore,
    authStore: RaftAuthSessionStore,
    avatarCacheRuntime: RaftAvatarCacheRuntime? = null,
    avatarCacheNativeCache: RaftAvatarNativeCache = UnsupportedRaftAvatarNativeCache,
    serviceNoticeStore: ServiceNoticeStore? = null,
    serverSignOutRetry: ServerSignOutRetryCoordinator? = null,
    transportFactory: (() -> String) -> RaftAuthTransport = { baseUrlProvider ->
        SharedRaftAuthTransport(
            baseUrlProvider = baseUrlProvider,
            warningLogger = { message ->
                raftLogWarn(SHARED_AUTH_LOG_TAG, "shared_auth_network $message")
            },
            serviceNoticeStore = serviceNoticeStore,
        )
    },
    diagnosticsLogger: (String) -> Unit = sharedInfoLogger(SHARED_AUTH_LOG_TAG, "shared_auth"),
    criticalDiagnosticsLogger: (String) -> Unit =
        sharedInfoLogger(
            SHARED_AUTH_LOG_TAG,
            "shared_auth",
            RaftPlatformLogHint.AuthCritical
        )
): SharedAuthDataSource =
    SharedAuthDataSource(
        transport = transportFactory { apiEnvironmentStore.current().apiBaseUrl },
        sessionStore = authStore,
        diagnosticsLogger = diagnosticsLogger,
        criticalDiagnosticsLogger = criticalDiagnosticsLogger
    ).withAvatarCacheRuntime(
        runtime = avatarCacheRuntime,
        nativeCache = avatarCacheNativeCache,
        environmentId = { apiEnvironmentStore.current().apiBaseUrl }
    ).withPrimaryUnavailableSignOutHandling(
        serverSignOutRetry = serverSignOutRetry,
        serviceNoticeStore = serviceNoticeStore,
        apiBaseUrl = { apiEnvironmentStore.current().apiBaseUrl },
    )

private fun ReadReceiptOwner.toProcessActivityUnreadOwner(): ProcessActivityUnreadOwner =
    ProcessActivityUnreadOwner(
        environmentId = environmentId,
        accountId = accountId,
        serverId = serverId
    )

internal class AppShellActivePagerOwner {
    private var activePagerId: String? = null

    fun markActive(pagerId: String) {
        activePagerId = pagerId.takeIf { it.isNotBlank() }
    }

    fun isActive(pagerId: String): Boolean =
        activePagerId == null || activePagerId == pagerId
}

/** [RaftServerThemeFollower] key of the process-level look (no shell selection). */
private object ProcessServerThemeFollowKey

internal object RaftSharedStoreRegistry {
    private val productionFactory =
        RaftSharedStoreProviderFactory { request ->
            RaftSharedStoreProvider.create(
                eventBus = request.eventBus,
                source = request.source,
                host = request.host,
            )
        }
    private val access =
        RaftSharedStoreRegistryAccess<RaftSharedStoreProvider, RaftSharedStoreProviderRequest>(
            defaultFactory = productionFactory::create,
            updateExisting = { provider, request ->
                provider.updateEventBus(request.eventBus, request.source)
            },
            onInstanceChanged = RaftDataStoreRegistry::notifyProviderChanged,
        )

    init {
        RaftDataStoreRegistry.bindCurrentProvider(provider = ::currentOrNull, initial = null)
        RaftImageCacheHooks.clearImageCaches = ::raftClearImageCaches
        RaftImageCacheHooks.evictAttachmentImageCaches = ::raftEvictAttachmentImageCaches
        RaftImageCacheHooks.clearAttachmentImageCaches = ::raftClearAttachmentImageCaches
        RaftWebViewAuthStorageHooks.clearAuthStorage = { build.raft.app.raftClearWebViewAuthStorage() }
    }

    fun currentOrNull(): RaftSharedStoreProvider? = access.currentOrNull()

    /** See [RaftSharedStoreRegistryState.clearForTests]: unit tests only. */
    internal fun clearForTests() = access.clearForTests()

    fun bindFactoryBeforeFirstGet(
        factory: RaftSharedStoreProviderFactory,
    ): RaftSharedStoreFactoryBindingHandle =
        access.bindFactoryBeforeFirstGet(factory::create)

    fun unbindFactoryBeforeFirstGet(handle: RaftSharedStoreFactoryBindingHandle): Boolean =
        access.unbindFactoryBeforeFirstGet(handle)

    /**
     * The process-wide store provider for any host. The first caller's [host] backs the provider's
     * native calls; Kuikly pages pass their bridge through `get(bridge: BridgeModule)`.
     */
    fun get(host: HostCapabilities): RaftSharedStoreProvider = access.get(processRequest(host))

    fun get(eventBus: RaftEventBus, source: String, host: HostCapabilities): RaftSharedStoreProvider =
        access.get(
            RaftSharedStoreProviderRequest(
                eventBus = eventBus,
                source = source,
                host = host,
            ),
        )

    /**
     * [get]'s first creation for [host], for the database launch gate's off-main build (#113): the
     * same request, but an instance another caller already created is returned without
     * `updateEventBus`, which stays on the UI thread (the gate's [get] once the build is back).
     */
    fun getOrCreateWithoutUpdate(host: HostCapabilities): RaftSharedStoreProvider =
        access.getOrCreateWithoutUpdate(processRequest(host))

    // Also reached from the launch gate's off-main build (getOrCreateWithoutUpdate on
    // Dispatchers.Default): RaftEventBuses.appScope() is a default (SYNCHRONIZED) `by lazy`, so a
    // concurrent first call from the UI thread still yields one bus (#4485 review, #proj-mobile:#113).
    private fun processRequest(host: HostCapabilities): RaftSharedStoreProviderRequest =
        RaftSharedStoreProviderRequest(
            eventBus = RaftEventBuses.appScope(),
            source = "shared-store-provider",
            host = host,
        )
}

/** Data-layer plan step 4: apply Home rows staged before [context] was bound, under it. */
private fun SharedConversationIdentityHub.applyPendingCandidatesFor(context: ProcessPresenceAuthContext): Int =
    applyPendingCandidates(
        environmentId = context.environmentId,
        accountId = context.accountId,
        authGeneration = context.authorityGeneration,
    )

/** Joint connections cache caps (data-layer plan step 5, Tenny rule 3). */
private const val JointConnectionsMaxPerServer = 32

/** Index of the removed phone Server menu Recently used list's saved copies (`mobileRecentlyUsed:v1:*`). */
private const val RetiredMobileRecentlyUsedIndexKey = "mobileRecentlyUsed:v1:index"
private const val JointConnectionsMaxPerAccount = 64
private const val JointConnectionsMaxRows = 128

/**
 * Joint-channel sender identities fill avatars only: never user-blocking, so they wait behind
 * Foreground / Visible work.
 */
private fun jointActorResolve(
    networkClient: RaftNetworkClient
): suspend (ServerId, List<ActorResolveRef>) -> ActorResolveOutcome = { serverId, refs ->
    networkClient.resolveActors(DataRequestPriority.Background, serverId, refs)
}

/** The composer-draft owner of this auth binding (environment + account); null when unbound. */
private fun ProcessPresenceAuthContext.toComposerDraftAccount(): SharedThreadComposerDraftAccount? =
    SharedThreadComposerDraftAccount.of(environmentId = environmentId, accountId = accountId)

/**
 * `inbox_row_position_v1`: an Activity list owns [owner]'s badge only in a window that gets the live
 * events ([liveScopes]: the server is selected there, not disposed, and its realtime sinks are
 * registered). A list in a closed window, or one whose shell has no sinks, gets no +1s, so it must
 * not suppress the summary read.
 */
internal fun activityListOwnsBadge(
    owner: ProcessActivityUnreadOwner,
    stores: List<Pair<RaftShellStoreScope, SharedActivityStore>>,
    liveScopes: Set<RaftShellStoreScope>
): Boolean = stores.any { (scope, store) -> scope in liveScopes && store.ownsBadgeFor(owner) }

internal fun StoredAuthSession?.serverRoleFor(serverId: String): String? {
    val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return null
    return this?.servers?.firstOrNull { it.id.trim() == normalizedServerId }?.role
}

internal suspend fun refreshServerRoleIfGuest(
    serverId: String,
    currentRole: suspend (String) -> String?,
    reloadServers: suspend () -> StoredAuthSession?,
): StoredAuthSession? {
    val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
    val role = runCatchingPreservingCancellation { currentRole(cleanServerId) }.getOrNull()
    if (!isGuestServerRole(role)) return null
    return runCatchingPreservingCancellation { reloadServers() }.getOrNull()
}

internal suspend fun pullToRefreshMembers(
    serverId: String,
    priority: DataRequestPriority,
    reason: String,
    refreshServerRoleIfGuest: suspend (String) -> StoredAuthSession?,
    onServersReloaded: (StoredAuthSession) -> Unit = {},
    refreshMembers: suspend (ServerId, DataRequestPriority, Boolean, String) -> DataResult<Unit>,
    refreshComputers: (suspend (String) -> Unit)? = null,
): DataResult<Unit> {
    val cleanServerId = serverId.trim()
    if (cleanServerId.isEmpty()) {
        return DataResult.Error(ScreenError(code = "server_missing", retryable = false, traceId = null))
    }
    refreshServerRoleIfGuest(cleanServerId)?.let(onServersReloaded)
    refreshComputers?.invoke(cleanServerId)
    return refreshMembers(ServerId(cleanServerId), priority, true, reason)
}

internal suspend fun refreshMachinesForSyncIfPermitted(
    serverId: String,
    reason: String,
    coalesceFreshWithin: Duration = Duration.ZERO,
    notStartedBefore: kotlin.time.ComparableTimeMark? = null,
    isGuest: suspend (String) -> Boolean,
    coalescer: RaftRecentServerRefreshCoalescer,
    logger: (String) -> Unit,
    onGuestSkipped: suspend () -> Unit = {},
    refresh: suspend () -> Boolean,
): Boolean {
    // Skip before entering [coalescer] and invalidate any prior freshness window so a demotion
    // clears stale snapshots and a subsequent promotion within [coalesceFreshWithin] fetches
    // immediately (#proj-mobile:#750).
    if (runCatchingPreservingCancellation { isGuest(serverId) }.getOrDefault(false)) {
        coalescer.invalidate(serverId)
        onGuestSkipped()
        logger("sync_machines_refresh serverId=$serverId outcome=skipped_guest ok=true reason=$reason")
        return true
    }
    val runResult =
        coalescer.runOrCoalesceWithResult(
            serverId = serverId,
            reason = reason,
            coalesceFreshWithin = coalesceFreshWithin,
            notStartedBefore = notStartedBefore,
            block = refresh,
        )
    if (runResult.outcome != RaftRecentServerRefreshCoalescer.Outcome.Executed) {
        logger(
            "sync_machines_refresh serverId=$serverId outcome=${runResult.outcome.name.lowercase()} ok=${runResult.succeeded} reason=$reason"
        )
    }
    return runResult.succeeded
}

/**
 * #proj-mobile:#604: when the background prefetch queue must be cleared: the auth binding (environment,
 * account, auth generation) or the selected server changed after the first reading, or there is no binding
 * (signed out) at all.
 */
internal fun syncCorePrefetchClearSignals(binding: Flow<Any?>, serverId: Flow<String?>): Flow<Unit> =
    flow {
        var seenInitial = false
        combine(binding, serverId) { owner, server -> owner to server }
            .distinctUntilChanged()
            .collect { (owner, _) ->
                if (seenInitial || owner == null) emit(Unit)
                seenInitial = true
            }
    }

/**
 * Hands a693db83: canonical conversation detail admission matches
 * [ReplyCacheProvenance.isCurrentOrSuccessorForLocalSend], tolerating a transparent same-binding
 * token rotation while rejecting account, environment, server-selection, binding, or zero-binding
 * authority mismatches.
 */
internal fun canPublishCanonicalConversationIdentity(
    current: ThreadReplyCacheIdentitySnapshot,
    provenance: ReplyCacheProvenance,
): Boolean {
    if (provenance.replyCacheOwnerScopeId == null) return false
    val currentProvenance =
        ReplyCacheProvenance(
            environmentId = current.environmentId,
            principalId = current.principalId,
            serverId = current.serverId,
            generation = provenance.generation,
            authGeneration = current.authGeneration,
            selectionGeneration = current.selectionGeneration,
            bindingGeneration = current.bindingGeneration,
        )
    return currentProvenance.isCurrentOrSuccessorForLocalSend(provenance)
}

internal fun publishCanonicalConversationIdentityToHub(
    hub: SharedConversationIdentityHub,
    provenance: ReplyCacheProvenance,
    detail: build.raft.app.model.ConversationSummary,
): Boolean {
    val serverId = ServerId(provenance.serverId)
    val projection = detail.toCanonicalConversationDirectoryProjection(serverId) ?: return false
    val published =
        hub.publishCanonical(
            authority =
                SharedConversationIdentityAuthority(
                    environmentId = provenance.environmentId,
                    accountId = provenance.principalId,
                    serverId = provenance.serverId,
                    authGeneration = provenance.authGeneration,
                    selectionGeneration = provenance.selectionGeneration,
                ),
            projection = projection,
        )
    // Agent Lounge v0: record into RaftAgentLounges only when the hub accepted this canonical
    // detail, so a slower pre-rotation response cannot overwrite newer Lounge metadata.
    if (published && !detail.loungeAgentId.isNullOrBlank()) {
        RaftAgentLounges.bindAccount(provenance.principalId)
        RaftAgentLounges.rememberRow(provenance.serverId, detail.toHomeChannelRow())
    }
    // The thread data source stores the accepted detail (fenced from its request's start).
    return published
}
