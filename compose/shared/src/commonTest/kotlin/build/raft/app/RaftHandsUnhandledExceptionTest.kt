package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RaftHandsUnhandledExceptionTest {
    @Test
    fun rootCauseIsTheInnermostCause() {
        val inner = IllegalStateException("inner")
        val middle = RuntimeException("middle", inner)
        val outer = IllegalArgumentException("outer", middle)

        assertSame(inner, raftUnhandledExceptionRootCause(outer))
        assertSame(inner, raftUnhandledExceptionRootCause(inner))
    }

    @Test
    fun rootCauseStopsAtTheDepthBound() {
        // A chain longer than the bound: the 16th link, not the innermost.
        val chain = ArrayList<Throwable>()
        var cause: Throwable? = null
        repeat(20) { index ->
            val next = RuntimeException("link $index", cause)
            chain += next
            cause = next
        }
        val outermost = chain.last()

        assertSame(chain[chain.size - RaftUnhandledExceptionCauseDepth], raftUnhandledExceptionRootCause(outermost))
    }

    @Test
    fun rootCauseOfACauseCycleTerminates() {
        val a = CyclicCause("a")
        val b = CyclicCause("b")
        a.next = b
        b.next = a

        // Alternates a, b, a, …: 16 links end on b.
        assertSame(b, raftUnhandledExceptionRootCause(a))
    }

    @Test
    fun libraryMessagesKeepTheirFixedText() {
        assertEquals(
            "LayoutNode should be attached to an owner",
            raftHandsUnhandledExceptionMessage("LayoutNode should be attached to an owner"),
        )
        assertEquals("Collection is empty.", raftHandsUnhandledExceptionMessage("Collection is empty."))
        assertEquals("Can't recompose", raftHandsUnhandledExceptionMessage("Can't recompose"))
    }

    @Test
    fun numbersAndIdsBecomePlaceholders() {
        assertEquals(
            "Index <n> out of bounds for length <n>",
            raftHandsUnhandledExceptionMessage("Index 5 out of bounds for length 3"),
        )
        assertEquals(
            "No thread <id> in server <id>",
            raftHandsUnhandledExceptionMessage("No thread 3f2b8c1e-4d5a-4b6c-9e8f-0a1b2c3d4e5f in server srv_42abc"),
        )
    }

    @Test
    fun quotedTextUrlsEmailsAndPathsAreDropped() {
        assertEquals(
            "Unknown channel <q> for <q>",
            raftHandsUnhandledExceptionMessage("Unknown channel \"secret plans\" for 'Alice Smith'"),
        )
        assertEquals(
            "Failed to open <url> for <email>",
            raftHandsUnhandledExceptionMessage("Failed to open https://example.com/u/alice?q=x for alice@example.com"),
        )
        assertEquals(
            "Cannot read <path>",
            raftHandsUnhandledExceptionMessage("Cannot read /var/mobile/Containers/Data/alice/notes.txt"),
        )
        // An unclosed quote drops the rest of the line.
        assertEquals("Bad input <q>", raftHandsUnhandledExceptionMessage("Bad input \"hello there, my name is"))
    }

    @Test
    fun valuesAfterALabelOrInBracketsAreDropped() {
        assertEquals(
            "Unexpected JSON token at offset <n>",
            raftHandsUnhandledExceptionMessage(
                "Unexpected JSON token at offset 12: Expected end of the object. JSON input: {\"text\":\"hi bob\"}"
            ),
        )
        assertEquals("Job was cancelled; job", raftHandsUnhandledExceptionMessage("Job was cancelled; job=StandaloneCoroutine{Cancelling}@1a2b"))
        assertEquals("Unexpected state <v>", raftHandsUnhandledExceptionMessage("Unexpected state [Draft(body=hello), Sent]"))
    }

    @Test
    fun nonAsciiTextIsDropped() {
        assertEquals("No member <text>", raftHandsUnhandledExceptionMessage("No member 张三"))
    }

    @Test
    fun onlyTheFirstLineIsKept() {
        assertEquals(
            "Vertically scrollable component was measured with an infinity maximum height constraints, which is disallowed.",
            raftHandsUnhandledExceptionMessage(
                "Vertically scrollable component was measured with an infinity maximum height constraints, which is disallowed.\n" +
                    "user text on a later line"
            ),
        )
    }

    @Test
    fun emptyMessagesAreNull() {
        assertNull(raftHandsUnhandledExceptionMessage(null))
        assertNull(raftHandsUnhandledExceptionMessage(""))
        assertNull(raftHandsUnhandledExceptionMessage("  \n "))
        assertNull(raftHandsUnhandledExceptionMessage("=value"))
    }

    @Test
    fun longMessagesAreClipped() {
        val message = raftHandsUnhandledExceptionMessage("word ".repeat(100))!!
        assertTrue(message.length <= RaftHandsUnhandledExceptionMessageMaxChars)
        assertTrue(message.endsWith("…"))
    }

    private class CyclicCause(message: String) : RuntimeException(message) {
        var next: Throwable? = null
        override val cause: Throwable? get() = next
    }
}
