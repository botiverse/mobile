package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.network.sync.SyncCoreLocalMessageWrite
import build.raft.app.network.sync.SyncCoreLocalMessageWriteCoordinator
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sync Core local-write -> Activity real-time coordination (`dm:@artin:#188`):
 * - Optimistic sends project onto Activity at 0ms (preview, sender, top position, unread=0) and
 *   survive lagging warehouse `GET /api/channels/inbox` reads while in flight.
 * - HTTP 200 confirmed sends promote optimistic rows to canonical `id` + `seq` without double
 *   `replyCount`, hold high-water against lagging `/channels/inbox` reads, and dedupe cleanly
 *   against subsequent WebSocket `MessageNew` echoes.
 * - Cancelled/dismissed local sends roll back to the pre-optimistic baseline cleanly.
 * - Local edits, retractions, and delete-for-me mutations project across both channel/DM and
 *   reply-thread/task rows at 0ms.
 * - Owner partition `(environmentId, serverId, principalId)` strictly isolates cross-server and
 *   cross-account writes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncCoreLocalWriteActivityCoordinationTest {
    @Test
    fun channelOptimisticSendConfirmSurvivesLaggingInboxAndDedupesWsEcho() = runTest {
        val network =
            ScriptedInboxNetwork(
                this,
                listOf(
                    inbox(row(seq = 50, preview = "other channel", unread = 0, channelId = "random"), row(seq = 41, preview = "old hi", unread = 3, channelId = "general")),
                    // Lagging refresh while optimistic send is still in flight
                    inbox(row(seq = 50, preview = "other channel", unread = 0, channelId = "random"), row(seq = 41, preview = "old hi", unread = 3, channelId = "general")),
                    // Lagging refresh right after HTTP 200 confirmation
                    inbox(row(seq = 50, preview = "other channel", unread = 0, channelId = "random"), row(seq = 41, preview = "old hi", unread = 3, channelId = "general")),
                    // Server warehouse finally catches up to seq 42
                    inbox(row(seq = 42, preview = "hello from me (server)", unread = 0, channelId = "general"), row(seq = 50, preview = "other channel", unread = 0, channelId = "random")),
                )
            )
        val store = loadedStore(network, initialKeys = listOf("channel:random", "channel:general"))
        val owner = ownerOf(store)
        val coordinator = SyncCoreLocalMessageWriteCoordinator(onWrite = store::applyLocalMessageWrite)

        // 1. Optimistic send staged at 0ms: moves general to top, updates preview, clears own unread.
        coordinator.publish(
            SyncCoreLocalMessageWrite.OptimisticSendStaged(
                owner = owner,
                streamChannelId = ChannelId("general"),
                localMessageId = "local-1",
                randomId = "rand-1",
                body = "hello from me",
                timestampLabel = "2026-10-25T10:00:00Z",
                author = viewerProfile(owner.principalId),
            )
        )
        assertEquals(listOf("channel:general", "channel:random"), store.state.value.items.map(InboxItem::key))
        val stagedRow = store.state.value.items.first()
        assertEquals(MessageId("local-1"), stagedRow.lastMessageId)
        assertEquals("hello from me", stagedRow.lastMessagePreview)
        assertEquals(0, stagedRow.unreadCount)

        // 2. Lagging Refresh while send is in flight must NOT flash back to "old hi".
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        val heldOptimistic = store.state.value.items.first()
        assertEquals("channel:general", heldOptimistic.key)
        assertEquals("hello from me", heldOptimistic.lastMessagePreview)
        assertEquals(0, heldOptimistic.unreadCount)

        // 3. HTTP 200 confirmation promotes optimistic row -> canonical id + seq 42.
        val confirmedMsg =
            message(
                id = "m-42",
                channelId = "general",
                body = "hello from me",
                timestamp = "2026-10-25T10:00:01Z",
                seq = 42L,
            ).copy(author = viewerProfile(owner.principalId))
        coordinator.publish(
            SyncCoreLocalMessageWrite.SendConfirmed(
                owner = owner,
                streamChannelId = ChannelId("general"),
                localMessageId = "local-1",
                randomId = "rand-1",
                message = confirmedMsg,
            )
        )
        val confirmedRow = store.state.value.items.first()
        assertEquals(MessageId("m-42"), confirmedRow.lastMessageId)
        assertEquals("42", confirmedRow.latestActivitySeq)
        assertEquals("hello from me", confirmedRow.lastMessagePreview)

        // 4. Lagging Refresh right after confirmation must STILL keep canonical seq 42 on top.
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        val heldCanonical = store.state.value.items.first()
        assertEquals("channel:general", heldCanonical.key)
        assertEquals(MessageId("m-42"), heldCanonical.lastMessageId)
        assertEquals("42", heldCanonical.latestActivitySeq)

        // 5. WebSocket MessageNew echo dedupes cleanly.
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(confirmedMsg)))
        runCurrent()
        val afterEcho = store.state.value.items.first()
        assertEquals(MessageId("m-42"), afterEcho.lastMessageId)
        assertEquals("42", afterEcho.latestActivitySeq)

        // 6. Server catches up to seq 42: canonical server row wins.
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        val caughtUp = store.state.value.items.first()
        assertEquals("hello from me (server)", caughtUp.lastMessagePreview)
        assertEquals("42", caughtUp.latestActivitySeq)
    }

    @Test
    fun threadReplyOptimisticConfirmAndWsEchoNeverDoubleCountReplies() = runTest {
        val network =
            ScriptedInboxNetwork(
                this,
                listOf(
                    inbox(row(seq = 50, preview = "other", unread = 0, channelId = "random"), threadRow(threadChannelId = "thread-1", parent = "p-1", latest = "r-7", replyCount = 2)),
                    inbox(row(seq = 50, preview = "other", unread = 0, channelId = "random"), threadRow(threadChannelId = "thread-1", parent = "p-1", latest = "r-7", replyCount = 2)),
                )
            )
        val store = loadedStore(network, initialKeys = listOf("channel:random", "thread:thread-1"))
        val owner = ownerOf(store)
        val coordinator = SyncCoreLocalMessageWriteCoordinator(onWrite = store::applyLocalMessageWrite)

        // Optimistic reply increments replyCount 2 -> 3 and promotes row to top.
        coordinator.publish(
            SyncCoreLocalMessageWrite.OptimisticSendStaged(
                owner = owner,
                streamChannelId = ChannelId("thread-1"),
                localMessageId = "local-r-8",
                randomId = "rand-r-8",
                body = "my thread reply",
                timestampLabel = "2026-10-25T10:01:00Z",
                author = viewerProfile(owner.principalId),
                parentChannelId = ChannelId("general"),
                parentMessageId = MessageId("p-1"),
            )
        )
        val afterStage = store.state.value.items.first()
        assertEquals("thread:thread-1", afterStage.key)
        assertEquals(3, afterStage.replyCount)
        assertEquals("my thread reply", afterStage.latestActivityPreview)

        // Confirmed send promotes id + seq 8 WITHOUT incrementing replyCount again (still 3!).
        val confirmedReply =
            message(
                id = "r-8",
                channelId = "thread-1",
                body = "my thread reply",
                timestamp = "2026-10-25T10:01:01Z",
                seq = 8L,
            ).copy(author = viewerProfile(owner.principalId))
        coordinator.publish(
            SyncCoreLocalMessageWrite.SendConfirmed(
                owner = owner,
                streamChannelId = ChannelId("thread-1"),
                localMessageId = "local-r-8",
                randomId = "rand-r-8",
                message = confirmedReply,
            )
        )
        val afterConfirm = store.state.value.items.first()
        assertEquals(MessageId("r-8"), afterConfirm.latestActivityMessageId)
        assertEquals("8", afterConfirm.latestActivitySeq)
        assertEquals(3, afterConfirm.replyCount, "confirmed send must not double-count optimistic reply")

        // Subsequent WS MessageNew echo with same id r-8 also does NOT double-count (still 3!).
        store.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageNew(confirmedReply)))
        runCurrent()
        val afterEcho = store.state.value.items.first { it.key == "thread:thread-1" }
        assertEquals(3, afterEcho.replyCount, "WS echo must not double-count confirmed reply")
    }

    @Test
    fun cancelledOptimisticSendRollsBackBaselineCleanly() = runTest {
        val network =
            ScriptedInboxNetwork(
                this,
                listOf(inbox(row(seq = 41, preview = "original", unread = 2, channelId = "general")))
            )
        val store = loadedStore(network, initialKeys = listOf("channel:general"))
        val owner = ownerOf(store)

        store.applyLocalMessageWrite(
            SyncCoreLocalMessageWrite.OptimisticSendStaged(
                owner = owner,
                streamChannelId = ChannelId("general"),
                localMessageId = "local-cancel",
                randomId = "rand-cancel",
                body = "will cancel",
                timestampLabel = "2026-10-25T10:02:00Z",
                author = viewerProfile(owner.principalId),
            )
        )
        assertEquals("will cancel", store.state.value.items.single().lastMessagePreview)
        assertTrue("channel:general" in store.realtimeHighWaterKeysForTest())

        store.applyLocalMessageWrite(
            SyncCoreLocalMessageWrite.OptimisticSendReverted(
                owner = owner,
                streamChannelId = ChannelId("general"),
                localMessageId = "local-cancel",
                randomId = "rand-cancel",
            )
        )
        val restored = store.state.value.items.single()
        assertEquals("original", restored.lastMessagePreview)
        assertEquals(MessageId("m-41"), restored.lastMessageId)
        assertEquals(2, restored.unreadCount)
        assertFalse("channel:general" in store.realtimeHighWaterKeysForTest())
    }

    @Test
    fun optimisticSendSurvivesLaggingRefreshWithRowPositionEnabled() = runTest {
        // #raft-architecture:#81 Gap D: with inbox_row_position_v1 on, a lagging list_refresh while
        // OptimisticSendStaged is in flight must keep the optimistic preview and unread=0 instead of
        // clearing realtimeHighWater and reverting unread back to > 0.
        val network =
            ScriptedInboxNetwork(
                this,
                listOf(
                    inbox(row(seq = 41, preview = "old hi", unread = 3, channelId = "general")),
                    inbox(row(seq = 41, preview = "old hi", unread = 3, channelId = "general")),
                    inbox(row(seq = 42, preview = "hello from me (server)", unread = 0, channelId = "general")),
                )
            )
        val store = loadedStore(network, initialKeys = listOf("channel:general"), rowPosition = true)
        val owner = ownerOf(store)

        store.applyLocalMessageWrite(
            SyncCoreLocalMessageWrite.OptimisticSendStaged(
                owner = owner,
                streamChannelId = ChannelId("general"),
                localMessageId = "local-pos-1",
                randomId = "rand-pos-1",
                body = "hello from me",
                timestampLabel = "2026-10-25T10:00:00Z",
                author = viewerProfile(owner.principalId),
            )
        )
        assertEquals(0, store.state.value.items.single().unreadCount)

        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        val afterLaggingRefresh = store.state.value.items.single()
        assertEquals(0, afterLaggingRefresh.unreadCount, "lagging list_refresh must not revert optimistic unread=0")
        assertEquals("hello from me", afterLaggingRefresh.lastMessagePreview)
        assertEquals(MessageId("local-pos-1"), afterLaggingRefresh.lastMessageId)

        // Newer canonical answer (seq 42 > baseline 41) supersedes the optimistic send cleanly.
        store.dispatch(SharedActivityIntent.PullRefresh)
        runCurrent()
        val afterCaughtUp = store.state.value.items.single()
        assertEquals("hello from me (server)", afterCaughtUp.lastMessagePreview)
        assertEquals("42", afterCaughtUp.latestActivitySeq)
        assertEquals(0, afterCaughtUp.unreadCount)
    }

    @Test
    fun localEditRetractAndDeleteForMeUpdateBothChannelAndThreadRowsAndIsolateOwners() = runTest {
        val network =
            ScriptedInboxNetwork(
                this,
                listOf(
                    inbox(
                        row(seq = 41, preview = "initial chan", unread = 0, channelId = "general"),
                        threadRow(threadChannelId = "thread-1", parent = "p-1", latest = "r-7", replyCount = 2),
                    ),
                    inbox(
                        row(seq = 41, preview = "initial chan", unread = 0, channelId = "general"),
                        threadRow(threadChannelId = "thread-1", parent = "p-1", latest = "r-7", replyCount = 2),
                    ),
                )
            )
        val store = loadedStore(network, initialKeys = listOf("channel:general", "thread:thread-1"))
        val owner = ownerOf(store)
        val foreignServerOwner = owner.copy(serverId = "other-server")
        val foreignUserOwner = owner.copy(principalId = "other-user")

        // Cross-server / cross-account writes are strictly dropped.
        store.applyLocalMessageWrite(
            SyncCoreLocalMessageWrite.MessageEdited(
                owner = foreignServerOwner,
                streamChannelId = ChannelId("general"),
                messageId = MessageId("m-41"),
                body = "leaked server edit",
            )
        )
        store.applyLocalMessageWrite(
            SyncCoreLocalMessageWrite.MessageEdited(
                owner = foreignUserOwner,
                streamChannelId = ChannelId("general"),
                messageId = MessageId("m-41"),
                body = "leaked user edit",
            )
        )
        assertEquals("initial chan", store.state.value.items.first { it.key == "channel:general" }.lastMessagePreview)

        // Same-owner edit updates both channel row AND thread latest reply + parent preview at 0ms.
        store.applyLocalMessageWrite(
            SyncCoreLocalMessageWrite.MessageEdited(
                owner = owner,
                streamChannelId = ChannelId("general"),
                messageId = MessageId("m-41"),
                body = "edited chan",
            )
        )
        store.applyLocalMessageWrite(
            SyncCoreLocalMessageWrite.MessageEdited(
                owner = owner,
                streamChannelId = ChannelId("thread-1"),
                messageId = MessageId("r-7"),
                body = "edited reply",
            )
        )
        assertEquals("edited chan", store.state.value.items.first { it.key == "channel:general" }.lastMessagePreview)
        assertEquals("edited reply", store.state.value.items.first { it.key == "thread:thread-1" }.latestActivityPreview)

        // Local retract marks latestRetracted on thread row immediately.
        store.applyLocalMessageWrite(
            SyncCoreLocalMessageWrite.MessageRetracted(
                owner = owner,
                streamChannelId = ChannelId("thread-1"),
                messageId = MessageId("r-7"),
                tombstoneBody = "",
            )
        )
        assertTrue(store.state.value.items.first { it.key == "thread:thread-1" }.latestRetracted)

        // Delete-for-me clears preview & sender on channel row immediately.
        store.applyLocalMessageWrite(
            SyncCoreLocalMessageWrite.MessageHiddenForMe(
                owner = owner,
                streamChannelId = ChannelId("general"),
                messageId = MessageId("m-41"),
            )
        )
        val hiddenChan = store.state.value.items.first { it.key == "channel:general" }
        assertTrue(hiddenChan.latestHiddenForMe)
        assertEquals("", hiddenChan.lastMessagePreview)
        assertNull(hiddenChan.lastMessageSenderName)
    }

    private fun ownerOf(store: SharedActivityStore): SyncCoreLocalWriteOwner =
        SyncCoreLocalWriteOwner(
            environmentId = "https://api.example.test",
            serverId = store.state.value.ownerServerId!!,
            principalId = store.state.value.ownerUserId!!,
        )

    private fun viewerProfile(userId: String): MemberProfile =
        MemberProfile(
            id = MemberId(userId),
            displayName = "Artin",
            handle = "artin",
            kind = MemberKind.Human,
        )

    private fun TestScope.loadedStore(
        network: ScriptedInboxNetwork,
        initialKeys: List<String>,
        rowPosition: Boolean = false,
    ): SharedActivityStore {
        val session = InMemoryRaftAuthSessionStore(sampleSession())
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = RealInboxRepository(session, network, parseDispatcher = UnconfinedTestDispatcher(testScheduler)),
                authStore = session,
                realtimeBackgroundRefreshIntervalMillis = ActivityRealtimeBackgroundRefreshIntervalMillis,
                inboxInPlaceEnabled = { rowPosition },
                inboxRowPositionEnabled = { rowPosition },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        check(store.state.value.items.map(InboxItem::key) == initialKeys) {
            "initial load did not settle, state=${store.state.value}"
        }
        advanceTimeBy(10_000)
        runCurrent()
        return store
    }

    private fun row(
        seq: Long,
        preview: String,
        unread: Int,
        channelId: String = "general",
        kind: String = "channel",
    ): Pair<String, Int> =
        """
        {"kind":"$kind","channelId":"$channelId","channelName":"$channelId","channelType":"$kind",
         "lastMessageId":"m-$seq","latestActivitySeq":"$seq","doneFrontierSeq":"$seq",
         "firstUnreadMessageId":"first-$channelId","firstMentionMessageId":null,
         "lastMessageAt":"2026-10-25T09:50:00Z","lastMessagePreview":"$preview",
         "lastMessageSenderType":"user","lastMessageSenderId":"u-9","lastMessageSenderName":"Server",
         "unreadCount":$unread,"hasMention":false}
        """.trimIndent() to unread

    private fun threadRow(
        threadChannelId: String,
        parent: String,
        latest: String,
        replyCount: Int = 1,
    ): Pair<String, Int> =
        """
        {"kind":"thread","threadChannelId":"$threadChannelId","parentMessageId":"$parent","parentChannelId":"general",
         "parentChannelName":"general","parentChannelType":"channel","parentMessagePreview":"parent $parent",
         "latestActivityMessageId":"$latest","latestActivityPreview":"reply $latest",
         "latestActivitySeq":"7","doneFrontierSeq":"7","firstUnreadMessageId":null,"firstMentionMessageId":null,
         "lastActivityAt":"2026-10-25T09:50:00Z","replyCount":$replyCount,"unreadCount":0,"hasMention":false,
         "latestReplies":[{"messageId":"$latest","seq":7,"preview":"reply $latest","senderId":"u-9",
           "senderType":"user","senderName":"Server","createdAt":"2026-10-25T09:50:00Z"}]}
        """.trimIndent() to 0

    private fun inbox(vararg rows: Pair<String, Int>): HomeNetworkResponse =
        HomeNetworkResponse(
            200,
            """{"items":[${rows.joinToString(",") { it.first }}],"hasMore":false,""" +
                """"totalCount":${rows.size},"totalUnreadCount":${rows.sumOf { it.second }}}"""
        )
}
