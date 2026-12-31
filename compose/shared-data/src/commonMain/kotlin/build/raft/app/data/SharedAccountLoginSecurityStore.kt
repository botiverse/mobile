package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What a dialog's text input error highlights. */
@RaftCoreInternalApi enum class LoginSecurityFieldError {
    CodeInvalid,
    BackupCodeInvalid,
    BackupCodeUsed,
    PasswordIncorrect,
    PasskeyNameInvalid,
}

/** Warning or info banner inside a login-security dialog or card. */
@RaftCoreInternalApi sealed interface LoginSecurityBanner {
    data class Locked(val lockedUntilEpochMillis: Long?, val reauth: Boolean = false, val traceId: String? = null) : LoginSecurityBanner
    data class LastFactor(val serverMessage: String? = null, val traceId: String? = null) : LoginSecurityBanner
    data class PasskeyInvalid(val traceId: String? = null) : LoginSecurityBanner
    data class PasskeysUnavailable(val traceId: String? = null) : LoginSecurityBanner
    data class TwoStepUnavailable(val traceId: String? = null) : LoginSecurityBanner
    data class SessionFamilyRequired(val traceId: String? = null) : LoginSecurityBanner
    data object PasskeyCancelled : LoginSecurityBanner
    data object PasskeyNoCredential : LoginSecurityBanner
    data object PasskeyUnsupported : LoginSecurityBanner
    data object PasskeyLegacyOnly : LoginSecurityBanner
    data object PasskeyFailed : LoginSecurityBanner
    data class Failed(val serverMessage: String? = null, val traceId: String? = null) : LoginSecurityBanner
}

/** Inline notice banner inside the Passkeys card (after Add passkey attempts). */
@RaftCoreInternalApi sealed interface LoginSecurityPasskeyNotice {
    data object Cancelled : LoginSecurityPasskeyNotice
    data object AlreadyExists : LoginSecurityPasskeyNotice
    data object Unsupported : LoginSecurityPasskeyNotice
    data class Unavailable(val traceId: String? = null) : LoginSecurityPasskeyNotice
    data class SessionFamilyRequired(val traceId: String? = null) : LoginSecurityPasskeyNotice
    data class Failed(
        val serverMessage: String? = null,
        val traceId: String? = null,
        /** True when offering "Add in browser" helps (unsupported device or origin rejected). */
        val offerBrowserFallback: Boolean = false,
    ) : LoginSecurityPasskeyNotice
}

/** One-shot toast announced after a completed management mutation. */
@RaftCoreInternalApi sealed interface LoginSecurityToast {
    data class PasskeyAdded(val name: String) : LoginSecurityToast
    data object PasskeyRenamed : LoginSecurityToast
    data class PasskeyDeleted(val name: String) : LoginSecurityToast
    data object TwoStepDisabled : LoginSecurityToast
    data object TotpUpdated : LoginSecurityToast
    data object RecoveryCancelled : LoginSecurityToast
    data object RecoveryCancelFailed : LoginSecurityToast
}

/** Why the password re-authentication dialog was opened (when 2FA is off). */
@RaftCoreInternalApi enum class LoginSecurityReauthTarget {
    TurnOnTotp,
    AddPasskey,
}

/** Whether TOTP scan is turning on 2FA (`POST /enable`) or adding/replacing TOTP while 2FA is ON (`POST /totp/confirm`). */
@RaftCoreInternalApi enum class LoginSecurityTotpScanMode {
    TurnOn,
    AddWhileEnabled,
    ReplaceWhileEnabled,
}

/** Which button in TurnOnChoose is currently running. */
@RaftCoreInternalApi enum class LoginSecurityTurnOnChoice {
    App,
    Passkey,
}

/** What an inline step-up dialog is verifying. */
@RaftCoreInternalApi sealed interface LoginSecurityInlineStepUpTarget {
    data object AddPasskey : LoginSecurityInlineStepUpTarget
    data class DeletePasskey(val passkey: AccountPasskeySummary, val signOutAll: Boolean = false) : LoginSecurityInlineStepUpTarget
    data class SetupTotp(val replacing: Boolean) : LoginSecurityInlineStepUpTarget
}

/** Active native passkey registration ceremony to execute on the platform port. */
@RaftCoreInternalApi data class LoginSecurityPasskeyRegistrationCeremony(
    val id: Long,
    val request: RaftNativePasskeyCreationRequest,
    val challenge: String,
)

/** Which management action requested a native passkey assertion. */
@RaftCoreInternalApi enum class LoginSecurityAssertionPurpose {
    TurnOnWithPasskey,
    RegenerateBackupCodes,
    TurnOffTwoStep,
    InlineStepUp,
}

/** Active native passkey assertion ceremony to execute on the platform port. */
@RaftCoreInternalApi data class LoginSecurityPasskeyAssertionCeremony(
    val id: Long,
    val request: RaftNativePasskeyRequest,
    val purpose: LoginSecurityAssertionPurpose,
)

/** Shared fields for any dialog that verifies an answer via TOTP, passkey, or backup code. */
@RaftCoreInternalApi data class LoginSecurityMethodConfirmState(
    val methods: List<SecondFactorStepUpMethod>,
    val method: SecondFactorStepUpMethod?,
    val input: String = "",
    val submitting: Boolean = false,
    val fieldError: LoginSecurityFieldError? = null,
    val notice: LoginSecurityBanner? = null,
    val banner: LoginSecurityBanner? = null,
    val offerWebFallback: Boolean = false,
    /** Can't verify? offers a backup code: the change takes one and the person has some. Never in [methods]. */
    val backupCode: Boolean = false,
    /** Can't verify? › Reset by email goes to this address (the person's own); null: not offered. */
    val recoveryEmail: String? = null,
    /** The answer, "Can't use any of these?"'s page, or its email sent. */
    val view: SecondFactorStepUpView = SecondFactorStepUpView.Answer,
    val recoveryFailure: SecondFactorRecoveryEmailResult? = null,
) {
    val otherMethods: List<SecondFactorStepUpMethod>
        get() = methods.filter { it != method }

    /** "Can't use any of these?" has something to offer. */
    val canRecover: Boolean
        get() = backupCode || recoveryEmail != null

    val canSubmit: Boolean
        get() =
            when (method) {
                null -> false
                SecondFactorStepUpMethod.Passkey -> !submitting
                else -> !submitting && normalizedSecondFactorAnswer(input).isNotEmpty()
            }
}

/** Active modal dialog owned by Settings › Account › Login & security. */
@RaftCoreInternalApi sealed interface LoginSecurityDialog {
    /** Turn on 2FA choice (Authenticator app vs existing Passkey). */
    data class TurnOnChoose(
        val passkeys: Int,
        val appConfirmed: Boolean,
        val choosing: LoginSecurityTurnOnChoice? = null,
        val notice: LoginSecurityBanner? = null,
        val banner: LoginSecurityBanner? = null,
        val offerWebFallback: Boolean = false,
    ) : LoginSecurityDialog {
        val busy: Boolean get() = choosing != null
    }

    /** Password re-authentication before TOTP setup or adding a passkey (when 2FA is off). */
    data class ReauthPassword(
        val target: LoginSecurityReauthTarget,
        val input: String = "",
        val submitting: Boolean = false,
        val fieldError: LoginSecurityFieldError? = null,
        val banner: LoginSecurityBanner? = null,
    ) : LoginSecurityDialog {
        val canSubmit: Boolean get() = !submitting && input.isNotEmpty()
    }

    /** Account without a password hit `reauth_required`: sign out & sign in again within 10 minutes. */
    data class NoPasswordReauth(val target: LoginSecurityReauthTarget) : LoginSecurityDialog

    /** TOTP QR code + manual Base32 secret + 6-digit verification input. */
    data class TotpScan(
        val mode: LoginSecurityTotpScanMode,
        val secret: String,
        val otpauthUri: String,
        val input: String = "",
        val submitting: Boolean = false,
        val fieldError: LoginSecurityFieldError? = null,
        val banner: LoginSecurityBanner? = null,
    ) : LoginSecurityDialog {
        val canSubmit: Boolean get() = !submitting && normalizedSecondFactorAnswer(input).isNotEmpty()
    }

    /** Turn on 2FA when an authenticator app was already confirmed earlier. */
    data class TurnOnExistingTotp(
        val input: String = "",
        val submitting: Boolean = false,
        val fieldError: LoginSecurityFieldError? = null,
        val banner: LoginSecurityBanner? = null,
    ) : LoginSecurityDialog {
        val canSubmit: Boolean get() = !submitting && normalizedSecondFactorAnswer(input).isNotEmpty()
    }

    /** One-time display of 10 backup codes after Turn On or Regenerate. */
    data class BackupCodes(
        val codes: List<String>,
        val justEnabled: Boolean,
    ) : LoginSecurityDialog

    /** Confirm regenerating backup codes (TOTP or passkey only; server rejects backup codes). */
    data class RegenerateBackupCodes(
        val confirm: LoginSecurityMethodConfirmState,
    ) : LoginSecurityDialog

