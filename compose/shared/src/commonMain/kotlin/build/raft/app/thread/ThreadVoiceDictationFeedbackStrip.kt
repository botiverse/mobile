package build.raft.app.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.RaftPrivacyMode
import build.raft.app.data.VOICE_DICTATION_FEEDBACK_AUTO_DISMISS_MS
import build.raft.app.data.VOICE_DICTATION_FEEDBACK_PATH
import build.raft.app.data.VOICE_DICTATION_FEEDBACK_THANKS_DISMISS_MS
import build.raft.app.data.VOICE_FEEDBACK_NOTE_MAX_CHARS
import build.raft.app.data.VoiceDictationFeedbackRequest
import build.raft.app.data.VoiceDictationFeedbackTarget
import build.raft.app.data.VoiceFeedbackRating
import build.raft.app.data.VoiceFeedbackSample
import build.raft.app.data.VoiceFeedbackSubmitFailure
import build.raft.app.data.VoiceFeedbackSubmitOutcome
import build.raft.app.data.VoiceFeedbackTag
import build.raft.app.data.voiceFeedbackAllowed
import build.raft.app.network.raftValidTraceIdOrNull
import build.raft.app.resources.*
import build.raft.app.voice.VoiceFeedbackTagChip
import build.raft.app.voice.voiceFeedbackFailureMessage
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckboxIndicator
import build.raft.designsystem.components.RaftCloseButton
import build.raft.designsystem.components.RaftCloseButtonSize
import build.raft.designsystem.components.RaftDismissOnPageCover
import build.raft.designsystem.components.RaftSelectionSafePopup
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldSize
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Internal-only post-dictation bidirectional floating feedback overlay (`voice_feedback_sample_v0`,
// `#wg-live:0cf4c42b` / `#wg-call:#7`), mirroring web `DictationFeedbackOverlay` 1:1.

internal const val ThreadVoiceDictationFeedbackStripTestTag: String = "composer-voice-dictation-feedback"
internal const val ThreadVoiceDictationFeedbackGoodTestTag: String = "composer-voice-dictation-feedback-good"
internal const val ThreadVoiceDictationFeedbackOpenTestTag: String = "composer-voice-dictation-feedback-open"
internal const val ThreadVoiceDictationFeedbackDismissTestTag: String = "composer-voice-dictation-feedback-dismiss"
internal const val ThreadVoiceDictationFeedbackNoteTestTag: String = "composer-voice-dictation-feedback-note"
internal const val ThreadVoiceDictationFeedbackConsentTestTag: String = "composer-voice-dictation-feedback-consent"
internal const val ThreadVoiceDictationFeedbackSubmitTestTag: String = "composer-voice-dictation-feedback-submit"
internal const val ThreadVoiceDictationFeedbackCancelTestTag: String = "composer-voice-dictation-feedback-cancel"
internal const val ThreadVoiceDictationFeedbackSavedTestTag: String = "composer-voice-dictation-feedback-saved"
internal const val ThreadVoiceDictationFeedbackErrorTestTag: String = "composer-voice-dictation-feedback-error"

internal fun threadVoiceDictationFeedbackTagTestTag(tag: VoiceFeedbackTag): String =
    "composer-voice-dictation-feedback-tag-${tag.wire}"

private val VoiceDictationFeedbackAnchorGap = 8.dp
private val VoiceDictationFeedbackEdgeMargin = 8.dp
private val VoiceDictationFeedbackMaxWidth = 440.dp

/** Closed tag options shown in the post-dictation bad-case reporting form (web parity order). */
internal val VoiceDictationFeedbackTagOptions: List<VoiceFeedbackTag> =
    listOf(
        VoiceFeedbackTag.WrongWord,
        VoiceFeedbackTag.BadRefine,
        VoiceFeedbackTag.TooSlow,
        VoiceFeedbackTag.CutOff,
        VoiceFeedbackTag.Other,
    )

/**
 * Strict fail-closed visibility gate for the internal-only post-dictation feedback overlay:
 * visible ONLY when a recent dictation target exists, `voice_feedback_sample_v0` is ON for the
 * server, `RAFT_PRIVACY_MODE` is explicitly [RaftPrivacyMode.Off], and no higher-priority dictation
 * error, low-quota banner, or active dictation session is on screen.
 */
internal fun canShowVoiceDictationFeedbackStrip(
    recentFeedbackTarget: VoiceDictationFeedbackTarget?,
    sampleFeedbackEnabled: Boolean,
    privacyMode: RaftPrivacyMode,
    hasError: Boolean,
    isDictationActive: Boolean,
    showLowQuota: Boolean,
): Boolean =
    recentFeedbackTarget != null &&
        sampleFeedbackEnabled &&
        voiceFeedbackAllowed(privacyMode) &&
        !hasError &&
        !isDictationActive &&
        !showLowQuota

/**
 * Floating post-dictation feedback overlay anchored directly above the composer card with zero
 * inline layout height (never shifts the message list). Uses a non-focusable popup while collapsed
 * or showing "Thanks" so composer focus and the open keyboard stay untouched, and switches to a
 * focusable popup when expanded so the optional note [RaftTextField] accepts keyboard input cleanly.
 */
@Composable
internal fun ThreadVoiceDictationFeedbackOverlay(
    target: VoiceDictationFeedbackTarget,
    composerWidthPx: Int,
    stackedAbovePx: Int,
    onDismiss: () -> Unit,
    onAutoDismiss: () -> Unit,
    onSubmitted: () -> Unit,
    onSavedDismiss: () -> Unit,
    onPageCoverDismiss: () -> Unit,
    onSubmit: suspend (serverId: String, request: VoiceDictationFeedbackRequest) -> VoiceFeedbackSubmitOutcome,
    autoDismissMs: Long = VOICE_DICTATION_FEEDBACK_AUTO_DISMISS_MS,
    thanksDismissMs: Long = VOICE_DICTATION_FEEDBACK_THANKS_DISMISS_MS,
) {
    RaftDismissOnPageCover(onPageCoverDismiss)

    val density = LocalDensity.current
    val gapPx = with(density) { VoiceDictationFeedbackAnchorGap.roundToPx() }
    val edgePx = with(density) { VoiceDictationFeedbackEdgeMargin.roundToPx() }
    val positionProvider =
        remember(gapPx, edgePx, stackedAbovePx) {
            ThreadVoiceDictationFeedbackPositionProvider(
                gapPx = gapPx,
                edgePx = edgePx,
                stackedAbovePx = stackedAbovePx,
            )
        }
    val widthModifier =
        if (composerWidthPx > 0) {
            val targetWidth = with(density) { composerWidthPx.toDp() }.coerceAtMost(VoiceDictationFeedbackMaxWidth)
            Modifier.width(targetWidth)
        } else {
            Modifier.widthIn(max = VoiceDictationFeedbackMaxWidth)
        }

    ThreadVoiceDictationFeedbackSessionHost(
        target = target,
        onDismiss = onDismiss,
        onAutoDismiss = onAutoDismiss,
        onSubmitted = onSubmitted,
        onSavedDismiss = onSavedDismiss,
        onSubmit = onSubmit,
        autoDismissMs = autoDismissMs,
        thanksDismissMs = thanksDismissMs,
    ) { state ->
        val popupFocusable = state.expanded && !state.saved
        // Re-key the popup window when `focusable` flips so Android/Robolectric attaches the
        // expanded window with focusable flags from frame 1 (enabling note TextField input)
        // while all form state stays preserved outside this key.
        key(popupFocusable) {
            RaftSelectionSafePopup(
                popupPositionProvider = positionProvider,
                onDismissRequest = {
                    if (popupFocusable && !state.submitting) {
                        state.onCancelIssueForm()
                    }
                },
                properties =
                    PopupProperties(
                        focusable = popupFocusable,
                        dismissOnBackPress = popupFocusable,
                        dismissOnClickOutside = false,
                    ),
            ) {
                ThreadVoiceDictationFeedbackCard(
                    state = state,
                    floating = true,
                    modifier = widthModifier,
                )
            }
        }
    }
}

/**
 * Standalone post-dictation bidirectional feedback card composable (for direct tests/previews).
 * Production composer surfaces mount [ThreadVoiceDictationFeedbackOverlay] so the card floats
 * above the composer with zero layout shift.
 */
@Composable
internal fun ThreadVoiceDictationFeedbackStrip(
    target: VoiceDictationFeedbackTarget,
    onDismiss: () -> Unit,
    onSubmit: suspend (serverId: String, request: VoiceDictationFeedbackRequest) -> VoiceFeedbackSubmitOutcome,
    modifier: Modifier = Modifier,
    onAutoDismiss: () -> Unit = onDismiss,
    onSubmitted: () -> Unit = {},
    onSavedDismiss: () -> Unit = onDismiss,
    autoDismissMs: Long = VOICE_DICTATION_FEEDBACK_AUTO_DISMISS_MS,
    thanksDismissMs: Long = VOICE_DICTATION_FEEDBACK_THANKS_DISMISS_MS,
    floating: Boolean = false,
) {
    ThreadVoiceDictationFeedbackSessionHost(
        target = target,
        onDismiss = onDismiss,
        onAutoDismiss = onAutoDismiss,
        onSubmitted = onSubmitted,
        onSavedDismiss = onSavedDismiss,
        onSubmit = onSubmit,
        autoDismissMs = autoDismissMs,
        thanksDismissMs = thanksDismissMs,
    ) { state ->
        ThreadVoiceDictationFeedbackCard(
            state = state,
            floating = floating,
            modifier = modifier.fillMaxWidth(),
        )
    }
}

private class ThreadVoiceDictationFeedbackCardState(
    val expanded: Boolean,
    val selectedTags: List<VoiceFeedbackTag>,
    val note: String,
    val includeSample: Boolean,
    val submitting: Boolean,
    val submittingRating: VoiceFeedbackRating?,
    val saved: Boolean,
    val failure: VoiceFeedbackSubmitFailure?,
    val onSubmitGood: () -> Unit,
    val onOpenIssueForm: () -> Unit,
    val onCancelIssueForm: () -> Unit,
    val onToggleTag: (VoiceFeedbackTag) -> Unit,
    val onNoteChange: (String) -> Unit,
    val onToggleIncludeSample: () -> Unit,
    val onSubmitBad: () -> Unit,
    val onManualDismiss: () -> Unit,
    val onSavedDismiss: () -> Unit,
)

@Composable
private fun ThreadVoiceDictationFeedbackSessionHost(
    target: VoiceDictationFeedbackTarget,
    onDismiss: () -> Unit,
    onAutoDismiss: () -> Unit,
    onSubmitted: () -> Unit,
    onSavedDismiss: () -> Unit,
    onSubmit: suspend (serverId: String, request: VoiceDictationFeedbackRequest) -> VoiceFeedbackSubmitOutcome,
    autoDismissMs: Long,
    thanksDismissMs: Long,
    content: @Composable (ThreadVoiceDictationFeedbackCardState) -> Unit,
) {
    val currentTarget by rememberUpdatedState(target)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnAutoDismiss by rememberUpdatedState(onAutoDismiss)
    val currentOnSubmitted by rememberUpdatedState(onSubmitted)
    val currentOnSavedDismiss by rememberUpdatedState(onSavedDismiss)
    val currentOnSubmit by rememberUpdatedState(onSubmit)
    val scope = rememberCoroutineScope()

    key(target.sessionId) {
        var expanded by remember { mutableStateOf(false) }
        var selectedTags by remember { mutableStateOf<List<VoiceFeedbackTag>>(emptyList()) }
        var note by remember { mutableStateOf("") }
        var includeSample by remember { mutableStateOf(false) }
        var submitting by remember { mutableStateOf(false) }
        var submittingRating by remember { mutableStateOf<VoiceFeedbackRating?>(null) }
        var saved by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf<VoiceFeedbackSubmitFailure?>(null) }

        LaunchedEffect(expanded, saved, submitting, failure, autoDismissMs) {
            if (!expanded && !saved && !submitting && failure == null && autoDismissMs > 0L) {
                delay(autoDismissMs)
                currentOnAutoDismiss()
            }
        }

        LaunchedEffect(saved, thanksDismissMs) {
            if (saved && thanksDismissMs > 0L) {
                delay(thanksDismissMs)
                currentOnSavedDismiss()
            }
        }

        fun dispatchSubmit(
            serverId: String,
            request: VoiceDictationFeedbackRequest,
            rating: VoiceFeedbackRating,
        ) {
            if (submitting) return
            submitting = true
            submittingRating = rating
            failure = null
            scope.launch {
                val outcome =
                    try {
                        currentOnSubmit(serverId, request)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        VoiceFeedbackSubmitOutcome.Refused(
                            VoiceFeedbackSubmitFailure.Failed(code = "voice_feedback_network_error"),
                        )
                    }
                submitting = false
                submittingRating = null
                when (outcome) {
                    VoiceFeedbackSubmitOutcome.Submitted -> {
                        saved = true
                        failure = null
                        currentOnSubmitted()
                    }
                    is VoiceFeedbackSubmitOutcome.Refused -> {
                        saved = false
                        failure = outcome.failure
                    }
                }
            }
        }

        content(
            ThreadVoiceDictationFeedbackCardState(
                expanded = expanded,
                selectedTags = selectedTags,
                note = note,
                includeSample = includeSample,
                submitting = submitting,
                submittingRating = submittingRating,
                saved = saved,
                failure = failure,
                onSubmitGood = {
                    val snapshot = currentTarget
                    dispatchSubmit(
                        serverId = snapshot.serverId,
                        request =
                            VoiceDictationFeedbackRequest(
                                sessionId = snapshot.sessionId,
                                rating = VoiceFeedbackRating.Good,
                            ),
                        rating = VoiceFeedbackRating.Good,
                    )
                },
                onOpenIssueForm = {
                    failure = null
                    expanded = true
                },
                onCancelIssueForm = {
                    expanded = false
                    failure = null
                },
                onToggleTag = { tag ->
                    selectedTags = if (tag in selectedTags) selectedTags - tag else selectedTags + tag
                },
                onNoteChange = { next -> note = next.take(VOICE_FEEDBACK_NOTE_MAX_CHARS) },
                onToggleIncludeSample = { includeSample = !includeSample },
                onSubmitBad = {
                    val snapshot = currentTarget
                    val trimmedNote = note.trim().takeIf { it.isNotEmpty() }?.take(VOICE_FEEDBACK_NOTE_MAX_CHARS)
                    val sample =
                        if (includeSample) {
                            VoiceFeedbackSample(
                                consent = true,
                                raw = snapshot.raw,
                                refined = snapshot.refined,
                                sent = snapshot.sent,
                            )
                        } else {
                            null
                        }
                    dispatchSubmit(
                        serverId = snapshot.serverId,
                        request =
                            VoiceDictationFeedbackRequest(
                                sessionId = snapshot.sessionId,
                                rating = VoiceFeedbackRating.Bad,
                                tags = selectedTags,
                                note = trimmedNote,
                                sample = sample,
                            ),
                        rating = VoiceFeedbackRating.Bad,
                    )
                },
                onManualDismiss = currentOnDismiss,
                onSavedDismiss = currentOnSavedDismiss,
            ),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThreadVoiceDictationFeedbackCard(
    state: ThreadVoiceDictationFeedbackCardState,
    floating: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val shape = RoundedCornerShape(if (state.expanded) RaftRadius.Container else RaftRadius.Control)
    val surfaceColor = if (floating) colors.layerPopover else colors.layerCard
    val borderColor = if (floating) colors.lineSeam else colors.lineHairline
    val elevation = if (RaftTheme.isDark) 8.dp else 4.dp
    val dismissLabel = stringResource(Res.string.thread_voice_dictation_feedback_dismiss)

    val containerModifier =
        modifier
            .testTag(ThreadVoiceDictationFeedbackStripTestTag)
            .then(if (floating) Modifier.shadow(elevation = elevation, shape = shape) else Modifier)
            .clip(shape)
            .background(surfaceColor, shape)
            .border(RaftStroke.Hairline, borderColor, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp)

    Column(
        modifier = containerModifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            state.saved -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = stringResource(Res.string.thread_voice_dictation_feedback_thanks),
                        style = typography.footnote,
                        color = colors.foregroundMuted,
                        modifier = Modifier.weight(1f).testTag(ThreadVoiceDictationFeedbackSavedTestTag),
                    )
                    RaftCloseButton(
                        onClick = state.onSavedDismiss,
                        label = dismissLabel,
                        size = RaftCloseButtonSize.Dialog,
                        modifier = Modifier.testTag(ThreadVoiceDictationFeedbackDismissTestTag),
                    )
                }
            }

            !state.expanded -> {
                CollapsedFeedbackHeaderLayout(
                    prompt = {
                        RaftText(
                            text = stringResource(Res.string.thread_voice_dictation_feedback_prompt),
                            style = typography.footnote,
                            color = colors.foregroundMuted,
                        )
                    },
                    actions = {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RaftButton(
                                text = stringResource(Res.string.thread_voice_dictation_feedback_good),
                                onClick = state.onSubmitGood,
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                                enabled = !state.submitting,
                                loading = state.submitting && state.submittingRating == VoiceFeedbackRating.Good,
                                loadingLabel = stringResource(Res.string.thread_voice_dictation_feedback_submitting),
                                leadingIcon = {
                                    RaftContentLucideIcon(
                                        name = RaftLucideIconName.ThumbsUp,
                                        size = 14.dp,
                                    )
                                },
                                modifier = Modifier.testTag(ThreadVoiceDictationFeedbackGoodTestTag),
                            )
                            RaftButton(
                                text = stringResource(Res.string.thread_voice_dictation_feedback_report),
                                onClick = state.onOpenIssueForm,
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                                enabled = !state.submitting,
                                leadingIcon = {
                                    RaftContentLucideIcon(
                                        name = RaftLucideIconName.ThumbsDown,
                                        size = 14.dp,
                                    )
                                },
                                modifier = Modifier.testTag(ThreadVoiceDictationFeedbackOpenTestTag),
                            )
                        }
                    },
                    close = {
                        RaftCloseButton(
                            onClick = state.onManualDismiss,
                            label = dismissLabel,
                            size = RaftCloseButtonSize.Dialog,
                            modifier = Modifier.testTag(ThreadVoiceDictationFeedbackDismissTestTag),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                val activeFailure = state.failure
                if (activeFailure != null) {
                    VoiceDictationFeedbackErrorBlock(failure = activeFailure)
                }
            }

            else -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = stringResource(Res.string.thread_voice_dictation_feedback_title),
                        style = typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.foreground,
                        modifier = Modifier.weight(1f),
                    )
                    RaftCloseButton(
                        onClick = state.onManualDismiss,
                        label = dismissLabel,
                        size = RaftCloseButtonSize.Dialog,
                        modifier = Modifier.testTag(ThreadVoiceDictationFeedbackDismissTestTag),
                    )
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VoiceDictationFeedbackTagOptions.forEach { tag ->
                        val selected = tag in state.selectedTags
                        VoiceFeedbackTagChip(
                            label = dictationFeedbackTagLabel(tag),
                            selected = selected,
                            enabled = !state.submitting,
                            onClick = { state.onToggleTag(tag) },
                            modifier = Modifier.testTag(threadVoiceDictationFeedbackTagTestTag(tag)),
                        )
                    }
                }

                RaftTextField(
                    value = state.note,
                    onValueChange = state.onNoteChange,
                    placeholder = stringResource(Res.string.thread_voice_dictation_feedback_note_placeholder),
                    enabled = !state.submitting,
                    size = RaftTextFieldSize.Md,
                    modifier = Modifier.fillMaxWidth().testTag(ThreadVoiceDictationFeedbackNoteTestTag),
                )

                val consentShape = RoundedCornerShape(RaftRadius.Chip)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(consentShape)
                            .raftClickable(
                                onClick = state.onToggleIncludeSample,
                                enabled = !state.submitting,
                                role = Role.Checkbox,
                                shape = consentShape,
                            )
                            .semantics { toggleableState = ToggleableState(state.includeSample) }
                            .padding(vertical = 4.dp)
                            .testTag(ThreadVoiceDictationFeedbackConsentTestTag),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftCheckboxIndicator(checked = state.includeSample, enabled = !state.submitting)
                    RaftText(
                        text = stringResource(Res.string.thread_voice_dictation_feedback_consent),
                        style = typography.footnote,
                        color = colors.foregroundMuted,
                        modifier = Modifier.weight(1f),
                    )
                }

                val activeFailure = state.failure
                if (activeFailure != null) {
                    VoiceDictationFeedbackErrorBlock(failure = activeFailure)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftButton(
                        text = stringResource(Res.string.thread_voice_dictation_feedback_cancel),
                        onClick = state.onCancelIssueForm,
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Md,
                        enabled = !state.submitting,
                        modifier = Modifier.testTag(ThreadVoiceDictationFeedbackCancelTestTag),
                    )
                    RaftButton(
                        text = stringResource(Res.string.thread_voice_dictation_feedback_submit),
                        onClick = state.onSubmitBad,
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                        enabled = !state.submitting,
                        loading = state.submitting && state.submittingRating == VoiceFeedbackRating.Bad,
                        loadingLabel = stringResource(Res.string.thread_voice_dictation_feedback_submitting),
                        modifier = Modifier.testTag(ThreadVoiceDictationFeedbackSubmitTestTag),
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceDictationFeedbackErrorBlock(
    failure: VoiceFeedbackSubmitFailure,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RaftText(
            text =
                voiceFeedbackFailureMessage(
                    failure = failure,
                    fallback = stringResource(Res.string.thread_voice_dictation_feedback_failed),
                ),
            style = RaftTheme.typography.footnote,
            color = RaftTheme.colors.dangerStrong,
            modifier = Modifier.testTag(ThreadVoiceDictationFeedbackErrorTestTag),
        )
        val validTraceId = raftValidTraceIdOrNull(failure.traceId)
        if (validTraceId != null) {
            RaftTraceIdNote(
                traceId = validTraceId,
                uiErrorRoute = VOICE_DICTATION_FEEDBACK_PATH,
            )
        }
    }
}

/**
 * Single-pass responsive layout for the collapsed feedback pill: keeps prompt, 👍/👎 action buttons,
 * and ✕ close button on one horizontal row when they fit cleanly, or places the action buttons on a
 * second row below `prompt + ✕` on narrow screens so localized labels never crush or clip.
 */
@Composable
private fun CollapsedFeedbackHeaderLayout(
    prompt: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    close: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        content = {
            prompt()
            actions()
            close()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val hGap = 8.dp.roundToPx()
        val vGap = 6.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val closePlaceable = measurables[2].measure(loose)
        val actionsPlaceable = measurables[1].measure(loose)

        val singleRowPromptBudget =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth - actionsPlaceable.width - closePlaceable.width - hGap * 2
            } else {
                Int.MAX_VALUE
            }
        val promptIdealWidth =
            runCatching { measurables[0].maxIntrinsicWidth(constraints.maxHeight) }.getOrDefault(Int.MAX_VALUE)
        val fitsSingleRow =
            constraints.hasBoundedWidth &&
                promptIdealWidth > 0 &&
                singleRowPromptBudget >= promptIdealWidth

        if (fitsSingleRow) {
            val promptPlaceable =
                measurables[0].measure(loose.copy(maxWidth = singleRowPromptBudget.coerceAtLeast(0)))
            val rowHeight =
                maxOf(promptPlaceable.height, actionsPlaceable.height, closePlaceable.height)
                    .coerceAtLeast(constraints.minHeight)
            val layoutWidth = constraints.maxWidth
            layout(layoutWidth, rowHeight) {
                promptPlaceable.placeRelative(0, (rowHeight - promptPlaceable.height) / 2)
                actionsPlaceable.placeRelative(
                    layoutWidth - closePlaceable.width - hGap - actionsPlaceable.width,
                    (rowHeight - actionsPlaceable.height) / 2,
                )
                closePlaceable.placeRelative(
                    layoutWidth - closePlaceable.width,
                    (rowHeight - closePlaceable.height) / 2,
                )
            }
        } else {
            val topPromptMax =
                if (constraints.hasBoundedWidth) {
                    (constraints.maxWidth - closePlaceable.width - hGap).coerceAtLeast(0)
                } else {
                    Constraints.Infinity
                }
            val promptPlaceable = measurables[0].measure(loose.copy(maxWidth = topPromptMax))
            val topRowHeight = maxOf(promptPlaceable.height, closePlaceable.height)
            val totalHeight = (topRowHeight + vGap + actionsPlaceable.height).coerceAtLeast(constraints.minHeight)
            val layoutWidth =
                if (constraints.hasBoundedWidth) {
                    constraints.maxWidth
                } else {
                    maxOf(promptPlaceable.width + hGap + closePlaceable.width, actionsPlaceable.width)
                }
            layout(layoutWidth, totalHeight) {
                promptPlaceable.placeRelative(0, (topRowHeight - promptPlaceable.height) / 2)
                closePlaceable.placeRelative(
                    layoutWidth - closePlaceable.width,
                    (topRowHeight - closePlaceable.height) / 2,
                )
                actionsPlaceable.placeRelative(0, topRowHeight + vGap)
            }
        }
    }
}

/**
 * Places the floating feedback overlay directly above the composer frame (clear of any stacked
 * attachments/notices via [stackedAbovePx]), end-aligned with the composer on wide viewports and
 * flush on narrow phones. Flips below the composer only when there is no room above (e.g., an
 * inline form near the top edge or an isolated composer harness), and clamps safely inside window bounds.
 */
internal class ThreadVoiceDictationFeedbackPositionProvider(
    private val gapPx: Int,
    private val edgePx: Int,
    private val stackedAbovePx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val horizontalMargin =
            edgePx.coerceAtMost(((windowSize.width - popupContentSize.width) / 2).coerceAtLeast(0))
        val preferredX =
            if (layoutDirection == LayoutDirection.Ltr) {
                anchorBounds.right - popupContentSize.width
            } else {
                anchorBounds.left
            }
        val maxX = (windowSize.width - popupContentSize.width - horizontalMargin).coerceAtLeast(horizontalMargin)
        val x = preferredX.coerceIn(horizontalMargin, maxX)

        val maxY = (windowSize.height - popupContentSize.height - edgePx).coerceAtLeast(edgePx)
        val aboveY = anchorBounds.top - stackedAbovePx - popupContentSize.height - gapPx
        val belowY = anchorBounds.bottom + gapPx
        val y =
            when {
                aboveY >= edgePx -> aboveY
                belowY + popupContentSize.height <= windowSize.height - edgePx -> belowY
                else -> aboveY.coerceIn(edgePx, maxY)
            }
        return IntOffset(x = x, y = y)
    }
}

@Composable
private fun dictationFeedbackTagLabel(tag: VoiceFeedbackTag): String =
    when (tag) {
        VoiceFeedbackTag.WrongWord -> stringResource(Res.string.thread_voice_dictation_feedback_tag_wrong_word)
        VoiceFeedbackTag.BadRefine -> stringResource(Res.string.thread_voice_dictation_feedback_tag_bad_refine)
        VoiceFeedbackTag.TooSlow -> stringResource(Res.string.thread_voice_dictation_feedback_tag_too_slow)
        VoiceFeedbackTag.CutOff -> stringResource(Res.string.thread_voice_dictation_feedback_tag_cut_off)
        VoiceFeedbackTag.WrongAnswer,
        VoiceFeedbackTag.Interrupted,
        VoiceFeedbackTag.Other -> stringResource(Res.string.thread_voice_dictation_feedback_tag_other)
    }
