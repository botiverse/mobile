package build.raft.designsystem

import androidx.compose.ui.unit.DpSize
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
 * Phone header sizing by orientation (artin 2026-12-18 #proj-mobile:158c7b17, replacing
 * raft-design #1644's `< 700dp` rule): in the phone layout ([RaftScale.Compact]), a screen held
 * sideways takes the 48dp short head with 27dp `Sm` head avatar while keeping 44dp phone bar
 * buttons; held upright every phone (iPhone SE, iPhone Duo outer, standard) keeps 56dp.
 */
class RaftShortPhoneHeadTest {
    @Test
    fun phoneTakesShortHeadOnlyWhenHeldSideways() {
        assertFalse(RaftScale.isLandscapePhoneScreen(DpSize(375.dp, 667.dp)), "iPhone SE upright")
        assertFalse(RaftScale.isLandscapePhoneScreen(DpSize(466.dp, 678.dp)), "iPhone Duo outer upright")
        assertFalse(RaftScale.isLandscapePhoneScreen(DpSize(669.dp, 700.dp)), "iPhone Duo inner upright")
        assertFalse(RaftScale.isLandscapePhoneScreen(DpSize(390.dp, 844.dp)), "standard iPhone upright")
        assertFalse(RaftScale.isLandscapePhoneScreen(DpSize(500.dp, 500.dp)), "a square screen counts as upright")
        assertTrue(RaftScale.isLandscapePhoneScreen(DpSize(667.dp, 375.dp)), "iPhone SE sideways")
        assertTrue(RaftScale.isLandscapePhoneScreen(DpSize(678.dp, 466.dp)), "iPhone Duo outer sideways")
        assertTrue(RaftScale.isLandscapePhoneScreen(DpSize(844.dp, 390.dp)), "standard iPhone sideways")
        assertFalse(RaftScale.isLandscapePhoneScreen(DpSize(0.dp, 0.dp)), "unmeasured screen keeps 56dp")
        assertFalse(RaftScale.isLandscapePhoneScreen(DpSize(390.dp, 0.dp)), "unmeasured height keeps 56dp")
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
