package build.raft.app.thread

import build.raft.app.resources.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import build.raft.app.RaftCardButtonState
import build.raft.app.RaftCardTree
import build.raft.app.RaftCardTreeContext
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftTraceIdNote
import build.raft.app.actionCardEntityName
import build.raft.app.actionCardIconName
import build.raft.app.actionCardMsgPlain
import build.raft.app.actionCardMsgText
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecEntityRef
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.CardStack
import build.raft.app.data.CardStackRole
import build.raft.app.format.raftKeepTogether
import build.raft.app.get
import build.raft.app.raftArgbHex
import build.raft.app.rememberActionCardDisplayLocale
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftMessageActionCard
import build.raft.designsystem.components.RaftMessageActionCardDefaults
import build.raft.designsystem.components.RaftMessageActionCardHeaderDescription
import build.raft.designsystem.components.RaftMessageActionCardStatusTone
import build.raft.designsystem.theme.RaftTheme

/** `actionMetadata.state` as the frame shows it. */
internal enum class RaftActionCardStatus {
    Prepared,
    Executed,
    Frozen,
    ReconfirmRequired,

    /** Past its deadline without running (wire `expired`, or `expiresAt` behind the client clock). */
    Expired,

    /** A question card its agent took back (wire `withdrawn`). */
    Withdrawn,

    /** A question card its agent withdrew as handled by a person's message (wire `withdrawn` with `handledBy`, slock #17265). */
    Handled,

    /** A card a person closed without running (wire `closed`, or `expired` with `closedBy`). */
    Closed,

    /** A card a person declined without running (wire `declined`, or `expired` with `prepared-request` `declined` result). */
    Declined,

    /** Any wire state this build does not know: ended, folded, view-only, no changing buttons. */
    Ended;

    /** Ended without running: folded, no Button that changes it. */
    val ended: Boolean
        get() = this == Expired || this == Withdrawn || this == Handled || this == Closed || this == Declined || this == Ended
}

/**
 * What the frame reads from `actionMetadata` and the viewer, never from the spec (S0: the
 * frame is the client's). The caller (A4) fills it in.
 *
 * - [status]: the card's state.
 * - [record]: an executed card's line under the title ("Created by Ada · 10:51").
 * - [blockedReason]: why this viewer can't act (a guest, another server's card); the card is
 *   view only and says why.
 * - [readOnly]: this viewer can't act and there is nothing to say (a read-only thread): view
 *   only, no buttons but navigation.
 * - [busyElementKey]: the Button whose action is running; the others wait.
 * - [error]: the last action's failure, under the body.
 * - [endedLine]: an [RaftActionCardStatus.ended] card's line under the title: when it expired and
 *   to ask for a new one, or a seat request's "no owner answered".
 */
internal data class RaftActionCardFrameState(
    val status: RaftActionCardStatus = RaftActionCardStatus.Prepared,
    val record: String? = null,
    /** [record] as web `CommittedByLine` draws it (bold name, mono time); drawn instead of [record] when set. */
    val committedByLine: ActionCardCommittedByLine? = null,
    /** Executed `seats:add` outcome line drawn under [record] (or alone with check when [record] is absent). */
    val outcomeLine: String? = null,
    val blockedReason: String? = null,
    /**
     * Addressed to someone else (web `waitingOnName`, botiverse/slock #17527): the header shows
     * the neutral "Waiting" and the card's last row "Waiting on {name} to answer" where the buttons were
     * (design B, #proj-raft-ui:#337); the card stays open with a collapse toggle, buttons disabled/stripped.
     */
    val waitingOnName: String? = null,
    /** Opens [waitingOnName]'s profile from the name in the waiting row; null keeps the name plain. */
    val onOpenWaitingOn: (() -> Unit)? = null,
    val readOnly: Boolean = false,
    val busyElementKey: String? = null,
    val error: String? = null,
    val errorTraceId: String? = null,
    val endedLine: String? = null,
    /**
     * The viewer may not act here, but the card keeps the shape everyone sees (a question card for
     * someone else): every Button that changes the card is disabled, nothing folds or says "View only".
     */
    val controlsDisabled: Boolean = false,
    /** Overrides the header status label (e.g. `agent:migrate_batch` Running / Stopped on failure / Cancelled). */
    val statusLabelOverride: String? = null,
    /** Overrides the header status tone alongside [statusLabelOverride]. */
    val statusToneOverride: RaftMessageActionCardStatusTone? = null,
    /** Overrides the header title (e.g. non-addressee title on an MCP account-request card). */
    val titleOverride: String? = null,
    /** Suppresses the folded `→ result` arrow suffix when the card's status already says Answered. */
    val hideFoldedResult: Boolean = false,
    /** Keeps an executed card unfolded by default (e.g. a running `agent:migrate_batch` card). */
    val keepUnfolded: Boolean = false,
    /**
     * A `prepared` `question:ask` card past its `expiresAt` (soft expiry, slock #18039): header
     * shows the muted Expired status while keeping the card open, answerable, closeable, and (for
     * non-addressees) showing its waiting-on row.
     */
    val questionPastDeadline: Boolean = false,
)

