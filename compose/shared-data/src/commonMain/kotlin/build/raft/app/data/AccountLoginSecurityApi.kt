package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val accountLoginSecurityJson = Json { ignoreUnknownKeys = true }

/**
 * Settings › Account › Passkeys & Two-step verification wire client (`botiverse/slock`
 * `packages/server/src/routes/secondFactor.ts`, `services/secondFactor/management.ts`,
 * `services/secondFactor/passkeyManagement.ts`).
 *
 *     GET /api/auth/second-factor/status
 *       -> { enabled, methods: { totp, passkeys, backupCodesRemaining }, sessionVerified, recovery }
 *
 * The router answers 404 while `auth_second_factor_v1` is off for the person (the sections render
 * nothing). Full management mutations live alongside the status read on
 * [AccountLoginSecurityDataSource] / [NetworkAccountLoginSecurityDataSource].
 */
private const val SECOND_FACTOR_STATUS_PATH = "auth/second-factor/status"
private const val SECOND_FACTOR_RECOVERY_CANCEL_PATH = "auth/second-factor/recovery"

@Serializable
@RaftCoreInternalApi data class SecondFactorStatusMethodsDto(
    val totp: Boolean,
    val passkeys: Int,
    val backupCodesRemaining: Int,
)

@Serializable
@RaftCoreInternalApi data class SecondFactorStatusDto(
    val enabled: Boolean,
    val methods: SecondFactorStatusMethodsDto,
    val sessionVerified: Boolean = false,
    val recovery: SecondFactorRecoveryViewDto? = null,
)

/** What the Login & security sections (Passkeys & Two-step verification) show from `GET /status`. */
data class AccountLoginSecurity(
    val twoStepEnabled: Boolean,
    val passkeyCount: Int,
    val totpConfigured: Boolean = false,
    val backupCodesRemaining: Int = 0,
    val sessionVerified: Boolean = false,
    val recovery: SecondFactorRecovery? = null,
)

/**
 * GET /status's answer: [DataResult.Content] with the account's setup, or null when the router is
 * off for this person (404: the sections are not shown); else an error carrying [traceId].
 */
fun parseSharedSecondFactorStatusResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): DataResult<AccountLoginSecurity?> {
    if (statusCode == 404) return DataResult.Content(null)
    if (statusCode !in 200..299) {
        val envelope = if (statusCode > 0) parseHttpErrorEnvelope(bodyText) else null
        return DataResult.Error(
            ScreenError(
                code = "second_factor_status_http_$statusCode",
                retryable = statusCode >= 500,
                serverMessage = envelope?.serverMessage,
                serverCode = envelope?.serverCode,
                traceId = traceId,
            )
        )
    }
    val dto =
        bodyText?.takeIf { it.isNotBlank() }?.let { body ->
            runCatching { accountLoginSecurityJson.decodeFromString(SecondFactorStatusDto.serializer(), body) }.getOrNull()
        } ?: return DataResult.Error(
            ScreenError(code = "second_factor_status_contract_mismatch", retryable = false, traceId = traceId)
        )
    return DataResult.Content(
        AccountLoginSecurity(
            twoStepEnabled = dto.enabled,
            passkeyCount = dto.methods.passkeys.coerceAtLeast(0),
            totpConfigured = dto.methods.totp,
            backupCodesRemaining = dto.methods.backupCodesRemaining.coerceAtLeast(0),
            sessionVerified = dto.sessionVerified,
            recovery = dto.recovery?.toStatusRecoveryDomain(),
        )
    )
}

private fun SecondFactorRecoveryViewDto.toStatusRecoveryDomain(): SecondFactorRecovery =
    SecondFactorRecovery(
        status =
            when (status) {
                SecondFactorRecoveryStatusDto.Waiting -> SecondFactorRecoveryStatus.Waiting
                SecondFactorRecoveryStatusDto.Ready -> SecondFactorRecoveryStatus.Ready
            },
        requestedAt = requestedAt,
        eligibleAt = eligibleAt,
        expiresAt = expiresAt,
        setPasswordFirst = firstFactorRequired == "set_password",
    )

@RaftCoreInternalApi interface AccountLoginSecurityDataSource {
    suspend fun loginSecurity(): DataResult<AccountLoginSecurity?>

    suspend fun listPasskeys(): DataResult<List<AccountPasskeySummary>?> = DataResult.Content(emptyList())

