package build.raft.app

import build.raft.app.data.AccountLoginSecurity
import build.raft.app.data.AccountLoginSecurityDataSource
import build.raft.app.data.AccountPasskeySummary
import build.raft.app.data.DataResult
import build.raft.app.data.LoginSecurityBanner
import build.raft.app.data.LoginSecurityDialog
import build.raft.app.data.LoginSecurityFieldError
import build.raft.app.data.LoginSecurityInlineStepUpTarget
import build.raft.app.data.LoginSecurityPasskeyNotice
import build.raft.app.data.LoginSecurityReauthTarget
import build.raft.app.data.LoginSecurityToast
import build.raft.app.data.LoginSecurityTotpScanMode
import build.raft.app.data.RaftNativePasskeyAssertionResult
import build.raft.app.data.RaftNativePasskeyRegistrationResult
import build.raft.app.data.SECOND_FACTOR_PASSKEY_RP_CURRENT
import build.raft.app.data.SECOND_FACTOR_PASSKEY_RP_LEGACY
import build.raft.app.data.ScreenError
import build.raft.app.data.SecondFactorManagementRefusal
import build.raft.app.data.SecondFactorManagementResult
import build.raft.app.data.SecondFactorPasskeyCreationOptionsDto
import build.raft.app.data.SecondFactorPasskeyCreationRpDto
import build.raft.app.data.SecondFactorPasskeyCreationUserDto
import build.raft.app.data.SecondFactorPasskeyOptionsResult
import build.raft.app.data.SecondFactorPasskeyRegistrationDto
import build.raft.app.data.SecondFactorPasskeyRegistrationOptions
import build.raft.app.data.SecondFactorPasskeyRequestOptionsDto
import build.raft.app.data.SecondFactorRecovery
import build.raft.app.data.SecondFactorRecoveryEmailResult
import build.raft.app.data.SecondFactorRecoveryStatus
import build.raft.app.data.SecondFactorStepUpAnswer
import build.raft.app.data.SecondFactorStepUpMethod
import build.raft.app.data.SecondFactorStepUpResult
import build.raft.app.data.SecondFactorStepUpView
import build.raft.app.data.SecondFactorTotpSetup
import build.raft.app.data.SharedAccountLoginSecurityIntent
import build.raft.app.data.SharedAccountLoginSecurityStore
import build.raft.app.settings.SettingsAccountLoginSecuritySection
import build.raft.app.settings.settingsAccountLoginSecurityOpener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings › Account › Login & security store tests: status + passkey list reads, TOTP setup /
 * re-bind, Turn On with passkey or authenticator app, backup code regeneration, Turn Off,
 * native passkey registration (including password reauth, inline step-up, and browser fallback),
 * rename/delete/last-factor guards, Android dual-RP fallback, iOS legacy-RP fallback, and
 * recovery cancellation.
 */
class SettingsAccountLoginSecurityStoreTest {
    private val passkeyOne =
        AccountPasskeySummary(
            id = "pk-1",
            name = "iCloud Keychain",
            createdAt = "2026-10-01T12:00:00.000Z",
            lastUsedAt = "2026-11-28T08:00:00.000Z",
            synced = true,
        )
    private val passkeyTwo =
        AccountPasskeySummary(
            id = "pk-2",
            name = "Pixel 9 Pro",
            createdAt = "2026-11-10T09:00:00.000Z",
            lastUsedAt = null,
            synced = false,
        )
    private val statusOn =
        AccountLoginSecurity(
            twoStepEnabled = true,
            passkeyCount = 2,
            totpConfigured = true,
            backupCodesRemaining = 8,
            sessionVerified = true,
        )
    private val statusOff =
        AccountLoginSecurity(
            twoStepEnabled = false,
            passkeyCount = 0,
            totpConfigured = false,
            backupCodesRemaining = 0,
        )
    private val failure = ScreenError(code = "second_factor_status_http_500", traceId = "0af7651916cd43dd8448eb211c80319c")

    private val validAssertionJson =
        """{"id":"Y3JlZC0x","rawId":"Y3JlZC0x","type":"public-key","response":{"clientDataJSON":"eyJ0eXBlIjoid2ViYXV0aG4uZ2V0In0","authenticatorData":"SZYN5YgOjGh0NBcPZHZgW4_krrmihjLHmVzzuoMdl2MFAAAAAQ","signature":"MEUCIQDz"},"authenticatorAttachment":"platform","clientExtensionResults":{}}"""
    private val validRegistrationJson =
        """{"id":"Y3JlZC0y","rawId":"Y3JlZC0y","type":"public-key","response":{"clientDataJSON":"eyJ0eXBlIjoid2ViYXV0aG4uY3JlYXRlIn0","attestationObject":"o2NmbXRkbm9uZQ"},"authenticatorAttachment":"platform","clientExtensionResults":{}}"""

