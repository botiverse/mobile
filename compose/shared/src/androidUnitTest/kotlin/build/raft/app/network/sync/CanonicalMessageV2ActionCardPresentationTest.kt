package build.raft.app.network.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.V2ActionCardPresentation
import build.raft.app.assertRestoredActionCardPresentation
import build.raft.app.canonical.message.CanonicalConversationContextWire
import build.raft.app.canonical.message.CanonicalMessageRow
import build.raft.app.canonical.message.MessageAggregateField
import build.raft.app.data.RaftSqlDatabase
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardSeatOutcome
import build.raft.app.data.actionCardFromMessageMetadata
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.v2ActionCardWithPresentation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task #42: an action card in the durable V2 fact keeps what the REST card has: the server presentation
 * (title, labels, warning, display items, generic approval, `card`), sourceServerId, targetServerName and
 * confirmationVersion. They are additive optional keys (App manifest v8), one-way in the store.
 */
class CanonicalMessageV2ActionCardPresentationTest {
    @Test
    fun aDurableCardRestoresWithItsPresentationAndANarrowerCopyNeverTakesItAway() = withFreshDatabase { database ->
        val store = SqlDelightCanonicalMessageV2Store(database = database, now = { 1L })
        val reader = CanonicalMessageV2DurableLastKnownReader(store)
        suspend fun storedCard() = decodeStoredActionCard(
            assertNotNull(reader.read(partitionA, "channel-a")).envelopes.single().fact.actionMetadata,
        )
        runBlocking {
            store.applySnapshot(CanonicalMessageV2SnapshotFrame(scope, listOf(envelope(1, card(confirmationVersion = 3))), cursor(1)))
            val restored = assertNotNull(reader.read(partitionA, "channel-a")).envelopes.single()
            assertRestoredActionCardPresentation(
                assertNotNull(restored.toThreadMessageItem(currentUserId = null)).metadata,
                sourceServerId = "server-a",
            )
            assertEquals(V2ActionCardPresentation, decodeStoredActionCard(restored.fact.actionMetadata).presentation)

            // A copy without the optional keys (and an older credential) keeps the stored ones; state still flows.
            val narrower = card(confirmationVersion = 2).copy(
                state = "executed",
                sourceServerId = null,
                targetServerName = null,
                presentation = null,
            )
            store.applyIncremental(CanonicalMessageV2IncrementalFrame(scope, listOf(envelope(1, narrower)), cursor(1)))
            storedCard().let {
                assertEquals("executed", it.state)
                assertEquals(3, it.confirmationVersion, "the credential never goes down")
                assertEquals("server-a", it.sourceServerId)
                assertEquals("Raft HQ", it.targetServerName)
                assertEquals(V2ActionCardPresentation, it.presentation)
            }
            // A snapshot without them does not clear them either.
            store.applySnapshot(CanonicalMessageV2SnapshotFrame(scope, listOf(envelope(1, narrower.copy(confirmationVersion = null))), cursor(1)))
            assertEquals(3, storedCard().confirmationVersion)
            assertEquals(V2ActionCardPresentation, storedCard().presentation)

            // A newer credential and a rebuilt presentation do replace them.
            val rebuilt = JsonObject(V2ActionCardPresentation + ("title" to Json.parseToJsonElement("\"Created #launch\"")))
            store.applyIncremental(
                CanonicalMessageV2IncrementalFrame(scope, listOf(envelope(1, card(confirmationVersion = 4).copy(presentation = rebuilt))), cursor(1)),
            )
            assertEquals(4, storedCard().confirmationVersion)
            assertEquals(rebuilt, storedCard().presentation)
        }
    }

    @Test
    fun aCardStoredWithoutTheKeysStillDecodesAndRendersTheLegacyFallback() = withFreshDatabase { database ->
        val store = SqlDelightCanonicalMessageV2Store(database = database, now = { 1L })
        val reader = CanonicalMessageV2DurableLastKnownReader(store)
        runBlocking {
            val bare = card(confirmationVersion = null).copy(sourceServerId = null, targetServerName = null, presentation = null)
            store.applySnapshot(CanonicalMessageV2SnapshotFrame(scope, listOf(envelope(1, bare)), cursor(1)))
            val item = assertNotNull(assertNotNull(reader.read(partitionA, "channel-a")).envelopes.single().toThreadMessageItem(null))
            val metadata = item.metadata
            assertEquals("action-card", metadata["actionCard.kind"])
            assertNull(metadata["actionCard.presentationTitle"])
            assertTrue(metadata["actionCard.genericApprovalAllowed"] != "true")
        }
    }

