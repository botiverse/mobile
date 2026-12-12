package build.raft.app.thread

import build.raft.app.resources.*
import build.raft.app.settings.matches
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppPrivacyGroupLineKind
import build.raft.app.data.AppPrivacyLine
import build.raft.app.data.AppPrivacyScopeLineKind
import build.raft.app.data.DataResult
import build.raft.app.data.MarketplaceAppAgentAccessMode
import build.raft.app.data.MarketplaceInstallRecord
import build.raft.app.data.SecondFactorStepUpCoordinator
import build.raft.app.data.SecondFactorStepUpOutcome
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardInstallText
import build.raft.app.data.actionCardHttpStatusOrNull
import build.raft.app.data.appPrivacyReadsLines
import build.raft.app.data.appPrivacySeesLines
import build.raft.app.data.installSetBound
import build.raft.app.data.isInstallMarketplaceAppAction
import build.raft.app.fill
import build.raft.app.get
import build.raft.app.matches
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCodeBlock
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.RaftDialogSheetSurface
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Load state for the App's live Marketplace record (`GET integrations/marketplace`). */
internal sealed interface ThreadInstallAppRecordLoad {
    data object Loading : ThreadInstallAppRecordLoad
    data object Failed : ThreadInstallAppRecordLoad

    /** [record] null: this Server's Marketplace no longer lists the App. */
    data class Loaded(val record: MarketplaceInstallRecord?) : ThreadInstallAppRecordLoad
}

/**
 * Why a loaded Marketplace record no longer matches the card's bound fields, checked before
 * executing (web `staleBindingMessageId`, slock #13189 / #13217).
 */
internal enum class ThreadInstallAppBeforeInstallStale {
    AppChanged,
    PermissionsChanged,
    TextChanged,
}

/**
 * Compares the live Marketplace [record] against the card's bound fields (raw name hash, service
 * key, scopes/groups, and prompt-text revision when [promptTextConsent] is on). Null means the
 * record still matches the binding.
 */
internal fun installAppBeforeInstallStale(
    card: ThreadActionCard,
    record: MarketplaceInstallRecord,
    promptTextConsent: Boolean,
): ThreadInstallAppBeforeInstallStale? {
    val sameName =
        if (!card.clientNameSha256.isNullOrBlank()) {
            record.rawNameSha256.equals(card.clientNameSha256, ignoreCase = true)
        } else {
            record.displayName == card.clientName
        }
    if (!record.installable || record.clientKey != card.clientKey || !sameName) {
        return ThreadInstallAppBeforeInstallStale.AppChanged
    }
    if (
        record.scopes.toSet() != card.installScopes.orEmpty().toSet() ||
        record.groups.toSet() != card.installGroups.orEmpty().toSet()
    ) {
        return ThreadInstallAppBeforeInstallStale.PermissionsChanged
    }
    if (promptTextConsent && record.promptTextRevisionId != card.installTextRevisionId) {
        return ThreadInstallAppBeforeInstallStale.TextChanged
    }
    return null
}

/**
 * The confirmation an `integration:install_marketplace_app` card's button opens (web
 * `InstallAppCardDialog`, slock #13189 / #13217, Q1 Tenny 6cad605e). What the admin consents to
 * (App name, permissions, and prompt text when `app_prompt_text_consent` is on) comes ONLY from
 * the App's live Marketplace record (`GET integrations/marketplace`), never from card fields. The
 * card's bound fields are only compared against that record to block stale requests before execute.
 * Only its Add action executes the card; × (Cancel) and Back run nothing.
 */
internal data class ThreadInstallAppActionDialogState(
    val messageId: String,
    /** The live card (follows realtime and the execute answer, not the one the dialog opened with). */
    val card: ThreadActionCard,
    /** Live Marketplace record read; consent data comes exclusively from here. */
    val recordLoad: ThreadInstallAppRecordLoad = ThreadInstallAppRecordLoad.Loading,
    /** Server feature flag `app_prompt_text_consent`: gates prompt-text display and revision check. */
    val promptTextConsent: Boolean = false,
    val submitting: Boolean = false,
    /** A refusal no retry fixes (the card no longer matches the app): Add stays disabled. */
    val blocked: Boolean = false,
    /** The server's 409 for a stale card ([ThreadInstallAppStaleCode]), else null. */
    val staleCode: ThreadInstallAppStaleCode? = null,
    /** Any other failure: the server's text, else the generic "Failed to execute action". */
    val failed: Boolean = false,
    val errorServerMessage: String? = null,
) {
    /** The loaded Marketplace record, or null while loading / failed / unavailable. */
    val loadedRecord: MarketplaceInstallRecord?
        get() = (recordLoad as? ThreadInstallAppRecordLoad.Loaded)?.record

    /** Pre-install mismatch between [loadedRecord] and the card's bound fields, or null when matching. */
    val beforeInstallStale: ThreadInstallAppBeforeInstallStale?
        get() {
            if (!card.installSetBound) return null
            val record = loadedRecord ?: return null
            return installAppBeforeInstallStale(card, record, promptTextConsent)
        }

    /** The card left `prepared` while the dialog was open (done, withdrawn, closed, frozen, or to confirm again). */
    val cardChange: ThreadInstallAppCardChange?
        get() =
            when {
                card.isExecuted -> ThreadInstallAppCardChange.Executed
                card.isWithdrawn -> ThreadInstallAppCardChange.Withdrawn
                card.isClosed -> ThreadInstallAppCardChange.Closed
                card.needsReconfirmation -> ThreadInstallAppCardChange.NeedsReconfirmation
                card.isFrozen -> ThreadInstallAppCardChange.Frozen
                else -> null
            }

    /** Add is enabled: bound, live record loaded and matching the binding, card prepared, not blocked or in flight. */
    val canInstall: Boolean
        get() =
            card.installSetBound &&
                loadedRecord != null &&
                beforeInstallStale == null &&
                cardChange == null &&
                !blocked &&
                !submitting
}