/** Overrides the header description slot of [RaftActionCardView] (`None` hides it completely). */
internal sealed interface RaftActionCardDescriptionOverride {
    data object None : RaftActionCardDescriptionOverride

    data class Custom(val content: @Composable () -> Unit) : RaftActionCardDescriptionOverride
}

/**
 * A question card's slim frame (B, raft-design `questions.md` Shape B + `cards-in-messages.md`,
 * slock #17489): no icon tile and no "Answer question(s)" title. [title] replaces the card's when
 * needed (pre-#17489 cards), [description] is the line under it while the card waits
 * ("Fixer is asking you · 7 days left", "Waiting for Maya · 7 days left"), [reason] is the
 * agent's note drawn as one plain hint line at the top of the body without a "Reason" label.
 *
 * Answered with a server-built `summary` record line (`slock#17489`, `#17710`): folds to the header by
 * default with `Done` status, showing the record line (no `✓`, no arrow, bold chosen option only)
 * plus [executedTimeLabel]; expanding hides the header description and renders [QuestionCardAnswers]
 * followed by [QuestionCardAnsweredAt] (`Answered · <time>`) in the body without duplicating `summary`.
 * Legacy pre-#17489 answered cards (no `summary`) and ended cards keep [statusLine] inline.
 */
internal data class RaftActionCardSlim(
    val title: String?,
    val description: String?,
    val pastDeadlineLine: String? = null,
    val statusLine: AnnotatedString? = null,
    val statusCheck: Boolean = false,
    val reason: ActionCardSpecContent? = null,
    val executedTimeLabel: String? = null,
)

/**
 * Whether the frame shows, enables or busies a card Button (web `ActionCardSpecButton`). Links
 * (navigate, a URL, "Open in web", which strip makes of any button this App can't run) never
 * change the card, so they stay usable on a frozen, view-only or busy card and run nothing: a tap
 * only reports the element id. Buttons that change the card (execute, a form, a native dialog)
 * are gone on a read-only card, wait while another action runs, and are disabled on a frozen
 * card or for a viewer who can't act. [inSpecOfExecutedCard]: a done card keeps its body as the
 * record without any button (its result tree has its own).
 */
