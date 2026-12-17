package build.raft.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.ChannelSlackBridgePicker
import build.raft.app.ChannelSlackBridgeReadOutcome
import build.raft.app.data.ChannelSlackBridgeState
import build.raft.app.data.DataResult
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.SlackBridgeChannelPairingRepository
import build.raft.app.data.isSlackBridgeManageRole
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException

internal const val CREATE_CHANNEL_SLACK_BRIDGE_SECTION_TAG = "create-channel-slack-bridge-section"

/**
 * Outcome of applying the optional Slack Bridge selection during Create Channel (`#proj-mobile:#82`,
 * web `CreateChannelDialog.tsx` + `ChannelSlackBridgeField.tsx`).
 */
internal sealed interface CreateChannelSlackBridgeApplyResult {
    /** Either no Slack channel was chosen, or `PUT channel-pairs -> POST preflight -> POST enable` passed. */
    data object AppliedOrSkipped : CreateChannelSlackBridgeApplyResult

    /** The Raft channel already exists, but Slack pairing/preflight/enable failed; dialog stays open to retry. */
    data class PartialFailure(val traceId: String? = null) : CreateChannelSlackBridgeApplyResult
}

/**
 * Holds the per-opening Slack Bridge pairing state for Create Channel dialogs (normal Home create
 * and Action Card `channel:create`), keeping `SettingsHomePageKt.RaftAppShellReadyContent` lean
 * and isolating two-step partial-failure retry logic for direct unit testing.
 *
 * Mirrors web `CreateChannelDialog.tsx` (`useChannelSlackBridgeEditor` + `createdChannelForBridge`):
 * - Only loads when the viewer is a server owner/admin (`requireManager` on control plane) and
 *   `slack_bridge_v0` is enabled with `stage == "health"`.
 * - Hidden and cleared when visibility is External.
 * - On partial failure after step 1 (`createChannel`), retains [createdChannelForBridge] so
 *   retrying step 2 never creates a duplicate Raft channel.
 */
internal class CreateChannelSlackBridgeController {
    var bridgeState by mutableStateOf<ChannelSlackBridgeState?>(null)
        private set
    var selectedSlackChannelId by mutableStateOf<String?>(null)
        private set
    var createdChannelForBridge by mutableStateOf<HomeChannelRow?>(null)
        private set
    var createdChannelServerId by mutableStateOf<ServerId?>(null)
        private set
    var partialFailure by mutableStateOf(false)
        private set

    private var loadGeneration: Long = 0L

    fun reset() {
        loadGeneration += 1L
        bridgeState = null
        selectedSlackChannelId = null
        createdChannelForBridge = null
        createdChannelServerId = null
        partialFailure = false
    }

