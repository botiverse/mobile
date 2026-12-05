package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import build.raft.webcontainer.WebContainerIosSparePool
import build.raft.webcontainer.pool.WebContainerTelemetryEvent
import build.raft.webcontainer.resource.WebResourceInterceptor

internal actual fun onRaftWebContainerPlatformTelemetry(event: WebContainerTelemetryEvent) = Unit

@Composable
internal actual fun rememberRaftWebContainerPlatformResourceInterceptor(): WebResourceInterceptor? = null

@Composable
internal actual fun RaftWebContainerPlatformScope(
    config: RaftWebViewConfig,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val effectiveKey =
        if (config.effectiveStoragePartition == RaftWebViewStoragePartition.Default) config.keepAliveKey else null
    DisposableEffect(config.url, config.diagnosticsSurface, effectiveKey) {
        RaftIosWebViewKeepAlive.abortInFlightPrewarmForForeground(
            foregroundSurface = config.diagnosticsSurface,
            foregroundKeepAliveKey = effectiveKey,
        )
        onDispose {}
    }
    // Schedule the container-owned iOS warm spare only once mobile_web_container_v1 actually runs,
    // avoiding allocating an extra idle WKWebView while the flag remains default-OFF.
    LaunchedEffect(config.allowPinchZoom, config.useWideViewPort) {
        WebContainerIosSparePool.schedule(
            preferredIgnoresViewportScaleLimits = config.allowPinchZoom || config.useWideViewPort,
            telemetrySink = RaftWebContainerTelemetrySink,
        )
    }
    content()
}
