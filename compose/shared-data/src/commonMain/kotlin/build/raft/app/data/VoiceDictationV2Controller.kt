package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.raftLogInfo
import build.raft.realtime.socket.RaftWebSocketSession
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Composer streaming voice dictation — thin-client protocol v2 controller, audio recorder seam,
// and composer span helper (`#wg-mobile-sync:#334`).
// Authoritative contract: `botiverse/slock/docs/contracts/voice-dictation-v2.md` (#17146 + #17149),
// web parity: `packages/web/src/features/composer/voiceDictationController.ts`.

/** Default bounded wait after sending `stop` (slightly above holt-live's 10 s v2 stop timeout). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS: Long = build.raft.dictation.core.DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS

/** Default post-roll capture window after `stop()` before stopping the mic (captures release-tail / Bluetooth latency). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_STOP_POST_ROLL_MS: Long = build.raft.dictation.core.DICTATION_DEFAULT_STOP_POST_ROLL_MS

/** Strict fail-closed pre-ready PCM chunk cap (100 * 100 ms = 10 s; mirrors web MAX_PRE_READY_CHUNKS). */
@RaftCoreInternalApi
const val VOICE_DICTATION_MAX_PRE_READY_CHUNKS: Int = 100

/** Default composer Send wait before dispatching visible text (0 ms; WYSIWYG instant submit). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_SUBMIT_FINAL_WAIT_MS: Long = 0L

/** Default leading all-zero audio duration (ms) before stopping with [VoiceDictationV2Error.MicrophoneSilent] (`slock#17797`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_DEAD_MIC_SILENCE_MS: Long = 3_500L

/** Default minimum recording duration (ms) below which a textless tap stop is silently ignored (`slock#17797`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_MIN_RECORDING_MS: Long = 500L

/** Default final-seconds countdown window before session or daily quota cap (`slock#17797`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_DURATION_WARNING_THRESHOLD_SECONDS: Int = 60

/** Explicit short ASCII RFC 6455 close reasons sent with `NORMAL_CLOSURE` (1000) across the dictation lifecycle. */
@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_DONE: String = "done"

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_USER_CANCEL: String = "user_cancel"

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_OWNER_CHANGED: String = "owner_changed"

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_DRAIN_TIMEOUT: String = "drain_timeout"

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_PRE_READY_OVERFLOW: String = "pre_ready_overflow"

/** Close reason when an Opus attempt is dropped to redial the same host with PCM16 (`#wg-live:#39`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_CODEC_FALLBACK: String = "codec_fallback"

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_SUBMIT: String = "submit"

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_SUPERSEDED: String = "superseded"

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_ERROR: String = "error"

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_FALLBACK: String = "fallback"

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_CONNECT_TIMEOUT: String = "connect_timeout"

/** Outcome of starting native microphone PCM16 capture. */
@RaftCoreInternalApi
sealed interface VoiceDictationAudioStartResult {
    data object Started : VoiceDictationAudioStartResult

    data object PermissionDenied : VoiceDictationAudioStartResult

    data object DeviceUnavailable : VoiceDictationAudioStartResult

    data class Failed(val reason: String? = null) : VoiceDictationAudioStartResult
}

/** Platform audio capture seam (Android `AudioRecord`, iOS `AVAudioEngine`, Desktop `TargetDataLine`).
 * Implementations must deliver PCM16 little-endian mono frames at [sampleRateHz] and make [stop]
 * idempotent.
 */
@RaftCoreInternalApi
interface RaftVoiceDictationAudioRecorder {
    val sampleRateHz: Int
        get() = VOICE_DICTATION_DEFAULT_SAMPLE_RATE_HZ

    /**
     * Returns `true` when OS microphone capture permission is already granted so the controller can
     * overlap `POST /api/voice/dictation/permits` with native audio hardware startup without
     * risking a permission prompt expiring the permit or hitting `/permits` on denied permission.
     */
    fun hasRecordAudioPermission(): Boolean = false

    suspend fun start(
        onPcmChunk: (ByteArray) -> Unit,
        onAudioLevel: (Float) -> Unit = {},
    ): VoiceDictationAudioStartResult

    suspend fun stop()
}

/** Process-wide registry for the platform [RaftVoiceDictationAudioRecorder] implementation. */
@RaftCoreInternalApi
object RaftVoiceDictationAudioRecorderRegistry {
    @Volatile
    private var current: RaftVoiceDictationAudioRecorder? = null

    fun register(recorder: RaftVoiceDictationAudioRecorder) {
        current = recorder
    }

    fun unregister() {
        current = null
    }

    fun currentOrNull(): RaftVoiceDictationAudioRecorder? = current

    fun isSupported(): Boolean = current != null
}

/**
 * Returns `true` when joining [left] and [right] requires a single ASCII space so two ASCII/Latin
 * tokens do not fuse (`#17145` parity with `voiceDictationTextHelpers.ts`):
 * - ASCII word char `[A-Za-z0-9]` followed by ASCII word char `[A-Za-z0-9]`, OR
 * - ASCII sentence punctuation `[.!?,;:]` followed by ASCII letter `[A-Za-z]` (keeps `3.14` intact).
 * Never inserts a space at CJK boundaries or when whitespace is already present.
 */
@RaftCoreInternalApi
fun voiceDictationNeedsBoundarySpace(left: String, right: String): Boolean {
    if (left.isEmpty() || right.isEmpty()) return false
    val leftChar = left.last()
    val rightChar = right.first()
    return (leftChar.isAsciiAlphaNumeric() && rightChar.isAsciiAlphaNumeric()) ||
        (leftChar.isAsciiSentencePunctuation() && rightChar.isAsciiLetter())
}

private fun Char.isAsciiLetter(): Boolean = this in 'A'..'Z' || this in 'a'..'z'

private fun Char.isAsciiAlphaNumeric(): Boolean = isAsciiLetter() || this in '0'..'9'

private fun Char.isAsciiSentencePunctuation(): Boolean =
    this == '.' || this == '!' || this == '?' || this == ',' || this == ';' || this == ':'

/**
 * Half-open UTF-16 offset range `[start, endExclusive)` inside a composer draft identifying
 * uncommitted streaming voice dictation text (`0 <= start < endExclusive`).
 * Mirrors web `DictationRange { start, end }` (`voiceDictationTextHelpers.ts`).
 */
@RaftCoreInternalApi
data class VoiceDictationTextRange(
    val start: Int,
    val endExclusive: Int,
) {
    val length: Int
        get() = (endExclusive - start).coerceAtLeast(0)

    val isEmpty: Boolean
        get() = endExclusive <= start
}

/**
 * Clamps [range] safely into [text] and trims leading/trailing whitespace within the slice so only
 * non-whitespace uncommitted words receive the composing dotted underline (excluding joining spaces
 * inserted before or after the spoken phrase). Mirrors web `splitProvisionalText`.
 */
@RaftCoreInternalApi
fun trimVoiceDictationProvisionalRange(
    text: CharSequence,
    range: VoiceDictationTextRange?,
): VoiceDictationTextRange? {
    if (range == null || text.isEmpty()) return null
    val rawStart = range.start.coerceIn(0, text.length)
    val rawEnd = range.endExclusive.coerceIn(rawStart, text.length)
    if (rawEnd <= rawStart) return null
    var start = rawStart
    var end = rawEnd
    while (start < end && text[start].isWhitespace()) start += 1
    while (end > start && text[end - 1].isWhitespace()) end -= 1
    return if (end > start) VoiceDictationTextRange(start = start, endExclusive = end) else null
}

/** Result of applying one v2 `text` snapshot onto [VoiceDictationComposerSpan]. */
@RaftCoreInternalApi
data class VoiceDictationComposerUpdate(
    /** Complete next composer text with the dictated span replaced. */
    val composerText: String,
    /** Start UTF-16 offset of the inserted span (including any boundary join spaces). */
    val spanStart: Int,
    /** End UTF-16 offset of the inserted span (including any boundary join spaces). */
    val spanEnd: Int,
    /** Start UTF-16 offset of `frame.text` (after any left-boundary space). */
    val textStart: Int,
    /** UTF-16 offset marking the end of the confirmed (`stable_len`) prefix in [composerText]. */
    val stableEnd: Int,
    /** End UTF-16 offset of `frame.text` (before any right-boundary space). */
    val textEnd: Int,
    /** Selection start / collapsed caret offset recommended after applying this update. */
    val caretOffset: Int,
    /** Clamped `stable_len` relative to `frame.text` (`0..frame.text.length`). */
    val stableLen: Int,
    /** Whether `holt-live` marked this snapshot `refined: true`. */
    val refined: Boolean,
    /** Selection end offset (equals [caretOffset] unless restoring a non-collapsed initial selection). */
    val selectionEndOffset: Int = caretOffset,
    /**
     * Uncommitted provisional range `[stableEnd, textEnd)` inside [composerText] while listening
     * or while a stopped session is refining in the background, or `null` once confirmed
     * (`stableLen >= text.length`).
     */
    val provisionalRange: VoiceDictationTextRange? = null,
)

/**
 * Pure-Kotlin composer span helper for thin-client v2 dictation.
 *
 * - Captures `(baseText, insertStart, insertEnd)` when dictation begins and normalizes left/right
 *   boundary spacing cleanly (never inserting spaces at CJK boundaries).
 * - While active (and while draining in the background if untouched), replaces the dictated span
 *   with each whole-session `text` snapshot from `holt-live`, tracking `stableLen`, `refined`, and
 *   [lastProvisionalRange] (`[stableEnd, textEnd)` while listening and unconfirmed).
 * - Minimal client safety rule (`docs/contracts/voice-dictation-v2.md` §Client rendering rules):
 *   once the user edits the composer ([onUserEditedComposer]), latches [ignoreSubsequentText] to
 *   `true`, clears [lastProvisionalRange], and ignores ALL subsequent `text` frames so user edits
 *   are never overwritten.
 */
@RaftCoreInternalApi
class VoiceDictationComposerSpan(
    baseText: String,
    insertStart: Int = baseText.length,
    insertEnd: Int = insertStart,
    /**
     * Which text field the span lives in: the segmented quote block id, or `null` for the plain
     * composer. Spans only re-anchor on writes into the same field ([onOtherDictationWrote]).
     */
    val targetKey: String? = null,
) {
    val start: Int = insertStart.coerceIn(0, baseText.length)
    val end: Int = insertEnd.coerceIn(start, baseText.length)

    /** The selection the dictation replaces; restored by [discardProvisional] between [prefix] and [suffix]. */
    private val selectedText: String = baseText.substring(start, end)
    private var prefix: String = baseText.substring(0, start)
    private var suffix: String = baseText.substring(end)

    var hasAppliedText: Boolean = false
        private set

    var stopping: Boolean = false
        private set

    var ignoreSubsequentText: Boolean = false
        private set

    var lastText: String = ""
        private set

    var lastStableLen: Int = 0
        private set

    var lastRefined: Boolean = false
        private set

    var lastComposerText: String = baseText
        private set

    var lastProvisionalRange: VoiceDictationTextRange? = null
        private set

    /**
     * Transitions the span into post-stop drain mode (still applies frames and retains any
     * unfinalized [lastProvisionalRange] until a settled snapshot arrives, drain ends, or the
     * user edits the composer).
     */
    fun markStopping() {
        stopping = true
        if (ignoreSubsequentText) {
            lastProvisionalRange = null
        }
    }

    /**
     * Records a user edit in the composer. When [currentComposerText] is supplied and equals
     * [lastComposerText], ignores the programmatic write echo; otherwise latches
     * [ignoreSubsequentText] = `true` and clears [lastProvisionalRange] so no subsequent `text`
     * snapshot can overwrite user edits.
     */
    fun onUserEditedComposer(currentComposerText: String? = null) {
        if (currentComposerText != null && currentComposerText == lastComposerText) {
            return
        }
        ignoreSubsequentText = true
        lastProvisionalRange = null
    }

    /**
     * Another dictation (a later session, or a pending HTTP fallback) wrote [composerText]. When that
     * write left this span's own text untouched (it changed only text before or after it), the span is
     * re-anchored so the write's echo is not mistaken for a user edit and a later [applyText] keeps it.
     * A write that overlaps this span latches [ignoreSubsequentText] like a user edit.
     */
    fun onOtherDictationWrote(composerText: String) {
        val old = lastComposerText
        if (ignoreSubsequentText || composerText == old) return
        val maxCommon = minOf(old.length, composerText.length)
        var common = 0
        while (common < maxCommon && old[common] == composerText[common]) common += 1
        var commonTail = 0
        while (
            commonTail < maxCommon - common &&
            old[old.length - 1 - commonTail] == composerText[composerText.length - 1 - commonTail]
        ) {
            commonTail += 1
        }
        val spanStart = prefix.length
        val spanEnd = old.length - suffix.length
        when {
            // Changed region [common, old.length - commonTail) lies before the span: shift it.
            old.length - commonTail <= spanStart -> {
                val shift = composerText.length - old.length
                prefix = composerText.substring(0, spanStart + shift)
                lastProvisionalRange =
                    lastProvisionalRange?.let { VoiceDictationTextRange(start = it.start + shift, endExclusive = it.endExclusive + shift) }
            }
            // ...or after it.
            common >= spanEnd -> suffix = composerText.substring(spanEnd)
            else -> {
                onUserEditedComposer(composerText)
                return
            }
        }
        lastComposerText = composerText
    }

    /** Convenience overload applying a decoded [VoiceDictationV2ServerFrame.Text]. */
    fun applyFrame(frame: VoiceDictationV2ServerFrame.Text): VoiceDictationComposerUpdate? =
        applyText(text = frame.text, stableLen = frame.stableLen, refined = frame.refined)

    /**
     * Applies a whole-session transcript snapshot to the recorded span. Returns `null` when
     * [ignoreSubsequentText] is latched or when an empty snapshot arrives before any text has been
     * applied (preserving an initial non-collapsed selection).
     */
    fun applyText(
        text: String,
        stableLen: Int = text.length,
        refined: Boolean = false,
    ): VoiceDictationComposerUpdate? {
        if (ignoreSubsequentText) return null
        if (!hasAppliedText && text.isEmpty()) return null

        val clampedStableLen = stableLen.coerceIn(0, text.length)
        val leadingSpace = if (voiceDictationNeedsBoundarySpace(prefix, text)) " " else ""
        val trailingSpace = if (voiceDictationNeedsBoundarySpace(text, suffix)) " " else ""
        val inserted = "$leadingSpace$text$trailingSpace"
        val nextComposerText = "$prefix$inserted$suffix"

        val spanStart = prefix.length
        val textStart = spanStart + leadingSpace.length
        val stableEnd = textStart + clampedStableLen
        val textEnd = textStart + text.length
        val spanEnd = spanStart + inserted.length
        val provisionalRange =
            if (stableEnd < textEnd) {
                VoiceDictationTextRange(start = stableEnd, endExclusive = textEnd)
            } else {
                null
            }

        hasAppliedText = true
        lastText = text
        lastStableLen = clampedStableLen
        lastRefined = refined
        lastComposerText = nextComposerText
        lastProvisionalRange = provisionalRange

        return VoiceDictationComposerUpdate(
            composerText = nextComposerText,
            spanStart = spanStart,
            spanEnd = spanEnd,
            textStart = textStart,
            stableEnd = stableEnd,
            textEnd = textEnd,
            caretOffset = textEnd,
            stableLen = clampedStableLen,
            refined = refined,
            selectionEndOffset = textEnd,
            provisionalRange = provisionalRange,
        )
    }

    /**
     * Discards any uncommitted live partial tail (used on explicit Escape cancel, matching web
     * `finishV2SnapshotState(..., keepProvisional = false)`):
     * - If nothing has been confirmed yet (`lastStableLen == 0`), restores the initial base draft
     *   and original selection `(start, end)`.
     * - If earlier utterances were confirmed (`lastStableLen > 0`), keeps the confirmed prefix and
     *   removes only the uncommitted tail.
     * Returns `null` when no uncommitted partial is active or the user already edited the composer.
     */
    fun discardProvisional(): VoiceDictationComposerUpdate? {
        if (ignoreSubsequentText || !hasAppliedText || lastProvisionalRange == null) return null
        val stableLen = lastStableLen.coerceIn(0, lastText.length)
        if (stableLen <= 0) {
            hasAppliedText = false
            lastText = ""
            lastStableLen = 0
            lastRefined = false
            val restored = "$prefix$selectedText$suffix"
            val restoredStart = prefix.length
            val restoredEnd = restoredStart + selectedText.length
            lastComposerText = restored
            lastProvisionalRange = null
            return VoiceDictationComposerUpdate(
                composerText = restored,
                spanStart = restoredStart,
                spanEnd = restoredEnd,
                textStart = restoredStart,
                stableEnd = restoredStart,
                textEnd = restoredStart,
                caretOffset = restoredStart,
                stableLen = 0,
                refined = false,
                selectionEndOffset = restoredEnd,
                provisionalRange = null,
            )
        }
        val confirmedPrefix = lastText.substring(0, stableLen)
        return applyText(text = confirmedPrefix, stableLen = confirmedPrefix.length, refined = false)
    }
}

/** Foreground lifecycle phase of [VoiceDictationV2Controller]. */
@RaftCoreInternalApi
enum class VoiceDictationV2Phase {
    /** Idle (not capturing mic; a just-stopped session may still be draining in background). */
    Idle,

    /** Mic acquisition in flight (active yellow circle + static resting halo, zero blocking overlay). */
    Connecting,

    /** Mic capture is live; audio-reactive halo breathes while permit/WS connect & stream run. */
    Listening,
}

/** Conversation ownership key used to abort dictation cleanly on server/channel/thread switch. */
@RaftCoreInternalApi
data class VoiceDictationV2Owner(
    val serverId: String,
    val channelId: String? = null,
    val threadId: String? = null,
)

/** Typed errors surfaced in [VoiceDictationV2State.error]. */
@RaftCoreInternalApi
sealed interface VoiceDictationV2Error {
    data object PermissionDenied : VoiceDictationV2Error

    data object DeviceUnavailable : VoiceDictationV2Error

    /** Microphone produced only all-zero PCM samples across the leading dead-mic window (`slock#17797`). */
    data object MicrophoneSilent : VoiceDictationV2Error

    data class AudioCaptureFailed(val reason: String? = null) : VoiceDictationV2Error

    data class PermitRefused(val failure: VoiceDictationV2PermitFailure) : VoiceDictationV2Error

    data class StreamError(
        val code: VoiceDictationV2ErrorCode,
        val message: String? = null,
    ) : VoiceDictationV2Error

    data class ConnectionLost(
        val reason: String? = null,
        val isNetworkFailure: Boolean = true,
    ) : VoiceDictationV2Error
}

/** Why a live dictation session is approaching its remaining duration cap (`slock#17797`). */
@RaftCoreInternalApi
enum class VoiceDictationDurationCapReason(val wire: String) {
    Quota("quota"),
    SessionLimit("session_limit"),
}

/** Remaining-duration countdown notice in the final 60 s before session or daily quota cap (`slock#17797`). */
@RaftCoreInternalApi
data class VoiceDictationDurationWarning(
    val remainingSeconds: Int,
    val maxDurationSeconds: Int,
    val capReason: VoiceDictationDurationCapReason,
)

/** UI state of the "Retry transcription" entry; [expiresAtEpochMs] never moves. */
@RaftCoreInternalApi
data class VoiceDictationFallbackRetryState(
    val expiresAtEpochMs: Long,
    val networkFailure: Boolean = false,
)

