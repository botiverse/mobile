package build.raft.app.voice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import build.raft.app.ThreadComposerEditorOwner
import build.raft.app.data.RaftProcessForegroundGate
import build.raft.app.data.VoiceDictationComposerUpdate
import build.raft.app.data.VoiceDictationStopReason
import build.raft.app.data.VoiceDictationV2State
import build.raft.app.thread.ThreadVoiceDictationHost
import build.raft.app.thread.ThreadVoiceDictationSubmitFlushCoordinator

/**
 * Returns `true` when the composer can start a new controller-owned push-to-talk dictation session.
 *
 * Refuses to start while a non-controller (mic-button) dictation session is already active or
 * awaiting submit finalization so pressing the controller trigger never adopts or hijacks it.
 */
internal fun canStartControllerPushToTalkDictation(
    hostActive: Boolean,
    canShow: Boolean,
    controllerOwnsSession: Boolean,
    dictationState: VoiceDictationV2State,
): Boolean {
    if (!hostActive || !canShow) return false
    if (!controllerOwnsSession && (dictationState.isActive || dictationState.awaitingSubmitFinal)) {
        return false
    }
    return true
}

/**
 * Wires the active conversation composer to [GameControllerPushToTalkRuntime]:
 * - Starts voice dictation on controller push-to-talk press (`VoiceDictationSessionMode.Hold`).
 * - On release: stops dictation; when `autoSendOnRelease` is enabled and the press was not
 *   invalidated, waits for finalization via [voiceSubmitFlush] and sends only if a non-empty
 *   transcript is present. When `autoSendOnRelease` is disabled, stops dictation and leaves the
 *   transcribed text in the composer draft.
 * - Cancels dictation and any pending submit flush without sending on disconnect, backgrounding,
 *   or conversation/session switch — strictly when the controller owns the active session or
 *   pending release flush (never disturbing mic-button dictation).
 */
@Composable
internal fun ThreadComposerGameControllerPushToTalkEffect(
    voiceDictationHost: ThreadVoiceDictationHost?,
    voiceSubmitFlush: ThreadVoiceDictationSubmitFlushCoordinator,
    instanceId: String,
    editorOwner: ThreadComposerEditorOwner,
    composerEnabled: Boolean,
    isComposerFocused: Boolean,
    canSend: () -> Boolean,
    onStartVoiceDictation: () -> Unit,
    onSendComposerMessage: () -> Unit,
) {
    if (!raftPlatformSupportsGameControllerPushToTalk()) return

    val currentHost by rememberUpdatedState(voiceDictationHost)
    val currentVoiceSubmitFlush by rememberUpdatedState(voiceSubmitFlush)
    val currentEditorOwner by rememberUpdatedState(editorOwner)
    val currentComposerEnabled by rememberUpdatedState(composerEnabled)
    val currentIsComposerFocused by rememberUpdatedState(isComposerFocused)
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

    var registeredTarget by remember(eligible, conversationKey) {
        mutableStateOf<GameControllerPushToTalkComposerTarget?>(null)
    }

    DisposableEffect(eligible, conversationKey) {
        if (!eligible) {
            registeredTarget = null
            onDispose {}
        } else {
            var pressGeneration = 0L
            var ownedSessionGeneration: Long? = null
            var initialDraftText = ""
            var initialLastUpdate: VoiceDictationComposerUpdate? = null

            val target =
                object : GameControllerPushToTalkComposerTarget {
                    override val conversationKey: String = conversationKey

                    override fun canStartDictation(): Boolean {
                        val host = currentHost ?: return false
                        return canStartControllerPushToTalkDictation(
                            hostActive = host.active,
                            canShow = host.canShow(composerEditable = currentComposerEnabled),
                            controllerOwnsSession = ownedSessionGeneration != null,
                            dictationState = host.controller.state.value,
                        )
                    }

                    override fun onStartDictation() {
                        val hadPreviousOwnedSession = ownedSessionGeneration != null
                        pressGeneration += 1L
                        ownedSessionGeneration = pressGeneration
                        if (hadPreviousOwnedSession) {
                            currentVoiceSubmitFlush.cancel(currentHost?.controller)
                        }
                        initialDraftText = currentEditorOwner.text
                        initialLastUpdate = currentHost?.controller?.state?.value?.lastUpdate
                        currentOnStartVoiceDictation()
                    }

                    override fun onStopDictationKeepDraft() {
                        val hadOwnedSession = ownedSessionGeneration != null
                        pressGeneration += 1L
                        ownedSessionGeneration = null
                        if (!hadOwnedSession) return
                        currentHost?.controller?.stop(VoiceDictationStopReason.Button)
                    }

                    override fun onStopDictationAndAutoSend() {
                        val expectedGeneration = ownedSessionGeneration
                        if (expectedGeneration == null) {
                            GameControllerPushToTalkRuntime.onReleaseFlushFinished(this)
                            return
                        }
                        val sourceSessionId = currentEditorOwner.editorSessionId
                        val startDraft = initialDraftText
                        val startUpdate = initialLastUpdate
                        val controller = currentHost?.controller
                        if (controller == null) {
                            if (ownedSessionGeneration == expectedGeneration) {
                                ownedSessionGeneration = null
                            }
                            GameControllerPushToTalkRuntime.onReleaseFlushFinished(this)
                            return
                        }
                        currentVoiceSubmitFlush.submit(
                            controller = controller,
                            isStillActive = {
                                pressGeneration == expectedGeneration &&
                                    ownedSessionGeneration == expectedGeneration &&
                                    currentEditorOwner.isActiveSession(sourceSessionId) &&
                                    RaftProcessForegroundGate.foreground.value
                            },
                            dispatchNow = {
                                if (
                                    pressGeneration != expectedGeneration ||
                                    ownedSessionGeneration != expectedGeneration ||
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
                            onSettled = {
                                if (ownedSessionGeneration == expectedGeneration) {
                                    ownedSessionGeneration = null
                                    GameControllerPushToTalkRuntime.onReleaseFlushFinished(this)
                                }
                            },
                        )
                    }

                    override fun onCancelDictationNoSend() {
                        val hadOwnedSession = ownedSessionGeneration != null
                        pressGeneration += 1L
                        ownedSessionGeneration = null
                        if (!hadOwnedSession) return
                        currentVoiceSubmitFlush.cancel(currentHost?.controller)
                        currentHost?.controller?.cancel()
                    }
                }

            registeredTarget = target
            GameControllerPushToTalkRuntime.registerComposerTarget(
                target = target,
                isFocused = currentIsComposerFocused,
            )
            onDispose {
                if (registeredTarget === target) {
                    registeredTarget = null
                }
                GameControllerPushToTalkRuntime.unregisterComposerTarget(target)
            }
        }
    }

    DisposableEffect(registeredTarget, isComposerFocused) {
        val target = registeredTarget
        if (target != null) {
            GameControllerPushToTalkRuntime.updateComposerTargetFocus(target, isComposerFocused)
        }
        onDispose {}
    }
}
