package build.raft.app.thread

import build.raft.app.shell.rememberRaftAppLinkCardLeavesRaft
import build.raft.app.resources.*
import build.raft.app.isSafeOAuthReturnUrl
import build.raft.app.MemberDetailIdentity
import build.raft.app.model.MemberId
import build.raft.app.agentLoungeTitleNow
import build.raft.app.model.MemberKind
import build.raft.app.model.avatarWireValueForRenderedAvatar
import build.raft.app.model.ServerId
import build.raft.app.settings.RaftUpgradeGate
import build.raft.app.settings.settingsBillingOffersUpgrade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import build.raft.app.ACTION_CARD_QUESTION_ANSWER_LINE_KEYS
import build.raft.app.RaftCardTree
import build.raft.app.RaftCardTreeContext
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.actionCardAnswerMsgText
import build.raft.app.actionCardMsgPlain
import build.raft.app.actionCardMsgText
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.app.currentRaftDateTimeContext
import build.raft.app.currentRaftTimeContextProvider
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.format.raftKeepTogether
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecEntityKind
import build.raft.app.data.ActionCardSpecEntityRef
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ThreadActionCardBlockedReason
import androidx.compose.runtime.LaunchedEffect
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecFieldValue
import build.raft.app.data.ActionCardSpecMsgParam
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.PRO_AGENT_SEAT_BLOCK_SIZE
import build.raft.app.data.jointInviteRateLimitMinutes
import build.raft.app.fill
import build.raft.app.localized
import build.raft.app.members.localized
import build.raft.app.data.QuestionAskActionCardType
import build.raft.app.data.SeatsAddActionCardType
import build.raft.app.data.SeatsAddPurpose
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.isAgentCreateExternalAction
import build.raft.app.data.ThreadActionCardHandledBy
import build.raft.app.data.ThreadActionCardSeatOutcome
import build.raft.app.data.UpgradeCardPastFreeLine
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.expiredAsOf
import build.raft.app.data.expiresAtEpochMillis
import build.raft.app.data.installedAppSetupUrl
import build.raft.app.data.isAgentMigrateAction
import build.raft.app.data.isAgentMigrateBatchAction
import build.raft.app.data.isConnectMcpAction
import build.raft.app.data.isMcpAccountRequestAction
import build.raft.app.data.isPreparedRequestAction
import build.raft.app.data.isInviteExternalAction
import build.raft.app.data.isQuestionCardPastDeadline
import build.raft.app.data.mcpAccountRequestAsksViewer
import build.raft.app.data.upgradeCardPastFreeLine
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberProfile
import build.raft.app.rememberActionCardDisplayLocale
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.RaftMessageActionCardActions
import build.raft.designsystem.components.RaftMessageActionCardStatusTone
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/**
 * What a thread page gives its spec cards (task #39, A4).
 *
 * - [capabilities]: what strip keeps ([build.raft.app.data.raftAppActionCardCapabilities]), cut
 *   per card ([actionCardSpecCapabilitiesFor]).
 * - [state] / [onIntent]: [ThreadActionCardSpecStore]; each card reads only its own
 *   [ThreadActionCardSpecState.slice], so the host does not change when one card runs.
 * - [openInWeb]: dispatches [ThreadActionCardSpecIntent.OpenInWeb] with this message's link.
 * - [isDirectMessageChannel]: whether a channel id is a DM this device knows (a message target's route).
 * - [viewerUserId] / [clientOs]: who may follow a done feedback card to
 *   its ticket ([showsFeedbackTicket], S0.3); [openFeedbackTicket] opens Settings › Feedback on
 *   that ticket (null: the list).
 */
/** Default no-op access evaluator for previews/fixtures that do not wire [evaluateThreadActionCardAccess]. */
internal val DefaultThreadActionCardAccessEvaluator: (ThreadActionCard) -> ThreadActionCardBlockedReason? = { null }

internal data class ThreadActionCardSpecHost(
    val capabilities: List<String> = RAFT_APP_ACTION_CARD_CAPABILITIES,
    val state: StateFlow<ThreadActionCardSpecState> = MutableStateFlow(ThreadActionCardSpecState()),
    val onIntent: (ThreadActionCardSpecIntent) -> Unit = {},
    val openInWeb: (messageId: String) -> Unit = {},
    /** Opens an external URL fallback (or setup URL in test fixtures that do not wire [openInstalledAppSetupUrl]). */
    val openExternalUrl: (String) -> Unit = {},
    /**
     * Opens a completed `integration:install_marketplace_app` card's `setupUrl` through
     * `RaftLinkNavigator.openInstalledAppSetupUrl` (slock #18503). Falls back to [openExternalUrl]
     * when null.
     */
    val openInstalledAppSetupUrl: ((url: String, appName: String?, serverId: String?) -> Unit)? = null,
    val isDirectMessageChannel: (channelId: String) -> Boolean = { false },
    val viewerUserId: String? = null,
    /** Current server's billing plan (`"free"`, `"pro"`, etc.) for auto-marking `plan:upgrade` cards Done. */
    val currentServerPlan: String? = null,
    val clientOs: String = "",
    val openFeedbackTicket: (ticketId: String?) -> Unit = {},
    /** iOS view-only Billing: "View your plan" opens the view-only Plan & Billing page. */
    val openPlan: () -> Unit = {},
    /** Android / Compose Desktop: opens the native [build.raft.app.settings.RaftUpgradeDialog] for a `plan:upgrade` card. */
    val openUpgradeDialog: (messageId: String, card: ThreadActionCard, gate: RaftUpgradeGate) -> Unit = { _, _, _ -> },
    /** Permission evaluation for `agent:migrate` cards (web `actionCardCommon.tsx` `canMigrateAgent`). */
    val evaluateMigrateAgentAccess: (ThreadActionCard) -> AgentMigrateCardAccess? = { null },
    /** Permission evaluation for `channel:invite_external` cards (web `actionCardCommon.tsx` `capabilities.federateChannels`). */
    val evaluateInviteExternalAccess: (ThreadActionCard) -> InviteExternalCardAccess? = { null },
    /** Unified permission/read-only gate evaluation for live action cards (web `useActionCardAccess`). */
    val evaluateCardAccess: (ThreadActionCard) -> ThreadActionCardBlockedReason? = DefaultThreadActionCardAccessEvaluator,
    /** Server feature flag `mcp_account_model`: replaces legacy `integration:connect_mcp` picker with the App's Accounts seam. */
    val mcpAccountModelEnabled: Boolean = false,
    /** Opens the installed App's Accounts detail page from the `mcp_account_model` seam (null opens Apps list). */
    val onOpenMcpAppAccounts: (appId: String?) -> Unit = {},
    /** Collaborator driving `integration:connect_mcp` native account choice. */
    val mcpConnectCardHost: ThreadMcpConnectCardHost? = null,
    /** Thread-scoped coroutine scope for flush-on-leave card actions (e.g. MCP account-request Not now undo flush). */
    val coroutineScope: CoroutineScope? = null,
    /** Shows a transient toast (e.g. settled MCP account-request "Don't ask again" refusal). */
    val onShowToast: (String) -> Unit = {},
    /** Shows a warning toast (e.g. MCP connect partial `notGiven` or shared-account race). */
    val onShowWarningToast: (String) -> Unit = onShowToast,
    /** Viewer's role on the current server (`owner`/`admin`/`member`/`guest`), for `intent.mcp_account_connect` refusals. */
    val viewerServerRole: String? = null,
    /** Looks up a server in the viewer's joined list by id, for cross-server `intent.mcp_account_connect` refusals. */
    val cardServerLookup: (serverId: String) -> ThreadActionCardServerSummary? = { null },
    /** Reads the current server's agent profiles lazily when the MCP Connect / Give dialog opens. */
    val serverAgentsProvider: () -> List<build.raft.app.model.MemberProfile> = { emptyList() },
    /** Opens the native confirm / live-progress dialog for a running `agent:migrate_batch` card (`#wg-mobile-sync:#398`). */
    val onOpenMigrateAgentBatch: (messageId: String, card: ThreadActionCard) -> Unit = { _, _ -> },
    /** Opens the native external agent dialog for an `agent:create_external` card (schemaVersion 13, slock #18640). */
    val onOpenCreateExternalAgent: (messageId: String, card: ThreadActionCard) -> Unit = { _, _ -> },
    /** Asks, then cancels a done `agent:create_external` card's waiting login (schemaVersion 14, slock #18647). */
    val onCancelExternalAgentLogin: (messageId: String, card: ThreadActionCard) -> Unit = { _, _ -> },
    /**
     * Resolves the click action for a withdrawn question card's `handledBy` link (slock #17265):
     * opens the handling message in the card's own thread (`handledBy.inCardThread == true`) or in
     * the card's conversation (`false`), or returns null where no navigation surface is available.
     */
    val resolveHandledByOpen: ((cardMessageId: String, handledBy: ThreadActionCardHandledBy) -> (() -> Unit)?)? = null,
    /** The host's diagnostics log (the bridge log in the app). */
    val log: (String) -> Unit = {},
) {
    /** True when the host supplied a real access evaluator rather than the preview default. */
    val hasCardAccessEvaluator: Boolean
        get() = evaluateCardAccess !== DefaultThreadActionCardAccessEvaluator
}

/**
 * A typed card this app can't run: open its message on the web (environment web URL), and trace
 * which action type it was so the ones that need native support show up in the logs.
 */
internal fun ThreadActionCardSpecHost.openUnsupportedInWeb(messageId: String, actionType: String) {
    log("thread_action_card_open_in_web_unsupported type=$actionType")
    openInWeb(messageId)
}

internal val LocalThreadActionCardSpecHost = compositionLocalOf { ThreadActionCardSpecHost() }

/**
 * The frame's status for a card's `state` (web `ActionCardSpecCard`). A state this build doesn't
 * know is drawn as [RaftActionCardStatus.Ended] (folded, view-only, no changing buttons), matching
 * the protocol's additive-states contract. Draw the card as of the client clock first
 * ([build.raft.app.data.expiredAsOf]) so a prepared card past its `expiresAt` reads Expired.
 */
internal fun ThreadActionCard.actionCardSpecStatus(): RaftActionCardStatus =
    when {
        isExecuted -> RaftActionCardStatus.Executed
        isDeclined -> RaftActionCardStatus.Declined
        isClosed || isUnrunnablePreparedRequest -> RaftActionCardStatus.Closed
        isExpired -> RaftActionCardStatus.Expired
        isHandled -> RaftActionCardStatus.Handled
        isWithdrawn -> RaftActionCardStatus.Withdrawn
        isFrozen -> RaftActionCardStatus.Frozen
        needsReconfirmation -> RaftActionCardStatus.ReconfirmRequired
        isPrepared -> RaftActionCardStatus.Prepared
        else -> RaftActionCardStatus.Ended
    }

