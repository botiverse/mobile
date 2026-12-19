package build.raft.app

import build.raft.app.nav.RaftAppShellTraceSurfaceRegistry
import build.raft.app.nav.appShellTraceSurfaceOf
import build.raft.app.nav.raftPageTraceSurfaceOf
import build.raft.app.network.installIosRaftUserAgentDevice
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.shell.RAFT_APP_SHELL_SERVER_PAGE_TAB
import build.raft.app.shell.RaftHostWindowInsets
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import build.raft.app.data.RaftAppAppearanceRuntime
import build.raft.app.data.RaftFrameMetricsTraceReporter
import build.raft.app.data.RaftStoreThreading
import build.raft.app.compat.pager.RaftPageRegistry
import build.raft.app.image.RaftImageHost
import build.raft.app.image.RaftManagedImageRead
import build.raft.app.image.RaftManagedImageReader
import build.raft.app.voice.RaftIosGameControllerPushToTalkObserver
import build.raft.designsystem.components.RaftModifierCounters
import build.raft.designsystem.theme.RaftPointerInputState
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ReportUnhandledExceptionHook
import kotlin.native.getStackTraceAddresses
import kotlin.native.setUnhandledExceptionHook
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.UIKit.UIScreen
import platform.UIKit.UIUserInterfaceStyle
import platform.posix.memcpy

/**
 * Implemented by the iOS app (Swift, `RaftIosAvatarCacheHost`): the committed bytes of one managed
 * avatar render read (`slock-avatar-render-v1:` models), matched exactly on slot, commit identity
 * and model revision, or null when the durable store has no such entry (or reads are held).
 * Called off the main thread.
 */
interface RaftIosManagedImageStore {
    fun readManagedImage(
        nativePartitionKey: String,
        nativeSubjectKey: String,
        nativeBytesKey: String,
        commitGeneration: Long,
        commitNonce: String,
        modelRevision: Long,
    ): RaftIosManagedImageBytes?
}

/**
 * Implemented by the iOS app (Swift, `RaftIosUnhandledExceptionRecorder`): records a Kotlin
 * unhandled exception before the process terminates. Called on the thread that threw, possibly
 * not the main thread; must not throw and must not block on the main thread.
 */
interface RaftIosUnhandledExceptionSink {
    /** Synchronously into the durable diagnostics log (`RaftIosDiagnosticsRecordUnhandledException`). */
    fun recordUnhandledException(reason: String, stack: String)

    /**
     * For the Hands crash report (`RaftIosHandsRecordUnhandledException`, Hands iOS SDK 0.3.0
     * `recordUnhandledExceptionWithType:message:stackAddresses:`): the innermost cause's qualified
     * [type], its [message] with user content removed ([raftHandsUnhandledExceptionMessage]) and
     * its raw [stackAddresses], innermost first. Hands attaches it to the crash report only when
     * this thread aborts within a few seconds, so it is called last, right before the abort.
     */
    fun recordHandsUnhandledException(type: String, message: String?, stackAddresses: List<Long>)
}

/** One managed avatar read: the stored bytes and their sniffed content type. */
class RaftIosManagedImageBytes(
    val bytes: NSData,
    val contentType: String?,
)

/**
 * The iOS host hooks :shared's CMP runtime reads, installed once at app start (`iOSApp.init`),
 * before the first page is created. The iOS counterpart of Android's `RaftApplication`
 * `RaftPageRegistry.install()` + `RaftAndroidHostHooks.install`:
 *
 * - [RaftPageRegistry.install]: every :shared page renders through `RaftCmpRoot`, and the Raft
 *   Coil image loader becomes the singleton.
 * - [RaftImageHost.managedImageReader]: managed avatar bytes from the app's durable avatar store
 *   ([managedImages]; the Kuikly image handler read the same store through `imageForRenderModel:`).
 *
 * - Kotlin unhandled exceptions: forwarded to [unhandledExceptions] (the Kuikly render controller's
 *   `onUnhandledException` used to record them), then the runtime terminates as before.
 *
 * The sandbox WebView (`RaftIosSandboxWebView`) and the video player (`RaftVideoPlayer`) need no
 * host hooks on iOS: the release notes document cache was Android-only.
 */
object RaftIosHostHooks {
    private const val TAG_VERIFY = "SlockKuiklyVerify"

    private var installed = false
    private var storeThreadingVerificationInstalled = false

