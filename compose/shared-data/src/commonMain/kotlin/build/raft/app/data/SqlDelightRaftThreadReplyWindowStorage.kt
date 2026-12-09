package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.network.sync.RaftStoredThreadReplyWindowRow
import build.raft.app.network.sync.RaftThreadReplyWindowStorage
import build.raft.app.network.sync.ThreadRepliesPageIdentity

/**
 * [RaftThreadReplyWindowStorage] on the `threadReplySummaryEntity` table (schema v13), one row per
 * thread parent message. Driver calls block, so they run off the store dispatcher like every other
 * [RaftSqlDatabase] access.
 */
@RaftCoreInternalApi class SqlDelightRaftThreadReplyWindowStorage(
    private val database: RaftSqlDatabase,
    private val now: () -> Long,
) : RaftThreadReplyWindowStorage {
    override suspend fun readParents(
        page: ThreadRepliesPageIdentity,
        parentMessageIds: Collection<String>,
    ): List<RaftStoredThreadReplyWindowRow> {
        if (parentMessageIds.isEmpty()) return emptyList()
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries
                .selectThreadReplySummariesForParents(
                    serverId = page.serverId,
                    principalId = page.principalId,
                    parentScopeKind = page.parentScopeKind,
                    parentScopeId = page.parentScopeId,
                    parentMessageIds = parentMessageIds,
                ) { parentMessageId, threadChannelId, windowJson ->
                    RaftStoredThreadReplyWindowRow(parentMessageId, threadChannelId, replyCount = 0, windowJson = windowJson)
                }
                .executeAsList()
        }
    }

    override suspend fun readRecent(page: ThreadRepliesPageIdentity, limit: Int): List<RaftStoredThreadReplyWindowRow> =
        RaftStoreThreading.runOffStoreDispatcher {
            database.queries
                .selectRecentThreadReplySummaries(
                    serverId = page.serverId,
                    principalId = page.principalId,
                    parentScopeKind = page.parentScopeKind,
                    parentScopeId = page.parentScopeId,
                    limit = limit.toLong(),
                ) { parentMessageId, threadChannelId, windowJson ->
                    RaftStoredThreadReplyWindowRow(parentMessageId, threadChannelId, replyCount = 0, windowJson = windowJson)
                }
                .executeAsList()
        }

    override suspend fun write(
        page: ThreadRepliesPageIdentity,
        upserts: List<RaftStoredThreadReplyWindowRow>,
        deletes: Collection<String>,
        maxParentsPerPage: Int,
        replaceExisting: Boolean,
    ) {
        if (upserts.isEmpty() && deletes.isEmpty()) return
        RaftStoreThreading.runOffStoreDispatcher {
            val writtenAt = now()
            database.queries.transaction {
                deletes.forEach { parentMessageId ->
                    database.queries.deleteThreadReplySummary(
                        page.serverId,
                        page.principalId,
                        page.parentScopeKind,
                        page.parentScopeId,
                        parentMessageId,
                    )
                }
                upserts.forEach { row ->
                    val insert =
                        if (replaceExisting) {
                            database.queries::upsertThreadReplySummary
                        } else {
                            database.queries::insertThreadReplySummaryIfAbsent
                        }
                    insert(
                        page.serverId,
                        page.principalId,
                        page.parentScopeKind,
                        page.parentScopeId,
                        row.parentMessageId,
                        row.threadChannelId,
                        row.replyCount.toLong(),
                        row.windowJson,
                        writtenAt,
                    )
                }
                database.queries
                    .selectThreadReplySummaryParentsBeyondLimit(
                        page.serverId,
                        page.principalId,
                        page.parentScopeKind,
                        page.parentScopeId,
                        maxParentsPerPage.coerceAtLeast(0).toLong(),
                    )
                    .executeAsList()
                    .forEach { parentMessageId ->
                        database.queries.deleteThreadReplySummary(
                            page.serverId,
                            page.principalId,
                            page.parentScopeKind,
                            page.parentScopeId,
                            parentMessageId,
                        )
                    }
            }
        }
    }

    override suspend fun clearAll() {
        RaftStoreThreading.runOffStoreDispatcher {
            database.queries.transaction {
                database.queries.deleteAllThreadReplySummaries()
                database.queries.deleteSnapshotScope(RaftThreadReplyWindowSnapshotScope)
            }
        }
    }

    override suspend fun dropServer(serverId: String, principalId: String?) {
        RaftStoreThreading.runOffStoreDispatcher {
            if (principalId == null) {
                database.queries.deleteThreadReplySummariesForServer(serverId)
            } else {
                database.queries.deleteThreadReplySummariesForServerPrincipal(serverId, principalId)
            }
        }
    }

    override suspend fun takeLegacyPages(): Map<String, String> =
        RaftStoreThreading.runOffStoreDispatcher {
            database.queries.transactionWithResult {
                val pages =
                    database.queries.selectSnapshotIds(RaftThreadReplyWindowSnapshotScope).executeAsList()
                        .mapNotNull { id ->
                            database.queries.selectSnapshot(RaftThreadReplyWindowSnapshotScope, id).executeAsOneOrNull()
                                ?.let { value -> id to value }
                        }
                        .toMap()
                database.queries.deleteSnapshotScope(RaftThreadReplyWindowSnapshotScope)
                pages
            }
        }
}

/**
 * Schema v12 `localSnapshotEntity` scope of the per-conversation reply-window JSON snapshots; read once
 * to import them into `threadReplySummaryEntity`, then deleted. Keep the spelling stable.
 */
@RaftCoreInternalApi const val RaftThreadReplyWindowSnapshotScope = "raft_thread_reply_windows_v1"
