package build.raft.app.data

import build.raft.app.RaftComputerCommandPlatform
import build.raft.app.raftComputerCommands
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Add Computer's pairing, step by step (web botiverse/slock b6d12b319 `useComputerPairing.ts`,
 * #17472 for "already attached"): the wire shapes of `routes/computerPairings.ts`, and what each
 * status, refusal and event does to the sheet.
 */
class AddComputerPairingTest {
    private val server = DeviceLoginServer("server-1", "slock", "Slock Community")
    private val pairing = ComputerPairing(PAIRING_ID, PAIRING_REF)
    private val waiting = AddComputerDialogState(step = AddComputerStep.Waiting, pairing = AddComputerPairingState(current = pairing))

    @Test
    fun createAndStatusAnswersParseAsTheServerSendsThem() {
        assertEquals(pairing, parseComputerPairingCreated(CREATED))
        assertNull(parseComputerPairingCreated("""{"pairingRef":"row"}"""), "no id: no pairing")

        val requested = assertNotNull(parseComputerPairingStatus(requestedStatus()))
        assertEquals(ComputerPairingPhase.Requested, requested.phase)
        val request = assertNotNull(requested.request)
        assertEquals("VSWA-7M58", request.userCode)
        assertEquals("ticket-1", request.approvalTicket)
        assertEquals("203.0.113.7", request.requesterIp)
        assertEquals(DeviceLoginGrantKind.ComputerAttach, request.grant?.kind)
        assertEquals("mac-mini", request.grant?.machineName)
        assertEquals(emptyList(), request.grant?.servers, "the pairing's server is the pick: status lists none")

        val attached = assertNotNull(parseComputerPairingStatus(statusBody("already_attached", machine = """{"id":"machine-1","name":"mac-mini"}""")))
        assertEquals(ComputerPairingMachine("machine-1", "mac-mini"), attached.machine)
        assertEquals(ComputerPairingPhase.Unknown, parseComputerPairingStatus(statusBody("paused"))?.phase)
        assertNull(parseComputerPairingStatus("""{"state":"waiting"}"""))
        // No name: the web's unnamed words, never the machine's id in its place.
        val unnamed = assertNotNull(parseComputerPairingStatus(statusBody("already_attached", machine = """{"id":"machine-1","name":"  "}""")))
        assertEquals(ComputerPairingMachine("machine-1", null), unnamed.machine)
    }

    @Test
    fun bodiesCarryTheIdOnlyInTheBodyAndDenyWithoutATicket() {
        assertEquals("""{"channel":"main"}""", buildComputerPairingCreateBody(computerPairingInstallChannel("production")))
        assertEquals("""{"channel":"alpha"}""", buildComputerPairingCreateBody(computerPairingInstallChannel("staging")))
        assertEquals("servers/server-1/computer-pairings", computerPairingCreatePath("server-1"))
        assertEquals("""{"pairingId":"$PAIRING_ID","approve":true,"approvalTicket":"ticket-1"}""", buildComputerPairingApproveBody(PAIRING_ID, true, "ticket-1"))
        assertEquals("""{"pairingId":"$PAIRING_ID","approve":false}""", buildComputerPairingApproveBody(PAIRING_ID, false, "ticket-1"))
        assertFalse(pairing.toString().contains(PAIRING_ID), "the id never prints")
    }