    /**
     * Installs or clears the Debug-only `RaftStoreThreading` violation guard (`#wg-mobile-sync:#532`,
     * matching Android's `BasePager.configureStoreThreadVerification` under `BuildConfig.DEBUG`).
     *
     * iOS app startup calls this ONLY inside `#if DEBUG` (after `RaftIosSharedLogBridge.install()`),
     * so Release builds never install a handler and keep `RaftStoreThreading.violationHandler == null`
     * (zero runtime overhead in Release). Idempotent when already installed.
     */
    fun installDebugStoreThreadingVerification(debugBuild: Boolean) {
        if (!debugBuild) {
            RaftStoreThreading.installViolationHandler(null)
            storeThreadingVerificationInstalled = false
            return
        }
        if (storeThreadingVerificationInstalled && RaftStoreThreading.violationHandler != null) return
        storeThreadingVerificationInstalled = true
        RaftStoreThreading.installViolationHandler { violation ->
            raftLogError(TAG_VERIFY, violation.toString())
        }
        raftLogInfo(TAG_VERIFY, "store_verify_enabled")
    }

    /**
     * A page controller went away: drop its window-inset snapshot (keyed `ios:page:<uuid>`, see
     * `RaftPageViewController`). Main thread only.
     */
    fun forgetPageWindowInsets(windowId: String) {
        RaftHostWindowInsets.remove(windowId)
    }

    /**
     * Resolves the allowlisted nav-transition surface (`from_surface` / `to_surface`) for an iOS
     * page controller (#proj-mobile:#685): live shell tab from [RaftAppShellTraceSurfaceRegistry]
     * (falling back to [shellInitialTab]) for `compose_slock_app_shell`, or static route surface
     * for `compose_thread` / `compose_app_shell_server_page`. Main thread only.
     */
    fun navTraceSurface(
        pageName: String,
        threadPayloadJson: String?,
        serverPageTab: String?,
        shellInitialTab: String?,
        windowId: String?,
    ): String? {
        if (pageName == RAFT_APP_SHELL_PAGE) {
            return RaftAppShellTraceSurfaceRegistry.surfaceForWindow(windowId)
                ?: appShellTraceSurfaceOf(
                    selectedTab = shellInitialTab?.trim()?.takeIf { it.isNotEmpty() } ?: "home",
                )
        }
        val pageData =
            buildMap {
                threadPayloadJson?.takeIf { it.isNotBlank() }?.let { put("payload", JsonPrimitive(it)) }
                serverPageTab?.takeIf { it.isNotBlank() }?.let { put(RAFT_APP_SHELL_SERVER_PAGE_TAB, JsonPrimitive(it)) }
            }
        return raftPageTraceSurfaceOf(pageName, JsonObject(pageData))
    }

    /** Drops the per-window app-shell trace surface when its view controller goes away. Main thread only. */
    fun forgetAppShellNavTraceSurface(windowId: String) {
        RaftAppShellTraceSurfaceRegistry.forget(windowId)
    }

    /**
     * Installs the iOS host's scroll-session edge sink for [RaftScrollFrameSignal] so
     * `RaftIosDisplayLinkJankTracker` can measure `mobile.frames.scroll` sessions with parity to
     * Android's `RaftScrollFrameProbe`. Main thread only.
     */
    fun installScrollFrameSignalSink(sink: (list: String, scrolling: Boolean) -> Unit) {
        RaftScrollFrameSignal.sink = sink
    }

    /** Reports one finished iOS scroll frame-metrics session to ScopeDB (`mobile.frames.scroll`). */
    fun reportScrollFrameTrace(
        page: String,
        list: String,
        reason: String,
        firstFrameMs: Long,
        durationMs: Long,
        frames: Int,
        jankFrames: Int,
        longestFrameMs: Long,
        p95FrameMs: Long,
        frameIntervalNanos: Long,
        endFrameIntervalNanos: Long,
        skippedSessions: Int,
        skippedJankFrames: Int,
        skippedLongestFrameMs: Long,
        deviceModel: String?,
        osVersion: String?,
    ) {
        RaftFrameMetricsTraceReporter.reportScroll(
            page = page,
            list = list,
            reason = reason,
            firstFrameMs = firstFrameMs,
            durationMs = durationMs,
            frames = frames,
            jankFrames = jankFrames,
            longestFrameMs = longestFrameMs,
            p95FrameMs = p95FrameMs,
            frameIntervalNanos = frameIntervalNanos,
            endFrameIntervalNanos = endFrameIntervalNanos,
            skippedSessions = skippedSessions,
            skippedJankFrames = skippedJankFrames,
            skippedLongestFrameMs = skippedLongestFrameMs,
            deviceModel = deviceModel,
            osVersion = osVersion,
        )
    }

