package build.raft.app.thread

import build.raft.designsystem.haptics.RaftHaptics
import build.raft.app.MemberDetailIdentity
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.resources.*
import build.raft.app.settings.RaftUpgradeGate
import build.raft.app.settings.matches
import build.raft.app.settings.raftUpgradeCardGate
import build.raft.app.settings.settingsBillingOffersUpgrade
import build.raft.app.settle
import build.raft.app.traceId
import build.raft.app.data.ActionCardCloseOutcome
import build.raft.app.data.AgentMigrateActionCardType
import build.raft.app.data.AgentMigrateBatchActionCardType
import build.raft.app.data.AgentCreateExternalActionCardType
import build.raft.app.data.ChannelInviteExternalActionCardType
import build.raft.app.data.ConnectMcpActionCardType
import build.raft.app.data.EXTERNAL_AGENT_CARD_STEP_UP_ACTION
import build.raft.app.data.ExternalInviteAddressesOutcome
import build.raft.app.data.PlanUpgradeActionCardType
import build.raft.app.data.ProPricing
import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.QuestionAskActionCardType
import build.raft.app.data.SeatRequestCheckOutcome
import build.raft.app.data.SeatRequestCompleteOutcome
import build.raft.app.data.SeatsAddActionCardType
import build.raft.app.data.SecondFactorStepUpCoordinator
import build.raft.app.data.SecondFactorStepUpOutcome
import build.raft.app.data.ScreenError
import build.raft.app.data.ActionCardFormIssue
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecConfirm
import build.raft.app.data.ActionCardSpecEmphasis
import build.raft.app.data.ActionCardSpecForm
import build.raft.app.data.ActionCardSpecFormButton
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecNavigateTarget
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.CardStack
import build.raft.app.data.DataResult
import build.raft.app.data.ExecuteActionFormBody
import build.raft.app.data.FeedbackSubmitActionCardType
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.actionCardHttpStatusOrNull
import build.raft.app.data.resolvedMcpServerId
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.expiredAsOf
import build.raft.app.data.isActionCardExpiredRefusal
import build.raft.app.data.isAmbiguousActionCloseTransportFailure
import build.raft.app.data.isConnectMcpAction
import build.raft.app.data.markedExpired
import build.raft.app.data.isFeedbackSubmitAction
import build.raft.app.data.isInstallMarketplaceAppAction
import build.raft.app.data.isInviteExternalAction
import build.raft.app.data.seatRequestEffectiveSeatsShort
import build.raft.app.data.seatsAddPurposeTenths
import build.raft.app.data.stripActionCardSpec
import build.raft.app.get
import build.raft.app.matches
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.parseConversationKindOrNull
import build.raft.app.settings.raftFeedbackCardEntryEnabled
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// Which card renders (task #39, A4).

/**
 * The spec card to draw for [this] card (web `ActionCard` + `readActionCardSpec`), or null for the
 * view-only fallback ([ThreadActionCardView], matching web `UnknownActionCard`): the card has no
 * `presentation.card` this App can read (A1's read parse; an unknown catalog or a card that fails
 * it is already null). Every card with a readable spec renders from it (including
 * `integration:connect_mcp`, whose native picker or account-model seam mounts underneath regardless
 * of `mcp_personal_accounts`, D5 cleanup). Stripped to [capabilities], every button this App cannot
 * run becomes "Open in web". A result's "View in Settings" (`open feedback_ticket`) stays only when
 * [feedbackTicketVisible] ([showsFeedbackTicket]); otherwise it is removed, and the viewer sees the
 * summary alone (S0.3: hidden, not "Open in web").
 */
internal fun ThreadActionCard.actionCardSpecToRender(
    capabilities: Collection<String>,
    feedbackTicketVisible: Boolean = false,
    offersUpgrade: Boolean = settingsBillingOffersUpgrade(),
): ActionCardSpecCard? {
    val read = presentationCard ?: return null
    // iOS view-only Billing: a seat request's Add Seats or a Pro request's Upgrade would strip to
    // "Open in web", a way to buy in the browser. They are kept as "View your plan" instead
    // (labelled by the view, routed by threadActionCardSpecPress to the view-only Plan & Billing).
    val cardCapabilities =
        actionCardSpecCapabilitiesFor(capabilities) +
            if (offersUpgrade) emptyList() else ActionCardSpecUpgradeIntents.map { it.capability }
    val stripped = stripActionCardSpec(read, cardCapabilities) ?: return null
    return if (feedbackTicketVisible) stripped else stripped.withoutFeedbackTicketButtons()
}

/**
 * Whether the viewer may follow a done `feedback:submit` card to its ticket (S0.3, slock #11381
 * `docs/development/action-card-forms.md`): the card is done with a `product-feedback` result,
 * the viewer ([viewerUserId]) is the one who sent it (`executedByUserId`), and the ticket was
 * filed into this App's own Hands app (`result.source` == [clientOs], `android` / `ios`:
 * `featureFlagClientOs`). A ticket is read only through its own app; it opens in the native
 * Settings › Feedback ticket page.
 */
internal fun ThreadActionCard.showsFeedbackTicket(viewerUserId: String?, clientOs: String): Boolean {
    if (!isExecuted || !isFeedbackSubmitAction()) return false
    if (resultKind != "product-feedback") return false
    val viewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val source = resultSource ?: return false
    return executedByUserId == viewer && clientOs.isNotBlank() && source == clientOs
}

/**
 * [this] without the result buttons that `open` `feedback_ticket`: removed from the elements and
 * from every Stack's children. A result whose root was such a button is dropped. Other result
 * intents (such as `migrate_agent_batch_progress`) are gated by their own viewer access check in
 * [ThreadActionCardSpecView].
 */
internal fun ActionCardSpecCard.withoutFeedbackTicketButtons(): ActionCardSpecCard {
    val tree = result ?: return this
    val removed =
        tree.elements.filterValues { node ->
            node is ActionCardSpecButton &&
                (node.action as? ActionCardSpecAction.Open)?.intent == ActionCardSpecIntent.FeedbackTicket
        }.keys
    if (removed.isEmpty()) return this
    if (tree.root in removed) return copy(result = null)
    val elements =
        tree.elements.filterKeys { it !in removed }.mapValues { (_, node) ->
            if (node is CardStack && node.children.orEmpty().any { it in removed }) node.copy(children = node.children.orEmpty().filterNot { it in removed }) else node
        }
    return copy(result = ActionCardSpecTree(tree.root, elements))
}

/** Whether [this] tree contains any Button matching [predicate] (web `treeHasButton`, schemaVersion 11). */
internal fun ActionCardSpecTree.hasButton(predicate: (ActionCardSpecAction) -> Boolean): Boolean =
    elements.values.any { node -> node is ActionCardSpecButton && predicate(node.action) }

/**
 * Fallback `StepUpAction` key (slock `stepUpGate.ts` `STEP_UP_ACTIONS`) for each `step_up` card
 * kind of slock `services/actionCardSecondFactor.ts` `ACTION_CARD_SECOND_FACTOR`, used when an
 * older server's 403 omits `action`. Since slock#19823, newer servers send `action` (including
 * `"approval"` for `approver` kinds) in the 403 itself; `approver` kinds stay absent here so older
 * servers (which refuse `"approval"` with 400 `invalid_action`) do not offer Continue in browser.
 */
internal val ActionCardExecuteStepUpActions: Map<String, String> =
    mapOf(
        // Hands the new agent's login to its proposer, as minting an agent key (schemaVersion 15 Create agent).
        AgentCreateExternalActionCardType to EXTERNAL_AGENT_CARD_STEP_UP_ACTION,
        // Registers an app and hands its new client secret to the requesting agent.
        "integration:register_app" to "integration_app_register",
    )

/** [ActionCardExecuteStepUpActions] for this card's type (case-insensitive, as card types compare), else null. */
internal fun ThreadActionCard.executeStepUpAction(): String? =
    ActionCardExecuteStepUpActions.entries.firstOrNull { (kind, _) -> type.equals(kind, ignoreCase = true) }?.value

/** The `open` intents that lead to buying: the upgrade dialog and a seat request's Add Seats. */
internal val ActionCardSpecUpgradeIntents: Set<ActionCardSpecIntent> = setOf(ActionCardSpecIntent.UpgradeDialog, ActionCardSpecIntent.AddSeats)

/** The buttons that `open` an upgrade intent ([ActionCardSpecUpgradeIntents]) labelled [label], in the card and its result. */
internal fun ActionCardSpecCard.withUpgradeButtonsLabelled(label: ActionCardSpecMsg): ActionCardSpecCard {
    fun relabel(tree: ActionCardSpecTree) =
        tree.copy(
            elements = tree.elements.mapValues { (_, node) ->
                if (node is ActionCardSpecButton && node.action.opensUpgrade) node.copy(label = label) else node
            },
        )
    return copy(spec = relabel(spec), result = result?.let(::relabel))
}

/** An `open` of an upgrade intent ([ActionCardSpecUpgradeIntents]). */
internal val ActionCardSpecAction.opensUpgrade: Boolean
    get() = (this as? ActionCardSpecAction.Open)?.intent in ActionCardSpecUpgradeIntents

/**
 * [capabilities] for this card: an `intent.*` only for the intent whose native path is this card's
 * type ([typedActionType]). The App's native paths are per type (the typed card's button), so an
 * `open` for another type's dialog strips to "Open in web" with that label, not a button that
 * keeps its own label and quietly opens the browser.
 */
internal fun ThreadActionCard.actionCardSpecCapabilitiesFor(capabilities: Collection<String>): List<String> =
    capabilities.filter { capability ->
        val intent = ActionCardSpecIntent.entries.firstOrNull { it.capability == capability } ?: return@filter true
        intent.typedActionType()?.equals(type, ignoreCase = true) == true
    }

/** The card type whose existing native path an `open` intent runs; null for one the App has none for. */
internal fun ActionCardSpecIntent.typedActionType(): String? =
    when (this) {
        ActionCardSpecIntent.CreateChannel -> "channel:create"
        ActionCardSpecIntent.AddMembers -> "channel:add_member"
        ActionCardSpecIntent.CreateAgent -> "agent:create"
        ActionCardSpecIntent.FeedbackForm -> FeedbackSubmitActionCardType
        // A done feedback card's "View in Settings" (S0.3): Settings › Feedback on the ticket.
        ActionCardSpecIntent.FeedbackTicket -> FeedbackSubmitActionCardType
        ActionCardSpecIntent.AddSeats -> SeatsAddActionCardType
        ActionCardSpecIntent.MigrateAgent -> AgentMigrateActionCardType
        ActionCardSpecIntent.MigrateAgentBatch -> AgentMigrateBatchActionCardType
        ActionCardSpecIntent.MigrateAgentBatchProgress -> AgentMigrateBatchActionCardType
        ActionCardSpecIntent.InviteExternal -> ChannelInviteExternalActionCardType
        ActionCardSpecIntent.UpgradeDialog -> PlanUpgradeActionCardType
        // schemaVersion 12 (slock #18291, #wg-apps-ux:#63): Connect my account opens the native
        // personal MCP Connect / Agent Choice dialog on addressed `integration:connect_mcp` cards.
        ActionCardSpecIntent.McpAccountConnect -> ConnectMcpActionCardType
        // schemaVersion 13 / 14 (slock #18640 / #18647): the external agent dialog and the done card's Cancel login.
        ActionCardSpecIntent.CreateExternalAgent -> AgentCreateExternalActionCardType
        ActionCardSpecIntent.CancelExternalAgentLogin -> AgentCreateExternalActionCardType
    }

/** The store's refusal for a card that ended ([threadActionCardCommitBlockedByEnd]); nothing ran. */
internal const val ActionCardEndedErrorCode = "action_card_ended"

/**
 * Whether a tap on [card]'s button (ThreadPage `commitActionCard`) must do nothing because the card
 * ended: expired by its state or past its `expiresAt` at [nowMillis], or withdrawn. Then no run
 * starts and no create-agent dialog opens; create-channel and add-members, which create first
 * and then mark the card executed, don't start either. Mark-executed itself never expires, so a
 * dialog opened in time still finishes.
 */
internal fun threadActionCardCommitBlockedByEnd(card: ThreadActionCard, nowMillis: Long): Boolean =
    !card.isExecuted && card.expiredAsOf(nowMillis).hasEnded

/** A Button that changes the card (as opposed to a link or viewer's own account connect). A result intent only views what the result names. */
internal val ActionCardSpecAction.changesCard: Boolean
    get() = this is ActionCardSpecAction.Execute || this is ActionCardSpecAction.OpenForm ||
        (this is ActionCardSpecAction.Open && !intent.resultOnly && intent != ActionCardSpecIntent.McpAccountConnect)

/** The Button [elementId] of the rendered card: in its body, else in its result. */
internal fun ActionCardSpecCard.button(elementId: String): ActionCardSpecButton? =
    spec.element(elementId) as? ActionCardSpecButton ?: result?.element(elementId) as? ActionCardSpecButton

