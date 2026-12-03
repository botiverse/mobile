package build.raft.app.data

import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.ReplyCacheProvenance
import build.raft.app.thread.ThreadMessageDeliveryFailed
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.ThreadRouteIdentity
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.isPendingSendEquivalentTo
import build.raft.app.isValidPendingSendRoute
import build.raft.app.thread.isTransientLocalSendingMessage
import build.raft.app.threadPendingSendOwnerScopeId
import build.raft.app.model.ConversationKind
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class ThreadPendingSendRow(
    val environmentId: String,
    val principalId: String,
    val serverId: String,
    val ownerScopeId: String,
    val authGeneration: Long,
    val selectionGeneration: Long,
    val routeInstanceKey: String,
    val routeSurfaceKind: String,
    val routeChannelKind: String?,
    val routeParentConversationKind: String?,
    val routeTimelineKey: String?,
    val routeParentKey: String?,
    val localId: String,
    val randomId: String,
    val messageJson: String,
    val pendingContextJson: String,
    val status: String,
    val createdAtMs: Long,
    val lastErrorCode: String?,
    val lastErrorMessage: String?,
)

internal interface ThreadPendingSendBackend {
    fun transactionBlocking(block: () -> Unit)
    fun insertThreadPendingSend(row: ThreadPendingSendRow)
    fun updateThreadPendingSendSending(
        messageJson: String,
        pendingContextJson: String,
        createdAtMs: Long,
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
        randomId: String,
    ): Long
    fun selectThreadPendingSendCandidates(
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
    ): List<ThreadPendingSendRow>
    fun selectThreadPendingSendForStableIdentity(
        environmentId: String,
        principalId: String,
        serverId: String,
    ): List<ThreadPendingSendRow>
    fun updateThreadPendingSendFailure(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ): Long
    fun updateThreadPendingSendFailureForStableIdentity(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        localId: String,
    ): Long
    fun updateThreadPendingSendFailureForSendOwner(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        localId: String,
        randomId: String,
    ): Long
    fun deleteThreadPendingSend(
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ): Long
    fun deleteThreadPendingSendByRandomIdForStableIdentity(
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        randomId: String,
    ): Long
    fun deleteThreadPendingSendsForAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    )
    fun selectThreadPendingSendsForAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): List<ThreadPendingSendRow>
    fun rehomeThreadPendingSendAuthRevision(
        newAuthGeneration: Long,
        newOwnerScopeId: String,
        environmentId: String,
        principalId: String,
        serverId: String,
        oldOwnerScopeId: String,
        oldAuthGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    )
    fun deleteThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    )
    fun selectThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): List<ThreadPendingSendRow>
    fun deleteThreadPendingSendsForOtherPrincipals(
        environmentId: String,
        principalId: String,
    )
    fun markPendingSendsAwaitingReLoginConfirmation(
        environmentId: String,
        principalId: String,
        authGeneration: Long?,
    ): Int = 0
    fun listPreservedOutboxForReLogin(
        environmentId: String,
        principalId: String,
        currentAuthGeneration: Long,
    ): List<PreservedOutboxEntrySummary> = emptyList()
    fun confirmSendPreservedPendingSends(
        environmentId: String,
        principalId: String,
        targetAuthGeneration: Long,
        ownerScopeIdForServer: (serverId: String) -> String,
    ): Int = 0
    fun clearPartition(
        environmentId: String,
        principalId: String,
    ): Int = 0
}

