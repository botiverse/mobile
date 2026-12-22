package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import build.raft.app.data.ComputerReadinessFact
import build.raft.app.data.ComputerReadinessResource
import build.raft.app.data.DataResult
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.SettingsComputerAcceptedUpgrade
import build.raft.app.data.SettingsComputerControlState
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SettingsComputerUpgradeRefusal
import build.raft.app.data.SettingsComputerUpgradeRequest
import build.raft.app.data.SettingsComputerUpgradeRequestSnapshot
import build.raft.app.data.SharedComputersIntent
import build.raft.app.data.SharedComputersLoadStatus
import build.raft.app.data.SharedComputersStore
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.selectComputerServerSlice
import build.raft.app.data.settingsComputerCanControl
import build.raft.app.data.settingsComputerUpgradeAvailabilityKey
import build.raft.app.data.toSettingsComputerSnapshot
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.model.AgentReadinessFact
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import kotlinx.coroutines.launch

/*
 * Parity with `botiverse/slock` `#18264` (`packages/web/src/features/agent/computerFeatureUpgradeState.ts`):
 * resolves `computer_feature_too_old` readiness & model-picker upgrade actions against the Computer's
 * live upgrade model (`raftComputerUpgradeModel`) and formats Kirby's exact localized copy.
 */

internal enum class ComputerFeatureTooOldBehaviour {
    Blocked,
    Advisory,
}

internal data class ComputerFeatureTooOldParams(
    val featureKind: ComputerFeatureTooOldKind,
    val runtime: String,
    val model: String?,
    val minVersion: String?,
    val currentVersion: String?,
    val managedByDesktop: Boolean,
)

internal fun parseComputerFeatureTooOldParams(
    fact: AgentReadinessFact,
    fallbackRuntimeId: String? = null,
): ComputerFeatureTooOldParams {
    val featureKind =
        ComputerFeatureTooOldKind.fromWire(fact.featureKind) ?: ComputerFeatureTooOldKind.BuiltinCatalogModel
    val runtime = fact.runtime?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackRuntimeId?.trim().orEmpty()
    val model =
        fact.model?.trim()?.takeIf { it.isNotEmpty() }
            ?: fact.resource?.takeIf { it.kind == "model" }?.model?.trim()?.takeIf { it.isNotEmpty() }
    val minVersion = fact.minVersion?.trim()?.takeIf { it.isNotEmpty() }
    val currentVersion = fact.currentVersion?.trim()?.takeIf { it.isNotEmpty() }
    return ComputerFeatureTooOldParams(
        featureKind = featureKind,
        runtime = runtime,
        model = model,
        minVersion = minVersion,
        currentVersion = currentVersion,
        managedByDesktop = fact.managedByDesktop == true,
    )
}

internal fun parseComputerFeatureTooOldParams(
    fact: ComputerReadinessFact,
    fallbackRuntimeId: String? = null,
): ComputerFeatureTooOldParams {
    val featureKind =
        ComputerFeatureTooOldKind.fromWire(fact.featureKind) ?: ComputerFeatureTooOldKind.BuiltinCatalogModel
    val runtime = fact.runtime?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackRuntimeId?.trim().orEmpty()
    val model =
        fact.model?.trim()?.takeIf { it.isNotEmpty() }
            ?: (fact.resource as? ComputerReadinessResource.Model)?.model?.trim()?.takeIf { it.isNotEmpty() }
    val minVersion = fact.minVersion?.trim()?.takeIf { it.isNotEmpty() }
    val currentVersion = fact.currentVersion?.trim()?.takeIf { it.isNotEmpty() }
    return ComputerFeatureTooOldParams(
        featureKind = featureKind,
        runtime = runtime,
        model = model,
        minVersion = minVersion,
        currentVersion = currentVersion,
        managedByDesktop = fact.managedByDesktop == true,
    )
}

internal sealed interface ComputerFeatureUpgradeResolution {
    data object Reading : ComputerFeatureUpgradeResolution
    data class OneClick(val targetVersion: String) : ComputerFeatureUpgradeResolution
    data class Upgrading(val targetVersion: String) : ComputerFeatureUpgradeResolution
    data object ManagedByDesktop : ComputerFeatureUpgradeResolution
    data class NoControl(val ownerName: String?) : ComputerFeatureUpgradeResolution
    data object TargetBelowMin : ComputerFeatureUpgradeResolution
    data object OpenComputer : ComputerFeatureUpgradeResolution
}

