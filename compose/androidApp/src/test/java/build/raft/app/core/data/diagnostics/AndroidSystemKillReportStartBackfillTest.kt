package build.raft.app.core.data.diagnostics

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
import android.app.ApplicationExitInfo
import android.app.ApplicationStartInfo
import build.raft.app.core.data.diagnostics.RaftStartupPhaseMarker.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The start of a process that died before writing its own startup record, backfilled from the
 * system's start history by pid and time (#wg-mobile-feedback:#383): only when exactly one entry is
 * credible, never a later process's start.
 */
class AndroidSystemKillReportStartBackfillTest {
    private val mainProcess = "build.raft.app"
    private val uid = 10_123

    // Booted at wall 1_000_000_000; history read at wall 1_000_500_000 (elapsed 500_000 ms), no deep
    // sleep; the previous launch (wall 1_000_010_000, before every exit here) anchored the same boot.
    private val clock =
        StartHistoryClock(
            nowWallMillis = 1_000_500_000L,
            nowElapsedMillis = 500_000L,
            nowUptimeMillis = 500_000L,
            previousAnchor = ClockAnchor(wallMillis = 1_000_010_000L, elapsedMillis = 10_000L),
        )

    /** Boot-relative nanos of wall-clock millis [wall] in this boot (no sleep: uptime == elapsed). */
    private fun elapsedNanosAt(wall: Long): Long = (wall - clock.bootWallMillis) * 1_000_000L

    private val pushStart =
        ProcessStartFacts(
            reason = startReasonLabel(ApplicationStartInfo.START_REASON_PUSH),
            startType = startTypeLabel(ApplicationStartInfo.START_TYPE_COLD),
            startupState = startupStateLabel(ApplicationStartInfo.STARTUP_STATE_STARTED),
            wasForceStopped = false,
            component = "com.google.firebase.iid.FirebaseInstanceIdReceiver",
        )

    private val userLaunch =
        ProcessStartFacts(
            reason = startReasonLabel(ApplicationStartInfo.START_REASON_LAUNCHER),
            startType = "cold",
            startupState = "first_frame_drawn",
            wasForceStopped = false,
            component = "build.raft.app.MainActivity",
        )

    private fun exit(pid: Int, at: Long) =
        SystemKillExit(
            pid = pid,
            timestampMillis = at,
            reasonCode = ApplicationExitInfo.REASON_SIGNALED,
            status = 9,
            importance = IMPORTANCE_FOREGROUND,
            pssKb = 0L,
            rssKb = 0L,
            build = null,
            processName = mainProcess,
            packageUid = uid,
            realUid = uid,
        )

    private fun history(
        pid: Int,
        startWall: Long?,
        facts: ProcessStartFacts = pushStart,
        processName: String = mainProcess,
        realUid: Int? = uid,
    ) = HistoricalProcessStart(
        pid = pid,
        realUid = realUid,
        packageUid = uid,
        processName = processName,
        startTimestampNanos = startWall?.let(::elapsedNanosAt),
        facts = facts,
    )

    private fun record(pid: Int, start: Long, facts: ProcessStartFacts?) =
        StartupPhaseRecord(
            pid = pid,
            processStartMillis = start,
            processName = mainProcess,
            phase = Phase.ApplicationCreated,
            phaseAtMillis = start + 400L,
            start = facts,
        )

    @Test
    fun theOneEntryWithTheExitsPidStartedBeforeItIsBackfilled() {
        val kill = exit(pid = 4242, at = 1_000_100_000L)
        val backfill =
            backfillStartInfo(
                kill,
                listOf(history(pid = 4242, startWall = 1_000_095_000L), history(pid = 4300, startWall = 1_000_050_000L)),
                clock,
            )
        assertEquals(StartInfoBackfill.Outcome.Matched, backfill.outcome)
        assertEquals(pushStart, backfill.facts)

        // The process died before Application.attachBaseContext: no startup record at all.
        val extras = systemKillExtras(kill, telemetry = null, startup = null, startBackfill = backfill)
        assertEquals("recorded", extras["crash_start_info"])
        assertEquals("backfill", extras["crash_start_info_source"])
        assertEquals("push", extras["crash_start_reason"])
        assertEquals("cold", extras["crash_start_type"])
        assertEquals("started", extras["crash_startup_state"])
        assertEquals(false, extras["crash_start_force_stopped"])
        assertEquals("com.google.firebase.iid.FirebaseInstanceIdReceiver", extras["crash_start_component"])
        assertEquals("matched", extras["crash_start_info_backfill"])
        assertEquals("none", extras["crash_startup_marker"])
        val message = systemKillMessage(kill, telemetry = null, startup = null, startBackfill = backfill)
        assertTrue(message, message.contains("started for push (cold, started, com.google.firebase.iid.FirebaseInstanceIdReceiver) [from start history]"))

        // A record without start info (killed before it read its start) is backfilled the same way.
        val withRecord = systemKillExtras(kill, telemetry = null, startup = record(4242, 1_000_099_800L, null), startBackfill = backfill)
        assertEquals("backfill", withRecord["crash_start_info_source"])
        assertEquals("push", withRecord["crash_start_reason"])
    }