/**
 * Every Button that changes the card labelled [label] (web: on a card waiting on Confirm again, the
 * execute is "Confirm again" and reconfirms). Links keep theirs.
 */
internal fun ActionCardSpecCard.withChangingButtonsLabelled(label: ActionCardSpecMsg): ActionCardSpecCard {
    fun relabel(tree: ActionCardSpecTree) =
        tree.copy(
            elements = tree.elements.mapValues { (_, node) ->
                if (node is ActionCardSpecButton && node.action.changesCard) node.copy(label = label) else node
            },
        )
    return copy(spec = relabel(spec))
}

/**
 * Types that keep their own deadline rule (shared `isActionCardExpiryExempt`, slock #13254): a
 * person's request among them keeps its own "No owner answered" line when it expires.
 */
internal val ActionCardExpiryExemptTypes: Set<String> =
    setOf(QuestionAskActionCardType, "agent:approve_call", "assistant:owner_action", SeatsAddActionCardType, "plan:upgrade")

/** Which line an expired card says under its title (web `useExpiredCardLine`, slock #13275). */
internal sealed interface ActionCardExpiredLine {
    /** A person's request with its own deadline (a seat or Pro request): "No owner answered within 7 days". */
    data object PersonRequest : ActionCardExpiredLine

    /** The viewer sent it: "Expired on {date}. Send a new request." */
    data class Own(val date: String) : ActionCardExpiredLine

    /** A person sent it under the 30-day rule and is a member here: "Ask {owner} to send a new request." */
    data class FromPerson(val date: String, val owner: String) : ActionCardExpiredLine

    /** An agent's card, or its sender is no longer known here: "Ask the agent to send a new request." */
    data class FromAgent(val date: String) : ActionCardExpiredLine
}

/**
 * The line for an expired card ([ActionCardExpiredLine]), or null: not expired, a question card
 * (the web has its own ended lines), or no date. [formatDate] writes `expiresAt` as the done line
 * writes its time (null: it can't); [requesterName] is the requester's name from this server's
 * member directory (null when not a member here); [viewerUserId] is the signed-in person.
 */
internal fun ThreadActionCard.actionCardExpiredLine(
    viewerUserId: String?,
    requesterName: String?,
    formatDate: (String) -> String?,
): ActionCardExpiredLine? {
    if (!isExpired || isUnrunnablePreparedRequest || type.equals(QuestionAskActionCardType, ignoreCase = true)) return null
    val requester = requesterUserId
    if (requester != null && ActionCardExpiryExemptTypes.any { it.equals(type, ignoreCase = true) }) return ActionCardExpiredLine.PersonRequest
    val at = expiresAt?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val date = formatDate(at)?.takeIf { it.isNotBlank() } ?: return null
    return when {
        requester != null && requester == viewerUserId?.trim() -> ActionCardExpiredLine.Own(date)
        requester != null && !requesterName.isNullOrBlank() -> ActionCardExpiredLine.FromPerson(date, requesterName)
        else -> ActionCardExpiredLine.FromAgent(date)
    }
}

/**
 * An ended card's line under its title ([actionCardExpiredLine]): the requester by name from the
 * thread's member lookup ([LocalThreadActionCardNames]), the viewer from the spec host, the date
 * in the app's time format (never the raw wire timestamp, nothing without a live time context).
 */
@Composable
internal fun ThreadActionCard.actionCardEndedLine(): String? {
    if (type.equals(QuestionAskActionCardType, ignoreCase = true)) return null
    val names = LocalThreadActionCardNames.current
    val context = currentRaftDateTimeContext(null)
    if (isClosed) {
        val closer =
            closedBy?.userId?.let { names.name(ThreadActionCardEntityKind.Human, it) }?.takeIf { it.isNotBlank() }
                ?: closedBy?.handle?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
                ?: stringResource(Res.string.action_card_question_someone)
        val label =
            if (isInviteExternalAction()) {
                stringResource(Res.string.thread_action_card_invite_external_declined_by, closer)
            } else {
                stringResource(Res.string.thread_action_card_closed_by, closer)
            }
        val at = closedAt?.trim()?.takeIf { it.isNotBlank() }
        val time = at?.let { raw -> context?.formatTimestampLabel(raw)?.takeIf { it != raw } }
        // A narrow line wraps before the name, never between the name and its time (web ActionCardClosedByLine, slock #19003).
        return time?.let { "$label${raftKeepTogether(" · $it")}" } ?: label
    }
    if (isWithdrawn && !isPreparedRequestAction) {
        return stringResource(Res.string.thread_action_card_withdrawn_line)
    }
    if (!isExpired) return null
    val viewerUserId = LocalThreadActionCardSpecHost.current.viewerUserId
    val requesterName = requesterUserId?.let { names.name(ThreadActionCardEntityKind.Human, it) }
    val line =
        actionCardExpiredLine(viewerUserId, requesterName) { at ->
            context?.formatTimestampLabel(at)?.takeIf { it != at }
        } ?: return null
    return when (line) {
        ActionCardExpiredLine.PersonRequest -> stringResource(Res.string.thread_action_card_seats_expired_line)
        is ActionCardExpiredLine.Own -> stringResource(Res.string.thread_action_card_expired_line_own, line.date)
        is ActionCardExpiredLine.FromPerson -> stringResource(Res.string.thread_action_card_expired_line_from_person, line.date, line.owner)
        is ActionCardExpiredLine.FromAgent -> stringResource(Res.string.thread_action_card_expired_line, line.date)
    }
}

/** An app string as a card Msg: the same words in [displayLocale] and as the English fallback. */
internal fun actionCardAppMsg(key: String, text: String, displayLocale: String): ActionCardSpecMsg =
    ActionCardSpecMsg(key = key, text = mapOf("en" to text, displayLocale to text))

@Composable
internal fun threadActionCardSpecErrorText(error: ThreadActionCardSpecError?): String? {
    if (error is ThreadActionCardSpecError.FormInvalid) {
        val locale = rememberActionCardDisplayLocale()
        val combined =
            error.issues
                .map { build.raft.app.data.renderActionCardMsgText(it.message, locale) }
                .filter { it.isNotBlank() }
                .joinToString(" ")
        return combined.takeIf { it.isNotBlank() }
            ?: error.serverMessage?.takeIf { it.isNotBlank() }
            ?: stringResource(Res.string.thread_action_card_execute_failed)
    }
    return threadActionCardSpecErrorDesc(error)?.localized()
}

/** What the frame or a sheet says for [error]: the server's words for a generic refusal, app copy otherwise. */
internal fun threadActionCardSpecErrorDesc(error: ThreadActionCardSpecError?): StringDesc? =
    when (error) {
        null -> null
        ThreadActionCardSpecError.FormRequired -> Res.string.thread_action_card_form_required.desc()
        ThreadActionCardSpecError.CardChanged -> Res.string.thread_action_card_changed.desc()
        ThreadActionCardSpecError.QuestionNotSent -> Res.string.action_card_question_not_sent.desc()
        ThreadActionCardSpecError.InviteExternalUnavailable -> Res.string.thread_action_card_invite_external_unavailable.desc()
        is ThreadActionCardSpecError.FormInvalid -> error.serverMessage?.desc() ?: Res.string.thread_action_card_execute_failed.desc()
        is ThreadActionCardSpecError.Failed -> error.serverMessage?.desc() ?: Res.string.thread_action_card_execute_failed.desc()
        // Web `settings.about.feedbackError.rateLimited` in substance; the minutes as the joint invite's 429.
        is ThreadActionCardSpecError.FeedbackRateLimited ->
            when (val minutes = jointInviteRateLimitMinutes(error.retryAfterSeconds)) {
                null -> Res.string.thread_action_card_feedback_rate_limited_later.desc()
                1 -> Res.string.thread_action_card_feedback_rate_limited_one.desc()
                else -> Res.string.thread_action_card_feedback_rate_limited_other.format(minutes)
            }
    }

/** An entity's name from the thread's lookup; only for the viewer's own server, else the card's fallback. */
internal fun ThreadActionCardNameLookup.actionCardSpecEntityName(ref: ActionCardSpecEntityRef, serverId: String?, viewerServerId: String?): String? {
    if (serverId != null && viewerServerId != null && serverId != viewerServerId) return null
    val kind =
        when (ref.kind) {
            ActionCardSpecEntityKind.User -> ThreadActionCardEntityKind.Human
            ActionCardSpecEntityKind.Agent -> ThreadActionCardEntityKind.Agent
            ActionCardSpecEntityKind.Channel -> ThreadActionCardEntityKind.Channel
            ActionCardSpecEntityKind.Computer -> ThreadActionCardEntityKind.Computer
        }
    return name(kind, ref.id)
}

/**
 * A first-party action card drawn from its spec ([RaftActionCardView]) in a message, with the
 * frame read as the typed card reads it ([ThreadActionCardView]): done with who and when, frozen,
 * Confirm again, view only on another server's card (the same reason), no buttons but links in a
 * read-only thread. [onAction] gets the tapped Button's element id.
 */