/** What a tap on a spec card Button does ([threadActionCardSpecPress]). */
internal sealed interface ThreadActionCardSpecPress {
    /** Nothing: no such button, it is disabled, or the card can't change now. */
    data object Ignore : ThreadActionCardSpecPress

    /**
     * The typed card's path (ThreadPage `commitActionCard`): an `open` intent's native dialog or
     * run, as the typed card's button does today; and any button that changes a card waiting on
     * Confirm again, which reconfirms it (web: an execute on such a card is Confirm again).
     */
    data object Typed : ThreadActionCardSpecPress

    /** The store runs it: an execute, an execute behind a confirm, a form. */
    data object Store : ThreadActionCardSpecPress

    data class Navigate(val target: ActionCardSpecNavigateTarget) : ThreadActionCardSpecPress

    /** A public HTTPS URL outside Raft, opened as every other link. */
    data class OpenUrl(val url: String) : ThreadActionCardSpecPress

    /** This message's web link, in the browser. */
    data object OpenInWeb : ThreadActionCardSpecPress

    /** iOS view-only Billing: an Add Seats / Upgrade button, "View your plan", opens Plan & Billing. */
    data object ViewPlan : ThreadActionCardSpecPress

    /**
     * `open upgrade_dialog` on a `plan:upgrade` card when the platform offers upgrades (Android /
     * Compose Desktop; never iOS, which routes to [ViewPlan]): opens the native [RaftUpgradeDialog]
     * for [gate] (fallback [RaftUpgradeGate.General]).
     */
    data class OpenUpgradeDialog(val gate: RaftUpgradeGate) : ThreadActionCardSpecPress

    /**
     * `open feedback_ticket` (S0.3): Settings › Feedback on [ticketId], the done card's
     * `result.ticketId`; null (none, or not a UUID) opens the feedback list.
     */
    data class OpenFeedbackTicket(val ticketId: String?) : ThreadActionCardSpecPress

    /**
     * `open migrate_agent_batch_progress` (schemaVersion 11): opens the running batch's live
     * progress dialog from `action.batchId`.
     */
    data object OpenMigrateAgentBatch : ThreadActionCardSpecPress

    /**
     * `open mcp_account_connect` (schemaVersion 12, `slock#18291`): opens the native personal MCP
     * Connect or Agent Choice dialog from `action.mcpServerId` / `action.agentId`. Does not change
     * the card; works on prepared, frozen, and reconfirm-required cards for any viewer.
     */
    data object OpenMcpAccountConnect : ThreadActionCardSpecPress

    /**
     * `open create_external_agent` (schemaVersion 13, slock #18640) on a live `agent:create_external`
     * card: opens the native external agent dialog prefilled from the card.
     */
    data object OpenCreateExternalAgent : ThreadActionCardSpecPress

    /**
     * `open cancel_external_agent_login` (schemaVersion 14, slock #18647) in a done
     * `agent:create_external` card's result: asks, then cancels the waiting login.
     */
    data object CancelExternalAgentLogin : ThreadActionCardSpecPress
}

private val FEEDBACK_TICKET_UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/** A ticket id Settings › Feedback can open (a UUID, per S0.3), else null: the list. */
internal fun feedbackTicketIdOrNull(raw: String?): String? = raw?.trim()?.takeIf { FEEDBACK_TICKET_UUID.matches(it) }

/**
 * Routes a tap on Button [elementId] of the rendered [spec] of [card] (spec §3.3, web
 * `ActionCardSpecButton`). Links always work; a Button that changes the card does nothing on a
 * done, frozen or ended card, and an `open` intent whose native path is for another type (or none) opens
 * in web, as strip would have.
 */
internal fun threadActionCardSpecPress(
    card: ThreadActionCard,
    spec: ActionCardSpecCard,
    elementId: String,
    viewerServerId: String? = null,
    offersUpgrade: Boolean = settingsBillingOffersUpgrade(),
): ThreadActionCardSpecPress {
    val button = spec.button(elementId) ?: return ThreadActionCardSpecPress.Ignore
    if (button.disabledReason != null) return ThreadActionCardSpecPress.Ignore
    val buttonAction = button.action
    // Viewing the plan changes nothing, so it works on a done or frozen card too.
    if (!offersUpgrade && buttonAction.opensUpgrade) return ThreadActionCardSpecPress.ViewPlan
    // A result intent views the done card's result: it works on a done card, where every button
    // that changes the card is gone. Only on the card type it belongs to.
    if (buttonAction is ActionCardSpecAction.Open && buttonAction.intent.resultOnly) {
        return if (card.isExecuted && buttonAction.intent.typedActionType()?.equals(card.type, ignoreCase = true) == true) {
            when (buttonAction.intent) {
                ActionCardSpecIntent.FeedbackTicket ->
                    ThreadActionCardSpecPress.OpenFeedbackTicket(feedbackTicketIdOrNull(card.resultTicketId))
                ActionCardSpecIntent.MigrateAgentBatchProgress ->
                    ThreadActionCardSpecPress.OpenMigrateAgentBatch
                ActionCardSpecIntent.CancelExternalAgentLogin ->
                    ThreadActionCardSpecPress.CancelExternalAgentLogin
                else -> ThreadActionCardSpecPress.OpenInWeb
            }
        } else {
            ThreadActionCardSpecPress.OpenInWeb
        }
    }
    // `open mcp_account_connect` (schemaVersion 12, slock #18291): connects the viewer's own
    // account without modifying the card, so it works on prepared, frozen, and reconfirm-required
    // cards for any viewer (hidden/ignored once executed or ended; OpenInWeb without app/agent).
    if (buttonAction is ActionCardSpecAction.Open && buttonAction.intent == ActionCardSpecIntent.McpAccountConnect) {
        return when {
            card.isExecuted || card.hasEnded -> ThreadActionCardSpecPress.Ignore
            !card.isConnectMcpAction() || card.resolvedMcpServerId == null || card.agentId.isNullOrBlank() ->
                ThreadActionCardSpecPress.OpenInWeb
            else -> ThreadActionCardSpecPress.OpenMcpAccountConnect
        }
    }
    return when (val action = buttonAction) {
        is ActionCardSpecAction.Navigate ->
            if (actionCardTargetOnViewerServer(action.target, card.sourceServerId, viewerServerId)) {
                ThreadActionCardSpecPress.Navigate(action.target)
            } else {
                ThreadActionCardSpecPress.Ignore
            }
        is ActionCardSpecAction.NavigateUrl -> ThreadActionCardSpecPress.OpenUrl(action.url)
        ActionCardSpecAction.OpenInWeb, is ActionCardSpecAction.Unsupported -> ThreadActionCardSpecPress.OpenInWeb
        ActionCardSpecAction.Close ->
            if (card.isExecuted || card.isFrozen || card.hasEnded || card.needsReconfirmation) {
                ThreadActionCardSpecPress.Ignore
            } else {
                ThreadActionCardSpecPress.Store
            }
        is ActionCardSpecAction.Execute, is ActionCardSpecAction.OpenForm, is ActionCardSpecAction.Open ->
            when {
                // An ended card (expired, by state or past `expiresAt`; withdrawn) runs nothing and opens no dialog.
                card.isExecuted || card.isFrozen || card.hasEnded -> ThreadActionCardSpecPress.Ignore
                card.needsReconfirmation -> ThreadActionCardSpecPress.Typed
                // A feedback card's form (the server's `open_form`, form.v1) would be filed by the
                // server from the execute request, without the app's version, device or diagnostics
                // archive. The App opens its own feedback form on the card's draft instead, which
                // sends them as Settings › Feedback does and completes the card
                // (POST /api/product-feedback with action_card_message_id).
                card.isFeedbackSubmitAction() && raftFeedbackCardEntryEnabled(viewerServerId) -> ThreadActionCardSpecPress.Typed
                // An install card renders from its `presentation.card` spec, but every execute or
                // open_form button opens the native record-based install confirmation
                // (`ThreadInstallAppActionDialog`, slock #13189 / #13217) rather than running the
                // spec's generic confirm or bare execute.
                card.isInstallMarketplaceAppAction() &&
                    (action is ActionCardSpecAction.Execute || action is ActionCardSpecAction.OpenForm) ->
                    ThreadActionCardSpecPress.Typed
                action is ActionCardSpecAction.Open && action.intent == ActionCardSpecIntent.AddSeats ->
                    if (card.type.equals(SeatsAddActionCardType, ignoreCase = true)) {
                        ThreadActionCardSpecPress.Store
                    } else {
                        ThreadActionCardSpecPress.OpenInWeb
                    }
                // schemaVersion 13 (slock #18640): the native external agent dialog, on its own card type only.
                action is ActionCardSpecAction.Open && action.intent == ActionCardSpecIntent.CreateExternalAgent ->
                    if (card.type.equals(AgentCreateExternalActionCardType, ignoreCase = true)) {
                        ThreadActionCardSpecPress.OpenCreateExternalAgent
                    } else {
                        ThreadActionCardSpecPress.OpenInWeb
                    }
                action is ActionCardSpecAction.Open && action.intent == ActionCardSpecIntent.InviteExternal ->
                    if (card.type.equals(ChannelInviteExternalActionCardType, ignoreCase = true)) {
                        ThreadActionCardSpecPress.Store
                    } else {
                        ThreadActionCardSpecPress.OpenInWeb
                    }
                action is ActionCardSpecAction.Open && action.intent == ActionCardSpecIntent.UpgradeDialog ->
                    if (card.type.equals(PlanUpgradeActionCardType, ignoreCase = true)) {
                        ThreadActionCardSpecPress.OpenUpgradeDialog(raftUpgradeCardGate(action.gate))
                    } else {
                        ThreadActionCardSpecPress.OpenInWeb
                    }
                action is ActionCardSpecAction.Open ->
                    if (action.intent.typedActionType()?.equals(card.type, ignoreCase = true) == true) {
                        ThreadActionCardSpecPress.Typed
                    } else {
                        ThreadActionCardSpecPress.OpenInWeb
                    }
                else -> ThreadActionCardSpecPress.Store
            }
    }
}

/**
 * The [RaftMessageLink] of [message] on this page, by the rules of [threadMessagePermalink]: a reply
 * in a thread links to its parent's channel with `thread=`; a DM is `/dm/`. Null without a slug
 * or a channel.
 */
internal fun RaftThreadScreenPayload.threadMessageLink(messageId: String, serverSlug: String?): RaftMessageLink? {
    val slug = serverSlug?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val id = messageId.trim().takeIf { it.isNotBlank() } ?: return null
    val replyParentMessageId =
        if (surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
            originParentMessageId?.takeIf { it.isNotBlank() } ?: parentMessageId?.takeIf { it.isNotBlank() }
        } else {
            null
        }
    val channel =
        if (replyParentMessageId != null) {
            parentChannelId?.takeIf { it.isNotBlank() }
        } else {
            sourceThreadId?.takeIf { it.isNotBlank() }
                ?: streamChannelId?.takeIf { it.isNotBlank() }
                ?: parentChannelId?.takeIf { it.isNotBlank() }
        } ?: return null
    val dm =
        if (replyParentMessageId != null) {
            parseConversationKindOrNull(parentChannelKind) == ConversationKind.DirectMessage
        } else {
            surfaceKind == RaftThreadSurfaceKind.DirectMessage || parseConversationKindOrNull(channelKind) == ConversationKind.DirectMessage
        }
    return RaftMessageLink(
        serverSlug = slug,
        routeKind = if (dm) ConversationKind.DirectMessage else ConversationKind.Channel,
        channelId = channel,
        messageId = id,
        threadParentMessageId = replyParentMessageId,
    )
}

/**
 * Whether a navigate target is on the viewer's server, so the App can open it (web
 * `isOnViewerServer`): its own server, else the card's, else the viewer's; never without a viewer
 * server. A target elsewhere is a disabled Button, as on the web.
 */
internal fun actionCardTargetOnViewerServer(target: ActionCardSpecNavigateTarget, cardSourceServerId: String?, viewerServerId: String?): Boolean {
    if (viewerServerId.isNullOrBlank()) return false
    return (target.serverId ?: cardSourceServerId ?: viewerServerId) == viewerServerId
}

/** A Button the frame shows disabled for this viewer: a navigate to another server's entity. */
internal fun ActionCardSpecButton.actionCardSpecLinkNavigable(cardSourceServerId: String?, viewerServerId: String?): Boolean =
    (action as? ActionCardSpecAction.Navigate)?.let { actionCardTargetOnViewerServer(it.target, cardSourceServerId, viewerServerId) } ?: true

/**
 * A `navigate` Button's target, opened natively (web `useActionCardNavigate().toTarget`): a channel
 * by id, an agent's or a person's profile, a message through the in-app permalink route, a task as
 * the task list opens it. Only a target on the viewer's server opens (web
 * `useIsNavigableTarget`); the App has no route into another server's entity.
 */
