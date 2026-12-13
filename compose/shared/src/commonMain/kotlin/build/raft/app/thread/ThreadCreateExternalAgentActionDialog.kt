package build.raft.app.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.app.ExternalSetupCopyField
import build.raft.app.RaftTraceIdNote
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.rememberRaftTextareaEditorModifier
import build.raft.app.currentRaftDateTimeContext
import build.raft.app.data.CreateExternalAgentOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.EXTERNAL_AGENT_CARD_STEP_UP_ACTION
import build.raft.app.data.ExternalAgentCardApi
import build.raft.app.data.ExternalAgentCardChoice
import build.raft.app.data.ExternalAgentConfirmRefusal
import build.raft.app.data.ExternalAgentLoginCancelOutcome
import build.raft.app.data.ExternalAgentLoginCancelRefusal
import build.raft.app.data.ExternalAgentRunBy
import build.raft.app.data.PROFILE_DESCRIPTION_MAX_LENGTH
import build.raft.app.data.SecondFactorStepUpCoordinator
import build.raft.app.data.SecondFactorStepUpOutcome
import build.raft.app.data.SecondFactorStepUpWebTarget
import build.raft.app.data.NetworkExternalAgentCardApi
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.model.MemberKind
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.externalAgentCardDefaults
import build.raft.app.data.isActionCardVersionMismatch
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.externalAgentServerUrl
import build.raft.app.externalProfileSlug
import build.raft.app.get
import build.raft.app.rememberRaftMessageTimeFormat
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckboxRow
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.RaftDialogSheetSurface
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldDefaults
import build.raft.designsystem.components.RaftTextarea
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftStrings
import build.raft.designsystem.theme.RaftStrings
import build.raft.designsystem.theme.joinList
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.launch

// An agent's `agent:create_external` card (botiverse/slock #18640 / #18647 / #18652 / #18809,
// #raft-architecture:#64), the App's part of it: Create agent (`open` create_external_agent,
// schemaVersion 13) opens this dialog prefilled from the card, as web
// `CreateExternalAgentFromCardDialog`: the person may edit the name and description, drop channels
// and switch "run by the agent that proposed it" to "I'll sign it in myself", never the other way;
// what they confirm is said in so many words (the proposer will run and control it and get its
// login; unless the proposer is known to be external, that the login is saved on the Computer it
// runs on), in one line under the choice. Create sends the card's own confirm (step-up
// `agent_credential_mint` first when the server asks); then, run by the proposer, that it waits
// for the proposer to claim its login, else the browser sign-in steps. The done card's Cancel login
// (`open` cancel_external_agent_login, schemaVersion 14) asks first, then cancels by the card.

/** The external agent dialog an `agent:create_external` card's Create agent opened. */
internal data class ThreadCreateExternalAgentDialogState(
    val messageId: String,
    val card: ThreadActionCard,
)

/** The "Cancel this login?" confirmation a done `agent:create_external` card's Cancel login opened. */
internal data class ThreadCancelExternalAgentLoginDialogState(
    val messageId: String,
    val card: ThreadActionCard,
)

/** One card channel as this viewer may use it: [addable] when the App knows it (a channel the viewer can see). */
internal data class ExternalAgentChannelRow(
    val id: String,
    val name: String?,
    val addable: Boolean,
)

/** What a Create came to, as the dialog shows it. */
internal sealed interface ExternalAgentSubmitResult {
    data class Created(val created: CreateExternalAgentOutcome.Created) : ExternalAgentSubmitResult

    /** A refusal the person can act on, in their words. */
    data class Refused(val refusal: ExternalAgentConfirmRefusal) : ExternalAgentSubmitResult

    /** Anything else: the server's words when it gave any, and the trace id. */
    data class Failed(val serverMessage: String?, val traceId: String?) : ExternalAgentSubmitResult

    /** Nothing more to do here: the card ended meanwhile, the session expired, or "Verify it's you" was closed. */
    data class Closed(val keepOpen: Boolean) : ExternalAgentSubmitResult

    /**
     * 409 `CONFIRMATION_VERSION_MISMATCH` with the card (slock #18929): nothing was made; [card] is
     * the card as it is now (applied to the thread). The dialog redraws from it and asks the person
     * to check it and press again; nothing is sent again for them.
     */
    data class CardChanged(val card: ThreadActionCard) : ExternalAgentSubmitResult
}

