package build.raft.app

import build.raft.designsystem.components.LocalRaftBarButtons
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.ThreadAttachmentOpenTarget
import build.raft.app.data.defaultNowMillis
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.*
import build.raft.app.shell.LocalRaftHorizontalSafeAreaBleed
import build.raft.app.shell.raftBleedHorizontalSafeArea
import build.raft.app.shell.raftWindowTopSafeAreaPadding
import build.raft.app.shownAuthorName
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.isRetracted
import build.raft.app.thread.shownAuthorName
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.designsystem.components.LocalRaftFrameInsets
import build.raft.designsystem.components.LocalRaftWindowTitleBar
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftFrameInsets
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftWindowTitleBar
import build.raft.designsystem.components.raftTopBarRowTopInset
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import coil3.compose.AsyncImagePainter
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import net.engawapg.lib.zoomable.MouseWheelZoom
import net.engawapg.lib.zoomable.ScrollGesturePropagation
import net.engawapg.lib.zoomable.ZoomState
import net.engawapg.lib.zoomable.zoomable
import androidx.compose.foundation.layout.BoxWithConstraints
import build.raft.designsystem.components.RaftLightboxNavigationButton
import build.raft.designsystem.components.RaftLightboxDirection
import build.raft.designsystem.components.RaftLightboxDefaults

/**
 * The image lightbox of the Compose desktop app and wide windows (artin 10-29): a click on an
 * image in a conversation opens it over the app, Telegram Desktop style, instead of pushing the
 * full-page file preview. Phones keep the full-page viewer ([raftImageLightboxEnabled]).
 *
 * - A dark backdrop over the whole window; the image centred and fitted.
 * - Mouse wheel zooms (no modifier key), drag pans while zoomed, double click toggles 2.5x
 *   (`net.engawapg.lib:zoomable`).
 * - Left / Right step through the conversation's images, Escape (and Back) closes; so does a click
 *   anywhere outside the image.
 * - The top bar shows who sent it and when (as the message header shows the time), "3 of 12",
 *   and the actions the conversation already has for an attachment: Download and Open with.
 * - A tablet's wide window opens images here too (#305), so it also has what the phone's full-page
 *   viewer has: Save to Photos wherever the device has a photo library (an iPad or Android tablet,
 *   with a finger or a trackpad), and, by touch, swipe down to close (RaftImageViewerSwipeDismiss.kt).
 *   A mouse or trackpad ([RaftPointerInput.Fine], the input in use) drags nothing down.
 * - The lightbox covers the whole window, so its top bar is the window's top bar while it is open
 *   (the web's overlay title bar): under a window title bar laid over the app
 *   ([LocalRaftWindowTitleBar], the macOS window) it covers the title bar's band as `RaftTopBar`
 *   does, its items start after the traffic lights, and it is the title bar's hit-test area (its
 *   buttons take their clicks, the rest drags the window). Otherwise it starts below the window's
 *   top safe area and the host's frame insets ([LocalRaftFrameInsets]); see
 *   [raftImageLightboxBarPadding].
 */
internal data class RaftImageLightboxItem(
    val attachment: RaftThreadAttachmentItem,
    val senderName: String = "",
    val timeLabel: String = "",
    /** Inline image URL already displayed in the message list when [attachment.thumbnailUrl] is absent (#proj-mobile:#293). */
    val inlinePlaceholderUrl: String? = null,
    /** True only when [inlinePlaceholderUrl] is a server `rasterPreviewUrl` (prevents poisoning the immutable raster Coil cache key). */
    val inlinePlaceholderUsesRasterCacheKey: Boolean = false,
    /** Play the full image if it is an animated GIF / WebP even when its type and name don't say so (an announcement's picture). */
    val mayBeAnimated: Boolean = false,
)

internal data class RaftImageLightboxRequest(
    val items: List<RaftImageLightboxItem>,
    val index: Int
)

/** Optional labeled action button shown in the lightbox top bar (e.g. "Change" for editable profile avatars). */
internal data class RaftImageLightboxPrimaryAction(
    val label: String,
    val onClick: () -> Unit,
    val testTag: String? = null,
)

/** Desktop (a fine pointer) always; any other window as wide as the dual-pane layout. */
internal fun raftImageLightboxEnabled(finePointer: Boolean, windowWidthDp: Float): Boolean =
    finePointer || windowWidthDp >= DualPaneMinimumWidthDp

/**
 * Every image of the loaded conversation, oldest first, opened at [attachmentId]: the lightbox
 * steps through the conversation like Telegram, not only through one message's images.
 * Retracted messages are skipped. Null when [attachmentId] is not one of them.
 */
internal fun raftImageLightboxRequestFor(
    messages: List<RaftThreadMessageItem>,
    attachmentId: String,
    isImage: (RaftThreadAttachmentItem) -> Boolean
): RaftImageLightboxRequest? {
    val items =
        messages
            .distinctBy { it.id }
            .filterNot { it.isRetracted }
            .flatMap { message ->
                message.attachments
                    .filter { it.id.isNotBlank() && isImage(it) }
                    .map { RaftImageLightboxItem(it, senderName = message.shownAuthorName(), timeLabel = message.timestampLabel) }
            }
            .distinctBy { it.attachment.id }
    val index = items.indexOfFirst { it.attachment.id == attachmentId }
    return if (index >= 0) RaftImageLightboxRequest(items, index) else null
}

internal enum class RaftImageLightboxKeyAction { Previous, Next, Close }

internal fun raftImageLightboxKeyAction(key: Key): RaftImageLightboxKeyAction? =
    when (key) {
        Key.DirectionLeft -> RaftImageLightboxKeyAction.Previous
        Key.DirectionRight -> RaftImageLightboxKeyAction.Next
        Key.Escape -> RaftImageLightboxKeyAction.Close
        else -> null
    }

