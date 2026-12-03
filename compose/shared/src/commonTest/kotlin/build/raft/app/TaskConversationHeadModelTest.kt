package build.raft.app

import build.raft.app.data.DataResult
import build.raft.app.data.ScreenError
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationDetailsViewModel
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.TaskDetailLoad
import build.raft.app.data.TaskEarlierDiscussion
import build.raft.app.data.TaskHistoryEvent
import build.raft.app.data.TaskHistoryDetail
import build.raft.app.data.TaskSourceMessagePreview
import build.raft.app.data.parseSharedServerTasksPayload
import build.raft.app.data.parseTaskHistory
import build.raft.app.data.parseTaskSourceMessage
import build.raft.app.model.AvatarReference
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * Task v2 task head (web `TaskConversationDialog` + `TaskModalHead` + `TaskProperties`,
 * botiverse/slock@3f25e17ed): the task DTO's facts as the head shows them, the head's reads
 * (history per revision, source, earlier discussion), the navigation targets of Source / View in
 * Channel / Earlier discussion, and the task conversation's composer placeholder and search.
 */
class TaskConversationHeadModelTest {
    @Test
    fun headShowsTheTaskFactsAsWebDoes() {
        val task = task().copy(sourceMessageId = MessageId("source-1"))
        val members =
            listOf(
                MemberProfile(id = MemberId("user-1"), displayName = "Artin Display", handle = "artin", kind = MemberKind.Human),
                MemberProfile(id = MemberId("agent-1"), displayName = "Lagoon", handle = "lagoon", kind = MemberKind.Agent),
            )
        val history = parseTaskHistory(
            """{"events":[{"id":"e1","eventType":"assignee_changed","actorType":"user","actorName":"artin",
               "createdAt":"2026-10-27T09:01:00.000Z","payload":{"assigneeType":"agent","assigneeId":"agent-1"}}]}"""
        )!!
        val details =
            TaskConversationDetailsState(
                taskId = task.id,
                history = TaskDetailLoad.Loaded(history),
                sourceMessageId = MessageId("source-1"),
                source = TaskDetailLoad.Loaded(TaskSourceMessagePreview(MessageId("source-1"), members[0], "first line", null)),
            )
        val model =
            task.taskConversationHeadModel(TaskConversationHeaderState(ChannelId("conv-1")), details, false, members, null, serverId = "server-1")
        assertEquals("Ship the bar", model.title)
        // Source and Created by name who they are, so their faces resolve from the server's directory
        // (RaftMemberAvatar) rather than from the sparse task / message payload.
        assertEquals("user-1", model.source?.authorId)
        assertEquals(TaskHeadPerson(MemberKind.Human, "user-1"), model.creator)
        assertEquals("server-1", model.avatarServerId)
        assertEquals("Wire the bar", model.description)
        // Created by: the channel member's display name (web `displayNameFor`), not the DTO handle.
        assertEquals("Artin Display", model.createdBy)
        // Web `formatMediumDateTime24`: the date and the 24-hour time in the reader's zone (UTC here).
        assertEquals(TaskHeadDateTime(2026, 10, 27, 9, 0), model.createdAt)
        assertEquals(TaskHeadDateTime(2026, 10, 27, 18, 30), taskHeadDateTime("2026-10-27T09:00:00.000Z", build.raft.app.model.RaftTimeContext(localOffsetMinutes = 570)))
        assertEquals(TaskHeadDateTime(2024, 2, 29, 23, 59), taskHeadDateTime("2024-03-01T00:59:00Z", build.raft.app.model.RaftTimeContext(localOffsetMinutes = -60)))
        assertNull(taskHeadDateTime("not a time", null))
        assertEquals("Artin Display", model.source?.authorName)
        assertEquals("first line", model.source?.preview)
        // A v2 task has no host message: no Earlier discussion row.
        assertNull(model.earlierDiscussion)
        val rows = assertIs<TaskHeadHistory.Rows>(model.history).rows
        assertEquals("Lagoon", rows.single().assigneeName)
        assertEquals(TaskHistoryDetail.Assigned("agent", "agent-1"), rows.single().detail)
    }

