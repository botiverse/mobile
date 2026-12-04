package build.raft.app.network.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.data.RaftSqlDatabase
import build.raft.messagesync.core.MessageWindowDiffKind
import build.raft.messagesync.core.MessageWindowDirection
import build.raft.messagesync.core.MessageWindowProof
import build.raft.messagesync.core.MessageWindowRowSnapshot
import build.raft.messagesync.core.SyncMessageSegment
import build.raft.messagesync.core.classifyMessageWindowDiff
import build.raft.messagesync.core.deriveScopeCoverageSummary
import build.raft.messagesync.core.evaluateWholeWindowReplacement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Replays the shared whole-window replacement JSON contract vectors
 * (`sync/message-window-replacement.v1.vector.json`, `#proj-desktop:#72` /
 * `desktop.boot-first-paint.v1`) against both `:message-sync-core` pure window replacement &
 * coverage logic and real in-memory SQLite [SqlDelightCanonicalMessageV2Store].
 */
class MessageWindowReplacementVectorTest {
    private val vector by lazy {
        val bytes =
            checkNotNull(javaClass.getResourceAsStream("/sync/message-window-replacement.v1.vector.json")) {
                "missing /sync/message-window-replacement.v1.vector.json"
            }.readBytes()
        Json.parseToJsonElement(bytes.decodeToString()).jsonObject
    }

