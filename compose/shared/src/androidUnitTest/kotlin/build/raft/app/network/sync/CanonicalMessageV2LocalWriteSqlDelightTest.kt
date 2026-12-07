package build.raft.app.network.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.canonical.message.MessageAggregateField
import build.raft.app.data.RaftSqlDatabase
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.Presence
import build.raft.app.model.ThreadId
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Verifies [CanonicalMessageV2LocalWriteApplier] against the real [SqlDelightCanonicalMessageV2Store]
 * (not an in-memory fake), covering the production `requireUnknownFieldsInFrame` check on
 * `SendConfirmed` in both top-level channels and reply threads.
 */
class CanonicalMessageV2LocalWriteSqlDelightTest {
    private val partition =
        DurablePartitionKey(
            serverId = "server-1",
            principalId = "user-1",
            consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            environmentId = "prod",
        )
    private val owner =
        SyncCoreLocalWriteOwner(
            environmentId = "prod",
            serverId = "server-1",
            principalId = "user-1",
        )
    private val channelScope = SyncScopeKey(partition = partition, scopeId = "channel-1", scopeKind = "channel")
    private val threadScope = SyncScopeKey(partition = partition, scopeId = "thread-1", scopeKind = "thread")
    private val viewer =
        MemberProfile(
            id = MemberId("user-1"),
            displayName = "Artin",
            handle = "artin",
            kind = MemberKind.Human,
            presence = Presence.Active,
        )

