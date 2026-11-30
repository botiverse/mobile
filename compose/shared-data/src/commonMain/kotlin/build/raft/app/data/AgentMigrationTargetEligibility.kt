package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/*
 * Per-target migration eligibility wire contract and lenient parser
 * (`GET /api/agents/:agentId/migration-targets`, botiverse/slock #17630, #17633, #17635;
 * `packages/shared/src/agentMigrationTargets.ts` and
 * `packages/web/src/components/agentMigration/targetEligibility.ts`).
 */

private val migrationTargetsJson = Json { ignoreUnknownKeys = true }

/**
 * Who can fix a migration target reason:
 * - [Self]: the viewer.
 * - [MachineOwner]: the Computer's owner or attached controller.
 * - [Admin]: a server owner or admin.
 */
@RaftCoreInternalApi sealed interface AgentMigrationTargetReasonOwner {
    data object Self : AgentMigrationTargetReasonOwner

    data class MachineOwner(val userId: String, val name: String) : AgentMigrationTargetReasonOwner

    data class Admin(val userId: String, val name: String) : AgentMigrationTargetReasonOwner
}

/** `COMPUTER_CAPABILITY_INSUFFICIENT`'s two cases. */
@RaftCoreInternalApi enum class AgentMigrationTargetCapabilityDetail(val wire: String) {
    RuntimeMissing("runtime_missing"),
    ComputerTooOld("computer_too_old");

    companion object {
        fun fromWire(value: String?): AgentMigrationTargetCapabilityDetail? = entries.firstOrNull { it.wire == value }
    }
}

/** `TARGET_RUNTIME_NOT_READY`'s cases (`needs_login` / `credential_invalid` / `usage_limit`). */
@RaftCoreInternalApi enum class AgentMigrationTargetNotReadyDetail(val wire: String) {
    SignedOut("signed_out"),
    Rejected("rejected"),
    UsageLimit("usage_limit");

