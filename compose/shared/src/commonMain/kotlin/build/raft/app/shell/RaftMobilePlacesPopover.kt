package build.raft.app.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key as keyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import build.raft.app.RaftAppEntryRequest
import build.raft.app.RaftBackHandler
import build.raft.app.RaftCachedImage
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.MobilePlacesPatchField
import build.raft.app.data.RaftRailAppPlacePrefix
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.artifactWebUrl
import build.raft.app.data.clampWireRaftMobileBarCount
import build.raft.app.data.resolveAppLinkIconUrl
import build.raft.app.raftAppEntryOriginOf
import build.raft.app.raftArgbHex
import build.raft.app.rememberRaftArtifactOpener
import build.raft.app.resources.*
import build.raft.app.thread.RaftConnectedAppLogo
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftMobileNavServerPopoverGroup
import build.raft.designsystem.components.RaftMobileNavServerPopoverRow
import build.raft.designsystem.components.RaftMobileNavServerPopoverSeparator
import build.raft.designsystem.components.RaftMobileNavServerPopoverState
import build.raft.designsystem.components.RaftReorderDefaults
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.haptics.rememberRaftHaptics
import build.raft.designsystem.motion.RaftMotion
import build.raft.designsystem.motion.rememberRaftReducedMotion
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import coil3.compose.AsyncImagePainter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Test tags for the upgraded phone Server Tab Popover (`tab_bar_places_v0`). */
internal object RaftMobilePlacesPopoverTags {
    const val SERVER_LIST = "mobile_places_server_list"
    const val RECENTLY_USED_SECTION = "mobile_places_recently_used_section"
    const val RECENTLY_USED_LIST = "mobile_places_recently_used_list"
    const val ACTION_GROUP = "mobile_places_action_group"
    const val EDIT_BUTTON = "mobile_places_edit_button"
    const val SETTINGS_ACTION_ROW = "mobile_places_settings_action_row"
    const val PLACES_GRID = "mobile_places_places_grid"
    const val EDIT_SURFACE = "mobile_places_edit_surface"
    const val EDIT_RESET_BUTTON = "mobile_places_edit_reset"
    const val EDIT_DONE_BUTTON = "mobile_places_edit_done"
    const val EDIT_TAB_BAR_GRID = "mobile_places_edit_tab_bar_grid"
    const val EDIT_MORE_GRID = "mobile_places_edit_more_grid"
    const val EDIT_DROP_PLACEHOLDER = "mobile_places_edit_drop_placeholder"
    const val EDIT_DRAG_OVERLAY = "mobile_places_edit_drag_overlay"

    fun gridPlaceTile(placeId: String): String = "mobile_places_grid_$placeId"
    fun tabTile(placeId: String): String = "mobile_places_edit_tab_$placeId"
    fun moreTile(placeId: String): String = "mobile_places_edit_more_$placeId"
    fun removeBadge(placeId: String): String = "mobile_places_edit_remove_$placeId"
    fun addBadge(placeId: String): String = "mobile_places_edit_add_$placeId"
}

/**
 * Configuration passed to [RaftAppServerMenuOverlay] when `tab_bar_places_v0` is enabled on a
 * phone (`BottomBar` anchor). Null when the flag is OFF, on wide screens, or on Desktop Compose
 * so the legacy popover remains 100% unchanged.
 */
internal data class RaftServerMenuMobilePlacesConfig(
    val mobilePlaces: List<RaftRailPlace>?,
    val artifactsEnabled: Boolean,
    val isGuest: Boolean,
    val appsEnabled: Boolean = false,
    val recentlyUsed: List<MobileRecentlyUsedEntry>,
    val resolveAppIconUrl: (String?) -> String?,
    val tabBarPlaceCount: Int = AppShellPhoneDefaultPlaceTabs,
    val phoneTabKeys: List<String>? = null,
    val initialEditMode: Boolean = false,
    val onInitialEditModeConsumed: () -> Unit = {},
    val onPickRecent: (MobileRecentlyUsedEntry) -> Unit,
    val onPickAppPlace: (RaftRailPlaceApp) -> Unit = {},
    val onSaveOrder: (List<String>) -> Unit,
    val onSaveTabCount: (Int) -> Unit = {},
    /** Atomic commit of both `mobilePlaces` and `mobileBarCount` in one PATCH when supplied. */
    val onSaveEdit: ((orderedVisibleIds: List<String>, tabBarCount: Int) -> Unit)? = null,
    val onResetToDefault: () -> Unit,
    /** Triggered whenever Edit navigation bar opens so the store refreshes latest installed Apps. */
    val onEnterEditMode: () -> Unit = {},
)

/**
 * Builds the [RaftServerMenuMobilePlacesConfig] for the phone Server Tab Popover outside
 * `RaftAppShellReadyContent` so `SettingsHomePage.kt` stays small and respects JVM method budgets.
 * Returns null whenever `tab_bar_places_v0` is OFF, on Desktop Compose, or on wide layouts.
 */
