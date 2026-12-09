package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The compact quota line of the machine/runtime pickers ("Claude Max · 5 小时 已用 28% · 本周 已用 60%").
 * Window labels are the ones `@botiverse/oar` 0.69 writes (runtimes/<provider>/account-usage.js)
 * and the generic spellings slock's fixtures use; window ids are opaque on the wire.
 */
class RuntimeQuotaLineTest {
    private val zh =
        RuntimeQuotaLineCopy(
            fiveHour = "5 小时",
            week = "本周",
            used = { window, percent -> "$window 已用 $percent" },
            usedUp = { window, reset -> "$window 已用完，${reset}恢复" },
            usedUpNoReset = { window -> "$window 已用完" },
            attention = { plan -> "$plan · 需要处理" }
        )

    private fun window(label: String, ratio: Double?, status: RuntimeAccountUsageWindowStatus = RuntimeAccountUsageWindowStatus.Ok, resetsAt: String? = null) =
        RuntimeAccountUsageWindow(id = "w_${label.hashCode()}", label = label, status = status, usedRatio = ratio, resetsAt = resetsAt)

    private fun read(
        vararg windows: RuntimeAccountUsageWindow,
        plan: String? = "max",
        health: RuntimeAccountUsageHealth = RuntimeAccountUsageHealth.Ok
    ): RuntimeAccountUsageRead =
        RuntimeAccountUsageRead.Available(
            stale = false,
            snapshot =
                RuntimeAccountUsageSnapshot(
                    provider = "claude",
                    collectedAt = null,
                    accounts = listOf(RuntimeAccountUsageAccount("acct", plan, null, health, windows.toList()))
                )
        )

    private fun line(provider: RuntimeAccountUsageProvider, read: RuntimeAccountUsageRead?): String? =
        summarizeRuntimeQuota(provider, read)?.let { formatRuntimeQuotaLine(it, zh) { "3 小时后" } }

    @Test
    fun windowsAreRecognisedByLabelPerProvider() {
        val five = RuntimeQuotaWindowClass.Known(RuntimeQuotaWindowKind.FiveHour)
        val week = RuntimeQuotaWindowClass.Known(RuntimeQuotaWindowKind.Week)
        val cases =
            listOf(
                Triple(RuntimeAccountUsageProvider.Claude, "Current session", five),
                Triple(RuntimeAccountUsageProvider.Claude, "Current week (all models)", week),
                Triple(RuntimeAccountUsageProvider.Claude, "Current week (Opus)", RuntimeQuotaWindowClass.PerModel),
                Triple(RuntimeAccountUsageProvider.Claude, "Current week (OAuth apps)", RuntimeQuotaWindowClass.PerModel),
                Triple(RuntimeAccountUsageProvider.Claude, "Extra usage", RuntimeQuotaWindowClass.Other),
                Triple(RuntimeAccountUsageProvider.Codex, "Codex · 5 hours", five),
                Triple(RuntimeAccountUsageProvider.Codex, "Codex · 1 week", week),
                Triple(RuntimeAccountUsageProvider.Codex, "5 hours", five),
                Triple(RuntimeAccountUsageProvider.Codex, "GPT-5.3-Codex-Spark · 5 hours", RuntimeQuotaWindowClass.PerModel),
                Triple(RuntimeAccountUsageProvider.Kimi, "5h limit", five),
                Triple(RuntimeAccountUsageProvider.Kimi, "Weekly limit", week),
                Triple(RuntimeAccountUsageProvider.Kimi, "Extra Usage monthly limit", RuntimeQuotaWindowClass.Other),
                Triple(RuntimeAccountUsageProvider.Grok, "Weekly included usage", week),
                Triple(RuntimeAccountUsageProvider.Grok, "Monthly included usage", RuntimeQuotaWindowClass.Other),
                Triple(RuntimeAccountUsageProvider.Claude, "5-hour", five),
                Triple(RuntimeAccountUsageProvider.Kimi, "7 days", week),
                Triple(RuntimeAccountUsageProvider.Grok, "Weekly", week)
            )
        cases.forEach { (provider, label, expected) ->
            assertEquals(expected, runtimeQuotaWindowClass(provider, label), "$provider \"$label\"")
        }
    }

    @Test
    fun lineShowsFiveHourThenWeekAndLeavesPerModelWindowsToTheCard() {
        val usage =
            read(
                window("Current week (Opus)", 0.9),
                window("Current week (all models)", 0.6),
                window("Current session", 0.28)
            )
        assertEquals("Claude Max · 5 小时 已用 28% · 本周 已用 60%", line(RuntimeAccountUsageProvider.Claude, usage))
    }