    /** Confirm turning off two-step verification (TOTP or passkey; a backup code behind "Can't use any of these?"). */
    data class TurnOffTwoStep(
        val hasPasskeys: Boolean,
        val confirm: LoginSecurityMethodConfirmState,
    ) : LoginSecurityDialog

    /** Rename a passkey (`PATCH /passkeys/:id`). */
    data class RenamePasskey(
        val passkey: AccountPasskeySummary,
        val input: String = passkey.name,
        val submitting: Boolean = false,
        val fieldError: LoginSecurityFieldError? = null,
        val banner: LoginSecurityBanner? = null,
    ) : LoginSecurityDialog {
        val trimmed: String get() = input.trim()
        val canSubmit: Boolean get() = !submitting && trimmed.isNotEmpty() && trimmed.length <= SECOND_FACTOR_PASSKEY_NAME_MAX_LENGTH
    }

    /**
     * Destructive delete confirmation before `DELETE /passkeys/:id`. [signOutAll] is the dialog's
     * "Also sign out all other devices" box (unticked by default, like web PasskeysSection.tsx):
     * unticked, only the other sign-ins that used this passkey are signed out.
     */
    data class DeletePasskeyConfirm(
        val passkey: AccountPasskeySummary,
        val signOutAll: Boolean = false,
        val submitting: Boolean = false,
        val banner: LoginSecurityBanner? = null,
    ) : LoginSecurityDialog

    /** Inline step-up dialog for Add Passkey, Delete Passkey, or Add/Replace Authenticator App when 2FA is on. */
    data class InlineStepUp(
        val target: LoginSecurityInlineStepUpTarget,
        val confirm: LoginSecurityMethodConfirmState,
    ) : LoginSecurityDialog
}

@RaftCoreInternalApi data class SharedAccountLoginSecurityState(
    /** The last status read; kept when a later read fails. */
    val security: AccountLoginSecurity? = null,
    /** The person's registered passkeys (`GET /passkeys`), oldest first. */
    val passkeys: List<AccountPasskeySummary> = emptyList(),
    /** Whether `GET /passkeys` has completed successfully at least once (or was hydrated). */
    val passkeysLoaded: Boolean = false,
    /** Set when status loaded but `GET /passkeys` failed on first load. */
    val passkeysError: ScreenError? = null,
    /** The server said the feature is off for this person (404): no sections. */
    val unavailable: Boolean = false,
    val loading: Boolean = false,
    /** The last read failed; shown only while there is nothing to show (web: a failed reload keeps the rows). */
    val error: ScreenError? = null,
    /** Whether this platform supports native passkey creation. */
    val nativePasskeyRegistrationAvailable: Boolean = true,
    /** In-flight Add Passkey progress (options fetch, platform ceremony, or verify). */
    val addingPasskey: Boolean = false,
    /** Notice shown inside the Passkeys card after an Add attempt. */
    val passkeyNotice: LoginSecurityPasskeyNotice? = null,
    /** In-flight Turn On setup progress (calling `/totp/setup` before opening scan dialog). */
    val startingTwoStep: Boolean = false,
    /** Error shown inside the Two-step verification card if Turn On failed to start. */
    val twoStepError: LoginSecurityBanner? = null,
    /** Cancelling a pending email recovery reset from the Two-step section. */
    val cancellingRecovery: Boolean = false,
    /** Currently open management dialog, or null. */
    val dialog: LoginSecurityDialog? = null,
    /** Pending platform passkey creation ceremony (UI launches it once per `id`). */
    val passkeyRegistrationCeremony: LoginSecurityPasskeyRegistrationCeremony? = null,
    /** Pending platform passkey assertion ceremony (UI launches it once per `id`). */
    val passkeyAssertionCeremony: LoginSecurityPasskeyAssertionCeremony? = null,
    /** One-shot toast to display. */
    val toast: LoginSecurityToast? = null,
    /**
     * Incremented whenever two-step verification or passkeys change (matching web
     * `useSecondFactorSettings.revision`, slock#20388) so Signed-in devices reloads immediately.
     */
    val changeRevision: Long = 0L,
) {
    /** The sections, the failure card, or nothing (still loading the first time, or off for this person). */
    val visible: Boolean
        get() = !unavailable && (security != null || error != null)

    /** Web design A7: cannot delete the sole passkey while 2FA is on with no authenticator app. */
    val lastFactorPasskey: Boolean
        get() {
            val s = security ?: return false
            val count = if (passkeysLoaded) passkeys.size else s.passkeyCount
            return s.twoStepEnabled && !s.totpConfigured && count == 1
        }
}

@RaftCoreInternalApi sealed interface SharedAccountLoginSecurityIntent {
    /** The page shown, the app back in the foreground, Retry. */
    data object Refresh : SharedAccountLoginSecurityIntent
    /** Password state (for `reauth_required`) and address (for Reset by email) from `AccountSettingsSnapshot`. */
    data class AccountKnown(val passwordConfigured: Boolean?, val email: String? = null) : SharedAccountLoginSecurityIntent

    // Passkeys actions
    data object AddPasskey : SharedAccountLoginSecurityIntent
    data class OpenRenamePasskey(val passkey: AccountPasskeySummary) : SharedAccountLoginSecurityIntent
    data class OpenDeletePasskey(val passkey: AccountPasskeySummary) : SharedAccountLoginSecurityIntent
    data object ConfirmDeletePasskey : SharedAccountLoginSecurityIntent
    /** The Delete Passkey dialog's "Also sign out all other devices" box. */
    data class SetDeletePasskeySignOutAll(val signOutAll: Boolean) : SharedAccountLoginSecurityIntent

    // Two-step verification actions
    data object StartTurnOnTwoStep : SharedAccountLoginSecurityIntent
    data object TurnOnChooseApp : SharedAccountLoginSecurityIntent
    data object TurnOnChoosePasskey : SharedAccountLoginSecurityIntent
    data object StartSetupTotpWhileEnabled : SharedAccountLoginSecurityIntent
    data object OpenRegenerateBackupCodes : SharedAccountLoginSecurityIntent
    data object OpenTurnOffTwoStep : SharedAccountLoginSecurityIntent
    data object CancelRecovery : SharedAccountLoginSecurityIntent

    // Dialog input & controls
    data class DialogInputChanged(val text: String) : SharedAccountLoginSecurityIntent
    data class DialogSwitchMethod(val method: SecondFactorStepUpMethod) : SharedAccountLoginSecurityIntent
    data object DialogSubmit : SharedAccountLoginSecurityIntent
    /** "Can't use any of these?" */
    data object DialogShowRecovery : SharedAccountLoginSecurityIntent
    /** Back, from Can't verify?. */
    data object DialogShowAnswer : SharedAccountLoginSecurityIntent
    /** Can't verify? › Reset by email. */
    data object DialogRequestTwoStepReset : SharedAccountLoginSecurityIntent
    data object DialogDismiss : SharedAccountLoginSecurityIntent

    // Platform ceremony callbacks
    data class PasskeyRegistrationFinished(
        val ceremonyId: Long,
        val result: RaftNativePasskeyRegistrationResult,
    ) : SharedAccountLoginSecurityIntent
    data class PasskeyAssertionFinished(
        val ceremonyId: Long,
        val result: RaftNativePasskeyAssertionResult,
    ) : SharedAccountLoginSecurityIntent

    data object DismissPasskeyNotice : SharedAccountLoginSecurityIntent
    data object ToastShown : SharedAccountLoginSecurityIntent
}

private const val LOGIN_SECURITY_TOTP_LENGTH = 6

/**
 * Settings › Account › Login & security store: owns Passkeys and Two-step verification reads,
 * native passkey registration/assertion ceremonies, password re-auth, inline step-up, TOTP setup
 * & re-bind, backup code regeneration, and turning 2FA on/off.
 */
