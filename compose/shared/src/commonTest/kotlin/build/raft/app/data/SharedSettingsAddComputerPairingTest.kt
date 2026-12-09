package build.raft.app.data

import build.raft.app.model.ComputerPairingChangeKind
import build.raft.app.model.ComputerPairingChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Add Computer's pairing end to end through the settings store, the real repository and a scripted
 * network (web botiverse/slock b6d12b319 `tests/computerAddPairing.behavior.test.tsx`, case for
 * case). Bodies are the server's, `packages/server/src/routes/computerPairings.ts`.
 */
class SharedSettingsAddComputerPairingTest {
    private val createPath = computerPairingCreatePath("server-1")
    private val approved = """{"ok":true,"action":"approved"}"""

    @Test
    fun theSheetPairsForItsServerAndChannelAndTheOnePasteCommandCarriesIt() = runTest {
        val network = scripted { respond("POST", COMPUTER_PAIRING_STATUS_PATH, 200, statusBody("waiting")) }
        val store = openSheet(network)

        val create = network.posts(createPath).single()
        assertEquals(DataRequestPriority.Foreground, create.priority)
        assertEquals("main", create.json().getValue("channel").jsonPrimitive.content)
        assertEquals(PAIRING_ID, store.sheet.commandPairingId)
        assertFalse(network.requests.any { it.path.contains(PAIRING_ID) }, "the id never goes in an address")
    }

    @Test
    fun aRealtimeRequestShowsTheConfirmScreenAndApprovesThroughThePairing() = runTest {
        val network =
            scripted {
                respond("POST", COMPUTER_PAIRING_STATUS_PATH, 200, requestedStatus())
                respond("POST", COMPUTER_PAIRING_APPROVE_PATH, 200, approved)
            }
        val store = openSheet(network)

        // Another pairing's event is not this sheet's.
        event(store, ComputerPairingChangeKind.Requested, ref = "someone-elses")
        assertTrue(network.posts(COMPUTER_PAIRING_STATUS_PATH).isEmpty())
        event(store, ComputerPairingChangeKind.Requested)

        assertEquals(PAIRING_ID, network.posts(COMPUTER_PAIRING_STATUS_PATH).single().json().getValue("pairingId").jsonPrimitive.content)
        val confirm = assertIs<AddComputerCodeStep.Confirm>(store.code.step)
        assertEquals(PAIRING_REF, confirm.pairingRef)
        assertEquals(DeviceLoginServer("server-1", "slock", "Slock Community"), confirm.target)

        store.accept(SharedSettingsIntent.ApproveAddComputerCode)
        runCurrent()

        val approve = network.posts(COMPUTER_PAIRING_APPROVE_PATH).single().json()
        assertEquals(PAIRING_ID, approve.getValue("pairingId").jsonPrimitive.content)
        assertTrue(approve.getValue("approve").jsonPrimitive.boolean)
        assertEquals("ticket-1", approve.getValue("approvalTicket").jsonPrimitive.content)
        assertTrue(network.posts(DEVICE_LOGIN_APPROVE_PATH).isEmpty())
        val done = assertIs<AddComputerCodeStep.Approved>(store.code.step)
        assertEquals(AddComputerCodeOutcome(migrate = false, machineName = "mac-mini", serverName = "Slock Community"), done.outcome)
        assertEquals(AddComputerStep.Waiting, store.sheet.step, "still waiting for the computer to connect")
    }

    @Test
    fun twoStepVerificationThroughThePairingStepsUpThenSendsTheSameApproval() = runTest {
        val network =
            scripted {
                respond("POST", COMPUTER_PAIRING_STATUS_PATH, 200, requestedStatus())
                respond(
                    "POST",
                    COMPUTER_PAIRING_APPROVE_PATH,
                    403,
                    """{"error":"Confirm it's you with your second step before approving this sign-in.","code":"second_factor_step_up_required","methods":["totp"]}""",
                )
                respond("POST", COMPUTER_PAIRING_APPROVE_PATH, 200, approved)
                respond("POST", "auth/second-factor/step-up", 200, """{"verified":true}""")
            }
        val store = openSheet(network)
        event(store, ComputerPairingChangeKind.Requested)
        launch { store.accept(SharedSettingsIntent.ApproveAddComputerCode) }
        runCurrent()
        assertNotNull(store.state.value.secondFactorStepUp, "Verify it's you opens over the sheet")

        store.accept(SharedSettingsIntent.SecondFactorStepUp(SecondFactorStepUpIntent.SwitchMethod(SecondFactorStepUpMethod.Totp)))
        store.accept(SharedSettingsIntent.SecondFactorStepUp(SecondFactorStepUpIntent.InputChanged("123456")))
        store.accept(SharedSettingsIntent.SecondFactorStepUp(SecondFactorStepUpIntent.Submit))
        runCurrent()

        assertIs<AddComputerCodeStep.Approved>(store.code.step)
        val approvals = network.posts(COMPUTER_PAIRING_APPROVE_PATH)
        assertEquals(2, approvals.size)
        assertEquals("""{"pairingId":"$PAIRING_ID","approve":true,"approvalTicket":"ticket-1"}""", approvals.last().bodyText)
    }