/** The page [delta] steps away from [index], held inside the gallery (no wrap-around, as Telegram). */
internal fun raftImageLightboxStep(index: Int, count: Int, delta: Int): Int =
    if (count <= 0) 0 else (index + delta).coerceIn(0, count - 1)

/**
 * Where the image is drawn in its page, in the page's px: [content] fitted and centred in
 * [layout], then the zoom layer's [scale] about the centre and its [offset]. An unknown content
 * size counts as the whole page (nothing is "outside" an image whose shape is not known yet).
 */
internal fun raftImageLightboxImageRect(layout: Size, content: Size, scale: Float, offset: Offset): Rect {
    if (layout.width <= 0f || layout.height <= 0f) return Rect.Zero
    val fit =
        if (content.width <= 0f || content.height <= 0f) {
            layout
        } else {
            val ratio = minOf(layout.width / content.width, layout.height / content.height)
            Size(content.width * ratio, content.height * ratio)
        }
    val center = Offset(layout.width / 2f, layout.height / 2f)
    val width = fit.width * scale
    val height = fit.height * scale
    val left = center.x - width / 2f + offset.x
    val top = center.y - height / 2f + offset.y
    return Rect(left, top, left + width, top + height)
}

internal const val RaftImageLightboxTag = "raft_image_lightbox"
/** One page per image: `raft_image_lightbox_page_<attachment id>` (the pager composes the neighbours too). */
internal fun raftImageLightboxPageTag(attachmentId: String): String = "raft_image_lightbox_page_$attachmentId"
internal const val RaftImageLightboxCounterTag = "raft_image_lightbox_counter"
internal const val RaftImageLightboxTopBarTag = "raft_image_lightbox_top_bar"
internal const val RaftImageLightboxSenderTag = "raft_image_lightbox_sender"
internal const val RaftImageLightboxTimeTag = "raft_image_lightbox_time"

// The photo viewer's backdrop is near-black in every theme (Telegram, Photos).
private val RaftImageLightboxBackdrop = Color(0xF0000000) // raft-color: photo viewer backdrop, dark in every theme
// A head: 56 with a finger, 44 under a mouse or trackpad (sizing v12, raft-ui 0.65 desktop density).
private val RaftImageLightboxBarHeight: Dp
    @Composable @ReadOnlyComposable
    get() = RaftTheme.controls.headHeight
private val RaftImageLightboxBarSidePadding = 16.dp
private val RaftImageLightboxSideGutter = 64.dp
private const val RaftImageLightboxMaxScale = 5f
private const val RaftImageLightboxDoubleClickScale = 2.5f

/**
 * Where the lightbox's top bar sits. Top: below the window's top safe area and the host's top
 * frame inset (whichever reaches further), less a window title bar's band, which the bar covers
 * itself as `RaftTopBar` does (`raftTopBarRowTopInset`). Sides: its own 16dp, plus the host's
 * left / right frame inset (physical sides); on the left, at least the window controls' corner
 * ([RaftWindowTitleBar.startInset], the traffic lights). The pages start under the bar.
 */
internal fun raftImageLightboxBarPadding(
    topSafeArea: Dp,
    frameInsets: RaftFrameInsets,
    titleBar: RaftWindowTitleBar = RaftWindowTitleBar.None
): PaddingValues =
    PaddingValues.Absolute(
        left = RaftImageLightboxBarSidePadding +
            maxOf(frameInsets.left, titleBar.startInset, 0.dp),
        top = raftTopBarRowTopInset(maxOf(topSafeArea, frameInsets.top, 0.dp), titleBar.height),
        right = RaftImageLightboxBarSidePadding + frameInsets.right.coerceAtLeast(0.dp),
        bottom = 0.dp
    )

/**
 * Where the pages' images may go in a [width] x [height] lightbox (raft-ui `LightboxMedia`
 * `max-h-[80vh] max-w-[86vw]`, slock #19214): below the top bar ([top]) and above the bottom
 * band ([bottom]), with at least [RaftImageLightboxSideGutter] at each side so the arrows keep
 * clear, and no more than [RaftLightboxDefaults.MediaMaxWidthFraction] of the width and
 * [RaftLightboxDefaults.MediaMaxHeightFraction] of the height: the rest is shared equally.
 */
internal fun raftImageLightboxStagePadding(width: Dp, height: Dp, top: Dp, bottom: Dp): PaddingValues {
    val side = maxOf(RaftImageLightboxSideGutter, width * (1f - RaftLightboxDefaults.MediaMaxWidthFraction) / 2f)
    val extra = ((height * (1f - RaftLightboxDefaults.MediaMaxHeightFraction)) - top - bottom).coerceAtLeast(0.dp) / 2f
    return PaddingValues(start = side, end = side, top = top + extra, bottom = bottom + extra)
}

/** MIME essence: lowercased, parameters stripped (web `normalizeImageMimeType`). */
internal fun normalizeImageMimeType(mimeType: String?): String =
    mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()

private val HeicImageMimeTypes =
    setOf("image/heic", "image/heif", "image/heic-sequence", "image/heif-sequence")

internal fun isSvgImageMimeType(mimeType: String?, fileName: String = ""): Boolean {
    val normalized = normalizeImageMimeType(mimeType)
    if (normalized == "image/svg+xml") return true
    if (normalized.isEmpty() || normalized == "application/octet-stream") {
        return fileName.trim().lowercase().endsWith(".svg")
    }
    return false
}

internal fun isHeicImageMimeType(mimeType: String?, fileName: String = ""): Boolean {
    val normalized = normalizeImageMimeType(mimeType)
    if (normalized in HeicImageMimeTypes) return true
    if (normalized.isEmpty() || normalized == "application/octet-stream") {
        val lower = fileName.trim().lowercase()
        return lower.endsWith(".heic") || lower.endsWith(".heif")
    }
    return false
}

