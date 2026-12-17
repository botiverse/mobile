package build.raft.app.shell

import build.raft.designsystem.components.LocalRaftFrameInsets
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.components.RaftFrameInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.RaftAdaptiveDisplay
import build.raft.app.RaftAdaptivePaneEvent
import build.raft.app.RaftAdaptiveReservedRegion
import build.raft.app.RaftAdaptiveReservedRegionKind
import build.raft.app.RaftAdaptiveSideColumn
import build.raft.app.RaftColor
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.get
import build.raft.app.iconName
import build.raft.app.members.iconName
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.thread.icon
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftSideAction
import build.raft.designsystem.components.RaftSideActionColumn
import build.raft.designsystem.components.RaftSideActionColumnDefaults
import build.raft.designsystem.components.RaftSideActionColumnSide
import build.raft.designsystem.components.RaftSideColumnKeepOut
import build.raft.designsystem.components.rememberRaftStablePaddingValues

// iPhone Duo (raft-design #859, page-structure "Foldable phones" and "Frame insets"): on the outer
// screen, and on the inner screen held sideways, the system keeps a column on the camera's side.
// The page ends at the column's inner edge and the column holds the page's controls: Back first on
// a pushed page, then at most two page actions and a ⋯; on a top-level page the actions over the
// host's native (icon-only) tab bar. Off Duo nothing here draws or measures anything.
// Where the iOS host can (RaftSideActionHostBridge) and every button has an SF Symbol (each column
// icon has one, [raftSideColumnSystemSymbol]), the system draws the column's buttons and the column
// only keeps its width.

/**
 * The side-column facts for this window, mapped from the host's [RaftAdaptivePaneEvent] by
 * [toRaftSideColumnPosture] (one model: the event is the only reader of the payload). The default,
 * [None], is every Android window, every iPhone and iPad, and an iPhone Duo held where the system
 * keeps no column: pages lay out as they always have.
 *
 * - [sideColumn]: the system keeps a column (the outer screen; the inner screen held sideways).
 * - [stripEdge]: the column's PHYSICAL edge; it never mirrors in right-to-left.
 * - [stripWidth]: the column's width, its hairline included.
 * - [nativeTabBarHeight]: the native tab bar standing at the column's foot (0 when none).
 * - [keepOut]: the reserved regions (camera, fold) that cross the column, as vertical bands from
 *   the window's top, top first.
 */
@Immutable
internal data class RaftSideColumnPosture(
    val sideColumn: Boolean = false,
    val stripEdge: RaftSideActionColumnSide = RaftSideActionColumnSide.Right,
    val stripWidth: Dp = RaftSideActionColumnDefaults.Width,
    val nativeTabBarHeight: Dp = 0.dp,
    val keepOut: List<RaftSideColumnKeepOut> = emptyList(),
    /**
     * The window is on iPhone Duo's outer display (host `display == duoOuter`).
     */
    val duoOuter: Boolean = false,
    /**
     * The window is on iPhone Duo's inner display (host `display == duoInner`), held either way.
     * Upright there is no [sideColumn], but the screen is still the apps' desktop mode without the
     * top bar (raft-design #859 "The inner screen"; Kirby 2026-10-28).
     */
    val duoInner: Boolean = false,
    /**
     * Camera (`.occlusion`) reserved regions overlapping the main content canvas (outside any
     * active side column), in content-canvas-local points.
     */
    val contentOcclusionRegions: List<RaftAdaptiveReservedRegion> = emptyList(),
    /**
     * Fold hinge (`.division`) reserved regions overlapping the main content canvas, in
     * content-canvas-local points.
     */
    val divisionRegions: List<RaftAdaptiveReservedRegion> = emptyList(),
    /**
     * Extra top frame inset needed to keep interactive chrome (headers, popovers, tooltips) clear
     * of a top-edge `.occlusion` camera region inside the content canvas on Duo inner display.
     */
    val contentTopOcclusionInset: Dp = 0.dp,
) {
    /** True when the window is currently on either iPhone Duo display (outer or inner). */
    val isDuoDisplay: Boolean get() = duoOuter || duoInner

    companion object {
        val None = RaftSideColumnPosture()
    }
}

private const val MAX_TOP_OCCLUSION_ORIGIN_PT = 44f
private const val MAX_TOP_OCCLUSION_BOTTOM_PT = 120f

