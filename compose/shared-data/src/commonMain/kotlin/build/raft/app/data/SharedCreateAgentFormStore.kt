package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.data.runtimeform.v2.RuntimeFormV2Access
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Loader
import build.raft.app.model.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@RaftCoreInternalApi data class SharedCreateAgentMachineFormKey(
    val serverId: String,
    val machineId: String
)

@RaftCoreInternalApi data class SharedCreateAgentFormStoreState(
    val owner: SharedCreateAgentFormOwner? = null,
    val runtimeCatalogs: Map<SharedCreateAgentMachineFormKey, SharedCreateAgentRuntimeCatalog> = emptyMap(),
    val loadingRuntimeCatalogs: Set<SharedCreateAgentMachineFormKey> = emptySet()
)

@RaftCoreInternalApi data class SharedCreateAgentFormOwner(
    val environmentId: String,
    val accountId: String,
    val sessionGeneration: String
)

@RaftCoreInternalApi fun sharedCreateAgentFormOwner(
    session: StoredAuthSession,
    environmentId: String,
    loginGeneration: String
): SharedCreateAgentFormOwner? {
    val cleanEnvironmentId = environmentId.trim().trimEnd('/')
    val accountId = session.user.id.trim()
    if (cleanEnvironmentId.isBlank() || accountId.isBlank()) return null
    return SharedCreateAgentFormOwner(cleanEnvironmentId, accountId, loginGeneration)
}

