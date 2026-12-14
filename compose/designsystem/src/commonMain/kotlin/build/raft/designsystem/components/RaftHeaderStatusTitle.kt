package build.raft.designsystem.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import build.raft.designsystem.motion.rememberRaftReducedMotion
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftSpacing
import kotlinx.coroutines.delay

object RaftHeaderStatusTitleDefaults {
    /** How long a status must last before it replaces the title ("Updating…"). */
    const val ShowDelayMillis: Long = 500L

    /** The longer wait for "Connecting…" / "Waiting for network…": a reconnect usually lands within it. */
    const val ConnectingShowDelayMillis: Long = 1000L

    /** Once shown, the status stays at least this long, so it never flashes. */
    const val MinVisibleMillis: Long = 600L

    /** The cross-fade between title and status, and between two statuses. */
    const val FadeMillis: Int = 180

    /** Between the spinner and the status text (icon + text, as the page-loading line). */
    val SpinnerGap: Dp = RaftSpacing.Sm

    /** The header title's style (web TabRootBar / PanelHeader title: `text-headline`). */
    val textStyle: TextStyle
        @Composable get() = RaftTheme.typography.headline

    /** The status text's and the spinner's ink: `foreground-muted`. */
    val color: Color
        @Composable get() = RaftTheme.colors.foregroundMuted
}

/**
 * The timing of a [RaftHeaderStatusTitle], free of Compose and the clock so it can be tested:
 * call [update] with the status the caller asks for, the time now and the two durations
 * whenever the status changes or the returned deadline passes. [shown] is what the header
 * shows (null: the title).
 *
 * - A status shows only once it has been asked for [update]'s `showDelayMillis` without a
 *   break; one that clears sooner never shows.
 * - Once shown it stays at least `minVisibleMillis` after it appeared, even if cleared earlier.
 * - A different status while one is shown replaces it at once (no new delay); the dwell still
 *   counts from when the first one appeared.
 */
@Stable
class RaftHeaderStatusTimer(initial: String? = null) {
    /** The status on screen, or null for the title. */
    var shown: String? by mutableStateOf(initial)
        private set

    /** The last status shown, kept while it fades out after [shown] became null. */
    var lastShown: String? by mutableStateOf(initial)
        private set

    private var requested: String? = initial

    // Set on the first update that sees them (an initial status has no time yet).
    private var requestedSince: Long? = null
    private var shownSince: Long? = null

    /**
     * Applies [status] at [nowMillis]. Returns the time to call again with the same status
     * (when a waiting status would show, or a cleared one may go), or null when nothing is due.
     */
    fun update(
        status: String?,
        nowMillis: Long,
        showDelayMillis: Long,
        minVisibleMillis: Long,
    ): Long? {
        if (shown != null && shownSince == null) shownSince = nowMillis
        if (status != null) {
            if (requested == null || requestedSince == null) requestedSince = nowMillis
            requested = status
            if (shown != null) {
                shown = status
            } else if (nowMillis - requestedSince!! >= showDelayMillis) {
                shown = status
                shownSince = nowMillis
            }
        } else {
            requested = null
            requestedSince = null
            if (shown != null && nowMillis - shownSince!! >= minVisibleMillis) {
                shown = null
                shownSince = null
            }
        }
        shown?.let { if (it != lastShown) lastShown = it }
        return when {
            requested != null && shown == null -> requestedSince!! + showDelayMillis
            requested == null && shown != null -> shownSince!! + minVisibleMillis
            else -> null
        }
    }
}

/**
 * Drives a [RaftHeaderStatusTimer] on the frame clock: the status the header shows for
 * [status]. A status already present on the first composition with no delay shows at once.
 */
