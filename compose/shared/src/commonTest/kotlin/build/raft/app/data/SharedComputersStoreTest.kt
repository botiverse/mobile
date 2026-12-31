package build.raft.app.data

import build.raft.app.model.ServerId
import build.raft.app.shell.appShellComputersPrewarmServerId
import build.raft.app.thread.threadViewerIsGuest
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedComputersStoreTest {
    @Test
    fun failedComputerPickerLoadRetries() = runBlocking {
        val api = RecordingComputersApi()
        api.respond = { call ->
            if (call == 1) {
                HomeNetworkResponse(code = 500, bodyText = """{"error":"boom"}""")
            } else {
                HomeNetworkResponse(code = 200, bodyText = machinesBody)
            }
        }
        val store = store(api)

        store.ensureComputerPickerForServer("server-1")
        assertEquals(SharedComputersLoadStatus.Error, store.state.value.selectComputerPickerSlice("server-1").status)

        store.ensureComputerPickerForServer("server-1")

        assertEquals(2, api.calls.count { it == "GET servers/server-1/machines" })
        assertEquals(SharedComputersLoadStatus.Loaded, store.state.value.selectComputerPickerSlice("server-1").status)
    }

    @Test
    fun selectorKeepsServerScopedSlicesSeparate() = runBlocking {
        val api = RecordingComputersApi()
        val store = store(api)

        store.ensureComputerPickerForServer("server-1")

        assertEquals(SharedComputersLoadStatus.Loaded, store.state.value.selectComputerPickerSlice("server-1").status)
        assertEquals(SharedComputersLoadStatus.Idle, store.state.value.selectComputerPickerSlice("server-2").status)
    }

    @Test
    fun computerListsPutMyComputersFirstAttachedOrOwned() {
        // artin task #53 and #triage:#332 (web orderSidebarMachineIds / isMyComputer): mine (attached
        // or owned) first, then the rest, server order kept; a Public Computer (no owner) is nobody's.
        fun machine(id: String, attached: Boolean = false, owner: String? = null) =
            ComputerSummary(
                id = id, name = id, status = ComputerStatus.Online, statusVersion = 0L, apiKeyPrefix = null,
                runtimes = emptyList(), daemonVersion = null, computerVersion = null, isComputer = true,
                hostname = null, os = null, description = null, lastHeartbeat = null, createdAt = null,
                attachedByCurrentUser = attached,
                ownerUserId = owner,
            )
        val machines =
            listOf(
                machine("a"),
                machine("b", attached = true),
                machine("public"),
                machine("owned", owner = "me"),
                machine("theirs", owner = "someone"),
                machine("d", attached = true, owner = "someone"),
            )
        val cases =
            listOf(
                "me" to listOf("b", "owned", "d", "a", "public", "theirs"),
                "someone" to listOf("b", "theirs", "d", "a", "public", "owned"),
                null to listOf("b", "d", "a", "public", "owned", "theirs"),
            )
        cases.forEach { (userId, expected) -> assertEquals(expected, machines.inComputerListOrder(userId).map { it.id }, "as $userId") }
    }

    @Test
    fun overlappingServerLoadsStayIsolatedWhenResponsesCompleteOutOfOrder() = runBlocking {
        val api = ControlledComputersApi()
        val responseA = api.enqueuePending()
        val responseB = api.enqueuePending()
        val store = controlledStore(api, this@runBlocking)

        val loadA = async(start = CoroutineStart.UNDISPATCHED) { store.ensureComputerPickerForServer("server-a") }
        yield()
        val loadB = async(start = CoroutineStart.UNDISPATCHED) { store.ensureComputerPickerForServer("server-b") }
        yield()

        responseB.complete(HomeNetworkResponse(code = 200, bodyText = machinesBodyFor("machine-b", "B Computer")))
        loadB.await()
        responseA.complete(HomeNetworkResponse(code = 200, bodyText = machinesBodyFor("machine-a", "A Computer")))
        loadA.await()

        assertEquals(listOf("server-a", "server-b"), api.serverIds)
        assertEquals(
            listOf("machine-a"),
            store.state.value.selectComputerPickerSlice("server-a").machines.map { it.id }
        )
        assertEquals(
            listOf("machine-b"),
            store.state.value.selectComputerPickerSlice("server-b").machines.map { it.id }
        )
    }

    @Test
    fun cachedSnapshotStaysVisibleWhileRefreshRunsAndFails() = runBlocking {
        val api = ControlledComputersApi()
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = machinesBody))
        val refresh = api.enqueuePending()
        val store = controlledStore(api, this@runBlocking)
        store.ensureComputerPickerForServer("server-1")

        val refreshing = async(start = CoroutineStart.UNDISPATCHED) {
            store.ensureComputerPickerForServer("server-1", force = true)
        }
        yield()

        val warm = store.state.value.selectComputerPickerSlice("server-1")
        assertTrue(warm.hasSnapshot)
        assertTrue(warm.refreshing)
        assertFalse(warm.initialLoadInFlight)
        assertEquals("machine-1", warm.machines.single().id)

        refresh.complete(HomeNetworkResponse(code = 503, bodyText = """{"error":"temporarily unavailable"}"""))
        refreshing.await()

        val failedRefresh = store.state.value.selectComputerPickerSlice("server-1")
        assertEquals(SharedComputersLoadStatus.Loaded, failedRefresh.status)
        assertTrue(failedRefresh.hasSnapshot)
        assertFalse(failedRefresh.refreshing)
        assertNull(failedRefresh.initialLoadError)
        assertEquals("machine-1", failedRefresh.machines.single().id)
        assertIs<DataResult.Content<SettingsComputersSnapshot>>(
            store.loadSettingsComputersForServer("server-1")
        )
        Unit
    }

    @Test
    fun emptyCacheFailureExposesRetryableErrorAndRetryRecovers() = runBlocking {
        val api = ControlledComputersApi()
        api.enqueue(HomeNetworkResponse(code = 500, bodyText = """{"error":"boom"}"""))
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = machinesBody))
        val store = controlledStore(api, this@runBlocking)

        store.ensureComputerPickerForServer("server-1")
        val failed = store.state.value.selectComputerPickerSlice("server-1")
        assertFalse(failed.hasSnapshot)
        assertEquals(SharedComputersLoadStatus.Error, failed.status)
        assertEquals(failed.error, failed.initialLoadError)
        assertTrue(failed.error?.retryable == true)

        store.ensureComputerPickerForServer("server-1", force = true)
        val recovered = store.state.value.selectComputerPickerSlice("server-1")
        assertTrue(recovered.hasSnapshot)
        assertEquals(SharedComputersLoadStatus.Loaded, recovered.status)
        assertEquals("machine-1", recovered.machines.single().id)
        assertEquals(2, api.priorities.size)
    }

    @Test
    fun silentTokenRefreshKeepsTheComputerListAndANewLoginClearsIt() = runBlocking {
        // Task #147 (HuaTuo 17e2cca3): a refresh wiped this list mid-dialog, the create dialog lost its
        // selected computer for a moment, reloaded its v2 form and dropped a typed API key.
        val api = RecordingComputersApi()
        val generation = SharedAuthLoginGeneration()
        var session =
            StoredAuthSession(
                user = StoredAuthUser(id = "account-1", email = "user@raft.build"),
                accessToken = "access-1",
                refreshToken = "refresh-1"
            )
        val store =
            SharedComputersStore(
                computersApiClient = RaftComputersApiClient(api),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                ownerProvider = { sharedComputersOwner(session, "https://api.example.test/", generation.current()) }
            )
        store.ensureComputerPickerForServer("server-1")
        val owner = store.state.value.owner

        session = session.copy(accessToken = "access-2", refreshToken = "refresh-2")
        generation.onAuthSessionEvent(AuthSessionEvent.TokensRotated(generation = 7))
        store.ensureComputerPickerForServer("server-1")

        assertEquals(owner, store.state.value.owner)
        assertEquals(listOf("machine-1"), store.state.value.selectComputerPickerSlice("server-1").machines.map { it.id })
        assertEquals(1, api.callCount, "the list is neither wiped nor fetched again")

        generation.onAuthSessionEvent(AuthSessionEvent.Authenticated(generation = 8))
        generation.onAuthSessionEvent(AuthSessionEvent.Authenticated(generation = 8))
        store.reconcileOwner()
        assertTrue(store.state.value.owner != owner, "a new login is a new owner")
        assertFalse(store.state.value.selectComputerPickerSlice("server-1").hasSnapshot)
        assertEquals(
            sharedComputersOwner(session, "https://api.example.test", "8"),
            store.state.value.owner,
            "the same event seen by two collectors moves the generation once"
        )
    }

    @Test
    fun accountSwitchClearsSnapshotsAndRejectsOldCompletion() = runBlocking {
        val ownerA = SharedComputersOwner("environment", "account-a", "session-a")
        val ownerB = SharedComputersOwner("environment", "account-b", "session-b")
        var owner = ownerA
        val api = ControlledComputersApi()
        val responseA = api.enqueuePending()
        val responseB = api.enqueuePending()
        val store =
            SharedComputersStore(
                computersApiClient = RaftComputersApiClient(api),
                scope = this@runBlocking,
                ownerProvider = { owner }
            )

        val loadA = async(start = CoroutineStart.UNDISPATCHED) {
            store.ensureComputerPickerForServer("shared-server")
        }
        yield()
        owner = ownerB
        store.reconcileOwner()
        assertEquals(ownerB, store.state.value.owner)
        assertFalse(store.state.value.selectComputerPickerSlice("shared-server").hasSnapshot)

        val loadB = async(start = CoroutineStart.UNDISPATCHED) {
            store.ensureComputerPickerForServer("shared-server")
        }
        yield()
        responseB.complete(HomeNetworkResponse(code = 200, bodyText = machinesBodyFor("machine-b", "B Computer")))
        loadB.await()

        responseA.complete(HomeNetworkResponse(code = 200, bodyText = machinesBodyFor("machine-a", "A Computer")))
        loadA.await()

        val slice = store.state.value.selectComputerPickerSlice("shared-server")
        assertEquals(ownerB, store.state.value.owner)
        assertEquals(listOf("machine-b"), slice.machines.map { it.id })
    }

    @Test
    fun syncedMachineRowsPatchTheLoadedListWithoutAFetch() = runBlocking {
        val api = RecordingComputersApi()
        val store = store(api)
        store.ensureComputerPickerForServer("server-1")
        val renamed = parseSyncedComputerRow(syncMachineRow("machine-1", "Maria Desktop", "offline"))!!
        val added = parseSyncedComputerRow(syncMachineRow("machine-2", "Build Box", "online"))!!

        assertTrue(store.applySyncedMachineRows("server-1", listOf(renamed, added), deletes = emptySet()))

        val slice = store.state.value.selectComputerServerSlice("server-1")
        assertEquals(listOf("machine-1" to "Maria Desktop", "machine-2" to "Build Box"), slice.machines.map { it.id to it.name })
        assertEquals(2, slice.machineCount)
        assertEquals(1, slice.onlineCount)
        assertEquals(mapOf("machine-1" to "Maria Desktop", "machine-2" to "Build Box"), store.currentMachineNames("server-1"))

        assertTrue(store.applySyncedMachineRows("server-1", emptyList(), deletes = setOf("machine-1")))
        assertEquals(listOf("machine-2"), store.state.value.selectComputerServerSlice("server-1").machines.map { it.id })
        // The same delete again changes nothing.
        assertFalse(store.applySyncedMachineRows("server-1", emptyList(), deletes = setOf("machine-1")))
        assertEquals(1, api.calls.size)
    }

    @Test
    fun aSyncedMachineRowKeepsTheListsLoginSteps() = runBlocking {
        // A sync `machine` row never carries `attention` (the list computes it per viewer, slock
        // routes/servers.ts): the usage cells keep the list's step until the list is read again.
        val api = RecordingComputersApi()
        api.respond = {
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machines":[{"id":"machine-1","name":"Maria Laptop","status":"online","runtimes":["codex"],""" +
                        """"attention":{"count":1,"items":[{"code":"signed_out","resource":{"kind":"login","key":"shared:codex"},""" +
                        """"actor":"computer_owner","action":"sign_in","agentIds":["a1"],"agentCount":1}],"waitingAgents":0},""" +
                        """"readiness":{"state":"ready","primary":null,"scope":null,"actor":null,"also":[],"runtimes":{}}}]}"""
            )
        }
        val store = store(api)
        store.ensureComputerPickerForServer("server-1")
        val renamed = parseSyncedComputerRow(syncMachineRow("machine-1", "Maria Desktop", "online"))!!
        assertNull(renamed.loginSteps)
        assertNull(renamed.serverNeedsAttention)
        assertNull(renamed.attention)
        assertNull(renamed.readiness)

        assertTrue(store.applySyncedMachineRows("server-1", listOf(renamed), deletes = emptySet()))

        val machine = store.state.value.selectComputerServerSlice("server-1").machines.single()
        assertEquals("Maria Desktop", machine.name)
        assertEquals(listOf(ComputerLoginStep("codex", ComputerLoginStepAction.SignIn)), machine.loginSteps)
        assertEquals(true, machine.serverNeedsAttention)
        assertEquals(1, machine.attention?.count)
        assertEquals("signed_out", machine.attention?.items?.single()?.code)
        assertEquals(ComputerReadinessState.Ready, machine.readiness?.own?.state)
    }

    @Test
    fun syncedMachineRowsCarryAndClearRevocationAndVersionRefusedAt() = runBlocking {
        val api = RecordingComputersApi()
        val store = store(api)
        store.ensureComputerPickerForServer("server-1")

        val revokedRow =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"machine-1","name":"Maria Laptop","status":"offline","isComputer":false,"versionRefusedAt":"2026-11-24T10:00:00.000Z","refusedComputerVersion":"1.0.40","revocation":{"at":"2026-11-20T12:00:00.000Z","via":"key_revoked_manually","byUserName":"Alice","subjectUserName":null,"departureReason":null}}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertTrue(store.applySyncedMachineRows("server-1", listOf(revokedRow), deletes = emptySet()))
        val afterRevoke = store.state.value.selectComputerServerSlice("server-1").machines.single()
        assertEquals(SettingsComputerRevokedVia.KeyRevokedManually, afterRevoke.revocation?.via)
        assertEquals("Alice", afterRevoke.revocation?.byUserName)
        assertEquals("2026-11-24T10:00:00.000Z", afterRevoke.versionRefusedAt)
        assertEquals("1.0.40", afterRevoke.refusedComputerVersion)

        // Reattaching sends a sync row with isComputer=true and revocation=null: revocation clears.
        val reattachedRow =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"machine-1","name":"Maria Laptop","status":"online","isComputer":true,"computerVersion":"1.0.53","revocation":null,"versionRefusedAt":null,"refusedComputerVersion":null}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertTrue(store.applySyncedMachineRows("server-1", listOf(reattachedRow), deletes = emptySet()))
        val afterReattach = store.state.value.selectComputerServerSlice("server-1").machines.single()
        assertNull(afterReattach.revocation)
        assertNull(afterReattach.versionRefusedAt)
        assertNull(afterReattach.refusedComputerVersion)
        assertTrue(afterReattach.isComputer)
    }

    @Test
    fun aSyncReloadDoesNotJoinALoadReadBeforeTheChangeAndTheOlderAnswerIsDropped() = runBlocking {
        val api = ControlledComputersApi()
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = machinesBody))
        val store = controlledStore(api, this@runBlocking)
        store.ensureComputerPickerForServer("server-1")
        // R0: a forced load read before the change; R1: the reload the change asks for.
        val olderResponse = api.enqueuePending()
        val newerResponse = api.enqueuePending()
        val older = async(start = CoroutineStart.UNDISPATCHED) {
            store.ensureComputerPickerForServer("server-1", force = true, priority = DataRequestPriority.Visible)
        }
        yield()
        val newer = async(start = CoroutineStart.UNDISPATCHED) { store.reloadMachinesForSync("server-1") }
        yield()
        assertEquals(3, api.serverIds.size, "the sync reload reads the server again instead of joining")

        newerResponse.complete(HomeNetworkResponse(code = 200, bodyText = machinesBodyFor("machine-1", "Renamed")))
        newer.await()
        olderResponse.complete(HomeNetworkResponse(code = 200, bodyText = machinesBodyFor("machine-1", "Stale")))
        older.await()

        val slice = store.state.value.selectComputerServerSlice("server-1")
        assertEquals(listOf("Renamed"), slice.machines.map { it.name })
        assertFalse(slice.refreshing)
    }

    @Test
    fun supersededSettingsLoadAwaitsReplacementInsteadOfReturningStaleOfflineSnapshot() = runBlocking {
        // #wg-mobile-feedback:#273: when an older forced load finishes FIRST after being superseded
        // by a concurrent reloadMachinesForSyncSucceeded, it must await the replacement load instead
        // of returning the stale pre-background Offline slice from _state.
        val api = ControlledComputersApi()
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = machinesBodyWithStatus("machine-1", "Mac Studio", "offline")))
        val store = controlledStore(api, this@runBlocking)
        store.ensureComputerPickerForServer("server-1")
        assertEquals(ComputerStatus.Offline, store.state.value.selectComputerServerSlice("server-1").machines.single().status)

        val olderResponse = api.enqueuePending()
        val replacementResponse = api.enqueuePending()
        val olderLoad = async(start = CoroutineStart.UNDISPATCHED) {
            store.loadSettingsComputersForServer("server-1", force = true)
        }
        yield()
        val syncReload = async(start = CoroutineStart.UNDISPATCHED) {
            store.reloadMachinesForSyncSucceeded("server-1")
        }
        yield()
        assertEquals(3, api.serverIds.size)

        // Older load finishes FIRST and is dropped as stale_generation.
        olderResponse.complete(HomeNetworkResponse(code = 200, bodyText = machinesBodyWithStatus("machine-1", "Mac Studio", "offline")))
        yield()
        assertFalse(olderLoad.isCompleted, "superseded load must wait for the replacement flight")

        // Replacement finishes with Online: both callers must observe Online.
        replacementResponse.complete(HomeNetworkResponse(code = 200, bodyText = machinesBodyWithStatus("machine-1", "Mac Studio", "online")))
        assertTrue(syncReload.await())
        val olderSnapshot = assertIs<DataResult.Content<SettingsComputersSnapshot>>(olderLoad.await()).data
        assertTrue(olderSnapshot.computers.single().online, "older caller must see replacement Online state")
    }

    @Test
    fun observerCountTracksActiveCollectorsAndCleansUpOnCancel() = runBlocking {
        val api = RecordingComputersApi()
        val store = store(api)
        assertFalse(store.hasActiveObservers("server-1"))
        assertFalse(store.hasLoadedOrObservedServer("server-1"))

        val firstEmission = CompletableDeferred<SettingsComputersLiveUpdate>()
        val job =
            launch(start = CoroutineStart.UNDISPATCHED) {
                store.observeSettingsComputersForServer("server-1")!!.collect { update ->
                    if (!firstEmission.isCompleted) firstEmission.complete(update)
                }
            }
        firstEmission.await()
        assertTrue(store.hasActiveObservers("server-1"))
        assertTrue(store.hasLoadedOrObservedServer("server-1"))
        assertEquals(setOf("server-1"), store.loadedOrObservedServerIds())

        job.cancel()
        job.join()
        assertFalse(store.hasActiveObservers("server-1"))
        assertFalse(store.hasLoadedOrObservedServer("server-1"))
    }

    @Test
    fun supersededReloadReturnsWinningGenerationsOutcomeWhenReplacementFinishesFirst() = runBlocking {
        val api = ControlledComputersApi()
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = machinesBodyWithStatus("machine-1", "Mac Studio", "offline")))
        val store = controlledStore(api, this@runBlocking)
        store.ensureComputerPickerForServer("server-1")

        val olderResponse = api.enqueuePending()
        val replacementResponse = api.enqueuePending()
        val olderReload = async(start = CoroutineStart.UNDISPATCHED) {
            store.reloadMachinesForSyncSucceeded("server-1")
        }
        yield()
        val replacementReload = async(start = CoroutineStart.UNDISPATCHED) {
            store.reloadMachinesForSyncSucceeded("server-1")
        }
        yield()

        // Replacement finishes FIRST with 503 failure; older flight finishes SECOND with dropped 200.
        replacementResponse.complete(HomeNetworkResponse(code = 503, bodyText = """{"error":"down"}"""))
        assertFalse(replacementReload.await())

        olderResponse.complete(HomeNetworkResponse(code = 200, bodyText = machinesBodyWithStatus("machine-1", "Mac Studio", "online")))
        assertFalse(olderReload.await(), "dropped flight must report the winning generation's failed outcome, not its own dropped 200")
    }

    @Test
    fun syncRowOmittingWorkerRuntimesPreservesExistingListValues() = runBlocking {
        val api = ControlledComputersApi()
        api.enqueue(
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machines":[{"id":"machine-1","name":"Mac Studio","status":"online","runtimes":["claude","codex"],"workerRuntimesTurnedOn":["codex"],"canChangeWorkerRuntimes":true,"workerRuntimesChangeBy":"any_member"}]}"""
            )
        )
        val store = controlledStore(api, this@runBlocking)
        store.ensureComputerPickerForServer("server-1")

        val syncedRow = parseSyncedComputerRow(syncMachineRow("machine-1", "Mac Studio", "offline"))!!
        assertNull(syncedRow.workerRuntimesTurnedOn)
        assertTrue(store.applySyncedMachineRows("server-1", upserts = listOf(syncedRow), deletes = emptySet()))

        val updated = store.currentSettingsComputerSnapshot("server-1", "machine-1")!!
        assertEquals(false, updated.online)
        assertEquals(listOf("codex"), updated.workerRuntimesTurnedOn)
        assertEquals(true, updated.canChangeWorkerRuntimes)
        assertEquals("any_member", updated.workerRuntimesChangeBy)
    }

    @Test
    fun allowedUserIdsAndConnectorOrAdminSurviveDurableRoundTripAndLiveSyncUpdates() = runBlocking {
        val durableRows = linkedMapOf<String, String>()
        val durableStorage =
            object : RaftDurableRowStorage {
                override suspend fun read(id: String): String? = durableRows[id]
                override suspend fun write(id: String, value: String) {
                    durableRows[id] = value
                }
                override suspend fun delete(id: String) {
                    durableRows.remove(id)
                }
                override suspend fun ids(): List<String> = durableRows.keys.toList()
            }
        val durableStore =
            RaftKeyedDurableSnapshotStore(
                storage = durableStorage,
                serializer = RaftComputersDurableRecord.serializer(),
                label = "test_computers_allowed_users",
                maxRows = 16,
            )
        val api = ControlledComputersApi()
        api.enqueue(
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machines":[{"id":"machine-1","name":"Limited Box","status":"online","isComputer":true,"runtimes":["claude","codex"],"allowedUserIds":[],"workerRuntimesTurnedOn":[],"canChangeWorkerRuntimes":false,"workerRuntimesChangeBy":"connector_or_admin"}]}"""
            )
        )
        val store =
            SharedComputersStore(
                computersApiClient = RaftComputersApiClient(api),
                scope = this@runBlocking,
                durableStore = durableStore,
            )
        store.ensureComputerPickerForServer("server-1")

        val loaded = store.currentSettingsComputerSnapshot("server-1", "machine-1")!!
        assertEquals(emptyList(), loaded.allowedUserIds)
        assertTrue(loaded.hasAllowedUsersList)
        assertEquals("connector_or_admin", loaded.workerRuntimesChangeBy)

        val migrationLoaded = store.migrationComputersFlow("server-1").first().single()
        assertTrue(migrationLoaded.isPublic)
        assertTrue(migrationLoaded.hasAllowedUsersList)

        // Cold-cache restore from durable storage preserves empty allowedUserIds and connector_or_admin.
        val restoredApi = ControlledComputersApi()
        val pendingRefresh = restoredApi.enqueuePending()
        val restoredStore =
            SharedComputersStore(
                computersApiClient = RaftComputersApiClient(restoredApi),
                scope = this@runBlocking,
                durableStore = durableStore,
            )
        val refreshJob = launch(start = CoroutineStart.UNDISPATCHED) {
            restoredStore.ensureComputerPickerForServer("server-1")
        }
        yield()
        val coldSnapshot = restoredStore.currentSettingsComputerSnapshot("server-1", "machine-1")!!
        assertEquals(emptyList(), coldSnapshot.allowedUserIds)
        assertTrue(coldSnapshot.hasAllowedUsersList)
        assertEquals("connector_or_admin", coldSnapshot.workerRuntimesChangeBy)
        pendingRefresh.complete(
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machines":[{"id":"machine-1","name":"Limited Box","status":"online","isComputer":true,"runtimes":["claude","codex"],"allowedUserIds":[],"workerRuntimesTurnedOn":[],"canChangeWorkerRuntimes":false,"workerRuntimesChangeBy":"connector_or_admin"}]}"""
            )
        )
        refreshJob.join()

        // Incremental sync updates allowedUserIds live and clears it when placement switches back to everyone.
        val syncPopulated =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"machine-1","name":"Limited Box","status":"online","isComputer":true,"runtimes":["claude","codex"],"allowedUserIds":["u-1"]}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertTrue(store.applySyncedMachineRows("server-1", upserts = listOf(syncPopulated), deletes = emptySet()))
        assertEquals(listOf("u-1"), store.currentSettingsComputerSnapshot("server-1", "machine-1")?.allowedUserIds)
        assertEquals("connector_or_admin", store.currentSettingsComputerSnapshot("server-1", "machine-1")?.workerRuntimesChangeBy)

        val syncEveryone =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"machine-1","name":"Limited Box","status":"online","isComputer":true,"runtimes":["claude","codex"]}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertTrue(store.applySyncedMachineRows("server-1", upserts = listOf(syncEveryone), deletes = emptySet()))
        val cleared = store.currentSettingsComputerSnapshot("server-1", "machine-1")!!
        assertNull(cleared.allowedUserIds)
        assertFalse(cleared.hasAllowedUsersList)
        val migrationCleared = store.migrationComputersFlow("server-1").first().single()
        assertTrue(migrationCleared.isPublic)
        assertFalse(migrationCleared.hasAllowedUsersList)
    }

    @Test
    fun voiceWorkerCapabilityRefreshesLiveAcrossReloadsAndSyncRows() = runBlocking {
        val api = ControlledComputersApi()
        api.enqueue(
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"machines":[{"id":"machine-1","name":"Mac Studio","status":"online","runtimes":["claude","codex"]}]}"""
            )
        )
        val store = controlledStore(api, this@runBlocking)

        // Initial load omits voiceWorker -> defaults to false.
        store.ensureComputerPickerForServer("server-1")
        assertFalse(store.currentSettingsComputerSnapshot("server-1", "machine-1")!!.voiceWorker)

        // Live forced refresh flips voiceWorker to true.
        api.enqueue(
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"machines":[{"id":"machine-1","name":"Mac Studio","status":"online","runtimes":["claude","codex"],"voiceWorker":true}]}"""
            )
        )
        store.ensureComputerPickerForServer("server-1", force = true)
        assertTrue(store.currentSettingsComputerSnapshot("server-1", "machine-1")!!.voiceWorker)

        // Live sync reload flips voiceWorker back to false.
        api.enqueue(
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"machines":[{"id":"machine-1","name":"Mac Studio","status":"online","runtimes":["claude","codex"],"voiceWorker":false}]}"""
            )
        )
        store.reloadMachinesForSync("server-1")
        assertFalse(store.currentSettingsComputerSnapshot("server-1", "machine-1")!!.voiceWorker)

        // Incremental sync row with voiceWorker=true enables it, then a row omitting it resets to false (never stale).
        val syncOn =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"machine-1","name":"Mac Studio","status":"online","runtimes":["claude","codex"],"voiceWorker":true}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertTrue(store.applySyncedMachineRows("server-1", upserts = listOf(syncOn), deletes = emptySet()))
        assertTrue(store.currentSettingsComputerSnapshot("server-1", "machine-1")!!.voiceWorker)

        val syncAbsent = parseSyncedComputerRow(syncMachineRow("machine-1", "Mac Studio", "online"))!!
        assertTrue(store.applySyncedMachineRows("server-1", upserts = listOf(syncAbsent), deletes = emptySet()))
        assertFalse(store.currentSettingsComputerSnapshot("server-1", "machine-1")!!.voiceWorker)
    }

    @Test
    fun syncRowUpdatesAndClearsSameMachineGroupAndRefreshesCachedDetailPeers() = runBlocking {
        val api = ControlledComputersApi()
        api.enqueue(
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machines":[""" +
                        """{"id":"m-1","name":"Alpha","status":"online","isComputer":true,"sameMachineGroup":"machine-1"},""" +
                        """{"id":"m-2","name":"Beta","status":"online","isComputer":true,"sameMachineGroup":"machine-1"},""" +
                        """{"id":"m-3","name":"Gamma","status":"online","isComputer":true,"sameMachineGroup":null}""" +
                        """]}"""
            )
        )
        val store = controlledStore(api, this@runBlocking)
        store.ensureComputerPickerForServer("server-1")

        val initialList = store.currentSettingsComputersForServer("server-1")
        assertEquals(listOf("Beta"), sameMachinePeerNames(initialList.first { it.id == "m-1" }, initialList))

        store.recordSettingsComputerDetail(
            "server-1",
            "m-1",
            SettingsComputerDetailSnapshot(
                computer = initialList.first { it.id == "m-1" },
                workspaces = emptyList(),
                agents = emptyList(),
                sections = emptyList(),
                sameMachinePeerNames = listOf("Beta")
            )
        )

        // Incremental sync adds Gamma to the same physical host and renames Beta -> Beta Renamed.
        val betaRenamed =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-2","name":"Beta Renamed","status":"online","isComputer":true,"sameMachineGroup":"machine-1"}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        val gammaJoined =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-3","name":"Gamma","status":"online","isComputer":true,"sameMachineGroup":"machine-1"}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertTrue(store.applySyncedMachineRows("server-1", upserts = listOf(betaRenamed, gammaJoined), deletes = emptySet()))
        assertEquals(
            listOf("Beta Renamed", "Gamma"),
            store.cachedSettingsComputerDetail("server-1", "m-1")?.sameMachinePeerNames
        )

        // When the flag turns off or peers leave, sync clears sameMachineGroup to null (never retains stale label).
        val alphaAlone =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-1","name":"Alpha","status":"online","isComputer":true,"sameMachineGroup":null}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertTrue(store.applySyncedMachineRows("server-1", upserts = listOf(alphaAlone), deletes = setOf("m-2", "m-3")))
        assertNull(store.currentSettingsComputerSnapshot("server-1", "m-1")?.sameMachineGroup)
        assertEquals(emptyList(), store.cachedSettingsComputerDetail("server-1", "m-1")?.sameMachinePeerNames)
    }

    @Test
    fun storeTracksSuggestedRuntimeVersionsPerServerPreservesAcrossSyncAndForgetsWhenAbsent() = runBlocking {
        val api = ControlledComputersApi()
        val store = controlledStore(api, this@runBlocking)

        val servedBody =
            """{
                "machines":[{"id":"m-1","name":"Alpha","status":"online","isComputer":true,"runtimes":["codex"]}],
                "latestDaemonVersion":null,
                "latestComputerVersion":null,
                "suggestedRuntimeVersions":{
                    "schemaVersion":1,
                    "updatedAt":"2026-12-12",
                    "runtimes":{"codex":{"version":"0.180.0","reason":"Supports GPT-6.4"}}
                }
            }"""
        val absentBody =
            """{"machines":[{"id":"m-1","name":"Alpha","status":"online","isComputer":true,"runtimes":["codex"]}],"latestDaemonVersion":null,"latestComputerVersion":null}"""

        api.enqueue(HomeNetworkResponse(code = 200, bodyText = servedBody))
        store.ensureComputerPickerForServer("server-1", force = true)
        assertEquals(
            "0.180.0",
            store.state.value.selectComputerServerSlice("server-1").suggestedRuntimeVersions?.runtimes?.get("codex")?.version,
        )

        // Another server without served versions stays null independently.
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = absentBody))
        store.ensureComputerPickerForServer("server-2", force = true)
        assertNull(store.state.value.selectComputerServerSlice("server-2").suggestedRuntimeVersions)
        assertEquals(
            "0.180.0",
            store.state.value.selectComputerServerSlice("server-1").suggestedRuntimeVersions?.runtimes?.get("codex")?.version,
        )

        // Incremental sync machine rows do not carry suggestedRuntimeVersions and preserve the list's.
        val synced =
            parseSyncedComputerRow(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"id":"m-1","name":"Alpha Renamed","status":"online","isComputer":true,"runtimes":["codex"]}"""
                ) as kotlinx.serialization.json.JsonObject
            )!!
        assertTrue(store.applySyncedMachineRows("server-1", upserts = listOf(synced), deletes = emptySet()))
        assertEquals(
            "0.180.0",
            store.state.value.selectComputerServerSlice("server-1").suggestedRuntimeVersions?.runtimes?.get("codex")?.version,
        )

        // A transient refresh failure (503) preserves the last loaded suggestedRuntimeVersions.
        api.enqueue(HomeNetworkResponse(code = 503, bodyText = """{"error":"unavailable"}"""))
        store.ensureComputerPickerForServer("server-1", force = true)
        assertEquals(
            "0.180.0",
            store.state.value.selectComputerServerSlice("server-1").suggestedRuntimeVersions?.runtimes?.get("codex")?.version,
        )

        // When a fresh machine list response omits suggestedRuntimeVersions (flag off), forget it.
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = absentBody))
        store.ensureComputerPickerForServer("server-1", force = true)
        assertNull(store.state.value.selectComputerServerSlice("server-1").suggestedRuntimeVersions)

        // Reload served, then lose server access (403): clears suggestedRuntimeVersions to null.
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = servedBody))
        store.ensureComputerPickerForServer("server-1", force = true)
        assertEquals(
            "0.180.0",
            store.state.value.selectComputerServerSlice("server-1").suggestedRuntimeVersions?.runtimes?.get("codex")?.version,
        )
        api.enqueue(HomeNetworkResponse(code = 403, bodyText = """{"error":"forbidden"}"""))
        store.ensureComputerPickerForServer("server-1", force = true)
        assertNull(store.state.value.selectComputerServerSlice("server-1").suggestedRuntimeVersions)
    }

    @Test
    fun syncMachineReloadRefusedByRoleIsNotReadableAndServerErrorStillFails() = runBlocking {
        // #proj-mobile:#269: a guest's `servers/:id/machines` is 403 insufficient_role (slock
        // routes/servers.ts:3924, no `viewMachines`). Sync read it as a failed snapshot, so every
        // first sync ended snapshot_failed and never stored its cursor.
        val api = RecordingComputersApi()
        api.respond = { call ->
            if (call == 1) {
                HomeNetworkResponse(code = 403, bodyText = null, errorBodyText = """{"code":"insufficient_role","error":"Your role on this server can't see its Computers."}""")
            } else {
                HomeNetworkResponse(code = 500, bodyText = null, errorBodyText = """{"error":"boom"}""")
            }
        }
        val store = store(api)

        assertEquals(RaftSyncSnapshotRead.NotReadable, store.reloadMachinesForSync("server-1").syncSnapshotRead())
        assertEquals(SharedComputersLoadStatus.Error, store.state.value.selectComputerServerSlice("server-1").status)
        assertEquals(RaftSyncSnapshotRead.Failed, store.reloadMachinesForSync("server-1").syncSnapshotRead())
        assertEquals(2, api.calls.size)
    }

    @Test
    fun guestComputersLoadSkipsNetworkPreservesNoPermissionAndLoadsAfterPromotionToMember() = runBlocking {
        // #proj-mobile:#750: check guest role per serverId live (never cached across role changes);
        // skip network while guest, isolate other servers, load immediately after guest -> member
        // promotion, and evict cached + durable rows on demotion.
        val rolesByServer = mutableMapOf<String, String?>("server-1" to "guest", "server-2" to "member")
        val api = RecordingComputersApi()
        val durableRows = linkedMapOf<String, String>()
        val durableStorage =
            object : RaftDurableRowStorage {
                override suspend fun read(id: String): String? = durableRows[id]
                override suspend fun write(id: String, value: String) {
                    durableRows[id] = value
                }
                override suspend fun delete(id: String) {
                    durableRows.remove(id)
                }
                override suspend fun ids(): List<String> = durableRows.keys.toList()
            }
        val durableStore =
            RaftKeyedDurableSnapshotStore(
                storage = durableStorage,
                serializer = RaftComputersDurableRecord.serializer(),
                label = "test_computers_guest",
                maxRows = 16,
            )
        val store =
            SharedComputersStore(
                computersApiClient = RaftComputersApiClient(api),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                durableStore = durableStore,
                serverRole = { id -> rolesByServer[id] },
            )

        store.ensureComputerPickerForServer("server-1")
        assertEquals(0, api.calls.size)
        val guestSlice = store.state.value.selectComputerServerSlice("server-1")
        assertEquals(SharedComputersLoadStatus.Error, guestSlice.status)
        assertEquals("server_forbidden", guestSlice.error?.code)
        assertFalse(guestSlice.hasSnapshot)

        val settingsResult = assertIs<DataResult.Error>(store.loadSettingsComputersForServer("server-1", force = false))
        assertEquals("server_forbidden", settingsResult.error.code)
        assertEquals(0, api.calls.size)

        val syncRead = assertIs<DataResult.NoPermission>(store.reloadMachinesForSync("server-1"))
        assertEquals("server_forbidden", syncRead.blocker.code)
        assertEquals("insufficient_role", syncRead.blocker.serverCode)
        assertEquals(RaftSyncSnapshotRead.NotReadable, syncRead.syncSnapshotRead())
        assertEquals(0, api.calls.size)

        // Multi-server isolation: server-2 (member) loads normally while server-1 is guest.
        store.ensureComputerPickerForServer("server-2")
        assertEquals(listOf("GET servers/server-2/machines"), api.calls)
        assertEquals(SharedComputersLoadStatus.Loaded, store.state.value.selectComputerServerSlice("server-2").status)

        // Promote server-1 guest -> member: next non-forced ensure must immediately read machines.
        rolesByServer["server-1"] = "member"
        store.ensureComputerPickerForServer("server-1")
        assertEquals(listOf("GET servers/server-2/machines", "GET servers/server-1/machines"), api.calls)
        val memberSlice = store.state.value.selectComputerServerSlice("server-1")
        assertEquals(SharedComputersLoadStatus.Loaded, memberSlice.status)
        assertTrue(memberSlice.hasSnapshot)
        assertEquals(listOf("machine-1"), memberSlice.machines.map { it.id })
        assertTrue(durableRows.keys.any { it.contains("server-1") })

        // Demote server-1 member -> guest: clears cached machines + durable row without hitting network.
        rolesByServer["server-1"] = " GUEST "
        assertNull(store.cachedSettingsComputersForServer("server-1"))
        store.ensureComputerPickerForServer("server-1")
        assertEquals(2, api.calls.size)
        val demotedSlice = store.state.value.selectComputerServerSlice("server-1")
        assertEquals(SharedComputersLoadStatus.Error, demotedSlice.status)
        assertEquals("server_forbidden", demotedSlice.error?.code)
        assertFalse(demotedSlice.hasSnapshot)
        assertEquals(emptyList(), demotedSlice.machines)
        assertFalse(durableRows.keys.any { it.contains("server-1") })
    }

    @Test
    fun rememberedMachines403ClearsWhenRoleChangesAndStaysQuietWhileRoleUnchanged() = runBlocking {
        // #proj-mobile:#750: an HTTP 403 while role is unknown (null) or stale ("member") must not
        // permanently block non-forced ensures after the session updates and promotes to "member".
        // Case 1: unknown role (null) -> HTTP 403 -> same role stays quiet -> role becomes "member" -> loads.
        val roles1 = mutableMapOf<String, String?>("server-1" to null)
        val api1 = RecordingComputersApi()
        api1.respond = { call ->
            if (call == 1) HomeNetworkResponse(code = 403, bodyText = """{"code":"insufficient_role"}""")
            else HomeNetworkResponse(code = 200, bodyText = machinesBody)
        }
        val store1 =
            SharedComputersStore(
                computersApiClient = RaftComputersApiClient(api1),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                serverRole = { id -> roles1[id] },
            )
        store1.ensureComputerPickerForServer("server-1")
        assertEquals(1, api1.calls.size)
        // Role still null: remembered 403 skips repeating non-forced request.
        store1.ensureComputerPickerForServer("server-1")
        assertEquals(1, api1.calls.size)
        // Role updates to member: remembered null-role denial is forgotten and non-forced ensure fetches.
        roles1["server-1"] = "member"
        store1.ensureComputerPickerForServer("server-1")
        assertEquals(2, api1.calls.size)
        assertEquals(SharedComputersLoadStatus.Loaded, store1.state.value.selectComputerServerSlice("server-1").status)

        // Case 2: stale "member" -> server-side demotion 403 -> session catches up to "guest" -> promoted to "member".
        val roles2 = mutableMapOf<String, String?>("server-1" to "member")
        val api2 = RecordingComputersApi()
        api2.respond = { call ->
            if (call == 1) HomeNetworkResponse(code = 403, bodyText = """{"code":"insufficient_role"}""")
            else HomeNetworkResponse(code = 200, bodyText = machinesBody)
        }
        val store2 =
            SharedComputersStore(
                computersApiClient = RaftComputersApiClient(api2),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                serverRole = { id -> roles2[id] },
            )
        store2.ensureComputerPickerForServer("server-1")
        assertEquals(1, api2.calls.size)
        roles2["server-1"] = "guest"
        store2.ensureComputerPickerForServer("server-1")
        assertEquals(1, api2.calls.size)
        roles2["server-1"] = "member"
        store2.ensureComputerPickerForServer("server-1")
        assertEquals(2, api2.calls.size)
        assertEquals(SharedComputersLoadStatus.Loaded, store2.state.value.selectComputerServerSlice("server-1").status)
    }

    @Test
    fun unknownRoleComputersLoadRequestsNormally() = runBlocking {
        // #proj-mobile:#750: unknown role (null / blank) must still request machines normally.
        for (unknownRole in listOf<String?>(null, "", "   ")) {
            val api = RecordingComputersApi()
            val rolesByServer = mapOf("server-1" to unknownRole, "server-2" to "guest")
            val store =
                SharedComputersStore(
                    computersApiClient = RaftComputersApiClient(api),
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    serverRole = { id -> rolesByServer[id] },
                )

            store.ensureComputerPickerForServer("server-1")

            assertEquals(listOf("GET servers/server-1/machines"), api.calls, "role=$unknownRole")
            assertEquals(SharedComputersLoadStatus.Loaded, store.state.value.selectComputerServerSlice("server-1").status)
        }
    }

    @Test
    fun refreshMachinesForSyncSkipsGuestEvictsOnDemotionAndRunsAfterPromotionAndUnknownRole() = runBlocking {
        // #proj-mobile:#750: refreshMachinesForSync skips guests without recording a coalescer
        // fresh window, invalidates prior freshness and evicts stale slices on member -> guest
        // demotion, runs immediately on promotion within coalesceFreshWithin, and runs on unknown role.
        val rolesByServer = mutableMapOf<String, String?>("server-1" to "guest", "server-2" to null)
        val api = RecordingComputersApi()
        val store =
            SharedComputersStore(
                computersApiClient = RaftComputersApiClient(api),
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                serverRole = { id -> rolesByServer[id] },
            )
        val coalescer =
            RaftRecentServerRefreshCoalescer(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            )
        var refreshInvocations = 0
        suspend fun runSyncRefresh(serverId: String, reason: String): Boolean =
            refreshMachinesForSyncIfPermitted(
                serverId = serverId,
                reason = reason,
                coalesceFreshWithin = 25.seconds,
                isGuest = { id -> isGuestServerRole(rolesByServer[id]) },
                coalescer = coalescer,
                logger = {},
                onGuestSkipped = {
                    if (store.hasLoadedOrObservedServer(serverId)) {
                        store.ensureComputerPickerForServer(serverId)
                    }
                },
            ) {
                refreshInvocations += 1
                store.reloadMachinesForSyncSucceeded(serverId)
            }

        assertTrue(runSyncRefresh("server-1", "foreground_reconcile"))
        assertEquals(0, refreshInvocations)
        assertEquals(0, api.calls.size)

        // Immediately promote guest -> member within the 25s coalesce window: must run now.
        rolesByServer["server-1"] = "member"
        assertTrue(runSyncRefresh("server-1", "foreground_reconcile"))
        assertEquals(1, refreshInvocations)
        assertEquals(listOf("GET servers/server-1/machines"), api.calls)
        assertEquals(SharedComputersLoadStatus.Loaded, store.state.value.selectComputerServerSlice("server-1").status)

        // Demote member -> guest within the 25s window: evicts stale slice and invalidates coalescer.
        rolesByServer["server-1"] = "guest"
        assertTrue(runSyncRefresh("server-1", "foreground_reconcile"))
        assertEquals(1, refreshInvocations)
        assertEquals(1, api.calls.size)
        assertFalse(store.state.value.selectComputerServerSlice("server-1").hasSnapshot)
        assertEquals(SharedComputersLoadStatus.Error, store.state.value.selectComputerServerSlice("server-1").status)

        // Re-promote guest -> member immediately (still within 25s of original member load): must run now.
        rolesByServer["server-1"] = "member"
        assertTrue(runSyncRefresh("server-1", "foreground_reconcile"))
        assertEquals(2, refreshInvocations)
        assertEquals(2, api.calls.size)
        assertTrue(store.state.value.selectComputerServerSlice("server-1").hasSnapshot)

        // Unknown role on server-2 runs normally too.
        assertTrue(runSyncRefresh("server-2", "presence_transport_connected"))
        assertEquals(3, refreshInvocations)
        assertEquals(
            listOf("GET servers/server-1/machines", "GET servers/server-1/machines", "GET servers/server-2/machines"),
            api.calls,
        )

        // Throwing isGuest predicate fails open (does not suppress a legitimate refresh).
        assertTrue(
            refreshMachinesForSyncIfPermitted(
                serverId = "server-3",
                reason = "exception_fail_open",
                coalesceFreshWithin = 25.seconds,
                isGuest = { throw IllegalStateException("unreadable session") },
                coalescer = coalescer,
                logger = {},
            ) {
                refreshInvocations += 1
                true
            }
        )
        assertEquals(4, refreshInvocations)
    }

    @Test
    fun computersIdlePrewarmAndServerRoleLookupScopeToRequestedServer() {
        // #proj-mobile:#750: cold-start idle prewarm and serverRoleFor resolve the requested
        // serverId (not selectedServerId) via isGuestServerRole, re-enable after promotion, and
        // allow unknown roles.
        fun twoServerSession(server1Role: String?, server2Role: String?, selectedServerId: String = "server-2"): StoredAuthSession =
            StoredAuthSession(
                user =
                    StoredAuthUser(
                        id = "user-1",
                        email = "user@slock.ai",
                        name = "user",
                        displayName = "User",
                        description = null,
                        avatarUrl = null,
                        emailVerified = true,
                    ),
                accessToken = "tok",
                refreshToken = "ref",
                selectedServerId = selectedServerId,
                selectedServerSlug = "s2",
                servers =
                    listOf(
                        StoredAuthServer(
                            id = "server-1",
                            name = "S1",
                            slug = "s1",
                            ownerId = "owner-1",
                            onboardingAgentId = null,
                            plan = "team",
                            planDowngradedAt = null,
                            role = server1Role,
                            createdAt = "2026-05-06T00:00:00Z",
                        ),
                        StoredAuthServer(
                            id = "server-2",
                            name = "S2",
                            slug = "s2",
                            ownerId = "owner-2",
                            onboardingAgentId = null,
                            plan = "team",
                            planDowngradedAt = null,
                            role = server2Role,
                            createdAt = "2026-05-06T00:00:00Z",
                        ),
                    ),
            )

        for (guestRole in listOf("guest", "GUEST", " guest ")) {
            val session = twoServerSession(server1Role = guestRole, server2Role = "member", selectedServerId = "server-2")
            assertEquals(guestRole, session.serverRoleFor(" server-1 "))
            assertEquals("member", session.serverRoleFor("server-2"))
            assertNull(session.serverRoleFor("   "))
            assertNull(session.serverRoleFor("server-missing"))
            assertTrue(session.threadViewerIsGuest("server-1"), "role=$guestRole")
            assertFalse(session.threadViewerIsGuest("server-2"), "role=$guestRole")
            assertNull(
                appShellComputersPrewarmServerId(
                    readyServerId = "server-1",
                    sessionReady = true,
                    homeContentReady = true,
                    viewerIsGuest = session.threadViewerIsGuest("server-1"),
                ),
                "role=$guestRole",
            )
            assertEquals(
                "server-2",
                appShellComputersPrewarmServerId(
                    readyServerId = "server-2",
                    sessionReady = true,
                    homeContentReady = true,
                    viewerIsGuest = session.threadViewerIsGuest("server-2"),
                ),
                "role=$guestRole",
            )
        }

        // Promoted to member -> admitted.
        val memberSession = twoServerSession(server1Role = "member", server2Role = "guest", selectedServerId = "server-2")
        assertFalse(memberSession.threadViewerIsGuest("server-1"))
        assertEquals(
            "server-1",
            appShellComputersPrewarmServerId(
                readyServerId = "server-1",
                sessionReady = true,
                homeContentReady = true,
                viewerIsGuest = memberSession.threadViewerIsGuest("server-1"),
            ),
        )

        // Unknown role (null / blank) -> admitted.
        for (unknownRole in listOf<String?>(null, "", "   ")) {
            val session = twoServerSession(server1Role = unknownRole, server2Role = "guest", selectedServerId = "server-2")
            assertFalse(session.threadViewerIsGuest("server-1"), "role=$unknownRole")
            assertEquals(
                "server-1",
                appShellComputersPrewarmServerId(
                    readyServerId = "server-1",
                    sessionReady = true,
                    homeContentReady = true,
                    viewerIsGuest = session.threadViewerIsGuest("server-1"),
                ),
                "role=$unknownRole",
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun applyMachineUpgradeRequestUpdatesInPlaceRejectsLateAndSurvivesPrePushInFlightLoad() = runTest {
        val api = ControlledComputersApi()
        val store = controlledStore(api, backgroundScope)

        // 1. Initial load lands with machine-1.
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = machinesBody))
        store.ensureComputerPickerForServer("server-1")

        fun shownUpgrade() =
            store.state.value.selectComputerServerSlice("server-1").machines
                .firstOrNull { it.id == "machine-1" }?.upgradeRequest

        // 2. Drain progress updates land in place before any /machines read.
        for (left in 3 downTo 0) {
            val agents = List(left) { "agent-$it" }
            val changed =
                store.applyMachineUpgradeRequest(
                    serverId = "server-1",
                    machineId = "machine-1",
                    request =
                        SettingsComputerUpgradeRequestSnapshot(
                            id = "new",
                            targetVersion = "1.84.2",
                            requestedAt = "2026-12-30T11:00:00.000Z",
                            state = "pending",
                            phase = "draining",
                            drainingAgentIds = agents,
                        ),
                )
            assertTrue(changed)
            assertEquals(agents, shownUpgrade()?.drainingAgentIds)
        }

        // 3. Earlier request (older requestedAt) is ignored.
        assertFalse(
            store.applyMachineUpgradeRequest(
                serverId = "server-1",
                machineId = "machine-1",
                request =
                    SettingsComputerUpgradeRequestSnapshot(
                        id = "old",
                        targetVersion = "1.84.2",
                        requestedAt = "2026-12-30T10:00:00.000Z",
                        state = "pending",
                        phase = "draining",
                        drainingAgentIds = listOf("agent-9"),
                    ),
            )
        )
        assertEquals("new", shownUpgrade()?.id)

        // 4. An in-flight /machines read (e.g. triggered by clicking Upgrade) starts before the outcome lands.
        val clickRead = api.enqueuePending()
        val clickJob = launch { store.loadSettingsComputersForServer("server-1", force = true) }
        runCurrent()
        assertEquals(2, api.serverIds.size)

        // Settled outcome lands via push while clickRead is still in flight.
        val settled =
            SettingsComputerUpgradeRequestSnapshot(
                id = "new",
                targetVersion = "1.84.2",
                requestedAt = "2026-12-30T11:00:00.000Z",
                state = "failed",
                reason = "download_failed",
            )
        assertTrue(store.applyMachineUpgradeRequest("server-1", "machine-1", settled))
        assertEquals("failed", shownUpgrade()?.state)

        // Late pending progress for the same already-settled request is rejected.
        assertFalse(
            store.applyMachineUpgradeRequest(
                serverId = "server-1",
                machineId = "machine-1",
                request = settled.copy(state = "pending", phase = "installing"),
            )
        )
        assertEquals("failed", shownUpgrade()?.state)

        // Even if the older clickRead finishes with stale pending before a follow-up reload starts,
        // the pushed settled outcome is preserved (never regresses back to pending).
        clickRead.complete(
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machines":[{"id":"machine-1","name":"Maria Laptop","status":"online","runtimes":["codex"],"upgradeRequest":{"id":"new","targetVersion":"1.84.2","requestedAt":"2026-12-30T11:00:00.000Z","state":"pending"}}]}""",
            )
        )
        clickJob.join()
        assertEquals("failed", shownUpgrade()?.state)

        // A subsequent superseding reload after the outcome starts a fresh read and publishes the settled row.
        val clickRead2 = api.enqueuePending()
        val job2 = launch { store.loadSettingsComputersForServer("server-1", force = true) }
        runCurrent()
        val freshRead = api.enqueuePending()
        val reloadJob = launch { store.reloadMachinesForSync("server-1") }
        runCurrent()
        assertEquals(4, api.serverIds.size)
        clickRead2.complete(
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machines":[{"id":"machine-1","name":"Maria Laptop","status":"online","runtimes":["codex"],"upgradeRequest":{"id":"new","targetVersion":"1.84.2","requestedAt":"2026-12-30T11:00:00.000Z","state":"pending"}}]}""",
            )
        )
        freshRead.complete(
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machines":[{"id":"machine-1","name":"Maria Laptop","status":"online","runtimes":["codex"],"upgradeRequest":{"id":"new","targetVersion":"1.84.2","requestedAt":"2026-12-30T11:00:00.000Z","state":"failed","reason":"download_failed"}}]}""",
            )
        )
        job2.join()
        reloadJob.join()
        assertEquals("failed", shownUpgrade()?.state)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun staleSyncMachineRowNeverRegressesPushedUpgradeOutcomeOrSupersedesInFlightReload() = runTest {
        val api = ControlledComputersApi()
        val store = controlledStore(api, backgroundScope)

        api.enqueue(HomeNetworkResponse(code = 200, bodyText = machinesBody))
        store.ensureComputerPickerForServer("server-1")

        val settled =
            SettingsComputerUpgradeRequestSnapshot(
                id = "req-1",
                targetVersion = "1.84.2",
                requestedAt = "2026-12-30T11:00:00.000Z",
                state = "failed",
                reason = "download_failed",
            )
        assertTrue(store.applyMachineUpgradeRequest("server-1", "machine-1", settled))

        // Start an immediate post-outcome /machines reload in flight.
        val freshRead = api.enqueuePending()
        val reloadJob = launch { store.reloadMachinesForSync("server-1") }
        runCurrent()
        assertEquals(2, api.serverIds.size)

        // A stale /api/sync/changes row carrying the older pending state arrives while freshRead is in flight.
        val currentMachine = store.state.value.selectComputerServerSlice("server-1").machines.single()
        val staleSyncRow =
            currentMachine.copy(
                upgradeRequest = settled.copy(state = "pending", reason = null, phase = "installing"),
            )
        assertFalse(
            store.applySyncedMachineRows("server-1", upserts = listOf(staleSyncRow), deletes = emptySet()),
            "stale sync upsert must not regress pushed failed state or trigger a diff",
        )
        assertEquals("failed", store.state.value.selectComputerServerSlice("server-1").machines.single().upgradeRequest?.state)

        // freshRead was NOT superseded by the stale sync row, so its authoritative response lands cleanly.
        freshRead.complete(
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"machines":[{"id":"machine-1","name":"Maria Laptop","status":"online","runtimes":["codex"],"upgradeRequest":{"id":"req-1","targetVersion":"1.84.2","requestedAt":"2026-12-30T11:00:00.000Z","state":"failed","reason":"download_failed"},"remoteUpgradeSupported":false}]}""",
            )
        )
        reloadJob.join()
        val updated = store.state.value.selectComputerServerSlice("server-1").machines.single()
        assertEquals("failed", updated.upgradeRequest?.state)
        assertEquals(false, updated.remoteUpgradeSupported)

        // Empty list clears push-generation tracking without leaving stale entries behind.
        api.enqueue(HomeNetworkResponse(code = 200, bodyText = """{"machines":[]}"""))
        store.reloadMachinesForSync("server-1")
        assertTrue(store.state.value.selectComputerServerSlice("server-1").machines.isEmpty())
    }

    @Test
    fun ownComputerOperationTrackerMatchesOwnRestartUpgradeAndAutoRetry() = runTest {
        var now = 1_000L
        val tracker = OwnComputerOperationTracker(nowMillis = { now }, restartStaleAfterMillis = 60_000L)

        // Restart matched by requestId; another requestId does not consume it.
        val tok = tracker.recordRestartStarted("server-1", "machine-1")
        tracker.recordRestartAccepted("server-1", "machine-1", tok, "req-1")
        assertFalse(tracker.consumeOwnRestart("server-1", "machine-1", "req-other"))
        assertTrue(tracker.consumeOwnRestart("server-1", "machine-1", "req-1"))
        assertFalse(tracker.consumeOwnRestart("server-1", "machine-1", "req-1"))

        // Early restart:done arriving before POST response still matches and late recordRestartAccepted is ignored.
        val earlyTok = tracker.recordRestartStarted("server-1", "machine-1")
        assertTrue(tracker.consumeOwnRestart("server-1", "machine-1", "req-early"))
        tracker.recordRestartAccepted("server-1", "machine-1", earlyTok, "req-early")
        assertFalse(tracker.consumeOwnRestart("server-1", "machine-1", "req-early"))

        // Upgrade matches own settled request and server auto-retry, never pending progress.
        tracker.recordUpgradeAccepted("server-1", "machine-2", "upg-1")
        val pending =
            SettingsComputerUpgradeRequestSnapshot(
                id = "upg-1",
                targetVersion = "1.84.2",
                requestedAt = "2026-12-30T11:00:00.000Z",
                state = "pending",
            )
        assertFalse(tracker.isOwnUpgradeSettled("server-1", "machine-2", pending))
        assertTrue(tracker.isOwnUpgradeSettled("server-1", "machine-2", pending.copy(state = "failed")))
        assertTrue(
            tracker.isOwnUpgradeSettled(
                "server-1",
                "machine-2",
                pending.copy(id = "upg-retry", state = "done", autoRetryOfRequestId = "upg-1"),
            )
        )
        assertFalse(
            tracker.isOwnUpgradeSettled(
                "server-1",
                "machine-2",
                pending.copy(id = "upg-other", state = "done", autoRetryOfRequestId = "upg-someone-else"),
            )
        )

        tracker.clearServer("server-1")
        assertFalse(tracker.isOwnUpgradeSettled("server-1", "machine-2", pending.copy(state = "done")))
    }

    private fun store(api: RecordingComputersApi): SharedComputersStore =
        SharedComputersStore(
            computersApiClient = RaftComputersApiClient(api),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        )

    private fun controlledStore(
        api: ControlledComputersApi,
        scope: CoroutineScope
    ): SharedComputersStore =
        SharedComputersStore(
            computersApiClient = RaftComputersApiClient(api),
            scope = scope
        )

    private class RecordingComputersApi : RaftComputersApi {
        val calls: MutableList<String> = mutableListOf()
        var callCount: Int = 0
        var respond: (Int) -> HomeNetworkResponse = { HomeNetworkResponse(code = 200, bodyText = machinesBody) }

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse {
            callCount += 1
            calls += "GET servers/${serverId.value}/machines"
            return respond(callCount)
        }

        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse = error("unused")
    }

    private class ControlledComputersApi : RaftComputersApi {
        val serverIds = mutableListOf<String>()
        val priorities = mutableListOf<DataRequestPriority>()
        private val responses = ArrayDeque<CompletableDeferred<HomeNetworkResponse>>()

        fun enqueue(response: HomeNetworkResponse) {
            responses += CompletableDeferred(response)
        }

        fun enqueuePending(): CompletableDeferred<HomeNetworkResponse> =
            CompletableDeferred<HomeNetworkResponse>().also { responses += it }

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse =
            machines(serverId, DataRequestPriority.Visible)

        override suspend fun machines(
            serverId: ServerId,
            priority: DataRequestPriority
        ): HomeNetworkResponse {
            serverIds += serverId.value
            priorities += priority
            return responses.removeFirst().await()
        }

        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse = error("unused")
    }
}

private const val machinesBody: String =
    """{"machines":[{"id":"machine-1","name":"Maria Laptop","status":"online","statusVersion":7,"apiKeyPrefix":"sk_machine_abc","runtimes":["claude","codex"],"daemonVersion":"0.53.0","hostname":"maria.local","os":"darwin","lastHeartbeat":"2026-06-14T02:00:00.000Z","createdAt":"2026-05-01T00:00:00.000Z"}],"latestDaemonVersion":"0.53.0"}"""

private fun machinesBodyFor(machineId: String, machineName: String): String =
    machinesBodyWithStatus(machineId, machineName, "online")

private fun machinesBodyWithStatus(machineId: String, machineName: String, status: String): String =
    """{"machines":[{"id":"$machineId","name":"$machineName","status":"$status","runtimes":["codex"]}]}"""

/** One `machines` item of `GET /api/servers/:id/machines` as a sync `machine` row carries it. */
private fun syncMachineRow(id: String, name: String, status: String): kotlinx.serialization.json.JsonObject =
    kotlinx.serialization.json.Json.parseToJsonElement(
        """{"id":"$id","name":"$name","status":"$status","runtimes":["codex"],"agentCount":1}"""
    ) as kotlinx.serialization.json.JsonObject