/** Why a card that changed while its confirmation was open can't be installed from it. */
internal enum class ThreadInstallAppCardChange { Executed, Withdrawn, Closed, NeedsReconfirmation, Frozen }

/**
 * 409 `CARD_WITHDRAWN` or `CARD_CLOSED` (web `InstallAppCardDialog` / `readActionCardEndedRefusal`,
 * slock #18521): the agent withdrew the card or a person closed it meanwhile, so nothing is left to
 * install and Add stays disabled while the server's sentence explains why.
 */
private fun ScreenError.isInstallCardEndedRefusal(): Boolean {
    val httpStatus = actionCardHttpStatusOrNull()
    if (httpStatus != null && httpStatus != 409) return false
    val code = serverCode?.trim()?.uppercase()
    return code == "CARD_WITHDRAWN" || code == "CARD_CLOSED"
}

/**
 * 409s from executing an install card that no retry can fix (web `STALE_CARD_MESSAGE_IDS`): the
 * card is bound to an app, an agent and a set of scopes, and one of them no longer matches.
 * [TextChanged]: the app's prompt text moved past the revision the dialog showed (web
 * `appTextChangedCurrent`: a 409 `APP_PERMISSIONS_CHANGED` whose `current_text_revision_id`
 * differs from the shown Marketplace record's `promptTextRevisionId`).
 */
internal enum class ThreadInstallAppStaleCode(val wire: String?) {
    PermissionsChanged("APP_PERMISSIONS_CHANGED"),
    AppChanged("MARKETPLACE_APP_CHANGED"),
    ScopesChanged("SCOPE_BINDING_CHANGED"),
    AgentChanged("AGENT_BINDING_CHANGED"),
    TextChanged(null);

    companion object {
        fun from(error: ScreenError, shownTextRevisionId: String?): ThreadInstallAppStaleCode? {
            val code = error.serverCode ?: return null
            if (shownTextRevisionId != null && code == PermissionsChanged.wire) {
                val current = error.serverFields["current_text_revision_id"]
                if (current != null && current != shownTextRevisionId) return TextChanged
            }
            return entries.firstOrNull { it.wire != null && it.wire == code }
        }
    }
}

internal sealed interface ThreadInstallAppActionIntent {
    /** The card's button: show the confirmation and load the App's live Marketplace record. Executes nothing. */
    data class Open(val messageId: String, val card: ThreadActionCard) : ThreadInstallAppActionIntent

    /** The card as the thread now holds it (realtime, the execute answer). */
    data class CardUpdated(val messageId: String, val card: ThreadActionCard) : ThreadInstallAppActionIntent

    /** Retry button after a failed Marketplace record read: forces a fresh server read. */
    data object RetryRecordLoad : ThreadInstallAppActionIntent

    /** × / Cancel / Back: close without running anything (ignored while installing). */
    data object Dismiss : ThreadInstallAppActionIntent

    /** The dialog's Add button: the one path that executes the card. */
    data object Confirm : ThreadInstallAppActionIntent
}

/**
 * MVI owner of the install confirmation. [loadRecord] reads the App's authoritative live
 * Marketplace record; [install] (`SharedThreadDataSource.confirmInstallMarketplaceAppActionCard`)
 * runs only on [ThreadInstallAppActionIntent.Confirm], at most once at a time, with the live card.
 */
