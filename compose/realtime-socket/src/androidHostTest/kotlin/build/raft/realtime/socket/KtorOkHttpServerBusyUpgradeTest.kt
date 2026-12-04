package build.raft.realtime.socket

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * Verifies the real OkHttp [createRaftRealtimeHttpClient] + [KtorRaftWebSocketConnector] extracts
 * `503` + `Slock-Reason: server_busy` + `Retry-After` from the raw HTTP upgrade refusal written by
 * `botiverse/slock` (`packages/server/src/socket/index.ts` `refuseHandshake`).
 */
class KtorOkHttpServerBusyUpgradeTest {
    @Test
    fun okHttpConnectorExtracts503ServerBusyAndRetryAfterHeaders() {
        val serverSocket = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        val port = serverSocket.localPort
        val serverThread =
            thread(name = "test-503-server-busy") {
                runCatching {
                    serverSocket.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val rawResponse =
                            "HTTP/1.1 503 Service Unavailable\r\n" +
                                "Slock-Reason: server_busy\r\n" +
                                "Retry-After: 5\r\n" +
                                "Connection: close\r\n" +
                                "Content-Length: 0\r\n\r\n"
                        socket.getOutputStream().write(rawResponse.toByteArray(Charsets.US_ASCII))
                        socket.getOutputStream().flush()
                    }
                }
            }
        val http = createRaftRealtimeHttpClient()
        try {
            val connector = KtorRaftWebSocketConnector(http)
            val failure =
                runCatching {
                    runBlocking {
                        connector.connect("ws://127.0.0.1:$port/socket.io/?EIO=4&transport=websocket", emptyMap())
                    }
                }.exceptionOrNull()
            assertNotNull(failure, "503 upgrade refusal must fail connect")
            val rejection = failure.findWebSocketUpgradeRejection()
            assertNotNull(rejection, "Expected RaftWebSocketUpgradeRejectedException in cause chain, got $failure")
            assertEquals(503, rejection.statusCode)
            assertEquals("server_busy", rejection.slockReason)
            assertTrue(rejection.isServerBusy)
            assertEquals(5_000L, rejection.retryAfterMillis)
        } finally {
            http.close()
            runCatching { serverSocket.close() }
            serverThread.join(2_000L)
        }
    }
}
