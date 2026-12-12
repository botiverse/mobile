package build.raft.app.core.data.diagnostics

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.pm.ServiceInfo
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Which of the app's own foreground services held the process (#wg-mobile-feedback:#383): kept in
 * the startup record on start / stop and named in the exit report as `crash_fgs`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RaftStartupPhaseMarkerForegroundServiceTest {
    private lateinit var filesDir: File
    private val pid = 4242
    private val mainProcess = "build.raft.app"

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("startup-fgs").toFile()
        RaftStartupPhaseMarker.resetForTest()
        RaftStartupPhaseMarker.startForTest(filesDir, pid = pid, processStartMillis = 1_000L, processName = mainProcess, nowMillis = 1_050L)
    }

    @After
    fun tearDown() {
        RaftStartupPhaseMarker.resetForTest()
        filesDir.deleteRecursively()
    }

    private fun onDisk(): StartupPhaseRecord {
        RaftStartupPhaseMarker.flushPendingWritesForTest()
        return RaftStartupPhaseMarker.readAll(filesDir).single { it.pid == pid }
    }

    @Test
    fun aForegroundServiceIsRecordedOnStartAndClearedOnStop() {
        assertEquals(emptyList<String>(), onDisk().foregroundServices)

        RaftStartupPhaseMarker.foregroundServiceStarted(
            "build.raft.app.shared.RaftBackgroundConnectionService",
            ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING,
        )
        assertEquals(listOf("RaftBackgroundConnectionService:remoteMessaging"), onDisk().foregroundServices)

        RaftStartupPhaseMarker.foregroundServiceStarted("AndroidCodexRealtimeCallService", ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        // Started again (a second onStartCommand): kept once.
        RaftStartupPhaseMarker.foregroundServiceStarted("RaftBackgroundConnectionService", ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        assertEquals(
            listOf("AndroidCodexRealtimeCallService:microphone", "RaftBackgroundConnectionService:remoteMessaging"),
            onDisk().foregroundServices,
        )

        RaftStartupPhaseMarker.foregroundServiceStopped("AndroidCodexRealtimeCallService")
        assertEquals(listOf("RaftBackgroundConnectionService:remoteMessaging"), onDisk().foregroundServices)
        RaftStartupPhaseMarker.foregroundServiceStopped("RaftBackgroundConnectionService")
        assertEquals(emptyList<String>(), onDisk().foregroundServices)
        // Other phases keep the list.
        RaftStartupPhaseMarker.foregroundServiceStarted("RaftBackgroundConnectionService", ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        RaftStartupPhaseMarker.reached(RaftStartupPhaseMarker.Phase.ApplicationCreated, nowMillis = 1_400L)
        assertEquals(listOf("RaftBackgroundConnectionService:remoteMessaging"), onDisk().foregroundServices)
    }

    @Test
    fun theExitReportNamesTheForegroundService() {
        RaftStartupPhaseMarker.foregroundServiceStarted("RaftBackgroundConnectionService", ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        val startup = onDisk()
        val kill =
            SystemKillExit(
                pid = pid,
                timestampMillis = 60_000L,
                reasonCode = ApplicationExitInfo.REASON_SIGNALED,
                status = 9,
                importance = IMPORTANCE_FOREGROUND_SERVICE,
                pssKb = 0L,
                rssKb = 0L,
                build = null,
                processName = mainProcess,
            )
        val extras = systemKillExtras(kill, telemetry = null, startup = startup)
        assertEquals("RaftBackgroundConnectionService:remoteMessaging", extras["crash_fgs"])
        val message = systemKillMessage(kill, telemetry = null, startup = startup)
        assertTrue(message, message.contains("fgs=RaftBackgroundConnectionService:remoteMessaging"))

        // None running: empty, not omitted (the record was there and said none).
        RaftStartupPhaseMarker.foregroundServiceStopped("RaftBackgroundConnectionService")
        assertEquals("", systemKillExtras(kill, telemetry = null, startup = onDisk())["crash_fgs"])
        // No record: unknown, so omitted.
        assertTrue(!systemKillExtras(kill, telemetry = null, startup = null).containsKey("crash_fgs"))
    }

    @Test
    fun recordsRoundTripAndTypesAreLabelledLikeTheManifest() {
        val record =
            StartupPhaseRecord(
                pid = 7,
                processStartMillis = 1L,
                processName = "build.raft.app:a|b",
                phase = RaftStartupPhaseMarker.Phase.FirstFrame,
                phaseAtMillis = 2L,
                foregroundServices = listOf("A:dataSync", "B:microphone+remoteMessaging"),
            )
        assertEquals(record, StartupPhaseRecord.decode(record.encode()))
        // A record written before format v6 still reads, with no services.
        val v5 = StartupPhaseRecord.decode("5|7|1|first_frame|2|-1|-1|0|-1|-1||||||build.raft.app")
        assertEquals(emptyList<String>(), v5?.foregroundServices)
        assertEquals(7, v5?.pid)

        assertEquals("dataSync", foregroundServiceTypeLabel(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))
        assertEquals("microphone", foregroundServiceTypeLabel(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE))
        assertEquals("remoteMessaging", foregroundServiceTypeLabel(ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING))
        assertEquals("specialUse", foregroundServiceTypeLabel(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE))
        assertEquals(
            "camera+microphone",
            foregroundServiceTypeLabel(ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE),
        )
        assertEquals("none", foregroundServiceTypeLabel(0))
        assertEquals("RaftBackgroundConnectionService:none", foregroundServiceEntry("build.raft.app.shared.RaftBackgroundConnectionService", 0))
    }

    @Test
    fun aServiceStartedBeforeTheRecordExistsIsKept() {
        RaftStartupPhaseMarker.resetForTest()
        RaftStartupPhaseMarker.foregroundServiceStarted("RaftBackgroundConnectionService", ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        RaftStartupPhaseMarker.foregroundServiceStarted("AndroidCodexRealtimeCallService", ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        // Stopped before the record exists: gone again.
        RaftStartupPhaseMarker.foregroundServiceStopped("AndroidCodexRealtimeCallService")
        RaftStartupPhaseMarker.startForTest(filesDir, pid = pid, processStartMillis = 2_000L, processName = mainProcess, nowMillis = 2_050L)
        assertEquals(listOf("RaftBackgroundConnectionService:remoteMessaging"), onDisk().foregroundServices)
        assertEquals(listOf("RaftBackgroundConnectionService:remoteMessaging"), RaftStartupPhaseMarker.current()?.foregroundServices)

        // Applied once: a later record of the process starts from what is running, not the old pending list.
        RaftStartupPhaseMarker.foregroundServiceStopped("RaftBackgroundConnectionService")
        assertEquals(emptyList<String>(), onDisk().foregroundServices)
    }
}
