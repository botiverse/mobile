package build.raft.designsystem.motion

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import kotlin.math.PI

/**
 * A spring motion token, given the way Apple and HarmonyOS give theirs: [responseSeconds], the
 * period of the undamped spring (how quickly it gets there), and [dampingRatio] (1 = no overshoot,
 * below 1 a small one). Compose's [spring] takes a stiffness at mass 1 instead:
 * `stiffness = (2π / response)²`, so a 0.5s response is 157.9, Apple's own conversion
 * (https://developer.apple.com/documentation/swiftui/spring: `Spring(duration: 0.5, …)` → stiffness 157.9).
 *
 * A spring, unlike a [RaftMotion.EaseSlide] tween of a fixed length, starts from the velocity the
 * finger let go with, so a fast flick carries on instead of stopping and starting again. Use one
 * where something settles after a drag (a row swiped to its buttons, a sheet released between
 * detents); a tap-driven slide keeps [RaftMotion.EaseSlide]. With reduced motion nothing moves:
 * [specOrSnap].
 */
@Immutable
data class RaftSpring(
    val responseSeconds: Float,
    val dampingRatio: Float,
) {
    init {
        require(responseSeconds > 0f) { "responseSeconds must be > 0, was $responseSeconds" }
        require(dampingRatio > 0f) { "dampingRatio must be > 0, was $dampingRatio" }
    }

    /** Compose's stiffness for [responseSeconds] at mass 1: `(2π / response)²`. */
    val stiffness: Float
        get() {
            val omega = 2.0 * PI / responseSeconds
            return (omega * omega).toFloat()
        }

    /** This spring as a Compose [SpringSpec]. */
    fun <T> spec(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = dampingRatio, stiffness = stiffness, visibilityThreshold = visibilityThreshold)

    /** This spring, or a jump straight to the end with [reducedMotion] (iOS Reduce Motion, Android Remove animations). */
    fun <T> specOrSnap(reducedMotion: Boolean, visibilityThreshold: T? = null): AnimationSpec<T> =
        if (reducedMotion) snap() else spec(visibilityThreshold)

    companion object {
        /**
         * Follow: what tracks or catches up with a finger, and a settle right after a drag where
         * the thing is already nearly there. Response 0.15s, damping 0.86 (stiffness ≈ 1755):
         * SwiftUI `interactiveSpring()` (response 0.15, dampingFraction 0.86,
         * https://developer.apple.com/documentation/swiftui/animation/interactivespring(response:dampingfraction:blendduration:))
         * and HarmonyOS `responsiveSpringMotion` (跟手, 0.15 / 0.86, OpenHarmony
         * `js-apis-curve.md`), the same numbers on both.
         */
        val Follow: RaftSpring = RaftSpring(responseSeconds = 0.15f, dampingRatio = 0.86f)

        /**
         * Default: a surface or row settling to where a released drag sends it. Response 0.5s,
         * damping 0.85 (stiffness ≈ 157.9, a barely visible overshoot): between SwiftUI `spring()`
         * (response 0.5, dampingFraction 0.825,
         * https://developer.apple.com/documentation/swiftui/animation/spring(response:dampingfraction:blendduration:))
         * and HarmonyOS `springMotion` (0.55 / 0.825), a little more damped so a settle never
         * visibly wobbles.
         */
        val Default: RaftSpring = RaftSpring(responseSeconds = 0.5f, dampingRatio = 0.85f)
    }
}
