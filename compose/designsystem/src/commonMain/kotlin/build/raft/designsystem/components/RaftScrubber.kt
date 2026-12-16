package build.raft.designsystem.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import build.raft.designsystem.gesture.raftKeepsBackSwipe
import build.raft.designsystem.gesture.raftKeepsHorizontalDrags
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette

/**
 * raft-ui `Scrubber` (`Scrubber`, `ScrubberControl`, `ScrubberBuffered`, `ScrubberIndicator`,
 * `ScrubberThumb`; no marker lane): the progress bar of a media file, a slider over its length.
 * https://raft-design.botiverse.build/packages/ui/src/components/scrubber/scrubber
 *
 * - A 6dp `fill-medium` track at the sticker radius, 16dp tall (`h-4`), whose touch target reaches
 *   44dp (`pointer-coarse:after:-inset-y-3.5`) without changing its layout.
 * - The buffered range ([bufferedMs], from the start) in `ink-16`, behind the indicator.
 * - The played part from the start to the thumb's centre: `info` with a 1.5dp `sticker-ink` inset
 *   edge, at the sticker radius.
 * - The thumb: a 14dp round `sticker-paper` sticker with a 1.5dp `sticker-ink` inset edge, centred
 *   on the time (it overhangs the track's ends by half, as Base UI's centred thumb; leave 7dp
 *   free on each side), with the focus ring under keyboard focus. Hidden while disabled.
 *
 * Times are milliseconds. The scrubber is disabled while the length is unknown ([durationMs]
 * `<= 0`) or [enabled] is false.
 *
 * Input: a tap seeks there ([onValueCommitted]). A drag follows the finger, reporting each time
 * through [onValueChange] (a caller previews it, for instance in its Timecode) and seeks on release
 * through [onValueCommitted]; a cancelled drag reports `null` to [onValueChange]. The scrubber
 * keeps horizontal drags from the back swipe and the thread's drag-to-see-times. Keys: ← / →
 * (and ↓ / ↑) move [keyStepMs] (5s), with Shift or Page Up / Page Down [largeKeyStepMs] (10s);
 * Home and End go to the start and the end. Right to left the track runs from the right.
 *
 * Semantics: a range named by [contentDescription] whose value reads as [stateDescription] (give
 * it the time, `0:47 / 3:12`), adjustable through `setProgress` in milliseconds.
 */
