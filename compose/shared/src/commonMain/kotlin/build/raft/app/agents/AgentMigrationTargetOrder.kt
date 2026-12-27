package build.raft.app

import build.raft.app.data.AgentMigrationTargetCapabilityDetail
import build.raft.app.data.AgentMigrationTargetNotReadyDetail
import build.raft.app.data.AgentMigrationTargetReason
import build.raft.app.data.AgentMigrationTargetReasonOwner
import build.raft.app.data.AgentMigrationTargetSort
import build.raft.app.model.RUNTIMES
import build.raft.app.model.getRuntimeDisplayName
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlin.math.floor

/*
 * Pure ordering, runtime filtering, duration helpers, and reason text formatting for the
 * Move Agent dialog's target computer picker
 * (web `targetOrder.ts` and `targetEligibility.ts`, botiverse/slock #17635).
 */

/** Group sections of the Move dialog's target list, in display order (`TARGET_GROUPS`). */
internal enum class AgentMigrationTargetGroup {
    Mine,
    Others,
    Cloud,
    CantMove,
}

/** Readiness tier used for ordering within a group (`TARGET_READINESS_RANK`). */
internal enum class AgentMigrationTargetReadiness(val rank: Int) {
    Ready(0),
    Warning(1),
    Unavailable(2),
}

/** Minimal fields needed to order two target computers within a group. */
internal data class AgentMigrationTargetOrderFields(
    val name: String,
    val readiness: AgentMigrationTargetReadiness,
    val usageLeft: Double?,
    val agentCount: Int?,
    val thisDevice: Boolean = false,
)

private fun usageTier(usageLeft: Double?): Int =
    when {
        usageLeft == null -> 1
        usageLeft > 0.0 -> 0
        else -> 2
    }

/**
 * Web `compareTargets` (`targetOrder.ts`, slock #17635):
 * - An available "This device" leads its group (an offline/unavailable one stays at the bottom).
 * - Unavailable targets always come last.
 * - Then orders by [sort]: Recommended (readiness -> usage tier -> agent count -> name),
 *   Usage (usage tier -> highest usageLeft -> agent count -> name), Agents (count -> name),
 *   or Name (natural numeric, case/accent-insensitive via [raftRackCompareText]).
 */
internal fun compareAgentMigrationTargets(
    sort: AgentMigrationTargetSort,
    a: AgentMigrationTargetOrderFields,
    b: AgentMigrationTargetOrderFields,
): Int {
    val aPinned = a.thisDevice && a.readiness != AgentMigrationTargetReadiness.Unavailable
    val bPinned = b.thisDevice && b.readiness != AgentMigrationTargetReadiness.Unavailable
    if (aPinned != bPinned) return if (bPinned) 1 else -1

    val aUnavailable = a.readiness == AgentMigrationTargetReadiness.Unavailable
    val bUnavailable = b.readiness == AgentMigrationTargetReadiness.Unavailable
    if (aUnavailable != bUnavailable) return if (aUnavailable) 1 else -1

    val byName = { raftRackCompareText(a.name, b.name) }
    val byAgents = {
        val countA = a.agentCount ?: Int.MAX_VALUE
        val countB = b.agentCount ?: Int.MAX_VALUE
        countA.compareTo(countB)
    }

    return when (sort) {
        AgentMigrationTargetSort.Name -> byName()
        AgentMigrationTargetSort.Agents -> byAgents().takeIf { it != 0 } ?: byName()
        AgentMigrationTargetSort.Usage -> {
            val tierDiff = usageTier(a.usageLeft).compareTo(usageTier(b.usageLeft))
            if (tierDiff != 0) return tierDiff
            val leftDiff = (b.usageLeft ?: 0.0).compareTo(a.usageLeft ?: 0.0)
            if (leftDiff != 0) return leftDiff
            byAgents().takeIf { it != 0 } ?: byName()
        }
        AgentMigrationTargetSort.Recommended -> {
            val readinessDiff = a.readiness.rank.compareTo(b.readiness.rank)
            if (readinessDiff != 0) return readinessDiff
            val tierDiff = usageTier(a.usageLeft).compareTo(usageTier(b.usageLeft))
            if (tierDiff != 0) return tierDiff
            byAgents().takeIf { it != 0 } ?: byName()
        }
    }
}

