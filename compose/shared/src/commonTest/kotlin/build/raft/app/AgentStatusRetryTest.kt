package build.raft.app

import build.raft.app.data.AgentBlockedState
import build.raft.app.members.membersMigrationPlacesWithoutSource
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentProviderLimitHoldKind
import build.raft.app.model.AgentSpawnFailure
import build.raft.app.model.AgentStatus
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Web `agentNeedsManualRestart` (botiverse/slock #13345 utils/activity.ts, and its cases in
 * agentRuntimeErrorBanner.behavior.test.tsx): which statuses get Retry.
 */
class AgentStatusRetryTest {
    private fun needs(
        status: AgentStatus?,
        detailKind: String? = null,
        spawnFailure: AgentSpawnFailure? = null,
        runtimeErrorClass: String? = null,
        external: Boolean = false,
        blocked: AgentBlockedState? = null,
        likelyOnline: Boolean = false,
        deliveryHold: AgentDeliveryHold? = null,
    ) = agentNeedsManualRestart(
        status = status,
        detailKind = detailKind,
        spawnFailure = spawnFailure,
        runtimeErrorClass = runtimeErrorClass,
        external = external,
        blocked = blocked,
        likelyOnline = likelyOnline,
        deliveryHold = deliveryHold,
    )

    @Test
    fun theErrorLightGetsRetryExceptARateLimit() {
        assertTrue(needs(AgentStatus.Error))
        assertTrue(needs(AgentStatus.Error, runtimeErrorClass = "AuthError"))
        assertFalse(needs(AgentStatus.Error, runtimeErrorClass = "RateLimitError"), "a restart cannot lift a rate limit")
    }

    @Test
    fun aFailedStartOnlyOnceTheServerPausedItAndNeverForOneOnlyResetFixes() {
        assertFalse(
            needs(AgentStatus.Offline, "runtime_unavailable", AgentSpawnFailure("runtime_start_timeout", autoRestartPaused = false)),
            "the server is still retrying: a tap would race its start"
        )
        assertTrue(needs(AgentStatus.Offline, "runtime_unavailable", AgentSpawnFailure("runtime_not_found", autoRestartPaused = true)))
        assertTrue(needs(AgentStatus.Offline, "runtime_unavailable", AgentSpawnFailure("agent_folder_unreachable", autoRestartPaused = true)))
        assertTrue(needs(AgentStatus.Error, "runtime_unavailable", AgentSpawnFailure("agent_folder_unreachable", autoRestartPaused = true)))
        assertFalse(needs(AgentStatus.Offline, "runtime_unavailable", AgentSpawnFailure("agent_folder_unreachable", autoRestartPaused = false)))
        assertFalse(needs(AgentStatus.Error, "runtime_unavailable", AgentSpawnFailure("agent_folder_unreachable", autoRestartPaused = false)))
        assertFalse(needs(AgentStatus.Offline, "runtime_unavailable", AgentSpawnFailure("session_needs_reset", autoRestartPaused = true)))
        assertFalse(needs(AgentStatus.Offline, "runtime_unavailable", AgentSpawnFailure("session_runtime_mismatch", autoRestartPaused = true)))
    }

    @Test
    fun noRetryForAnAgentThatWakesByItselfOrCannotBeReached() {
        assertFalse(needs(AgentStatus.Offline), "plainly offline: it wakes on its next message")
        assertFalse(needs(AgentStatus.Offline, detailKind = "stopped"))
        assertFalse(needs(AgentStatus.Online))
        assertFalse(needs(AgentStatus.Working))
        assertFalse(needs(null))
        assertFalse(needs(AgentStatus.Error, external = true), "an external agent's runtime is not Raft's to restart")
        assertFalse(needs(AgentStatus.Error, blocked = AgentBlockedState.ComputerAccessRevoked), "a restart cannot reach a revoked Computer")
        assertFalse(needs(null, likelyOnline = true))
    }

    @Test
    fun quotaExhaustedDeliveryHoldGetsRetryButTransientRateLimitDoesNot() {
        val quotaHold =
            AgentDeliveryHold(
                reason = AgentDeliveryHoldReason.ProviderLimit,
                providerLimitDetail = AgentProviderLimitHoldKind.QuotaExhausted,
                untilMs = 1_795_442_700_000L,
                since = 1_795_424_400_000L,
            )
        val rateLimitHold =
            AgentDeliveryHold(
                reason = AgentDeliveryHoldReason.ProviderLimit,
                providerLimitDetail = AgentProviderLimitHoldKind.TransientRateLimit,
                untilMs = 1_795_442_700_000L,
                since = 1_795_424_400_000L,
            )
        val unknownProviderHold =
            AgentDeliveryHold(
                reason = AgentDeliveryHoldReason.ProviderLimit,
                providerLimitDetail = null,
                untilMs = 1_795_442_700_000L,
                since = 1_795_424_400_000L,
            )

        assertTrue(needs(AgentStatus.Online, deliveryHold = quotaHold))
        assertTrue(needs(AgentStatus.Working, deliveryHold = quotaHold))
        assertFalse(needs(AgentStatus.Online, deliveryHold = rateLimitHold))
        assertFalse(needs(AgentStatus.Online, deliveryHold = unknownProviderHold))
        assertFalse(needs(AgentStatus.Online, external = true, deliveryHold = quotaHold))
        assertFalse(needs(AgentStatus.Online, blocked = AgentBlockedState.ComputerAccessRevoked, deliveryHold = quotaHold))
        assertFalse(needs(AgentStatus.Online, likelyOnline = true, deliveryHold = quotaHold))
    }

    @Test
    fun aRevokedComputersAgentIsPlacedWithoutItsSource() {
        assertTrue(membersMigrationPlacesWithoutSource("byoc", AgentBlockedState.ComputerAccessRevoked))
        assertTrue(membersMigrationPlacesWithoutSource(null, AgentBlockedState.ComputerAccessRevoked))
        assertFalse(membersMigrationPlacesWithoutSource("hosted", AgentBlockedState.ComputerAccessRevoked))
        assertFalse(membersMigrationPlacesWithoutSource("byoc", null))
    }
}
