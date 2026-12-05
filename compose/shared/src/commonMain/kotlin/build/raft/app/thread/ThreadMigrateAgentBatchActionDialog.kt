package build.raft.app.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.RaftTraceIdNote
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.currentRaftDateTimeContext
import build.raft.app.currentRaftTimeContextProvider
import build.raft.app.rememberRaftMessageTimeFormat
import build.raft.app.data.AgentMigrationBatchApi
import build.raft.app.data.AgentMigrationBatchCheck
import build.raft.app.data.AgentMigrationBatchItemPrecheck
import build.raft.app.data.AgentMigrationBatchRefusal
import build.raft.app.data.AgentMigrationBatchResult
import build.raft.app.data.AgentMigrationBatchView
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.NetworkAgentMigrationBatchApi
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedComputersIntent
import build.raft.app.data.SharedComputersStore
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.serverRoleCanMigrateAgents
import build.raft.app.get
import build.raft.app.model.MemberKind
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.*
import org.jetbrains.compose.resources.StringResource
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.app.RaftLucideIconName
import build.raft.app.components.RaftSlotIcon
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.RaftDialogSheetBodyLink
import build.raft.designsystem.components.RaftDialogSheetLink
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** Open state of the native confirm / live-progress dialog launched from an `agent:migrate_batch` card (`#wg-mobile-sync:#398`). */
internal data class ThreadMigrateAgentBatchActionDialogState(
    val messageId: String,
    val card: ThreadActionCard,
)

private enum class AgentMigrationBatchBusy {
    Confirm,
    Stop,
    Withdraw,
}

private const val GENERIC_BATCH_FAILURE_CODE = "MIGRATION_FAILED"

private data class BatchMarkSpec(
    val labelRes: StringResource,
    val variant: RaftBadgeVariant,
)

private fun batchPendingMoveMark(
    checked: AgentMigrationBatchItemPrecheck?,
    denied: Boolean,
): BatchMarkSpec =
    when {
        denied -> BatchMarkSpec(Res.string.agent_migration_batch_mark_not_allowed, RaftBadgeVariant.Danger)
        checked == null -> BatchMarkSpec(Res.string.agent_migration_batch_mark_unchecked, RaftBadgeVariant.Muted)
        checked.ok -> BatchMarkSpec(Res.string.agent_migration_batch_mark_ready, RaftBadgeVariant.Success)
        else -> BatchMarkSpec(Res.string.agent_migration_batch_mark_blocked, RaftBadgeVariant.Danger)
    }

private fun batchItemStateMark(state: String): BatchMarkSpec? =
    when (state) {
        "pending" -> BatchMarkSpec(Res.string.agent_migration_batch_item_pending, RaftBadgeVariant.Muted)
        "running" -> BatchMarkSpec(Res.string.agent_migration_batch_item_running, RaftBadgeVariant.Information)
        "succeeded" -> BatchMarkSpec(Res.string.agent_migration_batch_item_succeeded, RaftBadgeVariant.Success)
        "failed" -> BatchMarkSpec(Res.string.agent_migration_batch_item_failed, RaftBadgeVariant.Danger)
        "skipped" -> BatchMarkSpec(Res.string.agent_migration_batch_item_skipped, RaftBadgeVariant.Muted)
        else -> null
    }

@Composable
private fun batchStateLabel(
    state: String,
    shownExpired: Boolean,
    confirmedAt: String?,
): String =
    when {
        shownExpired -> stringResource(Res.string.agent_migration_batch_state_expired)
        state == "cancelled" && confirmedAt.isNullOrBlank() ->
            stringResource(Res.string.agent_migration_batch_state_withdrawn)
        state == "pending" -> stringResource(Res.string.agent_migration_batch_state_pending)
        state == "running" -> stringResource(Res.string.agent_migration_batch_state_running)
        state == "completed" -> stringResource(Res.string.agent_migration_batch_state_completed)
        state == "stopped_on_failure" -> stringResource(Res.string.agent_migration_batch_state_stopped_on_failure)
        state == "expired" -> stringResource(Res.string.agent_migration_batch_state_expired)
        state == "cancelled" -> stringResource(Res.string.agent_migration_batch_state_cancelled)
        else -> state
    }

