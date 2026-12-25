package build.raft.app.shell

import build.raft.designsystem.tokens.RaftUiComponentTokens
import build.raft.designsystem.components.raftAppRailMetricsFor
import build.raft.app.resources.*
import build.raft.app.settings.AppShellRailSearchKey
import build.raft.app.settings.iconName
import build.raft.app.thread.icon
import build.raft.app.thread.key
import build.raft.app.visibleHomeNotifications
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import build.raft.app.HomeNotificationSecurityMarker
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.ServerSwitcherAvatarTile
import build.raft.app.get
import build.raft.app.hasHomeSecurityAlert
import build.raft.app.hasUnreadHomeNotifications
import build.raft.app.iconName
import build.raft.app.localized
import build.raft.app.members.iconName
import build.raft.app.members.localized
import build.raft.app.raftArgbHex
import build.raft.designsystem.components.RaftAppRailDefaults
import build.raft.designsystem.components.RaftAppRailMetrics
import build.raft.designsystem.components.raftAppRailCompact
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import build.raft.designsystem.components.RaftAppRailItem
import build.raft.designsystem.components.RaftAvatarAttentionLight
import build.raft.designsystem.components.RaftAvatarBadgeBox
import build.raft.designsystem.components.RaftAvatarBadgePosition
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftPressSurface
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.components.raftPointerHover
import build.raft.designsystem.components.raftStateOverlay
import build.raft.designsystem.components.rememberRaftStateOverlay
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.components.rememberRaftInteractionSource

// iPhone Duo's inner screen is the apps' desktop mode without the top bar (raft-design #859,
// page-structure "Foldable phones" > "The inner screen"): the rail takes what the top bar held.
// The rail header's workspace tile is the server switcher, Search is a rail destination and the
// bell sits in the rail's footer (raft-ui AppRail without the top bar).

/**
 * The wide layout drops its top bar for the rail's header and footer: on iPhone Duo's inner screen
 * while the rail shows, held sideways (the side-column posture) or upright (the host's
 * `display == duoInner`, no column). Off Duo (iPad, Android tablets, the Compose desktop app) the
 * top bar stays.
 */
@Composable
internal fun raftAppRailWithoutTopBar(navRailActive: Boolean): Boolean =
    navRailActive && LocalRaftSideColumnPosture.current.let { it.sideColumn || it.duoInner }

/**
 * Pure rule for iPhone Duo inner screen held landscape (#4581 pt1 / dm:@artin:#125 & #127 /
 * Kirby #proj-mobile:7ac7017e): when the window is in wide dual-pane layout AND the iOS system
 * keeps a vertical bar AND the host provides a native system tab bar, drop the left Compose
 * `RaftAppRail` and reuse the system Liquid Glass tab bar inside the vertical bar so outer and
 * inner landscape share one unified navigation strip and list + conversation get the full width.
 */
internal fun raftDuoWideUsesVerticalTabBar(
    navRailActive: Boolean,
    sideColumn: Boolean,
    hasNativeTabBar: Boolean,
): Boolean = navRailActive && sideColumn && hasNativeTabBar

/**
 * Whether the enclosing app shell is using iPhone Duo's inner-landscape system vertical tab bar in
 * place of the left Compose rail ([raftDuoWideUsesVerticalTabBar]).
 *
 * Embedded tab child pages rendered via `RaftChildPage` receive a `null`
 * [LocalRaftNativeTabBarBridge] (so they never claim ownership of the host tab bar), so child
 * pages inherit this state instead of probing [raftNativeTabBarBridge] directly.
 */
internal val LocalRaftDuoWideVerticalTabs = staticCompositionLocalOf { false }

/** [raftDuoWideUsesVerticalTabBar] for the current composition. */
@Composable
internal fun raftDuoWideUsesVerticalTabBar(navRailActive: Boolean): Boolean =
    raftDuoWideUsesVerticalTabBar(
        navRailActive = navRailActive,
        sideColumn = LocalRaftSideColumnPosture.current.sideColumn,
        hasNativeTabBar = raftNativeTabBarBridge() != null,
    )

internal data class RaftDuoSidebarToggleDisplay(
    val enabled: Boolean,
    val showExpandedIcon: Boolean,
)

/**
 * Pure presentation rule for the iPhone Duo inner-landscape sidebar toggle button: when the active
 * tab has a collapsible list column (`sidebarCollapsible`), the button stays fixed in slot 2 so
 * controls never jump vertically; when no detail pane is open (`!sidebarCanCollapse`, `#4394`
 * keeps the list shown), it is disabled and keeps the collapse icon instead of falsely flipping on
 * tap without collapsing the list.
 */