internal const val ExternalAgentFromCardDialogTestTag = "external-agent-card-dialog"
internal const val ExternalAgentFromCardCreatedTestTag = "external-agent-card-created"

/**
 * Runs the confirm through [api] behind [stepUp] (`agent_credential_mint`): the answer's card is
 * applied ([applyCard]) whether it was made or ended meanwhile; a 401 goes to [onNoPermission],
 * true when the route took it over (sign in again).
 */
internal suspend fun submitCreateExternalAgent(
    api: ExternalAgentCardApi,
    stepUp: SecondFactorStepUpCoordinator?,
    webTarget: SecondFactorStepUpWebTarget?,
    messageId: String,
    card: ThreadActionCard,
    choice: ExternalAgentCardChoice,
    applyCard: (messageId: String, card: ThreadActionCard) -> Unit,
    onNoPermission: (DataResult.NoPermission) -> Boolean,
    /** Re-reads the card's message (web `rereadActionCard`) after a stale-version refusal without the card. */
    rereadCard: suspend () -> ThreadActionCard? = { null },
): ExternalAgentSubmitResult {
    val result =
        if (stepUp == null) {
            api.createExternalAgent(messageId, card, choice)
        } else {
            when (val outcome = stepUp.run(webTarget = webTarget, action = EXTERNAL_AGENT_CARD_STEP_UP_ACTION) { api.createExternalAgent(messageId, card, choice) }) {
                is SecondFactorStepUpOutcome.Completed -> outcome.result
                SecondFactorStepUpOutcome.Cancelled -> return ExternalAgentSubmitResult.Closed(keepOpen = true)
            }
        }
    return when (result) {
        is DataResult.Content ->
            when (val outcome = result.data) {
                is CreateExternalAgentOutcome.Created -> {
                    outcome.card?.let { applyCard(messageId, it) }
                    ExternalAgentSubmitResult.Created(outcome)
                }
                is CreateExternalAgentOutcome.Ended -> {
                    outcome.card?.let { applyCard(messageId, it) }
                    ExternalAgentSubmitResult.Closed(keepOpen = false)
                }
                is CreateExternalAgentOutcome.Refused -> ExternalAgentSubmitResult.Refused(outcome.refusal)
            }
        is DataResult.Error -> {
            val error = result.error
            val current = error.currentActionCard?.takeIf { error.isActionCardVersionMismatch() }
            when {
                // Changed since drawn: drawn as it is now, in the thread and in this dialog.
                current != null -> {
                    applyCard(messageId, current)
                    ExternalAgentSubmitResult.CardChanged(current)
                }
                else -> {
                    // A stale version without the card: the server's words, and the message re-read.
                    if (error.isActionCardVersionMismatch()) {
                        runCatchingPreservingCancellation { rereadCard() }.getOrNull()?.let { applyCard(messageId, it) }
                    }
                    ExternalAgentSubmitResult.Failed(error.serverMessage?.takeIf { it.isNotBlank() }, error.traceId)
                }
            }
        }
        // A sign-in the route takes over closes the dialog; any other refusal is the person's own words for it.
        is DataResult.NoPermission ->
            if (onNoPermission(result)) {
                ExternalAgentSubmitResult.Closed(keepOpen = false)
            } else {
                ExternalAgentSubmitResult.Refused(ExternalAgentConfirmRefusal.Forbidden)
            }
        is DataResult.Empty -> ExternalAgentSubmitResult.Failed(null, null)
    }
}

@Composable
private fun ExternalAgentConfirmRefusal.text(proposerName: String): String =
    when (this) {
        ExternalAgentConfirmRefusal.FeatureDisabled -> stringResource(Res.string.external_agent_from_card_confirm_error_feature_disabled)
        ExternalAgentConfirmRefusal.Widens -> stringResource(Res.string.external_agent_from_card_confirm_error_widens)
        ExternalAgentConfirmRefusal.ProposerGone -> stringResource(Res.string.external_agent_from_card_confirm_error_proposer_gone, proposerName)
        ExternalAgentConfirmRefusal.NameTaken -> stringResource(Res.string.external_agent_from_card_confirm_error_name_taken)
        ExternalAgentConfirmRefusal.NameConfusable -> stringResource(Res.string.external_agent_from_card_confirm_error_name_confusable)
        ExternalAgentConfirmRefusal.InvalidName -> stringResource(Res.string.external_agent_from_card_confirm_error_invalid_name)
        ExternalAgentConfirmRefusal.Forbidden -> stringResource(Res.string.external_agent_from_card_confirm_error_forbidden)
        ExternalAgentConfirmRefusal.NoSeat -> stringResource(Res.string.external_agent_from_card_confirm_error_no_seat)
    }

