package build.raft.app

import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageListKeyRegistry
import build.raft.app.thread.ThreadMessageListKeys
import build.raft.app.thread.messageListItemKey
import build.raft.app.thread.threadDuplicateRandomIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * #proj-mobile:#601: a message keeps its LazyColumn key across copies that carry different fields.
 * Before, the key was derived from the copy alone (randomId when present, else id), so a resume
 * row (no randomId) replaced by the network page's copy (with it) changed key in place: the row was
 * disposed and composed again, and a screen of them read as a full-viewport content replace.
 */
class ThreadMessageListKeyRegistryTest {
    @Test
    fun resumeRowsReplacedByNetworkCopiesWithRandomIdKeepTheirKeys() {
        val registry = ThreadMessageListKeyRegistry()
        // sync:resume rows: the server's resume select has no randomId column.
        val resumed = (1..6).map { message("m$it", randomId = null) }
        val first = registry.keysFor(resumed)
        // The network page: the same messages, now with their randomIds.
        val network = (1..6).map { message("m$it", randomId = "rid-$it") }

        val second = registry.keysFor(network)

        assertEquals(first.all(), second.all())
        assertEquals((1..6).map { "thread-page:m$it" }, second.all())
        assertEquals(6, second.heldKeyRows)
        // Precondition: keyed by the copy alone, every row would have changed key.
        val dup = network.threadDuplicateRandomIds()
        network.forEachIndexed { i, m -> assertNotEquals(first.keyAt(i), m.messageListItemKey(dup)) }
    }

    @Test
    fun rowsFirstShownWithRandomIdKeepTheirKeyWhenACopyArrivesWithout() {
        val registry = ThreadMessageListKeyRegistry()
        val first = registry.keysFor(listOf(message("m1", "rid-1"), message("m2", "rid-2")))
        val second = registry.keysFor(listOf(message("m1", null), message("m2", null), message("m3", null)))

        assertEquals(listOf("thread-page:random:rid-1", "thread-page:random:rid-2"), first.all())
        assertEquals(listOf("thread-page:random:rid-1", "thread-page:random:rid-2", "thread-page:m3"), second.all())
        assertEquals(mapOf("thread-page:random:rid-1" to "m1", "thread-page:random:rid-2" to "m2", "thread-page:m3" to "m3"), second.messageIdByKey)
    }

    @Test
    fun pendingRowReplacedByItsServerEchoKeepsThePendingKey() {
        val registry = ThreadMessageListKeyRegistry()
        val pending = registry.keysFor(listOf(message("m1", "rid-1"), message("local-send-t-1", "rid-send")))
        val echoed = registry.keysFor(listOf(message("m1", "rid-1"), message("m2", "rid-send")))

        assertEquals(pending.all(), echoed.all())
        assertEquals("thread-page:random:rid-send", echoed.keyAt(1))
        assertEquals("m2", echoed.messageIdByKey["thread-page:random:rid-send"])
    }

    @Test
    fun pendingRowBesideItsEchoGetsDistinctKeysAndTheEchoKeepsItsKeyAfterwards() {
        val registry = ThreadMessageListKeyRegistry()
        registry.keysFor(listOf(message("local-send-t-1", "rid-send")))
        val both = registry.keysFor(listOf(message("local-send-t-1", "rid-send"), message("m2", "rid-send")))
        val echoOnly = registry.keysFor(listOf(message("m2", "rid-send")))

        // The pending row keeps its key; the echo, whose randomId is shared, takes its id.
        assertEquals(listOf("thread-page:random:rid-send", "thread-page:m2"), both.all())
        assertEquals(both.keyAt(1), echoOnly.keyAt(0))
    }

    @Test
    fun keysStayUniqueWhenARememberedKeyIsAlreadyTaken() {
        val registry = ThreadMessageListKeyRegistry()
        // m1 shown with rid-x; later m1 lost its randomId and m9 carries rid-x.
        registry.keysFor(listOf(message("m1", "rid-x")))
        val keys = registry.keysFor(listOf(message("m1", null), message("m9", "rid-x")))

        assertEquals("thread-page:random:rid-x", keys.keyAt(0))
        assertEquals(2, keys.all().toSet().size)
        assertEquals("m9", keys.messageIdByKey[keys.keyAt(1)])
    }

    @Test
    fun aFreshListUsesTheDefaultKeys() {
        val messages = listOf(message("m1", "rid-1"), message("m2", null))
        val keys = ThreadMessageListKeyRegistry().keysFor(messages)
        val dup = messages.threadDuplicateRandomIds()
        assertEquals(messages.map { it.messageListItemKey(dup) }, keys.all())
        assertEquals(0, keys.heldKeyRows)
    }

    @Test
    fun evictionKeepsTheRegistryBounded() {
        val registry = ThreadMessageListKeyRegistry(maxAliases = 4)
        registry.keysFor(listOf(message("a", null)))
        registry.keysFor((1..4).map { message("n$it", null) })
        // "a" was evicted: a copy with a randomId now takes its default key.
        assertEquals("thread-page:random:rid-a", registry.keysFor(listOf(message("a", "rid-a"))).keyAt(0))
    }

    private fun ThreadMessageListKeys.all(): List<String> = (0 until size).map(::keyAt)

    private fun message(id: String, randomId: String?): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "u1",
            authorName = "Artin",
            body = "body $id",
            randomId = randomId,
        )
}
