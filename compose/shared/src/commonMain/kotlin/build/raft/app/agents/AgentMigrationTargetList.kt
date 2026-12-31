package build.raft.app

import build.raft.app.components.RaftSlotIcon
import build.raft.app.resources.*
import build.raft.app.format.RaftFormat
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.members.RaftProfilePreviewCardContent
import build.raft.app.members.diagnosticsLabel
import build.raft.app.members.raftProfilePreviewCardModel
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import build.raft.designsystem.components.rememberRaftKeyboardDismiss
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentMigrationTargetEligibility
import build.raft.app.data.AgentMigrationTargetSort
import build.raft.app.data.ComputerSizeStatus
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageProvider
import build.raft.app.data.RuntimeQuotaSummary
import build.raft.app.data.summarizeRuntimeQuotaWindows
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeQuotaLinePart
import build.raft.app.data.agentMigrationTargetRuntimeSignedOut
import build.raft.app.data.agentMigrationTargetVerdict
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.observeRuntimeCatalogDisplayName
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.avatarWireValueForAvatarSlot
import build.raft.app.model.isRuntimeDeprecated
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.designsystem.components.RaftAvatarGroupCount
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftChoiceListDefaults
import build.raft.designsystem.components.RaftChoiceListMetaGroup
import build.raft.designsystem.components.RaftChoiceListMetaLine
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowText
import build.raft.designsystem.components.RaftPreviewCard
import build.raft.designsystem.components.RaftRadio
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldClearAction
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftAvatarTrigger
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.rememberRaftPreviewCardState
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftSheet
import build.raft.designsystem.components.RaftSheetSurface
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.components.rememberRaftInteractionSource
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * The Move dialog's target list (web TargetComputerList / targetComputerInfo /
 * TargetComputerDetails, botiverse/slock 424c5203 #11038; raft-design #767 and ChoiceList): an
 * always-open radio list of the computers, each with its quota line and its own line (agents,
 * memory used, disk used), an info button opening its details, and a search field above
 * 5 options.
 */

/** Web `liveDiskStatus`: the disk report of an online computer only (an offline one's is old). */
internal fun AgentMigrationComputer.liveDiskStatus(): ComputerSizeStatus? = diskStatus.takeIf { online }

/** Web `liveMemoryStatus`: the memory report on the same terms as the disk. */
internal fun AgentMigrationComputer.liveMemoryStatus(): ComputerSizeStatus? = memoryStatus.takeIf { online }

/**
 * Who is on each computer, for the details' Agents section (artin 11-14): the server's live
 * agents per computer ([agentMigrationAgentsByMachine], the Computers page's grouping), their live
 * status, and how to open one's profile. Null: the section says only how many.
 */
internal class AgentMigrationComputerAgents(
    val byMachine: Map<String, List<MemberProfile>>,
    /** The server the dialog is on: where an agent's profile card reads it from. */
    val serverId: String?,
    val agentStatusResolver: RaftAgentStatusResolver,
    val onOpenProfile: (MemberProfile) -> Unit
)

/**
 * The live (not deleted) agents of [members] per computer, in the members' order, as the
 * Computers page groups them ([raftComputerAgentsByMachine]); an agent on no computer is left out.
 */
internal fun agentMigrationAgentsByMachine(members: List<MemberProfile>): Map<String, List<MemberProfile>> {
    val byMachine = LinkedHashMap<String, MutableList<MemberProfile>>()
    val seen = HashSet<String>()
    members.forEach { member ->
        if (member.kind != MemberKind.Agent) return@forEach
        if (!member.agentDeletedAt.isNullOrBlank() || member.membershipStatus == "deleted") return@forEach
        val machineId = member.raftComputerMachineId() ?: return@forEach
        if (!seen.add(member.id.value)) return@forEach
        byMachine.getOrPut(machineId) { mutableListOf() } += member
    }
    return byMachine
}

/**
 * Web `resourceUsedPercent` (botiverse/slock #11855): how much of a disk or memory is used, in
 * whole percent, JavaScript rounding (floor(x + 0.5)), as the Computers rack shows it.
 */
internal fun agentMigrationResourceUsedPercent(status: ComputerSizeStatus): Int =
    kotlin.math.floor((1.0 - status.availableBytes / status.totalBytes) * 100.0 + 0.5).toInt()

/** Web `isMachineDiskLow` (`slock#17497`): under both 10% and 20 GiB free. */
internal fun ComputerSizeStatus.isLowDisk(): Boolean =
    totalBytes > 0.0 &&
        availableBytes >= 0.0 &&
        availableBytes < RAFT_COMPUTER_DISK_LOW_MAX_AVAILABLE_BYTES &&
        availableBytes / totalBytes * 100.0 < RAFT_COMPUTER_DISK_LOW_FREE_PERCENT

/** The words of a computer's own facts ([agentMigrationTargetInfoFacts]). */
internal class AgentMigrationTargetInfoCopy(
    val offline: String,
    /** "RAM 63% used": ("63%"). */
    val memoryUsed: (percent: String) -> String,
    /** "Disk 76% used": ("76%"). */
    val diskUsed: (percent: String) -> String,
    /** "Low disk: 1.8 GB free": ("1.8 GB"). */
    val diskLow: (free: String) -> String = { "Low disk: $it free" },
    val agents: (count: Int) -> String
)

/**
 * Web `targetComputerInfoFacts` (botiverse/slock #11086, #11855, #17497, #18260): "Offline" first
 * for an offline computer, then its agents (what people compare by), how much of its memory is
 * used (older Computers report none: left out) and of its disk (omitted when low on disk, where
 * [agentMigrationTargetDiskLowWarning] takes its place). Memory and disk only while online.
 * Knowing nothing, there are no facts. Each fact is its own entry, so the row's line (a
 * [RaftChoiceListMetaLine] group) breaks between facts, never inside one.
 */
internal fun agentMigrationTargetInfoFacts(computer: AgentMigrationComputer, copy: AgentMigrationTargetInfoCopy): List<String> {
    val parts = mutableListOf<String>()
    if (computer.offline) parts += copy.offline
    computer.agentCount?.let { parts += copy.agents(it) }
    computer.liveMemoryStatus()?.let { parts += copy.memoryUsed("${agentMigrationResourceUsedPercent(it)}%") }
    computer.liveDiskStatus()?.takeUnless { it.isLowDisk() }?.let {
        parts += copy.diskUsed("${agentMigrationResourceUsedPercent(it)}%")
    }
    return parts
}

/**
 * Web `targetComputerDiskLowWarning` (`slock#17497`): warning for an online target low on disk
 * (same `isMachineDiskLow` rule as Computers' "Low disk" chip): "Low disk: 1.8 GB free". Takes
 * the place of "Disk N% used" in the info line; the row stays selectable.
 */
internal fun agentMigrationTargetDiskLowWarning(
    computer: AgentMigrationComputer,
    copy: AgentMigrationTargetInfoCopy,
): String? {
    val disk = computer.liveDiskStatus()?.takeIf { it.isLowDisk() } ?: return null
    return copy.diskLow(RaftFormat.diskBytes(disk.availableBytes))
}

/** The unit of a coarse offline duration (web `offlineDuration`). */
internal enum class AgentMigrationDurationUnit { Minutes, Hours, Days }

/**
 * Web `offlineDuration`: how long a computer has been offline, from [offlineObservedAtMs] or its
 * [lastHeartbeat], minutes under an hour (at least 1), hours under a day, then days, using JS
 * rounding (`floor(x + 0.5)`). Null when neither timestamp is known.
 */
internal fun agentMigrationOfflineDuration(
    lastHeartbeat: String?,
    nowMillis: Long,
    offlineObservedAtMs: Long? = null,
): Pair<AgentMigrationDurationUnit, Int>? {
    val since = offlineObservedAtMs ?: lastHeartbeat?.let { parseRaftTimestampEpochMillisOrNull(it) } ?: return null
    val elapsed = (nowMillis - since).coerceAtLeast(0L)
    val minute = 60_000L
    val hour = 60 * minute
    val day = 24 * hour
    return when {
        elapsed < hour -> AgentMigrationDurationUnit.Minutes to maxOf(1, floor(elapsed.toDouble() / minute + 0.5).toInt())
        elapsed < day -> AgentMigrationDurationUnit.Hours to floor(elapsed.toDouble() / hour + 0.5).toInt()
        else -> AgentMigrationDurationUnit.Days to floor(elapsed.toDouble() / day + 0.5).toInt()
    }
}

