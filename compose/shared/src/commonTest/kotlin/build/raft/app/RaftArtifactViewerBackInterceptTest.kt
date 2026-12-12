package build.raft.app

import build.raft.app.compat.json.JSONObject
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #proj-workspace:#512: Back while the Artifact page has an overlay open (`navigation:back-intercept` / `back-result`). */
class RaftArtifactViewerBackInterceptTest {
    private val webOrigin = "https://app.raft.build"

    private class FakeTimer : RaftArtifactViewerBackTimer {
        val started = mutableListOf<Long>()
        var onTimeout: (() -> Unit)? = null
        var cancelled = 0

        override fun start(millis: Long, onTimeout: () -> Unit): () -> Unit {
            started += millis
            this.onTimeout = onTimeout
            return {
                cancelled += 1
                this.onTimeout = null
            }
        }

        fun fire() {
            val action = onTimeout ?: return
            onTimeout = null
            action()
        }
    }

    private class Harness(supported: Boolean = true, askSucceeds: Boolean = true) {
        val timer = FakeTimer()
        val asked = mutableListOf<String>()
        var defaults = 0
        private var next = 0
        val owner = Any()
        val state =
            RaftArtifactViewerBackIntercept(
                supported = supported,
                timer = timer,
                newId = { "id-${++next}" },
            )

        init {
            state.attach(owner)
            state.update(owner) { id ->
                asked += id
                askSucceeds
            }
        }

        fun intercept(active: Boolean) =
            state.onHostMessage(owner, RAFT_HOST_EVENT_BACK_INTERCEPT, JSONObject("""{"active":$active}"""))

        fun result(id: String, handled: Boolean) =
            state.onHostMessage(owner, RAFT_HOST_EVENT_BACK_RESULT, JSONObject("""{"id":"$id","handled":$handled}"""))

        fun back() = state.onBack { defaults += 1 }
    }

    // ---- bridge parse ---------------------------------------------------------------------------

    @Test
    fun interceptPayloadIsOnOnlyForBooleanTrue() {
        assertTrue(raftDecodeBackIntercept(JSONObject("""{"active":true}""")))
        assertFalse(raftDecodeBackIntercept(JSONObject("""{"active":false}""")))
        assertFalse(raftDecodeBackIntercept(JSONObject("""{"active":"true"}""")))
        assertFalse(raftDecodeBackIntercept(JSONObject("""{"active":1}""")))
        assertFalse(raftDecodeBackIntercept(JSONObject("{}")))
    }

    @Test
    fun resultPayloadNeedsAStringId() {
        assertEquals(RaftHostBackResult("b-1", handled = true), raftDecodeBackResult(JSONObject("""{"id":"b-1","handled":true}""")))
        assertEquals(RaftHostBackResult("b-1", handled = false), raftDecodeBackResult(JSONObject("""{"id":"b-1","handled":false}""")))
        // handled counts only as a boolean true.
        assertEquals(RaftHostBackResult("b-1", handled = false), raftDecodeBackResult(JSONObject("""{"id":"b-1","handled":"true"}""")))
        assertEquals(RaftHostBackResult("b-1", handled = false), raftDecodeBackResult(JSONObject("""{"id":"b-1"}""")))
        assertNull(raftDecodeBackResult(JSONObject("""{"id":"","handled":true}""")))
        assertNull(raftDecodeBackResult(JSONObject("""{"id":7,"handled":true}""")))
        assertNull(raftDecodeBackResult(JSONObject("""{"handled":true}""")))
    }

    @Test
    fun bothBackKindsPassTheSharedAndViewerAllowlists() {
        val intercept = """{"kind":"navigation:back-intercept","payload":{"active":true}}"""
        val result = """{"kind":"navigation:back-result","payload":{"id":"b-1","handled":true}}"""
        assertEquals(RAFT_HOST_EVENT_BACK_INTERCEPT, raftDecodeWebViewHostMessage(intercept)?.first)
        assertEquals(RAFT_HOST_EVENT_BACK_RESULT, raftDecodeWebViewHostMessage(result)?.first)
        assertEquals(RAFT_HOST_EVENT_BACK_INTERCEPT, raftDecodeWebViewHostMessage(intercept, RAFT_ARTIFACT_VIEWER_ACCEPTED_HOST_KINDS)?.first)
        assertEquals(RAFT_HOST_EVENT_BACK_RESULT, raftDecodeWebViewHostMessage(result, RAFT_ARTIFACT_VIEWER_ACCEPTED_HOST_KINDS)?.first)
        // A host that keeps its own narrower list still drops them.
        assertNull(raftDecodeWebViewHostMessage(intercept, setOf(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION)))
    }

    @Test
    fun phonesAdvertiseBackInterceptAndOthersNothing() {
        assertTrue(RAFT_HOST_CAPABILITY_BACK_INTERCEPT in raftArtifactViewerHostCapabilities(isPhone = true))
        assertFalse(RAFT_HOST_CAPABILITY_BACK_INTERCEPT in raftArtifactViewerHostCapabilities(isPhone = false))
    }

    @Test
    fun hostBackScriptDispatchesTheEventOnTheWebOriginTopWindowOnly() {
        val script = raftArtifactViewerHostBackScript(webOrigin, "back-x-1")
        assertTrue("window.dispatchEvent(new CustomEvent(\"raft:host-back\", { detail: { id: \"back-x-1\" } }));" in script, script)
        assertTrue("window.top !== window" in script, script)
        assertTrue("\"$webOrigin\"" in script, script)
        // An id is a JSON string literal: nothing breaks out of it.
        assertTrue("\\\"" in raftArtifactViewerHostBackScript(webOrigin, "a\"b"))
    }

