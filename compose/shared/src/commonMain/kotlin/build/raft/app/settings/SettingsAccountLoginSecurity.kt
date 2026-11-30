package build.raft.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.app.RAFT_LINK_SLOT
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.components.RaftSlotIcon
import build.raft.app.currentRaftEffectiveDateTimeContext
import build.raft.app.data.AccountLoginSecurity
import build.raft.app.data.AccountPasskeySummary
import build.raft.app.data.LoginSecurityBanner
import build.raft.app.data.LoginSecurityPasskeyNotice
import build.raft.app.data.NetworkAccountLoginSecurityDataSource
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.SECOND_FACTOR_BACKUP_CODE_SET_SIZE
import build.raft.app.data.SECOND_FACTOR_LOW_BACKUP_CODES
import build.raft.app.data.SecondFactorRecovery
import build.raft.app.data.SecondFactorRecoveryStatus
import build.raft.app.data.SharedAccountLoginSecurityIntent
import build.raft.app.data.SharedAccountLoginSecurityState
import build.raft.app.data.SharedAccountLoginSecurityStore
import build.raft.app.model.RaftTimeContext
import build.raft.app.raftArgbHex
import build.raft.app.raftSentenceWithLink
import build.raft.app.resources.*
import build.raft.app.sharedSettingsWebUrl
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/*
 * Settings › Account › Passkeys and Two-step verification (web `PasskeysSection.tsx` and
 * `TwoStepVerificationSection.tsx`): full native in-app management for passkeys (list, native
 * creation via Android Credential Manager / iOS AuthenticationServices, rename, delete) and
 * two-step verification (turn on with authenticator app or existing passkey, backup codes display
 * & regeneration, authenticator app setup/replace, turn off, and active recovery cancellation).
 *
 * Web URLs (`/settings/account#passkeys`, `#two-step`) remain available as a graceful browser
 * fallback on platforms or environments where native passkeys are unsupported (Desktop, legacy-only
 * iOS passkeys, or pre-allow-list servers).
 */

/** A web Account section anchored by `#id` (also used by `RaftSettingsLink` & Settings search). */
internal enum class SettingsAccountLoginSecuritySection(val webAnchor: String) {
    Passkeys("passkeys"),
    TwoStep("two-step"),
}

internal const val SettingsAccountLoginSecurityGroupTag = "settings-account-login-security"
internal const val SettingsAccountPasskeysSectionTag = "settings-account-passkeys-section"
internal const val SettingsAccountTwoStepSectionTag = "settings-account-two-step-section"
internal const val SettingsAccountPasskeysRowTag = "settings-account-passkeys-row"
internal const val SettingsAccountTwoStepRowTag = "settings-account-two-step-row"
internal const val SettingsAccountPasskeysAddButtonTag = "settings-account-passkeys-add"
internal const val SettingsAccountPasskeysLastFactorTag = "settings-account-passkeys-last-factor"
internal const val SettingsAccountTwoStepToggleButtonTag = "settings-account-two-step-toggle"
internal const val SettingsAccountTwoStepTotpActionTag = "settings-account-two-step-totp-action"
internal const val SettingsAccountTwoStepRegenerateButtonTag = "settings-account-two-step-regenerate"

internal fun settingsAccountPasskeyRowTag(id: String) = "settings-account-passkey-$id"
internal fun settingsAccountPasskeyMenuButtonTag(id: String) = "settings-account-passkey-menu-$id"
internal fun settingsAccountPasskeyRenameItemTag(id: String) = "settings-account-passkey-rename-$id"
internal fun settingsAccountPasskeyDeleteItemTag(id: String) = "settings-account-passkey-delete-$id"

/**
 * The web page of [section] for this account, on the Developer environment's [webBaseUrl]
 * and the current server's `/s/{slug}` when there is one.
 */
internal fun settingsAccountLoginSecurityWebUrl(
    webBaseUrl: String?,
    serverSlug: String?,
    section: SettingsAccountLoginSecuritySection,
): String {
    val path = serverSlug?.takeIf { it.isNotBlank() }?.let { "s/$it/settings/account" } ?: "settings/account"
    return "${sharedSettingsWebUrl(webBaseUrl, path)}#${section.webAnchor}"
}

