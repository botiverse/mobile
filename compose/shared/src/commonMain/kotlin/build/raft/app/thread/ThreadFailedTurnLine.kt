package build.raft.app.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import build.raft.app.RaftLiveRootAnchorRef
import build.raft.app.RaftPopoverAnchorResolver
import build.raft.app.RaftPopoverLocalPoint
import build.raft.app.RaftWorkingFaces
import build.raft.app.RaftWorkingNowPopover
import build.raft.app.raftCaptureLiveRootAnchor
import build.raft.app.rememberRaftLocalClockFormatter
import build.raft.app.resolveCurrentPlacement
import build.raft.app.workingNowFaces
import build.raft.app.data.AgentFailedTurnDismissResult
import build.raft.app.data.AgentFailedTurnRetryResult
import build.raft.app.data.AgentFailedTurnStrings
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.FAILED_TURN_QUOTA_TICK_MS
import build.raft.app.data.FailedTurnActionKind
import build.raft.app.data.FailedTurnConversationTarget
import build.raft.app.data.FailedTurnRawDetailState
import build.raft.app.data.FormattedFailedTurnNotice
import build.raft.app.data.HeldFailedTurnNotice
import build.raft.app.data.RaftLiveAgentActivityItem
import build.raft.app.data.RaftRealtimeEvents
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedConversationFailedTurnStore
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.buildFailedTurnCopyText
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.failedTurnHintSeparator
import build.raft.app.data.formatAgentTypingSentence
import build.raft.app.data.formatFailedTurnNotice
import build.raft.app.data.fullSummaryText
import build.raft.app.data.heldNoticesFor
import build.raft.app.data.shouldAutoExpireQuotaLocally
import build.raft.app.data.substituteFailedTurnTemplate
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.avatarWireValueForRenderedAvatar
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.*
import build.raft.app.toRaftAvatarLabel
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCloseButton
import build.raft.designsystem.components.RaftCloseButtonSize
import build.raft.designsystem.components.RaftCodeBlock
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftSheet
import build.raft.designsystem.components.RaftSheetSurface
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Agent failed-turn notice & Retry (`failed_turn_notice`, botiverse/slock #17835/#17859/#17873/#17936,
 * `#proj-runtime:#139`, `#wg-mobile-sync:#420`): sits in the bottom floating line above the composer,
 * failures first (followed by ` · ` and any typing/working segment; takes precedence over the
 * Worker conversation line). Tapping a single failure sentence opens a detail sheet with scrubbed
 * manager diagnostics (lazy manager-only fetch), Copy details, and Retry / manager fix actions;
 * 2+ failures show a trigger opening a sheet with one row per agent.
 */

@Immutable
internal data class ThreadFailedTurnRow(
    val notice: AgentFailedTurnNotice,
    val agentId: String,
    val agentName: String,
    val avatarWireValue: String?,
    val formatted: FormattedFailedTurnNotice,
    val retrying: Boolean,
    val rawDetailState: FailedTurnRawDetailState?,
)

@Immutable
internal data class ThreadFailedTurnsUi(
    val serverId: String,
    val rows: List<ThreadFailedTurnRow>,
    val multipleTriggerLabel: String,
    val popoverTitle: String,
    val detailSectionLabel: String,
    val detailLoadingLabel: String,
    val copyDetailsLabel: String,
    val viewLogsLabel: String,
    val resetConfirmTitle: String,
    val resetConfirmBodyTemplate: String,
    val resetSessionLabel: String,
    val onRetry: (AgentFailedTurnNotice, agentName: String) -> Unit,
    val onLoadRawDetail: (AgentFailedTurnNotice) -> Unit,
    val onCopyDetails: (text: String) -> Unit,
    val onOpenAgent: (agentId: String) -> Unit,
    val onResetSession: (agentId: String, onDone: () -> Unit) -> Unit,
    /** "Dismiss {agent}'s notice": the × label (`#proj-runtime:#173`). */
    val dismissLabelTemplate: String = "",
    /** Hides one notice for this user; offered only where the server sent `canDismiss == true`. */
    val onDismiss: (AgentFailedTurnNotice, agentName: String) -> Unit = { _, _ -> },
)

internal val LocalThreadFailedTurns = compositionLocalOf<ThreadFailedTurnsUi?> { null }

private const val ThreadFailedTurnMaxFaces = 3

