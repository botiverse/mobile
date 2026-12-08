package build.raft.app.thread

import build.raft.app.resources.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.available
import build.raft.app.data.RaftLongMessageCollapseConversationPreference
import build.raft.app.data.RaftLongMessageCollapseDetailKind
import build.raft.app.data.raftLongMessageCollapseDetailKind
import build.raft.app.data.RaftLongMessageCollapsePreferenceRevision
import build.raft.app.data.RaftLongMessageCollapsePreferenceStore
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.get
import build.raft.app.data.RaftAgentLounge
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.RaftMessageDisplayPrefsResult
import build.raft.app.data.RaftMessageDisplayPrefsStore
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.raftMessageDisplayPrefsKey
import build.raft.app.model.ChannelId
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.theme.RaftTheme
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Long-message collapse ("Collapse long messages" / 折叠长消息).
 *
 * Every message renders in full (markdown, code blocks, images, tables). The body is measured
 * with an unbounded max height; when its real height is taller than the threshold, it is
 * *visually* clipped to the threshold with a bottom fade and a "Show More" link. Nothing is
 * truncated or re-laid out: copy, selection, search and links all keep operating on the full
 * content. Web parity: CollapsibleMessageContent.tsx (fixed 320px, 48px fade, "Show More" /
 * 展开全文). The threshold is the web's 320dp, capped at a share of the thread viewport so a
 * short viewport (landscape, split screen) still shows the toggle on screen.
 */

/** Height a collapsed body is clipped to (dp); web: fixed 320px. */
internal const val RaftLongMessageCollapseMaxHeightDp = 320

/** Share of the thread viewport height a collapsed body may take at most (short viewports). */
internal const val RaftLongMessageCollapseViewportFraction = 0.8f

/**
 * A body must exceed the threshold by at least this much before it collapses, so "Show More"
 * never reveals only a line or two (dp).
 */
internal const val RaftLongMessageCollapseMinHiddenDp = 48

/** Height of the bottom fade on a collapsed body (dp); web: `h-12`. */
internal const val RaftLongMessageCollapseFadeDp = 48

/** Fixed height of the Show More / Show Less row, so its space can be reserved in the same pass (dp). */
internal const val RaftLongMessageCollapseToggleRowDp = 28

/** Width x height of the thread viewport that caps the threshold (px). */
internal data class RaftLongMessageViewport(val width: Int, val height: Int)

/**
 * The viewport the threshold follows. The keyboard only shrinks the height, so while the width is
 * unchanged the tallest height seen is kept (opening the IME must not re-collapse what the user is
 * reading); a width change (rotation, split screen) starts over from the new measurement.
 */
internal fun raftLongMessageStableViewport(
    previous: RaftLongMessageViewport?,
    measured: RaftLongMessageViewport
): RaftLongMessageViewport =
    if (previous == null || previous.width != measured.width) {
        measured
    } else {
        RaftLongMessageViewport(measured.width, max(previous.height, measured.height))
    }

/**
 * The collapsed height: [maxThresholdPx] (the web's fixed 320), or [fraction] of the viewport when
 * that is smaller. Without a viewport yet there is no threshold (nothing collapses).
 */
internal fun raftLongMessageCollapseThresholdPx(
    viewportHeightPx: Int,
    maxThresholdPx: Int,
    fraction: Float = RaftLongMessageCollapseViewportFraction
): Int =
    if (viewportHeightPx <= 0) {
        0
    } else {
        minOf(maxThresholdPx, (viewportHeightPx * fraction).roundToInt()).coerceAtLeast(0)
    }

/**
 * Whether a body is collapsible after a measurement. The body must exceed the threshold by
 * [minHiddenPx] to start collapsing; once it has collapsed ([wasCollapsible]) it stays so while it
 * is still taller than the threshold at all. That hysteresis absorbs small shrinks (a placeholder
 * swapped for a loaded image) without the toggle flapping, while a threshold that grows past the
 * content (rotation, a taller viewport) drops the toggle instead of leaving one that does nothing.
 * Without a threshold yet nothing collapses.
 */
internal fun raftLongMessageCollapsible(
    wasCollapsible: Boolean,
    contentHeightPx: Int,
    thresholdPx: Int,
    minHiddenPx: Int
): Boolean {
    if (thresholdPx <= 0) return false
    val slack = if (wasCollapsible) 0 else minHiddenPx.coerceAtLeast(0)
    return contentHeightPx > thresholdPx + slack
}

