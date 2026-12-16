package build.raft.designsystem.vcase

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.LocalRaftFocusedPreview
import build.raft.designsystem.components.RaftScrubber
import build.raft.designsystem.components.RaftTimecode
import build.raft.designsystem.components.RaftTimecodePrecision
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import dev.vcase.VCase

/**
 * [RaftScrubber] (raft-ui Scrubber, no markers) on the audio bar's `fill-muted` well: at the start,
 * part played with a buffered range ahead, at the end, focused (the ring round the thumb), and
 * disabled while the length is unknown (no thumb).
 */
@VCase("ds.scrubber.gallery")
@Composable
fun ScrubberGallery() {
    Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Caption("Start")
        Well { RaftScrubber(positionMs = 0L, durationMs = 192_000L, onValueCommitted = {}) }
        Caption("Played 0:47, buffered to 1:40")
        Well { RaftScrubber(positionMs = 47_000L, durationMs = 192_000L, bufferedMs = 100_000L, onValueCommitted = {}) }
        Caption("End")
        Well { RaftScrubber(positionMs = 192_000L, durationMs = 192_000L, bufferedMs = 192_000L, onValueCommitted = {}) }
        Caption("Focused")
        Well {
            CompositionLocalProvider(LocalRaftFocusedPreview provides true) {
                RaftScrubber(positionMs = 96_000L, durationMs = 192_000L, onValueCommitted = {})
            }
        }
        Caption("Length unknown (disabled)")
        Well { RaftScrubber(positionMs = 0L, durationMs = 0L, onValueCommitted = {}) }
    }
}

/**
 * [RaftTimecode] (raft-ui Timecode): seconds with the length in the hint colour (the audio bar),
 * the length not yet known, from an hour, and milliseconds (the video bar's default).
 */
@VCase("ds.timecode.gallery")
@Composable
fun TimecodeGallery() {
    Column(Modifier.width(240.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Caption("Seconds")
        Well { RaftTimecode(currentMs = 47_000L, durationMs = 192_000L, precision = RaftTimecodePrecision.Seconds) }
        Caption("Length unknown")
        Well { RaftTimecode(currentMs = 0L, durationMs = null, precision = RaftTimecodePrecision.Seconds) }
        Caption("From an hour")
        Well { RaftTimecode(currentMs = 3_723_000L, durationMs = 7_384_000L, precision = RaftTimecodePrecision.Seconds) }
        Caption("Milliseconds")
        Well { RaftTimecode(currentMs = 42_567L, durationMs = 192_000L) }
    }
}

@Composable
private fun Well(content: @Composable () -> Unit) {
    Column(
        Modifier
            .background(RaftTheme.colors.layerCard)
            .padding(8.dp)
            .background(RaftTheme.colors.fillMuted, RoundedCornerShape(RaftRadius.Control))
            .padding(horizontal = 12.dp, vertical = 12.dp),
    ) { content() }
}