    @Test
    fun onlyTheOnePasteMacLinuxCommandCarriesThePairing() {
        val production = SettingsComputerCommandContext(serverSlug = "slock", deploymentEnv = "production")
        val commands = assertNotNull(raftComputerCommands(production, RaftComputerCommandPlatform.MacLinux, pairingId = PAIRING_ID))
        assertEquals(
            "curl -fsSL https://cdn.raft.build/computer/install.sh | sh -s -- --setup /slock --pair=$PAIRING_ID",
            commands.installAndSetup,
        )
        assertFalse(commands.setup.contains("--pair"), "an older installed raft-computer refuses it")
        val windows = assertNotNull(raftComputerCommands(production, RaftComputerCommandPlatform.Windows, pairingId = PAIRING_ID))
        assertNull(windows.installAndSetup)
        assertFalse(windows.setup.contains("--pair") || windows.install.contains("--pair"))
        val staging = assertNotNull(raftComputerCommands(production.copy(deploymentEnv = "staging"), pairingId = PAIRING_ID))
        assertFalse(staging.toString().contains("--pair"), "isolated test deployments have no one-paste form")
        assertEquals(
            "curl -fsSL https://cdn.raft.build/computer/install.sh | sh -s -- --setup /slock",
            raftComputerCommands(production)?.installAndSetup,
            "no pairing: today's command",
        )
    }

    @Test
    fun theCommandCarriesThePairingOnlyWhileTheSheetShowsIt() {
        assertEquals(PAIRING_ID, waiting.commandPairingId)
        assertTrue(waiting.pairingLive)
        assertNull(waiting.copy(step = AddComputerStep.Connected).commandPairingId)
        assertNull(waiting.copy(pairing = waiting.pairing.copy(done = true)).commandPairingId)
        assertFalse(AddComputerDialogState(step = AddComputerStep.Type).pairingLive)
    }

    @Test
    fun aRequestedPairingShowsTheConfirmScreenForThisServerWithNoCodeTyped() {
        val update = waiting.computerPairingStatusApplied(pairing, requested(), server)

        assertFalse(update.replace)
        val confirm = assertIs<AddComputerCodeStep.Confirm>(update.dialog.code.step)
        assertEquals(PAIRING_REF, confirm.pairingRef)
        assertEquals(server, confirm.target, "the server this sheet is for, the only one the pairing approves for")
        assertEquals(listOf(server), confirm.request.grant?.servers)
        assertEquals("mac-mini", confirm.request.grant?.machineName)
    }

    @Test
    fun aCodeBeingReviewedKeepsItsScreen() {
        val typed = deviceCodeRequest(DEVICE_CODE_ATTACH_GRANT)
        val reviewing = waiting.copy(code = AddComputerCodeState(open = true, code = "abcd", step = AddComputerCodeStep.Confirm(typed, server)))
        assertEquals(reviewing, reviewing.computerPairingStatusApplied(pairing, requested(), server).dialog)

        val describing = waiting.copy(code = AddComputerCodeState(open = true, code = "abcd", submitting = AddComputerCodeSubmitting.Describe))
        assertEquals(describing, describing.computerPairingStatusApplied(pairing, requested(), server).dialog)

        // After a denial the sheet is idle again: the request shows.
        val denied = waiting.copy(code = AddComputerCodeState(step = AddComputerCodeStep.Denied("Slock Community")))
        assertIs<AddComputerCodeStep.Confirm>(denied.computerPairingStatusApplied(pairing, requested(), server).dialog.code.step)
    }

    @Test
    fun aCommandUsedMoreThanOnceDropsTheApproveSaysWhyAndMakesANewCommand() {
        val showing = waiting.computerPairingStatusApplied(pairing, requested(), server).dialog

        val update = showing.computerPairingStatusApplied(pairing, status(ComputerPairingPhase.Conflict), server)

        assertTrue(update.replace)
        assertEquals(AddComputerCodeStep.Enter, update.dialog.code.step)
        assertTrue(update.dialog.showsPairingConflict)
        // The realtime `voided {reason: conflict}` does the same.
        assertEquals(update, showing.computerPairingVoidedByConflict(PAIRING_REF))
        // The next request clears the notice.
        val next = ComputerPairing("pair_second", "pairing-row-2")
        val renewed = update.dialog.withComputerPairing(next, server).computerPairingStatusApplied(next, requested(), server).dialog
        assertFalse(renewed.showsPairingConflict)
    }