@Composable
internal fun rememberAgentFailedTurnStrings(): AgentFailedTurnStrings =
    AgentFailedTurnStrings(
        couldntReply = stringResource(Res.string.thread_failed_turn_couldnt_reply),
        stoppedBeforeFinishing = stringResource(Res.string.thread_failed_turn_stopped_before_finishing),
        outsiderCouldntReply = stringResource(Res.string.thread_failed_turn_outsider_couldnt_reply),
        outsiderStoppedBeforeFinishing = stringResource(Res.string.thread_failed_turn_outsider_stopped_before_finishing),
        multipleTriggerOne = stringResource(Res.string.thread_failed_turn_multiple_trigger_one),
        multipleTriggerOther = stringResource(Res.string.thread_failed_turn_multiple_trigger_other),
        popoverTitle = stringResource(Res.string.thread_failed_turn_popover_title),
        reasonConnection = stringResource(Res.string.thread_failed_turn_reason_connection),
        reasonConnectionFallback = stringResource(Res.string.thread_failed_turn_reason_connection_fallback),
        reasonProvider = stringResource(Res.string.thread_failed_turn_reason_provider),
        reasonProviderFallback = stringResource(Res.string.thread_failed_turn_reason_provider_fallback),
        reasonTimeout = stringResource(Res.string.thread_failed_turn_reason_timeout),
        reasonTimeoutFallback = stringResource(Res.string.thread_failed_turn_reason_timeout_fallback),
        reasonRateLimit = stringResource(Res.string.thread_failed_turn_reason_rate_limit),
        reasonRateLimitFallback = stringResource(Res.string.thread_failed_turn_reason_rate_limit_fallback),
        reasonQuotaWithReset = stringResource(Res.string.thread_failed_turn_reason_quota_with_reset),
        reasonQuotaAutoResumeAt = stringResource(Res.string.thread_failed_turn_reason_quota_auto_resume_at),
        reasonQuotaAutoResumeSoon = stringResource(Res.string.thread_failed_turn_reason_quota_auto_resume_soon),
        reasonQuota = stringResource(Res.string.thread_failed_turn_reason_quota),
        reasonAuth = stringResource(Res.string.thread_failed_turn_reason_auth),
        reasonAuthFallback = stringResource(Res.string.thread_failed_turn_reason_auth_fallback),
        reasonAuthApiKey = stringResource(Res.string.thread_failed_turn_reason_auth_api_key),
        reasonBilling = stringResource(Res.string.thread_failed_turn_reason_billing),
        reasonBillingFallback = stringResource(Res.string.thread_failed_turn_reason_billing_fallback),
        reasonModelConfig = stringResource(Res.string.thread_failed_turn_reason_model_config),
        reasonInputTooLarge = stringResource(Res.string.thread_failed_turn_reason_input_too_large),
        reasonMessageTooLarge = stringResource(Res.string.thread_failed_turn_reason_message_too_large),
        reasonModelRefused = stringResource(Res.string.thread_failed_turn_reason_model_refused),
        reasonModelRefusedCyber = stringResource(Res.string.thread_failed_turn_reason_model_refused_cyber),
        reasonModelRefusedBio = stringResource(Res.string.thread_failed_turn_reason_model_refused_bio),
        reasonRuntime = stringResource(Res.string.thread_failed_turn_reason_runtime),
        durationDays = stringResource(Res.string.thread_failed_turn_duration_days),
        durationHours = stringResource(Res.string.thread_failed_turn_duration_hours),
        durationMinutes = stringResource(Res.string.thread_failed_turn_duration_minutes),
        durationSoon = stringResource(Res.string.thread_failed_turn_duration_soon),
        actionRetry = stringResource(Res.string.thread_failed_turn_action_retry),
        actionRetryAriaLabel = stringResource(Res.string.thread_failed_turn_action_retry_aria_label),
        actionRetrying = stringResource(Res.string.thread_failed_turn_action_retrying),
        actionSignIn = stringResource(Res.string.thread_failed_turn_action_sign_in),
        actionChangeModel = stringResource(Res.string.thread_failed_turn_action_change_model),
        actionOpenSettings = stringResource(Res.string.thread_failed_turn_action_open_settings),
        actionResetSession = stringResource(Res.string.thread_failed_turn_action_reset_session),
        actionViewLogs = stringResource(Res.string.thread_failed_turn_action_view_logs),
        othersCanChangeModel = stringResource(Res.string.thread_failed_turn_others_can_change_model),
        othersCanChangeModelAnon = stringResource(Res.string.thread_failed_turn_others_can_change_model_anon),
        othersCanSignIn = stringResource(Res.string.thread_failed_turn_others_can_sign_in),
        othersCanSignInAnon = stringResource(Res.string.thread_failed_turn_others_can_sign_in_anon),
        othersCanFix = stringResource(Res.string.thread_failed_turn_others_can_fix),
        othersCanFixAnon = stringResource(Res.string.thread_failed_turn_others_can_fix_anon),
        othersCanReset = stringResource(Res.string.thread_failed_turn_others_can_reset),
        othersCanResetAnon = stringResource(Res.string.thread_failed_turn_others_can_reset_anon),
        othersCanRetry = stringResource(Res.string.thread_failed_turn_others_can_retry),
        othersCanRetryAnon = stringResource(Res.string.thread_failed_turn_others_can_retry_anon),
        toastComputerOffline = stringResource(Res.string.thread_failed_turn_toast_computer_offline),
        toastRateLimited = stringResource(Res.string.thread_failed_turn_toast_rate_limited),
    )

internal fun resolveFailedTurnAgentIdentity(
    agentId: String,
    serverMembers: List<MemberProfile>,
    channelMembers: List<RaftThreadMemberItem>,
    fallbackName: String,
    durableAvatar: (String) -> String? = { null },
): Pair<String, String?> {
    val server = serverMembers.firstOrNull { it.id.value == agentId }
    if (server != null) {
        val name = server.displayName.ifBlank { server.handle }.ifBlank { fallbackName }
        return name to (server.avatarWireValueForRenderedAvatar() ?: durableAvatar(agentId))
    }
    val channel = channelMembers.firstOrNull { it.id == agentId }
    if (channel != null) {
        val name = channel.displayName.ifBlank { channel.handle }.ifBlank { fallbackName }
        return name to (channel.avatarUrl?.takeIf { it.isNotBlank() } ?: durableAvatar(agentId))
    }
    return fallbackName to durableAvatar(agentId)
}

internal fun earliestFutureQuotaResetMs(
    notices: List<HeldFailedTurnNotice>,
    nowMs: Long,
): Long? {
    var earliest = Long.MAX_VALUE
    for (held in notices) {
        val notice = held.notice
        if (notice.failureClass != AgentFailedTurnFailureClass.QuotaExhausted) continue
        val ms = notice.resetsAt?.let(::parseRaftTimestampEpochMillisOrNull) ?: continue
        if (ms > nowMs && ms < earliest) earliest = ms
    }
    return earliest.takeIf { it != Long.MAX_VALUE }
}

/**
 * The conversation [rememberThreadFailedTurns] binds the store to: its ids only (server is keyed
 * separately). Never whether the line can show ([agentTypingLineCanShow]: composer, joined, not
 * archived), which flips while a page loads; binding on it released and re-acquired the store,
 * re-reading the notices on each flip. That flag gates only the display.
 */
internal fun RaftThreadScreenPayload.failedTurnConversationTarget(): FailedTurnConversationTarget? =
    agentTypingConversation()?.let { (channelId, parentMessageId) ->
        FailedTurnConversationTarget(channelId = channelId, parentMessageId = parentMessageId)
    }

/**
 * Tracks [agentTypingLineCanShow] for one bound conversation and says when it turns on after
 * having been off (the user joined a previewed channel): the read made while it was off may have
 * been refused, so the store re-reads unless a read already succeeded.
 */
internal class FailedTurnShowableGate(private var canShow: Boolean) {
    /** Records [now]; true only for an off → on flip. */
    fun becameShowable(now: Boolean): Boolean {
        val flipped = now && !canShow
        canShow = now
        return flipped
    }
}

/**
 * Binds an open conversation to [SharedConversationFailedTurnStore].
 * When [failedTurnNoticeEnabled] is false, performs zero HTTP requests, registers zero listeners,
 * and returns null immediately.
 */
@Composable
internal fun rememberThreadFailedTurns(
    failedTurnNoticeEnabled: Boolean,
    quotaResetAutoResumeEnabled: Boolean = false,
    payload: RaftThreadScreenPayload,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    serverMembersStore: SharedServerMembersStore?,
    realtimeEvents: RaftRealtimeEvents? = null,
    onShowToast: (String) -> Unit = {},
    /** An error toast from a server request: shows its trace ID (`bridge.errorToast`). */
    onShowErrorToast: (message: String, traceId: String?) -> Unit = { message, _ -> onShowToast(message) },
    onCopyText: (String) -> Unit = {},
    openAgent: (agentId: String) -> Unit = {},
): ThreadFailedTurnsUi? {
    val server = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val target = if (failedTurnNoticeEnabled && server != null) payload.failedTurnConversationTarget() else null
    if (!failedTurnNoticeEnabled || server == null || target == null) return null

    val store = remember(sharedStores, storeScope) { sharedStores.conversationFailedTurnStore(storeScope) }
    return rememberThreadFailedTurns(
        store = store,
        server = server,
        target = target,
        quotaResetAutoResumeEnabled = quotaResetAutoResumeEnabled,
        payload = payload,
        serverMembersStore = serverMembersStore,
        realtimeEvents = realtimeEvents,
        onShowToast = onShowToast,
        onShowErrorToast = onShowErrorToast,
        onCopyText = onCopyText,
        openAgent = openAgent,
        resetSession = { agentId ->
            sharedStores.networkClient(storeScope).request(
                priority = DataRequestPriority.Foreground,
                path = "agents/$agentId/reset",
                method = "POST",
                bodyText = """{"mode":"session"}""",
                serverIdOverride = ServerId(server),
            )
        },
    )
}

