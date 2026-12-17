package build.raft.app

import build.raft.app.data.DataRequestPriority
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftComputersApi
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.RuntimeAccountUsageAccount
import build.raft.app.data.RuntimeAccountUsageCacheChange
import build.raft.app.data.RuntimeAccountUsageHealth
import build.raft.app.data.RuntimeAccountUsageKey
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageProvider
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeAccountUsageRefreshReason
import build.raft.app.data.RuntimeAccountUsageSnapshot
import build.raft.app.data.RuntimeAccountUsageWindow
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.data.SharedComputersOwner
import build.raft.app.data.SharedRuntimeAccountUsageStore
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * Plain JVM unit tests for the Move Agent dialog's Computer info card (slock#19332):
 * - return navigation state machine ([AgentMigrationComputerReturnState]) across both narrow
 *   (`pageVisibleTick`) and wide dual-pane (`LocalRaftPageActive`) paths;
 * - newer reading detection ([runtimeAccountUsageReadingIsNewer]);
 * - reactive cache updates ([SharedRuntimeAccountUsageStore.cacheChanges]) and open-time forced GET
 *   sharing any in-flight read;
 * - manual refresh lifecycle ([AgentMigrationTargetUsageRefreshController]): spinner, fresh answer,
 *   failure/timeout/offline + cooldown window recovery, cooldown follow-up polling, stale error
 *   clearing when a newer reading lands, and cancellation.
 */
class AgentMigrationTargetCardLogicTest {
    private val owner = SharedComputersOwner(environmentId = "https://raft.example", accountId = "u-1", sessionGeneration = "gen-1")
    private val key =
        RuntimeAccountUsageKey(
            owner = owner,
            serverId = "server-1",
            machineId = "m-south",
            provider = RuntimeAccountUsageProvider.Claude,
        )
    private val nowMillis = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-10-23T12:00:00.000Z"))

    private fun snapshotJson(collectedAt: String, usedRatio: Double = 0.25): String =
        """
        {
          "protocolVersion": 2,
          "provider": "claude",
          "collectedAt": "$collectedAt",
          "staleAfter": "2099-01-01T00:00:00.000Z",
          "collectorVersion": "test",
          "accounts": [{
            "accountKey": "${"c".repeat(64)}",
            "planLabel": "max",
            "maskedLabel": "k****y@example.com",
            "health": "ok",
            "windows": [{
              "id": "five_hour",
              "label": "5-hour",
              "status": "ok",
              "usedRatio": $usedRatio,
              "resetsAt": "2099-01-01T05:00:00.000Z"
            }]
          }]
        }
        """.trimIndent()

    private fun availableLoad(collectedAt: String): RuntimeAccountUsageLoad.Loaded =
        RuntimeAccountUsageLoad.Loaded(
            RuntimeAccountUsageRead.Available(
                stale = false,
                snapshot =
                    RuntimeAccountUsageSnapshot(
                        provider = "claude",
                        collectedAt = collectedAt,
                        accounts =
                            listOf(
                                RuntimeAccountUsageAccount(
                                    accountKey = "acct",
                                    planLabel = "max",
                                    identityLabel = "k****y@example.com",
                                    health = RuntimeAccountUsageHealth.Ok,
                                    windows =
                                        listOf(
                                            RuntimeAccountUsageWindow(
                                                id = "w0",
                                                label = "5-hour",
                                                status = RuntimeAccountUsageWindowStatus.Ok,
                                                usedRatio = 0.25,
                                                resetsAt = "2099-01-01T05:00:00.000Z",
                                            ),
                                        ),
                                ),
                            ),
                    ),
            ),
        )

    private class FakeComputersApi(
        var onGet: suspend (machineId: String, provider: String) -> HomeNetworkResponse = { _, _ ->
            HomeNetworkResponse(code = 200, bodyText = """{"state":"missing","snapshot":null}""")
        },
        var onRefresh: suspend (machineId: String, provider: String, body: String) -> HomeNetworkResponse = { _, _, _ ->
            HomeNetworkResponse(code = 200, bodyText = """{"accepted":false,"state":"timeout"}""")
        },
    ) : RaftComputersApi {
        val getCalls = mutableListOf<Pair<String, String>>()
        val refreshCalls = mutableListOf<Triple<String, String, String>>()

        override suspend fun runtimeAccountUsage(serverId: ServerId, machineId: String, provider: String): HomeNetworkResponse {
            getCalls += machineId to provider
            return onGet(machineId, provider)
        }

        override suspend fun refreshRuntimeAccountUsage(
            serverId: ServerId,
            machineId: String,
            provider: String,
            body: String,
            priority: DataRequestPriority,
        ): HomeNetworkResponse {
            refreshCalls += Triple(machineId, provider, body)
            return onRefresh(machineId, provider, body)
        }

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse = error("unused")
        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse =
            error("unused")
    }

