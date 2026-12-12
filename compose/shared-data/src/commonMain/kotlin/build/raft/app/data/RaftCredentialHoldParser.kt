package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Shared `RaftCredentialHoldActivityDiagnostic.reason` (botiverse/slock #18895). */
@RaftCoreInternalApi const val RaftCredentialRefusedReason: String = "raft_credential_refused"

/**
 * Shared `parseRaftCredentialHoldActivityDiagnostic` + web `activityTypedCarriers` (botiverse/slock
 * #18895): true when an untrusted `raftCredentialHold` carrier says the server refuses the agent's
 * Raft credential and its Computer could not get it a new one.
 *
 * - Only on an `idle` status ([detailKind]); any other kind carries no hold.
 * - A non-object shape or an unknown reason is no hold; `code` is ignored (the server sends
 *   viewers the reason only, and an unknown code must still show the hold).
 * - Absent (older servers and daemons) is no hold: the plain status, as before.
 */
@RaftCoreInternalApi fun parseRaftCredentialRefused(value: JsonElement?, detailKind: String?): Boolean {
    if (detailKind?.trim() != AgentActivityDetailKindIdle) return false
    val reason = ((value as? JsonObject)?.get("reason") as? JsonPrimitive)?.takeIf { it.isString }?.content
    return reason == RaftCredentialRefusedReason
}
