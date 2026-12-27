package build.raft.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftBackHandler
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.SETTINGS_COMPUTERS_FILTER_ATTENTION
import build.raft.app.SETTINGS_COMPUTERS_PAGE
import build.raft.app.compat.json.JSONObject
import build.raft.app.data.RaftListPaneKind
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.iconName
import build.raft.app.members.iconName
import build.raft.app.nav.LocalRaftPaneContext
import build.raft.app.nav.RaftPaneContext
import build.raft.app.nav.RaftPaneNavDisplay
import build.raft.app.nav.RaftPanePlacement
import build.raft.app.nav.RaftPaneSubStack
import build.raft.app.nav.RaftStackPage
import build.raft.app.raftArgbHex
import build.raft.app.settingsComputersPageData
import build.raft.app.shell.LocalRaftAppShellTopLevelPage
import build.raft.app.shell.RaftAdaptiveListDetailSplit
import build.raft.app.shell.RaftListPaneWidths
import build.raft.app.thread.key
import build.raft.designsystem.components.LocalRaftPaneGridColumnShown
import build.raft.designsystem.components.RaftSidebarGroupLabel
import build.raft.designsystem.components.RaftSidebarItem
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusVariant
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme

/*
 * Wide-screen Settings and rail-inline right-pane hosts backed by Navigation 3 sub-stacks
 * (RaftPaneNavDisplay, #proj-mobile:#774 PR 4). Replaces the former SettingsWideSplit.kt static
 * allowlist so every in-app Settings section (including Feedback, Account, Computers, Storage,
 * Release Notes, Labs, Developer, and all Settings WebViews) opens in the right pane and pushes
 * child pages onto the right-pane sub-stack without covering the left navigation rail or sidebar.
 */

/**
 * Settings row keys that are NOT right-pane detail sections:
 * - [SettingsDestinationDocumentation]: opens external browser documentation.
 * - [SettingsDestinationRecap2026]: opens the chromeless full-screen 2026 Recap web experience.
 */
private val SettingsWideNonPaneRowKeys: Set<String> =
    setOf(
        SettingsDestinationDocumentation,
        SettingsDestinationRecap2026,
    )

/**
 * Whether picking Settings row [key] on a wide layout opens in the right-pane [RaftPaneNavDisplay]
 * (as opposed to leaving Raft for the browser or launching the chromeless full-screen Recap).
 */
internal fun settingsWideOpensInPane(key: String): Boolean {
    if (key in SettingsWideNonPaneRowKeys) return false
    return when (key) {
        SettingsDestinationAccount,
        SettingsDestinationStorage,
        SettingsDestinationComputers,
        SettingsDestinationLabs,
        SettingsDestinationHandsFeedback,
        SettingsDestinationReleaseNotes,
        SettingsDestinationBilling,
        SettingsDestinationAdministration,
        SettingsDestinationImBridges,
        SettingsDestinationAppAuthorizations,
        -> true
        else -> SettingsNativeDetailPage.fromKey(key) != null
    }
}

/**
 * The Settings section shown in the wide right pane for [picked] among the visible sidebar
 * [rowKeys]: [picked] while it is present and opens in-pane, else the first in-pane row (Account).
 */
internal fun settingsWideSelectedKey(picked: String?, rowKeys: List<String>): String? =
    picked?.takeIf { it in rowKeys && settingsWideOpensInPane(it) }
        ?: rowKeys.firstOrNull { settingsWideOpensInPane(it) }

/**
 * Whether system Back / Esc returns from the root of a non-default Settings section to the default
 * section (Account): true only when a non-default section is showing.
 */
internal fun settingsWideBackReturnsToDefault(picked: String?, rowKeys: List<String>): Boolean {
    val showing = settingsWideSelectedKey(picked, rowKeys) ?: return false
    return showing != settingsWideSelectedKey(null, rowKeys)
}

/**
 * Resolves the root page `(pageName, pageData)` for Settings section [key] (or promoted phone/rail
 * destinations such as [SettingsDestinationConnectedApps] / [SettingsDestinationComputers]) to
 * mount inside [RaftPaneNavDisplay] or a promoted tab host.
 */
internal fun settingsWideSectionPage(
    key: String,
    storeScope: RaftShellStoreScope,
    anchor: SettingsSearchAnchorRequest? = null,
    computersAttention: Boolean = false,
): Pair<String, JSONObject>? =
    settingsWideSectionPageWithoutAnchor(key, storeScope, computersAttention)
        ?.also { (_, pageData) -> pageData.putSettingsSearchAnchor(anchor) }

