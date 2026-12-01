package build.raft.app.data

import build.raft.app.model.ServerId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Wire-contract tests for `api/auth/second-factor` management endpoints (`botiverse/slock`
 * `routes/secondFactor.ts`, `services/secondFactor/management.ts`,
 * `services/secondFactor/passkeyManagement.ts`, `services/secondFactor/webauthn.ts`).
 */
class SecondFactorManagementApiTest {
    private val traceId = "0af7651916cd43dd8448eb211c80319c"

    @Test
    fun parsesPasskeysListAndHandles404AndErrors() {
        val body =
            """{"passkeys":[{"id":"pk-1","name":"iCloud Keychain","createdAt":"2026-10-01T12:00:00.000Z","lastUsedAt":"2026-11-28T08:30:00.000Z","synced":true},{"id":"pk-2","name":"Pixel 9 Pro","createdAt":"2026-11-10T09:00:00.000Z","lastUsedAt":null,"synced":false}]}"""
        val list = assertIs<DataResult.Content<List<AccountPasskeySummary>?>>(parseSharedPasskeysListResponse(200, body)).data
        assertEquals(
            listOf(
                AccountPasskeySummary("pk-1", "iCloud Keychain", "2026-10-01T12:00:00.000Z", "2026-11-28T08:30:00.000Z", synced = true),
                AccountPasskeySummary("pk-2", "Pixel 9 Pro", "2026-11-10T09:00:00.000Z", null, synced = false),
            ),
            list,
        )
        assertNull(assertIs<DataResult.Content<List<AccountPasskeySummary>?>>(parseSharedPasskeysListResponse(404, "{}")).data)
        val err = assertIs<DataResult.Error>(parseSharedPasskeysListResponse(500, """{"error":"boom"}""", traceId)).error
        assertEquals(traceId, err.traceId)
        assertEquals("second_factor_passkeys_http_500", err.code)
    }

    @Test
    fun parsesTotpSetupConfirmEnableDisableRegenerateAndReauth() {
        val setup =
            assertIs<SecondFactorManagementResult.Success<SecondFactorTotpSetup>>(
                parseSharedTotpSetupResponse(
                    200,
                    """{"secret":"JBSWY3DPEHPK3PXP","otpauthUri":"otpauth://totp/Raft:artin%40raft.build?secret=JBSWY3DPEHPK3PXP&issuer=Raft"}""",
                )
            ).value
        assertEquals("JBSWY3DPEHPK3PXP", setup.secret)
        assertTrue(setup.otpauthUri.startsWith("otpauth://totp/"))

        val confirmed =
            assertIs<SecondFactorManagementResult.Success<Boolean>>(
                parseSharedTotpConfirmResponse(200, """{"confirmed":true,"enabled":true}""")
            ).value
        assertTrue(confirmed)

        val codes =
            assertIs<SecondFactorManagementResult.Success<List<String>>>(
                parseSharedBackupCodesResponse(200, """{"backupCodes":["abcde-12345","fghij-67890"]}""")
            ).value
        assertEquals(listOf("abcde-12345", "fghij-67890"), codes)

        assertIs<SecondFactorManagementResult.Success<Unit>>(
            parseSharedDisableSecondFactorResponse(200, """{"enabled":false}""")
        )
        assertIs<SecondFactorManagementResult.Success<Unit>>(
            parseSharedPasswordReauthResponse(204, "")
        )
    }

