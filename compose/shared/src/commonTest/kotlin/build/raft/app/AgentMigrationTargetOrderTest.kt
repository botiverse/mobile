package build.raft.app

import build.raft.app.data.AgentMigrationTargetCapabilityDetail
import build.raft.app.data.AgentMigrationTargetEligibility
import build.raft.app.data.AgentMigrationTargetNotReadyDetail
import build.raft.app.data.AgentMigrationTargetReason
import build.raft.app.data.AgentMigrationTargetReasonOwner
import build.raft.app.data.AgentMigrationTargetSort
import build.raft.app.data.ComputerReadinessAction
import build.raft.app.data.ComputerReadinessBehaviour
import build.raft.app.data.ComputerReadinessEntry
import build.raft.app.data.ComputerReadinessFact
import build.raft.app.data.ComputerReadinessResource
import build.raft.app.data.ComputerReadinessSnapshot
import build.raft.app.data.ComputerReadinessState
import build.raft.app.data.KeyValueAgentMigrationTargetPreferenceRepository
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.agentMigrationTargetRuntimeSignedOut
import build.raft.app.data.agentMigrationTargetVerdict
import build.raft.app.data.parseSharedAgentMigrationTargets
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure unit tests matching `botiverse/slock` `packages/web/tests/migrationTargetOrder.test.ts`
 * (#17630, #17633, #17635): target sorting, runtime filtering, eligibility parsing, verdicts,
 * reason text formatting, signed-out runtime marks, and sort preference persistence.
 */
class AgentMigrationTargetOrderTest {
    private val enReasonCopy =
        AgentMigrationTargetReasonCopy(
            offline = "Offline",
            offlineSince = { "Offline · last seen $it ago" },
            withActor = { r, a -> "$r · $a" },
            computerTooOld = "Update Raft Computer",
            runtimeMissing = { "$it isn't installed" },
            runtimeDetecting = { "Detecting $it…" },
            diskFull = "Not enough disk space",
            signedOut = { "$it signed out" },
            rejected = { "$it account rejected" },
            usageLimit = { "$it usage used up" },
            backIn = { "back in $it" },
            needsAction = "Waiting on its owner",
            canUpdateSelf = "you can update it",
            canUpdateOther = { "$it can update it" },
            canInstallSelf = "you can install it",
            canInstallOther = { "$it can install it" },
            canSignInSelf = "you can sign in",
            canSignInOther = { "$it can sign in" },
            canSignInAgainSelf = "you can sign in again",
            canSignInAgainOther = { "$it can sign in again" },
            canFixSelf = "You can fix it",
            canFixOther = { "$it can fix it" },
            formatDuration = { unit, count ->
                when (unit) {
                    AgentMigrationDurationUnit.Minutes -> if (count == 1) "1 minute" else "$count minutes"
                    AgentMigrationDurationUnit.Hours -> if (count == 1) "1 hour" else "$count hours"
                    AgentMigrationDurationUnit.Days -> if (count == 1) "1 day" else "$count days"
                }
            },
        )

    @Test
    fun ordersTargetsAcrossAllFourSortsWithThisDevicePinAndUnavailableLast() {
        val items =
            listOf(
                AgentMigrationTargetOrderFields("mac-10", AgentMigrationTargetReadiness.Ready, usageLeft = 0.0, agentCount = 1),
                AgentMigrationTargetOrderFields("mac-2", AgentMigrationTargetReadiness.Ready, usageLeft = 0.8, agentCount = 4),
                AgentMigrationTargetOrderFields("box-warn", AgentMigrationTargetReadiness.Warning, usageLeft = 0.9, agentCount = 0),
                AgentMigrationTargetOrderFields("box-unknown", AgentMigrationTargetReadiness.Ready, usageLeft = null, agentCount = 0),
                AgentMigrationTargetOrderFields("box-a", AgentMigrationTargetReadiness.Ready, usageLeft = 0.2, agentCount = 2),
                AgentMigrationTargetOrderFields("box-off", AgentMigrationTargetReadiness.Unavailable, usageLeft = 0.9, agentCount = 0, thisDevice = true),
            )

        assertEquals(
            listOf("box-a", "mac-2", "box-unknown", "mac-10", "box-warn", "box-off"),
            orderAgentMigrationTargets(items, AgentMigrationTargetSort.Recommended) { it }.map { it.name },
        )
        assertEquals(
            listOf("box-warn", "mac-2", "box-a", "box-unknown", "mac-10", "box-off"),
            orderAgentMigrationTargets(items, AgentMigrationTargetSort.Usage) { it }.map { it.name },
        )
        assertEquals(
            listOf("box-unknown", "box-warn", "mac-10", "box-a", "mac-2", "box-off"),
            orderAgentMigrationTargets(items, AgentMigrationTargetSort.Agents) { it }.map { it.name },
        )
        assertEquals(
            listOf("box-a", "box-unknown", "box-warn", "mac-2", "mac-10", "box-off"),
            orderAgentMigrationTargets(items, AgentMigrationTargetSort.Name) { it }.map { it.name },
        )

        val withOnlineThisDevice =
            items + AgentMigrationTargetOrderFields("zebra-laptop", AgentMigrationTargetReadiness.Warning, usageLeft = 0.0, agentCount = 9, thisDevice = true)
        assertEquals(
            "zebra-laptop",
            orderAgentMigrationTargets(withOnlineThisDevice, AgentMigrationTargetSort.Name) { it }.first().name,
        )
    }

    @Test
    fun unavailableTargetsEndTheirGroupOrderedByChosenSort() {
        // slock#19230 / #proj-raft-computer:#216: every computer is listed, including ones without
        // the agent's runtime (unavailable); inside a group choosable rows come first in the sort,
        // then unavailable rows at the end in the same sort among themselves.
        val mixed =
            listOf(
                AgentMigrationTargetOrderFields("mac-10", AgentMigrationTargetReadiness.Ready, usageLeft = 0.0, agentCount = 1),
                AgentMigrationTargetOrderFields("mac-2", AgentMigrationTargetReadiness.Ready, usageLeft = 0.8, agentCount = 4),
                AgentMigrationTargetOrderFields("box-warn", AgentMigrationTargetReadiness.Warning, usageLeft = 0.9, agentCount = 0),
                AgentMigrationTargetOrderFields("box-unknown", AgentMigrationTargetReadiness.Ready, usageLeft = null, agentCount = 0),
                AgentMigrationTargetOrderFields("old-laptop", AgentMigrationTargetReadiness.Unavailable, usageLeft = 0.9, agentCount = 0),
                AgentMigrationTargetOrderFields("zz-codex-box", AgentMigrationTargetReadiness.Unavailable, usageLeft = null, agentCount = 0),
                AgentMigrationTargetOrderFields("aa-antigravity", AgentMigrationTargetReadiness.Unavailable, usageLeft = null, agentCount = 7),
            )
        fun tail(sort: AgentMigrationTargetSort): List<String> =
            orderAgentMigrationTargets(mixed, sort) { it }.takeLast(3).map { it.name }

        assertEquals(listOf("aa-antigravity", "old-laptop", "zz-codex-box"), tail(AgentMigrationTargetSort.Name))
        assertEquals(listOf("old-laptop", "zz-codex-box", "aa-antigravity"), tail(AgentMigrationTargetSort.Agents))
        assertEquals(listOf("old-laptop", "zz-codex-box", "aa-antigravity"), tail(AgentMigrationTargetSort.Usage))
        for (sort in AgentMigrationTargetSort.entries) {
            val readiness = orderAgentMigrationTargets(mixed, sort) { it }.map { it.readiness }
            assertEquals(
                listOf(
                    AgentMigrationTargetReadiness.Unavailable,
                    AgentMigrationTargetReadiness.Unavailable,
                    AgentMigrationTargetReadiness.Unavailable,
                ),
                readiness.takeLast(3),
                "Unavailable rows must sit at the tail for $sort",
            )
            assertFalse(
                AgentMigrationTargetReadiness.Unavailable in readiness.dropLast(3),
                "Choosable rows must precede unavailable rows for $sort",
            )
        }
    }

    @Test
    fun runtimePredicatesAndChoicesMatchWebRules() {
        assertTrue(agentMigrationTargetRunsRuntime(emptyList(), "cursor"))
        assertTrue(agentMigrationTargetRunsRuntime(listOf("pi"), "pi-sdk"))
        assertFalse(agentMigrationTargetRunsRuntime(listOf("codex"), "claude"))

        // Empty runtimes are kept by the filter; empty chosen list keeps everything.
        assertTrue(agentMigrationTargetHasRuntime(emptyList(), listOf("claude")))
        assertTrue(agentMigrationTargetHasRuntime(listOf("codex"), emptyList()))
        assertFalse(agentMigrationTargetHasRuntime(listOf("codex"), listOf("claude")))
        assertTrue(agentMigrationTargetHasRuntime(listOf("pi"), listOf("pi-sdk")))

        val computers =
            listOf(
                AgentMigrationComputer("m-1", "A", isComputer = true, online = true, runtimes = listOf("codex", "gemini")),
                AgentMigrationComputer("m-2", "B", isComputer = true, online = true, runtimes = listOf("codex", "claude")),
                AgentMigrationComputer("m-3", "C", isComputer = true, online = true, runtimes = listOf("codex")),
            )
        val choices = agentMigrationTargetRuntimeChoices("claude", computers)
        assertEquals(listOf("claude" to 1, "codex" to 3, "gemini" to 1), choices.map { it.runtime to it.count })
        assertEquals(listOf(listOf("claude"), listOf("codex"), listOf("gemini")), choices.map { it.runtimes })
    }

    @Test
    fun piAndPiSdkStayDistinctRuntimeFilterChoicesWhilePiSdkMatchesLegacyPiComputers() {
        // Phase 3 (slock #17309): `pi` ("Pi") and `pi-sdk` ("Pi (Legacy SDK)") have distinct names,
        // so each is its own filter entry; `pi-sdk` still matches computers reporting legacy `pi`.
        assertEquals("pi", agentMigrationRuntimeFilterKey("pi"))
        assertEquals("pi-sdk", agentMigrationRuntimeFilterKey("pi-sdk"))
        assertEquals("builtin", agentMigrationRuntimeFilterKey("builtin"))
        assertEquals("custom-rt", agentMigrationRuntimeFilterKey("custom-rt"))

        val computers =
            listOf(
                AgentMigrationComputer("m-pi", "Pi Box", isComputer = true, online = true, runtimes = listOf("pi")),
                AgentMigrationComputer("m-both", "Both Box", isComputer = true, online = true, runtimes = listOf("pi", "pi-sdk")),
                AgentMigrationComputer("m-sdk", "SDK Box", isComputer = true, online = true, runtimes = listOf("pi-sdk")),
                AgentMigrationComputer("m-claude", "Claude Box", isComputer = true, online = true, runtimes = listOf("claude")),
            )
        val choices = agentMigrationTargetRuntimeChoices("pi-sdk", computers)
        assertEquals(
            listOf(
                AgentMigrationRuntimeChoice("pi-sdk", listOf("pi-sdk"), 3),
                AgentMigrationRuntimeChoice("pi", listOf("pi"), 2),
                AgentMigrationRuntimeChoice("claude", listOf("claude"), 1),
            ),
            choices,
        )
        val chosen = agentMigrationRuntimeFilterIds(choices, listOf("pi-sdk"))
        assertEquals(listOf("pi-sdk"), chosen)
        assertEquals(
            listOf(true, true, true, false),
            computers.map { agentMigrationTargetHasRuntime(it.runtimes, chosen) },
        )

        val apart =
            agentMigrationTargetRuntimeChoices(
                "claude",
                listOf(
                    AgentMigrationComputer("m-1", "A", isComputer = true, online = true, runtimes = listOf("claude", "pi")),
                    AgentMigrationComputer("m-2", "B", isComputer = true, online = true, runtimes = listOf("pi-sdk")),
                    AgentMigrationComputer("m-3", "C", isComputer = true, online = true, runtimes = listOf("codex")),
                ),
            )
        assertEquals(
            listOf(
                AgentMigrationRuntimeChoice("pi-sdk", listOf("pi-sdk"), 2),
                AgentMigrationRuntimeChoice("pi", listOf("pi"), 1),
            ),
            apart.filter { choice -> choice.runtimes.any { it.startsWith("pi") } },
        )
    }

    @Test
    fun parsesEligibilityLenientlyAndComputesVerdicts() {
        assertNull(parseSharedAgentMigrationTargets("{}"))
        assertNull(parseSharedAgentMigrationTargets("not json"))

        val body =
            """
            {
              "targets": [
                {
                  "machineId": "m-1",
                  "eligibility": {
                    "ok": true,
                    "reasons": [
                      {"code": "FUTURE_UNKNOWN_REASON", "blocking": false, "owner": {"kind": "self"}},
                      {"code": "TARGET_RUNTIME_NOT_READY", "detail": "usage_limit", "resetAt": "2026-10-24T00:00:00.000Z", "blocking": false, "owner": {"kind": "machineOwner", "userId": "u-1", "name": "Tao"}}
                    ]
                  }
                },
                {
                  "machineId": "m-2",
                  "eligibility": {
                    "ok": false,
                    "reasons": [
                      {"code": "MIGRATION_TARGET_DISK_FULL", "blocking": true, "owner": {"kind": "admin", "userId": "u-2", "name": "Artin"}}
                    ]
                  }
                }
              ]
            }
            """.trimIndent()
        val parsed = assertNotNull(parseSharedAgentMigrationTargets(body))
        assertEquals(2, parsed.size)
        val m1 = assertNotNull(parsed["m-1"])
        assertTrue(m1.ok)
        assertEquals(1, m1.reasons.size)

        val m1Online = agentMigrationTargetVerdict(m1, online = true)
        assertFalse(m1Online.blocked)
        assertNull(m1Online.reason)
        assertTrue(m1Online.warning is AgentMigrationTargetReason.TargetRuntimeNotReady)

        // Offline always blocks even when server eligibility previously said ok=true.
        val m1Offline = agentMigrationTargetVerdict(m1, online = false)
        assertTrue(m1Offline.blocked)
        assertTrue(m1Offline.reason is AgentMigrationTargetReason.TargetComputerOffline)

        val m2Verdict = agentMigrationTargetVerdict(parsed["m-2"], online = true)
        assertTrue(m2Verdict.blocked)
        assertTrue(m2Verdict.reason is AgentMigrationTargetReason.MigrationTargetDiskFull)
    }

    @Test
    fun formatsEveryEligibilityReasonAndSignedOutMark() {
        val now = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-10-23T12:00:00.000Z"))
        val tao = AgentMigrationTargetReasonOwner.MachineOwner("u-1", "Tao")
        val self = AgentMigrationTargetReasonOwner.Self

        assertEquals(
            "Offline · last seen 3 hours ago",
            agentMigrationTargetReasonText(
                AgentMigrationTargetReason.TargetComputerOffline(self),
                "Claude Code",
                lastHeartbeat = "2026-10-23T09:00:00.000Z",
                offlineObservedAtMs = null,
                nowMillis = now,
                copy = enReasonCopy,
            ),
        )
        assertEquals(
            "Update Raft Computer · Tao can update it",
            agentMigrationTargetReasonText(
                AgentMigrationTargetReason.MigrationResumableCapabilityRequired(tao),
                "Claude Code",
                null,
                null,
                now,
                enReasonCopy,
            ),
        )
        assertEquals(
            "Claude Code isn't installed · you can install it",
            agentMigrationTargetReasonText(
                AgentMigrationTargetReason.ComputerCapabilityInsufficient(AgentMigrationTargetCapabilityDetail.RuntimeMissing, self),
                "Claude Code",
                null,
                null,
                now,
                enReasonCopy,
            ),
        )
        assertEquals(
            "Detecting Claude Code…",
            agentMigrationTargetReasonText(
                AgentMigrationTargetReason.TargetRuntimeDetectionPending(self),
                "Claude Code",
                null,
                null,
                now,
                enReasonCopy,
            ),
        )
        assertEquals(
            "Not enough disk space",
            agentMigrationTargetReasonText(
                AgentMigrationTargetReason.MigrationTargetDiskFull(tao),
                "Claude Code",
                null,
                null,
                now,
                enReasonCopy,
            ),
        )
        assertEquals(
            "Claude Code usage used up · back in 6 days",
            agentMigrationTargetReasonText(
                AgentMigrationTargetReason.TargetRuntimeNotReady(
                    detail = AgentMigrationTargetNotReadyDetail.UsageLimit,
                    resetAt = "2026-10-29T12:00:00.000Z",
                    owner = tao,
                ),
                "Claude Code",
                null,
                null,
                now,
                enReasonCopy,
            ),
        )
        assertEquals(
            "Claude Code usage used up",
            agentMigrationTargetReasonText(
                AgentMigrationTargetReason.TargetRuntimeNotReady(
                    detail = AgentMigrationTargetNotReadyDetail.UsageLimit,
                    resetAt = "2026-10-23T11:00:00.000Z",
                    owner = tao,
                ),
                "Claude Code",
                null,
                null,
                now,
                enReasonCopy,
            ),
        )
        assertEquals(
            "Claude Code account rejected · Tao can sign in again",
            agentMigrationTargetReasonText(
                AgentMigrationTargetReason.TargetRuntimeNotReady(
                    detail = AgentMigrationTargetNotReadyDetail.Rejected,
                    owner = tao,
                ),
                "Claude Code",
                null,
                null,
                now,
                enReasonCopy,
            ),
        )
        assertEquals(
            "Tao can fix it",
            agentMigrationTargetReasonText(
                AgentMigrationTargetReason.TargetNeedsOwnerAction(tao),
                "Claude Code",
                null,
                null,
                now,
                enReasonCopy,
            ),
        )

        val readiness =
            ComputerReadinessSnapshot(
                own = ComputerReadinessEntry(state = ComputerReadinessState.Ready),
                runtimes =
                    mapOf(
                        "claude" to
                            ComputerReadinessEntry(
                                state = ComputerReadinessState.Blocked,
                                action = ComputerReadinessAction.SignIn,
                                primary =
                                    ComputerReadinessFact(
                                        resource = ComputerReadinessResource.Login("shared:claude"),
                                        code = "signed_out",
                                        behaviour = ComputerReadinessBehaviour.Blocked,
                                        sinceMs = 1L,
                                    ),
                            ),
                        "codex" to ComputerReadinessEntry(state = ComputerReadinessState.Ready),
                    ),
            )
        assertTrue(agentMigrationTargetRuntimeSignedOut(readiness, "claude"))
        assertFalse(agentMigrationTargetRuntimeSignedOut(readiness, "codex"))
    }

    private class MapPreferenceStore : SharedPreferenceStore {
        private val values = mutableMapOf<String, String>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    @Test
    fun sortPreferencesPersistAndFallbackOnInvalidValue() {
        val backing = MapPreferenceStore()
        val repo = KeyValueAgentMigrationTargetPreferenceRepository(backing)
        assertEquals(AgentMigrationTargetSort.Recommended, repo.readSort())

        repo.writeSort(AgentMigrationTargetSort.Usage)
        assertEquals("usage", backing.getString(KeyValueAgentMigrationTargetPreferenceRepository.KEY_SORT))
        assertEquals(AgentMigrationTargetSort.Usage, repo.readSort())

        backing.putString(KeyValueAgentMigrationTargetPreferenceRepository.KEY_SORT, "bogus")
        assertEquals(AgentMigrationTargetSort.Recommended, repo.readSort())
    }
}