@Composable
internal fun rememberRaftServerMenuMobilePlacesConfig(
    mobilePlacesShell: AppShellMobilePlacesShellState,
    navRailActive: Boolean,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    readyAccountId: String?,
    readyServerId: String?,
    linkNavigator: RaftLinkNavigator,
    scope: CoroutineScope,
    initialEditMode: Boolean,
    onInitialEditModeConsumed: () -> Unit,
    log: (String) -> Unit,
): RaftServerMenuMobilePlacesConfig? {
    val active = mobilePlacesShell.enabled && !mobilePlacesShell.isDesktopHost && !navRailActive
    if (!active) return null
    val recentMap by sharedStores.mobileRecentlyUsedStore.state.collectAsState()
    val artifactOpener =
        rememberRaftArtifactOpener(storeScope = storeScope) { target ->
            linkNavigator.open(artifactWebUrl(sharedStores.apiEnvironmentStore.current().webUrl, target))
        }
    val onBarPlaceKeys =
        remember(mobilePlacesShell.activePhoneTabKeys) {
            mobilePlacesShell.activePhoneTabKeys
                .mapNotNull { key ->
                    raftMobilePlaceKeyForShellTab(key)
                        ?: key.takeIf { it.startsWith(RaftRailAppPlacePrefix, ignoreCase = true) }
                }
                .toSet()
        }
    val recentItems =
        remember(recentMap, readyAccountId, readyServerId, onBarPlaceKeys) {
            sharedStores.mobileRecentlyUsedStore.recentItems(
                accountId = readyAccountId,
                serverId = readyServerId,
                excludedPlaceKeys = onBarPlaceKeys,
            )
        }
    val resolveAppIconUrl: (String?) -> String? = { icon ->
        icon?.let { resolveAppLinkIconUrl(it, sharedStores.apiEnvironmentStore.current().apiBaseUrl) }
    }
    return RaftServerMenuMobilePlacesConfig(
        mobilePlaces = mobilePlacesShell.activeSnapshot?.mobilePlaces,
        artifactsEnabled = mobilePlacesShell.artifactsEnabled,
        isGuest = mobilePlacesShell.isGuest,
        appsEnabled = mobilePlacesShell.appsEnabled,
        recentlyUsed = recentItems,
        resolveAppIconUrl = resolveAppIconUrl,
        tabBarPlaceCount = mobilePlacesShell.placeTabCount,
        phoneTabKeys = mobilePlacesShell.activePhoneTabKeys,
        initialEditMode = initialEditMode,
        onInitialEditModeConsumed = onInitialEditModeConsumed,
        onPickRecent = { entry ->
            val serverId = readyServerId?.takeIf { it.isNotBlank() }
            when (entry) {
                is MobileRecentlyUsedEntry.Artifact -> {
                    log("app_shell_server_menu_recent_pick kind=artifact id=${entry.id}")
                    sharedStores.mobileRecentlyUsedStore.recordArtifact(
                        accountId = readyAccountId,
                        serverId = serverId,
                        artifactId = entry.id,
                        title = entry.title,
                    )
                    artifactOpener.open(
                        target = ArtifactLinkTarget(entry.id),
                        header = null,
                        source = "mobile_server_panel_recent",
                    )
                }
                is MobileRecentlyUsedEntry.App -> {
                    log("app_shell_server_menu_recent_pick kind=app clientId=${entry.clientId}")
                    sharedStores.mobileRecentlyUsedStore.recordApp(
                        accountId = readyAccountId,
                        serverId = serverId,
                        clientId = entry.clientId,
                        name = entry.name,
                        iconUrl = entry.iconUrl,
                        homepageUrl = entry.homepageUrl,
                    )
                    val scopeOrigin = raftAppEntryOriginOf(entry.homepageUrl)
                    if (scopeOrigin != null) {
                        linkNavigator.openAppEntry(
                            entry.homepageUrl,
                            RaftAppEntryRequest(
                                scopeOrigin = scopeOrigin,
                                appName = entry.name,
                                preferredServerId = serverId,
                                appLogoUrl = resolveAppIconUrl(entry.iconUrl),
                                appClientId = entry.clientId,
                                appHomepageUrl = entry.homepageUrl,
                            ),
                        )
                    } else {
                        linkNavigator.open(entry.homepageUrl)
                    }
                }
                is MobileRecentlyUsedEntry.Link -> {
                    log("app_shell_server_menu_recent_pick kind=link url=${entry.url}")
                    sharedStores.mobileRecentlyUsedStore.recordLink(
                        accountId = readyAccountId,
                        serverId = serverId,
                        url = entry.url,
                        title = entry.title,
                        faviconUrl = entry.faviconUrl,
                    )
                    linkNavigator.open(
                        rawUrl = entry.url,
                        title = entry.title,
                        faviconUrl = entry.faviconUrl,
                    )
                }
            }
        },
        onPickAppPlace = { app ->
            val serverId = readyServerId?.takeIf { it.isNotBlank() }
            if (serverId != null && !mobilePlacesShell.store.isFresh(serverId)) {
                mobilePlacesShell.store.reloadAsync(serverId)
            }
            appShellOpenMobileAppPlace(
                app = app,
                accountId = readyAccountId,
                serverId = serverId,
                resolveAppIconUrl = resolveAppIconUrl,
                recentlyUsedStore = sharedStores.mobileRecentlyUsedStore,
                linkNavigator = linkNavigator,
                log = log,
                source = "server_menu_places_grid",
            )
        },
        onSaveOrder = { visibleOrder ->
            val serverId = readyServerId?.takeIf { it.isNotBlank() }
            if (serverId != null) {
                log("app_shell_mobile_places_edit_save serverId=$serverId count=${visibleOrder.size}")
                scope.launch { mobilePlacesShell.store.saveOrder(serverId, visibleOrder) }
            }
        },
        onSaveTabCount = { tabCount ->
            val serverId = readyServerId?.takeIf { it.isNotBlank() }
            if (serverId != null) {
                sharedStores.mobilePhoneTabCountStore.setTabCount(
                    accountId = readyAccountId,
                    serverId = serverId,
                    count = clampWireRaftMobileBarCount(tabCount),
                    maxCount = AppShellPhoneMaxPlaceTabs,
                )
            }
        },
        onSaveEdit = { visibleOrder, tabCount ->
            val serverId = readyServerId?.takeIf { it.isNotBlank() }
            if (serverId != null) {
                val wireBarCount = clampWireRaftMobileBarCount(tabCount)
                log("app_shell_mobile_places_edit_save serverId=$serverId count=${visibleOrder.size} barCount=$wireBarCount")
                sharedStores.mobilePhoneTabCountStore.setTabCount(
                    accountId = readyAccountId,
                    serverId = serverId,
                    count = wireBarCount,
                    maxCount = AppShellPhoneMaxPlaceTabs,
                )
                scope.launch {
                    mobilePlacesShell.store.saveOrder(
                        serverId = serverId,
                        keys = visibleOrder,
                        mobileBarCount = MobilePlacesPatchField.Set(wireBarCount),
                    )
                }
            }
        },
        onResetToDefault = {
            val serverId = readyServerId?.takeIf { it.isNotBlank() }
            if (serverId != null) {
                log("app_shell_mobile_places_edit_reset serverId=$serverId")
                sharedStores.mobilePhoneTabCountStore.resetServer(
                    accountId = readyAccountId,
                    serverId = serverId,
                )
                scope.launch { mobilePlacesShell.store.reset(serverId) }
            }
        },
        onEnterEditMode = {
            val serverId = readyServerId?.takeIf { it.isNotBlank() }
            if (serverId != null) {
                mobilePlacesShell.store.reloadAsync(serverId)
            }
        },
    )
}

/** Load lifecycle of a [MobileRecentlyUsedEntry.Link] favicon image. */
internal enum class RecentlyUsedLinkFaviconState {
    None,
    Loading,
    Loaded,
    Failed,
}

/** Platform-neutral image painter event for [reduceRecentlyUsedLinkFaviconState]. */
internal enum class RecentlyUsedLinkFaviconPainterEvent {
    Loading,
    Success,
    Error,
}

internal fun AsyncImagePainter.State.toRecentlyUsedLinkFaviconPainterEvent(): RecentlyUsedLinkFaviconPainterEvent =
    when (this) {
        is AsyncImagePainter.State.Success -> RecentlyUsedLinkFaviconPainterEvent.Success
        is AsyncImagePainter.State.Error -> RecentlyUsedLinkFaviconPainterEvent.Error
        is AsyncImagePainter.State.Loading,
        AsyncImagePainter.State.Empty -> RecentlyUsedLinkFaviconPainterEvent.Loading
    }

internal fun initialRecentlyUsedLinkFaviconState(faviconUrl: String?): RecentlyUsedLinkFaviconState =
    if (faviconUrl.isNullOrBlank()) RecentlyUsedLinkFaviconState.None else RecentlyUsedLinkFaviconState.Loading

internal fun reduceRecentlyUsedLinkFaviconState(
    faviconUrl: String?,
    event: RecentlyUsedLinkFaviconPainterEvent,
): RecentlyUsedLinkFaviconState =
    if (faviconUrl.isNullOrBlank()) {
        RecentlyUsedLinkFaviconState.None
    } else {
        when (event) {
            RecentlyUsedLinkFaviconPainterEvent.Success -> RecentlyUsedLinkFaviconState.Loaded
            RecentlyUsedLinkFaviconPainterEvent.Error -> RecentlyUsedLinkFaviconState.Failed
            RecentlyUsedLinkFaviconPainterEvent.Loading -> RecentlyUsedLinkFaviconState.Loading
        }
    }