internal fun computeContentReservedRegions(
    reservedRegions: List<RaftAdaptiveReservedRegion>,
    contentLeftPt: Float,
    contentRightPt: Float,
): Triple<List<RaftAdaptiveReservedRegion>, List<RaftAdaptiveReservedRegion>, Dp> {
    if (reservedRegions.isEmpty() || contentRightPt <= contentLeftPt) {
        return Triple(emptyList(), emptyList(), 0.dp)
    }
    val occlusions = mutableListOf<RaftAdaptiveReservedRegion>()
    val divisions = mutableListOf<RaftAdaptiveReservedRegion>()
    var topOcclusionBottomPt = 0f
    for (region in reservedRegions) {
        if (!region.isValid()) continue
        val overlapLeft = maxOf(region.leftPt, contentLeftPt)
        val overlapRight = minOf(region.leftPt + region.widthPt, contentRightPt)
        if (overlapRight <= overlapLeft) continue
        val local =
            region.copy(
                leftPt = overlapLeft - contentLeftPt,
                widthPt = overlapRight - overlapLeft,
            )
        when (region.kind) {
            RaftAdaptiveReservedRegionKind.Occlusion -> {
                occlusions += local
                val bottomPt = region.topPt + region.heightPt
                if (region.topPt <= MAX_TOP_OCCLUSION_ORIGIN_PT && bottomPt <= MAX_TOP_OCCLUSION_BOTTOM_PT) {
                    topOcclusionBottomPt = maxOf(topOcclusionBottomPt, bottomPt)
                }
            }
            RaftAdaptiveReservedRegionKind.Division -> {
                divisions += local
            }
            RaftAdaptiveReservedRegionKind.Unknown -> Unit
        }
    }
    return Triple(
        occlusions.sortedBy { it.topPt },
        divisions.sortedBy { it.leftPt },
        topOcclusionBottomPt.coerceAtLeast(0f).dp,
    )
}

/**
 * The column from the host's window facts (points = dp). No column unless [sideColumn] is set and
 * [stripEdge] is a side: `left` / `right` are physical (iOS converts the system's logical edge),
 * so nothing here looks at the layout direction. A missing width falls back to the column's
 * default. The keep-out bands are the [reservedRegions] (window rects) that cross the strip's
 * x-range on its edge of a `widthPx / density` wide window.
 */
internal fun RaftAdaptivePaneEvent.toRaftSideColumnPosture(): RaftSideColumnPosture {
    val duoOuter = display == RaftAdaptiveDisplay.DuoOuter
    val duoInner = display == RaftAdaptiveDisplay.DuoInner
    val windowWidthPt = if (density > 0f) widthPx / density else 0f
    val side =
        if (!sideColumn) {
            null
        } else {
            when (stripEdge) {
                RaftAdaptiveSideColumn.Left -> RaftSideActionColumnSide.Left
                RaftAdaptiveSideColumn.Right -> RaftSideActionColumnSide.Right
                RaftAdaptiveSideColumn.None -> null
            }
        }
    if (side == null) {
        val (contentOcclusions, divisions, topOcclusionInset) =
            computeContentReservedRegions(reservedRegions, contentLeftPt = 0f, contentRightPt = windowWidthPt)
        return RaftSideColumnPosture(
            duoOuter = duoOuter,
            duoInner = duoInner,
            contentOcclusionRegions = contentOcclusions,
            divisionRegions = divisions,
            // Restrict top occlusion frame inset to Duo inner display so Dynamic Island `.occlusion`
            // reports on standard iPhones do not add an unintended top band.
            contentTopOcclusionInset = if (duoInner) topOcclusionInset else 0.dp,
        )
    }
    val widthPt = if (stripWidthPt.isFinite() && stripWidthPt > 0f) stripWidthPt else RaftSideActionColumnDefaults.Width.value
    val columnLeft = if (side == RaftSideActionColumnSide.Right) windowWidthPt - widthPt else 0f
    val columnRight = columnLeft + widthPt
    val contentLeft = if (side == RaftSideActionColumnSide.Left) widthPt else 0f
    val contentRight = if (side == RaftSideActionColumnSide.Right) windowWidthPt - widthPt else windowWidthPt
    val keepOut =
        reservedRegions
            .filter { it.isValid() && it.leftPt + it.widthPt > columnLeft && it.leftPt < columnRight }
            .sortedBy { it.topPt }
            .map { RaftSideColumnKeepOut(top = it.topPt.coerceAtLeast(0f).dp, bottom = (it.topPt + it.heightPt).dp) }
    val (contentOcclusions, divisions, topOcclusionInset) =
        computeContentReservedRegions(reservedRegions, contentLeftPt = contentLeft, contentRightPt = contentRight)
    return RaftSideColumnPosture(
        sideColumn = true,
        stripEdge = side,
        stripWidth = widthPt.dp,
        nativeTabBarHeight = (if (nativeTabBarHeightPt.isFinite()) nativeTabBarHeightPt.coerceAtLeast(0f) else 0f).dp,
        keepOut = keepOut,
        duoOuter = duoOuter,
        duoInner = duoInner,
        contentOcclusionRegions = contentOcclusions,
        divisionRegions = divisions,
        contentTopOcclusionInset = if (duoInner) topOcclusionInset else 0.dp,
    )
}

