package build.raft.app

import build.raft.app.data.ResolvedServerRefusal
import build.raft.app.data.ServerRefusalInput
import build.raft.app.data.SettingsComputerAcceptedUpgrade
import build.raft.app.data.SettingsComputerControlState
import build.raft.app.data.SettingsComputerReleaseNotesSnapshot
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SettingsComputerUpgradeDiskFullSnapshot
import build.raft.app.data.SettingsComputerUpgradeFailureHintSnapshot
import build.raft.app.data.SettingsComputerUpgradeRequestSnapshot
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.raftComputerVersionRefusedRecently
import build.raft.app.data.resolveServerRefusal
import build.raft.app.data.settingsComputerUpgradeAvailabilityKey
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull

/*
 * Locale-free decisions of the computer detail page's Computer card, ported from the web
 * (botiverse/slock staging 6b367a0cd40adf0532ae0fe226091a8dbd395140):
 * packages/shared/src/index.ts (`isComputerSemver`, `compareComputerVersions`,
 * `isRemoteUpgradeSupported`), packages/web/src/utils/computerVersionFact.ts,
 * packages/web/src/utils/computerUpgradeInFlight.ts, packages/web/src/utils/computerVersionTier.ts,
 * packages/web/src/hooks/useComputerUpgradeReconnect.ts and MachineDetailPanel.tsx (`cardState`).
 */

private val raftComputerSemver =
    Regex("^(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z.-]+)?$")

/** Full SemVer 2.0.0 (prerelease and build metadata allowed, no leading zeros). */
@RaftCoreInternalApi fun raftIsComputerSemver(value: String): Boolean {
    if (!raftComputerSemver.matches(value)) return false
    val pre = value.substringBefore('+').split("-").drop(1).joinToString("-")
    return pre.split(".").none { it.length > 1 && it.startsWith('0') && it.all(Char::isDigit) }
}

private fun String.semverNumberCompare(other: String): Int {
    val a = trimStart('0')
    val b = other.trimStart('0')
    if (a.length != b.length) return a.length.compareTo(b.length)
    return a.compareTo(b).coerceIn(-1, 1)
}

/** SemVer precedence (-1 / 0 / 1); build metadata is ignored, a prerelease sorts below its release. */
@RaftCoreInternalApi fun raftCompareComputerVersions(left: String, right: String): Int {
    fun parse(value: String): Pair<List<String>, List<String>?> {
        val withoutBuild = value.substringBefore('+')
        val separator = withoutBuild.indexOf('-')
        val core = (if (separator < 0) withoutBuild else withoutBuild.substring(0, separator)).split(".")
        val pre = if (separator < 0) null else withoutBuild.substring(separator + 1).split(".")
        return core to pre
    }
    val (aCore, aPre) = parse(left)
    val (bCore, bPre) = parse(right)
    for (i in 0 until 3) {
        val x = aCore.getOrElse(i) { "0" }
        val y = bCore.getOrElse(i) { "0" }
        val order = x.semverNumberCompare(y)
        if (order != 0) return if (order < 0) -1 else 1
    }
    if (aPre == null || bPre == null) {
        return when {
            aPre == null && bPre == null -> 0
            aPre == null -> 1
            else -> -1
        }
    }
    for (i in 0 until maxOf(aPre.size, bPre.size)) {
        val x = aPre.getOrNull(i)
        val y = bPre.getOrNull(i)
        if (x == y) continue
        if (x == null) return -1
        if (y == null) return 1
        val numericX = x.all(Char::isDigit)
        val numericY = y.all(Char::isDigit)
        if (numericX && numericY) return if (x.semverNumberCompare(y) < 0) -1 else 1
        if (numericX != numericY) return if (numericX) -1 else 1
        return if (x < y) -1 else 1
    }
    return 0
}

/**
 * Built-in Computer version floor (shared `COMPUTER_VERSION_FLOOR.minVersion`, slock #16346,
 * #16514): the oldest Computer the server accepts and the web drives a remote upgrade on. Below it
 * (or without a SemVer version), the server refuses the Computer at connect and its owner re-runs
 * the install command instead.
 */
@RaftCoreInternalApi const val RAFT_COMPUTER_VERSION_FLOOR = "1.0.53"