internal class ThreadInstallAppActionDialogStore(
    private val scope: CoroutineScope,
    private val install: suspend (messageId: String, card: ThreadActionCard) -> DataResult<ThreadActionCard>,
    /** Reads the App's live Marketplace record (`GET integrations/marketplace`); null when absent. */
    private val loadRecord: suspend (card: ThreadActionCard, fresh: Boolean) -> DataResult<MarketplaceInstallRecord?>,
    /** Invalidates cached Marketplace reads when the App is unavailable, mismatched, or refused with 409. */
    private val forgetRecords: (card: ThreadActionCard) -> Unit = {},
    /** Whether `app_prompt_text_consent` is enabled for the card's server. */
    private val isPromptTextConsentEnabled: (card: ThreadActionCard) -> Boolean = { false },
    /** The executed card, to apply to the thread; the dialog has closed. */
    private val onInstalled: (messageId: String, card: ThreadActionCard) -> Unit = { _, _ -> },
    /** A NoPermission the route handles (session expired); true closes the dialog. */
    private val onNoPermission: (DataResult.NoPermission) -> Boolean = { false },
    /**
     * "Verify it's you" for an install refused with 403 `second_factor_step_up_required` (the
     * install card is approver-class): verified, the install runs once more; closed, the
     * confirmation stays open with no error.
     */
    private val stepUp: SecondFactorStepUpCoordinator? = null,
    /** A card to draw in the thread: the one a 409 `CONFIRMATION_VERSION_MISMATCH` carried, or the one re-read after it. */
    private val applyCard: (messageId: String, card: ThreadActionCard) -> Unit = { _, _ -> },
    /** Re-reads the card's message (web `rereadActionCard`) after a stale-version refusal without the card. */
    private val rereadCard: suspend (messageId: String) -> ThreadActionCard? = { null },
    /** The card changed since drawn and is drawn as it is now; the dialog closed: ask to check it and press again. */
    private val onCardChanged: () -> Unit = {},
) {
    private val _state = MutableStateFlow<ThreadInstallAppActionDialogState?>(null)
    val state: StateFlow<ThreadInstallAppActionDialogState?> = _state.asStateFlow()
    private var requestToken = 0L
    private var recordLoadToken = 0L

    fun dispatch(intent: ThreadInstallAppActionIntent) {
        when (intent) {
            is ThreadInstallAppActionIntent.Open -> {
                if (!intent.card.isInstallMarketplaceAppAction()) return
                if (_state.value?.submitting == true) return
                val token = ++recordLoadToken
                val promptTextConsent = isPromptTextConsentEnabled(intent.card)
                _state.value =
                    ThreadInstallAppActionDialogState(
                        messageId = intent.messageId,
                        card = intent.card,
                        recordLoad = ThreadInstallAppRecordLoad.Loading,
                        promptTextConsent = promptTextConsent,
                    )
                if (intent.card.installSetBound) {
                    loadMarketplaceRecord(
                        messageId = intent.messageId,
                        card = intent.card,
                        fresh = false,
                        token = token,
                    )
                }
            }
            is ThreadInstallAppActionIntent.CardUpdated -> {
                val current = _state.value ?: return
                if (current.messageId != intent.messageId || current.card == intent.card) return
                if (!intent.card.isInstallMarketplaceAppAction()) return
                val updated = current.copy(card = intent.card)
                _state.value = updated
                if (current.beforeInstallStale == null && updated.beforeInstallStale != null) {
                    forgetRecords(intent.card)
                }
            }
            ThreadInstallAppActionIntent.RetryRecordLoad -> {
                val current = _state.value ?: return
                if (current.submitting || !current.card.installSetBound) return
                val token = ++recordLoadToken
                _state.value = current.copy(recordLoad = ThreadInstallAppRecordLoad.Loading)
                loadMarketplaceRecord(
                    messageId = current.messageId,
                    card = current.card,
                    fresh = true,
                    token = token,
                )
            }
            ThreadInstallAppActionIntent.Dismiss -> {
                if (_state.value?.submitting == true) return
                recordLoadToken++
                _state.value = null
            }
            ThreadInstallAppActionIntent.Confirm -> confirm()
        }
    }

    private fun loadMarketplaceRecord(
        messageId: String,
        card: ThreadActionCard,
        fresh: Boolean,
        token: Long,
    ) {
        scope.launch {
            val result = loadRecord(card, fresh)
            val latest = _state.value
            if (token != recordLoadToken || latest == null || latest.messageId != messageId) return@launch
            when (result) {
                is DataResult.Content -> {
                    val record = result.data
                    if (
                        latest.card.installSetBound &&
                        (record == null || installAppBeforeInstallStale(latest.card, record, latest.promptTextConsent) != null)
                    ) {
                        forgetRecords(latest.card)
                    }
                    _state.value = latest.copy(recordLoad = ThreadInstallAppRecordLoad.Loaded(record))
                }
                is DataResult.NoPermission -> {
                    _state.value =
                        if (onNoPermission(result)) {
                            null
                        } else {
                            latest.copy(recordLoad = ThreadInstallAppRecordLoad.Failed)
                        }
                }
                is DataResult.Empty,
                is DataResult.Error,
                -> _state.value = latest.copy(recordLoad = ThreadInstallAppRecordLoad.Failed)
            }
        }
    }

    private fun confirm() {
        val current = _state.value ?: return
        if (!current.canInstall) return
        val token = ++requestToken
        val shownTextRevisionId = if (current.promptTextConsent) current.loadedRecord?.promptTextRevisionId else null
        _state.value = current.copy(submitting = true, failed = false, staleCode = null, errorServerMessage = null)
        scope.launch {
            val outcome =
                stepUp?.run { install(current.messageId, current.card) }
                    ?: SecondFactorStepUpOutcome.Completed(install(current.messageId, current.card))
            val latest = _state.value
            // Closed, or replaced by another card's dialog: drop the answer.
            if (token != requestToken || latest == null || latest.messageId != current.messageId) return@launch
            val settled = latest.copy(submitting = false)
            val result =
                when (outcome) {
                    is SecondFactorStepUpOutcome.Completed -> outcome.result
                    SecondFactorStepUpOutcome.Cancelled -> {
                        _state.value = settled
                        return@launch
                    }
                }
            when (result) {
                is DataResult.Content -> {
                    _state.value = null
                    onInstalled(current.messageId, result.data)
                }
                is DataResult.Empty -> _state.value = settled.copy(failed = settled.cardChange == null)
                is DataResult.Error -> {
                    // Changed since drawn (409 CONFIRMATION_VERSION_MISMATCH, slock #18929): nothing was installed;
                    // the card is drawn as it is now and this confirmation, drawn from the old one, closes. Without
                    // the card, the refusal shows as any other while the card is re-read. Never installed again here.
                    val redrawn =
                        redrawActionCardOnVersionMismatch(
                            scope = scope,
                            error = result.error,
                            applyCard = { card -> applyCard(current.messageId, card) },
                            rereadCard = { rereadCard(current.messageId) },
                        )
                    if (redrawn) {
                        _state.value = null
                        onCardChanged()
                        return@launch
                    }
                    val stale = ThreadInstallAppStaleCode.from(result.error, shownTextRevisionId)
                    if (stale != null) {
                        forgetRecords(current.card)
                    }
                    _state.value =
                        when {
                            // The card moved on meanwhile (done elsewhere, withdrawn, closed, frozen, to reconfirm): say that.
                            settled.cardChange != null -> settled
                            stale != null -> settled.copy(blocked = true, staleCode = stale)
                            else ->
                                settled.copy(
                                    blocked =
                                        result.error.code == "action_card_install_unbound" ||
                                            result.error.isInstallCardEndedRefusal(),
                                    failed = true,
                                    errorServerMessage = result.error.serverMessage?.takeIf { it.isNotBlank() },
                                )
                        }
                }
                is DataResult.NoPermission -> {
                    _state.value =
                        if (onNoPermission(result)) {
                            null
                        } else {
                            settled.copy(failed = true, errorServerMessage = result.blocker.serverMessage?.takeIf { it.isNotBlank() })
                        }
                }
            }
        }
    }
}

