package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.time.Instant

private val secondFactorManagementJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * Full Settings › Account › Passkeys & Two-step verification management wire contract
 * (`botiverse/slock` `packages/server/src/routes/secondFactor.ts`,
 * `services/secondFactor/management.ts`, `services/secondFactor/passkeyManagement.ts`,
 * `packages/web/src/components/settings/secondFactorApi.ts`):
 *
 *   GET    /api/auth/second-factor/status                       -> { enabled, methods: { totp, passkeys, backupCodesRemaining }, sessionVerified, recovery }
 *   POST   /api/auth/second-factor/reauth/password              -> 204
 *   POST   /api/auth/second-factor/totp/setup                   -> { secret, otpauthUri }
 *   POST   /api/auth/second-factor/totp/confirm                 -> { confirmed, enabled }
 *   POST   /api/auth/second-factor/enable                       -> { backupCodes }
 *   POST   /api/auth/second-factor/disable                      -> { enabled: false }
 *   POST   /api/auth/second-factor/backup-codes/regenerate      -> { backupCodes }
 *   GET    /api/auth/second-factor/passkeys                     -> { passkeys: [...] }
 *   POST   /api/auth/second-factor/passkeys/registration/options -> { options, expiresAt }
 *   POST   /api/auth/second-factor/passkeys/registration/verify -> { passkey }
 *   PATCH  /api/auth/second-factor/passkeys/:id                 -> { passkey }
 *   DELETE /api/auth/second-factor/passkeys/:id { signOutAll }   -> { removed: true }
 */
@RaftCoreInternalApi const val SECOND_FACTOR_BACKUP_CODE_SET_SIZE = 10
@RaftCoreInternalApi const val SECOND_FACTOR_LOW_BACKUP_CODES = 3
@RaftCoreInternalApi const val SECOND_FACTOR_PASSKEY_NAME_MAX_LENGTH = 64

@RaftCoreInternalApi const val SECOND_FACTOR_REAUTH_PASSWORD_PATH = "auth/second-factor/reauth/password"
@RaftCoreInternalApi const val SECOND_FACTOR_TOTP_SETUP_PATH = "auth/second-factor/totp/setup"
@RaftCoreInternalApi const val SECOND_FACTOR_TOTP_CONFIRM_PATH = "auth/second-factor/totp/confirm"
@RaftCoreInternalApi const val SECOND_FACTOR_ENABLE_PATH = "auth/second-factor/enable"
@RaftCoreInternalApi const val SECOND_FACTOR_DISABLE_PATH = "auth/second-factor/disable"
@RaftCoreInternalApi const val SECOND_FACTOR_REGENERATE_BACKUP_CODES_PATH = "auth/second-factor/backup-codes/regenerate"
@RaftCoreInternalApi const val SECOND_FACTOR_PASSKEYS_PATH = "auth/second-factor/passkeys"
@RaftCoreInternalApi const val SECOND_FACTOR_PASSKEY_REG_OPTIONS_PATH = "auth/second-factor/passkeys/registration/options"
@RaftCoreInternalApi const val SECOND_FACTOR_PASSKEY_REG_VERIFY_PATH = "auth/second-factor/passkeys/registration/verify"

/** One registered passkey returned by `GET /passkeys`, `POST /registration/verify`, and `PATCH /passkeys/:id`. */
data class AccountPasskeySummary(
    val id: String,
    val name: String,
    val createdAt: String,
    val lastUsedAt: String? = null,
    val synced: Boolean = false,
)

/** Returned by `POST /totp/setup`. */
data class SecondFactorTotpSetup(
    val secret: String,
    val otpauthUri: String,
)

@Serializable
data class SecondFactorPasskeyCreationRpDto(
    val id: String? = null,
    val name: String = "",
)

@Serializable
data class SecondFactorPasskeyCreationUserDto(
    val id: String = "",
    val name: String = "",
    val displayName: String = "",
)

/** Checked fields of `PublicKeyCredentialCreationOptionsJSON`. */
@Serializable
data class SecondFactorPasskeyCreationOptionsDto(
    val challenge: String = "",
    val rp: SecondFactorPasskeyCreationRpDto = SecondFactorPasskeyCreationRpDto(),
    val user: SecondFactorPasskeyCreationUserDto = SecondFactorPasskeyCreationUserDto(),
    val excludeCredentials: List<SecondFactorPasskeyCredentialDescriptorDto> = emptyList(),
    val timeout: Long? = null,
)