    /** Flushes throttled iOS scroll sessions that hit jank when pausing (`reason = "paused_skipped"`). */
    fun reportScrollSkippedFlushFrameTrace(
        page: String,
        list: String,
        skippedSessions: Int,
        skippedJankFrames: Int,
        skippedLongestFrameMs: Long,
        deviceModel: String?,
        osVersion: String?,
    ) {
        RaftFrameMetricsTraceReporter.reportScrollSkippedFlush(
            page = page,
            list = list,
            skippedSessions = skippedSessions,
            skippedJankFrames = skippedJankFrames,
            skippedLongestFrameMs = skippedLongestFrameMs,
            deviceModel = deviceModel,
            osVersion = osVersion,
        )
    }

    /** Reports one iOS foreground-return frame window to ScopeDB (`mobile.frames.resume`). */
    fun reportResumeFrameTrace(
        page: String,
        reason: String,
        backgroundMs: Long,
        startToResumeMs: Long,
        firstFrameMs: Long,
        windowMs: Long,
        frames: Int,
        jankFrames: Int,
        blockedMs: Long,
        longestFrameMs: Long,
        frameIntervalNanos: Long,
        deviceModel: String?,
        osVersion: String?,
    ) {
        RaftFrameMetricsTraceReporter.reportResume(
            page = page,
            reason = reason,
            backgroundMs = backgroundMs,
            startToResumeMs = startToResumeMs,
            firstFrameMs = firstFrameMs,
            windowMs = windowMs,
            frames = frames,
            jankFrames = jankFrames,
            blockedMs = blockedMs,
            longestFrameMs = longestFrameMs,
            frameIntervalNanos = frameIntervalNanos,
            deviceModel = deviceModel,
            osVersion = osVersion,
        )
    }

    /** Reports one iOS page push/pop transition to ScopeDB (`mobile.frames.nav_transition`). */
    fun reportNavTransitionFrameTrace(
        navKind: String,
        outcome: String,
        fromPage: String,
        toPage: String,
        firstFrameMs: Long,
        durationMs: Long,
        frames: Int,
        jankFrames: Int,
        longestFrameMs: Long,
        p95FrameMs: Long,
        frameIntervalNanos: Long,
        endFrameIntervalNanos: Long,
        deviceModel: String?,
        osVersion: String?,
        fromSurface: String? = null,
        toSurface: String? = null,
    ) {
        RaftFrameMetricsTraceReporter.reportNavTransition(
            navKind = navKind,
            outcome = outcome,
            fromPage = fromPage,
            toPage = toPage,
            firstFrameMs = firstFrameMs,
            durationMs = durationMs,
            frames = frames,
            jankFrames = jankFrames,
            longestFrameMs = longestFrameMs,
            p95FrameMs = p95FrameMs,
            frameIntervalNanos = frameIntervalNanos,
            endFrameIntervalNanos = endFrameIntervalNanos,
            deviceModel = deviceModel,
            osVersion = osVersion,
            fromSurface = fromSurface,
            toSurface = toSurface,
        )
    }

    /**
     * Turns the design system's modifier node counters ([RaftModifierCounters]) on for the rest of
     * the process. The iOS host calls it when the launch asked for the performance trace
     * (`RaftIosPerformanceTraceSwitch`), as Android turns them on with its performance trace ring;
     * off, each DS modifier element pays one flag read. Main thread only.
     */
    fun enableDsNodeCounters() {
        RaftModifierCounters.enabled = true
    }

    /**
     * The `SlockPerf` lines for the design system's modifier node work since the counters were
     * turned on, for [route] (the route being left), or none while they are off. The same lines
     * Android's `RaftPerformanceDiagnostics` logs (#proj-mobile:#548). Main thread only.
     */
    fun dsNodeCounterLines(route: String): List<String> {
        if (!RaftModifierCounters.enabled) return emptyList()
        return raftDsNodeCounterLines(
            route = route,
            summaryLine = RaftModifierCounters.summaryLine(),
            componentLines = RaftModifierCounters.componentLines(),
        )
    }

