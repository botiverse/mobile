package build.raft.app.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.SecondFactorStepUpCantVerifyLink
import build.raft.app.SecondFactorStepUpRecoveryPage
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.LoginSecurityDialog
import build.raft.app.data.LoginSecurityFieldError
import build.raft.app.data.LoginSecurityInlineStepUpTarget
import build.raft.app.data.LoginSecurityMethodConfirmState
import build.raft.app.data.LoginSecurityReauthTarget
import build.raft.app.data.LoginSecurityToast
import build.raft.app.data.LoginSecurityTotpScanMode
import build.raft.app.data.LoginSecurityTurnOnChoice
import build.raft.app.data.RaftNativePasskeyAssertion
import build.raft.app.data.RaftNativePasskeyRegistration
import build.raft.app.data.SecondFactorStepUpDialogState
import build.raft.app.data.SecondFactorStepUpIntent
import build.raft.app.data.SecondFactorStepUpMethod
import build.raft.app.data.SecondFactorStepUpRecovery
import build.raft.app.data.SecondFactorStepUpView
import build.raft.app.data.SharedAccountLoginSecurityIntent
import build.raft.app.data.rememberRaftNativePasskeyAssertion
import build.raft.app.data.rememberRaftNativePasskeyRegistration
import build.raft.app.model.RaftTimeContext
import build.raft.app.raftArgbHex
import build.raft.app.resources.*
import build.raft.app.secondFactorStepUpMethodLinkTag
import build.raft.designsystem.components.LocalRaftToastHostState
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckboxRow
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.RaftToastIntent
import build.raft.designsystem.components.rememberRaftCopyAction
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import io.github.alexzhirkevich.qrose.options.QrBrush
import io.github.alexzhirkevich.qrose.options.solid
import io.github.alexzhirkevich.qrose.rememberQrCodePainter

internal const val SettingsLoginSecurityDialogTag = "settings-login-security-dialog"
internal const val SettingsLoginSecuritySubmitTag = "settings-login-security-submit"
internal const val SettingsLoginSecurityDeleteSignOutAllTag = "settings-login-security-delete-sign-out-all"
internal const val SettingsLoginSecurityTotpSecretTag = "settings-login-security-totp-secret"
internal const val SettingsLoginSecurityBackupCodesTag = "settings-login-security-backup-codes"
internal const val SettingsLoginSecurityCopyCodesTag = "settings-login-security-copy-codes"
internal const val SettingsLoginSecurityChooseAppTag = "settings-login-security-choose-app"
internal const val SettingsLoginSecurityChoosePasskeyTag = "settings-login-security-choose-passkey"
internal const val SettingsLoginSecurityOpenAuthenticatorTag = "settings-login-security-open-authenticator"

private val TotpQrSize = 160.dp
private val TotpQrInset = 4.dp
private const val TotpQrQuietModules = 1
private const val TotpQroseUnitsPerModule = 10f

/**
 * Overlays owned by Settings › Account › Login & security:
 * - platform passkey registration & assertion ceremonies,
 * - one-shot completion toasts,
 * - active management modal dialog (Turn On, TOTP scan, Backup codes, Regenerate, Turn Off,
 *   Password Reauth, Rename Passkey, Delete Passkey, Inline Step-Up).
 */