/** This window's side-column facts; [RaftSideColumnPosture.None] unless the page host provides them. */
internal val LocalRaftSideColumnPosture = staticCompositionLocalOf { RaftSideColumnPosture.None }

/**
 * The frame's top inset while the system keeps a side column (`--raft-frame-inset-top`): with the
 * camera in the column the window has no top band, and 12pt moves the first control of every
 * column's header out of the screen's rounded corner (Kirby, #proj-raft-ui 2026-11-01).
 */
internal val RaftSideColumnTopInset: Dp = 12.dp

/**
 * How much of a head's [topSafeArea] its own height takes in (#proj-mobile:#595): on a phone-sized
 * window beside the system's side column (iPhone Duo's outer screen), [RaftSideColumnTopInset]
 * stands in for the head's air above its content instead of adding to it, so the head keeps its
 * own total height (48pt on a short phone under 700pt, #proj-mobile:#596; 56pt otherwise) and its
 * first control still starts 12pt below the screen's top edge (artin: the 12 + 56 head read as a
 * blank band). 0 everywhere else; a wide window (the inner screen held sideways) keeps its heads
 * as they are, so the rail's header and the columns' heads stay on one seam.
 */
@Composable
internal fun raftHeadTopInsetOverlap(topSafeArea: Dp): Dp =
    if (LocalRaftSideColumnPosture.current.sideColumn && RaftTheme.scale != RaftScale.Wide) {
        minOf(topSafeArea.coerceAtLeast(0.dp), RaftSideColumnTopInset)
    } else {
        0.dp
    }

/** What the page shows in the side column: [primary] (Back) and its [actions]. */
@Immutable
internal data class RaftSideColumnControls(
    val primary: List<RaftSideAction> = emptyList(),
    val actions: List<RaftSideAction> = emptyList(),
)

/**
 * The column a [RaftSideColumnScaffold] draws, and the controls the page's headers give it. The
 * header composed last that is still on screen wins (a pushed pane over a list, the selected tab
 * over the kept-alive ones).
 */
@Stable
internal class RaftSideColumnHostState {
    internal class Entry {
        var controls by mutableStateOf(RaftSideColumnControls())
    }

    private val entries = mutableStateListOf<Entry>()

    /** Back for a page whose own header has none: the wide layout's history (the inner screen). */
    internal var fallbackBack by mutableStateOf<RaftSideAction?>(null)

    /**
     * Actions pinned directly under Back before the active pane's own page actions (e.g., the
     * sidebar collapse toggle on iPhone Duo inner landscape, Kirby #proj-mobile:7ac7017e).
     */
    internal var leadingActions by mutableStateOf<List<RaftSideAction>>(emptyList())

    /**
     * Lowest-priority shell actions appended after the active pane's own page actions (e.g., the
     * Home notification bell on iPhone Duo inner landscape when on Home).
     */
    internal var trailingActions by mutableStateOf<List<RaftSideAction>>(emptyList())

    val controls: RaftSideColumnControls
        get() {
            val latest = entries.lastOrNull()?.controls ?: RaftSideColumnControls()
            val back = fallbackBack
            val primary = if (latest.primary.isEmpty() && back != null) listOf(back) else latest.primary
            val actions =
                if (leadingActions.isEmpty() && trailingActions.isEmpty()) {
                    latest.actions
                } else {
                    leadingActions + latest.actions + trailingActions
                }
            return RaftSideColumnControls(primary = primary, actions = actions)
        }

    internal fun add(entry: Entry) {
        entries.remove(entry)
        entries.add(entry)
    }

    internal fun remove(entry: Entry) {
        entries.remove(entry)
    }
}

/** The enclosing [RaftSideColumnScaffold]'s column while the system keeps one; null otherwise. */
internal val LocalRaftSideColumnHost = staticCompositionLocalOf<RaftSideColumnHostState?> { null }