    @Test
    fun noEntryWithThePidLeavesTheStartUnknown() {
        val kill = exit(pid = 4242, at = 1_000_100_000L)
        val backfill = backfillStartInfo(kill, listOf(history(pid = 4300, startWall = 1_000_050_000L)), clock)
        assertEquals(StartInfoBackfill.Outcome.None, backfill.outcome)
        assertNull(backfill.facts)

        val extras = systemKillExtras(kill, telemetry = null, startup = null, startBackfill = backfill)
        assertFalse(extras.containsKey("crash_start_info"))
        assertFalse(extras.containsKey("crash_start_info_source"))
        assertFalse(extras.containsKey("crash_start_reason"))
        assertEquals("none", extras["crash_start_info_backfill"])
        assertFalse(systemKillMessage(kill, telemetry = null, startBackfill = backfill).contains("started for"))

        // A record whose own start is missing still says none.
        val withRecord = systemKillExtras(kill, telemetry = null, startup = record(4242, 1_000_099_800L, null), startBackfill = backfill)
        assertEquals("none", withRecord["crash_start_info"])
        assertFalse(withRecord.containsKey("crash_start_reason"))

        // Below Android 15 (or the history call failed): said so, nothing guessed.
        val unavailable = backfillStartInfo(kill, null, clock)
        assertEquals(StartInfoBackfill.Outcome.Unavailable, unavailable.outcome)
        assertNull(unavailable.facts)
    }

    @Test
    fun pidReuseWithTwoFittingStartsStaysUnknown() {
        val kill = exit(pid = 4242, at = 1_000_100_000L)
        // Pid 4242 was used by an earlier process too: both starts are before the exit.
        val backfill =
            backfillStartInfo(
                kill,
                listOf(history(pid = 4242, startWall = 1_000_095_000L), history(pid = 4242, startWall = 1_000_020_000L, facts = userLaunch)),
                clock,
            )
        assertEquals(StartInfoBackfill.Outcome.Ambiguous, backfill.outcome)
        assertNull(backfill.facts)
        val extras = systemKillExtras(kill, telemetry = null, startBackfill = backfill)
        assertEquals("ambiguous", extras["crash_start_info_backfill"])
        assertFalse(extras.containsKey("crash_start_reason"))
    }

    @Test
    fun severalStartsRecordedForOneProcessStayUnknown() {
        val kill = exit(pid = 4242, at = 1_000_100_000L)
        // One process, a cold start and then a warm start (same pid): which one started it cannot be told apart.
        val backfill =
            backfillStartInfo(
                kill,
                listOf(
                    history(pid = 4242, startWall = 1_000_090_000L, facts = pushStart),
                    history(pid = 4242, startWall = 1_000_095_000L, facts = userLaunch.copy(startType = "warm")),
                ),
                clock,
            )
        assertEquals(StartInfoBackfill.Outcome.Ambiguous, backfill.outcome)
        assertNull(backfill.facts)
    }