@Composable
internal fun SettingsAccountLoginSecurityOverlays(
    ui: SettingsAccountLoginSecurityUi,
    passkeyRegistration: RaftNativePasskeyRegistration = rememberRaftNativePasskeyRegistration(),
    passkeyAssertion: RaftNativePasskeyAssertion = rememberRaftNativePasskeyAssertion(),
) {
    val state = ui.state
    val currentDispatch by rememberUpdatedState(ui.dispatch)

    val regCeremony = state.passkeyRegistrationCeremony
    LaunchedEffect(regCeremony?.id) {
        if (regCeremony != null) {
            val result = passkeyRegistration.create(regCeremony.request)
            currentDispatch(SharedAccountLoginSecurityIntent.PasskeyRegistrationFinished(regCeremony.id, result))
        }
    }

    val assertCeremony = state.passkeyAssertionCeremony
    LaunchedEffect(assertCeremony?.id) {
        if (assertCeremony != null) {
            val result = passkeyAssertion.assert(assertCeremony.request)
            currentDispatch(SharedAccountLoginSecurityIntent.PasskeyAssertionFinished(assertCeremony.id, result))
        }
    }

    SettingsAccountLoginSecurityToastEffect(state.toast) {
        currentDispatch(SharedAccountLoginSecurityIntent.ToastShown)
    }

    when (val dialog = state.dialog) {
        null -> Unit
        is LoginSecurityDialog.TurnOnChoose ->
            TurnOnChooseDialog(
                dialog = dialog,
                timeContext = ui.timeContext,
                onChooseApp = { ui.dispatch(SharedAccountLoginSecurityIntent.TurnOnChooseApp) },
                onChoosePasskey = { ui.dispatch(SharedAccountLoginSecurityIntent.TurnOnChoosePasskey) },
                onOpenWeb = {
                    ui.onOpen(SettingsAccountLoginSecuritySection.TwoStep)
                    ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss)
                },
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
            )
        is LoginSecurityDialog.ReauthPassword ->
            ReauthPasswordDialog(
                dialog = dialog,
                timeContext = ui.timeContext,
                onInputChanged = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged(it)) },
                onSubmit = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit) },
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
            )
        is LoginSecurityDialog.NoPasswordReauth ->
            NoPasswordReauthDialog(
                target = dialog.target,
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
            )
        is LoginSecurityDialog.TotpScan ->
            TotpScanDialog(
                dialog = dialog,
                timeContext = ui.timeContext,
                onInputChanged = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged(it)) },
                onOpenOtpAuthUri = ui.onOpenOtpAuthUri,
                onSubmit = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit) },
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
            )
        is LoginSecurityDialog.TurnOnExistingTotp ->
            TurnOnExistingTotpDialog(
                dialog = dialog,
                timeContext = ui.timeContext,
                onInputChanged = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged(it)) },
                onSubmit = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit) },
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
            )
        is LoginSecurityDialog.BackupCodes ->
            BackupCodesDialog(
                dialog = dialog,
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
            )
        is LoginSecurityDialog.RegenerateBackupCodes ->
            MethodConfirmDialog(
                title = stringResource(Res.string.settings_account_two_step_regenerate_title),
                description = stringResource(Res.string.settings_account_two_step_regenerate_description),
                commitLabel = stringResource(Res.string.settings_account_two_step_regenerate),
                commitVariant = RaftButtonVariant.Warning,
                confirm = dialog.confirm,
                timeContext = ui.timeContext,
                onInputChanged = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged(it)) },
                onSwitchMethod = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSwitchMethod(it)) },
                onSubmit = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit) },
                onOpenWeb = {
                    ui.onOpen(SettingsAccountLoginSecuritySection.TwoStep)
                    ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss)
                },
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
                dispatch = ui.dispatch,
            )
        is LoginSecurityDialog.TurnOffTwoStep ->
            MethodConfirmDialog(
                title = stringResource(Res.string.settings_account_two_step_turn_off_title),
                description =
                    stringResource(
                        if (dialog.hasPasskeys) Res.string.settings_account_two_step_turn_off_description_passkeys
                        else Res.string.settings_account_two_step_turn_off_description
                    ),
                commitLabel = stringResource(Res.string.settings_account_two_step_turn_off),
                commitVariant = RaftButtonVariant.Warning,
                confirm = dialog.confirm,
                timeContext = ui.timeContext,
                onInputChanged = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged(it)) },
                onSwitchMethod = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSwitchMethod(it)) },
                onSubmit = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit) },
                onOpenWeb = {
                    ui.onOpen(SettingsAccountLoginSecuritySection.TwoStep)
                    ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss)
                },
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
                dispatch = ui.dispatch,
            )
        is LoginSecurityDialog.RenamePasskey ->
            RenamePasskeyDialog(
                dialog = dialog,
                timeContext = ui.timeContext,
                onInputChanged = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged(it)) },
                onSubmit = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit) },
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
            )
        is LoginSecurityDialog.DeletePasskeyConfirm ->
            DeletePasskeyConfirmDialog(
                dialog = dialog,
                timeContext = ui.timeContext,
                onSignOutAllChanged = { ui.dispatch(SharedAccountLoginSecurityIntent.SetDeletePasskeySignOutAll(it)) },
                onConfirm = { ui.dispatch(SharedAccountLoginSecurityIntent.ConfirmDeletePasskey) },
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
            )
        is LoginSecurityDialog.InlineStepUp -> {
            val section =
                when (dialog.target) {
                    LoginSecurityInlineStepUpTarget.AddPasskey,
                    is LoginSecurityInlineStepUpTarget.DeletePasskey -> SettingsAccountLoginSecuritySection.Passkeys
                    is LoginSecurityInlineStepUpTarget.SetupTotp -> SettingsAccountLoginSecuritySection.TwoStep
                }
            val description =
                when (val target = dialog.target) {
                    LoginSecurityInlineStepUpTarget.AddPasskey -> stringResource(Res.string.settings_account_passkeys_step_up_add)
                    is LoginSecurityInlineStepUpTarget.DeletePasskey -> stringResource(Res.string.settings_account_passkeys_step_up_delete)
                    is LoginSecurityInlineStepUpTarget.SetupTotp ->
                        stringResource(
                            if (target.replacing) Res.string.settings_account_two_step_authenticator_step_up_replace
                            else Res.string.settings_account_two_step_authenticator_step_up_setup
                        )
                }
            val commitLabel =
                if (dialog.confirm.method == SecondFactorStepUpMethod.Passkey) {
                    stringResource(Res.string.settings_step_up_passkey_button)
                } else {
                    stringResource(Res.string.settings_step_up_verify)
                }
            MethodConfirmDialog(
                title = stringResource(Res.string.settings_step_up_title),
                description = description,
                commitLabel = commitLabel,
                commitVariant = RaftButtonVariant.Primary,
                confirm = dialog.confirm,
                timeContext = ui.timeContext,
                onInputChanged = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged(it)) },
                onSwitchMethod = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSwitchMethod(it)) },
                onSubmit = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit) },
                onOpenWeb = {
                    ui.onOpen(section)
                    ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss)
                },
                onDismiss = { ui.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss) },
                dispatch = ui.dispatch,
            )
        }
    }
}

