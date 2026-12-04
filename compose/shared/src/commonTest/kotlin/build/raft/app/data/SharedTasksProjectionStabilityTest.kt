package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.thread.ThreadLinkedTaskReferences
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.threadLinkedTasksProjection
import build.raft.app.thread.threadSourceTaskLists
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SharedTasksProjectionStabilityTest {
    private val serverId = "server-perf"
    private val ownerIdentity = "https://api.raft.build|user-perf"
    private val channelA = ChannelId("ch-a")
    private val channelB = ChannelId("ch-b")

    private fun task(
        id: String,
        channelId: ChannelId,
        channelName: String,
        number: Int,
        status: TaskStatus = TaskStatus.Todo,
        revision: Long? = null,
    ) =
        TaskSummary(
            id = TaskId(id),
            title = "Task $number",
            status = status,
            taskNumber = number,
            updatedAtLabel = "now",
            channelId = channelId,
            channelName = channelName,
            channelType = "channel",
            revision = revision,
        )

    @Test
    fun unchangedChannelRefreshPreservesServerOrderAndSkipsServerEmission() = runBlocking {
        val store =
            SharedTasksDataStore(
                ownerIdentityProvider = { ownerIdentity },
                currentServerIdProvider = { serverId },
            )
        val a1 = task("a-1", channelA, "proj-a", 1, revision = 1L)
        val b1 = task("b-1", channelB, "proj-b", 1, revision = 1L)
        val a2 = task("a-2", channelA, "proj-a", 2, revision = 1L)
        val b2 = task("b-2", channelB, "proj-b", 2, revision = 1L)
        val initialServerTasks = listOf(a1, b1, a2, b2)

        store.loadSnapshot(serverId, SharedTasksScope.Server, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = initialServerTasks, summaryCounts = initialServerTasks.summaryCounts()))
        }
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelA), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(a1, a2), summaryCounts = listOf(a1, a2).summaryCounts()))
        }
        assertTrue(store.projection(serverId, SharedTasksScope.Channel(channelA)).isExactScopeLoaded)

        // Collect 2 emissions from Server projection: initial value + any subsequent update.
        val firstCollected = CompletableDeferred<Unit>()
        val secondServerEmission =
            async {
                withTimeoutOrNull(150L) {
                    store
                        .projectionFlow(serverId, SharedTasksScope.Server)
                        .onEach { firstCollected.complete(Unit) }
                        .take(2)
                        .toList()
                }
            }
        withTimeout(1_000L) { firstCollected.await() }

        // Refresh channel B with the exact same tasks already present in the server snapshot.
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelB), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(b1, b2), summaryCounts = listOf(b1, b2).summaryCounts()))
        }

        // No second Server emission should have occurred, server order is preserved, and channel A stays exact-loaded.
        assertNull(secondServerEmission.await())
        assertEquals(
            initialServerTasks.map { it.id },
            store.projection(serverId, SharedTasksScope.Server).tasks.map { it.id },
        )
        assertTrue(store.projection(serverId, SharedTasksScope.Channel(channelA)).isExactScopeLoaded)
        assertTrue(store.projection(serverId, SharedTasksScope.Channel(channelB)).isExactScopeLoaded)

        // Pure in-place status update (no added/removed tasks) MUST emit on Server and bump server revision.
        val b1Done = b1.copy(status = TaskStatus.Done, revision = 2L)
        val inPlaceFirstCollected = CompletableDeferred<Unit>()
        val inPlaceEmission =
            async {
                withTimeout(1_000L) {
                    store
                        .projectionFlow(serverId, SharedTasksScope.Server)
                        .onEach { inPlaceFirstCollected.complete(Unit) }
                        .take(2)
                        .toList()
                }
            }
        withTimeout(1_000L) { inPlaceFirstCollected.await() }
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelB), forceRefresh = true) {
            val nextB = listOf(b1Done, b2)
            DataResult.Content(TaskSnapshot(tasks = nextB, summaryCounts = nextB.summaryCounts()))
        }
        val inPlaceResults = inPlaceEmission.await()
        assertEquals(2, inPlaceResults.size)
        assertEquals(initialServerTasks.map { it.id }, inPlaceResults.last().tasks.map { it.id })
        assertEquals(TaskStatus.Done, inPlaceResults.last().tasks.first { it.id == b1.id }.status)
        assertFalse(store.projection(serverId, SharedTasksScope.Channel(channelA)).isExactScopeLoaded)

        // Adding a new task b3 prepends it ahead of retained tasks and emits on Server.
        val b3 = task("b-3", channelB, "proj-b", 3, revision = 1L)
        val addFirstCollected = CompletableDeferred<Unit>()
        val addEmission =
            async {
                withTimeout(1_000L) {
                    store
                        .projectionFlow(serverId, SharedTasksScope.Server)
                        .onEach { addFirstCollected.complete(Unit) }
                        .take(2)
                        .toList()
                }
            }
        withTimeout(1_000L) { addFirstCollected.await() }
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelB), forceRefresh = true) {
            val nextB = listOf(b1Done, b2, b3)
            DataResult.Content(TaskSnapshot(tasks = nextB, summaryCounts = nextB.summaryCounts()))
        }
        val addResults = addEmission.await()
        assertEquals(2, addResults.size)
        assertEquals(
            listOf(b3.id, a1.id, b1.id, a2.id, b2.id),
            addResults.last().tasks.map { it.id },
        )
    }

    @Test
    fun nullRevisionUnchangedRefreshSkipsEmissionAndInPlaceChangeEmits() = runBlocking {
        val store =
            SharedTasksDataStore(
                ownerIdentityProvider = { ownerIdentity },
                currentServerIdProvider = { serverId },
            )
        val a1 = task("a-1", channelA, "proj-a", 1, revision = null)
        val b1 = task("b-1", channelB, "proj-b", 1, revision = null)
        store.loadSnapshot(serverId, SharedTasksScope.Server, forceRefresh = true) {
            val tasks = listOf(a1, b1)
            DataResult.Content(TaskSnapshot(tasks = tasks, summaryCounts = tasks.summaryCounts()))
        }
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelA), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(a1), summaryCounts = listOf(a1).summaryCounts()))
        }

        val firstCollected = CompletableDeferred<Unit>()
        val unchangedEmission =
            async {
                withTimeoutOrNull(150L) {
                    store
                        .projectionFlow(serverId, SharedTasksScope.Server)
                        .onEach { firstCollected.complete(Unit) }
                        .take(2)
                        .toList()
                }
            }
        withTimeout(1_000L) { firstCollected.await() }

        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelB), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(b1), summaryCounts = listOf(b1).summaryCounts()))
        }
        assertNull(unchangedEmission.await())
        assertTrue(store.projection(serverId, SharedTasksScope.Channel(channelA)).isExactScopeLoaded)

        val b1Updated = b1.copy(status = TaskStatus.InProgress)
        val nextFirstCollected = CompletableDeferred<Unit>()
        val changedEmission =
            async {
                withTimeout(1_000L) {
                    store
                        .projectionFlow(serverId, SharedTasksScope.Server)
                        .onEach { nextFirstCollected.complete(Unit) }
                        .take(2)
                        .toList()
                }
            }
        withTimeout(1_000L) { nextFirstCollected.await() }
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelB), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(b1Updated), summaryCounts = listOf(b1Updated).summaryCounts()))
        }
        val emissions = changedEmission.await()
        assertEquals(2, emissions.size)
        assertEquals(TaskStatus.InProgress, emissions.last().tasks.first { it.id == b1.id }.status)
        assertFalse(store.projection(serverId, SharedTasksScope.Channel(channelA)).isExactScopeLoaded)
    }

    @Test
    fun taskMovedAcrossChannelsInvalidatesPreviousChannelExactCapture() = runBlocking {
        val store =
            SharedTasksDataStore(
                ownerIdentityProvider = { ownerIdentity },
                currentServerIdProvider = { serverId },
            )
        val a1 = task("a-1", channelA, "proj-a", 1, revision = 1L)
        val b1 = task("b-1", channelB, "proj-b", 1, revision = 1L)
        store.loadSnapshot(serverId, SharedTasksScope.Server, forceRefresh = true) {
            val tasks = listOf(a1, b1)
            DataResult.Content(TaskSnapshot(tasks = tasks, summaryCounts = tasks.summaryCounts()))
        }
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelA), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(a1), summaryCounts = listOf(a1).summaryCounts()))
        }
        assertTrue(store.projection(serverId, SharedTasksScope.Channel(channelA)).isExactScopeLoaded)

        val a1MovedToB = a1.copy(channelId = channelB, channelName = "proj-b", revision = 2L)
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelB), forceRefresh = true) {
            val nextB = listOf(b1, a1MovedToB)
            DataResult.Content(TaskSnapshot(tasks = nextB, summaryCounts = nextB.summaryCounts()))
        }

        val channelASlice = store.projection(serverId, SharedTasksScope.Channel(channelA))
        assertFalse(channelASlice.isExactScopeLoaded)
        assertEquals(emptyList(), channelASlice.tasks)
        assertEquals(
            setOf(b1.id, a1.id),
            store.projection(serverId, SharedTasksScope.Channel(channelB)).tasks.map { it.id }.toSet(),
        )
    }

    @Test
    fun projectionForOwnerWithChannelNameMatchesServerIndex() = runBlocking {
        val store =
            SharedTasksDataStore(
                ownerIdentityProvider = { ownerIdentity },
                currentServerIdProvider = { serverId },
            )
        val namedOnly =
            TaskSummary(
                id = TaskId("name-only"),
                title = "Named",
                status = TaskStatus.InProgress,
                taskNumber = 7,
                updatedAtLabel = "now",
                channelId = null,
                channelName = "#proj-chat",
                channelType = "channel",
            )
        val idMatched = task("id-matched", channelA, "proj-chat", 8)
        store.loadSnapshot(serverId, SharedTasksScope.Server, forceRefresh = true) {
            val tasks = listOf(namedOnly, idMatched)
            DataResult.Content(TaskSnapshot(tasks = tasks, summaryCounts = tasks.summaryCounts()))
        }

        val initial =
            assertNotNull(
                store.projectionForOwner(
                    expectedOwnerIdentity = ownerIdentity,
                    serverId = serverId,
                    scope = SharedTasksScope.Channel(channelA),
                    channelName = "proj-chat",
                )
            )
        assertEquals(listOf(namedOnly.id, idMatched.id), initial.tasks.map { it.id })
    }

    @Test
    fun unchangedSnapshotReusesProjectionSliceInstanceAndReportsConflictFastPath() = runBlocking {
        val store =
            SharedTasksDataStore(
                ownerIdentityProvider = { ownerIdentity },
                currentServerIdProvider = { serverId },
            )
        val a1 = task("a-1", channelA, "proj-a", 1, revision = 1L)
        val b1 = task("b-1", channelB, "proj-b", 1, revision = 1L)
        store.loadSnapshot(serverId, SharedTasksScope.Server, forceRefresh = true) {
            val tasks = listOf(a1, b1)
            DataResult.Content(TaskSnapshot(tasks = tasks, summaryCounts = tasks.summaryCounts()))
        }
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelA), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(a1), summaryCounts = listOf(a1).summaryCounts()))
        }

        val serverSlice1 = store.projection(serverId, SharedTasksScope.Server)
        val serverSlice2 = store.projection(serverId, SharedTasksScope.Server)
        assertSame(serverSlice1, serverSlice2, "repeated Server projection selects must reuse the cached slice instance")
        assertFalse(serverSlice1.needsCanonicalRefetch)

        val channelSlice1 = store.projection(serverId, SharedTasksScope.Channel(channelA))
        val channelSlice2 = store.projection(serverId, SharedTasksScope.Channel(channelA))
        assertSame(channelSlice1, channelSlice2, "repeated exact Channel projection selects must reuse the cached slice instance")
        assertFalse(channelSlice1.needsCanonicalRefetch)

        // An unchanged refresh of another channel keeps the exact same Server projection slice instance.
        store.loadSnapshot(serverId, SharedTasksScope.Channel(channelB), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(b1), summaryCounts = listOf(b1).summaryCounts()))
        }
        assertSame(serverSlice1, store.projection(serverId, SharedTasksScope.Server))

        // Introducing an equal-revision canonical conflict flips needsCanonicalRefetch to true.
        val conflicting = a1.copy(title = "Conflicting title at same revision", revision = 1L)
        val outcome = store.upsertTaskForCurrentOwner(serverId, conflicting)
        assertEquals(SharedTaskFactFoldOutcome.Conflict, outcome)
        val conflictedServerSlice = store.projection(serverId, SharedTasksScope.Server)
        assertTrue(conflictedServerSlice.needsCanonicalRefetch)
    }

    @Test
    fun threadLinkedTasksProjectionPreservesSourceTaskListsIdentityAcrossReferenceChanges() {
        val anchorTask =
            task("t-1", channelA, "proj-a", 1, revision = 1L).copy(
                sourceMessageId = MessageId("msg-anchor"),
                sourceMessageReported = true,
            )
        val slice =
            SharedTasksProjectionSlice(
                status = SharedTasksDataStoreStatus.Loaded,
                isExactScopeLoaded = true,
                tasks = listOf(anchorTask),
            )
        val serverSlice = SharedTasksProjectionSlice(status = SharedTasksDataStoreStatus.Idle)

        val sourceTaskLists = slice.tasks.threadSourceTaskLists()
        val firstRefs = ThreadLinkedTaskReferences(messageIds = setOf("msg-1"), taskIds = emptySet(), taskNumbers = emptySet())
        val secondRefs = ThreadLinkedTaskReferences(messageIds = setOf("msg-1", "msg-2"), taskIds = emptySet(), taskNumbers = emptySet())

        val firstProjection =
            threadLinkedTasksProjection(slice, serverSlice, firstRefs).copy(
                sourceTaskLists = sourceTaskLists,
                viewerUserId = "viewer-1",
            )
        val secondProjection =
            threadLinkedTasksProjection(slice, serverSlice, secondRefs).copy(
                sourceTaskLists = sourceTaskLists,
                viewerUserId = "viewer-1",
            )

        assertSame(firstProjection.sourceTaskLists, secondProjection.sourceTaskLists)
        assertSame(firstProjection.lookup, secondProjection.lookup)
        assertEquals(firstProjection, secondProjection)
        assertEquals(
            ThreadLinkedTasksProjection(
                authoritative = true,
                lookup = emptyMap(),
                sourceTaskLists = sourceTaskLists,
                viewerUserId = "viewer-1",
            ),
            firstProjection,
        )
    }
}
