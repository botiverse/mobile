package build.raft.app.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.CHANNEL_SETTINGS_PAGE
import build.raft.app.LocalRaftArtifactColumnExpand
import build.raft.app.LocalRaftArtifactOpenInColumn
import build.raft.app.LocalRaftArtifactViewerColumnWidthDp
import build.raft.app.LocalRaftArtifactViewerInColumn
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.RaftBackHandler
import build.raft.app.RaftPaneGridColumns
import build.raft.app.base.BridgeModule
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.LocalRaftHost
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.pager.RaftPageRegistry
import build.raft.app.compat.pager.RaftPaneRole
import build.raft.app.nav.LocalRaftPaneContext
import build.raft.app.nav.RaftPaneContext
import build.raft.app.nav.RaftPanePlacement
import build.raft.app.nav.raftEffectivePaneContext
import build.raft.app.nav.raftPaneHeadChrome
import build.raft.app.get
import build.raft.app.resources.*
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.toKuiklyJson
import build.raft.designsystem.components.LocalRaftPaneGridColumnShown
import build.raft.designsystem.components.RaftPaneGridExpand
import build.raft.designsystem.components.raftPaneGridCellExpand
import build.raft.designsystem.focus.RaftFocusRegion
import build.raft.designsystem.focus.RaftFocusRegionHost
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * Wide-layout pane roles (plan option C, artin 2026-10-29): on the wide layout a page whose
 * registry role ([RaftPageRegistry.paneRole]) is not Window opens in a pane of the shell instead of
 * on the platform stack, which covers the whole window, rail included. Every page reaches its
 * host navigator through RouterModule.openPage, and a child page shares its parent's host, so the
 * shell wraps that navigator ([RaftPaneHost]) around the pages it hosts. Off the wide layout the
 * wrapper hands every call to the platform navigator without looking at roles.
 */

/** Where an `openPage` goes: the platform stack ([RaftPaneRole.Window]) or a shell pane. Roles are read only when [wide]. */
internal fun raftPaneRoute(
    wide: Boolean,
    pageName: String,
    roleOf: (String) -> RaftPaneRole = RaftPageRegistry::paneRole,
): RaftPaneRole = if (wide) roleOf(pageName) else RaftPaneRole.Window

/**
 * Where a page opened from inside the profile column goes: a conversation becomes the main detail
 * (web: the profile's Message closes the panel and navigates to the DM); the rest by [roleOf].
 */
internal fun raftProfileColumnRole(
    pageName: String,
    roleOf: (String) -> RaftPaneRole = RaftPageRegistry::paneRole,
): RaftPaneRole = if (pageName == THREAD_PAGE) RaftPaneRole.Detail else roleOf(pageName)

/** One page open in a shell pane; [id] keys its composition. */
internal data class RaftPaneEntry(val id: Long, val pageName: String, val pageData: JsonObject)

/** A profile column cell's own page stack ([RaftProfileColumnPanes]): the last entry shows, Back pops it. */
internal data class RaftPaneStack(val entries: List<RaftPaneEntry> = emptyList(), private val nextId: Long = 0) {
    val isOpen: Boolean get() = entries.isNotEmpty()

    /** A page opened from inside the cell: pushed on it. */
    fun push(pageName: String, pageData: JsonObject): RaftPaneStack =
        RaftPaneStack(entries + RaftPaneEntry(nextId, pageName, pageData), nextId + 1)

    /** A page opened from the conversation: the cell starts over with it (web: one section, one page). */
    fun replace(pageName: String, pageData: JsonObject): RaftPaneStack =
        RaftPaneStack(listOf(RaftPaneEntry(nextId, pageName, pageData)), nextId + 1)

    fun pop(): RaftPaneStack = copy(entries = entries.dropLast(1))

    /** Entry [id] closed itself (its `closePage`): it goes, with anything opened over it. */
    fun close(id: Long): RaftPaneStack = copy(entries = entries.takeWhile { it.id != id })

    fun cleared(): RaftPaneStack = copy(entries = emptyList())
}

/** What a wide Back (system Back, Esc, Cmd+[, the top bar's Back) does first. */
internal enum class RaftWideBackStep { PopArtifactColumn, PopProfileColumn, Existing }

/**
 * [shown] is whether the profile column is on screen (the same condition that declares it). Pages can sit in it
 * while it isn't, e.g. while the Tasks page's task column shows; Back must not spend a press closing it unseen.
 * [artifactShown]: the same for the Artifact column ([artifact]). Of the two, Back closes the one opened last
 * ([RaftArtifactColumnPane.isOnTopOf]) first.
 */
internal fun raftWideBackStep(
    column: RaftProfileColumnPanes,
    shown: Boolean,
    artifact: RaftArtifactColumnPane = RaftArtifactColumnPane(),
    artifactShown: Boolean = false,
): RaftWideBackStep {
    val profileOn = shown && column.isOpen
    val artifactOn = artifactShown && artifact.isOpen
    return when {
        artifactOn && (artifact.isOnTopOf(column) || !profileOn) -> RaftWideBackStep.PopArtifactColumn
        profileOn -> RaftWideBackStep.PopProfileColumn
        else -> RaftWideBackStep.Existing
    }
}

/**
 * The shell's wide Back: an open profile or Artifact column is the topmost thing, so Back closes it (the profile
 * column's last page) before stepping the history; on the Tasks page the task column shows the detail without the
 * columns, so while [overlayOpen] (that column open) Back is the column's (Tenny, #3953). [paneShown] and
 * [artifactShown] are what [RaftSupportingPaneShownReport] last reported for each.
 */
internal fun raftWideBackStep(
    column: RaftProfileColumnPanes,
    paneShown: Boolean,
    overlayOpen: Boolean,
    artifact: RaftArtifactColumnPane = RaftArtifactColumnPane(),
    artifactShown: Boolean = false,
): RaftWideBackStep =
    raftWideBackStep(column, shown = paneShown && !overlayOpen, artifact = artifact, artifactShown = artifactShown && !overlayOpen)

