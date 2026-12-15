package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.model.BrandIcon
import build.raft.designsystem.theme.RaftTheme
import coil3.compose.AsyncImagePainter

/** How a server-served [BrandIcon] is drawn alongside an optional fallback. */
internal enum class RaftBrandIconPresentation {
    /** Server SVG loaded: draw the server icon (tinted iff `icon.tintable`). */
    ServerIcon,

    /**
     * Server SVG is loading: for runtimes, the local mark stays drawn underneath so a cold cache
     * never shows an empty box; for models (no fallback), nothing takes layout space until loaded.
     */
    FallbackWhileLoading,

    /** No icon, unresolvable URL, or failed load: draw fallback (local mark for runtimes, nothing for models). */
    Fallback,
}

internal enum class RaftBrandIconLoadState {
    None,
    Loading,
    Loaded,
    Failed,
}

internal enum class RaftBrandIconPainterEvent {
    Loading,
    Success,
    Error,
}

internal fun initialRaftBrandIconLoadState(resolvedUrl: String?): RaftBrandIconLoadState =
    if (resolvedUrl.isNullOrBlank()) RaftBrandIconLoadState.None else RaftBrandIconLoadState.Loading

internal fun reduceRaftBrandIconLoadState(
    resolvedUrl: String?,
    event: RaftBrandIconPainterEvent,
): RaftBrandIconLoadState =
    if (resolvedUrl.isNullOrBlank()) {
        RaftBrandIconLoadState.None
    } else {
        when (event) {
            RaftBrandIconPainterEvent.Success -> RaftBrandIconLoadState.Loaded
            RaftBrandIconPainterEvent.Error -> RaftBrandIconLoadState.Failed
            RaftBrandIconPainterEvent.Loading -> RaftBrandIconLoadState.Loading
        }
    }

internal fun reduceRaftBrandIconLoadState(
    resolvedUrl: String?,
    imageState: AsyncImagePainter.State,
): RaftBrandIconLoadState =
    reduceRaftBrandIconLoadState(
        resolvedUrl = resolvedUrl,
        event =
            when (imageState) {
                is AsyncImagePainter.State.Success -> RaftBrandIconPainterEvent.Success
                is AsyncImagePainter.State.Error -> RaftBrandIconPainterEvent.Error
                is AsyncImagePainter.State.Empty,
                is AsyncImagePainter.State.Loading,
                -> RaftBrandIconPainterEvent.Loading
            },
    )

internal fun raftBrandIconPresentation(
    resolvedUrl: String?,
    loadState: RaftBrandIconLoadState,
): RaftBrandIconPresentation =
    if (resolvedUrl.isNullOrBlank() ||
        loadState == RaftBrandIconLoadState.None ||
        loadState == RaftBrandIconLoadState.Failed
    ) {
        RaftBrandIconPresentation.Fallback
    } else if (loadState == RaftBrandIconLoadState.Loaded) {
        RaftBrandIconPresentation.ServerIcon
    } else {
        RaftBrandIconPresentation.FallbackWhileLoading
    }

internal fun raftBrandIconCacheKey(icon: BrandIcon, isDark: Boolean): String {
    val variant = if (isDark) "dark" else "light"
    val path = if (isDark) icon.darkUrl else icon.lightUrl
    return "brand-icon-v1:${icon.version}:$variant:$path"
}

internal fun raftBrandIconColorFilter(icon: BrandIcon?, color: Color): ColorFilter? =
    if (icon?.tintable != false) ColorFilter.tint(color) else null

@Composable
internal fun currentRaftBrandIconApiBaseUrl(): String =
    RaftSharedStoreRegistry.currentOrNull()
        ?.apiEnvironmentStore
        ?.current()
        ?.apiBaseUrl
        .orEmpty()

