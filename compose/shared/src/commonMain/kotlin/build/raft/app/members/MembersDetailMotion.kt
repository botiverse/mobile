package build.raft.app.members

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.DisposableEffectResult
import androidx.compose.runtime.DisposableEffectScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.nav.LocalRaftStackPageInMotion
import kotlinx.coroutines.CoroutineScope

/**
 * Maximum number of below-the-fold created-agent rows composed eagerly while the member detail
 * push slide is still in flight. Once [LocalRaftStackPageInMotion] settles, the full list renders.
 */
internal const val MemberDetailMotionVisibleCreatedAgentsCap = 6

/**
 * Threshold above which below-the-fold agent skill groups wait for the push slide to settle before
 * composing their nested rows.
 */
internal const val MemberDetailMotionEagerSkillsCap = 6

/**
 * Pure helper computing how many items to compose immediately vs after push-slide settle.
 * When [motionSettled] is true (including all static/visual captures where
 * [LocalRaftStackPageInMotion] is false), returns the full [totalCount].
 */
internal fun memberDetailMotionDeferredCount(
    totalCount: Int,
    motionSettled: Boolean,
    inMotionCap: Int,
): Int {
    if (totalCount <= 0) return 0
    if (motionSettled) return totalCount
    return minOf(totalCount, inMotionCap.coerceAtLeast(0))
}

/**
 * One-way latch that becomes true once the enclosing push slide finishes
 * ([LocalRaftStackPageInMotion] turns false), so pop-back animations never cancel or collapse
 * already-settled content.
 */
@Composable
internal fun rememberMemberDetailMotionSettled(): Boolean {
    val settledLatch = remember { booleanArrayOf(false) }
    val settledOnce = settledLatch[0] || !LocalRaftStackPageInMotion.current
    if (settledOnce && !settledLatch[0]) {
        SideEffect { settledLatch[0] = true }
    }
    return settledOnce
}

/**
 * Leaf [LaunchedEffect] gated on the push slide settling so [MemberDetailPageContent] and its
 * section hosts do not subscribe to [LocalRaftStackPageInMotion] invalidations.
 */
@Composable
internal fun MemberDetailAfterMotionEffect(
    vararg keys: Any?,
    block: suspend CoroutineScope.() -> Unit,
) {
    val settledOnce = rememberMemberDetailMotionSettled()
    val currentBlock by rememberUpdatedState(block)
    if (settledOnce) {
        LaunchedEffect(*keys) {
            currentBlock()
        }
    }
}

/**
 * Leaf [DisposableEffect] gated on the push slide settling so non-Frame-1 watchers (such as
 * migration watching) do not dispatch mid-slide recompositions.
 */
@Composable
internal fun MemberDetailAfterMotionDisposableEffect(
    vararg keys: Any?,
    effect: DisposableEffectScope.() -> DisposableEffectResult,
) {
    val settledOnce = rememberMemberDetailMotionSettled()
    val currentEffect by rememberUpdatedState(effect)
    if (settledOnce) {
        DisposableEffect(*keys) {
            currentEffect()
        }
    }
}
