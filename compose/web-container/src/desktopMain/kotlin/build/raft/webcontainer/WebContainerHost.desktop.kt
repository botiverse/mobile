package build.raft.webcontainer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import build.raft.webcontainer.jsb.JsbRegistry
import build.raft.webcontainer.pool.WebContainerPoolKey
import build.raft.webcontainer.pool.WebContainerTelemetryEvent
import build.raft.webcontainer.pool.WebContainerTelemetrySink
import build.raft.webcontainer.resource.WebResourceInterceptor
import kotlinx.coroutines.delay

private const val DESKTOP_WATCHDOG_TICK_MS = 500L

internal actual val webContainerPlatformAppliesNativeAndroidInsets: Boolean = false

@Composable
internal actual fun WebContainerPlatformHost(
    config: WebContainerConfig,
    events: WebContainerEvents,
    controller: WebContainerController,
    jsbRegistry: JsbRegistry,
    resourceInterceptor: WebResourceInterceptor?,
    telemetrySink: WebContainerTelemetrySink?,
    modifier: Modifier,
) {
    val engine = LocalDesktopWebEngine.current
    if (engine == null) {
        LaunchedEffect(config.url) {
            runCatching {
                telemetrySink?.onEvent(
                    WebContainerTelemetryEvent.StartupFailed(
                        reason = "desktop_engine_unavailable",
                        engine = "desktop_web",
                    ),
                )
            }
            events.onLoadFailure("desktop_engine_unavailable")
        }
        Box(modifier = modifier)
        return
    }

    val coroutineScope = rememberCoroutineScope()
    val normalizedKeepAliveKey = config.keepAliveKey?.trim()?.takeIf { it.isNotEmpty() }
    val keepAliveEnabled = normalizedKeepAliveKey != null
    val sessionKey =
        remember(
            keepAliveEnabled,
            config.url.takeUnless { keepAliveEnabled },
            config.isolationScope,
            config.isDarkTheme,
            config.allowScripts,
            config.navigationPolicy,
            config.jsbPolicy,
            config.documentStartScripts.takeUnless { keepAliveEnabled },
            config.offlineBundle,
        ) {
            listOf(
                keepAliveEnabled,
                config.url.takeUnless { keepAliveEnabled },
                config.isolationScope,
                config.isDarkTheme,
                config.allowScripts,
                config.navigationPolicy,
                config.jsbPolicy,
                config.documentStartScripts.takeUnless { keepAliveEnabled },
                config.offlineBundle,
            )
        }

    key(sessionKey, engine) {
        val pageReadyState = remember { mutableStateOf(false) }
        val host =
            remember {
                val poolKey =
                    normalizedKeepAliveKey?.let {
                        WebContainerPoolKey(
                            keepAliveKey = it,
                            isolationScope = config.isolationScope,
                            isDarkTheme = config.isDarkTheme,
                        )
                    }
                val reused =
                    poolKey?.let { key ->
                        WebContainerDesktopKeepAlive.take(
                            key = key,
                            events = events,
                            jsbRegistry = jsbRegistry,
                            telemetrySink = telemetrySink,
                            scope = coroutineScope,
                            onReadyChanged = { pageReadyState.value = it },
                            incomingConfig = config,
                            deferInitialEvents = true,
                        )
                    }
                if (reused != null) {
                    pageReadyState.value = reused.isPageReady
                    reused
                } else {
                    val created =
                        DesktopWebContainerHostController(
                            config = config,
                            engine = engine,
                            events = events,
                            jsbRegistry = jsbRegistry,
                            scope = coroutineScope,
                            telemetrySink = telemetrySink,
                            onReadyChanged = { pageReadyState.value = it },
                            onParkedUnhealthy = { unhealthy -> WebContainerDesktopKeepAlive.dropIfSame(unhealthy) },
                        )
                    if (poolKey != null) {
                        WebContainerDesktopKeepAlive.emitCreated(
                            key = poolKey,
                            surfaceId = config.surfaceId,
                            engineName = created.activeEngineName,
                            telemetrySink = telemetrySink,
                        )
                    }
                    created
                }
            }
        host.events = events
        host.updateRuntimeHooks(jsbRegistry, telemetrySink)
        val displayAllowed = !config.coverActive
        val showNative = pageReadyState.value && displayAllowed
        LaunchedEffect(host, displayAllowed) {
            host.setDisplayAllowed(displayAllowed)
        }
        LaunchedEffect(host, config.url, config.keepAliveKey, config.navigationPolicy) {
            host.applyConfigUpdate(config)
        }

        val nativeComponent = host.component
        if (nativeComponent == null) {
            Box(modifier = modifier)
        } else {
            // Clip SwingPanel to a 1dp corner while covered or not yet ready so Skiko's native
            // interop cutout never punches a hole through Compose loading/sheet overlays while
            // still giving the native WebView full layout dimensions via requiredSize.
            BoxWithConstraints(modifier = modifier) {
                val fullWidth = maxWidth.coerceAtLeast(1.dp)
                val fullHeight = maxHeight.coerceAtLeast(1.dp)
                Box(
                    modifier =
                        if (showNative) {
                            Modifier.fillMaxSize().background(Color.White)
                        } else {
                            Modifier.align(Alignment.BottomEnd).size(1.dp).clipToBounds()
                        },
                ) {
                    SwingPanel(
                        factory = { nativeComponent },
                        modifier =
                            if (showNative) {
                                Modifier.fillMaxSize()
                            } else {
                                Modifier.requiredSize(fullWidth, fullHeight)
                            },
                    )
                }
            }
        }

        DisposableEffect(controller) {
            host.bind(controller)
            onDispose { host.unbind(controller) }
        }
        DisposableEffect(host) {
            onDispose {
                if (!WebContainerDesktopKeepAlive.park(host, telemetrySink = telemetrySink)) {
                    host.dispose()
                }
            }
        }
        LaunchedEffect(host) {
            if (host.isStarted) {
                host.deliverReusedReadinessEventsIfPending()
            } else {
                host.start()
            }
            if (nativeComponent != null) {
                while (true) {
                    delay(DESKTOP_WATCHDOG_TICK_MS)
                    host.tickWatchdog()
                }
            }
        }
    }
}
