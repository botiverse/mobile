package build.raft.app.agents

import build.raft.app.data.CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.codexRealtimeVoiceCallEntryEligibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** slock `agentVoiceCallEntry.ts` on mobile (#wg-mobile-sync:#480): when an agent shows "Call". */
class AgentVoiceCallEntryTest {
    private fun eligible(
        featureEnabled: Boolean = true,
        transportSupported: Boolean = true,
        serverRole: String? = "member",
        canManageAgent: Boolean = true,
        deletedAt: String? = null,
        managedByAppInstallId: String? = null,
        agentStatus: String? = "active",
        machineId: String? = "m-1",
        computerOffline: Boolean = false,
        computerTakesCalls: Boolean = true,
        agentRuntime: String? = "codex",
    ): Boolean =
        codexRealtimeVoiceCallEntryEligibility(
            featureEnabled = featureEnabled,
            serverId = "srv-1",
            serverRole = serverRole,
            canManageAgent = canManageAgent,
            agentId = "agent-1",
            deletedAt = deletedAt,
            managedByAppInstallId = managedByAppInstallId,
            agentStatus = agentStatus,
            machineId = machineId,
            computerOffline = computerOffline,
            computerTakesCalls = computerTakesCalls,
            agentRuntime = agentRuntime,
            transportSupported = transportSupported,
        )

    private fun machine(id: String, status: ComputerStatus = ComputerStatus.Online, codexRealtimeVoice: Boolean = true) =
        ComputerSummary(
            id = id,
            name = "machine-$id",
            status = status,
            statusVersion = 0L,
            apiKeyPrefix = null,
            runtimes = emptyList(),
            daemonVersion = null,
            computerVersion = null,
            isComputer = true,
            hostname = null,
            os = null,
            description = null,
            lastHeartbeat = null,
            createdAt = null,
            codexRealtimeVoice = codexRealtimeVoice,
        )

    @Test
    fun theFlagIsRegisteredUnderTheWebKey() {
        assertEquals("codex_realtime_voice_v0", CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY)
        assertTrue(CODEX_REALTIME_VOICE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
    }

    @Test
    fun aCodexAgentOnACallingComputerThatTheViewerManagesShowsCall() {
        assertTrue(eligible())
        assertTrue(eligible(agentRuntime = " Codex "))
    }

    @Test
    fun eachRuleOfTheWebHidesCall() {
        assertFalse(eligible(featureEnabled = false), "flag off")
        assertFalse(eligible(transportSupported = false), "no transport on this platform")
        assertFalse(eligible(serverRole = "guest"), "guest")
        assertFalse(eligible(serverRole = null), "role unknown")
        assertFalse(eligible(canManageAgent = false), "neither owner/admin nor creator")
        assertFalse(eligible(deletedAt = "2026-12-01T00:00:00Z"), "deleted")
        assertFalse(eligible(managedByAppInstallId = "install-1"), "App bot")
        assertFalse(eligible(agentStatus = "stopped"), "stopped")
        assertFalse(eligible(machineId = null), "no Computer")
        assertFalse(eligible(computerOffline = true), "Computer offline")
        assertFalse(eligible(computerTakesCalls = false), "Computer without codexRealtimeVoice")
        assertFalse(eligible(agentRuntime = "claude"), "not Codex")
        assertFalse(eligible(agentRuntime = null), "runtime unknown")
    }

    @Test
    fun ownersAdminsAndTheCreatorMayCall() {
        assertTrue(viewerMayCallAgent(serverRole = "owner", viewerUserId = "u-1", agentCreatorUserId = "u-2"))
        assertTrue(viewerMayCallAgent(serverRole = "admin", viewerUserId = "u-1", agentCreatorUserId = null))
        assertTrue(viewerMayCallAgent(serverRole = "member", viewerUserId = "u-1", agentCreatorUserId = "u-1"))
        assertFalse(viewerMayCallAgent(serverRole = "member", viewerUserId = "u-1", agentCreatorUserId = "u-2"))
        assertFalse(viewerMayCallAgent(serverRole = "member", viewerUserId = null, agentCreatorUserId = null))
    }

    @Test
    fun theComputerMustBeKnownAndSayItTakesCalls() {
        val machines = listOf(machine("m-1"), machine("m-2", codexRealtimeVoice = false), machine("m-3", ComputerStatus.Offline))
        assertTrue(computerTakesCodexRealtimeCalls("m-1", machines))
        assertFalse(computerTakesCodexRealtimeCalls("m-2", machines))
        assertFalse(computerTakesCodexRealtimeCalls("m-9", machines))
        assertFalse(computerTakesCodexRealtimeCalls(null, machines))
        assertFalse(isComputerOfflineForVoiceCall("m-1", machines))
        assertTrue(isComputerOfflineForVoiceCall("m-3", machines))
        assertFalse(isComputerOfflineForVoiceCall("m-9", machines), "an unknown Computer is not known to be offline")
    }
}
