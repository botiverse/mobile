package build.raft.app

import build.raft.app.data.AgentCardOrigin
import build.raft.app.data.AgentCardOriginLoginState
import build.raft.app.members.membersAgentCardOriginCanCancel
import build.raft.app.members.membersAgentCardOriginLoginState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MembersAgentCardOriginTest {
    private val run = AgentCardOrigin(runByAgentId = "a", loginState = AgentCardOriginLoginState.Waiting, canCancelLogin = true)

    @Test
    fun theLoginLineBelongsToAnAgentRunOriginOnly() {
        assertEquals(AgentCardOriginLoginState.Waiting, membersAgentCardOriginLoginState(run, cancelledHere = false))
        assertNull(membersAgentCardOriginLoginState(run.copy(runByAgentId = null), cancelledHere = false))
        assertNull(membersAgentCardOriginLoginState(run.copy(loginState = null), cancelledHere = false))
    }

    @Test
    fun cancelledFromThisPageIsSaidAtOnce() {
        assertEquals(AgentCardOriginLoginState.Cancelled, membersAgentCardOriginLoginState(run, cancelledHere = true))
    }

    @Test
    fun cancelIsOfferedOnlyWhileWaitingAndWhenTheServerSaysSo() {
        assertTrue(membersAgentCardOriginCanCancel(AgentCardOriginLoginState.Waiting, run))
        assertFalse(membersAgentCardOriginCanCancel(AgentCardOriginLoginState.Waiting, run.copy(canCancelLogin = false)))
        assertFalse(membersAgentCardOriginCanCancel(AgentCardOriginLoginState.Claimed, run))
        assertFalse(membersAgentCardOriginCanCancel(AgentCardOriginLoginState.Cancelled, run))
        assertFalse(membersAgentCardOriginCanCancel(null, run))
    }
}