internal fun raftDuoSidebarToggleDisplay(
    sidebarCollapsible: Boolean,
    sidebarCanCollapse: Boolean,
    sidebarHidden: Boolean,
): RaftDuoSidebarToggleDisplay? {
    if (!sidebarCollapsible) return null
    return RaftDuoSidebarToggleDisplay(
        enabled = sidebarCanCollapse,
        showExpandedIcon = sidebarCanCollapse && sidebarHidden,
    )
}

/**
 * Registers iPhone Duo inner-landscape shell controls in the system vertical bar (Kirby
 * #proj-mobile:7ac7017e):
 * 1. Wide navigation history Back fixed in slot 1 (`fallbackBack`, disabled when `!canGoBack`).
 * 2. Sidebar collapse toggle (`PanelLeftClose` / `PanelLeftOpen`, SF Symbol `sidebar.left`)
 *    directly under Back (`leadingActions`), before the active conversation's page actions;
 *    disabled when no detail pane is open (`!sidebarCanCollapse`) so tapping it never flips its
 *    icon without collapsing the list (`#4394`).
 * 3. Home's notification bell (`trailingActions`) only while Home is the active destination.
 */
@Composable
internal fun RaftDuoWideVerticalBarControls(
    canGoBack: Boolean,
    onBack: () -> Unit,
    sidebarCollapsible: Boolean,
    sidebarCanCollapse: Boolean = sidebarCollapsible,
    sidebarHidden: Boolean,
    onToggleSidebar: () -> Unit,
    showHomeBell: Boolean,
    notifications: List<build.raft.app.RaftHomeNotificationItem>,
    onToggleBell: () -> Unit,
) {
    raftSideColumnFallbackBack(
        raftSideColumnBackAction(
            onBack = onBack,
            enabled = canGoBack,
        )
    )
    val toggleDisplay = raftDuoSidebarToggleDisplay(sidebarCollapsible, sidebarCanCollapse, sidebarHidden)
    val toggleAction =
        toggleDisplay?.let { display ->
            raftSideColumnLucideAction(
                id = "duo-sidebar-toggle",
                label = stringResource(if (display.showExpandedIcon) Res.string.rail_expand_sidebar else Res.string.rail_collapse_sidebar),
                icon = if (display.showExpandedIcon) RaftLucideIconName.PanelLeftOpen else RaftLucideIconName.PanelLeftClose,
                onClick = onToggleSidebar,
                enabled = display.enabled,
                priority = 100,
            )
        }
    raftSideColumnLeadingActions(listOfNotNull(toggleAction))
    val bellAction =
        if (showHomeBell) {
            build.raft.app.homeSideColumnBellAction(
                notifications = notifications,
                priority = 0,
                onToggle = onToggleBell,
            )
        } else {
            null
        }
    raftSideColumnTrailingActions(listOfNotNull(bellAction))
}

/**
 * The rail header's workspace tile (raft-ui AppRail `AppRailHeader` with the docs' app-owned
 * server button): the current server's 40dp avatar tile, ink with its initial in yellow when it
 * has no image. It is the one server entry and opens the server panel ([onClick]). The attention
 * light shows when another server has unread items, the server tab's rule
 * ([appShellServerTabShowsAttention]). The tile is an ink sticker: while the panel is [open], under
 * a press, and under a mouse or trackpad (never a finger), it lays `sticker-ink-medium` (6% paper)
 * over its whole face, image avatars too (raft-design #875, States "Medium on an ink sticker";
 * Kirby 10-28). A mouse over it, or a touch long press, shows the server's name in a tooltip
 * beside the rail ([tooltip] = false leaves it out: Robolectric captures, whose paused looper
 * never settles a tooltip popup opened by their mouse hover).
 */