@Composable
private fun batchCheckLabel(name: String): String =
    when (name) {
        "permission" -> stringResource(Res.string.agent_migration_batch_check_permission)
        "source_matches" -> stringResource(Res.string.agent_migration_batch_check_source_matches)
        "no_active_migration" -> stringResource(Res.string.agent_migration_batch_check_no_active_migration)
        "target_online" -> stringResource(Res.string.agent_migration_batch_check_target_online)
        "source_online" -> stringResource(Res.string.agent_migration_batch_check_source_online)
        "runtime" -> stringResource(Res.string.agent_migration_batch_check_runtime)
        "workspace_size" -> stringResource(Res.string.agent_migration_batch_check_workspace_size)
        "target_disk" -> stringResource(Res.string.agent_migration_batch_check_target_disk)
        "workers_running" -> stringResource(Res.string.agent_migration_batch_check_workers_running)
        else -> name
    }

@Composable
private fun batchCheckStatusLabel(status: String): String =
    when (status) {
        "pass" -> stringResource(Res.string.agent_migration_batch_check_status_pass)
        "fail" -> stringResource(Res.string.agent_migration_batch_check_status_fail)
        "warn" -> stringResource(Res.string.agent_migration_batch_check_status_warn)
        "unknown" -> stringResource(Res.string.agent_migration_batch_check_status_unknown)
        else -> status
    }

private fun batchCheckStatusTone(status: String): RaftStatusVariant =
    when (status) {
        "pass" -> RaftStatusVariant.Success
        "fail" -> RaftStatusVariant.Danger
        "warn" -> RaftStatusVariant.Warning
        else -> RaftStatusVariant.Muted
    }

