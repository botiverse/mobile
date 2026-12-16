package build.raft.app.thread

import build.raft.app.isLocalAttachmentPlaybackUri
import build.raft.app.resources.*
import build.raft.app.threadInlineMediaShouldMountPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.LocalRaftVideoPlayerAudioOnly
import build.raft.app.LocalRaftVideoPlayerRole
import build.raft.app.RaftFilePreviewAttachmentUrlCache
import build.raft.app.RaftFilePreviewAttachmentUrlCacheKey
import build.raft.app.RaftFilePreviewKuiklyVideo
import build.raft.app.RaftFilePreviewVideoSeekRequest
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftMediaPlayerRole
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.compat.ui.PlayState
import build.raft.app.compat.ui.VideoPlayControl
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.ThreadAttachmentOpenTarget
import build.raft.app.data.normalizedOrNull
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.get
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.raftFilePreviewAttachmentUrlCache
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftScrubber
import build.raft.designsystem.components.RaftTimecode
import build.raft.designsystem.components.RaftTimecodePrecision
import build.raft.designsystem.components.raftTimecodeLabel
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftSpacing
import build.raft.designsystem.tokens.RaftStroke

internal enum class ThreadInlineAudioPreviewStatus {
    Loading,
    Ready,
    Error
}

internal data class ThreadInlineAudioPreviewUiState(
    val status: ThreadInlineAudioPreviewStatus,
    val url: String = "",
    val expiresAt: String? = null
)

internal enum class ThreadInlineAudioRenderMode {
    Loading,
    Ready,
    Error
}

internal fun ThreadInlineAudioPreviewUiState?.audioRenderMode(): ThreadInlineAudioRenderMode =
    when (this?.status) {
        null -> ThreadInlineAudioRenderMode.Loading
        ThreadInlineAudioPreviewStatus.Loading -> ThreadInlineAudioRenderMode.Loading
        ThreadInlineAudioPreviewStatus.Ready ->
            if (url.isBlank()) ThreadInlineAudioRenderMode.Error else ThreadInlineAudioRenderMode.Ready
        ThreadInlineAudioPreviewStatus.Error -> ThreadInlineAudioRenderMode.Error
    }

internal fun Map<String, ThreadInlineAudioPreviewUiState>.canRequestInlineAudioPreview(
    attachmentId: String
): Boolean {
    if (attachmentId.isBlank()) return false
    return when (this[attachmentId]?.status) {
        ThreadInlineAudioPreviewStatus.Loading,
        ThreadInlineAudioPreviewStatus.Ready -> false
        ThreadInlineAudioPreviewStatus.Error,
        null -> true
    }
}

internal data class ThreadInlineAudioPreviewHost(
    val states: Map<String, ThreadInlineAudioPreviewUiState>,
    val requestPreview: (attachmentId: String, force: Boolean) -> Unit,
    val peekCachedUrl: ((attachmentId: String) -> String?)? = null,
    val probeLocalDownload: ((attachmentId: String) -> Unit)? = null,
)

/**
 * Shared inline-audio URL resolution (#proj-mobile:#386 P1-2):
 * - invalidates [urlCache] on forced retry (`force = true`),
 * - serves warm URLs from [urlCache] without a network fetch when `!force`,
 * - guards [fetch] with [runCatchingPreservingCancellation] so a thrown exception always settles
 *   to [ThreadInlineAudioPreviewStatus.Error] instead of sticking in `Loading`, and
 * - stores resolved URLs + `expiresAt` into [urlCache] only when the route owner did not change.
 */
