package build.raft.app.network

import io.ktor.client.engine.darwin.DarwinHttpRequestException
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import platform.Foundation.NSError
import platform.Foundation.NSURLErrorDomain
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** #proj-mobile:#602: replacing a lane's NSURLSession never cancels a call already running on it. */
class RaftDarwinLaneRefreshIosTest {
    @Test
    fun aRefreshWhileACallIsConnectingNeverCancelsIt() = runBlocking {
        val provider = createPlatformRaftKtorClientProvider()
        val client = provider.client(RaftRequestPriority.Background, RaftKtorCallKind.Idempotent)
        // A non-routable address: the call stays connecting until its own timeout (or fails at once
        // where the simulator has no route). Either outcome is fine; NSURLErrorCancelled is not.
        val call =
            async(start = CoroutineStart.UNDISPATCHED) {
                runCatching {
                    client.get("http://10.255.255.1:81/") {
                        timeout {
                            requestTimeoutMillis = 2_000L
                            socketTimeoutMillis = 2_000L
                        }
                    }
                }.exceptionOrNull()
            }
        delay(300L)
        provider.refreshConnections("test")
        // The next call gets the replacement client, not the closed one.
        val next = provider.client(RaftRequestPriority.Background, RaftKtorCallKind.Idempotent)
        assertTrue(next !== client)

        val failure = withTimeout(10_000L) { call.await() }
        assertFalse(
            failure != null && classifyRaftKtorFailure(failure) == RaftTransportFailureKind.CANCELLED,
            "the refresh cancelled the running call: $failure",
        )
    }

    @Test
    fun onlyNetworkConnectionLostIsALostConnection() {
        fun darwin(code: Long) = DarwinHttpRequestException(NSError.errorWithDomain(NSURLErrorDomain, code, null))
        assertTrue(isRaftDarwinConnectionLost(darwin(-1005L)))
        assertTrue(isRaftDarwinConnectionLost(IllegalStateException("wrapped", darwin(-1005L))))
        assertFalse(isRaftDarwinConnectionLost(darwin(-1001L)))
        assertFalse(isRaftDarwinConnectionLost(darwin(-999L)))
        assertFalse(isRaftDarwinConnectionLost(IllegalStateException("The network connection was lost.")))
    }
}
