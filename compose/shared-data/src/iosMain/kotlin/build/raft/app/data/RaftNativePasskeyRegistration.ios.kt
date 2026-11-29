@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class,
    kotlin.io.encoding.ExperimentalEncodingApi::class,
)

package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.uikit.LocalUIViewController
import build.raft.app.raftLogInfo
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.AuthenticationServices.ASAuthorization
import platform.AuthenticationServices.ASAuthorizationController
import platform.AuthenticationServices.ASAuthorizationControllerDelegateProtocol
import platform.AuthenticationServices.ASAuthorizationControllerPresentationContextProvidingProtocol
import platform.AuthenticationServices.ASAuthorizationPlatformPublicKeyCredentialProvider
import platform.AuthenticationServices.ASAuthorizationPlatformPublicKeyCredentialRegistration
import platform.AuthenticationServices.ASAuthorizationPublicKeyCredentialUserVerificationPreferenceRequired
import platform.AuthenticationServices.ASPresentationAnchor
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.create
import platform.UIKit.UIApplication
import platform.UIKit.UIWindow
import platform.darwin.NSObject
import platform.posix.memcpy

@RaftCoreInternalApi actual fun raftNativePasskeyRegistrationAvailable(): Boolean = true

private const val PASSKEY_REG_LOG_TAG = "RaftPasskey"
private const val AS_AUTHORIZATION_ERROR_DOMAIN = "com.apple.AuthenticationServices.AuthorizationError"
private const val AS_AUTHORIZATION_ERROR_CANCELED = 1001L
private const val AS_AUTHORIZATION_ERROR_NOT_HANDLED = 1003L
private const val AS_AUTHORIZATION_ERROR_FAILED = 1004L
private const val AS_AUTHORIZATION_ERROR_MATCHED_EXCLUDED = 1006L

private val regBase64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
private val regBase64UrlOut = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

@Composable
@RaftCoreInternalApi actual fun rememberRaftNativePasskeyRegistration(): RaftNativePasskeyRegistration {
    val viewController = LocalUIViewController.current
    return remember(viewController) { IosRaftNativePasskeyRegistration { viewController.view.window } }
}

/** Sessions in flight: ASAuthorizationController holds its delegate weakly. Main thread only. */
private val inFlightRegistrations = mutableSetOf<IosPasskeyRegistrationSession>()

private class IosRaftNativePasskeyRegistration(private val window: () -> UIWindow?) : RaftNativePasskeyRegistration {
    override suspend fun create(request: RaftNativePasskeyCreationRequest): RaftNativePasskeyRegistrationResult {
        val options = request.options
        val rpId = options.rp.id
        val userName = options.user.name.ifBlank { options.user.displayName }
        val result =
            if (rpId.isNullOrBlank()) {
                RaftNativePasskeyRegistrationResult.Error("options_without_rp_id")
            } else if (userName.isBlank()) {
                RaftNativePasskeyRegistrationResult.Error("options_without_user_name")
            } else {
                val challenge = options.challenge.decodeRegBase64UrlBytes()
                val userId = options.user.id.decodeRegBase64UrlBytes()
                if (challenge == null || userId == null) {
                    RaftNativePasskeyRegistrationResult.Error("options_not_base64url")
                } else {
                    withContext(Dispatchers.Main) { perform(rpId, challenge, userName, userId) }
                }
            }
        log(
            when (result) {
                is RaftNativePasskeyRegistrationResult.Success -> "success"
                RaftNativePasskeyRegistrationResult.Cancelled -> "cancelled"
                RaftNativePasskeyRegistrationResult.AlreadyExists -> "already_exists"
                RaftNativePasskeyRegistrationResult.Unsupported -> "unsupported"
                is RaftNativePasskeyRegistrationResult.Error -> "error:${result.reason}"
            }
        )
        return result
    }

    private suspend fun perform(
        rpId: String,
        challenge: ByteArray,
        userName: String,
        userId: ByteArray,
    ): RaftNativePasskeyRegistrationResult =
        suspendCancellableCoroutine { continuation ->
            val provider = ASAuthorizationPlatformPublicKeyCredentialProvider(relyingPartyIdentifier = rpId)
            val registrationRequest =
                provider.createCredentialRegistrationRequestWithChallenge(
                    challenge = challenge.toRegNSData(),
                    name = userName,
                    userID = userId.toRegNSData(),
                )
            ASAuthorizationPublicKeyCredentialUserVerificationPreferenceRequired?.let {
                registrationRequest.userVerificationPreference = it
            }
            val controller = ASAuthorizationController(authorizationRequests = listOf(registrationRequest))
            lateinit var session: IosPasskeyRegistrationSession
            session =
                IosPasskeyRegistrationSession(window) { result ->
                    inFlightRegistrations.remove(session)
                    if (continuation.isActive) continuation.resume(result)
                }
            inFlightRegistrations += session
            controller.delegate = session
            controller.presentationContextProvider = session
            controller.performRequests()
        }

