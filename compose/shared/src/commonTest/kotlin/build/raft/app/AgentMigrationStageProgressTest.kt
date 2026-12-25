package build.raft.app

import build.raft.app.data.AgentMigrationNotice
import build.raft.app.data.parseSharedAgentMigrationStatus
import build.raft.app.format.RaftFormatLocale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The inline step progress and status line while a move runs (botiverse/slock staging 6935917a0f
 * and slock#19914, web presentation.ts `migrationStepProgress`, `migrationSourceStageMessage`, and
 * `migrationDownloadStageMessage`): what the source packed so far (`sourceBuildProgress`) and how
 * much of the compressed bundle the target downloaded (`transferProgress`), read from the owner
 * status as routes/agents.ts sends them.
 */
class AgentMigrationStageProgressTest {
    private val mib = 1024L * 1024L
    private val gib = 1024L * mib

    private companion object {
        /** 2026-11-16T08:00:30Z: half a minute after the fixtures' `sourceQuiescedAt`. */
        const val NOW = 1_794_816_030_000L
    }

    private fun status(state: String, extra: String, targetKind: String = "computer"): AgentMigrationNotice =
        parseSharedAgentMigrationStatus(
            """{"migration":{"migrationRef":"mig_sizes","agentId":"agent-1","state":"$state","revision":4,""" +
                """"sourceMachineId":"source-machine","targetKind":"$targetKind","targetMachineId":"target-machine",""" +
                """"sourceQuiescedAt":"2026-11-16T08:00:00.000Z",$extra}}""",
        )!!.migration!!

    @Test
    fun packingPutsSizeOnTheStepAndFilesOnTheLineAndIgnoresScanning() {
        val packing =
            status(
                "provisioning",
                """"sourceBuildProgress":{"phase":"packing","files":1203,"bytes":851443712,"reportedAt":"2026-11-16T08:01:00.000Z"},"transferProgress":null""",
            )
        assertEquals(AgentMigrationStepProgress.Size(bytes = 812 * mib), packing.stepProgress())
        assertEquals(AgentMigrationPackingLine.Progress(files = 1203), packing.packingLine(NOW))
        assertEquals("812 MiB", formatAgentMigrationSize(812 * mib))
        assertEquals("1,203", agentMigrationCount(1203))

        // Listing files (`scanning`) is not packing: no number on the step and plain packing line.
        val scanning =
            status(
                "provisioning",
                """"sourceBuildProgress":{"phase":"scanning","files":48000,"bytes":0,"reportedAt":"2026-11-16T08:01:00.000Z"},"transferProgress":null""",
            )
        assertNull(scanning.stepProgress())
        assertEquals(AgentMigrationPackingLine.Plain, scanning.packingLine(NOW))

        // Cloud move packs and uploads in one step: no packed size on the step.
        val hostedPacking =
            status(
                "provisioning",
                """"sourceBuildProgress":{"phase":"packing","files":1203,"bytes":851443712,"reportedAt":"2026-11-16T08:01:00.000Z"},"transferProgress":null""",
                targetKind = "hosted",
            )
        assertNull(hostedPacking.stepProgress())

        // Once upload started (`transportControlRegisteredAt != null`), no packed size on the step.
        val uploading =
            status(
                "provisioning",
                """"transportControlRegisteredAt":"2026-11-16T08:01:05.000Z","sourceBuildProgress":{"phase":"packing","files":1203,"bytes":851443712,"reportedAt":"2026-11-16T08:01:00.000Z"},"transferProgress":null""",
            )
        assertNull(uploading.stepProgress())
    }

    @Test
    fun downloadingPutsFlooredPercentOnTheStepAndSizesOnTheLine() {
        val notice =
            status(
                "ready",
                """"transferProgress":{"receivedBytes":125829120,"totalBytes":335544320,"receivedChunks":15,"totalChunks":40}""",
            )
        // 120 MiB of 320 MiB is 37.5%: floored on the step; line keeps received/total sizes.
        assertEquals(AgentMigrationStepProgress.Percent(percent = 37), notice.stepProgress())
        assertEquals(AgentMigrationDownloadLine.Downloading(receivedBytes = 120 * mib, totalBytes = 320 * mib), notice.downloadLine())
        assertEquals("320 MiB", formatAgentMigrationSize(320 * mib))

        // Every byte in but a chunk still unconfirmed: 99, never 100.
        val almost = status("ready", """"transferProgress":{"receivedBytes":1000,"totalBytes":1000,"receivedChunks":3,"totalChunks":4}""")
        assertEquals(AgentMigrationStepProgress.Percent(percent = 99), almost.stepProgress())
        assertEquals(AgentMigrationDownloadLine.Downloading(receivedBytes = 1000, totalBytes = 1000), almost.downloadLine())

        // Nothing downloaded yet of a known total is 0%; unknown total has no number.
        val zeroOfKnown = status("ready", """"transferProgress":{"receivedBytes":0,"totalBytes":$gib,"receivedChunks":0,"totalChunks":128}""")
        assertEquals(AgentMigrationStepProgress.Percent(percent = 0), zeroOfKnown.stepProgress())
        assertEquals("0%", formatAgentMigrationPercent(0, RaftFormatLocale.English))
        assertEquals("43%", formatAgentMigrationPercent(43, RaftFormatLocale.SimplifiedChinese))
        assertEquals("43\u00A0%", formatAgentMigrationPercent(43, RaftFormatLocale.Spanish))
        assertEquals("43\u00A0%", formatAgentMigrationPercent(43, RaftFormatLocale.Russian))
    }

