package build.raft.app.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.ReplyCacheProvenance
import build.raft.app.ThreadRouteIdentity
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.network.sync.CANONICAL_MESSAGE_V2_EXACT_KEYS
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.CanonicalMessageV2BaselineCoordinator
import build.raft.app.network.sync.CanonicalMessageV2Coverage
import build.raft.app.network.sync.CanonicalMessageV2SegmentSource
import build.raft.app.network.sync.CanonicalMessageV2DecodeResult
import build.raft.app.network.sync.CanonicalMessageV2DurableAccessEvictor
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.CanonicalMessageV2PreviewCommitResult
import build.raft.app.network.sync.CanonicalMessageV2SnapshotFrame
import build.raft.app.network.sync.CanonicalMessageV2ThreadParent
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.MessagePreviewRecord
import build.raft.app.network.sync.MessagePreviewSource
import build.raft.app.network.sync.MessageRefV2
import build.raft.app.network.sync.MessageSyncEngineMetrics
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.ProductionFace
import build.raft.app.network.sync.ReplyMembershipV2
import build.raft.app.network.sync.ReplyScopeRefV2
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SqlDelightCanonicalMessageV2Store
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.network.sync.decodeCanonicalFact
import build.raft.app.network.sync.decodeCanonicalMessageV2
import build.raft.app.network.sync.decodeCanonicalMessageWire
import build.raft.app.network.sync.encodeCanonicalFact
import build.raft.app.network.sync.encodeCanonicalMessageV2
import build.raft.app.network.sync.toThreadMessageItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.thread.ThreadMessageDeliverySending
import java.nio.file.Files
import kotlin.io.path.deleteIfExists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class MessageSyncEnginePhase1aStoreTest {

    private val partitionA = DurablePartitionKey(
        serverId = "server-a",
        principalId = "principal-a",
        consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
        environmentId = "env-test",
    )
    private val channelScope = SyncScopeKey(partitionA, "chan-a", "channel")
    private val privateScope = SyncScopeKey(partitionA, "priv-b", "private")
    private val dmScope = SyncScopeKey(partitionA, "dm-c", "dm")
    private val replyScopeUnderPrivate = SyncScopeKey(partitionA, "thread-priv-1", "thread")
    private val orphanReplyScope = SyncScopeKey(partitionA, "thread-orphan-priv", "thread")

    private fun fact(
        id: String,
        seq: Long,
        content: String = "body-$seq",
        bodyRevision: String? = null,
        editedAt: String? = null,
        updatedAt: String? = null,
        deletedAt: String? = null,
    ) = CanonicalMessageNodeV2(
        id = id,
        seq = seq,
        senderType = "user",
        senderId = "u1",
        content = content,
        messageType = "chat",
        createdAt = "2026-12-01T10:00:00.000Z",
        senderName = "Alice",
        deletedAt = deletedAt,
        bodyRevision = bodyRevision,
        editedAt = editedAt,
        updatedAt = updatedAt,
    )

    private fun topEnvelope(scopeKind: String, scopeId: String, node: CanonicalMessageNodeV2): CanonicalMessageEnvelopeV2 {
        val topScope = when (scopeKind) {
            "private" -> TopLevelScopeRefV2.Private("server-a", scopeId)
            "dm" -> TopLevelScopeRefV2.DirectMessage("server-a", scopeId)
            else -> TopLevelScopeRefV2.Channel("server-a", scopeId)
        }
        return CanonicalMessageEnvelopeV2(
            fact = node,
            context = CanonicalConversationContextV2.TopLevel(topScope),
        )
    }

    private fun replyEnvelope(
        threadId: String,
        parentScopeKind: String,
        parentScopeId: String,
        rootId: String,
        node: CanonicalMessageNodeV2,
    ): CanonicalMessageEnvelopeV2 {
        val parentScope = when (parentScopeKind) {
            "private" -> TopLevelScopeRefV2.Private("server-a", parentScopeId)
            "dm" -> TopLevelScopeRefV2.DirectMessage("server-a", parentScopeId)
            else -> TopLevelScopeRefV2.Channel("server-a", parentScopeId)
        }
        val replyRef = ReplyScopeRefV2("server-a", threadId)
        val rootRef = MessageRefV2("server-a", rootId)
        return CanonicalMessageEnvelopeV2(
            fact = node,
            context = CanonicalConversationContextV2.Thread(
                replyScope = replyRef,
                parentTopLevelScope = parentScope,
                rootMessageRef = rootRef,
            ),
            replyMembership = ReplyMembershipV2(root = rootRef, parentScope = replyRef),
        )
    }

    @Test
    fun canonicalVersionMetadataRoundTripsAcrossWireCodecsAndOmitsWhenNull() {
        val withMeta = topEnvelope(
            "channel",
            "chan-a",
            fact(
                id = "m1",
                seq = 1,
                content = "Edited text",
                bodyRevision = "12",
                editedAt = "2026-12-01T10:05:00.000Z",
                updatedAt = "2026-12-01T10:06:00.000Z",
            ),
        )
        val bytes = encodeCanonicalMessageV2(withMeta, "server-a")
        assertTrue(bytes.contains(""""bodyRevision":"12""""))
        assertTrue(bytes.contains(""""editedAt":"2026-12-01T10:05:00.000Z""""))
        assertTrue(bytes.contains(""""updatedAt":"2026-12-01T10:06:00.000Z""""))
        val decoded = assertIs<CanonicalMessageV2DecodeResult.Accepted>(decodeCanonicalMessageV2(bytes, "server-a"))
        assertEquals("12", decoded.envelope.fact.bodyRevision)
        assertEquals("2026-12-01T10:05:00.000Z", decoded.envelope.fact.editedAt)
        assertEquals("2026-12-01T10:06:00.000Z", decoded.envelope.fact.updatedAt)
        val threadItem = assertNotNull(decoded.envelope.toThreadMessageItem(currentUserId = null))
        assertEquals(12L, threadItem.bodyRevision)
        assertEquals("2026-12-01T10:05:00.000Z", threadItem.editedAt)

        // Backward-compatible omission when null.
        val withoutMeta = topEnvelope("channel", "chan-a", fact("m2", 2))
        val legacyBytes = encodeCanonicalMessageV2(withoutMeta, "server-a")
        assertFalse(legacyBytes.contains(""""bodyRevision""""))
        assertFalse(legacyBytes.contains(""""editedAt""""))
        assertFalse(legacyBytes.contains(""""updatedAt""""))

        // Tampered non-canonical bodyRevision / timestamps are rejected strictly.
        listOf("null", "\"\"", "\"0\"", "\"01\"", "\"-2\"", "12").forEach { bad ->
            val tampered = legacyBytes.replace(""","replyCount":0}""", ""","replyCount":0,"bodyRevision":$bad}""")
            assertEquals(
                CanonicalMessageV2DecodeResult.Rejected(CANONICAL_MESSAGE_V2_EXACT_KEYS),
                decodeCanonicalMessageV2(tampered, "server-a"),
                "bad bodyRevision=$bad",
            )
        }

        // Wire decoder + V1 CanonicalFactCodec round-trip.
        val raw = Json.parseToJsonElement(
            """
            {
              "id": "m-wire",
              "seq": 5,
              "channelId": "chan-a",
              "senderType": "user",
              "senderId": "u1",
              "senderName": "Alice",
              "messageType": "chat",
              "content": "Wire edited",
              "createdAt": "2026-12-01T10:00:00.000Z",
              "updatedAt": "2026-12-01T10:06:00.000Z",
              "editedAt": "2026-12-01T10:05:00.000Z",
              "bodyRevision": "10",
              "randomId": null,
              "threadId": null,
              "mentions": [],
              "attachments": [],
              "reactions": [],
              "conversationContext": { "channelType": "channel" }
            }
            """.trimIndent(),
        ).jsonObject
        val carry = assertNotNull(decodeCanonicalMessageWire(raw, ProductionFace.EnrichedUpdated))
        assertEquals("10", carry.row.bodyRevision)
        assertEquals("2026-12-01T10:05:00.000Z", carry.row.editedAt)
        assertEquals("2026-12-01T10:06:00.000Z", carry.row.updatedAt)
        val v1Restored = assertNotNull(decodeCanonicalFact(encodeCanonicalFact(carry.row)))
        assertEquals("10", v1Restored.bodyRevision)
        assertEquals("2026-12-01T10:05:00.000Z", v1Restored.editedAt)
        assertEquals("2026-12-01T10:06:00.000Z", v1Restored.updatedAt)
    }

    @Test
    fun messagePreviewIsolationSameTxCanonicalCleanupKnownReplyCountAndProvenanceFencing() = withFreshCacheDb { db ->
        MessageSyncEngineMetrics.resetForTests()
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 10_000L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = {},
        )
        runBlocking {
            val gen0 = engine.partitionGeneration(partitionA)

            // 1. Write preview stubs -> NEVER written to canonical-only messageEntity!
            val writeResult = assertIs<CanonicalMessageV2PreviewCommitResult.Committed>(
                engine.upsertPreviews(
                    scope = channelScope,
                    previews = listOf(
                        MessagePreviewRecord(
                            id = "m1",
                            content = "Preview stub",
                            senderId = "u1",
                            senderName = "Alice",
                            senderType = "user",
                            createdAt = "2026-12-01T10:00:00.000Z",
                            updatedAt = "2026-12-01T10:00:00.000Z",
                            bodyRevision = "1",
                            truncated = true,
                            attachmentCount = 1,
                            needsFullHydration = true,
                            source = MessagePreviewSource.ActivityReply,
                            writtenAtMs = 1_000L,
                        ),
                    ),
                    expectedPartitionGeneration = gen0,
                ),
            )
            assertEquals(setOf("m1"), writeResult.write.writtenIds)
            assertEquals(setOf("m1"), writeResult.write.hydrationNeededIds)
            assertTrue(store.restore(channelScope).envelopes.isEmpty(), "preview MUST NEVER enter messageEntity")

            // Flag OFF: engine preview reads return empty without leaking preview rows!
            assertTrue(engine.readPreviews(channelScope, unifiedMessageStoreEnabled = false).isEmpty())
            assertTrue(engine.readPreviewById(partitionA, "m1", unifiedMessageStoreEnabled = false).isEmpty())

            // Flag ON: isolated preview row is readable.
            val storedPreviews = engine.readPreviews(channelScope, unifiedMessageStoreEnabled = true)
            assertEquals(1, storedPreviews.size)
            assertEquals("Preview stub", storedPreviews.single().content)

            // 2. Canonical fact with same/newer version writes to messageEntity -> deletes preview in SAME tx!
            val canonicalV1 = topEnvelope(
                "channel",
                "chan-a",
                fact(
                    id = "m1",
                    seq = 1,
                    content = "Full canonical body v1",
                    bodyRevision = "1",
                    updatedAt = "2026-12-01T10:00:00.000Z",
                ),
            )
            engine.applyCoverage(
                scope = channelScope,
                envelopes = listOf(canonicalV1),
                coverage = CanonicalMessageV2Coverage(
                    lowSeq = 1,
                    highSeq = 1,
                    reachesOldest = false,
                    headAtVerify = true,
                    source = CanonicalMessageV2SegmentSource.Latest,
                ),
                revAtRequest = 0L,
                userDriven = true,
                expectedPartitionGeneration = gen0,
                establishesBaseline = true,
            )
            assertTrue(
                engine.readPreviews(channelScope, unifiedMessageStoreEnabled = true).isEmpty(),
                "canonical write must delete superseded preview row in the same transaction",
            )

            // 3. Soft knownReplyCount hint NEVER mutates messageSegmentEntity.reachesOldest!
            engine.upsertPreviews(
                scope = channelScope,
                previews = emptyList(),
                expectedPartitionGeneration = gen0,
                knownReplyCount = 5,
            )
            assertNull(engine.readKnownReplyCount(channelScope, unifiedMessageStoreEnabled = false))
            assertEquals(5, engine.readKnownReplyCount(channelScope, unifiedMessageStoreEnabled = true))
            assertFalse(
                store.readSegments(channelScope).single().reachesOldest,
                "knownReplyCount soft hint must NEVER flip messageSegmentEntity.reachesOldest",
            )

            // 4. B1 non-body action-card update (updatedAt newer, body text matches) -> keeps canonical body & sets needsFullHydration.
            engine.upsertPreviews(
                scope = channelScope,
                previews = listOf(
                    MessagePreviewRecord(
                        id = "m1",
                        content = "Full canonical body v1",
                        updatedAt = "2026-12-01T10:02:00.000Z",
                        bodyRevision = null,
                        truncated = false,
                        source = MessagePreviewSource.ChannelReplySummary,
                        writtenAtMs = 2_000L,
                    ),
                ),
                expectedPartitionGeneration = gen0,
            )
            val afterB1 = engine.readPreviews(channelScope, unifiedMessageStoreEnabled = true).single()
            assertEquals("Full canonical body v1", afterB1.content)
            assertTrue(afterB1.needsFullHydration)

            // Canonical refetch returns unchanged body -> deletes preview & increments preview_refetch_body_diff_count(unchanged).
            engine.applyCoverage(
                scope = channelScope,
                envelopes = listOf(
                    topEnvelope(
                        "channel",
                        "chan-a",
                        fact(
                            id = "m1",
                            seq = 1,
                            content = "Full canonical body v1",
                            bodyRevision = "1",
                            updatedAt = "2026-12-01T10:02:00.000Z",
                        ),
                    ),
                ),
                coverage = null,
                revAtRequest = store.maxLocalRev(partitionA),
                userDriven = false,
                expectedPartitionGeneration = gen0,
            )
            assertTrue(engine.readPreviews(channelScope, unifiedMessageStoreEnabled = true).isEmpty())
            assertEquals(0L, MessageSyncEngineMetrics.previewRefetchBodyDiffChangedCount)
            assertEquals(1L, MessageSyncEngineMetrics.previewRefetchBodyDiffUnchangedCount)

            // 5. Canonical version-first guard: rev 10 beats rev 9, and stale rev 9 NEVER overwrites rev 10!
            engine.applyCoverage(
                scope = channelScope,
                envelopes = listOf(
                    topEnvelope("channel", "chan-a", fact("m1", 1, content = "Body rev 10", bodyRevision = "10")),
                ),
                coverage = null,
                revAtRequest = store.maxLocalRev(partitionA),
                userDriven = false,
                expectedPartitionGeneration = gen0,
            )
            engine.applyCoverage(
                scope = channelScope,
                envelopes = listOf(
                    topEnvelope("channel", "chan-a", fact("m1", 1, content = "Stale body rev 9", bodyRevision = "9")),
                ),
                coverage = null,
                revAtRequest = store.maxLocalRev(partitionA),
                userDriven = false,
                expectedPartitionGeneration = gen0,
            )
            val keptFact = store.restore(channelScope).envelopes.single().fact
            assertEquals("10", keptFact.bodyRevision)
            assertEquals("Body rev 10", keptFact.content)

            // 6. Multi-account / provenance fencing: after clearPartition (account/server switch), stale gen0 preview write is dropped!
            engine.clearPartition(partitionA)
            val fenced = engine.upsertPreviews(
                scope = channelScope,
                previews = listOf(
                    MessagePreviewRecord(
                        id = "m-stale",
                        content = "Cross-account leak attempt",
                        source = MessagePreviewSource.ActivityReply,
                        writtenAtMs = 3_000L,
                    ),
                ),
                expectedPartitionGeneration = gen0,
            )
            assertEquals(CanonicalMessageV2PreviewCommitResult.PartitionRevoked, fenced)
            assertTrue(engine.readPreviews(channelScope, unifiedMessageStoreEnabled = true).isEmpty())
        }
    }

    @Test
    fun longOfflineReconciliationEvictsRemovedPrivateChannelsAndDependentReplies() = withFreshCacheDb { db ->
        val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 20_000L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = {},
        )
        val evictor = CanonicalMessageV2DurableAccessEvictor(engine)
        runBlocking {
            val gen = engine.partitionGeneration(partitionA)
            // Seed: public chan-a (kept), private priv-b (removed!), dm-c (kept), reply thread under priv-b,
            // plus an orphaned reply thread whose parent private channel priv-never-cached is also absent!
            engine.applySnapshot(
                CanonicalMessageV2SnapshotFrame(
                    scope = channelScope,
                    envelopes = listOf(topEnvelope("channel", "chan-a", fact("m-pub", 1))),
                    cursor = PersistedCursor(1, 1, 1, hasLoadedOldest = true, hasLoadedNewest = true),
                ),
            )
            engine.applySnapshot(
                CanonicalMessageV2SnapshotFrame(
                    scope = privateScope,
                    envelopes = listOf(topEnvelope("private", "priv-b", fact("m-priv-root", 1))),
                    cursor = PersistedCursor(1, 1, 1, hasLoadedOldest = true, hasLoadedNewest = true),
                ),
            )
            engine.applySnapshot(
                CanonicalMessageV2SnapshotFrame(
                    scope = dmScope,
                    envelopes = listOf(topEnvelope("dm", "dm-c", fact("m-dm", 1))),
                    cursor = PersistedCursor(1, 1, 1, hasLoadedOldest = true, hasLoadedNewest = true),
                ),
            )
            engine.applyCoverage(
                scope = replyScopeUnderPrivate,
                envelopes = listOf(
                    replyEnvelope("thread-priv-1", "private", "priv-b", "m-priv-root", fact("m-priv-reply", 1)),
                ),
                coverage = CanonicalMessageV2Coverage(
                    lowSeq = 1,
                    highSeq = 1,
                    reachesOldest = true,
                    headAtVerify = true,
                    source = CanonicalMessageV2SegmentSource.Latest,
                ),
                revAtRequest = 0L,
                userDriven = true,
                expectedPartitionGeneration = gen,
                threadParent = CanonicalMessageV2ThreadParent("private", "priv-b", "m-priv-root"),
            )
            engine.applyCoverage(
                scope = orphanReplyScope,
                envelopes = listOf(
                    replyEnvelope("thread-orphan-priv", "private", "priv-never-cached", "m-root-x", fact("m-orphan-reply", 1)),
                ),
                coverage = CanonicalMessageV2Coverage(
                    lowSeq = 1,
                    highSeq = 1,
                    reachesOldest = true,
                    headAtVerify = true,
                    source = CanonicalMessageV2SegmentSource.Latest,
                ),
                revAtRequest = 0L,
                userDriven = true,
                expectedPartitionGeneration = gen,
                threadParent = CanonicalMessageV2ThreadParent("private", "priv-never-cached", "m-root-x"),
            )
            engine.upsertPreviews(
                scope = privateScope,
                previews = listOf(
                    MessagePreviewRecord(
                        id = "m-priv-preview",
                        content = "Secret private preview",
                        source = MessagePreviewSource.ActivityReply,
                        writtenAtMs = 1_000L,
                    ),
                ),
                expectedPartitionGeneration = gen,
            )

            // Authoritative full server channel list contains ONLY chan-a and dm-c (priv-b & priv-never-cached removed!).
            val evicted = evictor.reconcileServerVisibleScopes(
                partition = partitionA,
                authoritativeVisibleScopeIds = setOf("chan-a", "dm-c"),
            )
            assertTrue(privateScope in evicted, "removed private channel must be evicted")
            assertTrue(replyScopeUnderPrivate in evicted, "dependent reply thread must be cascade-evicted")
            assertTrue(orphanReplyScope in evicted, "orphaned reply thread under removed parent must be evicted")
            assertFalse(channelScope in evicted, "visible public channel must be kept")
            assertFalse(dmScope in evicted, "visible DM must be kept")

            // Verify zero remnants on disk for evicted scopes (canonical facts, cursors, segments, previews).
            assertTrue(store.restore(privateScope).envelopes.isEmpty())
            assertNull(store.readCursor(privateScope))
            assertTrue(store.readPreviews(privateScope).isEmpty())
            assertTrue(store.restore(replyScopeUnderPrivate).envelopes.isEmpty())
            assertTrue(store.restore(orphanReplyScope).envelopes.isEmpty())

            // Visible scopes remain intact!
            assertEquals(1, store.restore(channelScope).envelopes.size)
            assertEquals(1, store.restore(dmScope).envelopes.size)
        }
    }

    @Test
    fun homeSnapshotAuthoritativeVisibleScopeIdsIncludesChannelsDmsAndLounges() {
        val snapshot = HomeSnapshot(
            server = ServerSummary(id = ServerId("s1"), name = "Main"),
            currentMember = MemberProfile(
                id = MemberId("u1"),
                displayName = "Alice",
                handle = "alice",
                kind = MemberKind.Human,
            ),
            channels = listOf(
                HomeChannelRow(threadId = ThreadId("c1"), channelId = ChannelId("c1"), name = "general"),
            ),
            directMessages = listOf(
                HomeDirectMessageRow(
                    threadId = ThreadId("dm1"),
                    channelId = ChannelId("dm1"),
                    name = "Agent",
                    lounge = AgentLoungeSummary(channelId = ChannelId("lounge-1")),
                ),
            ),
            standaloneLounges = listOf(
                HomeStandaloneLoungeRow(
                    agentId = "a2",
                    agentName = "Helper",
                    lounge = AgentLoungeSummary(channelId = ChannelId("lounge-2")),
                ),
            ),
            unreadTotal = 0,
        )
        assertEquals(setOf("c1", "dm1", "lounge-1", "lounge-2"), snapshot.authoritativeVisibleScopeIds())
    }

    @Test
    fun mmkvPendingOutboxSurvivesCacheDbWipeLegacyMigrationAndMultiAccountIsolation() {
        assertEquals("slockPendingOutbox", RAFT_PENDING_OUTBOX_MMKV_NAMESPACE)
        assertTrue(raftRequiresAppScopeKeyValueStore(RAFT_PENDING_OUTBOX_MMKV_NAMESPACE))

        val cachePath = Files.createTempFile("slock-cache-wipe-", ".db").also { it.deleteIfExists() }
        val mmkvBackedKv = InMemoryRaftKeyValueStore()
        try {
            val cacheDriver1 = JdbcSqliteDriver("jdbc:sqlite:${cachePath.toAbsolutePath()}")
            RaftSqlDatabase.Schema.create(cacheDriver1).value
            val cacheDb1 = RaftSqlDatabase(cacheDriver1)
            val outboxStore = RaftPendingOutboxStore(mmkvBackedKv)

            // Seed legacy SQLite outboxMessageEntity + threadPendingSendEntity rows (pre-Phase 1a upgrade).
            cacheDb1.queries.insertOutboxMessage(
                localId = "legacy-outbox-1",
                serverId = "server-a",
                channelId = "chan-a",
                body = "Legacy queued outbox body",
                attachmentIdsJson = "[]",
                asTask = 0L,
                status = "pending",
                createdAtMs = 90L,
                lastErrorCode = null,
            )
            val provenanceA = ReplyCacheProvenance(
                environmentId = "env-test",
                principalId = "principal-a",
                serverId = "server-a",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
            )
            val provenanceB = ReplyCacheProvenance(
                environmentId = "env-test",
                principalId = "principal-b",
                serverId = "server-a",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
            )
            val route = ThreadRouteIdentity(
                surfaceKind = "channel",
                channelKind = "channel",
                parentConversationKind = null,
                instanceKey = "channel:chan-a",
                timelineKey = "chan-a",
                parentKey = null,
                canRenderTimelineCandidates = true,
            )
            val pendingItemA = RaftThreadMessageItem(
                id = "local-send-1",
                authorId = "principal-a",
                authorName = "Alice",
                authorKind = "user",
                isOwn = true,
                avatarLabel = "A",
                timestampLabel = "2026-12-01T10:00:00.000Z",
                createdAtEpochMillis = 100L,
                body = "Unsent message must survive cache wipe",
                deliveryState = ThreadMessageDeliverySending,
                randomId = "rand-1",
                pendingSendContext = RaftThreadPendingSendContext(
                    randomId = "rand-1",
                    channelId = "chan-a",
                    body = "Unsent message must survive cache wipe",
                ),
            )
            val legacyJournal = ThreadPendingSendJournal(database = cacheDb1, nowMillis = { 100L })
            assertTrue(legacyJournal.persistSending(provenanceA, route, pendingItemA))

            // One-time migration moves rows into MMKV (`slockPendingOutbox`) and clears legacy SQLite copies.
            val migrated = migrateLegacyOutboxFromCacheDatabase(cacheDb1, outboxStore)
            assertEquals(1, migrated.migratedOutboxCount)
            assertEquals(1, migrated.migratedPendingSendCount)
            val secondMigration = migrateLegacyOutboxFromCacheDatabase(cacheDb1, outboxStore)
            assertEquals(0, secondMigration.migratedOutboxCount)
            assertEquals(0, secondMigration.migratedPendingSendCount)

            // Completely WIPE slock_cache_v4.db and recreate it fresh!
            cacheDriver1.close()
            cachePath.deleteIfExists()
            val cacheDriver2 = JdbcSqliteDriver("jdbc:sqlite:${cachePath.toAbsolutePath()}")
            RaftSqlDatabase.Schema.create(cacheDriver2).value
            cacheDriver2.close()

            // Pending send AND legacy outbox row in MMKV `slockPendingOutbox` are 100% intact!
            val outboxJournal = ThreadPendingSendJournal(outboxStore = outboxStore, nowMillis = { 200L })
            val restoredA = outboxJournal.restore(provenanceA, route)
            assertEquals(1, restoredA.size)
            assertEquals("Unsent message must survive cache wipe", restoredA.single().body)
            assertEquals(1, outboxStore.selectPendingOutboxMessages("server-a").size)

            // Strict (environmentId, principalId) partition isolation: principal B sees nothing from principal A.
            assertTrue(outboxJournal.restore(provenanceB, route).isEmpty())

            // Persist a separate pending send for principal B and confirm each account only sees its own.
            val pendingItemB = pendingItemA.copy(
                id = "local-send-b-1",
                authorId = "principal-b",
                body = "Principal B unsent",
                randomId = "rand-b-1",
                pendingSendContext = RaftThreadPendingSendContext(
                    randomId = "rand-b-1",
                    channelId = "chan-a",
                    body = "Principal B unsent",
                ),
            )
            assertTrue(outboxJournal.persistSending(provenanceB, route, pendingItemB))
            assertEquals(listOf("Unsent message must survive cache wipe"), outboxJournal.restore(provenanceA, route).map { it.body })
            assertEquals(listOf("Principal B unsent"), outboxJournal.restore(provenanceB, route).map { it.body })

            // Re-open RaftPendingOutboxStore over the SAME backing key-value store (simulated cold restart):
            val coldRestartJournal = ThreadPendingSendJournal(outboxStore = RaftPendingOutboxStore(mmkvBackedKv), nowMillis = { 300L })
            assertEquals(listOf("Unsent message must survive cache wipe"), coldRestartJournal.restore(provenanceA, route).map { it.body })
            assertEquals(listOf("Principal B unsent"), coldRestartJournal.restore(provenanceB, route).map { it.body })
        } finally {
            cachePath.deleteIfExists()
        }
    }

    @Test
    fun cacheDbAutoResetRunsAtMostOncePerAppVersionAndSchemaVersion() {
        MessageSyncEngineMetrics.resetForTests()
        var savedKey: String? = null
        val keyStore = object : CacheDbAutoResetKeyStore {
            override fun readLastResetKey(): String? = savedKey
            override fun writeLastResetKey(key: String) { savedKey = key }
        }
        var deleteCount = 0
        var blockedCount = 0
        var openAttempts = 0

        val policyV1 = CacheDbAutoResetPolicy(
            appVersion = "1.35.0",
            keyStore = keyStore,
            deleteCacheDatabaseFiles = { deleteCount += 1 },
            onAutoResetBlocked = { _, _, _, _ -> blockedCount += 1 },
        )

        // 1st failure (version downgrade 15 > 12): auto-resets ONCE, records db_auto_reset_count, recovers!
        val recoveredDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RaftSqlDatabase.Schema.create(recoveredDriver).value
        try {
            val db = openRaftSqlDatabase(
                readDatabaseVersion = { 15L },
                supportedVersion = 12L,
                openDriver = {
                    openAttempts += 1
                    recoveredDriver
                },
                autoReset = policyV1,
            )
            assertNotNull(db)
            assertEquals("1.35.0:12", savedKey)
            assertEquals(1, deleteCount)
            assertEquals(1L, MessageSyncEngineMetrics.dbAutoResetCount)
            assertEquals(1, openAttempts)
            assertEquals(0, blockedCount)
        } finally {
            recoveredDriver.close()
        }

        // 2nd failure on the SAME (1.35.0, 12): MUST NOT delete again — surfaces error cleanly!
        assertFailsWith<IllegalStateException> {
            openRaftSqlDatabase(
                readDatabaseVersion = { 11L },
                supportedVersion = 12L,
                openDriver = { throw IllegalStateException("persistent migration failure") },
                autoReset = policyV1,
            )
        }
        assertEquals(1, deleteCount, "must NEVER loop-delete on second failure for same appVersion:schemaVersion")
        assertEquals(1L, MessageSyncEngineMetrics.dbAutoResetCount)
        assertEquals(1, blockedCount)

        // After app upgrade to 1.35.1 (different appVersion:schemaVersion): eligible for 1 auto-reset again!
        val policyV2 = policyV1.copy(appVersion = "1.35.1")
        val recoveredDriver2 = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RaftSqlDatabase.Schema.create(recoveredDriver2).value
        try {
            var failFirst = true
            openRaftSqlDatabase(
                readDatabaseVersion = { if (failFirst) throw IllegalStateException("corrupt header") else null },
                supportedVersion = 12L,
                openDriver = {
                    failFirst = false
                    recoveredDriver2
                },
                autoReset = policyV2,
            )
            assertEquals("1.35.1:12", savedKey)
            assertEquals(2, deleteCount)
            assertEquals(2L, MessageSyncEngineMetrics.dbAutoResetCount)
        } finally {
            recoveredDriver2.close()
        }
    }

    @Test
    fun sharedHomeStoreReconcilesOnlyOnAuthoritativeFullSnapshotAndNeverOnFailedSnapshots() = runTest {
        val session = StoredAuthSession(
            user = StoredAuthUser(id = "principal-a", email = "alice@raft.build"),
            accessToken = "tok-a",
            refreshToken = "ref-a",
            selectedServerId = "server-a",
            servers = listOf(StoredAuthServer(id = "server-a", name = "Main", slug = "main")),
        )
        var channelsStatus = 500
        val api = object : RaftHomeApi {
            override suspend fun channels(priority: DataRequestPriority) =
                HomeNetworkResponse(code = channelsStatus, bodyText = if (channelsStatus == 200) "[]" else null)
            override suspend fun directMessages(priority: DataRequestPriority) =
                HomeNetworkResponse(code = 200, bodyText = "[]")
            override suspend fun channelUnreadCounts(priority: DataRequestPriority) =
                HomeNetworkResponse(code = 200, bodyText = EMPTY_CHANNEL_UNREAD_SUMMARY_BODY)
            override suspend fun serverUnreadSummary(priority: DataRequestPriority) =
                HomeNetworkResponse(code = 200, bodyText = "[]")
        }
        val reconciledSnapshots = mutableListOf<Pair<String, Set<String>>>()
        val expectedHome = HomeSnapshot(
            server = ServerSummary(id = ServerId("server-a"), name = "Main"),
            currentMember = MemberProfile(
                id = MemberId("principal-a"),
                displayName = "Alice",
                handle = "alice",
                kind = MemberKind.Human,
            ),
            channels = listOf(
                HomeChannelRow(threadId = ThreadId("chan-a"), channelId = ChannelId("chan-a"), name = "general"),
            ),
            directMessages = emptyList(),
            unreadTotal = 0,
        )
        val homeStore = SharedHomeStore(
            authStore = InMemoryRaftAuthSessionStore(session),
            dataSource = SharedHomeDataSource(
                sessionStore = InMemoryRaftAuthSessionStore(session),
                api = api,
                parseHome = { _, _ -> DataResult.Content(expectedHome) },
            ),
            scope = backgroundScope,
            onAuthoritativeHomeSnapshot = { accountId, snapshot ->
                reconciledSnapshots += accountId to snapshot.authoritativeVisibleScopeIds()
            },
        )

        // 1. Failed/partial channel list (HTTP 500) MUST NOT trigger reconciliation!
        homeStore.accept(SharedHomeIntent.Start)
        assertTrue(reconciledSnapshots.isEmpty(), "error/partial Home load must NEVER evict cached scopes")

        // 2. Authoritative full 200 Home snapshot triggers reconciliation with exact visible scope IDs!
        channelsStatus = 200
        homeStore.accept(SharedHomeIntent.Refresh)
        assertEquals(listOf("principal-a" to setOf("chan-a")), reconciledSnapshots)
    }

    private fun withFreshCacheDb(block: (RaftSqlDatabase) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            RaftSqlDatabase.Schema.create(driver).value
            block(RaftSqlDatabase(driver))
        } finally {
            driver.close()
        }
    }
}