    private val regOptions =
        SecondFactorPasskeyRegistrationOptions(
            requestJson = """{"rp":{"id":"app.raft.build","name":"Raft"},"user":{"id":"dXNlci0x","name":"artin@raft.build","displayName":"Artin"},"challenge":"Y2hhbGxlbmdlLTE"}""",
            options =
                SecondFactorPasskeyCreationOptionsDto(
                    challenge = "Y2hhbGxlbmdlLTE",
                    rp = SecondFactorPasskeyCreationRpDto(id = "app.raft.build", name = "Raft"),
                    user = SecondFactorPasskeyCreationUserDto(id = "dXNlci0x", name = "artin@raft.build", displayName = "Artin"),
                ),
            expiresAt = "2026-11-29T23:00:00.000Z",
        )

    private class FakeLoginSecurityDataSource(
        var statusResult: DataResult<AccountLoginSecurity?>,
        var passkeysResult: DataResult<List<AccountPasskeySummary>?> = DataResult.Content(emptyList()),
    ) : AccountLoginSecurityDataSource {
        var reads = 0
        var gate: CompletableDeferred<Unit>? = null
        var totpSetupHandler: suspend (SecondFactorStepUpAnswer?) -> SecondFactorManagementResult<SecondFactorTotpSetup> = {
            SecondFactorManagementResult.Success(SecondFactorTotpSetup("JBSWY3DPEHPK3PXP", "otpauth://totp/Raft:artin?secret=JBSWY3DPEHPK3PXP"))
        }
        var confirmTotpHandler: suspend (String) -> SecondFactorManagementResult<Boolean> = { SecondFactorManagementResult.Success(true) }
        var enableHandler: suspend (SecondFactorStepUpAnswer) -> SecondFactorManagementResult<List<String>> = {
            SecondFactorManagementResult.Success(listOf("aaaaa-11111", "bbbbb-22222"))
        }
        var disableHandler: suspend (SecondFactorStepUpAnswer) -> SecondFactorManagementResult<Unit> = {
            SecondFactorManagementResult.Success(Unit)
        }
        var regenerateHandler: suspend (SecondFactorStepUpAnswer) -> SecondFactorManagementResult<List<String>> = {
            SecondFactorManagementResult.Success(listOf("ccccc-33333", "ddddd-44444"))
        }
        var reauthHandler: suspend (String) -> SecondFactorManagementResult<Unit> = { SecondFactorManagementResult.Success(Unit) }
        var startPasskeyRegHandler: suspend (SecondFactorStepUpAnswer?) -> SecondFactorManagementResult<SecondFactorPasskeyRegistrationOptions> = {
            SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(500))
        }
        var finishPasskeyRegHandler: suspend (SecondFactorPasskeyRegistrationDto, String?, String?) -> SecondFactorManagementResult<AccountPasskeySummary> = { _, _, _ ->
            SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(500))
        }
        var renameHandler: suspend (String, String) -> SecondFactorManagementResult<AccountPasskeySummary> = { id, name ->
            SecondFactorManagementResult.Success(AccountPasskeySummary(id, name, "2026-10-01T00:00:00.000Z"))
        }
        var removeHandler: suspend (String, SecondFactorStepUpAnswer?, Boolean) -> SecondFactorManagementResult<Unit> = { _, _, _ ->
            SecondFactorManagementResult.Success(Unit)
        }
        var assertionOptionsHandler: suspend (String?) -> SecondFactorPasskeyOptionsResult = { rp ->
            SecondFactorPasskeyOptionsResult.Ready(
                requestJson = """{"challenge":"Y2hhbGxlbmdl","rpId":"app.raft.build","allowCredentials":[]}""",
                options = SecondFactorPasskeyRequestOptionsDto(challenge = "Y2hhbGxlbmdl", rpId = "app.raft.build"),
                rp = rp ?: SECOND_FACTOR_PASSKEY_RP_CURRENT,
            )
        }
        var cancelRecoveryResult: DataResult<Boolean> = DataResult.Content(true)

        override suspend fun loginSecurity(): DataResult<AccountLoginSecurity?> {
            reads += 1
            gate?.await()
            return statusResult
        }

        override suspend fun listPasskeys(): DataResult<List<AccountPasskeySummary>?> = passkeysResult
        override suspend fun startTotpSetup(answer: SecondFactorStepUpAnswer?) = totpSetupHandler(answer)
        override suspend fun confirmTotp(code: String) = confirmTotpHandler(code)
        override suspend fun enableSecondFactor(answer: SecondFactorStepUpAnswer) = enableHandler(answer)
        override suspend fun disableSecondFactor(answer: SecondFactorStepUpAnswer) = disableHandler(answer)
        override suspend fun regenerateBackupCodes(answer: SecondFactorStepUpAnswer) = regenerateHandler(answer)
        override suspend fun reauthenticateWithPassword(password: String) = reauthHandler(password)
        override suspend fun startPasskeyRegistration(answer: SecondFactorStepUpAnswer?) = startPasskeyRegHandler(answer)
        override suspend fun finishPasskeyRegistration(response: SecondFactorPasskeyRegistrationDto, challenge: String?, name: String?) =
            finishPasskeyRegHandler(response, challenge, name)
        override suspend fun renamePasskey(id: String, name: String) = renameHandler(id, name)
        override suspend fun removePasskey(id: String, answer: SecondFactorStepUpAnswer?, signOutAll: Boolean) = removeHandler(id, answer, signOutAll)
        override suspend fun passkeyAssertionOptions(rp: String?) = assertionOptionsHandler(rp)
        override suspend fun cancelRecovery(): DataResult<Boolean> = cancelRecoveryResult

        val resetEmails = mutableListOf<String>()
        val resetResults = ArrayDeque<SecondFactorRecoveryEmailResult>()
        override suspend fun requestTwoStepReset(email: String): SecondFactorRecoveryEmailResult {
            resetEmails += email
            return resetResults.removeFirst()
        }
    }

    @Test
    fun aReturnFromTheBrowserReadsTheChangedCountsAndPasskeys() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusOn), DataResult.Content(listOf(passkeyOne, passkeyTwo)))
        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        assertEquals(statusOn, store.state.value.security)
        assertEquals(listOf(passkeyOne, passkeyTwo), store.state.value.passkeys)

        val changed = AccountLoginSecurity(twoStepEnabled = false, passkeyCount = 1)
        dataSource.statusResult = DataResult.Content(changed)
        dataSource.passkeysResult = DataResult.Content(listOf(passkeyOne))
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()

        assertEquals(2, dataSource.reads)
        assertEquals(changed, store.state.value.security)
        assertEquals(listOf(passkeyOne), store.state.value.passkeys)
    }

    @Test
    fun aFailedReloadKeepsTheRowsAndAFailedFirstReadShowsTheErrorWithItsTraceId() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Error(failure))
        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        assertNull(store.state.value.security)
        assertEquals(failure.traceId, store.state.value.error?.traceId)
        assertTrue(store.state.value.visible)

        dataSource.statusResult = DataResult.Content(statusOn)
        dataSource.gate = CompletableDeferred()
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        assertTrue(store.state.value.visible)
        assertTrue(store.state.value.loading)
        dataSource.gate?.complete(Unit)
        runCurrent()
        assertEquals(statusOn, store.state.value.security)
        assertNull(store.state.value.error)

        dataSource.statusResult = DataResult.Error(failure)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        assertEquals(statusOn, store.state.value.security)
        assertEquals(failure, store.state.value.error)
    }

    @Test
    fun turnOnViaAuthenticatorHandlesPasswordReauthWrongCodeAndShowsBackupCodes() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusOff))
        var reauthed = false
        dataSource.totpSetupHandler = {
            if (!reauthed) {
                SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.ReauthRequired())
            } else {
                SecondFactorManagementResult.Success(SecondFactorTotpSetup("SECRET1234", "otpauth://totp/Raft?secret=SECRET1234"))
            }
        }
        dataSource.reauthHandler = { pw ->
            if (pw == "wrong") {
                SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.PasswordIncorrect())
            } else {
                reauthed = true
                SecondFactorManagementResult.Success(Unit)
            }
        }
        dataSource.enableHandler = { answer ->
            val code = assertIs<SecondFactorStepUpAnswer.AuthenticatorCode>(answer).code
            if (code == "000000") {
                SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.CodeInvalid())
            } else {
                dataSource.statusResult = DataResult.Content(statusOn)
                SecondFactorManagementResult.Success(listOf("code1-11111", "code2-22222"))
            }
        }

        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope, nativePasskeyAssertionAvailable = true, nativePasskeyRegistrationAvailable = true)
        store.dispatch(SharedAccountLoginSecurityIntent.AccountKnown(passwordConfigured = true))
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()

        store.dispatch(SharedAccountLoginSecurityIntent.StartTurnOnTwoStep)
        runCurrent()
        val reauthDialog = assertIs<LoginSecurityDialog.ReauthPassword>(store.state.value.dialog)
        assertEquals(LoginSecurityReauthTarget.TurnOnTotp, reauthDialog.target)

        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("wrong"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        assertEquals(LoginSecurityFieldError.PasswordIncorrect, assertIs<LoginSecurityDialog.ReauthPassword>(store.state.value.dialog).fieldError)

        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("correct-pw"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        val scanDialog = assertIs<LoginSecurityDialog.TotpScan>(store.state.value.dialog)
        assertEquals(LoginSecurityTotpScanMode.TurnOn, scanDialog.mode)
        assertEquals("SECRET1234", scanDialog.secret)

        // Non-digits stripped, max 6 digits.
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("00 00-009"))
        assertEquals("000000", assertIs<LoginSecurityDialog.TotpScan>(store.state.value.dialog).input)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        assertEquals(LoginSecurityFieldError.CodeInvalid, assertIs<LoginSecurityDialog.TotpScan>(store.state.value.dialog).fieldError)

        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("123456"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        val codesDialog = assertIs<LoginSecurityDialog.BackupCodes>(store.state.value.dialog)
        assertTrue(codesDialog.justEnabled)
        assertEquals(listOf("code1-11111", "code2-22222"), codesDialog.codes)
        assertTrue(store.state.value.security?.twoStepEnabled == true)
    }

    @Test
    fun turnOnWithExistingPasskeyRunsAssertionCeremonyAndEnablesTwoStep() = runTest {
        val statusWithPasskey = AccountLoginSecurity(twoStepEnabled = false, passkeyCount = 1)
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusWithPasskey), DataResult.Content(listOf(passkeyOne)))
        var receivedPasskeyAnswer = false
        dataSource.enableHandler = { answer ->
            assertIs<SecondFactorStepUpAnswer.Passkey>(answer)
            receivedPasskeyAnswer = true
            SecondFactorManagementResult.Success(listOf("pk-code-1"))
        }

        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope, nativePasskeyAssertionAvailable = true, nativePasskeyRegistrationAvailable = true)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()

        store.dispatch(SharedAccountLoginSecurityIntent.StartTurnOnTwoStep)
        runCurrent()
        val choose = assertIs<LoginSecurityDialog.TurnOnChoose>(store.state.value.dialog)
        assertEquals(1, choose.passkeys)

        store.dispatch(SharedAccountLoginSecurityIntent.TurnOnChoosePasskey)
        runCurrent()
        val ceremony = assertNotNull(store.state.value.passkeyAssertionCeremony)

        // Cancelling keeps dialog open with info notice.
        store.dispatch(SharedAccountLoginSecurityIntent.PasskeyAssertionFinished(ceremony.id, RaftNativePasskeyAssertionResult.Cancelled))
        runCurrent()
        assertEquals(LoginSecurityBanner.PasskeyCancelled, assertIs<LoginSecurityDialog.TurnOnChoose>(store.state.value.dialog).notice)

        // Retrying and succeeding enables 2FA and shows backup codes.
        store.dispatch(SharedAccountLoginSecurityIntent.TurnOnChoosePasskey)
        runCurrent()
        val second = assertNotNull(store.state.value.passkeyAssertionCeremony)
        store.dispatch(SharedAccountLoginSecurityIntent.PasskeyAssertionFinished(second.id, RaftNativePasskeyAssertionResult.Success(validAssertionJson)))
        runCurrent()
        assertTrue(receivedPasskeyAnswer)
        val codes = assertIs<LoginSecurityDialog.BackupCodes>(store.state.value.dialog)
        assertEquals(listOf("pk-code-1"), codes.codes)
    }

    @Test
    fun replaceAuthenticatorAppWhileEnabledRunsInlineStepUpAndConfirmsTotp() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusOn), DataResult.Content(listOf(passkeyOne, passkeyTwo)))
        dataSource.totpSetupHandler = { answer ->
            if (answer == null) {
                SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.StepUpRequired(listOf("passkey", "totp")))
            } else {
                SecondFactorManagementResult.Success(SecondFactorTotpSetup("NEWSECRET", "otpauth://totp/Raft?secret=NEWSECRET"))
            }
        }
        var confirmedCode: String? = null
        dataSource.confirmTotpHandler = { code ->
            confirmedCode = code
            SecondFactorManagementResult.Success(true)
        }

        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope, nativePasskeyAssertionAvailable = true, nativePasskeyRegistrationAvailable = true)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()

        store.dispatch(SharedAccountLoginSecurityIntent.StartSetupTotpWhileEnabled)
        runCurrent()
        val stepUp = assertIs<LoginSecurityDialog.InlineStepUp>(store.state.value.dialog)
        assertEquals(LoginSecurityInlineStepUpTarget.SetupTotp(replacing = true), stepUp.target)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSwitchMethod(SecondFactorStepUpMethod.Totp))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("654321"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()

        val scan = assertIs<LoginSecurityDialog.TotpScan>(store.state.value.dialog)
        assertEquals(LoginSecurityTotpScanMode.ReplaceWhileEnabled, scan.mode)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("112233"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()

        assertEquals("112233", confirmedCode)
        assertNull(store.state.value.dialog)
        assertEquals(LoginSecurityToast.TotpUpdated, store.state.value.toast)
    }

    @Test
    fun addPasskeySupportsNativeRegistrationAndOffersBrowserFallbackOnPasskeyInvalid() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusOn), DataResult.Content(listOf(passkeyOne)))
        dataSource.startPasskeyRegHandler = { answer ->
            if (answer == null) {
                SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.StepUpRequired(listOf("totp")))
            } else {
                SecondFactorManagementResult.Success(regOptions)
            }
        }
        var failWithOrigin = true
        dataSource.finishPasskeyRegHandler = { _, challenge, _ ->
            assertEquals("Y2hhbGxlbmdlLTE", challenge)
            if (failWithOrigin) {
                SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.PasskeyInvalid("Origin not allowed", "trace-abc"))
            } else {
                SecondFactorManagementResult.Success(passkeyTwo)
            }
        }

        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope, nativePasskeyAssertionAvailable = true, nativePasskeyRegistrationAvailable = true)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()

        // First attempt hits passkey_invalid (e.g. Android before server allow-list deploy) -> offers browser fallback.
        store.dispatch(SharedAccountLoginSecurityIntent.AddPasskey)
        runCurrent()
        assertIs<LoginSecurityDialog.InlineStepUp>(store.state.value.dialog)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("123456"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        val ceremony1 = assertNotNull(store.state.value.passkeyRegistrationCeremony)
        store.dispatch(SharedAccountLoginSecurityIntent.PasskeyRegistrationFinished(ceremony1.id, RaftNativePasskeyRegistrationResult.Success(validRegistrationJson)))
        runCurrent()
        val notice = assertIs<LoginSecurityPasskeyNotice.Failed>(store.state.value.passkeyNotice)
        assertTrue(notice.offerBrowserFallback)
        assertEquals("trace-abc", notice.traceId)

        // Second attempt succeeds -> toast + refresh.
        failWithOrigin = false
        store.dispatch(SharedAccountLoginSecurityIntent.AddPasskey)
        runCurrent()
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("123456"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        val ceremony2 = assertNotNull(store.state.value.passkeyRegistrationCeremony)
        store.dispatch(SharedAccountLoginSecurityIntent.PasskeyRegistrationFinished(ceremony2.id, RaftNativePasskeyRegistrationResult.Success(validRegistrationJson)))
        runCurrent()
        assertEquals(LoginSecurityToast.PasskeyAdded("Pixel 9 Pro"), store.state.value.toast)
        assertFalse(store.state.value.addingPasskey)
    }

    @Test
    fun renameDeleteLastFactorAndTurnOffWorkEndToEnd() = runTest {
        val lastFactorStatus = AccountLoginSecurity(twoStepEnabled = true, passkeyCount = 1, totpConfigured = false, backupCodesRemaining = 2)
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(lastFactorStatus), DataResult.Content(listOf(passkeyOne)))
        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope, nativePasskeyAssertionAvailable = true, nativePasskeyRegistrationAvailable = true)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()

        // Last factor blocks opening Delete directly.
        assertTrue(store.state.value.lastFactorPasskey)
        store.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(passkeyOne))
        assertNull(store.state.value.dialog)

        // Rename works.
        store.dispatch(SharedAccountLoginSecurityIntent.OpenRenamePasskey(passkeyOne))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("MacBook Air"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        assertEquals(LoginSecurityToast.PasskeyRenamed, store.state.value.toast)

        // Regenerate offers only passkey (no TOTP, and backup codes are forbidden for regenerate).
        store.dispatch(SharedAccountLoginSecurityIntent.OpenRegenerateBackupCodes)
        val regen = assertIs<LoginSecurityDialog.RegenerateBackupCodes>(store.state.value.dialog)
        assertEquals(listOf(SecondFactorStepUpMethod.Passkey), regen.confirm.methods)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss)

        // Turn off asks for the passkey; a backup code, behind Can't use any of these?, disables 2FA too.
        store.dispatch(SharedAccountLoginSecurityIntent.OpenTurnOffTwoStep)
        val turnOff = assertIs<LoginSecurityDialog.TurnOffTwoStep>(store.state.value.dialog)
        assertEquals(listOf(SecondFactorStepUpMethod.Passkey), turnOff.confirm.methods)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogShowRecovery)
        assertEquals(SecondFactorStepUpView.Lost, assertIs<LoginSecurityDialog.TurnOffTwoStep>(store.state.value.dialog).confirm.view)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSwitchMethod(SecondFactorStepUpMethod.BackupCode))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("abcde-12345"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        assertNull(store.state.value.dialog)
        assertEquals(LoginSecurityToast.TwoStepDisabled, store.state.value.toast)
    }

    @Test
    fun regenerateHasTheRecoveryLinkButNeverTakesABackupCode() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusOn))
        dataSource.regenerateHandler = { error("no answer was given") }
        dataSource.resetResults += listOf(SecondFactorRecoveryEmailResult.TooManyRequests, SecondFactorRecoveryEmailResult.Sent)
        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope, nativePasskeyAssertionAvailable = true, nativePasskeyRegistrationAvailable = true)
        store.dispatch(SharedAccountLoginSecurityIntent.AccountKnown(passwordConfigured = true, email = "me@raft.build"))
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        fun confirm() = assertIs<LoginSecurityDialog.RegenerateBackupCodes>(store.state.value.dialog).confirm

        store.dispatch(SharedAccountLoginSecurityIntent.OpenRegenerateBackupCodes)
        assertEquals(listOf(SecondFactorStepUpMethod.Totp, SecondFactorStepUpMethod.Passkey), confirm().methods)
        assertTrue(confirm().canRecover)
        assertFalse(confirm().backupCode)

        store.dispatch(SharedAccountLoginSecurityIntent.DialogShowRecovery)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSwitchMethod(SecondFactorStepUpMethod.BackupCode))
        assertEquals(SecondFactorStepUpMethod.Totp, confirm().method)
        assertEquals(SecondFactorStepUpView.Lost, confirm().view)

        store.dispatch(SharedAccountLoginSecurityIntent.DialogRequestTwoStepReset)
        runCurrent()
        assertEquals(SecondFactorRecoveryEmailResult.TooManyRequests, confirm().recoveryFailure)
        assertEquals(SecondFactorStepUpView.Lost, confirm().view)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogRequestTwoStepReset)
        runCurrent()
        assertEquals(SecondFactorStepUpView.RecoverySent, confirm().view)
        assertEquals(listOf("me@raft.build", "me@raft.build"), dataSource.resetEmails)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss)
        assertNull(store.state.value.dialog)
    }

    @Test
    fun anInlineStepUpWithOnlyBackupCodesAsksForOne() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusOn), DataResult.Content(listOf(passkeyOne, passkeyTwo)))
        val answers = mutableListOf<SecondFactorStepUpAnswer?>()
        dataSource.removeHandler = { _, answer, _ ->
            answers += answer
            if (answer == null) {
                SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.StepUpRequired(listOf("backup_code")))
            } else {
                SecondFactorManagementResult.Success(Unit)
            }
        }
        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        store.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(passkeyOne))
        store.dispatch(SharedAccountLoginSecurityIntent.ConfirmDeletePasskey)
        runCurrent()
        val confirm = assertIs<LoginSecurityDialog.InlineStepUp>(store.state.value.dialog).confirm
        assertEquals(emptyList<SecondFactorStepUpMethod>(), confirm.methods)
        assertEquals(SecondFactorStepUpMethod.BackupCode, confirm.method)
        assertFalse(confirm.offerWebFallback)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("abcde-12345"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        assertEquals(listOf<SecondFactorStepUpAnswer?>(null, SecondFactorStepUpAnswer.BackupCode("abcde-12345")), answers)
        assertNull(store.state.value.dialog)
    }

    @Test
    fun androidDualRpFallbackAndIosLegacyRpFallbackWorkCleanly() = runTest {
        val statusPasskeyOnly = AccountLoginSecurity(twoStepEnabled = true, passkeyCount = 1, totpConfigured = false, backupCodesRemaining = 5)
        val askedRps = mutableListOf<String?>()
        val androidDataSource = FakeLoginSecurityDataSource(DataResult.Content(statusPasskeyOnly), DataResult.Content(listOf(passkeyOne)))
        androidDataSource.assertionOptionsHandler = { rp ->
            askedRps += rp
            if (rp == null) {
                SecondFactorPasskeyOptionsResult.Ready(
                    requestJson = """{"challenge":"c1","rpId":"app.raft.build"}""",
                    options = SecondFactorPasskeyRequestOptionsDto(challenge = "c1", rpId = "app.raft.build"),
                    rp = SECOND_FACTOR_PASSKEY_RP_CURRENT,
                    otherRps = listOf(SECOND_FACTOR_PASSKEY_RP_LEGACY),
                )
            } else {
                SecondFactorPasskeyOptionsResult.Ready(
                    requestJson = """{"challenge":"c2","rpId":"raft.build"}""",
                    options = SecondFactorPasskeyRequestOptionsDto(challenge = "c2", rpId = "raft.build"),
                    rp = SECOND_FACTOR_PASSKEY_RP_LEGACY,
                )
            }
        }
        val androidStore =
            SharedAccountLoginSecurityStore(
                androidDataSource,
                backgroundScope,
                nativePasskeyAssertionAvailable = true,
                nativePasskeyRegistrationAvailable = true,
                passkeyRpGroup = null,
            )
        androidStore.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        androidStore.dispatch(SharedAccountLoginSecurityIntent.OpenRegenerateBackupCodes)
        androidStore.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        val c1 = assertNotNull(androidStore.state.value.passkeyAssertionCeremony)
        androidStore.dispatch(SharedAccountLoginSecurityIntent.PasskeyAssertionFinished(c1.id, RaftNativePasskeyAssertionResult.NoCredential))
        runCurrent()
        val c2 = assertNotNull(androidStore.state.value.passkeyAssertionCeremony)
        assertEquals(listOf(null, SECOND_FACTOR_PASSKEY_RP_LEGACY), askedRps)
        androidStore.dispatch(SharedAccountLoginSecurityIntent.PasskeyAssertionFinished(c2.id, RaftNativePasskeyAssertionResult.Success(validAssertionJson)))
        runCurrent()
        assertIs<LoginSecurityDialog.BackupCodes>(androidStore.state.value.dialog)

        // iOS with only legacy passkeys gets PasskeyRpUnavailable -> drops passkey and offers web fallback on Regenerate.
        val iosDataSource = FakeLoginSecurityDataSource(DataResult.Content(statusPasskeyOnly), DataResult.Content(listOf(passkeyOne)))
        iosDataSource.assertionOptionsHandler = {
            SecondFactorPasskeyOptionsResult.Refused(
                SecondFactorStepUpResult.PasskeyRpUnavailable(rp = SECOND_FACTOR_PASSKEY_RP_CURRENT, availableRps = listOf(SECOND_FACTOR_PASSKEY_RP_LEGACY))
            )
        }
        val iosStore =
            SharedAccountLoginSecurityStore(
                iosDataSource,
                backgroundScope,
                nativePasskeyAssertionAvailable = true,
                nativePasskeyRegistrationAvailable = true,
                passkeyRpGroup = SECOND_FACTOR_PASSKEY_RP_CURRENT,
            )
        iosStore.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        iosStore.dispatch(SharedAccountLoginSecurityIntent.OpenRegenerateBackupCodes)
        iosStore.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        val regen = assertIs<LoginSecurityDialog.RegenerateBackupCodes>(iosStore.state.value.dialog)
        assertNull(regen.confirm.method)
        assertTrue(regen.confirm.offerWebFallback)
        assertEquals(LoginSecurityBanner.PasskeyLegacyOnly, regen.confirm.banner)
    }

    @Test
    fun deletePasskeySignsOutOnlyItsSignInsUnlessTheBoxIsTicked() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusOff.copy(passkeyCount = 2)), DataResult.Content(listOf(passkeyOne, passkeyTwo)))
        val removed = mutableListOf<Triple<String, SecondFactorStepUpAnswer?, Boolean>>()
        dataSource.removeHandler = { id, answer, signOutAll ->
            removed += Triple(id, answer, signOutAll)
            SecondFactorManagementResult.Success(Unit)
        }
        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()

        // Unticked by default: only the sign-ins that used this passkey are signed out.
        store.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(passkeyOne))
        assertFalse(assertIs<LoginSecurityDialog.DeletePasskeyConfirm>(store.state.value.dialog).signOutAll)
        store.dispatch(SharedAccountLoginSecurityIntent.ConfirmDeletePasskey)
        runCurrent()
        assertEquals(LoginSecurityToast.PasskeyDeleted(passkeyOne.name), store.state.value.toast)

        // Ticked, then unticked and ticked again: the last value is sent.
        store.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(passkeyTwo))
        store.dispatch(SharedAccountLoginSecurityIntent.SetDeletePasskeySignOutAll(true))
        store.dispatch(SharedAccountLoginSecurityIntent.SetDeletePasskeySignOutAll(false))
        store.dispatch(SharedAccountLoginSecurityIntent.SetDeletePasskeySignOutAll(true))
        assertTrue(assertIs<LoginSecurityDialog.DeletePasskeyConfirm>(store.state.value.dialog).signOutAll)
        store.dispatch(SharedAccountLoginSecurityIntent.ConfirmDeletePasskey)
        runCurrent()

        assertEquals(
            listOf<Triple<String, SecondFactorStepUpAnswer?, Boolean>>(Triple("pk-1", null, false), Triple("pk-2", null, true)),
            removed,
        )
        // A reopened dialog starts unticked again.
        store.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(passkeyOne))
        assertFalse(assertIs<LoginSecurityDialog.DeletePasskeyConfirm>(store.state.value.dialog).signOutAll)
    }

    @Test
    fun deletePasskeyKeepsTheTickedBoxThroughStepUpAndLastFactor() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusOn), DataResult.Content(listOf(passkeyOne, passkeyTwo)))
        val removed = mutableListOf<Triple<String, SecondFactorStepUpAnswer?, Boolean>>()
        dataSource.removeHandler = { id, answer, signOutAll ->
            removed += Triple(id, answer, signOutAll)
            if (answer == null) {
                SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.StepUpRequired(listOf("totp")))
            } else {
                SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.LastFactor())
            }
        }
        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope, nativePasskeyAssertionAvailable = true, nativePasskeyRegistrationAvailable = true)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()

        store.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(passkeyOne))
        store.dispatch(SharedAccountLoginSecurityIntent.SetDeletePasskeySignOutAll(true))
        store.dispatch(SharedAccountLoginSecurityIntent.ConfirmDeletePasskey)
        runCurrent()
        val stepUp = assertIs<LoginSecurityDialog.InlineStepUp>(store.state.value.dialog)
        assertEquals(LoginSecurityInlineStepUpTarget.DeletePasskey(passkeyOne, signOutAll = true), stepUp.target)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSwitchMethod(SecondFactorStepUpMethod.Totp))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("654321"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()

        assertEquals(
            listOf<Triple<String, SecondFactorStepUpAnswer?, Boolean>>(Triple("pk-1", null, true), Triple("pk-1", SecondFactorStepUpAnswer.AuthenticatorCode("654321"), true)),
            removed,
        )
        val back = assertIs<LoginSecurityDialog.DeletePasskeyConfirm>(store.state.value.dialog)
        assertTrue(back.signOutAll)
        assertIs<LoginSecurityBanner.LastFactor>(back.banner)
    }

    @Test
    fun cancelRecoveryDispatchesToastAndRefreshes() = runTest {
        val withRecovery =
            statusOn.copy(
                recovery =
                    SecondFactorRecovery(
                        status = SecondFactorRecoveryStatus.Waiting,
                        requestedAt = "2026-11-29T01:00:00.000Z",
                        eligibleAt = "2026-12-02T01:00:00.000Z",
                        expiresAt = "2026-12-09T01:00:00.000Z",
                        setPasswordFirst = false,
                    )
            )
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(withRecovery))
        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        dataSource.statusResult = DataResult.Content(statusOn)
        store.dispatch(SharedAccountLoginSecurityIntent.CancelRecovery)
        runCurrent()
        assertEquals(LoginSecurityToast.RecoveryCancelled, store.state.value.toast)
        assertNull(store.state.value.security?.recovery)
        assertEquals(1L, store.state.value.changeRevision)
    }

    @Test
    fun changeRevisionIncrementsOnTwoStepAndPasskeyMutationsOnly() = runTest {
        val dataSource = FakeLoginSecurityDataSource(DataResult.Content(statusOn), DataResult.Content(listOf(passkeyOne, passkeyTwo)))
        val store = SharedAccountLoginSecurityStore(dataSource, backgroundScope)
        store.dispatch(SharedAccountLoginSecurityIntent.Refresh)
        runCurrent()
        assertEquals(0L, store.state.value.changeRevision, "plain refresh must not trigger downstream reloads")

        // Regenerate backup codes increments changeRevision.
        store.dispatch(SharedAccountLoginSecurityIntent.OpenRegenerateBackupCodes)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("123456"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        assertEquals(1L, store.state.value.changeRevision)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogDismiss)

        // Deleting a passkey increments changeRevision.
        store.dispatch(SharedAccountLoginSecurityIntent.OpenDeletePasskey(passkeyOne))
        store.dispatch(SharedAccountLoginSecurityIntent.ConfirmDeletePasskey)
        runCurrent()
        assertEquals(2L, store.state.value.changeRevision)

        // Turning two-step verification off increments changeRevision.
        store.dispatch(SharedAccountLoginSecurityIntent.OpenTurnOffTwoStep)
        store.dispatch(SharedAccountLoginSecurityIntent.DialogInputChanged("654321"))
        store.dispatch(SharedAccountLoginSecurityIntent.DialogSubmit)
        runCurrent()
        assertEquals(3L, store.state.value.changeRevision)
    }

    @Test
    fun aRowOpensItsWebSectionOnTheEnvironmentsWebUrlInTheBrowser() {
        val opened = mutableListOf<String>()
        val logs = mutableListOf<String>()
        var slug: String? = "hq"
        val open =
            settingsAccountLoginSecurityOpener(
                webBaseUrl = "https://staging.raft.build/",
                serverSlug = { slug },
                log = { logs += it },
                openInBrowser = { opened += it },
            )

        open(SettingsAccountLoginSecuritySection.TwoStep)
        open(SettingsAccountLoginSecuritySection.Passkeys)
        slug = null
        open(SettingsAccountLoginSecuritySection.Passkeys)

        assertEquals(
            listOf(
                "https://staging.raft.build/s/hq/settings/account#two-step",
                "https://staging.raft.build/s/hq/settings/account#passkeys",
                "https://staging.raft.build/settings/account#passkeys",
            ),
            opened,
        )
        assertEquals("settings_account_login_security_open section=two-step", logs.first())
    }
}
