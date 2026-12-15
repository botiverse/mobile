package build.raft.app.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import build.raft.app.RaftBackHandler
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.base.BridgeModule
import build.raft.app.components.RaftSlotIcon
import build.raft.app.currentRaftEffectiveDateTimeContext
import build.raft.app.data.AttachmentPreviewContent
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.IndexedVoiceCallTurn
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.VoiceCallRecordMetadata
import build.raft.app.data.VoiceCallTranscriptLocation
import build.raft.app.data.VoiceCallTranscriptRole
import build.raft.app.data.VoiceCallTranscriptTurn
import build.raft.app.data.filterVoiceCallTranscriptTurns
import build.raft.app.data.formatVoiceCallDuration
import build.raft.app.data.formatVoiceCallTurnForCopy
import build.raft.app.data.parseSharedAttachmentPreview
import build.raft.app.data.parseVoiceCallTranscript
import build.raft.app.data.readVoiceCallRecordMetadataFromMetadata
import build.raft.app.data.splitVoiceCallHighlightSegments
import build.raft.app.data.totalVoiceCallTranscriptMatches
import build.raft.app.model.RaftTimeContext
import build.raft.app.raftLocalizedShortMonth
import build.raft.app.resources.*
import build.raft.app.taskHeadDateTime
import build.raft.designsystem.components.LocalRaftBarButtons
import build.raft.designsystem.components.RaftBackButton
import build.raft.designsystem.components.RaftBackButtonDefaults
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftSkeletonVariant
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldClearAction
import build.raft.designsystem.components.RaftTextFieldSize
import build.raft.designsystem.components.RaftWindowDialog
import build.raft.designsystem.components.RaftWindowDialogProperties
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftUiThemeColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal const val ThreadVoiceCallRecordViewerRootTag: String = "voice-call-record-viewer"
internal const val ThreadVoiceCallRecordViewerSearchTag: String = "voice-call-record-search"
internal const val ThreadVoiceCallRecordViewerMatchCountTag: String = "voice-call-record-match-count"
internal const val ThreadVoiceCallRecordViewerLoadingTag: String = "voice-call-record-loading"
internal const val ThreadVoiceCallRecordViewerErrorTag: String = "voice-call-record-error"
internal const val ThreadVoiceCallRecordViewerEmptyTag: String = "voice-call-record-empty"
internal const val ThreadVoiceCallRecordViewerFallbackTag: String = "voice-call-record-plain-fallback"
internal const val ThreadVoiceCallRecordViewerTurnsTag: String = "voice-call-record-turns"

private val VoiceCallViewerMaxContentWidth = 720.dp

/** Target open in [ThreadVoiceCallRecordViewerHost], strictly keyed by `messageId`. */
internal data class ThreadVoiceCallRecordViewerTarget(
    val messageId: String,
    val fallbackMessage: RaftThreadMessageItem,
)

/** Page-scoped host for opening and auto-closing the full-screen call transcript viewer. */
@Stable
internal class ThreadVoiceCallRecordViewerHost {
    var target: ThreadVoiceCallRecordViewerTarget? by mutableStateOf(null)
        private set
    internal var sawLiveMessageInTimeline: Boolean by mutableStateOf(false)
        private set

    fun open(message: RaftThreadMessageItem) {
        if (message.isRetracted || message.hiddenForMe) return
        val metadata = readVoiceCallRecordMetadataFromMetadata(message.metadata) ?: return
        if (!metadata.canOpenTranscript) return
        sawLiveMessageInTimeline = false
        target = ThreadVoiceCallRecordViewerTarget(messageId = message.id, fallbackMessage = message)
    }

    fun markSawLiveMessage() {
        sawLiveMessageInTimeline = true
    }

    fun close() {
        target = null
        sawLiveMessageInTimeline = false
    }
}

internal val LocalThreadVoiceCallRecordViewerHost =
    compositionLocalOf<ThreadVoiceCallRecordViewerHost?> { null }