    /** Main thread only. Idempotent. */
    fun install(
        managedImages: RaftIosManagedImageStore?,
        unhandledExceptions: RaftIosUnhandledExceptionSink?,
    ) {
        if (installed) return
        installed = true
        if (unhandledExceptions != null) installUnhandledExceptionHook(unhandledExceptions)
        RaftPageRegistry.install()
        installRaftIosProductEventsLifecycle()
        // One spare WKWebView a moment after launch, for the first in-app web page (nothing waits for it).
        RaftIosWebViewSpare.schedule()
        // iPhone vs iPad in the User-Agent: the server's product-event `$device_type` comes from it.
        installIosRaftUserAgentDevice()
        // The iPad app on a Mac has no touch screen: desktop control metrics from the first page.
        if (raftPlatformIsiOSAppOnMac()) RaftPointerInputState.assumeNoTouchScreen()
        // An attached hardware keyboard (iPad): the "Enter sends" default and the keyboard inset follow it.
        RaftIosHardwareKeyboardState.install()
        // An attached hardware mouse or trackpad (iPad): pointer drag-to-select follows it.
        RaftIosHardwarePointerState.install()
        // OS game controller push-to-talk (GameController.framework, zero CoreBluetooth / zero polling).
        RaftIosGameControllerPushToTalkObserver.install()
        // Settings > Appearance > Theme: the app-scope stores are installed (RaftIosAppScopeMMKV)
        // before these hooks, so the stored choice applies before the first page composes.
        RaftAppAppearanceRuntime.onSystemDarkChanged(
            UIScreen.mainScreen.traitCollection.userInterfaceStyle == UIUserInterfaceStyle.UIUserInterfaceStyleDark
        )
        RaftAppAppearanceRuntime.ensureLoaded()
        if (managedImages != null) {
            RaftImageHost.managedImageReader =
                RaftManagedImageReader { descriptor ->
                    withContext(Dispatchers.Default) {
                        val read =
                            managedImages.readManagedImage(
                                nativePartitionKey = descriptor.slot.nativePartitionKey,
                                nativeSubjectKey = descriptor.slot.nativeSubjectKey,
                                nativeBytesKey = descriptor.slot.nativeBytesKey,
                                commitGeneration = descriptor.commitIdentity.commitGeneration,
                                commitNonce = descriptor.commitIdentity.nonce,
                                modelRevision = descriptor.modelRevision,
                            ) ?: return@withContext null
                        val bytes = read.bytes.toRaftHostByteArray()
                        if (bytes.isEmpty()) return@withContext null
                        RaftManagedImageRead(bytes = bytes, contentType = read.contentType)
                    }
                }
        }
    }
}

/**
 * The DS node counter lines (cumulative: diff two snapshots for a span): `ds_nodes route=<route left>
 * ds_node_updates_count=… ds_node_creates_count=…`, then one `ds_node component=<modifier>
 * creates=… updates=…` per modifier that did any work.
 */
internal fun raftDsNodeCounterLines(
    route: String,
    summaryLine: String,
    componentLines: List<String>,
): List<String> =
    buildList {
        add("ds_nodes route=$route $summaryLine")
        componentLines.forEach { add("ds_node $it") }
    }

/**
 * Records every Kotlin unhandled exception through [sink] (the diagnostics line, then the Hands
 * crash exception), then hands it to the previously installed hook (if any). Returning from the
 * hook lets the Kotlin/Native runtime terminate the process as it would have without a hook, on
 * this same thread, so this only adds records.
 */
@OptIn(ExperimentalNativeApi::class)
private fun installUnhandledExceptionHook(sink: RaftIosUnhandledExceptionSink) {
    var previous: ReportUnhandledExceptionHook? = null
    previous =
        setUnhandledExceptionHook { throwable ->
            try {
                // Clipped reason + compacted frames (head and tail of a long stack): one diagnostics line.
                val record = raftUnhandledExceptionRecord(throwable, throwable::class.qualifiedName.orEmpty())
                sink.recordUnhandledException(reason = record.reason, stack = record.stack)
            } catch (_: Throwable) {
                // Recording is best effort; never mask the original exception.
            }
            try {
                // After the diagnostics write (which may wait up to 2 s): Hands keeps the exception
                // only when the abort follows within a few seconds on this thread.
                val root = raftUnhandledExceptionRootCause(throwable)
                sink.recordHandsUnhandledException(
                    type = root::class.qualifiedName ?: "kotlin.Throwable",
                    message = raftHandsUnhandledExceptionMessage(root.message),
                    stackAddresses = root.getStackTraceAddresses(),
                )
            } catch (_: Throwable) {
                // Best effort, as above.
            }
            previous?.invoke(throwable)
        }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toRaftHostByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    val out = ByteArray(size)
    out.usePinned { pinned -> memcpy(pinned.addressOf(0), bytes, length) }
    return out
}
