package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import build.raft.app.compat.json.JSONObject
import kotlin.random.Random
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** How long the viewer waits for `navigation:back-result` before it goes back itself. */
internal const val RAFT_ARTIFACT_VIEWER_BACK_RESULT_TIMEOUT_MILLIS = 1_000L

/** Top-window `CustomEvent` the host dispatches to ask the page to close its overlay (`detail: { id }`). */
internal const val RAFT_HOST_BACK_EVENT = "raft:host-back"

/** `navigation:back-intercept` payload: `{ active: true }` is on; anything else (missing, not a boolean) is off. */
internal fun raftDecodeBackIntercept(payload: JSONObject): Boolean = payload.opt("active") == true

/** `navigation:back-result` payload. */
internal data class RaftHostBackResult(val id: String, val handled: Boolean)

/**
 * `navigation:back-result` payload: null without a non-empty string `id`. `handled` counts only
 * as a boolean `true`; anything else means the page did not close anything.
 */
internal fun raftDecodeBackResult(payload: JSONObject): RaftHostBackResult? {
    val id = payload.opt("id") as? String ?: return null
    if (id.isEmpty()) return null
    return RaftHostBackResult(id, handled = payload.opt("handled") == true)
}

/**
 * Asks the page (its top-level document on [webOrigin] only) to close its open overlay:
 * `window.dispatchEvent(new CustomEvent("raft:host-back", { detail: { id } }))`.
 */
internal fun raftArtifactViewerHostBackScript(webOrigin: String, id: String): String {
    val event = Json.encodeToString(String.serializer(), RAFT_HOST_BACK_EVENT)
    val encodedId = Json.encodeToString(String.serializer(), id)
    return raftArtifactViewerGuardedScript(
        webOrigin,
        "window.dispatchEvent(new CustomEvent($event, { detail: { id: $encodedId } }));",
    )
}

/** Starts a one-shot timer; the returned function cancels it. */
internal fun interface RaftArtifactViewerBackTimer {
    fun start(millis: Long, onTimeout: () -> Unit): () -> Unit
}

/**
 * The Artifact viewer's Back while the page has an overlay open (#proj-workspace:#512,
 * `navigation:back-intercept` / `navigation:back-result`).
 *
 * - The page says `{ active: true }` while an overlay (a full-screen table, an image viewer) is
 *   open, `{ active: false }` once none is. Off, or not [supported]: Back does what it did before
 *   ([onBack] runs the given default at once) and the iOS back swipe stays the native pop.
 * - On: Back (Android back key or gesture, the bar's Back, the iOS back swipe) does not leave. The
 *   host dispatches `raft:host-back { id }` to the page and waits for `{ id, handled }`.
 *   `handled: true`: nothing more. `handled: false`, the page could not be asked, or no answer in
 *   [RAFT_ARTIFACT_VIEWER_BACK_RESULT_TIMEOUT_MILLIS]: the default Back runs.
 * - One question at a time: a Back while one is waiting is dropped (the answer comes within a
 *   second). An answer with another id (an old one, or one the host never sent) is ignored.
 * - A new document, a failed load, a dead renderer ([onDocumentReset]) or the body leaving
 *   ([detach]) turn it off and drop the question waiting, without a default Back: the page the
 *   user asked is gone.
 *
 * Owned by one body at a time ([attach]): an old body's late calls change nothing.
 */
internal class RaftArtifactViewerBackIntercept(
    private val supported: Boolean,
    private val timer: RaftArtifactViewerBackTimer,
    private val newId: () -> String,
    private val log: (String) -> Unit = {},
) {
    private var owner: Any? = null
    private var askPage: (id: String) -> Boolean = { false }
    private var pendingDefault: (() -> Unit)? = null
    private var cancelTimer: (() -> Unit)? = null

    /** Whether the page has an overlay open (Compose state: the iOS back swipe follows it). */
    var active: Boolean by mutableStateOf(false)
        private set

    /** The id of the `raft:host-back` waiting for its answer; null when none is. */
    var pendingId: String? = null
        private set

    fun attach(owner: Any) {
        this.owner = owner
        reset()
    }

    fun detach(owner: Any) {
        if (this.owner !== owner) return
        this.owner = null
        reset()
    }

    /** How [owner]'s body asks its page (false: the script could not run). */
    fun update(owner: Any, askPage: (id: String) -> Boolean) {
        if (this.owner !== owner) return
        this.askPage = askPage
    }

    /** A host message from [owner]'s page; true when it was one of the back kinds. */
    fun onHostMessage(owner: Any, kind: String, payload: JSONObject): Boolean {
        if (kind != RAFT_HOST_EVENT_BACK_INTERCEPT && kind != RAFT_HOST_EVENT_BACK_RESULT) return false
        if (!supported || this.owner !== owner) return true
        if (kind == RAFT_HOST_EVENT_BACK_INTERCEPT) {
            val next = raftDecodeBackIntercept(payload)
            if (next != active) log("artifact_viewer_back_intercept active=$next")
            active = next
            return true
        }
        val result = raftDecodeBackResult(payload) ?: return true
        if (result.id != pendingId) return true
        val default = pendingDefault
        clearPending()
        log("artifact_viewer_back_result handled=${result.handled}")
        if (!result.handled) default?.invoke()
        return true
    }

    /** [owner]'s document is gone (a new one, a failed load, a dead renderer). */
    fun onDocumentReset(owner: Any) {
        if (this.owner !== owner) return
        reset()
    }

    /** Back: asks the page while an overlay is open, else runs [defaultBack] at once. */
    fun onBack(defaultBack: () -> Unit) {
        if (!supported || owner == null || !active) {
            defaultBack()
            return
        }
        if (pendingId != null) return
        val id = newId()
        pendingId = id
        pendingDefault = defaultBack
        cancelTimer = timer.start(RAFT_ARTIFACT_VIEWER_BACK_RESULT_TIMEOUT_MILLIS) { onTimeout(id) }
        if (!askPage(id)) {
            log("artifact_viewer_back_ask failed")
            clearPending()
            defaultBack()
        }
    }

    /** Whether Back is the page's now (an overlay is open): the iOS back swipe then becomes one Back. */
    val takesBack: Boolean
        get() = supported && owner != null && active

    private fun onTimeout(id: String) {
        if (pendingId != id) return
        val default = pendingDefault
        clearPending()
        log("artifact_viewer_back_result timeout")
        default?.invoke()
    }

    private fun clearPending() {
        cancelTimer?.invoke()
        cancelTimer = null
        pendingId = null
        pendingDefault = null
    }

    private fun reset() {
        clearPending()
        active = false
        askPage = { false }
    }
}

/**
 * Ids for `raft:host-back`: a random prefix per viewer plus a counter, so an answer meant for an
 * earlier question (or another viewer) never matches the one waiting.
 */
internal fun raftArtifactViewerBackIdSource(random: Random = Random.Default): () -> String {
    val prefix = random.nextLong().toULong().toString(36)
    var next = 0
    return { "back-$prefix-${++next}" }
}