internal fun actionCardFrameButtonState(
    state: RaftActionCardFrameState,
    elementId: String,
    button: ActionCardSpecButton,
    inSpecOfExecutedCard: Boolean = false,
    /** False for a link this viewer can't follow (a navigate to another server's entity): disabled, as on the web. */
    linkNavigable: Boolean = true,
): RaftCardButtonState {
    // A result intent (`open feedback_ticket`, S0.3) only views what the done card's result names:
    // a link too, shown on the done card.
    val link =
        button.action is ActionCardSpecAction.Navigate ||
            button.action is ActionCardSpecAction.NavigateUrl ||
            button.action == ActionCardSpecAction.OpenInWeb ||
            (button.action as? ActionCardSpecAction.Open)?.intent?.resultOnly == true
    // `open mcp_account_connect` (`slock#18291`, `#wg-apps-ux:#63`): connects the viewer's own
    // account without modifying the card. Hidden once the card executes or ends, otherwise enabled
    // for any viewer (including readOnly / frozen / reconfirm / waiting / blocked cards).
    val viewersOwn = (button.action as? ActionCardSpecAction.Open)?.intent == ActionCardSpecIntent.McpAccountConnect
    val isClose = button.action is ActionCardSpecAction.Close
    return when {
        inSpecOfExecutedCard -> RaftCardButtonState.Hidden
        link -> if (linkNavigable) RaftCardButtonState.Enabled else RaftCardButtonState.Disabled
        viewersOwn ->
            when {
                state.status == RaftActionCardStatus.Executed || state.status.ended -> RaftCardButtonState.Hidden
                elementId == state.busyElementKey -> RaftCardButtonState.Busy
                state.busyElementKey != null -> RaftCardButtonState.Disabled
                else -> RaftCardButtonState.Enabled
            }
        state.readOnly || state.status == RaftActionCardStatus.Executed || state.status.ended -> RaftCardButtonState.Hidden
        elementId == state.busyElementKey -> RaftCardButtonState.Busy
        isClose && state.status == RaftActionCardStatus.ReconfirmRequired -> RaftCardButtonState.Disabled
        state.busyElementKey != null || state.status == RaftActionCardStatus.Frozen || state.blockedReason != null || state.waitingOnName != null || state.controlsDisabled -> RaftCardButtonState.Disabled
        else -> RaftCardButtonState.Enabled
    }
}

/**
 * A first-party action card drawn from its `presentation.card` (`action-card.v1`, task #36 A2):
 * the generic frame round the spec, the same for every action type (web `ActionCard`, DS
 * [RaftMessageActionCard]).
 *
 * - Header: the card's [ActionCardSpecCard.icon] (the default zap for one this build has
 *   no glyph for) and its title (a Msg in the viewer's language, entities by name).
 * - Body: the spec ([RaftCardTree]); once executed, the spec stays as the record without its
 *   buttons, then the `result` tree (web `ActionCardSpecCard`).
 * - Status, as [ThreadActionCardView]: Done with the success pixel and the [record] under the
 *   title (with a check), folded; Expired / Withdrawn folded with the [endedLine] under the title
 *   and no action button; Frozen with every action button disabled; Confirm again
 *   with the pink pixel; View only for [RaftActionCardFrameState.blockedReason] (folded, the
 *   reason under the title, buttons disabled) or [RaftActionCardFrameState.readOnly] (no action
 *   buttons). A done, frozen, to-reconfirm or view-only card folds by the reader's hand.
 * - Buttons: [actionCardFrameButtonState]. Busy: the running Button shows the spinner, the other
 *   actions wait. An error is a small warning banner under the body.
 *
 * [entityName] resolves an entity on a server (its own `serverId`, else [sourceServerId]) to the
 * name in the app's store (members, agents, channels, computers) or null, which shows the card's fallback; a card never shows a UUID.
 * [onAction] gets the tapped Button's element id; what it does (execute, confirm, form, open,
 * navigate, open in web) is the caller's (A4).
 */
