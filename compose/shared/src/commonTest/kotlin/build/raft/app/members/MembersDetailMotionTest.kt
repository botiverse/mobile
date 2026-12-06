package build.raft.app.members

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.SharedAgentPanelTabOrderCache
import build.raft.app.data.SharedAgentPanelTabOrderStore
import kotlin.test.Test
import kotlin.test.assertEquals

class MembersDetailMotionTest {
    @Test
    fun memberDetailMotionDeferredCountCapsInMotionAndShowsAllWhenSettled() {
        assertEquals(0, memberDetailMotionDeferredCount(totalCount = 0, motionSettled = false, inMotionCap = 6))
        assertEquals(3, memberDetailMotionDeferredCount(totalCount = 3, motionSettled = false, inMotionCap = 6))
        assertEquals(6, memberDetailMotionDeferredCount(totalCount = 42, motionSettled = false, inMotionCap = 6))
        assertEquals(42, memberDetailMotionDeferredCount(totalCount = 42, motionSettled = true, inMotionCap = 6))
    }

    @OptIn(RaftCoreInternalApi::class)
    @Test
    fun sharedAgentPanelTabOrderStoreCachesPersistedReadsInMemoryAndRefreshesOnWrite() {
        var readCalls = 0
        var persisted: List<String>? = listOf("profile", "activity")
        val cache =
            object : SharedAgentPanelTabOrderCache {
                override fun readOrder(serverId: String): List<String>? {
                    readCalls += 1
                    return persisted
                }

                override fun writeOrder(serverId: String, order: List<String>) {
                    persisted = order
                }
            }
        val store = SharedAgentPanelTabOrderStore(cache = cache)

        assertEquals(listOf("profile", "activity"), store.knownOrderFor("srv-1"))
        assertEquals(listOf("profile", "activity"), store.knownOrderFor("srv-1"))
        assertEquals(1, readCalls, "repeated knownOrderFor calls must hit in-memory cache instead of disk")

        store.applyLoaded("srv-1", listOf("activity", "profile"))
        assertEquals(listOf("activity", "profile"), store.knownOrderFor("srv-1"))
        assertEquals(1, readCalls)
    }
}
