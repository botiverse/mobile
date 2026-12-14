package build.raft.app

import kotlin.math.ceil

/**
 * One measured first-character composer latency sample (`#wg-mobile-sync:#532`,
 * `composer_first_char` / `first_char_latency` contract in `scripts/mobile_perf/scenarios.py`).
 *
 * Measurement boundary: starts when Compose `snapshotFlow` observes the empty -> non-empty text
 * state transition and finishes on the next rendered frame (`withFrameNanos`). Because the timer
 * starts at Compose state observation rather than OS hardware/IME key-down dispatch,
 * `key_to_state_ms` is ~0 and excludes OS IME -> Compose state delivery; treat this metric as
 * **state-change -> next frame** rather than a 1:1 equivalent of OS key-event latency.
 *
 * Strictly zero-PII: carries only monotonic millisecond timings and bounded sample count,
 * never typed characters, draft text, or conversation identifiers.
 */
internal data class ThreadComposerFirstCharSample(
    val durationMs: Long,
    val keyToStateMs: Long,
    val p50Ms: Long,
    val p95Ms: Long,
    val sampleCount: Int,
)

/**
 * Tracks composer empty -> non-empty user keystroke transitions and maintains a bounded rolling
 * sample window (last [maxSamples] bursts) for `first_char_p50_ms` / `first_char_p95_ms`.
 *
 * - Fires only on a genuine user transition from empty text to non-empty text while armed.
 * - Ignores subsequent keystrokes while the composer stays non-empty.
 * - Re-arms automatically when the text becomes empty again (clear or send) so multi-burst
 *   captures (`composer_first_char`) record every burst.
 * - [syncProgrammaticText] updates armed state for draft restores / clears without emitting.
 */
internal class ThreadComposerFirstCharLatencyTracker(
    private val maxSamples: Int = DEFAULT_MAX_SAMPLES,
) {
    private var armed: Boolean = true
    private val samplesMs = ArrayDeque<Long>(maxSamples.coerceAtLeast(1))

    /** Syncs armed state with programmatic text changes (initial draft seed, restore, send clear). */
    fun syncProgrammaticText(text: String) {
        armed = text.isEmpty()
    }

    /**
     * Evaluates one user-originated text edit (`previousText -> nextText`).
     * Returns `true` when this edit is the first character entered into an empty composer and
     * should be timed through the next rendered frame.
     */
    fun onUserTextChanged(previousText: String, nextText: String): Boolean {
        if (nextText.isEmpty()) {
            armed = true
            return false
        }
        if (armed && previousText.isEmpty()) {
            armed = false
            return true
        }
        armed = false
        return false
    }

    /** Records one completed first-character latency measurement and returns the updated summary. */
    fun recordSample(durationMs: Long, keyToStateMs: Long): ThreadComposerFirstCharSample {
        val safeDurationMs = durationMs.coerceAtLeast(0L)
        val safeKeyToStateMs = keyToStateMs.coerceAtLeast(0L)
        val capacity = maxSamples.coerceAtLeast(1)
        if (samplesMs.size >= capacity) {
            samplesMs.removeFirst()
        }
        samplesMs.addLast(safeDurationMs)
        val sorted = samplesMs.sorted()
        return ThreadComposerFirstCharSample(
            durationMs = safeDurationMs,
            keyToStateMs = safeKeyToStateMs,
            p50Ms = nearestRankPercentile(sorted, 50),
            p95Ms = nearestRankPercentile(sorted, 95),
            sampleCount = sorted.size,
        )
    }

    companion object {
        const val DEFAULT_MAX_SAMPLES: Int = 64
        const val PERF_TAG: String = "SlockPerf"
        const val PERF_PHASE: String = "composer_first_char"
        const val PERF_EVENT: String = "first_char_latency"
        const val PERF_ROUTE: String = "kuikly_thread"
    }
}

internal fun nearestRankPercentile(sortedValues: List<Long>, percent: Int): Long {
    if (sortedValues.isEmpty()) return 0L
    val clamped = percent.coerceIn(1, 100)
    val rank = ceil(sortedValues.size * (clamped / 100.0)).toInt().coerceIn(1, sortedValues.size)
    return sortedValues[rank - 1]
}

/**
 * Formats the canonical zero-PII `SlockPerf` line consumed by `scripts/mobile_perf`
 * (`android_perfetto.py` + `ios_xctrace.py`) and local diagnostics bundles.
 */
internal fun formatFirstCharLatencyLogLine(
    sample: ThreadComposerFirstCharSample,
    routeName: String = ThreadComposerFirstCharLatencyTracker.PERF_ROUTE,
): String {
    val safeRoute = routeName.trim().ifBlank { ThreadComposerFirstCharLatencyTracker.PERF_ROUTE }
    return buildString {
        append(ThreadComposerFirstCharLatencyTracker.PERF_EVENT)
        append(" route=").append(safeRoute)
        append(" phase=").append(ThreadComposerFirstCharLatencyTracker.PERF_PHASE)
        append(" durationMs=").append(sample.durationMs)
        append(" duration_ms=").append(sample.durationMs)
        append(" first_char_p50_ms=").append(sample.p50Ms)
        append(" first_char_p95_ms=").append(sample.p95Ms)
        append(" key_to_state_ms=").append(sample.keyToStateMs)
        append(" samples=").append(sample.sampleCount)
    }
}