/** Sorts [targets] by [sort] without mutating the input list. */
internal fun <T> orderAgentMigrationTargets(
    targets: List<T>,
    sort: AgentMigrationTargetSort,
    fieldsOf: (T) -> AgentMigrationTargetOrderFields,
): List<T> = targets.sortedWith { a, b -> compareAgentMigrationTargets(sort, fieldsOf(a), fieldsOf(b)) }

/**
 * Web `targetRunsRuntime` (`targetOrder.ts`, slock #17635): whether a Computer reporting [runtimes]
 * can run [runtime] (`cursor` is always runnable; `pi-sdk` also matches legacy `"pi"`).
 */
internal fun agentMigrationTargetRunsRuntime(runtimes: List<String>, runtime: String): Boolean {
    if (runtime == "cursor") return true
    if (runtime == "pi-sdk" && "pi" in runtimes) return true
    return runtime in runtimes
}

/**
 * Web `targetHasRuntime` (`targetOrder.ts`, slock #17635): keeps Computers whose reported runtimes
 * are empty (not yet reported / older daemon) or match at least one runtime in [chosen].
 * When [chosen] is empty (e.g. agent runtime unknown), keeps every Computer.
 */
internal fun agentMigrationTargetHasRuntime(runtimes: List<String>, chosen: List<String>): Boolean {
    if (chosen.isEmpty()) return true
    return runtimes.isEmpty() || chosen.any { agentMigrationTargetRunsRuntime(runtimes, it) }
}

/**
 * Web `runtimeFilterKey` (`targetOrder.ts`, slock #17656, #17309): collapses runtime IDs that
 * share a display name onto the first catalog ID with that name, while runtimes with distinct
 * names (such as `pi` "Pi" vs deprecated `pi-sdk` "Pi (Legacy SDK)") stay distinct; an id the
 * catalog doesn't know is its own key.
 */
internal fun agentMigrationRuntimeFilterKey(runtime: String): String {
    val trimmed = runtime.trim()
    if (trimmed.isEmpty()) return trimmed
    val name = getRuntimeDisplayName(trimmed)
    return RUNTIMES.firstOrNull { it.displayName == name }?.id ?: trimmed
}

/** One entry in the Move dialog's runtime filter menu. */
internal data class AgentMigrationRuntimeChoice(
    val runtime: String,
    /** All raw runtime IDs represented by this filter choice. */
    val runtimes: List<String>,
    val count: Int,
)

/** Expands chosen filter keys into every raw runtime ID they represent (web `runtimeFilterIds`, slock #17656). */
internal fun agentMigrationRuntimeFilterIds(
    choices: List<AgentMigrationRuntimeChoice>,
    chosen: List<String>,
): List<String> {
    if (chosen.isEmpty()) return emptyList()
    val chosenSet = chosen.toSet()
    return choices.filter { it.runtime in chosenSet }.flatMap { it.runtimes }
}

/**
 * Web `targetRuntimeChoices` (`targetOrder.ts`, slock #17635, #17656, #17309): groups runtime IDs
 * by [agentMigrationRuntimeFilterKey] (counting each Computer at most once per entry, with `pi-sdk`
 * matching Computers that report either `pi-sdk` or legacy `pi`), puts the agent's runtime choice
 * first, and sorts the rest by count descending then key.
 */
internal fun agentMigrationTargetRuntimeChoices(
    agentRuntime: String?,
    computers: List<AgentMigrationComputer>,
): List<AgentMigrationRuntimeChoice> {
    val leadRaw = agentRuntime?.trim()?.takeIf { it.isNotEmpty() }
    val leadKey = leadRaw?.let(::agentMigrationRuntimeFilterKey)
    val grouped = LinkedHashMap<String, MutableSet<String>>()
    if (leadRaw != null && leadKey != null) {
        grouped.getOrPut(leadKey) { LinkedHashSet() } += leadRaw
    }
    computers.forEach { computer ->
        computer.runtimes.forEach { runtime ->
            val trimmed = runtime.trim()
            if (trimmed.isNotEmpty()) {
                val key = agentMigrationRuntimeFilterKey(trimmed)
                grouped.getOrPut(key) { LinkedHashSet() } += trimmed
            }
        }
    }
    val all =
        grouped.entries.map { (key, ids) ->
            val sortedIds = ids.sorted()
            AgentMigrationRuntimeChoice(
                runtime = key,
                runtimes = sortedIds,
                count = computers.count { computer -> sortedIds.any { id -> agentMigrationTargetRunsRuntime(computer.runtimes, id) } },
            )
        }
    if (leadKey == null) {
        return all.sortedWith(
            compareByDescending<AgentMigrationRuntimeChoice> { it.count }
                .thenComparator { a, b -> raftRackCompareText(a.runtime, b.runtime) },
        )
    }
    val head = all.first { it.runtime == leadKey }
    val rest =
        all.filter { it.runtime != leadKey }.sortedWith(
            compareByDescending<AgentMigrationRuntimeChoice> { it.count }
                .thenComparator { a, b -> raftRackCompareText(a.runtime, b.runtime) },
        )
    return listOf(head) + rest
}