/** The part of [rememberThreadFailedTurns] after the flag and the store are resolved. */
@Composable
internal fun rememberThreadFailedTurns(
    store: SharedConversationFailedTurnStore,
    server: String,
    target: FailedTurnConversationTarget,
    quotaResetAutoResumeEnabled: Boolean,
    payload: RaftThreadScreenPayload,
    serverMembersStore: SharedServerMembersStore?,
    realtimeEvents: RaftRealtimeEvents?,
    onShowToast: (String) -> Unit,
    onShowErrorToast: (message: String, traceId: String?) -> Unit,
    onCopyText: (String) -> Unit,
    openAgent: (agentId: String) -> Unit,
    resetSession: suspend (agentId: String) -> Unit,
): ThreadFailedTurnsUi? {
    ThreadAfterMotionDisposableEffect(store, server, target, realtimeEvents) {
        store.bindServer(server)
        store.acquire(server, target)
        val subscription =
            realtimeEvents?.addListener { eventData ->
                if (isRealtimeTransportConnectedEvent(eventData, server)) {
                    store.refresh(server, target)
                }
            }
        onDispose {
            if (subscription != null) realtimeEvents.removeListener(subscription)
            store.release(server, target)
        }
    }

    val canShow = payload.agentTypingLineCanShow()
    val showableGate = remember(store, server, target) { FailedTurnShowableGate(canShow) }
    LaunchedEffect(showableGate, canShow) {
        if (showableGate.becameShowable(canShow)) store.refreshIfStale(server, target)
    }

    val rawHeldNotices by
        key(store, server, target) {
            val initialHeldNotices = remember { store.state.value.heldNoticesFor(server, target) }
            remember {
                store.state.map { it.heldNoticesFor(server, target) }.distinctUntilChanged()
            }.collectAsState(initialHeldNotices)
        }
    val lifecycleOwner = LocalLifecycleOwner.current
    var tickNowMs by remember { mutableLongStateOf(defaultNowMillis()) }
    val heldNotices =
        remember(rawHeldNotices, tickNowMs, quotaResetAutoResumeEnabled) {
            rawHeldNotices.filterNot { shouldAutoExpireQuotaLocally(it.notice, tickNowMs, quotaResetAutoResumeEnabled) }
        }
    val earliestFutureReset = remember(heldNotices, tickNowMs) { earliestFutureQuotaResetMs(heldNotices, tickNowMs) }
    LaunchedEffect(earliestFutureReset, server, target, lifecycleOwner, quotaResetAutoResumeEnabled) {
        val resetAt = earliestFutureReset ?: return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val remaining = (resetAt - defaultNowMillis() + 50L).coerceAtLeast(50L)
            delay(remaining.coerceAtMost(FAILED_TURN_QUOTA_TICK_MS))
            val now = defaultNowMillis()
            tickNowMs = now
            if (now >= resetAt) {
                store.pruneExpiredQuotaNotices(server, target, now, autoResumeEnabled = quotaResetAutoResumeEnabled)
                store.refresh(server, target)
            }
        }
    }
    // Above the return below: dismissing the last notice must not cancel the work it started.
    val coroutineScope = rememberCoroutineScope()
    if (heldNotices.isEmpty() || !canShow) return null

    // Only subscribe to retrying/raw-detail updates when this conversation actually has held notices.
    val storeState by store.state.collectAsState()
    val effectiveNowMs =
        remember(heldNotices, tickNowMs) {
            heldNotices.fold(tickNowMs) { latest, entry -> maxOf(latest, entry.receivedAtMs) }
        }
    val formatClock = rememberRaftLocalClockFormatter()
    val membersState = serverMembersStore?.state?.collectAsState()?.value
    val serverMembers =
        remember(membersState, server) { serverMembersStore?.currentServerMembers(ServerId(server)).orEmpty() }
    val fallbackName = stringResource(Res.string.thread_agent_typing_agent_fallback)
    val strings = rememberAgentFailedTurnStrings()
    val detailSectionLabel = stringResource(Res.string.thread_failed_turn_detail_section_label)
    val detailLoadingLabel = stringResource(Res.string.thread_failed_turn_detail_loading)
    val copyDetailsLabel = stringResource(Res.string.thread_failed_turn_action_copy_details)
    val resetConfirmTitle = stringResource(Res.string.thread_failed_turn_reset_confirm_title)
    val resetConfirmBodyTemplate = stringResource(Res.string.thread_failed_turn_reset_confirm_body)
    val dismissLabelTemplate = stringResource(Res.string.thread_failed_turn_action_dismiss)
    val dismissFailedLabel = stringResource(Res.string.thread_failed_turn_toast_dismiss_failed)

    val latestShowToast by rememberUpdatedState(onShowToast)
    val latestShowErrorToast by rememberUpdatedState(onShowErrorToast)
    val latestDismissFailedLabel by rememberUpdatedState(dismissFailedLabel)
    val latestCopyText by rememberUpdatedState(onCopyText)
    val latestOpenAgent by rememberUpdatedState(openAgent)
    val latestResetSession by rememberUpdatedState(resetSession)
    val latestStrings by rememberUpdatedState(strings)

    val rows =
        remember(
            heldNotices,
            storeState.retryingTurnIds,
            storeState.rawDetailByTurnId,
            serverMembers,
            payload.members,
            payload.memberCandidates,
            fallbackName,
            strings,
            effectiveNowMs,
            quotaResetAutoResumeEnabled,
            formatClock,
        ) {
            val channelMembers = payload.members + payload.memberCandidates
            heldNotices.map { held ->
                val notice = held.notice
                val agentId = notice.agentId.value
                val (agentName, avatarWireValue) =
                    resolveFailedTurnAgentIdentity(
                        agentId = agentId,
                        serverMembers = serverMembers,
                        channelMembers = channelMembers,
                        fallbackName = fallbackName,
                        durableAvatar = { id -> serverMembersStore?.durableMemberAvatarWireValue(ServerId(server), id) },
                    )
                val retrying = notice.turnId in storeState.retryingTurnIds
                val formatted =
                    formatFailedTurnNotice(
                        strings = strings,
                        notice = notice,
                        agentName = agentName,
                        nowMs = effectiveNowMs,
                        retrying = retrying,
                        autoResumeEnabled = quotaResetAutoResumeEnabled,
                        formatClock = formatClock,
                    )
                ThreadFailedTurnRow(
                    notice = notice,
                    agentId = agentId,
                    agentName = agentName,
                    avatarWireValue = avatarWireValue,
                    formatted = formatted,
                    retrying = retrying,
                    rawDetailState = storeState.rawDetailByTurnId[notice.turnId],
                )
            }
        }

    val multipleTriggerLabel =
        remember(rows.size, strings) {
            val template = if (rows.size == 1) strings.multipleTriggerOne else strings.multipleTriggerOther
            template.substituteFailedTurnTemplate(mapOf("count" to rows.size.toString()))
        }

    val onRetry =
        remember(coroutineScope, store, server) {
            { notice: AgentFailedTurnNotice, agentName: String ->
                coroutineScope.launch {
                    when (store.retry(server, notice)) {
                        AgentFailedTurnRetryResult.ComputerOffline -> {
                            latestShowToast(
                                latestStrings.toastComputerOffline.substituteFailedTurnTemplate(
                                    mapOf("agent" to agentName),
                                ),
                            )
                        }
                        AgentFailedTurnRetryResult.RateLimited -> {
                            latestShowToast(
                                latestStrings.toastRateLimited.substituteFailedTurnTemplate(
                                    mapOf("agent" to agentName),
                                ),
                            )
                        }
                        else -> Unit
                    }
                }
                Unit
            }
        }

    val onDismiss =
        remember(coroutineScope, store, server) {
            { notice: AgentFailedTurnNotice, _: String ->
                coroutineScope.launch {
                    val result = store.dismiss(server, notice)
                    if (result is AgentFailedTurnDismissResult.Failed) {
                        latestShowErrorToast(latestDismissFailedLabel, result.traceId)
                    }
                }
                Unit
            }
        }

    val onLoadRawDetail =
        remember(store, server) {
            { notice: AgentFailedTurnNotice ->
                store.loadRawDetailIfManager(server, notice)
            }
        }

    val onResetSession =
        remember(coroutineScope, store, server, target) {
            { agentId: String, onDone: () -> Unit ->
                coroutineScope.launch {
                    try {
                        latestResetSession(agentId)
                        store.refresh(server, target)
                    } catch (_: Exception) {
                        // Best-effort refresh even if the server reported an error.
                    } finally {
                        onDone()
                    }
                }
                Unit
            }
        }

    return remember(
        server,
        rows,
        multipleTriggerLabel,
        strings,
        detailSectionLabel,
        detailLoadingLabel,
        copyDetailsLabel,
        resetConfirmTitle,
        resetConfirmBodyTemplate,
        onRetry,
        onLoadRawDetail,
        onResetSession,
        dismissLabelTemplate,
        onDismiss,
    ) {
        ThreadFailedTurnsUi(
            serverId = server,
            rows = rows,
            multipleTriggerLabel = multipleTriggerLabel,
            popoverTitle = strings.popoverTitle,
            detailSectionLabel = detailSectionLabel,
            detailLoadingLabel = detailLoadingLabel,
            copyDetailsLabel = copyDetailsLabel,
            viewLogsLabel = strings.actionViewLogs,
            resetConfirmTitle = resetConfirmTitle,
            resetConfirmBodyTemplate = resetConfirmBodyTemplate,
            resetSessionLabel = strings.actionResetSession,
            onRetry = onRetry,
            onLoadRawDetail = onLoadRawDetail,
            onCopyDetails = { text -> latestCopyText(text) },
            onOpenAgent = { agentId -> latestOpenAgent(agentId) },
            onResetSession = onResetSession,
            dismissLabelTemplate = dismissLabelTemplate,
            onDismiss = onDismiss,
        )
    }
}

