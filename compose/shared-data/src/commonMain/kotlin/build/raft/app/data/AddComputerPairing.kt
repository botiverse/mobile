package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/*
 * Add Computer's pairing (web botiverse/slock b6d12b319, #15622, and #17472 for "already
 * attached": `features/computer/useComputerPairing.ts`; contract docs/contracts/computer-pairing.md).
 * While the sheet shows the command it holds a pairing for its server, and the one-paste mac/Linux
 * command carries `--pair=<id>`. The Computer that runs it starts its ordinary device login, linked
 * to this sheet, which then shows the typed code's confirm screen (AddComputerCode.kt) without a
 * code typed, approved through the pairing. The id only routes a request here; nothing is approved
 * without the person's tap. It lives in the store's memory only.
 *
 * The store (SharedSettingsStore) runs the calls: create on the command, renew every
 * [COMPUTER_PAIRING_RENEW_MS], cancel on close or leaving the command; the sheet reads the status
 * every [COMPUTER_PAIRING_POLL_MS] while it is on screen, and at once on a realtime
 * `computer_pairing:*` event for this pairing. These are the pure steps between those calls.
 */

/** Renew well before the server's 10 minutes run out (web `PAIRING_RENEW_MS`). */
const val COMPUTER_PAIRING_RENEW_MS = 5 * 60_000L

/** The status read when no realtime event came, only while the sheet is on screen (web `PAIRING_POLL_MS`). */
const val COMPUTER_PAIRING_POLL_MS = 10_000L

/** The command ran on a machine already attached to this server (#171); [machine] null when it is gone since. */
data class AddComputerAlreadyAttached(val machine: ComputerPairingMachine?)

/**
 * The sheet's pairing. [current]: the one the command carries (null: none, the command goes
 * without `--pair`); [conflict]: the last one was voided because its command was used more than
 * once; [done]: nothing more to pair (its request was approved, or [alreadyAttached]); [server]:
 * the server [current] was made for, the only one its confirm screen approves for (a server
 * switch after it was made doesn't change it).
 */
data class AddComputerPairingState(
    val current: ComputerPairing? = null,
    val server: DeviceLoginServer? = null,
    val conflict: Boolean = false,
    val done: Boolean = false,
    val alreadyAttached: AddComputerAlreadyAttached? = null,
)

/** [dialog] after a step; [replace]: drop the current pairing and make a new one (a new command). */
data class AddComputerPairingUpdate(val dialog: AddComputerDialogState, val replace: Boolean = false)

/** The sheet holds a pairing while it shows the command (web `live`). */
val AddComputerDialogState.pairingLive: Boolean
    get() = step == AddComputerStep.Waiting && !pairing.done

/** The id the one-paste command carries; null: today's command. */
val AddComputerDialogState.commandPairingId: String?
    get() = pairing.current?.pairingId?.takeIf { pairingLive }

/** "This command was used more than once" over the new command. */
val AddComputerDialogState.showsPairingConflict: Boolean
    get() = pairingLive && pairing.conflict

/** "Already connected" in the command's place (web: only while no confirm screen takes the sheet). */
val AddComputerDialogState.alreadyAttached: AddComputerAlreadyAttached?
    get() = pairing.alreadyAttached?.takeIf { step == AddComputerStep.Waiting && code.review == null }

@RaftCoreInternalApi fun AddComputerDialogState.withComputerPairing(created: ComputerPairing, server: DeviceLoginServer): AddComputerDialogState =
    copy(pairing = pairing.copy(current = created, server = server))

/** [ended] is no longer the sheet's (cancelled, replaced); a newer one stays. */
@RaftCoreInternalApi fun AddComputerDialogState.withoutComputerPairing(ended: ComputerPairing): AddComputerDialogState =
    if (pairing.current == ended) copy(pairing = pairing.copy(current = null, server = null)) else this

private fun AddComputerDialogState.showsPairing(pairingRef: String): Boolean =
    (code.step as? AddComputerCodeStep.Confirm)?.pairingRef == pairingRef

/** The confirm screen of [pairingRef] goes; back to the command (web `approval.reset`). */
private fun AddComputerDialogState.droppingPairingReview(pairingRef: String): AddComputerDialogState =
    if (showsPairing(pairingRef)) copy(code = code.copy(step = AddComputerCodeStep.Enter, error = null)) else this

/**
 * Approve or Deny on the confirm screen of [pairingRef], which is no longer the sheet's pairing
 * (ended and replaced meanwhile): the screen goes, back to the command, rather than a tap doing
 * nothing.
 */