    @Test
    fun usedUpWindowSaysWhenItComesBack() {
        val withReset = read(window("Current session", 1.0, RuntimeAccountUsageWindowStatus.LimitReached, "2026-10-23T05:00:00Z"), window("Current week (all models)", 0.6))
        assertEquals("Claude Max · 5 小时 已用完，3 小时后恢复 · 本周 已用 60%", line(RuntimeAccountUsageProvider.Claude, withReset))
        val noReset = read(window("Current session", 1.0, RuntimeAccountUsageWindowStatus.LimitReached))
        assertEquals("Claude Max · 5 小时 已用完", line(RuntimeAccountUsageProvider.Claude, noReset))
        // Epoch / pre-2000 placeholder reset is treated as absent (slock #16700).
        val epochReset = read(window("Current session", 1.0, RuntimeAccountUsageWindowStatus.LimitReached, "1970-01-01T00:00:00.000Z"))
        assertEquals("Claude Max · 5 小时 已用完", line(RuntimeAccountUsageProvider.Claude, epochReset))
        // 0.4% left is not used up: it reads 100% used (rounded), not "used up", as the web says.
        assertEquals("Claude Max · 5 小时 已用 100%", line(RuntimeAccountUsageProvider.Claude, read(window("Current session", 0.996))))
    }

    @Test
    fun missingWindowsAreLeftOut() {
        assertEquals("Codex Pro · 本周 已用 10%", line(RuntimeAccountUsageProvider.Codex, read(window("Codex · 1 week", 0.1), plan = "pro")))
        // Unparseable windows count as missing, never as 0%.
        assertEquals(
            "Kimi · 本周 已用 25%",
            line(RuntimeAccountUsageProvider.Kimi, read(window("5h limit", null, RuntimeAccountUsageWindowStatus.Unavailable), window("Weekly limit", 0.25), plan = null))
        )
    }

    @Test
    fun withNothingRecognisedTheTightestWindowShowsUnderItsRawLabel() {
        val usage = read(window("Monthly included usage", 0.3), window("Pay-as-you-go", 0.5), plan = null)
        assertEquals("Grok · Pay-as-you-go 已用 50%", line(RuntimeAccountUsageProvider.Grok, usage))
        // Per-model windows never stand in for the account's.
        assertNull(line(RuntimeAccountUsageProvider.Claude, read(window("Current week (Opus)", 0.3))))
    }

    @Test
    fun nothingTrustworthyMeansNoLineAndAnUnhealthyAccountNeedsAttention() {
        assertNull(line(RuntimeAccountUsageProvider.Claude, null))
        assertNull(line(RuntimeAccountUsageProvider.Claude, RuntimeAccountUsageRead.Missing))
        assertEquals(
            "Claude Max · 需要处理",
            line(RuntimeAccountUsageProvider.Claude, read(plan = "max", health = RuntimeAccountUsageHealth.ReauthRequired))
        )
    }

    @Test
    fun planNameStartsWithTheBrand() {
        assertEquals("Claude Max", runtimeQuotaPlanName(RuntimeAccountUsageProvider.Claude, "max"))
        assertEquals("Claude Max", runtimeQuotaPlanName(RuntimeAccountUsageProvider.Claude, "Claude Max"))
        assertEquals("Codex ChatGPT Plus", runtimeQuotaPlanName(RuntimeAccountUsageProvider.Codex, "ChatGPT Plus"))
        assertEquals("Grok", runtimeQuotaPlanName(RuntimeAccountUsageProvider.Grok, " "))
    }

    @Test
    fun usageVisibilityFollowsTheWebRule() {
        data class Case(val attached: Boolean, val creator: String?, val me: String?, val editMachines: Boolean, val visible: Boolean)
        listOf(
            Case(attached = true, creator = null, me = null, editMachines = false, visible = true),
            Case(attached = false, creator = "u1", me = "u1", editMachines = false, visible = true),
            Case(attached = false, creator = "u2", me = "u1", editMachines = false, visible = false),
            Case(attached = false, creator = null, me = null, editMachines = false, visible = false),
            Case(attached = false, creator = "u2", me = "u1", editMachines = true, visible = true)
        ).forEach { case ->
            assertEquals(case.visible, canViewMachineRuntimeAccountUsage(case.attached, case.creator, case.me, case.editMachines), case.toString())
        }
    }