@Composable
private fun SettingsAccountLoginSecurityToastEffect(toast: LoginSecurityToast?, onShown: () -> Unit) {
    val toastHost = LocalRaftToastHostState.current
    val resolved =
        when (toast) {
            null -> null
            is LoginSecurityToast.PasskeyAdded ->
                stringResource(Res.string.settings_account_passkeys_added_toast, toast.name) to RaftToastIntent.Success
            LoginSecurityToast.PasskeyRenamed ->
                stringResource(Res.string.settings_account_passkeys_renamed_toast) to RaftToastIntent.Success
            is LoginSecurityToast.PasskeyDeleted ->
                stringResource(Res.string.settings_account_passkeys_deleted_toast, toast.name) to RaftToastIntent.Success
            LoginSecurityToast.TwoStepDisabled ->
                stringResource(Res.string.settings_account_two_step_disabled_toast) to RaftToastIntent.Success
            LoginSecurityToast.TotpUpdated ->
                stringResource(Res.string.settings_account_two_step_authenticator_updated_toast) to RaftToastIntent.Success
            LoginSecurityToast.RecoveryCancelled ->
                stringResource(Res.string.home_second_factor_recovery_cancelled) to RaftToastIntent.Success
            LoginSecurityToast.RecoveryCancelFailed ->
                stringResource(Res.string.home_second_factor_recovery_cancel_failed) to RaftToastIntent.Error
        }
    LaunchedEffect(toast) {
        val (message, intent) = resolved ?: return@LaunchedEffect
        toastHost?.show(message, intent = intent)
        onShown()
    }
}

@Composable
private fun TurnOnChooseDialog(
    dialog: LoginSecurityDialog.TurnOnChoose,
    timeContext: RaftTimeContext?,
    onChooseApp: () -> Unit,
    onChoosePasskey: () -> Unit,
    onOpenWeb: () -> Unit,
    onDismiss: () -> Unit,
) {
    val chooseLabel = stringResource(Res.string.settings_account_two_step_choose)
    val passkeyMeta =
        stringResource(
            if (dialog.passkeys == 1) Res.string.settings_account_passkeys_count_one
            else Res.string.settings_account_passkeys_count_other,
            dialog.passkeys,
        )
    RaftDialog(
        onDismissRequest = { if (!dialog.busy) onDismiss() },
        title = stringResource(Res.string.settings_account_two_step_setup_title),
        modifier = Modifier.testTag(SettingsLoginSecurityDialogTag),
        size = RaftDialogSize.Md,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !dialog.busy,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftListRowGroup(Modifier.fillMaxWidth()) {
                RaftListRow(
                    title = stringResource(Res.string.settings_account_two_step_authenticator_title),
                    variant = RaftListRowVariant.Plain,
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
                            text = chooseLabel,
                            onClick = onChooseApp,
                            modifier = Modifier.testTag(SettingsLoginSecurityChooseAppTag),
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            enabled = !dialog.busy,
                            loading = dialog.choosing == LoginSecurityTurnOnChoice.App,
                        )
                    },
                )
                RaftListRow(
                    title = stringResource(Res.string.settings_account_two_step_choose_passkey_title),
                    variant = RaftListRowVariant.Plain,
                    divider = true,
                    description = passkeyMeta,
                    leading = {
                        RaftIconTile(size = RaftIconTileSize.Md) {
                            RaftLucideIcon(
                                RaftLucideIconName.KeyRound,
                                modifier = Modifier.size(RaftIconTileSize.Md.icon),
                                color = raftArgbHex(RaftColor.ForegroundMuted),
                            )
                        }
                    },
                    trailing = {
                        RaftButton(
                            text = chooseLabel,
                            onClick = onChoosePasskey,
                            modifier = Modifier.testTag(SettingsLoginSecurityChoosePasskeyTag),
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                            enabled = !dialog.busy,
                            loading = dialog.choosing == LoginSecurityTurnOnChoice.Passkey,
                        )
                    },
                )
            }
            dialog.notice?.let { LoginSecurityBannerView(it, timeContext = timeContext) }
            dialog.banner?.let {
                LoginSecurityBannerView(
                    banner = it,
                    timeContext = timeContext,
                    onOpenWeb = if (dialog.offerWebFallback) onOpenWeb else null,
                )
            }
            RaftBanner(
                description = stringResource(Res.string.settings_account_two_step_signs_out_notice),
                status = RaftBannerStatus.Info,
                size = RaftBannerSize.Sm,
            )
        }
    }
}

