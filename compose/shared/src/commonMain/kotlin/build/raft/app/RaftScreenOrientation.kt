package build.raft.app

import androidx.compose.runtime.Composable
import build.raft.app.compat.json.JSONObject

/**
 * What a page asked for with `RaftHost.emit("viewport:orientation", { orientation })`
 * (#proj-workspace:#512): [Landscape] locks the screen to landscape, [Auto] gives it back to the
 * app's own rule (portrait on a phone held upright, the sensor otherwise).
 */
internal enum class RaftViewportOrientation { Auto, Landscape }

/** `{ orientation: "landscape" }` is [RaftViewportOrientation.Landscape]; anything else is Auto. */
internal fun raftDecodeViewportOrientation(payload: JSONObject): RaftViewportOrientation =
    if (payload.optString("orientation", "").trim() == "landscape") {
        RaftViewportOrientation.Landscape
    } else {
        RaftViewportOrientation.Auto
    }

/** A phone: not desktop, not an iPad / the iPad app on a Mac, not an Android tablet or foldable. */
internal fun raftPlatformIsPhone(): Boolean = !raftPlatformIsDesktop() && !raftPlatformLargeScreenPossible()

/**
 * `window.RaftHost.capabilities` of the Artifact viewer: `viewport:orientation` and
 * `navigation:back-intercept`, and only on a phone (a tablet or desktop window has room enough and
 * rotates on its own). Empty: the viewer installs no bridge at all
 * ([raftArtifactViewerHostEventsEnabled]).
 */
internal fun raftArtifactViewerHostCapabilities(isPhone: Boolean): List<String> =
    if (isPhone) {
        listOf(RAFT_HOST_CAPABILITY_VIEWPORT_ORIENTATION, RAFT_HOST_CAPABILITY_BACK_INTERCEPT)
    } else {
        emptyList()
    }

/** The viewer's bridge exists only when it advertises something it handles. */
internal fun raftArtifactViewerHostEventsEnabled(capabilities: List<String>): Boolean = capabilities.isNotEmpty()

/** The only kinds the Artifact viewer accepts from its page ([RaftWebViewEvents.acceptedHostKinds]). */
internal val RAFT_ARTIFACT_VIEWER_ACCEPTED_HOST_KINDS: Set<String> =
    setOf(RAFT_HOST_EVENT_VIEWPORT_ORIENTATION, RAFT_HOST_EVENT_BACK_INTERCEPT, RAFT_HOST_EVENT_BACK_RESULT)

/**
 * Applies a landscape lock to the screen this composition is on: Android sets the Activity's
 * `requestedOrientation` (`SENSOR_LANDSCAPE`, back to what it was on unlock); iOS asks the scene
 * for landscape and the app delegate's `supportedInterfaceOrientationsFor` reports landscape only
 * for the viewer (nothing presented over it) until unlock, then the app's own set; desktop does
 * nothing.
 */
internal fun interface RaftLandscapeLockApplier {
    fun apply(landscape: Boolean)
}

@Composable
internal expect fun rememberRaftLandscapeLockApplier(): RaftLandscapeLockApplier

/**
 * Process-wide landscape holders: the screen is locked while at least one owner holds it, so two
 * viewers (one covering the other, or one leaving as the next arrives) never undo each other.
 * The applier runs only when the screen's state changes.
 */
internal object RaftLandscapeLock {
    private val holders = LinkedHashSet<Any>()

    val locked: Boolean
        get() = holders.isNotEmpty()

    fun set(owner: Any, landscape: Boolean, applier: RaftLandscapeLockApplier) {
        val before = holders.isNotEmpty()
        if (landscape) holders.add(owner) else holders.remove(owner)
        val after = holders.isNotEmpty()
        if (before != after) applier.apply(after)
    }

    internal fun resetForTest() {
        holders.clear()
    }
}

/**
 * The Artifact viewer's orientation (#proj-workspace:#512). Landscape holds only while all of:
 * the host advertised the capability ([supported]), the page asked for landscape in its current
 * document, and the viewer page is on screen. So the lock always ends when:
 * - the page sends `auto` (or anything not `landscape`),
 * - the WebView starts or commits another document (a reload, Desktop Mode, a navigation),
 *   fails a load, or its content process dies ([onDocumentReset]): the new document asks again,
 * - the viewer's page disappears ([onPageShownChanged]: another page covers it, or its host
 *   lifecycle leaves RESUMED), coming back if it is shown again,
 * - the viewer leaves composition or is popped ([dispose]).
 */
internal class RaftArtifactViewerOrientationState(
    private val supported: Boolean,
    private val lock: (landscape: Boolean) -> Unit,
) {
    var requested: RaftViewportOrientation = RaftViewportOrientation.Auto
        private set
    private var shown = true
    private var disposed = false

    /** Whether this viewer currently holds the landscape lock. */
    var holdsLandscape: Boolean = false
        private set

    /** A host message from the page; true when it was the orientation request. */
    fun onHostMessage(kind: String, payload: JSONObject): Boolean {
        if (kind != RAFT_HOST_EVENT_VIEWPORT_ORIENTATION) return false
        if (!supported || disposed) return true
        requested = raftDecodeViewportOrientation(payload)
        sync()
        return true
    }

    fun onDocumentReset() {
        requested = RaftViewportOrientation.Auto
        sync()
    }

    fun onPageShownChanged(shown: Boolean) {
        this.shown = shown
        sync()
    }

    fun dispose() {
        disposed = true
        requested = RaftViewportOrientation.Auto
        sync()
    }

    private fun sync() {
        val want = supported && !disposed && shown && requested == RaftViewportOrientation.Landscape
        if (want == holdsLandscape) return
        holdsLandscape = want
        lock(want)
    }
}