/**
 * Reports through [report] whether the profile column (the pages with the Supporting role) is [shown] beside this
 * detail pane. Only the pane that hosts it ([host]: the main detail, not the Tasks page column's copy) reports, so the
 * column's copy leaving the composition when the column closes does not reset it (Tenny, #3953).
 */
@Composable
internal fun RaftSupportingPaneShownReport(host: Boolean, shown: Boolean, report: (Boolean) -> Unit) {
    if (host) {
        DisposableEffect(shown) {
            report(shown)
            onDispose { report(false) }
        }
    }
}

/**
 * Which of a column's cells are on screen (plain memory): [set] reports whether any is, only when that changes, so
 * one cell leaving (the details closed under the profile) never reports the column gone while another still shows.
 */
internal class RaftShownCells {
    private val shown = mutableSetOf<String>()
    private var last: Boolean? = null

    fun set(key: String, on: Boolean, report: (Boolean) -> Unit) {
        if (on) shown += key else shown -= key
        val any = shown.isNotEmpty()
        if (any != last) {
            last = any
            report(any)
        }
    }
}

/**
 * PR #4666 review: a cell of a side column reports through [cells] whether it is on screen
 * ([LocalRaftPaneGridColumnShown]: false while its column is a row tab not shown), so the shell's history Back
 * (Cmd+[, the top bar: [raftWideBackStep]) and the cell's own Back (Esc, system Back) agree on what is shown. Only the
 * pane that hosts the columns reports ([host]); leaving the composition, the cell is not shown any more.
 */
@Composable
internal fun RaftColumnCellShownReport(host: Boolean, key: String, cells: RaftShownCells, report: (Boolean) -> Unit) {
    if (!host) return
    val shown = LocalRaftPaneGridColumnShown.current
    val currentReport by rememberUpdatedState(report)
    SideEffect { cells.set(key, shown) { currentReport(it) } }
    DisposableEffect(cells, key) { onDispose { cells.set(key, false) { currentReport(it) } } }
}

/**
 * The host navigator for pages the shell hosts: [openInPane] takes the pages [raftPaneRoute] sends
 * to a pane, [platform] the rest with the same arguments; [close] is this page's `closePage`.
 */
internal class RaftPaneNavigator(
    private val platform: RaftCmpNavigator,
    private val wide: () -> Boolean,
    private val openInPane: (RaftPaneRole, String, JsonObject) -> Unit,
    private val close: () -> Unit = platform::closePage,
    private val roleOf: (String) -> RaftPaneRole = RaftPageRegistry::paneRole,
) : RaftCmpNavigator {
    override fun openPage(pageName: String, pageData: JsonObject) {
        when (val role = raftPaneRoute(wide(), pageName, roleOf)) {
            RaftPaneRole.Window -> platform.openPage(pageName, pageData)
            else -> openInPane(role, pageName, pageData)
        }
    }

    override fun closePage() = close()

    override fun topPage() = platform.topPage()
}

/**
 * The bridge wire for a page in a pane: the bridge's own `closePage` (BridgeModule.closePage, which
 * the member profile's Back uses) closes the pane page through [close], not the window under it.
 * Every other call goes to [platform] unchanged.
 */
internal class RaftPaneBridgeTransport(
    private val platform: HostBridgeTransport,
    private val close: () -> Unit,
) : HostBridgeTransport {
    override fun call(method: String, paramsJson: String, callback: ((String?) -> Unit)?) {
        if (method == BridgeModule.CLOSE_PAGE) close() else platform.call(method, paramsJson, callback)
    }

    override fun callSync(method: String, paramsJson: String): String? = platform.callSync(method, paramsJson)
}

/**
 * Gives [content]'s pages a [RaftPaneNavigator] over the current host's navigator; the rest of
 * the host (events, capabilities) is shared. [close] null: `closePage` stays the platform's;
 * otherwise both the navigator's and the bridge's `closePage` call it.
 */
@Composable
internal fun RaftPaneHost(
    wide: Boolean,
    openInPane: (RaftPaneRole, String, JsonObject) -> Unit,
    close: (() -> Unit)? = null,
    roleOf: (String) -> RaftPaneRole = RaftPageRegistry::paneRole,
    content: @Composable () -> Unit,
) {
    val parent = LocalRaftHost.current
    val currentWide by rememberUpdatedState(wide)
    val currentOpenInPane by rememberUpdatedState(openInPane)
    val currentClose by rememberUpdatedState(close)
    val ownClose = close != null
    val host =
        remember(parent, ownClose) {
            val closePage = { currentClose?.invoke() ?: parent.navigator.closePage() }
            RaftCmpHost(
                capabilities = parent.capabilities,
                navigator =
                    RaftPaneNavigator(
                        platform = parent.navigator,
                        wide = { currentWide },
                        openInPane = { role, name, data -> currentOpenInPane(role, name, data) },
                        close = closePage,
                        roleOf = roleOf,
                    ),
                bridgeTransport =
                    parent.bridgeTransport?.let { transport ->
                        if (ownClose) RaftPaneBridgeTransport(transport, closePage) else transport
                    },
                events = parent.events,
                childPageLoads = parent.childPageLoads,
            )
        }
    CompositionLocalProvider(LocalRaftHost provides host, content = content)
}

/*
 * Close and Back in a wide side pane (web docs/frontend/layout-memory.md "Close and Back"; PanelHeader
 * `backButtonVisibility`, ThreadPanelHeader, ChannelSideCard): the reply thread's column, a profile column cell and
 * the Artifact column are each a pane beside the conversation. × (and Esc) closes its own pane and stays on the page:
 * the conversation beside it stays, nothing steps back to another page. ‹ is there only while the pane itself has a
 * step to go back to (a page pushed inside it) and goes back that one step; otherwise the head shows × only. System
 * Back, Esc and Cmd+[ keep [raftWideBackStep]'s order (the pane opened last first, then its top page).
 */

/**
 * A page in a wide side pane, as the pane hosts it: [depth] is its place in the pane's own stack (1: the pane's first
 * page, with nothing under it; while it is the top page, the stack's size), [close] closes the whole pane and only it.
 */