internal fun reduceRecentlyUsedLinkFaviconState(
    faviconUrl: String?,
    painterState: AsyncImagePainter.State,
): RecentlyUsedLinkFaviconState =
    reduceRecentlyUsedLinkFaviconState(faviconUrl, painterState.toRecentlyUsedLinkFaviconPainterEvent())

internal fun recentlyUsedLinkShowsFallbackIcon(state: RecentlyUsedLinkFaviconState): Boolean =
    state != RecentlyUsedLinkFaviconState.Loaded

internal fun recentlyUsedLinkShowsFaviconImage(
    faviconUrl: String?,
    state: RecentlyUsedLinkFaviconState,
): Boolean =
    !faviconUrl.isNullOrBlank() && state != RecentlyUsedLinkFaviconState.Failed

@Composable
private fun RaftMobileRecentlyUsedLinkIcon(
    faviconUrl: String?,
) {
    val colors = RaftTheme.colors
    val normalizedFaviconUrl = faviconUrl?.trim()?.takeIf { it.isNotEmpty() }
    var imageState by remember(normalizedFaviconUrl) {
        mutableStateOf(initialRecentlyUsedLinkFaviconState(normalizedFaviconUrl))
    }
    Box(
        modifier = Modifier.size(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (recentlyUsedLinkShowsFallbackIcon(imageState)) {
            RaftLucideIcon(
                name = RaftLucideIconName.Globe,
                color = raftArgbHex(colors.foregroundMuted),
                modifier = Modifier.size(16.dp),
            )
        }
        if (recentlyUsedLinkShowsFaviconImage(normalizedFaviconUrl, imageState)) {
            key(normalizedFaviconUrl) {
                RaftCachedImage(
                    source = normalizedFaviconUrl,
                    contentDescription = null,
                    modifier =
                        Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(3.dp)),
                    contentScale = ContentScale.Crop,
                    onImageStateChange = { state ->
                        imageState = reduceRecentlyUsedLinkFaviconState(normalizedFaviconUrl, state)
                    },
                )
            }
        }
    }
}

/**
 * "Recently used" section at the very top of the phone Server Tab Popover (`#proj-mobile:#431`,
 * `#proj-mobile:#443`): omitted completely (including its trailing separator) when [items] is
 * empty; shows up to [MOBILE_RECENTLY_USED_MAX_ENTRIES] (10) rows (Artifact, Raft App, or external
 * Link favicon + single-line title), capped to [MOBILE_RECENTLY_USED_VISIBLE_ROWS] (4) visible
 * rows with vertical scrolling when more than 4 entries are present.
 */