/** Returned by `POST /passkeys/registration/options`. */
data class SecondFactorPasskeyRegistrationOptions(
    val requestJson: String,
    val options: SecondFactorPasskeyCreationOptionsDto,
    val expiresAt: String? = null,
)

/** `AuthenticatorAttestationResponseJSON`. */
@Serializable
data class SecondFactorPasskeyRegistrationResponseDto(
    val clientDataJSON: String,
    val attestationObject: String,
    val transports: List<String>? = null,
    val publicKeyAlgorithm: Int? = null,
    val publicKey: String? = null,
    val authenticatorData: String? = null,
)

/**
 * `RegistrationResponseJSON` (what the web's `PublicKeyCredential.toJSON()` sends and Android's
 * `CreatePublicKeyCredentialResponse.registrationResponseJson` already is). Shape-checked by the
 * server's `parsePasskeyRegistrationResponse`.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SecondFactorPasskeyRegistrationDto(
    val id: String,
    val rawId: String,
    @EncodeDefault val type: String = "public-key",
    val response: SecondFactorPasskeyRegistrationResponseDto,
    val authenticatorAttachment: String? = null,
    @EncodeDefault val clientExtensionResults: JsonObject = JsonObject(emptyMap()),
)

/** Outcome of any second-factor management mutation. */
sealed interface SecondFactorManagementResult<out T> {
    data class Success<T>(val value: T) : SecondFactorManagementResult<T>
    data class Refused(val refusal: SecondFactorManagementRefusal) : SecondFactorManagementResult<Nothing>
}

/** Structured refusal parsed from `api/auth/second-factor` error responses. */
sealed interface SecondFactorManagementRefusal {
    val traceId: String?
    val serverMessage: String?

