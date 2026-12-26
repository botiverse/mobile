package build.raft.app

import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.RuntimeAccountUsageKey
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageProvider
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeAuthAvailability
import build.raft.app.data.RuntimeAuthRuntime
import build.raft.app.data.RuntimeAuthStatus
import build.raft.app.data.RuntimeAuthView
import build.raft.app.data.RuntimeLimitResetRefusal
import build.raft.app.data.RuntimeLimitResetResult
import build.raft.app.data.RuntimeLimitResetTest
import build.raft.app.data.SharedRuntimeAccountUsageStore
import build.raft.app.data.toRuntimeAccountUsageRead
import build.raft.app.thread.key
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * slock #13504 web `useRuntimeUsageCard` / `RuntimeLimitResetDialog` / `limitResetOutcome.ts`:
 * who is offered "Use a reset", what each outcome says, and that a retry after an unknown outcome
 * sends the same idempotency key while a settled one starts a new attempt.
 */
class ComputerRuntimeLimitResetTest {
    private val actor =
        RuntimeAuthView(canAct = true, availability = RuntimeAuthAvailability.Ok, status = mapOf(RuntimeAuthRuntime.Codex to RuntimeAuthStatus.LoggedIn()))

    @Test
    fun offeredOnlyToSomeoneWhoMayActWhileTheAccountHoldsAReset() {
        val withReset = usage("2")
        assertEquals(ComputerRuntimeLimitResetOffer(primary = false), computerRuntimeLimitResetOffer(withReset, actor, RuntimeAccountUsageProvider.Codex))
        assertNull(computerRuntimeLimitResetOffer(usage("0"), actor, RuntimeAccountUsageProvider.Codex), "no reset left")
        assertNull(computerRuntimeLimitResetOffer(withReset, null, RuntimeAccountUsageProvider.Codex), "no view (refused or not read yet)")
        assertNull(computerRuntimeLimitResetOffer(withReset, actor.copy(canAct = false), RuntimeAccountUsageProvider.Codex), "an editMachines viewer who is not owner/admin/attacher")
        assertNull(
            computerRuntimeLimitResetOffer(withReset, actor.copy(availability = RuntimeAuthAvailability.ComputerOffline), RuntimeAccountUsageProvider.Codex),
        )
        assertNull(
            computerRuntimeLimitResetOffer(withReset, actor.copy(availability = RuntimeAuthAvailability.ComputerNotAttached), RuntimeAccountUsageProvider.Codex),
        )
        assertNull(
            computerRuntimeLimitResetOffer(withReset, actor.copy(status = mapOf(RuntimeAuthRuntime.Codex to RuntimeAuthStatus.LoggedOut())), RuntimeAccountUsageProvider.Codex),
            "signed out",
        )
        // The reset is the main action while the account is rate-limited.
        assertEquals(true, computerRuntimeLimitResetOffer(usage("1", health = "rate_limited"), actor, RuntimeAccountUsageProvider.Codex)?.primary)
        assertEquals(true, computerRuntimeLimitResetOffer(usage("1", windowStatus = "limit_reached"), actor, RuntimeAccountUsageProvider.Codex)?.primary)
    }

