package build.raft.designsystem.haptics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The least time between two [RaftHaptics.tick]s of one control: a fast drag across many steps
 * would otherwise blur into one long buzz on a weaker motor (#467, Android calibration list).
 */
val RaftTickMinInterval: Duration = 25.milliseconds

/**
 * How far back under its trigger a gesture must go before crossing it again buzzes again
 * (#467: no repeated buzz while a finger hovers at a threshold).
 */
val RaftThresholdHysteresis: Dp = 12.dp

/**
 * The [RaftHaptics.tick] of a stepped control (a stepped slider, a wheel). Only on the frame
 * something takes effect: [step] ticks when the user moves the control to a value other than the
 * last one it ticked for, at most once per [minInterval]. [sync] follows the value the control
 * shows, so a value the caller set itself does not tick and a value the caller refused does not
 * tick again on every move.
 */
class RaftStepTick(
    private val haptics: RaftHaptics,
    private val minInterval: Duration = RaftTickMinInterval,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private var last: Any? = null
    private var synced: Any? = null
    private var hasSynced = false
    private var lastTick: TimeMark? = null

    /** The value the control now shows (call on each composition). */
    fun sync(value: Any?) {
        if (!hasSynced || value != synced) {
            hasSynced = true
            synced = value
            last = value
        }
    }

    /** A drag on the control begins: warms the iOS generator so the first tick is on time. */
    fun prepare() {
        haptics.prepare()
    }

    /** The user moved the control to [value]; ticks when that is a new step. True when it ticked. */
    fun step(value: Any?): Boolean {
        if (value == last) return false
        last = value
        val mark = lastTick
        if (mark != null && mark.elapsedNow() < minInterval) return false
        lastTick = timeSource.markNow()
        haptics.tick()
        return true
    }
}

/**
 * The [RaftHaptics.threshold] of a continuous gesture (a swipe to an action, a pull that acts).
 * Only on the frame something takes effect: [update] buzzes on the move that carries the gesture
 * past its trigger, never on release, and not again until the gesture has gone [hysteresisPx]
 * back under the trigger. [start] seeds it where a gesture begins (and warms the iOS generator), so
 * one that starts past the trigger does not buzz. In a composable, [rememberRaftThresholdHaptic].
 */
class RaftThresholdHaptic(private val haptics: RaftHaptics, private val hysteresisPx: Float) {
    private var past = false

    /** A gesture begins at [distancePx] toward a trigger at [thresholdPx]: no buzz. */
    fun start(distancePx: Float, thresholdPx: Float) {
        past = thresholdPx > 0f && distancePx >= thresholdPx
        haptics.prepare()
    }

    /** The gesture moved to [distancePx]; buzzes when this move crosses [thresholdPx]. True when it buzzed. */
    fun update(distancePx: Float, thresholdPx: Float): Boolean {
        if (thresholdPx <= 0f) return false
        if (!past && distancePx >= thresholdPx) {
            past = true
            haptics.threshold()
            return true
        }
        if (past && distancePx < thresholdPx - hysteresisPx) past = false
        return false
    }

    /** The gesture ended. */
    fun reset() {
        past = false
    }
}

/**
 * The [RaftHaptics.tick] of a toggle that follows the platform's switch. Only on the frame
 * something takes effect: after the user asked for a toggle ([requested]), it ticks on the
 * composition that shows the new value ([shown]: the knob starts to slide), not on the tap and not
 * when the caller sets the value itself or refuses the toggle.
 */
class RaftToggleTick(private val haptics: RaftHaptics) {
    private var pending = false
    private var hasShown = false
    private var last = false

    /** The user tapped the toggle. */
    fun requested() {
        pending = true
    }

    /** The toggle now shows [checked] (call after each composition). True when it ticked. */
    fun shown(checked: Boolean): Boolean {
        val changed = hasShown && checked != last
        hasShown = true
        last = checked
        val tick = changed && pending
        pending = false
        if (tick) haptics.tick()
        return tick
    }
}

/** A [RaftThresholdHaptic] on this view's [RaftHaptics], with the [RaftThresholdHysteresis] dead zone. */
@Composable
fun rememberRaftThresholdHaptic(): RaftThresholdHaptic {
    val haptics = rememberRaftHaptics()
    val hysteresisPx = with(LocalDensity.current) { RaftThresholdHysteresis.toPx() }
    return remember(haptics, hysteresisPx) { RaftThresholdHaptic(haptics, hysteresisPx) }
}

/** A [RaftStepTick] on this view's [RaftHaptics]. */
@Composable
fun rememberRaftStepTick(): RaftStepTick {
    val haptics = rememberRaftHaptics()
    return remember(haptics) { RaftStepTick(haptics) }
}
