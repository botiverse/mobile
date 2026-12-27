package build.raft.app.shared

import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * task #6: the warm-up must construct the WebView provider at most once per process and must
 * never let a failed attempt escape. These drive the public [RaftAndroidWebViewWarmup.schedule]
 * entry point through its test seams; no production source text is inspected.
 */
class RaftAndroidWebViewWarmupTest {
    /**
     * The JVM unit-test classpath has no Android framework implementation, so the seams are
     * redirected before any real `Context` is touched and the `schedule` boundary receives an
     * opaque sentinel standing in for the context it would normally carry.
     */
    private val context = Any()

    @After
    fun tearDown() {
        RaftAndroidWebViewWarmup.resetForTest()
    }

    @Before
    fun setUp() {
        RaftAndroidWebViewWarmup.resetForTest()
        // `android.util.Log` throws on the JVM unit-test classpath; capture instead.
        RaftAndroidWebViewWarmup.log = { }
    }

    /** Drives [RaftAndroidWebViewWarmup.schedule] without a real `Context`. */
    private fun scheduleWarmup() {
        RaftAndroidWebViewWarmup.scheduleForTest(context)
    }

    private fun installSyncDispatch(onRan: () -> Unit = {}) {
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.dispatch = { task ->
            task()
            onRan()
            true
        }
    }

    @Test
    fun failedConstructionIsSwallowedAndNotThrown() {
        RaftAndroidWebViewWarmup.createWarmInstance = {
            throw IllegalStateException("provider unavailable")
        }
        var ran = false
        installSyncDispatch { ran = true }

        // Must not propagate: a provider that cannot initialise may never crash startup.
        scheduleWarmup()

        assertTrue("warm-up path must be attempted", ran)
        assertTrue(
            "the single-shot gate still closes on failure",
            RaftAndroidWebViewWarmup.hasScheduled()
        )
    }

    @Test
    fun scheduleUsesAsyncProviderStartupFirstWhenPreferredThenWarmsRendererOnce() {
        val order = mutableListOf<String>()
        val warmCreations = AtomicInteger(0)
        var capturedCallback: ((Boolean, String?) -> Unit)? = null
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { true }
        RaftAndroidWebViewWarmup.runAsyncStartup = { _, onCompleted ->
            order += "async_start"
            capturedCallback = onCompleted
            true
        }
        RaftAndroidWebViewWarmup.dispatch = { task ->
            order += "idle_dispatch"
            task()
            true
        }
        RaftAndroidWebViewWarmup.createWarmInstance = {
            warmCreations.incrementAndGet()
            order += "warm_create"
            Any()
        }

        RaftAndroidWebViewWarmup.scheduleForTest(context)

        // Renderer warm-up must wait until async Chromium provider startup completes.
        assertEquals(listOf("async_start"), order)
        assertEquals(0, warmCreations.get())

        // Second schedule call must be a no-op while async startup is in flight.
        RaftAndroidWebViewWarmup.scheduleForTest(context)
        assertEquals(listOf("async_start"), order)

        capturedCallback!!.invoke(true, null)

        assertEquals(listOf("async_start", "idle_dispatch", "warm_create"), order)
        assertEquals(1, warmCreations.get())
    }

    @Test
    fun scheduleFallsBackToDetachedWarmupOnceWhenAsyncStartupFails() {
        val warnLogs = mutableListOf<String>()
        val warmCreations = AtomicInteger(0)
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { true }
        RaftAndroidWebViewWarmup.logWarn = { warnLogs += it }
        RaftAndroidWebViewWarmup.runAsyncStartup = { _, onCompleted ->
            onCompleted(false, "provider_too_old")
            true
        }
        RaftAndroidWebViewWarmup.dispatch = { task ->
            task()
            true
        }
        RaftAndroidWebViewWarmup.createWarmInstance = {
            warmCreations.incrementAndGet()
            Any()
        }

        RaftAndroidWebViewWarmup.scheduleForTest(context)

        assertEquals(1, warmCreations.get())
        assertTrue(warnLogs.any { it.contains("webview_async_startup status=failed reason=provider_too_old") })
    }