@Composable
private fun rememberAgentMigrationTargetInfoCopy(): AgentMigrationTargetInfoCopy {
    val offline = stringResource(Res.string.agent_migration_target_offline)
    val memory = stringResource(Res.string.agent_migration_target_memory_used, "\u0001")
    val disk = stringResource(Res.string.agent_migration_target_disk_used, "\u0001")
    val diskLow = stringResource(Res.string.agent_migration_target_disk_low, "\u0001")
    val none = stringResource(Res.string.agent_migration_target_agents_none)
    val one = stringResource(Res.string.agent_migration_target_agents_one, "\u0001")
    val other = stringResource(Res.string.agent_migration_target_agents_other, "\u0001")
    return remember(offline, memory, disk, diskLow, none, one, other) {
        AgentMigrationTargetInfoCopy(
            offline = offline,
            memoryUsed = { memory.replace("\u0001", it) },
            diskUsed = { disk.replace("\u0001", it) },
            diskLow = { diskLow.replace("\u0001", it) },
            agents = { count ->
                when (count) {
                    0 -> none
                    1 -> one.replace("\u0001", "1")
                    else -> other.replace("\u0001", count.toString())
                }
            }
        )
    }
}

/**
 * A target computer's info facts, then an optional bold `warningStrong` low-disk warning as the
 * last fact (web `TargetComputerList.tsx`, `slock#17497`, `slock#18260`).
 */
@Composable
private fun agentMigrationTargetInfoFactLines(info: List<String>, diskLow: String?): List<AnnotatedString> {
    val warning = RaftTheme.colors.warningStrong
    return info.map { AnnotatedString(it) } +
        listOfNotNull(
            diskLow?.takeIf { it.isNotBlank() }?.let {
                buildAnnotatedString { withStyle(SpanStyle(color = warning, fontWeight = FontWeight.Bold)) { append(it) } }
            },
        )
}

/**
 * The quota line in full (#proj-mobile:#572, Jasper in 2786f208 b88ea302; web
 * `RuntimeUsageLineText`, slock #18348): the plan, then each window, " · " between them, a
 * used-up window in `warning-strong` (raft-ui ChoiceList > Content). It wraps like any text but
 * never inside a window (web `whitespace-nowrap`): each window's spaces are no-break spaces and
 * its characters are joined by word joiners, so "5 小时 已用 30%" stays on one line. The plan
 * breaks only where text would (when it alone is wider than the row), and a line never starts
 * with the "·".
 */
@Composable
internal fun agentMigrationQuotaLine(parts: List<RuntimeQuotaLinePart>): AnnotatedString {
    val warning = RaftTheme.colors.warningStrong
    return agentMigrationQuotaLine(parts, warning)
}

internal fun agentMigrationQuotaLine(parts: List<RuntimeQuotaLinePart>, warning: Color): AnnotatedString =
    buildAnnotatedString {
        parts.forEachIndexed { index, part ->
            if (index > 0) append("\u00A0· ")
            // The first part is the plan (or the plan's "needs attention" alone): it may wrap.
            val text = if (index == 0) part.text else keepRunWhole(part.text)
            if (part.usedUp) withStyle(SpanStyle(color = warning)) { append(text) } else append(text)
        }
    }

/** [text] with no break opportunity inside: no-break spaces, a word joiner between characters. */
internal fun keepRunWhole(text: String): String =
    buildString {
        text.forEachIndexed { index, char ->
            if (index > 0 && !char.isLowSurrogate()) append('\u2060')
            append(if (char == ' ') '\u00A0' else char)
        }
    }

/**
 * Web `targetMetaLines` (botiverse/slock #16578): joins usage and computer info on one line when
 * the computer also has an owner description (which takes the first line and wraps whole).
 */
internal fun agentMigrationCombinedUsageAndInfoLine(
    usageLine: AnnotatedString?,
    infoLine: AnnotatedString?,
): AnnotatedString? =
    when {
        usageLine != null && infoLine != null && infoLine.text.isNotBlank() ->
            buildAnnotatedString {
                append(usageLine)
                append(" · ")
                append(infoLine)
            }
        usageLine != null -> usageLine
        infoLine != null && infoLine.text.isNotBlank() -> infoLine
        else -> null
    }

@Composable
internal fun rememberAgentMigrationTargetReasonCopy(): AgentMigrationTargetReasonCopy {
    val offline = stringResource(Res.string.agent_migration_target_offline)
    val offlineSince = stringResource(Res.string.agent_migration_target_reason_offline_since, "\u0001")
    val withActor = stringResource(Res.string.agent_migration_target_reason_with_actor, "\u0001", "\u0002")
    val computerTooOld = stringResource(Res.string.agent_status_computer_update_required)
    val runtimeMissing = stringResource(Res.string.agent_migration_target_reason_runtime_missing, "\u0001")
    val runtimeDetecting = stringResource(Res.string.agent_migration_target_reason_runtime_detecting, "\u0001")
    val diskFull = stringResource(Res.string.agent_migration_target_reason_disk_full)
    val signedOut = stringResource(Res.string.agent_migration_target_reason_signed_out, "\u0001")
    val rejected = stringResource(Res.string.agent_migration_target_reason_rejected, "\u0001")
    val usageLimit = stringResource(Res.string.agent_migration_target_reason_usage_limit, "\u0001")
    val backIn = stringResource(Res.string.agent_migration_target_reason_back_in, "\u0001")
    val needsAction = stringResource(Res.string.agent_migration_target_reason_needs_action)
    val canUpdateSelf = stringResource(Res.string.agent_migration_target_reason_can_update_self)
    val canUpdateOther = stringResource(Res.string.agent_migration_target_reason_can_update_other, "\u0001")
    val canInstallSelf = stringResource(Res.string.agent_migration_target_reason_can_install_self)
    val canInstallOther = stringResource(Res.string.agent_migration_target_reason_can_install_other, "\u0001")
    val canSignInSelf = stringResource(Res.string.agent_migration_target_reason_can_sign_in_self)
    val canSignInOther = stringResource(Res.string.agent_migration_target_reason_can_sign_in_other, "\u0001")
    val canSignInAgainSelf = stringResource(Res.string.agent_migration_target_reason_can_sign_in_again_self)
    val canSignInAgainOther = stringResource(Res.string.agent_migration_target_reason_can_sign_in_again_other, "\u0001")
    val canFixSelf = stringResource(Res.string.agent_migration_target_reason_can_fix_self)
    val canFixOther = stringResource(Res.string.agent_migration_target_reason_can_fix_other, "\u0001")
    val placementRefusesYou = stringResource(Res.string.settings_computers_placement_refuses_you)
    val placementCanAddYouSelf = stringResource(Res.string.settings_computers_placement_can_add_you_self)
    val placementCanAddYouOther = stringResource(Res.string.settings_computers_placement_can_add_you_other, "\u0001")
    val placementAdminCanAddYou = stringResource(Res.string.settings_computers_placement_admin_can_add_you)
    val minOne = stringResource(Res.string.agent_migration_target_duration_minutes_one, 1)
    val minOther = stringResource(Res.string.agent_migration_target_duration_minutes_other, 999)
    val hourOne = stringResource(Res.string.agent_migration_target_duration_hours_one, 1)
    val hourOther = stringResource(Res.string.agent_migration_target_duration_hours_other, 999)
    val dayOne = stringResource(Res.string.agent_migration_target_duration_days_one, 1)
    val dayOther = stringResource(Res.string.agent_migration_target_duration_days_other, 999)
    return remember(
        offline,
        offlineSince,
        withActor,
        computerTooOld,
        runtimeMissing,
        runtimeDetecting,
        diskFull,
        signedOut,
        rejected,
        usageLimit,
        backIn,
        needsAction,
        canUpdateSelf,
        canUpdateOther,
        canInstallSelf,
        canInstallOther,
        canSignInSelf,
        canSignInOther,
        canSignInAgainSelf,
        canSignInAgainOther,
        canFixSelf,
        canFixOther,
        placementRefusesYou,
        placementCanAddYouSelf,
        placementCanAddYouOther,
        placementAdminCanAddYou,
        minOne,
        minOther,
        hourOne,
        hourOther,
        dayOne,
        dayOther,
    ) {
        AgentMigrationTargetReasonCopy(
            offline = offline,
            offlineSince = { offlineSince.replace("\u0001", it) },
            withActor = { r, a -> withActor.replace("\u0001", r).replace("\u0002", a) },
            computerTooOld = computerTooOld,
            runtimeMissing = { runtimeMissing.replace("\u0001", it) },
            runtimeDetecting = { runtimeDetecting.replace("\u0001", it) },
            diskFull = diskFull,
            signedOut = { signedOut.replace("\u0001", it) },
            rejected = { rejected.replace("\u0001", it) },
            usageLimit = { usageLimit.replace("\u0001", it) },
            backIn = { backIn.replace("\u0001", it) },
            needsAction = needsAction,
            canUpdateSelf = canUpdateSelf,
            canUpdateOther = { canUpdateOther.replace("\u0001", it) },
            canInstallSelf = canInstallSelf,
            canInstallOther = { canInstallOther.replace("\u0001", it) },
            canSignInSelf = canSignInSelf,
            canSignInOther = { canSignInOther.replace("\u0001", it) },
            canSignInAgainSelf = canSignInAgainSelf,
            canSignInAgainOther = { canSignInAgainOther.replace("\u0001", it) },
            canFixSelf = canFixSelf,
            canFixOther = { canFixOther.replace("\u0001", it) },
            placementRefusesYou = placementRefusesYou,
            placementCanAddYouSelf = placementCanAddYouSelf,
            placementCanAddYouOther = { placementCanAddYouOther.replace("\u0001", it) },
            placementAdminCanAddYou = placementAdminCanAddYou,
            formatDuration = { unit, count ->
                val one = count == 1
                when (unit) {
                    AgentMigrationDurationUnit.Minutes -> if (one) minOne else minOther.replace("999", count.toString())
                    AgentMigrationDurationUnit.Hours -> if (one) hourOne else hourOther.replace("999", count.toString())
                    AgentMigrationDurationUnit.Days -> if (one) dayOne else dayOther.replace("999", count.toString())
                }
            },
        )
    }
}

