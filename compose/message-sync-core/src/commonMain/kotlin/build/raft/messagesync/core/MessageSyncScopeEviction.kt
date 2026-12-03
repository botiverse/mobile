package build.raft.messagesync.core

/**
 * Pure-common per-partition scope eviction diff & stale threadId preview cleanup rules
 * (Unified Message Sync Engine RFC v9 §1.2, §6.3, §7).
 *
 * Strictly partition-local: runs independently per `(environmentId, serverId, principalId)`
 * partition so revoking a channel on Server B evicts Server B's scope + child threads without
 * touching Server A.
 */

/** Minimal scope descriptor within a single `(environmentId, serverId, principalId)` partition. */
data class PartitionScopeDescriptor(
    val serverId: String,
    val scopeKind: String,
    val scopeId: String,
    val parentScopeId: String? = null,
)

/**
 * Computes every scope in [storedScopes] belonging to [serverId] that MUST be cascade-evicted
 * before displaying cached content when [authoritativeVisibleScopeIds] is the server's current
 * authoritative channel/DM list.
 *
 * Rules:
 * - Only inspects scopes in [serverId]'s partition (other servers are NEVER evicted).
 * - Any top-level scope (`scopeKind != "thread"`) whose `scopeId` is absent from
 *   [authoritativeVisibleScopeIds] is evicted.
 * - Any reply-thread scope (`scopeKind == "thread"`) whose `parentScopeId` is absent from
 *   [authoritativeVisibleScopeIds] (or was evicted) is cascade-evicted.
 */
fun reconcileVisibleScopes(
    serverId: String,
    storedScopes: Collection<PartitionScopeDescriptor>,
    authoritativeVisibleScopeIds: Set<String>,
): Set<PartitionScopeDescriptor> {
    val cleanServer = serverId.trim()
    if (cleanServer.isEmpty()) return emptySet()
    val partitionScopes = storedScopes.filter { it.serverId == cleanServer }
    if (partitionScopes.isEmpty()) return emptySet()

    val evicted = LinkedHashSet<PartitionScopeDescriptor>()
    val evictedTopLevelIds = LinkedHashSet<String>()

    partitionScopes.forEach { scope ->
        if (scope.scopeKind != "thread" && scope.scopeId !in authoritativeVisibleScopeIds) {
            evicted += scope
            evictedTopLevelIds += scope.scopeId
        }
    }
    partitionScopes.forEach { scope ->
        if (scope.scopeKind == "thread") {
            val parentId = scope.parentScopeId?.trim()?.takeIf { it.isNotEmpty() }
            if (parentId != null && (parentId !in authoritativeVisibleScopeIds || parentId in evictedTopLevelIds)) {
                evicted += scope
            }
        }
    }
    return evicted
}

/**
 * Returns the stale `threadId` whose isolated preview rows MUST be deleted atomically in the same
 * SQLite transaction when the server resolves/materializes [resolvedLocalThreadScopeId], or null
 * if no cleanup is needed.
 */
fun staleThreadPreviewScopeIdToDelete(
    previousThreadScopeId: String?,
    resolvedLocalThreadScopeId: String?,
): String? {
    val oldId = previousThreadScopeId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val newId = resolvedLocalThreadScopeId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return oldId.takeIf { it != newId }
}