/**
 * The production wiring of [ThreadInstallAppActionDialogStore] (ThreadPage): the live Marketplace
 * record lookup, the data source's confirmation call, the executed card applied to the thread, and
 * an expired session routed through the page's `routeAuthRequired` like every other card path.
 */
internal fun threadInstallAppActionDialogStore(
    scope: CoroutineScope,
    dataSource: SharedThreadDataSource,
    loadRecord: suspend (card: ThreadActionCard, fresh: Boolean) -> DataResult<MarketplaceInstallRecord?>,
    forgetRecords: (card: ThreadActionCard) -> Unit = {},
    isPromptTextConsentEnabled: (card: ThreadActionCard) -> Boolean = { false },
    applyCard: (messageId: String, card: ThreadActionCard) -> Unit,
    toastInstalled: () -> Unit,
    routeAuthRequired: (DataResult.NoPermission) -> Boolean,
    stepUp: SecondFactorStepUpCoordinator? = null,
    rereadCard: suspend (messageId: String) -> ThreadActionCard? = { null },
    toastCardChanged: () -> Unit = {},
): ThreadInstallAppActionDialogStore =
    ThreadInstallAppActionDialogStore(
        scope = scope,
        install = { messageId, card -> dataSource.confirmInstallMarketplaceAppActionCard(messageId, card) },
        loadRecord = loadRecord,
        forgetRecords = forgetRecords,
        isPromptTextConsentEnabled = isPromptTextConsentEnabled,
        onInstalled = { messageId, card ->
            applyCard(messageId, card)
            toastInstalled()
        },
        onNoPermission = routeAuthRequired,
        stepUp = stepUp,
        applyCard = applyCard,
        rereadCard = rereadCard,
        onCardChanged = toastCardChanged,
    )

/** Unified Add-App title and primary CTA copy ("Add Notion", fallback "Add app"; App detail v6). */
@Composable
internal fun localizedAddAppActionLabel(clientName: String?): String {
    val named = clientName?.trim()?.takeIf { it.isNotEmpty() }
    return if (named != null) {
        stringResource(Res.string.thread_action_card_add_app_named, named)
    } else {
        stringResource(Res.string.thread_action_card_add_app)
    }
}