/**
 * Selects the runtime marks shown on a Move Agent target row (web `TargetComputerList`,
 * #proj-mobile:#533): hides deprecated runtimes (`isRuntimeDeprecated`: Kimi CLI, Copilot CLI,
 * Gemini CLI, Pi SDK) unless the migrating agent itself runs on that runtime, so people can
 * still verify whether a target supports an agent running on a deprecated runtime.
 */
internal fun filterAgentMigrationTargetRowRuntimes(
    runtimes: List<String>,
    agentRuntime: String?,
): List<String> {
    val activeAgentRuntime = agentRuntime?.trim()?.takeIf { it.isNotEmpty() }
    return runtimes.mapNotNull { runtimeId ->
        val trimmed = runtimeId.trim()
        val keep =
            trimmed.isNotEmpty() &&
                (!isRuntimeDeprecated(trimmed.lowercase()) ||
                    (activeAgentRuntime != null && trimmed.equals(activeAgentRuntime, ignoreCase = true)))
        if (keep) trimmed else null
    }
}

/** One option in the grouped Move Agent target picker (web `TargetOption`, slock #17635). */
internal data class AgentMigrationTargetOption(
    val value: String,
    val label: String,
    val group: AgentMigrationTargetGroup,
    val readiness: AgentMigrationTargetReadiness,
    val enabled: Boolean,
    val warned: Boolean = false,
    val thisDevice: Boolean = false,
    val owner: String? = null,
    val description: String? = null,
    val reason: String? = null,
    val warning: String? = null,
    val usageLine: AnnotatedString? = null,
    /** The computer's facts (agents, memory, disk, a low-disk warning last), one entry each. */
    val infoFacts: List<AnnotatedString> = emptyList(),
    val runtimes: List<AgentMigrationTargetRuntimeMarkState> = emptyList(),
)

/** Computed grouped target list, usage loads, and default-selection facts for the Move dialog. */
internal data class AgentMigrationTargetPickerModel(
    val runtimeChoices: List<AgentMigrationRuntimeChoice>,
    val chosenRuntimes: List<String>,
    val shownComputers: List<AgentMigrationComputer>,
    val quota: RuntimeQuotaLoads,
    val options: List<AgentMigrationTargetOption>,
    val selectableTargetComputers: List<String>,
    val defaultTargetComputer: String?,
    val cloudListed: Boolean,
    val usageSettled: Boolean,
)

/**
 * The Server's pick of [machineId]'s usage for the agent (botiverse/slock #18719), when this app
 * can show it: only for a runtime that reports usage ([provider]).
 */
private fun agentMigrationTargetServerUsage(
    machineId: String,
    eligibility: Map<String, AgentMigrationTargetEligibility>?,
    provider: RuntimeAccountUsageProvider?,
) = if (provider == null) null else eligibility?.get(machineId)?.usage

/**
 * Web `AgentMigrationDialog` usage line (botiverse/slock #18719): each target's compact line facts,
 * in [machineIds]' order. A target whose answer carries `usage` shows its windows as given, every
 * one, none picked by name ([summarizeRuntimeQuotaWindows]); one without (an older Server, a viewer
 * who may not see that Computer's accounts) reads its own usage as before ([RuntimeQuotaLoads]).
 */
internal fun agentMigrationTargetQuotaSummaries(
    machineIds: List<String>,
    quota: RuntimeQuotaLoads,
    eligibility: Map<String, AgentMigrationTargetEligibility>?,
    provider: RuntimeAccountUsageProvider?,
): List<Pair<String, RuntimeQuotaSummary>> {
    val local = quota.summaries().toMap()
    return machineIds.distinct().mapNotNull { machineId ->
        val server = agentMigrationTargetServerUsage(machineId, eligibility, provider)
        val summary =
            if (server != null && provider != null) {
                summarizeRuntimeQuotaWindows(provider, server.account)
            } else {
                local[machineId]
            }
        summary?.let { machineId to it }
    }
}

/**
 * What a target has left for the Usage sort ([AgentMigrationTargetSort.Usage]), 0 to 1: of the same
 * windows its line shows. With the Server's `usage`, its tightest window; without, the rack's
 * reading of the Computer's own usage ([raftRackRemaining]). Null: nothing to read.
 */
internal fun agentMigrationTargetUsageLeft(
    machineId: String,
    quota: RuntimeQuotaLoads,
    eligibility: Map<String, AgentMigrationTargetEligibility>?,
    provider: RuntimeAccountUsageProvider?,
): Double? {
    val server = agentMigrationTargetServerUsage(machineId, eligibility, provider)
    return if (server != null) server.account.rackRemaining() else raftRackRemaining(quota.loads[machineId])
}

/**
 * Web `AgentMigrationDialog` target option assembly (botiverse/slock #17635):
 * groups computers into `Mine`, `Others`, `Cloud`, and `CantMove`, applies server eligibility
 * (with local 404 fallback), orders each group by [sort] (`CantMove` always by `Name`), and
 * reports whether all usage reads have settled so the default choice can lock in.
 */
