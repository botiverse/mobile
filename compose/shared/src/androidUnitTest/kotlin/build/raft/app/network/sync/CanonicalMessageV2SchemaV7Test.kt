@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.network.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.canonical.message.CanonicalConversationContextWire
import build.raft.app.canonical.message.CanonicalMessageRow
import build.raft.app.canonical.message.MessageAggregateField
import build.raft.app.data.ChannelAnnouncementChangeKind
import build.raft.app.data.DeliveryHoldNotice
import build.raft.app.data.RaftSqlDatabase
import build.raft.app.data.ResolvedMessageUi
import build.raft.app.data.TaskStatusNoticeStatus
import build.raft.app.data.WireActionCardMetadataSerializer
import build.raft.app.data.channelAnnouncementNoticeOf
import build.raft.app.data.delegatedReceiptOf
import build.raft.app.data.deliveryHoldNoticeOf
import build.raft.app.data.isDelegatedReceiptRetractablePending
import build.raft.app.data.isMessageUiSnapshotOmitted
import build.raft.app.data.messageUiMetadata
import build.raft.app.data.readMessageCardFromMetadata
import build.raft.app.data.readVoiceCallRecordMetadataFromMetadata
import build.raft.app.data.resolveMessageUiFromMetadata
import build.raft.app.data.systemNoticeOf
import build.raft.app.data.taskAmendNoticeOf
import build.raft.app.data.taskAssignmentNoticeOf
import build.raft.app.data.taskStatusNoticeOf
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.shared.data.local.RaftDatabase
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.io.path.deleteIfExists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Schema v7 (`#raft-architecture:#79`) conformance and upgrade tests:
 * 1. Cross-platform shared vector round-trip (`canonicalActionMetadata.v7.vector.json`, pinned by
 *    `.sha256` and read identically by Web) covering all 10 non-v6 kinds, `delegated-receipt.retractable`
 *    stripping, `message-ui.snapshot` > 64 KiB stripping, and unknown/unparseable kind fallback.
 * 2. Exact 64 KiB (65,536 vs 65,537 UTF-8 bytes) boundary for `message-ui.snapshot`.
 * 3. v13 -> v14 (`13.sqm`) upgrade & re-sync regression: a degraded v6 row stored under v13 without
 *    `actionMetadata` is cleared by `13.sqm` and comes back with its full `actionMetadata` after
 *    re-syncing under v7.
 */
class CanonicalMessageV2SchemaV7Test {
    private val wireJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val partition = DurablePartitionKey("server-a", "principal-a", SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID, "env-test")
    private val scope = SyncScopeKey(partition, "channel-a", "channel")