    @Test
    fun aStartAfterTheExitIsNeverAttributedToIt() {
        // Three exits (pids 100, 200, 300) and the one user launch that followed them all, in a new
        // process: none of them takes the later launch's start (c1e08fd9 / b9db8ebf / cd002bc9).
        val exits = listOf(exit(100, 1_000_100_000L), exit(200, 1_000_110_000L), exit(300, 1_000_120_000L))
        val laterLaunch = history(pid = 400, startWall = 1_000_400_000L, facts = userLaunch)
        for (kill in exits) {
            val backfill = backfillStartInfo(kill, listOf(laterLaunch), clock)
            assertEquals(StartInfoBackfill.Outcome.None, backfill.outcome)
            assertNull(backfill.facts)
        }
        // The later launch reused one exit's pid: still a later process, never this exit's start.
        val reused = history(pid = 200, startWall = 1_000_400_000L, facts = userLaunch)
        for (kill in exits) {
            assertNull(backfillStartInfo(kill, listOf(reused), clock).facts)
        }
        // ...and next to the exited process's own entry it does not make that one ambiguous.
        val own = history(pid = 200, startWall = 1_000_105_000L)
        val backfill = backfillStartInfo(exits[1], listOf(reused, own), clock)
        assertEquals(StartInfoBackfill.Outcome.Matched, backfill.outcome)
        assertEquals(pushStart, backfill.facts)
    }

    @Test
    fun anEntryThatCannotBePlacedOrIsAnotherProcessIsNotUsed() {
        val kill = exit(pid = 4242, at = 1_000_100_000L)
        // No start timestamp: cannot be placed, so it is not used (and blocks, see below).
        assertNull(backfillStartInfo(kill, listOf(history(pid = 4242, startWall = null)), clock).facts)
        // Same pid, another process of the app (":remote") or another uid.
        assertNull(backfillStartInfo(kill, listOf(history(pid = 4242, startWall = 1_000_095_000L, processName = "build.raft.app:remote")), clock).facts)
        assertNull(backfillStartInfo(kill, listOf(history(pid = 4242, startWall = 1_000_095_000L, realUid = 99_000)), clock).facts)
        // A start time past "now" in this boot (clock mismatch): not placed.
        assertNull(backfillStartInfo(kill, listOf(history(pid = 4242, startWall = 1_000_600_000L)), clock).facts)
        // An exit before this boot: boot-relative start times cannot be compared with it.
        val beforeBoot = backfillStartInfo(exit(4242, 999_000_000L), listOf(history(pid = 4242, startWall = 1_000_000_100L)), clock)
        assertEquals(StartInfoBackfill.Outcome.OtherBoot, beforeBoot.outcome)
        assertNull(beforeBoot.facts)
    }

    @Test
    fun theProcesssOwnStartInfoWinsOverTheHistory() {
        val kill = exit(pid = 4242, at = 1_000_100_000L)
        val own = record(4242, 1_000_099_800L, pushStart)
        // Even when a (different) history answer is passed, the record's own start is reported.
        val backfill = StartInfoBackfill(userLaunch, StartInfoBackfill.Outcome.Matched)
        val extras = systemKillExtras(kill, telemetry = null, startup = own, startBackfill = backfill)
        assertEquals("self", extras["crash_start_info_source"])
        assertEquals("push", extras["crash_start_reason"])
        assertFalse(extras.containsKey("crash_start_info_backfill"))
        val message = systemKillMessage(kill, telemetry = null, startup = own, startBackfill = backfill)
        assertTrue(message, message.contains("started for push"))
        assertFalse(message, message.contains("[from start history]"))
    }

    @Test
    fun anUptimeStampedLaunchAfterTheExitIsNotPlacedBeforeItByDeepSleep() {
        // Booted at wall B; 1 h of deep sleep, then the exit; 30 s later a new Activity launch reuses
        // the pid. Its launch stamp is uptime based (AOSP ActivityMetricsLogger mStartUptimeNs), so it
        // lacks the hour of sleep: read as elapsed realtime it would sit 59 min 30 s before the exit.
        val boot = 1_000_000_000L
        val sleptMillis = 3_600_000L
        val exitAt = boot + 4_000_000L
        val launchWall = exitAt + 30_000L
        val now = launchWall + 60_000L
        val sleepClock =
            StartHistoryClock(
                nowWallMillis = now,
                nowElapsedMillis = now - boot,
                nowUptimeMillis = now - boot - sleptMillis,
                previousAnchor = ClockAnchor(wallMillis = boot + 1_000L, elapsedMillis = 1_000L),
            )
        val uptimeStamp = (launchWall - boot - sleptMillis) * 1_000_000L
        val reusedLaunch = HistoricalProcessStart(4242, uid, uid, mainProcess, uptimeStamp, userLaunch)
        val backfill = backfillStartInfo(exit(4242, exitAt), listOf(reusedLaunch), sleepClock)
        // Neither shown before nor after the exit: unknown.
        assertEquals(StartInfoBackfill.Outcome.Ambiguous, backfill.outcome)
        assertNull(backfill.facts)

        // A start earlier than the exit by more than all the sleep since boot is before it on either clock.
        val earlyStamp = (exitAt - sleptMillis - 10_000L - boot) * 1_000_000L
        val early = HistoricalProcessStart(4242, uid, uid, mainProcess, earlyStamp, pushStart)
        assertEquals(StartInfoBackfill.Outcome.Matched, backfillStartInfo(exit(4242, exitAt), listOf(early), sleepClock).outcome)
        // ...but one within the sleep it cannot be told apart from may be after the exit: not used.
        val withinSleep = HistoricalProcessStart(4242, uid, uid, mainProcess, (exitAt - 600_000L - boot) * 1_000_000L, pushStart)
        assertNull(backfillStartInfo(exit(4242, exitAt), listOf(withinSleep), sleepClock).facts)
    }