/** The height of the body's visible window. */
internal fun raftLongMessageVisibleBodyHeight(
    contentHeightPx: Int,
    thresholdPx: Int,
    collapsible: Boolean,
    expanded: Boolean
): Int =
    if (collapsible && !expanded && thresholdPx > 0) {
        minOf(contentHeightPx, thresholdPx)
    } else {
        contentHeightPx
    }

/** A search hit inside a collapsed body expands it; a hit on the author name alone does not. */
internal fun raftLongMessageSearchHitInBody(body: String, query: String): Boolean {
    val needle = query.trim()
    return needle.isNotEmpty() && body.contains(needle, ignoreCase = true)
}

/**
 * Cheap pre-check for [RaftLongMessageCollapsibleBody]: returns `false` when a message body
 * cannot reach the 320dp + 48dp collapse threshold (short text with no bilingual duplicate, no
 * inline markdown image, no resolved quote cards, and normal font scale), allowing the row to take
 * the zero-overhead pass-through (`controller = null`).
 */
internal fun raftLongMessageMayExceedCollapseThreshold(
    body: String,
    hasBilingualOriginalBody: Boolean,
    hasResolvedQuotes: Boolean = false,
    fontScale: Float = 1f,
): Boolean {
    if (hasBilingualOriginalBody || hasResolvedQuotes) return true
    if (fontScale > 1.3f) return true
    if (body.length >= 180) return true
    var newlines = 0
    for (i in body.indices) {
        if (body[i] == '\n') {
            newlines++
            if (newlines >= 4) return true
        }
    }
    if ("![" in body) return true
    return false
}

/**
 * Where an expand/collapse leaves the list, in the thread's forward terms (offsets from the
 * viewport top, see [ThreadListViewport]).
 *
 * - Expand keeps the message top where it is and grows downward, pushing only the rows below.
 * - Collapse keeps the top too, unless the top had scrolled above the viewport: then the top is
 *   brought to the viewport top so the collapsed message (and its Show More) stays in view.
 *
 * [rawScrollRequest] is the same-frame `requestScrollToItem` on the raw state that realises it, or
 * null when the plain lazy layout already keeps that position: a top-down list keeps its first
 * visible row's offset, so its rows below the top only need help when a collapse would leave the
 * top above the viewport. A reversed (bottom-up) list keeps its bottom-most row, so a height change
 * moves the message top and must be compensated by moving the toggled row's raw offset.
 */
internal data class RaftLongMessageToggleScrollPlan(
    val desiredTop: Int,
    val rawScrollRequest: RaftLongMessageRawScrollRequest?
)

internal data class RaftLongMessageRawScrollRequest(val rawIndex: Int, val scrollOffset: Int)

internal fun raftLongMessageToggleScrollPlan(
    reverseLayout: Boolean,
    expanding: Boolean,
    forwardIndex: Int,
    totalItemsCount: Int,
    itemTopBefore: Int,
    rawItemOffsetBefore: Int,
    heightDelta: Int
): RaftLongMessageToggleScrollPlan {
    val desiredTop = if (expanding) itemTopBefore else max(itemTopBefore, 0)
    if (!reverseLayout) {
        val request =
            if (desiredTop != itemTopBefore) {
                RaftLongMessageRawScrollRequest(rawIndex = forwardIndex, scrollOffset = -desiredTop)
            } else {
                null
            }
        return RaftLongMessageToggleScrollPlan(desiredTop, request)
    }
    // Reversed: the raw offset is the distance from the bottom edge to the row's bottom. The new
    // bottom is the desired top plus the new height, i.e. it moves down by heightDelta plus any
    // correction of the top.
    val bottomShift = heightDelta + (desiredTop - itemTopBefore)
    if (bottomShift == 0) return RaftLongMessageToggleScrollPlan(desiredTop, null)
    val rawOffsetAfter = rawItemOffsetBefore - bottomShift
    return RaftLongMessageToggleScrollPlan(
        desiredTop = desiredTop,
        rawScrollRequest =
            RaftLongMessageRawScrollRequest(
                rawIndex = reversedThreadListIndex(forwardIndex, totalItemsCount),
                scrollOffset = -rawOffsetAfter
            )
    )
}

