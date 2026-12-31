package build.raft.app

import build.raft.app.data.COMPUTER_ACTION_DELETE
import build.raft.app.data.ComputerLoginStep
import build.raft.app.data.ComputerLoginStepAction
import build.raft.app.data.ComputerReadinessAttention
import build.raft.app.data.ComputerReadinessSnapshot
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.isComputerRestartingWindow
import build.raft.app.data.isComputerUpdatingWindow
import build.raft.app.data.ScreenError
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputerAgentSnapshot
import build.raft.app.data.SettingsComputerCommandContext
import build.raft.app.data.SettingsComputerCreatorSnapshot
import build.raft.app.data.SettingsComputerDetailSnapshot
import build.raft.app.data.SettingsComputerSizeStatusSnapshot
import build.raft.app.data.SettingsComputerRestartProgress
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SettingsComputerUpgradeFailureHintSnapshot
import build.raft.app.data.SettingsComputersSnapshot
import build.raft.app.data.SettingsSectionErrorSnapshot
import build.raft.app.data.SharedSettingsActionState
import build.raft.app.data.SharedSettingsDestination
import build.raft.app.data.SharedSettingsState
import build.raft.app.format.RaftFormat
import build.raft.app.label
import build.raft.app.model.ComputerRestartDone
import build.raft.app.model.MemberKind
import build.raft.app.model.MillisPerDay
import build.raft.app.model.MillisPerHour
import build.raft.app.model.MillisPerMinute
import build.raft.app.model.RaftRelativeTimeUnit
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.thread.label
import build.raft.app.model.MemberProfile
import build.raft.app.data.ServerRuntimeCatalog
import build.raft.app.data.RUNTIME_USAGE_RESET_FLOOR_MS
import build.raft.app.data.RuntimeAccountUsageAccount
import build.raft.app.data.RuntimeAccountUsageHealth
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageProvider
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeAccountUsageWindowScope
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.data.allModels
import build.raft.app.data.carriedByCredits
import build.raft.app.data.modelScoped
import build.raft.app.model.avatarWireValueForAvatarSlot
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.getModelLabel
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope

/*
 * Locale-free state mapping for the native Computers settings pages
 * ([RaftSettingsComputersScreen], [RaftSettingsComputerDetailScreen]). Everything here is a pure
 * function of the shared settings store state, so the list/detail/error decisions are unit tested
 * without composing UI; the screens only resolve the string resources.
 */

/** What runs on the machine: the Raft Computer app, or the bare `raft-daemon`. */
internal enum class RaftComputerKind { Computer, Daemon }

/** One computer as the list and the detail header show it. */
internal data class RaftComputerRowModel(
    val id: String,
    val name: String,
    val online: Boolean,
    val kind: RaftComputerKind,
    /** The running Computer / daemon version, or null when the machine never reported one. */
    val version: String?,
    /**
     * The server's policy-aware `computerUpgradeAvailable` decision for a managed Computer (web
     * `shouldShowComputerUpgradeIndicator`); a bare daemon never shows an update.
     */
    val updateAvailable: Boolean,
    /** `hostname · OS`, or null when neither is known. */
    val hostDetail: String?,
    val description: String?,
    val runtimes: List<String>,
    /** Last heartbeat (ISO timestamp) for an offline machine; null while online. */
    val lastSeenAt: String?,
    /** The OS as one fact (web `computerOsName`): the Linux release, else macOS / Windows; null otherwise. */
    val osName: String? = null,
    /** What follows the version on the card's facts line (web `ComputerRowVersionFact`); null for nothing. */
    val versionNotice: RaftComputerVersionNotice? = null,
    /** The light on the device icon's corner (web `ComputerRowStatusDot`). */
    val dot: RaftComputerDot = if (online) RaftComputerDot.Online else RaftComputerDot.Offline,
    /**
     * A web upgrade is in flight (the machines row's `upgradeRequest` is `pending` or `readiness`
     * carries `computer_updating`): the Computer is updating, in progress, even while it restarts
     * offline (raft-design patterns/status.md: "Updating…", yellow, never "Offline").
     */
    val updating: Boolean = false,
    /**
     * Planned restart window (`readiness` carries `computer_restarting`, slock #14554 / #14587):
     * yellow light and "Restarting…", kept out of the offline outage section while the window holds.
     */
    val restarting: Boolean = false,
    /** Online with less than 10% and under 20 GiB free (shared `isMachineDiskLow`): the "Low disk" badge. */
    val diskLow: Boolean = false,
    /** Web `liveDiskStatus` as the card's meter: online and reported only; warns when [diskLow]. */
    val disk: RaftComputerResourceMeter? = null,
    /** Web `liveMemoryStatus` as the card's meter: online and reported only; never warns. */
    val memory: RaftComputerResourceMeter? = null,
    /** The viewer may read this computer's runtime usage (the detail page's rule). */
    val canViewRuntimeUsage: Boolean = false,
    /**
     * Computer owner v1 (web `ComputerOwnerLabel`): the recorded owner, "Owner: <name>"; null reads
     * "Public (no owner)" or "No owner" when [hasAllowedUsersList] is true (slock #20374).
     */
    val owner: RaftComputerCreatorModel? = null,
    /** True while a placement list limits this Computer (`allowedUserIds != null`, including `[]`, slock #20374). */
    val hasAllowedUsersList: Boolean = false,
    /** Member-added Computer (`placementEditor == "attacher"`, slock #20326), for `RaftComputerAudience`. */
    val isMemberOwnComputer: Boolean = false,
    /** Placement allowlist user ids (`allowedUserIds`), for `RaftComputerAudience`. */
    val allowedUserIds: List<String>? = null,
    /** Live attacher summary (`creator`), for `RaftComputerAudience`. */
    val creator: SettingsComputerCreatorSnapshot? = null,
    /** Machine registrant user id (`machines.userId`), fallback attacher for `RaftComputerAudience`. */
    val creatorUserId: String? = null,
    /** The machine logins that hold agents and need a step (server `attention`, slock #14602): the usage cells' "Verify" / "Sign in". */
    val loginSteps: List<ComputerLoginStep> = emptyList(),
    /** True when all Computers of this machine were revoked (server `revocation != null && !isComputer`, slock #16468). */
    val revoked: Boolean = false,
    /** Server `hostProvider` ("hetzner", "aws", ...), for Cloud device icon parity (web `ComputerDeviceIcon`). */
    val hostProvider: String? = null,
    /** Server `deviceClass` ("laptop", "server", "desktop", ...), for device icon parity (web `ComputerDeviceIcon`). */
    val deviceClass: String? = null,
    /**
     * Server `sameMachineGroup` (slock #10082, `computer_host_identity_v0`): opaque per-response
     * label shared by Computers running on the same physical machine; null when alone or when the
     * flag is off / older server. Compare only, never display.
     */
    val sameMachineGroup: String? = null,
    /** Server `attention` summary (slock #14587 / #14602): drives the orange dot tooltip/semantics and header attention count. */
    val attention: ComputerReadinessAttention? = null,
    /** Server `readiness` projection (slock #14554 / #14587 / #14602): Restarting/Updating windows and per-runtime readiness. */
    val readiness: ComputerReadinessSnapshot? = null,
    /** Cloud Computer state (`MachineCloudStateFields`, slock #20235): `asleep`, `waking`, `error`, `running`, etc.; null when absent. */
    val cloudState: String? = null,
)

/**
 * Web `computerDeviceShape` + `ComputerDeviceIcon.tsx:6-11`:
 * recognized cloud `hostProvider` -> Cloud, `deviceClass == "laptop"` -> Laptop,
 * `deviceClass == "server"` (or bare daemon when `deviceClass` is absent) -> Server,
 * otherwise (desktop / monitor / unknown) -> Monitor.
 */