private fun String.computerReleasePart(): String = substringBefore('+').substringBefore('-')

/**
 * Shared `isRemoteUpgradeSupported` (slock #16514): null when the version is unknown; otherwise at
 * or above [RAFT_COMPUTER_VERSION_FLOOR] comparing the release part only (so `1.0.53-rc.1` passes,
 * matching the server's floor check). Fail-closed: non-SemVer returns false.
 */
@RaftCoreInternalApi fun raftIsRemoteUpgradeSupported(version: String?): Boolean? {
    val trimmed = version?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (!raftIsComputerSemver(trimmed)) return false
    return raftCompareComputerVersions(trimmed.computerReleasePart(), RAFT_COMPUTER_VERSION_FLOOR.computerReleasePart()) >= 0
}

/** Web `ComputerVersionFact`. */
@RaftCoreInternalApi sealed interface RaftComputerVersionFact {
    data object Unknown : RaftComputerVersionFact
    data object CannotCheck : RaftComputerVersionFact
    data object Current : RaftComputerVersionFact
    data class Outdated(val availableVersion: String) : RaftComputerVersionFact
}

private val raftComputerReleaseLookupFailedReasons =
    setOf("source_unparseable", "platform_unknown", "hands_unavailable", "hands_response_invalid", "hands_artifact_missing")

/** Web `getComputerVersionFact(machine, latestComputerVersion)`. */
@RaftCoreInternalApi fun raftComputerVersionFact(computer: SettingsComputerSnapshot): RaftComputerVersionFact {
    val version = computer.computerVersion?.trim()?.takeIf { it.isNotBlank() } ?: return RaftComputerVersionFact.Unknown
    if (!raftIsComputerSemver(version)) return RaftComputerVersionFact.CannotCheck
    val policy = computer.broadcastPolicy
    val policyTarget = policy?.takeIf { it.eligible }?.targetVersion?.takeIf(::raftIsComputerSemver)
    if (policyTarget != null && raftCompareComputerVersions(policyTarget, version) > 0) {
        return RaftComputerVersionFact.Outdated(policyTarget)
    }
    val latest = computer.latestComputerVersion?.trim()?.takeIf { it.isNotBlank() && raftIsComputerSemver(it) }
        ?: return RaftComputerVersionFact.CannotCheck
    if (raftCompareComputerVersions(latest, version) <= 0) return RaftComputerVersionFact.Current
    if (policy?.reasonCode?.let { it in raftComputerReleaseLookupFailedReasons } == true) return RaftComputerVersionFact.CannotCheck
    return RaftComputerVersionFact.Outdated(latest)
}

/** Shared `COMPUTER_AGENT_UPTIME_SLOWDOWN_VERSIONS` (slock #19674): from the first, up to but not including the second. */
private const val AgentUptimeSlowdownFrom = "1.0.56"
private const val AgentUptimeSlowdownFixedIn = "1.66.0"

/** Shared `computerVersionHasAgentUptimeSlowdown`, on the release part only: 1.66.0-rc.1 has the fix. Null: not SemVer. */
private fun computerVersionHasAgentUptimeSlowdown(version: String): Boolean? {
    val release = version.trim().takeIf(::raftIsComputerSemver)?.computerReleasePart() ?: return null
    return raftCompareComputerVersions(release, AgentUptimeSlowdownFrom) >= 0 &&
        raftCompareComputerVersions(release, AgentUptimeSlowdownFixedIn) < 0
}

/**
 * Web MachineInfoSection `uptimeSlowdownShown`: the version to update to when this Computer's own
 * version slows its agents the longer it runs, or null for no notice. Only while online, and only
 * when the update on offer has the fix.
 */
@RaftCoreInternalApi fun raftComputerUptimeSlowdownFixVersion(computer: SettingsComputerSnapshot): String? {
    if (!computer.isComputer || !computer.online || computer.agentUptimeSlowdown != true) return null
    val available = (raftComputerVersionFact(computer) as? RaftComputerVersionFact.Outdated)?.availableVersion ?: return null
    return available.takeIf { computerVersionHasAgentUptimeSlowdown(it) == false }
}

