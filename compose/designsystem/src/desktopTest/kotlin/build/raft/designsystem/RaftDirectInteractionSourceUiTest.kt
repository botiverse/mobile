package build.raft.designsystem

import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftDirectInteractionSource
import build.raft.designsystem.components.RaftPointerHoverInteraction
import build.raft.designsystem.components.RaftPressMinimumMillis
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftIsFocused
import build.raft.designsystem.components.raftIsHovered
import build.raft.designsystem.components.raftIsPressed
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class RaftDirectInteractionSourceUiTest {
    @Test
    fun raftIsPressedHoldsMinimumDurationCancelsImmediatelyAndLeavesBackingFlowUntouched() =
        runComposeUiTest {
            mainClock.autoAdvance = false
            val source = RaftDirectInteractionSource()
            var pressed = false
            setContent {
                RaftTheme {
                    pressed = raftIsPressed(source)
                }
            }
            mainClock.advanceTimeByFrame()
            assertFalse(pressed)
            assertFalse(source.hasBackingFlow)

            // Quick press + release holds pressed state for RaftPressMinimumMillis.
            val quickPress = PressInteraction.Press(Offset.Zero)
            source.tryEmit(quickPress)
            source.tryEmit(PressInteraction.Release(quickPress))
            mainClock.advanceTimeByFrame()
            assertTrue(pressed, "quick release must keep pressed visible during RaftPressMinimumMillis")

            mainClock.advanceTimeBy(RaftPressMinimumMillis + 50L)
            mainClock.advanceTimeByFrame()
            assertFalse(pressed, "pressed state must clear after RaftPressMinimumMillis")

            // Cancelled press clears immediately without waiting.
            val cancelledPress = PressInteraction.Press(Offset.Zero)
            source.tryEmit(cancelledPress)
            mainClock.advanceTimeByFrame()
            assertTrue(pressed)

            source.tryEmit(PressInteraction.Cancel(cancelledPress))
            mainClock.advanceTimeByFrame()
            assertFalse(pressed, "cancelled press must clear immediately")
            assertFalse(source.hasBackingFlow, "raftIsPressed must not allocate backing SharedFlow for RaftDirectInteractionSource")
        }

    @Test
    fun raftIsHoveredAndFocusedTrackDirectSourceWithoutBackingFlow() =
        runComposeUiTest {
            val source = RaftDirectInteractionSource()
            var hovered = false
            var focused = false
            setContent {
                RaftTheme {
                    hovered = raftIsHovered(source)
                    focused = raftIsFocused(source)
                }
            }
            waitForIdle()
            assertFalse(hovered)
            assertFalse(focused)
            assertFalse(source.hasBackingFlow)

            val enter = RaftPointerHoverInteraction.Enter()
            runOnIdle { source.tryEmit(enter) }
            waitForIdle()
            assertTrue(hovered)

            runOnIdle { source.tryEmit(RaftPointerHoverInteraction.Exit(enter)) }
            waitForIdle()
            assertFalse(hovered)

            val focus = FocusInteraction.Focus()
            runOnIdle { source.tryEmit(focus) }
            waitForIdle()
            assertTrue(focused)

            runOnIdle { source.tryEmit(FocusInteraction.Unfocus(focus)) }
            waitForIdle()
            assertFalse(focused)
            assertFalse(source.hasBackingFlow, "raftIsHovered/raftIsFocused must not allocate backing SharedFlow")
        }

    @Test
    fun raftClickableUsesDirectInteractionSourceAndSwitchesCleanlyToExternalSource() =
        runComposeUiTest {
            val direct = RaftDirectInteractionSource()
            val external = MutableInteractionSource()
            var activeSource: MutableInteractionSource by mutableStateOf(direct)
            var clicks = 0

            setContent {
                RaftTheme {
                    Box(
                        Modifier
                            .testTag("target")
                            .size(80.dp, 40.dp)
                            .raftClickable(
                                onClick = { clicks++ },
                                interactionSource = activeSource,
                            ),
                    )
                }
            }
            waitForIdle()
            assertFalse(direct.hasBackingFlow, "RaftClickableNode must subscribe directly without touching interactions flow")

            val target = onNodeWithTag("target")
            target.performTouchInput { click() }
            waitForIdle()
            assertEquals(1, clicks)
            assertFalse(direct.hasBackingFlow, "clicking RaftClickableNode with direct source must leave backing flow unallocated")

            val hover = RaftPointerHoverInteraction.Enter()
            val focus = FocusInteraction.Focus()
            runOnIdle {
                direct.tryEmit(hover)
                direct.tryEmit(focus)
                direct.tryEmit(RaftPointerHoverInteraction.Exit(hover))
                direct.tryEmit(FocusInteraction.Unfocus(focus))
            }
            waitForIdle()
            assertFalse(direct.hasBackingFlow)

            // Switching to an external MutableInteractionSource falls back cleanly to SharedFlow.collect.
            activeSource = external
            waitForIdle()
            target.performTouchInput { click() }
            waitForIdle()
            assertEquals(2, clicks)

            // Switching back to direct source keeps working and never touches direct's backing flow.
            activeSource = direct
            waitForIdle()
            target.performTouchInput { click() }
            waitForIdle()
            assertEquals(3, clicks)
            assertFalse(direct.hasBackingFlow)
        }
}