    @Test
    fun sharedV7VectorRoundTripsAllTenKindsAndUnknownFallbackThroughSqlite() = withFreshDatabase { database ->
        val vectorBytes =
            requireNotNull(javaClass.getResourceAsStream("/sync/canonicalActionMetadata.v7.vector.json")) {
                "missing vendored canonicalActionMetadata.v7.vector.json"
            }.readBytes()
        val digestLine =
            requireNotNull(javaClass.getResourceAsStream("/sync/canonicalActionMetadata.v7.vector.sha256")) {
                "missing vendored canonicalActionMetadata.v7.vector.sha256"
            }.readBytes().decodeToString().trim().split(Regex("\\s+"))
        assertEquals("canonicalActionMetadata.v7.vector.json", digestLine[1])
        val actualSha256 =
            MessageDigest.getInstance("SHA-256").digest(vectorBytes).joinToString("") { "%02x".format(it) }
        assertEquals(digestLine[0], actualSha256, "vendored vector sha256 mismatch")

        val vectorRoot = Json.parseToJsonElement(vectorBytes.decodeToString()).jsonObject
        assertEquals("canonical-action-metadata.v7", vectorRoot["contract"]?.jsonPrimitive?.content)
        assertEquals(7, vectorRoot["schemaVersion"]?.jsonPrimitive?.intOrNull)
        assertEquals(CANONICAL_V7_MESSAGE_UI_MAX_SNAPSHOT_BYTES, vectorRoot["maxMessageUiSnapshotBytes"]?.jsonPrimitive?.intOrNull)

        val cases = vectorRoot["cases"]!!.jsonArray.map { it.jsonObject }
        val store = SqlDelightCanonicalMessageV2Store(database = database, now = { 1_000L })
        val reader = CanonicalMessageV2DurableLastKnownReader(store)

        val convertedEnvelopes = mutableListOf<CanonicalMessageEnvelopeV2>()
        cases.forEachIndexed { index, entry ->
            val name = entry["name"]!!.jsonPrimitive.content
            val messageType = entry["messageType"]!!.jsonPrimitive.content
            val content = entry["content"]!!.jsonPrimitive.content
            val wireMeta = entry["wireActionMetadata"]!!.jsonObject
            val expectedStored = entry["expectedStoredActionMetadata"]!!.jsonObject

            val conversion = foldInput(
                id = "vec-$index",
                seq = (index + 1).toLong(),
                messageType = messageType,
                content = content,
                actionMetadata = wireMeta,
            ).toCanonicalMessageV2Conversion(partition = partition, replyCount = 0)
            val converted = assertIs<CanonicalMessageV2EnvelopeConversion.Converted>(conversion, "case $name must convert without hole")
            assertEquals(expectedStored, converted.envelope.fact.actionMetadata, "stored actionMetadata mismatch for $name")

            val encoded = encodeCanonicalMessageV2(converted.envelope, partition.serverId)
            val decoded = assertIs<CanonicalMessageV2DecodeResult.Accepted>(decodeCanonicalMessageV2(encoded, partition.serverId), name)
            assertEquals(converted.envelope, decoded.envelope, "codec round-trip mismatch for $name")
            assertEquals(encoded, encodeCanonicalMessageV2(decoded.envelope, partition.serverId), "canonical byte determinism for $name")
            if (entry["retractableStrippedOnStore"]?.jsonPrimitive?.booleanOrNull == true) {
                assertFalse("\"retractable\"" in encoded, "$name: retractable must never be persisted to disk")
            }
            if (entry["snapshotOmittedOnStore"]?.jsonPrimitive?.booleanOrNull == true) {
                assertFalse("\"snapshot\"" in encoded, "$name: >64 KiB snapshot must never be persisted to disk")
            }
            convertedEnvelopes += converted.envelope
        }

        runBlocking {
            val cursor = PersistedCursor(
                latestSeq = convertedEnvelopes.size.toLong(),
                oldestLoadedSeq = 1L,
                newestLoadedSeq = convertedEnvelopes.size.toLong(),
                hasLoadedOldest = true,
                epoch = "epoch-v7-vector",
            )
            store.applySnapshot(CanonicalMessageV2SnapshotFrame(scope, convertedEnvelopes, cursor))
            val restored = assertNotNull(reader.read(partition, "channel-a")).envelopes
            assertEquals(cases.size, restored.size)

            cases.forEachIndexed { index, entry ->
                val name = entry["name"]!!.jsonPrimitive.content
                val content = entry["content"]!!.jsonPrimitive.content
                val expectRender = entry["expectRender"]!!.jsonPrimitive.content
                val envelope = restored[index]
                val item = assertNotNull(envelope.toThreadMessageItem(currentUserId = "user-1"), name)
                assertEquals(content, item.body, name)

                when (expectRender) {
                    "message-card" -> {
                        val card = assertNotNull(readMessageCardFromMetadata(item.metadata), name)
                        assertEquals(2, card.revision, name)
                        assertEquals("Release 1.41.0", card.header?.title, name)
                    }
                    "message-ui" -> {
                        assertFalse(isMessageUiSnapshotOmitted(item.metadata), name)
                        assertIs<ResolvedMessageUi.Ready>(resolveMessageUiFromMetadata(item.metadata), name)
                    }
                    "message-ui-fetch-on-display" -> {
                        assertTrue(isMessageUiSnapshotOmitted(item.metadata), "$name must mark snapshotOmitted for on-display fetch")
                        // Live wire copy still validates cleanly through full L5 validation.
                        val liveWire = wireJson.decodeFromJsonElement(
                            WireActionCardMetadataSerializer,
                            entry["wireActionMetadata"]!!.jsonObject,
                        )
                        assertIs<ResolvedMessageUi.Ready>(
                            resolveMessageUiFromMetadata(liveWire.messageUiMetadata()),
                            "$name live wire snapshot must validate Ready",
                        )
                    }
                    "voice-call-record" -> {
                        val call = assertNotNull(readVoiceCallRecordMetadataFromMetadata(item.metadata), name)
                        assertEquals("cr_0123456789abcdef0123456789abcdef", call.callId, name)
                        assertEquals(95, call.durationSec, name)
                    }
                    "channel-announcement" -> {
                        val notice = assertNotNull(channelAnnouncementNoticeOf(item.metadata), name)
                        assertEquals(ChannelAnnouncementChangeKind.Set, notice.change, name)
                        assertEquals("Release Checklist", notice.title, name)
                    }
                    "task-assignment" -> {
                        val notice = assertNotNull(taskAssignmentNoticeOf(item.metadata), name)
                        assertEquals(79, notice.taskNumber, name)
                        assertNull(notice.previousAssignee, name)
                        assertEquals("Ship schema v7", notice.reason, name)
                    }
                    "task-amend" -> {
                        val notice = assertNotNull(taskAmendNoticeOf(item.metadata), name)
                        assertEquals(79, notice.taskNumber, name)
                        assertTrue(notice.changed.title, name)
                        assertEquals("Canonical v7 store", notice.title, name)
                    }
                    "task-status" -> {
                        val notice = assertNotNull(taskStatusNoticeOf(item.metadata), name)
                        assertEquals(79L, notice.taskNumber, name)
                        assertEquals(TaskStatusNoticeStatus.InProgress, notice.status, name)
                    }
                    "delivery-hold-notice" -> {
                        val notice = assertIs<DeliveryHoldNotice.HeldLong>(deliveryHoldNoticeOf(item.metadata), name)
                        assertEquals("Studio", notice.computerName, name)
                        assertEquals(AgentDeliveryHoldReason.ProviderLimit, notice.reason, name)
                    }
                    "delegated-receipt" -> {
                        val receipt = assertNotNull(delegatedReceiptOf(item.metadata), name)
                        assertTrue(receipt.lines.isNotEmpty(), name)
                        assertTrue(receipt.lines.all { !it.retractable }, "$name stored lines must default retractable=false offline")
                        assertTrue(isDelegatedReceiptRetractablePending(item.metadata), "$name must mark retractablePending for online recompute")
                    }
                    "system-notice" -> {
                        val notice = assertNotNull(systemNoticeOf(item.metadata), name)
                        assertEquals("systemNotice.test.plain", notice.lines.single().key, name)
                    }
                    "fallback-content" -> {
                        assertTrue(item.metadata.isEmpty(), "$name must fall back cleanly to message.content (metadata=${item.metadata})")
                    }
                    else -> error("unexpected expectRender=$expectRender for $name")
                }
            }
        }
    }

