package build.raft.app

import build.raft.app.data.AgentWorkerDoing
import build.raft.app.data.AgentWorkerEventKind
import build.raft.app.data.AgentWorkerObservedStep
import build.raft.app.data.AgentWorkerOutputKind
import build.raft.app.data.AgentWorkerRow
import build.raft.app.data.AgentWorkerState
import build.raft.app.data.AgentWorkerTimelineEventData
import build.raft.app.data.AgentWorkerTimelineVariant
import build.raft.app.data.AgentWorkersComputerSnapshot
import build.raft.app.data.AgentWorkersReadSnapshot
import build.raft.app.data.parseSharedAgentWorkerTimeline
import build.raft.app.data.parseSharedAgentWorkersRead
import build.raft.app.data.projectAgentWorkerTimelineEvents
import build.raft.app.members.AgentWorkerMemoryDisplay
import build.raft.app.members.AgentWorkerObservedOutput
import build.raft.app.members.formatWorkerOneDecimal
import build.raft.app.members.resolveAgentWorkerObservedSummary
import build.raft.app.members.resolveWorkerMemoryDisplay
import build.raft.app.model.MemberId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure unit tests for Worker observability (`machine:worker-observed-v1`, `slock#18270` / `#18277`).
 */
class MembersAgentWorkerObservedTest {
    private val baseTime = "2026-12-04T10:00:00.000Z"
    private val baseMillis = 1_796_378_400_000L

    private fun workerRow(
        turnStartedAt: String? = "2026-12-04T09:50:00.000Z",
        lastEventAt: String? = "2026-12-04T09:59:20.000Z",
        doing: AgentWorkerDoing? = AgentWorkerDoing.Model,
        tool: String? = "Read",
        lastOutputAt: String? = "2026-12-04T09:55:00.000Z",
        outputKind: AgentWorkerOutputKind? = AgentWorkerOutputKind.Files,
        noOutputForMs: Long? = 300_000L,
        noOutputAfterMs: Long? = 600_000L,
        cpuPct: Int? = 85,
        rssBytes: Long? = 1_503_238_554L,
        steps: List<AgentWorkerObservedStep>? = listOf(AgentWorkerObservedStep("Bash", "2026-12-04T09:59:20.000Z")),
    ) = AgentWorkerRow(
        agentId = MemberId("ag-1"),
        worker = "w1",
        since = "2026-12-04T09:30:00.000Z",
        state = AgentWorkerState.Running,
        turnStartedAt = turnStartedAt,
        lastEventAt = lastEventAt,
        doing = doing,
        tool = tool,
        lastOutputAt = lastOutputAt,
        outputKind = outputKind,
        noOutputForMs = noOutputForMs,
        noOutputAfterMs = noOutputAfterMs,
        cpuPct = cpuPct,
        rssBytes = rssBytes,
        steps = steps,
    )

    @Test
    fun parsesObservedFieldsComputerAndNoOutputTimelineEvent() {
        val raw =
            """
            {
              "status": "known",
              "receivedAt": "2026-12-04T10:00:00.000Z",
              "ageMs": 1000,
              "stale": false,
              "computer": { "cores": 8, "load1": 3.45 },
              "workers": [
                {
                  "agentId": "ag-1",
                  "worker": "w1",
                  "since": "2026-12-04T09:30:00.000Z",
                  "state": "running",
                  "turnStartedAt": "2026-12-04T09:50:00.000Z",
                  "lastOutputAt": "2026-12-04T09:55:00.000Z",
                  "outputKind": "commit",
                  "noOutputForMs": 300000,
                  "noOutputAfterMs": 1800000,
                  "cpuPct": 120,
                  "rssBytes": 536870912,
                  "steps": [{ "tool": "Bash", "at": "2026-12-04T09:59:00.000Z" }]
                }
              ]
            }
            """.trimIndent()
        val parsed = assertIs<AgentWorkersReadSnapshot.Known>(parseSharedAgentWorkersRead(raw))
        assertEquals(AgentWorkersComputerSnapshot(cores = 8, load1 = 3.45), parsed.computer)
        val row = parsed.workers.single()
        assertEquals(AgentWorkerOutputKind.Commit, row.outputKind)
        assertEquals(300_000L, row.noOutputForMs)
        assertEquals(1_800_000L, row.noOutputAfterMs)
        assertEquals(120, row.cpuPct)
        assertEquals(536_870_912L, row.rssBytes)
        assertEquals(listOf("Bash"), row.steps?.map { it.tool })

        val timelineRaw =
            """
            {
              "launchId": "ln-1",
              "events": [
                {
                  "seq": 4,
                  "kind": "no_output",
                  "occurredAt": "2026-12-04T10:15:00.000Z",
                  "data": { "sinceAt": "2026-12-04T09:50:00.000Z", "doing": "tool", "tool": "Bash" }
                }
              ]
            }
            """.trimIndent()
        val timeline = checkNotNull(parseSharedAgentWorkerTimeline(timelineRaw))
        val event = timeline.events.single()
        assertEquals(AgentWorkerEventKind.NoOutput, event.kind)
        val noOutput = assertIs<AgentWorkerTimelineEventData.NoOutput>(event.data)
        assertEquals("Bash", noOutput.tool)
        val projected = projectAgentWorkerTimelineEvents(timeline.events).single()
        assertEquals(AgentWorkerTimelineVariant.Warning, projected.variant)
        assertTrue(projected.warning)
        assertEquals(25L * 60_000L, projected.elapsedMs)
    }

