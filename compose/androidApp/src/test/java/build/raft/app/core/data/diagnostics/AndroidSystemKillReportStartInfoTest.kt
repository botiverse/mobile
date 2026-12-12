package build.raft.app.core.data.diagnostics

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE
import android.app.ApplicationExitInfo
import android.app.ApplicationStartInfo
import build.raft.app.core.data.diagnostics.RaftStartupPhaseMarker.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Why the system started a process that was then killed (#wg-mobile-feedback:#382): the Android 15+
 * start info a process keeps in its startup record reaches the next launch's exit report.
 */
class AndroidSystemKillReportStartInfoTest {
    private val mainProcess = "build.raft.app"

    private val pushStart =
        ProcessStartFacts(
            reason = startReasonLabel(ApplicationStartInfo.START_REASON_PUSH),
            startType = startTypeLabel(ApplicationStartInfo.START_TYPE_COLD),
            startupState = startupStateLabel(ApplicationStartInfo.STARTUP_STATE_STARTED),
            wasForceStopped = false,
            component = "com.google.firebase.iid.FirebaseInstanceIdReceiver",
        )

    private fun exit(pid: Int, at: Long) =
        SystemKillExit(
            pid = pid,
            timestampMillis = at,
            reasonCode = ApplicationExitInfo.REASON_OTHER,
            status = 0,
            importance = IMPORTANCE_PERCEPTIBLE,
            pssKb = 0L,
            rssKb = 0L,
            build = null,
            processName = mainProcess,
        )

    private fun record(pid: Int, start: Long, facts: ProcessStartFacts?, phase: Phase = Phase.ApplicationCreated) =
        StartupPhaseRecord(
            pid = pid,
            processStartMillis = start,
            processName = mainProcess,
            phase = phase,
            phaseAtMillis = start + 400L,
            start = facts,
        )

    @Test
    fun startInfoSurvivesTheRecordFileAndOlderRecordsStillRead() {
        val withStart = record(pid = 4242, start = 1_000L, facts = pushStart.copy(wasForceStopped = true))
        assertEquals(withStart, StartupPhaseRecord.decode(withStart.encode()))

        val withoutStart = record(pid = 4243, start = 2_000L, facts = null)
        assertEquals(withoutStart, StartupPhaseRecord.decode(withoutStart.encode()))

        // Written by a build before this change: still matched to its exit, with no start info.
        val v3 = StartupPhaseRecord.decode("3|4244|3000|application_created|3400|-1|-1|1|build.raft.app")
        assertEquals(4244, v3?.pid)
        assertEquals(true, v3?.stickyServiceRestart)
        assertNull(v3?.start)
    }

    @Test
    fun onlyTheAppsOwnComponentIsNamed() {
        assertEquals(
            "build.raft.app.shared.RaftBackgroundConnectionService",
            startComponentLabel("build.raft.app", "build.raft.app.shared.RaftBackgroundConnectionService", "build.raft.app"),
        )
        assertNull(startComponentLabel("com.other.app", "com.other.app.Thing", "build.raft.app"))
        assertNull(startComponentLabel(null, null, "build.raft.app"))
        assertEquals("unknown_99", startReasonLabel(99))
    }

    @Test
    fun theExitReportSaysWhatStartedTheKilledProcess() {
        val kill = exit(pid = 4242, at = 18_000L)
        val startup = record(pid = 4242, start = 1_000L, facts = pushStart)
        val extras = systemKillExtras(kill, telemetry = null, startup = startup)
        assertEquals("recorded", extras["crash_start_info"])
        assertEquals("push", extras["crash_start_reason"])
        assertEquals("cold", extras["crash_start_type"])
        assertEquals("started", extras["crash_startup_state"])
        assertEquals(false, extras["crash_start_force_stopped"])
        assertEquals("com.google.firebase.iid.FirebaseInstanceIdReceiver", extras["crash_start_component"])

        val message = systemKillMessage(kill, telemetry = null, startup = startup)
        assertTrue(
            message,
            message.contains("started for push (cold, started, com.google.firebase.iid.FirebaseInstanceIdReceiver)"),
        )

        // Below Android 15, or a process killed before it read its start: said so, nothing guessed.
        val unrecorded = systemKillExtras(kill, telemetry = null, startup = record(4242, 1_000L, facts = null))
        assertEquals("none", unrecorded["crash_start_info"])
        assertFalse(unrecorded.containsKey("crash_start_reason"))
        assertFalse(systemKillMessage(kill, telemetry = null, startup = record(4242, 1_000L, null)).contains("started for"))
    }

    @Test
    fun aSystemRestartAfterTheKillCarriesItsOwnStartReason() {
        val kill = exit(pid = 100, at = 1_000_000L)
        val serviceStart =
            ProcessStartFacts(
                reason = startReasonLabel(ApplicationStartInfo.START_REASON_SERVICE),
                startType = "cold",
                startupState = "started",
                wasForceStopped = false,
                component = "build.raft.app.shared.RaftBackgroundConnectionService",
            )
        val restart =
            resolveSystemKillRestart(
                exit = kill,
                startupRecords = listOf(record(pid = 101, start = 1_017_000L, facts = serviceStart)),
                currentProcessStartMillis = 1_600_000L,
                currentFirstActivityAtMillis = 1_600_400L,
                currentFirstActivityAfterStartMs = 400L,
                currentStart = pushStart.copy(reason = "launcher", component = "build.raft.app.MainActivity"),
            )
        assertEquals(SystemKillRestartInfo.KindBackgroundProcess, restart.restartKind)
        assertEquals("service", restart.restartStartReason)
        assertEquals("build.raft.app.shared.RaftBackgroundConnectionService", restart.restartStartComponent)

        val extras = systemKillExtras(kill, telemetry = null, restart = restart)
        assertEquals("service", extras["crash_restart_start_reason"])
        assertEquals("build.raft.app.shared.RaftBackgroundConnectionService", extras["crash_restart_start_component"])
        val message = systemKillMessage(kill, telemetry = null, restart = restart)
        assertTrue(message, message.contains("started for service by build.raft.app.shared.RaftBackgroundConnectionService)"))

        // The current process is the restart: its live start info is used.
        val userRestart =
            resolveSystemKillRestart(
                exit = kill,
                startupRecords = emptyList(),
                currentProcessStartMillis = 1_600_000L,
                currentFirstActivityAtMillis = 1_600_400L,
                currentFirstActivityAfterStartMs = 400L,
                currentStart = pushStart.copy(reason = "launcher", component = "build.raft.app.MainActivity"),
            )
        assertEquals(SystemKillRestartInfo.KindUserLaunch, userRestart.restartKind)
        assertEquals("launcher", userRestart.restartStartReason)
    }
}