    @Test
    fun historyIsReadOncePerTaskAndAgainForANewerRevisionOnly() = runTest {
        val historyCalls = mutableListOf<TaskId>()
        val sourceCalls = mutableListOf<MessageId>()
        val earlierCalls = mutableListOf<MessageId>()
        val vm = viewModel(this, historyCalls, sourceCalls, earlierCalls)
        val task = task().copy(sourceMessageId = MessageId("source-1"), hostMessageId = MessageId("host-1"))
        vm.onTask(task)
        advanceUntilIdle()
        vm.onTask(task)
        vm.onTask(task.copy(revision = 2))
        advanceUntilIdle()
        vm.onTask(task.copy(revision = 4))
        advanceUntilIdle()
        assertEquals(List(3) { TaskId("task-1") }, historyCalls)
        assertEquals(listOf(MessageId("source-1")), sourceCalls)
        assertEquals(listOf(MessageId("host-1")), earlierCalls)
        val state = vm.state.value
        assertEquals(4L, state.historyRevision)
        assertIs<TaskDetailLoad.Loaded<*>>(state.history)
        assertIs<TaskDetailLoad.Loaded<*>>(state.source)
        assertEquals(2, state.earlierDiscussion.let { (it as TaskDetailLoad.Loaded).value.replyCount })
    }

    @Test
    fun aFailedRefreshKeepsTheRowsAndALateAnswerForAnotherTaskIsDropped() = runTest {
        var fail = false
        val gate = CompletableDeferred<Unit>()
        val vm =
            TaskConversationDetailsViewModel(
                loadHistory = { taskId ->
                    if (taskId == TaskId("task-old")) gate.await()
                    if (fail) DataResult.Error(ScreenError("x", true)) else DataResult.Content(listOf(event(taskId.value)))
                },
                loadSource = { _, id -> DataResult.Content(TaskSourceMessagePreview(id, null, "", null)) },
                loadEarlierDiscussion = { _, id -> DataResult.Content(TaskEarlierDiscussion(id, 0, null)) },
                scopeOverride = this,
            )
        vm.onTask(task().copy(id = TaskId("task-1")))
        advanceUntilIdle()
        fail = true
        vm.onTask(task().copy(id = TaskId("task-1"), revision = 9))
        advanceUntilIdle()
        assertEquals("task-1", (vm.state.value.history as TaskDetailLoad.Loaded).value.single().id)

        // The page moves to another task while the old task's read is still out: its answer is dropped.
        fail = false
        vm.onTask(task().copy(id = TaskId("task-old"), revision = 1))
        vm.onTask(task().copy(id = TaskId("task-2"), revision = 1))
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(TaskId("task-2"), vm.state.value.taskId)
        assertEquals("task-2", (vm.state.value.history as TaskDetailLoad.Loaded).value.single().id)
    }

    @Test
    fun sourceAndViewInChannelOpenTheTaskChannelAtItsMessage() {
        val dmTask = task().copy(channelId = ChannelId("dm-1"), channelType = "dm", sourceMessageId = MessageId("source-1"))
        val dm = dmTask.taskChannelOpenRequest("server-1", dmTask.taskViewInChannelAnchor())!!
        assertEquals(ConversationKind.DirectMessage, dm.conversationIdentity.kind)
        assertEquals(ChannelId("dm-1"), dm.conversationIdentity.channelId)
        assertEquals("source-1", dm.anchorMessageId)

        // A pre-v2 task without a source hangs under its host; a task with neither opens the channel.
        val hosted = task().copy(hostMessageId = MessageId("host-1"))
        assertEquals(MessageId("host-1"), hosted.taskViewInChannelAnchor())
        val bare = task()
        val channel = bare.taskChannelOpenRequest("server-1", bare.taskViewInChannelAnchor())!!
        assertEquals(ConversationKind.Channel, channel.conversationIdentity.kind)
        assertNull(channel.anchorMessageId)
        assertNull(bare.copy(channelId = null).taskChannelOpenRequest("server-1", null))
    }

    @Test
    fun earlierDiscussionOpensTheHostMessageThread() {
        val hosted = task().copy(hostMessageId = MessageId("host-1"))
        val request = hosted.taskEarlierDiscussionOpenRequest("server-1", ChannelId("th-1"))!!
        assertEquals(ConversationKind.Thread, request.conversationIdentity.kind)
        assertEquals("host-1", request.conversationIdentity.threadParentMessageId())
        assertNull(task().taskEarlierDiscussionOpenRequest("server-1", null))
    }