@Composable
internal fun RaftAppRailServerTile(
    model: RaftServerMenuModel,
    open: Boolean,
    onClick: () -> Unit,
    tooltip: Boolean = true,
) {
    val source = rememberRaftInteractionSource()
    // `sticker-ink-medium` under a mouse or trackpad (never a finger), a press, or while open.
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Medium, surface = RaftPressSurface.InkSticker, highlighted = open)
    val server = model.currentServer
    val attention = appShellServerTabShowsAttention(model)
    val label = stringResource(Res.string.server_tab_a11y_label, server.name)
    val actionLabel = stringResource(Res.string.server_tab_switch_action)
    val otherUnreadDescription = stringResource(Res.string.home_server_switcher_other_unread)
    // The rail's item square: 40dp, 36dp in a compact (short-window) rail; in a 48dp header (the short head, a wide
    // window by touch) the compact rail's 36dp, so it keeps 6dp above and below as there (artin, #wg-mobile-sync:#265).
    val railMetrics = RaftAppRailDefaults.metrics
    val itemSize =
        if (railMetrics.headerHeight <= RaftUiComponentTokens.Touch.headerHeightShort) {
            minOf(railMetrics.itemSize, RaftUiComponentTokens.Touch.railItemShort)
        } else {
            railMetrics.itemSize
        }
    // The server's name beside the rail under a mouse, or on a touch long press (which then doesn't
    // open the panel), as the web strip's avatars name theirs (WorkspaceStripButton).
    val tile: @Composable () -> Unit = {
        RaftAvatarBadgeBox(
            size = RaftAvatarSize.Md,
            position = RaftAvatarBadgePosition.TopRight,
            modifier =
                Modifier
                    .size(itemSize)
                    .raftPointerHover(source)
                    // raw-click: the tile draws its own state overlay over the face (ink-sticker tier, held
                    // while its menu is open) from this source; raftClickable's would sit behind it.
                    .clickable(
                        interactionSource = source,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = actionLabel,
                        onClick = onClick,
                    )
                    .semantics {
                        contentDescription = label
                        if (attention) stateDescription = otherUnreadDescription
                    },
            badge = {
                if (attention) {
                    RaftAvatarAttentionLight(RaftAvatarSize.Md, cutout = RaftTheme.colors.layerFrame)
                }
            },
        ) {
            ServerSwitcherAvatarTile(server, size = itemSize)
            Box(Modifier.matchParentSize().raftStateOverlay(overlay, RaftRadius.Sticker))
        }
    }
    if (tooltip) RaftTooltip(text = server.name) { tile() } else tile()
}

/**
 * The bell in the rail's footer (raft-ui AppRail: notifications before help and settings when
 * there is no top bar): a rail item with the attention pixel while there are notifications. It
 * toggles the same notification popover as the top bar's bell ([RaftAppShellTopBarState]).
 */
@Composable
internal fun RaftAppRailNotificationBell(
    state: RaftAppShellTopBarState,
    onToggle: () -> Unit,
) {
    val visible = remember(state.notifications) { state.notifications.visibleHomeNotifications() }
    val unreadCount = visible.count { it.unread }
    val securityAlert = visible.hasHomeSecurityAlert()
    val securityAlertLabel = Res.string.home_notification_center_security_alert.format(listOf(visible.size)).localized()
    val attentionDescription =
        if (securityAlert) securityAlertLabel else when (unreadCount) {
            0 -> null
            1 -> Res.string.home_notification_center_item_count_one.format(listOf(1)).localized()
            else -> Res.string.home_notification_center_item_count_many.format(listOf(unreadCount)).localized()
        }
    RaftAppRailItem(
        label = stringResource(Res.string.home_notification_center_title),
        selected = false,
        onClick = {
            onToggle()
            state.bellOpen.value = !state.bellOpen.value
        },
        icon = { ink ->
            Box(Modifier.size(RaftAppRailDefaults.IconSize)) {
                RaftLucideIcon(
                    name = RaftLucideIconName.Bell,
                    color = raftArgbHex(ink),
                    modifier = Modifier.size(RaftAppRailDefaults.IconSize),
                )
                // A security alert: the shield marker instead of the attention pixel (web #12295).
                if (securityAlert) HomeNotificationSecurityMarker(Modifier.align(Alignment.TopEnd))
            }
        },
        attention = visible.hasUnreadHomeNotifications() && !securityAlert,
        attentionDescription = attentionDescription,
    )
}

/** The rail's width with its seam: the rail's popovers open past it, 8dp (the popover gap) beyond. */
internal val RaftAppRailOuterWidth: Dp
    @Composable get() = raftAppRailWindowMetrics().width + RaftStroke.Hairline

/**
 * The rail's metrics for this window, by the rail's own rule ([raftAppRailMetricsFor]: compact
 * under a fine pointer, else by [raftAppRailCompact] on the window height): for what sits beside the rail outside its composition (its popovers), where
 * [RaftAppRailDefaults.metrics] would read the regular size.
 */
@Composable
internal fun raftAppRailWindowMetrics(): RaftAppRailMetrics {
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    return raftAppRailMetricsFor(windowHeight)
}

/** A popover's gap from the rail's seam and from the window's edge (raft-ui `sideOffset` 8). */
internal val RaftAppRailPopoverGap = 8.dp

/**
 * The rail's destinations without the top bar: Search first (raft-ui AppRail without the top bar),
 * then [items]. While Search is open ([searchOpen], the shell's inline Search over the current tab)
 * it is the selected one and nothing else is.
 */
internal fun appShellRailItemsWithSearch(
    items: List<RaftBottomTabItemPayload>,
    searchLabel: String,
    searchOpen: Boolean,
): List<RaftBottomTabItemPayload> =
    listOf(
        RaftBottomTabItemPayload(
            key = AppShellRailSearchKey,
            label = searchLabel,
            iconName = RaftNavPresentation.Rail.iconOf(RaftAppDestination.Search).lucide,
            selected = searchOpen,
        )
    ) + items.map { if (searchOpen) it.copy(selected = false) else it }
