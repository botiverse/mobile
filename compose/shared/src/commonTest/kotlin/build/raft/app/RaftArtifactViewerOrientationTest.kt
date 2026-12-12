package build.raft.app

import build.raft.app.compat.json.JSONObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #proj-workspace:#512: the Artifact viewer's native landscape on request (RaftHost `viewport:orientation`). */
class RaftArtifactViewerOrientationTest {
    private val webOrigin = "https://app.raft.build"
    private val viewerUrl = "https://app.raft.build/embed/artifacts/pt_abc"

    @AfterTest
    fun reset() {
        RaftLandscapeLock.resetForTest()
    }

    // ---- decode / allowlist ---------------------------------------------------------------------

    @Test
    fun sharedAllowlistAcceptsViewportOrientation() {
        val decoded = raftDecodeWebViewHostMessage("""{"kind":"viewport:orientation","payload":{"orientation":"landscape"}}""")
        assertEquals(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, decoded?.first)
        assertEquals("landscape", decoded?.second?.optString("orientation"))
    }

    @Test
    fun viewerAllowlistDropsEveryOtherKind() {
        val viewer = RAFT_ARTIFACT_VIEWER_ACCEPTED_HOST_KINDS
        assertEquals(setOf("viewport:orientation", "navigation:back-intercept", "navigation:back-result"), viewer)
        for (kind in listOf("close", "ready", "auth-required", "integration-unavailable", "session:logout", "feedback")) {
            assertNull(
                raftDecodeWebViewHostMessage("""{"kind":"$kind","payload":{}}""", viewer),
                "the viewer must drop $kind",
            )
        }
        assertEquals(
            RAFT_HOST_EVENT_VIEWPORT_ORIENTATION,
            raftDecodeWebViewHostMessage("""{"kind":"viewport:orientation","payload":{"orientation":"auto"}}""", viewer)?.first,
        )
    }

    @Test
    fun otherHostsKeepTheSharedAllowlist() {
        // null = the shared allowlist, unchanged for settings standalone, account deletion, ...
        for (kind in listOf("ready", "close", "auth-required", "integration-unavailable", "session:logout")) {
            assertEquals(kind, raftDecodeWebViewHostMessage("""{"kind":"$kind","payload":{}}""")?.first)
        }
        assertNull(raftDecodeWebViewHostMessage("""{"kind":"arbitrary_eval","payload":{}}"""))
    }

    @Test
    fun eventsWithViewerAllowlistDispatchOnlyOrientation() {
        val events = RaftWebViewEvents()
        val received = mutableListOf<String>()
        events.onHostMessage = { kind, _ -> received += kind }
        events.acceptedHostKinds = RAFT_ARTIFACT_VIEWER_ACCEPTED_HOST_KINDS
        events.dispatchHostMessage("""{"kind":"close","payload":{}}""")
        events.dispatchHostMessage("""{"kind":"session:logout","payload":{}}""")
        events.dispatchHostMessage("""{"kind":"viewport:orientation","payload":{"orientation":"landscape"}}""")
        assertEquals(listOf("viewport:orientation"), received)
    }

    @Test
    fun orientationPayloadOtherThanLandscapeIsAuto() {
        assertEquals(RaftViewportOrientation.Landscape, raftDecodeViewportOrientation(JSONObject("""{"orientation":"landscape"}""")))
        assertEquals(RaftViewportOrientation.Auto, raftDecodeViewportOrientation(JSONObject("""{"orientation":"auto"}""")))
        assertEquals(RaftViewportOrientation.Auto, raftDecodeViewportOrientation(JSONObject("""{"orientation":"portrait"}""")))
        assertEquals(RaftViewportOrientation.Auto, raftDecodeViewportOrientation(JSONObject("""{"orientation":"LANDSCAPE"}""")))
        assertEquals(RaftViewportOrientation.Auto, raftDecodeViewportOrientation(JSONObject("""{"orientation":1}""")))
        assertEquals(RaftViewportOrientation.Auto, raftDecodeViewportOrientation(JSONObject("{}")))
    }

