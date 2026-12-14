package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.data.ComputerPrivateNetworkGrant
import build.raft.app.data.ComputerPrivateNetworkGrantsRepository
import build.raft.app.data.DataResult
import build.raft.app.members.membersLocalizedCreatedDateOrNull
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.designsystem.components.LocalRaftListRowInks
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftSection
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftStrings
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.theme.joinList
import kotlinx.coroutines.CancellationException

/*
 * Computer detail > Private network access (botiverse/slock #19057, `#proj-apps:#169`,
 * web `MachinePrivateNetworkSection.tsx` + `usePrivateNetworkGrants.ts`):
 * - Shown only for managed Computers (`isComputer == true`) and only when at least one grant
 *   is in force on this server; completely hidden when empty or for raw daemons.
 * - Read-only list of each App's name, allowed origin (mono), private address ranges, and who
 *   allowed it and when. Grants are added/removed in the App's settings on web.
 * - Any read failure (403 for guests, 404 on older servers, network or schema error) fails
 *   closed to an empty list so nothing renders.
 */

internal const val RAFT_COMPUTER_PRIVATE_NETWORK_TAG = "computer-private-network"

internal fun raftComputerPrivateNetworkGrantTag(appId: String): String =
    "computer-private-network-grant-$appId"

internal fun shouldShowComputerPrivateNetworkSection(
    isComputer: Boolean,
    grants: List<ComputerPrivateNetworkGrant>,
): Boolean = isComputer && grants.isNotEmpty()

/**
 * Web `usePrivateNetworkGrants`: reads `GET /api/integrations/private-network-grants` once per
 * `(serverId, machineId)` for managed Computers, clearing immediately when switching servers or
 * Computers and failing closed to `emptyList()` on any error.
 */
@Stable
internal class RaftComputerPrivateNetworkGrantsController(
    private val repository: ComputerPrivateNetworkGrantsRepository,
) {
    var grants by mutableStateOf<List<ComputerPrivateNetworkGrant>>(emptyList())
        private set

    private var loadedKey: String? = null
    private var readSeq: Long = 0L

    suspend fun refresh(serverId: ServerId?, machineId: String, enabled: Boolean) {
        val seq = ++readSeq
        val cleanServerId = serverId?.value?.trim().orEmpty()
        val cleanMachineId = machineId.trim()
        val key =
            if (enabled && cleanServerId.isNotEmpty() && cleanMachineId.isNotEmpty()) {
                "$cleanServerId:$cleanMachineId"
            } else {
                null
            }
        if (key == null) {
            loadedKey = null
            grants = emptyList()
            return
        }
        if (loadedKey != key) {
            loadedKey = key
            grants = emptyList()
        }
        val result =
            try {
                repository.listGrants(ServerId(cleanServerId))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        if (seq != readSeq) return
        grants = (result as? DataResult.Content)?.data.orEmpty()
    }
}

@Composable
internal fun rememberComputerPrivateNetworkGrantsEffect(
    controller: RaftComputerPrivateNetworkGrantsController,
    serverId: ServerId?,
    machineId: String,
    enabled: Boolean,
    refreshTick: Int,
) {
    LaunchedEffect(controller, serverId, machineId, enabled, refreshTick) {
        controller.refresh(serverId, machineId, enabled)
    }
}

@Composable
internal fun RaftComputerPrivateNetworkSection(
    grants: List<ComputerPrivateNetworkGrant>,
    modifier: Modifier = Modifier,
) {
    if (grants.isEmpty()) return
    val timeContext = currentRaftEffectiveDateTimeContext()
    val strings = LocalRaftStrings.current

    RaftSection(
        title = stringResource(Res.string.settings_computers_private_network_title),
        modifier = modifier.testTag(RAFT_COMPUTER_PRIVATE_NETWORK_TAG),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RaftText(
                text = stringResource(Res.string.settings_computers_private_network_description),
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.foregroundHint,
            )
            RaftListRowGroup(Modifier.fillMaxWidth()) {
                grants.forEachIndexed { index, grant ->
                    val rangesText = strings.joinList(grant.addressRanges)
                    val formattedDate =
                        grant.updatedAt.trim().takeIf { it.isNotEmpty() }
                            ?.membersLocalizedCreatedDateOrNull(timeContext)
                            ?: grant.updatedAt
                    val authorName = grant.updatedBy?.name?.trim()?.takeIf { it.isNotEmpty() }
                    val allowedText =
                        if (authorName != null) {
                            stringResource(Res.string.settings_computers_private_network_allowed_by, authorName, formattedDate)
                        } else {
                            stringResource(Res.string.settings_computers_private_network_allowed_on, formattedDate)
                        }
                    RaftListRow(
                        title = grant.appName,
                        modifier = Modifier.testTag(raftComputerPrivateNetworkGrantTag(grant.appId)),
                        variant = RaftListRowVariant.Plain,
                        titleMaxLines = Int.MAX_VALUE,
                        divider = index > 0,
                        subtitleContent = {
                            val ink2 = LocalRaftListRowInks.current?.ink2 ?: RaftTheme.colors.foregroundMuted
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                RaftText(
                                    text = grant.origin,
                                    style = RaftTheme.typography.monoMeta,
                                    color = ink2,
                                )
                                RaftText(
                                    text = stringResource(Res.string.settings_computers_private_network_ranges, rangesText),
                                    style = RaftTheme.typography.callout,
                                    color = ink2,
                                )
                                RaftText(
                                    text = allowedText,
                                    style = RaftTheme.typography.callout,
                                    color = ink2,
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}