    @Test
    fun parsesPasskeyRegistrationOptionsAndValidatesRegistrationResponseShape() {
        val optionsJson =
            """{"options":{"rp":{"id":"app.raft.build","name":"Raft"},"user":{"id":"dXNlci1oYW5kbGUtMQ","name":"artin@raft.build","displayName":"Artin"},"challenge":"Y2hhbGxlbmdlLXRva2VuLTEyMw","pubKeyCredParams":[{"type":"public-key","alg":-7}],"excludeCredentials":[{"id":"Y3JlZC0x","type":"public-key","transports":["internal"]}],"timeout":300000},"expiresAt":"2026-11-29T23:00:00.000Z"}"""
        val parsed =
            assertIs<SecondFactorManagementResult.Success<SecondFactorPasskeyRegistrationOptions>>(
                parseSharedPasskeyRegistrationOptionsResponse(200, optionsJson)
            ).value
        assertEquals("app.raft.build", parsed.options.rp.id)
        assertEquals("Y2hhbGxlbmdlLXRva2VuLTEyMw", parsed.options.challenge)
        assertEquals("dXNlci1oYW5kbGUtMQ", parsed.options.user.id)
        assertEquals("artin@raft.build", parsed.options.user.name)
        assertEquals(1, parsed.options.excludeCredentials.size)
        assertTrue(parsed.requestJson.contains("\"pubKeyCredParams\""))

        val validRegistration =
            """{"id":"Y3JlZC0y","rawId":"Y3JlZC0y","type":"public-key","response":{"clientDataJSON":"eyJ0eXBlIjoid2ViYXV0aG4uY3JlYXRlIn0","attestationObject":"o2NmbXRkbm9uZQ","transports":["internal","hybrid"]},"authenticatorAttachment":"platform","clientExtensionResults":{}}"""
        val regDto = parseSharedPasskeyRegistrationResponse(validRegistration)
        assertNotNull(regDto)
        assertEquals("Y3JlZC0y", regDto.id)
        assertEquals(listOf("internal", "hybrid"), regDto.response.transports)

        // Rejects mismatched rawId, wrong type, and non-base64url fields (matching server webauthn.ts).
        assertNull(parseSharedPasskeyRegistrationResponse(validRegistration.replace("\"rawId\":\"Y3JlZC0y\"", "\"rawId\":\"b3RoZXI\"")))
        assertNull(parseSharedPasskeyRegistrationResponse(validRegistration.replace("\"public-key\"", "\"other\"")))
        assertNull(parseSharedPasskeyRegistrationResponse(validRegistration.replace("o2NmbXRkbm9uZQ", "not base64url!")))

        // Round-trips iOS encoder output cleanly.
        val encoded = encodeSharedPasskeyRegistration(regDto)
        assertEquals(regDto, parseSharedPasskeyRegistrationResponse(encoded))
    }