internal const val ThreadInstallAppUnboundTag = "install_app_card_unbound"
internal const val ThreadInstallAppLoadingTag = "install_app_card_loading"
internal const val ThreadInstallAppLoadFailedTag = "install_app_card_load_failed"
internal const val ThreadInstallAppUnavailableTag = "install_app_card_unavailable"
internal const val ThreadInstallAppBeforeStaleTag = "install_app_card_stale"
internal const val ThreadInstallAppAddApprovesTag = "install_app_card_approves"
internal const val ThreadInstallAppAfterAddTag = "install_app_card_after_add"
internal const val ThreadInstallAppUsageTag = "install_app_card_usage"
internal const val ThreadInstallAppBotTag = "install_app_card_bot"

/** The confirmation as a raft-ui phone sheet (web `NarrowDialogContent narrow="sheet"`). */
@Composable
internal fun ThreadInstallAppActionDialog(
    state: ThreadInstallAppActionDialogState,
    onIntent: (ThreadInstallAppActionIntent) -> Unit,
) {
    // The dialog sits outside the page's design-system theme.
    RaftDesignSystemTheme {
        val addLabel = localizedAddAppActionLabel(if (state.card.installSetBound) state.loadedRecord?.displayName else null)
        RaftDialogSheet(
            onDismissRequest = { onIntent(ThreadInstallAppActionIntent.Dismiss) },
            // Unified Add-App wording matching web `apps.addDialog.title` ("Add {App}" / "Add app"),
            // sourced strictly from the App's live Marketplace record (never card fields).
            title = addLabel,
            commitLabel = addLabel,
            commitEnabled = state.canInstall,
            commitLoading = state.submitting,
            onCommit = { onIntent(ThreadInstallAppActionIntent.Confirm) },
            closeLabel = stringResource(Res.string.common_close),
            cancelLabel = stringResource(Res.string.common_cancel),
            // web closeDisabled={installing}
            closeEnabled = !state.submitting,
        ) {
            ThreadInstallAppActionDialogBody(state = state, onIntent = onIntent)
        }
    }
}

/** The sheet's surface without its window, for screenshot fixtures and Compose UI tests. */
@Composable
internal fun ThreadInstallAppActionSheetSurfaceForFixture(
    state: ThreadInstallAppActionDialogState,
    modifier: Modifier = Modifier,
    onIntent: (ThreadInstallAppActionIntent) -> Unit = {},
) {
    val addLabel = localizedAddAppActionLabel(if (state.card.installSetBound) state.loadedRecord?.displayName else null)
    RaftDialogSheetSurface(
        title = addLabel,
        commitLabel = addLabel,
        commitEnabled = state.canInstall,
        commitLoading = state.submitting,
        onCommit = { onIntent(ThreadInstallAppActionIntent.Confirm) },
        onClose = { onIntent(ThreadInstallAppActionIntent.Dismiss) },
        modifier = modifier,
        closeLabel = stringResource(Res.string.common_close),
        closeEnabled = !state.submitting,
    ) {
        ThreadInstallAppActionDialogBody(state = state, onIntent = onIntent)
    }
}