@Composable
private fun ReauthPasswordDialog(
    dialog: LoginSecurityDialog.ReauthPassword,
    timeContext: RaftTimeContext?,
    onInputChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val description =
        stringResource(
            when (dialog.target) {
                LoginSecurityReauthTarget.TurnOnTotp -> Res.string.settings_account_two_step_reauth_description
                LoginSecurityReauthTarget.AddPasskey -> Res.string.settings_account_passkeys_reauth_description
            }
        )
    RaftDialog(
        onDismissRequest = { if (!dialog.submitting) onDismiss() },
        title = stringResource(Res.string.settings_step_up_title),
        modifier = Modifier.testTag(SettingsLoginSecurityDialogTag),
        size = RaftDialogSize.Md,
        description = description,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !dialog.submitting,
            )
            RaftButton(
                text = stringResource(Res.string.settings_step_up_verify),
                onClick = onSubmit,
                modifier = Modifier.testTag(SettingsLoginSecuritySubmitTag),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                enabled = dialog.canSubmit || dialog.submitting,
                loading = dialog.submitting,
                loadingLabel = stringResource(Res.string.settings_step_up_verifying),
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftField(
                label = stringResource(Res.string.settings_reauth_password_label),
                modifier = Modifier.fillMaxWidth(),
                error =
                    if (dialog.fieldError == LoginSecurityFieldError.PasswordIncorrect) {
                        stringResource(Res.string.settings_reauth_password_incorrect)
                    } else {
                        null
                    },
                enabled = !dialog.submitting,
            ) {
                RaftTextField(
                    value = dialog.input,
                    onValueChange = onInputChanged,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !dialog.submitting,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
            dialog.banner?.let { LoginSecurityBannerView(it, timeContext = timeContext) }
        }
    }
}

@Composable
private fun NoPasswordReauthDialog(
    target: LoginSecurityReauthTarget,
    onDismiss: () -> Unit,
) {
    val description =
        stringResource(
            when (target) {
                LoginSecurityReauthTarget.TurnOnTotp -> Res.string.settings_account_two_step_reauth_no_password
                LoginSecurityReauthTarget.AddPasskey -> Res.string.settings_account_passkeys_reauth_no_password
            }
        )
    RaftDialog(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_step_up_title),
        modifier = Modifier.testTag(SettingsLoginSecurityDialogTag),
        size = RaftDialogSize.Md,
        description = description,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_done),
                onClick = onDismiss,
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
            )
        },
    )
}