internal fun raftComputerDeviceIconName(
    kind: RaftComputerKind,
    hostProvider: String?,
    deviceClass: String?,
): RaftLucideIconName {
    val provider = hostProvider?.trim()?.lowercase()
    if (provider != null && provider in RAFT_HOST_PROVIDER_LABELS) {
        return RaftLucideIconName.Cloud
    }
    return when (deviceClass?.trim()?.lowercase()) {
        "laptop" -> RaftLucideIconName.Laptop
        "server" -> RaftLucideIconName.Server
        "desktop", "monitor" -> RaftLucideIconName.Monitor
        else -> if (kind == RaftComputerKind.Daemon) RaftLucideIconName.Server else RaftLucideIconName.Monitor
    }
}

/**
 * A disk or memory on a card (web `RackResource`): "62% used" over a bar. A Progress, not a Meter
 * (web: a disk or memory is not an allowance that resets): the disk warns by the low-disk rule,
 * memory never does. [availableBytes] and [totalBytes] are the report, for the line's
 * "free of total" (web `agent.migration.target.diskDetail` in its tooltip).
 */
internal data class RaftComputerResourceMeter(
    val percentUsed: Int,
    val warn: Boolean,
    val availableBytes: Double,
    val totalBytes: Double,
)

/** Web `resourceUsedPercent` of a reported size; null when there is no readable report. */
internal fun SettingsComputerSizeStatusSnapshot.toRaftComputerResourceMeter(warn: Boolean): RaftComputerResourceMeter? {
    if (totalBytes <= 0.0) return null
    val percent = kotlin.math.floor((1.0 - availableBytes / totalBytes) * 100.0 + 0.5).toInt().coerceIn(0, 100)
    return RaftComputerResourceMeter(percentUsed = percent, warn = warn, availableBytes = availableBytes, totalBytes = totalBytes)
}

/**
 * A disk's "free of total" in decimal units (web `formatDiskSizeBytes`, botiverse/slock #14306: as
 * macOS Finder says them), a memory's in binary ones (web `formatFileSizeBytes`): the two sizes for
 * `settings_computers_rack_resource_detail` / `settings_computers_disk_low_detail`.
 */
internal enum class RaftComputerResourceKind { Disk, Memory }

internal fun RaftComputerResourceMeter.freeAndTotal(kind: RaftComputerResourceKind): Pair<String, String> =
    when (kind) {
        RaftComputerResourceKind.Disk -> RaftFormat.diskBytes(availableBytes) to RaftFormat.diskBytes(totalBytes)
        RaftComputerResourceKind.Memory -> RaftFormat.bytes(availableBytes) to RaftFormat.bytes(totalBytes)
    }

/**
 * What follows the version on the facts line (raft-design patterns/status.md, one word for each
 * state): the update in flight, the version floor, else a newer version.
 */
internal sealed interface RaftComputerVersionNotice {
    /** "Update available" ([version] is the newer one; the line no longer points at it with an arrow). */
    data class Available(val version: String) : RaftComputerVersionNotice

    /** "Update required": below the floor, whether an upgrade ([reinstall] false) or a reinstall gets past it. */
    data class BelowFloor(val reinstall: Boolean) : RaftComputerVersionNotice

    /** "Updating to v{version}" (or "Updating…" when [version] is blank): a web upgrade or readiness updating window is in flight. */
    data class Updating(val version: String) : RaftComputerVersionNotice

    /** "Restarting…": a planned restart window (`readiness.primary.code == "computer_restarting"`). */
    data object Restarting : RaftComputerVersionNotice
}

/**
 * The device icon's light (raft-design patterns/status.md, slock #14587): yellow [Updating] /
 * [Restarting] while an update or planned restart is in flight; orange [Attention] when the server
 * reports `attention.count > 0` (tooltip lists each item); orange [Upgrade] on older servers while
 * Update available or Update required waits; else the computer's presence.
 */
internal enum class RaftComputerDot { Online, Offline, Upgrade, Attention, Updating, Restarting }

/** Web `upgradeRequest.state === "pending"` or `readiness` `computer_updating` on a managed Computer. */
internal fun SettingsComputerSnapshot.raftComputerUpdating(nowMillis: Long? = null): Boolean {
    if (!isComputer) return false
    val pendingUpgrade = upgradeRequest?.state == "pending"
    return pendingUpgrade || readiness.isComputerUpdatingWindow(nowMillis)
}

/** Planned restart window (`readiness` `computer_restarting`) while offline and not updating. */
internal fun SettingsComputerSnapshot.raftComputerRestarting(nowMillis: Long? = null): Boolean =
    isComputer && !online && !raftComputerUpdating(nowMillis) && readiness.isComputerRestartingWindow(nowMillis)

/** Why a runtime the computer could run isn't detected on it (web `runtimeAvailabilitySuffix`). */
internal enum class RaftComputerRuntimeAvailability {
    Detected,

    /** The computer looks for a binary and didn't find it. */
    NotInstalled,

    /** A runtime with no binary (built into the Computer): the computer's version predates it. */
    UpdateComputer,
}

internal data class RaftComputerRuntimeChip(
    val id: String,
    val name: String,
    val availability: RaftComputerRuntimeAvailability,
)

/**
 * Web MachineDetailPanel "Detected Runtimes": every runtime a computer can run
 * (`getMachineRuntimeDisplayOptions`: supported, not deprecated), in catalog order, each
 * marked detected or why not, so the row shows what is missing as well as what is there.
 * The runtimes are [catalog]'s: the computer's own server's ([rememberServerRuntimeCatalog]).
 */
internal fun raftComputerRuntimeChips(
    detected: List<String>,
    catalog: ServerRuntimeCatalog,
): List<RaftComputerRuntimeChip> =
    catalog.runtimes.filter { it.supported && !it.deprecated }.map { runtime ->
        RaftComputerRuntimeChip(
            id = runtime.id,
            name = runtime.displayName,
            availability =
                when {
                    runtime.id in detected -> RaftComputerRuntimeAvailability.Detected
                    runtime.binary.isEmpty() -> RaftComputerRuntimeAvailability.UpdateComputer
                    else -> RaftComputerRuntimeAvailability.NotInstalled
                },
        )
    }

internal sealed interface RaftComputersListModel {
    data object Loading : RaftComputersListModel

    data class Failed(val failure: RaftComputersFailure) : RaftComputersListModel

    data class Empty(
        val canAddComputer: Boolean,
        /** True when the viewer's server role manages machines (`owner` / `admin`; web `capabilities.createAgents`). */
        val canManageServer: Boolean = false,
    ) : RaftComputersListModel

    data class Content(
        val rows: List<RaftComputerRowModel>,
        val onlineCount: Int,
        val canAddComputer: Boolean,
        /** True when the viewer's server role manages machines (`owner` / `admin`; web `seesMembers`). */
        val canManageServer: Boolean = false,
        /** The rows' machines, for each card's next step ([raftComputerRackAction]). */
        val computers: List<SettingsComputerSnapshot> = emptyList(),
        /** For an offline card's restart command; null while the session has no server slug. */
        val commandContext: SettingsComputerCommandContext? = null,
    ) : RaftComputersListModel
}

/** A load that produced no page: an error the user can retry, or a permission wall. */
internal data class RaftComputersFailure(
    val noAccess: Boolean,
    val retryable: Boolean,
    val code: String,
    val screenError: ScreenError? = null,
    val permissionBlocker: PermissionBlocker? = null,
)

internal fun raftComputersListModel(
    state: ScreenLoadState<SettingsComputersSnapshot>,
    nowMillis: Long? = null,
): RaftComputersListModel =
    when (state) {
        ScreenLoadState.Loading -> RaftComputersListModel.Loading
        is ScreenLoadState.Error -> RaftComputersListModel.Failed(state.error.toComputersFailure())
        is ScreenLoadState.NoPermission -> RaftComputersListModel.Failed(state.blocker.toComputersFailure())
        // The repository answers Empty when no server is selected or the server has no machine
        // list; neither offers an add-computer entry, which needs a loaded server snapshot.
        is ScreenLoadState.Empty -> RaftComputersListModel.Empty(canAddComputer = false)
        is ScreenLoadState.Content -> {
            val snapshot = state.data
            if (snapshot.computers.isEmpty()) {
                RaftComputersListModel.Empty(
                    canAddComputer = snapshot.canAddComputer,
                    canManageServer = snapshot.canManageServer,
                )
            } else {
                val rows = snapshot.computers.map { it.toRaftComputerRow(nowMillis) }
                RaftComputersListModel.Content(
                    rows = rows,
                    onlineCount = rows.count { it.online },
                    canAddComputer = snapshot.canAddComputer,
                    canManageServer = snapshot.canManageServer,
                    computers = snapshot.computers,
                    commandContext = snapshot.commandContext,
                )
            }
        }
    }