@Composable
private fun ColumnScope.ThreadInstallAppActionDialogBody(
    state: ThreadInstallAppActionDialogState,
    onIntent: (ThreadInstallAppActionIntent) -> Unit,
) {
    val card = state.card
    val names = LocalThreadActionCardNames.current
    val record = state.loadedRecord
    val client = record?.displayName?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.thread_action_card_app)
    val agent =
        (
            card.agentId?.let { names.name(ThreadActionCardEntityKind.Agent, it) }?.takeIf { it.isNotBlank() }
                ?: card.agentName?.takeIf { it.isNotBlank() }
                ?: stringResource(Res.string.thread_action_card_agent)
        ).removePrefix("@")
    Column(
        Modifier
            .fillMaxWidth()
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (card.installSetBound && record != null) {
            RaftText(
                stringResource(Res.string.thread_action_card_install_dialog_description, agent, client),
                style = RaftTheme.typography.callout,
                color = RaftTheme.colors.foregroundMuted,
            )
        }
        when {
            !card.installSetBound -> {
                RaftBanner(
                    description = stringResource(Res.string.thread_action_card_install_dialog_unbound, agent),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(ThreadInstallAppUnboundTag),
                )
            }
            state.recordLoad is ThreadInstallAppRecordLoad.Loading -> {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp)
                        .testTag(ThreadInstallAppLoadingTag),
                    contentAlignment = Alignment.Center,
                ) {
                    RaftSpinner(size = RaftSpinnerSize.Md)
                }
            }
            state.recordLoad is ThreadInstallAppRecordLoad.Failed -> {
                RaftBanner(
                    description = stringResource(Res.string.thread_action_card_install_dialog_load_failed),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(ThreadInstallAppLoadFailedTag),
                    action = {
                        RaftButton(
                            text = stringResource(Res.string.thread_action_card_install_dialog_retry),
                            onClick = { onIntent(ThreadInstallAppActionIntent.RetryRecordLoad) },
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                        )
                    },
                )
            }
            record == null -> {
                RaftBanner(
                    description = stringResource(Res.string.thread_action_card_install_dialog_app_unavailable, agent),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(ThreadInstallAppUnavailableTag),
                )
            }
            else -> {
                // The record's set, matching web `AppAddApproves` (slock #17268): "What it can see in Raft".
                ThreadAppAddApprovesSection(scopes = record.scopes, groups = record.groups)
                // Who can use it once added, and its bot: what executing the card does, read-only (the record's, not the card's).
                Column(
                    modifier = Modifier.fillMaxWidth().testTag(ThreadInstallAppAfterAddTag),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    RaftText(
                        text =
                            if (record.agentAccess == MarketplaceAppAgentAccessMode.Selected) {
                                stringResource(Res.string.apps_add_dialog_card_usage_selected)
                            } else {
                                stringResource(Res.string.apps_add_dialog_card_usage_all, client)
                            },
                        style = RaftTheme.typography.footnote,
                        color = RaftTheme.colors.foregroundMuted,
                        modifier = Modifier.testTag(ThreadInstallAppUsageTag),
                    )
                    val botHandle = record.botHandle?.takeIf { it.isNotBlank() }
                    if (botHandle != null) {
                        RaftText(
                            text = stringResource(Res.string.apps_add_dialog_card_bot_later, botHandle),
                            style = RaftTheme.typography.footnote,
                            color = RaftTheme.colors.foregroundMuted,
                            modifier = Modifier.testTag(ThreadInstallAppBotTag),
                        )
                    }
                }
                if (state.promptTextConsent) {
                    record.promptText?.let { text -> ThreadAppPromptTextSection(text, service = record.clientKey) }
                }
                val beforeStale =
                    when (state.beforeInstallStale) {
                        ThreadInstallAppBeforeInstallStale.AppChanged ->
                            stringResource(Res.string.thread_action_card_install_dialog_before_app_changed, client, agent)
                        ThreadInstallAppBeforeInstallStale.PermissionsChanged ->
                            stringResource(Res.string.thread_action_card_install_dialog_before_permissions_changed, client, agent)
                        ThreadInstallAppBeforeInstallStale.TextChanged ->
                            stringResource(Res.string.thread_action_card_install_dialog_before_text_changed, client, agent)
                        null -> null
                    }
                if (beforeStale != null) {
                    RaftBanner(
                        description = beforeStale,
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        modifier = Modifier.testTag(ThreadInstallAppBeforeStaleTag),
                    )
                }
            }
        }
        val error =
            when (state.cardChange) {
                ThreadInstallAppCardChange.Executed -> stringResource(Res.string.thread_action_card_install_dialog_card_done)
                ThreadInstallAppCardChange.Withdrawn -> stringResource(Res.string.thread_action_card_withdrawn_line)
                ThreadInstallAppCardChange.Closed ->
                    card.actionCardEndedLine() ?: stringResource(Res.string.thread_action_card_status_closed)
                ThreadInstallAppCardChange.NeedsReconfirmation ->
                    stringResource(Res.string.thread_action_card_install_dialog_card_reconfirm)
                ThreadInstallAppCardChange.Frozen -> stringResource(Res.string.thread_action_card_install_dialog_card_frozen)
                null ->
                    when (state.staleCode) {
                        ThreadInstallAppStaleCode.PermissionsChanged ->
                            stringResource(Res.string.thread_action_card_install_dialog_permissions_changed, client, agent)
                        ThreadInstallAppStaleCode.AppChanged ->
                            stringResource(Res.string.thread_action_card_install_dialog_app_changed, client, agent)
                        ThreadInstallAppStaleCode.ScopesChanged ->
                            stringResource(Res.string.thread_action_card_install_dialog_scopes_changed, client, agent)
                        ThreadInstallAppStaleCode.AgentChanged ->
                            stringResource(Res.string.thread_action_card_install_dialog_agent_changed, agent)
                        ThreadInstallAppStaleCode.TextChanged ->
                            stringResource(Res.string.thread_action_card_install_dialog_text_changed, client, agent)
                        null ->
                            if (state.failed) {
                                state.errorServerMessage ?: stringResource(Res.string.thread_action_card_execute_failed)
                            } else {
                                null
                            }
                    }
            }
        if (error != null) {
            RaftBanner(description = error, status = RaftBannerStatus.Warning, size = RaftBannerSize.Sm)
        }
    }
}

/**
 * web `AppPromptTextSection`: the heading, where the text goes, and the text exactly as agents
 * get it ([threadAppPromptTextLines]) in a plain code block that wraps, so the admin reads every
 * word before confirming.
 */