    @Test
    fun aWallClockChangedAfterTheExitLeavesTheStartUnknown() {
        val kill = exit(pid = 4242, at = 1_000_100_000L)
        val laterLaunch = history(pid = 4242, startWall = 1_000_130_000L, facts = userLaunch)
        // The wall clock was set back 10 min after the exit: now reads 600 s early, so the boot (and
        // every converted start) moves 600 s earlier and the later launch would land before the exit.
        val setBack = clock.copy(nowWallMillis = clock.nowWallMillis - 600_000L)
        val backfill = backfillStartInfo(kill, listOf(laterLaunch), setBack)
        assertEquals(StartInfoBackfill.Outcome.ClockUnverified, backfill.outcome)
        assertEquals(StartInfoBackfill.ClockUnverifiedReason.ClockDrift, backfill.clockUnverifiedReason)
        assertEquals(-600_000L, backfill.clockDriftMillis)
        assertNull(backfill.facts)
        val driftExtras = systemKillExtras(kill, telemetry = null, startBackfill = backfill)
        assertEquals("clock_unverified", driftExtras["crash_start_info_backfill"])
        assertEquals("clock_drift", driftExtras["crash_start_info_clock_reason"])
        assertEquals(-600_000L, driftExtras["crash_start_info_clock_drift_ms"])
        // Set forward: not used either (the exit then even reads as before this boot).
        assertNull(
            backfillStartInfo(kill, listOf(history(4242, 1_000_095_000L)), clock.copy(nowWallMillis = clock.nowWallMillis + 600_000L)).facts,
        )
        // No earlier anchor, or one taken after the exit: the clock cannot be shown unchanged.
        val noAnchor = backfillStartInfo(kill, listOf(history(4242, 1_000_095_000L)), clock.copy(previousAnchor = null))
        assertEquals(StartInfoBackfill.Outcome.ClockUnverified, noAnchor.outcome)
        assertEquals(StartInfoBackfill.ClockUnverifiedReason.NoAnchor, noAnchor.clockUnverifiedReason)
        assertNull(noAnchor.clockDriftMillis)
        assertEquals("no_anchor", systemKillExtras(kill, telemetry = null, startBackfill = noAnchor)["crash_start_info_clock_reason"])
        val afterExit =
            backfillStartInfo(
                kill,
                listOf(history(4242, 1_000_095_000L)),
                clock.copy(previousAnchor = ClockAnchor(wallMillis = 1_000_200_000L, elapsedMillis = 200_000L)),
            )
        assertEquals(StartInfoBackfill.Outcome.ClockUnverified, afterExit.outcome)
        assertEquals(StartInfoBackfill.ClockUnverifiedReason.AnchorAfterExit, afterExit.clockUnverifiedReason)
        assertEquals("anchor_after_exit", systemKillExtras(kill, telemetry = null, startBackfill = afterExit)["crash_start_info_clock_reason"])
        // An anchor from another boot (elapsed past now, OR bootCount mismatch even when elapsed <= now):
        val otherBootByElapsed =
            backfillStartInfo(
                kill,
                listOf(history(4242, 1_000_095_000L)),
                clock.copy(previousAnchor = ClockAnchor(wallMillis = 1_000_050_000L, elapsedMillis = 900_000L)),
            )
        assertEquals(StartInfoBackfill.Outcome.ClockUnverified, otherBootByElapsed.outcome)
        assertEquals(StartInfoBackfill.ClockUnverifiedReason.AnchorOtherBoot, otherBootByElapsed.clockUnverifiedReason)
        assertEquals("anchor_other_boot", systemKillExtras(kill, telemetry = null, startBackfill = otherBootByElapsed)["crash_start_info_clock_reason"])
        val otherBootByCount =
            backfillStartInfo(
                kill,
                listOf(history(4242, 1_000_095_000L)),
                clock.copy(
                    nowBootCount = 12,
                    previousAnchor = ClockAnchor(wallMillis = 1_000_050_000L, elapsedMillis = 50_000L, bootCount = 11),
                ),
            )
        assertEquals(StartInfoBackfill.Outcome.ClockUnverified, otherBootByCount.outcome)
        assertEquals(StartInfoBackfill.ClockUnverifiedReason.AnchorOtherBoot, otherBootByCount.clockUnverifiedReason)
        assertNull(otherBootByCount.clockDriftMillis)
    }