    @Test
    fun messageUiSnapshot64KiBExactBoundaryKeeps65536AndOmits65537() {
        val source = "export default function Boundary() { return <div>ok</div>; }"
        val hash = "0123456789abcdef".repeat(4)

        fun buildSnapshotOfExactUtf8Bytes(targetBytes: Int): JsonObject {
            val emptySnapshot = buildJsonObject {
                put("protocolVersion", 2)
                put("stateSeq", 0)
                put("root", buildJsonObject {
                    put("id", "n0:r")
                    put("tag", "div")
                    put("props", buildJsonObject { put("dataPad", "") })
                })
            }
            val overhead = emptySnapshot.toString().encodeToByteArray().size
            val padLen = targetBytes - overhead
            require(padLen > 0)
            return buildJsonObject {
                put("protocolVersion", 2)
                put("stateSeq", 0)
                put("root", buildJsonObject {
                    put("id", "n0:r")
                    put("tag", "div")
                    put("props", buildJsonObject { put("dataPad", "a".repeat(padLen)) })
                })
            }
        }

        val exact64KiB = buildSnapshotOfExactUtf8Bytes(CANONICAL_V7_MESSAGE_UI_MAX_SNAPSHOT_BYTES)
        assertEquals(65_536, exact64KiB.toString().encodeToByteArray().size)
        val over64KiB = buildSnapshotOfExactUtf8Bytes(CANONICAL_V7_MESSAGE_UI_MAX_SNAPSHOT_BYTES + 1)
        assertEquals(65_537, over64KiB.toString().encodeToByteArray().size)

        fun uiMeta(snapshot: JsonObject) = buildJsonObject {
            put("kind", "message-ui")
            put("version", 1)
            put("source", source)
            put("sourceHash", hash)
            put("registryVersion", "raft-message-ui@1")
            put("snapshot", snapshot)
        }

        val kept = assertIs<CanonicalActionMetadataV7StorageResult.Stored>(
            normalizeCanonicalActionMetadataForV7Storage(uiMeta(exact64KiB)),
        )
        assertTrue("snapshot" in kept.value, "snapshot of exactly 65,536 bytes must be retained")

        val stripped = assertIs<CanonicalActionMetadataV7StorageResult.Stored>(
            normalizeCanonicalActionMetadataForV7Storage(uiMeta(over64KiB)),
        )
        assertFalse("snapshot" in stripped.value, "snapshot of 65,537 bytes must be omitted on write")
        assertEquals(hash, stripped.value["sourceHash"]?.jsonPrimitive?.content)
    }

