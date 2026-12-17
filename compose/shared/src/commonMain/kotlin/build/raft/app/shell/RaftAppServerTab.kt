package build.raft.app.shell

import build.raft.app.resources.*
import build.raft.app.thread.icon
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import build.raft.designsystem.theme.RaftTheme
import build.raft.app.HomeServerSwitcherBadgeKind
import build.raft.app.RaftBackHandler
import build.raft.app.RaftColor
import build.raft.app.RaftFloatingOverlayClickTriggeredDismissDelayMillis
import build.raft.app.RaftFloatingOverlayHost
import build.raft.app.RaftHomeShellLabels
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftServerSwitcherItem
import build.raft.app.ServerSwitcherAvatarTile
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.raftRailAppPlaceClientId
import build.raft.app.homeServerSwitcherBadgePresentation
import build.raft.app.homeServerSwitcherJoinCommunityActions
import build.raft.app.localized
import build.raft.app.members.localized
import build.raft.app.raftArgbHex
import build.raft.app.raftFloatingContentClickTarget
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftMobileNavDefaults
import build.raft.designsystem.components.RaftMobileNavServerPopover
import build.raft.designsystem.components.RaftMobileNavServerPopoverContent
import build.raft.designsystem.components.RaftMobileNavServerPopoverDestination
import build.raft.designsystem.components.RaftMobileNavServerPopoverDestinations
import build.raft.designsystem.components.RaftMobileNavServerPopoverGroup
import build.raft.designsystem.components.RaftMobileNavServerPopoverItem
import build.raft.designsystem.components.RaftMobileNavServerPopoverList
import build.raft.designsystem.components.RaftMobileNavServerPopoverRow
import build.raft.designsystem.components.RaftMobileNavServerPopoverSeparator
import build.raft.designsystem.components.RaftMobileNavServerPopoverState
import build.raft.designsystem.components.RaftMutedCount
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant
import build.raft.designsystem.components.RaftUnreadCount
import build.raft.designsystem.components.raftReorderableItem
import build.raft.designsystem.components.rememberRaftReorderState
import build.raft.designsystem.haptics.rememberRaftHaptics

// Design D1a (#proj-raft-ui task #152; raft-design #712): the app's current-server tab and its
// server popover (the "server panel"), built from the design system's RaftMobileNavServerPopover*
// parts with the app's server avatars, icons and words. The entry and the popover are separate
// composables so a host can place the entry elsewhere (the wide rail's foot today; maybe a
// floating button on iOS later) and open the same popover.

/** Keys of the popover's rows in [RaftMobileNavServerPopoverState] (a held long press lets go over one). */
internal fun raftServerMenuServerKey(serverId: String): String = "server:$serverId"

internal fun raftServerMenuEntryKey(entry: RaftServerMenuEntry): String = "page:${entry.key}"

/** What a held long press was let go over: a server id, a built-in page, an installed App place, or nothing. */
internal sealed interface RaftServerMenuPick {
    data class Server(val serverId: String) : RaftServerMenuPick

    data class Page(val entry: RaftServerMenuEntry) : RaftServerMenuPick

    data class AppPlace(val clientId: String) : RaftServerMenuPick
}

internal fun raftServerMenuPick(key: String): RaftServerMenuPick? =
    when {
        key.startsWith("server:") -> key.removePrefix("server:").takeIf { it.isNotBlank() }?.let(RaftServerMenuPick::Server)
        key.startsWith("page:") -> RaftServerMenuEntry.fromKey(key.removePrefix("page:"))?.let(RaftServerMenuPick::Page)
        else -> raftRailAppPlaceClientId(key)?.let(RaftServerMenuPick::AppPlace)
    }

/** The two server menus: the server panel (the server tab's popover) and the Home switcher dropdown. */
internal enum class RaftServerMenuSurface { Panel, HomeSwitcher }

/** Which server menus are open. */
internal data class RaftServerMenusOpen(var panel: Boolean = false, var homeSwitcher: Boolean = false)

/**
 * The server panel and the Home switcher dropdown never show together (artin 10-23: both open
 * at once on a phone): when both are open [now], the one that was already open [before] closes
 * and the one just opened stays. Null when there is nothing to close.
 */
