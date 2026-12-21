package build.raft.app.thread

import build.raft.app.resources.*
import build.raft.app.threadInlineMediaShouldMountPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.LocalRaftInlineVideoHandoff
import build.raft.app.LocalRaftVideoPlaybackEngine
import build.raft.app.LocalRaftVideoPlayerRole
import build.raft.app.RaftFilePreviewKuiklyVideo
import build.raft.app.RaftFilePreviewVideoSeekRequest
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftMediaPlayerRole
import build.raft.app.RaftVideoPlaybackEngine
import build.raft.app.nextVideoSeekRequest
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.compat.ui.PlayState
import build.raft.app.compat.ui.VideoPlayControl
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.app.get
import build.raft.app.isLocalAttachmentPlaybackUri
import build.raft.app.raftArgbHex
import build.raft.app.raftFilePreviewVideoPlaybackEngine
import build.raft.app.raftPlatformUsesNativeVideoController
import build.raft.designsystem.components.RaftEmbeddedControls
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.raftPaneGridNoFade
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftSpacing
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import build.raft.designsystem.components.rememberRaftInteractionSource
import build.raft.designsystem.components.collectIsPressedAsStateDirect


internal enum class ThreadInlineVideoPreviewStatus {
    Loading,

    /** A fetch failed transiently and an automatic retry is scheduled (video likely still processing). */
    Processing,
    Ready,
    Error
}

internal data class ThreadInlineVideoPreviewUiState(
    val status: ThreadInlineVideoPreviewStatus,
    val url: String = "",
    val expiresAt: String? = null,
    /** 1-based fetch attempt that produced this state. */
    val attempt: Int = 0,
    /** `"playback"` when backed by the ready 720p playback copy, `"original"` or null for original. */
    val variant: String? = null,
)

internal enum class ThreadInlineVideoRenderMode {
    Loading,
    Processing,
    Ready,
    Error
}

internal fun ThreadInlineVideoPreviewUiState?.renderMode(): ThreadInlineVideoRenderMode =
    when (this?.status) {
        null -> ThreadInlineVideoRenderMode.Loading
        ThreadInlineVideoPreviewStatus.Loading -> ThreadInlineVideoRenderMode.Loading
        ThreadInlineVideoPreviewStatus.Processing -> ThreadInlineVideoRenderMode.Processing
        ThreadInlineVideoPreviewStatus.Ready ->
            if (url.isBlank()) ThreadInlineVideoRenderMode.Error else ThreadInlineVideoRenderMode.Ready
        ThreadInlineVideoPreviewStatus.Error -> ThreadInlineVideoRenderMode.Error
    }

internal fun Map<String, ThreadInlineVideoPreviewUiState>.canRequestInlineVideoPreview(
    attachmentId: String
): Boolean {
    if (attachmentId.isBlank()) return false
    return when (this[attachmentId]?.status) {
        ThreadInlineVideoPreviewStatus.Loading,
        ThreadInlineVideoPreviewStatus.Processing,
        ThreadInlineVideoPreviewStatus.Ready -> false
        ThreadInlineVideoPreviewStatus.Error,
        null -> true
    }
}

internal fun ThreadInlineVideoPreviewUiState?.shouldRetryOnAttachmentUpdate(): Boolean =
    this?.status == ThreadInlineVideoPreviewStatus.Processing || this?.status == ThreadInlineVideoPreviewStatus.Error

internal data class ThreadInlineVideoPreviewHost(
    val states: Map<String, ThreadInlineVideoPreviewUiState>,
    val requestPreview: (attachmentId: String, force: Boolean) -> Unit,
    val peekCachedUrl: ((attachmentId: String) -> String?)? = null,
    val probeLocalDownload: ((attachmentId: String) -> Unit)? = null,
)

internal val LocalThreadInlineVideoPreviewHost =
    compositionLocalOf<ThreadInlineVideoPreviewHost?> { null }

/** Draws the inline video itself: the platform player, or a still frame in screenshot fixtures. */
internal typealias ThreadInlineVideoPlayer =
    @Composable (
        source: String,
        playControl: VideoPlayControl,
        seekRequest: RaftFilePreviewVideoSeekRequest?,
        onPlayStateChanged: (PlayState) -> Unit,
        onPlayTimeChanged: (currentMs: Int, totalMs: Int) -> Unit,
        onFirstFrame: () -> Unit,
        modifier: Modifier
    ) -> Unit