@Composable
internal fun RaftActionCardView(
    card: ActionCardSpecCard,
    state: RaftActionCardFrameState,
    entityName: (ref: ActionCardSpecEntityRef, serverId: String?) -> String?,
    onAction: (elementId: String) -> Unit,
    modifier: Modifier = Modifier,
    /** `actionMetadata.sourceServerId`: where an entity without its own `serverId` lives. */
    sourceServerId: String? = null,
    displayLocale: String = rememberActionCardDisplayLocale(),
    /** Overrides whether the card starts open (a done or view-only card starts folded). */
    initiallyExpanded: Boolean? = null,
    /** Whether a link Button leads somewhere this viewer can open ([actionCardFrameButtonState] `linkNavigable`). */
    linkNavigable: (ActionCardSpecButton) -> Boolean = { true },
    /** Property labels take only their width ([RaftCardTreeContext.fitLabels]). */
    fitLabels: Boolean = false,
    /** Drawn under the body, before the error: a question card's inline answer ([ActionCardQuestionInlineForm]). */
    footer: (@Composable () -> Unit)? = null,
    /** A question card's slim frame ([RaftActionCardSlim]); null: the generic frame. */
    slim: RaftActionCardSlim? = null,
    /** Trailing control at the end of the header: the close `×` / "Closed · Undo" of a question card or a plain card (raft-design #1669). */
    headerTrailing: (@Composable () -> Unit)? = null,
    /** Overrides the header description line (`None` clears it; null uses the default frame line). */
    descriptionOverride: RaftActionCardDescriptionOverride? = null,
    /** Optional actions-row note provider for visible body buttons (schemaVersion 16 `forms[].buttonsNote`). */
    actionsRowNote: ((elementId: String, button: ActionCardSpecButton) -> String?)? = null,
    /** Optional custom renderer for visible body buttons (schemaVersion 16 `forms[].buttons`). */
    renderCustomButton: (@Composable (elementId: String, button: ActionCardSpecButton, state: RaftCardButtonState) -> Boolean)? = null,
) {
    val executed = state.status == RaftActionCardStatus.Executed
    val ended = state.status.ended
    val waitingOnName = state.waitingOnName?.takeIf { !executed && !ended && it.isNotBlank() }
    val viewOnly = !executed && !ended && waitingOnName == null && (state.readOnly || state.blockedReason != null)
    // Answered question cards carrying the server's `summary` record line (slock #17489) fold to
    // their header by default and toggle open to show QuestionCardAnswers. Cards waiting on someone
    // else (slock #17527) stay open; other blocked prepared cards fold as View only.
    val questionRecord = if (slim != null && executed) card.result?.questionRecordLine() else null
    val foldsByDefault =
        !state.keepUnfolded &&
            (questionRecord != null ||
                (slim == null && (executed || ended)) ||
                (state.blockedReason != null && waitingOnName == null && state.status == RaftActionCardStatus.Prepared))
    var expanded by remember(foldsByDefault, initiallyExpanded) { mutableStateOf(initiallyExpanded ?: !foldsByDefault) }
    fun context(inSpecOfExecutedCard: Boolean, forBody: Boolean = false) =
        RaftCardTreeContext(
            displayLocale = displayLocale,
            entityName = { ref -> entityName(ref, ref.serverIdOr(sourceServerId)) },
            onAction = onAction,
            columnGap = 8.dp,
            buttonState = { id, button -> actionCardFrameButtonState(state, id, button, inSpecOfExecutedCard, linkNavigable(button)) },
            fitLabels = fitLabels,
            actionsRowNote = if (forBody && !inSpecOfExecutedCard) actionsRowNote else null,
            renderCustomButton = if (forBody && !inSpecOfExecutedCard) renderCustomButton else null,
        )
    val context = context(inSpecOfExecutedCard = executed, forBody = true)
    val cardTitle = actionCardMsgPlainMentions(card.title, context)
    val slimDescription = slim?.description?.takeIf { !executed && !ended && it.isNotBlank() }
    val title = state.titleOverride?.takeIf { it.isNotBlank() } ?: slim?.title?.takeIf { it.isNotBlank() } ?: cardTitle
    val foldedResult =
        if ((executed || ended) && slim == null && !state.hideFoldedResult) card.result?.let { result -> actionCardFoldedResult(result, cardTitle, context) } else null
    RaftDesignSystemTheme {
        val iconColor = raftArgbHex(RaftTheme.colors.foregroundMuted)
        val waitingStatus = stringResource(Res.string.thread_action_card_status_waiting)
        val statusText =
            state.statusLabelOverride
                ?: when {
                    // Answered question cards with server summary fold with Done; legacy / ended slim cards use statusLine instead.
                    questionRecord != null -> stringResource(Res.string.common_done)
                    slim != null && (executed || ended) -> null
                    executed -> stringResource(Res.string.common_done)
                    state.status == RaftActionCardStatus.Declined -> stringResource(Res.string.thread_action_card_status_declined)
                    state.status == RaftActionCardStatus.Closed -> stringResource(Res.string.thread_action_card_status_closed)
                    state.status == RaftActionCardStatus.Expired -> stringResource(Res.string.thread_action_card_status_expired)
                    state.status == RaftActionCardStatus.Handled -> stringResource(Res.string.action_card_question_status_handled)
                    state.status == RaftActionCardStatus.Withdrawn -> stringResource(Res.string.thread_action_card_status_withdrawn)
                    state.status == RaftActionCardStatus.Ended -> stringResource(Res.string.thread_action_card_view_only)
                    state.status == RaftActionCardStatus.Frozen -> stringResource(Res.string.thread_action_card_frozen)
                    state.status == RaftActionCardStatus.ReconfirmRequired -> stringResource(Res.string.thread_action_card_status_reconfirm)
                    state.questionPastDeadline -> stringResource(Res.string.thread_action_card_status_expired)
                    waitingOnName != null -> waitingStatus
                    viewOnly && (slim == null || state.blockedReason != null) -> stringResource(Res.string.thread_action_card_view_only)
                    else -> null
                }
        RaftMessageActionCard(
            title = title,
            modifier = modifier,
            showIcon = slim == null,
            icon =
                actionCardIconName(card.icon)?.let { name ->
                    { RaftLucideIcon(name = name, color = iconColor, modifier = Modifier.size(RaftMessageActionCardDefaults.HeaderGlyphSize)) }
                },
            description =
                when {
                    descriptionOverride is RaftActionCardDescriptionOverride.None -> null
                    descriptionOverride is RaftActionCardDescriptionOverride.Custom -> descriptionOverride.content
                    questionRecord != null ->
                        if (expanded) {
                            null
                        } else {
                            { QuestionCardRecordLine(record = questionRecord, timeLabel = slim?.executedTimeLabel, context = context) }
                        }
                    slim != null -> {
                        val primaryLine =
                            (if (waitingOnName != null) slimDescription else (state.blockedReason ?: slimDescription))
                                ?.takeIf { it.isNotBlank() }
                        val pastDeadlineLine =
                            slim.pastDeadlineLine
                                ?.takeIf { !executed && !ended && (waitingOnName != null || state.blockedReason == null) && it.isNotBlank() }
                        when {
                            primaryLine != null && pastDeadlineLine != null -> {
                                {
                                    Column {
                                        RaftMessageActionCardHeaderDescription(primaryLine)
                                        RaftMessageActionCardHeaderDescription(
                                            pastDeadlineLine,
                                            modifier = Modifier.testTag(ACTION_CARD_QUESTION_PAST_DEADLINE_TAG),
                                        )
                                    }
                                }
                            }
                            primaryLine != null -> {
                                { RaftMessageActionCardHeaderDescription(primaryLine) }
                            }
                            pastDeadlineLine != null -> {
                                {
                                    RaftMessageActionCardHeaderDescription(
                                        pastDeadlineLine,
                                        modifier = Modifier.testTag(ACTION_CARD_QUESTION_PAST_DEADLINE_TAG),
                                    )
                                }
                            }
                            else -> null
                        }
                    }
                    executed -> {
                        val committedByLine = state.committedByLine
                        val plainRecord = state.record?.takeIf { it.isNotBlank() }
                        val outcome = state.outcomeLine?.takeIf { it.isNotBlank() }
                        if (committedByLine != null || plainRecord != null || outcome != null) {
                            {
                                // Styled in the card's slot, where the theme's typography is provided.
                                val recordLine = committedByLine?.annotated() ?: plainRecord?.let(::AnnotatedString)
                                // Folded, what came of it after an arrow (web ActionCardFoldedResult): "✓ By Ada · 20:28 → Sent to Raft".
                                val shownRecord = recordLine?.let { line ->
                                    foldedResult?.takeIf { !expanded }?.let { line + AnnotatedString(" $ACTION_CARD_RESULT_ARROW$it") } ?: line
                                }
                                if (shownRecord != null && outcome != null) {
                                    Column {
                                        RaftMessageActionCardHeaderDescription(shownRecord, check = true)
                                        RaftMessageActionCardHeaderDescription(
                                            outcome,
                                            modifier = Modifier.testTag("action-card-outcome"),
                                            check = false,
                                        )
                                    }
                                } else if (shownRecord != null) {
                                    RaftMessageActionCardHeaderDescription(shownRecord, check = true)
                                } else if (outcome != null) {
                                    RaftMessageActionCardHeaderDescription(
                                        outcome,
                                        modifier = Modifier.testTag("action-card-outcome"),
                                        check = true,
                                    )
                                }
                            }
                        } else {
                            null
                        }
                    }
                    ended -> {
                        val endedText = state.endedLine?.takeIf { it.isNotBlank() }
                        val shownEnded =
                            when {
                                endedText != null && foldedResult != null && !expanded -> "$endedText $ACTION_CARD_RESULT_ARROW$foldedResult"
                                endedText != null -> endedText
                                foldedResult != null && !expanded -> foldedResult
                                else -> null
                            }
                        shownEnded?.let { line -> { RaftMessageActionCardHeaderDescription(line) } }
                    }
                    else -> state.blockedReason?.takeIf { waitingOnName == null && foldsByDefault }?.let { reason -> { RaftMessageActionCardHeaderDescription(reason) } }
                },
            status = statusText,
            statusTone =
                state.statusToneOverride
                    ?: when {
                        executed -> RaftMessageActionCardStatusTone.Success
                        state.status == RaftActionCardStatus.ReconfirmRequired -> RaftMessageActionCardStatusTone.Accent
                        else -> RaftMessageActionCardStatusTone.Neutral
                    },
            expanded = expanded,
            onExpandedChange = if (statusText != null) ({ expanded = it }) else null,
            toggleLabel = stringResource(Res.string.thread_action_card_toggle_details),
            headerTrailing = headerTrailing,
            // Design B (#proj-raft-ui:#337): the header says "Waiting" (or "Expired" on soft expiry, slock #18039); whom, in full, where the buttons were.
            waitingOn = waitingOnName?.takeIf { statusText == waitingStatus || state.questionPastDeadline }?.let { actionCardWaitingOnLine(it, state.onOpenWaitingOn) },
        ) {
            slim?.reason?.let { reason -> QuestionCardReason(reason = reason, context = context) }
            // Done or ended (web ActionCardSpecCard `withResultRows`): the result's rows join the body's
            // property list and its other items go before the body's reason; the rest (its buttons) follows.
            val merged =
                remember(card.spec, card.result, executed, ended, slim == null) {
                    card.result?.takeIf { (executed || ended) && slim == null }?.let { result -> withResultRows(card.spec, result) }
                }
            val body = merged?.body ?: card.spec
            if (body.hasVisibleContent()) {
                RaftCardTree(body.root, body.elements, context)
            }
            if (questionRecord != null) {
                val resultContext = context(inSpecOfExecutedCard = false)
                card.result?.let { result ->
                    QuestionCardAnswers(tree = result.withoutQuestionRecord(), context = resultContext)
                    QuestionCardAnsweredAt(timeLabel = slim?.executedTimeLabel)
                }
            } else {
                merged?.result?.takeIf { it.hasVisibleContent() }?.let { result -> RaftCardTree(result.root, result.elements, context(inSpecOfExecutedCard = false)) }
                slim?.statusLine?.takeIf { (executed || ended) && it.isNotBlank() }?.let { line -> QuestionStatusLine(line, check = slim.statusCheck) }
            }
            footer?.invoke()
            state.error?.takeIf { it.isNotBlank() }?.let { error ->
                RaftBanner(description = error, status = RaftBannerStatus.Warning, size = RaftBannerSize.Sm)
                RaftTraceIdNote(state.errorTraceId)
            }
        }
    }
}