/**
 * Pure presentation sheet/dialog for an `agent:migrate_batch` action card (web
 * `AgentMigrationBatchDialog`, `slock #17520`/`#17521`, `#wg-mobile-sync:#398`).
 *
 * Reads the batch on open, on Refresh, whenever [revision] changes, and when `expiresAt` passes.
 * Confirms via `POST /agent-migration-batches/:id/confirm` with `manifestSha256` (never calls
 * `mark-executed`), stops a running batch via `POST .../stop`, and lets server owners/admins
 * withdraw an unconfirmed card via `POST .../withdraw`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThreadMigrateAgentBatchActionDialogContent(
    batchId: String,
    revision: Any?,
    api: AgentMigrationBatchApi,
    isAdminOrOwner: Boolean,
    resolveAgentName: (agentId: String) -> String,
    resolveComputerName: (machineId: String) -> String,
    onDismiss: () -> Unit,
    formatTimestamp: ((String) -> String?)? = null,
    nowMillis: (() -> Long)? = null,
) {
    val dateTimeContext = currentRaftDateTimeContext(null)
    val timeContextProvider = currentRaftTimeContextProvider
    // Web `formatMessageTime`: the expiry and the checks' time as a message row writes its time.
    val messageTime = rememberRaftMessageTimeFormat()
    val resolveTimestamp: (String) -> String? =
        formatTimestamp ?: { raw -> messageTime.format(raw, dateTimeContext) ?: dateTimeContext?.formatTimestampLabel(raw)?.takeIf { it != raw } }
    val resolveNowMillis: () -> Long =
        nowMillis ?: { timeContextProvider?.current?.nowEpochMillis ?: defaultNowMillis() }
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val loadFailedFallback = stringResource(Res.string.agent_migration_batch_load_failed)
    val requestFailedFallback = stringResource(Res.string.agent_migration_batch_request_failed)
    val latestLoadFailedFallback by rememberUpdatedState(loadFailedFallback)
    val latestRequestFailedFallback by rememberUpdatedState(requestFailedFallback)

    var view by remember(batchId) { mutableStateOf<AgentMigrationBatchView?>(null) }
    var busy by remember(batchId) { mutableStateOf<AgentMigrationBatchBusy?>(null) }
    var loading by remember(batchId) { mutableStateOf(true) }
    var readSeq by remember(batchId) { mutableIntStateOf(0) }
    var loadError by remember(batchId) { mutableStateOf<String?>(null) }
    var loadErrorTraceId by remember(batchId) { mutableStateOf<String?>(null) }
    var notice by remember(batchId) { mutableStateOf<String?>(null) }
    var noticeTraceId by remember(batchId) { mutableStateOf<String?>(null) }
    var denied by remember(batchId) { mutableStateOf<Set<Int>>(emptySet()) }
    var expired by remember(batchId) { mutableStateOf(false) }

    suspend fun loadBatch() {
        val seq = ++readSeq
        loading = true
        when (val result = api.readBatch(batchId)) {
            is AgentMigrationBatchResult.Ok -> {
                if (seq != readSeq) return
                view = result.data
                loadError = null
                loadErrorTraceId = null
                loading = false
            }
            is AgentMigrationBatchResult.Refused -> {
                if (seq != readSeq) return
                loadError = result.refusal.message ?: latestLoadFailedFallback
                loadErrorTraceId = result.refusal.traceId
                loading = false
            }
        }
    }

    LaunchedEffect(batchId, revision, api) {
        loadBatch()
    }

    val batch = view?.batch
    val state = batch?.state?.takeIf { it.isNotBlank() }
    val pending = state == "pending"
    // The server sends no live checks for a pending card past its expiry (server clock, not client clock).
    val shownExpired = expired || state == "expired" || (pending && view != null && view?.precheck == null)
    val precheck = if (pending) view?.precheck else null
    val canConfirm = pending && !shownExpired && precheck?.ok == true && denied.isEmpty() && busy == null && !loading
    val expiresAtRaw = if (pending && !shownExpired) batch?.expiresAt?.takeIf { it.isNotBlank() } else null

    // Left open past its expiry: read the batch again then so the server reports it expired.
    LaunchedEffect(batchId, expiresAtRaw) {
        val raw = expiresAtRaw ?: return@LaunchedEffect
        val targetMillis = parseRaftTimestampEpochMillisOrNull(raw) ?: return@LaunchedEffect
        val waitMillis = (targetMillis - resolveNowMillis()).coerceAtLeast(0L) + 1_000L
        delay(waitMillis)
        loadBatch()
    }

    fun onRefresh() {
        notice = null
        noticeTraceId = null
        denied = emptySet()
        scope.launch { loadBatch() }
    }

    fun onConfirm() {
        val current = view ?: return
        busy = AgentMigrationBatchBusy.Confirm
        notice = null
        noticeTraceId = null
        scope.launch {
            when (val result = api.confirmBatch(batchId, current.batch.manifestSha256)) {
                is AgentMigrationBatchResult.Ok -> {
                    busy = null
                    loadBatch()
                }
                is AgentMigrationBatchResult.Refused -> {
                    busy = null
                    when (val refusal = result.refusal) {
                        is AgentMigrationBatchRefusal.PrecheckFailed -> {
                            refusal.precheck?.let { replaced ->
                                view = view?.copy(precheck = replaced)
                            }
                            notice = refusal.message ?: latestRequestFailedFallback
                            noticeTraceId = refusal.traceId
                        }
                        is AgentMigrationBatchRefusal.ManifestStale -> {
                            val replaced = refusal.precheck
                            if (replaced != null) {
                                view = view?.copy(precheck = replaced)
                            } else {
                                loadBatch()
                            }
                            notice = refusal.message ?: latestRequestFailedFallback
                            noticeTraceId = refusal.traceId
                        }
                        is AgentMigrationBatchRefusal.NotPending -> {
                            loadBatch()
                            notice = refusal.message ?: latestRequestFailedFallback
                            noticeTraceId = refusal.traceId
                        }
                        is AgentMigrationBatchRefusal.Expired -> {
                            expired = true
                        }
                        is AgentMigrationBatchRefusal.PermissionDenied -> {
                            denied = refusal.items.toSet()
                            notice = refusal.message ?: latestRequestFailedFallback
                            noticeTraceId = refusal.traceId
                        }
                        is AgentMigrationBatchRefusal.Other -> {
                            notice = refusal.message ?: latestRequestFailedFallback
                            noticeTraceId = refusal.traceId
                        }
                    }
                }
            }
        }
    }

    fun onStop() {
        busy = AgentMigrationBatchBusy.Stop
        notice = null
        noticeTraceId = null
        scope.launch {
            when (val result = api.stopBatch(batchId)) {
                is AgentMigrationBatchResult.Ok -> {
                    busy = null
                    loadBatch()
                }
                is AgentMigrationBatchResult.Refused -> {
                    busy = null
                    loadBatch()
                    notice = result.refusal.message ?: latestRequestFailedFallback
                    noticeTraceId = result.refusal.traceId
                }
            }
        }
    }

    fun onWithdraw() {
        busy = AgentMigrationBatchBusy.Withdraw
        notice = null
        noticeTraceId = null
        scope.launch {
            when (val result = api.withdrawBatch(batchId)) {
                is AgentMigrationBatchResult.Ok -> {
                    busy = null
                    latestOnDismiss()
                }
                is AgentMigrationBatchResult.Refused -> {
                    busy = null
                    loadBatch()
                    notice = result.refusal.message ?: latestRequestFailedFallback
                    noticeTraceId = result.refusal.traceId
                }
            }
        }
    }

    val moves = view?.items.orEmpty()
    // Stop only keeps LATER moves from starting: with none left waiting, it would do nothing.
    val canStop = state == "running" && moves.any { it.state == "pending" }
    val title =
        stringResource(
            if (pending) Res.string.agent_migration_batch_title_confirm else Res.string.agent_migration_batch_title_progress,
        )
    val closeLabel = stringResource(Res.string.common_close)
    val commitLabel =
        when {
            pending ->
                if (busy == AgentMigrationBatchBusy.Confirm) {
                    stringResource(Res.string.agent_migration_batch_confirming)
                } else if (moves.size == 1) {
                    stringResource(Res.string.agent_migration_batch_confirm_one, moves.size)
                } else {
                    stringResource(Res.string.agent_migration_batch_confirm_other, moves.size)
                }
            canStop ->
                stringResource(
                    if (busy == AgentMigrationBatchBusy.Stop) {
                        Res.string.agent_migration_batch_stopping
                    } else {
                        Res.string.agent_migration_batch_stop
                    },
                )
            else -> null
        }
    val commitEnabled =
        when {
            pending -> canConfirm
            canStop -> busy == null
            else -> false
        }
    val commitLoading =
        (pending && busy == AgentMigrationBatchBusy.Confirm) ||
            (canStop && busy == AgentMigrationBatchBusy.Stop)
    val withdrawLink =
        if (pending && !shownExpired && isAdminOrOwner) {
            RaftDialogSheetLink(
                label =
                    stringResource(
                        if (busy == AgentMigrationBatchBusy.Withdraw) {
                            Res.string.agent_migration_batch_withdrawing
                        } else {
                            Res.string.agent_migration_batch_withdraw
                        },
                    ),
                onClick = ::onWithdraw,
                enabled = busy == null,
                testTag = "agent-migration-batch-withdraw",
            )
        } else {
            null
        }
    val expiresTimeLabel = expiresAtRaw?.let { resolveTimestamp(it) }?.takeIf { it.isNotBlank() }
    val checkedTimeLabel = precheck?.checkedAt?.takeIf { it.isNotBlank() }?.let { resolveTimestamp(it) }?.takeIf { it.isNotBlank() }

    RaftDesignSystemTheme {
        val colors = RaftTheme.colors
        val typography = RaftTheme.typography
        RaftDialogSheet(
            onDismissRequest = { if (busy != AgentMigrationBatchBusy.Confirm) latestOnDismiss() },
            title = title,
            commitLabel = commitLabel,
            onCommit = {
                when {
                    pending -> onConfirm()
                    canStop -> onStop()
                }
            },
            modifier = Modifier.testTag("agent-migration-batch-dialog"),
            commitEnabled = commitEnabled,
            commitLoading = commitLoading,
            commitVariant = RaftButtonVariant.Warning,
            closeLabel = closeLabel,
            cancelLabel = closeLabel,
            closeEnabled = busy != AgentMigrationBatchBusy.Confirm,
            // Web: a ghost Withdraw before Close in the dialog's footer; in the phone sheet the
            // body's last item (RaftDialogSheetBodyLink below), scrolling with it.
            footerStart =
                if (withdrawLink != null) {
                    {
                        Spacer(Modifier.weight(1f))
                        RaftButton(
                            text = withdrawLink.label,
                            onClick = withdrawLink.onClick,
                            variant = RaftButtonVariant.Ghost,
                            size = RaftButtonSize.Lg,
                            enabled = withdrawLink.enabled,
                            loading = busy == AgentMigrationBatchBusy.Withdraw,
                            modifier = Modifier.testTag("agent-migration-batch-withdraw"),
                        )
                    }
                } else {
                    null
                },
            // Web Dialog `md`: as tall as the window allows (`max-h-[calc(100dvh-2rem)]`), no 640dp cap.
            centeredMaxHeight = Dp.Unspecified,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Web `flex flex-wrap items-center gap-2` (slock #17654): state, expiry, checks' time,
                // and Refresh sit inline on the same status row. Refresh is an outline icon button at
                // its own `icon-sm` size (28dp, a 44dp touch target), not squashed to the badge's 22dp
                // (slock #18341; Jasper, #proj-mobile:38e3d243 B2).
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state != null) {
                        RaftBadge(
                            text = batchStateLabel(state, shownExpired, batch?.confirmedAt),
                            appearance = RaftBadgeAppearance.Soft,
                            variant = if (pending && !shownExpired) RaftBadgeVariant.Default else RaftBadgeVariant.Muted,
                            modifier = Modifier.testTag("agent-migration-batch-state"),
                        )
                    }
                    if (expiresTimeLabel != null) {
                        RaftText(
                            text = stringResource(Res.string.agent_migration_batch_expires_at, expiresTimeLabel),
                            style = typography.monoMeta,
                            color = colors.foregroundMuted,
                        )
                    }
                    if (checkedTimeLabel != null) {
                        RaftText(
                            text = stringResource(Res.string.agent_migration_batch_checked_at, checkedTimeLabel),
                            style = typography.monoMeta,
                            color = colors.foregroundMuted,
                        )
                    }
                    RaftIconButton(
                        onClick = ::onRefresh,
                        tooltip = stringResource(Res.string.agent_migration_batch_refresh),
                        variant = RaftButtonVariant.Default,
                        size = RaftIconButtonSize.Sm,
                        enabled = busy == null,
                        loading = loading,
                        loadingLabel = stringResource(Res.string.common_refreshing),
                        modifier = Modifier.testTag("agent-migration-batch-refresh"),
                    ) {
                        RaftSlotIcon(RaftLucideIconName.RefreshCw)
                    }
                }

                if (pending) {
                    RaftText(
                        text = stringResource(Res.string.agent_migration_batch_order),
                        style = typography.callout,
                        color = colors.foreground,
                    )
                }

                loadError?.takeIf { it.isNotBlank() }?.let { message ->
                    RaftBanner(
                        description = message,
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        showIcon = false,
                        modifier = Modifier.testTag("agent-migration-batch-load-error"),
                    )
                    RaftTraceIdNote(loadErrorTraceId)
                }

                if (shownExpired) {
                    RaftBanner(
                        description = stringResource(Res.string.agent_migration_batch_expired),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        showIcon = false,
                        modifier = Modifier.testTag("agent-migration-batch-expired"),
                    )
                }

                if (pending && !shownExpired && precheck != null && !precheck.ok && notice == null) {
                    RaftBanner(
                        description = stringResource(Res.string.agent_migration_batch_blocked),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        showIcon = false,
                        modifier = Modifier.testTag("agent-migration-batch-blocked"),
                    )
                }

                notice?.takeIf { it.isNotBlank() }?.let { message ->
                    RaftBanner(
                        description = message,
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        showIcon = false,
                        modifier = Modifier.testTag("agent-migration-batch-notice"),
                    )
                    RaftTraceIdNote(noticeTraceId)
                }

                if (moves.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag("agent-migration-batch-moves"),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        moves.forEach { move ->
                            val checked = precheck?.items?.firstOrNull { it.index == move.index }
                            val mark =
                                if (pending) {
                                    batchPendingMoveMark(checked, move.index in denied)
                                } else {
                                    batchItemStateMark(move.state)
                                }
                            val badgeVariant = mark?.variant ?: RaftBadgeVariant.Muted
                            val badgeText = mark?.let { stringResource(it.labelRes) } ?: move.state
                            Column(
                                modifier = Modifier.fillMaxWidth().testTag("agent-migration-batch-move-${move.index}"),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RaftText(
                                        text = stringResource(Res.string.agent_migration_batch_move_label, move.index + 1),
                                        style = typography.monoMeta,
                                        color = colors.foregroundMuted,
                                    )
                                    RaftText(
                                        text = resolveAgentName(move.agentId),
                                        style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.foreground,
                                    )
                                    RaftBadge(
                                        text = badgeText,
                                        appearance = RaftBadgeAppearance.Soft,
                                        variant = badgeVariant,
                                        modifier = Modifier.testTag("agent-migration-batch-move-badge-${move.index}"),
                                    )
                                }
                                RaftText(
                                    text =
                                        stringResource(
                                            Res.string.agent_migration_batch_route,
                                            resolveComputerName(move.sourceMachineId),
                                            resolveComputerName(move.targetMachineId),
                                        ),
                                    style = typography.callout,
                                    color = colors.foregroundMuted,
                                )
                                if (!pending && move.state == "failed") {
                                    val code = move.failureCode?.takeIf { it.isNotBlank() } ?: GENERIC_BATCH_FAILURE_CODE
                                    val failureText =
                                        move.failureMessage?.takeIf { it.isNotBlank() }?.let { detail ->
                                            stringResource(Res.string.agent_migration_batch_failure, code, detail)
                                        } ?: code
                                    RaftText(
                                        text = failureText,
                                        style = typography.callout,
                                        color = colors.dangerStrong,
                                    )
                                }
                                if (checked != null && checked.checks.isNotEmpty()) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 2.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        checked.checks.forEach { check ->
                                            AgentMigrationBatchCheckRow(
                                                moveIndex = move.index,
                                                check = check,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (canStop) {
                    RaftText(
                        text = stringResource(Res.string.agent_migration_batch_stop_note),
                        style = typography.callout,
                        color = colors.foregroundMuted,
                    )
                }
                RaftDialogSheetBodyLink(withdrawLink, Modifier.padding(top = 16.dp))
            }
        }
    }
}

@Composable
private fun AgentMigrationBatchCheckRow(
    moveIndex: Int,
    check: AgentMigrationBatchCheck,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val label = batchCheckLabel(check.check)
    val statusLabel = batchCheckStatusLabel(check.status)
    val textColor =
        when (check.status) {
            "fail" -> colors.dangerStrong
            "warn" -> colors.warningStrong
            else -> colors.foreground
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("agent-migration-batch-check-$moveIndex-${check.check}"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RaftStatusDot(
            variant = batchCheckStatusTone(check.status),
            // Web `<Status>` at its default `md` size.
            size = RaftStatusSize.Md,
            modifier = Modifier.padding(top = 5.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            RaftText(
                text = stringResource(Res.string.agent_migration_batch_check_line, label, statusLabel),
                style = typography.callout,
                color = textColor,
            )
            val checkMessage = check.message
            if (check.status != "pass" && !checkMessage.isNullOrBlank()) {
                RaftText(
                    text = checkMessage,
                    style = typography.callout,
                    color = textColor,
                )
            }
        }
    }
}

/**
 * Route-level host mounted by [ThreadRouteDialogs] when a user taps "Check and confirm" or
 * "View progress" on an `agent:migrate_batch` action card.
 */