/**
 * A page root: with [posture] keeping a side column, the page ends at the column's inner edge and
 * the column ([RaftSideActionColumn]) shows what the page's headers hand it through
 * [raftSideColumnControls]. Otherwise it is [content] as it is, with nothing around it.
 */
@Composable
internal fun RaftSideColumnScaffold(
    posture: RaftSideColumnPosture,
    content: @Composable () -> Unit,
) {
    // One structure with and without the column: the posture arrives after the page's first
    // composition, and a different tree would remount the page (a file preview opened from the
    // composer then disposed its session and retired the just-picked image).
    val host = remember { RaftSideColumnHostState() }
    val column = posture.sideColumn
    val onRight = posture.stripEdge == RaftSideActionColumnSide.Right
    val left = if (column && !onRight) posture.stripWidth else 0.dp
    val right = if (column && onRight) posture.stripWidth else 0.dp
    val baseFrameInsets = LocalRaftFrameInsets.current
    val frameInsets =
        when {
            column ->
                RaftFrameInsets(
                    top = maxOf(RaftSideColumnTopInset, posture.contentTopOcclusionInset),
                    left = left,
                    right = right,
                )
            posture.contentTopOcclusionInset > baseFrameInsets.top ->
                baseFrameInsets.copy(top = posture.contentTopOcclusionInset)
            else -> baseFrameInsets
        }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                // Physical: the column is the hardware's, not the writing direction's.
                .absolutePadding(left = left, right = right)
                // The column is the system's safe area on its side: what the page pads for it, the
                // column already keeps (the rest of a wider safe area still pads).
                .consumeWindowInsets(rememberRaftStablePaddingValues(PaddingValues.Absolute(left = left, right = right))),
        ) {
            // The column is a frame inset (page-structure "Frame insets"): menus keep 8dp from it and
            // tooltips flip away from it. Physical, never mirrored. The camera sits inside the column's
            // own band, so the window has no top band: the frame keeps [RaftSideColumnTopInset]
            // (headers through raftTopSafeAreaPadding).
            CompositionLocalProvider(
                LocalRaftFrameInsets provides frameInsets,
                LocalRaftSideColumnPosture provides posture,
                LocalRaftSideColumnHost provides host.takeIf { column },
                content = content,
            )
        }
        if (!column) return@Box
        val controls = host.controls
        Box(
            Modifier
                .align(if (onRight) AbsoluteAlignment.TopRight else AbsoluteAlignment.TopLeft)
                .fillMaxHeight()
                // The column is transparent over the page's paper, not the frame.
                .background(RaftColor.Canvas),
        ) {
            RaftSideActionColumn(
                primary = controls.primary,
                actions = controls.actions,
                side = posture.stripEdge,
                width = posture.stripWidth,
                // On iPhone Duo pushed pages keep the system tab bar in the vertical strip, so
                // even pages with Back reserve the live native tab bar band when present.
                bottomReserved = posture.nativeTabBarHeight,
                keepOut = posture.keepOut,
            )
        }
    }
}

/**
 * Hands [back] (a pushed page) and [actions] to the enclosing side column, while this page is on
 * screen and [enabled]. True when the column shows them: the caller then draws neither Back nor
 * the icon buttons in its header. False (off Duo, or with no column) leaves the header as it is.
 */
@Composable
internal fun raftSideColumnControls(
    back: RaftSideAction?,
    actions: List<RaftSideAction> = emptyList(),
    enabled: Boolean = true,
): Boolean {
    val host = LocalRaftSideColumnHost.current
    if (host == null || !enabled || !LocalRaftPageActive.current) return false
    val entry = remember(host) { RaftSideColumnHostState.Entry() }
    val controls = RaftSideColumnControls(primary = listOfNotNull(back), actions = actions)
    SideEffect { entry.controls = controls }
    DisposableEffect(host, entry) {
        host.add(entry)
        onDispose { host.remove(entry) }
    }
    return true
}

/**
 * Gives the enclosing side column [back] for the pages that have no Back of their own (the wide
 * layout's detail pane, whose way back is the shell's history). True when the column shows it.
 */
@Composable
internal fun raftSideColumnFallbackBack(back: RaftSideAction): Boolean {
    val host = LocalRaftSideColumnHost.current ?: return false
    SideEffect { host.fallbackBack = back }
    DisposableEffect(host) { onDispose { host.fallbackBack = null } }
    return true
}