/**
 * Per-thread collapse state, remembered for the life of one thread open: the expanded message ids
 * (kept while rows scroll away and back), the one-way collapsible latch per rendered content, the
 * last measured body heights (for scroll anchoring) and the threshold.
 */
@Stable
internal class RaftLongMessageCollapseController {
    // One MutableState per key: a row reads only its own entry, so a toggle or a newly collapsible
    // body recomposes/remeasures that row alone (a SnapshotStateMap read subscribes to the map).
    private val expandedIds = HashMap<String, MutableState<Boolean>>()
    private val collapsibleKeys = HashMap<String, MutableState<Boolean>>()
    private val contentHeights = HashMap<String, Int>()
    private var viewport: RaftLongMessageViewport? = null
    private var cachedFadePaint: Paint? = null

    var thresholdPx by mutableIntStateOf(0)
        private set

    /**
     * Single lazily-allocated [Paint] reused across all clipped rows on the UI draw thread so
     * short messages and unclipped lists never allocate native Skia `SkPaint` objects per row.
     */
    internal fun fadePaint(): Paint = cachedFadePaint ?: Paint().also { cachedFadePaint = it }

    /** Non-allocating read of [expandedIds] for measure passes before a row becomes collapsible. */
    internal fun isExpandedPeek(messageId: String): Boolean = expandedIds[messageId]?.value == true

    internal fun expandedStateCountForTest(): Int = expandedIds.size

    internal fun hasFadePaintAllocatedForTest(): Boolean = cachedFadePaint != null

    /**
     * Called from the list container's measure pass, so the first frame already has a threshold.
     * [maxThresholdPx] is [RaftLongMessageCollapseMaxHeightDp] in px.
     */
    fun onViewportMeasured(width: Int, height: Int, maxThresholdPx: Int) {
        if (width <= 0 || height <= 0) return
        val next = raftLongMessageStableViewport(viewport, RaftLongMessageViewport(width, height))
        viewport = next
        val threshold = raftLongMessageCollapseThresholdPx(next.height, maxThresholdPx)
        if (threshold != thresholdPx) thresholdPx = threshold
    }

    private fun expandedState(messageId: String): MutableState<Boolean> =
        expandedIds.getOrPut(messageId) { mutableStateOf(false) }

    private fun collapsibleState(contentKey: String): MutableState<Boolean> =
        collapsibleKeys.getOrPut(contentKey) { mutableStateOf(false) }

    fun isExpanded(messageId: String): Boolean = expandedState(messageId).value

    fun setExpanded(messageId: String, expanded: Boolean) {
        val state = expandedState(messageId)
        if (state.value != expanded) state.value = expanded
    }

    /** Jump-to-message and in-body search hits open the message fully. */
    fun autoExpand(messageId: String?) {
        val id = messageId?.takeIf { it.isNotBlank() } ?: return
        setExpanded(id, true)
    }

    fun isCollapsible(contentKey: String): Boolean = collapsibleState(contentKey).value

    /** Records a measurement and returns whether the body is collapsible (see [raftLongMessageCollapsible]). */
    fun recordMeasurement(messageId: String, contentKey: String, contentHeightPx: Int, minHiddenPx: Int): Boolean {
        contentHeights[messageId] = contentHeightPx
        val state = collapsibleState(contentKey)
        val now = raftLongMessageCollapsible(state.value, contentHeightPx, thresholdPx, minHiddenPx)
        if (now != state.value) state.value = now
        return now
    }

    /** Height change of [messageId]'s body when it expands (positive) or collapses (negative). */
    fun toggleHeightDelta(messageId: String, expanding: Boolean): Int {
        val content = contentHeights[messageId] ?: return 0
        val threshold = thresholdPx
        if (threshold <= 0 || content <= threshold) return 0
        val hidden = content - threshold
        return if (expanding) hidden else -hidden
    }
}

/**
 * Feeds the list container's own constraints (minus its content padding) to [controller] in the
 * measure pass, before any row is measured: the threshold's viewport cap follows the visible list
 * area and is known on the first frame.
 */