@RaftCoreInternalApi class SharedAccountLoginSecurityStore(
    private val dataSource: AccountLoginSecurityDataSource,
    private val scope: CoroutineScope,
    private val nativePasskeyAssertionAvailable: Boolean = raftNativePasskeyAssertionAvailable(),
    private val nativePasskeyRegistrationAvailable: Boolean = raftNativePasskeyRegistrationAvailable(),
    private val passkeyRpGroup: String? = raftNativePasskeyRpGroup(),
) {
    private val mutableState =
        MutableStateFlow(
            SharedAccountLoginSecurityState(
                nativePasskeyRegistrationAvailable = nativePasskeyRegistrationAvailable,
            )
        )
    val state: StateFlow<SharedAccountLoginSecurityState> = mutableState.asStateFlow()

    private var refreshJob: Job? = null
    private var actionJob: Job? = null
    private var passwordConfigured: Boolean? = null
    private var email: String? = null
    private var ceremonySeq: Long = 0L
    private var passkeyFallbackRp: String? = null

    fun dispatch(intent: SharedAccountLoginSecurityIntent) {
        when (intent) {
            SharedAccountLoginSecurityIntent.Refresh -> refresh(force = false)
            is SharedAccountLoginSecurityIntent.AccountKnown -> {
                passwordConfigured = intent.passwordConfigured
                email = intent.email?.takeIf { it.isNotBlank() }
                updateConfirm { it.copy(recoveryEmail = email) }
            }
            SharedAccountLoginSecurityIntent.AddPasskey -> startAddPasskey()
            is SharedAccountLoginSecurityIntent.OpenRenamePasskey -> openRenamePasskey(intent.passkey)
            is SharedAccountLoginSecurityIntent.OpenDeletePasskey -> openDeletePasskey(intent.passkey)
            SharedAccountLoginSecurityIntent.ConfirmDeletePasskey -> confirmDeletePasskey()
            is SharedAccountLoginSecurityIntent.SetDeletePasskeySignOutAll -> setDeletePasskeySignOutAll(intent.signOutAll)
            SharedAccountLoginSecurityIntent.StartTurnOnTwoStep -> startTurnOnTwoStep()
            SharedAccountLoginSecurityIntent.TurnOnChooseApp -> turnOnChooseApp()
            SharedAccountLoginSecurityIntent.TurnOnChoosePasskey -> turnOnChoosePasskey()
            SharedAccountLoginSecurityIntent.StartSetupTotpWhileEnabled -> startSetupTotpWhileEnabled()
            SharedAccountLoginSecurityIntent.OpenRegenerateBackupCodes -> openRegenerateBackupCodes()
            SharedAccountLoginSecurityIntent.OpenTurnOffTwoStep -> openTurnOffTwoStep()
            SharedAccountLoginSecurityIntent.CancelRecovery -> cancelRecovery()
            is SharedAccountLoginSecurityIntent.DialogInputChanged -> onDialogInputChanged(intent.text)
            is SharedAccountLoginSecurityIntent.DialogSwitchMethod -> onDialogSwitchMethod(intent.method)
            SharedAccountLoginSecurityIntent.DialogSubmit -> onDialogSubmit()
            SharedAccountLoginSecurityIntent.DialogShowRecovery ->
                updateConfirm { if (it.submitting || !it.canRecover) it else it.copy(view = SecondFactorStepUpView.Lost, recoveryFailure = null) }
            SharedAccountLoginSecurityIntent.DialogShowAnswer ->
                updateConfirm { if (it.submitting) it else it.copy(view = SecondFactorStepUpView.Answer) }
            SharedAccountLoginSecurityIntent.DialogRequestTwoStepReset -> requestTwoStepReset()
            SharedAccountLoginSecurityIntent.DialogDismiss -> onDialogDismiss()
            is SharedAccountLoginSecurityIntent.PasskeyRegistrationFinished -> onPasskeyRegistrationFinished(intent)
            is SharedAccountLoginSecurityIntent.PasskeyAssertionFinished -> onPasskeyAssertionFinished(intent)
            SharedAccountLoginSecurityIntent.DismissPasskeyNotice -> update { it.copy(passkeyNotice = null) }
            SharedAccountLoginSecurityIntent.ToastShown -> update { it.copy(toast = null) }
        }
    }

    private inline fun update(transform: (SharedAccountLoginSecurityState) -> SharedAccountLoginSecurityState) {
        val current = mutableState.value
        val next = transform(current)
        if (next != current) mutableState.value = next
    }

    private fun noteSettingsChanged() {
        update { it.copy(changeRevision = it.changeRevision + 1L) }
        refresh(force = true)
    }

    private fun refresh(force: Boolean) {
        if (!force && refreshJob?.isActive == true) return
        if (force) refreshJob?.cancel()
        update { it.copy(loading = true) }
        refreshJob =
            scope.launch {
                val (statusResult, passkeysResult) =
                    coroutineScope {
                        val statusDeferred = async { dataSource.loginSecurity() }
                        val passkeysDeferred = async { dataSource.listPasskeys() }
                        statusDeferred.await() to passkeysDeferred.await()
                    }
                val current = mutableState.value
                mutableState.value =
                    when (statusResult) {
                        is DataResult.Content -> {
                            val security = statusResult.data
                            if (security == null) {
                                SharedAccountLoginSecurityState(
                                    unavailable = true,
                                    nativePasskeyRegistrationAvailable = nativePasskeyRegistrationAvailable,
                                    changeRevision = current.changeRevision,
                                )
                            } else {
                                val nextPasskeys =
                                    when (passkeysResult) {
                                        is DataResult.Content -> passkeysResult.data ?: emptyList()
                                        else -> current.passkeys
                                    }
                                val nextPasskeysLoaded =
                                    when (passkeysResult) {
                                        is DataResult.Content -> passkeysResult.data != null
                                        else -> current.passkeysLoaded
                                    }
                                val nextPasskeysError = (passkeysResult as? DataResult.Error)?.error
                                current.copy(
                                    security = security,
                                    passkeys = nextPasskeys,
                                    passkeysLoaded = nextPasskeysLoaded,
                                    passkeysError = nextPasskeysError,
                                    unavailable = false,
                                    loading = false,
                                    error = null,
                                )
                            }
                        }
                        is DataResult.Error -> current.copy(loading = false, error = statusResult.error)
                        else ->
                            current.copy(
                                loading = false,
                                error = ScreenError(code = "second_factor_status_unavailable", traceId = null),
                            )
                    }
            }
    }

    // ── Passkeys: Add / Rename / Delete ──

    private fun startAddPasskey() {
        val current = mutableState.value
        if (current.addingPasskey || current.passkeyRegistrationCeremony != null) return
        if (!nativePasskeyRegistrationAvailable) {
            update { it.copy(passkeyNotice = LoginSecurityPasskeyNotice.Unsupported) }
            return
        }
        update { it.copy(addingPasskey = true, passkeyNotice = null) }
        actionJob =
            scope.launch {
                when (val result = dataSource.startPasskeyRegistration(answer = null)) {
                    is SecondFactorManagementResult.Success -> launchPasskeyRegistration(result.value)
                    is SecondFactorManagementResult.Refused -> handleAddPasskeyOptionsRefusal(result.refusal)
                }
            }
    }

    private fun launchPasskeyRegistration(options: SecondFactorPasskeyRegistrationOptions) {
        val ceremony =
            LoginSecurityPasskeyRegistrationCeremony(
                id = ++ceremonySeq,
                request = RaftNativePasskeyCreationRequest(options.requestJson, options.options),
                challenge = options.options.challenge,
            )
        update {
            it.copy(
                addingPasskey = true,
                dialog = null,
                passkeyNotice = null,
                passkeyRegistrationCeremony = ceremony,
            )
        }
    }

    private fun handleAddPasskeyOptionsRefusal(refusal: SecondFactorManagementRefusal) {
        when (refusal) {
            is SecondFactorManagementRefusal.ReauthRequired ->
                update {
                    it.copy(
                        addingPasskey = false,
                        dialog =
                            if (passwordConfigured == false) {
                                LoginSecurityDialog.NoPasswordReauth(LoginSecurityReauthTarget.AddPasskey)
                            } else {
                                LoginSecurityDialog.ReauthPassword(LoginSecurityReauthTarget.AddPasskey)
                            },
                    )
                }
            is SecondFactorManagementRefusal.StepUpRequired ->
                update {
                    it.copy(
                        addingPasskey = false,
                        dialog =
                            LoginSecurityDialog.InlineStepUp(
                                target = LoginSecurityInlineStepUpTarget.AddPasskey,
                                confirm = confirmStateFromWireMethods(refusal.methods),
                            ),
                    )
                }
            is SecondFactorManagementRefusal.PasskeysUnavailable,
            is SecondFactorManagementRefusal.Unavailable ->
                update { it.copy(addingPasskey = false, passkeyNotice = LoginSecurityPasskeyNotice.Unavailable(refusal.traceId)) }
            is SecondFactorManagementRefusal.SessionFamilyRequired ->
                update { it.copy(addingPasskey = false, passkeyNotice = LoginSecurityPasskeyNotice.SessionFamilyRequired(refusal.traceId)) }
            else ->
                update {
                    it.copy(
                        addingPasskey = false,
                        passkeyNotice = LoginSecurityPasskeyNotice.Failed(refusal.serverMessage, refusal.traceId),
                    )
                }
        }
    }

    private fun onPasskeyRegistrationFinished(intent: SharedAccountLoginSecurityIntent.PasskeyRegistrationFinished) {
        val current = mutableState.value
        val ceremony = current.passkeyRegistrationCeremony ?: return
        if (ceremony.id != intent.ceremonyId) return
        update { it.copy(passkeyRegistrationCeremony = null) }
        when (val result = intent.result) {
            is RaftNativePasskeyRegistrationResult.Success -> {
                val parsed = parseSharedPasskeyRegistrationResponse(result.responseJson)
                if (parsed == null) {
                    update {
                        it.copy(
                            addingPasskey = false,
                            passkeyNotice = LoginSecurityPasskeyNotice.Failed(offerBrowserFallback = true),
                        )
                    }
                    return
                }
                actionJob =
                    scope.launch {
                        when (val verified = dataSource.finishPasskeyRegistration(parsed, challenge = ceremony.challenge)) {
                            is SecondFactorManagementResult.Success -> {
                                update {
                                    it.copy(
                                        addingPasskey = false,
                                        passkeyNotice = null,
                                        toast = LoginSecurityToast.PasskeyAdded(verified.value.name),
                                    )
                                }
                                noteSettingsChanged()
                            }
                            is SecondFactorManagementResult.Refused -> handlePasskeyVerifyRefusal(verified.refusal)
                        }
                    }
            }
            RaftNativePasskeyRegistrationResult.Cancelled ->
                update { it.copy(addingPasskey = false, passkeyNotice = LoginSecurityPasskeyNotice.Cancelled) }
            RaftNativePasskeyRegistrationResult.AlreadyExists ->
                update { it.copy(addingPasskey = false, passkeyNotice = LoginSecurityPasskeyNotice.AlreadyExists) }
            RaftNativePasskeyRegistrationResult.Unsupported ->
                update { it.copy(addingPasskey = false, passkeyNotice = LoginSecurityPasskeyNotice.Unsupported) }
            is RaftNativePasskeyRegistrationResult.Error ->
                update {
                    it.copy(
                        addingPasskey = false,
                        passkeyNotice = LoginSecurityPasskeyNotice.Failed(offerBrowserFallback = true),
                    )
                }
        }
    }

    private fun handlePasskeyVerifyRefusal(refusal: SecondFactorManagementRefusal) {
        val notice =
            when (refusal) {
                is SecondFactorManagementRefusal.PasskeyAlreadyRegistered -> LoginSecurityPasskeyNotice.AlreadyExists
                is SecondFactorManagementRefusal.PasskeysUnavailable,
                is SecondFactorManagementRefusal.Unavailable -> LoginSecurityPasskeyNotice.Unavailable(refusal.traceId)
                is SecondFactorManagementRefusal.SessionFamilyRequired -> LoginSecurityPasskeyNotice.SessionFamilyRequired(refusal.traceId)
                // `passkey_invalid` includes Android origin rejection prior to server allow-list deployment: offer browser fallback.
                is SecondFactorManagementRefusal.PasskeyInvalid ->
                    LoginSecurityPasskeyNotice.Failed(refusal.serverMessage, refusal.traceId, offerBrowserFallback = true)
                else -> LoginSecurityPasskeyNotice.Failed(refusal.serverMessage, refusal.traceId, offerBrowserFallback = false)
            }
        update { it.copy(addingPasskey = false, passkeyNotice = notice) }
    }

    private fun openRenamePasskey(passkey: AccountPasskeySummary) {
        if (mutableState.value.dialog != null) return
        update { it.copy(dialog = LoginSecurityDialog.RenamePasskey(passkey = passkey)) }
    }

    private fun openDeletePasskey(passkey: AccountPasskeySummary) {
        val current = mutableState.value
        if (current.dialog != null || current.lastFactorPasskey) return
        update { it.copy(dialog = LoginSecurityDialog.DeletePasskeyConfirm(passkey = passkey)) }
    }

    private fun setDeletePasskeySignOutAll(signOutAll: Boolean) {
        val dialog = mutableState.value.dialog as? LoginSecurityDialog.DeletePasskeyConfirm ?: return
        if (dialog.submitting) return
        update { it.copy(dialog = dialog.copy(signOutAll = signOutAll)) }
    }

    private fun confirmDeletePasskey() {
        val dialog = mutableState.value.dialog as? LoginSecurityDialog.DeletePasskeyConfirm ?: return
        if (dialog.submitting) return
        update { it.copy(dialog = dialog.copy(submitting = true, banner = null)) }
        actionJob =
            scope.launch {
                when (val result = dataSource.removePasskey(dialog.passkey.id, answer = null, signOutAll = dialog.signOutAll)) {
                    is SecondFactorManagementResult.Success -> {
                        update { it.copy(dialog = null, toast = LoginSecurityToast.PasskeyDeleted(dialog.passkey.name)) }
                        noteSettingsChanged()
                    }
                    is SecondFactorManagementResult.Refused -> {
                        when (val refusal = result.refusal) {
                            is SecondFactorManagementRefusal.PasskeyNotFound -> {
                                update { it.copy(dialog = null) }
                                noteSettingsChanged()
                            }
                            is SecondFactorManagementRefusal.StepUpRequired ->
                                update {
                                    it.copy(
                                        dialog =
                                            LoginSecurityDialog.InlineStepUp(
                                                target = LoginSecurityInlineStepUpTarget.DeletePasskey(dialog.passkey, signOutAll = dialog.signOutAll),
                                                confirm = confirmStateFromWireMethods(refusal.methods),
                                            )
                                    )
                                }
                            else ->
                                update {
                                    val open = it.dialog as? LoginSecurityDialog.DeletePasskeyConfirm ?: return@update it
                                    it.copy(dialog = open.copy(submitting = false, banner = refusal.toGeneralBanner()))
                                }
                        }
                    }
                }
            }
    }

    // ── Two-step verification: Turn On / Re-bind TOTP / Regenerate / Turn Off / Recovery ──

    private fun startTurnOnTwoStep() {
        val current = mutableState.value
        val security = current.security ?: return
        if (current.startingTwoStep || current.dialog != null) return
        update { it.copy(twoStepError = null) }
        val usablePasskeys = if (nativePasskeyAssertionAvailable) security.passkeyCount else 0
        if (usablePasskeys > 0) {
            update {
                it.copy(
                    dialog =
                        LoginSecurityDialog.TurnOnChoose(
                            passkeys = usablePasskeys,
                            appConfirmed = security.totpConfigured,
                        )
                )
            }
            return
        }
        if (security.totpConfigured) {
            update { it.copy(dialog = LoginSecurityDialog.TurnOnExistingTotp()) }
            return
        }
        update { it.copy(startingTwoStep = true) }
        actionJob =
            scope.launch {
                when (val result = dataSource.startTotpSetup(answer = null)) {
                    is SecondFactorManagementResult.Success ->
                        update {
                            it.copy(
                                startingTwoStep = false,
                                dialog =
                                    LoginSecurityDialog.TotpScan(
                                        mode = LoginSecurityTotpScanMode.TurnOn,
                                        secret = result.value.secret,
                                        otpauthUri = result.value.otpauthUri,
                                    ),
                            )
                        }
                    is SecondFactorManagementResult.Refused -> handleTurnOnTotpSetupRefusal(result.refusal, inChooseDialog = false)
                }
            }
    }

    private fun turnOnChooseApp() {
        val dialog = mutableState.value.dialog as? LoginSecurityDialog.TurnOnChoose ?: return
        if (dialog.busy) return
        if (dialog.appConfirmed) {
            update { it.copy(dialog = LoginSecurityDialog.TurnOnExistingTotp()) }
            return
        }
        update { it.copy(dialog = dialog.copy(choosing = LoginSecurityTurnOnChoice.App, notice = null, banner = null)) }
        actionJob =
            scope.launch {
                when (val result = dataSource.startTotpSetup(answer = null)) {
                    is SecondFactorManagementResult.Success ->
                        update {
                            it.copy(
                                dialog =
                                    LoginSecurityDialog.TotpScan(
                                        mode = LoginSecurityTotpScanMode.TurnOn,
                                        secret = result.value.secret,
                                        otpauthUri = result.value.otpauthUri,
                                    )
                            )
                        }
                    is SecondFactorManagementResult.Refused -> handleTurnOnTotpSetupRefusal(result.refusal, inChooseDialog = true)
                }
            }
    }

    private fun handleTurnOnTotpSetupRefusal(refusal: SecondFactorManagementRefusal, inChooseDialog: Boolean) {
        when (refusal) {
            is SecondFactorManagementRefusal.ReauthRequired ->
                update {
                    it.copy(
                        startingTwoStep = false,
                        dialog =
                            if (passwordConfigured == false) {
                                LoginSecurityDialog.NoPasswordReauth(LoginSecurityReauthTarget.TurnOnTotp)
                            } else {
                                LoginSecurityDialog.ReauthPassword(LoginSecurityReauthTarget.TurnOnTotp)
                            },
                    )
                }
            is SecondFactorManagementRefusal.AlreadyEnabled,
            is SecondFactorManagementRefusal.StepUpRequired -> {
                update { it.copy(startingTwoStep = false, dialog = null) }
                noteSettingsChanged()
            }
            else ->
                update { state ->
                    if (inChooseDialog) {
                        val open = state.dialog as? LoginSecurityDialog.TurnOnChoose ?: return@update state
                        state.copy(dialog = open.copy(choosing = null, banner = refusal.toGeneralBanner()))
                    } else {
                        state.copy(startingTwoStep = false, twoStepError = refusal.toGeneralBanner())
                    }
                }
        }
    }

    private fun turnOnChoosePasskey() {
        val dialog = mutableState.value.dialog as? LoginSecurityDialog.TurnOnChoose ?: return
        if (dialog.busy) return
        update { it.copy(dialog = dialog.copy(choosing = LoginSecurityTurnOnChoice.Passkey, notice = null, banner = null, offerWebFallback = false)) }
        startPasskeyAssertion(LoginSecurityAssertionPurpose.TurnOnWithPasskey)
    }

    private fun startSetupTotpWhileEnabled() {
        val current = mutableState.value
        val security = current.security ?: return
        if (!security.twoStepEnabled || current.dialog != null) return
        val replacing = security.totpConfigured
        update { it.copy(startingTwoStep = true, twoStepError = null) }
        actionJob =
            scope.launch {
                when (val result = dataSource.startTotpSetup(answer = null)) {
                    is SecondFactorManagementResult.Success ->
                        update {
                            it.copy(
                                startingTwoStep = false,
                                dialog =
                                    LoginSecurityDialog.TotpScan(
                                        mode =
                                            if (replacing) LoginSecurityTotpScanMode.ReplaceWhileEnabled
                                            else LoginSecurityTotpScanMode.AddWhileEnabled,
                                        secret = result.value.secret,
                                        otpauthUri = result.value.otpauthUri,
                                    ),
                            )
                        }
                    is SecondFactorManagementResult.Refused ->
                        when (val refusal = result.refusal) {
                            is SecondFactorManagementRefusal.StepUpRequired ->
                                update {
                                    it.copy(
                                        startingTwoStep = false,
                                        dialog =
                                            LoginSecurityDialog.InlineStepUp(
                                                target = LoginSecurityInlineStepUpTarget.SetupTotp(replacing = replacing),
                                                confirm = confirmStateFromWireMethods(refusal.methods),
                                            ),
                                    )
                                }
                            is SecondFactorManagementRefusal.NotEnabled -> {
                                update { it.copy(startingTwoStep = false) }
                                noteSettingsChanged()
                            }
                            else -> update { it.copy(startingTwoStep = false, twoStepError = refusal.toGeneralBanner()) }
                        }
                }
            }
    }

    private fun openRegenerateBackupCodes() {
        val current = mutableState.value
        val security = current.security ?: return
        if (!security.twoStepEnabled || current.dialog != null) return
        val methods = confirmMethodsForStatus(security)
        update {
            it.copy(
                dialog =
                    LoginSecurityDialog.RegenerateBackupCodes(
                        confirm =
                            LoginSecurityMethodConfirmState(
                                methods = methods,
                                method = methods.firstOrNull(),
                                offerWebFallback = methods.isEmpty(),
                                recoveryEmail = email,
                            )
                    )
            )
        }
    }

    private fun openTurnOffTwoStep() {
        val current = mutableState.value
        val security = current.security ?: return
        if (!security.twoStepEnabled) return
        val methods = confirmMethodsForStatus(security)
        update {
            it.copy(
                dialog =
                    LoginSecurityDialog.TurnOffTwoStep(
                        hasPasskeys = security.passkeyCount > 0,
                        confirm =
                            LoginSecurityMethodConfirmState(
                                methods = methods,
                                method = methods.firstOrNull(),
                                offerWebFallback = methods.isEmpty(),
                                backupCode = security.backupCodesRemaining > 0,
                                recoveryEmail = email,
                            ),
                    )
            )
        }
    }

    private fun cancelRecovery() {
        val current = mutableState.value
        if (current.cancellingRecovery || current.security?.recovery == null) return
        update { it.copy(cancellingRecovery = true) }
        actionJob =
            scope.launch {
                val result = dataSource.cancelRecovery()
                if (result is DataResult.Content) {
                    update { it.copy(cancellingRecovery = false, toast = LoginSecurityToast.RecoveryCancelled) }
                    noteSettingsChanged()
                } else {
                    update { it.copy(cancellingRecovery = false, toast = LoginSecurityToast.RecoveryCancelFailed) }
                }
            }
    }

    // ── Dialog edits, method switching, dismiss, submit ──

    private fun onDialogInputChanged(raw: String) {
        update { state ->
            when (val dialog = state.dialog) {
                is LoginSecurityDialog.ReauthPassword ->
                    if (dialog.submitting) state else state.copy(dialog = dialog.copy(input = raw, fieldError = null))
                is LoginSecurityDialog.TotpScan ->
                    if (dialog.submitting) state else state.copy(dialog = dialog.copy(input = filterTotpDigits(raw), fieldError = null))
                is LoginSecurityDialog.TurnOnExistingTotp ->
                    if (dialog.submitting) state else state.copy(dialog = dialog.copy(input = filterTotpDigits(raw), fieldError = null))
                is LoginSecurityDialog.RenamePasskey ->
                    if (dialog.submitting) state
                    else state.copy(dialog = dialog.copy(input = raw.take(SECOND_FACTOR_PASSKEY_NAME_MAX_LENGTH), fieldError = null))
                is LoginSecurityDialog.RegenerateBackupCodes ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.withInput(raw)))
                is LoginSecurityDialog.TurnOffTwoStep ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.withInput(raw)))
                is LoginSecurityDialog.InlineStepUp ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.withInput(raw)))
                else -> state
            }
        }
    }

    private fun onDialogSwitchMethod(method: SecondFactorStepUpMethod) {
        update { state ->
            when (val dialog = state.dialog) {
                is LoginSecurityDialog.RegenerateBackupCodes ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.switchTo(method)))
                is LoginSecurityDialog.TurnOffTwoStep ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.switchTo(method)))
                is LoginSecurityDialog.InlineStepUp ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.switchTo(method)))
                else -> state
            }
        }
    }

    /** Can't verify? › Reset by email: the link goes to the person's own address. */
    private fun requestTwoStepReset() {
        val dialog = mutableState.value.dialog
        val confirm =
            when (dialog) {
                is LoginSecurityDialog.RegenerateBackupCodes -> dialog.confirm
                is LoginSecurityDialog.TurnOffTwoStep -> dialog.confirm
                is LoginSecurityDialog.InlineStepUp -> dialog.confirm
                else -> return
            }
        val address = confirm.recoveryEmail ?: return
        if (confirm.submitting || confirm.view != SecondFactorStepUpView.Lost) return
        updateConfirm { it.copy(submitting = true, recoveryFailure = null) }
        actionJob =
            scope.launch {
                val result = dataSource.requestTwoStepReset(address)
                updateConfirm {
                    if (result == SecondFactorRecoveryEmailResult.Sent) {
                        it.copy(submitting = false, view = SecondFactorStepUpView.RecoverySent)
                    } else {
                        it.copy(submitting = false, recoveryFailure = result)
                    }
                }
            }
    }

    private fun onDialogDismiss() {
        val current = mutableState.value
        val busy =
            when (val dialog = current.dialog) {
                is LoginSecurityDialog.TurnOnChoose -> dialog.busy
                is LoginSecurityDialog.ReauthPassword -> dialog.submitting
                is LoginSecurityDialog.TotpScan -> dialog.submitting
                is LoginSecurityDialog.TurnOnExistingTotp -> dialog.submitting
                is LoginSecurityDialog.RegenerateBackupCodes -> dialog.confirm.submitting
                is LoginSecurityDialog.TurnOffTwoStep -> dialog.confirm.submitting
                is LoginSecurityDialog.RenamePasskey -> dialog.submitting
                is LoginSecurityDialog.DeletePasskeyConfirm -> dialog.submitting
                is LoginSecurityDialog.InlineStepUp -> dialog.confirm.submitting
                else -> false
            }
        if (busy || current.passkeyAssertionCeremony != null) return
        passkeyFallbackRp = null
        update { it.copy(dialog = null) }
    }

    private fun onDialogSubmit() {
        when (val dialog = mutableState.value.dialog) {
            is LoginSecurityDialog.ReauthPassword -> submitReauthPassword(dialog)
            is LoginSecurityDialog.TotpScan -> submitTotpScan(dialog)
            is LoginSecurityDialog.TurnOnExistingTotp -> submitTurnOnExistingTotp(dialog)
            is LoginSecurityDialog.RenamePasskey -> submitRenamePasskey(dialog)
            is LoginSecurityDialog.DeletePasskeyConfirm -> confirmDeletePasskey()
            is LoginSecurityDialog.RegenerateBackupCodes -> submitRegenerateBackupCodes(dialog)
            is LoginSecurityDialog.TurnOffTwoStep -> submitTurnOffTwoStep(dialog)
            is LoginSecurityDialog.InlineStepUp -> submitInlineStepUp(dialog)
            is LoginSecurityDialog.BackupCodes,
            is LoginSecurityDialog.NoPasswordReauth -> update { it.copy(dialog = null) }
            else -> Unit
        }
    }

    private fun submitReauthPassword(dialog: LoginSecurityDialog.ReauthPassword) {
        if (!dialog.canSubmit) return
        update { it.copy(dialog = dialog.copy(submitting = true, fieldError = null, banner = null)) }
        actionJob =
            scope.launch {
                when (val reauth = dataSource.reauthenticateWithPassword(dialog.input)) {
                    is SecondFactorManagementResult.Success -> {
                        when (dialog.target) {
                            LoginSecurityReauthTarget.TurnOnTotp -> {
                                when (val setup = dataSource.startTotpSetup(answer = null)) {
                                    is SecondFactorManagementResult.Success ->
                                        update {
                                            it.copy(
                                                dialog =
                                                    LoginSecurityDialog.TotpScan(
                                                        mode = LoginSecurityTotpScanMode.TurnOn,
                                                        secret = setup.value.secret,
                                                        otpauthUri = setup.value.otpauthUri,
                                                    )
                                            )
                                        }
                                    is SecondFactorManagementResult.Refused -> handleReauthFollowUpRefusal(setup.refusal)
                                }
                            }
                            LoginSecurityReauthTarget.AddPasskey -> {
                                when (val options = dataSource.startPasskeyRegistration(answer = null)) {
                                    is SecondFactorManagementResult.Success -> launchPasskeyRegistration(options.value)
                                    is SecondFactorManagementResult.Refused -> handleReauthFollowUpRefusal(options.refusal)
                                }
                            }
                        }
                    }
                    is SecondFactorManagementResult.Refused -> {
                        val refusal = reauth.refusal
                        update { state ->
                            val open = state.dialog as? LoginSecurityDialog.ReauthPassword ?: return@update state
                            when (refusal) {
                                is SecondFactorManagementRefusal.PasswordIncorrect ->
                                    state.copy(dialog = open.copy(submitting = false, fieldError = LoginSecurityFieldError.PasswordIncorrect))
                                else ->
                                    state.copy(dialog = open.copy(submitting = false, banner = refusal.toGeneralBanner()))
                            }
                        }
                    }
                }
            }
    }

    private fun handleReauthFollowUpRefusal(refusal: SecondFactorManagementRefusal) {
        if (refusal is SecondFactorManagementRefusal.AlreadyEnabled) {
            update { it.copy(dialog = null) }
            noteSettingsChanged()
            return
        }
        val current = mutableState.value.dialog as? LoginSecurityDialog.ReauthPassword
        if (refusal is SecondFactorManagementRefusal.StepUpRequired && current != null) {
            if (current.target == LoginSecurityReauthTarget.AddPasskey) {
                update {
                    it.copy(
                        dialog =
                            LoginSecurityDialog.InlineStepUp(
                                target = LoginSecurityInlineStepUpTarget.AddPasskey,
                                confirm = confirmStateFromWireMethods(refusal.methods),
                            )
                    )
                }
            } else {
                update { it.copy(dialog = null) }
                noteSettingsChanged()
            }
            return
        }
        update { state ->
            val open = state.dialog as? LoginSecurityDialog.ReauthPassword ?: return@update state
            state.copy(dialog = open.copy(submitting = false, banner = refusal.toGeneralBanner()))
        }
    }

    private fun submitTotpScan(dialog: LoginSecurityDialog.TotpScan) {
        if (!dialog.canSubmit) return
        val code = normalizedSecondFactorAnswer(dialog.input)
        update { it.copy(dialog = dialog.copy(submitting = true, fieldError = null, banner = null)) }
        actionJob =
            scope.launch {
                when (dialog.mode) {
                    LoginSecurityTotpScanMode.TurnOn -> {
                        when (val result = dataSource.enableSecondFactor(SecondFactorStepUpAnswer.AuthenticatorCode(code))) {
                            is SecondFactorManagementResult.Success -> {
                                update { it.copy(dialog = LoginSecurityDialog.BackupCodes(codes = result.value, justEnabled = true)) }
                                noteSettingsChanged()
                            }
                            is SecondFactorManagementResult.Refused -> handleTotpCodeRefusal(result.refusal)
                        }
                    }
                    LoginSecurityTotpScanMode.AddWhileEnabled,
                    LoginSecurityTotpScanMode.ReplaceWhileEnabled -> {
                        when (val result = dataSource.confirmTotp(code)) {
                            is SecondFactorManagementResult.Success -> {
                                update { it.copy(dialog = null, toast = LoginSecurityToast.TotpUpdated) }
                                noteSettingsChanged()
                            }
                            is SecondFactorManagementResult.Refused -> handleTotpCodeRefusal(result.refusal)
                        }
                    }
                }
            }
    }

    private fun submitTurnOnExistingTotp(dialog: LoginSecurityDialog.TurnOnExistingTotp) {
        if (!dialog.canSubmit) return
        val code = normalizedSecondFactorAnswer(dialog.input)
        update { it.copy(dialog = dialog.copy(submitting = true, fieldError = null, banner = null)) }
        actionJob =
            scope.launch {
                when (val result = dataSource.enableSecondFactor(SecondFactorStepUpAnswer.AuthenticatorCode(code))) {
                    is SecondFactorManagementResult.Success -> {
                        update { it.copy(dialog = LoginSecurityDialog.BackupCodes(codes = result.value, justEnabled = true)) }
                        noteSettingsChanged()
                    }
                    is SecondFactorManagementResult.Refused -> handleTotpCodeRefusal(result.refusal)
                }
            }
    }

    private fun handleTotpCodeRefusal(refusal: SecondFactorManagementRefusal) {
        if (refusal is SecondFactorManagementRefusal.AlreadyEnabled) {
            update { it.copy(dialog = null) }
            noteSettingsChanged()
            return
        }
        val (field, banner) = refusal.forTypedMethod(SecondFactorStepUpMethod.Totp)
        update { state ->
            when (val open = state.dialog) {
                is LoginSecurityDialog.TotpScan ->
                    state.copy(dialog = open.copy(submitting = false, fieldError = field, banner = banner))
                is LoginSecurityDialog.TurnOnExistingTotp ->
                    state.copy(dialog = open.copy(submitting = false, fieldError = field, banner = banner))
                else -> state
            }
        }
    }

    private fun submitRenamePasskey(dialog: LoginSecurityDialog.RenamePasskey) {
        if (!dialog.canSubmit) return
        val name = dialog.trimmed
        update { it.copy(dialog = dialog.copy(submitting = true, fieldError = null, banner = null)) }
        actionJob =
            scope.launch {
                when (val result = dataSource.renamePasskey(dialog.passkey.id, name)) {
                    is SecondFactorManagementResult.Success -> {
                        update { it.copy(dialog = null, toast = LoginSecurityToast.PasskeyRenamed) }
                        noteSettingsChanged()
                    }
                    is SecondFactorManagementResult.Refused -> {
                        when (val refusal = result.refusal) {
                            is SecondFactorManagementRefusal.PasskeyNotFound -> {
                                update { it.copy(dialog = null) }
                                noteSettingsChanged()
                            }
                            is SecondFactorManagementRefusal.InvalidRequest ->
                                update { state ->
                                    val open = state.dialog as? LoginSecurityDialog.RenamePasskey ?: return@update state
                                    state.copy(
                                        dialog = open.copy(submitting = false, fieldError = LoginSecurityFieldError.PasskeyNameInvalid)
                                    )
                                }
                            else ->
                                update { state ->
                                    val open = state.dialog as? LoginSecurityDialog.RenamePasskey ?: return@update state
                                    state.copy(dialog = open.copy(submitting = false, banner = refusal.toGeneralBanner()))
                                }
                        }
                    }
                }
            }
    }

    private fun submitRegenerateBackupCodes(dialog: LoginSecurityDialog.RegenerateBackupCodes) {
        val confirm = dialog.confirm
        val method = confirm.method ?: return
        if (!confirm.canSubmit) return
        update {
            it.copy(dialog = dialog.copy(confirm = confirm.copy(submitting = true, fieldError = null, notice = null, banner = null)))
        }
        if (method == SecondFactorStepUpMethod.Passkey) {
            startPasskeyAssertion(LoginSecurityAssertionPurpose.RegenerateBackupCodes)
            return
        }
        val code = normalizedSecondFactorAnswer(confirm.input)
        val answer = SecondFactorStepUpAnswer.AuthenticatorCode(code)
        actionJob = scope.launch { executeRegenerateBackupCodes(answer, method) }
    }

    private suspend fun executeRegenerateBackupCodes(
        answer: SecondFactorStepUpAnswer,
        method: SecondFactorStepUpMethod,
    ) {
        when (val result = dataSource.regenerateBackupCodes(answer)) {
            is SecondFactorManagementResult.Success -> {
                update { it.copy(dialog = LoginSecurityDialog.BackupCodes(codes = result.value, justEnabled = false)) }
                noteSettingsChanged()
            }
            is SecondFactorManagementResult.Refused -> {
                if (result.refusal is SecondFactorManagementRefusal.NotEnabled) {
                    update { it.copy(dialog = null) }
                    noteSettingsChanged()
                    return
                }
                applyConfirmRefusal(result.refusal, method)
            }
        }
    }

    private fun submitTurnOffTwoStep(dialog: LoginSecurityDialog.TurnOffTwoStep) {
        val confirm = dialog.confirm
        val method = confirm.method ?: return
        if (!confirm.canSubmit) return
        update {
            it.copy(dialog = dialog.copy(confirm = confirm.copy(submitting = true, fieldError = null, notice = null, banner = null)))
        }
        if (method == SecondFactorStepUpMethod.Passkey) {
            startPasskeyAssertion(LoginSecurityAssertionPurpose.TurnOffTwoStep)
            return
        }
        val answer = typedAnswerFor(method, confirm.input)
        actionJob = scope.launch { executeTurnOffTwoStep(answer, method) }
    }

    private suspend fun executeTurnOffTwoStep(
        answer: SecondFactorStepUpAnswer,
        method: SecondFactorStepUpMethod,
    ) {
        when (val result = dataSource.disableSecondFactor(answer)) {
            is SecondFactorManagementResult.Success -> {
                update { it.copy(dialog = null, toast = LoginSecurityToast.TwoStepDisabled) }
                noteSettingsChanged()
            }
            is SecondFactorManagementResult.Refused -> {
                if (result.refusal is SecondFactorManagementRefusal.NotEnabled) {
                    update { it.copy(dialog = null) }
                    noteSettingsChanged()
                    return
                }
                applyConfirmRefusal(result.refusal, method)
            }
        }
    }

    private fun submitInlineStepUp(dialog: LoginSecurityDialog.InlineStepUp) {
        val confirm = dialog.confirm
        val method = confirm.method ?: return
        if (!confirm.canSubmit) return
        update {
            it.copy(dialog = dialog.copy(confirm = confirm.copy(submitting = true, fieldError = null, notice = null, banner = null)))
        }
        if (method == SecondFactorStepUpMethod.Passkey) {
            startPasskeyAssertion(LoginSecurityAssertionPurpose.InlineStepUp)
            return
        }
        val answer = typedAnswerFor(method, confirm.input)
        actionJob = scope.launch { executeInlineStepUp(dialog.target, answer, method) }
    }

    private suspend fun executeInlineStepUp(
        target: LoginSecurityInlineStepUpTarget,
        answer: SecondFactorStepUpAnswer,
        method: SecondFactorStepUpMethod,
    ) {
        when (target) {
            LoginSecurityInlineStepUpTarget.AddPasskey -> {
                when (val result = dataSource.startPasskeyRegistration(answer = answer)) {
                    is SecondFactorManagementResult.Success -> launchPasskeyRegistration(result.value)
                    is SecondFactorManagementResult.Refused -> applyConfirmRefusal(result.refusal, method)
                }
            }
            is LoginSecurityInlineStepUpTarget.DeletePasskey -> {
                when (val result = dataSource.removePasskey(target.passkey.id, answer = answer, signOutAll = target.signOutAll)) {
                    is SecondFactorManagementResult.Success -> {
                        update { it.copy(dialog = null, toast = LoginSecurityToast.PasskeyDeleted(target.passkey.name)) }
                        noteSettingsChanged()
                    }
                    is SecondFactorManagementResult.Refused -> {
                        when (val refusal = result.refusal) {
                            is SecondFactorManagementRefusal.PasskeyNotFound -> {
                                update { it.copy(dialog = null) }
                                noteSettingsChanged()
                            }
                            is SecondFactorManagementRefusal.LastFactor ->
                                update {
                                    it.copy(
                                        dialog =
                                            LoginSecurityDialog.DeletePasskeyConfirm(
                                                passkey = target.passkey,
                                                signOutAll = target.signOutAll,
                                                submitting = false,
                                                banner = LoginSecurityBanner.LastFactor(refusal.serverMessage, refusal.traceId),
                                            )
                                    )
                                }
                            else -> applyConfirmRefusal(refusal, method)
                        }
                    }
                }
            }
            is LoginSecurityInlineStepUpTarget.SetupTotp -> {
                when (val result = dataSource.startTotpSetup(answer = answer)) {
                    is SecondFactorManagementResult.Success ->
                        update {
                            it.copy(
                                dialog =
                                    LoginSecurityDialog.TotpScan(
                                        mode =
                                            if (target.replacing) LoginSecurityTotpScanMode.ReplaceWhileEnabled
                                            else LoginSecurityTotpScanMode.AddWhileEnabled,
                                        secret = result.value.secret,
                                        otpauthUri = result.value.otpauthUri,
                                    )
                            )
                        }
                    is SecondFactorManagementResult.Refused -> applyConfirmRefusal(result.refusal, method)
                }
            }
        }
    }

    // ── Passkey assertion ceremony (used by Turn On, Regenerate, Turn Off, Inline Step-Up) ──

    private fun startPasskeyAssertion(purpose: LoginSecurityAssertionPurpose) {
        passkeyFallbackRp = null
        actionJob = scope.launch { fetchPasskeyAssertionOptions(purpose, rp = passkeyRpGroup, firstAsk = true) }
    }

    private suspend fun fetchPasskeyAssertionOptions(
        purpose: LoginSecurityAssertionPurpose,
        rp: String?,
        firstAsk: Boolean,
    ) {
        when (val options = dataSource.passkeyAssertionOptions(rp)) {
            is SecondFactorPasskeyOptionsResult.Ready -> {
                if (firstAsk && passkeyRpGroup == null) {
                    passkeyFallbackRp = options.otherRps.firstOrNull { it != options.rp }
                }
                val ceremony =
                    LoginSecurityPasskeyAssertionCeremony(
                        id = ++ceremonySeq,
                        request = RaftNativePasskeyRequest(options.requestJson, options.options),
                        purpose = purpose,
                    )
                update { it.copy(passkeyAssertionCeremony = ceremony) }
            }
            is SecondFactorPasskeyOptionsResult.Refused -> {
                when (val refusal = options.result) {
                    is SecondFactorStepUpResult.PasskeyRpUnavailable ->
                        dropPasskeyFromOpenDialog(LoginSecurityBanner.PasskeyLegacyOnly)
                    is SecondFactorStepUpResult.PasskeyNotFound ->
                        dropPasskeyFromOpenDialog(LoginSecurityBanner.PasskeyNoCredential)
                    is SecondFactorStepUpResult.PasskeysUnavailable ->
                        failPasskeyOnOpenDialog(LoginSecurityBanner.PasskeysUnavailable(refusal.traceId))
                    is SecondFactorStepUpResult.SessionFamilyRequired ->
                        failPasskeyOnOpenDialog(LoginSecurityBanner.SessionFamilyRequired())
                    is SecondFactorStepUpResult.CodeInvalid ->
                        failPasskeyOnOpenDialog(LoginSecurityBanner.PasskeyInvalid(refusal.traceId))
                    else -> {
                        val failed = refusal as? SecondFactorStepUpResult.Failed
                        failPasskeyOnOpenDialog(LoginSecurityBanner.Failed(failed?.serverMessage, failed?.traceId))
                    }
                }
            }
        }
    }

    private fun onPasskeyAssertionFinished(intent: SharedAccountLoginSecurityIntent.PasskeyAssertionFinished) {
        val current = mutableState.value
        val ceremony = current.passkeyAssertionCeremony ?: return
        if (ceremony.id != intent.ceremonyId) return
        update { it.copy(passkeyAssertionCeremony = null) }
        when (val result = intent.result) {
            is RaftNativePasskeyAssertionResult.Success -> {
                val assertion = parseSharedPasskeyAssertionResponse(result.responseJson)
                if (assertion == null) {
                    failPasskeyOnOpenDialog(LoginSecurityBanner.PasskeyFailed)
                    return
                }
                val answer = SecondFactorStepUpAnswer.Passkey(assertion)
                actionJob =
                    scope.launch {
                        when (ceremony.purpose) {
                            LoginSecurityAssertionPurpose.TurnOnWithPasskey -> executeTurnOnWithPasskey(answer)
                            LoginSecurityAssertionPurpose.RegenerateBackupCodes ->
                                executeRegenerateBackupCodes(answer, SecondFactorStepUpMethod.Passkey)
                            LoginSecurityAssertionPurpose.TurnOffTwoStep ->
                                executeTurnOffTwoStep(answer, SecondFactorStepUpMethod.Passkey)
                            LoginSecurityAssertionPurpose.InlineStepUp -> {
                                val open = mutableState.value.dialog as? LoginSecurityDialog.InlineStepUp ?: return@launch
                                executeInlineStepUp(open.target, answer, SecondFactorStepUpMethod.Passkey)
                            }
                        }
                    }
            }
            RaftNativePasskeyAssertionResult.Cancelled -> noticePasskeyOnOpenDialog(LoginSecurityBanner.PasskeyCancelled)
            RaftNativePasskeyAssertionResult.NoCredential -> {
                val fallback = passkeyFallbackRp
                passkeyFallbackRp = null
                if (fallback != null) {
                    actionJob = scope.launch { fetchPasskeyAssertionOptions(ceremony.purpose, rp = fallback, firstAsk = false) }
                } else {
                    dropPasskeyFromOpenDialog(LoginSecurityBanner.PasskeyNoCredential)
                }
            }
            RaftNativePasskeyAssertionResult.Unsupported -> dropPasskeyFromOpenDialog(LoginSecurityBanner.PasskeyUnsupported)
            is RaftNativePasskeyAssertionResult.Error -> failPasskeyOnOpenDialog(LoginSecurityBanner.PasskeyFailed)
        }
    }

    private suspend fun executeTurnOnWithPasskey(answer: SecondFactorStepUpAnswer.Passkey) {
        when (val result = dataSource.enableSecondFactor(answer)) {
            is SecondFactorManagementResult.Success -> {
                update { it.copy(dialog = LoginSecurityDialog.BackupCodes(codes = result.value, justEnabled = true)) }
                noteSettingsChanged()
            }
            is SecondFactorManagementResult.Refused -> {
                if (result.refusal is SecondFactorManagementRefusal.AlreadyEnabled) {
                    update { it.copy(dialog = null) }
                    noteSettingsChanged()
                    return
                }
                val banner = result.refusal.forPasskeyBanner()
                failPasskeyOnOpenDialog(banner)
            }
        }
    }

    // ── Helpers for updating confirm dialogs ──

    /** Regenerate's and Turn off's everyday methods; never a backup code (web `confirmMethodsOf`). */
    private fun confirmMethodsForStatus(status: AccountLoginSecurity): List<SecondFactorStepUpMethod> =
        buildList {
            if (status.totpConfigured) add(SecondFactorStepUpMethod.Totp)
            if (status.passkeyCount > 0 && nativePasskeyAssertionAvailable) add(SecondFactorStepUpMethod.Passkey)
        }

    private fun confirmStateFromWireMethods(wireMethods: List<String>): LoginSecurityMethodConfirmState {
        val methods =
            buildList {
                if (SecondFactorStepUpMethod.Passkey.wireName in wireMethods && nativePasskeyAssertionAvailable) {
                    add(SecondFactorStepUpMethod.Passkey)
                }
                if (SecondFactorStepUpMethod.Totp.wireName in wireMethods) add(SecondFactorStepUpMethod.Totp)
            }
        val backupCode = SecondFactorStepUpMethod.BackupCode.wireName in wireMethods
        val method =
            initialSecondFactorStepUpMethod(
                methods = methods,
                passkeyListed = SecondFactorStepUpMethod.Passkey.wireName in wireMethods,
                backupCode = backupCode,
            )
        return LoginSecurityMethodConfirmState(
            methods = methods,
            method = method,
            offerWebFallback = method == null,
            backupCode = backupCode,
            recoveryEmail = email,
        )
    }

    private fun applyConfirmRefusal(refusal: SecondFactorManagementRefusal, method: SecondFactorStepUpMethod) {
        val (field, banner) =
            if (method == SecondFactorStepUpMethod.Passkey) {
                null to refusal.forPasskeyBanner()
            } else {
                refusal.forTypedMethod(method)
            }
        updateConfirm { it.copy(submitting = false, fieldError = field, banner = banner, notice = null) }
    }

    private fun noticePasskeyOnOpenDialog(notice: LoginSecurityBanner) {
        update { state ->
            when (val dialog = state.dialog) {
                is LoginSecurityDialog.TurnOnChoose ->
                    state.copy(dialog = dialog.copy(choosing = null, notice = notice, banner = null))
                is LoginSecurityDialog.RegenerateBackupCodes ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.copy(submitting = false, notice = notice, banner = null)))
                is LoginSecurityDialog.TurnOffTwoStep ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.copy(submitting = false, notice = notice, banner = null)))
                is LoginSecurityDialog.InlineStepUp ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.copy(submitting = false, notice = notice, banner = null)))
                else -> state
            }
        }
    }

    private fun failPasskeyOnOpenDialog(banner: LoginSecurityBanner) {
        update { state ->
            when (val dialog = state.dialog) {
                is LoginSecurityDialog.TurnOnChoose ->
                    state.copy(dialog = dialog.copy(choosing = null, notice = null, banner = banner))
                is LoginSecurityDialog.RegenerateBackupCodes ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.copy(submitting = false, notice = null, banner = banner)))
                is LoginSecurityDialog.TurnOffTwoStep ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.copy(submitting = false, notice = null, banner = banner)))
                is LoginSecurityDialog.InlineStepUp ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.copy(submitting = false, notice = null, banner = banner)))
                else -> state
            }
        }
    }

    private fun dropPasskeyFromOpenDialog(reason: LoginSecurityBanner) {
        update { state ->
            when (val dialog = state.dialog) {
                is LoginSecurityDialog.TurnOnChoose ->
                    state.copy(
                        dialog =
                            dialog.copy(
                                choosing = null,
                                notice = null,
                                banner = reason,
                                offerWebFallback = reason == LoginSecurityBanner.PasskeyLegacyOnly,
                            )
                    )
                is LoginSecurityDialog.RegenerateBackupCodes ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.withoutPasskey(reason)))
                is LoginSecurityDialog.TurnOffTwoStep ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.withoutPasskey(reason)))
                is LoginSecurityDialog.InlineStepUp ->
                    state.copy(dialog = dialog.copy(confirm = dialog.confirm.withoutPasskey(reason)))
                else -> state
            }
        }
    }

    private inline fun updateConfirm(transform: (LoginSecurityMethodConfirmState) -> LoginSecurityMethodConfirmState) {
        update { state ->
            when (val dialog = state.dialog) {
                is LoginSecurityDialog.RegenerateBackupCodes ->
                    state.copy(dialog = dialog.copy(confirm = transform(dialog.confirm)))
                is LoginSecurityDialog.TurnOffTwoStep ->
                    state.copy(dialog = dialog.copy(confirm = transform(dialog.confirm)))
                is LoginSecurityDialog.InlineStepUp ->
                    state.copy(dialog = dialog.copy(confirm = transform(dialog.confirm)))
                else -> state
            }
        }
    }
}