private fun settingsWideSectionPageWithoutAnchor(
    key: String,
    storeScope: RaftShellStoreScope,
    computersAttention: Boolean,
): Pair<String, JSONObject>? =
    when (key) {
        SettingsDestinationAccount -> SETTINGS_ACCOUNT_PAGE to settingsStandalonePageData(SETTINGS_ACCOUNT_PAGE, storeScope)
        SettingsDestinationStorage -> SETTINGS_STORAGE_PAGE to settingsStandalonePageData(SETTINGS_STORAGE_PAGE, storeScope)
        SettingsDestinationComputers ->
            SETTINGS_COMPUTERS_PAGE to
                settingsComputersPageData(storeScope).apply {
                    if (computersAttention) put(SETTINGS_COMPUTERS_FILTER_ATTENTION, true)
                }
        SettingsDestinationLabs -> SETTINGS_LABS_PAGE to settingsLabsPageData(storeScope)
        SettingsDestinationHandsFeedback -> settingsFeedbackPageRequest(storeScope)
        SettingsDestinationReleaseNotes -> RELEASE_NOTES_PAGE to settingsStandalonePageData(RELEASE_NOTES_PAGE, storeScope)
        SettingsDestinationBilling -> SETTINGS_WEB_VIEW_PAGE to settingsWebViewPageData(SettingsWebViewSurface.Billing, storeScope)
        SettingsDestinationAdministration -> SETTINGS_WEB_VIEW_PAGE to settingsWebViewPageData(SettingsWebViewSurface.Administration, storeScope)
        SettingsDestinationImBridges -> SETTINGS_WEB_VIEW_PAGE to settingsWebViewPageData(SettingsWebViewSurface.ImBridges, storeScope)
        SettingsDestinationAppAuthorizations -> SETTINGS_WEB_VIEW_PAGE to settingsWebViewPageData(SettingsWebViewSurface.AppAuthorizations, storeScope)
        SettingsDestinationConnectedApps -> SETTINGS_WEB_VIEW_PAGE to settingsWebViewPageData(SettingsWebViewSurface.Marketplace, storeScope)
        else ->
            SettingsNativeDetailPage.fromKey(key)
                ?.let { page -> settingsNativeDetailPageData(page, storeScope)?.let { SETTINGS_NATIVE_DETAIL_PAGE to it } }
    }

/**
 * Wide-screen Settings split view: left Settings sidebar ([SettingsWideSidebarList]) + right-pane
 * [RaftPaneNavDisplay] sub-stack.
 *
 * [paneStack] MUST be held outside `RaftAdaptiveListDetailSplit` / `RaftPaneGrid` so collapsing
 * the sidebar, resizing, or switching tabs preserves sub-stack history cleanly.
 */