    @Test
    fun sendConfirmedCommitsToRealSqlDelightStoreForChannelAndReplyThread() = withFreshDatabase { database ->
        val store = SqlDelightCanonicalMessageV2Store(database = database, now = { 1_000L })
        val engine =
            CanonicalMessageV2GenerationEngine(
                coordinator = CanonicalMessageV2BaselineCoordinator(),
                store = store,
                snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
            )
        val applier = CanonicalMessageV2LocalWriteApplier(generationEngine = engine)

        runBlocking {
            // Baseline both top-level channel and reply thread in SQLite.
            val seedChannel =
                CanonicalMessageEnvelopeV2(
                    fact =
                        CanonicalMessageNodeV2(
                            id = "m-10",
                            seq = 10L,
                            senderType = "user",
                            senderId = "user-1",
                            content = "root",
                            messageType = "chat",
                            createdAt = "2026-12-07T10:00:00.000Z",
                            senderName = "Artin",
                        ),
                    context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
                )
            store.applySnapshot(
                CanonicalMessageV2SnapshotFrame(
                    scope = channelScope,
                    envelopes = listOf(seedChannel),
                    cursor = PersistedCursor(10L, 10L, 10L, hasLoadedOldest = true, epoch = "epoch-v2"),
                ),
            )
            val threadParent = CanonicalMessageV2ThreadParent("channel", "channel-1", "m-10")
            val seedReply =
                CanonicalMessageEnvelopeV2(
                    fact =
                        CanonicalMessageNodeV2(
                            id = "r-20",
                            seq = 20L,
                            senderType = "user",
                            senderId = "user-1",
                            content = "first reply",
                            messageType = "chat",
                            createdAt = "2026-12-07T10:01:00.000Z",
                            senderName = "Artin",
                        ),
                    context =
                        CanonicalConversationContextV2.Thread(
                            replyScope = ReplyScopeRefV2("server-1", "thread-1"),
                            parentTopLevelScope = TopLevelScopeRefV2.Channel("server-1", "channel-1"),
                            rootMessageRef = MessageRefV2("server-1", "m-10"),
                        ),
                    replyMembership =
                        ReplyMembershipV2(
                            root = MessageRefV2("server-1", "m-10"),
                            parentScope = ReplyScopeRefV2("server-1", "thread-1"),
                        ),
                )
            store.applySnapshot(
                CanonicalMessageV2SnapshotFrame(
                    scope = threadScope,
                    envelopes = listOf(seedReply),
                    cursor =
                        PersistedCursor(
                            latestSeq = 20L,
                            oldestLoadedSeq = 20L,
                            newestLoadedSeq = 20L,
                            hasLoadedOldest = true,
                            epoch = "epoch-v2",
                            parentScopeKind = threadParent.parentScopeKind,
                            parentScopeId = threadParent.parentScopeId,
                            rootMessageId = threadParent.rootMessageId,
                        ),
                ),
            )

            // 1. Top-level channel SendConfirmed with attachment + mention commits cleanly (no IllegalArgumentException).
            val channelResult =
                applier.apply(
                    write =
                        SyncCoreLocalMessageWrite.SendConfirmed(
                            owner = owner,
                            streamChannelId = ChannelId("channel-1"),
                            localMessageId = "local-11",
                            randomId = "rand-11",
                            message =
                                Message(
                                    id = MessageId("m-11"),
                                    threadId = ThreadId("channel-1"),
                                    channelId = ChannelId("channel-1"),
                                    seq = 11L,
                                    author = viewer,
                                    timestampLabel = "2026-12-07T10:02:00.000Z",
                                    body = "hello @lagoon",
                                    attachments =
                                        listOf(
                                            Attachment(
                                                id = AttachmentId("att-1"),
                                                name = "clip.png",
                                                mimeType = "image/png",
                                                sizeBytes = 512L,
                                                sizeLabel = "",
                                            ),
                                        ),
                                    senderMembershipStatus = "owner",
                                    mentions = listOf(MessageMention(type = "agent", id = "agent-1", name = "Lagoon")),
                                ),
                        ),
                    unifiedMessageStoreEnabled = true,
                )
            assertEquals(CanonicalMessageV2LocalWriteResult.Applied(1), channelResult)
            val storedChannelFact = assertNotNull(store.readFactById(channelScope, "m-11"))
            assertEquals("hello @lagoon", storedChannelFact.envelope.fact.content)
            assertEquals("owner", storedChannelFact.envelope.fact.senderMembershipStatus)
            assertEquals(listOf("att-1"), storedChannelFact.envelope.fact.attachments.map { it.id })
            assertEquals(listOf("agent-1"), storedChannelFact.envelope.fact.mentions.map { it.id })
            assertEquals(
                setOf(MessageAggregateField.SenderDescription, MessageAggregateField.Reactions),
                storedChannelFact.unknownFields,
            )

            // 2. Subsequent full REST/WS frame completes the two unknown aggregates cleanly.
            store.applyIncremental(
                CanonicalMessageV2IncrementalFrame(
                    scope = channelScope,
                    envelopes =
                        listOf(
                            storedChannelFact.envelope.copy(
                                fact =
                                    storedChannelFact.envelope.fact.copy(
                                        senderDescription = "Founder",
                                        reactions = listOf(ReactionFact("👍", 1)),
                                    ),
                            ),
                        ),
                    cursor = PersistedCursor(11L, 10L, 11L, hasLoadedOldest = true, epoch = "epoch-v2"),
                ),
            )
            val completed = assertNotNull(store.readFactById(channelScope, "m-11"))
            assertEquals("Founder", completed.envelope.fact.senderDescription)
            assertEquals(listOf(ReactionFact("👍", 1)), completed.envelope.fact.reactions)
            assertTrue(completed.unknownFields.isEmpty())

            // 3. Reply-thread SendConfirmed commits cleanly against real SQLite.
            val threadResult =
                applier.apply(
                    write =
                        SyncCoreLocalMessageWrite.SendConfirmed(
                            owner = owner,
                            streamChannelId = ChannelId("thread-1"),
                            localMessageId = "local-21",
                            randomId = "rand-21",
                            message =
                                Message(
                                    id = MessageId("r-21"),
                                    threadId = ThreadId("thread-1"),
                                    channelId = ChannelId("thread-1"),
                                    seq = 21L,
                                    author = viewer,
                                    timestampLabel = "2026-12-07T10:03:00.000Z",
                                    body = "reply body",
                                ),
                            parentChannelId = ChannelId("channel-1"),
                            parentMessageId = MessageId("m-10"),
                        ),
                    unifiedMessageStoreEnabled = true,
                )
            assertEquals(CanonicalMessageV2LocalWriteResult.Applied(1), threadResult)
            val storedReplyFact = assertNotNull(store.readFactById(threadScope, "r-21"))
            assertEquals("reply body", storedReplyFact.envelope.fact.content)
            assertEquals(ReplyScopeRefV2("server-1", "thread-1"), storedReplyFact.envelope.replyMembership?.parentScope)
        }
    }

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