internal val LocalThreadInlineVideoPlayer =
    staticCompositionLocalOf<ThreadInlineVideoPlayer> {
        { source, playControl, seekRequest, onPlayStateChanged, onPlayTimeChanged, onFirstFrame, modifier ->
            RaftFilePreviewKuiklyVideo(
                source = source,
                playControl = playControl,
                seekRequest = seekRequest,
                onPlayStateChanged = onPlayStateChanged,
                onPlayTimeChanged = onPlayTimeChanged,
                onFirstFrame = onFirstFrame,
                modifier = modifier
            )
        }
    }


/**
 * The inline video of a message (raft-ui `MessageVideoPreview`, web `InlineVideoPreview`): a
 * 16:9 black box at most 360dp wide, `rounded-container` with a `line-hairline` edge outside the
 * black (`bg-clip-padding`). There is no name or size strip; the top-right corner carries Download
 * and "Open in preview" (web #16551).
 */
@Composable
internal fun ThreadInlineVideoAttachmentCard(
    attachment: RaftThreadAttachmentItem,
    onDownload: () -> Unit,
    onOpenPreview: (() -> Unit)? = null,
    /** The message is still sending (web `isOptimistic`): no corner actions until it lands. */
    pending: Boolean = false,
    /** The page's save of this attachment (keyed by its id outside the row): the corner button's progress. */
    openState: ThreadAttachmentOpenUiState? = null,
) {
    val host = LocalThreadInlineVideoPreviewHost.current
    val cachedUrl =
        remember(attachment.id, host?.peekCachedUrl) {
            host?.peekCachedUrl?.invoke(attachment.id)?.trim()?.takeIf { it.isNotEmpty() }
        }
    val previewState =
        host?.states?.get(attachment.id)
            ?: cachedUrl?.let { url ->
                ThreadInlineVideoPreviewUiState(
                    status = ThreadInlineVideoPreviewStatus.Ready,
                    url = url,
                )
            }

    LaunchedEffect(attachment.id, host != null, previewState == null) {
        if (previewState == null) {
            host?.requestPreview?.invoke(attachment.id, false)
        }
    }
    val hasResolvedHostState = host?.states?.containsKey(attachment.id) == true
    LaunchedEffect(attachment.id, host != null, hasResolvedHostState, previewState?.url) {
        if (host != null && previewState != null && !hasResolvedHostState && !previewState.url.isLocalAttachmentPlaybackUri()) {
            host.probeLocalDownload?.invoke(attachment.id)
        }
    }
    // A realtime update to this attachment (metadata filled in once the server finishes processing)
    // retries at once instead of waiting for the backoff, and revives an exhausted preview.
    var lastSeenAttachment by remember(attachment.id) { mutableStateOf(attachment) }
    LaunchedEffect(attachment) {
        if (attachment == lastSeenAttachment) return@LaunchedEffect
        lastSeenAttachment = attachment
        if (previewState.shouldRetryOnAttachmentUpdate()) {
            host?.requestPreview?.invoke(attachment.id, true)
        }
    }

    val pageActive = LocalRaftPageActive.current
    val shareCaptureActive = LocalThreadShareCaptureActive.current
    var onScreen by remember { mutableStateOf(false) }
    val playerActive =
        threadInlineMediaShouldMountPlayer(
            pageActive = pageActive,
            onScreen = onScreen,
            shareCaptureActive = shareCaptureActive,
        )
    val handoffCoordinator = LocalRaftInlineVideoHandoff.current
    val source = previewState?.url.orEmpty()
    val renderMode = previewState.renderMode()
    val mountPlayer = renderMode == ThreadInlineVideoRenderMode.Ready && playerActive
    var playControl by remember(source) { mutableStateOf(VideoPlayControl.PREPLAY) }
    var playState by remember(source) { mutableStateOf(PlayState.NONE) }
    var firstFrameVisible by remember(source) { mutableStateOf(false) }
    var currentTimeMs by remember(attachment.id) { mutableStateOf(0) }
    var seekRequest by remember(source) { mutableStateOf<RaftFilePreviewVideoSeekRequest?>(null) }
    var awaitingReturnedSeek by remember(source) { mutableStateOf(false) }
    val nativeController = raftPlatformUsesNativeVideoController()

    DisposableEffect(attachment.id, source, mountPlayer, handoffCoordinator) {
        val unregisterReturn =
            if (mountPlayer) {
                handoffCoordinator.registerInlineReturnListener(attachment.id) { returnedMs ->
                    currentTimeMs = returnedMs
                    awaitingReturnedSeek = returnedMs > INLINE_VIDEO_PREPLAY_NUDGE_MS
                    seekRequest = seekRequest.nextVideoSeekRequest(returnedMs)
                    if (playControl == VideoPlayControl.PLAY) {
                        playControl = VideoPlayControl.PAUSE
                    }
                }
            } else {
                null
            }
        onDispose {
            unregisterReturn?.invoke()
            if (mountPlayer) {
                playControl = VideoPlayControl.PREPLAY
                playState = PlayState.NONE
                firstFrameVisible = false
                seekRequest = null
                awaitingReturnedSeek = false
            }
        }
    }

    val name = attachment.name.ifBlank { stringResource(Res.string.thread_video_attachment_fallback_name) }
    RaftDesignSystemTheme {
        val outer = RoundedCornerShape(RaftRadius.Container)
        Box(
            modifier =
                Modifier
                    .widthIn(max = ThreadInlineVideoMaxWidth)
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    // Only hold a native decoder while placed inside the visible window on the active page.
                    .onVisibilityChanged(minFractionVisible = 0f) { visible -> onScreen = visible }
                    // Full-bleed media: in a clipped pane of the wide row it is cut hard at the pane's edge, never faded.
                    .raftPaneGridNoFade()
                    .border(RaftStroke.Hairline, RaftTheme.colors.lineHairline, outer)
                    .padding(RaftStroke.Hairline)
                    .clip(RoundedCornerShape(RaftRadius.Container - RaftStroke.Hairline))
                    .background(RaftUiPalette.black),
            contentAlignment = Alignment.Center
        ) {
            // iOS: WebM / MKV / ... play through VLC (the link has no file name to tell).
            val engine =
                remember(attachment.name, attachment.mimeType) {
                    raftFilePreviewVideoPlaybackEngine(fileName = attachment.name, mimeType = attachment.mimeType)
                        ?: RaftVideoPlaybackEngine.Platform
                }
            CompositionLocalProvider(
                LocalRaftVideoPlaybackEngine provides engine,
                LocalRaftVideoPlayerRole provides RaftMediaPlayerRole.InlineVideo,
            ) {
                ThreadInlineVideoSurface(
                    attachment = attachment,
                    source = source,
                    renderMode = renderMode,
                    mountPlayer = mountPlayer,
                    playControl = playControl,
                    playState = playState,
                    firstFrameVisible = firstFrameVisible,
                    seekRequest = seekRequest,
                    nativeController = nativeController,
                    previewEnabled = host != null,
                    onPlayControlChange = { playControl = it },
                    onPlayStateChange = { nextState ->
                        val previousState = playState
                        playState = nextState
                        if (nextState == PlayState.PLAYING) {
                            playControl = VideoPlayControl.PLAY
                        } else if (
                            nextState == PlayState.PAUSED &&
                                playControl == VideoPlayControl.PLAY &&
                                (previousState == PlayState.PLAYING || previousState == PlayState.BUFFERING)
                        ) {
                            playControl = VideoPlayControl.PAUSE
                        } else if (nextState == PlayState.PLAY_END && playControl == VideoPlayControl.PLAY && !nativeController) {
                            playControl = VideoPlayControl.PAUSE
                        }
                    },
                    onPlayTimeChange = { current, _ ->
                        val safeCurrent = current.coerceAtLeast(0)
                        if (!awaitingReturnedSeek || safeCurrent > INLINE_VIDEO_PREPLAY_NUDGE_MS) {
                            if (awaitingReturnedSeek && safeCurrent > INLINE_VIDEO_PREPLAY_NUDGE_MS) {
                                awaitingReturnedSeek = false
                            }
                            currentTimeMs = safeCurrent
                        }
                    },
                    onFirstFrame = { firstFrameVisible = true },
                    onRetry = { host?.requestPreview?.invoke(attachment.id, true) },
                    onDownload = onDownload
                )
            }
            // Web slock#19282: top-left, level with the corner actions. Kept on "can't play" (the original
            // is often what this device can't play); none over a load failure, whose Retry may still show it.
            if (host != null && renderMode != ThreadInlineVideoRenderMode.Error) {
                VideoOriginalBadge(
                    videoEncoding = attachment.videoEncoding,
                    modifier = Modifier.align(Alignment.TopStart).padding(ThreadInlineVideoControlInset),
                )
            }
            // Web #16551: our own Download sits left of "Open in preview" (the inline player offers no
            // download of its own); both stay hidden while the message is still sending.
            if (!pending) {
                RaftEmbeddedControls {
                    Row(
                        modifier = Modifier.align(Alignment.TopEnd).padding(ThreadInlineVideoControlInset),
                        horizontalArrangement = Arrangement.spacedBy(ThreadInlineVideoControlGap),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // The arrow turns into the save's progress while it runs (a ring, or a
                        // spinner until the size is known), a check once saved (artin dm #212).
                        // Its own composable: a progress tick recomposes only the button, not the card.
                        ThreadAttachmentDownloadIconButton(
                            attachmentId = attachment.id,
                            openState = openState,
                            idleLabel = stringResource(Res.string.thread_video_download_file, name),
                            onDownload = onDownload,
                            glyphSize = 16.dp,
                        )
                        if (onOpenPreview != null) {
                            RaftIconButton(
                                onClick = {
                                    if (mountPlayer) {
                                        val wasPlaying =
                                            playState == PlayState.PLAYING ||
                                                (playState == PlayState.BUFFERING && playControl == VideoPlayControl.PLAY)
                                        // Treat iOS's 40ms unplayed PREPLAY first-frame nudge as 0ms.
                                        val handoffPositionMs =
                                            if (!wasPlaying && currentTimeMs <= INLINE_VIDEO_PREPLAY_NUDGE_MS) {
                                                0
                                            } else {
                                                currentTimeMs
                                            }
                                        handoffCoordinator.handOff(
                                            attachmentId = attachment.id,
                                            positionMs = handoffPositionMs,
                                            wasPlaying = wasPlaying,
                                        )
                                        playControl = VideoPlayControl.PAUSE
                                    }
                                    onOpenPreview()
                                },
                                tooltip = stringResource(Res.string.thread_video_open_in_preview, name)
                            ) { RaftSlotIcon(RaftLucideIconName.Eye, size = 16.dp) }
                        }
                    }
                }
            }
        }
    }
}