@Stable
internal class RaftSidePanePage(val depth: Int, val close: () -> Unit)

/** The side pane a page is in ([RaftSidePanePage]); null outside one (a page of its own, the conversation). */
internal val LocalRaftSidePanePage = compositionLocalOf<RaftSidePanePage?> { null }

/**
 * Unified provider for legacy [LocalRaftSidePanePage] and [LocalRaftPaneContext] (#proj-mobile:#774 PR 2.5).
 *
 * Providing both locals together guarantees that a side pane nested inside an outer
 * [LocalRaftPaneContext] (such as a wide-shell [RaftPanePlacement.DetailSubStack]) overrides
 * [LocalRaftPaneContext] with [RaftPanePlacement.Supporting] instead of letting the outer context
 * hide inner `×` or `‹` buttons. When [sidePane] is null (for example, a covering Artifact viewer
 * over a folded results list), both locals reset cleanly to [RaftPanePlacement.FullWindow] so
 * neither an outer `DetailSubStack` nor an outer `Supporting` context leaks into the covering page.
 */
@Composable
internal fun ProvideRaftSidePanePage(
    sidePane: RaftSidePanePage?,
    onNavigateBack: (() -> Unit)? = null,
    topBarCleared: Boolean = LocalRaftPaneContext.current.topBarCleared,
    content: @Composable () -> Unit,
) {
    val paneContext =
        remember(sidePane, onNavigateBack, topBarCleared) {
            if (sidePane != null) {
                RaftPaneContext(
                    placement = RaftPanePlacement.Supporting,
                    depth = sidePane.depth,
                    topBarCleared = topBarCleared,
                    onNavigateBack = onNavigateBack,
                    onClosePane = sidePane.close,
                )
            } else if (topBarCleared || onNavigateBack != null) {
                RaftPaneContext(
                    placement = RaftPanePlacement.FullWindow,
                    depth = 1,
                    topBarCleared = topBarCleared,
                    onNavigateBack = onNavigateBack,
                    onClosePane = null,
                )
            } else {
                RaftPaneContext.Default
            }
        }
    CompositionLocalProvider(
        LocalRaftSidePanePage provides sidePane,
        LocalRaftPaneContext provides paneContext,
        content = content,
    )
}

/** A button of a side pane's head: Back (‹) at its start, Close (×) at its end. */
internal enum class RaftSidePaneHeadButton { Back, Close }

/**
 * What the head of a side pane's page at [depth] shows: Close always, which closes the pane; Back only over a page of
 * the pane's own stack ([depth] > 1, `RaftPaneStack.entries.size > 1` for its top page), which goes back one page in
 * the pane. Backed by [raftPaneHeadChrome] so supporting-pane chrome rules have a single source of truth.
 */
internal fun raftSidePaneHeadButtons(depth: Int): Set<RaftSidePaneHeadButton> {
    val chrome = raftPaneHeadChrome(RaftPanePlacement.Supporting, depth)
    return buildSet {
        if (chrome.showBack) add(RaftSidePaneHeadButton.Back)
        if (chrome.showClose) add(RaftSidePaneHeadButton.Close)
    }
}

/** Whether a head here leads with Back, derived from [raftEffectivePaneContext]. */
@Composable
@ReadOnlyComposable
internal fun raftSidePaneShowsBack(): Boolean = raftEffectivePaneContext().headChrome().showBack

/**
 * Whether a head with [onBack] (a way out of its page) ends in its pane's Close ([RaftSidePaneCloseButton]):
 * true in a closable pane ([RaftPanePlacement.Supporting] or [RaftPanePlacement.DialogLightbox]) when
 * [raftEffectivePaneContext] provides a close action; always false for [RaftPanePlacement.FullWindow]
 * and [RaftPanePlacement.DetailSubStack].
 */
@Composable
@ReadOnlyComposable
internal fun raftSidePaneHeadCloses(onBack: (() -> Unit)?): Boolean =
    onBack != null && raftEffectivePaneContext().resolveCloseAction() != null

/**
 * Where an agent's profile page in the profile column reports the tab it shows (MembersDetailContent), so the beside
 * memory remembers it with the profile (AppShellBesideMemoryEffects.kt); null everywhere else.
 */
internal val LocalRaftProfileAgentTabReport = compositionLocalOf<((String) -> Unit)?> { null }

/*
 * The profile column (#189 step 3; web channelSideLayout's `[profile, context, details]` column, 400 wide, at least
 * 320): on the wide layout the pages with the Supporting role (a member's profile, the channel details and the
 * details' member list) open in a column of the pane grid's row, right of every other column, as the web's default
 * layout has it. The row plan gives it room as it gives every column: short of room all columns give way, then clip,
 * then the rightmost become tabs. The thread stays where the plan puts it (it no longer steps aside).
 *
 * The column stacks two cells, each a page stack of its own: the profile on top, the details under it (web: the
 * details follow the profile). A member picked in the details' member list shows their profile above the list.
 */

/** The profile column's cells, top to bottom; [id] keys the cell's fold and the stack's split. */
internal enum class RaftProfileColumnCell(val id: String) {
    Profile("profile"),
    Details("details"),
}

/** The cell a page with the Supporting role opens in: a member's profile in the profile, the rest (the channel details, their member list) in the details. */
internal fun raftProfileColumnCellOf(pageName: String): RaftProfileColumnCell =
    if (pageName == MEMBER_DETAIL_PAGE) RaftProfileColumnCell.Profile else RaftProfileColumnCell.Details

/**
 * The profile column's pages: each cell's own stack, and the cell opened into [last] (Back closes a page there
 * first). Values only, compared by value.
 */