/**
 * Floating failed-turn notice line above the composer (failures first, followed by ` · ` and any
 * typing/working segment). Reports its actual measured height via [onMeasuredHeightDp] so wrapped
 * multi-line notices grow the list end fade, bottom spacer, and jump-pill offset automatically.
 *
 * [chips] (`agent_status_chips_v0`, #proj-mobile:#640): the same notice as one row of status chips
 * ([ThreadAgentStatusChipRow]) that never wraps; the sheets, Working now, the reset dialog and the
 * live region stay as they are.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThreadFailedTurnLine(
    failedTurns: ThreadFailedTurnsUi,
    agentTyping: ThreadAgentTypingUi?,
    onMeasuredHeightDp: (Dp) -> Unit,
    modifier: Modifier = Modifier,
    chips: Boolean = false,
) {
    val density = LocalDensity.current
    var listSheetOpen by remember { mutableStateOf(false) }
    // agent_status_chips_v0: one failure's row, open in the overlay above its chip.
    var singleExpanded by remember { mutableStateOf(false) }
    var detailTurnId by remember { mutableStateOf<String?>(null) }
    var resetTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var resetting by remember { mutableStateOf(false) }

    var workingPopoverOpen by remember { mutableStateOf(false) }
    val workingAnchorRef = remember { RaftLiveRootAnchorRef(identity = "thread-failed-turn-working-line") }
    var workingAnchorResolver by remember { mutableStateOf<RaftPopoverAnchorResolver?>(null) }

    val selectedDetailRow =
        remember(detailTurnId, failedTurns.rows) {
            detailTurnId?.let { id -> failedTurns.rows.firstOrNull { it.notice.turnId == id } }
        }
    LaunchedEffect(detailTurnId, selectedDetailRow) {
        if (detailTurnId != null && selectedDetailRow == null) {
            detailTurnId = null
        }
    }
    LaunchedEffect(failedTurns.rows.size) {
        if (failedTurns.rows.size != 1) singleExpanded = false
        if (failedTurns.rows.size < 2 && listSheetOpen) {
            listSheetOpen = false
        }
    }

    val typingSentence =
        if (agentTyping != null) {
            formatAgentTypingSentence(agentTypingSentenceTemplates(), agentTyping.agents.map { it.name })
        } else {
            ""
        }
    val workingLine =
        if (agentTyping?.workingNow != null) {
            remember(agentTyping.agents, agentTyping.working) {
                threadWorkingLine(agentTyping.agents, agentTyping.working)
            }
        } else {
            null
        }
    val workingSentence =
        if (workingLine != null) {
            threadWorkingLineSentence(workingLine, typingSentence)
        } else {
            typingSentence
        }

    val announcement =
        remember(failedTurns.rows, failedTurns.multipleTriggerLabel, typingSentence) {
            val failedText =
                if (failedTurns.rows.size == 1) {
                    failedTurns.rows[0].formatted.fullSummaryText()
                } else {
                    failedTurns.multipleTriggerLabel
                }
            if (typingSentence.isNotEmpty()) "$failedText · $typingSentence" else failedText
        }

    val toggleWorkingPopover: (() -> Unit)? =
        if (agentTyping?.workingNow != null && workingLine != null) {
            {
                workingAnchorResolver = workingAnchorRef.resolver(RaftPopoverLocalPoint.Exact(Offset.Zero))
                workingPopoverOpen = !workingPopoverOpen
            }
        } else {
            null
        }

    if (chips) {
        // agent_status_chips_v0 (#proj-mobile:#640): one row of chips, never wrapping.
        val failure =
            if (failedTurns.rows.size == 1) {
                val row = failedTurns.rows[0]
                ThreadAgentStatusFailure.Single(
                    serverId = failedTurns.serverId,
                    row = row,
                    // Web slock#19011: the reason opens the list with this one row, where the
                    // whole sentence reads and the row opens the detail.
                    onOpenDetail = { singleExpanded = !singleExpanded },
                    onAction = { action ->
                        handleFailedTurnAction(
                            row = row,
                            action = action,
                            failedTurns = failedTurns,
                            onRequestReset = { resetTarget = row.agentId to row.agentName },
                        )
                    },
                    dismissLabel = failedTurns.dismissLabelFor(row),
                    onDismiss = { failedTurns.onDismiss(row.notice, row.agentName) },
                )
            } else {
                ThreadAgentStatusFailure.Multiple(
                    faces = failedTurnFaceItems(failedTurns.rows),
                    label = failedTurns.multipleTriggerLabel,
                    onOpenList = { listSheetOpen = true },
                )
            }
        val working =
            if (workingSentence.isNotEmpty() && agentTyping != null) {
                rememberThreadAgentStatusWorking(
                    typing = agentTyping,
                    full = workingSentence,
                    onClick = toggleWorkingPopover,
                    anchorRef = workingAnchorRef.takeIf { toggleWorkingPopover != null },
                )
            } else {
                null
            }
        val expandedRow = failedTurns.rows.singleOrNull()?.takeIf { singleExpanded }
        // An overlay over the list's end: it never takes layout room, so the card grows upward
        // over the messages and the list and the composer stay where they are.
        Column(modifier = modifier.fillMaxWidth().threadAgentStatusOccupiesAboveComposer().testTag("agent-failed-turn-line")) {
            if (expandedRow != null) {
                FailedTurnExpandedCard(
                    failedTurns = failedTurns,
                    row = expandedRow,
                    onSelect = {
                        singleExpanded = false
                        if (expandedRow.notice.canManage && expandedRow.notice.failureClass != AgentFailedTurnFailureClass.ModelRefusedError) {
                            failedTurns.onLoadRawDetail(expandedRow.notice)
                        }
                        detailTurnId = expandedRow.notice.turnId
                    },
                    onAction = { action ->
                        handleFailedTurnAction(
                            row = expandedRow,
                            action = action,
                            failedTurns = failedTurns,
                            onRequestReset = {
                                singleExpanded = false
                                resetTarget = expandedRow.agentId to expandedRow.agentName
                            },
                        )
                    },
                    onViewLogs = {
                        singleExpanded = false
                        failedTurns.onOpenAgent(expandedRow.agentId)
                    },
                )
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(ThreadAgentStatusRowHeight)
                        .onSizeChanged { size ->
                            onMeasuredHeightDp(with(density) { size.height.toDp() })
                        },
            ) {
                if (announcement.isNotEmpty()) {
                    Box(
                        Modifier.matchParentSize().clearAndSetSemantics {
                            contentDescription = announcement
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                }
                ThreadAgentStatusChipRow(failure = failure, working = working)
            }
        }
    } else {
        Box(
            modifier =
                modifier
                    .fillMaxWidth()
                    .heightIn(min = ThreadAgentTypingLineHeight)
                    .threadAgentStatusOccupiesAboveComposer()
                    .onSizeChanged { size ->
                        val measured = with(density) { size.height.toDp() }
                        onMeasuredHeightDp(measured.coerceAtLeast(ThreadAgentTypingLineHeight))
                    }
                    .testTag("agent-failed-turn-line"),
            contentAlignment = Alignment.BottomStart,
        ) {
            if (announcement.isNotEmpty()) {
                Box(
                    Modifier.matchParentSize().clearAndSetSemantics {
                        contentDescription = announcement
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
            FlowRow(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = ThreadAgentTypingLineHeight)
                        .raftSafeAreaHorizontalPadding()
                        .padding(horizontal = 20.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (failedTurns.rows.size == 1) {
                    val row = failedTurns.rows[0]
                    SingleFailedTurnSegment(
                        serverId = failedTurns.serverId,
                        row = row,
                        viewLogsLabel = failedTurns.viewLogsLabel,
                        onOpenDetail = {
                            if (row.notice.canManage && row.notice.failureClass != AgentFailedTurnFailureClass.ModelRefusedError) {
                                failedTurns.onLoadRawDetail(row.notice)
                            }
                            detailTurnId = row.notice.turnId
                        },
                        onAction = { action ->
                            handleFailedTurnAction(
                                row = row,
                                action = action,
                                failedTurns = failedTurns,
                                onRequestReset = { resetTarget = row.agentId to row.agentName },
                            )
                        },
                        onViewLogs = { failedTurns.onOpenAgent(row.agentId) },
                        dismissLabel = failedTurns.dismissLabelFor(row),
                        onDismiss = { failedTurns.onDismiss(row.notice, row.agentName) },
                    )
                } else {
                    MultipleFailedTurnsTrigger(
                        failedTurns = failedTurns,
                        onOpenList = { listSheetOpen = true },
                    )
                }

                if (workingSentence.isNotEmpty() && agentTyping != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RaftText(
                            text = "·",
                            style = RaftTheme.typography.footnote,
                            color = RaftTheme.colors.foregroundMuted,
                            maxLines = 1,
                        )
                        val segmentModifier =
                            if (toggleWorkingPopover != null) {
                                Modifier
                                    .raftCaptureLiveRootAnchor(workingAnchorRef)
                                    .clip(RoundedCornerShape(6.dp))
                                    .raftClickable(
                                        onClick = toggleWorkingPopover,
                                        shape = RoundedCornerShape(6.dp),
                                        tier = RaftHoverTier.Subtle,
                                    )
                                    .clearAndSetSemantics {
                                        contentDescription = workingSentence
                                        role = Role.Button
                                        onClick {
                                            toggleWorkingPopover()
                                            true
                                        }
                                    }
                                    .padding(horizontal = 2.dp)
                            } else {
                                Modifier
                            }
                        Row(
                            modifier = segmentModifier,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (workingLine != null && workingLine.faces.isNotEmpty()) {
                                RaftWorkingFaces(workingLine.faces.workingNowFaces(), still = true)
                            } else {
                                ThreadAgentTypingFaces(serverId = agentTyping.serverId, agents = agentTyping.agents)
                            }
                            RaftText(
                                text = workingSentence,
                                style = RaftTheme.typography.footnote,
                                color = RaftTheme.colors.foregroundMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    if (workingPopoverOpen && workingLine != null && agentTyping?.workingNow != null) {
        val anchor = workingAnchorResolver?.resolveCurrentPlacement()
        if (anchor == null) {
            LaunchedEffect(Unit) { workingPopoverOpen = false }
        } else {
            RaftWorkingNowPopover(
                anchor = anchor,
                items = workingLine.faces,
                source = agentTyping.workingNow,
                onDismiss = { workingPopoverOpen = false },
                typingAgentIds = workingLine.typingIds,
                upward = true,
            )
        }
    }

    if (listSheetOpen) {
        ThreadFailedTurnListSheet(
            failedTurns = failedTurns,
            onDismiss = { listSheetOpen = false },
            onSelectRow = { row ->
                listSheetOpen = false
                if (row.notice.canManage && row.notice.failureClass != AgentFailedTurnFailureClass.ModelRefusedError) {
                    failedTurns.onLoadRawDetail(row.notice)
                }
                detailTurnId = row.notice.turnId
            },
            onAction = { row, action ->
                if (action != FailedTurnActionKind.Retry && action != FailedTurnActionKind.ResetSession) {
                    listSheetOpen = false
                }
                handleFailedTurnAction(
                    row = row,
                    action = action,
                    failedTurns = failedTurns,
                    onRequestReset = {
                        listSheetOpen = false
                        resetTarget = row.agentId to row.agentName
                    },
                )
            },
            onViewLogs = { row ->
                listSheetOpen = false
                failedTurns.onOpenAgent(row.agentId)
            },
        )
    }

    if (selectedDetailRow != null) {
        ThreadFailedTurnDetailSheet(
            failedTurns = failedTurns,
            row = selectedDetailRow,
            onDismiss = { detailTurnId = null },
            onAction = { action ->
                if (action != FailedTurnActionKind.Retry && action != FailedTurnActionKind.ResetSession) {
                    detailTurnId = null
                }
                handleFailedTurnAction(
                    row = selectedDetailRow,
                    action = action,
                    failedTurns = failedTurns,
                    onRequestReset = {
                        detailTurnId = null
                        resetTarget = selectedDetailRow.agentId to selectedDetailRow.agentName
                    },
                )
            },
            onViewLogs = {
                detailTurnId = null
                failedTurns.onOpenAgent(selectedDetailRow.agentId)
            },
        )
    }

    resetTarget?.let { (agentId, agentName) ->
        ThreadFailedTurnResetConfirmDialog(
            title = failedTurns.resetConfirmTitle,
            body = failedTurns.resetConfirmBodyTemplate.substituteFailedTurnTemplate(mapOf("agent" to agentName)),
            confirmLabel = failedTurns.resetSessionLabel,
            working = resetting,
            onDismiss = { if (!resetting) resetTarget = null },
            onConfirm = {
                if (resetting) return@ThreadFailedTurnResetConfirmDialog
                resetting = true
                failedTurns.onResetSession(agentId) {
                    resetting = false
                    resetTarget = null
                }
            },
        )
    }
}

private fun handleFailedTurnAction(
    row: ThreadFailedTurnRow,
    action: FailedTurnActionKind,
    failedTurns: ThreadFailedTurnsUi,
    onRequestReset: () -> Unit,
) {
    when (action) {
        FailedTurnActionKind.Retry -> failedTurns.onRetry(row.notice, row.agentName)
        FailedTurnActionKind.SignIn,
        FailedTurnActionKind.ChangeModel,
        FailedTurnActionKind.OpenSettings,
        FailedTurnActionKind.ViewLogs -> failedTurns.onOpenAgent(row.agentId)
        FailedTurnActionKind.ResetSession -> onRequestReset()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SingleFailedTurnSegment(
    serverId: String,
    row: ThreadFailedTurnRow,
    viewLogsLabel: String,
    onOpenDetail: () -> Unit,
    onAction: (FailedTurnActionKind) -> Unit,
    onViewLogs: () -> Unit,
    dismissLabel: String,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier.testTag("agent-failed-turn-single"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 1.dp)) {
            RaftMemberAvatar(
                identity = RaftMemberAvatarIdentity(MemberKind.Agent, row.agentId, serverId),
                label = row.agentName.toRaftAvatarLabel(),
                avatarSize = 19.dp,
                carriedAvatarWireValue = row.avatarWireValue,
            )
        }
        FlowRow(
            modifier = Modifier.weight(1f, fill = false),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            FailedTurnSentenceText(
                formatted = row.formatted,
                modifier =
                    Modifier
                        .clip(FailedTurnInlineShape)
                        .raftClickable(
                            onClick = onOpenDetail,
                            shape = FailedTurnInlineShape,
                            role = Role.Button,
                            tier = RaftHoverTier.None,
                        )
                        .testTag("agent-failed-turn-sentence"),
            )
            FailedTurnInlineActionLinks(
                row = row,
                viewLogsLabel = viewLogsLabel,
                onAction = onAction,
                onViewLogs = onViewLogs,
            )
        }
        FailedTurnDismissButton(row = row, label = dismissLabel, onDismiss = onDismiss)
    }
}

/** The × label for [row]: "Dismiss {agent}'s notice". */
internal fun ThreadFailedTurnsUi.dismissLabelFor(row: ThreadFailedTurnRow): String =
    dismissLabelTemplate.substituteFailedTurnTemplate(mapOf("agent" to row.agentName))

