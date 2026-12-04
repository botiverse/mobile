package build.raft.app.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.app.AgentStatusRowActionButton
import build.raft.app.RaftTraceIdNote
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecMsgParam
import build.raft.app.data.DataResult
import build.raft.app.data.MCP_ACCOUNT_REQUEST_APP_DISABLED_CODE
import build.raft.app.data.McpAccountKind
import build.raft.app.data.McpAccountRequestAccount
import build.raft.app.data.McpAccountRequestAnswerKind
import build.raft.app.data.McpAccountRequestCallResult
import build.raft.app.data.McpAccountRequestNotGivenReason
import build.raft.app.data.McpAccountRequestSubject
import build.raft.app.data.McpAccountRequestUseOutcome
import build.raft.app.data.McpAccountRequestView
import build.raft.app.data.McpOAuthAttemptStatus
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.expiresAtEpochMillis
import build.raft.app.data.isMcpAccountRequestAction
import build.raft.app.data.mcpAccountRequestAsksViewer
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.RaftMessageActionCardActions
import build.raft.designsystem.components.RaftMessageActionCardHeaderDescription
import build.raft.designsystem.components.RaftMessageActionCardStatusTone
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.appendRaftTextLink
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Test tags for the addressed MCP account-request chat card (`#wg-apps-ux:#46`, `slock#17657`). */
internal const val ThreadActionCardMcpAccountRequestLineTag: String = "mcp-account-request-line"
internal const val ThreadActionCardMcpAccountRequestNotNowTag: String = "mcp-account-request-not-now"
internal const val ThreadActionCardMcpAccountRequestUseTag: String = "mcp-account-request-use"
internal const val ThreadActionCardMcpAccountRequestUndoTag: String = "mcp-account-request-undo"
internal const val ThreadActionCardMcpAccountRequestStopAskingTag: String = "mcp-account-request-stop-asking"
internal const val ThreadActionCardMcpAccountRequestNotGivenTag: String = "mcp-account-request-not-given"
internal const val ThreadActionCardMcpAccountRequestErrorTag: String = "mcp-account-request-error"
internal const val ThreadActionCardMcpAccountRequestOAuthWaitingTag: String = "mcp-account-request-oauth-waiting"
internal const val ThreadActionCardMcpAccountRequestOAuthOpenTag: String = "mcp-account-request-oauth-open"
internal const val ThreadActionCardMcpAccountRequestOAuthCancelTag: String = "mcp-account-request-oauth-cancel"
internal const val ThreadActionCardMcpAccountRequestConfirmSheetTag: String = "mcp-account-request-confirm-sheet"
internal const val ThreadActionCardMcpAccountRequestConfirmBodyTag: String = "mcp-account-request-confirm-body"
internal const val ThreadActionCardMcpAccountRequestConfirmErrorTag: String = "mcp-account-request-confirm-error"

internal fun threadActionCardMcpAccountRequestAccountTag(connectionId: String): String =
    "mcp-account-request-account-$connectionId"

/** Names extracted from the served `action-card.v1` spec of an addressed MCP account-request card. */
internal data class McpAccountRequestServedNames(
    val agent: String? = null,
    val app: String? = null,
    val person: String? = null,
)

/**
 * Extracts the server-provided fallback Agent name (title's `agent` ref), App name (title's `app`
 * text param), and asked person's fallback name (the `actionCard.mcpAccountRequest.askedOf` line's
 * `person` ref), mirroring web `servedNames()` (`slock#17657`).
 */
internal fun mcpAccountRequestServedNames(card: ActionCardSpecCard): McpAccountRequestServedNames {
    val titleParams = card.title.params.orEmpty()
    val agent = (titleParams["agent"] as? ActionCardSpecMsgParam.Entity)?.ref?.fallback?.trim()?.takeIf { it.isNotEmpty() }
    val app = (titleParams["app"] as? ActionCardSpecMsgParam.Text)?.value?.trim()?.takeIf { it.isNotEmpty() }
    val askedOfMsg =
        card.spec.elements.values.firstNotNullOfOrNull { node ->
            val text = (node as? ActionCardSpecDisplayElement.Text)?.text as? ActionCardSpecContent.Message
            text?.msg?.takeIf { it.key == ACTION_CARD_MCP_ACCOUNT_REQUEST_ASKED_OF_KEY }
        }
    val person =
        (askedOfMsg?.params?.get("person") as? ActionCardSpecMsgParam.Entity)?.ref?.fallback?.trim()?.takeIf { it.isNotEmpty() }
    return McpAccountRequestServedNames(agent = agent, app = app, person = person)
}

/** Local answer known to the addressee: from their own press here, or read back via `GET`. */
private sealed interface McpAccountRequestLocalAnswer {
    data class Granted(val account: McpAccountRequestAccount?) : McpAccountRequestLocalAnswer

