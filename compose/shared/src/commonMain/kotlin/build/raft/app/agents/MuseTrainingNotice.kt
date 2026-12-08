package build.raft.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.data.RuntimeAuthStatus
import build.raft.app.data.canViewMachineRuntimeAccountUsage
import build.raft.app.data.selectComputerServerSlice
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.resources.Res
import build.raft.app.resources.runtime_muse_training_notice
import build.raft.app.resources.runtime_muse_training_notice_local_off
import build.raft.app.resources.stringResource
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import org.jetbrains.compose.resources.StringResource

internal const val MUSE_TRAINING_NOTICE_TAG = "muse_training_notice"

/**
 * Meta Muse Code training notice copy selection (web `museTrainingNoticeMessageId`,
 * `packages/web/src/components/machine/museTrainingNoticeCopy.ts`, botiverse/slock #18622).
 *
 * Always shown whenever Muse Code is selected, configured, signed in, or inspected on a Computer
 * card. [trainingOptIn] from OAR reflects only the local machine's Contributor mode setting, never
 * Meta's cloud account setting — so it MUST NEVER hide this notice. When [trainingOptIn] is
 * explicitly `false`, append the local-off note.
 */
internal fun museTrainingNoticeResource(trainingOptIn: Boolean?): StringResource =
    if (trainingOptIn == false) {
        Res.string.runtime_muse_training_notice_local_off
    } else {
        Res.string.runtime_muse_training_notice
    }

/**
 * Reads the selected Computer's local Muse `trainingOptIn` flag when [runtimeId] is `"muse"` and
 * the viewer is permitted to inspect that Computer's runtime sign-in state (fail-closed). Returns
 * `null` otherwise; [MuseTrainingNotice] still renders its default Meta training copy.
 */
@Composable
internal fun rememberMuseTrainingOptIn(
    runtimeId: String?,
    quotaMachine: RuntimeQuotaMachine? = null,
): Boolean? {
    if (runtimeId?.trim() != "muse") return null
    val machineId = quotaMachine?.machineId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val access = quotaMachine.access ?: LocalMembersRuntimeAccountUsageAccess.current ?: return null
    val serverId = access.serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val computersState =
        if (!quotaMachine.factsKnown && access.canViewMachine == null && access.viewer?.canEditMachines != true) {
            access.computersStateFlow?.collectAsState()?.value
        } else {
            null
        }
    val matchedMachine =
        computersState?.selectComputerServerSlice(serverId)?.machines?.firstOrNull { it.id == machineId }
    val canView =
        when {
            access.canViewMachine != null -> access.canViewMachine.invoke(serverId, machineId)
            access.viewer == null -> false
            access.viewer.canEditMachines -> true
            quotaMachine.factsKnown ->
                canViewMachineRuntimeAccountUsage(
                    attachedByCurrentUser = quotaMachine.attachedByCurrentUser,
                    creatorId = quotaMachine.creatorId,
                    currentUserId = access.viewer.currentUserId,
                    canEditMachines = access.viewer.canEditMachines,
                )
            matchedMachine != null ->
                canViewMachineRuntimeAccountUsage(
                    attachedByCurrentUser = matchedMachine.attachedByCurrentUser,
                    creatorId = matchedMachine.creatorUserId ?: matchedMachine.creator?.id,
                    currentUserId = access.viewer.currentUserId,
                    canEditMachines = access.viewer.canEditMachines,
                )
            else -> false
        }
    if (!canView) return null
    val controller = rememberComputerRuntimeAuthController(access, machineId, "muse", readNow = true)
    return (controller?.status as? RuntimeAuthStatus.LoggedIn)?.account?.trainingOptIn
}

/**
 * Web `MuseTrainingNotice` (`packages/web/src/components/machine/MuseTrainingNotice.tsx`,
 * botiverse/slock #18622): informational small banner shown wherever Muse Code is picked,
 * signed into, or inspected on a Computer runtime card.
 */
@Composable
internal fun MuseTrainingNotice(
    trainingOptIn: Boolean? = null,
    modifier: Modifier = Modifier,
) {
    RaftBanner(
        description = stringResource(museTrainingNoticeResource(trainingOptIn)),
        status = RaftBannerStatus.Info,
        size = RaftBannerSize.Sm,
        modifier = modifier.fillMaxWidth().testTag(MUSE_TRAINING_NOTICE_TAG),
    )
}
