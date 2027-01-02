package build.raft.app

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Bundle
import java.util.concurrent.atomic.AtomicBoolean
import build.raft.webcontainer.WebContainerAndroidAudioPermissionBridge
import build.raft.webcontainer.WebContainerAndroidKeepAlive
import build.raft.app.cmp.RaftCmpRouter
import build.raft.app.compat.pager.RaftPageRegistry
import build.raft.app.core.data.installAndroidAppScopePlatformFileResolver
import build.raft.app.core.data.installAndroidAppScopeVideoCompressor
import build.raft.app.core.data.auth.androidMMKVAuthKeyValueStore
import build.raft.app.core.data.auth.installAndroidAppScopeSharedKeyValueStores
import build.raft.app.core.data.diagnostics.AndroidSystemKillReporter
import build.raft.app.core.data.diagnostics.RaftAndroidBackgroundKillNoticeHost
import build.raft.app.core.data.diagnostics.RaftAndroidLocalDiagnostics
import build.raft.app.core.data.diagnostics.RaftHandsLaunchUploads
import build.raft.app.core.data.diagnostics.RaftProcessStartInfo
import build.raft.app.core.data.diagnostics.RaftStartupPhaseMarker
import build.raft.app.core.data.diagnostics.RaftWebViewRendererGoneReporter
import build.raft.app.data.raftClearLegacyFontPreference
import build.hands.update.HandsCrash
import build.raft.app.shared.AndroidAppScopeRealtimeOwner
import build.raft.app.shared.AndroidDynamicShortcutCoordinator
import build.raft.app.shared.AndroidRealtimeKeepAliveController
import build.raft.app.shared.RaftAndroidHostHooks
import build.raft.app.shared.RaftAndroidInstallReferrer
import build.raft.app.shared.RaftAndroidStoreReview
import build.raft.app.shared.RaftAndroidNightMode
import build.raft.app.shared.RaftBuildStamp
import build.raft.app.shared.handsEffectiveReleaseChannelForRuntime
import build.raft.app.shared.installAndroidEarlyAccessPolicyHost
import build.raft.app.shared.ProcessAndroidAttachmentMediaStoreCleanup
import build.raft.app.shared.ProcessAndroidAttachmentPublicDownloads
import build.raft.app.shared.installAndroidThreadComposerTemporaryFileRetirement
import build.raft.app.shared.isAndroidSystemDark
import build.raft.app.data.KeyValueAuthSessionStore
import build.raft.app.data.RaftAppAppearanceRuntime
import build.raft.app.data.RaftAuthSessionState
import build.raft.app.data.RaftPushDeliveryTrace
import build.raft.app.data.VoiceDictationPlatformPorts
import build.raft.app.data.installAndroidAppScopeEventBus
import build.raft.app.data.sessionOrNull
import build.raft.app.network.installAndroidRaftAppIdentity
import build.raft.app.network.installAndroidRaftUserAgentDevice
import build.raft.app.push.AndroidPushDeliveryTracker
import build.raft.app.push.AndroidPushRegistration
import kotlinx.coroutines.runBlocking

class RaftApplication : Application() {
    /** Native Android dictation audio source + Opus encoder factory, injected at [RaftCmpActivity]. */
    internal var voiceDictationPlatformPorts: VoiceDictationPlatformPorts = VoiceDictationPlatformPorts.Empty
        private set

    private val uiInitialized = AtomicBoolean(false)

    @Volatile
    private var initialSignedOut: Boolean = false

    @Volatile
    private var effectiveHandsChannelForProcess: String? = null

    override fun attachBaseContext(base: Context) {
        installCoroutineWorkerKeepAlive()
        super.attachBaseContext(base)
        // Before ContentProvider init and onCreate, so an ANR or system kill anywhere in startup
        // still records which build exited (RaftBuildStamp).
        RaftBuildStamp.stampProcess(base, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong())
        // How far this process gets through startup, for the next launch's exit report (#250).
        RaftStartupPhaseMarker.start(base.filesDir, Application.getProcessName().orEmpty())
    }