/** The title is one plain line of the header: entities as mentions, without their styling. */
private fun actionCardMsgPlainMentions(msg: build.raft.app.data.ActionCardSpecMsg, context: RaftCardTreeContext): String =
    actionCardMsgText(msg, context).text

/** Before a folded done card's result: punctuation, not copy; the no-break space keeps the arrow on its first word's line. */
private const val ACTION_CARD_RESULT_ARROW = "\u2192\u00a0"

/**
 * A done card's result section's first item as its folded header names it (web `resultHeadline` +
 * `ActionCardFoldedResult`): the first Text or EntityRef in the tree's order, through its Stacks,
 * past its buttons and its actions row; null when the section starts with anything else (a Field,
 * a badge, a notice), or when the card's [title] already says it (it would only repeat a name).
 */
internal fun actionCardFoldedResult(result: ActionCardSpecTree, title: String, context: RaftCardTreeContext): String? {
    // Some(text) found, Some(null) a first item it cannot name, null nothing here (keep looking).
    fun visit(id: String, depth: Int): Pair<String?, Boolean>? {
        val node = result.elements[id] ?: return null
        if (depth > 8) return null
        return when (node) {
            is ActionCardSpecDisplayElement.Text ->
                when (val text = node.text) {
                    is ActionCardSpecContent.Plain -> text.text
                    is ActionCardSpecContent.Message -> actionCardMsgPlain(text.msg, context)
                } to true
            is ActionCardSpecDisplayElement.EntityRef -> actionCardEntityName(node.ref, context) to true
            is ActionCardSpecButton -> null
            is CardStack ->
                if (node.role == CardStackRole.Actions) null else node.children.orEmpty().firstNotNullOfOrNull { child -> visit(child, depth + 1) }
            else -> null to true
        }
    }
    val text = visit(result.root, 0)?.first?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    fun word(value: String) = value.trim().lowercase().removePrefix("#").removePrefix("@")
    return text.takeIf { word(it) !in word(title) }
}

