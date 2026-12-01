package build.raft.app.data

import build.raft.app.model.ServerId
import build.raft.app.runPortableCoroutineTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RuntimeAccountUsageTest {
    @Test
    fun providerMapMirrorsWebUsageProviderForRuntime() {
        assertEquals(RuntimeAccountUsageProvider.Claude, RuntimeAccountUsageProvider.forRuntime("claude"))
        assertEquals(RuntimeAccountUsageProvider.Codex, RuntimeAccountUsageProvider.forRuntime("codex"))
        assertEquals(RuntimeAccountUsageProvider.Grok, RuntimeAccountUsageProvider.forRuntime("grok"))
        assertEquals(RuntimeAccountUsageProvider.Kimi, RuntimeAccountUsageProvider.forRuntime("kimi"))
        assertEquals(RuntimeAccountUsageProvider.Kimi, RuntimeAccountUsageProvider.forRuntime("kimi-sdk"))
        assertNull(RuntimeAccountUsageProvider.forRuntime("builtin"))
        assertNull(RuntimeAccountUsageProvider.forRuntime("gemini"))
        assertNull(RuntimeAccountUsageProvider.forRuntime(null))
        assertEquals(RuntimeAccountUsageProvider.Antigravity, RuntimeAccountUsageProvider.forRuntime("antigravity"))
        assertTrue(runtimeAccountUsageRequiresManualRefresh(RuntimeAccountUsageProvider.Antigravity))
        assertFalse(runtimeAccountUsageRequiresManualRefresh(RuntimeAccountUsageProvider.Claude))
        assertFalse(runtimeAccountUsageRequiresManualRefresh(RuntimeAccountUsageProvider.Codex))
        assertFalse(runtimeAccountUsageRequiresManualRefresh(RuntimeAccountUsageProvider.Kimi))
        assertFalse(runtimeAccountUsageRequiresManualRefresh(RuntimeAccountUsageProvider.Grok))
    }

    @Test
    fun freshSnapshotParsesAccountsAndWindowsIgnoringUnknownFields() = runPortableCoroutineTest<Unit> {
        val api = FakeUsageApi { ok(FRESH_BODY) }
        val read = assertIs<DataResult.Content<RuntimeAccountUsageRead>>(
            RaftComputersApiClient(api).runtimeAccountUsage(ServerId("s1"), "m1", RuntimeAccountUsageProvider.Claude)
        ).data
        assertEquals(listOf("GET servers/s1/machines/m1/runtime-account-usage/claude"), api.calls)
        val available = assertIs<RuntimeAccountUsageRead.Available>(read)
        assertEquals(false, available.stale)
        val account = available.snapshot.accounts.single()
        assertEquals("Max", account.planLabel)
        assertEquals("a***@example.com", account.identityLabel)
        assertEquals(RuntimeAccountUsageHealth.Ok, account.health)
        val window = account.windows.single()
        assertEquals("5h", window.label)
        assertEquals(RuntimeAccountUsageWindowStatus.Ok, window.status)
        assertEquals(0.42, window.usedRatio)
        assertEquals("2026-10-09T09:00:00.000Z", window.resetsAt)
    }

    @Test
    fun missingAndStaleStatesAreExplicit() {
        assertSame(
            RuntimeAccountUsageRead.Missing,
            parse("""{"state":"missing","snapshot":null}""")
        )
        val stale = assertIs<RuntimeAccountUsageRead.Available>(parse(FRESH_BODY.replace("\"fresh\"", "\"stale\"")))
        assertEquals(true, stale.stale)
    }

    @Test
    fun unknownEnumsAndInvalidWindowsDegradeToUnavailableNeverZero() {
        val read = assertIs<RuntimeAccountUsageRead.Available>(
            parse(
                """{"state":"fresh","snapshot":{"protocolVersion":2,"provider":"codex","accounts":[
                  {"accountKey":"a","health":"brand_new_health","windows":[
                    {"id":"w1","label":"Unknown status","status":"brand_new","usedRatio":0.5},
                    {"id":"w2","label":"No ratio","status":"ok"},
                    {"id":"w3","label":"Too big","status":"ok","usedRatio":1.7},
                    {"id":"w4","label":"Negative","status":"limit_reached","usedRatio":-0.1},
                    {"id":"w5","label":"String ratio","status":"ok","usedRatio":"0.3"},
                    {"id":"w6","label":"Parse unavailable","status":"parse_unavailable","usedRatio":0.9,"resetsAt":"2026-10-09T09:00:00.000Z"},
                    {"id":"w7","label":"Limit","status":"limit_reached","usedRatio":1.0},
                    {"label":"No id","status":"ok","usedRatio":0.1}
                  ]},
                  {"accountKey":"b","health":"unsupported","windows":[{"id":"x","label":"x","status":"ok","usedRatio":0.2}]}
                ]}}"""
            )
        )
        val first = read.snapshot.accounts[0]
        assertEquals(RuntimeAccountUsageHealth.Unknown, first.health)
        val byId = first.windows.associateBy { it.id }
        assertEquals(listOf("w1", "w2", "w3", "w4", "w5", "w6", "w7"), first.windows.map { it.id })
        listOf("w1", "w2", "w3", "w4", "w5", "w6").forEach { id ->
            val window = byId.getValue(id)
            assertEquals(RuntimeAccountUsageWindowStatus.Unavailable, window.status, id)
            assertNull(window.usedRatio, id)
            assertNull(window.resetsAt, id)
        }
        assertEquals(RuntimeAccountUsageWindowStatus.LimitReached, byId.getValue("w7").status)
        assertEquals(1.0, byId.getValue("w7").usedRatio)
        // Unsupported accounts never draw windows.
        assertEquals(RuntimeAccountUsageHealth.Unsupported, read.snapshot.accounts[1].health)
        assertTrue(read.snapshot.accounts[1].windows.isEmpty())
    }

    @Test
    fun storeMaps403ToForbiddenAndServerErrorsToRetryableFailure() = runPortableCoroutineTest<Unit> {
        val forbidden = store(FakeUsageApi { status(403) })
        assertSame(RuntimeAccountUsageLoad.Forbidden, forbidden.read(key()))
        val failing = store(FakeUsageApi { status(500) })
        val failed = assertIs<RuntimeAccountUsageLoad.Failed>(failing.read(key()))
        assertEquals("server_unavailable", failed.code)
        assertEquals(true, failed.retryable)
        val unauthenticated = store(FakeUsageApi { status(401) })
        assertEquals("auth_required", assertIs<RuntimeAccountUsageLoad.Failed>(unauthenticated.read(key())).code)
    }

    @Test
    fun cacheIsIsolatedByIdentityServerMachineAndProvider() = runPortableCoroutineTest<Unit> {
        val api = FakeUsageApi { request ->
            if (request.contains("/m-denied/")) status(403) else ok(FRESH_BODY)
        }
        val store = store(api)
        val base = key()
        store.read(base)
        val variants =
            listOf(
                base.copy(owner = base.owner.copy(accountId = "user-2")),
                base.copy(owner = base.owner.copy(sessionGeneration = "gen-2")),
                base.copy(owner = base.owner.copy(environmentId = "https://staging.example")),
                base.copy(serverId = "s2"),
                base.copy(machineId = "m2"),
                base.copy(provider = RuntimeAccountUsageProvider.Codex)
            )
        variants.forEach { variant ->
            assertNull(store.peek(variant), variant.toString())
            signedIn = variant.owner
            store.read(variant)
        }
        signedIn = base.owner
        // Every subject was fetched on its own; none reused the first subject's cache entry.
        assertEquals(1 + variants.size, api.calls.size)
        // A forbidden Computer does not poison (or get served) another Computer's entry.
        assertSame(RuntimeAccountUsageLoad.Forbidden, store.read(base.copy(machineId = "m-denied")))
        assertIs<RuntimeAccountUsageLoad.Loaded>(store.peek(base))
    }

    @Test
    fun accountSwitchWhileReadingDropsTheResponseAndNeverCachesIt() = runPortableCoroutineTest<Unit> {
        // The page stays open; the GET is sent as user-1 but the session becomes user-2 before
        // the response arrives, so the response may be user-2's and must not be published.
        val api = FakeUsageApi(beforeRespond = { signedIn = key().owner.copy(accountId = "user-2", sessionGeneration = "gen-9") }) {
            ok(FRESH_BODY)
        }
        val store = store(api)
        assertSame(RuntimeAccountUsageLoad.Superseded, store.read(key()))
        assertEquals(1, api.calls.size)
        assertNull(store.peek(key()))
        // The old owner is refused up front from now on, without a request.
        assertSame(RuntimeAccountUsageLoad.Superseded, store.read(key(), force = true))
        assertEquals(1, api.calls.size)
        // The re-resolved owner reads for itself.
        val switched = key().copy(owner = signedIn!!)
        assertIs<RuntimeAccountUsageLoad.Loaded>(store.read(switched))
        assertEquals(2, api.calls.size)
    }

    /** The identity the fake session currently authenticates as. */
    // Shapes of slock packages/server/src/routes/servers.ts POST …/runtime-account-usage/:provider/refresh
    // (staging 2026-10-23): 202 {accepted:false,state:"cooldown"}, 202 {accepted,state:"requested"|"computer_offline"},
    // 200 {accepted:true,state:"fresh",snapshot}, 200 {accepted:true,state:"timeout"}.
    @Test
    fun refreshEnvelopesParseAndUnknownStatesAreRejected() {
        val fresh = parseRefresh(FRESH_REFRESH_BODY)
        assertEquals(RuntimeAccountUsageRefreshState.Fresh, fresh?.state)
        assertEquals(true, fresh?.accepted)
        assertEquals("acct-1", fresh?.snapshot?.accounts?.single()?.accountKey)
        assertEquals(RuntimeAccountUsageRefreshState.Cooldown, parseRefresh("""{"accepted":false,"state":"cooldown"}""")?.state)
        assertEquals(RuntimeAccountUsageRefreshState.Requested, parseRefresh("""{"accepted":true,"state":"requested"}""")?.state)
        assertEquals(false, parseRefresh("""{"accepted":false,"state":"computer_offline"}""")?.accepted)
        val timeout = parseRefresh("""{"accepted":true,"state":"timeout"}""")
        assertEquals(RuntimeAccountUsageRefreshState.Timeout, timeout?.state)
        assertNull(timeout?.snapshot)
        assertNull(parseRefresh("""{"accepted":true,"state":"queued"}"""))
        assertNull(parseRefresh("""{"accepted":"yes","state":"requested"}"""))
        assertNull(parseRefresh("""{"data":{"accepted":true,"state":"requested"}}"""))
    }

    @Test
    fun manualRefreshPostsTheReasonCachesAFreshSnapshotAndOpensTheWindow() = runPortableCoroutineTest<Unit> {
        var now = 5_000L
        val api = FakeUsageApi(refreshRespond = { ok(FRESH_REFRESH_BODY) }) { ok(FRESH_BODY) }
        val store = store(api, clock = { now })
        val done = assertIs<RuntimeAccountUsageRefreshLoad.Done>(store.refresh(key(), RuntimeAccountUsageRefreshReason.Manual))
        assertEquals(RuntimeAccountUsageRefreshState.Fresh, done.refresh.state)
        assertEquals(
            listOf("POST servers/s1/machines/m1/runtime-account-usage/claude/refresh {\"reason\":\"manual\"} Foreground"),
            api.calls
        )
        val cached = assertIs<RuntimeAccountUsageLoad.Loaded>(store.peek(key()))
        assertIs<RuntimeAccountUsageRead.Available>(cached.read)
        assertEquals(RUNTIME_ACCOUNT_USAGE_REFRESH_COOLDOWN_MILLIS, store.refreshCooldownRemainingMillis(key()))
        // Inside the window: cooldown without asking the server.
        now += RUNTIME_ACCOUNT_USAGE_REFRESH_COOLDOWN_MILLIS - 1
        val cooled = assertIs<RuntimeAccountUsageRefreshLoad.Done>(store.refresh(key(), RuntimeAccountUsageRefreshReason.Manual))
        assertEquals(RuntimeAccountUsageRefreshState.Cooldown, cooled.refresh.state)
        assertEquals(1, api.calls.size)
        now += 1
        assertEquals(0L, store.refreshCooldownRemainingMillis(key()))
        store.refresh(key(), RuntimeAccountUsageRefreshReason.StaleOrMissing)
        assertEquals(
            "POST servers/s1/machines/m1/runtime-account-usage/claude/refresh {\"reason\":\"stale_or_missing\"} Background",
            api.calls.last()
        )
    }

    @Test
    fun failedTimeoutOrOfflineRefreshGivesBackTheTwoMinuteWindow() = runPortableCoroutineTest<Unit> {
        // slock #16501 (#587 site 6), #17717: only an accepted Fresh / Requested / Cooldown answer
        // holds the client's 2-minute window; timeout, computer_offline, unsupported, HTTP error,
        // and network error give it back.
        var now = 10_000L
        val responses =
            ArrayDeque(
                listOf(
                    { ok("""{"accepted":true,"state":"timeout"}""") },
                    { ok("""{"accepted":false,"state":"computer_offline"}""") },
                    { ok("""{"accepted":false,"state":"unsupported"}""") },
                    { status(502) },
                    { throw RuntimeException("network dropped") },
                    { ok(FRESH_REFRESH_BODY) },
                )
            )
        val api = FakeUsageApi(refreshRespond = { responses.removeFirst().invoke() }) { ok(FRESH_BODY) }
        val store = store(api, clock = { now })

        val timedOut = assertIs<RuntimeAccountUsageRefreshLoad.Done>(store.refresh(key(), RuntimeAccountUsageRefreshReason.Manual))
        assertEquals(RuntimeAccountUsageRefreshState.Timeout, timedOut.refresh.state)
        assertEquals(0L, store.refreshCooldownRemainingMillis(key()))

        val offline = assertIs<RuntimeAccountUsageRefreshLoad.Done>(store.refresh(key(), RuntimeAccountUsageRefreshReason.Manual))
        assertEquals(RuntimeAccountUsageRefreshState.ComputerOffline, offline.refresh.state)
        assertEquals(0L, store.refreshCooldownRemainingMillis(key()))

        val unsupported = assertIs<RuntimeAccountUsageRefreshLoad.Done>(store.refresh(key(), RuntimeAccountUsageRefreshReason.Manual))
        assertEquals(RuntimeAccountUsageRefreshState.Unsupported, unsupported.refresh.state)
        assertEquals(0L, store.refreshCooldownRemainingMillis(key()))

        assertIs<RuntimeAccountUsageRefreshLoad.Failed>(store.refresh(key(), RuntimeAccountUsageRefreshReason.Manual))
        assertEquals(0L, store.refreshCooldownRemainingMillis(key()))

        assertIs<RuntimeAccountUsageRefreshLoad.Failed>(store.refresh(key(), RuntimeAccountUsageRefreshReason.Manual))
        assertEquals(0L, store.refreshCooldownRemainingMillis(key()))

        val fresh = assertIs<RuntimeAccountUsageRefreshLoad.Done>(store.refresh(key(), RuntimeAccountUsageRefreshReason.Manual))
        assertEquals(RuntimeAccountUsageRefreshState.Fresh, fresh.refresh.state)
        assertEquals(RUNTIME_ACCOUNT_USAGE_REFRESH_COOLDOWN_MILLIS, store.refreshCooldownRemainingMillis(key()))
        assertEquals(6, api.calls.size)
    }

    @Test
    fun peekSyncAndPeekAllSyncFenceOnOwnerGenerationClearAndDropServer() = runPortableCoroutineTest<Unit> {
        var now = 1_000L
        val gate = CompletableDeferred<Unit>()
        var blockNextRead = false
        val api =
            FakeUsageApi(
                beforeRespond = {
                    if (blockNextRead) {
                        blockNextRead = false
                        gate.await()
                    }
                },
            ) { request ->
                when {
                    request.contains("/m-denied/") -> status(403)
                    request.contains("/m-fail/") -> status(500)
                    else -> ok(FRESH_BODY)
                }
            }
        val store = store(api, clock = { now }, currentIdentitySync = { signedIn })
        val k1 = key()
        val kDenied = k1.copy(machineId = "m-denied")
        val kFailed = k1.copy(machineId = "m-fail")
        val kServer2 = k1.copy(serverId = "s2")

        assertIs<RuntimeAccountUsageLoad.Loaded>(store.read(k1))
        assertSame(RuntimeAccountUsageLoad.Forbidden, store.read(kDenied))
        assertIs<RuntimeAccountUsageLoad.Failed>(store.read(kFailed))
        assertIs<RuntimeAccountUsageLoad.Loaded>(store.read(kServer2))
        val callsAfterSeed = api.calls.size

        // Synchronous Frame-1 peek hits warm cache with zero network traffic.
        assertIs<RuntimeAccountUsageLoad.Loaded>(store.peekSync(k1))
        assertSame(RuntimeAccountUsageLoad.Forbidden, store.peekSync(kDenied))
        assertIs<RuntimeAccountUsageLoad.Failed>(store.peekSync(kFailed))
        val batch = store.peekAllSync(listOf(k1, kDenied, kFailed, kServer2))
        assertEquals(setOf(k1, kDenied, kFailed, kServer2), batch.keys)
        assertEquals(callsAfterSeed, api.calls.size)

        // Past the 60 s TTL: allowExpiredLoaded returns Loaded only (never stale Forbidden or Failed).
        now += RUNTIME_ACCOUNT_USAGE_CACHE_MILLIS + 1L
        assertNull(store.peekSync(k1, allowExpiredLoaded = false))
        assertIs<RuntimeAccountUsageLoad.Loaded>(store.peekSync(k1, allowExpiredLoaded = true))
        assertNull(store.peekSync(kDenied, allowExpiredLoaded = true))
        assertNull(store.peekSync(kFailed, allowExpiredLoaded = true))
        val expiredBatch = store.peekAllSync(listOf(k1, kDenied, kFailed, kServer2), allowExpiredLoaded = true)
        assertEquals(setOf(k1, kServer2), expiredBatch.keys)

        // Owner / session-generation / environment / sign-out fencing blocks synchronous peeks immediately.
        val original = signedIn!!
        signedIn = original.copy(sessionGeneration = "gen-2")
        assertNull(store.peekSync(k1, allowExpiredLoaded = true))
        assertTrue(store.peekAllSync(listOf(k1, kServer2), allowExpiredLoaded = true).isEmpty())
        signedIn = original.copy(accountId = "user-2")
        assertNull(store.peekSync(k1, allowExpiredLoaded = true))
        signedIn = original.copy(environmentId = "https://other.example")
        assertNull(store.peekSync(k1, allowExpiredLoaded = true))
        signedIn = null
        assertNull(store.peekSync(k1, allowExpiredLoaded = true))
        signedIn = original

        // Server eviction drops only that server's entries.
        store.dropServerSync("s1")
        assertNull(store.peekSync(k1, allowExpiredLoaded = true))
        assertIs<RuntimeAccountUsageLoad.Loaded>(store.peekSync(kServer2, allowExpiredLoaded = true))

        // clearSync clears cached entries AND fences in-flight reads from writing back stale cache.
        blockNextRead = true
        val inFlight = async(start = CoroutineStart.UNDISPATCHED) { store.read(k1, force = true) }
        yield()
        store.clearSync()
        assertNull(store.peekSync(kServer2, allowExpiredLoaded = true))
        gate.complete(Unit)
        inFlight.await()
        assertNull(store.peekSync(k1, allowExpiredLoaded = true))
    }

    @Test
    fun epochAndPre2000UsageResetTimesAreDroppedOnParseAndRejectedByFloorGuard() {
        assertEquals(946_684_800_000L, RUNTIME_USAGE_RESET_FLOOR_MS)
        assertFalse(isPlausibleUsageResetAt("1970-01-01T00:00:00.000Z"))
        assertFalse(isPlausibleUsageResetAt("1999-12-31T23:59:59.000Z"))
        assertFalse(isPlausibleUsageResetAt("2000-01-01T00:00:00.000Z"))
        assertTrue(isPlausibleUsageResetAt("2000-01-01T00:00:00.001Z"))
        assertTrue(isPlausibleUsageResetAt("2026-08-02T04:13:00.000Z"))
        assertFalse(isPlausibleUsageResetAt("not a date"))
        assertFalse(isPlausibleUsageResetAt(""))
        assertFalse(isPlausibleUsageResetAt(null))

        val read = assertIs<RuntimeAccountUsageRead.Available>(
            parse(
                """{"state":"fresh","snapshot":{"protocolVersion":2,"provider":"antigravity","accounts":[
                  {"accountKey":"acct-1","health":"ok","windows":[
                    {"id":"claude_weekly","label":"Claude Models · Weekly","status":"ok","usedRatio":0,"resetsAt":"1970-01-01T00:00:00.000Z"},
                    {"id":"floor_window","label":"Floor","status":"ok","usedRatio":0.1,"resetsAt":"2000-01-01T00:00:00.000Z"},
                    {"id":"bad_window","label":"Bad","status":"ok","usedRatio":0.2,"resetsAt":"not a date"},
                    {"id":"gemini_weekly","label":"Gemini Models · Weekly","status":"ok","usedRatio":0.02,"resetsAt":"2026-08-27T00:00:00.000Z"}
                  ]}
                ]}}"""
            )
        )
        val byId = read.snapshot.accounts.single().windows.associateBy { it.id }
        val claude = byId.getValue("claude_weekly")
        assertEquals(RuntimeAccountUsageWindowStatus.Ok, claude.status)
        assertEquals(0.0, claude.usedRatio)
        assertNull(claude.resetsAt)
        assertNull(byId.getValue("floor_window").resetsAt)
        assertNull(byId.getValue("bad_window").resetsAt)
        assertEquals("2026-08-27T00:00:00.000Z", byId.getValue("gemini_weekly").resetsAt)
    }

    private fun parseRefresh(body: String): RuntimeAccountUsageRefresh? =
        Json.parseToJsonElement(body).toRuntimeAccountUsageRefresh()

    private var signedIn: SharedComputersOwner? = key().owner

    private fun store(
        api: FakeUsageApi,
        clock: RaftEpochMillisSource = RaftEpochMillisSource { 0L },
        currentIdentitySync: (() -> SharedComputersOwner?)? = null,
    ) =
        SharedRuntimeAccountUsageStore(
            client = RaftComputersApiClient(api),
            currentIdentity = { signedIn },
            clock = clock,
            currentIdentitySync = currentIdentitySync,
        )

    private fun parse(body: String): RuntimeAccountUsageRead? =
        Json.parseToJsonElement(body).toRuntimeAccountUsageRead()

    private fun key(): RuntimeAccountUsageKey =
        RuntimeAccountUsageKey(
            owner = SharedComputersOwner(environmentId = "https://api.example", accountId = "user-1", sessionGeneration = "gen-1"),
            serverId = "s1",
            machineId = "m1",
            provider = RuntimeAccountUsageProvider.Claude
        )

    private class FakeUsageApi(
        private val beforeRespond: suspend () -> Unit = {},
        private val refreshRespond: (String) -> HomeNetworkResponse = { error("no refresh expected") },
        private val respond: (String) -> HomeNetworkResponse
    ) : RaftComputersApi {
        val calls = mutableListOf<String>()

        override suspend fun refreshRuntimeAccountUsage(
            serverId: ServerId,
            machineId: String,
            provider: String,
            body: String,
            priority: DataRequestPriority
        ): HomeNetworkResponse {
            val request = "POST servers/${serverId.value}/machines/$machineId/runtime-account-usage/$provider/refresh $body $priority"
            calls += request
            return refreshRespond(request)
        }

        override suspend fun runtimeAccountUsage(serverId: ServerId, machineId: String, provider: String): HomeNetworkResponse {
            val request = "GET servers/${serverId.value}/machines/$machineId/runtime-account-usage/$provider"
            calls += request
            beforeRespond()
            return respond(request)
        }

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse = unexpected()
        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = unexpected()
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = unexpected()
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = unexpected()
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = unexpected()
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = unexpected()
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = unexpected()
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse =
            unexpected()

        private fun unexpected(): Nothing = error("only the usage read is expected")
    }

    private companion object {
        fun ok(body: String) = HomeNetworkResponse(code = 200, bodyText = body)

        fun status(code: Int) = HomeNetworkResponse(code = code, bodyText = """{"error":"x"}""")

        const val FRESH_REFRESH_BODY =
            """{"accepted":true,"state":"fresh","snapshot":{"protocolVersion":2,"provider":"claude","collectedAt":"2026-10-09T04:00:00.000Z","accounts":[{"accountKey":"acct-1","planLabel":"Max","health":"ok","windows":[{"id":"five_hour","label":"5h","status":"ok","usedRatio":0.5,"resetsAt":"2026-10-09T09:00:00.000Z"}]}]}}"""

        const val FRESH_BODY =
            """{"state":"fresh","futureField":1,"snapshot":{"protocolVersion":2,"provider":"claude","collectedAt":"2026-10-09T04:00:00.000Z","staleAfter":"2026-10-09T04:10:00.000Z","collectorVersion":"1","accounts":[{"accountKey":"acct-1","maskedLabel":"a***@example.com","planLabel":"Max","health":"ok","extra":true,"windows":[{"id":"five_hour","label":"5h","status":"ok","usedRatio":0.42,"resetsAt":"2026-10-09T09:00:00.000Z","extra":"y"}]}]}}"""
    }
}
