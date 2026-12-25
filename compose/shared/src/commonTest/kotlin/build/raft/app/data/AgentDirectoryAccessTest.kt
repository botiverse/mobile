@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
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
    fun ownersAndAdminsReadFullDetailWhileMembersAndUnknownRolesAreCreatorGated() {
        listOf("owner", "admin", " Owner ", "ADMIN").forEach { role ->
            assertEquals(AgentDetailReadScope.Full, agentDetailReadScopeFor(role), "role=$role")
        }
        listOf("member", " Member ", "", "   ", null, "unknown").forEach { role ->
            assertEquals(AgentDetailReadScope.PrivateIfCreator, agentDetailReadScopeFor(role), "role=$role")
        }
    }

    @Test
    fun canInspectAgentPrivateSurfacesMatchesSlockRuleAndFailsClosed() {
        // Owner and admin inspect any non-bounded agent.
        assertTrue(canInspectAgentPrivateSurfaces("owner", "user-1", creatorType = null, creatorId = null))
        assertTrue(canInspectAgentPrivateSurfaces("admin", "user-1", creatorType = "user", creatorId = "user-other"))

        // Guest and bounded channel_summary projections are always refused, even for a creator/owner.
        assertFalse(canInspectAgentPrivateSurfaces("guest", "user-1", creatorType = "user", creatorId = "user-1"))
        assertFalse(
            canInspectAgentPrivateSurfaces(
                serverRole = "owner",
                currentUserId = "user-1",
                creatorType = "user",
                creatorId = "user-1",
                profileProjection = "channel_summary",
            )
        )

        // Plain member: allowed only when proven to be the human creator (`creatorType == "user"`).
        assertTrue(canInspectAgentPrivateSurfaces("member", "user-1", creatorType = "user", creatorId = "user-1"))
        assertFalse(canInspectAgentPrivateSurfaces("member", "user-1", creatorType = "user", creatorId = "user-2"))
        assertFalse(canInspectAgentPrivateSurfaces("member", "user-1", creatorType = "agent", creatorId = "user-1"))

        // Fail-closed when creator metadata or viewer identity is missing/blank.
        assertFalse(canInspectAgentPrivateSurfaces("member", "user-1", creatorType = null, creatorId = "user-1"))
        assertFalse(canInspectAgentPrivateSurfaces("member", "user-1", creatorType = "user", creatorId = null))
        assertFalse(canInspectAgentPrivateSurfaces("member", "user-1", creatorType = null, creatorId = null))
        assertFalse(canInspectAgentPrivateSurfaces("member", null, creatorType = "user", creatorId = "user-1"))
        assertFalse(canInspectAgentPrivateSurfaces("member", "  ", creatorType = "user", creatorId = "user-1"))
        assertFalse(canInspectAgentPrivateSurfaces(null, "user-1", creatorType = null, creatorId = null))
        assertTrue(canInspectAgentPrivateSurfaces(null, "user-1", creatorType = "user", creatorId = "user-1"))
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