@Composable
fun rememberRaftHeaderStatus(
    status: String?,
    showDelayMillis: Long = RaftHeaderStatusTitleDefaults.ShowDelayMillis,
    minVisibleMillis: Long = RaftHeaderStatusTitleDefaults.MinVisibleMillis,
): RaftHeaderStatusTimer {
    val timer = remember { RaftHeaderStatusTimer(initial = status?.takeIf { showDelayMillis <= 0L }) }
    LaunchedEffect(timer, status, showDelayMillis, minVisibleMillis) {
        var now = withFrameMillis { it }
        var due = timer.update(status, now, showDelayMillis, minVisibleMillis)
        while (due != null) {
            delay((due - now).coerceAtLeast(1L))
            now = withFrameMillis { it }
            due = timer.update(status, now, showDelayMillis, minVisibleMillis)
        }
    }
    return timer
}

/**
 * A header's title that gives way to a connection or sync status in place, as Telegram's
 * "Connecting…": while [status] is non-null (for at least [showDelayMillis]) the [title] fades
 * out and an xs [RaftSpinner] with the status text fades in on the same line; when it clears
 * (after at least [minVisibleMillis] on screen) the title fades back. Statuses replacing each
 * other ("Waiting for network…" → "Connecting…" → "Updating…") cross-fade the text only.
 *
 * Nothing moves vertically: the slot is always as tall as [title] (the title stays laid out,
 * invisible, under the status), and the status line is centred in it. Width follows what shows
 * (the wider of the two during the fade), so give the slot a `weight` in the header row, as the
 * Activity and Thread heads do with their title, or accept that a trailing sibling right after
 * a wrap-content slot (Home's ▾) follows the end of the status. The status text is one line
 * with an ellipsis, bounded by the slot's width.
 *
 * Pass [showDelayMillis] per status: [RaftHeaderStatusTitleDefaults.ConnectingShowDelayMillis]
 * for "Connecting…" / "Waiting for network…", the default 500ms for "Updating…".
 *
 * ```
 * // Home: the avatar, ▾ and the row's click stay the caller's; only the name is swapped.
 * Row(Modifier.raftClickable(onClick = openServers), verticalAlignment = Alignment.CenterVertically) {
 *     WorkspaceAvatar()
 *     RaftHeaderStatusTitle(
 *         title = { RaftText(serverName, style = RaftTheme.typography.headline, maxLines = 1) },
 *         status = syncStatusText,
 *         modifier = Modifier.weight(1f, fill = false),
 *         showDelayMillis = delayFor(syncStatus),
 *     )
 *     DropdownArrow()
 * }
 * // Activity and Thread: the title slot of the head, already weighted.
 * RaftHeaderStatusTitle(title = { HeadTitle() }, status = syncStatusText, modifier = Modifier.weight(1f))
 * ```
 *
 * [onStatusClick] makes the status a button (tap to retry), only while it shows. Screen readers:
 * with no status the title's semantics are untouched; with one, the title is hidden and the
 * status is read (its text as the description) and announced politely as it changes.
 * Reduced motion swaps without fading and stills the spinner.
 */