    @Test
    fun localActionCardUpdatedFoldsIntoDurableStoreAndResistsStalePreparedFrames() = withFreshDatabase { database ->
        val store = SqlDelightCanonicalMessageV2Store(database = database, now = { 1L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val applier = CanonicalMessageV2LocalWriteApplier(generationEngine = engine)
        val reader = CanonicalMessageV2DurableLastKnownReader(store)
        val owner = SyncCoreLocalWriteOwner(
            environmentId = "env-test",
            serverId = "server-a",
            principalId = "principal-a",
        )
        suspend fun storedCard() = decodeStoredActionCard(
            assertNotNull(reader.read(partitionA, "channel-a")).envelopes.single().fact.actionMetadata,
        )
        runBlocking {
            engine.withScopeWriter(scope) {
                assertEquals(
                    CanonicalMessageV2CommitResult.Committed,
                    engine.applySnapshot(
                        CanonicalMessageV2SnapshotFrame(scope, listOf(envelope(1, card(confirmationVersion = 3))), cursor(1)),
                    ),
                )
            }
            val updatedPresentationCardJson = """{"schema":"action-card.v1","version":1,"state":"executed"}"""
            val applyResult = applier.apply(
                write = SyncCoreLocalMessageWrite.ActionCardUpdated(
                    owner = owner,
                    streamChannelId = ChannelId("thread-1"),
                    parentChannelId = ChannelId("channel-a"),
                    messageId = MessageId("message-1"),
                    card = ThreadActionCard(
                        type = "channel:create",
                        state = "executed",
                        name = "launch",
                        executedAt = "2026-10-20T08:05:00.000Z",
                        executedByUserName = "Artin",
                        executedByUserId = "user-artin",
                        resultKind = "channel",
                        resultId = "channel-launch",
                        resultName = "launch",
                        sourceServerId = "server-a",
                        targetServerName = "Raft HQ",
                        confirmationVersion = 3,
                        presentationCardJson = updatedPresentationCardJson,
                    ),
                ),
                unifiedMessageStoreEnabled = true,
            )
            assertEquals(CanonicalMessageV2LocalWriteResult.Applied(1), applyResult)
            storedCard().let {
                assertEquals("executed", it.state)
                assertEquals("2026-10-20T08:05:00.000Z", it.executedAt)
                assertEquals("Artin", it.executedByUserName)
                assertEquals("user-artin", it.executedByUserId)
                assertEquals("channel", it.result?.kind)
                assertEquals("channel-launch", it.result?.id)
                assertEquals("launch", it.result?.name)
                assertEquals(Json.parseToJsonElement(updatedPresentationCardJson), it.presentation?.get("card"))
            }

            // A stale `prepared` frame at the same or older confirmationVersion cannot regress a stored terminal card.
            store.applyIncremental(
                CanonicalMessageV2IncrementalFrame(scope, listOf(envelope(1, card(confirmationVersion = 3))), cursor(1)),
            )
            store.applySnapshot(
                CanonicalMessageV2SnapshotFrame(scope, listOf(envelope(1, card(confirmationVersion = null))), cursor(1)),
            )
            storedCard().let {
                assertEquals("executed", it.state, "stale prepared frame must not overwrite terminal state")
                assertEquals("2026-10-20T08:05:00.000Z", it.executedAt)
                assertEquals("channel-launch", it.result?.id)
            }

            // Reconfirming with a strictly higher confirmationVersion IS allowed to transition back to prepared.
            store.applyIncremental(
                CanonicalMessageV2IncrementalFrame(scope, listOf(envelope(1, card(confirmationVersion = 4))), cursor(1)),
            )
            storedCard().let {
                assertEquals("prepared", it.state)
                assertEquals(4, it.confirmationVersion)
            }
        }
    }

    @Test
    fun manifestV10ActionCardLifecycleAndResultFieldsSurviveDurableRoundTrip() = withFreshDatabase { database ->
        val store = SqlDelightCanonicalMessageV2Store(database = database, now = { 1L })
        val reader = CanonicalMessageV2DurableLastKnownReader(store)
        runBlocking {
            val closedByJson = Json.parseToJsonElement("""{"userId":"user-artin","handle":"artin"}""").jsonObject
            val seatOutcomeJson = Json.parseToJsonElement("""{"kind":"ready","purpose":"invite","count":2}""").jsonObject
            val richCard = card(confirmationVersion = 5).copy(
                state = "closed",
                expiresAt = "2026-10-25T08:00:00.000Z",
                requesterUserId = "user-req",
                requesterAgentId = "agent-req",
                closedAt = "2026-10-20T09:00:00.000Z",
                closedBy = closedByJson,
                seatOutcome = seatOutcomeJson,
                result = CanonicalActionCardResultV2(kind = "prepared-request", outcome = "changed_since_prepared", note = "agent_archived"),
            )
            store.applySnapshot(CanonicalMessageV2SnapshotFrame(scope, listOf(envelope(1, richCard)), cursor(1)))
            val restored = assertNotNull(reader.read(partitionA, "channel-a")).envelopes.single()
            val projected = assertNotNull(restored.toThreadMessageItem(currentUserId = "user-artin"))
            val parsedCard = assertNotNull(actionCardFromMessageMetadata(projected.metadata))
            assertEquals("closed", parsedCard.state)
            assertEquals("2026-10-25T08:00:00.000Z", parsedCard.expiresAt)
            assertEquals("user-req", parsedCard.requesterUserId)
            assertEquals("agent-req", parsedCard.requesterAgentId)
            assertEquals("2026-10-20T09:00:00.000Z", parsedCard.closedAt)
            assertEquals("user-artin", parsedCard.closedBy?.userId)
            assertEquals("artin", parsedCard.closedBy?.handle)
            assertEquals(ThreadActionCardSeatOutcome.ReadyInvite(count = 2), parsedCard.seatOutcome)
            assertEquals("changed_since_prepared", parsedCard.resultOutcome)
            assertEquals("agent_archived", parsedCard.resultNote)
        }
    }

    @Test
    fun localActionCardUpdatedPersistsPreparedRequestResultNoteIntoDurableStore() = withFreshDatabase { database ->
        val store = SqlDelightCanonicalMessageV2Store(database = database, now = { 1L })
        val engine = CanonicalMessageV2GenerationEngine(
            coordinator = CanonicalMessageV2BaselineCoordinator(),
            store = store,
            snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
        )
        val applier = CanonicalMessageV2LocalWriteApplier(generationEngine = engine)
        val reader = CanonicalMessageV2DurableLastKnownReader(store)
        val owner = SyncCoreLocalWriteOwner(
            environmentId = "env-test",
            serverId = "server-a",
            principalId = "principal-a",
        )
        runBlocking {
            engine.withScopeWriter(scope) {
                assertEquals(
                    CanonicalMessageV2CommitResult.Committed,
                    engine.applySnapshot(
                        CanonicalMessageV2SnapshotFrame(scope, listOf(envelope(1, card(confirmationVersion = 2))), cursor(1)),
                    ),
                )
            }
            val applyResult = applier.apply(
                write = SyncCoreLocalMessageWrite.ActionCardUpdated(
                    owner = owner,
                    streamChannelId = ChannelId("thread-1"),
                    parentChannelId = ChannelId("channel-a"),
                    messageId = MessageId("message-1"),
                    card = ThreadActionCard(
                        type = "request:prepare",
                        state = "expired",
                        resultKind = "prepared-request",
                        resultOutcome = "changed_since_prepared",
                        resultNote = "agent_archived",
                        confirmationVersion = 2,
                    ),
                ),
                unifiedMessageStoreEnabled = true,
            )
            assertEquals(CanonicalMessageV2LocalWriteResult.Applied(1), applyResult)
            val restored = assertNotNull(reader.read(partitionA, "channel-a")).envelopes.single()
            val stored = decodeStoredActionCard(restored.fact.actionMetadata)
            assertEquals("expired", stored.state)
            assertEquals("prepared-request", stored.result?.kind)
            assertEquals("changed_since_prepared", stored.result?.outcome)
            assertEquals("agent_archived", stored.result?.note)
            val projected = assertNotNull(restored.toThreadMessageItem(currentUserId = "user-artin"))
            val parsed = assertNotNull(actionCardFromMessageMetadata(projected.metadata))
            assertEquals("agent_archived", parsed.resultNote)
        }
    }

    @Test
    fun manifestV10ForwardedBundlePreservesAuthorIdAttachmentsAndPublicOnlySourceNav() = withFreshDatabase { database ->
        val store = SqlDelightCanonicalMessageV2Store(database = database, now = { 1L })
        val reader = CanonicalMessageV2DurableLastKnownReader(store)
        val rawPublicAndPrivateBundle =
            Json.parseToJsonElement(
                """
                {
                  "kind": "forwarded-bundle",
                  "version": 1,
                  "forwardedItems": [
                    {
                      "index": 0,
                      "sourceMessageSeq": 42,
                      "sourceIsThreadParent": true,
                      "sourceTargetId": "ch-public",
                      "sourceMessageId": "msg-pub-1",
                      "sourceAuthorSnapshot": {"type": "user", "id": "user-alice", "name": "Alice", "uniqueName": "alice"},
                      "sourceCreatedAt": "2026-10-20T08:00:00.000Z",
                      "sourceTargetSnapshot": {"type": "channel", "label": "#launch", "labelVisibility": "public"},
                      "contentSnapshot": "Ship it!",
                      "attachmentPolicy": "projected",
                      "attachmentSnapshots": [{"id": "att-1", "filename": "shot.png", "mimeType": "image/png", "width": 800, "height": 600}],
                      "provenanceState": "available"
                    },
                    {
                      "index": 1,
                      "sourceMessageSeq": 99,
                      "sourceTargetId": "ch-secret",
                      "sourceMessageId": "msg-secret-1",
                      "sourceAuthorSnapshot": {"type": "agent", "id": "agent-bot", "name": "Bot", "uniqueName": "bot"},
                      "sourceCreatedAt": "2026-10-20T08:01:00.000Z",
                      "sourceTargetSnapshot": {"type": "private", "label": "Private", "labelVisibility": "private"},
                      "contentSnapshot": "Secret note",
                      "attachmentPolicy": "projected",
                      "attachmentSnapshots": [],
                      "provenanceState": "available"
                    }
                  ]
                }
                """.trimIndent(),
            )
        val foldInput = CanonicalMessageFoldInput(
            kind = CanonicalMessageFoldKind.New,
            row = CanonicalMessageRow(
                id = "message-fwd-1",
                channelId = "channel-a",
                seq = 1L,
                senderType = "user",
                senderId = "user-artin",
                content = "Forwarded 2 messages",
                messageType = "chat",
                createdAt = "2026-10-20T08:05:00.000Z",
                senderName = "Artin",
                actionMetadata = rawPublicAndPrivateBundle,
                conversationContext = CanonicalConversationContextWire("channel"),
            ),
            presentAggregates = MessageAggregateField.entries.toList(),
        )
        runBlocking {
            val conversion = assertIs<CanonicalMessageV2EnvelopeConversion.Converted>(
                foldInput.toCanonicalMessageV2Conversion(partitionA, replyCount = 0, allowPartial = false),
            )
            val encodedBytes = encodeCanonicalMessageV2(conversion.envelope, partitionA.serverId)
            assertTrue(!encodedBytes.contains("\"sourceMessageId\""), "R27: raw sourceMessageId must never enter shared bytes")
            assertTrue(!encodedBytes.contains("\"provenanceState\""), "R27: raw provenanceState must never enter shared bytes")
            assertTrue(!encodedBytes.contains("msg-secret-1"), "private forwarded source message id must never enter shared bytes")
            assertTrue(!encodedBytes.contains("ch-secret"), "private forwarded source channel id must never enter shared bytes")

            store.applySnapshot(CanonicalMessageV2SnapshotFrame(scope, listOf(conversion.envelope), cursor(1)))
            val restored = assertNotNull(reader.read(partitionA, "channel-a")).envelopes.single()
            val projected = assertNotNull(restored.toThreadMessageItem(currentUserId = "user-artin"))
            val bundle = assertNotNull(projected.forwardBundle)
            assertEquals(2, bundle.messages.size)
            val pubItem = bundle.messages[0]
            assertEquals("user-alice", pubItem.authorId)
            assertTrue(pubItem.attachmentsProjected)
            assertEquals("att-1", pubItem.attachments.single().id)
            assertEquals(800, pubItem.attachments.single().width)
            assertEquals(600, pubItem.attachments.single().height)
            assertEquals("#launch", bundle.visibleSource?.label)
            assertEquals("ch-public", bundle.visibleSource?.channelId)
            assertEquals("msg-pub-1", bundle.visibleSource?.messageId)
            val privItem = bundle.messages[1]
            assertEquals("agent-bot", privItem.authorId)
        }
    }

    private fun card(confirmationVersion: Int?) =
        v2ActionCardWithPresentation().copy(sourceServerId = "server-a", confirmationVersion = confirmationVersion)

    private val partitionA = DurablePartitionKey("server-a", "principal-a", SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID, "env-test")
    private val scope = SyncScopeKey(partitionA, "channel-a", "channel")

    private fun cursor(latest: Long) = PersistedCursor(latest, 1, latest, hasLoadedOldest = true, epoch = "epoch-v2")

    private val cardDecodeJson = Json { ignoreUnknownKeys = true }

    private fun decodeStoredActionCard(actionMetadata: JsonObject?): CanonicalActionMetadataV2.ActionCard =
        assertIs<CanonicalActionMetadataV2.ActionCard>(
            cardDecodeJson.decodeFromJsonElement(CanonicalActionMetadataV2.serializer(), assertNotNull(actionMetadata)),
        )

    private fun envelope(seq: Long, actionMetadata: CanonicalActionMetadataV2) = CanonicalMessageEnvelopeV2(
        fact = CanonicalMessageNodeV2(
            id = "message-$seq",
            seq = seq,
            senderType = "agent",
            senderId = "agent-a",
            content = "Create #launch?",
            messageType = "chat",
            createdAt = "2026-10-20T08:00:00.000Z",
            senderName = "Friday",
            actionMetadata = actionMetadata.toJsonObject(),
        ),
        context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-a", "channel-a")),
    )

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