    // ---- sender rule (main frame, document origin, origin lock) ----------------------------------

    @Test
    fun bridgeAcceptsOnlyTheTopLevelDocumentOfTheWebOrigin() {
        assertTrue(raftHostBridgeAcceptsSender(true, webOrigin, viewerUrl, webOrigin))
        assertTrue(raftHostBridgeAcceptsSender(true, "https://app.raft.build:443", viewerUrl, webOrigin))
        // The Artifact content frame (its own domain), as a sub-frame or even claiming main frame.
        assertFalse(raftHostBridgeAcceptsSender(false, "https://pt-abc.raftusercontent.com", viewerUrl, webOrigin))
        assertFalse(raftHostBridgeAcceptsSender(true, "https://pt-abc.raftusercontent.com", viewerUrl, webOrigin))
        // A same-origin sub-frame.
        assertFalse(raftHostBridgeAcceptsSender(false, webOrigin, viewerUrl, webOrigin))
        // Other origins, schemes, ports; opaque / missing origins.
        assertFalse(raftHostBridgeAcceptsSender(true, "https://evil.example", viewerUrl, webOrigin))
        assertFalse(raftHostBridgeAcceptsSender(true, "http://app.raft.build", viewerUrl, webOrigin))
        assertFalse(raftHostBridgeAcceptsSender(true, "https://app.raft.build:8443", viewerUrl, webOrigin))
        assertFalse(raftHostBridgeAcceptsSender(true, "null", viewerUrl, webOrigin))
        assertFalse(raftHostBridgeAcceptsSender(true, null, viewerUrl, webOrigin))
        // A document on another origin than the lock gets nothing, even from its own main frame.
        assertFalse(raftHostBridgeAcceptsSender(true, "https://other.raft.build", "https://other.raft.build/x", webOrigin))
        // No lock (settings hosts): the loaded document's origin.
        assertTrue(raftHostBridgeAcceptsSender(true, webOrigin, viewerUrl, null))
    }

    // ---- capabilities per form factor -----------------------------------------------------------

    @Test
    fun viewerAdvertisesOrientationOnPhonesOnly() {
        assertEquals(listOf("viewport:orientation", "navigation:back-intercept"), raftArtifactViewerHostCapabilities(isPhone = true))
        assertTrue(raftArtifactViewerHostEventsEnabled(raftArtifactViewerHostCapabilities(isPhone = true)))
        // Tablets, foldables, iPad, Mac, desktop: no capability, and no bridge at all (Rule 3).
        assertEquals(emptyList(), raftArtifactViewerHostCapabilities(isPhone = false))
        assertFalse(raftArtifactViewerHostEventsEnabled(raftArtifactViewerHostCapabilities(isPhone = false)))
    }

    @Test
    fun viewerConfigCarriesTheBridgeOnlyWithCapabilities() {
        val scope = RaftArtifactViewerScope(webOrigin = webOrigin, environmentId = "env", accountId = "u1", serverId = "s1")
        val tablet = raftArtifactViewerWebViewConfig(viewerUrl, scope, "")
        assertFalse(tablet.hostEventsEnabled)
        val phone = raftArtifactViewerWebViewConfig(viewerUrl, scope, "", hostCapabilities = raftArtifactViewerHostCapabilities(true))
        assertTrue(phone.hostEventsEnabled)
        assertEquals(listOf("viewport:orientation", "navigation:back-intercept"), phone.hostCapabilities)
        assertEquals(webOrigin, phone.mainFrameOrigin)
    }

    @Test
    fun otherHostsKeepTheDefaultCapabilities() {
        assertEquals(listOf("raft-feedback-v1"), RAFT_HOST_DEFAULT_CAPABILITIES)
        val config =
            RaftWebViewConfig(
                url = "https://app.raft.build/settings",
                allowScripts = true,
                allowNavigation = false,
                domStorageEnabled = true,
                useWideViewPort = false,
                cacheEnabled = false,
                ephemeral = false,
                injectedJavaScript = "",
                allowedNavigationSchemes = emptySet(),
                hostEventsEnabled = true,
            )
        assertEquals(listOf("raft-feedback-v1"), config.hostCapabilities)
        // The web-container shim keeps its exact literal for them.
        assertTrue(RAFT_LEGACY_HOST_SHIM_SCRIPT.contains("Object.freeze(['raft-feedback-v1'])"))
        assertTrue(raftLegacyHostShimScript(listOf("viewport:orientation")).contains("Object.freeze(['viewport:orientation'])"))
    }

