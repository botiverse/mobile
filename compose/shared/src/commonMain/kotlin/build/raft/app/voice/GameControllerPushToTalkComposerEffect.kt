package build.raft.app.voice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.composer.ThreadComposerEditorOwner
import build.raft.app.data.RaftProcessForegroundGate
import build.raft.app.data.VoiceDictationComposerUpdate
import build.raft.app.data.VoiceDictationStopReason
import build.raft.app.thread.ThreadVoiceDictationHost
import build.raft.app.thread.ThreadVoiceDictationSubmitFlushCoordinator

/**
 * Wires the active conversation composer to [GameControllerPushToTalkRuntime]:
 * - Starts voice dictation on controller push-to-talk press (`VoiceDictationSessionMode.Hold`).
 * - On release: stops dictation; when `autoSendOnRelease` is enabled and the press was not
 *   invalidated, waits for finalization via [voiceSubmitFlush] and sends only if a non-empty
 *   transcript is present. When `autoSendOnRelease` is disabled, stops dictation and leaves the
 *   transcribed text in the composer draft.
 * - Cancels dictation and any pending submit flush without sending on disconnect, backgrounding,
 *   or conversation/session switch.
 */
@Composable
internal fun ThreadComposerGameControllerPushToTalkEffect(
    voiceDictationHost: ThreadVoiceDictationHost?,
    voiceSubmitFlush: ThreadVoiceDictationSubmitFlushCoordinator,
    instanceId: String,
    editorOwner: ThreadComposerEditorOwner,
    composerEnabled: Boolean,
    canSend: () -> Boolean,
    onStartVoiceDictation: () -> Unit,
    onSendComposerMessage: () -> Unit,
) {
    if (!raftPlatformSupportsGameControllerPushToTalk()) return

    val currentHost by rememberUpdatedState(voiceDictationHost)
    val currentVoiceSubmitFlush by rememberUpdatedState(voiceSubmitFlush)
    val currentEditorOwner by rememberUpdatedState(editorOwner)
    val currentComposerEnabled by rememberUpdatedState(composerEnabled)
    val currentCanSend by rememberUpdatedState(canSend)
    val currentOnStartVoiceDictation by rememberUpdatedState(onStartVoiceDictation)
    val currentOnSendComposerMessage by rememberUpdatedState(onSendComposerMessage)

    val eligible =
        voiceDictationHost != null &&
            voiceDictationHost.active &&
            voiceDictationHost.canShow(composerEditable = composerEnabled)

    val conversationKey =
        remember(
            voiceDictationHost?.serverId,
            voiceDictationHost?.channelId,
            voiceDictationHost?.threadId,
            instanceId,
            editorOwner.editorSessionId,
        ) {
            buildString {
                append(voiceDictationHost?.serverId.orEmpty())
                append('|')
                append(voiceDictationHost?.channelId.orEmpty())
                append('|')
                append(voiceDictationHost?.threadId.orEmpty())
                append('|')
                append(instanceId)
                append('|')
                append(editorOwner.editorSessionId)
            }
        }

    LaunchedEffect(eligible) {
        if (!eligible) return@LaunchedEffect
        GameControllerPushToTalkRuntime.ensureLoaded()
        RaftProcessForegroundGate.foreground.collect { foreground ->
            GameControllerPushToTalkRuntime.onAppForegroundChanged(foreground)
        }
    }

    DisposableEffect(eligible, conversationKey) {
        if (!eligible) {
            onDispose {}
        } else {
            var pressGeneration = 0L
            var initialDraftText = ""
            var initialLastUpdate: VoiceDictationComposerUpdate? = null

            val target =
                object : GameControllerPushToTalkComposerTarget {
                    override val conversationKey: String = conversationKey

                    override fun canStartDictation(): Boolean {
                        val host = currentHost ?: return false
                        return host.active && host.canShow(composerEditable = currentComposerEnabled)
                    }

                    override fun onStartDictation() {
                        pressGeneration += 1L
                        initialDraftText = currentEditorOwner.text
                        initialLastUpdate = currentHost?.controller?.state?.value?.lastUpdate
                        currentOnStartVoiceDictation()
                    }

                    override fun onStopDictationKeepDraft() {
                        pressGeneration += 1L
                        currentHost?.controller?.stop(VoiceDictationStopReason.Button)
                    }

                    override fun onStopDictationAndAutoSend() {
                        val expectedGeneration = pressGeneration
                        val sourceSessionId = currentEditorOwner.editorSessionId
                        val startDraft = initialDraftText
                        val startUpdate = initialLastUpdate
                        val controller = currentHost?.controller ?: return
                        currentVoiceSubmitFlush.submit(
                            controller = controller,
                            isStillActive = {
                                pressGeneration == expectedGeneration &&
                                    currentEditorOwner.isActiveSession(sourceSessionId) &&
                                    RaftProcessForegroundGate.foreground.value
                            },
                            dispatchNow = {
                                if (
                                    pressGeneration != expectedGeneration ||
                                    !currentEditorOwner.isActiveSession(sourceSessionId) ||
                                    !RaftProcessForegroundGate.foreground.value
                                ) {
                                    return@submit
                                }
                                val finalDraft = currentEditorOwner.text.trim()
                                val latestUpdate = controller.state.value.lastUpdate
                                val producedTranscript =
                                    (latestUpdate != null &&
                                        latestUpdate !== startUpdate &&
                                        latestUpdate.textEnd > latestUpdate.textStart) ||
                                        (finalDraft.isNotEmpty() && finalDraft != startDraft.trim())
                                if (finalDraft.isNotEmpty() && producedTranscript && currentCanSend()) {
                                    currentOnSendComposerMessage()
                                }
                            },
                        )
                    }

                    override fun onCancelDictationNoSend() {
                        pressGeneration += 1L
                        currentVoiceSubmitFlush.cancel(currentHost?.controller)
                        currentHost?.controller?.cancel()
                    }
                }

            GameControllerPushToTalkRuntime.registerComposerTarget(target)
            onDispose {
                GameControllerPushToTalkRuntime.unregisterComposerTarget(target)
            }
        }
    }
}