/**
 * SVG and HEIC never fall back to raw `entry.url` in image surfaces (web `ImageLightbox.tsx` /
 * `slock#19947`): SVG uses server-rendered `rasterPreviewUrl` (up to 2048 px) or `thumbnailUrl`,
 * and HEIC uses its rasterized thumbnail.
 */
internal fun isRasterOnlyImagePreview(mimeType: String?, fileName: String = ""): Boolean =
    isSvgImageMimeType(mimeType, fileName) || isHeicImageMimeType(mimeType, fileName)

/**
 * Picks the safe full-screen preview URL from a resolved attachment URL bundle (web
 * `pickAttachmentPreviewUrl`, `slock#19947`):
 * - For SVG / HEIC (`rasterOnly = true`): prefers `rasterPreviewUrl`, then `thumbnailUrl`; NEVER
 *   falls back to raw `target.url`.
 * - For normal raster images: returns the original `target.url`.
 */
internal fun pickAttachmentLightboxPreviewUrl(
    target: ThreadAttachmentOpenTarget?,
    rasterOnly: Boolean,
    preferRasterPreview: Boolean = true,
): String? {
    if (target == null) return null
    val raster = target.rasterPreviewUrl?.trim()?.takeIf { it.isNotEmpty() }
    val thumb = target.thumbnailUrl?.trim()?.takeIf { it.isNotEmpty() }
    if (rasterOnly) {
        return if (preferRasterPreview) raster ?: thumb else thumb ?: raster
    }
    return target.url.trim().takeIf { it.isNotEmpty() }
}

/** Web `slock#19947`: a cached entry past `expiresAt` is refreshed, never placed over a good thumbnail. */
internal fun isAttachmentOpenTargetExpired(
    target: ThreadAttachmentOpenTarget?,
    nowEpochMillis: Long,
): Boolean {
    val expiresAt = target?.expiresAt?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val parsed = parseRaftTimestampEpochMillisOrNull(expiresAt) ?: return false
    return parsed <= nowEpochMillis
}

/**
 * Shared lightbox URL-bundle resolver: serves fresh cached `{ url, expiresAt, thumbnailUrl,
 * rasterPreviewUrl }` entries, invalidates and re-fetches when `forceRefresh` is true or when the
 * cached entry has expired, and caches refreshed bundles under the owner's inline key.
 */
internal suspend fun resolveAttachmentLightboxTarget(
    owner: AuthenticatedRouteOwner?,
    attachmentId: String,
    forceRefresh: Boolean,
    priority: DataRequestPriority,
    fetchUrl: suspend (DataRequestPriority, String) -> ThreadApiResult<ThreadAttachmentOpenTarget>,
    onFailure: (ThreadApiResult.Failure) -> Unit = {},
    cache: RaftFilePreviewAttachmentUrlCache = raftFilePreviewAttachmentUrlCache(),
    nowEpochMillis: () -> Long = ::defaultNowMillis,
): ThreadAttachmentOpenTarget? {
    val cleanId = attachmentId.trim()
    if (cleanId.isEmpty()) return null
    val cacheKey = owner?.let { RaftFilePreviewAttachmentUrlCacheKey(it, cleanId, "inline") }
    if (forceRefresh && cacheKey != null) {
        cache.invalidate(cacheKey)
    } else if (cacheKey != null) {
        val cached = cache.getTarget(cacheKey)
        if (cached != null && !isAttachmentOpenTargetExpired(cached, nowEpochMillis())) {
            return cached
        }
        if (cached != null) {
            cache.invalidate(cacheKey)
        }
    }
    return when (val response = fetchUrl(priority, cleanId)) {
        is ThreadApiResult.Success -> {
            val normalized =
                response.data.copy(
                    url = response.data.url.trim(),
                    thumbnailUrl = response.data.thumbnailUrl?.trim()?.takeIf { it.isNotEmpty() },
                    rasterPreviewUrl = response.data.rasterPreviewUrl?.trim()?.takeIf { it.isNotEmpty() },
                )
            if (cacheKey != null) {
                cache.putTarget(
                    key = cacheKey,
                    target = normalized,
                    expiresAtEpochMillis = parseRaftTimestampEpochMillisOrNull(normalized.expiresAt),
                )
            }
            normalized
        }
        is ThreadApiResult.Failure -> {
            onFailure(response)
            null
        }
    }
}

/** The lightbox in its own full-window layer ([Modal]); Back and Escape close it there too. */
@Composable
internal fun RaftImageLightbox(
    request: RaftImageLightboxRequest,
    resolveFullUrl: suspend (attachmentId: String) -> String?,
    onDismiss: () -> Unit,
    /** Null hides Download (an image that is not an attachment, e.g. an announcement's picture). */
    onDownload: ((RaftThreadAttachmentItem) -> Unit)?,
    onOpenWith: ((RaftThreadAttachmentItem) -> Unit)?,
    onShare: ((RaftThreadAttachmentItem) -> Unit)? = null,
    onEdit: ((RaftThreadAttachmentItem) -> Unit)? = null,
    onFullUrlError: ((attachmentId: String, failedUrl: String) -> Unit)? = null,
    /** Save the image to the device's photo library; null where there is none (desktop). */
    onSaveToPhotos: ((RaftThreadAttachmentItem) -> Unit)? = null,
    /** Optional labeled top-bar action (e.g. "Change" on an editable profile avatar). */
    primaryAction: RaftImageLightboxPrimaryAction? = null,
    /**
     * Full attachment URL bundle resolver (`{ url, expiresAt, thumbnailUrl, rasterPreviewUrl }`)
     * supporting SVG large raster upgrade, expired-entry re-fetch, and guarded error refresh
     * (web `slock#19947`).
     */
    resolveTarget: (suspend (attachmentId: String, forceRefresh: Boolean) -> ThreadAttachmentOpenTarget?)? = null,
    nowEpochMillis: () -> Long = ::defaultNowMillis,
) {
    // The window's top safe area, read in the page (the lightbox covers the whole window).
    val topSafeArea = raftWindowTopSafeAreaPadding()
    Modal(onWillDismiss = { onDismiss() }) {
        RaftImageLightboxContent(
            request = request,
            resolveFullUrl = resolveFullUrl,
            onDismiss = onDismiss,
            onDownload = onDownload,
            onOpenWith = onOpenWith,
            onShare = onShare,
            topSafeArea = topSafeArea,
            onEdit = onEdit,
            onFullUrlError = onFullUrlError,
            onSaveToPhotos = onSaveToPhotos,
            primaryAction = primaryAction,
            resolveTarget = resolveTarget,
            nowEpochMillis = nowEpochMillis,
        )
    }
}

