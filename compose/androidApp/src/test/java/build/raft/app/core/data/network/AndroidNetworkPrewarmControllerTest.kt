@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.core.data.network

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.KeyValueAuthSessionStore
import build.raft.app.data.RaftAccessTokenClock
import build.raft.app.data.SharedRaftNetworkClient
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.network.HEADER_AUTHORIZATION
import build.raft.app.network.HEADER_SERVER_ID
import build.raft.app.network.MultipartFile
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftRequestPriority
import build.raft.app.network.RaftWireTransferProgress
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test for Android foreground prewarm `/api/auth/me` 401 rate (`#raft-feature-flag:#53`):
 * `AndroidNetworkPrewarmController` previously sent a raw `requestRawAbsoluteUrl` with the stored
 * access token from MMKV, bypassing proactive JWT refresh and producing guaranteed 401s on every
 * foreground resume after access-token expiry.
 */
class AndroidNetworkPrewarmControllerTest {
    private val nowMs = 1_800_000_000_000L

    @Test
    fun foregroundPrewarmProactivelyRefreshesExpiredJwtBeforeCallingAuthMe() = runBlocking {
        val expiredJwt = testJwt(iatSec = (nowMs / 1_000L) - 1_200L, expSec = (nowMs / 1_000L) - 300L)
        val freshJwt = testJwt(iatSec = nowMs / 1_000L, expSec = (nowMs / 1_000L) + 900L)
        val sessionStore = KeyValueAuthSessionStore(InMemoryRaftKeyValueStore()).apply {
            saveSession(
                StoredAuthSession(
                    accessToken = expiredJwt,
                    refreshToken = "refresh-android-prewarm-1",
                    user = StoredAuthUser(id = "user-1", email = "artin@raft.build", displayName = "Artin"),
                    selectedServerId = "server-1",
                )
            )
        }
        val calls = mutableListOf<Triple<String, String?, String?>>()
        val executor =
            object : RaftHttpExecutor {
                override suspend fun execute(
                    priority: RaftRequestPriority,
                    url: String,
                    method: String,
                    headers: Map<String, String>,
                    bodyText: String?,
                    jsonBody: Boolean,
                ): RaftHttpExecutorResponse {
                    calls += Triple(url, headers[HEADER_AUTHORIZATION], headers[HEADER_SERVER_ID])
                    return when {
                        url.endsWith("/auth/refresh") ->
                            RaftHttpExecutorResponse(
                                code = 200,
                                bodyText = """{"accessToken":"$freshJwt","refreshToken":"refresh-android-prewarm-2"}""",
                                errorBodyText = null,
                            )
                        url.endsWith("/auth/me") -> {
                            assertEquals("Bearer $freshJwt", headers[HEADER_AUTHORIZATION])
                            assertEquals("server-1", headers[HEADER_SERVER_ID])
                            RaftHttpExecutorResponse(
                                code = 200,
                                bodyText = """{"id":"user-1","email":"artin@raft.build","displayName":"Artin"}""",
                                errorBodyText = null,
                            )
                        }
                        else -> error("unexpected request url=$url")
                    }
                }

                override suspend fun executeMultipart(
                    priority: RaftRequestPriority,
                    url: String,
                    fields: Map<String, String>,
                    files: List<MultipartFile>,
                    headers: Map<String, String>,
                    onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
                ): RaftHttpExecutorResponse = error("unexpected multipart url=$url")
            }
        val client =
            SharedRaftNetworkClient(
                sessionStore = sessionStore,
                baseUrl = "https://api.raft.test/api",
                executor = executor,
                accessTokenClock = RaftAccessTokenClock(),
                nowMillis = { nowMs },
            )

        val response = AndroidNetworkPrewarmController.executeForegroundPrewarm(client, serverId = "server-1")

        assertTrue(
            "expected successful prewarm, got code=${response.code} error=${response.errorBodyText} calls=$calls",
            response.isSuccessful,
        )
        assertEquals(200, response.code)
        assertEquals(freshJwt, sessionStore.readSession()?.accessToken)
        assertEquals(
            listOf(
                Triple("https://api.raft.test/api/auth/refresh", null, null),
                Triple("https://api.raft.test/api/auth/me", "Bearer $freshJwt", "server-1"),
            ),
            calls,
        )
    }

    private fun testJwt(iatSec: Long, expSec: Long): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val header = encoder.encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray(StandardCharsets.UTF_8))
        val payload = encoder.encodeToString("""{"sub":"user-1","iat":$iatSec,"exp":$expSec}""".toByteArray(StandardCharsets.UTF_8))
        return "$header.$payload.sig"
    }
}
