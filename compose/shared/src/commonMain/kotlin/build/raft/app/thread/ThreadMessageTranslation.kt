package build.raft.app.thread

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.available
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.SharedMessageTranslationCandidate
import build.raft.app.data.SharedMessageTranslationEntry
import build.raft.app.data.SharedMessageTranslationSettings
import build.raft.app.data.SharedMessageTranslationState
import build.raft.app.data.SharedMessageTranslationStatus
import build.raft.app.data.TranslationDisplayPreference
import build.raft.app.data.TranslationModePreference
import build.raft.app.data.isSilentTranslationEntry
import build.raft.app.raftArgbHex
import build.raft.app.resources.*
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.delay

/**
 * Per-message translation render model, aligned with the React `MessageItem`
 * translation behavior:
 *  - translated + showing translation → substitute the body
 *  - pending → the original body stays; the indicator row says Translating… once the wait
 *    passes [ThreadTranslationPendingIndicatorDelayMillis] (no placeholder bars)
 *  - indicator row under the content: Translating… / Show original /
 *    Show translation / Translation unavailable · Retry
 *  - silent skip reasons render nothing at all
 */
internal enum class ThreadMessageTranslationIndicatorAction {
    ToggleOriginal,
    Retry,
    None,
}

internal data class ThreadMessageTranslationIndicatorUi(
    val actionLabel: String,
    val message: String,
    val pending: Boolean = false,
    val failed: Boolean = false,
    val action: ThreadMessageTranslationIndicatorAction = ThreadMessageTranslationIndicatorAction.None,
)

internal data class ThreadMessageTranslationUi(
    val messageId: String,
    val displayBody: String? = null,
    val bilingualOriginalBody: String? = null,
    val showOriginal: Boolean = false,
    val indicator: ThreadMessageTranslationIndicatorUi? = null,
)

internal fun RaftThreadMessageItem.toTranslationCandidate(): SharedMessageTranslationCandidate =
    SharedMessageTranslationCandidate(
        messageId = id,
        body = body,
        isOwn = isOwn,
        isSystem = isSystemMessage(),
    )

internal fun RaftThreadMessageItem.isTranslationEligible(settings: SharedMessageTranslationSettings): Boolean =
    settings.available &&
        settings.translationMode != TranslationModePreference.Original &&
        settings.effectiveLanguage != null &&
        !isSystemMessage() &&
        !isOwn &&
        !hasLocalSendState() &&
        body.isNotBlank() &&
        // The stored attachments-only placeholder is not words: nothing to translate (web
        // translationStore `shouldSkipClientSide`, botiverse/slock #17700).
        !hasAttachmentsOnlyPlaceholderBody() &&
        !isVoiceCallRecordMessage()

/**
 * The messages a thread page asks to translate: a reply thread's parent shown at its top first
 * (#228; web AuthenticatedThreadPanel passes it as the batch's `leading` message), then the
 * timeline's own messages, each once.
 */
internal fun ThreadTimelineSlice.translationMessages(): List<RaftThreadMessageItem> {
    val origin = originMessage?.takeIf { hasThreadOriginItem() } ?: return messages
    return if (messages.any { it.id == origin.id }) messages else listOf(origin) + messages
}

/** The long-press menu's Translate entry (web MessageItem `showManualTranslationAction`). */
internal enum class ThreadMessageMenuTranslateState {
    Hidden,
    Available,
    /** Web renders the entry disabled with "Translating…" while the request is in flight. */
    Pending
}

/**
 * Web parity: the entry needs an eligible, non-empty, non-action-card message and disappears once
 * the message already has a usable translation or the translation failed. A stale entry (the
 * message was edited after it was produced) is ignored, as on web.
 */
internal fun threadMessageMenuTranslateState(
    message: RaftThreadMessageItem,
    translationState: SharedMessageTranslationState,
    translationAvailable: Boolean
): ThreadMessageMenuTranslateState {
    if (!translationAvailable) return ThreadMessageMenuTranslateState.Hidden
    if (!message.isTranslationEligible(translationState.settings)) return ThreadMessageMenuTranslateState.Hidden
    if (message.body.isBlank() || message.isThreadActionCardMessage()) return ThreadMessageMenuTranslateState.Hidden
    val entry =
        translationState.entries[message.id]
            ?.takeIf { it.originalContent.isEmpty() || it.originalContent == message.body }
    return when (entry?.status) {
        SharedMessageTranslationStatus.Pending -> ThreadMessageMenuTranslateState.Pending
        SharedMessageTranslationStatus.Translated ->
            if (entry.translatedContent.isNullOrBlank()) {
                ThreadMessageMenuTranslateState.Available
            } else {
                ThreadMessageMenuTranslateState.Hidden
            }
        SharedMessageTranslationStatus.Failed -> ThreadMessageMenuTranslateState.Hidden
        else -> ThreadMessageMenuTranslateState.Available
    }
}