    @Test
    fun failQuietOnOlderDaemonsAndStaleSnapshots() {
        val legacyRow =
            workerRow(
                lastOutputAt = null,
                outputKind = null,
                noOutputForMs = null,
                noOutputAfterMs = null,
                cpuPct = null,
                rssBytes = null,
                steps = null,
            )
        assertNull(resolveAgentWorkerObservedSummary(legacyRow, stale = false, nowMillis = baseMillis, readAtMillis = baseMillis))
        assertNull(resolveAgentWorkerObservedSummary(workerRow(), stale = true, nowMillis = baseMillis, readAtMillis = baseMillis))
    }

    @Test
    fun outputStallWarningBeforeTurnJustNowAndToolActionSuppression() {
        // Output within threshold: no warning, action uses steps[0].tool ("Bash").
        val normal = checkNotNull(resolveAgentWorkerObservedSummary(workerRow(), stale = false, nowMillis = baseMillis, readAtMillis = baseMillis))
        val outNormal = assertIs<AgentWorkerObservedOutput.LastOutputAgo>(normal.output)
        assertFalse(outNormal.warning)
        assertEquals(AgentWorkerOutputKind.Files, outNormal.kind)
        assertEquals("Bash", normal.action?.tool)
        assertFalse(normal.action?.startsLine ?: true)

        // Past threshold: warning becomes true.
        val warned =
            checkNotNull(
                resolveAgentWorkerObservedSummary(
                    workerRow(noOutputForMs = 700_000L, noOutputAfterMs = 600_000L),
                    stale = false,
                    nowMillis = baseMillis,
                    readAtMillis = baseMillis,
                )
            )
        assertTrue(warned.output?.warning == true)

        // Threshold 0 = disabled: never warns even with huge noOutputForMs.
        val disabled =
            checkNotNull(
                resolveAgentWorkerObservedSummary(
                    workerRow(noOutputForMs = 3_600_000L, noOutputAfterMs = 0L),
                    stale = false,
                    nowMillis = baseMillis,
                    readAtMillis = baseMillis,
                )
            )
        assertFalse(disabled.output?.warning == true)

        // Last output before turnStartedAt -> NoOutputThisTurn, stretch counts from turn start (10m) vs threshold (15m -> no warning).
        val beforeTurn =
            checkNotNull(
                resolveAgentWorkerObservedSummary(
                    workerRow(
                        turnStartedAt = "2026-12-04T09:50:00.000Z",
                        lastOutputAt = "2026-12-04T09:40:00.000Z",
                        noOutputForMs = 20L * 60_000L,
                        noOutputAfterMs = 15L * 60_000L,
                    ),
                    stale = false,
                    nowMillis = baseMillis,
                    readAtMillis = baseMillis,
                )
            )
        val noOutTurn = assertIs<AgentWorkerObservedOutput.NoOutputThisTurn>(beforeTurn.output)
        assertFalse(noOutTurn.warning)

        // Under 2 min -> LastOutputJustNow.
        val justNow =
            checkNotNull(
                resolveAgentWorkerObservedSummary(
                    workerRow(noOutputForMs = 60_000L),
                    stale = false,
                    nowMillis = baseMillis,
                    readAtMillis = baseMillis,
                )
            )
        assertIs<AgentWorkerObservedOutput.LastOutputJustNow>(justNow.output)

        // doing == Tool suppresses last action.
        val inTool =
            checkNotNull(
                resolveAgentWorkerObservedSummary(
                    workerRow(doing = AgentWorkerDoing.Tool),
                    stale = false,
                    nowMillis = baseMillis,
                    readAtMillis = baseMillis,
                )
            )
        assertNull(inTool.action)
    }

    @Test
    fun formatsOneDecimalAndMemoryUnits() {
        assertEquals("7.8", formatWorkerOneDecimal(7.84))
        assertEquals("1.4", formatWorkerOneDecimal(1.4))
        assertEquals(AgentWorkerMemoryDisplay.Gigabytes("1.4"), resolveWorkerMemoryDisplay(1_503_238_554L))
        assertEquals(AgentWorkerMemoryDisplay.Megabytes(512), resolveWorkerMemoryDisplay(536_870_912L))
        assertNull(resolveWorkerMemoryDisplay(0L))
        assertNull(resolveWorkerMemoryDisplay(null))
    }
}