/**
 * Pins shell-level [actions] directly under Back in the enclosing side column (before the active
 * pane's own page actions), such as the wide sidebar collapse toggle on iPhone Duo inner landscape.
 */
@Composable
internal fun raftSideColumnLeadingActions(actions: List<RaftSideAction>): Boolean {
    val host = LocalRaftSideColumnHost.current ?: return false
    SideEffect { host.leadingActions = actions }
    DisposableEffect(host) { onDispose { host.leadingActions = emptyList() } }
    return true
}

/**
 * Appends shell-level [actions] after the active pane's own page actions in the enclosing side
 * column (e.g., Home's notification bell while Home is selected on iPhone Duo inner landscape).
 */
@Composable
internal fun raftSideColumnTrailingActions(actions: List<RaftSideAction>): Boolean {
    val host = LocalRaftSideColumnHost.current ?: return false
    SideEffect { host.trailingActions = actions }
    DisposableEffect(host) { onDispose { host.trailingActions = emptyList() } }
    return true
}

/** True inside a [RaftSideColumnScaffold] whose column is showing. */
@Composable
internal fun raftSideColumnActive(): Boolean = LocalRaftSideColumnHost.current != null

/** The SF Symbol of the column's Back when the iOS host draws the column (see [RaftSideAction.systemSymbol]). */
internal const val RaftSideColumnBackSystemSymbol = "chevron.backward"

/**
 * The column's Back (`arrow-left`, 44pt): first in the column, never in the ⋯. [systemSymbol]: see
 * [RaftSideAction.systemSymbol].
 */
@Composable
internal fun raftSideColumnBackAction(
    onBack: () -> Unit,
    enabled: Boolean = true,
    systemSymbol: String? = RaftSideColumnBackSystemSymbol,
): RaftSideAction =
    RaftSideAction(
        id = "back",
        label = stringResource(Res.string.common_back),
        onClick = onBack,
        enabled = enabled,
        keepVisible = true,
        systemSymbol = systemSymbol,
        iconName = RaftLucideIconName.ArrowLeft.wireName,
    ) { size -> RaftGlyphIcon(RaftGlyph.ArrowLeft, size = size) }

/**
 * A page action drawn with a Lucide icon in the column's ink; [systemSymbol] is the SF Symbol the
 * iOS host draws instead (see [RaftSideAction.systemSymbol]), by default the icon's.
 */
internal fun raftSideColumnLucideAction(
    id: String,
    label: String,
    icon: RaftLucideIconName,
    onClick: () -> Unit,
    enabled: Boolean = true,
    attention: Boolean = false,
    attentionDescription: String? = null,
    priority: Int = 0,
    systemSymbol: String? = icon.raftSideColumnSystemSymbol(),
): RaftSideAction =
    RaftSideAction(
        id = id,
        label = label,
        onClick = onClick,
        enabled = enabled,
        attention = attention,
        attentionDescription = attentionDescription,
        priority = priority,
        systemSymbol = systemSymbol,
        iconName = icon.wireName,
    ) { size -> RaftContentLucideIcon(icon, size = size) }

/**
 * The SF Symbol the iOS host draws for a column icon (see [RaftSideAction.systemSymbol]): every icon
 * a page puts in its column has one, so the system draws the whole column. Null for any other icon,
 * which keeps the column drawn by the page.
 */
internal fun RaftLucideIconName.raftSideColumnSystemSymbol(): String? =
    when (this) {
        RaftLucideIconName.Search -> "magnifyingglass"
        RaftLucideIconName.Users -> "person.2"
        RaftLucideIconName.Settings -> "gearshape"
        RaftLucideIconName.Bell, RaftLucideIconName.FollowThread -> "bell"
        RaftLucideIconName.UnfollowThread -> "bell.slash"
        RaftLucideIconName.List -> "list.bullet"
        RaftLucideIconName.ListTodo -> "checklist"
        RaftLucideIconName.Paperclip -> "paperclip"
        RaftLucideIconName.MapPin -> "mappin.and.ellipse"
        RaftLucideIconName.Maximize2 -> "arrow.up.left.and.arrow.down.right"
        RaftLucideIconName.Square -> "arrow.down.right.and.arrow.up.left"
        RaftLucideIconName.MessageSquareDot -> "message.badge"
        RaftLucideIconName.Trash2 -> "trash"
        RaftLucideIconName.PanelLeftClose, RaftLucideIconName.PanelLeftOpen -> "sidebar.left"
        else -> null
    }