    @Test
    fun allThreeWholeWindowReplacementVectorsPassCoreAndSqliteStore() {
        assertEquals("message-window-replacement.v1", vector.str("contract"))
        assertEquals(1, vector.getValue("schemaVersion").jsonPrimitive.int)
        val cases = vector.getValue("cases").jsonArray.map { it.jsonObject }
        assertEquals(listOf("appended", "changed", "empty+headAtVerify"), cases.map { it.str("kind") })

        cases.forEach { case ->
            val id = case.str("id")
            val scopeObj = case.getValue("scope").jsonObject
            val serverId = scopeObj.str("serverId")
            val scopeKind = scopeObj.str("scopeKind")
            val scopeId = scopeObj.str("scopeId")
            val partition = DurablePartitionKey(serverId, "principal-a", SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID, "env-test")
            val scope = SyncScopeKey(partition, scopeId, scopeKind)

            val cachedObj = case.getValue("cached").jsonObject
            val cachedRows = cachedObj.getValue("messages").jsonArray.map { it.jsonObject.toRowSnapshot() }
            val cachedEnvelopes = cachedObj.getValue("messages").jsonArray.map { it.jsonObject.toEnvelope(serverId, scopeId) }
            val cachedCursor = cachedObj.getValue("cursor").jsonObject.toPersistedCursor()

            val freshObj = case.getValue("fresh").jsonObject
            val freshRows = freshObj.getValue("messages").jsonArray.map { it.jsonObject.toRowSnapshot() }
            val freshEnvelopes = freshObj.getValue("messages").jsonArray.map { it.jsonObject.toEnvelope(serverId, scopeId) }
            val windowObj = freshObj.getValue("messageWindow").jsonObject
            val direction = MessageWindowDirection.entries.first { it.wire == windowObj.str("direction") }
            val coveredAfterSeq = windowObj.getValue("coveredAfterSeq").jsonPrimitive.long
            val coveredThroughSeq = windowObj.getValue("coveredThroughSeq").jsonPrimitive.long
            val completeThroughLatest = windowObj.getValue("completeThroughLatest").jsonPrimitive.boolean
            val historyLimited = windowObj.getValue("historyLimited").jsonPrimitive.boolean

            val proof =
                MessageWindowProof(
                    direction = direction,
                    coveredAfterSeq = coveredAfterSeq,
                    coveredThroughSeq = coveredThroughSeq,
                    completeThroughLatest = completeThroughLatest,
                    historyLimited = historyLimited,
                )

            val expected = case.getValue("expected").jsonObject
            val expectedMessages = expected.getValue("resultingMessages").jsonArray.map { it.jsonObject.toRowSnapshot() }
            val expectedSegmentObj = expected.getValue("segment").jsonObject
            val expectedCursor = expected.getValue("cursor").jsonObject.toPersistedCursor()
            val expectedSummary = expected.getValue("coverageSummary").jsonObject

            // 1. Pure :message-sync-core whole-window replacement & diff classification.
            val replacement = evaluateWholeWindowReplacement(previous = cachedRows, fresh = freshRows, proof = proof)
            assertEquals(expected.str("diff"), replacement.diffKind.wire, "$id: diffKind")
            assertEquals(expectedMessages, replacement.resultingWindow, "$id: resultingWindow")
            assertEquals(expected.strList("appendedMessageIds"), replacement.appendedMessageIds, "$id: appendedMessageIds")
            assertEquals(expected.strList("evictedMessageIds"), replacement.evictedMessageIds, "$id: evictedMessageIds")

            val coreSegment = assertNotNull(replacement.segment, "$id: core segment must be non-null")
            assertEquals(expectedSegmentObj.getValue("lowSeq").jsonPrimitive.long, coreSegment.lowSeq, "$id: core lowSeq")
            assertEquals(expectedSegmentObj.getValue("highSeq").jsonPrimitive.long, coreSegment.highSeq, "$id: core highSeq")
            assertEquals(expectedSegmentObj.getValue("reachesOldest").jsonPrimitive.boolean, coreSegment.reachesOldest, "$id: core reachesOldest")
            assertEquals(expectedSegmentObj.getValue("headAtVerify").jsonPrimitive.boolean, coreSegment.headAtVerify, "$id: core headAtVerify")

            val summary =
                deriveScopeCoverageSummary(
                    segments = listOf(coreSegment),
                    localCanonicalCount = replacement.resultingWindow.size,
                    localPreviewCount = 0,
                    knownReplyCount = null,
                    historyLimited = historyLimited,
                )
            assertEquals(expectedSummary.getValue("reachesOldest").jsonPrimitive.boolean, summary.reachesOldest, "$id: summary reachesOldest")
            assertEquals(expectedSummary.getValue("headAtVerify").jsonPrimitive.boolean, summary.headAtVerify, "$id: summary headAtVerify")
            assertEquals(expectedSummary.getValue("hasOlderGap").jsonPrimitive.boolean, summary.hasOlderGap, "$id: summary hasOlderGap")
            assertEquals(expectedSummary.getValue("hasNewerGap").jsonPrimitive.boolean, summary.hasNewerGap, "$id: summary hasNewerGap")
            assertEquals(expectedSummary.getValue("hasLocalCoverage").jsonPrimitive.boolean, summary.hasLocalCoverage, "$id: summary hasLocalCoverage")

            // 2. CanonicalMessageV2Coverage.fromMessageWindow parity.
            val coverage =
                assertNotNull(
                    CanonicalMessageV2Coverage.fromMessageWindow(
                        coveredAfterSeq = coveredAfterSeq,
                        coveredThroughSeq = coveredThroughSeq,
                        completeThroughLatest = completeThroughLatest,
                        historyLimited = historyLimited,
                        source = CanonicalMessageV2SegmentSource.Latest,
                    ),
                    "$id: fromMessageWindow must produce coverage",
                )
            assertEquals(coreSegment.lowSeq, coverage.lowSeq, "$id: coverage lowSeq")
            assertEquals(coreSegment.highSeq, coverage.highSeq, "$id: coverage highSeq")
            assertEquals(coreSegment.reachesOldest, coverage.reachesOldest, "$id: coverage reachesOldest")
            assertEquals(coreSegment.headAtVerify, coverage.headAtVerify, "$id: coverage headAtVerify")

            // 3. Real SQLite SqlDelightCanonicalMessageV2Store whole-window replacement.
            withFreshDatabase { database ->
                var clock = 1_000L
                val store = SqlDelightCanonicalMessageV2Store(database = database, now = { clock })
                store.applySnapshot(CanonicalMessageV2SnapshotFrame(scope, cachedEnvelopes, cachedCursor))

                val freshCursor =
                    PersistedCursor(
                        latestSeq = freshEnvelopes.maxOfOrNull { it.fact.seq } ?: coveredThroughSeq,
                        oldestLoadedSeq = freshEnvelopes.minOfOrNull { it.fact.seq },
                        newestLoadedSeq = freshEnvelopes.maxOfOrNull { it.fact.seq },
                        hasLoadedOldest = coverage.reachesOldest,
                        hasLoadedNewest = coverage.headAtVerify,
                    )
                clock = 2_000L
                store.applySnapshot(CanonicalMessageV2SnapshotFrame(scope, freshEnvelopes, freshCursor))

                val restored = store.restore(scope)
                val restoredSnapshots =
                    restored.envelopes.map { envelope ->
                        MessageWindowRowSnapshot(
                            id = envelope.fact.id,
                            seq = envelope.fact.seq,
                            content = envelope.fact.content,
                            bodyRevision = envelope.fact.bodyRevision,
                            editedAt = envelope.fact.editedAt,
                            deletedAt = envelope.fact.deletedAt,
                        )
                    }
                assertEquals(expectedMessages, restoredSnapshots, "$id: SQLite restored window")
                assertEquals(expectedCursor, restored.cursor, "$id: SQLite restored cursor")

                val storedSegments = store.readSegments(scope)
                assertEquals(1, storedSegments.size, "$id: expected single normalized head segment")
                val segment = storedSegments.single()
                assertEquals(expectedSegmentObj.getValue("lowSeq").jsonPrimitive.long, segment.lowSeq, "$id: SQLite lowSeq")
                assertEquals(expectedSegmentObj.getValue("highSeq").jsonPrimitive.long, segment.highSeq, "$id: SQLite highSeq")
                assertEquals(expectedSegmentObj.getValue("reachesOldest").jsonPrimitive.boolean, segment.reachesOldest, "$id: SQLite reachesOldest")
                assertEquals(expectedSegmentObj.getValue("headAtVerify").jsonPrimitive.boolean, segment.headAtVerify, "$id: SQLite headAtVerify")
                assertEquals(expectedSegmentObj.getValue("isEmptyBaseline").jsonPrimitive.boolean, segment.isEmptyBaseline, "$id: SQLite isEmptyBaseline")

                val oldestSeq = restored.envelopes.minOfOrNull { it.fact.seq }
                val newestSeq = restored.envelopes.maxOfOrNull { it.fact.seq }
                assertTrue(
                    CanonicalMessageV2SegmentAlgebra.reachesOldestAt(oldestSeq, storedSegments, hasOlderStored = false),
                    "$id: reachesOldestAt must hold after replacement",
                )
                assertTrue(
                    CanonicalMessageV2SegmentAlgebra.reachesHeadAt(newestSeq, storedSegments, hasNewerStored = false),
                    "$id: reachesHeadAt must hold after replacement",
                )
                // Re-classifying restored window against cached window yields the exact expected diff classification.
                assertEquals(
                    expected.str("diff"),
                    classifyMessageWindowDiff(previous = cachedRows, fresh = restoredSnapshots).wire,
                    "$id: SQLite round-trip diff classification",
                )
                // Re-running coverage summary over stored segments matches expected summary.
                val storedSyncSegments =
                    storedSegments.map {
                        SyncMessageSegment(
                            lowSeq = it.lowSeq,
                            highSeq = it.highSeq,
                            reachesOldest = it.reachesOldest,
                            headAtVerify = it.headAtVerify,
                        )
                    }
                val storedSummary =
                    deriveScopeCoverageSummary(
                        segments = storedSyncSegments,
                        localCanonicalCount = restoredSnapshots.size,
                        localPreviewCount = 0,
                        knownReplyCount = null,
                        historyLimited = historyLimited,
                    )
                assertEquals(summary, storedSummary, "$id: SQLite coverage summary matches core summary")
            }
        }
    }