internal fun openActionCardSpecTarget(
    target: ActionCardSpecNavigateTarget,
    cardSourceServerId: String?,
    viewerServerId: String?,
    serverSlug: String?,
    isDirectMessageChannel: (channelId: String) -> Boolean,
    onOpenUrl: (String) -> Unit,
    onOpenChannel: (String) -> Unit,
    onOpenMember: (MemberDetailIdentity) -> Unit,
    onOpenTask: (String) -> Unit,
) {
    if (!actionCardTargetOnViewerServer(target, cardSourceServerId, viewerServerId)) return
    val server = viewerServerId
    when (target.kind) {
        ActionCardSpecNavigateTarget.Kind.Channel -> onOpenChannel(target.id)
        ActionCardSpecNavigateTarget.Kind.Agent ->
            onOpenMember(MemberDetailIdentity(MemberId(target.id), MemberKind.Agent, server?.let(::ServerId)))
        ActionCardSpecNavigateTarget.Kind.User ->
            onOpenMember(MemberDetailIdentity(MemberId(target.id), MemberKind.Human, server?.let(::ServerId)))
        ActionCardSpecNavigateTarget.Kind.Message -> {
            val channelId = target.channelId ?: return
            val slug = serverSlug?.trim()?.takeIf { it.isNotBlank() } ?: return
            // The production origin is one the in-app permalink route always takes.
            val routeKind = if (isDirectMessageChannel(channelId)) ConversationKind.DirectMessage else ConversationKind.Channel
            buildRaftMessageLink(RaftMessageLink(slug, routeKind, channelId, messageId = target.id), webUrl = null)
                ?.let(onOpenUrl)
        }
        ActionCardSpecNavigateTarget.Kind.Task -> onOpenTask(target.id)
    }
}

// ---------------------------------------------------------------------------
// Store.

/** Why the last action of a card failed, as the frame or a sheet says it. */
internal sealed interface ThreadActionCardSpecError {
    /** The server's words when it gave any, else the generic "Failed to execute action". */
    data class Failed(val serverMessage: String? = null, val traceId: String? = null) : ThreadActionCardSpecError

    /** 422 `FORM_REQUIRED`: the card changed under this view; refresh to get its form. */
    data object FormRequired : ThreadActionCardSpecError

    /**
     * 409 `CONFIRMATION_VERSION_MISMATCH` with the card (slock #18929): the card changed since it
     * was drawn here and is now drawn as it is; check it, then press again. Nothing ran, and
     * nothing is pressed again for the person.
     */
    data object CardChanged : ThreadActionCardSpecError

    /**
     * 429 `feedback_rate_limited`: a feedback card's form over the per-person feedback limit it
     * shares with the feedback dialog. The card stays prepared; [retryAfterSeconds] is the
     * `Retry-After` wait when the answer named one.
     */
    data class FeedbackRateLimited(val retryAfterSeconds: Long? = null, val traceId: String? = null) : ThreadActionCardSpecError

    /**
     * A question card answered on the card whose answer waited for its Undo while the card froze
     * or changed (web `card_changed`, question-card spec §5.10): nothing was sent; the choices stay.
     */
    data object QuestionNotSent : ThreadActionCardSpecError

    /**
     * 422 `FORM_INVALID` on a schemaVersion 16 inline form button (no form fields on screen to
     * attach issues under): rendered on the card or inside the button's confirm dialog.
     */
    data class FormInvalid(
        val issues: List<ActionCardFormIssue>,
        val serverMessage: String? = null,
        val traceId: String? = null,
    ) : ThreadActionCardSpecError

    /**
     * `GET /api/actions/:messageId/external-invite-addresses` returned 404 (slock #16530):
     * the card was handled, declined or expired meanwhile, its flag is off, or the viewer lost access.
     */
    data object InviteExternalUnavailable : ThreadActionCardSpecError
}

internal fun ThreadActionCardSpecError?.traceIdOrNull(): String? =
    when (this) {
        is ThreadActionCardSpecError.Failed -> traceId
        is ThreadActionCardSpecError.FeedbackRateLimited -> traceId
        is ThreadActionCardSpecError.FormInvalid -> traceId
        ThreadActionCardSpecError.FormRequired,
        ThreadActionCardSpecError.CardChanged,
        ThreadActionCardSpecError.QuestionNotSent,
        ThreadActionCardSpecError.InviteExternalUnavailable,
        null -> null
    }

internal const val ACTION_CARD_FEEDBACK_RATE_LIMITED_CODE = "feedback_rate_limited"

/** A non-form execute refusal as the frame or sheet says it: the localized words for known codes, else the server's. */
internal fun ScreenError.toThreadActionCardSpecError(): ThreadActionCardSpecError =
    if (serverCode == ACTION_CARD_FEEDBACK_RATE_LIMITED_CODE) {
        ThreadActionCardSpecError.FeedbackRateLimited(retryAfterSeconds, traceId)
    } else {
        ThreadActionCardSpecError.Failed(serverMessage?.takeIf { it.isNotBlank() }, traceId)
    }

/** The generic confirm before an execute (`confirm.v1`), over the card it confirms. */
internal data class ThreadActionCardSpecConfirmState(
    val messageId: String,
    val elementId: String,
    val card: ThreadActionCard,
    val confirm: ActionCardSpecConfirm,
    /** web: red only for a destructive execute. */
    val destructive: Boolean,
    val submitting: Boolean = false,
    val error: ThreadActionCardSpecError? = null,
)

/** The confirmation dialog opened by a schemaVersion 16 inline form button carrying `confirm`. */
internal data class ThreadActionCardSpecFormButtonConfirmState(
    val messageId: String,
    val elementId: String,
    val card: ThreadActionCard,
    val formId: String,
    val fieldName: String,
    val button: ActionCardSpecFormButton,
    val confirmLabel: ActionCardSpecMsg,
    val submitting: Boolean = false,
    val error: ThreadActionCardSpecError? = null,
)

/** The generic form sheet an `open_form` button opened (`form.v1`, A3's [RaftActionCardFormSheet]). */
internal data class ThreadActionCardSpecFormState(
    val messageId: String,
    val elementId: String,
    val card: ThreadActionCard,
    val formId: String,
    val form: ActionCardSpecForm,
    val values: Map<String, ActionCardFormValue>,
    /** The server's 422 `FORM_INVALID` issues of the last submit. */
    val issues: List<ActionCardFormIssue> = emptyList(),
    /** That 422's trace id, shown once under the issues. */
    val issuesTraceId: String? = null,
    val submitting: Boolean = false,
    /** Any other refusal, as the sheet's banner. */
    val error: ThreadActionCardSpecError? = null,
)

/** The add-seats sheet opened by a `seats:add` card when seats are short (slock #16449, #16453). */
internal data class ThreadActionCardSpecSeatRequestState(
    val messageId: String,
    val elementId: String,
    val card: ThreadActionCard,
    val seatsShort: Int,
    /** The card's server's pricing from `GET /actions/:id/seat-request` (never the open server's). */
    val pricing: ProPricing,
    /** Tenths of a seat the requested purpose takes under [pricing], or null when purpose is absent. */
    val needTenths: Long?,
)

/**
 * The Invite people / Connect servers dialog opened by a `channel:invite_external` card
 * (slock #16530, #16662, #16671). [emails] are held in memory only while the dialog is open and
 * cleared on dismiss.
 */
internal data class ThreadActionCardSpecInviteExternalState(
    val messageId: String,
    val card: ThreadActionCard,
    val emails: List<String>,
)

/**
 * Every spec card of a thread page: which Button runs ([busy], by message), the last failure
 * under each card ([errors]), the open confirm, form, seat-request or external-invite sheet, and
 * which Button handed its card to the typed path ([typedPress]) so the frame can show that one
 * busy while it runs.
 */
internal data class ThreadActionCardSpecState(
    val busy: Map<String, String> = emptyMap(),
    val errors: Map<String, ThreadActionCardSpecError> = emptyMap(),
    val confirm: ThreadActionCardSpecConfirmState? = null,
    val formButtonConfirm: ThreadActionCardSpecFormButtonConfirmState? = null,
    val form: ThreadActionCardSpecFormState? = null,
    val seatRequest: ThreadActionCardSpecSeatRequestState? = null,
    val inviteExternal: ThreadActionCardSpecInviteExternalState? = null,
    val typedPress: Map<String, String> = emptyMap(),
    /** A question card answered on the card (spec §5.9): its choices by message, kept while it scrolls away. */
    val inlineValues: Map<String, Map<String, ActionCardFormValue>> = emptyMap(),
    /** The server's 422 `FORM_INVALID` issues of a card's inline answer, and that 422's trace id, by message. */
    val inlineIssues: Map<String, ThreadActionCardInlineIssues> = emptyMap(),
    /** Cards where `POST /actions/:id/close` answered 403 for this viewer: the spec `close` button is hidden. */
    val closeRefused: Set<String> = emptySet(),
) {
    /** The Button the frame shows busy: the store's run, else the typed path's while it is pending. */
    fun busyElement(messageId: String, typedPending: Boolean): String? =
        busy[messageId] ?: typedPress[messageId]?.takeIf { typedPending }

    /** What one card's frame reads: a card selects only this, so another card's run does not recompose it. */
    fun slice(messageId: String): ThreadActionCardSpecCardSlice =
        ThreadActionCardSpecCardSlice(
            busy = busy[messageId],
            typedPress = typedPress[messageId],
            error = errors[messageId],
            inlineValues = inlineValues[messageId],
            inlineIssues = inlineIssues[messageId]?.issues.orEmpty(),
            inlineIssuesTraceId = inlineIssues[messageId]?.traceId,
            closeRefused = messageId in closeRefused,
        )
}

/** A question card's inline answer refused (422 `FORM_INVALID`): the issues, and the refusal's trace id. */
internal data class ThreadActionCardInlineIssues(
    val issues: List<ActionCardFormIssue>,
    val traceId: String? = null,
)

/** The sheets [ThreadActionCardSpecState] has open: what the page draws over the thread. */
internal data class ThreadActionCardSpecDialogs(
    val confirm: ThreadActionCardSpecConfirmState? = null,
    val formButtonConfirm: ThreadActionCardSpecFormButtonConfirmState? = null,
    val form: ThreadActionCardSpecFormState? = null,
    val seatRequest: ThreadActionCardSpecSeatRequestState? = null,
    val inviteExternal: ThreadActionCardSpecInviteExternalState? = null,
)

/** One card's part of [ThreadActionCardSpecState]. */
internal data class ThreadActionCardSpecCardSlice(
    val busy: String? = null,
    val typedPress: String? = null,
    val error: ThreadActionCardSpecError? = null,
    /** The inline answer's choices so far; null before the first one (the form's defaults). */
    val inlineValues: Map<String, ActionCardFormValue>? = null,
    val inlineIssues: List<ActionCardFormIssue> = emptyList(),
    /** The trace id of the 422 that gave [inlineIssues], while any of them shows. */
    val inlineIssuesTraceId: String? = null,
    /** True after the server answered 403 to a spec `close` on this card: stop offering close. */
    val closeRefused: Boolean = false,
) {
    fun busyElement(typedPending: Boolean): String? = busy ?: typedPress?.takeIf { typedPending }
}

/** Synthetic [ThreadActionCardSpecState.busy] element key while `POST /actions/:id/close` is in flight. */
internal const val ACTION_CARD_CLOSE_ELEMENT_ID: String = "__question_close__"

/** Synthetic [ThreadActionCardSpecState.busy] element keys for `channel:invite_external` frame buttons. */
internal const val ACTION_CARD_INVITE_EXTERNAL_OPEN_ELEMENT_ID: String = "__invite_external_open__"
internal const val ACTION_CARD_INVITE_EXTERNAL_DECLINE_ELEMENT_ID: String = "__invite_external_decline__"
internal const val ACTION_CARD_INVITE_EXTERNAL_RECONFIRM_ELEMENT_ID: String = "__invite_external_reconfirm__"

/** Synthetic [ThreadActionCardSpecState.busy] element key for `integration:connect_mcp` reconfirm button. */
internal const val ACTION_CARD_MCP_CONNECT_RECONFIRM_ELEMENT_ID: String = "__mcp_connect_reconfirm__"

internal sealed interface ThreadActionCardSpecIntent {
    /** A Button [threadActionCardSpecPress] routed to the store, on the card as the thread holds it now. */
    data class Press(val messageId: String, val elementId: String, val card: ThreadActionCard, val spec: ActionCardSpecCard) :
        ThreadActionCardSpecIntent

    /** A Button handed to the typed path: remembered only for the busy spinner. */
    data class TypedPress(val messageId: String, val elementId: String) : ThreadActionCardSpecIntent

    /** The card as the thread now holds it (realtime, an answer): an open confirm or form follows it. */
    data class CardUpdated(val messageId: String, val card: ThreadActionCard) : ThreadActionCardSpecIntent

    data object ConfirmExecute : ThreadActionCardSpecIntent

    data object DismissConfirm : ThreadActionCardSpecIntent

