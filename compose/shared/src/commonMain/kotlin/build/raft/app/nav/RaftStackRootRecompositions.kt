package build.raft.app.nav

/**
 * How often the stack's root page (the app shell) recomposed, for `mobile.frames.nav_transition`
 * (#proj-mobile:#603): the Android frame probe reads both counters at a transition's start and end
 * and reports the difference, so production shows whether the shell under a push still rebuilds
 * itself during the slide. [shellBody]: the ready shell's root body (RaftAppShellReadyContent);
 * [shellTab]: a shell tab's content page (RaftAppShellChildTabPageContent). One increment per
 * recomposition from a SideEffect, on the main thread only; no allocation.
 */
object RaftStackRootRecompositions {
    var shellBody: Long = 0L
        private set
    var shellTab: Long = 0L
        private set

    fun onShellBodyComposed() {
        shellBody++
    }

    fun onShellTabComposed() {
        shellTab++
    }
}
