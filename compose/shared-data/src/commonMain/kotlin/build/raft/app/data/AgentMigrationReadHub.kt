package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope

/**
 * Process/shell-scoped registry sharing one [AgentMigrationStore] poll loop per `(serverId, agentId)`
 * across every surface watching the agent's move (web `sharedMigrationRead.ts`, botiverse/slock #19917):
 * the DM header ("Moving 43%"), the profile's status badge, and `AgentMigrationSection` all share
 * one `GET /api/agents/:id/migration` loop while mounted; the first watcher starts it and the last
 * watcher out stops and releases it.
 */
@RaftCoreInternalApi class AgentMigrationReadHub(
    private val dataSourceFactory: (ServerId) -> AgentMigrationDataSource,
    private val scope: CoroutineScope,
    private val isHostVisible: () -> Boolean = { true },
    private val pollMs: Long = AgentMigrationStore.AGENT_MIGRATION_POLL_MS,
    private val readTimeoutMs: Long = AgentMigrationStore.AGENT_MIGRATION_READ_TIMEOUT_MS,
    private val maxRetryMs: Long = AgentMigrationStore.AGENT_MIGRATION_MAX_RETRY_MS,
) {
    @RaftCoreInternalApi class Lease internal constructor(
        val store: AgentMigrationStore,
        private val onRelease: () -> Unit,
    ) {
        private var released = false

        fun release() {
            if (released) return
            released = true
            onRelease()
        }
    }

    private class Entry(
        val store: AgentMigrationStore,
        var refCount: Int = 0,
        var billingRequested: Boolean = false,
    )

    private val lock = SynchronizedObject()
    private val entries = mutableMapOf<Pair<String, String>, Entry>()

    /**
     * Acquires a shared [AgentMigrationStore] lease for `(serverId, agentId)`.
     * - First watcher starts `Watch(agentId, checkPlan)`.
     * - Later watchers reuse the same loop; if no read is in flight and the shared read is resting
     *   (errored or inactive), triggers an immediate `Refresh` so the joining place is answered now.
     */
    fun acquire(
        serverId: ServerId,
        agentId: MemberId,
        checkPlan: Boolean = false,
    ): Lease {
        val serverKey = serverId.value.trim()
        val agentKey = agentId.value.trim()
        val key = serverKey to agentKey
        var createdNew = false
        var shouldRequestBilling = false
        var shouldRefreshResting = false
        val memberId = MemberId(agentKey)
        val entry =
            synchronized(lock) {
                val existing = entries[key]
                if (existing == null) {
                    val store =
                        AgentMigrationStore(
                            dataSource = dataSourceFactory(ServerId(serverKey)),
                            scope = scope,
                            pollMs = pollMs,
                            readTimeoutMs = readTimeoutMs,
                            maxRetryMs = maxRetryMs,
                            isHostVisible = isHostVisible,
                        )
                    // Synchronously initialize `agentId`, `watching`, and `pendingInitialRead`
                    // before publishing the entry so a concurrent `acquire(checkPlan = true)` or
                    // `onMigrationUpdated` never observes an uninitialized store.
                    store.prepareWatch(memberId, checkPlan = checkPlan)
                    val created = Entry(store = store, refCount = 1, billingRequested = checkPlan)
                    entries[key] = created
                    createdNew = true
                    created
                } else {
                    existing.refCount += 1
                    if (checkPlan && !existing.billingRequested) {
                        existing.billingRequested = true
                        shouldRequestBilling = true
                    }
                    val currentState = existing.store.state.value
                    if (
                        !existing.store.isReadInFlight &&
                        (currentState.statusError != null || currentState.notice?.isActive != true)
                    ) {
                        shouldRefreshResting = true
                    }
                    existing
                }
            }
        if (createdNew) {
            entry.store.startPreparedWatch(memberId, checkPlan = checkPlan)
        } else {
            if (shouldRequestBilling) {
                entry.store.ensureBillingPlan()
            }
            if (shouldRefreshResting) {
                entry.store.dispatch(AgentMigrationIntent.Refresh)
            }
        }
        return Lease(
            store = entry.store,
            onRelease = {
                val stoppedStore =
                    synchronized(lock) {
                        val current = entries[key]
                        if (current !== entry) {
                            null
                        } else {
                            current.refCount -= 1
                            if (current.refCount <= 0) {
                                entries.remove(key)
                                current.store
                            } else {
                                null
                            }
                        }
                    }
                stoppedStore?.dispatch(AgentMigrationIntent.StopWatching)
            },
        )
    }

    /** Nudges an active shared watcher on realtime `agent:migration-updated`. */
    fun onMigrationUpdated(serverId: ServerId, agentId: MemberId) {
        val key = serverId.value.trim() to agentId.value.trim()
        val store = synchronized(lock) { entries[key]?.store } ?: return
        store.dispatch(AgentMigrationIntent.Refresh)
    }

    /** Stops and clears all shared watchers (logout, account switch, or server reset). */
    fun clear(serverId: ServerId? = null) {
        val toStop =
            synchronized(lock) {
                if (serverId == null) {
                    entries.values.map { it.store }.also { entries.clear() }
                } else {
                    val cleanServer = serverId.value.trim()
                    val matched = entries.entries.filter { it.key.first == cleanServer }
                    matched.forEach { entries.remove(it.key) }
                    matched.map { it.value.store }
                }
            }
        toStop.forEach { it.dispatch(AgentMigrationIntent.StopWatching) }
    }
}