@Immutable
internal data class RaftProfileColumnPanes(
    val profile: RaftPaneStack = RaftPaneStack(),
    val details: RaftPaneStack = RaftPaneStack(),
    val last: RaftProfileColumnCell? = null,
) {
    val isOpen: Boolean get() = profile.isOpen || details.isOpen

    /** The cells with a page, top to bottom: the column's cells. None: no column. */
    val cells: List<RaftProfileColumnCell> get() = RaftProfileColumnCell.entries.filter { stack(it).isOpen }

    /**
     * Every page in it, in the order they reopen in on the platform stack when the window narrows: the cell opened
     * into last on top, so Back goes through them as it did in the column.
     */
    val pages: List<RaftPaneEntry>
        get() = if (backCell == RaftProfileColumnCell.Details) profile.entries + details.entries else details.entries + profile.entries

    /** Each page by its cell and id: unique for the column's life (ids are never reused within a cell). */
    val pageKeys: Set<String> get() = pagesWithKeys.map { it.first }.toSet()

    /** [pages], in their order, each with its key ([pageKeys]). */
    val pagesWithKeys: List<Pair<String, RaftPaneEntry>>
        get() {
            val profileKeyed = profile.entries.map { "profile:${it.id}" to it }
            val detailsKeyed = details.entries.map { "details:${it.id}" to it }
            return if (backCell == RaftProfileColumnCell.Details) profileKeyed + detailsKeyed else detailsKeyed + profileKeyed
        }

    /** Whether this has a page [before] hadn't (one opened, not one closed): the column must show (it restores an expanded row). */
    fun openedSince(before: RaftProfileColumnPanes): Boolean =
        RaftProfileColumnCell.entries.any { cell ->
            val had = before.stack(cell).entries.map { it.id }.toSet()
            stack(cell).entries.any { it.id !in had }
        }

    /** The cell Back closes a page of: the one opened into last, else the other one open; null when none is. */
    val backCell: RaftProfileColumnCell? get() = last?.takeIf { stack(it).isOpen } ?: cells.lastOrNull()

    fun stack(cell: RaftProfileColumnCell): RaftPaneStack =
        when (cell) {
            RaftProfileColumnCell.Profile -> profile
            RaftProfileColumnCell.Details -> details
        }

    private fun withStack(cell: RaftProfileColumnCell, stack: RaftPaneStack): RaftProfileColumnPanes =
        when (cell) {
            RaftProfileColumnCell.Profile -> copy(profile = stack)
            RaftProfileColumnCell.Details -> copy(details = stack)
        }

    /** [last] kept while its cell is open, else the other open cell's. */
    private fun settled(): RaftProfileColumnPanes = copy(last = backCell)

    /** A page opened from the conversation (or anything else outside the column): its cell starts over with it; the other cell stays. */
    fun open(pageName: String, pageData: JsonObject): RaftProfileColumnPanes {
        val cell = raftProfileColumnCellOf(pageName)
        return withStack(cell, stack(cell).replace(pageName, pageData)).copy(last = cell)
    }

    /**
     * A page opened from a page in cell [from]: pushed there when it belongs there (the details' member list), else
     * its own cell starts over with it (a member picked in the member list: their profile, above the list).
     */
    fun openFrom(from: RaftProfileColumnCell, pageName: String, pageData: JsonObject): RaftProfileColumnPanes {
        val cell = raftProfileColumnCellOf(pageName)
        val next = if (cell == from) stack(cell).push(pageName, pageData) else stack(cell).replace(pageName, pageData)
        return withStack(cell, next).copy(last = cell)
    }

    /** Entry [id] of [cell] closed itself (its Close or `closePage`): it goes, with anything opened over it. */
    fun close(cell: RaftProfileColumnCell, id: Long): RaftProfileColumnPanes = withStack(cell, stack(cell).close(id)).settled()

    /** [cell] closes as a whole (the conversation's Settings toggle for the details). */
    fun closeCell(cell: RaftProfileColumnCell): RaftProfileColumnPanes = withStack(cell, stack(cell).cleared()).settled()

    /** Back: the top page of [backCell] goes. */
    fun back(): RaftProfileColumnPanes {
        val cell = backCell ?: return this
        return withStack(cell, stack(cell).pop()).settled()
    }

    fun cleared(): RaftProfileColumnPanes = RaftProfileColumnPanes(profile.cleared(), details.cleared(), last = null)
}

/**
 * What the profile column shows, for the conversation beside it: [details] is the details cell's first page while
 * the column is shown (null otherwise), [closeDetails] closes that cell. The conversation's Settings toggle (and its
 * name) read it: pressed while its details are open; pressed again, it closes them, as Tasks and Files do.
 */
internal class RaftProfileColumnState(val details: RaftPaneEntry?, val closeDetails: () -> Unit)

/** The profile column beside this conversation; none outside the wide shell. */
internal val LocalRaftProfileColumn = compositionLocalOf { RaftProfileColumnState(details = null, closeDetails = {}) }

/** Whether the column shows the details of channel [channelId] (pages pushed over them included). */
internal fun RaftProfileColumnState.showsChannelDetails(channelId: String?): Boolean {
    val entry = details ?: return false
    if (channelId.isNullOrBlank() || entry.pageName != CHANNEL_SETTINGS_PAGE) return false
    return (entry.pageData["channelId"] as? JsonPrimitive)?.contentOrNull == channelId
}

/**
 * The profile column of the pane grid for [cells] (top to bottom, [RaftProfileColumnPanes.cells]), each drawn by
 * [content]; null with no cell. It stands last in the row ([RaftPaneGridColumn.trailing]); its tab and seam are
 * named by its cells (web RowTabs: "Profile · Details"). [content] is composed where the grid draws the column; the
 * grid draws the latest one handed up, so it may capture what it shows.
 */
@Composable
internal fun raftProfileColumn(
    cells: List<RaftProfileColumnCell>,
    content: @Composable (RaftProfileColumnCell) -> Unit,
): RaftPaneGridColumn? {
    val profileLabel = stringResource(Res.string.member_label_profile)
    val detailsLabel = stringResource(Res.string.channel_details_title)
    val tabLabel =
        cells.joinToString(" · ") { cell ->
            when (cell) {
                RaftProfileColumnCell.Profile -> profileLabel
                RaftProfileColumnCell.Details -> detailsLabel
            }
        }
    val resizeLabel = stringResource(Res.string.thread_side_card_resize_column, tabLabel)
    if (cells.isEmpty()) return null
    return RaftPaneGridColumn(
        bounds = RaftPaneGridColumns.Profile,
        resizeLabel = resizeLabel,
        cells = cells.map { cell -> RaftPaneGridCell(id = cell.id) { content(cell) } },
        tabLabel = tabLabel,
        trailing = true,
        // Profile / Details headers render row tabs inline (web PanelHeader), keeping one headHeight bar aligned with the row.
        headCarriesTabs = true,
    )
}