@Composable
internal fun ThreadActionCardSpecView(
    messageId: String,
    card: ThreadActionCard,
    spec: ActionCardSpecCard,
    commitEnabled: Boolean,
    typedPending: Boolean,
    executedTimeLabel: String?,
    modifier: Modifier = Modifier,
    /** The message's sender, for a question card: the agent that asks ("Fixer is asking you"). */
    askerName: String? = null,
    /** Opens a person's profile: the name in a waiting card's "Waiting on {name} to answer" (raft-design #1542). */
    onOpenMember: ((MemberDetailIdentity) -> Unit)? = null,
    onAction: (elementId: String) -> Unit,
) {
    val host = LocalThreadActionCardSpecHost.current
    val snapshotStateFlow = host.state as? SnapshotThreadActionCardSpecStateFlow
    val slice =
        if (snapshotStateFlow != null) {
            remember(snapshotStateFlow, messageId) {
                derivedStateOf { snapshotStateFlow.snapshotValue.slice(messageId) }
            }.value
        } else {
            val sliceFlow = remember(host.state, messageId) { host.state.map { it.slice(messageId) }.distinctUntilChanged() }
            sliceFlow.collectAsState(remember(host.state, messageId) { host.state.value.slice(messageId) }).value
        }
    val viewerServerId = LocalThreadViewerServerId.current
    val names = LocalThreadActionCardNames.current
    // A card names a computer only by id (botiverse/slock #14234): ask for this server's computers to name it.
    val namesComputer = remember(spec) { spec.referencesComputer() }
    // Keyed by the card and its server, not the lookup: the lookup is rebuilt on every Home content
    // change, and the store answers repeats (single-flight per server, a "no permission" kept).
    val currentNames by rememberUpdatedState(names)
    LaunchedEffect(namesComputer, viewerServerId) { if (namesComputer) currentNames.ensureComputers() }
    val displayLocale = rememberActionCardDisplayLocale()
    val nowMillis = currentRaftTimeContextProvider?.current?.nowEpochMillis ?: defaultNowMillis()
    val effectiveCard = card.expiredAsOf(nowMillis)
    val questionPastDeadline = effectiveCard.isQuestionCardPastDeadline(nowMillis)
    val currentHost by rememberUpdatedState(host)
    // An ended card's local form drafts and latched inline submit state go (web `EndedCardFormDrafts`).
    LaunchedEffect(messageId, effectiveCard.isExecuted, effectiveCard.hasEnded) {
        if (effectiveCard.isExecuted || effectiveCard.hasEnded) {
            clearActionCardFormDrafts(messageId)
            currentHost.onIntent(ThreadActionCardSpecIntent.CardUpdated(messageId, effectiveCard))
        }
    }
    val pastFree = effectiveCard.upgradeCardPastFreeLine(viewerServerId = viewerServerId, currentServerPlan = host.currentServerPlan)
    val effectiveDone = effectiveCard.isExecuted || pastFree != null
    val continueSetupUrl = effectiveCard.installedAppSetupUrl(::isSafeOAuthReturnUrl)
    val migrateAgentAccess =
        if (!effectiveDone && !effectiveCard.hasEnded && effectiveCard.isAgentMigrateAction()) {
            host.evaluateMigrateAgentAccess(effectiveCard)
        } else {
            null
        }
    val isPreparedRequest = effectiveCard.isPreparedRequestAction
    val isQuestion = effectiveCard.type.equals(QuestionAskActionCardType, ignoreCase = true)
    val isMcpAccountRequest = !host.mcpAccountModelEnabled && effectiveCard.isMcpAccountRequestAction
    val preparedRequestForOther = isPreparedRequest && !effectiveCard.preparedRequestAddressedToViewer(host.viewerUserId)
    val questionForOther = isQuestion && !effectiveCard.questionAsksViewer(host.viewerUserId)
    val mcpAccountRequestForOther = isMcpAccountRequest && !effectiveCard.mcpAccountRequestAsksViewer(host.viewerUserId)
    val inviteExternalAccess =
        if (!effectiveDone && !effectiveCard.hasEnded && effectiveCard.isInviteExternalAction()) {
            host.evaluateInviteExternalAccess(effectiveCard)
        } else {
            null
        }
    val requesterUserId = effectiveCard.requesterUserId
    val isOwnRequest =
        requesterUserId != null &&
            host.viewerUserId != null &&
            requesterUserId.trim().equals(host.viewerUserId.trim(), ignoreCase = true)
    val hostBlockedReason =
        if (!effectiveDone && !effectiveCard.hasEnded) {
            host.evaluateCardAccess(effectiveCard)
        } else {
            null
        }
    val fallbackBlockedReason =
        when {
            effectiveDone || effectiveCard.hasEnded -> null
            hostBlockedReason != null -> null
            !host.hasCardAccessEvaluator && effectiveCard.sourceServerId != null && viewerServerId != null && effectiveCard.sourceServerId != viewerServerId ->
                effectiveCard.targetServerName?.let { stringResource(Res.string.thread_action_card_blocked_target_server, it) }
                    ?: stringResource(Res.string.thread_action_card_blocked_source_workspace)
            migrateAgentAccess != null && !migrateAgentAccess.canMigrate ->
                stringResource(
                    Res.string.thread_action_card_blocked_need_migrate_agents,
                    migrateAgentAccess.agentName ?: stringResource(Res.string.thread_agent_typing_agent_fallback)
                )
            inviteExternalAccess != null && !inviteExternalAccess.canInvite ->
                stringResource(Res.string.thread_action_card_blocked_need_federate_channels)
            else -> null
        }
    // Web `waitingOnName` (botiverse/slock #17527): addressed to someone else (when no higher-priority
    // block applies). The header says the neutral "Waiting", the card's last row "Waiting on {name} to answer"
    // (design B, #proj-raft-ui:#337), and the card stays open.
    val waitingOnName =
        when {
            effectiveDone || effectiveCard.hasEnded -> null
            hostBlockedReason is ThreadActionCardBlockedReason.PreparedRequestWaiting ->
                hostBlockedReason.addresseeName?.takeIf { it.isNotBlank() } ?: effectiveCard.localizedAddresseeName()
            hostBlockedReason is ThreadActionCardBlockedReason.QuestionWaiting ->
                hostBlockedReason.addresseeName?.takeIf { it.isNotBlank() } ?: effectiveCard.localizedAddresseeName()
            hostBlockedReason is ThreadActionCardBlockedReason.McpAccountRequestWaiting ->
                hostBlockedReason.addresseeName?.takeIf { it.isNotBlank() } ?: effectiveCard.localizedAddresseeName()
            hostBlockedReason != null -> null
            fallbackBlockedReason != null -> null
            preparedRequestForOther || questionForOther || mcpAccountRequestForOther -> effectiveCard.localizedAddresseeName()
            else -> null
        }
    val blockedReason =
        when {
            effectiveDone || effectiveCard.hasEnded -> null
            waitingOnName != null -> null
            hostBlockedReason != null -> hostBlockedReason.localizedActionCardBlockedReason(effectiveCard)
            fallbackBlockedReason != null -> fallbackBlockedReason
            isOwnRequest -> stringResource(Res.string.thread_action_card_blocked_own_request)
            else -> null
        }
    val endedLine = if (pastFree != null) null else effectiveCard.actionCardEndedLine()
    val committedBy =
        effectiveCard.executedByUserName?.takeIf { it.isNotBlank() }?.let { who ->
            if (effectiveCard.isInviteExternalAction()) {
                stringResource(Res.string.thread_action_card_invite_external_handled_by, who)
            } else {
                stringResource(Res.string.thread_action_card_committed_by, who)
            }
        }
    val record =
        if (pastFree != null) {
            when (pastFree) {
                UpgradeCardPastFreeLine.Pro -> stringResource(Res.string.action_card_upgrade_done)
                UpgradeCardPastFreeLine.NotFree -> stringResource(Res.string.action_card_upgrade_done_not_free)
            }
        } else {
            committedBy?.let { by -> executedTimeLabel?.let { "$by${raftKeepTogether(" · $it")}" } ?: by } ?: executedTimeLabel
        }
    // Web `CommittedByLine`: the name `font-semibold text-foreground`, the time `font-mono text-mono-meta`.
    val committedByLine =
        if (pastFree == null && committedBy != null) {
            ActionCardCommittedByLine(
                text = committedBy,
                name = effectiveCard.executedByUserName.orEmpty(),
                timeLabel = executedTimeLabel?.takeIf { it.isNotBlank() },
            )
        } else {
            null
        }
    val outcomeLine =
        if (pastFree == null && effectiveCard.isExecuted) {
            threadSeatOutcomeText(card = effectiveCard, viewerUserId = host.viewerUserId)
        } else {
            null
        }
    val reconfirmLabel = stringResource(Res.string.thread_action_card_reconfirm)
    val viewPlanLabel = stringResource(Res.string.settings_billing_view_your_plan)
    val offersUpgrade = settingsBillingOffersUpgrade()
    val rendered =
        remember(spec, effectiveCard.needsReconfirmation, reconfirmLabel, viewPlanLabel, offersUpgrade, displayLocale) {
            val labelled =
                if (effectiveCard.needsReconfirmation) {
                    spec.withChangingButtonsLabelled(actionCardAppMsg("actionCard.reconfirm", reconfirmLabel, displayLocale))
                } else {
                    spec
                }
            // iOS view-only Billing: Add Seats / Upgrade read "View your plan" (threadActionCardSpecPress).
            if (offersUpgrade) labelled else labelled.withUpgradeButtonsLabelled(actionCardAppMsg("planBilling.viewYourPlan", viewPlanLabel, displayLocale))
        }
    // A question card the server placed on the card (`placement: "inline"`, spec §5.9): answered in
    // its body, without its button or its question rows; every other card keeps its sheet.
    val inline = remember(rendered, effectiveCard) { effectiveCard.inlineQuestionForm(rendered) }
    // A question card (redesign 2026-11): C, a button row without a card, or B, a slim card.
    val questionLayout = remember(rendered, effectiveCard) { effectiveCard.questionCardLayout(rendered) }
    val question =
        questionLayout?.let {
            rememberQuestionCardWords(
                messageId = messageId,
                card = effectiveCard,
                spec = rendered,
                askerName = askerName,
                displayLocale = displayLocale,
                record = record,
                headerNamesPerson = waitingOnName != null,
            )
        }
    val singleQuestion = question?.single == true
    // Only the person asked (or anyone, on a card for anyone) may answer; only the named person may decide a request card (RFC 085 §4.2).
    val canOperate =
        commitEnabled &&
            blockedReason == null &&
            waitingOnName == null &&
            !isOwnRequest &&
            (question?.asked ?: true) &&
            !preparedRequestForOther &&
            !mcpAccountRequestForOther
    val accountRequest =
        rememberMcpAccountRequestCardState(
            messageId = messageId,
            card = effectiveCard,
            spec = rendered,
            viewerUserId = host.viewerUserId,
            viewerServerId = viewerServerId,
            canOperate = canOperate,
            executedTimeLabel = executedTimeLabel,
            nowMillis = nowMillis,
            host = host.mcpConnectCardHost,
            submitScope = host.coroutineScope,
            onOpenInWeb = { host.openInWeb(messageId) },
            onShowToast = host.onShowToast,
            mcpAccountModelEnabled = host.mcpAccountModelEnabled,
        )
    val accountConnect =
        rememberMcpAccountConnectCardState(
            messageId = messageId,
            card = effectiveCard,
            spec = rendered,
            viewerServerId = viewerServerId,
            viewerServerRole = host.viewerServerRole,
            mcpAccountModelEnabled = host.mcpAccountModelEnabled,
            cardServerLookup = host.cardServerLookup,
            serverAgentsProvider = host.serverAgentsProvider,
            connectHost = host.mcpConnectCardHost,
            onShowToast = host.onShowToast,
            onShowWarningToast = host.onShowWarningToast,
            onOpenInExternalBrowser = { host.openInWeb(messageId) },
        )
    val isBatchExecuted = effectiveCard.isAgentMigrateBatchAction() && effectiveCard.isExecuted
    val batchRunning = isBatchExecuted && effectiveCard.resultBatchState == "running"
    val batchBlockedReason = if (isBatchExecuted) host.evaluateCardAccess(effectiveCard) else null
    val canOperateBatch =
        isBatchExecuted &&
            commitEnabled &&
            batchBlockedReason == null &&
            !(effectiveCard.sourceServerId != null && viewerServerId != null && effectiveCard.sourceServerId != viewerServerId)
    val canOpenRunningBatch = batchRunning && canOperateBatch
    // SchemaVersion 11: frame draws invite / decline / batch-progress buttons only while the spec has none.
    val specInvites = remember(rendered) { rendered.spec.hasButton { it is ActionCardSpecAction.Open && it.intent == ActionCardSpecIntent.InviteExternal } }
    val specCloses = remember(rendered) { rendered.spec.hasButton { it is ActionCardSpecAction.Close } }
    val specHasAccountConnect =
        remember(rendered) {
            rendered.spec.hasButton { it is ActionCardSpecAction.Open && it.intent == ActionCardSpecIntent.McpAccountConnect }
        }
    val specConnectsAccount = specHasAccountConnect && (!accountConnect.hidden || accountConnect.goneKind != null)
    val resultHasProgress = remember(rendered) { rendered.result?.hasButton { it is ActionCardSpecAction.Open && it.intent == ActionCardSpecIntent.MigrateAgentBatchProgress } == true }
    val hideZeroExternalInviteResult =
        effectiveCard.isInviteExternalAction() &&
            effectiveCard.resultKind == "external-invites" &&
            effectiveCard.resultAddresses == 0
    val stripAddressedButtons = (isPreparedRequest || isQuestion) && !canOperate
    val stripUpgradeAndSeatsButtons = !canOperate
    val stripCloseButtons = !canOperate || slice.closeRefused
    val stripInviteExternalButtons = !canOperate
    val stripBatchProgressButtons = !canOperateBatch
    // Cancel login (schemaVersion 14) is the confirmer's or an owner/admin's: hidden from a viewer
    // known to be neither (the server refuses them anyway); drawn whenever the App can't tell.
    val stripCancelExternalAgentLogin =
        effectiveCard.isAgentCreateExternalAction() &&
            !mayCancelExternalAgentLogin(effectiveCard, host.viewerUserId, host.viewerServerRole)
    val showMcpConnectFooter =
        effectiveCard.isConnectMcpAction() &&
            canOperate &&
            !effectiveCard.isExecuted &&
            !effectiveCard.hasEnded &&
            (!isMcpAccountRequest || effectiveCard.needsReconfirmation || effectiveCard.isFrozen) &&
            !specConnectsAccount
    val stripMcpConnectLines = effectiveCard.isConnectMcpAction()
    val questionReason = remember(rendered, questionLayout) { if (questionLayout != null) rendered.spec.questionReasonContent() else null }
    val shown =
        remember(
            rendered,
            inline,
            questionLayout,
            singleQuestion,
            stripAddressedButtons,
            stripUpgradeAndSeatsButtons,
            stripCloseButtons,
            stripInviteExternalButtons,
            stripBatchProgressButtons,
            stripCancelExternalAgentLogin,
            hideZeroExternalInviteResult,
            pastFree != null,
            stripMcpConnectLines,
            accountConnect.hidden,
            accountConnect.fallsBack,
        ) {
            val body = if (inline == null) rendered.spec else rendered.spec.withoutInlineQuestions(inline)
            val layoutBody = if (questionLayout != null) body.withoutQuestionFrameRows(singleQuestion) else body
            val withoutAddressed = if (stripAddressedButtons) layoutBody.withoutAddressedCardActionButtons() else layoutBody
            val withoutBillingActions = if (stripUpgradeAndSeatsButtons) withoutAddressed.withoutUpgradeAndSeatsButtons() else withoutAddressed
            val withoutClose = if (stripCloseButtons) withoutBillingActions.withoutSpecCloseButtons() else withoutBillingActions
            val withoutInvite =
                if (stripInviteExternalButtons) withoutClose.withoutInviteExternalButtons().withoutCreateExternalAgentButtons() else withoutClose
            val withMcpAccountConnect =
                when {
                    accountConnect.hidden -> withoutInvite.withoutMcpAccountConnectButtons()
                    accountConnect.fallsBack -> withoutInvite.withMcpAccountConnectAsOpenInWeb()
                    else -> withoutInvite
                }
            val finalSpec = if (stripMcpConnectLines) withMcpAccountConnect.withoutMcpConnectCardLines() else withMcpAccountConnect
            val baseResult = if (hideZeroExternalInviteResult || pastFree != null) null else rendered.result
            val batchResult = if (baseResult != null && stripBatchProgressButtons) baseResult.withoutBatchProgressButtons() else baseResult
            val finalResult = if (batchResult != null && stripCancelExternalAgentLogin) batchResult.withoutCancelExternalAgentLoginButtons() else batchResult
            rendered.copy(
                spec = finalSpec,
                result = finalResult,
            )
        }
    // A plain card's Close (server `withPlainCardClose`) is drawn as the question card's header ×,
    // not in the row (raft-design #1669); a card with its own refusal (request, question) has none.
    val headerCloseId = remember(shown, isQuestion, isPreparedRequest) { if (isQuestion || isPreparedRequest) null else shown.spec.headerCloseButtonId() }
    val drawn = remember(shown, headerCloseId) { if (headerCloseId == null) shown else shown.copy(spec = shown.spec.withoutElements { id, _ -> id == headerCloseId }) }
    val currentCard by rememberUpdatedState(effectiveCard)
    val error = threadActionCardSpecErrorText(slice.error)
    val mayAnswer = canOperate && effectiveCard.actionCardSpecStatus() == RaftActionCardStatus.Prepared
    // Who may answer a question card may close it instead (slock #16473); while that close waits
    // for its Undo or is in flight, the card is not answered.
    val canCloseQuestion = effectiveCard.questionAnswererCanClose(canAnswer = mayAnswer, nowMillis = nowMillis)
    // The plain card's × is there while its Close could run (stripped above when this viewer can't operate the card),
    // and stays, disabled, while the card is frozen by a membership change (web slock #19005).
    val plainCloseStatus = effectiveCard.actionCardSpecStatus()
    val showsPlainClose = headerCloseId != null && !effectiveDone && (plainCloseStatus == RaftActionCardStatus.Prepared || plainCloseStatus == RaftActionCardStatus.Frozen)
    val canClosePlain = showsPlainClose && plainCloseStatus == RaftActionCardStatus.Prepared
    val canClose = canCloseQuestion || canClosePlain
    val closeUndoable =
        rememberQuestionUndoableClose(messageId = messageId, canClose = canClose) {
            if (canCloseQuestion) {
                host.onIntent(ThreadActionCardSpecIntent.CloseQuestion(messageId, currentCard))
            } else {
                headerCloseId?.let(onAction)
            }
        }
    var answerWaiting by remember(messageId) { mutableStateOf(false) }
    val closeWaiting = canClose && closeUndoable.waiting
    val closingInFlight = slice.busy == ACTION_CARD_CLOSE_ELEMENT_ID || (headerCloseId != null && slice.busy == headerCloseId)
    val canAnswer = mayAnswer && !closeWaiting && !closingInFlight
    // Captured in parent scope so same-frame unmount of ActionCardFormButtonsRow (when commitEnabled,
    // canOperate, or reconfirm_required flips) observes false during onDispose and skips stale flush.
    val currentCanSubmitFormButtons by rememberUpdatedState(canAnswer && slice.busyElement(typedPending) == null)
    val closeControl: (@Composable () -> Unit)? =
        if (canClose || showsPlainClose) {
            {
                ActionCardQuestionCloseControl(
                    waiting = closeWaiting,
                    closing = closingInFlight,
                    // Another press on the card on its way (its request, or a typed press): the × stays, disabled (web slock #19003).
                    enabled = canClose && slice.busyElement(typedPending) == null && !answerWaiting,
                    onStartClose = { closeUndoable.start(Unit) },
                    onUndo = { closeUndoable.undo() },
                )
            }
        } else {
            null
        }
    val send = { form: ActionCardInlineQuestionForm ->
        { values: Map<String, build.raft.app.data.ActionCardFormValue> ->
            host.onIntent(ThreadActionCardSpecIntent.SubmitInlineForm(messageId, currentCard, form.formId, form.buttonId, values))
        }
    }
    if (questionLayout == QuestionCardLayout.ButtonRow && question != null && blockedReason == null) {
        val defaults = remember(inline) { inline?.let { initialActionCardFormValues(it.form) }.orEmpty() }
        ActionCardQuestionButtonRow(
            question = question.text ?: actionCardMsgPlain(rendered.title, RaftCardTreeContext(displayLocale = displayLocale)),
            inline = inline,
            values = slice.inlineValues ?: defaults,
            onValuesChange = { host.onIntent(ThreadActionCardSpecIntent.InlineValuesChanged(messageId, it)) },
            serverIssues = slice.inlineIssues,
            canSubmit = canAnswer,
            submitting = inline != null && slice.busy == inline.buttonId,
            hint = question.buttonRowHint,
            answeredLine = if (effectiveCard.isExecuted) question.answeredLine else null,
            error = error,
            displayLocale = displayLocale,
            onSend = { values -> inline?.let { send(it)(values) } },
            modifier = modifier,
            serverIssuesTraceId = slice.inlineIssuesTraceId,
            errorTraceId = slice.error.traceIdOrNull(),
            headerTrailing = closeControl,
            onWaitingChange = { answerWaiting = it },
            endedLine = if (!effectiveCard.isExecuted) question.endedLine else null,
            description = remember(rendered, effectiveCard, inline, displayLocale) { effectiveCard.buttonRowDescription(rendered, inline, displayLocale) },
            statusLabel = if (questionPastDeadline) stringResource(Res.string.thread_action_card_status_expired) else null,
            pastDeadlineLine = question.pastDeadlineLine,
        )
        return
    }
    val batchStatusLabel =
        when {
            batchRunning -> stringResource(Res.string.agent_migration_batch_status_running)
            isBatchExecuted && effectiveCard.resultBatchState == "stopped_on_failure" ->
                stringResource(Res.string.agent_migration_batch_state_stopped_on_failure)
            isBatchExecuted && effectiveCard.resultBatchState == "cancelled" ->
                stringResource(Res.string.agent_migration_batch_state_cancelled)
            else -> null
        }
    val batchStatusTone =
        when {
            batchRunning -> RaftMessageActionCardStatusTone.Information
            isBatchExecuted && effectiveCard.resultBatchState == "stopped_on_failure" ->
                RaftMessageActionCardStatusTone.Warning
            isBatchExecuted && effectiveCard.resultBatchState == "cancelled" ->
                RaftMessageActionCardStatusTone.Neutral
            else -> null
        }
    val frameStatus =
        when {
            accountRequest?.answered == true -> RaftActionCardStatus.Executed
            accountRequest?.expired == true -> RaftActionCardStatus.Expired
            pastFree != null -> RaftActionCardStatus.Executed
            else -> effectiveCard.actionCardSpecStatus()
        }
    val frame =
        RaftActionCardFrameState(
            status = frameStatus,
            record = record,
            committedByLine = committedByLine,
            outcomeLine = outcomeLine,
            blockedReason = blockedReason,
            waitingOnName = waitingOnName,
            // The name opens the person (web ActionCardEntityChip), on this server only (useIsNavigableTarget).
            onOpenWaitingOn =
                effectiveCard.questionAddresseeUserId
                    ?.takeIf { waitingOnName != null && onOpenMember != null && (effectiveCard.sourceServerId == null || effectiveCard.sourceServerId == viewerServerId) }
                    ?.let { id -> { onOpenMember?.invoke(MemberDetailIdentity(MemberId(id), MemberKind.Human, viewerServerId?.let(::ServerId))) } },
            readOnly = !commitEnabled,
            // Someone else's question (or a close waiting for Undo / in flight): the same card, its controls disabled.
            controlsDisabled = question?.asked == false || closeWaiting || closingInFlight,
            busyElementKey =
                accountConnect.busyElementKey
                    ?: slice.busyElement(typedPending)?.takeUnless { effectiveDone || effectiveCard.hasEnded },
            error =
                (accountConnect.errorText ?: error)
                    .takeUnless { effectiveDone || effectiveCard.hasEnded || accountRequest?.answered == true || accountRequest?.expired == true },
            errorTraceId =
                (if (accountConnect.errorText != null) accountConnect.errorTraceId else slice.error.traceIdOrNull())
                    .takeUnless { effectiveDone || effectiveCard.hasEnded || accountRequest?.answered == true || accountRequest?.expired == true },
            endedLine = endedLine,
            statusLabelOverride = accountRequest?.statusLabelOverride ?: batchStatusLabel,
            statusToneOverride = accountRequest?.statusToneOverride ?: batchStatusTone,
            titleOverride = accountRequest?.titleOverride,
            hideFoldedResult = accountRequest != null,
            keepUnfolded = batchRunning,
            questionPastDeadline = questionPastDeadline,
        )
    RaftActionCardView(
        card = drawn,
        state = frame,
        entityName = { ref, serverId -> names.actionCardSpecEntityName(ref, serverId, viewerServerId) },
        onAction = { elementId ->
            val button = drawn.button(elementId)
            val openAction = button?.action as? ActionCardSpecAction.Open
            if (openAction?.intent == ActionCardSpecIntent.McpAccountConnect) {
                if (!effectiveDone && !effectiveCard.hasEnded) {
                    accountConnect.open(elementId)
                }
            } else {
                onAction(elementId)
            }
        },
        modifier = modifier,
        sourceServerId = effectiveCard.sourceServerId,
        displayLocale = displayLocale,
        initiallyExpanded = if (continueSetupUrl != null || batchRunning) true else null,
        linkNavigable = { button -> button.actionCardSpecLinkNavigable(effectiveCard.sourceServerId, viewerServerId) },
        fitLabels = inline != null,
        slim =
            question?.let {
                RaftActionCardSlim(
                    title = it.slimTitle,
                    description = it.slimDescription,
                    pastDeadlineLine = it.pastDeadlineLine,
                    statusLine = if (effectiveCard.isExecuted) it.answeredLine else it.endedLine,
                    statusCheck = effectiveCard.isExecuted,
                    reason = questionReason,
                    executedTimeLabel = executedTimeLabel,
                )
            },
        headerTrailing = closeControl,
        descriptionOverride = accountRequest?.descriptionOverride,
        actionsRowNote = { _, button ->
            val target = drawn.inlineFormButtonsTargetFor(button, effectiveCard.needsReconfirmation)
            val noteMsg = target?.form?.buttonsNote
            if (noteMsg != null) {
                actionCardMsgPlain(
                    noteMsg,
                    RaftCardTreeContext(
                        displayLocale = displayLocale,
                        entityName = { ref -> names.actionCardSpecEntityName(ref, ref.serverIdOr(effectiveCard.sourceServerId), viewerServerId) },
                    ),
                )
            } else {
                null
            }
        },
        renderCustomButton = { elementId, button, buttonState ->
            val target = drawn.inlineFormButtonsTargetFor(button, effectiveCard.needsReconfirmation)
            if (target == null) {
                false
            } else {
                val formButtonContext =
                    RaftCardTreeContext(
                        displayLocale = displayLocale,
                        entityName = { ref -> names.actionCardSpecEntityName(ref, ref.serverIdOr(effectiveCard.sourceServerId), viewerServerId) },
                    )
                val busyButtonValue = actionCardFormButtonBusyValue(slice.busy, elementId)
                ActionCardFormButtonsRow(
                    messageId = messageId,
                    target = target,
                    canSubmit = buttonState == build.raft.app.RaftCardButtonState.Enabled,
                    canStillSubmit = { currentCanSubmitFormButtons },
                    busyButtonValue = busyButtonValue,
                    context = formButtonContext,
                    onSubmit = { value ->
                        host.onIntent(
                            ThreadActionCardSpecIntent.SubmitFormButton(
                                messageId = messageId,
                                card = currentCard,
                                formId = target.formId,
                                elementId = elementId,
                                fieldName = target.fieldName,
                                buttonValue = value,
                            ),
                        )
                    },
                    onConfirm = { formButton, confirmLabel ->
                        host.onIntent(
                            ThreadActionCardSpecIntent.OpenFormButtonConfirm(
                                messageId = messageId,
                                elementId = elementId,
                                card = currentCard,
                                formId = target.formId,
                                fieldName = target.fieldName,
                                button = formButton,
                                confirmLabel = confirmLabel,
                            ),
                        )
                    },
                    onWaitingChange = { answerWaiting = it },
                )
                true
            }
        },
        footer =
            when {
                inline != null -> {
                    {
                        val defaults = remember(inline) { initialActionCardFormValues(inline.form) }
                        ActionCardQuestionInlineForm(
                            inline = inline,
                            values = slice.inlineValues ?: defaults,
                            onValuesChange = { host.onIntent(ThreadActionCardSpecIntent.InlineValuesChanged(messageId, it)) },
                            serverIssues = slice.inlineIssues,
                            canSubmit = canAnswer,
                            showSubmit = canOperate,
                            submitting = slice.busy == inline.buttonId,
                            displayLocale = displayLocale,
                            onSend = send(inline),
                            serverIssuesTraceId = slice.inlineIssuesTraceId,
                            onWaitingChange = { answerWaiting = it },
                        )
                    }
                }
                effectiveCard.isInviteExternalAction() &&
                    canOperate &&
                    !effectiveCard.isExecuted &&
                    !effectiveCard.hasEnded &&
                    !(specInvites && (specCloses || effectiveCard.needsReconfirmation)) -> {
                    {
                        ThreadInviteExternalActionCardButtons(
                            card = effectiveCard,
                            busyElementKey = slice.busyElement(typedPending),
                            onOpen = { host.onIntent(ThreadActionCardSpecIntent.OpenInviteExternal(messageId, currentCard)) },
                            onDecline = { host.onIntent(ThreadActionCardSpecIntent.DeclineInviteExternal(messageId, currentCard)) },
                            onReconfirm = { host.onIntent(ThreadActionCardSpecIntent.ReconfirmInviteExternal(messageId, currentCard)) },
                            showInvite = !specInvites,
                            showDecline = !specCloses,
                        )
                    }
                }
                !effectiveDone && !effectiveCard.hasEnded && accountConnect.goneNote != null -> accountConnect.goneNote
                accountRequest?.footer != null -> accountRequest.footer
                showMcpConnectFooter -> {
                    {
                        ThreadMcpConnectCardFooter(
                            messageId = messageId,
                            card = effectiveCard,
                            busyElementKey = slice.busyElement(typedPending),
                            host = host.mcpConnectCardHost,
                            onReconfirm = { host.onIntent(ThreadActionCardSpecIntent.ReconfirmMcpConnect(messageId, currentCard)) },
                            onOpenInWeb = { host.openInWeb(messageId) },
                            mcpAccountModelEnabled = host.mcpAccountModelEnabled,
                            onOpenAppAccounts = host.onOpenMcpAppAccounts,
                        )
                    }
                }
                continueSetupUrl != null -> {
                    {
                        val setupAppName =
                            effectiveCard.resultName?.trim()?.takeIf { it.isNotEmpty() }
                                ?: effectiveCard.clientName?.trim()?.takeIf { it.isNotEmpty() }
                        val setupServerId =
                            effectiveCard.sourceServerId?.trim()?.takeIf { it.isNotEmpty() }
                                ?: viewerServerId
                        ThreadActionCardContinueSetup(
                            setupUrl = continueSetupUrl,
                            onClick = {
                                val openSetup = host.openInstalledAppSetupUrl
                                if (openSetup != null) {
                                    openSetup(continueSetupUrl, setupAppName, setupServerId)
                                } else {
                                    host.openExternalUrl(continueSetupUrl)
                                }
                            },
                        )
                    }
                }
                canOpenRunningBatch && !resultHasProgress -> {
                    {
                        ThreadActionCardViewProgressButton(
                            onClick = { host.onOpenMigrateAgentBatch(messageId, currentCard) },
                        )
                    }
                }
                else -> null
            },
    )
    accountConnect.dialog?.invoke()
}

