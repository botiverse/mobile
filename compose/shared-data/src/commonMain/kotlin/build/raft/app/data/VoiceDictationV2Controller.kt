package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.raftLogInfo
import build.raft.dictation.core.DICTATION_CLOSE_REASON_CODEC_FALLBACK
import build.raft.dictation.core.DICTATION_CLOSE_REASON_CONNECT_TIMEOUT
import build.raft.dictation.core.DICTATION_CLOSE_REASON_DONE
import build.raft.dictation.core.DICTATION_CLOSE_REASON_DRAIN_TIMEOUT
import build.raft.dictation.core.DICTATION_CLOSE_REASON_ERROR
import build.raft.dictation.core.DICTATION_CLOSE_REASON_FALLBACK
import build.raft.dictation.core.DICTATION_CLOSE_REASON_OWNER_CHANGED
import build.raft.dictation.core.DICTATION_CLOSE_REASON_PRE_READY_OVERFLOW
import build.raft.dictation.core.DICTATION_CLOSE_REASON_SUBMIT
import build.raft.dictation.core.DICTATION_CLOSE_REASON_SUPERSEDED
import build.raft.dictation.core.DICTATION_CLOSE_REASON_USER_CANCEL
import build.raft.dictation.core.DICTATION_DEFAULT_AUDIO_STALL_MS
import build.raft.dictation.core.DICTATION_DEFAULT_DEAD_MIC_SILENCE_MS
import build.raft.dictation.core.DICTATION_DEFAULT_DURATION_WARNING_THRESHOLD_SECONDS
import build.raft.dictation.core.DICTATION_DEFAULT_MIN_RECORDING_MS
import build.raft.dictation.core.DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS
import build.raft.dictation.core.DICTATION_DEFAULT_STOP_POST_ROLL_MS
import build.raft.dictation.core.DICTATION_MAX_PRE_READY_CHUNKS
import build.raft.dictation.core.DICTATION_RESUME_DEFAULT_BUDGET_MS
import build.raft.dictation.core.DICTATION_RESUME_DEFAULT_MAX_BUFFER_MS
import build.raft.dictation.core.DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS
import build.raft.dictation.core.DictationApplyResult
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationCaptureProfile
import build.raft.dictation.core.DictationClock
import build.raft.dictation.core.DictationConfig
import build.raft.dictation.core.DictationDeps
import build.raft.dictation.core.DictationDurationCapReason
import build.raft.dictation.core.DictationDurationWarning
import build.raft.dictation.core.DictationEngine
import build.raft.dictation.core.DictationEvent
import build.raft.dictation.core.DictationOpusEncoderFactory
import build.raft.dictation.core.DictationPhase
import build.raft.dictation.core.DictationResumeState
import build.raft.dictation.core.DictationReusablePool
import build.raft.dictation.core.DictationSessionKey
import build.raft.dictation.core.DictationStartContext
import build.raft.dictation.core.DictationStartRequest
import build.raft.dictation.core.DictationTranscript
import build.raft.dictation.core.DictationTranscriptSink
import build.raft.dictation.core.DictationTranscriptSource
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Composer streaming voice dictation — thin-client protocol v2 controller facade, audio recorder seam,
// and composer span helper (`#wg-mobile-sync:#334`).
// Protocol & weak-network state machine live in `:dictation-core` ([DictationEngine]); this file keeps
// composer span writes, outcome tracking, feedback throttling, quota-exhausted UI state, and telemetry
// dispatch. A frozen copy of the pre-refactor controller ([LegacyVoiceDictationV2Controller]) stays
// available behind `mobile_dictation_core_legacy_v0` (default OFF) for one release until PR3.

/** Default bounded wait after sending `stop` (slightly above holt-live's 10 s v2 stop timeout). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS: Long = DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS

/** Default post-roll capture window after `stop()` before stopping the mic (captures release-tail / Bluetooth latency). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_STOP_POST_ROLL_MS: Long = DICTATION_DEFAULT_STOP_POST_ROLL_MS

/** Strict fail-closed pre-ready PCM chunk cap (100 * 100 ms = 10 s; mirrors web MAX_PRE_READY_CHUNKS). */
@RaftCoreInternalApi
const val VOICE_DICTATION_MAX_PRE_READY_CHUNKS: Int = DICTATION_MAX_PRE_READY_CHUNKS

/** Default composer Send wait before dispatching visible text (0 ms; WYSIWYG instant submit). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_SUBMIT_FINAL_WAIT_MS: Long = 0L

/** Hard upper bound (ms) for conditional submit-flush short wait before forcing send (`#wg-live:#71`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS: Long = DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS

/** Default leading all-zero audio duration (ms) before stopping with [VoiceDictationV2Error.MicrophoneSilent] (`slock#17797`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_DEAD_MIC_SILENCE_MS: Long = DICTATION_DEFAULT_DEAD_MIC_SILENCE_MS

/** Default mid-session zero-PCM-callback stall duration (ms) before graceful `audio_stall` stop (`#wg-live:#95`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_AUDIO_STALL_MS: Long = DICTATION_DEFAULT_AUDIO_STALL_MS

/** Default minimum recording duration (ms) below which a textless tap stop is silently ignored (`slock#17797`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_MIN_RECORDING_MS: Long = DICTATION_DEFAULT_MIN_RECORDING_MS

/** Default final-seconds countdown window before session or daily quota cap (`slock#17797`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_DEFAULT_DURATION_WARNING_THRESHOLD_SECONDS: Int = DICTATION_DEFAULT_DURATION_WARNING_THRESHOLD_SECONDS

/** Explicit short ASCII RFC 6455 close reasons sent with `NORMAL_CLOSURE` (1000) across the dictation lifecycle. */
@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_DONE: String = DICTATION_CLOSE_REASON_DONE

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_USER_CANCEL: String = DICTATION_CLOSE_REASON_USER_CANCEL

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_OWNER_CHANGED: String = DICTATION_CLOSE_REASON_OWNER_CHANGED

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_DRAIN_TIMEOUT: String = DICTATION_CLOSE_REASON_DRAIN_TIMEOUT

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_PRE_READY_OVERFLOW: String = DICTATION_CLOSE_REASON_PRE_READY_OVERFLOW

/** Close reason when an Opus attempt is dropped to redial the same host with PCM16 (`#wg-live:#39`). */
@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_CODEC_FALLBACK: String = DICTATION_CLOSE_REASON_CODEC_FALLBACK

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_SUBMIT: String = DICTATION_CLOSE_REASON_SUBMIT

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_SUPERSEDED: String = DICTATION_CLOSE_REASON_SUPERSEDED

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_ERROR: String = DICTATION_CLOSE_REASON_ERROR

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_FALLBACK: String = DICTATION_CLOSE_REASON_FALLBACK