/**
 * The lightbox itself, without its window (tests compose it directly). [pageImage] draws one
 * image and reports its pixel size; the default loads the thumbnail, then the full-size URL.
 */
@Composable
internal fun RaftImageLightboxContent(
    request: RaftImageLightboxRequest,
    resolveFullUrl: suspend (attachmentId: String) -> String?,
    onDismiss: () -> Unit,
    /** Null hides Download (an image that is not an attachment, e.g. an announcement's picture). */
    onDownload: ((RaftThreadAttachmentItem) -> Unit)?,
    onOpenWith: ((RaftThreadAttachmentItem) -> Unit)?,
    modifier: Modifier = Modifier,
    topSafeArea: Dp = 0.dp,
    onShare: ((RaftThreadAttachmentItem) -> Unit)? = null,
    /** Edit this image; the result goes to the composer as a new image (RaftViewerImageEdit.kt). */
    onEdit: ((RaftThreadAttachmentItem) -> Unit)? = null,
    onFullUrlError: ((attachmentId: String, failedUrl: String) -> Unit)? = null,
    /**
     * The phone viewer's Save to Photos, on the bar wherever the device has a photo library, whatever
     * the input (a tablet with a trackpad keeps its photos too); null where there is none (desktop).
     */
    onSaveToPhotos: ((RaftThreadAttachmentItem) -> Unit)? = null,
    primaryAction: RaftImageLightboxPrimaryAction? = null,
    resolveTarget: (suspend (attachmentId: String, forceRefresh: Boolean) -> ThreadAttachmentOpenTarget?)? = null,
    nowEpochMillis: () -> Long = ::defaultNowMillis,
    pageImageWithError: (@Composable (
        item: RaftImageLightboxItem,
        fullUrl: String?,
        onContentSize: (Size) -> Unit,
        onImageError: (String) -> Unit,
    ) -> Unit)? = null,
    pageImage: (@Composable (item: RaftImageLightboxItem, fullUrl: String?, onContentSize: (Size) -> Unit) -> Unit)? = null,
) {
    val items = request.items
    if (items.isEmpty()) return
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnFullUrlError by rememberUpdatedState(onFullUrlError)
    val currentNowEpochMillis by rememberUpdatedState(nowEpochMillis)
    val pagerState = rememberPagerState(initialPage = request.index.coerceIn(0, items.lastIndex)) { items.size }
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    // Full-size URLs, resolved for the shown page and its neighbours (signed, short-lived: never
    // persisted, only kept while the lightbox is open).
    val fullUrls = remember(items) { mutableStateMapOf<String, String>() }
    val fullUrlUsesRasterCacheKey = remember(items) { mutableStateMapOf<String, Boolean>() }
    val resolutionFailedIds = remember(items) { mutableStateMapOf<String, Boolean>() }
    val initialResolutionAttempted = remember(items) { mutableSetOf<String>() }
    val refetchedIds = remember(items) { mutableSetOf<String>() }
    val pendingRetryOnRevisit = remember(items) { mutableSetOf<String>() }
    val refreshingIds = remember(items) { mutableStateMapOf<String, Boolean>() }
    val refreshAttempts = remember(items) { mutableStateMapOf<String, Int>() }
    val currentResolve by rememberUpdatedState(resolveFullUrl)
    val currentResolveTarget by rememberUpdatedState(resolveTarget)

    fun handleImageError(item: RaftImageLightboxItem, failedUrl: String) {
        val targetId = item.attachment.id
        currentOnFullUrlError?.invoke(targetId, failedUrl)
        val resolver = currentResolveTarget ?: return
        // An offscreen neighbour page failing while another image is shown defers its retry until
        // visited rather than issuing and discarding a wasted refresh request.
        val currentShownId = items.getOrNull(pagerState.currentPage)?.attachment?.id
        if (currentShownId != targetId) {
            pendingRetryOnRevisit.add(targetId)
            return
        }
        if (!refetchedIds.add(targetId)) return
        refreshingIds[targetId] = true
        val rasterOnly = isRasterOnlyImagePreview(item.attachment.mimeType, item.attachment.name)
        scope.launch {
            try {
                val entry = resolver(targetId, true)
                // Paged on or closed meanwhile: the answer is not for the image shown now, which
                // keeps its one retry when paged back to (web `slock#19947` / `#triage:#989`).
                val shownId = items.getOrNull(pagerState.currentPage)?.attachment?.id
                if (!isActive || shownId != targetId) {
                    refetchedIds.remove(targetId)
                    pendingRetryOnRevisit.add(targetId)
                    return@launch
                }
                val nextUrl =
                    pickAttachmentLightboxPreviewUrl(entry, rasterOnly = rasterOnly, preferRasterPreview = true)
                if (nextUrl != null && nextUrl != failedUrl) {
                    fullUrls[targetId] = nextUrl
                    fullUrlUsesRasterCacheKey[targetId] =
                        rasterOnly && nextUrl == entry?.rasterPreviewUrl?.trim()
                    resolutionFailedIds.remove(targetId)
                    refreshAttempts[targetId] = (refreshAttempts[targetId] ?: 0) + 1
                }
            } finally {
                refreshingIds.remove(targetId)
            }
        }
    }

    LaunchedEffect(pagerState, items) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            val shownId = items.getOrNull(page)?.attachment?.id
            if (shownId != null && pendingRetryOnRevisit.remove(shownId)) {
                refreshAttempts[shownId] = (refreshAttempts[shownId] ?: 0) + 1
            }
            listOf(page, page + 1, page - 1)
                .filter { it in items.indices }
                .forEach { idx ->
                    val item = items[idx]
                    val id = item.attachment.id
                    val isSvg = isSvgImageMimeType(item.attachment.mimeType, item.attachment.name)
                    val isRasterOnly = isRasterOnlyImagePreview(item.attachment.mimeType, item.attachment.name)
                    val existingRaster = item.attachment.rasterPreviewUrl?.trim()?.takeIf { it.isNotEmpty() }
                    val existingThumb = item.attachment.thumbnailUrl?.trim()?.takeIf { it.isNotEmpty() }
                    if (isRasterOnly) {
                        if (existingRaster != null) {
                            if (initialResolutionAttempted.add(id)) {
                                fullUrls[id] = existingRaster
                                fullUrlUsesRasterCacheKey[id] = true
                            }
                            return@forEach
                        }
                        if (existingThumb != null) {
                            // HEIC has only its thumbnail on the server: ask nothing (web `slock#19947`).
                            if (!isSvg) return@forEach
                            // An SVG message row carries only its 320 px thumbnail: show it at once,
                            // then ask for the server's large raster (up to 2048 px) without ever
                            // putting an expired URL or raw SVG over the thumbnail.
                            val resolver = currentResolveTarget ?: return@forEach
                            if (!initialResolutionAttempted.add(id)) return@forEach
                            launch {
                                val held = resolver(id, false)
                                val expired = isAttachmentOpenTargetExpired(held, currentNowEpochMillis())
                                val entry = if (expired && isActive) resolver(id, true) else held
                                val largeRaster = entry?.rasterPreviewUrl?.trim()?.takeIf { it.isNotEmpty() }
                                if (largeRaster != null && isActive && !fullUrls.containsKey(id)) {
                                    fullUrls[id] = largeRaster
                                    fullUrlUsesRasterCacheKey[id] = true
                                }
                            }
                            return@forEach
                        }
                        // Raster-only image without an inline thumbnail/raster on the row: resolve
                        // a safe raster URL from the server, never raw SVG/HEIC.
                        val resolver = currentResolveTarget
                        if (!initialResolutionAttempted.add(id)) return@forEach
                        if (resolver == null) {
                            resolutionFailedIds[id] = true
                            return@forEach
                        }
                        launch {
                            val held = resolver(id, false)
                            val expired = isAttachmentOpenTargetExpired(held, currentNowEpochMillis())
                            val entry = if (expired && isActive) resolver(id, true) else held
                            val safeUrl =
                                pickAttachmentLightboxPreviewUrl(entry, rasterOnly = true, preferRasterPreview = true)
                            if (isActive && !fullUrls.containsKey(id)) {
                                if (safeUrl != null) {
                                    fullUrls[id] = safeUrl
                                    fullUrlUsesRasterCacheKey[id] = safeUrl == entry?.rasterPreviewUrl?.trim()
                                    resolutionFailedIds.remove(id)
                                } else {
                                    resolutionFailedIds[id] = true
                                }
                            }
                        }
                        return@forEach
                    }
                    if (fullUrls.containsKey(id) || !initialResolutionAttempted.add(id)) return@forEach
                    launch {
                        val resolver = currentResolveTarget
                        val resolvedUrl =
                            if (resolver != null) {
                                val held = resolver(id, false)
                                val expired = isAttachmentOpenTargetExpired(held, currentNowEpochMillis())
                                val entry = if (expired && isActive) resolver(id, true) else held
                                entry?.url?.trim()?.takeIf { it.isNotBlank() }
                            } else {
                                currentResolve(id)?.trim()?.takeIf { it.isNotBlank() }
                            }
                        if (isActive && !fullUrls.containsKey(id)) {
                            if (resolvedUrl != null) {
                                fullUrls[id] = resolvedUrl
                                fullUrlUsesRasterCacheKey[id] = false
                                resolutionFailedIds.remove(id)
                            } else {
                                resolutionFailedIds[id] = true
                            }
                        }
                    }
                }
        }
    }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    fun step(delta: Int) {
        val target = raftImageLightboxStep(pagerState.currentPage, items.size, delta)
        if (target != pagerState.currentPage) scope.launch { pagerState.animateScrollToPage(target) }
    }
    val current = items[pagerState.currentPage.coerceIn(0, items.lastIndex)]
    val titleBar = LocalRaftWindowTitleBar.current
    val barPadding = raftImageLightboxBarPadding(topSafeArea, LocalRaftFrameInsets.current, titleBar)
    val barTop = barPadding.calculateTopPadding()
    // The swipe down to close (by touch): the drag's offset, shared by the image and the backdrop.
    val dismissState = remember { RaftImageSwipeDismissState() }
    // The shown page's zoom: no swipe down starts on a zoomed-in image (the drag pans it then).
    val shownZoom = remember { mutableStateOf<ZoomState?>(null) }
    RaftDesignSystemTheme(forceDark = true) {
        // A finger drives it (a tablet; the input in use, as for the app's other touch or mouse
        // choices): the phone viewer's swipe down to close. A mouse or trackpad drags nothing down.
        val byTouch = RaftTheme.pointerInput == RaftPointerInput.Touch
        // By touch, the bar and the arrows fade with the backdrop while the image is dragged down.
        val chromeFade = if (byTouch) Modifier.graphicsLayer { alpha = dismissState.backgroundAlpha } else Modifier
        // Full-bleed dark backdrop bleeds into the Modal's horizontal safe-area strips so
        // landscape cutout/side-nav areas stay dark while the top bar and pager arrows remain
        // inset inside the safe area.
        val horizontalSafeAreaBleed = LocalRaftHorizontalSafeAreaBleed.current
        BoxWithConstraints(
            modifier =
                modifier
                    .testTag(RaftImageLightboxTag)
                    .fillMaxSize()
                    .onSizeChanged { dismissState.viewportHeight = it.height.toFloat() }
                    .focusRequester(focusRequester)
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (raftImageLightboxKeyAction(event.key)) {
                            RaftImageLightboxKeyAction.Previous -> step(-1)
                            RaftImageLightboxKeyAction.Next -> step(1)
                            RaftImageLightboxKeyAction.Close -> currentOnDismiss()
                            null -> return@onPreviewKeyEvent false
                        }
                        true
                    }
                    .focusable()
                    // A click on the backdrop (around the pages, under the bar) closes.
                    // raw-click: backdrop, a tap closes the viewer; not a control
                    .pointerInput(Unit) { detectTapGestures { currentOnDismiss() } }
        ) {
            Box(
                modifier =
                    Modifier
                        .raftBleedHorizontalSafeArea(horizontalSafeAreaBleed)
                        .fillMaxSize()
                        // Fully drawn at rest; fades as the image is dragged down to close.
                        .drawBehind { drawRect(RaftImageLightboxBackdrop, alpha = dismissState.backgroundAlpha) }
            )
            // raft-ui LightboxMedia: the image at most 86% of the window's width and 80% of its height,
            // and never under the bars or the arrows' gutters.
            val stagePadding =
                raftImageLightboxStagePadding(
                    width = maxWidth,
                    height = maxHeight,
                    top = barTop + RaftImageLightboxBarHeight,
                    bottom = RaftImageLightboxBarHeight,
                )
            HorizontalPager(
                state = pagerState,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (byTouch) {
                                // Swipe down to close, the phone viewer's gesture: on the whole pager
                                // rather than on the page, so the image it moves is never cut at the
                                // pager's edges (the pager clips its pages); sideways drags still page.
                                Modifier
                                    .raftImageSwipeDismiss(
                                        state = dismissState,
                                        zoomKey = shownZoom,
                                        zoomedIn = { (shownZoom.value?.scale ?: 1f) > 1f },
                                        scope = scope,
                                        onDismiss = { currentOnDismiss() }
                                    )
                                    .raftImageSwipeDismissLayer(dismissState)
                            } else {
                                Modifier
                            }
                        )
                        .padding(stagePadding),
                beyondViewportPageCount = 1,
                key = { items[it].attachment.id }
            ) { page ->
                val pageItem = items[page]
                val pageId = pageItem.attachment.id
                RaftImageLightboxPage(
                    item = pageItem,
                    fullUrl = fullUrls[pageId],
                    selected = pagerState.settledPage == page,
                    onTapOutsideImage = { currentOnDismiss() },
                    onShownZoom = { zoom -> shownZoom.value = zoom },
                    pageImage = { item, fullUrl, onContentSize ->
                        when {
                            pageImageWithError != null ->
                                pageImageWithError(item, fullUrl, onContentSize) { failedUrl ->
                                    handleImageError(item, failedUrl)
                                }
                            pageImage != null ->
                                pageImage(item, fullUrl, onContentSize)
                            else ->
                                RaftImageLightboxRemoteImage(
                                    item = item,
                                    fullUrl = fullUrl,
                                    onContentSize = onContentSize,
                                    fullUrlUsesRasterPreviewCacheKey = fullUrlUsesRasterCacheKey[item.attachment.id] == true,
                                    refreshAttempt = refreshAttempts[item.attachment.id] ?: 0,
                                    refreshing = refreshingIds[item.attachment.id] == true,
                                    resolutionFailed = resolutionFailedIds[item.attachment.id] == true,
                                    onFullUrlError = { failed -> handleImageError(item, failed) },
                                )
                        }
                    },
                )
            }
            RaftImageLightboxTopBar(
                item = current,
                position = pagerState.currentPage + 1,
                count = items.size,
                onDownload = onDownload?.let { download -> { download(current.attachment) } },
                onShare = onShare?.let { share -> { share(current.attachment) } },
                onOpenWith = onOpenWith?.let { open -> { open(current.attachment) } },
                onEdit = onEdit?.let { edit -> { edit(current.attachment) } },
                onSaveToPhotos = onSaveToPhotos?.let { save -> { save(current.attachment) } },
                primaryAction = primaryAction,
                onClose = { currentOnDismiss() },
                padding = barPadding,
                // The window title bar's hit test sees the bar's events after its buttons.
                modifier = Modifier.align(Alignment.TopCenter).then(chromeFade).then(titleBar.modifier)
            )
            // raft-ui LightboxNavigationButton (slock #19214): 44dp outline buttons 32dp in from the
            // sides; at the first or last image the arrow stays, disabled, so the other doesn't move.
            if (items.size > 1) {
                RaftLightboxNavigationButton(
                    direction = RaftLightboxDirection.Previous,
                    label = stringResource(Res.string.image_lightbox_previous),
                    onClick = { step(-1) },
                    enabled = pagerState.currentPage > 0,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = RaftLightboxDefaults.NavigationButtonInset).then(chromeFade)
                )
                RaftLightboxNavigationButton(
                    direction = RaftLightboxDirection.Next,
                    label = stringResource(Res.string.image_lightbox_next),
                    onClick = { step(1) },
                    enabled = pagerState.currentPage < items.lastIndex,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = RaftLightboxDefaults.NavigationButtonInset).then(chromeFade)
                )
            }
        }
    }
}