/** Browser fallback opener for Passkeys / Two-step verification. */
internal fun settingsAccountLoginSecurityOpener(
    webBaseUrl: String?,
    serverSlug: () -> String?,
    log: (String) -> Unit,
    openInBrowser: (String) -> Unit,
): (SettingsAccountLoginSecuritySection) -> Unit = { section ->
    log("settings_account_login_security_open section=${section.webAnchor}")
    openInBrowser(settingsAccountLoginSecurityWebUrl(webBaseUrl, serverSlug(), section))
}

/** State, intents, and host callbacks for Settings › Account › Login & security. */
internal class SettingsAccountLoginSecurityUi(
    val state: SharedAccountLoginSecurityState,
    val dispatch: (SharedAccountLoginSecurityIntent) -> Unit = {},
    val onOpen: (SettingsAccountLoginSecuritySection) -> Unit = {},
    val onOpenOtpAuthUri: (String) -> Unit = {},
    val onRetry: () -> Unit = { dispatch(SharedAccountLoginSecurityIntent.Refresh) },
    val timeContext: RaftTimeContext? = null,
)

/**
 * The page's store: reads status & passkeys when the page shows and again on every return to the
 * foreground (the person may have changed them in the browser or another device).
 */
@Composable
internal fun rememberSettingsAccountLoginSecurityStore(networkClient: RaftNetworkClient): SharedAccountLoginSecurityStore {
    val scope = rememberCoroutineScope()
    val store =
        remember(networkClient, scope) {
            SharedAccountLoginSecurityStore(NetworkAccountLoginSecurityDataSource(networkClient), scope)
        }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, store) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return store
}

@Composable
internal fun SettingsAccountLoginSecurityGroup(ui: SettingsAccountLoginSecurityUi) {
    val state = ui.state
    val security = state.security
    if (security == null) {
        val error = state.error ?: return
        SettingsLoadStateCard(
            iconName = RaftLucideIconName.ShieldCheck,
            title = stringResource(Res.string.settings_account_login_security_title),
            detail = stringResource(Res.string.settings_account_login_security_load_failed),
            retryLabel = stringResource(Res.string.common_retry),
            onRetry = ui.onRetry,
            loading = state.loading,
            traceId = error.traceId,
        )
        return
    }
    // Web order: Passkeys, then Two-step verification, 24dp apart (matching SettingsAccountContent sections).
    Column(
        modifier = Modifier.fillMaxWidth().testTag(SettingsAccountLoginSecurityGroupTag),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        SettingsAccountPasskeysSection(ui, security)
        SettingsAccountTwoStepSection(ui, security)
    }
}

@Composable
private fun SettingsAccountPasskeysSection(
    ui: SettingsAccountLoginSecurityUi,
    security: AccountLoginSecurity,
) {
    val state = ui.state
    val passkeys = state.passkeys
    val creatable = state.nativePasskeyRegistrationAvailable
    val showEmpty = state.passkeysError == null && passkeys.isEmpty() && security.passkeyCount == 0
    SettingsFormSection(
        iconName = RaftLucideIconName.KeyRound,
        title = stringResource(Res.string.settings_account_passkeys_title),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(SettingsAccountPasskeysSectionTag)
                    .settingsSearchAnchor(SettingsAccountLoginSecuritySection.Passkeys.webAnchor),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RaftListRowGroup(Modifier.fillMaxWidth()) {
                RaftListRow(
                    title = stringResource(Res.string.settings_account_passkeys_title),
                    modifier = Modifier.testTag(SettingsAccountPasskeysRowTag),
                    variant = RaftListRowVariant.Plain,
                    description =
                        when {
                            !creatable -> stringResource(Res.string.settings_account_passkeys_unsupported)
                            showEmpty -> stringResource(Res.string.settings_account_passkeys_none)
                            else -> null
                        },
                    wrapDescription = true,
                    trailing = {
                        RaftButton(
                            text = stringResource(Res.string.settings_account_passkeys_add),
                            onClick = { ui.dispatch(SharedAccountLoginSecurityIntent.AddPasskey) },
                            modifier = Modifier.testTag(SettingsAccountPasskeysAddButtonTag),
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            enabled = creatable,
                            loading = state.addingPasskey,
                        )
                    },
                )
                passkeys.forEach { passkey ->
                    SettingsAccountPasskeyRow(
                        passkey = passkey,
                        deleteDisabled = state.lastFactorPasskey,
                        timeContext = ui.timeContext,
                        onRename = { ui.dispatch(SharedAccountLoginSecurityIntent.OpenRenamePasskey(passkey)) },
                        onDelete = { ui.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(passkey)) },
                    )
                }
            }
            val passkeysError = state.passkeysError
            if (passkeysError != null && passkeys.isEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RaftBanner(
                        description = stringResource(Res.string.settings_account_passkeys_load_failed),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        action = {
                            RaftButton(
                                text = stringResource(Res.string.common_retry),
                                onClick = ui.onRetry,
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                                loading = state.loading,
                            )
                        },
                    )
                    RaftTraceIdNote(passkeysError.traceId)
                }
            }
            state.passkeyNotice?.let { notice ->
                SettingsAccountPasskeyNoticeBanner(
                    notice = notice,
                    onOpenInBrowser = { ui.onOpen(SettingsAccountLoginSecuritySection.Passkeys) },
                )
            }
            if (state.lastFactorPasskey) {
                val linkText = stringResource(Res.string.settings_account_passkeys_last_factor_link)
                val sentence = stringResource(Res.string.settings_account_passkeys_last_factor, RAFT_LINK_SLOT)
                RaftText(
                    text = raftSentenceWithLink(sentence, linkText) { ui.dispatch(SharedAccountLoginSecurityIntent.OpenTurnOffTwoStep) },
                    modifier = Modifier.testTag(SettingsAccountPasskeysLastFactorTag),
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                )
            }
        }
    }
}