internal fun resolutionShowsUpgradeButton(resolution: ComputerFeatureUpgradeResolution): Boolean =
    resolution is ComputerFeatureUpgradeResolution.OneClick ||
        resolution is ComputerFeatureUpgradeResolution.Upgrading

private fun RaftComputerCardState.targetVersionOrNull(): String? =
    when (this) {
        is RaftComputerCardState.OneClick -> version
        is RaftComputerCardState.Upgrading -> version
        is RaftComputerCardState.ManualUpgrade -> version
        is RaftComputerCardState.SystemService -> version
        is RaftComputerCardState.Commands -> version
        RaftComputerCardState.Reinstall,
        RaftComputerCardState.Reading,
        RaftComputerCardState.CannotCheck,
        RaftComputerCardState.UpToDate,
        RaftComputerCardState.ManagedByDesktop -> null
    }

/**
 * Maps [RaftComputerCardState] + control permission + target version check onto one exact UI
 * resolution (`resolveComputerFeatureUpgradeAction` in `computerFeatureUpgradeState.ts`).
 * Checks `UpToDate` and `targetVersion < minVersion` BEFORE `canControl` so a non-controller is
 * never told to ask the owner to upgrade to a release that still lacks support.
 */
internal fun resolveComputerFeatureUpgradeAction(
    cardState: RaftComputerCardState?,
    machineRowLoaded: Boolean,
    machineOnline: Boolean,
    canControl: Boolean,
    minVersion: String?,
    currentVersion: String?,
    managedByDesktopHint: Boolean = false,
    ownerName: String? = null,
): ComputerFeatureUpgradeResolution {
    if (cardState == null) {
        if (!machineRowLoaded) return ComputerFeatureUpgradeResolution.Reading
        if (!canControl) return ComputerFeatureUpgradeResolution.NoControl(ownerName)
        return if (managedByDesktopHint) {
            ComputerFeatureUpgradeResolution.ManagedByDesktop
        } else {
            ComputerFeatureUpgradeResolution.OpenComputer
        }
    }
    if (cardState is RaftComputerCardState.Reading) {
        if (!machineRowLoaded) return ComputerFeatureUpgradeResolution.Reading
        if (!canControl) return ComputerFeatureUpgradeResolution.NoControl(ownerName)
        return if (managedByDesktopHint) {
            ComputerFeatureUpgradeResolution.ManagedByDesktop
        } else {
            ComputerFeatureUpgradeResolution.OpenComputer
        }
    }
    if (cardState is RaftComputerCardState.UpToDate) {
        return ComputerFeatureUpgradeResolution.TargetBelowMin
    }
    val cardTargetVersion = cardState.targetVersionOrNull()
    if (cardTargetVersion != null && !computerUpgradeTargetReachesMin(cardTargetVersion, minVersion, currentVersion)) {
        return ComputerFeatureUpgradeResolution.TargetBelowMin
    }
    if (!canControl) return ComputerFeatureUpgradeResolution.NoControl(ownerName)
    if (cardState is RaftComputerCardState.Upgrading) {
        return ComputerFeatureUpgradeResolution.Upgrading(cardState.version)
    }
    if (cardState is RaftComputerCardState.OneClick && machineOnline) {
        return ComputerFeatureUpgradeResolution.OneClick(cardState.version)
    }
    if (cardState is RaftComputerCardState.ManagedByDesktop) {
        return ComputerFeatureUpgradeResolution.ManagedByDesktop
    }
    return ComputerFeatureUpgradeResolution.OpenComputer
}