    @Test
    fun claudeResetsLinkOfferedFollowsEightyPercentDefaultAccountAndExcludesOAuthApps() {
        val claudeActor =
            RuntimeAuthView(canAct = true, availability = RuntimeAuthAvailability.Ok, status = mapOf(RuntimeAuthRuntime.Claude to RuntimeAuthStatus.LoggedIn()))
        val offlineClaudeActor = claudeActor.copy(availability = RuntimeAuthAvailability.ComputerOffline)

        fun claudeLoad(
            health: String = "ok",
            windowsJson: String,
            provider: String = "claude",
            agentIdsJson: String = "",
        ): RuntimeAccountUsageLoad {
            val body =
                """{"state":"fresh","snapshot":{"protocolVersion":2,"provider":"$provider","collectedAt":"2026-11-07T10:00:00.000Z","staleAfter":"2026-11-07T10:30:00.000Z","collectorVersion":"test","accounts":[{"accountKey":"${"c".repeat(64)}","maskedLabel":"cla****e@example.com","planLabel":"Max","health":"$health",$agentIdsJson"windows":[$windowsJson]}]}}"""
            return RuntimeAccountUsageLoad.Loaded(assertNotNull(Json.parseToJsonElement(body).toRuntimeAccountUsageRead()))
        }

        val below80 = claudeLoad(windowsJson = """{"id":"five_hour","label":"5-hour limit","status":"ok","usedRatio":0.79,"resetsAt":"2026-11-07T12:00:00.000Z"}""")
        val at80 = claudeLoad(windowsJson = """{"id":"five_hour","label":"5-hour limit","status":"ok","usedRatio":0.8,"resetsAt":"2026-11-07T12:00:00.000Z"}""")
        val limitReached = claudeLoad(windowsJson = """{"id":"five_hour","label":"5-hour limit","status":"limit_reached","usedRatio":1,"resetsAt":"2026-11-07T12:00:00.000Z"}""")
        val rateLimited = claudeLoad(health = "rate_limited", windowsJson = """{"id":"five_hour","label":"5-hour limit","status":"ok","usedRatio":0.2,"resetsAt":"2026-11-07T12:00:00.000Z"}""")
        val oauthAppsOnly =
            claudeLoad(
                health = "rate_limited",
                windowsJson =
                    """{"id":"five_hour","label":"5-hour limit","status":"ok","usedRatio":0.5,"resetsAt":"2026-11-07T12:00:00.000Z"},{"id":"seven_day_oauth_apps","label":"Current week (OAuth apps)","status":"limit_reached","usedRatio":1,"resetsAt":"2026-11-12T12:00:00.000Z"}""",
            )
        val modelScoped85 =
            claudeLoad(
                windowsJson =
                    """{"id":"five_hour","label":"5-hour limit","status":"ok","usedRatio":0.3,"resetsAt":"2026-11-07T12:00:00.000Z"},{"id":"seven_day_sonnet","label":"Sonnet only","status":"ok","usedRatio":0.85,"resetsAt":"2026-11-12T12:00:00.000Z","scope":{"kind":"model","name":"Sonnet"}}""",
            )
        val nonDefaultAccount =
            claudeLoad(
                windowsJson = """{"id":"five_hour","label":"5-hour limit","status":"ok","usedRatio":0.95,"resetsAt":"2026-11-07T12:00:00.000Z"}""",
                agentIdsJson = """"agentIds":["agent-1"],""",
            )
        val codex95 =
            claudeLoad(
                provider = "codex",
                windowsJson = """{"id":"five_hour","label":"5-hour limit","status":"ok","usedRatio":0.95,"resetsAt":"2026-11-07T12:00:00.000Z"}""",
            )

        assertFalse(computerRuntimeClaudeResetsLinkOffered(below80, claudeActor))
        assertTrue(computerRuntimeClaudeResetsLinkOffered(at80, claudeActor))
        assertTrue(computerRuntimeClaudeResetsLinkOffered(at80, offlineClaudeActor), "offline Computer still lets an actor open claude.ai")
        assertTrue(computerRuntimeClaudeResetsLinkOffered(limitReached, claudeActor))
        assertTrue(computerRuntimeClaudeResetsLinkOffered(rateLimited, claudeActor))
        assertFalse(computerRuntimeClaudeResetsLinkOffered(oauthAppsOnly, claudeActor), "OAuth apps window alone does not trigger link")
        assertTrue(computerRuntimeClaudeResetsLinkOffered(modelScoped85, claudeActor), "model-scoped window >= 80% triggers link")
        assertFalse(computerRuntimeClaudeResetsLinkOffered(nonDefaultAccount, claudeActor), "agent folder account does not trigger link")
        assertFalse(computerRuntimeClaudeResetsLinkOffered(codex95, claudeActor), "non-Claude provider does not trigger link")
        assertFalse(computerRuntimeClaudeResetsLinkOffered(at80, claudeActor.copy(canAct = false)), "viewer who cannot act sees no link")
        assertFalse(computerRuntimeClaudeResetsLinkOffered(at80, null), "missing authView shows no link")
        assertFalse(
            computerRuntimeClaudeResetsLinkOffered(
                load = at80,
                authView = claudeActor,
                claudeLimitResetOffer = ComputerRuntimeClaudeLimitResetOffer(canUse = true, primary = false),
            ),
            "legacy in-card Claude reset offer suppresses duplicate external link",
        )
    }

