package build.raft.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/** How finely a [RaftTimecode] reads a time (raft-ui `Timecode` `precision`). */
enum class RaftTimecodePrecision {
    /** `m:ss.mmm` (`h:mm:ss.mmm` from an hour): the video bar's default. */
    Milliseconds,

    /** `m:ss` (`h:mm:ss` from an hour): the audio bar. */
    Seconds,
}

/**
 * raft-ui `Timecode` (`Timecode`, `TimecodeCurrent`, `TimecodeDuration`): a time in a media file,
 * in mono figures that don't shift as they change.
 * https://raft-design.botiverse.build/packages/ui/src/components/timecode/timecode
 *
 * One line that never wraps (`whitespace-pre`), Space Mono `mono-meta` with tabular figures: the
 * current time ([currentMs]) in [color] (by default the surrounding ink), then, when [durationMs]
 * is given, ` / ` and the length in `foreground-hint` (`0:47 / 3:12`). Pass `null` while the
 * length is unknown, or to hide it as the video bar does under 640px; the audio bar always shows
 * it once known (design/patterns/audio.md). The text is read as written; a screen reader gets the
 * same `0:47 / 3:12` as the Scrubber's value ([raftTimecodeLabel]).
 */
@Composable
fun RaftTimecode(
    currentMs: Long,
    durationMs: Long?,
    modifier: Modifier = Modifier,
    precision: RaftTimecodePrecision = RaftTimecodePrecision.Milliseconds,
    color: Color = RaftTheme.colors.foreground,
) {
    val hint = RaftTheme.colors.foregroundHint
    val text =
        remember(currentMs, durationMs, precision, hint) {
            buildAnnotatedString {
                append(raftFormatTimecode(currentMs, precision))
                if (durationMs != null) {
                    withStyle(SpanStyle(color = hint)) {
                        append(" / ")
                        append(raftFormatTimecode(durationMs, precision))
                    }
                }
            }
        }
    RaftText(
        text = text,
        modifier = modifier,
        style = RaftTheme.typography.monoMeta.copy(fontFeatureSettings = "tnum"),
        color = color,
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * raft-ui `formatTimecode`: a time in milliseconds as people read it, `m:ss.mmm` (`h:mm:ss.mmm`
 * from an hour) or `m:ss` with [RaftTimecodePrecision.Seconds]. A negative time reads as 0.
 */
fun raftFormatTimecode(ms: Long, precision: RaftTimecodePrecision = RaftTimecodePrecision.Milliseconds): String {
    val total = ms.coerceAtLeast(0L)
    val millis = total % 1000L
    val totalSeconds = total / 1000L
    val s = totalSeconds % 60L
    val m = (totalSeconds / 60L) % 60L
    val h = totalSeconds / 3600L
    val ss = s.toString().padStart(2, '0')
    val clock = if (h > 0L) "$h:${m.toString().padStart(2, '0')}:$ss" else "$m:$ss"
    return when (precision) {
        RaftTimecodePrecision.Seconds -> clock
        RaftTimecodePrecision.Milliseconds -> "$clock.${millis.toString().padStart(3, '0')}"
    }
}

/** The [RaftTimecode]'s text, `0:47 / 3:12`, for a Scrubber's value or a screen reader. */
fun raftTimecodeLabel(
    currentMs: Long,
    durationMs: Long,
    precision: RaftTimecodePrecision = RaftTimecodePrecision.Seconds,
): String = "${raftFormatTimecode(currentMs, precision)} / ${raftFormatTimecode(durationMs, precision)}"