@Composable
internal fun rememberAgentMigrationTargetPickerModel(
    targets: List<AgentMigrationComputer>,
    hostedOption: String?,
    agentRuntime: String?,
    usage: MembersRuntimeAccountUsageAccess?,
    eligibility: Map<String, AgentMigrationTargetEligibility>?,
    sort: AgentMigrationTargetSort,
    runtimeFilter: List<String>,
    nowMillis: Long,
): AgentMigrationTargetPickerModel {
    val requests =
        remember(targets, agentRuntime) {
            targets.map { computer ->
                RuntimeQuotaRequest(
                    optionId = computer.id,
                    machineId = computer.id,
                    runtimeId = agentRuntime,
                    machineFactsKnown = true,
                    attachedByCurrentUser = computer.attachedByCurrentUser,
                    creatorId = computer.creatorUserId,
                )
            }
        }
    val quota = rememberRuntimeQuotaLoads(usage, requests)
    val usageProvider = RuntimeAccountUsageProvider.forRuntime(agentRuntime)
    val quotaLines = rememberRuntimeQuotaLineParts(agentMigrationTargetQuotaSummaries(targets.map { it.id }, quota, eligibility, usageProvider))
    val infoCopy = rememberAgentMigrationTargetInfoCopy()
    val reasonCopy = rememberAgentMigrationTargetReasonCopy()
    val publicOwnerLabel = stringResource(Res.string.settings_computers_owner_public)
    val noOwnerLabel = stringResource(Res.string.settings_computers_owner_none)
    val runtimeName = agentRuntime?.takeIf { it.isNotBlank() }?.let { observeRuntimeCatalogDisplayName(it) }.orEmpty()
    val agentRuntimeKey = agentRuntime?.trim()?.takeIf { it.isNotEmpty() }?.let(::agentMigrationRuntimeFilterKey)

    val runtimeChoices = remember(agentRuntime, targets) { agentMigrationTargetRuntimeChoices(agentRuntime, targets) }
    val chosenRuntimes =
        remember(runtimeFilter, runtimeChoices) {
            val offered = runtimeChoices.mapTo(HashSet()) { it.runtime }
            runtimeFilter.map(::agentMigrationRuntimeFilterKey).distinct().filter { it in offered }
        }
    val chosenRuntimeIds =
        remember(runtimeChoices, chosenRuntimes) {
            agentMigrationRuntimeFilterIds(runtimeChoices, chosenRuntimes)
        }
    val shownComputers =
        remember(targets, chosenRuntimes, chosenRuntimeIds) {
            if (chosenRuntimes.isEmpty()) {
                targets
            } else {
                targets.filter { agentMigrationTargetHasRuntime(it.runtimes, chosenRuntimeIds) }
            }
        }

    data class PendingOption(
        val option: AgentMigrationTargetOption,
        val orderFields: AgentMigrationTargetOrderFields,
    )

    val pending =
        shownComputers.map { computer ->
            val entry = eligibility?.get(computer.id)
            val verdict = entry?.let { agentMigrationTargetVerdict(it, computer.online) }
            val localReason =
                if (verdict != null || !computer.online || agentRuntime.isNullOrBlank() || agentMigrationTargetRunsRuntime(computer.runtimes, agentRuntime)) {
                    null
                } else {
                    agentMigrationLocalRuntimeReasonText(computer.runtimeDetectionPending, runtimeName, reasonCopy)
                }
            val group =
                when {
                    verdict?.blocked == true -> AgentMigrationTargetGroup.CantMove
                    computer.mine -> AgentMigrationTargetGroup.Mine
                    else -> AgentMigrationTargetGroup.Others
                }
            val readiness =
                when {
                    verdict != null ->
                        when {
                            verdict.blocked -> AgentMigrationTargetReadiness.Unavailable
                            verdict.warning != null -> AgentMigrationTargetReadiness.Warning
                            else -> AgentMigrationTargetReadiness.Ready
                        }
                    computer.online && localReason == null -> AgentMigrationTargetReadiness.Ready
                    else -> AgentMigrationTargetReadiness.Unavailable
                }
            val reason =
                verdict?.reason?.let { r ->
                    agentMigrationTargetReasonText(
                        reason = r,
                        runtimeName = runtimeName,
                        lastHeartbeat = computer.lastHeartbeat,
                        offlineObservedAtMs = computer.offlineObservedAtMs,
                        nowMillis = nowMillis,
                        copy = reasonCopy,
                    )
                } ?: localReason
            val warning =
                verdict?.warning?.let { w ->
                    agentMigrationTargetReasonText(
                        reason = w,
                        runtimeName = runtimeName,
                        lastHeartbeat = computer.lastHeartbeat,
                        offlineObservedAtMs = computer.offlineObservedAtMs,
                        nowMillis = nowMillis,
                        copy = reasonCopy,
                    )
                }
            val owner =
                when {
                    computer.isPublic -> if (computer.hasAllowedUsersList) noOwnerLabel else publicOwnerLabel
                    computer.mine -> null
                    else -> computer.ownerName?.trim()?.takeIf { it.isNotEmpty() }
                }
            val runtimeMarks =
                filterAgentMigrationTargetRowRuntimes(computer.runtimes, agentRuntime).map { runtimeId ->
                    AgentMigrationTargetRuntimeMarkState(
                        runtime = runtimeId,
                        signedOut = agentMigrationTargetRuntimeSignedOut(computer.readiness, runtimeId),
                    )
                }
            val disabled = verdict?.blocked == true || readiness == AgentMigrationTargetReadiness.Unavailable
            val option =
                AgentMigrationTargetOption(
                    value = computer.id,
                    label = computer.name,
                    group = group,
                    readiness = readiness,
                    enabled = !disabled,
                    warned = readiness == AgentMigrationTargetReadiness.Warning,
                    thisDevice = computer.isThisDevice,
                    owner = owner,
                    description = computer.description?.trim()?.takeIf { it.isNotEmpty() },
                    reason = reason,
                    warning = warning,
                    usageLine = quotaLines[computer.id]?.let { agentMigrationQuotaLine(it) },
                    infoFacts =
                        agentMigrationTargetInfoFactLines(
                            info = agentMigrationTargetInfoFacts(computer, infoCopy),
                            diskLow = agentMigrationTargetDiskLowWarning(computer, infoCopy),
                        ),
                    runtimes = runtimeMarks,
                )
            PendingOption(
                option = option,
                orderFields =
                    AgentMigrationTargetOrderFields(
                        name = computer.name,
                        readiness = readiness,
                        usageLeft = agentMigrationTargetUsageLeft(computer.id, quota, eligibility, usageProvider),
                        agentCount = computer.agentCount,
                        thisDevice = computer.isThisDevice,
                    ),
            )
        }

    val cloudIncluded =
        hostedOption != null &&
            (agentRuntimeKey == null || chosenRuntimes.isEmpty() || agentRuntimeKey in chosenRuntimes)

    val orderedOptions =
        AgentMigrationTargetGroup.entries.flatMap { group ->
            if (group == AgentMigrationTargetGroup.Cloud) {
                if (cloudIncluded) {
                    listOf(
                        AgentMigrationTargetOption(
                            value = HOSTED_TARGET_CHOICE,
                            label = hostedOption,
                            group = AgentMigrationTargetGroup.Cloud,
                            readiness = AgentMigrationTargetReadiness.Ready,
                            enabled = true,
                        )
                    )
                } else {
                    emptyList()
                }
            } else {
                val groupSort = if (group == AgentMigrationTargetGroup.CantMove) AgentMigrationTargetSort.Name else sort
                orderAgentMigrationTargets(
                    targets = pending.filter { it.option.group == group },
                    sort = groupSort,
                    fieldsOf = { it.orderFields },
                ).map { it.option }
            }
        }

    val selectableTargetComputers =
        orderedOptions
            .filter { it.group != AgentMigrationTargetGroup.Cloud && it.enabled }
            .map { it.value }
    val defaultTargetComputer =
        orderedOptions
            .firstOrNull { it.group != AgentMigrationTargetGroup.Cloud && it.enabled && !it.warned }
            ?.value
            ?: selectableTargetComputers.firstOrNull()
    val usageSettled = quota.keys.keys.all { it in quota.loads }

    return AgentMigrationTargetPickerModel(
        runtimeChoices = runtimeChoices,
        chosenRuntimes = chosenRuntimes,
        shownComputers = shownComputers,
        quota = quota,
        options = orderedOptions,
        selectableTargetComputers = selectableTargetComputers,
        defaultTargetComputer = defaultTargetComputer,
        cloudListed = cloudIncluded,
        usageSettled = usageSettled,
    )
}

/**
 * The grouped Move Agent target list (web `TargetComputerList`, botiverse/slock #17635):
 * always-present toolbar (search, icon-only sort, icon-only runtime filter + clear),
 * Recommended caption, framed grouped radio list (`Your computers`, `Other people's computers`,
 * cloud, `Can't move here`), and per-computer details sheet.
 */
@Composable
internal fun AgentMigrationTargetList(
    targets: List<AgentMigrationComputer>,
    hostedOption: String?,
    selected: String?,
    enabled: Boolean,
    agentRuntime: String?,
    usage: MembersRuntimeAccountUsageAccess?,
    onSelect: (String) -> Unit,
    initialQuery: String = "",
    computerAgents: AgentMigrationComputerAgents? = null,
    agentName: String = "",
    eligibility: Map<String, AgentMigrationTargetEligibility>? = null,
    sort: AgentMigrationTargetSort = AgentMigrationTargetSort.Default,
    onSortChange: (AgentMigrationTargetSort) -> Unit = {},
    runtimeFilter: List<String> = emptyList(),
    onToggleRuntime: (String) -> Unit = {},
    onResetRuntimes: () -> Unit = {},
    pickerModelOverride: AgentMigrationTargetPickerModel? = null,
    listSettled: Boolean = true,
    /** Opens a target computer's detail page from the info card's title link; null renders plain text. */
    onOpenComputer: ((String) -> Unit)? = null,
) {
    val timeContext = currentRaftTimeContextProvider?.current
    val nowMillis = timeContext?.nowEpochMillis ?: defaultNowMillis()
    val picker =
        pickerModelOverride
            ?: rememberAgentMigrationTargetPickerModel(
                targets = targets,
                hostedOption = hostedOption,
                agentRuntime = agentRuntime,
                usage = usage,
                eligibility = eligibility,
                sort = sort,
                runtimeFilter = runtimeFilter,
                nowMillis = nowMillis,
            )
    var details by remember { mutableStateOf<String?>(null) }

    AgentMigrationGroupedTargetList(
        options = picker.options,
        hasTargets = targets.isNotEmpty() || hostedOption != null,
        selected = selected,
        enabled = enabled,
        sort = sort,
        onSortChange = onSortChange,
        runtimeChoices = picker.runtimeChoices,
        chosenRuntimes = picker.chosenRuntimes,
        agentRuntime = agentRuntime,
        agentName = agentName,
        onToggleRuntime = onToggleRuntime,
        onResetRuntimes = onResetRuntimes,
        initialQuery = initialQuery,
        onSelect = onSelect,
        onOpenDetails = { details = it },
        listSettled = listSettled && picker.usageSettled,
    )

    targets.firstOrNull { it.id == details }?.let { computer ->
        key(computer.id) {
            val baseUsage = agentMigrationTargetUsageState(computer.id, picker.quota)
            val usageKey = if (baseUsage != null) picker.quota.keys[computer.id] else null
            // Fresh GET on every card open, bypassing the 60 s client cache (sharing any in-flight
            // read; never POST .../refresh, which stays on the manual refresh icon button).
            LaunchedEffect(usageKey, usage?.store) {
                val key = usageKey ?: return@LaunchedEffect
                val store = usage?.store ?: return@LaunchedEffect
                val result = store.read(key, force = true)
                usage.log("agent_migration_target_usage_open_read provider=${key.provider.wire} result=${result.diagnosticsLabel()}")
                if (result is RuntimeAccountUsageLoad.Superseded) {
                    usage.onIdentityChanged()
                }
            }
            val scope = rememberCoroutineScope()
            var refreshForbidden by remember(usageKey) { mutableStateOf(false) }
            val refreshController =
                remember(usageKey, usage?.store, scope) {
                    if (usageKey == null || usage == null) {
                        null
                    } else {
                        AgentMigrationTargetUsageRefreshController(
                            key = usageKey,
                            store = usage.store,
                            scope = scope,
                            log = usage.log,
                            onIdentityChanged = usage.onIdentityChanged,
                            onForbidden = { refreshForbidden = true },
                            nowMillis = { timeContext?.nowEpochMillis ?: defaultNowMillis() },
                        )
                    }
                }
            DisposableEffect(refreshController) {
                onDispose { refreshController?.cancel() }
            }
            val displayedCollectedAt = baseUsage?.load.availableCollectedAtOrNull()
            SideEffect {
                refreshController?.syncDisplayedCollectedAt(displayedCollectedAt)
            }
            val effectiveUsage =
                if (refreshForbidden) {
                    null
                } else {
                    baseUsage?.let { state ->
                        if (refreshController == null) {
                            state
                        } else {
                            state.copy(
                                checkState = refreshController.effectiveCheckState(displayedCollectedAt),
                                answerFlash = refreshController.answerFlash,
                            )
                        }
                    }
                }
            val openComputerAction: (() -> Unit)? =
                onOpenComputer?.let { openComputer ->
                    {
                        details = null
                        openComputer(computer.id)
                    }
                }
            RaftSheet(
                onDismissRequest = { details = null },
                title = computer.name,
                onTitleClick = openComputerAction,
                titleModifier =
                    if (openComputerAction != null) {
                        Modifier.testTag(AgentMigrationTargetTestTags.openComputer(computer.id))
                    } else {
                        Modifier
                    },
                content = {
                    AgentMigrationTargetDetailsContent(
                        computer = computer,
                        agentRuntime = agentRuntime,
                        usage = effectiveUsage,
                        timeContext = timeContext,
                        computerAgents = computerAgents,
                        onRefreshUsage = refreshController?.let { controller -> { controller.refresh() } },
                    )
                },
            )
        }
    }
}