private const val INLINE_VIDEO_PREPLAY_NUDGE_MS = 40

private val ThreadInlineVideoMaxWidth = 360.dp

/** raft-ui `--control-embedded-inset` (6px) from the outer edge, less the 1dp hairline. */
private val ThreadInlineVideoControlInset = 5.dp

/** Web #16551: the Download button sits one button plus `0.25rem` left of the Eye. */
private val ThreadInlineVideoControlGap = RaftSpacing.Xs

/** The media's white ink and its muted (`white/75`) actions; the box is black in both themes. */
private val ThreadInlineVideoInk = RaftUiPalette.white
private val ThreadInlineVideoMutedInk = RaftUiPalette.white.copy(alpha = 0.75f)

@Composable
private fun BoxScope.ThreadInlineVideoSurface(
    attachment: RaftThreadAttachmentItem,
    source: String,
    renderMode: ThreadInlineVideoRenderMode,
    mountPlayer: Boolean,
    playControl: VideoPlayControl,
    playState: PlayState,
    firstFrameVisible: Boolean,
    seekRequest: RaftFilePreviewVideoSeekRequest?,
    nativeController: Boolean,
    previewEnabled: Boolean,
    onPlayControlChange: (VideoPlayControl) -> Unit,
    onPlayStateChange: (PlayState) -> Unit,
    onPlayTimeChange: (currentMs: Int, totalMs: Int) -> Unit,
    onFirstFrame: () -> Unit,
    onRetry: () -> Unit,
    onDownload: () -> Unit
) {
    // Like the web client: a media error right after a link was issued refreshes the link once
    // before showing "playback failed".
    var playbackAutoRefreshed by remember(attachment.id) { mutableStateOf(false) }
    LaunchedEffect(playState, source) {
        if (playState == PlayState.ERROR && previewEnabled && !playbackAutoRefreshed) {
            playbackAutoRefreshed = true
            onRetry()
        }
    }

    if (mountPlayer) {
        LocalThreadInlineVideoPlayer.current(
            source,
            playControl,
            seekRequest,
            onPlayStateChange,
            onPlayTimeChange,
            onFirstFrame,
            Modifier.fillMaxSize()
        )
    }

    when {
        !previewEnabled ->
            ThreadInlineVideoFailure(
                title = stringResource(Res.string.thread_video_preview_unavailable),
                onDownload = onDownload
            )
        renderMode == ThreadInlineVideoRenderMode.Error ->
            ThreadInlineVideoFailure(
                title = stringResource(Res.string.thread_video_preview_unavailable),
                onRetry = onRetry,
                onDownload = onDownload
            )
        // Web: a white `Spinner md` alone while the link loads, no name or caption.
        renderMode == ThreadInlineVideoRenderMode.Loading -> ThreadInlineVideoSpinner()
        // Still processing on the server: the spinner, and a muted line saying why it waits.
        renderMode == ThreadInlineVideoRenderMode.Processing ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(RaftSpacing.Sm)
            ) {
                ThreadInlineVideoSpinner()
                RaftText(
                    text = stringResource(Res.string.thread_video_preview_processing),
                    style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                    color = ThreadInlineVideoMutedInk,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = RaftSpacing.Md)
                )
            }
        playState == PlayState.ERROR && playbackAutoRefreshed ->
            ThreadInlineVideoFailure(
                title = stringResource(Res.string.thread_video_playback_failed),
                onRetry = onRetry,
                onDownload = onDownload
            )
        mountPlayer && !nativeController ->
            RaftEmbeddedControls {
                val playing = playState == PlayState.PLAYING
                RaftIconButton(
                    onClick = { onPlayControlChange(if (playing) VideoPlayControl.PAUSE else VideoPlayControl.PLAY) },
                    tooltip = stringResource(if (playing) Res.string.common_pause else Res.string.common_play),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(ThreadInlineVideoControlInset)
                ) { RaftSlotIcon(if (playing) RaftLucideIconName.Pause else RaftLucideIconName.Play, size = 16.dp) }
            }
        // The player is preparing its first frame.
        mountPlayer && !firstFrameVisible -> ThreadInlineVideoSpinner()
    }
}