    @Test
    fun downloadWithoutProgressSaysReadyAndOnceAllChunksAreInSaysUnpackingWithNoStepNumber() {
        val noProgress = status("ready", """"transferProgress":null""")
        assertNull(noProgress.stepProgress())
        assertEquals(AgentMigrationDownloadLine.Ready, noProgress.downloadLine())

        val unknownTotal = status("ready", """"transferProgress":{"receivedBytes":0,"totalBytes":0,"receivedChunks":0,"totalChunks":0}""")
        assertNull(unknownTotal.stepProgress())
        assertEquals(AgentMigrationDownloadLine.Ready, unknownTotal.downloadLine())

        val allChunks = status("ready", """"transferProgress":{"receivedBytes":2048,"totalBytes":2048,"receivedChunks":2,"totalChunks":2}""")
        assertNull(allChunks.stepProgress())
        assertEquals(AgentMigrationDownloadLine.Unpacking, allChunks.downloadLine())

        val inTransit = status("in_transit", """"transferProgress":{"receivedBytes":1024,"totalBytes":2048,"receivedChunks":1,"totalChunks":2}""")
        assertNull(inTransit.stepProgress())
    }

    /*
     * The times on the line (botiverse/slock staging 7a631c0ffe, presentation.ts
     * `migrationSourceStageMessage`), against an injected clock. Payload shape: the owner status of
     * routes/agents.ts `serializeOwnerMigrationStatus` as agents.api.test.ts "gives a draining
     * source the wait's prep window and sourceDrainUntil" reads it: created 14:00, the wait until
     * 14:10 (`sourceDrainUntil`), the prep deadline 14:20; `sourceDrainUntil` null once quiesced.
     */
    private fun stopping(extra: String): AgentMigrationNotice =
        parseSharedAgentMigrationStatus(
            """{"migration":{"migrationRef":"mig_drain","agentId":"agent-1","state":"provisioning","revision":1,""" +
                """"sourceMachineId":"source-machine","targetKind":"computer","targetMachineId":"target-machine",""" +
                """"sourceQuiescedAt":null,"sourceBuildProgress":null,"sourceDrain":null,"transferProgress":null,""" +
                """"prepDeadlineAt":"2026-07-05T14:20:00.000Z","createdAt":"2026-07-05T14:00:00.000Z",$extra}}""",
        )!!.migration!!

    private fun at(minute: Int, second: Int = 0): Long = 1_783_260_000_000L + minute * 60_000L + second * 1_000L

    @Test
    fun aWaitingSourceSaysAtMostHowManyMoreMinutesRoundedUpAndCopyingAheadHasNoStepNumber() {
        val notice = stopping(""""sourceDrainUntil":"2026-07-05T14:10:00.000Z"""")
        assertEquals("2026-07-05T14:10:00.000Z", notice.sourceDrainUntil)
        assertNull(notice.stepProgress())
        // Web `Math.max(1, Math.ceil(remainingMs / 60_000))`.
        assertEquals(AgentMigrationStoppingLine.Waiting(10), notice.stoppingLine(at(0)))
        assertEquals(AgentMigrationStoppingLine.Waiting(8), notice.stoppingLine(at(2, 1)))
        assertEquals(AgentMigrationStoppingLine.Waiting(1), notice.stoppingLine(at(9, 59)))
        // At or past the deadline the source stops the agent at once.
        assertEquals(AgentMigrationStoppingLine.Stopping, notice.stoppingLine(at(10)))
        assertEquals(AgentMigrationStoppingLine.Stopping, notice.stoppingLine(at(12)))

        val copyingAhead = stopping(""""sourceDrainUntil":"2026-07-05T14:10:00.000Z","precopyCopyingAhead":true""")
        assertNull(copyingAhead.stepProgress())
    }
}
