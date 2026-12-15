@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package build.raft.webcontainer

import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Verifies [WebMediaSilencerIos] against a real `WKWebView` across the 750 ms grace timer.
 *
 * Regression guard for #proj-mobile:#672 (Hands b8b1588b & 34fa6163): on iOS 18.2, passing `null`
 * to `closeAllMediaPresentationsWithCompletionHandler` dereferenced a null block in WebKit's
 * `CallbackAggregator` destructor ~750 ms after parking a prewarmed or closed `WKWebView`.
 */
class WebMediaSilencerIosTest {
    @Test
    fun silenceGraceTimerFiresAndUnsilencesOnOffWindowWebViewWithoutCrashing() {
        val webView = WKWebView(frame = CGRectMake(0.0, 0.0, 320.0, 480.0), configuration = WKWebViewConfiguration())
        val silencer = WebMediaSilencerIos()

        silencer.sync(webView, shouldSilence = true)
        assertTrue(silencer.silenced)

        // Pump the main run loop past WEB_MEDIA_PAUSE_GRACE_MS so the delayed NSTimer fires
        // pauseAllMediaPlaybackWithCompletionHandler + closeAllMediaPresentationsWithCompletionHandler.
        val waitSeconds = (WEB_MEDIA_PAUSE_GRACE_MS + 150L) / 1_000.0
        NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(waitSeconds))
        assertTrue(silencer.silenced)

        silencer.sync(webView, shouldSilence = false)
        assertFalse(silencer.silenced)

        // Re-silencing and resetting before the grace timer fires must cancel cleanly.
        silencer.sync(webView, shouldSilence = true)
        assertTrue(silencer.silenced)
        silencer.reset()
        assertFalse(silencer.silenced)
    }
}
