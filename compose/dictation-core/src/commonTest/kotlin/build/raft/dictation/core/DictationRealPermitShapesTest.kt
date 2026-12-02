package build.raft.dictation.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/*
 * The URL, token and session id shapes that staging and production permits really carry must pass the
 * stricter checks (D8, D9, D10, D13). Where they come from:
 *
 * - Production Raft server env (botiverse/slock-deployment-secrets aws-prod/terraform.tfvars):
 *   HOLT_LIVE_URL=https://live.holt.botiverse.build, HOLT_LIVE_ACCEL_STREAM_URL=wss://live-accel.holt.botiverse.build/v1/stream,
 *   HOLT_LIVE_URL_HK=https://live-hk-a.botiverse.build.
 * - Staging Raft server env (aws-staging/terraform.tfvars): HOLT_LIVE_URL=https://live-dev.holt.botiverse.build only.
 * - holt-live POST /v1/permits (botiverse-play/holt-live apps/holt-live/src/index.ts): url = the node's
 *   HOLT_EDGE_STREAM_URL, else the flag live.permits.stream_url, else wss://live.holt.botiverse.build/v1/stream
 *   (production's; holt-live-dev sets its own public wss://…/v1/stream, README). `mode: "http"` permits get
 *   dictateUrlFromStreamUrl(...): same host, `/v1/stream` -> `/v1/dictate`, query and fragment cleared.
 * - Raft server routing (botiverse/slock packages/server/src/services/voiceDictationAccelRouting.ts): accel
 *   replaces url with HOLT_LIVE_ACCEL_STREAM_URL (http: derived to https://…/v1/dictate) and puts holt-live's
 *   url in fallbackUrl; HK edge returns the HK node's url unchanged.
 * - jti: holt-live newPermitJti(), 16 random bytes base64url = 22 characters (JTI_RE ^[A-Za-z0-9_-]{16,32}$).
 */
class DictationRealPermitShapesTest {
    private val productionStreamUrls =
        listOf(
            "wss://live.holt.botiverse.build/v1/stream", // direct (also the accel route's fallbackUrl)
            "wss://live-accel.holt.botiverse.build/v1/stream", // accel
            "wss://live-hk-a.botiverse.build/v1/stream", // HK edge node
        )
    private val stagingStreamUrls = listOf("wss://live-dev.holt.botiverse.build/v1/stream")

    private val productionDictateUrls =
        listOf(
            "https://live.holt.botiverse.build/v1/dictate", // direct (also the accel route's fallbackUrl)
            "https://live-accel.holt.botiverse.build/v1/dictate", // accel, derived from the stream URL
            "https://live-hk-a.botiverse.build/v1/dictate", // HK edge node
        )
    private val stagingDictateUrls = listOf("https://live-dev.holt.botiverse.build/v1/dictate")

    @Test
    fun realStreamUrlsPass() {
        for (url in productionStreamUrls + stagingStreamUrls) {
            assertTrue(isValidDictationStreamUrl(url), url)
            assertTrue(isValidDictationWssUrl(url), "$url as fallbackUrl")
            // What the client dials: the trace context appended as a query.
            assertTrue(isValidDictationStreamUrl("$url?tp=00-0123456789abcdef0123456789abcdef-0123456789abcdef-01"), "$url?tp=")
        }
    }

    @Test
    fun realDictateUrlsPass() {
        for (url in productionDictateUrls + stagingDictateUrls) {
            assertTrue(isValidDictationHttpUrl(url), url)
        }
    }

    @Test
    fun realPermitTokensAndSessionIdsPass() {
        // hv2.<kid>.<base64url claims>.<base64url Ed25519 signature>
        val permit =
            "hv2.k1.eyJ2IjoyLCJqdGkiOiJRazN4OV9hWi0wcEw3bU5jVmIyd0VlIiwicHJqIjoicmFmdCJ9." +
                "4mQe1y7Zp0Vn-_kXb2Hc9sLrT6uJwA3fGd8iOlP5aNqEoRtYxUzMvBhCjKgSnD1F"
        assertTrue(isValidDictationPermitToken(permit))
        for (jti in listOf("Qk3x9_aZ-0pL7mNcVb2wEe", "AAAAAAAAAAAAAAAAAAAAAA", "_-_-_-_-_-_-_-_-_-_-_-")) {
            assertEquals(jti, normalizeDictationSessionId(jti))
            assertEquals(
                jti,
                dictationHttpFallbackSupersedesSession(DictationFallbackReason.MidStreamDrop, DictationFallbackReason.MidStreamDrop, jti),
            )
        }
    }

    @Test
    fun theAppsNeverAcceptPlaintextUrls() {
        // The apps call the checks with allowInsecureLocalhost = false.
        assertFalse(isValidDictationStreamUrl("ws://localhost:8787/v1/stream"))
        assertFalse(isValidDictationHttpUrl("http://localhost:8787/v1/dictate"))
        assertFalse(isValidDictationStreamUrl("ws://live.holt.botiverse.build/v1/stream", allowInsecureLocalhost = true))
        assertFalse(isValidDictationHttpUrl("http://live.holt.botiverse.build/v1/dictate", allowInsecureLocalhost = true))
    }
}