@Composable
private fun agentMigrationTargetGroupHeading(group: AgentMigrationTargetGroup): String? =
    when (group) {
        AgentMigrationTargetGroup.Mine -> stringResource(Res.string.agent_migration_target_group_mine)
        AgentMigrationTargetGroup.Others -> stringResource(Res.string.agent_migration_target_group_others)
        AgentMigrationTargetGroup.Cloud -> null
        AgentMigrationTargetGroup.CantMove -> stringResource(Res.string.agent_migration_target_group_cant_move)
    }

private fun AgentMigrationTargetOption.matchesSearch(needle: String): Boolean =
    label.lowercase().contains(needle) ||
        owner?.lowercase()?.contains(needle) == true ||
        description?.lowercase()?.contains(needle) == true

/**
 * Scroll offset (px) that centers a target row ([rowTopPx], [rowHeightPx]) inside a vertical
 * scroll viewport of [viewportHeightPx], clamped to `0..maxScrollPx` (matching web
 * `TargetComputerList.tsx` `scrollIntoView({ block: "center" })`).
 */
internal fun agentMigrationTargetCenterScrollOffset(
    rowTopPx: Float,
    rowHeightPx: Int,
    viewportHeightPx: Int,
    maxScrollPx: Int,
): Int {
    if (viewportHeightPx <= 0 || maxScrollPx <= 0) return 0
    val rowCenterPx = rowTopPx + rowHeightPx / 2f
    val targetPx = rowCenterPx - viewportHeightPx / 2f
    return targetPx.roundToInt().coerceIn(0, maxScrollPx)
}

/**
 * Whether the target list should (re)center its selected row now: at most twice per open — once
 * when the row first lays out, and once more when the list settles (eligibility + every usage
 * read answered), unless the person already scrolled, searched, sorted or picked. While the list
 * is still settling, each usage or eligibility reply reorders rows and changes their heights;
 * chasing the row after each one scrolled the list one frame late every time, so it shook once
 * per reply (dm:@artin:#219, feedback 3f745acd).
 */
internal fun agentMigrationTargetAutoCenterDue(
    autoCenterDisabled: Boolean,
    autoCenterComplete: Boolean,
    openCenterDone: Boolean,
    listSettled: Boolean,
): Boolean = !autoCenterDisabled && !autoCenterComplete && (listSettled || !openCenterDone)

private data class AgentMigrationRowVerticalBounds(
    val topPx: Float,
    val heightPx: Int,
)