/**
 * Live progress button rendered on a running `agent:migrate_batch` card (`#wg-mobile-sync:#398`,
 * web `useAgentMigrationBatchCard` `View progress`).
 */
@Composable
internal fun ThreadActionCardViewProgressButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RaftMessageActionCardActions(modifier = modifier) {
        RaftButton(
            text = stringResource(Res.string.agent_migration_batch_view_progress),
            onClick = onClick,
            variant = RaftButtonVariant.Default,
            size = RaftButtonSize.Md,
            modifier = Modifier.testTag("action-card-view-progress"),
        )
    }
}

/**
 * Post-install setup button rendered on a completed `integration:install_marketplace_app` card
 * whose result carries a safe `setupUrl` (web `ActionCardContinueSetup`).
 */
@Composable
internal fun ThreadActionCardContinueSetup(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    setupUrl: String? = null,
) {
    val leavesRaft =
        if (setupUrl != null) {
            rememberRaftAppLinkCardLeavesRaft(cardUrl = setupUrl, targetUrl = setupUrl)
        } else {
            true
        }
    RaftMessageActionCardActions(modifier = modifier) {
        RaftButton(
            text = stringResource(Res.string.app_setup_continue),
            onClick = onClick,
            variant = RaftButtonVariant.Default,
            size = RaftButtonSize.Md,
            trailingIcon = if (leavesRaft) { { RaftSlotIcon(RaftLucideIconName.ArrowUpRight) } } else null,
            modifier = Modifier.testTag("action-card-continue-setup"),
        )
    }
}