/** Injectable localized copy resolver so [formatComputerFeatureTooOldDetail] and [formatComputerFeaturePickerSentence] are pure & unit-testable. */
internal interface ComputerFeatureTooOldCopy {
    val thisComputer: String
    fun blockedLeadWithMinAndCurrent(model: String, min: String, computer: String, current: String): String
    fun blockedLeadWithMin(model: String, min: String): String
    fun blockedLeadNewerWithCurrent(model: String, computer: String, current: String): String
    fun blockedLeadNewer(model: String): String
    fun blockedActionDefault(computer: String): String
    val blockedActionPickAnother: String
    val messagesKept: String
    fun advisoryAntigravityWithCurrent(runtime: String, computer: String, min: String, current: String): String
    fun advisoryAntigravity(runtime: String, computer: String, min: String): String
    fun advisorySessionKeepsGoing(computer: String): String
    fun endingDesktop(computer: String): String
    fun endingNoControl(owner: String, computer: String): String
    fun endingNoControlUnknownOwner(computer: String): String
    val endingTargetBelowMin: String
    fun endingOpenComputer(link: String): String
    fun computerPageLink(computer: String): String
    fun pickerAdvisoryWithCurrent(min: String, computer: String, current: String, runtime: String): String
    fun pickerAdvisory(min: String, runtime: String): String
    fun pickerBlockedWithMinAndCurrent(model: String, min: String, computer: String, current: String): String
    fun pickerBlockedWithMin(model: String, min: String): String
    fun pickerBlockedNewerWithCurrent(model: String, computer: String, current: String): String
    fun pickerBlockedNewer(model: String): String
}

internal fun formatEndingSentence(
    copy: ComputerFeatureTooOldCopy,
    resolution: ComputerFeatureUpgradeResolution,
    computer: String,
    includeOpenComputer: Boolean = false,
): String? =
    when (resolution) {
        ComputerFeatureUpgradeResolution.ManagedByDesktop -> copy.endingDesktop(computer)
        is ComputerFeatureUpgradeResolution.NoControl ->
            if (!resolution.ownerName.isNullOrBlank()) {
                copy.endingNoControl(resolution.ownerName, computer)
            } else {
                copy.endingNoControlUnknownOwner(computer)
            }
        ComputerFeatureUpgradeResolution.TargetBelowMin -> copy.endingTargetBelowMin
        ComputerFeatureUpgradeResolution.OpenComputer ->
            if (includeOpenComputer) copy.endingOpenComputer(copy.computerPageLink(computer)) else null
        ComputerFeatureUpgradeResolution.Reading,
        is ComputerFeatureUpgradeResolution.OneClick,
        is ComputerFeatureUpgradeResolution.Upgrading -> null
    }

internal fun formatComputerFeatureTooOldDetail(
    copy: ComputerFeatureTooOldCopy,
    behaviour: ComputerFeatureTooOldBehaviour,
    params: ComputerFeatureTooOldParams,
    computerName: String?,
    resolution: ComputerFeatureUpgradeResolution,
    omitOpenComputerEnding: Boolean = false,
    runtimeDisplayName: (String) -> String = ::raftAgentRuntimeDisplayName,
): String {
    val computer = computerName?.trim()?.takeIf { it.isNotEmpty() } ?: copy.thisComputer
    val runtime = params.runtime.takeIf { it.isNotEmpty() }?.let(runtimeDisplayName).orEmpty()
    val model = params.model.orEmpty()
    val min = params.minVersion
    val current = params.currentVersion
    val ending =
        formatEndingSentence(
            copy = copy,
            resolution = resolution,
            computer = computer,
            includeOpenComputer = behaviour == ComputerFeatureTooOldBehaviour.Advisory && !omitOpenComputerEnding,
        )
    if (behaviour == ComputerFeatureTooOldBehaviour.Blocked) {
        val lead =
            if (min != null) {
                if (current != null) {
                    copy.blockedLeadWithMinAndCurrent(model, min, computer, current)
                } else {
                    copy.blockedLeadWithMin(model, min)
                }
            } else {
                if (current != null) {
                    copy.blockedLeadNewerWithCurrent(model, computer, current)
                } else {
                    copy.blockedLeadNewer(model)
                }
            }
        val kept = copy.messagesKept
        if (resolution is ComputerFeatureUpgradeResolution.TargetBelowMin && ending != null) {
            return joinLocalizedSentences(
                joinLocalizedSentences(joinLocalizedSentences(lead, ending), copy.blockedActionPickAnother),
                kept,
            )
        }
        if (ending != null) {
            return joinLocalizedSentences(joinLocalizedSentences(lead, ending), kept)
        }
        return joinLocalizedSentences(joinLocalizedSentences(lead, copy.blockedActionDefault(computer)), kept)
    }

    val lead =
        if (params.featureKind == ComputerFeatureTooOldKind.AntigravityModelSelection && min != null) {
            if (current != null) {
                copy.advisoryAntigravityWithCurrent(runtime, computer, min, current)
            } else {
                copy.advisoryAntigravity(runtime, computer, min)
            }
        } else {
            val baseLead =
                if (min != null) {
                    if (current != null) {
                        copy.blockedLeadWithMinAndCurrent(model, min, computer, current)
                    } else {
                        copy.blockedLeadWithMin(model, min)
                    }
                } else {
                    if (current != null) {
                        copy.blockedLeadNewerWithCurrent(model, computer, current)
                    } else {
                        copy.blockedLeadNewer(model)
                    }
                }
            joinLocalizedSentences(baseLead, copy.advisorySessionKeepsGoing(computer))
        }
    return if (ending != null) joinLocalizedSentences(lead, ending) else lead
}