private class MmkvPendingSendBackend(
    private val store: RaftPendingOutboxStore,
) : ThreadPendingSendBackend {
    override fun transactionBlocking(block: () -> Unit) = store.transactionBlocking(block)

    override fun insertThreadPendingSend(row: ThreadPendingSendRow) {
        store.insertThreadPendingSend(row.toRecord())
    }

    override fun updateThreadPendingSendSending(
        messageJson: String,
        pendingContextJson: String,
        createdAtMs: Long,
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
        randomId: String,
    ): Long = store.updateThreadPendingSendSending(
        messageJson = messageJson,
        pendingContextJson = pendingContextJson,
        createdAtMs = createdAtMs,
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        ownerScopeId = ownerScopeId,
        authGeneration = authGeneration,
        selectionGeneration = selectionGeneration,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
        randomId = randomId,
    )

    override fun selectThreadPendingSendCandidates(
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
    ): List<ThreadPendingSendRow> = store.selectThreadPendingSendCandidates(
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        ownerScopeId = ownerScopeId,
        authGeneration = authGeneration,
        selectionGeneration = selectionGeneration,
    ).map { it.toRow() }

    override fun selectThreadPendingSendForStableIdentity(
        environmentId: String,
        principalId: String,
        serverId: String,
    ): List<ThreadPendingSendRow> = store.selectThreadPendingSendForStableIdentity(
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
    ).map { it.toRow() }

    override fun updateThreadPendingSendFailure(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ): Long = store.updateThreadPendingSendFailure(
        lastErrorCode = lastErrorCode,
        lastErrorMessage = lastErrorMessage,
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        ownerScopeId = ownerScopeId,
        authGeneration = authGeneration,
        selectionGeneration = selectionGeneration,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
    )

    override fun updateThreadPendingSendFailureForStableIdentity(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        localId: String,
    ): Long = store.updateThreadPendingSendFailureForStableIdentity(
        lastErrorCode = lastErrorCode,
        lastErrorMessage = lastErrorMessage,
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
    )

    override fun updateThreadPendingSendFailureForSendOwner(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        localId: String,
        randomId: String,
    ): Long = store.updateThreadPendingSendFailureForSendOwner(
        lastErrorCode = lastErrorCode,
        lastErrorMessage = lastErrorMessage,
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
        randomId = randomId,
    )

    override fun deleteThreadPendingSend(
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ): Long = store.deleteThreadPendingSend(
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        ownerScopeId = ownerScopeId,
        authGeneration = authGeneration,
        selectionGeneration = selectionGeneration,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
    )

    override fun deleteThreadPendingSendByRandomIdForStableIdentity(
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        randomId: String,
    ): Long = store.deleteThreadPendingSendByRandomIdForStableIdentity(
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        routeInstanceKey = routeInstanceKey,
        randomId = randomId,
    )

    override fun deleteThreadPendingSendsForAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ) {
        store.deleteThreadPendingSendsForAuthRevision(
            environmentId = environmentId,
            principalId = principalId,
            authGeneration = authGeneration,
        )
    }

    override fun selectThreadPendingSendsForAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): List<ThreadPendingSendRow> = store.selectThreadPendingSendsForAuthRevision(
        environmentId = environmentId,
        principalId = principalId,
        authGeneration = authGeneration,
    ).map { it.toRow() }

    override fun rehomeThreadPendingSendAuthRevision(
        newAuthGeneration: Long,
        newOwnerScopeId: String,
        environmentId: String,
        principalId: String,
        serverId: String,
        oldOwnerScopeId: String,
        oldAuthGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ) {
        store.rehomeThreadPendingSendAuthRevision(
            newAuthGeneration = newAuthGeneration,
            newOwnerScopeId = newOwnerScopeId,
            environmentId = environmentId,
            principalId = principalId,
            serverId = serverId,
            oldOwnerScopeId = oldOwnerScopeId,
            oldAuthGeneration = oldAuthGeneration,
            selectionGeneration = selectionGeneration,
            routeInstanceKey = routeInstanceKey,
            localId = localId,
        )
    }

    override fun deleteThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ) {
        store.deleteThreadPendingSendsForPrincipalBeforeAuthRevision(
            environmentId = environmentId,
            principalId = principalId,
            authGeneration = authGeneration,
        )
    }

    override fun selectThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): List<ThreadPendingSendRow> = store.selectThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId = environmentId,
        principalId = principalId,
        authGeneration = authGeneration,
    ).map { it.toRow() }

    override fun deleteThreadPendingSendsForOtherPrincipals(
        environmentId: String,
        principalId: String,
    ) {
        store.deleteThreadPendingSendsForOtherPrincipals(
            environmentId = environmentId,
            principalId = principalId,
        )
    }

    override fun markPendingSendsAwaitingReLoginConfirmation(
        environmentId: String,
        principalId: String,
        authGeneration: Long?,
    ): Int = store.markPendingSendsAwaitingReLoginConfirmation(environmentId, principalId, authGeneration)

    override fun listPreservedOutboxForReLogin(
        environmentId: String,
        principalId: String,
        currentAuthGeneration: Long,
    ): List<PreservedOutboxEntrySummary> =
        store.listPreservedOutboxForReLogin(environmentId, principalId, currentAuthGeneration)

    override fun confirmSendPreservedPendingSends(
        environmentId: String,
        principalId: String,
        targetAuthGeneration: Long,
        ownerScopeIdForServer: (serverId: String) -> String,
    ): Int =
        store.confirmSendPreservedPendingSends(
            environmentId = environmentId,
            principalId = principalId,
            targetAuthGeneration = targetAuthGeneration,
            ownerScopeIdForServer = ownerScopeIdForServer,
        )

    override fun clearPartition(
        environmentId: String,
        principalId: String,
    ): Int = store.clearPartition(environmentId, principalId)

    private fun ThreadPendingSendRow.toRecord(): PersistedThreadPendingSendRecord =
        PersistedThreadPendingSendRecord(
            environmentId = environmentId,
            principalId = principalId,
            serverId = serverId,
            ownerScopeId = ownerScopeId,
            authGeneration = authGeneration,
            selectionGeneration = selectionGeneration,
            routeInstanceKey = routeInstanceKey,
            routeSurfaceKind = routeSurfaceKind,
            routeChannelKind = routeChannelKind,
            routeParentConversationKind = routeParentConversationKind,
            routeTimelineKey = routeTimelineKey,
            routeParentKey = routeParentKey,
            localId = localId,
            randomId = randomId,
            messageJson = messageJson,
            pendingContextJson = pendingContextJson,
            status = status,
            createdAtMs = createdAtMs,
            lastErrorCode = lastErrorCode,
            lastErrorMessage = lastErrorMessage,
        )

    private fun PersistedThreadPendingSendRecord.toRow(): ThreadPendingSendRow =
        ThreadPendingSendRow(
            environmentId = environmentId,
            principalId = principalId,
            serverId = serverId,
            ownerScopeId = ownerScopeId,
            authGeneration = authGeneration,
            selectionGeneration = selectionGeneration,
            routeInstanceKey = routeInstanceKey,
            routeSurfaceKind = routeSurfaceKind,
            routeChannelKind = routeChannelKind,
            routeParentConversationKind = routeParentConversationKind,
            routeTimelineKey = routeTimelineKey,
            routeParentKey = routeParentKey,
            localId = localId,
            randomId = randomId,
            messageJson = messageJson,
            pendingContextJson = pendingContextJson,
            status = status,
            createdAtMs = createdAtMs,
            lastErrorCode = lastErrorCode,
            lastErrorMessage = lastErrorMessage,
        )
}

