package build.raft.app

import build.raft.app.data.activityItem
import build.raft.app.data.mentionActionItem
import build.raft.app.data.threadItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** #proj-mobile:#743: which Activity rows are loaded before a tap, and what for. */
class ActivityRowPrewarmMarkersTest {
    @Test
    fun aThreadIsLoadedReadOrUnread() {
        val read = assertNotNull(threadItem("thread-1").toActivityPrewarmMarker("server-1"))
        val unread = assertNotNull(threadItem("thread-1", unreadCount = 3).toActivityPrewarmMarker("server-1"))

        assertEquals("thread-1", read.key.threadChannelId)
        assertEquals(null, read.key.conversationSurfaceKind)
        assertEquals(read.key, unread.key)
    }

    @Test
    fun aChannelIsLoadedAtTheMessageItOpensAt() {
        val unread = assertNotNull(activityItem("channel-1", unreadCount = 2).toActivityPrewarmMarker("server-1"))
        val read = assertNotNull(activityItem("channel-1").toActivityPrewarmMarker("server-1"))

        assertEquals(RaftThreadSurfaceKind.Channel, unread.key.conversationSurfaceKind)
        assertEquals("first-channel-1", unread.key.anchorMessageId)
        assertEquals("last-channel-1", read.key.anchorMessageId)
    }

    @Test
    fun aRowThatOpensNoConversationOfItsOwnIsNotLoaded() {
        assertNull(mentionActionItem("resolution-1").toActivityPrewarmMarker("server-1"))
    }

    @Test
    fun unreadRowsTakeTheirPlaceBeforeReadOnes() {
        val read = List(ActivityVisiblePrewarmCap) { threadItem("read-$it") }
        val unread = listOf(threadItem("unread-1", unreadCount = 1), activityItem("unread-2", unreadCount = 2))

        val loaded = activityVisiblePrewarmMarkers(read + unread, "server-1").map { it.key.threadChannelId }

        assertEquals(listOf("unread-1", "unread-2"), loaded.take(2))
        assertEquals(read.take(ActivityVisiblePrewarmCap - 2).map { it.channelId.value }, loaded.drop(2))
    }

    @Test
    fun aTallListLoadsItsTopRowsOnly() {
        val rows = List(ActivityVisiblePrewarmCap + 5) { threadItem("thread-$it") }

        val loaded = activityVisiblePrewarmMarkers(rows, "server-1").map { it.key.threadChannelId }

        assertEquals(rows.take(ActivityVisiblePrewarmCap).map { it.channelId.value }, loaded)
    }

    @Test
    fun theSameRowOnAnotherServerIsAnotherLoad() {
        val row = threadItem("thread-1")

        assertEquals("server-1", row.toActivityPrewarmMarker("server-1")?.key?.serverId)
        assertEquals("server-2", row.toActivityPrewarmMarker("server-2")?.key?.serverId)
    }
}