@Composable
internal fun rememberThreadVoiceCallRecordViewerHost(
    threadInstanceKey: String,
): ThreadVoiceCallRecordViewerHost =
    remember(threadInstanceKey) { ThreadVoiceCallRecordViewerHost() }

/**
 * Pure lifecycle decision matching Web `voiceCallRecordViewerStore.ts`:
 * auto-closes the viewer when the backing DM message is locally deleted, hidden for me,
 * retracted, loses valid `voice-call-record` metadata, or disappears from an already-loaded
 * timeline that previously held it.
 */
internal fun shouldCloseVoiceCallRecordViewer(
    targetMessageId: String,
    liveMessage: RaftThreadMessageItem?,
    isPendingLocalDelete: Boolean,
    sawLiveMessageInTimeline: Boolean,
    timelineHasLoadedMessages: Boolean,
): Boolean {
    if (isPendingLocalDelete) return true
    if (liveMessage != null) {
        if (liveMessage.isRetracted || liveMessage.hiddenForMe) return true
        val metadata = readVoiceCallRecordMetadataFromMetadata(liveMessage.metadata)
        if (metadata == null || !metadata.canOpenTranscript) return true
        return false
    }
    return sawLiveMessageInTimeline && timelineHasLoadedMessages
}

/** Loaded state of `GET attachments/:id/preview` for `transcriptLocation == "attachment"`. */
internal data class VoiceCallTranscriptAttachmentState(
    val attachmentId: String? = null,
    val loading: Boolean = false,
    val text: String? = null,
    val truncated: Boolean = false,
    val error: Boolean = false,
    val errorTraceId: String? = null,
)

/**
 * Full-screen overlay host mounted on `ThreadPage` (`#wg-live:#81`):
 * - Strictly keyed by `messageId` (never calls a separate `callId` endpoint).
 * - Reads inline `message.body` for `transcriptLocation == "inline"`, or fetches the message's
 *   linked `call-transcript.txt` via authenticated `GET attachments/:id/preview`.
 * - Auto-closes whenever the backing DM message is deleted, retracted, or hidden for the viewer.
 */
