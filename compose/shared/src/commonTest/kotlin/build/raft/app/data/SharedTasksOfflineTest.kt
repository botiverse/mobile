package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tasks lists as offline resources (artin: everything fetched is stored locally): a loaded list is stored, a
 * cold / offline open shows it read-only until the network answers, a failure keeps it, and only confirmed
 * facts (mutations, realtime events) reach the stored copy.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedTasksOfflineTest {
    private val channel = ChannelId("channel-1")
    private val scope = SharedTasksScope.Channel(channel)

    /** One device: the disk outlives every "process" (data store + view model) built over it. */
    private class Device(scope: CoroutineScope) {
        val rows = InMemoryRaftOfflineResourceRows()
        val offline = RaftOfflineResourceCache(rows, environmentId = { Environment }, scope = scope)
        val lists = SharedTasksOfflineLists(offline.resource(TaskListResourceSpec))

        var account = "user-1"

        fun dataStore(scope: CoroutineScope): SharedTasksDataStore =
            SharedTasksDataStore(
                scope = scope,
                ownerIdentityProvider = { "$Environment|$account" },
                currentServerIdProvider = { "server-1" },
                offlineLists = lists,
                offlineWritePeriodMillis = 0L,
            )

        suspend fun storedIds(scope: SharedTasksScope, account: String = "user-1"): List<String>? =
            lists.read(TasksOfflineOwner(Environment, account), "server-1", scope)?.tasks?.map { it.id.value }
    }

    @Test
    fun coldOpenShowsTheStoredListReadOnlyThenTheNetworkReplacesIt() = runTest {
        val device = Device(backgroundScope)
        loadOnce(device, listOf(task("task-1"), task("task-2")))

        val remote = ScriptedTasks(listOf(task("task-3")), gated = true)
        val viewModel = viewModel(device.dataStore(backgroundScope), remote)
        viewModel.dispatch(SharedTasksRouteIntent.Start)
        runCurrent()

        // Knife: without the stored read this is the Loading blank.
        assertEquals(listOf("task-1", "task-2"), ids(viewModel))
        assertTrue(viewModel.state.value.standIn)
        assertTrue(viewModel.state.value.refreshing)

        // Read-only: no status / assignee / create against the stand-in.
        viewModel.dispatch(SharedTasksRouteIntent.UpdateStatus(task("task-1"), TaskStatus.Done))
        viewModel.dispatch(SharedTasksRouteIntent.AssignTask(task("task-1"), null))
        viewModel.dispatch(SharedTasksRouteIntent.CreateTasks(channel, listOf("new")))
        runCurrent()
        assertEquals(0, remote.mutationCalls)

        remote.release.complete(Unit)
        runCurrent()
        assertEquals(listOf("task-3"), ids(viewModel))
        assertFalse(viewModel.state.value.standIn)
        assertEquals(listOf("task-3"), device.storedIds(scope))
    }

    @Test
    fun offlineRefreshKeepsTheStoredListReadOnly() = runTest {
        val device = Device(backgroundScope)
        loadOnce(device, listOf(task("task-1")))

        val remote = ScriptedTasks(DataResult.Error(ScreenError("tasks_network", retryable = true)))
        val viewModel = viewModel(device.dataStore(backgroundScope), remote)
        viewModel.dispatch(SharedTasksRouteIntent.Start)
        runCurrent()

        assertEquals(listOf("task-1"), ids(viewModel))
        assertTrue(viewModel.state.value.standIn)
        assertFalse(viewModel.state.value.refreshing)
        assertEquals("tasks_network", viewModel.state.value.navigationErrorCode)
        assertEquals(listOf("task-1"), device.storedIds(scope))
    }

    @Test
    fun emptyOrLostListReplacesTheStandInAndDropsTheStoredCopy() = runTest {
        val answers =
            listOf<DataResult<TaskSnapshot>>(
                DataResult.Empty(EmptyReason.NoTasks),
                DataResult.NoPermission(PermissionBlocker(code = "tasks_forbidden")),
            )
        answers.forEach { answer ->
            val device = Device(backgroundScope)
            loadOnce(device, listOf(task("task-1")))

            val viewModel = viewModel(device.dataStore(backgroundScope), ScriptedTasks(answer))
            viewModel.dispatch(SharedTasksRouteIntent.Start)
            runCurrent()

            assertFalse(viewModel.state.value.loadState is ScreenLoadState.Content<*>, "stand-in replaced by $answer")
            assertFalse(viewModel.state.value.standIn)
            assertNull(device.storedIds(scope), "stored copy dropped by $answer")
        }
    }

    @Test
    fun confirmedStatusChangeIsStoredAndAFailedOneIsNot() = runTest {
        val device = Device(backgroundScope)
        val remote = ScriptedTasks(listOf(task("task-1", revision = 1L)))
        val viewModel = viewModel(device.dataStore(backgroundScope), remote)
        viewModel.dispatch(SharedTasksRouteIntent.Start)
        runCurrent()
        assertEquals(listOf(TaskStatus.Todo), device.storedStatuses(scope))

        // In flight: the optimistic status is shown but not stored.
        remote.statusGate = CompletableDeferred()
        remote.statusResult = DataResult.Content(TaskActionResult(task("task-1", status = TaskStatus.Done, revision = 2L)))
        viewModel.dispatch(SharedTasksRouteIntent.UpdateStatus(currentTask(viewModel, "task-1"), TaskStatus.Done))
        runCurrent()
        assertEquals(listOf(TaskStatus.Todo), device.storedStatuses(scope))

        remote.statusGate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(TaskStatus.Done), device.storedStatuses(scope))

        // A failed change: rolled back in memory, the stored copy never sees it.
        remote.statusGate = null
        remote.statusResult = DataResult.Error(ScreenError("tasks_network", retryable = true))
        viewModel.dispatch(SharedTasksRouteIntent.UpdateStatus(currentTask(viewModel, "task-1"), TaskStatus.InProgress))
        runCurrent()
        assertEquals(listOf(TaskStatus.Done), device.storedStatuses(scope))
    }

    @Test
    fun prewarmOfflineChannelProjectionHydratesChannelAndServerFallbackWithoutOverridingLive() = runTest {
        val device = Device(backgroundScope)
        loadOnce(device, listOf(task("task-1"), task("task-2")))

        // Cold process: fresh store has no bound owner or in-memory snapshot until prewarm reads offlineLists.
        val coldStore = device.dataStore(backgroundScope)
        assertNull(coldStore.projectionForOwner("$Environment|user-1", "server-1", scope))
        coldStore.bindCurrentOwnerIdentity()
        assertEquals(
            SharedTasksDataStoreStatus.Idle,
            assertNotNull(coldStore.projectionForOwner("$Environment|user-1", "server-1", scope)).status,
        )
        // Wrong owner identity is refused.
        assertFalse(
            coldStore.prewarmOfflineChannelProjectionIfEmpty(
                serverId = "server-1",
                channelId = channel,
                expectedOwnerIdentity = "$Environment|other-user",
            ),
        )
        assertTrue(
            coldStore.prewarmOfflineChannelProjectionIfEmpty(
                serverId = "server-1",
                channelId = channel,
                expectedOwnerIdentity = "$Environment|user-1",
            ),
        )
        val standInSlice = assertNotNull(coldStore.projectionForOwner("$Environment|user-1", "server-1", scope))
        assertEquals(SharedTasksDataStoreStatus.Partial, standInSlice.status)
        assertFalse(standInSlice.isExactScopeLoaded)
        assertEquals(listOf("task-1", "task-2"), standInSlice.tasks.map { it.id.value })
        assertFalse(
            coldStore.isExactChannelSnapshotFresh(
                serverId = "server-1",
                channelId = channel,
                maxAge = kotlin.time.Duration.INFINITE,
                expectedOwnerIdentity = "$Environment|user-1",
            ),
        )
        // Calling again while already populated is a no-op.
        assertFalse(
            coldStore.prewarmOfflineChannelProjectionIfEmpty(
                serverId = "server-1",
                channelId = channel,
                expectedOwnerIdentity = "$Environment|user-1",
            ),
        )

        // Realtime task delete removes the task from the offline stand-in too.
        coldStore.removeTaskForCurrentOwner("server-1", TaskId("task-2"))
        assertEquals(
            listOf("task-1"),
            assertNotNull(coldStore.projectionForOwner("$Environment|user-1", "server-1", scope)).tasks.map { it.id.value },
        )

        // Live channel snapshot replaces the offline stand-in completely (stale task-1 does not leak).
        coldStore.publishSnapshot(
            serverId = "server-1",
            scope = scope,
            snapshot = TaskSnapshot(tasks = listOf(task("task-live")), summaryCounts = mapOf(TaskStatus.Todo to 1)),
        )
        val liveSlice = assertNotNull(coldStore.projectionForOwner("$Environment|user-1", "server-1", scope))
        assertEquals(SharedTasksDataStoreStatus.Loaded, liveSlice.status)
        assertTrue(liveSlice.isExactScopeLoaded)
        assertEquals(listOf("task-live"), liveSlice.tasks.map { it.id.value })

        // Server-board fallback filters strictly to the requested channel when no channel list was cached.
        val otherChannel = ChannelId("channel-2")
        val otherTask = task("task-other").copy(channelId = otherChannel)
        device.lists.write(
            owner = TasksOfflineOwner(Environment, "user-1"),
            serverId = "server-1",
            scope = SharedTasksScope.Server,
            tasks = listOf(task("task-1"), otherTask),
            observedAt = device.lists.now(),
        )
        val fallbackStore = device.dataStore(backgroundScope)
        assertTrue(
            fallbackStore.prewarmOfflineChannelProjectionIfEmpty(
                serverId = "server-1",
                channelId = otherChannel,
                expectedOwnerIdentity = "$Environment|user-1",
            ),
        )
        val fallbackSlice =
            assertNotNull(
                fallbackStore.projectionForOwner(
                    "$Environment|user-1",
                    "server-1",
                    SharedTasksScope.Channel(otherChannel),
                ),
            )
        assertEquals(SharedTasksDataStoreStatus.Partial, fallbackSlice.status)
        assertEquals(listOf("task-other"), fallbackSlice.tasks.map { it.id.value })

        // Revoking server access clears the offline stand-in and prevents re-seeding.
        fallbackStore.dropServer("server-1")
        assertTrue(
            assertNotNull(
                fallbackStore.projectionForOwner(
                    "$Environment|user-1",
                    "server-1",
                    SharedTasksScope.Channel(otherChannel),
                ),
            ).tasks.isEmpty(),
        )
        assertFalse(
            fallbackStore.prewarmOfflineChannelProjectionIfEmpty(
                serverId = "server-1",
                channelId = otherChannel,
                expectedOwnerIdentity = "$Environment|user-1",
            ),
        )
    }

    @Test
    fun realtimeCreateUpdateDeleteReachTheStoredListOfTheCurrentAccount() = runTest {
        val device = Device(backgroundScope)
        val dataStore = device.dataStore(backgroundScope)
        val viewModel = viewModel(dataStore, ScriptedTasks(listOf(task("task-1", revision = 1L))))
        viewModel.dispatch(SharedTasksRouteIntent.Start)
        runCurrent()

        dataStore.upsertTaskForCurrentOwner("server-1", task("task-2", revision = 1L))
        runCurrent()
        assertEquals(setOf("task-1", "task-2"), device.storedIds(scope)?.toSet())

        dataStore.upsertTaskForCurrentOwner("server-1", task("task-2", status = TaskStatus.Done, revision = 2L))
        runCurrent()
        assertEquals(
            TaskStatus.Done,
            device.lists.read(TasksOfflineOwner(Environment, "user-1"), "server-1", scope)
                ?.tasks?.single { it.id.value == "task-2" }?.status,
        )

        dataStore.removeTaskForCurrentOwner("server-1", TaskId("task-1"))
        runCurrent()
        assertEquals(listOf("task-2"), device.storedIds(scope))
    }

    @Test
    fun aListTheServerRefusedIsNotStoredAgainByALaterRealtimePatch() = runTest {
        val device = Device(backgroundScope)
        val dataStore = device.dataStore(backgroundScope)
        val remote = ScriptedTasks(listOf(task("task-1", revision = 1L)))
        val viewModel = viewModel(dataStore, remote)
        viewModel.dispatch(SharedTasksRouteIntent.Start)
        runCurrent()
        assertEquals(listOf("task-1"), device.storedIds(scope))

        remote.next = DataResult.NoPermission(PermissionBlocker(code = "tasks_forbidden"))
        viewModel.dispatch(SharedTasksRouteIntent.Refresh)
        runCurrent()
        assertNull(device.storedIds(scope))

        // A realtime frame for a task of that channel arrives afterwards.
        dataStore.upsertTaskForCurrentOwner("server-1", task("task-1", status = TaskStatus.Done, revision = 2L))
        runCurrent()
        assertNull(device.storedIds(scope))
    }

    @Test
    fun aRegainedServerStoresItsListAgainEvenWhenItIsUnchanged() = runTest {
        val device = Device(backgroundScope)
        val dataStore = device.dataStore(backgroundScope)
        val remote = ScriptedTasks(listOf(task("task-1", revision = 1L)))
        val viewModel = viewModel(dataStore, remote)
        viewModel.dispatch(SharedTasksRouteIntent.Start)
        runCurrent()

        dataStore.dropServer("server-1")
        device.offline.wipeServer("server-1", accountId = "user-1")
        assertNull(device.storedIds(scope))

        // Access comes back; the same list loads again.
        viewModel.dispatch(SharedTasksRouteIntent.Refresh)
        runCurrent()
        assertEquals(listOf("task-1"), device.storedIds(scope))
    }

    @Test
    fun lostServerIsNotStoredAgainByALoadThatWasAlreadyRunning() = runTest {
        val device = Device(backgroundScope)
        val dataStore = device.dataStore(backgroundScope)
        val remote = ScriptedTasks(listOf(task("task-1", revision = 1L)))
        val viewModel = viewModel(dataStore, remote)
        viewModel.dispatch(SharedTasksRouteIntent.Start)
        runCurrent()
        assertEquals(listOf("task-1"), device.storedIds(scope))

        // A refresh is in flight when access to the server is lost.
        remote.next = DataResult.Content(TaskSnapshot(tasks = listOf(task("task-2", revision = 1L)), summaryCounts = emptyMap()))
        remote.loadGate = CompletableDeferred()
        viewModel.dispatch(SharedTasksRouteIntent.Refresh)
        runCurrent()
        // The provider's order: the Tasks store first, then the offline wipe.
        dataStore.dropServer("server-1")
        device.offline.wipeServer("server-1", accountId = "user-1")
        remote.loadGate!!.complete(Unit)
        // Realtime frames for that server keep arriving for a moment.
        dataStore.upsertTaskForCurrentOwner("server-1", task("task-3", revision = 1L))
        runCurrent()

        assertNull(device.storedIds(scope))
    }

    @Test
    fun accountSwitchStoresUnderTheNewAccountAndKeepsTheOldAccountsCopy() = runTest {
        val device = Device(backgroundScope)
        val dataStore = device.dataStore(backgroundScope)
        viewModel(dataStore, ScriptedTasks(listOf(task("task-a")))).also {
            it.dispatch(SharedTasksRouteIntent.Start)
            runCurrent()
        }
        assertEquals(listOf("task-a"), device.storedIds(scope, account = "user-1"))

        device.account = "user-2"
        dataStore.clearOwnerData()
        viewModel(dataStore, ScriptedTasks(listOf(task("task-b")))).also {
            it.dispatch(SharedTasksRouteIntent.Start)
            runCurrent()
        }

        assertEquals(listOf("task-b"), device.storedIds(scope, account = "user-2"))
        assertEquals(listOf("task-a"), device.storedIds(scope, account = "user-1"))
    }

    private suspend fun TestScope.loadOnce(device: Device, tasks: List<TaskSummary>) {
        val viewModel = viewModel(device.dataStore(backgroundScope), ScriptedTasks(tasks))
        viewModel.dispatch(SharedTasksRouteIntent.Start)
        runCurrent()
        assertEquals(tasks.map { it.id.value }, device.storedIds(scope))
    }

    private suspend fun Device.storedStatuses(scope: SharedTasksScope): List<TaskStatus>? =
        lists.read(TasksOfflineOwner(Environment, "user-1"), "server-1", scope)?.tasks?.map { it.status }

    private fun TestScope.viewModel(dataStore: SharedTasksDataStore, remote: ScriptedTasks): SharedTasksViewModel {
        val authStore = InMemoryRaftAuthSessionStore(authSessionFixture(selectedServerId = "server-1"))
        return SharedTasksViewModel(
            authStore = authStore,
            dataSource = SharedTasksDataSource(api = UnusedTasksApi),
            scope = scope,
            sharedTasksDataStore = dataStore,
            runtimeScopeOverride = backgroundScope,
            useCase =
                SharedTasksUseCase(
                    authStore = authStore,
                    repository = SharedTasksDataRepository(remoteDataSource = remote),
                    scope = scope
                )
        )
    }

    private fun ids(viewModel: SharedTasksViewModel): List<String> =
        assertIs<ScreenLoadState.Content<TasksContent>>(viewModel.state.value.loadState).data.tasks.map { it.id.value }

    private fun currentTask(viewModel: SharedTasksViewModel, id: String): TaskSummary =
        assertIs<ScreenLoadState.Content<TasksContent>>(viewModel.state.value.loadState).data.tasks.single { it.id.value == id }

    private fun task(id: String, status: TaskStatus = TaskStatus.Todo, revision: Long? = null): TaskSummary =
        TaskSummary(
            id = TaskId(id),
            title = "Task $id",
            status = status,
            messageId = MessageId("message-$id"),
            channelId = channel,
            updatedAtLabel = "now",
            revision = revision,
        )

    /** Channel task reads answered by [first]; optionally held until [release]; status changes scripted. */
    private class ScriptedTasks(private val first: DataResult<TaskSnapshot>, gated: Boolean = false) : SharedTasksRemoteDataSource {
        /** The answer of every read after the first (default: the first again). */
        var next: DataResult<TaskSnapshot>? = null
        var loadGate: CompletableDeferred<Unit>? = null
        private var reads = 0
        constructor(tasks: List<TaskSummary>, gated: Boolean = false) :
            this(DataResult.Content(TaskSnapshot(tasks = tasks, summaryCounts = tasks.summaryCounts())), gated)

        val release = CompletableDeferred<Unit>().also { if (!gated) it.complete(Unit) }
        var mutationCalls = 0
        var statusGate: CompletableDeferred<Unit>? = null
        var statusResult: DataResult<TaskActionResult> = DataResult.Error(ScreenError("unscripted", retryable = false))

        override suspend fun loadChannelTasks(
            serverId: ServerId,
            channelId: ChannelId,
            filter: TaskFilter,
            priority: DataRequestPriority
        ): DataResult<TaskSnapshot> {
            release.await()
            reads += 1
            if (reads == 1) return first
            loadGate?.await()
            return next ?: first
        }

        override suspend fun loadTasks(serverId: ServerId, filter: TaskFilter, priority: DataRequestPriority): DataResult<TaskSnapshot> =
            error("server scope is not under test")

        override suspend fun updateTaskStatus(serverId: ServerId, taskId: TaskId, status: TaskStatus): DataResult<TaskActionResult> {
            mutationCalls += 1
            statusGate?.await()
            return statusResult
        }

        override suspend fun assignTask(
            serverId: ServerId,
            taskId: TaskId,
            assignee: MemberProfile?,
            expectedRevision: Long?
        ): DataResult<TaskActionResult> {
            mutationCalls += 1
            return DataResult.Error(ScreenError("unused", retryable = false))
        }

        override suspend fun createTasks(serverId: ServerId, channelId: ChannelId, titles: List<String>): DataResult<TaskSnapshot> {
            mutationCalls += 1
            return DataResult.Error(ScreenError("unused", retryable = false))
        }
    }

    private object UnusedTasksApi : RaftTasksApi {
        override suspend fun serverTasks(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse = error("unused")

        override suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus): HomeNetworkResponse = error("unused")
    }

    private companion object {
        const val Environment = "https://api.example"
    }
}