/**
 * One cell of the profile column: [cell]'s pages in [panes], each a child page whose `openPage` opens in the column
 * ([RaftProfileColumnPanes.openFrom], a page with a role) and whose `closePage` closes it. A conversation opened here
 * goes to [openDetail] (the main detail; false: it could not, and the page opens on the platform stack); other pages
 * without a role open on the platform stack. Pages under the top stay composed and inactive, so going back finds
 * them as they were. Back closes the last page opened in the column first ([RaftProfileColumnPanes.backCell]: only
 * that cell's handler is on), and only while the column is on screen ([LocalRaftPaneGridColumnShown]: not while it is
 * a row tab not shown, where its pages are inactive too); handlers inside the page (a
 * dialog) are composed after it and win. [panes] is read when it is needed, so two Backs in a row each act on the
 * pages as they are, not as they were drawn. [page] draws an entry: the page itself ([RaftChildPage]); a test's
 * fixture.
 *
 * The cell is a side pane ([LocalRaftSidePanePage]): each page's head ends in Close, which closes this cell only (the
 * other cell and the conversation stay), and a page pushed in the cell also leads with Back, which closes it and
 * shows the one under it ([raftSidePaneHeadButtons]).
 */
@Composable
internal fun RaftProfileColumnCellStack(
    cell: RaftProfileColumnCell,
    panes: () -> RaftProfileColumnPanes,
    active: Boolean,
    onChange: (RaftProfileColumnPanes) -> Unit,
    openDetail: (String, JsonObject) -> Boolean = { _, _ -> false },
    /** An Artifact opened from the cell: the Artifact column where there is one, else the platform stack. */
    openArtifact: ((String, JsonObject) -> Unit)? = null,
    /** Whether Back is the column's at all: not while an Artifact column opened after it is shown (it closes first). */
    backOn: () -> Boolean = { true },
    /** The tab an agent's profile page of the profile cell shows, by its entry id ([LocalRaftProfileAgentTabReport]). */
    onAgentTab: ((Long, String) -> Unit)? = null,
    page: @Composable (entry: RaftPaneEntry, active: Boolean) -> Unit = { entry, pageActive ->
        val pageData = remember(entry) { entry.pageData.toKuiklyJson() }
        RaftChildPage(pageName = entry.pageName, pageData = pageData, modifier = Modifier.fillMaxSize(), active = pageActive)
    },
) {
    val currentPanes by rememberUpdatedState(panes)
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOpenDetail by rememberUpdatedState(openDetail)
    val currentOpenArtifact by rememberUpdatedState(openArtifact)
    val currentOnAgentTab by rememberUpdatedState(onAgentTab)
    val reportsAgentTab = cell == RaftProfileColumnCell.Profile && onAgentTab != null
    val platform = LocalRaftHost.current.navigator
    val shown = LocalRaftPaneGridColumnShown.current
    val now = panes()
    RaftBackHandler(enabled = active && shown && now.backCell == cell && backOn(), label = "wide_profile_column", blocksBackSwipe = false) {
        currentOnChange(currentPanes().back())
    }
    val stack = now.stack(cell)
    val top = stack.entries.lastOrNull()
    Box(Modifier.fillMaxSize()) {
        stack.entries.forEachIndexed { index, entry ->
            key(entry.id) {
                val agentTabReport: (String) -> Unit = remember { { tab -> currentOnAgentTab?.invoke(entry.id, tab) } }
                // An entry keeps its place in the stack for its life (pages are only pushed on and closed off the top).
                val sidePane = remember(cell, index) { RaftSidePanePage(depth = index + 1) { currentOnChange(currentPanes().closeCell(cell)) } }
                val popEntry: () -> Unit = remember(cell, entry.id) { { currentOnChange(currentPanes().close(cell, entry.id)) } }
                RaftPaneHost(
                    wide = true,
                    openInPane = { role, name, data ->
                        when (role) {
                            RaftPaneRole.Detail -> if (!currentOpenDetail(name, data)) platform.openPage(name, data)
                            RaftPaneRole.Artifact -> currentOpenArtifact?.invoke(name, data) ?: platform.openPage(name, data)
                            else -> currentOnChange(currentPanes().openFrom(cell, name, data))
                        }
                    },
                    close = popEntry,
                    roleOf = ::raftProfileColumnRole,
                ) {
                    ProvideRaftSidePanePage(
                        sidePane = sidePane,
                        onNavigateBack = popEntry,
                    ) {
                        CompositionLocalProvider(
                            LocalRaftProfileAgentTabReport provides agentTabReport.takeIf { reportsAgentTab },
                        ) {
                            page(entry, active && shown && entry == top)
                        }
                    }
                }
            }
        }
    }
}

/*
 * The Artifact column (#189 step 4; web F41, ChannelSideArea's `artifact` section): on the wide layout the Artifact
 * viewer (RAFT_ARTIFACT_VIEWER_PAGE, role [RaftPaneRole.Artifact]) opened from the conversation, its thread or a
 * column beside them opens in a column of the row, 480 wide and at least 480, where the side layout puts it (by
 * default right of Tasks / Files, left of the profile column), instead of a page over the whole window. One Artifact
 * at a time: opening another replaces it. It belongs to the conversation it was opened from: picking another one
 * closes it; narrowing out of the wide layout reopens it as the page it is on a phone.
 */

/** The Artifact column's one cell; its id is the side layout's section ([RaftChannelSideSection.Artifact]). */
internal const val RAFT_ARTIFACT_COLUMN_CELL = "artifact"