@Composable
internal fun SettingsWidePaneHost(
    payload: RaftSettingsHomePayload,
    widths: RaftListPaneWidths,
    active: Boolean,
    picked: String?,
    onPick: (String) -> Unit,
    onBackToDefault: () -> Unit,
    detailBottomInset: Dp,
    bottomContentPadding: Dp,
    paneStack: RaftPaneSubStack,
    rootPage: (key: String) -> Pair<String, JSONObject>?,
    topBarCleared: Boolean = true,
    collapsed: Boolean = false,
    onCollapsedChange: ((Boolean) -> Unit)? = null,
    onResizingChange: (Boolean) -> Unit = {},
    search: SettingsSearchHost? = null,
    pageContent: (@Composable (RaftStackPage) -> Unit)? = null,
) {
    val rowKeys = payload.items.map { it.key }
    val showing = settingsWideSelectedKey(picked, rowKeys)
    val columnShown = LocalRaftPaneGridColumnShown.current

    // Sync the right-pane sub-stack root whenever the selected section's root spec changes.
    // No-op when the current root already matches, preserving pushed sub-pages (depth > 1).
    val resolvedRoot = showing?.let(rootPage)
    val rootSyncKey = resolvedRoot?.let { (name, data) -> name to data.toString() }
    remember(paneStack, rootSyncKey) {
        if (resolvedRoot != null) {
            paneStack.setRoot(resolvedRoot.first, resolvedRoot.second)
        }
        true
    }

    // Registered BEFORE RaftPaneNavDisplay so deeper sub-stack entries (depth > 1) pop first; at
    // depth 1 on a non-default section, Back returns to the default section (Account).
    val returnsToDefault = settingsWideBackReturnsToDefault(picked, rowKeys)
    RaftBackHandler(
        enabled = active && columnShown && !paneStack.canPop && returnsToDefault,
        label = "settings_wide_detail_root",
        blocksBackSwipe = false,
    ) { onBackToDefault() }

    RaftAdaptiveListDetailSplit(
        kind = RaftListPaneKind.Sidebar,
        widths = widths,
        dualPane = true,
        active = active,
        hasSelection = showing != null,
        detailBottomInset = detailBottomInset,
        listPane = {
            SettingsWideSidebarList(
                payload = payload,
                selectedKey = showing,
                bottomContentPadding = bottomContentPadding,
                onSelect = onPick,
                search = search,
            )
        },
        detailPane = { modifier ->
            if (showing != null && !paneStack.isEmpty) {
                val rootCloseAction: (() -> Unit)? =
                    if (returnsToDefault) onBackToDefault else null
                if (pageContent != null) {
                    RaftPaneNavDisplay(
                        stack = paneStack,
                        modifier = modifier,
                        active = active,
                        topBarCleared = topBarCleared,
                        onRootClose = rootCloseAction,
                        pageContent = pageContent,
                    )
                } else {
                    RaftPaneNavDisplay(
                        stack = paneStack,
                        modifier = modifier,
                        active = active,
                        topBarCleared = topBarCleared,
                        onRootClose = rootCloseAction,
                    )
                }
            }
        },
        collapsed = collapsed,
        onCollapsedChange = onCollapsedChange,
        onResizingChange = onResizingChange,
    )
}

/**
 * Wide-screen rail-inline content host (Computers, Apps, Artifacts, Assistant) backed by
 * [RaftPaneNavDisplay] so in-section child pages (such as Computers list -> Machine detail ->
 * Agent Migration Log) push inside the right pane without covering the navigation rail.
 *
 * Extracted outside `RaftAppShellReadyContent` to preserve its JVM method-size budget.
 */
@Composable
internal fun RailInlinePaneNavHost(
    inlinePage: Pair<String, JSONObject>,
    paneStack: RaftPaneSubStack,
    active: Boolean,
    topBarCleared: Boolean,
    onCloseRailInline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rootSyncKey = inlinePage.first to inlinePage.second.toString()
    remember(paneStack, rootSyncKey) {
        paneStack.setRoot(inlinePage.first, inlinePage.second)
        true
    }
    RaftPaneNavDisplay(
        stack = paneStack,
        modifier = modifier.fillMaxSize(),
        active = active,
        topBarCleared = topBarCleared,
        onRootClose = onCloseRailInline,
    ) { page ->
        val isRoot = paneStack.root === page
        CompositionLocalProvider(LocalRaftAppShellTopLevelPage provides isRoot) {
            build.raft.app.nav.RaftPaneDefaultPageContent(page)
        }
    }
}

/**
 * Visual/screenshot fixture wrapper that renders [detailPane] in the wide Settings layout with the
 * exact [LocalRaftPaneContext] supplied by [SettingsWidePaneHost] (`DetailSubStack`, `depth = 1`).
 */
@Composable
internal fun SettingsWideFixtureListDetail(
    payload: RaftSettingsHomePayload,
    widths: RaftListPaneWidths,
    active: Boolean,
    picked: String?,
    onPick: (String) -> Unit,
    detailBottomInset: Dp,
    bottomContentPadding: Dp,
    detailPane: @Composable (key: String, modifier: Modifier) -> Unit,
    collapsed: Boolean = false,
    onCollapsedChange: ((Boolean) -> Unit)? = null,
    onResizingChange: (Boolean) -> Unit = {},
    search: SettingsSearchHost? = null,
) {
    val rowKeys = payload.items.map { it.key }
    val showing = settingsWideSelectedKey(picked, rowKeys)
    RaftAdaptiveListDetailSplit(
        kind = RaftListPaneKind.Sidebar,
        widths = widths,
        dualPane = true,
        active = active,
        hasSelection = showing != null,
        detailBottomInset = detailBottomInset,
        listPane = {
            SettingsWideSidebarList(
                payload = payload,
                selectedKey = showing,
                bottomContentPadding = bottomContentPadding,
                onSelect = onPick,
                search = search,
            )
        },
        detailPane = { modifier ->
            if (showing != null) {
                val context =
                    remember {
                        RaftPaneContext(
                            placement = RaftPanePlacement.DetailSubStack,
                            depth = 1,
                            topBarCleared = true,
                            onNavigateBack = null,
                            onClosePane = null,
                        )
                    }
                CompositionLocalProvider(LocalRaftPaneContext provides context) {
                    detailPane(showing, modifier)
                }
            }
        },
        collapsed = collapsed,
        onCollapsedChange = onCollapsedChange,
        onResizingChange = onResizingChange,
    )
}

