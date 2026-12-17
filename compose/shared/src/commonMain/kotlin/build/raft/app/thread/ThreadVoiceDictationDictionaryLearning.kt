package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Pager
import build.raft.app.data.RaftPrivacyMode
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RaftTelemetryPrivacy
import build.raft.app.data.VoiceDictationDictionaryNotice
import build.raft.app.data.VoiceDictationDictionaryTarget
import build.raft.app.data.VoiceDictationV2Controller
import build.raft.app.resources.*
import build.raft.app.settings.SettingsNativeDetailPage
import build.raft.app.settings.openSettingsNativeDetailPage
import build.raft.app.shell.raftShellStoreScope
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// Personal dictation dictionary in the composer (#wg-live:#47): the in-memory dictation-end
// snapshot that one actual send diffs against (a term corrected twice is then added silently, artin
// 12-02), and the one-time notice that dictation learns from edits.

internal const val ThreadVoiceDictionaryNoticeTestTag: String = "composer-voice-dictionary-notice"
internal const val ThreadVoiceDictionaryNoticeOpenSettingsTestTag: String = "composer-voice-dictionary-notice-open-settings"
internal const val ThreadVoiceDictionaryNoticeDismissTestTag: String = "composer-voice-dictionary-notice-dismiss"

/**
 * The composer text right after the last dictation ended and the conversation it ended in, in
 * memory only. One actual send to that same conversation diffs it against the sent text once and
 * drops it; clearing the composer (abandoning) or switching it to another conversation drops it
 * too, and a dictation the composer switched away from mid-way records nothing. Never persisted,
 * never sent.
 */
internal class ThreadVoiceDictationDictionarySnapshot internal constructor() {
    internal var dictated: String? = null
    internal var dictatedTarget: VoiceDictationDictionaryTarget? = null
    /** A dictation is running or draining: its end has not been seen yet. */
    internal var dictating: Boolean = false
    internal var hasDictated: Boolean by mutableStateOf(false)
        private set

    /**
     * The conversation the running dictation started in; null once the composer moved to another
     * conversation mid-dictation, so that dictation's end records nothing.
     */
    private var dictationTarget: VoiceDictationDictionaryTarget? = null

    internal fun onDictationBusyChanged(busy: Boolean, composerText: String, target: VoiceDictationDictionaryTarget?) {
        if (busy && !dictating) {
            dictationTarget = target
        } else if (dictating && !busy) {
            // Only the conversation the dictation started in, still the composer's, has its text.
            val startedHere = target != null && dictationTarget == target
            dictated = composerText.takeIf { startedHere && it.isNotBlank() }
            dictatedTarget = target.takeIf { dictated != null }
            hasDictated = dictated != null
            dictationTarget = null
        }
        dictating = busy
    }

    internal fun onComposerBlank() {
        drop()
    }

    /**
     * The composer now writes to [target]: a snapshot from another conversation goes, and a
     * dictation still running from another conversation will not snapshot this one's draft.
     */
    internal fun onTargetChanged(target: VoiceDictationDictionaryTarget?) {
        if (dictatedTarget != null && dictatedTarget != target) drop()
        if (dictating && dictationTarget != target) dictationTarget = null
    }

    /**
     * The snapshot for one actual send to [target], or null: no dictation ended since the last
     * send, it ended in another conversation, or one was still running when Send was tapped (its
     * end, not the send, is the snapshot).
     */
    internal fun takeForSend(target: VoiceDictationDictionaryTarget?): String? {
        val snapshot = dictated.takeUnless { dictating || target == null || dictatedTarget != target }
        drop()
        return snapshot
    }

    private fun drop() {
        dictated = null
        dictatedTarget = null
        hasDictated = false
    }
}

/** The conversation [this] host's composer writes to; null without a server. */
internal val ThreadVoiceDictationHost.dictionaryTarget: VoiceDictationDictionaryTarget?
    get() = VoiceDictationDictionaryTarget.of(serverId, channelId, threadId)