private class LegacyCacheDatabasePendingSendBackend(
    private val database: RaftSqlDatabase,
) : ThreadPendingSendBackend {
    override fun transactionBlocking(block: () -> Unit) = database.transactionBlocking { block() }

    override fun insertThreadPendingSend(row: ThreadPendingSendRow) {
        database.queries.insertThreadPendingSend(
            environmentId = row.environmentId,
            principalId = row.principalId,
            serverId = row.serverId,
            ownerScopeId = row.ownerScopeId,
            authGeneration = row.authGeneration,
            selectionGeneration = row.selectionGeneration,
            routeInstanceKey = row.routeInstanceKey,
            routeSurfaceKind = row.routeSurfaceKind,
            routeChannelKind = row.routeChannelKind,
            routeParentConversationKind = row.routeParentConversationKind,
            routeTimelineKey = row.routeTimelineKey,
            routeParentKey = row.routeParentKey,
            localId = row.localId,
            randomId = row.randomId,
            messageJson = row.messageJson,
            pendingContextJson = row.pendingContextJson,
            status = row.status,
            createdAtMs = row.createdAtMs,
            lastErrorCode = row.lastErrorCode,
            lastErrorMessage = row.lastErrorMessage,
        )
    }

    override fun updateThreadPendingSendSending(
        messageJson: String,
        pendingContextJson: String,
        createdAtMs: Long,
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
        randomId: String,
    ): Long = database.queries.updateThreadPendingSendSending(
        messageJson = messageJson,
        pendingContextJson = pendingContextJson,
        createdAtMs = createdAtMs,
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        ownerScopeId = ownerScopeId,
        authGeneration = authGeneration,
        selectionGeneration = selectionGeneration,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
        randomId = randomId,
    ).value

    override fun selectThreadPendingSendCandidates(
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
    ): List<ThreadPendingSendRow> = database.queries.selectThreadPendingSendCandidates(
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        ownerScopeId = ownerScopeId,
        authGeneration = authGeneration,
        selectionGeneration = selectionGeneration,
    ).executeAsList().map { it.toRow() }

    override fun selectThreadPendingSendForStableIdentity(
        environmentId: String,
        principalId: String,
        serverId: String,
    ): List<ThreadPendingSendRow> = database.queries.selectThreadPendingSendForStableIdentity(
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
    ).executeAsList().map { it.toRow() }

    override fun updateThreadPendingSendFailure(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ): Long = database.queries.updateThreadPendingSendFailure(
        lastErrorCode = lastErrorCode,
        lastErrorMessage = lastErrorMessage,
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        ownerScopeId = ownerScopeId,
        authGeneration = authGeneration,
        selectionGeneration = selectionGeneration,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
    ).value

    override fun updateThreadPendingSendFailureForStableIdentity(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        localId: String,
    ): Long = database.queries.updateThreadPendingSendFailureForStableIdentity(
        lastErrorCode = lastErrorCode,
        lastErrorMessage = lastErrorMessage,
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
    ).value

    override fun updateThreadPendingSendFailureForSendOwner(
        lastErrorCode: String?,
        lastErrorMessage: String?,
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        localId: String,
        randomId: String,
    ): Long = database.queries.updateThreadPendingSendFailureForSendOwner(
        lastErrorCode = lastErrorCode,
        lastErrorMessage = lastErrorMessage,
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
        randomId = randomId,
    ).value

    override fun deleteThreadPendingSend(
        environmentId: String,
        principalId: String,
        serverId: String,
        ownerScopeId: String,
        authGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ): Long = database.queries.deleteThreadPendingSend(
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        ownerScopeId = ownerScopeId,
        authGeneration = authGeneration,
        selectionGeneration = selectionGeneration,
        routeInstanceKey = routeInstanceKey,
        localId = localId,
    ).value

    override fun deleteThreadPendingSendByRandomIdForStableIdentity(
        environmentId: String,
        principalId: String,
        serverId: String,
        routeInstanceKey: String,
        randomId: String,
    ): Long = database.queries.deleteThreadPendingSendByRandomIdForStableIdentity(
        environmentId = environmentId,
        principalId = principalId,
        serverId = serverId,
        routeInstanceKey = routeInstanceKey,
        randomId = randomId,
    ).value

    override fun deleteThreadPendingSendsForAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ) {
        database.queries.deleteThreadPendingSendsForAuthRevision(
            environmentId = environmentId,
            principalId = principalId,
            authGeneration = authGeneration,
        )
    }

    override fun selectThreadPendingSendsForAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): List<ThreadPendingSendRow> = database.queries.selectThreadPendingSendsForAuthRevision(
        environmentId = environmentId,
        principalId = principalId,
        authGeneration = authGeneration,
    ).executeAsList().map { it.toRow() }

    override fun rehomeThreadPendingSendAuthRevision(
        newAuthGeneration: Long,
        newOwnerScopeId: String,
        environmentId: String,
        principalId: String,
        serverId: String,
        oldOwnerScopeId: String,
        oldAuthGeneration: Long,
        selectionGeneration: Long,
        routeInstanceKey: String,
        localId: String,
    ) {
        database.queries.rehomeThreadPendingSendAuthRevision(
            newAuthGeneration = newAuthGeneration,
            newOwnerScopeId = newOwnerScopeId,
            environmentId = environmentId,
            principalId = principalId,
            serverId = serverId,
            oldOwnerScopeId = oldOwnerScopeId,
            oldAuthGeneration = oldAuthGeneration,
            selectionGeneration = selectionGeneration,
            routeInstanceKey = routeInstanceKey,
            localId = localId,
        )
    }

    override fun deleteThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ) {
        database.queries.deleteThreadPendingSendsForPrincipalBeforeAuthRevision(
            environmentId = environmentId,
            principalId = principalId,
            authGeneration = authGeneration,
        )
    }

    override fun selectThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): List<ThreadPendingSendRow> = database.queries.selectThreadPendingSendsForPrincipalBeforeAuthRevision(
        environmentId = environmentId,
        principalId = principalId,
        authGeneration = authGeneration,
    ).executeAsList().map { it.toRow() }

    override fun deleteThreadPendingSendsForOtherPrincipals(
        environmentId: String,
        principalId: String,
    ) {
        database.queries.deleteThreadPendingSendsForOtherPrincipals(
            environmentId = environmentId,
            principalId = principalId,
        )
    }

    private fun build.raft.app.shared.data.local.ThreadPendingSendEntity.toRow(): ThreadPendingSendRow =
        ThreadPendingSendRow(
            environmentId = environmentId,
            principalId = principalId,
            serverId = serverId,
            ownerScopeId = ownerScopeId,
            authGeneration = authGeneration,
            selectionGeneration = selectionGeneration,
            routeInstanceKey = routeInstanceKey,
            routeSurfaceKind = routeSurfaceKind,
            routeChannelKind = routeChannelKind,
            routeParentConversationKind = routeParentConversationKind,
            routeTimelineKey = routeTimelineKey,
            routeParentKey = routeParentKey,
            localId = localId,
            randomId = randomId,
            messageJson = messageJson,
            pendingContextJson = pendingContextJson,
            status = status,
            createdAtMs = createdAtMs,
            lastErrorCode = lastErrorCode,
            lastErrorMessage = lastErrorMessage,
        )
}