    data class Declined(val stopAsking: Boolean) : McpAccountRequestLocalAnswer
}

private enum class McpAccountRequestBusyAction {
    Use,
    Decline,
}

private data class McpAccountRequestOAuthSession(
    val attemptId: String,
    val authorizationUrl: String,
)

private sealed interface McpAccountRequestDisplayError {
    val traceId: String?

    data class AppDisabled(val appName: String, override val traceId: String? = null) : McpAccountRequestDisplayError

    data class FromError(val error: ScreenError) : McpAccountRequestDisplayError {
        override val traceId: String? get() = error.traceId
    }

    data class FromPermission(val serverMessage: String?, override val traceId: String?) : McpAccountRequestDisplayError

    data object SignInFailed : McpAccountRequestDisplayError {
        override val traceId: String? get() = null
    }

    data object SignInExpired : McpAccountRequestDisplayError {
        override val traceId: String? get() = null
    }

    data object Generic : McpAccountRequestDisplayError {
        override val traceId: String? get() = null
    }
}

/**
 * Frame overrides produced by [rememberMcpAccountRequestCardState] for an addressed
 * `integration:connect_mcp` card (`#wg-apps-ux:#46`, design `acct-10`, parity with web
 * `mcpAccountRequestCard.tsx`). Null for every other card.
 */
internal data class McpAccountRequestCardState(
    val titleOverride: String?,
    val answered: Boolean,
    val expired: Boolean,
    val statusLabelOverride: String?,
    val statusToneOverride: RaftMessageActionCardStatusTone?,
    val descriptionOverride: RaftActionCardDescriptionOverride?,
    val footer: (@Composable () -> Unit)?,
)

/**
 * Resolves the addressee / non-addressee state, private `GET` readback, and action footer for an
 * addressed `integration:connect_mcp` account-request card. Inert (returns `null`) on every other
 * card.
 */
