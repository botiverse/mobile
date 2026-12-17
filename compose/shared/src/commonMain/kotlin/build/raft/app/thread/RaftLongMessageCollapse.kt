package build.raft.app.thread

import build.raft.app.resources.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.available
import build.raft.app.data.LONG_MESSAGE_AUTO_FOLD_FEATURE_FLAG_KEY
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
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.raftMessageDisplayPrefsKey
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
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

/** Height a collapsed body is clipped to in compact opt-in / legacy mode (dp); web: 320px. */
internal const val RaftLongMessageCollapseMaxHeightDp = 320

/** Default wall-of-text guardrail height when `long_message_auto_fold_v0` is enabled (dp); web: 600px. */
internal const val RaftLongMessageAutoFoldMaxHeightDp = 600

/** Height a collapsed chat code block is clipped to when `long_message_auto_fold_v0` is enabled (dp); web: 360px. */
internal const val RaftCodeBlockCollapseMaxHeightDp = 360

/** Share of the thread viewport height a collapsed body may take at most (short viewports). */
internal const val RaftLongMessageCollapseViewportFraction = 0.8f

/** Share of the thread viewport height a collapsed chat code block may take at most (web: 60%). */
internal const val RaftCodeBlockCollapseViewportFraction = 0.6f

/**
 * A body or code block must exceed the threshold by at least this much before it collapses, so
 * "Show more" / "Show all N lines" never reveals only a line or two (dp).
 */
internal const val RaftLongMessageCollapseMinHiddenDp = 48

/** Floor for collapsed thresholds in short viewports (dp); web `COLLAPSE_MIN_FLOOR_PX`. */
internal const val RaftLongMessageCollapseMinFloorDp = 160

/** Minimum safe floor even in ultra-short viewports (dp); web `Math.max(48, ...)`. */
internal const val RaftLongMessageCollapseMinSafeFloorDp = 48

/** Below this collapsed height, use the 24dp edge fade instead of the 48dp fade (dp); web `LONG_FADE_MIN_HEIGHT_PX`. */
internal const val RaftLongMessageCollapseShortFadeMinHeightDp = 120

/** Edge fade height when collapsed height is below [RaftLongMessageCollapseShortFadeMinHeightDp] (dp). */
internal const val RaftLongMessageCollapseShortFadeDp = 24

/** Height of the bottom fade on a collapsed body (dp); web: `h-12`. */
internal const val RaftLongMessageCollapseFadeDp = 48

/** Fixed height of the Show More / Collapse row, so its space can be reserved in the same pass (dp). */
internal const val RaftLongMessageCollapseToggleRowDp = 28

/** Height of the viewport-bottom pinned opaque Collapse bar (dp). */
internal const val RaftLongMessageCollapseStickyBarHeightDp = 32
internal val RaftLongMessageCollapseStickyBarHeight = RaftLongMessageCollapseStickyBarHeightDp.dp

internal const val RAFT_LONG_MESSAGE_TOGGLE_TAG = "long-message-collapse-toggle"
internal const val RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BAR_TAG = "long-message-sticky-collapse-bar"
internal const val RAFT_LONG_MESSAGE_STICKY_COLLAPSE_BUTTON_TAG = "long-message-sticky-collapse-button"

internal const val RaftCodeBlockExpansionCacheLimit = 200

/**
 * Read-only evaluation of [LONG_MESSAGE_AUTO_FOLD_FEATURE_FLAG_KEY] for [serverId] + diagnostics
 * override [registry]. Safe to call in composition (never writes registry state).
 */
internal fun resolveLongMessageAutoFoldFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean {
    val normalizedServerId = serverId?.trim().orEmpty()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isEnabled(ServerId(normalizedServerId), LONG_MESSAGE_AUTO_FOLD_FEATURE_FLAG_KEY) == true
    val snapshot = registry.snapshot(LONG_MESSAGE_AUTO_FOLD_FEATURE_FLAG_KEY)
    if (!snapshot.entitled) return serverEffective
    return when (snapshot.mode) {
        DiagnosticFeatureFlagOverrideMode.ForceOn -> true
        DiagnosticFeatureFlagOverrideMode.ForceOff -> false
        DiagnosticFeatureFlagOverrideMode.Server -> serverEffective
    }
}