    /** 403 `reauth_required`: recent sign-in or `POST /reauth/password` required while 2FA is off. */
    data class ReauthRequired(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 403 `step_up_required`: inline second-factor answer required in the same management request. */
    data class StepUpRequired(
        val methods: List<String>,
        override val serverMessage: String? = null,
        override val traceId: String? = null,
    ) : SecondFactorManagementRefusal

    /** 400 `second_factor_code_invalid`: wrong TOTP code, backup code, or passkey assertion. */
    data class CodeInvalid(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 400 `backup_code_used`: that backup code was already spent. */
    data class BackupCodeUsed(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 400/401 `password_incorrect`: wrong account password on `/reauth/password`. */
    data class PasswordIncorrect(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 429 `second_factor_locked` or `reauth_locked`. */
    data class Locked(
        val lockedUntilEpochMillis: Long?,
        val reauth: Boolean = false,
        override val serverMessage: String? = null,
        override val traceId: String? = null,
    ) : SecondFactorManagementRefusal

    /** 409 `second_factor_already_enabled`. */
    data class AlreadyEnabled(override val traceId: String? = null) : SecondFactorManagementRefusal {
        override val serverMessage: String? get() = null
    }

    /** 409 `second_factor_not_enabled`. */
    data class NotEnabled(override val traceId: String? = null) : SecondFactorManagementRefusal {
        override val serverMessage: String? get() = null
    }

    /** 409 `last_factor`: removing the only passkey when 2FA is on without an authenticator app. */
    data class LastFactor(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 404 `passkey_not_found`. */
    data class PasskeyNotFound(override val traceId: String? = null) : SecondFactorManagementRefusal {
        override val serverMessage: String? get() = null
    }

    /** 400 `passkey_invalid`: registration attestation or origin verification failed. */
    data class PasskeyInvalid(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 409 `passkey_already_registered`. */
    data class PasskeyAlreadyRegistered(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 410 `challenge_expired`. */
    data class ChallengeExpired(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 503 `passkeys_unavailable`. */
    data class PasskeysUnavailable(override val traceId: String? = null) : SecondFactorManagementRefusal {
        override val serverMessage: String? get() = null
    }

    /** 400 `invalid_request` (e.g., passkey name empty or > 64 chars). */
    data class InvalidRequest(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 403 `email_verification_required`. */
    data class EmailVerificationRequired(override val serverMessage: String? = null, override val traceId: String? = null) : SecondFactorManagementRefusal

    /** 403 `session_family_required`. */
    data class SessionFamilyRequired(override val traceId: String? = null) : SecondFactorManagementRefusal {
        override val serverMessage: String? get() = null
    }

    /** 503 generic unavailability. */
    data class Unavailable(override val traceId: String? = null) : SecondFactorManagementRefusal {
        override val serverMessage: String? get() = null
    }

    /** Anything else (network error, unexpected status, unknown code). */
    data class Failed(
        val statusCode: Int,
        override val serverMessage: String? = null,
        val serverCode: String? = null,
        override val traceId: String? = null,
    ) : SecondFactorManagementRefusal
}

@Serializable
private data class PasskeySummaryDto(
    val id: String,
    val name: String,
    val createdAt: String,
    val lastUsedAt: String? = null,
    val synced: Boolean = false,
)

@Serializable
private data class PasskeysListResponseDto(
    val passkeys: List<PasskeySummaryDto>,
)

@Serializable
private data class PasskeyEnvelopeResponseDto(
    val passkey: PasskeySummaryDto,
)

@Serializable
private data class TotpSetupResponseDto(
    val secret: String,
    val otpauthUri: String,
)

@Serializable
private data class TotpConfirmRequestDto(
    val code: String,
)

@Serializable
private data class TotpConfirmResponseDto(
    val confirmed: Boolean = false,
    val enabled: Boolean = false,
)

@Serializable
private data class BackupCodesResponseDto(
    val backupCodes: List<String>,
)

@Serializable
private data class DisableResponseDto(
    val enabled: Boolean = false,
)

@Serializable
private data class RemovePasskeyResponseDto(
    val removed: Boolean = false,
)

@Serializable
private data class RenamePasskeyRequestDto(
    val name: String,
)

@Serializable
private data class PasswordReauthRequestDto(
    val password: String,
)

@Serializable
private data class PasskeyRegistrationOptionsEnvelopeDto(
    val options: JsonObject? = null,
    val expiresAt: String? = null,
)

@Serializable
private data class PasskeyRegistrationVerifyRequestDto(
    val challenge: String? = null,
    val response: SecondFactorPasskeyRegistrationDto,
    val name: String? = null,
)

@Serializable
private data class ManagementRefusalDto(
    val error: String? = null,
    val code: String? = null,
    val methods: List<String>? = null,
    val lockedUntil: String? = null,
)

private val regBase64UrlPattern = Regex("^[A-Za-z0-9_-]+={0,2}$")

private fun String?.isValidRegBase64Url(): Boolean = this != null && isNotEmpty() && regBase64UrlPattern.matches(this)

private fun PasskeySummaryDto.toDomain(): AccountPasskeySummary =
    AccountPasskeySummary(
        id = id,
        name = name,
        createdAt = createdAt,
        lastUsedAt = lastUsedAt?.takeIf { it.isNotBlank() },
        synced = synced,
    )

/**
 * Checks a platform's `RegistrationResponseJSON` against the server's
 * `parsePasskeyRegistrationResponse` contract (`type == "public-key"`, `id == rawId`, base64url
 * `clientDataJSON` and `attestationObject`). Returns null when malformed.
 */
fun parseSharedPasskeyRegistrationResponse(json: String): SecondFactorPasskeyRegistrationDto? {
    val dto = runCatching { secondFactorManagementJson.decodeFromString(SecondFactorPasskeyRegistrationDto.serializer(), json) }.getOrNull()
        ?: return null
    val response = dto.response
    val valid =
        dto.type == "public-key" &&
            dto.id.isValidRegBase64Url() &&
            dto.rawId == dto.id &&
            response.clientDataJSON.isValidRegBase64Url() &&
            response.attestationObject.isValidRegBase64Url()
    return dto.takeIf { valid }
}

/** Encodes a registration payload built on iOS to canonical `RegistrationResponseJSON`. */
@RaftCoreInternalApi fun encodeSharedPasskeyRegistration(registration: SecondFactorPasskeyRegistrationDto): String =
    secondFactorManagementJson.encodeToString(SecondFactorPasskeyRegistrationDto.serializer(), registration)

fun buildSharedSecondFactorOptionalStepUpBody(answer: SecondFactorStepUpAnswer?): String =
    if (answer == null) "{}" else buildSharedSecondFactorStepUpBody(answer)

/**
 * `DELETE /passkeys/:id`'s body: the optional step-up answer plus `signOutAll` (botiverse/slock
 * #17628, like web `removePasskey`): false signs out only the other sign-ins that used the
 * passkey, true every other sign-in (Computers and the raft CLI stay either way). Always sent;
 * a server from before #17628 reads only the step-up fields and ignores it.
 */
fun buildSharedRemovePasskeyBody(answer: SecondFactorStepUpAnswer?, signOutAll: Boolean): String {
    val stepUp = secondFactorManagementJson.parseToJsonElement(buildSharedSecondFactorOptionalStepUpBody(answer)).jsonObject
    return JsonObject(stepUp + ("signOutAll" to JsonPrimitive(signOutAll))).toString()
}

fun buildSharedSecondFactorTotpConfirmBody(code: String): String =
    secondFactorManagementJson.encodeToString(TotpConfirmRequestDto.serializer(), TotpConfirmRequestDto(code))

fun buildSharedSecondFactorPasswordReauthBody(password: String): String =
    secondFactorManagementJson.encodeToString(PasswordReauthRequestDto.serializer(), PasswordReauthRequestDto(password))

fun buildSharedPasskeyRenameBody(name: String): String =
    secondFactorManagementJson.encodeToString(RenamePasskeyRequestDto.serializer(), RenamePasskeyRequestDto(name))

fun buildSharedPasskeyRegistrationVerifyBody(
    response: SecondFactorPasskeyRegistrationDto,
    challenge: String? = null,
    name: String? = null,
): String =
    secondFactorManagementJson.encodeToString(
        PasskeyRegistrationVerifyRequestDto.serializer(),
        PasskeyRegistrationVerifyRequestDto(challenge = challenge, response = response, name = name),
    )

fun parseSharedSecondFactorManagementRefusal(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): SecondFactorManagementRefusal {
    val refusal =
        bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { secondFactorManagementJson.decodeFromString(ManagementRefusalDto.serializer(), raw) }.getOrNull()
        }
    val message = refusal?.error?.takeIf { it.isNotBlank() }
    val lockedMillis = refusal?.lockedUntil?.let { raw -> runCatching { Instant.parse(raw).toEpochMilliseconds() }.getOrNull() }
    return when (refusal?.code) {
        "reauth_required" -> SecondFactorManagementRefusal.ReauthRequired(message, traceId)
        "step_up_required" -> SecondFactorManagementRefusal.StepUpRequired(refusal.methods.orEmpty(), message, traceId)
        "second_factor_code_invalid" -> SecondFactorManagementRefusal.CodeInvalid(message, traceId)
        "backup_code_used" -> SecondFactorManagementRefusal.BackupCodeUsed(message, traceId)
        "password_incorrect" -> SecondFactorManagementRefusal.PasswordIncorrect(message, traceId)
        "second_factor_locked" -> SecondFactorManagementRefusal.Locked(lockedMillis, reauth = false, serverMessage = message, traceId = traceId)
        "reauth_locked" -> SecondFactorManagementRefusal.Locked(lockedMillis, reauth = true, serverMessage = message, traceId = traceId)
        "second_factor_already_enabled" -> SecondFactorManagementRefusal.AlreadyEnabled(traceId)
        "second_factor_not_enabled" -> SecondFactorManagementRefusal.NotEnabled(traceId)
        "last_factor" -> SecondFactorManagementRefusal.LastFactor(message, traceId)
        "passkey_not_found" -> SecondFactorManagementRefusal.PasskeyNotFound(traceId)
        "passkey_invalid" -> SecondFactorManagementRefusal.PasskeyInvalid(message, traceId)
        "passkey_already_registered" -> SecondFactorManagementRefusal.PasskeyAlreadyRegistered(message, traceId)
        "challenge_expired" -> SecondFactorManagementRefusal.ChallengeExpired(message, traceId)
        "passkeys_unavailable" -> SecondFactorManagementRefusal.PasskeysUnavailable(traceId)
        "invalid_request" -> SecondFactorManagementRefusal.InvalidRequest(message, traceId)
        "email_verification_required" -> SecondFactorManagementRefusal.EmailVerificationRequired(message, traceId)
        "session_family_required" -> SecondFactorManagementRefusal.SessionFamilyRequired(traceId)
        else ->
            if (statusCode == 503) {
                SecondFactorManagementRefusal.Unavailable(traceId)
            } else {
                SecondFactorManagementRefusal.Failed(
                    statusCode = statusCode,
                    serverMessage = message,
                    serverCode = refusal?.code ?: "http_$statusCode",
                    traceId = traceId,
                )
            }
    }
}

/** `GET /api/auth/second-factor/passkeys`: 404 -> Content(null), 200 -> list, else Error. */
fun parseSharedPasskeysListResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): DataResult<List<AccountPasskeySummary>?> {
    if (statusCode == 404) return DataResult.Content(null)
    if (statusCode !in 200..299) {
        val envelope = if (statusCode > 0) parseHttpErrorEnvelope(bodyText) else null
        return DataResult.Error(
            ScreenError(
                code = "second_factor_passkeys_http_$statusCode",
                retryable = statusCode >= 500,
                serverMessage = envelope?.serverMessage,
                serverCode = envelope?.serverCode,
                traceId = traceId,
            )
        )
    }
    val dto =
        bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { secondFactorManagementJson.decodeFromString(PasskeysListResponseDto.serializer(), raw) }.getOrNull()
        } ?: return DataResult.Error(
            ScreenError(code = "second_factor_passkeys_contract_mismatch", retryable = false, traceId = traceId)
        )
    return DataResult.Content(dto.passkeys.map { it.toDomain() })
}

/** `POST /api/auth/second-factor/totp/setup`. */
fun parseSharedTotpSetupResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): SecondFactorManagementResult<SecondFactorTotpSetup> {
    if (statusCode !in 200..299) {
        return SecondFactorManagementResult.Refused(parseSharedSecondFactorManagementRefusal(statusCode, bodyText, traceId))
    }
    val dto =
        bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { secondFactorManagementJson.decodeFromString(TotpSetupResponseDto.serializer(), raw) }.getOrNull()
        }?.takeIf { it.secret.isNotBlank() && it.otpauthUri.isNotBlank() }
            ?: return SecondFactorManagementResult.Refused(
                SecondFactorManagementRefusal.Failed(statusCode, serverCode = "totp_setup_contract_mismatch", traceId = traceId)
            )
    return SecondFactorManagementResult.Success(SecondFactorTotpSetup(secret = dto.secret, otpauthUri = dto.otpauthUri))
}

/** `POST /api/auth/second-factor/totp/confirm`. */
fun parseSharedTotpConfirmResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): SecondFactorManagementResult<Boolean> {
    if (statusCode !in 200..299) {
        return SecondFactorManagementResult.Refused(parseSharedSecondFactorManagementRefusal(statusCode, bodyText, traceId))
    }
    val dto =
        bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { secondFactorManagementJson.decodeFromString(TotpConfirmResponseDto.serializer(), raw) }.getOrNull()
        } ?: return SecondFactorManagementResult.Refused(
            SecondFactorManagementRefusal.Failed(statusCode, serverCode = "totp_confirm_contract_mismatch", traceId = traceId)
        )
    return if (dto.confirmed) {
        SecondFactorManagementResult.Success(dto.enabled)
    } else {
        SecondFactorManagementResult.Refused(
            SecondFactorManagementRefusal.Failed(statusCode, serverCode = "totp_confirm_contract_mismatch", traceId = traceId)
        )
    }
}

/** `POST /api/auth/second-factor/enable` and `POST /api/auth/second-factor/backup-codes/regenerate`. */
fun parseSharedBackupCodesResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): SecondFactorManagementResult<List<String>> {
    if (statusCode !in 200..299) {
        return SecondFactorManagementResult.Refused(parseSharedSecondFactorManagementRefusal(statusCode, bodyText, traceId))
    }
    val dto =
        bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { secondFactorManagementJson.decodeFromString(BackupCodesResponseDto.serializer(), raw) }.getOrNull()
        }?.takeIf { it.backupCodes.isNotEmpty() }
            ?: return SecondFactorManagementResult.Refused(
                SecondFactorManagementRefusal.Failed(statusCode, serverCode = "backup_codes_contract_mismatch", traceId = traceId)
            )
    return SecondFactorManagementResult.Success(dto.backupCodes)
}

