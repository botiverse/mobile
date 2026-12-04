package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** Freshness guards for [SharedTasksDataStore.isExactChannelSnapshotFresh] (#proj-mobile:#546). */
class SharedTasksChannelFreshnessTest {
    private fun task(
        id: String,
        channelId: String,
        revision: Long = 1L,
        title: String = "Task $id",
    ): TaskSummary =
        TaskSummary(
            id = TaskId(id),
            channelId = ChannelId(channelId),
            channelName = "general",
            title = title,
            status = TaskStatus.Todo,
            updatedAtLabel = "now",
            taskNumber = 1,
            revision = revision,
        )

    @Test
    fun networkChannelLoadIsFreshWithinWindowAndExpiresAfterMaxAge() = runTest {
        val timeSource = TestTimeSource()
        val store = SharedTasksDataStore(scope = backgroundScope, timeSource = timeSource)
        val channelId = ChannelId("ch-1")

        assertFalse(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds))

        store.loadSnapshot(serverId = "srv-1", scope = SharedTasksScope.Channel(channelId), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(task("t-1", "ch-1")), summaryCounts = emptyMap()))
        }
        assertTrue(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds))

        timeSource += 59.seconds
        assertTrue(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds))

        timeSource += 1.seconds
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds))
    }

    @Test
    fun serverOnlyLoadOrDirectPublishDoesNotMarkChannelSnapshotFresh() = runTest {
        val timeSource = TestTimeSource()
        val store = SharedTasksDataStore(scope = backgroundScope, timeSource = timeSource)
        val channelId = ChannelId("ch-1")

        store.loadSnapshot(serverId = "srv-1", scope = SharedTasksScope.Server, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(task("t-1", "ch-1")), summaryCounts = emptyMap()))
        }
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds))

        // Direct publishSnapshot (e.g. offline hydration or synthetic fixture) is not a live network load.
        store.publishSnapshot(
            serverId = "srv-1",
            scope = SharedTasksScope.Channel(channelId),
            snapshot = TaskSnapshot(tasks = listOf(task("t-1", "ch-1")), summaryCounts = emptyMap()),
        )
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds))
    }

    @Test
    fun dropListDropServerAndClearOwnerInvalidateFreshness() = runTest {
        val timeSource = TestTimeSource()
        val store = SharedTasksDataStore(scope = backgroundScope, timeSource = timeSource)
        val ch1 = ChannelId("ch-1")
        val ch2 = ChannelId("ch-2")

        store.loadSnapshot("srv-1", SharedTasksScope.Channel(ch1), forceRefresh = true) {
            DataResult.Empty(EmptyReason.NoTasks)
        }
        store.loadSnapshot("srv-1", SharedTasksScope.Channel(ch2), forceRefresh = true) {
            DataResult.Empty(EmptyReason.NoTasks)
        }
        assertTrue(store.isExactChannelSnapshotFresh("srv-1", ch1, 60.seconds))
        assertTrue(store.isExactChannelSnapshotFresh("srv-1", ch2, 60.seconds))

        store.dropList("srv-1", SharedTasksScope.Channel(ch1))
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", ch1, 60.seconds))
        assertTrue(store.isExactChannelSnapshotFresh("srv-1", ch2, 60.seconds))

        store.dropServer("srv-1")
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", ch2, 60.seconds))

        store.loadSnapshot("srv-1", SharedTasksScope.Channel(ch1), forceRefresh = true) {
            DataResult.Empty(EmptyReason.NoTasks)
        }
        assertTrue(store.isExactChannelSnapshotFresh("srv-1", ch1, 60.seconds))
        store.dropChannelTasksForSync("srv-1", ch1.value)
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", ch1, 60.seconds))

        store.loadSnapshot("srv-1", SharedTasksScope.Channel(ch1), forceRefresh = true) {
            DataResult.Empty(EmptyReason.NoTasks)
        }
        assertTrue(store.isExactChannelSnapshotFresh("srv-1", ch1, 60.seconds))
        store.clearOwnerData()
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", ch1, 60.seconds))
    }

    @Test
    fun canonicalConflictBypassesFreshnessWindow() = runTest {
        val timeSource = TestTimeSource()
        val store = SharedTasksDataStore(scope = backgroundScope, timeSource = timeSource)
        val channelId = ChannelId("ch-1")

        store.loadSnapshot("srv-1", SharedTasksScope.Channel(channelId), forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(task("t-1", "ch-1", revision = 2L, title = "Original")), summaryCounts = emptyMap()))
        }
        assertTrue(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds))

        // Equal revision with different canonical title triggers canonical conflict -> needsCanonicalRefetch == true.
        store.upsertTask("srv-1", task("t-1", "ch-1", revision = 2L, title = "Conflicting"))
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds))
    }

    @Test
    fun ownerBoundStoreFailsClosedWhenOwnerIdentityMismatches() = runTest {
        val timeSource = TestTimeSource()
        var currentOwner = "env:user-a"
        val store =
            SharedTasksDataStore(
                scope = backgroundScope,
                ownerIdentityProvider = { currentOwner },
                timeSource = timeSource,
            )
        val channelId = ChannelId("ch-1")

        store.loadSnapshot("srv-1", SharedTasksScope.Channel(channelId), forceRefresh = true) {
            DataResult.Empty(EmptyReason.NoTasks)
        }
        assertTrue(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds, expectedOwnerIdentity = "env:user-a"))
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds, expectedOwnerIdentity = "env:user-b"))
        assertFalse(store.isExactChannelSnapshotFresh("srv-1", channelId, 60.seconds, expectedOwnerIdentity = null))
    }
}