@RaftCoreInternalApi fun AddComputerDialogState.withoutStalePairingReview(pairingRef: String): AddComputerDialogState =
    if (pairing.current?.pairingRef == pairingRef) this else droppingPairingReview(pairingRef)

/** A second machine used the command: neither request is approvable here; a new command (web `voidedByConflict`). */
@RaftCoreInternalApi fun AddComputerDialogState.computerPairingVoidedByConflict(pairingRef: String): AddComputerPairingUpdate =
    AddComputerPairingUpdate(droppingPairingReview(pairingRef).copy(pairing = pairing.copy(conflict = true)), replace = true)

/**
 * status's answer for the sheet's [current] pairing on [server] (web `applyStatus`). A request
 * shows only in a sheet with no code being reviewed (the field, or after a denial); the server
 * this sheet is for is the only one it approves for.
 */
@RaftCoreInternalApi fun AddComputerDialogState.computerPairingStatusApplied(
    current: ComputerPairing,
    status: ComputerPairingStatus,
    server: DeviceLoginServer,
): AddComputerPairingUpdate {
    if (pairing.current != current) return AddComputerPairingUpdate(this)
    val ref = current.pairingRef
    return when (status.phase) {
        ComputerPairingPhase.Waiting -> AddComputerPairingUpdate(this)
        ComputerPairingPhase.Requested -> {
            val linked = status.request ?: return AddComputerPairingUpdate(this)
            val idle = (code.step == AddComputerCodeStep.Enter || code.step is AddComputerCodeStep.Denied) && code.submitting == null
            if (!idle) return AddComputerPairingUpdate(this)
            val request = linked.copy(grant = linked.grant?.copy(servers = listOf(server)))
            AddComputerPairingUpdate(
                copy(
                    code = code.copy(step = AddComputerCodeStep.Confirm(request, request.addComputerTarget(server.id), pairingRef = ref), error = null),
                    pairing = pairing.copy(conflict = false),
                )
            )
        }
        ComputerPairingPhase.Conflict -> computerPairingVoidedByConflict(ref)
        ComputerPairingPhase.Approved -> AddComputerPairingUpdate(copy(pairing = pairing.copy(done = true)))
        ComputerPairingPhase.AlreadyAttached ->
            AddComputerPairingUpdate(
                droppingPairingReview(ref).let { it.copy(pairing = it.pairing.copy(done = true, alreadyAttached = AddComputerAlreadyAttached(status.machine))) }
            )
        // Expired, cancelled, its request denied, or a state this app doesn't know: quietly a new command.
        ComputerPairingPhase.Voided,
        ComputerPairingPhase.Expired,
        ComputerPairingPhase.Denied,
        ComputerPairingPhase.Unknown -> AddComputerPairingUpdate(droppingPairingReview(ref), replace = true)
    }
}

/** renew or status refused for [current] (web `pairingEnded`): a conflict says so; an ended or unknown one is replaced. */
@RaftCoreInternalApi fun AddComputerDialogState.computerPairingRefused(current: ComputerPairing, serverCode: String?): AddComputerPairingUpdate {
    if (pairing.current != current) return AddComputerPairingUpdate(this)
    return when (serverCode) {
        COMPUTER_PAIRING_CONFLICT -> computerPairingVoidedByConflict(current.pairingRef)
        // Its confirm screen goes too: Approve/Deny can't go through an ended pairing.
        COMPUTER_PAIRING_ENDED, COMPUTER_PAIRING_NOT_FOUND -> AddComputerPairingUpdate(droppingPairingReview(current.pairingRef), replace = true)
        // Offline, rate limited, a server error: keep it; the next renew or read tries again.
        else -> AddComputerPairingUpdate(this)
    }
}

/**
 * The pairing's approve (or deny) refused, after [resolved] put the field back (web
 * `useDeviceLoginApproval.resolve` → `approvalRefused`): a reason of the pairing itself (a
 * `computer_pairing_*` code: a second machine, closed, approved elsewhere) is told by the
 * conflict notice or a new command, not the code field's words; anything else keeps them.
 */
@RaftCoreInternalApi fun AddComputerDialogState.computerPairingApprovalRefused(pairingRef: String, serverCode: String?): AddComputerPairingUpdate {
    if (serverCode?.startsWith(COMPUTER_PAIRING_CODE_PREFIX) != true) return AddComputerPairingUpdate(this)
    val cleared = copy(code = code.copy(error = null))
    if (cleared.pairing.current?.pairingRef != pairingRef) return AddComputerPairingUpdate(cleared)
    return if (serverCode == COMPUTER_PAIRING_CONFLICT) {
        cleared.computerPairingVoidedByConflict(pairingRef)
    } else {
        AddComputerPairingUpdate(cleared, replace = true)
    }
}