@Composable
private fun TotpScanDialog(
    dialog: LoginSecurityDialog.TotpScan,
    timeContext: RaftTimeContext?,
    onInputChanged: (String) -> Unit,
    onOpenOtpAuthUri: (String) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val copy = rememberRaftCopyAction()
    var keyCopied by remember(dialog.secret) { mutableStateOf(false) }
    val title =
        stringResource(
            if (dialog.mode == LoginSecurityTotpScanMode.ReplaceWhileEnabled) {
                Res.string.settings_account_two_step_authenticator_replace_title
            } else {
                Res.string.settings_account_two_step_scan_title
            }
        )
    val submitLabel =
        stringResource(
            if (dialog.mode == LoginSecurityTotpScanMode.TurnOn) {
                Res.string.settings_account_two_step_turn_on
            } else {
                Res.string.common_save
            }
        )
    RaftDialog(
        onDismissRequest = { if (!dialog.submitting) onDismiss() },
        title = title,
        modifier = Modifier.testTag(SettingsLoginSecurityDialogTag),
        size = RaftDialogSize.Md,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !dialog.submitting,
            )
            RaftButton(
                text = submitLabel,
                onClick = onSubmit,
                modifier = Modifier.testTag(SettingsLoginSecuritySubmitTag),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                enabled = dialog.canSubmit || dialog.submitting,
                loading = dialog.submitting,
                loadingLabel = stringResource(Res.string.settings_step_up_verifying),
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TotpQrCode(
                    uri = dialog.otpauthUri,
                    label = stringResource(Res.string.settings_account_two_step_qr_label),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                RaftText(
                    text = stringResource(Res.string.settings_account_two_step_manual_key),
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundMuted,
                )
                val boxShape = RaftTheme.shapes.chip
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(boxShape)
                            .background(RaftTheme.colors.fillSubtle)
                            .border(RaftStroke.Hairline, RaftTheme.colors.lineHairline, boxShape)
                            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RaftText(
                        text = dialog.secret,
                        modifier = Modifier.weight(1f).testTag(SettingsLoginSecurityTotpSecretTag),
                        style = RaftTheme.typography.monoMeta,
                        color = RaftTheme.colors.foreground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RaftIconButton(
                        onClick = {
                            copy(dialog.secret)
                            keyCopied = true
                        },
                        tooltip = stringResource(Res.string.settings_account_two_step_copy_key),
                        variant = RaftButtonVariant.Ghost,
                        size = RaftIconButtonSize.Md,
                    ) {
                        RaftSlotIcon(if (keyCopied) RaftLucideIconName.Check else RaftLucideIconName.Copy)
                    }
                }
                if (dialog.otpauthUri.startsWith("otpauth://", ignoreCase = true)) {
                    RaftTextLink(
                        text = stringResource(Res.string.settings_account_two_step_open_authenticator),
                        onClick = { onOpenOtpAuthUri(dialog.otpauthUri) },
                        modifier = Modifier.testTag(SettingsLoginSecurityOpenAuthenticatorTag),
                        variant = RaftTextLinkVariant.Strong,
                        style = RaftTheme.typography.callout,
                        enabled = !dialog.submitting,
                    )
                }
            }
            RaftField(
                label = stringResource(Res.string.settings_step_up_code_label),
                modifier = Modifier.fillMaxWidth(),
                error =
                    if (dialog.fieldError == LoginSecurityFieldError.CodeInvalid) {
                        stringResource(Res.string.settings_step_up_code_invalid)
                    } else {
                        null
                    },
                enabled = !dialog.submitting,
            ) {
                RaftTextField(
                    value = dialog.input,
                    onValueChange = onInputChanged,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !dialog.submitting,
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done,
                        ),
                    keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                )
            }
            dialog.banner?.let { LoginSecurityBannerView(it, timeContext = timeContext) }
            if (dialog.mode == LoginSecurityTotpScanMode.TurnOn) {
                RaftBanner(
                    description = stringResource(Res.string.settings_account_two_step_signs_out_notice),
                    status = RaftBannerStatus.Info,
                    size = RaftBannerSize.Sm,
                )
            }
        }
    }
}

@Composable
private fun TotpQrCode(uri: String, label: String, modifier: Modifier = Modifier) {
    val shape = RaftTheme.shapes.sticker
    Box(
        modifier
            .size(TotpQrSize)
            .clip(shape)
            .background(RaftUiPalette.stickerPaper)
            .border(RaftStroke.Hairline, RaftTheme.colors.lineHairline, shape)
            .padding(RaftStroke.Hairline + TotpQrInset)
            .testTag("two-step-totp-qr"),
    ) {
        val painter = rememberQrCodePainter(data = uri, darkBrush = QrBrush.solid(RaftUiPalette.stickerInk))
        val modules = (painter.intrinsicSize.width / TotpQroseUnitsPerModule).coerceAtLeast(1f)
        val inner = TotpQrSize - (RaftStroke.Hairline + TotpQrInset) * 2
        val quiet = inner * (TotpQrQuietModules / (modules + 2 * TotpQrQuietModules))
        Image(
            painter = painter,
            contentDescription = null,
            modifier = Modifier.fillMaxSize().padding(quiet).semantics { contentDescription = label },
        )
    }
}