internal fun formatComputerFeaturePickerSentence(
    copy: ComputerFeatureTooOldCopy,
    behaviour: ComputerFeatureTooOldBehaviour,
    runtime: String,
    model: String,
    minVersion: String?,
    currentVersion: String?,
    computerName: String?,
    resolution: ComputerFeatureUpgradeResolution,
    runtimeDisplayName: (String) -> String = ::raftAgentRuntimeDisplayName,
): String {
    val computer = computerName?.trim()?.takeIf { it.isNotEmpty() } ?: copy.thisComputer
    val runtimeName = runtime.takeIf { it.isNotEmpty() }?.let(runtimeDisplayName).orEmpty()
    val lead =
        if (behaviour == ComputerFeatureTooOldBehaviour.Advisory && minVersion != null) {
            if (currentVersion != null) {
                copy.pickerAdvisoryWithCurrent(minVersion, computer, currentVersion, runtimeName)
            } else {
                copy.pickerAdvisory(minVersion, runtimeName)
            }
        } else if (minVersion != null) {
            if (currentVersion != null) {
                copy.pickerBlockedWithMinAndCurrent(model, minVersion, computer, currentVersion)
            } else {
                copy.pickerBlockedWithMin(model, minVersion)
            }
        } else if (currentVersion != null) {
            copy.pickerBlockedNewerWithCurrent(model, computer, currentVersion)
        } else {
            copy.pickerBlockedNewer(model)
        }
    val ending = formatEndingSentence(copy = copy, resolution = resolution, computer = computer)
    return if (ending != null) joinLocalizedSentences(lead, ending) else lead
}

@Composable
internal fun localizedComputerFeatureTooOldDetail(
    behaviour: ComputerFeatureTooOldBehaviour,
    params: ComputerFeatureTooOldParams,
    computerName: String?,
    resolution: ComputerFeatureUpgradeResolution,
    omitOpenComputerEnding: Boolean = false,
): String {
    build.raft.app.data.RaftRuntimeCatalogNames.observeCatalogs()
    val copy = rememberLocalizedComputerFeatureTooOldCopy()
    return formatComputerFeatureTooOldDetail(
        copy = copy,
        behaviour = behaviour,
        params = params,
        computerName = computerName,
        resolution = resolution,
        omitOpenComputerEnding = omitOpenComputerEnding,
    )
}

@Composable
internal fun localizedComputerFeaturePickerSentence(
    behaviour: ComputerFeatureTooOldBehaviour,
    runtime: String,
    model: String,
    minVersion: String?,
    currentVersion: String?,
    computerName: String?,
    resolution: ComputerFeatureUpgradeResolution,
): String {
    build.raft.app.data.RaftRuntimeCatalogNames.observeCatalogs()
    val copy = rememberLocalizedComputerFeatureTooOldCopy()
    return formatComputerFeaturePickerSentence(
        copy = copy,
        behaviour = behaviour,
        runtime = runtime,
        model = model,
        minVersion = minVersion,
        currentVersion = currentVersion,
        computerName = computerName,
        resolution = resolution,
    )
}