/**
 * The Settings rows as the web's SettingsSidebarList draws them in the sidebar: each group under
 * its [RaftSidebarGroupLabel], rows as [RaftSidebarItem] (the selected one the yellow sticker),
 * 8dp from the column's edges like the Home sidebar.
 */
@Composable
internal fun SettingsWideSidebarList(
    payload: RaftSettingsHomePayload,
    selectedKey: String?,
    bottomContentPadding: Dp,
    onSelect: (String) -> Unit,
    search: SettingsSearchHost? = null,
) {
    val groups = payload.items.groupConsecutiveBy { it.section }
    val searchResults = search?.let { rememberSettingsSearchResults(it, payload) }
    // Web SettingsSidebarList (`py-2 md:pointer-fine:pt-1`): 4dp top on fine pointer, 8dp top on touch,
    // and 8dp bottom, counting RaftSidebarItem's own 1dp vertical margin on each side.
    val groupTopGap = if (RaftTheme.pointerInput == RaftPointerInput.Fine) 3.dp else 7.dp
    val groupBottomGap = 7.dp
    // Web SettingsSidebarList sits in the shell's `layer-sidebar` column.
    Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerSidebar)) {
        if (search != null) {
            // web: the field at the top of the sidebar, `px-2 pt-2 pb-1`, pinned as the list scrolls.
            SettingsSearchField(
                host = search,
                results = searchResults.orEmpty(),
                modifier = Modifier.padding(start = RaftAppSpacing.Sm, top = RaftAppSpacing.Sm, end = RaftAppSpacing.Sm, bottom = RaftAppSpacing.Xs),
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = RaftAppSpacing.Sm),
        ) {
            if (search != null && search.state.searching) {
                settingsSearchResultItems(search, searchResults.orEmpty())
                item(key = "bottom") { Spacer(Modifier.height(bottomContentPadding)) }
                return@LazyColumn
            }
            groups.forEach { (section, rows) ->
                if (section != null) {
                    item(key = "section:$section") { RaftSidebarGroupLabel(section) }
                }
                item(key = "gap-top:${rows.first().key}") { Spacer(Modifier.height(groupTopGap)) }
                items(rows, key = { it.key }) { row ->
                    RaftSidebarItem(
                        title = row.title,
                        selected = row.key == selectedKey,
                        onClick = { onSelect(row.key) },
                        leading = { SettingsRowIcon(row.key, row.iconName) },
                        // raft-ui 0.26 (#758): a row that leaves Raft (iOS Billing) ends in ↗; a row
                        // with something new (Feedback's unread reply, web FeedbackUnreadDot) ends in the dot.
                        trailing =
                            if (row.attentionDot || row.opensExternally) {
                                {
                                    if (row.attentionDot) RaftStatusDot(variant = RaftStatusVariant.Accent)
                                    if (row.opensExternally) {
                                        RaftLucideIcon(
                                            RaftLucideIconName.ArrowUpRight,
                                            Modifier.size(14.dp),
                                            color = raftArgbHex(LocalRaftContentColor.current),
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                    )
                }
                item(key = "gap-bottom:${rows.first().key}") { Spacer(Modifier.height(groupBottomGap)) }
            }
            item(key = "bottom") { Spacer(Modifier.height(bottomContentPadding)) }
        }
    }
}

private fun <T, K> List<T>.groupConsecutiveBy(keyOf: (T) -> K): List<Pair<K, List<T>>> {
    val groups = mutableListOf<Pair<K, MutableList<T>>>()
    forEach { item ->
        val key = keyOf(item)
        val last = groups.lastOrNull()
        if (last != null && last.first == key) last.second += item else groups += key to mutableListOf(item)
    }
    return groups
}