/**
 * The external agent dialog over [card] (web `CreateExternalAgentFromCardDialog`). [proposerName]
 * is `@name` of the proposing agent (or the fallback words), [proposerKnownExternal] whether it is
 * known to run outside Raft's Computers (then the "saved on the Computer" line is left out),
 * [channels] the card's channels as this viewer may use them, [channelName] a channel's name for
 * the Joined line once made. [submit] runs the confirm ([submitCreateExternalAgent]).
 */
@Composable
internal fun ThreadCreateExternalAgentDialogContent(
    card: ThreadActionCard,
    proposerName: String,
    proposerKnownExternal: Boolean,
    channels: List<ExternalAgentChannelRow>,
    channelName: (id: String) -> String?,
    submit: suspend (ExternalAgentCardChoice) -> ExternalAgentSubmitResult,
    onDismiss: () -> Unit,
    serverUrl: String = externalAgentServerUrl(null),
    formatTimestamp: ((String) -> String?)? = null,
    /** Draws the sheet's surface without its window, for screenshot fixtures. */
    surfaceOnly: Boolean = false,
) {
    val defaults = remember(card) { card.externalAgentCardDefaults() }
    var name by remember(card) { mutableStateOf(defaults.name) }
    var description by remember(card) { mutableStateOf(defaults.description) }
    var runBy by remember(card) { mutableStateOf(defaults.runBy) }
    // Unticked by the person; a channel they can't use is never ticked whatever this says.
    var dropped by remember(card) { mutableStateOf(emptySet<String>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var errorTraceId by remember { mutableStateOf<String?>(null) }
    var refusal by remember { mutableStateOf<ExternalAgentConfirmRefusal?>(null) }
    var made by remember { mutableStateOf<CreateExternalAgentOutcome.Created?>(null) }
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestSubmit by rememberUpdatedState(submit)
    val createFailed = stringResource(Res.string.external_agent_create_failed)
    val cardChanged = stringResource(Res.string.thread_action_card_changed)
    val kept = channels.filter { it.addable && it.id !in dropped }.map { it.id }.toSet()

    val created = made
    if (created != null) {
        ThreadExternalAgentCreatedContent(
            created = created,
            proposerName = proposerName,
            channelName = channelName,
            serverUrl = serverUrl,
            formatTimestamp = formatTimestamp,
            onDone = { latestOnDismiss() },
            surfaceOnly = surfaceOnly,
        )
        return
    }

    fun create() {
        if (name.isBlank() || busy) return
        busy = true
        error = null
        errorTraceId = null
        refusal = null
        val choice = ExternalAgentCardChoice(name = name, description = description, runBy = runBy, channelIds = kept)
        scope.launch {
            val result = latestSubmit(choice)
            busy = false
            when (result) {
                is ExternalAgentSubmitResult.Created -> made = result.created
                is ExternalAgentSubmitResult.Refused -> refusal = result.refusal
                is ExternalAgentSubmitResult.Failed -> {
                    error = result.serverMessage ?: createFailed
                    errorTraceId = result.traceId
                }
                is ExternalAgentSubmitResult.Closed -> if (!result.keepOpen) latestOnDismiss()
                // The host redraws this dialog from the card as it is now; check it, then press again.
                is ExternalAgentSubmitResult.CardChanged -> {
                    error = cardChanged
                    errorTraceId = null
                }
            }
        }
    }

    RaftDesignSystemTheme {
        val colors = RaftTheme.colors
        val typography = RaftTheme.typography
        ExternalAgentSheet(
            surfaceOnly = surfaceOnly,
            onDismissRequest = { if (!busy) latestOnDismiss() },
            title = stringResource(Res.string.external_agent_from_card_title),
            commitLabel = stringResource(Res.string.external_agent_from_card_create),
            onCommit = { create() },
            modifier = Modifier.testTag(ExternalAgentFromCardDialogTestTag),
            commitEnabled = name.isNotBlank() && !busy,
            commitLoading = busy,
            closeEnabled = !busy,
        ) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val shownError = refusal?.text(proposerName) ?: error
                if (shownError != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RaftText(
                            shownError,
                            modifier = Modifier.testTag("external-agent-card-error"),
                            style = typography.callout,
                            color = colors.dangerStrong,
                        )
                        if (refusal == null) RaftTraceIdNote(errorTraceId)
                    }
                }
                RaftField(label = stringResource(Res.string.external_agent_create_name), modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                    RaftTextField(
                        value = name,
                        onValueChange = { name = it },
                        modifier = Modifier.fillMaxWidth().testTag("external-agent-card-name"),
                        keyboardOptions = RaftTextFieldDefaults.NoAutoCorrectKeyboardOptions,
                    )
                }
                RaftField(
                    label = stringResource(Res.string.external_agent_create_description),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    optional = true,
                ) {
                    RaftTextarea(
                        value = description,
                        onValueChange = { description = it.take(PROFILE_DESCRIPTION_MAX_LENGTH) },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = stringResource(Res.string.external_agent_create_description_placeholder),
                        minHeight = 82.dp,
                        maxHeight = 92.dp,
                        inputModifier = rememberRaftTextareaEditorModifier(),
                    )
                }
                RaftField(label = stringResource(Res.string.external_agent_from_card_run_by), modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // The card's own `human` offers no choice at all: only ever towards the person signing it in.
                        if (defaults.runBy == ExternalAgentRunBy.Proposer) {
                            RaftRadioGroup(Modifier.fillMaxWidth()) {
                                RaftRadioRow(
                                    label = stringResource(Res.string.external_agent_from_card_run_by_proposer_option, proposerName),
                                    selected = runBy == ExternalAgentRunBy.Proposer,
                                    onClick = { runBy = ExternalAgentRunBy.Proposer },
                                    modifier = Modifier.testTag("external-agent-card-run-by-proposer"),
                                    enabled = !busy,
                                )
                                RaftRadioRow(
                                    label = stringResource(Res.string.external_agent_from_card_run_by_human_option),
                                    selected = runBy == ExternalAgentRunBy.Human,
                                    onClick = { runBy = ExternalAgentRunBy.Human },
                                    modifier = Modifier.testTag("external-agent-card-run-by-human"),
                                    enabled = !busy,
                                )
                            }
                        }
                        // What the person confirms, in one line that follows the choice: not helper text,
                        // the consent itself. Run by the proposer, it runs and controls it and gets its
                        // login, and (unless known to be external, web `proposerKnownExternal`) the
                        // login is saved on the proposer's Computer, whose owner can read it.
                        RaftText(
                            when {
                                runBy == ExternalAgentRunBy.Human -> stringResource(Res.string.external_agent_from_card_consent_human)
                                proposerKnownExternal -> stringResource(Res.string.external_agent_from_card_consent_proposer, proposerName)
                                else -> stringResource(Res.string.external_agent_from_card_consent_proposer_hosted, proposerName)
                            },
                            modifier = Modifier.testTag("external-agent-card-consent"),
                            style = typography.callout,
                            color = colors.foreground,
                        )
                    }
                }
                if (channels.isNotEmpty()) {
                    RaftField(label = stringResource(Res.string.external_agent_from_card_channels), modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                        Column(Modifier.testTag("external-agent-card-channels")) {
                            val unknownChannel = stringResource(Res.string.external_agent_from_card_channel_unknown)
                            val notVisible = stringResource(Res.string.external_agent_from_card_channel_not_visible)
                            channels.forEach { row ->
                                RaftCheckboxRow(
                                    label = row.name?.let { "#${it.removePrefix("#")}" } ?: unknownChannel,
                                    checked = row.addable && row.id !in dropped,
                                    onCheckedChange = { checked -> dropped = if (checked) dropped - row.id else dropped + row.id },
                                    modifier = Modifier.testTag("external-agent-card-channel-${row.id}"),
                                    description = if (row.addable) null else notVisible,
                                    enabled = !busy && row.addable,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Made: the channels it joined, then the claim wait (run by the proposer) or the browser sign-in steps. Never "connected". */
@Composable
internal fun ThreadExternalAgentCreatedContent(
    created: CreateExternalAgentOutcome.Created,
    proposerName: String,
    channelName: (id: String) -> String?,
    serverUrl: String,
    formatTimestamp: ((String) -> String?)?,
    onDone: () -> Unit,
    surfaceOnly: Boolean = false,
) {
    val agentLabel = "@${created.name.removePrefix("@")}"
    val dateTimeContext = currentRaftDateTimeContext(null)
    val messageTime = rememberRaftMessageTimeFormat()
    val resolveTimestamp: (String) -> String? =
        formatTimestamp ?: { raw -> messageTime.format(raw, dateTimeContext) ?: dateTimeContext?.formatTimestampLabel(raw)?.takeIf { it != raw } }
    RaftDesignSystemTheme {
        val colors = RaftTheme.colors
        val typography = RaftTheme.typography
        ExternalAgentSheet(
            surfaceOnly = surfaceOnly,
            onDismissRequest = onDone,
            title = stringResource(Res.string.external_agent_from_card_created_title, agentLabel),
            commitLabel = stringResource(Res.string.common_done),
            onCommit = onDone,
            modifier = Modifier.testTag(ExternalAgentFromCardCreatedTestTag),
            cancelVisible = false,
        ) {
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val unknownChannel = stringResource(Res.string.external_agent_from_card_channel_unknown)
                RaftText(
                    if (created.channelIds.isEmpty()) {
                        stringResource(Res.string.external_agent_from_card_joined_none)
                    } else {
                        stringResource(
                            Res.string.external_agent_from_card_joined,
                            externalAgentJoinedChannels(created.channelIds, channelName, unknownChannel, LocalRaftStrings.current),
                        )
                    },
                    modifier = Modifier.testTag("external-agent-card-joined"),
                    style = typography.callout,
                    color = colors.foreground,
                )
                if (created.runBy == ExternalAgentRunBy.Proposer) {
                    val deadline = created.loginClaimExpiresAt?.let(resolveTimestamp)?.takeIf { it.isNotBlank() }
                    RaftText(
                        if (deadline != null) {
                            stringResource(Res.string.external_agent_from_card_waiting_for_claim, proposerName, deadline)
                        } else {
                            stringResource(Res.string.external_agent_from_card_waiting_for_claim_within, proposerName)
                        },
                        modifier = Modifier.testTag("external-agent-card-waiting"),
                        style = typography.callout,
                        color = colors.foreground,
                    )
                } else {
                    // Run by a person: `raft agent login start`, the approval page (their own code, this
                    // agent, approve), then `raft agent login wait` (web `BrowserSignInSteps`).
                    val agentId = created.agentId.orEmpty()
                    val slug = externalProfileSlug(created.name.removePrefix("@"), agentId)
                    Column(Modifier.testTag("external-agent-card-sign-in-steps"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        RaftText(stringResource(Res.string.external_agent_from_card_sign_in_intro, agentLabel), style = typography.callout, color = colors.foreground)
                        RaftText(stringResource(Res.string.external_agent_from_card_sign_in_step1), style = typography.body.copy(fontWeight = FontWeight.SemiBold))
                        ExternalSetupCopyField("raft agent login start --server $serverUrl --agent $agentId --profile-slug $slug")
                        RaftText(stringResource(Res.string.external_agent_from_card_sign_in_step2, agentLabel), style = typography.body.copy(fontWeight = FontWeight.SemiBold))
                        RaftText(
                            stringResource(Res.string.external_agent_from_card_sign_in_own_code),
                            style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.foreground,
                        )
                        RaftText(stringResource(Res.string.external_agent_from_card_sign_in_step3), style = typography.body.copy(fontWeight = FontWeight.SemiBold))
                        ExternalSetupCopyField("raft agent login wait --server $serverUrl --agent $agentId --profile-slug $slug --device-code <code>")
                    }
                }
            }
        }
    }
}

/** The sheet in its window, or with [surfaceOnly] its surface alone (screenshot fixtures). */
@Composable
private fun ExternalAgentSheet(
    surfaceOnly: Boolean,
    onDismissRequest: () -> Unit,
    title: String,
    commitLabel: String,
    onCommit: () -> Unit,
    modifier: Modifier,
    commitEnabled: Boolean = true,
    commitLoading: Boolean = false,
    closeEnabled: Boolean = true,
    cancelVisible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (surfaceOnly) {
        RaftDialogSheetSurface(
            title = title,
            commitLabel = commitLabel,
            onCommit = onCommit,
            onClose = onDismissRequest,
            modifier = modifier,
            commitEnabled = commitEnabled,
            commitLoading = commitLoading,
            closeLabel = stringResource(Res.string.common_close),
            closeEnabled = closeEnabled,
            content = content,
        )
    } else {
        RaftDialogSheet(
            onDismissRequest = onDismissRequest,
            title = title,
            commitLabel = commitLabel,
            onCommit = onCommit,
            modifier = modifier,
            commitEnabled = commitEnabled,
            commitLoading = commitLoading,
            cancelLabel = stringResource(Res.string.common_cancel),
            closeEnabled = closeEnabled,
            cancelVisible = cancelVisible,
            content = content,
        )
    }
}

/**
 * The channels a made agent joined, for "Joined …": `#name` (or [unknownChannel]) joined with the
 * locale's list separator ([RaftStrings.listPair], `common_list_pair`: "、" in Chinese and
 * Japanese, ", " otherwise).
 */
internal fun externalAgentJoinedChannels(
    channelIds: List<String>,
    channelName: (id: String) -> String?,
    unknownChannel: String,
    strings: RaftStrings,
): String = strings.joinList(channelIds.map { id -> channelName(id)?.let { "#${it.removePrefix("#")}" } ?: unknownChannel })

/** A cancel's refusal in the person's words (web `externalAgentLoginCancelErrorText`). */
@Composable
internal fun ExternalAgentLoginCancelRefusal.text(): String =
    when (this) {
        ExternalAgentLoginCancelRefusal.NotFound -> stringResource(Res.string.external_agent_from_card_cancel_login_not_found)
        ExternalAgentLoginCancelRefusal.Claimed -> stringResource(Res.string.external_agent_from_card_cancel_login_claimed)
        ExternalAgentLoginCancelRefusal.Expired -> stringResource(Res.string.external_agent_from_card_cancel_login_expired)
        ExternalAgentLoginCancelRefusal.Failed -> stringResource(Res.string.external_agent_from_card_cancel_login_failed)
    }

/**
 * "Cancel this login?" over a done `agent:create_external` card (web `useCreateExternalAgentCard`
 * `cancelDialog`): Keep waiting, or Cancel login, which [cancel]s by the card. 200 needs nothing
 * more (the server pushes the card redrawn); a refusal is said under the question.
 */
@Composable
internal fun ThreadCancelExternalAgentLoginDialogContent(
    proposerName: String,
    agentName: String,
    cancel: suspend () -> ExternalAgentLoginCancelOutcome,
    onDismiss: () -> Unit,
) {
    var busy by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<ExternalAgentLoginCancelOutcome.Refused?>(null) }
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val latestCancel by rememberUpdatedState(cancel)
    val agentLabel = "@${agentName.removePrefix("@")}"
    RaftDesignSystemTheme {
        RaftDialog(
            onDismissRequest = { if (!busy) latestOnDismiss() },
            title = stringResource(Res.string.external_agent_from_card_cancel_login_title),
            description = stringResource(Res.string.external_agent_from_card_cancel_login_message, proposerName, agentLabel),
            modifier = Modifier.testTag("external-agent-cancel-login-dialog"),
            size = RaftDialogSize.Sm,
            dismissOnClickOutside = false,
            closeLabel = stringResource(Res.string.common_close),
            footer = {
                RaftButton(
                    text = stringResource(Res.string.external_agent_from_card_cancel_login_keep),
                    onClick = { latestOnDismiss() },
                    enabled = !busy,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                )
                RaftButton(
                    text = stringResource(Res.string.external_agent_from_card_cancel_login),
                    onClick = {
                        if (!busy) {
                            busy = true
                            refused = null
                            scope.launch {
                                val outcome = latestCancel()
                                busy = false
                                when (outcome) {
                                    is ExternalAgentLoginCancelOutcome.Cancelled -> latestOnDismiss()
                                    is ExternalAgentLoginCancelOutcome.Refused -> refused = outcome
                                }
                            }
                        }
                    },
                    loading = busy,
                    variant = RaftButtonVariant.Danger,
                    size = RaftButtonSize.Lg,
                    modifier = Modifier.testTag("external-agent-cancel-login-confirm"),
                )
            },
        ) {
            refused?.let { refusal ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RaftText(
                        refusal.refusal.text(),
                        modifier = Modifier.testTag("external-agent-cancel-login-error"),
                        style = RaftTheme.typography.callout,
                        color = RaftTheme.colors.dangerStrong,
                    )
                    if (refusal.refusal == ExternalAgentLoginCancelRefusal.Failed) RaftTraceIdNote(refusal.traceId)
                }
            }
        }
    }
}

/** The proposer as the dialogs name it: `@name` when the App knows the agent, else the fallback words. */
@Composable
private fun externalAgentProposerName(card: ThreadActionCard, names: ThreadActionCardNameLookup): String {
    val id = card.requesterAgentId?.trim()?.takeIf { it.isNotEmpty() }
    val name = id?.let { names.name(ThreadActionCardEntityKind.Agent, it) }?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
    return name?.let { "@$it" } ?: stringResource(Res.string.external_agent_from_card_proposer_fallback)
}

/** The card's channels for this viewer: one the App can name is one they can see and so may add it to. */
internal fun externalAgentChannelRows(card: ThreadActionCard, channelName: (String) -> String?): List<ExternalAgentChannelRow> =
    card.externalAgentChannels.map { it.trim() }.filter { it.isNotEmpty() }.distinct().map { id ->
        val name = channelName(id)?.trim()?.takeIf { it.isNotEmpty() }
        ExternalAgentChannelRow(id = id, name = name, addable = name != null)
    }

/** Create agent on an `agent:create_external` card: the dialog, run against the card's own confirm. */
@Composable
internal fun ThreadCreateExternalAgentActionDialogHost(
    dialogState: ThreadCreateExternalAgentDialogState,
    data: SharedThreadRouteContentData,
    names: ThreadActionCardNameLookup,
    serverMembersEntry: SharedServerMembersEntry?,
    stepUp: SecondFactorStepUpCoordinator,
    stepUpWebTarget: SecondFactorStepUpWebTarget?,
    applyCard: (messageId: String, card: ThreadActionCard) -> Unit,
    onNoPermission: (DataResult.NoPermission) -> Boolean,
    onResult: (success: Boolean) -> Unit,
    onDismiss: () -> Unit,
    /** The card changed since drawn (409 `CONFIRMATION_VERSION_MISMATCH`): the dialog's state takes it. */
    onCardChanged: (ThreadActionCard) -> Unit = {},
    rereadCard: suspend (messageId: String) -> ThreadActionCard? = { null },
) {
    val networkClient =
        remember(data.bridge, data.storeScope) {
            RaftSharedStoreRegistry.get(data.bridge).networkClient(data.storeScope)
        }
    val api = remember(networkClient) { NetworkExternalAgentCardApi(networkClient) }
    val card = dialogState.card
    val proposerName = externalAgentProposerName(card, names)
    val proposerId = card.requesterAgentId?.trim()
    val proposerKnownExternal =
        serverMembersEntry?.members.orEmpty().any { it.kind == MemberKind.Agent && it.id.value == proposerId && it.isExternal }
    val channelName: (String) -> String? = { id -> names.name(ThreadActionCardEntityKind.Channel, id) }
    val channels = remember(card, names) { externalAgentChannelRows(card, channelName) }
    val latestApply by rememberUpdatedState(applyCard)
    val latestNoPermission by rememberUpdatedState(onNoPermission)
    val latestOnResult by rememberUpdatedState(onResult)
    val latestOnCardChanged by rememberUpdatedState(onCardChanged)
    val latestReread by rememberUpdatedState(rereadCard)
    ThreadCreateExternalAgentDialogContent(
        card = card,
        proposerName = proposerName,
        proposerKnownExternal = proposerKnownExternal,
        channels = channels,
        channelName = channelName,
        submit = { choice ->
            submitCreateExternalAgent(
                api = api,
                stepUp = stepUp,
                webTarget = stepUpWebTarget,
                messageId = dialogState.messageId,
                card = card,
                choice = choice,
                applyCard = { id, applied -> latestApply(id, applied) },
                onNoPermission = { latestNoPermission(it) },
                rereadCard = { latestReread(dialogState.messageId) },
            ).also { result ->
                when (result) {
                    is ExternalAgentSubmitResult.Created -> latestOnResult(true)
                    is ExternalAgentSubmitResult.Refused, is ExternalAgentSubmitResult.Failed -> latestOnResult(false)
                    is ExternalAgentSubmitResult.CardChanged -> {
                        latestOnResult(false)
                        latestOnCardChanged(result.card)
                    }
                    is ExternalAgentSubmitResult.Closed -> Unit
                }
            }
        },
        onDismiss = onDismiss,
    )
}

/** Cancel login on a done `agent:create_external` card: asks first, then cancels by the card. */
@Composable
internal fun ThreadCancelExternalAgentLoginDialogHost(
    dialogState: ThreadCancelExternalAgentLoginDialogState,
    data: SharedThreadRouteContentData,
    names: ThreadActionCardNameLookup,
    onCancelled: (alreadyCancelled: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val networkClient =
        remember(data.bridge, data.storeScope) {
            RaftSharedStoreRegistry.get(data.bridge).networkClient(data.storeScope)
        }
    val api = remember(networkClient) { NetworkExternalAgentCardApi(networkClient) }
    val card = dialogState.card
    val latestOnCancelled by rememberUpdatedState(onCancelled)
    ThreadCancelExternalAgentLoginDialogContent(
        proposerName = externalAgentProposerName(card, names),
        agentName = card.resultName?.takeIf { it.isNotBlank() } ?: card.name,
        cancel = {
            api.cancelExternalAgentLogin(dialogState.messageId).also { outcome ->
                if (outcome is ExternalAgentLoginCancelOutcome.Cancelled) latestOnCancelled(outcome.alreadyCancelled)
            }
        },
        onDismiss = onDismiss,
    )
}

/**
 * The route's two `agent:create_external` dialogs, kept out of `ThreadRouteDialogs` (JVM
 * method-size ratchet): Create agent's, then Cancel login's, each while its state is set.
 */
@Composable
internal fun ThreadExternalAgentCardDialogs(
    dialogStates: ThreadChannelActionDialogStates,
    data: SharedThreadRouteContentData,
    names: ThreadActionCardNameLookup,
    serverMembersEntry: SharedServerMembersEntry?,
    stepUp: SecondFactorStepUpCoordinator,
    stepUpWebTarget: SecondFactorStepUpWebTarget?,
    applyCard: (messageId: String, card: ThreadActionCard) -> Unit,
    onNoPermission: (DataResult.NoPermission) -> Boolean,
    onResult: (success: Boolean) -> Unit,
    rereadCard: suspend (messageId: String) -> ThreadActionCard? = { null },
) {
    val createState by dialogStates.createExternalAgent.collectAsState()
    createState?.let { state ->
        ThreadCreateExternalAgentActionDialogHost(
            dialogState = state,
            data = data,
            names = names,
            serverMembersEntry = serverMembersEntry,
            stepUp = stepUp,
            stepUpWebTarget = stepUpWebTarget,
            applyCard = applyCard,
            onNoPermission = onNoPermission,
            onResult = onResult,
            onDismiss = { dialogStates.createExternalAgent.value = null },
            onCardChanged = { current ->
                dialogStates.createExternalAgent.value =
                    dialogStates.createExternalAgent.value?.takeIf { it.messageId == state.messageId }?.copy(card = current)
            },
            rereadCard = rereadCard,
        )
    }
    val cancelState by dialogStates.cancelExternalAgentLogin.collectAsState()
    cancelState?.let { state ->
        ThreadCancelExternalAgentLoginDialogHost(
            dialogState = state,
            data = data,
            names = names,
            onCancelled = { onResult(true) },
            onDismiss = { dialogStates.cancelExternalAgentLogin.value = null },
        )
    }
}
