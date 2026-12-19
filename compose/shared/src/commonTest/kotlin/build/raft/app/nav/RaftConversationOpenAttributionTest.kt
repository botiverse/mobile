package build.raft.app.nav

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RaftConversationOpenAttributionTest {
    private var now = 0L

    @AfterTest
    fun tearDown() {
        RaftConversationOpenAttribution.endWindow(0L)
        RaftConversationOpenAttribution.clockNanos = null
    }

    @Test
    fun reportsListArrivalFromNavigationStartRebaselineAndRecompositionsAfterFirstFrame() {
        RaftConversationOpenAttribution.clockNanos = { now }
        now = 1_000_000_000L
        val start = now
        RaftConversationOpenAttribution.beginWindow()
        RaftConversationOpenAttribution.onMessageListComposed(messageCount = 0) // shell before data
        now += 14_000_000L
        RaftConversationOpenAttribution.markFirstFrame(now)
        now += 216_000_000L
        RaftConversationOpenAttribution.onMessageListComposed(messageCount = 16)
        now += 40_000_000L
        RaftConversationOpenAttribution.onMessageListComposed(messageCount = 60)
        RaftConversationOpenAttribution.recordReplyRebaseline(durationNanos = 3_000_000L, onMain = false)
        RaftConversationOpenAttribution.recordReplyRebaseline(durationNanos = 5_500_000L, onMain = true)

        val snapshot = RaftConversationOpenAttribution.endWindow(start)!!

        assertEquals(230L, snapshot.firstListMessagesMs)
        assertEquals(8L, snapshot.replyRebaselineMs)
        assertEquals(2, snapshot.replyRebaselineCount)
        assertEquals(true, snapshot.replyRebaselineOnMain)
        assertEquals(2L, snapshot.listRecompositionsAfterFirstFrame)
        assertNull(RaftConversationOpenAttribution.endWindow(start), "a window reports once")
    }

    @Test
    fun omitsWhatTheWindowDidNotSee() {
        RaftConversationOpenAttribution.clockNanos = { now }
        RaftConversationOpenAttribution.beginWindow()
        val snapshot = RaftConversationOpenAttribution.endWindow(now)!!
        assertNull(snapshot.firstListMessagesMs)
        assertNull(snapshot.replyRebaselineMs)
        assertNull(snapshot.replyRebaselineOnMain)
        assertNull(snapshot.listRecompositionsAfterFirstFrame)
    }

    @Test
    fun noClockMeansNoWindow() {
        RaftConversationOpenAttribution.clockNanos = null
        RaftConversationOpenAttribution.beginWindow()
        RaftConversationOpenAttribution.onMessageListComposed(messageCount = 3)
        RaftConversationOpenAttribution.recordReplyRebaseline(durationNanos = 1L, onMain = true)
        assertNull(RaftConversationOpenAttribution.endWindow(0L))
    }
}