    @Test
    fun identicalCachedAndFreshWindowClassifiesAsUnchanged() {
        val window =
            listOf(
                MessageWindowRowSnapshot(id = "msg-1", seq = 1L, content = "hello", bodyRevision = "1"),
                MessageWindowRowSnapshot(id = "msg-2", seq = 2L, content = "world", bodyRevision = "1"),
            )
        val proof =
            MessageWindowProof(
                direction = MessageWindowDirection.Latest,
                coveredAfterSeq = 0L,
                coveredThroughSeq = 2L,
                completeThroughLatest = true,
                historyLimited = false,
            )
        val result = evaluateWholeWindowReplacement(previous = window, fresh = window, proof = proof)
        assertEquals(MessageWindowDiffKind.Unchanged, result.diffKind)
        assertEquals("unchanged", result.diffKind.wire)
        assertEquals(window, result.resultingWindow)
        assertEquals(emptyList(), result.appendedMessageIds)
        assertEquals(emptyList(), result.evictedMessageIds)
        assertEquals(SyncMessageSegment(1L, 2L, reachesOldest = true, headAtVerify = true), result.segment)
    }

    private fun withFreshDatabase(block: suspend (RaftSqlDatabase) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            RaftSqlDatabase.Schema.create(driver).value
            runBlocking { block(RaftSqlDatabase(driver)) }
        } finally {
            driver.close()
        }
    }

    private fun JsonObject.str(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.strOrNull(key: String): String? =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private fun JsonObject.longOrNull(key: String): Long? =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.longOrNull

    private fun JsonObject.strList(key: String): List<String> =
        getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun JsonObject.toRowSnapshot(): MessageWindowRowSnapshot =
        MessageWindowRowSnapshot(
            id = str("id"),
            seq = getValue("seq").jsonPrimitive.long,
            content = str("content"),
            bodyRevision = strOrNull("bodyRevision"),
            editedAt = strOrNull("editedAt"),
            deletedAt = strOrNull("deletedAt"),
        )

    private fun JsonObject.toEnvelope(serverId: String, scopeId: String): CanonicalMessageEnvelopeV2 =
        CanonicalMessageEnvelopeV2(
            fact =
                CanonicalMessageNodeV2(
                    id = str("id"),
                    seq = getValue("seq").jsonPrimitive.long,
                    senderType = "human",
                    senderId = "human-a",
                    content = str("content"),
                    messageType = "chat",
                    createdAt = str("createdAt"),
                    senderName = "Ada",
                    deletedAt = strOrNull("deletedAt"),
                    bodyRevision = strOrNull("bodyRevision"),
                    editedAt = strOrNull("editedAt"),
                ),
            context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel(serverId, scopeId)),
        )

    private fun JsonObject.toPersistedCursor(): PersistedCursor =
        PersistedCursor(
            latestSeq = longOrNull("latestSeq"),
            oldestLoadedSeq = longOrNull("oldestLoadedSeq"),
            newestLoadedSeq = longOrNull("newestLoadedSeq"),
            hasLoadedOldest = getValue("hasLoadedOldest").jsonPrimitive.boolean,
            hasLoadedNewest = getValue("hasLoadedNewest").jsonPrimitive.boolean,
        )
}