    suspend fun startTotpSetup(answer: SecondFactorStepUpAnswer? = null): SecondFactorManagementResult<SecondFactorTotpSetup> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    suspend fun confirmTotp(code: String): SecondFactorManagementResult<Boolean> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    suspend fun enableSecondFactor(answer: SecondFactorStepUpAnswer): SecondFactorManagementResult<List<String>> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    suspend fun disableSecondFactor(answer: SecondFactorStepUpAnswer): SecondFactorManagementResult<Unit> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    suspend fun regenerateBackupCodes(answer: SecondFactorStepUpAnswer): SecondFactorManagementResult<List<String>> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    suspend fun reauthenticateWithPassword(password: String): SecondFactorManagementResult<Unit> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    suspend fun startPasskeyRegistration(
        answer: SecondFactorStepUpAnswer? = null,
    ): SecondFactorManagementResult<SecondFactorPasskeyRegistrationOptions> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    suspend fun finishPasskeyRegistration(
        response: SecondFactorPasskeyRegistrationDto,
        challenge: String? = null,
        name: String? = null,
    ): SecondFactorManagementResult<AccountPasskeySummary> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    suspend fun renamePasskey(id: String, name: String): SecondFactorManagementResult<AccountPasskeySummary> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    /** [signOutAll]: every other sign-in is signed out, not only the ones that used this passkey. */
    suspend fun removePasskey(id: String, answer: SecondFactorStepUpAnswer? = null, signOutAll: Boolean = false): SecondFactorManagementResult<Unit> =
        SecondFactorManagementResult.Refused(SecondFactorManagementRefusal.Failed(0, serverCode = "unsupported"))

    suspend fun passkeyAssertionOptions(rp: String? = null): SecondFactorPasskeyOptionsResult =
        SecondFactorPasskeyOptionsResult.Refused(SecondFactorStepUpResult.Failed(serverCode = "unsupported"))

    /** "Can't verify?" › Reset by email, for the person's own address. */
    suspend fun requestTwoStepReset(email: String): SecondFactorRecoveryEmailResult = SecondFactorRecoveryEmailResult.Failed

    suspend fun cancelRecovery(): DataResult<Boolean> =
        DataResult.Error(ScreenError(code = "unsupported", retryable = false, traceId = null))
}

