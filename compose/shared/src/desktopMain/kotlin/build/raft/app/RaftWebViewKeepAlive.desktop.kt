package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import build.raft.app.data.RaftDesktopPaths
import build.raft.webcontainer.LocalDesktopWebEngine
import build.raft.webcontainer.MacOsNativeWebEngine
import build.raft.webcontainer.WebContainerDesktopKeepAlive
import build.raft.webcontainer.WebIsolationScope
import build.raft.webcontainer.parseWebContainerOrigin
import build.raft.webcontainer.pool.WebMemoryTrimLevel
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val MACOS_NATIVE_DEFAULT_SCOPE_MARKER_FILENAME: String = "macos_native_default_webview_used"

private fun desktopKeepAliveScope(): WebIsolationScope =
    if (raftPlatformUsesEphemeralAuthWebView()) WebIsolationScope.Ephemeral else WebIsolationScope.Default

internal actual fun raftWebViewKeptDocument(key: String): RaftWebViewKeptDocument? =
    WebContainerDesktopKeepAlive.keptDocument(
        keepAliveKey = key,
        isolationScope = desktopKeepAliveScope(),
        isDarkTheme = RaftAppThemeState.isDark,
    )?.let { snapshot ->
        RaftWebViewKeptDocument(
            src = snapshot.configuredUrl,
            currentUrl = snapshot.currentUrl,
            loaded = snapshot.loaded,
        )
    }

internal actual fun raftWebViewEvaluateInKept(key: String, origin: String, script: String): Boolean {
    val expectedOrigin = parseWebContainerOrigin(origin) ?: return false
    return WebContainerDesktopKeepAlive.evaluateInKept(
        keepAliveKey = key,
        expectedOrigin = expectedOrigin,
        script = script,
        isolationScope = desktopKeepAliveScope(),
        isDarkTheme = RaftAppThemeState.isDark,
    )
}

internal actual fun raftWebViewKeepAliveDrop(key: String) {
    runCatching { WebContainerDesktopKeepAlive.dropAllThemes(key, WebIsolationScope.Ephemeral) }
    runCatching { WebContainerDesktopKeepAlive.dropAllThemes(key, WebIsolationScope.Default) }
}

internal actual fun raftWebViewKeepAliveHasPrefix(prefix: String): Boolean =
    WebContainerDesktopKeepAlive.hasAnyWithPrefix(
        prefix = prefix,
        isolationScope = desktopKeepAliveScope(),
        isDarkTheme = RaftAppThemeState.isDark,
    )

internal actual fun raftWebViewKeepAliveEvictEldestWithPrefixIfFull(prefix: String): String? =
    WebContainerDesktopKeepAlive.evictEldestWithPrefixIfFull(
        prefix = prefix,
        isolationScope = desktopKeepAliveScope(),
        isDarkTheme = RaftAppThemeState.isDark,
    )

internal actual fun raftWebViewKeepAlivePromote(fromKey: String, toKey: String): Boolean =
    WebContainerDesktopKeepAlive.promote(
        fromKey = fromKey,
        toKey = toKey,
        isolationScope = desktopKeepAliveScope(),
        isDarkTheme = RaftAppThemeState.isDark,
    )

internal actual fun raftWebViewKeepAliveClear() {
    runCatching { WebContainerDesktopKeepAlive.clearAll() }
}

internal actual fun raftWebViewKeepAliveEvict(key: String) {
    runCatching { WebContainerDesktopKeepAlive.evictKey(key) }
}

internal actual fun raftWebViewKeepAliveOnMemoryPressure(critical: Boolean) {
    val level = if (critical) WebMemoryTrimLevel.CRITICAL else WebMemoryTrimLevel.MODERATE
    runCatching { WebContainerDesktopKeepAlive.onMemoryPressure(level) }
}

/**
 * Persists a tiny marker file whenever the macOS native `WKWebView` opens a [WebIsolationScope.Default]
 * page, so a cold-restarted desktop process signing out before opening any WebView still knows to
 * load the native bridge and purge `WKWebsiteDataStore.defaultDataStore()`.
 */
fun markDesktopMacOsNativeDefaultScopeUsed(baseDataDir: File = RaftDesktopPaths.dataDir) {
    runCatching {
        if (!baseDataDir.isDirectory) baseDataDir.mkdirs()
        val marker = File(baseDataDir, MACOS_NATIVE_DEFAULT_SCOPE_MARKER_FILENAME)
        if (!marker.isFile) {
            marker.writeText("1")
        }
    }
}

/**
 * Purges macOS native `WKWebsiteDataStore.defaultDataStore()` on logout whenever EITHER the native
 * bridge was loaded in this process OR the persisted disk marker indicates a prior process opened a
 * `Default` scope native WebView. Awaits completion (bounded by 2_000 ms) and removes the marker
 * only after clearing succeeds; flag-OFF sessions and tests with uninitialized desktop storage skip
 * cleanly without triggering `dlopen` or creating the user's real Raft data directory.
 */
