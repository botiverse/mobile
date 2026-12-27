package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

import kotlin.concurrent.Volatile

/**
 * Narrow data-layer view of the process-wide [RaftSharedStoreProvider], exposing only data-layer
 * stores and operations needed by `data/` services (OAuth, push, notifications, telemetry, model
 * catalogs). Implemented by [RaftSharedStoreProvider] in `:shared` so `:shared-data` does not
 * depend on the UI composition root.
 */
@RaftCoreInternalApi interface RaftDataStoreProvider {
    val authStore: KeyValueAuthSessionStore
    val networkClient: RaftNetworkClient
    val serviceNoticeStore: ServiceNoticeStore
    val serverFeatureFlags: SharedServerFeatureFlags
    val avatarCacheRuntime: RaftAvatarCacheRuntime
    val apiEnvironmentStore: SharedApiEnvironmentStore
    val channelAuthorityStore: SharedChannelAuthorityStore
    val channelEntityStore: SharedChannelEntityStore

    fun ensureServerModelLabelCatalog(serverId: String)

    fun refreshServerModelLabelCatalogAfterLiveDetect(serverId: String)

    fun createAuthDataSourceForCurrentEnvironment(
        avatarCacheNativeCache: RaftAvatarNativeCache = UnsupportedRaftAvatarNativeCache,
    ): SharedAuthDataSource

    /**
     * Latest live (non-carried-over) agent activity status from the process presence registry
     * for [agentId] on [serverId], or null when unknown. Used to reconcile uncertain Start
     * timeouts (e.g. 504) once the Computer already pushed live running activity (#triage:#922).
     */
    fun currentLiveAgentActivity(serverId: ServerId, agentId: MemberId): AgentStatus? = null
}

/**
 * Read-only lookup for the active [RaftDataStoreProvider], wired by [RaftSharedStoreRegistry] on
 * initialization. Returns `null` before the store provider has been created (or after test reset).
 */
@RaftCoreInternalApi object RaftDataStoreRegistry {
    @Volatile
    private var currentProviderAccessor: () -> RaftDataStoreProvider? = { null }

    private val mutableCurrentProvider = MutableStateFlow<RaftDataStoreProvider?>(null)

    /**
     * Live observable reference to the active [RaftDataStoreProvider] so root Compose wrappers
     * (e.g. `ProvideProcessChannelEntityStore`) can subscribe without eagerly creating the
     * provider on unauthenticated pages or tests.
     */
    val currentProvider: StateFlow<RaftDataStoreProvider?> = mutableCurrentProvider.asStateFlow()

    fun bindCurrentProvider(
        provider: () -> RaftDataStoreProvider?,
        initial: RaftDataStoreProvider? = null,
    ) {
        currentProviderAccessor = provider
        mutableCurrentProvider.value = initial
    }

    /** Called by `RaftSharedStoreRegistry` when the process provider is created or cleared in tests. */
    fun notifyProviderChanged(provider: RaftDataStoreProvider?) {
        mutableCurrentProvider.value = provider
    }

    fun currentOrNull(): RaftDataStoreProvider? = currentProviderAccessor()
}
