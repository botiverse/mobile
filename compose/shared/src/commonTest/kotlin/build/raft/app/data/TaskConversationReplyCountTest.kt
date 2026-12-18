package build.raft.app.data

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.TaskId
import build.raft.app.model.TaskUpdated
import build.raft.app.taskCardReplyCount
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task v2 reply counts on task cards (web TaskChipList `ReplyCount`, taskStore
 * `bumpTaskConversationReplyCount`, socketBridge `applyTaskConversationReply`): the task DTO's
 * `conversationReplyCount`, moved by `message:new` frames of the task's conversation (their
 * `conversationContext` names the task; slock staging 0000139628e0 `services/messageService.ts`
 * `buildFrontendConversationContext`).
 */
class TaskConversationReplyCountTest {
    @Test
    fun cardShowsTheCountOnlyForATaskWithItsOwnConversation() {
        val task = parsedTask()
        // (conversation, count, shown)
        listOf(
            Triple("conv-1", 4, 4),
            Triple("conv-1", 0, null),
            Triple("conv-1", null, null),
            Triple(null, 4, null),
            Triple(null, null, null),
        ).forEach { (conversation, count, shown) ->
            val variant = task.copy(conversationChannelId = conversation?.let(::ChannelId), conversationReplyCount = count)
            assertEquals(shown, variant.taskCardReplyCount(), "conversation=$conversation count=$count")
        }

        // detail=summary board rows omit conversationChannelId (!conversationDetailsLoaded) for Task v2 rows:
        // align with web `hasOwnConversation` so `💬 N` still renders on summary rows, while legacy tasks stay hidden.
        val summaryV2 = task.copy(conversationChannelId = null, conversationDetailsLoaded = false, isLegacy = false, conversationReplyCount = 35)
        assertEquals(35, summaryV2.taskCardReplyCount())
        val summaryLegacy = summaryV2.copy(isLegacy = true)
        assertNull(summaryLegacy.taskCardReplyCount())

        // needsConversationReplyCount: only when count is omitted (`null`) AND the task can display one.
        assertTrue(task.copy(conversationChannelId = ChannelId("conv-1"), conversationReplyCount = null).needsConversationReplyCount())
        assertFalse(task.copy(conversationChannelId = ChannelId("conv-1"), conversationReplyCount = 0).needsConversationReplyCount())
        assertFalse(task.copy(conversationChannelId = ChannelId("conv-1"), conversationReplyCount = 4).needsConversationReplyCount())
        assertFalse(task.copy(conversationChannelId = null, conversationDetailsLoaded = true, conversationReplyCount = null).needsConversationReplyCount())
        assertTrue(summaryV2.copy(conversationReplyCount = null).needsConversationReplyCount())
        assertFalse(summaryLegacy.copy(conversationReplyCount = null).needsConversationReplyCount())
    }