internal fun resolveThreadMessageTranslationUi(
    message: RaftThreadMessageItem,
    translationState: SharedMessageTranslationState,
): ThreadMessageTranslationUi? {
    if (!message.isTranslationEligible(translationState.settings)) return null
    val entry = translationState.entries[message.id] ?: return null
    if (entry.originalContent.isNotEmpty() && entry.originalContent != message.body) {
        // Message content changed since this entry was produced; wait for the
        // next batch to refresh it instead of rendering a stale translation.
        return null
    }
    if (entry.isSilentTranslationEntry()) return null
    // Web MessageItem parity: per-message toggle overrides account default view; toggling from
    // "original" default flips to "translated", while toggling from "bilingual" flips between
    // "original" and "bilingual".
    val preferredDisplay = translationState.settings.preferredTranslationDisplay
    val activeDisplay =
        when (entry.showOriginal) {
            true -> TranslationDisplayPreference.Original
            false ->
                if (preferredDisplay == TranslationDisplayPreference.Original) {
                    TranslationDisplayPreference.Translated
                } else {
                    preferredDisplay
                }
            null -> preferredDisplay
        }
    val showOriginal = activeDisplay == TranslationDisplayPreference.Original
    val translatedBody =
        entry.translatedContent?.takeIf {
            entry.status == SharedMessageTranslationStatus.Translated && !showOriginal && it.isNotBlank()
        }
    val bilingualOriginalBody =
        message.body.takeIf {
            translatedBody != null &&
                activeDisplay == TranslationDisplayPreference.Bilingual &&
                it.isNotBlank()
        }
    return ThreadMessageTranslationUi(
        messageId = message.id,
        displayBody = translatedBody,
        bilingualOriginalBody = bilingualOriginalBody,
        showOriginal = showOriginal,
        indicator = entry.toTranslationIndicatorUi(showOriginal),
    )
}

private fun SharedMessageTranslationEntry.toTranslationIndicatorUi(
    showOriginal: Boolean
): ThreadMessageTranslationIndicatorUi? =
    when (status) {
        SharedMessageTranslationStatus.Translated ->
            ThreadMessageTranslationIndicatorUi(
                actionLabel = if (showOriginal) "Show translation" else "Show original",
                message = "",
                action = ThreadMessageTranslationIndicatorAction.ToggleOriginal,
            )
        SharedMessageTranslationStatus.Pending ->
            ThreadMessageTranslationIndicatorUi(
                actionLabel = "",
                message = "Translating…",
                pending = true,
            )
        SharedMessageTranslationStatus.Failed, SharedMessageTranslationStatus.Skipped ->
            ThreadMessageTranslationIndicatorUi(
                actionLabel = "Retry",
                message = "Translation unavailable",
                failed = true,
                action = ThreadMessageTranslationIndicatorAction.Retry,
            )
        SharedMessageTranslationStatus.NotFound -> null
    }

/**
 * The translation status line under a message body, on raft-ui `MessageItemTranslationStatus`
 * / `MessageItemTranslationFailedStatus` (web MessageItem `TranslationIndicator`): one line of
 * Space Mono meta in `foreground-hint` (`warning-strong` when it failed) with a 12dp icon 6dp
 * before the words, a "·" between the words and the action, and the action
 * (`MessageItemTranslationAction` / `RetryAction`) in caption 12/16 semibold `foreground`.
 * While translating, the icon pulses as the web's `animate-pulse`; [stillPulse] holds it at
 * rest (screenshots, where an endless animation never lets the clock idle).
 */
