package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftScrubber
import build.raft.designsystem.components.RaftTimecodePrecision
import build.raft.designsystem.components.raftFormatTimecode
import build.raft.designsystem.components.raftScrubberFraction
import build.raft.designsystem.components.raftTimecodeLabel
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** RaftScrubber (keys: 5s, Shift 10s, Home / End; tap seeks; disabled with no length) and the Timecode formats. */
@OptIn(ExperimentalTestApi::class)
class RaftScrubberTest {
    private fun host(direction: LayoutDirection = LayoutDirection.Ltr, content: @Composable () -> Unit): @Composable () -> Unit = {
        RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Box(Modifier.width(320.dp)) { content() }
            }
        }
    }

    @Test
    fun keysMoveFiveSecondsShiftTenAndHomeEndGoToTheEnds() = runComposeUiTest {
        var position by mutableStateOf(60_000L)
        setContent(
            host {
                RaftScrubber(
                    positionMs = position,
                    durationMs = 192_000L,
                    onValueCommitted = { position = it },
                    contentDescription = "Seek audio memo.m4a",
                    stateDescription = raftTimecodeLabel(position, 192_000L),
                )
            },
        )
        val scrubber = scrubberNode()
        scrubber.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "1:00 / 3:12"))
        scrubber.requestFocus()
        scrubber.performKeyInput { pressKey(Key.DirectionRight) }
        assertEquals(65_000L, position, "→ moves 5s")
        scrubber.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionLeft) } }
        assertEquals(55_000L, position, "Shift ← moves 10s")
        scrubber.performKeyInput { pressKey(Key.MoveEnd) }
        assertEquals(192_000L, position, "End")
        scrubber.performKeyInput { pressKey(Key.DirectionRight) }
        assertEquals(192_000L, position, "→ stops at the end")
        scrubber.performKeyInput { pressKey(Key.MoveHome) }
        assertEquals(0L, position, "Home")
    }

    @Test
    fun aTapSeeksThereAndRightToLeftTheLeftEdgeIsTheEnd() {
        for (direction in LayoutDirection.entries) {
            runComposeUiTest {
                var position by mutableStateOf(30_000L)
                setContent(host(direction) { RaftScrubber(positionMs = position, durationMs = 100_000L, onValueCommitted = { position = it }) })
                scrubberNode().performTouchInput { click(Offset(0f, center.y)) }
                assertEquals(if (direction == LayoutDirection.Rtl) 100_000L else 0L, position, "$direction: tap at the left edge")
            }
        }
    }

    @Test
    fun anUnknownLengthIsDisabled() = runComposeUiTest {
        setContent(host { RaftScrubber(positionMs = 0L, durationMs = 0L, onValueCommitted = {}) })
        scrubberNode().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled))
    }

    @Test
    fun theWholeWidthMapsToTheLength() {
        assertEquals(0f, raftScrubberFraction(0f, 200f))
        assertEquals(0.5f, raftScrubberFraction(100f, 200f))
        assertEquals(1f, raftScrubberFraction(200f, 200f))
        assertEquals(0f, raftScrubberFraction(-40f, 200f))
        assertEquals(1f, raftScrubberFraction(240f, 200f))
        assertEquals(1f, raftScrubberFraction(0f, 200f, rtl = true))
        assertEquals(0f, raftScrubberFraction(1f, 0f))
    }

    @Test
    fun timecodeReadsAsRaftUiFormatsIt() {
        assertEquals("0:47", raftFormatTimecode(47_400L, RaftTimecodePrecision.Seconds))
        assertEquals("3:12", raftFormatTimecode(192_999L, RaftTimecodePrecision.Seconds))
        assertEquals("1:02:03", raftFormatTimecode(3_723_000L, RaftTimecodePrecision.Seconds))
        assertEquals("0:42.567", raftFormatTimecode(42_567L))
        assertEquals("0:00", raftFormatTimecode(-5L, RaftTimecodePrecision.Seconds))
        assertEquals("0:47 / 3:12", raftTimecodeLabel(47_000L, 192_000L))
    }

    private fun androidx.compose.ui.test.ComposeUiTest.scrubberNode() =
        onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
}
