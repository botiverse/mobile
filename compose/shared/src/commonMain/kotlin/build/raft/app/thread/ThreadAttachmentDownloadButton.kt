package build.raft.app.thread

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.RaftLucideIconName
import build.raft.app.components.RaftIconSpinner
import build.raft.app.components.RaftSlotIcon
import build.raft.app.downloads.RaftDownloadEntry
import build.raft.app.downloads.RaftDownloadStatus
import build.raft.app.resources.*
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme

/**
 * What a message attachment's own Download button shows (the inline video's and audio's corner
 * button, artin dm #212). Before this the button only fired the save and kept its arrow for the
 * whole transfer, so a ten-minute video looked like a dead tap until the "Saved" toast arrived.
 *
 * Two sources drive it, both held outside the row so the state survives scrolling the message
 * away and back: the thread page's per-attachment [ThreadAttachmentOpenUiState] (set the moment
 * the tap is taken, before the address request) and the app's download centre entry for the
 * attachment (the running transfer's bytes, and a finished save).
 */
internal sealed interface ThreadAttachmentDownloadIndicator {
    /** Nothing running or saved: the Download arrow. */
    data object Idle : ThreadAttachmentDownloadIndicator

    /**
     * A save is in flight: a ring at [percent] when the size is known, otherwise a spinner.
     * Taps do nothing until it ends.
     */
    data class InProgress(
        val percent: Int?,
        val paused: Boolean = false,
        val saving: Boolean = false,
    ) : ThreadAttachmentDownloadIndicator

    /**
     * A save finished in this app process: a check; a tap saves another copy. Never from a
     * persisted row of an earlier run (nothing checks that file still exists).
     */
    data object Done : ThreadAttachmentDownloadIndicator

    /** This page's last SAVE failed (not an open or share): the arrow returns as Retry (the error toast already said why). */
    data object Failed : ThreadAttachmentDownloadIndicator
}

internal val ThreadAttachmentDownloadIndicator.acceptsTap: Boolean
    get() = this !is ThreadAttachmentDownloadIndicator.InProgress

private val ThreadAttachmentPageFailureStatuses =
    setOf("storage_failed", "download_failed", "failed", "missing")

/**
 * The button's state from the page's [openState] and the centre's [centerEntry]
 * (idle → downloading(progress) → done / failed). A running operation on either side wins;
 * a stale page failure gives way once the centre retried or finished
 * ([effectiveThreadAttachmentOpenState]); a centre row finished in this process is Done.
 */
internal fun threadAttachmentDownloadIndicator(
    openState: ThreadAttachmentOpenUiState?,
    centerEntry: RaftDownloadEntry?,
): ThreadAttachmentDownloadIndicator {
    val effective = effectiveThreadAttachmentOpenState(openState, centerEntry)
    val centerActive = centerEntry?.status?.isActive == true
    if (effective.threadAttachmentIsOpening() || centerActive) {
        val centerPercent = centerEntry?.takeIf { centerActive }?.percent
        val pagePercent = effective?.progress?.percent
        val percent = (centerPercent ?: pagePercent)?.coerceIn(0, 100)
        val paused =
            if (centerActive) centerEntry?.status == RaftDownloadStatus.Paused else effective?.status == "paused"
        return ThreadAttachmentDownloadIndicator.InProgress(
            percent = percent,
            paused = paused,
            saving = centerActive && centerEntry?.saving == true,
        )
    }
    if (effective?.isSave == true && effective.status in ThreadAttachmentPageFailureStatuses) {
        return ThreadAttachmentDownloadIndicator.Failed
    }
    if (centerEntry?.status == RaftDownloadStatus.Completed && centerEntry.completedThisProcess) {
        return ThreadAttachmentDownloadIndicator.Done
    }
    return ThreadAttachmentDownloadIndicator.Idle
}

/** The indicator for [attachmentId], following the download centre while composed. */
@Composable
internal fun rememberThreadAttachmentDownloadIndicator(
    attachmentId: String,
    openState: ThreadAttachmentOpenUiState?,
): ThreadAttachmentDownloadIndicator {
    val downloadHost = LocalThreadAttachmentDownloadHost.current
    val entryFlow = remember(downloadHost, attachmentId) { downloadHost?.entry(attachmentId) }
    val centerEntry =
        entryFlow?.collectAsState(initial = downloadHost?.currentEntry?.invoke(attachmentId))?.value
    return threadAttachmentDownloadIndicator(openState, centerEntry)
}

/**
 * The button's words (tooltip and accessibility label): "Download <name>" when idle,
 * "Downloading 42%" in flight, "Downloaded · Download again" when done, "Try again" after a failure.
 */
@Composable
internal fun threadAttachmentDownloadButtonLabel(
    indicator: ThreadAttachmentDownloadIndicator,
    idleLabel: String,
): String =
    when (indicator) {
        ThreadAttachmentDownloadIndicator.Idle -> idleLabel
        is ThreadAttachmentDownloadIndicator.InProgress -> {
            val verb =
                when {
                    indicator.paused -> stringResource(Res.string.file_preview_download_paused)
                    indicator.saving -> stringResource(Res.string.file_preview_download_saving)
                    else -> stringResource(Res.string.file_preview_download_downloading)
                }
            indicator.percent?.let { "$verb $it%" } ?: verb
        }
        ThreadAttachmentDownloadIndicator.Done -> stringResource(Res.string.thread_attachment_downloaded_again)
        ThreadAttachmentDownloadIndicator.Failed -> stringResource(Res.string.message_attachment_download_retry)
    }

/** The button's glyph for [indicator] at [size]: arrow, progress ring / spinner, check, or retry. */
@Composable
internal fun ThreadAttachmentDownloadGlyph(
    indicator: ThreadAttachmentDownloadIndicator,
    size: Dp,
) {
    when (indicator) {
        ThreadAttachmentDownloadIndicator.Idle -> RaftSlotIcon(RaftLucideIconName.Download, size = size)
        is ThreadAttachmentDownloadIndicator.InProgress -> {
            val percent = indicator.percent
            if (percent == null || indicator.saving) {
                RaftIconSpinner(size = size)
            } else {
                ThreadAttachmentDownloadRing(percent = percent, size = size)
            }
        }
        ThreadAttachmentDownloadIndicator.Done -> RaftSlotIcon(RaftLucideIconName.Check, size = size)
        ThreadAttachmentDownloadIndicator.Failed -> RaftSlotIcon(RaftLucideIconName.RotateCcw, size = size)
    }
}

/** A determinate ring: a faint full track and the done share from 12 o'clock, clockwise. */
@Composable
private fun ThreadAttachmentDownloadRing(percent: Int, size: Dp) {
    val ink = LocalRaftContentColor.current.takeIf { it.isSpecified } ?: RaftTheme.colors.foreground
    // No description of its own: the button's label already says "Downloading 42%".
    Canvas(Modifier.size(size)) {
        val strokePx = 2.dp.toPx()
        val diameter = (minOf(this.size.width, this.size.height) - strokePx).coerceAtLeast(0f)
        if (diameter <= 0f) return@Canvas
        val topLeft = Offset((this.size.width - diameter) / 2f, (this.size.height - diameter) / 2f)
        val arcSize = Size(diameter, diameter)
        drawArc(
            color = ink.copy(alpha = ink.alpha * 0.25f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokePx),
        )
        drawArc(
            color = ink,
            startAngle = -90f,
            sweepAngle = 360f * percent.coerceIn(0, 100) / 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
    }
}