@Composable
private fun RaftImageLightboxPage(
    item: RaftImageLightboxItem,
    fullUrl: String?,
    selected: Boolean,
    onTapOutsideImage: () -> Unit,
    /** Hands the shown page's zoom to the swipe down to close, which never starts zoomed in. */
    onShownZoom: (ZoomState) -> Unit,
    pageImage: @Composable (item: RaftImageLightboxItem, fullUrl: String?, onContentSize: (Size) -> Unit) -> Unit
) {
    val zoomState = remember(item.attachment.id) { ZoomState(maxScale = RaftImageLightboxMaxScale) }
    if (selected) SideEffect { onShownZoom(zoomState) }
    var layoutSize by remember { mutableStateOf(Size.Zero) }
    var contentSize by remember(item.attachment.id) {
        mutableStateOf(
            Size(
                (item.attachment.width ?: 0).toFloat(),
                (item.attachment.height ?: 0).toFloat()
            )
        )
    }
    LaunchedEffect(zoomState, contentSize) { zoomState.setContentSize(contentSize) }
    // A page that is no longer shown goes back to fitted.
    LaunchedEffect(zoomState, selected) { if (!selected) zoomState.reset() }
    val currentOnTapOutside by rememberUpdatedState(onTapOutsideImage)
    Box(
        modifier =
            Modifier
                .testTag(raftImageLightboxPageTag(item.attachment.id))
                .fillMaxSize()
                .onSizeChanged { layoutSize = it.toSize() }
                .zoomable(
                    zoomState = zoomState,
                    // Unzoomed, a horizontal drag pages (touch screens); zoomed, it pans.
                    scrollGesturePropagation = ScrollGesturePropagation.NotZoomed,
                    // Desktop: the wheel zooms without a modifier key, about the pointer.
                    mouseWheelZoom = MouseWheelZoom.Enabled,
                    onTap = { position ->
                        val imageRect =
                            raftImageLightboxImageRect(
                                layout = layoutSize,
                                content = contentSize,
                                scale = zoomState.scale,
                                offset = Offset(zoomState.offsetX, zoomState.offsetY)
                            )
                        if (!imageRect.contains(position)) currentOnTapOutside()
                    },
                    onDoubleTap = { position -> zoomState.toggleRaftLightboxScale(position) }
                ),
        contentAlignment = Alignment.Center
    ) {
        pageImage(item, fullUrl) { size -> if (size.width > 0f && size.height > 0f) contentSize = size }
    }
}