@Composable
private fun TurnOnExistingTotpDialog(
    dialog: LoginSecurityDialog.TurnOnExistingTotp,
    timeContext: RaftTimeContext?,
    onInputChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    RaftDialog(
        onDismissRequest = { if (!dialog.submitting) onDismiss() },
        title = stringResource(Res.string.settings_account_two_step_setup_title),
        modifier = Modifier.testTag(SettingsLoginSecurityDialogTag),
        size = RaftDialogSize.Md,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !dialog.submitting,
            )
            RaftButton(
                text = stringResource(Res.string.settings_account_two_step_turn_on),
                onClick = onSubmit,
                modifier = Modifier.testTag(SettingsLoginSecuritySubmitTag),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                enabled = dialog.canSubmit || dialog.submitting,
                loading = dialog.submitting,
                loadingLabel = stringResource(Res.string.settings_step_up_verifying),
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftField(
                label = stringResource(Res.string.settings_step_up_code_label),
                modifier = Modifier.fillMaxWidth(),
                error =
                    if (dialog.fieldError == LoginSecurityFieldError.CodeInvalid) {
                        stringResource(Res.string.settings_step_up_code_invalid)
                    } else {
                        null
                    },
                enabled = !dialog.submitting,
            ) {
                RaftTextField(
                    value = dialog.input,
                    onValueChange = onInputChanged,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !dialog.submitting,
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.NumberPassword,
                            imeAction = ImeAction.Done,
                        ),
                    keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                )
            }
            dialog.banner?.let { LoginSecurityBannerView(it, timeContext = timeContext) }
            RaftBanner(
                description = stringResource(Res.string.settings_account_two_step_signs_out_notice),
                status = RaftBannerStatus.Info,
                size = RaftBannerSize.Sm,
            )
        }
    }
}

@Composable
private fun BackupCodesDialog(
    dialog: LoginSecurityDialog.BackupCodes,
    onDismiss: () -> Unit,
) {
    val copy = rememberRaftCopyAction()
    var copied by remember(dialog.codes) { mutableStateOf(false) }
    val title =
        stringResource(
            if (dialog.justEnabled) Res.string.settings_account_two_step_setup_title
            else Res.string.settings_account_two_step_new_codes_title
        )
    RaftDialog(
        onDismissRequest = onDismiss,
        title = title,
        modifier = Modifier.testTag(SettingsLoginSecurityDialogTag),
        size = RaftDialogSize.Md,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_done),
                onClick = onDismiss,
                modifier = Modifier.testTag(SettingsLoginSecuritySubmitTag),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (dialog.justEnabled) {
                RaftBanner(
                    description = stringResource(Res.string.settings_account_two_step_enabled_notice),
                    status = RaftBannerStatus.Success,
                    size = RaftBannerSize.Sm,
                )
            }
            RaftText(
                text = stringResource(Res.string.settings_account_two_step_codes_description),
                style = RaftTheme.typography.subhead,
                color = RaftTheme.colors.foregroundMuted,
            )
            val blockShape = RaftTheme.shapes.chip
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(blockShape)
                        .background(RaftTheme.colors.fillSubtle)
                        .border(RaftStroke.Hairline, RaftTheme.colors.lineHairline, blockShape)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag(SettingsLoginSecurityBackupCodesTag),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                dialog.codes.chunked(2).forEach { pair ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        pair.forEach { code ->
                            RaftText(
                                text = code,
                                modifier = Modifier.weight(1f),
                                style = RaftTheme.typography.monoMeta,
                                color = RaftTheme.colors.foreground,
                            )
                        }
                        if (pair.size == 1) {
                            Box(Modifier.weight(1f))
                        }
                    }
                }
            }
            RaftButton(
                text = stringResource(if (copied) Res.string.common_copied else Res.string.common_copy),
                onClick = {
                    copy(dialog.codes.joinToString("\n"))
                    copied = true
                },
                modifier = Modifier.testTag(SettingsLoginSecurityCopyCodesTag),
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Md,
                leadingIcon = { RaftSlotIcon(if (copied) RaftLucideIconName.Check else RaftLucideIconName.Copy) },
            )
        }
    }
}

