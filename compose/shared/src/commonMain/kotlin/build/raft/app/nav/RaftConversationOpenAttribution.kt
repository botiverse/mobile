package build.raft.app.nav

import kotlinx.atomicfu.atomic

/**
 * What a conversation page did inside one stack transition, for `mobile.frames.nav_transition`
 * (#proj-mobile:#269): the Android frame probe opens a window at the transition's start
 * ([beginWindow]), stamps its first frame ([markFirstFrame]) and reads [snapshot] when it ends, so
 * production can tell whether a slow push came from data landing after the first frame, from the
 * reply-summary rebaseline, or from the message list recomposing.
 *
 * - The first time the message list composes with messages in the window ([onMessageListComposed]),
 *   in ms from the transition's start (the navigate call), the same origin as `first_frame_ms`.
 * - The SyncCore reply rebaseline commits that ran in the window ([recordReplyRebaseline]): their
 *   total duration and whether any ran on the main thread.
 * - How often the message list recomposed after the first frame.
 *
 * Off (no clock installed, as on iOS and in tests) every hook is one atomic read. The clock is the
 * probe's (`System.nanoTime`), so stamps are comparable with its transition start.
 */
object RaftConversationOpenAttribution {
    /** Installed by the Android probe; null keeps every hook a no-op. */
    @kotlin.concurrent.Volatile
    var clockNanos: (() -> Long)? = null

    private val windowOpen = atomic(false)
    private val firstFrameNanos = atomic(-1L)
    private val firstListMessagesNanos = atomic(-1L)
    private val listRecompositions = atomic(0L)
    private val listRecompositionsAtFirstFrame = atomic(-1L)
    private val rebaselineNanos = atomic(0L)
    private val rebaselineCount = atomic(0)
    private val rebaselineOnMain = atomic(false)

    /** A transition started: forget the previous window. */
    fun beginWindow() {
        if (clockNanos == null) return
        firstFrameNanos.value = -1L
        firstListMessagesNanos.value = -1L
        listRecompositionsAtFirstFrame.value = -1L
        rebaselineNanos.value = 0L
        rebaselineCount.value = 0
        rebaselineOnMain.value = false
        windowOpen.value = true
    }

    /** The transition's first frame, on the probe's clock. */
    fun markFirstFrame(frameNanos: Long) {
        if (!windowOpen.value) return
        if (firstFrameNanos.compareAndSet(-1L, frameNanos)) {
            listRecompositionsAtFirstFrame.value = listRecompositions.value
        }
    }

    /** The conversation message list composed (main thread, from a SideEffect). */
    fun onMessageListComposed(messageCount: Int) {
        val clock = clockNanos ?: return
        listRecompositions.incrementAndGet()
        if (windowOpen.value && messageCount > 0 && firstListMessagesNanos.value < 0L) {
            firstListMessagesNanos.compareAndSet(-1L, clock())
        }
    }

    /** One SyncCore reply rebaseline commit took [durationNanos]; [onMain]: it ran on the main thread. */
    fun recordReplyRebaseline(durationNanos: Long, onMain: Boolean) {
        if (!windowOpen.value) return
        rebaselineNanos.addAndGet(durationNanos.coerceAtLeast(0L))
        rebaselineCount.incrementAndGet()
        if (onMain) rebaselineOnMain.value = true
    }

    /** True while a window is open (a rebaseline only needs timing then). */
    fun isTiming(): Boolean = windowOpen.value

    /** Closes the window and returns what it saw; [startNanos]: the transition's start on the same clock. */
    fun endWindow(startNanos: Long): Snapshot? {
        if (!windowOpen.compareAndSet(true, false)) return null
        val listAt = firstListMessagesNanos.value
        val recompAtFirstFrame = listRecompositionsAtFirstFrame.value
        return Snapshot(
            firstListMessagesMs =
                if (listAt >= 0L) (listAt - startNanos).coerceAtLeast(0L) / 1_000_000L else null,
            replyRebaselineMs = rebaselineCount.value.takeIf { it > 0 }?.let { rebaselineNanos.value / 1_000_000L },
            replyRebaselineCount = rebaselineCount.value,
            replyRebaselineOnMain = rebaselineCount.value.takeIf { it > 0 }?.let { rebaselineOnMain.value },
            listRecompositionsAfterFirstFrame =
                if (recompAtFirstFrame >= 0L) (listRecompositions.value - recompAtFirstFrame).coerceAtLeast(0L) else null,
        )
    }

    data class Snapshot(
        /** First list composition with messages, ms from the transition's start; null when none in the window. */
        val firstListMessagesMs: Long?,
        /** Total SyncCore reply rebaseline commit time in the window; null when none ran. */
        val replyRebaselineMs: Long?,
        val replyRebaselineCount: Int,
        /** Whether any of those commits ran on the main thread; null when none ran. */
        val replyRebaselineOnMain: Boolean?,
        /** Message-list recompositions from the first frame to the end; null without a first frame. */
        val listRecompositionsAfterFirstFrame: Long?,
    )
}