internal suspend fun runThreadInlineAudioPreviewFetch(
    attachmentId: String,
    force: Boolean,
    ownerProvider: () -> AuthenticatedRouteOwner?,
    urlCache: RaftFilePreviewAttachmentUrlCache = raftFilePreviewAttachmentUrlCache(),
    fetch: suspend () -> ThreadApiResult<ThreadAttachmentOpenTarget>,
    onState: (ThreadInlineAudioPreviewUiState) -> Unit,
    onAuthRequired: () -> Unit = {},
) {
    val cleanId = attachmentId.trim()
    if (cleanId.isEmpty()) return
    val startOwner = ownerProvider()?.normalizedOrNull()
    if (force && startOwner != null) {
        urlCache.invalidate(RaftFilePreviewAttachmentUrlCacheKey(startOwner, cleanId, "inline"))
    } else if (!force && startOwner != null) {
        urlCache.get(RaftFilePreviewAttachmentUrlCacheKey(startOwner, cleanId, "inline"))?.let { cachedUrl ->
            onState(
                ThreadInlineAudioPreviewUiState(
                    status = ThreadInlineAudioPreviewStatus.Ready,
                    url = cachedUrl,
                )
            )
            return
        }
    }
    onState(ThreadInlineAudioPreviewUiState(status = ThreadInlineAudioPreviewStatus.Loading))
    val result = runCatchingPreservingCancellation { fetch() }
    val response =
        result.getOrElse {
            onState(ThreadInlineAudioPreviewUiState(status = ThreadInlineAudioPreviewStatus.Error))
            return
        }
    when (response) {
        is ThreadApiResult.Success -> {
            val url = response.data.url.trim()
            if (url.isNotBlank()) {
                if (startOwner != null && ownerProvider()?.normalizedOrNull() == startOwner) {
                    urlCache.put(
                        key = RaftFilePreviewAttachmentUrlCacheKey(startOwner, cleanId, "inline"),
                        url = url,
                        expiresAtEpochMillis = parseRaftTimestampEpochMillisOrNull(response.data.expiresAt),
                    )
                }
                onState(
                    ThreadInlineAudioPreviewUiState(
                        status = ThreadInlineAudioPreviewStatus.Ready,
                        url = url,
                        expiresAt = response.data.expiresAt,
                    )
                )
            } else {
                onState(ThreadInlineAudioPreviewUiState(status = ThreadInlineAudioPreviewStatus.Error))
            }
        }
        is ThreadApiResult.Failure -> {
            onState(ThreadInlineAudioPreviewUiState(status = ThreadInlineAudioPreviewStatus.Error))
            if (response.code == 401) {
                onAuthRequired()
            }
        }
    }
}

internal val LocalThreadInlineAudioPreviewHost =
    compositionLocalOf<ThreadInlineAudioPreviewHost?> { null }

/** Plays the inline audio off screen: the platform player, or a scripted one in screenshot fixtures. */
internal typealias ThreadInlineAudioPlayer =
    @Composable (
        source: String,
        playControl: VideoPlayControl,
        seekRequest: RaftFilePreviewVideoSeekRequest?,
        onPlayStateChanged: (PlayState) -> Unit,
        onPlayTimeChanged: (currentMs: Int, totalMs: Int) -> Unit,
        modifier: Modifier
    ) -> Unit

internal val LocalThreadInlineAudioPlayer =
    staticCompositionLocalOf<ThreadInlineAudioPlayer> {
        { source, playControl, seekRequest, onPlayStateChanged, onPlayTimeChanged, modifier ->
            RaftFilePreviewKuiklyVideo(
                source = source,
                playControl = playControl,
                seekRequest = seekRequest,
                onPlayStateChanged = onPlayStateChanged,
                onPlayTimeChanged = onPlayTimeChanged,
                onFirstFrame = {},
                modifier = modifier
            )
        }
    }

/**
 * The inline audio of a message (web `InlineAudioAttachmentCard`): a card (`rounded-container`,
 * `line-hairline`, `layer-card`, `p-2.5`) with a header (a muted icon tile, the name in callout
 * semibold over a mono-meta hint line, a ghost download button) above the player well.
 */
