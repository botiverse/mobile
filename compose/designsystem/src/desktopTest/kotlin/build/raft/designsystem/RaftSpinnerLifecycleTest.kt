package build.raft.designsystem

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerStepMillis
import build.raft.designsystem.components.rememberRaftSpinnerStepState
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [RaftSpinner] pauses its 4-steps/sec tick loop while its [LocalLifecycleOwner] is below
 * [Lifecycle.State.STARTED] (activity ON_STOP or covered page) and resumes cleanly when STARTED.
 */
@OptIn(ExperimentalTestApi::class)
class RaftSpinnerLifecycleTest {
    private class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = initialState }
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun spinnerPausesInCreatedAndAdvancesInStarted() =
        runComposeUiTest {
            val owner = TestLifecycleOwner(Lifecycle.State.CREATED)
            lateinit var stepState: State<Int>
            mainClock.autoAdvance = false

            setContent {
                RaftTheme {
                    CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                        stepState = rememberRaftSpinnerStepState(stillStep = null)
                        RaftSpinner(contentDescription = "Busy")
                    }
                }
            }
            mainClock.advanceTimeByFrame()
            onNodeWithContentDescription("Busy").assertExists()
            assertEquals(0, stepState.value)

            // Lifecycle CREATED (ON_STOP / covered): advancing time does not tick the spinner.
            mainClock.advanceTimeBy(RaftSpinnerStepMillis.toLong() * 5)
            assertEquals(0, stepState.value, "spinner must stay paused while CREATED")

            // Lifecycle STARTED: advances clockwise at 4 steps/sec.
            runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(RaftSpinnerStepMillis.toLong())
            assertEquals(1, stepState.value, "spinner advances after one step interval in STARTED")
            mainClock.advanceTimeBy(RaftSpinnerStepMillis.toLong())
            assertEquals(2, stepState.value, "spinner advances to next step in STARTED")

            // Back to CREATED: freezes at the current step with zero further ticks.
            runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(RaftSpinnerStepMillis.toLong() * 6)
            assertEquals(2, stepState.value, "spinner must stay frozen after returning to CREATED")

            // Resumes cleanly on the next ON_START.
            runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(RaftSpinnerStepMillis.toLong())
            assertEquals(3, stepState.value, "spinner resumes advancing after returning to STARTED")
        }

    @Test
    fun stillStepAndLocalStillStepNeverStartAnimationLoop() =
        runComposeUiTest {
            val owner = TestLifecycleOwner(Lifecycle.State.STARTED)
            lateinit var directStill: State<Int>
            lateinit var localStill: State<Int>
            mainClock.autoAdvance = false

            setContent {
                RaftTheme {
                    CompositionLocalProvider(
                        LocalLifecycleOwner provides owner,
                        LocalRaftSpinnerStillStep provides 2,
                    ) {
                        directStill = rememberRaftSpinnerStepState(stillStep = 1)
                        localStill = rememberRaftSpinnerStepState(stillStep = LocalRaftSpinnerStillStep.current)
                        RaftSpinner(contentDescription = "Frozen")
                    }
                }
            }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeBy(RaftSpinnerStepMillis.toLong() * 5)
            onNodeWithContentDescription("Frozen").assertExists()
            assertEquals(0, directStill.value, "explicit stillStep never starts animation timer")
            assertEquals(0, localStill.value, "LocalRaftSpinnerStillStep never starts animation timer")
        }
}