    /**
     * #raft-architecture:#79 (Tenny review requirement): a degraded row stored under schema v6
     * (DB v13) with `actionMetadata = null` MUST be cleared by `13.sqm` on upgrade to DB v14 so
     * it does not stay plain text forever; after re-syncing under v7, the row comes back with its
     * full `actionMetadata` and projects the full card.
     */
    @Test
    fun degradedV13RowIsClearedBy13SqmAndRestoresFullActionMetadataAfterV7Resync() {
        val dbPath = Files.createTempFile("slock-v13-degraded-upgrade-", ".db")
        try {
            val seedStream = requireNotNull(javaClass.classLoader?.getResourceAsStream("9.db")) { "missing 9.db resource" }
            seedStream.use { Files.copy(it, dbPath, StandardCopyOption.REPLACE_EXISTING) }
            val driver = JdbcSqliteDriver("jdbc:sqlite:${dbPath.toAbsolutePath()}")
            try {
                // 1. Bring DB to v13 (the pre-v7 build with PR #6937's temporary v6 degradation).
                RaftDatabase(driver).transaction {
                    RaftDatabase.Schema.migrate(driver, oldVersion = 9L, newVersion = 13L).value
                }

                // 2. Seed a degraded v6 message row (`actionMetadata = null`) + segment + V2 cursor,
                //    exact disk state left behind before upgrading to v14 / schema v7.
                val degradedV6Json =
                    """{"schemaVersion":6,"kind":"normalized-message-v2","fact":{"id":"msg-card-1","seq":10,"senderType":"agent","senderId":"agent-1","content":"Release 1.41.0","messageType":"chat","createdAt":"2026-12-16T04:00:00.000Z","randomId":null,"senderName":"Reef","senderDescription":null,"senderMembershipStatus":null,"mentions":[],"attachments":[],"reactions":[],"actionMetadata":null,"replyCount":0},"context":{"kind":"top-level","scope":{"kind":"channel","serverId":"server-a","scopeId":"channel-a"}},"childReplyScope":null,"replyMembership":null}"""
                driver.execute(
                    null,
                    "INSERT INTO messageEntity(environmentId,serverId,principalId,consumerId,id,channelId,scopeKind,seq,createdAt,canonicalFactJson,unknownFields,localRev) " +
                        "VALUES ('env-test','server-a','principal-a','sync-core.messages.v2','msg-card-1','channel-a','channel',10,'2026-12-16T04:00:00.000Z','$degradedV6Json',NULL,0)",
                    0,
                )
                driver.execute(
                    null,
                    "INSERT INTO messageSegmentEntity(environmentId,serverId,principalId,consumerId,scopeKind,scopeId,lowSeq,highSeq,reachesOldest,headAtVerify,verifiedAtMs,source) " +
                        "VALUES ('env-test','server-a','principal-a','sync-core.messages.v2','channel','channel-a',10,10,1,1,100,'latest')",
                    0,
                )
                driver.execute(
                    null,
                    "INSERT INTO syncCursorEntity(scopeId,environmentId,serverId,principalId,consumerId,scopeKind,latestSeq,oldestLoadedSeq,newestLoadedSeq,hasLoadedOldest,hasLoadedNewest,updatedAtMs,epoch,parentScopeKind,parentScopeId,rootMessageId,lastUserAccessAtMs,knownReplyCount) " +
                        "VALUES ('channel-a','env-test','server-a','principal-a','sync-core.messages.v2','channel',10,10,10,1,1,100,'epoch-v6',NULL,NULL,NULL,100,NULL)",
                    0,
                )
                assertEquals(1L, scalarLong(driver, "SELECT COUNT(*) FROM messageEntity WHERE id='msg-card-1'"))

                // 3. Upgrade DB v13 -> v14 via 13.sqm: degraded v6 row, segment, and V2 cursor are cleared.
                RaftDatabase(driver).transaction {
                    RaftDatabase.Schema.migrate(driver, oldVersion = 13L, newVersion = 14L).value
                }
                assertEquals(0L, scalarLong(driver, "SELECT COUNT(*) FROM messageEntity"))
                assertEquals(0L, scalarLong(driver, "SELECT COUNT(*) FROM messageSegmentEntity"))
                assertEquals(0L, scalarLong(driver, "SELECT COUNT(*) FROM syncCursorEntity WHERE consumerId='sync-core.messages.v2'"))

                val db = RaftSqlDatabase(driver)
                val store = SqlDelightCanonicalMessageV2Store(database = db, now = { 2_000L })
                val reader = CanonicalMessageV2DurableLastKnownReader(store)

                runBlocking {
                    assertNull(reader.read(partition, "channel-a"), "upgraded v14 store must force re-sync rather than serving stale degraded rows")

                    // 4. Re-sync the same message from the server under v7 with its full `message-card`.
                    val fullCardWire = Json.parseToJsonElement(
                        """{"kind":"message-card","revision":2,"updatedAt":"2026-12-16T04:00:00.000Z","card":{"version":1,"header":{"title":"Release 1.41.0"},"root":"r","elements":{"r":{"type":"Text","props":{"text":"All green"}}}}}""",
                    ).jsonObject
                    val resynced = assertIs<CanonicalMessageV2EnvelopeConversion.Converted>(
                        foldInput(
                            id = "msg-card-1",
                            seq = 10L,
                            messageType = "chat",
                            content = "Release 1.41.0",
                            actionMetadata = fullCardWire,
                        ).toCanonicalMessageV2Conversion(partition = partition, replyCount = 0),
                    ).envelope

                    store.applySnapshot(
                        CanonicalMessageV2SnapshotFrame(
                            scope = scope,
                            envelopes = listOf(resynced),
                            cursor = PersistedCursor(10L, 10L, 10L, hasLoadedOldest = true, epoch = "epoch-v7"),
                        ),
                    )

                    val restored = assertNotNull(reader.read(partition, "channel-a")).envelopes.single()
                    assertEquals(7, restored.schemaVersion)
                    assertEquals("message-card", restored.fact.actionMetadata?.canonicalActionMetadataKindOrNull())
                    val projected = assertNotNull(restored.toThreadMessageItem(currentUserId = "user-1"))
                    val card = assertNotNull(readMessageCardFromMetadata(projected.metadata))
                    assertEquals(2, card.revision)
                    assertEquals("Release 1.41.0", card.header?.title)
                }
            } finally {
                driver.close()
            }
        } finally {
            dbPath.deleteIfExists()
        }
    }