    /** Opens the confirmation dialog for a schemaVersion 16 inline form button carrying `confirm`. */
    data class OpenFormButtonConfirm(
        val messageId: String,
        val elementId: String,
        val card: ThreadActionCard,
        val formId: String,
        val fieldName: String,
        val button: ActionCardSpecFormButton,
        val confirmLabel: ActionCardSpecMsg,
    ) : ThreadActionCardSpecIntent

    /** Confirms and submits the open inline form button confirmation dialog. */
    data object ConfirmFormButton : ThreadActionCardSpecIntent

    /** Dismisses the open inline form button confirmation dialog when not submitting. */
    data object DismissFormButtonConfirm : ThreadActionCardSpecIntent

    /**
     * Submits a schemaVersion 16 inline form button without `confirm` once its 1.5 s Undo wait ends:
     * posts `{ id: formId, values: { [fieldName]: buttonValue } }` identically to the form sheet.
     */
    data class SubmitFormButton(
        val messageId: String,
        val card: ThreadActionCard,
        val formId: String,
        val elementId: String,
        val fieldName: String,
        val buttonValue: String,
    ) : ThreadActionCardSpecIntent

    data class FormValuesChanged(val values: Map<String, ActionCardFormValue>) : ThreadActionCardSpecIntent

    /** The sheet's submit, after its own required / length checks passed. */
    data class SubmitForm(val values: Map<String, ActionCardFormValue>) : ThreadActionCardSpecIntent

    data object DismissForm : ThreadActionCardSpecIntent

    /** A question card answered on the card (spec §5.9): its choices changed. */
    data class InlineValuesChanged(val messageId: String, val values: Map<String, ActionCardFormValue>) : ThreadActionCardSpecIntent

    /**
     * A question card's inline answer, sent once its Undo wait is over (spec §5.10): executes with
     * `{ form: { id: formId, values } }` unless [card] (the card as the thread holds it as it is
     * sent) can no longer be answered. [elementId]: the button the form stands for, shown busy.
     */
    data class SubmitInlineForm(
        val messageId: String,
        val card: ThreadActionCard,
        val formId: String,
        val elementId: String,
        val values: Map<String, ActionCardFormValue>,
    ) : ThreadActionCardSpecIntent

    /**
     * A question card's answerer close (web `useQuestionCardClose`, slock #16473), sent once its
     * 1.5 s Undo wait is over: calls `POST /actions/:messageId/close` unless [card] is no longer
     * `prepared` (answered, withdrawn, expired, closed, frozen).
     */
    data class CloseQuestion(val messageId: String, val card: ThreadActionCard) : ThreadActionCardSpecIntent

    /** "Open in web": [link] (this message on this page) on the Developer environment's web URL, in the browser. */
    data class OpenInWeb(val messageId: String, val link: RaftMessageLink?) : ThreadActionCardSpecIntent

    /** Closes the add-seats sheet without opening the web. */
    data object DismissSeatRequest : ThreadActionCardSpecIntent

    /** Continues the open seat request on the web (closes the sheet and asks the page for the message link). */
    data object OpenSeatRequestInWeb : ThreadActionCardSpecIntent

    /** `channel:invite_external` "Invite people" / "Connect servers" click: fetches addresses on click and opens the dialog. */
    data class OpenInviteExternal(val messageId: String, val card: ThreadActionCard) : ThreadActionCardSpecIntent

    /** `channel:invite_external` "Decline" click: posts `POST /actions/:id/close` immediately (no Undo wait). */
    data class DeclineInviteExternal(val messageId: String, val card: ThreadActionCard) : ThreadActionCardSpecIntent

    /** `channel:invite_external` "Confirm again" click on a `reconfirm_required` card. */
    data class ReconfirmInviteExternal(val messageId: String, val card: ThreadActionCard) : ThreadActionCardSpecIntent

    /** `channel:invite_external` invite sent or server connected: marks the card executed once. */
    data class MarkInviteExternalExecuted(val messageId: String, val card: ThreadActionCard) : ThreadActionCardSpecIntent

    /** Closes the external-invite dialog and clears the fetched addresses from memory. */
    data object DismissInviteExternal : ThreadActionCardSpecIntent

    /** `integration:connect_mcp` "Confirm again" click on a `reconfirm_required` card. */
    data class ReconfirmMcpConnect(val messageId: String, val card: ThreadActionCard) : ThreadActionCardSpecIntent
}

/** One-shot results for the page. */
internal sealed interface ThreadActionCardSpecEffect {
    /**
     * The card was handled elsewhere while its sheet was open: a 409 `ALREADY_EXECUTED`, or the
     * card turning done or frozen under an open confirm or form (realtime). The sheet closed.
     */
    data class AlreadyExecuted(val executedByUserName: String?, val frozen: Boolean = false) : ThreadActionCardSpecEffect

    /** "Open in web" had no link to open (no server slug, or an id a link can't carry). */
    data object OpenInWebFailed : ThreadActionCardSpecEffect

    /** Open the `seats:add` card's message on the web (to buy seats or when an older server lacks `/seat-request`). */
    data class OpenSeatRequestInWeb(val messageId: String) : ThreadActionCardSpecEffect
}

internal class SnapshotThreadActionCardSpecStateFlow(
    initial: ThreadActionCardSpecState = ThreadActionCardSpecState(),
) : StateFlow<ThreadActionCardSpecState> {
    private val backing = MutableStateFlow(initial)
    private val snapshotState = mutableStateOf(initial)

    override val replayCache: List<ThreadActionCardSpecState>
        get() = backing.replayCache

    override val value: ThreadActionCardSpecState
        get() = backing.value

    val snapshotValue: ThreadActionCardSpecState
        get() = snapshotState.value

    override suspend fun collect(collector: FlowCollector<ThreadActionCardSpecState>): Nothing =
        backing.collect(collector)

    fun updateValue(next: ThreadActionCardSpecState) {
        if (next == backing.value) return
        backing.value = next
        Snapshot.withMutableSnapshot {
            snapshotState.value = next
        }
    }
}

/**
 * MVI owner of spec card Buttons on a thread page (spec §3.3-§3.4, web `ActionCardSpecCard`):
 * UI → [dispatch] → [execute] (the repository: `SharedThreadDataSource.executeActionCardSpec`).
 *
 * - execute: runs the card; one action per card at a time; the answer's card is applied
 *   ([applyCard]); a failure stays under the card until its next action.
 * - execute + confirm: opens [ThreadActionCardSpecState.confirm]; only its confirm executes; a
 *   failure stays in the sheet for another try.
 * - open_form: opens [ThreadActionCardSpecState.form] from the form's defaults; submit executes
 *   with `{ form: { id, values } }`. 422 `FORM_INVALID` puts the issues under their fields (or
 *   the banner), 422 `FORM_REQUIRED` says to refresh, 409 `ALREADY_EXECUTED` applies the card it
 *   carries and closes the sheet ([ThreadActionCardSpecEffect.AlreadyExecuted]).
 * - open `add_seats` on a `seats:add` card (slock #16449, #16453): checks `/seat-request`,
 *   completes immediately via `/seats-added` when no seats are short (including agents under
 *   `person_v2`) or the requester can no longer act, else opens [ThreadActionCardSpecState.seatRequest].
 * Links and the typed path never come here ([threadActionCardSpecPress]).
 */