/**
 * The trailing × that hides one failure for this user (`#proj-runtime:#173`, web
 * `AgentFailedTurnLine` dismiss). Drawn only when the server sent `canDismiss == true` (channel main
 * timeline, the sender or a manager); DMs and threads never get it. The design system's close at
 * its row-action size: 28dp in the layout, a 44dp touch target, named "Dismiss {agent}'s notice".
 */
@Composable
internal fun FailedTurnDismissButton(
    row: ThreadFailedTurnRow,
    label: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
) {
    if (!row.notice.canDismiss) return
    RaftCloseButton(
        onClick = onDismiss,
        label = label,
        size = RaftCloseButtonSize.Sm,
        color = color,
        modifier = modifier.testTag("failed-turn-dismiss-${row.agentId}"),
    )
}

/** The faces of the first [ThreadFailedTurnMaxFaces] agents whose turn failed. */
@Composable
private fun failedTurnFaceItems(rows: List<ThreadFailedTurnRow>): List<RaftLiveAgentActivityItem> =
    remember(rows) {
        rows.take(ThreadFailedTurnMaxFaces).map { row ->
            RaftLiveAgentActivityItem(
                agentId = row.agentId,
                name = row.agentName.toRaftAvatarLabel(),
                avatarWireValue = row.avatarWireValue,
                status = AgentStatus.Online,
                startedAt = 0L,
            )
        }
    }

