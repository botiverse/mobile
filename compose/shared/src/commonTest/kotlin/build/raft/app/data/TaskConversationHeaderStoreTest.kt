package build.raft.app.data

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.taskConversationHeaderBarModel
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.TaskDeleted
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.TaskUpdated
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task v2 conversation bar (web `TaskConversationBar` / TaskProperties / `useTaskConversationFollow`):
 * status options and edit rights, the page's header state, follow writes and the `task:*` realtime
 * frames it reads. Fixtures follow botiverse/slock staging @ 0000139628e06ca3f10ed2cb6f44b61ba80d70a5
 * (status options and edit rights @ 2d1156a89: every status for everyone, no role gate):
 * `packages/web/src/components/task/taskStatusUi.ts` (`getTaskStatusOptions`, `canEditTaskStatus`),
 * `components/task/TaskProperties.tsx` (`canEditAssignee`), `routes/channels.ts` (`/threads/follow`
 * with `threadChannelId`), `routes/tasks.ts` (`conversationFollowed`), `services/taskRealtimeEvents.ts`.
 */
class TaskConversationHeaderStoreTest {
    @Test
    fun statusOptionsAreEveryStatusForEveryone() {
        // Web getTaskStatusOptions: TASK_STATUSES from any status (the server has no transition
        // table); closed -> todo reads "Reopen to Todo". In Review retired: TaskInReviewRetiredTest.
        // Backlog is task v2 only (web noBacklog): not on a pre-v2 task unless it is in it; Unknown never is.
        TaskStatus.entries.forEach { current ->
            val options = taskStatusOptions(current, v2Task = false)
            val expected = TaskStatus.known.filter { it != TaskStatus.Backlog || current == TaskStatus.Backlog }
            assertEquals(expected, options.map { it.status }, "current=$current")
            assertEquals(
                if (current == TaskStatus.Closed) listOf(TaskStatus.Todo) else emptyList(),
                options.filter { it.reopensToTodo }.map { it.status },
                "reopen current=$current",
            )
        }
    }

    @Test
    fun editRightsMatchTheWebGatesForReadOnlyAndDone() {
        // (status, readOnlyReason, can edit status, can edit assignee)
        data class Case(val status: TaskStatus, val readOnly: String?, val statusEditable: Boolean, val assigneeEditable: Boolean)
        listOf(
            Case(TaskStatus.InProgress, null, true, true),
            Case(TaskStatus.Done, null, true, false),
            Case(TaskStatus.Todo, "historical_joint", false, false),
        ).forEach { case ->
            val task = task(status = case.status).copy(readOnlyReason = case.readOnly)
            assertEquals(case.statusEditable, task.canEditStatus(), "status $case")
            assertEquals(case.assigneeEditable, task.canEditAssignee(), "assignee $case")
        }
    }

    @Test
    fun aReaderWhoMayNotWriteTheChannelGetsNoStatusOrAssigneeEdit() {
        // Web canWriteTasksInChannel (slock #15155): not joined, or archived -> the server refuses (403 / 409).
        val task = task(status = TaskStatus.InProgress)
        assertFalse(task.canEditStatus(canWriteChannel = false))
        assertFalse(task.canEditAssignee(canWriteChannel = false))
        val bar = task.taskConversationHeaderBarModel(TaskConversationHeaderState(ChannelId("conv-1")), statusUpdating = false, canWriteChannel = false)
        assertTrue(bar.statusOptions.isEmpty(), "no status menu")
        assertFalse(bar.statusEditable)
        assertFalse(bar.assigneeEditable, "no assignee picker")
        val writable = task.taskConversationHeaderBarModel(TaskConversationHeaderState(ChannelId("conv-1")), statusUpdating = false)
        assertTrue(writable.statusEditable && writable.assigneeEditable)
    }