@RaftCoreInternalApi class SharedCreateAgentFormStore(
    private val computersApiClient: RaftComputersApiClient,
    private val scope: CoroutineScope,
    private val logger: (String) -> Unit = {},
    private val ownerProvider: suspend () -> SharedCreateAgentFormOwner? = {
        SharedCreateAgentFormOwner("test-environment", "test-account", "test-session")
    },
    /**
     * The owner as a typed account binding (architecture review B, site 9). Defaults to
     * [ownerProvider]: an owner is signed in, none is signed out.
     */
    private val ownerBinding: suspend () -> RaftAccountBinding<SharedCreateAgentFormOwner> = {
        ownerProvider()?.let { RaftAccountBinding.SignedIn(it) } ?: RaftAccountBinding.SignedOut
    },
    private val runtimeFormV2Loader: RuntimeFormV2Loader? = null,
    /** The server runtime catalog (`GET servers/:id/runtimes`); null: the bundled table only. */
    private val serverRuntimeCatalogs: SharedServerRuntimeCatalogRepository? = null,
    /** The last create's Computer and runtime per server; null: nothing is remembered. */
    private val lastConfigs: CreateAgentLastConfigRepository? = null,
    /** Whether [ANTIPROTON_HOSTED_RUNTIME_FEATURE_FLAG_KEY] is on for a server. */
    private val hostedRuntimeFlag: (ServerId) -> Boolean = { false },
    /** Whether the current viewer has server-wide agent edit permission (`editAgents`) on a server. */
    private val canEditAgentsProvider: suspend (ServerId) -> Boolean = { false },
    /** Whether the current viewer holds `editMachines` (owner / admin) on a server: the runtime field's rescan. */
    private val canEditMachinesProvider: suspend (ServerId) -> Boolean = { false }
) {
    /** Signed-in viewer's user id, for checking creator ownership on env-var copy candidates. */
    suspend fun currentUserId(): String? =
        (readOwnerBinding() as? RaftAccountBinding.SignedIn)?.account?.accountId

    /** Whether the signed-in viewer has server-wide `editAgents` permission on [serverId]. */
    suspend fun canEditAgents(serverId: String): Boolean {
        val cleanServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return false
        return runCatchingPreservingCancellation { canEditAgentsProvider(ServerId(cleanServerId)) }.getOrDefault(false)
    }

    /** Whether the signed-in viewer holds `editMachines` on [serverId] (web `useCanRescanRuntimes`). */
    suspend fun canEditMachines(serverId: String): Boolean {
        val cleanServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return false
        return runCatchingPreservingCancellation { canEditMachinesProvider(ServerId(cleanServerId)) }.getOrDefault(false)
    }

    /**
     * Asks [machineId] to detect its runtimes again (`POST servers/:id/machines/:machineId/runtimes/rescan`,
     * the runtime field's ↻, slock #18922). The 200 only says the request reached the Computer; its
     * answer comes later as the machine's `runtimeDetection`.
     */
    suspend fun rescanMachineRuntimes(serverId: String, machineId: String): ComputerRuntimeRescanResult {
        val cleanServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return ComputerRuntimeRescanResult.NotSent
        val cleanMachineId = machineId.trim().takeIf { it.isNotBlank() } ?: return ComputerRuntimeRescanResult.NotSent
        val result = computersApiClient.rescanMachineRuntimes(ServerId(cleanServerId), cleanMachineId)
        logger("runtime_rescan result=${result.name}")
        return result
    }

    /**
     * Loads the server's live agent list (`GET /agents`) for same-Computer Advanced env-var copying
     * (botiverse/slock #16606). Returns an empty list on any error or when unavailable.
     */
    suspend fun loadCopyableAgents(serverId: String): List<AgentSummary> {
        val loader = runtimeFormV2Loader ?: return emptyList()
        val cleanServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return emptyList()
        return (loader.agents(ServerId(cleanServerId)) as? DataResult.Content)?.data.orEmpty()
    }
    /** Whether a cloud agent can be offered without asking the server: off means nothing is probed. */
    fun hostedRuntimeFlagOn(serverId: String): Boolean =
        serverId.isNotBlank() && hostedRuntimeFlag(ServerId(serverId))

    /** The availability probe (web `useAgentRuntimeProvider`); a failure means no offer. */
    suspend fun loadHostedRuntimeAvailable(serverId: String): Boolean {
        val result =
            runCatchingPreservingCancellation {
                computersApiClient.agentRuntimeProviderAvailable(ServerId(serverId), CREATE_AGENT_HOSTED_PROVIDER)
            }.getOrElse { DataResult.Error(ScreenError("agent_runtime_provider_load_failed", retryable = true)) }
        logResult("hosted_runtime", serverId, "", result)
        return (result as? DataResult.Content)?.data == true
    }

    /** The models a new cloud agent can start on; a failure still allows the provider's default. */
    suspend fun loadHostedRuntimeModels(serverId: String): DataResult<HostedRuntimeModels> {
        val result =
            runCatchingPreservingCancellation {
                computersApiClient.agentRuntimeProviderModels(ServerId(serverId), CREATE_AGENT_HOSTED_PROVIDER)
            }.getOrElse { DataResult.Error(ScreenError("agent_runtime_provider_models_load_failed", retryable = true)) }
        logResult("hosted_runtime_models", serverId, "", result)
        return result
    }


    /** The runtime of the last agent created on [serverId] from this device, if any. */
    fun rememberedCreateRuntime(serverId: String?): String? = lastConfigs?.read(serverId)?.runtime

    /**
     * Remembers a create that succeeded on [serverId] (web writes after the create, not on submit).
     * An external agent has no Computer or runtime and is not remembered.
     */
    fun rememberCreatedAgent(serverId: String?, machineId: String?, runtime: String?) {
        val machine = machineId?.trim().orEmpty()
        val runtimeId = runtime?.trim().orEmpty()
        if (machine.isEmpty() || runtimeId.isEmpty()) return
        lastConfigs?.write(serverId, CreateAgentLastConfig(machine, runtimeId))
    }

    /**
     * The runtimes [serverId] offers: the server's answer, else its cached answer, else the bundled
     * table. Never fails ([SharedServerRuntimeCatalogRepository]).
     */
    suspend fun loadServerRuntimeCatalog(serverId: String, priority: DataRequestPriority): ServerRuntimeCatalog =
        serverRuntimeCatalogs?.load(serverId, priority) ?: BundledRuntimeCatalog

    /** [serverId]'s cached catalog (else bundled), without a request: what to show before the load lands. */
    suspend fun cachedServerRuntimeCatalog(serverId: String): ServerRuntimeCatalog =
        serverRuntimeCatalogs?.cached(serverId) ?: BundledRuntimeCatalog

    /** Runtime form v2 for this server (the only runtime form), or null without a loader or server. */
    fun runtimeFormV2Access(serverId: String): RuntimeFormV2Access? {
        val loader = runtimeFormV2Loader ?: return null
        val cleanServerId = serverId.trim().takeIf { it.isNotBlank() }?.let(::ServerId) ?: return null
        return RuntimeFormV2Access(loader, cleanServerId)
    }

    private val mutex = Mutex()
    private val _state = MutableStateFlow(SharedCreateAgentFormStoreState())
    val state: StateFlow<SharedCreateAgentFormStoreState> = _state.asStateFlow()

    private val runtimeCatalogLoads = mutableMapOf<SharedCreateAgentMachineFormKey, Deferred<DataResult<SharedCreateAgentRuntimeCatalog>>>()
    private val runtimeCatalogGenerations = mutableMapOf<SharedCreateAgentMachineFormKey, Long>()
    private var currentOwner: SharedCreateAgentFormOwner? = null

    /** Typed owner read: a throwing read is [RaftAccountBinding.Unknown], never a sign-out. */
    private suspend fun readOwnerBinding(): RaftAccountBinding<SharedCreateAgentFormOwner> =
        runCatchingPreservingCancellation { ownerBinding() }.getOrElse { RaftAccountBinding.Unknown }

    /**
     * Follows the signed-in owner. Only a sign-out clears the form session; a session that is not
     * known yet or cannot be read keeps it (architecture review B, site 9).
     */
    suspend fun reconcileOwner() {
        when (val binding = readOwnerBinding()) {
            is RaftAccountBinding.SignedIn -> mutex.withLock { installOwner(binding.account) }
            RaftAccountBinding.SignedOut -> mutex.withLock { clearOwnerLocked() }
            RaftAccountBinding.Unknown, is RaftAccountBinding.Corrupt ->
                logger("shared_create_agent_form_owner_kept reason=${binding.unknownReason()}")
        }
    }

    suspend fun loadRuntimeCatalog(
        serverId: String,
        machineId: String,
        force: Boolean = false
    ): DataResult<SharedCreateAgentRuntimeCatalog> {
        val owner =
            when (val binding = readOwnerBinding()) {
                is RaftAccountBinding.SignedIn -> binding.account
                RaftAccountBinding.SignedOut -> return clearForMissingOwner("runtime_options_owner_required")
                // Not known yet / unreadable: fail this load, keep the form session.
                RaftAccountBinding.Unknown, is RaftAccountBinding.Corrupt ->
                    return DataResult.Error(ScreenError("runtime_options_owner_required", retryable = true))
            }
        val key = normalizedMachineKey(serverId, machineId)
            ?: return DataResult.Error(ScreenError("runtime_options_identity_required", retryable = false))
        val deferred = mutex.withLock {
            installOwner(owner)
            if (!force) {
                _state.value.runtimeCatalogs[key]?.let { return DataResult.Content(it) }
                runtimeCatalogLoads[key]?.let { return@withLock it }
            }
            val generation = runtimeCatalogGenerations.getOrElse(key) { 0L } + 1L
            runtimeCatalogGenerations[key] = generation
            _state.value = _state.value.copy(loadingRuntimeCatalogs = _state.value.loadingRuntimeCatalogs + key)
            scope.async {
                val result = runCatchingPreservingCancellation {
                    computersApiClient.runtimeOptions(ServerId(key.serverId), key.machineId)
                }.getOrElse {
                    DataResult.Error(ScreenError("runtime_options_load_failed", retryable = true))
                }
                publishRuntimeCatalog(owner, key, generation, result)
                result
            }.also { runtimeCatalogLoads[key] = it }
        }
        return deferred.await()
    }

    /**
     * The rows an existing agent may switch to (`GET agents/:id/runtime-options`). Not cached: the
     * caller reloads them whenever the agent's runtime changes, so a switch never reads stale rows.
     */
    suspend fun loadAgentRuntimeOptions(serverId: String, agentId: String): DataResult<ExistingAgentRuntimeOptions> {
        when (readOwnerBinding()) {
            is RaftAccountBinding.SignedIn -> Unit
            RaftAccountBinding.SignedOut -> return clearForMissingOwner("agent_runtime_options_owner_required")
            RaftAccountBinding.Unknown, is RaftAccountBinding.Corrupt ->
                return DataResult.Error(ScreenError("agent_runtime_options_owner_required", retryable = true))
        }
        val cleanServerId = serverId.trim()
        if (cleanServerId.isBlank() || agentId.isBlank()) {
            return DataResult.Error(ScreenError("agent_runtime_options_identity_required", retryable = false))
        }
        val result =
            runCatchingPreservingCancellation {
                computersApiClient.agentRuntimeOptions(ServerId(cleanServerId), agentId)
            }.getOrElse {
                DataResult.Error(ScreenError("agent_runtime_options_load_failed", retryable = true))
            }
        logResult("agent_runtime_options", cleanServerId, "agent:${agentId.trim()}", result)
        return result
    }

    private suspend fun publishRuntimeCatalog(
        owner: SharedCreateAgentFormOwner,
        key: SharedCreateAgentMachineFormKey,
        generation: Long,
        result: DataResult<SharedCreateAgentRuntimeCatalog>
    ) {
        mutex.withLock {
            if (currentOwner == owner && runtimeCatalogGenerations[key] == generation) {
                runtimeCatalogLoads.remove(key)
                _state.value = _state.value.copy(loadingRuntimeCatalogs = _state.value.loadingRuntimeCatalogs - key)
                if (result is DataResult.Content) {
                    _state.value = _state.value.copy(
                        runtimeCatalogs = _state.value.runtimeCatalogs + (key to result.data)
                    )
                }
            }
        }
        logResult("runtime_options", key.serverId, key.machineId, result)
    }

    private fun installOwner(owner: SharedCreateAgentFormOwner) {
        if (currentOwner == owner) return
        currentOwner = owner
        runtimeCatalogLoads.clear()
        runtimeCatalogGenerations.clear()
        _state.value = SharedCreateAgentFormStoreState(owner = owner)
    }

    private fun clearOwnerLocked() {
        currentOwner = null
        runtimeCatalogLoads.clear()
        runtimeCatalogGenerations.clear()
        _state.value = SharedCreateAgentFormStoreState()
    }

    private suspend fun <T> clearForMissingOwner(code: String): DataResult<T> {
        mutex.withLock {
            clearOwnerLocked()
        }
        return DataResult.Error(ScreenError(code, retryable = false))
    }

    private fun logResult(domain: String, serverId: String, machineId: String, result: DataResult<*>) {
        val outcome = when (result) {
            is DataResult.Content -> "content"
            is DataResult.Empty -> "empty"
            is DataResult.Error -> "error:${result.error.code}"
            is DataResult.NoPermission -> "no_permission:${result.blocker.code}"
        }
        logger("create_agent_form_load domain=$domain serverId=$serverId machineId=$machineId result=$outcome")
    }
}

private fun normalizedMachineKey(serverId: String, machineId: String): SharedCreateAgentMachineFormKey? {
    val cleanServerId = serverId.trim()
    val cleanMachineId = machineId.trim()
    return if (cleanServerId.isBlank() || cleanMachineId.isBlank()) null
    else SharedCreateAgentMachineFormKey(cleanServerId, cleanMachineId)
}