@Composable
internal fun ThreadAppPromptTextSection(text: ThreadActionCardInstallText, service: String?, modifier: Modifier = Modifier) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RaftText(
            stringResource(Res.string.thread_action_card_prompt_text_title),
            style = typography.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = colors.foreground,
        )
        RaftText(stringResource(Res.string.thread_action_card_prompt_text_install_note), style = typography.footnote, color = colors.foregroundMuted)
        val lines = threadAppPromptTextLines(text, service)
        if (lines == null) {
            RaftText(stringResource(Res.string.thread_action_card_prompt_text_empty), style = typography.footnote, color = colors.foregroundMuted)
        } else {
            RaftCodeBlock(text = lines.joinToString("\n"), wrap = true)
        }
    }
}

private val PromptTextServiceId = Regex("^[a-z][a-z0-9-]{2,63}$")
private const val PromptTextLineMax = 160
private const val PromptTextInertMax = 4_000
private val PromptTextAgentMarkup = Regex("</?(?:result|preview|match)\\b[^>]*>|<omit\\s*/>", RegexOption.IGNORE_CASE)

/**
 * The two lines one app adds to every agent's system prompt (slock shared `appPromptTextLines`:
 * the inert rendering, then the directory's one-line clamp and format), or null when it adds
 * nothing (no name or no When to use).
 */
internal fun threadAppPromptTextLines(text: ThreadActionCardInstallText, service: String?): List<String>? {
    fun inert(value: String): String {
        val clamped = if (value.length <= PromptTextInertMax) value else value.take(PromptTextInertMax) + "\n[truncated]"
        return PromptTextAgentMarkup.replace(clamped) { tag ->
            tag.value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        }
    }
    fun oneLine(value: String): String {
        val collapsed =
            buildString {
                value.forEach { char ->
                    when (char.category) {
                        CharCategory.FORMAT -> Unit
                        CharCategory.CONTROL -> append(' ')
                        else -> append(char)
                    }
                }
            }.replace(Regex("\\s+"), " ").trim()
        val points = collapsed.codePointList()
        return if (points.size <= PromptTextLineMax) collapsed else points.take(PromptTextLineMax).joinToString("") + "[truncated]"
    }
    val name = oneLine(inert(text.name))
    val whenToUse = oneLine(text.whenToUse?.let(::inert).orEmpty())
    if (name.isEmpty() || whenToUse.isEmpty()) return null
    val description = text.description?.takeIf { it.isNotEmpty() }?.let { oneLine(inert(it)) }.orEmpty()
    val serviceId = service?.takeIf { PromptTextServiceId.matches(it) }
    return listOf(
        "- $name" + (serviceId?.let { " (service `$it`)" } ?: "") + (if (description.isNotEmpty()) " — $description" else ""),
        "  Use it when: $whenToUse",
    )
}

/** Splits into Unicode code points (a surrogate pair stays one), as JS `[...string]` does. */
private fun String.codePointList(): List<String> {
    val out = ArrayList<String>(length)
    var i = 0
    while (i < length) {
        val c = this[i]
        if (c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) {
            out += substring(i, i + 2)
            i += 2
        } else {
            out += c.toString()
            i += 1
        }
    }
    return out
}

/**
 * What adding a Raft App approves (web `AppAddApproves` + `AppAccessLines`, slock #17268): under
 * "What it can see in Raft", one ✓ line per known login scope (and raw name for unknown ones),
 * Messages and Files marked – "Can't see" (executing an install card never enables a bot), and
 * when data groups are non-empty, "Without anyone signing in, it can also read:" with one ✓ line
 * per group.
 */
@Composable
internal fun ThreadAppAddApprovesSection(
    scopes: List<String>,
    groups: List<String>,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val sees = appPrivacySeesLines(scopes)
    val reads = appPrivacyReadsLines(groups)
    val cannotSee = stringResource(Res.string.apps_detail_privacy_cannot_see)
    Column(
        modifier = modifier.fillMaxWidth().testTag(ThreadInstallAppAddApprovesTag),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftText(
            text = stringResource(Res.string.apps_detail_privacy_sees_title),
            style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
            color = colors.foreground,
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            sees.forEach { line ->
                ThreadAppPrivacyLineRow(yes = true, label = localizedAppPrivacyLine(line))
            }
            ThreadAppPrivacyLineRow(
                yes = false,
                label = stringResource(Res.string.apps_detail_privacy_messages),
                note = cannotSee,
            )
            ThreadAppPrivacyLineRow(
                yes = false,
                label = stringResource(Res.string.apps_detail_privacy_files),
                note = cannotSee,
            )
        }
        if (reads.isNotEmpty()) {
            RaftText(
                text = stringResource(Res.string.apps_detail_privacy_reads_title),
                style = typography.footnote,
                color = colors.foregroundMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                reads.forEach { line ->
                    ThreadAppPrivacyLineRow(yes = true, label = localizedAppPrivacyLine(line))
                }
            }
        }
    }
}