    @Test
    fun headerStateResolvesTheTaskAndClosesOnlyForItsOwnDeletion() {
        val start = TaskConversationHeaderState(ChannelId("conv-1"))
        val ref = TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1"))
        val resolved = start.reduce(TaskConversationHeaderIntent.RefLoaded(DataResult.Content(ref)))
        assertEquals(TaskConversationRefStatus.Resolved, resolved.refStatus)
        assertEquals(ref, resolved.ref)

        // (result, status): a channel that is not a task conversation shows no bar; a failure may retry.
        assertEquals(
            TaskConversationRefStatus.NotTask,
            start.reduce(TaskConversationHeaderIntent.RefLoaded(DataResult.Empty(EmptyReason.NoMessages))).refStatus,
        )
        assertEquals(
            TaskConversationRefStatus.Failed,
            start.reduce(TaskConversationHeaderIntent.RefLoaded(DataResult.Error(ScreenError("x")))).refStatus,
        )
        // Another conversation's answer is not this page's task.
        assertEquals(
            TaskConversationRefStatus.NotTask,
            start.reduce(TaskConversationHeaderIntent.RefLoaded(DataResult.Content(ref.copy(conversationChannelId = ChannelId("conv-2"))))).refStatus,
        )

        assertFalse(resolved.reduce(TaskConversationHeaderIntent.TaskDeleted(TaskId("task-2"), ChannelId("conv-2"))).removed)
        assertTrue(resolved.reduce(TaskConversationHeaderIntent.TaskDeleted(TaskId("task-1"), null)).removed)
        // Before the task is known, the deleted conversation id still names this page.
        assertTrue(start.reduce(TaskConversationHeaderIntent.TaskDeleted(TaskId("task-9"), ChannelId("conv-1"))).removed)
    }

    @Test
    fun aTaskThatLeavesAStatusFilteredListIsNotDeleted() {
        // Tenny #3786: the channel list may show open tasks only; moving the task to Done or Closed
        // drops it from that list. The page keeps the last copy and is not "deleted".
        val ref = TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1"))
        val seen =
            TaskConversationHeaderState(ChannelId("conv-1"))
                .reduce(TaskConversationHeaderIntent.RefLoaded(DataResult.Content(ref)))
                .reduce(TaskConversationHeaderIntent.TaskSeen(task(TaskStatus.InProgress)))
        assertEquals(TaskStatus.InProgress, seen.barTask(listed = task(TaskStatus.InProgress))?.status)
        listOf(TaskStatus.Done, TaskStatus.Closed).forEach { status ->
            // `task:updated` (or the write's answer) carries the new status; the filtered list no longer has it.
            val moved = seen.reduce(TaskConversationHeaderIntent.TaskSeen(task(status)))
            assertFalse(moved.removed, "status=$status")
            assertEquals(status, moved.barTask(listed = null)?.status, "status=$status")
            // Even with no update seen, a list without the task is not a deletion.
            assertFalse(seen.removed)
            assertEquals(TaskStatus.InProgress, seen.barTask(listed = null)?.status)
        }
        // Another task's copy is not this page's; only `task:deleted` removes the bar.
        assertNull(
            TaskConversationHeaderState(ChannelId("conv-1"))
                .reduce(TaskConversationHeaderIntent.RefLoaded(DataResult.Content(ref.copy(taskId = TaskId("task-2")))))
                .reduce(TaskConversationHeaderIntent.TaskSeen(task(TaskStatus.Done)))
                .lastSeenTask,
        )
        val deleted = seen.reduce(TaskConversationHeaderIntent.TaskDeleted(TaskId("task-1"), null))
        assertTrue(deleted.removed)
        assertNull(deleted.barTask(listed = task(TaskStatus.InProgress)))
    }

    @Test
    fun followOverrideWinsOverTheTaskDtoOnlyAfterTheServerTookIt() {
        val state = TaskConversationHeaderState(ChannelId("conv-1"))
        assertEquals(true, state.followed(taskFollowed = true))
        assertNull(state.followed(taskFollowed = null))
        val pending = state.reduce(TaskConversationHeaderIntent.FollowStarted(follow = false))
        assertTrue(pending.followPending)
        val rejected = pending.reduce(TaskConversationHeaderIntent.FollowSettled(follow = false, accepted = false))
        assertFalse(rejected.followPending)
        assertEquals(true, rejected.followed(taskFollowed = true))
        val accepted = pending.reduce(TaskConversationHeaderIntent.FollowSettled(follow = false, accepted = true))
        assertEquals(false, accepted.followed(taskFollowed = true))
    }

