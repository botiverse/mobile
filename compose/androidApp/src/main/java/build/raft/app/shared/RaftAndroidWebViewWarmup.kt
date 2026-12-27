package build.raft.app.shared

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import build.raft.app.RaftDetachedWebViewClient
import build.raft.app.core.data.diagnostics.AndroidHistoricalProcessExitDiagnostics
import build.raft.app.core.data.diagnostics.RaftAndroidLocalDiagnostics
import build.raft.app.isRaftAndroidWebContainerEnabledSnapshot
import build.raft.app.raftWebContainerTelemetrySink
import build.raft.webcontainer.ANDROID_WEBVIEW_RECENT_EXIT_QUIET_WINDOW_MS
import build.raft.webcontainer.AndroidWebContainerStartup
import build.raft.webcontainer.computeRecentProcessExitBackoffMillis
import build.raft.webcontainer.isAndroidWebViewDataDirLockException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Warms the Android WebView provider process so the first real web surface does not pay
 * the cold `WebView(context)` initialisation cost on the UI thread.
 *
 * Why this exists (task #6): Android's first `WebView` construction loads the WebView
 * provider and starts its renderer process. That is a several-hundred-millisecond cost
 * paid synchronously by whichever call site constructs the first `WebView`, and Raft's
 * web surfaces are reached from `SettingsStandaloneWebViewHost` /
 * `SlockSandboxWebViewRenderView`, i.e. directly on the UI thread at page entry. Users see
 * this as "the first web surface I open is slow; later ones are fine".
 *
 * Design constraints:
 * - **Off the critical path.** Scheduled from the first CMP frame (`RaftCmpActivity`), not from
 *   `Application.onCreate`, and run from a main-looper [MessageQueue.IdleHandler], so the first
 *   frame and any startup work already queued win. A cold start used to post it straight from
 *   `Application.onCreate`, which ran the provider load (300 ms+ interpreted, over a second on
 *   a loaded two-core device) before the launch activity was even created and started the
 *   renderer process while the first composition was still running.
 * - **Single shot.** A process-level [AtomicBoolean] guarantees at most one construction for
 *   the lifetime of the process, regardless of how many callers schedule it.
 * - **Silent on failure.** A provider that refuses to initialise must never surface as a
 *   crash at startup; the real web surface still works exactly as before (it just pays the
 *   cold cost). Never rethrows.
 * - **No behavioural dependency.** Nothing waits for this. The instance is kept (in
 *   `warmInstance`) for the life of the process so its renderer process stays up for the first
 *   real surface: a renderer lives only while some WebView uses it, so a destroyed warm-up
 *   would leave only the provider load (and its compiled code) warm, not the renderer.
 *   It is detached from any window (never added to a `ViewGroup`), so it cannot draw or
 *   intercept input, and it never reaches product content: no JS, no navigation, no page hooks.
 * - **Survives its renderer.** A kept WebView shares the app's one renderer process with every
 *   product WebView, and when that renderer dies Chromium kills the whole app unless *every*
 *   WebView on it handles `onRenderProcessGone`. So the warm instance does hold a
 *   [RaftDetachedWebViewClient]: a client with no product behaviour (it refuses every navigation
 *   and loads nothing) whose only job is that callback. It reports the death (shared
 *   `RaftWebViewRendererGone`), drops `warmInstance`, destroys the WebView and returns true. The
 *   warm-up is not redone: the provider stays loaded and the next product WebView starts a new
 *   renderer itself.
 * - **Never while hidden.** `new WebView(context)` loads the provider synchronously on the main
 *   thread; in a background process (cgrp=background, CPU-starved) that took tens of seconds and a
 *   broadcast arriving meanwhile (an FCM `c2dm RECEIVE`) hit a background ANR. So neither the
 *   warm-up start nor its main-idle construction step runs while the app is hidden
 *   ([onAppHidden]): it is parked (one slot, still single shot) and re-queued on the next main
 *   idle slot after [onAppShown].
 *
 * The warm-up does not change any security-relevant setting on the real surfaces: those are
 * applied per-instance in `SlockSandboxWebViewRenderView.configureWebView()`.
 */
internal object RaftAndroidWebViewWarmup {
    private const val LOG_TAG = "SlockWebViewWarmup"

    /** Surface name of the warm instance in renderer-death logs and tickets. */
    internal const val WARMUP_SURFACE = "warmup"

    /**
     * Test seam: production points at the real construction path. Tests replace this to count
     * attempts and to simulate a provider that throws, without needing a WebView on the JVM.
     */
    @Volatile
    internal var createWarmInstance: (Any?) -> Any = { context -> newWarmWebView(context as Context) }

    /**
     * Test seam: how a scheduled warm-up is dispatched. Production waits for the main looper's
     * next idle slot; tests substitute a synchronous runner.
     */
    @Volatile
    internal var dispatch: (() -> Unit) -> Boolean = ::dispatchOnMainIdle

    /**
     * Test seam: resolves the context a warm-up run receives. Production passes the application
     * context through; tests avoid touching a real `Context` (the JVM unit-test classpath has no
     * Android framework implementation). Typed `Any?` on purpose: production strong-types it to
     * `Context` at the [schedule] boundary, while tests may hand through an opaque sentinel.
     */
    @Volatile
    internal var resolveContext: (Any?) -> Any? = { context ->
        (context as Context).applicationContext ?: context
    }

    /**
     * Test seam: log sink. `android.util.Log` is a throwing stub on the JVM unit-test
     * classpath, so tests replace this; production keeps the real logger.
     */
    @Volatile
    internal var log: (String) -> Unit = { message -> Log.i(LOG_TAG, message) }

    /**
     * Test seam: the local diagnostics log for the renderer-death line (kept in the diagnostics
     * ring, unlike [log]). Tests replace it.
     */
    @Volatile
    internal var logWarn: (String) -> Unit = { message -> RaftAndroidLocalDiagnostics.recordLog("warn", LOG_TAG, message) }

    /**
     * Test seam for the opt-in asynchronous WebView provider startup path
     * ([AndroidWebContainerStartup.startUpAsync]).
     *
     * Contract: unless throwing an exception, every implementation MUST invoke `onCompleted`
     * (either synchronously or asynchronously), even when returning `false` (for example when
     * `AndroidWebContainerStartup.startUpAsync` is already `STARTING` or `READY`).
     */
    @Volatile
    internal var runAsyncStartup: (Any?, (Boolean, String?) -> Unit) -> Boolean = ::defaultRunAsyncStartup

    /**
     * Test seam resolving whether the current process should run off-main-thread
     * `WebViewCompat.startUpWebView` ahead of detached renderer warm-up (gated behind
     * `mobile_web_container_v1`, default OFF).
     */
    @Volatile
    internal var resolveAsyncStartupPreferred: () -> Boolean = { isRaftAndroidWebContainerEnabledSnapshot() }

    /**
     * Test seam: schedules a delayed step on the main looper (used when a previous same-package
     * process exited within [ANDROID_WEBVIEW_RECENT_EXIT_QUIET_WINDOW_MS] so the kernel can reap
     * any zombie holding Chromium's `AwDataDirLock`).
     */
    @Volatile
    internal var dispatchDelayed: (Long, () -> Unit) -> Boolean = ::dispatchOnMainDelayed

    /**
     * Test seam: computes any remaining warm-up delay (ms) after a recent same-package process
     * exit (`ApplicationExitInfo`, API 30+).
     */
    @Volatile
    internal var resolveRecentExitBackoffMillis: (Any?) -> Long = ::defaultRecentExitBackoffMillis

    /**
     * Test seam: wall-clock timestamp provider (ms) used with [AndroidHistoricalProcessExitDiagnostics].
     */
    @Volatile
    internal var currentTimeMillis: () -> Long = System::currentTimeMillis

    private fun defaultRecentExitBackoffMillis(@Suppress("UNUSED_PARAMETER") context: Any?): Long {
        val lastExitMs = AndroidHistoricalProcessExitDiagnostics.latestObservedExitTimestampMillis()
        return computeRecentProcessExitBackoffMillis(
            lastExitTimestampMillis = lastExitMs,
            nowMillis = currentTimeMillis(),
            quietWindowMillis = ANDROID_WEBVIEW_RECENT_EXIT_QUIET_WINDOW_MS,
        )
    }

    @Volatile
    internal var startWebContainerAsyncStartup: (
        context: Context,
        shouldRunUiThreadStartUpTasks: Boolean,
        onCompleted: (Boolean, String?) -> Unit,
    ) -> Boolean = { androidContext, runUiTasks, onCompleted ->
        AndroidWebContainerStartup.startUpAsync(
            context = androidContext,
            shouldRunUiThreadStartUpTasks = runUiTasks,
            telemetrySink = raftWebContainerTelemetrySink(),
            onCompleted = onCompleted,
        )
    }

    private fun defaultRunAsyncStartup(
        context: Any?,
        onCompleted: (Boolean, String?) -> Unit,
    ): Boolean {
        val androidContext = context as? Context
        if (androidContext == null) {
            onCompleted(false, "context_unavailable")
            return false
        }
        // Keep shouldRunUiThreadStartUpTasks = false: Chromium's internal StartupTasksRunner posts
        // AwDataDirLock onto the Main Looper outside any caller try/catch, which crashes cold
        // relaunches if a previous process is still a zombie holding the data directory lock.
        // Background provider/classloader preloading still runs off-main, while UI-thread WebView
        // initialization stays inside runWarmup's runCatching guard.
        return startWebContainerAsyncStartup(
            androidContext,
            false,
            onCompleted,
        )
    }

    private val attempted = AtomicBoolean(false)

    @Volatile
    private var warmInstance: Any? = null

    @Volatile
    private var appHidden: Boolean = false

    /**
     * The warm-up step that found the app hidden, parked until [onAppShown]. At most one: the
     * warm-up flow is linear (one start, one idle step), and taking it with `getAndSet(null)`
     * means a parked step runs at most once however visibility flaps.
     */
    private val deferredWhileHidden = AtomicReference<(() -> Unit)?>(null)

    /**
     * Test seams for pausing/resuming the detached warm WebView when the process moves to/from
     * background, preventing cached-process Chromium Binder IPC churn.
     */
    @Volatile
    internal var dispatchMain: (() -> Unit) -> Unit = ::dispatchOnMainThread

    @Volatile
    internal var pauseWarmInstance: (Any) -> Unit = { instance ->
        // Use per-WebView onPause() only (never process-global pauseTimers()): the warm WebView
        // runs with RENDERER_PRIORITY_WAIVED, so LMK may destroy it while hidden and leaving
        // process-global timers paused would freeze all future product WebViews in this process.
        (instance as? WebView)?.onPause()
    }

    @Volatile
    internal var resumeWarmInstance: (Any) -> Unit = { instance ->
        (instance as? WebView)?.onResume()
    }

    /** Test-only view of the kept instance. */
    internal val warmInstanceForTest: Any? get() = warmInstance

    /** The warm WebView: no settings beyond the defaults, a client that only survives its renderer. */
    internal fun newWarmWebView(context: Context): WebView =
        WebView(context).apply {
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_WAIVED, true)
            webViewClient = RaftDetachedWebViewClient(WARMUP_SURFACE) { view, detail -> onWarmRendererGone(view, detail) }
        }

    /**
     * Called when the app process has no visible activities. Pauses the detached warm WebView so a
     * cached process does not keep firing renderer Binder IPCs while Android tries to freeze it.
     */
    fun onAppHidden() {
        appHidden = true
        warmInstance ?: return
        runCatching {
            dispatchMain {
                if (appHidden) {
                    val current = warmInstance ?: return@dispatchMain
                    runCatching { pauseWarmInstance(current) }
                }
            }
        }
    }

    /** Called when any activity returns to the foreground; resumes the warm instance if still live. */
    fun onAppShown() {
        appHidden = false
        // Re-queue a warm-up step parked while hidden; it waits for the next main idle slot, so
        // the return to the foreground (Frame 1) never pays for it.
        runDeferredIfShown()
        warmInstance ?: return
        runCatching {
            dispatchMain {
                if (!appHidden) {
                    val current = warmInstance ?: return@dispatchMain
                    runCatching { resumeWarmInstance(current) }
                }
            }
        }
    }

    /**
     * The warm instance's renderer is gone: let it go (drop and destroy it). Main thread, from
     * [RaftDetachedWebViewClient.onRenderProcessGone], which returns true.
     */
    internal fun onWarmRendererGone(view: WebView?, detail: RenderProcessGoneDetail?) {
        val held = view != null && warmInstance === view
        if (held) warmInstance = null
        val didCrash = detail?.didCrash()
        val priority = detail?.rendererPriorityAtExit()
        runCatching { logWarn("webview_warmup released reason=render_process_gone didCrash=$didCrash priority=$priority held=$held") }
        runCatching { view?.destroy() }
    }

    /**
     * Schedules a one-shot warm-up on the next main-thread idle slot. Safe to call from any
     * thread and safe to call repeatedly; only the first call has an effect.
     *
     * When `mobile_web_container_v1` is active ([resolveAsyncStartupPreferred]), Chromium provider
     * initialization runs off the UI thread first via `WebViewCompat.startUpWebView` and queues the
     * detached warm renderer afterward (with automatic single-shot fallback on error).
     */
    fun schedule(context: Context) {
        scheduleInternal(context)
    }

    fun hasScheduled(): Boolean = attempted.get()

    /**
     * Test-only entry that mirrors [schedule] but takes an opaque context sentinel, so JVM unit
     * tests can drive the same gate and seams without an Android `Context` implementation.
     * Production code always goes through [schedule].
     */
    internal fun scheduleForTest(contextSentinel: Any?) {
        scheduleInternal(contextSentinel)
    }

    private fun scheduleInternal(contextSentinel: Any?) {
        if (!attempted.compareAndSet(false, true)) return
        val startedNs = System.nanoTime()
        if (appHidden) {
            deferUntilShown("schedule") { startWarmup(contextSentinel, startedNs) }
            return
        }
        startWarmup(contextSentinel, startedNs)
    }

    /**
     * Parks [step] until the app is shown again. Production calls this and [onAppShown] on the
     * main thread; the re-check covers a [schedule] from another thread racing [onAppShown].
     */
    private fun deferUntilShown(stage: String, step: () -> Unit) {
        deferredWhileHidden.set(step)
        runCatching { log("webview_warmup deferred reason=app_hidden stage=$stage") }
        runDeferredIfShown()
    }

    private fun runDeferredIfShown() {
        if (appHidden) return
        val step = deferredWhileHidden.getAndSet(null) ?: return
        runCatching { step() }
            .onFailure { error ->
                runCatching {
                    logWarn(
                        "webview_warmup skipped reason=deferred_exception errorType=" +
                            (error::class.simpleName ?: "unknown")
                    )
                }
            }
    }

    private fun startWarmup(contextSentinel: Any?, startedNs: Long) {
        val preferAsyncStartup = runCatching { resolveAsyncStartupPreferred() }.getOrDefault(false)
        if (!preferAsyncStartup) {
            queueDetachedWarmRenderer(contextSentinel, startedNs)
            return
        }
        val rendererQueued = AtomicBoolean(false)
        fun queueRendererOnce(resolvedContext: Any?, alreadyResolved: Boolean) {
            if (!rendererQueued.compareAndSet(false, true)) return
            queueDetachedWarmRenderer(resolvedContext, startedNs, alreadyResolved = alreadyResolved)
        }
        val resolved =
            runCatching { resolveContext(contextSentinel) }
                .getOrElse { error ->
                    runCatching {
                        logWarn(
                            "webview_async_startup status=exception errorType=${error::class.simpleName ?: "unknown"}",
                        )
                    }
                    queueRendererOnce(contextSentinel, alreadyResolved = false)
                    return
                }
        runCatching {
            runAsyncStartup(resolved) { success, errorReason ->
                val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
                if (success) {
                    runCatching { log("webview_async_startup status=ready elapsedMs=$elapsedMs") }
                } else {
                    runCatching { logWarn("webview_async_startup status=failed reason=${errorReason ?: "unknown"}") }
                }
                queueRendererOnce(resolved, alreadyResolved = true)
            }
        }.onFailure { error ->
            runCatching {
                logWarn(
                    "webview_async_startup status=exception errorType=${error::class.simpleName ?: "unknown"}",
                )
            }
            queueRendererOnce(resolved, alreadyResolved = true)
        }
    }

    private fun queueDetachedWarmRenderer(
        contextSentinel: Any?,
        startedNs: Long,
        alreadyResolved: Boolean = false,
        alreadyBackedOff: Boolean = false,
    ) {
        if (!alreadyBackedOff) {
            val backoffMs =
                runCatching { resolveRecentExitBackoffMillis(contextSentinel) }
                    .getOrDefault(0L)
                    .coerceIn(0L, ANDROID_WEBVIEW_RECENT_EXIT_QUIET_WINDOW_MS)
            if (backoffMs > 0L) {
                scheduleRecentExitBackoff(
                    backoffMs = backoffMs,
                    contextSentinel = contextSentinel,
                    startedNs = startedNs,
                    alreadyResolved = alreadyResolved,
                )
                return
            }
        }
        enqueueDetachedWarmRendererOnIdle(
            contextSentinel = contextSentinel,
            startedNs = startedNs,
            alreadyResolved = alreadyResolved,
            alreadyBackedOff = alreadyBackedOff,
        )
    }

    private fun scheduleRecentExitBackoff(
        backoffMs: Long,
        contextSentinel: Any?,
        startedNs: Long,
        alreadyResolved: Boolean,
    ) {
        runCatching { log("webview_warmup delayed reason=recent_process_exit delayMs=$backoffMs") }
        val scheduled =
            runCatching {
                dispatchDelayed(backoffMs) {
                    if (appHidden) {
                        deferUntilShown("recent_exit_backoff") {
                            enqueueDetachedWarmRendererOnIdle(
                                contextSentinel = contextSentinel,
                                startedNs = startedNs,
                                alreadyResolved = alreadyResolved,
                                alreadyBackedOff = true,
                            )
                        }
                        return@dispatchDelayed
                    }
                    enqueueDetachedWarmRendererOnIdle(
                        contextSentinel = contextSentinel,
                        startedNs = startedNs,
                        alreadyResolved = alreadyResolved,
                        alreadyBackedOff = true,
                    )
                }
            }.getOrElse { error ->
                runCatching {
                    logWarn(
                        "webview_warmup skipped reason=delay_exception errorType=" +
                            (error::class.simpleName ?: "unknown"),
                    )
                }
                return
            }
        if (!scheduled) {
            runCatching { log("webview_warmup skipped reason=delay_rejected") }
        }
    }

    private fun enqueueDetachedWarmRendererOnIdle(
        contextSentinel: Any?,
        startedNs: Long,
        alreadyResolved: Boolean,
        alreadyBackedOff: Boolean,
    ) {
        val queued =
            runCatching {
                dispatch {
                    // The idle slot can come long after scheduling: if the app went to the
                    // background meanwhile, constructing now would block a starved main thread.
                    if (appHidden) {
                        deferUntilShown("idle") {
                            enqueueDetachedWarmRendererOnIdle(
                                contextSentinel = contextSentinel,
                                startedNs = startedNs,
                                alreadyResolved = alreadyResolved,
                                alreadyBackedOff = alreadyBackedOff,
                            )
                        }
                        return@dispatch
                    }
                    // Re-check recent-exit backoff right before constructing if we haven't already
                    // waited it out: catches the case where off-main ApplicationExitInfo completed
                    // between Frame 1 schedule() and the main looper going idle.
                    if (!alreadyBackedOff) {
                        val lateBackoffMs =
                            runCatching { resolveRecentExitBackoffMillis(contextSentinel) }
                                .getOrDefault(0L)
                                .coerceIn(0L, ANDROID_WEBVIEW_RECENT_EXIT_QUIET_WINDOW_MS)
                        if (lateBackoffMs > 0L) {
                            scheduleRecentExitBackoff(
                                backoffMs = lateBackoffMs,
                                contextSentinel = contextSentinel,
                                startedNs = startedNs,
                                alreadyResolved = alreadyResolved,
                            )
                            return@dispatch
                        }
                    }
                    val targetContext =
                        if (alreadyResolved) {
                            contextSentinel
                        } else {
                            runCatching { resolveContext(contextSentinel) }
                                .getOrElse { error ->
                                    runCatching {
                                        log(
                                            "webview_warmup failed stage=resolve_context errorType=" +
                                                (error::class.simpleName ?: "unknown")
                                        )
                                    }
                                    return@dispatch
                                }
                        }
                    runWarmup(targetContext, startedNs)
                }
            }.getOrElse { error ->
                runCatching {
                    logWarn(
                        "webview_warmup skipped reason=dispatch_exception errorType=" +
                            (error::class.simpleName ?: "unknown")
                    )
                }
                return
            }
        if (!queued) {
            runCatching { log("webview_warmup skipped reason=post_rejected") }
        }
    }

    private fun runWarmup(context: Any?, startedNs: Long) {
        runCatching {
                val warm =
                    runCatching { createWarmInstance(context) }
                        .getOrElse { error ->
                            val isDataDirLock = isAndroidWebViewDataDirLockException(error)
                            val lockField = if (isDataDirLock) " reason=data_dir_lock" else ""
                            val message =
                                "webview_warmup failed stage=construct$lockField errorType=" +
                                    (error::class.simpleName ?: "unknown")
                            runCatching {
                                if (isDataDirLock) logWarn(message) else log(message)
                            }
                            return
                        }
                warmInstance = warm
                // Load an empty document so the provider completes its own bootstrap (and starts
                // the renderer), then keep the instance detached. Defaults only (no JS, no
                // navigation): this instance must never be able to reach product content.
                (warm as? WebView)?.loadUrl("about:blank")
                if (appHidden) {
                    runCatching { pauseWarmInstance(warm) }
                }
                val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
                runCatching { log("webview_warmup completed elapsedMs=$elapsedMs") }
            }
            .onFailure { error ->
                runCatching {
                    log(
                        "webview_warmup failed stage=load errorType=" +
                            (error::class.simpleName ?: "unknown")
                    )
                }
            }
    }

    /** Test-only: restore the single-shot gate and drop the warmed instance. */
    internal fun resetForTest() {
        attempted.set(false)
        warmInstance = null
        appHidden = false
        deferredWhileHidden.set(null)
        createWarmInstance = { context -> newWarmWebView(context as Context) }
        dispatch = ::dispatchOnMainIdle
        dispatchDelayed = ::dispatchOnMainDelayed
        dispatchMain = ::dispatchOnMainThread
        resolveRecentExitBackoffMillis = ::defaultRecentExitBackoffMillis
        currentTimeMillis = System::currentTimeMillis
        pauseWarmInstance = { instance -> (instance as? WebView)?.onPause() }
        resumeWarmInstance = { instance -> (instance as? WebView)?.onResume() }
        resolveContext = { context -> (context as Context).applicationContext ?: context }
        log = { message -> Log.i(LOG_TAG, message) }
        logWarn = { message -> RaftAndroidLocalDiagnostics.recordLog("warn", LOG_TAG, message) }
        runAsyncStartup = ::defaultRunAsyncStartup
        startWebContainerAsyncStartup = { androidContext, runUiTasks, onCompleted ->
            AndroidWebContainerStartup.startUpAsync(
                context = androidContext,
                shouldRunUiThreadStartUpTasks = runUiTasks,
                telemetrySink = raftWebContainerTelemetrySink(),
                onCompleted = onCompleted,
            )
        }
        resolveAsyncStartupPreferred = { isRaftAndroidWebContainerEnabledSnapshot() }
    }

    private fun dispatchOnMainThread(task: () -> Unit) {
        val mainLooper = Looper.getMainLooper()
        if (Looper.myLooper() == mainLooper) {
            task()
        } else {
            Handler(mainLooper).post(task)
        }
    }

    private fun dispatchOnMainDelayed(delayMs: Long, task: () -> Unit): Boolean =
        Handler(Looper.getMainLooper()).postDelayed(task, delayMs)

    /** Runs [task] once, the next time the main looper has nothing due. Any thread. */
    private fun dispatchOnMainIdle(task: () -> Unit): Boolean {
        Looper.getMainLooper().queue.addIdleHandler(
            MessageQueue.IdleHandler {
                task()
                false
            }
        )
        return true
    }
}