@Composable
private fun SettingsAccountPasskeyRow(
    passkey: AccountPasskeySummary,
    deleteDisabled: Boolean,
    timeContext: RaftTimeContext?,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuOpen by remember(passkey.id) { mutableStateOf(false) }
    val added = settingsCompactDateLabel(passkey.createdAt, timeContext)
    val subtitle =
        passkey.lastUsedAt?.let { used ->
            stringResource(
                Res.string.settings_account_passkeys_meta,
                added,
                settingsCompactDateLabel(used, timeContext),
            )
        } ?: stringResource(Res.string.settings_account_passkeys_meta_never_used, added)
    val actionsLabel = stringResource(Res.string.settings_account_passkeys_actions, passkey.name)
    RaftListRow(
        title = passkey.name,
        modifier = Modifier.testTag(settingsAccountPasskeyRowTag(passkey.id)),
        variant = RaftListRowVariant.Plain,
        divider = true,
        subtitle = subtitle,
        leading = {
            RaftIconTile(size = RaftIconTileSize.Md) {
                RaftLucideIcon(
                    RaftLucideIconName.KeyRound,
                    modifier = Modifier.size(RaftIconTileSize.Md.icon),
                    color = raftArgbHex(RaftColor.ForegroundMuted),
                )
            }
        },
        titleTrailing =
            if (passkey.synced) {
                {
                    RaftBadge(
                        text = stringResource(Res.string.settings_account_passkeys_synced),
                        appearance = RaftBadgeAppearance.Soft,
                        variant = RaftBadgeVariant.Default,
                    )
                }
            } else {
                null
            },
        trailing = {
            Box {
                RaftIconButton(
                    onClick = { menuOpen = true },
                    tooltip = actionsLabel,
                    modifier = Modifier.testTag(settingsAccountPasskeyMenuButtonTag(passkey.id)),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Md,
                ) {
                    RaftSlotIcon(RaftLucideIconName.EllipsisVertical)
                }
                RaftDropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                    minWidth = 180.dp,
                    alignEnd = true,
                ) {
                    RaftMenuItem(
                        text = stringResource(Res.string.settings_account_passkeys_rename),
                        onClick = {
                            menuOpen = false
                            onRename()
                        },
                        modifier = Modifier.testTag(settingsAccountPasskeyRenameItemTag(passkey.id)),
                        leadingIcon = { RaftSlotIcon(RaftLucideIconName.Pencil) },
                    )
                    RaftMenuItem(
                        text = stringResource(Res.string.settings_account_passkeys_delete),
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                        modifier = Modifier.testTag(settingsAccountPasskeyDeleteItemTag(passkey.id)),
                        enabled = !deleteDisabled,
                        leadingIcon = { RaftSlotIcon(RaftLucideIconName.Trash2) },
                    )
                }
            }
        },
    )
}

