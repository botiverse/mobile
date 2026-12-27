package build.raft.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerType
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftPressSurface
import build.raft.designsystem.components.raftIsSecondaryClickEvent
import build.raft.designsystem.components.raftPressOverlayColor
import build.raft.designsystem.components.raftStateOverlayColors
import build.raft.designsystem.haptics.RaftHapticRole
import build.raft.designsystem.haptics.RaftHaptics
import build.raft.designsystem.haptics.play
import build.raft.designsystem.tokens.RaftUiThemeColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `Modifier.raftClickable`'s on-media press and haptic roles (#proj-mobile:#539). */
class RaftClickableOptionsTest {
    @Test
    fun onMediaPressLightensTheSameInLightAndDark() {
        listOf(RaftUiThemeColors.RaftLight, RaftUiThemeColors.RaftDark).forEach { colors ->
            val press = raftPressOverlayColor(RaftPressSurface.OnMedia, colors)
            assertEquals(Color.White.copy(alpha = 0.1f), press, "10% white whatever the theme")
            val overlay = raftStateOverlayColors(RaftHoverTier.Medium, RaftPressSurface.OnMedia, colors)
            assertEquals(press, overlay.press)
            assertEquals(press, overlay.hover, "the medium tier hovers as it presses")
        }
        // Paper still darkens with ink.
        val paper = raftPressOverlayColor(RaftPressSurface.Paper, RaftUiThemeColors.RaftLight)
        assertTrue(paper.red < 0.5f && paper.alpha > 0f)
    }

    @Test
    fun eachRolePlaysItsKindAndNonePlaysNothing() {
        val played = mutableListOf<String>()
        val haptics =
            object : RaftHaptics {
                override fun longPress() {
                    played += "longPress"
                }

                override fun threshold() {
                    played += "threshold"
                }

                override fun tick() {
                    played += "tick"
                }

                override fun result(success: Boolean) {
                    played += "result($success)"
                }
            }
        RaftHapticRole.entries.forEach { haptics.play(it) }
        assertEquals(listOf("longPress", "threshold", "tick", "result(true)", "result(false)"), played)
    }

    @Test
    fun secondaryClickPredicateMatchesMouseAndStylusPressOnly() {
        assertTrue(raftIsSecondaryClickEvent(PointerType.Mouse, secondaryButtonPressed = true, pressStarted = true))
        assertTrue(raftIsSecondaryClickEvent(PointerType.Stylus, secondaryButtonPressed = true, pressStarted = true))
        assertFalse(raftIsSecondaryClickEvent(PointerType.Touch, secondaryButtonPressed = true, pressStarted = true))
        assertFalse(raftIsSecondaryClickEvent(PointerType.Mouse, secondaryButtonPressed = false, pressStarted = true))
        assertFalse(raftIsSecondaryClickEvent(PointerType.Mouse, secondaryButtonPressed = true, pressStarted = false))
    }
}