    @Test
    fun computerReturnReopensOnActiveFlipAndClearsAfterOneReturn() {
        var state = AgentMigrationComputerReturnState().onOpenComputer(selectedTarget = "m-south", pageVisibleTick = 2)
        assertTrue(state.pending)
        assertEquals("m-south", state.pendingTarget)

        // Still active on the same tick before cover completes: must not reopen immediately.
        val (sameFrame, reopenSameFrame) = state.onHostState(pageActive = true, pageVisibleTick = 2)
        assertFalse(reopenSameFrame)
        assertTrue(sameFrame.pending)

        // Covered by pushed Computer detail page (wide dual-pane keeps pageVisibleTick = 2).
        val (covered, reopenCovered) = sameFrame.onHostState(pageActive = false, pageVisibleTick = 2)
        assertFalse(reopenCovered)
        assertTrue(covered.sawInactiveSinceOpen)

        // Returned via Back: pageActive flips back to true -> reopens once and clears pending state.
        val (returned, reopenReturned) = covered.onHostState(pageActive = true, pageVisibleTick = 2)
        assertTrue(reopenReturned)
        assertFalse(returned.pending)
        assertNull(returned.pendingTarget)

        // A later revisit or resume tick must never reopen again.
        val (later, reopenLater) = returned.onHostState(pageActive = true, pageVisibleTick = 3)
        assertFalse(reopenLater)
        assertFalse(later.pending)
    }

    @Test
    fun computerReturnReopensOnPageVisibleTickAdvance() {
        val state = AgentMigrationComputerReturnState().onOpenComputer(selectedTarget = null, pageVisibleTick = 5)
        val (returned, shouldReopen) = state.onHostState(pageActive = true, pageVisibleTick = 6)
        assertTrue(shouldReopen)
        assertFalse(returned.pending)
    }

    @Test
    fun readingIsNewerDistinguishesInitialReadSameTimestampAndNewerSnapshot() {
        val t1 = availableLoad("2026-10-23T11:50:00.000Z")
        val t2 = availableLoad("2026-10-23T11:59:00.000Z")
        val missing = RuntimeAccountUsageLoad.Loaded(RuntimeAccountUsageRead.Missing)
        val failed = RuntimeAccountUsageLoad.Failed("net", retryable = true)

        assertFalse(runtimeAccountUsageReadingIsNewer(before = null, after = t1), "first read is never newer")
        assertTrue(runtimeAccountUsageReadingIsNewer(before = missing, after = t1), "snapshot replacing missing is newer")
        assertTrue(runtimeAccountUsageReadingIsNewer(before = failed, after = t1), "snapshot replacing failed is newer")
        assertTrue(runtimeAccountUsageReadingIsNewer(before = t1, after = t2), "newer collectedAt is newer")
        assertFalse(runtimeAccountUsageReadingIsNewer(before = t1, after = t1), "same collectedAt is not newer")
        assertFalse(runtimeAccountUsageReadingIsNewer(before = t1, after = missing), "missing is not newer")
        assertFalse(runtimeAccountUsageReadingIsNewer(before = t1, after = failed), "failed is not newer")
    }

    @Test
    fun forcedReadBypassesCacheEmitsCacheChangeAndSharesInFlightRequest() = runTest {
        val firstGate = CompletableDeferred<HomeNetworkResponse>()
        var callIndex = 0
        val api =
            FakeComputersApi(
                onGet = { _, _ ->
                    callIndex += 1
                    if (callIndex == 1) {
                        firstGate.await()
                    } else {
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"state":"fresh","snapshot":${snapshotJson("2026-10-23T11:59:00.000Z", 0.4)}}""",
                        )
                    }
                },
            )
        val store =
            SharedRuntimeAccountUsageStore(
                client = RaftComputersApiClient(api),
                currentIdentity = { owner },
                clock = { nowMillis },
            )
        val changes = mutableListOf<RuntimeAccountUsageCacheChange>()
        val collector = launch { store.cacheChanges.take(2).toList(changes) }

        // Start dialog read; open card before it lands -> forced read must share the in-flight GET.
        val dialogRead = async { store.read(key, force = false) }
        val openWhileInFlight = async { store.read(key, force = true) }
        advanceUntilIdle()
        assertEquals(1, api.getCalls.size, "forced read shares in-flight GET")

        firstGate.complete(
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"state":"fresh","snapshot":${snapshotJson("2026-10-23T11:50:00.000Z", 0.25)}}""",
            ),
        )
        assertEquals(dialogRead.await(), openWhileInFlight.await())

        // Reopen card inside 60s cache window -> forced read bypasses cache and emits a second change.
        val second = store.read(key, force = true)
        assertEquals(2, api.getCalls.size)
        assertEquals("2026-10-23T11:59:00.000Z", second.availableCollectedAtOrNull())
        collector.join()
        assertEquals(2, changes.size)
        assertEquals("2026-10-23T11:59:00.000Z", changes[1].value.availableCollectedAtOrNull())
    }

