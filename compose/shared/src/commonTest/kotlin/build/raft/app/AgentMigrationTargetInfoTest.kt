package build.raft.app

import build.raft.app.data.ComputerSizeStatus
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Move dialog target list's computer line and details (web targetComputerInfo.ts,
 * botiverse/slock 424c5203 #11038, row order from #11086 716c3711, "used" from #11855 96cc6349; strings from
 * packages/web/src/i18n/messages/en.ts).
 */
class AgentMigrationTargetInfoTest {
    private val gb = 1024.0 * 1024.0 * 1024.0

    private val en =
        AgentMigrationTargetInfoCopy(
            offline = "Offline",
            memoryUsed = { "RAM $it used" },
            diskUsed = { "Disk $it used" },
            agents = { count -> if (count == 0) "No agents" else if (count == 1) "1 agent" else "$count agents" }
        )

    private fun computer(
        online: Boolean = true,
        memory: ComputerSizeStatus? = null,
        disk: ComputerSizeStatus? = null,
        agents: Int? = null
    ) = AgentMigrationComputer("m", "Studio Mac", isComputer = true, online = online, offline = !online, agentCount = agents, diskStatus = disk, memoryStatus = memory)

    /** The facts as the row reads them, " · " between them; no facts, no line. */
    private fun infoLine(machine: AgentMigrationComputer, copy: AgentMigrationTargetInfoCopy): String? =
        agentMigrationTargetInfoFacts(machine, copy).takeIf { it.isNotEmpty() }?.joinToString(" · ")

    @Test
    fun eachFactIsItsOwnEntrySoTheRowBreaksOnlyBetweenThem() {
        val memory = ComputerSizeStatus(12 * gb, 32 * gb)
        val disk = ComputerSizeStatus(120 * gb, 500 * gb)
        assertEquals(listOf("3 agents", "RAM 63% used", "Disk 76% used"), agentMigrationTargetInfoFacts(computer(memory = memory, disk = disk, agents = 3), en))
        assertEquals(emptyList(), agentMigrationTargetInfoFacts(computer(), en))
    }

    @Test
    fun theLineSaysAgentsThenMemoryThenDiskLeavingOutWhatIsUnknown() {
        val memory = ComputerSizeStatus(12 * gb, 32 * gb)
        val disk = ComputerSizeStatus(120 * gb, 500 * gb)
        val cases =
            listOf(
                computer(memory = memory, disk = disk, agents = 3) to "3 agents · RAM 63% used · Disk 76% used",
                // An older Computer reports no memory: the part is left out.
                computer(disk = disk, agents = 1) to "1 agent · Disk 76% used",
                computer(agents = 0) to "No agents",
                // Offline: said first; a lingering report is ignored.
                computer(online = false, memory = memory, disk = disk, agents = 3) to "Offline · 3 agents",
                computer() to null
            )
        cases.forEach { (machine, expected) -> assertEquals(expected, infoLine(machine, en)) }
    }

    @Test
    fun offlineDurationIsCoarseFromTheLastHeartbeat() {
        val now = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-10-23T12:00:00.000Z"))
        assertEquals(AgentMigrationDurationUnit.Minutes to 1, agentMigrationOfflineDuration("2026-10-23T12:00:00.000Z", now))
        assertEquals(AgentMigrationDurationUnit.Minutes to 25, agentMigrationOfflineDuration("2026-10-23T11:35:00.000Z", now))
        assertEquals(AgentMigrationDurationUnit.Hours to 3, agentMigrationOfflineDuration("2026-10-23T09:00:00.000Z", now))
        assertEquals(AgentMigrationDurationUnit.Days to 2, agentMigrationOfflineDuration("2026-10-21T12:00:00.000Z", now))
        assertEquals(null, agentMigrationOfflineDuration(null, now))
    }

    @Test
    fun lowDiskReplacesDiskPercentWithWarningAndOfflineStaysNull() {
        val lowDisk = ComputerSizeStatus(availableBytes = 1_800_000_000.0, totalBytes = 228_000_000_000.0)
        val healthyDisk = ComputerSizeStatus(availableBytes = 120 * gb, totalBytes = 500 * gb)
        val memory = ComputerSizeStatus(12 * gb, 32 * gb)

        val lowOnline = computer(online = true, memory = memory, disk = lowDisk, agents = 2)
        assertEquals("2 agents · RAM 63% used", infoLine(lowOnline, en))
        assertEquals("Low disk: 1.8 GB free", agentMigrationTargetDiskLowWarning(lowOnline, en))

        val lowOnlineOnlyDisk = computer(online = true, disk = lowDisk)
        assertEquals(null, infoLine(lowOnlineOnlyDisk, en))
        assertEquals("Low disk: 1.8 GB free", agentMigrationTargetDiskLowWarning(lowOnlineOnlyDisk, en))

        val healthyOnline = computer(online = true, disk = healthyDisk, agents = 1)
        assertEquals("1 agent · Disk 76% used", infoLine(healthyOnline, en))
        assertEquals(null, agentMigrationTargetDiskLowWarning(healthyOnline, en))

        val lowOffline = computer(online = false, disk = lowDisk, agents = 2)
        assertEquals("Offline · 2 agents", infoLine(lowOffline, en))
        assertEquals(null, agentMigrationTargetDiskLowWarning(lowOffline, en))

        // Threshold boundaries: requires BOTH < 10% AND < 20 GiB free.
        val smallDiskHighPercent = computer(online = true, disk = ComputerSizeStatus(15 * gb, 100 * gb))
        assertEquals("Disk 85% used", infoLine(smallDiskHighPercent, en))
        assertEquals(null, agentMigrationTargetDiskLowWarning(smallDiskHighPercent, en))

        val hugeDiskLowPercentRoomy = computer(online = true, disk = ComputerSizeStatus(25 * gb, 1000 * gb))
        assertEquals("Disk 98% used", infoLine(hugeDiskLowPercentRoomy, en))
        assertEquals(null, agentMigrationTargetDiskLowWarning(hugeDiskLowPercentRoomy, en))

        val hugeDiskBelowBothThresholds = computer(online = true, disk = ComputerSizeStatus(19 * gb, 500 * gb))
        assertEquals(null, infoLine(hugeDiskBelowBothThresholds, en))
        assertEquals("Low disk: 20.4 GB free", agentMigrationTargetDiskLowWarning(hugeDiskBelowBothThresholds, en))
    }