internal fun raftServerMenuToClose(before: RaftServerMenusOpen, now: RaftServerMenusOpen): RaftServerMenuSurface? =
    when {
        !now.panel || !now.homeSwitcher -> null
        // The panel just opened (or both did at once: the panel is the newer surface).
        !before.panel -> RaftServerMenuSurface.HomeSwitcher
        !before.homeSwitcher -> RaftServerMenuSurface.Panel
        // Both were already open (a state from before this rule): keep the panel the person
        // reached for at the bottom.
        else -> RaftServerMenuSurface.HomeSwitcher
    }

/**
 * The current-server entry: the phone bar's last tab, or the wide rail's foot ([compact]).
 * A press or a 500ms hold opens [state]'s popover; letting a held press go over a row picks it
 * ([onPick]).
 */
@Composable
internal fun RaftAppServerTab(
    model: RaftServerMenuModel,
    state: RaftMobileNavServerPopoverState,
    onPick: (RaftServerMenuPick) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    requestFocus: Boolean = false,
    onFocusRequested: () -> Unit = {},
) {
    val server = model.currentServer
    // Back from a page the server panel opened puts focus back on the tab (Kirby 10-22).
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(requestFocus) {
        if (!requestFocus) return@LaunchedEffect
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
        onFocusRequested()
    }
    val attention = appShellServerTabShowsAttention(model)
    val attentionDescription =
        if (attention) stringResource(Res.string.home_server_switcher_other_unread) else null
    val label = stringResource(Res.string.server_tab_a11y_label, server.name)
    val longPressLabel = stringResource(Res.string.server_tab_switch_action)
    val rowLabelFit = LocalRaftBottomTabLabelFit.current
    RaftDesignSystemTheme {
        RaftMobileNavServerPopoverItem(
            label = server.name,
            state = state,
            avatar = { size -> ServerSwitcherAvatarTile(server, size = size) },
            modifier = modifier,
            attention = attention,
            attentionDescription = attentionDescription,
            contentDescription = label,
            longPressLabel = longPressLabel,
            onHoldRelease = { key -> raftServerMenuPick(key)?.let(onPick) },
            compact = compact,
            focusRequester = focusRequester,
            showLabel = rowLabelFit?.showLabel ?: true,
            labelFontSize = rowLabelFit?.labelFontSize ?: TextUnit.Unspecified,
        )
    }
}

/** The server panel's width under the wide top bar (web AppTopBar's server menu, `w-64`). */
internal val RaftServerMenuTopBarWidth = 256.dp

/**
 * The server panel's max width beside iPhone Duo's vertical bar (inner landscape): matches a
 * standard phone popover width (`360dp`) so the 4-item bottom destination row (`Artifacts`,
 * `Members`, `Computers`, `Apps`) fits cleanly without ellipsis truncation.
 */
internal val RaftServerMenuSideColumnWidth = 360.dp

internal fun raftServerMenuAnchorMinWidth(anchor: RaftServerMenuAnchor): Dp? =
    when (anchor) {
        RaftServerMenuAnchor.BottomBar -> null
        RaftServerMenuAnchor.SideColumn,
        RaftServerMenuAnchor.TopBar,
        RaftServerMenuAnchor.RailHeader,
        -> RaftServerMenuTopBarWidth
    }

internal fun raftServerMenuAnchorMaxWidth(anchor: RaftServerMenuAnchor): Dp? =
    when (anchor) {
        RaftServerMenuAnchor.BottomBar -> null
        RaftServerMenuAnchor.SideColumn -> RaftServerMenuSideColumnWidth
        RaftServerMenuAnchor.TopBar, RaftServerMenuAnchor.RailHeader -> RaftServerMenuTopBarWidth
    }

internal fun Modifier.raftServerMenuAnchorWidth(anchor: RaftServerMenuAnchor): Modifier =
    when (anchor) {
        RaftServerMenuAnchor.BottomBar -> this
        RaftServerMenuAnchor.SideColumn ->
            widthIn(
                min = RaftServerMenuTopBarWidth,
                max = RaftServerMenuSideColumnWidth,
            )
        RaftServerMenuAnchor.TopBar, RaftServerMenuAnchor.RailHeader -> width(RaftServerMenuTopBarWidth)
    }

/** Maximum server rows shown without internal scrolling in the phone server popover. */
internal const val RaftServerMenuMaxVisibleServers: Int = 5

/**
 * Visible server rows shown when the phone server list scrolls (`servers.size > 5`):
 * 4 full rows plus half of the 5th row as a scroll cue.
 */