suspend fun clearDesktopMacOsNativeDefaultStorage(
    baseDataDirProvider: () -> File? = { RaftDesktopPaths.existingDataDirOrNull() },
    isAlreadyLoaded: () -> Boolean = { MacOsNativeWebEngine.Default.isAlreadyLoaded },
    clearDefaultScope: suspend () -> Boolean = {
        MacOsNativeWebEngine.Default.clearIsolationScopeAndAwait(
            scope = WebIsolationScope.Default,
            timeoutMs = 2_000L,
        )
    },
): Boolean {
    val marker =
        withContext(Dispatchers.IO) {
            runCatching {
                baseDataDirProvider()?.let { dir -> File(dir, MACOS_NATIVE_DEFAULT_SCOPE_MARKER_FILENAME) }
            }.getOrNull()
        }
    val markerExists =
        if (marker != null) {
            withContext(Dispatchers.IO) { runCatching { marker.isFile }.getOrDefault(false) }
        } else {
            false
        }
    if (!isAlreadyLoaded() && !markerExists) return false
    val cleared =
        try {
            clearDefaultScope()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    if (cleared && marker != null && markerExists) {
        withContext(Dispatchers.IO) { runCatching { marker.delete() } }
    }
    return cleared
}

internal actual suspend fun raftClearPlatformWebViewAuthStorage(origins: Set<String>) {
    runCatching { WebContainerDesktopKeepAlive.clearAll() }
    var nativeWebKitCleared = false
    try {
        nativeWebKitCleared = clearDesktopMacOsNativeDefaultStorage()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        // Best-effort native WebKit cleanup; fall through to legacy disk cleanup.
    }
    if (origins.isEmpty() && (nativeWebKitCleared || MacOsNativeWebEngine.Default.isAlreadyLoaded)) {
        try {
            MacOsNativeWebEngine.Default.clearIsolationScopeAndAwait(
                scope = WebIsolationScope.Named(RAFT_THIRD_PARTY_STORAGE_SCOPE_ID),
                timeoutMs = 2_000L,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }
    // Authenticated desktop WebViews use incognito/ephemeral storage (so macOS Wry never writes
    // tokens to ~/Library/WebKit); also purge any legacy disk webview directory off the caller thread.
    withContext(Dispatchers.IO) {
        runCatching {
            val dir = RaftDesktopPaths.existingWebViewDataDirOrNull() ?: return@runCatching
            dir.listFiles()?.forEach { child -> runCatching { child.deleteRecursively() } }
        }
    }
}

internal actual suspend fun raftClearPlatformInAppBrowserStorage(): Boolean {
    return try {
        raftClearPlatformWebViewAuthStorage(emptySet())
        true
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        false
    }
}

@Composable
internal actual fun RaftWebViewPrewarmEffect(config: RaftWebViewConfig?) {
    val useWebContainer = rememberRaftWebContainerV1Enabled()
    val isDarkTheme = RaftAppThemeState.isDark
    val standardJsbHost = LocalRaftWebContainerJsbHost.current
    val offlineBundleSpec = LocalRaftWebContainerOfflineBundle.current
    val providedEngine = LocalDesktopWebEngine.current
    LaunchedEffect(
        config,
        useWebContainer,
        isDarkTheme,
        standardJsbHost,
        offlineBundleSpec,
        providedEngine,
    ) {
        if (config?.keepAliveKey == null || !useWebContainer) return@LaunchedEffect
        val engine =
            providedEngine
                ?: if (MacOsNativeWebEngine.Default.isAvailable) {
                    RaftDesktopWebContainerEngine.Default
                } else {
                    return@LaunchedEffect
                }
        val standardJsbCapabilities =
            if (standardJsbHost != null) {
                resolveRaftSurfaceStandardJsbCapabilities(
                    surfaceId = config.diagnosticsSurface,
                    partition = config.effectiveStoragePartition,
                )
            } else {
                emptySet()
            }
        val containerConfig =
            config.toWebContainerConfig(
                isDarkTheme = isDarkTheme,
                standardJsbCapabilities = standardJsbCapabilities,
                offlineBundle = offlineBundleSpec?.descriptor,
            )
        val jsbRegistry =
            buildRaftWebContainerJsbRegistry(
                hostEventsEnabled = config.hostEventsEnabled,
                dispatchRawHostMessage = {},
                standardHost = if (standardJsbCapabilities.isNotEmpty()) standardJsbHost else null,
            )
        WebContainerDesktopKeepAlive.prewarm(
            config = containerConfig,
            engine = engine,
            jsbRegistry = jsbRegistry,
            telemetrySink = RaftWebContainerTelemetrySink,
        )
    }
}