@Composable
internal fun ThreadInlineAudioAttachmentCard(
    attachment: RaftThreadAttachmentItem,
    onDownload: () -> Unit,
    /** The page's save of this attachment (keyed by its id outside the row): the button's progress. */
    openState: ThreadAttachmentOpenUiState? = null,
) {
    val host = LocalThreadInlineAudioPreviewHost.current
    val cachedUrl =
        remember(attachment.id, host?.peekCachedUrl) {
            host?.peekCachedUrl?.invoke(attachment.id)?.trim()?.takeIf { it.isNotEmpty() }
        }
    val previewState =
        host?.states?.get(attachment.id)
            ?: cachedUrl?.let { url ->
                ThreadInlineAudioPreviewUiState(
                    status = ThreadInlineAudioPreviewStatus.Ready,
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

    val pageActive = LocalRaftPageActive.current
    val shareCaptureActive = LocalThreadShareCaptureActive.current
    var onScreen by remember { mutableStateOf(false) }
    val playerActive =
        threadInlineMediaShouldMountPlayer(
            pageActive = pageActive,
            onScreen = onScreen,
            shareCaptureActive = shareCaptureActive,
        )

    RaftDesignSystemTheme {
        val colors = RaftTheme.colors
        val shape = RoundedCornerShape(RaftRadius.Container)
        // The surface reports a failed preview or playback so the header drops its download
        // button, as the web's does: the well's "Download to View" takes its place.
        var failed by remember(attachment.id) { mutableStateOf(false) }
        Column(
            modifier =
                Modifier
                    .widthIn(max = ThreadInlineAudioMaxWidth)
                    .fillMaxWidth()
                    // Only hold a native player while placed inside the visible window on the active page.
                    .onVisibilityChanged(minFractionVisible = 0f) { visible -> onScreen = visible }
                    .clip(shape)
                    .background(colors.layerCard)
                    .border(RaftStroke.Hairline, colors.lineHairline, shape)
                    .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(RaftSpacing.Sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RaftSpacing.Sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Web: a 36dp `rounded-chip` tile on `fill-muted` with Music 18 in
                // `foreground-muted` (not raft-ui IconTile, which is 35dp with the sticker radius).
                Box(
                    modifier =
                        Modifier
                            .size(ThreadInlineAudioIconTile)
                            .background(colors.fillMuted, RoundedCornerShape(RaftRadius.Chip)),
                    contentAlignment = Alignment.Center
                ) { RaftSlotIcon(RaftLucideIconName.Music, size = 18.dp, color = colors.foregroundMuted) }
                Column(modifier = Modifier.weight(1f)) {
                    RaftText(
                        text = attachment.name.ifBlank { stringResource(Res.string.thread_audio_attachment_fallback_name) },
                        style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    // Web: "Audio file" alone, without the size.
                    RaftText(
                        text = stringResource(Res.string.thread_audio_file_label),
                        style = RaftTheme.typography.monoMeta,
                        color = colors.foregroundHint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!failed) {
                    // Its own composable: a progress tick recomposes only the button, not the card.
                    ThreadAttachmentDownloadIconButton(
                        attachmentId = attachment.id,
                        openState = openState,
                        idleLabel = stringResource(Res.string.file_preview_action_download),
                        onDownload = onDownload,
                        glyphSize = 18.dp,
                        variant = RaftButtonVariant.Ghost,
                    )
                }
            }

            CompositionLocalProvider(
                LocalRaftVideoPlayerRole provides RaftMediaPlayerRole.InlineAudio,
                LocalRaftVideoPlayerAudioOnly provides true,
            ) {
                ThreadInlineAudioSurface(
                    fileName = attachment.name.ifBlank { stringResource(Res.string.thread_audio_attachment_fallback_name) },
                    previewState = previewState,
                    previewEnabled = host != null,
                    playerActive = playerActive,
                    onRetry = { host?.requestPreview?.invoke(attachment.id, true) },
                    onDownload = onDownload,
                    onFailedChange = { failed = it }
                )
            }
        }
    }
}

/** Web `max-w-[min(28rem, …)]`; the message column is narrower on a phone. */
private val ThreadInlineAudioMaxWidth = 448.dp

private val ThreadInlineAudioIconTile = 36.dp

@Composable
private fun ThreadInlineAudioSurface(
    fileName: String,
    previewState: ThreadInlineAudioPreviewUiState?,
    previewEnabled: Boolean,
    playerActive: Boolean,
    onRetry: () -> Unit,
    onDownload: () -> Unit,
    onFailedChange: (Boolean) -> Unit
) {
    val renderMode = previewState.audioRenderMode()
    val previewFailed = !previewEnabled || renderMode == ThreadInlineAudioRenderMode.Error

    when {
        previewFailed -> ThreadInlineAudioFailedWell(onRetry = onRetry.takeIf { previewEnabled }, onDownload = onDownload)
        renderMode == ThreadInlineAudioRenderMode.Loading -> ThreadInlineAudioLoadingWell()
        renderMode == ThreadInlineAudioRenderMode.Ready -> {
            val source = previewState?.url.orEmpty()
            var playback by remember(source) { mutableStateOf(ThreadInlineAudioPlayback()) }
            var scrubTimeMs by remember(source) { mutableStateOf<Float?>(null) }
            DisposableEffect(source, playerActive) {
                onDispose {
                    if (playerActive) {
                        scrubTimeMs = null
                        playback = playback.onPlayerDetached()
                    }
                }
            }
            val playState = playback.state
            val currentTimeMs = scrubTimeMs?.toInt() ?: playback.currentTimeMs
            val totalTimeMs = playback.totalTimeMs
            val isPlaying = playState == PlayState.PLAYING
            val canPlay = source.isNotBlank()
            val playerGeneration = playback.generation

            // Keep the 1dp slot unconditional inside the card's spaced Column so toggling
            // `playerActive` never introduces a 9dp vertical layout jump.
            Box(modifier = Modifier.size(1.dp).alpha(0f)) {
                if (playerActive) {
                    key(source, playerGeneration) {
                        LocalThreadInlineAudioPlayer.current(
                            source,
                            playback.control,
                            playback.seekRequest,
                            { playback = playback.withState(playerGeneration, it) },
                            { current, total -> playback = playback.withTime(playerGeneration, current, total) },
                            Modifier.fillMaxSize()
                        )
                    }
                }
            }

            if (playState == PlayState.ERROR) {
                ThreadInlineAudioFailedWell(onRetry = onRetry, onDownload = onDownload)
            } else {
                ThreadInlineAudioControls(
                    isPlaying = isPlaying,
                    canPlay = canPlay,
                    currentTimeMs = currentTimeMs,
                    totalTimeMs = totalTimeMs,
                    fileName = fileName,
                    onTogglePlay = { playback = playback.toggle() },
                    // Scrubbing previews the time; the player only seeks on release.
                    onScrub = { scrubTimeMs = it?.toFloat() },
                    onSeek = { targetMs ->
                        scrubTimeMs = null
                        playback = playback.seekTo(targetMs)
                    }
                )
            }
            LaunchedEffect(playState == PlayState.ERROR) { onFailedChange(playState == PlayState.ERROR) }
        }
    }
    LaunchedEffect(previewFailed) { if (renderMode != ThreadInlineAudioRenderMode.Ready) onFailedChange(previewFailed) }
}

/** The player well: `fill-muted`, `rounded-control`, no edge. */
@Composable
private fun ThreadInlineAudioWell(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 32.dp)
                .background(RaftTheme.colors.fillMuted, RoundedCornerShape(RaftRadius.Control)),
        contentAlignment = Alignment.Center
    ) { content() }
}

/** Web: the well as a 32dp ghost button holding a spinner and the loading line. */
@Composable
private fun ThreadInlineAudioLoadingWell() {
    ThreadInlineAudioWell {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(RaftSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RaftSpinner(size = RaftSpinnerSize.Xs, color = RaftTheme.colors.foregroundMuted)
            RaftText(
                text = stringResource(Res.string.thread_audio_preview_loading),
                style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold),
                color = RaftTheme.colors.foregroundMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Web: a failed preview turns the well into a ghost "Download to View" button. Mobile keeps
 * a Retry beside it ([onRetry], when the preview can be fetched again).
 */
@Composable
private fun ThreadInlineAudioFailedWell(
    onRetry: (() -> Unit)?,
    onDownload: () -> Unit
) {
    ThreadInlineAudioWell {
        Row(modifier = Modifier.fillMaxWidth()) {
            if (onRetry != null) {
                RaftButton(
                    text = stringResource(Res.string.common_retry),
                    onClick = onRetry,
                    variant = RaftButtonVariant.Ghost,
                    modifier = Modifier.weight(1f),
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.RotateCcw) }
                )
            }
            RaftButton(
                text = stringResource(Res.string.thread_audio_download_to_view),
                onClick = onDownload,
                variant = RaftButtonVariant.Ghost,
                modifier = Modifier.weight(1f),
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Download) }
            )
        }
    }
}

/**
 * Web `InlineAudioPlayer` (design/patterns/audio.md): one line on the card's muted well
 * (`rounded-control`, `fill-muted`, `py-1 pr-3 pl-1`, gap 8), composed from the video bar's parts:
 * a ghost `icon-md` play / pause button (frameless), the [RaftScrubber] (no markers) and a seconds
 * [RaftTimecode] (`0:47 / 3:12`, the length in the hint colour) that never wraps. Unlike the
 * video bar it always shows the length once known. No volume: the device's is the one people use.
 */
@Composable
internal fun ThreadInlineAudioControls(
    isPlaying: Boolean,
    canPlay: Boolean,
    currentTimeMs: Int,
    totalTimeMs: Int,
    onTogglePlay: () -> Unit,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
    fileName: String = "",
    onScrub: (Int?) -> Unit = {}
) {
    val durationKnown = totalTimeMs > 0
    val current = if (durationKnown) currentTimeMs.coerceIn(0, totalTimeMs) else currentTimeMs.coerceAtLeast(0)
    val timeLabel = raftTimecodeLabel(current.toLong(), totalTimeMs.coerceAtLeast(0).toLong())
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .background(RaftTheme.colors.fillMuted, RoundedCornerShape(RaftRadius.Control))
                .padding(start = 4.dp, top = 4.dp, end = 12.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(RaftSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val playLabel =
            stringResource(if (isPlaying) Res.string.thread_audio_pause else Res.string.thread_audio_play, fileName)
        RaftIconButton(
            onClick = onTogglePlay,
            tooltip = stringResource(if (isPlaying) Res.string.common_pause else Res.string.common_play),
            contentDescription = playLabel,
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Md,
            enabled = canPlay
        ) { RaftSlotIcon(if (isPlaying) RaftLucideIconName.Pause else RaftLucideIconName.Play) }
        RaftScrubber(
            positionMs = current.toLong(),
            durationMs = totalTimeMs.coerceAtLeast(0).toLong(),
            enabled = canPlay,
            // Scrubbing previews the time; the player only seeks on release.
            onValueChange = { onScrub(it?.toInt()) },
            onValueCommitted = { onSeek(it.toInt()) },
            contentDescription = stringResource(Res.string.thread_audio_seek, fileName),
            stateDescription = timeLabel,
            modifier = Modifier.weight(1f)
        )
        RaftTimecode(
            currentMs = current.toLong(),
            durationMs = totalTimeMs.toLong().takeIf { durationKnown },
            precision = RaftTimecodePrecision.Seconds
        )
    }
}
