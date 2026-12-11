package build.raft.app.shell

import build.raft.app.RaftWebViewLoadLogEntry
import build.raft.app.RaftWebViewLoadWatchdog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A top-level App tab whose page loads but stays blank (Notes on Huawei WebView 114, ticket
 * a2d74b95) gets the load error view with Retry instead of a blank screen, and a page that only
 * renders late, loads slowly or sits behind another tab is never flagged.
 */
class MobileAppTabBlankRecoveryTest {
    private var now = 1_000L
    private val logs = mutableListOf<RaftWebViewLoadLogEntry>()

    private fun appTabWatchdog(retry: Int = 0) =
        RaftWebViewLoadWatchdog(
            page = AppShellMobileAppTabDiagnosticsSurface,
            url = "https://notes.example.com/app?session=SECRET",
            retry = retry,
            stallTimeoutMs = AppShellMobileAppTabBlankTimeoutMs,
            stallShowsError = ::appShellMobileAppTabShowsBlankError,
            clock = { now },
            logger = { logs += it },
        )

    @Test
    fun aPageThatFinishedButStaysBlankShowsTheErrorOnlyWhenItsTimeRunsOut() {
        val dog = appTabWatchdog()
        assertEquals("webview_load_started reason=open attempt=1 retry=0 page=mobile_app_tab host=notes.example.com", logs.single().message)

        now += 3_000
        dog.onLoadFinished()
        dog.onContentProbe(false)
        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))

        // Still blank well past the web container's own 1.5 s probe: not yet an error, time is left.
        now += 10_000
        dog.onContentProbe(false)
        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))
        assertEquals(AppShellMobileAppTabBlankTimeoutMs - 13_000, dog.remainingMs())

        now = 1_000L + AppShellMobileAppTabBlankTimeoutMs
        dog.onContentProbe(false)
        dog.onDeadline(dog.state.attempt)
        assertTrue(appShellMobileAppTabShowsBlankError(dog.state))
        assertTrue(dog.stalledErrorShown)
        assertTrue(logs.last().warn)
        assertTrue(logs.last().message.startsWith("webview_load_stalled "))
        assertTrue("finished=true blank=true" in logs.last().message)
    }

    @Test
    fun anAppThatRendersLateIsNeverFlagged() {
        val dog = appTabWatchdog()
        dog.onLoadFinished()
        dog.onContentProbe(false)

        now += 15_000
        dog.onContentProbe(true)

        now += AppShellMobileAppTabBlankTimeoutMs
        dog.onDeadline(dog.state.attempt)
        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))
    }

    @Test
    fun aPageStillLoadingWhenTheTimeRunsOutKeepsItsLoadingBar() {
        val dog = appTabWatchdog()
        now += AppShellMobileAppTabBlankTimeoutMs
        dog.onDeadline(dog.state.attempt)

        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))
        assertFalse(dog.stalledErrorShown)
    }

    @Test
    fun timeBehindAnotherTabDoesNotCount() {
        val dog = appTabWatchdog()
        dog.onLoadFinished()
        dog.onContentProbe(false)
        // The user switches to a built-in tab: the App tab's WebView stays alive but hidden.
        dog.onBackgrounded()
        now += 60_000
        dog.onDeadline(dog.state.attempt)
        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))

        dog.onForegrounded()
        assertEquals(AppShellMobileAppTabBlankTimeoutMs, dog.remainingMs())
    }

    @Test
    fun retryStartsAFreshAttemptWithoutTheError() {
        val blank = appTabWatchdog()
        blank.onLoadFinished()
        blank.onContentProbe(false)
        now += AppShellMobileAppTabBlankTimeoutMs
        blank.onDeadline(blank.state.attempt)
        assertTrue(appShellMobileAppTabShowsBlankError(blank.state))

        val retried = appTabWatchdog(retry = 1)
        assertFalse(appShellMobileAppTabShowsBlankError(retried.state))
        assertTrue(logs.last().message.startsWith("webview_load_started reason=retry attempt=1 retry=1 "))
        retried.onLoadFinished()
        retried.onContentProbe(true)
        assertFalse(appShellMobileAppTabShowsBlankError(retried.state))
    }
}