@RaftCoreInternalApi
const val VOICE_DICTATION_CLOSE_REASON_CONNECT_TIMEOUT: String = DICTATION_CLOSE_REASON_CONNECT_TIMEOUT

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

    private var selectedText: String = baseText.substring(start, end)
    private var prefix: String = baseText.substring(0, start)
    private var suffix: String = baseText.substring(end)
    private var lastLeadingJoinLen: Int = 0
    private var lastTrailingJoinLen: Int = 0
    private var lastServerText: String = ""
    private var lastServerStableLen: Int = 0
    private var lastSelectionStart: Int = end
    private var lastSelectionEnd: Int = end
    private var hasCustomSelection: Boolean = false
    private val bufferedImeSnapshots: ArrayDeque<VoiceDictationDetachedSnapshot> = ArrayDeque()

    var imeComposing: Boolean = false
        private set

    var frozenServerText: String = ""
        private set

    var userEdited: Boolean = false
        private set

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

    fun markStopping() {
        stopping = true
        if (ignoreSubsequentText) {
            lastProvisionalRange = null
        }
    }

    /**
     * Reconciles a manual user edit to the composer (`#wg-mobile-sync:#641`, `#triage:#1047`,
     * `botiverse/slock#20307`):
     * - Post-stop (`stopping == true`) or opaque composer reset (`currentComposerText == null`):
     *   latches `ignoreSubsequentText = true` so late refines / fallbacks never overwrite user text.
     * - Active recording (`stopping == false`, non-null [currentComposerText]):
     *   - Edit strictly after `spanEnd`: keeps the span intact and updates [suffix].
     *   - Edit strictly before `spanStart` (or before leading boundary space): shifts [prefix] and
     *     [lastProvisionalRange] without detaching.
     *   - Edit inside `[spanStart, spanEnd)` (including clearing the composer): freezes
     *     [lastServerText] into [frozenServerText] and re-anchors the span so subsequent speech
     *     appends cleanly after the user's edits without overwriting or resurrecting edited text.
     */
    fun onUserEditedComposer(
        currentComposerText: String? = null,
        selectionStart: Int? = null,
        selectionEnd: Int? = null,
    ) {
        if (currentComposerText != null && currentComposerText == lastComposerText) {
            return
        }
        if (stopping || currentComposerText == null) {
            ignoreSubsequentText = true
            lastProvisionalRange = null
            return
        }
        val prev = lastComposerText
        val inferredCaret =
            if (selectionStart == null && selectionEnd == null) {
                val diff = voiceDictationMinimalDiff(prev, currentComposerText)
                (diff.replaceStart + diff.insertedText.length).coerceIn(0, currentComposerText.length)
            } else {
                null
            }
        val selStart = (selectionStart ?: inferredCaret ?: currentComposerText.length).coerceIn(0, currentComposerText.length)
        val selEnd = (selectionEnd ?: selStart).coerceIn(selStart, currentComposerText.length)
        userEdited = true

        fun recordSelection(nextText: String) {
            lastSelectionStart = selStart
            lastSelectionEnd = selEnd
            val nextSpanEnd = (nextText.length - suffix.length).coerceIn(prefix.length, nextText.length)
            hasCustomSelection = !(selStart == nextSpanEnd && selEnd == nextSpanEnd)
        }

        // Before any text has been written into the current span: re-anchor cleanly without dropping frozenServerText.
        if (!hasAppliedText) {
            prefix = currentComposerText.substring(0, selStart)
            suffix = currentComposerText.substring(selEnd)
            selectedText = if (frozenServerText.isEmpty()) currentComposerText.substring(selStart, selEnd) else ""
            lastLeadingJoinLen = 0
            lastTrailingJoinLen = 0
            lastComposerText = currentComposerText
            lastProvisionalRange = null
            recordSelection(currentComposerText)
            return
        }

        val spanStart = prefix.length
        val spanEnd = (prev.length - suffix.length).coerceIn(spanStart, prev.length)

        // Already detached with no new words rendered yet: keep the insertion point at the end of user's edits.
        if (spanStart == spanEnd && lastText.isEmpty()) {
            val (preserved, oldSuffix) = voiceDictationIsSuffixPreserved(prev, currentComposerText, spanStart, spanEnd, selEnd)
            val nextStart = if (preserved) currentComposerText.length - oldSuffix.length else selStart
            val nextEnd = if (preserved) nextStart else selEnd
            prefix = currentComposerText.substring(0, nextStart)
            suffix = currentComposerText.substring(nextEnd)
            selectedText = ""
            lastLeadingJoinLen = 0
            lastTrailingJoinLen = 0
            lastProvisionalRange = null
            lastComposerText = currentComposerText
            recordSelection(currentComposerText)
            return
        }

        // Edit strictly after `spanEnd`: `[0, spanEnd)` stayed completely intact.
        if (
            spanEnd <= prev.length &&
            spanEnd <= currentComposerText.length &&
            currentComposerText.substring(0, spanEnd) == prev.substring(0, spanEnd)
        ) {
            suffix = currentComposerText.substring(spanEnd)
            lastComposerText = currentComposerText
            recordSelection(currentComposerText)
            return
        }

        // Edit strictly before the dictated span: shift `[spanStart, spanEnd)` along with the intact span + suffix.
        val diffLen = currentComposerText.length - prev.length
        val shiftedStart = spanStart + diffLen
        val shiftedEnd = spanEnd + diffLen
        if (
            shiftedStart >= 0 &&
            shiftedEnd <= currentComposerText.length &&
            currentComposerText.substring(shiftedStart) == prev.substring(spanStart)
        ) {
            prefix = currentComposerText.substring(0, shiftedStart)
            lastProvisionalRange =
                lastProvisionalRange?.let {
                    VoiceDictationTextRange(
                        start = (it.start + diffLen).coerceAtLeast(0),
                        endExclusive = (it.endExclusive + diffLen).coerceAtLeast(0),
                    )
                }
            lastComposerText = currentComposerText
            recordSelection(currentComposerText)
            return
        }
        if (lastLeadingJoinLen > 0) {
            val contentStart = minOf(spanEnd, spanStart + lastLeadingJoinLen)
            val shiftedContentStart = contentStart + diffLen
            if (
                shiftedContentStart >= 0 &&
                shiftedEnd <= currentComposerText.length &&
                currentComposerText.substring(shiftedContentStart) == prev.substring(contentStart)
            ) {
                prefix = currentComposerText.substring(0, shiftedContentStart)
                lastLeadingJoinLen = 0
                lastProvisionalRange =
                    lastProvisionalRange?.let {
                        VoiceDictationTextRange(
                            start = (it.start + diffLen).coerceAtLeast(0),
                            endExclusive = (it.endExclusive + diffLen).coerceAtLeast(0),
                        )
                    }
                lastComposerText = currentComposerText
                recordSelection(currentComposerText)
                return
            }
        }

        // Edit modified or deleted inside `[spanStart, spanEnd)` (including clearing the composer):
        // freeze everything already handed over to the user and continue appending new speech after the edited span.
        val (preserved, oldSuffix) = voiceDictationIsSuffixPreserved(prev, currentComposerText, spanStart, spanEnd, selEnd)
        val nextStart = if (preserved) currentComposerText.length - oldSuffix.length else selStart
        val nextEnd = if (preserved) nextStart else selEnd
        frozenServerText = lastServerText
        prefix = currentComposerText.substring(0, nextStart)
        suffix = currentComposerText.substring(nextEnd)
        selectedText = ""
        lastLeadingJoinLen = 0
        lastTrailingJoinLen = 0
        lastText = ""
        lastStableLen = 0
        lastRefined = false
        lastProvisionalRange = null
        lastComposerText = currentComposerText
        recordSelection(currentComposerText)
    }

    /**
     * Tracks IME composition (e.g. Chinese Pinyin) during active recording (`slock#20307`): while
     * [composing] is true, incoming server snapshots queue without mutating the span; when IME
     * commits (`composing == false`), queued snapshots replay in order and return the final update.
     */
    fun onImeCompositionChanged(composing: Boolean): VoiceDictationComposerUpdate? {
        if (composing) {
            imeComposing = true
            return null
        }
        imeComposing = false
        if (ignoreSubsequentText || bufferedImeSnapshots.isEmpty()) {
            bufferedImeSnapshots.clear()
            return null
        }
        val queued = bufferedImeSnapshots.toList()
        bufferedImeSnapshots.clear()
        var lastUpdate: VoiceDictationComposerUpdate? = null
        for (snap in queued) {
            val applied = applyText(text = snap.text, stableLen = snap.stableLen, refined = snap.refined)
            if (applied != null) lastUpdate = applied
        }
        return lastUpdate
    }

    /** Strips any frozen pre-edit prefix from an HTTP fallback transcript (`slock#20307`). */
    fun stripDetachedFallbackPrefix(fallbackText: String): String {
        if (frozenServerText.isEmpty()) return fallbackText
        val spanStart = prefix.length
        val spanEnd = (lastComposerText.length - suffix.length).coerceIn(spanStart, lastComposerText.length)
        val probe =
            VoiceDictationDetachedMutableState(
                frozenServerText = frozenServerText,
                lastSnapshotText = lastText,
                lastStableLen = lastStableLen,
                lastLeadingJoinLen = lastLeadingJoinLen,
                lastTrailingJoinLen = lastTrailingJoinLen,
                stopping = stopping,
                spanStart = spanStart,
                spanEnd = spanEnd,
            )
        return when (
            val extracted =
                voiceDictationExtractDetachedSnapshot(
                    state = probe,
                    normalizedText = fallbackText,
                    normalizedStableLen = fallbackText.length,
                    refined = true,
                )
        ) {
            is VoiceDictationDetachedExtractResult.Apply -> extracted.snapshot.text
            VoiceDictationDetachedExtractResult.Noop -> ""
        }
    }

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
            old.length - commonTail <= spanStart -> {
                val shift = composerText.length - old.length
                prefix = composerText.substring(0, spanStart + shift)
                lastProvisionalRange =
                    lastProvisionalRange?.let { VoiceDictationTextRange(start = it.start + shift, endExclusive = it.endExclusive + shift) }
            }
            common >= spanEnd -> suffix = composerText.substring(spanEnd)
            else -> {
                ignoreSubsequentText = true
                lastProvisionalRange = null
                return
            }
        }
        lastComposerText = composerText
    }

    fun applyFrame(frame: VoiceDictationV2ServerFrame.Text): VoiceDictationComposerUpdate? =
        applyText(text = frame.text, stableLen = frame.stableLen, refined = frame.refined)

    fun applyText(
        text: String,
        stableLen: Int = text.length,
        refined: Boolean = false,
    ): VoiceDictationComposerUpdate? {
        if (ignoreSubsequentText) return null
        val rawStableLen = stableLen.coerceIn(0, text.length)
        if (imeComposing) {
            val snap = VoiceDictationDetachedSnapshot(text = text, stableLen = rawStableLen, refined = refined)
            val last = bufferedImeSnapshots.lastOrNull()
            if (!refined && last != null && !last.refined) {
                bufferedImeSnapshots.removeLast()
            } else if (bufferedImeSnapshots.size >= 64) {
                bufferedImeSnapshots.removeLast()
            }
            bufferedImeSnapshots.addLast(snap)
            return null
        }
        var effectiveText = text
        var effectiveStableLen = rawStableLen
        var effectiveRefined = refined
        if (frozenServerText.isNotEmpty()) {
            val curSpanStart = prefix.length
            val curSpanEnd = (lastComposerText.length - suffix.length).coerceIn(curSpanStart, lastComposerText.length)
            val detachState =
                VoiceDictationDetachedMutableState(
                    frozenServerText = frozenServerText,
                    lastSnapshotText = lastText,
                    lastStableLen = lastStableLen,
                    lastLeadingJoinLen = lastLeadingJoinLen,
                    lastTrailingJoinLen = lastTrailingJoinLen,
                    stopping = stopping,
                    spanStart = curSpanStart,
                    spanEnd = curSpanEnd,
                )
            val extracted =
                voiceDictationExtractDetachedSnapshot(
                    state = detachState,
                    normalizedText = text,
                    normalizedStableLen = rawStableLen,
                    refined = refined,
                )
            frozenServerText = detachState.frozenServerText
            if (detachState.spanStart != curSpanStart) {
                prefix = lastComposerText.substring(0, detachState.spanStart.coerceIn(0, lastComposerText.length))
            }
            lastLeadingJoinLen = detachState.lastLeadingJoinLen
            lastTrailingJoinLen = detachState.lastTrailingJoinLen
            lastText = detachState.lastSnapshotText
            lastStableLen = detachState.lastStableLen
            if (detachState.clearProvisional) {
                lastProvisionalRange = null
            }
            lastServerText = text
            lastServerStableLen = rawStableLen
            when (extracted) {
                VoiceDictationDetachedExtractResult.Noop -> return null
                is VoiceDictationDetachedExtractResult.Apply -> {
                    effectiveText = extracted.snapshot.text
                    effectiveStableLen = extracted.snapshot.stableLen
                    effectiveRefined = extracted.snapshot.refined
                }
            }
        } else {
            lastServerText = text
            lastServerStableLen = rawStableLen
        }

        if (!hasAppliedText && effectiveText.isEmpty()) return null
        if (frozenServerText.isNotEmpty() && effectiveText.isEmpty() && lastText.isEmpty()) return null

        return applyResolvedText(
            effectiveText = effectiveText,
            effectiveStableLen = effectiveStableLen,
            effectiveRefined = effectiveRefined,
        )
    }

    /** Commits already-extracted span text directly without re-running detached prefix extraction. */
    private fun applyResolvedText(
        effectiveText: String,
        effectiveStableLen: Int,
        effectiveRefined: Boolean,
    ): VoiceDictationComposerUpdate {
        val oldSpanStart = prefix.length
        val oldSpanEnd = (lastComposerText.length - suffix.length).coerceIn(oldSpanStart, lastComposerText.length)
        val clampedStableLen = effectiveStableLen.coerceIn(0, effectiveText.length)
        val leadingSpace = if (voiceDictationNeedsBoundarySpace(prefix, effectiveText)) " " else ""
        val trailingSpace = if (voiceDictationNeedsBoundarySpace(effectiveText, suffix)) " " else ""
        val inserted = "$leadingSpace$effectiveText$trailingSpace"
        val nextComposerText = "$prefix$inserted$suffix"

        val spanStart = prefix.length
        val textStart = spanStart + leadingSpace.length
        val stableEnd = textStart + clampedStableLen
        val textEnd = textStart + effectiveText.length
        val spanEnd = spanStart + inserted.length
        val provisionalRange =
            if (stableEnd < textEnd) {
                VoiceDictationTextRange(start = stableEnd, endExclusive = textEnd)
            } else {
                null
            }

        val (caretOffset, selectionEndOffset) =
            if (hasCustomSelection) {
                val delta = inserted.length - (oldSpanEnd - oldSpanStart)
                fun mapOffset(pos: Int): Int =
                    when {
                        pos < oldSpanStart -> pos
                        pos >= oldSpanEnd -> pos + delta
                        else -> minOf(pos, textEnd)
                    }
                val nextStart = mapOffset(lastSelectionStart).coerceIn(0, nextComposerText.length)
                val nextEnd = mapOffset(lastSelectionEnd).coerceIn(nextStart, nextComposerText.length)
                lastSelectionStart = nextStart
                lastSelectionEnd = nextEnd
                nextStart to nextEnd
            } else {
                lastSelectionStart = textEnd
                lastSelectionEnd = textEnd
                textEnd to textEnd
            }

        hasAppliedText = true
        lastLeadingJoinLen = leadingSpace.length
        lastTrailingJoinLen = trailingSpace.length
        lastText = effectiveText
        lastStableLen = clampedStableLen
        lastRefined = effectiveRefined
        lastComposerText = nextComposerText
        lastProvisionalRange = provisionalRange

        return VoiceDictationComposerUpdate(
            composerText = nextComposerText,
            spanStart = spanStart,
            spanEnd = spanEnd,
            textStart = textStart,
            stableEnd = stableEnd,
            textEnd = textEnd,
            caretOffset = caretOffset,
            stableLen = clampedStableLen,
            refined = effectiveRefined,
            selectionEndOffset = selectionEndOffset,
            provisionalRange = provisionalRange,
        )
    }

    fun discardProvisional(): VoiceDictationComposerUpdate? {
        if (ignoreSubsequentText || !hasAppliedText || lastProvisionalRange == null) return null
        val stableLen = lastStableLen.coerceIn(0, lastText.length)
        if (stableLen <= 0) {
            hasAppliedText = false
            lastText = ""
            lastStableLen = 0
            lastRefined = false
            lastLeadingJoinLen = 0
            lastTrailingJoinLen = 0
            val keptSelected = if (userEdited) "" else selectedText
            val restored = "$prefix$keptSelected$suffix"
            val restoredStart = prefix.length
            val restoredEnd = restoredStart + keptSelected.length
            lastComposerText = restored
            lastProvisionalRange = null
            lastSelectionStart = restoredStart
            lastSelectionEnd = restoredEnd
            hasCustomSelection = false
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
        return applyResolvedText(
            effectiveText = confirmedPrefix,
            effectiveStableLen = confirmedPrefix.length,
            effectiveRefined = false,
        )
    }
}