internal class ThreadActionCardSpecStore(
    private val scope: CoroutineScope,
    private val execute: suspend (messageId: String, card: ThreadActionCard, form: ExecuteActionFormBody?) -> DataResult<ActionCardExecuteOutcome>,
    private val applyCard: (messageId: String, card: ThreadActionCard) -> Unit,
    /** Answerer close (`POST /actions/:id/close`, slock #16473) on a `question:ask` card. */
    private val closeQuestion: suspend (messageId: String, card: ThreadActionCard) -> DataResult<ActionCardCloseOutcome> = { _, _ ->
        DataResult.Error(ScreenError(code = "action_card_actions_api_missing", retryable = false))
    },
    /** Spec `close.v1` (`POST /actions/:id/close`, no body, schemaVersion 11). */
    private val closeActionCard: suspend (messageId: String, card: ThreadActionCard) -> DataResult<ActionCardCloseOutcome> = closeQuestion,
    /** Re-reads the card (`GET /messages/context/:id?before=0&after=0`, web `rereadActionCard`) after a 409 close refusal. */
    private val rereadActionCard: suspend (messageId: String) -> ThreadActionCard? = { null },
    /** Pre-payment check (`GET /actions/:id/seat-request`, slock #16449, #16453) on a `seats:add` card. */
    private val checkSeatRequest: suspend (messageId: String, card: ThreadActionCard) -> DataResult<SeatRequestCheckOutcome> = { _, _ ->
        DataResult.Content(SeatRequestCheckOutcome.Unsupported)
    },
    /** Completion (`POST /actions/:id/seats-added`, slock #16449, #16453) on a `seats:add` card. */
    private val completeSeatRequest: suspend (messageId: String, card: ThreadActionCard) -> DataResult<SeatRequestCompleteOutcome> = { _, _ ->
        DataResult.Error(ScreenError(code = "action_card_actions_api_missing", retryable = false))
    },
    /** Address fetch (`GET /actions/:id/external-invite-addresses`, slock #16530) on a `channel:invite_external` card. */
    private val readExternalInviteAddresses: suspend (messageId: String, card: ThreadActionCard) -> DataResult<ExternalInviteAddressesOutcome> = { _, _ ->
        DataResult.Error(ScreenError(code = "action_card_actions_api_missing", retryable = false))
    },
    /** Decline (`POST /actions/:id/close`, slock #16530) on a `channel:invite_external` card. */
    private val declineExternalInvite: suspend (messageId: String, card: ThreadActionCard) -> DataResult<ActionCardCloseOutcome> = { _, _ ->
        DataResult.Error(ScreenError(code = "action_card_actions_api_missing", retryable = false))
    },
    /** Completion (`POST /actions/:id/mark-executed`, slock #16530, #16671) on a `channel:invite_external` card. */
    private val markExternalInvitesExecuted: suspend (messageId: String, card: ThreadActionCard, channelId: String, addresses: Int) -> DataResult<ThreadActionCard> = { _, _, _, _ ->
        DataResult.Error(ScreenError(code = "action_card_actions_api_missing", retryable = false))
    },
    /** Reconfirm (`POST /actions/:id/reconfirm`) on a `reconfirm_required` `channel:invite_external` card. */
    private val reconfirmCard: suspend (messageId: String, card: ThreadActionCard) -> DataResult<ThreadActionCard> = { _, _ ->
        DataResult.Error(ScreenError(code = "action_card_actions_api_missing", retryable = false))
    },
    /** A NoPermission the route handles (session expired): true when it did. */
    private val onNoPermission: (DataResult.NoPermission) -> Boolean = { false },
    /** The Developer environment's web URL (AGENTS.md "Environment Web Link URL Rule"); null is production. */
    private val loadWebUrl: suspend () -> String? = { null },
    /** HostLinkCapability.openUrlInBrowser: the browser, never Raft through App Links. */
    private val openInBrowser: (url: String) -> Unit = {},
    /**
     * "Verify it's you" for an execute refused with 403 `second_factor_step_up_required` (an
     * approver-class card with two-step verification on): verified, the execute runs once more;
     * closed, nothing more runs and nothing is shown.
     */
    private val stepUp: SecondFactorStepUpCoordinator? = null,
    /** The client clock: a card past its `expiresAt` runs nothing from here. */
    private val nowMillis: () -> Long = ::defaultNowMillis,
    /**
     * The person approved the card and it ran: an execute Button (directly or through its
     * confirm) or a question card's answer, answered `executed` (not someone else's earlier run,
     * not an `open_form` sheet). The rating prompt's `action_card_approved` moment.
     */
    private val onApproved: () -> Unit = {},
    /**
     * The person's own decision (an execute, its confirm, a form, a question's answer) buzzes when
     * the server answers, never on the tap: result(true) as the card turns submitted, result(false)
     * on a refusal ([actionCardSettledHaptic], #proj-mobile #467). Null plays none.
     */
    private val haptics: RaftHaptics? = null,
) {
    private val _state = SnapshotThreadActionCardSpecStateFlow()
    val state: StateFlow<ThreadActionCardSpecState> = _state
    private val effectChannel = Channel<ThreadActionCardSpecEffect>(Channel.BUFFERED)
    val effects: Flow<ThreadActionCardSpecEffect> = effectChannel.receiveAsFlow()
    private var dialogToken = 0L
    /** Message id of an open external-invite dialog whose own send/connect just called mark-executed. */
    private var markedInviteExternalMessageId: String? = null
    /** Message ids whose inline submit succeeded and applied a terminal card, latched until [CardUpdated] observes it. */
    private val settledInlineAwaitingCard = mutableSetOf<String>()
    /** Message ids observed in a terminal state via [CardUpdated] so an in-flight close failure never overwrites realtime truth. */
    private val terminalCardIds = mutableSetOf<String>()

    fun dispatch(intent: ThreadActionCardSpecIntent) {
        when (intent) {
            is ThreadActionCardSpecIntent.Press -> press(intent)
            is ThreadActionCardSpecIntent.TypedPress ->
                update { it.copy(typedPress = it.typedPress + (intent.messageId to intent.elementId), errors = it.errors - intent.messageId) }
            is ThreadActionCardSpecIntent.CardUpdated -> cardUpdated(intent.messageId, intent.card)
            ThreadActionCardSpecIntent.ConfirmExecute -> confirmExecute()
            ThreadActionCardSpecIntent.DismissConfirm -> update { if (it.confirm?.submitting == true) it else it.copy(confirm = null) }
            is ThreadActionCardSpecIntent.OpenFormButtonConfirm -> openFormButtonConfirm(intent)
            ThreadActionCardSpecIntent.ConfirmFormButton -> confirmFormButton()
            ThreadActionCardSpecIntent.DismissFormButtonConfirm ->
                update { if (it.formButtonConfirm?.submitting == true) it else it.copy(formButtonConfirm = null) }
            is ThreadActionCardSpecIntent.SubmitFormButton -> submitFormButton(intent)
            is ThreadActionCardSpecIntent.FormValuesChanged ->
                update { current -> current.form?.takeIf { !it.submitting }?.let { current.copy(form = it.copy(values = intent.values)) } ?: current }
            is ThreadActionCardSpecIntent.SubmitForm -> submitForm(intent.values)
            ThreadActionCardSpecIntent.DismissForm -> update { if (it.form?.submitting == true) it else it.copy(form = null) }
            is ThreadActionCardSpecIntent.InlineValuesChanged -> inlineValuesChanged(intent.messageId, intent.values)
            is ThreadActionCardSpecIntent.SubmitInlineForm -> submitInline(intent)
            is ThreadActionCardSpecIntent.CloseQuestion -> closeQuestion(intent)
            is ThreadActionCardSpecIntent.OpenInWeb -> openInWeb(intent.link)
            ThreadActionCardSpecIntent.DismissSeatRequest -> update { it.copy(seatRequest = null) }
            ThreadActionCardSpecIntent.OpenSeatRequestInWeb -> {
                val seatRequest = _state.value.seatRequest ?: return
                update { it.copy(seatRequest = null) }
                effectChannel.trySend(ThreadActionCardSpecEffect.OpenSeatRequestInWeb(seatRequest.messageId))
            }
            is ThreadActionCardSpecIntent.OpenInviteExternal -> openInviteExternal(intent)
            is ThreadActionCardSpecIntent.DeclineInviteExternal -> declineInviteExternal(intent)
            is ThreadActionCardSpecIntent.ReconfirmInviteExternal -> reconfirmInviteExternal(intent)
            is ThreadActionCardSpecIntent.MarkInviteExternalExecuted -> markInviteExternalExecuted(intent)
            ThreadActionCardSpecIntent.DismissInviteExternal -> {
                markedInviteExternalMessageId = null
                update { it.copy(inviteExternal = null) }
            }
            is ThreadActionCardSpecIntent.ReconfirmMcpConnect -> reconfirmMcpConnect(intent)
        }
    }

    private fun openInWeb(link: RaftMessageLink?) {
        if (link == null) {
            effectChannel.trySend(ThreadActionCardSpecEffect.OpenInWebFailed)
            return
        }
        scope.launch {
            val url = buildRaftMessageLink(link, loadWebUrl())
            if (url == null) effectChannel.send(ThreadActionCardSpecEffect.OpenInWebFailed) else openInBrowser(url)
        }
    }

    private inline fun update(transform: (ThreadActionCardSpecState) -> ThreadActionCardSpecState) {
        val next = transform(_state.value)
        _state.updateValue(next)
    }

    private fun press(intent: ThreadActionCardSpecIntent.Press) {
        val card = intent.card.expiredAsOf(nowMillis())
        if ((card.isExecuted || card.hasEnded) && settledInlineAwaitingCard.remove(intent.messageId)) {
            update {
                it.copy(
                    busy = it.busy - intent.messageId,
                    inlineValues = it.inlineValues - intent.messageId,
                    inlineIssues = it.inlineIssues - intent.messageId,
                )
            }
        }
        val current = _state.value
        if (threadActionCardSpecPress(card, intent.spec, intent.elementId) != ThreadActionCardSpecPress.Store) return
        if (intent.messageId in current.busy || current.confirm != null || current.formButtonConfirm != null || current.form != null || current.seatRequest != null || current.inviteExternal != null) return
        val button = intent.spec.button(intent.elementId) ?: return
        when (val action = button.action) {
            is ActionCardSpecAction.Execute -> {
                val confirmId = action.confirm
                if (confirmId == null) {
                    runExecute(intent.messageId, intent.elementId, intent.card)
                } else {
                    // Strip keeps an execute behind a confirm only with confirm.v1 and a confirm the card has.
                    val confirm = intent.spec.confirms?.get(confirmId) ?: return
                    dialogToken++
                    _state.updateValue(
                        current.copy(
                            errors = current.errors - intent.messageId,
                            confirm =
                                ThreadActionCardSpecConfirmState(
                                    messageId = intent.messageId,
                                    elementId = intent.elementId,
                                    card = intent.card,
                                    confirm = confirm,
                                    destructive = button.emphasis == ActionCardSpecEmphasis.Destructive,
                                ),
                        )
                    )
                }
            }
            is ActionCardSpecAction.OpenForm -> {
                val form = intent.spec.forms?.get(action.form) ?: return
                dialogToken++
                _state.updateValue(
                    current.copy(
                        errors = current.errors - intent.messageId,
                        form =
                            ThreadActionCardSpecFormState(
                                messageId = intent.messageId,
                                elementId = intent.elementId,
                                card = intent.card,
                                formId = action.form,
                                form = form,
                                values = initialActionCardFormValues(form),
                            ),
                    )
                )
            }
            is ActionCardSpecAction.Open ->
                when (action.intent) {
                    ActionCardSpecIntent.AddSeats -> startSeatRequest(intent.messageId, intent.elementId, intent.card)
                    ActionCardSpecIntent.InviteExternal -> startInviteExternal(intent.messageId, intent.elementId, intent.card)
                    else -> Unit
                }
            ActionCardSpecAction.Close -> runClose(intent.messageId, intent.elementId, intent.card)
            else -> Unit
        }
    }

    /**
     * Spec `close.v1` press (schemaVersion 11, web `actionCardSpecClose.ts`, Tenny `#proj-apps:#144`):
     * posts `POST /actions/:id/close` immediately (background-safe, no dropped timer flush).
     * - 200: always draws the returned card regardless of `alreadyEnded`; never shows a local
     *   "closed" toast.
     * - 409 `ALREADY_EXECUTED` (older servers with metadata): applies the returned card with no error.
     * - 403: shows the server's sentence and stops offering the close button on this card.
     * - 409 (frozen / non-closable): shows the server's sentence and re-reads the card via
     *   `GET /messages/context/:id?before=0&after=0`, applying the fresh card when returned.
     */
    private fun runClose(messageId: String, elementId: String, rawCard: ThreadActionCard) {
        if (messageId in _state.value.busy) return
        val card = rawCard.expiredAsOf(nowMillis())
        if (card.actionCardSpecStatus() != RaftActionCardStatus.Prepared) {
            if (card.hasEnded && !rawCard.hasEnded) applyCard(messageId, card)
            return
        }
        terminalCardIds -= messageId
        update { it.copy(busy = it.busy + (messageId to elementId), errors = it.errors - messageId) }
        scope.launch {
            var settled = false
            try {
                val result = closeActionCard(messageId, card)
                var refused403 = false
                var shouldReread = false
                var expiredRefusal = false
                val error =
                    when (result) {
                        is DataResult.Content ->
                            when (val outcome = result.data) {
                                is ActionCardCloseOutcome.Closed -> {
                                    outcome.card?.let { applyCard(messageId, it) }
                                    null
                                }
                                is ActionCardCloseOutcome.AlreadyExecuted -> {
                                    outcome.card?.let { applyCard(messageId, it) }
                                    null
                                }
                            }
                        is DataResult.Empty -> ThreadActionCardSpecError.Failed()
                        is DataResult.Error -> {
                            val httpStatus = result.error.actionCardHttpStatusOrNull()
                            if (httpStatus == 403) refused403 = true
                            if (httpStatus == 409) shouldReread = true
                            expiredRefusal = result.error.isActionCardExpiredRefusal()
                            if (result.error.isAmbiguousActionCloseTransportFailure()) {
                                val refreshed = rereadActionCardSafe(messageId)
                                if (refreshed != null) {
                                    applyCard(messageId, refreshed)
                                    if (refreshed.hasEnded || refreshed.isExecuted) {
                                        null
                                    } else {
                                        ThreadActionCardSpecError.Failed(
                                            result.error.serverMessage?.takeIf { it.isNotBlank() },
                                            result.error.traceId,
                                        )
                                    }
                                } else {
                                    ThreadActionCardSpecError.Failed(
                                        result.error.serverMessage?.takeIf { it.isNotBlank() },
                                        result.error.traceId,
                                    )
                                }
                            } else {
                                ThreadActionCardSpecError.Failed(
                                    result.error.serverMessage?.takeIf { it.isNotBlank() },
                                    result.error.traceId,
                                )
                            }
                        }
                        is DataResult.NoPermission ->
                            if (onNoPermission(result)) {
                                null
                            } else {
                                ThreadActionCardSpecError.Failed(
                                    result.blocker.serverMessage?.takeIf { it.isNotBlank() },
                                    result.blocker.traceId,
                                )
                            }
                    }
                settled = true
                val effectiveError = if (messageId in terminalCardIds) null else error
                update {
                    it.copy(
                        busy = it.busy - messageId,
                        errors = if (effectiveError != null) it.errors + (messageId to effectiveError) else it.errors - messageId,
                        closeRefused = if (refused403 && messageId !in terminalCardIds) it.closeRefused + messageId else it.closeRefused,
                    )
                }
                if (shouldReread) {
                    val refreshed = rereadActionCardSafe(messageId)
                    if (refreshed != null) {
                        applyCard(messageId, refreshed)
                    } else if (expiredRefusal) {
                        applyCard(messageId, card.markedExpired())
                    }
                }
            } finally {
                if (!settled) {
                    update { it.copy(busy = it.busy - messageId) }
                }
            }
        }
    }

    private suspend fun rereadActionCardSafe(messageId: String): ThreadActionCard? =
        try {
            rereadActionCard(messageId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }

    /**
     * `seats:add` Add Seats flow (web `useSeatRequestFlow`, slock #16449, #16453): asks the card's
     * server whether the requester can still act, how many seats are short, and which pricing it
     * counted under. When nothing is short (including an agent/assistant under `person_v2`, which
     * takes 0 tenths) or the requester can no longer act, completes immediately via `/seats-added`
     * with no charge; otherwise opens the add-seats sheet using the server's pricing.
     */
    private fun startSeatRequest(messageId: String, elementId: String, card: ThreadActionCard) {
        terminalCardIds -= messageId
        update { it.copy(busy = it.busy + (messageId to elementId), errors = it.errors - messageId) }
        scope.launch {
            when (val checkResult = checkSeatRequest(messageId, card)) {
                is DataResult.Content ->
                    when (val outcome = checkResult.data) {
                        SeatRequestCheckOutcome.Unsupported -> {
                            update { it.copy(busy = it.busy - messageId) }
                            effectChannel.send(ThreadActionCardSpecEffect.OpenSeatRequestInWeb(messageId))
                        }
                        is SeatRequestCheckOutcome.Checked -> {
                            val check = outcome.check
                            val effectiveShort = seatRequestEffectiveSeatsShort(card.seatsAddPurpose, check)
                            if (!check.requesterAllowed || effectiveShort == 0) {
                                val completeResult = completeSeatRequest(messageId, card)
                                update { it.copy(busy = it.busy - messageId) }
                                val error =
                                    when (completeResult) {
                                        is DataResult.Content -> {
                                            completeResult.data.card?.let { applyCard(messageId, it) }
                                            null
                                        }
                                        is DataResult.Empty -> ThreadActionCardSpecError.Failed()
                                        is DataResult.Error -> expiredOrError(messageId, card, completeResult.error)
                                        is DataResult.NoPermission ->
                                            if (onNoPermission(completeResult)) {
                                                null
                                            } else {
                                                ThreadActionCardSpecError.Failed(
                                                    completeResult.blocker.serverMessage?.takeIf { it.isNotBlank() },
                                                    completeResult.blocker.traceId,
                                                )
                                            }
                                    }
                                if (error != null) update { it.copy(errors = it.errors + (messageId to error)) }
                            } else {
                                dialogToken++
                                val needTenths = card.seatsAddPurpose?.let { seatsAddPurposeTenths(it, check.pricing) }
                                update {
                                    it.copy(
                                        busy = it.busy - messageId,
                                        seatRequest =
                                            ThreadActionCardSpecSeatRequestState(
                                                messageId = messageId,
                                                elementId = elementId,
                                                card = card,
                                                seatsShort = effectiveShort,
                                                pricing = check.pricing,
                                                needTenths = needTenths,
                                            ),
                                    )
                                }
                            }
                        }
                    }
                is DataResult.Empty ->
                    update { it.copy(busy = it.busy - messageId, errors = it.errors + (messageId to ThreadActionCardSpecError.Failed())) }
                is DataResult.Error -> {
                    val err = expiredOrError(messageId, card, checkResult.error)
                    update {
                        it.copy(
                            busy = it.busy - messageId,
                            errors = if (err != null) it.errors + (messageId to err) else it.errors - messageId,
                        )
                    }
                }
                is DataResult.NoPermission -> {
                    update { it.copy(busy = it.busy - messageId) }
                    if (!onNoPermission(checkResult)) {
                        update {
                            it.copy(
                                errors =
                                    it.errors +
                                        (
                                            messageId to
                                                ThreadActionCardSpecError.Failed(
                                                    checkResult.blocker.serverMessage?.takeIf { s -> s.isNotBlank() },
                                                    checkResult.blocker.traceId,
                                                )
                                        ),
                            )
                        }
                    }
                }
            }
        }
    }

    /** [execute] behind [stepUp]; null when "Verify it's you" was closed. */
    private suspend fun executeSteppingUp(
        messageId: String,
        card: ThreadActionCard,
        form: ExecuteActionFormBody?,
    ): DataResult<ActionCardExecuteOutcome>? {
        val coordinator = stepUp ?: return execute(messageId, card, form)
        val outcome =
            when (val action = card.executeStepUpAction()) {
                null -> coordinator.run { execute(messageId, card, form) }
                // Fallback for older servers whose 403 omits `action`; newer servers supply `action` in the 403.
                else -> coordinator.run(webTarget = null, action = action) { execute(messageId, card, form) }
            }
        return when (outcome) {
            is SecondFactorStepUpOutcome.Completed -> outcome.result
            SecondFactorStepUpOutcome.Cancelled -> null
        }
    }

    private data class CardSettleResult(
        val error: ThreadActionCardSpecError?,
        val appliedTerminalCard: Boolean,
    )

    private fun runExecute(messageId: String, elementId: String, card: ThreadActionCard) {
        terminalCardIds -= messageId
        update { it.copy(busy = it.busy + (messageId to elementId), errors = it.errors - messageId) }
        scope.launch {
            val result = executeSteppingUp(messageId, card, null)
            if (result == null) {
                update { it.copy(busy = it.busy - messageId) }
                return@launch
            }
            noteApproved(result)
            val error = settleCardOutcome(messageId, card, result, latchInlineUntilCardUpdated = false).error
            update {
                it.copy(
                    busy = it.busy - messageId,
                    errors = if (error != null) it.errors + (messageId to error) else it.errors,
                )
            }
            haptics?.settled(actionCardSettledHaptic(result, error))
        }
    }

    private fun noteApproved(result: DataResult<ActionCardExecuteOutcome>) {
        if ((result as? DataResult.Content)?.data is ActionCardExecuteOutcome.Executed) onApproved()
    }

    private fun applySettledCard(
        messageId: String,
        updated: ThreadActionCard?,
        latchInlineUntilCardUpdated: Boolean,
    ): Boolean {
        if (updated == null) return false
        val terminal = updated.isExecuted || updated.hasEnded
        if (latchInlineUntilCardUpdated && terminal) {
            settledInlineAwaitingCard += messageId
        }
        applyCard(messageId, updated)
        return terminal
    }

    /** Applies an execute's card; returns any error under the card and whether a terminal card was applied. */
    private fun settleCardOutcome(
        messageId: String,
        card: ThreadActionCard,
        result: DataResult<ActionCardExecuteOutcome>,
        latchInlineUntilCardUpdated: Boolean,
    ): CardSettleResult =
        when (result) {
            is DataResult.Content ->
                when (val outcome = result.data) {
                    is ActionCardExecuteOutcome.Executed ->
                        CardSettleResult(
                            error = null,
                            appliedTerminalCard = applySettledCard(messageId, outcome.card, latchInlineUntilCardUpdated),
                        )
                    is ActionCardExecuteOutcome.AlreadyExecuted ->
                        CardSettleResult(
                            error = null,
                            appliedTerminalCard = applySettledCard(messageId, outcome.card, latchInlineUntilCardUpdated),
                        )
                    is ActionCardExecuteOutcome.Ended ->
                        CardSettleResult(
                            error = null,
                            appliedTerminalCard = applySettledCard(messageId, outcome.card, latchInlineUntilCardUpdated),
                        )
                    is ActionCardExecuteOutcome.FormRequired ->
                        CardSettleResult(error = ThreadActionCardSpecError.FormRequired, appliedTerminalCard = false)
                    is ActionCardExecuteOutcome.FormInvalid ->
                        CardSettleResult(
                            error = ThreadActionCardSpecError.Failed(outcome.serverMessage, outcome.traceId),
                            appliedTerminalCard = false,
                        )
                }
            is DataResult.Empty ->
                CardSettleResult(error = ThreadActionCardSpecError.Failed(), appliedTerminalCard = false)
            is DataResult.Error ->
                expiredOrErrorSettled(messageId, card, result.error, latchInlineUntilCardUpdated)
            is DataResult.NoPermission ->
                if (onNoPermission(result)) {
                    CardSettleResult(error = null, appliedTerminalCard = false)
                } else {
                    CardSettleResult(
                        error =
                            ThreadActionCardSpecError.Failed(
                                result.blocker.serverMessage?.takeIf { it.isNotBlank() },
                                result.blocker.traceId,
                            ),
                        appliedTerminalCard = false,
                    )
                }
        }

    private fun inlineValuesChanged(messageId: String, values: Map<String, ActionCardFormValue>) {
        update { current ->
            if (messageId in current.busy) return@update current
            val before = current.inlineValues[messageId].orEmpty()
            // An edited question drops the server's issue under it.
            val refused = current.inlineIssues[messageId]
            val issues = refused?.issues?.filter { issue -> issue.field == null || values[issue.field] == before[issue.field] }.orEmpty()
            current.copy(
                inlineValues = current.inlineValues + (messageId to values),
                inlineIssues = if (refused == null || issues.isEmpty()) current.inlineIssues - messageId else current.inlineIssues + (messageId to refused.copy(issues = issues)),
            )
        }
    }

    /**
     * A question card's inline answer (web QuestionInlineForm + ActionCardSpecCard `submitForm`): sent
     * once. The card ended meanwhile: nothing is sent (it draws ended); frozen or waiting on Confirm
     * again: nothing is sent and the card says "Not sent", the choices kept. A 422 puts the issues
     * under their questions; a 409 `ALREADY_EXECUTED` applies the card, which says who answered.
     */
    private fun submitInline(intent: ThreadActionCardSpecIntent.SubmitInlineForm) {
        val messageId = intent.messageId
        if (messageId in _state.value.busy) return
        val card = intent.card.expiredAsOf(nowMillis())
        if (card.isExecuted || card.hasEnded) {
            if (card.hasEnded && !intent.card.hasEnded) applyCard(messageId, card)
            update { it.copy(inlineValues = it.inlineValues - messageId, inlineIssues = it.inlineIssues - messageId) }
            return
        }
        if (card.isFrozen || card.needsReconfirmation) {
            update { it.copy(errors = it.errors + (messageId to ThreadActionCardSpecError.QuestionNotSent)) }
            return
        }
        update {
            it.copy(
                busy = it.busy + (messageId to intent.elementId),
                errors = it.errors - messageId,
                inlineValues = it.inlineValues + (messageId to intent.values),
                inlineIssues = it.inlineIssues - messageId,
            )
        }
        scope.launch {
            val result = executeSteppingUp(messageId, card, ExecuteActionFormBody(id = intent.formId, values = intent.values))
            // "Verify it's you" closed: as it was.
            if (result == null) {
                update { it.copy(busy = it.busy - messageId) }
                return@launch
            }
            val invalid = (result as? DataResult.Content)?.data as? ActionCardExecuteOutcome.FormInvalid
            if (invalid != null && invalid.issues.isNotEmpty()) {
                update {
                    it.copy(
                        busy = it.busy - messageId,
                        inlineIssues = it.inlineIssues + (messageId to ThreadActionCardInlineIssues(invalid.issues, invalid.traceId)),
                    )
                }
                return@launch
            }
            noteApproved(result)
            val settled = settleCardOutcome(messageId, card, result, latchInlineUntilCardUpdated = true)
            val error = settled.error
            if (error != null) {
                settledInlineAwaitingCard -= messageId
                update {
                    it.copy(
                        busy = it.busy - messageId,
                        errors = it.errors + (messageId to error),
                    )
                }
            } else if (settled.appliedTerminalCard && messageId in settledInlineAwaitingCard) {
                // Keep `busy` and `inlineValues` latched until the rendered card prop reaches the
                // terminal state (`CardUpdated`), preventing a 1-frame flash back to a blank form.
                update { it.copy(inlineIssues = it.inlineIssues - messageId) }
            } else {
                settledInlineAwaitingCard -= messageId
                update {
                    it.copy(
                        busy = it.busy - messageId,
                        inlineValues = it.inlineValues - messageId,
                        inlineIssues = it.inlineIssues - messageId,
                    )
                }
            }
            haptics?.settled(actionCardSettledHaptic(result, error))
        }
    }

    /**
     * A question card's answerer close (web `useQuestionCardClose`, slock #16473): sent once after
     * its 1.5 s Undo wait. A card that ended or left `prepared` meanwhile sends nothing. A 409
     * `ALREADY_EXECUTED` applies the answered card with no error; any other refusal shows the
     * server's words under the card (or marks it expired on `QUESTION_EXPIRED`).
     */
    private fun closeQuestion(intent: ThreadActionCardSpecIntent.CloseQuestion) {
        val messageId = intent.messageId
        if (messageId in _state.value.busy) return
        val card = intent.card.expiredAsOf(nowMillis())
        if (!card.type.equals(QuestionAskActionCardType, ignoreCase = true) || card.actionCardSpecStatus() != RaftActionCardStatus.Prepared) {
            if (card.hasEnded && !intent.card.hasEnded) {
                applyCard(messageId, card)
                update { it.copy(inlineValues = it.inlineValues - messageId, inlineIssues = it.inlineIssues - messageId) }
            }
            return
        }
        terminalCardIds -= messageId
        update { it.copy(busy = it.busy + (messageId to ACTION_CARD_CLOSE_ELEMENT_ID), errors = it.errors - messageId) }
        scope.launch {
            var settled = false
            try {
                val result = closeQuestion(messageId, card)
                val error =
                    when (result) {
                        is DataResult.Content ->
                            when (val outcome = result.data) {
                                is ActionCardCloseOutcome.Closed -> {
                                    outcome.card?.let { applyCard(messageId, it) }
                                    null
                                }
                                is ActionCardCloseOutcome.AlreadyExecuted -> {
                                    outcome.card?.let { applyCard(messageId, it) }
                                    null
                                }
                            }
                        is DataResult.Empty -> ThreadActionCardSpecError.Failed()
                        is DataResult.Error -> {
                            if (result.error.isAmbiguousActionCloseTransportFailure()) {
                                val refreshed = rereadActionCardSafe(messageId)
                                if (refreshed != null) {
                                    applyCard(messageId, refreshed)
                                    if (refreshed.hasEnded || refreshed.isExecuted) {
                                        null
                                    } else {
                                        expiredOrError(messageId, card, result.error)
                                    }
                                } else {
                                    expiredOrError(messageId, card, result.error)
                                }
                            } else {
                                expiredOrError(messageId, card, result.error)
                            }
                        }
                        is DataResult.NoPermission ->
                            if (onNoPermission(result)) null else ThreadActionCardSpecError.Failed(result.blocker.serverMessage?.takeIf { it.isNotBlank() }, result.blocker.traceId)
                    }
                settledInlineAwaitingCard -= messageId
                settled = true
                val effectiveError = if (messageId in terminalCardIds) null else error
                update {
                    if (effectiveError != null) {
                        it.copy(
                            busy = it.busy - messageId,
                            errors = it.errors + (messageId to effectiveError),
                        )
                    } else {
                        it.copy(
                            busy = it.busy - messageId,
                            errors = it.errors - messageId,
                            inlineValues = it.inlineValues - messageId,
                            inlineIssues = it.inlineIssues - messageId,
                        )
                    }
                }
            } finally {
                if (!settled) {
                    settledInlineAwaitingCard -= messageId
                    update { it.copy(busy = it.busy - messageId) }
                }
            }
        }
    }

    /**
     * `channel:invite_external` "Invite people" / "Connect servers" click (web `inviteExternalCard.tsx`,
     * slock #16530, #16671): fetches the card's email addresses on click (`GET /actions/:id/external-invite-addresses`)
     * and opens the dialog. On 404, opens nothing and shows the unavailable banner under the card
     * (leaving Decline usable).
     */
    private fun openInviteExternal(intent: ThreadActionCardSpecIntent.OpenInviteExternal) {
        startInviteExternal(intent.messageId, ACTION_CARD_INVITE_EXTERNAL_OPEN_ELEMENT_ID, intent.card)
    }

    private fun startInviteExternal(messageId: String, elementId: String, rawCard: ThreadActionCard) {
        val current = _state.value
        if (messageId in current.busy || current.confirm != null || current.formButtonConfirm != null || current.form != null || current.seatRequest != null || current.inviteExternal != null) return
        val card = rawCard.expiredAsOf(nowMillis())
        if (!card.isInviteExternalAction() || card.actionCardSpecStatus() != RaftActionCardStatus.Prepared) {
            if (card.hasEnded && !rawCard.hasEnded) applyCard(messageId, card)
            return
        }
        markedInviteExternalMessageId = null
        terminalCardIds -= messageId
        update { it.copy(busy = it.busy + (messageId to elementId), errors = it.errors - messageId) }
        scope.launch {
            val result = readExternalInviteAddresses(messageId, card)
            when (result) {
                is DataResult.Content ->
                    when (val outcome = result.data) {
                        is ExternalInviteAddressesOutcome.Loaded -> {
                            dialogToken++
                            update {
                                it.copy(
                                    busy = it.busy - messageId,
                                    inviteExternal =
                                        ThreadActionCardSpecInviteExternalState(
                                            messageId = messageId,
                                            card = card,
                                            emails = outcome.emails,
                                        ),
                                )
                            }
                        }
                        ExternalInviteAddressesOutcome.Unavailable ->
                            update {
                                it.copy(
                                    busy = it.busy - messageId,
                                    errors = it.errors + (messageId to ThreadActionCardSpecError.InviteExternalUnavailable),
                                )
                            }
                    }
                is DataResult.Empty ->
                    update { it.copy(busy = it.busy - messageId, errors = it.errors + (messageId to ThreadActionCardSpecError.Failed())) }
                is DataResult.Error -> {
                    val err = expiredOrError(messageId, card, result.error)
                    update {
                        it.copy(
                            busy = it.busy - messageId,
                            errors = if (err != null) it.errors + (messageId to err) else it.errors - messageId,
                        )
                    }
                }
                is DataResult.NoPermission -> {
                    update { it.copy(busy = it.busy - messageId) }
                    if (!onNoPermission(result)) {
                        update {
                            it.copy(
                                errors =
                                    it.errors +
                                        (
                                            messageId to
                                                ThreadActionCardSpecError.Failed(
                                                    result.blocker.serverMessage?.takeIf { s -> s.isNotBlank() },
                                                    result.blocker.traceId,
                                                )
                                        ),
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * `channel:invite_external` "Decline" click (web `inviteExternalCard.tsx`, slock #16530):
     * posts `POST /actions/:id/close` immediately (no Undo grace window). 409 `ALREADY_EXECUTED`
     * applies the handled card with no error; 409 expired marks the card expired locally.
     */
    private fun declineInviteExternal(intent: ThreadActionCardSpecIntent.DeclineInviteExternal) {
        val messageId = intent.messageId
        if (messageId in _state.value.busy) return
        val card = intent.card.expiredAsOf(nowMillis())
        if (!card.isInviteExternalAction() || card.actionCardSpecStatus() != RaftActionCardStatus.Prepared) {
            if (card.hasEnded && !intent.card.hasEnded) applyCard(messageId, card)
            return
        }
        terminalCardIds -= messageId
        update { it.copy(busy = it.busy + (messageId to ACTION_CARD_INVITE_EXTERNAL_DECLINE_ELEMENT_ID), errors = it.errors - messageId) }
        scope.launch {
            var settled = false
            try {
                val result = declineExternalInvite(messageId, card)
                val error =
                    when (result) {
                        is DataResult.Content ->
                            when (val outcome = result.data) {
                                is ActionCardCloseOutcome.Closed -> {
                                    outcome.card?.let { applyCard(messageId, it) }
                                    null
                                }
                                is ActionCardCloseOutcome.AlreadyExecuted -> {
                                    outcome.card?.let { applyCard(messageId, it) }
                                    null
                                }
                            }
                        is DataResult.Empty -> ThreadActionCardSpecError.Failed()
                        is DataResult.Error -> {
                            if (result.error.isAmbiguousActionCloseTransportFailure()) {
                                val refreshed = rereadActionCardSafe(messageId)
                                if (refreshed != null) {
                                    applyCard(messageId, refreshed)
                                    if (refreshed.hasEnded || refreshed.isExecuted) {
                                        null
                                    } else {
                                        expiredOrError(messageId, card, result.error)
                                    }
                                } else {
                                    expiredOrError(messageId, card, result.error)
                                }
                            } else {
                                expiredOrError(messageId, card, result.error)
                            }
                        }
                        is DataResult.NoPermission ->
                            if (onNoPermission(result)) {
                                null
                            } else {
                                ThreadActionCardSpecError.Failed(
                                    result.blocker.serverMessage?.takeIf { it.isNotBlank() },
                                    result.blocker.traceId,
                                )
                            }
                    }
                settled = true
                val effectiveError = if (messageId in terminalCardIds) null else error
                update {
                    it.copy(
                        busy = it.busy - messageId,
                        errors = if (effectiveError != null) it.errors + (messageId to effectiveError) else it.errors - messageId,
                    )
                }
            } finally {
                if (!settled) {
                    update { it.copy(busy = it.busy - messageId) }
                }
            }
        }
    }

    /**
     * `channel:invite_external` "Confirm again" click on a `reconfirm_required` card: posts
     * `POST /actions/:id/reconfirm`, bringing the card back to `prepared`.
     */
    private fun reconfirmInviteExternal(intent: ThreadActionCardSpecIntent.ReconfirmInviteExternal) {
        val messageId = intent.messageId
        if (messageId in _state.value.busy) return
        val card = intent.card.expiredAsOf(nowMillis())
        if (!card.isInviteExternalAction() || !card.needsReconfirmation) {
            if (card.hasEnded && !intent.card.hasEnded) applyCard(messageId, card)
            return
        }
        update { it.copy(busy = it.busy + (messageId to ACTION_CARD_INVITE_EXTERNAL_RECONFIRM_ELEMENT_ID), errors = it.errors - messageId) }
        scope.launch {
            val result = reconfirmCard(messageId, card)
            update { it.copy(busy = it.busy - messageId) }
            val error =
                when (result) {
                    is DataResult.Content -> {
                        applyCard(messageId, result.data)
                        null
                    }
                    is DataResult.Empty -> ThreadActionCardSpecError.Failed()
                    is DataResult.Error -> expiredOrError(messageId, card, result.error)
                    is DataResult.NoPermission ->
                        if (onNoPermission(result)) {
                            null
                        } else {
                            ThreadActionCardSpecError.Failed(
                                result.blocker.serverMessage?.takeIf { it.isNotBlank() },
                                result.blocker.traceId,
                            )
                        }
                }
            if (error != null) update { it.copy(errors = it.errors + (messageId to error)) }
        }
    }

    /**
     * Marks a `channel:invite_external` card executed once invites were sent or a server was
     * connected (web `inviteExternalCard.tsx` `onDone`, slock #16530, #16671).
     */
    private fun markInviteExternalExecuted(intent: ThreadActionCardSpecIntent.MarkInviteExternalExecuted) {
        val messageId = intent.messageId
        val liveCard = _state.value.inviteExternal?.takeIf { it.messageId == messageId }?.card ?: intent.card
        if (!liveCard.isInviteExternalAction() || liveCard.isExecuted || liveCard.hasEnded) return
        val channelId = liveCard.channel?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val addresses = (liveCard.externalInviteAddresses ?: 0).coerceAtLeast(0)
        markedInviteExternalMessageId = messageId
        scope.launch {
            when (val result = markExternalInvitesExecuted(messageId, liveCard, channelId, addresses)) {
                is DataResult.Content -> {
                    applyCard(messageId, result.data)
                    if (result.data.isExecuted) onApproved()
                }
                is DataResult.NoPermission -> onNoPermission(result)
                // Changed since drawn (409 CONFIRMATION_VERSION_MISMATCH): the card as it is now, or re-read.
                is DataResult.Error ->
                    redrawActionCardOnVersionMismatch(
                        scope = scope,
                        error = result.error,
                        applyCard = { current -> applyCard(messageId, current) },
                        rereadCard = { rereadActionCard(messageId) },
                    )
                is DataResult.Empty -> Unit
            }
        }
    }

    /**
     * `integration:connect_mcp` "Confirm again" click on a `reconfirm_required` card: posts
     * `POST /actions/:id/reconfirm`, bringing the card back to `prepared` so the account choice
     * slot mounts again.
     */
    private fun reconfirmMcpConnect(intent: ThreadActionCardSpecIntent.ReconfirmMcpConnect) {
        val messageId = intent.messageId
        if (messageId in _state.value.busy) return
        val card = intent.card.expiredAsOf(nowMillis())
        if (!card.isConnectMcpAction() || !card.needsReconfirmation) {
            if (card.hasEnded && !intent.card.hasEnded) applyCard(messageId, card)
            return
        }
        update { it.copy(busy = it.busy + (messageId to ACTION_CARD_MCP_CONNECT_RECONFIRM_ELEMENT_ID), errors = it.errors - messageId) }
        scope.launch {
            val result = reconfirmCard(messageId, card)
            update { it.copy(busy = it.busy - messageId) }
            val error =
                when (result) {
                    is DataResult.Content -> {
                        applyCard(messageId, result.data)
                        null
                    }
                    is DataResult.Empty -> ThreadActionCardSpecError.Failed()
                    is DataResult.Error -> expiredOrError(messageId, card, result.error)
                    is DataResult.NoPermission ->
                        if (onNoPermission(result)) {
                            null
                        } else {
                            ThreadActionCardSpecError.Failed(
                                result.blocker.serverMessage?.takeIf { it.isNotBlank() },
                                result.blocker.traceId,
                            )
                        }
                }
            if (error != null) update { it.copy(errors = it.errors + (messageId to error)) }
        }
    }

    /**
     * A refusal's error under the card, or null when the server refused it as expired (409): the
     * card is then drawn expired ([markedExpired]), which says it all. A 409
     * `CONFIRMATION_VERSION_MISMATCH` with the card draws the card as it is now and says it changed
     * ([ThreadActionCardSpecError.CardChanged]); without the card, the server's words, and the card
     * is re-read ([redrawActionCardOnVersionMismatch]).
     */
    private fun expiredOrError(messageId: String, card: ThreadActionCard, error: ScreenError): ThreadActionCardSpecError? =
        expiredOrErrorSettled(messageId, card, error, latchInlineUntilCardUpdated = false).error

    private fun expiredOrErrorSettled(
        messageId: String,
        card: ThreadActionCard,
        error: ScreenError,
        latchInlineUntilCardUpdated: Boolean,
    ): CardSettleResult {
        val redrawn =
            redrawActionCardOnVersionMismatch(
                scope = scope,
                error = error,
                applyCard = { current -> applyCard(messageId, current) },
                rereadCard = { rereadActionCard(messageId) },
            )
        if (redrawn) return CardSettleResult(error = ThreadActionCardSpecError.CardChanged, appliedTerminalCard = false)
        if (!error.isActionCardExpiredRefusal()) {
            return CardSettleResult(error = error.toThreadActionCardSpecError(), appliedTerminalCard = false)
        }
        val expiredCard = card.markedExpired()
        val appliedTerminal = applySettledCard(messageId, expiredCard, latchInlineUntilCardUpdated)
        return CardSettleResult(error = null, appliedTerminalCard = appliedTerminal)
    }

    private fun confirmExecute() {
        val confirm = _state.value.confirm ?: return
        if (confirm.submitting || confirm.card.isExecuted || confirm.card.isFrozen) return
        if (confirm.card.expiredAsOf(nowMillis()).hasEnded) {
            applyCard(confirm.messageId, confirm.card.expiredAsOf(nowMillis()))
            update { it.copy(confirm = null) }
            return
        }
        val token = ++dialogToken
        update { it.copy(confirm = confirm.copy(submitting = true, error = null)) }
        scope.launch {
            val result = executeSteppingUp(confirm.messageId, confirm.card, null)
            // Closed meanwhile, or another dialog opened: the card still takes the answer.
            val open = _state.value.confirm?.takeIf { token == dialogToken && it.messageId == confirm.messageId }
            if (result == null) {
                // "Verify it's you" closed: the confirm stays open for another try, with no error.
                if (open != null) update { it.copy(confirm = open.copy(submitting = false)) }
                return@launch
            }
            noteApproved(result)
            val settled = settle(confirm.messageId, confirm.card, result)
            when (settled) {
                null -> if (open != null) update { it.copy(confirm = null) }
                // Changed since drawn (web: the dialog closes with nothing done): the card, drawn as it is now, says so.
                is ThreadActionCardSpecError.CardChanged ->
                    update {
                        it.copy(
                            confirm = if (open != null) null else it.confirm,
                            errors = it.errors + (confirm.messageId to settled),
                        )
                    }
                else -> if (open != null) update { it.copy(confirm = open.copy(submitting = false, error = settled)) }
            }
            haptics?.settled(actionCardSettledHaptic(result, settled))
        }
    }

    private fun openFormButtonConfirm(intent: ThreadActionCardSpecIntent.OpenFormButtonConfirm) {
        val current = _state.value
        val messageId = intent.messageId
        if (messageId in current.busy || current.confirm != null || current.formButtonConfirm != null || current.form != null || current.seatRequest != null || current.inviteExternal != null) return
        val card = intent.card.expiredAsOf(nowMillis())
        if (card.actionCardSpecStatus() != RaftActionCardStatus.Prepared) {
            if (card.hasEnded && !intent.card.hasEnded) applyCard(messageId, card)
            return
        }
        dialogToken++
        _state.updateValue(
            current.copy(
                errors = current.errors - messageId,
                formButtonConfirm =
                    ThreadActionCardSpecFormButtonConfirmState(
                        messageId = messageId,
                        elementId = intent.elementId,
                        card = intent.card,
                        formId = intent.formId,
                        fieldName = intent.fieldName,
                        button = intent.button,
                        confirmLabel = intent.confirmLabel,
                    ),
            )
        )
    }

    private fun confirmFormButton() {
        val confirm = _state.value.formButtonConfirm ?: return
        if (confirm.submitting || confirm.card.isExecuted || confirm.card.isFrozen) return
        if (confirm.card.expiredAsOf(nowMillis()).hasEnded) {
            applyCard(confirm.messageId, confirm.card.expiredAsOf(nowMillis()))
            update { it.copy(formButtonConfirm = null) }
            return
        }
        val token = ++dialogToken
        update { it.copy(formButtonConfirm = confirm.copy(submitting = true, error = null)) }
        scope.launch {
            val values = mapOf<String, ActionCardFormValue>(confirm.fieldName to ActionCardFormValue.Text(confirm.button.value))
            val result = executeSteppingUp(confirm.messageId, confirm.card, ExecuteActionFormBody(id = confirm.formId, values = values))
            val open = _state.value.formButtonConfirm?.takeIf { token == dialogToken && it.messageId == confirm.messageId }
            if (result == null) {
                if (open != null) update { it.copy(formButtonConfirm = open.copy(submitting = false)) }
                return@launch
            }
            val invalid = (result as? DataResult.Content)?.data as? ActionCardExecuteOutcome.FormInvalid
            if (invalid != null) {
                val err =
                    if (invalid.issues.isNotEmpty()) {
                        ThreadActionCardSpecError.FormInvalid(invalid.issues, invalid.serverMessage, invalid.traceId)
                    } else {
                        ThreadActionCardSpecError.Failed(invalid.serverMessage, invalid.traceId)
                    }
                if (open != null) update { it.copy(formButtonConfirm = open.copy(submitting = false, error = err)) }
                haptics?.settled(actionCardSettledHaptic(result, err))
                return@launch
            }
            noteApproved(result)
            val settled = settle(confirm.messageId, confirm.card, result)
            when (settled) {
                null -> if (open != null) update { it.copy(formButtonConfirm = null) }
                is ThreadActionCardSpecError.CardChanged ->
                    update {
                        it.copy(
                            formButtonConfirm = if (open != null) null else it.formButtonConfirm,
                            errors = it.errors + (confirm.messageId to settled),
                        )
                    }
                else -> if (open != null) update { it.copy(formButtonConfirm = open.copy(submitting = false, error = settled)) }
            }
            haptics?.settled(actionCardSettledHaptic(result, settled))
        }
    }

    private fun submitFormButton(intent: ThreadActionCardSpecIntent.SubmitFormButton) {
        val messageId = intent.messageId
        if (messageId in _state.value.busy) return
        val card = intent.card.expiredAsOf(nowMillis())
        if (card.isExecuted || card.hasEnded) {
            if (card.hasEnded && !intent.card.hasEnded) applyCard(messageId, card)
            return
        }
        if (card.isFrozen || card.needsReconfirmation) {
            update { it.copy(errors = it.errors + (messageId to ThreadActionCardSpecError.CardChanged)) }
            return
        }
        val busyKey = actionCardFormButtonBusyKey(intent.elementId, intent.buttonValue)
        update { it.copy(busy = it.busy + (messageId to busyKey), errors = it.errors - messageId) }
        scope.launch {
            val values = mapOf<String, ActionCardFormValue>(intent.fieldName to ActionCardFormValue.Text(intent.buttonValue))
            val result = executeSteppingUp(messageId, card, ExecuteActionFormBody(id = intent.formId, values = values))
            if (result == null) {
                update { it.copy(busy = it.busy - messageId) }
                return@launch
            }
            val invalid = (result as? DataResult.Content)?.data as? ActionCardExecuteOutcome.FormInvalid
            if (invalid != null) {
                val err =
                    if (invalid.issues.isNotEmpty()) {
                        ThreadActionCardSpecError.FormInvalid(invalid.issues, invalid.serverMessage, invalid.traceId)
                    } else {
                        ThreadActionCardSpecError.Failed(invalid.serverMessage, invalid.traceId)
                    }
                update { it.copy(busy = it.busy - messageId, errors = it.errors + (messageId to err)) }
                haptics?.settled(actionCardSettledHaptic(result, err))
                return@launch
            }
            noteApproved(result)
            val settled = settleCardOutcome(messageId, card, result, latchInlineUntilCardUpdated = true)
            val error = settled.error
            if (error != null) {
                settledInlineAwaitingCard -= messageId
                update { it.copy(busy = it.busy - messageId, errors = it.errors + (messageId to error)) }
            } else if (settled.appliedTerminalCard && messageId in settledInlineAwaitingCard) {
                // Keep `busy` latched until `CardUpdated` observes the terminal card state.
            } else {
                settledInlineAwaitingCard -= messageId
                update { it.copy(busy = it.busy - messageId) }
            }
            haptics?.settled(actionCardSettledHaptic(result, error))
        }
    }

    private fun submitForm(values: Map<String, ActionCardFormValue>) {
        val form = _state.value.form ?: return
        if (form.submitting || form.card.isExecuted || form.card.isFrozen) return
        if (form.card.expiredAsOf(nowMillis()).hasEnded) {
            applyCard(form.messageId, form.card.expiredAsOf(nowMillis()))
            clearActionCardFormDrafts(form.messageId)
            update { it.copy(form = null) }
            return
        }
        val token = ++dialogToken
        update { it.copy(form = form.copy(values = values, submitting = true, error = null)) }
        scope.launch {
            val result = executeSteppingUp(form.messageId, form.card, ExecuteActionFormBody(id = form.formId, values = values))
            val open = _state.value.form?.takeIf { token == dialogToken && it.messageId == form.messageId }
            if (result == null) {
                if (open != null) update { it.copy(form = open.copy(submitting = false)) }
                return@launch
            }
            if (result is DataResult.Content && result.data is ActionCardExecuteOutcome.FormInvalid) {
                val invalid = result.data as ActionCardExecuteOutcome.FormInvalid
                if (open != null) update { it.copy(form = open.copy(submitting = false, issues = invalid.issues, issuesTraceId = invalid.traceId, error = null)) }
                return@launch
            }
            val settled = settle(form.messageId, form.card, result)
            when (settled) {
                null -> {
                    clearActionCardFormDrafts(form.messageId)
                    if (open != null) update { it.copy(form = null) }
                }
                // Changed since drawn (web: the sheet keeps the values): the sheet takes the card as it is now,
                // so the next Send goes under its version, and says to check it and send again.
                is ThreadActionCardSpecError.CardChanged -> {
                    val current = (result as? DataResult.Error)?.error?.currentActionCard
                    if (open != null) {
                        update {
                            it.copy(
                                form =
                                    open.copy(
                                        card = current ?: open.card,
                                        submitting = false,
                                        issues = emptyList(),
                                        issuesTraceId = null,
                                        error = settled,
                                    ),
                            )
                        }
                    }
                }
                else -> if (open != null) update { it.copy(form = open.copy(submitting = false, issues = emptyList(), issuesTraceId = null, error = settled)) }
            }
            haptics?.settled(actionCardSettledHaptic(result, settled))
        }
    }

    /** A dialog's answer: null when it closes (done, or the route took the NoPermission), else what it says. */
    private suspend fun settle(messageId: String, card: ThreadActionCard, result: DataResult<ActionCardExecuteOutcome>): ThreadActionCardSpecError? =
        when (result) {
            is DataResult.Content ->
                when (val outcome = result.data) {
                    is ActionCardExecuteOutcome.Executed -> {
                        outcome.card?.let { applyCard(messageId, it) }
                        null
                    }
                    is ActionCardExecuteOutcome.AlreadyExecuted -> {
                        outcome.card?.let { applyCard(messageId, it) }
                        effectChannel.send(ThreadActionCardSpecEffect.AlreadyExecuted(outcome.card?.executedByUserName?.takeIf { it.isNotBlank() }))
                        null
                    }
                    is ActionCardExecuteOutcome.Ended -> {
                        outcome.card?.let { applyCard(messageId, it) }
                        null
                    }
                    is ActionCardExecuteOutcome.FormRequired -> ThreadActionCardSpecError.FormRequired
                    is ActionCardExecuteOutcome.FormInvalid -> ThreadActionCardSpecError.Failed(outcome.serverMessage, outcome.traceId)
                }
            is DataResult.Empty -> ThreadActionCardSpecError.Failed()
            is DataResult.Error -> expiredOrError(messageId, card, result.error)
            is DataResult.NoPermission ->
                if (onNoPermission(result)) null else ThreadActionCardSpecError.Failed(result.blocker.serverMessage?.takeIf { it.isNotBlank() }, result.blocker.traceId)
        }

    /**
     * The live card under an open confirm or form. Done or frozen elsewhere while nothing is in
     * flight here: the sheet closes and says so, as a 409 would (no Submit that can only fail). While
     * its own submit runs, the answer decides.
     */
    private fun cardUpdated(messageId: String, card: ThreadActionCard) {
        val terminalCard = card.isExecuted || card.hasEnded
        if (terminalCard) {
            terminalCardIds += messageId
            clearActionCardFormDrafts(messageId)
        } else {
            terminalCardIds -= messageId
        }
        val releaseLatchedInline = terminalCard && settledInlineAwaitingCard.remove(messageId)
        val current = _state.value
        val handledElsewhere = card.isExecuted || card.isFrozen
        val confirmOpen = current.confirm?.takeIf { it.messageId == messageId && it.card != card }
        val formButtonConfirmOpen = current.formButtonConfirm?.takeIf { it.messageId == messageId && it.card != card }
        val formOpen = current.form?.takeIf { it.messageId == messageId && it.card != card }
        val seatRequestOpen = current.seatRequest?.takeIf { it.messageId == messageId && it.card != card }
        val inviteExternalOpen = current.inviteExternal?.takeIf { it.messageId == messageId && it.card != card }
        var closed = false
        val next =
            current.copy(
                busy = if (releaseLatchedInline) current.busy - messageId else current.busy,
                errors = if (terminalCard) current.errors - messageId else current.errors,
                inlineValues = if (terminalCard) current.inlineValues - messageId else current.inlineValues,
                inlineIssues = if (terminalCard) current.inlineIssues - messageId else current.inlineIssues,
                confirm =
                    when {
                        confirmOpen == null -> current.confirm
                        handledElsewhere && !confirmOpen.submitting -> null.also { closed = true }
                        card.hasEnded && !confirmOpen.submitting -> null
                        else -> confirmOpen.copy(card = card)
                    },
                formButtonConfirm =
                    when {
                        formButtonConfirmOpen == null -> current.formButtonConfirm
                        handledElsewhere && !formButtonConfirmOpen.submitting -> null.also { closed = true }
                        card.hasEnded && !formButtonConfirmOpen.submitting -> null
                        else -> formButtonConfirmOpen.copy(card = card)
                    },
                form =
                    when {
                        formOpen == null -> current.form
                        handledElsewhere && !formOpen.submitting -> null.also { closed = true }
                        card.hasEnded && !formOpen.submitting -> null
                        else -> formOpen.copy(card = card)
                    },
                seatRequest =
                    when {
                        seatRequestOpen == null -> current.seatRequest
                        handledElsewhere -> null.also { closed = true }
                        card.hasEnded -> null
                        else -> seatRequestOpen.copy(card = card)
                    },
                inviteExternal =
                    when {
                        inviteExternalOpen == null -> current.inviteExternal
                        markedInviteExternalMessageId == messageId -> inviteExternalOpen.copy(card = card)
                        handledElsewhere -> null.also { closed = true }
                        card.hasEnded -> null
                        else -> inviteExternalOpen.copy(card = card)
                    },
            )
        _state.updateValue(next)
        if (closed) {
            dialogToken++
            effectChannel.trySend(
                ThreadActionCardSpecEffect.AlreadyExecuted(
                    executedByUserName = card.executedByUserName?.takeIf { it.isNotBlank() && card.isExecuted },
                    frozen = !card.isExecuted,
                ),
            )
        }
    }
}