/**
 * What came of a completed `seats:add` request, formatted in the viewer's language (web
 * `useSeatOutcomeText`). Renders "You can …" when the viewer is the requester.
 */
@Composable
internal fun threadSeatOutcomeText(
    card: ThreadActionCard,
    viewerUserId: String?,
): String? {
    val outcome = card.seatOutcome ?: return null
    val names = LocalThreadActionCardNames.current
    val requesterId = card.requesterUserId?.trim()?.takeIf { it.isNotEmpty() }
    val viewerId = viewerUserId?.trim()?.takeIf { it.isNotEmpty() }
    val isMe = requesterId != null && viewerId != null && requesterId.equals(viewerId, ignoreCase = true)
    val requester =
        requesterId?.let { names.name(ThreadActionCardEntityKind.Human, it) }?.takeIf { it.isNotBlank() }
            ?: stringResource(Res.string.action_card_person_someone)
    return when (outcome) {
        is ThreadActionCardSeatOutcome.Invites -> {
            val sentPart =
                when (outcome.sent) {
                    0 -> stringResource(Res.string.action_card_person_outcome_invites_sent_zero)
                    1 -> stringResource(Res.string.action_card_person_outcome_invites_sent_one, outcome.sent)
                    else -> stringResource(Res.string.action_card_person_outcome_invites_sent_other, outcome.sent)
                }
            val failedPart =
                when (outcome.failed) {
                    0 -> stringResource(Res.string.action_card_person_outcome_invites_failed_zero)
                    1 -> stringResource(Res.string.action_card_person_outcome_invites_failed_one, outcome.failed)
                    else -> stringResource(Res.string.action_card_person_outcome_invites_failed_other, outcome.failed)
                }
            sentPart + failedPart
        }
        is ThreadActionCardSeatOutcome.Promoted ->
            if (outcome.role == "admin") {
                stringResource(Res.string.action_card_person_outcome_promoted_admin, outcome.name)
            } else {
                stringResource(Res.string.action_card_person_outcome_promoted_member, outcome.name)
            }
        is ThreadActionCardSeatOutcome.ReadyAgentCreate ->
            if (isMe) {
                stringResource(Res.string.action_card_person_outcome_ready_me_agent, outcome.name)
            } else {
                stringResource(Res.string.action_card_person_outcome_ready_other_agent, requester, outcome.name)
            }
        ThreadActionCardSeatOutcome.ReadyAssistantCreate ->
            if (isMe) {
                stringResource(Res.string.action_card_person_outcome_ready_me_assistant)
            } else {
                stringResource(Res.string.action_card_person_outcome_ready_other_assistant, requester)
            }
        is ThreadActionCardSeatOutcome.ReadyInvite ->
            if (isMe) {
                if (outcome.count == 1) {
                    stringResource(Res.string.action_card_person_outcome_ready_me_invite_one)
                } else {
                    stringResource(Res.string.action_card_person_outcome_ready_me_invite_other, outcome.count)
                }
            } else {
                if (outcome.count == 1) {
                    stringResource(Res.string.action_card_person_outcome_ready_other_invite_one, requester)
                } else {
                    stringResource(Res.string.action_card_person_outcome_ready_other_invite_other, requester, outcome.count)
                }
            }
        is ThreadActionCardSeatOutcome.ReadyMemberPromote ->
            if (isMe) {
                if (outcome.role == "admin") {
                    stringResource(Res.string.action_card_person_outcome_ready_me_promote_admin, outcome.name)
                } else {
                    stringResource(Res.string.action_card_person_outcome_ready_me_promote_member, outcome.name)
                }
            } else {
                if (outcome.role == "admin") {
                    stringResource(Res.string.action_card_person_outcome_ready_other_promote_admin, requester, outcome.name)
                } else {
                    stringResource(Res.string.action_card_person_outcome_ready_other_promote_member, requester, outcome.name)
                }
            }
        ThreadActionCardSeatOutcome.ReadyJoin ->
            stringResource(Res.string.action_card_person_outcome_join)
        ThreadActionCardSeatOutcome.RequesterCannot ->
            if (isMe) {
                stringResource(Res.string.action_card_person_outcome_requester_cannot_me)
            } else {
                stringResource(Res.string.action_card_person_outcome_requester_cannot_other, requester)
            }
        ThreadActionCardSeatOutcome.NotNeeded ->
            stringResource(Res.string.action_card_person_outcome_not_needed)
    }
}