@Composable
fun RaftScrubber(
    positionMs: Long,
    durationMs: Long,
    onValueCommitted: (Long) -> Unit,
    modifier: Modifier = Modifier,
    bufferedMs: Long = 0L,
    enabled: Boolean = true,
    onValueChange: (Long?) -> Unit = {},
    contentDescription: String? = null,
    stateDescription: String? = null,
    keyStepMs: Long = 5_000L,
    largeKeyStepMs: Long = 10_000L,
    interactionSource: MutableInteractionSource? = null,
) {
    val colors = RaftTheme.colors
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    // Read unconditionally: a composable read inside `&&` gets no group of its own (#3356).
    val isFocused = raftIsFocused(source)
    val length = durationMs.coerceAtLeast(0L)
    val active = enabled && length > 0L
    val focused = active && isFocused
    val current = positionMs.coerceIn(0L, length)
    var dragMs by remember { mutableStateOf<Long?>(null) }
    val shown = if (active) dragMs ?: current else current
    val fraction = if (length > 0L) shown.toFloat() / length else 0f
    val bufferedFraction = if (length > 0L) bufferedMs.coerceIn(0L, length).toFloat() / length else 0f
    val latestCurrent by rememberUpdatedState(current)
    val latestCommit by rememberUpdatedState(onValueCommitted)
    val latestChange by rememberUpdatedState(onValueChange)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    fun commit(next: Long) = latestCommit(next.coerceIn(0L, length))

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            // Takes the 16dp `h-4` in the layout; the pointer and semantics below get the 44dp
            // touch target (raft-ui `pointer-coarse:after:-inset-y-3.5`).
            .raftHitOverhang(horizontal = 0.dp, vertical = RaftScrubberTouchOverhang)
            .height(RaftScrubberControlHeight + RaftScrubberTouchOverhang * 2)
            .semantics(mergeDescendants = true) {
                progressBarRangeInfo = ProgressBarRangeInfo(current.toFloat(), 0f..(length.coerceAtLeast(1L)).toFloat())
                contentDescription?.let { this.contentDescription = it }
                stateDescription?.let { this.stateDescription = it }
                if (!active) disabled()
                if (active) {
                    setProgress { target ->
                        commit(target.toLong())
                        true
                    }
                }
            }
            .then(
                if (active) {
                    Modifier
                        .raftKeepsBackSwipe()
                        .raftKeepsHorizontalDrags()
                        .onKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                            val forward = if (rtl) Key.DirectionLeft else Key.DirectionRight
                            val backward = if (rtl) Key.DirectionRight else Key.DirectionLeft
                            val step = if (event.isShiftPressed) largeKeyStepMs else keyStepMs
                            when (event.key) {
                                backward, Key.DirectionDown -> commit(latestCurrent - step).let { true }
                                forward, Key.DirectionUp -> commit(latestCurrent + step).let { true }
                                Key.PageDown -> commit(latestCurrent - largeKeyStepMs).let { true }
                                Key.PageUp -> commit(latestCurrent + largeKeyStepMs).let { true }
                                Key.MoveHome -> commit(0L).let { true }
                                Key.MoveEnd -> commit(length).let { true }
                                else -> false
                            }
                        }
                        .focusable(interactionSource = source)
                        .pointerInput(length, rtl) {
                            detectTapGestures { offset -> commit((raftScrubberFraction(offset.x, size.width.toFloat(), rtl) * length).toLong()) }
                        }
                        .pointerInput(length, rtl) {
                            fun timeAt(x: Float): Long = (raftScrubberFraction(x, size.width.toFloat(), rtl) * length).toLong()
                            detectHorizontalDragGestures(
                                onDragStart = { offset ->
                                    val time = timeAt(offset.x)
                                    dragMs = time
                                    latestChange(time)
                                },
                                onDragEnd = {
                                    val time = dragMs
                                    dragMs = null
                                    if (time != null) commit(time) else latestChange(null)
                                },
                                onDragCancel = {
                                    dragMs = null
                                    latestChange(null)
                                },
                            ) { change, _ ->
                                change.consume()
                                // Follow the finger's absolute position, not accumulated deltas.
                                val time = timeAt(change.position.x)
                                dragMs = time
                                latestChange(time)
                            }
                        }
                } else {
                    Modifier
                },
            )
            .padding(vertical = RaftScrubberTouchOverhang),
        contentAlignment = Alignment.CenterStart,
    ) {
        val thumb = RaftScrubberThumbSize
        Canvas(Modifier.fillMaxWidth().height(RaftScrubberTrackHeight)) {
            val radius = CornerRadius(RaftRadius.Sticker.toPx())
            drawRoundRect(color = colors.fillMedium, cornerRadius = radius)
            // A Canvas does not mirror: right to left, a range grows from the right edge.
            fun left(width: Float) = if (rtl) size.width - width else 0f
            val bufferedWidth = size.width * bufferedFraction
            if (bufferedWidth > 0f) {
                drawRoundRect(color = colors.ink16, topLeft = Offset(left(bufferedWidth), 0f), size = Size(bufferedWidth, size.height), cornerRadius = radius)
            }
            val playedWidth = size.width * fraction
            if (playedWidth > 0f) {
                drawRoundRect(color = RaftUiPalette.info, topLeft = Offset(left(playedWidth), 0f), size = Size(playedWidth, size.height), cornerRadius = radius)
                val stroke = RaftStroke.Control.toPx()
                if (playedWidth > stroke * 2f) {
                    val half = stroke / 2f
                    drawRoundRect(
                        color = RaftUiPalette.stickerInk,
                        topLeft = Offset(left(playedWidth) + half, half),
                        size = Size(playedWidth - stroke, size.height - stroke),
                        cornerRadius = CornerRadius((radius.x - half).coerceAtLeast(0f)),
                        style = Stroke(width = stroke),
                    )
                }
            }
        }
        if (active) {
            // `offset` and `CenterStart` both follow the layout direction, so right to left this
            // already measures from the right edge (unlike the Canvas above).
            val centre = maxWidth * fraction
            Box(
                Modifier
                    .offset(x = centre - thumb / 2)
                    .size(thumb)
                    .raftFocusRing(focused, thumb / 2, colors)
                    .background(RaftUiPalette.stickerPaper, CircleShape)
                    .raftRoundInsetRing(RaftUiPalette.stickerInk, RaftStroke.Control),
            )
        }
    }
}

/** `inset-ring-[w]` of a round sticker: a [width] ring of [color] inside the circle, over its fill. */
private fun Modifier.raftRoundInsetRing(color: Color, width: Dp): Modifier =
    drawWithContent {
        drawContent()
        val stroke = width.toPx()
        drawCircle(color = color, radius = (size.minDimension - stroke) / 2f, style = Stroke(width = stroke))
    }

/**
 * Where along a [width] px scrubber a pointer at [x] (px from its left) sits: 0 at the start, 1 at
 * the end (the start is the right edge right to left). The thumb is centred on the time, so the
 * whole width maps to the length.
 */
fun raftScrubberFraction(x: Float, width: Float, rtl: Boolean = false): Float {
    if (width <= 0f) return 0f
    val fromStart = if (rtl) width - x else x
    return (fromStart / width).coerceIn(0f, 1f)
}

/** `h-4`: the control's layout height; its touch target reaches 44dp. */
private val RaftScrubberControlHeight = 16.dp
private val RaftScrubberTrackHeight = 6.dp
private val RaftScrubberThumbSize = 14.dp
private val RaftScrubberTouchOverhang = (RaftTouchTargetSize - RaftScrubberControlHeight) / 2