    @Test
    fun rowRuntimeFilterHidesDeprecatedExceptAgentsOwnRuntime() {
        val reported = listOf(" claude ", "kimi", "kimi-sdk", "copilot", "gemini", "pi", "pi-sdk", "builtin", " ")
        assertEquals(
            listOf("claude", "kimi-sdk", "pi", "builtin"),
            filterAgentMigrationTargetRowRuntimes(reported, agentRuntime = "claude"),
        )
        assertEquals(
            listOf("claude", "kimi-sdk", "gemini", "pi", "builtin"),
            filterAgentMigrationTargetRowRuntimes(reported, agentRuntime = "gemini"),
        )
        assertEquals(
            listOf("claude", "kimi-sdk", "pi", "pi-sdk", "builtin"),
            filterAgentMigrationTargetRowRuntimes(reported, agentRuntime = " pi-sdk "),
        )
        assertEquals(
            listOf("claude", "kimi", "kimi-sdk", "pi", "builtin"),
            filterAgentMigrationTargetRowRuntimes(reported, agentRuntime = "KIMI"),
        )
        assertEquals(
            emptyList(),
            filterAgentMigrationTargetRowRuntimes(listOf("gemini", "copilot"), agentRuntime = "claude"),
        )
    }

    @Test
    fun rowRuntimeMarksDeduplicateByBrandMergeSignedOutAndCapAtFive() {
        val mixedPi =
            collapseAgentMigrationTargetRuntimeMarks(
                listOf(
                    AgentMigrationTargetRuntimeMarkState("pi", signedOut = true),
                    AgentMigrationTargetRuntimeMarkState("pi-sdk", signedOut = false),
                    AgentMigrationTargetRuntimeMarkState("builtin", signedOut = true),
                    AgentMigrationTargetRuntimeMarkState("kimi", signedOut = true),
                    AgentMigrationTargetRuntimeMarkState("kimi-sdk", signedOut = true),
                    AgentMigrationTargetRuntimeMarkState("custom-a", signedOut = false),
                    AgentMigrationTargetRuntimeMarkState("custom-b", signedOut = false),
                ),
            )
        assertEquals(
            listOf(
                AgentMigrationTargetRuntimeMarkState("pi", signedOut = false),
                AgentMigrationTargetRuntimeMarkState("kimi", signedOut = true),
                AgentMigrationTargetRuntimeMarkState("custom-a", signedOut = false),
                AgentMigrationTargetRuntimeMarkState("custom-b", signedOut = false),
            ),
            mixedPi.visible,
        )
        assertEquals(0, mixedPi.overflowCount)

        // Reverse order (ready first, signed-out second) still stays ready.
        val readyThenSignedOut =
            collapseAgentMigrationTargetRuntimeMarks(
                listOf(
                    AgentMigrationTargetRuntimeMarkState("pi", signedOut = false),
                    AgentMigrationTargetRuntimeMarkState("builtin", signedOut = true),
                ),
            )
        assertEquals(listOf(AgentMigrationTargetRuntimeMarkState("pi", signedOut = false)), readyThenSignedOut.visible)

        // Exactly 5 distinct marks show no "+N"; 8 distinct marks cap at 5 with "+3".
        val five =
            collapseAgentMigrationTargetRuntimeMarks(
                listOf("claude", "codex", "grok", "pi", "antigravity").map {
                    AgentMigrationTargetRuntimeMarkState(it, signedOut = false)
                },
            )
        assertEquals(5, five.visible.size)
        assertEquals(0, five.overflowCount)

        val eightWithDuplicates =
            collapseAgentMigrationTargetRuntimeMarks(
                listOf("claude", "codex", "grok", "pi", "builtin", "antigravity", "kimi-sdk", "opencode", "cursor").map {
                    AgentMigrationTargetRuntimeMarkState(it, signedOut = false)
                },
            )
        assertEquals(
            listOf("claude", "codex", "grok", "pi", "antigravity"),
            eightWithDuplicates.visible.map { it.runtime },
        )
        assertEquals(3, eightWithDuplicates.overflowCount)
    }
}