@Composable
internal fun ThreadVoiceCallRecordViewerOverlay(
    host: ThreadVoiceCallRecordViewerHost,
    timelineSlice: ThreadTimelineSlice,
    pendingLocalDeletes: ThreadPendingLocalDeletes,
    networkClient: RaftNetworkClient,
    bridge: BridgeModule,
    onDownloadAttachment: ((RaftThreadAttachmentItem) -> Unit)? = null,
) {
    val activeTarget = host.target ?: return
    val liveMessage =
        remember(activeTarget.messageId, timelineSlice.messages, timelineSlice.originMessage) {
            timelineSlice.messages.firstOrNull { it.id == activeTarget.messageId }
                ?: timelineSlice.originMessage?.takeIf { it.id == activeTarget.messageId }
        }
    val isPendingDelete =
        activeTarget.messageId in pendingLocalDeletes.forEveryone ||
            activeTarget.messageId in pendingLocalDeletes.hiddenForMe
    val timelineHasLoadedMessages = timelineSlice.messages.isNotEmpty()
    val shouldClose =
        shouldCloseVoiceCallRecordViewer(
            targetMessageId = activeTarget.messageId,
            liveMessage = liveMessage,
            isPendingLocalDelete = isPendingDelete,
            sawLiveMessageInTimeline = host.sawLiveMessageInTimeline,
            timelineHasLoadedMessages = timelineHasLoadedMessages,
        )
    LaunchedEffect(activeTarget.messageId, liveMessage != null, shouldClose) {
        if (shouldClose) {
            host.close()
        } else if (liveMessage != null) {
            host.markSawLiveMessage()
        }
    }
    if (shouldClose) return

    val message = liveMessage ?: activeTarget.fallbackMessage
    val metadata = remember(message.metadata) { readVoiceCallRecordMetadataFromMetadata(message.metadata) } ?: return
    val effectiveAttachments =
        if (liveMessage != null && liveMessage.attachments.isNotEmpty()) {
            liveMessage.attachments
        } else {
            activeTarget.fallbackMessage.attachments
        }
    val needsAttachment = metadata.transcriptLocation == VoiceCallTranscriptLocation.Attachment
    val transcriptAttachment =
        remember(effectiveAttachments, needsAttachment) {
            if (needsAttachment) findThreadVoiceCallTranscriptAttachment(effectiveAttachments) else null
        }
    val attachmentId = transcriptAttachment?.id?.takeIf { it.isNotBlank() }

    var retryNonce by remember(activeTarget.messageId, attachmentId) { mutableIntStateOf(0) }
    var attachmentState by remember(activeTarget.messageId, attachmentId) {
        mutableStateOf(
            VoiceCallTranscriptAttachmentState(
                attachmentId = attachmentId,
                loading = needsAttachment && attachmentId != null,
                error = needsAttachment && attachmentId == null,
            )
        )
    }

    LaunchedEffect(activeTarget.messageId, attachmentId, needsAttachment, retryNonce) {
        if (!needsAttachment) {
            attachmentState = VoiceCallTranscriptAttachmentState()
            return@LaunchedEffect
        }
        if (attachmentId == null) {
            attachmentState = VoiceCallTranscriptAttachmentState(error = true)
            return@LaunchedEffect
        }
        attachmentState = VoiceCallTranscriptAttachmentState(attachmentId = attachmentId, loading = true)
        val response =
            try {
                networkClient.request(
                    priority = DataRequestPriority.Visible,
                    path = "attachments/$attachmentId/preview",
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                attachmentState =
                    VoiceCallTranscriptAttachmentState(
                        attachmentId = attachmentId,
                        loading = false,
                        error = true,
                    )
                return@LaunchedEffect
            }
        val responseBody = response.bodyText
        val preview =
            if (response.code in 200..299 && !responseBody.isNullOrBlank()) {
                parseSharedAttachmentPreview(responseBody)
            } else {
                null
            }
        val textContent = preview?.takeIf { it.isOk }?.content as? AttachmentPreviewContent.Text
        attachmentState =
            if (textContent != null) {
                VoiceCallTranscriptAttachmentState(
                    attachmentId = attachmentId,
                    loading = false,
                    text = textContent.text,
                    truncated = preview.truncated,
                    error = false,
                )
            } else {
                VoiceCallTranscriptAttachmentState(
                    attachmentId = attachmentId,
                    loading = false,
                    error = true,
                    errorTraceId = response.traceId,
                )
            }
    }

    val rawTranscriptText =
        when (metadata.transcriptLocation) {
            VoiceCallTranscriptLocation.Attachment -> attachmentState.text.orEmpty()
            VoiceCallTranscriptLocation.Inline -> message.body
            VoiceCallTranscriptLocation.None -> ""
        }

    val copiedAllLabel = stringResource(Res.string.common_copied)
    val copiedTurnLabel = stringResource(Res.string.voice_call_record_copied_turn)

    RaftWindowDialog(
        onDismissRequest = { host.close() },
        properties =
            RaftWindowDialogProperties(
                dismissOnBackPress = true,
                drawScrim = false,
                platformTransition = false,
            ),
    ) {
        RaftBackHandler(enabled = true, label = "voice_call_record_viewer") {
            host.close()
        }
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(RaftTheme.colors.layerCanvas)
                    .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            ThreadVoiceCallRecordViewerSurface(
                metadata = metadata,
                rawTranscriptText = rawTranscriptText,
                loading = attachmentState.loading,
                loadError = attachmentState.error,
                loadErrorTraceId = attachmentState.errorTraceId,
                previewTruncated = attachmentState.truncated && transcriptAttachment != null,
                canDownload = transcriptAttachment != null && onDownloadAttachment != null,
                onRetry = { retryNonce += 1 },
                onCopyFullTranscript = { text ->
                    bridge.copyToPasteboard(text)
                    bridge.briefToast(copiedAllLabel)
                },
                onCopyTurn = { text ->
                    bridge.copyToPasteboard(text)
                    bridge.briefToast(copiedTurnLabel)
                },
                onDownload = {
                    transcriptAttachment?.let { att -> onDownloadAttachment?.invoke(att) }
                },
                onClose = { host.close() },
            )
        }
    }
}