/** Web `ComputerVersionTier` from the server's `versionGate` (null gate: no notice). */
@RaftCoreInternalApi sealed interface RaftComputerVersionTier {
    data object None : RaftComputerVersionTier

    data class Notice(
        val reinstall: Boolean,
        /** `computer_version_unsupported` or `computer_version_unknown`. */
        val reason: String,
        val minVersion: String,
        val enforced: Boolean,
        val enforcedAt: String?,
    ) : RaftComputerVersionTier
}

/**
 * Web `computerVersionTier` (slock #16881), from the server gate.
 * - Online without a version: [RaftComputerVersionTier.None] here (the web waits 20 s before
 *   calling that a reinstall; the app re-reads the row on the Computer's next status event).
 * - Offline without a version: [RaftComputerVersionTier.Notice] (`reinstall = true`) only when
 *   refused at connect within the 7-day refusal window ([raftComputerVersionRefusedRecently]),
 *   reading the reason from [SettingsComputerSnapshot.refusedComputerVersion] when present and
 *   below the built-in floor (`computer_version_unsupported`), else `computer_version_unknown`.
 */
@RaftCoreInternalApi fun raftComputerVersionTier(
    computer: SettingsComputerSnapshot,
    nowMillis: Long = defaultNowMillis(),
): RaftComputerVersionTier {
    if (!computer.isComputer) return RaftComputerVersionTier.None
    val gate = computer.versionGate ?: return RaftComputerVersionTier.None
    val version = computer.computerVersion?.trim()?.takeIf { it.isNotBlank() }
    if (version == null) {
        if (computer.online) return RaftComputerVersionTier.None
        if (!raftComputerVersionRefusedRecently(computer.versionRefusedAt, nowMillis)) {
            return RaftComputerVersionTier.None
        }
        val refused = computer.refusedComputerVersion?.trim()?.takeIf { it.isNotBlank() }
        val reason =
            if (refused != null && raftIsComputerSemver(refused) && raftIsRemoteUpgradeSupported(refused) == false) {
                "computer_version_unsupported"
            } else {
                "computer_version_unknown"
            }
        return RaftComputerVersionTier.Notice(
            reinstall = true,
            reason = reason,
            minVersion = gate.minVersion,
            enforced = gate.enforced,
            enforcedAt = gate.enforcedAt,
        )
    }
    val webCanUpgrade = raftIsRemoteUpgradeSupported(version) == true
    return RaftComputerVersionTier.Notice(
        reinstall = !webCanUpgrade,
        reason = gate.reason,
        minVersion = gate.minVersion,
        enforced = gate.enforced,
        enforcedAt = gate.enforcedAt,
    )
}

/**
 * Web `noticeComputerVersion` (slock #16881): the version the reinstall notice names — the
 * Computer's reported version, else (offline, refused at `ready` recently) the version it was
 * refused with. Only for the version notice; everything else reads `computerVersion`.
 */
@RaftCoreInternalApi fun raftNoticeComputerVersion(
    computer: SettingsComputerSnapshot,
    tier: RaftComputerVersionTier,
): String? {
    val version = computer.computerVersion?.trim()?.takeIf { it.isNotBlank() }
    if (version != null || tier !is RaftComputerVersionTier.Notice || !tier.reinstall) return version
    return computer.refusedComputerVersion?.trim()?.takeIf { it.isNotBlank() }
}

/**
 * Server deadline of an upgrade request (`UPGRADE_REQUEST_DEADLINE_MS`): only the fallback for an
 * older server whose request carries no `deadlineAt`.
 */
@RaftCoreInternalApi const val RAFT_COMPUTER_UPGRADE_REQUEST_DEADLINE_MILLIS = 30L * 60L * 1000L

/** How long an offline Computer with an upgrade in flight reads as "restarting for the upgrade". */
@RaftCoreInternalApi const val RAFT_COMPUTER_UPGRADE_RECONNECT_GRACE_MILLIS = 3L * 60L * 1000L

private fun raftComputerEpochMillis(iso: String?): Long? =
    iso?.trim()?.takeIf { it.isNotBlank() }?.let { parseRaftTimestampEpochMillisOrNull(it, localOffsetMinutes = 0) }