/**
 * The Artifact column's page: the viewer open in it ([entry]; null: none), and the profile column's pages that were
 * open when it opened ([below], [RaftProfileColumnPanes.pageKeys]). Back goes in the order things were opened across
 * both columns: a profile page opened after the Artifact closes before it, one opened before it closes after it
 * (P1, then the Artifact, then P2: Back closes P2, the Artifact, P1). Values only, compared by value.
 */
@Immutable
internal data class RaftArtifactColumnPane(
    val entry: RaftPaneEntry? = null,
    val below: Set<String> = emptySet(),
    private val nextId: Long = 0,
) {
    val isOpen: Boolean get() = entry != null

    /**
     * [pageName] opened with [profile] the profile column's pages: it replaces the one open (web: one Artifact at a
     * time) and stands above those pages.
     */
    fun open(pageName: String, pageData: JsonObject, profile: RaftProfileColumnPanes = RaftProfileColumnPanes()): RaftArtifactColumnPane =
        RaftArtifactColumnPane(RaftPaneEntry(nextId, pageName, pageData), below = profile.pageKeys, nextId = nextId + 1)

    /** Whether it is above every page of [profile] (none was opened after it): Back closes it before them. */
    fun isOnTopOf(profile: RaftProfileColumnPanes): Boolean = below.containsAll(profile.pageKeys)

    /** Entry [id] closed itself (its Close, its `closePage`); a page already replaced changes nothing. */
    fun close(id: Long): RaftArtifactColumnPane = if (entry?.id == id) cleared() else this

    fun cleared(): RaftArtifactColumnPane = if (entry == null && below.isEmpty()) this else copy(entry = null, below = emptySet())
}

/**
 * The Artifact column of the pane grid, its one cell drawn by [content]. It trails, after the conversation's Tasks /
 * Files and before the profile column (declared after it), as the web's default layout has it; the side layout
 * ([LocalRaftChannelSideLayoutStore]) places it. [content] is composed where the grid draws the column.
 */
@Composable
internal fun raftArtifactColumn(content: @Composable () -> Unit): RaftPaneGridColumn {
    val title = stringResource(Res.string.artifacts_column_title)
    val resizeLabel = stringResource(Res.string.thread_side_card_resize_column, title)
    return RaftPaneGridColumn(
        bounds = RaftPaneGridColumns.Artifact,
        resizeLabel = resizeLabel,
        cells = listOf(RaftPaneGridCell(id = RAFT_ARTIFACT_COLUMN_CELL) { content() }),
        tabLabel = title,
        trailing = true,
        // Keep headCarriesTabs = false: once loaded, the embedded WebView draws the toolbar
        // (hostToolbar=1, hostHead) and cannot host native Compose row tabs. Both loading and
        // loaded therefore share one layout beneath the headHeight-tall RaftPaneGridTabStrip so
        // the column's first horizontal hairline stays aligned with every adjacent column head.
        headCarriesTabs = false,
    )
}

/**
 * The Artifact column's cell: the viewer in [pane] as a child page whose `closePage` closes the column and whose
 * `openPage` opens another Artifact in its place, a page with the Supporting role in the profile column
 * ([openSupporting]) and any other page on the platform stack. It is a side pane of one page ([LocalRaftSidePanePage]:
 * another Artifact replaces it, nothing is pushed), so its head ends in Close, which closes the column, and has no
 * Back ([raftSidePaneHeadButtons]). Back closes it
 * while it is on screen ([LocalRaftPaneGridColumnShown]: not a row tab not shown) and
 * [backOn] (the profile column did not open a page after it); the viewer's own Back is off in a column
 * ([LocalRaftArtifactViewerInColumn]), so it is this one. [pane] is read when it is needed.
 */
