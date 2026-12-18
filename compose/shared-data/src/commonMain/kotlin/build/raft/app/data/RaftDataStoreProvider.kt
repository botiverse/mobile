package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId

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
    private var currentProvider: () -> RaftDataStoreProvider? = { null }

    fun bindCurrentProvider(provider: () -> RaftDataStoreProvider?) {
        currentProvider = provider
    }

    fun currentOrNull(): RaftDataStoreProvider? = currentProvider()
}