@Composable
private fun MethodConfirmDialog(
    title: String,
    description: String,
    commitLabel: String,
    commitVariant: RaftButtonVariant,
    confirm: LoginSecurityMethodConfirmState,
    timeContext: RaftTimeContext?,
    onInputChanged: (String) -> Unit,
    onSwitchMethod: (SecondFactorStepUpMethod) -> Unit,
    onSubmit: () -> Unit,
    onOpenWeb: () -> Unit,
    onDismiss: () -> Unit,
    dispatch: (SharedAccountLoginSecurityIntent) -> Unit,
) {
    if (confirm.view != SecondFactorStepUpView.Answer) {
        MethodConfirmRecoveryPage(confirm, dispatch)
        return
    }
    val method = confirm.method
    RaftDialog(
        onDismissRequest = { if (!confirm.submitting) onDismiss() },
        title = title,
        modifier = Modifier.testTag(SettingsLoginSecurityDialogTag),
        size = RaftDialogSize.Sm,
        description = description,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            if (method == null && confirm.offerWebFallback) {
                RaftButton(
                    text = stringResource(Res.string.common_close),
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                )
                RaftButton(
                    text = stringResource(Res.string.settings_step_up_open_on_web),
                    onClick = onOpenWeb,
                    modifier = Modifier.testTag(SettingsLoginSecuritySubmitTag),
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Lg,
                )
            } else if (method == null) {
                RaftButton(
                    text = stringResource(Res.string.common_close),
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Lg,
                )
            } else {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                    enabled = !confirm.submitting,
                )
                RaftButton(
                    text = commitLabel,
                    onClick = onSubmit,
                    modifier = Modifier.testTag(SettingsLoginSecuritySubmitTag),
                    variant = commitVariant,
                    size = RaftButtonSize.Lg,
                    enabled = confirm.canSubmit || confirm.submitting,
                    loading = confirm.submitting,
                    loadingLabel = stringResource(Res.string.settings_step_up_verifying),
                )
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (method) {
                null -> {
                    if (confirm.banner == null) {
                        RaftBanner(
                            description = stringResource(Res.string.settings_step_up_passkey_only),
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Sm,
                        )
                    }
                }
                SecondFactorStepUpMethod.Passkey -> {
                    RaftText(
                        text = stringResource(Res.string.settings_account_two_step_passkey_hint),
                        style = RaftTheme.typography.footnote,
                        color = RaftTheme.colors.foregroundMuted,
                    )
                }
                SecondFactorStepUpMethod.Totp,
                SecondFactorStepUpMethod.BackupCode -> {
                    val backup = method == SecondFactorStepUpMethod.BackupCode
                    val errorText =
                        when (confirm.fieldError) {
                            LoginSecurityFieldError.CodeInvalid -> stringResource(Res.string.settings_step_up_code_invalid)
                            LoginSecurityFieldError.BackupCodeInvalid -> stringResource(Res.string.settings_step_up_backup_code_invalid)
                            LoginSecurityFieldError.BackupCodeUsed -> stringResource(Res.string.settings_step_up_backup_code_used)
                            else -> null
                        }
                    RaftField(
                        label =
                            stringResource(
                                if (backup) Res.string.settings_step_up_backup_code_label
                                else Res.string.settings_step_up_code_label
                            ),
                        modifier = Modifier.fillMaxWidth(),
                        description = if (backup) stringResource(Res.string.settings_step_up_backup_code_hint) else null,
                        error = errorText,
                        enabled = !confirm.submitting,
                    ) {
                        RaftTextField(
                            value = confirm.input,
                            onValueChange = onInputChanged,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !confirm.submitting,
                            keyboardOptions =
                                KeyboardOptions(
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    keyboardType = if (backup) KeyboardType.Ascii else KeyboardType.NumberPassword,
                                    imeAction = ImeAction.Done,
                                ),
                            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                        )
                    }
                }
            }
            confirm.otherMethods.forEach { other ->
                RaftTextLink(
                    text =
                        stringResource(
                            when (other) {
                                SecondFactorStepUpMethod.Passkey -> Res.string.settings_step_up_use_passkey
                                SecondFactorStepUpMethod.Totp -> Res.string.settings_step_up_use_authenticator
                                SecondFactorStepUpMethod.BackupCode -> Res.string.settings_step_up_use_backup_code
                            }
                        ),
                    onClick = { onSwitchMethod(other) },
                    modifier = Modifier.testTag(secondFactorStepUpMethodLinkTag(other)),
                    variant = RaftTextLinkVariant.Strong,
                    style = RaftTheme.typography.callout,
                    enabled = !confirm.submitting,
                )
            }
            if (confirm.canRecover) {
                SecondFactorStepUpCantVerifyLink(
                    onClick = { dispatch(SharedAccountLoginSecurityIntent.DialogShowRecovery) },
                    enabled = !confirm.submitting,
                )
            }
            confirm.notice?.let { LoginSecurityBannerView(it, timeContext = timeContext) }
            confirm.banner?.let {
                LoginSecurityBannerView(
                    banner = it,
                    timeContext = timeContext,
                    onOpenWeb = if (confirm.offerWebFallback && method != null) onOpenWeb else null,
                )
            }
        }
    }
}