    private fun viewModel(
        scope: TestScope,
        historyCalls: MutableList<TaskId>,
        sourceCalls: MutableList<MessageId>,
        earlierCalls: MutableList<MessageId>,
    ) = TaskConversationDetailsViewModel(
        loadHistory = { taskId ->
            historyCalls += taskId
            DataResult.Content(listOf(event("e-${historyCalls.size}")))
        },
        loadSource = { _, id ->
            sourceCalls += id
            DataResult.Content(TaskSourceMessagePreview(id, null, "line", null))
        },
        loadEarlierDiscussion = { _, id ->
            earlierCalls += id
            DataResult.Content(TaskEarlierDiscussion(id, 2, null))
        },
        scopeOverride = scope,
    )

    private fun event(id: String) =
        TaskHistoryEvent(id, "created", "user", "artin", "2026-10-27T09:00:00.000Z", kotlinx.serialization.json.JsonObject(emptyMap()))

    @Test
    fun creatorFromAnotherWorkspaceWearsTheChannelMembersAvatar() {
        // artin 1.22.0 (#wg-deck:#158): a joint channel's task created by an agent of another
        // workspace showed the default robot; the reader's server directory does not know it, but
        // the channel's member row carries its avatar.
        val avatar = "https://cdn.raft.build/avatars/other-server/imprint.webp"
        val task = task().copy(creator = MemberProfile(id = MemberId("agent-9"), displayName = "Imprint", handle = "imprint", kind = MemberKind.Agent))
        val members =
            listOf(
                MemberProfile(
                    id = MemberId("agent-9"),
                    displayName = "Imprint",
                    handle = "imprint",
                    kind = MemberKind.Agent,
                    avatar = AvatarReference.Url(avatar),
                ),
            )
        val model =
            task.taskConversationHeadModel(TaskConversationHeaderState(ChannelId("conv-1")), TaskConversationDetailsState(), false, members, null, serverId = "server-1")
        assertEquals(TaskHeadPerson(MemberKind.Agent, "agent-9", avatar), model.creator)
    }

    @Test
    fun sourceRowShowsNotRecordedWhenSourceRecordedIsFalseAndOmitsWhenAbsent() {
        val unrecorded =
            parseSharedServerTasksPayload(
                """
                {"tasks":[{"id":"task-2","messageId":"task-2","hostMessageId":null,"sourceMessageId":null,"sourceRecorded":false,
                 "conversationReplyCount":0,"conversationChannelId":"conv-2","conversationAnchored":true,"channelId":"channel-1",
                 "channelName":"general","channelType":"channel","taskNumber":8,"title":"No source recorded","description":null,
                 "status":"in_progress","createdByType":"user","createdById":"user-1","createdByName":"Artin","claimedByType":null,
                 "claimedById":null,"claimedByName":null,"createdAt":"2026-10-27T09:00:00.000Z","updatedAt":"2026-10-27T09:30:00.000Z",
                 "revision":1,"isLegacy":false,"readOnlyReason":null}]}
                """.trimIndent()
            )?.tasks?.single() ?: error("task dropped")
        assertEquals(false, unrecorded.sourceRecorded)
        val unrecordedModel =
            unrecorded.taskConversationHeadModel(
                TaskConversationHeaderState(ChannelId("conv-2")),
                TaskConversationDetailsState(),
                false,
                emptyList(),
                null,
            )
        assertEquals(TaskHeadSource.NotRecorded, unrecordedModel.source)

        // Older server omitting sourceRecorded with null sourceMessageId omits the row.
        val legacyModel =
            task().taskConversationHeadModel(
                TaskConversationHeaderState(ChannelId("conv-1")),
                TaskConversationDetailsState(),
                false,
                emptyList(),
                null,
            )
        assertNull(legacyModel.source)
    }