    override fun onCreate() {
        super.onCreate()
        // Android 15+: why the system started this process (push, service, broadcast, job, launcher...),
        // into this process's startup record for the next launch's exit report (#wg-mobile-feedback:#382).
        // Read on the marker's writer thread, first thing, so a process killed seconds later still has it.
        RaftProcessStartInfo.capture(this, RaftStartupPhaseMarker.backgroundExecutor)
        // Debug build flag used by BridgeAuth & trace sampling (in-memory only, zero I/O).
        RaftCmpRouter.configure(debugBuild = BuildConfig.DEBUG)
        // Composer-draft timing lines for the draft-kill acceptance (task #246): debuggable
        // builds only; release and Play never install the logcat sink.
        if (BuildConfig.DEBUG) {
            RaftDraftTimingLogcat.install(
                buildConfigDebug = BuildConfig.DEBUG,
                appDebuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0,
            )
        }
        // Download centre notifications attach when the centre is first used, not at startup.
        val application = this
        build.raft.app.downloads.RaftDownloadCenterProcess.onCreated = { center ->
            build.raft.app.shared.RaftDownloadNotifications.attach(application, center)
        }
        recordCoroutineWorkerKeepAliveDiagnostics()
        // Keep Application.onCreate() thin for headless background starts (OEM preloads, push,
        // widgets, jobs): UI-only modules, Play Install Referrer, dynamic shortcuts, realtime
        // connectivity owner, and launch/exit uploaders defer until the first Activity
        // (ensureUiInitialized) or on-demand background entry points (#wg-mobile-feedback:#382).
        RaftAndroidLocalDiagnostics.init(this)
        installAndroidRaftAppIdentity(
            name = "Raft",
            version = BuildConfig.VERSION_NAME,
            buildNumber = BuildConfig.VERSION_CODE.toString(),
            buildType = BuildConfig.BUILD_TYPE
        )
        // Phone vs tablet in the User-Agent (`Mobile` on phones): the server's product-event
        // `$device_type` comes from it.
        installAndroidRaftUserAgentDevice(this)
        installRaftPlatformLogRecordSink { record ->
            when (record.hint) {
                RaftPlatformLogHint.AuthCritical ->
                    RaftAndroidLocalDiagnostics.recordCriticalLog(record.level, record.tag, record.message)
                RaftPlatformLogHint.None ->
                    // Shared lines were already admitted by the shared RaftDiagnosticsVolumePolicy.
                    RaftAndroidLocalDiagnostics.recordSharedLog(
                        record.level,
                        record.tag,
                        record.message,
                        record.persist,
                        recent = record.recent,
                    )
            }
        }
        installAndroidAppScopeSharedKeyValueStores(this)
        AndroidPushDeliveryTracker.install(this)
        installAndroidAppScopeEventBus(this)
        // The one main-thread `runBlocking` on the auth-session lock that stays (allowlisted in
        // scripts/ci/check_source_constraints.py). The #3823 deadlock needs a Main-dispatched
        // coroutine already queued on the lock; here the main looper has not run a single message
        // yet (no Activity, Service, receiver or composition exists), and nothing installed above
        // starts a Main.immediate coroutine that reads the session, so a holder on another thread
        // releases to this caller's event loop. It stays synchronous on purpose: the cloned-install
        // id must be discarded and the diagnostics user context set before HandsCrash and any
        // Activity start. Do not add Main/Main.immediate session readers above this line.
        val initialSessionState =
            runCatching {
                runBlocking {
                    val authStore = KeyValueAuthSessionStore(androidMMKVAuthKeyValueStore(this@RaftApplication))
                    // A restored/cloned install may carry an installation id without its session.
                    authStore.discardAuthInstallationIdWithoutSession()
                    authStore.readSessionState()
                }
            }.getOrNull()
        if (initialSessionState is RaftAuthSessionState.SignedOut) {
            initialSignedOut = true
            RaftPushDeliveryTrace.onSignedOut()
        }
        initialSessionState?.sessionOrNull?.let { session ->
            RaftPushDeliveryTrace.setKnownAccountHint(
                accountId = session.user.id,
                serverId = session.currentServerId,
            )
            RaftAndroidLocalDiagnostics.updateUserContext(
                context = this,
                userId = session.user.id,
                selectedServerId = session.currentServerId,
                selectedServerSlug = session.selectedServerSlug
            )
        }
        // Keep our `raft-build` stamp (AndroidSystemKillReporter reads it); the SDK's ANR
        // reporter reads it too, so it need not rewrite it to its own `hands-build` format.
        HandsCrash.setAnrBuildStampingEnabled(false)
        val effectiveHandsChannel = handsEffectiveReleaseChannelForRuntime(this)
        effectiveHandsChannelForProcess = effectiveHandsChannel
        HandsCrash.install(
            context = this,
            baseUrl = BuildConfig.HANDS_BASE_URL,
            appSlug = BuildConfig.HANDS_APP_SLUG,
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE.toLong(),
            channel = effectiveHandsChannel,
            clientKey = BuildConfig.HANDS_CLIENT_KEY,
            // ANRs are filed with the hung build, read from each exit's RaftBuildStamp.
            // `captureAnrStacks = true` (hands-android-sdk 0.17.0, #proj-mobile-release:#93/#94)
            // stores a foreground >5s main-thread stall stack under noBackupFilesDir/hands-anr-stacks/
            // and attaches it only when the next launch sees a confirmed REASON_ANR exit without a
            // system trace (e.g. Samsung OEMs). Uploads remain gated by RaftHandsLaunchUploads.
            // Keep UpdateChecker's `dexMetadataInstallEnabled` at its default false (#proj-mobile-release:#88).
            captureAnrs = true,
            captureAnrStacks = true,
            // RAFT_PRIVACY_MODE: the SDK records as before, but its launch uploads (device ping,
            // crashes, ANRs, native crashes) are run by RaftHandsLaunchUploads, only once every
            // signed-in server answered privacy mode off. Release-health sessions (sent to Hands as
            // they happen) stay off: they come only with Hands.install(trackSessions = true), which
            // this app does not call, and the SDK (0.14.3) cannot start them after install.
            uploadOnLaunch = false,
            reportDeviceAnalytics = false,
            extraContext = {
                RaftAndroidLocalDiagnostics.exportRecentDiagnosticsText(this)
            }
        )
        // Chain ahead of HandsCrash's default uncaught-exception handler so buffered diagnostic
        // log lines reach disk synchronously before HandsCrash collects crash context.
        RaftAndroidLocalDiagnostics.installUncaughtExceptionFlushHandler()
        RaftStartupPhaseMarker.reached(RaftStartupPhaseMarker.Phase.ApplicationCreated)
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                    ensureUiInitialized(activity)
                }
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                    RaftStartupPhaseMarker.reached(RaftStartupPhaseMarker.Phase.ActivityCreated)
                    startActivityHousekeeping()
                }
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    /**
     * Once per process, from [ActivityLifecycleCallbacks.onActivityPreCreated] (before the first
     * Activity's `onCreate` runs, supported on all builds since `minSdk = 29`). Headless background
     * starts (OEM preloads, cold push delivery, widgets) skip all of this work (#wg-mobile-feedback:#382).
     */
    private fun ensureUiInitialized(firstActivity: Activity) {
        if (!uiInitialized.compareAndSet(false, true)) return
        // Page routing, host hooks, and UI media/permission bridges.
        RaftPageRegistry.install()
        RaftAndroidHostHooks.install(this)
        // RECORD_AUDIO runtime permission bridge for composer voice dictation and own-origin WebView audio capture.
        AndroidRecordAudioPermissionBridge.install(this)
        // Agent voice call (Codex Realtime over WebRTC): the platform transport; WebRTC loads on the first call.
        installAndroidCodexRealtimeTransport(this)
        // Native PCM16 microphone recorder + MediaCodec Opus encoder for composer streaming voice dictation (#wg-mobile-sync:#334).
        voiceDictationPlatformPorts = AndroidVoiceDictationAudioRecorder.createPlatformPorts(this)
        // Own-origin Android WebView audio-capture permission hook (#proj-workspace:#463).
        WebContainerAndroidAudioPermissionBridge.requester = { appContext ->
            AndroidRecordAudioPermissionBridge.ensureRecordAudioPermission(appContext)
        }
        // The Google Play rating prompt for RaftRatingPrompt (`play` builds only).
        RaftAndroidStoreReview.install(this)
        // The install channel the minimum build gate asks: Hands (APK builds) or Google Play (`play`).
        build.raft.app.shared.RaftAndroidInstallChannels.install(this)
        // Alpha builds default the Navigation 3 page stack on; set before any window reads it.
        build.raft.app.nav.RaftNav3StackFlag.buildDefaultOn = BuildConfig.NAV3_STACK_DEFAULT_ON
        // Local Android background-kill whitelist guidance host.
        RaftAndroidBackgroundKillNoticeHost.install(this)
        // Settings > Appearance > Theme, applied before the first Activity creates its theme/window.
        RaftAppAppearanceRuntime.onSystemDarkChanged(isAndroidSystemDark(resources.configuration.uiMode))
        RaftAppAppearanceRuntime.ensureLoaded()
        // The window theme follows that choice (DayNight Theme.Raft): pass firstActivity so API 29-30
        // rebases its theme immediately before firstActivity.onCreate() runs.
        RaftAndroidNightMode.install(this, firstActivity = firstActivity)
        // The font picker is gone (the design system fixes the faces); drop its stored choice.
        raftClearLegacyFontPreference()
        installAndroidAppScopePlatformFileResolver(this)
        installAndroidAppScopeVideoCompressor(this)
        installAndroidThreadComposerTemporaryFileRetirement(this)
        installAndroidExternalShareInbox(this)
        AndroidDynamicShortcutCoordinator.install(this)
        if (initialSignedOut) {
            AndroidDynamicShortcutCoordinator.clear("cold_start_signed_out")
        }
        AndroidAppScopeRealtimeOwner.install(this)
        installAndroidEarlyAccessPolicyHost(this)
        // Async / background startup work deferred out of headless preloads (off main thread).
        build.raft.app.shared.RaftNotificationChannels.ensureAllAsync(this)
        AndroidPushRegistration.start(this)
        AndroidRealtimeKeepAliveController.installNoPlayServicesFallback(this)
        // Install source (Play Install Referrer), read once per install on a background thread;
        // reported once after the first sign-in (RaftInstallSourceReport).
        RaftAndroidInstallReferrer.start(this)
        val effectiveHandsChannel = effectiveHandsChannelForProcess ?: handsEffectiveReleaseChannelForRuntime(this)
        RaftHandsLaunchUploads.start(
            context = this,
            baseUrl = BuildConfig.HANDS_BASE_URL,
            appSlug = BuildConfig.HANDS_APP_SLUG,
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE.toLong(),
            channel = effectiveHandsChannel,
            clientKey = BuildConfig.HANDS_CLIENT_KEY,
        )
        // System kills (low memory, freezer, OEM `reason=other`) leave no crash for HandsCrash to
        // catch; report the ones the user saw as crash tickets (ANRs stay with HandsCrash). Sent
        // only once every signed-in server answered privacy mode off (RaftServicesPrivacyGate).
        AndroidSystemKillReporter.start(
            context = this,
            baseUrl = BuildConfig.HANDS_BASE_URL,
            appSlug = BuildConfig.HANDS_APP_SLUG,
            channel = effectiveHandsChannel,
            clientKey = BuildConfig.HANDS_CLIENT_KEY,
        )
        // Evaluate background-kill whitelist guidance banner off-main once prior telemetry snapshots resolve.
        RaftAndroidBackgroundKillNoticeHost.evaluateAsync(this)
        // A WebView renderer death the app survived (every WebView handles onRenderProcessGone):
        // a non-fatal ticket for a crash, at most one a minute and a few a day.
        RaftWebViewRendererGoneReporter.install(
            context = this,
            baseUrl = BuildConfig.HANDS_BASE_URL,
            appSlug = BuildConfig.HANDS_APP_SLUG,
            channel = effectiveHandsChannel,
            clientKey = BuildConfig.HANDS_CLIENT_KEY,
        )
        // Debug-only StrictMode guardrail (log-only): installed after intentional cold-start
        // setup so accidental main-thread disk I/O or slow calls surface in logcat without
        // crashing debug builds or ever running in release/Play builds.
        if (BuildConfig.DEBUG) {
            RaftStrictMode.installIfDebug(
                buildConfigDebug = BuildConfig.DEBUG,
                appDebuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0,
            )
        }
    }

    /**
     * Once per process, from the first Activity (each job keeps its own once-guard). Before any page
     * can download or export an attachment, so RaftCmpActivity's awaitCompletion/awaitRecovery still
     * find them started.
     */
    private fun startActivityHousekeeping() {
        ProcessAndroidAttachmentPublicDownloads.start(this)
        ProcessAndroidAttachmentMediaStoreCleanup.start(this)
        // Finished in-app update APKs for installed versions: drop them and their system notification.
        build.raft.app.shared.HandsUpdateDownloadCleanup.start(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        runCatching { WebContainerAndroidKeepAlive.onTrimMemory(level) }
        runCatching { raftAndroidOnTrimMemory(level) }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { WebContainerAndroidKeepAlive.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE) }
        runCatching { raftAndroidOnTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE) }
    }
}