@Composable
internal fun ThreadMigrateAgentBatchActionDialogHost(
    dialogState: ThreadMigrateAgentBatchActionDialogState,
    liveCard: ThreadActionCard?,
    data: SharedThreadRouteContentData,
    serverId: String?,
    serverMembersEntry: SharedServerMembersEntry?,
    onDismiss: () -> Unit,
) {
    val batchId = (liveCard?.batchId ?: dialogState.card.batchId)?.trim()?.takeIf { it.isNotEmpty() }
    if (batchId == null) {
        LaunchedEffect(dialogState.messageId) { onDismiss() }
        return
    }
    val isAdminOrOwner by
        produceState(false, data.authStore, serverId) {
            val session = data.authStore.readSession()
            val sid = serverId?.trim()?.takeIf { it.isNotEmpty() }
            val role = sid?.let { id -> session?.servers?.firstOrNull { it.id == id }?.role }
                ?: session?.servers?.firstOrNull { it.id == session.currentServerId }?.role
            value = serverRoleCanMigrateAgents(role)
        }
    val networkClient =
        remember(data.bridge, data.storeScope) {
            RaftSharedStoreRegistry.get(data.bridge).networkClient(data.storeScope)
        }
    val batchApi = remember(networkClient) { NetworkAgentMigrationBatchApi(networkClient) }

    val computersStore: SharedComputersStore? = data.computersStore
    LaunchedEffect(computersStore, serverId) {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        computersStore?.dispatch(SharedComputersIntent.EnsureComputerPicker(cleanServerId, DataRequestPriority.Visible))
    }
    val computersFlow =
        remember(computersStore, serverId) {
            computersStore?.migrationComputersFlow(serverId) ?: flowOf(emptyList())
        }
    val computers by computersFlow.collectAsState(emptyList())

    val members = serverMembersEntry?.members.orEmpty()
    val revision =
        remember(liveCard?.state, liveCard?.resultBatchState, liveCard?.executedAt, liveCard?.presentationCardJson) {
            listOf(liveCard?.state, liveCard?.resultBatchState, liveCard?.executedAt, liveCard?.presentationCardJson)
        }

    ThreadMigrateAgentBatchActionDialogContent(
        batchId = batchId,
        revision = revision,
        api = batchApi,
        isAdminOrOwner = isAdminOrOwner,
        resolveAgentName = { agentId ->
            val agent =
                members.firstOrNull {
                    it.kind == MemberKind.Agent && it.id.value.equals(agentId, ignoreCase = true)
                }
            agent?.displayName?.takeIf { it.isNotBlank() }
                ?: agent?.handle?.takeIf { it.isNotBlank() }
                ?: agentId.take(8)
        },
        resolveComputerName = { machineId ->
            computers.firstOrNull { it.id.equals(machineId, ignoreCase = true) }?.name?.takeIf { it.isNotBlank() }
                ?: machineId.take(8)
        },
        onDismiss = onDismiss,
    )
}