    @Test
    fun manualRefreshSpinsAnswersUpdatesCacheAndHandlesFailureTimeoutAndStaleClear() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gate = CompletableDeferred<HomeNetworkResponse>()
        var refreshAttempt = 0
        val api =
            FakeComputersApi(
                onRefresh = { _, _, _ ->
                    refreshAttempt += 1
                    when (refreshAttempt) {
                        1 -> gate.await()
                        2 -> HomeNetworkResponse(code = 500, bodyText = """{"error":"boom"}""")
                        3 -> HomeNetworkResponse(code = 200, bodyText = """{"accepted":false,"state":"timeout"}""")
                        else -> HomeNetworkResponse(code = 200, bodyText = """{"accepted":false,"state":"computer_offline"}""")
                    }
                },
            )
        var currentNow = nowMillis
        val store =
            SharedRuntimeAccountUsageStore(
                client = RaftComputersApiClient(api),
                currentIdentity = { owner },
                clock = { currentNow },
            )
        val changes = mutableListOf<RuntimeAccountUsageCacheChange>()
        val collectJob = launch(dispatcher) { store.cacheChanges.collect { changes += it } }
        val controller =
            AgentMigrationTargetUsageRefreshController(
                key = key,
                store = store,
                scope = this,
                nowMillis = { currentNow },
            )
        controller.syncDisplayedCollectedAt(null)

        // Attempt 1: manual refresh spins while waiting, then lands fresh snapshot + bumps answerFlash.
        controller.refresh()
        assertEquals(ComputerRuntimeUsageCheckState.Checking, controller.effectiveCheckState(null))
        advanceUntilIdle()
        assertEquals(1, api.refreshCalls.size)
        assertTrue(api.refreshCalls[0].third.contains("\"manual\""))

        gate.complete(
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"accepted":true,"state":"fresh","snapshot":${snapshotJson("2026-10-23T11:59:30.000Z", 0.35)}}""",
            ),
        )
        advanceUntilIdle()
        assertEquals(ComputerRuntimeUsageCheckState.Idle, controller.effectiveCheckState("2026-10-23T11:59:30.000Z"))
        assertEquals(1, controller.answerFlash)
        assertEquals(1, changes.size)
        assertEquals("2026-10-23T11:59:30.000Z", changes[0].value.availableCollectedAtOrNull())

        // Advance past the 2-minute client cooldown so attempt 2 sends to server, fails, and returns its window.
        currentNow += 125_000L
        controller.syncDisplayedCollectedAt("2026-10-23T11:59:30.000Z")
        controller.refresh()
        advanceUntilIdle()
        assertEquals(ComputerRuntimeUsageCheckState.Failed, controller.effectiveCheckState("2026-10-23T11:59:30.000Z"))

        // Attempt 3: failure gave its window back -> retry goes out immediately and times out.
        controller.refresh()
        advanceUntilIdle()
        assertEquals(3, api.refreshCalls.size)
        assertEquals(ComputerRuntimeUsageCheckState.Timeout, controller.effectiveCheckState("2026-10-23T11:59:30.000Z"))

        // Once a newer reading arrives for a different collectedAt, the stale timeout clears automatically.
        assertEquals(ComputerRuntimeUsageCheckState.Idle, controller.effectiveCheckState("2026-10-23T12:03:00.000Z"))

        // Attempt 4: computer offline.
        controller.syncDisplayedCollectedAt("2026-10-23T12:03:00.000Z")
        controller.refresh()
        advanceUntilIdle()
        assertEquals(ComputerRuntimeUsageCheckState.ComputerOffline, controller.effectiveCheckState("2026-10-23T12:03:00.000Z"))

        collectJob.cancel()
    }

    @Test
    fun cooldownRefreshPollsUntilNewerReadingLandsOrTimesOut() = runTest {
        var getAttempt = 0
        val api =
            FakeComputersApi(
                onGet = { _, _ ->
                    getAttempt += 1
                    if (getAttempt < 2) {
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"state":"stale","snapshot":${snapshotJson("2026-10-23T11:00:00.000Z", 0.5)}}""",
                        )
                    } else {
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"state":"fresh","snapshot":${snapshotJson("2026-10-23T11:59:50.000Z", 0.2)}}""",
                        )
                    }
                },
                onRefresh = { _, _, _ ->
                    HomeNetworkResponse(code = 200, bodyText = """{"accepted":false,"state":"cooldown"}""")
                },
            )
        val store =
            SharedRuntimeAccountUsageStore(
                client = RaftComputersApiClient(api),
                currentIdentity = { owner },
                clock = { nowMillis },
            )
        val controller =
            AgentMigrationTargetUsageRefreshController(
                key = key,
                store = store,
                scope = this,
                followUpDelayMillis = 100L,
                followUpMaxReads = 4,
                nowMillis = { nowMillis },
            )
        controller.syncDisplayedCollectedAt("2026-10-23T11:00:00.000Z")

        controller.refresh()
        advanceTimeBy(150L)
        // First follow-up still saw the old stale reading -> keeps checking.
        assertEquals(ComputerRuntimeUsageCheckState.Checking, controller.effectiveCheckState("2026-10-23T11:00:00.000Z"))

        advanceTimeBy(150L)
        // Second follow-up received the newer reading -> settles idle and flashes.
        assertEquals(ComputerRuntimeUsageCheckState.Idle, controller.effectiveCheckState("2026-10-23T11:59:50.000Z"))
        assertEquals(1, controller.answerFlash)
        assertEquals(2, api.getCalls.size)
    }
}