    @Test
    fun scheduleFallsBackToDetachedWarmupAtMostOnceWhenAsyncStartupThrows() {
        val warnLogs = mutableListOf<String>()
        val warmCreations = AtomicInteger(0)
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { true }
        RaftAndroidWebViewWarmup.logWarn = { warnLogs += it }
        RaftAndroidWebViewWarmup.runAsyncStartup = { _, onCompleted ->
            // Even if an implementation fires onCompleted and then throws, warm WebView is created once.
            onCompleted(false, "partial_failure")
            throw IllegalStateException("boom")
        }
        RaftAndroidWebViewWarmup.dispatch = { task ->
            task()
            true
        }
        RaftAndroidWebViewWarmup.createWarmInstance = {
            warmCreations.incrementAndGet()
            Any()
        }

        RaftAndroidWebViewWarmup.scheduleForTest(context)

        assertEquals(1, warmCreations.get())
        assertTrue(warnLogs.any { it.contains("webview_async_startup status=exception") })
    }

    @Test
    fun scheduleSkipsAsyncStartupWhenFlagDisabled() {
        val asyncCalls = AtomicInteger(0)
        val warmCreations = AtomicInteger(0)
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { false }
        RaftAndroidWebViewWarmup.runAsyncStartup = { _, _ ->
            asyncCalls.incrementAndGet()
            true
        }
        RaftAndroidWebViewWarmup.dispatch = { task ->
            task()
            true
        }
        RaftAndroidWebViewWarmup.createWarmInstance = {
            warmCreations.incrementAndGet()
            Any()
        }

        RaftAndroidWebViewWarmup.scheduleForTest(context)

        assertEquals(0, asyncCalls.get())
        assertEquals(1, warmCreations.get())
    }

    @Test
    fun scheduleFailsClosedToLegacyWarmupWhenPreferenceCheckThrowsAndSwallowsDispatchException() {
        val preferenceCalls = AtomicInteger(0)
        val warmCreations = AtomicInteger(0)
        val warnLogs = mutableListOf<String>()
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.logWarn = { warnLogs += it }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = {
            preferenceCalls.incrementAndGet()
            throw IllegalStateException("registry unavailable")
        }
        RaftAndroidWebViewWarmup.dispatch = { _ ->
            throw IllegalStateException("looper unavailable")
        }
        RaftAndroidWebViewWarmup.createWarmInstance = {
            warmCreations.incrementAndGet()
            Any()
        }

        // Must never throw even if both preference check and dispatch throw.
        RaftAndroidWebViewWarmup.scheduleForTest(context)
        // Second call must short-circuit BEFORE re-evaluating resolveAsyncStartupPreferred.
        RaftAndroidWebViewWarmup.scheduleForTest(context)

        assertEquals(1, preferenceCalls.get())
        assertEquals(0, warmCreations.get())
        assertTrue(warnLogs.any { it.contains("webview_warmup skipped reason=dispatch_exception") })
    }

