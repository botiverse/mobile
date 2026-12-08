package build.raft.app

import build.raft.app.data.SharedReferenceResolver
import build.raft.app.thread.ThreadMarkdownRefCancelReason
import build.raft.app.thread.ThreadMarkdownRefOpenStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * artin 10-29: reference-chip opens are single-flight (virtual time). The busy chip is the
 * reference resolver's fetch phase (artin 11-07), drawn only for this list's own open.
 * Hands f69f1a4f: leaving foreground, opening an attachment picker, interacting with the composer,
 * opening another overlay, or disposing the route cancels every in-flight open immediately so a
 * delayed response never hijacks navigation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThreadMarkdownRefOpenStoreTest {
    private fun TestScope.store(
        resolver: SharedReferenceResolver = SharedReferenceResolver(),
    ) = ThreadMarkdownRefOpenStore(backgroundScope, fetches = resolver.inFlight, settleMillis = 600L)

    @Test
    fun anOpenDropsEveryOtherTapUntilItSettles() = runTest {
        val store = store()
        val token = assertNotNull(store.begin("message-a:thread"))

        // Repeat taps on the same chip or any other ref in the list start nothing.
        assertNull(store.begin("message-a:thread"))
        assertNull(store.begin("message-b:channel"))
        assertEquals(token, store.state.value.active)

        store.finish(token)
        assertEquals(token, store.state.value.active)
        // The list still ignores taps while the page transition starts.
        advanceTimeBy(599L)
        runCurrent()
        assertNull(store.begin("message-a:thread"), "a tap inside the settle window must not open twice")
        advanceTimeBy(1L)
        runCurrent()
        assertNull(store.state.value.active)
        assertNotNull(store.begin("message-a:thread"), "the next tap after the settle window opens again")
    }

    @Test
    fun busyActionIdFollowsReferenceResolverFetchPhaseForOwnOpenOnly() = runTest {
        val resolver = SharedReferenceResolver()
        val store = store(resolver)
        val token = assertNotNull(store.begin("msg-1:task:71"))
        runCurrent()
        assertNull(store.state.value.busyActionId, "local open without network fetch must not show spinner")

        val gate = CompletableDeferred<Unit>()
        val fetchJob =
            launch {
                resolver.fetchPhase("msg-1:task:71") { gate.await() }
            }
        store.attachJob(token, fetchJob)
        runCurrent()
        assertEquals("msg-1:task:71", store.state.value.busyActionId)
        assertTrue(store.canDispatchNavigation(token = token, startEpoch = token.epoch, hostVisibleNow = true))

        gate.complete(Unit)
        runCurrent()
        assertNull(store.state.value.busyActionId)
        store.finish(token)
        advanceTimeBy(600L)
        runCurrent()
        assertNull(store.state.value.active)
    }

    @Test
    fun hostBackgroundCancelsInFlightFetchJobAndBlocksLateNavigation() = runTest {
        val resolver = SharedReferenceResolver()
        val store = store(resolver)
        val token = assertNotNull(store.begin("msg-1:task:71"))
        val startEpoch = token.epoch
        val gate = CompletableDeferred<Unit>()
        var navigated = false

        val fetchJob =
            launch {
                try {
                    resolver.fetchPhase("msg-1:task:71") { gate.await() }
                    if (store.canDispatchNavigation(token = token, startEpoch = startEpoch, hostVisibleNow = true)) {
                        navigated = true
                    }
                } finally {
                    store.finish(token)
                }
            }
        store.attachJob(token, fetchJob)
        runCurrent()
        assertEquals("msg-1:task:71", store.state.value.busyActionId)
        assertTrue(resolver.inFlight.value.isNotEmpty())

        // Simulate Android LifecyclePause / photo picker opening while POST /tasks/:id/conversation is in flight.
        assertTrue(store.updateRouteInteractive(routeActive = true, hostForeground = false))
        runCurrent()

        assertTrue(fetchJob.isCancelled, "in-flight fetch job must be cancelled immediately on host pause")
        assertNull(store.state.value.active, "active token must clear immediately on cancel")
        assertNull(store.state.value.busyActionId, "busy spinner must clear immediately on cancel")
        assertTrue(resolver.inFlight.value.isEmpty(), "fetchPhase finally must remove the in-flight entry")
        assertFalse(store.canDispatchNavigation(token = token, startEpoch = startEpoch, hostVisibleNow = true))

        // Even after returning to foreground and completing the old network gate, the stale token cannot navigate.
        store.updateRouteInteractive(routeActive = true, hostForeground = true)
        gate.complete(Unit)
        runCurrent()
        assertFalse(navigated)
        assertFalse(store.canDispatchNavigation(token = token, startEpoch = startEpoch, hostVisibleNow = true))
        assertTrue(store.currentEpoch() > startEpoch)
    }

    @Test
    fun attachmentPickerCancelsInFlightOpenAndBlocksNewOpensUntilPickerEnds() = runTest {
        val resolver = SharedReferenceResolver()
        val store = store(resolver)
        val token = assertNotNull(store.begin("msg-1:task:71"))
        val gate = CompletableDeferred<Unit>()
        val job = launch { resolver.fetchPhase("msg-1:task:71") { gate.await() } }
        store.attachJob(token, job)
        runCurrent()
        assertEquals("msg-1:task:71", store.state.value.busyActionId)

        assertTrue(store.setAttachmentPickerActive(true))
        runCurrent()

        assertTrue(job.isCancelled)
        assertNull(store.state.value.active)
        assertNull(store.state.value.busyActionId)
        assertFalse(store.isRouteInteractive)
        assertNull(store.begin("msg-1:task:72"), "taps while attachment picker is active must not start a new open")

        store.setAttachmentPickerActive(false)
        assertTrue(store.isRouteInteractive)
        assertNotNull(store.begin("msg-1:task:72"))
    }

    @Test
    fun composerInteractionAndModalCancelActiveAndTrackedJobsImmediately() = runTest {
        val resolver = SharedReferenceResolver()
        val store = store(resolver)
        val token = assertNotNull(store.begin("msg-1:channel"))
        val trackedGate = CompletableDeferred<Unit>()
        val activeGate = CompletableDeferred<Unit>()
        val activeJob = launch { resolver.fetchPhase("msg-1:channel") { activeGate.await() } }
        val trackedJob = launch { trackedGate.await() }
        store.attachJob(token, activeJob)
        store.trackNavigationJob(trackedJob)
        runCurrent()

        assertTrue(store.cancel(ThreadMarkdownRefCancelReason.ComposerInteraction))
        runCurrent()

        assertTrue(activeJob.isCancelled)
        assertTrue(trackedJob.isCancelled)
        assertNull(store.state.value.active)
        assertNull(store.state.value.busyActionId)
        assertFalse(store.canDispatchNavigation(token = token, startEpoch = token.epoch, hostVisibleNow = true))

        // Live host-visibility guard rejects dispatch even if lifecycle callback has not landed yet.
        val nextToken = assertNotNull(store.begin("msg-2:channel"))
        assertFalse(store.canDispatchNavigation(token = nextToken, startEpoch = nextToken.epoch, hostVisibleNow = false))

        assertTrue(store.cancel(ThreadMarkdownRefCancelReason.ModalOrOverlay))
        assertNull(store.state.value.active)
    }

    @Test
    fun routeInactiveAndDisposeCancelPendingOpens() = runTest {
        val resolver = SharedReferenceResolver()
        val store = store(resolver)
        val token = assertNotNull(store.begin("msg-1:ref"))
        val job = launch { resolver.fetchPhase("msg-1:ref") { CompletableDeferred<Unit>().await() } }
        store.attachJob(token, job)
        runCurrent()

        assertTrue(store.updateRouteInteractive(routeActive = false, hostForeground = true))
        runCurrent()
        assertTrue(job.isCancelled)
        assertNull(store.begin("msg-2:ref"))

        store.updateRouteInteractive(routeActive = true, hostForeground = true)
        val token2 = assertNotNull(store.begin("msg-2:ref"))
        val job2 = launch { resolver.fetchPhase("msg-2:ref") { CompletableDeferred<Unit>().await() } }
        store.attachJob(token2, job2)
        runCurrent()

        store.dispose()
        runCurrent()
        assertTrue(job2.isCancelled)
        assertNull(store.state.value.active)
        assertNull(store.state.value.busyActionId)
    }
}