@Composable
internal fun RaftArtifactColumnCell(
    pane: () -> RaftArtifactColumnPane,
    active: Boolean,
    backOn: () -> Boolean,
    onChange: (RaftArtifactColumnPane) -> Unit,
    /** Another Artifact opened from the viewer: in its place, above the profile column's pages as they are now. */
    openArtifact: (String, JsonObject) -> Unit,
    openSupporting: (String, JsonObject) -> Unit,
    /** When true (folded results list, slock#19288), the viewer leads with Back instead of trailing Close. */
    covering: Boolean = false,
    /** Token identifying this cell in [LocalRaftArtifactFullscreen]; defaults to a remembered per-cell token. */
    fullscreenOwner: Any = remember { Any() },
    /** Called when entering in-window full screen (e.g. to clear any active row-level expand first). */
    onEnterFullscreen: (() -> Unit)? = null,
    page: @Composable (entry: RaftPaneEntry, active: Boolean) -> Unit,
) {
    val currentPane by rememberUpdatedState(pane)
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOpenArtifact by rememberUpdatedState(openArtifact)
    val currentOpenSupporting by rememberUpdatedState(openSupporting)
    val currentOnEnterFullscreen by rememberUpdatedState(onEnterFullscreen)
    val platform = LocalRaftHost.current.navigator
    val shown = LocalRaftPaneGridColumnShown.current
    // In-window full screen inside the shell (Chat, Activity, Artifacts); falls back to the row's
    // Expand (#proj-mobile:#636, rule 5) in isolated pane-grid fixtures without a shell.
    val fullscreen = LocalRaftArtifactFullscreen.current
    val columnExpand = raftPaneGridCellExpand(RAFT_ARTIFACT_COLUMN_CELL)
    val entry = pane().entry
    val isFullscreen = entry != null && active && fullscreen?.isOwner(fullscreenOwner) == true
    DisposableEffect(fullscreen, fullscreenOwner) {
        onDispose { fullscreen?.exitIf(fullscreenOwner) }
    }
    LaunchedEffect(fullscreen, fullscreenOwner, active, entry != null) {
        if (!active || entry == null) fullscreen?.exitIf(fullscreenOwner)
    }
    RaftBackHandler(enabled = entry != null && active && shown && backOn() && !isFullscreen, label = "wide_artifact_column", blocksBackSwipe = false) {
        fullscreen?.exitIf(fullscreenOwner)
        currentOnChange(currentPane().cleared())
    }
    RaftBackHandler(enabled = isFullscreen, label = "wide_artifact_fullscreen", blocksBackSwipe = false) {
        fullscreen?.exitIf(fullscreenOwner)
    }
    if (entry == null) return
    val expandControl =
        if (fullscreen != null) {
            RaftArtifactExpandControl(
                shown = true,
                pressed = isFullscreen,
                onToggle = {
                    if (fullscreen.toggle(fullscreenOwner)) currentOnEnterFullscreen?.invoke()
                },
            )
        } else {
            columnExpand?.toArtifactExpandControl()
        }
    key(entry.id) {
        val currentFullscreen by rememberUpdatedState(fullscreen)
        val currentFullscreenOwner by rememberUpdatedState(fullscreenOwner)
        val closeEntry: (Long) -> Unit = { id ->
            currentFullscreen?.exitIf(currentFullscreenOwner)
            currentOnChange(currentPane().close(id))
        }
        val closeThisEntry: () -> Unit = remember(entry.id) { { closeEntry(entry.id) } }
        val sidePane = remember(closeThisEntry) { RaftSidePanePage(depth = 1, close = closeThisEntry) }
        RaftPaneHost(
            wide = true,
            openInPane = { role, name, data ->
                when (role) {
                    RaftPaneRole.Artifact -> currentOpenArtifact(name, data)
                    RaftPaneRole.Supporting -> {
                        currentFullscreen?.exitIf(currentFullscreenOwner)
                        currentOpenSupporting(name, data)
                    }
                    else -> platform.openPage(name, data)
                }
            },
            close = closeThisEntry,
        ) {
            // The page lays out at the column's width (its content keeps 480 and clips), which decides Desktop Mode.
            BoxWithConstraints(Modifier.fillMaxSize().testTag(RAFT_ARTIFACT_COLUMN_PAGE_TEST_TAG)) {
                ProvideRaftSidePanePage(
                    sidePane = if (covering) null else sidePane,
                    onNavigateBack = if (covering) closeThisEntry else null,
                ) {
                    CompositionLocalProvider(
                        LocalRaftArtifactViewerInColumn provides true,
                        LocalRaftArtifactViewerColumnWidthDp provides maxWidth.value,
                        LocalRaftArtifactColumnExpand provides expandControl,
                    ) {
                        page(entry, active && shown)
                    }
                }
            }
        }
    }
}

/** Test tag of the page in the Artifact column. */
internal const val RAFT_ARTIFACT_COLUMN_PAGE_TEST_TAG = "raftArtifactColumnPage"

/**
 * The wide workspace detail's row (SettingsHomePage `adaptiveDetailPane`; composed as is by RaftProfileColumnUiTest):
 * the conversation ([main]) as the grid's main pane, the side thread's column ([sideThreadColumn]) and the profile
 * column, under the conversation's host, which opens the pages with the Supporting role in the column where [wide]
 * (else on the platform stack as before), with the column's state for the conversation's Settings toggle
 * ([LocalRaftProfileColumn]). [columnOpen]: the column may show here and has pages (the shell's `profileColumnOpen`);
 * only the selected tab's pane ([tabSelected]) declares it, as the side thread. [reportHost] / [onShown]: see
 * [RaftSupportingPaneShownReport].
 *
 * Expand (#189 rule 5, [expand]: the shell's; it replaced the thread's Focus mode, step 5): the region expanded fills
 * the row, every other column at 160 and clipped, still in sight. A page opened in the columns while a region is
 * expanded restores the row so that it shows (web rowLayout `useRowPlan`: a region opening into an expanded row calls
 * `restoreRowExpand`), and Back restores it before anything closes (web: Escape, before the panels' own).
 *
 * Each column's cells report whether they are on screen ([RaftColumnCellShownReport], [LocalRaftPaneGridColumnShown]:
 * not while a row tab not shown), so the shell's history Back (Cmd+[, the top bar) skips a column out of sight as the
 * column's own Back (Esc, system Back) does (PR #4666 review).
 *
 * [panes] is read where it is needed (the shell's state), so two Backs in a row each act on the pages as they are.
 *
 * The Artifact column (#189 step 4): an Artifact opened under the conversation's host (its messages, the thread, a
 * column beside them) opens in it where [wide] ([RaftPaneRole.Artifact]); [artifact] is its page, [artifactOpen]
 * whether it may show here and has one (as [columnOpen]), [onArtifactShown] reports it as [onShown] does. Like the
 * profile column it restores an expanded row when it opens. Back closes whichever of the two columns opened last
 * first.
 */