/**
 * The waiting row's words (web `ActionCardWaitingOnRow`, raft-design #1542): "Waiting on **{name}**
 * to answer", one sentence for every card kind; the name bold in `foreground` (MessageReferenceText
 * `secondary`) and, with [onOpen], a link that opens the person as a card's names do. The words
 * before and after the name each wrap whole ([waitingOnWords], web's `keep-all`, slock #17680): a long
 * name never leaves "回" on one line and "答" on the next; the name itself still wraps.
 */
@Composable
internal fun actionCardWaitingOnLine(name: String, onOpen: (() -> Unit)?): AnnotatedString {
    val text = stringResource(Res.string.action_card_question_waiting_for_answer, name)
    val nameStyle = SpanStyle(fontWeight = FontWeight.Bold, color = RaftTheme.colors.foreground)
    return buildAnnotatedString {
        val at = text.indexOf(name)
        if (at < 0) {
            append(text)
            return@buildAnnotatedString
        }
        append(waitingOnWords(text.substring(0, at)))
        if (onOpen != null) {
            withLink(LinkAnnotation.Clickable("waiting-on", TextLinkStyles(nameStyle)) { onOpen() }) { append(name) }
        } else {
            withStyle(nameStyle) { append(name) }
        }
        append(waitingOnWords(text.substring(at + name.length)))
    }
}