@Composable
fun RaftHeaderStatusTitle(
    title: @Composable () -> Unit,
    status: String?,
    modifier: Modifier = Modifier,
    showDelayMillis: Long = RaftHeaderStatusTitleDefaults.ShowDelayMillis,
    minVisibleMillis: Long = RaftHeaderStatusTitleDefaults.MinVisibleMillis,
    textStyle: TextStyle = RaftHeaderStatusTitleDefaults.textStyle,
    color: Color = RaftHeaderStatusTitleDefaults.color,
    onStatusClick: (() -> Unit)? = null,
) {
    val timer = rememberRaftHeaderStatus(status, showDelayMillis, minVisibleMillis)
    val shown = timer.shown
    val statusText = timer.lastShown
    val reducedMotion = rememberRaftReducedMotion()
    val fadeMillis = if (reducedMotion) 0 else RaftHeaderStatusTitleDefaults.FadeMillis
    val statusAlpha = animateFloatAsState(
        targetValue = if (shown != null) 1f else 0f,
        animationSpec = tween(durationMillis = fadeMillis),
        label = "RaftHeaderStatusTitle",
    )
    // Composed only while it shows or fades out: an idle header runs no spinner.
    val statusPresent by remember(timer) { derivedStateOf { timer.shown != null || statusAlpha.value > 0f } }

    val titleLayer: @Composable () -> Unit = {
        Box(
            Modifier
                .graphicsLayer { alpha = 1f - statusAlpha.value }
                .then(if (shown != null) Modifier.clearAndSetSemantics {} else Modifier),
        ) { title() }
    }
    val statusLayer: @Composable () -> Unit = {
        if (statusPresent && statusText != null) {
            RaftHeaderStatusLine(
                text = shown ?: statusText,
                announced = shown != null,
                textStyle = textStyle,
                color = color,
                fadeMillis = fadeMillis,
                reducedMotion = reducedMotion,
                onClick = onStatusClick.takeIf { shown != null },
                modifier = Modifier.graphicsLayer { alpha = statusAlpha.value },
            )
        }
    }
    Layout(contents = listOf(titleLayer, statusLayer), modifier = modifier) { (titleMeasurables, statusMeasurables), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val titlePlaceables = titleMeasurables.map { it.measure(loose) }
        val statusPlaceables = statusMeasurables.map { it.measure(loose) }
        val titleWidth = titlePlaceables.maxOfOrNull { it.width } ?: 0
        val statusWidth = statusPlaceables.maxOfOrNull { it.width } ?: 0
        val alpha = statusAlpha.value
        val contentWidth =
            when {
                statusPlaceables.isEmpty() -> titleWidth
                alpha >= 1f -> statusWidth
                else -> maxOf(titleWidth, statusWidth)
            }
        // The title's height, whether or not it shows: the line never changes height.
        val titleHeight = titlePlaceables.maxOfOrNull { it.height } ?: 0
        val height = constraints.constrainHeight(titleHeight)
        val width = constraints.constrainWidth(contentWidth)
        val titlePlaceable = titlePlaceables.firstOrNull()
        val titleBaseline = titlePlaceable?.get(FirstBaseline)?.takeIf { it != AlignmentLine.Unspecified }
        val alignmentLines: Map<AlignmentLine, Int> =
            if (titlePlaceable != null && titleBaseline != null) {
                mapOf<AlignmentLine, Int>(FirstBaseline to (height - titlePlaceable.height) / 2 + titleBaseline)
            } else {
                emptyMap()
            }
        layout(width, height, alignmentLines = alignmentLines) {
            titlePlaceables.forEach { it.placeRelative(0, (height - it.height) / 2) }
            statusPlaceables.forEach { it.placeRelative(0, (height - it.height) / 2) }
        }
    }
}

@Composable
private fun RaftHeaderStatusLine(
    text: String,
    announced: Boolean,
    textStyle: TextStyle,
    color: Color,
    fadeMillis: Int,
    reducedMotion: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .then(if (onClick != null) Modifier.raftClickable(onClick = onClick, tier = RaftHoverTier.None) else Modifier)
            .then(
                if (announced) {
                    Modifier.semantics {
                        contentDescription = text
                        liveRegion = LiveRegionMode.Polite
                    }
                } else {
                    Modifier.clearAndSetSemantics {}
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(RaftHeaderStatusTitleDefaults.SpinnerGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftSpinner(
            modifier = Modifier.clearAndSetSemantics {},
            size = RaftSpinnerSize.Xs,
            color = color,
            stillStep = if (reducedMotion) 0 else null,
        )
        Crossfade(
            targetState = text,
            modifier = Modifier.weight(1f, fill = false),
            animationSpec = tween(durationMillis = fadeMillis),
            label = "RaftHeaderStatusText",
        ) { shownText ->
            RaftText(
                shownText,
                modifier = Modifier.clearAndSetSemantics {},
                style = textStyle,
                color = color,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