@Composable
internal fun rememberMcpAccountRequestCardState(
    messageId: String,
    card: ThreadActionCard,
    spec: ActionCardSpecCard,
    viewerUserId: String?,
    viewerServerId: String?,
    canOperate: Boolean,
    executedTimeLabel: String?,
    nowMillis: Long,
    host: ThreadMcpConnectCardHost?,
    submitScope: CoroutineScope?,
    onOpenInWeb: () -> Unit,
    onShowToast: (String) -> Unit,
    mcpAccountModelEnabled: Boolean = false,
): McpAccountRequestCardState? {
    // Under mcp_account_model the card's legacy writes are retired and it falls through to McpModelCardSeam (`slock#18150`).
    if (mcpAccountModelEnabled || !card.isMcpAccountRequestAction) return null

    val names = LocalThreadActionCardNames.current
    val scope = rememberCoroutineScope()
    val currentCard by rememberUpdatedState(card)
    val currentHost by rememberUpdatedState(host)
    val currentOnShowToast by rememberUpdatedState(onShowToast)

    val sourceReadOnly =
        card.sourceServerId != null &&
            viewerServerId != null &&
            card.sourceServerId != viewerServerId
    val viewerIsAsked = card.mcpAccountRequestAsksViewer(viewerUserId)
    val isAddressee = viewerIsAsked && !sourceReadOnly

    var view by remember(messageId) { mutableStateOf<McpAccountRequestView?>(null) }
    var notMine by remember(messageId) { mutableStateOf(false) }
    var pressedAnswer by remember(messageId) { mutableStateOf<McpAccountRequestLocalAnswer?>(null) }
    var expiredByServer by remember(messageId) { mutableStateOf(false) }
    var stopping by remember(messageId) { mutableStateOf(false) }
    var lastSubject by remember(messageId) { mutableStateOf<McpAccountRequestSubject?>(null) }
    var readSeq by remember(messageId) { mutableIntStateOf(0) }
    var pendingToastError by remember(messageId) { mutableStateOf<McpAccountRequestDisplayError?>(null) }

    pendingToastError?.let { toastErr ->
        val toastText = mcpAccountRequestErrorMessage(toastErr)
        LaunchedEffect(toastErr, toastText) {
            currentOnShowToast(toastText)
            pendingToastError = null
        }
    }

    suspend fun readRequest(): McpAccountRequestView? {
        val activeHost = currentHost ?: return null
        val seq = ++readSeq
        return when (val result = activeHost.getAccountRequest(messageId, currentCard.sourceServerId)) {
            is McpAccountRequestCallResult.Success -> {
                if (seq == readSeq) {
                    lastSubject = result.value.subject
                    view = result.value
                }
                result.value
            }
            McpAccountRequestCallResult.NotAddressee -> {
                if (seq == readSeq) notMine = true
                null
            }
            else -> null
        }
    }

    // Only the person asked reads `GET /mcp/account-requests/:messageId`; re-read when card state changes.
    LaunchedEffect(isAddressee, messageId, card.state, host) {
        if (isAddressee && host != null) {
            readRequest()
        }
    }

    val viewAnswer: McpAccountRequestLocalAnswer? =
        when (view?.myAnswer) {
            McpAccountRequestAnswerKind.Granted -> McpAccountRequestLocalAnswer.Granted(view?.account)
            McpAccountRequestAnswerKind.Declined -> McpAccountRequestLocalAnswer.Declined(view?.stopAsking == true)
            null -> null
        }
    // Server's record wins once loaded; local "stop asking" sticks until a subsequent read confirms it.
    val answer: McpAccountRequestLocalAnswer? =
        when {
            viewAnswer != null &&
                viewAnswer is McpAccountRequestLocalAnswer.Declined &&
                pressedAnswer is McpAccountRequestLocalAnswer.Declined -> {
                val localDeclined = pressedAnswer as McpAccountRequestLocalAnswer.Declined
                McpAccountRequestLocalAnswer.Declined(stopAsking = viewAnswer.stopAsking || localDeclined.stopAsking)
            }
            viewAnswer != null -> viewAnswer
            else -> pressedAnswer
        }

    val answered = card.isExecuted || answer != null
    val pastDeadline = card.expiresAtEpochMillis()?.let { nowMillis > it } == true
    val expired = !answered && (card.isExpired || (card.isPrepared && (pastDeadline || expiredByServer)))

    val served = remember(spec) { mcpAccountRequestServedNames(spec) }
    val personName =
        card.questionAddresseeUserId?.let { names.name(ThreadActionCardEntityKind.Human, it) }?.takeIf { it.isNotBlank() }
            ?: card.questionAddresseeHandle?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: served.person
    val agentName =
        card.agentId?.let { names.name(ThreadActionCardEntityKind.Agent, it) }?.takeIf { it.isNotBlank() }
            ?: card.agentName?.takeIf { it.isNotBlank() }
            ?: view?.subject?.agent?.name?.takeIf { it.isNotBlank() }
            ?: served.agent
            ?: stringResource(Res.string.thread_agent_typing_agent_fallback)

    val titleOverride =
        when {
            viewerIsAsked || personName == null -> null
            served.app != null ->
                stringResource(Res.string.thread_action_card_mcp_account_request_title_others, agentName, personName, served.app)
            else ->
                stringResource(Res.string.thread_action_card_mcp_account_request_title_others_no_app, agentName, personName)
        }

    suspend fun handleRefusal(failure: McpAccountRequestCallResult<*>): McpAccountRequestDisplayError? =
        when (failure) {
            is McpAccountRequestCallResult.Success -> null
            McpAccountRequestCallResult.Expired -> {
                expiredByServer = true
                null
            }
            McpAccountRequestCallResult.NotAddressee -> {
                notMine = true
                null
            }
            is McpAccountRequestCallResult.Conflict -> {
                val again = readRequest()
                if (again?.myAnswer != null) {
                    null
                } else {
                    val subject = again?.subject ?: lastSubject
                    if (failure.serverCode.equals(MCP_ACCOUNT_REQUEST_APP_DISABLED_CODE, ignoreCase = true) && subject != null) {
                        McpAccountRequestDisplayError.AppDisabled(subject.app.name, failure.error.traceId)
                    } else {
                        McpAccountRequestDisplayError.FromError(failure.error)
                    }
                }
            }
            is McpAccountRequestCallResult.NoPermission ->
                McpAccountRequestDisplayError.FromPermission(failure.blocker.serverMessage, failure.blocker.traceId)
            is McpAccountRequestCallResult.Error -> McpAccountRequestDisplayError.FromError(failure.error)
        }

    fun recordPressed(pressedNow: McpAccountRequestLocalAnswer, subject: McpAccountRequestSubject? = null) {
        if (subject != null) lastSubject = subject
        pressedAnswer = pressedNow
        scope.launch { readRequest() }
    }

    fun triggerStopAsking() {
        val activeHost = currentHost ?: return
        if (stopping) return
        stopping = true
        scope.launch {
            try {
                when (val result = activeHost.declineAccountRequest(messageId, stopAsking = true, sourceServerId = currentCard.sourceServerId)) {
                    is McpAccountRequestCallResult.Success ->
                        recordPressed(McpAccountRequestLocalAnswer.Declined(stopAsking = true))
                    else -> {
                        val err = handleRefusal(result)
                        if (err != null) pendingToastError = err
                    }
                }
            } finally {
                stopping = false
            }
        }
    }

    val descriptionOverride: RaftActionCardDescriptionOverride? =
        when {
            expired -> {
                val expiredText = stringResource(Res.string.thread_action_card_mcp_account_request_expired)
                RaftActionCardDescriptionOverride.Custom {
                    RaftMessageActionCardHeaderDescription(expiredText)
                }
            }
            answered && isAddressee && answer != null -> {
                when (answer) {
                    is McpAccountRequestLocalAnswer.Granted -> {
                        val accountLabel =
                            answer.account?.label?.trim()?.takeIf { it.isNotEmpty() }
                                ?: answer.account?.name?.trim()?.takeIf { it.isNotEmpty() }
                        val grantedText =
                            if (accountLabel != null) {
                                stringResource(Res.string.thread_action_card_mcp_account_request_granted, agentName, accountLabel)
                            } else {
                                stringResource(Res.string.thread_action_card_mcp_account_request_granted_no_account, agentName)
                            }
                        RaftActionCardDescriptionOverride.Custom {
                            RaftMessageActionCardHeaderDescription(grantedText)
                        }
                    }
                    is McpAccountRequestLocalAnswer.Declined -> {
                        when {
                            answer.stopAsking -> {
                                val text = stringResource(Res.string.thread_action_card_mcp_account_request_skipped_stop_asking)
                                RaftActionCardDescriptionOverride.Custom {
                                    RaftMessageActionCardHeaderDescription(text)
                                }
                            }
                            pastDeadline || expiredByServer -> {
                                val text = stringResource(Res.string.thread_action_card_mcp_account_request_skipped_short)
                                RaftActionCardDescriptionOverride.Custom {
                                    RaftMessageActionCardHeaderDescription(text)
                                }
                            }
                            else -> {
                                val skippedShort = stringResource(Res.string.thread_action_card_mcp_account_request_skipped_short)
                                val linkLabel = stringResource(Res.string.thread_action_card_mcp_account_request_dont_ask_again)
                                val stopDisabled = stopping || host == null
                                RaftActionCardDescriptionOverride.Custom {
                                    RaftText(
                                        text =
                                            buildAnnotatedString {
                                                append(skippedShort)
                                                append(" · ")
                                                appendRaftTextLink(
                                                    text = linkLabel,
                                                    onClick = ::triggerStopAsking,
                                                    variant = RaftTextLinkVariant.Strong,
                                                    enabled = !stopDisabled,
                                                )
                                            },
                                        style = RaftTheme.typography.footnote,
                                        color = RaftTheme.colors.foregroundMuted,
                                        modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestStopAskingTag),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            answered -> {
                val who = card.executedByUserName?.takeIf { it.isNotBlank() }
                if (who != null) {
                    val answeredBy = stringResource(Res.string.activity_to_answer_ended_answered_by, who)
                    val committedBy = ActionCardCommittedByLine(answeredBy, who, executedTimeLabel?.takeIf { it.isNotBlank() })
                    RaftActionCardDescriptionOverride.Custom {
                        // Never draw a green check: the channel does not know whether the addressee granted or skipped.
                        RaftMessageActionCardHeaderDescription(committedBy.annotated(), check = false)
                    }
                } else {
                    RaftActionCardDescriptionOverride.None
                }
            }
            else -> null
        }

    val openForAddressee =
        isAddressee &&
            canOperate &&
            !notMine &&
            !answered &&
            !expired &&
            card.isPrepared

    val footer: (@Composable () -> Unit)? =
        if (openForAddressee) {
            {
                if (host == null) {
                    RaftMessageActionCardActions {
                        RaftButton(
                            text = stringResource(Res.string.thread_action_card_open_on_web),
                            onClick = onOpenInWeb,
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            modifier = Modifier.testTag(ThreadActionCardMcpConnectOpenWebTag),
                        )
                    }
                } else {
                    McpAccountRequestActions(
                        messageId = messageId,
                        card = card,
                        agentName = agentName,
                        host = host,
                        submitScope = submitScope,
                        onRead = ::readRequest,
                        onRefused = ::handleRefusal,
                        onAnswered = ::recordPressed,
                        onOpenInWeb = onOpenInWeb,
                    )
                }
            }
        } else {
            null
        }

    return McpAccountRequestCardState(
        titleOverride = titleOverride,
        answered = answered,
        expired = expired,
        statusLabelOverride = if (answered) stringResource(Res.string.thread_action_card_mcp_account_request_status_answered) else null,
        statusToneOverride = if (answered) RaftMessageActionCardStatusTone.Neutral else null,
        descriptionOverride = descriptionOverride,
        footer = footer,
    )
}

@Composable
private fun McpAccountRequestActions(
    messageId: String,
    card: ThreadActionCard,
    agentName: String,
    host: ThreadMcpConnectCardHost,
    submitScope: CoroutineScope?,
    onRead: suspend () -> McpAccountRequestView?,
    onRefused: suspend (McpAccountRequestCallResult<*>) -> McpAccountRequestDisplayError?,
    onAnswered: (McpAccountRequestLocalAnswer, McpAccountRequestSubject?) -> Unit,
    onOpenInWeb: () -> Unit,
) {
    val cardScope = rememberCoroutineScope()
    val effectiveDeclineScope = submitScope ?: cardScope
    val currentCard by rememberUpdatedState(card)
    val currentHost by rememberUpdatedState(host)
    val currentOnRead by rememberUpdatedState(onRead)
    val currentOnRefused by rememberUpdatedState(onRefused)
    val currentOnAnswered by rememberUpdatedState(onAnswered)
    val currentOnOpenInWeb by rememberUpdatedState(onOpenInWeb)

    var busy by remember(messageId) { mutableStateOf<McpAccountRequestBusyAction?>(null) }
    var actionError by remember(messageId) { mutableStateOf<McpAccountRequestDisplayError?>(null) }
    /** Why the last press gave nothing (`not_given`, `slock#18160`): neutral note, cleared on next press. */
    var notGivenReason by remember(messageId) { mutableStateOf<String?>(null) }
    var confirmState by remember(messageId) { mutableStateOf<McpAccountRequestUseOutcome.Confirm?>(null) }
    var pickedConnectionId by remember(messageId) { mutableStateOf<String?>(null) }
    var confirmSubmitting by remember(messageId) { mutableStateOf(false) }
    var confirmError by remember(messageId) { mutableStateOf<McpAccountRequestDisplayError?>(null) }
    var waitingSession by remember(messageId) { mutableStateOf<McpAccountRequestOAuthSession?>(null) }
    var startingOAuth by remember(messageId) { mutableStateOf(false) }

    // Poll OAuth sign-in attempt while waiting; cancelled automatically on scroll-away or answer.
    LaunchedEffect(waitingSession) {
        val session = waitingSession ?: return@LaunchedEffect
        var elapsed = 0L
        while (elapsed <= currentHost.pollTimeoutMillis) {
            when (val polled = currentHost.pollOAuthAttempt(session.attemptId, currentCard.sourceServerId)) {
                is DataResult.Content -> {
                    when (polled.data.status) {
                        McpOAuthAttemptStatus.Connected -> {
                            waitingSession = null
                            actionError = null
                            // Callback recorded the grant on the card: read back to obtain the account name.
                            currentOnRead()
                            return@LaunchedEffect
                        }
                        McpOAuthAttemptStatus.Expired -> {
                            waitingSession = null
                            actionError = McpAccountRequestDisplayError.SignInExpired
                            return@LaunchedEffect
                        }
                        McpOAuthAttemptStatus.Failed -> {
                            waitingSession = null
                            actionError = McpAccountRequestDisplayError.SignInFailed
                            return@LaunchedEffect
                        }
                        McpOAuthAttemptStatus.Pending -> Unit
                    }
                }
                is DataResult.Error -> {
                    if (!polled.error.retryable) {
                        waitingSession = null
                        actionError = McpAccountRequestDisplayError.SignInFailed
                        return@LaunchedEffect
                    }
                }
                is DataResult.NoPermission -> {
                    waitingSession = null
                    actionError = McpAccountRequestDisplayError.FromPermission(polled.blocker.serverMessage, polled.blocker.traceId)
                    return@LaunchedEffect
                }
                is DataResult.Empty -> Unit
            }
            val step = currentHost.pollIntervalMillis.coerceAtLeast(1L)
            delay(step)
            elapsed += step
        }
        waitingSession = null
        actionError = McpAccountRequestDisplayError.SignInExpired
    }

    suspend fun startSignIn(subject: McpAccountRequestSubject) {
        if (!currentHost.supportsNativeOAuthStart) {
            // Mobile Ktor -> external system browser cannot share the HttpOnly OAuth callback cookie.
            currentOnOpenInWeb()
            return
        }
        startingOAuth = true
        try {
            when (
                val started =
                    currentHost.startNewOAuth(
                        messageId = messageId,
                        card = currentCard,
                        appId = subject.app.id,
                        agentId = subject.agent.id,
                        kind = McpAccountKind.Personal,
                        connectionName = subject.app.name,
                    )
            ) {
                is DataResult.Content -> {
                    waitingSession =
                        McpAccountRequestOAuthSession(
                            attemptId = started.data.attemptId,
                            authorizationUrl = started.data.authorizationUrl,
                        )
                    currentHost.openAuthorizationUrl(started.data.authorizationUrl)
                }
                is DataResult.Error -> {
                    val mapped: McpAccountRequestCallResult<Nothing> =
                        when (started.error.code) {
                            "http_410" -> McpAccountRequestCallResult.Expired
                            "http_404" -> McpAccountRequestCallResult.NotAddressee
                            "http_409" -> McpAccountRequestCallResult.Conflict(started.error.serverCode, started.error)
                            else -> McpAccountRequestCallResult.Error(started.error)
                        }
                    val err = currentOnRefused(mapped)
                    if (err != null) actionError = err
                }
                is DataResult.NoPermission ->
                    actionError = McpAccountRequestDisplayError.FromPermission(started.blocker.serverMessage, started.blocker.traceId)
                is DataResult.Empty -> actionError = McpAccountRequestDisplayError.Generic
            }
        } finally {
            startingOAuth = false
        }
    }

    // Not now waits QUESTION_SUBMIT_UNDO_MS (1.5 s) with "Skipped · Undo"; flushes on ON_STOP or dispose.
    val sendNotNow: () -> Unit = {
        actionError = null
        busy = McpAccountRequestBusyAction.Decline
        effectiveDeclineScope.launch {
            try {
                when (val result = currentHost.declineAccountRequest(messageId, stopAsking = false, sourceServerId = currentCard.sourceServerId)) {
                    is McpAccountRequestCallResult.Success ->
                        currentOnAnswered(McpAccountRequestLocalAnswer.Declined(stopAsking = false), null)
                    else -> {
                        val err = currentOnRefused(result)
                        if (err != null) actionError = err
                    }
                }
            } finally {
                busy = null
            }
        }
    }
    val notNowUndoable = remember(messageId) { QuestionUndoableSubmit<Unit>(cardScope) { sendNotNow() } }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(notNowUndoable, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) notNowUndoable.flush() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            notNowUndoable.flush()
        }
    }

    // Use my account fires immediately with no Undo wait (Kirby, `#wg-apps-ux:#52`).
    fun onUseMyAccount() {
        if (busy != null || waitingSession != null || startingOAuth) return
        actionError = null
        notGivenReason = null
        busy = McpAccountRequestBusyAction.Use
        cardScope.launch {
            try {
                when (val result = currentHost.useAccountRequest(messageId, sourceServerId = currentCard.sourceServerId)) {
                    is McpAccountRequestCallResult.Success -> {
                        when (val outcome = result.value) {
                            is McpAccountRequestUseOutcome.Granted ->
                                currentOnAnswered(McpAccountRequestLocalAnswer.Granted(outcome.account), outcome.subject)
                            is McpAccountRequestUseOutcome.NotGiven ->
                                notGivenReason = outcome.reason
                            is McpAccountRequestUseOutcome.Confirm -> {
                                pickedConnectionId = outcome.accounts.singleOrNull()?.connectionId
                                confirmError = null
                                confirmState = outcome
                            }
                            is McpAccountRequestUseOutcome.SignIn -> startSignIn(outcome.subject)
                        }
                    }
                    else -> {
                        val err = currentOnRefused(result)
                        if (err != null) actionError = err
                    }
                }
            } finally {
                busy = null
            }
        }
    }

    fun onConfirmSubmit() {
        val activeConfirm = confirmState ?: return
        if (confirmSubmitting) return
        if (activeConfirm.accounts.isNotEmpty() && pickedConnectionId == null) return
        confirmError = null
        confirmSubmitting = true
        cardScope.launch {
            try {
                if (activeConfirm.accounts.isEmpty()) {
                    when (val result = currentHost.useAccountRequest(messageId, confirmed = true, sourceServerId = currentCard.sourceServerId)) {
                        is McpAccountRequestCallResult.Success -> {
                            when (val outcome = result.value) {
                                is McpAccountRequestUseOutcome.SignIn -> {
                                    confirmState = null
                                    startSignIn(outcome.subject)
                                }
                                is McpAccountRequestUseOutcome.NotGiven -> {
                                    confirmState = null
                                    notGivenReason = outcome.reason
                                }
                                else -> confirmError = McpAccountRequestDisplayError.Generic
                            }
                        }
                        else -> {
                            val err = currentOnRefused(result)
                            if (err == null) {
                                confirmState = null
                            } else {
                                confirmError = err
                            }
                        }
                    }
                } else {
                    val chosenId = pickedConnectionId ?: return@launch
                    when (val result = currentHost.useAccountRequest(messageId, connectionId = chosenId, sourceServerId = currentCard.sourceServerId)) {
                        is McpAccountRequestCallResult.Success -> {
                            when (val outcome = result.value) {
                                is McpAccountRequestUseOutcome.Granted -> {
                                    confirmState = null
                                    currentOnAnswered(McpAccountRequestLocalAnswer.Granted(outcome.account), outcome.subject)
                                }
                                is McpAccountRequestUseOutcome.NotGiven -> {
                                    confirmState = null
                                    notGivenReason = outcome.reason
                                }
                                else -> confirmError = McpAccountRequestDisplayError.Generic
                            }
                        }
                        else -> {
                            val err = currentOnRefused(result)
                            if (err == null) {
                                confirmState = null
                            } else {
                                confirmError = err
                            }
                        }
                    }
                }
            } finally {
                confirmSubmitting = false
            }
        }
    }

    val signingIn = waitingSession != null || startingOAuth
    val workingLabel = stringResource(Res.string.thread_action_card_busy_working)

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        actionError?.let { err ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RaftBanner(
                    description = mcpAccountRequestErrorMessage(err),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestErrorTag),
                )
                RaftTraceIdNote(err.traceId)
            }
        }
        RaftText(
            text = stringResource(Res.string.thread_action_card_mcp_account_request_line, agentName),
            style = RaftTheme.typography.callout,
            color = RaftTheme.colors.foregroundMuted,
            modifier = Modifier.fillMaxWidth().testTag(ThreadActionCardMcpAccountRequestLineTag),
        )
        waitingSession?.let { activeWaiting ->
            RaftBanner(
                description = stringResource(Res.string.thread_action_card_mcp_oauth_waiting),
                status = RaftBannerStatus.Info,
                size = RaftBannerSize.Sm,
                pending = true,
                modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestOAuthWaitingTag),
                action = {
                    RaftButton(
                        text = stringResource(Res.string.thread_action_card_mcp_oauth_cancel_sign_in),
                        onClick = {
                            waitingSession = null
                            actionError = null
                        },
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Md,
                        modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestOAuthCancelTag),
                    )
                    RaftButton(
                        text = stringResource(Res.string.thread_action_card_mcp_oauth_open_sign_in_page),
                        onClick = { currentHost.openAuthorizationUrl(activeWaiting.authorizationUrl) },
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                        modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestOAuthOpenTag),
                    )
                },
            )
        }
        val notGivenNote =
            notGivenReason
                ?.takeUnless { notNowUndoable.waiting }
                ?.let { reason -> mcpAccountRequestNotGivenMessage(reason = reason, agentName = agentName) }
        RaftMessageActionCardActions(
            note = notGivenNote,
            noteModifier = Modifier.testTag(ThreadActionCardMcpAccountRequestNotGivenTag),
        ) {
            if (notNowUndoable.waiting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RaftText(
                        text = stringResource(Res.string.thread_action_card_mcp_account_request_skipped_short),
                        style = RaftTheme.typography.callout,
                        color = RaftTheme.colors.foregroundMuted,
                    )
                    AgentStatusRowActionButton(
                        text = stringResource(Res.string.action_card_question_undo),
                        onClick = { notNowUndoable.undo() },
                        modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestUndoTag),
                    )
                }
            } else {
                RaftButton(
                    text = stringResource(Res.string.thread_action_card_mcp_account_request_not_now),
                    onClick = {
                        actionError = null
                        notGivenReason = null
                        notNowUndoable.start(Unit)
                    },
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Md,
                    enabled = busy == null && !signingIn,
                    loading = busy == McpAccountRequestBusyAction.Decline,
                    loadingLabel = workingLabel,
                    modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestNotNowTag),
                )
                RaftButton(
                    text = stringResource(Res.string.thread_action_card_mcp_account_request_use),
                    onClick = ::onUseMyAccount,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    enabled = busy == null && !signingIn,
                    loading = busy == McpAccountRequestBusyAction.Use,
                    loadingLabel = workingLabel,
                    modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestUseTag),
                )
            }
        }
    }

    confirmState?.let { activeConfirm ->
        McpAccountRequestConfirmSheet(
            confirm = activeConfirm,
            pickedConnectionId = pickedConnectionId,
            submitting = confirmSubmitting,
            error = confirmError,
            onPick = { pickedConnectionId = it },
            onConfirm = ::onConfirmSubmit,
            onDismiss = {
                if (!confirmSubmitting) {
                    confirmState = null
                    confirmError = null
                }
            },
        )
    }
}

