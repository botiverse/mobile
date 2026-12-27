package build.raft.app

import build.raft.webcontainer.WebBeforeUnloadCheck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class RaftInAppBrowserCloseTest {
    @Test
    fun externalTabRemovalGateClosesOnlyWhenManagedTabDisappearsWithoutExplicitCloseOrSuspend() {
        // Managed tab removed externally (e.g. logout, server switch, dropped rail app) -> auto-close.
        assertTrue(
            shouldCloseInAppBrowserOnExternalTabRemoval(
                isOutboundChild = false,
                currentTabId = 42L,
                hasActiveTab = false,
                explicitlyClosed = false,
                explicitlySuspended = false,
            ),
        )

        // Explicit close already removed the tab and invoked closePage() -> must NOT close a second time.
        assertFalse(
            shouldCloseInAppBrowserOnExternalTabRemoval(
                isOutboundChild = false,
                currentTabId = 42L,
                hasActiveTab = false,
                explicitlyClosed = true,
                explicitlySuspended = false,
            ),
        )

        // Explicit suspend (Float window) already invoked closePage() -> must NOT close a second time
        // even if the tab is removed externally during the pop transition.
        assertFalse(
            shouldCloseInAppBrowserOnExternalTabRemoval(
                isOutboundChild = false,
                currentTabId = 42L,
                hasActiveTab = false,
                explicitlyClosed = false,
                explicitlySuspended = true,
            ),
        )

        // Active tab still present -> stay open.
        assertFalse(
            shouldCloseInAppBrowserOnExternalTabRemoval(
                isOutboundChild = false,
                currentTabId = 42L,
                hasActiveTab = true,
                explicitlyClosed = false,
                explicitlySuspended = false,
            ),
        )

        // Unmanaged or outbound child page (no managed tab) -> never auto-closed by tab-pool removal.
        assertFalse(
            shouldCloseInAppBrowserOnExternalTabRemoval(
                isOutboundChild = false,
                currentTabId = null,
                hasActiveTab = false,
                explicitlyClosed = false,
                explicitlySuspended = false,
            ),
        )
        assertFalse(
            shouldCloseInAppBrowserOnExternalTabRemoval(
                isOutboundChild = true,
                currentTabId = 42L,
                hasActiveTab = false,
                explicitlyClosed = false,
                explicitlySuspended = false,
            ),
        )
    }

    @Test
    fun closeGateDispatchesClosePageStrictlyOnceAcrossDuplicateCalls() {
        var closeCount = 0
        val gate = RaftInAppBrowserCloseGate { closeCount += 1 }

        assertFalse(gate.hasDispatched)
        assertTrue(gate.closeOnce())
        assertTrue(gate.hasDispatched)
        assertEquals(1, closeCount)

        // Duplicate invocations from racing callbacks or recomposition effects are suppressed.
        assertFalse(gate.closeOnce())
        assertFalse(gate.closeOnce())
        assertEquals(1, closeCount)
    }

    @Test
    fun rootBackWithNoHistoryRespectsBeforeUnloadGuardAndClosesPageOnce() = runTest {
        assertEquals(
            RaftAppBrowserBackAction.CloseAppPage,
            resolveRaftAppBrowserBackAction(canGoBack = false, isOutboundChild = false),
        )
        assertEquals(
            RaftAppBrowserBackAction.PopOutboundChild,
            resolveRaftAppBrowserBackAction(canGoBack = false, isOutboundChild = true),
        )

        // 1) Active beforeunload guard on dirty root page: prompts Stay/Leave, Leave closes strictly once.
        var activeGuardCloseCount = 0
        val activeGate = RaftInAppBrowserCloseGate { activeGuardCloseCount += 1 }
        val pendingChecks = mutableListOf<WebBeforeUnloadCheck>()
        val activeCoordinator =
            RaftMobileWebPanelBeforeUnloadCoordinator(
                scope = this,
                dispatchCheck = { check ->
                    pendingChecks += check
                    true
                },
                onCloseConfirmed = { activeGate.closeOnce() },
            )

        activeCoordinator.requestClose(canCheck = true)
        assertEquals(1, pendingChecks.size)
        pendingChecks.removeAt(0).settle(true)
        assertTrue(activeCoordinator.isConfirmingLeave)
        assertEquals(0, activeGuardCloseCount)

        activeCoordinator.stay()
        assertEquals(RaftMobileWebPanelBeforeUnloadPhase.Idle, activeCoordinator.phase)
        assertEquals(0, activeGuardCloseCount)

        activeCoordinator.requestClose(canCheck = true)
        pendingChecks.removeAt(0).settle(true)
        assertTrue(activeCoordinator.isConfirmingLeave)
        activeCoordinator.confirmLeave()
        // Even if an external or duplicate callback attempts to close again, closePage fires once.
        activeGate.closeOnce()
        assertEquals(1, activeGuardCloseCount)

        // 2) Inactive beforeunload guard (canCheck = false) on root page: skips JS check and closes once.
        var inactiveGuardCloseCount = 0
        var inactiveDispatches = 0
        val inactiveGate = RaftInAppBrowserCloseGate { inactiveGuardCloseCount += 1 }
        val inactiveCoordinator =
            RaftMobileWebPanelBeforeUnloadCoordinator(
                scope = this,
                dispatchCheck = {
                    inactiveDispatches += 1
                    true
                },
                onCloseConfirmed = { inactiveGate.closeOnce() },
            )

        inactiveCoordinator.requestClose(canCheck = false)
        // Rapid duplicate close attempt before teardown still dispatches router close only once.
        inactiveCoordinator.requestClose(canCheck = false)
        assertEquals(0, inactiveDispatches)
        assertEquals(1, inactiveGuardCloseCount)
    }
}