/** "Can't use any of these?" from a Login & security dialog: the step-up's own page. */
@Composable
private fun MethodConfirmRecoveryPage(
    confirm: LoginSecurityMethodConfirmState,
    dispatch: (SharedAccountLoginSecurityIntent) -> Unit,
) {
    SecondFactorStepUpRecoveryPage(
        state =
            SecondFactorStepUpDialogState(
                methods = confirm.methods,
                method = confirm.method,
                submitting = confirm.submitting,
                recovery = confirm.recoveryEmail?.let { SecondFactorStepUpRecovery(it) },
                backupCode = confirm.backupCode,
                view = confirm.view,
                recoveryFailure = confirm.recoveryFailure,
            ),
        onIntent = { intent ->
            when (intent) {
                is SecondFactorStepUpIntent.SwitchMethod -> dispatch(SharedAccountLoginSecurityIntent.DialogSwitchMethod(intent.method))
                SecondFactorStepUpIntent.ShowAnswer -> dispatch(SharedAccountLoginSecurityIntent.DialogShowAnswer)
                SecondFactorStepUpIntent.RequestTwoStepReset -> dispatch(SharedAccountLoginSecurityIntent.DialogRequestTwoStepReset)
                SecondFactorStepUpIntent.Cancel -> dispatch(SharedAccountLoginSecurityIntent.DialogDismiss)
                else -> Unit
            }
        },
    )
}

@Composable
private fun RenamePasskeyDialog(
    dialog: LoginSecurityDialog.RenamePasskey,
    timeContext: RaftTimeContext?,
    onInputChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    RaftDialog(
        onDismissRequest = { if (!dialog.submitting) onDismiss() },
        title = stringResource(Res.string.settings_account_passkeys_rename_title),
        modifier = Modifier.testTag(SettingsLoginSecurityDialogTag),
        size = RaftDialogSize.Sm,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !dialog.submitting,
            )
            RaftButton(
                text = stringResource(Res.string.common_save),
                onClick = onSubmit,
                modifier = Modifier.testTag(SettingsLoginSecuritySubmitTag),
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                enabled = dialog.canSubmit || dialog.submitting,
                loading = dialog.submitting,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftField(
                label = stringResource(Res.string.settings_account_passkeys_name_label),
                modifier = Modifier.fillMaxWidth(),
                description = stringResource(Res.string.settings_account_passkeys_name_hint),
                error =
                    if (dialog.fieldError == LoginSecurityFieldError.PasskeyNameInvalid) {
                        stringResource(Res.string.settings_account_passkeys_name_invalid)
                    } else {
                        null
                    },
                enabled = !dialog.submitting,
            ) {
                RaftTextField(
                    value = dialog.input,
                    onValueChange = onInputChanged,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !dialog.submitting,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                )
            }
            dialog.banner?.let { LoginSecurityBannerView(it, timeContext = timeContext) }
        }
    }
}

@Composable
private fun DeletePasskeyConfirmDialog(
    dialog: LoginSecurityDialog.DeletePasskeyConfirm,
    timeContext: RaftTimeContext?,
    onSignOutAllChanged: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    RaftDialog(
        onDismissRequest = { if (!dialog.submitting) onDismiss() },
        title = stringResource(Res.string.settings_account_passkeys_delete_title, dialog.passkey.name),
        modifier = Modifier.testTag(SettingsLoginSecurityDialogTag),
        size = RaftDialogSize.Sm,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !dialog.submitting,
            )
            RaftButton(
                text = stringResource(Res.string.settings_account_passkeys_delete_confirm),
                onClick = onConfirm,
                modifier = Modifier.testTag(SettingsLoginSecuritySubmitTag),
                variant = RaftButtonVariant.Danger,
                size = RaftButtonSize.Lg,
                enabled = !dialog.submitting,
                loading = dialog.submitting,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftBanner(
                description = stringResource(Res.string.settings_account_passkeys_delete_warning),
                status = RaftBannerStatus.Destructive,
                size = RaftBannerSize.Sm,
            )
            // Unticked: only the other sign-ins that used this passkey are signed out (web PasskeysSection.tsx).
            RaftCheckboxRow(
                label = stringResource(Res.string.settings_account_passkeys_delete_sign_out_all),
                checked = dialog.signOutAll,
                onCheckedChange = onSignOutAllChanged,
                modifier = Modifier.testTag(SettingsLoginSecurityDeleteSignOutAllTag),
                enabled = !dialog.submitting,
            )
            dialog.banner?.let { LoginSecurityBannerView(it, timeContext = timeContext) }
        }
    }
}