@Composable
internal fun ThreadMessageTranslationIndicator(
    indicator: ThreadMessageTranslationIndicatorUi,
    onToggleOriginal: () -> Unit,
    onRetry: () -> Unit,
    stillPulse: Boolean = LocalRaftSpinnerStillStep.current != null,
) {
    val localizedMessage =
        when {
            indicator.pending -> stringResource(Res.string.translation_state_in_progress)
            indicator.failed -> stringResource(Res.string.translation_state_unavailable)
            else -> indicator.message
        }
    val localizedActionLabel =
        when (indicator.action) {
            ThreadMessageTranslationIndicatorAction.Retry -> stringResource(Res.string.common_retry)
            ThreadMessageTranslationIndicatorAction.ToggleOriginal ->
                if (indicator.actionLabel == "Show translation") {
                    stringResource(Res.string.translation_state_show_translation)
                } else {
                    stringResource(Res.string.translation_state_show_original)
                }
            ThreadMessageTranslationIndicatorAction.None -> indicator.actionLabel
        }
    RaftDesignSystemTheme {
        val colors = RaftTheme.colors
        val typography = RaftTheme.typography
        val tint = if (indicator.failed) colors.warningStrong else colors.foregroundHint
        val iconAlpha =
            if (indicator.pending && !stillPulse) {
                rememberInfiniteTransition(label = "translation-pulse").animateFloat(
                    initialValue = 1f,
                    targetValue = 0.5f,
                    animationSpec =
                        infiniteRepeatable(
                            animation = tween(durationMillis = 1000, easing = CubicBezierEasing(0.4f, 0f, 0.6f, 1f)),
                            repeatMode = RepeatMode.Reverse
                        ),
                    label = "translation-pulse-alpha"
                ).value
            } else {
                1f
            }
        val onIndicatorAction: (() -> Unit)? =
            when (indicator.action) {
                ThreadMessageTranslationIndicatorAction.Retry -> onRetry
                ThreadMessageTranslationIndicatorAction.ToggleOriginal -> onToggleOriginal
                ThreadMessageTranslationIndicatorAction.None -> null
            }.takeIf { localizedActionLabel.isNotBlank() }
        Row(
            // #498: the whole line (icon, words, link) is one inline control of the message row: a
            // finger on the icon or just under the 16dp link runs the link's action instead of
            // opening the thread. The link stays the only button for screen readers.
            // "Translating…" has no action and stays part of the row.
            modifier =
                if (onIndicatorAction != null) {
                    Modifier
                        .threadMessageInlineControl(
                            role = "translation_${indicator.action.name.lowercase()}",
                            onNearTap = onIndicatorAction,
                        )
                        // raw-click: widens the link's target to its line; the link keeps its press look and button semantics
                        .pointerInput(onIndicatorAction) { detectTapGestures(onTap = { onIndicatorAction() }) }
                } else {
                    Modifier
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            RaftLucideIcon(
                name = if (indicator.failed) RaftLucideIconName.TriangleAlert else RaftLucideIconName.Languages,
                modifier = Modifier.size(12.dp).alpha(iconAlpha),
                color = raftArgbHex(tint)
            )
            if (localizedMessage.isNotBlank()) {
                RaftText(text = localizedMessage, style = typography.monoMeta, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (localizedActionLabel.isNotBlank()) {
                if (localizedMessage.isNotBlank()) {
                    RaftText(text = "·", style = typography.monoMeta, color = tint, modifier = Modifier.clearAndSetSemantics {})
                }
                val onAction = onIndicatorAction
                if (onAction != null) {
                    // A link inside the indicator's sentence: TextLink strong (ink, semibold).
                    RaftTextLink(
                        text = localizedActionLabel,
                        onClick = onAction,
                        variant = RaftTextLinkVariant.Strong,
                        style = typography.caption,
                        maxLines = 1,
                    )
                } else {
                    RaftText(
                        text = localizedActionLabel,
                        style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.foreground,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * How long a translation may take before its "Translating…" line shows (#proj-mobile:#228, artin:
 * fewer loading states, as chat apps do): a translation that comes back sooner shows nothing in
 * between. Tests and fixtures may override [LocalThreadTranslationPendingIndicatorDelayMillis] (e.g. `0L`).
 */
internal const val ThreadTranslationPendingIndicatorDelayMillis = 300L

internal val LocalThreadTranslationPendingIndicatorDelayMillis =
    staticCompositionLocalOf { ThreadTranslationPendingIndicatorDelayMillis }

/**
 * Whether the translation line under a message shows now: at once for a translated or failed
 * message, and for a pending one only after [delayMillis] of waiting (keyed by the message, so
 * another message's wait never carries over). The original body stays in place meanwhile.
 */
@Composable
internal fun rememberThreadTranslationIndicatorVisible(
    messageId: String,
    indicator: ThreadMessageTranslationIndicatorUi?,
    delayMillis: Long = LocalThreadTranslationPendingIndicatorDelayMillis.current,
): Boolean {
    val pending = indicator?.pending == true
    var waited by remember(messageId, pending, delayMillis) { mutableStateOf(delayMillis <= 0L) }
    LaunchedEffect(messageId, pending, delayMillis) {
        if (!pending || delayMillis <= 0L) return@LaunchedEffect
        delay(delayMillis)
        waited = true
    }
    return when {
        indicator == null -> false
        pending -> waited
        else -> true
    }
}

/**
 * Bilingual view's original-text block under the translated message body (web `MessageItem`
 * `MessageItemTranslationOriginal` + `MessageItemTranslationOriginalLabel`).
 */
@Composable
internal fun ThreadMessageBilingualOriginalBlock(
    messageId: String,
    alignEnd: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    RaftDesignSystemTheme {
        val colors = RaftTheme.colors
        val typography = RaftTheme.typography
        val borderColor = colors.lineSeam
        Column(
            modifier =
                modifier
                    .padding(top = 2.dp)
                    .testTag("message-translation-bilingual-original-$messageId")
                    .drawBehind {
                        val barWidth = 2.dp.toPx()
                        val x = if (alignEnd) size.width - barWidth else 0f
                        drawRect(
                            color = borderColor,
                            topLeft = Offset(x, 0f),
                            size = Size(barWidth, size.height),
                        )
                    }
                    .padding(
                        start = if (alignEnd) 0.dp else 10.dp,
                        end = if (alignEnd) 10.dp else 0.dp,
                        top = 2.dp,
                        bottom = 2.dp,
                    ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        ) {
            RaftText(
                text = stringResource(Res.string.message_bilingual_original),
                style = typography.monoMeta,
                color = colors.foregroundHint,
                maxLines = 1,
            )
            content()
        }
    }
}