    /**
     * R27 privacy invariant on fallback path: even if a `forwarded-bundle` omits `attachmentSnapshots`
     * (bypassing canonical `items` normalization), none of its private source pointers or
     * `sourceTargetSnapshot.id` may ever enter `canonicalFactJson`.
     */
    @Test
    fun malformedPrivateForwardedBundleStripsAllPrivatePointersR27() {
        val raw = Json.parseToJsonElement(
            """
            {
              "kind": "forwarded-bundle",
              "version": 1,
              "forwardedBy": "user-secret",
              "destinationTargetId": "ch-dest",
              "forwardedItems": [
                {
                  "index": 0,
                  "sourceServerId": "srv-secret",
                  "sourceTargetId": "ch-private-99",
                  "sourceThreadId": "th-private-99",
                  "parentChannelId": "ch-parent-99",
                  "sourceTaskId": "task-private-99",
                  "sourceMessageId": "msg-private-99",
                  "provenanceState": "available",
                  "sourceTargetSnapshot": {"id": "ch-private-99", "type": "private", "label": "Secret", "labelVisibility": "private"},
                  "contentSnapshot": "Forwarded text"
                }
              ]
            }
            """.trimIndent(),
        )
        val conversion = foldInput(
            id = "msg-fwd-malformed",
            seq = 1L,
            messageType = "chat",
            content = "Forwarded 1 message",
            actionMetadata = raw,
        ).toCanonicalMessageV2Conversion(partition = partition, replyCount = 0)
        val converted = assertIs<CanonicalMessageV2EnvelopeConversion.Converted>(conversion)
        val bytes = encodeCanonicalMessageV2(converted.envelope, partition.serverId)
        for (forbidden in listOf(
            "sourceMessageId",
            "provenanceState",
            "sourceTargetId",
            "sourceThreadId",
            "parentChannelId",
            "sourceTaskId",
            "sourceServerId",
            "destinationTargetId",
            "forwardedBy",
            "ch-private-99",
            "th-private-99",
            "ch-parent-99",
            "task-private-99",
            "msg-private-99",
            "srv-secret",
            "user-secret",
        )) {
            assertFalse(forbidden in bytes, "R27 violation: '$forbidden' leaked into $bytes")
        }
    }