private fun filterTotpDigits(raw: String): String = raw.filter { it.isDigit() }.take(LOGIN_SECURITY_TOTP_LENGTH)

private fun typedAnswerFor(method: SecondFactorStepUpMethod, input: String): SecondFactorStepUpAnswer {
    val entered = normalizedSecondFactorAnswer(input)
    return when (method) {
        SecondFactorStepUpMethod.BackupCode -> SecondFactorStepUpAnswer.BackupCode(entered)
        else -> SecondFactorStepUpAnswer.AuthenticatorCode(entered)
    }
}

private fun LoginSecurityMethodConfirmState.withInput(raw: String): LoginSecurityMethodConfirmState {
    if (submitting) return this
    val text = if (method == SecondFactorStepUpMethod.Totp) filterTotpDigits(raw) else raw
    return if (text == input) this else copy(input = text, fieldError = null)
}

private fun LoginSecurityMethodConfirmState.switchTo(next: SecondFactorStepUpMethod): LoginSecurityMethodConfirmState {
    val offered = next in methods || (backupCode && next == SecondFactorStepUpMethod.BackupCode)
    if (submitting || !offered || (next == method && view == SecondFactorStepUpView.Answer)) return this
    // Can't verify?'s "Use a backup code" comes back to the answer too.
    return copy(
        method = next,
        input = "",
        fieldError = null,
        notice = null,
        banner = null,
        offerWebFallback = false,
        view = SecondFactorStepUpView.Answer,
    )
}

