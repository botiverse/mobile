package build.raft.designsystem

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftAppRailMetrics
import build.raft.designsystem.components.RaftTopBarDefaults
import build.raft.designsystem.components.RaftWorkspaceButtonDefaults
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** #proj-mobile:#631: the top bar's workspace avatar is centred on the rail's items under it. */
class RaftTopBarWorkspaceOverRailTest {
    private fun assertNear(expected: Dp, actual: Dp, what: String) =
        assertTrue(abs(expected.value - actual.value) < 0.01f, "$what: expected $expected, was $actual")

    @Test
    fun theAvatarCentreIsTheRailItemsCentre() {
        listOf(RaftAppRailMetrics.Regular, RaftAppRailMetrics.Compact).forEach { rail ->
            val buttonStart = RaftTopBarDefaults.workspaceButtonStartOverRail(rail.width)
            val avatarCentre = buttonStart + RaftWorkspaceButtonDefaults.ContentInset + RaftWorkspaceButtonDefaults.AvatarSize / 2
            // The rail's items are centred in the rail without its seam.
            val itemCentre = (rail.width - rail.itemSize) / 2 + rail.itemSize / 2
            assertNear(itemCentre, avatarCentre, "rail ${rail.width}")
        }
    }

    @Test
    fun overTheTouchRailTheButtonStarts3dpIn() {
        assertNear(3.dp, RaftTopBarDefaults.workspaceButtonStartOverRail(RaftAppRailMetrics.Regular.width), "56dp rail")
    }
}