/**
 * Web `getComputerAvailableVersion`: the newer version a Computer row points at (`→ v1.0.53`), or
 * null. The version comparison, plus the server's eligible verdict for a Computer whose version
 * the app has not received.
 */
internal fun raftComputerAvailableVersion(computer: SettingsComputerSnapshot): String? {
    if (!computer.isComputer) return null
    val fact = raftComputerVersionFact(computer)
    if (fact is RaftComputerVersionFact.Outdated) return fact.availableVersion
    val policy = computer.broadcastPolicy
    if (fact == RaftComputerVersionFact.Unknown && computer.upgradeAvailable && policy?.eligible == true) {
        return policy.targetVersion?.trim()?.takeIf { it.isNotBlank() }
    }
    return null
}

/**
 * Web `computerOsName`: the reported release ("Ubuntu 24.04", Linux only), else "macOS" / "Windows"
 * from the platform (`darwin arm64`, `win32 x64`); null for anything else, so the line shows no OS.
 */
internal fun raftComputerOsName(osRelease: String?, platform: String?): String? {
    osRelease?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
    val os = platform?.trim()?.lowercase().orEmpty()
    return when {
        os.startsWith("darwin") -> "macOS"
        os.startsWith("win") -> "Windows"
        else -> null
    }
}

/** Shared `MACHINE_DISK_LOW_FREE_PERCENT`. */
internal const val RAFT_COMPUTER_DISK_LOW_FREE_PERCENT = 10.0

/** Shared `MACHINE_DISK_LOW_MAX_AVAILABLE_BYTES` (20 GiB). */
internal const val RAFT_COMPUTER_DISK_LOW_MAX_AVAILABLE_BYTES = 20.0 * 1024 * 1024 * 1024

/** Web `machineDiskLowPresentation != null`: online, and under both the percent and the size bound. */
internal fun raftComputerDiskLow(computer: SettingsComputerSnapshot): Boolean {
    val disk = computer.diskStatus ?: return false
    if (!computer.online || disk.totalBytes <= 0.0) return false
    return disk.availableBytes < RAFT_COMPUTER_DISK_LOW_MAX_AVAILABLE_BYTES &&
        disk.availableBytes / disk.totalBytes * 100.0 < RAFT_COMPUTER_DISK_LOW_FREE_PERCENT
}

internal fun SettingsComputerSnapshot.toRaftComputerRow(nowMillis: Long? = null): RaftComputerRowModel {
    val kind = if (isComputer) RaftComputerKind.Computer else RaftComputerKind.Daemon
    val version =
        when (kind) {
            RaftComputerKind.Computer -> computerVersion?.trim()?.takeIf { it.isNotBlank() }
            RaftComputerKind.Daemon -> daemonVersion.trim().takeIf { it.isNotBlank() }
        }
    val availableVersion = raftComputerAvailableVersion(this)
    val tier = raftComputerVersionTier(this)
    val updating = raftComputerUpdating(nowMillis)
    val restarting = raftComputerRestarting(nowMillis)
    val computerAttention = attention
    val computerReadiness = readiness
    val pendingTarget = upgradeRequest?.takeIf { it.state == "pending" }?.targetVersion.orEmpty()
    val versionNotice =
        when {
            updating -> RaftComputerVersionNotice.Updating(pendingTarget)
            restarting -> RaftComputerVersionNotice.Restarting
            tier is RaftComputerVersionTier.Notice -> RaftComputerVersionNotice.BelowFloor(reinstall = tier.reinstall)
            availableVersion != null -> RaftComputerVersionNotice.Available(availableVersion)
            else -> null
        }
    return RaftComputerRowModel(
        id = id,
        name = name.trim().ifBlank { id },
        online = online,
        kind = kind,
        version = version,
        updateAvailable = kind == RaftComputerKind.Computer && upgradeAvailable,
        hostDetail =
            listOfNotNull(hostname?.trim()?.takeIf { it.isNotBlank() }, platform?.trim()?.takeIf { it.isNotBlank() })
                .joinToString(" · ")
                .takeIf { it.isNotBlank() },
        description = description?.trim()?.takeIf { it.isNotBlank() },
        runtimes = runtimes.map { it.trim() }.filter { it.isNotBlank() }.distinct(),
        lastSeenAt = if (online) null else (lastHeartbeat ?: lastSeenLabel)?.trim()?.takeIf { it.isNotBlank() },
        osName = raftComputerOsName(osRelease, platform),
        versionNotice = versionNotice,
        dot =
            when {
                updating -> RaftComputerDot.Updating
                restarting -> RaftComputerDot.Restarting
                computerAttention != null && computerAttention.count > 0 -> RaftComputerDot.Attention
                kind == RaftComputerKind.Computer && versionNotice != null -> RaftComputerDot.Upgrade
                online -> RaftComputerDot.Online
                else -> RaftComputerDot.Offline
            },
        diskLow = raftComputerDiskLow(this),
        disk = diskStatus?.takeIf { online }?.toRaftComputerResourceMeter(warn = raftComputerDiskLow(this)),
        memory = memoryStatus?.takeIf { online }?.toRaftComputerResourceMeter(warn = false),
        canViewRuntimeUsage = canViewRuntimeUsage,
        owner = raftComputerOwner(this),
        hasAllowedUsersList = hasAllowedUsersList,
        isMemberOwnComputer = isMemberOwnComputer,
        allowedUserIds = allowedUserIds,
        creator = creator,
        creatorUserId = creatorUserId,
        updating = updating,
        restarting = restarting,
        loginSteps = loginSteps,
        revoked = !isComputer && revocation != null,
        hostProvider = hostProvider,
        deviceClass = deviceClass,
        sameMachineGroup = sameMachineGroup?.trim()?.takeIf { it.isNotBlank() },
        attention = computerAttention,
        readiness = computerReadiness,
        cloudState = cloudState?.trim()?.takeIf { it.isNotBlank() },
    )
}

/** Web `machine.ownerUserId ? machine.owner ?? null : null`: the owner to show, or null for Public. */
internal fun raftComputerOwner(computer: SettingsComputerSnapshot): RaftComputerCreatorModel? =
    computer.ownerUserId?.trim()?.takeIf { it.isNotBlank() }?.let { computer.owner?.toRaftComputerCreator() }

/** One person the Transfer owner dialog offers (web `TransferComputerOwnerDialog` `people`). */
internal data class RaftComputerOwnerCandidate(val id: String, val name: String, val isYou: Boolean)

/**
 * Web `TransferComputerOwnerDialog`: the server's members who are not Guests, never the current
 * owner (agents are not members); the server checks the same. In roster order.
 */
internal fun raftComputerOwnerCandidates(
    members: List<MemberProfile>,
    ownerUserId: String?,
    currentUserId: String?,
): List<RaftComputerOwnerCandidate> {
    val owner = ownerUserId?.trim()?.takeIf { it.isNotBlank() }
    val me = currentUserId?.trim()?.takeIf { it.isNotBlank() }
    val seen = HashSet<String>()
    return members.mapNotNull { member ->
        val id = member.id.value.trim()
        if (member.kind != MemberKind.Human || id.isBlank() || id == owner) return@mapNotNull null
        if (member.membershipStatus != null && member.membershipStatus != "active") return@mapNotNull null
        if (member.serverRole?.trim()?.lowercase() == "guest") return@mapNotNull null
        if (!seen.add(id)) return@mapNotNull null
        RaftComputerOwnerCandidate(id = id, name = member.displayName.trim().ifBlank { member.handle }, isYou = id == me)
    }
}