@Composable
internal fun RaftWorkspaceDetailGrid(
    modifier: Modifier,
    wide: Boolean,
    panes: () -> RaftProfileColumnPanes,
    onPanesChange: (RaftProfileColumnPanes) -> Unit,
    columnOpen: Boolean,
    tabSelected: Boolean,
    active: Boolean,
    sideThreadColumn: RaftPaneGridColumn?,
    reportHost: Boolean,
    onShown: (Boolean) -> Unit,
    openDetail: (String, JsonObject) -> Boolean = { _, _ -> false },
    artifact: () -> RaftArtifactColumnPane = { RaftArtifactColumnPane() },
    onArtifactChange: (RaftArtifactColumnPane) -> Unit = {},
    artifactOpen: Boolean = false,
    onArtifactShown: (Boolean) -> Unit = {},
    page: @Composable (entry: RaftPaneEntry, active: Boolean) -> Unit = { entry, pageActive ->
        val pageData = remember(entry) { entry.pageData.toKuiklyJson() }
        RaftChildPage(pageName = entry.pageName, pageData = pageData, modifier = Modifier.fillMaxSize(), active = pageActive)
    },
    /** The row's Expand (#189 rule 5): the shell's ([RaftWideSideColumns.expand]). */
    expand: RaftPaneGridExpand = remember { RaftPaneGridExpand() },
    /** The tab an agent's profile in the profile column shows, by its entry id ([RaftWideSideColumns.reportAgentTab]). */
    onAgentTab: ((Long, String) -> Unit)? = null,
    main: @Composable () -> Unit,
) {
    // Rule 5: Back restores an expanded row first (web: Escape, before the panels' own). Composed when it turns on, so
    // it is the newest handler, ahead of the columns' own.
    RaftBackHandler(enabled = active && expand.region != null, label = "wide_row_expand", blocksBackSwipe = false) { expand.restore() }
    // Only the main detail pane reports whether the columns are shown, each of their cells by itself.
    val profileShownCells = remember { RaftShownCells() }
    val artifactShownCells = remember { RaftShownCells() }
    val artifactFullscreen = LocalRaftArtifactFullscreen.current
    val artifactFullscreenOwner = remember { Any() }
    val currentPanes by rememberUpdatedState(panes)
    val currentOnPanesChange by rememberUpdatedState(onPanesChange)
    val currentArtifact by rememberUpdatedState(artifact)
    val currentOnArtifactChange by rememberUpdatedState(onArtifactChange)
    val profileDeclared = columnOpen && tabSelected
    val artifactDeclared = artifactOpen && tabSelected
    val artifactFilling = artifactDeclared && artifactFullscreen?.isOwner(artifactFullscreenOwner) == true
    val currentProfileDeclared by rememberUpdatedState(profileDeclared)
    val currentArtifactDeclared by rememberUpdatedState(artifactDeclared)
    // Every change to the columns' pages goes through here: one that opens a page while a region is expanded restores
    // the row first (web restoreRowExpand), and releases Artifact full screen so the new page shows.
    val change: (RaftProfileColumnPanes) -> Unit =
        remember(expand, artifactFullscreen, artifactFullscreenOwner) {
            { next: RaftProfileColumnPanes ->
                if (next.openedSince(currentPanes())) {
                    expand.restore()
                    artifactFullscreen?.exitIf(artifactFullscreenOwner)
                }
                currentOnPanesChange(next)
            }
        }
    val changeArtifact: (RaftArtifactColumnPane) -> Unit =
        remember(expand) {
            { next: RaftArtifactColumnPane ->
                val opened = next.entry != null && next.entry.id != currentArtifact().entry?.id
                if (opened) expand.restore()
                currentOnArtifactChange(next)
            }
        }
    val openArtifact: (String, JsonObject) -> Unit = remember { { name: String, data: JsonObject -> changeArtifact(currentArtifact().open(name, data, currentPanes())) } }
    // The columns' pages are the shell's, not the conversation's: they get this host, not the pane wrapper below.
    val shellHost = LocalRaftHost.current
    val now = panes()
    // New column objects each composition: the grid draws their latest cells (each grid's `fresh` state).
    val profileColumn =
        if (profileDeclared) {
            raftProfileColumn(now.cells) { cell ->
                RaftColumnCellShownReport(host = reportHost, key = cell.id, cells = profileShownCells, report = onShown)
                CompositionLocalProvider(LocalRaftHost provides shellHost) {
                    RaftFocusRegionHost(region = RaftFocusRegion.SupportingPane, modifier = Modifier.fillMaxSize()) {
                        RaftProfileColumnCellStack(
                            cell = cell,
                            panes = panes,
                            active = active,
                            onChange = change,
                            openDetail = openDetail,
                            openArtifact = openArtifact,
                            // An Artifact column opened after the profile's last page closes first.
                            backOn = { !(currentArtifactDeclared && currentArtifact().isOnTopOf(currentPanes())) },
                            onAgentTab = onAgentTab,
                            page = page,
                        )
                    }
                }
            }
        } else {
            null
        }
    val artifactColumn =
        if (artifactDeclared) {
            raftArtifactColumn {
                RaftColumnCellShownReport(host = reportHost, key = RAFT_ARTIFACT_COLUMN_CELL, cells = artifactShownCells, report = onArtifactShown)
                CompositionLocalProvider(LocalRaftHost provides shellHost) {
                    RaftFocusRegionHost(region = RaftFocusRegion.SupportingPane, modifier = Modifier.fillMaxSize()) {
                        RaftArtifactColumnCell(
                            pane = artifact,
                            active = active,
                            backOn = { currentArtifact().isOnTopOf(currentPanes()) || !currentProfileDeclared },
                            openArtifact = openArtifact,
                            onChange = changeArtifact,
                            openSupporting = { name, data -> change(currentPanes().open(name, data)) },
                            fullscreenOwner = artifactFullscreenOwner,
                            onEnterFullscreen = { expand.restore() },
                            page = page,
                        )
                    }
                }
            }
        } else {
            null
        }
    // For the conversation's Settings toggle; kept while the details' first page is, so the conversation only
    // recomposes when it changes.
    val details = now.details.entries.firstOrNull()?.takeIf { columnOpen }
    val state =
        remember(details) {
            RaftProfileColumnState(details = details, closeDetails = { change(currentPanes().closeCell(RaftProfileColumnCell.Details)) })
        }
    RaftPaneHost(
        wide = wide,
        openInPane = { role, pageName, pageData ->
            if (role == RaftPaneRole.Artifact) openArtifact(pageName, pageData) else change(currentPanes().open(pageName, pageData))
        },
    ) {
        // Where [wide], an Artifact opened anywhere in this row (the conversation, its thread, the columns) opens in its
        // Artifact column: a prewarm or a reuse there is for the viewer the column draws (`hostHead`).
        CompositionLocalProvider(LocalRaftProfileColumn provides state, LocalRaftArtifactOpenInColumn provides wide) {
            RaftPaneGrid(
                // The Artifact's column before the profile's: both trail, in this order (web DEFAULT_CHANNEL_SIDE_LAYOUT).
                columns = listOfNotNull(sideThreadColumn, artifactColumn, profileColumn),
                modifier = modifier,
                fillColumn = RaftPaneGridColumns.Artifact.id.takeIf { artifactFilling },
                expand = expand,
                main = main,
            )
        }
    }
}