/**
 * Web `computerUpgradeRequestDeadlineMs` (slock #13506): how long the server waits for [request]
 * before settling it as `no_response`, its own `deadlineAt - requestedAt` (both server clock, so no
 * skew; longer when the Computer waits for its agents first), else
 * [RAFT_COMPUTER_UPGRADE_REQUEST_DEADLINE_MILLIS].
 */
@RaftCoreInternalApi fun raftComputerUpgradeRequestDeadlineMillis(request: SettingsComputerUpgradeRequestSnapshot): Long {
    val deadline = raftComputerEpochMillis(request.deadlineAt) ?: return RAFT_COMPUTER_UPGRADE_REQUEST_DEADLINE_MILLIS
    val requested = raftComputerEpochMillis(request.requestedAt) ?: return RAFT_COMPUTER_UPGRADE_REQUEST_DEADLINE_MILLIS
    val millis = deadline - requested
    return if (millis > 0L) millis else RAFT_COMPUTER_UPGRADE_REQUEST_DEADLINE_MILLIS
}

/**
 * Web `useComputerUpgradeCard` (slock #13506): how many of THIS server's agents the Computer waits
 * for before it installs the upgrade in flight; 0 when it does not wait (no drain, `installing`, an
 * older server without a phase, or nobody left).
 */
@RaftCoreInternalApi fun raftComputerUpgradeWaitingAgents(inFlight: SettingsComputerUpgradeRequestSnapshot?): Int =
    if (inFlight?.phase == "draining") inFlight.drainingAgentIds.size else 0

/** Web `computerUpgradeInFlight`: the server's pending row, else the request this page saw accepted. */
@RaftCoreInternalApi fun raftComputerUpgradeInFlight(
    computer: SettingsComputerSnapshot,
    accepted: SettingsComputerAcceptedUpgrade?,
    nowMillis: Long,
): SettingsComputerUpgradeRequestSnapshot? {
    val row = computer.upgradeRequest
    if (row?.state == "pending") return row
    val mine = accepted?.takeIf { it.machineId == computer.id } ?: return null
    if (row != null) {
        if (row.id == mine.request.id) return null
        val rowAt = raftComputerEpochMillis(row.requestedAt)
        val mineAt = raftComputerEpochMillis(mine.request.requestedAt)
        if (rowAt != null && mineAt != null && rowAt >= mineAt) return null
    }
    if (computer.online && computer.computerVersion == mine.request.targetVersion) return null
    if (nowMillis >= mine.acceptedAtMillis + raftComputerUpgradeRequestDeadlineMillis(mine.request)) return null
    return mine.request
}

/** Web `useComputerUpgradeReconnect`: offline while an upgrade is in flight is its restart, not an outage. */
@RaftCoreInternalApi data class RaftComputerUpgradeReconnect(
    val inFlight: SettingsComputerUpgradeRequestSnapshot?,
    val reconnecting: Boolean,
    val overdue: Boolean,
)

@RaftCoreInternalApi fun raftComputerUpgradeReconnect(
    computer: SettingsComputerSnapshot,
    accepted: SettingsComputerAcceptedUpgrade?,
    nowMillis: Long,
): RaftComputerUpgradeReconnect {
    val inFlight = raftComputerUpgradeInFlight(computer, accepted, nowMillis)
    val waitingOffline = computer.isComputer && !computer.online && inFlight != null
    if (!waitingOffline || inFlight == null) return RaftComputerUpgradeReconnect(inFlight, reconnecting = false, overdue = false)
    // The row carries no disconnect time: the last heartbeat before it, never earlier than the request.
    val offlineSince = maxOf(raftComputerEpochMillis(inFlight.requestedAt) ?: 0L, raftComputerEpochMillis(computer.lastHeartbeat) ?: 0L)
    val graceElapsed = nowMillis >= offlineSince + RAFT_COMPUTER_UPGRADE_RECONNECT_GRACE_MILLIS
    return RaftComputerUpgradeReconnect(inFlight, reconnecting = !graceElapsed, overdue = graceElapsed)
}

