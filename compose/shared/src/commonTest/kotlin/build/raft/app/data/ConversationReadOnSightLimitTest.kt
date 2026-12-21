package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** #wg-mobile-sync:#582: how far a channel read on sight may be read while its page misses messages. */
class ConversationReadOnSightLimitTest {
    private val registry = ConversationReadOnSight()

    @Test
    fun theLimitFollowsThePageThatReadsTheChannel() {
        var missedAfter: Long? = 10L
        registry.show("page", "channel-1") { missedAfter }

        assertEquals(10L, registry.readThrough("channel-1"))
        assertNull(registry.readThrough("channel-2"))

        missedAfter = null
        assertNull(registry.readThrough("channel-1"), "the missed messages are there")
    }

    @Test
    fun aPageThatMissesNothingReadsForTheOthers() {
        registry.show("page", "channel-1") { 10L }
        registry.show("window", "channel-1") { 12L }
        assertEquals(12L, registry.readThrough("channel-1"))

        registry.show("window", "channel-1")
        assertNull(registry.readThrough("channel-1"))
    }

    @Test
    fun aPageThatLeftKeepsItsLimitUntilTheChannelIsReadAgain() {
        var missedAfter: Long? = 10L
        val left = mutableListOf<Pair<String, Long?>>()
        registry.addLeftListener { channelId -> left += channelId to registry.readThrough(channelId) }
        registry.show("page", "channel-1") { missedAfter }

        registry.hide("page")
        missedAfter = null
        assertEquals(listOf<Pair<String, Long?>>("channel-1" to 10L), left)
        assertEquals(10L, registry.readThrough("channel-1"))

        registry.show("page", "channel-1") { missedAfter }
        assertNull(registry.readThrough("channel-1"))
        registry.hide("page")
        assertNull(registry.readThrough("channel-1"), "it left with nothing missed")
    }
}