@Composable
private fun ThreadInlineVideoSpinner() {
    RaftSpinner(size = RaftSpinnerSize.Md, color = ThreadInlineVideoInk)
}

/**
 * raft-ui `MessageVideoPreviewFailureContent`: a 24dp TriangleAlert, a white caption-semibold
 * title, then text actions in `white/75` with 13dp icons, 12dp apart.
 */
@Composable
private fun ThreadInlineVideoFailure(
    title: String,
    onDownload: () -> Unit,
    onRetry: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier.widthIn(max = 256.dp).padding(horizontal = RaftSpacing.Md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RaftSpacing.Sm)
    ) {
        RaftLucideIcon(
            RaftLucideIconName.TriangleAlert,
            modifier = Modifier.size(24.dp),
            color = raftArgbHex(ThreadInlineVideoInk)
        )
        RaftText(
            text = title,
            style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
            color = ThreadInlineVideoInk,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onRetry != null) {
                ThreadInlineVideoFailureAction(
                    icon = RaftLucideIconName.RotateCcw,
                    label = stringResource(Res.string.common_retry),
                    onClick = onRetry
                )
            }
            ThreadInlineVideoFailureAction(
                icon = RaftLucideIconName.Download,
                label = stringResource(Res.string.thread_video_download_to_view),
                onClick = onDownload
            )
        }
    }
}

/**
 * raft-ui `MessageVideoPreviewFailureAction`: icon and words in `white/75`, white and underlined
 * while pressed. RaftTextLink draws in the theme's ink, which the black box does not follow.
 */
@Composable
private fun ThreadInlineVideoFailureAction(
    icon: RaftLucideIconName,
    label: String,
    onClick: () -> Unit
) {
    val source = rememberRaftInteractionSource()
    val pressed by source.collectIsPressedAsStateDirect()
    val ink = if (pressed) ThreadInlineVideoInk else ThreadInlineVideoMutedInk
    Row(
        // raw-click: draws its own press (white, underlined) on the black video box, as raft-ui
        // MessageVideoPreviewFailureAction; a paper overlay would not read on black.
        modifier = Modifier.clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(RaftSpacing.Xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RaftLucideIcon(icon, modifier = Modifier.size(13.dp), color = raftArgbHex(ink))
        RaftText(
            text = label,
            style =
                RaftTheme.typography.caption.copy(
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (pressed) TextDecoration.Underline else null
                ),
            color = ink,
            maxLines = 1
        )
    }
}