    @Test
    fun aSamePidStartThatCannotBeExcludedBlocksAnOlderOnesMatch() {
        val kill = exit(pid = 4242, at = 1_000_100_000L)
        // A: an older process with the same pid, uid and name, well before the exit.
        val older = history(pid = 4242, startWall = 1_000_020_000L, facts = pushStart)
        // B: the exited process itself, started 1 s before the exit: inside the margin, not shown before it.
        val self = history(pid = 4242, startWall = 1_000_099_000L, facts = userLaunch)
        val backfill = backfillStartInfo(kill, listOf(self, older), clock)
        assertEquals(StartInfoBackfill.Outcome.Ambiguous, backfill.outcome)
        assertNull(backfill.facts)
        // Same with B carrying no timestamp at all.
        val unplaced = history(pid = 4242, startWall = null, facts = userLaunch)
        assertNull(backfillStartInfo(kill, listOf(unplaced, older), clock).facts)
        // B shown after the exit (a later process) does not block A.
        val later = history(pid = 4242, startWall = 1_000_110_000L, facts = userLaunch)
        val matched = backfillStartInfo(kill, listOf(later, older), clock)
        assertEquals(StartInfoBackfill.Outcome.Matched, matched.outcome)
        assertEquals(pushStart, matched.facts)
    }

    @Test
    fun withNoStartupRecordALoneOldSamePidStartIsVetoed() {
        // The exited process wrote no startup record: it died seconds after it started.
        val kill = exit(pid = 4242, at = 1_000_400_000L)
        // A: a lone start with the same pid, name and uid, 380 s before the exit (> 5 min): another process.
        val older = history(pid = 4242, startWall = 1_000_020_000L, facts = userLaunch)
        val dropped = backfillStartInfo(kill, listOf(older), clock, noStartupRecord = true)
        assertEquals(StartInfoBackfill.Outcome.None, dropped.outcome)
        assertNull(dropped.facts)
        // With a record (only its start info missing) the process may have lived long: A still fits.
        assertEquals(StartInfoBackfill.Outcome.Matched, backfillStartInfo(kill, listOf(older), clock).outcome)

        // A recent start on its own (30 s before the exit) matches.
        val recent = history(pid = 4242, startWall = 1_000_370_000L, facts = pushStart)
        val matched = backfillStartInfo(kill, listOf(recent), clock, noStartupRecord = true)
        assertEquals(StartInfoBackfill.Outcome.Matched, matched.outcome)
        assertEquals(pushStart, matched.facts)

        // A 6 min before and B 30 s before, both before the exit: ambiguous without the window, and the
        // window must not make B the unique match (it only vetoes a lone old match).
        val sixMinutes = history(pid = 4242, startWall = 1_000_040_000L, facts = userLaunch)
        assertEquals(StartInfoBackfill.Outcome.Ambiguous, backfillStartInfo(kill, listOf(sixMinutes, recent), clock).outcome)
        val both = backfillStartInfo(kill, listOf(sixMinutes, recent), clock, noStartupRecord = true)
        assertEquals(StartInfoBackfill.Outcome.Ambiguous, both.outcome)
        assertNull(both.facts)

        // A start that cannot be excluded still blocks: 1 s before the exit.
        val overlapping = history(pid = 4242, startWall = 1_000_399_000L, facts = pushStart)
        val blocked = backfillStartInfo(kill, listOf(overlapping, older), clock, noStartupRecord = true)
        assertEquals(StartInfoBackfill.Outcome.Ambiguous, blocked.outcome)
        assertNull(blocked.facts)
    }
}