@Composable
internal fun rememberLocalizedComputerFeatureTooOldCopy(): ComputerFeatureTooOldCopy {
    val thisComputer = stringResource(Res.string.settings_computers_runtime_auth_this_computer)
    val blockedLeadMinCur = stringResource(Res.string.agent_readiness_computer_feature_too_old_blocked_lead_min_current, "\uE001", "\uE002", "\uE003", "\uE004")
    val blockedLeadMin = stringResource(Res.string.agent_readiness_computer_feature_too_old_blocked_lead_min, "\uE001", "\uE002")
    val blockedLeadNewerCur = stringResource(Res.string.agent_readiness_computer_feature_too_old_blocked_lead_newer_current, "\uE001", "\uE002", "\uE003")
    val blockedLeadNewer = stringResource(Res.string.agent_readiness_computer_feature_too_old_blocked_lead_newer, "\uE001")
    val blockedActionDefault = stringResource(Res.string.agent_readiness_computer_feature_too_old_blocked_action_default, "\uE001")
    val blockedActionPickAnother = stringResource(Res.string.agent_readiness_computer_feature_too_old_blocked_action_pick_another)
    val messagesKept = stringResource(Res.string.agent_readiness_computer_feature_too_old_messages_kept)
    val advisoryAgCur = stringResource(Res.string.agent_readiness_computer_feature_too_old_advisory_antigravity_current, "\uE001", "\uE002", "\uE003", "\uE004")
    val advisoryAg = stringResource(Res.string.agent_readiness_computer_feature_too_old_advisory_antigravity, "\uE001", "\uE002", "\uE003")
    val advisorySession = stringResource(Res.string.agent_readiness_computer_feature_too_old_advisory_session_keeps_going, "\uE001")
    val endingDesktop = stringResource(Res.string.agent_readiness_computer_feature_too_old_ending_desktop, "\uE001")
    val endingNoControl = stringResource(Res.string.agent_readiness_computer_feature_too_old_ending_no_control, "\uE001", "\uE002")
    val endingNoControlUnknown = stringResource(Res.string.agent_readiness_computer_feature_too_old_ending_no_control_unknown_owner, "\uE001")
    val endingTargetBelowMin = stringResource(Res.string.agent_readiness_computer_feature_too_old_ending_target_below_min)
    val endingOpenComputer = stringResource(Res.string.agent_readiness_computer_feature_too_old_ending_open_computer, "\uE001")
    val computerPageLink = stringResource(Res.string.agent_readiness_computer_feature_too_old_computer_page_link, "\uE001")
    val pickerAdvCur = stringResource(Res.string.agent_readiness_computer_feature_too_old_picker_advisory_current, "\uE001", "\uE002", "\uE003", "\uE004")
    val pickerAdv = stringResource(Res.string.agent_readiness_computer_feature_too_old_picker_advisory, "\uE001", "\uE002")
    val pickerBlkMinCur = stringResource(Res.string.agent_readiness_computer_feature_too_old_picker_blocked_min_current, "\uE001", "\uE002", "\uE003", "\uE004")
    val pickerBlkMin = stringResource(Res.string.agent_readiness_computer_feature_too_old_picker_blocked_min, "\uE001", "\uE002")
    val pickerBlkNewerCur = stringResource(Res.string.agent_readiness_computer_feature_too_old_picker_blocked_newer_current, "\uE001", "\uE002", "\uE003")
    val pickerBlkNewer = stringResource(Res.string.agent_readiness_computer_feature_too_old_picker_blocked_newer, "\uE001")
    return remember(
        thisComputer,
        blockedLeadMinCur,
        blockedLeadMin,
        blockedLeadNewerCur,
        blockedLeadNewer,
        blockedActionDefault,
        blockedActionPickAnother,
        messagesKept,
        advisoryAgCur,
        advisoryAg,
        advisorySession,
        endingDesktop,
        endingNoControl,
        endingNoControlUnknown,
        endingTargetBelowMin,
        endingOpenComputer,
        computerPageLink,
        pickerAdvCur,
        pickerAdv,
        pickerBlkMinCur,
        pickerBlkMin,
        pickerBlkNewerCur,
        pickerBlkNewer,
    ) {
        object : ComputerFeatureTooOldCopy {
            override val thisComputer: String = thisComputer
            override fun blockedLeadWithMinAndCurrent(model: String, min: String, computer: String, current: String): String =
                blockedLeadMinCur.replace("\uE001", model).replace("\uE002", min).replace("\uE003", computer).replace("\uE004", current)
            override fun blockedLeadWithMin(model: String, min: String): String =
                blockedLeadMin.replace("\uE001", model).replace("\uE002", min)
            override fun blockedLeadNewerWithCurrent(model: String, computer: String, current: String): String =
                blockedLeadNewerCur.replace("\uE001", model).replace("\uE002", computer).replace("\uE003", current)
            override fun blockedLeadNewer(model: String): String =
                blockedLeadNewer.replace("\uE001", model)
            override fun blockedActionDefault(computer: String): String =
                blockedActionDefault.replace("\uE001", computer)
            override val blockedActionPickAnother: String = blockedActionPickAnother
            override val messagesKept: String = messagesKept
            override fun advisoryAntigravityWithCurrent(runtime: String, computer: String, min: String, current: String): String =
                advisoryAgCur.replace("\uE001", runtime).replace("\uE002", computer).replace("\uE003", min).replace("\uE004", current)
            override fun advisoryAntigravity(runtime: String, computer: String, min: String): String =
                advisoryAg.replace("\uE001", runtime).replace("\uE002", computer).replace("\uE003", min)
            override fun advisorySessionKeepsGoing(computer: String): String =
                advisorySession.replace("\uE001", computer)
            override fun endingDesktop(computer: String): String =
                endingDesktop.replace("\uE001", computer)
            override fun endingNoControl(owner: String, computer: String): String =
                endingNoControl.replace("\uE001", owner).replace("\uE002", computer)
            override fun endingNoControlUnknownOwner(computer: String): String =
                endingNoControlUnknown.replace("\uE001", computer)
            override val endingTargetBelowMin: String = endingTargetBelowMin
            override fun endingOpenComputer(link: String): String =
                endingOpenComputer.replace("\uE001", link)
            override fun computerPageLink(computer: String): String =
                computerPageLink.replace("\uE001", computer)
            override fun pickerAdvisoryWithCurrent(min: String, computer: String, current: String, runtime: String): String =
                pickerAdvCur.replace("\uE001", min).replace("\uE002", computer).replace("\uE003", current).replace("\uE004", runtime)
            override fun pickerAdvisory(min: String, runtime: String): String =
                pickerAdv.replace("\uE001", min).replace("\uE002", runtime)
            override fun pickerBlockedWithMinAndCurrent(model: String, min: String, computer: String, current: String): String =
                pickerBlkMinCur.replace("\uE001", model).replace("\uE002", min).replace("\uE003", computer).replace("\uE004", current)
            override fun pickerBlockedWithMin(model: String, min: String): String =
                pickerBlkMin.replace("\uE001", model).replace("\uE002", min)
            override fun pickerBlockedNewerWithCurrent(model: String, computer: String, current: String): String =
                pickerBlkNewerCur.replace("\uE001", model).replace("\uE002", computer).replace("\uE003", current)
            override fun pickerBlockedNewer(model: String): String =
                pickerBlkNewer.replace("\uE001", model)
        }
    }
}