@Composable
private fun MultipleFailedTurnsTrigger(
    failedTurns: ThreadFailedTurnsUi,
    onOpenList: () -> Unit,
) {
    val faceItems = failedTurnFaceItems(failedTurns.rows)
    Row(
        modifier =
            Modifier
                // No clip: the first face sits flush at the start, and the 6dp chip clip rounded
                // its left corners past the avatar's own 4dp and cut its die-cut ring.
                .raftClickable(
                    onClick = onOpenList,
                    shape = RoundedCornerShape(RaftRadius.Chip),
                    role = Role.Button,
                    tier = RaftHoverTier.None,
                    clipToShape = false,
                )
                .testTag("agent-failed-turn-multiple"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftWorkingFaces(faceItems, still = true)
        RaftText(
            text = failedTurns.multipleTriggerLabel,
            style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = RaftTheme.colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("agent-failed-turn-trigger"),
        )
    }
}

@Composable
private fun FailedTurnSentenceText(
    formatted: FormattedFailedTurnNotice,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val text =
        remember(formatted, colors.foreground, colors.foregroundMuted) {
            buildAnnotatedString {
                withStyle(SpanStyle(color = colors.foreground)) {
                    append(formatted.sentence)
                }
                val hint = formatted.othersHint
                if (hint != null && hint.isNotEmpty()) {
                    append(failedTurnHintSeparator(formatted.sentence))
                    withStyle(SpanStyle(color = colors.foregroundMuted)) {
                        append(hint)
                    }
                }
            }
        }
    RaftText(
        text = text,
        style = RaftTheme.typography.footnote,
        modifier = modifier,
    )
}

/** The sentence's tap target: raft-ui's sticker radius, the inline marks' corner. */
private val FailedTurnInlineShape = RoundedCornerShape(RaftRadius.Sticker)

/**
 * The fix and View logs after the sentence: raft-ui strong TextLinks in the sentence's footnote
 * (web `AgentFailedTurnLine.tsx` `<TextLink variant="strong">`), split by a muted `·`.
 */
@Composable
private fun FailedTurnInlineActionLinks(
    row: ThreadFailedTurnRow,
    viewLogsLabel: String,
    onAction: (FailedTurnActionKind) -> Unit,
    onViewLogs: () -> Unit,
) {
    val action = row.formatted.action ?: return
    val actionLabel = row.formatted.actionLabel ?: return
    val enabled = action != FailedTurnActionKind.Retry || !row.retrying
    val actionSemantics = row.formatted.retryAriaLabel ?: actionLabel
    val textStyle = RaftTheme.typography.footnote
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftTextLink(
            text = actionLabel,
            onClick = { onAction(action) },
            variant = RaftTextLinkVariant.Strong,
            style = textStyle,
            enabled = enabled,
            maxLines = 1,
            modifier =
                Modifier
                    .semantics { contentDescription = actionSemantics }
                    .testTag(
                        when (action) {
                            FailedTurnActionKind.Retry -> "failed-turn-retry-${row.agentId}"
                            FailedTurnActionKind.ViewLogs -> "failed-turn-view-logs-${row.agentId}"
                            else -> "failed-turn-action-${action.name.lowercase()}-${row.agentId}"
                        },
                    ),
        )
        if (row.formatted.showViewLogs) {
            RaftText(
                text = "·",
                style = textStyle,
                color = RaftTheme.colors.foregroundMuted,
                maxLines = 1,
            )
            RaftTextLink(
                text = viewLogsLabel,
                onClick = onViewLogs,
                variant = RaftTextLinkVariant.Strong,
                style = textStyle,
                maxLines = 1,
                modifier = Modifier.testTag("failed-turn-view-logs-${row.agentId}"),
            )
        }
    }
}