@Composable
private fun McpAccountRequestConfirmSheet(
    confirm: McpAccountRequestUseOutcome.Confirm,
    pickedConnectionId: String?,
    submitting: Boolean,
    error: McpAccountRequestDisplayError?,
    onPick: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val unnamed = stringResource(Res.string.thread_action_card_mcp_connection_unnamed)
    val someone = stringResource(Res.string.action_card_person_someone)
    val appName = confirm.subject.app.name
    val agentName = confirm.subject.agent.name
    fun accountTitle(account: McpAccountRequestAccount): String =
        account.label?.trim()?.takeIf { it.isNotEmpty() }
            ?: account.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: unnamed

    val title =
        if (confirm.subject.agentIsYours) {
            stringResource(Res.string.thread_action_card_mcp_account_request_confirm_choose_title, agentName)
        } else {
            stringResource(Res.string.thread_action_card_mcp_account_request_confirm_title, agentName, appName)
        }
    val commitLabel =
        if (confirm.accounts.isEmpty()) {
            stringResource(Res.string.thread_action_card_mcp_accounts_sign_in, appName)
        } else {
            stringResource(Res.string.thread_action_card_mcp_account_request_use)
        }

    RaftDesignSystemTheme {
        RaftDialogSheet(
            onDismissRequest = onDismiss,
            title = title,
            commitLabel = commitLabel,
            onCommit = onConfirm,
            modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestConfirmSheetTag),
            commitEnabled = !submitting && (confirm.accounts.isEmpty() || pickedConnectionId != null),
            commitLoading = submitting,
            commitVariant = RaftButtonVariant.Primary,
            closeLabel = stringResource(Res.string.common_close),
            cancelLabel = stringResource(Res.string.common_cancel),
            closeEnabled = !submitting,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                        .testTag(ThreadActionCardMcpAccountRequestConfirmBodyTag),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!confirm.subject.agentIsYours) {
                    val ownerLine =
                        confirm.subject.agentOwner?.let { owner ->
                            val ownerName = owner.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: someone
                            stringResource(Res.string.thread_action_card_mcp_account_request_confirm_owner, agentName, ownerName)
                        } ?: stringResource(Res.string.thread_action_card_mcp_account_request_confirm_no_owner)
                    RaftText(
                        text = ownerLine,
                        style = RaftTheme.typography.callout,
                        color = RaftTheme.colors.foreground,
                    )
                }
                when {
                    confirm.accounts.size > 1 -> {
                        RaftRadioGroup(Modifier.fillMaxWidth()) {
                            for (account in confirm.accounts) {
                                RaftRadioRow(
                                    label = accountTitle(account),
                                    selected = pickedConnectionId == account.connectionId,
                                    enabled = !submitting,
                                    onClick = { onPick(account.connectionId) },
                                    modifier = Modifier.testTag(threadActionCardMcpAccountRequestAccountTag(account.connectionId)),
                                )
                            }
                        }
                    }
                    confirm.accounts.size == 1 -> {
                        RaftText(
                            text =
                                stringResource(
                                    Res.string.thread_action_card_mcp_account_request_confirm_account,
                                    accountTitle(confirm.accounts[0]),
                                ),
                            style = RaftTheme.typography.callout,
                            color = RaftTheme.colors.foreground,
                        )
                    }
                }
                if (confirm.toolCount > 0) {
                    val toolsLine =
                        if (confirm.toolCount == 1) {
                            stringResource(Res.string.thread_action_card_mcp_account_request_confirm_tools_one, confirm.toolCount, appName)
                        } else {
                            stringResource(Res.string.thread_action_card_mcp_account_request_confirm_tools_other, confirm.toolCount, appName)
                        }
                    RaftText(
                        text = toolsLine,
                        style = RaftTheme.typography.callout,
                        color = RaftTheme.colors.foreground,
                    )
                }
                RaftText(
                    text = stringResource(Res.string.thread_action_card_mcp_account_request_confirm_take_back),
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                )
                error?.let { err ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RaftBanner(
                            description = mcpAccountRequestErrorMessage(err),
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Sm,
                            modifier = Modifier.testTag(ThreadActionCardMcpAccountRequestConfirmErrorTag),
                        )
                        RaftTraceIdNote(err.traceId)
                    }
                }
            }
        }
    }
}