/** Immutable UI-observable snapshot emitted by [VoiceDictationV2Controller.state]. */
@RaftCoreInternalApi
data class VoiceDictationV2State(
    val phase: VoiceDictationV2Phase = VoiceDictationV2Phase.Idle,
    val owner: VoiceDictationV2Owner? = null,
    /** Normalized microphone input level in `0f..1f`. */
    val audioLevel: Float = 0f,
    /** Latest daily quota summary returned by `POST /api/voice/dictation/permits`. */
    val quota: VoiceDictationV2Quota? = null,
    /** True when `holt-live` failed open under the 180 s cap (`quota_degraded: true`). */
    val quotaDegraded: Boolean = false,
    /** Server-computed daily quota warning level (`none` | `low` | `critical`, `slock#17593`). */
    val quotaWarning: VoiceDictationQuotaWarningLevel = VoiceDictationQuotaWarningLevel.None,
    /** Maximum duration in seconds granted for the active/last session. */
    val maxDurationSeconds: Int? = null,
    /** Final-60s countdown before the active session hits its session or daily quota limit (`slock#17797`). */
    val durationWarning: VoiceDictationDurationWarning? = null,
    /** Active failure (cleared on the next [VoiceDictationV2Controller.start] or [VoiceDictationV2Controller.clearError]). */
    val error: VoiceDictationV2Error? = null,
    /** Most recent composer span update applied during the current/last session. */
    val lastUpdate: VoiceDictationComposerUpdate? = null,
    /** True while a stopped session is draining post-stop final/refined snapshots in the background. */
    val hasBackgroundDrain: Boolean = false,
    /**
     * How many stops this controller kept (drained for text) rather than dropped, including a stop
     * the server makes (the duration cap, or the stream completing while live): an ignored short
     * tap, a stop before the mic came up, a failure and a cancel leave it as it was. The push-to-talk stop
     * haptic follows it (#proj-mobile #467).
     */
    val keptRecordings: Int = 0,
    /** Always `false` under WYSIWYG instant submit; retained on state for source compatibility. */
    val awaitingSubmitFinal: Boolean = false,
    /** True when daily dictation quota was exhausted in this owner (persists across [VoiceDictationV2Controller.clearError]). */
    val quotaExhausted: Boolean = false,
    /** ISO reset timestamp for the persistent quota-exhausted state (persists across [VoiceDictationV2Controller.clearError]). */
    val quotaExhaustedResetsAtIso: String? = null,
    /** Epoch millis parsed from [quotaExhaustedResetsAtIso] when available. */
    val quotaExhaustedResetsAtEpochMs: Long? = null,
    /**
     * Uncommitted provisional UTF-16 range `[start, endExclusive)` in the active composer draft
     * while listening or while a stopped session is refining in the background, or `null` once
     * confirmed (`stableLen >= text.length`), background drain ends, cancelled, errored, submitted,
     * or detached by a manual user edit. Mirrors web `VoiceDictationState.provisionalRange`.
     */
    val provisionalRange: VoiceDictationTextRange? = null,
    /**
     * Most recent completed dictation snapshot eligible for internal-only opt-in bad-case reporting
     * (`voice_feedback_sample_v0`, `#wg-call:#7`). Mirrors web `VoiceDictationState.recentFeedbackTarget`.
     */
    val recentFeedbackTarget: VoiceDictationFeedbackTarget? = null,
    /** True while a whole-utterance `POST /v1/dictate` fallback upload is running (`#wg-live:#42`). */
    val fallbackUploading: Boolean = false,
    /**
     * Lightweight "Retry transcription" entry after an automatic HTTP fallback upload failed; `null`
     * once it succeeded, was dismissed, or its 3-minute retention expired.
     */
    val fallbackRetry: VoiceDictationFallbackRetryState? = null,
) {
    val isActive: Boolean
        get() = phase == VoiceDictationV2Phase.Connecting || phase == VoiceDictationV2Phase.Listening

    /**
     * Returns true while daily quota is exhausted and [nowEpochMs] has not yet reached the reset
     * instant. Persists even after dismissing the error banner so the Mic stays disabled until reset.
     */
    fun isQuotaExhaustedAt(nowEpochMs: Long): Boolean {
        val exhausted =
            quotaExhausted ||
                (quota != null && quota.limitSeconds > 0 && quota.remainingSeconds <= 0)
        if (!exhausted) return false
        val resetsAtMs = quotaExhaustedResetsAtEpochMs ?: quota?.resetsAtEpochMs
        if (resetsAtMs != null && nowEpochMs >= resetsAtMs) return false
        return true
    }
}

/**
 * Thin-client v2 composer dictation controller:
 * - Zero-wait instant start (`Connecting -> Listening` immediately once mic starts; permit + WS
 *   connect run concurrently in the background).
 * - Strict fail-closed 10 s pre-ready audio buffer (`VOICE_DICTATION_MAX_PRE_READY_CHUNKS = 100`).
 * - Non-blocking `stop()` that returns foreground to `Idle` immediately while draining final/refined
 *   snapshots in the background up to `10.5 s`.
 * - Instant WYSIWYG submit (`finishForSubmit` / `awaitPendingFinalBeforeSend`): tapping Send while
 *   dictation is active or refining immediately stops the mic (0 ms post-roll), closes the socket
 *   with `submit`, clears any provisional underline, drops late frames, and sends visible text
 *   immediately with zero wait and no spinner.
 * - Persistent quota-exhausted state surviving banner dismissal until `resetsAt` or owner switch.
 */