    @Test
    fun outcomesMapToTheWebsCopy() {
        assertEquals(ComputerRuntimeLimitResetNote.Done, RuntimeLimitResetResult.Reset.limitResetNote())
        assertEquals(ComputerRuntimeLimitResetNote.NothingToReset, RuntimeLimitResetResult.NothingToReset.limitResetNote())
        assertEquals(ComputerRuntimeLimitResetNote.NoReset, RuntimeLimitResetResult.NoReset.limitResetNote())
        assertEquals(ComputerRuntimeLimitResetNote.AlreadyRedeemed, RuntimeLimitResetResult.AlreadyRedeemed.limitResetNote())
        assertNull(RuntimeLimitResetResult.Unknown.limitResetNote())
        assertNull(RuntimeLimitResetResult.Reset.limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.Reauth, RuntimeLimitResetResult.ReauthRequired("scope_missing").limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.NotInstalled, RuntimeLimitResetResult.Unsupported("not_installed").limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.Unsupported, RuntimeLimitResetResult.Unsupported("endpoint_unavailable").limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.Unknown, RuntimeLimitResetResult.Unknown.limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.Forbidden, RuntimeLimitResetRefusal(403, "forbidden").limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.ComputerOffline, RuntimeLimitResetRefusal(409, "computer_offline").limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.UpgradeRequired, RuntimeLimitResetRefusal(409, "computer_upgrade_required").limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.NotAttached, RuntimeLimitResetRefusal(409, "computer_not_attached").limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.Unknown, RuntimeLimitResetRefusal(504, "computer_timeout").limitResetError())
        assertEquals(ComputerRuntimeLimitResetError.Unknown, RuntimeLimitResetRefusal(null, null).limitResetError())
    }

    @Test
    fun aResetShowsTheFreshUsageAndSaysSoAndTheNextAttemptHasANewKey() = runPortableCoroutineTest {
        val redeems = mutableListOf<HomeNetworkResponse>()
        val api =
            RuntimeLimitResetTest.FakeLimitResetApi(
                usage = { ok(RuntimeLimitResetTest.usageBody("2")) },
                auth = { ok(AUTH_VIEW) },
                redeem = { redeems.removeAt(0) },
                refresh = { HomeNetworkResponse(202, """{"accepted":false,"state":"computer_offline"}""") },
            )
        redeems += ok("""{"result":{"kind":"reset"},"snapshot":${RuntimeLimitResetTest.snapshot(1)}}""")
        withController(api) { controller ->
            controller.onOpen()
            settle()
            assertNotNull(controller.limitResetOffer)
            controller.openLimitReset()
            settle()
            val dialog = assertNotNull(controller.limitResetDialog)
            assertEquals("tea****r@example.com", dialog.account)
            assertEquals(2, dialog.resetsAvailable)
            controller.confirmLimitReset()
            settle()
            assertNull(controller.limitResetDialog, "a reset closes the dialog")
            assertEquals(ComputerRuntimeLimitResetNote.Done, controller.limitResetNote)
            val shown = assertIs<RuntimeAccountUsageRead.Available>(assertIs<RuntimeAccountUsageLoad.Loaded>(controller.load).read)
            assertEquals(1, shown.snapshot.accounts.single().limitResetsAvailable)
            assertEquals(1, api.calls.count { it.contains("/limit-reset") })
            // A settled attempt: the next click is a new one with a new key.
            controller.openLimitReset()
            settle()
            assertNotEquals(dialog.idempotencyKey, assertNotNull(controller.limitResetDialog).idempotencyKey)
            controller.dismissLimitReset()
            // A refresh replaces what the reset said.
            controller.refreshNow()
            assertNull(controller.limitResetNote)
        }
    }

