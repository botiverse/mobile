package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialInterruptedException
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import build.raft.app.raftLogInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@RaftCoreInternalApi actual fun raftNativePasskeyRegistrationAvailable(): Boolean = true

private const val PASSKEY_REG_LOG_TAG = "RaftPasskey"

@Composable
@RaftCoreInternalApi actual fun rememberRaftNativePasskeyRegistration(): RaftNativePasskeyRegistration {
    val activity = LocalContext.current.findRaftRegistrationActivity()
    return remember(activity) { AndroidRaftNativePasskeyRegistration(activity) }
}

private fun Context.findRaftRegistrationActivity(): Activity? {
    var current: Context? = this
    while (current != null) {
        if (current is Activity) return current
        current = (current as? ContextWrapper)?.baseContext
    }
    return null
}

/**
 * Credential Manager's passkey `createCredential`, from [activity] (it hosts the system sheet) on
 * the main thread. Passes the server's `PublicKeyCredentialCreationOptionsJSON` verbatim so
 * `rp.id`, `challenge`, `user`, `excludeCredentials` and `authenticatorSelection` stay authoritative.
 */
private class AndroidRaftNativePasskeyRegistration(private val activity: Activity?) : RaftNativePasskeyRegistration {
    override suspend fun create(request: RaftNativePasskeyCreationRequest): RaftNativePasskeyRegistrationResult {
        val host = activity ?: return RaftNativePasskeyRegistrationResult.Unsupported.also { log("no_activity") }
        return withContext(Dispatchers.Main) {
            val result =
                try {
                    val response =
                        CredentialManager.create(host).createCredential(
                            host,
                            CreatePublicKeyCredentialRequest(request.requestJson),
                        )
                    when (response) {
                        is CreatePublicKeyCredentialResponse ->
                            RaftNativePasskeyRegistrationResult.Success(response.registrationResponseJson)
                        else -> RaftNativePasskeyRegistrationResult.Error("unexpected_credential_type")
                    }
                } catch (_: CreateCredentialCancellationException) {
                    RaftNativePasskeyRegistrationResult.Cancelled
                } catch (_: CreateCredentialProviderConfigurationException) {
                    RaftNativePasskeyRegistrationResult.Unsupported
                } catch (_: CreateCredentialUnsupportedException) {
                    RaftNativePasskeyRegistrationResult.Unsupported
                } catch (_: CreateCredentialInterruptedException) {
                    RaftNativePasskeyRegistrationResult.Error("interrupted")
                } catch (error: CreatePublicKeyCredentialDomException) {
                    when (error.domError) {
                        is NotAllowedError -> RaftNativePasskeyRegistrationResult.Cancelled
                        is InvalidStateError -> RaftNativePasskeyRegistrationResult.AlreadyExists
                        else -> RaftNativePasskeyRegistrationResult.Error("dom:${error.domError.type.substringAfterLast('.')}")
                    }
                } catch (error: CreateCredentialException) {
                    RaftNativePasskeyRegistrationResult.Error(error.type.substringAfterLast('.'))
                }
            log(result.logName)
            result
        }
    }

    private fun log(outcome: String) {
        raftLogInfo(PASSKEY_REG_LOG_TAG, "passkey_registration_native platform=android outcome=$outcome")
    }
}

private val RaftNativePasskeyRegistrationResult.logName: String
    get() =
        when (this) {
            is RaftNativePasskeyRegistrationResult.Success -> "success"
            RaftNativePasskeyRegistrationResult.Cancelled -> "cancelled"
            RaftNativePasskeyRegistrationResult.AlreadyExists -> "already_exists"
            RaftNativePasskeyRegistrationResult.Unsupported -> "unsupported"
            is RaftNativePasskeyRegistrationResult.Error -> "error:$reason"
        }
