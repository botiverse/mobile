package build.raft.app

import build.raft.app.data.ComputerRuntimeRescanResult
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.RaftComputersNetworkApi
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.SettingsComputerRuntimeDetection
import build.raft.app.data.SettingsComputerRuntimeDetectionStatus
import build.raft.app.data.SharedComputersOwner
import build.raft.app.data.SharedComputersServerSlice
import build.raft.app.data.SharedComputersState
import build.raft.app.data.SharedCreateAgentFormStore
import build.raft.app.data.canRescanComputerRuntimes
import build.raft.app.data.isComputerRuntimeRescanController
import build.raft.app.data.runtimeform.v2.CODEX_V3_EDIT_JSON
import build.raft.app.data.runtimeform.v2.GEMINI_V2_EDIT_JSON
import build.raft.app.data.runtimeform.v2.parseRuntimeFormV2
import build.raft.app.data.selectComputerPickerSlice
import build.raft.app.model.ServerId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Runtime rescan on the Computer page and the agent forms' runtime field (web slock #18922):
 * the request, who is offered it, the wait for the Computer's answer (and the older Computer that
 * never answers), and when the model list is asked again with `refresh=1`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RuntimeRescanTest {
    private class RecordingNetworkClient(private val respond: (String) -> HomeNetworkResponse) : RaftNetworkClient {
        val requests = mutableListOf<String>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            requests += "$method $path server=${serverIdOverride?.value}"
            return respond(path)
        }
    }

    private val detectionComplete =
        SettingsComputerRuntimeDetection(status = SettingsComputerRuntimeDetectionStatus.Complete, updatedAtMs = 100L)

    // --- The request -------------------------------------------------------------------------------

    @Test
    fun formStoreRescanPostsToTheRescanRouteAndMapsTheAnswer() = runTest {
        val codes = ArrayDeque(listOf(200, 403, 409, 500))
        val network = RecordingNetworkClient { HomeNetworkResponse(code = codes.removeFirst(), bodyText = """{"requested":true}""") }
        val store =
            SharedCreateAgentFormStore(
                computersApiClient = RaftComputersApiClient(RaftComputersNetworkApi(network)),
                scope = this,
            )

        assertEquals(ComputerRuntimeRescanResult.Accepted, store.rescanMachineRuntimes(" server-1 ", " m-1 "))
        assertEquals(ComputerRuntimeRescanResult.Forbidden, store.rescanMachineRuntimes("server-1", "m-1"))
        assertEquals(ComputerRuntimeRescanResult.Offline, store.rescanMachineRuntimes("server-1", "m-1"))
        assertEquals(ComputerRuntimeRescanResult.Failed, store.rescanMachineRuntimes("server-1", "m-1"))
        assertEquals(List(4) { "POST servers/server-1/machines/m-1/runtimes/rescan server=server-1" }, network.requests)

        // Nothing to ask without a server or a Computer.
        assertEquals(ComputerRuntimeRescanResult.NotSent, store.rescanMachineRuntimes("", "m-1"))
        assertEquals(ComputerRuntimeRescanResult.NotSent, store.rescanMachineRuntimes("server-1", " "))
        assertEquals(4, network.requests.size)
        assertEquals(null, store.runtimeRescanRequest(" "))
        assertNotNull(store.runtimeRescanRequest("server-1"))
    }

    @Test
    fun formStoreReadsEditMachinesPerServerAndFailsClosed() = runTest {
        val api = RaftComputersApiClient(RaftComputersNetworkApi(RecordingNetworkClient { HomeNetworkResponse(code = 200, bodyText = null) }))
        val store =
            SharedCreateAgentFormStore(
                computersApiClient = api,
                scope = this,
                canEditMachinesProvider = { serverId ->
                    if (serverId.value == "boom") error("no session")
                    serverId.value == "server-admin"
                },
            )
        assertTrue(store.canEditMachines("server-admin"))
        assertFalse(store.canEditMachines("server-member"))
        assertFalse(store.canEditMachines(" "))
        assertFalse(store.canEditMachines("boom"))
        assertFalse(SharedCreateAgentFormStore(computersApiClient = api, scope = this).canEditMachines("server-admin"), "no provider: nobody by role")
    }

    // --- Who is offered it ---------------------------------------------------------------------------

    @Test
    fun rescanGateIsOnlineAndControllerOrEditMachines() {
        assertTrue(canRescanComputerRuntimes(online = true, canEditMachines = true, controller = false))
        assertTrue(canRescanComputerRuntimes(online = true, canEditMachines = false, controller = true))
        assertFalse(canRescanComputerRuntimes(online = true, canEditMachines = false, controller = false))
        assertFalse(canRescanComputerRuntimes(online = false, canEditMachines = true, controller = true), "never on an offline Computer")

        assertTrue(isComputerRuntimeRescanController(controlledByCurrentUser = true, attachedByCurrentUser = false, creatorId = null, currentUserId = "u1"))
        assertTrue(isComputerRuntimeRescanController(controlledByCurrentUser = null, attachedByCurrentUser = true, creatorId = null, currentUserId = "u1"))
        assertTrue(isComputerRuntimeRescanController(controlledByCurrentUser = false, attachedByCurrentUser = false, creatorId = " u1 ", currentUserId = "u1"))
        assertFalse(isComputerRuntimeRescanController(controlledByCurrentUser = false, attachedByCurrentUser = false, creatorId = "u2", currentUserId = "u1"))
        assertFalse(isComputerRuntimeRescanController(controlledByCurrentUser = null, attachedByCurrentUser = false, creatorId = null, currentUserId = null))
        assertFalse(isComputerRuntimeRescanController(controlledByCurrentUser = null, attachedByCurrentUser = false, creatorId = "", currentUserId = " "))
    }

    @Test
    fun pickerOptionsCarryDetectionAndControllerFactsToTheRuntimeField() {
        fun summary(id: String, status: ComputerStatus, detection: SettingsComputerRuntimeDetection?, controlled: Boolean?) =
            ComputerSummary(
                id = id,
                name = id,
                status = status,
                statusVersion = 1L,
                apiKeyPrefix = null,
                runtimes = listOf("codex"),
                daemonVersion = null,
                computerVersion = "1.0.60",
                isComputer = true,
                hostname = null,
                os = null,
                description = null,
                lastHeartbeat = null,
                createdAt = null,
                runtimeDetection = detection,
                controlledByCurrentUser = controlled,
            )
        val state =
            SharedComputersState(
                owner = SharedComputersOwner("env", "u1", "gen"),
                serverSlices =
                    mapOf(
                        "server-1" to
                            SharedComputersServerSlice(
                                machines =
                                    listOf(
                                        summary("mine", ComputerStatus.Online, detectionComplete, controlled = true),
                                        summary("theirs", ComputerStatus.Online, null, controlled = false),
                                        summary("away", ComputerStatus.Offline, detectionComplete, controlled = true),
                                    ),
                                hasSnapshot = true,
                            ),
                    ),
            )
        val byId = state.selectComputerPickerSlice("server-1").machines.associateBy { it.id }

        val mine = byId.getValue("mine").runtimeRescanMachine(currentUserId = "u1")
        assertEquals(RuntimeRescanMachine("mine", online = true, runtimeDetection = detectionComplete, controller = true), mine)
        val theirs = byId.getValue("theirs").runtimeRescanMachine(currentUserId = "u1")
        assertEquals(RuntimeRescanMachine("theirs", online = true, runtimeDetection = null, controller = false), theirs)
        assertFalse(byId.getValue("away").runtimeRescanMachine(currentUserId = "u1").online)
    }

    // --- The wait for the Computer's answer ----------------------------------------------------------

    @Test
    fun anOlderComputerThatNeverReportsDetectionEndsTheWaitAsDone() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        try {
            var calls = 0
            val controller =
                ComputerRuntimeRescanController(scope = scope, request = { calls += 1; ComputerRuntimeRescanResult.Accepted })
            controller.answers = false
            controller.updateAnswerKey(computerRuntimeDetectionAnswerKey(null))

            controller.rescan()
            runCurrent()
            assertEquals(ComputerRuntimeRescanState.Running, controller.state)
            advanceTimeBy(COMPUTER_RUNTIME_RESCAN_NO_RESULT_MILLIS - 1)
            runCurrent()
            assertEquals(ComputerRuntimeRescanState.Running, controller.state)
            advanceTimeBy(1L)
            runCurrent()
            assertEquals(ComputerRuntimeRescanState.Idle, controller.state, "no answer can come: done, not a failure")
            assertEquals(1, calls)

            // A Computer that reports detection but stays silent still fails as NoResult.
            controller.answers = true
            controller.rescan()
            runCurrent()
            advanceTimeBy(COMPUTER_RUNTIME_RESCAN_NO_RESULT_MILLIS)
            runCurrent()
            assertEquals(ComputerRuntimeRescanState.Failed(ComputerRuntimeRescanError.NoResult), controller.state)
            controller.dispose()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun computerPageAnswerKeyFollowsDetectionAndOnlineStatus() {
        val online = computerRuntimeRescanPageAnswerKey(detectionComplete, online = true, statusVersion = 4L)
        assertEquals(online, computerRuntimeRescanPageAnswerKey(detectionComplete.copy(), online = true, statusVersion = 4L), "a refetch of the same data is no answer")
        assertNotEquals(online, computerRuntimeRescanPageAnswerKey(detectionComplete.copy(updatedAtMs = 200L), online = true, statusVersion = 4L))
        assertNotEquals(online, computerRuntimeRescanPageAnswerKey(detectionComplete, online = false, statusVersion = 5L), "going offline ends a rescan")
        assertNotEquals(
            computerRuntimeRescanPageAnswerKey(null, online = true, statusVersion = 4L),
            computerRuntimeRescanPageAnswerKey(null, online = true, statusVersion = 6L),
            "an older Computer's reconnect ends a rescan",
        )
    }

    @Test
    fun rescanStandsBesideDetectedRuntimesOnlyWhileTheDetectionLineIsNotShowing() {
        val idle = ComputerRuntimeRescanState.Idle
        val running = ComputerRuntimeRescanState.Running
        val failed = ComputerRuntimeRescanState.Failed(ComputerRuntimeRescanError.NoResult)
        val pending = detectionComplete.copy(status = SettingsComputerRuntimeDetectionStatus.Pending)
        val incomplete = detectionComplete.copy(status = SettingsComputerRuntimeDetectionStatus.Incomplete)

        assertTrue(computerRuntimeRescanShown(online = true, canRescan = true, detection = detectionComplete, rescanState = idle))
        assertTrue(computerRuntimeRescanShown(online = true, canRescan = true, detection = null, rescanState = idle), "an older Computer too")
        assertFalse(computerRuntimeRescanShown(online = false, canRescan = true, detection = detectionComplete, rescanState = idle))
        assertFalse(computerRuntimeRescanShown(online = true, canRescan = false, detection = detectionComplete, rescanState = idle))
        assertFalse(computerRuntimeRescanShown(online = true, canRescan = true, detection = detectionComplete, rescanState = null), "no request wired")
        // The detection line takes over: detecting, incomplete (its Retry), or a failed rescan.
        assertFalse(computerRuntimeRescanShown(online = true, canRescan = true, detection = detectionComplete, rescanState = running))
        assertFalse(computerRuntimeRescanShown(online = true, canRescan = true, detection = pending, rescanState = idle))
        assertFalse(computerRuntimeRescanShown(online = true, canRescan = true, detection = incomplete, rescanState = idle))
        assertFalse(computerRuntimeRescanShown(online = true, canRescan = true, detection = detectionComplete, rescanState = failed))

        assertTrue(computerRuntimeDetectionLineShown(online = true, detection = detectionComplete, rescanState = running))
        assertFalse(computerRuntimeDetectionLineShown(online = true, detection = detectionComplete, rescanState = idle))
        assertFalse(computerRuntimeDetectionLineShown(online = false, detection = incomplete, rescanState = failed))
    }

    // --- The model list after the answer -------------------------------------------------------------

    @Test
    fun modelSourcesAreTheSourcesOfTheModelField() {
        assertEquals(listOf("model"), runtimeFormV2ModelSourceIds(assertNotNull(parseRuntimeFormV2(CODEX_V3_EDIT_JSON))))
        assertEquals(listOf("model"), runtimeFormV2ModelSourceIds(assertNotNull(parseRuntimeFormV2(GEMINI_V2_EDIT_JSON))))
    }

    @Test
    fun modelRefreshWaitsForTheAnswerAndTheFormThenSendsOnce() {
        val form = assertNotNull(parseRuntimeFormV2(CODEX_V3_EDIT_JSON))
        val send = RuntimeFieldRescanModelReload.Send(listOf("model"))

        assertEquals(RuntimeFieldRescanModelReload.Wait, runtimeFieldRescanModelReload(rescanning = true, refused = false, form = form, canRefresh = true, refreshing = emptySet()))
        assertEquals(RuntimeFieldRescanModelReload.Drop, runtimeFieldRescanModelReload(rescanning = false, refused = true, form = form, canRefresh = true, refreshing = emptySet()))
        assertEquals(RuntimeFieldRescanModelReload.Wait, runtimeFieldRescanModelReload(rescanning = false, refused = false, form = null, canRefresh = true, refreshing = emptySet()), "the form not in yet")
        assertEquals(RuntimeFieldRescanModelReload.Wait, runtimeFieldRescanModelReload(rescanning = false, refused = false, form = form, canRefresh = false, refreshing = emptySet()))
        assertEquals(
            RuntimeFieldRescanModelReload.Wait,
            runtimeFieldRescanModelReload(rescanning = false, refused = false, form = form, canRefresh = true, refreshing = setOf("model")),
            "a model list already on its way would skip the refresh",
        )
        assertEquals(send, runtimeFieldRescanModelReload(rescanning = false, refused = false, form = form, canRefresh = true, refreshing = setOf("speed")))
        assertEquals(send, runtimeFieldRescanModelReload(rescanning = false, refused = false, form = form, canRefresh = true, refreshing = emptySet()))
    }
}
