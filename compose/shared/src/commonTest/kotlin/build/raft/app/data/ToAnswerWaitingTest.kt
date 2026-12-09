package build.raft.app.data

import build.raft.app.ToAnswerWaitingTagForm
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.ToAnswerChangeKind
import build.raft.app.model.ToAnswerChanged
import build.raft.app.toAnswerWaitingConversationId
import build.raft.app.toAnswerWaitingTagForm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [ToAnswerWaitingIndex], [toAnswerWaitingIndex], [SharedToAnswerStore.ensureLoaded],
 * Russian/English plural tag forms, and Activity row conversation-id mapping (parity with web
 * `packages/web/tests/toAnswerWaiting.test.ts`, botiverse/slock #18642).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ToAnswerWaitingTest {
    private val designChannel = ToAnswerConversation(id = "chan-design", type = "channel", name = "design")
    private val designParent = ToAnswerConversationParent(id = "chan-design", type = "channel", name = "design")
    private val releaseParent = ToAnswerConversationParent(id = "chan-release", type = "channel", name = "release-plan")

    private fun card(
        messageId: String,
        conversation: ToAnswerConversation,
    ): ToAnswerItem =
        ToAnswerItem(
            messageId = messageId,
            kind = ToAnswerCardKind.Question,
            addressee = ToAnswerAddressee.You,
            conversation = conversation,
            requester = ToAnswerRequester(ToAnswerRequesterType.Agent, "agent-1", "Lagoon"),
            text = "Ship it?",
            moreQuestions = 0,
            createdAt = "2026-12-08T09:00:00.000Z",
            expiresAt = null,
        )

    private fun inChannel(id: String): ToAnswerItem = card(id, designChannel)

    private fun inThread(id: String): ToAnswerItem =
        card(
            id,
            ToAnswerConversation(
                id = "thread-1",
                type = "thread",
                name = "",
                parent = designParent,
                parentMessageId = "msg-root",
            ),
        )

    // As the server sends them (toAnswerList conversationsOf): a task's conversation carries no
    // parentMessageId; a local thread that names neither (an older server's Joint thread) is found
    // by its own id.
    private fun inTask(id: String): ToAnswerItem =
        card(
            id,
            ToAnswerConversation(
                id = "task-conv-7",
                type = "task",
                name = "task-7",
                parent = releaseParent,
                parentMessageId = null,
            ),
        )

    private fun inJointThread(id: String): ToAnswerItem =
        card(
            id,
            ToAnswerConversation(
                id = "joint-thread-local",
                type = "thread",
                name = "thread-abc",
                parent = null,
                parentMessageId = null,
            ),
        )

    private fun inHostThread(id: String): ToAnswerItem =
        card(
            id,
            ToAnswerConversation(
                id = "host-thread",
                type = "thread",
                name = "",
                parent = releaseParent,
                parentMessageId = "msg-host",
            ),
        )

    @Test
    fun countsEachCardInConversationUnderParentMessageAndInChannelWithThreadsAndTasks() {
        val index =
            toAnswerWaitingIndex(
                items = listOf(inChannel("c1"), inThread("t1"), inThread("t2"), inTask("k1"), inJointThread("j1")),
                ended = emptyMap(),
                serverId = "srv-1",
            )
        assertEquals(1, index.byConversation["chan-design"], "the channel's own card")
        assertEquals(2, index.byConversation["thread-1"])
        assertEquals(1, index.byConversation["task-conv-7"])
        assertEquals(2, index.byParentMessage["msg-root"], "the thread under its parent message")
        assertEquals(1, index.byParentMessage.size, "only the thread that names its parent message")
        assertEquals(1, index.byConversation["joint-thread-local"], "a Joint channel's local thread, by its own id")
        assertEquals(3, index.byChannel["chan-design"], "the sidebar's channel: its own card and its thread's")
        assertEquals(1, index.byChannel["chan-release"], "a task's card marks its channel")
        assertFalse("chan-design" in index.byParentMessage, "a card in the channel itself hangs off no message")
    }

    @Test
    fun countsJointConversationUnderLocalAndCanonicalIdsAndParentChannel() {
        val jointTask =
            card(
                "jt",
                ToAnswerConversation(
                    id = "task-local",
                    type = "task",
                    name = "task-7",
                    parent = designParent,
                    canonicalId = "task-canonical",
                ),
            )
        val jointThread =
            card(
                "jh",
                ToAnswerConversation(
                    id = "thread-local",
                    type = "thread",
                    name = "thread-abc",
                    parent = designParent,
                    parentMessageId = "msg-joint-root",
                    canonicalId = "thread-canonical",
                ),
            )
        val redundantCanonical =
            card(
                "jr",
                ToAnswerConversation(
                    id = "same-conv",
                    type = "channel",
                    name = "same",
                    canonicalId = "same-conv",
                ),
            )
        val index =
            toAnswerWaitingIndex(
                items = listOf(jointTask, jointThread, redundantCanonical),
                ended = emptyMap(),
                serverId = "srv-1",
            )
        assertEquals(1, index.byConversation["task-local"], "Activity's row, by the local face")
        assertEquals(1, index.byConversation["task-canonical"], "the task card, by the canonical conversation it carries")
        assertEquals(1, index.byConversation["thread-local"])
        assertEquals(1, index.byConversation["thread-canonical"])
        assertEquals(1, index.byParentMessage["msg-joint-root"])
        assertEquals(2, index.byChannel["chan-design"], "counted once each, in the local parent channel")
        assertEquals(1, index.byConversation["same-conv"], "canonicalId matching local id must not double-count")
        assertEquals(1, index.waitingInTask(messageId = "msg-host", conversationChannelId = "task-canonical"))
        assertEquals(1, index.waitingInThreadOf(parentMessageId = "msg-joint-root", threadChannelId = "thread-canonical"))

        val afterEnded =
            toAnswerWaitingIndex(
                items = listOf(jointTask, jointThread),
                ended = mapOf("jt" to ToAnswerEnded(state = "executed", byName = "Ann")),
                serverId = "srv-1",
            )
        assertEquals(0, afterEnded.waitingInConversation("task-local"))
        assertEquals(0, afterEnded.waitingInConversation("task-canonical"))
        assertEquals(1, afterEnded.waitingInChannel("chan-design"))
    }

    @Test
    fun endedRowsLeaveCountsImmediatelyWhileLingeringInList() {
        val partial =
            toAnswerWaitingIndex(
                items = listOf(inThread("t1"), inThread("t2")),
                ended = mapOf("t1" to ToAnswerEnded(state = "executed", byName = "Ann")),
                serverId = "srv-1",
            )
        assertEquals(1, partial.waitingInConversation("thread-1"))
        assertEquals(1, partial.waitingInChannel("chan-design"))

        val none =
            toAnswerWaitingIndex(
                items = listOf(inThread("t1")),
                ended = mapOf("t1" to ToAnswerEnded(state = "withdrawn")),
                serverId = "srv-1",
            )
        assertEquals(ToAnswerWaitingIndex.Empty, none)
        assertFalse("thread-1" in none.byConversation)
        assertFalse("chan-design" in none.byChannel)
    }

    @Test
    fun emptyListAndOtherServerStateCountNothing() {
        val empty = toAnswerWaitingIndex(emptyList(), emptyMap(), serverId = "srv-1")
        assertEquals(0, empty.byConversation.size + empty.byParentMessage.size + empty.byChannel.size)

        val loadedForServer1 =
            SharedToAnswerState(
                serverId = "srv-1",
                items = listOf(inChannel("c1")),
                count = 1,
                status = ToAnswerStatus.Loaded,
            )
        assertEquals(1, loadedForServer1.waitingIndexForServer("srv-1").waitingInChannel("chan-design"))
        assertEquals(0, loadedForServer1.waitingIndexForServer("srv-2").waitingInChannel("chan-design"))
        assertEquals(1, loadedForServer1.waitingIndexForServer("srv-1").waitingInChannelForServer("srv-1", "chan-design"))
        assertEquals(0, loadedForServer1.waitingIndexForServer("srv-1").waitingInChannelForServer("srv-2", "chan-design"))

        val idle = loadedForServer1.copy(status = ToAnswerStatus.Idle)
        assertEquals(0, idle.waitingIndexForServer("srv-1").waitingInChannel("chan-design"))
    }

    @Test
    fun threadLookupChecksThreadIdFirstThenRootMessageAndHidesWhenRootIsNull() {
        val index =
            toAnswerWaitingIndex(
                items = listOf(inThread("t1"), inThread("t2"), inJointThread("j1")),
                ended = emptyMap(),
                serverId = "srv-1",
            )
        assertEquals(2, index.waitingInThreadOf(parentMessageId = "msg-root", threadChannelId = null))
        assertEquals(2, index.waitingInThreadOf(parentMessageId = "msg-root", threadChannelId = "thread-1"))
        assertEquals(1, index.waitingInThreadOf(parentMessageId = "msg-joint-root", threadChannelId = "joint-thread-local"))
        assertEquals(0, index.waitingInThreadOf(parentMessageId = null, threadChannelId = "joint-thread-local"))
        assertEquals(0, index.waitingInThreadOf(parentMessageId = "msg-other", threadChannelId = "thread-other"))
    }

    @Test
    fun taskLookupUsesOwnConversationAndOnlyPreV2FallsBackToHostThread() {
        val index =
            toAnswerWaitingIndex(
                items = listOf(inTask("k1"), inHostThread("h1")),
                ended = emptyMap(),
                serverId = "srv-1",
            )
        val taskV2 =
            TaskSummary(
                id = TaskId("task-7"),
                title = "Ship",
                status = TaskStatus.Todo,
                taskNumber = 7,
                messageId = MessageId("msg-host"),
                hostMessageId = MessageId("msg-host"),
                channelId = ChannelId("chan-release"),
                conversationChannelId = ChannelId("task-conv-7"),
                conversationAnchored = true,
                updatedAtLabel = "2026-12-08T09:00:00Z",
            )
        assertEquals(1, index.waitingInTask(taskV2))

        // A v2 task with a conversation of its own never falls back to its host message's thread.
        val taskV2OtherConv = taskV2.copy(conversationChannelId = ChannelId("task-conv-other"))
        assertEquals(0, index.waitingInTask(taskV2OtherConv))

        // A pre-v2 task without conversationChannelId falls back to its host message's thread.
        val preV2Task =
            taskV2.copy(
                conversationChannelId = null,
                conversationAnchored = false,
            )
        assertEquals(1, index.waitingInTask(preV2Task))
    }

    @Test
    fun ensureLoadedDeduplicatesInFlightAndLoadedReadsAndRespectsFlagAndImmediateEndedRemoval() = runTest {
        var flagEnabled = false
        val gate = CompletableDeferred<DataResult<ToAnswerListResponse>>()
        val calls = mutableListOf<ServerId>()
        val api =
            object : RaftToAnswerApi {
                override suspend fun listToAnswer(serverId: ServerId): DataResult<ToAnswerListResponse> {
                    calls += serverId
                    return gate.await()
                }
            }
        val store =
            SharedToAnswerStore(
                api = api,
                scope = backgroundScope,
                isFlagEnabled = { flagEnabled },
            )

        // Flag off: ensureLoaded does nothing.
        assertNull(store.ensureLoaded("srv-1"))
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals(ToAnswerStatus.Idle, store.state.value.status)

        // Flag on: first ensureLoaded fetches; second while in flight does NOT duplicate.
        flagEnabled = true
        store.ensureLoaded("srv-1")
        runCurrent()
        assertEquals(listOf(ServerId("srv-1")), calls)
        assertEquals(ToAnswerStatus.Loading, store.state.value.status)

        assertNull(store.ensureLoaded("srv-1"))
        runCurrent()
        assertEquals(1, calls.size)

        // Complete load: waiting index reflects the card immediately.
        gate.complete(DataResult.Content(ToAnswerListResponse(items = listOf(inThread("q1")), count = 1)))
        runCurrent()
        assertEquals(ToAnswerStatus.Loaded, store.state.value.status)
        assertEquals(1, store.state.value.waitingIndexForServer("srv-1").waitingInChannel("chan-design"))

        // Second ensureLoaded after loaded is also a no-op.
        assertNull(store.ensureLoaded("srv-1"))
        runCurrent()
        assertEquals(1, calls.size)

        // `to-answer:changed` ended drops the waiting index count AT ONCE (before the 2s linger).
        store.onToAnswerChanged(
            serverId = "srv-1",
            event =
                ToAnswerChanged(
                    serverId = ServerId("srv-1"),
                    messageId = MessageId("q1"),
                    change = ToAnswerChangeKind.Ended,
                    state = "executed",
                    byName = "Me",
                ),
        )
        assertEquals(0, store.state.value.count)
        assertEquals(1, store.state.value.items.size, "row still lingering in list")
        assertEquals(0, store.state.value.waitingIndexForServer("srv-1").waitingInChannel("chan-design"))
        assertEquals(0, store.state.value.waitingIndexForServer("srv-1").waitingInThreadOf("msg-root", "thread-1"))

        advanceTimeBy(TO_ANSWER_ENDED_LINGER_MS + 1L)
        runCurrent()
        assertTrue(store.state.value.items.isEmpty())
    }

    @Test
    fun waitingTagPluralFormsHandleSingleAndRussianPlurals() {
        assertEquals(ToAnswerWaitingTagForm.Single, toAnswerWaitingTagForm(1, "en"))
        assertEquals(ToAnswerWaitingTagForm.OtherWithCount, toAnswerWaitingTagForm(2, "en"))
        assertEquals(ToAnswerWaitingTagForm.OtherWithCount, toAnswerWaitingTagForm(21, "en"))

        assertEquals(ToAnswerWaitingTagForm.Single, toAnswerWaitingTagForm(1, "zh-CN"))
        assertEquals(ToAnswerWaitingTagForm.OtherWithCount, toAnswerWaitingTagForm(2, "zh-CN"))

        assertEquals(ToAnswerWaitingTagForm.Single, toAnswerWaitingTagForm(1, "ru"))
        assertEquals(ToAnswerWaitingTagForm.OtherWithCount, toAnswerWaitingTagForm(2, "ru"))
        assertEquals(ToAnswerWaitingTagForm.OtherWithCount, toAnswerWaitingTagForm(3, "ru"))
        assertEquals(ToAnswerWaitingTagForm.OtherWithCount, toAnswerWaitingTagForm(5, "ru"))
        assertEquals(ToAnswerWaitingTagForm.OtherWithCount, toAnswerWaitingTagForm(11, "ru"))
        assertEquals(ToAnswerWaitingTagForm.OneWithCount, toAnswerWaitingTagForm(21, "ru"))
        assertEquals(ToAnswerWaitingTagForm.OtherWithCount, toAnswerWaitingTagForm(22, "ru"))
        assertEquals(ToAnswerWaitingTagForm.OneWithCount, toAnswerWaitingTagForm(101, "ru"))
        assertEquals(ToAnswerWaitingTagForm.OtherWithCount, toAnswerWaitingTagForm(111, "ru"))
    }

    @Test
    fun inboxItemWaitingConversationIdMatchesWebInboxRowRules() {
        val channelRow =
            InboxItem(
                key = "channel:ch-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-1"),
                channelName = "design",
            )
        val dmRow =
            InboxItem(
                key = "dm:dm-1",
                kind = InboxItemKind.DirectMessage,
                channelId = ChannelId("dm-1"),
                channelName = "Alice",
                channelKind = ConversationKind.DirectMessage,
            )
        val threadRow =
            InboxItem(
                key = "thread:th-1",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("ch-1"),
                channelName = "design",
                threadChannelId = ChannelId("th-1"),
            )
        val taskRow =
            InboxItem(
                key = "thread:task-conv-7",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("ch-release"),
                channelName = "release-plan",
                threadChannelId = ChannelId("task-conv-7"),
                taskConversation = InboxTaskConversation(taskId = TaskId("task-7"), taskTitle = "Ship"),
            )
        val mentionActionRow =
            InboxItem(
                key = "mention:m-1",
                kind = InboxItemKind.MentionAction,
                channelId = ChannelId("ch-1"),
                channelName = "design",
            )
        val objectRow =
            InboxItem(
                key = "object:artifact:a-1",
                kind = InboxItemKind.Object,
                channelId = ChannelId("ch-1"),
                channelName = "design",
            )

        assertEquals("ch-1", channelRow.toAnswerWaitingConversationId())
        assertEquals("dm-1", dmRow.toAnswerWaitingConversationId())
        assertEquals("th-1", threadRow.toAnswerWaitingConversationId())
        assertEquals("task-conv-7", taskRow.toAnswerWaitingConversationId())
        assertNull(mentionActionRow.toAnswerWaitingConversationId())
        assertNull(objectRow.toAnswerWaitingConversationId())
    }
}
