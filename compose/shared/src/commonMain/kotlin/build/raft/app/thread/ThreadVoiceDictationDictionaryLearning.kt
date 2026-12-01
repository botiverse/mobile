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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftPrivacyMode
import build.raft.app.data.RaftTelemetryPrivacy
import build.raft.app.data.SharedVoiceDictationDictionaryStore
import build.raft.app.data.VoiceDictationDictionaryFailure
import build.raft.app.data.VoiceDictationDictionaryLimits
import build.raft.app.data.VoiceDictationDictionaryPrompt
import build.raft.app.data.VoiceDictationDictionaryResult
import build.raft.app.data.VoiceDictationV2Controller
import build.raft.app.resources.*
import build.raft.app.settings.voiceDictionaryFailureMessage
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCloseButton
import build.raft.designsystem.components.RaftCloseButtonSize
import build.raft.designsystem.components.RaftDismissOnPageCover
import build.raft.designsystem.components.RaftSelectionSafePopup
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Personal dictation dictionary in the composer (#wg-live:#47): the in-memory dictation-end
// snapshot that one actual send diffs against, and the add-to-dictionary offer that shares the
// post-dictation feedback card's slot (the two never show at once).

internal const val ThreadVoiceDictionaryPromptTestTag: String = "composer-voice-dictionary-prompt"
internal const val ThreadVoiceDictionaryPromptAddTestTag: String = "composer-voice-dictionary-prompt-add"
internal const val ThreadVoiceDictionaryPromptNeverTestTag: String = "composer-voice-dictionary-prompt-never"
internal const val ThreadVoiceDictionaryPromptDismissTestTag: String = "composer-voice-dictionary-prompt-dismiss"

/** The offer fades after this long unanswered (8–10 s); the term then rests for 7 days. */
internal const val VOICE_DICTIONARY_PROMPT_AUTO_HIDE_MS: Long = 9_000L

/** How long the offer's own "added" or error line stays before it closes. */
private const val VOICE_DICTIONARY_PROMPT_RESULT_MS: Long = 3_000L

/**
 * The composer text right after the last dictation ended, in memory only. One actual send diffs it
 * against the sent text once and drops it; clearing the composer (abandoning) drops it too. Never
 * persisted, never sent.
 */
internal class ThreadVoiceDictationDictionarySnapshot internal constructor() {
    internal var dictated: String? = null
    /** A dictation is running or draining: its end has not been seen yet. */
    internal var dictating: Boolean = false

    internal fun onDictationBusyChanged(busy: Boolean, composerText: String) {
        if (dictating && !busy) {
            dictated = composerText.takeIf { it.isNotBlank() }
        }
        dictating = busy
    }

    internal fun onComposerBlank() {
        dictated = null
    }

    /**
     * The (snapshot, sent) pair for one actual send, or null: no dictation ended since the last
     * send, or one was still running when Send was tapped (its end, not the send, is the snapshot).
     */
    internal fun takeForSend(): String? {
        val snapshot = dictated.takeUnless { dictating }
        dictated = null
        return snapshot
    }
}

/**
 * Tracks the dictation end for this composer instance ([instanceKey]): when [host]'s controller
 * stops listening, has drained its last refined text and has no HTTP fallback upload running,
 * [readComposerText] is the snapshot.
 */
@Composable
internal fun rememberThreadVoiceDictationDictionarySnapshot(
    host: ThreadVoiceDictationHost?,
    instanceKey: Any?,
    readComposerText: () -> String,
): ThreadVoiceDictationDictionarySnapshot {
    val snapshot = remember(instanceKey) { ThreadVoiceDictationDictionarySnapshot() }
    val currentRead by rememberUpdatedState(readComposerText)
    val controller: VoiceDictationV2Controller? = host?.controller
    LaunchedEffect(snapshot, controller) {
        controller ?: return@LaunchedEffect
        controller.state
            // A whole-utterance HTTP fallback (#6281) still has to land its text: not ended yet.
            .map { it.isActive || it.hasBackgroundDrain || it.fallbackUploading }
            .distinctUntilChanged()
            .collect { busy -> snapshot.onDictationBusyChanged(busy, currentRead()) }
    }
    LaunchedEffect(snapshot) {
        snapshotFlow { currentRead().isBlank() }
            .distinctUntilChanged()
            .collect { blank -> if (blank) snapshot.onComposerBlank() }
    }
    return snapshot
}

/** Call on an actual send of [sentText] from [host]'s composer: hands the pair to the dictionary once. */
internal fun ThreadVoiceDictationDictionarySnapshot.onSent(host: ThreadVoiceDictationHost?, sentText: String) {
    val dictatedText = takeForSend() ?: return
    val serverId = host?.serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
    if (sentText.isBlank()) return
    RaftSharedStoreRegistry.currentOrNull()?.voiceDictationDictionaryStore?.learnFromSend(serverId, dictatedText, sentText)
}

/**
 * The composer's post-dictation slot: the add-to-dictionary offer for this server when there is
 * one, otherwise the internal feedback card. Never both; the offer wins and clears the feedback
 * target without starting its cooldown (web `useComposerVoiceDictation`, slock #17802).
 */
@Composable
internal fun ThreadVoiceDictationPostDictationSlot(
    host: ThreadVoiceDictationHost?,
    composerEditable: Boolean,
    composerWidthPx: Int,
    stackedAbovePx: Int = 0,
) {
    if (host == null) return
    val state by host.controller.state.collectAsState()
    val privacyMode by RaftTelemetryPrivacy.state.collectAsState()
    val store = remember { RaftSharedStoreRegistry.currentOrNull()?.voiceDictationDictionaryStore }
    val prompt = store?.prompt?.collectAsState()?.value
    val dictionaryState = store?.state?.collectAsState()?.value
    val offer =
        prompt?.takeIf {
            it.serverId == host.serverId?.trim() &&
                privacyMode == RaftPrivacyMode.Off &&
                dictionaryState?.snapshot?.settings?.autoLearnEnabled == true &&
                store?.flagEnabled(it.serverId) == true &&
                state.error == null &&
                !state.isActive &&
                !host.lowQuotaDismissState.shouldShowLowQuota(state, serverId = host.serverId) &&
                host.canShow(composerEditable)
        }
    if (store != null && offer != null) {
        LaunchedEffect(offer.id) { host.controller.clearRecentFeedbackTarget() }
        ThreadVoiceDictationDictionaryPromptOverlay(
            store = store,
            prompt = offer,
            limits = dictionaryState?.snapshot?.limits ?: VoiceDictationDictionaryLimits(),
            composerWidthPx = composerWidthPx,
            stackedAbovePx = stackedAbovePx,
        )
        return
    }
    ThreadVoiceDictationFeedbackOverlaySlot(
        host = host,
        composerEditable = composerEditable,
        composerWidthPx = composerWidthPx,
        stackedAbovePx = stackedAbovePx,
    )
}

private sealed interface DictionaryPromptPhase {
    data object Asking : DictionaryPromptPhase

    data object Adding : DictionaryPromptPhase

    data object Added : DictionaryPromptPhase

    data class Failed(val failure: VoiceDictationDictionaryFailure) : DictionaryPromptPhase
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThreadVoiceDictationDictionaryPromptOverlay(
    store: SharedVoiceDictationDictionaryStore,
    prompt: VoiceDictationDictionaryPrompt,
    limits: VoiceDictationDictionaryLimits,
    composerWidthPx: Int,
    stackedAbovePx: Int,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { 8.dp.roundToPx() }
    val edgePx = with(density) { 8.dp.roundToPx() }
    val positionProvider =
        remember(gapPx, edgePx, stackedAbovePx) {
            ThreadVoiceDictationFeedbackPositionProvider(gapPx = gapPx, edgePx = edgePx, stackedAbovePx = stackedAbovePx)
        }
    val maxWidth = 440.dp
    val widthModifier =
        if (composerWidthPx > 0) {
            Modifier.width(with(density) { composerWidthPx.toDp() }.coerceAtMost(maxWidth))
        } else {
            Modifier.widthIn(max = maxWidth)
        }
    val scope = rememberCoroutineScope()

    key(prompt.id) {
        var phase by remember { mutableStateOf<DictionaryPromptPhase>(DictionaryPromptPhase.Asking) }
        val currentPhase by rememberUpdatedState(phase)
        // A page covering the composer counts as unanswered, like the timeout.
        RaftDismissOnPageCover {
            if (currentPhase == DictionaryPromptPhase.Asking) store.promptTimedOut(prompt) else store.finishPrompt(prompt)
        }
        LaunchedEffect(phase) {
            when (phase) {
                DictionaryPromptPhase.Asking -> {
                    delay(VOICE_DICTIONARY_PROMPT_AUTO_HIDE_MS)
                    store.promptTimedOut(prompt)
                }
                DictionaryPromptPhase.Adding -> Unit
                DictionaryPromptPhase.Added, is DictionaryPromptPhase.Failed -> {
                    delay(VOICE_DICTIONARY_PROMPT_RESULT_MS)
                    store.finishPrompt(prompt)
                }
            }
        }

        RaftSelectionSafePopup(
            popupPositionProvider = positionProvider,
            onDismissRequest = {},
            properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false),
        ) {
            val colors = RaftTheme.colors
            val typography = RaftTheme.typography
            val shape = RoundedCornerShape(RaftRadius.Control)
            Column(
                modifier =
                    widthModifier
                        .testTag(ThreadVoiceDictionaryPromptTestTag)
                        .shadow(elevation = if (RaftTheme.isDark) 8.dp else 4.dp, shape = shape)
                        .clip(shape)
                        .background(colors.layerPopover, shape)
                        .border(RaftStroke.Hairline, colors.lineSeam, shape)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (val current = phase) {
                    DictionaryPromptPhase.Added ->
                        RaftText(
                            text = stringResource(Res.string.thread_voice_dictionary_prompt_added),
                            style = typography.footnote,
                            color = colors.foregroundMuted,
                        )
                    is DictionaryPromptPhase.Failed -> {
                        RaftText(
                            text = voiceDictionaryFailureMessage(current.failure, limits),
                            style = typography.footnote,
                            color = colors.dangerStrong,
                        )
                        RaftTraceIdNote(current.failure.traceId)
                    }
                    DictionaryPromptPhase.Asking, DictionaryPromptPhase.Adding -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RaftText(
                                text = stringResource(Res.string.thread_voice_dictionary_prompt, prompt.displayTerm),
                                style = typography.footnote,
                                color = colors.foreground,
                                modifier = Modifier.weight(1f),
                            )
                            // ✕: unanswered, like the timeout (7-day cooldown).
                            RaftCloseButton(
                                onClick = { if (phase == DictionaryPromptPhase.Asking) store.promptTimedOut(prompt) },
                                label = stringResource(Res.string.thread_voice_dictionary_prompt_dismiss),
                                size = RaftCloseButtonSize.Dialog,
                                modifier = Modifier.testTag(ThreadVoiceDictionaryPromptDismissTestTag),
                            )
                        }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RaftButton(
                                text = stringResource(Res.string.thread_voice_dictionary_prompt_add),
                                onClick = {
                                    if (phase == DictionaryPromptPhase.Asking) {
                                        phase = DictionaryPromptPhase.Adding
                                        scope.launch {
                                            phase =
                                                when (val result = store.acceptPrompt(prompt)) {
                                                    is VoiceDictationDictionaryResult.Ok -> DictionaryPromptPhase.Added
                                                    is VoiceDictationDictionaryResult.Err -> DictionaryPromptPhase.Failed(result.failure)
                                                }
                                        }
                                    }
                                },
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                                loading = phase == DictionaryPromptPhase.Adding,
                                modifier = Modifier.testTag(ThreadVoiceDictionaryPromptAddTestTag),
                            )
                            RaftButton(
                                text = stringResource(Res.string.thread_voice_dictionary_prompt_dont_suggest),
                                onClick = { if (phase == DictionaryPromptPhase.Asking) store.dismissPromptForever(prompt) },
                                variant = RaftButtonVariant.Ghost,
                                size = RaftButtonSize.Md,
                                enabled = phase == DictionaryPromptPhase.Asking,
                                modifier = Modifier.testTag(ThreadVoiceDictionaryPromptNeverTestTag),
                            )
                        }
                    }
                }
            }
        }
    }
}