    @Test
    fun omittedConversationReplyCountParsesAsNullWhileExplicitZeroRemainsZero() {
        val omitted = parsedTask(replyCountJson = null)
        val explicitZero = parsedTask(replyCountJson = "0")
        val explicitFour = parsedTask(replyCountJson = "4")
        assertNull(omitted.conversationReplyCount)
        assertEquals(0, explicitZero.conversationReplyCount)
        assertEquals(4, explicitFour.conversationReplyCount)

        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.TaskUpdated,
                """
                {"task":{"id":"task-1","messageId":"task-1","hostMessageId":null,"sourceMessageId":null,
                 "conversationChannelId":"conv-1","conversationAnchored":true,"channelId":"channel-1","channelName":"general",
                 "channelType":"channel","taskNumber":7,"title":"Ship the bar","description":null,"status":"in_progress",
                 "createdByType":"user","createdById":"user-1","createdByName":"Artin","createdByHandle":"artin",
                 "createdByMembershipStatus":"active","createdAt":"2026-10-27T09:00:00.000Z",
                 "updatedAt":"2026-10-27T09:30:00.000Z","revision":4,"isLegacy":false}}
                """.trimIndent(),
            )
        assertNull(assertIs<TaskUpdated>(event).task.conversationReplyCount)
    }

    @Test
    fun channelReloadPreservesKnownReplyCountWhileExplicitZeroOverridesAndStaleRevisionIgnored() = runTest {
        val store = SharedTasksDataStore()
        val scope = SharedTasksScope.Channel(ChannelId("channel-1"))
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(parsedTask(replyCountJson = "4", revision = 3)), summaryCounts = emptyMap()))
        }
        fun count() = store.projection("server-1", scope).tasks.single().conversationReplyCount
        assertEquals(4, count())

        // Channel list reload (same revision & newer revision) omits conversationReplyCount -> keeps 4.
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(parsedTask(replyCountJson = null, revision = 3)), summaryCounts = emptyMap()))
        }
        assertEquals(4, count())
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(parsedTask(replyCountJson = null, revision = 4)), summaryCounts = emptyMap()))
        }
        assertEquals(4, count())

        // Explicit 0 from a single-task/server read overrides 4.
        store.upsertTaskForCurrentOwner("server-1", parsedTask(replyCountJson = "0", revision = 4))
        assertEquals(0, count())

        // Subsequent omitted channel reload keeps explicit 0 (does not regress to null).
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(parsedTask(replyCountJson = null, revision = 5)), summaryCounts = emptyMap()))
        }
        assertEquals(0, count())

        // Stale lower-revision frame carrying an old non-zero count cannot overwrite 0.
        store.upsertTaskForCurrentOwner("server-1", parsedTask(replyCountJson = "2", revision = 2))
        assertEquals(0, count())
    }

    @Test
    fun liveReplyLeavesUnknownCountUnknownWhileStillCountingFollowedUnread() = runTest {
        val store = SharedTasksDataStore()
        val scope = SharedTasksScope.Channel(ChannelId("channel-1"))
        val followedUnknown =
            parsedTask(replyCountJson = null, revision = 3)
                .copy(conversationFollowed = true, conversationUnreadCount = 0, conversationUnreadReported = true)
        val unfollowedUnknown =
            parsedTask(id = "task-2", replyCountJson = null, revision = 3)
                .copy(conversationFollowed = false)
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(followedUnknown, unfollowedUnknown), summaryCounts = emptyMap()))
        }
        fun task(id: String) = store.projection("server-1", scope).tasks.first { it.id == TaskId(id) }

        // Followed task with unknown count: unread increments, count stays null (never fabricated as 1).
        assertTrue(store.bumpTaskConversationReplyCount("server-1", TaskId("task-1"), MessageId("reply-1"), incrementUnread = true))
        assertNull(task("task-1").conversationReplyCount)
        assertEquals(1, task("task-1").conversationUnreadCount)
        // Same message id is deduped.
        assertFalse(store.bumpTaskConversationReplyCount("server-1", TaskId("task-1"), MessageId("reply-1"), incrementUnread = true))
        assertEquals(1, task("task-1").conversationUnreadCount)

        // Unfollowed task with unknown count: no-op, stays null.
        assertFalse(store.bumpTaskConversationReplyCount("server-1", TaskId("task-2"), MessageId("reply-2"), incrementUnread = true))
        assertNull(task("task-2").conversationReplyCount)

        // Once `/reply-counts` backfills task-1 to 3, subsequent live replies bump from 3 -> 4.
        assertTrue(store.applyTaskConversationReplyCounts("server-1", mapOf(TaskId("task-1") to 3)))
        assertEquals(3, task("task-1").conversationReplyCount)
        assertTrue(store.bumpTaskConversationReplyCount("server-1", TaskId("task-1"), MessageId("reply-3"), incrementUnread = false))
        assertEquals(4, task("task-1").conversationReplyCount)
    }

    @Test
    fun queryStoreHelperPreservesKnownCountAndAcceptsExplicitZero() {
        val knownFour = parsedTask(replyCountJson = "4")
        val knownZero = parsedTask(replyCountJson = "0")
        val omitted = parsedTask(replyCountJson = null)

        assertEquals(4, omitted.withKnownConversationReplyCount(knownFour).conversationReplyCount)
        assertEquals(0, omitted.withKnownConversationReplyCount(knownZero).conversationReplyCount)
        assertEquals(0, knownZero.withKnownConversationReplyCount(knownFour).conversationReplyCount)
        assertNull(omitted.withKnownConversationReplyCount(omitted).conversationReplyCount)
    }

    @Test
    fun taskConversationMessageFrameNamesItsTask() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageNew,
                """
                {"id":"reply-5","seq":9,"channelId":"conv-1","senderType":"agent","senderId":"agent-1","senderName":"lagoon",
                 "messageType":"chat","content":"done","createdAt":"2026-10-27T10:00:00.000Z",
                 "conversationContext":{"channelType":"task","taskId":"task-1","parentChannelId":"channel-1","parentChannelType":"channel"}}
                """.trimIndent(),
            )
        val context = assertIs<MessageNew>(event).message.conversationContext
        assertEquals(ConversationKind.Task, context?.channelKind)
        assertEquals(TaskId("task-1"), context?.taskId)
        assertEquals(ChannelId("channel-1"), context?.parentChannelId)
    }

    @Test
    fun aReplyBumpsTheLoadedTaskOnceAcrossItsChannelProjection() = runTest {
        val store = SharedTasksDataStore()
        val scope = SharedTasksScope.Channel(ChannelId("channel-1"))
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(parsedTask()), summaryCounts = emptyMap()))
        }
        fun count() = store.projection("server-1", scope).tasks.single().conversationReplyCount

        assertEquals(4, count())
        assertTrue(store.bumpTaskConversationReplyCount("server-1", TaskId("task-1"), MessageId("reply-5")))
        assertEquals(5, count())
        // The same frame from the reader's own room counts once.
        assertFalse(store.bumpTaskConversationReplyCount("server-1", TaskId("task-1"), MessageId("reply-5")))
        assertTrue(store.bumpTaskConversationReplyCount("server-1", TaskId("task-1"), MessageId("reply-6")))
        assertEquals(6, count())
        // A task not loaded here is not invented.
        assertFalse(store.bumpTaskConversationReplyCount("server-1", TaskId("task-9"), MessageId("reply-7")))
        assertNull(store.projection("server-1", scope).tasks.firstOrNull { it.id == TaskId("task-9") })
    }

    private fun parsedTask(
        id: String = "task-1",
        replyCountJson: String? = "4",
        revision: Long = 3,
    ): build.raft.app.model.TaskSummary {
        val replyCountField = replyCountJson?.let { "\"conversationReplyCount\":$it," }.orEmpty()
        return parseSharedServerTasksPayload(
            """
            {"tasks":[{"id":"$id","messageId":"$id","hostMessageId":null,"sourceMessageId":null,$replyCountField
             "conversationChannelId":"conv-1","conversationAnchored":true,"channelId":"channel-1","channelName":"general",
             "channelType":"channel","taskNumber":7,"title":"Ship the bar","description":null,"status":"in_progress",
             "createdByType":"user","createdById":"user-1","createdByName":"Artin","createdByHandle":"artin",
             "createdByMembershipStatus":"active","claimedByType":null,"claimedById":null,"claimedByName":null,
             "claimedAt":null,"completedAt":null,"requiresResourceReceipt":false,"resourceReceipt":null,
             "resourceReceiptRecordedAt":null,"resourceTeardownOwnerAgentId":null,"resourceExpiryFollowupId":null,
             "createdAt":"2026-10-27T09:00:00.000Z","updatedAt":"2026-10-27T09:30:00.000Z","revision":$revision,"isLegacy":false}]}
            """.trimIndent()
        )?.tasks?.single() ?: error("task dropped")
    }
}