private fun LoginSecurityMethodConfirmState.withoutPasskey(reason: LoginSecurityBanner): LoginSecurityMethodConfirmState {
    val rest = methods - SecondFactorStepUpMethod.Passkey
    val next = rest.firstOrNull()
    return copy(
        methods = rest,
        method = next,
        input = "",
        submitting = false,
        fieldError = null,
        notice = null,
        banner = reason,
        offerWebFallback = next == null,
    )
}

private fun SecondFactorManagementRefusal.forTypedMethod(
    method: SecondFactorStepUpMethod,
): Pair<LoginSecurityFieldError?, LoginSecurityBanner?> =
    when (this) {
        is SecondFactorManagementRefusal.CodeInvalid ->
            (if (method == SecondFactorStepUpMethod.BackupCode) LoginSecurityFieldError.BackupCodeInvalid else LoginSecurityFieldError.CodeInvalid) to null
        is SecondFactorManagementRefusal.BackupCodeUsed -> LoginSecurityFieldError.BackupCodeUsed to null
        else -> null to toGeneralBanner()
    }

private fun SecondFactorManagementRefusal.forPasskeyBanner(): LoginSecurityBanner =
    when (this) {
        is SecondFactorManagementRefusal.CodeInvalid,
        is SecondFactorManagementRefusal.PasskeyInvalid,
        is SecondFactorManagementRefusal.PasskeyNotFound -> LoginSecurityBanner.PasskeyInvalid(traceId)
        is SecondFactorManagementRefusal.PasskeysUnavailable -> LoginSecurityBanner.PasskeysUnavailable(traceId)
        else -> toGeneralBanner()
    }

private fun SecondFactorManagementRefusal.toGeneralBanner(): LoginSecurityBanner =
    when (this) {
        is SecondFactorManagementRefusal.Locked -> LoginSecurityBanner.Locked(lockedUntilEpochMillis, reauth, traceId)
        is SecondFactorManagementRefusal.LastFactor -> LoginSecurityBanner.LastFactor(serverMessage, traceId)
        is SecondFactorManagementRefusal.PasskeysUnavailable -> LoginSecurityBanner.PasskeysUnavailable(traceId)
        is SecondFactorManagementRefusal.Unavailable -> LoginSecurityBanner.TwoStepUnavailable(traceId)
        is SecondFactorManagementRefusal.SessionFamilyRequired -> LoginSecurityBanner.SessionFamilyRequired(traceId)
        else -> LoginSecurityBanner.Failed(serverMessage, traceId)
    }