/**
 * The waiting row's fixed words as one piece ([raftKeepTogether]): "回答" and "to answer" move to the
 * next line together. The spaces at their ends, beside the name, stay breakable, so the line still
 * breaks between the words and the name.
 */
internal fun waitingOnWords(words: String): String {
    val core = words.trim()
    if (core.isEmpty()) return words
    val start = words.indexOf(core)
    return words.substring(0, start) + raftKeepTogether(core) + words.substring(start + core.length)
}

/** A done card's "Committed by {name} · {time}": [text] is the localized sentence with [name] in it. */
internal data class ActionCardCommittedByLine(val text: String, val name: String, val timeLabel: String?)

/**
 * Web `CommittedByLine` (slock actionCardCommon.tsx): "Committed by **Ava** · `11/29 17:41`", the
 * name in `font-semibold text-foreground`, the time after a dot in `font-mono text-mono-meta`;
 * the rest keeps the line's `foreground-muted`.
 */
@Composable
internal fun ActionCardCommittedByLine.annotated(): AnnotatedString {
    val colors = RaftTheme.colors
    val timeStyle = RaftTheme.typography.monoMeta
    return buildAnnotatedString {
        val at = if (name.isBlank()) -1 else text.indexOf(name)
        if (at < 0) {
            append(text)
        } else {
            append(text.substring(0, at))
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.foreground)) { append(name) }
            append(text.substring(at + name.length))
        }
        // A narrow line wraps before the name, never between the name and its time (web CommittedByLine, slock #19003).
        if (timeLabel != null) {
            append(raftKeepTogether(" · "))
            withStyle(
                SpanStyle(
                    fontFamily = timeStyle.fontFamily,
                    fontSize = timeStyle.fontSize,
                    fontWeight = FontWeight.Normal,
                    fontFeatureSettings = "tnum",
                ),
            ) { append(raftKeepTogether(timeLabel)) }
        }
    }
}