/**
 * Grouped radio target picker matching Web `TargetComputerList.tsx` (slock #17635):
 * toolbar at every count, Recommended caption, framed scrollable list with `Mine` / `Others` /
 * `Cloud` / `CantMove` sections, owner names, runtime marks (struck-through when signed out),
 * wrapping descriptions/reasons/warnings, and inline filter empty recovery links.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentMigrationGroupedTargetList(
    options: List<AgentMigrationTargetOption>,
    hasTargets: Boolean,
    selected: String?,
    enabled: Boolean,
    sort: AgentMigrationTargetSort,
    onSortChange: (AgentMigrationTargetSort) -> Unit,
    runtimeChoices: List<AgentMigrationRuntimeChoice>,
    chosenRuntimes: List<String>,
    agentRuntime: String?,
    agentName: String,
    onToggleRuntime: (String) -> Unit,
    onResetRuntimes: () -> Unit,
    initialQuery: String,
    onSelect: (String) -> Unit,
    onOpenDetails: (String) -> Unit,
    listSettled: Boolean = true,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    var query by remember { mutableStateOf(initialQuery) }
    var pinned by remember { mutableStateOf(selected) }
    val needle = query.trim().lowercase()
    val visible =
        if (needle.isEmpty()) {
            options
        } else {
            options.filter { it.value == pinned || it.matchesSearch(needle) }
        }
    val noMatches = needle.isNotEmpty() && visible.none { it.matchesSearch(needle) }
    val frameShape = RoundedCornerShape(RaftRadius.Container)

    val listScrollState = rememberScrollState()
    var viewportHeightPx by remember { mutableIntStateOf(0) }
    var contentCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val rowCoordsByValue = remember { mutableMapOf<String, LayoutCoordinates>() }
    var selectedRowBounds by remember { mutableStateOf<AgentMigrationRowVerticalBounds?>(null) }
    var autoCenterDisabled by remember { mutableStateOf(initialQuery.isNotEmpty()) }
    var autoCenterComplete by remember { mutableStateOf(false) }
    // The open's first centering happened; until the list settles nothing scrolls again
    // (dm:@artin:#219: re-centering after every usage/eligibility reply jittered the list).
    var openCenterDone by remember { mutableStateOf(false) }
    var programmaticScrollInProgress by remember { mutableStateOf(false) }
    val latestSelected by rememberUpdatedState(selected)

    fun updateSelectedRowBounds() {
        if (autoCenterDisabled || autoCenterComplete) return
        val parent = contentCoords?.takeIf { it.isAttached }
        val child = latestSelected?.let { rowCoordsByValue[it] }?.takeIf { it.isAttached }
        selectedRowBounds =
            if (parent != null && child != null) {
                AgentMigrationRowVerticalBounds(
                    topPx = parent.localPositionOf(child, Offset.Zero).y,
                    heightPx = child.size.height,
                )
            } else {
                null
            }
    }

    val userScrollDetector =
        remember {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y != 0f) {
                        autoCenterDisabled = true
                    }
                    return Offset.Zero
                }
            }
        }

    LaunchedEffect(listScrollState) {
        snapshotFlow { listScrollState.isScrollInProgress && !programmaticScrollInProgress }
            .collect { userScrolling ->
                if (userScrolling) {
                    autoCenterDisabled = true
                }
            }
    }

    val visibleKeys = remember(visible) { visible.map { it.value } }
    LaunchedEffect(
        selected,
        visibleKeys,
        listSettled,
        autoCenterDisabled,
        autoCenterComplete,
        viewportHeightPx,
        listScrollState.maxValue,
        selectedRowBounds,
    ) {
        if (!agentMigrationTargetAutoCenterDue(autoCenterDisabled, autoCenterComplete, openCenterDone, listSettled)) {
            return@LaunchedEffect
        }
        val currentSelected = selected ?: return@LaunchedEffect
        withFrameNanos { }
        if (!agentMigrationTargetAutoCenterDue(autoCenterDisabled, autoCenterComplete, openCenterDone, listSettled)) {
            return@LaunchedEffect
        }
        val maxScroll = listScrollState.maxValue
        if (maxScroll == Int.MAX_VALUE) return@LaunchedEffect
        val viewport = viewportHeightPx
        if (viewport <= 0) return@LaunchedEffect
        val parent = contentCoords?.takeIf { it.isAttached } ?: return@LaunchedEffect
        val row = rowCoordsByValue[currentSelected]?.takeIf { it.isAttached } ?: return@LaunchedEffect
        val rowHeightPx = row.size.height
        if (rowHeightPx <= 0) return@LaunchedEffect
        val rowTopPx = parent.localPositionOf(row, Offset.Zero).y
        val targetScroll =
            agentMigrationTargetCenterScrollOffset(
                rowTopPx = rowTopPx,
                rowHeightPx = rowHeightPx,
                viewportHeightPx = viewport,
                maxScrollPx = maxScroll,
            )
        if (listScrollState.value != targetScroll) {
            programmaticScrollInProgress = true
            try {
                listScrollState.scrollTo(targetScroll)
            } finally {
                programmaticScrollInProgress = false
            }
        }
        openCenterDone = true
        if (listSettled) {
            autoCenterComplete = true
        }
    }

    val searchPlaceholder = stringResource(Res.string.agent_migration_target_search)
    val clearSearchLabel = stringResource(Res.string.agent_migration_target_clear_search)
    val noMatchLabel = stringResource(Res.string.agent_migration_target_no_matches)
    val emptyLabel = stringResource(Res.string.agent_migration_detail_no_other_attached_computer)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Toolbar at every count (slock #17656): search keeps at least 128dp (8rem) on one row;
        // when the sort + filter controls would squeeze it below that, the controls wrap onto line 2.
        AgentMigrationTargetToolbarLayout(
            modifier = Modifier.fillMaxWidth(),
            search = {
                val dismissKeyboard = rememberRaftKeyboardDismiss()
                RaftTextField(
                    value = query,
                    onValueChange = { next ->
                        autoCenterDisabled = true
                        query = next
                        pinned = selected
                    },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = searchPlaceholder,
                    enabled = enabled && options.isNotEmpty(),
                    leading = { RaftGlyphIcon(RaftGlyph.Search, size = 16.dp) },
                    trailingAction =
                        if (query.isNotEmpty()) {
                            {
                                RaftTextFieldClearAction(
                                    onClear = {
                                        autoCenterDisabled = true
                                        query = ""
                                        pinned = selected
                                    },
                                    label = clearSearchLabel,
                                    enabled = enabled,
                                )
                            }
                        } else {
                            null
                        },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { dismissKeyboard() }),
                )
            },
            controls = {
                Row(
                    modifier = Modifier.testTag(AgentMigrationTargetTestTags.ControlsRow),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AgentMigrationTargetSortMenu(
                        sort = sort,
                        onSelect = { next ->
                            autoCenterDisabled = true
                            onSortChange(next)
                        },
                        enabled = enabled && hasTargets,
                    )
                    AgentMigrationTargetRuntimeFilter(
                        choices = runtimeChoices,
                        chosen = chosenRuntimes,
                        agentRuntime = agentRuntime,
                        agentName = agentName,
                        enabled = enabled && hasTargets,
                        onToggle = { runtime ->
                            autoCenterDisabled = true
                            onToggleRuntime(runtime)
                        },
                        onReset = {
                            autoCenterDisabled = true
                            onResetRuntimes()
                        },
                    )
                }
            },
        )
        if (sort == AgentMigrationTargetSort.Recommended) {
            RaftText(
                text = stringResource(Res.string.agent_migration_target_sort_caption),
                style = typography.footnote,
                color = colors.foregroundMuted,
                modifier = Modifier.testTag(AgentMigrationTargetTestTags.OrderCaption),
            )
        }
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(colors.layerCard, frameShape)
                    .border(RaftStroke.Hairline, colors.lineHairline, frameShape)
                    .padding(4.dp)
                    .heightIn(max = RaftChoiceListDefaults.ScrollMaxHeight)
                    .testTag(AgentMigrationTargetTestTags.ScrollList)
                    .onSizeChanged { viewportHeightPx = it.height }
                    .nestedScroll(userScrollDetector)
                    .verticalScroll(listScrollState)
                    .onGloballyPositioned { coords ->
                        contentCoords = coords
                        updateSelectedRowBounds()
                    }
                    .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            when {
                !hasTargets || (options.isEmpty() && chosenRuntimes.isEmpty()) ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                            .testTag(AgentMigrationTargetTestTags.Empty),
                    ) {
                        RaftText(emptyLabel, style = typography.callout, color = colors.foregroundHint)
                    }
                options.isEmpty() -> {
                    FlowRow(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .testTag(AgentMigrationTargetTestTags.FilterEmpty),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        RaftText(
                            text = stringResource(Res.string.agent_migration_target_runtime_empty),
                            style = typography.callout,
                            color = colors.foregroundHint,
                        )
                        RaftTextLink(
                            text = stringResource(Res.string.agent_migration_target_runtime_clear),
                            onClick = {
                                autoCenterDisabled = true
                                onResetRuntimes()
                            },
                            enabled = enabled,
                            style = typography.callout,
                            modifier = Modifier.testTag(AgentMigrationTargetTestTags.RuntimeReset),
                        )
                    }
                }
                else -> {
                    var renderedGroups = 0
                    AgentMigrationTargetGroup.entries.forEach { group ->
                        val groupRows = visible.filter { it.group == group }
                        if (groupRows.isEmpty()) return@forEach
                        val heading = agentMigrationTargetGroupHeading(group)
                        if (renderedGroups > 0 && heading == null) {
                            RaftSeparator(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                        }
                        if (heading != null) {
                            RaftText(
                                text = heading,
                                style = typography.caption.copy(fontWeight = FontWeight.Bold),
                                color = colors.foregroundHint,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(
                                            start = 10.dp,
                                            end = 10.dp,
                                            top = if (renderedGroups == 0) 6.dp else 10.dp,
                                            bottom = 2.dp,
                                        )
                                        .testTag(AgentMigrationTargetTestTags.groupHeading(group)),
                            )
                        }
                        renderedGroups += 1
                        groupRows.forEach { row ->
                            key(row.value) {
                                DisposableEffect(row.value) {
                                    onDispose {
                                        rowCoordsByValue.remove(row.value)
                                    }
                                }
                                AgentMigrationGroupedTargetRow(
                                    row = row,
                                    selected = row.value == selected,
                                    enabled = enabled,
                                    onSelect = {
                                        autoCenterDisabled = true
                                        onSelect(row.value)
                                    },
                                    onOpenDetails = { onOpenDetails(row.value) },
                                    modifier =
                                        Modifier
                                            .testTag(AgentMigrationTargetTestTags.row(row.value))
                                            .onGloballyPositioned { coords ->
                                                rowCoordsByValue[row.value] = coords
                                                if (row.value == latestSelected) {
                                                    updateSelectedRowBounds()
                                                }
                                            },
                                )
                            }
                        }
                    }
                    if (noMatches) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                            RaftText(noMatchLabel, style = typography.callout, color = colors.foregroundHint)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Minimum width the Move dialog search box keeps (`8rem` = `128.dp`, web `TargetComputerList`,
 * slock #17656) before the sort/runtime controls wrap onto a second line underneath it.
 */
private val AgentMigrationSearchMinInlineWidth = 128.dp

@Composable
private fun AgentMigrationTargetToolbarLayout(
    search: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        modifier = modifier,
        content = {
            search()
            controls()
        },
    ) { measurables, constraints ->
        val gapPx = 8.dp.roundToPx()
        val minSearchPx = AgentMigrationSearchMinInlineWidth.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val controlsPlaceable = measurables[1].measure(loose)
        val availableForSearch =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth - controlsPlaceable.width - gapPx
            } else {
                Int.MAX_VALUE
            }
        val singleRow = !constraints.hasBoundedWidth || availableForSearch >= minSearchPx
        if (singleRow) {
            val searchConstraints =
                if (constraints.hasBoundedWidth) {
                    loose.copy(minWidth = availableForSearch, maxWidth = availableForSearch)
                } else {
                    loose
                }
            val searchPlaceable = measurables[0].measure(searchConstraints)
            val width =
                if (constraints.hasBoundedWidth) {
                    constraints.maxWidth
                } else {
                    searchPlaceable.width + gapPx + controlsPlaceable.width
                }
            val height = maxOf(searchPlaceable.height, controlsPlaceable.height)
            layout(width, height) {
                searchPlaceable.placeRelative(0, (height - searchPlaceable.height) / 2)
                controlsPlaceable.placeRelative(searchPlaceable.width + gapPx, (height - controlsPlaceable.height) / 2)
            }
        } else {
            val searchPlaceable =
                measurables[0].measure(loose.copy(minWidth = constraints.maxWidth, maxWidth = constraints.maxWidth))
            val height = searchPlaceable.height + gapPx + controlsPlaceable.height
            layout(constraints.maxWidth, height) {
                searchPlaceable.placeRelative(0, 0)
                controlsPlaceable.placeRelative(0, searchPlaceable.height + gapPx)
            }
        }
    }
}

