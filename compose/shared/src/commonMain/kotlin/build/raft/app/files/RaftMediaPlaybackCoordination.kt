package build.raft.app

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Process-wide single-active coordinator for audio and video playback (web `oneMediaAtATime.ts`,
 * slock #19204): when any inline audio, inline video, or file-preview player starts playing, any
 * other currently playing audio or video player in the app is paused. Voice calls do not
 * participate.
 *
 * All displaced `onPause` callbacks run outside the internal lock so re-entrant `release()` calls
 * from native pause listeners are deadlock-free.
 */
class RaftActiveMediaPlaybackCoordinator {
    private val lock = SynchronizedObject()
    private var nextToken = 0L
    private var activeToken: Long? = null
    private var activeOnPause: (() -> Unit)? = null

    fun newToken(): Long = synchronized(lock) { ++nextToken }

    /**
     * Claims sole active media playback for [token], pausing whichever player was active before.
     * Re-acquiring with the same [token] updates [onPause] without pausing itself.
     */
    fun acquire(token: Long, onPause: () -> Unit) {
        val displacedPause =
            synchronized(lock) {
                val previous = if (activeToken != null && activeToken != token) activeOnPause else null
                activeToken = token
                activeOnPause = onPause
                previous
            }
        if (displacedPause != null) {
            runCatching { displacedPause() }
        }
    }

    /** Releases active playback ownership if [token] is still the active player. */
    fun release(token: Long) {
        synchronized(lock) {
            if (activeToken == token) {
                activeToken = null
                activeOnPause = null
            }
        }
    }

    internal fun activeTokenForTest(): Long? = synchronized(lock) { activeToken }

    internal fun clearForTest() {
        synchronized(lock) {
            activeToken = null
            activeOnPause = null
        }
    }
}

internal val RaftProcessActiveMediaPlaybackCoordinator = RaftActiveMediaPlaybackCoordinator()

internal data class RaftInlineVideoHandoffState(
    val attachmentId: String,
    val positionMs: Int,
    val wasPlaying: Boolean,
)

/**
 * Coordinates seamless playback handoff between an inline video card in a thread and the
 * full-screen file preview page (web `videoHandoff.ts`, slock #19153):
 * - Opening the preview from an inline video's Eye button records `(attachmentId, positionMs,
 *   wasPlaying)` and pauses the inline video. A repeated tap while the preview is still opening
 *   preserves the original `wasPlaying` intent instead of losing autoplay after the first tap
 *   paused the inline player.
 * - Opening the preview from elsewhere (Files tab, another card, etc.) does not call [handOff],
 *   so [takeHandoff] returns null and the preview opens at 0, paused.
 * - When the preview mounts for that `attachmentId`, it consumes the pending handoff once, seeks
 *   to `positionMs`, and plays only if `wasPlaying`.
 * - When the preview closes (including before the preview media finishes loading), it hands its
 *   latest position (or the handed-off position if none was observed yet) back to the inline card,
 *   which seeks there paused — both while staying mounted (desktop/tablet) and across route
 *   unmount/remount (phones).
 */
internal class RaftInlineVideoHandoffCoordinator(
    private val maxPendingReturns: Int = 16,
) {
    private val lock = SynchronizedObject()
    private var pendingHandoff: RaftInlineVideoHandoffState? = null
    private val pendingReturns = LinkedHashMap<String, Int>()
    private val returnListeners = LinkedHashMap<String, MutableList<(Int) -> Unit>>()

    /** Records a pending handoff from an inline video into the file preview. */
    fun handOff(attachmentId: String, positionMs: Int, wasPlaying: Boolean) {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return
        val safePositionMs = positionMs.coerceAtLeast(0)
        synchronized(lock) {
            val existing = pendingHandoff
            val effectiveWasPlaying =
                if (existing != null && existing.attachmentId == cleanId) {
                    existing.wasPlaying || wasPlaying
                } else {
                    wasPlaying
                }
            val effectivePositionMs =
                if (existing != null && existing.attachmentId == cleanId && safePositionMs == 0 && existing.positionMs > 0) {
                    existing.positionMs
                } else {
                    safePositionMs
                }
            pendingHandoff =
                RaftInlineVideoHandoffState(
                    attachmentId = cleanId,
                    positionMs = effectivePositionMs,
                    wasPlaying = effectiveWasPlaying,
                )
            pendingReturns.remove(cleanId)
        }
    }

    /**
     * Consumes and returns the pending handoff when it matches [attachmentId]; returns null
     * without disturbing another attachment's handoff otherwise.
     */
    fun takeHandoff(attachmentId: String): RaftInlineVideoHandoffState? {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return null
        return synchronized(lock) {
            val current = pendingHandoff
            if (current != null && current.attachmentId == cleanId) {
                pendingHandoff = null
                current
            } else {
                null
            }
        }
    }

    /** Drops an unconsumed pending handoff for [attachmentId] (e.g. failed or abandoned preview open). */
    fun dropHandoff(attachmentId: String) {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return
        synchronized(lock) {
            if (pendingHandoff?.attachmentId == cleanId) {
                pendingHandoff = null
            }
        }
    }

    /**
     * Hands the preview's closing position back to the inline video for [attachmentId].
     * Delivers immediately to mounted inline listeners outside the lock, or buffers the position
     * for the inline card to apply when it remounts.
     */
    fun returnToInline(attachmentId: String, positionMs: Int) {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return
        val safePositionMs = positionMs.coerceAtLeast(0)
        val listeners: List<(Int) -> Unit> =
            synchronized(lock) {
                val active = returnListeners[cleanId]?.toList().orEmpty()
                if (active.isEmpty()) {
                    pendingReturns.remove(cleanId)
                    pendingReturns[cleanId] = safePositionMs
                    while (pendingReturns.size > maxPendingReturns) {
                        val oldestKey = pendingReturns.keys.firstOrNull() ?: break
                        pendingReturns.remove(oldestKey)
                    }
                } else {
                    pendingReturns.remove(cleanId)
                }
                active
            }
        listeners.forEach { listener -> runCatching { listener(safePositionMs) } }
    }

    /**
     * Registers a live return listener for a mounted inline video and immediately delivers any
     * buffered return position stored while the card was unmounted.
     */
    fun registerInlineReturnListener(
        attachmentId: String,
        onReturn: (positionMs: Int) -> Unit,
    ): () -> Unit {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return {}
        val pendingPosition: Int? =
            synchronized(lock) {
                returnListeners.getOrPut(cleanId) { mutableListOf() }.add(onReturn)
                pendingReturns.remove(cleanId)
            }
        if (pendingPosition != null) {
            runCatching { onReturn(pendingPosition) }
        }
        return {
            synchronized(lock) {
                val list = returnListeners[cleanId]
                if (list != null) {
                    list.remove(onReturn)
                    if (list.isEmpty()) returnListeners.remove(cleanId)
                }
            }
        }
    }

    /** Consumes any buffered return position for [attachmentId] without registering a listener. */
    fun takeReturnPosition(attachmentId: String): Int? {
        val cleanId = attachmentId.trim()
        if (cleanId.isEmpty()) return null
        return synchronized(lock) { pendingReturns.remove(cleanId) }
    }

    internal fun clearForTest() {
        synchronized(lock) {
            pendingHandoff = null
            pendingReturns.clear()
            returnListeners.clear()
        }
    }
}

internal val RaftProcessInlineVideoHandoff = RaftInlineVideoHandoffCoordinator()

/** CompositionLocal override for tests; production uses [RaftProcessInlineVideoHandoff]. */
internal val LocalRaftInlineVideoHandoff =
    staticCompositionLocalOf { RaftProcessInlineVideoHandoff }