/**
 * The words a question card's two layouts say, worked out once per card:
 * - [asked]: the viewer is the person asked ([questionAsksViewer]);
 * - [single] / [text]: whether it asks one question, and that question's text;
 * - C: [buttonRowHint] ("Fixer is waiting for your answer · 7 days left", or "Waiting for Maya to
 *   answer");
 * - B: [slimTitle] (the one question, or "Fixer has 3 questions", raft-design #1095) and
 *   [slimDescription] ("Fixer is asking you · 7 days left", or "Waiting for Maya · 7 days left");
 * - both, where the controls were once it is over: [answeredLine] ("✓ Maya answered **Postgres**")
 *   or [endedLine] ("Mei didn't answer within 3 days. Scout was told.", "Scout withdrew these questions.").
 */
internal data class QuestionCardWords(
    val asked: Boolean,
    val single: Boolean,
    val text: String?,
    val buttonRowHint: String?,
    val answeredLine: AnnotatedString?,
    val slimTitle: String?,
    val slimDescription: String?,
    /** Soft-expired question card note ("No answer within 1 day. It can still be answered, and Scout will get the answer.", slock #18039). */
    val pastDeadlineLine: String? = null,
    /** Ended without an answer: the one line where the question's options (C) or the card (B, folded) were. */
    val endedLine: AnnotatedString?,
)

/**
 * Drops `open_form` and `execute` buttons from an addressed card (`question:ask`, `request:prepare`)
 * when this viewer cannot operate it (web `ActionCardSpecCard` `withoutButtons`, slock #14875).
 * Navigation links stay untouched; any Stack emptied by the removal is dropped.
 */
internal fun ActionCardSpecTree.withoutAddressedCardActionButtons(): ActionCardSpecTree =
    withoutElements { _, node ->
        node is ActionCardSpecButton &&
            (node.action is ActionCardSpecAction.OpenForm || node.action is ActionCardSpecAction.Execute)
    }

/**
 * Drops `upgrade_dialog` and `add_seats` buttons when the viewer cannot operate the card (web
 * `ActionCardSpecCard` `withoutButtons`, e.g., non-owner viewing `seats:add` or own request).
 */
internal fun ActionCardSpecTree.withoutUpgradeAndSeatsButtons(): ActionCardSpecTree =
    withoutElements { _, node ->
        val openAction = (node as? ActionCardSpecButton)?.action as? ActionCardSpecAction.Open
        openAction != null &&
            (openAction.intent == ActionCardSpecIntent.UpgradeDialog || openAction.intent == ActionCardSpecIntent.AddSeats)
    }

/** Drops spec `close` buttons when the viewer cannot operate the card or after a 403 refusal. */
internal fun ActionCardSpecTree.withoutSpecCloseButtons(): ActionCardSpecTree =
    withoutElements { _, node ->
        node is ActionCardSpecButton && node.action is ActionCardSpecAction.Close
    }

/** The label key of the Close that the server's `withPlainCardClose` ends a plain card's actions row with (slock `actionCardSpecBuilder.ts`). */
internal const val ACTION_CARD_PLAIN_CLOSE_LABEL_KEY: String = "actionCard.verb.closeCard"

/** Where a spec Button is drawn: in the card's buttons, or as the question card's header `×` (raft-design #1669). */
internal enum class ActionCardButtonPlacement {
    ButtonRow,
    HeaderClose,
}

/**
 * A plain card's Close goes to the header `×` (raft-design #1669, #triage:#839): only a `close`
 * button whose label key is [ACTION_CARD_PLAIN_CLOSE_LABEL_KEY], never by its words or where it
 * sits. Every other button stays in the row, including other `close` buttons (an invite card's
 * Decline / Not now) and any close this build does not recognise, so nothing is dropped.
 */
internal fun actionCardButtonPlacement(button: ActionCardSpecButton): ActionCardButtonPlacement =
    if (button.action is ActionCardSpecAction.Close && button.label.key == ACTION_CARD_PLAIN_CLOSE_LABEL_KEY) {
        ActionCardButtonPlacement.HeaderClose
    } else {
        ActionCardButtonPlacement.ButtonRow
    }

/** The element id of the Close this card draws as its header `×` ([actionCardButtonPlacement]), or null. */
internal fun ActionCardSpecTree.headerCloseButtonId(): String? =
    elements.entries
        .firstOrNull { (id, node) ->
            id != root && node is ActionCardSpecButton && actionCardButtonPlacement(node) == ActionCardButtonPlacement.HeaderClose
        }?.key

/** Drops `open invite_external` buttons when the viewer cannot operate the card. */
internal fun ActionCardSpecTree.withoutInviteExternalButtons(): ActionCardSpecTree =
    withoutElements { _, node ->
        val openAction = (node as? ActionCardSpecButton)?.action as? ActionCardSpecAction.Open
        openAction?.intent == ActionCardSpecIntent.InviteExternal
    }

/**
 * Drops `open create_external_agent` buttons when the viewer cannot operate the card (web
 * `ActionCardSpecCard` `withoutButtons`: no Create agent without Create Agents, only the blocked line).
 */
