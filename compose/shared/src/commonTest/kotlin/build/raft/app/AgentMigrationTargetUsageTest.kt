package build.raft.app

import build.raft.app.data.AgentMigrationTargetEligibility
import build.raft.app.data.AgentMigrationTargetUsage
import build.raft.app.data.RuntimeAccountUsageAccount
import build.raft.app.data.RuntimeAccountUsageHealth
import build.raft.app.data.RuntimeAccountUsageKey
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageProvider
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeAccountUsageSnapshot
import build.raft.app.data.RuntimeAccountUsageWindow
import build.raft.app.data.RuntimeAccountUsageWindowScope
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.data.RuntimeLimitResetTest
import build.raft.app.data.RuntimeQuotaLineCopy
import build.raft.app.data.RuntimeQuotaWindowKind
import build.raft.app.data.formatRuntimeQuotaLine
import build.raft.app.data.parseAgentMigrationTargetUsage
import build.raft.app.data.parseSharedAgentMigrationTargets
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The migration targets' `usage` (botiverse/slock #18719, `agentMigrationTargetUsageSchema`,
 * #wg-agent-migration:#46): read strictly per target (unreadable = absent, never the whole answer),
 * shown as given (every window, in order, none picked by name), and the Usage sort reads the same
 * windows. Without it each target reads its own usage as before.
 */
class AgentMigrationTargetUsageTest {
    private val copy =
        RuntimeQuotaLineCopy(
            fiveHour = "5h",
            week = "Week",
            used = { window, percent -> "$window $percent used" },
            usedUp = { window, reset -> "$window used up, back $reset" },
            usedUpNoReset = { window -> "$window used up" },
            attention = { plan -> "$plan · needs attention" },
        )

    private val key64 = "a".repeat(64)

    private fun usageJson(account: String, stale: Boolean = false) =
        """{"collectedAt": "2026-12-09T06:00:00.000Z", "stale": $stale, "account": $account}"""

    private val antigravityAccount =
        """
        {"accountKey": "$key64", "planLabel": "pro", "health": "ok", "windows": [
          {"id": "gemini_weekly", "label": "Gemini Models · Weekly", "status": "ok", "usedRatio": 0.4, "resetsAt": "2026-12-12T00:00:00.000Z", "scope": {"kind": "models", "name": "Gemini Models"}},
          {"id": "gemini_5h", "label": "Gemini Models · 5h", "status": "ok", "usedRatio": 0.12, "scope": {"kind": "models", "name": "Gemini Models"}}
        ]}
        """.trimIndent()

    private fun parse(json: String) = parseAgentMigrationTargetUsage(Json.parseToJsonElement(json))

    @Test
    fun readsUsageAsGiven() {
        val usage = assertNotNull(parse(usageJson(antigravityAccount, stale = true)))
        assertEquals("2026-12-09T06:00:00.000Z", usage.collectedAt)
        assertTrue(usage.stale)
        assertEquals("pro", usage.account.planLabel)
        assertEquals(listOf("Gemini Models · Weekly", "Gemini Models · 5h"), usage.account.windows.map { it.label })
        assertEquals(RuntimeAccountUsageWindowScope.Models("Gemini Models"), usage.account.windows.first().scope)
        // A field this app does not know is left out, not a reason to drop the usage.
        assertNotNull(parse("""{"collectedAt": "2026-12-09T06:00:00.000Z", "stale": false, "future": 1, "account": {"accountKey": "$key64", "health": "ok", "windows": [], "futureField": true}}"""))
    }