/**
 * Reusable server-served runtime/model brand SVG icon (`#oar-raft:#136`, `#proj-mobile:#677`).
 *
 * - Picks [BrandIcon.darkUrl] when [isDark] else [BrandIcon.lightUrl].
 * - Applies [ColorFilter.tint] with [color] iff [BrandIcon.tintable] is `true`; renders multi-color
 *   SVGs as-is without a color filter when `false`.
 * - Uses [RaftCachedImage] (Coil 3 SVG + memory/disk cache keyed by version & theme variant).
 * - With [fallback] (runtimes): draws [fallback] when null/failed and underneath while loading so
 *   a cold cache never flashes an empty box.
 * - Without [fallback] (models): renders nothing when null/failed and reserves zero layout space
 *   while loading, appearing at [size] (with optional [trailingGap]) once loaded.
 */
@Composable
internal fun RaftServerBrandIcon(
    icon: BrandIcon?,
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    trailingGap: Dp = 0.dp,
    apiBaseUrl: String = currentRaftBrandIconApiBaseUrl(),
    isDark: Boolean = RaftTheme.isDark,
    fallback: (@Composable () -> Unit)? = null,
) {
    val resolvedUrl = remember(icon, apiBaseUrl, isDark) { icon?.resolveUrl(apiBaseUrl, isDark) }
    val cacheKey = remember(icon, isDark) { icon?.let { raftBrandIconCacheKey(it, isDark) } }
    var loadState by remember(resolvedUrl) { mutableStateOf(initialRaftBrandIconLoadState(resolvedUrl)) }
    val presentation = raftBrandIconPresentation(resolvedUrl, loadState)
    val colorFilter = remember(icon?.tintable, color) { raftBrandIconColorFilter(icon, color) }
    when (presentation) {
        RaftBrandIconPresentation.Fallback -> {
            fallback?.invoke()
        }
        RaftBrandIconPresentation.ServerIcon,
        RaftBrandIconPresentation.FallbackWhileLoading,
        -> {
            if (fallback != null) {
                Box(
                    modifier =
                        if (trailingGap > 0.dp) {
                            modifier.padding(end = trailingGap).size(size)
                        } else {
                            modifier.size(size)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (presentation == RaftBrandIconPresentation.FallbackWhileLoading) {
                        fallback()
                    }
                    key(resolvedUrl) {
                        RaftCachedImage(
                            source = resolvedUrl,
                            contentDescription = null,
                            modifier = Modifier.size(size),
                            contentScale = ContentScale.Fit,
                            colorFilter = colorFilter,
                            cacheKey = cacheKey,
                            onImageStateChange = { state ->
                                loadState = reduceRaftBrandIconLoadState(resolvedUrl, state)
                            },
                        )
                    }
                }
            } else {
                val imageModifier =
                    if (presentation == RaftBrandIconPresentation.ServerIcon) {
                        if (trailingGap > 0.dp) {
                            modifier.padding(end = trailingGap).size(size)
                        } else {
                            modifier.size(size)
                        }
                    } else {
                        Modifier.size(0.dp)
                    }
                key(resolvedUrl) {
                    RaftCachedImage(
                        source = resolvedUrl,
                        contentDescription = null,
                        modifier = imageModifier,
                        contentScale = ContentScale.Fit,
                        colorFilter = colorFilter,
                        cacheKey = cacheKey,
                        onImageStateChange = { state ->
                            loadState = reduceRaftBrandIconLoadState(resolvedUrl, state)
                        },
                    )
                }
            }
        }
    }
}

/**
 * Leading server-served brand icon for a model option or agent model label.
 * Renders nothing (no empty box / no placeholder jitter) when [icon] is null or fails to load.
 */
@Composable
internal fun RaftModelBrandIcon(
    icon: BrandIcon?,
    color: Color,
    size: Dp = 16.dp,
    trailingGap: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    if (icon == null) return
    RaftServerBrandIcon(
        icon = icon,
        color = color,
        size = size,
        trailingGap = trailingGap,
        modifier = modifier,
        fallback = null,
    )
}