/** The dialog's Combobox filter: a case-insensitive match on the shown name; blank shows everyone. */
internal fun raftComputerOwnerCandidatesMatching(candidates: List<RaftComputerOwnerCandidate>, query: String): List<RaftComputerOwnerCandidate> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return candidates
    return candidates.filter { it.name.lowercase().contains(needle) }
}

/** A usage column on a card (web `RackUsageColumn`): one provider's account, named by [runtimeId]. */
internal data class RaftRackUsageColumn(val provider: RuntimeAccountUsageProvider, val runtimeId: String)

/** Web `RackRuntimeColumns` of one computer: a line per usage provider, then Other runtimes. */
internal data class RaftRackRuntimeColumns(val usage: List<RaftRackUsageColumn>, val other: List<String>)

/**
 * Web `rackRuntimeColumns([machine])`: the computer's runtimes in [catalogOrder] (unknown ids
 * last, by id); the first runtime of each usage provider names its line (Kimi Code and Kimi CLI
 * share Kimi's), every runtime that reports no usage is in Other.
 */
internal fun raftRackRuntimeColumns(runtimes: List<String>, catalogOrder: List<String>): RaftRackRuntimeColumns {
    val index = catalogOrder.withIndex().associate { (position, id) -> id to position }
    val present =
        runtimes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .sortedWith(compareBy<String> { index[it] ?: Int.MAX_VALUE }.thenBy { it })
    val usage = mutableListOf<RaftRackUsageColumn>()
    val other = mutableListOf<String>()
    present.forEach { runtimeId ->
        val provider = RuntimeAccountUsageProvider.forRuntime(runtimeId)
        when {
            provider == null -> other += runtimeId
            usage.none { it.provider == provider } -> usage += RaftRackUsageColumn(provider, runtimeId)
        }
    }
    return RaftRackRuntimeColumns(usage, other)
}

/** Web `RACK_USAGE_WARN_PERCENT` (raft-ui Meter's default `warnAt`, 0.8): warns from 80% used. */
internal const val RAFT_RACK_USAGE_WARN_PERCENT = 80

/** One usage line on a card (web `RackRuntimeCell` without `absent`: a card has no line then). */
internal sealed interface RaftRackUsageCell {
    val column: RaftRackUsageColumn

    /** An account needs attention (sign in again): the warning pixel beside the value or "—". */
    val attention: Boolean

    /** Nothing to read (not allowed, not read yet, missing, failed, or every account needs attention): "—". */
    data class Unavailable(override val column: RaftRackUsageColumn, override val attention: Boolean) : RaftRackUsageCell

    /**
     * The tightest account's share used: [warn] from 80%, [usedUp] at its limit, [stale] dimmed.
     * Used up, [resetsAt] is when that account can be used again (null: not known) and [plan]
     * its plan, for the line's words (web #14058).
     */
    data class Value(
        override val column: RaftRackUsageColumn,
        val used: Int,
        val warn: Boolean,
        val usedUp: Boolean,
        val stale: Boolean,
        override val attention: Boolean,
        val resetsAt: String? = null,
        val plan: String? = null,
        /**
         * Used up, but the account runs on its credits (slock #15374): the line says "On credits"
         * instead of when it is back.
         */
        val onCredits: Boolean = false,
        /** The account reports a model's (or a group of models') own window: the cell's second line (web #14605). */
        val model: RaftRackModelLine? = null,
    ) : RaftRackUsageCell
}

/**
 * Web `RackModelLine` (slock #14605, #14667): the cell's second line, the tightest window the
 * account reports as one model's or a group of models' ("Fable · 40%", "Gemini · 6d"). Display
 * only: whether an agent is blocked is the account's health, never this.
 */
internal data class RaftRackModelLine(
    /** The runtime's own name for the model ("Opus", "Fable") or its group without a trailing "models" ("Gemini"). */
    val name: String,
    /** Whole percent used; 100 once its limit is reached. */
    val used: Int,
    val usedUp: Boolean,
    val resetsAt: String?,
)

/** Web `modelLineName`: a group's name without its trailing "models" ("Claude and GPT models" → "Claude and GPT"). */
private fun RuntimeAccountUsageWindowScope.modelLineName(): String =
    when (this) {
        RuntimeAccountUsageWindowScope.Account -> ""
        is RuntimeAccountUsageWindowScope.Model -> name
        is RuntimeAccountUsageWindowScope.Models -> name.replace(Regex("\\s+models$", RegexOption.IGNORE_CASE), "").ifEmpty { name }
    }

/**
 * Computer detail page Resources section visibility (web `MachineResourcesSection`,
 * botiverse/slock #17338): shown only for an online Computer that reports live disk or memory
 * status (runtime account usage stays in the Info section's Detected runtimes chips below).
 */
internal fun raftComputerDetailShowsResourcesSection(computer: RaftComputerRowModel): Boolean =
    computer.online && (computer.disk != null || computer.memory != null)

/**
 * Web `modelLineOf`: the account's tightest model (or model group) window, or null when it
 * reports none it can read, or nothing but model windows (its first line already counts them).
 * The computer's agents' model groups are not known here, so every group counts (as web does
 * when it cannot tell).
 */
internal fun RuntimeAccountUsageAccount.rackModelLine(): RaftRackModelLine? {
    if (!allModels().modelLine) return null
    var tightest: RaftRackModelLine? = null
    windows.filter { it.modelScoped }.forEach { window ->
        val scope = window.scope ?: return@forEach
        if (window.status == RuntimeAccountUsageWindowStatus.Unavailable) return@forEach
        val usedUp = window.status == RuntimeAccountUsageWindowStatus.LimitReached
        val ratio = window.usedRatio
        if (!usedUp && ratio == null) return@forEach
        val line =
            RaftRackModelLine(
                name = scope.modelLineName(),
                used = if (usedUp) 100 else runtimeUsagePercentUsed(ratio ?: 0.0),
                usedUp = usedUp,
                resetsAt = window.resetsAt,
            )
        val current = tightest
        if (current == null || line.used > current.used || (line.used == current.used && usedUp && !current.usedUp)) tightest = line
    }
    return tightest
}

/**
 * Web `rackLoginStep` (slock #14602): the step a provider's usage line shows instead of its bar,
 * when the Computer's machine login of one of the provider's runtimes holds agents and needs
 * "Verify" or "Sign in" (an item of the server's needs-attention summary). Only a viewer who may
 * see the reason gets the item's code and resource, so anyone else keeps the line as it was. Null
 * when nothing on that login needs a step.
 */
internal fun raftRackLoginStep(
    runtimes: List<String>,
    loginSteps: List<ComputerLoginStep>,
    provider: RuntimeAccountUsageProvider,
): ComputerLoginStepAction? =
    loginSteps.firstOrNull { step ->
        step.runtimeId in runtimes && RuntimeAccountUsageProvider.forRuntime(step.runtimeId) == provider
    }?.action

/**
 * Web `rackUsageTwoLines` (slock #14650): whether [load] draws [provider]'s line in two lines (its
 * tightest account has a model line), for the placeholder the next time it is read. Null for a
 * read that failed or was refused: it says nothing of the line's shape, so nothing is remembered.
 */
internal fun raftRackUsageTwoLines(provider: RuntimeAccountUsageProvider, load: RuntimeAccountUsageLoad): Boolean? {
    if (load !is RuntimeAccountUsageLoad.Loaded) return null
    val cell = raftRackUsageCell(RaftRackUsageColumn(provider, provider.wire), load)
    return (cell as? RaftRackUsageCell.Value)?.model != null
}

/** Web `rackRuntimeCell`'s `unsupported`: this Computer reads no usage for the provider, so it has no line (slock #14667). */
internal val RuntimeAccountUsageLoad?.unsupportedRead: Boolean
    get() = (this as? RuntimeAccountUsageLoad.Loaded)?.read == RuntimeAccountUsageRead.Unsupported

/**
 * Web `rackReset` (slock #14058): how long until a used-up allowance resets, as the rack counts
 * it. Minutes under an hour, hours under 48 hours, then days; counted down (floor, at least 1):
 * 3h 59m left reads 3h, the last minute 1m, 71h 2d. Null when [resetsAt] isn't known, doesn't
 * parse, or has passed (the line then says "Used up").
 */