/**
 * Host actions for inline Computer upgrades triggered from an agent status badge or model picker
 * (`slock#18264`). Provided via [MembersRuntimeAccountUsageAccess.computerUpgrade].
 */
internal interface ComputerFeatureUpgradeHost {
    fun ensureMachinesLoaded(serverId: String)

    suspend fun upgradeComputer(
        serverId: String,
        machineId: String,
        targetVersion: String,
    ): DataResult<SettingsComputerUpgradeRequestSnapshot>
}

internal class StoreComputerFeatureUpgradeHost(
    private val computersStore: SharedComputersStore,
    private val computersApiClient: RaftComputersApiClient,
) : ComputerFeatureUpgradeHost {
    override fun ensureMachinesLoaded(serverId: String) {
        val clean = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        computersStore.dispatch(SharedComputersIntent.EnsureComputerPicker(clean))
    }

    override suspend fun upgradeComputer(
        serverId: String,
        machineId: String,
        targetVersion: String,
    ): DataResult<SettingsComputerUpgradeRequestSnapshot> {
        val result = computersApiClient.upgradeComputer(ServerId(serverId), machineId, targetVersion)
        computersStore.dispatch(SharedComputersIntent.RefreshComputerPicker(serverId))
        return result
    }
}

internal data class ComputerFeatureUpgradeUiState(
    val computerName: String?,
    val resolution: ComputerFeatureUpgradeResolution,
    val pendingConfirmTargetVersion: String?,
    val agentCount: Int,
    val onStartUpgrade: (() -> Unit)?,
    val onDismissConfirm: () -> Unit,
    val onConfirmUpgrade: () -> Unit,
    /** The Computer row's `isComputer` (false for a raw daemon or no row yet). */
    val isComputer: Boolean = false,
    /** The Computer row's reported Raft Computer version; null when unknown. */
    val computerVersion: String? = null,
)