    @Test
    fun scheduleIgnoresDuplicateAsyncCallbacksAndSwallowsResolveContextFailure() {
        val warmCreations = AtomicInteger(0)
        val warnLogs = mutableListOf<String>()
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { true }
        RaftAndroidWebViewWarmup.logWarn = { warnLogs += it }
        RaftAndroidWebViewWarmup.runAsyncStartup = { _, onCompleted ->
            onCompleted(true, null)
            onCompleted(true, null)
            true
        }
        RaftAndroidWebViewWarmup.dispatch = { task ->
            task()
            true
        }
        RaftAndroidWebViewWarmup.createWarmInstance = {
            warmCreations.incrementAndGet()
            Any()
        }

        RaftAndroidWebViewWarmup.scheduleForTest(context)
        assertEquals(1, warmCreations.get())

        // Now verify resolveContext failure in async path still swallows and never throws.
        RaftAndroidWebViewWarmup.resetForTest()
        RaftAndroidWebViewWarmup.log = { }
        RaftAndroidWebViewWarmup.logWarn = { warnLogs += it }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { true }
        RaftAndroidWebViewWarmup.resolveContext = { throw IllegalStateException("bad context") }
        RaftAndroidWebViewWarmup.dispatch = { task ->
            task()
            true
        }
        RaftAndroidWebViewWarmup.createWarmInstance = {
            warmCreations.incrementAndGet()
            Any()
        }

        RaftAndroidWebViewWarmup.scheduleForTest(context)
        assertEquals(1, warmCreations.get())
        assertTrue(warnLogs.any { it.contains("webview_async_startup status=exception") })
    }

    @Test
    fun backgroundPausesWarmWebViewAndForegroundResumesAndHandlesWarmupCompletingWhileHidden() {
        val paused = mutableListOf<Any>()
        val resumed = mutableListOf<Any>()
        val warmSentinel = Any()
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { false }
        RaftAndroidWebViewWarmup.dispatch = { task ->
            task()
            true
        }
        RaftAndroidWebViewWarmup.dispatchMain = { task -> task() }
        RaftAndroidWebViewWarmup.pauseWarmInstance = { paused += it }
        RaftAndroidWebViewWarmup.resumeWarmInstance = { resumed += it }
        RaftAndroidWebViewWarmup.createWarmInstance = { warmSentinel }

        RaftAndroidWebViewWarmup.scheduleForTest(context)
        assertEquals(0, paused.size)
        assertEquals(0, resumed.size)

        RaftAndroidWebViewWarmup.onAppHidden()
        assertEquals(listOf(warmSentinel), paused)
        assertEquals(0, resumed.size)

        RaftAndroidWebViewWarmup.onAppShown()
        assertEquals(listOf(warmSentinel), resumed)

        // Idle slot firing after the app moved to the background: no construction while hidden
        // (bd7b5d01 background ANR); it runs on the next idle slot after the app is shown.
        RaftAndroidWebViewWarmup.resetForTest()
        RaftAndroidWebViewWarmup.log = { }
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { false }
        RaftAndroidWebViewWarmup.dispatchMain = { task -> task() }
        RaftAndroidWebViewWarmup.pauseWarmInstance = { paused += it }
        RaftAndroidWebViewWarmup.resumeWarmInstance = { resumed += it }
        val deferredWarmSentinel = Any()
        var pendingTask: (() -> Unit)? = null
        RaftAndroidWebViewWarmup.dispatch = { task ->
            pendingTask = task
            true
        }
        RaftAndroidWebViewWarmup.createWarmInstance = { deferredWarmSentinel }

        RaftAndroidWebViewWarmup.scheduleForTest(context)
        RaftAndroidWebViewWarmup.onAppHidden()
        assertEquals(1, paused.size)
        pendingTask!!.also { pendingTask = null }.invoke()
        assertEquals(null, RaftAndroidWebViewWarmup.warmInstanceForTest)
        RaftAndroidWebViewWarmup.onAppShown()
        pendingTask!!.invoke()
        assertEquals(deferredWarmSentinel, RaftAndroidWebViewWarmup.warmInstanceForTest)
        assertEquals(listOf(warmSentinel), paused)
    }

    /** Idle slots queued by `dispatch`, run by the test like the main looper would. */
    private val idleQueue = ArrayDeque<() -> Unit>()

    private fun installQueuedDispatch(warmCreations: AtomicInteger) {
        RaftAndroidWebViewWarmup.resolveContext = { context }
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { false }
        RaftAndroidWebViewWarmup.dispatchMain = { task -> task() }
        RaftAndroidWebViewWarmup.pauseWarmInstance = { }
        RaftAndroidWebViewWarmup.resumeWarmInstance = { }
        RaftAndroidWebViewWarmup.dispatch = { task ->
            idleQueue.addLast(task)
            true
        }
        RaftAndroidWebViewWarmup.createWarmInstance = {
            warmCreations.incrementAndGet()
            Any()
        }
    }