    @Test
    fun denyGoesThroughThePairingWithoutATicket() = runTest {
        val network =
            scripted {
                respond("POST", COMPUTER_PAIRING_STATUS_PATH, 200, requestedStatus())
                respond("POST", COMPUTER_PAIRING_APPROVE_PATH, 200, """{"ok":true,"action":"denied"}""")
            }
        val store = openSheet(network)
        event(store, ComputerPairingChangeKind.Requested)
        store.accept(SharedSettingsIntent.DenyAddComputerCode)
        runCurrent()

        assertEquals("""{"pairingId":"$PAIRING_ID","approve":false}""", network.posts(COMPUTER_PAIRING_APPROVE_PATH).single().bodyText)
        assertEquals(AddComputerCodeStep.Denied("Slock Community"), store.code.step)
    }

    @Test
    fun withoutARealtimeEventTheSheetsReadFindsTheRequest() = runTest {
        val network =
            scripted {
                respond("POST", COMPUTER_PAIRING_STATUS_PATH, 200, statusBody("waiting"))
                respond("POST", COMPUTER_PAIRING_STATUS_PATH, 200, requestedStatus())
            }
        val store = openSheet(network)
        store.accept(SharedSettingsIntent.PollAddComputerPairing)
        runCurrent()
        assertEquals(AddComputerCodeStep.Enter, store.code.step)

        store.accept(SharedSettingsIntent.PollAddComputerPairing)
        runCurrent()
        assertIs<AddComputerCodeStep.Confirm>(store.code.step)
    }

    @Test
    fun aCommandUsedMoreThanOnceDropsTheApproveSaysWhyAndShowsANewCommand() = runTest {
        val network =
            scripted {
                respond("POST", COMPUTER_PAIRING_STATUS_PATH, 200, requestedStatus())
                respond("POST", COMPUTER_PAIRING_CANCEL_PATH, 200, """{"ok":true}""")
            }
        network.respond("POST", createPath, 201, """{"pairingId":"pair_second","pairingRef":"pairing-row-2","serverId":"server-1","expiresAt":"x"}""")
        val store = openSheet(network)
        event(store, ComputerPairingChangeKind.Requested)
        assertIs<AddComputerCodeStep.Confirm>(store.code.step)

        event(store, ComputerPairingChangeKind.Voided, reason = "conflict")

        assertEquals(AddComputerCodeStep.Enter, store.code.step, "no approve left on screen")
        assertTrue(store.sheet.showsPairingConflict)
        assertEquals(2, network.posts(createPath).size)
        assertEquals("pair_second", store.sheet.commandPairingId)
        assertEquals(PAIRING_ID, network.posts(COMPUTER_PAIRING_CANCEL_PATH).single().json().getValue("pairingId").jsonPrimitive.content)
    }

    @Test
    fun anApproveRefusedForAConflictShowsTheNoticeAndANewCommand() = runTest {
        val network =
            scripted {
                respond("POST", COMPUTER_PAIRING_STATUS_PATH, 200, requestedStatus())
                respond(
                    "POST",
                    COMPUTER_PAIRING_APPROVE_PATH,
                    409,
                    """{"error":"This setup command may have been seen by someone else: another machine used it too. Make a new one.","code":"computer_pairing_conflict"}""",
                )
            }
        network.respond("POST", createPath, 201, """{"pairingId":"pair_second","pairingRef":"pairing-row-2","serverId":"server-1","expiresAt":"x"}""")
        val store = openSheet(network)
        event(store, ComputerPairingChangeKind.Requested)
        store.accept(SharedSettingsIntent.ApproveAddComputerCode)
        runCurrent()

        assertEquals(AddComputerCodeStep.Enter, store.code.step)
        assertNull(store.code.error, "the notice says it, not the field")
        assertTrue(store.sheet.showsPairingConflict)
        assertEquals("pair_second", store.sheet.commandPairingId)
    }

    @Test
    fun alreadyAttachedFinishesTheSheetAndDoneOpensThatComputer() = runTest {
        val network =
            scripted {
                respond("POST", COMPUTER_PAIRING_STATUS_PATH, 200, statusBody("already_attached", machine = """{"id":"machine-1","name":"mac-mini"}"""))
            }
        val store = openSheet(network)
        event(store, ComputerPairingChangeKind.AlreadyAttached)

        assertEquals(AddComputerAlreadyAttached(ComputerPairingMachine("machine-1", "mac-mini")), store.sheet.alreadyAttached)
        assertNull(store.sheet.commandPairingId, "no command left to run")
        assertEquals(1, network.posts(COMPUTER_PAIRING_CANCEL_PATH).size, "the ended pairing is let go")

        store.accept(SharedSettingsIntent.FinishAddComputerAlreadyAttached)
        assertNull(store.state.value.addComputerDialog)
        assertEquals(SharedSettingsEffect.OpenComputer("machine-1"), store.state.value.effect)
    }