internal const val COROUTINE_WORKER_KEEP_ALIVE_SEC = "315360000"

internal const val COROUTINE_WORKER_KEEP_ALIVE_PROPERTY =
    "kotlinx.coroutines.scheduler.keep.alive.sec"

/**
 * task #312: kotlinx.coroutines' `CoroutineScheduler.Worker.indexInArray` setter calls
 * `Thread.setName` while it may run inside `synchronized(workers)`. On ART that setName
 * suspends a peer thread while another worker blocks on the same monitor, forming a
 * SuspendThreadByPeer <-> workers-monitor deadlock (~1007s -> SIGABRT). The setName path is
 * only reachable from `tryTerminateWorker`, which runs only when a worker has been idle past
 * `IDLE_WORKER_KEEP_ALIVE_NS`. Pinning that keep-alive far in the future makes worker
 * termination (and therefore the setName/compaction path) unreachable.
 *
 * Must run before any coroutine/`Dispatchers` use, so it lives in `attachBaseContext`, the
 * earliest app-controlled point (`ContentProvider.onCreate` runs later). The value is
 * deliberately not `Long.MAX_VALUE`: worker park computes `nanoTime() + keepAliveNs` and a
 * too-large value overflows negative, which would terminate immediately.
 */
internal fun installCoroutineWorkerKeepAlive() {
    System.setProperty(COROUTINE_WORKER_KEEP_ALIVE_PROPERTY, COROUTINE_WORKER_KEEP_ALIVE_SEC)
}

/**
 * Read back the keep-alive the DefaultScheduler actually consumed (task #312). Reflects
 * the internal `TasksKt.IDLE_WORKER_KEEP_ALIVE_NS` so a device diagnostics bundle can
 * confirm the pin took effect at runtime. Best-effort; never throws.
 */
private fun RaftApplication.recordCoroutineWorkerKeepAliveDiagnostics() {
    val readBack =
        runCatching {
            val tasksClass = Class.forName("kotlinx.coroutines.scheduling.TasksKt")
            val field = tasksClass.getDeclaredField("IDLE_WORKER_KEEP_ALIVE_NS")
            field.isAccessible = true
            field.getLong(null)
        }.getOrElse { -1L }
    RaftAndroidLocalDiagnostics.recordLog(
        "info",
        "SlockCoroutineWorkerKeepAlive",
        "coroutine_keepalive_ns=$readBack property=$COROUTINE_WORKER_KEEP_ALIVE_SEC"
    )
}