internal data class RaftRackReset(val unit: RaftRelativeTimeUnit, val count: Int)

internal fun raftRackReset(resetsAt: String?, nowMillis: Long): RaftRackReset? {
    val at = resetsAt?.takeIf { it.isNotBlank() }?.let { parseRaftTimestampEpochMillisOrNull(it, 0) } ?: return null
    if (at <= RUNTIME_USAGE_RESET_FLOOR_MS) return null
    val left = at - nowMillis
    if (left <= 0) return null
    return when {
        left < MillisPerHour -> RaftRackReset(RaftRelativeTimeUnit.Minute, (left / MillisPerMinute).toInt().coerceAtLeast(1))
        left < 48 * MillisPerHour -> RaftRackReset(RaftRelativeTimeUnit.Hour, (left / MillisPerHour).toInt())
        else -> RaftRackReset(RaftRelativeTimeUnit.Day, (left / MillisPerDay).toInt())
    }
}

/**
 * Web `usableAgainAt`: when an account whose windows are at their limit can be used again, the
 * latest of their resets (with the weekly limit still reached, the 5-hour reset frees nothing).
 * Null when any of them doesn't say when it resets or carries an implausible epoch reset.
 */
private fun raftRackUsableAgainAt(resets: List<String?>): String? {
    var latest: String? = null
    var latestMillis = Long.MIN_VALUE
    resets.forEach { reset ->
        val millis =
            reset?.takeIf { it.isNotBlank() }
                ?.let { parseRaftTimestampEpochMillisOrNull(it, 0) }
                ?.takeIf { it > RUNTIME_USAGE_RESET_FLOOR_MS }
                ?: return null
        if (latest == null || millis > latestMillis) {
            latest = reset
            latestMillis = millis
        }
    }
    return latest
}

/** Web `BulkRuntimeUsageSummary` of one account. */
private sealed interface RaftRackAccountSummary {
    /** [onCredits]: the account's credits carry it past the limit (slock #15374). */
    data class Limit(val resetsAt: String?, val onCredits: Boolean = false) : RaftRackAccountSummary

    data class Used(val percent: Int) : RaftRackAccountSummary

    data object Attention : RaftRackAccountSummary
}

/** Web `summarizeRuntimeUsage` of a single account, on the all-models basis (`allModelsUsageAccount`, #14717). */
private fun RuntimeAccountUsageAccount.rackSummary(): RaftRackAccountSummary? = allModels().account.allModelsRackSummary()

private fun RuntimeAccountUsageAccount.allModelsRackSummary(): RaftRackAccountSummary? {
    val limited = windows.filter { it.status == RuntimeAccountUsageWindowStatus.LimitReached }
    if (limited.isNotEmpty()) {
        return RaftRackAccountSummary.Limit(raftRackUsableAgainAt(limited.map { it.resetsAt }), onCredits = limited.all { carriedByCredits(it) })
    }
    if (health != RuntimeAccountUsageHealth.Ok) return RaftRackAccountSummary.Attention
    val ratios = windows.filter { it.status == RuntimeAccountUsageWindowStatus.Ok }.mapNotNull { it.usedRatio }
    if (ratios.isEmpty()) return null
    return RaftRackAccountSummary.Used(runtimeUsagePercentUsed(ratios.max()))
}

/**
 * Web `rackRuntimeCell`: what a provider's line shows from its read ([load] null: not allowed or
 * not read yet). Several accounts: the tightest one (the sheet lists them all); at a tie, a
 * reached limit.
 */
internal fun raftRackUsageCell(column: RaftRackUsageColumn, load: RuntimeAccountUsageLoad?): RaftRackUsageCell {
    val read = (load as? RuntimeAccountUsageLoad.Loaded)?.read as? RuntimeAccountUsageRead.Available
        ?: return RaftRackUsageCell.Unavailable(column, attention = false)
    var tightestUsed: Int? = null
    var tightestLimit: RaftRackAccountSummary.Limit? = null
    var tightestPlan: String? = null
    var tightestAccount: RuntimeAccountUsageAccount? = null
    var attention = false
    read.snapshot.accounts.forEach { account ->
        val summary = account.rackSummary()
        if (summary == RaftRackAccountSummary.Attention) attention = true
        val used =
            when (summary) {
                is RaftRackAccountSummary.Limit -> 100
                is RaftRackAccountSummary.Used -> summary.percent
                else -> null
            } ?: return@forEach
        val limit = summary as? RaftRackAccountSummary.Limit
        val current = tightestUsed
        // At a tie a reached limit wins, and one no credits carry over one they do.
        val limitWins = limit != null && (tightestLimit == null || (tightestLimit?.onCredits == true && !limit.onCredits))
        if (current == null || used > current || (used == current && limitWins)) {
            tightestUsed = used
            tightestLimit = limit
            tightestPlan = build.raft.app.data.formatRuntimePlanName(account.planLabel)
            tightestAccount = account
        }
    }
    val used = tightestUsed ?: return RaftRackUsageCell.Unavailable(column, attention)
    return RaftRackUsageCell.Value(
        column = column,
        used = used,
        warn = used >= RAFT_RACK_USAGE_WARN_PERCENT,
        usedUp = tightestLimit != null,
        stale = read.stale,
        attention = attention,
        resetsAt = tightestLimit?.resetsAt,
        plan = tightestPlan,
        onCredits = tightestLimit?.onCredits == true,
        model = tightestAccount?.rackModelLine(),
    )
}

/**
 * The facts line under a card's name (web ComputersRack card `CardDescription`): online, the OS,
 * the version and its notice; offline, "Offline · Last seen …" instead.
 */
internal sealed interface RaftComputerCardFacts {
    data class Online(
        val osName: String?,
        val kind: RaftComputerKind,
        val version: String?,
        val notice: RaftComputerVersionNotice?,
    ) : RaftComputerCardFacts

    data class Offline(val lastSeenAt: String?, val cloudState: String? = null) : RaftComputerCardFacts
}

/** Online, updating, or in a planned restart window: drawn as present (never an outage). */
internal val RaftComputerRowModel.present: Boolean get() = online || updating || restarting

internal fun RaftComputerRowModel.cardFacts(): RaftComputerCardFacts =
    if (present) {
        RaftComputerCardFacts.Online(osName = osName, kind = kind, version = version, notice = versionNotice)
    } else {
        RaftComputerCardFacts.Offline(lastSeenAt = lastSeenAt, cloudState = cloudState)
    }

/**
 * A card's one next step (web `RackRowAction`), from the detail page's own upgrade and restart
 * state ([raftComputerUpgradeModel], the settings store's `computerControl`). Null: nothing.
 */
internal sealed interface RaftComputerRackAction {
    /**
     * Online, a one-click upgrade waits: "Upgrade to v{version}"; with [hint], a ⚠ beside it says
     * why upgrading from the web may fail (or failed) and gives the install command (web
     * `recommendRepair` / `upgradeFailureHint`). Upgrade stays offered.
     */
    data class Upgrade(val version: String, val hint: RaftComputerRackHint? = null) : RaftComputerRackAction

    /** Online, newer than this version but not upgradable from the app: the install command to run on it. */
    /** [systemService]: web `systemService` (slock #15243), the sheet says to stop the systemd service around the install. */
    data class ManualUpgrade(val version: String, val systemService: Boolean = false) : RaftComputerRackAction

    /** Raft Desktop's own Computer: "Raft Desktop keeps this Computer up to date." */
    data object ManagedByDesktop : RaftComputerRackAction

    /**
     * The upgrade was asked for and is running: "Upgrading…", or "Waiting for N agents on this
     * server…" while the Computer first waits for [waitingAgents] of them (slock #13506).
     */
    data class Upgrading(val waitingAgents: Int = 0) : RaftComputerRackAction

    /** A restart from this page, running or just finished (restarted / why it failed). */
    data class Restarting(val progress: SettingsComputerRestartProgress) : RaftComputerRackAction

    /** Offline: the command that brings it back, with its copy button. */
    data class OfflineRestart(val command: String) : RaftComputerRackAction
}

