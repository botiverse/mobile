package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Task #150 (Hands 6604f4c4): an unreachable API host must not be hammered by every page switch.
 */
class RaftHostReachabilityGateTest {
    private var now = 0L
    private fun gate() = RaftHostReachabilityGate(nowMillis = { now })

    @Test
    fun onlyDnsAndConnectFailuresWithoutStatusCountAsUnreachable() {
        assertTrue(failure("DNS").isHostUnreachableFailure())
        assertTrue(failure("CONNECT").isHostUnreachableFailure())
        assertFalse(failure("TIMEOUT").isHostUnreachableFailure())
        assertFalse(failure("TLS").isHostUnreachableFailure())
        assertFalse(failure("CANCELLED").isHostUnreachableFailure())
        assertFalse(HomeNetworkResponse(code = 0, bodyText = null).isHostUnreachableFailure())
        assertFalse(HomeNetworkResponse(code = 503, bodyText = null, transportDiagnostics = "kind=DNS").isHostUnreachableFailure())
    }

    @Test
    fun aSuccessOrAnyHttpStatusInBetweenResetsTheCount() {
        val gate = gate()
        gate.record(failure("DNS"), probe = false)
        gate.record(failure("DNS"), probe = false)
        gate.record(HomeNetworkResponse(code = 500, bodyText = null), probe = false)
        gate.record(failure("DNS"), probe = false)
        gate.record(failure("DNS"), probe = false)
        assertFalse(gate.isOpen)
    }

    @Test
    fun aProbeThatGetsAnyHttpResponseClosesTheGate() {
        val gate = gate()
        repeat(3) { gate.record(failure("CONNECT"), probe = false) }
        now += 1_000
        assertEquals(RaftHostReachabilityGate.Admission.Proceed(probe = true), gate.admit())
        gate.record(HomeNetworkResponse(code = 401, bodyText = null), probe = true)
        assertFalse(gate.isOpen)
        assertEquals(RaftHostReachabilityGate.Admission.Proceed(probe = false), gate.admit())
    }

    @Test
    fun anAbandonedOrInconclusiveProbeLetsTheNextRequestProbe() {
        val gate = gate()
        repeat(3) { gate.record(failure("DNS"), probe = false) }
        now += 1_000
        assertEquals(RaftHostReachabilityGate.Admission.Proceed(probe = true), gate.admit())
        gate.abandon(probe = true)
        assertEquals(RaftHostReachabilityGate.Admission.Proceed(probe = true), gate.admit())
        gate.record(failure("TIMEOUT"), probe = true)
        assertEquals(RaftHostReachabilityGate.Admission.Proceed(probe = true), gate.admit())
    }

    @Test
    fun networkAvailableClosesEveryGateAndGatesAreSeparatePerEnvironment() {
        val gates = RaftHostReachabilityGates { gate() }
        val production = gates.forBaseUrl("https://api.raft.build/")
        repeat(3) { production.record(failure("DNS"), probe = false) }
        assertTrue(gates.forBaseUrl("https://api.raft.build").isOpen)
        assertFalse(gates.forBaseUrl("https://staging.api.raft.build").isOpen)
        gates.onNetworkAvailable()
        assertFalse(production.isOpen)
        assertEquals(1L, production.currentNetworkEpoch)
    }

    @Test
    fun preRecoveryInFlightFailuresFromPreviousEpochDoNotTripGateAfterNetworkAvailable() {
        val gate = gate()
        val preRecoveryAdmissions = List(5) { assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit()) }
        assertTrue(preRecoveryAdmissions.all { it.epoch == 0L && !it.probe })

        // OS reports network restored: epoch advances and gate resets.
        gate.onNetworkAvailable()
        assertEquals(1L, gate.currentNetworkEpoch)
        assertFalse(gate.isOpen)