    @Test
    fun viewModelFollowsAndUnfollowsByTheConversationIdAndReportsAFailure() = runTest {
        val calls = mutableListOf<String>()
        val traceId = "62ac7fa79a3785a6bee414a074f82634"
        var unfollowResult: DataResult<ThreadActionResult> =
            DataResult.Error(
                ScreenError(
                    code = "thread_unfollow_403",
                    serverMessage = "Archived task conversations cannot be unfollowed.",
                    serverCode = "channel_archived",
                    traceId = traceId,
                )
            )
        val viewModel =
            headerViewModel(
                follow = { id ->
                    calls += "follow:${id.value}"
                    DataResult.Content(ThreadActionResult(id, changed = true))
                },
                unfollow = { id ->
                    calls += "unfollow:${id.value}"
                    unfollowResult
                },
            )
        viewModel.start()
        advanceUntilIdle()
        assertEquals(TaskConversationRefStatus.Resolved, viewModel.state.value.refStatus)

        viewModel.toggleFollow(currentlyFollowed = false)
        advanceUntilIdle()
        assertEquals(true, viewModel.state.value.followed(taskFollowed = false))

        val failure = CompletableDeferred<TaskConversationHeaderEvent>()
        val collector = launch { failure.complete(viewModel.events.first()) }
        viewModel.toggleFollow(currentlyFollowed = true)
        advanceUntilIdle()
        assertEquals(listOf("follow:conv-1", "unfollow:conv-1"), calls)
        assertEquals(true, viewModel.state.value.followed(taskFollowed = false), "a failed unfollow keeps the follow")
        val event = assertIs<TaskConversationHeaderEvent.FollowFailed>(failure.await())
        assertEquals("thread_unfollow_403", event.code)
        assertEquals(traceId, event.traceId)
        assertEquals("Archived task conversations cannot be unfollowed.", event.serverMessage)
        assertEquals("channel_archived", event.serverCode)
        val error = event.toScreenError()
        assertEquals("thread_unfollow_403", error.code)
        assertEquals("Archived task conversations cannot be unfollowed.", error.serverMessage)
        assertEquals("channel_archived", error.serverCode)
        assertEquals(traceId, error.traceId)
        collector.cancel()

        unfollowResult = DataResult.Content(ThreadActionResult(ChannelId("conv-1"), changed = true))
        viewModel.onTaskDeleted(TaskId("task-1"), null)
        viewModel.toggleFollow(currentlyFollowed = true)
        advanceUntilIdle()
        assertEquals(2, calls.size, "no write once the task is gone")
    }

    @Test
    fun repositoryFollowsATaskConversationByItsChannelAndResolvesItsTask() = runTest {
        val network =
            FakeConversationNetworkClient(
                responses =
                    mapOf(
                        // routes/channels.ts `/threads/follow`, task arm: `{ ok: true, threadChannelId }`.
                        "POST channels/threads/follow" to """{"ok":true,"threadChannelId":"conv-1"}""",
                        "GET channels/conv-1" to
                            """{"id":"conv-1","serverId":"server-1","name":"task-task-1","description":null,"type":"task","guestVisible":false,"guestJoinable":false,"parentMessageId":null,"parentChannelId":"channel-1","taskId":"task-1","createdAt":"2026-10-27T09:00:00.000Z","archivedAt":null,"joined":false}""",
                        "GET channels/channel-1" to """{"id":"channel-1","name":"general","type":"channel","joined":true}""",
                    ),
            )
        val repository = RealConversationRepository(conversationRepositoryTestSessionStore(), network)

        val followed = assertIs<DataResult.Content<ThreadActionResult>>(repository.followTaskConversation(ChannelId("conv-1"))).data
        assertEquals(ChannelId("conv-1"), followed.threadChannelId)
        val body = Json.parseToJsonElement(network.bodies.single()).jsonObject
        assertEquals("conv-1", body["threadChannelId"]?.jsonPrimitive?.content)
        assertNull(body["parentMessageId"])

        assertEquals(
            TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1")),
            assertIs<DataResult.Content<TaskConversationChannelRef>>(repository.loadTaskConversationRef(ChannelId("conv-1"))).data,
        )
        assertIs<DataResult.Empty>(repository.loadTaskConversationRef(ChannelId("channel-1")))
    }