    companion object {
        fun fromWire(value: String?): AgentMigrationTargetNotReadyDetail? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * One per-target eligibility reason. [blocking] is true for every start-refused reason and
 * false for [TargetRuntimeNotReady] and [TargetNeedsOwnerAction] (which "Move anyway" skips).
 */
@RaftCoreInternalApi sealed interface AgentMigrationTargetReason {
    val code: String
    val blocking: Boolean
    val owner: AgentMigrationTargetReasonOwner

    data class TargetComputerOffline(override val owner: AgentMigrationTargetReasonOwner) : AgentMigrationTargetReason {
        override val code = "TARGET_COMPUTER_OFFLINE"
        override val blocking = true
    }

    data class MigrationResumableCapabilityRequired(override val owner: AgentMigrationTargetReasonOwner) : AgentMigrationTargetReason {
        override val code = "MIGRATION_RESUMABLE_CAPABILITY_REQUIRED"
        override val blocking = true
    }

    data class TargetRuntimeDetectionPending(override val owner: AgentMigrationTargetReasonOwner) : AgentMigrationTargetReason {
        override val code = "TARGET_RUNTIME_DETECTION_PENDING"
        override val blocking = true
    }

    data class MigrationTargetDiskFull(override val owner: AgentMigrationTargetReasonOwner) : AgentMigrationTargetReason {
        override val code = "MIGRATION_TARGET_DISK_FULL"
        override val blocking = true
    }

    data class ComputerCapabilityInsufficient(
        val detail: AgentMigrationTargetCapabilityDetail,
        override val owner: AgentMigrationTargetReasonOwner,
    ) : AgentMigrationTargetReason {
        override val code = "COMPUTER_CAPABILITY_INSUFFICIENT"
        override val blocking = true
    }

    data class TargetRuntimeNotReady(
        val detail: AgentMigrationTargetNotReadyDetail,
        val resetAt: String? = null,
        override val owner: AgentMigrationTargetReasonOwner,
    ) : AgentMigrationTargetReason {
        override val code = "TARGET_RUNTIME_NOT_READY"
        override val blocking = false
    }

    data class TargetNeedsOwnerAction(override val owner: AgentMigrationTargetReasonOwner) : AgentMigrationTargetReason {
        override val code = "TARGET_NEEDS_OWNER_ACTION"
        override val blocking = false
    }
}

@RaftCoreInternalApi data class AgentMigrationTargetEligibility(
    val ok: Boolean,
    val reasons: List<AgentMigrationTargetReason>,
)

@RaftCoreInternalApi data class AgentMigrationTargetVerdict(
    val blocked: Boolean,
    val reason: AgentMigrationTargetReason?,
    val warning: AgentMigrationTargetReason?,
)

private fun JsonObject.stringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.booleanFieldOrNull(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private fun parseTargetReasonOwner(obj: JsonObject?): AgentMigrationTargetReasonOwner? {
    if (obj == null) return null
    return when (obj.stringOrNull("kind")) {
        "self" -> AgentMigrationTargetReasonOwner.Self
        "machineOwner" -> {
            val userId = obj.stringOrNull("userId") ?: return null
            val name = obj.stringOrNull("name") ?: return null
            AgentMigrationTargetReasonOwner.MachineOwner(userId = userId, name = name)
        }
        "admin" -> {
            val userId = obj.stringOrNull("userId") ?: return null
            val name = obj.stringOrNull("name") ?: return null
            AgentMigrationTargetReasonOwner.Admin(userId = userId, name = name)
        }
        else -> null
    }
}

private fun parseTargetReason(obj: JsonObject?): AgentMigrationTargetReason? {
    if (obj == null) return null
    val code = obj.stringOrNull("code") ?: return null
    val blocking = obj.booleanFieldOrNull("blocking") ?: return null
    val owner = parseTargetReasonOwner(obj["owner"] as? JsonObject) ?: return null
    return when (code) {
        "TARGET_COMPUTER_OFFLINE" ->
            if (blocking) AgentMigrationTargetReason.TargetComputerOffline(owner) else null
        "MIGRATION_RESUMABLE_CAPABILITY_REQUIRED" ->
            if (blocking) AgentMigrationTargetReason.MigrationResumableCapabilityRequired(owner) else null
        "TARGET_RUNTIME_DETECTION_PENDING" ->
            if (blocking) AgentMigrationTargetReason.TargetRuntimeDetectionPending(owner) else null
        "MIGRATION_TARGET_DISK_FULL" ->
            if (blocking) AgentMigrationTargetReason.MigrationTargetDiskFull(owner) else null
        "COMPUTER_CAPABILITY_INSUFFICIENT" -> {
            val detail = AgentMigrationTargetCapabilityDetail.fromWire(obj.stringOrNull("detail")) ?: return null
            if (blocking) AgentMigrationTargetReason.ComputerCapabilityInsufficient(detail, owner) else null
        }
        "TARGET_RUNTIME_NOT_READY" -> {
            val detail = AgentMigrationTargetNotReadyDetail.fromWire(obj.stringOrNull("detail")) ?: return null
            val resetAt = obj.stringOrNull("resetAt")
            if (!blocking) AgentMigrationTargetReason.TargetRuntimeNotReady(detail, resetAt, owner) else null
        }
        "TARGET_NEEDS_OWNER_ACTION" ->
            if (!blocking) AgentMigrationTargetReason.TargetNeedsOwnerAction(owner) else null
        else -> null
    }
}

/**
 * Web `parseMigrationTargets` (`targetEligibility.ts`, slock #17635): parses
 * `GET /api/agents/:agentId/migration-targets` leniently. Unknown/malformed individual reasons
 * are dropped without dropping the target or changing `ok`. An unreadable body or missing
 * `targets` array returns null so the picker falls back to local judgment.
 */
@RaftCoreInternalApi fun parseSharedAgentMigrationTargets(bodyText: String): Map<String, AgentMigrationTargetEligibility>? {
    val root = runCatching { migrationTargetsJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject ?: return null
    val targets = root["targets"] as? JsonArray ?: return null
    val result = LinkedHashMap<String, AgentMigrationTargetEligibility>()
    for (element in targets) {
        val entry = element as? JsonObject ?: continue
        val machineId = entry.stringOrNull("machineId")?.takeIf { it.isNotBlank() } ?: continue
        val eligibility = entry["eligibility"] as? JsonObject ?: continue
        val ok = eligibility.booleanFieldOrNull("ok") ?: continue
        val reasonsArray = eligibility["reasons"] as? JsonArray ?: continue
        val reasons = reasonsArray.mapNotNull { item -> parseTargetReason(item as? JsonObject) }
        result[machineId] = AgentMigrationTargetEligibility(ok = ok, reasons = reasons)
    }
    return result
}

/**
 * Web `targetVerdict` (`targetEligibility.ts`, slock #17635): combines server eligibility with
 * live [online] status (offline always blocks even if the server's earlier answer said `ok`).
 */
@RaftCoreInternalApi fun agentMigrationTargetVerdict(
    eligibility: AgentMigrationTargetEligibility?,
    online: Boolean,
): AgentMigrationTargetVerdict {
    if (eligibility != null && !eligibility.ok) {
        return AgentMigrationTargetVerdict(
            blocked = true,
            reason = eligibility.reasons.firstOrNull(),
            warning = null,
        )
    }
    if (!online) {
        return AgentMigrationTargetVerdict(
            blocked = true,
            reason = AgentMigrationTargetReason.TargetComputerOffline(AgentMigrationTargetReasonOwner.Self),
            warning = null,
        )
    }
    val first = eligibility?.reasons?.firstOrNull()
    return AgentMigrationTargetVerdict(
        blocked = false,
        reason = null,
        warning = first?.takeIf { !it.blocking },
    )
}

/**
 * Web `targetRuntimeSignedOut` (`targetEligibility.ts`, slock #17635): true when the Computer's
 * readiness says [runtimeId] needs sign-in (`action == SignIn` or `primary.code == "signed_out"`),
 * used to strike through that runtime's mark on a target row.
 */
@RaftCoreInternalApi fun agentMigrationTargetRuntimeSignedOut(
    readiness: ComputerReadinessSnapshot?,
    runtimeId: String,
): Boolean {
    val entry = readiness?.runtimes?.get(runtimeId) ?: return false
    if (entry.state == ComputerReadinessState.Ready) return false
    if (entry.action == ComputerReadinessAction.SignIn) return true
    return entry.primary?.code == "signed_out"
}