private suspend fun ZoomState.toggleRaftLightboxScale(position: Offset) {
    val target = if (scale > 1f) 1f else RaftImageLightboxDoubleClickScale
    changeScale(target, position)
}

/** The thumbnail at once, the full-size image over it once its URL resolves and it decodes. */
@Composable
private fun RaftImageLightboxRemoteImage(
    item: RaftImageLightboxItem,
    fullUrl: String?,
    onContentSize: (Size) -> Unit,
    fullUrlUsesRasterPreviewCacheKey: Boolean = false,
    refreshAttempt: Int = 0,
    refreshing: Boolean = false,
    resolutionFailed: Boolean = false,
    onFullUrlError: ((String) -> Unit)? = null,
) {
    val isRasterOnly = isRasterOnlyImagePreview(item.attachment.mimeType, item.attachment.name)
    val explicitThumbnail = item.attachment.thumbnailUrl?.trim()?.takeIf { it.isNotBlank() }
    val inlinePlaceholder = item.inlinePlaceholderUrl?.trim()?.takeIf { it.isNotBlank() }
    val thumbnail = explicitThumbnail ?: inlinePlaceholder
    val originalCacheKey = build.raft.app.image.raftAttachmentOriginalImageCacheKey(item.attachment.id)
    val rasterPreviewCacheKey = build.raft.app.image.raftAttachmentRasterPreviewImageCacheKey(item.attachment.id)
    val thumbnailOnlyCacheKey = build.raft.app.image.raftAttachmentThumbnailImageCacheKey(item.attachment.id)
    val fullCacheKey =
        when {
            fullUrlUsesRasterPreviewCacheKey -> rasterPreviewCacheKey
            isRasterOnly -> thumbnailOnlyCacheKey
            else -> originalCacheKey
        }
    val thumbnailCacheKey =
        when {
            explicitThumbnail != null -> thumbnailOnlyCacheKey
            inlinePlaceholder != null ->
                when {
                    !isRasterOnly -> originalCacheKey
                    item.inlinePlaceholderUsesRasterCacheKey -> rasterPreviewCacheKey
                    else -> null
                }
            else -> null
        }
    var fullLoaded by remember(fullUrl, refreshAttempt) { mutableStateOf(false) }
    var thumbnailFailed by remember(thumbnail, refreshAttempt) { mutableStateOf(false) }
    var fullFailed by remember(fullUrl, refreshAttempt) { mutableStateOf(false) }
    fun report(state: AsyncImagePainter.State) {
        val image = (state as? AsyncImagePainter.State.Success)?.result?.image ?: return
        onContentSize(Size(image.width.toFloat(), image.height.toFloat()))
    }
    if (thumbnail != null && !fullLoaded) {
        key(thumbnail, refreshAttempt) {
            RaftCachedImage(
                source = thumbnail,
                contentDescription = item.attachment.name,
                contentScale = ContentScale.Fit,
                cacheKey = thumbnailCacheKey,
                modifier = Modifier.fillMaxSize(),
                onImageStateChange = { state ->
                    report(state)
                    if (state is AsyncImagePainter.State.Error) {
                        thumbnailFailed = true
                        if (fullUrl == null) {
                            onFullUrlError?.invoke(thumbnail)
                        }
                    }
                }
            )
        }
    }
    if (fullUrl != null) {
        key(fullUrl, refreshAttempt) {
            RaftCachedImage(
                source = fullUrl,
                contentDescription = item.attachment.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                animated = !isRasterOnly && (item.mayBeAnimated || build.raft.app.image.raftImageMayBeAnimated(item.attachment.mimeType, item.attachment.name)),
                cacheKey = fullCacheKey,
                onImageStateChange = { state ->
                    report(state)
                    if (state is AsyncImagePainter.State.Success) fullLoaded = true
                    if (state is AsyncImagePainter.State.Error) {
                        fullFailed = true
                        onFullUrlError?.invoke(fullUrl)
                    }
                }
            )
        }
    }
    val failed =
        !refreshing &&
            (
                (fullFailed && (thumbnail == null || thumbnailFailed)) ||
                    (fullUrl == null && (resolutionFailed && (thumbnail == null || thumbnailFailed) || (thumbnail != null && thumbnailFailed)))
                )
    if (failed) {
        RaftText(
            text = stringResource(Res.string.thread_image_preview_unavailable),
            style = RaftTheme.typography.callout,
            color = RaftTheme.colors.foregroundHint
        )
    } else if (!fullLoaded && (thumbnail == null || thumbnailFailed)) {
        RaftSpinner()
    }
}