    @Test
    fun unreadableUsageIsAbsent() {
        val unreadable =
            listOf(
                // Unknown enum values.
                usageJson("""{"accountKey": "$key64", "health": "throttled", "windows": []}"""),
                usageJson("""{"accountKey": "$key64", "health": "ok", "windows": [{"id": "w", "label": "5h", "status": "nearly_full", "usedRatio": 0.5}]}"""),
                usageJson("""{"accountKey": "$key64", "health": "ok", "windows": [{"id": "w", "label": "5h", "status": "ok", "usedRatio": 0.5, "scope": {"kind": "region"}}]}"""),
                usageJson("""{"accountKey": "$key64", "health": "unsupported", "unsupportedReason": "future_reason", "windows": []}"""),
                // Wrong shapes.
                usageJson("""{"accountKey": "$key64", "health": "ok", "windows": [{"id": "w", "label": "5h", "status": "ok"}]}"""),
                usageJson("""{"accountKey": "$key64", "health": "ok", "windows": [{"id": "w", "label": "5h", "status": "ok", "usedRatio": 1.5}]}"""),
                usageJson("""{"accountKey": "$key64", "health": "ok", "windows": "none"}"""),
                usageJson("""{"accountKey": "$key64", "health": "ok"}"""),
                usageJson("""{"health": "ok", "windows": []}"""),
                usageJson("[]"),
                """{"collectedAt": "2026-12-09T06:00:00.000Z", "stale": "no", "account": $antigravityAccount}""",
                """{"stale": false, "account": $antigravityAccount}""",
                "\"usage\"",
                "null",
            )
        unreadable.forEach { json -> assertNull(parse(json), json) }
        assertNull(parseAgentMigrationTargetUsage(null))
    }

    @Test
    fun malformedUsageKeepsTheTarget() {
        val body =
            """
            {"targets": [
              {"machineId": "m-1", "eligibility": {"ok": true, "reasons": []}, "usage": ${usageJson(antigravityAccount)}},
              {"machineId": "m-2", "eligibility": {"ok": false, "reasons": [{"code": "MIGRATION_TARGET_DISK_FULL", "blocking": true, "owner": {"kind": "self"}}]},
               "usage": ${usageJson("""{"accountKey": "$key64", "health": "brand_new", "windows": []}""")}},
              {"machineId": "m-3", "eligibility": {"ok": true, "reasons": []}, "usage": 42},
              {"machineId": "m-4", "eligibility": {"ok": true, "reasons": []}}
            ]}
            """.trimIndent()
        val parsed = assertNotNull(parseSharedAgentMigrationTargets(body))
        assertEquals(listOf("m-1", "m-2", "m-3", "m-4"), parsed.keys.toList())
        assertNotNull(parsed.getValue("m-1").usage)
        val m2 = parsed.getValue("m-2")
        assertNull(m2.usage)
        assertEquals(false, m2.ok)
        assertEquals(1, m2.reasons.size)
        assertNull(parsed.getValue("m-3").usage)
        assertNull(parsed.getValue("m-4").usage)
    }

    private fun window(label: String, ratio: Double, status: RuntimeAccountUsageWindowStatus = RuntimeAccountUsageWindowStatus.Ok) =
        RuntimeAccountUsageWindow(id = "w_${label.hashCode()}", label = label, status = status, usedRatio = ratio, resetsAt = null)

    private fun account(vararg windows: RuntimeAccountUsageWindow, plan: String? = "max") =
        RuntimeAccountUsageAccount(key64, plan, null, RuntimeAccountUsageHealth.Ok, windows.toList())

    private fun loads(provider: RuntimeAccountUsageProvider, vararg byMachine: Pair<String, RuntimeAccountUsageAccount>): RuntimeQuotaLoads {
        val keys = byMachine.associate { (machineId, _) -> machineId to RuntimeAccountUsageKey(RuntimeLimitResetTest.OWNER, "s1", machineId, provider) }
        val loaded =
            byMachine.associate { (machineId, account) ->
                machineId to
                    RuntimeAccountUsageLoad.Loaded(
                        RuntimeAccountUsageRead.Available(stale = false, snapshot = RuntimeAccountUsageSnapshot(provider.wire, null, listOf(account)))
                    )
            }
        return RuntimeQuotaLoads(keys, loaded)
    }

    private fun lines(
        ids: List<String>,
        quota: RuntimeQuotaLoads,
        eligibility: Map<String, AgentMigrationTargetEligibility>?,
        provider: RuntimeAccountUsageProvider?,
    ): Map<String, String> =
        agentMigrationTargetQuotaSummaries(ids, quota, eligibility, provider)
            .associate { (id, summary) -> id to formatRuntimeQuotaLine(summary, copy) { "in 3 hours" } }