    fun selectSlackChannel(slackChannelId: String?) {
        if (createdChannelForBridge != null) return
        selectedSlackChannelId = slackChannelId?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun effectiveSlackChannelId(visibility: String): String? {
        if (visibility.trim().equals("external", ignoreCase = true)) return null
        if (bridgeState == null && createdChannelForBridge == null) return null
        return selectedSlackChannelId?.trim()?.takeIf { it.isNotEmpty() }
    }

    suspend fun loadIfEligible(
        serverId: ServerId?,
        role: String?,
        loadState: suspend (ServerId) -> ChannelSlackBridgeState?,
    ) {
        val generation = ++loadGeneration
        bridgeState = null
        selectedSlackChannelId = null
        if (serverId == null || !isSlackBridgeManageRole(role)) return
        val loaded =
            try {
                loadState(serverId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        if (generation != loadGeneration) return
        bridgeState = loaded
    }

    suspend fun loadIfEligible(
        networkClient: RaftNetworkClient,
        serverId: ServerId?,
        role: String?,
    ) {
        loadIfEligible(serverId = serverId, role = role) { targetServerId ->
            SlackBridgeChannelPairingRepository(networkClient, targetServerId)
                .loadState(ChannelId(""), visibility = "public")
        }
    }

    suspend fun refresh(
        submitting: Boolean,
        refreshState: suspend () -> DataResult<ChannelSlackBridgeState?>,
    ): ChannelSlackBridgeReadOutcome {
        if (submitting || createdChannelForBridge != null) return ChannelSlackBridgeReadOutcome.Skipped
        val generation = loadGeneration
        val result =
            try {
                refreshState()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return ChannelSlackBridgeReadOutcome.Failed
            }
        if (generation != loadGeneration || createdChannelForBridge != null) return ChannelSlackBridgeReadOutcome.Skipped
        return when (result) {
            is DataResult.Content -> {
                val updated = result.data
                bridgeState = updated
                val currentPick = selectedSlackChannelId
                if (currentPick != null) {
                    val stillSelectable =
                        updated?.options?.any { option ->
                            option.slackChannelId == currentPick && !option.membershipRequired && !option.pairedElsewhere
                        } == true
                    if (!stillSelectable) {
                        selectedSlackChannelId = null
                    }
                }
                ChannelSlackBridgeReadOutcome.Success
            }
            is DataResult.Error,
            is DataResult.NoPermission,
            is DataResult.Empty -> ChannelSlackBridgeReadOutcome.Failed
        }
    }

    suspend fun refresh(
        networkClient: RaftNetworkClient,
        serverId: ServerId?,
        submitting: Boolean,
        visibility: String = "public",
    ): ChannelSlackBridgeReadOutcome {
        val targetServerId = serverId ?: return ChannelSlackBridgeReadOutcome.Skipped
        return refresh(submitting = submitting) {
            SlackBridgeChannelPairingRepository(networkClient, targetServerId)
                .refreshState(ChannelId(""), visibility = visibility)
        }
    }

    /**
     * Runs step 2 (`apply`) for [channel] when a Slack channel is chosen. On failure, remembers
     * [channel] in [createdChannelForBridge] and sets [partialFailure] = true so the next submit
     * retries only step 2 without recreating the channel.
     */
    suspend fun applyAfterChannelCreated(
        serverId: ServerId?,
        channel: HomeChannelRow,
        visibility: String,
        applyBridge: suspend (ServerId, ChannelId, String, String) -> DataResult<ChannelSlackBridgeState?>,
    ): CreateChannelSlackBridgeApplyResult {
        val pick = effectiveSlackChannelId(visibility)
        if (pick == null) {
            createdChannelForBridge = null
            createdChannelServerId = null
            partialFailure = false
            return CreateChannelSlackBridgeApplyResult.AppliedOrSkipped
        }
        // Invalidate any in-flight load/refresh so a late response cannot overwrite bridgeState or
        // clear selectedSlackChannelId while step 2 or retry is executing.
        loadGeneration += 1L
        val targetServerId = createdChannelServerId ?: serverId
        if (targetServerId == null) {
            createdChannelForBridge = channel
            partialFailure = true
            return CreateChannelSlackBridgeApplyResult.PartialFailure()
        }
        val result =
            try {
                applyBridge(targetServerId, channel.channelId, visibility, pick)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                createdChannelForBridge = channel
                createdChannelServerId = targetServerId
                partialFailure = true
                return CreateChannelSlackBridgeApplyResult.PartialFailure()
            }
        return when (result) {
            is DataResult.Content -> {
                createdChannelForBridge = null
                createdChannelServerId = null
                partialFailure = false
                CreateChannelSlackBridgeApplyResult.AppliedOrSkipped
            }
            is DataResult.Error -> {
                createdChannelForBridge = channel
                createdChannelServerId = targetServerId
                partialFailure = true
                CreateChannelSlackBridgeApplyResult.PartialFailure(traceId = result.error.traceId)
            }
            is DataResult.NoPermission -> {
                createdChannelForBridge = channel
                createdChannelServerId = targetServerId
                partialFailure = true
                CreateChannelSlackBridgeApplyResult.PartialFailure(traceId = result.blocker.traceId)
            }
            is DataResult.Empty -> {
                createdChannelForBridge = channel
                createdChannelServerId = targetServerId
                partialFailure = true
                CreateChannelSlackBridgeApplyResult.PartialFailure()
            }
        }
    }

    suspend fun applyAfterChannelCreated(
        networkClient: RaftNetworkClient,
        serverId: ServerId?,
        channel: HomeChannelRow,
        visibility: String,
    ): CreateChannelSlackBridgeApplyResult =
        applyAfterChannelCreated(
            serverId = serverId,
            channel = channel,
            visibility = visibility,
        ) { targetServerId, channelId, vis, slackChannelId ->
            SlackBridgeChannelPairingRepository(networkClient, targetServerId)
                .apply(
                    channelId = channelId,
                    visibility = vis,
                    selectedSlackChannelId = slackChannelId,
                    ensureEnabled = true,
                )
        }
}

@Composable
internal fun rememberCreateChannelSlackBridgeController(
    sessionKey: Any?,
    open: Boolean,
    networkClient: RaftNetworkClient,
    serverId: ServerId?,
    serverRole: String?,
): CreateChannelSlackBridgeController {
    // Key on sessionKey only so a transient serverId flicker/refresh never wipes createdChannelForBridge.
    val controller = remember(sessionKey) { CreateChannelSlackBridgeController() }
    LaunchedEffect(controller, open, serverId, serverRole) {
        if (!open) {
            controller.reset()
        } else if (controller.createdChannelForBridge == null) {
            controller.loadIfEligible(
                networkClient = networkClient,
                serverId = serverId,
                role = serverRole,
            )
        }
    }
    return controller
}

/**
 * Create Channel Step 1 Slack Bridge section (web `CreateChannelDialog.tsx:691-696` +
 * `ChannelSlackBridgeField.tsx:154-278`): hairline separator, `[Slack] Connect to Slack`
 * header, and `"Slack channel"` field wrapping [ChannelSlackBridgePicker].
 */
@Composable
internal fun SharedCreateChannelSlackBridgeSection(
    state: ChannelSlackBridgeState,
    selectedSlackChannelId: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
    onRefresh: (suspend () -> ChannelSlackBridgeReadOutcome)? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag(CREATE_CHANNEL_SLACK_BRIDGE_SECTION_TAG),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(RaftTheme.colors.lineHairline))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftBadge(
                text = stringResource(Res.string.channel_bridge_provider_slack),
                appearance = RaftBadgeAppearance.Outline,
            )
            RaftText(
                text = stringResource(Res.string.channel_settings_slack_title),
                style = RaftTheme.typography.headline,
                color = RaftTheme.colors.foregroundPrimary,
            )
        }
        val fieldLabel = stringResource(Res.string.channel_settings_slack_channel_label)
        RaftField(
            label = fieldLabel,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
        ) {
            ChannelSlackBridgePicker(
                state = state,
                selected = selectedSlackChannelId,
                enabled = enabled,
                onSelect = onSelect,
                label = fieldLabel,
                onRefresh = onRefresh,
            )
        }
    }
}
