package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AgentDirectoryAccessTest {
    @Test
    fun aGuestReadsAnAgentsPublicProfileOnly() {
        assertEquals(AgentDetailReadScope.PublicProfile, agentDetailReadScopeFor("guest"))
        assertEquals(AgentDetailReadScope.PublicProfile, agentDetailReadScopeFor(" Guest "))
    }

    @Test
    fun membersAndUnknownRolesReadTheFullDetail() {
        listOf("owner", "admin", "member", "", null).forEach { role ->
            assertEquals(AgentDetailReadScope.Full, agentDetailReadScopeFor(role), "role=$role")
        }
    }

    @Test
    fun channelSummaryIsTheBoundedPublicProjection() {
        assertTrue(isChannelSummaryProjection("channel_summary"))
        assertTrue(isChannelSummaryProjection(" CHANNEL_SUMMARY "))
        assertFalse(isChannelSummaryProjection(null))
        assertFalse(isChannelSummaryProjection(""))
        assertTrue(isGuestServerRole("guest"))
        assertFalse(isGuestServerRole("member"))
    }
}