/**
 * Web `resetUntilDuration` (`targetEligibility.ts`, slock #17635): coarse time until a usage-limit
 * reset (`resetAt`), hours under 24h (at least 1), days from 24h up. Null if missing, invalid, or
 * already in the past.
 */
internal fun agentMigrationResetUntilDuration(
    resetAt: String?,
    nowMillis: Long,
): Pair<AgentMigrationDurationUnit, Int>? {
    val at = resetAt?.let { parseRaftTimestampEpochMillisOrNull(it) } ?: return null
    val remaining = at - nowMillis
    if (remaining <= 0L) return null
    val hours = maxOf(1, floor(remaining.toDouble() / 3_600_000.0 + 0.5).toInt())
    return if (hours < 24) {
        AgentMigrationDurationUnit.Hours to hours
    } else {
        AgentMigrationDurationUnit.Days to floor(hours.toDouble() / 24.0 + 0.5).toInt()
    }
}

/** Localized strings for [agentMigrationTargetReasonText] and [agentMigrationLocalRuntimeReasonText]. */
internal class AgentMigrationTargetReasonCopy(
    val offline: String,
    val offlineSince: (duration: String) -> String,
    val withActor: (reason: String, actor: String) -> String,
    val computerTooOld: String,
    val runtimeMissing: (runtime: String) -> String,
    val runtimeDetecting: (runtime: String) -> String,
    val diskFull: String,
    val signedOut: (runtime: String) -> String,
    val rejected: (runtime: String) -> String,
    val usageLimit: (runtime: String) -> String,
    val backIn: (duration: String) -> String,
    val needsAction: String,
    val canUpdateSelf: String,
    val canUpdateOther: (name: String) -> String,
    val canInstallSelf: String,
    val canInstallOther: (name: String) -> String,
    val canSignInSelf: String,
    val canSignInOther: (name: String) -> String,
    val canSignInAgainSelf: String,
    val canSignInAgainOther: (name: String) -> String,
    val canFixSelf: String,
    val canFixOther: (name: String) -> String,
    val formatDuration: (unit: AgentMigrationDurationUnit, count: Int) -> String,
    val placementRefusesYou: String = "Only people on its list",
    val placementCanAddYouSelf: String = "you can add yourself",
    val placementCanAddYouOther: (name: String) -> String = { "$it can add you" },
    val placementAdminCanAddYou: String = "an owner or admin can add you",
)

private fun ownerNameOrNull(owner: AgentMigrationTargetReasonOwner): String? =
    when (owner) {
        AgentMigrationTargetReasonOwner.Self -> null
        is AgentMigrationTargetReasonOwner.MachineOwner -> owner.name.trim().takeIf { it.isNotEmpty() }
        is AgentMigrationTargetReasonOwner.Admin -> owner.name.trim().takeIf { it.isNotEmpty() }
    }

private fun formatOwnerAction(
    owner: AgentMigrationTargetReasonOwner,
    selfText: String,
    otherText: (String) -> String,
): String? =
    when (owner) {
        AgentMigrationTargetReasonOwner.Self -> selfText
        is AgentMigrationTargetReasonOwner.MachineOwner,
        is AgentMigrationTargetReasonOwner.Admin -> ownerNameOrNull(owner)?.let(otherText)
    }

/**
 * Web `targetReasonText` (`targetEligibility.ts`, slock #17635): formats one eligibility reason
 * (blocking or non-blocking warning) with its optional actor or reset countdown.
 */
