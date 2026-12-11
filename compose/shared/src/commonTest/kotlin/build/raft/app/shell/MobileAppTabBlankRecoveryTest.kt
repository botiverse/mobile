package build.raft.app.shell

import build.raft.app.RaftWebViewLoadLogEntry
import build.raft.app.RaftWebViewLoadPhase
import build.raft.app.RaftWebViewLoadWatchdog
import build.raft.app.RaftWebViewNavigationState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A top-level App tab whose page stays blank (Notes on Huawei WebView 114, ticket a2d74b95: a
 * render-blocking stylesheet that never answers) shows a loading spinner until the page shows
 * content, then the load error view with Retry instead of a blank screen. A page that renders
 * late, shows content while a request still holds its load open, or sits behind another tab is
 * never flagged.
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
            probeUntilContent = true,
            awaitLoadStart = retry > 0,
            stallShowsError = ::appShellMobileAppTabShowsBlankError,
            clock = { now },
            logger = { logs += it },
        )

    private fun RaftWebViewLoadWatchdog.showsSpinner(hasShownContent: Boolean = false): Boolean =
        appShellMobileAppTabShowsLoadingPlaceholder(
            loadState = state,
            hasShownContent = hasShownContent,
            hasLoadError = false,
            isSignInResolving = false,
            hasDeclinedSignIn = false,
        )

    private fun RaftWebViewLoadWatchdog.runOutOfTime() {
        now = state.startedAtMs + AppShellMobileAppTabBlankTimeoutMs
        onDeadline(state.attempt)
    }

    @Test
    fun aPageHeldBlankWhileStillLoadingShowsTheSpinnerThenTheErrorWithRetry() {
        val dog = appTabWatchdog()
        assertEquals("webview_load_started reason=open attempt=1 retry=0 page=mobile_app_tab host=notes.example.com", logs.single().message)
        assertTrue(dog.state.probing)
        assertTrue(dog.showsSpinner())

        // The document committed and progress passed 25 %, but a stylesheet request never answers:
        // nothing is drawn and the load never finishes.
        now += 3_000
        dog.onContentProbe(false)
        assertTrue(dog.showsSpinner())
        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))
        assertEquals(AppShellMobileAppTabBlankTimeoutMs - 3_000, dog.remainingMs())

        dog.runOutOfTime()
        assertTrue(appShellMobileAppTabShowsBlankError(dog.state))
        assertTrue(dog.stalledErrorShown)
        assertFalse(dog.showsSpinner())
        assertTrue(logs.last().warn)
        assertTrue("finished=false blank=true" in logs.last().message)
    }

    @Test
    fun aPageThatFinishedButStaysBlankShowsTheErrorWhenItsTimeRunsOut() {
        val dog = appTabWatchdog()
        dog.onLoadFinished()
        dog.onContentProbe(false)
        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))

        dog.runOutOfTime()
        assertTrue(appShellMobileAppTabShowsBlankError(dog.state))
        assertTrue("finished=true blank=true" in logs.last().message)
    }

    @Test
    fun contentWhileARequestStillHoldsTheLoadOpenIsReadyAndNeverCovered() {
        val dog = appTabWatchdog()
        now += 2_000
        dog.onContentProbe(true)
        assertEquals(RaftWebViewLoadPhase.Ready, dog.state.phase)
        assertFalse(dog.showsSpinner())

        dog.runOutOfTime()
        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))
        assertFalse(dog.stalledErrorShown)
    }

    @Test
    fun anAppThatRendersLateIsNeverFlaggedAndContentAfterTheErrorClearsIt() {
        val late = appTabWatchdog()
        late.onLoadFinished()
        late.onContentProbe(false)
        now += 15_000
        late.onContentProbe(true)
        late.runOutOfTime()
        assertFalse(appShellMobileAppTabShowsBlankError(late.state))

        val veryLate = appTabWatchdog()
        veryLate.onContentProbe(false)
        veryLate.runOutOfTime()
        assertTrue(appShellMobileAppTabShowsBlankError(veryLate.state))
        // The stylesheet request finally fails and the page draws: the error goes away.
        assertTrue(veryLate.state.probing)
        veryLate.onContentProbe(true)
        assertEquals(RaftWebViewLoadPhase.Ready, veryLate.state.phase)
        assertFalse(appShellMobileAppTabShowsBlankError(veryLate.state))
    }

    @Test
    fun noProbeAnswerIsNeverAnError() {
        val dog = appTabWatchdog()
        dog.runOutOfTime()
        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))
    }

    @Test
    fun timeBehindAnotherTabDoesNotCount() {
        val dog = appTabWatchdog()
        dog.onContentProbe(false)
        // The user switches to a built-in tab: the App tab's WebView stays alive but hidden.
        dog.onBackgrounded()
        assertFalse(dog.state.probing)
        now += 60_000
        dog.onDeadline(dog.state.attempt)
        assertFalse(appShellMobileAppTabShowsBlankError(dog.state))

        dog.onForegrounded()
        assertEquals(AppShellMobileAppTabBlankTimeoutMs, dog.remainingMs())
    }

    @Test
    fun aReloadNeverCountsTheOldPagesContentAsTheNewLoads() {
        // Reload from a page that showed content: until the reload reports loading, the WebView
        // still answers for the old document.
        val reload = appTabWatchdog(retry = 1)
        reload.onContentProbe(true)
        assertEquals(RaftWebViewLoadPhase.Loading, reload.state.phase)

        reload.onNavigationState(RaftWebViewNavigationState(isLoading = true, progress = 10))
        reload.onContentProbe(false)
        reload.runOutOfTime()
        assertTrue(appShellMobileAppTabShowsBlankError(reload.state))
    }

    @Test
    fun theSpinnerIsForTheFirstLoadOnly() {
        val dog = appTabWatchdog()
        assertTrue(dog.showsSpinner())
        assertFalse(dog.showsSpinner(hasShownContent = true))
    }

    @Test
    fun retryStartsAFreshAttemptWithTheSpinnerAndWithoutTheError() {
        val blank = appTabWatchdog()
        blank.onContentProbe(false)
        blank.runOutOfTime()
        assertTrue(appShellMobileAppTabShowsBlankError(blank.state))

        val retried = appTabWatchdog(retry = 1)
        assertFalse(appShellMobileAppTabShowsBlankError(retried.state))
        assertTrue(retried.showsSpinner())
        assertTrue(logs.last().message.startsWith("webview_load_started reason=retry attempt=1 retry=1 "))
        retried.onNavigationState(RaftWebViewNavigationState(isLoading = true, progress = 10))
        retried.onContentProbe(true)
        assertFalse(appShellMobileAppTabShowsBlankError(retried.state))
        assertFalse(retried.showsSpinner())
    }
}