/**
 * The durable client-owned send journal.  This is intentionally separate from
 * canonical message facts and from route/pageData: a pending send is a local
 * intent projection until the server confirms it.
 *
 * Production callers construct this with [RaftPendingOutboxStore] backed by app-scope MMKV
 * ([RAFT_PENDING_OUTBOX_MMKV_NAMESPACE] = `"slockPendingOutbox"`), physically isolated from
 * `slock_cache_v4.db`. The secondary [RaftSqlDatabase] constructor remains only for legacy unit
 * tests that build an in-memory cache database directly.
 */
internal class ThreadPendingSendJournal private constructor(
    private val backend: ThreadPendingSendBackend,
    private val nowMillis: () -> Long,
    private val json: Json,
    private val failureInjector: ThreadPendingSendJournalFailureInjector?,
) {
    constructor(
        outboxStore: RaftPendingOutboxStore,
        nowMillis: () -> Long = ::defaultNowMillis,
        json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
        failureInjector: ThreadPendingSendJournalFailureInjector? = null,
    ) : this(
        backend = MmkvPendingSendBackend(outboxStore),
        nowMillis = nowMillis,
        json = json,
        failureInjector = failureInjector,
    )

    constructor(
        database: RaftSqlDatabase,
        nowMillis: () -> Long = ::defaultNowMillis,
        json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
        failureInjector: ThreadPendingSendJournalFailureInjector? = null,
    ) : this(
        backend = LegacyCacheDatabasePendingSendBackend(database),
        nowMillis = nowMillis,
        json = json,
        failureInjector = failureInjector,
    )

    internal enum class ConsumeResult {
        /** Exactly one durable row was deleted. */
        Deleted,
        /** No row matched the complete identity and route fence. */
        NotFound,
        /** The storage operation failed or affected an unexpected number of rows. */
        Failed,
    }

    private val lock = SynchronizedObject()

    fun persistSending(
        provenance: ReplyCacheProvenance,
        route: ThreadRouteIdentity,
        message: RaftThreadMessageItem,
    ): Boolean = synchronized(lock) {
        val ownerScopeId = provenance.threadPendingSendOwnerScopeId ?: return@synchronized false
        if (!route.hasCompleteReplyIdentity || !route.isValidPendingSendRoute()) return@synchronized false
        val localId = message.id.trim().takeIf { it.isNotBlank() } ?: return@synchronized false
        val context = message.pendingSendContext ?: return@synchronized false
        val randomId = context.randomId?.trim()?.takeIf { it.isNotBlank() } ?: return@synchronized false
        val isExplicitRetry =
            message.id.startsWith(ThreadTransientLocalSendIdPrefix) &&
                message.deliveryState.equals(ThreadMessageDeliveryFailed, ignoreCase = true)
        if (!message.isTransientLocalSendingMessage() && !isExplicitRetry) {
            return@synchronized false
        }
        if (failureInjector?.rejectAdmissionSafely() == true) return@synchronized false
        var admitted = false
        runCatching {
            val messageJson = json.encodeToString(message)
            val contextJson = json.encodeToString(context)
            val createdAtMs = message.createdAtEpochMillis ?: nowMillis()
            backend.transactionBlocking {
                val existing =
                    candidateRows(provenance, ownerScopeId)
                        .filter { row -> row.localId == localId || row.randomId == randomId }
                if (existing.size > 1) return@transactionBlocking
                val retainedRoute = existing.singleOrNull()?.also { row ->
                    if (
                        row.localId != localId ||
                        row.randomId != randomId ||
                        !row.matchesRoute(route)
                    ) {
                        return@transactionBlocking
                    }
                }
                if (retainedRoute != null) {
                    val updated = backend.updateThreadPendingSendSending(
                        messageJson = messageJson,
                        pendingContextJson = contextJson,
                        createdAtMs = createdAtMs,
                        environmentId = provenance.environmentId,
                        principalId = provenance.principalId,
                        serverId = provenance.serverId,
                        ownerScopeId = ownerScopeId,
                        authGeneration = provenance.authGeneration,
                        selectionGeneration = provenance.selectionGeneration,
                        routeInstanceKey = retainedRoute.routeInstanceKey,
                        localId = localId,
                        randomId = randomId,
                    )
                    check(updated == 1L) { "pending-send retry update affected $updated rows" }
                } else {
                    backend.insertThreadPendingSend(
                        ThreadPendingSendRow(
                            environmentId = provenance.environmentId,
                            principalId = provenance.principalId,
                            serverId = provenance.serverId,
                            ownerScopeId = ownerScopeId,
                            authGeneration = provenance.authGeneration,
                            selectionGeneration = provenance.selectionGeneration,
                            routeInstanceKey = route.instanceKey,
                            routeSurfaceKind = route.surfaceKind,
                            routeChannelKind = route.channelKind,
                            routeParentConversationKind = route.parentConversationKind?.name,
                            routeTimelineKey = route.timelineKey,
                            routeParentKey = route.parentKey,
                            localId = localId,
                            randomId = randomId,
                            messageJson = messageJson,
                            pendingContextJson = contextJson,
                            status = "sending",
                            createdAtMs = createdAtMs,
                            lastErrorCode = null,
                            lastErrorMessage = null,
                        ),
                    )
                }
                admitted = true
            }
        }.onFailure { admitted = false }
        admitted
    }

    fun restore(
        provenance: ReplyCacheProvenance,
        route: ThreadRouteIdentity,
    ): List<RaftThreadMessageItem> = synchronized(lock) {
        runCatching {
            stableIdentityRows(provenance)
                .mapNotNull { row -> decodeAndValidate(row, route) }
        }.getOrElse { emptyList() }
    }

    fun markFailedForDrain(
        provenance: ReplyCacheProvenance,
        route: ThreadRouteIdentity,
        localId: String,
        errorCode: String?,
        errorMessage: String?,
    ): Boolean = synchronized(lock) {
        runCatching {
            val row =
                stableIdentityRows(provenance)
                    .filter { candidate -> candidate.localId == localId && candidate.matchesRoute(route) }
                    .singleOrNull()
                    ?: return@runCatching false
            backend.updateThreadPendingSendFailureForStableIdentity(
                lastErrorCode = errorCode,
                lastErrorMessage = errorMessage,
                environmentId = provenance.environmentId,
                principalId = provenance.principalId,
                serverId = provenance.serverId,
                routeInstanceKey = row.routeInstanceKey,
                localId = localId,
            ) == 1L
        }.getOrDefault(false)
    }

    fun markFailedForSendOwner(
        provenance: ReplyCacheProvenance,
        route: ThreadRouteIdentity,
        localId: String,
        randomId: String,
        errorCode: String?,
        errorMessage: String?,
    ): Boolean = synchronized(lock) {
        val cleanLocalId = localId.trim().takeIf { it.isNotBlank() } ?: return@synchronized false
        val cleanRandomId = randomId.trim().takeIf { it.isNotBlank() } ?: return@synchronized false
        runCatching {
            val row =
                stableIdentityRows(provenance)
                    .filter { candidate ->
                        candidate.localId == cleanLocalId &&
                            candidate.randomId == cleanRandomId &&
                            candidate.matchesRoute(route)
                    }
                    .singleOrNull()
                    ?: return@runCatching false
            backend.updateThreadPendingSendFailureForSendOwner(
                lastErrorCode = errorCode,
                lastErrorMessage = errorMessage,
                environmentId = provenance.environmentId,
                principalId = provenance.principalId,
                serverId = provenance.serverId,
                routeInstanceKey = row.routeInstanceKey,
                localId = cleanLocalId,
                randomId = cleanRandomId,
            ) == 1L
        }.getOrDefault(false)
    }

    fun markFailed(
        provenance: ReplyCacheProvenance,
        route: ThreadRouteIdentity,
        localId: String,
        errorCode: String?,
        errorMessage: String?,
    ): Boolean = synchronized(lock) {
        val ownerScopeId = provenance.threadPendingSendOwnerScopeId ?: return@synchronized false
        runCatching {
            val row =
                candidateRows(provenance, ownerScopeId)
                    .filter { candidate -> candidate.localId == localId && candidate.matchesRoute(route) }
                    .singleOrNull()
                    ?: return@runCatching false
            backend.updateThreadPendingSendFailure(
                lastErrorCode = errorCode,
                lastErrorMessage = errorMessage,
                environmentId = provenance.environmentId,
                principalId = provenance.principalId,
                serverId = provenance.serverId,
                ownerScopeId = ownerScopeId,
                authGeneration = provenance.authGeneration,
                selectionGeneration = provenance.selectionGeneration,
                routeInstanceKey = row.routeInstanceKey,
                localId = localId,
            ) == 1L
        }.getOrDefault(false)
    }

    fun consume(
        provenance: ReplyCacheProvenance,
        route: ThreadRouteIdentity,
        localId: String,
    ): ConsumeResult = synchronized(lock) {
        val ownerScopeId = provenance.threadPendingSendOwnerScopeId ?: return@synchronized ConsumeResult.Failed
        if (failureInjector?.rejectDeleteSafely() == true) return@synchronized ConsumeResult.Failed
        var result = ConsumeResult.NotFound
        runCatching {
            backend.transactionBlocking {
                val row =
                    candidateRows(provenance, ownerScopeId)
                        .filter { candidate -> candidate.localId == localId && candidate.matchesRoute(route) }
                        .singleOrNull()
                        ?: return@transactionBlocking
                val deleted = backend.deleteThreadPendingSend(
                    environmentId = provenance.environmentId,
                    principalId = provenance.principalId,
                    serverId = provenance.serverId,
                    ownerScopeId = ownerScopeId,
                    authGeneration = provenance.authGeneration,
                    selectionGeneration = provenance.selectionGeneration,
                    routeInstanceKey = row.routeInstanceKey,
                    localId = localId,
                )
                check(deleted == 1L) { "pending-send delete affected $deleted rows" }
                result = ConsumeResult.Deleted
            }
        }.onFailure { result = ConsumeResult.Failed }
        result
    }

    fun consumeCanonicalRandomId(
        provenance: ReplyCacheProvenance,
        route: ThreadRouteIdentity,
        randomId: String,
    ): ConsumeResult = synchronized(lock) {
        val cleanRandomId =
            randomId.trim().takeIf { it.isNotBlank() }
                ?: return@synchronized ConsumeResult.NotFound
        if (!provenance.hasCompleteStableIdentity()) return@synchronized ConsumeResult.Failed
        if (failureInjector?.rejectDeleteSafely() == true) return@synchronized ConsumeResult.Failed
        var result = ConsumeResult.NotFound
        runCatching {
            backend.transactionBlocking {
                val row =
                    stableIdentityRows(provenance)
                        .filter { candidate ->
                            candidate.randomId == cleanRandomId && candidate.matchesRoute(route)
                        }
                        .singleOrNull()
                        ?: return@transactionBlocking
                val deleted = backend.deleteThreadPendingSendByRandomIdForStableIdentity(
                    environmentId = provenance.environmentId,
                    principalId = provenance.principalId,
                    serverId = provenance.serverId,
                    routeInstanceKey = row.routeInstanceKey,
                    randomId = cleanRandomId,
                )
                check(deleted == 1L) { "pending-send randomId delete affected $deleted rows" }
                result = ConsumeResult.Deleted
            }
        }.onFailure { result = ConsumeResult.Failed }
        result
    }

    fun clearForAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): Boolean = synchronized(lock) {
        if (environmentId.isBlank() || principalId.isBlank() || authGeneration < 0L) {
            return@synchronized false
        }
        runCatching {
            backend.deleteThreadPendingSendsForAuthRevision(
                environmentId = environmentId,
                principalId = principalId,
                authGeneration = authGeneration,
            )
        }.isSuccess
    }

    fun rehomeAuthRevision(
        environmentId: String,
        principalId: String,
        fromAuthGeneration: Long,
        toAuthGeneration: Long,
    ): Int = synchronized(lock) {
        if (
            environmentId.isBlank() || principalId.isBlank() ||
            fromAuthGeneration <= 0L || toAuthGeneration <= fromAuthGeneration
        ) {
            return@synchronized 0
        }
        var rehomed = 0
        val succeeded =
            runCatching {
                backend.transactionBlocking {
                    val rows =
                        backend.selectThreadPendingSendsForAuthRevision(
                            environmentId = environmentId,
                            principalId = principalId,
                            authGeneration = fromAuthGeneration,
                        )
                    rows.forEach { row ->
                        val newOwnerScopeId =
                            listOf(
                                row.environmentId,
                                row.principalId,
                                row.serverId,
                                toAuthGeneration.toString(),
                                row.selectionGeneration.toString()
                            ).joinToString("\u001f")
                        backend.rehomeThreadPendingSendAuthRevision(
                            newAuthGeneration = toAuthGeneration,
                            newOwnerScopeId = newOwnerScopeId,
                            environmentId = row.environmentId,
                            principalId = row.principalId,
                            serverId = row.serverId,
                            oldOwnerScopeId = row.ownerScopeId,
                            oldAuthGeneration = fromAuthGeneration,
                            selectionGeneration = row.selectionGeneration,
                            routeInstanceKey = row.routeInstanceKey,
                            localId = row.localId,
                        )
                        rehomed += 1
                    }
                }
            }.isSuccess
        if (succeeded) rehomed else 0
    }

    fun clearForPrincipalBeforeAuthRevision(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): Boolean = synchronized(lock) {
        if (environmentId.isBlank() || principalId.isBlank() || authGeneration < 0L) {
            return@synchronized false
        }
        runCatching {
            backend.deleteThreadPendingSendsForPrincipalBeforeAuthRevision(
                environmentId = environmentId,
                principalId = principalId,
                authGeneration = authGeneration,
            )
        }.isSuccess
    }

    /**
     * RFC v9 §6.3 Guardrail 4: on sign-out (when "Also clear local data" is unchecked), preserve
     * pending sends in MMKV `slockPendingOutbox` marked `awaiting_relogin_confirmation` so they
     * survive sign-out without ever being auto-sent on re-login.
     */
    fun preserveForSignOut(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): Int = synchronized(lock) {
        if (environmentId.isBlank() || principalId.isBlank() || authGeneration < 0L) return@synchronized 0
        runCatching {
            backend.markPendingSendsAwaitingReLoginConfirmation(
                environmentId = environmentId,
                principalId = principalId,
                authGeneration = authGeneration,
            )
        }.getOrDefault(0)
    }

    /** Lists preserved MMKV `slockPendingOutbox` entries requiring user Send/Discard confirmation on re-login. */
    fun listPreservedForReLogin(
        environmentId: String,
        principalId: String,
        currentAuthGeneration: Long,
    ): List<PreservedOutboxEntrySummary> = synchronized(lock) {
        if (environmentId.isBlank() || principalId.isBlank() || currentAuthGeneration < 0L) {
            return@synchronized emptyList()
        }
        runCatching {
            backend.listPreservedOutboxForReLogin(
                environmentId = environmentId,
                principalId = principalId,
                currentAuthGeneration = currentAuthGeneration,
            )
        }.getOrDefault(emptyList())
    }

    /**
     * Explicitly releases preserved pending sends into [currentAuthGeneration] after the user taps
     * **Send** in the re-login confirmation prompt. Never invoked automatically on sign-in.
     */
    fun confirmSendPreservedForReLogin(
        environmentId: String,
        principalId: String,
        currentAuthGeneration: Long,
        selectionGeneration: Long = 1L,
    ): Int = synchronized(lock) {
        if (environmentId.isBlank() || principalId.isBlank() || currentAuthGeneration <= 0L) {
            return@synchronized 0
        }
        runCatching {
            backend.confirmSendPreservedPendingSends(
                environmentId = environmentId,
                principalId = principalId,
                targetAuthGeneration = currentAuthGeneration,
                ownerScopeIdForServer = { serverId ->
                    listOf(
                        environmentId,
                        principalId,
                        serverId,
                        currentAuthGeneration.toString(),
                        selectionGeneration.toString(),
                    ).joinToString("\u001f")
                },
            )
        }.getOrDefault(0)
    }

    /** Discards all preserved outbox entries for `(environmentId, principalId)`. */
    fun discardPreservedForReLogin(
        environmentId: String,
        principalId: String,
    ): Int = synchronized(lock) {
        if (environmentId.isBlank() || principalId.isBlank()) return@synchronized 0
        runCatching { backend.clearPartition(environmentId, principalId) }.getOrDefault(0)
    }

    fun recoverAfterUnreadableSession(
        environmentId: String,
        principalId: String,
        authGeneration: Long,
    ): Int = synchronized(lock) {
        if (environmentId.isBlank() || principalId.isBlank() || authGeneration <= 0L) {
            return@synchronized -1
        }
        var rehomed = 0
        val succeeded =
            runCatching {
                backend.transactionBlocking {
                    backend.selectThreadPendingSendsForPrincipalBeforeAuthRevision(
                        environmentId = environmentId,
                        principalId = principalId,
                        authGeneration = authGeneration,
                    ).forEach { row ->
                        val newOwnerScopeId =
                            listOf(
                                row.environmentId,
                                row.principalId,
                                row.serverId,
                                authGeneration.toString(),
                                row.selectionGeneration.toString()
                            ).joinToString("\u001f")
                        backend.rehomeThreadPendingSendAuthRevision(
                            newAuthGeneration = authGeneration,
                            newOwnerScopeId = newOwnerScopeId,
                            environmentId = row.environmentId,
                            principalId = row.principalId,
                            serverId = row.serverId,
                            oldOwnerScopeId = row.ownerScopeId,
                            oldAuthGeneration = row.authGeneration,
                            selectionGeneration = row.selectionGeneration,
                            routeInstanceKey = row.routeInstanceKey,
                            localId = row.localId,
                        )
                        rehomed += 1
                    }
                    backend.deleteThreadPendingSendsForOtherPrincipals(
                        environmentId = environmentId,
                        principalId = principalId,
                    )
                }
            }.isSuccess
        if (succeeded) rehomed else -1
    }

    private fun candidateRows(
        provenance: ReplyCacheProvenance,
        ownerScopeId: String,
    ): List<ThreadPendingSendRow> =
        backend.selectThreadPendingSendCandidates(
            environmentId = provenance.environmentId,
            principalId = provenance.principalId,
            serverId = provenance.serverId,
            ownerScopeId = ownerScopeId,
            authGeneration = provenance.authGeneration,
            selectionGeneration = provenance.selectionGeneration,
        )

    private fun ReplyCacheProvenance.hasCompleteStableIdentity(): Boolean =
        environmentId.isNotBlank() && principalId.isNotBlank() && serverId.isNotBlank()

    private fun stableIdentityRows(provenance: ReplyCacheProvenance): List<ThreadPendingSendRow> =
        if (!provenance.hasCompleteStableIdentity()) {
            emptyList()
        } else {
            backend.selectThreadPendingSendForStableIdentity(
                environmentId = provenance.environmentId,
                principalId = provenance.principalId,
                serverId = provenance.serverId,
            )
        }

    private fun ThreadPendingSendRow.matchesRoute(route: ThreadRouteIdentity): Boolean =
        persistedRouteOrNull()?.isPendingSendEquivalentTo(route) == true

    private fun ThreadPendingSendRow.persistedRouteOrNull(): ThreadRouteIdentity? {
        if (routeInstanceKey.isBlank() || routeSurfaceKind.isBlank()) return null
        val parentKind =
            routeParentConversationKind?.let { encoded ->
                runCatching { ConversationKind.valueOf(encoded) }.getOrNull() ?: return null
            }
        val route = ThreadRouteIdentity(
            surfaceKind = routeSurfaceKind,
            channelKind = routeChannelKind,
            parentConversationKind = parentKind,
            instanceKey = routeInstanceKey,
            timelineKey = routeTimelineKey,
            parentKey = routeParentKey,
            canRenderTimelineCandidates = !routeTimelineKey.isNullOrBlank(),
        )
        return route.takeIf { it.isValidPendingSendRoute() }
    }

    private fun decodeAndValidate(
        row: ThreadPendingSendRow,
        route: ThreadRouteIdentity,
    ): RaftThreadMessageItem? {
        if (row.status != "sending" && row.status != "failed") return null
        if (!row.matchesRoute(route)) return null
        return runCatching {
            val context = json.decodeFromString<RaftThreadPendingSendContext>(row.pendingContextJson)
            val message = json.decodeFromString<RaftThreadMessageItem>(row.messageJson)
            val messageContext = message.pendingSendContext
            if (
                message.id != row.localId ||
                messageContext?.randomId?.trim() != context.randomId?.trim() ||
                row.randomId.trim() != context.randomId?.trim() ||
                context.randomId.isNullOrBlank() ||
                messageContext == null ||
                messageContext.randomId.isNullOrBlank()
            ) return@runCatching null
            message.copy(
                pendingSendContext = context,
                randomId = row.randomId.ifBlank { context.randomId },
                deliveryState = if (row.status == "failed") ThreadMessageDeliveryFailed else ThreadMessageDeliverySending,
                pendingSendErrorCode = row.lastErrorCode,
                pendingSendErrorMessage = row.lastErrorMessage,
            )
        }.getOrNull()
    }
}

/**
 * Test-only failure injection for the durable pending-send boundary.
 */
internal data class ThreadPendingSendJournalFailureInjector(
    val rejectAdmission: () -> Boolean = { false },
    val rejectDelete: () -> Boolean = { false },
) {
    fun rejectAdmissionSafely(): Boolean = runCatching { rejectAdmission() }.getOrDefault(true)

    fun rejectDeleteSafely(): Boolean = runCatching { rejectDelete() }.getOrDefault(true)
}