internal fun agentMigrationTargetReasonText(
    reason: AgentMigrationTargetReason,
    runtimeName: String,
    lastHeartbeat: String?,
    offlineObservedAtMs: Long?,
    nowMillis: Long,
    copy: AgentMigrationTargetReasonCopy,
): String =
    when (reason) {
        is AgentMigrationTargetReason.TargetComputerOffline -> {
            val duration =
                agentMigrationOfflineDuration(lastHeartbeat, nowMillis, offlineObservedAtMs)
                    ?.let { (unit, count) -> copy.formatDuration(unit, count) }
            if (duration != null) copy.offlineSince(duration) else copy.offline
        }
        is AgentMigrationTargetReason.MigrationResumableCapabilityRequired -> {
            val actor = formatOwnerAction(reason.owner, copy.canUpdateSelf, copy.canUpdateOther)
            if (actor != null) copy.withActor(copy.computerTooOld, actor) else copy.computerTooOld
        }
        is AgentMigrationTargetReason.ComputerCapabilityInsufficient ->
            when (reason.detail) {
                AgentMigrationTargetCapabilityDetail.ComputerTooOld -> {
                    val actor = formatOwnerAction(reason.owner, copy.canUpdateSelf, copy.canUpdateOther)
                    if (actor != null) copy.withActor(copy.computerTooOld, actor) else copy.computerTooOld
                }
                AgentMigrationTargetCapabilityDetail.RuntimeMissing -> {
                    val headline = copy.runtimeMissing(runtimeName)
                    val actor = formatOwnerAction(reason.owner, copy.canInstallSelf, copy.canInstallOther)
                    if (actor != null) copy.withActor(headline, actor) else headline
                }
            }
        is AgentMigrationTargetReason.TargetRuntimeDetectionPending ->
            copy.runtimeDetecting(runtimeName)
        is AgentMigrationTargetReason.MigrationTargetDiskFull ->
            copy.diskFull
        is AgentMigrationTargetReason.TargetRuntimeNotReady ->
            when (reason.detail) {
                AgentMigrationTargetNotReadyDetail.UsageLimit -> {
                    val headline = copy.usageLimit(runtimeName)
                    val until =
                        agentMigrationResetUntilDuration(reason.resetAt, nowMillis)
                            ?.let { (unit, count) -> copy.formatDuration(unit, count) }
                    if (until != null) copy.withActor(headline, copy.backIn(until)) else headline
                }
                AgentMigrationTargetNotReadyDetail.Rejected -> {
                    val headline = copy.rejected(runtimeName)
                    val actor = formatOwnerAction(reason.owner, copy.canSignInAgainSelf, copy.canSignInAgainOther)
                    if (actor != null) copy.withActor(headline, actor) else headline
                }
                AgentMigrationTargetNotReadyDetail.SignedOut -> {
                    val headline = copy.signedOut(runtimeName)
                    val actor = formatOwnerAction(reason.owner, copy.canSignInSelf, copy.canSignInOther)
                    if (actor != null) copy.withActor(headline, actor) else headline
                }
            }
        is AgentMigrationTargetReason.TargetNeedsOwnerAction ->
            formatOwnerAction(reason.owner, copy.canFixSelf, copy.canFixOther) ?: copy.needsAction
        is AgentMigrationTargetReason.TargetComputerNotAllowed -> {
            val actor =
                formatOwnerAction(reason.owner, copy.placementCanAddYouSelf, copy.placementCanAddYouOther)
                    ?: copy.placementAdminCanAddYou
            copy.withActor(copy.placementRefusesYou, actor)
        }
    }

/**
 * Web `localRuntimeReasonText` (`targetEligibility.ts`, slock #17635): local fallback reason when
 * `GET /api/agents/:id/migration-targets` returned 404 (older server) and an online Computer does
 * not report the agent's runtime.
 */
internal fun agentMigrationLocalRuntimeReasonText(
    detecting: Boolean,
    runtimeName: String,
    copy: AgentMigrationTargetReasonCopy,
): String = if (detecting) copy.runtimeDetecting(runtimeName) else copy.runtimeMissing(runtimeName)

/**
 * Keeps each `" · "`-separated phrase intact when wrapping (web `keepReasonPhrasesWhole`:
 * breaks between `" · "` segments rather than mid-phrase like `"back in 6 days"`).
 */
internal fun keepReasonPhrasesWhole(text: String): String =
    text.split(" · ").joinToString(" · ") { segment -> segment.replace(' ', '\u00A0') }