/** Records the diagnostics override decision off composition when diagnostics are entitled. */
internal fun recordLongMessageAutoFoldFlagDecision(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    environmentId: String,
    accountId: String,
    serverId: String,
) {
    val scope =
        DiagnosticFeatureFlagScope(
            environmentId = environmentId.trim().trimEnd('/'),
            accountId = accountId.trim(),
            serverId = serverId.trim(),
        )
    if (!scope.isValidFor(DiagnosticFeatureFlagScopeKind.ServerExact)) return
    if (!registry.snapshot(LONG_MESSAGE_AUTO_FOLD_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isEnabled(ServerId(scope.serverId), LONG_MESSAGE_AUTO_FOLD_FEATURE_FLAG_KEY) == true
    registry.decide(key = LONG_MESSAGE_AUTO_FOLD_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}

/**
 * Observes [LONG_MESSAGE_AUTO_FOLD_FEATURE_FLAG_KEY] for [serverId] plus local diagnostics overrides.
 */
@Composable
internal fun rememberLongMessageAutoFoldFlag(
    provider: RaftSharedStoreProvider?,
    serverId: String?,
): Boolean {
    val flags = provider?.serverFeatureFlags
    val flagRevision = flags?.snapshotRevision?.collectAsState()?.value ?: 0L
    val overrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(LONG_MESSAGE_AUTO_FOLD_FEATURE_FLAG_KEY) }
    val overrideRevision by overrideRevisions.collectAsState()
    var sessionRevision by remember(provider) { mutableLongStateOf(0L) }
    LaunchedEffect(provider) {
        provider?.authStore?.sessionChanges?.collect { sessionRevision += 1L }
    }
    val scope =
        remember(provider, serverId, sessionRevision) {
            readLongMessageAutoFoldScope(provider, serverId)
        }
    LaunchedEffect(provider, scope, flagRevision) {
        recordLongMessageAutoFoldFlagDecision(
            serverFeatureFlags = flags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            environmentId = scope.environmentId,
            accountId = scope.accountId,
            serverId = scope.serverId,
        )
    }
    return remember(flags, scope.serverId, flagRevision, overrideRevision) {
        resolveLongMessageAutoFoldFlag(
            serverFeatureFlags = flags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            serverId = scope.serverId,
        )
    }
}

private fun readLongMessageAutoFoldScope(
    provider: RaftSharedStoreProvider?,
    serverId: String?,
): DiagnosticFeatureFlagScope {
    val session = runCatching { provider?.authStore?.readCommittedSessionSnapshot() }.getOrNull()
    val effectiveServerId =
        serverId?.trim()?.takeIf { it.isNotEmpty() }
            ?: session?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: session?.servers?.firstOrNull()?.id?.trim().orEmpty()
    val environmentId = runCatching { provider?.apiEnvironmentStore?.current()?.apiBaseUrl }.getOrNull().orEmpty()
    return DiagnosticFeatureFlagScope(
        environmentId = environmentId.trim().trimEnd('/'),
        accountId = session?.user?.id?.trim().orEmpty(),
        serverId = effectiveServerId,
    )
}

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
 * Web `resolveCollapseThresholdPx` parity (`slock#19321`): applies [maxThresholdPx], caps at
 * [fraction] of [viewportHeightPx], and keeps at least `min(minFloorPx, max(minSafeFloorPx,
 * viewportHeightPx - toggleReservePx))` so short split-screen / landscape viewports never fold
 * into an unusable sliver. Without a viewport yet, returns `0` (nothing collapses).
 */
internal fun raftCollapseThresholdPx(
    viewportHeightPx: Int,
    maxThresholdPx: Int,
    fraction: Float,
    minFloorPx: Int,
    toggleReservePx: Int,
    minSafeFloorPx: Int,
): Int {
    if (viewportHeightPx <= 0) return 0
    val floorPx = minOf(minFloorPx, maxOf(minSafeFloorPx, viewportHeightPx - toggleReservePx))
    val cappedPx = (viewportHeightPx * fraction).toInt()
    return minOf(maxThresholdPx, maxOf(floorPx, cappedPx)).coerceAtLeast(0)
}

/**
 * Web `fadeMaskClassForHeight` parity: below `120dp` (`shortFadeMinHeightPx`) use the `24dp` edge
 * fade instead of the `48dp` fade so the collapsed preview remains legible.
 */
internal fun raftLongMessageFadeHeightPx(
    thresholdPx: Int,
    shortFadeMinHeightPx: Int,
    shortFadePx: Float,
    longFadePx: Float,
): Float = if (thresholdPx in 1 until shortFadeMinHeightPx) shortFadePx else longFadePx

/**
 * Counts source lines in a code block (web `countCodeSourceLines`, `slock#19321`): ignores a single
 * trailing `\r\n`, `\n`, or `\r` sentinel appended by Markdown fences, and counts logical source
 * lines rather than soft-wrapped visual lines.
 */
internal fun raftCodeBlockSourceLineCount(code: String): Int {
    if (code.isEmpty()) return 0
    val endExclusive =
        when {
            code.endsWith("\r\n") -> code.length - 2
            code.endsWith('\n') || code.endsWith('\r') -> code.length - 1
            else -> code.length
        }
    if (endExclusive <= 0) return 1
    var lines = 1
    var index = 0
    while (index < endExclusive) {
        val ch = code[index]
        if (ch == '\r') {
            lines += 1
            if (index + 1 < endExclusive && code[index + 1] == '\n') {
                index += 1
            }
        } else if (ch == '\n') {
            lines += 1
        }
        index += 1
    }
    return lines
}

/** Stable cache key per chat code block (`messageId + scopePrefix + blockKey + length + FNV-1a`). */
internal fun raftCodeBlockCollapseKey(
    messageId: String,
    scopePrefix: String,
    blockKey: String?,
    code: String,
): String {
    var hash = 0x811C9DC5u
    for (i in code.indices) {
        hash = hash xor code[i].code.toUInt()
        hash *= 0x01000193u
    }
    val slot = if (scopePrefix.isEmpty()) blockKey.orEmpty() else "$scopePrefix:${blockKey.orEmpty()}"
    return "$messageId:$slot:${code.length}:${hash.toString(36)}"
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
 * cannot reach the collapse threshold (short text with no bilingual duplicate, no inline markdown
 * image, no resolved quote cards, no code fence when [autoFoldEnabled], and normal font scale),
 * allowing the row to take the zero-overhead pass-through (`controller = null`).
 */
internal fun raftLongMessageMayExceedCollapseThreshold(
    body: String,
    hasBilingualOriginalBody: Boolean,
    hasResolvedQuotes: Boolean = false,
    fontScale: Float = 1f,
    autoFoldEnabled: Boolean = false,
): Boolean {
    if (hasBilingualOriginalBody || hasResolvedQuotes) return true
    if (fontScale > 1.3f) return true
    if (body.length >= 180) return true
    if (autoFoldEnabled && ("```" in body || "~~~" in body)) return true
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
 * Scroll plan when collapsing an inner chat code block (`#proj-chat:#76`, web
 * `scrollElementTopIntoViewAfterShrink`):
 * - If the code block's own top ([codeBlockTopBefore]) is already inside the viewport (`>= 0`),
 *   keep both the enclosing row's top and the code block's top stationary.
 * - If the code block's own top has scrolled above the viewport top (`< 0`), shift the row down
 *   ONLY by `-codeBlockTopBefore` so the code block's own top lands at `0` (never jumping up to
 *   the top of a long enclosing message).
 */
internal fun raftCodeBlockCollapseScrollPlan(
    reverseLayout: Boolean,
    forwardIndex: Int,
    totalItemsCount: Int,
    itemTopBefore: Int,
    rawItemOffsetBefore: Int,
    codeBlockTopBefore: Int,
    heightShrinkPx: Int,
): RaftLongMessageToggleScrollPlan {
    val topShift = if (codeBlockTopBefore < 0) -codeBlockTopBefore else 0
    val desiredItemTop = itemTopBefore + topShift
    if (!reverseLayout) {
        val request =
            if (topShift != 0) {
                RaftLongMessageRawScrollRequest(rawIndex = forwardIndex, scrollOffset = -desiredItemTop)
            } else {
                null
            }
        return RaftLongMessageToggleScrollPlan(desiredItemTop, request)
    }
    val heightDelta = -heightShrinkPx.coerceAtLeast(0)
    val bottomShift = heightDelta + topShift
    if (bottomShift == 0) return RaftLongMessageToggleScrollPlan(desiredItemTop, null)
    val rawOffsetAfter = rawItemOffsetBefore - bottomShift
    return RaftLongMessageToggleScrollPlan(
        desiredTop = desiredItemTop,
        rawScrollRequest =
            RaftLongMessageRawScrollRequest(
                rawIndex = reversedThreadListIndex(forwardIndex, totalItemsCount),
                scrollOffset = -rawOffsetAfter,
            )
    )
}

/** Snapshot of an expanded overflowing block evaluated for viewport-bottom pinning. */
internal data class RaftStickyCollapseCandidate(
    val targetKey: String,
    val messageId: String,
    val isCodeBlock: Boolean,
    val alignEnd: Boolean,
    val topY: Float,
    val bottomY: Float,
    val startX: Float,
    val endX: Float,
    val onCollapse: () -> Unit,
)

/** Active single-winner target rendered by the viewport-bottom opaque Collapse bar overlay. */
@Immutable
internal data class RaftStickyCollapseTarget(
    val targetKey: String,
    val messageId: String,
    val isCodeBlock: Boolean,
    val alignEnd: Boolean,
    val startOffsetPx: Int,
    val endOffsetPx: Int,
    val onCollapse: () -> Unit,
) {
    fun visuallyMatches(other: RaftStickyCollapseTarget?): Boolean =
        other != null &&
            targetKey == other.targetKey &&
            alignEnd == other.alignEnd &&
            startOffsetPx == other.startOffsetPx &&
            endOffsetPx == other.endOffsetPx
}

/**
 * Selects the single expanded block whose in-flow `Collapse` toggle sits below
 * [effectiveViewportBottomPx] while its expanded body is still visible above the pinned bar.
 * An outer message always takes precedence over an inner code block so two bars never stack.
 */
internal fun selectStickyCollapseTarget(
    candidates: Collection<RaftStickyCollapseCandidate>,
    viewportLeftPx: Float,
    viewportWidthPx: Float,
    effectiveViewportBottomPx: Float,
    stickyBarHeightPx: Float,
): RaftStickyCollapseTarget? {
    if (candidates.isEmpty() || viewportWidthPx <= 0f || effectiveViewportBottomPx <= 0f) return null
    val pinCeilingY = effectiveViewportBottomPx - stickyBarHeightPx
    var winner: RaftStickyCollapseCandidate? = null
    for (candidate in candidates) {
        if (candidate.topY < pinCeilingY && candidate.bottomY > effectiveViewportBottomPx + 0.5f) {
            val current = winner
            val replaces =
                when {
                    current == null -> true
                    !candidate.isCodeBlock && current.isCodeBlock -> true
                    candidate.isCodeBlock && !current.isCodeBlock -> false
                    else -> candidate.topY > current.topY
                }
            if (replaces) winner = candidate
        }
    }
    val chosen = winner ?: return null
    val maxInsetPx = (viewportWidthPx * 0.75f).coerceAtLeast(0f)
    val startOffsetPx = (chosen.startX - viewportLeftPx).coerceIn(0f, maxInsetPx).roundToInt()
    val viewportRightPx = viewportLeftPx + viewportWidthPx
    val endOffsetPx = (viewportRightPx - chosen.endX).coerceIn(0f, maxInsetPx).roundToInt()
    return RaftStickyCollapseTarget(
        targetKey = chosen.targetKey,
        messageId = chosen.messageId,
        isCodeBlock = chosen.isCodeBlock,
        alignEnd = chosen.alignEnd,
        startOffsetPx = startOffsetPx,
        endOffsetPx = endOffsetPx,
        onCollapse = chosen.onCollapse,
    )
}

/**
 * Context contract bridging chat message bodies (`RaftLongMessageCollapsibleBody`) and Markdown
 * fenced/indented code blocks (`RaftMarkdownCodeBlockContent`). Null outside chat message bodies
 * (or when `long_message_auto_fold_v0` is OFF), so document/attachment previews, quoted replies,
 * forwarded bundles, Mermaid fallbacks, and share captures never fold code blocks.
 */
@Stable
internal interface RaftCodeBlockCollapseHost {
    val messageId: String
    val blockKeyPrefix: String
    val thresholdPx: Int
    val collapseGeneration: Int
    val messageHasStickyCollapse: Boolean
    fun fadePaint(): Paint
    fun isExpanded(cacheKey: String): Boolean
    fun registerExpandedOverflowingChild(cacheKey: String)
    fun unregisterExpandedOverflowingChild(cacheKey: String)
    fun onChildExpand(cacheKey: String, heightGrowPx: Int)
    fun onChildCollapse(cacheKey: String, codeBlockTopInWindowPx: Float?, heightShrinkPx: Int)
    fun updateStickyCandidate(targetKey: String, coordinates: LayoutCoordinates, onCollapse: () -> Unit)
    fun unregisterStickyCandidate(targetKey: String)
}

internal val LocalRaftCodeBlockCollapseHost = compositionLocalOf<RaftCodeBlockCollapseHost?> { null }

/**
 * Derives a scoped [RaftCodeBlockCollapseHost] with a distinct [prefix] when a message body
 * renders multiple independent Markdown trees (quote-reply segments, bilingual original text) so
 * identical code blocks at the same AST offset never collide on collapse state.
 */
@Composable
internal fun RaftCodeBlockCollapseScopedHost(
    prefix: String,
    content: @Composable () -> Unit,
) {
    val parent = LocalRaftCodeBlockCollapseHost.current
    if (parent == null) {
        content()
        return
    }
    val scoped =
        remember(parent, prefix) {
            val combinedPrefix = if (parent.blockKeyPrefix.isEmpty()) prefix else "${parent.blockKeyPrefix}:$prefix"
            object : RaftCodeBlockCollapseHost by parent {
                override val blockKeyPrefix: String = combinedPrefix
            }
        }
    CompositionLocalProvider(LocalRaftCodeBlockCollapseHost provides scoped, content = content)
}

/** Stable sticky-collapse target key for an outer message body. */
internal fun raftOuterMessageStickyTargetKey(messageId: String): String = "msg:$messageId"

/** Stable sticky-collapse target key for an inner chat code block. */
internal fun raftCodeBlockStickyTargetKey(cacheKey: String): String = "code:$cacheKey"

/**
 * Per-thread collapse state, remembered for the life of one thread open: the expanded message ids
 * (kept while rows scroll away and back), expanded chat code-block keys (bounded LRU), outer/inner
 * coordination state, viewport-bottom sticky `Collapse` arbitration, and the active thresholds.
 */
@Stable
internal class RaftLongMessageCollapseController(
    initialAutoFoldEnabled: Boolean = false,
    initialCompactMode: Boolean = false,
) {
    private class LiveStickyCandidate(
        val targetKey: String,
        val messageId: String,
        val isCodeBlock: Boolean,
        val alignEnd: Boolean,
        var coordinates: LayoutCoordinates,
        var onCollapse: () -> Unit,
    )

    private data class ViewportThresholdMetrics(
        val defaultMaxPx: Int,
        val compactMaxPx: Int,
        val codeBlockMaxPx: Int,
        val minFloorPx: Int,
        val minSafeFloorPx: Int,
        val toggleReservePx: Int,
    )

    // One MutableState per key: a row reads only its own entry, so a toggle or a newly collapsible
    // body recomposes/remeasures that row alone (a SnapshotStateMap read subscribes to the map).
    private val expandedIds = HashMap<String, MutableState<Boolean>>()
    private val collapsibleKeys = HashMap<String, MutableState<Boolean>>()
    private val contentHeights = HashMap<String, Int>()
    private val lastContentKeyByMessageId = HashMap<String, String>()

    // Bounded LRU of expanded chat code blocks (web CODE_BLOCK_EXPANSION_CACHE_LIMIT = 200).
    private val expandedCodeBlocks = LinkedHashMap<String, Boolean>()
    private val codeBlockExpandedStates = HashMap<String, MutableState<Boolean>>()
    private val collapseGenerations = HashMap<String, MutableIntState>()
    private val expandedChildCodeBlockIds = HashMap<String, MutableSet<String>>()
    private val suppressedChildCounts = HashMap<String, MutableIntState>()

    // Plain viewport/candidate mirrors (#proj-mobile:#486): zero snapshot writes on idle scroll.
    private var viewport: RaftLongMessageViewport? = null
    private var lastThresholdMetrics: ViewportThresholdMetrics? = null
    private var legacyMaxThresholdPx: Int = 0
    private var cachedFadePaint: Paint? = null
    private var latestViewportCoordinates: LayoutCoordinates? = null
    private var lastBottomInsetPx: Float = 0f
    private var lastStickyBarHeightPx: Float = 0f
    internal var topContentInsetPx: Int = 0

    private val stickyCandidates = LinkedHashMap<String, LiveStickyCandidate>()
    private var publishedHasStickyCandidates: Boolean = false
    private val hasStickyCandidatesState = mutableStateOf(false)
    private var publishedStickyTarget: RaftStickyCollapseTarget? = null
    private val activeStickyCollapseTargetState = mutableStateOf<RaftStickyCollapseTarget?>(null)

    var autoFoldEnabled by mutableStateOf(initialAutoFoldEnabled)
        private set

    var compactMode by mutableStateOf(initialCompactMode)
        private set

    var thresholdPx by mutableIntStateOf(0)
        private set

    var codeBlockThresholdPx by mutableIntStateOf(0)
        private set

    /** True only while at least one expanded overflowing block is mounted in the list. */
    val hasStickyCandidates: Boolean
        get() = hasStickyCandidatesState.value

    /** Currently pinned bottom Collapse target, or null when no expanded block extends past bottom. */
    val activeStickyCollapseTarget: RaftStickyCollapseTarget?
        get() = activeStickyCollapseTargetState.value

    /**
     * Single lazily-allocated [Paint] reused across all clipped rows and code blocks on the UI draw
     * thread so short messages and unclipped lists never allocate native Skia `SkPaint` objects.
     */
    internal fun fadePaint(): Paint = cachedFadePaint ?: Paint().also { cachedFadePaint = it }

    /** Non-allocating read of [expandedIds] for measure passes before a row becomes collapsible. */
    internal fun isExpandedPeek(messageId: String): Boolean = expandedIds[messageId]?.value == true

    /** Non-allocating peek of active expanded overflowing code blocks inside [messageId]. */
    internal fun suppressedChildCountPeek(messageId: String): Int =
        expandedChildCodeBlockIds[messageId]?.size ?: 0

    /** Reactive read of active expanded overflowing code blocks inside [messageId]. */
    internal fun suppressedChildCount(messageId: String): Int =
        suppressedChildCounts.getOrPut(messageId) {
            mutableIntStateOf(expandedChildCodeBlockIds[messageId]?.size ?: 0)
        }.intValue

    internal fun collapseGeneration(messageId: String): Int =
        collapseGenerations.getOrPut(messageId) { mutableIntStateOf(0) }.intValue

    internal fun expandedStateCountForTest(): Int = expandedIds.size

    internal fun expandedCodeBlockCountForTest(): Int = expandedCodeBlocks.size

    internal fun hasFadePaintAllocatedForTest(): Boolean = cachedFadePaint != null

    /**
     * Updates the active feature flag ([autoFoldEnabled]) and per-conversation compact preference
     * ([compactMode]), recomputing thresholds immediately from the latest measured viewport.
     */
    fun updateMode(autoFoldEnabled: Boolean, compactMode: Boolean) {
        val wasAutoFold = this.autoFoldEnabled
        val modeChanged = wasAutoFold != autoFoldEnabled || this.compactMode != compactMode
        if (!modeChanged) return
        this.autoFoldEnabled = autoFoldEnabled
        this.compactMode = compactMode
        if (!autoFoldEnabled && wasAutoFold) {
            clearStickyCandidates()
        }
        recomputeThresholds()
    }

    /**
     * Legacy viewport measurement hook (kept for flag-OFF callers and unit tests).
     * [maxThresholdPx] is [RaftLongMessageCollapseMaxHeightDp] in px.
     */
    fun onViewportMeasured(width: Int, height: Int, maxThresholdPx: Int) {
        if (width <= 0 || height <= 0) return
        val next = raftLongMessageStableViewport(viewport, RaftLongMessageViewport(width, height))
        viewport = next
        legacyMaxThresholdPx = maxThresholdPx
        lastThresholdMetrics = null
        val threshold = raftLongMessageCollapseThresholdPx(next.height, maxThresholdPx)
        applyOuterThreshold(threshold)
    }

    /**
     * Viewport measurement hook with full web-parity metrics (`600dp`/`320dp` at `80%`, `360dp` at
     * `60%`, `160dp` floor, `28dp` toggle reserve).
     */
    fun onViewportMeasured(
        width: Int,
        height: Int,
        defaultMaxPx: Int,
        compactMaxPx: Int,
        codeBlockMaxPx: Int,
        minFloorPx: Int,
        minSafeFloorPx: Int,
        toggleReservePx: Int,
    ) {
        if (width <= 0 || height <= 0) return
        val next = raftLongMessageStableViewport(viewport, RaftLongMessageViewport(width, height))
        viewport = next
        lastThresholdMetrics =
            ViewportThresholdMetrics(
                defaultMaxPx = defaultMaxPx,
                compactMaxPx = compactMaxPx,
                codeBlockMaxPx = codeBlockMaxPx,
                minFloorPx = minFloorPx,
                minSafeFloorPx = minSafeFloorPx,
                toggleReservePx = toggleReservePx,
            )
        recomputeThresholds()
    }

    private fun recomputeThresholds() {
        val currentViewport = viewport ?: return
        val metrics = lastThresholdMetrics
        if (metrics == null) {
            if (legacyMaxThresholdPx > 0) {
                applyOuterThreshold(raftLongMessageCollapseThresholdPx(currentViewport.height, legacyMaxThresholdPx))
            }
            return
        }
        if (autoFoldEnabled) {
            val outerMaxPx = if (compactMode) metrics.compactMaxPx else metrics.defaultMaxPx
            val nextOuter =
                raftCollapseThresholdPx(
                    viewportHeightPx = currentViewport.height,
                    maxThresholdPx = outerMaxPx,
                    fraction = RaftLongMessageCollapseViewportFraction,
                    minFloorPx = metrics.minFloorPx,
                    toggleReservePx = metrics.toggleReservePx,
                    minSafeFloorPx = metrics.minSafeFloorPx,
                )
            val nextCode =
                raftCollapseThresholdPx(
                    viewportHeightPx = currentViewport.height,
                    maxThresholdPx = metrics.codeBlockMaxPx,
                    fraction = RaftCodeBlockCollapseViewportFraction,
                    minFloorPx = metrics.minFloorPx,
                    toggleReservePx = metrics.toggleReservePx,
                    minSafeFloorPx = metrics.minSafeFloorPx,
                )
            applyOuterThreshold(nextOuter)
            if (nextCode != codeBlockThresholdPx) codeBlockThresholdPx = nextCode
        } else {
            val nextOuter = raftLongMessageCollapseThresholdPx(currentViewport.height, metrics.compactMaxPx)
            applyOuterThreshold(nextOuter)
            if (codeBlockThresholdPx != 0) codeBlockThresholdPx = 0
        }
    }

    private fun applyOuterThreshold(nextThreshold: Int) {
        val previous = thresholdPx
        if (nextThreshold == previous) return
        // When threshold grows (e.g. compact 320dp -> default 600dp or viewport taller), clear the
        // one-way hysteresis latch so bodies inside the new hysteresis band re-evaluate cleanly.
        if (nextThreshold > previous) {
            collapsibleKeys.values.forEach { state ->
                if (state.value) state.value = false
            }
        }
        thresholdPx = nextThreshold
    }

    private fun expandedState(messageId: String): MutableState<Boolean> =
        expandedIds.getOrPut(messageId) { mutableStateOf(false) }

    private fun collapsibleState(contentKey: String): MutableState<Boolean> =
        collapsibleKeys.getOrPut(contentKey) { mutableStateOf(false) }

    fun isExpanded(messageId: String): Boolean = expandedState(messageId).value

    fun setExpanded(messageId: String, expanded: Boolean) {
        val state = expandedState(messageId)
        if (state.value != expanded) state.value = expanded
        if (!expanded) {
            collapseChildCodeBlocksForMessage(messageId)
        }
    }

    /** Jump-to-message and in-body search hits open the message fully. */
    fun autoExpand(messageId: String?) {
        val id = messageId?.takeIf { it.isNotBlank() } ?: return
        setExpanded(id, true)
    }

    fun isCollapsible(contentKey: String): Boolean = collapsibleState(contentKey).value

    /**
     * Whether [messageId] is currently collapsed at the outer message threshold (collapsible, not
     * expanded, and not suppressed by an expanded child code block).
     */
    internal fun isOuterMessageCollapsed(messageId: String, contentKey: String): Boolean =
        collapsibleKeys[contentKey]?.value == true &&
            !isExpandedPeek(messageId) &&
            suppressedChildCountPeek(messageId) == 0

    /**
     * Prunes stale child-code-block suppression entries if [messageId]'s rendered body changed
     * (e.g. message edit or translation toggle) so removed blocks cannot suppress outer folding.
     */
    internal fun syncMessageContentKey(
        messageId: String,
        contentKey: String,
        hasBilingualOriginalBody: Boolean = true,
    ) {
        val previous = lastContentKeyByMessageId[messageId]
        if (previous != null && previous != contentKey) {
            val cleared = expandedChildCodeBlockIds.remove(messageId)
            if (!cleared.isNullOrEmpty()) {
                suppressedChildCounts[messageId]?.let { if (it.intValue != 0) it.intValue = 0 }
            }
        } else if (!hasBilingualOriginalBody) {
            val origPrefix = "$messageId:orig:"
            val set = expandedChildCodeBlockIds[messageId]
            if (set != null && set.removeAll { it.startsWith(origPrefix) }) {
                val nextSize = set.size
                if (nextSize == 0) expandedChildCodeBlockIds.remove(messageId)
                suppressedChildCounts[messageId]?.let { if (it.intValue != nextSize) it.intValue = nextSize }
            }
        }
        lastContentKeyByMessageId[messageId] = contentKey
    }

    /** Records a measurement and returns whether the body is collapsible (see [raftLongMessageCollapsible]). */
    fun recordMeasurement(messageId: String, contentKey: String, contentHeightPx: Int, minHiddenPx: Int): Boolean {
        contentHeights[messageId] = contentHeightPx
        val state = collapsibleState(contentKey)
        val now = raftLongMessageCollapsible(state.value, contentHeightPx, thresholdPx, minHiddenPx)
        if (now != state.value) state.value = now
        return now
    }

    /**
     * Records body height while outer folding is suppressed by an expanded inner code block without
     * latching `collapsibleKeys[contentKey]` — preventing a body inside the 48dp hysteresis band
     * (e.g. 620dp at 600dp threshold) from spuriously collapsing once the inner block folds back.
     */
    internal fun recordSuppressedMeasurement(messageId: String, contentHeightPx: Int) {
        contentHeights[messageId] = contentHeightPx
    }

    /** Height change of [messageId]'s body when it expands (positive) or collapses (negative). */
    fun toggleHeightDelta(messageId: String, expanding: Boolean): Int {
        val content = contentHeights[messageId] ?: return 0
        val threshold = thresholdPx
        if (threshold <= 0 || content <= threshold) return 0
        val hidden = content - threshold
        return if (expanding) hidden else -hidden
    }

    // --- Independent chat code-block collapse state -----------------------------------------

    fun isCodeBlockExpanded(cacheKey: String): Boolean =
        codeBlockExpandedStates.getOrPut(cacheKey) {
            mutableStateOf(expandedCodeBlocks.containsKey(cacheKey))
        }.value

    fun setCodeBlockExpanded(cacheKey: String, expanded: Boolean) {
        if (expanded) {
            expandedCodeBlocks.remove(cacheKey)
            expandedCodeBlocks[cacheKey] = true
            while (expandedCodeBlocks.size > RaftCodeBlockExpansionCacheLimit) {
                val oldest = expandedCodeBlocks.entries.iterator().next().key
                expandedCodeBlocks.remove(oldest)
                codeBlockExpandedStates[oldest]?.let { if (it.value) it.value = false }
                unregisterExpandedOverflowingChild(oldest.substringBefore(':'), oldest)
                unregisterStickyCandidate(raftCodeBlockStickyTargetKey(oldest))
            }
        } else {
            expandedCodeBlocks.remove(cacheKey)
        }
        val state = codeBlockExpandedStates.getOrPut(cacheKey) { mutableStateOf(expanded) }
        if (state.value != expanded) state.value = expanded
    }

    fun registerExpandedOverflowingChild(messageId: String, cacheKey: String) {
        val set = expandedChildCodeBlockIds.getOrPut(messageId) { HashSet() }
        if (set.add(cacheKey)) {
            suppressedChildCounts.getOrPut(messageId) { mutableIntStateOf(0) }.intValue = set.size
        }
    }

    fun unregisterExpandedOverflowingChild(messageId: String, cacheKey: String) {
        val set = expandedChildCodeBlockIds[messageId] ?: return
        if (set.remove(cacheKey)) {
            val nextSize = set.size
            if (nextSize == 0) expandedChildCodeBlockIds.remove(messageId)
            suppressedChildCounts[messageId]?.let { if (it.intValue != nextSize) it.intValue = nextSize }
        }
    }

    private fun collapseChildCodeBlocksForMessage(messageId: String) {
        val prefix = "$messageId:"
        val keysToRemove = expandedCodeBlocks.keys.filter { it.startsWith(prefix) }
        for (key in keysToRemove) {
            expandedCodeBlocks.remove(key)
        }
        codeBlockExpandedStates.forEach { (key, state) ->
            if (key.startsWith(prefix) && state.value) {
                state.value = false
            }
        }
        expandedChildCodeBlockIds.remove(messageId)
        suppressedChildCounts[messageId]?.let { if (it.intValue != 0) it.intValue = 0 }
        val genState = collapseGenerations.getOrPut(messageId) { mutableIntStateOf(0) }
        genState.intValue += 1
        unregisterStickyCandidatesForMessage(messageId)
    }

    // --- Viewport-bottom sticky Collapse bar tracking ---------------------------------------

    internal fun viewportTopInWindowPx(): Float? =
        latestViewportCoordinates?.takeIf { it.isAttached }?.positionInWindow()?.y

    internal fun onViewportPlaced(coordinates: LayoutCoordinates) {
        latestViewportCoordinates = coordinates
        if (stickyCandidates.isNotEmpty()) {
            recomputeStickyCollapseTarget()
        }
    }

    internal fun updateStickyCandidate(
        targetKey: String,
        messageId: String,
        isCodeBlock: Boolean,
        alignEnd: Boolean,
        coordinates: LayoutCoordinates,
        onCollapse: () -> Unit,
    ) {
        if (!autoFoldEnabled) return
        val existing = stickyCandidates[targetKey]
        if (existing != null) {
            existing.coordinates = coordinates
            existing.onCollapse = onCollapse
        } else {
            stickyCandidates[targetKey] =
                LiveStickyCandidate(
                    targetKey = targetKey,
                    messageId = messageId,
                    isCodeBlock = isCodeBlock,
                    alignEnd = alignEnd,
                    coordinates = coordinates,
                    onCollapse = onCollapse,
                )
        }
        publishHasStickyCandidates(stickyCandidates.isNotEmpty())
        recomputeStickyCollapseTarget()
    }

    internal fun unregisterStickyCandidate(targetKey: String) {
        if (stickyCandidates.remove(targetKey) != null) {
            publishHasStickyCandidates(stickyCandidates.isNotEmpty())
            recomputeStickyCollapseTarget()
        }
    }

    private fun unregisterStickyCandidatesForMessage(messageId: String) {
        var removed = false
        val iterator = stickyCandidates.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.messageId == messageId) {
                iterator.remove()
                removed = true
            }
        }
        if (removed) {
            publishHasStickyCandidates(stickyCandidates.isNotEmpty())
            recomputeStickyCollapseTarget()
        }
    }

    private fun clearStickyCandidates() {
        if (stickyCandidates.isNotEmpty()) {
            stickyCandidates.clear()
        }
        publishHasStickyCandidates(false)
        publishStickyTarget(null)
    }

    internal fun lastBottomInsetPxForSync(): Float = lastBottomInsetPx

    internal fun updateStickyBarMetrics(bottomInsetPx: Float, stickyBarHeightPx: Float) {
        lastBottomInsetPx = bottomInsetPx
        if (stickyBarHeightPx > 0f) lastStickyBarHeightPx = stickyBarHeightPx
        if (stickyCandidates.isNotEmpty()) {
            recomputeStickyCollapseTarget(bottomInsetPx = bottomInsetPx, stickyBarHeightPx = stickyBarHeightPx)
        }
    }

    internal fun recomputeStickyCollapseTarget(
        bottomInsetPx: Float = lastBottomInsetPx,
        stickyBarHeightPx: Float = lastStickyBarHeightPx,
    ) {
        lastBottomInsetPx = bottomInsetPx
        if (stickyBarHeightPx > 0f) lastStickyBarHeightPx = stickyBarHeightPx
        if (!autoFoldEnabled || stickyCandidates.isEmpty()) {
            publishStickyTarget(null)
            return
        }
        val viewportCoords = latestViewportCoordinates?.takeIf { it.isAttached }
        if (viewportCoords == null) {
            publishStickyTarget(null)
            return
        }
        val viewportPos = viewportCoords.positionInWindow()
        val viewportWidth = viewportCoords.size.width.toFloat()
        val effectiveBottom = viewportPos.y + viewportCoords.size.height.toFloat() - bottomInsetPx
        val barHeight = lastStickyBarHeightPx.coerceAtLeast(1f)
        val snapshots = ArrayList<RaftStickyCollapseCandidate>(stickyCandidates.size)
        for (candidate in stickyCandidates.values) {
            val coords = candidate.coordinates
            if (!coords.isAttached) continue
            val pos = coords.positionInWindow()
            snapshots.add(
                RaftStickyCollapseCandidate(
                    targetKey = candidate.targetKey,
                    messageId = candidate.messageId,
                    isCodeBlock = candidate.isCodeBlock,
                    alignEnd = candidate.alignEnd,
                    topY = pos.y,
                    bottomY = pos.y + coords.size.height.toFloat(),
                    startX = pos.x,
                    endX = pos.x + coords.size.width.toFloat(),
                    onCollapse = candidate.onCollapse,
                )
            )
        }
        val next =
            selectStickyCollapseTarget(
                candidates = snapshots,
                viewportLeftPx = viewportPos.x,
                viewportWidthPx = viewportWidth,
                effectiveViewportBottomPx = effectiveBottom,
                stickyBarHeightPx = barHeight,
            )
        publishStickyTarget(next)
    }

    private fun publishHasStickyCandidates(value: Boolean) {
        if (publishedHasStickyCandidates != value) {
            publishedHasStickyCandidates = value
            hasStickyCandidatesState.value = value
        }
    }

    private fun publishStickyTarget(next: RaftStickyCollapseTarget?) {
        val current = publishedStickyTarget
        if (current == null && next == null) return
        if (next != null && next.visuallyMatches(current) && next.onCollapse === current?.onCollapse) return
        publishedStickyTarget = next
        activeStickyCollapseTargetState.value = next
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
    verticalContentPaddingPx: Int,
    autoFoldEnabled: Boolean = false,
    compactMode: Boolean = true,
): Modifier {
    val density = LocalDensity.current
    val defaultMaxPx = with(density) { RaftLongMessageAutoFoldMaxHeightDp.dp.roundToPx() }
    val compactMaxPx = with(density) { RaftLongMessageCollapseMaxHeightDp.dp.roundToPx() }
    val codeBlockMaxPx = with(density) { RaftCodeBlockCollapseMaxHeightDp.dp.roundToPx() }
    val minFloorPx = with(density) { RaftLongMessageCollapseMinFloorDp.dp.roundToPx() }
    val minSafeFloorPx = with(density) { RaftLongMessageCollapseMinSafeFloorDp.dp.roundToPx() }
    val toggleReservePx = with(density) { RaftLongMessageCollapseToggleRowDp.dp.roundToPx() }
    val stickyBarHeightPx = with(density) { RaftLongMessageCollapseStickyBarHeight.toPx() }
    SideEffect {
        controller.updateMode(autoFoldEnabled = autoFoldEnabled, compactMode = compactMode)
        controller.updateStickyBarMetrics(
            bottomInsetPx = controller.lastBottomInsetPxForSync(),
            stickyBarHeightPx = stickyBarHeightPx,
        )
    }
    return this then
        remember(
            controller,
            verticalContentPaddingPx,
            defaultMaxPx,
            compactMaxPx,
            codeBlockMaxPx,
            minFloorPx,
            minSafeFloorPx,
            toggleReservePx,
        ) {
            raftLongMessageCollapseViewportModifier(
                controller = controller,
                verticalContentPaddingPx = verticalContentPaddingPx,
                defaultMaxPx = defaultMaxPx,
                compactMaxPx = compactMaxPx,
                codeBlockMaxPx = codeBlockMaxPx,
                minFloorPx = minFloorPx,
                minSafeFloorPx = minSafeFloorPx,
                toggleReservePx = toggleReservePx,
            )
        }
}

// Remembered by the caller: a fresh `layout {}` lambda per recomposition would make the
// LazyColumn's modifier chain unequal and re-run its layout node update every time.
private fun raftLongMessageCollapseViewportModifier(
    controller: RaftLongMessageCollapseController,
    verticalContentPaddingPx: Int,
    defaultMaxPx: Int,
    compactMaxPx: Int,
    codeBlockMaxPx: Int,
    minFloorPx: Int,
    minSafeFloorPx: Int,
    toggleReservePx: Int,
): Modifier =
    Modifier.layout { measurable, constraints ->
        if (constraints.hasBoundedWidth && constraints.hasBoundedHeight) {
            controller.onViewportMeasured(
                width = constraints.maxWidth,
                height = (constraints.maxHeight - verticalContentPaddingPx).coerceAtLeast(0),
                defaultMaxPx = defaultMaxPx,
                compactMaxPx = compactMaxPx,
                codeBlockMaxPx = codeBlockMaxPx,
                minFloorPx = minFloorPx,
                minSafeFloorPx = minSafeFloorPx,
                toggleReservePx = toggleReservePx,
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
    bodyIdentityKey: String = contentKey,
    hasBilingualOriginalBody: Boolean = false,
    onCodeBlockExpand: (outerWasCollapsed: Boolean, heightGrowPx: Int) -> Unit = { _, _ -> },
    onCodeBlockCollapse: (codeBlockTopInWindowPx: Float?, heightShrinkPx: Int) -> Unit = { _, _ -> },
    content: @Composable () -> Unit
) {
    if (controller == null) {
        content()
        return
    }
    val autoFoldEnabled = controller.autoFoldEnabled
    val density = LocalDensity.current
    val minHiddenPx = with(density) { RaftLongMessageCollapseMinHiddenDp.dp.roundToPx() }
    val shortFadeMinHeightPx = with(density) { RaftLongMessageCollapseShortFadeMinHeightDp.dp.roundToPx() }
    val shortFadePx = with(density) { RaftLongMessageCollapseShortFadeDp.dp.toPx() }
    val longFadePx = with(density) { RaftLongMessageCollapseFadeDp.dp.toPx() }
    val fadePx =
        if (autoFoldEnabled) {
            raftLongMessageFadeHeightPx(
                thresholdPx = controller.thresholdPx,
                shortFadeMinHeightPx = shortFadeMinHeightPx,
                shortFadePx = shortFadePx,
                longFadePx = longFadePx,
            )
        } else {
            longFadePx
        }
    val toggleRowPx = with(density) { RaftLongMessageCollapseToggleRowDp.dp.roundToPx() }
    if (autoFoldEnabled) {
        SideEffect { controller.syncMessageContentKey(messageId, bodyIdentityKey, hasBilingualOriginalBody) }
    }
    val collapsible = controller.isCollapsible(contentKey)
    // Short messages (~95% of rows) never collapse; skip allocating/subscribing an expanded
    // MutableState entry until the row actually becomes collapsible. Measure still peeks
    // `controller.isExpandedPeek(messageId)` so pre-expanded focused/search messages never flash.
    val expanded = if (collapsible) controller.isExpanded(messageId) else false
    val suppressedChildCount = if (autoFoldEnabled) controller.suppressedChildCount(messageId) else 0
    val effectiveCollapsible = collapsible && !(autoFoldEnabled && suppressedChildCount > 0 && !expanded)
    val outerHasStickyCollapse = autoFoldEnabled && effectiveCollapsible && expanded
    val latestOnToggle = rememberUpdatedState(onToggle)
    val latestOnCodeBlockExpand = rememberUpdatedState(onCodeBlockExpand)
    val latestOnCodeBlockCollapse = rememberUpdatedState(onCodeBlockCollapse)
    val outerHasStickyCollapseState = rememberUpdatedState(outerHasStickyCollapse)
    val outerStickyTargetKey = remember(messageId) { raftOuterMessageStickyTargetKey(messageId) }
    if (autoFoldEnabled) {
        DisposableEffect(controller, outerStickyTargetKey, outerHasStickyCollapse) {
            if (!outerHasStickyCollapse) {
                controller.unregisterStickyCandidate(outerStickyTargetKey)
            }
            onDispose {
                controller.unregisterStickyCandidate(outerStickyTargetKey)
            }
        }
    }
    val codeBlockHost =
        if (autoFoldEnabled) {
            remember(controller, messageId, contentKey) {
                object : RaftCodeBlockCollapseHost {
                    override val messageId: String = messageId
                    override val blockKeyPrefix: String = ""
                    override val thresholdPx: Int
                        get() = controller.codeBlockThresholdPx
                    override val collapseGeneration: Int
                        get() = controller.collapseGeneration(messageId)
                    override val messageHasStickyCollapse: Boolean
                        get() = outerHasStickyCollapseState.value
                    override fun fadePaint(): Paint = controller.fadePaint()
                    override fun isExpanded(cacheKey: String): Boolean = controller.isCodeBlockExpanded(cacheKey)
                    override fun registerExpandedOverflowingChild(cacheKey: String) {
                        controller.registerExpandedOverflowingChild(messageId, cacheKey)
                    }
                    override fun unregisterExpandedOverflowingChild(cacheKey: String) {
                        controller.unregisterExpandedOverflowingChild(messageId, cacheKey)
                    }
                    override fun onChildExpand(cacheKey: String, heightGrowPx: Int) {
                        val outerWasCollapsed = controller.isOuterMessageCollapsed(messageId, contentKey)
                        controller.setCodeBlockExpanded(cacheKey, true)
                        controller.registerExpandedOverflowingChild(messageId, cacheKey)
                        latestOnCodeBlockExpand.value(outerWasCollapsed, heightGrowPx)
                    }
                    override fun onChildCollapse(
                        cacheKey: String,
                        codeBlockTopInWindowPx: Float?,
                        heightShrinkPx: Int,
                    ) {
                        controller.setCodeBlockExpanded(cacheKey, false)
                        controller.unregisterExpandedOverflowingChild(messageId, cacheKey)
                        controller.unregisterStickyCandidate(raftCodeBlockStickyTargetKey(cacheKey))
                        latestOnCodeBlockCollapse.value(codeBlockTopInWindowPx, heightShrinkPx)
                    }
                    override fun updateStickyCandidate(
                        targetKey: String,
                        coordinates: LayoutCoordinates,
                        onCollapse: () -> Unit,
                    ) {
                        controller.updateStickyCandidate(
                            targetKey = targetKey,
                            messageId = messageId,
                            isCodeBlock = true,
                            alignEnd = false,
                            coordinates = coordinates,
                            onCollapse = onCollapse,
                        )
                    }
                    override fun unregisterStickyCandidate(targetKey: String) {
                        controller.unregisterStickyCandidate(targetKey)
                    }
                }
            }
        } else {
            null
        }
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
    val outerCollapseCallback = remember(latestOnToggle) { { latestOnToggle.value() } }
    val outerTrackingModifier =
        remember(controller, outerHasStickyCollapse, outerStickyTargetKey, messageId, alignEnd, outerCollapseCallback) {
            if (outerHasStickyCollapse) {
                Modifier.onGloballyPositioned { coordinates ->
                    controller.updateStickyCandidate(
                        targetKey = outerStickyTargetKey,
                        messageId = messageId,
                        isCodeBlock = false,
                        alignEnd = alignEnd,
                        coordinates = coordinates,
                        onCollapse = outerCollapseCallback,
                    )
                }
            } else {
                Modifier
            }
        }
    Layout(
        modifier = outerTrackingModifier,
        content = {
            Layout(
                content = {
                    if (codeBlockHost != null) {
                        CompositionLocalProvider(
                            LocalRaftCodeBlockCollapseHost provides codeBlockHost,
                            content = content,
                        )
                    } else {
                        content()
                    }
                },
                modifier =
                    // Hit testing: content below the visible window must not take taps meant
                    // for rows underneath. Drawing is clipped in the same frame by drawFadeModifier.
                    if (effectiveCollapsible && !expanded) {
                        Modifier.clipToBounds().then(drawFadeModifier)
                    } else {
                        drawFadeModifier
                    }
            ) { measurables, constraints ->
                val unbounded = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                val effectiveExpanded = expanded || controller.isExpandedPeek(messageId)
                val suppressed =
                    autoFoldEnabled && !effectiveExpanded && controller.suppressedChildCountPeek(messageId) > 0
                if (measurables.size == 1) {
                    val placeable = measurables[0].measure(unbounded)
                    val width = placeable.width.coerceIn(constraints.minWidth, constraints.maxWidth)
                    val contentHeight = placeable.height
                    val nowEffectiveCollapsible =
                        if (suppressed) {
                            controller.recordSuppressedMeasurement(messageId, contentHeight)
                            false
                        } else {
                            controller.recordMeasurement(messageId, contentKey, contentHeight, minHiddenPx)
                        }
                    val visibleHeight =
                        raftLongMessageVisibleBodyHeight(
                            contentHeight,
                            controller.thresholdPx,
                            nowEffectiveCollapsible,
                            effectiveExpanded
                        )
                    layoutState.collapsible = nowEffectiveCollapsible
                    layoutState.clipped = visibleHeight < contentHeight
                    layout(width, visibleHeight) {
                        placeable.place(0, 0)
                    }
                } else {
                    val placeables = measurables.map { it.measure(unbounded) }
                    val width =
                        (placeables.maxOfOrNull { it.width } ?: 0).coerceIn(constraints.minWidth, constraints.maxWidth)
                    val contentHeight = placeables.maxOfOrNull { it.height } ?: 0
                    val nowEffectiveCollapsible =
                        if (suppressed) {
                            controller.recordSuppressedMeasurement(messageId, contentHeight)
                            false
                        } else {
                            controller.recordMeasurement(messageId, contentKey, contentHeight, minHiddenPx)
                        }
                    val visibleHeight =
                        raftLongMessageVisibleBodyHeight(
                            contentHeight,
                            controller.thresholdPx,
                            nowEffectiveCollapsible,
                            effectiveExpanded
                        )
                    layoutState.collapsible = nowEffectiveCollapsible
                    layoutState.clipped = visibleHeight < contentHeight
                    layout(width, visibleHeight) {
                        placeables.forEach { it.place(0, 0) }
                    }
                }
            }
            if (effectiveCollapsible) {
                RaftLongMessageToggle(
                    expanded = expanded,
                    autoFoldEnabled = autoFoldEnabled,
                    alignEnd = alignEnd,
                    onClick = onToggle,
                )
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
    autoFoldEnabled: Boolean,
    alignEnd: Boolean,
    onClick: () -> Unit
) {
    val hoistedRowStrings = LocalThreadMessageRowStrings.current
    val label =
        when {
            !expanded ->
                hoistedRowStrings?.longMessageShowMore ?: stringResource(Res.string.thread_long_message_show_more)
            autoFoldEnabled ->
                hoistedRowStrings?.longMessageCollapse ?: stringResource(Res.string.thread_long_message_collapse)
            else ->
                hoistedRowStrings?.longMessageShowLess ?: stringResource(Res.string.thread_long_message_show_less)
        }
    Box(
        modifier = Modifier.height(RaftLongMessageCollapseToggleRowDp.dp),
        contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        RaftTextLink(
            text = label,
            onClick = onClick,
            // #498: a finger just beside "Show more" toggles it instead of opening the thread.
            modifier =
                Modifier
                    .testTag(RAFT_LONG_MESSAGE_TOGGLE_TAG)
                    .threadMessageInlineControl(role = "long_message_toggle", onNearTap = onClick),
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