internal const val RaftServerMenuScrolledVisibleRows: Float = 4.5f

/**
 * Viewport max height for the scrollable phone server list (`servers.size > RaftServerMenuMaxVisibleServers`):
 * top list padding (`4.dp`) plus [RaftServerMenuScrolledVisibleRows] (4.5) server rows, so rows 1..4
 * sit completely in view and the 5th row is half-visible as a scroll cue.
 */
internal fun raftServerMenuScrolledListMaxHeight(rowHeight: Dp): Dp =
    4.dp + rowHeight * RaftServerMenuScrolledVisibleRows

/** Where the server popover rises from. */
internal enum class RaftServerMenuAnchor {
    /** Above the phone bar, 8dp from each side. */
    BottomBar,

    /**
     * Beside iPhone Duo's vertical bar (inner screen held landscape, where the system tab bar holds
     * the server tab at the bottom of the vertical strip): anchored at the strip's bottom-inner
     * edge, up to [RaftServerMenuSideColumnWidth] (`360dp`) wide so the 4-item bottom shortcut bar
     * stays unclipped; `RaftSideColumnScaffold` already insets the overlay host to the strip's
     * inner edge.
     */
    SideColumn,

    /**
     * Under the wide top bar's workspace button, at the top start, 256dp wide (web AppTopBar:
     * the server menu opens 8dp under the button, `w-64`). On a wide screen the button is the
     * one server entry.
     */
    TopBar,

    /**
     * Next to the rail header's workspace tile (iPhone Duo's inner screen, no top bar): at the
     * top, past the rail's seam, its top on the tile's, 256dp wide.
     */
    RailHeader,
}

/**
 * The server popover — the server panel (服务器面板) — over the shell content (raft-design #712,
 * compact): [model]'s servers (name, `/slug` under it, unread or the current check), scrolling
 * inside; then Join Community, Switch or Create Server and, for owners and admins, Invite
 * Human; and at the very bottom, nearest the thumb (stdrc 10-22), the server's pages (Members,
 * Computers, Apps, Settings) as one row of destinations, each with its own dot. At most 60% of [screenHeight], below [topInset]. It closes on a tap outside,
 * on Back ([RaftBackHandler]) and after a pick. [bottomInset] is space under the content area
 * the popover must clear (the iOS system bar floats over it).
 */