    private fun log(outcome: String) {
        raftLogInfo(PASSKEY_REG_LOG_TAG, "passkey_registration_native platform=ios outcome=$outcome")
    }
}

private class IosPasskeyRegistrationSession(
    private val window: () -> UIWindow?,
    private val onDone: (RaftNativePasskeyRegistrationResult) -> Unit,
) : NSObject(), ASAuthorizationControllerDelegateProtocol, ASAuthorizationControllerPresentationContextProvidingProtocol {
    override fun authorizationController(controller: ASAuthorizationController, didCompleteWithAuthorization: ASAuthorization) {
        val credential = didCompleteWithAuthorization.credential as? ASAuthorizationPlatformPublicKeyCredentialRegistration
        onDone(credential?.toRegistrationResult() ?: RaftNativePasskeyRegistrationResult.Error("unexpected_credential_type"))
    }

    override fun authorizationController(controller: ASAuthorizationController, didCompleteWithError: NSError) {
        val code = didCompleteWithError.code
        onDone(
            when {
                didCompleteWithError.domain != AS_AUTHORIZATION_ERROR_DOMAIN -> RaftNativePasskeyRegistrationResult.Error("ns:$code")
                code == AS_AUTHORIZATION_ERROR_CANCELED -> RaftNativePasskeyRegistrationResult.Cancelled
                code == AS_AUTHORIZATION_ERROR_MATCHED_EXCLUDED -> RaftNativePasskeyRegistrationResult.AlreadyExists
                code == AS_AUTHORIZATION_ERROR_NOT_HANDLED || code == AS_AUTHORIZATION_ERROR_FAILED ->
                    RaftNativePasskeyRegistrationResult.Unsupported.also {
                        raftLogInfo(PASSKEY_REG_LOG_TAG, "passkey_registration_native platform=ios as_error=$code")
                    }
                else -> RaftNativePasskeyRegistrationResult.Error("as:$code")
            }
        )
    }

    override fun presentationAnchorForAuthorizationController(controller: ASAuthorizationController): ASPresentationAnchor =
        window() ?: UIApplication.sharedApplication.keyWindow ?: UIWindow()
}

/** The same `RegistrationResponseJSON` the web sends (`PublicKeyCredential.toJSON()`), base64url. */
private fun ASAuthorizationPlatformPublicKeyCredentialRegistration.toRegistrationResult(): RaftNativePasskeyRegistrationResult {
    val id = credentialID.toRegBase64UrlString()
    val clientData = rawClientDataJSON.toRegBase64UrlString()
    val attestation = rawAttestationObject.toRegBase64UrlString()
    if (id == null || clientData == null || attestation == null) {
        return RaftNativePasskeyRegistrationResult.Error("registration_incomplete")
    }
    val registration =
        SecondFactorPasskeyRegistrationDto(
            id = id,
            rawId = id,
            response =
                SecondFactorPasskeyRegistrationResponseDto(
                    clientDataJSON = clientData,
                    attestationObject = attestation,
                ),
            authenticatorAttachment = "platform",
        )
    return RaftNativePasskeyRegistrationResult.Success(encodeSharedPasskeyRegistration(registration))
}

private fun String.decodeRegBase64UrlBytes(): ByteArray? =
    runCatching { regBase64Url.decode(this) }.getOrNull()?.takeIf { it.isNotEmpty() }

private fun NSData?.toRegBase64UrlString(): String? {
    val data = this ?: return null
    val size = data.length.toInt()
    if (size == 0) return null
    val bytes = ByteArray(size)
    bytes.usePinned { pinned -> memcpy(pinned.addressOf(0), data.bytes, data.length) }
    return regBase64UrlOut.encode(bytes)
}

private fun ByteArray.toRegNSData(): NSData =
    usePinned { pinned -> NSData.create(bytes = pinned.addressOf(0), length = size.toULong()) }