@Composable
private fun ThreadFailedTurnListSheet(
    failedTurns: ThreadFailedTurnsUi,
    onDismiss: () -> Unit,
    onSelectRow: (ThreadFailedTurnRow) -> Unit,
    onAction: (ThreadFailedTurnRow, FailedTurnActionKind) -> Unit,
    onViewLogs: (ThreadFailedTurnRow) -> Unit,
    frame: FailedTurnSheetFrame = failedTurnSheetWindow(onDismiss),
) {
    frame(failedTurns.popoverTitle, "agent-failed-turn-sheet", null, null) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            failedTurns.rows.forEach { row ->
                FailedTurnListRow(
                    serverId = failedTurns.serverId,
                    row = row,
                    viewLogsLabel = failedTurns.viewLogsLabel,
                    onSelect = { onSelectRow(row) },
                    onAction = { action -> onAction(row, action) },
                    onViewLogs = { onViewLogs(row) },
                    dismissLabel = failedTurns.dismissLabelFor(row),
                    onDismiss = { failedTurns.onDismiss(row.notice, row.agentName) },
                )
            }
        }
    }
}

/** One agent's failure as the list shows it: face, the whole sentence and hint, the fix and View logs; the row opens the detail. */
@Composable
private fun FailedTurnListRow(
    serverId: String,
    row: ThreadFailedTurnRow,
    viewLogsLabel: String,
    onSelect: () -> Unit,
    onAction: (FailedTurnActionKind) -> Unit,
    onViewLogs: () -> Unit,
    dismissLabel: String,
    onDismiss: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(RaftRadius.Container))
                .raftClickable(
                    onClick = onSelect,
                    shape = RoundedCornerShape(RaftRadius.Container),
                    role = Role.Button,
                    tier = RaftHoverTier.Subtle,
                )
                .padding(horizontal = 4.dp, vertical = 8.dp)
                .testTag("failed-turn-sheet-row-${row.agentId}"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RaftMemberAvatar(
            identity = RaftMemberAvatarIdentity(MemberKind.Agent, row.agentId, serverId),
            label = row.agentName.toRaftAvatarLabel(),
            avatarSize = RaftAvatarSize.Sm.edge,
            carriedAvatarWireValue = row.avatarWireValue,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FailedTurnSentenceText(formatted = row.formatted)
            FailedTurnInlineActionLinks(
                row = row,
                viewLogsLabel = viewLogsLabel,
                onAction = onAction,
                onViewLogs = onViewLogs,
            )
        }
        FailedTurnDismissButton(row = row, label = dismissLabel, onDismiss = onDismiss)
    }
}

/**
 * agent_status_chips_v0: one agent's failure opened from its chip, in the overlay above the chips
 * (artin, #proj-mobile:7ebe2479: status hints float and take no layout room), growing upward over
 * the list. The same row as the list sheet's; it opens the detail.
 */
@Composable
private fun FailedTurnExpandedCard(
    failedTurns: ThreadFailedTurnsUi,
    row: ThreadFailedTurnRow,
    onSelect: () -> Unit,
    onAction: (FailedTurnActionKind) -> Unit,
    onViewLogs: () -> Unit,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Container)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = 8.dp)
                .background(colors.layerPopover, shape)
                .border(1.dp, colors.lineHairline, shape)
                .padding(4.dp)
                .testTag("agent-failed-turn-sheet"),
    ) {
        FailedTurnListRow(
            serverId = failedTurns.serverId,
            row = row,
            viewLogsLabel = failedTurns.viewLogsLabel,
            onSelect = onSelect,
            onAction = onAction,
            onViewLogs = onViewLogs,
            dismissLabel = failedTurns.dismissLabelFor(row),
            onDismiss = { failedTurns.onDismiss(row.notice, row.agentName) },
        )
    }
}