    private fun foldInput(
        id: String,
        seq: Long,
        messageType: String,
        content: String,
        actionMetadata: JsonElement?,
    ): CanonicalMessageFoldInput = CanonicalMessageFoldInput(
        kind = CanonicalMessageFoldKind.New,
        row = CanonicalMessageRow(
            id = id,
            channelId = "channel-a",
            seq = seq,
            senderType = if (messageType == "system") "system" else "agent",
            senderId = if (messageType == "system") "system" else "agent-1",
            content = content,
            messageType = messageType,
            createdAt = "2026-12-16T04:00:00.000Z",
            senderName = if (messageType == "system") "System" else "Reef",
            actionMetadata = actionMetadata,
            conversationContext = CanonicalConversationContextWire("channel"),
        ),
        presentAggregates = MessageAggregateField.entries.toList(),
    )

    private fun scalarLong(driver: JdbcSqliteDriver, sql: String): Long =
        driver.executeQuery(
            identifier = null,
            sql = sql,
            mapper = { cursor ->
                app.cash.sqldelight.db.QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L)
            },
            parameters = 0,
        ).value

    private fun withFreshDatabase(block: (RaftSqlDatabase) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            RaftSqlDatabase.Schema.create(driver).value
            block(RaftSqlDatabase(driver))
        } finally {
            driver.close()
        }
    }
}
