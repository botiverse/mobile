package build.raft.app.thread

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Test-only recomposition counter hook for `ThreadImeFrameRecompositionTest` (`#proj-mobile:#460`).
 *
 * Default is `null`: production never provides it, so `.current` is a single static-local null read
 * with zero allocations, zero snapshot reads, and zero `SideEffect` registrations.
 */
internal class ThreadImeFrameRecompositionProbe {
    var appShellSurfaceRecompositions: Int = 0
        private set
    val pageContentRecompositions: MutableMap<String, Int> = linkedMapOf()
    val messagesListRecompositions: MutableMap<String, Int> = linkedMapOf()
    val messageCardRecompositions: MutableMap<String, Int> = linkedMapOf()
    val composerInsetEffectRecompositions: MutableMap<String, Int> = linkedMapOf()

    fun onAppShellSurfaceComposition() {
        appShellSurfaceRecompositions += 1
    }

    fun onPageContentComposition(threadInstanceKey: String) {
        pageContentRecompositions[threadInstanceKey] =
            (pageContentRecompositions[threadInstanceKey] ?: 0) + 1
    }

    fun onMessagesListComposition(threadInstanceKey: String) {
        messagesListRecompositions[threadInstanceKey] =
            (messagesListRecompositions[threadInstanceKey] ?: 0) + 1
    }

    fun onMessageCardComposition(messageId: String) {
        messageCardRecompositions[messageId] =
            (messageCardRecompositions[messageId] ?: 0) + 1
    }

    fun onComposerInsetEffectComposition(threadInstanceKey: String) {
        composerInsetEffectRecompositions[threadInstanceKey] =
            (composerInsetEffectRecompositions[threadInstanceKey] ?: 0) + 1
    }

    fun reset() {
        appShellSurfaceRecompositions = 0
        pageContentRecompositions.clear()
        messagesListRecompositions.clear()
        messageCardRecompositions.clear()
        composerInsetEffectRecompositions.clear()
    }
}

internal val LocalThreadImeFrameRecompositionProbe =
    staticCompositionLocalOf<ThreadImeFrameRecompositionProbe?> { null }