@RaftCoreInternalApi class NetworkAccountLoginSecurityDataSource(
    private val networkClient: RaftNetworkClient,
) : AccountLoginSecurityDataSource {
    private val stepUpRepository = SecondFactorStepUpRepository(networkClient)

    private fun HomeNetworkResponse.effectiveBody(): String? =
        if (isSuccessful) bodyText else errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText

    private suspend inline fun <T> guardedData(block: () -> DataResult<T>): DataResult<T> =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "network_unavailable", retryable = true, traceId = null))
        }

    private suspend inline fun <T> guardedMutation(
        block: () -> SecondFactorManagementResult<T>,
    ): SecondFactorManagementResult<T> =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            SecondFactorManagementResult.Refused(
                SecondFactorManagementRefusal.Failed(statusCode = 0, serverCode = "network_unavailable")
            )
        }

    override suspend fun requestTwoStepReset(email: String): SecondFactorRecoveryEmailResult =
        stepUpRepository.requestTwoStepReset(email)

    override suspend fun loginSecurity(): DataResult<AccountLoginSecurity?> =
        guardedData {
            val response = networkClient.request(DataRequestPriority.Visible, SECOND_FACTOR_STATUS_PATH)
            parseSharedSecondFactorStatusResponse(response.code, response.effectiveBody(), response.traceId)
        }

    override suspend fun listPasskeys(): DataResult<List<AccountPasskeySummary>?> =
        guardedData {
            val response = networkClient.request(DataRequestPriority.Visible, SECOND_FACTOR_PASSKEYS_PATH)
            parseSharedPasskeysListResponse(response.code, response.effectiveBody(), response.traceId)
        }

    override suspend fun startTotpSetup(answer: SecondFactorStepUpAnswer?): SecondFactorManagementResult<SecondFactorTotpSetup> =
        guardedMutation {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = SECOND_FACTOR_TOTP_SETUP_PATH,
                    method = "POST",
                    bodyText = buildSharedSecondFactorOptionalStepUpBody(answer),
                )
            parseSharedTotpSetupResponse(response.code, response.effectiveBody(), response.traceId)
        }

    override suspend fun confirmTotp(code: String): SecondFactorManagementResult<Boolean> =
        guardedMutation {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = SECOND_FACTOR_TOTP_CONFIRM_PATH,
                    method = "POST",
                    bodyText = buildSharedSecondFactorTotpConfirmBody(code),
                )
            parseSharedTotpConfirmResponse(response.code, response.effectiveBody(), response.traceId)
        }

    override suspend fun enableSecondFactor(answer: SecondFactorStepUpAnswer): SecondFactorManagementResult<List<String>> =
        guardedMutation {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = SECOND_FACTOR_ENABLE_PATH,
                    method = "POST",
                    bodyText = buildSharedSecondFactorStepUpBody(answer),
                )
            parseSharedBackupCodesResponse(response.code, response.effectiveBody(), response.traceId)
        }

    override suspend fun disableSecondFactor(answer: SecondFactorStepUpAnswer): SecondFactorManagementResult<Unit> =
        guardedMutation {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = SECOND_FACTOR_DISABLE_PATH,
                    method = "POST",
                    bodyText = buildSharedSecondFactorStepUpBody(answer),
                )
            parseSharedDisableSecondFactorResponse(response.code, response.effectiveBody(), response.traceId)
        }

    override suspend fun regenerateBackupCodes(answer: SecondFactorStepUpAnswer): SecondFactorManagementResult<List<String>> =
        guardedMutation {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = SECOND_FACTOR_REGENERATE_BACKUP_CODES_PATH,
                    method = "POST",
                    bodyText = buildSharedSecondFactorStepUpBody(answer),
                )
            parseSharedBackupCodesResponse(response.code, response.effectiveBody(), response.traceId)
        }

    override suspend fun reauthenticateWithPassword(password: String): SecondFactorManagementResult<Unit> =
        guardedMutation {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = SECOND_FACTOR_REAUTH_PASSWORD_PATH,
                    method = "POST",
                    bodyText = buildSharedSecondFactorPasswordReauthBody(password),
                )
            parseSharedPasswordReauthResponse(response.code, response.effectiveBody(), response.traceId)
        }

    override suspend fun startPasskeyRegistration(
        answer: SecondFactorStepUpAnswer?,
    ): SecondFactorManagementResult<SecondFactorPasskeyRegistrationOptions> =
        guardedMutation {
            val response =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = SECOND_FACTOR_PASSKEY_REG_OPTIONS_PATH,
                    method = "POST",
                    bodyText = buildSharedSecondFactorOptionalStepUpBody(answer),
                )
            parseSharedPasskeyRegistrationOptionsResponse(response.code, response.effectiveBody(), response.traceId)
        }

    override suspend fun finishPasskeyRegistration(
        response: SecondFactorPasskeyRegistrationDto,
        challenge: String?,
        name: String?,
    ): SecondFactorManagementResult<AccountPasskeySummary> =
        guardedMutation {
            val http =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = SECOND_FACTOR_PASSKEY_REG_VERIFY_PATH,
                    method = "POST",
                    bodyText = buildSharedPasskeyRegistrationVerifyBody(response, challenge = challenge, name = name),
                )
            parseSharedPasskeyEnvelopeResponse(http.code, http.effectiveBody(), http.traceId)
        }

    override suspend fun renamePasskey(id: String, name: String): SecondFactorManagementResult<AccountPasskeySummary> =
        guardedMutation {
            val http =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = "$SECOND_FACTOR_PASSKEYS_PATH/${encodeSecondFactorPathSegment(id)}",
                    method = "PATCH",
                    bodyText = buildSharedPasskeyRenameBody(name),
                )
            parseSharedPasskeyEnvelopeResponse(http.code, http.effectiveBody(), http.traceId)
        }

    override suspend fun removePasskey(id: String, answer: SecondFactorStepUpAnswer?, signOutAll: Boolean): SecondFactorManagementResult<Unit> =
        guardedMutation {
            val http =
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = "$SECOND_FACTOR_PASSKEYS_PATH/${encodeSecondFactorPathSegment(id)}",
                    method = "DELETE",
                    bodyText = buildSharedRemovePasskeyBody(answer, signOutAll),
                )
            parseSharedRemovePasskeyResponse(http.code, http.effectiveBody(), http.traceId)
        }

    override suspend fun passkeyAssertionOptions(rp: String?): SecondFactorPasskeyOptionsResult =
        stepUpRepository.passkeyAssertionOptions(rp)

    override suspend fun cancelRecovery(): DataResult<Boolean> =
        guardedData {
            val response = networkClient.request(DataRequestPriority.Foreground, SECOND_FACTOR_RECOVERY_CANCEL_PATH, method = "DELETE")
            parseSharedSecondFactorRecoveryCancelResponse(response.code, response.effectiveBody(), response.traceId)
        }
}