internal fun ActionCardSpecTree.withoutCreateExternalAgentButtons(): ActionCardSpecTree =
    withoutElements { _, node ->
        val openAction = (node as? ActionCardSpecButton)?.action as? ActionCardSpecAction.Open
        openAction?.intent == ActionCardSpecIntent.CreateExternalAgent
    }

/** Drops `open cancel_external_agent_login` result buttons from a viewer who may not cancel the login. */
internal fun ActionCardSpecTree.withoutCancelExternalAgentLoginButtons(): ActionCardSpecTree =
    withoutElements { _, node ->
        val openAction = (node as? ActionCardSpecButton)?.action as? ActionCardSpecAction.Open
        openAction?.intent == ActionCardSpecIntent.CancelExternalAgentLogin
    }

/**
 * Whether [viewerUserId] may cancel a done `agent:create_external` card's login: the person who
 * confirmed it, or a server owner/admin. True when the App can't tell (no viewer, no confirmer or
 * no role): the server decides then.
 */
internal fun mayCancelExternalAgentLogin(card: ThreadActionCard, viewerUserId: String?, viewerServerRole: String?): Boolean {
    val role = viewerServerRole?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return true
    if (role == "owner" || role == "admin") return true
    val viewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return true
    val confirmer = card.executedByUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return true
    return viewer == confirmer
}

/** Drops `open migrate_agent_batch_progress` result buttons when the viewer cannot operate the batch card. */
internal fun ActionCardSpecTree.withoutBatchProgressButtons(): ActionCardSpecTree =
    withoutElements { _, node ->
        val openAction = (node as? ActionCardSpecButton)?.action as? ActionCardSpecAction.Open
        openAction?.intent == ActionCardSpecIntent.MigrateAgentBatchProgress
    }

@Composable
internal fun ThreadActionCardBlockedReason.localizedActionCardBlockedReason(card: ThreadActionCard): String =
    when (this) {
        is ThreadActionCardBlockedReason.SwitchToTargetServer ->
            stringResource(Res.string.thread_action_card_blocked_switch_to_target_server, serverName)
        is ThreadActionCardBlockedReason.TargetServer ->
            stringResource(Res.string.thread_action_card_blocked_target_server, serverName)
        ThreadActionCardBlockedReason.SourceWorkspace ->
            stringResource(Res.string.thread_action_card_blocked_source_workspace)
        ThreadActionCardBlockedReason.Archived ->
            stringResource(Res.string.thread_action_card_blocked_archived)
        ThreadActionCardBlockedReason.Guest ->
            stringResource(Res.string.thread_action_card_blocked_guest)
        is ThreadActionCardBlockedReason.NotMember -> {
            val name = channelName?.takeIf { it.isNotBlank() }
            if (name != null) {
                stringResource(Res.string.thread_action_card_blocked_not_member, name)
            } else {
                stringResource(Res.string.thread_action_card_blocked_not_member_generic)
            }
        }
        ThreadActionCardBlockedReason.NeedCreateAgents ->
            stringResource(Res.string.thread_action_card_blocked_need_create_agents)
        is ThreadActionCardBlockedReason.NeedMigrateAgents ->
            stringResource(
                Res.string.thread_action_card_blocked_need_migrate_agents,
                agentName ?: stringResource(Res.string.thread_agent_typing_agent_fallback),
            )
        ThreadActionCardBlockedReason.NeedFederateChannels ->
            stringResource(Res.string.thread_action_card_blocked_need_federate_channels)
        ThreadActionCardBlockedReason.OwnerOnly ->
            stringResource(Res.string.thread_action_card_blocked_owner_only)
        is ThreadActionCardBlockedReason.QuestionWaiting ->
            stringResource(
                Res.string.action_card_question_waiting_for,
                addresseeName ?: card.localizedAddresseeName(),
            )
        is ThreadActionCardBlockedReason.PreparedRequestWaiting ->
            stringResource(
                Res.string.thread_action_card_prepared_request_waiting,
                addresseeName ?: card.localizedAddresseeName(),
            )
        is ThreadActionCardBlockedReason.McpAccountRequestWaiting ->
            stringResource(
                Res.string.thread_action_card_status_waiting_on,
                addresseeName ?: card.localizedAddresseeName(),
            )
        ThreadActionCardBlockedReason.OwnRequest ->
            stringResource(Res.string.thread_action_card_blocked_own_request)
    }

/**
 * The display name of the person [this] addressed card (`question:ask`, `request:prepare`) names:
 * from this server's member directory by id, else the handle without `@`, else "Someone".
 */
@Composable
internal fun ThreadActionCard.localizedAddresseeName(): String {
    val names = LocalThreadActionCardNames.current
    val someone = stringResource(Res.string.action_card_question_someone)
    return questionAddresseeUserId?.let { names.name(ThreadActionCardEntityKind.Human, it) }?.takeIf { it.isNotBlank() }
        ?: questionAddresseeHandle?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
        ?: someone
}

/**
 * [QuestionCardWords] for [card]: the person asked by their name in this server's member list (by
 * id), else the handle the server stored; the asker is the message's sender ([askerName]), else
 * the agent the form names; the time left from the card's `expiresAt` on the live clock; who
 * answered from `executedByUserName`, and what from the record's answer rows.
 */
@Composable
private fun rememberQuestionCardWords(
    messageId: String,
    card: ThreadActionCard,
    spec: ActionCardSpecCard,
    askerName: String?,
    displayLocale: String,
    record: String?,
    headerNamesPerson: Boolean = false,
): QuestionCardWords {
    val host = LocalThreadActionCardSpecHost.current
    val names = LocalThreadActionCardNames.current
    val viewerServerId = LocalThreadViewerServerId.current
    val someone = stringResource(Res.string.action_card_question_someone)
    val asked = card.questionAsksViewer(host.viewerUserId)
    val count = card.questionCount(spec)
    val single = count <= 1
    val text = spec.singleQuestionText(displayLocale)
    val addressee = card.localizedAddresseeName()
    val asker =
        askerName?.takeIf { it.isNotBlank() }
            ?: spec.questionAskerRef()?.let { ref -> names.actionCardSpecEntityName(ref, ref.serverIdOr(card.sourceServerId), viewerServerId) ?: ref.fallback }
            ?: card.agentName
            ?: someone
    val nowMillis = currentRaftTimeContextProvider?.current?.nowEpochMillis ?: defaultNowMillis()
    val timeLeft = questionTimeLeft(card.expiresAtEpochMillis(), nowMillis)?.let { questionTimeLeftText(it) }
    val waiting = card.actionCardSpecStatus() == RaftActionCardStatus.Prepared || card.isFrozen
    val pastDeadlineLine =
        if (waiting && card.isQuestionCardPastDeadline(nowMillis)) {
            val duration = questionWaitText(questionWait(card.questionExpiresInMinutes))
            stringResource(Res.string.action_card_question_past_deadline_line, duration, asker)
        } else {
            null
        }
    val answerer = card.executedByUserName?.takeIf { it.isNotBlank() } ?: addressee
    val answer = spec.questionAnswerText(displayLocale)
    val questionRecord = if (card.isExecuted) spec.result?.questionRecordLine() else null
    val recordAnnotated =
        questionRecord?.let { rec ->
            val recordContext =
                RaftCardTreeContext(
                    displayLocale = displayLocale,
                    entityName = { ref -> names.actionCardSpecEntityName(ref, ref.serverIdOr(card.sourceServerId), viewerServerId) },
                )
            when (val content = rec.text) {
                is ActionCardSpecContent.Plain -> AnnotatedString(content.text)
                is ActionCardSpecContent.Message ->
                    if (content.msg.key in ACTION_CARD_QUESTION_ANSWER_LINE_KEYS) {
                        actionCardAnswerMsgText(content.msg, recordContext, answerBoldColor = RaftTheme.colors.foreground)
                    } else {
                        actionCardMsgText(content.msg, recordContext)
                    }
            }
        }
    val closer =
        card.closedBy?.userId?.let { names.name(ThreadActionCardEntityKind.Human, it) }?.takeIf { it.isNotBlank() }
            ?: card.closedBy?.handle?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
            ?: someone
    val handler =
        card.handledBy?.let { handled ->
            names.name(ThreadActionCardEntityKind.Human, handled.userId)?.takeIf { it.isNotBlank() }
                ?: handled.handle.trim().removePrefix("@").takeIf { it.isNotBlank() }
                ?: someone
        }
    val openHandledBy =
        if (card.isHandled) {
            card.handledBy?.let { handled -> host.resolveHandledByOpen?.invoke(messageId, handled) }
        } else {
            null
        }
    // Closed: who closed it; Handled: whose message handled it (linked when navigable); Expired: who was asked.
    val endedLine =
        card.questionEndedLine(
            asker = asker,
            addressee = addressee.takeIf { card.questionAddresseeUserId != null },
            questionCount = count.coerceAtLeast(1),
            closer = closer,
            handler = handler,
            onOpenHandledBy = openHandledBy,
        )
    return QuestionCardWords(
        asked = asked,
        single = single,
        text = text,
        buttonRowHint =
            when {
                endedLine != null -> null
                !waiting -> null
                asked -> questionLineWithTimeLeft(stringResource(Res.string.action_card_question_waiting_for_your_answer, asker), timeLeft)
                else -> stringResource(Res.string.action_card_question_waiting_for_answer, addressee)
            },
        answeredLine = recordAnnotated ?: answer?.let { questionAnsweredText(answerer, it) } ?: record?.let(::AnnotatedString),
        slimTitle =
            when {
                spec.titleIsAgentText() || spec.title.key.startsWith("actionCard.question.titleMany.") -> null
                single -> text
                count == 1 -> stringResource(Res.string.action_card_question_asker_has_questions_one, asker, count)
                else -> stringResource(Res.string.action_card_question_asker_has_questions_other, asker, count)
            },
        slimDescription =
            when {
                !waiting -> null
                asked -> questionLineWithTimeLeft(stringResource(Res.string.action_card_question_asking_you, asker), timeLeft)
                headerNamesPerson -> timeLeft
                else -> questionLineWithTimeLeft(stringResource(Res.string.action_card_question_waiting_for, addressee), timeLeft)
            },
        pastDeadlineLine = pastDeadlineLine,
        endedLine = endedLine,
    )
}

/**
 * The generic confirm before an execute (`confirm.v1`, web `SpecConfirmDialog`): the server's
 * title, body (a tree without buttons) and verb, red only for a destructive execute. Only its
 * commit executes; a failure stays in the sheet for another try. Same sheet as the install
 * confirmation ([ThreadInstallAppActionDialog]).
 */
