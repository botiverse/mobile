package build.raft.designsystem

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.raftAvatarOriginMetrics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** raft-ui 0.120.10 `AvatarOrigin`: the mark's size steps with the avatar's. */
class RaftAvatarOriginMetricsTest {
    @Test
    fun theMarkIsATileWithAnInitialFromMdUp() {
        val md = raftAvatarOriginMetrics(RaftAvatarSize.Md, hasLogo = false)
        assertFalse(md.round)
        assertEquals(14.dp, md.edge)
        assertEquals(1.5.dp, md.overhang)
        assertEquals(8.sp, md.initialSize)
        assertEquals(19.dp, raftAvatarOriginMetrics(RaftAvatarSize.Lg, hasLogo = false).edge)
        assertEquals(19.dp, raftAvatarOriginMetrics(RaftAvatarSize.Xl, hasLogo = false).edge)
    }

    @Test
    fun aSmallAvatarsMarkIsRoundAndGrowsForALogo() {
        listOf(RaftAvatarSize.Sm, RaftAvatarSize.Xs, RaftAvatarSize.Xxs, RaftAvatarSize.Xxxs).forEach { size ->
            assertTrue(raftAvatarOriginMetrics(size, hasLogo = false).round, size.name)
            assertEquals(10.dp, raftAvatarOriginMetrics(size, hasLogo = true).edge, size.name)
        }
        assertEquals(7.dp, raftAvatarOriginMetrics(RaftAvatarSize.Xs, hasLogo = false).edge)
        assertEquals(6.dp, raftAvatarOriginMetrics(RaftAvatarSize.Xxxs, hasLogo = false).edge)
    }
}
