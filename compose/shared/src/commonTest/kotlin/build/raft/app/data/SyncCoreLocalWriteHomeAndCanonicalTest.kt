package build.raft.app.data

import build.raft.app.canonical.message.MessageAggregateField
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageMention
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.network.sync.CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES
import build.raft.app.network.sync.CanonicalAttachmentV2
import build.raft.app.network.sync.CanonicalConversationContextV2
import build.raft.app.network.sync.CanonicalMessageEnvelopeV2
import build.raft.app.network.sync.CanonicalMessageNodeV2
import build.raft.app.network.sync.CanonicalMessageV2BaselineCoordinator
import build.raft.app.network.sync.CanonicalMessageV2Coverage
import build.raft.app.network.sync.CanonicalMessageV2GenerationEngine
import build.raft.app.network.sync.CanonicalMessageV2IncrementalFrame
import build.raft.app.network.sync.CanonicalMessageV2LocalWriteApplier
import build.raft.app.network.sync.CanonicalMessageV2LocalWriteResult
import build.raft.app.network.sync.CanonicalMessageV2SingleFact
import build.raft.app.network.sync.CanonicalMessageV2SnapshotCommitObserver
import build.raft.app.network.sync.CanonicalMessageV2SnapshotFrame
import build.raft.app.network.sync.CanonicalMessageV2Store
import build.raft.app.network.sync.CanonicalMessageV2StoreWriteResult
import build.raft.app.network.sync.CanonicalMessageV2ThreadParent
import build.raft.app.network.sync.DurablePartitionKey
import build.raft.app.network.sync.PersistedCursor
import build.raft.app.network.sync.ReactionFact
import build.raft.app.network.sync.RestoredCanonicalMessageV2Scope
import build.raft.app.network.sync.SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID
import build.raft.app.network.sync.SyncCoreLocalMessageWrite
import build.raft.app.network.sync.SyncCoreLocalMessageWriteCoordinator
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.network.sync.SyncScopeId
import build.raft.app.network.sync.SyncScopeKey
import build.raft.app.network.sync.TopLevelScopeRefV2
import build.raft.app.network.sync.validateCanonicalMessageV2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sync Core Cut 2 (`dm:@artin:#189`):
 * - Local message writes coordinate synchronously into [SharedHomeStore] (0ms channel/DM preview
 *   and unread clear, canonical promotion with row guard against lagging reloads, optimistic
 *   revert, reply-thread isolation, edit/retract/hide-for-me, and strict owner isolation).
 * - Confirmed local writes fold into durable [CanonicalMessageV2GenerationEngine] via
 *   [CanonicalMessageV2LocalWriteApplier] (strictly gated on `unifiedMessageStoreEnabled`,
 *   preserving V2 invariants for `SendConfirmed`, `MessageEdited`, `MessageRetracted`, and
 *   `MessageHiddenForMe`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncCoreLocalWriteHomeAndCanonicalTest {
    @Test
    fun optimisticSendConfirmAndLaggingReloadKeepHomePreviewAndClearUnread() = runTest {
        val h = homeHarness(unread = 3, lastSeq = 10L, lastId = "m-10", lastPreview = "old msg")
        val coordinator = SyncCoreLocalMessageWriteCoordinator(onWrite = h.store::applyLocalMessageWrite)

        // 1. Optimistic send stages preview at 0ms and clears unread on the channel.
        coordinator.publish(
            SyncCoreLocalMessageWrite.OptimisticSendStaged(
                owner = h.owner,
                streamChannelId = ChannelId("channel-1"),
                localMessageId = "local-1",
                randomId = "rand-1",
                body = "hello home",
                timestampLabel = "2026-12-05T10:00:00Z",
                author = h.viewer,
            )
        )
        val afterOptimistic = h.channel()
        assertEquals(MessageId("local-1"), afterOptimistic.lastMessageId)
        assertEquals("hello home", afterOptimistic.lastMessagePreview)
        assertEquals("Me", afterOptimistic.lastMessageSenderName)
        assertEquals(0, afterOptimistic.unreadCount)

        // 2. HTTP 200 confirmed send promotes to canonical id + seq 11 and installs row guard.
        val confirmed =
            Message(
                id = MessageId("m-11"),
                threadId = ThreadId("channel-1"),
                channelId = ChannelId("channel-1"),
                seq = 11L,
                author = h.viewer,
                timestampLabel = "2026-12-05T10:00:01Z",
                body = "hello home",
            )
        coordinator.publish(
            SyncCoreLocalMessageWrite.SendConfirmed(
                owner = h.owner,
                streamChannelId = ChannelId("channel-1"),
                localMessageId = "local-1",
                randomId = "rand-1",
                message = confirmed,
            )
        )
        val afterConfirm = h.channel()
        assertEquals(MessageId("m-11"), afterConfirm.lastMessageId)
        assertEquals(11L, afterConfirm.lastMessageSeq)
        assertEquals("hello home", afterConfirm.lastMessagePreview)
        assertEquals(0, afterConfirm.unreadCount)

        // 3. A lagging Home reload returning seq 10 must not regress the row back to "old msg".
        h.store.accept(SharedHomeIntent.Refresh)
        runCurrent()
        val afterLaggingReload = h.channel()
        assertEquals(MessageId("m-11"), afterLaggingReload.lastMessageId)
        assertEquals(11L, afterLaggingReload.lastMessageSeq)
        assertEquals("hello home", afterLaggingReload.lastMessagePreview)

        h.scope.cancel()
    }

    @Test
    fun optimisticRevertRestoresPreOptimisticBaselineAndReplyThreadDoesNotClobberParentChannel() = runTest {
        val h = homeHarness(unread = 0, lastSeq = 10L, lastId = "m-10", lastPreview = "baseline preview")
        val coordinator = SyncCoreLocalMessageWriteCoordinator(onWrite = h.store::applyLocalMessageWrite)

        // Reply-thread send carries parentMessageId -> must NOT overwrite top-level channel preview.
        coordinator.publish(
            SyncCoreLocalMessageWrite.OptimisticSendStaged(
                owner = h.owner,
                streamChannelId = ChannelId("channel-1"),
                localMessageId = "local-reply-1",
                randomId = "rand-reply-1",
                body = "reply body",
                timestampLabel = "2026-12-05T10:01:00Z",
                author = h.viewer,
                parentChannelId = ChannelId("channel-1"),
                parentMessageId = MessageId("m-10"),
            )
        )
        assertEquals("baseline preview", h.channel().lastMessagePreview)
        assertEquals(MessageId("m-10"), h.channel().lastMessageId)

        // Top-level optimistic send -> then reverted -> restores baseline cleanly.
        coordinator.publish(
            SyncCoreLocalMessageWrite.OptimisticSendStaged(
                owner = h.owner,
                streamChannelId = ChannelId("channel-1"),
                localMessageId = "local-2",
                randomId = "rand-2",
                body = "draft to cancel",
                timestampLabel = "2026-12-05T10:02:00Z",
                author = h.viewer,
            )
        )
        assertEquals("draft to cancel", h.channel().lastMessagePreview)

        coordinator.publish(
            SyncCoreLocalMessageWrite.OptimisticSendReverted(
                owner = h.owner,
                streamChannelId = ChannelId("channel-1"),
                localMessageId = "local-2",
                randomId = "rand-2",
            )
        )
        val restored = h.channel()
        assertEquals(MessageId("m-10"), restored.lastMessageId)
        assertEquals(10L, restored.lastMessageSeq)
        assertEquals("baseline preview", restored.lastMessagePreview)

        h.scope.cancel()
    }

    @Test
    fun editRetractHideForMeAndOwnerIsolationOnHome() = runTest {
        val h = homeHarness(unread = 0, lastSeq = 10L, lastId = "m-10", lastPreview = "initial body")
        val coordinator = SyncCoreLocalMessageWriteCoordinator(onWrite = h.store::applyLocalMessageWrite)

        // Wrong server / wrong principal are strictly ignored.
        coordinator.publish(
            SyncCoreLocalMessageWrite.MessageEdited(
                owner = h.owner.copy(serverId = "server-other"),
                streamChannelId = ChannelId("channel-1"),
                messageId = MessageId("m-10"),
                body = "cross-server leak",
            )
        )
        coordinator.publish(
            SyncCoreLocalMessageWrite.MessageEdited(
                owner = h.owner.copy(principalId = "user-other"),
                streamChannelId = ChannelId("channel-1"),
                messageId = MessageId("m-10"),
                body = "cross-user leak",
            )
        )
        assertEquals("initial body", h.channel().lastMessagePreview)

        // Editing a non-latest message leaves preview untouched.
        coordinator.publish(
            SyncCoreLocalMessageWrite.MessageEdited(
                owner = h.owner,
                streamChannelId = ChannelId("channel-1"),
                messageId = MessageId("m-older"),
                body = "older edit",
            )
        )
        assertEquals("initial body", h.channel().lastMessagePreview)

        // Editing the latest DM/channel message updates preview at 0ms.
        coordinator.publish(
            SyncCoreLocalMessageWrite.MessageEdited(
                owner = h.owner,
                streamChannelId = ChannelId("channel-1"),
                messageId = MessageId("m-10"),
                body = "edited body",
            )
        )
        assertEquals("edited body", h.channel().lastMessagePreview)

        // Retracting latest updates preview to tombstone.
        coordinator.publish(
            SyncCoreLocalMessageWrite.MessageRetracted(
                owner = h.owner,
                streamChannelId = ChannelId("channel-1"),
                messageId = MessageId("m-10"),
                tombstoneBody = "",
                deletedAt = "2026-12-05T10:05:00Z",
            )
        )
        assertEquals("", h.channel().lastMessagePreview)

        // Hide-for-me on DM row scrubs preview and marks Home dirty for refresh.
        coordinator.publish(
            SyncCoreLocalMessageWrite.MessageHiddenForMe(
                owner = h.owner,
                streamChannelId = ChannelId("dm-1"),
                messageId = MessageId("dm-m-5"),
            )
        )
        assertNull(h.dm().lastMessagePreview)
        assertTrue(h.store.state.value.homeRealtimeDirty)

        h.scope.cancel()
    }

    @Test
    fun canonicalMessageV2LocalWriteApplierRespectsGateAndFoldsConfirmedWrites() = runTest {
        val store = LocalWriteFakeCanonicalMessageV2Store()
        val engine =
            CanonicalMessageV2GenerationEngine(
                coordinator = CanonicalMessageV2BaselineCoordinator(),
                store = store,
                snapshotCommitObserver = CanonicalMessageV2SnapshotCommitObserver {},
            )
        val applier = CanonicalMessageV2LocalWriteApplier(generationEngine = engine)
        val owner =
            SyncCoreLocalWriteOwner(
                environmentId = "https://api.raft.build",
                serverId = "server-1",
                principalId = "user-1",
            )
        val partition =
            DurablePartitionKey(
                environmentId = owner.environmentId,
                serverId = owner.serverId,
                principalId = owner.principalId,
                consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            )
        val channelScope = SyncScopeKey(partition = partition, scopeId = "channel-1", scopeKind = "channel")
        val threadScope = SyncScopeKey(partition = partition, scopeId = "thread-1", scopeKind = "thread")

        // Seed baselined channel & thread scopes with one existing message in channel.
        val existingFact =
            CanonicalMessageEnvelopeV2(
                fact =
                    CanonicalMessageNodeV2(
                        id = "m-10",
                        seq = 10L,
                        senderType = "user",
                        senderId = "user-1",
                        content = "original",
                        messageType = "chat",
                        createdAt = "2026-12-05T09:00:00.000Z",
                        senderName = "Me",
                        attachments = listOf(CanonicalAttachmentV2("att-1", "a.png", "image/png", 123L)),
                        reactions = listOf(ReactionFact("👍", 1)),
                    ),
                context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel("server-1", "channel-1")),
            )
        store.seedScope(
            scope = channelScope,
            cursor = PersistedCursor(latestSeq = 10L, oldestLoadedSeq = 10L, newestLoadedSeq = 10L),
            envelopes = listOf(existingFact),
        )
        store.seedScope(
            scope = threadScope,
            cursor =
                PersistedCursor(
                    latestSeq = 20L,
                    oldestLoadedSeq = 20L,
                    newestLoadedSeq = 20L,
                    parentScopeKind = "channel",
                    parentScopeId = "channel-1",
                    rootMessageId = "m-10",
                ),
            envelopes = emptyList(),
        )

        val viewer =
            MemberProfile(
                id = MemberId("user-1"),
                displayName = "Me",
                handle = "me",
                kind = MemberKind.Human,
                presence = Presence.Active,
            )

        // 0. Disabled gate -> zero writes.
        val disabledResult =
            applier.apply(
                write =
                    SyncCoreLocalMessageWrite.MessageEdited(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        messageId = MessageId("m-10"),
                        body = "should not apply",
                    ),
                unifiedMessageStoreEnabled = false,
            )
        assertEquals(CanonicalMessageV2LocalWriteResult.Disabled, disabledResult)
        assertEquals("original", store.readFactById(channelScope, "m-10")?.envelope?.fact?.content)

        // 1. Optimistic write -> skipped (stays in MMKV journal, not durable canonical V2).
        val optimisticResult =
            applier.apply(
                write =
                    SyncCoreLocalMessageWrite.OptimisticSendStaged(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        localMessageId = "local-1",
                        randomId = "rand-1",
                        body = "pending",
                        timestampLabel = "2026-12-05T10:00:00.000Z",
                        author = viewer,
                    ),
                unifiedMessageStoreEnabled = true,
            )
        assertIs<CanonicalMessageV2LocalWriteResult.Skipped>(optimisticResult)

        // 2. SendConfirmed on top-level channel -> inserts canonical V2 fact with insertOnly + V2-allowed unknown aggregates.
        val confirmedTopLevel =
            applier.apply(
                write =
                    SyncCoreLocalMessageWrite.SendConfirmed(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        localMessageId = "local-1",
                        randomId = "rand-1",
                        message =
                            Message(
                                id = MessageId("m-11"),
                                threadId = ThreadId("channel-1"),
                                channelId = ChannelId("channel-1"),
                                seq = 11L,
                                author = viewer,
                                timestampLabel = "2026-12-05T10:00:01.000Z",
                                body = "sent top-level",
                                attachments =
                                    listOf(
                                        Attachment(
                                            id = AttachmentId("att-send-1"),
                                            name = "photo.png",
                                            mimeType = "image/png",
                                            sizeBytes = 2048L,
                                            sizeLabel = "",
                                        ),
                                    ),
                                senderMembershipStatus = "member",
                                mentions = listOf(MessageMention(type = "human", id = "u-2", name = "bob")),
                            ),
                    ),
                unifiedMessageStoreEnabled = true,
            )
        assertEquals(CanonicalMessageV2LocalWriteResult.Applied(1), confirmedTopLevel)
        val storedTop = store.readFactById(channelScope, "m-11")
        assertEquals("sent top-level", storedTop?.envelope?.fact?.content)
        assertEquals("user", storedTop?.envelope?.fact?.senderType)
        assertEquals("chat", storedTop?.envelope?.fact?.messageType)
        assertEquals("member", storedTop?.envelope?.fact?.senderMembershipStatus)
        assertEquals(listOf("att-send-1"), storedTop?.envelope?.fact?.attachments?.map { it.id })
        assertEquals(listOf("u-2"), storedTop?.envelope?.fact?.mentions?.map { it.id })
        assertEquals(
            CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES.toSet(),
            storedTop?.unknownFields,
        )

        // 2b. SendConfirmed with unmodeled action/forward metadata -> skipped cleanly so WS/REST writes full fact.
        val skippedRichSend =
            applier.apply(
                write =
                    SyncCoreLocalMessageWrite.SendConfirmed(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        localMessageId = "local-rich",
                        randomId = "rand-rich",
                        message =
                            Message(
                                id = MessageId("m-12"),
                                threadId = ThreadId("channel-1"),
                                channelId = ChannelId("channel-1"),
                                seq = 12L,
                                author = viewer,
                                timestampLabel = "2026-12-05T10:00:02.000Z",
                                body = "forwarded",
                            ),
                        hasUnmodeledActionMetadata = true,
                    ),
                unifiedMessageStoreEnabled = true,
            )
        assertEquals(CanonicalMessageV2LocalWriteResult.Skipped("unsupported_local_send_metadata"), skippedRichSend)
        assertNull(store.readFactById(channelScope, "m-12"))

        // 3. SendConfirmed on reply thread -> preserves stored threadParent + replyMembership.
        val confirmedThread =
            applier.apply(
                write =
                    SyncCoreLocalMessageWrite.SendConfirmed(
                        owner = owner,
                        streamChannelId = ChannelId("thread-1"),
                        randomId = "rand-2",
                        message =
                            Message(
                                id = MessageId("r-21"),
                                threadId = ThreadId("thread-1"),
                                channelId = ChannelId("thread-1"),
                                seq = 21L,
                                author = viewer,
                                timestampLabel = "2026-12-05T10:01:00.000Z",
                                body = "sent reply",
                            ),
                        parentChannelId = ChannelId("channel-1"),
                        parentMessageId = MessageId("m-10"),
                    ),
                unifiedMessageStoreEnabled = true,
            )
        assertEquals(CanonicalMessageV2LocalWriteResult.Applied(1), confirmedThread)
        val storedReply = store.readFactById(threadScope, "r-21")
        val replyCtx = assertIs<CanonicalConversationContextV2.Thread>(storedReply?.envelope?.context)
        assertEquals("m-10", replyCtx.rootMessageRef.messageId)
        assertEquals("channel-1", replyCtx.parentTopLevelScope.scopeId)
        assertEquals("thread-1", storedReply?.envelope?.replyMembership?.parentScope?.scopeId)

        // 4. MessageEdited -> updates content + bodyRevision + editedAt while keeping attachments/reactions.
        val editResult =
            applier.apply(
                write =
                    SyncCoreLocalMessageWrite.MessageEdited(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        messageId = MessageId("m-10"),
                        body = "edited original",
                        bodyRevision = "2",
                        editedAt = "2026-12-05T10:02:00.000Z",
                    ),
                unifiedMessageStoreEnabled = true,
            )
        assertEquals(CanonicalMessageV2LocalWriteResult.Applied(1), editResult)
        val editedFact = store.readFactById(channelScope, "m-10")?.envelope?.fact
        assertEquals("edited original", editedFact?.content)
        assertEquals("2", editedFact?.bodyRevision)
        assertEquals("2026-12-05T10:02:00.000Z", editedFact?.editedAt)
        assertEquals(1, editedFact?.attachments?.size)
        assertEquals(1, editedFact?.reactions?.size)

        // 5. MessageRetracted -> sets deletedAt, clears content/attachments/reactions; subsequent edit is ignored (RFC 077).
        val retractResult =
            applier.apply(
                write =
                    SyncCoreLocalMessageWrite.MessageRetracted(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        messageId = MessageId("m-10"),
                        tombstoneBody = "",
                        deletedAt = "2026-12-05T10:03:00.000Z",
                    ),
                unifiedMessageStoreEnabled = true,
            )
        assertEquals(CanonicalMessageV2LocalWriteResult.Applied(1), retractResult)
        val retractedFact = store.readFactById(channelScope, "m-10")?.envelope?.fact
        assertEquals("2026-12-05T10:03:00.000Z", retractedFact?.deletedAt)
        assertEquals("", retractedFact?.content)
        assertTrue(retractedFact?.attachments.orEmpty().isEmpty())
        assertTrue(retractedFact?.reactions.orEmpty().isEmpty())

        val postRetractEdit =
            applier.apply(
                write =
                    SyncCoreLocalMessageWrite.MessageEdited(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        messageId = MessageId("m-10"),
                        body = "cannot revive",
                    ),
                unifiedMessageStoreEnabled = true,
            )
        assertIs<CanonicalMessageV2LocalWriteResult.Skipped>(postRetractEdit)
        assertEquals("", store.readFactById(channelScope, "m-10")?.envelope?.fact?.content)

        // 6. MessageHiddenForMe -> records viewer overlay.
        val hideResult =
            applier.apply(
                write =
                    SyncCoreLocalMessageWrite.MessageHiddenForMe(
                        owner = owner,
                        streamChannelId = ChannelId("channel-1"),
                        messageId = MessageId("m-11"),
                    ),
                unifiedMessageStoreEnabled = true,
            )
        assertEquals(CanonicalMessageV2LocalWriteResult.Applied(1), hideResult)
        assertTrue("m-11" in store.readHiddenForMeMessageIds(channelScope))
    }

    private class HomeHarness(
        val scope: CoroutineScope,
        val store: SharedHomeStore,
        val owner: SyncCoreLocalWriteOwner,
        val viewer: MemberProfile,
    ) {
        fun channel(): HomeChannelRow {
            val content = store.state.value.content as SharedHomeContentState.Content
            return content.snapshot.channels.single()
        }

        fun dm(): HomeDirectMessageRow {
            val content = store.state.value.content as SharedHomeContentState.Content
            return content.snapshot.directMessages.single()
        }
    }

    private suspend fun TestScope.homeHarness(
        unread: Int,
        lastSeq: Long,
        lastId: String,
        lastPreview: String,
    ): HomeHarness {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val session = authSessionFixture()
        val viewer =
            MemberProfile(
                id = MemberId("user-1"),
                displayName = "Me",
                handle = "me@example.com",
                kind = MemberKind.Human,
                presence = Presence.Active,
            )
        val snapshot =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "One", unreadCount = unread),
                currentMember = viewer,
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("channel-1"),
                            channelId = ChannelId("channel-1"),
                            name = "general",
                            unreadCount = unread,
                            unreadCountKnown = true,
                            lastMessageId = MessageId(lastId),
                            lastMessageSeq = lastSeq,
                            lastMessagePreview = lastPreview,
                            lastMessageAt = "2026-12-05T09:00:00Z",
                            lastMessageSenderName = "Alice",
                        )
                    ),
                directMessages =
                    listOf(
                        HomeDirectMessageRow(
                            threadId = ThreadId("dm-1"),
                            channelId = ChannelId("dm-1"),
                            kind = ConversationKind.DirectMessage,
                            name = "Bob",
                            lastMessageId = MessageId("dm-m-5"),
                            lastMessageSeq = 5L,
                            lastMessagePreview = "secret dm text",
                            lastMessageAt = "2026-12-05T09:05:00Z",
                            lastMessageSenderName = "Bob",
                        )
                    ),
                unreadTotal = unread,
                serverUnreadCounts = mapOf("server-1" to unread),
            )
        val api = GatedChannelsHomeApi(gateFromCall = Int.MAX_VALUE)
        val store =
            SharedHomeStore(
                authStore = InMemoryRaftAuthSessionStore(session),
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = InMemoryRaftAuthSessionStore(session),
                        api = api,
                        parseHome = { _, _ -> DataResult.Content(snapshot) },
                    ),
                scope = scope,
            )
        store.accept(SharedHomeIntent.Start)
        assertTrue(store.state.value.content is SharedHomeContentState.Content)
        return HomeHarness(
            scope = scope,
            store = store,
            owner =
                SyncCoreLocalWriteOwner(
                    environmentId = "https://api.raft.build",
                    serverId = "server-1",
                    principalId = "user-1",
                ),
            viewer = viewer,
        )
    }

    private class LocalWriteFakeCanonicalMessageV2Store : CanonicalMessageV2Store {
        private val facts = mutableMapOf<SyncScopeKey, MutableMap<String, CanonicalMessageV2SingleFact>>()
        private val cursors = mutableMapOf<SyncScopeKey, PersistedCursor>()
        private val hidden = mutableMapOf<SyncScopeKey, MutableSet<String>>()
        private var localRev = 0L

        fun seedScope(
            scope: SyncScopeKey,
            cursor: PersistedCursor,
            envelopes: List<CanonicalMessageEnvelopeV2>,
        ) {
            cursors[scope] = cursor
            val map = facts.getOrPut(scope) { mutableMapOf() }
            envelopes.forEach { env -> map[env.fact.id] = CanonicalMessageV2SingleFact(scope, env) }
        }

        override suspend fun applySnapshot(frame: CanonicalMessageV2SnapshotFrame): CanonicalMessageV2StoreWriteResult {
            cursors[frame.scope] = frame.cursor
            val map = facts.getOrPut(frame.scope) { mutableMapOf() }
            frame.envelopes.forEach { env -> map[env.fact.id] = CanonicalMessageV2SingleFact(frame.scope, env) }
            return CanonicalMessageV2StoreWriteResult(committedCursor = frame.cursor)
        }

        override suspend fun applyIncremental(frame: CanonicalMessageV2IncrementalFrame): CanonicalMessageV2StoreWriteResult =
            CanonicalMessageV2StoreWriteResult(committedCursor = frame.cursor)

        override suspend fun restore(scope: SyncScopeKey): RestoredCanonicalMessageV2Scope =
            RestoredCanonicalMessageV2Scope(
                envelopes = facts[scope]?.values?.map { it.envelope }.orEmpty(),
                cursor = cursors[scope],
            )

        override suspend fun clearScope(scope: SyncScopeKey): Set<SyncScopeKey> {
            facts.remove(scope)
            cursors.remove(scope)
            hidden.remove(scope)
            return setOf(scope)
        }

        override suspend fun clearPartition(partition: DurablePartitionKey) {
            facts.keys.removeAll { it.partition == partition }
            cursors.keys.removeAll { it.partition == partition }
            hidden.keys.removeAll { it.partition == partition }
        }

        override suspend fun baselinedScopeKinds(partition: DurablePartitionKey, scopeId: SyncScopeId): List<String> =
            cursors.keys.filter { it.partition == partition && it.scopeId == scopeId }.map { it.scopeKind }.sorted()

        override suspend fun readFactById(scope: SyncScopeKey, factId: String): CanonicalMessageV2SingleFact? =
            facts[scope]?.get(factId)

        override suspend fun maxLocalRev(partition: DurablePartitionKey): Long = localRev

        override suspend fun applyCoverage(
            scope: SyncScopeKey,
            envelopes: List<CanonicalMessageEnvelopeV2>,
            coverage: CanonicalMessageV2Coverage?,
            revAtRequest: Long,
            userDriven: Boolean,
            threadParent: CanonicalMessageV2ThreadParent?,
            insertOnly: Boolean,
            unknownFieldsByFactId: Map<String, Set<MessageAggregateField>>,
            runPartitionRetention: Boolean,
            excludedSeqs: Set<Long>,
        ): CanonicalMessageV2StoreWriteResult {
            localRev += 1L
            require(
                unknownFieldsByFactId.all { (id, fields) ->
                    fields.isNotEmpty() &&
                        CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES.containsAll(fields) &&
                        envelopes.any { it.fact.id == id }
                },
            ) { "unknown V2 aggregates outside the allowed set or the frame" }
            val map = facts.getOrPut(scope) { mutableMapOf() }
            envelopes.forEach { env ->
                val validationError = validateCanonicalMessageV2(env, scope.partition.serverId)
                require(validationError == null) { "invalid canonical envelope: $validationError" }
                val unknown = unknownFieldsByFactId[env.fact.id].orEmpty()
                if (!insertOnly || !map.containsKey(env.fact.id)) {
                    map[env.fact.id] = CanonicalMessageV2SingleFact(scope, env, unknown)
                }
            }
            return CanonicalMessageV2StoreWriteResult(committedCursor = cursors[scope])
        }

        override suspend fun recordHiddenForMeOverlay(scope: SyncScopeKey, messageId: String): Boolean =
            hidden.getOrPut(scope) { mutableSetOf() }.add(messageId)

        override suspend fun readHiddenForMeMessageIds(scope: SyncScopeKey): Set<String> =
            hidden[scope]?.toSet().orEmpty()
    }
}