/** Web `UpgradeRefusal`, mapped from the route's code (never its text). */
@RaftCoreInternalApi enum class RaftComputerUpgradeRefusal { WebUpgradeOff, TooOld, NotAllowed, ManagedByDesktop, SystemService, Unknown }

@RaftCoreInternalApi fun raftComputerUpgradeRefusal(code: String?): RaftComputerUpgradeRefusal =
    when (code) {
        "remote_upgrade_disabled" -> RaftComputerUpgradeRefusal.WebUpgradeOff
        "computer_remote_upgrade_unsupported" -> RaftComputerUpgradeRefusal.TooOld
        "computer_broadcast_not_eligible" -> RaftComputerUpgradeRefusal.NotAllowed
        "computer_managed_by_desktop" -> RaftComputerUpgradeRefusal.ManagedByDesktop
        // The Computer's systemd manager refuses the installer's scope (ready.upgradeScope), on a
        // page loaded before the server knew it (slock #15243).
        "scope_unavailable" -> RaftComputerUpgradeRefusal.SystemService
        else -> RaftComputerUpgradeRefusal.Unknown
    }

/**
 * Scrubs an unrecognized Computer control (upgrade / restart) refusal's server words through the
 * shared 4-tier resolver while blocking synthetic non-4xx local error codes without running
 * substring heuristics over legitimate 4xx wire codes.
 */
@RaftCoreInternalApi fun computerControlRefusalServerMessageOrNull(
    code: String?,
    serverMessage: String?,
    traceId: String?,
): String? {
    val normalized = code?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    val isSynthetic5xx = normalized.startsWith("http_5") && normalized.length == 8 && normalized.substring(5).all(Char::isDigit)
    if (
        normalized == "http_0" ||
        normalized.startsWith("http_-") ||
        normalized == "http_401" ||
        isSynthetic5xx ||
        normalized == "auth_required" ||
        normalized == "server_unavailable" ||
        normalized == "machine_offline" ||
        normalized == "machine_offline_replay" ||
        normalized == "settings_unavailable" ||
        normalized == "malformed_response"
    ) {
        return null
    }
    val resolved =
        resolveServerRefusal(
            ServerRefusalInput(
                status = null,
                code = normalized,
                serverMessage = serverMessage,
                traceId = traceId,
            ),
        ) { _, _ -> null }
    return (resolved as? ResolvedServerRefusal.ServerWords)?.message
}

/** The Computer card's one state: a status sentence and exactly one next step (web `cardState`). */
@RaftCoreInternalApi sealed interface RaftComputerCardState {
    data object Reinstall : RaftComputerCardState
    data object Reading : RaftComputerCardState
    data object CannotCheck : RaftComputerCardState
    data object UpToDate : RaftComputerCardState
    /** [waitingAgents]: the Computer first waits for this many of this server's agents (0: the plain copy). */
    data class Upgrading(val version: String, val waitingAgents: Int = 0) : RaftComputerCardState
    data class OneClick(val version: String) : RaftComputerCardState
    data class ManualUpgrade(val version: String) : RaftComputerCardState
    /**
     * Web `systemService` (slock #15243): the Computer runs as a systemd system service whose
     * manager refuses the scope a web upgrade's installer needs; no Upgrade, the steps on the
     * machine instead (stop the service, run the install command, start it again).
     */
    data class SystemService(val version: String) : RaftComputerCardState
    data class Commands(val version: String, val refusedNotAllowed: Boolean) : RaftComputerCardState
    /** Raft Desktop's bundled Computer (policy or refusal `managed_by_desktop`): Desktop updates it. */
    data object ManagedByDesktop : RaftComputerCardState
}