    private fun drainIdle() {
        while (idleQueue.isNotEmpty()) idleQueue.removeFirst().invoke()
    }

    @Test
    fun hiddenAtIdleDoesNotConstructThenShownConstructsOnce() {
        val warmCreations = AtomicInteger(0)
        installQueuedDispatch(warmCreations)

        RaftAndroidWebViewWarmup.scheduleForTest(context)
        RaftAndroidWebViewWarmup.onAppHidden()
        drainIdle()
        assertEquals("no WebView construction while hidden", 0, warmCreations.get())

        RaftAndroidWebViewWarmup.onAppShown()
        assertEquals("construction waits for the next idle slot", 0, warmCreations.get())
        drainIdle()
        assertEquals(1, warmCreations.get())

        RaftAndroidWebViewWarmup.onAppHidden()
        RaftAndroidWebViewWarmup.onAppShown()
        drainIdle()
        assertEquals(1, warmCreations.get())
    }

    @Test
    fun hiddenAtScheduleDefersAsyncStartupAndConstructionUntilShown() {
        val warmCreations = AtomicInteger(0)
        val asyncStarts = AtomicInteger(0)
        installQueuedDispatch(warmCreations)
        RaftAndroidWebViewWarmup.resolveAsyncStartupPreferred = { true }
        RaftAndroidWebViewWarmup.runAsyncStartup = { _, onCompleted ->
            asyncStarts.incrementAndGet()
            onCompleted(true, null)
            true
        }

        RaftAndroidWebViewWarmup.onAppHidden()
        RaftAndroidWebViewWarmup.scheduleForTest(context)
        drainIdle()
        assertEquals(0, asyncStarts.get())
        assertEquals(0, warmCreations.get())
        assertTrue(RaftAndroidWebViewWarmup.hasScheduled())

        RaftAndroidWebViewWarmup.onAppShown()
        drainIdle()
        assertEquals(1, asyncStarts.get())
        assertEquals(1, warmCreations.get())
    }

    @Test
    fun shownThroughoutConstructsOnceOnFirstIdleSlot() {
        val warmCreations = AtomicInteger(0)
        installQueuedDispatch(warmCreations)

        RaftAndroidWebViewWarmup.onAppShown()
        RaftAndroidWebViewWarmup.scheduleForTest(context)
        assertEquals(0, warmCreations.get())
        drainIdle()
        assertEquals(1, warmCreations.get())
        RaftAndroidWebViewWarmup.scheduleForTest(context)
        RaftAndroidWebViewWarmup.onAppShown()
        drainIdle()
        assertEquals(1, warmCreations.get())
    }

    @Test
    fun visibilityFlappingConstructsAtMostOnce() {
        val warmCreations = AtomicInteger(0)
        installQueuedDispatch(warmCreations)

        RaftAndroidWebViewWarmup.scheduleForTest(context)
        repeat(5) {
            RaftAndroidWebViewWarmup.onAppHidden()
            drainIdle()
            assertEquals(0, warmCreations.get())
            RaftAndroidWebViewWarmup.onAppShown()
            RaftAndroidWebViewWarmup.onAppShown()
            RaftAndroidWebViewWarmup.onAppHidden()
            drainIdle()
            assertEquals(0, warmCreations.get())
            RaftAndroidWebViewWarmup.onAppShown()
        }
        drainIdle()
        assertEquals(1, warmCreations.get())
        repeat(3) {
            RaftAndroidWebViewWarmup.onAppHidden()
            RaftAndroidWebViewWarmup.onAppShown()
            drainIdle()
        }
        assertEquals(1, warmCreations.get())
    }