/**
 * Tracks the dictation end for this composer instance ([instanceKey]): when [host]'s controller
 * stops listening, has drained its last refined text and has no HTTP fallback upload running,
 * [readComposerText] is the snapshot, recorded with the conversation it ended in. A dictation
 * starting is the voice button press that may raise the one-time learning notice.
 */
@Composable
internal fun rememberThreadVoiceDictationDictionarySnapshot(
    host: ThreadVoiceDictationHost?,
    instanceKey: Any?,
    readComposerText: () -> String,
): ThreadVoiceDictationDictionarySnapshot {
    val snapshot = remember(instanceKey) { ThreadVoiceDictationDictionarySnapshot() }
    val currentRead by rememberUpdatedState(readComposerText)
    val target = host?.dictionaryTarget
    val currentTarget by rememberUpdatedState(target)
    val store = remember { RaftSharedStoreRegistry.currentOrNull()?.voiceDictationDictionaryStore }
    val controller: VoiceDictationV2Controller? = host?.controller
    SideEffect { snapshot.onTargetChanged(target) }
    if (controller != null) {
        LaunchedEffect(snapshot, controller) {
            controller.state
                // A whole-utterance HTTP fallback (#6281) still has to land its text: not ended yet.
                .map { it.isActive || it.hasBackgroundDrain || it.fallbackUploading }
                .distinctUntilChanged()
                .collect { busy ->
                    if (busy && !snapshot.dictating) store?.onVoiceButtonPressed(currentTarget?.serverId)
                    snapshot.onDictationBusyChanged(busy, currentRead(), currentTarget)
                }
        }
        if (snapshot.hasDictated) {
            LaunchedEffect(snapshot) {
                snapshotFlow { currentRead().isBlank() }
                    .distinctUntilChanged()
                    .collect { blank -> if (blank) snapshot.onComposerBlank() }
            }
        }
    }
    return snapshot
}

/** Call on an actual send of [sentText] from [host]'s composer: hands the pair to the dictionary once. */
internal fun ThreadVoiceDictationDictionarySnapshot.onSent(host: ThreadVoiceDictationHost?, sentText: String) {
    val target = host?.dictionaryTarget
    val dictatedText = takeForSend(target) ?: return
    if (target == null || sentText.isBlank()) return
    RaftSharedStoreRegistry.currentOrNull()?.voiceDictationDictionaryStore?.learnFromSend(target, dictatedText, sentText)
}

/**
 * Whether the one-time learning notice shows above this composer. Lowest banner priority
 * (`error > fallbackNotice > reconnecting > durationWarning > infoNotice > lowQuota > autoLearn`,
 * `#wg-live:#85`), above the post-dictation feedback; shown while dictating too, since it never blocks it.
 */
internal fun voiceDictationDictionaryNoticeVisible(
    hasNotice: Boolean,
    learningOn: Boolean,
    canShowSurface: Boolean,
    hasError: Boolean,
    fallbackActive: Boolean,
    showLowQuota: Boolean,
    reconnecting: Boolean = false,
    hasDurationWarning: Boolean = false,
    hasInfoNotice: Boolean = false,
): Boolean =
    hasNotice &&
        learningOn &&
        canShowSurface &&
        !hasError &&
        !fallbackActive &&
        !reconnecting &&
        !hasDurationWarning &&
        !hasInfoNotice &&
        !showLowQuota