    @Test
    fun taskListCarriesTheReadersConversationFollowState() {
        // routes/tasks.ts `withConversationFollowed`: only v2 tasks carry it.
        val tasks =
            parseSharedServerTasksPayload(
                """{"tasks":[${taskDtoJson(conversationFollowed = "true")},${taskDtoJson(id = "task-2", conversationFollowed = null)}]}"""
            )?.tasks ?: error("tasks dropped")
        assertEquals(listOf(true, null), tasks.map { it.conversationFollowed })
    }

    @Test
    fun realtimeTaskFramesKeepTheV2ConversationFields() {
        val mapper = RealtimeEventMapper()
        // emitTaskUpdated: `{ channelId, task: projectTaskToChannel(enriched) }` (the full task DTO).
        val updated =
            assertIs<TaskUpdated>(
                mapper.map(RealtimeSocketEvents.TaskUpdated, """{"channelId":"channel-1","task":${taskDtoJson(conversationFollowed = null)}}""")
            ).task
        assertNull(updated.messageId, "a v2 task's messageId is its id, never a message")
        assertEquals(ChannelId("conv-1"), updated.conversationChannelId)
        assertTrue(updated.conversationAnchored)
        assertEquals(4, updated.conversationReplyCount)
        assertEquals("Wire the bar", updated.description)

        // emitTaskDeleted: `{ channelId, taskId, conversationChannelId? }`.
        val deleted =
            assertIs<TaskDeleted>(
                mapper.map(RealtimeSocketEvents.TaskDeleted, """{"channelId":"channel-1","taskId":"task-1","conversationChannelId":"conv-1"}""")
            )
        assertEquals(TaskId("task-1"), deleted.taskId)
        assertEquals(ChannelId("conv-1"), deleted.conversationChannelId)
        val olderServer = assertIs<TaskDeleted>(mapper.map(RealtimeSocketEvents.TaskDeleted, """{"channelId":"channel-1","taskId":"task-1"}"""))
        assertNull(olderServer.conversationChannelId)
    }

    private fun TestScope.headerViewModel(
        follow: suspend (ChannelId) -> DataResult<ThreadActionResult>,
        unfollow: suspend (ChannelId) -> DataResult<ThreadActionResult>,
    ): TaskConversationHeaderViewModel =
        TaskConversationHeaderViewModel(
            conversationChannelId = ChannelId("conv-1"),
            loadRef = { DataResult.Content(TaskConversationChannelRef(it, ChannelId("channel-1"), TaskId("task-1"))) },
            follow = follow,
            unfollow = unfollow,
            scopeOverride = this,
        )