/** Everything the Computer card and the version notice decide from, resolved once per composition. */
@RaftCoreInternalApi data class RaftComputerUpgradeModel(
    val fact: RaftComputerVersionFact,
    val tier: RaftComputerVersionTier,
    val card: RaftComputerCardState,
    val refusal: RaftComputerUpgradeRefusal?,
    val refusalMessage: String? = null,
    val refusalTraceId: String? = null,
    val reconnect: RaftComputerUpgradeReconnect,
    /** The last web upgrade failed or got no answer, and the Computer is still below its target. */
    val requestOutcome: SettingsComputerUpgradeRequestSnapshot?,
    /** The server's broadcast gate is open (it reads the same `remote_computer_upgrade_v2` flag). */
    val webUpgradeOn: Boolean,
    /** Release notes of exactly the version the card offers, when the server has them. */
    val releaseNotes: SettingsComputerReleaseNotesSnapshot?,
    /**
     * Web `recommendRepair` (#proj-raft-computer task #34, slock #15061): the installer state needs
     * a repair run — either from `installerRepairHint` or from an active failed upgrade whose
     * `failureHint` is `earlier_recovery_pending` — so the install command is recommended beside
     * the offered one-click Upgrade, which stays.
     */
    val recommendRepair: Boolean = false,
    /**
     * Web `upgradeFailureHint` (`ComputerUpgradeUnitFailureHint`): the last web upgrade failed on
     * a systemd unit (`unsafe_kill_mode` or `installation_held`); shown beside an offered Upgrade
     * while the Computer still runs the version it failed on. `earlier_recovery_pending` sets
     * [recommendRepair] instead and leaves this null.
     */
    val upgradeFailureHint: SettingsComputerUpgradeFailureHintSnapshot? = null,
    /**
     * Web `upgradeDiskFull` (`ComputerUpgradeDiskFull`, slock #16536): the last web upgrade failed
     * for lack of disk space while the Computer still runs the version it failed on. Shown instead
     * of the generic failure without the manual install command; clears [upgradeFailureHint] and
     * [recommendRepair].
     */
    val upgradeDiskFull: SettingsComputerUpgradeDiskFullSnapshot? = null,
)