/** `POST /api/auth/second-factor/disable`. */
fun parseSharedDisableSecondFactorResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): SecondFactorManagementResult<Unit> {
    if (statusCode !in 200..299) {
        return SecondFactorManagementResult.Refused(parseSharedSecondFactorManagementRefusal(statusCode, bodyText, traceId))
    }
    val dto =
        bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { secondFactorManagementJson.decodeFromString(DisableResponseDto.serializer(), raw) }.getOrNull()
        }
    return if (dto == null || !dto.enabled) {
        SecondFactorManagementResult.Success(Unit)
    } else {
        SecondFactorManagementResult.Refused(
            SecondFactorManagementRefusal.Failed(statusCode, serverCode = "disable_contract_mismatch", traceId = traceId)
        )
    }
}

/** `POST /api/auth/second-factor/reauth/password` (204 on success). */
fun parseSharedPasswordReauthResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): SecondFactorManagementResult<Unit> {
    if (statusCode in 200..299) return SecondFactorManagementResult.Success(Unit)
    return SecondFactorManagementResult.Refused(parseSharedSecondFactorManagementRefusal(statusCode, bodyText, traceId))
}

/** `POST /api/auth/second-factor/passkeys/registration/options`. */
fun parseSharedPasskeyRegistrationOptionsResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): SecondFactorManagementResult<SecondFactorPasskeyRegistrationOptions> {
    if (statusCode !in 200..299) {
        return SecondFactorManagementResult.Refused(parseSharedSecondFactorManagementRefusal(statusCode, bodyText, traceId))
    }
    val mismatch =
        SecondFactorManagementResult.Refused(
            SecondFactorManagementRefusal.Failed(statusCode, serverCode = "passkey_registration_options_contract_mismatch", traceId = traceId)
        )
    val envelope =
        bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { secondFactorManagementJson.decodeFromString(PasskeyRegistrationOptionsEnvelopeDto.serializer(), raw) }.getOrNull()
        } ?: return mismatch
    val optionsJson = envelope.options ?: return mismatch
    val checked =
        runCatching { secondFactorManagementJson.decodeFromJsonElement(SecondFactorPasskeyCreationOptionsDto.serializer(), optionsJson) }
            .getOrNull()
            ?.takeIf { it.challenge.isNotBlank() && it.user.id.isNotBlank() }
            ?: return mismatch
    return SecondFactorManagementResult.Success(
        SecondFactorPasskeyRegistrationOptions(
            requestJson = optionsJson.toString(),
            options = checked,
            expiresAt = envelope.expiresAt?.takeIf { it.isNotBlank() },
        )
    )
}