@Composable
private fun AgentMigrationGroupedTargetRow(
    row: AgentMigrationTargetOption,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onOpenDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val rowEnabled = enabled && row.enabled
    val hasAction = row.value != HOSTED_TARGET_CHOICE
    // Web TargetComputerList: the owner after the name greys like the name; the lines under it
    // (reason, description, usage) drop only to `foreground-hint` (raft-ui 0.116.2 ChoiceList).
    val ownerColor = if (rowEnabled) colors.foregroundMuted else colors.foregroundDisabled
    val metaColor = if (rowEnabled) colors.foregroundMuted else colors.foregroundHint
    val source = rememberRaftInteractionSource()

    Box(modifier.fillMaxWidth()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = selected,
                        interactionSource = source,
                        indication = null,
                        enabled = rowEnabled,
                        role = Role.RadioButton,
                        onClick = onSelect,
                    )
                    .heightIn(min = RaftChoiceListDefaults.RowMinHeight)
                    .padding(
                        start = 10.dp,
                        end = if (hasAction) RaftChoiceListDefaults.ActionInset else 10.dp,
                        top = 10.dp,
                        bottom = 10.dp,
                    ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            RaftRadio(selected = selected, onClick = null, enabled = rowEnabled)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = row.label,
                        style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = if (rowEnabled) colors.foreground else colors.foregroundDisabled,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (row.thisDevice) {
                        RaftBadge(
                            text = stringResource(Res.string.settings_signed_in_devices_this_device),
                            appearance = RaftBadgeAppearance.Soft,
                            variant = RaftBadgeVariant.Muted,
                            modifier = Modifier.testTag(AgentMigrationTargetTestTags.ThisDeviceBadge),
                        )
                    }
                    row.owner?.let { ownerName ->
                        RaftText(
                            text = ownerName,
                            style = typography.subhead,
                            color = ownerColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag(AgentMigrationTargetTestTags.owner(row.value)),
                        )
                    }
                }
                if (row.reason != null) {
                    RaftText(
                        text = keepReasonPhrasesWhole(row.reason),
                        style = typography.footnote,
                        color = metaColor,
                        modifier = Modifier.testTag(AgentMigrationTargetTestTags.reason(row.value)),
                    )
                } else {
                    row.description?.let { desc ->
                        RaftText(
                            text = desc,
                            style = typography.footnote,
                            color = metaColor,
                            modifier = Modifier.testTag(AgentMigrationTargetTestTags.description(row.value)),
                        )
                    }
                    row.warning?.let { warn ->
                        RaftText(
                            text = keepReasonPhrasesWhole(warn),
                            style = typography.footnote,
                            color = colors.warningStrong,
                            modifier = Modifier.testTag(AgentMigrationTargetTestTags.warning(row.value)),
                        )
                    }
                    row.usageLine?.let { usageText ->
                        // Shown whole (#proj-mobile:#572): no line cap, no ellipsis.
                        RaftText(
                            text = usageText,
                            style = typography.footnote,
                            color = metaColor,
                            modifier = Modifier.testTag(AgentMigrationTargetTestTags.usage(row.value)),
                        )
                    }
                    // #proj-mobile:#533: the runtime marks, then the info as one group, on one line
                    // while both fit; otherwise the whole info wraps under the marks, uncut, and
                    // breaks only between its facts when wider than the row by itself. Every mark
                    // is drawn (#proj-mobile:#572); marks wider than the row break only between marks.
                    RaftChoiceListMetaLine(
                        groups =
                            listOfNotNull(
                                row.runtimes.takeIf { it.isNotEmpty() }?.let { runtimes ->
                                    RaftChoiceListMetaGroup.Content { color ->
                                        AgentMigrationTargetRuntimeMarks(machineId = row.value, runtimes = runtimes, color = color)
                                    }
                                },
                                RaftChoiceListMetaGroup.Facts(row.infoFacts, Modifier.testTag(AgentMigrationTargetTestTags.info(row.value))),
                            ),
                        enabled = rowEnabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        if (hasAction) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 4.dp),
            ) {
                RaftIconButton(
                    onClick = onOpenDetails,
                    tooltip = stringResource(Res.string.agent_migration_target_details, row.label),
                    modifier = Modifier.testTag(AgentMigrationTargetTestTags.detailsButton(row.value)),
                    variant = RaftButtonVariant.Ghost,
                ) {
                    RaftGlyphIcon(RaftGlyph.Info, size = 18.dp)
                }
            }
        }
    }
}

/** The usage the details show: null when the viewer may not read it there (no section). */
private fun agentMigrationTargetUsageState(machineId: String, quota: RuntimeQuotaLoads): ComputerRuntimeUsageSheetState? {
    if (machineId !in quota.keys) return null
    val load = quota.loads[machineId]
    if (load is RuntimeAccountUsageLoad.Forbidden) return null
    return ComputerRuntimeUsageSheetState(load = load, loading = load == null)
}

/** The details sheet without its window, for screenshots. */
@Composable
internal fun AgentMigrationTargetDetailsSurface(
    computer: AgentMigrationComputer,
    agentRuntime: String?,
    usage: ComputerRuntimeUsageSheetState?,
    timeContext: RaftTimeContext?,
    modifier: Modifier = Modifier,
    computerAgents: AgentMigrationComputerAgents? = null,
    onOpenComputer: (() -> Unit)? = null,
    onRefreshUsage: (() -> Unit)? = null,
) {
    RaftSheetSurface(
        title = computer.name,
        modifier = modifier,
        onTitleClick = onOpenComputer,
        titleModifier =
            if (onOpenComputer != null) {
                Modifier.testTag(AgentMigrationTargetTestTags.openComputer(computer.id))
            } else {
                Modifier
            },
        content = {
            AgentMigrationTargetDetailsContent(
                computer = computer,
                agentRuntime = agentRuntime,
                usage = usage,
                timeContext = timeContext,
                computerAgents = computerAgents,
                onRefreshUsage = onRefreshUsage,
            )
        },
    )
}

/**
 * Web TargetComputerDetails: the computer page's usage card for the agent's runtime (when the
 * viewer may read it), with an explicit Refresh usage icon button at the end of its title for
 * online computers (slock#19332, raft-design#1696), then Agents (left out while the count is
 * unknown), Memory and Disk, each "free of total", "Not reported yet", or for an offline computer
 * how long it has been offline. An offline computer's usage says when it last reported.
 */
@Composable
private fun AgentMigrationTargetDetailsContent(
    computer: AgentMigrationComputer,
    agentRuntime: String?,
    usage: ComputerRuntimeUsageSheetState?,
    timeContext: RaftTimeContext?,
    computerAgents: AgentMigrationComputerAgents?,
    onRefreshUsage: (() -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (usage != null && agentRuntime != null) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        stringResource(Res.string.settings_computers_runtime_usage_title, build.raft.app.data.observeRuntimeCatalogDisplayName(agentRuntime)),
                        modifier = Modifier.weight(1f),
                        style = typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.foregroundMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!computer.offline && onRefreshUsage != null) {
                        RaftIconButton(
                            onClick = onRefreshUsage,
                            tooltip = stringResource(Res.string.agent_migration_target_refresh_usage),
                            modifier = Modifier.testTag(AgentMigrationTargetTestTags.refreshUsage(computer.id)),
                            variant = RaftButtonVariant.Ghost,
                            size = RaftIconButtonSize.Md,
                            loading = usage.checkState == ComputerRuntimeUsageCheckState.Checking,
                            loadingLabel = stringResource(Res.string.common_refreshing),
                        ) {
                            RaftSlotIcon(RaftLucideIconName.RefreshCw)
                        }
                    }
                }
                val available = (usage.load as? RuntimeAccountUsageLoad.Loaded)?.read as? RuntimeAccountUsageRead.Available
                // Web `RuntimeUsageContents metadata`: an offline computer's usage says when it last reported,
                // in place of "Updated …".
                val lastReported =
                    if (computer.offline && available != null) {
                        val reported =
                            available.snapshot.collectedAt
                                ?.let { raftRelativeTimestampLabel(it, timeContext, clampFuture = true) }
                                ?.takeIf { it.isNotEmpty() }
                                ?: stringResource(Res.string.settings_computers_runtime_usage_recently)
                        stringResource(Res.string.agent_migration_target_last_reported, reported)
                    } else {
                        null
                    }
                ComputerRuntimeUsageContents(usage, timeContext, metadata = lastReported)
            }
            RaftSeparator()
        }
        val offlineFor =
            if (computer.offline) {
                val now = timeContext?.nowEpochMillis ?: defaultNowMillis()
                agentMigrationOfflineDuration(computer.lastHeartbeat, now, computer.offlineObservedAtMs)?.let { (unit, count) -> agentMigrationDurationText(unit, count) }
            } else {
                null
            }
        // In the row's order: agents, memory, disk (web #11086). Opened for one row, nothing is cut off.
        val infoCopy = rememberAgentMigrationTargetInfoCopy()
        val agentsTitle = stringResource(Res.string.agent_migration_target_agents_title)
        computer.agentCount?.let { count ->
            // Which agents, not only how many (artin 11-14): their faces on one line after the count.
            val agents = computerAgents?.byMachine?.get(computer.id).orEmpty()
            AgentMigrationSizeSection(title = agentsTitle, text = infoCopy.agents(count)) {
                if (computerAgents != null && agents.isNotEmpty()) AgentMigrationAgentAvatarRow(agents, computerAgents, agentsTitle)
            }
        }
        AgentMigrationSizeSection(
            title = stringResource(Res.string.agent_migration_target_memory),
            text =
                agentMigrationSizeText(
                    computer.liveMemoryStatus(),
                    computer.offline,
                    offlineFor,
                    SizeWords(
                        Res.string.agent_migration_target_memory_unknown,
                        Res.string.agent_migration_target_memory_offline,
                        Res.string.agent_migration_target_memory_offline_for
                    )
                )
        )
        AgentMigrationSizeSection(
            title = stringResource(Res.string.agent_migration_target_disk),
            text =
                agentMigrationSizeText(
                    computer.liveDiskStatus(),
                    computer.offline,
                    offlineFor,
                    SizeWords(
                        Res.string.agent_migration_target_disk_unknown,
                        Res.string.agent_migration_target_disk_offline,
                        Res.string.agent_migration_target_disk_offline_for
                    ),
                    // A disk reads in decimal units, memory in binary (web TargetComputerDetails, #14306).
                    formatSize = { RaftFormat.diskBytes(it) }
                )
        )
    }
}