@RaftCoreInternalApi fun raftComputerUpgradeModel(
    computer: SettingsComputerSnapshot,
    control: SettingsComputerControlState,
    nowMillis: Long,
): RaftComputerUpgradeModel {
    val fact = raftComputerVersionFact(computer)
    val tier = raftComputerVersionTier(computer, nowMillis)
    val reconnect = raftComputerUpgradeReconnect(computer, control.upgradeAccepted, nowMillis)
    val activeRefusal =
        control.upgradeRefusal
            ?.takeIf { it.machineId == computer.id && it.availabilityKey == settingsComputerUpgradeAvailabilityKey(computer) }
    val refusal = activeRefusal?.let { raftComputerUpgradeRefusal(it.code) }
    val refusalMessage =
        if (refusal == RaftComputerUpgradeRefusal.Unknown) {
            computerControlRefusalServerMessageOrNull(
                code = activeRefusal.code,
                serverMessage = activeRefusal.serverMessage,
                traceId = activeRefusal.traceId,
            )
        } else {
            null
        }
    val refusalTraceId = activeRefusal?.traceId
    val submittingVersion = control.upgradeSubmitting?.takeIf { it.machineId == computer.id }?.targetVersion
    val remoteUpgradeSupported = (computer.remoteUpgradeSupported ?: raftIsRemoteUpgradeSupported(computer.computerVersion)) == true
    val policy = computer.broadcastPolicy
    val broadcastGated = policy?.reasonCode == "broadcast_disabled" || policy?.reasonCode == "broadcast_gate_unavailable"
    val webUpgradeOn = !broadcastGated
    val oneClickTarget = policy?.takeIf { computer.upgradeAvailable && it.eligible }?.targetVersion
    val inFlight = reconnect.inFlight
    val card =
        when {
            // A pending server upgrade already in flight keeps the card consistent with the row's
            // "Updating to v..." header (toRaftComputerRow gives updating precedence over tier).
            fact is RaftComputerVersionFact.Outdated && inFlight != null ->
                RaftComputerCardState.Upgrading(inFlight.targetVersion, raftComputerUpgradeWaitingAgents(inFlight))
            tier is RaftComputerVersionTier.Notice && tier.reinstall -> RaftComputerCardState.Reinstall
            fact is RaftComputerVersionFact.Unknown -> RaftComputerCardState.Reading
            fact is RaftComputerVersionFact.CannotCheck -> RaftComputerCardState.CannotCheck
            fact is RaftComputerVersionFact.Current -> RaftComputerCardState.UpToDate
            fact is RaftComputerVersionFact.Outdated -> {
                val version = fact.availableVersion
                when {
                    submittingVersion != null -> RaftComputerCardState.Upgrading(submittingVersion)
                    policy?.reasonCode == "managed_by_desktop" || refusal == RaftComputerUpgradeRefusal.ManagedByDesktop ->
                        RaftComputerCardState.ManagedByDesktop
                    refusal == RaftComputerUpgradeRefusal.NotAllowed -> RaftComputerCardState.Commands(version, refusedNotAllowed = true)
                    refusal == RaftComputerUpgradeRefusal.SystemService -> RaftComputerCardState.SystemService(version)
                    refusal == RaftComputerUpgradeRefusal.WebUpgradeOff || refusal == RaftComputerUpgradeRefusal.TooOld ->
                        RaftComputerCardState.Commands(version, refusedNotAllowed = false)
                    !remoteUpgradeSupported -> RaftComputerCardState.ManualUpgrade(version)
                    webUpgradeOn && oneClickTarget != null ->
                        if (computer.upgradeScopeRefused) {
                            RaftComputerCardState.SystemService(version)
                        } else {
                            RaftComputerCardState.OneClick(oneClickTarget)
                        }
                    else -> RaftComputerCardState.Commands(version, refusedNotAllowed = false)
                }
            }
            else -> RaftComputerCardState.Reading
        }
    val row = computer.upgradeRequest
    val version = computer.computerVersion?.trim()?.takeIf { it.isNotBlank() && raftIsComputerSemver(it) }
    val requestOutcome =
        if (row != null && version != null && (row.state == "failed" || row.state == "no_response") &&
            raftIsComputerSemver(row.targetVersion) && raftCompareComputerVersions(version, row.targetVersion) < 0
        ) {
            row
        } else {
            null
        }
    val releaseNotes =
        (fact as? RaftComputerVersionFact.Outdated)?.let { outdated ->
            computer.latestComputerReleaseNotes?.takeIf { it.version == outdated.availableVersion }
        }
    // Web computerUpgradeHints (slock #15061, #16536): diskFull clears failureHint and repair advice
    // (freeing space is the way past it; the install command would fail the same way). Otherwise
    // earlier_recovery_pending turns on repair advice rather than the systemd-unit failure hint,
    // clearing once the Computer moves off the version it failed on or a newer request replaces it.
    val activeFailedRequest =
        row?.takeIf {
            card is RaftComputerCardState.OneClick && requestOutcome != null && it.state == "failed" &&
                (it.observedVersion == null || it.observedVersion == computer.computerVersion)
        }
    val upgradeDiskFull = activeFailedRequest?.diskFull
    val activeFailureHint = if (upgradeDiskFull != null) null else activeFailedRequest?.failureHint
    val installerRepairHint = computer.installerRepairHint == "unrecovered_operation"
    val (upgradeFailureHint, recommendRepair) =
        if (card !is RaftComputerCardState.OneClick || upgradeDiskFull != null) {
            null to false
        } else {
            when (activeFailureHint?.reason) {
                "earlier_recovery_pending" -> null to true
                "unsafe_kill_mode", "installation_held" -> activeFailureHint to installerRepairHint
                else -> null to installerRepairHint
            }
        }
    return RaftComputerUpgradeModel(
        fact = fact,
        tier = tier,
        card = card,
        refusal = refusal,
        refusalMessage = refusalMessage,
        refusalTraceId = refusalTraceId,
        reconnect = reconnect,
        requestOutcome = requestOutcome,
        webUpgradeOn = webUpgradeOn,
        releaseNotes = releaseNotes,
        recommendRepair = recommendRepair,
        upgradeFailureHint = upgradeFailureHint,
        upgradeDiskFull = upgradeDiskFull,
    )
}

/** Shared `pickComputerReleaseNotesText`: the UI language's notes first (Chinese for `zh*`), else the other. */
@RaftCoreInternalApi fun raftComputerReleaseNotesText(notes: SettingsComputerReleaseNotesSnapshot?, languageTag: String?): String? {
    if (notes == null) return null
    val chinese = languageTag?.trim()?.lowercase()?.startsWith("zh") == true
    return if (chinese) notes.zhCn ?: notes.en else notes.en ?: notes.zhCn
}