/** The advisory beside Upgrade: the failure's steps when both apply (they include the install command, which is also the repair). */
internal sealed interface RaftComputerRackHint {
    /** The installer state needs a repair run (web `installerRepairHint`). */
    data class Repair(val version: String) : RaftComputerRackHint

    /** The last web upgrade failed on the machine's systemd unit (web `upgradeFailureHint`). */
    data class UpgradeFailed(val hint: SettingsComputerUpgradeFailureHintSnapshot) : RaftComputerRackHint
}

/**
 * Web `RackRowAction`: only for whoever may manage a managed Computer. Offline, the restart
 * command (none while it restarts for an upgrade); online, a restart in progress first, then the
 * one-click upgrade (with its repair or failure hint), the upgrade in flight, the manual upgrade
 * (the install command to run on the machine), or Raft Desktop's own note. Commands, up to date
 * and the rest show nothing here; its page has them.
 */
internal fun raftComputerRackAction(
    computer: SettingsComputerSnapshot,
    upgrade: RaftComputerUpgradeModel,
    restart: SettingsComputerRestartProgress?,
    commandContext: SettingsComputerCommandContext?,
): RaftComputerRackAction? {
    if (!computer.canManage || !computer.isComputer) return null
    if (!computer.online) {
        if (upgrade.reconnect.reconnecting || computer.raftComputerUpdating() || computer.raftComputerRestarting()) return null
        val command = raftComputerCommands(commandContext, raftComputerCommandPlatform(computer.platform))?.restart ?: return null
        return RaftComputerRackAction.OfflineRestart(command)
    }
    restart?.takeIf { it.machineId == computer.id }?.let { return RaftComputerRackAction.Restarting(it) }
    return when (val card = upgrade.card) {
        is RaftComputerCardState.OneClick ->
            RaftComputerRackAction.Upgrade(
                card.version,
                hint =
                    upgrade.upgradeFailureHint?.let(RaftComputerRackHint::UpgradeFailed)
                        ?: RaftComputerRackHint.Repair(card.version).takeIf { upgrade.recommendRepair },
            )
        is RaftComputerCardState.Upgrading -> RaftComputerRackAction.Upgrading(card.waitingAgents)
        is RaftComputerCardState.ManualUpgrade -> RaftComputerRackAction.ManualUpgrade(card.version)
        is RaftComputerCardState.SystemService -> RaftComputerRackAction.ManualUpgrade(card.version, systemService = true)
        RaftComputerCardState.ManagedByDesktop -> RaftComputerRackAction.ManagedByDesktop
        else -> null
    }
}

/**
 * A Computer card's ⋯ menu (web `RackRowMenu`), top to bottom: Create agent (this computer
 * preselected), Restart while it can take one, then Delete computer, always (the Computer page's
 * own delete confirm; the server has the last word). Null, and no ⋯, for a viewer who may not
 * manage the computer (web `canManageMachine`). Create agent is online only: the dialog can't
 * start on an offline computer and would switch to another, which reads wrong from this
 * computer's own card. [createAgentAvailable] is false while the page has no signed-in owner for
 * the computer's server to create with.
 */
internal enum class RaftComputerCardMenuAction {
    CreateAgent,
    Restart,
    Delete,
}

internal data class RaftComputerCardMenuEntry(
    val action: RaftComputerCardMenuAction,
    val dividerBefore: Boolean = false,
)

internal data class RaftComputerCardMenu(val createAgent: Boolean, val restart: Boolean, val delete: Boolean = true) {
    val isEmpty: Boolean get() = !createAgent && !restart && !delete

    /**
     * Web `RackRowMenu` (menu order v4, botiverse/slock #16225 / `563672da5`): Create agent, then
     * one divider only when followed by Restart or Delete computer; Restart and Delete computer
     * share the second group.
     */
    fun entries(): List<RaftComputerCardMenuEntry> =
        buildList {
            if (createAgent) {
                add(RaftComputerCardMenuEntry(RaftComputerCardMenuAction.CreateAgent))
            }
            var needDividerAfterCreate = createAgent
            fun consumeDivider(): Boolean {
                val divider = needDividerAfterCreate
                needDividerAfterCreate = false
                return divider
            }
            if (restart) {
                add(RaftComputerCardMenuEntry(RaftComputerCardMenuAction.Restart, dividerBefore = consumeDivider()))
            }
            if (delete) {
                add(RaftComputerCardMenuEntry(RaftComputerCardMenuAction.Delete, dividerBefore = consumeDivider()))
            }
        }
}

internal fun raftComputerCardMenu(
    computer: SettingsComputerSnapshot,
    upgrade: RaftComputerUpgradeModel,
    restart: SettingsComputerRestartProgress?,
    createAgentAvailable: Boolean,
): RaftComputerCardMenu? {
    if (!computer.canManage) return null
    val restarting = restart?.takeIf { it.machineId == computer.id }?.done == false
    val canRestart = computer.isComputer && computer.online && upgrade.card !is RaftComputerCardState.Upgrading && !restarting
    return RaftComputerCardMenu(
        createAgent = createAgentAvailable && computer.online && computer.canCreateAgents != false,
        restart = canRestart,
    ).takeUnless { it.isEmpty }
}

/** One agent on a computer card: its avatar opens its profile. */
internal data class RaftComputerCardAgent(
    val id: String,
    val name: String,
    val avatarWireValue: String?,
    val creatorUserId: String? = null,
    val assistantOwnerUserId: String? = null,
)

private const val RAFT_COMPUTER_ID_BADGE_PREFIX = "computer-id:"

/** The computer a member's `computer-id:` badge names (the Members page's grouping); null for none. */
internal fun MemberProfile.raftComputerMachineId(): String? =
    permissionBadges.firstNotNullOfOrNull { badge ->
        badge.removePrefix(RAFT_COMPUTER_ID_BADGE_PREFIX).trim().takeIf { badge.startsWith(RAFT_COMPUTER_ID_BADGE_PREFIX) && it.isNotBlank() }
    }

/**
 * Web ComputersRack `useAgentsByMachine`: the live (not deleted) agents of the members store per
 * computer, in the store's order. The computer is the agent's `computer-id:` badge, as the Members
 * page groups them; an agent without one is on no computer.
 */
internal fun raftComputerAgentsByMachine(members: List<MemberProfile>): Map<String, List<RaftComputerCardAgent>> {
    val byMachine = LinkedHashMap<String, MutableList<RaftComputerCardAgent>>()
    val seen = HashSet<String>()
    members.forEach { member ->
        if (member.kind != MemberKind.Agent) return@forEach
        if (!member.agentDeletedAt.isNullOrBlank() || member.membershipStatus == "deleted") return@forEach
        val machineId = member.raftComputerMachineId() ?: return@forEach
        if (!seen.add(member.id.value)) return@forEach
        byMachine.getOrPut(machineId) { mutableListOf() } +=
            RaftComputerCardAgent(
                id = member.id.value,
                name = member.displayName.trim().ifBlank { member.handle },
                avatarWireValue = member.avatarWireValueForAvatarSlot(),
                creatorUserId = member.agentCreatorUserId,
                assistantOwnerUserId = member.assistantOwnerUserId,
            )
    }
    return byMachine
}

/**
 * The face of an agent on the computer detail page (web `MachineAgentRow` ->
 * `AvatarSlot type="agent" agentAvatarUrl={agent.avatarUrl}` -> `AgentAvatar`): the agent's own
 * avatar from `GET /agents`, else the one the member directory carries, else the default pixel
 * robot. Never null: like web, an agent without an avatar shows the default face, not initials.
 */
internal fun SettingsComputerAgentSnapshot.raftComputerAgentAvatarWireValue(): String? =
    avatarWireValueForAvatarSlot(
        kind = MemberKind.Agent,
        id = id,
        avatarWireValue = avatarUrl,
        avatarUrl = memberProfile?.avatar?.wireValue,
    )

/** The page header's counts (web `ComputersRackCounts`): computers, online ones, agents, and needs-attention count when summarized. */
internal data class RaftComputersCounts(
    val computers: Int,
    val online: Int,
    val agents: Int,
    val attention: Int = 0,
    val attentionSummarized: Boolean = false,
)