    @Test
    fun idsAreUniqueAndCarryARandomPrefix() {
        val a = raftArtifactViewerBackIdSource(Random(1))
        val b = raftArtifactViewerBackIdSource(Random(2))
        val first = a()
        assertNotEquals(first, a())
        assertNotEquals(first, b())
        assertTrue(first.startsWith("back-"))
    }

    // ---- state machine --------------------------------------------------------------------------

    @Test
    fun withNoOverlayBackIsTheDefaultAtOnce() {
        val h = Harness()
        assertFalse(h.state.takesBack)
        h.back()
        assertEquals(1, h.defaults)
        assertEquals(emptyList(), h.asked)
        assertTrue(h.timer.started.isEmpty())
    }

    @Test
    fun overlayOnThenOffFollowsThePage() {
        val h = Harness()
        assertTrue(h.intercept(true))
        assertTrue(h.state.active)
        assertTrue(h.state.takesBack)
        h.intercept(false)
        assertFalse(h.state.active)
        h.back()
        assertEquals(1, h.defaults)
        assertEquals(emptyList(), h.asked)
    }

    @Test
    fun backWithOverlayAsksThePageAndHandledTrueStays() {
        val h = Harness()
        h.intercept(true)
        h.back()
        assertEquals(listOf("id-1"), h.asked)
        assertEquals("id-1", h.state.pendingId)
        assertEquals(listOf(RAFT_ARTIFACT_VIEWER_BACK_RESULT_TIMEOUT_MILLIS), h.timer.started)
        assertTrue(h.result("id-1", handled = true))
        assertNull(h.state.pendingId)
        assertEquals(0, h.defaults)
        assertEquals(1, h.timer.cancelled)
        // The timer can no longer go back.
        h.timer.fire()
        assertEquals(0, h.defaults)
    }

    @Test
    fun handledFalseRunsTheDefaultBack() {
        val h = Harness()
        h.intercept(true)
        h.back()
        h.result("id-1", handled = false)
        assertEquals(1, h.defaults)
        assertNull(h.state.pendingId)
    }

    @Test
    fun noAnswerInOneSecondRunsTheDefaultBack() {
        val h = Harness()
        h.intercept(true)
        h.back()
        assertEquals(1_000L, h.timer.started.single())
        h.timer.fire()
        assertEquals(1, h.defaults)
        assertNull(h.state.pendingId)
        // A late answer changes nothing.
        h.result("id-1", handled = false)
        assertEquals(1, h.defaults)
    }

    @Test
    fun anAnswerWithAnotherIdIsIgnored() {
        val h = Harness()
        h.intercept(true)
        h.back()
        h.result("id-9", handled = false)
        h.result("id-9", handled = true)
        assertEquals("id-1", h.state.pendingId)
        assertEquals(0, h.defaults)
        h.result("id-1", handled = true)
        assertNull(h.state.pendingId)
        assertEquals(0, h.defaults)
    }

    @Test
    fun anAnswerWithNothingPendingIsIgnored() {
        val h = Harness()
        h.intercept(true)
        h.result("id-1", handled = false)
        assertEquals(0, h.defaults)
    }

    @Test
    fun aSecondBackWhileWaitingIsDropped() {
        val h = Harness()
        h.intercept(true)
        h.back()
        h.back()
        assertEquals(listOf("id-1"), h.asked)
        assertEquals(0, h.defaults)
        h.result("id-1", handled = true)
        // The next Back asks again with a new id.
        h.back()
        assertEquals(listOf("id-1", "id-2"), h.asked)
    }

    @Test
    fun aPageThatCannotBeAskedGetsTheDefaultBack() {
        val h = Harness(askSucceeds = false)
        h.intercept(true)
        h.back()
        assertEquals(1, h.defaults)
        assertNull(h.state.pendingId)
        assertEquals(1, h.timer.cancelled)
    }

    @Test
    fun withoutTheCapabilityEverythingIsTheDefault() {
        val h = Harness(supported = false)
        assertTrue(h.intercept(true))
        assertFalse(h.state.active)
        h.back()
        assertEquals(1, h.defaults)
        assertEquals(emptyList(), h.asked)
    }

    @Test
    fun documentResetTurnsItOffAndDropsTheWaitingBack() {
        val h = Harness()
        h.intercept(true)
        h.back()
        h.state.onDocumentReset(h.owner)
        assertFalse(h.state.active)
        assertNull(h.state.pendingId)
        h.timer.fire()
        h.result("id-1", handled = false)
        assertEquals(0, h.defaults)
        // The new document has not been wired yet: Back is the default.
        h.back()
        assertEquals(1, h.defaults)
    }

    @Test
    fun anOldBodyChangesNothingAfterANewOneAttaches() {
        val h = Harness()
        val newer = Any()
        h.state.attach(newer)
        assertTrue(h.intercept(true))
        assertFalse(h.state.active)
        h.state.onHostMessage(newer, RAFT_HOST_EVENT_BACK_INTERCEPT, JSONObject("""{"active":true}"""))
        assertTrue(h.state.active)
        h.state.onDocumentReset(h.owner)
        h.state.detach(h.owner)
        assertTrue(h.state.active)
        h.state.detach(newer)
        assertFalse(h.state.active)
        assertFalse(h.state.takesBack)
    }

    @Test
    fun otherKindsAreNotTheBackIntercepts() {
        val h = Harness()
        assertFalse(h.state.onHostMessage(h.owner, RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, JSONObject("""{"orientation":"landscape"}""")))
    }
}
