package build.raft.app

import build.raft.app.shell.RaftAppShellBodyNotice
import build.raft.app.shell.RaftAppShellUpdateStage
import build.raft.app.shell.resolveRaftAppShellBodyNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RaftAppShellBodyNoticesTest {
    private fun notice(
        topLevelPage: Boolean = true,
        offline: Boolean = false,
        update: RaftAppShellUpdateStage = RaftAppShellUpdateStage.None,
        kill: Boolean = false,
    ) = resolveRaftAppShellBodyNotice(topLevelPage, offline, update, kill)

    @Test
    fun oneNoticeByPriorityOnAMainTab() {
        assertNull(notice())
        assertEquals(RaftAppShellBodyNotice.AppUpdateAvailable, notice(update = RaftAppShellUpdateStage.Available))
        assertEquals(RaftAppShellBodyNotice.BackgroundKill, notice(update = RaftAppShellUpdateStage.Available, kill = true))
        assertEquals(RaftAppShellBodyNotice.AppUpdateReady, notice(update = RaftAppShellUpdateStage.ReadyToComplete, kill = true))
        for (stage in RaftAppShellUpdateStage.entries) {
            assertEquals(RaftAppShellBodyNotice.Offline, notice(offline = true, update = stage, kill = true), "stage=$stage")
        }
    }

    @Test
    fun otherPagesNeverSayAnUpdateAndKeepTheBackgroundKillNotice() {
        for (stage in RaftAppShellUpdateStage.entries) {
            assertNull(notice(topLevelPage = false, update = stage), "stage=$stage")
            assertEquals(
                RaftAppShellBodyNotice.BackgroundKill,
                notice(topLevelPage = false, update = stage, kill = true),
                "stage=$stage",
            )
        }
    }
}