    @Test
    fun aRefusedCreateLeavesTodaysCommandAndTheCodeFieldAndIsNotAskedAgain() = runTest {
        listOf(
            403 to """{"error":"You can't add Computers to this server.","code":"computer_pairing_not_allowed"}""",
            429 to """{"error":"Too many Add Computer windows are open.","code":"computer_pairing_limit"}""",
            404 to "",
            409 to """{"error":"Adding a Computer without a code is not available for this install yet.","code":"computer_pairing_unavailable"}""",
        ).forEach { (status, body) ->
            val network = ScriptedAgentControlsNetworkClient().apply {
                respond("GET", "servers/server-1/machines", 200, """{"machines":[]}""")
                respond("POST", createPath, status, body)
            }
            val store = openSheet(network, created = false)
            assertNull(store.sheet.commandPairingId, "$status")
            store.accept(SharedSettingsIntent.PollAddComputerMachineStatus())
            store.accept(SharedSettingsIntent.ToggleAddComputerCode)
            runCurrent()
            assertTrue(store.code.open, "$status: the code field still works")
            assertEquals(1, network.posts(createPath).size, "$status: once per showing of the command")
        }
    }

    @Test
    fun renewedEveryFiveMinutesAndCancelledWhenTheSheetCloses() = runTest {
        val network =
            scripted {
                respond("POST", COMPUTER_PAIRING_RENEW_PATH, 200, """{"expiresAt":"x"}""")
                respond("POST", COMPUTER_PAIRING_CANCEL_PATH, 200, """{"ok":true}""")
            }
        val store = openSheet(network)
        advanceTimeBy(COMPUTER_PAIRING_RENEW_MS + 1)
        runCurrent()
        assertEquals(PAIRING_ID, network.posts(COMPUTER_PAIRING_RENEW_PATH).single().json().getValue("pairingId").jsonPrimitive.content)

        store.accept(SharedSettingsIntent.DismissAddComputerDialog)
        runCurrent()
        assertEquals(PAIRING_ID, network.posts(COMPUTER_PAIRING_CANCEL_PATH).single().json().getValue("pairingId").jsonPrimitive.content)
        advanceTimeBy(COMPUTER_PAIRING_RENEW_MS * 2)
        runCurrent()
        assertEquals(1, network.posts(COMPUTER_PAIRING_RENEW_PATH).size, "no renewal after close")
    }

    @Test
    fun aRenewRefusedAsEndedMakesANewCommandQuietly() = runTest {
        val network =
            scripted {
                respond("POST", COMPUTER_PAIRING_RENEW_PATH, 409, """{"error":"This setup command can no longer be used (expired). Make a new one.","code":"computer_pairing_ended"}""")
            }
        network.respond("POST", createPath, 201, """{"pairingId":"pair_second","pairingRef":"pairing-row-2","serverId":"server-1","expiresAt":"x"}""")
        val store = openSheet(network)
        advanceTimeBy(COMPUTER_PAIRING_RENEW_MS + 1)
        runCurrent()

        assertEquals("pair_second", store.sheet.commandPairingId)
        assertFalse(store.sheet.showsPairingConflict)
    }

    private fun scripted(script: ScriptedAgentControlsNetworkClient.() -> Unit): ScriptedAgentControlsNetworkClient =
        ScriptedAgentControlsNetworkClient().apply {
            respond("GET", "servers/server-1/machines", 200, """{"machines":[]}""")
            respond("POST", createPath, 201, CREATED)
            script()
        }

    /** The Computers page with Add Computer on its command, its pairing made. */
    private suspend fun TestScope.openSheet(network: RaftNetworkClient, created: Boolean = true): SharedSettingsStore {
        val sessionStore = InMemoryRaftAuthSessionStore(settingsStoreSampleSession())
        val store =
            SharedSettingsStore(
                dataSource = SharedSettingsDataSource(sessionStore = sessionStore, settingsRepository = RealSettingsRepository(sessionStore, network)),
                scope = backgroundScope,
            )
        store.accept(SharedSettingsIntent.LoadPageContent(SharedSettingsDestination.Computers))
        store.accept(SharedSettingsIntent.ShowAddComputerDialog)
        store.accept(SharedSettingsIntent.SetAddComputerStep(AddComputerStep.Waiting))
        runCurrent()
        if (created) assertEquals(PAIRING_ID, store.sheet.commandPairingId)
        return store
    }

    private suspend fun TestScope.event(store: SharedSettingsStore, kind: ComputerPairingChangeKind, ref: String = PAIRING_REF, reason: String? = null) {
        store.accept(SharedSettingsIntent.ApplyRealtimeEvent("server-1", ComputerPairingChanged(kind, ref, reason)))
        runCurrent()
    }

    private val SharedSettingsStore.sheet: AddComputerDialogState
        get() = assertNotNull(state.value.addComputerDialog, "Add Computer is open")

    private val SharedSettingsStore.code: AddComputerCodeState
        get() = sheet.code

    private fun ScriptedAgentControlsNetworkClient.posts(path: String? = null): List<AgentControlsRecordedRequest> =
        requests.filter { it.method == "POST" && (path == null || it.path == path) }

    private fun AgentControlsRecordedRequest.json(): JsonObject = Json.parseToJsonElement(assertNotNull(bodyText)).jsonObject
}