@Composable
internal fun RaftMobilePlacesRecentlyUsedSection(
    items: List<MobileRecentlyUsedEntry>,
    state: RaftMobileNavServerPopoverState,
    resolveAppIconUrl: (String?) -> String?,
    onPick: (MobileRecentlyUsedEntry) -> Unit,
) {
    val shown = items.distinctBy { it.placeKey }.take(MOBILE_RECENTLY_USED_MAX_ENTRIES)
    if (shown.isEmpty()) return
    val colors = RaftTheme.colors
    val density = LocalDensity.current
    val singleLineRowHeight =
        maxOf(
            RaftTheme.sizes.optionHeight,
            with(density) { RaftTheme.typography.callout.lineHeight.toDp() },
        )
    val scrollState = rememberScrollState()
    val rowsModifier =
        Modifier
            .testTag(RaftMobilePlacesPopoverTags.RECENTLY_USED_LIST)
            .fillMaxWidth()
            .then(
                if (shown.size > MOBILE_RECENTLY_USED_VISIBLE_ROWS) {
                    Modifier
                        .heightIn(max = singleLineRowHeight * MOBILE_RECENTLY_USED_VISIBLE_ROWS)
                        .verticalScroll(scrollState)
                } else {
                    Modifier
                },
            )
    RaftMobileNavServerPopoverGroup(modifier = Modifier.testTag(RaftMobilePlacesPopoverTags.RECENTLY_USED_SECTION)) {
        RaftText(
            text = stringResource(Res.string.server_panel_recently_used),
            style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold),
            color = colors.foregroundMuted,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
        Column(modifier = rowsModifier) {
            shown.forEach { entry ->
                key(entry.placeKey) {
                    RaftMobileNavServerPopoverRow(
                        label = entry.title,
                        onClick = {
                            state.dismiss()
                            onPick(entry)
                        },
                        leading = {
                            when (entry) {
                                is MobileRecentlyUsedEntry.Artifact -> {
                                    RaftLucideIcon(
                                        name = RaftLucideIconName.Artifact,
                                        color = raftArgbHex(colors.foregroundMuted),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                is MobileRecentlyUsedEntry.App -> {
                                    val logoUrl = resolveAppIconUrl(entry.iconUrl)
                                    if (logoUrl != null) {
                                        RaftConnectedAppLogo(
                                            name = entry.name,
                                            logoUrl = logoUrl,
                                            size = RaftAvatarSize.Xs,
                                        )
                                    } else {
                                        RaftLucideIcon(
                                            name = RaftLucideIconName.Blocks,
                                            color = raftArgbHex(colors.foregroundMuted),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                                is MobileRecentlyUsedEntry.Link -> {
                                    RaftMobileRecentlyUsedLinkIcon(
                                        faviconUrl = entry.faviconUrl ?: defaultMobileRecentlyUsedFaviconUrl(entry.url),
                                    )
                                }
                            }
                        },
                    )
                }
            }
        }
    }
    RaftMobileNavServerPopoverSeparator()
}

@Stable
private class MobilePlacesTileOffsetHolder {
    val animatable = Animatable(IntOffset.Zero, IntOffset.VectorConverter)
    var snappedFirst by mutableStateOf(false)
}

@Stable
private class MobilePlacesEditDragState {
    var surfaceCoordinates: LayoutCoordinates? = null
    var boardCoordinates: LayoutCoordinates? = null
    var geometry by mutableStateOf<MobilePlacesGridGeometry?>(null)
    var baseState by mutableStateOf<MobilePlacesEditState?>(null)
        private set
    var draggedPlaceId by mutableStateOf<String?>(null)
        private set
    var dragOriginOffset by mutableStateOf(IntOffset.Zero)
        private set
    var grabOffsetInTile by mutableStateOf(Offset.Zero)
        private set
    var draggedPointerRoot by mutableStateOf(Offset.Zero)
        private set
    var dragTileSize by mutableStateOf(Size.Zero)
        private set
    var hoverTarget by mutableStateOf<MobilePlacesDropTarget?>(null)
        private set
    var lockedMoreRows by mutableStateOf(0)
        private set

    // One-shot handoff so the released tile glides smoothly from its lifted floating coordinates
    // straight into the vacated placeholder slot (or back to its origin slot on cancel).
    private var dropStartPlaceId by mutableStateOf<String?>(null)
    private var dropStartBoardOffset by mutableStateOf(IntOffset.Zero)

    val tileOffsets = mutableMapOf<String, MobilePlacesTileOffsetHolder>()

    val isDragging: Boolean
        get() = draggedPlaceId != null

    fun preview(): MobilePlacesDragPreview? {
        val base = baseState ?: return null
        val placeId = draggedPlaceId ?: return null
        return base.liveDragPreview(placeId, hoverTarget)
    }

    fun peekDropStartOffset(placeId: String): IntOffset? =
        if (dropStartPlaceId == placeId) dropStartBoardOffset else null

    fun consumeDropStartOffset(placeId: String): IntOffset? {
        if (dropStartPlaceId != placeId) return null
        val offset = dropStartBoardOffset
        dropStartPlaceId = null
        return offset
    }

    fun startDrag(
        state: MobilePlacesEditState,
        placeId: String,
        grabRoot: Offset,
        pointerRoot: Offset,
        tileTopLeftRoot: Offset,
        tileSize: Size,
        originBoardOffset: IntOffset,
    ) {
        dropStartPlaceId = null
        baseState = state
        draggedPlaceId = placeId
        dragOriginOffset = originBoardOffset
        grabOffsetInTile =
            Offset(
                x = (grabRoot.x - tileTopLeftRoot.x).coerceIn(0f, tileSize.width.coerceAtLeast(1f)),
                y = (grabRoot.y - tileTopLeftRoot.y).coerceIn(0f, tileSize.height.coerceAtLeast(1f)),
            )
        draggedPointerRoot = pointerRoot
        dragTileSize = tileSize
        lockedMoreRows = mobilePlacesRowCount(state.moreIds.size, AppShellPhoneMoreGridColumns, minRows = 1)
        hoverTarget = state.slotOf(placeId)
    }

    /** Updates drag pointer against deterministic slot geometry; returns true when [hoverTarget] changes. */
    fun updateDrag(
        pointerRoot: Offset,
        outsideCancelMarginPx: Float,
    ): Boolean {
        val placeId = draggedPlaceId ?: return false
        val base = baseState ?: return false
        draggedPointerRoot = pointerRoot
        val boardCoords = boardCoordinates?.takeIf { it.isAttached } ?: return false
        val geo = geometry ?: return false
        val pointerLocal = pointerRoot - boardCoords.positionInRoot()
        val cardCenterLocal =
            Offset(
                x = pointerLocal.x - grabOffsetInTile.x + dragTileSize.width / 2f,
                y = pointerLocal.y - grabOffsetInTile.y + dragTileSize.height / 2f,
            )
        val next =
            resolveMobilePlacesInsertionTarget(
                pointerLocal = cardCenterLocal,
                baseState = base,
                draggedPlaceId = placeId,
                geometry = geo,
                outsideCancelMarginPx = outsideCancelMarginPx,
                moreDisplayRows = lockedMoreRows.coerceAtLeast(1),
            )
        val changed = next != hoverTarget
        hoverTarget = next
        val nextPreview = base.liveDragPreview(placeId, next)
        if (nextPreview != null) {
            val neededRows = mobilePlacesRowCount(nextPreview.state.moreIds.size, geo.moreColumns, minRows = 1)
            if (neededRows > lockedMoreRows) {
                lockedMoreRows = neededRows
            }
        }
        return changed
    }

    /** Finishes drag and returns the committed state if a valid drop occurred, or null on cancel/no-op. */
    fun endDrag(): MobilePlacesEditState? {
        val placeId = draggedPlaceId ?: return null
        val base = baseState
        val target = hoverTarget
        recordDropStart(placeId)
        val committed =
            if (base != null && target != null) {
                base.liveDragPreview(placeId, target)
                    ?.takeIf { !it.refused && it.state != base }
                    ?.state
            } else {
                null
            }
        clear()
        return committed
    }

    fun cancelDrag() {
        val placeId = draggedPlaceId ?: return
        recordDropStart(placeId)
        clear()
    }

    private fun recordDropStart(placeId: String) {
        val boardCoords = boardCoordinates?.takeIf { it.isAttached }
        if (boardCoords != null) {
            val localPointer = draggedPointerRoot - boardCoords.positionInRoot()
            dropStartPlaceId = placeId
            dropStartBoardOffset =
                IntOffset(
                    x = (localPointer.x - grabOffsetInTile.x).roundToInt(),
                    y = (localPointer.y - grabOffsetInTile.y).roundToInt(),
                )
        } else {
            dropStartPlaceId = null
        }
    }

    private fun clear() {
        baseState = null
        draggedPlaceId = null
        dragOriginOffset = IntOffset.Zero
        grabOffsetInTile = Offset.Zero
        draggedPointerRoot = Offset.Zero
        dragTileSize = Size.Zero
        hoverTarget = null
        lockedMoreRows = 0
    }
}

private sealed interface MobilePlacesBoardChildId {
    data object TabBarHeader : MobilePlacesBoardChildId
    data object TabBarBounds : MobilePlacesBoardChildId
    data object Divider : MobilePlacesBoardChildId
    data object MoreHeader : MobilePlacesBoardChildId
    data object MoreBounds : MobilePlacesBoardChildId
    data object Placeholder : MobilePlacesBoardChildId
    data class Tile(val placeId: String) : MobilePlacesBoardChildId
}

internal sealed interface MobilePlacesEditTileVisual {
    val label: String

    data class BuiltIn(
        val entry: RaftServerMenuEntry,
        override val label: String,
    ) : MobilePlacesEditTileVisual

    data class App(
        val app: RaftRailPlaceApp,
        val resolvedLogoUrl: String?,
    ) : MobilePlacesEditTileVisual {
        override val label: String get() = app.name
    }
}

private fun resolveEditTileVisual(
    placeId: String,
    pageLabels: Map<RaftServerMenuEntry, String>,
    appPlacesByKey: Map<String, RaftRailPlaceApp>,
    resolveAppIconUrl: (String?) -> String?,
): MobilePlacesEditTileVisual? {
    raftServerMenuEntryForMobilePlace(placeId)?.let { entry ->
        return MobilePlacesEditTileVisual.BuiltIn(
            entry = entry,
            label = pageLabels[entry] ?: placeId,
        )
    }
    val app = appPlacesByKey[placeId] ?: return null
    return MobilePlacesEditTileVisual.App(
        app = app,
        resolvedLogoUrl = resolveAppIconUrl(app.iconUrl),
    )
}

@Composable
private fun MobilePlacesTileIcon(
    visual: MobilePlacesEditTileVisual,
    builtInTint: Color,
) {
    when (visual) {
        is MobilePlacesEditTileVisual.BuiltIn -> {
            RaftLucideIcon(
                name = raftServerMenuEntryIcon(visual.entry),
                color = raftArgbHex(builtInTint),
                modifier = Modifier.size(20.dp),
            )
        }
        is MobilePlacesEditTileVisual.App -> {
            Box(
                modifier = Modifier.size(20.dp),
                contentAlignment = Alignment.Center,
            ) {
                RaftConnectedAppLogo(
                    name = visual.app.name,
                    logoUrl = visual.resolvedLogoUrl,
                    size = RaftAvatarSize.Xs,
                )
            }
        }
    }
}

/**
 * In-popover "Edit navigation bar" view (Kirby #415 v9; raft-design drag-and-drop.md):
 * stays inside the Server Tab Popover so the live phone tab bar underneath updates immediately.
 * - Header: "Edit navigation bar" + Reset + Done.
 * - Section 1: "Tab bar" (1..maxTabBarCount places; `−` shrinks without auto-backfill down to 1).
 * - Section 2: "More" (4-column places grid only; Settings lives in popover action rows).
 * - Supports both built-in places and installed third-party App places (`app:<clientId>`) when
 *   `tab_bar_apps_v0` is enabled.
 * - Live insertion-slot reflow during drag: origin slot closes, vacated dashed drop-placeholder
 *   opens at the hovered slot, and siblings slide smoothly into new 2D slots over 160ms ease-out.
 * - Bottom helper copy.
 */
@Composable
internal fun RaftMobilePlacesEditPopoverBody(
    editState: MobilePlacesEditState,
    pageLabels: Map<RaftServerMenuEntry, String>,
    onCommitEdit: (MobilePlacesEditState) -> Unit,
    onResetToDefault: () -> Unit,
    onDone: () -> Unit,
    appPlacesByKey: Map<String, RaftRailPlaceApp> = emptyMap(),
    resolveAppIconUrl: (String?) -> String? = { it },
) {
    val colors = RaftTheme.colors
    val density = LocalDensity.current
    val dragState = remember { MobilePlacesEditDragState() }
    val moveLeftLabel = stringResource(Res.string.mobile_nav_edit_move_left)
    val moveRightLabel = stringResource(Res.string.mobile_nav_edit_move_right)

    // Optimistic guard preventing a 1-frame snap-back between commit and asynchronous store echo.
    var pendingCommit by remember { mutableStateOf<Pair<MobilePlacesEditState, MobilePlacesEditState>?>(null) }
    val currentPending = pendingCommit
    if (currentPending != null && currentPending.first != editState) {
        pendingCommit = null
    }
    val activeEditState =
        pendingCommit?.takeIf { it.first == editState }?.second ?: editState
    val commitEdit: (MobilePlacesEditState) -> Unit = { next ->
        if (next != activeEditState) {
            pendingCommit = editState to next
            onCommitEdit(next)
        }
    }

    RaftBackHandler(
        enabled = dragState.isDragging,
        label = "mobile_places_drag_cancel",
        onBack = { dragState.cancelDrag() },
    )

    val dragPreview = dragState.preview()
    val displayState = dragPreview?.state ?: activeEditState

    Box(
        modifier =
            Modifier
                .testTag(RaftMobilePlacesPopoverTags.EDIT_SURFACE)
                .fillMaxWidth()
                .onPreviewKeyEvent { event ->
                    if (dragState.isDragging && event.keyCode == Key.Escape && event.type == KeyEventType.KeyDown) {
                        dragState.cancelDrag()
                        true
                    } else {
                        false
                    }
                }
                .onGloballyPositioned { dragState.surfaceCoordinates = it },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header: title + Reset + Done
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RaftText(
                    text = stringResource(Res.string.rail_places_edit_title),
                    style = RaftTheme.typography.subhead.copy(fontWeight = FontWeight.Bold),
                    color = colors.foreground,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                RaftButton(
                    text = stringResource(Res.string.mobile_nav_edit_reset),
                    onClick = {
                        dragState.cancelDrag()
                        pendingCommit = null
                        onResetToDefault()
                    },
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Md,
                    widenTouchTarget = true,
                    modifier = Modifier.testTag(RaftMobilePlacesPopoverTags.EDIT_RESET_BUTTON),
                )
                RaftButton(
                    text = stringResource(Res.string.common_done),
                    onClick = {
                        dragState.cancelDrag()
                        onDone()
                    },
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Md,
                    widenTouchTarget = true,
                    modifier = Modifier.testTag(RaftMobilePlacesPopoverTags.EDIT_DONE_BUTTON),
                )
            }

            RaftMobileNavServerPopoverSeparator()

            MobilePlacesEditBoard(
                displayState = displayState,
                activeEditState = activeEditState,
                dragPreview = dragPreview,
                dragState = dragState,
                pageLabels = pageLabels,
                appPlacesByKey = appPlacesByKey,
                resolveAppIconUrl = resolveAppIconUrl,
                moveLeftLabel = moveLeftLabel,
                moveRightLabel = moveRightLabel,
                onCommitEdit = commitEdit,
            )

            // Bottom helper copy
            RaftText(
                text = stringResource(Res.string.mobile_nav_edit_helper),
                style = RaftTheme.typography.caption,
                color = colors.foregroundMuted,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        // Lifted floating dragged tile copy following the pointer above both sections.
        val draggedId = dragState.draggedPlaceId
        val surfaceCoords = dragState.surfaceCoordinates
        if (draggedId != null && surfaceCoords != null && surfaceCoords.isAttached) {
            val draggedVisual = resolveEditTileVisual(draggedId, pageLabels, appPlacesByKey, resolveAppIconUrl)
            if (draggedVisual != null) {
                val localPointer = dragState.draggedPointerRoot - surfaceCoords.positionInRoot()
                val tileWidthPx =
                    dragState.dragTileSize.width.takeIf { it > 0f }
                        ?: with(density) { MobilePlacesEditFallbackTileWidth.toPx() }
                val tileWidthDp = with(density) { tileWidthPx.toDp() }
                MobilePlacesFloatingDraggedTile(
                    visual = draggedVisual,
                    width = tileWidthDp,
                    modifier =
                        Modifier
                            .testTag(RaftMobilePlacesPopoverTags.EDIT_DRAG_OVERLAY)
                            .zIndex(10f)
                            .graphicsLayer {
                                translationX = localPointer.x - dragState.grabOffsetInTile.x
                                translationY = localPointer.y - dragState.grabOffsetInTile.y
                                scaleX = 1.04f
                                scaleY = 1.04f
                            },
                )
            }
        }
    }
}

@Composable
private fun MobilePlacesEditBoard(
    displayState: MobilePlacesEditState,
    activeEditState: MobilePlacesEditState,
    dragPreview: MobilePlacesDragPreview?,
    dragState: MobilePlacesEditDragState,
    pageLabels: Map<RaftServerMenuEntry, String>,
    appPlacesByKey: Map<String, RaftRailPlaceApp>,
    resolveAppIconUrl: (String?) -> String?,
    moveLeftLabel: String,
    moveRightLabel: String,
    onCommitEdit: (MobilePlacesEditState) -> Unit,
) {
    val reducedMotion = rememberRaftReducedMotion()
    val settleDurationMillis = RaftTheme.sizes.motionDragSettleDuration
    val geometry = dragState.geometry
    val isDragging = dragState.isDragging

    Layout(
        modifier =
            Modifier
                .fillMaxWidth()
                .onGloballyPositioned { dragState.boardCoordinates = it },
        content = {
            Box(Modifier.layoutId(MobilePlacesBoardChildId.TabBarHeader)) {
                MobilePlacesEditSectionHeader(
                    title = stringResource(Res.string.mobile_nav_edit_tab_bar),
                    note = stringResource(Res.string.mobile_nav_edit_tab_bar_note),
                )
            }
            Box(
                Modifier
                    .layoutId(MobilePlacesBoardChildId.TabBarBounds)
                    .testTag(RaftMobilePlacesPopoverTags.EDIT_TAB_BAR_GRID),
            )
            Column(Modifier.layoutId(MobilePlacesBoardChildId.Divider).fillMaxWidth()) {
                Spacer(Modifier.height(4.dp))
                RaftMobileNavServerPopoverSeparator()
            }
            Box(Modifier.layoutId(MobilePlacesBoardChildId.MoreHeader)) {
                MobilePlacesEditSectionHeader(
                    title = stringResource(Res.string.tab_more),
                    note = stringResource(Res.string.mobile_nav_edit_more_note),
                )
            }
            Box(
                Modifier
                    .layoutId(MobilePlacesBoardChildId.MoreBounds)
                    .testTag(RaftMobilePlacesPopoverTags.EDIT_MORE_GRID),
            )
            if (dragPreview != null) {
                MobilePlacesDropPlaceholder(
                    modifier = Modifier.layoutId(MobilePlacesBoardChildId.Placeholder),
                )
            }
            // Emit all visible places inside one unified parent scope keyed by placeId so tiles
            // animate smoothly in 2D across row wraps and Tab bar <-> More without losing gesture state.
            displayState.orderedVisibleIds.forEach { placeId ->
                val visual = resolveEditTileVisual(placeId, pageLabels, appPlacesByKey, resolveAppIconUrl) ?: return@forEach
                val label = visual.label
                val isDragged = dragState.draggedPlaceId == placeId
                val section =
                    if (isDragged) {
                        dragState.baseState?.sectionOf(placeId) ?: displayState.sectionOf(placeId) ?: MobilePlacesEditSection.More
                    } else {
                        displayState.sectionOf(placeId) ?: MobilePlacesEditSection.More
                    }
                val slot = displayState.slotOf(placeId)
                val targetOffset =
                    if (geometry != null && slot != null) {
                        val rect = geometry.slotRect(slot.section, slot.index)
                        IntOffset(rect.left.roundToInt(), rect.top.roundToInt())
                    } else {
                        null
                    }
                val inTabBar = section == MobilePlacesEditSection.TabBar
                val removeLabel = stringResource(Res.string.mobile_nav_edit_remove_place, label)
                val addLabel = stringResource(Res.string.mobile_nav_edit_add_place, label)
                key(placeId) {
                    val offsetHolder = remember { MobilePlacesTileOffsetHolder() }
                    DisposableEffect(dragState, placeId, offsetHolder) {
                        dragState.tileOffsets[placeId] = offsetHolder
                        onDispose {
                            if (dragState.tileOffsets[placeId] === offsetHolder) {
                                dragState.tileOffsets.remove(placeId)
                            }
                        }
                    }
                    LaunchedEffect(targetOffset, isDragged, reducedMotion, settleDurationMillis) {
                        if (targetOffset == null || isDragged) return@LaunchedEffect
                        val dropStart = dragState.consumeDropStartOffset(placeId)
                        if (!offsetHolder.snappedFirst || reducedMotion || settleDurationMillis <= 0) {
                            offsetHolder.animatable.snapTo(targetOffset)
                            offsetHolder.snappedFirst = true
                        } else {
                            if (dropStart != null) {
                                offsetHolder.animatable.snapTo(dropStart)
                            }
                            if (offsetHolder.animatable.value != targetOffset) {
                                offsetHolder.animatable.animateTo(
                                    targetValue = targetOffset,
                                    animationSpec =
                                        tween(
                                            durationMillis = settleDurationMillis,
                                            easing = RaftMotion.EaseSlide,
                                        ),
                                )
                            }
                        }
                    }
                    val originBoardOffset =
                        if (offsetHolder.snappedFirst) offsetHolder.animatable.value else (targetOffset ?: IntOffset.Zero)
                    MobilePlacesEditableTile(
                        placeId = placeId,
                        visual = visual,
                        inTabBar = inTabBar,
                        activeEditState = activeEditState,
                        dragState = dragState,
                        originBoardOffset = originBoardOffset,
                        badgeGlyph = if (inTabBar) RaftGlyph.Minus else RaftGlyph.Plus,
                        badgeEnabled = if (inTabBar) activeEditState.canRemoveFromTabBar && !isDragging else !isDragging,
                        badgeContentDescription = if (inTabBar) removeLabel else addLabel,
                        badgeTestTag =
                            if (inTabBar) {
                                RaftMobilePlacesPopoverTags.removeBadge(placeId)
                            } else {
                                RaftMobilePlacesPopoverTags.addBadge(placeId)
                            },
                        tileTestTag =
                            if (inTabBar) {
                                RaftMobilePlacesPopoverTags.tabTile(placeId)
                            } else {
                                RaftMobilePlacesPopoverTags.moreTile(placeId)
                            },
                        moveLeftLabel = moveLeftLabel,
                        moveRightLabel = moveRightLabel,
                        removePlaceLabel = removeLabel,
                        addPlaceLabel = addLabel,
                        onBadgeClick = {
                            if (inTabBar) {
                                onCommitEdit(activeEditState.removeFromTabBar(placeId))
                            } else {
                                onCommitEdit(activeEditState.addToTabBar(placeId))
                            }
                        },
                        onCommitEdit = onCommitEdit,
                        modifier = Modifier.layoutId(MobilePlacesBoardChildId.Tile(placeId)),
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val gapPx = MobilePlacesEditGridGap.roundToPx()
        val horizontalPadPx = MobilePlacesEditGridHorizontalPadding.roundToPx()
        val verticalPadPx = MobilePlacesEditGridVerticalPadding.roundToPx()
        val width = constraints.maxWidth
        val contentWidthPx = (width - horizontalPadPx * 2).coerceAtLeast(0)
        val tabBarColumns = displayState.maxTabBarCount.coerceAtLeast(1)
        val moreColumns = AppShellPhoneMoreGridColumns

        val tabBarHeaderM = measurables.first { it.layoutId == MobilePlacesBoardChildId.TabBarHeader }
        val tabBarBoundsM = measurables.first { it.layoutId == MobilePlacesBoardChildId.TabBarBounds }
        val dividerM = measurables.first { it.layoutId == MobilePlacesBoardChildId.Divider }
        val moreHeaderM = measurables.first { it.layoutId == MobilePlacesBoardChildId.MoreHeader }
        val moreBoundsM = measurables.first { it.layoutId == MobilePlacesBoardChildId.MoreBounds }
        val placeholderM = measurables.firstOrNull { it.layoutId == MobilePlacesBoardChildId.Placeholder }
        val tileMeasurables =
            measurables.mapNotNull { measurable ->
                val id = measurable.layoutId as? MobilePlacesBoardChildId.Tile ?: return@mapNotNull null
                id.placeId to measurable
            }

        val looseWidth = Constraints(maxWidth = width)
        val tabBarHeaderP = tabBarHeaderM.measure(looseWidth)
        val dividerP = dividerM.measure(looseWidth)
        val moreHeaderP = moreHeaderM.measure(looseWidth)

        val tabCellWidth =
            ((contentWidthPx - gapPx * (tabBarColumns - 1)).coerceAtLeast(0).toFloat() / tabBarColumns)
                .roundToInt()
                .coerceAtLeast(1)
        val moreCellWidth =
            ((contentWidthPx - gapPx * (moreColumns - 1)).coerceAtLeast(0).toFloat() / moreColumns)
                .roundToInt()
                .coerceAtLeast(1)

        val activeDraggedForMeasure = dragState.draggedPlaceId
        val tilePlaceables =
            tileMeasurables.map { (placeId, measurable) ->
                val section =
                    if (placeId == activeDraggedForMeasure) {
                        dragState.baseState?.sectionOf(placeId) ?: displayState.sectionOf(placeId) ?: MobilePlacesEditSection.More
                    } else {
                        displayState.sectionOf(placeId) ?: MobilePlacesEditSection.More
                    }
                val cellWidth = if (section == MobilePlacesEditSection.TabBar) tabCellWidth else moreCellWidth
                placeId to measurable.measure(Constraints.fixedWidth(cellWidth))
            }
        val tileHeightPx =
            tilePlaceables.maxOfOrNull { it.second.height }
                ?: MobilePlacesEditFallbackTileHeight.roundToPx()

        val tabBarTopPx = tabBarHeaderP.height + verticalPadPx
        val tabBarGridHeightPx = tileHeightPx
        val dividerTopPx = tabBarTopPx + tabBarGridHeightPx + verticalPadPx
        val moreHeaderTopPx = dividerTopPx + dividerP.height
        val moreTopPx = moreHeaderTopPx + moreHeaderP.height + verticalPadPx

        val minMoreRows = maxOf(1, dragState.lockedMoreRows)
        val moreRows = mobilePlacesRowCount(displayState.moreIds.size, moreColumns, minRows = minMoreRows)
        val moreGridHeightPx = moreRows * tileHeightPx + (moreRows - 1).coerceAtLeast(0) * gapPx
        val totalHeight = (moreTopPx + moreGridHeightPx + verticalPadPx).coerceIn(constraints.minHeight, constraints.maxHeight)

        val nextGeometry =
            MobilePlacesGridGeometry(
                contentLeftPx = horizontalPadPx.toFloat(),
                contentWidthPx = contentWidthPx.toFloat(),
                tileHeightPx = tileHeightPx.toFloat(),
                gapPx = gapPx.toFloat(),
                tabBarTopPx = tabBarTopPx.toFloat(),
                tabBarColumns = tabBarColumns,
                moreTopPx = moreTopPx.toFloat(),
                moreColumns = moreColumns,
            )
        if (dragState.geometry != nextGeometry) {
            dragState.geometry = nextGeometry
        }

        val tabBarBoundsP = tabBarBoundsM.measure(Constraints.fixed(width, tabBarGridHeightPx))
        val moreBoundsP = moreBoundsM.measure(Constraints.fixed(width, moreGridHeightPx))
        val placeholderRect = dragPreview?.placeholder?.let { nextGeometry.slotRect(it.section, it.index) }
        val placeholderP =
            if (placeholderM != null && placeholderRect != null) {
                placeholderM.measure(
                    Constraints.fixed(
                        width = placeholderRect.width.roundToInt().coerceAtLeast(1),
                        height = placeholderRect.height.roundToInt().coerceAtLeast(1),
                    ),
                )
            } else {
                null
            }

        layout(width, totalHeight) {
            tabBarHeaderP.placeRelative(0, 0)
            tabBarBoundsP.placeRelative(0, tabBarTopPx)
            dividerP.placeRelative(0, dividerTopPx)
            moreHeaderP.placeRelative(0, moreHeaderTopPx)
            moreBoundsP.placeRelative(0, moreTopPx)
            if (placeholderP != null && placeholderRect != null) {
                placeholderP.placeRelative(
                    x = placeholderRect.left.roundToInt(),
                    y = placeholderRect.top.roundToInt(),
                    zIndex = 1f,
                )
            }
            val activeDraggedId = dragState.draggedPlaceId
            tilePlaceables.forEach { (placeId, placeable) ->
                val slot = displayState.slotOf(placeId)
                val targetOffset =
                    slot?.let {
                        val rect = nextGeometry.slotRect(it.section, it.index)
                        IntOffset(rect.left.roundToInt(), rect.top.roundToInt())
                    } ?: IntOffset.Zero
                val holder = dragState.tileOffsets[placeId]
                val placed =
                    when {
                        placeId == activeDraggedId -> dragState.dragOriginOffset
                        holder == null || !holder.snappedFirst -> targetOffset
                        else -> (if (!reducedMotion) dragState.peekDropStartOffset(placeId) else null) ?: holder.animatable.value
                    }
                placeable.placeRelative(
                    x = placed.x,
                    y = placed.y,
                    zIndex = if (placeId == activeDraggedId) 0f else 2f,
                )
            }
        }
    }
}

@Composable
private fun MobilePlacesEditSectionHeader(
    title: String,
    note: String,
) {
    val colors = RaftTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            text = title,
            style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold),
            color = colors.foreground,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
        RaftText(
            text = note,
            style = RaftTheme.typography.caption,
            color = colors.foregroundMuted,
            textAlign = TextAlign.End,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Vacated drop-placeholder slot drawn at the live insertion position during drag (`1.5dp` dashed `line-strong` on `fill-subtle`). */
@Composable
private fun MobilePlacesDropPlaceholder(
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Chip)
    Box(
        modifier =
            modifier
                .testTag(RaftMobilePlacesPopoverTags.EDIT_DROP_PLACEHOLDER)
                .background(colors.fillSubtle, shape)
                .dashedRoundedBorder(
                    color = colors.lineStrong,
                    strokeWidth = RaftStroke.Control,
                    cornerRadius = RaftRadius.Chip,
                ),
    )
}

@Composable
private fun MobilePlacesEditableTile(
    placeId: String,
    visual: MobilePlacesEditTileVisual,
    inTabBar: Boolean,
    activeEditState: MobilePlacesEditState,
    dragState: MobilePlacesEditDragState,
    originBoardOffset: IntOffset,
    badgeGlyph: RaftGlyph,
    badgeEnabled: Boolean,
    badgeContentDescription: String,
    badgeTestTag: String,
    tileTestTag: String,
    moveLeftLabel: String,
    moveRightLabel: String,
    removePlaceLabel: String,
    addPlaceLabel: String,
    onBadgeClick: () -> Unit,
    onCommitEdit: (MobilePlacesEditState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = visual.label
    val colors = RaftTheme.colors
    val haptics = rememberRaftHaptics()
    val latestEditState by rememberUpdatedState(activeEditState)
    val latestCommitEdit by rememberUpdatedState(onCommitEdit)
    val latestOriginBoardOffset by rememberUpdatedState(originBoardOffset)
    val coordinatesHolder = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val isDragged = dragState.draggedPlaceId == placeId
    val canMoveLeft = activeEditState.canMoveLeft(placeId)
    val canMoveRight = activeEditState.canMoveRight(placeId)
    val canRemove = inTabBar && activeEditState.canRemoveFromTabBar

    val shape = RoundedCornerShape(RaftRadius.Chip)

    Box(
        modifier =
            modifier
                .testTag(tileTestTag)
                .onGloballyPositioned { coords -> coordinatesHolder[0] = coords }
                .alpha(if (isDragged) 0f else 1f)
                .background(colors.layerCard, shape)
                .dashedRoundedBorder(
                    color = colors.lineStrong,
                    strokeWidth = RaftStroke.Hairline,
                    cornerRadius = RaftRadius.Chip,
                )
                .pointerInput(placeId, dragState) {
                    val dragStartPx = MobilePlacesEditDragStartDistance.toPx()
                    val outsideCancelMarginPx = MobilePlacesEditOutsideCancelMargin.toPx()
                    fun toRoot(local: Offset): Offset? =
                        coordinatesHolder[0]?.takeIf { it.isAttached }?.localToRoot(local)
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (dragState.isDragging) return@awaitEachGesture
                        val downRoot = toRoot(down.position) ?: return@awaitEachGesture
                        var activated = false
                        var latestRoot = downRoot
                        try {
                            withTimeout(RaftReorderDefaults.HoldMillis) {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    if (event.changes.count { it.pressed } > 1) break
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    val currentRoot = toRoot(change.position) ?: break
                                    latestRoot = currentRoot
                                    if ((currentRoot - downRoot).getDistance() > dragStartPx) {
                                        activated = true
                                        break
                                    }
                                }
                            }
                        } catch (_: PointerEventTimeoutCancellationException) {
                            activated = true
                        }
                        if (!activated) return@awaitEachGesture
                        val coords = coordinatesHolder[0]?.takeIf { it.isAttached } ?: return@awaitEachGesture
                        haptics.longPress()
                        dragState.startDrag(
                            state = latestEditState,
                            placeId = placeId,
                            grabRoot = downRoot,
                            pointerRoot = latestRoot,
                            tileTopLeftRoot = coords.positionInRoot(),
                            tileSize = Size(coords.size.width.toFloat(), coords.size.height.toFloat()),
                            originBoardOffset = latestOriginBoardOffset,
                        )
                        if (dragState.updateDrag(latestRoot, outsideCancelMarginPx)) {
                            haptics.tick()
                        }
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                event.changes.forEach { it.consume() }
                                // Drag may have been canceled externally (Escape / Back).
                                if (dragState.draggedPlaceId != placeId) {
                                    if (!change.pressed) return@awaitEachGesture
                                    continue
                                }
                                if (event.changes.count { it.pressed } > 1) {
                                    dragState.cancelDrag()
                                    return@awaitEachGesture
                                }
                                val currentRoot = toRoot(change.position)
                                if (currentRoot != null && dragState.updateDrag(currentRoot, outsideCancelMarginPx)) {
                                    haptics.tick()
                                }
                                if (!change.pressed) {
                                    val committed = dragState.endDrag()
                                    if (committed != null) {
                                        latestCommitEdit(committed)
                                    }
                                    return@awaitEachGesture
                                }
                            }
                        } finally {
                            if (dragState.draggedPlaceId == placeId) {
                                dragState.cancelDrag()
                            }
                        }
                    }
                }
                .semantics {
                    contentDescription = label
                    val actions = buildList {
                        if (canMoveLeft) {
                            add(
                                CustomAccessibilityAction(moveLeftLabel) {
                                    val next = latestEditState.moveLeft(placeId)
                                    if (next != latestEditState) {
                                        latestCommitEdit(next)
                                        true
                                    } else {
                                        false
                                    }
                                },
                            )
                        }
                        if (canMoveRight) {
                            add(
                                CustomAccessibilityAction(moveRightLabel) {
                                    val next = latestEditState.moveRight(placeId)
                                    if (next != latestEditState) {
                                        latestCommitEdit(next)
                                        true
                                    } else {
                                        false
                                    }
                                },
                            )
                        }
                        if (canRemove) {
                            add(
                                CustomAccessibilityAction(removePlaceLabel) {
                                    val next = latestEditState.removeFromTabBar(placeId)
                                    if (next != latestEditState) {
                                        latestCommitEdit(next)
                                        true
                                    } else {
                                        false
                                    }
                                },
                            )
                        }
                        if (!inTabBar) {
                            add(
                                CustomAccessibilityAction(addPlaceLabel) {
                                    val next = latestEditState.addToTabBar(placeId)
                                    if (next != latestEditState) {
                                        latestCommitEdit(next)
                                        true
                                    } else {
                                        false
                                    }
                                },
                            )
                        }
                    }
                    if (actions.isNotEmpty()) customActions = actions
                },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MobilePlacesTileIcon(
                visual = visual,
                builtInTint = colors.foregroundMuted,
            )
            Spacer(Modifier.height(4.dp))
            RaftText(
                text = label,
                style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                color = colors.foreground,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics { },
            )
        }
        // Top-right corner − / + action badge
        Box(
            modifier =
                Modifier
                    .testTag(badgeTestTag)
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(MobilePlacesEditBadgeDiameter)
                    .background(
                        color = if (badgeEnabled) colors.layerPopover else colors.fillMuted,
                        shape = CircleShape,
                    )
                    .border(
                        width = RaftStroke.Hairline,
                        color = if (badgeEnabled) colors.lineStrong else colors.lineHairline,
                        shape = CircleShape,
                    )
                    .raftClickable(
                        onClick = onBadgeClick,
                        enabled = badgeEnabled,
                        role = Role.Button,
                        shape = CircleShape,
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription = badgeContentDescription
                    },
            contentAlignment = Alignment.Center,
        ) {
            RaftGlyphIcon(
                glyph = badgeGlyph,
                size = 11.dp,
                color = if (badgeEnabled) colors.foreground else colors.foregroundDisabled,
            )
        }
    }
}

@Composable
private fun MobilePlacesFloatingDraggedTile(
    visual: MobilePlacesEditTileVisual,
    width: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Chip)
    Column(
        modifier =
            modifier
                .width(width)
                .shadow(elevation = 8.dp, shape = shape)
                .background(colors.layerPopover, shape)
                .border(RaftStroke.Control, colors.lineStrong, shape)
                .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MobilePlacesTileIcon(
            visual = visual,
            builtInTint = colors.foreground,
        )
        Spacer(Modifier.height(4.dp))
        RaftText(
            text = visual.label,
            style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
            color = colors.foreground,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun Modifier.dashedRoundedBorder(
    color: Color,
    strokeWidth: Dp,
    cornerRadius: Dp,
): Modifier =
    drawBehind {
        val strokePx = strokeWidth.toPx()
        val half = strokePx / 2f
        val dashPx = 4.dp.toPx()
        val gapPx = 3.dp.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(half, half),
            size = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f)),
            cornerRadius = CornerRadius(cornerRadius.toPx(), cornerRadius.toPx()),
            style =
                Stroke(
                    width = strokePx,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, gapPx), 0f),
                ),
        )
    }

private val MobilePlacesEditGridGap = 6.dp
private val MobilePlacesEditGridHorizontalPadding = 8.dp
private val MobilePlacesEditGridVerticalPadding = 4.dp
private val MobilePlacesEditBadgeDiameter = 20.dp
private val MobilePlacesEditDragStartDistance = 8.dp
private val MobilePlacesEditOutsideCancelMargin = 40.dp
private val MobilePlacesEditFallbackTileWidth = 76.dp
private val MobilePlacesEditFallbackTileHeight = 64.dp
