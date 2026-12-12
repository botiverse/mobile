package build.raft.app.data.realtime

import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberPresenceUpdated
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * `agent:activity` for an agent whose Raft credential the server refuses and its Computer could not
 * renew (botiverse/slock #18895: the idle frame carries `raftCredentialHold`; web
 * raftCredentialRefused.test.ts).
 */
class RealtimeAgentRaftCredentialHoldTest {
    private val oldDaemonText =
        "Can't reach Raft: this agent's Raft credential was revoked, and this Computer could not get it a new one. Restart the agent."

    private fun frame(
        activity: String = "online",
        detailKind: String = "idle",
        carrier: String? = """{ "reason": "raft_credential_refused" }""",
    ): String {
        val hold = if (carrier == null) "" else ""","raftCredentialHold": $carrier"""
        return """
        {
          "agentId": "agent-refused",
          "activity": "$activity",
          "detail": "$oldDaemonText",
          "detailKind": "$detailKind",
          "timestamp": 1782367200000,
          "serverSeq": 7$hold
        }
        """.trimIndent()
    }

    private fun map(payload: String): MemberPresenceUpdated =
        assertIs<MemberPresenceUpdated>(RealtimeEventMapper().map(RealtimeSocketEvents.AgentActivity, payload))

    @Test
    fun theIdleStatusCarriesTheRefusedRaftCredential() {
        val refused = map(frame())
        assertEquals(AgentStatus.Online, refused.agentStatus)
        assertEquals("idle", refused.detailKind)
        assertTrue(refused.raftCredentialRefused)
        assertTrue(
            map(frame(carrier = """{ "reason": "raft_credential_refused", "code": "a_newer_code" }""")).raftCredentialRefused,
            "a code this app does not know still shows it",
        )
    }

    @Test
    fun onlyAnIdleFrameWithTheKnownReasonCarriesIt() {
        assertFalse(map(frame(activity = "working", detailKind = "starting")).raftCredentialRefused, "only an idle frame carries it")
        assertFalse(map(frame(carrier = """{ "reason": "something_else" }""")).raftCredentialRefused, "an unknown reason is none")
        assertFalse(map(frame(carrier = "true")).raftCredentialRefused, "not an object: none")
        assertFalse(map(frame(carrier = null)).raftCredentialRefused, "an older daemon's text only: none")
    }
}