@Composable
private fun ThreadFailedTurnDetailSheet(
    failedTurns: ThreadFailedTurnsUi,
    row: ThreadFailedTurnRow,
    onDismiss: () -> Unit,
    onAction: (FailedTurnActionKind) -> Unit,
    onViewLogs: () -> Unit,
    frame: FailedTurnSheetFrame = failedTurnSheetWindow(onDismiss),
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    LaunchedEffect(row.notice.turnId, row.notice.canManage, row.notice.failureClass) {
        if (row.notice.canManage && row.notice.failureClass != AgentFailedTurnFailureClass.ModelRefusedError) {
            failedTurns.onLoadRawDetail(row.notice)
        }
    }
    val rawDetail = (row.rawDetailState as? FailedTurnRawDetailState.Loaded)?.detail
    val loadingDetail = row.notice.canManage && row.rawDetailState is FailedTurnRawDetailState.Loading
    val copyPayload = remember(row.formatted, rawDetail) { buildFailedTurnCopyText(row.formatted, rawDetail) }
    val primaryAction = row.formatted.action
    val primaryActionLabel = row.formatted.actionLabel

    frame(
        failedTurns.popoverTitle,
        "agent-failed-turn-detail-sheet",
            if (primaryAction != null && primaryActionLabel != null) {
                {
                    RaftButton(
                        text = failedTurns.copyDetailsLabel,
                        onClick = { failedTurns.onCopyDetails(copyPayload) },
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Lg,
                        leadingIcon = { RaftGlyphIcon(RaftGlyph.Copy, size = 16.dp) },
                        modifier = Modifier.weight(1f).testTag("failed-turn-detail-copy"),
                    )
                    RaftButton(
                        text = primaryActionLabel,
                        onClick = { onAction(primaryAction) },
                        variant = RaftButtonVariant.Primary,
                        size = RaftButtonSize.Lg,
                        enabled = primaryAction != FailedTurnActionKind.Retry || !row.retrying,
                        loading = primaryAction == FailedTurnActionKind.Retry && row.retrying,
                        modifier = Modifier.weight(1f).testTag("failed-turn-detail-primary-action"),
                    )
                }
            } else {
                null
            },
            if (primaryAction == null || primaryActionLabel == null) {
                {
                    RaftButton(
                        text = failedTurns.copyDetailsLabel,
                        onClick = { failedTurns.onCopyDetails(copyPayload) },
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Lg,
                        leadingIcon = { RaftGlyphIcon(RaftGlyph.Copy, size = 16.dp) },
                        modifier = Modifier.fillMaxWidth().testTag("failed-turn-detail-copy"),
                    )
                }
            } else {
                null
            },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftMemberAvatar(
                    identity = RaftMemberAvatarIdentity(MemberKind.Agent, row.agentId, failedTurns.serverId),
                    label = row.agentName.toRaftAvatarLabel(),
                    avatarSize = RaftAvatarSize.Sm.edge,
                    carriedAvatarWireValue = row.avatarWireValue,
                )
                RaftText(
                    text = row.agentName,
                    style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RaftText(
                text = row.formatted.sentence,
                style = typography.callout,
                color = colors.foreground,
            )
            val hint = row.formatted.othersHint
            if (hint != null && hint.isNotEmpty()) {
                RaftText(
                    text = hint,
                    style = typography.footnote,
                    color = colors.foregroundMuted,
                )
            }
            if (row.notice.canManage && (loadingDetail || (rawDetail != null && rawDetail.isNotEmpty()))) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RaftText(
                        text = failedTurns.detailSectionLabel,
                        style = typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.foregroundMuted,
                    )
                    if (loadingDetail) {
                        RaftText(
                            text = failedTurns.detailLoadingLabel,
                            style = typography.footnote,
                            color = colors.foregroundMuted,
                            modifier = Modifier.testTag("failed-turn-detail-raw"),
                        )
                    } else if (rawDetail != null && rawDetail.isNotEmpty()) {
                        // raft-ui CopyableCode's block (Space Mono on layer-code, hairline edge); the copy
                        // is the sheet's Copy details.
                        RaftCodeBlock(
                            text = rawDetail,
                            modifier = Modifier.testTag("failed-turn-detail-raw"),
                        )
                    }
                }
            }
            if (row.formatted.showViewLogs) {
                Spacer(Modifier.height(2.dp))
                RaftButton(
                    text = failedTurns.viewLogsLabel,
                    onClick = onViewLogs,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    modifier = Modifier.testTag("failed-turn-detail-view-logs"),
                )
            }
        }
    }
}

/** Draws a failed-turn sheet: its title, test tag, row or stacked actions, and body. */
private typealias FailedTurnSheetFrame =
    @Composable (
        title: String,
        tag: String,
        rowActions: (@Composable RowScope.() -> Unit)?,
        actions: (@Composable ColumnScope.() -> Unit)?,
        content: @Composable ColumnScope.() -> Unit,
    ) -> Unit

/** The sheet as people see it: [RaftSheet] (raft-ui Drawer with its title, body and actions) over the scrim. */
@Composable
private fun failedTurnSheetWindow(onDismiss: () -> Unit): FailedTurnSheetFrame {
    val closeLabel = stringResource(Res.string.common_close)
    return { title, tag, rowActions, actions, content ->
        RaftSheet(
            onDismissRequest = onDismiss,
            title = title,
            showClose = true,
            closeLabel = closeLabel,
            modifier = Modifier.testTag(tag),
            rowActions = rowActions,
            actions = actions,
            content = content,
        )
    }
}

/** The sheet's surface in place, with no window (screenshot fixtures). */
@Composable
private fun failedTurnSheetSurface(): FailedTurnSheetFrame {
    val closeLabel = stringResource(Res.string.common_close)
    return { title, tag, rowActions, actions, content ->
        RaftSheetSurface(
            title = title,
            modifier = Modifier.testTag(tag),
            onClose = {},
            closeLabel = closeLabel,
            rowActions = rowActions,
            actions = actions,
            content = content,
        )
    }
}

/** [ThreadFailedTurnDetailSheet]'s surface for screenshot fixtures. */
@Composable
internal fun ThreadFailedTurnDetailSheetSurfaceForFixture(
    failedTurns: ThreadFailedTurnsUi,
    row: ThreadFailedTurnRow,
) {
    ThreadFailedTurnDetailSheet(
        failedTurns = failedTurns,
        row = row,
        onDismiss = {},
        onAction = {},
        onViewLogs = {},
        frame = failedTurnSheetSurface(),
    )
}

/** [ThreadFailedTurnListSheet]'s surface for screenshot fixtures. */
@Composable
internal fun ThreadFailedTurnListSheetSurfaceForFixture(failedTurns: ThreadFailedTurnsUi) {
    ThreadFailedTurnListSheet(
        failedTurns = failedTurns,
        onDismiss = {},
        onSelectRow = {},
        onAction = { _, _ -> },
        onViewLogs = {},
        frame = failedTurnSheetSurface(),
    )
}

@Composable
private fun ThreadFailedTurnResetConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    working: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    RaftDialog(
        onDismissRequest = onDismiss,
        title = title,
        size = RaftDialogSize.Sm,
        dismissOnClickOutside = !working,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !working,
            )
            RaftButton(
                text = confirmLabel,
                onClick = onConfirm,
                variant = RaftButtonVariant.Warning,
                size = RaftButtonSize.Lg,
                loading = working,
                modifier = Modifier.testTag("failed-turn-reset-confirm"),
            )
        },
    ) {
        RaftText(
            text = body,
            style = RaftTheme.typography.callout,
            color = RaftTheme.colors.foregroundMuted,
        )
    }
}