    @Test
    fun anExpiredVoidedOrDeniedPairingIsQuietlyReplaced() {
        listOf(ComputerPairingPhase.Expired, ComputerPairingPhase.Voided, ComputerPairingPhase.Denied, ComputerPairingPhase.Unknown).forEach { phase ->
            val showing = waiting.computerPairingStatusApplied(pairing, requested(), server).dialog
            val update = showing.computerPairingStatusApplied(pairing, status(phase), server)
            assertTrue(update.replace, "$phase")
            assertEquals(AddComputerCodeStep.Enter, update.dialog.code.step, "$phase")
            assertFalse(update.dialog.showsPairingConflict, "$phase: no notice")
        }
        assertEquals(AddComputerPairingUpdate(waiting), waiting.computerPairingStatusApplied(pairing, status(ComputerPairingPhase.Waiting), server))
    }

    @Test
    fun approvedEndsThePairingAndTheCommandGoesBackToTodays() {
        val update = waiting.computerPairingStatusApplied(pairing, status(ComputerPairingPhase.Approved), server)
        assertFalse(update.replace)
        assertTrue(update.dialog.pairing.done)
        assertNull(update.dialog.commandPairingId)
    }

    @Test
    fun alreadyAttachedFinishesTheSheetWithTheMachineOrWithoutIt() {
        val machine = ComputerPairingMachine("machine-1", "mac-mini")
        val update = waiting.computerPairingStatusApplied(pairing, status(ComputerPairingPhase.AlreadyAttached, machine = machine), server)
        assertEquals(AddComputerAlreadyAttached(machine), update.dialog.alreadyAttached)
        assertFalse(update.dialog.pairingLive, "nothing more to wait for")

        val gone = waiting.computerPairingStatusApplied(pairing, status(ComputerPairingPhase.AlreadyAttached), server).dialog
        assertEquals(AddComputerAlreadyAttached(null), gone.alreadyAttached)
    }

    @Test
    fun anAnswerForAnEarlierPairingChangesNothing() {
        val earlier = ComputerPairing("pair_old", "pairing-row-0")
        assertEquals(AddComputerPairingUpdate(waiting), waiting.computerPairingStatusApplied(earlier, status(ComputerPairingPhase.Conflict), server))
        assertEquals(AddComputerPairingUpdate(waiting), waiting.computerPairingRefused(earlier, COMPUTER_PAIRING_ENDED))
        assertEquals(waiting, waiting.withoutComputerPairing(earlier))
        assertNull(waiting.withoutComputerPairing(pairing).pairing.current)
    }

    @Test
    fun aRefusedRenewOrReadEndsThePairingOnlyForThePairingsOwnReasons() {
        assertTrue(waiting.computerPairingRefused(pairing, COMPUTER_PAIRING_CONFLICT).dialog.showsPairingConflict)
        assertTrue(waiting.computerPairingRefused(pairing, COMPUTER_PAIRING_ENDED).replace)
        assertTrue(waiting.computerPairingRefused(pairing, COMPUTER_PAIRING_NOT_FOUND).replace)
        // Its confirm screen goes with it: Approve/Deny can't go through an ended pairing.
        val showing = waiting.computerPairingStatusApplied(pairing, requested(), server).dialog
        listOf(COMPUTER_PAIRING_ENDED, COMPUTER_PAIRING_NOT_FOUND).forEach { code ->
            val ended = showing.computerPairingRefused(pairing, code)
            assertTrue(ended.replace, code)
            assertEquals(AddComputerCodeStep.Enter, ended.dialog.code.step, code)
        }
        assertEquals(AddComputerPairingUpdate(waiting), waiting.computerPairingRefused(pairing, null), "offline: kept, tried again")
    }

