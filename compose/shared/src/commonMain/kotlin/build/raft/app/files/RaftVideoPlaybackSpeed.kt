package build.raft.app

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Playback speed rules shared by the mobile video players (Android Media3 controls, iOS AVPlayer and
 * MobileVLCKit): the speeds a user can pick, how a speed is labelled, and the temporary speed of the
 * long-press gesture. The picked speed lives with one playback session (the player instance), it is
 * not persisted across videos.
 */

/** Pickable speeds in menu order (slowest first). */
internal val RaftVideoPlaybackSpeedOptions: List<Float> = listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)

/** Speed a long-press on the right half of the video plays at (unless the picked speed is faster). */
internal const val RaftVideoLongPressSpeedRate = 2.0f

/** Speeds a held long-press can slide between (Android): left slower, right faster. */
internal val RaftVideoLongPressSlideRates: List<Float> = listOf(1.5f, 2.0f, 3.0f)

/** Horizontal travel per long-press slide step. */
internal const val RaftVideoLongPressSlideStepDp = 40f

/** A finite playback rate no slower than 0.25x; anything else plays at 1x. */
internal fun raftVideoNormalizedRate(rate: Float): Float = if (rate.isFinite() && rate > 0f) rate.coerceAtLeast(0.25f) else 1f

/** True when [a] and [b] are the same speed option (within a hundredth). */
internal fun raftVideoSameRate(a: Float, b: Float): Boolean = abs(a - b) < 0.01f

/** Formats a playback speed like `1x`, `1.25x`, `1.5x`, `2x`, `3x`, `0.5x`. */
internal fun raftVideoSpeedLabel(rate: Float): String {
    val safe = if (rate.isFinite()) rate.coerceAtLeast(0.25f) else 1f
    val hundredths = (safe * 100f).roundToInt()
    val whole = hundredths / 100
    val frac = hundredths % 100
    return when {
        frac == 0 -> "${whole}x"
        frac % 10 == 0 -> "${whole}.${frac / 10}x"
        else -> "${whole}.${frac.toString().padStart(2, '0')}x"
    }
}

/**
 * The temporary speed of a right-half long-press: at least [RaftVideoLongPressSpeedRate], never
 * slower than the speed the user already picked.
 */
internal fun raftVideoLongPressTargetRate(baseRate: Float): Float {
    val safeBase = if (baseRate.isFinite()) baseRate.coerceAtLeast(0.25f) else 1f
    return maxOf(safeBase, RaftVideoLongPressSpeedRate)
}

/**
 * The speed of a held long-press after sliding [dragDeltaPx] horizontally (positive: toward the end
 * of the reading direction, i.e. right in LTR) with one [RaftVideoLongPressSlideRates] step every
 * [stepPx]. The slide starts on the rate closest to [startRate] (the long-press target), needs a full
 * step before it moves, and stays within the slide rates.
 */
internal fun raftVideoLongPressSlideRate(
    startRate: Float,
    dragDeltaPx: Float,
    stepPx: Float,
): Float {
    val rates = RaftVideoLongPressSlideRates
    val safeStart = raftVideoNormalizedRate(startRate)
    val startIndex = rates.indices.minByOrNull { abs(rates[it] - safeStart) } ?: 0
    if (!dragDeltaPx.isFinite() || !stepPx.isFinite() || stepPx <= 0f) return rates[startIndex]
    val steps = (dragDeltaPx / stepPx).toInt()
    return rates[(startIndex + steps).coerceIn(0, rates.lastIndex)]
}

/**
 * The speed the user picked for one video card (iOS: the AVPlayer menu or the VLC speed button), kept
 * across dormant eviction and wake (a fresh native player) like the Android view keeps `uiState.rate`.
 * Lives with the card's composition only: a new video, or the card leaving composition, starts at 1x.
 */
internal class RaftVideoSpeedMemory {
    var pickedRate: Float? = null
        private set

    private var appliedHostRate: Float? = null

    /** Remembers a speed the user picked in the player. */
    fun remember(rate: Float) {
        if (rate.isFinite() && rate > 0f) pickedRate = raftVideoNormalizedRate(rate)
    }

    /**
     * The rate to apply for a host `rate` value, or null when nothing should change: a picked speed
     * wins over the host's unchanged default, and a host change (none today: hosts pass 1x) wins over
     * the pick.
     */
    fun rateForHost(hostRate: Float): Float? {
        val normalized = raftVideoNormalizedRate(hostRate)
        val previous = appliedHostRate
        if (previous != null && raftVideoSameRate(previous, normalized)) return null
        appliedHostRate = normalized
        val picked = pickedRate
        if (previous == null && picked != null) return picked
        pickedRate = null
        return normalized
    }

    /** A fresh native player for the same card (dormant wake) applies the host rate again. */
    fun resetHostRate() {
        appliedHostRate = null
    }
}

/** The localized long-press pill text for [rate] from [texts] (by speed), or the bare speed label. */
internal fun raftVideoSpeedBadgeText(
    texts: Map<Float, String>,
    rate: Float,
): String = texts.entries.firstOrNull { raftVideoSameRate(it.key, rate) }?.value ?: raftVideoSpeedLabel(rate)

/**
 * The temporary long-press speed of one iOS AVPlayer session (inline or full screen): what to play at
 * when the hold starts, what to restore when it ends, and a speed picked while holding, which ends
 * the hold at once (its pill goes away) so the pick is what keeps playing after the finger lifts.
 */
internal class RaftVideoHoldSpeed {
    var holding: Boolean = false
        private set

    /** The speed the hold returns to: the session speed when it began, or a speed picked during it. */
    var baseRate: Float = 1f
        private set

    /** Starts a hold from [sessionRate]: the rate to play at, or null when a hold is already on. */
    fun begin(sessionRate: Float): Float? {
        if (holding) return null
        baseRate = raftVideoNormalizedRate(sessionRate)
        holding = true
        return raftVideoLongPressTargetRate(baseRate)
    }

    /** The finger lifted (or the hold was interrupted): the rate to restore, or null when not holding. */
    fun end(): Float? {
        if (!holding) return null
        holding = false
        return baseRate
    }

    /**
     * The user picked [rate] (the speed menu, or the host): it becomes the base speed, and a hold in
     * progress ends. True when that ended a hold: hide its pill and play at [rate] now.
     */
    fun pick(rate: Float): Boolean {
        baseRate = raftVideoNormalizedRate(rate)
        val endedHold = holding
        holding = false
        return endedHold
    }
}
