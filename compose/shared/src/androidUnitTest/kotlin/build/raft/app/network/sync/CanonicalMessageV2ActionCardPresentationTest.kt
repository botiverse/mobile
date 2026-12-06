package build.raft.app.network.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.V2ActionCardPresentation
import build.raft.app.assertRestoredActionCardPresentation
import build.raft.app.data.RaftSqlDatabase
import build.raft.app.data.ThreadActionCard
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.v2ActionCardWithPresentation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
        suspend fun storedCard() = assertIs<CanonicalActionMetadataV2.ActionCard>(
            assertNotNull(reader.read(partitionA, "channel-a")).envelopes.single().fact.actionMetadata,
        )
        runBlocking {
            store.applySnapshot(CanonicalMessageV2SnapshotFrame(scope, listOf(envelope(1, card(confirmationVersion = 3))), cursor(1)))
            val restored = assertNotNull(reader.read(partitionA, "channel-a")).envelopes.single()
            assertRestoredActionCardPresentation(
                assertNotNull(restored.toThreadMessageItem(currentUserId = null)).metadata,
                sourceServerId = "server-a",
            )
            assertEquals(V2ActionCardPresentation, (restored.fact.actionMetadata as CanonicalActionMetadataV2.ActionCard).presentation)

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
        suspend fun storedCard() = assertIs<CanonicalActionMetadataV2.ActionCard>(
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

    private fun card(confirmationVersion: Int?) =
        v2ActionCardWithPresentation().copy(sourceServerId = "server-a", confirmationVersion = confirmationVersion)

    private val partitionA = DurablePartitionKey("server-a", "principal-a", SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID, "env-test")
    private val scope = SyncScopeKey(partitionA, "channel-a", "channel")

    private fun cursor(latest: Long) = PersistedCursor(latest, 1, latest, hasLoadedOldest = true, epoch = "epoch-v2")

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
            actionMetadata = actionMetadata,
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