@Composable
internal fun RaftAppServerMenuOverlay(
    model: RaftServerMenuModel,
    state: RaftMobileNavServerPopoverState,
    anchor: RaftServerMenuAnchor,
    onPick: (RaftServerMenuPick) -> Unit,
    prefersChineseCommunity: Boolean,
    onCreateServerClick: () -> Unit,
    onInviteHumanClick: (() -> Unit)?,
    bottomInset: Dp = 0.dp,
    topInset: Dp = 0.dp,
    screenHeight: Dp? = null,
    /** The pages in the bottom row ([raftServerMenuEntriesFor]); none draws no row. */
    entries: List<RaftServerMenuEntry> = model.entries,
    /**
     * A held server row dropped in a new place (artin 10-23): the whole order, as the Home
     * switcher's grip sends it ([SharedHomeIntent.ReorderServers]).
     */
    onServerOrderChange: (List<String>) -> Unit = {},
    /**
     * A server switch is pending (web ServerSwitcherMenu `hostedSwitchPending`): the server list
     * sits at 60% and its rows take no tap, hold or drag until the switch lands or fails.
     */
    switchPending: Boolean = false,
    /**
     * Optional `tab_bar_places_v0` phone configuration (Edit navigation bar +
     * Settings action rows, places-only grid, and in-popover Edit navigation bar mode). Null when
     * the flag is OFF, on wide screens, or on Desktop Compose — keeping legacy behavior 100% unchanged.
     */
    mobilePlacesConfig: RaftServerMenuMobilePlacesConfig? = null,
) {
    if (!state.open) return
    val activeMobilePlaces =
        mobilePlacesConfig?.takeIf {
            anchor == RaftServerMenuAnchor.BottomBar || anchor == RaftServerMenuAnchor.SideColumn
        }
    var editMode by remember(state.open, activeMobilePlaces != null) {
        mutableStateOf(activeMobilePlaces?.initialEditMode == true)
    }
    LaunchedEffect(activeMobilePlaces?.initialEditMode) {
        if (activeMobilePlaces?.initialEditMode == true) {
            editMode = true
            activeMobilePlaces.onInitialEditModeConsumed()
        }
    }
    LaunchedEffect(editMode, activeMobilePlaces != null) {
        if (editMode && activeMobilePlaces != null) {
            activeMobilePlaces.onEnterEditMode()
        }
    }
    // The overlay host registers Back as well; the popover names its own handler so Back exits
    // edit mode first (or closes the popover) before moving the underlying page.
    RaftBackHandler(
        enabled = true,
        label = "server_menu",
        onBack = {
            if (editMode) editMode = false else state.dismiss()
        },
    )
    val labels = RaftHomeShellLabels.localized()
    val panelTitle = stringResource(Res.string.server_panel_title)
    val editNavBarLabel = stringResource(Res.string.rail_places_edit)
    val haptics = rememberRaftHaptics()
    // raft-design #712: Join Community (while not joined), Switch or Create Server, Invite Human.
    val joinCommunityActions =
        homeServerSwitcherJoinCommunityActions(
            servers = model.servers,
            labels = labels,
            includeChineseCommunity = prefersChineseCommunity,
        )
    val attentionDescription = stringResource(Res.string.more_row_attention_dot)
    // artin 10-23: hold a server row to lift it, drag, let go to save the order (the Home
    // switcher's order and intent); a tap still switches.
    val serversById = model.servers.associateBy { it.id }
    val reorderState = rememberRaftReorderState(model.servers.map { it.id })
    val reorderable = model.servers.size > 1
    val moveUpLabel = stringResource(Res.string.server_panel_move_up)
    val moveDownLabel = stringResource(Res.string.server_panel_move_down)
    val pageLabels =
        mapOf(
            RaftServerMenuEntry.Home to stringResource(Res.string.tab_home),
            RaftServerMenuEntry.Activity to stringResource(Res.string.tab_activity),
            RaftServerMenuEntry.Tasks to stringResource(Res.string.tab_tasks),
            RaftServerMenuEntry.Search to stringResource(Res.string.home_nav_search),
            RaftServerMenuEntry.Artifacts to stringResource(Res.string.artifacts_dashboard_title),
            RaftServerMenuEntry.Members to stringResource(Res.string.tab_members),
            RaftServerMenuEntry.Computers to stringResource(Res.string.settings_computers_title),
            RaftServerMenuEntry.Apps to stringResource(Res.string.tab_apps),
            RaftServerMenuEntry.Settings to stringResource(Res.string.tab_settings),
        )
    val isPhoneBottomBar = anchor == RaftServerMenuAnchor.BottomBar
    val sideColumnPosture = LocalRaftSideColumnPosture.current
    val maxHeightFraction =
        if (isPhoneBottomBar) {
            1f
        } else {
            RaftMobileNavDefaults.ServerPopoverMaxHeightFraction
        }
    RaftFloatingOverlayHost(
        onDismiss = state::dismiss,
        dismissActivationDelayMillis = RaftFloatingOverlayClickTriggeredDismissDelayMillis,
    ) { _ ->
        RaftDesignSystemTheme {
            RaftMobileNavServerPopover(
                state = state,
                modifier = if (anchor == RaftServerMenuAnchor.RailHeader) Modifier.padding(start = RaftAppRailOuterWidth) else Modifier,
                bottomInset = bottomInset,
                topInset = topInset,
                screenHeight = screenHeight,
                alignment =
                    when (anchor) {
                        RaftServerMenuAnchor.TopBar, RaftServerMenuAnchor.RailHeader -> Alignment.TopStart
                        RaftServerMenuAnchor.SideColumn ->
                            if (sideColumnPosture.stripEdge == build.raft.designsystem.components.RaftSideActionColumnSide.Left) {
                                AbsoluteAlignment.BottomLeft
                            } else {
                                AbsoluteAlignment.BottomRight
                            }
                        RaftServerMenuAnchor.BottomBar -> Alignment.BottomCenter
                    },
                maxHeightFraction = maxHeightFraction,
            ) {
                RaftMobileNavServerPopoverContent(
                    modifier =
                        Modifier
                            .raftServerMenuAnchorWidth(anchor)
                            .raftFloatingContentClickTarget(),
                    paneTitle = if (editMode) editNavBarLabel else panelTitle,
                    preserveListNaturalHeight = isPhoneBottomBar,
                ) {
                    if (activeMobilePlaces != null && editMode) {
                        val editState =
                            remember(
                                activeMobilePlaces.mobilePlaces,
                                activeMobilePlaces.artifactsEnabled,
                                activeMobilePlaces.isGuest,
                                activeMobilePlaces.appsEnabled,
                                activeMobilePlaces.tabBarPlaceCount,
                                activeMobilePlaces.maxTabBarPlaceCount,
                            ) {
                                MobilePlacesEditState.fromMobilePlaces(
                                    mobilePlaces = activeMobilePlaces.mobilePlaces,
                                    artifactsEnabled = activeMobilePlaces.artifactsEnabled,
                                    isGuest = activeMobilePlaces.isGuest,
                                    maxTabBarCount = activeMobilePlaces.maxTabBarPlaceCount,
                                    tabBarCount = activeMobilePlaces.tabBarPlaceCount,
                                    appsEnabled = activeMobilePlaces.appsEnabled,
                                )
                            }
                        val appPlacesByKey =
                            remember(activeMobilePlaces.appsEnabled, activeMobilePlaces.mobilePlaces) {
                                if (activeMobilePlaces.appsEnabled) {
                                    buildMobileAppPlacesByKey(activeMobilePlaces.mobilePlaces)
                                } else {
                                    emptyMap()
                                }
                            }
                        RaftMobilePlacesEditPopoverBody(
                            editState = editState,
                            pageLabels = pageLabels,
                            onCommitEdit = { updated ->
                                val saveEdit = activeMobilePlaces.onSaveEdit
                                if (saveEdit != null) {
                                    saveEdit(updated.orderedVisibleIds, updated.tabBarIds.size)
                                } else {
                                    activeMobilePlaces.onSaveTabCount(updated.tabBarIds.size)
                                    activeMobilePlaces.onSaveOrder(updated.orderedVisibleIds)
                                }
                            },
                            onResetToDefault = activeMobilePlaces.onResetToDefault,
                            onDone = { editMode = false },
                            appPlacesByKey = appPlacesByKey,
                            resolveAppIconUrl = activeMobilePlaces.resolveAppIconUrl,
                        )
                    } else {
                        val serverListScrollable = !isPhoneBottomBar || model.servers.size > RaftServerMenuMaxVisibleServers
                        val measuredRowHeightsPx = remember { mutableStateMapOf<String, Int>() }
                        val serverListModifier =
                            if (isPhoneBottomBar) {
                                val baseModifier =
                                    if (activeMobilePlaces != null) {
                                        Modifier.testTag(RaftMobilePlacesPopoverTags.SERVER_LIST)
                                    } else {
                                        Modifier
                                    }
                                if (serverListScrollable) {
                                    val density = LocalDensity.current
                                    val exactMeasuredMaxHeight =
                                        reorderState.order
                                            .take(RaftServerMenuMaxVisibleServers)
                                            .mapNotNull { measuredRowHeightsPx[it] }
                                            .takeIf { it.size == RaftServerMenuMaxVisibleServers }
                                            ?.let { firstFive ->
                                                val fullRows = RaftServerMenuScrolledVisibleRows.toInt()
                                                val partialFraction = RaftServerMenuScrolledVisibleRows - fullRows
                                                val fullPx = firstFive.take(fullRows).sum()
                                                val partialPx = (firstFive[fullRows] * partialFraction).roundToInt()
                                                4.dp + with(density) { (fullPx + partialPx).toDp() }
                                            }
                                    val fallbackMaxHeight =
                                        if (exactMeasuredMaxHeight != null) {
                                            exactMeasuredMaxHeight
                                        } else {
                                            val optionHeight = RaftTheme.sizes.optionHeight
                                            val nameStyle = RaftTheme.typography.callout
                                            val slugStyle = RaftTheme.typography.monoMeta
                                            val nameLineHeight = with(density) { nameStyle.lineHeight.toDp() }
                                            val slugLineHeight = with(density) { slugStyle.lineHeight.toDp() }
                                            val verticalInset = ((optionHeight - nameLineHeight) / 2).coerceAtLeast(0.dp)
                                            val twoLineRowHeight = maxOf(optionHeight, verticalInset * 2 + nameLineHeight + slugLineHeight)
                                            val serverRowHeight =
                                                if (model.servers.any { it.slug.isNotBlank() }) twoLineRowHeight else optionHeight
                                            raftServerMenuScrolledListMaxHeight(serverRowHeight)
                                        }
                                    baseModifier.heightIn(max = fallbackMaxHeight)
                                } else {
                                    baseModifier
                                }
                            } else {
                                Modifier
                            }
                        RaftMobileNavServerPopoverList(
                            modifier = serverListModifier,
                            reorderState = reorderState.takeIf { reorderable },
                            enabled = !switchPending,
                            scrollable = serverListScrollable,
                        ) {
                            // The rows follow the reorder state's order (the lifted row's slot while
                            // dragging); keyed, so a row keeps its gesture as it moves.
                            reorderState.order.forEach { serverId ->
                                val server = serversById[serverId] ?: return@forEach
                                key(serverId) {
                                    val current = server.id == model.currentServer.id
                                    RaftMobileNavServerPopoverRow(
                                        modifier =
                                            Modifier
                                                .then(
                                                    if (isPhoneBottomBar && serverListScrollable) {
                                                        Modifier.onSizeChanged { size ->
                                                            if (size.height > 0 && measuredRowHeightsPx[serverId] != size.height) {
                                                                measuredRowHeightsPx[serverId] = size.height
                                                            }
                                                        }
                                                    } else {
                                                        Modifier
                                                    },
                                                )
                                                .raftReorderableItem(
                                                    state = reorderState,
                                                    key = server.id,
                                                    onOrderChange = onServerOrderChange,
                                                    moveUpLabel = moveUpLabel,
                                                    moveDownLabel = moveDownLabel,
                                                    enabled = reorderable && !switchPending,
                                                ),
                                        enabled = !switchPending,
                                        label = server.name,
                                        description = server.slug.takeIf { it.isNotBlank() }?.let { "/$it" },
                                        onClick = { onPick(RaftServerMenuPick.Server(server.id)) },
                                        current = current,
                                        state = state,
                                        key = raftServerMenuServerKey(server.id),
                                        leading = {
                                            ServerSwitcherAvatarTile(server, size = RaftMobileNavDefaults.ServerPopoverAvatarSize)
                                        },
                                        trailing =
                                            if (current) {
                                                { RaftGlyphIcon(RaftGlyph.Check, color = RaftColor.TextBlack) }
                                            } else {
                                                raftServerMenuUnreadCount(server)?.let { (count, muted) ->
                                                    { if (muted) RaftMutedCount(count) else RaftUnreadCount(count) }
                                                }
                                            },
                                    )
                                }
                            }
                        }
                        RaftMobileNavServerPopoverSeparator()
                        RaftMobileNavServerPopoverGroup(
                            modifier =
                                if (activeMobilePlaces != null) {
                                    Modifier.testTag(RaftMobilePlacesPopoverTags.ACTION_GROUP)
                                } else {
                                    Modifier
                                },
                        ) {
                            // raft-design #712 & Kirby #415 v9: Join Community (while not joined),
                            // Switch or Create Server, Invite Human (owners and admins), plus
                            // Edit navigation bar and Settings when `tab_bar_places_v0` is ON on phone.
                            joinCommunityActions.forEach { action ->
                                RaftMobileNavServerPopoverRow(
                                    label = action.label,
                                    onClick = {
                                        state.dismiss()
                                        onCreateServerClick()
                                    },
                                    leading = { RaftLucideIcon(RaftLucideIconName.Globe, Modifier.size(16.dp)) },
                                )
                            }
                            RaftMobileNavServerPopoverRow(
                                label = labels.switchOrCreateServer,
                                onClick = {
                                    state.dismiss()
                                    onCreateServerClick()
                                },
                                leading = { RaftLucideIcon(RaftLucideIconName.Plus, Modifier.size(16.dp)) },
                            )
                            onInviteHumanClick?.let { invite ->
                                RaftMobileNavServerPopoverRow(
                                    label = labels.inviteHuman,
                                    onClick = {
                                        state.dismiss()
                                        invite()
                                    },
                                    leading = { RaftLucideIcon(RaftLucideIconName.UserPlus, Modifier.size(16.dp)) },
                                )
                            }
                            if (activeMobilePlaces != null) {
                                RaftMobileNavServerPopoverRow(
                                    modifier = Modifier.testTag(RaftMobilePlacesPopoverTags.EDIT_BUTTON),
                                    label = editNavBarLabel,
                                    onClick = { editMode = true },
                                    leading = { RaftLucideIcon(RaftLucideIconName.SlidersHorizontal, Modifier.size(16.dp)) },
                                )
                                val settingsAttention = RaftServerMenuEntry.Settings in model.attentionEntries
                                RaftMobileNavServerPopoverRow(
                                    modifier = Modifier.testTag(RaftMobilePlacesPopoverTags.SETTINGS_ACTION_ROW),
                                    label = pageLabels.getValue(RaftServerMenuEntry.Settings),
                                    onClick = { onPick(RaftServerMenuPick.Page(RaftServerMenuEntry.Settings)) },
                                    state = state,
                                    key = raftServerMenuEntryKey(RaftServerMenuEntry.Settings),
                                    leading = {
                                        RaftLucideIcon(
                                            raftServerMenuEntryIcon(RaftServerMenuEntry.Settings),
                                            Modifier.size(16.dp),
                                        )
                                    },
                                    trailing =
                                        if (settingsAttention) {
                                            {
                                                RaftStatusDot(
                                                    variant = RaftStatusVariant.Accent,
                                                    size = RaftStatusSize.Sm,
                                                    contentDescription = attentionDescription,
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                )
                            }
                        }
                        if (activeMobilePlaces != null && activeMobilePlaces.appsEnabled) {
                            val resolvedPhoneTabKeys =
                                activeMobilePlaces.phoneTabKeys ?: appShellDynamicPhoneTabKeys(
                                    enabled = true,
                                    mobilePlaces = activeMobilePlaces.mobilePlaces,
                                    artifactsEnabled = activeMobilePlaces.artifactsEnabled,
                                    isGuest = activeMobilePlaces.isGuest,
                                    maxPlaceTabs = activeMobilePlaces.tabBarPlaceCount,
                                    appsEnabled = true,
                                )
                            val popoverPlaces =
                                appShellMobileServerPopoverPlaces(
                                    mobilePlaces = activeMobilePlaces.mobilePlaces,
                                    phoneTabKeys = resolvedPhoneTabKeys,
                                    wide = false,
                                    guest = activeMobilePlaces.isGuest,
                                    artifacts = activeMobilePlaces.artifactsEnabled,
                                    appsEnabled = true,
                                )
                            if (popoverPlaces.isNotEmpty()) {
                                RaftMobileNavServerPopoverSeparator()
                                RaftMobileNavServerPopoverDestinations(
                                    modifier = Modifier.testTag(RaftMobilePlacesPopoverTags.PLACES_GRID),
                                    columns = popoverPlaces.size.coerceIn(1, AppShellPhoneMoreGridColumns),
                                ) {
                                    popoverPlaces.forEach { item ->
                                        when (item) {
                                            is RaftMobilePopoverPlaceItem.BuiltIn -> {
                                                val entry = item.entry
                                                RaftMobileNavServerPopoverDestination(
                                                    modifier = Modifier.testTag(RaftMobilePlacesPopoverTags.gridPlaceTile(item.placeKey)),
                                                    label = pageLabels.getValue(entry),
                                                    onClick = { onPick(RaftServerMenuPick.Page(entry)) },
                                                    icon = {
                                                        RaftLucideIcon(
                                                            name = raftServerMenuEntryIcon(entry),
                                                            color = raftArgbHex(RaftColor.ForegroundMuted),
                                                            modifier = Modifier.size(20.dp),
                                                        )
                                                    },
                                                    attention = entry in model.attentionEntries,
                                                    attentionDescription = attentionDescription,
                                                    state = state,
                                                    key = raftServerMenuEntryKey(entry),
                                                    onLongClick = {
                                                        haptics.longPress()
                                                        editMode = true
                                                    },
                                                    onLongClickLabel = editNavBarLabel,
                                                )
                                            }
                                            is RaftMobilePopoverPlaceItem.App -> {
                                                val app = item.app
                                                val logoUrl = activeMobilePlaces.resolveAppIconUrl(app.iconUrl)
                                                val monochromeIconUrl =
                                                    activeMobilePlaces.resolveAppIconUrl(app.monochromeIconUrl)
                                                RaftMobileNavServerPopoverDestination(
                                                    modifier = Modifier.testTag(RaftMobilePlacesPopoverTags.gridPlaceTile(item.placeKey)),
                                                    label = app.name,
                                                    onClick = {
                                                        state.dismiss()
                                                        activeMobilePlaces.onPickAppPlace(app)
                                                    },
                                                    icon = {
                                                        RaftAppPlaceIcon(
                                                            name = app.name,
                                                            logoUrl = logoUrl,
                                                            monochromeIconUrl = monochromeIconUrl,
                                                            ink = RaftColor.ForegroundMuted,
                                                            glyphSize = 20.dp,
                                                            logoSize = RaftAvatarSize.Xs,
                                                        )
                                                    },
                                                    // Kirby spec: third-party Apps carry no unread badge or attention dot.
                                                    attention = false,
                                                    attentionDescription = null,
                                                    state = state,
                                                    key = item.placeKey,
                                                    onLongClick = {
                                                        haptics.longPress()
                                                        editMode = true
                                                    },
                                                    onLongClickLabel = editNavBarLabel,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            val gridEntries =
                                if (activeMobilePlaces != null) {
                                    entries.filterNot { it == RaftServerMenuEntry.Settings }
                                } else {
                                    entries
                                }
                            if (gridEntries.isNotEmpty()) {
                                RaftMobileNavServerPopoverSeparator()
                                RaftMobileNavServerPopoverDestinations(
                                    modifier =
                                        if (activeMobilePlaces != null) {
                                            Modifier.testTag(RaftMobilePlacesPopoverTags.PLACES_GRID)
                                        } else {
                                            Modifier
                                        },
                                    columns =
                                        if (activeMobilePlaces != null) {
                                            gridEntries.size.coerceIn(1, AppShellPhoneMoreGridColumns)
                                        } else {
                                            null
                                        },
                                ) {
                                    gridEntries.forEach { entry ->
                                        val canLongPressToEdit = activeMobilePlaces != null
                                        RaftMobileNavServerPopoverDestination(
                                            label = pageLabels.getValue(entry),
                                            onClick = { onPick(RaftServerMenuPick.Page(entry)) },
                                            icon = {
                                                RaftLucideIcon(
                                                    name = raftServerMenuEntryIcon(entry),
                                                    color = raftArgbHex(RaftColor.ForegroundMuted),
                                                    modifier = Modifier.size(20.dp),
                                                )
                                            },
                                            attention = entry in model.attentionEntries,
                                            attentionDescription = attentionDescription,
                                            state = state,
                                            key = raftServerMenuEntryKey(entry),
                                            onLongClick =
                                                if (canLongPressToEdit) {
                                                    {
                                                        haptics.longPress()
                                                        editMode = true
                                                    }
                                                } else {
                                                    null
                                                },
                                            onLongClickLabel = if (canLongPressToEdit) editNavBarLabel else null,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * A server's unread count in the popover and whether it is muted: the number the Home switcher
 * shows (exact Activity unread, else the broader fallback), or null for none.
 */
internal fun raftServerMenuUnreadCount(server: RaftServerSwitcherItem): Pair<Int, Boolean>? {
    val presentation = homeServerSwitcherBadgePresentation(server)
    if (presentation.kind == HomeServerSwitcherBadgeKind.None) return null
    val count =
        when (presentation.kind) {
            HomeServerSwitcherBadgeKind.ActivityNumber -> server.activityUnreadCount?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0
            else -> server.broaderUnreadCount
        }
    return if (count > 0) count to presentation.muted else null
}

/** The popover's page icons: the ones their old More rows (or phone bar tabs) wore. */
internal fun raftServerMenuEntryIcon(entry: RaftServerMenuEntry): RaftLucideIconName =
    when (entry) {
        RaftServerMenuEntry.Home -> RaftLucideIconName.House
        RaftServerMenuEntry.Activity -> RaftLucideIconName.Activity
        RaftServerMenuEntry.Tasks -> RaftLucideIconName.ListTodo
        RaftServerMenuEntry.Search -> RaftLucideIconName.Search
        RaftServerMenuEntry.Artifacts -> RaftLucideIconName.Artifact
        RaftServerMenuEntry.Members -> RaftLucideIconName.Users
        RaftServerMenuEntry.Computers -> RaftLucideIconName.Monitor
        RaftServerMenuEntry.Apps -> RaftLucideIconName.Blocks
        RaftServerMenuEntry.Settings -> RaftLucideIconName.Settings
    }