    @Test
    fun theListsFollowStateSurvivesTaskFramesThatDoNotCarryIt() = runTest {
        // Server (botiverse/slock staging 57e717700): only `GET /tasks/channel/:id` adds the reader's
        // `conversationFollowed`; `task:created` / `task:updated` go to the whole audience without it.
        // (frames before the list, list copy, later frames) -> the bar's follow button.
        val store = SharedTasksDataStore()
        val scope = SharedTasksScope.Channel(ChannelId("channel-1"))
        fun parsed(json: String): TaskSummary =
            parseSharedServerTasksPayload("""{"tasks":[$json]}""")?.tasks?.single() ?: error("task dropped")
        val listed = parsed(taskDtoJson(conversationFollowed = "true"))
        // `task:created` first (same revision as the list), then the list, then `task:updated`s without the field.
        assertEquals(SharedTaskFactFoldOutcome.Accepted, store.upsertTaskForCurrentServer("server-1", parsed(taskDtoJson(conversationFollowed = null))))
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(listed), summaryCounts = emptyMap()))
        }
        fun projected() = store.projection("server-1", scope).tasks.single()
        assertEquals(true, projected().conversationFollowed, "the list's value wins over the earlier frame's absence")
        listOf(TaskStatus.Done to 4L, TaskStatus.Closed to 5L).forEach { (status, revision) ->
            val frame = parsed(taskDtoJson(conversationFollowed = null)).copy(status = status, revision = revision)
            assertEquals(SharedTaskFactFoldOutcome.Accepted, store.upsertTaskForCurrentServer("server-1", frame))
            assertEquals(status, projected().status)
            assertEquals(true, projected().conversationFollowed, "after task:updated to $status")
        }
        // The bar reads it: the button is there and says Unfollow (followed = true).
        val ref = TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1"))
        val header =
            TaskConversationHeaderState(ChannelId("conv-1"))
                .reduce(TaskConversationHeaderIntent.RefLoaded(DataResult.Content(ref)))
                .reduce(TaskConversationHeaderIntent.TaskSeen(projected()))
        val model = projected().taskConversationHeaderBarModel(header, statusUpdating = false)
        assertEquals(true, model.followed)
        // The page's last copy keeps it too when a frame without it comes in.
        val afterFrame = header.reduce(TaskConversationHeaderIntent.TaskSeen(parsed(taskDtoJson(conversationFollowed = null)).copy(revision = 6L)))
        assertEquals(true, afterFrame.barTask(listed = null)?.conversationFollowed)
        // A list that says "not followed" still overrides.
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(listed.copy(revision = 5L, status = TaskStatus.Closed, conversationFollowed = false)), summaryCounts = emptyMap()))
        }
        assertEquals(false, projected().conversationFollowed)
    }

    /**
     * `thread:followers-updated { threadChannelId }` (slock staging threadFollowerRealtimeService,
     * to `channel:<conversation>`): the reader followed elsewhere or was auto-followed. The page
     * re-reads `GET /tasks/channel/:id/number/:n` (Background) and the button flips.
     */
    @Test
    fun followersUpdatedForThisConversationRefetchesAndFlipsTheButton() = runTest {
        var serverFollowed = false
        val loads = mutableListOf<String>()
        val viewModel =
            followRefetchViewModel { serverId, channelId, number ->
                loads += "$serverId/${channelId.value}/$number"
                DataResult.Content(task(TaskStatus.InProgress).copy(conversationFollowed = serverFollowed))
            }
        fun followed() = viewModel.state.value.followed(viewModel.state.value.barTask(listed = null)?.conversationFollowed)
        assertEquals(false, followed())

        // Followed on another device (or auto-followed on assignment): the frame names this conversation.
        serverFollowed = true
        viewModel.onFollowersUpdated("server-1", ChannelId("conv-1"))
        advanceUntilIdle()
        assertEquals(listOf("server-1/channel-1/7"), loads)
        assertEquals(true, followed())
        // The bar model reads it even when the (stale) channel list copy says otherwise.
        val listed = task(TaskStatus.InProgress).copy(conversationFollowed = false)
        assertEquals(true, listed.taskConversationHeaderBarModel(viewModel.state.value, statusUpdating = false).followed)

        // And back: unfollowed elsewhere.
        serverFollowed = false
        viewModel.onFollowersUpdated("server-1", ChannelId("conv-1"))
        advanceUntilIdle()
        assertEquals(false, followed())
    }

    @Test
    fun aRefetchThatStartedBeforeThisPagesWriteDoesNotUndoIt() = runTest {
        val gate = CompletableDeferred<Unit>()
        val viewModel =
            followRefetchViewModel { _, _, _ ->
                gate.await()
                DataResult.Content(task(TaskStatus.InProgress).copy(conversationFollowed = false))
            }
        viewModel.onFollowersUpdated("server-1", ChannelId("conv-1"))
        advanceUntilIdle()
        viewModel.toggleFollow(currentlyFollowed = false)
        advanceUntilIdle()
        assertEquals(true, viewModel.state.value.followed(taskFollowed = false))
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(true, viewModel.state.value.followed(taskFollowed = false), "the stale answer is dropped")
    }

    private fun TestScope.followRefetchViewModel(
        loadTask: suspend (String, ChannelId, Int) -> DataResult<TaskSummary>,
    ): TaskConversationHeaderViewModel =
        TaskConversationHeaderViewModel(
            conversationChannelId = ChannelId("conv-1"),
            loadRef = { DataResult.Content(TaskConversationChannelRef(it, ChannelId("channel-1"), TaskId("task-1"))) },
            follow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
            unfollow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
            loadTask = loadTask,
            scopeOverride = this,
        ).also { viewModel ->
            viewModel.start()
            advanceUntilIdle()
            viewModel.onTaskSeen(task(TaskStatus.InProgress).copy(conversationFollowed = false))
        }

    @Test
    fun aSeededHeaderShowsItsTaskInTheFirstFrameWithoutALoad() = runTest {
        // #proj-mobile:#269: a reopened task conversation (ref cached, task in the channel's projection)
        // has its head from the first frame; start() loads nothing.
        var loads = 0
        val viewModel =
            TaskConversationHeaderViewModel(
                conversationChannelId = ChannelId("conv-1"),
                loadRef = {
                    loads++
                    DataResult.Content(TaskConversationChannelRef(it, ChannelId("channel-1"), TaskId("task-1")))
                },
                follow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                unfollow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                scopeOverride = this,
            )
        val ref = TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1"))
        val seededTask = task(TaskStatus.InProgress)
        build.raft.app.thread.seedTaskConversationHeader(viewModel, ref = null, serverId = "server-1", tasksDataStore = null)
        assertEquals(TaskConversationRefStatus.Loading, viewModel.state.value.refStatus, "nothing cached: nothing seeded")

        viewModel.seed(ref, seededTask)
        assertEquals(ref, viewModel.state.value.ref)
        assertEquals(TaskConversationRefStatus.Resolved, viewModel.state.value.refStatus)
        assertEquals(seededTask, viewModel.state.value.barTask(listed = null), "the head has its task at once")

        viewModel.start()
        advanceUntilIdle()
        assertEquals(0, loads, "a seeded ref is not loaded again")
        viewModel.seed(TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-2"), TaskId("task-2")), null)
        assertEquals(ref, viewModel.state.value.ref, "a later seed changes nothing")
    }

    @Test
    fun anUnseededHeaderResolvesOnStartAndHasNoTaskUntilItsListLoads() = runTest {
        // #proj-mobile:#269: a first open (nothing cached) shows no head until the channel's task list
        // (loaded after the slide) has the task; a ref cached without its task seeds the ref only.
        var loads = 0
        val viewModel =
            TaskConversationHeaderViewModel(
                conversationChannelId = ChannelId("conv-1"),
                loadRef = {
                    loads++
                    DataResult.Content(TaskConversationChannelRef(it, ChannelId("channel-1"), TaskId("task-1")))
                },
                follow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                unfollow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                scopeOverride = this,
            )
        viewModel.seed(TaskConversationChannelRef(ChannelId("conv-other"), ChannelId("channel-1"), TaskId("task-1")), task(TaskStatus.InProgress))
        assertEquals(TaskConversationRefStatus.Loading, viewModel.state.value.refStatus, "another conversation's ref is not seeded")
        assertNull(viewModel.state.value.barTask(listed = null))

        viewModel.start()
        advanceUntilIdle()
        assertEquals(1, loads)
        assertEquals(TaskConversationRefStatus.Resolved, viewModel.state.value.refStatus)
        assertNull(viewModel.state.value.barTask(listed = null), "no head before the channel's list has the task")
        assertEquals(task(TaskStatus.InProgress), viewModel.state.value.barTask(listed = task(TaskStatus.InProgress)))

        val refOnly =
            TaskConversationHeaderViewModel(
                conversationChannelId = ChannelId("conv-1"),
                loadRef = { error("not loaded") },
                follow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                unfollow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                scopeOverride = this,
            )
        build.raft.app.thread.seedTaskConversationHeader(
            refOnly,
            ref = TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1")),
            serverId = "server-1",
            tasksDataStore = null,
        )
        assertEquals(TaskConversationRefStatus.Resolved, refOnly.state.value.refStatus)
        assertNull(refOnly.state.value.barTask(listed = null), "no cached task: the head waits for the list")
    }

    @Test
    fun seedTaskConversationHeaderFallsBackToServerScopeAndSeededTaskFromAppShell() = runTest {
        // #proj-mobile:#638: opening from the app shell's Tasks tab or Activity often has no
        // SharedTasksScope.Channel projection yet, but does have SharedTasksScope.Server or the
        // TaskSummary handed over by openTaskPage.
        val serverTask = task(TaskStatus.InProgress)
        val serverStore = SharedTasksDataStore()
        serverStore.loadSnapshot("server-1", SharedTasksScope.Server, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(serverTask), summaryCounts = emptyMap()))
        }

        // 1. Cached ref + empty channel scope -> resolves task from SharedTasksScope.Server.
        val fromServerWithRef =
            TaskConversationHeaderViewModel(
                conversationChannelId = ChannelId("conv-1"),
                loadRef = { error("seeded ref must not load") },
                follow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                unfollow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                scopeOverride = this,
            )
        build.raft.app.thread.seedTaskConversationHeader(
            headerViewModel = fromServerWithRef,
            ref = TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1")),
            serverId = "server-1",
            tasksDataStore = serverStore,
        )
        assertEquals(TaskConversationRefStatus.Resolved, fromServerWithRef.state.value.refStatus)
        assertEquals(serverTask, fromServerWithRef.state.value.barTask(listed = null))

        // 2. No cached ref (e.g. Activity / notification open) -> resolves ref + task from SharedTasksScope.Server.
        val fromServerWithoutRef =
            TaskConversationHeaderViewModel(
                conversationChannelId = ChannelId("conv-1"),
                loadRef = { error("server projection ref must not reload") },
                follow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                unfollow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                scopeOverride = this,
            )
        build.raft.app.thread.seedTaskConversationHeader(
            headerViewModel = fromServerWithoutRef,
            ref = null,
            serverId = "server-1",
            tasksDataStore = serverStore,
        )
        assertEquals(
            TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1")),
            fromServerWithoutRef.state.value.ref,
        )
        assertEquals(serverTask, fromServerWithoutRef.state.value.barTask(listed = null))

        // 3. Empty SharedTasksDataStore + seededTask handed over by openTaskPage -> seeds ref + task on Frame 1.
        val fromOpenTaskSeed =
            TaskConversationHeaderViewModel(
                conversationChannelId = ChannelId("conv-1"),
                loadRef = { error("seededTask ref must not reload") },
                follow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                unfollow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                scopeOverride = this,
            )
        build.raft.app.thread.seedTaskConversationHeader(
            headerViewModel = fromOpenTaskSeed,
            ref = null,
            serverId = "server-1",
            tasksDataStore = SharedTasksDataStore(),
            seededTask = serverTask,
        )
        assertEquals(
            TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1")),
            fromOpenTaskSeed.state.value.ref,
        )
        assertEquals(serverTask, fromOpenTaskSeed.state.value.barTask(listed = null))

        // 4. SharedThreadPayloadStore hint cache round-trips only the seed task and never populates
        //    the authoritative server ref cache (taskConversationRefs).
        val payloadStore = build.raft.app.thread.SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        val key =
            build.raft.app.thread.SharedTaskConversationRefKey(
                environmentId = "https://api.test",
                principalId = "user-1",
                serverId = "server-1",
                conversationChannelId = "conv-1",
            )
        payloadStore.seedTaskConversationHeaderHint(key = key, task = serverTask)
        assertNull(payloadStore.cachedTaskConversationRef(key), "client hint must not populate taskConversationRefs")
        assertEquals(serverTask, payloadStore.cachedTaskConversationSeedTask(key))

        payloadStore.seedTaskConversationHeaderHint(key = key, task = serverTask.copy(status = TaskStatus.Done))
        assertNull(payloadStore.cachedTaskConversationRef(key))
        assertEquals(TaskStatus.Done, payloadStore.cachedTaskConversationSeedTask(key)?.status)

        val fetchedRef = TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-1"), TaskId("task-1"))
        val loadedRef = payloadStore.taskConversationRef(key) { DataResult.Content(fetchedRef) }
        assertEquals(DataResult.Content(fetchedRef), loadedRef)
        assertEquals(fetchedRef, payloadStore.cachedTaskConversationRef(key))

        // 5. Tenny rule 2: conversation eviction and server drop clear cached task refs and seeded tasks.
        val otherConvKey = key.copy(conversationChannelId = "conv-2")
        val otherServerKey = key.copy(serverId = "server-2")
        val otherConvRef = TaskConversationChannelRef(ChannelId("conv-2"), ChannelId("channel-1"), TaskId("task-2"))
        val otherServerRef = TaskConversationChannelRef(ChannelId("conv-1"), ChannelId("channel-9"), TaskId("task-9"))
        payloadStore.taskConversationRef(otherConvKey) { DataResult.Content(otherConvRef) }
        payloadStore.seedTaskConversationHeaderHint(
            key = otherConvKey,
            task = serverTask.copy(id = TaskId("task-2"), conversationChannelId = ChannelId("conv-2")),
        )
        payloadStore.taskConversationRef(otherServerKey) { DataResult.Content(otherServerRef) }
        payloadStore.seedTaskConversationHeaderHint(
            key = otherServerKey,
            task = serverTask.copy(id = TaskId("task-9")),
        )
        payloadStore.evictConversation(serverId = "server-1", threadId = "conv-1", ownerScopeId = "owner-1")
        assertNull(payloadStore.cachedTaskConversationRef(key))
        assertNull(payloadStore.cachedTaskConversationSeedTask(key))
        assertEquals(TaskId("task-2"), payloadStore.cachedTaskConversationRef(otherConvKey)?.taskId)
        assertEquals(TaskId("task-2"), payloadStore.cachedTaskConversationSeedTask(otherConvKey)?.id)
        assertEquals(TaskId("task-9"), payloadStore.cachedTaskConversationRef(otherServerKey)?.taskId)
        assertEquals(TaskId("task-9"), payloadStore.cachedTaskConversationSeedTask(otherServerKey)?.id)

        payloadStore.dropServer("server-1")
        assertNull(payloadStore.cachedTaskConversationRef(otherConvKey))
        assertNull(payloadStore.cachedTaskConversationSeedTask(otherConvKey))
        assertEquals(TaskId("task-9"), payloadStore.cachedTaskConversationRef(otherServerKey)?.taskId)
        assertEquals(TaskId("task-9"), payloadStore.cachedTaskConversationSeedTask(otherServerKey)?.id)

        // 6. Mismatched non-joint seededTask is ignored; joint-channel task with local conversation id is accepted.
        val mismatchedViewModel =
            TaskConversationHeaderViewModel(
                conversationChannelId = ChannelId("conv-1"),
                loadRef = { error("not loaded") },
                follow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                unfollow = { DataResult.Content(ThreadActionResult(it, changed = true)) },
                scopeOverride = this,
            )
        build.raft.app.thread.seedTaskConversationHeader(
            headerViewModel = mismatchedViewModel,
            ref = null,
            serverId = "server-1",
            tasksDataStore = SharedTasksDataStore(),
            seededTask = serverTask.copy(conversationChannelId = ChannelId("conv-other")),
        )
        assertEquals(TaskConversationRefStatus.Loading, mismatchedViewModel.state.value.refStatus)
        assertNull(mismatchedViewModel.state.value.barTask(listed = null))

        val jointTask = serverTask.copy(channelType = "joint", conversationChannelId = ChannelId("conv-canonical"))
        build.raft.app.thread.seedTaskConversationHeader(
            headerViewModel = mismatchedViewModel,
            ref = null,
            serverId = "server-1",
            tasksDataStore = SharedTasksDataStore(),
            seededTask = jointTask,
        )
        assertEquals(TaskConversationRefStatus.Resolved, mismatchedViewModel.state.value.refStatus)
        assertEquals(jointTask, mismatchedViewModel.state.value.barTask(listed = null))
    }

    private fun task(status: TaskStatus): TaskSummary =
        parseSharedServerTasksPayload("""{"tasks":[${taskDtoJson(conversationFollowed = null)}]}""")
            ?.tasks
            ?.single()
            ?.copy(status = status)
            ?: error("task dropped")

    private fun taskDtoJson(id: String = "task-1", conversationFollowed: String?): String =
        """
        {"id":"$id","messageId":"$id","hostMessageId":null,"sourceMessageId":null,"conversationReplyCount":4,
         "conversationChannelId":"conv-1","conversationAnchored":true,"channelId":"channel-1","channelName":"general",
         "channelType":"channel","taskNumber":7,"title":"Ship the bar","description":"Wire the bar","status":"in_progress",
         "createdByType":"user","createdById":"user-1","createdByName":"Artin","createdByHandle":"artin",
         "createdByMembershipStatus":"active","claimedByType":"agent","claimedById":"agent-1","claimedByName":"lagoon",
         "claimedAt":"2026-10-27T09:10:00.000Z","completedAt":null,"requiresResourceReceipt":false,"resourceReceipt":null,
         "resourceReceiptRecordedAt":null,"resourceTeardownOwnerAgentId":null,"resourceExpiryFollowupId":null,
         "createdAt":"2026-10-27T09:00:00.000Z","updatedAt":"2026-10-27T09:30:00.000Z","revision":3,"isLegacy":false,
         "readOnlyReason":null${conversationFollowed?.let { ""","conversationFollowed":$it""" } ?: ""}}
        """.trimIndent()
}