        // All 5 pre-recovery in-flight requests fail with DNS 24ms later: must NOT trip the gate.
        preRecoveryAdmissions.forEach { admission ->
            gate.record(failure("DNS"), probe = admission.probe, epoch = admission.epoch)
        }
        assertFalse(gate.isOpen)
        val foreground = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit(allowForegroundProbe = true))
        assertEquals(1L, foreground.epoch)
        assertFalse(foreground.probe)

        // Fresh failures in the new epoch (epoch 1) DO still trip the gate normally.
        repeat(3) {
            val fresh = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit())
            assertEquals(1L, fresh.epoch)
            gate.record(failure("DNS"), probe = fresh.probe, epoch = fresh.epoch)
        }
        assertTrue(gate.isOpen)
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit())
    }

    @Test
    fun staleProbeFailureOrAbandonFromOldEpochDoesNotClobberNewEpochProbeSlot() {
        val gate = gate()
        repeat(3) { gate.record(failure("DNS"), probe = false, epoch = 0L) }
        now += 1_000L
        val oldProbe = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit())
        assertTrue(oldProbe.probe)
        assertEquals(0L, oldProbe.epoch)

        // Network recovers -> epoch 1, then fails again -> gate opens in epoch 1 and admits epoch-1 probe.
        gate.onNetworkAvailable()
        repeat(3) { gate.record(failure("DNS"), probe = false, epoch = 1L) }
        now += 1_000L
        val newProbe = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit())
        assertTrue(newProbe.probe)
        assertEquals(1L, newProbe.epoch)

        // Stale epoch-0 probe abandons or fails: must NOT release epoch-1's in-flight probe slot.
        gate.abandon(probe = oldProbe.probe, epoch = oldProbe.epoch)
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit(allowForegroundProbe = true))
        gate.record(failure("DNS"), probe = oldProbe.probe, epoch = oldProbe.epoch)
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit(allowForegroundProbe = true))

        // Completing the epoch-1 probe with HTTP 200 closes the gate.
        gate.record(HomeNetworkResponse(code = 200, bodyText = "{}"), probe = newProbe.probe, epoch = newProbe.epoch)
        assertFalse(gate.isOpen)
    }

    @Test
    fun foregroundGetsControlledSingleFlightProbeWhileBackgroundStaysBlocked() {
        val gate = gate()
        // Background requests trip the gate open (1s cooldown).
        repeat(3) {
            val bg = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit(allowForegroundProbe = false))
            gate.record(failure("DNS"), probe = bg.probe, epoch = bg.epoch, isForeground = false)
        }
        assertTrue(gate.isOpen)
        // Background requests remain blocked inside the cooldown window.
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit(allowForegroundProbe = false))

        // First user-initiated Foreground request gets a single-flight probe immediately.
        val fgProbe = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit(allowForegroundProbe = true))
        assertTrue(fgProbe.probe)
        // A second concurrent Foreground request is blocked while the single-flight probe is in flight.
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit(allowForegroundProbe = true))
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit(allowForegroundProbe = false))

        // When the Foreground probe succeeds, the gate closes immediately for all priorities.
        gate.record(HomeNetworkResponse(code = 200, bodyText = "{}"), probe = fgProbe.probe, epoch = fgProbe.epoch, isForeground = true)
        assertFalse(gate.isOpen)
        assertEquals(RaftHostReachabilityGate.Admission.Proceed(probe = false, epoch = 0L), gate.admit(allowForegroundProbe = false))
    }

    @Test
    fun failedForegroundProbeEnforcesCooldownAndPreventsRequestStormsOffline() {
        val gate = gate()
        // Background trips the gate open at t=0 (bg cooldown 1s).
        repeat(3) { gate.record(failure("DNS"), probe = false, epoch = 0L, isForeground = false) }

        // First Foreground probe runs at t=0 and fails -> bg cooldown doubles to 2s, fg cooldown is 1s.
        val fg1 = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit(allowForegroundProbe = true))
        assertTrue(fg1.probe)
        gate.record(failure("DNS"), probe = fg1.probe, epoch = fg1.epoch, isForeground = true)

        // Immediately after failure (t=500ms), both Foreground and Background are blocked.
        now += 500L
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit(allowForegroundProbe = true))
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit(allowForegroundProbe = false))

        // At t=1000ms, Foreground can probe once more while Background is still backed off until t=2000ms.
        now += 500L
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit(allowForegroundProbe = false))
        val fg2 = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit(allowForegroundProbe = true))
        assertTrue(fg2.probe)
        // Abandoned Foreground probe releases the slot without pushing cooldown forward.
        gate.abandon(probe = fg2.probe, epoch = fg2.epoch)
        val fg3 = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit(allowForegroundProbe = true))
        assertTrue(fg3.probe)
        gate.record(HomeNetworkResponse(code = 200, bodyText = "{}"), probe = fg3.probe, epoch = fg3.epoch, isForeground = true)
        assertFalse(gate.isOpen)
    }

    @Test
    fun foregroundTrippedGateWaitsForegroundCooldownBeforeReprobing() {
        val gate = gate()
        repeat(3) {
            val fg = assertIs<RaftHostReachabilityGate.Admission.Proceed>(gate.admit(allowForegroundProbe = true))
            gate.record(failure("CONNECT"), probe = fg.probe, epoch = fg.epoch, isForeground = true)
        }
        assertTrue(gate.isOpen)
        // Right after 3 consecutive Foreground failures, Foreground must not spin-loop at t=0.
        assertIs<RaftHostReachabilityGate.Admission.Blocked>(gate.admit(allowForegroundProbe = true))
        now += 1_000L
        assertEquals(RaftHostReachabilityGate.Admission.Proceed(probe = true, epoch = 0L), gate.admit(allowForegroundProbe = true))
    }

    private fun failure(kind: String) =
        HomeNetworkResponse(
            code = 0,
            bodyText = null,
            errorBodyText = DNS_ERROR,
            transportDiagnostics = "engine=networkkmm status=none kind=$kind rawCode=6"
        )

    private companion object {
        const val DNS_ERROR = "[dns]_CURLcode:6_Could_not_resolve_host:_api.raft.build"
    }
}