    @Test
    fun anUnknownOutcomeStaysOpenAndTheRetrySendsTheSameKey() = runPortableCoroutineTest {
        val redeems =
            mutableListOf(
                ok("""{"result":{"kind":"unknown"},"snapshot":null}"""),
                HomeNetworkResponse(504, """{"error":"The Computer did not answer in time.","code":"computer_timeout"}"""),
                ok("""{"result":{"kind":"already_redeemed"},"snapshot":${RuntimeLimitResetTest.snapshot(1)}}"""),
            )
        val bodies = mutableListOf<String>()
        val api =
            RuntimeLimitResetTest.FakeLimitResetApi(
                usage = { ok(RuntimeLimitResetTest.usageBody("2", health = "rate_limited")) },
                auth = { ok(AUTH_VIEW) },
                redeem = { redeems.removeAt(0) },
                refresh = { HomeNetworkResponse(202, """{"accepted":false,"state":"computer_offline"}""") },
            )
        withController(api) { controller ->
            controller.onOpen()
            settle()
            assertEquals(true, controller.limitResetOffer?.primary)
            controller.openLimitReset()
            settle()
            controller.confirmLimitReset()
            settle()
            assertEquals(ComputerRuntimeLimitResetError.Unknown, assertNotNull(controller.limitResetDialog).error)
            assertNull(controller.limitResetNote)
            // No usage came with it: the card refreshes instead of assuming the limits recovered.
            assertEquals(1, api.calls.count { it.endsWith("/refresh {\"reason\":\"manual\"}") })
            controller.confirmLimitReset()
            settle()
            assertEquals(ComputerRuntimeLimitResetError.Unknown, assertNotNull(controller.limitResetDialog).error, "a timeout")
            controller.confirmLimitReset()
            settle()
            assertNull(controller.limitResetDialog)
            assertEquals(ComputerRuntimeLimitResetNote.AlreadyRedeemed, controller.limitResetNote)
            api.calls.filter { it.contains("/limit-reset") }.forEach { bodies += it.substringAfter("/limit-reset ") }
            assertEquals(3, bodies.size)
            assertEquals(1, bodies.toSet().size, "every retry of one attempt sends the same key: $bodies")
        }
    }

    private suspend fun CoroutineScope.withController(
        api: RuntimeLimitResetTest.FakeLimitResetApi,
        block: suspend (ComputerRuntimeUsageController) -> Unit,
    ) {
        val scope = CoroutineScope(coroutineContext + Job())
        val owner = RuntimeLimitResetTest.OWNER
        val store = SharedRuntimeAccountUsageStore(RaftComputersApiClient(api), currentIdentity = { owner }, clock = { 0L })
        val controller =
            ComputerRuntimeUsageController(
                key = RuntimeAccountUsageKey(owner, "s1", "m1", RuntimeAccountUsageProvider.Codex),
                store = store,
                scope = scope,
            )
        try {
            block(controller)
        } finally {
            controller.cancel()
            scope.cancel()
        }
    }

    private suspend fun settle() = repeat(50) { yield() }

    private fun usage(resets: String, health: String = "ok", windowStatus: String = "ok"): RuntimeAccountUsageLoad =
        RuntimeAccountUsageLoad.Loaded(
            assertNotNull(Json.parseToJsonElement(RuntimeLimitResetTest.usageBody(resets, health, windowStatus)).toRuntimeAccountUsageRead())
        )

    private fun ok(body: String) = HomeNetworkResponse(code = 200, bodyText = body)

    private companion object {
        const val AUTH_VIEW =
            """{"status":{"collectedAt":"2026-11-07T10:00:00.000Z","runtimes":{"codex":{"kind":"logged_in"}}},"availability":"ok","runtimes":["codex"],"canAct":true}"""
    }
}
