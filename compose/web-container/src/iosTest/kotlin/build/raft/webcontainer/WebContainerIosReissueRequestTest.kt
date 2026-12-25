package build.raft.webcontainer

import platform.Foundation.NSURL
import platform.Foundation.valueForHTTPHeaderField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebContainerIosReissueRequestTest {
    @Test
    fun shouldSuppressObservedCancelledUrlBeforeAndAfterDidFailUntilNextNavigation() {
        val authorizeUrl =
            "https://api-aws-staging.botiverse.dev/api/oauth/authorize?client_id=vault-staging-rehearsal&redirect_uri=https%3A%2F%2Fvault-app-staging.botiverse.workers.dev%2Fcallback"
        val appUrl = "https://vault-app-staging.botiverse.workers.dev/key-requests?request=1"

        // Before didFail: both hostCancelledUrl and suppressedCancelledUrl match.
        assertTrue(
            shouldSuppressIosHostCancelledObservedUrl(
                observedUrl = authorizeUrl,
                hostCancelledUrl = authorizeUrl,
                suppressedCancelledUrl = authorizeUrl,
            ),
        )
        // After didFail clears hostCancelledUrl, suppressedCancelledUrl keeps post-cancel KVO suppressed.
        assertTrue(
            shouldSuppressIosHostCancelledObservedUrl(
                observedUrl = authorizeUrl,
                hostCancelledUrl = null,
                suppressedCancelledUrl = authorizeUrl,
            ),
        )
        // Unrelated app URLs and empty/null URLs are never suppressed.
        assertFalse(
            shouldSuppressIosHostCancelledObservedUrl(
                observedUrl = appUrl,
                hostCancelledUrl = null,
                suppressedCancelledUrl = authorizeUrl,
            ),
        )
        assertFalse(
            shouldSuppressIosHostCancelledObservedUrl(
                observedUrl = null,
                hostCancelledUrl = authorizeUrl,
                suppressedCancelledUrl = authorizeUrl,
            ),
        )
        // Once the next real navigation clears suppressedCancelledUrl, nothing is suppressed.
        assertFalse(
            shouldSuppressIosHostCancelledObservedUrl(
                observedUrl = authorizeUrl,
                hostCancelledUrl = null,
                suppressedCancelledUrl = null,
            ),
        )
    }

    @Test
    fun reissueWithHeaderPreservesSanitizedRefererWithoutFabricating() {
        val url = NSURL.URLWithString("https://stamp.build/auth-check")!!

        val withReferer =
            buildWebContainerIosRequest(
                url = url,
                cacheEnabled = true,
                header = "Raft-Host" to "ios",
                referer = "https://stamp.build/sign-in",
            )
        assertEquals("ios", withReferer.valueForHTTPHeaderField("Raft-Host"))
        assertEquals("https://stamp.build/sign-in", withReferer.valueForHTTPHeaderField("Referer"))

        val withoutReferer =
            buildWebContainerIosRequest(
                url = url,
                cacheEnabled = false,
                header = "Raft-Host" to "ios",
                referer = null,
            )
        assertEquals("ios", withoutReferer.valueForHTTPHeaderField("Raft-Host"))
        assertNull(withoutReferer.valueForHTTPHeaderField("Referer"))

        val rejectedCrLf =
            buildWebContainerIosRequest(
                url = url,
                cacheEnabled = true,
                header = "Raft-Host" to "ios",
                referer = "https://stamp.build/\r\nX-Injected: 1",
            )
        assertEquals("ios", rejectedCrLf.valueForHTTPHeaderField("Raft-Host"))
        assertNull(rejectedCrLf.valueForHTTPHeaderField("Referer"))

        val strippedCrossOrigin =
            buildWebContainerIosRequest(
                url = NSURL.URLWithString("https://other.example/step")!!,
                cacheEnabled = true,
                header = null,
                referer = null,
            )
        assertNull(strippedCrossOrigin.valueForHTTPHeaderField("Raft-Host"))
        assertNull(strippedCrossOrigin.valueForHTTPHeaderField("Referer"))
    }
}
