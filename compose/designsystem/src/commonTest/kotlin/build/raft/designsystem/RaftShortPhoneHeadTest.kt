package build.raft.designsystem

import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.theme.RaftControlMetrics
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.raftControlMetrics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Short-phone header sizing (raft-design #1644 `short-head:`, Kirby 2026-12-08
 * #proj-mobile:e87c283e): in the phone layout ([RaftScale.Compact]), screens shorter than 700dp
 * (iPhone SE 667, iPhone Duo outer 678) take the 48dp short head with 27dp `Sm` head avatar while
 * keeping 44dp phone bar buttons; standard phones (~844) stay 56dp.
 */
class RaftShortPhoneHeadTest {
    @Test
    fun shortPhoneScreenHeightThresholdIsStrictlyUnder700Dp() {
        assertEquals(700.dp, RaftScale.ShortPhoneMaxScreenHeight)
        assertTrue(RaftScale.isShortPhoneScreen(667.dp), "iPhone SE (667dp)")
        assertTrue(RaftScale.isShortPhoneScreen(678.dp), "iPhone Duo outer (678dp)")
        assertTrue(RaftScale.isShortPhoneScreen(699.dp), "699dp is under 700dp")
        assertFalse(RaftScale.isShortPhoneScreen(700.dp), "700dp keeps standard 56dp head")
        assertFalse(RaftScale.isShortPhoneScreen(844.dp), "standard iPhone (844dp)")
        assertFalse(RaftScale.isShortPhoneScreen(0.dp), "unmeasured 0dp does not shrink head")
    }

    @Test
    fun controlMetricsSelects48DpHeadOnlyForCompactShortPhone() {
        val shortPhone = raftControlMetrics(RaftScale.Compact, RaftPointerInput.Touch, shortHead = true)
        assertEquals(RaftControlMetrics.MobilePhoneShortHead, shortPhone)
        assertEquals(48.dp, shortPhone.headHeight)
        assertEquals(RaftAvatarSize.Sm, shortPhone.headAvatar)
        assertEquals(44.dp, shortPhone.barButtonSize)
        assertEquals(null, shortPhone.sidebarRowHeight)

        val normalPhone = raftControlMetrics(RaftScale.Compact, RaftPointerInput.Touch, shortHead = false)
        assertEquals(RaftControlMetrics.Mobile, normalPhone)
        assertEquals(56.dp, normalPhone.headHeight)
        assertEquals(RaftAvatarSize.Md, normalPhone.headAvatar)

        // Wide touch already uses MobileShortHead (48dp with 36dp bar buttons) regardless of shortHead.
        val wideTouch = raftControlMetrics(RaftScale.Wide, RaftPointerInput.Touch, shortHead = true)
        assertEquals(RaftControlMetrics.MobileShortHead, wideTouch)
        assertEquals(48.dp, wideTouch.headHeight)
        assertEquals(36.dp, wideTouch.barButtonSize)

        // Desktop keeps 44dp regardless of shortHead.
        val desktop = raftControlMetrics(RaftScale.Wide, RaftPointerInput.Fine, shortHead = true)
        assertEquals(RaftControlMetrics.Desktop, desktop)
        assertEquals(44.dp, desktop.headHeight)
    }
}
