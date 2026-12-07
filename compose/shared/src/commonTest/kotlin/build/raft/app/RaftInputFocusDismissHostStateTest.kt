package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RaftInputFocusDismissHostStateTest {
    @Test
    fun focusGenerationAdvancesOnEachFocusAcquisitionSoSlowDragsCannotWedge() {
        val state = RaftInputFocusDismissHostState(registry = RaftInputFocusOwnerRegistry())
        assertEquals(0, state.focusGeneration)
        assertFalse(state.shouldDismissOnScroll())

        state.onFocusChanged(true)
        assertEquals(1, state.focusGeneration)
        // Without an active pointer drag (e.g. programmatic BringIntoView), scroll must not dismiss.
        assertFalse(state.shouldDismissOnScroll())

        // Active user pointer drag allows scroll dismissal.
        state.setActivePointerDrag(true)
        assertTrue(state.shouldDismissOnScroll())

        // Duplicate true notifications keep the same generation.
        state.onFocusChanged(true)
        assertEquals(1, state.focusGeneration)

        // Scroll dismiss clears the local focused flag until focus is re-acquired.
        state.markScrollDismissed()
        assertFalse(state.shouldDismissOnScroll())

        // Re-acquiring focus increments generation even if a slow drag never triggered onPreFling.
        state.onFocusChanged(true)
        assertEquals(2, state.focusGeneration)
        assertTrue(state.shouldDismissOnScroll())
    }

    @Test
    fun focusedInnerHostIsolatesOuterHostFromDismissingOnScroll() {
        val outer = RaftInputFocusDismissHostState(registry = RaftInputFocusOwnerRegistry())
        val innerHostToken = Any()

        outer.onFocusChanged(true)
        outer.setActivePointerDrag(true)
        assertTrue(outer.shouldDismissOnScroll())

        // An inner host (e.g. ThreadPage with dismissOnScroll = false) holds focus: outer must not dismiss.
        outer.setInnerHostFocused(innerHostToken, true)
        assertFalse(outer.shouldDismissOnScroll())

        // Once the inner host loses focus or disposes, outer host dismissal resumes normally.
        outer.setInnerHostFocused(innerHostToken, false)
        assertTrue(outer.shouldDismissOnScroll())
    }

    @Test
    fun pointerDownInsideFocusedInputOrProgrammaticBringIntoViewSuppressesScrollDismissal() {
        val state = RaftInputFocusDismissHostState(registry = RaftInputFocusOwnerRegistry())
        state.onFocusChanged(true)
        state.setActivePointerDrag(true)
        assertTrue(state.shouldDismissOnScroll())

        // Drag started inside focused textarea or retained interaction region: preserve focus.
        state.setPointerDownPreservesFocus(true)
        assertFalse(state.shouldDismissOnScroll())

        // Gesture ended: normal scroll dismissal resumes on next user drag.
        state.setPointerDownPreservesFocus(false)
        assertTrue(state.shouldDismissOnScroll())

        // Programmatic BringIntoView (which Compose Foundation dispatches as UserInput) never dismisses.
        state.beginProgrammaticBringIntoView()
        assertFalse(state.shouldDismissOnScroll())
        state.endProgrammaticBringIntoView()
        assertTrue(state.shouldDismissOnScroll())

        // Lifting pointer suppresses non-pointer programmatic scrolls.
        state.setActivePointerDrag(false)
        assertFalse(state.shouldDismissOnScroll())
    }
}