    @Test
    fun parsesEveryManagementRefusalCode() {
        assertIs<SecondFactorManagementRefusal.ReauthRequired>(
            parseSharedSecondFactorManagementRefusal(403, """{"error":"Confirm your password","code":"reauth_required"}""", traceId)
        )
        val stepUp =
            assertIs<SecondFactorManagementRefusal.StepUpRequired>(
                parseSharedSecondFactorManagementRefusal(403, """{"error":"Verify","code":"step_up_required","methods":["passkey","totp","backup_code"]}""", traceId)
            )
        assertEquals(listOf("passkey", "totp", "backup_code"), stepUp.methods)
        assertEquals(traceId, stepUp.traceId)

        assertIs<SecondFactorManagementRefusal.CodeInvalid>(
            parseSharedSecondFactorManagementRefusal(400, """{"code":"second_factor_code_invalid"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.BackupCodeUsed>(
            parseSharedSecondFactorManagementRefusal(400, """{"code":"backup_code_used"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.PasswordIncorrect>(
            parseSharedSecondFactorManagementRefusal(400, """{"code":"password_incorrect"}""", traceId)
        )
        val locked =
            assertIs<SecondFactorManagementRefusal.Locked>(
                parseSharedSecondFactorManagementRefusal(429, """{"code":"reauth_locked","lockedUntil":"2026-11-29T23:10:00.000Z"}""", traceId)
            )
        assertTrue(locked.reauth)
        assertNotNull(locked.lockedUntilEpochMillis)

        assertIs<SecondFactorManagementRefusal.AlreadyEnabled>(
            parseSharedSecondFactorManagementRefusal(409, """{"code":"second_factor_already_enabled"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.NotEnabled>(
            parseSharedSecondFactorManagementRefusal(409, """{"code":"second_factor_not_enabled"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.LastFactor>(
            parseSharedSecondFactorManagementRefusal(409, """{"code":"last_factor"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.PasskeyNotFound>(
            parseSharedSecondFactorManagementRefusal(404, """{"code":"passkey_not_found"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.PasskeyInvalid>(
            parseSharedSecondFactorManagementRefusal(400, """{"code":"passkey_invalid"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.PasskeyAlreadyRegistered>(
            parseSharedSecondFactorManagementRefusal(409, """{"code":"passkey_already_registered"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.ChallengeExpired>(
            parseSharedSecondFactorManagementRefusal(410, """{"code":"challenge_expired"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.PasskeysUnavailable>(
            parseSharedSecondFactorManagementRefusal(503, """{"code":"passkeys_unavailable"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.InvalidRequest>(
            parseSharedSecondFactorManagementRefusal(400, """{"code":"invalid_request"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.EmailVerificationRequired>(
            parseSharedSecondFactorManagementRefusal(403, """{"code":"email_verification_required"}""", traceId)
        )
        assertIs<SecondFactorManagementRefusal.SessionFamilyRequired>(
            parseSharedSecondFactorManagementRefusal(403, """{"code":"session_family_required"}""", traceId)
        )
    }

    @Test
    fun networkDataSourceCallsExactHttpMethodsPathsAndBodies() = runTest {
        data class RecordedCall(val method: String, val path: String, val body: String?)
        val calls = mutableListOf<RecordedCall>()
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    calls += RecordedCall(method, path, bodyText)
                    return when {
                        method == "PATCH" && path.startsWith("auth/second-factor/passkeys/") ->
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"passkey":{"id":"pk/1","name":"Work Mac","createdAt":"2026-10-01T00:00:00.000Z","lastUsedAt":null,"synced":true}}""",
                            )
                        method == "DELETE" && path.startsWith("auth/second-factor/passkeys/") ->
                            HomeNetworkResponse(code = 200, bodyText = """{"removed":true}""")
                        method == "POST" && path == "auth/second-factor/reauth/password" ->
                            HomeNetworkResponse(code = 204, bodyText = "")
                        method == "POST" && path == "auth/second-factor/totp/confirm" ->
                            HomeNetworkResponse(code = 200, bodyText = """{"confirmed":true,"enabled":true}""")
                        else -> HomeNetworkResponse(code = 200, bodyText = "{}")
                    }
                }
            }
        val ds = NetworkAccountLoginSecurityDataSource(network)
        assertIs<SecondFactorManagementResult.Success<Unit>>(ds.reauthenticateWithPassword("s3cret"))
        assertIs<SecondFactorManagementResult.Success<Boolean>>(ds.confirmTotp("123456"))
        assertIs<SecondFactorManagementResult.Success<AccountPasskeySummary>>(ds.renamePasskey("pk/1", "Work Mac"))
        assertIs<SecondFactorManagementResult.Success<Unit>>(ds.removePasskey("pk/1", SecondFactorStepUpAnswer.AuthenticatorCode("654321")))
        assertIs<SecondFactorManagementResult.Success<Unit>>(ds.removePasskey("pk-2", answer = null, signOutAll = true))

        assertEquals(
            listOf(
                RecordedCall("POST", "auth/second-factor/reauth/password", """{"password":"s3cret"}"""),
                RecordedCall("POST", "auth/second-factor/totp/confirm", """{"code":"123456"}"""),
                RecordedCall("PATCH", "auth/second-factor/passkeys/pk%2F1", """{"name":"Work Mac"}"""),
                RecordedCall("DELETE", "auth/second-factor/passkeys/pk%2F1", """{"code":"654321","signOutAll":false}"""),
                RecordedCall("DELETE", "auth/second-factor/passkeys/pk-2", """{"signOutAll":true}"""),
            ),
            calls,
        )
    }
}