@Composable
private fun SettingsAccountPasskeyNoticeBanner(
    notice: LoginSecurityPasskeyNotice,
    onOpenInBrowser: () -> Unit,
) {
    when (notice) {
        LoginSecurityPasskeyNotice.Cancelled ->
            RaftBanner(
                description = stringResource(Res.string.settings_account_passkeys_add_cancelled),
                status = RaftBannerStatus.Info,
                size = RaftBannerSize.Sm,
            )
        LoginSecurityPasskeyNotice.AlreadyExists ->
            RaftBanner(
                description = stringResource(Res.string.settings_account_passkeys_already_exists),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
            )
        LoginSecurityPasskeyNotice.Unsupported ->
            RaftBanner(
                description = stringResource(Res.string.settings_account_passkeys_unsupported),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
                action = {
                    RaftButton(
                        text = stringResource(Res.string.settings_account_passkeys_add_in_browser),
                        onClick = onOpenInBrowser,
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                    )
                },
            )
        is LoginSecurityPasskeyNotice.Unavailable ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RaftBanner(
                    description = stringResource(Res.string.settings_step_up_passkeys_unavailable),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                )
                RaftTraceIdNote(notice.traceId)
            }
        is LoginSecurityPasskeyNotice.SessionFamilyRequired ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RaftBanner(
                    description = stringResource(Res.string.settings_step_up_sign_in_again_message),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                )
                RaftTraceIdNote(notice.traceId)
            }
        is LoginSecurityPasskeyNotice.Failed ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RaftBanner(
                    description = notice.serverMessage ?: stringResource(Res.string.settings_account_passkeys_add_failed),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    action =
                        if (notice.offerBrowserFallback) {
                            {
                                RaftButton(
                                    text = stringResource(Res.string.settings_account_passkeys_add_in_browser),
                                    onClick = onOpenInBrowser,
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Md,
                                )
                            }
                        } else {
                            null
                        },
                )
                RaftTraceIdNote(notice.traceId)
            }
    }
}