    @Test
    fun viewerHoldsEditMachinesOnlyAsOwnerOrAdminOfTheCurrentServer() {
        fun session(role: String?) =
            StoredAuthSession(
                user = StoredAuthUser(id = "u1", email = "u1@example.com"),
                accessToken = "a",
                refreshToken = "r",
                selectedServerId = "s1",
                servers = listOf(StoredAuthServer(id = "s1", name = "One", role = role))
            )
        assertEquals(RuntimeAccountUsageViewer("u1", canEditMachines = true), runtimeAccountUsageViewerFor(session("admin")))
        assertEquals(RuntimeAccountUsageViewer("u1", canEditMachines = true), runtimeAccountUsageViewerFor(session("owner")))
        assertEquals(RuntimeAccountUsageViewer("u1", canEditMachines = false), runtimeAccountUsageViewerFor(session("member")))
        assertNull(runtimeAccountUsageViewerFor(null))
    }

    private fun windowsLine(provider: RuntimeAccountUsageProvider, vararg windows: RuntimeAccountUsageWindow, plan: String? = "max", health: RuntimeAccountUsageHealth = RuntimeAccountUsageHealth.Ok): String? =
        summarizeRuntimeQuotaWindows(provider, RuntimeAccountUsageAccount("acct", plan, null, health, windows.toList()))
            ?.let { formatRuntimeQuotaLine(it, zh) { "3 小时后" } }

    @Test
    fun serverPickedWindowsShowEveryWindowInTheGivenOrder() {
        // slock #18719 / #wg-agent-migration:#46: Antigravity names windows by model group; none is dropped.
        assertEquals(
            "Antigravity Pro · Gemini Models · Weekly 已用 40% · Gemini Models · 5h 已用 12%",
            windowsLine(
                RuntimeAccountUsageProvider.Antigravity,
                window("Gemini Models · Weekly", 0.4),
                window("Gemini Models · 5h", 0.12),
                plan = "pro",
            ),
        )
        // Recognised names translate; per-model and unknown windows keep their own label; order kept.
        assertEquals(
            "Claude Max · 本周 已用 60% · Current week (Opus) 已用 90% · 5 小时 已用 28%",
            windowsLine(
                RuntimeAccountUsageProvider.Claude,
                window("Current week (all models)", 0.6),
                window("Current week (Opus)", 0.9),
                window("Current session", 0.28),
            ),
        )
        assertEquals(
            "Codex Pro · 5 小时 已用 10% · 本周 已用 50% · GPT-5.3-Codex-Spark · 5 hours 已用 70%",
            windowsLine(
                RuntimeAccountUsageProvider.Codex,
                window("Codex · 5 hours", 0.1),
                window("Codex · 1 week", 0.5),
                window("GPT-5.3-Codex-Spark · 5 hours", 0.7),
                plan = "pro",
            ),
        )
    }

    @Test
    fun serverPickedWindowsKeepTheLineStates() {
        assertEquals(
            "Antigravity · Claude and GPT models · 5h 已用完，3 小时后恢复 · Claude and GPT models · Weekly 已用 30%",
            windowsLine(
                RuntimeAccountUsageProvider.Antigravity,
                window("Claude and GPT models · 5h", 1.0, RuntimeAccountUsageWindowStatus.LimitReached, "2026-10-23T05:00:00Z"),
                window("Claude and GPT models · Weekly", 0.3),
                plan = null,
                health = RuntimeAccountUsageHealth.RateLimited,
            ),
        )
        val parts =
            runtimeQuotaLineParts(
                assertNotNull(
                    summarizeRuntimeQuotaWindows(
                        RuntimeAccountUsageProvider.Antigravity,
                        RuntimeAccountUsageAccount("acct", null, null, RuntimeAccountUsageHealth.RateLimited, listOf(window("Gemini Models · 5h", 1.0, RuntimeAccountUsageWindowStatus.LimitReached))),
                    )
                ),
                zh,
            ) { null }
        assertEquals(listOf(false, true), parts.map { it.usedUp })
        // An unreadable window is left out, not shown as 0%.
        assertEquals(
            "Claude Max · 5 小时 已用 28%",
            windowsLine(RuntimeAccountUsageProvider.Claude, window("Current week (all models)", null, RuntimeAccountUsageWindowStatus.Unavailable), window("Current session", 0.28)),
        )
        // Needs attention; a healthy account with nothing readable has no line.
        assertEquals("Claude Max · 需要处理", windowsLine(RuntimeAccountUsageProvider.Claude, window("Current session", 0.28), health = RuntimeAccountUsageHealth.ReauthRequired))
        assertNull(windowsLine(RuntimeAccountUsageProvider.Claude))
        assertEquals("Claude Max · 需要处理", windowsLine(RuntimeAccountUsageProvider.Claude, health = RuntimeAccountUsageHealth.RateLimited))
    }
}