@Composable
internal fun Modifier.raftLongMessageCollapseViewport(
    controller: RaftLongMessageCollapseController,
    verticalContentPaddingPx: Int
): Modifier =
    this then
        remember(controller, verticalContentPaddingPx) {
            raftLongMessageCollapseViewportModifier(controller, verticalContentPaddingPx)
        }

// Remembered by the caller: a fresh `layout {}` lambda per recomposition would make the
// LazyColumn's modifier chain unequal and re-run its layout node update every time.
private fun raftLongMessageCollapseViewportModifier(
    controller: RaftLongMessageCollapseController,
    verticalContentPaddingPx: Int
): Modifier =
    Modifier.layout { measurable, constraints ->
        if (constraints.hasBoundedWidth && constraints.hasBoundedHeight) {
            controller.onViewportMeasured(
                constraints.maxWidth,
                (constraints.maxHeight - verticalContentPaddingPx).coerceAtLeast(0),
                RaftLongMessageCollapseMaxHeightDp.dp.roundToPx()
            )
        }
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

internal class RaftLongMessageBodyLayoutState {
    var collapsible: Boolean = false
    // Plain Boolean rather than MutableState: Measure runs strictly before Draw in the same frame,
    // and any clipped transition changes visibleHeight (which already invalidates Draw), avoiding
    // per-row Snapshot state allocation and Snapshot read tracking on every draw pass.
    var clipped: Boolean = false
    private var fadeBrushHeight: Float = -1f
    private var fadeBrushFade: Float = -1f
    private var fadeBrush: Brush? = null

    fun fadeBrushFor(height: Float, fade: Float): Brush {
        val existing = fadeBrush
        if (existing != null && fadeBrushHeight == height && fadeBrushFade == fade) {
            return existing
        }
        return Brush.verticalGradient(
            0f to Color.Black, // raft-color: DstIn alpha mask, not a visible colour
            1f to Color.Transparent,
            startY = height - fade,
            endY = height
        ).also {
            fadeBrushHeight = height
            fadeBrushFade = fade
            fadeBrush = it
        }
    }
}

/**
 * Wraps a message body. [controller] null = collapse off for this row: the content renders
 * directly with zero extra LayoutNode, DrawModifierNode, Paint, or MutableState overhead
 * (#wg-mobile-sync:#468). [contentKey] identifies the rendered content (message id + rendered body)
 * for the one-way latch, so an edit or a translation toggle is measured afresh.
 */
@Composable
internal fun RaftLongMessageCollapsibleBody(
    controller: RaftLongMessageCollapseController?,
    messageId: String,
    contentKey: String,
    alignEnd: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit
) {
    if (controller == null) {
        content()
        return
    }
    val density = LocalDensity.current
    val minHiddenPx = with(density) { RaftLongMessageCollapseMinHiddenDp.dp.roundToPx() }
    val fadePx = with(density) { RaftLongMessageCollapseFadeDp.dp.toPx() }
    val toggleRowPx = with(density) { RaftLongMessageCollapseToggleRowDp.dp.roundToPx() }
    val collapsible = controller.isCollapsible(contentKey)
    // Short messages (~95% of rows) never collapse; skip allocating/subscribing an expanded
    // MutableState entry until the row actually becomes collapsible. Measure still peeks
    // `controller.isExpandedPeek(messageId)` so pre-expanded focused/search messages never flash.
    val expanded = if (collapsible) controller.isExpanded(messageId) else false
    val layoutState = remember(contentKey) { RaftLongMessageBodyLayoutState() }
    val drawFadeModifier =
        remember(controller, layoutState, fadePx) {
            Modifier.drawWithContent {
                if (!layoutState.clipped) {
                    drawContent()
                    return@drawWithContent
                }
                val width = size.width
                val height = size.height
                clipRect(0f, 0f, width, height) {
                    val canvas = drawContext.canvas
                    canvas.saveLayer(Rect(0f, 0f, width, height), controller.fadePaint())
                    this@drawWithContent.drawContent()
                    val fade = minOf(fadePx, height)
                    drawRect(
                        brush = layoutState.fadeBrushFor(height, fade),
                        topLeft = Offset(0f, height - fade),
                        size = Size(width, fade),
                        blendMode = BlendMode.DstIn
                    )
                    canvas.restore()
                }
            }
        }
    Layout(
        content = {
            Layout(
                content = content,
                modifier =
                    // Hit testing: content below the visible window must not take taps meant
                    // for rows underneath. Drawing is clipped in the same frame by drawFadeModifier.
                    if (collapsible && !expanded) {
                        Modifier.clipToBounds().then(drawFadeModifier)
                    } else {
                        drawFadeModifier
                    }
            ) { measurables, constraints ->
                val unbounded = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                val effectiveExpanded = expanded || controller.isExpandedPeek(messageId)
                if (measurables.size == 1) {
                    val placeable = measurables[0].measure(unbounded)
                    val width = placeable.width.coerceIn(constraints.minWidth, constraints.maxWidth)
                    val contentHeight = placeable.height
                    val nowCollapsible =
                        controller.recordMeasurement(messageId, contentKey, contentHeight, minHiddenPx)
                    val visibleHeight =
                        raftLongMessageVisibleBodyHeight(
                            contentHeight,
                            controller.thresholdPx,
                            nowCollapsible,
                            effectiveExpanded
                        )
                    layoutState.collapsible = nowCollapsible
                    layoutState.clipped = visibleHeight < contentHeight
                    layout(width, visibleHeight) {
                        placeable.place(0, 0)
                    }
                } else {
                    val placeables = measurables.map { it.measure(unbounded) }
                    val width =
                        (placeables.maxOfOrNull { it.width } ?: 0).coerceIn(constraints.minWidth, constraints.maxWidth)
                    val contentHeight = placeables.maxOfOrNull { it.height } ?: 0
                    val nowCollapsible =
                        controller.recordMeasurement(messageId, contentKey, contentHeight, minHiddenPx)
                    val visibleHeight =
                        raftLongMessageVisibleBodyHeight(
                            contentHeight,
                            controller.thresholdPx,
                            nowCollapsible,
                            effectiveExpanded
                        )
                    layoutState.collapsible = nowCollapsible
                    layoutState.clipped = visibleHeight < contentHeight
                    layout(width, visibleHeight) {
                        placeables.forEach { it.place(0, 0) }
                    }
                }
            }
            if (collapsible) {
                RaftLongMessageToggle(expanded = expanded, alignEnd = alignEnd, onClick = onToggle)
            }
        }
    ) { measurables, constraints ->
        val body = measurables[0].measure(constraints.copy(minHeight = 0))
        val showToggle = layoutState.collapsible
        val toggle =
            if (showToggle) {
                measurables.getOrNull(1)?.measure(constraints.copy(minWidth = 0, minHeight = 0))
            } else {
                null
            }
        // The toggle row's space is reserved as soon as the body measures collapsible, even in
        // the frame before the toggle is composed, so the row height changes only once.
        val toggleHeight = if (showToggle) toggleRowPx else 0
        val width = max(body.width, toggle?.width ?: 0).coerceIn(constraints.minWidth, constraints.maxWidth)
        layout(width, body.height + toggleHeight) {
            body.place(0, 0)
            toggle?.let { placeable ->
                val x = if (alignEnd) width - placeable.width else 0
                placeable.place(x, body.height)
            }
        }
    }
}

@Composable
private fun RaftLongMessageToggle(
    expanded: Boolean,
    alignEnd: Boolean,
    onClick: () -> Unit
) {
    val hoistedRowStrings = LocalThreadMessageRowStrings.current
    val label =
        if (expanded) {
            hoistedRowStrings?.longMessageShowLess ?: stringResource(Res.string.thread_long_message_show_less)
        } else {
            hoistedRowStrings?.longMessageShowMore ?: stringResource(Res.string.thread_long_message_show_more)
        }
    Box(
        modifier = Modifier.height(RaftLongMessageCollapseToggleRowDp.dp),
        contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        RaftTextLink(
            text = label,
            onClick = onClick,
            // #498: a finger just beside "Show more" toggles it instead of opening the thread.
            modifier = Modifier.threadMessageInlineControl(role = "long_message_toggle", onNearTap = onClick),
            style = RaftTheme.typography.footnote
        )
    }
}

/**
 * The conversation whose "Collapse long messages" override applies to a thread route: the channel
 * or DM itself, and for a reply thread or task conversation its parent conversation (slock
 * `routes/channels.ts` `resolveMessageDisplayPrefsTarget` rejects both `thread` and `task`
 * sub-conversations with `400 thread_message_display_settings_unsupported` because display
 * settings belong to the parent channel). Returns null while a sub-conversation's parent channel
 * id is not yet known, or for an unjoined non-DM channel (web `ChatPanel.tsx`
 * `messageDisplayPrefsSupported`).
 */
internal fun RaftThreadScreenPayload.longMessageCollapseConversationId(
    resolvedParentChannelId: String? = null,
    parentJoined: Boolean? = null,
    parentIsDirectMessage: Boolean = false,
    channelJoined: Boolean? = null,
    parentIsUnjoinedLounge: Boolean = false,
    channelIsUnjoinedLounge: Boolean = false,
): String? {
    if (status == "no_permission" || status == "error") return null
    val membershipUnsettled = status == "loading" || durableLastKnown || !canonicalAccessKnown
    if (surfaceKind == RaftThreadSurfaceKind.ReplyThread || isTaskConversationSurface()) {
        val parentId =
            parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
                ?: resolvedParentChannelId?.trim()?.takeIf { it.isNotEmpty() }
        val parentIsDm =
            parentIsDirectMessage ||
                parentSurfaceKind == RaftThreadSurfaceKind.DirectMessage ||
                parentChannelKind.equals("dm", ignoreCase = true)
        if (!parentIsDm && parentIsUnjoinedLounge) return null
        val effectiveParentJoined = if (membershipUnsettled) parentJoined == true else joined
        return parentId?.takeIf { parentIsDm || effectiveParentJoined }
    }
    if (surfaceKind != RaftThreadSurfaceKind.DirectMessage && channelIsUnjoinedLounge) return null
    val effectiveJoined = if (membershipUnsettled) channelJoined == true else joined
    if (!effectiveJoined && surfaceKind != RaftThreadSurfaceKind.DirectMessage) return null
    return sourceThreadId?.trim()?.takeIf { it.isNotEmpty() } ?: streamChannelId?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * Resolves [longMessageCollapseConversationId] using Home snapshot facts (parent DM detection and
 * channel membership before the thread payload settles), known Agent Lounge membership (an
 * unjoined Lounge stamps `payload.joined = true` so the composer stays open, yet the server
 * rejects `/message-display-settings` with `404 channel_not_found` until the user joins), and the
 * async [taskParentChannelId] of a task conversation.
 */
internal fun RaftThreadScreenPayload.longMessageCollapseConversationId(
    homeContent: SharedHomeContentState?,
    taskParentChannelId: ChannelId? = null,
    knownLounges: Map<String, RaftAgentLounge>? = null,
    serverId: String? = null,
): String? {
    val snapshot = (homeContent as? SharedHomeContentState.Content)?.baseSnapshot
    val effectiveServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: snapshot?.server?.id?.value
    val resolvedParentId =
        parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: taskParentChannelId?.value?.trim()?.takeIf { it.isNotEmpty() }
    val parentDm =
        resolvedParentId != null &&
            snapshot?.directMessages?.any { it.channelId.value == resolvedParentId } == true
    val parentChannelRow =
        resolvedParentId?.let { id -> snapshot?.channels?.firstOrNull { it.channelId.value == id } }
    val parentLounge =
        resolvedParentId?.let { id ->
            knownLounges?.get(id) ?: effectiveServerId?.let { RaftAgentLounges.lounge(it, id) }
        }
    val ownChannelId =
        sourceThreadId?.trim()?.takeIf { it.isNotEmpty() } ?: streamChannelId?.trim()?.takeIf { it.isNotEmpty() }
    val ownChannelRow =
        ownChannelId?.let { id -> snapshot?.channels?.firstOrNull { it.channelId.value == id } }
    val ownLounge =
        ownChannelId?.let { id ->
            knownLounges?.get(id) ?: effectiveServerId?.let { RaftAgentLounges.lounge(it, id) }
        }
    return longMessageCollapseConversationId(
        resolvedParentChannelId = resolvedParentId,
        parentJoined = parentChannelRow?.joined ?: parentLounge?.joined,
        parentIsDirectMessage = parentDm,
        channelJoined = ownChannelRow?.joined ?: ownLounge?.joined,
        parentIsUnjoinedLounge = parentLounge != null && !parentLounge.joined,
        channelIsUnjoinedLounge = ownLounge != null && !ownLounge.joined,
    )
}

/**
 * One conversation's collapse switch as a settings row and the thread read it. [accountEnabled]
 * is the account's value (web `message-display-settings`, the same on every device) once it is
 * known; until then, and where the server keeps none (a thread, an older server), the
 * device-local [preference] applies.
 */
@Stable
internal class RaftLongMessageCollapseConversationSetting(
    val preference: RaftLongMessageCollapseConversationPreference,
    val available: Boolean,
    val onSetEnabled: (Boolean) -> Unit,
    val accountEnabled: Boolean? = null,
) {
    val effective: Boolean get() = accountEnabled ?: preference.effective
}

@Composable
internal fun rememberRaftLongMessageCollapseConversationSetting(
    serverId: String?,
    conversationId: String?,
): RaftLongMessageCollapseConversationSetting {
    val store = remember { RaftLongMessageCollapsePreferenceStore(raftSharedPreferenceStore()) }
    val revision by RaftLongMessageCollapsePreferenceRevision.revision.collectAsState()
    val preference =
        remember(store, serverId, conversationId, revision) {
            store.readConversation(serverId, conversationId)
        }
    ThreadAfterMotionEffect(store, serverId, conversationId, revision) {
        store.pruneVoidOverride(serverId, conversationId)
    }
    val prefsKey = raftMessageDisplayPrefsKey(serverId, conversationId)
    val accountEnabled by
        key(prefsKey) {
            val initialAccountEnabled =
                remember {
                    prefsKey
                        ?.takeIf { it !in RaftMessageDisplayPrefsStore.unsupported.value }
                        ?.let { RaftMessageDisplayPrefsStore.state.value[it]?.collapseLongMessages }
                }
            remember {
                if (prefsKey == null) {
                    flowOf(null)
                } else {
                    combine(
                        RaftMessageDisplayPrefsStore.state,
                        RaftMessageDisplayPrefsStore.unsupported,
                    ) { prefs, unsupportedKeys ->
                        if (prefsKey in unsupportedKeys) null else prefs[prefsKey]?.collapseLongMessages
                    }.distinctUntilChanged()
                }
            }.collectAsState(initialAccountEnabled)
        }
    // Read the account's value once the push transition settles; the first time, move this
    // device's value there (raftLongMessageCollapseMigrationWrite).
    ThreadAfterMotionEffect(store, serverId, conversationId) {
        if (serverId.isNullOrBlank() || conversationId.isNullOrBlank()) return@ThreadAfterMotionEffect
        val loaded = RaftMessageDisplayPrefsStore.refresh(serverId, conversationId)
        if (loaded is RaftMessageDisplayPrefsResult.Loaded) store.migrateToAccountOnce(serverId, conversationId, loaded.prefs)
    }
    val scope = rememberCoroutineScope()
    return remember(store, preference, serverId, conversationId, accountEnabled) {
        RaftLongMessageCollapseConversationSetting(
            preference = preference,
            available = !serverId.isNullOrBlank() && !conversationId.isNullOrBlank(),
            accountEnabled = accountEnabled,
            onSetEnabled = { enabled ->
                if (accountEnabled != null && serverId != null && conversationId != null) {
                    scope.launch { RaftMessageDisplayPrefsStore.setCollapseLongMessages(serverId, conversationId, enabled) }
                } else {
                    store.setConversationEnabled(serverId, conversationId, enabled)
                }
            }
        )
    }
}

@Composable
internal fun RaftLongMessageCollapseConversationPreference.localizedDetail(): String =
    stringResource(
        when (raftLongMessageCollapseDetailKind(globalEnabled, channelOverride)) {
            RaftLongMessageCollapseDetailKind.FollowsGlobalOn -> Res.string.conversation_long_message_collapse_follows_global_on
            RaftLongMessageCollapseDetailKind.FollowsGlobalOff -> Res.string.conversation_long_message_collapse_follows_global_off
            RaftLongMessageCollapseDetailKind.OverrideOn -> Res.string.conversation_long_message_collapse_override_on
            RaftLongMessageCollapseDetailKind.OverrideOff -> Res.string.conversation_long_message_collapse_override_off
        }
    )