    @Test
    fun capabilitiesLiteralCannotBreakOut() {
        assertEquals("['raft-feedback-v1','viewport:orientation']", raftHostCapabilitiesJsArray(listOf("raft-feedback-v1", "viewport:orientation")))
        assertEquals("[]", raftHostCapabilitiesJsArray(emptyList()))
        assertEquals("['ok']", raftHostCapabilitiesJsArray(listOf("ok", "x'];alert(1);//", "", "é", "ok")))
    }

    // ---- viewer state: landscape is always given back ---------------------------------------------

    private class Recorder {
        val calls = mutableListOf<Boolean>()
        val applier = RaftLandscapeLockApplier { calls += it }
    }

    private fun viewer(recorder: Recorder, supported: Boolean = true): RaftArtifactViewerOrientationState {
        val owner = Any()
        return RaftArtifactViewerOrientationState(supported) { landscape -> RaftLandscapeLock.set(owner, landscape, recorder.applier) }
    }

    private val landscape = JSONObject("""{"orientation":"landscape"}""")
    private val auto = JSONObject("""{"orientation":"auto"}""")

    @Test
    fun landscapeThenDisposeRestoresAuto() {
        val recorder = Recorder()
        val state = viewer(recorder)
        assertTrue(state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape))
        assertEquals(listOf(true), recorder.calls)
        assertTrue(RaftLandscapeLock.locked)
        state.dispose()
        assertEquals(listOf(true, false), recorder.calls)
        assertFalse(RaftLandscapeLock.locked)
        // A late message after dispose never locks again.
        state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape)
        assertEquals(listOf(true, false), recorder.calls)
    }

    @Test
    fun reloadOrNewDocumentRestoresAuto() {
        val recorder = Recorder()
        val state = viewer(recorder)
        state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape)
        state.onDocumentReset() // reload / navigation / commit / load failure
        assertEquals(listOf(true, false), recorder.calls)
        assertEquals(RaftViewportOrientation.Auto, state.requested)
        // The new document asks again.
        state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape)
        assertEquals(listOf(true, false, true), recorder.calls)
    }

    @Test
    fun autoMessageAndRepeatsApplyOnlyOnChange() {
        val recorder = Recorder()
        val state = viewer(recorder)
        state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape)
        state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape)
        state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, auto)
        state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, JSONObject("""{"orientation":"sideways"}"""))
        assertEquals(listOf(true, false), recorder.calls)
    }

    @Test
    fun coveredPageGivesLandscapeBackAndTakesItAgainWhenShown() {
        val recorder = Recorder()
        val state = viewer(recorder)
        state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape)
        state.onPageShownChanged(false)
        assertFalse(RaftLandscapeLock.locked)
        state.onPageShownChanged(true)
        assertTrue(RaftLandscapeLock.locked)
        state.dispose()
        assertEquals(listOf(true, false, true, false), recorder.calls)
    }

    @Test
    fun unsupportedHostIgnoresTheRequest() {
        val recorder = Recorder()
        val state = viewer(recorder, supported = false)
        assertTrue(state.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape))
        assertFalse(state.onHostMessage("close", JSONObject("{}")))
        assertEquals(emptyList(), recorder.calls)
    }

    @Test
    fun twoViewersNeverUndoEachOther() {
        val recorder = Recorder()
        val first = viewer(recorder)
        val second = viewer(recorder)
        first.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape)
        second.onHostMessage(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, landscape)
        first.dispose()
        assertTrue(RaftLandscapeLock.locked)
        second.dispose()
        assertFalse(RaftLandscapeLock.locked)
        assertEquals(listOf(true, false), recorder.calls)
    }
}