    @Test
    fun antigravityTargetShowsEveryServerWindow() {
        val usage = assertNotNull(parse(usageJson(antigravityAccount)))
        val eligibility = mapOf("m-1" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList(), usage = usage))
        // The Computer's own read would show one window; the Server's pick shows both, in its order.
        val quota =
            loads(
                RuntimeAccountUsageProvider.Antigravity,
                "m-1" to account(window("Gemini Models · Weekly", 0.4), window("Gemini Models · 5h", 0.12), window("Claude and GPT models · 5h", 0.9)),
            )
        assertEquals(
            mapOf("m-1" to "Antigravity Pro · Gemini Models · Weekly 40% used · Gemini Models · 5h 12% used"),
            lines(listOf("m-1"), quota, eligibility, RuntimeAccountUsageProvider.Antigravity),
        )
        assertEquals(0.6, agentMigrationTargetUsageLeft("m-1", quota, eligibility, RuntimeAccountUsageProvider.Antigravity)!!, 1e-9)
    }

    @Test
    fun claudeAndCodexServerWindowsTranslate() {
        val claude = account(window("Current session", 0.28), window("Current week (all models)", 0.6))
        val codex = account(window("Codex · 5 hours", 0.1), window("Codex · 1 week", 0.5), plan = "pro")
        assertEquals(
            mapOf("m-1" to "Claude Max · 5h 28% used · Week 60% used"),
            lines(
                listOf("m-1"),
                RuntimeQuotaLoads(emptyMap(), emptyMap()),
                mapOf("m-1" to AgentMigrationTargetEligibility(true, emptyList(), AgentMigrationTargetUsage("t", false, claude))),
                RuntimeAccountUsageProvider.Claude,
            ),
        )
        assertEquals(
            mapOf("m-1" to "Codex Pro · 5h 10% used · Week 50% used"),
            lines(
                listOf("m-1"),
                RuntimeQuotaLoads(emptyMap(), emptyMap()),
                mapOf("m-1" to AgentMigrationTargetEligibility(true, emptyList(), AgentMigrationTargetUsage("t", false, codex))),
                RuntimeAccountUsageProvider.Codex,
            ),
        )
        assertEquals(
            RuntimeQuotaWindowKind.FiveHour,
            agentMigrationTargetQuotaSummaries(
                listOf("m-1"),
                RuntimeQuotaLoads(emptyMap(), emptyMap()),
                mapOf("m-1" to AgentMigrationTargetEligibility(true, emptyList(), AgentMigrationTargetUsage("t", false, codex))),
                RuntimeAccountUsageProvider.Codex,
            ).single().second.segments.first().kind,
        )
    }

    @Test
    fun absentUsageFallsBackToTheComputersOwnRead() {
        val quota =
            loads(
                RuntimeAccountUsageProvider.Claude,
                "m-1" to account(window("Current week (Opus)", 0.9), window("Current week (all models)", 0.6), window("Current session", 0.28)),
                "m-2" to account(window("Current session", 0.5)),
            )
        val serverPick = account(window("Current session", 0.75))
        val eligibility =
            mapOf(
                // Older server / no permission: no usage.
                "m-1" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                "m-2" to AgentMigrationTargetEligibility(true, emptyList(), AgentMigrationTargetUsage("t", false, serverPick)),
            )
        assertEquals(
            mapOf(
                // Today's line: 5h then Week, per-model window left to the card.
                "m-1" to "Claude Max · 5h 28% used · Week 60% used",
                "m-2" to "Claude Max · 5h 75% used",
            ),
            lines(listOf("m-1", "m-2"), quota, eligibility, RuntimeAccountUsageProvider.Claude),
        )
        assertEquals(
            mapOf("m-1" to "Claude Max · 5h 28% used · Week 60% used", "m-2" to "Claude Max · 5h 50% used"),
            lines(listOf("m-1", "m-2"), quota, null, RuntimeAccountUsageProvider.Claude),
        )
        // The Usage sort follows the line: the rack reading without usage, the Server's windows with it.
        assertEquals(0.1, agentMigrationTargetUsageLeft("m-1", quota, eligibility, RuntimeAccountUsageProvider.Claude)!!, 1e-9)
        assertEquals(0.25, agentMigrationTargetUsageLeft("m-2", quota, eligibility, RuntimeAccountUsageProvider.Claude)!!, 1e-9)
        assertEquals(0.5, agentMigrationTargetUsageLeft("m-2", quota, null, RuntimeAccountUsageProvider.Claude)!!, 1e-9)
        // A runtime that reports no usage ignores it.
        assertEquals(emptyMap<String, String>(), lines(listOf("m-2"), RuntimeQuotaLoads(emptyMap(), emptyMap()), eligibility, null))
    }
}
