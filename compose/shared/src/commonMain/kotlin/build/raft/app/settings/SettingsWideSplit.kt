package build.raft.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.shell.RaftAdaptiveListDetailSplit
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftBackHandler
import build.raft.app.shell.RaftListPaneWidths
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.SETTINGS_COMPUTERS_PAGE
import build.raft.app.compat.json.JSONObject
import build.raft.app.data.RaftListPaneKind
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.iconName
import build.raft.app.members.iconName
import build.raft.app.raftArgbHex
import build.raft.app.settings.iconName
import build.raft.app.settingsComputersPageData
import build.raft.app.thread.key
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.components.RaftSidebarGroupLabel
import build.raft.designsystem.components.RaftSidebarItem
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusVariant
import androidx.compose.foundation.layout.size

/*
 * artin 2026-10-29 ("大屏模式下的设置页是不对的，设置页应该也是侧边栏状态，然后设置在右侧打开"): on
 * the wide layout Settings is list + detail like the web's (botiverse/slock MainLayout
 * `settings/:tab?` + Sidebar SettingsSidebarList): the Settings list stays in the sidebar column,
 * the picked section opens beside it, and with nothing picked the detail is Account, highlighted
 * (web `normalizeSettingsTab` -> "account"). The phone keeps its list -> pushed page.
 */

/**
 * True inside the wide Settings detail pane: the section's page is the pane's content, so its
 * head has no Back (the list beside it is the way out, as the wide Search since #3943) and sits
 * under the wide top bar (no status-bar inset).
 */
internal val LocalRaftSettingsWideDetail = staticCompositionLocalOf { false }

/**
 * A settings page's side padding: web SettingsPanel `px-4 md:px-(--surface-inset)`, so 16 on a
 * phone and, in the wide detail pane, 20 by touch and 16 under a mouse.
 */
@Composable
internal fun settingsPageHorizontalPadding(): Dp =
    if (LocalRaftSettingsWideDetail.current && RaftTheme.pointerInput != RaftPointerInput.Fine) 20.dp else 16.dp

/**
 * Inside the wide Settings detail pane: what "close this page" means for a section page there (it
 * is the pane's content, not a pushed page): back to the default section. Null elsewhere, where a
 * page closes itself through the router ([settingsPageClose]).
 */
internal val LocalRaftSettingsWideDetailClose = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * True when a page (`Artifacts`, `Computers`, `Apps`) is hosted directly as a top-level phone
 * bottom-bar tab (`tab_bar_places_v0`): unlike [LocalRaftSettingsWideDetail], the phone keeps its
 * status-bar top safe area and compact phone layout while suppressing its root Back button.
 */
internal val LocalRaftPhoneTabRoot = staticCompositionLocalOf { false }

/**
 * Scrollable bottom content inset (dp) reserved for the phone bottom tab bar while hosted inside
 * [LocalRaftPhoneTabRoot]; `null` elsewhere so pushed pages keep their default bottom safe area.
 */
internal val LocalRaftPhoneTabRootBottomInset = staticCompositionLocalOf<Dp?> { null }

/**
 * Extra bottom clearance (dp) for full-height embedded WebView pages hosted inside
 * [LocalRaftPhoneTabRoot] (non-zero only when a floating native bottom tab bar overlays content).
 */
internal val LocalRaftPhoneTabRootWebViewBottomInset = staticCompositionLocalOf<Dp?> { null }

/** Closes a Settings section page: the wide pane's close when it is the pane's content, else the router's. */
internal fun settingsPageClose(wideDetailClose: (() -> Unit)?, routerClose: () -> Unit) {
    if (wideDetailClose != null) wideDetailClose() else routerClose()
}

/** The native Settings section pages that open in the wide detail pane. */
internal val SettingsWideNativeDetailKeys: Set<String> =
    setOf(
        SettingsDestinationAccount,
        SettingsNativeDetailPage.LanguageRegion.key,
        SettingsNativeDetailPage.Appearance.key,
        SettingsNativeDetailPage.Notifications.key,
        SettingsNativeDetailPage.VoiceDictation.key,
        SettingsDestinationStorage,
        SettingsNativeDetailPage.Theme.key,
        SettingsNativeDetailPage.ServerNotifications.key,
        SettingsNativeDetailPage.Server.key,
        SettingsDestinationComputers,
        SettingsDestinationLabs,
        SettingsNativeDetailPage.About.key,
    )

/**
 * The web-backed Settings sections that open in the wide detail pane too (artin 2026-10-29: like
 * the native ones, not a page over the rail). Feedback is the native ticket list on every platform
 * and keeps being pushed.
 */
internal val SettingsWideWebDetailKeys: Set<String> =
    setOf(
        SettingsDestinationBilling,
        SettingsDestinationAdministration,
        SettingsDestinationImBridges,
        SettingsDestinationAppAuthorizations,
        SettingsDestinationReleaseNotes,
    )

/** Every Settings row that opens in the wide detail pane. */
internal val SettingsWideDetailKeys: Set<String> = SettingsWideNativeDetailKeys + SettingsWideWebDetailKeys

/**
 * The section the wide detail shows for [picked] among the rows [rowKeys]: the picked one while it
 * is a row that opens in the pane, else the first such row (Account, the web's default).
 */
internal fun settingsWideDetailKey(picked: String?, rowKeys: List<String>): String? =
    picked?.takeIf { it in rowKeys && it in SettingsWideDetailKeys } ?: rowKeys.firstOrNull { it in SettingsWideDetailKeys }