/** Foreground lifecycle phase of [VoiceDictationV2Controller]. */
@RaftCoreInternalApi
enum class VoiceDictationV2Phase {
    /** Idle (not capturing mic; a just-stopped session may still be draining in background). */
    Idle,

    /** Mic acquisition in flight (neutral spinner ring, no recording fill or volume halo). */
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
typealias VoiceDictationDurationCapReason = DictationDurationCapReason

/** Remaining-duration countdown notice in the final 60 s before session or daily quota cap (`slock#17797`). */
@RaftCoreInternalApi
typealias VoiceDictationDurationWarning = DictationDurationWarning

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
     * True once the current post-stop background drain has detached from the composer due to a
     * manual user edit (`ignoreSubsequentText == true`), so incoming post-stop transcripts are
     * ignored and [isFinishing] exits immediately without waiting for server `done`
     * (`slock#20444`, `#triage:#1023`).
     */
    val backgroundDrainDetached: Boolean = false,
    /**
     * How many stops this controller kept (drained for text) rather than dropped, including a stop
     * the server makes (the duration cap, or the stream completing while live): an ignored short
     * tap, a stop before the mic came up, a failure and a cancel leave it as it was. The push-to-talk stop
     * haptic follows it (#proj-mobile #467).
     */
    val keptRecordings: Int = 0,
    /** True while a conditional short-wait submit flush (`<= 700 ms`) is in flight before Send dispatches. */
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
    /** True while a whole-utterance `POST /v1/dictate` fallback upload is running (`#wg-live:#42`). */
    val fallbackUploading: Boolean = false,
    /**
     * Lightweight "Retry transcription" entry after an automatic HTTP fallback upload failed; `null`
     * once it succeeded, was dismissed, or its 3-minute retention expired.
     */
    val fallbackRetry: VoiceDictationFallbackRetryState? = null,
    /** True while mid-stream WS disconnect-resume is reconnecting (mic stays alive; `#wg-live:#85`). */
    val reconnecting: Boolean = false,
) {
    val isActive: Boolean
        get() = phase == VoiceDictationV2Phase.Connecting || phase == VoiceDictationV2Phase.Listening

    /** Returns `true` when [provisionalRange] covers non-whitespace uncommitted composing text. */
    fun hasVisibleProvisionalRange(): Boolean {
        val range = provisionalRange ?: return false
        if (range.isEmpty) return false
        val text = lastUpdate?.composerText ?: return true
        return trimVoiceDictationProvisionalRange(text, range) != null
    }

    /**
     * True while a just-stopped dictation session is draining in the background waiting for server
     * `done` (unless detached by a manual user edit, [backgroundDrainDetached]), or while a
     * conditional short-wait submit flush ([awaitingSubmitFinal]) is in flight
     * (`#proj-mobile:#532`, `#wg-live:#71`, `slock#20444`, `#triage:#1023`).
     *
     * Intentionally not gated on [hasVisibleProvisionalRange]: an intermediate settled/refined
     * snapshot clears [provisionalRange] (removing the dashed underline on that sentence) while
     * keeping [isFinishing] active until the server stream actually finishes (`{"deck":"done"}`),
     * so multi-sentence drains and resumed replays never flip the mic button to idle before
     * trailing utterances arrive.
     */
    val isFinishing: Boolean
        get() {
            if (isActive) return false
            if (awaitingSubmitFinal) return true
            return hasBackgroundDrain && !backgroundDrainDetached
        }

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
 * Thin-client v2 composer dictation facade over `:dictation-core`'s [DictationEngine].
 *
 * Owns Raft/UI concerns only: [VoiceDictationComposerSpan] writes, [VoiceDictationOutcomeTracker],
 * persistent quota-exhausted banner state, telemetry dispatch,
 * and adapters for Raft's permit API, WebSocket connector, Ktor HTTP uploader/probe, and platform
 * audio recorder/encoder.
 *
 * When [useLegacyController] is `true` (behind `mobile_dictation_core_legacy_v0`, default `false`),
 * delegates untouched to the frozen [LegacyVoiceDictationV2Controller].
 */
@RaftCoreInternalApi
class VoiceDictationV2Controller(
    private val permitApi: VoiceDictationV2PermitApi,
    private val streamConnector: VoiceDictationV2StreamConnector,
    private val scope: CoroutineScope,
    private val audioRecorderProvider: () -> RaftVoiceDictationAudioRecorder? = { null },
    private val stopDrainTimeoutMs: Long? = null,
    private val submitFinalWaitMs: Long = VOICE_DICTATION_DEFAULT_SUBMIT_FINAL_WAIT_MS,
    private val stopPostRollMs: Long? = null,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val onOutcomeReport: ((VoiceDictationOutcomeReport) -> Unit)? = null,
    private val privacyModeProvider: () -> RaftPrivacyMode = { RaftTelemetryPrivacy.state.value },
    private val clientPlatformProvider: () -> VoiceFeedbackClientPlatform = ::currentVoiceFeedbackClientPlatform,
    private val onSessionTelemetry: ((serverId: String, summary: VoiceDictationSessionSummary) -> Unit)? = null,
    private val onDiagnosticLog: (tag: String, message: String) -> Unit = { tag, message ->
        raftLogInfo(tag, message)
    },
    private val connectTimeoutMsOverride: Long? = null,
    private val fallbackAfterMsOverride: Long? = null,
    private val audioEncoderFactoryProvider: () -> VoiceDictationAudioEncoderFactory? = { null },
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
    /** Mid-session zero-PCM-callback stall duration (ms) before graceful `audio_stall` stop (`<= 0` disables; `#wg-live:#95`). */
    private val audioStallTimeoutMs: Long = VOICE_DICTATION_DEFAULT_AUDIO_STALL_MS,
    /** Minimum recording duration (ms) below which a textless button stop is silently ignored (`0` disables). */
    private val minRecordingMs: Long = VOICE_DICTATION_DEFAULT_MIN_RECORDING_MS,
    /** Final-seconds countdown window before session or daily quota cap (`0` disables). */
    private val durationWarningThresholdSeconds: Int = VOICE_DICTATION_DEFAULT_DURATION_WARNING_THRESHOLD_SECONDS,
    /** Temporary server-flag kill switch reverting to the frozen pre-PR2 controller (default `false` = new engine). */
    private val useLegacyController: Boolean = false,
    /** Direct `:dictation-core` microphone audio source provider (takes precedence over legacy [audioRecorderProvider]). */
    private val audioSourceProvider: (() -> DictationAudioSource?)? = null,
    /** Direct `:dictation-core` Opus encoder factory provider (takes precedence over legacy [audioEncoderFactoryProvider]). */
    private val opusEncoderFactoryProvider: (() -> DictationOpusEncoderFactory?)? = null,
    /** Optional process-wide 1-based attempt counter for `session_seq` telemetry (defaults to per-controller count). */
    private val nextSessionSeq: (() -> Int)? = null,
    /** Reports whether client HTTP/codec prewarm completed before this attempt (`engine_preloaded`). */
    private val isEnginePreloaded: () -> Boolean = { false },
    /** Reports whether microphone capture reused a prewarmed pipeline (`mic_warmed`, null if not applicable). */
    private val isMicWarmed: () -> Boolean? = { null },
    /** Optional callback notified with the issued dictation stream URL for idle DNS/TLS prewarm. */
    private val onStreamUrlObserved: ((String) -> Unit)? = null,
    /** Memory-only pool for v3 1-hour reusable permits and warm streams (`#wg-live:#63`). */
    private val reusablePool: DictationReusablePool? = VoiceDictationReusablePoolRegistry.pool,
    /** Whether WS mid-stream disconnect-resume is enabled on the client (gated by server `clientPolicy.streamResume`, `#wg-live:#85`). */
    private val enableStreamResume: Boolean = true,
    /** Bounded resume audio ring duration in ms (`10_000..180_000`). */
    private val resumeMaxBufferMs: Long = DICTATION_RESUME_DEFAULT_MAX_BUFFER_MS,
    /** Per-drop reconnect time budget in ms (`1_000..60_000`). */
    private val resumeBudgetMs: Long = DICTATION_RESUME_DEFAULT_BUDGET_MS,
) {
    private val resolvedAudioSourceProvider: () -> DictationAudioSource? =
        audioSourceProvider ?: { audioRecorderProvider()?.let(::RaftDictationAudioSource) }

    private val resolvedOpusEncoderFactoryProvider: () -> DictationOpusEncoderFactory? =
        opusEncoderFactoryProvider ?: { audioEncoderFactoryProvider()?.let(::RaftDictationOpusEncoderFactory) }

    private val legacyAudioRecorderProvider: () -> RaftVoiceDictationAudioRecorder? =
        if (audioSourceProvider != null) {
            { audioSourceProvider.invoke()?.let(::LegacyDictationAudioRecorderAdapter) }
        } else {
            audioRecorderProvider
        }

    private val legacyAudioEncoderFactoryProvider: () -> VoiceDictationAudioEncoderFactory? =
        if (opusEncoderFactoryProvider != null) {
            { opusEncoderFactoryProvider.invoke()?.let(::LegacyDictationOpusEncoderFactoryAdapter) }
        } else {
            audioEncoderFactoryProvider
        }

    private val legacy: LegacyVoiceDictationV2Controller? =
        if (useLegacyController) {
            LegacyVoiceDictationV2Controller(
                permitApi = permitApi,
                streamConnector = streamConnector,
                scope = scope,
                audioRecorderProvider = legacyAudioRecorderProvider,
                stopDrainTimeoutMs = stopDrainTimeoutMs,
                submitFinalWaitMs = submitFinalWaitMs,
                stopPostRollMs = stopPostRollMs,
                nowMillis = nowMillis,
                onOutcomeReport = onOutcomeReport,
                privacyModeProvider = privacyModeProvider,
                clientPlatformProvider = clientPlatformProvider,
                onSessionTelemetry = onSessionTelemetry,
                onDiagnosticLog = onDiagnosticLog,
                connectTimeoutMsOverride = connectTimeoutMsOverride,
                fallbackAfterMsOverride = fallbackAfterMsOverride,
                audioEncoderFactoryProvider = legacyAudioEncoderFactoryProvider,
                codecCapabilityProbe = codecCapabilityProbe,
                opusCapabilityCache = opusCapabilityCache,
                codecProbeWaitMs = codecProbeWaitMs,
                encoderDispatcher = encoderDispatcher,
                httpUploader = httpUploader,
                httpFallbackGateCache = httpFallbackGateCache,
                fallbackRetentionTtlMs = fallbackRetentionTtlMs,
                deadMicSilenceMs = deadMicSilenceMs,
                minRecordingMs = minRecordingMs,
                durationWarningThresholdSeconds = durationWarningThresholdSeconds,
            )
        } else {
            null
        }

    private val appLock = SynchronizedObject()
    private val sessionsByKey = HashMap<DictationSessionKey, RaftDictationSessionTag>()
    private val fallbackAppKeys = LinkedHashSet<DictationSessionKey>()
    private var activeAppKey: DictationSessionKey? = null
    private var backgroundAppKey: DictationSessionKey? = null
    private var submitFlushAppKey: DictationSessionKey? = null
    private var pendingStartTag: RaftDictationSessionTag? = null

    private val outcomeTracker =
        VoiceDictationOutcomeTracker(
            nowMillis = nowMillis,
            clientPlatformProvider = clientPlatformProvider,
            privacyModeProvider = privacyModeProvider,
            onOutcomeReport = { report -> onOutcomeReport?.invoke(report) },
        )

    private val stateFlow = MutableStateFlow(VoiceDictationV2State())

    private val engine: DictationEngine? =
        if (useLegacyController) {
            null
        } else {
            val httpTransport =
                if (httpUploader != null || codecCapabilityProbe != null) {
                    RaftDictationHttpTransport(
                        httpUploader = httpUploader,
                        codecCapabilityProbe = codecCapabilityProbe,
                    )
                } else {
                    null
                }
            DictationEngine(
                deps =
                    DictationDeps(
                        permitProvider = RaftDictationPermitProvider(permitApi),
                        streamTransport = RaftDictationStreamTransport(streamConnector),
                        audioSourceProvider = resolvedAudioSourceProvider,
                        httpTransport = httpTransport,
                        opusEncoderFactoryProvider = resolvedOpusEncoderFactoryProvider,
                        opusCapabilityCache = opusCapabilityCache,
                        httpFallbackGateCache = httpFallbackGateCache,
                        encoderDispatcher = encoderDispatcher,
                        logger = createRaftDictationLogger(onDiagnosticLog),
                        clock = DictationClock { nowMillis() },
                        onEvent = ::handleEngineEvent,
                        onAudioLevelChanged = ::handleAudioLevelChanged,
                        nextSessionSeq = nextSessionSeq,
                        isEnginePreloaded = isEnginePreloaded,
                        isMicWarmed = isMicWarmed,
                        reusablePool = reusablePool,
                    ),
                config =
                    DictationConfig(
                        stopDrainTimeoutMs = stopDrainTimeoutMs,
                        stopPostRollMs = stopPostRollMs,
                        connectTimeoutMsOverride = connectTimeoutMsOverride,
                        fallbackAfterMsOverride = fallbackAfterMsOverride,
                        codecProbeWaitMs = codecProbeWaitMs,
                        fallbackRetentionTtlMs = fallbackRetentionTtlMs,
                        deadMicSilenceMs = deadMicSilenceMs,
                        audioStallTimeoutMs = audioStallTimeoutMs,
                        minRecordingMs = minRecordingMs,
                        durationWarningThresholdSeconds = durationWarningThresholdSeconds,
                        enableHttpFallback = httpUploader != null,
                        enableCodecProbe = codecCapabilityProbe != null,
                        enableStreamResume = enableStreamResume,
                        resumeMaxBufferMs = resumeMaxBufferMs,
                        resumeBudgetMs = resumeBudgetMs,
                        allowInsecureLocalhost = false,
                    ),
                scope = scope,
            )
        }

    val state: StateFlow<VoiceDictationV2State> = legacy?.state ?: stateFlow.asStateFlow()

    /** Current clock instant in epoch milliseconds (exposed for UI reset-time checks). */
    fun currentEpochMillis(): Long = legacy?.currentEpochMillis() ?: nowMillis()

    /** Returns true while daily quota is currently exhausted (not yet past `resetsAt`). */
    fun isQuotaExhausted(): Boolean = legacy?.isQuotaExhausted() ?: stateFlow.value.isQuotaExhaustedAt(nowMillis())

    /** Clears expired `quotaExhausted*` fields once the local clock reaches `resetsAt`. */
    fun refreshQuotaExhaustedState() {
        legacy?.let {
            it.refreshQuotaExhaustedState()
            return
        }
        val now = nowMillis()
        synchronized(appLock) {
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

    /** Returns `true` while a conditional short-wait submit flush is pending. */
    fun isAwaitingSubmitFinal(): Boolean =
        legacy?.isAwaitingSubmitFinal() ?: (stateFlow.value.awaitingSubmitFinal || engine!!.isAwaitingSubmitFlush())

    /** Always `false` for legacy [awaitPendingFinalBeforeSend]; see [shouldWaitForSubmitFlush]. */
    fun needsSubmitFinalWait(): Boolean = false

    /**
     * Returns `true` when composer Send should enter a conditional short-wait submit flush
     * (`<= 700 ms`, `#wg-live:#71`) rather than 0 ms synchronous WYSIWYG send.
     */
    fun shouldWaitForSubmitFlush(): Boolean {
        if (legacy != null) return false
        val hasProvisional =
            synchronized(appLock) {
                val activeKey = activeAppKey ?: return false
                val tag = sessionsByKey[activeKey] ?: return false
                if (tag.span.ignoreSubsequentText) return false
                if (tag.span.frozenServerText.isNotEmpty() && tag.span.lastText.isEmpty()) return false
                stateFlow.value.hasVisibleProvisionalRange()
            }
        return engine!!.shouldWaitForSubmitFlush(hasProvisionalRange = hasProvisional)
    }

    /**
     * Starts a bounded short-wait submit flush synchronously (`stopReason = Submit`, 0 ms post-roll,
     * hard ceiling [maxWaitMs]). Returns `null` when no wait is needed or one is already pending.
     */
    fun beginSubmitFlush(maxWaitMs: Long = VOICE_DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS): Deferred<Boolean>? {
        if (legacy != null) return null
        if (isAwaitingSubmitFinal()) return null
        if (!shouldWaitForSubmitFlush()) return null
        return engine!!.beginSubmitFlush(maxWaitMs = maxWaitMs)
    }

    /**
     * Suspends through conditional submit flush (`<= 700 ms`) when in-flight speech/provisional text
     * is active, or completes in 0 ms via [finishForSubmit] when settled. Returns `true` when the
     * caller should proceed to send with the latest composer text, or `false` when cancelled/re-entrant.
     */
    suspend fun awaitSubmitFlush(maxWaitMs: Long = VOICE_DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS): Boolean {
        legacy?.let {
            it.finishForSubmit()
            return true
        }
        if (isAwaitingSubmitFinal()) return false
        if (!shouldWaitForSubmitFlush()) {
            finishForSubmit()
            return true
        }
        val deferred = beginSubmitFlush(maxWaitMs = maxWaitMs)
        if (deferred == null) {
            finishForSubmit()
            return true
        }
        return try {
            deferred.await()
        } catch (cancellation: CancellationException) {
            cancelSubmitFlush(stoppedBy = VoiceDictationStopReason.Reset)
            throw cancellation
        }
    }

    /** Cancels a pending short-wait submit flush without sending, preserving visible composer text. */
    fun cancelSubmitFlush(stoppedBy: VoiceDictationStopReason = VoiceDictationStopReason.Esc): Boolean {
        if (legacy != null) return false
        return engine!!.cancelSubmitFlush(stoppedBy = stoppedBy)
    }

    /** Updates and settles the active foreground session's gesture mode (`Tap` or `Hold`). */
    fun setSessionMode(mode: VoiceDictationSessionMode) {
        legacy?.let {
            it.setSessionMode(mode)
            return
        }
        engine!!.setMode(mode)
    }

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
        conversationText: String? = null,
        mode: VoiceDictationSessionMode = VoiceDictationSessionMode.Tap,
        deferStartMode: Boolean = false,
        /** The segmented quote block id the dictation writes into; `null` for the plain composer. */
        targetKey: String? = null,
        /** Memory-only reusable pool scope key (`serverId:userId`), null uses single-use permits. */
        reusableScopeKey: String? = null,
        /** Requested microphone capture profile (`#wg-live:#93`); defaults to [DictationCaptureProfile.Raw]. */
        captureProfile: DictationCaptureProfile = DictationCaptureProfile.Raw,
        onComposerUpdate: (VoiceDictationComposerUpdate) -> Unit,
    ) {
        legacy?.let {
            it.start(
                serverId = serverId,
                channelId = channelId,
                threadId = threadId,
                language = language,
                baseText = baseText,
                insertStart = insertStart,
                insertEnd = insertEnd,
                draftBefore = draftBefore,
                draftAfter = draftAfter,
                contactHints = contactHints,
                mode = mode,
                deferStartMode = deferStartMode,
                targetKey = targetKey,
                onComposerUpdate = onComposerUpdate,
            )
            return
        }
        val cleanServerId = serverId.trim()
        val cleanChannelId = channelId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanThreadId = threadId?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedDraftBefore = normalizeVoiceDictationDraftBefore(draftBefore)
        val normalizedDraftAfter = normalizeVoiceDictationDraftAfter(draftAfter)
        val normalizedContactHints = normalizeVoiceDictationContactHints(contactHints)
        val normalizedConversationText = normalizeVoiceDictationRecentText(conversationText)
        val owner =
            VoiceDictationV2Owner(
                serverId = cleanServerId,
                channelId = cleanChannelId,
                threadId = cleanThreadId,
            )

        val now = nowMillis()
        outcomeTracker.onStartNewSession(now)

        if (cleanServerId.isEmpty()) {
            synchronized(appLock) { pendingStartTag = null }
            engine!!.start(
                request =
                    DictationStartRequest(
                        scopeKey = "",
                        conversationKey = owner.toConversationKey(),
                        language = language,
                        mode = mode,
                        deferStartMode = deferStartMode,
                        sessionTag = null,
                        captureProfile = captureProfile,
                    ),
                sink = DictationTranscriptSink { DictationApplyResult.Ignored },
            )
            return
        }

        val tag =
            RaftDictationSessionTag(
                owner = owner,
                draftBefore = normalizedDraftBefore,
                draftAfter = normalizedDraftAfter,
                contactHints = normalizedContactHints,
                span =
                    VoiceDictationComposerSpan(
                        baseText = baseText,
                        insertStart = insertStart,
                        insertEnd = insertEnd,
                        targetKey = targetKey,
                    ),
                onComposerUpdate = onComposerUpdate,
                startedAtMs = now,
                requestedCaptureProfile = captureProfile,
            )
        synchronized(appLock) {
            pendingStartTag = tag
        }
        val startContext =
            if (
                normalizedConversationText != null ||
                normalizedDraftBefore != null ||
                normalizedDraftAfter != null ||
                !normalizedContactHints.isNullOrEmpty()
            ) {
                DictationStartContext(
                    text = normalizedConversationText,
                    draftBefore = normalizedDraftBefore,
                    draftAfter = normalizedDraftAfter,
                    contactHints = normalizedContactHints,
                )
            } else {
                null
            }
        engine!!.start(
            request =
                DictationStartRequest(
                    scopeKey = cleanServerId,
                    reusableScopeKey = reusableScopeKey?.trim()?.takeIf { it.isNotEmpty() },
                    conversationKey = owner.toConversationKey(),
                    language = language,
                    startContext = startContext,
                    mode = mode,
                    deferStartMode = deferStartMode,
                    sessionTag = tag,
                    captureProfile = captureProfile,
                ),
            sink = DictationTranscriptSink { transcript -> handleTranscript(tag, transcript) },
        )
    }

    fun stop(stoppedBy: VoiceDictationStopReason = VoiceDictationStopReason.Button) {
        legacy?.let {
            it.stop(stoppedBy = stoppedBy)
            return
        }
        engine!!.stop(reason = stoppedBy)
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun awaitPendingFinalBeforeSend(timeoutMs: Long = submitFinalWaitMs): Boolean {
        legacy?.let { return it.awaitPendingFinalBeforeSend(timeoutMs = timeoutMs) }
        finishForSubmit()
        return true
    }

    fun finishForSubmit() {
        legacy?.let {
            it.finishForSubmit()
            return
        }
        val tagToCapture =
            synchronized(appLock) {
                val activeKey = activeAppKey
                val bgKey = backgroundAppKey
                val chosenKey = activeKey ?: bgKey
                chosenKey?.let { key -> key to sessionsByKey[key] }
            }
        if (tagToCapture != null) {
            val (key, tag) = tagToCapture
            if (tag != null) {
                val eng = engine!!
                synchronized(appLock) {
                    tag.usedFallback = tag.usedFallback || eng.usedFallbackFor(key)
                    tag.activeCaptureProfile = eng.captureProfileFor(key) ?: tag.activeCaptureProfile
                }
                captureSessionOutcome(tag, sentBeforeRefineDone = true)
            }
        }
        engine!!.finishForSubmit()
        synchronized(appLock) {
            activeAppKey = null
            backgroundAppKey = null
            submitFlushAppKey = null
            stateFlow.value =
                stateFlow.value.copy(
                    phase = VoiceDictationV2Phase.Idle,
                    audioLevel = 0f,
                    error = null,
                    durationWarning = null,
                    reconnecting = false,
                    hasBackgroundDrain = false,
                    backgroundDrainDetached = false,
                    awaitingSubmitFinal = false,
                    provisionalRange = null,
                )
        }
    }

    fun reportComposerSubmitted(sentText: String) {
        legacy?.let {
            it.reportComposerSubmitted(sentText)
            return
        }
        outcomeTracker.reportSubmitted(sentText)
    }

    fun cancel(
        discardProvisional: Boolean = false,
        stoppedBy: VoiceDictationStopReason =
            if (discardProvisional) VoiceDictationStopReason.Esc else VoiceDictationStopReason.Reset,
        clearFallbacks: Boolean = true,
    ) {
        legacy?.let {
            it.cancel(discardProvisional = discardProvisional, stoppedBy = stoppedBy, clearFallbacks = clearFallbacks)
            return
        }
        outcomeTracker.clear()
        var discardCallback: Pair<(VoiceDictationComposerUpdate) -> Unit, VoiceDictationComposerUpdate>? = null
        var discardUpdate: VoiceDictationComposerUpdate? = null
        synchronized(appLock) {
            if (discardProvisional) {
                val activeTag = activeAppKey?.let(sessionsByKey::get)
                if (activeTag != null) {
                    val update = activeTag.span.discardProvisional()
                    if (update != null) {
                        discardUpdate = update
                        discardCallback = activeTag.onComposerUpdate to update
                        notifyOtherDictationSpansLocked(writer = activeTag.span, composerText = update.composerText)
                    }
                }
            }
        }
        engine!!.cancel(stoppedBy = stoppedBy, clearFallbacks = clearFallbacks)
        synchronized(appLock) {
            activeAppKey = null
            backgroundAppKey = null
            submitFlushAppKey = null
            stateFlow.value =
                stateFlow.value.copy(
                    phase = VoiceDictationV2Phase.Idle,
                    audioLevel = 0f,
                    error = null,
                    durationWarning = null,
                    reconnecting = false,
                    lastUpdate = discardUpdate ?: stateFlow.value.lastUpdate,
                    hasBackgroundDrain = false,
                    backgroundDrainDetached = false,
                    awaitingSubmitFinal = false,
                    provisionalRange = null,
                )
        }
        discardCallback?.let { (callback, update) -> callback(update) }
    }

    fun onUserEditedComposer(
        currentComposerText: String? = null,
        selectionStart: Int? = null,
        selectionEnd: Int? = null,
    ) {
        legacy?.let {
            it.onUserEditedComposer(currentComposerText, selectionStart, selectionEnd)
            return
        }
        var hasLiveSession = false
        var cancelPendingSubmitFlush = false
        val editedFallbacks =
            synchronized(appLock) {
                val activeTag = activeAppKey?.let(sessionsByKey::get)
                if (activeTag != null) {
                    hasLiveSession = true
                    activeTag.span.onUserEditedComposer(currentComposerText, selectionStart, selectionEnd)
                    val nextProvisional = activeTag.span.lastProvisionalRange
                    if (stateFlow.value.provisionalRange != nextProvisional) {
                        stateFlow.value = stateFlow.value.copy(provisionalRange = nextProvisional)
                    }
                }
                val bgKey = backgroundAppKey
                val bgTag = bgKey?.let(sessionsByKey::get)
                if (bgTag != null) {
                    hasLiveSession = true
                    bgTag.span.onUserEditedComposer(currentComposerText, selectionStart, selectionEnd)
                    if (bgTag.span.ignoreSubsequentText) {
                        if (submitFlushAppKey != null && submitFlushAppKey == bgKey) {
                            cancelPendingSubmitFlush = true
                        }
                        if (
                            activeAppKey == null &&
                            (stateFlow.value.provisionalRange != null || !stateFlow.value.backgroundDrainDetached)
                        ) {
                            stateFlow.value =
                                stateFlow.value.copy(
                                    provisionalRange = null,
                                    backgroundDrainDetached = true,
                                )
                        }
                    }
                }
                fallbackAppKeys.filter { key ->
                    val tag = sessionsByKey[key] ?: return@filter false
                    tag.span.onUserEditedComposer(currentComposerText, selectionStart, selectionEnd)
                    tag.span.ignoreSubsequentText
                }
            }
        if (cancelPendingSubmitFlush) {
            engine!!.cancelSubmitFlush(stoppedBy = VoiceDictationStopReason.Reset)
        }
        editedFallbacks.forEach { key -> engine!!.discardFallback(key) }
        if (!hasLiveSession && currentComposerText != null) {
            outcomeTracker.onComposerTextChanged(currentComposerText)
        }
    }

    /**
     * Buffers incoming dictation snapshots while IME composition (e.g. Chinese Pinyin) is active
     * and replays them cleanly once composition commits (`#triage:#1047`, `slock#20307`).
     */
    fun onImeCompositionChanged(composing: Boolean) {
        legacy?.let {
            it.onImeCompositionChanged(composing)
            return
        }
        val flushed: Pair<RaftDictationSessionTag, VoiceDictationComposerUpdate>? =
            synchronized(appLock) {
                val activeTag = activeAppKey?.let(sessionsByKey::get) ?: return@synchronized null
                val applied = activeTag.span.onImeCompositionChanged(composing)
                if (applied != null) {
                    notifyOtherDictationSpansLocked(writer = activeTag.span, composerText = applied.composerText)
                    stateFlow.value =
                        stateFlow.value.copy(
                            lastUpdate = applied,
                            provisionalRange = applied.provisionalRange,
                        )
                    activeTag to applied
                } else {
                    val nextProvisional = activeTag.span.lastProvisionalRange
                    if (stateFlow.value.provisionalRange != nextProvisional) {
                        stateFlow.value = stateFlow.value.copy(provisionalRange = nextProvisional)
                    }
                    null
                }
            }
        flushed?.let { (tag, update) -> tag.onComposerUpdate(update) }
    }

    fun onOwnerChanged(
        serverId: String?,
        channelId: String? = null,
        threadId: String? = null,
    ) {
        legacy?.let {
            it.onOwnerChanged(serverId = serverId, channelId = channelId, threadId = threadId)
            return
        }
        val nextOwner =
            serverId?.trim()?.takeIf { it.isNotEmpty() }?.let { cleanServer ->
                VoiceDictationV2Owner(
                    serverId = cleanServer,
                    channelId = channelId?.trim()?.takeIf { it.isNotEmpty() },
                    threadId = threadId?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        val nextConversationKey = nextOwner?.toConversationKey()
        var ownerChanged = false
        val anySessionMismatch =
            synchronized(appLock) {
                val activeTag = activeAppKey?.let(sessionsByKey::get)
                val bgTag = backgroundAppKey?.let(sessionsByKey::get)
                val mismatch =
                    (activeTag != null && activeTag.owner != nextOwner) ||
                        (bgTag != null && bgTag.owner != nextOwner)
                if (mismatch) {
                    ownerChanged = true
                    true
                } else if (activeTag == null && bgTag == null) {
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
                            current.quotaExhaustedResetsAtIso != null
                        ) {
                            stateFlow.value = VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle, owner = nextOwner)
                        }
                    }
                    false
                } else {
                    false
                }
            }
        val abortedInEngine = engine!!.onConversationChanged(nextConversationKey)
        if (ownerChanged) {
            outcomeTracker.clear()
        }
        if (anySessionMismatch || abortedInEngine) {
            synchronized(appLock) {
                activeAppKey = null
                backgroundAppKey = null
                submitFlushAppKey = null
                val engState = engine.state.value
                stateFlow.value =
                    VoiceDictationV2State(
                        phase = VoiceDictationV2Phase.Idle,
                        owner = nextOwner,
                        fallbackUploading = engState.fallbackUploading,
                        fallbackRetry =
                            engState.fallbackRetry?.let {
                                VoiceDictationFallbackRetryState(it.expiresAtEpochMs, it.networkFailure)
                            },
                    )
            }
        }
    }

    /**
     * Idle/composer prewarm (#wg-live:#62 Phase 1): caches platform Opus encoder discovery and,
     * when a previously observed [streamUrl] is provided, warms `/health` codec cache & TLS pool.
     */
    fun prewarm(streamUrl: String? = null) {
        if (legacy != null) return
        engine?.prewarm(streamUrl = streamUrl)
    }

    /**
     * Prewarms a memory-only v3 1-hour reusable permit and optional warm idle WebSocket for
     * `(serverId, userId)` (`#wg-live:#63`). Callers must only invoke this when
     * `voice_dictation_v1` is enabled for [serverId].
     */
    suspend fun prewarmReusable(
        serverId: String,
        userId: String,
        openWarmStream: Boolean = true,
    ): Boolean {
        if (legacy != null) return false
        val cleanServer = serverId.trim()
        val cleanUser = userId.trim()
        if (cleanServer.isEmpty() || cleanUser.isEmpty()) return false
        val scopeKey =
            if (reusablePool === VoiceDictationReusablePoolRegistry.pool) {
                VoiceDictationReusablePoolRegistry.trackScope(cleanServer, cleanUser)
            } else {
                buildVoiceDictationReusableScopeKey(cleanServer, cleanUser)
            } ?: return false
        return engine?.prewarmReusable(
            reusableScopeKey = scopeKey,
            serverScopeKey = cleanServer,
            openWarmStream = openWarmStream,
        ) == true
    }

    fun clearError() {
        legacy?.let {
            it.clearError()
            return
        }
        engine!!.clearError()
        val now = nowMillis()
        synchronized(appLock) {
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

    fun retryFallbackTranscription() {
        legacy?.let {
            it.retryFallbackTranscription()
            return
        }
        engine!!.retryFallback()
    }

    fun dismissFallbackRetry() {
        legacy?.let {
            it.dismissFallbackRetry()
            return
        }
        engine!!.dismissFallback()
    }

    // ---- Engine callbacks ----

    private fun handleTranscript(
        tag: RaftDictationSessionTag,
        transcript: DictationTranscript,
    ): DictationApplyResult =
        when (transcript.source) {
            DictationTranscriptSource.Stream -> {
                val textAt = nowMillis()
                val update =
                    synchronized(appLock) {
                        if (transcript.text.isNotBlank() && tag.firstPartialAtMs == null) {
                            tag.firstPartialAtMs = textAt
                        }
                        tag.transcriptCapture = tag.transcriptCapture.recordSnapshot(transcript.text, transcript.refined)
                        val applied =
                            tag.span.applyText(
                                text = transcript.text,
                                stableLen = transcript.stableLen,
                                refined = transcript.refined,
                            )
                        if (applied != null) {
                            notifyOtherDictationSpansLocked(writer = tag.span, composerText = applied.composerText)
                            if (activeAppKey == transcript.key || (activeAppKey == null && backgroundAppKey == transcript.key)) {
                                stateFlow.value =
                                    stateFlow.value.copy(
                                        lastUpdate = applied,
                                        provisionalRange = applied.provisionalRange,
                                    )
                            }
                        } else if (
                            (activeAppKey == transcript.key || (activeAppKey == null && backgroundAppKey == transcript.key)) &&
                            tag.span.lastProvisionalRange == null &&
                            stateFlow.value.provisionalRange != null
                        ) {
                            stateFlow.value = stateFlow.value.copy(provisionalRange = null)
                        }
                        applied
                    }
                if (update != null) {
                    tag.onComposerUpdate(update)
                    DictationApplyResult.Applied
                } else {
                    DictationApplyResult.Ignored
                }
            }
            DictationTranscriptSource.HttpFallback -> {
                val update =
                    synchronized(appLock) {
                        if (tag.span.ignoreSubsequentText) return DictationApplyResult.DiscardedUserEdited
                        if (transcript.text.isBlank()) return DictationApplyResult.BlankRejected
                        val applied =
                            tag.span.applyText(
                                text = transcript.text,
                                stableLen = transcript.text.length,
                                refined = transcript.refined || tag.span.frozenServerText.isNotEmpty(),
                            ) ?: return DictationApplyResult.DiscardedUserEdited
                        notifyOtherDictationSpansLocked(writer = tag.span, composerText = applied.composerText)
                        if (activeAppKey == null) {
                            val bgDetached =
                                stateFlow.value.hasBackgroundDrain &&
                                    backgroundAppKey?.let(sessionsByKey::get)?.span?.ignoreSubsequentText == true
                            stateFlow.value =
                                stateFlow.value.copy(
                                    lastUpdate = applied,
                                    provisionalRange = null,
                                    backgroundDrainDetached = stateFlow.value.backgroundDrainDetached || bgDetached,
                                )
                        }
                        applied
                    }
                tag.onComposerUpdate(update)
                DictationApplyResult.Applied
            }
        }

    private fun handleAudioLevelChanged(level: Float) {
        synchronized(appLock) {
            val current = stateFlow.value
            if (current.phase == VoiceDictationV2Phase.Connecting || current.phase == VoiceDictationV2Phase.Listening) {
                stateFlow.value = current.copy(audioLevel = level)
            }
        }
    }

    private fun handleEngineEvent(event: DictationEvent) {
        when (event) {
            is DictationEvent.Phase -> {
                synchronized(appLock) {
                    when (event.phase) {
                        DictationPhase.Connecting -> {
                            val tag = pendingStartTag
                            pendingStartTag = null
                            if (tag != null) {
                                sessionsByKey[event.key] = tag
                                activeAppKey = event.key
                                val now = nowMillis()
                                val prev = stateFlow.value
                                val keepExhausted = prev.owner == tag.owner && prev.isQuotaExhaustedAt(now)
                                stateFlow.value =
                                    VoiceDictationV2State(
                                        phase = VoiceDictationV2Phase.Connecting,
                                        owner = tag.owner,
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
                                        fallbackUploading = prev.fallbackUploading,
                                        fallbackRetry = prev.fallbackRetry,
                                    )
                            }
                        }
                        DictationPhase.Listening -> {
                            sessionsByKey[event.key]?.let { tag ->
                                engine?.captureProfileFor(event.key)?.let { tag.activeCaptureProfile = it }
                            }
                            if (activeAppKey == event.key) {
                                stateFlow.value = stateFlow.value.copy(phase = VoiceDictationV2Phase.Listening)
                            }
                        }
                        DictationPhase.Idle -> Unit
                    }
                }
            }

            is DictationEvent.PermitApplied -> {
                runCatching { onStreamUrlObserved?.invoke(event.permit.url) }
                synchronized(appLock) {
                    sessionsByKey[event.key]?.sessionId = event.permit.sessionId
                    if (event.isCurrentDisplaySession) {
                        val quota = event.permit.quota?.toV2Quota()
                        val quotaAvailable = (quota?.remainingSeconds ?: 1) > 0
                        val effectiveQuotaWarning =
                            if (event.permit.quotaDegraded || !quotaAvailable) {
                                VoiceDictationQuotaWarningLevel.None
                            } else {
                                event.permit.policy.quotaWarning
                            }
                        stateFlow.value =
                            stateFlow.value.copy(
                                quota = quota ?: stateFlow.value.quota,
                                quotaDegraded = event.permit.quotaDegraded,
                                quotaWarning = effectiveQuotaWarning,
                                maxDurationSeconds = event.permit.maxDurationSeconds,
                                quotaExhausted = if (quotaAvailable) false else stateFlow.value.quotaExhausted,
                                quotaExhaustedResetsAtIso =
                                    if (quotaAvailable) null else stateFlow.value.quotaExhaustedResetsAtIso,
                                quotaExhaustedResetsAtEpochMs =
                                    if (quotaAvailable) null else stateFlow.value.quotaExhaustedResetsAtEpochMs,
                            )
                    }
                }
            }

            is DictationEvent.Ready -> {
                synchronized(appLock) {
                    val tag = sessionsByKey[event.key]
                    if (tag != null) {
                        if (tag.connectedAtMs == null) {
                            tag.connectedAtMs = event.connectedAtMs
                        }
                        event.sessionId?.let { tag.sessionId = it }
                        if (engine!!.usedFallbackFor(event.key)) tag.usedFallback = true
                        engine.captureProfileFor(event.key)?.let { tag.activeCaptureProfile = it }
                    }
                }
            }

            is DictationEvent.Stopped -> {
                synchronized(appLock) {
                    if (!event.kept) {
                        if (activeAppKey == event.key) activeAppKey = null
                        if (event.key !in fallbackAppKeys) sessionsByKey.remove(event.key)
                        stateFlow.value =
                            stateFlow.value.copy(
                                phase = VoiceDictationV2Phase.Idle,
                                audioLevel = 0f,
                                error = null,
                                durationWarning = null,
                                reconnecting = false,
                                backgroundDrainDetached =
                                    if (backgroundAppKey != null) stateFlow.value.backgroundDrainDetached else false,
                                provisionalRange = if (backgroundAppKey != null) stateFlow.value.provisionalRange else null,
                            )
                    } else {
                        val tag = sessionsByKey[event.key]
                        if (tag != null) {
                            tag.span.markStopping()
                            if (engine!!.usedFallbackFor(event.key)) tag.usedFallback = true
                            engine.captureProfileFor(event.key)?.let { tag.activeCaptureProfile = it }
                        }
                        activeAppKey = null
                        backgroundAppKey = event.key
                        submitFlushAppKey = if (event.forSubmitFlush) event.key else null
                        val detached = event.hasBackgroundDrain && tag?.span?.ignoreSubsequentText == true
                        val provisional = if (detached) null else tag?.span?.lastProvisionalRange
                        stateFlow.value =
                            stateFlow.value.copy(
                                phase = VoiceDictationV2Phase.Idle,
                                audioLevel = 0f,
                                error = null,
                                durationWarning = null,
                                reconnecting = false,
                                hasBackgroundDrain = event.hasBackgroundDrain,
                                backgroundDrainDetached = detached,
                                awaitingSubmitFinal = event.forSubmitFlush,
                                keptRecordings =
                                    if (event.forSubmitFlush) {
                                        stateFlow.value.keptRecordings
                                    } else {
                                        stateFlow.value.keptRecordings + 1
                                    },
                                provisionalRange = provisional,
                            )
                    }
                }
            }

            is DictationEvent.DurationWarning -> {
                synchronized(appLock) {
                    if (activeAppKey == event.key && stateFlow.value.durationWarning != event.warning) {
                        stateFlow.value = stateFlow.value.copy(durationWarning = event.warning)
                    }
                }
            }

            is DictationEvent.FallbackChanged -> {
                synchronized(appLock) {
                    val retry =
                        event.retry?.let {
                            VoiceDictationFallbackRetryState(
                                expiresAtEpochMs = it.expiresAtEpochMs,
                                networkFailure = it.networkFailure,
                            )
                        }
                    val current = stateFlow.value
                    stateFlow.value =
                        current.copy(
                            fallbackUploading = event.uploading,
                            fallbackRetry = retry,
                            error = if (event.clearedError && activeAppKey == null) null else current.error,
                        )
                }
            }

            is DictationEvent.ResumeStateChanged -> {
                val nextReconnecting = event.state == DictationResumeState.Reconnecting
                synchronized(appLock) {
                    if (activeAppKey == event.key && stateFlow.value.reconnecting != nextReconnecting) {
                        stateFlow.value = stateFlow.value.copy(reconnecting = nextReconnecting)
                    }
                }
            }

            is DictationEvent.Failed -> {
                val v2Error = mapDictationErrorToV2Error(event.error)
                var submitFlushFailedTag: RaftDictationSessionTag? = null
                synchronized(appLock) {
                    when {
                        event.key == DictationSessionKey.None -> {
                            val startOwner = pendingStartTag?.owner
                            pendingStartTag = null
                            stateFlow.value =
                                VoiceDictationV2State(
                                    phase = VoiceDictationV2Phase.Idle,
                                    owner = startOwner,
                                    error = v2Error,
                                )
                        }
                        event.fromFallback -> {
                            if (event.surface && activeAppKey == null) {
                                stateFlow.value =
                                    applyErrorToStateLocked(
                                        base = stateFlow.value,
                                        error = v2Error,
                                        surfaceErrorBanner = true,
                                    )
                            }
                        }
                        event.fromBackground -> {
                            val wasSubmitFlush = submitFlushAppKey == event.key
                            if (backgroundAppKey == event.key) backgroundAppKey = null
                            if (wasSubmitFlush) submitFlushAppKey = null
                            val tag = if (event.key !in fallbackAppKeys) sessionsByKey.remove(event.key) else sessionsByKey[event.key]
                            if (tag != null) {
                                val eng = engine!!
                                tag.usedFallback = tag.usedFallback || event.usedFallback || eng.usedFallbackFor(event.key)
                                tag.activeCaptureProfile =
                                    event.captureProfile ?: eng.captureProfileFor(event.key) ?: tag.activeCaptureProfile
                            }
                            if (wasSubmitFlush) {
                                if (tag != null) {
                                    submitFlushFailedTag = tag
                                }
                                stateFlow.value =
                                    stateFlow.value.copy(
                                        hasBackgroundDrain = false,
                                        backgroundDrainDetached = false,
                                        awaitingSubmitFinal = false,
                                        provisionalRange = if (activeAppKey == null) null else stateFlow.value.provisionalRange,
                                    )
                            } else {
                                stateFlow.value =
                                    applyErrorToStateLocked(
                                        base =
                                            stateFlow.value.copy(
                                                hasBackgroundDrain = false,
                                                backgroundDrainDetached = false,
                                                provisionalRange = if (activeAppKey == null) null else stateFlow.value.provisionalRange,
                                            ),
                                        error = v2Error,
                                        surfaceErrorBanner = event.surface,
                                    )
                            }
                        }
                        else -> {
                            if (activeAppKey == event.key) activeAppKey = null
                            if (event.key !in fallbackAppKeys) sessionsByKey.remove(event.key)
                            stateFlow.value =
                                applyErrorToStateLocked(
                                    base =
                                        stateFlow.value.copy(
                                            phase = VoiceDictationV2Phase.Idle,
                                            audioLevel = 0f,
                                            durationWarning = null,
                                            reconnecting = false,
                                            provisionalRange = null,
                                        ),
                                    error = v2Error,
                                    surfaceErrorBanner = event.surface,
                                )
                        }
                    }
                }
                submitFlushFailedTag?.let { captureSessionOutcome(it, sentBeforeRefineDone = true) }
            }

            is DictationEvent.SessionCompleted -> {
                val tag =
                    synchronized(appLock) {
                        val t = sessionsByKey[event.key]
                        if (t != null) {
                            t.usedFallback = t.usedFallback || event.usedFallback
                            t.activeCaptureProfile = event.captureProfile ?: t.activeCaptureProfile
                            if (event.sessionId != null) t.sessionId = event.sessionId
                            if (event.connectedAtMs != null) t.connectedAtMs = event.connectedAtMs
                            if (event.firstPartialAtMs != null) t.firstPartialAtMs = event.firstPartialAtMs
                        }
                        if (event.wasActive) {
                            if (activeAppKey == event.key) activeAppKey = null
                            stateFlow.value =
                                stateFlow.value.copy(
                                    phase = VoiceDictationV2Phase.Idle,
                                    audioLevel = 0f,
                                    error = null,
                                    durationWarning = null,
                                    reconnecting = false,
                                    provisionalRange = null,
                                    keptRecordings = stateFlow.value.keptRecordings + 1,
                                )
                        } else if (event.wasBackground) {
                            if (backgroundAppKey == event.key) backgroundAppKey = null
                            if (submitFlushAppKey == event.key) submitFlushAppKey = null
                            stateFlow.value =
                                stateFlow.value.copy(
                                    hasBackgroundDrain = false,
                                    backgroundDrainDetached = false,
                                    awaitingSubmitFinal = false,
                                    provisionalRange = if (activeAppKey == null) null else stateFlow.value.provisionalRange,
                                )
                        }
                        if (!event.handedOffToFallback && event.key !in fallbackAppKeys) {
                            sessionsByKey.remove(event.key)
                        }
                        t
                    }
                if (tag != null) {
                    captureSessionOutcome(tag, sentBeforeRefineDone = false)
                }
            }

            is DictationEvent.SessionAborted -> {
                var clearOutcome = false
                var submitTimeoutOutcomeTag: RaftDictationSessionTag? = null
                synchronized(appLock) {
                    val wasActive = activeAppKey == event.key
                    val wasBackground = backgroundAppKey == event.key
                    val wasSubmitFlush = submitFlushAppKey == event.key
                    if (wasActive) activeAppKey = null
                    if (wasBackground) backgroundAppKey = null
                    if (wasSubmitFlush) submitFlushAppKey = null
                    val tag = if (event.key !in fallbackAppKeys) sessionsByKey.remove(event.key) else sessionsByKey[event.key]
                    if (wasSubmitFlush && event.closeReason == DICTATION_CLOSE_REASON_SUBMIT && tag != null) {
                        val eng = engine!!
                        tag.usedFallback = tag.usedFallback || event.usedFallback || eng.usedFallbackFor(event.key)
                        tag.activeCaptureProfile =
                            event.captureProfile ?: eng.captureProfileFor(event.key) ?: tag.activeCaptureProfile
                        submitTimeoutOutcomeTag = tag
                    }
                    if (event.closeReason == DICTATION_CLOSE_REASON_USER_CANCEL) {
                        clearOutcome = true
                        stateFlow.value =
                            stateFlow.value.copy(
                                phase = VoiceDictationV2Phase.Idle,
                                audioLevel = 0f,
                                error = null,
                                durationWarning = null,
                                reconnecting = false,
                                hasBackgroundDrain = false,
                                backgroundDrainDetached = false,
                                awaitingSubmitFinal = false,
                                provisionalRange = null,
                            )
                    } else if (
                        stateFlow.value.awaitingSubmitFinal ||
                        stateFlow.value.hasBackgroundDrain ||
                        stateFlow.value.backgroundDrainDetached ||
                        stateFlow.value.provisionalRange != null ||
                        stateFlow.value.reconnecting
                    ) {
                        stateFlow.value =
                            stateFlow.value.copy(
                                reconnecting = false,
                                hasBackgroundDrain = false,
                                backgroundDrainDetached = false,
                                awaitingSubmitFinal = false,
                                provisionalRange = null,
                            )
                    }
                }
                if (clearOutcome) outcomeTracker.clear()
                submitTimeoutOutcomeTag?.let { captureSessionOutcome(it, sentBeforeRefineDone = true) }
            }

            is DictationEvent.FallbackEntryStarted -> {
                synchronized(appLock) {
                    fallbackAppKeys += event.key
                }
            }

            is DictationEvent.FallbackEntryResolved -> {
                synchronized(appLock) {
                    fallbackAppKeys.remove(event.key)
                    if (activeAppKey != event.key && backgroundAppKey != event.key) {
                        sessionsByKey.remove(event.key)
                    }
                }
            }

            is DictationEvent.SessionFinished -> {
                val callback = onSessionTelemetry ?: return
                runCatching { callback(event.scopeKey, event.summary) }
            }
        }
    }

    // ---- Composer spans, outcomes, feedback & quota helpers ----

    private fun notifyOtherDictationSpansLocked(
        writer: VoiceDictationComposerSpan,
        composerText: String,
    ) {
        if (fallbackAppKeys.isEmpty()) return
        fun VoiceDictationComposerSpan.notify() {
            if (this !== writer && targetKey == writer.targetKey) onOtherDictationWrote(composerText)
        }
        activeAppKey?.let(sessionsByKey::get)?.span?.notify()
        backgroundAppKey?.let(sessionsByKey::get)?.span?.notify()
        fallbackAppKeys.forEach { key -> sessionsByKey[key]?.span?.notify() }
    }

    private fun captureSessionOutcome(
        tag: RaftDictationSessionTag,
        sentBeforeRefineDone: Boolean,
    ) {
        val input =
            synchronized(appLock) {
                val sid = tag.sessionId ?: return
                val hasSpokenContent =
                    tag.span.hasAppliedText ||
                        tag.transcriptCapture.v2LastRawText.isNotBlank() ||
                        !tag.transcriptCapture.v2LastRefinedText.isNullOrBlank()
                if (!hasSpokenContent) return
                VoiceDictationOutcomeCaptureInput(
                    serverId = tag.owner.serverId,
                    sessionId = sid,
                    composerText = tag.span.lastComposerText,
                    transcript = tag.transcriptCapture,
                    startedAtMs = tag.startedAtMs,
                    connectedAtMs = tag.connectedAtMs,
                    firstPartialAtMs = tag.firstPartialAtMs,
                    sentBeforeRefineDone = sentBeforeRefineDone,
                    usedFallback = tag.usedFallback,
                    captureProfile =
                        if (tag.requestedCaptureProfile == DictationCaptureProfile.VoiceProcessing) {
                            tag.activeCaptureProfile
                        } else {
                            null
                        },
                )
            }
        outcomeTracker.capture(input)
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
}