@Composable
internal fun ThreadActionCardSpecConfirmSheet(
    state: ThreadActionCardSpecConfirmState,
    onIntent: (ThreadActionCardSpecIntent) -> Unit,
) {
    val viewerServerId = LocalThreadViewerServerId.current
    val names = LocalThreadActionCardNames.current
    val displayLocale = rememberActionCardDisplayLocale()
    val context =
        RaftCardTreeContext(
            displayLocale = displayLocale,
            entityName = { ref -> names.actionCardSpecEntityName(ref, ref.serverIdOr(state.card.sourceServerId), viewerServerId) },
            columnGap = 8.dp,
        )
    val error = threadActionCardSpecErrorText(state.error)
    RaftDesignSystemTheme {
        RaftDialogSheet(
            onDismissRequest = { onIntent(ThreadActionCardSpecIntent.DismissConfirm) },
            title = actionCardMsgPlain(state.confirm.title, context),
            commitLabel = actionCardMsgPlain(state.confirm.confirmLabel, context),
            onCommit = { onIntent(ThreadActionCardSpecIntent.ConfirmExecute) },
            commitEnabled = !state.card.isExecuted && !state.card.isFrozen && !state.card.hasEnded,
            commitLoading = state.submitting,
            commitVariant = if (state.destructive) RaftButtonVariant.Danger else RaftButtonVariant.Primary,
            closeLabel = stringResource(Res.string.common_close),
            cancelLabel = stringResource(Res.string.common_cancel),
            closeEnabled = !state.submitting,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                RaftCardTree(state.confirm.spec.root, state.confirm.spec.elements, context)
                if (error != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RaftBanner(description = error, status = RaftBannerStatus.Warning, size = RaftBannerSize.Sm)
                        RaftTraceIdNote(state.error.traceIdOrNull())
                    }
                }
            }
        }
    }
}

/**
 * Add-seats sheet for a `seats:add` action card when seats are short (web `useSeatRequestFlow` +
 * `AddSeatsDialog`, slock #16449, #16453). Counts the purpose row and renders the seat-rule note
 * under [ThreadActionCardSpecSeatRequestState.pricing] — the card's server's pricing returned by
 * `GET /actions/:id/seat-request`, never the currently open server's.
 */
@Composable
internal fun ThreadActionCardSpecSeatRequestSheet(
    state: ThreadActionCardSpecSeatRequestState,
    onOpenWeb: () -> Unit,
    onDismiss: () -> Unit,
) {
    val names = LocalThreadActionCardNames.current
    val someone = stringResource(Res.string.action_card_question_someone)
    val requesterName =
        state.card.requesterUserId?.let { names.name(ThreadActionCardEntityKind.Human, it) }
            ?.takeIf { it.isNotBlank() }
            ?: someone
    val title =
        if (state.seatsShort == 1) {
            stringResource(Res.string.action_card_seats_add_title_one, state.seatsShort)
        } else {
            stringResource(Res.string.action_card_seats_add_title_other, state.seatsShort)
        }
    val shortLine =
        if (state.seatsShort == 1) {
            stringResource(Res.string.action_card_seats_add_short_one, state.seatsShort)
        } else {
            stringResource(Res.string.action_card_seats_add_short_other, state.seatsShort)
        }
    val purposeLine =
        when (val purpose = state.card.seatsAddPurpose) {
            is SeatsAddPurpose.AgentCreate ->
                stringResource(Res.string.action_card_seats_add_purpose_agent, purpose.name)
            SeatsAddPurpose.AssistantCreate ->
                stringResource(Res.string.action_card_seats_add_purpose_assistant, requesterName)
            is SeatsAddPurpose.Invite -> {
                val inviteCount = ((state.needTenths ?: 0L) / PRO_AGENT_SEAT_BLOCK_SIZE).toInt().coerceAtLeast(1)
                if (inviteCount == 1) {
                    stringResource(Res.string.action_card_seats_add_purpose_invite_one, inviteCount)
                } else {
                    stringResource(Res.string.action_card_seats_add_purpose_invite_other, inviteCount)
                }
            }
            is SeatsAddPurpose.MemberPromote ->
                stringResource(Res.string.action_card_seats_add_purpose_person, purpose.name)
            is SeatsAddPurpose.Join ->
                stringResource(Res.string.action_card_seats_add_purpose_person, purpose.name)
            null -> null
        }
    val sumNote =
        stringResource(
            if (state.pricing.agentsTakeSeats) {
                Res.string.action_card_seats_add_sum_note
            } else {
                Res.string.action_card_seats_add_sum_note_person
            }
        )
    RaftDesignSystemTheme {
        RaftDialogSheet(
            onDismissRequest = onDismiss,
            title = title,
            commitLabel = stringResource(Res.string.upgrade_dialog_seats_continue),
            onCommit = onOpenWeb,
            commitEnabled = !state.card.isExecuted && !state.card.isFrozen && !state.card.hasEnded,
            commitVariant = RaftButtonVariant.Primary,
            closeLabel = stringResource(Res.string.common_close),
            cancelLabel = stringResource(Res.string.common_cancel),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RaftText(
                    text = shortLine,
                    style = RaftTheme.typography.subhead,
                    color = RaftTheme.colors.foreground,
                )
                if (purposeLine != null) {
                    RaftText(
                        text = purposeLine,
                        style = RaftTheme.typography.callout,
                        color = RaftTheme.colors.foreground,
                    )
                }
                RaftText(
                    text = sumNote,
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundHint,
                )
            }
        }
    }
}

/**
 * What an action card form's pickers choose from on a thread page (A3's [ActionCardFormCandidates]):
 * the card's server and channel members, and the Home sidebar's channels. `scope: "joined"` is
 * the joined ones; `scope: "visible"` has no wider list on this device, so it is every row Home
 * holds (the server checks visibility on submit, 422 `not_found` / `not_allowed`).
 */
internal fun threadActionCardFormCandidates(
    serverMembers: List<MemberProfile>,
    channelMembers: List<MemberProfile>,
    channels: List<HomeChannelRow>,
    loungesEnabled: Boolean = false,
    knownLounges: Collection<build.raft.app.data.RaftAgentLounge> = emptyList(),
    serverId: String? = null,
    serverPublicPageLive: Boolean = false,
    formatLoungeTitle: (String?) -> String = ::agentLoungeTitleNow,
): ActionCardFormCandidates {
    val rows =
        channels
            .filter {
                (it.kind == ConversationKind.Channel || it.kind == ConversationKind.Joint) &&
                    !it.archived &&
                    it.loungeAgentId.isNullOrBlank() &&
                    !build.raft.app.data.isAgentLoungeSlug(it.name)
            }
            .map { row ->
            row.joined to
                RaftForwardTargetPickerItem(
                    stableKey = row.channelId.value,
                    title = row.name.removePrefix("#"),
                    subtitle = "",
                    visualKind =
                        when {
                            row.kind == ConversationKind.Joint || row.channelType?.trim()?.lowercase() == "joint" -> RaftForwardTargetVisualKind.JointChannel
                            row.channelType?.trim()?.lowercase() == "private" -> RaftForwardTargetVisualKind.PrivateChannel
                            else -> RaftForwardTargetVisualKind.PublicChannel
                        },
                    payload = row.channelId.value,
                    cacheServerId = serverId,
                    channelId = row.channelId.value,
                    serverPublicPageLive = serverPublicPageLive,
                )
        }
    val loungeRows =
        if (!loungesEnabled || knownLounges.isEmpty()) {
            emptyList()
        } else {
            val membersById = serverMembers.associateBy { it.id.value }
            knownLounges
                .asSequence()
                .filter { !it.archived && it.channelId.value.isNotBlank() && it.agentId.isNotBlank() }
                .distinctBy { it.channelId.value }
                .map { lounge ->
                    val member = membersById[lounge.agentId]
                    val agentName =
                        member?.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: lounge.displayAgentName
                    val title = formatLoungeTitle(agentName)
                    lounge.postable to
                        RaftForwardTargetPickerItem(
                            stableKey = lounge.channelId.value,
                            title = title,
                            subtitle = "",
                            visualKind = RaftForwardTargetVisualKind.AgentLounge,
                            avatarWireValue = member?.avatarWireValueForRenderedAvatar(),
                            cacheMemberKind = MemberKind.Agent,
                            cacheMemberId = lounge.agentId,
                            cacheServerId = serverId,
                            payload = lounge.channelId.value,
                        )
                }
                .sortedWith(compareBy<Pair<Boolean, RaftForwardTargetPickerItem<String>>> { it.second.title.lowercase() }.thenBy { it.second.stableKey })
                .toList()
        }
    return ActionCardFormCandidates(
        serverMembers = serverMembers,
        channelMembers = channelMembers,
        joinedChannels = rows.filter { it.first }.map { it.second } + loungeRows.filter { it.first }.map { it.second },
        visibleChannels = rows.map { it.second } + loungeRows.map { it.second },
    )
}

/** Whether the card's body or result names a computer (a Field of computer refs, an EntityRef, a Msg param). */
internal fun ActionCardSpecCard.referencesComputer(): Boolean {
    fun ActionCardSpecMsg.msgNames(): Boolean =
        params.orEmpty().values.any { (it as? ActionCardSpecMsgParam.Entity)?.ref?.kind == ActionCardSpecEntityKind.Computer }
    fun ActionCardSpecContent.contentNames(): Boolean = (this as? ActionCardSpecContent.Message)?.msg?.msgNames() == true
    fun ActionCardSpecTree.treeNames(): Boolean =
        elements.values.any { element ->
            when (element) {
                is ActionCardSpecDisplayElement.Field ->
                    element.label.msgNames() ||
                        (element.value as? ActionCardSpecFieldValue.Entities)?.refs?.any { it.kind == ActionCardSpecEntityKind.Computer } == true ||
                        (element.value as? ActionCardSpecFieldValue.Message)?.msg?.msgNames() == true
                is ActionCardSpecDisplayElement.EntityRef -> element.ref.kind == ActionCardSpecEntityKind.Computer
                is ActionCardSpecDisplayElement.Text -> element.text.contentNames()
                is ActionCardSpecDisplayElement.Notice -> element.text.msgNames()
                else -> false
            }
        }
    val formsNameComputer =
        forms.orEmpty().values.any { form ->
            form.buttonsNote?.msgNames() == true ||
                form.buttons.orEmpty().any { button ->
                    val confirm = button.confirm
                    confirm != null && (confirm.title.msgNames() || confirm.lines.any { it.msgNames() })
                }
        }
    return title.msgNames() || spec.treeNames() || result?.treeNames() == true || formsNameComputer
}
