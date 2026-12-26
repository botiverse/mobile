package build.raft.app

import build.raft.webcontainer.WEB_BEFORE_UNLOAD_TIMEOUT_MS
import build.raft.webcontainer.WebBeforeUnloadCheck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class RaftMobileWebPanelBeforeUnloadTest {
    @Test
    fun canCheckGateRequiresVisibleAttachedCommittedHealthyPanel() {
        assertTrue(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = false,
                pageVisible = true,
                hasLaunchUrl = true,
                webViewAttachReady = true,
                hasCommittedDocument = true,
                hasVisualCommit = false,
                hasLoadError = false,
                hasDeclinedSignIn = false,
                isSignInResolving = false,
            ),
        )
        assertTrue(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = false,
                pageVisible = true,
                hasLaunchUrl = true,
                webViewAttachReady = true,
                hasCommittedDocument = false,
                hasVisualCommit = true,
                hasLoadError = false,
                hasDeclinedSignIn = false,
                isSignInResolving = false,
            ),
        )
        assertFalse(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = true,
                pageVisible = true,
                hasLaunchUrl = true,
                webViewAttachReady = true,
                hasCommittedDocument = true,
                hasVisualCommit = true,
                hasLoadError = false,
                hasDeclinedSignIn = false,
                isSignInResolving = false,
            ),
        )
        assertFalse(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = false,
                pageVisible = false,
                hasLaunchUrl = true,
                webViewAttachReady = true,
                hasCommittedDocument = true,
                hasVisualCommit = true,
                hasLoadError = false,
                hasDeclinedSignIn = false,
                isSignInResolving = false,
            ),
        )
        assertFalse(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = false,
                pageVisible = true,
                hasLaunchUrl = false,
                webViewAttachReady = true,
                hasCommittedDocument = true,
                hasVisualCommit = true,
                hasLoadError = false,
                hasDeclinedSignIn = false,
                isSignInResolving = false,
            ),
        )
        assertFalse(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = false,
                pageVisible = true,
                hasLaunchUrl = true,
                webViewAttachReady = false,
                hasCommittedDocument = true,
                hasVisualCommit = true,
                hasLoadError = false,
                hasDeclinedSignIn = false,
                isSignInResolving = false,
            ),
        )
        assertFalse(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = false,
                pageVisible = true,
                hasLaunchUrl = true,
                webViewAttachReady = true,
                hasCommittedDocument = false,
                hasVisualCommit = false,
                hasLoadError = false,
                hasDeclinedSignIn = false,
                isSignInResolving = false,
            ),
        )
        assertFalse(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = false,
                pageVisible = true,
                hasLaunchUrl = true,
                webViewAttachReady = true,
                hasCommittedDocument = true,
                hasVisualCommit = true,
                hasLoadError = true,
                hasDeclinedSignIn = false,
                isSignInResolving = false,
            ),
        )
        assertFalse(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = false,
                pageVisible = true,
                hasLaunchUrl = true,
                webViewAttachReady = true,
                hasCommittedDocument = true,
                hasVisualCommit = true,
                hasLoadError = false,
                hasDeclinedSignIn = true,
                isSignInResolving = false,
            ),
        )
        assertFalse(
            canCheckRaftMobileWebPanelBeforeUnload(
                closing = false,
                pageVisible = true,
                hasLaunchUrl = true,
                webViewAttachReady = true,
                hasCommittedDocument = true,
                hasVisualCommit = true,
                hasLoadError = false,
                hasDeclinedSignIn = false,
                isSignInResolving = true,
            ),
        )
    }

    @Test
    fun cannotCheckOrUnboundOrThrowingDispatchFailsOpenImmediatelyWithoutWaiting() = runTest {
        var dispatches = 0
        var closes = 0

        val skipCheck =
            RaftMobileWebPanelBeforeUnloadCoordinator(
                scope = this,
                dispatchCheck = {
                    dispatches += 1
                    true
                },
                onCloseConfirmed = { closes += 1 },
            )
        skipCheck.requestClose(canCheck = false)
        assertEquals(0, dispatches)
        assertEquals(1, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, skipCheck.phase)

        val unbound =
            RaftMobileWebPanelBeforeUnloadCoordinator(
                scope = this,
                dispatchCheck = {
                    dispatches += 1
                    false
                },
                onCloseConfirmed = { closes += 1 },
            )
        unbound.requestClose(canCheck = true)
        assertEquals(1, dispatches)
        assertEquals(2, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, unbound.phase)

        val throwing =
            RaftMobileWebPanelBeforeUnloadCoordinator(
                scope = this,
                dispatchCheck = {
                    dispatches += 1
                    error("webview crashed")
                },
                onCloseConfirmed = { closes += 1 },
            )
        throwing.requestClose(canCheck = true)
        assertEquals(2, dispatches)
        assertEquals(3, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, throwing.phase)
    }

    @Test
    fun cleanPageClosesImmediatelyAndDirtyPagePromptsThenSupportsStayAndLeave() = runTest {
        val pending = mutableListOf<WebBeforeUnloadCheck>()
        var closes = 0
        val coordinator =
            RaftMobileWebPanelBeforeUnloadCoordinator(
                scope = this,
                dispatchCheck = { check ->
                    pending += check
                    true
                },
                onCloseConfirmed = { closes += 1 },
            )

        // 1. Clean page answers false -> closes immediately with no dialog.
        coordinator.requestClose(canCheck = true)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Checking, coordinator.phase)
        assertEquals(1, pending.size)
        pending.removeAt(0).settle(false)
        assertEquals(1, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)

        // 2. Dirty page answers true -> opens confirmation dialog and does not close yet.
        coordinator.requestClose(canCheck = true)
        // Rapid duplicate close tap while checking is ignored (single JS dispatch).
        coordinator.requestClose(canCheck = true)
        assertEquals(1, pending.size)
        pending.removeAt(0).settle(true)
        assertEquals(1, closes)
        assertTrue(coordinator.isConfirmingLeave)

        // Duplicate requestClose while dialog is showing is ignored.
        coordinator.requestClose(canCheck = true)
        assertEquals(0, pending.size)

        // 3. Stay dismisses dialog without closing and allows a fresh check later.
        coordinator.stay()
        assertEquals(1, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)

        // 4. Subsequent dirty check -> Leave closes strictly once (even on rapid double confirmLeave).
        coordinator.requestClose(canCheck = true)
        pending.removeAt(0).settle(true)
        assertTrue(coordinator.isConfirmingLeave)
        coordinator.confirmLeave()
        coordinator.confirmLeave()
        assertEquals(2, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)
    }

    @Test
    fun unresponsivePageTimesOutAt250MsAndFailsOpenIgnoringLateReply() = runTest {
        var heldCheck: WebBeforeUnloadCheck? = null
        var closes = 0
        val coordinator =
            RaftMobileWebPanelBeforeUnloadCoordinator(
                scope = this,
                timeoutMs = WEB_BEFORE_UNLOAD_TIMEOUT_MS,
                dispatchCheck = { check ->
                    heldCheck = check
                    true
                },
                onCloseConfirmed = { closes += 1 },
            )

        coordinator.requestClose(canCheck = true)
        assertTrue(coordinator.isChecking)

        advanceTimeBy(WEB_BEFORE_UNLOAD_TIMEOUT_MS - 1L)
        runCurrent()
        assertEquals(0, closes)
        assertTrue(coordinator.isChecking)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(1, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)

        // Late true reply after fail-open timeout must neither show a ghost dialog nor close again.
        assertFalse(heldCheck!!.settle(true))
        assertEquals(1, closes)
        assertFalse(coordinator.isConfirmingLeave)
    }

    @Test
    fun hiddenOrNavigatedOrProcessGoneLifecycleTransitionsCleanUpSafely() = runTest {
        val pending = mutableListOf<WebBeforeUnloadCheck>()
        var closes = 0
        val coordinator =
            RaftMobileWebPanelBeforeUnloadCoordinator(
                scope = this,
                dispatchCheck = { check ->
                    pending += check
                    true
                },
                onCloseConfirmed = { closes += 1 },
            )

        // Hidden while checking cancels without closing, and late reply is ignored.
        coordinator.requestClose(canCheck = true)
        val hiddenCheck = pending.removeAt(0)
        coordinator.onHostHiddenOrDisposed()
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)
        advanceTimeBy(WEB_BEFORE_UNLOAD_TIMEOUT_MS + 100L)
        runCurrent()
        hiddenCheck.settle(true)
        assertEquals(0, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)

        // Navigation commit while confirming dismisses stale dialog without closing.
        coordinator.requestClose(canCheck = true)
        pending.removeAt(0).settle(true)
        assertTrue(coordinator.isConfirmingLeave)
        coordinator.onDocumentNavigated()
        assertEquals(0, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)

        // Content process death while checking fails open immediately and closes.
        coordinator.requestClose(canCheck = true)
        pending.removeAt(0)
        coordinator.onContentProcessGone()
        assertEquals(1, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)

        // Content process death while confirming dismisses stale dialog without closing.
        coordinator.requestClose(canCheck = true)
        pending.removeAt(0).settle(true)
        assertTrue(coordinator.isConfirmingLeave)
        coordinator.onContentProcessGone()
        assertEquals(1, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)
    }

    @Test
    fun raftWebViewControllerDelegatesCheckBeforeUnloadOnlyWhenBound() {
        val controller = RaftWebViewController()
        val unbound = WebBeforeUnloadCheck {}
        assertFalse(controller.checkBeforeUnload(unbound))

        val owner = Any()
        var received: WebBeforeUnloadCheck? = null
        controller.bindCommandDispatcher(
            owner = owner,
            onBeforeUnloadCheck = { check ->
                received = check
                true
            },
        ) {}

        val boundOutcomes = mutableListOf<Boolean>()
        val bound = WebBeforeUnloadCheck { boundOutcomes += it }
        assertTrue(controller.checkBeforeUnload(bound))
        assertEquals(bound, received)
        received?.settle(true)
        assertEquals(listOf(true), boundOutcomes)

        controller.unbindCommandDispatcher(owner)
        assertFalse(controller.checkBeforeUnload(WebBeforeUnloadCheck {}))
    }

    @Test
    fun takesBackSwipeOnlyForVisibleCommittedRootStackPages() {
        assertTrue(
            raftMobileWebPanelTakesBackSwipe(
                inColumn = false,
                pageVisible = true,
                canGoBack = false,
                canCheckBeforeUnload = true,
            ),
        )
        assertFalse(
            raftMobileWebPanelTakesBackSwipe(
                inColumn = true,
                pageVisible = true,
                canGoBack = false,
                canCheckBeforeUnload = true,
            ),
        )
        assertFalse(
            raftMobileWebPanelTakesBackSwipe(
                inColumn = false,
                pageVisible = false,
                canGoBack = false,
                canCheckBeforeUnload = true,
            ),
        )
        assertFalse(
            raftMobileWebPanelTakesBackSwipe(
                inColumn = false,
                pageVisible = true,
                canGoBack = true,
                canCheckBeforeUnload = true,
            ),
        )
        assertFalse(
            raftMobileWebPanelTakesBackSwipe(
                inColumn = false,
                pageVisible = true,
                canGoBack = false,
                canCheckBeforeUnload = false,
            ),
        )
    }

    @Test
    fun loadFailureFailsOpenMidCheckAndDocumentCommitUsesLoadGeneration() = runTest {
        val pending = mutableListOf<WebBeforeUnloadCheck>()
        var closes = 0
        val coordinator =
            RaftMobileWebPanelBeforeUnloadCoordinator(
                scope = this,
                dispatchCheck = { check ->
                    pending += check
                    true
                },
                onCloseConfirmed = { closes += 1 },
            )

        // 1) Load failure during in-flight check fails open and closes (does not swallow Close tap).
        coordinator.requestClose(canCheck = true, loadGeneration = 1)
        assertTrue(coordinator.isChecking)
        coordinator.onLoadFailed()
        assertEquals(1, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)
        pending.clear()

        // 2) Load failure while confirmation dialog is open dismisses dialog without closing.
        coordinator.requestClose(canCheck = true, loadGeneration = 1)
        pending.removeAt(0).settle(true)
        assertTrue(coordinator.isConfirmingLeave)
        coordinator.onLoadFailed()
        assertEquals(1, closes)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)

        // 3) Late first onLoadCommit for the same loadGeneration (after visual commit) preserves dialog;
        //    commit for a newer loadGeneration dismisses the stale dialog.
        coordinator.requestClose(canCheck = true, loadGeneration = 2)
        pending.removeAt(0).settle(true)
        assertTrue(coordinator.isConfirmingLeave)
        coordinator.onDocumentNavigated(hadCommittedBefore = false, loadGeneration = 2)
        assertTrue(coordinator.isConfirmingLeave)
        coordinator.onDocumentNavigated(hadCommittedBefore = false, loadGeneration = 3)
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, coordinator.phase)
        assertEquals(1, closes)
    }
}
