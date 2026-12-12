package build.raft.app

import build.raft.app.data.AgentBlockedState
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.SharedServerMemberStatus
import build.raft.app.model.AgentStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Web `raftCredentialRefusedOf`, the badge's Retry rule and `displayRunningWorkers` for a refused
 * Raft credential (botiverse/slock #18895: web raftCredentialRefused.test.ts and
 * agentRuntimeSignInNeeded.behavior.test.tsx).
 */
class AgentRaftCredentialRefusedStatusTest {
    @Test
    fun theTypedIdleCarrierOnlyMarksTheOnlineStatus() {
        assertTrue(agentRaftCredentialRefused(AgentStatus.Online, "idle", raftCredentialRefused = true))
        assertFalse(agentRaftCredentialRefused(AgentStatus.Online, "idle", raftCredentialRefused = false), "an older daemon: Online")
        assertFalse(agentRaftCredentialRefused(AgentStatus.Working, "running_command", raftCredentialRefused = true))
        assertFalse(agentRaftCredentialRefused(AgentStatus.Online, "other", raftCredentialRefused = true))
    }

    private fun live(likelyOnline: Boolean = false) =
        SharedServerMemberStatus(
            status = AgentStatus.Online,
            presence = AgentStatus.Online.presence,
            statusLabel = "refused notice",
            detailKind = "idle",
            external = false,
            likelyOnline = likelyOnline,
        ).toRaftAgentStatusIndicatorState()

    private fun summary(refused: Boolean = true) =
        AgentDetailSummary(
            id = "agent-1",
            name = "refused",
            activity = "online",
            activityDetail = "refused notice",
            activityDetailKind = "idle",
            raftCredentialRefused = refused,
        )

    @Test
    fun theAgentPageShowsItExceptForAnExternalHeldOrGuessedAgent() {
        assertTrue(membersAgentRaftCredentialRefused(live(), summary(), external = false, blocked = null))
        assertFalse(membersAgentRaftCredentialRefused(live(), summary(refused = false), external = false, blocked = null))
        assertFalse(membersAgentRaftCredentialRefused(live(), summary(), external = true, blocked = null))
        assertFalse(
            membersAgentRaftCredentialRefused(live(), summary(), external = false, blocked = AgentBlockedState.ComputerUpdateRequired),
        )
        assertFalse(membersAgentRaftCredentialRefused(live(likelyOnline = true), summary(), external = false, blocked = null))
        assertFalse(membersAgentRaftCredentialRefused(live(), null, external = false, blocked = null))
    }

    @Test
    fun aRefusedRaftCredentialNeedsAManualRestart() {
        fun needs(refused: Boolean, external: Boolean = false) =
            agentNeedsManualRestart(
                status = AgentStatus.Online,
                detailKind = "idle",
                spawnFailure = null,
                runtimeErrorClass = null,
                external = external,
                blocked = null,
                likelyOnline = false,
                raftCredentialRefused = refused,
            )
        assertTrue(needs(refused = true))
        assertFalse(needs(refused = false), "a plain Online agent: no Retry")
        assertFalse(needs(refused = true, external = true))
    }

    @Test
    fun aRefusedRaftCredentialHidesRunningWorkers() {
        assertEquals(2, agentRunningWorkersDisplayOf(status = AgentStatus.Online, runningWorkers = 2)?.count)
        assertNull(agentRunningWorkersDisplayOf(status = AgentStatus.Online, runningWorkers = 2, raftCredentialRefused = true))
    }
}