@Composable
private fun SettingsAccountTwoStepSection(
    ui: SettingsAccountLoginSecurityUi,
    security: AccountLoginSecurity,
) {
    val state = ui.state
    val on = security.twoStepEnabled
    val remaining = security.backupCodesRemaining
    SettingsFormSection(
        iconName = RaftLucideIconName.ShieldCheck,
        title = stringResource(Res.string.settings_account_two_step_title),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(SettingsAccountTwoStepSectionTag)
                    .settingsSearchAnchor(SettingsAccountLoginSecuritySection.TwoStep.webAnchor),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            security.recovery?.let { recovery ->
                SettingsAccountRecoveryBanner(
                    recovery = recovery,
                    cancelling = state.cancellingRecovery,
                    timeContext = ui.timeContext,
                    onCancel = { ui.dispatch(SharedAccountLoginSecurityIntent.CancelRecovery) },
                )
            }
            RaftListRowGroup(Modifier.fillMaxWidth()) {
                RaftListRow(
                    title = stringResource(Res.string.settings_account_two_step_title),
                    modifier = Modifier.testTag(SettingsAccountTwoStepRowTag),
                    variant = RaftListRowVariant.Plain,
                    description =
                        stringResource(
                            if (on) Res.string.settings_account_two_step_on_description
                            else Res.string.settings_account_two_step_off_description
                        ),
                    wrapDescription = true,
                    titleTrailing = {
                        RaftBadge(
                            text =
                                stringResource(
                                    if (on) Res.string.settings_account_two_step_on
                                    else Res.string.settings_account_two_step_off
                                ),
                            appearance = RaftBadgeAppearance.Soft,
                            variant = if (on) RaftBadgeVariant.Success else RaftBadgeVariant.Default,
                        )
                    },
                    trailing = {
                        if (on) {
                            RaftButton(
                                text = stringResource(Res.string.settings_account_two_step_turn_off),
                                onClick = { ui.dispatch(SharedAccountLoginSecurityIntent.OpenTurnOffTwoStep) },
                                modifier = Modifier.testTag(SettingsAccountTwoStepToggleButtonTag),
                                variant = RaftButtonVariant.Warning,
                                size = RaftButtonSize.Md,
                            )
                        } else {
                            RaftButton(
                                text = stringResource(Res.string.settings_account_two_step_turn_on),
                                onClick = { ui.dispatch(SharedAccountLoginSecurityIntent.StartTurnOnTwoStep) },
                                modifier = Modifier.testTag(SettingsAccountTwoStepToggleButtonTag),
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                                loading = state.startingTwoStep,
                            )
                        }
                    },
                )
                if (on) {
                    // Authenticator app row: Replace when already configured, or Set up to add TOTP alongside passkeys.
                    RaftListRow(
                        title = stringResource(Res.string.settings_account_two_step_authenticator_title),
                        variant = RaftListRowVariant.Plain,
                        divider = true,
                        leading = {
                            RaftIconTile(size = RaftIconTileSize.Md) {
                                RaftLucideIcon(
                                    RaftLucideIconName.Smartphone,
                                    modifier = Modifier.size(RaftIconTileSize.Md.icon),
                                    color = raftArgbHex(RaftColor.ForegroundMuted),
                                )
                            }
                        },
                        trailing = {
                            RaftButton(
                                text =
                                    stringResource(
                                        if (security.totpConfigured) Res.string.settings_account_two_step_authenticator_replace
                                        else Res.string.settings_account_two_step_authenticator_setup
                                    ),
                                onClick = { ui.dispatch(SharedAccountLoginSecurityIntent.StartSetupTotpWhileEnabled) },
                                modifier = Modifier.testTag(SettingsAccountTwoStepTotpActionTag),
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                                loading = state.startingTwoStep,
                            )
                        },
                    )
                    if (security.passkeyCount > 0) {
                        RaftListRow(
                            title = stringResource(Res.string.settings_account_passkeys_title),
                            variant = RaftListRowVariant.Plain,
                            divider = true,
                            description =
                                stringResource(
                                    if (security.passkeyCount == 1) {
                                        Res.string.settings_account_two_step_passkeys_description_one
                                    } else {
                                        Res.string.settings_account_two_step_passkeys_description_other
                                    },
                                    security.passkeyCount,
                                ),
                            wrapDescription = true,
                            leading = {
                                RaftIconTile(size = RaftIconTileSize.Md) {
                                    RaftLucideIcon(
                                        RaftLucideIconName.KeyRound,
                                        modifier = Modifier.size(RaftIconTileSize.Md.icon),
                                        color = raftArgbHex(RaftColor.ForegroundMuted),
                                    )
                                }
                            },
                        )
                    }
                    RaftListRow(
                        title = stringResource(Res.string.settings_account_two_step_backup_codes_title),
                        variant = RaftListRowVariant.Plain,
                        divider = true,
                        description =
                            stringResource(
                                Res.string.settings_account_two_step_backup_codes_remaining,
                                remaining,
                                SECOND_FACTOR_BACKUP_CODE_SET_SIZE,
                            ),
                        leading = {
                            RaftIconTile(size = RaftIconTileSize.Md) {
                                RaftLucideIcon(
                                    RaftLucideIconName.FileKey,
                                    modifier = Modifier.size(RaftIconTileSize.Md.icon),
                                    color = raftArgbHex(RaftColor.ForegroundMuted),
                                )
                            }
                        },
                        trailing = {
                            RaftButton(
                                text = stringResource(Res.string.settings_account_two_step_regenerate),
                                onClick = { ui.dispatch(SharedAccountLoginSecurityIntent.OpenRegenerateBackupCodes) },
                                modifier = Modifier.testTag(SettingsAccountTwoStepRegenerateButtonTag),
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                            )
                        },
                    )
                }
            }
            if (on && remaining <= SECOND_FACTOR_LOW_BACKUP_CODES) {
                RaftBanner(
                    description =
                        stringResource(
                            if (remaining == 1) Res.string.settings_account_two_step_low_codes_one
                            else Res.string.settings_account_two_step_low_codes_other,
                            remaining,
                        ),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                )
            }
            state.twoStepError?.let { error ->
                LoginSecurityBannerView(banner = error, timeContext = ui.timeContext)
            }
        }
    }
}