@Composable
private fun ThreadAppPrivacyLineRow(
    yes: Boolean,
    label: String,
    note: String? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val firstLineHeight = with(LocalDensity.current) { typography.callout.lineHeight.toDp() }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier.height(firstLineHeight),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(18.dp)
                        .background(if (yes) colors.successSoft else colors.fillMuted, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                RaftGlyphIcon(
                    glyph = if (yes) RaftGlyph.Check else RaftGlyph.Minus,
                    size = 11.dp,
                    color = if (yes) colors.successStrong else colors.foreground,
                    strokeWidth = 3f,
                )
            }
        }
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            RaftText(text = label, style = typography.callout, color = colors.foreground)
            if (note != null) {
                RaftText(text = note, style = typography.footnote, color = colors.foregroundMuted)
            }
        }
    }
}

@Composable
private fun localizedAppPrivacyLine(line: AppPrivacyLine): String =
    when (line) {
        is AppPrivacyLine.KnownScope ->
            when (line.kind) {
                AppPrivacyScopeLineKind.Profile -> stringResource(Res.string.apps_detail_privacy_scope_profile)
                AppPrivacyScopeLineKind.Identity -> stringResource(Res.string.apps_detail_privacy_scope_identity)
                AppPrivacyScopeLineKind.Email -> stringResource(Res.string.apps_detail_privacy_scope_email)
                AppPrivacyScopeLineKind.AgentRead -> stringResource(Res.string.apps_detail_privacy_scope_agent_read)
                AppPrivacyScopeLineKind.AgentComputerRead -> stringResource(Res.string.apps_detail_privacy_scope_agent_computer_read)
                AppPrivacyScopeLineKind.AppRead -> stringResource(Res.string.apps_detail_privacy_scope_app_read)
                AppPrivacyScopeLineKind.AgentMessaging -> stringResource(Res.string.apps_detail_privacy_scope_agent_messaging)
                AppPrivacyScopeLineKind.AgentActionRequest -> stringResource(Res.string.apps_detail_privacy_scope_agent_action_request)
                AppPrivacyScopeLineKind.AgentVoice -> stringResource(Res.string.apps_detail_privacy_scope_agent_voice)
            }
        is AppPrivacyLine.KnownGroup ->
            when (line.kind) {
                AppPrivacyGroupLineKind.Server -> stringResource(Res.string.apps_detail_privacy_group_server)
                AppPrivacyGroupLineKind.Agent -> stringResource(Res.string.apps_detail_privacy_group_agent)
                AppPrivacyGroupLineKind.Channel -> stringResource(Res.string.apps_detail_privacy_group_channel)
                AppPrivacyGroupLineKind.Computer -> stringResource(Res.string.apps_detail_privacy_group_computer)
                AppPrivacyGroupLineKind.AgentReminderWrite -> stringResource(Res.string.apps_detail_privacy_group_agent_reminder_write)
                AppPrivacyGroupLineKind.ServerAdmins -> stringResource(Res.string.apps_detail_privacy_group_server_admins)
            }
        is AppPrivacyLine.Unknown -> stringResource(Res.string.apps_detail_privacy_other, line.rawName)
    }

private val AgentInboundOAuthScopes: Set<String> = setOf("agent:event:write", "agent:notification:write")

/** True when [scopes] includes any agent-inbound scope (web `hasAgentInboundOAuthScope`). */
internal fun hasAgentInboundOAuthScope(scopes: List<String>): Boolean =
    scopes.any { it.trim().lowercase() in AgentInboundOAuthScopes }

/**
 * Plain-language description for every known Raft OAuth scope (web `OAUTH_SCOPE_PRESENTATION` +
 * `RESERVED_SCOPE_COPY_IDS`), or null for a scope this build does not know.
 */
@Composable
internal fun knownAppPermissionScopeDescriptionOrNull(scope: String): String? =
    when (scope.trim().lowercase()) {
        "openid" -> stringResource(Res.string.thread_action_card_scope_openid)
        "profile" -> stringResource(Res.string.thread_action_card_scope_profile)
        "email" -> stringResource(Res.string.thread_action_card_scope_email)
        "identity" -> stringResource(Res.string.thread_action_card_scope_identity)
        "agent:read" -> stringResource(Res.string.thread_action_card_scope_agent_read)
        "agent_computer:read" -> stringResource(Res.string.thread_action_card_scope_agent_computer_read)
        "app:read" -> stringResource(Res.string.in_app_browser_scope_app_read)
        "agent:event:write" -> stringResource(Res.string.thread_action_card_scope_agent_event_write)
        "agent:notification:write" -> stringResource(Res.string.thread_action_card_scope_agent_notification_write)
        "agent:action_request:write" -> stringResource(Res.string.thread_action_card_scope_agent_action_request_write)
        "agent:voice" -> stringResource(Res.string.in_app_browser_scope_agent_voice)
        else -> null
    }