@Composable
internal fun rememberComputerFeatureUpgradeUiState(
    access: MembersRuntimeAccountUsageAccess?,
    serverId: String?,
    machineId: String?,
    minVersion: String?,
    currentVersionHint: String?,
    managedByDesktopHint: Boolean = false,
    fallbackOwnerName: String? = null,
    timeContext: RaftTimeContext? = null,
): ComputerFeatureUpgradeUiState {
    val nowMillis =
        currentRaftTimeContextProvider?.current?.nowEpochMillis
            ?: timeContext?.nowEpochMillis
            ?: defaultNowMillis()
    val cleanServerId = (serverId ?: access?.serverId)?.trim()?.takeIf { it.isNotEmpty() }
    val cleanMachineId = machineId?.trim()?.takeIf { it.isNotEmpty() }
    val computersState = access?.computersStateFlow?.collectAsState()?.value
    val serverSlice = cleanServerId?.let { computersState?.selectComputerServerSlice(it) }
    val summary = cleanMachineId?.let { id -> serverSlice?.machines?.firstOrNull { it.id == id } }
    val computer = remember(summary) { summary?.toSettingsComputerSnapshot() }
    val machineRowLoaded =
        when {
            computer != null -> true
            serverSlice == null -> false
            serverSlice.hasSnapshot -> true
            serverSlice.status == SharedComputersLoadStatus.Loaded || serverSlice.status == SharedComputersLoadStatus.Error -> true
            else -> false
        }

    LaunchedEffect(access?.computerUpgrade, cleanServerId, cleanMachineId, summary) {
        if (cleanServerId != null && cleanMachineId != null && summary == null) {
            access?.computerUpgrade?.ensureMachinesLoaded(cleanServerId)
        }
    }

    var control by remember(cleanServerId, cleanMachineId) { mutableStateOf(SettingsComputerControlState()) }
    var pendingConfirmVersion by remember(cleanServerId, cleanMachineId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val upgradeModel =
        remember(computer, control, nowMillis) {
            computer?.let { raftComputerUpgradeModel(it, control, nowMillis) }
        }
    val viewer = access?.viewer
    val canControl =
        when {
            computer != null ->
                settingsComputerCanControl(
                    serverRole = if (viewer?.canEditMachines == true) "admin" else null,
                    currentUserId = viewer?.currentUserId,
                    computer = computer,
                )
            else -> viewer?.canEditMachines == true
        }
    val ownerName =
        computer?.owner?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: computer?.owner?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: computer?.creator?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: computer?.creator?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackOwnerName?.trim()?.takeIf { it.isNotEmpty() }
    val resolvedCurrentVersion =
        computer?.computerVersion?.trim()?.takeIf { it.isNotEmpty() }
            ?: currentVersionHint?.trim()?.takeIf { it.isNotEmpty() }
            ?: computer?.daemonVersion?.trim()?.takeIf { it.isNotEmpty() }
    val resolution =
        resolveComputerFeatureUpgradeAction(
            cardState = upgradeModel?.card,
            machineRowLoaded = machineRowLoaded,
            machineOnline = computer?.online == true,
            canControl = canControl,
            minVersion = minVersion,
            currentVersion = resolvedCurrentVersion,
            managedByDesktopHint = managedByDesktopHint,
            ownerName = ownerName,
        )
    val host = access?.computerUpgrade
    val canTriggerUpgrade =
        host != null &&
            cleanServerId != null &&
            cleanMachineId != null &&
            resolution is ComputerFeatureUpgradeResolution.OneClick
    val onStartUpgrade: (() -> Unit)? =
        if (canTriggerUpgrade && resolution is ComputerFeatureUpgradeResolution.OneClick) {
            { pendingConfirmVersion = resolution.targetVersion }
        } else {
            null
        }
    val onConfirmUpgrade: () -> Unit = {
        val target = pendingConfirmVersion
        val snap = computer
        pendingConfirmVersion = null
        if (target != null && host != null && cleanServerId != null && cleanMachineId != null && snap != null) {
            if (control.upgradeSubmitting?.machineId != cleanMachineId) {
                val availabilityKey = settingsComputerUpgradeAvailabilityKey(snap)
                val request = SettingsComputerUpgradeRequest(machineId = cleanMachineId, targetVersion = target)
                control = control.copy(upgradeSubmitting = request, upgradeRefusal = null)
                scope.launch {
                    val result = host.upgradeComputer(cleanServerId, cleanMachineId, target)
                    control =
                        when (result) {
                            is DataResult.Content ->
                                control.copy(
                                    upgradeSubmitting = null,
                                    upgradeAccepted = SettingsComputerAcceptedUpgrade(cleanMachineId, result.data, defaultNowMillis()),
                                )
                            is DataResult.Error ->
                                control.copy(
                                    upgradeSubmitting = null,
                                    upgradeRefusal =
                                        SettingsComputerUpgradeRefusal(
                                            machineId = cleanMachineId,
                                            availabilityKey = availabilityKey,
                                            code = result.error.code,
                                            serverMessage = result.error.serverMessage,
                                            traceId = result.error.traceId,
                                        ),
                                )
                            is DataResult.NoPermission ->
                                control.copy(
                                    upgradeSubmitting = null,
                                    upgradeRefusal =
                                        SettingsComputerUpgradeRefusal(
                                            machineId = cleanMachineId,
                                            availabilityKey = availabilityKey,
                                            code = result.blocker.code,
                                            serverMessage = result.blocker.serverMessage,
                                            traceId = result.blocker.traceId,
                                        ),
                                )
                            is DataResult.Empty ->
                                control.copy(upgradeSubmitting = null)
                        }
                }
            }
        }
    }
    return ComputerFeatureUpgradeUiState(
        computerName = computer?.name?.trim()?.takeIf { it.isNotEmpty() },
        resolution = resolution,
        pendingConfirmTargetVersion = pendingConfirmVersion,
        agentCount = computer?.agentCount ?: 0,
        onStartUpgrade = onStartUpgrade,
        onDismissConfirm = { pendingConfirmVersion = null },
        onConfirmUpgrade = onConfirmUpgrade,
        isComputer = computer?.isComputer == true,
        computerVersion = computer?.computerVersion,
    )
}

@Composable
internal fun ComputerFeatureUpgradeConfirmDialog(
    computerName: String,
    targetVersion: String,
    agentCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val title = stringResource(Res.string.settings_computers_upgrade_computer_to_version_title, computerName, targetVersion)
    val message =
        when (agentCount) {
            0 -> stringResource(Res.string.settings_computers_upgrade_confirm_message_none, computerName, targetVersion)
            1 -> stringResource(Res.string.settings_computers_upgrade_confirm_message_one, computerName, targetVersion, agentCount)
            else -> stringResource(Res.string.settings_computers_upgrade_confirm_message_many, computerName, targetVersion, agentCount)
        }
    RaftDialog(
        onDismissRequest = onDismiss,
        title = title,
        description = message,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
            )
            RaftButton(
                text = stringResource(Res.string.settings_computers_upgrade_confirm),
                onClick = onConfirm,
                variant = RaftButtonVariant.Warning,
                size = RaftButtonSize.Lg,
                leadingIcon = { RaftComputersIcon(RaftLucideIconName.TriangleAlert, size = 14.dp) },
            )
        },
    )
}