    @Test
    fun anApproveRefusedForThePairingSaysItByTheNoticeOrANewCommandNotTheFieldsWords() {
        val showing = waiting.computerPairingStatusApplied(pairing, requested(), server).dialog
        val confirm = assertIs<AddComputerCodeStep.Confirm>(showing.code.step)
        val refused =
            DataResult.Error(ScreenError("http_409", retryable = false, serverCode = COMPUTER_PAIRING_CONFLICT, serverMessage = "Make a new one."))
        val back = showing.copy(code = showing.code.resolved(refused, approve = true, confirm.request, server))
        assertNotNull(back.code.error)

        val conflict = back.computerPairingApprovalRefused(PAIRING_REF, COMPUTER_PAIRING_CONFLICT)
        assertTrue(conflict.replace)
        assertNull(conflict.dialog.code.error)
        assertTrue(conflict.dialog.showsPairingConflict)

        val ended = back.computerPairingApprovalRefused(PAIRING_REF, COMPUTER_PAIRING_ENDED)
        assertTrue(ended.replace)
        assertFalse(ended.dialog.showsPairingConflict)
        assertNull(ended.dialog.code.error)

        // Anything else keeps the field's words (shown with the field closed).
        assertEquals(AddComputerPairingUpdate(back), back.computerPairingApprovalRefused(PAIRING_REF, "already_resolved"))
    }

    @Test
    fun aConfirmScreenWhosePairingIsNoLongerTheSheetsGoes() {
        val showing = waiting.computerPairingStatusApplied(pairing, requested(), server).dialog
        assertEquals(showing, showing.withoutStalePairingReview(PAIRING_REF), "still the sheet's pairing: kept")
        val replaced = showing.copy(pairing = showing.pairing.copy(current = ComputerPairing("pair_second", "pairing-row-2")))
        assertEquals(AddComputerCodeStep.Enter, replaced.withoutStalePairingReview(PAIRING_REF).code.step)
        val gone = showing.withoutComputerPairing(pairing)
        assertEquals(AddComputerCodeStep.Enter, gone.withoutStalePairingReview(PAIRING_REF).code.step)
    }

    @Test
    fun aPairedRefusalIsMarkedSoItShowsWithTheFieldClosedATypedOneIsNot() {
        val confirm = assertIs<AddComputerCodeStep.Confirm>(waiting.computerPairingStatusApplied(pairing, requested(), server).dialog.code.step)
        val refused = DataResult.Error(ScreenError("http_409", retryable = false, serverCode = "already_resolved"))
        val code = AddComputerCodeState(step = confirm)
        assertTrue(assertNotNull(code.resolved(refused, approve = true, confirm.request, server, paired = true).error).paired)
        assertFalse(assertNotNull(code.resolved(refused, approve = true, confirm.request, server).error).paired)
    }

    private fun requested(): ComputerPairingStatus = assertNotNull(parseComputerPairingStatus(requestedStatus()))

    private fun status(phase: ComputerPairingPhase, machine: ComputerPairingMachine? = null) = ComputerPairingStatus(PAIRING_REF, phase, machine = machine)
}

internal const val PAIRING_ID = "pair_Q2xhdWRlLXBhaXJpbmctaWQtZXhhbXBsZQ"
internal const val PAIRING_REF = "7a1e3c52-1f0e-4c1b-9d55-6b0b6d1f2c11"
internal const val CREATED =
    """{"pairingId":"$PAIRING_ID","pairingRef":"$PAIRING_REF","serverId":"server-1","expiresAt":"2026-12-09T10:10:00.000Z"}"""

/** status's 200 (routes/computerPairings.ts). */
internal fun statusBody(state: String, request: String? = null, machine: String? = null, ref: String = PAIRING_REF): String =
    "{\"pairingRef\":\"$ref\",\"serverId\":\"server-1\",\"state\":\"$state\",\"expiresAt\":\"2026-12-09T10:10:00.000Z\"" +
        request?.let { ",\"request\":$it" }.orEmpty() + machine?.let { ",\"machine\":$it" }.orEmpty() + "}"

/** A request linked to the pairing: describe's fields, a grant without servers. */
internal fun requestedStatus(ref: String = PAIRING_REF): String =
    statusBody(
        "requested",
        request =
            deviceCodeDescribeBody(
                grant = """{"kind":"computer_attach","machineName":"mac-mini","hostname":"mac-mini.lan","os":"Linux x64"}""",
            ),
        ref = ref,
    )