    @Test
    fun assigneeCarriesViewerFlagAndChannelMemberAvatarForHeadAndChrome() {
        val avatar = "https://cdn.raft.build/avatars/other-server/imprint.webp"
        val humanAssignee = MemberProfile(id = MemberId("user-1"), displayName = "Artin", handle = "artin", kind = MemberKind.Human)
        val agentAssignee = MemberProfile(id = MemberId("agent-9"), displayName = "Imprint", handle = "imprint", kind = MemberKind.Agent)
        val members =
            listOf(
                MemberProfile(id = MemberId("user-1"), displayName = "Artin Display", handle = "artin", kind = MemberKind.Human),
                MemberProfile(id = MemberId("agent-9"), displayName = "Imprint Display", handle = "imprint", kind = MemberKind.Agent, avatar = AvatarReference.Url(avatar)),
            )

        val selfTask = task().copy(assignee = humanAssignee)
        val selfModel =
            selfTask.taskConversationHeadModel(
                TaskConversationHeaderState(ChannelId("conv-1")),
                TaskConversationDetailsState(),
                false,
                members,
                null,
                serverId = "server-1",
                viewerUserId = "user-1",
            )
        assertEquals(
            TaskHeadAssignee(
                kind = MemberKind.Human,
                id = "user-1",
                displayName = "Artin Display",
                avatarWireValue = null,
                isViewer = true,
                isJointChannel = false,
            ),
            selfModel.assignee,
        )
        val selfChrome =
            selfTask.taskConversationHeaderChrome(
                state = TaskConversationHeaderState(ChannelId("conv-1")),
                summarized = true,
                headFloatOpen = false,
                onToggleHeadFloat = {},
                onViewInChannel = {},
                onToggleFollow = {},
                serverId = "server-1",
                viewerUserId = "user-1",
            )
        assertEquals(true, selfChrome.assigneeIsViewer)

        val agentTask = task().copy(assignee = agentAssignee, channelType = "joint")
        val agentModel =
            agentTask.taskConversationHeadModel(
                TaskConversationHeaderState(ChannelId("conv-1")),
                TaskConversationDetailsState(),
                false,
                members,
                null,
                serverId = "server-1",
                viewerUserId = "agent-9",
            )
        assertEquals(
            TaskHeadAssignee(
                kind = MemberKind.Agent,
                id = "agent-9",
                displayName = "Imprint Display",
                avatarWireValue = avatar,
                isViewer = false,
                isJointChannel = true,
            ),
            agentModel.assignee,
        )
    }

    @Test
    fun hiddenForMeSourceMessageHidesAuthorPreviewAndTimeWhileKeepingClickableSource() {
        val parsed =
            parseTaskSourceMessage(
                """
                {"messages":[{"id":"source-1","seq":10,"channelId":"channel-1","content":"","createdAt":"2026-12-02T08:00:00.000Z","hiddenForMe":true}]}
                """.trimIndent(),
                channelId = ChannelId("channel-1"),
                messageId = MessageId("source-1"),
            ) ?: error("expected hiddenForMe source preview")
        assertEquals(true, parsed.hiddenForMe)
        assertNull(parsed.author)
        assertEquals("", parsed.firstLine)
        assertNull(parsed.createdAt)

        val task = task().copy(sourceMessageId = MessageId("source-1"))
        val details =
            TaskConversationDetailsState(
                taskId = task.id,
                sourceMessageId = MessageId("source-1"),
                source = TaskDetailLoad.Loaded(parsed),
            )
        val model =
            task.taskConversationHeadModel(TaskConversationHeaderState(ChannelId("conv-1")), details, false, emptyList(), null, serverId = "server-1")
        val source = model.source ?: error("source should still be present so user can jump to original message")
        assertEquals(true, source.hiddenForMe)
        assertNull(source.authorName)
        assertNull(source.authorId)
        assertNull(source.preview)
        assertNull(source.time)
    }

    private fun task(): TaskSummary =
        parseSharedServerTasksPayload(
            """
            {"tasks":[{"id":"task-1","messageId":"task-1","hostMessageId":null,"sourceMessageId":null,"conversationReplyCount":0,
             "conversationChannelId":"conv-1","conversationAnchored":true,"channelId":"channel-1","channelName":"general",
             "channelType":"channel","taskNumber":7,"title":"Ship the bar","description":"Wire the bar","status":"in_progress",
             "createdByType":"user","createdById":"user-1","createdByName":"Artin","claimedByType":null,"claimedById":null,
             "claimedByName":null,"createdAt":"2026-10-27T09:00:00.000Z","updatedAt":"2026-10-27T09:30:00.000Z","revision":1,
             "isLegacy":false,"readOnlyReason":null}]}
            """.trimIndent()
        )?.tasks?.single() ?: error("task dropped")
}
