package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import androidx.compose.runtime.Composable

/**
 * The platform port for native passkey registration: the server's creation options in
 * (`POST /api/auth/second-factor/passkeys/registration/options`), the browser-shaped
 * `RegistrationResponseJSON` out (`POST /api/auth/second-factor/passkeys/registration/verify`),
 * or why not. The relying party and user handle come only from [RaftNativePasskeyCreationRequest];
 * no actual invents an RP ID of its own.
 *
 * - Android: Credential Manager (`CreatePublicKeyCredentialRequest(requestJson)`) from the current
 *   Activity, on the main thread.
 * - iOS: `ASAuthorizationPlatformPublicKeyCredentialProvider.createCredentialRegistrationRequestWithChallenge`
 *   for the options' `rp.id`, using the app's `webcredentials:` entitlement and that domain's AASA.
 * - Desktop: always [RaftNativePasskeyRegistrationResult.Unsupported].
 */
fun interface RaftNativePasskeyRegistration {
    suspend fun create(request: RaftNativePasskeyCreationRequest): RaftNativePasskeyRegistrationResult
}

/** [requestJson]: the server's `options` object verbatim; [options]: its checked fields. */
data class RaftNativePasskeyCreationRequest(
    val requestJson: String,
    val options: SecondFactorPasskeyCreationOptionsDto,
)

sealed interface RaftNativePasskeyRegistrationResult {
    /** [responseJson]: `RegistrationResponseJSON` for `POST /passkeys/registration/verify`'s `response`. */
    data class Success(val responseJson: String) : RaftNativePasskeyRegistrationResult
    /** The person closed the system prompt. */
    data object Cancelled : RaftNativePasskeyRegistrationResult
    /** This device already holds a passkey matching `excludeCredentials` (`InvalidStateError`). */
    data object AlreadyExists : RaftNativePasskeyRegistrationResult
    /** This device or build can't create a passkey for this relying party. */
    data object Unsupported : RaftNativePasskeyRegistrationResult
    /** Anything else; [reason] is a log-safe code. */
    data class Error(val reason: String) : RaftNativePasskeyRegistrationResult
}

/** Whether this platform can create passkeys natively (Android, iOS: true; desktop: false). */
@RaftCoreInternalApi expect fun raftNativePasskeyRegistrationAvailable(): Boolean

/** The platform's port for the current screen (Android: its Activity; iOS: its window). */
@Composable
@RaftCoreInternalApi expect fun rememberRaftNativePasskeyRegistration(): RaftNativePasskeyRegistration