internal fun raftComputersCounts(
    rows: List<RaftComputerRowModel>,
    agentsByMachine: Map<String, List<RaftComputerCardAgent>>,
): RaftComputersCounts =
    RaftComputersCounts(
        computers = rows.size,
        online = rows.count { it.online },
        agents = rows.sumOf { agentsByMachine[it.id]?.size ?: 0 },
        attention = rows.count { row ->
            val att = row.attention
            att != null && att.count > 0
        },
        attentionSummarized = rows.any { it.attention != null },
    )

/**
 * Projects live agents for [machineId] from [SharedServerMembersStore] onto a Computer Detail
 * snapshot so agent creation, updates, deletion, and migration appear live without a manual reload.
 */
internal fun resolveLiveComputerDetailAgents(
    existingAgents: List<SettingsComputerAgentSnapshot>,
    machineId: String,
    liveMembers: List<MemberProfile>?,
    deletedAgentIds: Set<String> = emptySet(),
): List<SettingsComputerAgentSnapshot> {
    val cleanMachineId = machineId.trim()
    if (liveMembers.isNullOrEmpty()) {
        return if (deletedAgentIds.isEmpty()) {
            existingAgents
        } else {
            existingAgents.filterNot { it.id in deletedAgentIds }
        }
    }
    val existingById = existingAgents.associateBy { it.id }
    val seen = HashSet<String>()
    val result = mutableListOf<SettingsComputerAgentSnapshot>()
    liveMembers.forEach { member ->
        if (member.kind != MemberKind.Agent) return@forEach
        val id = member.id.value
        if (id in deletedAgentIds) return@forEach
        if (!member.agentDeletedAt.isNullOrBlank() || member.membershipStatus == "deleted") return@forEach
        if (member.raftComputerMachineId() != cleanMachineId) return@forEach
        if (!seen.add(id)) return@forEach
        val existing = existingById[id]
        val liveName = member.displayName.trim().ifBlank { member.handle }
        val liveRuntime = member.agentReasoning?.runtime?.takeIf { it.isNotBlank() }
            ?: member.roleDescription?.takeIf { it.isNotBlank() }
        result +=
            if (existing != null) {
                existing.copy(
                    name = liveName.ifBlank { existing.name },
                    statusLabel = member.agentLifecycleStatus ?: existing.statusLabel,
                    runtime = liveRuntime ?: existing.runtime,
                    model = member.model?.takeIf { it.isNotBlank() } ?: existing.model,
                    avatarUrl = member.avatar?.wireValue ?: existing.avatarUrl,
                    description = member.description ?: existing.description,
                    memberProfile = member,
                    reasoningEffort = member.agentReasoning?.reasoningEffort ?: existing.reasoningEffort,
                    external = member.isExternal || existing.external,
                    creatorUserId = member.agentCreatorUserId ?: existing.creatorUserId,
                    assistantOwnerUserId = member.assistantOwnerUserId ?: existing.assistantOwnerUserId,
                )
            } else {
                SettingsComputerAgentSnapshot(
                    id = id,
                    name = liveName.ifBlank { id },
                    statusLabel = member.agentLifecycleStatus,
                    ownerLabel = member.agentCreatorId,
                    runtime = liveRuntime,
                    model = member.model?.takeIf { it.isNotBlank() },
                    avatarUrl = member.avatar?.wireValue,
                    description = member.description,
                    memberProfile = member,
                    reasoningEffort = member.agentReasoning?.reasoningEffort,
                    external = member.isExternal,
                    creatorUserId = member.agentCreatorUserId,
                    assistantOwnerUserId = member.assistantOwnerUserId,
                )
            }
    }
    return result
}

internal fun resolveLiveComputerDetailModel(
    model: RaftComputerDetailModel,
    machineId: String,
    liveMembers: List<MemberProfile>?,
    deletedAgentIds: Set<String> = emptySet(),
): RaftComputerDetailModel {
    if (model !is RaftComputerDetailModel.Content) return model
    val liveAgents = resolveLiveComputerDetailAgents(model.snapshot.agents, machineId, liveMembers, deletedAgentIds)
    if (liveAgents == model.snapshot.agents) return model
    val updatedSnapshot = model.snapshot.copy(agents = liveAgents)
    return model.copy(
        snapshot = updatedSnapshot,
        assignedAgentCount = raftComputerAssignedAgentCount(updatedSnapshot),
    )
}

internal sealed interface RaftComputerDetailModel {
    data object Loading : RaftComputerDetailModel

    /** The machine is not on the current server (deleted, or a link from another server). */
    data object Unavailable : RaftComputerDetailModel

    data class Failed(val failure: RaftComputersFailure) : RaftComputerDetailModel

    data class Content(
        val computer: RaftComputerRowModel,
        val snapshot: SettingsComputerDetailSnapshot,
        val createdAt: String?,
        /** Rename / description editing (server `editMachines` or machine creator). */
        val canEdit: Boolean = snapshot.canEditMachine,
        /** The Delete action (server `removeMachines` or machine creator). */
        val canRemove: Boolean = snapshot.canRemoveMachine,
        /** Computer control actions (web `canControlComputer`, e.g. stopping `raft proc` jobs). */
        val canControl: Boolean = snapshot.canControlComputer,
        /**
         * Agents still assigned to the machine. While non-zero, Delete opens web's "Cannot delete"
         * notice instead of the destructive confirm (the server would answer 409 anyway).
         */
        val assignedAgentCount: Int = raftComputerAssignedAgentCount(snapshot),
        /** Web: a managed Computer shows a Creator fact beside Created; a raw daemon keeps Created only. */
        val showsCreator: Boolean = snapshot.computer.isComputer,
        /** The human who attached it, opening their profile; null shows "No creator". */
        val creator: RaftComputerCreatorModel? = snapshot.computer.creator?.toRaftComputerCreator(),
        /** Computer owner v1: the recorded owner, opening their profile; null shows "Public (no owner)" or "No owner". */
        val owner: RaftComputerCreatorModel? = raftComputerOwner(snapshot.computer),
        /** True while a placement list limits this Computer (`allowedUserIds != null`, including `[]`, slock #20374). */
        val hasAllowedUsersList: Boolean = snapshot.computer.hasAllowedUsersList,
        /** Transfer owner (the current owner, a server owner/admin). */
        val canTransferOwner: Boolean = snapshot.canTransferOwner,
        /** Make it mine (whoever connected a Public Computer). */
        val canClaimOwner: Boolean = snapshot.canClaimOwner,
        /**
         * Other Computers on the same physical machine (web `sameMachinePeers`, slock #10082 / #10304);
         * empty when alone or when `computer_host_identity_v0` omits `sameMachineGroup`.
         */
        val sameMachinePeerNames: List<String> = snapshot.sameMachinePeerNames,
    ) : RaftComputerDetailModel
}

/**
 * A Computer's creator as the detail page shows it (web MachineDetailPanel): the avatar, the
 * display name (the handle when there is none) and `@name`.
 */
internal data class RaftComputerCreatorModel(
    val id: String,
    val name: String,
    val displayName: String,
    /** The uploaded avatar; null draws the person placeholder. */
    val avatarWireValue: String?,
)

internal fun SettingsComputerCreatorSnapshot.toRaftComputerCreator(): RaftComputerCreatorModel? {
    val cleanId = id.trim().takeIf { it.isNotBlank() } ?: return null
    val cleanName = name.trim().takeIf { it.isNotBlank() } ?: return null
    return RaftComputerCreatorModel(
        id = cleanId,
        name = cleanName,
        displayName = displayName?.trim()?.takeIf { it.isNotBlank() } ?: cleanName,
        avatarWireValue =
            avatarWireValueForAvatarSlot(
                kind = MemberKind.Human,
                id = cleanId,
                avatarWireValue = null,
                avatarUrl = avatarUrl,
            ),
    )
}

/**
 * The web panel counts the machine's loaded agent list; when that section failed to load the
 * server's `agentCount` stands in so a failed side-load never offers a delete that will 409.
 */
