package build.raft.app.core.data.diagnostics

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE
import android.app.ApplicationExitInfo
import build.raft.app.core.data.diagnostics.RaftStartupPhaseMarker.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * User launch or background start for a killed process (#wg-mobile-feedback:#382), decided like
 * Sentry's and Firebase Performance's app-start checks: the start reason / importance at startup,
 * and whether the first Activity came within one minute of process start.
 */
class AndroidSystemKillReportStartClassTest {
    private val mainProcess = "build.raft.app"

    private fun record(
        importance: Int,
        phase: Phase = Phase.ApplicationCreated,
        firstActivityAfterStartMs: Long = -1L,
        firstFrameAfterStartMs: Long = -1L,
        reason: String? = null,
        startupState: String = "started",
    ) = StartupPhaseRecord(
        pid = 4242,
        processStartMillis = 1_000L,
        processName = mainProcess,
        phase = phase,
        phaseAtMillis = 1_400L,
        firstActivityAtMillis = if (firstActivityAfterStartMs >= 0L) 1_000L + firstActivityAfterStartMs else -1L,
        firstActivityAfterStartMs = firstActivityAfterStartMs,
        startImportance = importance,
        firstFrameAfterStartMs = firstFrameAfterStartMs,
        start =
            reason?.let {
                ProcessStartFacts(reason = it, startType = "cold", startupState = startupState, wasForceStopped = false)
            },
    )

    private val kill =
        SystemKillExit(
            pid = 4242,
            timestampMillis = 15_000L,
            reasonCode = ApplicationExitInfo.REASON_OTHER,
            status = 0,
            importance = IMPORTANCE_CACHED,
            pssKb = 0L,
            rssKb = 0L,
            build = null,
            processName = mainProcess,
        )

    @Test
    fun foregroundImportanceAndAnActivityWithinAMinuteIsAUserLaunch() {
        val r = record(IMPORTANCE_FOREGROUND, Phase.FirstFrame, firstActivityAfterStartMs = 350L, firstFrameAfterStartMs = 900L)
        assertEquals(RaftStartClass.UserLaunch, r.startClass())
        // Exactly the one-minute limit still counts (Sentry and Firebase drop only "more than").
        assertEquals(RaftStartClass.UserLaunch, record(IMPORTANCE_FOREGROUND, Phase.ActivityCreated, 60_000L).startClass())
    }

    @Test
    fun theStartReasonIsTrustedUnlessTheStartFailed() {
        // The stored record is the completion one (first_frame_drawn) once a first frame was drawn: still trusted.
        // An error or unknown state is not: the importance decides, as in Sentry's fallback.
        for (state in listOf("error", "unknown_9")) {
            val bgReasonFgImportance = record(IMPORTANCE_FOREGROUND, reason = "service", startupState = state)
            assertEquals(RaftStartClass.UserLaunch, bgReasonFgImportance.startClass())
            val fgReasonBgImportance = record(IMPORTANCE_CACHED, reason = "launcher", startupState = state)
            assertEquals(RaftStartClass.BackgroundNeverOpened, fgReasonBgImportance.startClass())
            assertEquals("importance", startForeground("launcher", state, IMPORTANCE_CACHED).source)
            // Neither a trusted reason nor an importance: unknown.
            assertEquals(RaftStartClass.Unknown, record(-1, reason = "launcher", startupState = state).startClass())
        }
        for (state in listOf("started", "first_frame_drawn")) {
            assertEquals(
                RaftStartClass.BackgroundNeverOpened,
                record(IMPORTANCE_FOREGROUND, reason = "service", startupState = state).startClass(),
            )
            assertEquals("start_reason", startForeground("launcher", state, IMPORTANCE_CACHED).source)
        }
        // With STARTED the reason still wins over the importance.
        assertEquals(RaftStartClass.BackgroundNeverOpened, record(IMPORTANCE_FOREGROUND, reason = "service").startClass())
        assertEquals("start_reason", startForeground("service", "started", IMPORTANCE_FOREGROUND).source)
    }

    @Test
    fun anActivityLaterThanAMinuteAfterStartIsNotTheLaunch() {
        val r = record(IMPORTANCE_FOREGROUND, Phase.ActivityCreated, firstActivityAfterStartMs = 60_001L)
        assertEquals(RaftStartClass.BackgroundThenOpened, r.startClass())
    }

    @Test
    fun aBackgroundStartWhoseFirstFrameCameAfterAMinuteWasStillOpened() {
        // The one-minute limit is a start-time boundary, not "never opened": a frame at 61 s is an open.
        val late =
            record(IMPORTANCE_CACHED, Phase.FirstFrame, firstActivityAfterStartMs = 60_500L, firstFrameAfterStartMs = 61_000L)
        assertEquals(RaftStartClass.BackgroundThenOpened, late.startClass())
        val extras = systemKillExtras(kill, telemetry = null, startup = late)
        assertEquals("background_then_opened", extras["crash_start_class"])
        assertEquals("opened", extras["crash_start_activity"])
        assertEquals(61_000L, extras["crash_first_frame_after_start_ms"])
    }

    @Test
    fun aBackgroundStartIsClassifiedByWhetherItEverOpened() {
        assertEquals(RaftStartClass.BackgroundNeverOpened, record(IMPORTANCE_CACHED).startClass())
        assertEquals(RaftStartClass.BackgroundNeverOpened, record(IMPORTANCE_FOREGROUND_SERVICE).startClass())
        assertEquals(
            RaftStartClass.BackgroundThenOpened,
            record(IMPORTANCE_PERCEPTIBLE, Phase.ActivityCreated, firstActivityAfterStartMs = 200L).startClass(),
        )
    }

    @Test
    fun aDecisiveStartReasonWinsOverImportanceAndOtherFallsBackToIt() {
        // Android 15+: like Sentry, a push start is background even if the importance read said foreground.
        assertEquals(RaftStartClass.BackgroundNeverOpened, record(IMPORTANCE_FOREGROUND, reason = "push").startClass())
        assertEquals(
            RaftStartClass.UserLaunch,
            record(IMPORTANCE_CACHED, Phase.ActivityCreated, 300L, reason = "launcher").startClass(),
        )
        // `other` says nothing (it is what a vendor pre-load may show): the importance decides.
        assertEquals(RaftStartClass.BackgroundNeverOpened, record(IMPORTANCE_CACHED, reason = "other").startClass())
        assertEquals(StartForeground(false, "importance"), startForeground("other", "started", IMPORTANCE_CACHED))
        assertEquals(StartForeground(true, "start_reason"), startForeground("start_activity", "started", -1))
        assertEquals(StartForeground(null, "none"), startForeground(null, null, -1))
    }

    @Test
    fun recordsWithoutImportanceOrReasonStayUnknown() {
        assertEquals(RaftStartClass.Unknown, record(-1).startClass())
        assertEquals(RaftStartClass.Unknown, record(-1, Phase.ActivityCreated, 300L).startClass())
    }

    @Test
    fun importanceAndFirstFrameSurviveTheRecordFileAndOlderFormatsStillRead() {
        val full = record(IMPORTANCE_FOREGROUND, Phase.FirstFrame, 350L, 900L, reason = "launcher")
        assertEquals(full, StartupPhaseRecord.decode(full.encode()))
        val bare = record(IMPORTANCE_CACHED)
        assertEquals(bare, StartupPhaseRecord.decode(bare.encode()))

        val v4 = StartupPhaseRecord.decode("4|4244|3000|application_created|3400|-1|-1|0|push|cold|started|0||build.raft.app")
        assertEquals(-1, v4?.startImportance)
        assertEquals("push", v4?.start?.reason)
        assertEquals(RaftStartClass.BackgroundNeverOpened, v4?.startClass())
        assertNull(StartupPhaseRecord.decode("5|4244|3000|application_created|3400|-1|-1|0|x|-1||||||build.raft.app"))
    }

    @Test
    fun firstFrameOffsetIsCapturedOnceWhenTheFrameIsReached() {
        val created = record(IMPORTANCE_FOREGROUND).advanceTo(Phase.ActivityCreated, 1_300L, 300L)!!
        assertEquals(300L, created.firstActivityAfterStartMs)
        assertEquals(-1L, created.firstFrameAfterStartMs)
        val drawn = created.advanceTo(Phase.FirstFrame, 1_800L, 800L)!!
        assertEquals(300L, drawn.firstActivityAfterStartMs)
        assertEquals(800L, drawn.firstFrameAfterStartMs)
    }

    @Test
    fun theExitReportCarriesTheClassAndItsInputs() {
        val never = systemKillExtras(kill, telemetry = null, startup = record(IMPORTANCE_CACHED))
        assertEquals("background_never_opened", never["crash_start_class"])
        assertEquals(IMPORTANCE_CACHED, never["crash_start_importance"])
        assertEquals("importance", never["crash_start_foreground_source"])
        assertEquals("never", never["crash_start_activity"])
        assertFalse(never.containsKey("crash_first_activity_after_start_ms"))
        assertFalse(never.containsKey("crash_first_frame_after_start_ms"))
        val message = systemKillMessage(kill, telemetry = null, startup = record(IMPORTANCE_CACHED))
        assertTrue(message, message.contains("start class background_never_opened (importance=400, no activity)"))

        val launch =
            systemKillExtras(
                kill,
                telemetry = null,
                startup = record(IMPORTANCE_FOREGROUND, Phase.FirstFrame, 350L, 900L),
            )
        assertEquals("user_launch", launch["crash_start_class"])
        assertEquals("opened", launch["crash_start_activity"])
        assertEquals(350L, launch["crash_first_activity_after_start_ms"])
        assertEquals(900L, launch["crash_first_frame_after_start_ms"])

        // No startup record matched (lost or never written): unknown, nothing guessed.
        val unmatched = systemKillExtras(kill, telemetry = null, startup = null)
        assertEquals("unknown", unmatched["crash_start_class"])
        assertFalse(unmatched.containsKey("crash_start_activity"))
        // A record file cut short or malformed does not decode, so its exit is unmatched too.
        assertNull(StartupPhaseRecord.decode("5|4242|1000|application_created|1400|-1|-1|0|400"))
        // A record from before this field: said so.
        val old = systemKillExtras(kill, telemetry = null, startup = record(-1))
        assertEquals("unknown", old["crash_start_class"])
        assertEquals("none", old["crash_start_foreground_source"])
        assertFalse(old.containsKey("crash_start_importance"))
    }
}