/** What picking [key] in the wide Settings list does. */
internal sealed interface SettingsWidePick {
    /** It opens in the detail pane: [key] becomes the selection. */
    data class Detail(val key: String) : SettingsWidePick

    /** It is not a pane section: open it as before (a page over the shell). */
    data object Push : SettingsWidePick
}

internal fun settingsWidePick(key: String): SettingsWidePick =
    if (key in SettingsWideDetailKeys) SettingsWidePick.Detail(key) else SettingsWidePick.Push

/**
 * Whether system Back / Esc goes back to the default section: only while another section than the
 * default ([settingsWideDetailKey] of nothing) is showing. On the default, Back is the shell's.
 */
internal fun settingsWideBackReturnsToDefault(picked: String?, rowKeys: List<String>): Boolean {
    val showing = settingsWideDetailKey(picked, rowKeys) ?: return false
    return showing != settingsWideDetailKey(null, rowKeys)
}

/** The child page (name and page data) that draws section [key] in the wide detail pane. */
internal fun settingsWideDetailPage(
    key: String,
    storeScope: RaftShellStoreScope,
    /** A search result's setting to open the section at ([SETTINGS_SEARCH_ANCHOR]). */
    anchor: SettingsSearchAnchorRequest? = null,
): Pair<String, JSONObject>? =
    settingsWideDetailPageWithoutAnchor(key, storeScope)?.also { (_, pageData) -> pageData.putSettingsSearchAnchor(anchor) }

private fun settingsWideDetailPageWithoutAnchor(
    key: String,
    storeScope: RaftShellStoreScope,
): Pair<String, JSONObject>? =
    when (key) {
        SettingsDestinationBilling -> settingsWideWebPage(SettingsWebViewSurface.Billing, storeScope)
        SettingsDestinationAdministration -> settingsWideWebPage(SettingsWebViewSurface.Administration, storeScope)
        SettingsDestinationImBridges -> settingsWideWebPage(SettingsWebViewSurface.ImBridges, storeScope)
        SettingsDestinationAppAuthorizations -> settingsWideWebPage(SettingsWebViewSurface.AppAuthorizations, storeScope)
        SettingsDestinationConnectedApps -> settingsWideWebPage(SettingsWebViewSurface.Marketplace, storeScope)
        SettingsDestinationReleaseNotes -> settingsWideWebPage(SettingsWebViewSurface.ReleaseNotes, storeScope)
        SettingsDestinationAccount -> SETTINGS_ACCOUNT_PAGE to settingsStandalonePageData(SETTINGS_ACCOUNT_PAGE, storeScope)
        SettingsDestinationStorage -> SETTINGS_STORAGE_PAGE to settingsStandalonePageData(SETTINGS_STORAGE_PAGE, storeScope)
        SettingsDestinationComputers -> SETTINGS_COMPUTERS_PAGE to settingsComputersPageData(storeScope)
        SettingsDestinationLabs -> SETTINGS_LABS_PAGE to settingsLabsPageData(storeScope)
        else ->
            SettingsNativeDetailPage.fromKey(key)
                ?.takeIf { key in SettingsWideNativeDetailKeys }
                ?.let { page -> settingsNativeDetailPageData(page, storeScope)?.let { SETTINGS_NATIVE_DETAIL_PAGE to it } }
    }

private fun settingsWideWebPage(surface: SettingsWebViewSurface, storeScope: RaftShellStoreScope): Pair<String, JSONObject> =
    SETTINGS_WEB_VIEW_PAGE to settingsWebViewPageData(surface, storeScope)

/**
 * The wide Settings tab: the Settings list in the sidebar column ([RaftListPaneKind.Sidebar], the
 * Home sidebar's width) with the [selectedKey] row highlighted, and [detailPane] beside it. Back
 * while a non-default section shows returns to the default one ([settingsWideBackReturnsToDefault]).
 * [collapsed]: the rail's Collapse Sidebar hid the list, so the section takes the whole width;
 * [onCollapsedChange] lets the list's handle collapse it too (a drag past its minimum: with a
 * mouse or trackpad at once, by touch only let go near the rail; Enter).
 */
@Composable
internal fun SettingsWideListDetail(
    payload: RaftSettingsHomePayload,
    widths: RaftListPaneWidths,
    active: Boolean,
    picked: String?,
    onPick: (String) -> Unit,
    onBackToDefault: () -> Unit,
    detailBottomInset: Dp,
    bottomContentPadding: Dp,
    detailPane: @Composable (key: String, modifier: Modifier) -> Unit,
    collapsed: Boolean = false,
    onCollapsedChange: ((Boolean) -> Unit)? = null,
    onResizingChange: (Boolean) -> Unit = {},
    /** Search settings at the top of the list (the results stay there, the open one selected). */
    search: SettingsSearchHost? = null,
) {
    val rowKeys = payload.items.map { it.key }
    val showing = settingsWideDetailKey(picked, rowKeys)
    RaftBackHandler(
        enabled = active && settingsWideBackReturnsToDefault(picked, rowKeys),
        label = "settings_wide_detail",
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
            if (showing != null) {
                CompositionLocalProvider(
                    LocalRaftSettingsWideDetail provides true,
                    LocalRaftSettingsWideDetailClose provides onBackToDefault,
                ) {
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