@Composable
private fun mcpAccountRequestNotGivenMessage(
    reason: String,
    agentName: String,
): String =
    when (McpAccountRequestNotGivenReason.fromWire(reason)) {
        McpAccountRequestNotGivenReason.UsesAnotherPersonalAccount ->
            stringResource(Res.string.thread_action_card_mcp_account_request_not_given_uses_another_personal, agentName)
        McpAccountRequestNotGivenReason.AppOffForAgent ->
            stringResource(Res.string.thread_action_card_mcp_account_request_not_given_app_off_for_agent, agentName)
        McpAccountRequestNotGivenReason.ExcludedByAdmin ->
            stringResource(Res.string.thread_action_card_mcp_account_request_not_given_excluded_by_admin, agentName)
        null ->
            stringResource(Res.string.thread_action_card_mcp_account_request_not_given_other, agentName)
    }

@Composable
private fun mcpAccountRequestErrorMessage(error: McpAccountRequestDisplayError): String =
    when (error) {
        is McpAccountRequestDisplayError.AppDisabled ->
            stringResource(Res.string.thread_action_card_mcp_account_request_app_disabled, error.appName)
        is McpAccountRequestDisplayError.FromError -> mcpScreenErrorMessage(error.error)
        is McpAccountRequestDisplayError.FromPermission ->
            error.serverMessage?.takeIf { it.isNotBlank() }
                ?: stringResource(Res.string.thread_action_card_mcp_error_forbidden)
        McpAccountRequestDisplayError.SignInFailed ->
            stringResource(Res.string.thread_action_card_mcp_oauth_sign_in_failed)
        McpAccountRequestDisplayError.SignInExpired ->
            stringResource(Res.string.thread_action_card_mcp_oauth_sign_in_expired)
        McpAccountRequestDisplayError.Generic ->
            stringResource(Res.string.thread_action_card_mcp_error_generic)
    }