    @Test
    fun recentProcessExitDelaysDetachedRendererWarmupAndDefersIfHiddenDuringBackoff() {
        val warmCreations = AtomicInteger(0)
        val infoLogs = mutableListOf<String>()
        val scheduledDelays = mutableListOf<Pair<Long, () -> Unit>>()
        installQueuedDispatch(warmCreations)
        RaftAndroidWebViewWarmup.log = { infoLogs += it }
        RaftAndroidWebViewWarmup.resolveRecentExitBackoffMillis = { 2_700L }
        RaftAndroidWebViewWarmup.dispatchDelayed = { delayMs, task ->
            scheduledDelays += delayMs to task
            true
        }

        RaftAndroidWebViewWarmup.scheduleForTest(context)
        drainIdle()
        assertEquals("must wait for recent-exit backoff before queueing idle", 0, warmCreations.get())
        assertEquals(listOf(2_700L), scheduledDelays.map { it.first })
        assertTrue(infoLogs.any { it.contains("webview_warmup delayed reason=recent_process_exit delayMs=2700") })

        // App moves to background before the backoff timer fires -> timer defers until onAppShown().
        RaftAndroidWebViewWarmup.onAppHidden()
        scheduledDelays.removeAt(0).second.invoke()
        drainIdle()
        assertEquals(0, warmCreations.get())

        // Returning to foreground queues the idle step once and constructs once.
        RaftAndroidWebViewWarmup.onAppShown()
        assertEquals(0, warmCreations.get())
        drainIdle()
        assertEquals(1, warmCreations.get())
    }

    @Test
    fun dataDirLockDuringWarmupConstructIsSwallowedAndLoggedAsWarn() {
        val warnLogs = mutableListOf<String>()
        installSyncDispatch()
        RaftAndroidWebViewWarmup.logWarn = { warnLogs += it }
        RaftAndroidWebViewWarmup.createWarmInstance = {
            throw RuntimeException(
                "Using WebView from more than one process at once with the same data directory is not supported. " +
                    "https://crbug.com/558377 : lock owner build.raft.app (pid 18675) is a zombie",
            )
        }

        scheduleWarmup()

        assertTrue(RaftAndroidWebViewWarmup.hasScheduled())
        assertEquals(null, RaftAndroidWebViewWarmup.warmInstanceForTest)
        assertTrue(
            "AwDataDirLock warmup failure must be recorded via logWarn with reason=data_dir_lock",
            warnLogs.any { it.contains("webview_warmup failed stage=construct reason=data_dir_lock") },
        )
    }

    @Test
    fun recentExitPopulatedBetweenScheduleAndMainIdleStillTriggersBackoffOnce() {
        val warmCreations = AtomicInteger(0)
        val scheduledDelays = mutableListOf<Pair<Long, () -> Unit>>()
        var backoffMs = 0L // Simulates off-main ApplicationExitInfo not yet finished at Frame 1 schedule().
        installQueuedDispatch(warmCreations)
        RaftAndroidWebViewWarmup.resolveRecentExitBackoffMillis = { backoffMs }
        RaftAndroidWebViewWarmup.dispatchDelayed = { delayMs, task ->
            scheduledDelays += delayMs to task
            true
        }

        RaftAndroidWebViewWarmup.scheduleForTest(context)
        assertTrue(scheduledDelays.isEmpty())
        assertEquals(0, warmCreations.get())

        // Off-main exit probe finishes before the main looper becomes idle.
        backoffMs = 2_400L
        drainIdle()
        assertEquals("idle callback must re-check recent exit and defer instead of constructing", 0, warmCreations.get())
        assertEquals(listOf(2_400L), scheduledDelays.map { it.first })

        // Backoff timer fires and queues one idle step -> constructs exactly once (no re-delay loop).
        scheduledDelays.removeAt(0).second.invoke()
        drainIdle()
        assertEquals(1, warmCreations.get())
        assertTrue(scheduledDelays.isEmpty())
    }
}