@Composable
private fun SettingsAccountRecoveryBanner(
    recovery: SecondFactorRecovery,
    cancelling: Boolean,
    timeContext: RaftTimeContext?,
    onCancel: () -> Unit,
) {
    val body =
        if (recovery.status == SecondFactorRecoveryStatus.Waiting) {
            stringResource(
                Res.string.home_second_factor_recovery_waiting_body,
                settingsCompactDateLabel(recovery.eligibleAt, timeContext),
            )
        } else {
            stringResource(
                Res.string.home_second_factor_recovery_ready_body,
                settingsCompactDateLabel(recovery.expiresAt, timeContext),
            )
        }
    RaftBanner(
        title =
            stringResource(
                if (recovery.status == SecondFactorRecoveryStatus.Waiting) {
                    Res.string.home_second_factor_recovery_waiting_title
                } else {
                    Res.string.home_second_factor_recovery_ready_title
                }
            ),
        description = body,
        status = RaftBannerStatus.Warning,
        size = RaftBannerSize.Sm,
        action = {
            RaftButton(
                text = stringResource(Res.string.home_second_factor_recovery_cancel),
                onClick = onCancel,
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                loading = cancelling,
            )
        },
    )
}

@Composable
internal fun LoginSecurityBannerView(
    banner: LoginSecurityBanner,
    timeContext: RaftTimeContext? = null,
    onOpenWeb: (() -> Unit)? = null,
) {
    val dateContext = timeContext ?: currentRaftEffectiveDateTimeContext()
    when (banner) {
        is LoginSecurityBanner.Locked -> {
            val lockedUntil = banner.lockedUntilEpochMillis
            val text =
                when {
                    banner.reauth && lockedUntil != null ->
                        stringResource(Res.string.settings_reauth_locked_until, dateContext.formatClock(lockedUntil))
                    lockedUntil != null ->
                        stringResource(Res.string.settings_step_up_locked_until, dateContext.formatClock(lockedUntil))
                    else -> stringResource(Res.string.settings_step_up_locked)
                }
            LoginSecurityTracedBanner(text, banner.traceId)
        }
        is LoginSecurityBanner.LastFactor ->
            LoginSecurityTracedBanner(
                banner.serverMessage ?: stringResource(Res.string.settings_account_passkeys_last_factor_plain),
                banner.traceId,
            )
        is LoginSecurityBanner.PasskeyInvalid ->
            LoginSecurityTracedBanner(stringResource(Res.string.settings_step_up_passkey_invalid), banner.traceId)
        is LoginSecurityBanner.PasskeysUnavailable ->
            LoginSecurityTracedBanner(stringResource(Res.string.settings_step_up_passkeys_unavailable), banner.traceId)
        is LoginSecurityBanner.TwoStepUnavailable ->
            LoginSecurityTracedBanner(stringResource(Res.string.settings_account_two_step_unavailable), banner.traceId)
        is LoginSecurityBanner.SessionFamilyRequired ->
            LoginSecurityTracedBanner(stringResource(Res.string.settings_step_up_sign_in_again_message), banner.traceId)
        LoginSecurityBanner.PasskeyCancelled ->
            RaftBanner(
                description = stringResource(Res.string.settings_step_up_passkey_cancelled),
                status = RaftBannerStatus.Info,
                size = RaftBannerSize.Sm,
            )
        LoginSecurityBanner.PasskeyNoCredential ->
            RaftBanner(
                description = stringResource(Res.string.settings_step_up_passkey_none_here),
                status = RaftBannerStatus.Info,
                size = RaftBannerSize.Sm,
            )
        LoginSecurityBanner.PasskeyUnsupported ->
            RaftBanner(
                description = stringResource(Res.string.settings_step_up_passkey_unsupported),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
                action = onOpenWeb?.let { open ->
                    {
                        RaftButton(
                            text = stringResource(Res.string.settings_step_up_open_on_web),
                            onClick = open,
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                        )
                    }
                },
            )
        LoginSecurityBanner.PasskeyLegacyOnly ->
            RaftBanner(
                description = stringResource(Res.string.settings_account_two_step_passkey_legacy_only),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
                action = onOpenWeb?.let { open ->
                    {
                        RaftButton(
                            text = stringResource(Res.string.settings_step_up_open_on_web),
                            onClick = open,
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                        )
                    }
                },
            )
        LoginSecurityBanner.PasskeyFailed ->
            RaftBanner(
                description = stringResource(Res.string.settings_step_up_passkey_failed),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
            )
        is LoginSecurityBanner.Failed ->
            LoginSecurityTracedBanner(
                banner.serverMessage ?: stringResource(Res.string.settings_reauth_failed),
                banner.traceId,
            )
    }
}

@Composable
private fun LoginSecurityTracedBanner(description: String, traceId: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RaftBanner(
            description = description,
            status = RaftBannerStatus.Warning,
            size = RaftBannerSize.Sm,
        )
        RaftTraceIdNote(traceId)
    }
}