/**
 * Pure presentation surface for the full-screen call transcript viewer (`#wg-live:#81`).
 *
 * Applies all 6 finalized Jasper design simplifications (`#wg-live:#80 msg=66755b28`):
 * 1. No Reading/Raw toggle (top bar Copy & Download handle raw text).
 * 2. No speaker filter (search is enough).
 * 3. No header "Transcript saved" green badge and no "N turns" badge.
 * 4. No duplicate Download button in the body (top bar actions only).
 * 5. No 10px "You" micro-badge (caller vs agent distinguished cleanly by speaker name semantic color).
 * 6. No click-to-highlight bar or native tooltip on timestamps.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThreadVoiceCallRecordViewerSurface(
    metadata: VoiceCallRecordMetadata,
    rawTranscriptText: String,
    loading: Boolean,
    loadError: Boolean,
    loadErrorTraceId: String?,
    previewTruncated: Boolean,
    canDownload: Boolean,
    onRetry: () -> Unit,
    onCopyFullTranscript: (String) -> Unit,
    onCopyTurn: (String) -> Unit,
    onDownload: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    timeContext: RaftTimeContext? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val controls = RaftTheme.controls
    val effectiveTimeContext = currentRaftEffectiveDateTimeContext(timeContext)

    var searchQuery by remember(metadata.callId) { mutableStateOf("") }
    var copiedAll by remember(metadata.callId) { mutableStateOf(false) }
    var copiedTurnIndex by remember(metadata.callId) { mutableStateOf<Int?>(null) }

    LaunchedEffect(copiedAll) {
        if (!copiedAll) return@LaunchedEffect
        delay(1400L)
        copiedAll = false
    }
    LaunchedEffect(copiedTurnIndex) {
        if (copiedTurnIndex == null) return@LaunchedEffect
        delay(1400L)
        copiedTurnIndex = null
    }

    val indexedTurns =
        remember(rawTranscriptText, metadata.callerLabel, metadata.agentLabel) {
            parseVoiceCallTranscript(
                rawText = rawTranscriptText,
                callerLabel = metadata.callerLabel,
                agentLabel = metadata.agentLabel,
            ).mapIndexed { index, turn -> IndexedVoiceCallTurn(turn = turn, originalIndex = index) }
        }
    val trimmedQuery = searchQuery.trim()
    val hasUnparsedFallback = indexedTurns.isEmpty() && rawTranscriptText.trim().isNotEmpty()
    val filteredTurns =
        remember(indexedTurns, trimmedQuery) {
            filterVoiceCallTranscriptTurns(indexedTurns, trimmedQuery)
        }
    val totalMatches =
        remember(filteredTurns, rawTranscriptText, hasUnparsedFallback, trimmedQuery) {
            totalVoiceCallTranscriptMatches(
                filteredTurns = filteredTurns,
                rawTranscriptText = rawTranscriptText,
                hasUnparsedFallback = hasUnparsedFallback,
                rawQuery = trimmedQuery,
            )
        }

    val durationText = formatVoiceCallDuration(metadata.durationSec)
    val headerTitle =
        if (metadata.interrupted) {
            stringResource(Res.string.voice_call_record_interrupted_title, durationText)
        } else {
            stringResource(Res.string.voice_call_record_title, durationText)
        }
    val dateParts = remember(metadata.startedAt, effectiveTimeContext) {
        taskHeadDateTime(metadata.startedAt, effectiveTimeContext)
    }
    val dateLabel =
        dateParts?.let { parts ->
            stringResource(Res.string.settings_compact_month_day, raftLocalizedShortMonth(parts.month), parts.day)
        }.orEmpty()
    val clockRange = formatVoiceCallLocalTimeRange(metadata.startedAt, metadata.endedAt, effectiveTimeContext)
    val timeRangeText =
        listOf(dateLabel, clockRange).filter { it.isNotEmpty() }.joinToString(" ")

    val matchCountLabel =
        if (totalMatches == 1) {
            stringResource(Res.string.voice_call_record_search_matches_one, totalMatches)
        } else {
            stringResource(Res.string.voice_call_record_search_matches_other, totalMatches)
        }

    CompositionLocalProvider(LocalRaftSurfaceColor provides colors.layerCanvas) {
        Column(
            modifier =
                modifier
                    .fillMaxSize()
                    .background(colors.layerCanvas)
                    .testTag(ThreadVoiceCallRecordViewerRootTag),
        ) {
            // Top bar: Back + title + Copy + optional Download (top bar only; no body duplicate).
            CompositionLocalProvider(LocalRaftBarButtons provides true) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = controls.headHeight)
                            .padding(
                                start = RaftBackButtonDefaults.EdgeInset,
                                end = RaftBackButtonDefaults.EdgeInset,
                                top = 6.dp,
                                bottom = 6.dp,
                            ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftBackButton(
                        onClick = onClose,
                        label = stringResource(Res.string.common_back),
                    )
                    RaftText(
                        text = headerTitle,
                        modifier = Modifier.weight(1f),
                        style = typography.headline,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (rawTranscriptText.isNotBlank()) {
                        val copyLabel =
                            if (copiedAll) {
                                stringResource(Res.string.common_copied)
                            } else {
                                stringResource(Res.string.common_copy)
                            }
                        RaftIconButton(
                            onClick = {
                                onCopyFullTranscript(rawTranscriptText)
                                copiedAll = true
                            },
                            tooltip = copyLabel,
                            contentDescription = copyLabel,
                            variant = RaftButtonVariant.Ghost,
                            size = RaftIconButtonSize.Lg,
                        ) {
                            RaftSlotIcon(
                                if (copiedAll) RaftLucideIconName.Check else RaftLucideIconName.Copy,
                            )
                        }
                    }
                    if (canDownload) {
                        val downloadLabel = stringResource(Res.string.file_preview_action_download)
                        RaftIconButton(
                            onClick = onDownload,
                            tooltip = downloadLabel,
                            contentDescription = downloadLabel,
                            variant = RaftButtonVariant.Ghost,
                            size = RaftIconButtonSize.Lg,
                        ) {
                            RaftSlotIcon(RaftLucideIconName.Download)
                        }
                    }
                }
            }
            RaftSeparator()

            // Masthead (no "Transcript saved" badge, no "N turns" count).
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier =
                        Modifier
                            .widthIn(max = VoiceCallViewerMaxContentWidth)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RaftText(
                        text = stringResource(Res.string.voice_call_record_dialog_heading, metadata.agentLabel),
                        style = typography.headline,
                        color = colors.foreground,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (timeRangeText.isNotEmpty()) {
                            RaftText(
                                text = timeRangeText,
                                style = typography.monoMeta,
                                color = colors.foregroundHint,
                            )
                        }
                        RaftText(
                            text = stringResource(Res.string.voice_call_record_meta_duration, durationText),
                            style = typography.monoMeta,
                            color = colors.foregroundHint,
                        )
                        RaftText(
                            text = stringResource(Res.string.voice_call_record_meta_visibility),
                            style = typography.monoMeta,
                            color = colors.foregroundHint,
                        )
                    }
                    if (metadata.truncated) {
                        RaftBanner(
                            description = stringResource(Res.string.voice_call_record_truncated_notice),
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Sm,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    if (previewTruncated) {
                        RaftBanner(
                            description = stringResource(Res.string.voice_call_record_preview_truncated_notice),
                            status = RaftBannerStatus.Info,
                            size = RaftBannerSize.Sm,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }

            // Pinned Search Bar (no Reading/Raw toggle, no speaker filter).
            RaftSeparator()
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(colors.layerCanvas)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                RaftTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = stringResource(Res.string.voice_call_record_search_placeholder),
                    size = RaftTextFieldSize.Md,
                    modifier =
                        Modifier
                            .widthIn(max = VoiceCallViewerMaxContentWidth)
                            .fillMaxWidth()
                            .testTag(ThreadVoiceCallRecordViewerSearchTag),
                    leading = {
                        RaftSlotIcon(
                            name = RaftLucideIconName.Search,
                            size = 16.dp,
                            color = colors.foregroundHint,
                        )
                    },
                    trailing =
                        if (trimmedQuery.isNotEmpty()) {
                            {
                                RaftText(
                                    text = matchCountLabel,
                                    style = typography.monoMeta,
                                    color = colors.foregroundHint,
                                    modifier = Modifier.testTag(ThreadVoiceCallRecordViewerMatchCountTag),
                                )
                            }
                        } else {
                            null
                        },
                    trailingAction =
                        if (searchQuery.isNotEmpty()) {
                            {
                                RaftTextFieldClearAction(onClear = { searchQuery = "" })
                            }
                        } else {
                            null
                        },
                )
            }
            RaftSeparator()

            // Transcript Body
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.TopCenter,
            ) {
                when {
                    loading -> {
                        Column(
                            modifier =
                                Modifier
                                    .widthIn(max = VoiceCallViewerMaxContentWidth)
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 20.dp)
                                    .testTag(ThreadVoiceCallRecordViewerLoadingTag),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RaftText(
                                text = stringResource(Res.string.voice_call_record_loading),
                                style = typography.callout,
                                color = colors.foregroundMuted,
                            )
                            RaftSkeleton(variant = RaftSkeletonVariant.Line, modifier = Modifier.fillMaxWidth(0.75f))
                            RaftSkeleton(variant = RaftSkeletonVariant.Line, modifier = Modifier.fillMaxWidth(0.85f))
                            RaftSkeleton(variant = RaftSkeletonVariant.Line, modifier = Modifier.fillMaxWidth(0.65f))
                        }
                    }

                    loadError -> {
                        Column(
                            modifier =
                                Modifier
                                    .widthIn(max = VoiceCallViewerMaxContentWidth)
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 20.dp)
                                    .testTag(ThreadVoiceCallRecordViewerErrorTag),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            RaftBanner(
                                description = stringResource(Res.string.voice_call_record_load_error),
                                status = RaftBannerStatus.Warning,
                                size = RaftBannerSize.Sm,
                                action = {
                                    RaftButton(
                                        text = stringResource(Res.string.common_retry),
                                        onClick = onRetry,
                                        variant = RaftButtonVariant.Default,
                                        size = RaftButtonSize.Md,
                                    )
                                },
                            )
                            RaftTraceIdNote(traceId = loadErrorTraceId)
                        }
                    }

                    hasUnparsedFallback && trimmedQuery.isNotEmpty() && totalMatches == 0 -> {
                        RaftEmptyState(
                            title = stringResource(Res.string.voice_call_record_empty_search_title),
                            description = stringResource(Res.string.voice_call_record_empty_search_description),
                            modifier = Modifier.testTag(ThreadVoiceCallRecordViewerEmptyTag),
                        )
                    }

                    hasUnparsedFallback -> {
                        val highlighted =
                            remember(rawTranscriptText, searchQuery, colors.brandSoft, colors.foreground) {
                                buildVoiceCallHighlightedText(rawTranscriptText, searchQuery, colors)
                            }
                        LazyColumn(
                            modifier =
                                Modifier
                                    .widthIn(max = VoiceCallViewerMaxContentWidth)
                                    .fillMaxWidth()
                                    .testTag(ThreadVoiceCallRecordViewerFallbackTag),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        ) {
                            item(key = "plain-fallback") {
                                RaftText(
                                    text = highlighted,
                                    style = typography.callout,
                                    color = colors.foreground,
                                )
                            }
                        }
                    }

                    filteredTurns.isEmpty() -> {
                        RaftEmptyState(
                            title = stringResource(Res.string.voice_call_record_empty_search_title),
                            description = stringResource(Res.string.voice_call_record_empty_search_description),
                            modifier = Modifier.testTag(ThreadVoiceCallRecordViewerEmptyTag),
                        )
                    }

                    else -> {
                        LazyColumn(
                            modifier =
                                Modifier
                                    .widthIn(max = VoiceCallViewerMaxContentWidth)
                                    .fillMaxWidth()
                                    .testTag(ThreadVoiceCallRecordViewerTurnsTag),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(
                                items = filteredTurns,
                                key = { _, entry -> "${entry.turn.timestamp}-${entry.originalIndex}" },
                            ) { displayIndex, entry ->
                                VoiceCallTranscriptTurnRow(
                                    turn = entry.turn,
                                    originalIndex = entry.originalIndex,
                                    displayIndex = displayIndex,
                                    searchQuery = searchQuery,
                                    isCopied = copiedTurnIndex == entry.originalIndex,
                                    onCopy = { turn, idx ->
                                        onCopyTurn(formatVoiceCallTurnForCopy(turn))
                                        copiedTurnIndex = idx
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceCallTranscriptTurnRow(
    turn: VoiceCallTranscriptTurn,
    originalIndex: Int,
    displayIndex: Int,
    searchQuery: String,
    isCopied: Boolean,
    onCopy: (VoiceCallTranscriptTurn, Int) -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val isCaller = turn.role == VoiceCallTranscriptRole.Caller
    val speakerColor = if (isCaller) colors.foregroundMuted else colors.foreground
    val highlightedSpeaker =
        remember(turn.speaker, searchQuery, colors.brandSoft, colors.foreground) {
            buildVoiceCallHighlightedText(turn.speaker, searchQuery, colors)
        }
    val highlightedBody =
        remember(turn.text, searchQuery, colors.brandSoft, colors.foreground) {
            buildVoiceCallHighlightedText(turn.text, searchQuery, colors)
        }
    val copyLabel =
        if (isCopied) {
            stringResource(Res.string.voice_call_record_copied_turn)
        } else {
            stringResource(Res.string.voice_call_record_copy_turn)
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .testTag("voice-call-record-turn-$displayIndex"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RaftText(
            text = turn.timestamp,
            style = typography.monoMeta,
            color = colors.foregroundHint,
            modifier = Modifier.widthIn(min = 48.dp).padding(top = 2.dp),
            maxLines = 1,
            softWrap = false,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            RaftText(
                text = highlightedSpeaker,
                style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = speakerColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Pure plain text rendering: never converts spoken @mentions or markdown into links.
            RaftText(
                text = highlightedBody,
                style = typography.callout,
                color = colors.foreground,
            )
        }
        RaftIconButton(
            onClick = { onCopy(turn, originalIndex) },
            tooltip = copyLabel,
            contentDescription = copyLabel,
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Sm,
        ) {
            RaftSlotIcon(
                name = if (isCopied) RaftLucideIconName.Check else RaftLucideIconName.Copy,
                size = 14.dp,
                color = if (isCopied) colors.foreground else colors.foregroundHint,
            )
        }
    }
}

private fun buildVoiceCallHighlightedText(
    text: String,
    query: String,
    colors: RaftUiThemeColors,
): AnnotatedString {
    val segments = splitVoiceCallHighlightSegments(text, query)
    return buildAnnotatedString {
        for (segment in segments) {
            if (segment.match) {
                withStyle(SpanStyle(background = colors.brandSoft, color = colors.foreground)) {
                    append(segment.text)
                }
            } else {
                append(segment.text)
            }
        }
    }
}