@RaftCoreInternalApi
class VoiceDictationV2Controller(
    private val permitApi: VoiceDictationV2PermitApi,
    private val streamConnector: VoiceDictationV2StreamConnector,
    private val scope: CoroutineScope,
    private val audioRecorderProvider: () -> RaftVoiceDictationAudioRecorder? =
        RaftVoiceDictationAudioRecorderRegistry::currentOrNull,
    private val stopDrainTimeoutMs: Long? = null,
    private val submitFinalWaitMs: Long = VOICE_DICTATION_DEFAULT_SUBMIT_FINAL_WAIT_MS,
    private val stopPostRollMs: Long? = null,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val onOutcomeReport: ((VoiceDictationOutcomeReport) -> Unit)? = null,
    private val privacyModeProvider: () -> RaftPrivacyMode = { RaftTelemetryPrivacy.state.value },
    private val clientPlatformProvider: () -> VoiceFeedbackClientPlatform = ::currentVoiceFeedbackClientPlatform,
    private val onSessionTelemetry: ((serverId: String, summary: VoiceDictationSessionSummary) -> Unit)? = null,
    private val feedbackThrottle: VoiceDictationFeedbackThrottle =
        VoiceDictationFeedbackThrottle(
            store = InMemoryVoiceDictationFeedbackThrottleStore(),
            nowMillis = nowMillis,
        ),
    private val onDiagnosticLog: (tag: String, message: String) -> Unit = { tag, message ->
        raftLogInfo(tag, message)
    },
    private val connectTimeoutMsOverride: Long? = null,
    private val fallbackAfterMsOverride: Long? = null,
    private val audioEncoderFactoryProvider: () -> VoiceDictationAudioEncoderFactory? =
        RaftVoiceDictationAudioEncoderRegistry::currentOrNull,
    /** Reads a stream host's `GET /health`; `null` means no probe, so Opus is never used. */
    private val codecCapabilityProbe: VoiceDictationCodecCapabilityProbe? = null,
    private val opusCapabilityCache: VoiceDictationOpusCapabilityCache = VoiceDictationOpusCapabilityCache.Process,
    private val codecProbeWaitMs: Long = VOICE_DICTATION_CODEC_PROBE_WAIT_MS,
    /** Where blocking platform encoder calls run; `null` runs them inline (tests). */
    private val encoderDispatcher: CoroutineDispatcher? = Dispatchers.Default,
    /** Sends whole-utterance `POST /v1/dictate` fallback uploads; `null` turns the HTTP fallback off. */
    private val httpUploader: VoiceDictationHttpUploader? = null,
    private val httpFallbackGateCache: VoiceDictationHttpFallbackGateCache = VoiceDictationHttpFallbackGateCache.Process,
    private val fallbackRetentionTtlMs: Long = VOICE_DICTATION_FALLBACK_RETENTION_TTL_MS,
    /** Leading all-zero PCM duration (ms) before emitting [VoiceDictationV2Error.MicrophoneSilent] (`0` disables). */
    private val deadMicSilenceMs: Long = VOICE_DICTATION_DEFAULT_DEAD_MIC_SILENCE_MS,
    /** Minimum recording duration (ms) below which a textless button stop is silently ignored (`0` disables). */
    private val minRecordingMs: Long = VOICE_DICTATION_DEFAULT_MIN_RECORDING_MS,
    /** Final-seconds countdown window before session or daily quota cap (`0` disables). */
    private val durationWarningThresholdSeconds: Int = VOICE_DICTATION_DEFAULT_DURATION_WARNING_THRESHOLD_SECONDS,
) {
    private sealed interface DialAttemptOutcome {
        data object Completed : DialAttemptOutcome

        /** The host refused `codec:"opus"` before `ready`: redial the same URL once with PCM16. */
        data object RetryWithPcm : DialAttemptOutcome

        data class TransportFailure(val error: VoiceDictationV2Error) : DialAttemptOutcome

        data class TerminalError(val error: VoiceDictationV2Error) : DialAttemptOutcome
    }

    private class AttemptSettledCancellation(val outcome: DialAttemptOutcome) : CancellationException("attempt_settled")
    private class QueuedAudioChunk(
        val bytes: ByteArray,
        val preReady: Boolean,
    )

    private data class SessionTimingSnapshot(
        val permitMs: Long? = null,
        val wsConnectMs: Long? = null,
        val readyWaitMs: Long? = null,
        val parallelPermit: Boolean = false,
        val callerContextFallback: Boolean = false,
    )

    private inner class Session(
        val id: Long,
        val owner: VoiceDictationV2Owner,
        val language: String?,
        val recorder: RaftVoiceDictationAudioRecorder,
        val span: VoiceDictationComposerSpan,
        val startedAtMs: Long,
        mode: VoiceDictationSessionMode,
        deferStartMode: Boolean,
        val onComposerUpdate: (VoiceDictationComposerUpdate) -> Unit,
    ) {
        val liveAudioChannel: Channel<QueuedAudioChunk> = Channel(Channel.UNLIMITED)
        val readyReceived: CompletableDeferred<Unit> = CompletableDeferred()
        val recorderReleased: CompletableDeferred<Unit> = CompletableDeferred()
        val startModeDeferred: CompletableDeferred<VoiceDictationSessionMode> =
            CompletableDeferred<VoiceDictationSessionMode>().apply {
                if (!deferStartMode) {
                    complete(mode)
                }
            }

        // Protected by [stateLock].
        val preReadyQueue: ArrayDeque<ByteArray> = ArrayDeque()
        val metrics: VoiceDictationSessionMetrics =
            VoiceDictationSessionMetrics(
                mode = mode,
                startedAtMs = startedAtMs,
            )
        var aborted: Boolean = false
        var stopping: Boolean = false
        var transportReady: Boolean = false
        var stopDispatchStarted: Boolean = false
        var stopFrameSent: Boolean = false
        var recorderNeedsStop: Boolean = false
        var recorderStopStarted: Boolean = false
        var recorderStopped: Boolean = false
        var micFlushed: Boolean = false
        var sessionId: String? = null
        var traceId: String? = null
        var streamUrlSource: String? = null
        var resolvedPolicy: ResolvedVoiceDictationClientPolicy =
            resolveVoiceDictationClientPolicy(dto = null, hasFallbackUrl = false)
        var preReadyMaxChunks: Int = VOICE_DICTATION_MAX_PRE_READY_CHUNKS
        var usedFallback: Boolean = false

        /** The permit's `clientPolicy.audioCodecs` allows Opus (server switch `dictation_opus_v0`). */
        var opusWanted: Boolean = false

        /** Once an attempt fell back to PCM16 after a refusal, later attempts never go back to Opus. */
        var codecLockedPcm: Boolean = false
        var activeAttemptId: Int = 0
        var timedOutAttemptId: Int = 0
        var drainTimeoutRescheduled: Boolean = false
        var connectedAtMs: Long? = null
        var firstPartialAtMs: Long? = null
        var permitStartedAtMs: Long? = null
        var permitFinishedAtMs: Long? = null
        var wsConnectStartedAtMs: Long? = null
        var wsConnectedAtMs: Long? = null
        var parallelPermit: Boolean = false
        var callerContextFallback: Boolean = false
        var transcriptCapture: DictationTranscriptCapture = DictationTranscriptCapture()
        var closeReason: String = VOICE_DICTATION_CLOSE_REASON_DONE
        var closeReasonLatched: Boolean = false
        var connection: VoiceDictationV2StreamConnection? = null
        var connectionClosed: Boolean = false
        var runJob: Job? = null
        var senderJob: Job? = null
        var handshakeTimeoutJob: Job? = null
        var stopJob: Job? = null
        var drainTimeoutJob: Job? = null
        var durationWarningJob: Job? = null

        // Guardrails (`slock#17797`); protected by [stateLock].
        var heardNonZeroAudio: Boolean = false
        var leadingZeroSamples: Long = 0L

        // Weak-network HTTP fallback (`#wg-live:#42`); all protected by [stateLock].
        /** Memory-only copy of this utterance; `null` once released or handed to its fallback upload. */
        var retained: VoiceDictationRetainedAudio? = null

        /** Feeds PCM to the retention Opus encoder (Opus retention only). */
        var retentionQueue: VoiceDictationRetentionPcmQueue? = null
        var retentionEncoderJob: Job? = null

        /** `clientPolicy.httpFallback` for this session (permit), or the last known value when the permit failed. */
        var httpFallbackGate: Boolean? = null

        /** Set once the WebSocket path was given up for the whole-utterance upload. */
        var fallbackReason: VoiceDictationFallbackReason? = null

        /** Whether the failure that entered HTTP fallback was a network/transport failure. */
        var initialFailureWasNetwork: Boolean = true

        /** True while the mic keeps recording locally after the WebSocket path was given up. */
        var localRecording: Boolean = false
        var capStopRequested: Boolean = false
        var maxDurationMs: Long? = null

        /** Set once the released utterance moved to its own fallback upload. */
        var fallbackHandedOff: Boolean = false

        /** When set, [completeSession] keeps the summary for the fallback upload to emit with its result. */
        var deferTelemetry: Boolean = false
        var deferredTiming: SessionTimingSnapshot = SessionTimingSnapshot()

        /** Summary built at session end; the fallback upload emits it (with its result) later. */
        var emittedSummary: VoiceDictationSessionSummary? = null
        val localRecordingEnded: CompletableDeferred<Unit> = CompletableDeferred()

        fun releaseRetentionLocked() {
            retained?.release()
            retained = null
            // Cancelling zeroes the chunks still queued for the encoder.
            retentionQueue?.cancel()
            retentionQueue = null
            retentionEncoderJob?.cancel()
            retentionEncoderJob = null
        }

        fun timingSnapshotLocked(): SessionTimingSnapshot =
            SessionTimingSnapshot(
                permitMs =
                    permitStartedAtMs?.let { start ->
                        permitFinishedAtMs?.let { finish -> (finish - start).coerceAtLeast(0L) }
                    },
                wsConnectMs =
                    wsConnectStartedAtMs?.let { start ->
                        wsConnectedAtMs?.let { finish -> (finish - start).coerceAtLeast(0L) }
                    },
                readyWaitMs =
                    wsConnectedAtMs?.let { wsConnected ->
                        metrics.connectedAtMs?.let { readyAt -> (readyAt - wsConnected).coerceAtLeast(0L) }
                    },
                parallelPermit = parallelPermit,
                callerContextFallback = callerContextFallback,
            )

        fun markRecorderNeedsStop() {
            synchronized(stateLock) { recorderNeedsStop = true }
        }

        fun recordCloseReasonLocked(reason: String) {
            if (!closeReasonLatched) {
                closeReasonLatched = true
                closeReason = reason
            }
        }

        fun resolvedCloseReason(): String = synchronized(stateLock) { closeReason }

        fun attachConnection(conn: VoiceDictationV2StreamConnection): Boolean =
            synchronized(stateLock) {
                // After the switch to the HTTP fallback, a late WebSocket is closed at once.
                if (aborted || connectionClosed || fallbackReason != null || !isLiveLocked(this)) {
                    false
                } else {
                    connection = conn
                    true
                }
            }

        fun detachConnectionLocked(expected: VoiceDictationV2StreamConnection): Boolean {
            if (connection !== expected) return false
            connection = null
            connectionClosed = false
            return true
        }

        suspend fun stopRecorderOnce() {
            val target =
                synchronized(stateLock) {
                    if (recorderNeedsStop && !recorderStopStarted) {
                        recorderStopStarted = true
                        recorder
                    } else {
                        null
                    }
                }
            if (target != null) {
                withContext(NonCancellable) {
                    try {
                        runCatching { target.stop() }
                    } finally {
                        synchronized(stateLock) {
                            recorderStopped = true
                        }
                        recorderReleased.complete(Unit)
                    }
                }
            } else {
                val shouldComplete = synchronized(stateLock) { !recorderNeedsStop || recorderStopped }
                if (shouldComplete) {
                    recorderReleased.complete(Unit)
                } else {
                    recorderReleased.await()
                }
            }
        }

        suspend fun closeConnectionOnce() {
            val (connectionToClose, reason) =
                synchronized(stateLock) {
                    if (!connectionClosed && connection != null) {
                        connectionClosed = true
                        connection to closeReason
                    } else {
                        null to closeReason
                    }
                }
            if (connectionToClose != null) {
                runCatching {
                    connectionToClose.close(
                        code = RaftWebSocketSession.NORMAL_CLOSURE,
                        reason = reason,
                    )
                }
            }
        }

        suspend fun cleanupResources() {
            synchronized(stateLock) {
                preReadyQueue.clear()
                // A live fallback upload still needs the segment; it is released when the session ends.
                if (aborted || fallbackReason == null) releaseRetentionLocked()
            }
            liveAudioChannel.close()
            stopRecorderOnce()
            closeConnectionOnce()
        }
    }

    private val stateLock = SynchronizedObject()
    private var nextSessionId: Long = 0L
    private var activeSession: Session? = null
    private var backgroundSession: Session? = null
    private var pendingRecorderCleanupJob: Job? = null
    private var pendingReRecordSignal: Boolean = false
    private val codecProbeJobs: HashMap<String, Job> = HashMap()

    private val outcomeTracker =
        VoiceDictationOutcomeTracker(
            nowMillis = nowMillis,
            clientPlatformProvider = clientPlatformProvider,
            privacyModeProvider = privacyModeProvider,
            onOutcomeReport = { report -> onOutcomeReport?.invoke(report) },
        )

    private val stateFlow = MutableStateFlow(VoiceDictationV2State())

    val state: StateFlow<VoiceDictationV2State> = stateFlow.asStateFlow()

    /** Current clock instant in epoch milliseconds (exposed for UI reset-time checks). */
    fun currentEpochMillis(): Long = nowMillis()

    /** Returns true while daily quota is currently exhausted (not yet past `resetsAt`). */
    fun isQuotaExhausted(): Boolean = stateFlow.value.isQuotaExhaustedAt(nowMillis())

    /** Clears expired `quotaExhausted*` fields once the local clock reaches `resetsAt`. */
    fun refreshQuotaExhaustedState() {
        val now = nowMillis()
        synchronized(stateLock) {
            val current = stateFlow.value
            if (current.quotaExhausted && !current.isQuotaExhaustedAt(now)) {
                stateFlow.value =
                    current.copy(
                        quotaExhausted = false,
                        quotaExhaustedResetsAtIso = null,
                        quotaExhaustedResetsAtEpochMs = null,
                    )
            }
        }
    }

    /** Always `false` under WYSIWYG instant submit (Send never blocks waiting on a post-stop final). */
    fun isAwaitingSubmitFinal(): Boolean = false

    /**
     * Always `false` under WYSIWYG instant submit ("所见即所发"): composer Send dispatches visible
     * composer text immediately via [finishForSubmit] with 0 ms wait and no spinner whether
     * dictation is actively listening, connecting, or refining in the background.
     */
    fun needsSubmitFinalWait(): Boolean = false

    /** Updates and settles the active foreground session's gesture mode (`Tap` or `Hold`). */
    fun setSessionMode(mode: VoiceDictationSessionMode) {
        val deferredToComplete =
            synchronized(stateLock) {
                val active = activeSession?.takeIf { !it.aborted } ?: return
                active.metrics.mode = mode
                active.startModeDeferred
            }
        deferredToComplete.complete(mode)
    }

    /**
     * Starts a new v2 dictation session for [serverId] / [channelId] / [threadId], anchored at
     * `(baseText, insertStart, insertEnd)`. Any previously active or background session is aborted
     * cleanly first.
     *
     * When [deferStartMode] is `true` (Option A gesture-settled startup), microphone capture + PCM
     * buffering, permit fetch, and WebSocket connect all start immediately in parallel, while only
     * the v2 `start` frame waits until [setSessionMode] (or [stop]) settles `"tap"` vs `"hold"`.
     */
    fun start(
        serverId: String,
        channelId: String? = null,
        threadId: String? = null,
        language: String? = null,
        baseText: String = "",
        insertStart: Int = baseText.length,
        insertEnd: Int = insertStart,
        draftBefore: String? = null,
        draftAfter: String? = null,
        contactHints: List<String>? = null,
        mode: VoiceDictationSessionMode = VoiceDictationSessionMode.Tap,
        deferStartMode: Boolean = false,
        /** The segmented quote block id the dictation writes into; `null` for the plain composer. */
        targetKey: String? = null,
        onComposerUpdate: (VoiceDictationComposerUpdate) -> Unit,
    ) {
        val cleanServerId = serverId.trim()
        val cleanChannelId = channelId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanThreadId = threadId?.trim()?.takeIf { it.isNotEmpty() }
        // Normalize once at session start; pass transiently to Step 2 permit request only (never
        // retained in VoiceDictationV2State, outcome tracker, feedback target, logs, or traces).
        val normalizedDraftBefore = normalizeVoiceDictationDraftBefore(draftBefore)
        val normalizedDraftAfter = normalizeVoiceDictationDraftAfter(draftAfter)
        val normalizedContactHints = normalizeVoiceDictationContactHints(contactHints)
        val owner =
            VoiceDictationV2Owner(
                serverId = cleanServerId,
                channelId = cleanChannelId,
                threadId = cleanThreadId,
            )

        // Tapping the voice button while the composer is still composing ends that state at once (web
        // `start` -> `abortBackground("restarted")`, artin 12-02): the stopped session is aborted below
        // with the text it already wrote kept as plain text, and its whole-utterance HTTP upload is
        // dropped (or, still in its post-roll, never started) so no late answer lands. Only a failed
        // upload's idle "Retry transcription" entry outlives a new dictation in the same conversation.
        clearFallbackEntries(VoiceDictationFallbackResult.Failed) { it.uploading || it.ctx.owner != owner }
        val now = nowMillis()
        val abandonedCandidate = outcomeTracker.onStartNewSession(now)
        if (abandonedCandidate?.reRecorded == true) {
            synchronized(stateLock) {
                pendingReRecordSignal = true
            }
        }
        val previousCleanup =
            abortAllSessionsLocked(
                resetState = false,
                closeReason = VOICE_DICTATION_CLOSE_REASON_SUPERSEDED,
                activeStopReason = VoiceDictationStopReason.Reset,
            )

        if (cleanServerId.isEmpty()) {
            synchronized(stateLock) {
                stateFlow.value =
                    VoiceDictationV2State(
                        phase = VoiceDictationV2Phase.Idle,
                        owner = null,
                        error = VoiceDictationV2Error.PermitRefused(VoiceDictationV2PermitFailure.InvalidRequest()),
                    )
            }
            return
        }

        val recorder = audioRecorderProvider()
        if (recorder == null) {
            synchronized(stateLock) {
                stateFlow.value =
                    VoiceDictationV2State(
                        phase = VoiceDictationV2Phase.Idle,
                        owner = owner,
                        error = VoiceDictationV2Error.DeviceUnavailable,
                    )
            }
            emitImmediateStartFailureTelemetry(
                serverId = cleanServerId,
                mode = mode,
                startedAtMs = now,
                errorCode = VoiceDictationSessionErrorCode.MicNone,
            )
            return
        }

        val sampleRateHz = recorder.sampleRateHz
        if (sampleRateHz !in VOICE_DICTATION_MIN_SAMPLE_RATE_HZ..VOICE_DICTATION_MAX_SAMPLE_RATE_HZ) {
            synchronized(stateLock) {
                stateFlow.value =
                    VoiceDictationV2State(
                        phase = VoiceDictationV2Phase.Idle,
                        owner = owner,
                        error = VoiceDictationV2Error.AudioCaptureFailed("Unsupported sample rate: $sampleRateHz"),
                    )
            }
            emitImmediateStartFailureTelemetry(
                serverId = cleanServerId,
                mode = mode,
                startedAtMs = now,
                errorCode = VoiceDictationSessionErrorCode.MicUnsupported,
            )
            return
        }

        val session =
            synchronized(stateLock) {
                nextSessionId += 1L
                val created =
                    Session(
                        id = nextSessionId,
                        owner = owner,
                        language = language,
                        recorder = recorder,
                        span =
                            VoiceDictationComposerSpan(
                                baseText = baseText,
                                insertStart = insertStart,
                                insertEnd = insertEnd,
                                targetKey = targetKey,
                            ),
                        startedAtMs = now,
                        mode = mode,
                        deferStartMode = deferStartMode,
                        onComposerUpdate = onComposerUpdate,
                    )
                val prev = stateFlow.value
                val keepExhausted = prev.owner == owner && prev.isQuotaExhaustedAt(now)
                activeSession = created
                setUpRetentionLocked(created, sampleRateHz)
                stateFlow.value =
                    VoiceDictationV2State(
                        phase = VoiceDictationV2Phase.Connecting,
                        owner = owner,
                        audioLevel = 0f,
                        quota = null,
                        quotaDegraded = false,
                        maxDurationSeconds = null,
                        error = null,
                        lastUpdate = null,
                        hasBackgroundDrain = false,
                        keptRecordings = prev.keptRecordings,
                        awaitingSubmitFinal = false,
                        quotaExhausted = keepExhausted,
                        quotaExhaustedResetsAtIso = if (keepExhausted) prev.quotaExhaustedResetsAtIso else null,
                        quotaExhaustedResetsAtEpochMs = if (keepExhausted) prev.quotaExhaustedResetsAtEpochMs else null,
                    )
                // An earlier utterance's pending upload or retry entry stays visible.
                publishFallbackUiLocked()
                created
            }

        val job =
            scope.launch {
                var parallelPermitDeferred: Deferred<VoiceDictationV2PermitOutcome>? = null
                try {
                    previousCleanup?.join()
                    if (!isActiveForeground(session)) return@launch

                    val preAuthorized =
                        runCatching { session.recorder.hasRecordAudioPermission() }.getOrDefault(false)
                    if (preAuthorized) {
                        synchronized(stateLock) {
                            session.parallelPermit = true
                        }
                        parallelPermitDeferred =
                            async {
                                requestPermitSafely(
                                    session = session,
                                    draftBefore = normalizedDraftBefore,
                                    draftAfter = normalizedDraftAfter,
                                    contactHints = normalizedContactHints,
                                )
                            }
                    }

                    // Step 1: Acquire microphone first so OS permission prompts cannot expire the
                    // 60 s permit connect window and permission denial never hits /permits or WS.
                    // When RECORD_AUDIO is already granted, permit fetch overlaps with mic startup above.
                    val audioStart =
                        try {
                            session.recorder.start(
                                onPcmChunk = { bytes -> handleAudioChunk(session, bytes) },
                                onAudioLevel = { level -> updateAudioLevel(session, level) },
                            )
                        } catch (cancellation: CancellationException) {
                            parallelPermitDeferred?.cancel()
                            session.markRecorderNeedsStop()
                            throw cancellation
                        } catch (error: Throwable) {
                            parallelPermitDeferred?.cancel()
                            failSession(session, error = VoiceDictationV2Error.AudioCaptureFailed(error.message))
                            return@launch
                        }

                    when (audioStart) {
                        VoiceDictationAudioStartResult.Started -> {
                            session.markRecorderNeedsStop()
                            val micReadyAt = nowMillis()
                            // Zero-wait instant start: transition to Listening immediately once mic
                            // capture is live while permit + WS connect run concurrently below.
                            val enteredListening =
                                synchronized(stateLock) {
                                    if (session.aborted || activeSession !== session) {
                                        false
                                    } else {
                                        if (session.metrics.micReadyAtMs == null) {
                                            session.metrics.micReadyAtMs = micReadyAt
                                        }
                                        stateFlow.value = stateFlow.value.copy(phase = VoiceDictationV2Phase.Listening)
                                        true
                                    }
                                }
                            if (!enteredListening) {
                                parallelPermitDeferred?.cancel()
                                return@launch
                            }
                        }
                        VoiceDictationAudioStartResult.PermissionDenied -> {
                            parallelPermitDeferred?.cancel()
                            failSession(session, error = VoiceDictationV2Error.PermissionDenied)
                            return@launch
                        }
                        VoiceDictationAudioStartResult.DeviceUnavailable -> {
                            parallelPermitDeferred?.cancel()
                            failSession(session, error = VoiceDictationV2Error.DeviceUnavailable)
                            return@launch
                        }
                        is VoiceDictationAudioStartResult.Failed -> {
                            parallelPermitDeferred?.cancel()
                            failSession(session, error = VoiceDictationV2Error.AudioCaptureFailed(audioStart.reason))
                            return@launch
                        }
                    }

                    // Step 2: Obtain single-use v2 permit from Raft server (awaiting parallel fetch if
                    // RECORD_AUDIO was already granted, otherwise running concurrently with live mic capture).
                    val permitOutcome =
                        parallelPermitDeferred?.await()
                            ?: requestPermitSafely(
                                session = session,
                                draftBefore = normalizedDraftBefore,
                                draftAfter = normalizedDraftAfter,
                                contactHints = normalizedContactHints,
                            )
                    if (!isLive(session)) return@launch

                    val permit =
                        when (permitOutcome) {
                            is VoiceDictationV2PermitOutcome.Issued -> permitOutcome.permit
                            is VoiceDictationV2PermitOutcome.Refused -> {
                                // Could not reach dictation while the user talks: keep recording locally.
                                if (enterHttpFallbackAfterPermitFailure(session, permitOutcome.failure)) return@launch
                                failSession(session, error = VoiceDictationV2Error.PermitRefused(permitOutcome.failure))
                                return@launch
                            }
                        }

                    var rescheduleDrainTimeoutMs: Long? = null
                    var oldDrainTimeoutJob: Job? = null
                    val updatedPermitState =
                        synchronized(stateLock) {
                            if (session.aborted || !isLiveLocked(session)) {
                                false
                            } else {
                                val policy = permit.clientPolicy
                                session.sessionId = permit.sessionId
                                session.traceId = permit.traceId
                                session.streamUrlSource = permit.streamUrlSource
                                session.metrics.streamUrlSource = permit.streamUrlSource
                                session.resolvedPolicy = policy
                                session.opusWanted = policy.opusAllowed
                                session.preReadyMaxChunks = voiceDictationPreReadyMaxChunks(policy.preReadyBufferMs)
                                applyHttpFallbackGateLocked(session, permit)
                                if (session.stopping && stopDrainTimeoutMs == null) {
                                    val stopAt = session.metrics.stopRequestedAtMs ?: nowMillis()
                                    val elapsed = (nowMillis() - stopAt).coerceAtLeast(0L)
                                    oldDrainTimeoutJob = session.drainTimeoutJob
                                    session.drainTimeoutRescheduled = true
                                    rescheduleDrainTimeoutMs = (policy.stopDrainTimeoutMs - elapsed).coerceAtLeast(0L)
                                }
                                if (activeSession === session || (activeSession == null && backgroundSession === session)) {
                                    val quotaAvailable = permit.quota.remainingSeconds > 0
                                    val effectiveQuotaWarning =
                                        if (permit.quotaDegraded || !quotaAvailable) {
                                            VoiceDictationQuotaWarningLevel.None
                                        } else {
                                            policy.quotaWarning
                                        }
                                    stateFlow.value =
                                        stateFlow.value.copy(
                                            quota = permit.quota,
                                            quotaDegraded = permit.quotaDegraded,
                                            quotaWarning = effectiveQuotaWarning,
                                            maxDurationSeconds = permit.maxDurationSeconds,
                                            quotaExhausted = if (quotaAvailable) false else stateFlow.value.quotaExhausted,
                                            quotaExhaustedResetsAtIso =
                                                if (quotaAvailable) null else stateFlow.value.quotaExhaustedResetsAtIso,
                                            quotaExhaustedResetsAtEpochMs =
                                                if (quotaAvailable) null else stateFlow.value.quotaExhaustedResetsAtEpochMs,
                                        )
                                }
                                true
                            }
                        }
                    if (!updatedPermitState) return@launch

                    startDurationWarningCountdown(session, permit)

                    rescheduleDrainTimeoutMs?.let { remainingMs ->
                        oldDrainTimeoutJob?.cancel()
                        if (remainingMs <= 0L) {
                            onDrainTimeout(session)
                            return@launch
                        }
                        val updatedTimeoutJob =
                            scope.launch {
                                delay(remainingMs)
                                onDrainTimeout(session)
                            }
                        var staleTimeoutToCancel: Job? = null
                        synchronized(stateLock) {
                            if (session.aborted || backgroundSession !== session) {
                                updatedTimeoutJob.cancel()
                            } else {
                                staleTimeoutToCancel = session.drainTimeoutJob
                                session.drainTimeoutJob = updatedTimeoutJob
                            }
                        }
                        staleTimeoutToCancel?.cancel()
                    }

                    // Ask the stream host whether it takes Opus while the WebSocket dials (#wg-live:#39).
                    if (
                        permit.clientPolicy.opusAllowed &&
                        audioEncoderFactoryProvider() != null &&
                        !opusCapabilityCache.encoderFailed()
                    ) {
                        ensureCodecProbe(permit.url)
                    }

                    // Step 3-5: Connect WebSocket with pre-ready single fallback switchover (`slock#17593` / `#17604`).
                    val policy = permit.clientPolicy
                    val validFallbackUrl = permit.fallbackUrl?.takeIf(::isValidVoiceDictationWssUrl)
                    val hasFallbackUrl = validFallbackUrl != null
                    val connectTimeoutMs = (connectTimeoutMsOverride ?: policy.connectTimeoutMs).coerceAtLeast(1L)
                    val fallbackAfterMs =
                        (fallbackAfterMsOverride ?: policy.fallbackAfterMs)
                            .coerceAtMost(connectTimeoutMs)
                            .coerceAtLeast(1L)

                    var attemptUrl = permit.url
                    var isFallbackAttempt = false
                    while (true) {
                        val attemptId =
                            synchronized(stateLock) {
                                if (session.aborted || !isLiveLocked(session)) {
                                    -1
                                } else {
                                    session.activeAttemptId += 1
                                    if (isFallbackAttempt) {
                                        session.usedFallback = true
                                        session.metrics.usedFallback = true
                                    }
                                    session.activeAttemptId
                                }
                            }
                        if (attemptId < 0) return@launch

                        val dialTimeoutMs =
                            if (!isFallbackAttempt && hasFallbackUrl) {
                                fallbackAfterMs
                            } else {
                                connectTimeoutMs
                            }
                        val outcome =
                            runDialAndCollectAttempt(
                                session = session,
                                attemptId = attemptId,
                                attemptUrl = attemptUrl,
                                permit = permit,
                                sampleRateHz = sampleRateHz,
                                dialTimeoutMs = dialTimeoutMs,
                                canSwitchOnPreReadyFailure = hasFallbackUrl && !isFallbackAttempt,
                            )
                        when (outcome) {
                            DialAttemptOutcome.Completed -> return@launch
                            DialAttemptOutcome.RetryWithPcm -> continue
                            is DialAttemptOutcome.TerminalError -> {
                                failSession(
                                    session,
                                    error = outcome.error,
                                    closeReason = VOICE_DICTATION_CLOSE_REASON_ERROR,
                                )
                                return@launch
                            }
                            is DialAttemptOutcome.TransportFailure -> {
                                val (reachedReady, alreadySwitched) =
                                    synchronized(stateLock) {
                                        if (session.aborted || !isLiveLocked(session)) return@launch
                                        session.transportReady to session.usedFallback
                                    }
                                val decision =
                                    decideVoiceDictationFallbackSwitch(
                                        hasFallbackUrl = hasFallbackUrl,
                                        reachedReady = reachedReady,
                                        alreadySwitched = alreadySwitched,
                                    )
                                if (
                                    decision.action == VoiceDictationFallbackSwitchAction.SwitchToFallback &&
                                    validFallbackUrl != null
                                ) {
                                    attemptUrl = validFallbackUrl
                                    isFallbackAttempt = true
                                    continue
                                }
                                val fallbackReason =
                                    if (reachedReady) {
                                        VoiceDictationFallbackReason.MidStreamDrop
                                    } else {
                                        VoiceDictationFallbackReason.ConnectFailed
                                    }
                                val isNetworkFailure =
                                    outcome.error is VoiceDictationV2Error.ConnectionLost && outcome.error.isNetworkFailure
                                if (enterHttpFallback(session, fallbackReason, isNetworkFailure = isNetworkFailure)) return@launch
                                failSession(
                                    session,
                                    error = outcome.error,
                                    closeReason = VOICE_DICTATION_CLOSE_REASON_ERROR,
                                )
                                return@launch
                            }
                        }
                    }
                } finally {
                    parallelPermitDeferred?.cancel()
                    // Local recording after the WebSocket path was given up: the mic runs until release.
                    // (An abort cancels this job, so the wait ends at once and cleanup follows.)
                    if (synchronized(stateLock) { session.localRecording }) {
                        runCatching { session.localRecordingEnded.await() }
                    }
                    withContext(NonCancellable) {
                        session.cleanupResources()
                    }
                }
            }

        synchronized(stateLock) {
            if (session.aborted || activeSession !== session) {
                job.cancel()
            } else {
                session.runJob = job
            }
        }
    }

    /**
     * Non-blocking stop: immediately returns foreground [state] to [VoiceDictationV2Phase.Idle]
     * (`audioLevel = 0f`) while retaining any uncommitted [VoiceDictationV2State.provisionalRange]
     * underline during background drain — capturing the optional 300 ms button post-roll, stopping
     * the recorder, flushing pre-stop audio, sending `{"deck":"stop"}`, and awaiting final/refined
     * `text` + `done` up to [stopDrainTimeoutMs] (10.5 s).
     *
     * If stopped before microphone acquisition even resolved, aborts cleanly with no background work.
     */
    fun stop(stoppedBy: VoiceDictationStopReason = VoiceDictationStopReason.Button) {
        stopInternal(stoppedBy = stoppedBy)
    }

    private fun stopInternal(
        stoppedBy: VoiceDictationStopReason,
    ) {
        var sessionToDrain: Session? = null
        var abortImmediately = false
        var ignoredShortTap: Session? = null
        var ignoredShortTapSummary: VoiceDictationSessionSummary? = null
        var ignoredShortTapTiming = SessionTimingSnapshot()
        var ignoredShortTapHelperJobs: List<Job> = emptyList()
        var ignoredShortTapRunJob: Job? = null
        var ignoredShortTapHasConnection = false
        var durationWarningJobToCancel: Job? = null
        var effectivePostRollMs = 0L
        var effectiveDrainTimeoutMs = VOICE_DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS
        var modeToSettle: Pair<CompletableDeferred<VoiceDictationSessionMode>, VoiceDictationSessionMode>? = null
        var previousBg: Session? = null
        var previousBgSummary: VoiceDictationSessionSummary? = null
        var previousBgTiming = SessionTimingSnapshot()
        var previousBgHelperJobs: List<Job> = emptyList()
        var previousBgRunJob: Job? = null
        var previousBgHasConnection = false
        // A released utterance in its post-roll gets its own upload instead of being superseded below.
        handOffReleasedFallbackSession()
        val stopAt = nowMillis()

        synchronized(stateLock) {
            val session = activeSession ?: return
            if (session.aborted || session.stopping) return
            val recordingAnchorMs = session.metrics.micReadyAtMs ?: session.startedAtMs
            val elapsedRecordingMs = (stopAt - recordingAnchorMs).coerceAtLeast(0L)
            val hasTranscript =
                session.span.hasAppliedText ||
                    session.transcriptCapture.v2LastRawText.isNotBlank() ||
                    !session.transcriptCapture.v2LastRefinedText.isNullOrBlank()
            val isIgnoredShortTap =
                stoppedBy == VoiceDictationStopReason.Button &&
                    minRecordingMs > 0L &&
                    !hasTranscript &&
                    elapsedRecordingMs < minRecordingMs
            if (!session.recorderNeedsStop) {
                abortImmediately = true
            } else if (isIgnoredShortTap) {
                // Accidental < 0.5 s tap with no transcript (`slock#17797`): silently discard only
                // this active session without error, post-roll, HTTP fallback upload, or outcome
                // capture, while preserving any earlier background drain or fallback uploads.
                session.recordCloseReasonLocked(VOICE_DICTATION_CLOSE_REASON_USER_CANCEL)
                session.aborted = true
                session.releaseRetentionLocked()
                session.metrics.freezeStop(stoppedBy = stoppedBy, stopAtMs = stopAt)
                ignoredShortTapSummary =
                    session.metrics.buildSummary(
                        stoppedBy = stoppedBy,
                        finishingMs = 0L,
                        errorCode = null,
                        nowMs = stopAt,
                    )
                ignoredShortTapTiming = session.timingSnapshotLocked()
                modeToSettle = session.startModeDeferred to session.metrics.mode
                activeSession = null
                pendingReRecordSignal = false
                ignoredShortTap = session
                ignoredShortTapHelperJobs = collectHelperJobsLocked(session)
                ignoredShortTapRunJob = session.runJob
                ignoredShortTapHasConnection = session.connection != null
                stateFlow.value =
                    stateFlow.value.copy(
                        phase = VoiceDictationV2Phase.Idle,
                        audioLevel = 0f,
                        error = null,
                        durationWarning = null,
                        provisionalRange = if (backgroundSession != null) stateFlow.value.provisionalRange else null,
                    )
            } else {
                // Defensive: abort any lingering background session before attaching this one.
                val existingBg = backgroundSession
                if (existingBg != null && existingBg !== session) {
                    markFallbackAbortedLocked(existingBg, VOICE_DICTATION_CLOSE_REASON_SUPERSEDED)
                    existingBg.recordCloseReasonLocked(VOICE_DICTATION_CLOSE_REASON_SUPERSEDED)
                    existingBg.aborted = true
                    existingBg.releaseRetentionLocked()
                    val bgReason = existingBg.metrics.stoppedBy ?: VoiceDictationStopReason.Button
                    val bgFinishingMs = existingBg.metrics.stopRequestedAtMs?.let { (stopAt - it).coerceAtLeast(0L) }
                    previousBgSummary =
                        existingBg.metrics.buildSummary(
                            stoppedBy = bgReason,
                            finishingMs = bgFinishingMs,
                            errorCode = null,
                            nowMs = stopAt,
                        )
                    previousBgTiming = existingBg.timingSnapshotLocked()
                    previousBg = existingBg
                    previousBgRunJob = existingBg.runJob
                    previousBgHasConnection = existingBg.connection != null
                    previousBgHelperJobs = collectHelperJobsLocked(existingBg)
                }

                effectivePostRollMs =
                    if (stoppedBy == VoiceDictationStopReason.Button) {
                        (stopPostRollMs ?: session.resolvedPolicy.stopPostRollMs).coerceAtLeast(0L)
                    } else {
                        0L
                    }
                effectiveDrainTimeoutMs =
                    (stopDrainTimeoutMs ?: session.resolvedPolicy.stopDrainTimeoutMs).coerceAtLeast(0L)

                session.stopping = true
                durationWarningJobToCancel = session.durationWarningJob
                session.durationWarningJob = null
                session.metrics.freezeStop(stoppedBy = stoppedBy, stopAtMs = stopAt)
                session.span.markStopping()
                // Never hang waiting for press-vs-hold settlement if stopped while pending.
                modeToSettle = session.startModeDeferred to session.metrics.mode
                activeSession = null
                backgroundSession = session
                sessionToDrain = session
                stateFlow.value =
                    stateFlow.value.copy(
                        phase = VoiceDictationV2Phase.Idle,
                        audioLevel = 0f,
                        error = null,
                        durationWarning = null,
                        hasBackgroundDrain = true,
                        keptRecordings = stateFlow.value.keptRecordings + 1,
                        provisionalRange = if (session.span.ignoreSubsequentText) null else session.span.lastProvisionalRange,
                    )
            }
        }

        durationWarningJobToCancel?.cancel()
        modeToSettle?.let { (deferred, mode) -> deferred.complete(mode) }

        ignoredShortTap?.let { discarded ->
            emitSessionTelemetrySafely(discarded.owner.serverId, ignoredShortTapSummary, ignoredShortTapTiming)
            discarded.liveAudioChannel.close()
            ignoredShortTapHelperJobs.forEach { it.cancel() }
            if (!ignoredShortTapHasConnection) {
                ignoredShortTapRunJob?.cancel()
            }
            scheduleCleanup(
                session = discarded,
                runJob = ignoredShortTapRunJob,
                cancelRunJobAfterClose = ignoredShortTapHasConnection,
                trackRecorderCleanup = !discarded.recorderReleased.isCompleted,
            )
            return
        }

        previousBg?.let { stale ->
            emitSessionTelemetrySafely(stale.owner.serverId, previousBgSummary, previousBgTiming)
            stale.liveAudioChannel.close()
            previousBgHelperJobs.forEach { it.cancel() }
            if (!previousBgHasConnection) {
                previousBgRunJob?.cancel()
            }
            scheduleCleanup(
                session = stale,
                runJob = previousBgRunJob,
                cancelRunJobAfterClose = previousBgHasConnection,
                trackRecorderCleanup = false,
            )
        }

        if (abortImmediately) {
            // Only this dictation ends; an earlier utterance's pending upload keeps going.
            cancelInternal(discardProvisional = false, stoppedBy = stoppedBy, clearFallbacks = false)
            return
        }

        val session = sessionToDrain ?: return

        val timeoutJob =
            scope.launch {
                delay(effectiveDrainTimeoutMs)
                onDrainTimeout(session)
            }
        val stopJob =
            scope.launch {
                val postRoll = effectivePostRollMs
                if (postRoll > 0L) {
                    delay(postRoll)
                }
                if (!isLive(session)) return@launch
                session.stopRecorderOnce()
                if (synchronized(stateLock) { session.fallbackReason != null }) {
                    // Recorded locally after the WebSocket path was given up: upload the whole segment.
                    handOffSessionToFallback(session)
                    return@launch
                }
                val shouldSendStopNow =
                    synchronized(stateLock) {
                        if (session.aborted || backgroundSession !== session) {
                            false
                        } else {
                            session.micFlushed = true
                            if (session.transportReady) {
                                session.liveAudioChannel.close()
                                if (!session.stopDispatchStarted) {
                                    session.stopDispatchStarted = true
                                    true
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        }
                    }
                if (shouldSendStopNow) {
                    sendStopAfterSenderDrains(session)
                }
            }

        synchronized(stateLock) {
            if (session.aborted || backgroundSession !== session) {
                timeoutJob.cancel()
                stopJob.cancel()
            } else {
                if (session.drainTimeoutRescheduled || session.fallbackReason != null) {
                    timeoutJob.cancel()
                } else {
                    session.drainTimeoutJob = timeoutJob
                }
                session.stopJob = stopJob
            }
        }
    }

    /**
     * WYSIWYG instant-submit pre-check ("所见即所发"): whether dictation is actively listening,
     * connecting, or refining in the background, immediately stops the microphone (0 ms post-roll),
     * closes the dictation WebSocket cleanly with [VOICE_DICTATION_CLOSE_REASON_SUBMIT], clears any
     * provisional underline, drops subsequent server frames via [finishForSubmit], and returns
     * `true` immediately without suspending or setting [VoiceDictationV2State.awaitingSubmitFinal].
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun awaitPendingFinalBeforeSend(timeoutMs: Long = submitFinalWaitMs): Boolean {
        finishForSubmit()
        return true
    }

    /**
     * Ends any active or background dictation session right before sending a composer message so
     * late post-stop frames never write into the freshly cleared composer, while preserving
     * already-landed text and quota state.
     *
     * When an active or background-draining session is still open at submit time, captures its
     * pending outcome with `sentBeforeRefineDone = true` so a subsequent [reportComposerSubmitted]
     * records accurate edit metrics.
     */
    fun finishForSubmit() {
        clearFallbackEntries(VoiceDictationFallbackResult.DiscardedUserEdited)
        val sessionToCapture =
            synchronized(stateLock) {
                activeSession?.takeIf { !it.aborted } ?: backgroundSession?.takeIf { !it.aborted }
            }
        if (sessionToCapture != null) {
            captureSessionOutcome(sessionToCapture, sentBeforeRefineDone = true)
        }
        abortAllSessionsLocked(
            resetState = true,
            clearQuotaAndOwner = false,
            closeReason = VOICE_DICTATION_CLOSE_REASON_SUBMIT,
            activeStopReason = VoiceDictationStopReason.Submit,
        )
    }

    /**
     * Records that the user submitted [sentText] in the composer, emitting numeric-only implicit
     * edit metrics (when `RAFT_PRIVACY_MODE` is off) and evaluating [feedbackThrottle] to expose
     * [VoiceDictationV2State.recentFeedbackTarget] only when permitted.
     */
    fun reportComposerSubmitted(sentText: String): VoiceDictationFeedbackTarget? {
        val candidate = outcomeTracker.reportSubmitted(sentText) ?: return null
        return evaluateFeedbackPromptCandidate(candidate)
    }

    /**
     * Flushes any pending post-dictation outcome as abandoned (`reRecorded = false`) when the
     * composer is cleared and evaluates [feedbackThrottle] for showing the post-dictation prompt.
     */
    fun onComposerCleared() {
        val candidate = outcomeTracker.flushAbandoned(reRecorded = false) ?: return
        evaluateFeedbackPromptCandidate(candidate)
    }

    /** Clears the in-memory [VoiceDictationV2State.recentFeedbackTarget] without altering cooldown state. */
    fun clearRecentFeedbackTarget() {
        synchronized(stateLock) {
            if (stateFlow.value.recentFeedbackTarget != null) {
                stateFlow.value = stateFlow.value.copy(recentFeedbackTarget = null)
            }
        }
    }

    /** Manual ✕ dismissal: records a 15-minute hard cooldown and clears [VoiceDictationV2State.recentFeedbackTarget]. */
    fun dismissFeedbackTarget() {
        feedbackThrottle.recordManualDismiss(nowMillis())
        clearRecentFeedbackTarget()
    }

    /** Untouched 10 s auto-dismiss: enters the soft cooldown window (3 dictations or 5 minutes) and clears target. */
    fun autoDismissFeedbackTarget() {
        feedbackThrottle.recordAutoDismiss(nowMillis())
        clearRecentFeedbackTarget()
    }

    /** Records a successful 👍/👎 feedback submission (starts 15-minute hard cooldown while Thanks stays briefly visible). */
    fun recordFeedbackSubmitted() {
        feedbackThrottle.recordSubmitted(nowMillis())
    }

    private fun evaluateFeedbackPromptCandidate(
        candidate: VoiceDictationFeedbackPromptCandidate,
    ): VoiceDictationFeedbackTarget? {
        val effectiveReRecorded =
            synchronized(stateLock) {
                val inherited = pendingReRecordSignal
                pendingReRecordSignal = false
                candidate.reRecorded || inherited
            }
        val shouldShow =
            feedbackThrottle.shouldShowForOutcome(
                editRatio = candidate.editRatio,
                abandoned = candidate.abandoned,
                reRecorded = effectiveReRecorded,
                nowMs = nowMillis(),
            )
        val exposed = if (shouldShow) candidate.target else null
        synchronized(stateLock) {
            if (stateFlow.value.recentFeedbackTarget != exposed) {
                stateFlow.value = stateFlow.value.copy(recentFeedbackTarget = exposed)
            }
        }
        return exposed
    }

    /**
     * Immediately aborts any active and/or background dictation session and cleans up recorder & WS.
     * When [discardProvisional] is `true` (e.g. pressing Escape during dictation), reverts any
     * uncommitted live partial tail (or restores the initial base draft if nothing was confirmed
     * yet) while preserving already-confirmed utterances.
     *
     * [clearFallbacks] also drops earlier utterances' pending HTTP fallback uploads and "Retry
     * transcription" entries (dispose, leaving the page). Esc on the live dictation passes `false`:
     * it ends only that dictation, and an earlier utterance's upload keeps going.
     */
    fun cancel(
        discardProvisional: Boolean = false,
        stoppedBy: VoiceDictationStopReason =
            if (discardProvisional) VoiceDictationStopReason.Esc else VoiceDictationStopReason.Reset,
        clearFallbacks: Boolean = true,
    ) {
        cancelInternal(discardProvisional = discardProvisional, stoppedBy = stoppedBy, clearFallbacks = clearFallbacks)
    }

    private fun cancelInternal(
        discardProvisional: Boolean,
        stoppedBy: VoiceDictationStopReason,
        clearFallbacks: Boolean,
    ) {
        if (clearFallbacks) clearFallbackEntries(VoiceDictationFallbackResult.Failed)
        outcomeTracker.clear()
        synchronized(stateLock) {
            pendingReRecordSignal = false
        }
        var discardCallback: Pair<(VoiceDictationComposerUpdate) -> Unit, VoiceDictationComposerUpdate>? = null
        abortAllSessionsLocked(
            resetState = true,
            clearQuotaAndOwner = false,
            closeReason = VOICE_DICTATION_CLOSE_REASON_USER_CANCEL,
            activeStopReason = stoppedBy,
            onBeforeAbortActiveLocked =
                if (discardProvisional) {
                    { active ->
                        val update = active.span.discardProvisional()
                        if (update != null) {
                            discardCallback = active.onComposerUpdate to update
                            // Keeps a pending fallback's span anchored past this write.
                            notifyOtherDictationSpansLocked(writer = active.span, composerText = update.composerText)
                        }
                        update
                    }
                } else {
                    null
                },
        )
        discardCallback?.let { (callback, update) -> callback(update) }
    }

    /**
     * Notifies both active and background sessions that the user edited the composer text. Latches
     * `ignoreSubsequentText = true` so subsequent `text` snapshots (including post-stop refines)
     * never overwrite user edits, and clears any live [VoiceDictationV2State.provisionalRange].
     */
    fun onUserEditedComposer(currentComposerText: String? = null) {
        var hasLiveSession = false
        synchronized(stateLock) {
            val active = activeSession?.takeIf { !it.aborted }
            if (active != null) {
                hasLiveSession = true
                val wasIgnored = active.span.ignoreSubsequentText
                active.span.onUserEditedComposer(currentComposerText)
                if (active.span.ignoreSubsequentText && (!wasIgnored || stateFlow.value.provisionalRange != null)) {
                    stateFlow.value = stateFlow.value.copy(provisionalRange = null)
                }
            }
            val bg = backgroundSession?.takeIf { !it.aborted }
            if (bg != null) {
                hasLiveSession = true
                bg.span.onUserEditedComposer(currentComposerText)
                if (bg.span.ignoreSubsequentText && activeSession == null && stateFlow.value.provisionalRange != null) {
                    stateFlow.value = stateFlow.value.copy(provisionalRange = null)
                }
            }
        }
        // A real edit makes a later fallback answer unusable: drop that upload or retry entry and its audio.
        val edited =
            synchronized(stateLock) {
                fallbackEntries.filter { entry ->
                    entry.ctx.span.onUserEditedComposer(currentComposerText)
                    entry.ctx.span.ignoreSubsequentText
                }
            }
        edited.forEach { resolveFallbackEntry(it, VoiceDictationFallbackResult.DiscardedUserEdited, cancelAttempt = true) }
        if (!hasLiveSession && currentComposerText != null) {
            val candidate = outcomeTracker.onComposerTextChanged(currentComposerText)
            if (candidate != null) {
                evaluateFeedbackPromptCandidate(candidate)
            }
        }
    }

    /**
     * Aborts any active or background dictation session when the user switches server, channel, or
     * thread, clearing per-owner quota and exhausted state.
     */
    fun onOwnerChanged(
        serverId: String?,
        channelId: String? = null,
        threadId: String? = null,
    ) {
        val nextOwner =
            serverId?.trim()?.takeIf { it.isNotEmpty() }?.let { cleanServer ->
                VoiceDictationV2Owner(
                    serverId = cleanServer,
                    channelId = channelId?.trim()?.takeIf { it.isNotEmpty() },
                    threadId = threadId?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        var ownerChanged = false
        val shouldAbort =
            synchronized(stateLock) {
                val active = activeSession
                val bg = backgroundSession
                val anySessionMismatch =
                    (active != null && active.owner != nextOwner) ||
                        (bg != null && bg.owner != nextOwner)
                if (anySessionMismatch) {
                    ownerChanged = true
                    true
                } else if (active == null && bg == null) {
                    val current = stateFlow.value
                    if (current.owner != nextOwner) {
                        ownerChanged = true
                        if (
                            current.error != null ||
                            current.durationWarning != null ||
                            current.lastUpdate != null ||
                            current.provisionalRange != null ||
                            current.quota != null ||
                            current.quotaWarning != VoiceDictationQuotaWarningLevel.None ||
                            current.quotaExhausted ||
                            current.quotaExhaustedResetsAtIso != null ||
                            current.recentFeedbackTarget != null
                        ) {
                            stateFlow.value = VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle, owner = nextOwner)
                        }
                    }
                    false
                } else {
                    false
                }
            }
        // Channel switch: pending fallbacks of the conversation left behind are released.
        clearFallbackEntries(VoiceDictationFallbackResult.Failed) { it.ctx.owner != nextOwner }
        if (ownerChanged) {
            outcomeTracker.clear()
            synchronized(stateLock) {
                pendingReRecordSignal = false
            }
        }
        if (shouldAbort) {
            abortAllSessionsLocked(
                resetState = true,
                clearQuotaAndOwner = true,
                nextOwner = nextOwner,
                closeReason = VOICE_DICTATION_CLOSE_REASON_OWNER_CHANGED,
                activeStopReason = VoiceDictationStopReason.Reset,
            )
        }
    }

    /**
     * Clears the currently displayed error banner while preserving other state — notably keeping
     * persistent `quotaExhausted*` intact until `resetsAt` passes or the owner changes.
     */
    fun clearError() {
        val now = nowMillis()
        synchronized(stateLock) {
            val current = stateFlow.value
            val clearExpiredExhausted = current.quotaExhausted && !current.isQuotaExhaustedAt(now)
            if (current.error != null || clearExpiredExhausted) {
                stateFlow.value =
                    current.copy(
                        error = null,
                        quotaExhausted = if (clearExpiredExhausted) false else current.quotaExhausted,
                        quotaExhaustedResetsAtIso = if (clearExpiredExhausted) null else current.quotaExhaustedResetsAtIso,
                        quotaExhaustedResetsAtEpochMs = if (clearExpiredExhausted) null else current.quotaExhaustedResetsAtEpochMs,
                    )
            }
        }
    }


    // ---- Weak-network whole-utterance HTTP fallback (`#wg-live:#42`) ----

    /**
     * What an upload needs once the session that recorded it is gone. Owns the retained audio, its
     * retention queue and encoder job from the moment the session hands it over.
     */
    private class FallbackContext(
        val owner: VoiceDictationV2Owner,
        val language: String?,
        val span: VoiceDictationComposerSpan,
        val onComposerUpdate: (VoiceDictationComposerUpdate) -> Unit,
        val retained: VoiceDictationRetainedAudio,
        val retentionQueue: VoiceDictationRetentionPcmQueue?,
        val retentionEncoderJob: Job?,
        val originalReason: VoiceDictationFallbackReason,
        val initialFailureWasNetwork: Boolean,
        val wsSessionId: String?,
        val releasedAtMs: Long,
    ) {
        fun release() {
            retained.release()
            retentionQueue?.cancel()
            retentionEncoderJob?.cancel()
        }
    }

    private sealed interface FallbackAttemptOutcome {
        val uploadedBytes: Long

        data class Transcript(val transcript: VoiceDictationHttpTranscript, override val uploadedBytes: Long) : FallbackAttemptOutcome

        /** A later "Retry transcription" may work (network, timeout, 5xx, busy, rejected permit). */
        data class Retryable(
            override val uploadedBytes: Long,
            val serverTimeout: Boolean = false,
            val networkFailure: Boolean = false,
        ) : FallbackAttemptOutcome

        /** This audio cannot be transcribed by a retry; [error] is surfaced when not `null`. */
        data class Final(val error: VoiceDictationV2Error?, override val uploadedBytes: Long) : FallbackAttemptOutcome

        data object Expired : FallbackAttemptOutcome {
            override val uploadedBytes: Long = 0L
        }
    }

    /**
     * One released utterance on its way to `POST /v1/dictate`, independent of later dictations: its
     * automatic upload, then (when that failed) its "Retry transcription" entry until it expires.
     * Mutable fields are protected by [stateLock].
     */
    private class FallbackEntry(
        val ctx: FallbackContext,
        /** The session's summary, held back until the automatic attempt settles. */
        val baseSummary: VoiceDictationSessionSummary?,
        val baseTiming: SessionTimingSnapshot,
    ) {
        var job: Job? = null
        var expiryJob: Job? = null
        var uploading: Boolean = true
        var retryOffered: Boolean = false
        var serverTimedOut: Boolean = false
        var lastFailureWasNetwork: Boolean = false
        var autoReported: Boolean = false
        var lastAttempt: VoiceDictationFallbackAttempt = VoiceDictationFallbackAttempt.Auto
        var lastReason: VoiceDictationFallbackReason = ctx.originalReason
    }

    // Protected by [stateLock]; oldest first.
    private val fallbackEntries = ArrayList<FallbackEntry>()

    private fun setUpRetentionLocked(session: Session, sampleRateHz: Int) {
        if (httpUploader == null) return
        // Flag off (or not known recently): no copy of the audio at all, exactly as before the fallback.
        val now = nowMillis()
        if (!httpFallbackGateCache.lastKnown(session.owner.serverId, now)) return
        val factory = audioEncoderFactoryProvider()
        val useOpus =
            factory != null &&
                !opusCapabilityCache.encoderFailed() &&
                httpFallbackGateCache.lastKnownOpusAllowed(session.owner.serverId, now)
        val retained =
            VoiceDictationRetainedAudio(
                format = if (useOpus) VoiceDictationRetainedAudioFormat.Opus else VoiceDictationRetainedAudioFormat.Pcm16,
                inputSampleRateHz = sampleRateHz,
                ttlMs = fallbackRetentionTtlMs,
            )
        session.retained = retained
        if (useOpus && factory != null) {
            val queue = VoiceDictationRetentionPcmQueue()
            session.retentionQueue = queue
            session.retentionEncoderJob = scope.launch { runRetentionEncoder(retained, factory, sampleRateHz, queue) }
        }
    }

    /** Encodes the retained segment to Opus as it is recorded, so a 10-minute utterance stays ~2 MB. */
    private suspend fun runRetentionEncoder(
        retained: VoiceDictationRetainedAudio,
        factory: VoiceDictationAudioEncoderFactory,
        inputSampleRateHz: Int,
        queue: VoiceDictationRetentionPcmQueue,
    ) {
        val dispatcher = encoderDispatcher
        val encoder =
            runCatching {
                if (dispatcher == null) {
                    factory.createOpusEncoder(inputSampleRateHz)
                } else {
                    withContext(dispatcher + NonCancellable) { factory.createOpusEncoder(inputSampleRateHz) }
                }
            }.getOrNull()
        if (
            encoder == null ||
            encoder.codec != VoiceDictationAudioCodec.Opus ||
            encoder.wireSampleRateHz !in VOICE_DICTATION_OPUS_SAMPLE_RATES_HZ
        ) {
            encoder?.let { runCatching { it.release() } }
            retained.markFailed()
            queue.cancel()
            return
        }
        try {
            suspend fun encodeOff(block: (VoiceDictationAudioEncoder) -> List<ByteArray>): List<ByteArray>? =
                try {
                    if (dispatcher == null) block(encoder) else withContext(dispatcher) { block(encoder) }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    null
                }
            for (chunk in queue.chunks) {
                val packets =
                    try {
                        encodeOff { it.encode(chunk) }
                    } finally {
                        chunk.fill(0)
                    }
                if (packets == null || !retained.appendOpusPackets(packets)) {
                    retained.markFailed()
                    queue.cancel()
                    return
                }
            }
            val tail = encodeOff { it.flush() }
            if (tail == null || !retained.appendOpusPackets(tail)) retained.markFailed()
        } finally {
            queue.cancel()
            runCatching { encoder.release() }
        }
    }

    /**
     * Keeps one mic chunk in the session's retained segment. Returns `true` when local recording just
     * reached its cap and the mic should stop. While the WebSocket still streams, a segment that no
     * longer fits is given up at once (it could not be uploaded whole).
     */
    private fun retainAudioChunkLocked(session: Session, chunk: ByteArray): Boolean {
        val retained = session.retained ?: return false
        if (retained.appendPcm(chunk)) {
            session.retentionQueue?.let { queue ->
                // The encoder fell too far behind: stop retaining rather than queue without bound.
                if (!queue.offer(chunk.copyOf())) {
                    retained.markFailed()
                    queue.cancel()
                    // Counts only, never audio.
                    runCatching {
                        onDiagnosticLog(
                            VOICE_DICTATION_DIAGNOSTIC_LOG_TAG,
                            "voice_dictation_fallback_retention_overflow queued_chunks=$VOICE_DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS " +
                                "buffered_ms=${retained.bufferedMs}",
                        )
                    }
                }
            }
            val maxMs = session.maxDurationMs
            if (session.localRecording && !session.capStopRequested && maxMs != null && retained.bufferedMs >= maxMs) {
                session.capStopRequested = true
                return true
            }
            return false
        }
        if (session.localRecording) {
            if (!session.capStopRequested) {
                session.capStopRequested = true
                return true
            }
            return false
        }
        if (session.fallbackReason == null) session.releaseRetentionLocked()
        return false
    }

    /** Records this session's `clientPolicy.httpFallback` and drops the segment when it cannot be used. */
    private fun applyHttpFallbackGateLocked(session: Session, permit: VoiceDictationV2Permit) {
        val policy = permit.clientPolicy
        session.httpFallbackGate = policy.httpFallback
        session.maxDurationMs = permit.maxDurationSeconds.toLong() * 1_000L
        httpFallbackGateCache.record(session.owner.serverId, policy.httpFallback, policy.opusAllowed, nowMillis())
        val retained = session.retained
        if (
            !policy.httpFallback ||
            (retained?.format == VoiceDictationRetainedAudioFormat.Opus && !policy.opusAllowed)
        ) {
            session.releaseRetentionLocked()
        }
    }

    private fun httpFallbackAllowedLocked(session: Session): Boolean {
        if (httpUploader == null) return false
        val gate = session.httpFallbackGate ?: httpFallbackGateCache.lastKnown(session.owner.serverId, nowMillis())
        if (!gate) return false
        val retained = session.retained ?: return false
        return !retained.released && !retained.failed && (activeSession === session || retained.uploadable)
    }

    /**
     * Permit failures that mean "could not reach dictation" (not a refusal): the user keeps talking
     * and the segment is uploaded on release when a recently fetched `httpFallback` was `true`.
     */
    private fun enterHttpFallbackAfterPermitFailure(
        session: Session,
        failure: VoiceDictationV2PermitFailure,
    ): Boolean {
        val connectFailure =
            failure is VoiceDictationV2PermitFailure.Unavailable ||
                failure is VoiceDictationV2PermitFailure.Failed
        if (!connectFailure) {
            synchronized(stateLock) { session.releaseRetentionLocked() }
            return false
        }
        synchronized(stateLock) {
            // Only a value seen in this process within the last 24 hours counts; older or unknown means off.
            session.httpFallbackGate = httpFallbackGateCache.lastKnown(session.owner.serverId, nowMillis())
        }
        return enterHttpFallback(
            session = session,
            reason = VoiceDictationFallbackReason.ConnectFailed,
            isNetworkFailure = failure.isNetworkFailure(),
        )
    }

    /**
     * Gives up the WebSocket path for the whole-utterance upload. While the user still records, the mic
     * keeps running locally and the upload starts on release; after release it starts now. Returns
     * `false` (caller keeps the old failure path) when the fallback is off or the segment is unusable.
     */
    private fun enterHttpFallback(
        session: Session,
        reason: VoiceDictationFallbackReason,
        isNetworkFailure: Boolean = true,
    ): Boolean {
        var connectionToClose: VoiceDictationV2StreamConnection? = null
        var jobsToCancel: List<Job> = emptyList()
        var uploadNow = false
        synchronized(stateLock) {
            if (session.aborted || !isLiveLocked(session)) return false
            if (session.fallbackReason != null) return true
            if (!httpFallbackAllowedLocked(session)) return false
            session.fallbackReason = reason
            session.initialFailureWasNetwork = isNetworkFailure
            session.metrics.transport = VoiceDictationTransport.HttpFallback
            session.metrics.fallbackReason = reason
            // Retire the WebSocket attempt: its collector, sender and timers stand down.
            session.activeAttemptId += 1
            session.preReadyQueue.clear()
            session.recordCloseReasonLocked(VOICE_DICTATION_CLOSE_REASON_FALLBACK)
            val connection = session.connection
            if (connection != null && !session.connectionClosed) {
                session.connectionClosed = true
                connectionToClose = connection
            }
            val isBackground = backgroundSession === session
            jobsToCancel =
                listOfNotNull(
                    session.senderJob,
                    session.handshakeTimeoutJob,
                    session.drainTimeoutJob,
                    if (isBackground) session.stopJob else null,
                )
            session.senderJob = null
            session.handshakeTimeoutJob = null
            session.drainTimeoutJob = null
            if (isBackground) {
                session.stopJob = null
                uploadNow = true
            } else {
                session.localRecording = true
            }
        }
        jobsToCancel.forEach { it.cancel() }
        connectionToClose?.let { connection ->
            scope.launch {
                runCatching {
                    connection.close(code = RaftWebSocketSession.NORMAL_CLOSURE, reason = VOICE_DICTATION_CLOSE_REASON_FALLBACK)
                }
            }
        }
        runCatching {
            onDiagnosticLog(VOICE_DICTATION_DIAGNOSTIC_LOG_TAG, "voice_dictation_http_fallback reason=${reason.wire}")
        }
        if (uploadNow) handOffSessionToFallback(session)
        return true
    }

    /** Drain timeout after `stop`: upload the whole segment instead when the fallback is on. */
    private fun onDrainTimeout(session: Session) {
        val reason =
            synchronized(stateLock) {
                if (session.transportReady) VoiceDictationFallbackReason.StopTimeout else VoiceDictationFallbackReason.ConnectFailed
            }
        if (enterHttpFallback(session, reason)) return
        completeSession(session, closeReason = VOICE_DICTATION_CLOSE_REASON_DRAIN_TIMEOUT)
    }

    /**
     * Before a new dictation stops: a released utterance still in its post-roll is handed to its own
     * upload now, so the stop never supersedes it. (A new start drops it instead, see [start].)
     */
    private fun handOffReleasedFallbackSession() {
        val pending =
            synchronized(stateLock) {
                backgroundSession?.takeIf { it.fallbackReason != null && !it.aborted && it !== activeSession }
            } ?: return
        handOffSessionToFallback(pending)
    }

    /**
     * Ends a released session in the HTTP fallback and moves its retained audio into a [FallbackEntry]
     * whose upload runs on its own: a later dictation's stop or failure never cancels it (its start
     * does: tapping the voice button ends composing, see [start]). The
     * session's telemetry is held back until the automatic attempt settles.
     */
    private fun handOffSessionToFallback(session: Session) {
        val ctx =
            synchronized(stateLock) {
                if (session.aborted || !isLiveLocked(session) || session.fallbackHandedOff) return
                val reason = session.fallbackReason ?: return
                session.fallbackHandedOff = true
                session.micFlushed = true
                session.localRecording = false
                session.stopJob = null
                val retained = session.retained
                if (retained == null || retained.released || retained.failed) {
                    null
                } else {
                    val releasedAt = session.metrics.stopRequestedAtMs ?: nowMillis()
                    retained.markEnded(releasedAt)
                    // End of input; the encoder drains what is queued.
                    session.retentionQueue?.close()
                    session.metrics.bufferedMs = retained.bufferedMs
                    session.metrics.fallbackAttempt = VoiceDictationFallbackAttempt.Auto
                    session.deferTelemetry = true
                    FallbackContext(
                        owner = session.owner,
                        language = session.language,
                        span = session.span,
                        onComposerUpdate = session.onComposerUpdate,
                        retained = retained,
                        retentionQueue = session.retentionQueue,
                        retentionEncoderJob = session.retentionEncoderJob,
                        originalReason = reason,
                        initialFailureWasNetwork = session.initialFailureWasNetwork,
                        wsSessionId = session.sessionId,
                        releasedAtMs = releasedAt,
                    ).also {
                        session.retained = null
                        session.retentionQueue = null
                        session.retentionEncoderJob = null
                    }
                }
            }
        session.localRecordingEnded.complete(Unit)
        if (ctx == null) {
            val initialFailureWasNetwork =
                synchronized(stateLock) {
                    session.metrics.fallbackResult = VoiceDictationFallbackResult.Failed
                    session.initialFailureWasNetwork
                }
            completeSession(session, closeReason = VOICE_DICTATION_CLOSE_REASON_FALLBACK)
            synchronized(stateLock) {
                if (activeSession == null) {
                    stateFlow.value =
                        applyErrorToStateLocked(
                            base = stateFlow.value,
                            error =
                                VoiceDictationV2Error.ConnectionLost(
                                    reason = "fallback_unavailable",
                                    isNetworkFailure = initialFailureWasNetwork,
                                ),
                            surfaceErrorBanner = true,
                        )
                }
            }
            return
        }
        completeSession(session, closeReason = VOICE_DICTATION_CLOSE_REASON_FALLBACK)
        val (summary, timing) = synchronized(stateLock) { session.emittedSummary to session.deferredTiming }
        startFallbackEntry(FallbackEntry(ctx = ctx, baseSummary = summary, baseTiming = timing))
    }

    private fun startFallbackEntry(entry: FallbackEntry) {
        val evicted =
            synchronized(stateLock) {
                val overflow = (fallbackEntries.size + 1 - VOICE_DICTATION_MAX_PENDING_FALLBACKS).coerceAtLeast(0)
                fallbackEntries.take(overflow)
            }
        evicted.forEach { resolveFallbackEntry(it, VoiceDictationFallbackResult.Failed, cancelAttempt = true) }
        val expiresAt = entry.ctx.retained.expiresAtMs ?: (nowMillis() + fallbackRetentionTtlMs)
        synchronized(stateLock) {
            fallbackEntries += entry
            publishFallbackUiLocked()
        }
        val expiry =
            scope.launch {
                delay((expiresAt - nowMillis()).coerceAtLeast(0L))
                resolveFallbackEntry(entry, VoiceDictationFallbackResult.Expired, cancelAttempt = true)
            }
        val job =
            scope.launch {
                entry.ctx.retentionEncoderJob?.join()
                settleFallbackAttempt(entry, performHttpFallbackAttempt(entry.ctx, entry.ctx.originalReason))
            }
        synchronized(stateLock) {
            if (entry in fallbackEntries) {
                entry.expiryJob = expiry
                entry.job = job
                null
            } else {
                Unit
            }
        }?.let {
            expiry.cancel()
            job.cancel()
        }
    }

    /** The UI fields for pending fallbacks: uploading while any upload runs, retry while one is offered. */
    private fun publishFallbackUiLocked() {
        val uploading = fallbackEntries.any { it.uploading }
        val retryEntry =
            fallbackEntries
                .filter { it.retryOffered && it.ctx.retained.expiresAtMs != null }
                .minByOrNull { it.ctx.retained.expiresAtMs ?: Long.MAX_VALUE }
        val current = stateFlow.value
        val retry =
            retryEntry?.ctx?.retained?.expiresAtMs?.let { expiresAt ->
                VoiceDictationFallbackRetryState(
                    expiresAtEpochMs = expiresAt,
                    networkFailure = retryEntry.lastFailureWasNetwork,
                )
            }
        if (current.fallbackUploading != uploading || current.fallbackRetry != retry) {
            stateFlow.value = current.copy(fallbackUploading = uploading, fallbackRetry = retry)
        }
    }

    /**
     * One `POST /v1/dictate` attempt: mint a `mode: "http"` permit, upload the retained segment with
     * the reason/supersede headers, classify the answer. Never logs the permit, audio, or text.
     */
    private suspend fun performHttpFallbackAttempt(
        ctx: FallbackContext,
        reason: VoiceDictationFallbackReason,
    ): FallbackAttemptOutcome {
        val uploader = httpUploader ?: return FallbackAttemptOutcome.Final(error = null, uploadedBytes = 0L)
        if (ctx.retained.isExpired(nowMillis())) return FallbackAttemptOutcome.Expired
        val permitOutcome =
            try {
                permitApi.requestHttpFallbackPermit(
                    serverId = ctx.owner.serverId,
                    language = ctx.language,
                    channelId = ctx.owner.channelId,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return FallbackAttemptOutcome.Retryable(uploadedBytes = 0L, networkFailure = true)
            }
        val permit =
            when (permitOutcome) {
                is VoiceDictationV2PermitOutcome.Issued -> permitOutcome.permit
                is VoiceDictationV2PermitOutcome.Refused -> return classifyHttpFallbackPermitRefusal(ctx, permitOutcome.failure)
            }
        if (ctx.retained.format == VoiceDictationRetainedAudioFormat.Opus && !permit.clientPolicy.opusAllowed) {
            return FallbackAttemptOutcome.Final(
                VoiceDictationV2Error.ConnectionLost("fallback_codec_refused", isNetworkFailure = false),
                uploadedBytes = 0L,
            )
        }
        if (ctx.retained.isExpired(nowMillis())) return FallbackAttemptOutcome.Expired
        val supersedes = voiceDictationHttpFallbackSupersedesSession(reason, ctx.originalReason, ctx.wsSessionId)
        val request =
            ctx.retained.buildRequest(reason = reason, supersedesSessionId = supersedes)
                ?: return FallbackAttemptOutcome.Final(
                    VoiceDictationV2Error.ConnectionLost(
                        reason = "fallback_unavailable",
                        isNetworkFailure = ctx.initialFailureWasNetwork,
                    ),
                    uploadedBytes = 0L,
                )
        val bytes = request.body.size.toLong()
        val response =
            try {
                uploader.upload(url = permit.url, permit = permit.permit, request = request)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return FallbackAttemptOutcome.Retryable(uploadedBytes = bytes, networkFailure = true)
            } finally {
                request.wipe()
            }
        runCatching {
            onDiagnosticLog(
                VOICE_DICTATION_DIAGNOSTIC_LOG_TAG,
                "voice_dictation_http_fallback_upload reason=${reason.wire} status=${response.statusCode} bytes=$bytes",
            )
        }
        return when (val classified = classifyVoiceDictationHttpUpload(response)) {
            is VoiceDictationHttpUploadOutcome.Ok -> FallbackAttemptOutcome.Transcript(classified.transcript, bytes)
            is VoiceDictationHttpUploadOutcome.TooLong ->
                FallbackAttemptOutcome.Final(
                    VoiceDictationV2Error.ConnectionLost("fallback_too_long", isNetworkFailure = false),
                    bytes,
                )
            VoiceDictationHttpUploadOutcome.QuotaExceeded ->
                FallbackAttemptOutcome.Final(
                    VoiceDictationV2Error.PermitRefused(VoiceDictationV2PermitFailure.QuotaExceeded()),
                    bytes,
                )
            is VoiceDictationHttpUploadOutcome.Retryable ->
                FallbackAttemptOutcome.Retryable(
                    uploadedBytes = bytes,
                    serverTimeout = classified.serverTimeout,
                    networkFailure = classified.statusCode == null || classified.statusCode == 0,
                )
            is VoiceDictationHttpUploadOutcome.Rejected -> FallbackAttemptOutcome.Retryable(bytes)
        }
    }

    private fun classifyHttpFallbackPermitRefusal(
        ctx: FallbackContext,
        failure: VoiceDictationV2PermitFailure,
    ): FallbackAttemptOutcome =
        when {
            // Fallback switched off: give up the upload only; dictation stays available.
            isVoiceDictationHttpFallbackDisabled(failure) -> {
                httpFallbackGateCache.recordDisabled(ctx.owner.serverId, nowMillis())
                FallbackAttemptOutcome.Final(
                    VoiceDictationV2Error.ConnectionLost(
                        reason = "fallback_disabled",
                        isNetworkFailure = ctx.initialFailureWasNetwork,
                    ),
                    0L,
                )
            }
            failure is VoiceDictationV2PermitFailure.QuotaExceeded ||
                failure is VoiceDictationV2PermitFailure.Disabled ->
                FallbackAttemptOutcome.Final(VoiceDictationV2Error.PermitRefused(failure), 0L)
            failure is VoiceDictationV2PermitFailure.InvalidRequest ->
                FallbackAttemptOutcome.Final(
                    VoiceDictationV2Error.ConnectionLost("fallback_invalid_request", isNetworkFailure = false),
                    0L,
                )
            else -> FallbackAttemptOutcome.Retryable(0L, networkFailure = failure.isNetworkFailure())
        }

    /** Applies the outcome of an automatic or manual attempt to its entry. */
    private fun settleFallbackAttempt(
        entry: FallbackEntry,
        outcome: FallbackAttemptOutcome,
    ) {
        when (outcome) {
            is FallbackAttemptOutcome.Transcript -> {
                val result = applyFallbackTranscript(entry.ctx, outcome.transcript) { entry in fallbackEntries }
                resolveFallbackEntry(
                    entry,
                    result,
                    uploadedBytes = outcome.uploadedBytes,
                    releaseToTextMs =
                        if (result == VoiceDictationFallbackResult.Ok) (nowMillis() - entry.ctx.releasedAtMs).coerceAtLeast(0L) else null,
                )
            }
            is FallbackAttemptOutcome.Final ->
                resolveFallbackEntry(entry, VoiceDictationFallbackResult.Failed, error = outcome.error, uploadedBytes = outcome.uploadedBytes)
            FallbackAttemptOutcome.Expired -> resolveFallbackEntry(entry, VoiceDictationFallbackResult.Expired)
            is FallbackAttemptOutcome.Retryable -> {
                val offered =
                    synchronized(stateLock) {
                        if (entry !in fallbackEntries) return
                        // After a `504 E_TIMEOUT`, one manual retry at most.
                        val noMoreRetries = entry.lastAttempt == VoiceDictationFallbackAttempt.Manual && entry.serverTimedOut
                        if (outcome.serverTimeout) entry.serverTimedOut = true
                        if (noMoreRetries || entry.ctx.retained.isExpired(nowMillis())) {
                            false
                        } else {
                            entry.job = null
                            entry.uploading = false
                            entry.retryOffered = true
                            entry.lastFailureWasNetwork = outcome.networkFailure
                            publishFallbackUiLocked()
                            true
                        }
                    }
                if (offered) {
                    emitFallbackTelemetry(entry, VoiceDictationFallbackResult.Failed, outcome.uploadedBytes, releaseToTextMs = null)
                } else {
                    resolveFallbackEntry(
                        entry,
                        VoiceDictationFallbackResult.Failed,
                        error =
                            VoiceDictationV2Error.ConnectionLost(
                                reason = if (outcome.networkFailure) "fallback_network_failed" else "fallback_failed",
                                isNetworkFailure = outcome.networkFailure,
                            ),
                        uploadedBytes = outcome.uploadedBytes,
                    )
                }
            }
        }
    }

    /**
     * Replaces the dictated span (the half draft) with the whole-utterance text, unless the user edited
     * or sent the composer meanwhile ([VoiceDictationFallbackResult.DiscardedUserEdited]). A blank
     * answer keeps the half draft and counts as [VoiceDictationFallbackResult.Failed].
     */
    private fun applyFallbackTranscript(
        ctx: FallbackContext,
        transcript: VoiceDictationHttpTranscript,
        /** Called under [stateLock]: whether the entry that owns [ctx] is still current. */
        stillCurrent: () -> Boolean,
    ): VoiceDictationFallbackResult {
        val update =
            synchronized(stateLock) {
                if (!stillCurrent() || ctx.span.ignoreSubsequentText) return VoiceDictationFallbackResult.DiscardedUserEdited
                // Never erase a kept half draft with an empty answer.
                if (transcript.text.isBlank()) return VoiceDictationFallbackResult.Failed
                val applied =
                    ctx.span.applyText(
                        text = transcript.text,
                        stableLen = transcript.text.length,
                        refined = transcript.refined,
                    ) ?: return VoiceDictationFallbackResult.DiscardedUserEdited
                notifyOtherDictationSpansLocked(writer = ctx.span, composerText = applied.composerText)
                if (activeSession == null) {
                    stateFlow.value = stateFlow.value.copy(lastUpdate = applied, provisionalRange = null)
                }
                applied
            }
        ctx.onComposerUpdate(update)
        return VoiceDictationFallbackResult.Ok
    }

    /**
     * Keeps every other dictation span (live session, pending fallbacks) anchored after one of them
     * wrote the composer, so a pending fallback survives a later dictation and vice versa.
     *
     * Only spans in the same text field ([VoiceDictationComposerSpan.targetKey]) are told: in segmented
     * mode each span sees only its own quote block's text, so another block's text is not comparable.
     *
     * Ordering: the composer applies A's and B's writes in the order their `onComposerUpdate` callbacks
     * run. That matches the order of the snapshots seen here only because the controller's scope is the
     * composable's `rememberCoroutineScope()`, i.e. the single Main dispatcher.
     */
    private fun notifyOtherDictationSpansLocked(
        writer: VoiceDictationComposerSpan,
        composerText: String,
    ) {
        if (fallbackEntries.isEmpty()) return
        fun VoiceDictationComposerSpan.notify() {
            if (this !== writer && targetKey == writer.targetKey) onOtherDictationWrote(composerText)
        }
        activeSession?.span?.notify()
        backgroundSession?.span?.notify()
        fallbackEntries.forEach { entry -> entry.ctx.span.notify() }
    }

    /**
     * "Retry transcription" (重试转写): one manual upload of each offered segment. Does not extend the
     * 3-minute retention; an expired entry just disappears.
     */
    fun retryFallbackTranscription() {
        val now = nowMillis()
        val expired = ArrayList<FallbackEntry>()
        val toRetry = ArrayList<FallbackEntry>()
        synchronized(stateLock) {
            for (entry in fallbackEntries) {
                if (!entry.retryOffered || entry.uploading) continue
                if (entry.ctx.retained.isExpired(now)) {
                    expired += entry
                } else {
                    entry.uploading = true
                    entry.lastAttempt = VoiceDictationFallbackAttempt.Manual
                    entry.lastReason = VoiceDictationFallbackReason.ManualRetry
                    toRetry += entry
                }
            }
            if (toRetry.isNotEmpty() && activeSession == null && stateFlow.value.error != null) {
                stateFlow.value = stateFlow.value.copy(error = null)
            }
            publishFallbackUiLocked()
        }
        expired.forEach { resolveFallbackEntry(it, VoiceDictationFallbackResult.Expired, cancelAttempt = true) }
        for (entry in toRetry) {
            val job =
                scope.launch {
                    settleFallbackAttempt(entry, performHttpFallbackAttempt(entry.ctx, VoiceDictationFallbackReason.ManualRetry))
                }
            synchronized(stateLock) {
                if (entry in fallbackEntries) {
                    entry.job = job
                    null
                } else {
                    job
                }
            }?.cancel()
        }
    }

    /** The ✕ on the retry entry: drop the offered segments' audio now. */
    fun dismissFallbackRetry() {
        val offered = synchronized(stateLock) { fallbackEntries.filter { it.retryOffered && !it.uploading } }
        offered.forEach { resolveFallbackEntry(it, VoiceDictationFallbackResult.Failed, cancelAttempt = true) }
    }

    /** Ends a pending fallback: releases the audio, updates the UI, emits its telemetry. Idempotent. */
    private fun resolveFallbackEntry(
        entry: FallbackEntry,
        result: VoiceDictationFallbackResult,
        error: VoiceDictationV2Error? = null,
        uploadedBytes: Long = 0L,
        releaseToTextMs: Long? = null,
        cancelAttempt: Boolean = false,
    ) {
        synchronized(stateLock) {
            if (!fallbackEntries.remove(entry)) return
            entry.ctx.release()
            publishFallbackUiLocked()
            if (error != null && activeSession == null) {
                stateFlow.value = applyErrorToStateLocked(base = stateFlow.value, error = error, surfaceErrorBanner = true)
            }
        }
        entry.expiryJob?.cancel()
        if (cancelAttempt) entry.job?.cancel()
        emitFallbackTelemetry(entry, result, uploadedBytes, releaseToTextMs)
    }

    /**
     * The automatic attempt's result goes out once on the session's own summary; each later manual
     * attempt or the entry's end adds one event on top.
     */
    private fun emitFallbackTelemetry(
        entry: FallbackEntry,
        result: VoiceDictationFallbackResult,
        uploadedBytes: Long,
        releaseToTextMs: Long?,
    ) {
        val base = entry.baseSummary ?: return
        val (firstReport, attempt, reason) =
            synchronized(stateLock) {
                val first = !entry.autoReported
                entry.autoReported = true
                Triple(first, entry.lastAttempt, entry.lastReason)
            }
        if (firstReport) {
            emitSessionTelemetrySafely(
                entry.ctx.owner.serverId,
                base.copy(
                    fallbackAttempt = VoiceDictationFallbackAttempt.Auto,
                    fallbackResult = result,
                    releaseToTextMs = releaseToTextMs,
                    wireAudioBytes = base.wireAudioBytes + uploadedBytes,
                ),
                entry.baseTiming,
            )
            return
        }
        emitSessionTelemetrySafely(
            entry.ctx.owner.serverId,
            base.copy(
                transport = VoiceDictationTransport.HttpFallback,
                fallbackReason = reason,
                fallbackAttempt = attempt,
                fallbackResult = result,
                releaseToTextMs = releaseToTextMs,
                wireAudioBytes = uploadedBytes,
                pcmAudioBytes = 0L,
            ),
        )
    }

    /** Drops pending fallbacks matching [which] (send, cancel, owner switch, user edit). */
    private fun clearFallbackEntries(
        result: VoiceDictationFallbackResult,
        which: (FallbackEntry) -> Boolean = { true },
    ) {
        val entries = synchronized(stateLock) { fallbackEntries.filter(which) }
        entries.forEach { resolveFallbackEntry(it, result, cancelAttempt = true) }
    }

    /** The fallback result an abort gives a session that was in the HTTP fallback. */
    private fun markFallbackAbortedLocked(session: Session, closeReason: String) {
        if (session.fallbackReason == null || session.metrics.fallbackResult != null) return
        session.metrics.fallbackResult =
            if (closeReason == VOICE_DICTATION_CLOSE_REASON_SUBMIT) {
                VoiceDictationFallbackResult.DiscardedUserEdited
            } else {
                VoiceDictationFallbackResult.Failed
            }
        if (session.metrics.fallbackAttempt == null && !session.localRecording) {
            session.metrics.fallbackAttempt = VoiceDictationFallbackAttempt.Auto
        }
    }

    private fun handleAudioChunk(session: Session, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val copy = bytes.copyOf()
        val sampleCount = (copy.size / VOICE_DICTATION_PCM16_BYTES_PER_SAMPLE).toLong()
        val isAllZeroChunk = sampleCount > 0L && isVoiceDictationPcm16LeAllZero(copy)
        var overflow = false
        var stopAtCap = false
        var deadMicTriggered = false
        synchronized(stateLock) {
            if (session.aborted || session.micFlushed || !isLiveLocked(session)) return
            if (
                activeSession === session &&
                !session.stopping &&
                deadMicSilenceMs > 0L &&
                !session.heardNonZeroAudio &&
                sampleCount > 0L
            ) {
                if (!isAllZeroChunk) {
                    session.heardNonZeroAudio = true
                } else {
                    session.leadingZeroSamples += sampleCount
                    val sampleRateHz = session.recorder.sampleRateHz.toLong().coerceAtLeast(1L)
                    if (session.leadingZeroSamples * 1_000L >= deadMicSilenceMs * sampleRateHz) {
                        deadMicTriggered = true
                    }
                }
            }
            if (!deadMicTriggered) {
                stopAtCap = retainAudioChunkLocked(session, copy)
                if (session.fallbackReason != null) {
                    // The WebSocket path was given up: the chunk lives only in the retained segment.
                } else if (session.transportReady) {
                    session.liveAudioChannel.trySend(QueuedAudioChunk(copy, preReady = false))
                } else if (session.preReadyQueue.size >= session.preReadyMaxChunks) {
                    overflow = true
                } else {
                    session.preReadyQueue.addLast(copy)
                    session.metrics.preReadyChunksQueued += 1
                }
            }
        }
        if (deadMicTriggered) {
            failSession(
                session = session,
                error = VoiceDictationV2Error.MicrophoneSilent,
                closeReason = VOICE_DICTATION_CLOSE_REASON_ERROR,
            )
            return
        }
        if (stopAtCap) {
            scope.launch { stop(VoiceDictationStopReason.Server) }
        }
        if (overflow && enterHttpFallback(session, VoiceDictationFallbackReason.ConnectFailed)) return
        if (overflow) {
            // Never drop opening words silently when server `ready` exceeds the pre-ready buffer: fail closed.
            val bufferLimitMs = synchronized(stateLock) { session.resolvedPolicy.preReadyBufferMs }
            failSession(
                session,
                error = VoiceDictationV2Error.ConnectionLost("Pre-ready audio buffer exceeded $bufferLimitMs ms limit"),
                closeReason = VOICE_DICTATION_CLOSE_REASON_PRE_READY_OVERFLOW,
            )
        }
    }

    /**
     * Schedules the final-60s duration countdown banner once the permit reveals the binding cap
     * (`min(permit.maxDurationSeconds, permit.quota.remainingSeconds)` when quota is non-degraded).
     */
    private fun startDurationWarningCountdown(
        session: Session,
        permit: VoiceDictationV2Permit,
    ) {
        val thresholdSeconds = durationWarningThresholdSeconds
        if (thresholdSeconds <= 0) return
        val sessionMaxSec = permit.maxDurationSeconds
        val quotaRemainingSec =
            if (!permit.quotaDegraded && permit.quota.limitSeconds > 0 && permit.quota.remainingSeconds > 0) {
                permit.quota.remainingSeconds
            } else {
                null
            }
        val capSeconds: Int
        val capReason: VoiceDictationDurationCapReason
        when {
            sessionMaxSec <= 0 && quotaRemainingSec == null -> return
            quotaRemainingSec != null && (sessionMaxSec <= 0 || quotaRemainingSec <= sessionMaxSec) -> {
                capSeconds = quotaRemainingSec
                capReason = VoiceDictationDurationCapReason.Quota
            }
            else -> {
                capSeconds = sessionMaxSec
                capReason = VoiceDictationDurationCapReason.SessionLimit
            }
        }
        if (capSeconds <= 0) return

        val anchorMs = synchronized(stateLock) { session.metrics.micReadyAtMs ?: session.startedAtMs }
        val deadlineMs = anchorMs + capSeconds.toLong() * 1_000L
        val thresholdMs = thresholdSeconds.toLong() * 1_000L

        fun tickAndNextDelayMs(nowMs: Long): Long? =
            synchronized(stateLock) {
                if (session.aborted || session.stopping || activeSession !== session) return null
                val remainingMs = deadlineMs - nowMs
                if (remainingMs <= 0L) {
                    val finalWarning =
                        VoiceDictationDurationWarning(
                            remainingSeconds = 1,
                            maxDurationSeconds = capSeconds,
                            capReason = capReason,
                        )
                    if (stateFlow.value.durationWarning != finalWarning) {
                        stateFlow.value = stateFlow.value.copy(durationWarning = finalWarning)
                    }
                    return null
                }
                if (remainingMs > thresholdMs) {
                    return (remainingMs - thresholdMs).coerceAtLeast(1L)
                }
                val remainingSeconds = ((remainingMs + 999L) / 1_000L).toInt().coerceIn(1, capSeconds)
                val nextWarning =
                    VoiceDictationDurationWarning(
                        remainingSeconds = remainingSeconds,
                        maxDurationSeconds = capSeconds,
                        capReason = capReason,
                    )
                if (stateFlow.value.durationWarning != nextWarning) {
                    stateFlow.value = stateFlow.value.copy(durationWarning = nextWarning)
                }
                val nextBoundaryRemainingMs = (remainingSeconds - 1).toLong() * 1_000L
                (remainingMs - nextBoundaryRemainingMs).coerceIn(1L, 1_000L)
            }

        val initialDelayMs = tickAndNextDelayMs(nowMillis()) ?: return
        val warningJob =
            scope.launch {
                var nextDelayMs: Long? = initialDelayMs
                while (nextDelayMs != null) {
                    delay(nextDelayMs)
                    nextDelayMs = tickAndNextDelayMs(nowMillis())
                }
            }
        var previousJob: Job? = null
        synchronized(stateLock) {
            if (session.aborted || session.stopping || activeSession !== session) {
                warningJob.cancel()
            } else {
                previousJob = session.durationWarningJob
                session.durationWarningJob = warningJob
            }
        }
        previousJob?.cancel()
    }

    private suspend fun runDialAndCollectAttempt(
        session: Session,
        attemptId: Int,
        attemptUrl: String,
        permit: VoiceDictationV2Permit,
        sampleRateHz: Int,
        dialTimeoutMs: Long,
        canSwitchOnPreReadyFailure: Boolean,
    ): DialAttemptOutcome =
        coroutineScope {
            var timedOut = false
            var attemptOutcome: DialAttemptOutcome? = null
            var attemptConnection: VoiceDictationV2StreamConnection? = null
            var attemptSenderJob: Job? = null
            var dialTimerJob: Job? = null
            // Owned here until the sender takes it; whoever owns it last releases it.
            var attemptEncoder: VoiceDictationAudioEncoder? = null
            var attemptCodec = VoiceDictationAudioCodec.Pcm16
            val attemptOrigin = voiceDictationStreamOrigin(attemptUrl)

            val attemptJob =
                launch {
                    fun settle(outcome: DialAttemptOutcome): Nothing {
                        val cause = AttemptSettledCancellation(outcome)
                        attemptOutcome = outcome
                        coroutineContext.cancel(cause)
                        throw cause
                    }

                    try {
                        val wsConnectStartedAt = nowMillis()
                        synchronized(stateLock) {
                            session.wsConnectStartedAtMs = wsConnectStartedAt
                            session.wsConnectedAtMs = null
                        }
                        val connection =
                            try {
                                streamConnector.connect(
                                    url = attemptUrl,
                                    permit = permit.permit,
                                    traceId = permit.traceId,
                                )
                            } catch (cancellation: CancellationException) {
                                currentCoroutineContext().ensureActive()
                                settle(
                                    DialAttemptOutcome.TransportFailure(
                                        VoiceDictationV2Error.ConnectionLost(cancellation.message),
                                    ),
                                )
                            } catch (error: Throwable) {
                                settle(
                                    DialAttemptOutcome.TransportFailure(VoiceDictationV2Error.ConnectionLost(error.message)),
                                )
                            }
                        val wsConnectedAt = nowMillis()
                        synchronized(stateLock) {
                            session.wsConnectedAtMs = wsConnectedAt
                        }

                        attemptConnection = connection
                        if (!session.attachConnection(connection)) {
                            withContext(NonCancellable) {
                                runCatching {
                                    connection.close(
                                        code = RaftWebSocketSession.NORMAL_CLOSURE,
                                        reason = session.resolvedCloseReason(),
                                    )
                                }
                            }
                            attemptConnection = null
                            settle(DialAttemptOutcome.Completed)
                        }

                        // Option A gesture-settled startup: mic capture (PCM buffered in preReadyQueue),
                        // permit fetch, and WS connect run immediately in parallel; only the v2 `start`
                        // frame waits until press-vs-hold settles (<= 350 ms; 0 ms when already settled).
                        val resolvedMode = session.startModeDeferred.await()
                        if (!isLiveAttempt(session, attemptId)) {
                            settle(DialAttemptOutcome.Completed)
                        }

                        // One codec per WebSocket, chosen before `start`; the PCM pre-ready buffer drains
                        // through this attempt's encoder after `ready` (#wg-live:#39).
                        val (encoder, codecFallback) = resolveAttemptCodec(session, attemptUrl, sampleRateHz)
                        attemptEncoder = encoder
                        attemptCodec = encoder?.codec ?: VoiceDictationAudioCodec.Pcm16
                        if (!isLiveAttempt(session, attemptId)) {
                            settle(DialAttemptOutcome.Completed)
                        }
                        val startSampleRateHz = encoder?.wireSampleRateHz ?: sampleRateHz
                        val startSent =
                            try {
                                if (encoder == null) {
                                    connection.sendStart(sampleRateHz = startSampleRateHz, mode = resolvedMode)
                                } else {
                                    connection.sendStart(
                                        sampleRateHz = startSampleRateHz,
                                        mode = resolvedMode,
                                        codec = attemptCodec,
                                    )
                                }
                            } catch (cancellation: CancellationException) {
                                currentCoroutineContext().ensureActive()
                                settle(
                                    DialAttemptOutcome.TransportFailure(
                                        VoiceDictationV2Error.ConnectionLost(cancellation.message),
                                    ),
                                )
                            } catch (error: Throwable) {
                                settle(
                                    DialAttemptOutcome.TransportFailure(VoiceDictationV2Error.ConnectionLost(error.message)),
                                )
                            }
                        if (!startSent) {
                            settle(
                                DialAttemptOutcome.TransportFailure(VoiceDictationV2Error.ConnectionLost("Failed to send start frame")),
                            )
                        }
                        synchronized(stateLock) {
                            session.metrics.audioCodec = attemptCodec
                            session.metrics.codecFallback = codecFallback
                        }

                        if (!isLiveAttempt(session, attemptId)) {
                            settle(DialAttemptOutcome.Completed)
                        }

                        // Step 4: Drain FIFO pre-ready buffer and live PCM16 frames strictly after `ready`
                        // (each chunk encoded to Opus packets first when this attempt announced Opus).
                        val senderEncoder = encoder
                        val sender =
                            scope.launch {
                                session.readyReceived.await()
                                var drained = true
                                for (chunk in session.liveAudioChannel) {
                                    if (!isLiveAttempt(session, attemptId)) {
                                        drained = false
                                        break
                                    }
                                    val payloads =
                                        if (senderEncoder == null) {
                                            listOf(chunk.bytes)
                                        } else {
                                            runEncoder(session, senderEncoder) { it.encode(chunk.bytes) }
                                        }
                                    if (payloads == null || !sendAudioPayloads(session, connection, payloads)) {
                                        drained = false
                                        break
                                    }
                                    synchronized(stateLock) {
                                        session.metrics.pcmAudioBytes += chunk.bytes.size.toLong()
                                        if (chunk.preReady) {
                                            session.metrics.preReadyChunksSent += 1
                                        }
                                    }
                                }
                                if (drained && senderEncoder != null && isLiveAttempt(session, attemptId)) {
                                    val tail = runEncoder(session, senderEncoder) { it.flush() }
                                    if (tail != null) {
                                        sendAudioPayloads(session, connection, tail)
                                    }
                                }
                            }
                        if (senderEncoder != null) {
                            attemptEncoder = null
                            sender.invokeOnCompletion { runCatching { senderEncoder.release() } }
                        }
                        val continueAfterSenderAttach =
                            synchronized(stateLock) {
                                if (session.aborted || !isLiveLocked(session) || session.activeAttemptId != attemptId) {
                                    sender.cancel()
                                    false
                                } else {
                                    session.senderJob = sender
                                    true
                                }
                            }
                        if (!continueAfterSenderAttach) {
                            settle(DialAttemptOutcome.Completed)
                        }
                        attemptSenderJob = sender

                        // Step 5: Collect closed-set v2 server frames until `done`, `error`, or close.
                        connection.events.collect { event ->
                            if (!isLiveAttempt(session, attemptId)) {
                                settle(DialAttemptOutcome.Completed)
                            }
                            when (event) {
                                is VoiceDictationV2StreamEvent.Frame -> {
                                    val frame = event.frame
                                    when (frame) {
                                        VoiceDictationV2ServerFrame.Ready -> {
                                            val readyAccepted = handleServerFrame(session, frame, attemptId = attemptId)
                                            if (readyAccepted) {
                                                val timerToCancel =
                                                    synchronized(stateLock) {
                                                        val current = session.handshakeTimeoutJob
                                                        if (current === dialTimerJob) {
                                                            session.handshakeTimeoutJob = null
                                                        }
                                                        current
                                                    }
                                                timerToCancel?.cancel()
                                            } else if (synchronized(stateLock) { session.timedOutAttemptId == attemptId }) {
                                                settle(
                                                    DialAttemptOutcome.TransportFailure(
                                                        VoiceDictationV2Error.ConnectionLost(
                                                            "Timed out waiting for voice dictation ready",
                                                        ),
                                                    ),
                                                )
                                            }
                                        }
                                        is VoiceDictationV2ServerFrame.Text -> handleServerFrame(session, frame, attemptId = attemptId)
                                        VoiceDictationV2ServerFrame.Done -> {
                                            completeSession(session, closeReason = VOICE_DICTATION_CLOSE_REASON_DONE)
                                            settle(DialAttemptOutcome.Completed)
                                        }
                                        is VoiceDictationV2ServerFrame.Error -> {
                                            val wasReady = synchronized(stateLock) { session.transportReady }
                                            val err = VoiceDictationV2Error.StreamError(code = frame.code, message = frame.message)
                                            if (
                                                attemptCodec == VoiceDictationAudioCodec.Opus &&
                                                frame.code == VoiceDictationV2ErrorCode.ProtocolError
                                            ) {
                                                // Opus refused (old server rejects the `codec` key; a new one
                                                // closes 4003 on a bad packet): this host stays PCM16 for the
                                                // process. Before `ready` no audio went out, so redial once
                                                // with PCM16 and the same PCM pre-ready buffer.
                                                attemptOrigin?.let(opusCapabilityCache::recordRefused)
                                                if (!wasReady) {
                                                    synchronized(stateLock) {
                                                        session.codecLockedPcm = true
                                                    }
                                                    runCatching {
                                                        onDiagnosticLog(
                                                            VOICE_DICTATION_DIAGNOSTIC_LOG_TAG,
                                                            "voice_dictation_codec_fallback reason=start_refused",
                                                        )
                                                    }
                                                    settle(DialAttemptOutcome.RetryWithPcm)
                                                }
                                            }
                                            if (!wasReady && frame.code == VoiceDictationV2ErrorCode.Unavailable) {
                                                settle(DialAttemptOutcome.TransportFailure(err))
                                            }
                                            settle(DialAttemptOutcome.TerminalError(err))
                                        }
                                    }
                                }
                                is VoiceDictationV2StreamEvent.Closed -> {
                                    var droppedWhileDraining = false
                                    val shouldFail =
                                        synchronized(stateLock) {
                                            if (session.aborted || !isLiveLocked(session) || session.activeAttemptId != attemptId) {
                                                return@collect
                                            }
                                            droppedWhileDraining =
                                                backgroundSession === session && event.unexpected && session.transportReady
                                            when {
                                                activeSession === session -> event.unexpected
                                                backgroundSession === session -> event.unexpected && !session.transportReady
                                                else -> false
                                            }
                                        }
                                    if (droppedWhileDraining && enterHttpFallback(session, VoiceDictationFallbackReason.MidStreamDrop)) {
                                        settle(DialAttemptOutcome.Completed)
                                    }
                                    if (shouldFail) {
                                        settle(
                                            DialAttemptOutcome.TransportFailure(
                                                VoiceDictationV2Error.ConnectionLost(event.causeMessage),
                                            ),
                                        )
                                    }
                                    completeSession(session, closeReason = VOICE_DICTATION_CLOSE_REASON_DONE)
                                    settle(DialAttemptOutcome.Completed)
                                }
                            }
                        }
                    } catch (settled: AttemptSettledCancellation) {
                        attemptOutcome = settled.outcome
                    }
                }

            val timerJob =
                launch {
                    delay(dialTimeoutMs)
                    val shouldTimeout =
                        synchronized(stateLock) {
                            if (
                                !session.aborted &&
                                isLiveLocked(session) &&
                                !session.transportReady &&
                                session.activeAttemptId == attemptId
                            ) {
                                session.timedOutAttemptId = attemptId
                                timedOut = true
                                true
                            } else {
                                false
                            }
                        }
                    if (shouldTimeout) {
                        attemptJob.cancel(CancellationException("voice_dictation_dial_timeout"))
                    }
                }
            dialTimerJob = timerJob
            synchronized(stateLock) {
                if (session.aborted || !isLiveLocked(session) || session.transportReady || session.activeAttemptId != attemptId) {
                    timerJob.cancel()
                } else {
                    session.handshakeTimeoutJob = timerJob
                }
            }

            try {
                attemptJob.join()
            } finally {
                timerJob.cancel()
                synchronized(stateLock) {
                    if (session.handshakeTimeoutJob === timerJob) {
                        session.handshakeTimeoutJob = null
                    }
                }
                attemptEncoder?.let { unused ->
                    attemptEncoder = null
                    runCatching { unused.release() }
                }
            }

            val didTimeOut = synchronized(stateLock) { timedOut }
            val stillLiveAttempt = isLiveAttempt(session, attemptId)
            val resolvedOutcome =
                attemptOutcome
                    ?: when {
                        didTimeOut ->
                            DialAttemptOutcome.TransportFailure(
                                VoiceDictationV2Error.ConnectionLost("Timed out waiting for voice dictation ready"),
                            )
                        stillLiveAttempt ->
                            DialAttemptOutcome.TransportFailure(
                                VoiceDictationV2Error.ConnectionLost("Voice dictation stream ended unexpectedly"),
                            )
                        else -> DialAttemptOutcome.Completed
                    }

            if (resolvedOutcome !is DialAttemptOutcome.Completed) {
                attemptSenderJob?.let { sender ->
                    sender.cancel()
                    synchronized(stateLock) {
                        if (session.senderJob === sender) {
                            session.senderJob = null
                        }
                    }
                }
                val conn = attemptConnection
                val reachedReady = synchronized(stateLock) { session.transportReady }
                val redial =
                    resolvedOutcome is DialAttemptOutcome.TransportFailure || resolvedOutcome is DialAttemptOutcome.RetryWithPcm
                if (conn != null && !reachedReady && redial) {
                    val detached = synchronized(stateLock) { session.detachConnectionLocked(conn) }
                    if (detached) {
                        val silentReason =
                            when {
                                resolvedOutcome is DialAttemptOutcome.RetryWithPcm -> VOICE_DICTATION_CLOSE_REASON_CODEC_FALLBACK
                                canSwitchOnPreReadyFailure -> VOICE_DICTATION_CLOSE_REASON_FALLBACK
                                didTimeOut -> VOICE_DICTATION_CLOSE_REASON_CONNECT_TIMEOUT
                                else -> VOICE_DICTATION_CLOSE_REASON_ERROR
                            }
                        withContext(NonCancellable) {
                            runCatching {
                                conn.close(
                                    code = RaftWebSocketSession.NORMAL_CLOSURE,
                                    reason = silentReason,
                                )
                            }
                        }
                    }
                }
            }

            resolvedOutcome
        }

    /**
     * Picks this attempt's codec: Opus only when the session wanted it, nothing refused it earlier in
     * the session, the device has an encoder, and the host's `/health` lists `"opus"` (waiting at most
     * [codecProbeWaitMs] for an uncached answer). Returns the encoder (or `null` for PCM16) and, for
     * PCM16 in a session that wanted Opus, why.
     */
    private suspend fun resolveAttemptCodec(
        session: Session,
        attemptUrl: String,
        inputSampleRateHz: Int,
    ): Pair<VoiceDictationAudioEncoder?, VoiceDictationCodecFallbackReason?> {
        val (wanted, lockedPcm) = synchronized(stateLock) { session.opusWanted to session.codecLockedPcm }
        if (!wanted) return null to null
        if (lockedPcm) return null to VoiceDictationCodecFallbackReason.StartRefused
        val factory = audioEncoderFactoryProvider()
        if (factory == null || opusCapabilityCache.encoderFailed()) {
            return null to VoiceDictationCodecFallbackReason.EncoderUnavailable
        }
        val origin = voiceDictationStreamOrigin(attemptUrl) ?: return null to VoiceDictationCodecFallbackReason.HealthUnknown
        var status = opusCapabilityCache.status(origin)
        if (status == VoiceDictationOpusHostStatus.Unknown) {
            val probe = ensureCodecProbe(attemptUrl)
            if (probe != null) {
                withTimeoutOrNull(codecProbeWaitMs.coerceAtLeast(0L)) { probe.join() }
            }
            status = opusCapabilityCache.status(origin)
        }
        return when (status) {
            VoiceDictationOpusHostStatus.Refused -> null to VoiceDictationCodecFallbackReason.StartRefused
            VoiceDictationOpusHostStatus.NoOpus -> null to VoiceDictationCodecFallbackReason.HealthNoOpus
            VoiceDictationOpusHostStatus.Unknown -> null to VoiceDictationCodecFallbackReason.HealthUnknown
            VoiceDictationOpusHostStatus.Supported -> {
                val encoder =
                    runCatching {
                        // NonCancellable: a codec created here must reach the caller, who releases it.
                        val dispatcher = encoderDispatcher
                        if (dispatcher == null) {
                            factory.createOpusEncoder(inputSampleRateHz)
                        } else {
                            withContext(dispatcher + NonCancellable) { factory.createOpusEncoder(inputSampleRateHz) }
                        }
                    }.getOrNull()
                when {
                    encoder == null -> null to VoiceDictationCodecFallbackReason.EncoderUnavailable
                    encoder.codec != VoiceDictationAudioCodec.Opus ||
                        encoder.wireSampleRateHz !in VOICE_DICTATION_OPUS_SAMPLE_RATES_HZ -> {
                        runCatching { encoder.release() }
                        null to VoiceDictationCodecFallbackReason.EncoderUnavailable
                    }
                    else -> encoder to null
                }
            }
        }
    }

    /** Starts (or joins) the one in-flight `/health` read for [streamUrl]'s host; `null` when none can run. */
    private fun ensureCodecProbe(streamUrl: String): Job? {
        val probe = codecCapabilityProbe ?: return null
        val origin = voiceDictationStreamOrigin(streamUrl) ?: return null
        val healthUrl = voiceDictationHealthUrlForStreamUrl(streamUrl) ?: return null
        if (opusCapabilityCache.status(origin) != VoiceDictationOpusHostStatus.Unknown) return null
        synchronized(stateLock) {
            codecProbeJobs[origin]?.takeIf { it.isActive }?.let { return it }
            val job =
                scope.launch {
                    try {
                        val body = runCatching { probe.fetchHealthBody(healthUrl) }.getOrNull()
                        opusCapabilityCache.recordHealth(origin, parseVoiceDictationHealthCodecs(body))
                    } finally {
                        synchronized(stateLock) {
                            if (codecProbeJobs[origin] === coroutineContext[Job]) {
                                codecProbeJobs.remove(origin)
                            }
                        }
                    }
                }
            codecProbeJobs[origin] = job
            return job
        }
    }

    /** Runs one encoder call off the caller's thread; on failure Opus is turned off and the session fails. */
    private suspend fun runEncoder(
        session: Session,
        encoder: VoiceDictationAudioEncoder,
        block: (VoiceDictationAudioEncoder) -> List<ByteArray>,
    ): List<ByteArray>? {
        val result =
            try {
                val dispatcher = encoderDispatcher
                if (dispatcher == null) block(encoder) else withContext(dispatcher) { block(encoder) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        if (result == null) {
            opusCapabilityCache.recordEncoderFailure()
            runCatching {
                onDiagnosticLog(VOICE_DICTATION_DIAGNOSTIC_LOG_TAG, "voice_dictation_codec_encoder_failed codec=${encoder.codec.wire}")
            }
            failSession(
                session,
                error = VoiceDictationV2Error.AudioCaptureFailed("Audio encoder failed"),
                closeReason = VOICE_DICTATION_CLOSE_REASON_ERROR,
            )
        }
        return result
    }

    /** Sends each payload as one binary message, counting wire bytes; `false` once a send fails. */
    private suspend fun sendAudioPayloads(
        session: Session,
        connection: VoiceDictationV2StreamConnection,
        payloads: List<ByteArray>,
    ): Boolean {
        for (payload in payloads) {
            if (payload.isEmpty()) continue
            if (!connection.sendAudio(payload)) return false
            synchronized(stateLock) {
                session.metrics.wireAudioBytes += payload.size.toLong()
            }
        }
        return true
    }

    private fun isLiveAttempt(session: Session, attemptId: Int): Boolean =
        synchronized(stateLock) {
            !session.aborted && isLiveLocked(session) && session.activeAttemptId == attemptId
        }

    private fun handleServerFrame(
        session: Session,
        frame: VoiceDictationV2ServerFrame,
        attemptId: Int = session.activeAttemptId,
    ): Boolean {
        when (frame) {
            VoiceDictationV2ServerFrame.Ready -> {
                var triggerStopSend = false
                val readyAt = nowMillis()
                synchronized(stateLock) {
                    if (
                        session.aborted ||
                        !isLiveLocked(session) ||
                        session.transportReady ||
                        session.activeAttemptId != attemptId ||
                        session.timedOutAttemptId == attemptId
                    ) {
                        return false
                    }
                    session.transportReady = true
                    if (session.connectedAtMs == null) {
                        session.connectedAtMs = readyAt
                    }
                    if (session.metrics.connectedAtMs == null) {
                        session.metrics.connectedAtMs = readyAt
                    }
                    while (session.preReadyQueue.isNotEmpty()) {
                        session.liveAudioChannel.trySend(
                            QueuedAudioChunk(session.preReadyQueue.removeFirst(), preReady = true),
                        )
                    }
                    if (session.micFlushed) {
                        session.liveAudioChannel.close()
                        if (backgroundSession === session && !session.stopDispatchStarted) {
                            session.stopDispatchStarted = true
                            triggerStopSend = true
                        }
                    }
                    if (activeSession === session && stateFlow.value.phase == VoiceDictationV2Phase.Connecting) {
                        stateFlow.value = stateFlow.value.copy(phase = VoiceDictationV2Phase.Listening)
                    }
                }
                session.readyReceived.complete(Unit)
                if (triggerStopSend) {
                    val stopDispatchJob = scope.launch { sendStopAfterSenderDrains(session) }
                    synchronized(stateLock) {
                        if (session.aborted || backgroundSession !== session) {
                            stopDispatchJob.cancel()
                        } else {
                            session.stopJob = stopDispatchJob
                        }
                    }
                }
                return true
            }

            is VoiceDictationV2ServerFrame.Text -> {
                val textAt = nowMillis()
                val update =
                    synchronized(stateLock) {
                        if (session.aborted || !isLiveLocked(session) || session.activeAttemptId != attemptId) {
                            null
                        } else {
                            if (frame.text.isNotBlank()) {
                                session.heardNonZeroAudio = true
                                if (session.firstPartialAtMs == null) {
                                    session.firstPartialAtMs = textAt
                                }
                            }
                            session.metrics.recordSnapshot(
                                text = frame.text,
                                stableLen = frame.stableLen,
                                refined = frame.refined,
                                timestampMs = textAt,
                                isActiveSession = activeSession === session,
                            )
                            session.transcriptCapture = session.transcriptCapture.recordSnapshot(frame.text, frame.refined)
                            val applied = session.span.applyFrame(frame)
                            if (applied != null) {
                                notifyOtherDictationSpansLocked(writer = session.span, composerText = applied.composerText)
                                if (activeSession === session || (activeSession == null && backgroundSession === session)) {
                                    stateFlow.value =
                                        stateFlow.value.copy(
                                            lastUpdate = applied,
                                            provisionalRange = applied.provisionalRange,
                                        )
                                }
                            } else if (
                                activeSession == null &&
                                backgroundSession === session &&
                                session.span.lastProvisionalRange == null &&
                                stateFlow.value.provisionalRange != null
                            ) {
                                stateFlow.value = stateFlow.value.copy(provisionalRange = null)
                            }
                            applied
                        }
                    }
                if (update != null) {
                    session.onComposerUpdate(update)
                }
                return update != null
            }

            VoiceDictationV2ServerFrame.Done -> {
                completeSession(session, closeReason = VOICE_DICTATION_CLOSE_REASON_DONE)
                return true
            }

            is VoiceDictationV2ServerFrame.Error -> {
                failSession(
                    session,
                    error = VoiceDictationV2Error.StreamError(code = frame.code, message = frame.message),
                    closeReason = VOICE_DICTATION_CLOSE_REASON_ERROR,
                )
                return true
            }
        }
    }

    private suspend fun sendStopAfterSenderDrains(session: Session) {
        val sender = synchronized(stateLock) { session.senderJob }
        runCatching { sender?.join() }
        val conn =
            synchronized(stateLock) {
                if (!isLiveLocked(session)) return
                val connection = session.connection ?: return
                session.stopFrameSent = true
                connection
            }
        conn.sendStop()
    }

    private fun updateAudioLevel(session: Session, level: Float) {
        val clamped = if (level.isFinite()) level.coerceIn(0f, 1f) else 0f
        synchronized(stateLock) {
            if (session.aborted || session.stopping || activeSession !== session) return
            val current = stateFlow.value
            if (current.phase == VoiceDictationV2Phase.Connecting || current.phase == VoiceDictationV2Phase.Listening) {
                stateFlow.value = current.copy(audioLevel = clamped)
            }
        }
    }

    private fun isLiveLocked(session: Session): Boolean =
        !session.aborted && (activeSession === session || backgroundSession === session)

    private fun isLive(session: Session): Boolean = synchronized(stateLock) { isLiveLocked(session) }

    private fun isActiveForeground(session: Session): Boolean =
        synchronized(stateLock) { !session.aborted && activeSession === session }

    private fun completeSession(
        session: Session,
        closeReason: String = VOICE_DICTATION_CLOSE_REASON_DONE,
    ) {
        var summary: VoiceDictationSessionSummary? = null
        var timing = SessionTimingSnapshot()
        val completedAt = nowMillis()
        val termination =
            synchronized(stateLock) {
                if (session.aborted) return
                session.recordCloseReasonLocked(closeReason)
                session.aborted = true
                when {
                    activeSession === session -> {
                        activeSession = null
                        session.metrics.freezeStop(VoiceDictationStopReason.Server, completedAt)
                        summary =
                            session.metrics.buildSummary(
                                stoppedBy = VoiceDictationStopReason.Server,
                                finishingMs = 0L,
                                errorCode = null,
                                nowMs = completedAt,
                            )
                        timing = session.timingSnapshotLocked()
                        stateFlow.value =
                            stateFlow.value.copy(
                                phase = VoiceDictationV2Phase.Idle,
                                audioLevel = 0f,
                                error = null,
                                durationWarning = null,
                                provisionalRange = null,
                                // The server ended a live recording and its text stays: a kept stop.
                                keptRecordings = stateFlow.value.keptRecordings + 1,
                            )
                    }
                    backgroundSession === session -> {
                        backgroundSession = null
                        val reason = session.metrics.stoppedBy ?: VoiceDictationStopReason.Button
                        val finishingMs = session.metrics.stopRequestedAtMs?.let { (completedAt - it).coerceAtLeast(0L) }
                        summary =
                            session.metrics.buildSummary(
                                stoppedBy = reason,
                                finishingMs = finishingMs,
                                errorCode = null,
                                nowMs = completedAt,
                            )
                        timing = session.timingSnapshotLocked()
                        stateFlow.value =
                            stateFlow.value.copy(
                                hasBackgroundDrain = false,
                                provisionalRange = if (activeSession == null) null else stateFlow.value.provisionalRange,
                            )
                    }
                }
                session.emittedSummary = summary
                session.deferredTiming = timing
                session.releaseRetentionLocked()
                Triple(collectHelperJobsLocked(session), session.runJob, session.connection != null)
            }
        // A session handed to its fallback upload reports once that upload settles.
        if (!synchronized(stateLock) { session.deferTelemetry }) {
            emitSessionTelemetrySafely(session.owner.serverId, summary, timing)
        }
        // Store pending outcome for submit/clear/re-record tracking without exposing the feedback
        // prompt while the user is still reviewing or editing the dictated draft.
        captureSessionOutcome(session, sentBeforeRefineDone = false)
        val (helperJobs, runJob, hasConnection) = termination
        session.liveAudioChannel.close()
        helperJobs.forEach { it.cancel() }
        if (!hasConnection) {
            runJob?.cancel()
        }
        scheduleCleanup(
            session = session,
            runJob = runJob,
            cancelRunJobAfterClose = hasConnection,
            trackRecorderCleanup = !session.recorderReleased.isCompleted,
        )
    }

    private fun failSession(
        session: Session,
        error: VoiceDictationV2Error,
        closeReason: String = VOICE_DICTATION_CLOSE_REASON_ERROR,
    ) {
        var summary: VoiceDictationSessionSummary? = null
        var timing = SessionTimingSnapshot()
        val failedAt = nowMillis()
        val termination =
            synchronized(stateLock) {
                if (session.aborted) return
                session.recordCloseReasonLocked(closeReason)
                session.aborted = true
                val wasActive = activeSession === session
                val wasBackground = backgroundSession === session
                val wasReady = session.transportReady
                if (wasActive) {
                    activeSession = null
                    session.metrics.freezeStop(VoiceDictationStopReason.Error, failedAt)
                    summary =
                        session.metrics.buildSummary(
                            stoppedBy = VoiceDictationStopReason.Error,
                            finishingMs = null,
                            errorCode = voiceDictationSessionErrorCode(error),
                            nowMs = failedAt,
                        )
                    timing = session.timingSnapshotLocked()
                    stateFlow.value =
                        applyErrorToStateLocked(
                            base =
                                stateFlow.value.copy(
                                    phase = VoiceDictationV2Phase.Idle,
                                    audioLevel = 0f,
                                    durationWarning = null,
                                    provisionalRange = null,
                                ),
                            error = error,
                            surfaceErrorBanner = true,
                        )
                } else if (wasBackground) {
                    backgroundSession = null
                    summary =
                        if (!wasReady) {
                            session.metrics.buildSummary(
                                stoppedBy = VoiceDictationStopReason.Error,
                                finishingMs = null,
                                errorCode = voiceDictationSessionErrorCode(error),
                                nowMs = failedAt,
                            )
                        } else {
                            val reason = session.metrics.stoppedBy ?: VoiceDictationStopReason.Button
                            val finishingMs = session.metrics.stopRequestedAtMs?.let { (failedAt - it).coerceAtLeast(0L) }
                            session.metrics.buildSummary(
                                stoppedBy = reason,
                                finishingMs = finishingMs,
                                errorCode = null,
                                nowMs = failedAt,
                            )
                        }
                    timing = session.timingSnapshotLocked()
                    val surfaceBanner = !wasReady && activeSession == null
                    stateFlow.value =
                        applyErrorToStateLocked(
                            base =
                                stateFlow.value.copy(
                                    hasBackgroundDrain = false,
                                    provisionalRange = if (activeSession == null) null else stateFlow.value.provisionalRange,
                                ),
                            error = error,
                            surfaceErrorBanner = surfaceBanner,
                        )
                }
                session.releaseRetentionLocked()
                Triple(collectHelperJobsLocked(session), session.runJob, session.connection != null)
            }
        emitSessionTelemetrySafely(session.owner.serverId, summary, timing)
        val (helperJobs, runJob, hasConnection) = termination
        session.liveAudioChannel.close()
        helperJobs.forEach { it.cancel() }
        if (!hasConnection) {
            runJob?.cancel()
        }
        scheduleCleanup(
            session = session,
            runJob = runJob,
            cancelRunJobAfterClose = hasConnection,
            trackRecorderCleanup = !session.recorderReleased.isCompleted,
        )
    }

    private fun captureSessionOutcome(
        session: Session,
        sentBeforeRefineDone: Boolean,
    ): VoiceDictationFeedbackTarget? {
        val input =
            synchronized(stateLock) {
                val sid = session.sessionId ?: return null
                val hasSpokenContent =
                    session.span.hasAppliedText ||
                        session.transcriptCapture.v2LastRawText.isNotBlank() ||
                        !session.transcriptCapture.v2LastRefinedText.isNullOrBlank()
                if (!hasSpokenContent) return null
                VoiceDictationOutcomeCaptureInput(
                    serverId = session.owner.serverId,
                    sessionId = sid,
                    composerText = session.span.lastComposerText,
                    transcript = session.transcriptCapture,
                    startedAtMs = session.startedAtMs,
                    connectedAtMs = session.connectedAtMs,
                    firstPartialAtMs = session.firstPartialAtMs,
                    sentBeforeRefineDone = sentBeforeRefineDone,
                    usedFallback = session.usedFallback,
                )
            }
        return outcomeTracker.capture(input)
    }

    private fun applyErrorToStateLocked(
        base: VoiceDictationV2State,
        error: VoiceDictationV2Error,
        surfaceErrorBanner: Boolean,
    ): VoiceDictationV2State {
        val quotaExceededResetsAtIso: String? =
            when {
                error is VoiceDictationV2Error.PermitRefused && error.failure is VoiceDictationV2PermitFailure.QuotaExceeded ->
                    error.failure.resetsAtIso ?: base.quota?.resetsAtIso
                error is VoiceDictationV2Error.StreamError && error.code == VoiceDictationV2ErrorCode.QuotaExceeded ->
                    base.quota?.resetsAtIso
                else -> null
            }
        val isQuotaExceeded =
            (error is VoiceDictationV2Error.PermitRefused && error.failure is VoiceDictationV2PermitFailure.QuotaExceeded) ||
                (error is VoiceDictationV2Error.StreamError && error.code == VoiceDictationV2ErrorCode.QuotaExceeded)

        val nextQuota =
            if (isQuotaExceeded) {
                base.quota?.copy(remainingSeconds = 0)
            } else {
                base.quota
            }
        val nextExhaustedResetsAtEpochMs =
            if (isQuotaExceeded) {
                quotaExceededResetsAtIso?.let { iso ->
                    runCatching { Instant.parse(iso).toEpochMilliseconds() }.getOrNull()
                } ?: base.quota?.resetsAtEpochMs
            } else {
                base.quotaExhaustedResetsAtEpochMs
            }

        return base.copy(
            quota = nextQuota,
            quotaWarning = if (isQuotaExceeded) VoiceDictationQuotaWarningLevel.None else base.quotaWarning,
            error = if (surfaceErrorBanner) error else base.error,
            quotaExhausted = if (isQuotaExceeded) true else base.quotaExhausted,
            quotaExhaustedResetsAtIso = if (isQuotaExceeded) quotaExceededResetsAtIso else base.quotaExhaustedResetsAtIso,
            quotaExhaustedResetsAtEpochMs = nextExhaustedResetsAtEpochMs,
        )
    }

    private fun abortAllSessionsLocked(
        resetState: Boolean,
        clearQuotaAndOwner: Boolean = false,
        nextOwner: VoiceDictationV2Owner? = null,
        closeReason: String = VOICE_DICTATION_CLOSE_REASON_USER_CANCEL,
        activeStopReason: VoiceDictationStopReason = VoiceDictationStopReason.Reset,
        onBeforeAbortActiveLocked: ((Session) -> VoiceDictationComposerUpdate?)? = null,
    ): Job? {
        val sessionsToClean = mutableListOf<Triple<Session, Job?, Boolean>>()
        val helperJobsToCancel = mutableListOf<Job>()
        val immediateRunJobsToCancel = mutableListOf<Job>()
        val telemetryToEmit = mutableListOf<Triple<String, VoiceDictationSessionSummary, SessionTimingSnapshot>>()
        var existingRecorderCleanup: Job? = null

        synchronized(stateLock) {
            val abortAt = if (activeSession != null || backgroundSession != null) nowMillis() else 0L
            var discardUpdate: VoiceDictationComposerUpdate? = null
            val active = activeSession
            if (active != null) {
                if (!active.aborted) {
                    if (onBeforeAbortActiveLocked != null) {
                        discardUpdate = onBeforeAbortActiveLocked(active)
                    }
                    markFallbackAbortedLocked(active, closeReason)
                    active.metrics.freezeStop(activeStopReason, abortAt)
                    active.metrics.buildSummary(
                        stoppedBy = activeStopReason,
                        finishingMs = null,
                        errorCode = null,
                        nowMs = abortAt,
                    )?.let { summary ->
                        telemetryToEmit += Triple(active.owner.serverId, summary, active.timingSnapshotLocked())
                    }
                }
                active.recordCloseReasonLocked(closeReason)
                active.aborted = true
                active.releaseRetentionLocked()
                activeSession = null
                helperJobsToCancel += collectHelperJobsLocked(active)
                val hasConn = active.connection != null
                if (!hasConn) {
                    active.runJob?.let { immediateRunJobsToCancel += it }
                }
                sessionsToClean += Triple(active, active.runJob, hasConn)
            }
            val bg = backgroundSession
            if (bg != null) {
                if (!bg.aborted) {
                    markFallbackAbortedLocked(bg, closeReason)
                    val bgReason = bg.metrics.stoppedBy ?: VoiceDictationStopReason.Button
                    val bgFinishingMs = bg.metrics.stopRequestedAtMs?.let { (abortAt - it).coerceAtLeast(0L) }
                    bg.metrics.buildSummary(
                        stoppedBy = bgReason,
                        finishingMs = bgFinishingMs,
                        errorCode = null,
                        nowMs = abortAt,
                    )?.let { summary ->
                        telemetryToEmit += Triple(bg.owner.serverId, summary, bg.timingSnapshotLocked())
                    }
                }
                bg.recordCloseReasonLocked(closeReason)
                bg.aborted = true
                bg.releaseRetentionLocked()
                backgroundSession = null
                helperJobsToCancel += collectHelperJobsLocked(bg)
                val hasConn = bg.connection != null
                if (!hasConn) {
                    bg.runJob?.let { immediateRunJobsToCancel += it }
                }
                sessionsToClean += Triple(bg, bg.runJob, hasConn)
            }

            if (resetState) {
                stateFlow.value =
                    if (clearQuotaAndOwner) {
                        VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle, owner = nextOwner)
                    } else {
                        stateFlow.value.copy(
                            phase = VoiceDictationV2Phase.Idle,
                            audioLevel = 0f,
                            error = null,
                            durationWarning = null,
                            lastUpdate = discardUpdate ?: stateFlow.value.lastUpdate,
                            hasBackgroundDrain = false,
                            awaitingSubmitFinal = false,
                            provisionalRange = null,
                        )
                    }
            } else if (
                stateFlow.value.awaitingSubmitFinal ||
                stateFlow.value.hasBackgroundDrain ||
                stateFlow.value.provisionalRange != null
            ) {
                stateFlow.value =
                    stateFlow.value.copy(
                        hasBackgroundDrain = false,
                        awaitingSubmitFinal = false,
                        provisionalRange = null,
                    )
            }
            // Pending fallbacks outlive the sessions aborted here (until cleared on their own).
            publishFallbackUiLocked()
            existingRecorderCleanup = pendingRecorderCleanupJob
        }

        telemetryToEmit.forEach { (serverId, summary, timing) ->
            emitSessionTelemetrySafely(serverId, summary, timing)
        }
        if (sessionsToClean.isEmpty()) {
            return existingRecorderCleanup
        }
        sessionsToClean.forEach { (session, _, _) -> session.liveAudioChannel.close() }
        helperJobsToCancel.forEach { it.cancel() }
        immediateRunJobsToCancel.forEach { it.cancel() }

        var lastRecorderCleanup: Job? = existingRecorderCleanup
        sessionsToClean.forEach { (session, runJob, hasConnection) ->
            val needsRecorderWait = !session.recorderReleased.isCompleted
            val cleanup =
                scheduleCleanup(
                    session = session,
                    runJob = runJob,
                    cancelRunJobAfterClose = hasConnection,
                    trackRecorderCleanup = needsRecorderWait,
                )
            if (needsRecorderWait) {
                lastRecorderCleanup = cleanup
            }
        }
        return lastRecorderCleanup
    }

    private suspend fun requestPermitSafely(
        session: Session,
        draftBefore: String?,
        draftAfter: String?,
        contactHints: List<String>?,
    ): VoiceDictationV2PermitOutcome {
        val startedAt = nowMillis()
        synchronized(stateLock) {
            if (session.permitStartedAtMs == null) {
                session.permitStartedAtMs = startedAt
            }
        }
        val outcome =
            try {
                permitApi.requestPermit(
                    serverId = session.owner.serverId,
                    language = session.language,
                    channelId = session.owner.channelId,
                    draftBefore = draftBefore,
                    draftAfter = draftAfter,
                    contactHints = contactHints,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                VoiceDictationV2PermitOutcome.Refused(
                    VoiceDictationV2PermitFailure.Failed(
                        code = "voice_dictation_network_error",
                        serverMessage = error.message,
                    ),
                )
            }
        val finishedAt = nowMillis()
        synchronized(stateLock) {
            if (session.permitFinishedAtMs == null) {
                session.permitFinishedAtMs = finishedAt
            }
            if (outcome is VoiceDictationV2PermitOutcome.Issued && outcome.usedCallerContextFallback) {
                session.callerContextFallback = true
            }
        }
        return outcome
    }

    private fun emitImmediateStartFailureTelemetry(
        serverId: String,
        mode: VoiceDictationSessionMode,
        startedAtMs: Long,
        errorCode: VoiceDictationSessionErrorCode,
    ) {
        val metrics = VoiceDictationSessionMetrics(mode = mode, startedAtMs = startedAtMs)
        metrics.freezeStop(stoppedBy = VoiceDictationStopReason.Error, stopAtMs = startedAtMs)
        val summary =
            metrics.buildSummary(
                stoppedBy = VoiceDictationStopReason.Error,
                finishingMs = null,
                errorCode = errorCode,
                nowMs = startedAtMs,
            )
        emitSessionTelemetrySafely(serverId, summary)
    }

    private fun emitSessionTelemetrySafely(
        serverId: String,
        summary: VoiceDictationSessionSummary?,
        timing: SessionTimingSnapshot = SessionTimingSnapshot(),
    ) {
        if (summary == null) return
        val enrichedSummary =
            summary.copy(
                permitMs = summary.permitMs ?: timing.permitMs,
                wsConnectMs = summary.wsConnectMs ?: timing.wsConnectMs,
            )
        runCatching {
            onDiagnosticLog(
                VOICE_DICTATION_DIAGNOSTIC_LOG_TAG,
                formatVoiceDictationSessionTimingLog(summary = enrichedSummary, timing = timing),
            )
        }
        val callback = onSessionTelemetry ?: return
        runCatching {
            callback(serverId, enrichedSummary)
        }
    }

    private fun formatVoiceDictationSessionTimingLog(
        summary: VoiceDictationSessionSummary,
        timing: SessionTimingSnapshot,
    ): String =
        buildString {
            append("voice_dictation_session_timing")
            append(" mode=").append(summary.mode.wire)
            append(" stoppedBy=").append(summary.stoppedBy.wire)
            append(" durationMs=").append(summary.durationMs.coerceAtLeast(0L))
            append(" micStartMs=").append(summary.micStartMs?.coerceAtLeast(0L)?.toString() ?: "none")
            append(" permitMs=").append(timing.permitMs?.coerceAtLeast(0L)?.toString() ?: "none")
            append(" wsConnectMs=").append(timing.wsConnectMs?.coerceAtLeast(0L)?.toString() ?: "none")
            append(" readyWaitMs=").append(timing.readyWaitMs?.coerceAtLeast(0L)?.toString() ?: "none")
            append(" connectMs=").append(summary.connectMs?.coerceAtLeast(0L)?.toString() ?: "none")
            append(" firstPartialMs=").append(summary.firstPartialMs?.coerceAtLeast(0L)?.toString() ?: "none")
            append(" finishingMs=").append(summary.finishingMs?.coerceAtLeast(0L)?.toString() ?: "none")
            append(" parallelPermit=").append(timing.parallelPermit)
            append(" callerContextFallback=").append(timing.callerContextFallback)
            append(" preReadyQueued=").append(summary.preReadyChunksQueued.coerceAtLeast(0))
            append(" preReadySent=").append(summary.preReadyChunksSent.coerceAtLeast(0))
            append(" streamSource=").append(sanitizeVoiceStreamUrlSource(summary.streamUrlSource) ?: VOICE_STREAM_URL_SOURCE_UNKNOWN)
            append(" usedFallback=").append(summary.usedFallback)
            append(" codec=").append(summary.audioCodec.wire)
            append(" wireBytes=").append(summary.wireAudioBytes.coerceAtLeast(0L))
            append(" pcmBytes=").append(summary.pcmAudioBytes.coerceAtLeast(0L))
            append(" codecFallback=").append(summary.codecFallback?.wire ?: "none")
            append(" errorCode=").append(summary.errorCode?.wire ?: "none")
        }

    private companion object {
        const val VOICE_DICTATION_DIAGNOSTIC_LOG_TAG: String = "RaftVoiceDictation"
    }

    private fun collectHelperJobsLocked(session: Session): List<Job> =
        listOfNotNull(
            session.drainTimeoutJob,
            session.stopJob,
            session.senderJob,
            session.handshakeTimeoutJob,
            session.durationWarningJob,
        )

    private fun scheduleCleanup(
        session: Session,
        runJob: Job?,
        cancelRunJobAfterClose: Boolean,
        trackRecorderCleanup: Boolean,
    ): Job {
        val cleanupJob =
            scope.launch {
                withContext(NonCancellable) {
                    session.stopRecorderOnce()
                    // Flush WebSocket close(1000, reason) BEFORE cancelling runJob so the reader
                    // loop and Ktor session complete normal close instead of aborting with 1011.
                    session.closeConnectionOnce()
                    if (cancelRunJobAfterClose) {
                        runJob?.cancel()
                    }
                    runCatching { runJob?.join() }
                    session.cleanupResources()
                }
            }
        if (cancelRunJobAfterClose && cleanupJob.isCancelled) {
            // Fallback when `scope` itself was already cancelled: cancel runJob so its
            // NonCancellable finally block still flushes close(1000, reason).
            runJob?.cancel()
        }
        if (trackRecorderCleanup) {
            synchronized(stateLock) {
                pendingRecorderCleanupJob = cleanupJob
            }
        }
        return cleanupJob
    }
}
