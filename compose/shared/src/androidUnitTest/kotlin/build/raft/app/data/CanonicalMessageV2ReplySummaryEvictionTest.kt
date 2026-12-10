@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.CanonicalMessageV2BaselineCoordinator
import build.raft.app.network.sync.CanonicalMessageV2Coverage
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.CanonicalMessageV2RetentionPolicy
import build.raft.app.network.sync.CanonicalMessageV2SegmentSource
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.RaftStoredThreadReplyWindowRow
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SqlDelightCanonicalMessageV2Store
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.TopLevelScopeRefV2
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #proj-mobile:#606 (#6654 follow-up): the reply summaries stored per parent (`threadReplySummaryEntity`,
 * schema v13) are deleted with the conversation the message store evicts, in the same transaction —
 * retention (scope cap), lost access to a conversation (clearScope), and a whole server partition
 * (server removal, Settings clear cache, sign-out with "also clear local data"). Other conversations,
 * servers and principals keep theirs.
 */
class CanonicalMessageV2ReplySummaryEvictionTest {
    private val env = "env-606"

    @Test
    fun retentionEvictingAConversationDeletesItsSummariesAndKeepsTheOthers() = withFreshDatabase { db ->
        var clock = 100L
        val store =
            SqlDelightCanonicalMessageV2Store(
                database = db,
                now = { clock },
                retention = CanonicalMessageV2RetentionPolicy(maxScopesPerPartition = 1),
            )
        val summaries = SqlDelightRaftThreadReplyWindowStorage(db, now = { clock })
        val part = partition("server-1", "u-a")
        val evictedPage = page("server-1", "u-a", "ch-1")
        val keptPage = page("server-1", "u-a", "ch-2")
        val otherPrincipalPage = page("server-1", "u-b", "ch-1")
        listOf(evictedPage, keptPage, otherPrincipalPage).forEach { summaries.write(it, rows("m1", "m2"), emptyList(), 500) }

        store.applyCoverage(
            scope = SyncScopeKey(part, "ch-1", "channel"),
            envelopes = listOf(envelope("server-1", "ch-1", "m1", 1L)),
            coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
            revAtRequest = 0L,
            userDriven = true,
        )
        clock = 200L
        val result =
            store.applyCoverage(
                scope = SyncScopeKey(part, "ch-2", "channel"),
                // Message ids are unique per partition: another conversation's message is another id.
                envelopes = listOf(envelope("server-1", "ch-2", "m3", 1L)),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )

        assertEquals(setOf(SyncScopeKey(part, "ch-1", "channel")), result.evictedScopes)
        assertEquals(emptyList(), parents(db, evictedPage))
        assertEquals(listOf("m1", "m2"), parents(db, keptPage))
        assertEquals(listOf("m1", "m2"), parents(db, otherPrincipalPage))
    }

    @Test
    fun clearingAConversationDeletesOnlyItsSummaries() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 1L })
        val summaries = SqlDelightRaftThreadReplyWindowStorage(db, now = { 1L })
        val part = partition("server-1", "u-a")
        val lostPage = page("server-1", "u-a", "ch-1")
        val keptPage = page("server-1", "u-a", "ch-2")
        val sameIdOtherKind = page("server-1", "u-a", "ch-1", kind = "dm")
        listOf(lostPage, keptPage, sameIdOtherKind).forEach { summaries.write(it, rows("m1"), emptyList(), 500) }

        store.clearScope(SyncScopeKey(part, "ch-1", "channel"))

        assertEquals(emptyList(), parents(db, lostPage))
        assertEquals(listOf("m1"), parents(db, keptPage))
        assertEquals(listOf("m1"), parents(db, sameIdOtherKind))
    }

    @Test
    fun clearingAServerPartitionDeletesItsSummariesAndKeepsOtherServersAndPrincipals() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 1L })
        val summaries = SqlDelightRaftThreadReplyWindowStorage(db, now = { 1L })
        val removed = listOf(page("server-1", "u-a", "ch-1"), page("server-1", "u-a", "ch-2", kind = "dm"))
        val otherServer = page("server-2", "u-a", "ch-1")
        val otherPrincipal = page("server-1", "u-b", "ch-1")
        (removed + otherServer + otherPrincipal).forEach { summaries.write(it, rows("m1"), emptyList(), 500) }

        store.clearPartition(partition("server-1", "u-a"))

        removed.forEach { assertEquals(emptyList(), parents(db, it)) }
        assertEquals(listOf("m1"), parents(db, otherServer))
        assertEquals(listOf("m1"), parents(db, otherPrincipal))
    }

    @Test
    fun signOutClearOfTheAccountDeletesItsSummariesOnEveryStoredServer() = withFreshDatabase { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 1L })
        val engine =
            CanonicalMessageV2GenerationEngine(
                coordinator = CanonicalMessageV2BaselineCoordinator(),
                store = store,
                snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
            )
        val summaries = SqlDelightRaftThreadReplyWindowStorage(db, now = { 1L })
        listOf("server-1", "server-2").forEach { server ->
            store.applyCoverage(
                scope = SyncScopeKey(partition(server, "u-a"), "ch-1", "channel"),
                envelopes = listOf(envelope(server, "ch-1", "m1", 1L)),
                coverage = CanonicalMessageV2Coverage(1L, 1L, true, true, CanonicalMessageV2SegmentSource.Latest),
                revAtRequest = 0L,
                userDriven = true,
            )
        }
        val signedOut = listOf(page("server-1", "u-a", "ch-1"), page("server-2", "u-a", "ch-1"))
        val otherAccount = page("server-1", "u-b", "ch-1")
        (signedOut + otherAccount).forEach { summaries.write(it, rows("m1"), emptyList(), 500) }

        // No server ids passed: the partitions come from the stored messages themselves.
        val cleared = engine.clearPrincipalPartitions(environmentId = env, principalId = "u-a")

        assertEquals(2, cleared)
        signedOut.forEach { assertEquals(emptyList(), parents(db, it)) }
        assertEquals(listOf("m1"), parents(db, otherAccount))
    }

    private fun partition(serverId: String, principalId: String) =
        DurablePartitionKey(
            environmentId = env,
            serverId = serverId,
            principalId = principalId,
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
        )

    private fun page(serverId: String, principalId: String, scopeId: String, kind: String = "channel") =
        ThreadRepliesPageIdentity(serverId, principalId, kind, scopeId)

    private fun rows(vararg parentMessageIds: String) =
        parentMessageIds.map { RaftStoredThreadReplyWindowRow(it, "thread-$it", 1, "{}") }

    private fun parents(db: RaftSqlDatabase, page: ThreadRepliesPageIdentity): List<String> =
        db.queries.selectRecentThreadReplySummaries(page.serverId, page.principalId, page.parentScopeKind, page.parentScopeId, 100L)
            .executeAsList()
            .map { it.parentMessageId }
            .sorted()

    private fun envelope(serverId: String, channelId: String, id: String, seq: Long) =
        CanonicalMessageEnvelopeV2(
            fact =
                CanonicalMessageNodeV2(
                    id = id,
                    seq = seq,
                    senderType = "user",
                    senderId = "u-a",
                    content = "body $id",
                    messageType = "chat",
                    createdAt = "2026-12-10T10:00:0$seq.000Z",
                    senderName = "Owner A",
                    bodyRevision = "1",
                    replyCount = 1,
                ),
            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel(serverId, channelId)),
        )

    private fun withFreshDatabase(block: suspend (RaftSqlDatabase) -> Unit) {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            RaftSqlDatabase.Schema.create(driver).value
            runBlocking { block(RaftSqlDatabase(driver)) }
        }
    }
}