@Composable
private fun rememberVoiceDictationDictionaryVisibleNotice(
    host: ThreadVoiceDictationHost,
    composerEditable: Boolean,
): VoiceDictationDictionaryNotice? {
    if (!host.canShow(composerEditable)) return null
    val store = remember { RaftSharedStoreRegistry.currentOrNull()?.voiceDictationDictionaryStore } ?: return null
    val notice = store.notice.collectAsState().value ?: return null
    val dictionaryState by store.state.collectAsState()
    val state by host.controller.state.collectAsState()
    val privacyMode by RaftTelemetryPrivacy.state.collectAsState()
    val visible =
        voiceDictationDictionaryNoticeVisible(
            hasNotice = notice.userId == dictionaryState.userId && !host.serverId.isNullOrBlank(),
            learningOn = privacyMode == RaftPrivacyMode.Off && dictionaryState.snapshot?.settings?.autoLearnEnabled == true,
            canShowSurface = true,
            hasError = state.error != null,
            fallbackActive = state.fallbackUploading || state.fallbackRetry != null,
            showLowQuota = host.lowQuotaDismissState.shouldShowLowQuota(state, serverId = host.serverId),
            reconnecting = state.reconnecting,
            hasDurationWarning = state.durationWarning != null,
        )
    return if (visible) notice else null
}

/**
 * The one-time "dictation learns words you correct twice" notice: the neutral info banner above the
 * composer, after [ThreadVoiceDictationNoticeSlot]. It takes no focus, never blocks dictation and
 * stays until the person taps Dismiss or Open settings; only that marks it seen.
 */
@Composable
internal fun ThreadVoiceDictationDictionaryNoticeSlot(
    host: ThreadVoiceDictationHost?,
    composerEditable: Boolean,
    modifier: Modifier = Modifier,
) {
    if (host == null) return
    val notice = rememberVoiceDictationDictionaryVisibleNotice(host, composerEditable) ?: return
    val store = remember { RaftSharedStoreRegistry.currentOrNull()?.voiceDictationDictionaryStore } ?: return
    val pager = LocalActivity.current.getPager() as Pager
    val storeScope =
        remember(pager.pageData.params.toString(), pager.pagerId) {
            pager.pageData.params.raftShellStoreScope(RaftShellStoreScope.Legacy.shellInstanceId)
        }
    RaftBanner(
        description = stringResource(Res.string.thread_voice_dictionary_notice),
        status = RaftBannerStatus.Info,
        size = RaftBannerSize.Sm,
        showIcon = true,
        // The banner's two-action layout (Kirby 12-02): a ghost Dismiss before the Default
        // button, no ×. Either one marks the notice seen.
        action = {
            RaftButton(
                text = stringResource(Res.string.thread_voice_dictionary_notice_dismiss),
                onClick = { store.answerNotice(notice, source = "dismiss") },
                size = RaftButtonSize.Md,
                variant = RaftButtonVariant.Ghost,
                modifier = Modifier.testTag(ThreadVoiceDictionaryNoticeDismissTestTag),
            )
            RaftButton(
                text = stringResource(Res.string.thread_voice_dictionary_notice_open_settings),
                onClick = {
                    store.answerNotice(notice, source = "open_settings")
                    val opened = pager.openSettingsNativeDetailPage(SettingsNativeDetailPage.VoiceDictation, storeScope)
                    store.logNoticeOpenSettingsResult(opened)
                },
                size = RaftButtonSize.Md,
                variant = RaftButtonVariant.Default,
                modifier = Modifier.testTag(ThreadVoiceDictionaryNoticeOpenSettingsTestTag),
            )
        },
        modifier = modifier.testTag(ThreadVoiceDictionaryNoticeTestTag),
    )
}

/**
 * The composer's post-dictation slot: the internal feedback card, unless the learning notice is
 * showing above this composer (the notice ranks above feedback; never both).
 */
@Composable
internal fun ThreadVoiceDictationPostDictationSlot(
    host: ThreadVoiceDictationHost?,
    composerEditable: Boolean,
    composerWidthPx: Int,
    stackedAbovePx: Int = 0,
) {
    if (host == null) return
    if (rememberVoiceDictationDictionaryVisibleNotice(host, composerEditable) != null) return
    ThreadVoiceDictationFeedbackOverlaySlot(
        host = host,
        composerEditable = composerEditable,
        composerWidthPx = composerWidthPx,
        stackedAbovePx = stackedAbovePx,
    )
}