/** `POST /api/auth/second-factor/passkeys/registration/verify` and `PATCH /api/auth/second-factor/passkeys/:id`. */
fun parseSharedPasskeyEnvelopeResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): SecondFactorManagementResult<AccountPasskeySummary> {
    if (statusCode !in 200..299) {
        return SecondFactorManagementResult.Refused(parseSharedSecondFactorManagementRefusal(statusCode, bodyText, traceId))
    }
    val dto =
        bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { secondFactorManagementJson.decodeFromString(PasskeyEnvelopeResponseDto.serializer(), raw) }.getOrNull()
        } ?: return SecondFactorManagementResult.Refused(
            SecondFactorManagementRefusal.Failed(statusCode, serverCode = "passkey_contract_mismatch", traceId = traceId)
        )
    return SecondFactorManagementResult.Success(dto.passkey.toDomain())
}

/** `DELETE /api/auth/second-factor/passkeys/:id`. */
fun parseSharedRemovePasskeyResponse(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): SecondFactorManagementResult<Unit> {
    if (statusCode !in 200..299) {
        return SecondFactorManagementResult.Refused(parseSharedSecondFactorManagementRefusal(statusCode, bodyText, traceId))
    }
    val dto =
        bodyText?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { secondFactorManagementJson.decodeFromString(RemovePasskeyResponseDto.serializer(), raw) }.getOrNull()
        }
    return if (dto == null || dto.removed) {
        SecondFactorManagementResult.Success(Unit)
    } else {
        SecondFactorManagementResult.Refused(
            SecondFactorManagementRefusal.Failed(statusCode, serverCode = "passkey_remove_contract_mismatch", traceId = traceId)
        )
    }
}

internal fun encodeSecondFactorPathSegment(value: String): String =
    buildString(value.length) {
        for (byte in value.encodeToByteArray()) {
            val c = byte.toInt() and 0xFF
            val unreserved =
                (c in 'A'.code..'Z'.code) ||
                    (c in 'a'.code..'z'.code) ||
                    (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (unreserved) {
                append(c.toChar())
            } else {
                append('%')
                append("0123456789ABCDEF"[c ushr 4])
                append("0123456789ABCDEF"[c and 0x0F])
            }
        }
    }