private class SizeWords(
    val unknown: org.jetbrains.compose.resources.StringResource,
    val offline: org.jetbrains.compose.resources.StringResource,
    val offlineFor: org.jetbrains.compose.resources.StringResource
)

@Composable
private fun agentMigrationSizeText(
    status: ComputerSizeStatus?,
    offline: Boolean,
    offlineFor: String?,
    words: SizeWords,
    formatSize: (Double) -> String = { RaftFormat.bytes(it) }
): String =
    when {
        // What is used, as the row says it, then free of total (web #11855 `usedDetail`).
        status != null ->
            stringResource(
                Res.string.agent_migration_target_used_detail,
                "${agentMigrationResourceUsedPercent(status)}%",
                formatSize(status.availableBytes),
                formatSize(status.totalBytes)
            )
        offline && offlineFor != null -> stringResource(words.offlineFor, offlineFor)
        offline -> stringResource(words.offline)
        else -> stringResource(words.unknown)
    }

@Composable
private fun agentMigrationDurationText(unit: AgentMigrationDurationUnit, count: Int): String {
    val one = count == 1
    return when (unit) {
        AgentMigrationDurationUnit.Minutes ->
            stringResource(if (one) Res.string.agent_migration_target_duration_minutes_one else Res.string.agent_migration_target_duration_minutes_other, count)
        AgentMigrationDurationUnit.Hours ->
            stringResource(if (one) Res.string.agent_migration_target_duration_hours_one else Res.string.agent_migration_target_duration_hours_other, count)
        AgentMigrationDurationUnit.Days ->
            stringResource(if (one) Res.string.agent_migration_target_duration_days_one else Res.string.agent_migration_target_duration_days_other, count)
    }
}

@Composable
private fun AgentMigrationSizeSection(title: String, text: String, extra: @Composable () -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        RaftText(title, style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.Bold), color = RaftTheme.colors.foreground)
        RaftText(text, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
        extra()
    }
}

private val AgentMigrationAgentAvatarSize = RaftAvatarSize.Md
private val AgentMigrationAgentAvatarGap = 8.dp

/**
 * The computer's agents on one line: as many faces as fit, each with its live light; a click or a
 * tap opens the agent's profile, and a mouse resting on a face shows the agent's profile card (web
 * AgentRackSlot). When they don't all fit, the last place is a "+N" chip opening the whole list.
 */
@Composable
private fun AgentMigrationAgentAvatarRow(agents: List<MemberProfile>, source: AgentMigrationComputerAgents, title: String) {
    var showAll by remember { mutableStateOf(false) }
    // Room for the lights, which hang past the faces' right and bottom edges.
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 6.dp, end = 4.dp, bottom = 4.dp)) {
        val slot = AgentMigrationAgentAvatarSize.edge
        val gap = AgentMigrationAgentAvatarGap
        val fit = maxOf(1, ((maxWidth + gap) / (slot + gap)).toInt())
        val shown = if (agents.size <= fit) agents else agents.take(fit - 1)
        val more = agents.size - shown.size
        Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
            shown.forEach { agent -> key(agent.id.value) { AgentMigrationAgentAvatar(agent, source) } }
            if (more > 0) {
                val label = stringResource(Res.string.agent_migration_target_agents_show_all, agents.size)
                RaftAvatarGroupCount(
                    text = "+$more",
                    size = AgentMigrationAgentAvatarSize,
                    modifier =
                        Modifier
                            .raftClickable(onClick = { showAll = true }, onClickLabel = label, shape = RoundedCornerShape(4.dp))
                            .semantics { contentDescription = label }
                )
            }
        }
    }
    if (showAll) {
        RaftSheet(
            onDismissRequest = { showAll = false },
            title = title,
            content = {
                Column(Modifier.fillMaxWidth()) {
                    agents.forEach { agent ->
                        key(agent.id.value) {
                            AgentMigrationAgentListRow(agent, source) {
                                showAll = false
                                source.onOpenProfile(agent)
                            }
                        }
                    }
                }
            }
        )
    }
}

private fun MemberProfile.agentMigrationName(): String = displayName.trim().ifBlank { handle }

@Composable
private fun AgentMigrationAgentFace(agent: MemberProfile, status: RaftAgentStatusIndicatorState?) {
    val size = AgentMigrationAgentAvatarSize
    RaftAvatarWithStatus(statusColor = status?.color, avatarSize = size.edge, cutoutColor = LocalRaftSurfaceColor.current) {
        RaftAppAvatarSticker(
            kind = RaftAvatarKind.Agent,
            avatarWireValue = agent.avatarWireValueForAvatarSlot(),
            label = agent.agentMigrationName(),
            size = size,
            cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Agent, agent.id.value)
        )
    }
}

/**
 * One face of the row (web AgentRackSlot): a click or a tap opens the agent's profile; a mouse or
 * trackpad pointer resting on it shows the agent's profile card (the @mention card, no buttons),
 * which the click closes.
 */
@Composable
private fun AgentMigrationAgentAvatar(agent: MemberProfile, source: AgentMigrationComputerAgents) {
    val status = rememberRaftAgentStatusIndicatorState(source.agentStatusResolver, agent.id.value)
    val state = rememberRaftPreviewCardState()
    val name = agent.agentMigrationName()
    val catalogServerId = agent.serverId?.value ?: source.serverId
    build.raft.app.data.EnsureServerModelLabelCatalog(catalogServerId)
    val modelLabelCatalog = build.raft.app.data.RaftModelLabelCatalogs.observeCatalog(catalogServerId)
    val runtimeCatalogs = build.raft.app.data.RaftRuntimeCatalogNames.observeCatalogs()
    RaftPreviewCard(
        state = state,
        card = {
            RaftProfilePreviewCardContent(
                model =
                    remember(agent, status, source.serverId, modelLabelCatalog, runtimeCatalogs) {
                        raftProfilePreviewCardModel(
                            agent,
                            status,
                            viewerServerId = source.serverId,
                            modelLabelCatalog = modelLabelCatalog,
                        )
                    },
            )
        }
    ) {
        // A screen reader's activation opens the profile as a click does.
        val faceSource = rememberRaftInteractionSource()
        Row(
            Modifier
                .raftClickable(
                    onClick = {
                        state.dismiss()
                        source.onOpenProfile(agent)
                    },
                    onClickLabel = name,
                    shape = RoundedCornerShape(4.dp),
                    // No clip: it cut the presence light's overhang and the dark die-cut ring.
                    // The press darkens the face instead ([RaftAvatarTrigger]).
                    tier = RaftHoverTier.None,
                    interactionSource = faceSource,
                    clipToShape = false,
                )
                .semantics { contentDescription = name }
        ) {
            RaftAvatarTrigger(faceSource) { AgentMigrationAgentFace(agent, status) }
        }
    }
}

/** A row of the whole list: face, name and live status; a tap opens the profile. */
@Composable
private fun AgentMigrationAgentListRow(agent: MemberProfile, source: AgentMigrationComputerAgents, onClick: () -> Unit) {
    val status = rememberRaftAgentStatusIndicatorState(source.agentStatusResolver, agent.id.value)
    RaftListRow(
        title = agent.agentMigrationName(),
        onClick = onClick,
        subtitle = status?.localizedMemberStatusLabel(),
        text = RaftListRowText.Member,
        leading = { AgentMigrationAgentFace(agent, status) }
    )
}