internal fun raftComputerAssignedAgentCount(snapshot: SettingsComputerDetailSnapshot): Int =
    if (snapshot.agentsError == null) {
        snapshot.agents.size
    } else {
        snapshot.computer.agentCount.coerceAtLeast(0)
    }

/** The server's description limit (PATCH /servers/:id/machines/:machineId rejects > 500). */
internal const val RAFT_COMPUTER_DESCRIPTION_MAX_LENGTH = 500

/**
 * A failed refresh while content is on screen: the store keeps the content and records only the
 * route error code, which the page surfaces as a banner above the content.
 */
internal fun raftComputersRefreshErrorCode(hasContent: Boolean, routeErrorCode: String?, refreshing: Boolean): String? =
    routeErrorCode?.trim()?.takeIf { hasContent && !refreshing && it.isNotBlank() }

/**
 * What an editable field shows after its saved value changes underneath it ([incoming] replaces
 * [baseline], e.g. a realtime or refresh reload): an untouched field follows the new value, a field
 * with unsaved edits keeps them.
 */
internal fun raftComputerEditableTextAfterReload(current: String, baseline: String, incoming: String): String =
    if (current == baseline) incoming else current

/**
 * Whether an open Name/Description editor goes back to text: its save just finished
 * ([wasSaving] -> not [saving]) without an error, like web `handleSaveRename` closing the editor
 * once the PATCH resolves. A failed save keeps the editor open with the draft.
 */
internal fun raftComputerEditorClosesAfterSave(wasSaving: Boolean, saving: Boolean, failed: Boolean): Boolean =
    wasSaving && !saving && !failed

/**
 * The subtitle of an agent row on a computer (web `MachineAgentRow` `agentIdentityLabel`): the
 * runtime's display name and the model's label, joined by " · ", either one dropped when absent.
 * The model label follows web `agentModelLabel`: the bundled catalog label, else the raw id.
 */
internal fun raftComputerAgentIdentityLabel(
    runtime: String?,
    model: String?,
    serverId: String? = null,
    machineId: String? = null,
): String? {
    val runtimeId = runtime?.trim()?.takeIf { it.isNotBlank() }
    val modelId = model?.trim()?.takeIf { it.isNotBlank() }
    val runtimeLabel = runtimeId?.let(::raftAgentRuntimeDisplayName)
    val modelLabel =
        modelId?.let { id ->
            build.raft.app.data.RaftModelLabelCatalogs.label(serverId, machineId, runtimeId, id)
                ?.takeIf { it.isNotBlank() }
                ?: getModelLabel(runtimeId = runtimeId.orEmpty(), modelId = id).ifBlank { id }
        }
    return listOfNotNull(runtimeLabel, modelLabel).joinToString(" · ").ifBlank { null }
}

internal fun raftComputerDetailModel(
    state: ScreenLoadState<SettingsComputerDetailSnapshot>,
    machineId: String,
    targetServerId: String?,
    currentServerId: String?,
): RaftComputerDetailModel {
    // The page is opened for one server's machine (from a member profile or search). The settings
    // store reads the current server, so a target on any other server must not render whichever
    // machine of the current server happens to share the id.
    val target = targetServerId?.trim()?.takeIf { it.isNotBlank() }
    if (target != null && target != currentServerId?.trim()) return RaftComputerDetailModel.Unavailable
    return when (state) {
        ScreenLoadState.Loading -> RaftComputerDetailModel.Loading
        is ScreenLoadState.Empty -> RaftComputerDetailModel.Unavailable
        is ScreenLoadState.Error ->
            if (state.error.code == "settings_computer_required") {
                RaftComputerDetailModel.Unavailable
            } else {
                RaftComputerDetailModel.Failed(state.error.toComputersFailure())
            }
        is ScreenLoadState.NoPermission -> RaftComputerDetailModel.Failed(state.blocker.toComputersFailure())
        is ScreenLoadState.Content -> {
            val snapshot = state.data
            if (snapshot.computer.id != machineId.trim()) {
                RaftComputerDetailModel.Loading
            } else {
                RaftComputerDetailModel.Content(
                    computer = snapshot.computer.toRaftComputerRow(),
                    snapshot = snapshot,
                    createdAt = snapshot.computer.createdAt?.trim()?.takeIf { it.isNotBlank() },
                )
            }
        }
    }
}

/**
 * The store pops a deleted computer to the Computers route and records a finished, error-free
 * delete for it; the standalone detail page closes on exactly that.
 */
internal fun raftComputerDeleteCompleted(state: SharedSettingsState, machineId: String): Boolean {
    val action = state.actionState ?: return false
    return action.action == COMPUTER_ACTION_DELETE &&
        action.itemId == machineId &&
        !action.inProgress &&
        !action.hasComputerActionError() &&
        state.route.destination == SharedSettingsDestination.Computers
}

/** The in-flight or failed computer action on [machineId], if the latest action is [action]. */
internal fun SharedSettingsState.computerAction(action: String, machineId: String): SharedSettingsActionState? =
    actionState?.takeIf { it.action == action && it.itemId == machineId }

internal fun SharedSettingsActionState.hasComputerActionError(): Boolean =
    screenError != null || permissionBlocker != null || emptyReason != null || !errorCode.isNullOrBlank()

/** Computers-specific copy for a failure; [Generic] defers to the shared error presentation. */
internal enum class RaftComputerErrorCopy {
    Offline,
    Replica,
    HasAgents,
    BadRequest,
    Forbidden,
    SessionExpired,
    ServerUnavailable,
    Generic,
}

internal fun raftComputerErrorCopy(code: String?): RaftComputerErrorCopy =
    when (code?.trim()) {
        "machine_offline" -> RaftComputerErrorCopy.Offline
        "machine_offline_replay" -> RaftComputerErrorCopy.Replica
        "computer_has_agents" -> RaftComputerErrorCopy.HasAgents
        "computer_bad_request" -> RaftComputerErrorCopy.BadRequest
        "server_forbidden", "server_admin_required", "http_403" -> RaftComputerErrorCopy.Forbidden
        "auth_required", "http_401" -> RaftComputerErrorCopy.SessionExpired
        "server_unavailable" -> RaftComputerErrorCopy.ServerUnavailable
        else -> RaftComputerErrorCopy.Generic
    }

internal val SharedSettingsActionState.computerErrorCode: String?
    get() = screenError?.code ?: permissionBlocker?.code ?: errorCode ?: emptyReason?.name

internal val SettingsSectionErrorSnapshot.computerErrorCode: String
    get() = screenError?.code ?: permissionBlocker?.code ?: code

private fun ScreenError.toComputersFailure(): RaftComputersFailure =
    RaftComputersFailure(
        noAccess = raftComputerErrorCopy(code) == RaftComputerErrorCopy.Forbidden,
        retryable = retryable,
        code = code,
        screenError = this,
    )

private fun PermissionBlocker.toComputersFailure(): RaftComputersFailure =
    RaftComputersFailure(
        noAccess = code != "auth_required",
        retryable = false,
        code = code,
        permissionBlocker = this,
    )

/** Bytes as the web workspace list writes them (`12.3 MB`). */
internal fun raftComputerWorkspaceSize(bytes: Long?): String? = bytes?.takeIf { it >= 0L }?.let { RaftFormat.bytes(it) }

/**
 * Whether a realtime event concerns the Computers pages of [serverId]: a Machines-scope refresh
 * (machine:status / machine:updated / machine:upgrade-request) naming a machine on that server, or a
 * `computer:restart:done`. Every
 * other event is dropped before it reaches the settings store.
 */
internal fun raftComputersRealtimeEventApplies(event: RealtimeEvent, serverId: String): Boolean {
    // A web restart's result is relayed to the server's room only, so it carries no server id.
    if (event is ComputerRestartDone) return event.machineId.isNotBlank()
    if (event !is RealtimeRefreshRequired || event.scope != RealtimeRefreshScope.Machines) return false
    if (event.subjectId.isNullOrBlank()) return false
    val eventServerId = event.serverId?.value?.trim()?.takeIf { it.isNotBlank() } ?: return true
    return eventServerId == serverId.trim()
}
