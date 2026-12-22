package build.raft.app

import build.raft.app.thread.ThreadUserFacingErrorLabels
import build.raft.app.thread.ThreadUserFacingErrorReason
import build.raft.app.thread.threadNotSentReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The short reason after "Not sent" under a failed send (#proj-mobile:#733). */
class ThreadNotSentReasonTest {
    private val labels =
        ThreadUserFacingErrorLabels(
            ThreadUserFacingErrorReason.entries.associateWith { reason -> "localized:${reason.name}" }
        )

    private fun reason(errorCode: String?, errorMessage: String?): String? =
        threadNotSentReason(errorCode, errorMessage, labels) { failure -> "short:${failure.name}" }

    private fun nsUrlDump(code: Int, description: String): String =
        "Exception in http request: Error Domain=NSURLErrorDomain Code=$code \"$description\" " +
            "UserInfo={_kCFStreamErrorCodeKey=50, NSUnderlyingError=0x281b2c1e0 {Error Domain=kCFErrorDomainCFNetwork " +
            "Code=$code \"(null)\" UserInfo={_NSURLErrorNWPathKey=unsatisfied (No network route)}}, " +
            "NSErrorFailingURLStringKey=https://api.raft.build/api/messages/channel/abc, " +
            "NSErrorFailingURLKey=https://api.raft.build/api/messages/channel/abc, " +
            "NSLocalizedDescription=$description}"

    @Test
    fun iosNsUrlErrorDumpBecomesShortReason() {
        val cases =
            mapOf(
                -1009 to ThreadSendTransportFailure.Offline,
                -1020 to ThreadSendTransportFailure.Offline,
                -1018 to ThreadSendTransportFailure.Offline,
                -1005 to ThreadSendTransportFailure.ConnectionLost,
                -1001 to ThreadSendTransportFailure.TimedOut,
                -1003 to ThreadSendTransportFailure.ServerUnreachable,
                -1004 to ThreadSendTransportFailure.ServerUnreachable,
                -1006 to ThreadSendTransportFailure.ServerUnreachable,
                -1200 to ThreadSendTransportFailure.SecureConnectionFailed,
                -1202 to ThreadSendTransportFailure.SecureConnectionFailed,
                -2000 to ThreadSendTransportFailure.SecureConnectionFailed,
                -999 to ThreadSendTransportFailure.Cancelled,
                -1011 to ThreadSendTransportFailure.Network,
            )
        for ((code, expected) in cases) {
            val dump = nsUrlDump(code, "The request failed.")
            // As a code-0 response (the executor's `network_<kind>: <text>` body) ...
            assertEquals("short:${expected.name}", reason("http_0", "network_connect: $dump"), "http_0 $code")
            // ... and as the thrown DarwinHttpRequestException's message.
            assertEquals("short:${expected.name}", reason("thread_send_exception", dump), "exception $code")
        }
    }

    @Test
    fun nsUrlErrorTokenFormIsRecognized() {
        assertEquals("short:Offline", reason("http_0", "network_error: NSURLErrorDomain:-1009"))
    }

    @Test
    fun androidAndJvmTransportFailuresBecomeShortReason() {
        val cases =
            listOf(
                "network_dns: Unable to resolve host \"api.raft.build\": No address associated with hostname" to
                    ThreadSendTransportFailure.ServerUnreachable,
                "network_error: java.net.UnknownHostException: api.raft.build" to ThreadSendTransportFailure.ServerUnreachable,
                "network_connect: Failed to connect to api.raft.build/104.18.0.1:443" to
                    ThreadSendTransportFailure.ServerUnreachable,
                "network_connect: java.net.ConnectException: Network is unreachable (ENETUNREACH)" to
                    ThreadSendTransportFailure.Offline,
                "network_timeout: timeout" to ThreadSendTransportFailure.TimedOut,
                "network_error: java.net.SocketTimeoutException: Read timed out" to ThreadSendTransportFailure.TimedOut,
                "network_tls: javax.net.ssl.SSLHandshakeException: Chain validation failed" to
                    ThreadSendTransportFailure.SecureConnectionFailed,
                "network_error: okhttp3.internal.http2.StreamResetException: stream was reset: CANCEL" to
                    ThreadSendTransportFailure.ConnectionLost,
                "network_error: unexpected end of stream on https://api.raft.build/..." to
                    ThreadSendTransportFailure.ConnectionLost,
                "network_cancelled: Canceled" to ThreadSendTransportFailure.Cancelled,
                "network_error: closed" to ThreadSendTransportFailure.Network,
            )
        for ((message, expected) in cases) {
            assertEquals("short:${expected.name}", reason("http_0", message), message)
        }
    }

    @Test
    fun localSendCodesWithoutTextUseShortReason() {
        assertEquals("short:TimedOut", reason("thread_send_timeout", "send request exceeded 30000ms"))
        assertEquals("short:Cancelled", reason("thread_send_cancelled", null))
        assertEquals("short:Network", reason("thread_send_network", "[connection_lost] CURLcode: 56"))
        assertEquals("short:Network", reason("http_0", null))
        assertEquals("short:Network", reason("thread_send_exception", "kotlinx.io.IOException: Socket closed"))
    }

    @Test
    fun unknownLocalExceptionNeverShowsItsText() {
        assertEquals(
            "localized:Generic",
            reason("thread_send_exception", "IllegalStateException: at build.raft.app.Foo.bar(Foo.kt:12)")
        )
    }

    @Test
    fun serverRefusalKeepsItsOwnSentence() {
        assertEquals("对方已不在此服务器中。", reason("recipient_left_server", "对方已不在此服务器中。"))
        assertEquals(
            "You can't post in this channel.",
            reason("http_403", "You can't post in\n  this channel.")
        )
        // A server sentence that merely mentions a connection is still the server's.
        assertEquals(
            "Failed to connect to GitHub. Reconnect it in Settings.",
            reason("integration_unavailable", "Failed to connect to GitHub. Reconnect it in Settings.")
        )
    }

    @Test
    fun serverStackTraceOrHtmlFallsBackToLocalizedLabel() {
        assertEquals(
            "localized:ServerUnavailable",
            reason("http_503", "<!doctype html><html><body>Bad gateway</body></html>")
        )
        assertEquals(
            "localized:Generic",
            reason("internal", "Error: boom\n    at handler (/srv/app.js:1:1)")
        )
    }

    @Test
    fun noCodeNoMessageHasNoReason() {
        assertNull(reason(null, null))
        assertNull(reason("  ", "  "))
    }

    @Test
    fun transportClassifierLeavesServerCodesAlone() {
        assertNull(threadSendTransportFailure("http_502", "network_error: closed"))
        assertNull(threadSendTransportFailure("attachment_not_found", nsUrlDump(-1009, "offline")))
        assertEquals(ThreadSendTransportFailure.Offline, threadSendTransportFailure(null, nsUrlDump(-1009, "offline")))
    }
}