@Composable
private fun RaftImageLightboxTopBar(
    item: RaftImageLightboxItem,
    position: Int,
    count: Int,
    onDownload: (() -> Unit)?,
    onShare: (() -> Unit)?,
    onOpenWith: (() -> Unit)?,
    onClose: () -> Unit,
    padding: PaddingValues,
    onEdit: (() -> Unit)? = null,
    /** Save to Photos (a device with a photo library), with the phone viewer's icon and words. */
    onSaveToPhotos: (() -> Unit)? = null,
    primaryAction: RaftImageLightboxPrimaryAction? = null,
    modifier: Modifier = Modifier
) {
    Box(
        modifier =
            modifier
                .testTag(RaftImageLightboxTopBarTag)
                .fillMaxWidth()
                .padding(padding)
                .height(RaftImageLightboxBarHeight)
    ) {
        Column(
            modifier = Modifier.align(Alignment.CenterStart).fillMaxWidth(0.36f),
            verticalArrangement = Arrangement.Center
        ) {
            if (item.senderName.isNotBlank()) {
                RaftText(
                    modifier = Modifier.testTag(RaftImageLightboxSenderTag),
                    text = item.senderName,
                    style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (item.timeLabel.isNotBlank()) {
                // The message's wire time, shown as a message header shows it (the conversation's
                // time display: local time, toggles to relative), never the raw ISO string.
                RaftRelativeTimestampText(
                    value = item.timeLabel,
                    displayGroup = RaftTimestampDisplayGroup.Conversation,
                    style = RaftTheme.typography.footnote,
                    color = RaftTheme.colors.foregroundHint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(RaftImageLightboxTimeTag)
                )
            }
        }
        if (count > 1) {
            RaftText(
                text = stringResource(Res.string.image_lightbox_counter, position, count),
                style = RaftTheme.typography.callout,
                maxLines = 1,
                modifier = Modifier.align(Alignment.Center).testTag(RaftImageLightboxCounterTag)
            )
        }
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
          // The bar's buttons take the head's bar-button size (36 in the wide touch head, 28 under a mouse).
          CompositionLocalProvider(LocalRaftBarButtons provides true) {
            if (primaryAction != null) {
                RaftButton(
                    text = primaryAction.label,
                    onClick = primaryAction.onClick,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    modifier = primaryAction.testTag?.let { Modifier.testTag(it) } ?: Modifier,
                )
            }
            if (onEdit != null) {
                RaftIconButton(
                    onClick = onEdit,
                    tooltip = stringResource(Res.string.common_edit),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Lg
                ) { RaftSlotIcon(RaftLucideIconName.Pencil) }
            }
            if (onSaveToPhotos != null) {
                RaftIconButton(
                    onClick = onSaveToPhotos,
                    tooltip = stringResource(Res.string.thread_image_preview_save_to_photos),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Lg
                ) { RaftSlotIcon(RaftLucideIconName.Save) }
            }
            if (onDownload != null) {
                RaftIconButton(
                    onClick = onDownload,
                    tooltip = stringResource(Res.string.file_preview_action_download),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Lg
                ) { RaftSlotIcon(RaftLucideIconName.Download) }
            }
            if (onShare != null) {
                RaftIconButton(
                    onClick = onShare,
                    tooltip = stringResource(Res.string.common_share),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Lg
                ) { RaftSlotIcon(RaftLucideIconName.Share2) }
            }
            if (onOpenWith != null) {
                RaftIconButton(
                    onClick = onOpenWith,
                    tooltip = stringResource(Res.string.file_preview_action_open_with),
                    variant = RaftButtonVariant.Ghost,
                    size = RaftIconButtonSize.Lg
                ) { RaftSlotIcon(RaftLucideIconName.ExternalLink) }
            }
            RaftIconButton(
                onClick = onClose,
                tooltip = stringResource(Res.string.common_close),
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Lg
            ) { RaftSlotIcon(RaftLucideIconName.X) }
          }
        }
    }
}
