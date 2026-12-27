package build.raft.app

import build.raft.designsystem.text.rememberRaftAutospaced
import build.raft.app.components.enabled
import build.raft.app.components.rememberRaftRealtimePagePullToRefreshMode
import build.raft.app.components.silent
import build.raft.app.data.RAFT_FRESHNESS_COALESCE_MILLIS
import build.raft.designsystem.components.RaftMobileNavServerPopoverItem
import build.raft.designsystem.components.raftTapSink
import build.raft.designsystem.components.rememberRaftMobileNavServerPopoverState
import build.raft.designsystem.components.RaftSideAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import build.raft.designsystem.components.raftTouchTarget
import build.raft.designsystem.components.RaftHeaderStatusTitleDefaults
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftIconTileVariant
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import build.raft.designsystem.components.RaftSideActionColumnDefaults
import build.raft.designsystem.components.RaftStatusBarBackdropClaim
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.app.resources.*
import build.raft.app.settings.SharedHomeConversationRowProjector
import build.raft.app.settings.appShellPhoneBottomTabs
import build.raft.app.settings.buildStandaloneConversationThreadLaunchPayload
import build.raft.app.settings.iconName
import build.raft.app.settings.toHomeNotificationItem
import build.raft.app.shell.AppShellLazyListPosition
import build.raft.app.shell.AppShellScrollToTopRequestFence
import build.raft.app.shell.LocalRaftAppShellTopBar
import build.raft.app.shell.LocalRaftBottomTabLabelFit
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.LocalRaftNativeNavBarScript
import build.raft.app.shell.LocalRaftNativeServerSwitcherBridge
import androidx.compose.ui.AbsoluteAlignment
import build.raft.app.shell.LocalRaftDuoWideVerticalTabs
import build.raft.app.shell.LocalRaftSideColumnPosture
import build.raft.app.shell.raftDuoWideUsesVerticalTabBar
import build.raft.designsystem.components.RaftSideActionColumnSide
import build.raft.app.shell.RaftAppBottomTabBarHost
import build.raft.app.shell.RaftAppRailOuterWidth
import build.raft.app.shell.RaftAppRailPopoverGap
import build.raft.app.shell.RaftAppShellBodyTopBanner
import build.raft.app.shell.RaftAppUpdateBanner
import build.raft.app.shell.RaftAppShellTopBarState
import build.raft.app.shell.RaftNativeNavBarAction
import build.raft.app.shell.RaftNativeNavBarHeadSpacer
import build.raft.app.shell.RaftNativeNavBarTitleChevron
import build.raft.app.shell.RaftNativeNavBarTitleExtras
import build.raft.app.shell.RaftNativeNavBarTitleImageCapture
import build.raft.app.shell.RaftNativeNavBarTitleLeading
import build.raft.app.shell.RaftNativeServerSwitcherPublisher
import build.raft.app.shell.RaftNativeTabBarAvatar
import build.raft.app.shell.RaftNativeTabBarCover
import build.raft.app.shell.RaftSideColumnPosture
import build.raft.app.shell.openRaftPage
import build.raft.app.shell.withRaftConversationServer
import build.raft.app.shell.rememberRaftHeaderSyncStatusUi
import build.raft.app.shell.rememberRaftNativeHeaderStatusText
import build.raft.app.shell.raftAppBottomTabBarContentInset
import build.raft.app.shell.raftAppBottomTabBarOverlaysContent
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.shell.raftNativeNavBarLiveTop
import build.raft.app.shell.raftNativeNavBarPrimaryList
import build.raft.app.shell.raftNativeNavBarPublish
import build.raft.app.shell.raftServerMenuModel
import build.raft.app.shell.raftServerMenuUnreadCount
import build.raft.app.shell.raftHeadTopInsetOverlap
import build.raft.app.shell.raftSideColumnControls
import build.raft.app.shell.raftSideColumnLucideAction
import build.raft.app.shell.raftTopSafeAreaPadding
import build.raft.app.shell.raftUnderAppShellTopBar
import build.raft.app.shell.toAppShellLazyListPosition
import build.raft.app.thread.LocalRaftEmojiPickerOwnerKey
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.dispatch
import build.raft.app.thread.icon
import build.raft.app.thread.label
import build.raft.app.thread.threadLaunchPageData
import build.raft.app.thread.toThreadLaunchConversationIdentity
import build.raft.app.toHomeNotificationItem
import build.raft.app.toThreadLaunchConversationIdentity
import build.raft.app.data.RaftDisplayPreferenceRuntime
import build.raft.app.data.RaftProductEvents
import build.raft.app.data.RaftSidebarAction
import build.raft.app.data.RaftSidebarActionSurface
import build.raft.app.data.RaftSidebarJoinedChannelsOnlyDefault
import build.raft.app.components.RaftIconSpinner
import build.raft.designsystem.components.LocalRaftToastHostState
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftCheckbox
import build.raft.designsystem.components.RaftSelectionToolbarDefaults
import build.raft.designsystem.components.RaftTopBarDefaults
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.components.rememberRaftSkeletonDelayPassed
import build.raft.designsystem.components.LocalRaftListSkeletonDelayMillis
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.raftDialogSheetCentered
import build.raft.designsystem.theme.RaftScale
import androidx.compose.ui.platform.LocalWindowInfo
import build.raft.app.components.RaftSlotIcon
import build.raft.designsystem.gesture.raftKeepsBackSwipe
import build.raft.designsystem.components.RaftMutedCount
import build.raft.designsystem.components.raftUnreadCountText
import build.raft.designsystem.components.RaftAvatarAttentionLight
import build.raft.designsystem.components.RaftAvatarBadgeBox
import build.raft.designsystem.components.RaftAvatarBadgePosition
import build.raft.designsystem.components.RaftAvatar
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.raftAvatarTriggerFace
import build.raft.designsystem.components.RaftPresence
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftMentionMarker
import build.raft.designsystem.components.RaftRowTone
import build.raft.designsystem.components.RaftSidebarChannelItem
import build.raft.designsystem.components.RaftWorkspaceButton
import build.raft.designsystem.components.raftSlot
import build.raft.designsystem.components.RaftWorkspaceButtonDefaults
import build.raft.designsystem.components.RaftSidebarItem
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftSidebarItemVariant
import build.raft.designsystem.components.RaftStickerDisc
import androidx.compose.foundation.layout.requiredSize
import org.jetbrains.compose.resources.painterResource
import build.raft.designsystem.components.raftSidebarItemIconSize
import build.raft.designsystem.components.RaftSidebarItemMarks
import build.raft.designsystem.components.RaftSidebarItemMeta
import build.raft.designsystem.components.RaftSidebarItemMetaCount
import build.raft.designsystem.components.raftSidebarItemMetaBaseline
import build.raft.designsystem.components.RaftQuietUnreadDot
import build.raft.designsystem.components.RaftSidebarSectionAction
import build.raft.designsystem.components.RaftSidebarSectionHeader
import build.raft.designsystem.components.RaftScrollbarTrigger
import build.raft.designsystem.components.raftScrollFadeY
import build.raft.designsystem.components.raftScrollbar
import build.raft.designsystem.components.RaftUnreadCount
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import build.raft.app.components.RaftDesignSystemTheme
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.RowScope
import build.raft.app.base.Utils
import build.raft.app.components.RaftPublicPageGlobe
import build.raft.app.components.channelOnPublicPage
import build.raft.app.components.RaftAppSkeleton
import build.raft.app.components.RaftAppSkeletonVariant
import build.raft.app.components.raftCardSurface
import build.raft.app.data.ChannelRepository
import build.raft.app.data.DataResult
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.EmptyReason
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeServerDrawerConversationSection
import build.raft.app.data.HomeServerDrawerLoadStatus
import build.raft.app.data.HomeServerDrawerNormalizedContent
import build.raft.app.data.HomeServerDrawerNormalizedRow
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.NetworkRaftAnnouncementsRemindersApi
import build.raft.app.data.NetworkRaftHomeApi
import build.raft.app.data.OpenDirectMessageResult
import build.raft.app.data.RaftDirectMessageOpens
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.RealChannelRepository
import build.raft.app.data.SettingsServerSidebarCustomSection
import build.raft.app.data.SettingsServerSidebarPinnedItem
import build.raft.app.data.SettingsServerSidebarSectionPlacement
import build.raft.app.data.SidebarBulkMoveEntry
import build.raft.app.data.SidebarBulkMoveTarget
import build.raft.app.data.SidebarBulkMoveUndoEntry
import build.raft.app.data.newSidebarSectionId
import build.raft.app.data.resolveCanonicalSidebarPinnedItems
import build.raft.app.data.SIDEBAR_SECTION_ITEM_KIND_AGENT
import build.raft.app.data.SIDEBAR_SECTION_ITEM_KIND_CHANNEL
import build.raft.app.data.normalizeSidebarCustomSections
import build.raft.app.data.normalizeSidebarSectionOrder
import build.raft.app.data.normalizeSidebarSectionPlacements
import build.raft.app.data.resolveSidebarPlacementSectionId
import build.raft.app.data.RaftHomeSectionCollapseKey
import build.raft.app.data.RaftHomeSectionCollapseStore
import build.raft.app.data.RaftSidebarHideEmptySectionsDefault
import build.raft.app.data.ScreenError
import build.raft.app.data.APP_UPDATE_HOME_NOTIFICATION_ID
import build.raft.app.data.SharedHomeDataSource
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.RaftComputersNetworkApi
import build.raft.app.data.RaftAvatarCacheSubject
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.parseRaftHome
import build.raft.app.model.AvatarReference
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.model.agentAvatarFallbackWireValue
import build.raft.app.model.isRelativeAppAvatarPath
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.compat.pager.BridgeManager
import build.raft.app.compat.module.RouterModule
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import build.raft.app.data.messageBodyFontSizeOwnerKey
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.iconName
import build.raft.app.label
import build.raft.app.localized
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import build.raft.app.compat.ui.scrollToTop
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import build.raft.designsystem.components.raftDetectDragGesturesAfterHold
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import build.raft.designsystem.components.RaftPullToRefresh
import build.raft.app.components.raftHeaderRefreshIndicatorVisible
// #192 trace scope extension: reuse the markdown trace helper for avatar phase
// attribution (process-wide `expect/actual` infrastructure; one `traceMarkdownSection`
// overload set covers both `markdown.*` and `avatar.*` / future `composer.*` /
// `inbox.*` / `tabbar.*` phase names).
import build.raft.app.markdown.traceMarkdownSection
import build.raft.app.markdown.traceMarkdownSectionNonComposable
import build.raft.app.members.EmptyRaftMemberAppBotResolver
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.members.LocalRaftMemberAppBotResolver
import build.raft.app.members.RaftAppBotBadge
import build.raft.app.members.RaftMemberAppBotResolver
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.iconName
import build.raft.app.members.localized
import build.raft.app.members.rememberRaftMemberAppBot
import build.raft.app.members.rememberRaftMemberAppBotResolver
import build.raft.app.members.rememberRaftMemberAvatarPending
import build.raft.app.members.rememberRaftMemberAvatarResolver
import build.raft.app.members.rememberRaftMemberAvatarWireValue
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.layout
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import build.raft.app.compat.pager.Page
import kotlinx.coroutines.launch
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IPagerEventObserver
import build.raft.app.compat.pager.Pager
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt
import kotlin.time.TimeSource
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import build.raft.app.components.raftButtonVariantFor
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftPressSurface
import build.raft.designsystem.components.rememberRaftInteractionSource

const val RAFT_HOME_PAGE = "compose_home"
private const val HOME_PAGE_DATA_EVENT = "slockPageData"

/** raft-ui `SidebarItem` `gap-2` between the icon box and the name. */
private val SidebarActionLabelGap = 8.dp
private val ChannelSymbolWidth = 18.dp
/** Web sidebar avatar `size-[19px]`: fills the raft-ui SidebarItem leading slot. */
private val ChannelAvatarSize = 19.dp
private val ChannelAvatarFontSize = 11.sp
/**
 * raft-ui phone `SidebarItem`: `max-md:min-h-11` (44px), what a loading skeleton row stands in for;
 * the sidebar row's shared 34dp under a mouse or trackpad (sizing v12, raft-ui 0.65 desktop density).
 */
private val HomeSidebarSkeletonRowHeight: Dp
    @Composable @ReadOnlyComposable
    get() = RaftTheme.controls.rowHeight ?: 44.dp
/** raft-ui `SidebarItem` `pl-2` inside its 1.5dp edge. */
private val HomeSidebarSkeletonRowStartPadding = 9.5.dp
/** `SidebarItemMetaIcon`: 14dp after the name and in the aside. */
private val HomeSidebarMetaIconSize = 14.dp
private const val EdgeAutoScrollStepPx = 18f
/** Web `SIDEBAR_ROW_TRAILING_CLASS` `max-w-[58%]`. */
private const val DirectMessageTrailingMaxWidthFraction = 0.58f
private val HomeListHorizontalPadding = RaftAppSpacing.Md
// Web phone sidebar (raft-ui 0.49 list cells): a row's shape sits 8dp in from the list's sides
// and its content 12dp inside it, the section headers' words on the same 20dp edge
// (RaftSidebarItem / RaftSidebarSectionHeader). The page gives the 8dp.
private val HomeListRowHorizontalPadding = RaftAppSpacing.Sm
// Web `SidebarCellList` `py-2`: 8dp above the first entry (Saved), under the head or the top bar.
private val HomeListTopPadding = RaftAppSpacing.Sm
// Web `SidebarSectionDescription` `py-1.5`.
private val HomeSidebarSectionEmptyHintPaddingVertical = 6.dp
// Web `SidebarSectionDescription` `px-5`: with the page's 8dp, 20dp from the edge, the words
// on the section header's edge.
private val HomeSidebarSectionEmptyHintPaddingHorizontal = 12.dp
// #372 React parity: the post-sign-in loading state shows skeleton rows
// under the CHANNELS / DIRECT MESSAGES section headers (4 + 3 rows in the
// React app) instead of a bare shell.
// Web Sidebar's loading rows per section (sidebarSkeletonRows fallbacks): none for Pinned,
// 4 for Channels, 3 for Direct Messages. External is not drawn while the lists load
// ([homeSidebarSectionOrder]), so it has none.
private const val HomeLoadingChannelSkeletonRows = 4
private const val HomeLoadingDirectMessageSkeletonRows = 3
// Web SidebarRowsSkeleton: one line of a fixed `w-32` (128px), at most the row's width.
private val HomeLoadingSkeletonLineWidth = 128.dp
private val HomeLoadingSkeletonLineHeight = 12.dp
private val HomeServerSwitcherTopGap = 4.dp
private val HomeServerSwitcherRowMinHeight = 52.dp
// web ServerSwitcherMenu `SortableServerRow`: `h-12`.
internal val HomeServerSwitcherMenuRowHeight = 48.dp
internal val HomeServerSwitcherMenuInset = 8.dp
// The full-width phone menu stops growing on a large window.
internal val HomeServerSwitcherMenuMaxWidth = 480.dp
// web ServerSwitcherMenu `SortableServerRow`: the grip is a `w-6` button after the row's link, at the
// row's end; the link's `pr-1` is the 4dp between the check (or count) and the grip.
private val HomeServerSwitcherDragHandleWidth = 24.dp
private val HomeServerSwitcherDragHandleGap = 4.dp

internal data class HomeServerSwitcherDragHandleLayout(
    val widthPx: Int,
    val offsetXPx: Int,
)

/**
 * Clamps the drag handle's negative-overlap width so narrow or zero-width layout passes never
 * report a negative size to Compose (Hands iOS crash 9d5eaba0, #wg-mobile-feedback:#384).
 */
internal fun homeServerSwitcherDragHandleLayout(
    measuredWidthPx: Int,
    desiredOverlapPx: Int,
): HomeServerSwitcherDragHandleLayout {
    val safeMeasured = measuredWidthPx.coerceAtLeast(0)
    val appliedOverlap = desiredOverlapPx.coerceIn(0, safeMeasured)
    return HomeServerSwitcherDragHandleLayout(
        widthPx = safeMeasured - appliedOverlap,
        offsetXPx = -appliedOverlap,
    )
}
// web AvatarSlot `switcher-row`: raft-ui `md` (35) by touch.
private val HomeServerSwitcherMenuAvatarSize = 35.dp
internal val HomeServerSwitcherDragHandleIconName = RaftLucideIconName.GripVertical
private const val HomeServerSwitcherMaxVisibleRows = 6
internal val HomeServerPublicPageGlobeGap = 4.dp
internal val HomeServerPublicPageGlobeSize = 13.dp
private val RaftSortEdgeScrollZone = 56.dp
// 600 dp/s matches the original 10 dp/frame at 60 Hz while keeping physical speed constant across 90/120 Hz & LTPO panels.
private val RaftSortEdgeScrollSpeed = 600.dp
private const val RaftSortEdgeScrollMaxFrameDeltaSeconds = 0.05f
private const val SharedListMaxBeyondBoundsItemCount = 96
private const val HomeListMinBeyondBoundsItemCount = 6
private const val HomeListMaxBeyondBoundsItemCount = 24
private const val HomeListOverscanViewportFraction = 1f
private const val HomeListRepresentativeRowStepDp = 34f
private const val HomeListServerSwitchRampStep = 3
private const val HomeServerSwitcherMaxBeyondBoundsItemCount = 6
private const val HomeServerDrawerWidthFraction = 0.84f
private const val HomeServerDrawerLandscapeWidthFraction = 0.50f
private val HomeServerDrawerMaxWidth = 360.dp
private val HomeServerDrawerSwipeDismissThreshold = 72.dp
// 56 with a finger, 44 under a mouse or trackpad (sizing v12, raft-ui 0.65 desktop density).
private val HomeServerDrawerHeaderHeight: Dp
    @Composable @ReadOnlyComposable
    get() = RaftTheme.controls.headHeight
private val HomeServerDrawerSectionHeaderHeight = 28.dp
private val HomeServerDrawerConversationHorizontalPadding = 16.dp

internal enum class HomeSidebarBadgeTone {
    Loud,
    Quiet
}

internal data class HomeSidebarBadgeProjection(
    val label: String?,
    val tone: HomeSidebarBadgeTone = HomeSidebarBadgeTone.Loud,
    val hasUnread: Boolean = false,
    val hasAttention: Boolean = false,
    /** Unread with no number (marked unread, botiverse/slock #11795): the quiet dot instead of [label]. */
    val markedUnreadDot: Boolean = false
)

internal data class HomeConversationBadgeInput(
    val unreadCount: Int,
    val joined: Boolean = true,
    /** Muted is the only thing that makes the count quiet; a mention or a follow does not pierce it (unread contract R11). */
    val muted: Boolean = false,
    /** Marked unread with nothing countable: unread with the quiet dot when there is no count. */
    val markedUnread: Boolean = false
)

internal fun homeConversationMutedIndicatorIcon(muted: Boolean): RaftLucideIconName? =
    if (muted) RaftLucideIconName.BellOff else null

/**
 * The Home list's Search and Activity entry rows show only where the shell's own navigation (the
 * phone bottom bar or the wide rail, [appShellNavCarriesSearchAndActivity]) does not carry them.
 */
internal fun homeSidebarShowsSearchAndActivityRows(searchAndActivityOnShellNav: Boolean): Boolean =
    !searchAndActivityOnShellNav

/** Activity row aside: the pink unread count, or the quiet total when nothing is unread. */
internal data class HomeActivitySidebarProjection(
    val unreadCount: Int,
    val totalLabel: String?
)

@Page(RAFT_HOME_PAGE, supportInLocal = true)
internal class ComposeRaftHomePage : build.raft.app.base.BasePager() {
    override fun willInit() {
        super.willInit()
        setContent { RaftHomePageContent(raftPageVisibleResumeTick) }
    }
}

@Serializable
data class RaftServerSwitcherItem(
    val id: String = "",
    val name: String = "",
    val slug: String = "",
    val avatarUrl: String? = null,
    /** Legacy broader unread is presentation-only fallback when Activity is unknown. */
    val broaderUnreadCount: Int = 0,
    /** Present means known, including an authoritative zero. */
    val activityUnreadCount: Long? = null,
    val serverPushMuted: Boolean = false,
    /** `GET /api/servers` `publicPageLive`; drives the Globe mark next to the server name. */
    val publicPageLive: Boolean = false,
)

internal data class HomeServerSwitcherBadgePresentation(
    val kind: HomeServerSwitcherBadgeKind,
    val label: String? = null,
    val muted: Boolean = false,
)

internal enum class HomeServerSwitcherBadgeKind {
    None,
    ActivityNumber,
    BroaderUnreadNumber
}

internal fun homeServerSwitcherBadgePresentation(
    server: RaftServerSwitcherItem
): HomeServerSwitcherBadgePresentation {
    val exactLabel = server.activityUnreadCount?.let { count -> formatHomeSidebarBadgeCount(count) }
    val broaderLabel = formatHomeSidebarBadgeCount(server.broaderUnreadCount)
    return when {
        exactLabel != null ->
            HomeServerSwitcherBadgePresentation(
                kind = HomeServerSwitcherBadgeKind.ActivityNumber,
                label = exactLabel,
                muted = server.serverPushMuted
            )
        server.activityUnreadCount == 0L ->
            HomeServerSwitcherBadgePresentation(
                kind = HomeServerSwitcherBadgeKind.None,
                muted = server.serverPushMuted
            )
        broaderLabel != null ->
            HomeServerSwitcherBadgePresentation(
                kind = HomeServerSwitcherBadgeKind.BroaderUnreadNumber,
                label = broaderLabel,
                muted = server.serverPushMuted
            )
        else -> HomeServerSwitcherBadgePresentation(kind = HomeServerSwitcherBadgeKind.None)
    }
}

@Serializable
data class RaftHomeConversationItem(
    val id: String = "",
    val name: String = "",
    val kind: String = "",
    val channelType: String? = null,
    val unreadCount: Int = 0,
    val lastMessageAt: String? = null,
    val lastMessagePreview: String? = null,
    val lastMessageSenderName: String? = null,
    val createdAt: String? = null,
    val description: String? = null,
    val avatarLabel: String = name.take(2).uppercase(),
    val avatarWireValue: String? = null,
    val peerType: String? = null,
    val presenceMemberId: String? = null,
    val hasDraft: Boolean = false,
    val joined: Boolean = true,
    val archived: Boolean = false,
    val activityMuted: Boolean = false,
    val activityMuteSupported: Boolean = false,
    // task #396 / slock #17858: external bridge provider ("slack", "feishu") from `channel.bridge.provider`:
    // the provider's glyph and the External section ([isHomeExternalSectionChannel]).
    val bridgeProvider: String? = null,
    /** A bridged channel's stopped sync: the warning Badge at the row's end (botiverse/slock #16042, #17858). */
    @SerialName("slackSyncProblem")
    val bridgeSyncProblem: RaftBridgeSyncProblem? = null,
    /** Provider-specific tooltip reason for [bridgeSyncProblem] (botiverse/slock #17858). */
    val bridgeSyncReason: RaftBridgeSyncReason? = null,
    /** Channel `guestVisible`; combine with the server's publicPageLive via [channelOnPublicPage]. */
    val guestVisible: Boolean = false,
    /** Channel `hasExternalRelation` (a Guest or an open external invite); see [raftChannelKindGlyph]. */
    val hasExternalRelation: Boolean = false,
    /**
     * An unread message here mentions the user (web unread summary `hasMention`, or a followed
     * thread's): the row's yellow @ sticker. Projected from the Home store's row `mentionCount`
     * and [build.raft.app.data.HomeSnapshot.followedThreadUnread].
     */
    val mentioned: Boolean = false,
    /**
     * Followed threads under this channel with new replies (web `threadUnread[channelId].count`):
     * the row's `[thread] N` segment. Projected from the Home store's followed-thread unread.
     */
    val followedThreadUnreadCount: Int = 0,
    /**
     * Marked unread with nothing countable (botiverse/slock #11795, [build.raft.app.data.HomeSnapshot.markedUnreadIds]):
     * with no count the row shows the quiet unread dot (web `QuietUnreadDot`); a count wins over it.
     */
    val markedUnread: Boolean = false,
    /**
     * A channel the person has not joined has new messages (the unread summary's `hasNew`,
     * [build.raft.app.data.HomeSnapshot.newMessageIds]): no count, so the quiet new dot (web
     * `showQuietNewDot`, unread contract R10).
     */
    val hasNew: Boolean = false,
    /**
     * Agent Lounge v0: set when this row is an agent's Lounge (web `AgentLoungeRow`), its own row
     * in Direct Messages or Pinned ([homeSidebarAgentLoungeItems]); null for every other row.
     */
    val agentLounge: RaftHomeAgentLoungeRow? = null,
    /**
     * Agent Lounge v0 (#15990): the agent's Lounge merged into this agent DM row so the agent
     * appears once in the sidebar (combined unread / @ / recency; selected while either side is
     * open; mark-read and close act on both). Null when not merged.
     */
    val mergedAgentLounge: RaftHomeAgentLoungeRow? = null,
    /** True when tapping this merged agent DM row opens the agent's Lounge (creating on first click). */
    val opensAgentLoungeOnClick: Boolean = false,
    /**
     * Agent Lounge v0 (`botiverse/slock#17269` / `#17277`): when this row stands for both an
     * agent's DM and its Lounge (both non-null), [unreadCount] split by side so the row shows one
     * count per side with unread (lock for Private chat, sofa for Lounge; plain total when both 0).
     */
    val dmSideUnread: Int? = null,
    val loungeSideUnread: Int? = null,
)

/** Whether this sidebar row matches [selectedConversationId] (including a merged Agent Lounge). */
internal fun RaftHomeConversationItem.matchesSidebarSelection(selectedConversationId: String?): Boolean {
    if (selectedConversationId.isNullOrBlank()) return false
    return id == selectedConversationId || mergedAgentLounge?.channelId == selectedConversationId
}

/** What a Lounge's sidebar row knows beyond a Home row: its agent and whether you joined it. */
@Serializable
data class RaftHomeAgentLoungeRow(
    val channelId: String,
    val unreadCount: Int = 0,
    val mentioned: Boolean = false,
    val agentId: String? = null,
    /** The agent's display name ("{Name}'s Lounge" is the row's own name). */
    val agentName: String = "",
    /** Joined (posted there): the menu offers Mute only then (web `canToggleActivityMute`). */
    val joined: Boolean = false,
)

data class RaftHomeServerDrawerSection(
    val server: RaftServerSwitcherItem,
    val expanded: Boolean = false,
    val status: HomeServerDrawerLoadStatus = HomeServerDrawerLoadStatus.Unloaded,
    val requestGeneration: Long = 0L,
    val errorCode: String? = null,
    val channels: List<RaftHomeConversationItem> = emptyList(),
    val directMessages: List<RaftHomeConversationItem> = emptyList(),
    val channelOrder: List<String> = emptyList(),
    val channelSortMode: String = "manual",
    val dmOrder: List<String> = emptyList(),
    val dmSortMode: String = "manual",
    val pinnedChannelIds: List<String> = emptyList(),
    val pinnedAgentIds: List<String> = emptyList(),
    val pinnedOrder: List<String> = emptyList(),
    val pinnedItems: List<SettingsServerSidebarPinnedItem> = emptyList(),
    val pinnedSortMode: String = "manual",
    val hiddenDmIds: List<String> = emptyList()
)

data class RaftServerDrawerUserHeader(
    val displayName: String,
    val memberId: String? = null,
    val serverId: String? = null,
    val avatarWireValue: String? = null,
    val avatarLabel: String = displayName.take(2).uppercase()
)

data class RaftHomeServerDrawerHostedSection(
    val header: RaftHomeServerDrawerSection,
    val normalizedContent: HomeServerDrawerNormalizedContent,
    val hasCachedConversations: Boolean
)

internal class HomeServerDrawerInteractiveMarkerGate {
    private var claimedGeneration: Long? = null

    fun claim(generation: Long): Boolean {
        if (claimedGeneration == generation) return false
        claimedGeneration = generation
        return true
    }
}

internal sealed interface RaftHomeServerDrawerRow {
    val key: String

    data class ServerHeader(
        val section: RaftHomeServerDrawerSection
    ) : RaftHomeServerDrawerRow {
        override val key: String = "server:${section.server.id}"
    }

    data class SectionHeader(
        val serverId: String,
        val section: RaftHomeConversationSection,
        val count: Int
    ) : RaftHomeServerDrawerRow {
        override val key: String = "section:$serverId:${section.name.lowercase()}"
    }

    data class Conversation(
        val serverId: String,
        val section: RaftHomeConversationSection,
        val item: RaftHomeConversationItem
    ) : RaftHomeServerDrawerRow {
        override val key: String = "conversation:$serverId:${section.name.lowercase()}:${item.id}"
    }

    data class Skeleton(
        val serverId: String,
        val index: Int
    ) : RaftHomeServerDrawerRow {
        override val key: String = "skeleton:$serverId:$index"
    }

    data class Error(
        val serverId: String,
        val code: String,
        val hasCache: Boolean
    ) : RaftHomeServerDrawerRow {
        override val key: String = "error:$serverId"
    }
}

@Serializable
data class RaftHomeNotificationItem(
    val id: String = "",
    val title: String = "",
    val body: String = "",
    val actionLabel: String = "",
    val primaryActionActive: Boolean = false,
    val targetId: String? = null,
    val kind: RaftHomeNotificationKind = RaftHomeNotificationKind.Warning,
    val icon: RaftHomeNotificationIcon = RaftHomeNotificationIcon.Default,
    /**
     * An account-security alert (web NotificationEntry `security`: a two-step verification reset
     * or a first password just set): listed first, its body never cut, and while it is listed the
     * bell wears the shield marker instead of the unread dot.
     */
    val security: Boolean = false,
    /**
     * Whether the row offers Dismiss (web `dismissalKey != null`): true by default for ordinary
     * notices; false for non-dismissible security alerts (two-step verification reset) unless set
     * true (a first password notice, `slock #19756`, which is both `security = true` and dismissible).
     */
    val dismissible: Boolean = !security,
    /** False while the primary action runs (web `action.disabled`). */
    val actionEnabled: Boolean = true,
    /**
     * Server-backed unread state (web NotificationEntry `unread`): true by default so local
     * notices retain legacy behavior; server-backed usage-limit notices flip to false once seen.
     */
    val unread: Boolean = true,
)

@Serializable
enum class RaftHomeNotificationKind { Warning, Info, Error }

@Serializable
enum class RaftHomeNotificationIcon { Default, WifiOff, CircleArrowUp, Info, ShieldAlert }

data class RaftHomeInlineError(
    val title: String,
    val detail: String,
    val code: String,
    val actionLabel: String = "",
    val traceId: String? = null,
)

internal data class RaftHomeInlineErrorVisibleCopy(
    val title: String,
    val detail: String,
    val actionLabel: String
)

internal fun RaftHomeInlineError.toVisibleCopy(): RaftHomeInlineErrorVisibleCopy =
    RaftHomeInlineErrorVisibleCopy(
        title = title,
        detail = detail,
        actionLabel = actionLabel
    )

internal fun RaftHomeServerDrawerRow.Error.visibleRetryLabel(localizedRetryLabel: String): String =
    localizedRetryLabel

@Serializable
enum class RaftAppPresence { Online, Offline, Unknown }

enum class RaftHomeConversationSection {
    Channel,
    JointChannel,
    DirectMessage,
    Pinned
}

enum class RaftHomeSidebarTopSelection {
    Search,
    Activity,
    Saved,
    Drafts
}

@Serializable
data class RaftHomeShellLabels(
    val search: String = "Search",
    val inbox: String = "Activity",
    val followedThreads: String = "Followed threads",
    val saved: String = "Saved",
    val drafts: String = "Drafts",
    val channels: String = "Channels",
    /** Title of the External section, where joint channels sit (web `layout.sidebar.external`, slock #15939). */
    val external: String = "External",
    val directMessages: String = "Direct Messages",
    val pinned: String = "Pinned",
    val pin: String = "Pin",
    val unpin: String = "Unpin",
    val markAsRead: String = "Mark as Read",
    val markAsUnread: String = "Mark as Unread",
    val markAllAsRead: String = "Mark All as Read",
    val mute: String = "Mute",
    val unmute: String = "Unmute",
    val closeChat: String = "Close Chat",
    val archive: String = "Archive",
    val leaveChannel: String = "Leave Channel",
    val copyChannelName: String = "Copy channel name",
    val channelNameCopied: String = "Channel name copied",
    val sortChannels: String = "Sort",
    val saveSort: String = "Save",
    val sortManual: String = "Manual",
    val sortRecent: String = "Recent",
    val sortAz: String = "A-Z",
    // task #512: custom sidebar sections (web channel-sections port).
    val moveToSection: String = "Move to section",
    /** Move-to-section target for the pinned section (web `layout.sidebar.pinned`). */
    val pinnedTarget: String = "Pinned",
    val sortMenuTitle: String = "Sort",
    val displaySection: String = "Display",
    val hideEmptySections: String = "Hide empty sections",
    val showJoinedChannelsOnly: String = "Joined channels only",
    val createChannel: String = "Create channel",
    val addConversationsMenu: String = "Add conversations",
    val sectionEmpty: String = "No conversations",
    val noChannelsYet: String = "No channels yet",
    val noJoinedChannels: String = "No joined channels",
    val pinnedSectionEmpty: String = "Long-press a channel or DM to pin it",
    val newSectionMenu: String = "New section",
    val selectSeveral: String = "Select several",
    val selectConversations: String = "Select conversations",
    val renameSection: String = "Edit section",
    val deleteSection: String = "Delete section",
    val deleteSectionTitle: String = "Delete section?",
    val newSectionTitle: String = "New section",
    val editSectionTitle: String = "Edit section",
    val createSection: String = "Create section",
    val sectionNameLabel: String = "Name",
    val sectionNamePlaceholder: String = "My Project",
    val addChannel: String = "Add channel",
    /** The External section's "+" (web `layout.sidebar.createExternalChannel`). */
    val createExternalChannel: String = "Create external channel",
    val noServersAvailable: String = "No servers available",
    val joinChineseCommunityServer: String = "Join Chinese Community",
    val joinCommunityServer: String = "Join Community",
    val switchOrCreateServer: String = "Switch or Create Server",
    val inviteHuman: String = "Invite Human",
    /** web `ui.serverSwitcher.notificationsMuted`: what a muted server's gray count reads as. */
    val serverNotificationsMuted: String = "Notifications muted"
) {
    companion object {
        @Composable
        fun localized(): RaftHomeShellLabels = RaftHomeShellLabels(
            search = stringResource(Res.string.home_nav_search),
            inbox = stringResource(Res.string.home_nav_activity),
            followedThreads = stringResource(Res.string.home_nav_followed_threads),
            saved = stringResource(Res.string.home_nav_saved),
            drafts = stringResource(Res.string.home_nav_drafts),
            channels = stringResource(Res.string.home_section_channels),
            external = stringResource(Res.string.home_section_external),
            directMessages = stringResource(Res.string.home_section_direct_messages),
            pinned = stringResource(Res.string.home_section_pinned),
            pin = stringResource(Res.string.home_action_pin),
            unpin = stringResource(Res.string.home_action_unpin),
            markAsRead = stringResource(Res.string.home_action_mark_as_read),
            markAsUnread = stringResource(Res.string.home_action_mark_as_unread),
            markAllAsRead = stringResource(Res.string.home_action_mark_all_as_read),
            mute = stringResource(Res.string.home_action_mute),
            unmute = stringResource(Res.string.home_action_unmute),
            closeChat = stringResource(Res.string.home_action_close_chat),
            archive = stringResource(Res.string.home_action_archive),
            leaveChannel = stringResource(Res.string.channel_settings_leave),
            copyChannelName = stringResource(Res.string.home_action_copy_channel_name),
            channelNameCopied = stringResource(Res.string.home_channel_name_copied),
            sortChannels = stringResource(Res.string.home_action_sort),
            saveSort = stringResource(Res.string.common_save),
            sortManual = stringResource(Res.string.home_sort_manual),
            sortRecent = stringResource(Res.string.home_sort_recent),
            sortAz = stringResource(Res.string.home_sort_az),
            moveToSection = stringResource(Res.string.home_section_move_to),
            pinnedTarget = stringResource(Res.string.home_section_move_to_pinned),
            sortMenuTitle = stringResource(Res.string.home_section_menu_sort_title),
            displaySection = stringResource(Res.string.home_section_menu_display_title),
            hideEmptySections = stringResource(Res.string.home_section_hide_empty),
            showJoinedChannelsOnly = stringResource(Res.string.home_section_joined_channels_only),
            createChannel = stringResource(Res.string.home_section_create_channel),
            addConversationsMenu = stringResource(Res.string.home_section_add_conversations_menu),
            sectionEmpty = stringResource(Res.string.home_section_empty),
            noChannelsYet = stringResource(Res.string.home_channels_empty),
            noJoinedChannels = stringResource(Res.string.home_channels_empty_joined_only),
            pinnedSectionEmpty = stringResource(Res.string.home_section_pinned_empty),
            newSectionMenu = stringResource(Res.string.home_section_new_menu),
            selectSeveral = stringResource(Res.string.home_sidebar_selection_select_several),
            selectConversations = stringResource(Res.string.home_sidebar_selection_select_conversations),
            renameSection = stringResource(Res.string.home_section_rename),
            deleteSection = stringResource(Res.string.home_section_delete),
            deleteSectionTitle = stringResource(Res.string.home_section_delete_title),
            newSectionTitle = stringResource(Res.string.home_section_new_title),
            editSectionTitle = stringResource(Res.string.home_section_edit_title),
            createSection = stringResource(Res.string.home_section_create),
            sectionNameLabel = stringResource(Res.string.home_section_name_label),
            sectionNamePlaceholder = stringResource(Res.string.home_section_name_placeholder),
            addChannel = stringResource(Res.string.home_action_add_channel),
            createExternalChannel = stringResource(Res.string.home_section_create_external_channel),
            noServersAvailable = stringResource(Res.string.home_state_no_servers),
            joinChineseCommunityServer = stringResource(Res.string.home_server_switcher_join_chinese_community),
            joinCommunityServer = stringResource(Res.string.home_server_switcher_join_community),
            switchOrCreateServer = stringResource(Res.string.home_server_switcher_switch_or_create),
            inviteHuman = stringResource(Res.string.home_server_switcher_invite_human),
            serverNotificationsMuted = stringResource(Res.string.home_server_switcher_notifications_muted)
        )
    }
}

@Serializable
internal data class RaftHomePayload(
    val instanceId: String = "",
    val currentServerName: String = "Raft Android",
    val currentServerId: String = "",
    val servers: List<RaftServerSwitcherItem> = emptyList(),
    val channels: List<RaftHomeConversationItem> = emptyList(),
    val directMessages: List<RaftHomeConversationItem> = emptyList(),
    val selectedChannelId: String? = null,
    val inboxUnreadCount: Int = 0,
    val savedCount: Int = 0,
    val notifications: List<RaftHomeNotificationItem> = emptyList(),
    val serverSwitcherExpanded: Boolean = false,
    val contentRefreshing: Boolean = false,
    val headerSyncUpdating: Boolean = false,
    val contentRefreshEnabled: Boolean = true,
    val applyTopSafeArea: Boolean = true,
    val activitySelected: Boolean = false,
    val channelOrder: List<String> = emptyList(),
    val channelSortMode: String = "manual",
    val dmOrder: List<String> = emptyList(),
    val dmSortMode: String = "manual",
    val pinnedChannelIds: List<String> = emptyList(),
    val pinnedAgentIds: List<String> = emptyList(),
    val pinnedOrder: List<String> = emptyList(),
    val pinned: List<SettingsServerSidebarPinnedItem> = emptyList(),
    val pinnedSortMode: String = "manual",
    val hiddenDmIds: List<String> = emptyList(),
    val canArchiveChannels: Boolean = false,
    /** Web `canCreateAnyChannel(capabilities)` (`serverPermissions.ts`). */
    val canCreateChannel: Boolean = true,
    val bottomContentPaddingDp: Float = 24f,
    val labels: RaftHomeShellLabels = RaftHomeShellLabels()
)

private val homeConversationOpenBarrier = HomeConversationOpenBarrier()

private const val HomePullToRefreshEnabled = true

internal fun homePullToRefreshEnabled(contentRefreshEnabled: Boolean): Boolean =
    contentRefreshEnabled && HomePullToRefreshEnabled

/**
 * artin task #22: during a user pull the pull indicator is the only refresh chrome.
 * Once cached conversations are already displayed on screen, background refresh stays silent in the header.
 */
internal fun homeHeaderRefreshIndicatorVisible(
    contentRefreshing: Boolean,
    pullRefreshing: Boolean,
    hasDisplayedContent: Boolean = false,
): Boolean =
    !hasDisplayedContent &&
        raftHeaderRefreshIndicatorVisible(refreshing = contentRefreshing, pullRefreshing = pullRefreshing)

@Composable
private fun RaftHomePageContent(routeVisibleTick: Int = 0) {
    val pager = LocalActivity.current.getPager() as Pager
    val bridge = Utils.bridgeModule(pager.pagerId)
    var payloadText by remember { mutableStateOf(pager.pageData.params.optString("payload")) }
    var instanceId by remember { mutableStateOf(pager.pageData.params.optString("instanceId")) }
    DisposableEffect(pager) {
        val observer =
            object : IPagerEventObserver {
                override fun onPagerEvent(pagerEvent: String, eventData: JSONObject) {
                    if (pagerEvent != HOME_PAGE_DATA_EVENT) return
                    eventData.optString("payload").takeIf { it.isNotBlank() }?.let {
                        payloadText = it
                    }
                    eventData.optString("instanceId").takeIf { it.isNotBlank() }?.let {
                        instanceId = it
                    }
                }
            }
        pager.addPagerEventObserver(observer)
        onDispose { pager.removePagerEventObserver(observer) }
    }
    val payloadTrace = rememberHomePayloadTrace(
        payloadText,
        instanceId
    )
    val payload = payloadTrace.payload
    LaunchedEffect(payloadText, instanceId) {
        bridge.log(
            "home_launch_payload_parse source=pageData result=${payloadTrace.result} " +
                "responseBytes=${payloadTrace.responseBytes} durationMs=${payloadTrace.durationMs} dispatcher=caller"
        )
    }
    LaunchedEffect(payload.instanceId, payload.channels.size, payload.directMessages.size) {
        bridge.log("home_render instanceId=${payload.instanceId} channels=${payload.channels.size} dms=${payload.directMessages.size}")
    }
    val sharedStores = remember { RaftSharedStoreRegistry.get(bridge) }
    val standaloneHomeStore =
        remember(sharedStores) {
            val homeDataSource =
                SharedHomeDataSource(
                    sessionStore = sharedStores.authStore,
                    api = NetworkRaftHomeApi(sharedStores.networkClient),
                    announcementsApi = NetworkRaftAnnouncementsRemindersApi(sharedStores.networkClient),
                    computersApi = RaftComputersNetworkApi(sharedStores.networkClient),
                    serverMembersStore = sharedStores.serverMembersStore,
                    parseHome = { networkPayload, session ->
                        parseRaftHome(networkPayload, session) { message -> bridge.log(message) }
                    },
                    diagnosticsLogger = { message -> bridge.log("standalone_home $message") }
                )
            sharedStores.getOrCreateHomeStore(
                dataSource = homeDataSource,
                diagnosticsLogger = { message -> bridge.log("standalone_home $message") }
            )
        }
    val standaloneLastSilentPullAt = remember(payload.currentServerId) { LongArray(1) { Long.MIN_VALUE } }
    LaunchedEffect(routeVisibleTick, payload.instanceId) {
        if (
            activityPageDidAppearShouldRefresh(routeVisibleTick) &&
            payload.instanceId.isNotBlank()
        ) {
            standaloneHomeStore.dispatch(SharedHomeIntent.ForegroundRefresh)
        }
    }
    val agentStatusResolver =
        rememberRaftScopedAgentStatusResolver(sharedStores.serverMembersStore, payload.currentServerId)
    val memberAvatarResolver =
        rememberRaftMemberAvatarResolver(
            serverId = payload.currentServerId,
            serverMembersStore = sharedStores.serverMembersStore,
        )
    val memberAppBotResolver =
        rememberRaftMemberAppBotResolver(sharedStores.serverMembersStore, payload.currentServerId)
    val pinnedMemberProfileResolver =
        rememberPinnedMemberProfileResolver(
            serverMembersStore = sharedStores.serverMembersStore,
            serverId = ServerId(payload.currentServerId),
            pinnedItems = payload.pinned,
        )
    val standaloneChannelRepository =
        remember(sharedStores) {
            RealChannelRepository(
                sessionStore = sharedStores.authStore,
                networkClient = sharedStores.networkClient,
                warningLogger = { message -> bridge.log("standalone_home_channel_repository $message") }
            )
        }
    val standaloneScope = rememberCoroutineScope()
    val unableToOpenDirectMessage = stringResource(Res.string.home_error_open_direct_message)
    val failedToOpenDirectMessage = stringResource(Res.string.home_error_open_direct_message_failed)
    val noDirectMessagePermission = stringResource(Res.string.home_error_open_direct_message_permission)
    val errorStrings = localizedErrorPresentationStrings()
    LaunchedEffect(sharedStores.serverMembersStore, payload.currentServerId) {
        val serverId = payload.currentServerId.trim().takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        sharedStores.serverMembersStore.refreshMembers(ServerId(serverId), DataRequestPriority.Background)
    }
    fun unsupportedStandaloneHomeAction(action: String, itemId: String? = null) {
        bridge.log("standalone_home_unsupported_action action=$action itemId=${itemId.orEmpty()}")
    }
    // The emoji picker (section icons) keeps skin tone and frequently used emoji per account,
    // keyed like the thread's Add Reaction picker (sindresorhus, #3963).
    val emojiPickerOwnerKey by produceState<String?>(null, sharedStores) {
        value =
            runCatchingPreservingCancellation { sharedStores.authStore.readSession() }.getOrNull()?.user?.id?.let { accountId ->
                messageBodyFontSizeOwnerKey(sharedStores.apiEnvironmentStore.current().apiBaseUrl, accountId)
            }
    }
    val standaloneRuntimeUsageAccess = rememberShellRuntimeAccountUsageAccess()
    CompositionLocalProvider(
        LocalMembersRuntimeAccountUsageAccess provides standaloneRuntimeUsageAccess,
        LocalRaftEmojiPickerOwnerKey provides emojiPickerOwnerKey,
    ) {
    RaftStructuralHomeShell(
        currentServerName = payload.currentServerName,
        currentServerId = payload.currentServerId,
        servers = payload.servers,
        channels = payload.channels,
        directMessages = payload.directMessages,
        selectedChannelId = payload.selectedChannelId,
        inboxUnreadCount = payload.inboxUnreadCount,
        savedCount = payload.savedCount,
        notifications = payload.notifications,
        contentRefreshing = payload.contentRefreshing,
        headerSyncUpdating = payload.headerSyncUpdating,
        contentRefreshEnabled = payload.contentRefreshEnabled,
        serverSwitcherExpanded = payload.serverSwitcherExpanded,
        applyTopSafeArea = payload.applyTopSafeArea,
        activitySelected = payload.activitySelected,
        channelOrder = payload.channelOrder,
        channelSortMode = payload.channelSortMode,
        dmOrder = payload.dmOrder,
        dmSortMode = payload.dmSortMode,
        pinnedChannelIds = payload.pinnedChannelIds,
        pinnedAgentIds = payload.pinnedAgentIds,
        pinnedOrder = payload.pinnedOrder,
        pinnedItems = payload.pinned,
        pinnedSortMode = payload.pinnedSortMode,
        hiddenDmIds = payload.hiddenDmIds,
        canArchiveChannels = payload.canArchiveChannels,
        canCreateChannel = payload.canCreateChannel,
        showBottomBar = false,
        bottomContentPadding = payload.bottomContentPaddingDp.dp,
        outerPadding = 0.dp,
        labels = RaftHomeShellLabels.localized(),
        onServerBadgeClick = { unsupportedStandaloneHomeAction("toggleServerSwitcher") },
        onServerSwitcherDismiss = { unsupportedStandaloneHomeAction("dismissServerSwitcher") },
        onServerSelected = { unsupportedStandaloneHomeAction("selectServer", it) },
        onServerOrderChange = { order -> standaloneHomeStore.dispatch(SharedHomeIntent.ReorderServers(order)) },
        onCreateServerClick = { unsupportedStandaloneHomeAction("createServer") },
        onCreateChannelClick = { unsupportedStandaloneHomeAction("createChannel") },
        onInboxClick = { unsupportedStandaloneHomeAction("openInbox") },
        onFollowedThreadsClick = { unsupportedStandaloneHomeAction("openFollowedThreads") },
        onSavedClick = { unsupportedStandaloneHomeAction("openSaved") },
        onSearchClick = { unsupportedStandaloneHomeAction("openSearch") },
        onNotificationView = { unsupportedStandaloneHomeAction("viewNotification", it.id) },
        onNotificationDismiss = { unsupportedStandaloneHomeAction("dismissNotification", it.id) },
        onRefresh = { standaloneHomeStore.dispatch(SharedHomeIntent.Refresh) },
        onSilentRefresh = {
            val now = defaultNowMillis()
            val last = standaloneLastSilentPullAt[0]
            if (last == Long.MIN_VALUE || now < last || now - last >= RAFT_FRESHNESS_COALESCE_MILLIS) {
                standaloneLastSilentPullAt[0] = now
                standaloneHomeStore.dispatch(SharedHomeIntent.ForegroundRefresh)
            }
        },
        onChannelSortModeChange = { unsupportedStandaloneHomeAction("setChannelSortMode", it.wireValue) },
        onSidebarOrderChange = { target, order -> standaloneHomeStore.dispatch(target.toReorderSidebarIntent(order)) },
        onDmSortModeChange = { unsupportedStandaloneHomeAction("setDmSortMode", it.wireValue) },
        onPinnedSortModeChange = { unsupportedStandaloneHomeAction("setPinnedSortMode", it.wireValue) },
        onChannelClick = { conversationId -> openThreadPageFromConversationId(pager, payload, conversationId) },
        onPinnedMemberClick = { identity ->
            standaloneScope.launch {
                val homeSnapshot = standaloneHomeStore.snapshotFor(ServerId(payload.currentServerId))
                val result =
                    standaloneChannelRepository.openPinnedMemberDirectMessage(
                        identity = identity,
                        homeSnapshot = homeSnapshot,
                        serverId = ServerId(payload.currentServerId),
                    )
                        ?: return@launch
                when (result) {
                    is DataResult.Content -> {
                        standaloneHomeStore.dispatch(SharedHomeIntent.Refresh)
                        pager.openThreadPageFromConversation(
                            result.data.conversation,
                            "${payload.instanceId}:${identity.kind.memberKindWireValue()}:${identity.memberId.value}",
                            payload.currentServerId,
                        )
                    }
                    is DataResult.Empty -> bridge.toast(unableToOpenDirectMessage)
                    is DataResult.Error ->
                        bridge.errorToast(
                            homeDirectMessageOpenFailureMessage(
                                failedToOpenDirectMessage,
                                result.error,
                                errorStrings
                            ),
                            result.error.traceId
                        )
                    is DataResult.NoPermission -> bridge.errorToast(noDirectMessagePermission, result.blocker)
                }
            }
        },
        onChannelLongPress = { _, _ -> },
        onPinToggle = { conversationId ->
            unsupportedStandaloneHomeAction("togglePinned", conversationId)
        },
        onReadToggle = { conversationId, markUnread ->
            unsupportedStandaloneHomeAction(if (markUnread) "markUnread" else "markRead", conversationId)
        },
        onChannelActivityMuteToggle = { conversationId, muted ->
            standaloneHomeStore.dispatch(SharedHomeIntent.SetChannelActivityMuted(conversationId, muted))
        },
        onCloseDirectMessage = { conversationId ->
            unsupportedStandaloneHomeAction("closeDm", conversationId)
        },
        onArchiveChannel = { conversationId ->
            unsupportedStandaloneHomeAction("archiveChannel", conversationId)
        },
        onLeaveChannel = { conversationId ->
            unsupportedStandaloneHomeAction("leaveChannel", conversationId)
        },
        onCopyChannelName = { name, toast ->
            bridge.copyToPasteboard(name)
            bridge.briefToast(toast)
        },
        agentStatusResolver = agentStatusResolver,
        memberAvatarResolver = memberAvatarResolver,
        memberAppBotResolver = memberAppBotResolver,
        pinnedMemberProfileResolver = pinnedMemberProfileResolver,
        diagnosticsLogger = bridge::log
    )
    }
}

internal fun homeDirectMessageOpenFailureMessage(
    prefix: String,
    error: ScreenError,
    errorStrings: ErrorPresentationStrings
): String =
    "$prefix: ${error.userFacingMessage(errorStrings)}"

/**
 * #228: open the thread page for a conversation that the sidebar / pinned list
 * references by id. Replaces the prior host-bridge action path
 * which went through the host bridge and silently failed to preserve surfaceKind.
 * Direct scoped navigation to `compose_thread` keeps surfaceKind intact
 * so the thread page's `#226` showMembers/showSettings guards and `#227` header label
 * both see the correct kind (Channel / DirectMessage / ReplyThread).
 */
private fun openThreadPageFromConversationId(
    pager: Pager,
    payload: RaftHomePayload,
    conversationId: String
) {
    val launchPayload =
        buildHomeConversationThreadLaunchPayload(payload, conversationId)
            ?: return
    if (!homeConversationOpenBarrier.tryAcquire(launchPayload.instanceId)) return
    pager.openRaftPage(THREAD_PAGE, threadLaunchPageData(launchPayload).withRaftConversationServer(payload.currentServerId))
}

private fun Pager.openThreadPageFromConversation(
    conversation: HomeDirectMessageRow,
    instanceIdOverride: String,
    conversationServerId: String?,
) {
    val launchPayload =
        buildStandaloneConversationThreadLaunchPayload(
            conversation = conversation.toThreadLaunchConversationIdentity(),
            timeContext = null,
            instanceIdOverride = instanceIdOverride
        ) ?: return
    openRaftPage(THREAD_PAGE, threadLaunchPageData(launchPayload).withRaftConversationServer(conversationServerId))
}

/**
 * The pinned member's DM, or null while an earlier tap is still opening it (that tap opens it).
 * A DM [homeSnapshot] already lists opens without waiting on the server.
 */
internal suspend fun ChannelRepository.openPinnedMemberDirectMessage(
    identity: MemberDetailIdentity,
    homeSnapshot: HomeSnapshot?,
    directMessageOpens: RaftDirectMessageOpens = RaftDirectMessageOpens.shared,
    serverId: ServerId? = homeSnapshot?.server?.id,
): DataResult<OpenDirectMessageResult>? =
    when (identity.kind) {
        MemberKind.Agent, MemberKind.Human ->
            directMessageOpens.open(
                channelRepository = this,
                serverId = serverId?.value?.trim()?.takeIf { it.isNotBlank() }?.let(::ServerId) ?: homeSnapshot?.server?.id,
                peerKind = identity.kind,
                peerId = identity.memberId,
                homeSnapshot = homeSnapshot
            )
        MemberKind.System -> DataResult.Empty(EmptyReason.NoChannels)
        MemberKind.External -> DataResult.Empty(EmptyReason.NoChannels)
    }

internal class HomeConversationOpenBarrier(
    private val windowMillis: Long = 800L,
    private val nowMillis: () -> Long = { defaultNowMillis() }
) {
    private val lastOpenedAtByKey = mutableMapOf<String, Long>()

    fun tryAcquire(key: String): Boolean {
        val cleanKey = key.trim()
        if (cleanKey.isBlank()) return false
        val now = nowMillis()
        val lastOpenedAt = lastOpenedAtByKey[cleanKey]
        if (lastOpenedAt != null && now >= lastOpenedAt && now - lastOpenedAt < windowMillis) {
            return false
        }
        pruneExpired(now)
        lastOpenedAtByKey[cleanKey] = now
        return true
    }

    private fun pruneExpired(now: Long) {
        val iterator = lastOpenedAtByKey.iterator()
        while (iterator.hasNext()) {
            val openedAt = iterator.next().value
            if (now < openedAt || now - openedAt >= windowMillis) {
                iterator.remove()
            }
        }
    }
}

internal fun buildHomeConversationThreadLaunchPayload(
    payload: RaftHomePayload,
    conversationId: String
): WireThreadLaunchPayload? {
    val conversation =
        payload.channels.firstOrNull { it.id == conversationId }
            ?: payload.directMessages.firstOrNull { it.id == conversationId }
            ?: return null
    return buildStandaloneConversationThreadLaunchPayload(
        conversation = conversation.toThreadLaunchConversationIdentity() ?: return null,
        timeContext = null,
        instanceIdOverride = "${payload.instanceId}:$conversationId"
    )
}

private fun RaftHomeConversationItem.toThreadLaunchConversationIdentity(): ThreadLaunchConversationIdentity? {
    val cleanId = id.takeIf { it.isNotBlank() } ?: return null
    val conversationKind = parseConversationKindOrNull(kind) ?: return null
    val threadId = ThreadId(cleanId)
    val channelId = ChannelId(cleanId)
    return ThreadLaunchConversationIdentity(
        threadId = threadId,
        channelId = channelId,
        channelType =
            when (conversationKind) {
                ConversationKind.Channel -> channelType?.takeIf { it.isNotBlank() } ?: kind
                ConversationKind.Joint -> conversationKind.toWireChannelKindOrNull()
                else -> null
            },
        threadStreamChannelIdHint =
            if (conversationKind == ConversationKind.Thread) {
                channelId
            } else {
                null
            },
        kind = conversationKind,
        dmPeerIdentity =
            if (conversationKind == ConversationKind.DirectMessage) {
                memberDetailIdentityFromWire(
                    memberId = presenceMemberId,
                    kindWireValue = peerType,
                    source = MemberDetailIdentitySource.DirectoryDmPeer
                )
            } else {
                null
            }
    )
}

/**
 * One state of `components.home.titlebar.states`: a variant of the case in the web repo's
 * packages/visual-testing/shared/sharedCases.json (`variants[].props`), field for field, so this
 * board renders the same four states as web's HomeTitlebarVisualCaseView.
 */
internal data class HomeTitlebarVisualState(
    val id: String,
    val name: String,
    val serverName: String,
    /** `serverAvatar: "image"`: the server has an uploaded avatar; otherwise its initial. */
    val serverAvatar: Boolean = false,
    val otherServerUnread: Boolean = false,
    val otherServerName: String? = null,
    val switcherOpen: Boolean = false,
)

/** sharedCases.json `components.home.titlebar.states` variants, in the manifest's order. */
internal val HomeTitlebarVisualStates: List<HomeTitlebarVisualState> =
    listOf(
        HomeTitlebarVisualState(
            id = "other-server-unread",
            name = "Other-server unread · long name",
            serverName = "Raft Product Design Workspace",
            otherServerUnread = true
        ),
        HomeTitlebarVisualState(
            id = "short-name-avatar",
            name = "Short name · server avatar",
            serverName = "Raft Mobile",
            serverAvatar = true
        ),
        HomeTitlebarVisualState(
            id = "long-name-ellipsis",
            name = "Long name ellipsis · chevron visible",
            serverName = "Raft Product Design Workspace"
        ),
        HomeTitlebarVisualState(
            id = "switcher-open",
            name = "Expanded server switcher",
            serverName = "Raft Product Design Workspace",
            serverAvatar = true,
            otherServerName = "Raft Community",
            switcherOpen = true
        )
    )

// Web's fixture server (`/s/visual`) and the other server its unread mock marks unread.
private const val HomeTitlebarVisualServerId = "visual-server"
private const val HomeTitlebarVisualServerSlug = "visual"
private const val HomeTitlebarVisualOtherServerId = "visual-other-server"
// slock VisualTestingCases `VISUAL_SERVER_AVATAR_URL`: web server avatars are uploaded images, so
// the case uses one fixed inline 8x8 picture (ink ground, two cyan eyes, a white mouth); the
// same data URI here, not the agents' pixel robot.
private const val HomeTitlebarVisualAvatar =
    "data:image/svg+xml,%3Csvg%20xmlns%3D%22http%3A%2F%2Fwww.w3.org%2F2000%2Fsvg%22%20viewBox%3D%220%200%208%208%22%20shape-rendering%3D%22crispEdges%22%3E%3Crect%20width%3D%228%22%20height%3D%228%22%20fill%3D%22%23141111%22%2F%3E%3Crect%20x%3D%221%22%20y%3D%221%22%20width%3D%222%22%20height%3D%222%22%20fill%3D%22%2327C6F0%22%2F%3E%3Crect%20x%3D%225%22%20y%3D%221%22%20width%3D%222%22%20height%3D%222%22%20fill%3D%22%2327C6F0%22%2F%3E%3Crect%20x%3D%222%22%20y%3D%225%22%20width%3D%224%22%20height%3D%222%22%20fill%3D%22%23FFFFFF%22%2F%3E%3C%2Fsvg%3E"

/**
 * The servers a [HomeTitlebarVisualState] puts in the switcher (web primeHomeTitlebarState): the
 * current one, then another only when the state needs it — unread (3 unread activities) for
 * `otherServerUnread`, a named, read community for `otherServerName`.
 */
internal fun HomeTitlebarVisualState.visualServers(): List<RaftServerSwitcherItem> {
    val current =
        RaftServerSwitcherItem(
            id = HomeTitlebarVisualServerId,
            name = serverName,
            slug = HomeTitlebarVisualServerSlug,
            avatarUrl = if (serverAvatar) HomeTitlebarVisualAvatar else null
        )
    val other =
        when {
            otherServerName != null ->
                RaftServerSwitcherItem(
                    id = "visual-community-server",
                    name = otherServerName,
                    slug = otherServerName.lowercase().replace(Regex("\\s+"), "-")
                )
            otherServerUnread ->
                RaftServerSwitcherItem(
                    id = HomeTitlebarVisualOtherServerId,
                    name = "Raft Community",
                    slug = "raft-community",
                    activityUnreadCount = 3
                )
            else -> null
        }
    return listOfNotNull(current, other)
}

// Web: each state is the real phone sidebar in a 342px frame, 62px tall (the bar), 340px with the
// switcher open.
private val HomeTitlebarVisualFrameWidth = 342.dp
private val HomeTitlebarVisualBarFrameHeight = 62.dp
private val HomeTitlebarVisualSwitcherFrameHeight = 340.dp

@Composable
internal fun HomeTitlebarVisualScreen() {
    val labels = RaftHomeShellLabels.localized()
    Box(modifier = Modifier.width(390.dp).height(844.dp).background(RaftTheme.colors.layerCanvas)) {
        Column(
            modifier = Modifier.width(HomeTitlebarVisualFrameWidth).padding(top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            HomeTitlebarVisualStates.forEach { state ->
                HomeTitlebarDesignLabel(state.name.uppercase())
                val servers = state.visualServers()
                Box(
                    modifier =
                        Modifier
                            .width(HomeTitlebarVisualFrameWidth)
                            .height(if (state.switcherOpen) HomeTitlebarVisualSwitcherFrameHeight else HomeTitlebarVisualBarFrameHeight)
                            .clipToBounds()
                ) {
                    // The real Home shell, as web renders its real Sidebar in each frame.
                    RaftStructuralHomeShell(
                        currentServerName = state.serverName,
                        currentServerId = HomeTitlebarVisualServerId,
                        servers = servers,
                        homeServerAvatarEnabled = true,
                        serverSwitcherExpanded = state.switcherOpen,
                        applyTopSafeArea = false,
                        showBottomBar = false,
                        outerPadding = 0.dp,
                        labels = labels,
                        onInviteHumanClick = {}
                    )
                }
            }
        }
    }
}

@Composable
internal fun HomeTitlebarServerSwitchVisualScreen() {
    val servers =
        remember {
            listOf(
                RaftServerSwitcherItem(
                    id = "server-a",
                    name = "Workspace A",
                    slug = "workspace-a",
                    avatarUrl = "pixel:paint"
                ),
                RaftServerSwitcherItem(
                    id = "server-b",
                    name = "Workspace B after switch",
                    slug = "workspace-b"
                )
            )
        }
    var currentServerId by remember { mutableStateOf(servers.first().id) }
    LaunchedEffect(Unit) {
        delay(700)
        currentServerId = servers.last().id
    }
    val currentServer = servers.first { server -> server.id == currentServerId }
    RaftStructuralHomeShell(
        currentServerName = currentServer.name,
        currentServerId = currentServer.id,
        servers = servers,
        homeServerAvatarEnabled = true,
        serverSwitcherExpanded = true,
        applyTopSafeArea = false,
        showBottomBar = false,
        outerPadding = 0.dp
    )
}

@Composable
internal fun HomeTitlebarLoadingVisualScreen() {
    val server =
        RaftServerSwitcherItem(
            id = "server-loading",
            name = "Loading workspace",
            slug = "loading-workspace"
        )
    // A capture: the skeleton rows show in the first frame, not after the 1s list delay.
    CompositionLocalProvider(LocalRaftListSkeletonDelayMillis provides 0L) {
        RaftStructuralHomeShell(
            currentServerName = server.name,
            currentServerId = server.id,
            servers = listOf(server),
            homeServerAvatarEnabled = true,
            showLoadingSkeletons = true,
            applyTopSafeArea = false,
            showBottomBar = false,
            outerPadding = 0.dp
        )
    }
}

@Composable
internal fun HomeTitlebarErrorVisualScreen() {
    val server =
        RaftServerSwitcherItem(
            id = "server-error",
            name = "Workspace with removed avatar",
            slug = "workspace-error"
        )
    RaftStructuralHomeShell(
        currentServerName = server.name,
        currentServerId = server.id,
        servers = listOf(server),
        homeServerAvatarEnabled = true,
        inlineError =
            RaftHomeInlineError(
                title = "Could not refresh Home",
                detail = "The last workspace identity remains available while content retries.",
                code = "home_network",
                actionLabel = "Retry"
            ),
        applyTopSafeArea = false,
        showBottomBar = false,
        outerPadding = 0.dp
    )
}

/** A design board's state label (`px-3 text-xs font-medium uppercase`), in ink: a label, not helper text (raft-ui 0.103). */
@Composable
private fun HomeTitlebarDesignLabel(text: String) {
    RaftText(
        text = text,
        style = RaftTheme.typography.caption,
        color = RaftTheme.colors.foreground,
        modifier = Modifier.padding(horizontal = 12.dp)
    )
}

@Composable
internal fun HomeTitlebarResizeVisualScreen() {
    var useLongServerName by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(300)
        useLongServerName = true
        delay(300)
        useLongServerName = false
        delay(300)
        useLongServerName = true
    }
    Box(modifier = Modifier.width(342.dp).height(110.dp).background(RaftColor.SurfaceWhite).padding(top = 48.dp)) {
        HomeTitlebar(
            serverName = if (useLongServerName) "Raft Android Workspace" else "Raft",
            hasOtherServerUnread = true,
            notifications = emptyList(),
            topSafeArea = 0.dp,
            onServerBadgeClick = { useLongServerName = !useLongServerName },
            onNotificationToggle = {}
        )
    }
}

@Composable
internal fun HomeNotificationCenterVisualScreen() {
    // Web's fixture (VisualTestingCases NotificationCenterVisualCaseView): a 56dp bar holding only
    // the phone bell at its end (`px-2`), opened, with the center hanging 8dp under it, 8dp from
    // both screen edges (raft-ui #737). The rest of the 390x844 viewport is the canvas.
    val notifications = visualHomeNotifications()
    Box(modifier = Modifier.width(390.dp).height(844.dp).background(RaftColor.SurfaceWhite)) {
        Box(
            modifier = Modifier.fillMaxWidth().height(HomeNotificationVisualBarHeight).padding(horizontal = 8.dp),
            contentAlignment = Alignment.CenterEnd
        ) {
            HomeNotificationBellButton(notifications, open = true, onToggle = {}, size = HomeNotificationTriggerSize)
        }
        HomeNotificationPopover(
            notifications = notifications,
            onView = {},
            onDismiss = {},
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = (HomeNotificationVisualBarHeight + HomeNotificationTriggerSize) / 2 + HomeNotificationPopoverBellGap)
                    .homeNotificationPopoverPhoneWidth(),
            minWidth = 0.dp,
            maxWidth = HomeNotificationPopoverPhoneMaxWidth
        )
    }
}

private val HomeNotificationVisualBarHeight = 56.dp

/**
 * artin's case (#629): 18 usage notices with two-line bodies, the popover hung under the Home head
 * as in the app. At the top the second row's View / Dismiss reach the popover's bottom edge, so the
 * list's bottom fade shows there is more; [scrolledToEnd] shows the last row with the list's
 * bottom padding under it.
 */
@Composable
internal fun HomeNotificationCenterManyVisualScreen(scrolledToEnd: Boolean = false) {
    val notifications = remember { visualManyHomeNotifications() }
    val scrollState = rememberScrollState(if (scrolledToEnd) Int.MAX_VALUE else 0)
    Box(modifier = Modifier.width(390.dp).height(640.dp).background(RaftColor.SurfaceWhite)) {
        HomeTitlebar(
            serverName = "Raft",
            hasOtherServerUnread = false,
            notifications = notifications,
            notificationCenterExpanded = true,
            topSafeArea = 0.dp,
            onServerBadgeClick = {},
            onNotificationToggle = {}
        )
        HomeNotificationPopover(
            notifications = notifications,
            onView = {},
            onDismiss = {},
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = homeNotificationPopoverTopOffset(0.dp, RaftTheme.controls.headHeight))
                    .homeNotificationPopoverPhoneWidth(),
            minWidth = 0.dp,
            maxWidth = HomeNotificationPopoverPhoneMaxWidth,
            scrollState = scrollState
        )
    }
}

private fun visualManyHomeNotifications(): List<RaftHomeNotificationItem> =
    List(18) { index ->
        val resumes = if (index == 0) "3 天后恢复" else "${18 - index} 小时后恢复"
        RaftHomeNotificationItem(
            id = "visual-usage-limit-$index",
            title = "Antigravity 已用完",
            body = "hetzner-ax42-cedar 上的 2 个 Agent 可能会暂停，$resumes。",
            actionLabel = "查看",
            kind = RaftHomeNotificationKind.Warning,
            // Server-backed usage notices, already seen: no unread mark (as in artin's capture).
            unread = false
        )
    }

/**
 * A pending two-step verification reset (web slock #12295): the bell with the shield marker and
 * the open phone popover listing the reset first (no Dismiss, body not cut), then an ordinary entry.
 */
@Composable
internal fun HomeNotificationCenterSecurityVisualScreen() {
    val recovery =
        build.raft.app.data.SecondFactorRecovery(
            status = build.raft.app.data.SecondFactorRecoveryStatus.Waiting,
            requestedAt = "2026-11-01T00:10:00.000Z",
            eligibleAt = "2026-11-04T00:10:00.000Z",
            expiresAt = "2026-11-11T00:10:00.000Z",
            setPasswordFirst = false,
        )
    val notifications =
        listOf(recovery.toHomeNotificationItem(secondFactorRecoveryNoticeCopy("Nov 4, 2026, 08:10"), cancelling = false)) +
            visualHomeNotifications().take(1)
    Box(modifier = Modifier.width(390.dp).height(640.dp).background(RaftColor.SurfaceWhite)) {
        HomeTitlebar(
            serverName = "Raft Design",
            hasOtherServerUnread = false,
            notifications = notifications,
            notificationCenterExpanded = true,
            topSafeArea = 0.dp,
            onServerBadgeClick = {},
            onNotificationToggle = {}
        )
        // Hung under the head's bell as in the app (homeNotificationPopoverTopOffset).
        HomeNotificationPopover(
            notifications = notifications,
            onView = {},
            onDismiss = {},
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = homeNotificationPopoverTopOffset(0.dp, RaftTheme.controls.headHeight))
                    .homeNotificationPopoverPhoneWidth(),
            minWidth = 0.dp,
            maxWidth = HomeNotificationPopoverPhoneMaxWidth
        )
    }
}

@Composable
internal fun HomeAppUpdateBannerVisualScreen() {
    Column(modifier = Modifier.width(390.dp).height(844.dp).background(RaftColor.SurfaceWhite).padding(top = 48.dp)) {
        HomeTitlebar(
            serverName = "Raft Design",
            hasOtherServerUnread = false,
            notifications = emptyList(),
            topSafeArea = 0.dp,
            onServerBadgeClick = {},
            onNotificationToggle = {}
        )
        RaftAppUpdateBanner(
            notification =
                RaftHomeNotificationItem(
                    id = APP_UPDATE_HOME_NOTIFICATION_ID,
                    title = "Raft 1.6.0 is available",
                    body = "See what's new, then download and install the update.",
                    actionLabel = "View",
                    kind = RaftHomeNotificationKind.Info,
                    icon = RaftHomeNotificationIcon.CircleArrowUp
                ),
            onClick = {}
        )
        Box(modifier = Modifier.fillMaxSize().background(RaftColor.AppBgLightBlue).padding(16.dp)) {
            Text(
                text = "HOME",
                style = RaftType.Caption,
                color = RaftColor.TextMutedGray
            )
        }
    }
}

@Composable
internal fun HomeNotificationTriggerStatesVisualScreen() {
    // Native-only evidence capture (no React baseline): renders the Bell
    // trigger in its independent states — empty-closed, unread-closed,
    // unread-open, a narrow-screen variant, and the empty drawer — so pixel
    // review can verify the web-mobile parity contract (task #692 / PR #5605)
    // without relying on server-driven live notification state.
    val designServer =
        RaftServerSwitcherItem(
            id = "srv_design",
            name = "Raft Design",
            slug = "raft-design",
            avatarUrl = "pixel:paint"
        )
    Column(
        modifier =
            Modifier
                .width(342.dp)
                .background(RaftColor.SurfaceWhite)
                .padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        HomeTitlebarDesignLabel("EMPTY · CLOSED")
        HomeTitlebar(
            serverName = designServer.name,
            hasOtherServerUnread = false,
            notifications = emptyList(),
            notificationCenterExpanded = false,
            topSafeArea = 0.dp,
            onServerBadgeClick = {},
            onNotificationToggle = {}
        )
        HomeTitlebarDesignLabel("UNREAD · CLOSED")
        HomeTitlebar(
            serverName = designServer.name,
            hasOtherServerUnread = false,
            notifications = visualHomeNotifications(),
            notificationCenterExpanded = false,
            topSafeArea = 0.dp,
            onServerBadgeClick = {},
            onNotificationToggle = {}
        )
        HomeTitlebarDesignLabel("UNREAD · OPEN")
        HomeTitlebar(
            serverName = designServer.name,
            hasOtherServerUnread = false,
            notifications = visualHomeNotifications(),
            notificationCenterExpanded = true,
            topSafeArea = 0.dp,
            onServerBadgeClick = {},
            onNotificationToggle = {}
        )
        HomeTitlebarDesignLabel("NARROW · UNREAD · CLOSED")
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = RaftAppSpacing.Md)) {
            HomeTitlebar(
                serverName = designServer.name,
                hasOtherServerUnread = false,
                notifications = visualHomeNotifications(),
                notificationCenterExpanded = false,
                topSafeArea = 0.dp,
                onServerBadgeClick = {},
                onNotificationToggle = {}
            )
        }
        HomeTitlebarDesignLabel("EMPTY DRAWER")
        HomeNotificationPopover(
            notifications = emptyList(),
            onView = {},
            onDismiss = {},
            modifier = Modifier.padding(bottom = RaftAppSpacing.Md)
        )
    }
}

private fun visualHomeNotifications(): List<RaftHomeNotificationItem> =
    listOf(
        RaftHomeNotificationItem(
            id = "visual-agent-offline",
            title = "Android-Developer lost connection",
            body = "Last heartbeat was 4 minutes ago.",
            actionLabel = "View",
            kind = RaftHomeNotificationKind.Warning
        ),
        RaftHomeNotificationItem(
            id = "visual-release-blocker",
            title = "Release gate needs review",
            body = "Two visual cases changed in the latest run.",
            actionLabel = "Open",
            kind = RaftHomeNotificationKind.Info
        )
    )

@Composable
private fun rememberHomePayloadTrace(payload: String, instanceId: String): HomePayloadParseTrace =
    remember(payload, instanceId) {
        val startedAt = TimeSource.Monotonic.markNow()
        val parsed = runCatching {
            Json { ignoreUnknownKeys = true }
                .decodeFromString(RaftHomePayload.serializer(), payload)
                .let { if (it.instanceId.isBlank()) it.copy(instanceId = instanceId) else it }
        }
        HomePayloadParseTrace(
            payload = parsed.getOrElse { RaftHomePayload(instanceId = instanceId) },
            durationMs = startedAt.elapsedNow().inWholeMilliseconds,
            responseBytes = payload.encodeToByteArray().size,
            result = if (parsed.isSuccess) "success" else "failure"
        )
    }

private data class HomePayloadParseTrace(
    val payload: RaftHomePayload,
    val durationMs: Long,
    val responseBytes: Int,
    val result: String
)

/**
 * task #336: state payload of [RaftStructuralHomeShell]. Grouping the shell's data parameters
 * keeps the composable's register frame small so Android 16's dex verifier accepts the
 * un-minified debug build (the 79-parameter flat signature was rejected with a register-type
 * conflict: "register v327 has type Reference ... but expected Boolean").
 */
internal data class RaftStructuralHomeShellData(
    val currentServerName: String = "Raft Android",
    val currentServerId: String = "slock-android",
    val servers: List<RaftServerSwitcherItem> = emptyList(),
    val channels: List<RaftHomeConversationItem> = emptyList(),
    val directMessages: List<RaftHomeConversationItem> = emptyList(),
    val selectedChannelId: String? = null,
    val selectedConversationSection: RaftHomeConversationSection? = null,
    val inboxUnreadCount: Int = 0,
    val inboxTotalCount: Int = 0,
    val savedCount: Int = 0,
    /** Server flag `drafts_section_v0`: the Drafts row's count; null hides the row. */
    val draftsCount: Int? = null,
    /** True when server-side Artifact review drafts hit the 50-Artifact summary cap (`50+`). */
    val draftsHasMore: Boolean = false,
    val notifications: List<RaftHomeNotificationItem> = emptyList(),
    val inlineError: RaftHomeInlineError? = null,
    /** Task #164: the unread counts may be old (read warehouse behind); no notice of its own (artin), only with [unreadUnavailable]. */
    val unreadStale: Boolean = false,
    /** botiverse/slock #12066: the unread reads failed with `503 rw_unconfigured`; the notice says unavailable. */
    val unreadUnavailable: Boolean = false,
    val contentRefreshing: Boolean = false,
    val headerSyncUpdating: Boolean = false,
    val contentRefreshEnabled: Boolean = true,
    val serverSwitcherExpanded: Boolean = false,
    val serverDrawerEnabled: Boolean = false,
    val homeServerAvatarEnabled: Boolean = false,
    /** Wide layout: the top bar is above the list, so the list has no head (web `hideTitle`). */
    val serverSwitcherInTopBar: Boolean = false,
    val serverDrawerSections: List<RaftHomeServerDrawerSection> = emptyList(),
    val pendingServerId: String? = null,
    val prefersChineseCommunity: Boolean = false,
    val applyTopSafeArea: Boolean = true,
    val topSafeAreaOverride: Dp? = null,
    val activitySelected: Boolean = false,
    val searchSelected: Boolean = false,
    val savedSelected: Boolean = false,
    val draftsSelected: Boolean = false,
    val channelOrder: List<String> = emptyList(),
    val channelSortMode: String = "manual",
    val jointChannelSortMode: String = "manual",
    val dmOrder: List<String> = emptyList(),
    val dmSortMode: String = "manual",
    val pinnedChannelIds: List<String> = emptyList(),
    val pinnedAgentIds: List<String> = emptyList(),
    val pinnedOrder: List<String> = emptyList(),
    val pinnedItems: List<SettingsServerSidebarPinnedItem> = emptyList(),
    val pinnedSortMode: String = "manual",
    val hiddenDmIds: List<String> = emptyList(),
    /** Agent Lounge v0: the Lounges with a sidebar row here ([homeSidebarAgentLoungeItems]). */
    val agentLounges: List<RaftHomeConversationItem> = emptyList(),
    // task #512: custom sidebar sections (web channel-sections port).
    val customSections: List<SettingsServerSidebarCustomSection> = emptyList(),
    val sectionOrder: List<String> = emptyList(),
    val sectionPlacements: List<SettingsServerSidebarSectionPlacement> = emptyList(),
    /** Web "Display > Hide Empty Sections" (a local, not server-synced, preference). */
    val hideEmptySections: Boolean = RaftSidebarHideEmptySectionsDefault,
    /** Where a section header tap is remembered between app opens; null keeps it for this screen only. */
    val sectionCollapseStore: RaftHomeSectionCollapseStore? = null,
    /** Web "Display > Joined channels only" (a per-server, local-only preference). */
    val joinedChannelsOnly: Boolean = RaftSidebarJoinedChannelsOnlyDefault,
    val canArchiveChannels: Boolean = false,
    /** Web `canCreateAnyChannel(capabilities)` (`serverPermissions.ts`). */
    val canCreateChannel: Boolean = true,
    val showLoadingSkeletons: Boolean = false,
    val selectedTabKey: String = "home",
    val showBottomBar: Boolean = true,
    /**
     * The shell's navigation carries Search and Activity (the phone bar's tabs, Jasper
     * 2026-10-20; the wide rail's entries, nav spec §5), so the list drops its Search and
     * Activity entry rows and keeps only Saved. False where neither is on screen.
     */
    val searchAndActivityOnShellNav: Boolean = true,
    val externalFocusLossDismissEpoch: Int = 0,
    val outerPadding: Dp = RaftAppSpacing.Md,
    val labels: RaftHomeShellLabels = RaftHomeShellLabels(),
    val scrollToTopRequest: Int = 0,
    val initialListPosition: AppShellLazyListPosition = AppShellLazyListPosition(),
    val active: Boolean = true,
)

/**
 * task #336: callback payload of [RaftStructuralHomeShell]. See [RaftStructuralHomeShellData]
 * for why the flat parameter list had to be grouped.
 */
internal class RaftStructuralHomeShellCallbacks(
    val onServerBadgeClick: () -> Unit = {},
    val onServerSwitcherDismiss: () -> Unit = {},
    val onServerDrawerSectionToggle: (String) -> Unit = {},
    val onServerDrawerRetry: (String) -> Unit = {},
    val onServerSelected: (String) -> Unit = {},
    val onServerOrderChange: (List<String>) -> Unit = {},
    val onCreateServerClick: () -> Unit = {},
    /** Server switcher "Invite Human"; null hides it (web gates on `inviteMembers`). */
    val onInviteHumanClick: (() -> Unit)? = null,
    val onCreateChannelClick: () -> Unit = {},
    /** Custom section `+` / context menu "Create channel" pre-filled with that section (slock#18661). */
    val onCreateChannelInSection: ((sectionId: String) -> Unit)? = null,
    /**
     * External section "+" (web Sidebar `canCreateJointChannel`); null hides it. Only drawn with the
     * section, which an empty External is not ([homeSidebarSectionOrder]).
     */
    val onCreateJointChannelClick: (() -> Unit)? = null,
    val onTabSelected: (String) -> Unit = {},
    val onInboxClick: () -> Unit = {},
    val onFollowedThreadsClick: () -> Unit = {},
    val onSavedClick: () -> Unit = {},
    val onDraftsClick: () -> Unit = {},
    /** The phone Home's Assistant row (web `useRememberedAssistantShown`); null hides the row. */
    val onAssistantClick: (() -> Unit)? = null,
    val onSearchClick: () -> Unit = {},
    val onNotificationView: (RaftHomeNotificationItem) -> Unit = {},
    val onNotificationDismiss: (RaftHomeNotificationItem) -> Unit = {},
    /** The notification center opened (web: its entries read again when looked at). */
    val onNotificationCenterOpened: () -> Unit = {},
    val onInlineErrorAction: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onSilentRefresh: () -> Unit = {},
    val onChannelSortModeChange: (RaftSidebarSortMode) -> Unit = {},
    val onJointChannelSortModeChange: (RaftSidebarSortMode) -> Unit = {},
    val onHideEmptySectionsChange: (Boolean) -> Unit = {},
    val onJoinedChannelsOnlyChange: (Boolean) -> Unit = {},
    val onSidebarOrderChange: (target: RaftSidebarSortTarget, order: List<String>) -> Unit = { _, _ -> },
    val onDmSortModeChange: (RaftSidebarSortMode) -> Unit = {},
    val onPinnedSortModeChange: (RaftSidebarSortMode) -> Unit = {},
    // task #512: custom sidebar sections (web channel-sections port).
    val onSidebarSectionSortModeChange: (sectionId: String, RaftSidebarSortMode) -> Unit = { _, _ -> },
    val onSidebarSectionCreate: (RaftHomeSectionCreateRequest) -> Unit = {},
    val onSidebarSectionRename: (sectionId: String, name: String, emoji: String?) -> Unit = { _, _, _ -> },
    val onSidebarSectionDelete: (sectionId: String) -> Unit = {},
    /** [sectionId] null returns the conversation to its default section. */
    val onMoveConversationToSection: (conversationId: String, sectionId: String?) -> Unit = { _, _ -> },
    val onBulkMoveSidebarItems: (entries: List<SidebarBulkMoveEntry>, target: SidebarBulkMoveTarget) -> Unit = { _, _ -> },
    val onUndoBulkMoveSidebarItems: (undo: List<SidebarBulkMoveUndoEntry>, removeEmptySectionId: String?, serverId: String?) -> Unit = { _, _, _ -> },
    val onBulkLeaveChannels: (channelIds: List<String>) -> Unit = {},
    val onChannelClick: (String) -> Unit = {},
    val onPinnedMemberClick: (MemberDetailIdentity) -> Unit = {},
    val onChannelLongPress: (String, RaftPopoverAnchor) -> Unit = { _, _ -> },
    val onPinToggle: (String) -> Unit = {},
    val onReadToggle: (conversationId: String, markUnread: Boolean) -> Unit = { _, _ -> },
    /**
     * Sidebar "Mark All as Read" for a joined channel and its followed threads (web
     * `SidebarReadToggleMenuItem` with `includeThreads`). Null: the row keeps the single-scope read
     * toggle (fixtures).
     */
    val onMarkConversationReadAll: ((conversationId: String) -> Unit)? = null,
    val onChannelActivityMuteToggle: (conversationId: String, muted: Boolean) -> Unit = { _, _ -> },
    val onCloseDirectMessage: (String) -> Unit = {},
    val onArchiveChannel: (String) -> Unit = {},
    /** Row menu "Leave Channel": the host confirms, then leaves (botiverse/slock #11289). */
    val onLeaveChannel: (String) -> Unit = {},
    /** Row menu "Copy channel name": the host puts [name] on the pasteboard and shows [toast]. */
    val onCopyChannelName: (name: String, toast: String) -> Unit = { _, _ -> },
    val agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    val memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    val pinnedMemberProfileResolver: (String) -> RaftHomePinnedMemberItem? = { null },
    val channelAuthorityResolver: ((String) -> build.raft.app.model.ChannelViewerAuthorityView)? = null,
    val onRequestChannelAuthority: ((String) -> Unit)? = null,
    val diagnosticsLogger: (String) -> Unit = {},
    val onPinMenuDismiss: () -> Unit = {},
    val onListPositionSnapshot: (String?, AppShellLazyListPosition) -> Unit = { _, _ -> },
)

@Composable
internal fun RaftStructuralHomeShell(
    modifier: Modifier = Modifier,
    currentServerName: String = "Raft Android",
    currentServerId: String = "slock-android",
    servers: List<RaftServerSwitcherItem> = emptyList(),
    channels: List<RaftHomeConversationItem> = emptyList(),
    directMessages: List<RaftHomeConversationItem> = emptyList(),
    selectedChannelId: String? = null,
    selectedConversationSection: RaftHomeConversationSection? = null,
    inboxUnreadCount: Int = 0,
    inboxTotalCount: Int = 0,
    savedCount: Int = 0,
    /** Server flag `drafts_section_v0`: the Drafts row's count; null hides the row. */
    draftsCount: Int? = null,
    draftsHasMore: Boolean = false,
    notifications: List<RaftHomeNotificationItem> = emptyList(),
    inlineError: RaftHomeInlineError? = null,
    unreadStale: Boolean = false,
    unreadUnavailable: Boolean = false,
    contentRefreshing: Boolean = false,
    headerSyncUpdating: Boolean = false,
    contentRefreshEnabled: Boolean = true,
    serverSwitcherExpanded: Boolean = false,
    serverDrawerEnabled: Boolean = false,
    homeServerAvatarEnabled: Boolean = false,
    /**
     * Wide layout (artin task #8): the top bar holds the server switcher and the bell, so the list
     * has no head of its own (web MainLayout `hideTitle={showTopBar}`); the bell's state goes to
     * [LocalRaftAppShellTopBar].
     */
    serverSwitcherInTopBar: Boolean = false,
    serverDrawerSections: List<RaftHomeServerDrawerSection> = emptyList(),
    pendingServerId: String? = null,
    prefersChineseCommunity: Boolean = false,
    applyTopSafeArea: Boolean = true,
    topSafeAreaOverride: Dp? = null,
    activitySelected: Boolean = false,
    searchSelected: Boolean = false,
    savedSelected: Boolean = false,
    draftsSelected: Boolean = false,
    channelOrder: List<String> = emptyList(),
    channelSortMode: String = "manual",
    jointChannelSortMode: String = "manual",
    dmOrder: List<String> = emptyList(),
    dmSortMode: String = "manual",
    pinnedChannelIds: List<String> = emptyList(),
    pinnedAgentIds: List<String> = emptyList(),
    pinnedOrder: List<String> = emptyList(),
    pinnedItems: List<SettingsServerSidebarPinnedItem> = emptyList(),
    pinnedSortMode: String = "manual",
    hiddenDmIds: List<String> = emptyList(),
    agentLounges: List<RaftHomeConversationItem> = emptyList(),
    // task #512: custom sidebar sections (web channel-sections port).
    customSections: List<SettingsServerSidebarCustomSection> = emptyList(),
    sectionOrder: List<String> = emptyList(),
    sectionPlacements: List<SettingsServerSidebarSectionPlacement> = emptyList(),
    hideEmptySections: Boolean = RaftSidebarHideEmptySectionsDefault,
    sectionCollapseStore: RaftHomeSectionCollapseStore? = null,
    joinedChannelsOnly: Boolean = RaftSidebarJoinedChannelsOnlyDefault,
    canArchiveChannels: Boolean = false,
    canCreateChannel: Boolean = true,
    // #372 React parity: while home content is loading (session known,
    // channels / directMessages still empty) render static skeleton rows
    // under the CHANNELS and DIRECT MESSAGES headers instead of a bare shell.
    showLoadingSkeletons: Boolean = false,
    selectedTabKey: String = "home",
    showBottomBar: Boolean = true,
    searchAndActivityOnShellNav: Boolean = showBottomBar,
    externalFocusLossDismissEpoch: Int = 0,
    // web Sidebar scroll content `pb-2` under the last list. The shell's own bottom bar sits in its
    // band below the list (a floating one is reserved separately, effectiveBottomContentPadding),
    // so it needs no extra end space of its own.
    bottomContentPadding: Dp = if (showBottomBar) RaftAppSpacing.Sm else RaftAppSpacing.Lg,
    outerPadding: Dp = RaftAppSpacing.Md,
    labels: RaftHomeShellLabels = RaftHomeShellLabels(),
    onServerBadgeClick: () -> Unit = {},
    onServerSwitcherDismiss: () -> Unit = {},
    onServerDrawerSectionToggle: (String) -> Unit = {},
    onServerDrawerRetry: (String) -> Unit = {},
    onServerSelected: (String) -> Unit = {},
    onServerOrderChange: (List<String>) -> Unit = {},
    onCreateServerClick: () -> Unit = {},
    onInviteHumanClick: (() -> Unit)? = null,
    onCreateChannelClick: () -> Unit = {},
    onCreateChannelInSection: ((sectionId: String) -> Unit)? = null,
    onCreateJointChannelClick: (() -> Unit)? = null,
    onTabSelected: (String) -> Unit = {},
    onInboxClick: () -> Unit = {},
    onFollowedThreadsClick: () -> Unit = {},
    onSavedClick: () -> Unit = {},
    onDraftsClick: () -> Unit = {},
    /** The phone Home's Assistant row under Saved / Drafts; null hides it. */
    onAssistantClick: (() -> Unit)? = null,
    onSearchClick: () -> Unit = {},
    onNotificationView: (RaftHomeNotificationItem) -> Unit = {},
    onNotificationDismiss: (RaftHomeNotificationItem) -> Unit = {},
    onNotificationCenterOpened: () -> Unit = {},
    onInlineErrorAction: () -> Unit = {},
    onRefresh: () -> Unit = {},
    onSilentRefresh: () -> Unit = {},
    onChannelSortModeChange: (RaftSidebarSortMode) -> Unit = {},
    onJointChannelSortModeChange: (RaftSidebarSortMode) -> Unit = {},
    onHideEmptySectionsChange: (Boolean) -> Unit = {},
    onJoinedChannelsOnlyChange: (Boolean) -> Unit = {},
    onSidebarOrderChange: (target: RaftSidebarSortTarget, order: List<String>) -> Unit = { _, _ -> },
    onDmSortModeChange: (RaftSidebarSortMode) -> Unit = {},
    onPinnedSortModeChange: (RaftSidebarSortMode) -> Unit = {},
    // task #512: custom sidebar sections (web channel-sections port).
    onSidebarSectionSortModeChange: (sectionId: String, RaftSidebarSortMode) -> Unit = { _, _ -> },
    onSidebarSectionCreate: (RaftHomeSectionCreateRequest) -> Unit = {},
    onSidebarSectionRename: (sectionId: String, name: String, emoji: String?) -> Unit = { _, _, _ -> },
    onSidebarSectionDelete: (sectionId: String) -> Unit = {},
    onMoveConversationToSection: (conversationId: String, sectionId: String?) -> Unit = { _, _ -> },
    onBulkMoveSidebarItems: (entries: List<SidebarBulkMoveEntry>, target: SidebarBulkMoveTarget) -> Unit = { _, _ -> },
    onUndoBulkMoveSidebarItems: (undo: List<SidebarBulkMoveUndoEntry>, removeEmptySectionId: String?, serverId: String?) -> Unit = { _, _, _ -> },
    onBulkLeaveChannels: (channelIds: List<String>) -> Unit = {},
    onChannelClick: (String) -> Unit = {},
    onPinnedMemberClick: (MemberDetailIdentity) -> Unit = {},
    onChannelLongPress: (String, RaftPopoverAnchor) -> Unit = { _, _ -> },
    onPinToggle: (String) -> Unit = {},
    onReadToggle: (conversationId: String, markUnread: Boolean) -> Unit = { _, _ -> },
    onMarkConversationReadAll: ((conversationId: String) -> Unit)? = null,
    onChannelActivityMuteToggle: (conversationId: String, muted: Boolean) -> Unit = { _, _ -> },
    onCloseDirectMessage: (String) -> Unit = {},
    onArchiveChannel: (String) -> Unit = {},
    onLeaveChannel: (String) -> Unit = {},
    onCopyChannelName: (name: String, toast: String) -> Unit = { _, _ -> },
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    // botiverse/slock #11273: which DM peers are App Bots (the Bot badge, no presence or runtime).
    memberAppBotResolver: RaftMemberAppBotResolver = EmptyRaftMemberAppBotResolver,
    pinnedMemberProfileResolver: (String) -> RaftHomePinnedMemberItem? = { null },
    channelAuthorityResolver: ((String) -> build.raft.app.model.ChannelViewerAuthorityView)? = null,
    onRequestChannelAuthority: ((String) -> Unit)? = null,
    diagnosticsLogger: (String) -> Unit = {},
    onPinMenuDismiss: () -> Unit = {},
    scrollToTopRequest: Int = 0,
    listPositionServerId: String = currentServerId,
    initialListPosition: AppShellLazyListPosition = AppShellLazyListPosition(),
    onListPositionSnapshot: (String?, AppShellLazyListPosition) -> Unit = { _, _ -> },
    active: Boolean = true
) {
    // task #336: thin delegation to the payload-based implementation keeps every call site
    // (named arguments) unchanged while the verifier-relevant frame lives on the small
    // RaftStructuralHomeShellContent signature below. The Home list rows and section headers
    // are designsystem sidebar parts, so the shell sits in the designsystem theme (left
    // unindented to keep this delegation's diff small).
    RaftDesignSystemTheme {
    CompositionLocalProvider(LocalRaftMemberAppBotResolver provides memberAppBotResolver) {
    RaftStructuralHomeShellContent(
        modifier = modifier,
        data =
            RaftStructuralHomeShellData(
                currentServerName = currentServerName,
                currentServerId = currentServerId,
                servers = servers,
                channels = channels,
                directMessages = directMessages,
                selectedChannelId = selectedChannelId,
                selectedConversationSection = selectedConversationSection,
                inboxUnreadCount = inboxUnreadCount,
                inboxTotalCount = inboxTotalCount,
                savedCount = savedCount,
                draftsCount = draftsCount,
                draftsHasMore = draftsHasMore,
                notifications = notifications,
                inlineError = inlineError,
                unreadStale = unreadStale,
                unreadUnavailable = unreadUnavailable,
                contentRefreshing = contentRefreshing,
                headerSyncUpdating = headerSyncUpdating,
                contentRefreshEnabled = contentRefreshEnabled,
                serverSwitcherExpanded = serverSwitcherExpanded,
                serverDrawerEnabled = serverDrawerEnabled,
                homeServerAvatarEnabled = homeServerAvatarEnabled,
                serverSwitcherInTopBar = serverSwitcherInTopBar,
                serverDrawerSections = serverDrawerSections,
                pendingServerId = pendingServerId,
                prefersChineseCommunity = prefersChineseCommunity,
                applyTopSafeArea = applyTopSafeArea,
                topSafeAreaOverride = topSafeAreaOverride,
                activitySelected = activitySelected,
                searchSelected = searchSelected,
                savedSelected = savedSelected,
                draftsSelected = draftsSelected,
                channelOrder = channelOrder,
                channelSortMode = channelSortMode,
                jointChannelSortMode = jointChannelSortMode,
                dmOrder = dmOrder,
                dmSortMode = dmSortMode,
                pinnedChannelIds = pinnedChannelIds,
                pinnedAgentIds = pinnedAgentIds,
                pinnedOrder = pinnedOrder,
                pinnedItems = pinnedItems,
                pinnedSortMode = pinnedSortMode,
                hiddenDmIds = hiddenDmIds,
                agentLounges = agentLounges,
                customSections = customSections,
                sectionOrder = sectionOrder,
                sectionPlacements = sectionPlacements,
                hideEmptySections = hideEmptySections,
                sectionCollapseStore = sectionCollapseStore,
                joinedChannelsOnly = joinedChannelsOnly,
                canArchiveChannels = canArchiveChannels,
                canCreateChannel = canCreateChannel,
                showLoadingSkeletons = showLoadingSkeletons,
                selectedTabKey = selectedTabKey,
                showBottomBar = showBottomBar,
                searchAndActivityOnShellNav = searchAndActivityOnShellNav,
                externalFocusLossDismissEpoch = externalFocusLossDismissEpoch,
                outerPadding = outerPadding,
                labels = labels,
                scrollToTopRequest = scrollToTopRequest,
                initialListPosition = initialListPosition,
                active = active,
            ),
        callbacks =
            RaftStructuralHomeShellCallbacks(
                onServerBadgeClick = onServerBadgeClick,
                onServerSwitcherDismiss = onServerSwitcherDismiss,
                onServerDrawerSectionToggle = onServerDrawerSectionToggle,
                onServerDrawerRetry = onServerDrawerRetry,
                onServerSelected = onServerSelected,
                onServerOrderChange = onServerOrderChange,
                onCreateServerClick = onCreateServerClick,
                onInviteHumanClick = onInviteHumanClick,
                onCreateChannelClick = onCreateChannelClick,
                onCreateChannelInSection = onCreateChannelInSection,
                onCreateJointChannelClick = onCreateJointChannelClick,
                onTabSelected = onTabSelected,
                onInboxClick = onInboxClick,
                onFollowedThreadsClick = onFollowedThreadsClick,
                onSavedClick = onSavedClick,
                onDraftsClick = onDraftsClick,
                onAssistantClick = onAssistantClick,
                onSearchClick = onSearchClick,
                onNotificationView = onNotificationView,
                onNotificationDismiss = onNotificationDismiss,
                onNotificationCenterOpened = onNotificationCenterOpened,
                onInlineErrorAction = onInlineErrorAction,
                onRefresh = onRefresh,
                onSilentRefresh = onSilentRefresh,
                onChannelSortModeChange = onChannelSortModeChange,
                onJointChannelSortModeChange = onJointChannelSortModeChange,
                onHideEmptySectionsChange = onHideEmptySectionsChange,
                onJoinedChannelsOnlyChange = onJoinedChannelsOnlyChange,
                onSidebarOrderChange = onSidebarOrderChange,
                onDmSortModeChange = onDmSortModeChange,
                onPinnedSortModeChange = onPinnedSortModeChange,
                onSidebarSectionSortModeChange = onSidebarSectionSortModeChange,
                onSidebarSectionCreate = onSidebarSectionCreate,
                onSidebarSectionRename = onSidebarSectionRename,
                onSidebarSectionDelete = onSidebarSectionDelete,
                onMoveConversationToSection = onMoveConversationToSection,
                onBulkMoveSidebarItems = onBulkMoveSidebarItems,
                onUndoBulkMoveSidebarItems = onUndoBulkMoveSidebarItems,
                onBulkLeaveChannels = onBulkLeaveChannels,
                onChannelClick = onChannelClick,
                onPinnedMemberClick = onPinnedMemberClick,
                onChannelLongPress = onChannelLongPress,
                onPinToggle = onPinToggle,
                onReadToggle = onReadToggle,
                onMarkConversationReadAll = onMarkConversationReadAll,
                onChannelActivityMuteToggle = onChannelActivityMuteToggle,
                onCloseDirectMessage = onCloseDirectMessage,
                onArchiveChannel = onArchiveChannel,
                onLeaveChannel = onLeaveChannel,
                onCopyChannelName = onCopyChannelName,
                agentStatusResolver = agentStatusResolver,
                memberAvatarResolver = memberAvatarResolver,
                pinnedMemberProfileResolver = pinnedMemberProfileResolver,
                channelAuthorityResolver = channelAuthorityResolver,
                onRequestChannelAuthority = onRequestChannelAuthority,
                diagnosticsLogger = diagnosticsLogger,
                onPinMenuDismiss = onPinMenuDismiss,
                onListPositionSnapshot = onListPositionSnapshot,
            ),
        bottomContentPadding = bottomContentPadding,
        listPositionServerId = listPositionServerId,
    )
    }
    }
}

@Composable
private fun RaftStructuralHomeShellContent(
    modifier: Modifier,
    data: RaftStructuralHomeShellData,
    callbacks: RaftStructuralHomeShellCallbacks,
    bottomContentPadding: Dp,
    listPositionServerId: String,
) {
    val currentServerName = data.currentServerName
    val currentServerId = data.currentServerId
    val servers = data.servers
    val channels = data.channels
    val directMessages = data.directMessages
    val selectedChannelId = data.selectedChannelId
    val selectedConversationSection = data.selectedConversationSection
    val inboxUnreadCount = data.inboxUnreadCount
    val inboxTotalCount = data.inboxTotalCount
    val savedCount = data.savedCount
    val draftsCount = data.draftsCount
    val draftsHasMore = data.draftsHasMore
    val notifications = data.notifications
    val inlineError = data.inlineError
    val unreadStale = data.unreadStale
    val unreadUnavailable = data.unreadUnavailable
    val contentRefreshing = data.contentRefreshing
    val headerSyncUpdating = data.headerSyncUpdating
    val contentRefreshEnabled = data.contentRefreshEnabled
    val serverSwitcherExpanded = data.serverSwitcherExpanded
    val serverDrawerEnabled = data.serverDrawerEnabled
    val homeServerAvatarEnabled = data.homeServerAvatarEnabled
    val serverSwitcherInTopBar = data.serverSwitcherInTopBar
    val serverDrawerSections = data.serverDrawerSections
    val pendingServerId = data.pendingServerId
    val prefersChineseCommunity = data.prefersChineseCommunity
    val applyTopSafeArea = data.applyTopSafeArea
    val topSafeAreaOverride = data.topSafeAreaOverride
    val activitySelected = data.activitySelected
    val searchSelected = data.searchSelected
    val savedSelected = data.savedSelected
    val draftsSelected = data.draftsSelected
    val channelOrder = data.channelOrder
    val channelSortMode = data.channelSortMode
    val jointChannelSortMode = data.jointChannelSortMode
    val dmOrder = data.dmOrder
    val dmSortMode = data.dmSortMode
    val pinnedChannelIds = data.pinnedChannelIds
    val pinnedAgentIds = data.pinnedAgentIds
    val pinnedOrder = data.pinnedOrder
    val pinnedItems = data.pinnedItems
    val pinnedSortMode = data.pinnedSortMode
    val hiddenDmIds = data.hiddenDmIds
    val agentLounges = data.agentLounges
    val customSections = data.customSections
    val sectionOrder = data.sectionOrder
    val sectionPlacements = data.sectionPlacements
    val hideEmptySections = data.hideEmptySections
    val joinedChannelsOnly = data.joinedChannelsOnly
    val canArchiveChannels = data.canArchiveChannels
    val canCreateChannel = data.canCreateChannel
    val showLoadingSkeletons = data.showLoadingSkeletons
    // raft-ui 0.22.1 (#720): list skeleton rows show only after 1s of loading, so a fast load
    // doesn't flash them. The empty hints still wait on [showLoadingSkeletons].
    val loadingSkeletonRowsShown = rememberRaftSkeletonDelayPassed(loading = showLoadingSkeletons)
    val selectedTabKey = data.selectedTabKey
    val showBottomBar = data.showBottomBar
    val searchAndActivityOnShellNav = data.searchAndActivityOnShellNav
    val externalFocusLossDismissEpoch = data.externalFocusLossDismissEpoch
    val outerPadding = data.outerPadding
    val labels = data.labels
    val scrollToTopRequest = data.scrollToTopRequest
    val initialListPosition = data.initialListPosition
    val onServerBadgeClick = callbacks.onServerBadgeClick
    val onServerSwitcherDismiss = callbacks.onServerSwitcherDismiss
    val onServerDrawerSectionToggle = callbacks.onServerDrawerSectionToggle
    val onServerDrawerRetry = callbacks.onServerDrawerRetry
    val onServerSelected = callbacks.onServerSelected
    val onServerOrderChange = callbacks.onServerOrderChange
    val onCreateServerClick = callbacks.onCreateServerClick
    val onInviteHumanClick = callbacks.onInviteHumanClick
    val onCreateChannelClick = callbacks.onCreateChannelClick
    val onCreateChannelInSection = callbacks.onCreateChannelInSection
    val onCreateJointChannelClick = callbacks.onCreateJointChannelClick
    val onTabSelected = callbacks.onTabSelected
    val onInboxClick = callbacks.onInboxClick
    val onFollowedThreadsClick = callbacks.onFollowedThreadsClick
    val onSavedClick = callbacks.onSavedClick
    val onDraftsClick = callbacks.onDraftsClick
    val onAssistantClick = callbacks.onAssistantClick
    val onSearchClick = callbacks.onSearchClick
    val onNotificationView = callbacks.onNotificationView
    val onNotificationDismiss = callbacks.onNotificationDismiss
    val onNotificationCenterOpened = callbacks.onNotificationCenterOpened
    val onInlineErrorAction = callbacks.onInlineErrorAction
    val onRefresh = callbacks.onRefresh
    val onSilentRefresh = callbacks.onSilentRefresh
    val onChannelSortModeChange = callbacks.onChannelSortModeChange
    val onJointChannelSortModeChange = callbacks.onJointChannelSortModeChange
    val onHideEmptySectionsChange = callbacks.onHideEmptySectionsChange
    val onJoinedChannelsOnlyChange = callbacks.onJoinedChannelsOnlyChange
    val onSidebarOrderChange = callbacks.onSidebarOrderChange
    val onDmSortModeChange = callbacks.onDmSortModeChange
    val onPinnedSortModeChange = callbacks.onPinnedSortModeChange
    val onSidebarSectionSortModeChange = callbacks.onSidebarSectionSortModeChange
    val onSidebarSectionCreate = callbacks.onSidebarSectionCreate
    val onSidebarSectionRename = callbacks.onSidebarSectionRename
    val onSidebarSectionDelete = callbacks.onSidebarSectionDelete
    val onMoveConversationToSection = callbacks.onMoveConversationToSection
    val onBulkMoveSidebarItems = callbacks.onBulkMoveSidebarItems
    val onUndoBulkMoveSidebarItems = callbacks.onUndoBulkMoveSidebarItems
    val onBulkLeaveChannels = callbacks.onBulkLeaveChannels
    val onChannelClick = callbacks.onChannelClick
    val onPinnedMemberClick = callbacks.onPinnedMemberClick
    val onChannelLongPress = callbacks.onChannelLongPress
    val onPinToggle = callbacks.onPinToggle
    val onReadToggle = callbacks.onReadToggle
    val onMarkConversationReadAll = callbacks.onMarkConversationReadAll
    val onChannelActivityMuteToggle = callbacks.onChannelActivityMuteToggle
    val onCloseDirectMessage = callbacks.onCloseDirectMessage
    val onArchiveChannel = callbacks.onArchiveChannel
    val onLeaveChannel = callbacks.onLeaveChannel
    val onCopyChannelName = callbacks.onCopyChannelName
    val agentStatusResolver = callbacks.agentStatusResolver
    val memberAvatarResolver = callbacks.memberAvatarResolver
    val pinnedMemberProfileResolver = callbacks.pinnedMemberProfileResolver
    val diagnosticsLogger = callbacks.diagnosticsLogger
    val onPinMenuDismiss = callbacks.onPinMenuDismiss
    val onListPositionSnapshot = callbacks.onListPositionSnapshot
    val sectionCollapse = remember(data.sectionCollapseStore) { HomeSectionCollapseState(data.sectionCollapseStore) }
    val channelsExpanded = !sectionCollapse.isCollapsed(RaftHomeSectionCollapseKey.Channels)
    val jointChannelsExpanded = !sectionCollapse.isCollapsed(RaftHomeSectionCollapseKey.JointChannels)
    val directMessagesExpanded = !sectionCollapse.isCollapsed(RaftHomeSectionCollapseKey.DirectMessages)
    val pinnedExpanded = !sectionCollapse.isCollapsed(RaftHomeSectionCollapseKey.Pinned)
    var channelSortModeState by remember(currentServerId) { mutableStateOf(RaftSidebarSortMode.fromWireValue(channelSortMode)) }
    var jointChannelSortModeState by remember(currentServerId) { mutableStateOf(RaftSidebarSortMode.fromWireValue(jointChannelSortMode)) }
    var directMessageSortMode by remember(currentServerId) { mutableStateOf(RaftSidebarSortMode.fromWireValue(dmSortMode)) }
    var pinnedSortModeState by remember(currentServerId) { mutableStateOf(RaftSidebarSortMode.fromWireValue(pinnedSortMode)) }
    var activeSortMenu by remember(currentServerId) { mutableStateOf<RaftHomeSortSection?>(null) }
    var sortMenuAnchor by remember(currentServerId) { mutableStateOf<RaftPopoverAnchor?>(null) }
    var activePinMenuConversationId by remember(currentServerId) { mutableStateOf<String?>(null) }
    var activePinnedMemberMenuKey by remember(currentServerId) { mutableStateOf<String?>(null) }
    var pinMenuAnchor by remember(currentServerId) { mutableStateOf<RaftPopoverAnchor?>(null) }
    LaunchedEffect(currentServerId, channelSortMode, jointChannelSortMode, dmSortMode, pinnedSortMode) {
        channelSortModeState = RaftSidebarSortMode.fromWireValue(channelSortMode)
        jointChannelSortModeState = RaftSidebarSortMode.fromWireValue(jointChannelSortMode)
        directMessageSortMode = RaftSidebarSortMode.fromWireValue(dmSortMode)
        pinnedSortModeState = RaftSidebarSortMode.fromWireValue(pinnedSortMode)
        activeSortMenu = null
        activePinnedMemberMenuKey = null
    }
    LaunchedEffect(currentServerId, channels, directMessages, agentLounges) {
        // If the active row menu target was removed, close the menu.
        val activeId = activePinMenuConversationId
        if (
            activeId != null &&
                channels.none { it.id == activeId } &&
                directMessages.none { it.id == activeId } &&
                agentLounges.none { it.id == activeId }
        ) {
            activePinMenuConversationId = null
        }
    }
    LaunchedEffect(currentServerId, directMessages) {
        val sample =
            directMessages
                .take(6)
                .joinToString(separator = ";") { dm ->
                    "id=${dm.id.take(36)}:" +
                        "peer=${dm.peerType.orEmpty()}:" +
                        "member=${dm.presenceMemberId.orEmpty()}"
                }
        diagnosticsLogger(
            "shared_home_dm_status_rows serverId=$currentServerId " +
                "count=${directMessages.size} agentRows=${directMessages.count { it.peerType?.equals("agent", ignoreCase = true) == true }} " +
                "withMemberId=${directMessages.count { !it.presenceMemberId.isNullOrBlank() }} sample=$sample"
        )
    }
    // Pinned conversations leave their system and custom sections (web typed pinned section);
    // dedup inside the pinned section itself is handled by `pinnedRowsForSidebar`.
    @Suppress("UNUSED_VARIABLE")
    val pinnedIdSet =
        remember(directMessages, pinnedChannelIds, pinnedAgentIds, pinnedItems) {
            buildSet {
                addAll(pinnedChannelIds)
                addAll(pinnedAgentIds)
                pinnedItems.forEach { item ->
                    when (item.kind.trim().lowercase()) {
                        "channel" -> add(item.id)
                        "agent", "human" -> {
                            add(item.id)
                            directMessages
                                .firstOrNull { dm -> dm.presenceMemberId == item.id }
                                ?.let { add(it.id) }
                        }
                    }
                }
                val pinnedAgentIdSet = pinnedAgentIds.toSet()
                directMessages.forEach { dm ->
                    if (dm.peerType.equals("agent", ignoreCase = true) && dm.presenceMemberId in pinnedAgentIdSet) {
                        add(dm.id)
                    }
                }
            }
        }
    var sortOverlaySection by remember(currentServerId) { mutableStateOf<RaftHomeSortSection?>(null) }
    var activeMenuSection by remember(currentServerId) { mutableStateOf<RaftHomeSortSection?>(null) }
    val collapsedCustomSectionIds =
        customSections.mapNotNullTo(HashSet()) { section ->
            section.id.takeIf { sectionCollapse.isCollapsed(RaftHomeSectionCollapseKey.custom(it)) }
        }
    // task #512: custom-section UI state — the header context menu, the
    // create/rename dialog, the delete confirmation, and the move-to-section
    // submenu target.
    var activeSectionMenuId by remember(currentServerId) { mutableStateOf<String?>(null) }
    var sectionMenuAnchor by remember(currentServerId) { mutableStateOf<RaftPopoverAnchor?>(null) }
    var activeCustomSectionAddMenuId by remember(currentServerId) { mutableStateOf<String?>(null) }
    var customSectionAddMenuAnchor by remember(currentServerId) { mutableStateOf<RaftPopoverAnchor?>(null) }
    var activeCustomSectionAddSheetId by remember(currentServerId) { mutableStateOf<String?>(null) }
    var sectionAddDialogSectionId by remember(currentServerId) { mutableStateOf<String?>(null) }
    var sectionDialogTarget by remember(currentServerId) { mutableStateOf<RaftHomeSectionDialogTarget?>(null) }
    var sectionDeleteConfirmId by remember(currentServerId) { mutableStateOf<String?>(null) }
    var moveToSectionConversationId by remember(currentServerId) { mutableStateOf<String?>(null) }
    // The conversation whose notification level picker is open (slock docs/contracts/notifications.md §1.1).
    // The conversation whose Notifications picker is open; its target is rebuilt from the live row so
    // a mute set from the picker shows at once.
    var notificationLevelConversationId by remember(currentServerId) { mutableStateOf<String?>(null) }
    // Web parity: long-pressing a system section header (web right-click)
    // opens that section's menu — sort, display, new section.
    var activeSystemSectionMenu by remember(currentServerId) { mutableStateOf<RaftHomeSortSection?>(null) }
    var systemSectionMenuAnchor by remember(currentServerId) { mutableStateOf<RaftPopoverAnchor?>(null) }
    val systemSectionSortMode: (RaftHomeSortSection) -> RaftSidebarSortMode = { section ->
        when (section) {
            RaftHomeSortSection.Channels -> channelSortModeState
            RaftHomeSortSection.JointChannels -> jointChannelSortModeState
            RaftHomeSortSection.DirectMessages -> directMessageSortMode
            RaftHomeSortSection.Pinned -> pinnedSortModeState
        }
    }
    val selectSystemSectionSortMode: (RaftHomeSortSection, RaftSidebarSortMode) -> Unit = { section, nextMode ->
        when (section) {
            RaftHomeSortSection.Channels -> {
                channelSortModeState = nextMode
                onChannelSortModeChange(nextMode)
            }
            RaftHomeSortSection.JointChannels -> {
                jointChannelSortModeState = nextMode
                onJointChannelSortModeChange(nextMode)
            }
            RaftHomeSortSection.DirectMessages -> {
                directMessageSortMode = nextMode
                onDmSortModeChange(nextMode)
            }
            RaftHomeSortSection.Pinned -> {
                pinnedSortModeState = nextMode
                onPinnedSortModeChange(nextMode)
            }
        }
    }
    val allChannelId = remember(channels) { channels.firstOrNull { it.name == "all" }?.id }
    val displayedPinned = remember(channels, agentLounges, directMessages, pinnedChannelIds, pinnedAgentIds, pinnedOrder, pinnedItems, pinnedSortModeState, pinnedMemberProfileResolver) {
        pinnedRowsForSidebar(
            // Agent Lounge v0: a pinned Lounge is a `channel` pin of the Lounge's id.
            channels = if (agentLounges.isEmpty()) channels else channels + agentLounges,
            directMessages = directMessages,
            pinnedIds = pinnedChannelIds,
            pinnedAgentIds = pinnedAgentIds,
            pinnedOrder = pinnedOrder,
            typedPinnedItems = pinnedItems,
            pinnedMemberProfileResolver = pinnedMemberProfileResolver,
            mode = pinnedSortModeState
        )
    }
    // Web Sidebar.tsx (typed pinned section, #4569): a pinned channel or DM leaves its system
    // section — Channels / External / Direct Messages list and count only what is not
    // already shown under Pinned. Only rows the Pinned section actually renders are removed, so
    // a stale pin can never hide a conversation from every section.
    val pinnedShownConversationIds = remember(displayedPinned) { displayedPinned.sidebarPinnedConversationIds() }
    // task #512: custom sections interleave with the system sections in web's
    // sectionOrder order; like web, custom sections show even when empty.
    // Computed against `pinnedShownConversationIds` (not stale legacy `pinnedIdSet`)
    // and used to derive `customPlacedConversationIds`, so only conversations
    // actually rendered in a live custom section leave their default system section.
    val displayedCustomSections =
        remember(channels, directMessages, customSections, sectionOrder, sectionPlacements, pinnedShownConversationIds) {
            sidebarCustomSectionRows(
                channels = channels,
                directMessages = directMessages,
                customSections = customSections,
                sectionOrder = sectionOrder,
                sectionPlacements = sectionPlacements,
                pinnedConversationIds = pinnedShownConversationIds
            )
        }
    val customPlacedConversationIds = remember(displayedCustomSections) {
        displayedCustomSections.sidebarCustomShownConversationIds()
    }
    val baseDisplayedChannels = remember(channels, channelOrder, channelSortModeState, customPlacedConversationIds, pinnedShownConversationIds, joinedChannelsOnly) {
        val regularChannels =
            filterHomeSidebarRegularChannels(
                channels = channels.filter { !it.isHomeExternalSectionChannel() },
                joinedChannelsOnly = joinedChannelsOnly,
            )
        regularChannels
            .filter { it.id !in customPlacedConversationIds && it.id !in pinnedShownConversationIds }
            .orderedBySidebarIds(channelOrder, pinnedFirstId = allChannelId)
            .sortedForSidebar(channelSortModeState, pinnedFirstId = allChannelId) { it.name }
    }
    val displayedChannels = baseDisplayedChannels
    val sortableDisplayedChannels = remember(baseDisplayedChannels, allChannelId) {
        baseDisplayedChannels.withoutSidebarPinnedItem(allChannelId)
    }
    // External (web useSidebarItems `orderedJointChannels`, botiverse/slock #16042): joint and
    // external channels and the channels connected to Slack ([isHomeExternalSectionChannel]).
    // "Joined channels only" hides an unjoined Slack channel here while keeping external-member
    // channels visible, matching web `useSidebarItems.ts`.
    val displayedJointChannels = remember(channels, channelOrder, jointChannelSortModeState, customPlacedConversationIds, pinnedShownConversationIds, joinedChannelsOnly) {
        filterHomeSidebarExternalChannels(
            channels = channels.filter { it.isHomeExternalSectionChannel() },
            joinedChannelsOnly = joinedChannelsOnly,
        )
            .filter { it.id !in customPlacedConversationIds && it.id !in pinnedShownConversationIds }
            .orderedBySidebarIds(channelOrder)
            .sortedForSidebar(jointChannelSortModeState) { it.name }
    }
    val hiddenDmIdSet = remember(hiddenDmIds) { hiddenDmIds.toSet() }
    val displayedDirectMessages = remember(directMessages, dmOrder, directMessageSortMode, hiddenDmIdSet, customPlacedConversationIds, pinnedShownConversationIds) {
        directMessages
            .filter { it.id !in customPlacedConversationIds && it.id !in pinnedShownConversationIds }
            .orderedBySidebarIds(dmOrder)
            .filter { dm ->
                val mergedLoungeId = dm.mergedAgentLounge?.channelId
                val hidden = dm.id in hiddenDmIdSet && (mergedLoungeId == null || mergedLoungeId in hiddenDmIdSet)
                !hidden || dm.homeConversationBadgeProjection().hasUnread || dm.mentioned
            }
            .sortedForSidebar(directMessageSortMode) { it.name }
    }
    // Agent Lounge v0: the Lounges' own rows, sorted with the DMs (after them in Manual order).
    val directMessageSectionRows = remember(displayedDirectMessages, agentLounges, hiddenDmIdSet, pinnedShownConversationIds, directMessageSortMode) {
        homeSidebarDirectMessageSectionRows(
            directMessages = displayedDirectMessages,
            lounges = homeSidebarVisibleAgentLounges(agentLounges, pinnedShownConversationIds, hiddenDmIdSet),
            mode = directMessageSortMode
        )
    }
    LaunchedEffect(currentServerId, pinnedItems, displayedPinned) {
        val resolvedKeys = displayedPinned.mapTo(mutableSetOf()) { it.key }
        val unresolvedTypedCount =
            pinnedItems.count { item ->
                "${item.kind.trim().lowercase()}:${item.id.trim()}" !in resolvedKeys
            }
        val sample =
            displayedPinned
                .take(6)
                .joinToString(separator = ";") { row ->
                    when (val target = row.clickTarget()) {
                        is RaftHomePinnedClickTarget.Conversation -> "${row.key}->conversation:${target.conversationId}"
                        is RaftHomePinnedClickTarget.Member -> "${row.key}->member:${target.identity.memberId.value}"
                        null -> "${row.key}->none"
                    }
                }
        diagnosticsLogger(
            "shared_home_pinned_resolution serverId=$currentServerId " +
                "typed=${pinnedItems.size} rows=${displayedPinned.size} " +
                "conversation=${displayedPinned.count { it.conversation != null }} " +
                "memberFallback=${displayedPinned.count { it.member != null }} " +
                "unresolved=$unresolvedTypedCount sample=$sample"
        )
    }
    val pinnedItemsForSort = remember(displayedPinned) { displayedPinned.mapNotNull { it.toSidebarSortItem() } }
    val hasDisplayedPinned = displayedPinned.isNotEmpty()
    val hasDisplayedJointChannels = displayedJointChannels.isNotEmpty()
    // Keep the DMs section while its rows are still loading (skeletons).
    val hasDisplayedDirectMessages = directMessageSectionRows.isNotEmpty() || showLoadingSkeletons
    val displayedSidebarSections =
        remember(
            sectionOrder,
            customSections,
            displayedCustomSections,
            hasDisplayedPinned,
            hasDisplayedJointChannels,
            hasDisplayedDirectMessages,
            hideEmptySections
        ) {
            homeSidebarSectionOrder(
                sectionOrder = sectionOrder,
                customSections = customSections,
                customSectionRows = displayedCustomSections,
                hasPinned = hasDisplayedPinned,
                hasJointChannels = hasDisplayedJointChannels,
                hasDirectMessages = hasDisplayedDirectMessages,
                hideEmptySections = hideEmptySections
            )
        }
    // Parity #16b: sidebar multi-select state (server-scoped, dismissed on Back or server switch).
    var multiSelection by remember(currentServerId) { mutableStateOf(HomeSidebarSelectionState.Off) }
    val activeMultiSelection = multiSelection.forServer(currentServerId)
    val selectionMode = activeMultiSelection.active
    val toastHost = LocalRaftToastHostState.current
    val undoLabel = stringResource(Res.string.common_undo)
    val pinnedSelectableKeys = remember(displayedPinned) { displayedPinned.mapNotNull { it.conversation?.id } }
    val jointSelectableKeys = remember(displayedJointChannels) { displayedJointChannels.map { it.id } }
    val channelSelectableKeys = remember(displayedChannels) { displayedChannels.map { it.id } }
    val dmSelectableKeys = remember(directMessageSectionRows) { directMessageSectionRows.map { it.id } }
    val selectionSections =
        remember(
            displayedSidebarSections,
            pinnedSelectableKeys,
            jointSelectableKeys,
            channelSelectableKeys,
            dmSelectableKeys,
            pinnedExpanded,
            jointChannelsExpanded,
            channelsExpanded,
            directMessagesExpanded,
            collapsedCustomSectionIds,
        ) {
            displayedSidebarSections.map { section ->
                when (section) {
                    RaftHomeSidebarSection.Pinned ->
                        HomeSidebarSelectionSection(rows = pinnedSelectableKeys, collapsed = !pinnedExpanded)
                    RaftHomeSidebarSection.JointChannels ->
                        HomeSidebarSelectionSection(rows = jointSelectableKeys, collapsed = !jointChannelsExpanded)
                    RaftHomeSidebarSection.Channels ->
                        HomeSidebarSelectionSection(rows = channelSelectableKeys, collapsed = !channelsExpanded)
                    RaftHomeSidebarSection.DirectMessages ->
                        HomeSidebarSelectionSection(rows = dmSelectableKeys, collapsed = !directMessagesExpanded)
                    is RaftHomeSidebarSection.Custom ->
                        HomeSidebarSelectionSection(
                            rows = section.rows.items.map { it.id },
                            collapsed = section.rows.section.id in collapsedCustomSectionIds,
                        )
                }
            }
        }
    val conversationById =
        remember(channels, directMessages, agentLounges) {
            buildMap {
                channels.forEach { put(it.id, it) }
                directMessages.forEach { put(it.id, it) }
                agentLounges.forEach { put(it.id, it) }
            }
        }
    val selectedHomeRows =
        remember(activeMultiSelection.keys, selectionSections, conversationById, pinnedShownConversationIds) {
            if (!activeMultiSelection.active || activeMultiSelection.keys.isEmpty()) {
                emptyList()
            } else {
                orderedHomeSidebarSelection(activeMultiSelection.keys, selectionSections)
                    .distinct()
                    .mapNotNull { id ->
                        val conversation = conversationById[id] ?: return@mapNotNull null
                        HomeSidebarSelectedRowEntry(
                            key = id,
                            conversation = conversation,
                            bulkEntry = toSidebarBulkMoveEntry(conversation),
                            pinned = id in pinnedShownConversationIds,
                            hasUnread =
                                conversation.unreadCount > 0 ||
                                    conversation.markedUnread ||
                                    conversation.mentioned ||
                                    conversation.followedThreadUnreadCount > 0,
                            canLeave = canBulkLeaveHomeChannel(conversation),
                        )
                    }
            }
        }
    val canonicalPinnedItems =
        remember(pinnedItems, pinnedChannelIds, pinnedAgentIds, pinnedOrder) {
            resolveCanonicalSidebarPinnedItems(
                pinned = pinnedItems,
                pinnedChannelIds = pinnedChannelIds,
                pinnedAgentIds = pinnedAgentIds,
                pinnedOrder = pinnedOrder,
            )
        }
    val toggleRowSelection: (String) -> Unit = { id ->
        multiSelection = activeMultiSelection.toggleKey(id)
    }
    RaftBackHandler(enabled = selectionMode && data.active, label = "home_sidebar_selection") {
        multiSelection = HomeSidebarSelectionState.Off
    }
    val pinnedSectionHasUnread = remember(displayedPinned) { displayedPinned.any { it.conversation?.homeConversationBadgeProjection()?.hasUnread == true } }
    val channelSectionHasUnread = remember(displayedChannels) { displayedChannels.any { it.homeConversationBadgeProjection().hasUnread } }
    val jointChannelSectionHasUnread = remember(displayedJointChannels) { displayedJointChannels.any { it.homeConversationBadgeProjection().hasUnread } }
    val directMessageSectionHasUnread = remember(directMessageSectionRows) { directMessageSectionRows.any { it.homeConversationBadgeProjection().hasUnread } }
    val serverSwitcherHasOtherUnread =
        remember(currentServerId, servers) {
            homeServerSwitcherHasOtherUnread(currentServerId, servers)
        }
    val currentHomeHeaderServer =
        remember(currentServerId, currentServerName, servers) {
            homeHeaderServerIdentity(
                currentServerId = currentServerId,
                currentServerName = currentServerName,
                servers = servers
            )
        }
    val sidebarSelection =
        homeSidebarSelection(
            selectedChannelId = selectedChannelId,
            selectedConversationSection = selectedConversationSection,
            channels = channels,
            directMessages = directMessages,
            searchSelected = searchSelected,
            activitySelected = activitySelected,
            savedSelected = savedSelected,
            draftsSelected = draftsSelected,
            pinnedChannelIds = pinnedIdSet
        )
    // #211 React parity (revised by @artin 23:38): pinned row and
    // its original-section copy both render the same conversationId,
    // and both must show the Selected highlight at the same time.
    // Use the conversationId match directly so the per-section
    // gating in `sectionSelection()` doesn't filter out the second
    // copy. Each row owns its press state (the designsystem row's own
    // interaction source), so the two copies don't press together.
    val channelSectionSelection = sidebarSelection.sectionSelection(RaftHomeConversationSection.Channel)
    val jointChannelSectionSelection = sidebarSelection.sectionSelection(RaftHomeConversationSection.JointChannel)
    val directMessageSectionSelection = sidebarSelection.sectionSelection(RaftHomeConversationSection.DirectMessage)
    val pinnedSectionSelection = sidebarSelection.sectionSelection(RaftHomeConversationSection.Pinned)
    val pullToRefreshMode =
        rememberRaftRealtimePagePullToRefreshMode(
            pageEnabled = homePullToRefreshEnabled(contentRefreshEnabled && !showLoadingSkeletons)
        )
    val pullToRefreshEnabled = pullToRefreshMode.enabled
    val lazyItemCount =
        homeLazyItemCount(
            channelsCount = displayedChannels.size,
            jointCount = displayedJointChannels.size,
            directMessagesCount = directMessageSectionRows.size,
            pinnedCount = displayedPinned.size,
            channelsExpanded = channelsExpanded,
            jointChannelsExpanded = jointChannelsExpanded,
            directMessagesExpanded = directMessagesExpanded,
            pinnedExpanded = pinnedExpanded,
            hasInlineError = inlineError != null,
            channelSkeletonCount =
                if (channelsExpanded && loadingSkeletonRowsShown) HomeLoadingChannelSkeletonRows else 0,
            directMessageSkeletonCount =
                if (directMessagesExpanded && loadingSkeletonRowsShown) HomeLoadingDirectMessageSkeletonRows else 0
        )
    val lazyKeyRegistry = remember { HomeSidebarLazyKeyRegistry() }
    val pinnedLazyKeys =
        lazyKeyRegistry.keysFor(
            serverId = currentServerId,
            section = "pinned",
            identities = displayedPinned.map { it.key }
        )
    val jointChannelLazyKeys =
        lazyKeyRegistry.keysFor(
            serverId = currentServerId,
            section = "joint",
            identities = displayedJointChannels.map { it.id }
        )
    val channelLazyKeys =
        lazyKeyRegistry.keysFor(
            serverId = currentServerId,
            section = "channel",
            identities = displayedChannels.map { it.id }
        )
    val directMessageLazyKeys =
        lazyKeyRegistry.keysFor(
            serverId = currentServerId,
            section = "dm",
            identities = directMessageSectionRows.map { it.id }
        )
    val listState =
        rememberLazyListState(
            initialFirstVisibleItemIndex = initialListPosition.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = initialListPosition.firstVisibleItemScrollOffset
        )
    var listStateServerId by remember { mutableStateOf(listPositionServerId) }
    var listPremeasureServerId by remember { mutableStateOf(currentServerId) }
    var listPremeasureLimit by remember { mutableStateOf(homeListInitialBeyondBoundsItemCount()) }
    val homeUserScrollGeneration = remember { HomeUserScrollGeneration() }
    val homeActive = data.active
    RaftScrollFrameSignalEffect(list = "home") { homeActive && listState.isScrollInProgress }
    val listPositionRestoreStartUserScrollGeneration =
        remember(
            listPositionServerId,
            initialListPosition.firstVisibleItemIndex,
            initialListPosition.firstVisibleItemScrollOffset
        ) {
            // Capture the restore intent at composition time. A pointer move
            // before the effect gets the viewport retires this intent.
            homeUserScrollGeneration.value
        }
    val latestOnListPositionSnapshot by rememberUpdatedState(onListPositionSnapshot)
    DisposableEffect(listState, currentServerId) {
        val snapshotServerId = currentServerId
        onDispose {
            if (homeListStateOwnerMatches(snapshotServerId, listStateServerId)) {
                latestOnListPositionSnapshot(
                    snapshotServerId,
                    listState.toAppShellLazyListPosition()
                )
            }
        }
    }
    val listScope = rememberCoroutineScope()
    val scrollToTopRequestFence = remember { AppShellScrollToTopRequestFence(scrollToTopRequest) }
    LaunchedEffect(scrollToTopRequest) {
        if (scrollToTopRequestFence.consume(scrollToTopRequest)) {
            listState.animateScrollToTopExpressive()
        }
    }
    var pullRefreshActive by remember(currentServerId) { mutableStateOf(false) }
    val standardPullToRefreshEnabled = pullToRefreshEnabled && !pullToRefreshMode.silent
    LaunchedEffect(contentRefreshing, standardPullToRefreshEnabled) {
        if (!contentRefreshing || !standardPullToRefreshEnabled) {
            pullRefreshActive = false
        }
    }
    val pullRefreshing = contentRefreshing && standardPullToRefreshEnabled && pullRefreshActive
    // artin 2026-08-06 ruling (task #113): app update does NOT go through the
    // notification center — the app shell shows it (RaftAppShellBodyNotices). The Bell
    // trigger and center only see non-app-update notifications.
    val visibleNotifications = remember(notifications) { notifications.nonAppUpdateHomeNotifications() }
    // Wide layout: the bell is in the top bar, so its open state is the shell's; Home still
    // closes it on focus loss, a tab switch and a server switch.
    val topBarBell = LocalRaftAppShellTopBar.current?.takeIf { serverSwitcherInTopBar }
    val localNotificationCenterExpanded = remember(currentServerId) { mutableStateOf(false) }
    var notificationCenterExpanded by (topBarBell?.bellOpen ?: localNotificationCenterExpanded)
    if (topBarBell != null) {
        LaunchedEffect(topBarBell, currentServerId) { topBarBell.bellOpen.value = false }
        SideEffect {
            topBarBell.notifications = visibleNotifications
            topBarBell.onView = onNotificationView
            topBarBell.onDismiss = onNotificationDismiss
        }
        DisposableEffect(topBarBell) {
            onDispose {
                topBarBell.bellOpen.value = false
                topBarBell.notifications = emptyList()
                topBarBell.onView = {}
                topBarBell.onDismiss = {}
            }
        }
    }
    LaunchedEffect(externalFocusLossDismissEpoch) {
        if (externalFocusLossDismissEpoch > 0) {
            notificationCenterExpanded = false
        }
    }
    val latestNotificationCenterOpened by rememberUpdatedState(onNotificationCenterOpened)
    LaunchedEffect(notificationCenterExpanded) {
        if (notificationCenterExpanded) latestNotificationCenterOpened()
    }
    val sidebarInteractionsEnabled = true
    val resolvedTopSafeArea = raftTopSafeAreaPadding()
    val topSafeArea =
        homeShellTopSafeArea(
            applyTopSafeArea = applyTopSafeArea,
            resolvedTopSafeArea = resolvedTopSafeArea,
            topSafeAreaOverride = topSafeAreaOverride,
        )
    // PROTOTYPE (native nav bar): the host bar is the head; the top safe area already includes it
    // (and in landscape iPhone, `raftNativeNavBarLiveTop()` carries the compact 32pt bar height
    // even while the status bar is hidden), so overlays anchor directly beneath the host bar.
    val controlsHeadHeight = RaftTheme.controls.headHeight
    val nativeHomeHead = LocalRaftNativeNavBar.current != null && !serverSwitcherInTopBar
    val nativeHomeHostTop = if (nativeHomeHead) raftNativeNavBarLiveTop() else null
    val nativeHomeBarBottom =
        if (nativeHomeHead && topSafeArea > 0.dp) (nativeHomeHostTop ?: topSafeArea) else 0.dp
    val overlayTopSafeArea = if (nativeHomeHead) (topSafeArea - controlsHeadHeight).coerceAtLeast(0.dp) else topSafeArea
    val bottomSafeArea = if (showBottomBar) raftBottomSafeAreaPadding() else 0.dp
    val bottomBarOverlaysContent = showBottomBar && raftAppBottomTabBarOverlaysContent()
    // Only a bar that floats over the list (the native host bar) needs its band reserved at the
    // list's end. The Compose edge bar sits in its own band below the list, so reserving it too
    // left that band again as blank space under the last row.
    val selectionBarExtraBottomPadding =
        if (selectionMode) RaftSelectionToolbarDefaults.Height + RaftSelectionToolbarDefaults.BottomOffset else 0.dp
    val effectiveBottomContentPadding =
        (if (bottomBarOverlaysContent) {
            bottomContentPadding.max(raftAppBottomTabBarContentInset(bottomSafeArea))
        } else {
            bottomContentPadding
        }) + selectionBarExtraBottomPadding
    // iPhone Duo (raft-design #859): beside the system's side column the bell is Home's page
    // action in the column, and the head is the server switcher line on paper.
    val sideColumnPosture = LocalRaftSideColumnPosture.current
    val bellInColumn =
        !serverSwitcherInTopBar &&
            raftSideColumnControls(
                back = null,
                actions =
                    listOf(
                        homeSideColumnBellAction(visibleNotifications) {
                            notificationCenterExpanded = !notificationCenterExpanded
                        }
                    ),
            )
    // #595: beside the side column on a phone, its 12pt top inset is the head's air above.
    val homeHeadHeight = controlsHeadHeight
    val homeHeadTopOverlap = if (bellInColumn) raftHeadTopInsetOverlap(overlayTopSafeArea) else 0.dp
    val dismissNotificationCenterForFocusLoss = {
        if (notificationCenterExpanded) {
            notificationCenterExpanded = false
        }
    }
    val onServerBadgeClickWithDismiss: () -> Unit = {
        dismissNotificationCenterForFocusLoss()
        onServerBadgeClick()
    }
    val onSearchClickWithDismiss: () -> Unit = {
        dismissNotificationCenterForFocusLoss()
        onSearchClick()
    }
    val onInboxClickWithDismiss: () -> Unit = {
        dismissNotificationCenterForFocusLoss()
        onInboxClick()
    }
    val onSavedClickWithDismiss: () -> Unit = {
        dismissNotificationCenterForFocusLoss()
        onSavedClick()
    }
    val onDraftsClickWithDismiss: () -> Unit = {
        dismissNotificationCenterForFocusLoss()
        onDraftsClick()
    }
    val onAssistantClickWithDismiss: (() -> Unit)? =
        onAssistantClick?.let { open ->
            {
                dismissNotificationCenterForFocusLoss()
                open()
            }
        }
    val onChannelClickWithDismiss: (String) -> Unit = { conversationId ->
        dismissNotificationCenterForFocusLoss()
        onChannelClick(conversationId)
    }
    val onChannelLongPressWithDismiss: (String, RaftPopoverAnchor) -> Unit = { conversationId, anchor ->
        dismissNotificationCenterForFocusLoss()
        onChannelLongPress(conversationId, anchor)
    }
    val onBottomTabSelected: (String) -> Unit = { tabKey ->
        if (shouldDismissHomeNotificationCenterForTabSelection(
                expanded = notificationCenterExpanded,
                selectedTabKey = selectedTabKey,
                targetTabKey = tabKey
            )
        ) {
            notificationCenterExpanded = false
        }
        onTabSelected(tabKey)
    }
    // Web: the wide shell's sidebar column is `layer-sidebar`; the phone's inline list `layer-canvas`.
    val listSurface = if (serverSwitcherInTopBar) RaftTheme.colors.layerSidebar else RaftTheme.colors.layerCanvas
    Box(
        modifier = modifier.fillMaxSize().background(listSurface).padding(outerPadding)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth().background(listSurface)) {
            Column(modifier = Modifier.fillMaxSize()) {
                HomeScreenHeaderSlot(
                    currentServerId = currentServerId,
                    currentServerName = currentServerName,
                    currentHomeHeaderServer = currentHomeHeaderServer,
                    serverSwitcherInTopBar = serverSwitcherInTopBar,
                    nativeHomeHead = nativeHomeHead,
                    homeServerAvatarEnabled = homeServerAvatarEnabled,
                    serverSwitcherHasOtherUnread = serverSwitcherHasOtherUnread,
                    serverSwitcherExpanded = serverSwitcherExpanded,
                    visibleNotifications = visibleNotifications,
                    notificationCenterExpanded = notificationCenterExpanded,
                    headerSyncUpdating = headerSyncUpdating,
                    showLoadingSkeletons = showLoadingSkeletons,
                    pullRefreshing = pullRefreshing,
                    topSafeArea = topSafeArea,
                    bellInColumn = bellInColumn,
                    onServerBadgeClickWithDismiss = onServerBadgeClickWithDismiss,
                    onNotificationToggle = { notificationCenterExpanded = !notificationCenterExpanded },
                    onTitleBlankClick = {
                        dismissNotificationCenterForFocusLoss()
                        listScope.launch { listState.animateScrollToTopExpressive() }
                    },
                )
                RaftAppShellBodyTopBanner(topLevelPage = true)
                // Task #164 (stdrc O2): under the head, above the list; the counts stay as they are.
                // A read warehouse that is only behind shows no notice (artin): the counts keep the
                // last good result and update silently on recovery.
                if (unreadStale && unreadUnavailable) {
                    RaftReadWarehouseUnavailableNotice(stringResource(Res.string.home_unread_unavailable_notice))
                }
                BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    val targetHomeBeyondBoundsItemCount =
                        homeListBeyondBoundsItemCount(
                            itemCount = lazyItemCount,
                            viewportHeightDp = maxHeight.value
                        )
                    val homeBeyondBoundsItemCount =
                        if (listPremeasureServerId == currentServerId) {
                            listPremeasureLimit.coerceAtMost(targetHomeBeyondBoundsItemCount)
                        } else {
                            HomeListMinBeyondBoundsItemCount.coerceAtMost(targetHomeBeyondBoundsItemCount)
                        }
                    LaunchedEffect(
                        currentServerId,
                        listPositionServerId,
                        initialListPosition.firstVisibleItemIndex,
                        initialListPosition.firstVisibleItemScrollOffset,
                        targetHomeBeyondBoundsItemCount,
                        contentRefreshing
                    ) {
                        if (listStateServerId != listPositionServerId) {
                            latestOnListPositionSnapshot(
                                listStateServerId,
                                listState.toAppShellLazyListPosition()
                            )
                            if (
                                shouldRestoreHomeListPosition(
                                    listStateServerId = listStateServerId,
                                    listPositionServerId = listPositionServerId,
                                    restoreStartUserScrollGeneration = listPositionRestoreStartUserScrollGeneration,
                                    currentUserScrollGeneration = homeUserScrollGeneration.value,
                                    isScrollInProgress = listState.isScrollInProgress
                                )
                            ) {
                                listState.scrollToItem(
                                    initialListPosition.firstVisibleItemIndex,
                                    initialListPosition.firstVisibleItemScrollOffset
                                )
                            }
                            // A skipped restore is consumed too: otherwise a later,
                            // unrelated effect restart could pull the user back.
                            listStateServerId = listPositionServerId
                        }
                        if (listPremeasureServerId != currentServerId) {
                            listPremeasureLimit = homeListInitialBeyondBoundsItemCount()
                            listPremeasureServerId = currentServerId
                        }
                        if (listPremeasureLimit > targetHomeBeyondBoundsItemCount) {
                            listPremeasureLimit = targetHomeBeyondBoundsItemCount
                        }
                        if (!homeListShouldRampBeyondBounds(contentRefreshing)) {
                            return@LaunchedEffect
                        }
                        while (listPremeasureLimit < targetHomeBeyondBoundsItemCount) {
                            withFrameNanos { }
                            listPremeasureLimit =
                                homeListNextServerSwitchBeyondBoundsItemCount(
                                    current = listPremeasureLimit,
                                    target = targetHomeBeyondBoundsItemCount
                                )
                        }
                    }
                    traceMarkdownSection(RaftHomeTraceNames.LIST_RENDER, lazyItemCount) {
                        RaftPullToRefresh(
                            isRefreshing = pullRefreshing,
                            onRefresh = {
                                pullRefreshActive = true
                                onRefresh()
                            },
                            modifier = Modifier.fillMaxSize(),
                            enabled = pullToRefreshEnabled,
                            silent = pullToRefreshMode.silent,
                            onSilentRefresh = onSilentRefresh,
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        // raft-ui 0.60 SidebarContent: ScrollArea `trigger="scroll"`, the
                                        // overlay scrollbar shows only while the list scrolls (slock #12568).
                                        .raftScrollbar(listState, trigger = RaftScrollbarTrigger.Scroll)
                                        // PROTOTYPE (native nav bar): drives the host's large title.
                                        .raftNativeNavBarPrimaryList(listState)
                                        .touchListener { type, _ ->
                                            if (type == TouchType.Move) {
                                                homeUserScrollGeneration.value += 1
                                            }
                                        }
                                        .scrollToTop {
                                            listScope.launch {
                                                listState.animateScrollToTopExpressive()
                                            }
                                        },
                                // Rows keep their own 1dp margins (raft-ui SidebarItem `my-px`).
                            ) {
                                // Web phone Home (Sidebar.tsx `px-2 pt-1`): the list starts 4dp under the
                                // header; the first row's own 1dp margin puts its box 5dp down. Under the
                                // wide top bar, with no head, 8dp (Sidebar `hideTitle`: `pt-2`).
                                item { Spacer(Modifier.height(HomeListTopPadding)) }
                                // Jasper 2026-10-20: with the phone bar on screen, Search and Activity
                                // live there (Search and Activity tabs); only Saved stays here. The wide
                                // rail carries both too (nav spec §5), so it drops them as well.
                                if (homeSidebarShowsSearchAndActivityRows(searchAndActivityOnShellNav)) {
                                    item { HomeSidebarEntryRow(RaftLucideIconName.Search, labels.search, selected = sidebarSelection.topAction == RaftHomeSidebarTopSelection.Search, modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding), onClick = if (sidebarInteractionsEnabled) onSearchClickWithDismiss else null) }
                                    // artin 2026-10-20: without the phone bar the Home 动态 row is the Activity entry (muscle
                                    // memory); it opens that same kept-alive tab via openHomeSecondaryDestination(Activity).
                                    item {
                                        val activityProjection =
                                            homeActivitySidebarProjection(
                                                activityUnreadCount = inboxUnreadCount,
                                                activityTotalCount = inboxTotalCount
                                            )
                                        HomeSidebarEntryRow(
                                            RaftLucideIconName.Activity,
                                            labels.inbox,
                                            selected = sidebarSelection.topAction == RaftHomeSidebarTopSelection.Activity,
                                            modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding),
                                            onClick = if (sidebarInteractionsEnabled) onInboxClickWithDismiss else null,
                                            trailing =
                                                when {
                                                    activityProjection.unreadCount > 0 -> {
                                                        { RaftUnreadCount(activityProjection.unreadCount, contentDescription = null) }
                                                    }
                                                    activityProjection.totalLabel != null -> {
                                                        { RaftSidebarItemMeta(activityProjection.totalLabel) }
                                                    }
                                                    else -> null
                                                }
                                        )
                                    }
                                }
                                item { HomeSidebarEntryRow(RaftLucideIconName.Bookmark, labels.saved, selected = sidebarSelection.topAction == RaftHomeSidebarTopSelection.Saved, modifier = Modifier.testTag("sidebar-saved-entry").padding(horizontal = HomeListRowHorizontalPadding), trailing = formatHomeSavedCount(savedCount)?.let { count -> { RaftSidebarItemMeta(count) } }, onClick = if (sidebarInteractionsEnabled) onSavedClickWithDismiss else null) }
                                // Drafts (drafts_section_v0, botiverse/slock #12159): under Saved, the same kind of
                                // row with its gray count (hidden at 0). Null: the flag is off, no row.
                                if (draftsCount != null) {
                                    item { HomeSidebarEntryRow(RaftLucideIconName.Pencil, labels.drafts, selected = sidebarSelection.topAction == RaftHomeSidebarTopSelection.Drafts, modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding), trailing = formatHomeDraftsCount(draftsCount, draftsHasMore)?.let { count -> { RaftSidebarItemMeta(count) } }, onClick = if (sidebarInteractionsEnabled) onDraftsClickWithDismiss else null) }
                                }
                                // The personal assistant (web phone Home, botiverse/slock #14598): after Saved and
                                // Drafts, Ottie's round face where the others have a glyph; never selected.
                                if (onAssistantClickWithDismiss != null) {
                                    item(key = "entry-assistant") { HomeSidebarAssistantRow(Modifier.padding(horizontal = HomeListRowHorizontalPadding), onClick = if (sidebarInteractionsEnabled) onAssistantClickWithDismiss else null) }
                                }
                                item(key = "entries-list-bottom") { HomeSidebarListEdge(HomeSidebarListEdgeInset) }
                                inlineError?.let { error ->
                                    item {
                                        HomeInlineErrorCard(
                                            error = error,
                                            modifier =
                                                Modifier
                                                    .padding(horizontal = HomeListHorizontalPadding, vertical = RaftAppSpacing.Sm),
                                            onAction = onInlineErrorAction
                                        )
                                    }
                                }
                            // Sections render in web's normalized sectionOrder: system and
                            // custom sections interleave (web Sidebar.tsx renders every block
                            // with CSS `order = sectionOrder.indexOf(id)`); empty sections hide.
                            // Between blocks, as on the web: a section header's own `pt-4`, and on a
                            // touch screen the SidebarList's `py-2` round each section's rows
                            // (HomeSidebarListEdge).
                            displayedSidebarSections.forEach { sidebarSection ->
                                when (sidebarSection) {
                                    RaftHomeSidebarSection.Pinned -> {
                                        item {
                                            HomeSidebarSectionHeader(
                                                title = labels.pinned,
                                                count = displayedPinned.size,
                                                expanded = pinnedExpanded,
                                                onExpandedChange = {
                                                    if (sidebarInteractionsEnabled) {
                                                        RaftProductEvents.sidebarActionSelected(
                                                            if (it) RaftSidebarAction.ExpandSection else RaftSidebarAction.CollapseSection,
                                                            RaftSidebarActionSurface.SectionHeader,
                                                        )
                                                        sectionCollapse.setCollapsed(RaftHomeSectionCollapseKey.Pinned, !it)
                                                    }
                                                },
                                                longPressIdentity = "$currentServerId:system:pinned",
                                                menuOpen = activeSystemSectionMenu == RaftHomeSortSection.Pinned,
                                                sortMenuOpen = activeSortMenu == RaftHomeSortSection.Pinned,
                                                attention = pinnedSectionHasUnread,
                                                sortLabel = "${labels.sortChannels} ${labels.pinned}",
                                                onSortClick = { anchor ->
                                                    if (sidebarInteractionsEnabled) {
                                                        val opening = activeSortMenu != RaftHomeSortSection.Pinned
                                                        if (opening) {
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenSort,
                                                                RaftSidebarActionSurface.SectionHeader,
                                                            )
                                                        }
                                                        activeSortMenu = if (opening) RaftHomeSortSection.Pinned else null
                                                        sortMenuAnchor = anchor
                                                    }
                                                },
                                                onLongPress =
                                                    if (sidebarInteractionsEnabled) {
                                                        { anchor ->
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenMenu,
                                                                RaftSidebarActionSurface.SectionMenu,
                                                            )
                                                            activeSystemSectionMenu = RaftHomeSortSection.Pinned
                                                            systemSectionMenuAnchor = anchor
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                selectionMode = selectionMode,
                                                sectionSelection =
                                                    if (selectionMode && pinnedSelectableKeys.isNotEmpty()) {
                                                        homeSidebarSectionSelection(activeMultiSelection.keys, pinnedSelectableKeys)
                                                    } else {
                                                        null
                                                    },
                                                selectedCountInSection =
                                                    if (selectionMode) pinnedSelectableKeys.count { it in activeMultiSelection.keys } else 0,
                                                sectionSelectionTag = HomeSidebarSelectionTags.sectionCheckbox("system:pinned"),
                                                onToggleSectionSelection = {
                                                    multiSelection = activeMultiSelection.toggleSection(pinnedSelectableKeys)
                                                },
                                                modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                            )
                                        }
                                        if (pinnedExpanded) item(key = "pinned-list-top:$currentServerId") { HomeSidebarListEdge(if (displayedPinned.isEmpty() && showLoadingSkeletons) HomeSidebarEmptyListHeight else HomeSidebarListEdgeInset) }
                                        // Web: while the lists load, Pinned shows neither its hint nor rows.
                                        if (pinnedExpanded && displayedPinned.isEmpty() && !showLoadingSkeletons) {
                                            item(key = "pinned-empty:$currentServerId") {
                                                HomeSidebarSectionEmptyHint(labels.pinnedSectionEmpty, Modifier.padding(horizontal = HomeListRowHorizontalPadding))
                                            }
                                        }
                                        if (pinnedExpanded) {
                                            items(displayedPinned.size, key = { index -> pinnedLazyKeys[index] }) { index ->
                                                val pinnedRow = displayedPinned[index]
                                                val pinned = pinnedRow.conversation
                                                val pinnedMember = pinnedRow.member
                                                val isDirectMessage = pinned?.isDirectMessageConversation() == true || pinnedMember != null
                                                // #211 React parity (revised by @artin 23:38): pinned copy and
                                                // original-section copy of the same conversation both
                                                // render Selected when their conversationId matches.
                                                val pinnedSelected = pinned != null && pinned.matchesSidebarSelection(sidebarSelection.conversationId)
                                                val pinnedMenuOpen =
                                                    if (pinned != null) {
                                                        activePinMenuConversationId == pinned.id && activeMenuSection == RaftHomeSortSection.Pinned
                                                    } else {
                                                        activePinnedMemberMenuKey == pinnedRow.key
                                                    }
                                                val handleLongPress: (RaftPopoverAnchor) -> Unit = { anchor ->
                                                    when {
                                                        pinned != null -> {
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenMenu,
                                                                RaftSidebarActionSurface.RowMenu,
                                                                pinned.sidebarRowKind(),
                                                            )
                                                            onChannelLongPressWithDismiss(pinned.id, anchor)
                                                            activePinnedMemberMenuKey = null
                                                            activePinMenuConversationId = pinned.id
                                                            activeMenuSection = RaftHomeSortSection.Pinned
                                                            pinMenuAnchor = anchor
                                                        }
                                                        pinnedMember != null -> {
                                                            // Typed pinned members can exist before a DM
                                                            // conversation is materialized. They still own
                                                            // a stable member id in the per-user pinned
                                                            // order, so expose the section-level Sort action
                                                            // without inventing conversation operations.
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenMenu,
                                                                RaftSidebarActionSurface.RowMenu,
                                                                pinnedMember.sidebarRowKind(),
                                                            )
                                                            dismissNotificationCenterForFocusLoss()
                                                            activePinMenuConversationId = null
                                                            activePinnedMemberMenuKey = pinnedRow.key
                                                            activeMenuSection = RaftHomeSortSection.Pinned
                                                            pinMenuAnchor = anchor
                                                        }
                                                    }
                                                }
                                                if (pinned?.agentLounge != null) {
                                                    // Agent Lounge v0: a pinned Lounge shows only here, as its own row.
                                                    HomeSidebarAgentLoungeRow(
                                                        lounge = pinned,
                                                        interactionIdentity = homeSidebarInteractionIdentity("pinned", pinnedRow.key),
                                                        cacheServerId = currentServerId,
                                                        memberAvatarResolver = memberAvatarResolver,
                                                        selected = !selectionMode && pinnedSelected,
                                                        menuOpen = pinnedMenuOpen,
                                                        onClick =
                                                            if (sidebarInteractionsEnabled) {
                                                                if (selectionMode) ({ toggleRowSelection(pinned.id) }) else ({ onChannelClickWithDismiss(pinned.id) })
                                                            } else {
                                                                null
                                                            },
                                                        onLongPress = if (sidebarInteractionsEnabled && !selectionMode) handleLongPress else null,
                                                        selectionChecked = if (selectionMode) (pinned.id in activeMultiSelection.keys) else null,
                                                        selectionRowKey = pinned.id,
                                                        modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                                    )
                                                } else if (isDirectMessage) {
                                                    HomeSidebarDirectMessageRow(
                                                        interactionIdentity = homeSidebarInteractionIdentity("pinned", pinnedRow.key),
                                                        name = pinned?.name ?: pinnedMember?.name.orEmpty(),
                                                        description = pinned?.description ?: pinnedMember?.description,
                                                        avatarLabel = pinned?.avatarLabel ?: pinnedMember?.avatarLabel.orEmpty(),
                                                        peerType =
                                                            pinned?.peerType
                                                                ?: pinnedMember?.identity?.kind?.memberKindWireValue(),
                                                        memberId =
                                                            pinned?.presenceMemberId
                                                                ?: pinnedMember?.identity?.memberId?.value,
                                                        cacheServerId = currentServerId,
                                                        agentStatusResolver = agentStatusResolver,
                                                        memberAvatarResolver = memberAvatarResolver,
                                                        modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding),
                                                        hasDraft = pinned?.hasDraft == true,
                                                        muted = pinned?.activityMuted == true,
                                                        unreadCount = pinned?.unreadCount ?: 0,
                                                        dmSideUnread = pinned?.dmSideUnread,
                                                        loungeSideUnread = pinned?.loungeSideUnread,
                                                        markedUnread = pinned?.markedUnread == true,
                                                        mentioned = pinned?.mentioned == true,
                                                        selected = !selectionMode && pinnedSelected,
                                                        menuOpen = pinnedMenuOpen,
                                                        onClick =
                                                            if (sidebarInteractionsEnabled) {
                                                                if (selectionMode && pinned != null) {
                                                                    { toggleRowSelection(pinned.id) }
                                                                } else if (selectionMode) {
                                                                    null
                                                                } else {
                                                                    {
                                                                        when (val target = pinnedRow.clickTarget()) {
                                                                            is RaftHomePinnedClickTarget.Conversation -> {
                                                                                diagnosticsLogger(
                                                                                    "shared_home_pinned_click serverId=$currentServerId " +
                                                                                        "key=${pinnedRow.key} target=conversation " +
                                                                                        "conversationId=${target.conversationId}"
                                                                                )
                                                                                onChannelClickWithDismiss(target.conversationId)
                                                                            }
                                                                            is RaftHomePinnedClickTarget.Member -> {
                                                                                diagnosticsLogger(
                                                                                    "shared_home_pinned_click serverId=$currentServerId " +
                                                                                        "key=${pinnedRow.key} target=member " +
                                                                                        "memberId=${target.identity.memberId.value} " +
                                                                                        "memberKind=${target.identity.kind.memberKindWireValue()}"
                                                                                )
                                                                                dismissNotificationCenterForFocusLoss()
                                                                                onPinnedMemberClick(target.identity)
                                                                            }
                                                                            null -> Unit
                                                                        }
                                                                    }
                                                                }
                                                            } else {
                                                                null
                                                            },
                                                        onLongPress = if (sidebarInteractionsEnabled && !selectionMode && pinnedRow.supportsLongPress()) handleLongPress else null,
                                                        selectionChecked = if (selectionMode && pinned != null) (pinned.id in activeMultiSelection.keys) else null,
                                                        selectionRowKey = pinned?.id ?: pinnedRow.key,
                                                    )
                                                } else if (pinned != null) {
                                                    HomeSidebarChannelRow(
                                                        name = pinned.name,
                                                        symbol = pinned.homeChannelSymbol(currentHomeHeaderServer.publicPageLive),
                                                        joined = pinned.joined,
                                                        hasDraft = pinned.hasDraft,
                                                        muted = pinned.activityMuted,
                                                        bridgeProvider = pinned.bridgeProvider,
                                                        bridgeSyncProblem = pinned.bridgeSyncProblem,
                                                        bridgeSyncReason = pinned.bridgeSyncReason,
                                                        unreadCount = pinned.unreadCount,
                                                        markedUnread = pinned.markedUnread,
                                                        hasNew = pinned.hasNew,
                                                        mentioned = pinned.mentioned,
                                                        followedThreadUnreadCount = pinned.followedThreadUnreadCount,
                                                        interactionIdentity = homeSidebarInteractionIdentity("pinned", pinnedRow.key),
                                                        selected = !selectionMode && pinnedSelected,
                                                        menuOpen = pinnedMenuOpen,
                                                        onClick =
                                                            if (sidebarInteractionsEnabled) {
                                                                if (selectionMode) ({ toggleRowSelection(pinned.id) }) else ({ onChannelClickWithDismiss(pinned.id) })
                                                            } else {
                                                                null
                                                            },
                                                        onLongPress = if (sidebarInteractionsEnabled && !selectionMode) handleLongPress else null,
                                                        selectionChecked = if (selectionMode) (pinned.id in activeMultiSelection.keys) else null,
                                                        selectionRowKey = pinned.id,
                                                        modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                                    )
                                                }
                                            }
                                        }
                                        if (pinnedExpanded && !(displayedPinned.isEmpty() && showLoadingSkeletons)) item(key = "pinned-list-bottom:$currentServerId") { HomeSidebarListEdge(HomeSidebarListEdgeInset) }
                                    }

                                    // External: only here while it holds a channel ([homeSidebarSectionOrder]),
                                    // so it has no empty line and no loading rows.
                                    RaftHomeSidebarSection.JointChannels -> {
                                        item {
                                            HomeSidebarSectionHeader(
                                                title = labels.external,
                                                count = displayedJointChannels.size,
                                                expanded = jointChannelsExpanded,
                                                onExpandedChange = {
                                                    if (sidebarInteractionsEnabled) {
                                                        RaftProductEvents.sidebarActionSelected(
                                                            if (it) RaftSidebarAction.ExpandSection else RaftSidebarAction.CollapseSection,
                                                            RaftSidebarActionSurface.SectionHeader,
                                                        )
                                                        sectionCollapse.setCollapsed(RaftHomeSectionCollapseKey.JointChannels, !it)
                                                    }
                                                },
                                                longPressIdentity = "$currentServerId:system:joint",
                                                menuOpen = activeSystemSectionMenu == RaftHomeSortSection.JointChannels,
                                                sortMenuOpen = activeSortMenu == RaftHomeSortSection.JointChannels,
                                                attention = jointChannelSectionHasUnread,
                                                sortLabel = "${labels.sortChannels} ${labels.external}",
                                                onSortClick = { anchor ->
                                                    if (sidebarInteractionsEnabled) {
                                                        val opening = activeSortMenu != RaftHomeSortSection.JointChannels
                                                        if (opening) {
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenSort,
                                                                RaftSidebarActionSurface.SectionHeader,
                                                            )
                                                        }
                                                        activeSortMenu = if (opening) RaftHomeSortSection.JointChannels else null
                                                        sortMenuAnchor = anchor
                                                    }
                                                },
                                                addLabel = labels.createExternalChannel.takeIf { onCreateJointChannelClick != null },
                                                onAddClick =
                                                    onCreateJointChannelClick?.let { createExternal ->
                                                        {
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.CreateExternalChannel,
                                                                RaftSidebarActionSurface.SectionHeader,
                                                            )
                                                            createExternal()
                                                        }
                                                    },
                                                addEnabled = sidebarInteractionsEnabled,
                                                onLongPress =
                                                    if (sidebarInteractionsEnabled) {
                                                        { anchor ->
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenMenu,
                                                                RaftSidebarActionSurface.SectionMenu,
                                                            )
                                                            activeSystemSectionMenu = RaftHomeSortSection.JointChannels
                                                            systemSectionMenuAnchor = anchor
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                selectionMode = selectionMode,
                                                sectionSelection =
                                                    if (selectionMode && jointSelectableKeys.isNotEmpty()) {
                                                        homeSidebarSectionSelection(activeMultiSelection.keys, jointSelectableKeys)
                                                    } else {
                                                        null
                                                    },
                                                selectedCountInSection =
                                                    if (selectionMode) jointSelectableKeys.count { it in activeMultiSelection.keys } else 0,
                                                sectionSelectionTag = HomeSidebarSelectionTags.sectionCheckbox("system:joint"),
                                                onToggleSectionSelection = {
                                                    multiSelection = activeMultiSelection.toggleSection(jointSelectableKeys)
                                                },
                                                modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                            )
                                        }
                                        if (jointChannelsExpanded) item(key = "joint-list-top:$currentServerId") { HomeSidebarListEdge(HomeSidebarListEdgeInset) }
                                        if (jointChannelsExpanded) {
                                            items(displayedJointChannels.size, key = { index -> jointChannelLazyKeys[index] }) { index ->
                                                val channel = displayedJointChannels[index]
                                                val jointSelected = sidebarSelection.conversationId == channel.id
                                                HomeSidebarChannelRow(
                                                    name = channel.name,
                                                    symbol = channel.homeChannelSymbol(currentHomeHeaderServer.publicPageLive),
                                                    joined = channel.joined,
                                                    hasDraft = channel.hasDraft,
                                                    muted = channel.activityMuted,
                                                    bridgeProvider = channel.bridgeProvider,
                                                    bridgeSyncProblem = channel.bridgeSyncProblem,
                                                    bridgeSyncReason = channel.bridgeSyncReason,
                                                    unreadCount = channel.unreadCount,
                                                    markedUnread = channel.markedUnread,
                                                    hasNew = channel.hasNew,
                                                    mentioned = channel.mentioned,
                                                    followedThreadUnreadCount = channel.followedThreadUnreadCount,
                                                    interactionIdentity = homeSidebarInteractionIdentity("joint", channel.id),
                                                    selected = !selectionMode && jointSelected,
                                                    menuOpen = activePinMenuConversationId == channel.id && activeMenuSection == RaftHomeSortSection.JointChannels,
                                                    onClick =
                                                        if (sidebarInteractionsEnabled) {
                                                            if (selectionMode) ({ toggleRowSelection(channel.id) }) else ({ onChannelClickWithDismiss(channel.id) })
                                                        } else {
                                                            null
                                                        },
                                                    onLongPress = if (sidebarInteractionsEnabled && !selectionMode) ({ anchor ->
                                                        RaftProductEvents.sidebarActionSelected(
                                                            RaftSidebarAction.OpenMenu,
                                                            RaftSidebarActionSurface.RowMenu,
                                                            channel.sidebarRowKind(),
                                                        )
                                                        onChannelLongPressWithDismiss(channel.id, anchor)
                                                        activePinMenuConversationId = channel.id
                                                        activeMenuSection = RaftHomeSortSection.JointChannels
                                                        pinMenuAnchor = anchor
                                                    }) else null,
                                                    selectionChecked = if (selectionMode) (channel.id in activeMultiSelection.keys) else null,
                                                    selectionRowKey = channel.id,
                                                    modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                                )
                                            }
                                        }
                                        if (jointChannelsExpanded) item(key = "joint-list-bottom:$currentServerId") { HomeSidebarListEdge(HomeSidebarListEdgeInset) }
                                    }

                                    RaftHomeSidebarSection.Channels -> {
                                        item {
                                            HomeSidebarSectionHeader(
                                                title = labels.channels,
                                                count = displayedChannels.size,
                                                expanded = channelsExpanded,
                                                onExpandedChange = {
                                                    if (sidebarInteractionsEnabled) {
                                                        RaftProductEvents.sidebarActionSelected(
                                                            if (it) RaftSidebarAction.ExpandSection else RaftSidebarAction.CollapseSection,
                                                            RaftSidebarActionSurface.SectionHeader,
                                                        )
                                                        sectionCollapse.setCollapsed(RaftHomeSectionCollapseKey.Channels, !it)
                                                    }
                                                },
                                                longPressIdentity = "$currentServerId:system:channels",
                                                menuOpen = activeSystemSectionMenu == RaftHomeSortSection.Channels,
                                                sortMenuOpen = activeSortMenu == RaftHomeSortSection.Channels,
                                                attention = channelSectionHasUnread,
                                                sortLabel = "${labels.sortChannels} ${labels.channels}",
                                                onSortClick = { anchor ->
                                                    if (sidebarInteractionsEnabled) {
                                                        val opening = activeSortMenu != RaftHomeSortSection.Channels
                                                        if (opening) {
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenSort,
                                                                RaftSidebarActionSurface.SectionHeader,
                                                            )
                                                        }
                                                        activeSortMenu = if (opening) RaftHomeSortSection.Channels else null
                                                        sortMenuAnchor = anchor
                                                    }
                                                },
                                                addLabel = if (canCreateChannel) labels.addChannel else null,
                                                onAddClick =
                                                    if (canCreateChannel) {
                                                        {
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.CreateChannel,
                                                                RaftSidebarActionSurface.SectionHeader,
                                                            )
                                                            onCreateChannelClick()
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                addEnabled = sidebarInteractionsEnabled,
                                                onLongPress =
                                                    if (sidebarInteractionsEnabled) {
                                                        { anchor ->
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenMenu,
                                                                RaftSidebarActionSurface.SectionMenu,
                                                            )
                                                            activeSystemSectionMenu = RaftHomeSortSection.Channels
                                                            systemSectionMenuAnchor = anchor
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                selectionMode = selectionMode,
                                                sectionSelection =
                                                    if (selectionMode && channelSelectableKeys.isNotEmpty()) {
                                                        homeSidebarSectionSelection(activeMultiSelection.keys, channelSelectableKeys)
                                                    } else {
                                                        null
                                                    },
                                                selectedCountInSection =
                                                    if (selectionMode) channelSelectableKeys.count { it in activeMultiSelection.keys } else 0,
                                                sectionSelectionTag = HomeSidebarSelectionTags.sectionCheckbox("system:channels"),
                                                onToggleSectionSelection = {
                                                    multiSelection = activeMultiSelection.toggleSection(channelSelectableKeys)
                                                },
                                                modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                            )
                                        }
                                        val showChannelsEmptyHint = displayedChannels.isEmpty() && !showLoadingSkeletons && inlineError == null
                                        if (channelsExpanded) item(key = "channels-list-top:$currentServerId") { HomeSidebarListEdge(if (displayedChannels.isEmpty() && !showChannelsEmptyHint && !loadingSkeletonRowsShown) HomeSidebarEmptyListHeight else HomeSidebarListEdgeInset) }
                                        if (channelsExpanded && showChannelsEmptyHint) {
                                            item(key = "channels-empty:$currentServerId") {
                                                HomeSidebarSectionEmptyHint(
                                                    text = if (joinedChannelsOnly) labels.noJoinedChannels else labels.noChannelsYet,
                                                    modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding),
                                                )
                                            }
                                        }
                                        if (channelsExpanded) {
                                            items(displayedChannels.size, key = { index -> channelLazyKeys[index] }) { index ->
                                                val channel = displayedChannels[index]
                                                val channelSelected = sidebarSelection.conversationId == channel.id
                                                HomeSidebarChannelRow(
                                                    name = channel.name,
                                                    symbol = channel.homeChannelSymbol(currentHomeHeaderServer.publicPageLive),
                                                    joined = channel.joined,
                                                    hasDraft = channel.hasDraft,
                                                    muted = channel.activityMuted,
                                                    bridgeProvider = channel.bridgeProvider,
                                                    bridgeSyncProblem = channel.bridgeSyncProblem,
                                                    bridgeSyncReason = channel.bridgeSyncReason,
                                                    unreadCount = channel.unreadCount,
                                                    markedUnread = channel.markedUnread,
                                                    hasNew = channel.hasNew,
                                                    mentioned = channel.mentioned,
                                                    followedThreadUnreadCount = channel.followedThreadUnreadCount,
                                                    interactionIdentity = homeSidebarInteractionIdentity("channel", channel.id),
                                                    selected = !selectionMode && channelSelected,
                                                    menuOpen = activePinMenuConversationId == channel.id && activeMenuSection == RaftHomeSortSection.Channels,
                                                    onClick =
                                                        if (sidebarInteractionsEnabled) {
                                                            if (selectionMode) ({ toggleRowSelection(channel.id) }) else ({ onChannelClickWithDismiss(channel.id) })
                                                        } else {
                                                            null
                                                        },
                                                    onLongPress = if (sidebarInteractionsEnabled && !selectionMode) ({ anchor ->
                                                        RaftProductEvents.sidebarActionSelected(
                                                            RaftSidebarAction.OpenMenu,
                                                            RaftSidebarActionSurface.RowMenu,
                                                            channel.sidebarRowKind(),
                                                        )
                                                        onChannelLongPressWithDismiss(channel.id, anchor)
                                                        activePinMenuConversationId = channel.id
                                                        activeMenuSection = RaftHomeSortSection.Channels
                                                        pinMenuAnchor = anchor
                                                    }) else null,
                                                    selectionChecked = if (selectionMode) (channel.id in activeMultiSelection.keys) else null,
                                                    selectionRowKey = channel.id,
                                                    modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                                )
                                            }
                                        }
                                        if (channelsExpanded && loadingSkeletonRowsShown) {
                                            items(HomeLoadingChannelSkeletonRows, key = { index -> "channel-skeleton-$index" }) {
                                                HomeSidebarSkeletonRow(modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding))
                                            }
                                        }
                                        if (channelsExpanded && !(displayedChannels.isEmpty() && !showChannelsEmptyHint && !loadingSkeletonRowsShown)) item(key = "channels-list-bottom:$currentServerId") { HomeSidebarListEdge(HomeSidebarListEdgeInset) }
                                    }

                                    RaftHomeSidebarSection.DirectMessages -> {
                                        item {
                                            HomeSidebarSectionHeader(
                                                title = labels.directMessages,
                                                count = directMessageSectionRows.size,
                                                expanded = directMessagesExpanded,
                                                onExpandedChange = {
                                                    if (sidebarInteractionsEnabled) {
                                                        RaftProductEvents.sidebarActionSelected(
                                                            if (it) RaftSidebarAction.ExpandSection else RaftSidebarAction.CollapseSection,
                                                            RaftSidebarActionSurface.SectionHeader,
                                                        )
                                                        sectionCollapse.setCollapsed(RaftHomeSectionCollapseKey.DirectMessages, !it)
                                                    }
                                                },
                                                longPressIdentity = "$currentServerId:system:dms",
                                                menuOpen = activeSystemSectionMenu == RaftHomeSortSection.DirectMessages,
                                                sortMenuOpen = activeSortMenu == RaftHomeSortSection.DirectMessages,
                                                attention = directMessageSectionHasUnread,
                                                sortLabel = "${labels.sortChannels} ${labels.directMessages}",
                                                onSortClick = { anchor ->
                                                    if (sidebarInteractionsEnabled) {
                                                        val opening = activeSortMenu != RaftHomeSortSection.DirectMessages
                                                        if (opening) {
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenSort,
                                                                RaftSidebarActionSurface.SectionHeader,
                                                            )
                                                        }
                                                        activeSortMenu = if (opening) RaftHomeSortSection.DirectMessages else null
                                                        sortMenuAnchor = anchor
                                                    }
                                                },
                                                onLongPress =
                                                    if (sidebarInteractionsEnabled) {
                                                        { anchor ->
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenMenu,
                                                                RaftSidebarActionSurface.SectionMenu,
                                                            )
                                                            activeSystemSectionMenu = RaftHomeSortSection.DirectMessages
                                                            systemSectionMenuAnchor = anchor
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                selectionMode = selectionMode,
                                                sectionSelection =
                                                    if (selectionMode && dmSelectableKeys.isNotEmpty()) {
                                                        homeSidebarSectionSelection(activeMultiSelection.keys, dmSelectableKeys)
                                                    } else {
                                                        null
                                                    },
                                                selectedCountInSection =
                                                    if (selectionMode) dmSelectableKeys.count { it in activeMultiSelection.keys } else 0,
                                                sectionSelectionTag = HomeSidebarSelectionTags.sectionCheckbox("system:dms"),
                                                onToggleSectionSelection = {
                                                    multiSelection = activeMultiSelection.toggleSection(dmSelectableKeys)
                                                },
                                                modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                            )
                                        }
                                        if (directMessagesExpanded) item(key = "dms-list-top:$currentServerId") { HomeSidebarListEdge(if (directMessageSectionRows.isEmpty() && showLoadingSkeletons && !loadingSkeletonRowsShown) HomeSidebarEmptyListHeight else HomeSidebarListEdgeInset) }
                                        if (directMessagesExpanded && directMessageSectionRows.isEmpty() && !showLoadingSkeletons) {
                                            item(key = "dms-empty:$currentServerId") {
                                                HomeSidebarSectionEmptyHint(labels.sectionEmpty, Modifier.padding(horizontal = HomeListRowHorizontalPadding))
                                            }
                                        }
                                        if (directMessagesExpanded) {
                                            items(directMessageSectionRows.size, key = { index -> directMessageLazyKeys[index] }) { index ->
                                                val dm = directMessageSectionRows[index]
                                                val dmSelected = dm.matchesSidebarSelection(sidebarSelection.conversationId)
                                                if (dm.agentLounge != null) {
                                                    // Agent Lounge v0: the Lounge's own row, its menu a DM row's.
                                                    HomeSidebarAgentLoungeRow(
                                                        lounge = dm,
                                                        interactionIdentity = homeSidebarInteractionIdentity("lounge", dm.id),
                                                        cacheServerId = currentServerId,
                                                        memberAvatarResolver = memberAvatarResolver,
                                                        selected = !selectionMode && dmSelected,
                                                        menuOpen = activePinMenuConversationId == dm.id && activeMenuSection == RaftHomeSortSection.DirectMessages,
                                                        onClick =
                                                            if (sidebarInteractionsEnabled) {
                                                                if (selectionMode) ({ toggleRowSelection(dm.id) }) else ({ onChannelClickWithDismiss(dm.id) })
                                                            } else {
                                                                null
                                                            },
                                                        onLongPress = if (sidebarInteractionsEnabled && !selectionMode) ({ anchor ->
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenMenu,
                                                                RaftSidebarActionSurface.RowMenu,
                                                                dm.sidebarRowKind(),
                                                            )
                                                            onChannelLongPressWithDismiss(dm.id, anchor)
                                                            activePinMenuConversationId = dm.id
                                                            activeMenuSection = RaftHomeSortSection.DirectMessages
                                                            pinMenuAnchor = anchor
                                                        }) else null,
                                                        selectionChecked = if (selectionMode) (dm.id in activeMultiSelection.keys) else null,
                                                        selectionRowKey = dm.id,
                                                        modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                                    )
                                                } else {
                                                HomeSidebarDirectMessageRow(
                                                    interactionIdentity = homeSidebarInteractionIdentity("dm", dm.id),
                                                    name = dm.name,
                                                    description = dm.description,
                                                    avatarLabel = dm.avatarLabel,
                                                    peerType = dm.peerType,
                                                    memberId = dm.presenceMemberId,
                                                    cacheServerId = currentServerId,
                                                    agentStatusResolver = agentStatusResolver,
                                                    memberAvatarResolver = memberAvatarResolver,
                                                    modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding),
                                                    hasDraft = dm.hasDraft,
                                                    muted = dm.activityMuted,
                                                    unreadCount = dm.unreadCount,
                                                    dmSideUnread = dm.dmSideUnread,
                                                    loungeSideUnread = dm.loungeSideUnread,
                                                    markedUnread = dm.markedUnread,
                                                    mentioned = dm.mentioned,
                                                    selected = !selectionMode && dmSelected,
                                                    menuOpen = activePinMenuConversationId == dm.id && activeMenuSection == RaftHomeSortSection.DirectMessages,
                                                    onClick =
                                                        if (sidebarInteractionsEnabled) {
                                                            if (selectionMode) ({ toggleRowSelection(dm.id) }) else ({ onChannelClickWithDismiss(dm.id) })
                                                        } else {
                                                            null
                                                        },
                                                    onLongPress = if (sidebarInteractionsEnabled && !selectionMode) ({ anchor ->
                                                        RaftProductEvents.sidebarActionSelected(
                                                            RaftSidebarAction.OpenMenu,
                                                            RaftSidebarActionSurface.RowMenu,
                                                            dm.sidebarRowKind(),
                                                        )
                                                        onChannelLongPressWithDismiss(dm.id, anchor)
                                                        activePinMenuConversationId = dm.id
                                                        activeMenuSection = RaftHomeSortSection.DirectMessages
                                                        pinMenuAnchor = anchor
                                                    }) else null,
                                                    selectionChecked = if (selectionMode) (dm.id in activeMultiSelection.keys) else null,
                                                    selectionRowKey = dm.id,
                                                )
                                                }
                                            }
                                        }
                                        if (directMessagesExpanded && loadingSkeletonRowsShown) {
                                            items(HomeLoadingDirectMessageSkeletonRows, key = { index -> "dm-skeleton-$index" }) {
                                                HomeSidebarSkeletonRow(modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding))
                                            }
                                        }
                                        if (directMessagesExpanded && !(directMessageSectionRows.isEmpty() && showLoadingSkeletons && !loadingSkeletonRowsShown)) item(key = "dms-list-bottom:$currentServerId") { HomeSidebarListEdge(HomeSidebarListEdgeInset) }
                                    }

                                    // task #512 + slock#18661: custom sections with emoji + name
                                    // header, trailing `+` menu (phone bottom sheet / desktop
                                    // popover; direct Add conversations when user cannot create
                                    // channels), context menu, and clickable empty Add conversations
                                    // line.
                                    is RaftHomeSidebarSection.Custom -> {
                                        val sectionRows = sidebarSection.rows
                                        val customSection = sectionRows.section
                                        val customSectionExpanded = customSection.id !in collapsedCustomSectionIds
                                        val customSectionKeys = sectionRows.items.map { it.id }
                                        val customSectionCanCreate = canCreateChannel && onCreateChannelInSection != null
                                        item(key = "custom-section-header:$currentServerId:${customSection.id}") {
                                            val windowWidthPx = LocalWindowInfo.current.containerSize.width
                                            val wideAddMenu =
                                                if (windowWidthPx > 0) {
                                                    raftDialogSheetCentered(with(LocalDensity.current) { windowWidthPx.toDp() })
                                                } else {
                                                    RaftTheme.scale == RaftScale.Wide
                                                }
                                            val customSectionAddLabel =
                                                stringResource(Res.string.home_section_add_to_section_aria, customSection.name)
                                            HomeSidebarSectionHeader(
                                                title = customSection.name,
                                                emoji = customSection.emoji?.takeIf { it.isNotBlank() },
                                                count = sectionRows.items.size,
                                                expanded = customSectionExpanded,
                                                onExpandedChange = { expanded ->
                                                    if (sidebarInteractionsEnabled) {
                                                        RaftProductEvents.sidebarActionSelected(
                                                            if (expanded) RaftSidebarAction.ExpandSection else RaftSidebarAction.CollapseSection,
                                                            RaftSidebarActionSurface.SectionHeader,
                                                        )
                                                        sectionCollapse.setCollapsed(
                                                            RaftHomeSectionCollapseKey.custom(customSection.id),
                                                            !expanded,
                                                        )
                                                    }
                                                },
                                                longPressIdentity = "$currentServerId:${customSection.id}",
                                                menuOpen = activeSectionMenuId == customSection.id,
                                                addMenuOpen =
                                                    activeCustomSectionAddMenuId == customSection.id ||
                                                        activeCustomSectionAddSheetId == customSection.id,
                                                attention = sectionRows.items.any { it.homeConversationBadgeProjection().hasUnread },
                                                addLabel = customSectionAddLabel,
                                                addAnchorIdentity = "custom-add:$currentServerId:${customSection.id}",
                                                onAddClick =
                                                    when {
                                                        !customSectionCanCreate -> {
                                                            {
                                                                if (sidebarInteractionsEnabled) {
                                                                    activeCustomSectionAddMenuId = null
                                                                    activeCustomSectionAddSheetId = null
                                                                    sectionAddDialogSectionId = customSection.id
                                                                }
                                                            }
                                                        }
                                                        !wideAddMenu -> {
                                                            {
                                                                if (sidebarInteractionsEnabled) {
                                                                    activeCustomSectionAddMenuId = null
                                                                    activeCustomSectionAddSheetId = customSection.id
                                                                }
                                                            }
                                                        }
                                                        else -> null
                                                    },
                                                onAddAnchorClick =
                                                    if (customSectionCanCreate && wideAddMenu) {
                                                        { anchor ->
                                                            if (sidebarInteractionsEnabled) {
                                                                activeCustomSectionAddSheetId = null
                                                                val opening = activeCustomSectionAddMenuId != customSection.id
                                                                activeCustomSectionAddMenuId = if (opening) customSection.id else null
                                                                customSectionAddMenuAnchor = anchor
                                                            }
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                addEnabled = sidebarInteractionsEnabled,
                                                onLongPress =
                                                    if (sidebarInteractionsEnabled) {
                                                        { anchor ->
                                                            RaftProductEvents.sidebarActionSelected(
                                                                RaftSidebarAction.OpenMenu,
                                                                RaftSidebarActionSurface.SectionMenu,
                                                            )
                                                            activeSectionMenuId = customSection.id
                                                            sectionMenuAnchor = anchor
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                selectionMode = selectionMode,
                                                sectionSelection =
                                                    if (selectionMode && customSectionKeys.isNotEmpty()) {
                                                        homeSidebarSectionSelection(activeMultiSelection.keys, customSectionKeys)
                                                    } else {
                                                        null
                                                    },
                                                selectedCountInSection =
                                                    if (selectionMode) customSectionKeys.count { it in activeMultiSelection.keys } else 0,
                                                sectionSelectionTag = HomeSidebarSelectionTags.sectionCheckbox(customSection.id),
                                                onToggleSectionSelection = {
                                                    multiSelection = activeMultiSelection.toggleSection(customSectionKeys)
                                                },
                                                modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                            )
                                        }
                                        if (customSectionExpanded) item(key = "custom-section-list-top:$currentServerId:${customSection.id}") { HomeSidebarListEdge(HomeSidebarListEdgeInset) }
                                        if (customSectionExpanded && sectionRows.items.isEmpty()) {
                                            item(key = "custom-section-empty:$currentServerId:${customSection.id}") {
                                                HomeSidebarCustomSectionEmptyLine(
                                                    label = labels.addConversationsMenu,
                                                    enabled = sidebarInteractionsEnabled && !selectionMode,
                                                    onClick = { sectionAddDialogSectionId = customSection.id },
                                                    modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding),
                                                )
                                            }
                                        }
                                        if (customSectionExpanded) {
                                            items(
                                                sectionRows.items.size,
                                                key = { index -> "custom:$currentServerId:${customSection.id}:${sectionRows.items[index].id}" }
                                            ) { index ->
                                                val item = sectionRows.items[index]
                                                val customRowKey = "custom:${customSection.id}:${item.id}"
                                                val customSelected = item.matchesSidebarSelection(sidebarSelection.conversationId)
                                                val customMenuOpen = activePinMenuConversationId == item.id && activeMenuSection == null
                                                val customLongPress: (RaftPopoverAnchor) -> Unit = { anchor ->
                                                    RaftProductEvents.sidebarActionSelected(
                                                        RaftSidebarAction.OpenMenu,
                                                        RaftSidebarActionSurface.RowMenu,
                                                        item.sidebarRowKind(),
                                                    )
                                                    onChannelLongPressWithDismiss(item.id, anchor)
                                                    activePinMenuConversationId = item.id
                                                    activeMenuSection = null
                                                    pinMenuAnchor = anchor
                                                }
                                                if (item.isDirectMessageConversation()) {
                                                    HomeSidebarDirectMessageRow(
                                                        interactionIdentity = homeSidebarInteractionIdentity("custom", customRowKey),
                                                        name = item.name,
                                                        description = item.description,
                                                        avatarLabel = item.avatarLabel,
                                                        peerType = item.peerType,
                                                        memberId = item.presenceMemberId,
                                                        cacheServerId = currentServerId,
                                                        agentStatusResolver = agentStatusResolver,
                                                        memberAvatarResolver = memberAvatarResolver,
                                                        modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding),
                                                        hasDraft = item.hasDraft,
                                                        muted = item.activityMuted,
                                                        unreadCount = item.unreadCount,
                                                        dmSideUnread = item.dmSideUnread,
                                                        loungeSideUnread = item.loungeSideUnread,
                                                        markedUnread = item.markedUnread,
                                                        mentioned = item.mentioned,
                                                        selected = !selectionMode && customSelected,
                                                        menuOpen = customMenuOpen,
                                                        onClick =
                                                            if (sidebarInteractionsEnabled) {
                                                                if (selectionMode) ({ toggleRowSelection(item.id) }) else ({ onChannelClickWithDismiss(item.id) })
                                                            } else {
                                                                null
                                                            },
                                                        onLongPress = if (sidebarInteractionsEnabled && !selectionMode) customLongPress else null,
                                                        selectionChecked = if (selectionMode) (item.id in activeMultiSelection.keys) else null,
                                                        selectionRowKey = item.id,
                                                    )
                                                } else {
                                                    HomeSidebarChannelRow(
                                                        name = item.name,
                                                        symbol = item.homeChannelSymbol(currentHomeHeaderServer.publicPageLive),
                                                        joined = item.joined,
                                                        hasDraft = item.hasDraft,
                                                        muted = item.activityMuted,
                                                        bridgeProvider = item.bridgeProvider,
                                                        bridgeSyncProblem = item.bridgeSyncProblem,
                                                        bridgeSyncReason = item.bridgeSyncReason,
                                                        unreadCount = item.unreadCount,
                                                        markedUnread = item.markedUnread,
                                                        hasNew = item.hasNew,
                                                        mentioned = item.mentioned,
                                                        followedThreadUnreadCount = item.followedThreadUnreadCount,
                                                        interactionIdentity = homeSidebarInteractionIdentity("custom", customRowKey),
                                                        selected = !selectionMode && customSelected,
                                                        menuOpen = customMenuOpen,
                                                        onClick =
                                                            if (sidebarInteractionsEnabled) {
                                                                if (selectionMode) ({ toggleRowSelection(item.id) }) else ({ onChannelClickWithDismiss(item.id) })
                                                            } else {
                                                                null
                                                            },
                                                        onLongPress = if (sidebarInteractionsEnabled && !selectionMode) customLongPress else null,
                                                        selectionChecked = if (selectionMode) (item.id in activeMultiSelection.keys) else null,
                                                        selectionRowKey = item.id,
                                                        modifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
                                                    )
                                                }
                                            }
                                        }
                                        if (customSectionExpanded) item(key = "custom-section-list-bottom:$currentServerId:${customSection.id}") { HomeSidebarListEdge(HomeSidebarListEdgeInset) }
                                    }
                                }
                            }
                            item { Spacer(Modifier.height(effectiveBottomContentPadding)) }
                        }
                        }
                }
            }
            }
            ServerSwitcherAvatarPrewarmSurface(servers)
            if (serverSwitcherExpanded) {
                if (serverDrawerEnabled) {
                    // The opt-in drawer owns the full screen so its scrim and native
                    // dispatch barrier also cover the shell bottom surface.
                    // The iOS system tab bar is drawn above the page: hide it under the drawer.
                    RaftNativeTabBarCover()
                    RaftFloatingOverlayHost(
                        onDismiss = onServerSwitcherDismiss,
                        dismissActivationDelayMillis = RaftFloatingOverlayClickTriggeredDismissDelayMillis
                    ) { _ ->
                        HomeServerDrawerPanel(
                            sections =
                                serverDrawerSections.ifEmpty {
                                    servers.map { server ->
                                        RaftHomeServerDrawerSection(
                                            server = server,
                                            expanded = server.id == currentServerId,
                                            status =
                                                if (server.id == currentServerId) {
                                                    HomeServerDrawerLoadStatus.Loaded
                                                } else {
                                                    HomeServerDrawerLoadStatus.Unloaded
                                                },
                                            channels = if (server.id == currentServerId) channels else emptyList(),
                                            directMessages = if (server.id == currentServerId) directMessages else emptyList(),
                                            channelOrder = if (server.id == currentServerId) channelOrder else emptyList(),
                                            channelSortMode = if (server.id == currentServerId) channelSortMode else "manual",
                                            dmOrder = if (server.id == currentServerId) dmOrder else emptyList(),
                                            dmSortMode = if (server.id == currentServerId) dmSortMode else "manual",
                                            pinnedChannelIds = if (server.id == currentServerId) pinnedChannelIds else emptyList(),
                                            pinnedAgentIds = if (server.id == currentServerId) pinnedAgentIds else emptyList(),
                                            pinnedOrder = if (server.id == currentServerId) pinnedOrder else emptyList(),
                                            pinnedItems = if (server.id == currentServerId) pinnedItems else emptyList(),
                                            pinnedSortMode = if (server.id == currentServerId) pinnedSortMode else "manual",
                                            hiddenDmIds = if (server.id == currentServerId) hiddenDmIds else emptyList()
                                        )
                                    }
                                },
                            labels = labels,
                            onDismiss = onServerSwitcherDismiss,
                            onServerClick = onServerSelected,
                            onSectionToggle = onServerDrawerSectionToggle,
                            onRetry = onServerDrawerRetry,
                            onCreateServerClick = onCreateServerClick,
                            onInviteHumanClick = onInviteHumanClick
                        )
                    }
                } else {
                    val nativeServerSwitcher =
                        LocalRaftNativeServerSwitcherBridge.current.takeUnless { serverSwitcherInTopBar }
                    if (nativeServerSwitcher != null) {
                        // iOS 26+ (#proj-mobile:#369): render the Home server switcher as a real
                        // native UIKit Liquid Glass (`UIGlassEffect`) popover anchored in-place to
                        // the top-left server capsule above the Compose Metal canvas.
                        RaftNativeServerSwitcherPublisher(
                            bridge = nativeServerSwitcher,
                            servers = servers,
                            currentServerId = currentServerId,
                            pendingServerId = pendingServerId,
                            prefersChineseCommunity = prefersChineseCommunity,
                            labels = labels,
                            anchorTopPt =
                                homeServerSwitcherEffectiveTopOffset(
                                    nativeHomeHead = nativeHomeHead,
                                    nativeBarBottom = nativeHomeBarBottom,
                                    topSafeArea = overlayTopSafeArea,
                                    topInsetOverlap = homeHeadTopOverlap,
                                    headerHeight = homeHeadHeight,
                                ).value.toDouble(),
                            anchorStartPt = HomeServerSwitcherMenuInset.value.toDouble(),
                            onServerSelected = onServerSelected,
                            onServerOrderChange = onServerOrderChange,
                            onCreateServerClick = onCreateServerClick,
                            onInviteHumanClick = onInviteHumanClick,
                            onDismiss = onServerSwitcherDismiss,
                        )
                    } else {
                        // Preserve the legacy popover boundary when the opt-in is disabled:
                        // the shell bottom inset/tab surface remains outside the dismiss host.
                        RaftFloatingOverlayHost(
                            onDismiss = onServerSwitcherDismiss,
                            modifier = Modifier.padding(bottom = bottomContentPadding),
                            dismissActivationDelayMillis = RaftFloatingOverlayClickTriggeredDismissDelayMillis
                        ) { _ ->
                            ServerSwitcherPanel(
                                servers = servers,
                                currentServerId = currentServerId,
                                pendingServerId = pendingServerId,
                                prefersChineseCommunity = prefersChineseCommunity,
                                labels = labels,
                                onServerSelected = onServerSelected,
                                onServerOrderChange = onServerOrderChange,
                                onCreateServerClick = onCreateServerClick,
                                onInviteHumanClick = onInviteHumanClick,
                                modifier =
                                    Modifier
                                        .padding(
                                            top =
                                                homeServerSwitcherEffectiveTopOffset(
                                                    nativeHomeHead = nativeHomeHead,
                                                    nativeBarBottom = nativeHomeBarBottom,
                                                    topSafeArea = overlayTopSafeArea,
                                                    topInsetOverlap = homeHeadTopOverlap,
                                                    headerHeight = homeHeadHeight,
                                                ),
                                            start = HomeServerSwitcherMenuInset,
                                            end = HomeServerSwitcherMenuInset
                                        )
                                        .raftTapSink()
                            )
                        }
                    }
                }
            }
            // Wide layout: the shell draws the popover under the top bar's bell.
            if (notificationCenterExpanded && topBarBell == null) {
                RaftFloatingOverlayHost(
                    onDismiss = { notificationCenterExpanded = false },
                    modifier = Modifier.padding(bottom = bottomContentPadding),
                    dismissActivationDelayMillis = RaftFloatingOverlayClickTriggeredDismissDelayMillis
                ) { _ ->
                    Box(Modifier.fillMaxSize()) {
                        HomeNotificationPopover(
                            visibleNotifications,
                            onNotificationView,
                            onNotificationDismiss,
                            if (bellInColumn) {
                                // Beside the column's bell, toward the content: its bottom edge level
                                // with the bell's, 8dp from the column (MobileNav's vertical tab bar
                                // popover; page-structure "Frame insets").
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(bottom = homeSideColumnBellPopoverBottomOffset(sideColumnPosture))
                                    .homeNotificationPopoverPhoneWidth()
                                    .raftFloatingContentClickTarget()
                            } else {
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(
                                        top =
                                            homeNotificationEffectiveTopOffset(
                                                nativeHomeHead = nativeHomeHead,
                                                nativeBarBottom = nativeHomeBarBottom,
                                                topSafeArea = overlayTopSafeArea,
                                                headerHeight = homeHeadHeight,
                                            )
                                    )
                                    .homeNotificationPopoverPhoneWidth()
                                    .raftFloatingContentClickTarget()
                            },
                            minWidth = 0.dp,
                            maxWidth = HomeNotificationPopoverPhoneMaxWidth
                        )
                    }
                }
            }
            activeSortMenu?.let { section ->
                val resolvedSortAnchor = sortMenuAnchor ?: return@let
                RaftBaseMenuOverlay(
                    anchor = resolvedSortAnchor,
                    items = raftHomeSortMenuItems(labels),
                    selectedId = systemSectionSortMode(section).wireValue,
                    onDismiss = { activeSortMenu = null },
                    onSelect = { selected ->
                        val mode = RaftSidebarSortMode.fromWireValue(selected)
                        RaftProductEvents.sidebarActionSelected(
                            homeSortModeSidebarAction(mode),
                            RaftSidebarActionSurface.SectionHeader,
                        )
                        selectSystemSectionSortMode(section, mode)
                        activeSortMenu = null
                    }
                )
            }
            activeSystemSectionMenu?.let { section ->
                val resolvedAnchor = systemSectionMenuAnchor ?: return@let
                val sectionHasSelectableRows =
                    when (section) {
                        RaftHomeSortSection.Pinned -> pinnedSelectableKeys.isNotEmpty()
                        RaftHomeSortSection.JointChannels -> jointSelectableKeys.isNotEmpty()
                        RaftHomeSortSection.Channels -> channelSelectableKeys.isNotEmpty()
                        RaftHomeSortSection.DirectMessages -> dmSelectableKeys.isNotEmpty()
                    }
                RaftBaseMenuOverlay(
                    anchor = resolvedAnchor,
                    items =
                        raftHomeSectionMenuItems(
                            labels = labels,
                            sortMode = systemSectionSortMode(section),
                            hideEmptySections = hideEmptySections,
                            custom = false,
                            canCreateChannel = section == RaftHomeSortSection.Channels && canCreateChannel,
                            canCreateExternalChannel = section == RaftHomeSortSection.JointChannels && onCreateJointChannelClick != null,
                            showJoinedChannelsOnlyOption = section == RaftHomeSortSection.Channels,
                            joinedChannelsOnly = joinedChannelsOnly,
                            showSelectConversations = sectionHasSelectableRows,
                        ),
                    selectedId = "",
                    onDismiss = { activeSystemSectionMenu = null },
                    onSelect = { actionId ->
                        homeSectionMenuSidebarAction(actionId, hideEmptySections, joinedChannelsOnly)?.let { action ->
                            RaftProductEvents.sidebarActionSelected(action, RaftSidebarActionSurface.SectionMenu)
                        }
                        when {
                            actionId.startsWith("sort:") ->
                                selectSystemSectionSortMode(section, RaftSidebarSortMode.fromWireValue(actionId.removePrefix("sort:")))
                            actionId == "toggle-joined-only" -> onJoinedChannelsOnlyChange(!joinedChannelsOnly)
                            actionId == "toggle-hide-empty" -> onHideEmptySectionsChange(!hideEmptySections)
                            actionId == "select-conversations" ->
                                multiSelection = startHomeSidebarSelection(currentServerId)
                            actionId == "create" ->
                                sectionDialogTarget =
                                    RaftHomeSectionDialogTarget.Create(insertBeforeSectionId = section.sidebarSectionOrderId())
                            actionId == "create-channel" -> onCreateChannelClick()
                            actionId == "create-external-channel" -> onCreateJointChannelClick?.invoke()
                        }
                        activeSystemSectionMenu = null
                    }
                )
            }
            val activeConversationId = activePinMenuConversationId
            val activeConversation =
                activeConversationId?.let { id ->
                    channels.firstOrNull { it.id == id }
                        ?: directMessages.firstOrNull { it.id == id }
                        ?: agentLounges.firstOrNull { it.id == id }
                }
            val activeIsDirectMessage = activeConversation?.isDirectMessageConversation() == true
            val activeIsJoint = activeConversation?.homeChannelKind() == JointChannelKindWireValue
            val activeArchiveAuthorityChannelId =
                activeConversation
                    ?.takeIf {
                        !activeIsDirectMessage &&
                            !activeIsJoint &&
                            it.agentLounge == null &&
                            it.name != "all" &&
                            !it.archived
                    }
                    ?.id
            val activeChannelAuthority =
                activeArchiveAuthorityChannelId?.let { id -> callbacks.channelAuthorityResolver?.invoke(id) }
            LaunchedEffect(activeArchiveAuthorityChannelId, activeChannelAuthority) {
                if (
                    activeArchiveAuthorityChannelId != null &&
                    activeChannelAuthority is build.raft.app.model.ChannelViewerAuthorityView.Loading
                ) {
                    callbacks.onRequestChannelAuthority?.invoke(activeArchiveAuthorityChannelId)
                }
            }
            val activeCanArchive =
                activeArchiveAuthorityChannelId != null &&
                    if (activeChannelAuthority != null) {
                        build.raft.app.data.authorityAllows(activeChannelAuthority) { it.archiveChannels }
                    } else {
                        canArchiveChannels
                    }
            val activeCanLeave =
                activeConversation != null &&
                    homeConversationCanLeave(
                        joined = activeConversation.joined,
                        archived = activeConversation.archived,
                        isDirectMessage = activeIsDirectMessage,
                        name = activeConversation.name
                    )
            val pinTargetIsPinned = activeConversationId != null && activeConversationId in pinnedIdSet
            val sortableFromMenu =
                when (activeMenuSection) {
                    RaftHomeSortSection.Pinned -> pinnedItemsForSort.size > 1
                    RaftHomeSortSection.Channels -> sortableDisplayedChannels.size > 1
                    RaftHomeSortSection.JointChannels -> displayedJointChannels.size > 1
                    RaftHomeSortSection.DirectMessages -> displayedDirectMessages.size > 1
                    null -> false
                }
            val activeNotificationTarget =
                // A Lounge's menu keeps plain Mute (web: no Notifications row for a Lounge).
                activeConversation?.takeIf { it.agentLounge == null }?.let { homeNotificationLevelTarget(currentServerId, it) }.whenLevelsSupported()
            val activeNotificationLevelLabel = rememberRaftNotificationLevelMenuLabel(activeNotificationTarget)
            val activeNotificationLevelIcon = rememberRaftNotificationLevelIcon(activeNotificationTarget)
            val pinMenuItems = activeConversation?.let { conversation ->
                if (conversation.agentLounge != null) {
                    // Agent Lounge (#proj-chat:#44): Mark All as Read when unread, Unmute only if already muted, Pin, Close.
                    return@let raftHomeAgentLoungeMenuItems(
                        lounge = conversation,
                        labels = labels,
                        pinned = pinTargetIsPinned,
                        markAllReadEnabled = onMarkConversationReadAll != null,
                    )
                }
                raftHomeConversationMenuItems(
                    conversation = conversation,
                    labels = labels,
                    pinTargetIsPinned = pinTargetIsPinned,
                    sortableFromMenu = sortableFromMenu && sortOverlaySection == null,
                    activeIsDirectMessage = activeIsDirectMessage,
                    activeCanArchive = activeCanArchive,
                    activeCanLeave = activeCanLeave,
                    markAllReadEnabled = onMarkConversationReadAll != null,
                    notificationLevelLabel = activeNotificationTarget?.let { activeNotificationLevelLabel },
                    notificationLevelIcon = activeNotificationLevelIcon
                )
            }
            if (activeConversationId != null && pinMenuItems != null) {
                val resolvedPinAnchor = pinMenuAnchor
                if (resolvedPinAnchor != null) {
                RaftBaseMenuOverlay(
                    anchor = resolvedPinAnchor,
                    items = pinMenuItems,
                    selectedId = "",
                    onDismiss = {
                        activePinMenuConversationId = null
                        onPinMenuDismiss()
                    },
                    onSelect = { actionId ->
                        homeConversationMenuSidebarAction(actionId, pinTargetIsPinned)?.let { action ->
                            RaftProductEvents.sidebarActionSelected(
                                action,
                                RaftSidebarActionSurface.RowMenu,
                                activeConversation.sidebarRowKind(),
                            )
                        }
                        when (actionId) {
                            "mark-read" -> onReadToggle(activeConversationId, false)
                            "mark-unread" -> onReadToggle(activeConversationId, true)
                            "mark-all-read" -> onMarkConversationReadAll?.invoke(activeConversationId)
                            "mute-channel" -> onChannelActivityMuteToggle(activeConversationId, true)
                            "unmute-channel" -> onChannelActivityMuteToggle(activeConversationId, false)
                            "toggle-pin" -> onPinToggle(activeConversationId)
                            "close-dm" -> onCloseDirectMessage(activeConversationId)
                            "archive-channel" -> onArchiveChannel(activeConversationId)
                            "leave-channel" -> onLeaveChannel(activeConversationId)
                            "copy-channel-name" ->
                                onCopyChannelName(activeConversation.name, labels.channelNameCopied)
                            // task #512: opens the move-to-section submenu on the
                            // same anchor (pinMenuAnchor survives menu close).
                            "move-to-section" -> moveToSectionConversationId = activeConversationId
                            "notification-level" -> notificationLevelConversationId = activeConversationId
                            "sort-channels" -> {
                                sortOverlaySection = activeMenuSection
                            }
                        }
                        activePinMenuConversationId = null
                    }
                )
                }
            }
            val notificationLevelConversation =
                notificationLevelConversationId?.let { id ->
                    channels.firstOrNull { it.id == id } ?: directMessages.firstOrNull { it.id == id }
                }
            notificationLevelConversation?.let { homeNotificationLevelTarget(currentServerId, it) }?.let { target ->
                RaftNotificationLevelDialog(
                    target = target,
                    onDismiss = { notificationLevelConversationId = null },
                    // Mute is the picker's third choice; it sets the same mute as Activity's Mute.
                    onSetMuted = { muted -> onChannelActivityMuteToggle(target.id, muted) },
                    onChoiceApplied = { choice ->
                        homeNotificationChoiceSidebarAction(choice)?.let { action ->
                            RaftProductEvents.sidebarActionSelected(
                                action,
                                RaftSidebarActionSurface.RowMenu,
                                notificationLevelConversation.sidebarRowKind(),
                            )
                        }
                    },
                )
            }
            if (activePinnedMemberMenuKey != null) {
                val resolvedPinAnchor = pinMenuAnchor
                if (resolvedPinAnchor != null) {
                val activePinnedMember =
                    displayedPinned.firstOrNull { it.key == activePinnedMemberMenuKey }?.member
                RaftBaseMenuOverlay(
                    anchor = resolvedPinAnchor,
                    items = raftHomePinnedMemberMenuItems(labels),
                    selectedId = "",
                    onDismiss = {
                        activePinnedMemberMenuKey = null
                        onPinMenuDismiss()
                    },
                    onSelect = { actionId ->
                        if (actionId == "sort-channels") {
                            activePinnedMember?.let { member ->
                                RaftProductEvents.sidebarActionSelected(
                                    RaftSidebarAction.OpenReorder,
                                    RaftSidebarActionSurface.RowMenu,
                                    member.sidebarRowKind(),
                                )
                            }
                            sortOverlaySection = RaftHomeSortSection.Pinned
                        }
                        activePinnedMemberMenuKey = null
                    }
                )
                }
            }
            // task #512: custom-section overlays — the header context menu, the
            // move-to-section submenu, the create/rename dialog and the delete
            // confirmation.
            val activeSectionMenuSection =
                activeSectionMenuId?.let { id -> customSections.firstOrNull { it.id == id } }
            if (activeSectionMenuSection != null) {
                val resolvedSectionAnchor = sectionMenuAnchor
                if (resolvedSectionAnchor != null) {
                    val customSectionHasRows =
                        displayedCustomSections
                            .firstOrNull { it.section.id == activeSectionMenuSection.id }
                            ?.items
                            ?.isNotEmpty() == true
                    RaftBaseMenuOverlay(
                        anchor = resolvedSectionAnchor,
                        items =
                            raftHomeSectionMenuItems(
                                labels = labels,
                                sortMode = RaftSidebarSortMode.fromWireValue(activeSectionMenuSection.sortMode),
                                hideEmptySections = hideEmptySections,
                                custom = true,
                                canCreateChannel = canCreateChannel && onCreateChannelInSection != null,
                                showSelectConversations = customSectionHasRows,
                            ),
                        selectedId = "",
                        onDismiss = { activeSectionMenuId = null },
                        onSelect = { actionId ->
                            homeSectionMenuSidebarAction(actionId, hideEmptySections)?.let { action ->
                                RaftProductEvents.sidebarActionSelected(action, RaftSidebarActionSurface.SectionMenu)
                            }
                            val sectionId = activeSectionMenuSection.id
                            when {
                                actionId == "add-conversations" ->
                                    sectionAddDialogSectionId = sectionId
                                actionId == "create-channel" ->
                                    onCreateChannelInSection?.invoke(sectionId)
                                actionId.startsWith("sort:") ->
                                    onSidebarSectionSortModeChange(
                                        sectionId,
                                        RaftSidebarSortMode.fromWireValue(actionId.removePrefix("sort:"))
                                    )
                                actionId == "toggle-hide-empty" -> onHideEmptySectionsChange(!hideEmptySections)
                                actionId == "select-conversations" ->
                                    multiSelection = startHomeSidebarSelection(currentServerId)
                                actionId == "rename" ->
                                    sectionDialogTarget = RaftHomeSectionDialogTarget.Edit(sectionId)
                                actionId == "create" ->
                                    sectionDialogTarget = RaftHomeSectionDialogTarget.Create(insertBeforeSectionId = sectionId)
                                actionId == "delete" -> sectionDeleteConfirmId = sectionId
                            }
                            activeSectionMenuId = null
                        }
                    )
                }
            }
            val moveToSectionTarget = moveToSectionConversationId
            if (moveToSectionTarget != null) {
                val resolvedMoveAnchor = pinMenuAnchor
                if (resolvedMoveAnchor != null) {
                    val moveTargetDm = directMessages.firstOrNull { it.id == moveToSectionTarget }
                    val moveTargetIsPinned = moveToSectionTarget in pinnedIdSet
                    val moveTargetCurrentSectionId =
                        resolveSidebarPlacementSectionId(
                            placements = sectionPlacements,
                            peerType = moveTargetDm?.peerType,
                            presenceMemberId = moveTargetDm?.presenceMemberId,
                            conversationId = moveToSectionTarget,
                            validSectionIds = customSections.mapTo(HashSet()) { it.id }
                        )
                    val moveTargetChannel = channels.firstOrNull { it.id == moveToSectionTarget }
                    val moveTargetConversation =
                        moveTargetDm ?: moveTargetChannel ?: agentLounges.firstOrNull { it.id == moveToSectionTarget }
                    val movePlacement =
                        ChannelSectionPlacement(
                            customSections = customSections,
                            pinned = moveTargetIsPinned,
                            placementSectionId = moveTargetCurrentSectionId,
                            joint = moveTargetDm == null && moveTargetChannel?.isHomeExternalSectionChannel() == true,
                            directMessage = moveTargetDm != null
                        )
                    RaftBaseMenuOverlay(
                        anchor = resolvedMoveAnchor,
                        items = raftHomeMoveToSectionMenuItems(movePlacement, labels, showSelectSeveral = true),
                        selectedId = "",
                        onDismiss = { moveToSectionConversationId = null },
                        onSelect = { actionId ->
                            homeMoveToSectionSidebarAction(actionId, movePlacement)?.let { action ->
                                moveTargetConversation?.let { conversation ->
                                    RaftProductEvents.sidebarActionSelected(
                                        action,
                                        RaftSidebarActionSurface.RowMenu,
                                        conversation.sidebarRowKind(),
                                    )
                                }
                            }
                            if (actionId == "select-several") {
                                multiSelection = startHomeSidebarSelection(currentServerId, key = moveToSectionTarget)
                            } else if (actionId == "create") {
                                // Web: New section goes before the section the row is shown in.
                                sectionDialogTarget =
                                    RaftHomeSectionDialogTarget.Create(
                                        moveConversationId = moveToSectionTarget,
                                        insertBeforeSectionId = movePlacement.currentSectionKey
                                    )
                            } else {
                                raftHomeMoveToSectionValue(actionId)
                                    ?.let { channelSectionMoves(movePlacement, it) }
                                    .orEmpty()
                                    .forEach { move ->
                                        when (move) {
                                            ChannelSectionMove.Pin,
                                            ChannelSectionMove.Unpin -> onPinToggle(moveToSectionTarget)
                                            ChannelSectionMove.ClearPlacement ->
                                                onMoveConversationToSection(moveToSectionTarget, null)
                                            is ChannelSectionMove.MoveTo ->
                                                onMoveConversationToSection(moveToSectionTarget, move.sectionId)
                                        }
                                    }
                            }
                            moveToSectionConversationId = null
                        }
                    )
                }
            }
            sectionDialogTarget?.let { target ->
                val editingSection =
                    (target as? RaftHomeSectionDialogTarget.Edit)
                        ?.let { edit -> customSections.firstOrNull { it.id == edit.sectionId } }
                if (target is RaftHomeSectionDialogTarget.Create || editingSection != null) {
                    RaftHomeSectionDialog(
                        title = if (editingSection != null) labels.editSectionTitle else labels.newSectionTitle,
                        submitLabel = if (editingSection != null) null else labels.createSection,
                        nameLabel = labels.sectionNameLabel,
                        namePlaceholder = labels.sectionNamePlaceholder,
                        initialName = editingSection?.name.orEmpty(),
                        initialEmoji = editingSection?.emoji.orEmpty(),
                        onDismiss = { sectionDialogTarget = null },
                        onSubmit = { name, emoji ->
                            if (editingSection != null) {
                                onSidebarSectionRename(editingSection.id, name, emoji)
                            } else if (target is RaftHomeSectionDialogTarget.Create) {
                                val createdSectionId =
                                    if (target.fromBulkSelection) {
                                        newSidebarSectionId()
                                    } else {
                                        null
                                    }
                                onSidebarSectionCreate(
                                    RaftHomeSectionCreateRequest(
                                        name = name,
                                        emoji = emoji,
                                        moveConversationId = target.moveConversationId,
                                        moveConversationIds = target.moveConversationIds,
                                        insertBeforeSectionId = target.insertBeforeSectionId,
                                        newSectionId = createdSectionId,
                                    )
                                )
                                if (target.fromBulkSelection) {
                                    val movedCount = target.moveConversationIds.size
                                    val skippedCount = target.bulkSkippedCount
                                    val sectionDisplayName =
                                        listOfNotNull(emoji?.trim()?.takeIf { it.isNotEmpty() }, name.trim())
                                            .joinToString(" ")
                                    val allSkipped = movedCount == 0 && skippedCount > 0
                                    val toastMessage =
                                        when {
                                            allSkipped ->
                                                Res.string.home_sidebar_selection_moved_all_skipped
                                                    .format(listOf(sectionDisplayName))
                                                    .resolve()
                                            movedCount == 1 && skippedCount > 0 ->
                                                Res.string.home_sidebar_selection_moved_one_skipped
                                                    .format(listOf(sectionDisplayName, skippedCount))
                                                    .resolve()
                                            movedCount == 1 ->
                                                Res.string.home_sidebar_selection_moved_one
                                                    .format(listOf(sectionDisplayName))
                                                    .resolve()
                                            skippedCount > 0 ->
                                                Res.string.home_sidebar_selection_moved_other_skipped
                                                    .format(listOf(movedCount, sectionDisplayName, skippedCount))
                                                    .resolve()
                                            else ->
                                                Res.string.home_sidebar_selection_moved_other
                                                    .format(listOf(movedCount, sectionDisplayName))
                                                    .resolve()
                                        }
                                    val undoServerId = currentServerId.takeIf { it.isNotBlank() }
                                    if (movedCount > 0) {
                                        toastHost?.show(
                                            title = toastMessage,
                                            actionLabel = undoLabel,
                                            onAction = {
                                                onUndoBulkMoveSidebarItems(target.bulkUndo, createdSectionId, undoServerId)
                                            },
                                        )
                                    } else {
                                        toastHost?.show(
                                            title = toastMessage,
                                            intent = if (allSkipped) build.raft.designsystem.components.RaftToastIntent.Error else null,
                                        )
                                    }
                                    multiSelection = HomeSidebarSelectionState.Off
                                }
                            }
                            sectionDialogTarget = null
                        }
                    )
                } else {
                    // The edited section disappeared (deleted from another
                    // surface / a 409 reload) — close the stale dialog.
                    LaunchedEffect(target) { sectionDialogTarget = null }
                }
            }
            val sectionDeleteSection =
                sectionDeleteConfirmId?.let { id -> customSections.firstOrNull { it.id == id } }
            if (sectionDeleteSection != null) {
                RaftUnifiedDialog(
                    title = labels.deleteSectionTitle,
                    onDismiss = { sectionDeleteConfirmId = null },
                    dismissOnOutsideTap = false,
                    maxWidth = 384.dp
                ) {
                    Text(
                        text =
                            Res.string.home_section_delete_message
                                .format(listOf(sectionDeleteSection.name))
                                .localized(),
                        style = RaftType.Caption,
                        color = RaftColor.TextMutedGray
                    )
                    RaftDialogFooter {
                        RaftButton(
                            text = stringResource(Res.string.common_cancel),
                            onClick = { sectionDeleteConfirmId = null },
                            variant = RaftButtonVariant.Ghost,
                            size = RaftButtonSize.Lg
                        )
                        RaftButton(
                            text = stringResource(Res.string.home_section_delete_confirm),
                            onClick = {
                                onSidebarSectionDelete(sectionDeleteSection.id)
                                sectionDeleteConfirmId = null
                            },
                            leadingIcon = { RaftSlotIcon(RaftLucideIconName.Trash2) },
                            variant = RaftButtonVariant.Danger,
                            size = RaftButtonSize.Lg
                        )
                    }
                }
            }
            val activeCustomSectionAddMenuSection =
                activeCustomSectionAddMenuId?.let { id -> customSections.firstOrNull { it.id == id } }
            if (activeCustomSectionAddMenuSection != null) {
                val resolvedAddAnchor = customSectionAddMenuAnchor
                if (resolvedAddAnchor != null) {
                    RaftBaseMenuOverlay(
                        anchor = resolvedAddAnchor,
                        items =
                            raftHomeCustomSectionAddMenuItems(
                                labels = labels,
                                canCreateChannel = canCreateChannel && onCreateChannelInSection != null,
                            ),
                        selectedId = "",
                        horizontalOffset = 0.dp,
                        verticalOffset = 4.dp,
                        onDismiss = { activeCustomSectionAddMenuId = null },
                        onSelect = { actionId ->
                            val sectionId = activeCustomSectionAddMenuSection.id
                            activeCustomSectionAddMenuId = null
                            when (actionId) {
                                "add-conversations" -> sectionAddDialogSectionId = sectionId
                                "create-channel" -> {
                                    RaftProductEvents.sidebarActionSelected(
                                        RaftSidebarAction.CreateChannel,
                                        RaftSidebarActionSurface.SectionHeader,
                                    )
                                    onCreateChannelInSection?.invoke(sectionId)
                                }
                            }
                        },
                    )
                }
            }
            val activeCustomSectionAddSheetSection =
                activeCustomSectionAddSheetId?.let { id -> customSections.firstOrNull { it.id == id } }
            if (activeCustomSectionAddSheetSection != null && canCreateChannel && onCreateChannelInSection != null) {
                HomeSidebarCustomSectionAddSheet(
                    sectionName = activeCustomSectionAddSheetSection.name,
                    addConversationsLabel = labels.addConversationsMenu,
                    createChannelLabel = labels.createChannel,
                    onDismiss = { activeCustomSectionAddSheetId = null },
                    onAddConversations = { sectionAddDialogSectionId = activeCustomSectionAddSheetSection.id },
                    onCreateChannel = {
                        RaftProductEvents.sidebarActionSelected(
                            RaftSidebarAction.CreateChannel,
                            RaftSidebarActionSurface.SectionHeader,
                        )
                        onCreateChannelInSection.invoke(activeCustomSectionAddSheetSection.id)
                    },
                )
            }
            val activeSectionAddSection =
                sectionAddDialogSectionId?.let { id -> customSections.firstOrNull { it.id == id } }
            if (activeSectionAddSection != null) {
                val sectionAddCandidates =
                    remember(
                        activeSectionAddSection.id,
                        channels,
                        directMessages,
                        hiddenDmIdSet,
                        canonicalPinnedItems,
                        sectionPlacements,
                        customSections,
                        joinedChannelsOnly,
                        currentHomeHeaderServer.publicPageLive,
                        labels,
                    ) {
                        buildHomeSectionAddCandidates(
                            targetSectionId = activeSectionAddSection.id,
                            channels = channels,
                            directMessages = directMessages,
                            hiddenDmIds = hiddenDmIdSet,
                            pinnedItems = canonicalPinnedItems,
                            sectionPlacements = sectionPlacements,
                            customSections = customSections,
                            joinedChannelsOnly = joinedChannelsOnly,
                            serverPublicPageLive = currentHomeHeaderServer.publicPageLive,
                            labels = labels,
                        )
                    }
                RaftHomeSectionAddDialog(
                    sectionName = activeSectionAddSection.name,
                    candidates = sectionAddCandidates,
                    onDismiss = { sectionAddDialogSectionId = null },
                    onSubmit = { entries ->
                        onBulkMoveSidebarItems(entries, SidebarBulkMoveTarget.Custom(activeSectionAddSection.id))
                        sectionAddDialogSectionId = null
                    },
                )
            }
            sortOverlaySection?.let { section ->
                val sortItems =
                    when (section) {
                        RaftHomeSortSection.Pinned -> pinnedItemsForSort
                        RaftHomeSortSection.JointChannels -> displayedJointChannels
                        RaftHomeSortSection.DirectMessages -> displayedDirectMessages
                        RaftHomeSortSection.Channels -> sortableDisplayedChannels
                    }
                RaftSidebarSortOverlay(
                    title = when (section) {
                        RaftHomeSortSection.Pinned -> labels.pinned
                        RaftHomeSortSection.JointChannels -> labels.external
                        RaftHomeSortSection.DirectMessages -> labels.directMessages
                        RaftHomeSortSection.Channels -> labels.channels
                    },
                    items = sortItems,
                    saveLabel = labels.saveSort,
                    onDismiss = { sortOverlaySection = null },
                    cacheServerId = currentServerId,
                    agentStatusResolver = agentStatusResolver,
                    memberAvatarResolver = memberAvatarResolver,
                    onSave = { orderedIds ->
                        sortOverlaySection = null
                        val initialIds = sortItems.map { it.id }
                        if (orderedIds != initialIds) {
                            when (section) {
                                RaftHomeSortSection.Pinned -> onSidebarOrderChange(RaftSidebarSortTarget.Pinned, orderedIds)
                                RaftHomeSortSection.JointChannels -> onSidebarOrderChange(RaftSidebarSortTarget.JointChannels, orderedIds)
                                RaftHomeSortSection.DirectMessages -> onSidebarOrderChange(RaftSidebarSortTarget.DirectMessages, orderedIds)
                                RaftHomeSortSection.Channels -> onSidebarOrderChange(RaftSidebarSortTarget.Channels, orderedIds)
                            }
                        }
                    }
                )
            }
        }
        if (showBottomBar && !bottomBarOverlaysContent) {
            RaftHomePreviewBottomTabBar(
                selectedTabKey = selectedTabKey,
                onSelect = onBottomTabSelected,
                currentServerId = currentServerId,
                currentServerName = currentServerName,
                servers = servers,
                modifier = Modifier.fillMaxWidth(),
                bottomSafeArea = bottomSafeArea
            )
        }
        }
        if (bottomBarOverlaysContent) {
            RaftHomePreviewBottomTabBar(
                selectedTabKey = selectedTabKey,
                onSelect = onBottomTabSelected,
                currentServerId = currentServerId,
                currentServerName = currentServerName,
                servers = servers,
                modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                bottomSafeArea = bottomSafeArea
            )
        }
        if (selectionMode) {
            val selectionDockBottomSafeArea =
                if (bottomBarOverlaysContent) {
                    raftAppBottomTabBarContentInset(bottomSafeArea)
                } else {
                    bottomSafeArea
                }
            HomeSidebarSelectionBar(
                serverId = currentServerId,
                selectedRows = selectedHomeRows,
                customSections = customSections,
                sectionOrder = sectionOrder,
                sectionPlacements = sectionPlacements,
                pinnedItems = canonicalPinnedItems,
                labels = labels,
                bottomSafeArea = selectionDockBottomSafeArea,
                onBulkMoveSidebarItems = onBulkMoveSidebarItems,
                onUndoBulkMoveSidebarItems = onUndoBulkMoveSidebarItems,
                onCreateSectionForSelection = { rows, currentBulkState ->
                    val movableRows = rows.filter { it.bulkEntry.item != null }
                    val skippedCount = (rows.size - movableRows.size).coerceAtLeast(0)
                    val previewResult =
                        build.raft.app.data.sidebarBulkMoveUpdate(
                            state = currentBulkState,
                            entries = movableRows.map { it.bulkEntry },
                            target = SidebarBulkMoveTarget.Custom("__pending_new_section__"),
                        )
                    sectionDialogTarget =
                        RaftHomeSectionDialogTarget.Create(
                            moveConversationIds = movableRows.map { it.conversation.id },
                            bulkUndo = previewResult.undo,
                            bulkSkippedCount = skippedCount,
                            fromBulkSelection = true,
                        )
                },
                onMarkSelectedRead = { ids ->
                    ids.forEach { conversationId ->
                        if (onMarkConversationReadAll != null) {
                            onMarkConversationReadAll.invoke(conversationId)
                        } else {
                            onReadToggle(conversationId, false)
                        }
                    }
                },
                onBulkLeaveChannels = onBulkLeaveChannels,
                onClear = { multiSelection = HomeSidebarSelectionState.Off },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/**
 * Stand-in for the app-shell bottom bar (visual fixtures): the same phone tabs and Search action,
 * and, as the app shell's bar, the current server as the last tab (the server the head shows,
 * built as the shell builds its server menu model) instead of More.
 */
@Composable
private fun RaftHomePreviewBottomTabBar(
    selectedTabKey: String,
    onSelect: (String) -> Unit,
    currentServerId: String,
    currentServerName: String,
    servers: List<RaftServerSwitcherItem>,
    modifier: Modifier,
    bottomSafeArea: Dp,
) {
    val homeTabLabel = stringResource(Res.string.tab_home)
    val activityTabLabel = stringResource(Res.string.tab_activity)
    val tasksTabLabel = stringResource(Res.string.tab_tasks)
    val moreTabLabel = stringResource(Res.string.tab_more)
    val searchLabel = stringResource(Res.string.home_nav_search)
    val serverTab =
        remember(currentServerId, currentServerName, servers) {
            raftServerMenuModel(
                servers = servers,
                currentServerId = currentServerId,
                currentServerName = currentServerName,
            )
        }
    val serverTabAccessibilityLabel = stringResource(Res.string.server_tab_a11y_label, serverTab.currentServer.name)
    val items = remember(
        selectedTabKey,
        homeTabLabel,
        activityTabLabel,
        searchLabel,
        tasksTabLabel,
        moreTabLabel,
        serverTab,
        serverTabAccessibilityLabel
    ) {
        appShellPhoneBottomTabs(
            selectedTab = selectedTabKey,
            homeLabel = homeTabLabel,
            activityLabel = activityTabLabel,
            searchLabel = searchLabel,
            tasksLabel = tasksTabLabel,
            moreLabel = moreTabLabel,
            serverTab = serverTab,
            serverTabAccessibilityLabel = serverTabAccessibilityLabel,
        )
    }
    // The shell draws the server tab with the server's avatar tile (not the plain glyph);
    // the stand-in does the same, as BottomTabBarVisualContent does.
    val serverPopoverState = rememberRaftMobileNavServerPopoverState()
    RaftAppBottomTabBarHost(
        items = items,
        onSelect = onSelect,
        modifier = modifier,
        bottomSafeArea = bottomSafeArea,
        serverTab = { tabModifier ->
            val server = serverTab.currentServer
            val rowLabelFit = LocalRaftBottomTabLabelFit.current
            RaftMobileNavServerPopoverItem(
                label = server.name,
                state = serverPopoverState,
                avatar = { size -> ServerSwitcherAvatarTile(server, size = size) },
                modifier = tabModifier,
                contentDescription = serverTabAccessibilityLabel,
                showLabel = rowLabelFit?.showLabel ?: true,
                labelFontSize = rowLabelFit?.labelFontSize ?: TextUnit.Unspecified,
            )
        },
    )
}

private fun Dp.max(other: Dp): Dp =
    if (this >= other) this else other

internal fun sharedListBeyondBoundsItemCount(itemCount: Int): Int =
    itemCount.coerceAtLeast(0).coerceAtMost(SharedListMaxBeyondBoundsItemCount)

internal fun homeListBeyondBoundsItemCount(
    itemCount: Int,
    viewportHeightDp: Float,
    representativeRowStepDp: Float = HomeListRepresentativeRowStepDp
): Int =
    raftViewportBeyondBoundsItemCount(
        itemCount = itemCount,
        viewportHeightDp = viewportHeightDp,
        representativeRowStepDp = representativeRowStepDp,
        minimumItems = HomeListMinBeyondBoundsItemCount,
        maximumItems = HomeListMaxBeyondBoundsItemCount,
        viewportFraction = HomeListOverscanViewportFraction
    )

internal fun homeListInitialBeyondBoundsItemCount(): Int = 0

internal fun homeListShouldRampBeyondBounds(contentRefreshing: Boolean): Boolean = !contentRefreshing

internal fun homeListNextServerSwitchBeyondBoundsItemCount(current: Int, target: Int): Int =
    if (current <= 0) {
        HomeListMinBeyondBoundsItemCount.coerceAtMost(target.coerceAtLeast(0))
    } else {
        (current + HomeListServerSwitchRampStep).coerceAtMost(target.coerceAtLeast(0))
    }

internal fun homeSidebarSlotKey(section: String, index: Int): String =
    "home-$section-slot-$index"

internal fun homeSidebarInteractionIdentity(section: String, identity: String): String =
    "$section:$identity"

internal fun homeListStateOwnerMatches(snapshotServerId: String?, listStateServerId: String?): Boolean =
    snapshotServerId?.trim()?.takeIf { it.isNotEmpty() } ==
        listStateServerId?.trim()?.takeIf { it.isNotEmpty() }

internal fun shouldRestoreHomeListPosition(
    listStateServerId: String?,
    listPositionServerId: String?,
    restoreStartUserScrollGeneration: Int,
    currentUserScrollGeneration: Int,
    isScrollInProgress: Boolean
): Boolean =
    listStateServerId != listPositionServerId &&
        restoreStartUserScrollGeneration == currentUserScrollGeneration &&
        !isScrollInProgress

private class HomeUserScrollGeneration(
    var value: Int = 0
)

internal class HomeSidebarLazyKeyRegistry {
    private data class SectionKeys(
        val serverId: String,
        val keysByIdentity: Map<String, String>
    )

    private val sectionKeys = mutableMapOf<String, SectionKeys>()

    fun keysFor(serverId: String, section: String, identities: List<String>): List<String> {
        val normalizedServerId = serverId.trim()
        val previous = sectionKeys[section]
        val seenKeys = HashSet<String>(identities.size)
        val keys =
            if (previous == null || previous.serverId != normalizedServerId) {
                identities.mapIndexed { index, _ ->
                    val candidate = homeSidebarSlotKey(section, index)
                    seenKeys.add(candidate)
                    candidate
                }
            } else {
                identities.mapIndexed { index, identity ->
                    val base =
                        previous.keysByIdentity[identity]
                            ?: "home-$section-identity-$identity"
                    if (seenKeys.add(base)) {
                        base
                    } else {
                        var suffix = index
                        var disambiguated = "$base#dup-$suffix"
                        while (!seenKeys.add(disambiguated)) {
                            suffix += 1
                            disambiguated = "$base#dup-$suffix"
                        }
                        disambiguated
                    }
                }
            }
        sectionKeys[section] =
            SectionKeys(
                serverId = normalizedServerId,
                // Keep the first (undisambiguated) key per identity so repeated
                // identities stay stable across recompositions without growing `#dup-N`.
                keysByIdentity =
                    buildMap(identities.size) {
                        identities.forEachIndexed { index, identity ->
                            if (!containsKey(identity)) put(identity, keys[index])
                        }
                    }
            )
        return keys
    }
}

internal fun homeServerSwitcherBeyondBoundsItemCount(itemCount: Int): Int =
    itemCount.coerceAtLeast(0).coerceAtMost(HomeServerSwitcherMaxBeyondBoundsItemCount)

internal fun homeLazyItemCount(
    channelsCount: Int,
    jointCount: Int,
    directMessagesCount: Int,
    pinnedCount: Int = 0,
    channelsExpanded: Boolean,
    jointChannelsExpanded: Boolean,
    directMessagesExpanded: Boolean,
    pinnedExpanded: Boolean = false,
    hasInlineError: Boolean = false,
    channelSkeletonCount: Int = 0,
    directMessageSkeletonCount: Int = 0
): Int {
    val fixedItems =
        1 + // top spacer
            1 + // search
            1 + // activity
            1 + // saved
            1 + // channels header
            1 + // direct messages header
            1 // bottom spacer
    val jointSectionItems = if (jointCount > 0) 1 else 0 // header
    val pinnedSectionItems = if (pinnedCount > 0) 1 else 0 // header; rows counted conditionally
    return fixedItems +
        jointSectionItems +
        pinnedSectionItems +
        (if (hasInlineError) 1 else 0) +
        channelSkeletonCount.coerceAtLeast(0) +
        directMessageSkeletonCount.coerceAtLeast(0) +
        (if (channelsExpanded) channelsCount else 0) +
        (if (jointChannelsExpanded) jointCount else 0) +
        (if (directMessagesExpanded) directMessagesCount else 0) +
        (if (pinnedExpanded) pinnedCount else 0)
}

/** One top-level block of the home sidebar list. */
internal sealed interface RaftHomeSidebarSection {
    object Pinned : RaftHomeSidebarSection
    object JointChannels : RaftHomeSidebarSection
    object Channels : RaftHomeSidebarSection
    object DirectMessages : RaftHomeSidebarSection
    data class Custom(val rows: RaftHomeCustomSectionRows) : RaftHomeSidebarSection
}

/**
 * The home sidebar's top-level blocks in render order. Mirrors web Sidebar.tsx,
 * which renders every system block (`system:pinned` / `system:joint` /
 * `system:channels` / `system:dms`) and every custom section with CSS
 * `order = sectionOrder.indexOf(id)`, where sectionOrder is web
 * `normalizeSidebarSectionOrder` output: so system and custom sections
 * interleave in the user's order, and ids missing from it fall back to system
 * sections in canonical order, then custom sections in declaration order.
 * Visibility follows web's "Hide Empty Sections" display preference
 * (sidebarEmptySectionVisibility.ts): when on, empty Pinned / DMs drop out;
 * Channels always shows (it carries the empty-state hint) and so does every custom
 * section in [customSectionRows], empty or not.
 *
 * External (`system:joint`, [hasJointChannels]) shows only while it holds a channel,
 * whatever that preference (web SidebarChatSections `isEmptySectionHidden(…, alwaysHide)`,
 * slock #15939): an empty one is not drawn, not even for its "+"; Create Channel's External
 * choice (the Channels "+") still makes one. While the lists load it goes by the rows in
 * hand: the web keeps a loading section unless it was empty the last time
 * (`rememberedRows`), and here the last time is the durable Home cache, which opens with the
 * server's external channels when it had some. The loading shell (no cache, no rows) has
 * nothing to go on and most servers have none, so it does not draw External rather than
 * have it come and go.
 */
internal fun homeSidebarSectionOrder(
    sectionOrder: List<String>,
    customSections: List<SettingsServerSidebarCustomSection>,
    customSectionRows: List<RaftHomeCustomSectionRows>,
    hasPinned: Boolean,
    hasJointChannels: Boolean,
    hasDirectMessages: Boolean = true,
    hideEmptySections: Boolean = true
): List<RaftHomeSidebarSection> {
    val rowsBySectionId = customSectionRows.associateBy { it.section.id }
    return normalizeSidebarSectionOrder(sectionOrder, customSections).mapNotNull { id ->
        when (id) {
            "system:pinned" -> RaftHomeSidebarSection.Pinned.takeIf { hasPinned || !hideEmptySections }
            "system:joint" -> RaftHomeSidebarSection.JointChannels.takeIf { hasJointChannels }
            "system:channels" -> RaftHomeSidebarSection.Channels
            "system:dms" -> RaftHomeSidebarSection.DirectMessages.takeIf { hasDirectMessages || !hideEmptySections }
            else -> rowsBySectionId[id]?.let { RaftHomeSidebarSection.Custom(it) }
        }
    }
}

private enum class RaftHomeSortSection { Channels, JointChannels, DirectMessages, Pinned }

/** The section's id in web's `sectionOrder` (`system:*`). */
private fun RaftHomeSortSection.sidebarSectionOrderId(): String =
    when (this) {
        RaftHomeSortSection.Pinned -> "system:pinned"
        RaftHomeSortSection.JointChannels -> "system:joint"
        RaftHomeSortSection.Channels -> "system:channels"
        RaftHomeSortSection.DirectMessages -> "system:dms"
    }

/**
 * Agent Lounge sidebar menu (`#proj-chat:#44`):
 * Group 1: Mark All as Read / Mark as Read (only while unread — no Mark as Unread, since Lounge
 *   unread is thread-scoped) + Unmute (only if already muted — Mute is removed from Lounges).
 * Group 2: Pin / Unpin (own group after divider when Group 1 is non-empty).
 * Group 4: Close chat (own group after divider).
 * No Move to section, Notifications or Sort: a Lounge has no place in a custom section or in the
 * saved order.
 */
internal fun raftHomeAgentLoungeMenuItems(
    lounge: RaftHomeConversationItem,
    labels: RaftHomeShellLabels = RaftHomeShellLabels(),
    pinned: Boolean,
    markAllReadEnabled: Boolean = false,
): List<RaftBaseMenuItem> =
    buildList {
        val hasUnread = lounge.homeConversationBadgeProjection().hasUnread || lounge.mentioned
        if (hasUnread) {
            add(
                RaftBaseMenuItem(
                    id = if (markAllReadEnabled) "mark-all-read" else "mark-read",
                    label = if (markAllReadEnabled) labels.markAllAsRead else labels.markAsRead,
                    icon = RaftLucideIconName.MessageSquareCheck
                )
            )
        }
        if (lounge.activityMuted) {
            add(
                RaftBaseMenuItem(
                    id = "unmute-channel",
                    label = labels.unmute,
                    icon = RaftLucideIconName.Bell
                )
            )
        }
        add(
            RaftBaseMenuItem(
                id = "toggle-pin",
                label = if (pinned) labels.unpin else labels.pin,
                icon = if (pinned) RaftLucideIconName.PinOff else RaftLucideIconName.Pin,
                dividerBefore = isNotEmpty()
            )
        )
        add(RaftBaseMenuItem(id = "close-dm", label = labels.closeChat, icon = RaftLucideIconName.X, dividerBefore = true))
    }

/**
 * Agent Lounge v0: a Lounge's own sidebar row (web `AgentLoungeRow`), in Direct Messages or Pinned:
 * the Lounge's face (its agent's, with the Lounge mark), "{Name}'s Lounge", the muted bell, its @
 * marker and unread count (quiet while muted), or the marked-unread dot. Long press: its menu
 * ([raftHomeAgentLoungeMenuItems]).
 */
@Composable
internal fun HomeSidebarAgentLoungeRow(
    lounge: RaftHomeConversationItem,
    interactionIdentity: String,
    cacheServerId: String?,
    memberAvatarResolver: RaftMemberAvatarResolver,
    selected: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    menuOpen: Boolean = false,
    onLongPress: ((RaftPopoverAnchor) -> Unit)? = null,
    selectionChecked: Boolean? = null,
    selectionRowKey: String = lounge.id,
) {
    val agentId = lounge.agentLounge?.agentId ?: lounge.presenceMemberId
    val agentName = lounge.agentLounge?.agentName.orEmpty()
    val avatar = rememberRaftMemberAvatarWireValue(memberAvatarResolver, agentId) ?: lounge.avatarWireValue
    val badge =
        homeConversationBadgeProjection(
            HomeConversationBadgeInput(unreadCount = lounge.unreadCount, muted = lounge.activityMuted, markedUnread = lounge.markedUnread)
        )
    val mutedIcon = homeConversationMutedIndicatorIcon(lounge.activityMuted)
    val longClick = rememberHomeSidebarLongClick(interactionIdentity, onLongPress)
    val title = remember(lounge.name) { homeSidebarUserContentName(lounge.name) }
    val mentionDescription = if (lounge.mentioned) stringResource(Res.string.activity_list_mentioned_you) else null
    val markedUnreadDescription = if (badge.markedUnreadDot) stringResource(Res.string.home_sidebar_marked_unread) else null
    val unreadLabel = badge.label
    val renderItem: @Composable (Modifier) -> Unit = { itemModifier ->
        RaftSidebarItem(
            title = title,
            modifier = itemModifier.then(longClick.anchorModifier).testTag(AgentLoungeTestTags.SidebarRow),
            onClick = onClick,
            selected = selected,
            tone = homeConversationRowTone(muted = lounge.activityMuted, joined = true, selected = selected, loudUnread = badge.hasUnread),
            onLongClick = longClick.onLongClick,
            onLongClickLabel = longClick.onLongClick?.let { stringResource(Res.string.home_sidebar_row_menu_action) },
            menuOpen = menuOpen,
            titleTrailing =
                if (mutedIcon != null) {
                    { HomeSidebarLucideIcon(mutedIcon, HomeSidebarMetaIconSize) }
                } else {
                    null
                },
            variant = RaftSidebarItemVariant.Peer,
            leading = {
                RaftLoungeAvatar(
                    agentId = agentId,
                    avatarWireValue = avatar,
                    label = agentName.ifBlank { lounge.avatarLabel },
                    cacheServerId = cacheServerId,
                    avatarSize = ChannelAvatarSize,
                )
            },
            trailing =
                if (lounge.mentioned || unreadLabel != null || badge.markedUnreadDot) {
                    {
                        if (lounge.mentioned) {
                            RaftMentionMarker(
                                modifier = Modifier.testTag(AgentLoungeTestTags.SidebarMention),
                                contentDescription = mentionDescription,
                            )
                        }
                        if (unreadLabel != null) {
                            Box(Modifier.testTag(AgentLoungeTestTags.SidebarUnread)) {
                                when (badge.tone) {
                                    HomeSidebarBadgeTone.Loud -> RaftSidebarItemMarks(unreadCount = lounge.unreadCount, countDescription = null)
                                    HomeSidebarBadgeTone.Quiet -> RaftSidebarItemMeta(unreadLabel)
                                }
                            }
                        } else if (badge.markedUnreadDot) {
                            RaftQuietUnreadDot(contentDescription = markedUnreadDescription)
                        }
                    }
                } else {
                    null
                },
        )
    }
    if (selectionChecked != null) {
        HomeSidebarSelectableRowWrapper(
            rowKey = selectionRowKey,
            checked = selectionChecked,
            onToggle = { onClick?.invoke() },
            modifier = modifier,
            content = renderItem,
        )
    } else {
        renderItem(modifier)
    }
}

/** The Notifications target of a Home row: its channel level, its mute as the picker's third choice. */
internal fun homeNotificationLevelTarget(serverId: String, conversation: RaftHomeConversationItem): RaftNotificationLevelTarget? =
    serverId.takeIf { it.isNotBlank() }?.let {
        RaftNotificationLevelTarget(
            serverId = it,
            scope = build.raft.app.data.RaftNotificationLevelScope.Channel,
            id = conversation.id,
            isDirectMessage = conversation.isDirectMessageConversation(),
            muted = conversation.activityMuted,
            muteSupported = conversation.activityMuteSupported || conversation.activityMuted
        )
    }

internal fun raftHomeConversationMenuItems(
    conversation: RaftHomeConversationItem,
    labels: RaftHomeShellLabels = RaftHomeShellLabels(),
    pinTargetIsPinned: Boolean,
    sortableFromMenu: Boolean,
    activeIsDirectMessage: Boolean,
    activeCanArchive: Boolean,
    /** Web Sidebar `canLeaveChannel`: see [homeConversationCanLeave]. */
    activeCanLeave: Boolean = false,
    canMoveToSection: Boolean = true,
    /** The row offers "Mark All as Read" (its owner wired [onMarkConversationReadAll]). */
    markAllReadEnabled: Boolean = false,
    /** "Notifications: <choice>" (design §4.3; it stands in for Mute / Unmute); null leaves the row out. */
    notificationLevelLabel: String? = null,
    notificationLevelIcon: RaftLucideIconName = RaftLucideIconName.Bell
): List<RaftBaseMenuItem> =
    buildList {
        // Web parity (menu order v4, botiverse/slock #16225 / SidebarRowContextMenu.tsx):
        // 1. Mark read/unread + Notifications / Mute
        // 2. Pin + Move to section (+ mobile-only Sort manual reorder)
        // 3. Archive (channels only, own group)
        // 4. Leave (channels, own group) or Close chat (DMs)
        //
        // Web SidebarReadToggleMenuItem: a joined channel reads with its followed threads ("Mark All
        // as Read") once both gates are on, and thread-only unread then also counts as unread.
        // DMs and unjoined channels keep the single-scope toggle.
        val readConversation = markAllReadEnabled && conversation.joined && !activeIsDirectMessage
        val hasUnread =
            conversation.homeConversationBadgeProjection().hasUnread ||
                conversation.mentioned ||
                (readConversation && conversation.followedThreadUnreadCount > 0)
        add(
            RaftBaseMenuItem(
                id =
                    when {
                        !hasUnread -> "mark-unread"
                        readConversation -> "mark-all-read"
                        else -> "mark-read"
                    },
                label =
                    when {
                        !hasUnread -> labels.markAsUnread
                        readConversation -> labels.markAllAsRead
                        else -> labels.markAsRead
                    },
                icon = if (hasUnread) RaftLucideIconName.MessageSquareCheck else RaftLucideIconName.MessageSquareDot
            )
        )
        // A channel's mute is the third choice of its Notifications row (slock #12231, as in Slack), so
        // only a row without one (a DM, or a server without the unified API) lists Mute / Unmute.
        // Unmute stays offered while muted even if mute is no longer supported (removed App bot DM).
        if (notificationLevelLabel != null) {
            add(RaftBaseMenuItem(id = "notification-level", label = notificationLevelLabel, icon = notificationLevelIcon))
        } else if (conversation.activityMuteSupported || conversation.activityMuted) {
            add(
                RaftBaseMenuItem(
                    id = if (conversation.activityMuted) "unmute-channel" else "mute-channel",
                    label = if (conversation.activityMuted) labels.unmute else labels.mute,
                    icon = if (conversation.activityMuted) RaftLucideIconName.Bell else RaftLucideIconName.BellOff
                )
            )
        }
        // slock #18724: copy the bare channel name (public, private and joint channels only).
        if (conversation.homeConversationCanCopyName()) {
            add(RaftBaseMenuItem(id = "copy-channel-name", label = labels.copyChannelName, icon = RaftLucideIconName.Copy))
        }
        add(
            RaftBaseMenuItem(
                id = "toggle-pin",
                label = if (pinTargetIsPinned) labels.unpin else labels.pin,
                icon = if (pinTargetIsPinned) RaftLucideIconName.PinOff else RaftLucideIconName.Pin,
                dividerBefore = true
            )
        )
        if (canMoveToSection) {
            add(
                RaftBaseMenuItem(
                    id = "move-to-section",
                    label = labels.moveToSection,
                    icon = RaftLucideIconName.FolderInput
                )
            )
        }
        // Mobile-only: the manual reorder overlay stands in for web drag-and-drop.
        if (sortableFromMenu) {
            add(
                RaftBaseMenuItem(
                    id = "sort-channels",
                    label = labels.sortChannels,
                    icon = RaftLucideIconName.ArrowDownUp
                )
            )
        }
        if (activeIsDirectMessage) {
            add(RaftBaseMenuItem(id = "close-dm", label = labels.closeChat, icon = RaftLucideIconName.X, dividerBefore = true))
        } else {
            if (activeCanArchive) {
                add(
                    RaftBaseMenuItem(
                        id = "archive-channel",
                        label = labels.archive,
                        icon = RaftLucideIconName.Archive,
                        dividerBefore = true
                    )
                )
            }
            // botiverse/slock #16225 (menu order v4), #16350 (DoorOpen): Leave is its own group after Archive.
            if (activeCanLeave) {
                add(
                    RaftBaseMenuItem(
                        id = "leave-channel",
                        label = labels.leaveChannel,
                        icon = RaftLucideIconName.DoorOpen,
                        dividerBefore = true
                    )
                )
            }
        }
    }

internal fun raftHomePinnedMemberMenuItems(
    labels: RaftHomeShellLabels = RaftHomeShellLabels()
): List<RaftBaseMenuItem> =
    listOf(
        RaftBaseMenuItem(
            id = "sort-channels",
            label = labels.sortChannels,
            icon = RaftLucideIconName.ArrowDownUp
        )
    )

/**
 * Section header menu (long-press on a section header, the mobile stand-in for web's right-click).
 * Mirrors web `SidebarSectionContextMenu.tsx` (menu order v4, botiverse/slock #16225 / `563672da5`):
 * 1. Sort: Manual, Recent, A-Z (current one checked)
 * 2. Display: Hide empty sections (checked when on)
 * 3. Create channel (Channels) or Create external channel (External), when permitted
 * 4. Rename section (custom only) / New section…
 * 5. Delete section (custom only)
 */
internal fun raftHomeSectionMenuItems(
    labels: RaftHomeShellLabels = RaftHomeShellLabels(),
    sortMode: RaftSidebarSortMode = RaftSidebarSortMode.Manual,
    hideEmptySections: Boolean = false,
    custom: Boolean = true,
    canCreateChannel: Boolean = false,
    canCreateExternalChannel: Boolean = false,
    showJoinedChannelsOnlyOption: Boolean = false,
    joinedChannelsOnly: Boolean = false,
    showSelectConversations: Boolean = false,
): List<RaftBaseMenuItem> =
    buildList {
        if (custom) {
            add(
                RaftBaseMenuItem(
                    id = "add-conversations",
                    label = labels.addConversationsMenu,
                    icon = RaftLucideIconName.ListPlus,
                )
            )
            if (canCreateChannel) {
                add(
                    RaftBaseMenuItem(
                        id = "create-channel",
                        label = labels.createChannel,
                        icon = RaftLucideIconName.Hash,
                    )
                )
            }
        }
        RaftSidebarSortMode.entries.forEachIndexed { index, mode ->
            add(
                RaftBaseMenuItem(
                    id = "sort:${mode.wireValue}",
                    label =
                        when (mode) {
                            RaftSidebarSortMode.Manual -> labels.sortManual
                            RaftSidebarSortMode.Recent -> labels.sortRecent
                            RaftSidebarSortMode.Az -> labels.sortAz
                        },
                    checked = mode == sortMode,
                    dividerBefore = custom && index == 0,
                    groupLabel = if (index == 0) labels.sortMenuTitle else null
                )
            )
        }
        if (showJoinedChannelsOnlyOption) {
            add(
                RaftBaseMenuItem(
                    id = "toggle-joined-only",
                    label = labels.showJoinedChannelsOnly,
                    checked = joinedChannelsOnly,
                    dividerBefore = true,
                    groupLabel = labels.displaySection
                )
            )
        }
        add(
            RaftBaseMenuItem(
                id = "toggle-hide-empty",
                label = labels.hideEmptySections,
                checked = hideEmptySections,
                dividerBefore = !showJoinedChannelsOnlyOption,
                groupLabel = if (showJoinedChannelsOnlyOption) null else labels.displaySection
            )
        )
        if (!custom && canCreateChannel) {
            add(
                RaftBaseMenuItem(
                    id = "create-channel",
                    label = labels.createChannel,
                    icon = RaftLucideIconName.Plus,
                    dividerBefore = true
                )
            )
        } else if (canCreateExternalChannel) {
            add(
                RaftBaseMenuItem(
                    id = "create-external-channel",
                    label = labels.createExternalChannel,
                    icon = RaftLucideIconName.ExternalChannel,
                    dividerBefore = true
                )
            )
        }
        if (showSelectConversations) {
            add(
                RaftBaseMenuItem(
                    id = "select-conversations",
                    label = labels.selectConversations,
                    icon = RaftLucideIconName.ListChecks,
                    dividerBefore = true,
                )
            )
        }
        if (custom) {
            add(RaftBaseMenuItem(id = "rename", label = labels.renameSection, icon = RaftLucideIconName.Pencil, dividerBefore = true))
        }
        add(
            RaftBaseMenuItem(
                id = "create",
                label = labels.newSectionMenu,
                icon = RaftLucideIconName.FolderPlus,
                dividerBefore = !custom
            )
        )
        if (custom) {
            add(RaftBaseMenuItem(id = "delete", label = labels.deleteSection, icon = RaftLucideIconName.Trash2, dividerBefore = true))
        }
    }

/**
 * "Move to section" submenu (web SidebarRowContextMenu, slock #15514), the same choices as
 * channel settings' Sidebar section select ([ChannelSectionPlacement.options]): the
 * conversation's home section (Channels, External or Direct Messages) first, then Pinned
 * and the custom sections, the one the row is shown in checked (bold); then New section. There
 * is no "Remove from section": the home row moves it back (and unpins it). Item ids: `home`,
 * `pinned`, `section:<id>`, `create`, and optionally `select-several`.
 */
internal fun raftHomeMoveToSectionMenuItems(
    placement: ChannelSectionPlacement,
    labels: RaftHomeShellLabels = RaftHomeShellLabels(),
    showSelectSeveral: Boolean = false,
): List<RaftBaseMenuItem> =
    buildList {
        val current = placement.current
        placement.options.forEach { option ->
            add(
                when (option) {
                    ChannelSectionValue.Home ->
                        RaftBaseMenuItem(
                            id = "home",
                            label =
                                when {
                                    placement.directMessage -> labels.directMessages
                                    placement.joint -> labels.external
                                    else -> labels.channels
                                },
                            icon = RaftLucideIconName.FolderInput,
                            checked = current == option
                        )
                    ChannelSectionValue.Pinned ->
                        RaftBaseMenuItem(
                            id = "pinned",
                            label = labels.pinnedTarget,
                            icon = RaftLucideIconName.Pin,
                            checked = current == option
                        )
                    is ChannelSectionValue.Custom ->
                        RaftBaseMenuItem(
                            id = "section:${option.sectionId}",
                            label = placement.customSections.first { it.id == option.sectionId }.sidebarSectionHeaderLabel(),
                            icon = RaftLucideIconName.FolderInput,
                            checked = current == option
                        )
                }
            )
        }
        add(RaftBaseMenuItem(id = "create", label = labels.newSectionMenu, icon = RaftLucideIconName.FolderPlus, dividerBefore = true))
        if (showSelectSeveral) {
            add(RaftBaseMenuItem(id = "select-several", label = labels.selectSeveral, icon = RaftLucideIconName.ListChecks, dividerBefore = true))
        }
    }

/** The section a [raftHomeMoveToSectionMenuItems] id picks; null for `create` or an unknown id. */
internal fun raftHomeMoveToSectionValue(actionId: String): ChannelSectionValue? =
    when {
        actionId == "home" -> ChannelSectionValue.Home
        actionId == "pinned" -> ChannelSectionValue.Pinned
        actionId.startsWith("section:") -> actionId.removePrefix("section:").takeIf { it.isNotBlank() }?.let(ChannelSectionValue::Custom)
        else -> null
    }

/** A "New section" submission: the section, plus where it came from. */
data class RaftHomeSectionCreateRequest(
    val name: String,
    val emoji: String?,
    /** The row whose Move to Section > New Section… opened the dialog; it moves into the new section. */
    val moveConversationId: String? = null,
    /** Selected rows moved into the newly created section from the sidebar selection toolbar. */
    val moveConversationIds: List<String> = emptyList(),
    /** sectionOrder id of the section whose header menu opened the dialog; the new section goes before it. */
    val insertBeforeSectionId: String? = null,
    /** Pre-generated section id so Undo can remove the section if it is still empty. */
    val newSectionId: String? = null,
)

/**
 * Web `SidebarSectionDescription` hint under an empty, expanded section: `px-5`, so its words
 * start under the section chevron (20dp from the edge).
 */
@Composable
private fun HomeSidebarSectionEmptyHint(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = RaftType.Caption,
        color = RaftColor.TextMutedGray,
        modifier = modifier.fillMaxWidth().padding(horizontal = HomeSidebarSectionEmptyHintPaddingHorizontal, vertical = HomeSidebarSectionEmptyHintPaddingVertical)
    )
}

/** task #512: create/rename target for the custom-section dialog. */
private sealed interface RaftHomeSectionDialogTarget {
    data class Create(
        val moveConversationId: String? = null,
        val moveConversationIds: List<String> = emptyList(),
        val bulkUndo: List<SidebarBulkMoveUndoEntry> = emptyList(),
        val bulkSkippedCount: Int = 0,
        val insertBeforeSectionId: String? = null,
        val fromBulkSelection: Boolean = false,
    ) : RaftHomeSectionDialogTarget

    data class Edit(val sectionId: String) : RaftHomeSectionDialogTarget
}

enum class RaftSidebarSortTarget { Channels, JointChannels, DirectMessages, Pinned }

internal fun RaftSidebarSortTarget.toReorderSidebarIntent(order: List<String>): SharedHomeIntent.ReorderSidebar =
    when (this) {
        RaftSidebarSortTarget.Channels -> SharedHomeIntent.ReorderSidebar(channelOrder = order)
        RaftSidebarSortTarget.JointChannels -> SharedHomeIntent.ReorderSidebar(jointChannelOrder = order)
        RaftSidebarSortTarget.DirectMessages -> SharedHomeIntent.ReorderSidebar(dmOrder = order)
        RaftSidebarSortTarget.Pinned -> SharedHomeIntent.ReorderSidebar(pinnedOrder = order)
    }

internal fun raftHomeSortMenuItems(labels: RaftHomeShellLabels = RaftHomeShellLabels()): List<RaftBaseMenuItem> =
    RaftSidebarSortMode.entries.map { mode ->
        RaftBaseMenuItem(
            id = mode.wireValue,
            label =
                when (mode) {
                    RaftSidebarSortMode.Manual -> labels.sortManual
                    RaftSidebarSortMode.Recent -> labels.sortRecent
                    RaftSidebarSortMode.Az -> labels.sortAz
                }
        )
    }

internal fun homeActivitySidebarUnreadCount(
    activityUnreadCount: Int
): Int =
    activityUnreadCount.coerceAtLeast(0)

internal fun homeActivitySidebarTotalCount(
    activityUnreadCount: Int,
    activityTotalCount: Int
): Int =
    activityTotalCount.takeIf { activityUnreadCount <= 0 && it > 0 } ?: 0

internal fun formatHomeSidebarBadgeCount(count: Int): String? =
    formatHomeSidebarBadgeCount(count.toLong())

internal fun formatHomeSidebarBadgeCount(count: Long): String? =
    when {
        count <= 0 -> null
        count >= 100 -> "99+"
        else -> count.toString()
    }

internal fun homeConversationBadgeProjection(input: HomeConversationBadgeInput): HomeSidebarBadgeProjection {
    val label = formatHomeSidebarBadgeCount(input.unreadCount)
    // web getDmUnreadIndicatorState: muted is quiet whatever else is true (R11, artin 2026-10-29).
    val loud = input.joined && !input.muted
    if (label == null) {
        // web SidebarPeerRowBody / getChannelUnreadIndicatorState: marked unread with no count is
        // unread (the row's menu offers Mark as Read) with the quiet dot; a count wins over it.
        if (!input.markedUnread) return HomeSidebarBadgeProjection(label = null)
        return HomeSidebarBadgeProjection(
            label = null,
            tone = if (loud) HomeSidebarBadgeTone.Loud else HomeSidebarBadgeTone.Quiet,
            hasUnread = true,
            hasAttention = loud,
            markedUnreadDot = true
        )
    }
    return HomeSidebarBadgeProjection(
        label = label,
        tone = if (loud) HomeSidebarBadgeTone.Loud else HomeSidebarBadgeTone.Quiet,
        hasUnread = true,
        hasAttention = loud
    )
}

internal fun RaftHomeConversationItem.homeConversationBadgeProjection(
    muted: Boolean = activityMuted
): HomeSidebarBadgeProjection =
    homeConversationBadgeProjection(
        HomeConversationBadgeInput(
            unreadCount = unreadCount,
            joined = joined,
            muted = muted,
            markedUnread = markedUnread
        )
    )

internal fun homeActivitySidebarProjection(
    activityUnreadCount: Int,
    activityTotalCount: Int
): HomeActivitySidebarProjection =
    HomeActivitySidebarProjection(
        unreadCount = homeActivitySidebarUnreadCount(activityUnreadCount),
        totalLabel = formatHomeSidebarBadgeCount(homeActivitySidebarTotalCount(activityUnreadCount, activityTotalCount))
    )

internal fun homeServerSwitcherHasOtherUnread(
    currentServerId: String,
    servers: List<RaftServerSwitcherItem>
): Boolean =
    servers.any { server ->
        server.id != currentServerId &&
            homeServerSwitcherBadgePresentation(server).kind != HomeServerSwitcherBadgeKind.None
    }

private const val DefaultCommunityServerSlug = "community"
private const val ChineseCommunityServerSlug = "community-cn"

internal data class RaftServerSwitcherCommunityAction(
    val slug: String,
    val label: String
)

internal fun homeServerSwitcherHasJoinedCommunity(
    servers: List<RaftServerSwitcherItem>,
    slug: String
): Boolean =
    servers.any { it.slug == slug }

internal fun homeServerSwitcherJoinCommunityActions(
    servers: List<RaftServerSwitcherItem>,
    labels: RaftHomeShellLabels,
    includeChineseCommunity: Boolean
): List<RaftServerSwitcherCommunityAction> =
    buildList {
        if (
            includeChineseCommunity &&
            !homeServerSwitcherHasJoinedCommunity(servers, ChineseCommunityServerSlug)
        ) {
            add(RaftServerSwitcherCommunityAction(ChineseCommunityServerSlug, labels.joinChineseCommunityServer))
        }
        if (!homeServerSwitcherHasJoinedCommunity(servers, DefaultCommunityServerSlug)) {
            add(RaftServerSwitcherCommunityAction(DefaultCommunityServerSlug, labels.joinCommunityServer))
        }
    }

internal fun homeServerSwitcherPanelTopOffset(
    topSafeArea: Dp,
    topInsetOverlap: Dp = 0.dp,
    headerHeight: Dp = RaftAppSize.PageHeaderHeight,
): Dp =
    homeShellHeaderHeight(topSafeArea, topInsetOverlap, headerHeight) + HomeServerSwitcherTopGap

/**
 * Effective top offset for the Home server switcher panel: on the iOS native nav bar it hangs
 * [HomeServerSwitcherTopGap] below [nativeBarBottom] (so landscape's 32pt compact nav bar does not
 * get inflated by the 56dp Compose head height).
 */
internal fun homeServerSwitcherEffectiveTopOffset(
    nativeHomeHead: Boolean,
    nativeBarBottom: Dp,
    topSafeArea: Dp,
    topInsetOverlap: Dp = 0.dp,
    headerHeight: Dp = RaftAppSize.PageHeaderHeight,
): Dp =
    if (nativeHomeHead) {
        nativeBarBottom.coerceAtLeast(0.dp) + HomeServerSwitcherTopGap
    } else {
        homeServerSwitcherPanelTopOffset(topSafeArea, topInsetOverlap, headerHeight)
    }

/**
 * Effective top offset for the Home notification bell popover: on the iOS native nav bar it hangs
 * [HomeNotificationPopoverBellGap] below [nativeBarBottom] in both portrait and landscape.
 */
internal fun homeNotificationEffectiveTopOffset(
    nativeHomeHead: Boolean,
    nativeBarBottom: Dp,
    topSafeArea: Dp,
    headerHeight: Dp = RaftAppSize.PageHeaderHeight,
): Dp =
    if (nativeHomeHead) {
        nativeBarBottom.coerceAtLeast(0.dp) + HomeNotificationPopoverBellGap
    } else {
        homeNotificationPopoverTopOffset(topSafeArea, headerHeight)
    }

/**
 * Whether Home's wide sidebar draws its standalone `"Home"` [RaftTopPageHeader] when there is no
 * wide app top bar: true on iPhone Duo inner upright (where the left Compose rail is drawn and the
 * header seam aligns with the rail header), false on iPhone Duo inner landscape
 * ([duoWideVerticalTabs] == true, where the left rail is replaced by the system vertical tab bar).
 */
internal fun homeSidebarShowsStandaloneHeader(duoWideVerticalTabs: Boolean): Boolean =
    !duoWideVerticalTabs

internal fun homeShellHeaderHeight(
    topSafeArea: Dp,
    topInsetOverlap: Dp = 0.dp,
    headerHeight: Dp = RaftAppSize.PageHeaderHeight,
): Dp =
    topSafeArea + headerHeight - topInsetOverlap.coerceAtLeast(0.dp)

/**
 * From the window's bottom to the bottom of the bell's popover beside the Duo side column: level
 * with the bell's bottom, which stands [RaftSideActionColumnDefaults.Inset] over the native tab bar.
 */
internal fun homeSideColumnBellPopoverBottomOffset(posture: RaftSideColumnPosture): Dp =
    posture.nativeTabBarHeight + RaftSideActionColumnDefaults.Inset

/** Home's one page action in the Duo side column: the bell, its pixel for unseen notifications. */
@Composable
internal fun homeSideColumnBellAction(
    notifications: List<RaftHomeNotificationItem>,
    priority: Int = 0,
    onToggle: () -> Unit,
): RaftSideAction {
    val visible = remember(notifications) { notifications.visibleHomeNotifications() }
    val unreadCount = visible.count { it.unread }
    val securityAlertLabel = Res.string.home_notification_center_security_alert.format(listOf(visible.size)).localized()
    val attentionDescription =
        if (visible.hasHomeSecurityAlert()) securityAlertLabel else when (unreadCount) {
            0 -> null
            1 -> Res.string.home_notification_center_item_count_one.format(listOf(1)).localized()
            else -> Res.string.home_notification_center_item_count_many.format(listOf(unreadCount)).localized()
        }
    return raftSideColumnLucideAction(
        id = "home-bell",
        label = stringResource(Res.string.home_notification_center_title),
        icon = RaftLucideIconName.Bell,
        onClick = onToggle,
        attention = visible.hasUnreadHomeNotifications(),
        attentionDescription = attentionDescription,
        priority = priority,
    )
}

internal fun homeShellTopSafeArea(
    applyTopSafeArea: Boolean,
    resolvedTopSafeArea: Dp,
    topSafeAreaOverride: Dp?,
): Dp =
    topSafeAreaOverride ?: if (applyTopSafeArea) resolvedTopSafeArea else 0.dp

internal fun homeServerSwitcherServerListMaxHeight(serverCount: Int): Dp? {
    if (serverCount <= HomeServerSwitcherMaxVisibleRows) return null
    return (HomeServerSwitcherMenuRowHeight.value * HomeServerSwitcherMaxVisibleRows).dp
}

internal data class RaftHomeSidebarSelection(
    val topAction: RaftHomeSidebarTopSelection? = null,
    val conversationId: String? = null,
    val conversationSection: RaftHomeConversationSection? = null
)

internal data class RaftHomeSectionSelection(
    val section: RaftHomeConversationSection,
    val selectedId: String?
)

internal fun homeSidebarSelection(
    selectedChannelId: String?,
    selectedConversationSection: RaftHomeConversationSection?,
    channels: List<RaftHomeConversationItem>,
    directMessages: List<RaftHomeConversationItem>,
    searchSelected: Boolean,
    activitySelected: Boolean,
    savedSelected: Boolean,
    draftsSelected: Boolean = false,
    pinnedChannelIds: Set<String> = emptySet()
): RaftHomeSidebarSelection =
    when {
        searchSelected -> RaftHomeSidebarSelection(topAction = RaftHomeSidebarTopSelection.Search)
        activitySelected -> RaftHomeSidebarSelection(topAction = RaftHomeSidebarTopSelection.Activity)
        savedSelected -> RaftHomeSidebarSelection(topAction = RaftHomeSidebarTopSelection.Saved)
        draftsSelected -> RaftHomeSidebarSelection(topAction = RaftHomeSidebarTopSelection.Drafts)
        selectedChannelId != null -> {
            val section =
                selectedConversationSection
                    ?: homeConversationSectionForSelection(
                        selectedChannelId = selectedChannelId,
                        channels = channels,
                        directMessages = directMessages,
                        pinnedChannelIds = pinnedChannelIds
                    )
            RaftHomeSidebarSelection(
                conversationId = selectedChannelId,
                conversationSection = section
            )
        }
        else -> RaftHomeSidebarSelection()
    }

internal fun homeConversationSectionForSelection(
    selectedChannelId: String,
    channels: List<RaftHomeConversationItem>,
    directMessages: List<RaftHomeConversationItem>,
    pinnedChannelIds: Set<String> = emptySet()
): RaftHomeConversationSection? {
    // #211: a pinned id should always resolve to the Pinned section, even
    // if it is still present in the raw `channels` / `directMessages` lists
    // (server returns the full set, the visual layer hides the original
    // copies). Otherwise the section-aware selection would point at the
    // Channel / JointChannel / DirectMessage row and the Pinned row would
    // not be highlighted, leaving the user with two un-highlighted sections
    // and one phantom highlight in the original section.
    if (selectedChannelId in pinnedChannelIds) {
        return RaftHomeConversationSection.Pinned
    }
    val channel = channels.firstOrNull { it.id == selectedChannelId }
    if (channel != null) {
        return if (channel.isHomeExternalSectionChannel()) {
            RaftHomeConversationSection.JointChannel
        } else {
            RaftHomeConversationSection.Channel
        }
    }
    val matchedDm = directMessages.firstOrNull { it.matchesSidebarSelection(selectedChannelId) }
    if (matchedDm != null) {
        if (
            matchedDm.id in pinnedChannelIds ||
                matchedDm.presenceMemberId?.takeIf { it.isNotBlank() }?.let { it in pinnedChannelIds } == true
        ) {
            return RaftHomeConversationSection.Pinned
        }
        return RaftHomeConversationSection.DirectMessage
    }
    return null
}

internal fun RaftHomeConversationItem.homeChannelKind(): String =
    when (parseConversationKindOrNull(kind)) {
        ConversationKind.DirectMessage -> RaftThreadSurfaceKind.DirectMessage
        ConversationKind.Joint -> JointChannelKindWireValue
        else -> {
            channelType?.takeIf { it.isNotBlank() }?.lowercase()
                ?: kind.lowercase()
        }
    }

/** "Copy channel name" is offered for public, private and joint channels: not DMs, lounges, threads or tasks. */
internal fun RaftHomeConversationItem.homeConversationCanCopyName(): Boolean =
    agentLounge == null &&
        name.isNotBlank() &&
        when (parseConversationKindOrNull(kind)) {
            ConversationKind.Channel, ConversationKind.Joint -> true
            else -> false
        }

internal fun RaftHomeConversationItem.isDirectMessageConversation(): Boolean =
    parseConversationKindOrNull(kind) == ConversationKind.DirectMessage

internal fun RaftHomeConversationItem.homeChannelSymbol(): String =
    homeChannelKind().toRaftChannelSymbol()

/**
 * Row glyph symbol from the one chooser ([raftChannelRecordKindGlyph], web channelKindIcon.tsx): the
 * globe for a regular channel readable on the server's live public page, the Slack mark for a
 * channel connected to Slack, two people for one with people from outside, else the kind's own.
 * Interaction identities keep using the plain [homeChannelSymbol] so they never change with it.
 */
internal fun RaftHomeConversationItem.homeChannelSymbol(serverPublicPageLive: Boolean): String {
    val type = homeChannelKind()
    return raftChannelRecordKindGlyph(
        channelType = type,
        onPublicPage =
            channelOnPublicPage(
                serverPublicPageLive = serverPublicPageLive,
                channelKind = type,
                guestVisible = guestVisible,
                archived = archived,
            ),
        hasExternalRelation = hasExternalRelation,
        bridgeProvider = bridgeProvider,
    ).symbol
}

/**
 * The row sits in the External section, not in Channels (web sidebarChannelVisibility.ts
 * `isSidebarExternalSectionChannel`, botiverse/slock #16042): a joint or external channel, or one
 * connected to Slack ([isRaftExternalSectionChannel]). The sidebar, the server drawer, the selected
 * row's section and Move to section all place a channel by it.
 */
internal fun RaftHomeConversationItem.isHomeExternalSectionChannel(): Boolean =
    !isDirectMessageConversation() && isRaftExternalSectionChannel(homeChannelKind(), hasExternalRelation, bridgeProvider)

/**
 * Web `sidebarChannelVisibility.ts` `filterSidebarChannelsByMembership`: when "Joined channels
 * only" is enabled, regular Channels list only joined channels.
 */
internal fun filterHomeSidebarRegularChannels(
    channels: List<RaftHomeConversationItem>,
    joinedChannelsOnly: Boolean,
): List<RaftHomeConversationItem> =
    if (joinedChannelsOnly) channels.filter { it.joined } else channels

/**
 * Web `useSidebarItems.ts` `orderedJointChannels`: when "Joined channels only" is enabled, an
 * unjoined Slack-bridged channel is hidden while channels with external members (joint channels
 * or channels with `hasExternalRelation`) stay visible.
 */
internal fun filterHomeSidebarExternalChannels(
    channels: List<RaftHomeConversationItem>,
    joinedChannelsOnly: Boolean,
): List<RaftHomeConversationItem> =
    if (joinedChannelsOnly) {
        channels.filter { it.joined || isRaftExternalMembersChannel(it.homeChannelKind(), it.hasExternalRelation) }
    } else {
        channels
    }

/**
 * The same row glyph symbol for a Home snapshot channel row ([raftChannelKindGlyph]), so other
 * surfaces (Activity, drafts) pick exactly the icon the Home sidebar draws.
 */
internal fun HomeChannelRow.homeChannelSymbol(serverPublicPageLive: Boolean): String =
    raftChannelKindGlyph(serverPublicPageLive).symbol

internal fun String?.toRaftChannelSymbol(): String =
    raftChannelKindGlyph(this).symbol

internal fun RaftHomeSidebarSelection.sectionSelection(
    section: RaftHomeConversationSection
): RaftHomeSectionSelection =
    RaftHomeSectionSelection(
        section = section,
        selectedId = conversationId.takeIf { conversationSection == section }
    )

internal fun RaftHomeSectionSelection.selects(id: String): Boolean =
    selectedId == id

internal fun List<RaftHomeConversationItem>.sortedForSidebar(
    mode: RaftSidebarSortMode,
    pinnedFirstId: String? = null,
    label: (RaftHomeConversationItem) -> String
): List<RaftHomeConversationItem> {
    if (mode == RaftSidebarSortMode.Manual) return withPinnedFirst(pinnedFirstId)
    val pinned = pinnedFirstId?.let { id -> firstOrNull { it.id == id } }
    val sortable = pinned?.let { item -> filterNot { it.id == item.id } } ?: this
    val sorted =
        when (mode) {
            RaftSidebarSortMode.Manual -> sortable
            RaftSidebarSortMode.Recent ->
                sortable.sortedWith(
                    compareByDescending<RaftHomeConversationItem> {
                        parseRaftTimestampEpochMillisOrNull(it.lastMessageAt ?: it.createdAt) ?: Long.MIN_VALUE
                    }.thenBy { label(it).trim().lowercase() }.thenBy { it.id }
                )
            RaftSidebarSortMode.Az ->
                sortable.sortedWith(compareBy<RaftHomeConversationItem> { label(it).trim().lowercase() }.thenBy { it.id })
        }
    return if (pinned != null) listOf(pinned) + sorted else sorted
}

internal fun List<RaftHomeConversationItem>.orderedBySidebarIds(
    order: List<String>,
    pinnedFirstId: String? = null
): List<RaftHomeConversationItem> {
    if (isEmpty()) return this
    if (order.isEmpty()) return distinctBy { it.id }.withPinnedFirst(pinnedFirstId)
    val byId = associateBy { it.id }
    val ordered = LinkedHashMap<String, RaftHomeConversationItem>()
    pinnedFirstId?.let { id ->
        byId[id]?.let { ordered[it.id] = it }
    }
    order.forEach { id ->
        if (id == pinnedFirstId) return@forEach
        byId[id]?.let { ordered[it.id] = it }
    }
    forEach { item ->
        if (!ordered.containsKey(item.id)) {
            ordered[item.id] = item
        }
    }
    return ordered.values.toList()
}

private fun List<RaftHomeConversationItem>.withPinnedFirst(pinnedFirstId: String?): List<RaftHomeConversationItem> {
    if (pinnedFirstId.isNullOrBlank() || size < 2 || firstOrNull()?.id == pinnedFirstId) return this
    val pinned = firstOrNull { it.id == pinnedFirstId } ?: return this
    return listOf(pinned) + filterNot { it.id == pinnedFirstId }
}

internal fun List<RaftHomeConversationItem>.withoutSidebarPinnedItem(
    pinnedFirstId: String?
): List<RaftHomeConversationItem> {
    if (pinnedFirstId.isNullOrBlank()) return this
    return filterNot { it.id == pinnedFirstId }
}

internal fun homeServerDrawerRows(
    sections: List<RaftHomeServerDrawerSection>
): List<RaftHomeServerDrawerRow> =
    buildList {
        sections.forEach { drawerSection ->
            val serverId = drawerSection.server.id
            add(RaftHomeServerDrawerRow.ServerHeader(drawerSection))
            if (!drawerSection.expanded) return@forEach

            val hasCache = drawerSection.channels.isNotEmpty() || drawerSection.directMessages.isNotEmpty()
            if (!hasCache && drawerSection.status in setOf(HomeServerDrawerLoadStatus.Unloaded, HomeServerDrawerLoadStatus.Loading)) {
                repeat(3) { index -> add(RaftHomeServerDrawerRow.Skeleton(serverId, index)) }
                return@forEach
            }

            val hiddenDmIds = drawerSection.hiddenDmIds.toSet()
            val visibleDms =
                drawerSection.directMessages
                    .orderedBySidebarIds(drawerSection.dmOrder)
                    .filter { dm -> dm.id !in hiddenDmIds || dm.homeConversationBadgeProjection().hasUnread }
                    .sortedForSidebar(RaftSidebarSortMode.fromWireValue(drawerSection.dmSortMode)) { it.name }
            val regularChannels =
                drawerSection.channels
                    .filter { !it.isHomeExternalSectionChannel() }
                    .orderedBySidebarIds(drawerSection.channelOrder)
                    .sortedForSidebar(RaftSidebarSortMode.fromWireValue(drawerSection.channelSortMode)) { it.name }
            val jointChannels =
                drawerSection.channels
                    .filter { it.isHomeExternalSectionChannel() }
                    .orderedBySidebarIds(drawerSection.channelOrder)
                    .sortedForSidebar(RaftSidebarSortMode.fromWireValue(drawerSection.channelSortMode)) { it.name }
            val pinned =
                pinnedRowsForSidebar(
                    channels = drawerSection.channels,
                    directMessages = drawerSection.directMessages,
                    pinnedIds = drawerSection.pinnedChannelIds,
                    pinnedAgentIds = drawerSection.pinnedAgentIds,
                    pinnedOrder = drawerSection.pinnedOrder,
                    typedPinnedItems = drawerSection.pinnedItems,
                    pinnedMemberProfileResolver = { null },
                    mode = RaftSidebarSortMode.fromWireValue(drawerSection.pinnedSortMode)
                ).mapNotNull { it.conversation }

            fun appendConversationSection(
                section: RaftHomeConversationSection,
                items: List<RaftHomeConversationItem>
            ) {
                if (items.isEmpty()) return
                add(RaftHomeServerDrawerRow.SectionHeader(serverId, section, items.size))
                items.forEach { item -> add(RaftHomeServerDrawerRow.Conversation(serverId, section, item)) }
            }

            appendConversationSection(RaftHomeConversationSection.Pinned, pinned)
            appendConversationSection(RaftHomeConversationSection.Channel, regularChannels)
            appendConversationSection(RaftHomeConversationSection.JointChannel, jointChannels)
            appendConversationSection(RaftHomeConversationSection.DirectMessage, visibleDms)

            if (drawerSection.status in setOf(HomeServerDrawerLoadStatus.ErrorEmpty, HomeServerDrawerLoadStatus.ErrorWithCache)) {
                add(
                    RaftHomeServerDrawerRow.Error(
                        serverId = serverId,
                        code = drawerSection.errorCode ?: "home_network",
                        hasCache = hasCache
                    )
                )
            }
        }
    }

internal fun homeServerDrawerWidth(maxWidth: Dp, maxHeight: Dp): Dp =
    minOf(
        maxWidth *
            if (maxWidth > maxHeight) {
                HomeServerDrawerLandscapeWidthFraction
            } else {
                HomeServerDrawerWidthFraction
            },
        HomeServerDrawerMaxWidth
    )

internal fun shouldDismissHomeServerDrawerOnSwipe(
    horizontalDragDp: Float,
    thresholdDp: Float = HomeServerDrawerSwipeDismissThreshold.value
): Boolean = horizontalDragDp <= -thresholdDp

/** Web ServerSwitcherMenu: `opacity-60` on the server list while a switch is pending. */
internal const val HomeServerSwitchPendingAlpha = 0.6f

/** Whether the server lists (Home switcher, server panel) wait on a switch: dimmed, no taps or drags. */
internal fun homeServerSwitchListPending(pendingServerId: String?): Boolean = !pendingServerId.isNullOrBlank()

internal fun List<String>.moveItem(id: String, toIndex: Int): List<String> {
    val fromIndex = indexOf(id)
    if (fromIndex < 0 || toIndex !in indices || fromIndex == toIndex) return this
    val mutable = toMutableList()
    val item = mutable.removeAt(fromIndex)
    mutable.add(toIndex.coerceIn(0, mutable.size), item)
    return mutable
}

/** A visible sort-overlay row's laid-out vertical bounds, in viewport space. */
internal data class RaftSortRowBounds(val index: Int, val top: Float, val size: Float)

/**
 * Resolve which list index the finger is over, in CONTENT space. [pointerY] is
 * the finger's viewport Y; [rows] are the currently visible rows (their tops
 * move as the list scrolls, so the same finger Y maps to a new index after an
 * auto-scroll — this is what keeps drag + auto-scroll consistent). Above the
 * first visible row clamps to it; below the last clamps to it; result is
 * clamped to [0, lastIndex].
 */
internal fun resolveSortTargetIndex(
    pointerY: Float,
    rows: List<RaftSortRowBounds>,
    lastIndex: Int
): Int {
    if (rows.isEmpty() || lastIndex < 0) return 0
    val sorted = rows.sortedBy { it.index }
    val first = sorted.first()
    val last = sorted.last()
    val raw =
        when {
            pointerY <= first.top -> first.index
            pointerY >= last.top + last.size -> last.index
            // Rows are laid out with spacing between them: a pointer inside the
            // gap between two rows belongs to the next row down. "First row whose
            // bottom edge is below the pointer" covers both cases; the old
            // strict-containment check missed the gaps and fell back to the last
            // visible row, snapping the insertion indicator to the end whenever
            // the finger crossed a gap (task #356 device feedback).
            else -> sorted.first { pointerY < it.top + it.size }.index
        }
    return raw.coerceIn(0, lastIndex)
}

internal fun resolveSortAutoScrollDelta(
    pointerY: Float,
    viewportStart: Float,
    viewportEnd: Float,
    edgeScrollZone: Float,
    edgeScrollStep: Float,
    canScrollBackward: Boolean,
    canScrollForward: Boolean
): Float {
    if (viewportEnd <= viewportStart || edgeScrollZone <= 0f || edgeScrollStep <= 0f) return 0f
    return when {
        pointerY < viewportStart + edgeScrollZone && canScrollBackward -> -edgeScrollStep
        pointerY > viewportEnd - edgeScrollZone && canScrollForward -> edgeScrollStep
        else -> 0f
    }
}

internal fun resolveSortDraggedRowTop(
    pointerY: Float,
    viewportStart: Float,
    viewportEnd: Float,
    rowSize: Float
): Float {
    // The raw pointer remains unbounded for edge auto-scroll; only the floating
    // copy is clamped so it cannot stretch a Kuikly host past the list viewport.
    if (viewportEnd <= viewportStart || rowSize <= 0f) return viewportStart
    val maxTop = viewportEnd - rowSize
    if (maxTop <= viewportStart) return viewportStart
    return (pointerY - rowSize / 2f).coerceIn(viewportStart, maxTop)
}

internal fun resolveSortAutoScrollStepPx(
    edgeScrollSpeedPxPerSec: Float,
    frameDeltaNanos: Long
): Float {
    if (!edgeScrollSpeedPxPerSec.isFinite() || edgeScrollSpeedPxPerSec <= 0f || frameDeltaNanos <= 0L) return 0f
    val dtSeconds = (frameDeltaNanos / 1_000_000_000f).coerceIn(0f, RaftSortEdgeScrollMaxFrameDeltaSeconds)
    return edgeScrollSpeedPxPerSec * dtSeconds
}

private suspend fun runRaftSortAutoScrollLoop(
    listState: LazyListState,
    isDragging: () -> Boolean,
    pointerViewportY: () -> Float,
    edgeScrollZonePx: Float,
    edgeScrollSpeedPxPerSec: Float,
    onScrolled: (delta: Float, consumed: Float) -> Unit
) {
    var previousFrameNanos = withFrameNanos { it }
    while (isDragging()) {
        val currentFrameNanos = withFrameNanos { it }
        if (!isDragging()) break
        val stepPx = resolveSortAutoScrollStepPx(edgeScrollSpeedPxPerSec, currentFrameNanos - previousFrameNanos)
        previousFrameNanos = currentFrameNanos
        val info = listState.layoutInfo
        val delta =
            resolveSortAutoScrollDelta(
                pointerY = pointerViewportY(),
                viewportStart = info.viewportStartOffset.toFloat(),
                viewportEnd = info.viewportEndOffset.toFloat(),
                edgeScrollZone = edgeScrollZonePx,
                edgeScrollStep = stepPx,
                canScrollBackward = listState.canScrollBackward,
                canScrollForward = listState.canScrollForward
            )
        if (delta != 0f) {
            val consumed = listState.dispatchRawDelta(delta)
            onScrolled(delta, consumed)
        }
    }
}

/**
 * Reconstruct the Pinned section from raw `pinnedChannelIds`, `pinnedAgentIds`,
 * and `pinnedOrder`
 * (server side `SettingsServerSidebarOrderSnapshot`).
 *
 * Manual mode: items in `pinnedOrder` (drop unknown ids), then any remaining
 * pinned ids not present in `pinnedOrder` appended in input order.
 * Recent mode: sorted by `lastMessageAt ?: createdAt` desc, then name.
 * A-Z mode: sorted by display name asc.
 *
 * Items must be present in either `channels` (regular or joint) or
 * `directMessages`; pinned ids that no longer exist are dropped. Agent ids
 * are resolved to their corresponding agent DM row through the row's
 * `presenceMemberId`, matching React's `pinnedAgentIds -> agentDmById` path.
 */
internal data class RaftHomePinnedMemberItem(
    val identity: MemberDetailIdentity,
    val name: String,
    val description: String? = null,
    val avatarLabel: String
)

internal fun MemberProfile.toRaftHomePinnedMemberItem(): RaftHomePinnedMemberItem? {
    if (kind == MemberKind.System) return null
    return RaftHomePinnedMemberItem(
        identity = MemberDetailIdentity(id, kind, serverId),
        name = displayName.ifBlank { handle.ifBlank { id.value } },
        description = handle.takeIf { it.isNotBlank() }?.let { "@$it" },
        avatarLabel = avatarLabel.ifBlank { displayName.ifBlank { handle }.toRaftAvatarLabel() }
    )
}

internal data class RaftHomePinnedRow(
    val key: String,
    val conversation: RaftHomeConversationItem? = null,
    val member: RaftHomePinnedMemberItem? = null
) {
    val sortLabel: String = conversation?.name ?: member?.name.orEmpty()
    val sortTimestamp: String? = conversation?.lastMessageAt ?: conversation?.createdAt
}

internal sealed interface RaftHomePinnedClickTarget {
    data class Conversation(val conversationId: String) : RaftHomePinnedClickTarget

    data class Member(val identity: MemberDetailIdentity) : RaftHomePinnedClickTarget
}

internal fun RaftHomePinnedRow.clickTarget(): RaftHomePinnedClickTarget? =
    conversation?.let { RaftHomePinnedClickTarget.Conversation(it.id) }
        ?: member?.let { RaftHomePinnedClickTarget.Member(it.identity) }

internal fun RaftHomePinnedRow.supportsLongPress(): Boolean = conversation != null || member != null

internal fun RaftHomePinnedRow.toSidebarSortItem(): RaftHomeConversationItem? =
    conversation ?: member?.let { pinnedMember ->
        RaftHomeConversationItem(
            id = pinnedMember.identity.memberId.value,
            name = pinnedMember.name,
            kind = RaftThreadSurfaceKind.DirectMessage,
            channelType = "dm",
            description = pinnedMember.description,
            avatarLabel = pinnedMember.avatarLabel,
            peerType = pinnedMember.identity.kind.memberKindWireValue(),
            presenceMemberId = pinnedMember.identity.memberId.value
        )
    }

internal fun pinnedItemsForSidebar(
    channels: List<RaftHomeConversationItem>,
    directMessages: List<RaftHomeConversationItem>,
    pinnedIds: List<String>,
    pinnedAgentIds: List<String> = emptyList(),
    pinnedOrder: List<String>,
    mode: RaftSidebarSortMode
): List<RaftHomeConversationItem> =
    pinnedRowsForSidebar(
        channels = channels,
        directMessages = directMessages,
        pinnedIds = pinnedIds,
        pinnedAgentIds = pinnedAgentIds,
        pinnedOrder = pinnedOrder,
        mode = mode
    ).mapNotNull { it.conversation }

/**
 * Projects only the pinned human/agent member profiles that Home's Pinned section may resolve,
 * deduplicating unrelated channel-member slice updates and deferring updates while Home is
 * scrolling (#wg-mobile-feedback:#271).
 */
@Composable
internal fun rememberPinnedMemberProfileResolver(
    serverMembersStore: SharedServerMembersStore?,
    serverId: ServerId,
    pinnedItems: List<SettingsServerSidebarPinnedItem>,
): (String) -> RaftHomePinnedMemberItem? {
    val pinnedMemberIds =
        remember(pinnedItems) {
            pinnedItems
                .asSequence()
                .filter { item ->
                    val kind = item.kind.trim().lowercase()
                    kind == "agent" || kind == "human"
                }
                .map { it.id.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
        }
    fun projectPinned(state: build.raft.app.data.SharedServerMembersState): Map<String, RaftHomePinnedMemberItem> =
        buildMap(pinnedMemberIds.size) {
            pinnedMemberIds.forEach { memberId ->
                state.memberProfile(serverId, memberId)
                    ?.toRaftHomePinnedMemberItem()
                    ?.let { put(memberId, it) }
            }
        }
    val initialProfiles =
        remember(serverMembersStore, serverId, pinnedMemberIds) {
            if (serverMembersStore == null || pinnedMemberIds.isEmpty()) {
                emptyMap()
            } else {
                projectPinned(serverMembersStore.state.value)
            }
        }
    val profilesState =
        remember(serverMembersStore, serverId, pinnedMemberIds) {
            mutableStateOf(initialProfiles)
        }
    LaunchedEffect(serverMembersStore, serverId, pinnedMemberIds) {
        if (serverMembersStore == null || pinnedMemberIds.isEmpty()) {
            profilesState.value = emptyMap()
            return@LaunchedEffect
        }
        serverMembersStore.state
            .map(::projectPinned)
            .distinctUntilChanged()
            .dropWhile { it == initialProfiles }
            .deferWhile(RaftScrollFrameSignal.homeScrolling)
            .collect { profilesState.value = it }
    }
    val profiles = profilesState.value
    return remember(profiles) { { memberId -> profiles[memberId] } }
}

/** Conversation ids the Pinned section renders; they leave their system section (web parity). */
internal fun List<RaftHomePinnedRow>.sidebarPinnedConversationIds(): Set<String> =
    mapNotNullTo(HashSet()) { row -> row.conversation?.id }

internal fun pinnedRowsForSidebar(
    channels: List<RaftHomeConversationItem>,
    directMessages: List<RaftHomeConversationItem>,
    pinnedIds: List<String>,
    pinnedAgentIds: List<String> = emptyList(),
    pinnedOrder: List<String>,
    typedPinnedItems: List<SettingsServerSidebarPinnedItem> = emptyList(),
    pinnedMemberProfileResolver: (String) -> RaftHomePinnedMemberItem? = { null },
    mode: RaftSidebarSortMode
): List<RaftHomePinnedRow> {
    val byId: Map<String, RaftHomeConversationItem> = buildMap {
        channels.forEach { put(it.id, it) }
        directMessages.forEach { put(it.id, it) }
        directMessages.forEach { dm ->
            if (dm.peerType.homeDmPeerMemberKindOrNull() != null) {
                dm.presenceMemberId?.takeIf { it.isNotBlank() }?.let { put(it, dm) }
            }
        }
    }
    val typedRows =
        typedPinnedItems.mapNotNull { item ->
            val kind = item.kind.trim().lowercase()
            val id = item.id.trim()
            when (kind) {
                "channel" ->
                    byId[id]?.let { RaftHomePinnedRow(key = "channel:$id", conversation = it) }
                "agent", "human" -> {
                    val pinnedMemberKind = kind.projectedMemberKindOrNull()
                    val conversation =
                        directMessages.firstOrNull { dm ->
                            dm.presenceMemberId == id &&
                                pinnedMemberKind != null &&
                                dm.peerType.homeDmPeerMemberKindOrNull() == pinnedMemberKind
                        } ?: byId[id]?.takeIf { dm ->
                            dm.isDirectMessageConversation() &&
                                pinnedMemberKind != null &&
                                dm.peerType.homeDmPeerMemberKindOrNull() == pinnedMemberKind
                        }
                    if (conversation != null) {
                        RaftHomePinnedRow(key = "$kind:$id", conversation = conversation)
                    } else {
                        pinnedMemberProfileResolver(id)
                            ?.takeIf { it.identity.kind == pinnedMemberKind }
                            ?.let { member -> RaftHomePinnedRow(key = "$kind:$id", member = member) }
                    }
                }
                else -> null
            }
        }.distinctBy { row -> row.conversation?.id ?: row.member?.identity?.memberId?.value ?: row.key }
    if (typedRows.isNotEmpty()) {
        return typedRows.sortedPinnedRows(mode)
    }
    if (pinnedIds.isEmpty() && pinnedAgentIds.isEmpty()) return emptyList()
    val allPinnedIds = (pinnedIds + pinnedAgentIds).distinct()
    val pinnedSet = allPinnedIds.toSet()
    val existingPinned = allPinnedIds.mapNotNull { byId[it] }.distinctBy { it.id }
    return when (mode) {
        RaftSidebarSortMode.Manual -> {
            val ordered = LinkedHashMap<String, RaftHomePinnedRow>()
            pinnedOrder.forEach { id ->
                byId[id]?.takeIf { id in pinnedSet }?.let { ordered.put(it.id, RaftHomePinnedRow(key = id, conversation = it)) }
            }
            existingPinned.forEach { item ->
                if (!ordered.containsKey(item.id)) {
                    ordered.put(item.id, RaftHomePinnedRow(key = item.id, conversation = item))
                }
            }
            ordered.values.toList()
        }
        RaftSidebarSortMode.Recent ->
            existingPinned.sortedWith(
                compareByDescending<RaftHomeConversationItem> {
                    parseRaftTimestampEpochMillisOrNull(it.lastMessageAt ?: it.createdAt) ?: Long.MIN_VALUE
                }.thenBy { it.name.trim().lowercase() }.thenBy { it.id }
            ).map { RaftHomePinnedRow(key = it.id, conversation = it) }
        RaftSidebarSortMode.Az ->
            existingPinned.sortedWith(
                compareBy<RaftHomeConversationItem> { it.name.trim().lowercase() }.thenBy { it.id }
            ).map { RaftHomePinnedRow(key = it.id, conversation = it) }
    }
}

/** task #512: custom section header label — emoji prefix when one is set. */
internal fun SettingsServerSidebarCustomSection.sidebarSectionHeaderLabel(): String =
    emoji?.takeIf { it.isNotBlank() }?.let { "$it $name" } ?: name

internal data class RaftHomeCustomSectionRows(
    val section: SettingsServerSidebarCustomSection,
    val items: List<RaftHomeConversationItem>
)

/**
 * task #512: resolve custom-section placements to conversation rows, in
 * sectionOrder order. Mirrors web Sidebar.tsx `customSectionItems`: placements
 * resolve channels and DM channels by id (kind "channel") or agent-peer DMs by
 * member id (kind "agent"); pinned conversations stay in the pinned section
 * (the two stay mutually exclusive); every custom section is listed, empty
 * ones too (web renders them with a "No conversations" hint); each section's
 * items follow its own sort mode.
 */
internal fun sidebarCustomSectionRows(
    channels: List<RaftHomeConversationItem>,
    directMessages: List<RaftHomeConversationItem>,
    customSections: List<SettingsServerSidebarCustomSection>,
    sectionOrder: List<String>,
    sectionPlacements: List<SettingsServerSidebarSectionPlacement>,
    pinnedConversationIds: Set<String>
): List<RaftHomeCustomSectionRows> {
    val normalizedSections = normalizeSidebarCustomSections(customSections)
    if (normalizedSections.isEmpty()) return emptyList()
    val sectionById = normalizedSections.associateBy { it.id }
    val conversationById = buildMap {
        channels.forEach { put(it.id, it) }
        directMessages.forEach { put(it.id, it) }
    }
    val agentDmByMemberId =
        buildMap<String, RaftHomeConversationItem> {
            directMessages.forEach { dm ->
                val memberId = dm.presenceMemberId?.takeIf { it.isNotBlank() } ?: return@forEach
                if (dm.peerType.equals(SIDEBAR_SECTION_ITEM_KIND_AGENT, ignoreCase = true) && !containsKey(memberId)) {
                    put(memberId, dm)
                }
            }
        }
    val livePlacements =
        normalizeSidebarSectionPlacements(sectionPlacements.filter { it.sectionId in sectionById })
    // When an agent DM carries both a canonical `agent:<memberId>` placement
    // (pointing to a live custom section) and a legacy `channel:<dmId>` placement,
    // ignore the legacy alias so the canonical `agent:` entry keeps its section
    // and manual position (or pinning exclusion) without emitting the conversation twice.
    val canonicalAgentDmConversationIds =
        buildSet {
            livePlacements.forEach { placement ->
                if (placement.kind != SIDEBAR_SECTION_ITEM_KIND_AGENT) return@forEach
                val conversation = agentDmByMemberId[placement.id] ?: return@forEach
                add(conversation.id)
            }
        }
    val seenConversationIds = HashSet<String>()
    val itemsBySection = LinkedHashMap<String, MutableList<RaftHomeConversationItem>>()
    livePlacements.sortedBy { it.position }.forEach { placement ->
        val section = sectionById[placement.sectionId] ?: return@forEach
        val conversation =
            when (placement.kind) {
                SIDEBAR_SECTION_ITEM_KIND_CHANNEL ->
                    conversationById[placement.id]?.takeUnless { it.id in canonicalAgentDmConversationIds }
                SIDEBAR_SECTION_ITEM_KIND_AGENT -> agentDmByMemberId[placement.id]
                else -> null
            } ?: return@forEach
        val isPinned =
            conversation.id in pinnedConversationIds ||
                placement.id in pinnedConversationIds ||
                (conversation.peerType.equals(SIDEBAR_SECTION_ITEM_KIND_AGENT, ignoreCase = true) &&
                    conversation.presenceMemberId in pinnedConversationIds)
        if (isPinned) return@forEach
        if (!seenConversationIds.add(conversation.id)) return@forEach
        itemsBySection.getOrPut(section.id) { mutableListOf() } += conversation
    }
    return normalizeSidebarSectionOrder(sectionOrder, normalizedSections)
        .mapNotNull { sectionId ->
            val section = sectionById[sectionId] ?: return@mapNotNull null
            val items = itemsBySection[sectionId].orEmpty()
            RaftHomeCustomSectionRows(
                section = section,
                items = items.sortedForSidebar(RaftSidebarSortMode.fromWireValue(section.sortMode)) { it.name }
            )
        }
}

/**
 * Conversation ids rendered in live custom sections; they leave their default
 * system section (analogous to [sidebarPinnedConversationIds]), so orphaned or
 * skipped placements can never hide a conversation from every section.
 */
internal fun List<RaftHomeCustomSectionRows>.sidebarCustomShownConversationIds(): Set<String> {
    val rows = this
    return buildSet {
        rows.forEach { sectionRows ->
            sectionRows.items.forEach { add(it.id) }
        }
    }
}

private fun String?.homeDmPeerMemberKindOrNull(): MemberKind? =
    parsedMemberKindOrNull(MemberKindWireContract.InternalActor)
        ?: projectedMemberKindOrNull()?.takeIf { it != MemberKind.System }

private fun List<RaftHomePinnedRow>.sortedPinnedRows(mode: RaftSidebarSortMode): List<RaftHomePinnedRow> =
    when (mode) {
        RaftSidebarSortMode.Manual -> this
        RaftSidebarSortMode.Recent ->
            sortedWith(
                compareByDescending<RaftHomePinnedRow> {
                    parseRaftTimestampEpochMillisOrNull(it.sortTimestamp) ?: Long.MIN_VALUE
                }.thenBy { it.sortLabel.trim().lowercase() }.thenBy { it.key }
            )
        RaftSidebarSortMode.Az ->
            sortedWith(compareBy<RaftHomePinnedRow> { it.sortLabel.trim().lowercase() }.thenBy { it.key })
    }
/**
 * Live Home freshness catch-up indicator flow provided by AppShell and collected exclusively
 * inside [HomeScreenHeaderSlot] so catch-up start/stop flips never recompose [SharedHomeScreen],
 * [HomeScreenPayload], or the Home conversation list (#proj-mobile:#687).
 */
internal val LocalHomeHeaderCatchUpFlow =
    compositionLocalOf<kotlinx.coroutines.flow.StateFlow<Boolean>?> { null }

@Composable
private fun HomeScreenHeaderSlot(
    currentServerId: String,
    currentServerName: String,
    currentHomeHeaderServer: RaftServerSwitcherItem,
    serverSwitcherInTopBar: Boolean,
    nativeHomeHead: Boolean,
    homeServerAvatarEnabled: Boolean,
    serverSwitcherHasOtherUnread: Boolean,
    serverSwitcherExpanded: Boolean,
    visibleNotifications: List<RaftHomeNotificationItem>,
    notificationCenterExpanded: Boolean,
    headerSyncUpdating: Boolean,
    showLoadingSkeletons: Boolean,
    pullRefreshing: Boolean,
    topSafeArea: Dp,
    bellInColumn: Boolean,
    onServerBadgeClickWithDismiss: () -> Unit,
    onNotificationToggle: () -> Unit,
    onTitleBlankClick: () -> Unit,
) {
    val catchUpFlow = LocalHomeHeaderCatchUpFlow.current
    val catchUpInFlight =
        if (catchUpFlow != null) {
            catchUpFlow.collectAsState().value
        } else {
            false
        }
    val homeHeaderStatus =
        rememberRaftHeaderSyncStatusUi(
            serverId = currentServerId,
            updating = (headerSyncUpdating || catchUpInFlight) && !showLoadingSkeletons,
            pullRefreshing = pullRefreshing,
        )
    if (!serverSwitcherInTopBar && nativeHomeHead) {
        // PROTOTYPE (native nav bar): the server switcher is the bar's title menu and
        // the bell its button; only the bar's space is kept here.
        HomeNativeNavBarHead(
            serverName = currentServerName,
            serverIdentity = currentHomeHeaderServer,
            hasOtherServerUnread = serverSwitcherHasOtherUnread,
            serverSwitcherOpen = serverSwitcherExpanded,
            notifications = visibleNotifications,
            headerStatus = homeHeaderStatus.text,
            headerStatusShowDelayMillis = homeHeaderStatus.showDelayMillis,
            topSafeArea = topSafeArea,
            onServerSwitcherToggle = onServerBadgeClickWithDismiss,
            onNotificationToggle = onNotificationToggle,
        )
    } else if (!serverSwitcherInTopBar) traceMarkdownSection(RaftHomeTraceNames.TITLEBAR_RENDER, visibleNotifications.size) {
        // Capture only (prototype off): the same title menu / bell actions in the
        // script bridge, so the capture script drives Home alike in both modes.
        if (LocalRaftNativeNavBarScript.current != null) {
            HomeNativeNavBarHead(
                serverName = currentServerName,
                serverIdentity = currentHomeHeaderServer,
                hasOtherServerUnread = serverSwitcherHasOtherUnread,
                serverSwitcherOpen = serverSwitcherExpanded,
                notifications = visibleNotifications,
                headerStatus = homeHeaderStatus.text,
                headerStatusShowDelayMillis = homeHeaderStatus.showDelayMillis,
                topSafeArea = topSafeArea,
                onServerSwitcherToggle = onServerBadgeClickWithDismiss,
                onNotificationToggle = onNotificationToggle,
            )
        }
        HomeTitlebar(
            serverName = currentServerName,
            serverIdentity = currentHomeHeaderServer.takeIf { homeServerAvatarEnabled },
            serverPublicPageLive = currentHomeHeaderServer.publicPageLive,
            hasOtherServerUnread = serverSwitcherHasOtherUnread,
            serverSwitcherOpen = serverSwitcherExpanded,
            notifications = visibleNotifications,
            notificationCenterExpanded = notificationCenterExpanded,
            headerStatus = homeHeaderStatus.text,
            headerStatusShowDelayMillis = homeHeaderStatus.showDelayMillis,
            topSafeArea = topSafeArea,
            bellInColumn = bellInColumn,
            onServerBadgeClick = onServerBadgeClickWithDismiss,
            onBlankClick = onTitleBlankClick,
            onNotificationToggle = onNotificationToggle,
        )
    }
    if (serverSwitcherInTopBar && !raftUnderAppShellTopBar()) {
        if (
            homeSidebarShowsStandaloneHeader(
                duoWideVerticalTabs =
                    LocalRaftDuoWideVerticalTabs.current || raftDuoWideUsesVerticalTabBar(navRailActive = true)
            )
        ) {
            // iPhone Duo's inner upright screen (raft-design #859): no top bar, so the sidebar has
            // its 56dp head with the destination's name, its seam on the rail header's.
            // The server switcher is the rail's tile, not this head.
            RaftTopPageHeader(
                title = stringResource(Res.string.tab_home),
                backgroundColor = RaftColor.Canvas,
                topSafeAreaOverride = topSafeArea,
                contentStartPadding = RaftMainTabHeaderStartPadding,
                titleStyle = RaftMainTabHeaderTitleStyle,
                headerStatus = homeHeaderStatus.text,
                headerStatusShowDelayMillis = homeHeaderStatus.showDelayMillis,
                onTitleClick = onTitleBlankClick,
                // Web Sidebar: with no top bar, who is working sits on the Chat sidebar's head
                // (raft-design people-and-agents/working-agents.md, "Where working shows").
                trailingContent = {
                    RaftWorkingNowSummary(onFrame = false, modifier = Modifier.offset(x = HomeWorkingNowContentInset))
                },
                showBodyTopBanner = false,
            )
        } else {
            // iPhone Duo inner landscape: the left Compose rail is replaced by the system vertical
            // tab bar, so there is no rail header seam to align with; keep only the top frame/safe
            // inset above Saved / Drafts / Channels so nothing clips into the top rounded corner.
            RaftStatusBarBackdropClaim(RaftColor.Canvas, enabled = topSafeArea > 0.dp)
            if (topSafeArea > 0.dp) {
                Spacer(Modifier.height(topSafeArea))
            }
        }
    }
}

/**
 * PROTOTYPE (native nav bar): Home's head on the host bar. The title is the server's name after
 * its avatar, with a chevron; a tap opens (or closes) the same server switcher every other Home
 * draws ([ServerSwitcherPanel], the web ServerSwitcherMenu): every server with its avatar,
 * `/slug` and Activity unread, the current one bold with the check, reordering, and Join
 * Community / Switch or Create Server / Invite Human. It used to be a system title menu, which
 * could show only the names and each count as an unlabeled subtitle. The bell is the trailing
 * button with the notification count; it toggles the same popover.
 */
@Composable
internal fun HomeNativeNavBarHead(
    serverName: String,
    serverIdentity: RaftServerSwitcherItem,
    hasOtherServerUnread: Boolean = false,
    serverSwitcherOpen: Boolean,
    notifications: List<RaftHomeNotificationItem>,
    headerStatus: String?,
    headerStatusShowDelayMillis: Long,
    topSafeArea: Dp,
    onServerSwitcherToggle: () -> Unit,
    onNotificationToggle: () -> Unit,
) {
    val visible = remember(notifications) { notifications.visibleHomeNotifications() }
    val unreadCount = visible.count { it.unread }
    val securityAlert = visible.hasHomeSecurityAlert()
    val bellLabel =
        if (securityAlert) {
            Res.string.home_notification_center_security_alert.format(listOf(visible.size)).localized()
        } else {
            stringResource(Res.string.home_notification_center_title)
        }
    val bell =
        RaftNativeNavBarAction(
            id = "home-bell",
            label = bellLabel,
            systemSymbol =
                when {
                    securityAlert -> "exclamationmark.shield.fill"
                    unreadCount == 0 -> "bell"
                    else -> "bell.badge"
                },
            onClick = onNotificationToggle,
            badge = unreadCount.takeIf { it > 0 },
            attention = securityAlert || (visible.hasUnreadHomeNotifications() && unreadCount == 0),
            // Security alerts swap to the warning shield icon; otherwise the Compose bell glyph.
            icon = if (securityAlert) RaftLucideIconName.ShieldAlert else RaftLucideIconName.Bell,
        )
    val leading = homeNativeNavBarServerLeading(serverIdentity, hasOtherServerUnread = hasOtherServerUnread)
    var nativeTitleImage by remember(leading) { mutableStateOf<RaftNativeTabBarAvatar?>(null) }
    val nativeStatusText = rememberRaftNativeHeaderStatusText(headerStatus, headerStatusShowDelayMillis)
    val drawn =
        raftNativeNavBarPublish(
            title = serverName,
            subtitle = null,
            actions = listOf(bell),
            extras =
                RaftNativeNavBarTitleExtras(
                    leading = leading,
                    status = nativeStatusText,
                    chevron = if (serverSwitcherOpen) RaftNativeNavBarTitleChevron.Up else RaftNativeNavBarTitleChevron.Down,
                ),
            onTitleClick = onServerSwitcherToggle,
            titleImage = nativeTitleImage,
        )
    val bridge = LocalRaftNativeNavBar.current
    if (drawn && bridge != null) {
        RaftNativeNavBarHeadSpacer(bridge = bridge, modifier = Modifier.fillMaxWidth(), liveTop = topSafeArea) {
            RaftNativeNavBarTitleImageCapture(leading) { nativeTitleImage = it }
        }
    }
}

/** The native Home title's server avatar: the switcher's tile (an http(s) image, else the initial). */
internal fun homeNativeNavBarServerLeading(
    server: RaftServerSwitcherItem,
    hasOtherServerUnread: Boolean = false,
): RaftNativeNavBarTitleLeading.Server {
    val presentation = server.toServerSwitcherAvatarPresentation()
    return RaftNativeNavBarTitleLeading.Server(
        label = presentation.fallbackLabel,
        imageUrl =
            presentation.avatarWireValue?.takeIf {
                it.startsWith("https://") || it.startsWith("http://") || it.isRelativeAppAvatarPath()
            },
        hasOtherServerUnread = hasOtherServerUnread,
    )
}

@Composable
private fun HomeTitlebar(
    serverName: String,
    serverIdentity: RaftServerSwitcherItem? = null,
    serverPublicPageLive: Boolean = false,
    hasOtherServerUnread: Boolean,
    serverSwitcherOpen: Boolean = false,
    notifications: List<RaftHomeNotificationItem>,
    notificationCenterExpanded: Boolean = false,
    headerStatus: String? = null,
    headerStatusShowDelayMillis: Long = RaftHeaderStatusTitleDefaults.ShowDelayMillis,
    topSafeArea: Dp,
    /** iPhone Duo: the bell is in the side column; the head is the switcher line on paper. */
    bellInColumn: Boolean = false,
    onServerBadgeClick: () -> Unit,
    onBlankClick: (() -> Unit)? = null,
    onNotificationToggle: () -> Unit
) {
    val background = if (bellInColumn) RaftColor.Canvas else RaftColor.Frame
    val headHeight = RaftTheme.controls.headHeight
    val topInsetOverlap = if (bellInColumn) raftHeadTopInsetOverlap(topSafeArea) else 0.dp
    val totalHeight = homeShellHeaderHeight(topSafeArea, topInsetOverlap, headHeight)
    val availableContentHeight = (totalHeight - RaftAppStroke.Thin).coerceAtLeast(0.dp)
    val contentHeight =
        if (bellInColumn && topInsetOverlap > 0.dp) {
            // Keep RaftWorkspaceButton at its full 36dp inside the Duo outer head (12dp top + 43dp + 1dp seam = 56dp).
            maxOf((headHeight - RaftAppStroke.Thin - topInsetOverlap).coerceAtLeast(0.dp), RaftTopBarDefaults.itemSize)
                .coerceAtMost(availableContentHeight)
        } else {
            (headHeight - RaftAppStroke.Default - topInsetOverlap).coerceAtLeast(0.dp)
        }
    val rowTopPadding =
        if (bellInColumn && topInsetOverlap > 0.dp) {
            (availableContentHeight - contentHeight).coerceAtLeast(0.dp)
        } else {
            topSafeArea
        }
    // raft-ui phone head: the frame layer (Source Yellow in light) with a 1dp seam. The seam is
    // flattened onto the canvas like RaftTopPageHeader's, so it reads the same grey on every tab
    // (an alpha seam over the yellow frame came out yellow-brown).
    // The frame runs up under the status bar: the host's status bar icons follow it.
    RaftStatusBarBackdropClaim(background, enabled = topSafeArea > 0.dp)
    // Web names (`data-slot`/`data-testid`) on the head's parts, for the visual-testing component comparison.
    Box(modifier = Modifier.raftSlot("panel-section-header").fillMaxWidth().height(totalHeight).background(background)) {
        // Beside the Duo side column the switcher line is the page's first line, on paper, with the
        // same seam as every top-level head.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(RaftAppStroke.Thin)
                .background(RaftColor.BorderSeam.compositeOver(RaftColor.Canvas))
                .align(Alignment.BottomCenter)
        )
        androidx.compose.foundation.layout.Row(
            modifier =
                Modifier
                    .padding(top = rowTopPadding)
                    .height(contentHeight)
                    // The frame runs edge to edge; the identity and bell stay in the safe area.
                    .raftSafeAreaHorizontalPadding()
                    .padding(horizontal = RaftAppSpacing.Md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // The header always shows the identity cluster (avatar tile, name, chevron). Before
            // the server identity loads (cold start, fixtures) it is built from the name alone.
            HomeServerIdentityCluster(
                server = homeTitlebarServerIdentity(serverIdentity, serverName, serverPublicPageLive),
                unread = hasOtherServerUnread,
                open = serverSwitcherOpen,
                headerStatus = headerStatus,
                headerStatusShowDelayMillis = headerStatusShowDelayMillis,
                onClick = onServerBadgeClick,
                onBlankClick = onBlankClick,
                contentHeight = contentHeight,
                modifier = Modifier.weight(1f)
            )
            // Who is working (Web WorkingNowSummary `count` on the frame, before the bell;
            // raft-design products/raft-chat/home.md). Takes no space while nobody is, or with
            // Settings › Appearance › Live agent activity off. Moved by the bell's inset like the
            // bell, so the two keep the row's 12dp gap; with no bell its faces end on the content line.
            RaftWorkingNowSummary(
                modifier = Modifier.offset(x = if (bellInColumn) HomeWorkingNowContentInset else HomeNotificationBellEdgeInset),
            )
            // The bell's icon box ends on the content line (16dp), mirroring the server avatar on
            // the left; its 44dp target reaches past it.
            if (!bellInColumn) HomeNotificationCenter(
                notifications = notifications,
                open = notificationCenterExpanded,
                onToggle = onNotificationToggle,
                modifier = Modifier.offset(x = HomeNotificationBellEdgeInset).testTag("notification-trigger-mobile")
            )
        }
    }
}

/**
 * The server shown in the Home head: the loaded identity, or (before it loads) an item built from
 * [serverName] so the head keeps the same avatar tile + name + chevron instead of another badge.
 */
internal fun homeTitlebarServerIdentity(
    serverIdentity: RaftServerSwitcherItem?,
    serverName: String,
    serverPublicPageLive: Boolean
): RaftServerSwitcherItem =
    serverIdentity ?: RaftServerSwitcherItem(name = serverName, publicPageLive = serverPublicPageLive)

@Composable
private fun HomeServerIdentityCluster(
    server: RaftServerSwitcherItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    unread: Boolean = false,
    open: Boolean = false,
    headerStatus: String? = null,
    headerStatusShowDelayMillis: Long = RaftHeaderStatusTitleDefaults.ShowDelayMillis,
    onBlankClick: (() -> Unit)? = null,
    contentHeight: Dp = RaftAppSize.PageHeaderContentHeight,
) {
    // The caller hands this cluster the header's remaining width (weight). Only the
    // avatar + name + chevron is the switcher: the free space to its right must not be a
    // touch target, so the clickable sits on a wrap-content row inside that width.
    Box(
        modifier =
            modifier
                .height(contentHeight)
                .then(
                    if (onBlankClick != null) {
                        // Blank header space: an affordance-less tap target, so no press wash.
                        // raw-click: blank header space, an affordance-less tap target; not a control
                        Modifier.clickable(
                            interactionSource = rememberRaftInteractionSource(),
                            indication = null,
                            onClick = onBlankClick
                        )
                    } else {
                        Modifier
                    }
                ),
        contentAlignment = Alignment.CenterStart
    ) {
    // The alpha build's "Alpha" badge follows the server name (raftIsAlphaBuild; none elsewhere).
    androidx.compose.foundation.layout.Row(
        modifier = Modifier.offset(x = -RaftWorkspaceButtonDefaults.ContentInset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
    // raft-ui WorkspaceButton: the avatar sits on the header's content line and the press
    // fill reaches past it by the button's inset.
    RaftWorkspaceButton(
        name = server.name,
        onClick = onClick,
        modifier = Modifier.testTag("mobile-workspace-trigger"),
        // Web: the button keeps its press fill while the server list is open.
        open = open,
        status = headerStatus,
        statusShowDelayMillis = headerStatusShowDelayMillis,
        avatar = {
            // Web: another server's unread rides on the avatar's top-right corner (AttentionDot).
            RaftAvatarBadgeBox(
                size = RaftAvatarSize.Sm,
                position = RaftAvatarBadgePosition.TopRight,
                badge = {
                    if (unread) {
                        RaftAvatarAttentionLight(
                            RaftAvatarSize.Sm,
                            cutout = RaftTheme.colors.layerCanvas,
                            contentDescription = stringResource(Res.string.home_server_switcher_other_unread),
                        )
                    }
                },
            ) {
                // A wrapper of the tile's own size: raft-ui's `avatar` slot for the component comparison.
                Box(Modifier.raftSlot("avatar")) { ServerSwitcherAvatarTile(server, size = RaftWorkspaceButtonDefaults.AvatarSize) }
            }
        },
        mark =
            if (server.publicPageLive) {
                { RaftPublicPageGlobe(live = true, size = HomeServerPublicPageGlobeSize, color = RaftColor.TextBlackArgb) }
            } else {
                null
            },
    )
    RaftAlphaBuildBadge()
    }
    }
}

@Composable
private fun ServerUnreadMarker(modifier: Modifier = Modifier) {
    RaftStatusIndicator(
        color = RaftColor.AccentPink,
        size = RaftStatusIndicatorTokens.ServerUnreadSize,
        modifier = modifier.offset(x = 4.dp, y = (-4).dp)
    )
}

@Composable
private fun HomeNotificationCenter(
    notifications: List<RaftHomeNotificationItem>,
    open: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Web parity (task #692 / PR #5605): the Bell trigger is permanent and
    // neutral. Availability (trigger exists), disclosure (popup open) and
    // attention (unread notifications) are independent states: only attention
    // gets the pink dot; only disclosure gets the selected button treatment.
    // The trigger never carries warning/error severity colors.
    Box(modifier = modifier.size(HomeNotificationTriggerSize)) {
        HomeNotificationBellButton(notifications, open, onToggle, HomeNotificationTriggerSize)
    }
}

/**
 * The wide top bar's bell (web TopBarGlobalActions, NotificationTrigger `top-bar`): the Home
 * head's bell as a 36dp frame item, so its 20dp icon ends 20dp from the window's edge.
 */
@Composable
internal fun RaftAppTopBarNotificationBell(
    notifications: List<RaftHomeNotificationItem>,
    open: Boolean,
    onToggle: () -> Unit,
) {
    HomeNotificationBellButton(notifications, open, onToggle, RaftAppTopBarNotificationTriggerSize)
}

/**
 * The bell's popover, shown while [state] is open: under the wide top bar, at its trailing end; or,
 * with [besideRail] (the bell in the rail's footer, iPhone Duo's inner screen), next to the rail,
 * 8dp past its seam and 8dp above [bottomInset], rising from the bell.
 */
@Composable
internal fun RaftAppTopBarNotificationOverlay(
    state: RaftAppShellTopBarState,
    topInset: Dp,
    besideRail: Boolean = false,
    besideSideColumn: Boolean = false,
    bottomInset: Dp = 0.dp,
) {
    if (!state.bellOpen.value) return
    val sideColumnPosture = LocalRaftSideColumnPosture.current
    RaftFloatingOverlayHost(
        onDismiss = { state.bellOpen.value = false },
        dismissActivationDelayMillis = RaftFloatingOverlayClickTriggeredDismissDelayMillis
    ) { _ ->
        Box(Modifier.fillMaxSize()) {
            HomeNotificationPopover(
                state.notifications,
                state.onView,
                state.onDismiss,
                when {
                    besideSideColumn ->
                        Modifier
                            .align(
                                if (sideColumnPosture.stripEdge == RaftSideActionColumnSide.Left) {
                                    AbsoluteAlignment.TopLeft
                                } else {
                                    AbsoluteAlignment.TopRight
                                }
                            )
                            .padding(
                                top = topInset + RaftAppRailPopoverGap,
                                start = RaftAppRailPopoverGap,
                                end = RaftAppRailPopoverGap,
                                bottom = bottomInset + RaftAppRailPopoverGap,
                            )
                    besideRail ->
                        Modifier
                            .align(Alignment.BottomStart)
                            .padding(
                                start = RaftAppRailOuterWidth + RaftAppRailPopoverGap,
                                bottom = bottomInset + RaftAppRailPopoverGap,
                            )
                    else ->
                        Modifier
                            .align(Alignment.TopEnd)
                        .padding(top = topInset, end = RaftTopBarDefaults.TrailingEndPadding)
                }.raftFloatingContentClickTarget().testTag(RAFT_APP_TOP_BAR_NOTIFICATION_POPOVER_TAG)
            )
        }
    }
}

internal const val RAFT_APP_TOP_BAR_NOTIFICATION_POPOVER_TAG = "raft-app-topbar-notification-popover"

@Composable
internal fun HomeNotificationBellButton(
    notifications: List<RaftHomeNotificationItem>,
    open: Boolean,
    onToggle: () -> Unit,
    size: Dp,
) {
    val visibleNotifications = remember(notifications) { notifications.visibleHomeNotifications() }
    val hasUnread = visibleNotifications.hasUnreadHomeNotifications()
    val securityAlert = visibleNotifications.hasHomeSecurityAlert()
    val securityAlertLabel =
        Res.string.home_notification_center_security_alert.format(listOf(visibleNotifications.size)).localized()
    // raft-ui `PanelAction`: ghost; disclosure (and hover / press) shows the pressed wash, no shadow.
    RaftPanelAction(
        onClick = onToggle,
        open = open,
        modifier =
            Modifier
                .size(size)
                .testTag(HOME_NOTIFICATION_BELL_BUTTON_TAG)
                // Web NotificationTrigger: "Notification center (N active), security alert".
                .then(if (securityAlert) Modifier.semantics { contentDescription = securityAlertLabel } else Modifier)
    ) {
        // Web parity (task #113 / artin 2026-08-06): the pink dot sits
        // directly at the Bell icon's top-right corner (web: dot on the
        // icon wrapper span, `-top-1 -end-1`), not at the button slot
        // corner. Icon-sized wrapper keeps the same geometry.
        Box(modifier = Modifier.size(HomeNotificationBellIconSize)) {
            RaftLucideIcon(RaftLucideIconName.Bell, Modifier.size(HomeNotificationBellIconSize))
            if (securityAlert) {
                HomeNotificationSecurityMarker(Modifier.align(Alignment.TopEnd))
            } else if (hasUnread) {
                ServerUnreadMarker(Modifier.align(Alignment.TopEnd).testTag(HOME_NOTIFICATION_UNREAD_DOT_TAG))
            }
        }
    }
}

/**
 * Web NotificationTrigger `securityAlert` (slock #12295): a shield on raft-ui's warning IconTile
 * (xs), on the bell's corner where the unread dot goes (`-top-2 -end-2`). The trigger's name says
 * it, so the marker itself is not read out.
 */
@Composable
internal fun HomeNotificationSecurityMarker(modifier: Modifier = Modifier) {
    RaftIconTile(
        modifier = modifier.offset(x = HomeNotificationSecurityMarkerOffset, y = -HomeNotificationSecurityMarkerOffset).testTag(HOME_NOTIFICATION_SECURITY_MARKER_TAG),
        variant = RaftIconTileVariant.Warning,
        size = RaftIconTileSize.Xs,
    ) {
        RaftContentLucideIcon(RaftLucideIconName.ShieldAlert, size = RaftIconTileSize.Xs.icon)
    }
}

internal const val HOME_NOTIFICATION_BELL_BUTTON_TAG = "home-notification-bell-button"
internal const val HOME_NOTIFICATION_SECURITY_MARKER_TAG = "home-notification-security-marker"
internal const val HOME_NOTIFICATION_UNREAD_DOT_TAG = "home-notification-unread-dot"
private val HomeNotificationSecurityMarkerOffset = 8.dp

internal fun List<RaftHomeNotificationItem>.hasHomeSecurityAlert(): Boolean = any { it.security }

internal fun List<RaftHomeNotificationItem>.hasUnreadHomeNotifications(): Boolean = any { it.unread }

// A 20dp bell in a 44dp button: raft-ui NotificationCenter's bell size (`size-5`). The web phone navbar
// uses 22px; artin found that too big in the app (2026-10-21).
private val HomeNotificationTriggerSize = 44.dp
private val RaftAppTopBarNotificationTriggerSize = 36.dp
private val HomeNotificationBellIconSize = 20.dp
// From the trigger's end to the bell icon's: the icon centred in 44dp.
internal val HomeNotificationBellEdgeInset = (HomeNotificationTriggerSize - HomeNotificationBellIconSize) / 2
// The working summary's own padding (Web `px-1.5`): with no bell after it, its count ends on the content line.
private val HomeWorkingNowContentInset = 6.dp
// raft-ui NotificationCenterPopup `sideOffset={8}`: the popover hangs 8dp under the bell button.
private val HomeNotificationPopoverBellGap = 8.dp

// raft-ui 0.24 (#737) NotificationCenterPopup `viewport="mobile"`: on a phone the popup is the
// screen's width less 8dp on each side, at most 480dp, 8dp from the edge it hangs against
// (measured from the screen's edge, not the safe area).
private val HomeNotificationPopoverPhoneEdgeInset = 8.dp
private val HomeNotificationPopoverPhoneMaxWidth = 480.dp

private fun Modifier.homeNotificationPopoverPhoneWidth(): Modifier =
    padding(horizontal = HomeNotificationPopoverPhoneEdgeInset).fillMaxWidth()
/**
 * The popover's top under the Home head: the bell's 44dp button (centred in the head's
 * content line) ends at 49.25dp, and the popover hangs
 * [HomeNotificationPopoverBellGap] below it, as web's anchored popover does.
 */
internal fun homeNotificationPopoverTopOffset(
    topSafeArea: Dp,
    headerHeight: Dp = RaftAppSize.PageHeaderHeight,
): Dp =
    topSafeArea +
        ((headerHeight - RaftAppStroke.Default) - HomeNotificationTriggerSize) / 2 +
        HomeNotificationTriggerSize +
        HomeNotificationPopoverBellGap

internal fun shouldDismissHomeNotificationCenterForTabSelection(
    expanded: Boolean,
    selectedTabKey: String,
    targetTabKey: String
): Boolean =
    expanded && selectedTabKey != targetTabKey

internal fun List<RaftHomeNotificationItem>.visibleHomeNotifications(): List<RaftHomeNotificationItem> =
    filter { notification ->
        notification.title.isNotBlank() || notification.body.isNotBlank()
    }

internal fun List<RaftHomeNotificationItem>.nonAppUpdateHomeNotifications(): List<RaftHomeNotificationItem> =
    visibleHomeNotifications().filterNot { it.id == APP_UPDATE_HOME_NOTIFICATION_ID }

/**
 * The notification center (web NotificationCenter on raft-ui's NotificationCenterPopup, `size="md"`):
 * a 288dp (`h-72`) popover; a 52dp head with the title (`text-headline`) and the count (Space Mono
 * `text-mono-meta`, `foreground-hint`) over a `line-seam` rule; then the rows, scrolling inside it,
 * or the all-clear empty state.
 *
 * The rows scroll as raft-ui's popup scroller does (ScrollArea with `fade` and its overlay
 * scrollbar): the content fades out over 24dp toward an edge with more past it, so a row cut by
 * the popover's bottom never reads as the panel's end, and the list ends [HomeNotificationListBottomPadding]
 * below the last row's own padding, so its buttons never sit on the border (#629).
 * [scrollState] is the rows' scroll (a visual fixture starts it elsewhere).
 */
@Composable
internal fun HomeNotificationPopover(
    notifications: List<RaftHomeNotificationItem>,
    onView: (RaftHomeNotificationItem) -> Unit,
    onDismiss: (RaftHomeNotificationItem) -> Unit,
    modifier: Modifier = Modifier,
    minWidth: Dp = 320.dp,
    maxWidth: Dp = 320.dp,
    scrollState: ScrollState = rememberScrollState(),
) {
    val colors = RaftTheme.colors
    HardShadowPanel(modifier = modifier.height(HomeNotificationPopoverHeight), minWidth = minWidth, maxWidth = maxWidth) {
        // NotificationCenterHeader `px-3`: min-h-13, gap-2, border-b line-seam.
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = HomeNotificationHeaderHeight).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RaftText(
                stringResource(Res.string.home_notification_center_title),
                modifier = Modifier.weight(1f),
                style = RaftTheme.typography.headline,
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            RaftText(
                if (notifications.isEmpty()) {
                    stringResource(Res.string.home_notification_center_item_count_all_clear)
                } else if (notifications.size == 1) {
                    Res.string.home_notification_center_item_count_one.format(listOf(notifications.size)).localized()
                } else {
                    Res.string.home_notification_center_item_count_many.format(listOf(notifications.size)).localized()
                },
                style = RaftTheme.typography.monoMeta,
                color = colors.foregroundHint,
                maxLines = 1
            )
        }
        Box(Modifier.fillMaxWidth().height(RaftAppStroke.Thin).background(colors.lineSeam))
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(HOME_NOTIFICATION_LIST_TAG)
                    .raftScrollFadeY(scrollState)
                    .raftScrollbar(scrollState)
                    .verticalScroll(scrollState)
                    .padding(bottom = if (notifications.isEmpty()) 0.dp else HomeNotificationListBottomPadding)
        ) {
            if (notifications.isEmpty()) {
                HomeNotificationCenterEmptyState()
            } else {
                notifications.forEachIndexed { index, notification ->
                    HomeNotificationRow(
                        notification = notification,
                        first = index == 0,
                        onView = { onView(notification) },
                        onDismiss = { onDismiss(notification) }
                    )
                }
            }
        }
    }
}

/** raft-ui EmptyState in the popup (`px-4 py-8`): a 36dp hint-coloured check, headline title, callout body. */
@Composable
private fun HomeNotificationCenterEmptyState() {
    val colors = RaftTheme.colors
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RaftLucideIcon(
            RaftLucideIconName.CircleCheck,
            modifier = Modifier.size(36.dp),
            color = raftArgbHex(colors.foregroundHint)
        )
        RaftText(
            text = stringResource(Res.string.home_notification_center_empty_title),
            style = RaftTheme.typography.headline,
            color = colors.foregroundMuted,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        RaftText(
            text = stringResource(Res.string.home_notification_center_empty_body),
            modifier = Modifier.widthIn(max = 300.dp),
            style = RaftTheme.typography.callout,
            color = colors.foregroundHint,
            textAlign = TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * One entry (web NotificationCenterItem `pl-3 py-3`, unread): the 35dp IconTile (warning-soft or
 * info-soft), the bold `text-subhead` title, the muted `text-callout` body (two lines; a security
 * alert's is never cut), then its actions as outline buttons, primary first, Dismiss last. The
 * unread mark (raft-ui's `read=false`, which the web never turns off in the list) sits at the end,
 * centred on the title's first line; rows after the first get a hairline from the text column.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeNotificationRow(
    notification: RaftHomeNotificationItem,
    first: Boolean,
    onView: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = RaftTheme.colors
    val title = notification.title.ifBlank { notification.body }
    val body = if (notification.title.isBlank()) "" else notification.body
    Box(modifier = Modifier.fillMaxWidth().testTag("home_notification_row_${notification.id}")) {
        if (!first) {
            Box(
                Modifier
                    .padding(start = HomeNotificationSeparatorStart)
                    .fillMaxWidth()
                    .height(RaftAppStroke.Thin)
                    .background(colors.lineHairline)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = HomeNotificationUnreadEndPadding),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            RaftIconTile(variant = notification.kind.iconTileVariant(), size = RaftIconTileSize.Md) {
                RaftContentLucideIcon(notification.icon.notificationIconName(notification.kind), size = RaftIconTileSize.Md.icon)
            }
            Column(modifier = Modifier.weight(1f)) {
                RaftText(
                    title,
                    style = RaftTheme.typography.subhead.withRaftFontWeight(FontWeight.Bold),
                    color = colors.foreground
                )
                if (body.isNotBlank()) {
                    RaftText(
                        body,
                        modifier = Modifier.padding(top = 2.dp),
                        style = RaftTheme.typography.callout,
                        color = colors.foregroundMuted,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = if (notification.security) Int.MAX_VALUE else 2
                    )
                }
                val showPrimary = notification.actionLabel.isNotBlank()
                val showDismiss = notification.dismissible
                if (showPrimary || showDismiss) {
                    FlowRow(
                        modifier = Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (showPrimary) {
                            HomeNotificationActionButton(notification.actionLabel, onView, enabled = notification.actionEnabled)
                        }
                        if (showDismiss) {
                            HomeNotificationActionButton(stringResource(Res.string.common_dismiss), onDismiss)
                        }
                    }
                }
            }
        }
        if (notification.unread) {
            RaftStatusDot(
                modifier = Modifier.align(Alignment.TopEnd).padding(top = HomeNotificationUnreadTop, end = 16.dp),
                variant = RaftStatusVariant.Accent,
                size = RaftStatusSize.Md
            )
        }
    }
}

// raft-ui NotificationCenterPopup `size="md"` (`h-72`) and its head (`min-h-13`).
private val HomeNotificationPopoverHeight = 288.dp
private val HomeNotificationHeaderHeight = 52.dp
// Room under the last row's own 12dp (`py-3`), inside the scroll (`pb-2`): scrolled to the end, its
// buttons stay 20dp off the popover's bottom border.
private val HomeNotificationListBottomPadding = 8.dp
internal const val HOME_NOTIFICATION_LIST_TAG = "home_notification_list"
// raft-ui NotificationCenterItem: the rule between rows starts at 63px; an unread row keeps 37px
// at its end for the mark, which is 16px from the end and centred on the title's 20px first line.
private val HomeNotificationSeparatorStart = 63.dp
private val HomeNotificationUnreadEndPadding = 37.dp
private val HomeNotificationUnreadTop = 12.dp + (20.dp - RaftStatusSize.Md.edge) / 2

/** raft-ui NotificationCenterItemIcon `status`: error and warning on `warning-soft`, info on `info-soft`. */
internal fun RaftHomeNotificationKind.iconTileVariant(): RaftIconTileVariant =
    when (this) {
        RaftHomeNotificationKind.Warning, RaftHomeNotificationKind.Error -> RaftIconTileVariant.Warning
        RaftHomeNotificationKind.Info -> RaftIconTileVariant.Information
    }

internal fun RaftHomeNotificationIcon.notificationIconName(kind: RaftHomeNotificationKind): RaftLucideIconName =
    when (this) {
        RaftHomeNotificationIcon.WifiOff -> RaftLucideIconName.WifiOff
        RaftHomeNotificationIcon.CircleArrowUp -> RaftLucideIconName.CircleArrowUp
        RaftHomeNotificationIcon.Info -> RaftLucideIconName.Info
        RaftHomeNotificationIcon.ShieldAlert -> RaftLucideIconName.ShieldAlert
        RaftHomeNotificationIcon.Default ->
            when (kind) {
                RaftHomeNotificationKind.Warning -> RaftLucideIconName.TriangleAlert
                RaftHomeNotificationKind.Info -> RaftLucideIconName.Info
                RaftHomeNotificationKind.Error -> RaftLucideIconName.TriangleAlert
            }
    }

/** raft-ui NotificationCenterActionButton: every in-row action is an outline (`Default`) 32dp button. */
@Composable
private fun HomeNotificationActionButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    RaftButton(
        text = text,
        onClick = onClick,
        variant = RaftButtonVariant.Default,
        size = RaftButtonSize.Md,
        enabled = enabled
    )
}

@Composable
internal fun HomeInlineErrorCard(
    error: RaftHomeInlineError,
    modifier: Modifier = Modifier,
    showAction: Boolean = true,
    onAction: () -> Unit
) {
    val visibleCopy = error.toVisibleCopy()
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .raftCardSurface()
                .padding(RaftAppSpacing.Md)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                verticalAlignment = Alignment.Top
            ) {
                RaftLucideIcon(
                    RaftLucideIconName.TriangleAlert,
                    modifier = Modifier.size(18.dp),
                    color = RaftColor.TextBlackArgb
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = visibleCopy.title,
                        style = RaftType.ButtonBold,
                        color = RaftColor.TextBlack,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = visibleCopy.detail,
                        style = RaftType.Caption,
                        color = RaftColor.TextMutedGray,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    RaftTraceIdNote(error.traceId)
                }
            }
            if (showAction) {
                RaftButton(
                    text = visibleCopy.actionLabel,
                    onClick = onAction,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Lg,
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.RefreshCw) }
                )
            }
        }
    }
}

@Composable
private fun HomeServerDrawerPanel(
    sections: List<RaftHomeServerDrawerSection>,
    labels: RaftHomeShellLabels,
    onDismiss: () -> Unit,
    onServerClick: (String) -> Unit,
    onSectionToggle: (String) -> Unit,
    onRetry: (String) -> Unit,
    onCreateServerClick: () -> Unit,
    onInviteHumanClick: (() -> Unit)? = null
) {
    val rows = remember(sections) { homeServerDrawerRows(sections) }
    // raft-ui 0.22.1 (#720): skeleton rows only after 1s of loading.
    val skeletonRowsShown =
        rememberRaftSkeletonDelayPassed(loading = rows.any { it is RaftHomeServerDrawerRow.Skeleton })
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { HomeServerDrawerSwipeDismissThreshold.toPx() }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // The one modal scrim (raft `layer-backdrop`), as behind every RaftWindowDialog.
        Box(Modifier.fillMaxSize().background(RaftTheme.scrim))
        val drawerWidth = homeServerDrawerWidth(maxWidth = maxWidth, maxHeight = maxHeight)
        var horizontalDragPx by remember { mutableStateOf(0f) }
        Box(modifier = Modifier.width(drawerWidth).height(maxHeight)) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(RaftColor.Canvas)
                        .raftTapSink()
                    .raftKeepsBackSwipe()
                    .pointerInput(onDismiss) {
                        detectHorizontalDragGestures(
                            onDragStart = { horizontalDragPx = 0f },
                            onDragEnd = {
                                if (shouldDismissHomeServerDrawerOnSwipe(horizontalDragPx, swipeThresholdPx)) {
                                    onDismiss()
                                }
                                horizontalDragPx = 0f
                            },
                            onDragCancel = { horizontalDragPx = 0f }
                        ) { change, dragAmount ->
                            horizontalDragPx += dragAmount
                            if (dragAmount < 0f) change.consume()
                        }
                    }
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(HomeServerDrawerHeaderHeight)
                        .background(RaftColor.Frame)
                        .padding(horizontal = RaftAppSpacing.Md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
            ) {
                Text(
                    text = stringResource(Res.string.home_section_servers),
                    style = RaftType.ButtonBold,
                    color = RaftColor.TextBlack,
                    modifier = Modifier.weight(1f),
                    maxLines = 1
                )
                val createServerLabel = stringResource(Res.string.auth_action_create_server)
                val createServerInteractionSource = rememberRaftInteractionSource()
                Box(
                    modifier =
                        Modifier
                            .size(36.dp)
                            .raftTouchTarget(
                                enabled = true,
                                interactionSource = createServerInteractionSource,
                                onClick = onCreateServerClick,
                            )
                            .raftClickable(
                                onClick = onCreateServerClick,
                                role = Role.Button,
                                shape = RoundedCornerShape(RaftAppRadius.Control),
                                surface = RaftPressSurface.Frame,
                                interactionSource = createServerInteractionSource,
                                touchTargetOptOut = "explicit raftTouchTarget above",
                            )
                            .semantics { contentDescription = createServerLabel },
                    contentAlignment = Alignment.Center
                ) {
                    RaftLucideIcon(RaftLucideIconName.Plus, Modifier.size(18.dp))
                }
            }
            if (rows.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(labels.noServersAvailable, style = RaftType.Caption, color = RaftColor.TextMutedGray)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                ) {
                    items(rows.size, key = { index -> rows[index].key }) { index ->
                        when (val row = rows[index]) {
                            is RaftHomeServerDrawerRow.ServerHeader ->
                                HomeServerDrawerServerHeader(
                                    section = row.section,
                                    hasCachedConversations =
                                        row.section.channels.isNotEmpty() || row.section.directMessages.isNotEmpty(),
                                    onServerClick = onServerClick,
                                    onSectionToggle = onSectionToggle,
                                )
                            is RaftHomeServerDrawerRow.SectionHeader ->
                                HomeServerDrawerSectionHeader(row.section, row.count, labels)
                            is RaftHomeServerDrawerRow.Conversation ->
                                HomeServerDrawerConversationRow(row)
                            is RaftHomeServerDrawerRow.Skeleton ->
                                if (skeletonRowsShown) {
                                    HomeSidebarSkeletonRow(
                                        modifier =
                                            Modifier.padding(
                                                horizontal = HomeServerDrawerConversationHorizontalPadding,
                                                vertical = RaftAppSpacing.Xs
                                            )
                                    )
                                }
                            is RaftHomeServerDrawerRow.Error ->
                                HomeServerDrawerErrorRow(
                                    row = row,
                                    onRetry = { onRetry(row.serverId) }
                                )
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(RaftAppStroke.Thin).background(RaftColor.BorderHairline))
            ServerSwitcherActionRow(labels.switchOrCreateServer, onCreateServerClick)
            onInviteHumanClick?.let { ServerSwitcherActionRow(labels.inviteHuman, it, RaftLucideIconName.UserPlus) }
            }
            Box(
                modifier =
                    Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(RaftAppStroke.Thin)
                        .background(RaftColor.BorderSeam)
            )
        }
    }
}

@Composable
internal fun HomeServerDrawerHostedPanel(
    sections: List<RaftHomeServerDrawerHostedSection>,
    labels: RaftHomeShellLabels,
    userHeader: RaftServerDrawerUserHeader,
    topSafeArea: Dp,
    bottomSafeArea: Dp,
    serverMembersStore: SharedServerMembersStore?,
    rowObservationGeneration: Long?,
    interactiveGeneration: Long?,
    authoritativeOpenGeneration: Long?,
    onServerClick: (String) -> Unit,
    onSectionToggle: (String) -> Unit,
    onRetry: (String) -> Unit,
    onConversationClick: (Long, String, String) -> Unit,
    onFirstInteractiveRow: (Long, String) -> Unit
) {
    val markerGate = remember { HomeServerDrawerInteractiveMarkerGate() }
    val projector = remember { SharedHomeConversationRowProjector() }
    val firstInteractiveServerId =
        remember(sections) {
            sections.firstOrNull {
                it.header.expanded && it.normalizedContent.firstConversationIndex >= 0
            }?.header?.server?.id
        }
    // raft-ui 0.22.1 (#720): skeleton rows only after 1s of loading.
    val skeletonRowsShown =
        rememberRaftSkeletonDelayPassed(loading = sections.any { it.header.expanded && it.showsHomeServerDrawerSkeleton() })

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(RaftColor.SurfaceWhite)
                .semantics { isTraversalGroup = true }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(homeShellHeaderHeight(topSafeArea, headerHeight = RaftTheme.controls.headHeight))
                        .background(RaftColor.Frame)
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(top = topSafeArea)
                            .padding(horizontal = RaftAppSpacing.Md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
                ) {
                    RaftAppAvatar(
                        kind = RaftAvatarKind.Human,
                        avatarWireValue = userHeader.avatarWireValue,
                        label = userHeader.displayName.ifBlank { userHeader.avatarLabel },
                        avatarSize = 32.dp,
                        cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Human, userHeader.memberId),
                        cacheServerId = userHeader.serverId
                    )
                    Text(
                        text = userHeader.displayName,
                        style = RaftType.ButtonBold,
                        color = RaftColor.TextBlack,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(RaftAppStroke.Thin)
                        .background(RaftColor.BorderSeam)
                )
            }
            if (sections.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(labels.noServersAvailable, style = RaftType.Caption, color = RaftColor.TextMutedGray)
                }
            } else {
                val drawerAvatarResolversByServerId = HashMap<String, RaftMemberAvatarResolver>(sections.size)
                for (hostedSection in sections) {
                    val sectionServerId = hostedSection.header.server.id
                    drawerAvatarResolversByServerId[sectionServerId] =
                        key(sectionServerId) {
                            rememberRaftMemberAvatarResolver(
                                serverId = sectionServerId,
                                serverMembersStore = serverMembersStore,
                            )
                        }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                ) {
                    sections.forEach { hostedSection ->
                        val section = hostedSection.header
                        val serverId = section.server.id
                        items(1, key = { "server:$serverId" }) {
                            HomeServerDrawerServerHeader(
                                section = section,
                                hasCachedConversations =
                                    hostedSection.hasCachedConversations ||
                                        hostedSection.normalizedContent.rows.isNotEmpty(),
                                onServerClick = onServerClick,
                                onSectionToggle = onSectionToggle,
                            )
                        }
                        if (!section.expanded) return@forEach

                        val normalized = hostedSection.normalizedContent
                        val hasCache = hostedSection.hasCachedConversations || normalized.rows.isNotEmpty()
                        if (hostedSection.showsHomeServerDrawerSkeleton()) {
                            if (skeletonRowsShown) {
                                items(3, key = { index -> "skeleton:$serverId:$index" }) {
                                    HomeSidebarSkeletonRow(
                                        modifier =
                                            Modifier.padding(
                                                horizontal = HomeServerDrawerConversationHorizontalPadding,
                                                vertical = RaftAppSpacing.Xs
                                            )
                                    )
                                }
                            }
                        } else {
                            items(
                                normalized.rows.size,
                                key = { index -> "$serverId:${normalized.rows[index].key}" }
                            ) { index ->
                                when (val row = normalized.rows[index]) {
                                    is HomeServerDrawerNormalizedRow.SectionHeader ->
                                        HomeServerDrawerSectionHeader(
                                            section = row.section.toRaftHomeConversationSection(),
                                            count = row.count,
                                            labels = labels
                                        )
                                    is HomeServerDrawerNormalizedRow.Conversation -> {
                                        val item =
                                            remember(row.conversation) {
                                                projector.project(row.conversation)
                                            }
                                        val memberAvatarResolver =
                                            drawerAvatarResolversByServerId[serverId] ?: EmptyRaftMemberAvatarResolver
                                        val markerModifier =
                                            if (
                                                serverId == firstInteractiveServerId &&
                                                index == normalized.firstConversationIndex &&
                                                rowObservationGeneration != null &&
                                                rowObservationGeneration == authoritativeOpenGeneration
                                            ) {
                                                Modifier.onGloballyPositioned {
                                                    val generation = rowObservationGeneration
                                                    if (markerGate.claim(generation)) {
                                                        onFirstInteractiveRow(
                                                            generation,
                                                            "$serverId:${row.key}"
                                                        )
                                                    }
                                                }
                                            } else {
                                                Modifier
                                            }
                                        Box(modifier = Modifier.fillMaxWidth().then(markerModifier)) {
                                            HomeServerDrawerConversationRow(
                                                row =
                                                    RaftHomeServerDrawerRow.Conversation(
                                                        serverId = serverId,
                                                        section =
                                                            row.section
                                                                .toRaftHomeConversationSection(),
                                                        item = item
                                                    ),
                                                memberAvatarResolver = memberAvatarResolver,
                                                enabled =
                                                    section.status !=
                                                        HomeServerDrawerLoadStatus.Unavailable &&
                                                        interactiveGeneration != null &&
                                                        interactiveGeneration == rowObservationGeneration &&
                                                        interactiveGeneration ==
                                                        authoritativeOpenGeneration,
                                                onClick = {
                                                    rowObservationGeneration?.let { generation ->
                                                        onConversationClick(
                                                            generation,
                                                            serverId,
                                                            item.id
                                                        )
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (
                            section.status in
                                setOf(
                                    HomeServerDrawerLoadStatus.ErrorEmpty,
                                    HomeServerDrawerLoadStatus.ErrorWithCache
                                )
                        ) {
                            items(1, key = { "error:$serverId" }) {
                                HomeServerDrawerErrorRow(
                                    row =
                                        RaftHomeServerDrawerRow.Error(
                                            serverId = serverId,
                                            code = section.errorCode ?: "home_network",
                                            hasCache = hasCache
                                        ),
                                    onRetry = { onRetry(serverId) }
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.fillMaxWidth().height(bottomSafeArea))
        }
        Box(
            modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(RaftAppStroke.Thin)
                    .background(RaftColor.BorderSeam)
        )
    }
}

private fun HomeServerDrawerConversationSection.toRaftHomeConversationSection(): RaftHomeConversationSection =
    when (this) {
        HomeServerDrawerConversationSection.Pinned -> RaftHomeConversationSection.Pinned
        HomeServerDrawerConversationSection.Channel -> RaftHomeConversationSection.Channel
        HomeServerDrawerConversationSection.JointChannel -> RaftHomeConversationSection.JointChannel
        HomeServerDrawerConversationSection.DirectMessage -> RaftHomeConversationSection.DirectMessage
    }

internal enum class HomeServerDrawerHeaderAction {
    OpenServerHome,
    ToggleSection,
}

internal fun homeServerDrawerHeaderSpinning(
    status: HomeServerDrawerLoadStatus,
    hasCachedConversations: Boolean = false,
): Boolean =
    !hasCachedConversations &&
        (status == HomeServerDrawerLoadStatus.Loading || status == HomeServerDrawerLoadStatus.Refreshing)

internal fun dispatchHomeServerDrawerHeaderAction(
    action: HomeServerDrawerHeaderAction,
    serverId: String,
    onServerClick: (String) -> Unit,
    onSectionToggle: (String) -> Unit,
) {
    when (action) {
        HomeServerDrawerHeaderAction.OpenServerHome -> onServerClick(serverId)
        HomeServerDrawerHeaderAction.ToggleSection -> onSectionToggle(serverId)
    }
}

@Composable
private fun HomeServerDrawerServerHeader(
    section: RaftHomeServerDrawerSection,
    hasCachedConversations: Boolean,
    onServerClick: (String) -> Unit,
    onSectionToggle: (String) -> Unit,
) {
    val busy = homeServerDrawerHeaderSpinning(section.status, hasCachedConversations)
    val failed = section.status == HomeServerDrawerLoadStatus.ErrorEmpty || section.status == HomeServerDrawerLoadStatus.ErrorWithCache
    val unavailable = section.status == HomeServerDrawerLoadStatus.Unavailable
    val interactive = !unavailable || hasCachedConversations
    val unavailableDescription = stringResource(Res.string.settings_state_unavailable)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(if (section.expanded) RaftColor.FillMuted else RaftColor.Canvas)
                .alpha(if (unavailable) 0.3f else 1f)
                .semantics {
                    if (unavailable) stateDescription = unavailableDescription
                }
                .heightIn(min = HomeServerSwitcherRowMinHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f)
                    .heightIn(min = HomeServerSwitcherRowMinHeight)
                    .raftClickable(
                        onClick = {
                            dispatchHomeServerDrawerHeaderAction(
                                action = HomeServerDrawerHeaderAction.OpenServerHome,
                                serverId = section.server.id,
                                onServerClick = onServerClick,
                                onSectionToggle = onSectionToggle,
                            )
                        },
                        enabled = interactive,
                        tier = RaftHoverTier.Subtle,
                    )
                    .padding(start = 12.dp, end = if (interactive) 0.dp else 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ServerSwitcherAvatarTile(section.server)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                // A long press copies the name / the slug as shown ("/slug"); a tap still opens.
                Text(section.server.name, modifier = Modifier.raftCopyable(section.server.name), style = RaftType.ButtonBold, color = RaftColor.TextBlack, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val shownSlug = "/${section.server.slug}"
                Text(
                    shownSlug,
                    modifier = Modifier.raftCopyable(shownSlug),
                    style = RaftType.Caption.copy(fontFamily = RaftMonoFamily, fontSize = 12.sp, lineHeight = 16.sp),
                    color = RaftColor.TextMutedGray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // The opt-in drawer lists every server's conversations: each header keeps its count.
            if (!unavailable) {
                ServerSwitcherUnreadIndicator(
                    section.server,
                    current = false,
                    mutedLabel = stringResource(Res.string.home_server_switcher_notifications_muted)
                )
            }
            if (busy) {
                RaftIconSpinner(size = 14.dp, color = RaftColor.TextMutedGray)
            } else if (failed) {
                RaftLucideIcon(RaftLucideIconName.BadgeInfo, Modifier.size(14.dp), color = RaftColor.AccentRedArgb)
            } else if (unavailable) {
                RaftLucideIcon(RaftLucideIconName.BadgeInfo, Modifier.size(14.dp), color = RaftColor.TextMutedGrayArgb)
            }
        }
        if (interactive) {
            val expandedStateLabel = stringResource(Res.string.common_state_expanded)
            val collapsedStateLabel = stringResource(Res.string.common_state_collapsed)
            Box(
                modifier =
                    Modifier
                        .width(44.dp)
                        .heightIn(min = HomeServerSwitcherRowMinHeight)
                        // The other half of the header band: the same subtle row hover as the open-server
                        // part beside it, press fill-medium.
                        .raftClickable(
                            onClick = {
                                dispatchHomeServerDrawerHeaderAction(
                                    action = HomeServerDrawerHeaderAction.ToggleSection,
                                    serverId = section.server.id,
                                    onServerClick = onServerClick,
                                    onSectionToggle = onSectionToggle,
                                )
                            },
                            role = Role.Button,
                            tier = RaftHoverTier.Subtle,
                        )
                        .semantics {
                            contentDescription = section.server.name
                            stateDescription = if (section.expanded) expandedStateLabel else collapsedStateLabel
                        },
                contentAlignment = Alignment.Center
            ) {
                RaftLucideIcon(
                    if (section.expanded) RaftLucideIconName.ChevronUp else RaftLucideIconName.ChevronDown,
                    Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun HomeServerDrawerSectionHeader(
    section: RaftHomeConversationSection,
    count: Int,
    labels: RaftHomeShellLabels
) {
    val label =
        when (section) {
            RaftHomeConversationSection.Pinned -> labels.pinned
            RaftHomeConversationSection.Channel -> labels.channels
            RaftHomeConversationSection.JointChannel -> labels.external
            RaftHomeConversationSection.DirectMessage -> labels.directMessages
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(HomeServerDrawerSectionHeaderHeight)
                .background(RaftColor.FillMuted)
                .padding(horizontal = HomeServerDrawerConversationHorizontalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // raft-ui section titles keep source case (`normal-case`).
        Text(label, style = RaftType.Caption, color = RaftColor.ForegroundHint, modifier = Modifier.weight(1f), maxLines = 1)
        Text(count.toString(), style = RaftType.Caption, color = RaftColor.TextMutedGray, maxLines = 1)
    }
}

@Composable
private fun HomeServerDrawerConversationRow(
    row: RaftHomeServerDrawerRow.Conversation,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    enabled: Boolean = false,
    onClick: () -> Unit = {}
) {
    val item = row.item
    val identity = "drawer:${row.serverId}:${row.section.name}:${item.id}"
    // The hosted drawer also renders outside the Home shell's designsystem theme.
    RaftDesignSystemTheme {
        if (item.isDirectMessageConversation()) {
            HomeSidebarDirectMessageRow(
                interactionIdentity = identity,
                name = item.name,
                description = item.description,
                avatarLabel = item.avatarLabel,
                peerType = item.peerType,
                memberId = item.presenceMemberId,
                cacheServerId = row.serverId,
                memberAvatarResolver = memberAvatarResolver,
                modifier = Modifier.padding(horizontal = HomeServerDrawerConversationHorizontalPadding),
                hasDraft = item.hasDraft,
                muted = item.activityMuted,
                unreadCount = item.unreadCount,
                dmSideUnread = item.dmSideUnread,
                loungeSideUnread = item.loungeSideUnread,
                markedUnread = item.markedUnread,
                onClick = onClick.takeIf { enabled }
            )
        } else {
            HomeSidebarChannelRow(
                name = item.name,
                symbol = item.homeChannelSymbol(),
                joined = item.joined,
                hasDraft = item.hasDraft,
                muted = item.activityMuted,
                bridgeProvider = item.bridgeProvider,
                bridgeSyncProblem = item.bridgeSyncProblem,
                bridgeSyncReason = item.bridgeSyncReason,
                unreadCount = item.unreadCount,
                markedUnread = item.markedUnread,
                hasNew = item.hasNew,
                mentioned = item.mentioned,
                followedThreadUnreadCount = item.followedThreadUnreadCount,
                interactionIdentity = identity,
                onClick = onClick.takeIf { enabled },
                modifier = Modifier.padding(horizontal = HomeServerDrawerConversationHorizontalPadding)
            )
        }
    }
}

@Composable
private fun HomeServerDrawerErrorRow(
    row: RaftHomeServerDrawerRow.Error,
    onRetry: () -> Unit
) {
    val retryLabel = row.visibleRetryLabel(stringResource(Res.string.home_action_retry))
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(if (row.hasCache) RaftColor.FillMuted else RaftColor.Canvas)
                .raftClickable(onClick = onRetry, tier = RaftHoverTier.Subtle)
                .padding(horizontal = HomeServerDrawerConversationHorizontalPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
    ) {
        RaftLucideIcon(RaftLucideIconName.RefreshCw, Modifier.size(14.dp), color = raftArgbHex(RaftColor.DangerStrong))
        Text(
            text = retryLabel,
            style = RaftType.Caption,
            color = RaftColor.DangerStrong,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

internal data class HomeServerSwitcherInitialScroll(
    val firstVisibleItemIndex: Int,
    val firstVisibleItemScrollOffsetPx: Int,
)

/**
 * Computes the initial [LazyListState] position for [ServerSwitcherPanel] and
 * [RaftServerSwitcherSelectionPanel] so the currently selected server row is immediately in view
 * when the switcher opens (dm:@artin:#172).
 *
 * Rows already within the initial visible window (`0..<maxVisibleRows`) stay top-aligned at index 0;
 * rows below the fold are centered within the viewport and clamped to the end of the list.
 */
internal fun homeServerSwitcherInitialScroll(
    selectedIndex: Int,
    serverCount: Int,
    rowHeightPx: Int,
    maxVisibleRows: Int = HomeServerSwitcherMaxVisibleRows,
): HomeServerSwitcherInitialScroll {
    if (
        selectedIndex < 0 ||
        selectedIndex >= serverCount ||
        serverCount <= maxVisibleRows ||
        rowHeightPx <= 0 ||
        maxVisibleRows <= 0
    ) {
        return HomeServerSwitcherInitialScroll(0, 0)
    }
    if (selectedIndex < maxVisibleRows) {
        return HomeServerSwitcherInitialScroll(0, 0)
    }
    val viewportHeightPx = maxVisibleRows * rowHeightPx
    val contentHeightPx = serverCount * rowHeightPx
    val maxOffsetPx = (contentHeightPx - viewportHeightPx).coerceAtLeast(0)
    val rowTopPx = selectedIndex * rowHeightPx
    val centeredOffsetPx = (rowTopPx - (viewportHeightPx - rowHeightPx) / 2).coerceIn(0, maxOffsetPx)
    return HomeServerSwitcherInitialScroll(
        firstVisibleItemIndex = centeredOffsetPx / rowHeightPx,
        firstVisibleItemScrollOffsetPx = centeredOffsetPx % rowHeightPx,
    )
}

@Composable
internal fun ServerSwitcherPanel(
    servers: List<RaftServerSwitcherItem>,
    currentServerId: String,
    pendingServerId: String?,
    prefersChineseCommunity: Boolean,
    labels: RaftHomeShellLabels,
    onServerSelected: (String) -> Unit,
    onServerOrderChange: (List<String>) -> Unit,
    onCreateServerClick: () -> Unit,
    onInviteHumanClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val joinCommunityActions =
        homeServerSwitcherJoinCommunityActions(
            servers = servers,
            labels = labels,
            includeChineseCommunity = prefersChineseCommunity
        )
    // Web ServerSwitcherMenu `hostedSwitchPending`: while a switch is pending the whole list sits
    // at 60% and takes no tap or drag; it comes back when the switch lands or fails.
    val switchPending = homeServerSwitchListPending(pendingServerId)
    val incomingOrder = servers.map { it.id }
    var order by remember { mutableStateOf(incomingOrder) }
    var pendingIncomingOrder by remember { mutableStateOf<List<String>?>(null) }
    val serversById = remember(servers) { servers.associateBy { it.id } }
    val density = LocalDensity.current
    val rowHeightPx = with(density) { HomeServerSwitcherMenuRowHeight.roundToPx().coerceAtLeast(1) }
    val initialScroll =
        remember(incomingOrder, currentServerId, rowHeightPx) {
            homeServerSwitcherInitialScroll(
                selectedIndex = incomingOrder.indexOf(currentServerId),
                serverCount = incomingOrder.size,
                rowHeightPx = rowHeightPx,
            )
        }
    val listState =
        rememberLazyListState(
            initialFirstVisibleItemIndex = initialScroll.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = initialScroll.firstVisibleItemScrollOffsetPx,
        )
    var initialRevealApplied by remember { mutableStateOf(incomingOrder.isNotEmpty()) }
    val rowStepPx = with(density) { HomeServerSwitcherMenuRowHeight.toPx().coerceAtLeast(1f) }
    val edgeScrollZonePx = with(density) { RaftSortEdgeScrollZone.toPx() }
    val edgeScrollSpeedPxPerSec = with(density) { RaftSortEdgeScrollSpeed.toPx() }
    var draggedId by remember { mutableStateOf<String?>(null) }
    var draggedStartIndex by remember { mutableStateOf(0) }
    var pointerViewportY by remember { mutableStateOf(0f) }
    var targetIndex by remember { mutableStateOf(-1) }

    LaunchedEffect(incomingOrder) {
        if (draggedId == null) {
            order = incomingOrder
            pendingIncomingOrder = null
        } else {
            pendingIncomingOrder = incomingOrder
        }
    }
    LaunchedEffect(order, currentServerId, rowHeightPx) {
        if (!initialRevealApplied && order.isNotEmpty() && draggedId == null) {
            initialRevealApplied = true
            val target =
                homeServerSwitcherInitialScroll(
                    selectedIndex = order.indexOf(currentServerId),
                    serverCount = order.size,
                    rowHeightPx = rowHeightPx,
                )
            if (target.firstVisibleItemIndex > 0 || target.firstVisibleItemScrollOffsetPx > 0) {
                listState.scrollToItem(target.firstVisibleItemIndex, target.firstVisibleItemScrollOffsetPx)
            }
        }
    }
    LaunchedEffect(draggedId) {
        if (draggedId == null) {
            pendingIncomingOrder?.let { nextOrder ->
                order = nextOrder
                pendingIncomingOrder = null
            }
        }
    }

    fun visibleServerRowBounds(): List<RaftSortRowBounds> =
        listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
            val key = info.key as? String ?: return@mapNotNull null
            val id = key.removePrefix("server-").takeIf { key.startsWith("server-") } ?: return@mapNotNull null
            val index = order.indexOf(id).takeIf { it >= 0 } ?: return@mapNotNull null
            RaftSortRowBounds(index = index, top = info.offset.toFloat(), size = info.size.toFloat())
        }

    fun recomputeDrag() {
        if (draggedId == null) return
        targetIndex = resolveSortTargetIndex(pointerViewportY, visibleServerRowBounds(), order.lastIndex)
    }

    LaunchedEffect(draggedId) {
        if (draggedId == null) return@LaunchedEffect
        runRaftSortAutoScrollLoop(
            listState = listState,
            isDragging = { draggedId != null },
            pointerViewportY = { pointerViewportY },
            edgeScrollZonePx = edgeScrollZonePx,
            edgeScrollSpeedPxPerSec = edgeScrollSpeedPxPerSec
        ) { delta, consumed ->
            recomputeDrag()
            raftLogInfo(
                "SlockServerSwitcher",
                "autoscroll delta=$delta consumed=$consumed pointerY=$pointerViewportY " +
                    "target=$targetIndex firstVisible=${listState.firstVisibleItemIndex}"
            )
        }
    }

    // web: the switcher hangs under the whole bar, 8dp in from each side
    // (`w-[calc(var(--anchor-width)-16px)]`), raft-ui PopoverContent `p-1`.
    HardShadowPanel(
        modifier = modifier.fillMaxWidth(),
        minWidth = 276.dp,
        maxWidth = HomeServerSwitcherMenuMaxWidth,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)
    ) {
        if (servers.isEmpty()) {
            Text(labels.noServersAvailable, style = RaftType.Caption, color = RaftColor.TextMutedGray, modifier = Modifier.padding(RaftAppSpacing.Md))
        } else {
            val serverListMaxHeight = homeServerSwitcherServerListMaxHeight(servers.size)
            val serverListModifier =
                if (serverListMaxHeight == null) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier.fillMaxWidth().height(serverListMaxHeight)
                }
            val serverLazyListModifier =
                if (serverListMaxHeight == null) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier.fillMaxSize()
                }
            Box(
                modifier =
                    serverListModifier
                        .clipToBounds()
                        .alpha(if (switchPending) HomeServerSwitchPendingAlpha else 1f)
                        .semantics { if (switchPending) disabled() }
            ) {
                LazyColumn(
                    state = listState,
                    modifier = serverLazyListModifier,
                    userScrollEnabled = draggedId == null
                ) {
                    items(order.size, key = { index -> "server-${order[index]}" }) { index ->
                        val server = serversById[order[index]] ?: return@items
                        if (draggedId == server.id) {
                            Spacer(Modifier.fillMaxWidth().height(HomeServerSwitcherMenuRowHeight))
                        } else {
                            ServerSwitcherRow(
                                server,
                                server.id == currentServerId,
                                mutedLabel = labels.serverNotificationsMuted,
                                dragHandleVisible = order.size > 1,
                                onClick = if (draggedId == null && !switchPending) ({ onServerSelected(server.id) }) else null
                            )
                        }
                    }
                }
                if (order.size > 1 && !switchPending) {
                    // Keep reorder ownership on the visible grip column. A long-press detector on
                    // the full LazyColumn competes with each row's clickable gesture on iOS, so a
                    // normal server tap can be swallowed before SelectServer is dispatched. The
                    // stable overlay still survives row replacement while dragging.
                    Box(
                        modifier =
                            Modifier
                                .matchParentSize(),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxHeight()
                                    .width(HomeServerSwitcherDragHandleWidth)
                                    .pointerInput(order) {
                                        // raft-ui 0.32.2 (#787): the drag starts after the 500ms touch hold.
                                        raftDetectDragGesturesAfterHold(
                                            onDragStart = { pos ->
                                                val target = resolveSortTargetIndex(pos.y, visibleServerRowBounds(), order.lastIndex)
                                                val id = order.getOrNull(target)
                                                if (id != null) {
                                                    draggedId = id
                                                    draggedStartIndex = target
                                                    pointerViewportY = pos.y
                                                    targetIndex = target
                                                    raftLogInfo("SlockServerSwitcher", "dragStart id=$id index=$target size=${order.size}")
                                                }
                                            },
                                            onDragEnd = {
                                                val active = draggedId
                                                var changed = false
                                                if (active != null && targetIndex >= 0 && targetIndex != draggedStartIndex) {
                                                    changed = true
                                                    val next = order.moveItem(active, targetIndex)
                                                    order = next
                                                    onServerOrderChange(next)
                                                }
                                                raftLogInfo("SlockServerSwitcher", "dragEnd changed=$changed from=$draggedStartIndex to=$targetIndex")
                                                draggedId = null
                                                targetIndex = -1
                                            },
                                            onDragCancel = {
                                                raftLogInfo("SlockServerSwitcher", "dragCancel id=$draggedId")
                                                draggedId = null
                                                targetIndex = -1
                                            }
                                        ) { change, dragAmount ->
                                            if (draggedId != null) {
                                                change.consume()
                                                pointerViewportY += dragAmount.y
                                                recomputeDrag()
                                            }
                                        }
                                    }
                        )
                    }
                }
                val active = draggedId
                if (active != null && targetIndex >= 0) {
                    val bounds = visibleServerRowBounds()
                    val targetRow = bounds.firstOrNull { it.index == targetIndex }
                    val lineY =
                        when {
                            targetRow != null && targetIndex >= draggedStartIndex -> targetRow.top + targetRow.size
                            targetRow != null -> targetRow.top
                            else -> bounds.maxByOrNull { it.index }?.let { it.top + it.size }
                        }
                    if (lineY != null) {
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .offset { IntOffset(0, lineY.roundToInt()) }
                                    .height(2.dp)
                                    .background(RaftColor.AccentPink)
                        )
                    }
                    serversById[active]?.let { server ->
                        ServerSwitcherRow(
                            server,
                            server.id == currentServerId,
                            mutedLabel = labels.serverNotificationsMuted,
                            dragHandleVisible = true,
                            pressed = true,
                            onClick = null,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .offset {
                                        val info = listState.layoutInfo
                                        IntOffset(
                                            0,
                                            resolveSortDraggedRowTop(
                                                pointerY = pointerViewportY,
                                                viewportStart = info.viewportStartOffset.toFloat(),
                                                viewportEnd = info.viewportEndOffset.toFloat(),
                                                rowSize = rowStepPx
                                            ).roundToInt()
                                        )
                                    }
                        )
                    }
                }
            }
        }
        // web `ContextMenuDivider` (raft-ui ContextMenuSeparator `my-1`): 4dp above and below the rule.
        Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(RaftAppStroke.Thin).background(RaftColor.BorderHairline))
        joinCommunityActions.forEach { action ->
            ServerSwitcherActionRow(action.label, onCreateServerClick)
        }
        ServerSwitcherActionRow(labels.switchOrCreateServer, onCreateServerClick)
        // Web ServerSwitcherMenu: "Invite Human" sits last, under "Switch or create
        // server", only for viewers holding `inviteMembers` (owner/admin).
        onInviteHumanClick?.let { ServerSwitcherActionRow(labels.inviteHuman, it, RaftLucideIconName.UserPlus) }
    }
}

/**
 * Reusable server selection popover panel matching Home's [ServerSwitcherPanel] visual chrome
 * ([HardShadowPanel] + [ServerSwitcherRow] + [ServerSwitcherAvatarTile]), scoped to picking a
 * server without unread badges, drag-reorder handles, or server-management footer actions.
 * Intended for flows (such as External Share) that must not mutate the app-wide selected server.
 */
@Composable
internal fun RaftServerSwitcherSelectionPanel(
    servers: List<RaftServerSwitcherItem>,
    selectedServerId: String?,
    onSelect: (RaftServerSwitcherItem) -> Unit,
    modifier: Modifier = Modifier,
    minWidth: Dp = 276.dp,
    maxWidth: Dp = HomeServerSwitcherMenuMaxWidth,
) {
    val density = LocalDensity.current
    val rowHeightPx = with(density) { HomeServerSwitcherMenuRowHeight.roundToPx().coerceAtLeast(1) }
    val initialScroll =
        remember(servers, selectedServerId, rowHeightPx) {
            homeServerSwitcherInitialScroll(
                selectedIndex = selectedServerId?.let { id -> servers.indexOfFirst { it.id == id } } ?: -1,
                serverCount = servers.size,
                rowHeightPx = rowHeightPx,
            )
        }
    val listState =
        rememberLazyListState(
            initialFirstVisibleItemIndex = initialScroll.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = initialScroll.firstVisibleItemScrollOffsetPx,
        )
    HardShadowPanel(
        modifier = modifier.fillMaxWidth(),
        minWidth = minWidth,
        maxWidth = maxWidth,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(4.dp)
    ) {
        val serverListMaxHeight = homeServerSwitcherServerListMaxHeight(servers.size)
        val serverListModifier =
            if (serverListMaxHeight == null) {
                Modifier.fillMaxWidth()
            } else {
                Modifier.fillMaxWidth().height(serverListMaxHeight)
            }
        val serverLazyListModifier =
            if (serverListMaxHeight == null) {
                Modifier.fillMaxWidth()
            } else {
                Modifier.fillMaxSize()
            }
        Box(modifier = serverListModifier.clipToBounds()) {
            LazyColumn(
                state = listState,
                modifier = serverLazyListModifier
            ) {
                items(servers.size, key = { index -> "server-${servers[index].id}" }) { index ->
                    val server = servers[index]
                    ServerSwitcherRow(
                        server = server,
                        selected = server.id == selectedServerId,
                        mutedLabel = "",
                        dragHandleVisible = false,
                        showUnread = false,
                        copyable = false,
                        onClick = { onSelect(server) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HardShadowPanel(
    modifier: Modifier = Modifier,
    minWidth: Dp,
    maxWidth: Dp,
    contentPadding: androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues(0.dp),
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    // raft-ui PopoverPopup without positioning; the rows bring their own padding.
    build.raft.designsystem.components.RaftPopoverSurface(
        modifier = modifier.widthIn(min = minWidth, max = maxWidth),
        width = null,
        contentPadding = contentPadding,
        content = content
    )
}

@Composable
internal fun ServerSwitcherRow(
    server: RaftServerSwitcherItem,
    selected: Boolean,
    mutedLabel: String,
    dragHandleVisible: Boolean = false,
    pressed: Boolean = false,
    showUnread: Boolean = true,
    copyable: Boolean = true,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val clickModifier =
        onClick?.let { Modifier.raftClickable(onClick = it, shape = RoundedCornerShape(RaftAppRadius.Chip), tier = RaftHoverTier.Highlight, selected = selected) } ?: Modifier
    // web ServerSwitcherMenu `SortableServerRow` / `ServerSwitcherRowLink`: `h-12`,
    // `rounded-chip`, `pl-2.5 pr-1 gap-2.5`; the avatar (AvatarSlot `switcher-row`: 35 by touch),
    // the name (callout medium, bold for the current server) over the `/slug` (mono meta, hint
    // ink), then the 16dp check on the current one, the unread count, the grip. The current server
    // is told by its bold name and check only: the web's `brand-soft` highlight follows the
    // pointer / keyboard focus, not the current row (it stopped lighting the focused first row).
    androidx.compose.foundation.layout.Row(
        modifier =
            modifier
                .fillMaxWidth()
                .height(HomeServerSwitcherMenuRowHeight)
                .background(
                    if (pressed) RaftColor.FillPressed else Color.Transparent,
                    RoundedCornerShape(RaftAppRadius.Chip)
                )
                .then(clickModifier)
                .padding(start = 10.dp, end = if (dragHandleVisible) 0.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ServerSwitcherAvatarTile(server, size = HomeServerSwitcherMenuAvatarSize)
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    server.name,
                    style = RaftType.Callout.withRaftFontWeight(if (selected) FontWeight.Bold else FontWeight.Medium),
                    color = RaftColor.TextBlack,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // A long press copies the name / the slug as shown ("/slug"); a tap still switches.
                    modifier = Modifier.weight(1f, fill = false).then(if (copyable) Modifier.raftCopyable(server.name) else Modifier)
                )
                if (server.publicPageLive) {
                    Spacer(Modifier.width(HomeServerPublicPageGlobeGap))
                    RaftPublicPageGlobe(live = true, size = HomeServerPublicPageGlobeSize)
                }
            }
            val shownSlug = server.slug.trim().takeIf { it.isNotBlank() }?.let { "/$it" }
            if (shownSlug != null) {
                Text(
                    shownSlug,
                    modifier = if (copyable) Modifier.raftCopyable(shownSlug) else Modifier,
                    style = RaftType.Caption.copy(fontFamily = RaftMonoFamily, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
                    color = RaftColor.ForegroundHint,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        // No "..." while a switch is pending (web ServerSwitcherMenu): the whole list dims.
        if (selected) {
            RaftLucideIcon(RaftLucideIconName.Check, Modifier.size(16.dp), color = raftArgbHex(RaftColor.TextBlack))
        }
        if (showUnread) {
            ServerSwitcherUnreadIndicator(server, current = selected, mutedLabel = mutedLabel)
        }
        if (dragHandleVisible) {
            // Flush with the row's end and 4dp after the check: it reaches back into the row's 10dp gap.
            Box(
                modifier =
                    Modifier
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            val dragLayout =
                                homeServerSwitcherDragHandleLayout(
                                    measuredWidthPx = placeable.width,
                                    desiredOverlapPx = (10.dp - HomeServerSwitcherDragHandleGap).roundToPx(),
                                )
                            layout(dragLayout.widthPx, placeable.height) {
                                placeable.placeRelative(dragLayout.offsetXPx, 0)
                            }
                        }
                        .width(HomeServerSwitcherDragHandleWidth),
                contentAlignment = Alignment.Center,
            ) {
                RaftLucideIcon(
                    HomeServerSwitcherDragHandleIconName,
                    Modifier.size(14.dp),
                    color = RaftColor.TextMutedGrayArgb
                )
            }
        }
    }
}

/**
 * web ServerRowUnread: nothing on the current server's row (you are already there) or when there
 * is nothing new; another server's unread Activity as the pink count, or, when that server's
 * notifications are muted, the gray mono count that reads "N, Notifications muted" to a screen
 * reader (never a bare number). Capped at 99+.
 */
@Composable
private fun ServerSwitcherUnreadIndicator(server: RaftServerSwitcherItem, current: Boolean, mutedLabel: String) {
    val unread = homeServerSwitcherRowUnread(server, current) ?: return
    // The switcher also renders outside the Home shell's designsystem theme.
    RaftDesignSystemTheme {
        if (unread.muted) {
            RaftMutedCount(
                unread.count,
                modifier = Modifier.clearAndSetSemantics { contentDescription = "${raftUnreadCountText(unread.count)}, $mutedLabel" }
            )
        } else {
            RaftUnreadCount(unread.count)
        }
    }
}

/** A server row's unread in the switcher ([ServerSwitcherUnreadIndicator]); null for none. */
internal data class HomeServerSwitcherRowUnread(val count: Int, val muted: Boolean)

internal fun homeServerSwitcherRowUnread(server: RaftServerSwitcherItem, current: Boolean): HomeServerSwitcherRowUnread? {
    if (current) return null
    val (count, muted) = raftServerMenuUnreadCount(server) ?: return null
    return HomeServerSwitcherRowUnread(count, muted)
}

@Composable
internal fun ServerSwitcherAvatarTile(server: RaftServerSwitcherItem, size: Dp = 32.dp) {
    val presentation = server.toServerSwitcherAvatarPresentation()
    Box(
        modifier =
            Modifier
                .size(size)
                // web AvatarSlot type="server" is raft-ui's Avatar, so the workspace tile keeps the
                // sticker's die-cut edge outside its ink edge (visible in dark), image or initial.
                .raftAppStickerDieCutEdge(RaftColor.StickerEdge)
                // raft-ui square avatar: sticker radius (4dp), ink tile.
                .clip(RoundedCornerShape(RaftAppRadius.Sticker))
                // No ink fill behind an uploaded image: a transparent server avatar must show the
                // surface it sits on (the yellow frame), not a black square. The ink tile belongs to
                // the initial-letter fallback only (ServerAvatarFallbackLabel draws it).
                .border(RaftAppStroke.Control, RaftColor.StickerInk, RoundedCornerShape(RaftAppRadius.Sticker)),
        contentAlignment = Alignment.Center
    ) {
        if (presentation.avatarWireValue == null) {
            ServerAvatarFallbackLabel(presentation.fallbackLabel, size)
        }
        presentation.avatarWireValue?.let { source ->
            if (source.toPixelAvatarSpec() != null) {
                // Visual-fixture pixel avatars use the same renderer as the compact header so
                // the connected comparison can prove one identity projection at both levels.
                RaftAppAvatar(
                    kind = RaftAvatarKind.Labeled,
                    avatarWireValue = source,
                    label = presentation.fallbackLabel,
                    modifier = Modifier.fillMaxSize(),
                    avatarSize = size,
                    borderWidth = 0.dp,
                    cacheSubject = RaftAvatarCacheSubject.Server(server.id),
                    cacheServerId = server.id
                )
            } else {
                // The invisible prewarm surface and visible tile share the typed mounted cache;
                // the mounted session coalesces an in-flight fetch for this server identity.
                RaftAvatarHttpImage(
                    source = source,
                    modifier = Modifier.fillMaxSize(),
                    cacheSubject = RaftAvatarCacheSubject.Server(server.id),
                    cacheServerId = server.id,
                    serverDiagnosticsId = server.id,
                    fallback = { ServerAvatarFallbackLabel(presentation.fallbackLabel, size) },
                    placeholder = {}
                )
            }
        }
    }
}

@Composable
private fun ServerAvatarFallbackLabel(label: String, tileSize: Dp = 32.dp) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(RaftColor.StickerInk, RoundedCornerShape(RaftAppRadius.Sticker)),
        contentAlignment = Alignment.Center
    ) {
    Text(
        label,
        // The mono line can be taller than a small tile (19dp from font x1.15): it overflows both
        // ways and stays centred, not cut to the tile and pushed down.
        modifier = Modifier.wrapContentHeight(unbounded = true),
        style =
            RaftType.Button.copy(
                fontFamily = raftMonoFamilyForWeight(FontWeight.Bold),
                // The 27dp header tile takes raft-ui's `sm` initial size.
                fontSize = if (tileSize < 32.dp) 13.sp else 17.sp,
                lineHeight = if (tileSize < 32.dp) 16.sp else 20.sp,
                fontWeight = FontWeight.Normal
            ),
        color = RaftColor.BrandYellow,
        maxLines = 1,
        textAlign = TextAlign.Center
    )
    }
}

internal data class ServerSwitcherAvatarPresentation(
    val avatarWireValue: String?,
    val fallbackLabel: String
)

internal fun RaftServerSwitcherItem.toServerSwitcherAvatarPresentation(): ServerSwitcherAvatarPresentation =
    ServerSwitcherAvatarPresentation(
        avatarWireValue = avatarUrl?.takeIf { it.isNotBlank() },
        fallbackLabel = name.take(1).uppercase()
    )

internal fun homeHeaderServerIdentity(
    currentServerId: String,
    currentServerName: String,
    servers: List<RaftServerSwitcherItem>
): RaftServerSwitcherItem {
    val matched = servers.firstOrNull { server -> server.id == currentServerId }
    return matched?.copy(name = matched.name.ifBlank { currentServerName })
        ?: RaftServerSwitcherItem(
            id = currentServerId,
            name = currentServerName,
            slug = currentServerId
        )
}

@Composable
private fun ServerSwitcherAvatarPrewarmSurface(
    servers: List<RaftServerSwitcherItem>
) {
    val remoteAvatars =
        servers.mapNotNull { server ->
            val source =
                server.toServerSwitcherAvatarPresentation().avatarWireValue
                    ?: return@mapNotNull null
            if (source.toPixelAvatarSpec() != null) null else server to source
        }
    if (remoteAvatars.isEmpty()) return
    Box(
        modifier =
            Modifier
                .size(1.dp)
                .alpha(0f)
                .clipToBounds()
    ) {
        remoteAvatars.forEach { (server, source) ->
            key(server.id, source) {
                RaftAvatarHttpImage(
                    source = source,
                    modifier = Modifier.fillMaxSize(),
                    cacheSubject = RaftAvatarCacheSubject.Server(server.id),
                    cacheServerId = server.id,
                    serverDiagnosticsId = server.id,
                    diagnosticsRole = "prewarm"
                )
            }
        }
    }
}

@Composable
private fun ServerSwitcherActionRow(
    label: String,
    onClick: () -> Unit,
    iconName: RaftLucideIconName = RaftLucideIconName.Plus
) {
    androidx.compose.foundation.layout.Row(
        // web ServerSwitcherMenu `SWITCHER_ACTION_CLASS`: `min-h-9 px-2.5 py-1.5 gap-2.5
        // rounded-chip`, callout medium, a 16dp muted icon.
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .clip(RoundedCornerShape(RaftAppRadius.Chip))
                .raftClickable(onClick = onClick, shape = RoundedCornerShape(RaftAppRadius.Chip), tier = RaftHoverTier.Highlight)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RaftLucideIcon(iconName, Modifier.size(16.dp), color = raftArgbHex(RaftColor.ForegroundMuted))
        Text(
            label,
            style = RaftType.Callout.withRaftFontWeight(FontWeight.Medium),
            color = RaftColor.TextBlack,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Visual fixture: every sidebar row type, selected and default, as the Home list draws them
 * (raft-ui phone SidebarItem: at least 44dp, 1dp margin above and below). Selecting a row
 * never changes its size.
 */
@Composable
internal fun HomeSidebarRowStatesVisualContent() {
    RaftDesignSystemTheme {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(RaftColor.SurfaceCream)
                    .padding(vertical = 16.dp)
        ) {
            val rowModifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
            HomeSidebarEntryRow(RaftLucideIconName.Search, "Search", modifier = rowModifier, selected = true)
            HomeSidebarEntryRow(RaftLucideIconName.Bookmark, "Saved", modifier = rowModifier)
            HomeSidebarChannelRow(name = "general", symbol = "#", modifier = rowModifier, selected = true)
            HomeSidebarChannelRow(name = "design", symbol = "#", modifier = rowModifier)
            HomeSidebarDirectMessageRow(name = "artin", avatarLabel = "AR", modifier = rowModifier, selected = true)
            HomeSidebarDirectMessageRow(name = "Cindy", avatarLabel = "CI", modifier = rowModifier)
        }
    }
}

/**
 * Visual fixture: the top of the phone Home with the Assistant row (web phone Home, slock
 * #14598): Saved with its count, Drafts, then Assistant with Ottie's face, the names on one line.
 */
@Composable
internal fun HomeAssistantRowVisualContent() {
    RaftDesignSystemTheme {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(RaftTheme.colors.layerCanvas)
                    .padding(vertical = 16.dp)
        ) {
            val rowModifier = Modifier.padding(horizontal = HomeListRowHorizontalPadding)
            HomeSidebarEntryRow(RaftLucideIconName.Bookmark, stringResource(Res.string.home_nav_saved), modifier = rowModifier, trailing = { RaftSidebarItemMeta("3") })
            HomeSidebarEntryRow(RaftLucideIconName.Pencil, stringResource(Res.string.home_nav_drafts), modifier = rowModifier)
            HomeSidebarAssistantRow(rowModifier, onClick = {})
        }
    }
}

/**
 * Search / Activity / Saved at the top of the Home list: a raft-ui SidebarItem
 * ([RaftSidebarItem]) led by a lucide icon. [trailing] is the count (Activity's pink
 * unread count, Saved's quiet number).
 */
@Composable
private fun HomeSidebarEntryRow(
    icon: RaftLucideIconName,
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    RaftSidebarItem(
        title = label,
        modifier = modifier,
        onClick = onClick,
        selected = selected,
        leading = { HomeSidebarLucideIcon(icon) },
        trailing = trailing,
        variant = RaftSidebarItemVariant.Entry
    )
}

/**
 * The phone Home's Assistant row (web Sidebar `mobileInline` Assistant entry, slock #14598): the
 * entry row with Ottie's round face ([HomeAssistantFace], 24dp) where Saved and Drafts have a
 * 20dp glyph, overhanging the 20dp icon column by 2dp on each side so the name lines up with
 * theirs (web `-mx-0.5`). Labelled `layout.sidebar.assistant`; no count; never selected (the page
 * it opens is pushed over Home).
 */
@Composable
internal fun HomeSidebarAssistantRow(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    RaftSidebarItem(
        title = stringResource(Res.string.home_nav_assistant),
        modifier = modifier.testTag(HomeSidebarAssistantRowTestTag),
        onClick = onClick,
        selected = false,
        leading = { HomeAssistantFace(Modifier.requiredSize(HomeAssistantFaceSize)) },
        variant = RaftSidebarItemVariant.Entry,
    )
}

/** Web `OttieRailAvatar size={24}`: the row's face, 4dp larger than an entry row's 20dp glyph. */
internal val HomeAssistantFaceSize = 24.dp

/** Web `data-testid="sidebar-assistant-row"` analogue. */
internal const val HomeSidebarAssistantRowTestTag = "home-sidebar-assistant-row"

/**
 * Ottie's round face (web `OttieRailAvatar`): the rail crop of the curious pose (cream baked in,
 * the 84px crop for every density) in a [RaftStickerDisc]. Decorative: the row names it.
 */
@Composable
internal fun HomeAssistantFace(modifier: Modifier = Modifier, size: Dp = HomeAssistantFaceSize) {
    RaftStickerDisc(size = size, modifier = modifier) {
        Image(
            painter = painterResource(Res.drawable.assistant_ottie_rail),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * A lucide glyph the designsystem does not draw, in the enclosing sidebar row's icon ink
 * (`foreground-hint`, `sticker-ink` on a selected row): in the leading slot at the row's
 * icon size ([raftSidebarItemIconSize]: 16dp, 20dp in an entry row), 14dp after the name
 * and in the aside (`SidebarItemMetaIcon`).
 */
@Composable
private fun HomeSidebarLucideIcon(icon: RaftLucideIconName, size: Dp = raftSidebarItemIconSize()) {
    RaftLucideIcon(icon, Modifier.size(size), color = raftArgbHex(LocalRaftContentColor.current))
}

internal fun formatHomeSavedCount(savedCount: Int): String? =
    formatHomeSidebarBadgeCount(savedCount)

/**
 * Formats the Home sidebar Drafts count badge: hidden at 0, capped at `"99+"`, and suffixed with
 * `"+"` (e.g. `"50+"`) when server-side Artifact review drafts hit the summary cap (`hasMore`).
 */
internal fun formatHomeDraftsCount(draftsCount: Int, hasMore: Boolean = false): String? =
    when {
        draftsCount <= 0 -> null
        draftsCount >= 100 -> "99+"
        hasMore -> "$draftsCount+"
        else -> draftsCount.toString()
    }

/**
 * The long-press of a Home row or section header. The designsystem part takes it as its own
 * long click (`combinedClickable`: the press look, the long-click action and its label for
 * TalkBack / VoiceOver, and a long press that does not also click). A long click has no touch
 * point, so the menu opens under the part's bounds: [anchorModifier] keeps them live
 * (re-captured on every placement, so a scrolled or recycled row anchors where it is now).
 */
private class HomeSidebarLongClick(
    val anchorModifier: Modifier,
    val onLongClick: (() -> Unit)?
)

@Composable
private fun rememberHomeSidebarLongClick(
    identity: String,
    onLongPress: ((RaftPopoverAnchor) -> Unit)?
): HomeSidebarLongClick {
    val anchorRef = remember(identity) { RaftLiveRootAnchorRef(identity = identity) }
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val hasLongPress = onLongPress != null
    return remember(anchorRef, hasLongPress) {
        if (hasLongPress) {
            HomeSidebarLongClick(
                anchorModifier = Modifier.raftCaptureLiveRootAnchor(anchorRef),
                onLongClick = {
                    anchorRef.resolve(RaftPopoverLocalPoint.BottomStart)?.let { anchor -> currentOnLongPress?.invoke(anchor) }
                }
            )
        } else {
            HomeSidebarLongClick(anchorModifier = Modifier, onLongClick = null)
        }
    }
}

/** A conversation name: user content, so Han characters keep the zh-Hans forms in any UI language. */
private fun homeSidebarUserContentName(name: String): AnnotatedString =
    AnnotatedString(name, spanStyles = listOf(AnnotatedString.Range(SpanStyle(localeList = RaftUserContentLocaleList), 0, name.length)))

/**
 * raft-ui SidebarItem tone of a Home conversation row: not joined reads `away` (unless it is
 * the current place), muted `muted`, a loud unread `unread` (a 700 name).
 */
/**
 * What a Home channel row draws at its end (web Sidebar.tsx `ChannelRow` with
 * `getChannelUnreadIndicatorState` and `getChannelUnreadSegments`): the channel's unread and its
 * followed threads with new replies are one pink count (`N`, `N · [thread] M`, `[thread] M`) in a
 * joined, unmuted channel, and the same segments as a grey count in a muted or not-joined one
 * (unread contract S1); a not-joined channel with new messages and no count shows the quiet new
 * dot (R10, the summary's `hasNew`); the @ sticker shows for a joined channel with an unread
 * mention; the draft pencil only when nothing is unread.
 */
internal data class HomeChannelRowMarks(
    val mention: Boolean,
    val loudCount: Int,
    val loudThreadCount: Int,
    /** The grey count's unread segment (0 = not shown). */
    val quietCount: Int,
    /** The grey count's `[thread] M` segment (0 = not shown). */
    val quietThreadCount: Int,
    val showDraft: Boolean,
    /**
     * Marked unread with nothing counted (botiverse/slock #11795, web `showMarkedUnreadDot`): the
     * quiet unread dot where a count would be, before the draft pencil.
     */
    val markedUnreadDot: Boolean = false,
    /** web `showQuietNewDot`: not joined, nothing counted, and the summary says there is something new. */
    val newDot: Boolean = false,
    /** web `unreadTone`: the unread name of a loud count, or of a marked row in a joined, unmuted channel. */
    val unreadTone: Boolean = loudCount > 0 || loudThreadCount > 0,
) {
    val loud: Boolean
        get() = loudCount > 0 || loudThreadCount > 0

    val quiet: Boolean
        get() = quietCount > 0 || quietThreadCount > 0
}

internal fun homeChannelRowMarks(
    unreadCount: Int,
    followedThreadUnreadCount: Int,
    mentioned: Boolean,
    joined: Boolean,
    muted: Boolean,
    hasDraft: Boolean,
    markedUnread: Boolean = false,
    hasNew: Boolean = false,
): HomeChannelRowMarks {
    val unread = unreadCount.coerceAtLeast(0)
    val threads = followedThreadUnreadCount.coerceAtLeast(0)
    val hasUnread = unread > 0 || threads > 0
    val loud = hasUnread && joined && !muted
    val quiet = hasUnread && !loud
    val newDot = !hasUnread && !joined && hasNew
    val markedUnreadDot = !hasUnread && !newDot && markedUnread
    return HomeChannelRowMarks(
        mention = mentioned && joined,
        loudCount = if (loud) unread else 0,
        loudThreadCount = if (loud) threads else 0,
        // The grey count shows the pink count's segments (web getChannelUnreadSegments).
        quietCount = if (quiet) unread else 0,
        quietThreadCount = if (quiet) threads else 0,
        showDraft = hasDraft && !hasUnread && !newDot && !markedUnreadDot,
        markedUnreadDot = markedUnreadDot,
        newDot = newDot,
        unreadTone = loud || (markedUnreadDot && joined && !muted),
    )
}

internal fun homeConversationRowTone(
    muted: Boolean,
    joined: Boolean,
    selected: Boolean,
    loudUnread: Boolean
): RaftRowTone =
    when {
        !joined && !selected -> RaftRowTone.Away
        muted -> RaftRowTone.Muted
        loudUnread -> RaftRowTone.Unread
        else -> RaftRowTone.Default
    }

/**
 * A channel in the Home list: raft-ui SidebarChannelItem ([RaftSidebarChannelItem]) for `#`
 * and private channels; a joint channel's `git-branch`, a public-page channel's globe, the
 * external channel's two people, the Slack mark and the Feishu chat-app glyph go through the same
 * [RaftSidebarItem] with their own glyph. Right after the name: the muted bell. At the row's end
 * (in the unread count's column, botiverse/slock #17858 ChannelRow / Kirby InboxItem rule): a
 * bridged channel's stopped sync ([RaftBridgeSyncBadge]; shrinks to its 6dp warning pixel when the
 * full channel name and full badge don't both fit), followed by the pink unread count, else the
 * grey number of a quiet (muted / not joined) unread, else the draft pencil. [menuOpen]: this row's
 * long-press menu is open.
 */
@Composable
internal fun HomeSidebarChannelRow(
    name: String,
    symbol: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    joined: Boolean = true,
    muted: Boolean = false,
    unreadCount: Int = 0,
    markedUnread: Boolean = false,
    hasNew: Boolean = false,
    mentioned: Boolean = false,
    followedThreadUnreadCount: Int = 0,
    hasDraft: Boolean = false,
    bridgeProvider: String? = null,
    bridgeSyncProblem: RaftBridgeSyncProblem? = null,
    bridgeSyncReason: RaftBridgeSyncReason? = null,
    interactionIdentity: String = "channel:$symbol:$name",
    menuOpen: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongPress: ((RaftPopoverAnchor) -> Unit)? = null,
    selectionChecked: Boolean? = null,
    selectionRowKey: String = interactionIdentity,
) {
    val marks =
        homeChannelRowMarks(
            unreadCount = unreadCount,
            followedThreadUnreadCount = followedThreadUnreadCount,
            mentioned = mentioned,
            joined = joined,
            muted = muted,
            hasDraft = hasDraft,
            markedUnread = markedUnread,
            hasNew = hasNew
        )
    val loudCount = marks.loudCount
    val loudThreadCount = marks.loudThreadCount
    val showDraft = marks.showDraft
    val mutedIcon = homeConversationMutedIndicatorIcon(muted)
    val titleTrailing: (@Composable () -> Unit)? =
        mutedIcon?.let { icon ->
            { HomeSidebarLucideIcon(icon, HomeSidebarMetaIconSize) }
        }
    val markedUnreadDescription =
        if (marks.markedUnreadDot) stringResource(Res.string.home_sidebar_marked_unread) else null
    val newMessagesDescription = if (marks.newDot) stringResource(Res.string.home_sidebar_new_messages) else null
    val aside: (@Composable RowScope.() -> Unit)? =
        when {
            marks.quiet -> {
                { RaftSidebarItemMetaCount(count = marks.quietCount, threadCount = marks.quietThreadCount) }
            }
            // web ChannelRow `showQuietNewDot`: a not-joined channel with new messages (no count).
            marks.newDot -> {
                { RaftQuietUnreadDot(contentDescription = newMessagesDescription) }
            }
            // web ChannelRow `showMarkedUnreadDot`: unread with no count, before the draft pencil.
            marks.markedUnreadDot -> {
                { RaftQuietUnreadDot(contentDescription = markedUnreadDescription) }
            }
            showDraft -> {
                { HomeSidebarLucideIcon(RaftLucideIconName.Pencil, HomeSidebarMetaIconSize) }
            }
            else -> null
        }
    // Web ChannelRow (#17858): @mention, then stopped-sync Badge at the row's end, then count / dot / pencil.
    val mentionDescription = if (marks.mention) stringResource(Res.string.activity_list_mentioned_you) else null
    val trailingForCompact: (Boolean, Boolean) -> (@Composable RowScope.() -> Unit)? = { compactSyncBadge, forMeasurement ->
        if (marks.mention || bridgeSyncProblem != null || aside != null) {
            {
                if (marks.mention) {
                    RaftMentionMarker(contentDescription = mentionDescription)
                }
                if (bridgeSyncProblem != null) {
                    RaftBridgeSyncBadge(
                        problem = bridgeSyncProblem,
                        bridgeProvider = bridgeProvider,
                        reason = bridgeSyncReason,
                        compact = compactSyncBadge,
                        openOnLongPress = false,
                        forMeasurement = forMeasurement,
                    )
                }
                aside?.invoke(this)
            }
        } else {
            null
        }
    }
    val tone = homeConversationRowTone(muted = muted, joined = joined, selected = selected, loudUnread = marks.unreadTone)
    val longClick = rememberHomeSidebarLongClick(interactionIdentity, onLongPress)
    val title = remember(name) { homeSidebarUserContentName(name) }
    val longClickLabel = longClick.onLongClick?.let { stringResource(Res.string.home_sidebar_row_menu_action) }
    val renderRowForCompact: @Composable (Modifier, Boolean) -> Unit = { itemModifier, compactSyncBadge ->
        val rowModifier = itemModifier.then(longClick.anchorModifier)
        val rowTrailing = trailingForCompact(compactSyncBadge, false)
        traceMarkdownSection(RaftHomeTraceNames.CHANNEL_ROW_RENDER, name.length) {
            if (symbol == "#" || symbol == "lock") {
                RaftSidebarChannelItem(
                    name = title,
                    modifier = rowModifier,
                    onClick = onClick,
                    selected = selected,
                    tone = tone,
                    isPrivate = symbol == "lock",
                    unreadCount = loudCount,
                    threadCount = loudThreadCount,
                    trailing = rowTrailing,
                    onLongClick = longClick.onLongClick,
                    onLongClickLabel = longClickLabel,
                    menuOpen = menuOpen,
                    titleTrailing = titleTrailing
                )
            } else {
                RaftSidebarItem(
                    title = title,
                    modifier = rowModifier,
                    onClick = onClick,
                    selected = selected,
                    tone = tone,
                    onLongClick = longClick.onLongClick,
                    onLongClickLabel = longClickLabel,
                    menuOpen = menuOpen,
                    titleTrailing = titleTrailing,
                    leading = { HomeSidebarChannelGlyph(symbol) },
                    trailing =
                        if (rowTrailing != null || marks.loud) {
                            {
                                rowTrailing?.invoke(this)
                                RaftSidebarItemMarks(unreadCount = loudCount, threadCount = loudThreadCount, countDescription = null)
                            }
                        } else {
                            null
                        }
                )
            }
        }
    }
    val renderItem: @Composable (Modifier) -> Unit =
        if (bridgeSyncProblem == null) {
            { itemModifier -> renderRowForCompact(itemModifier, false) }
        } else {
            { itemModifier ->
                val wideRow = RaftTheme.controls.sidebarRowHeight
                val fine = RaftTheme.pointerInput == RaftPointerInput.Fine
                val restingWeight = if (wideRow != null) FontWeight.Medium else FontWeight.SemiBold
                val titleWeight = if (selected || tone == RaftRowTone.Unread) FontWeight.Bold else restingWeight
                val titleStyle =
                    (if (wideRow != null) RaftTheme.typography.subhead else RaftTheme.typography.body)
                        .copy(fontWeight = titleWeight)
                val measurer = rememberTextMeasurer()
                // The title as RaftText draws it, CJK/Latin gaps included (RaftAutospace.kt).
                val measuredTitle = rememberRaftAutospaced(title, titleStyle)
                SubcomposeLayout(itemModifier) { constraints ->
                    val compact =
                        if (constraints.hasBoundedWidth) {
                            val fullTitleWidth =
                                measurer.measure(
                                    text = measuredTitle,
                                    style = titleStyle,
                                    softWrap = false,
                                    maxLines = 1,
                                ).size.width
                            val mutedWidth = if (mutedIcon != null) (4.dp + HomeSidebarMetaIconSize).roundToPx() else 0
                            val fullTrailingWidth =
                                subcompose("sync-trailing-measure") {
                                    Box(Modifier.clearAndSetSemantics {}) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            trailingForCompact(false, true)?.invoke(this)
                                            if (marks.loud) {
                                                RaftSidebarItemMarks(
                                                    unreadCount = loudCount,
                                                    threadCount = loudThreadCount,
                                                    countDescription = null,
                                                )
                                            }
                                        }
                                    }
                                }.sumOf { it.measure(Constraints()).width }
                            val padX = if (fine) 8.dp else 12.dp
                            val leadingWidth = if (fine && wideRow != null) 16.dp else 19.dp
                            val chromeWidth = (padX * 2 + leadingWidth + 8.dp + 8.dp).roundToPx()
                            fullTitleWidth + mutedWidth + fullTrailingWidth + chromeWidth > constraints.maxWidth
                        } else {
                            false
                        }
                    val placeables =
                        subcompose("row") {
                            renderRowForCompact(Modifier, compact)
                        }.map { it.measure(constraints) }
                    val width = placeables.maxOfOrNull { it.width } ?: constraints.minWidth
                    val height = placeables.maxOfOrNull { it.height } ?: constraints.minHeight
                    layout(width, height) {
                        for (placeable in placeables) {
                            placeable.placeRelative(0, 0)
                        }
                    }
                }
            }
        }
    if (selectionChecked != null) {
        HomeSidebarSelectableRowWrapper(
            rowKey = selectionRowKey,
            checked = selectionChecked,
            onToggle = { onClick?.invoke() },
            modifier = modifier,
            content = renderItem,
        )
    } else {
        renderItem(modifier)
    }
}

/**
 * The glyph of a [homeChannelSymbol] (`SidebarItemChannelIcon`): `#`, lock, joint branch, the
 * external channel's two people, the Slack mark or the public-page globe, at [size] in the current ink ([LocalRaftContentColor]). Home sidebar rows
 * draw it at the row's icon size; Activity draws it in a list row's channel tile and as a card's
 * title icon.
 */
@Composable
internal fun HomeSidebarChannelGlyph(symbol: String, size: Dp = raftSidebarItemIconSize(), modifier: Modifier = Modifier) {
    when (symbol) {
        "#" -> RaftGlyphIcon(RaftGlyph.Hash, modifier = modifier, size = size)
        "lock" -> RaftGlyphIcon(RaftGlyph.Private, modifier = modifier, size = size)
        else ->
            RaftChannelKindGlyph.fromSymbol(symbol)?.let { glyph ->
                RaftChannelKindIcon(glyph, size = size, color = raftArgbHex(LocalRaftContentColor.current), modifier = modifier)
            } ?: RaftLucideIcon(symbol, modifier.size(size), color = raftArgbHex(LocalRaftContentColor.current))
    }
}

/**
 * A Home list section header: raft-ui SidebarSectionHeader ([RaftSidebarSectionHeader]) with
 * the section's controls (sort, create), the pink attention pixel while a collapsed section
 * holds something unread, and a long-press that opens the section menu (web right-click /
 * long-press) under the header; [menuOpen] while that menu is open. [longPressIdentity] must
 * name the section (an id, not its label), so two same-named sections never share a popover
 * anchor.
 */
@Composable
private fun HomeSidebarSectionHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    longPressIdentity: String,
    modifier: Modifier = Modifier,
    attention: Boolean = false,
    emoji: String? = null,
    sortLabel: String? = null,
    onSortClick: ((RaftPopoverAnchor) -> Unit)? = null,
    addLabel: String? = null,
    addAnchorIdentity: String? = null,
    onAddClick: (() -> Unit)? = null,
    onAddAnchorClick: ((RaftPopoverAnchor) -> Unit)? = null,
    addEnabled: Boolean = true,
    menuOpen: Boolean = false,
    sortMenuOpen: Boolean = false,
    addMenuOpen: Boolean = false,
    onLongPress: ((RaftPopoverAnchor) -> Unit)? = null,
    selectionMode: Boolean = false,
    sectionSelection: HomeSidebarSectionSelection? = null,
    selectedCountInSection: Int = 0,
    sectionSelectionTag: String? = null,
    onToggleSectionSelection: (() -> Unit)? = null,
) {
    val showSelectionCheckbox = selectionMode && sectionSelection != null && onToggleSectionSelection != null
    val hasSort = !selectionMode && sortLabel != null && onSortClick != null
    val hasAdd = !selectionMode && addLabel != null && (onAddClick != null || onAddAnchorClick != null)
    val longClick = rememberHomeSidebarLongClick("section-header:$longPressIdentity", if (selectionMode) null else onLongPress)
    val displayTitle =
        if (selectionMode && !expanded && selectedCountInSection > 0) {
            "$title ${stringResource(Res.string.home_sidebar_selection_section_selected, selectedCountInSection)}"
        } else {
            title
        }
    val selectSectionA11y =
        if (showSelectionCheckbox) {
            stringResource(Res.string.home_sidebar_selection_select_all_in_section, title)
        } else {
            null
        }
    val headerIcon: (@Composable () -> Unit)? =
        if (showSelectionCheckbox || emoji != null) {
            {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showSelectionCheckbox) {
                        RaftCheckbox(
                            checked = sectionSelection == HomeSidebarSectionSelection.All,
                            indeterminate = sectionSelection == HomeSidebarSectionSelection.Some,
                            onCheckedChange = { onToggleSectionSelection?.invoke() },
                            modifier =
                                Modifier
                                    .then(sectionSelectionTag?.let { Modifier.testTag(it) } ?: Modifier)
                                    .semantics { selectSectionA11y?.let { contentDescription = it } },
                        )
                    }
                    if (emoji != null) {
                        RaftText(emoji, style = RaftTheme.typography.footnote, maxLines = 1)
                    }
                }
            }
        } else {
            null
        }
    RaftSidebarSectionHeader(
        title = displayTitle,
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        modifier = modifier.then(longClick.anchorModifier),
        onLongClick = longClick.onLongClick,
        onLongClickLabel = longClick.onLongClick?.let { stringResource(Res.string.home_sidebar_section_menu_action, title) },
        menuOpen = menuOpen,
        count = count,
        attention = attention,
        icon = headerIcon,
        actions =
            if (hasSort || hasAdd) {
                {
                    if (sortLabel != null && onSortClick != null) HomeSidebarSortAction(sortLabel, onSortClick, menuOpen = sortMenuOpen)
                    if (addLabel != null) {
                        when {
                            onAddAnchorClick != null ->
                                HomeSidebarAddAction(
                                    identity = addAnchorIdentity ?: addLabel,
                                    label = addLabel,
                                    onClick = onAddAnchorClick,
                                    enabled = addEnabled,
                                    menuOpen = addMenuOpen,
                                )
                            onAddClick != null ->
                                RaftSidebarSectionAction(RaftGlyph.Plus, addLabel, onAddClick, enabled = addEnabled, menuOpen = addMenuOpen)
                        }
                    }
                }
            } else {
                null
            }
    )
}

/**
 * raft-ui `SidebarList` round a section's rows on a touch screen: `py-2` above and below them (7dp
 * here, the rows keep their own 1dp margin) and, for an expanded section with nothing in it yet,
 * `min-h-7` (28dp). Nothing with a mouse or trackpad: the wide/desktop sidebar keeps its spacing.
 */
@Composable
private fun HomeSidebarListEdge(height: Dp) {
    if (RaftTheme.pointerInput != RaftPointerInput.Fine) Spacer(Modifier.fillMaxWidth().height(height))
}

private val HomeSidebarListEdgeInset = 7.dp
private val HomeSidebarEmptyListHeight = 28.dp

/** The section's Sort control, `arrow-down-up` (icon standard: sort is ↓↑, as on web); the sort menu opens under it. */
@Composable
private fun HomeSidebarSortAction(label: String, onClick: (RaftPopoverAnchor) -> Unit, menuOpen: Boolean = false) {
    val anchorRef = remember(label) { RaftLiveRootAnchorRef(identity = label) }
    RaftSidebarSectionAction(
        glyph = RaftGlyph.ArrowDownUp,
        tooltip = label,
        onClick = { anchorRef.resolve(RaftPopoverLocalPoint.BottomStart)?.let(onClick) },
        modifier = Modifier.raftCaptureLiveRootAnchor(anchorRef),
        menuOpen = menuOpen
    )
}

/** A custom section's `+` control when its action menu pops over under it on wide viewports. */
@Composable
private fun HomeSidebarAddAction(
    identity: String,
    label: String,
    onClick: (RaftPopoverAnchor) -> Unit,
    enabled: Boolean = true,
    menuOpen: Boolean = false,
) {
    val anchorRef = remember(identity) { RaftLiveRootAnchorRef(identity = identity) }
    RaftSidebarSectionAction(
        glyph = RaftGlyph.Plus,
        tooltip = label,
        onClick = { anchorRef.resolve(RaftPopoverLocalPoint.BottomStart)?.let(onClick) },
        modifier = Modifier.raftCaptureLiveRootAnchor(anchorRef),
        enabled = enabled,
        menuOpen = menuOpen,
    )
}

// #372 React parity: outlined-circle + gray-bar skeleton row sized like a
// sidebar row (44dp, 1dp margins, 8dp start padding) so the loaded
// conversation list replaces the skeletons in place. RaftAppSkeleton is fully static (no
// shimmer), which keeps visual captures deterministic.
/** A server with nothing cached yet, still loading, shows skeleton rows in the drawer. */
private fun RaftHomeServerDrawerHostedSection.showsHomeServerDrawerSkeleton(): Boolean =
    !hasCachedConversations &&
        header.status in setOf(HomeServerDrawerLoadStatus.Unloaded, HomeServerDrawerLoadStatus.Loading)

@Composable
private fun HomeSidebarSkeletonRow(modifier: Modifier = Modifier) {
    Row(
        modifier =
            modifier
                .padding(vertical = 1.dp)
                .fillMaxWidth()
                .height(HomeSidebarSkeletonRowHeight)
                .padding(start = HomeSidebarSkeletonRowStartPadding, end = RaftAppSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RaftAppSkeleton(modifier = Modifier.size(ChannelAvatarSize), variant = RaftAppSkeletonVariant.Circle)
        RaftAppSkeleton(
            modifier =
                Modifier
                    .padding(start = SidebarActionLabelGap)
                    .weight(1f, fill = false)
                    .width(HomeLoadingSkeletonLineWidth)
                    .height(HomeLoadingSkeletonLineHeight),
            variant = RaftAppSkeletonVariant.Line
        )
    }
}

@Composable
private fun RaftSidebarSortOverlay(
    title: String,
    items: List<RaftHomeConversationItem>,
    saveLabel: String,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
    cacheServerId: String? = null,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver
) {
    // The sheet owns the order the person is building. A realtime tick (a new message, a
    // presence change) hands in new item objects for the same rows: it must neither reset
    // that order nor cancel a drag, so state is keyed on nothing and only reconciled by id.
    val itemIds = remember(items) { items.map { it.id } }
    var userOrder by remember { mutableStateOf(itemIds) }
    val order = remember(userOrder, itemIds) { reconcileSidebarSortOrder(userOrder, itemIds) }
    val itemsById = remember(items) { items.associateBy { it.id } }
    val density = LocalDensity.current
    val edgeScrollZonePx = with(density) { RaftSortEdgeScrollZone.toPx() }
    val edgeScrollSpeedPxPerSec = with(density) { RaftSortEdgeScrollSpeed.toPx() }
    val listState = rememberLazyListState()

    // Content-space drag model. The LazyColumn item order and layout stay FIXED
    // while a row is dragged: the list does NOT reflow. Reflowing every row each
    // frame (the previous approach) was inherently jittery under auto-scroll —
    // the target changed every frame, and the dragged placeholder disposing and
    // recomposing as it scrolled off/back churned the reflow basis and shoved the
    // list (task #356 device feedback). Instead we track the finger's viewport Y,
    // resolve a single drop target against the current visible-row layout, draw a
    // floating copy under the finger + an insertion line at the target, and
    // commit the reorder once on drop.
    var draggedId by remember { mutableStateOf<String?>(null) }
    var draggedStartIndex by remember { mutableStateOf(0) }
    // Height of the held row as laid out (a sidebar row grows with the font scale): its
    // placeholder keeps that slot and the floating copy is centred on the finger with it.
    var draggedRowSizePx by remember { mutableStateOf(0f) }
    var pointerViewportY by remember { mutableStateOf(0f) }
    var targetIndex by remember { mutableStateOf(-1) }
    // Debounced copy of targetIndex that drives the live position numbers. The
    // raw target changes every frame under auto-scroll, which made the numbers
    // flicker wildly (device feedback: "dragging 6 kept becoming 13"). Numbers
    // only renumber after the target has been stable for a beat; the insertion
    // line and the actual drop keep using the raw, immediate target.
    var settledTargetIndex by remember { mutableStateOf(-1) }
    LaunchedEffect(draggedId, targetIndex) {
        if (draggedId == null) {
            settledTargetIndex = -1
        } else if (settledTargetIndex < 0) {
            settledTargetIndex = targetIndex
        } else if (targetIndex != settledTargetIndex) {
            delay(200)
            settledTargetIndex = targetIndex
        }
    }

    fun visibleSortRowBounds(): List<RaftSortRowBounds> =
        listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
            val key = info.key as? String ?: return@mapNotNull null
            val id = key.removePrefix("sort-").takeIf { key.startsWith("sort-") } ?: return@mapNotNull null
            val index = order.indexOf(id).takeIf { it >= 0 } ?: return@mapNotNull null
            RaftSortRowBounds(index = index, top = info.offset.toFloat(), size = info.size.toFloat())
        }

    fun recomputeDrag() {
        if (draggedId == null) return
        targetIndex = resolveSortTargetIndex(pointerViewportY, visibleSortRowBounds(), order.lastIndex)
    }

    // Continuous auto-scroll while the finger sits in an edge zone — required
    // for long sections (140+ channels): the user holds near the edge and the
    // list keeps scrolling even without further finger movement. The drag
    // gesture lives on the CONTAINER (below), not on a list row, so scrolling
    // the dragged row off-screen no longer disposes the row and cancels the
    // gesture (task #356 device feedback: auto-release + jitter).
    LaunchedEffect(draggedId) {
        if (draggedId == null) return@LaunchedEffect
        runRaftSortAutoScrollLoop(
            listState = listState,
            isDragging = { draggedId != null },
            pointerViewportY = { pointerViewportY },
            edgeScrollZonePx = edgeScrollZonePx,
            edgeScrollSpeedPxPerSec = edgeScrollSpeedPxPerSec
        ) { delta, consumed ->
            recomputeDrag()
            raftLogInfo(
                "SlockHomeSort",
                "autoscroll delta=$delta consumed=$consumed pointerY=$pointerViewportY " +
                    "target=$targetIndex firstVisible=${listState.firstVisibleItemIndex}"
            )
        }
    }

    // Live position numbers from the SETTLED preview: where each row would sit
    // if the drag dropped at the debounced target. O(n) rebuild only when the
    // settled target moves (not per frame), O(1) lookup per row.
    val previewPositionById: Map<String, Int> =
        draggedId?.takeIf { settledTargetIndex >= 0 }?.let { active ->
            order.moveItem(active, settledTargetIndex)
                .withIndex()
                .associate { (i, id) -> id to i + 1 }
        } ?: emptyMap()

    // raft-ui Dialog on a phone (2026-10-21): a long reorderable list is a 90% sheet with
    // × at the start and the one commit button at the end of its head, no footer.
    RaftDialogSheet(
        onDismissRequest = { if (draggedId == null) onDismiss() },
        title = title,
        commitLabel = saveLabel,
        commitEnabled = draggedId == null,
        onCommit = { onSave(order) },
        closeLabel = stringResource(Res.string.common_close)
    ) {
        Box(modifier = Modifier.fillMaxWidth().weight(1f, fill = false).clipToBounds()) {
            // Container-level long-press drag: identify the row under the finger
            // at long-press, then track the finger. Because the gesture is on
            // the container it survives list scrolling and preview reordering.
            LazyColumn(
                state = listState,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .pointerInput(order) {
                            // raft-ui 0.32.2 (#787): the drag starts after the 500ms touch hold.
                            raftDetectDragGesturesAfterHold(
                                onDragStart = { pos ->
                                    val rows = visibleSortRowBounds()
                                    val target = resolveSortTargetIndex(pos.y, rows, order.lastIndex)
                                    val id = order.getOrNull(target)
                                    if (id != null) {
                                        draggedId = id
                                        draggedStartIndex = target
                                        draggedRowSizePx = rows.firstOrNull { it.index == target }?.size ?: 0f
                                        pointerViewportY = pos.y
                                        targetIndex = target
                                        raftLogInfo(
                                            "SlockHomeSort",
                                            "dragStart id=$id index=$target posY=${pos.y} size=${order.size}"
                                        )
                                    }
                                },
                                onDragEnd = {
                                    val active = draggedId
                                    var changed = false
                                    if (active != null && targetIndex >= 0 && targetIndex != draggedStartIndex) {
                                        changed = true
                                        userOrder = order.moveItem(active, targetIndex)
                                    }
                                    raftLogInfo(
                                        "SlockHomeSort",
                                        "dragEnd changed=$changed from=$draggedStartIndex to=$targetIndex"
                                    )
                                    draggedId = null
                                    targetIndex = -1
                                },
                                onDragCancel = {
                                    raftLogInfo("SlockHomeSort", "dragCancel id=$draggedId")
                                    draggedId = null
                                    targetIndex = -1
                                }
                            ) { change, dragAmount ->
                                change.consume()
                                if (draggedId != null) {
                                    pointerViewportY += dragAmount.y
                                    recomputeDrag()
                                }
                            }
                        },
                userScrollEnabled = draggedId == null
            ) {
                items(order.size, key = { index -> "sort-${order[index]}" }) { index ->
                    val itemId = order[index]
                    val item = itemsById[itemId] ?: return@items
                    // The list never reflows during a drag. The dragged row keeps
                    // its slot as an invisible placeholder (the visible copy is the
                    // floating overlay); every other row stays exactly in place, so
                    // there is no per-frame reflow to jitter under auto-scroll.
                    if (draggedId == itemId) {
                        Spacer(Modifier.fillMaxWidth().height(with(density) { draggedRowSizePx.toDp() }))
                    } else {
                        // 1-based position before the row icon: live from the settled
                        // preview during a drag (debounced, so no frantic jumping),
                        // fixed slot index otherwise.
                        val position = previewPositionById[itemId] ?: (index + 1)
                        HomeSidebarSortRow(
                            item = item,
                            position = position,
                            modifier = Modifier.padding(horizontal = HomeListHorizontalPadding),
                            cacheServerId = cacheServerId,
                            agentStatusResolver = agentStatusResolver,
                            memberAvatarResolver = memberAvatarResolver
                        )
                    }
                }
            }

            // Insertion line: a thin bar at the drop target, so where the row will
            // land is explicit without reflowing the list. Drawn at the top of the
            // visible row currently at targetIndex (or the bottom of the last
            // visible row when the target is below the fold).
            val active = draggedId
            if (active != null && targetIndex >= 0) {
                val bounds = visibleSortRowBounds()
                // Direction-aware so the line matches where moveItem actually drops:
                // dragging DOWN lands after the target row (line at its bottom),
                // dragging UP lands before it (line at its top).
                val targetRow = bounds.firstOrNull { it.index == targetIndex }
                val lineY =
                    when {
                        targetRow != null && targetIndex >= draggedStartIndex -> targetRow.top + targetRow.size
                        targetRow != null -> targetRow.top
                        else -> bounds.maxByOrNull { it.index }?.let { it.top + it.size }
                    }
                if (lineY != null) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = HomeListHorizontalPadding)
                                .offset { IntOffset(0, lineY.roundToInt()) }
                                .height(2.dp)
                                .background(RaftColor.AccentPink)
                    )
                }
            }

            // Floating copy of the dragged row, pinned under the finger. Never
            // part of the LazyColumn, so it is never disposed mid-drag.
            if (active != null) {
                val item = itemsById[active]
                if (item != null) {
                    // Held row shows its settled landing position (debounced target).
                    val position = previewPositionById[active] ?: (draggedStartIndex + 1)
                    HomeSidebarSortRow(
                        item = item,
                        position = position,
                        held = true,
                        cacheServerId = cacheServerId,
                        agentStatusResolver = agentStatusResolver,
                        memberAvatarResolver = memberAvatarResolver,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = HomeListHorizontalPadding)
                                .offset {
                                    val info = listState.layoutInfo
                                    IntOffset(
                                        0,
                                        resolveSortDraggedRowTop(
                                            pointerY = pointerViewportY,
                                            viewportStart = info.viewportStartOffset.toFloat(),
                                            viewportEnd = info.viewportEndOffset.toFloat(),
                                            rowSize = draggedRowSizePx
                                        ).roundToInt()
                                    )
                                }
                    )
                }
            }
        }
    }
}

/**
 * The sheet's order against the rows currently in the section: keep the person's order for
 * rows still there, drop rows that left, append rows that arrived (in section order).
 */
internal fun reconcileSidebarSortOrder(userOrder: List<String>, itemIds: List<String>): List<String> {
    val present = itemIds.toSet()
    val kept = userOrder.filter { it in present }
    if (kept.size == itemIds.size) return kept
    val keptSet = kept.toSet()
    return kept + itemIds.filterNot { it in keptSet }
}

/**
 * A sort sheet row: the live 1-based [position], then the conversation as a display-only
 * [RaftSidebarItem]. [held] is the floating copy under the finger, drawn pressed.
 */
@Composable
private fun HomeSidebarSortRow(
    item: RaftHomeConversationItem,
    position: Int,
    modifier: Modifier = Modifier,
    held: Boolean = false,
    cacheServerId: String? = null,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver
) {
    val isDirectMessage = item.isDirectMessageConversation()
    val pressSource = rememberRaftInteractionSource()
    if (held) LaunchedEffect(pressSource) { pressSource.emit(PressInteraction.Press(Offset.Zero)) }
    Row(
        modifier = modifier.then(if (held) Modifier.clearAndSetSemantics {} else Modifier),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.widthIn(min = 22.dp).padding(end = RaftAppSpacing.Xs), contentAlignment = Alignment.CenterEnd) {
            Text("$position", style = RaftType.Button, color = RaftColor.TextMutedGray, textAlign = TextAlign.End)
        }
        RaftSidebarItem(
            title = remember(item.name) { homeSidebarUserContentName(item.name) },
            modifier = Modifier.weight(1f),
            onClick = if (held) ({}) else null,
            tone = if (item.joined || isDirectMessage) RaftRowTone.Default else RaftRowTone.Away,
            leading = {
                if (isDirectMessage) {
                    // The sidebar DM row's avatar (HomeSidebarDirectMessageRow): the member's
                    // real (pixel) avatar from the resolver/cache, the agent status pixel.
                    val memberId = item.presenceMemberId
                    val isAgent = item.peerType.equals("agent", ignoreCase = true)
                    val isAppBot = rememberRaftMemberAppBot(memberId?.takeIf { isAgent }) != null
                    val dmAvatarWireValue = rememberRaftMemberAvatarWireValue(memberAvatarResolver, memberId)
                    val dmAvatarPending =
                        isAgent &&
                            dmAvatarWireValue.isNullOrBlank() &&
                            rememberRaftMemberAvatarPending(
                                memberAvatarResolver = memberAvatarResolver,
                                kind = MemberKind.Agent,
                                memberId = memberId,
                                jointSurface = false,
                            )
                    DirectMessageAvatar(
                        agentMemberId = raftHomeDmPresenceAgentId(memberId, isAgent = isAgent, isAppBot = isAppBot),
                        agentStatusResolver = agentStatusResolver,
                        avatarWireValue = dmAvatarWireValue,
                        avatarLabel = item.name.ifBlank { item.avatarLabel },
                        cacheSubject = raftMemberAvatarCacheSubject(item.peerType.homeDmPeerMemberKindOrNull(), memberId),
                        cacheServerId = cacheServerId,
                        kind = if (isAgent) RaftAvatarKind.Agent else RaftAvatarKind.Human,
                        avatarPending = dmAvatarPending,
                    )
                } else {
                    HomeSidebarChannelGlyph(item.homeChannelSymbol())
                }
            },
            interactionSource = pressSource
        )
    }
}

/**
 * Subtitle shown after a peer's name in a sidebar DM row (web `SidebarPeerRowBody`, slock #16597):
 * Settings › Appearance › "Show member descriptions" off hides the description here as well as
 * beside a message's author.
 */
internal fun homeSidebarDirectMessageSubtitle(
    description: String?,
    showMemberDescriptions: Boolean,
): String? = description?.takeIf { showMemberDescriptions && it.isNotBlank() }

/**
 * A person or agent conversation in the Home list (web `SidebarPeerRowBody`): a
 * [RaftSidebarItem] led by the 19dp avatar with the agent's status pixel on its corner, the
 * name with the muted bell right after it and the description as its subtitle, then the
 * aside: the unread count alone, otherwise the draft mark and the agent's meta (capped at 58%
 * of the row). [menuOpen]: this row's long-press menu is open.
 */
@Composable
internal fun HomeSidebarDirectMessageRow(
    name: String,
    avatarLabel: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    peerType: String? = null,
    memberId: String? = null,
    cacheServerId: String? = null,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    memberAvatarResolver: RaftMemberAvatarResolver = EmptyRaftMemberAvatarResolver,
    selected: Boolean = false,
    muted: Boolean = false,
    unreadCount: Int = 0,
    dmSideUnread: Int? = null,
    loungeSideUnread: Int? = null,
    markedUnread: Boolean = false,
    mentioned: Boolean = false,
    hasDraft: Boolean = false,
    interactionIdentity: String = "dm:${memberId.orEmpty()}:$name",
    menuOpen: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongPress: ((RaftPopoverAnchor) -> Unit)? = null,
    selectionChecked: Boolean? = null,
    selectionRowKey: String = interactionIdentity,
) {
    val isAgent = peerType?.equals("agent", ignoreCase = true) == true
    val badge =
        homeConversationBadgeProjection(
            HomeConversationBadgeInput(
                unreadCount = unreadCount,
                muted = muted,
                markedUnread = markedUnread,
            )
        )
    val agentUnreadDisplay =
        homeSidebarAgentUnreadDisplay(
            unreadCount = unreadCount,
            dmSideUnread = dmSideUnread,
            loungeSideUnread = loungeSideUnread,
            muted = muted,
        )
    val avatarWireValue = rememberRaftMemberAvatarWireValue(memberAvatarResolver, memberId)
    val avatarPending =
        isAgent &&
            avatarWireValue.isNullOrBlank() &&
            rememberRaftMemberAvatarPending(
                memberAvatarResolver = memberAvatarResolver,
                kind = MemberKind.Agent,
                memberId = memberId,
                jointSurface = false,
            )
    // botiverse/slock #11273 (web `DmRow` / `AgentDmRow`): an App Bot's name carries the Bot
    // badge; it shows no status pixel and no runtime or activity meta.
    val appBot = rememberRaftMemberAppBot(memberId?.takeIf { isAgent })
    // The agent's status is read only inside the avatar-dot and trailing-meta leaves below, so
    // an agent:activity push recomposes those two leaves, not the whole row.
    val agentMemberId = raftHomeDmPresenceAgentId(memberId, isAgent = isAgent, isAppBot = appBot != null)
    val trailingSlots =
        raftHomeDmTrailingSlots(
            badge = badge.label,
            hasDraft = hasDraft,
            isAgent = agentMemberId != null,
            isAppBot = appBot != null,
            markedUnread = badge.markedUnreadDot,
            mentioned = mentioned,
        )
    val mentionDescription = if (mentioned) stringResource(Res.string.activity_list_mentioned_you) else null
    val markedUnreadDescription =
        if (badge.markedUnreadDot) stringResource(Res.string.home_sidebar_marked_unread) else null
    val mutedIcon = homeConversationMutedIndicatorIcon(muted)
    val showMemberDescriptions = RaftDisplayPreferenceRuntime.observeShowSenderDescription()
    val longClick = rememberHomeSidebarLongClick(interactionIdentity, onLongPress)
    val title = remember(name) { homeSidebarUserContentName(name) }
    val renderItem: @Composable (Modifier) -> Unit = { itemModifier ->
        traceMarkdownSection(RaftHomeTraceNames.DIRECT_MESSAGE_ROW_RENDER, name.length) {
            RaftSidebarItem(
                title = title,
                modifier = itemModifier.then(longClick.anchorModifier),
                onClick = onClick,
                selected = selected,
                tone = homeConversationRowTone(muted = muted, joined = true, selected = selected, loudUnread = badge.hasUnread || mentioned),
                subtitle = homeSidebarDirectMessageSubtitle(description = description, showMemberDescriptions = showMemberDescriptions),
                onLongClick = longClick.onLongClick,
                onLongClickLabel = longClick.onLongClick?.let { stringResource(Res.string.home_sidebar_row_menu_action) },
                menuOpen = menuOpen,
                titleTrailing =
                    if (appBot != null || mutedIcon != null) {
                        {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Xs),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (appBot != null) RaftAppBotBadge(identity = appBot, botName = title.text)
                                mutedIcon?.let { icon -> HomeSidebarLucideIcon(icon, HomeSidebarMetaIconSize) }
                            }
                        }
                    } else {
                        null
                    },
                variant = RaftSidebarItemVariant.Peer,
                leading = {
                    DirectMessageAvatar(
                        agentMemberId = agentMemberId,
                        agentStatusResolver = agentStatusResolver,
                        avatarWireValue = avatarWireValue,
                        avatarLabel = name.ifBlank { avatarLabel },
                        cacheSubject = raftMemberAvatarCacheSubject(peerType.homeDmPeerMemberKindOrNull(), memberId),
                        cacheServerId = cacheServerId,
                        kind = if (isAgent) RaftAvatarKind.Agent else RaftAvatarKind.Human,
                        avatarPending = avatarPending,
                    )
                },
                trailing =
                    if (trailingSlots.isNotEmpty()) {
                        {
                            trailingSlots.forEach { slot ->
                                when (slot) {
                                    RaftHomeDmTrailingSlot.Mention ->
                                        RaftMentionMarker(
                                            modifier = Modifier.testTag(AgentLoungeTestTags.SidebarMention),
                                            contentDescription = mentionDescription,
                                        )
                                    RaftHomeDmTrailingSlot.UnreadBadge ->
                                        if (agentUnreadDisplay != null) {
                                            HomeSidebarAgentUnreadBadges(display = agentUnreadDisplay)
                                        } else {
                                            when (badge.tone) {
                                                HomeSidebarBadgeTone.Loud -> RaftSidebarItemMarks(unreadCount = unreadCount, countDescription = null)
                                                HomeSidebarBadgeTone.Quiet -> RaftSidebarItemMeta(badge.label.orEmpty())
                                            }
                                        }
                                    RaftHomeDmTrailingSlot.MarkedUnreadDot ->
                                        RaftQuietUnreadDot(contentDescription = markedUnreadDescription)
                                    RaftHomeDmTrailingSlot.Draft -> HomeSidebarLucideIcon(RaftLucideIconName.Pencil, HomeSidebarMetaIconSize)
                                    RaftHomeDmTrailingSlot.AgentMeta ->
                                        DirectMessageAgentMeta(
                                            agentMemberId = agentMemberId,
                                            agentStatusResolver = agentStatusResolver,
                                            selected = selected,
                                            agentName = name.ifBlank { avatarLabel },
                                            modifier = Modifier.weight(1f, fill = false).raftHomeDmTrailingColumnCap()
                                        )
                                }
                            }
                        }
                    } else {
                        null
                    }
            )
        }
    }
    if (selectionChecked != null) {
        HomeSidebarSelectableRowWrapper(
            rowKey = selectionRowKey,
            checked = selectionChecked,
            onToggle = { onClick?.invoke() },
            modifier = modifier,
            content = renderItem,
        )
    } else {
        renderItem(modifier)
    }
}

/**
 * Per-side unread badges for a merged agent sidebar row (`botiverse/slock#17269` + `#17277`, web
 * `SidebarPeerRowBody.tsx` `SideCount` / `NoSideCount`): lock + DM count, sofa + Lounge count, or
 * the plain total without a side icon when neither side carries the unread.
 */
@Composable
private fun HomeSidebarAgentUnreadBadges(display: HomeSidebarAgentUnreadDisplay) {
    when (display) {
        is HomeSidebarAgentUnreadDisplay.Sides -> {
            if (display.dmCount > 0) {
                HomeSidebarAgentSideCount(
                    side = AgentLoungeConversationSide.Private,
                    count = display.dmCount,
                    quiet = display.dmQuiet,
                    contentDescription =
                        stringResource(Res.string.agent_lounge_switch_trigger_private_unread, display.dmCount),
                )
            }
            if (display.loungeCount > 0) {
                HomeSidebarAgentSideCount(
                    side = AgentLoungeConversationSide.Lounge,
                    count = display.loungeCount,
                    quiet = false,
                    contentDescription =
                        stringResource(Res.string.agent_lounge_switch_trigger_lounge_unread, display.loungeCount),
                )
            }
        }
        is HomeSidebarAgentUnreadDisplay.TotalFallback -> {
            HomeSidebarAgentTotalCount(
                count = display.count,
                quiet = display.quiet,
                contentDescription = stringResource(Res.string.agent_lounge_switch_unread, display.count),
            )
        }
    }
}

/**
 * One side's count on an agent's sidebar row (web `SidebarPeerRowBody.tsx` `SideCount`): a 12dp
 * lock or sofa icon (`strokeWidth = 1.75`) 2dp before the capped count, named with its side for
 * screen readers. Uses the pink count sticker when loud or the grey mono meta style when muted.
 */
@Composable
private fun HomeSidebarAgentSideCount(
    side: AgentLoungeConversationSide,
    count: Int,
    quiet: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val icon = if (side == AgentLoungeConversationSide.Private) RaftLucideIconName.Private else AgentLoungeIcon
    val tag =
        if (side == AgentLoungeConversationSide.Private) {
            AgentLoungeTestTags.SidebarAgentUnreadPrivate
        } else {
            AgentLoungeTestTags.SidebarAgentUnreadLounge
        }
    if (quiet) {
        val ink = LocalRaftContentColor.current
        Row(
            modifier =
                // SidebarItemMeta: on the name's baseline (raft-ui 0.109.2), the whole meta moved.
                Modifier
                    .raftSidebarItemMetaBaseline()
                    .then(modifier)
                    .raftSlot("sidebar-item-meta")
                    .testTag(tag)
                    .clearAndSetSemantics { this.contentDescription = contentDescription },
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftLucideIcon(
                name = icon,
                modifier = Modifier.size(12.dp),
                color = raftArgbHex(ink),
                strokeWidth = 1.75f,
            )
            RaftText(
                text = raftUnreadCountText(count),
                style = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum"),
                color = ink,
                maxLines = 1,
            )
        }
    } else {
        val shape = RoundedCornerShape(RaftRadius.Sticker)
        Row(
            modifier =
                modifier
                    .raftSlot("sidebar-item-count")
                    .testTag(tag)
                    .clearAndSetSemantics { this.contentDescription = contentDescription }
                    .raftAppStickerDieCutEdge(RaftTheme.colors.stickerEdge, RaftStroke.StickerLabel)
                    .height(20.dp)
                    .widthIn(min = 20.dp)
                    .background(RaftUiPalette.attention, shape)
                    .border(RaftStroke.StickerLabel, RaftUiPalette.stickerInk, shape)
                    .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftLucideIcon(
                name = icon,
                modifier = Modifier.size(12.dp),
                color = raftArgbHex(RaftUiPalette.stickerInk),
                strokeWidth = 1.75f,
            )
            RaftText(
                text = raftUnreadCountText(count),
                style = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"),
                color = RaftUiPalette.stickerInk,
                maxLines = 1,
            )
        }
    }
}

/**
 * Unread on a merged agent row that belongs to neither side (`botiverse/slock#17277` `NoSideCount`):
 * the plain capped total with no side icon, read as `"N unread"`, grey meta when muted.
 */
@Composable
private fun HomeSidebarAgentTotalCount(
    count: Int,
    quiet: Boolean,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    if (quiet) {
        Box(
            modifier =
                modifier
                    .testTag(AgentLoungeTestTags.SidebarAgentUnreadTotal)
                    .raftSlot("sidebar-item-meta")
                    .clearAndSetSemantics { this.contentDescription = contentDescription },
        ) {
            RaftSidebarItemMeta(text = raftUnreadCountText(count))
        }
    } else {
        RaftUnreadCount(
            count = count,
            contentDescription = contentDescription,
            modifier = modifier.testTag(AgentLoungeTestTags.SidebarAgentUnreadTotal),
        )
    }
}

/** Web `SIDEBAR_ROW_TRAILING_CLASS` `max-w-[58%]`, applied to the whole trailing column. */
private fun Modifier.raftHomeDmTrailingColumnCap(): Modifier =
    layout { measurable, constraints ->
        val cap =
            if (constraints.hasBoundedWidth) {
                (constraints.maxWidth * DirectMessageTrailingMaxWidthFraction).toInt()
            } else {
                constraints.maxWidth
            }
        val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = cap))
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

@Composable
private fun rememberDirectMessageAgentStatus(
    agentStatusResolver: RaftAgentStatusResolver,
    agentMemberId: String?
): RaftAgentStatusIndicatorState? =
    // A missing resolver value means presence is still Unknown/not ready. Do not manufacture
    // Offline: that falsely renders a gray dot while the authoritative member/presence
    // projection is loading or recovering.
    projectHomeAgentStatusIndicatorState(
        showPresence = agentMemberId != null,
        memberId = agentMemberId,
        canonicalState = rememberRaftAgentStatusIndicatorState(agentStatusResolver, agentMemberId)
    )

/**
 * Web `AvatarSlot badge={<SidebarAgentActivityBadge/>}`: the agent's status pixel (`sm`, 8px)
 * on the avatar's corner, so it stays visible beside an unread count. Static, never pulsing
 * (web `activityPresence`: "an ambient state never loops"). A leaf: it alone reads the status.
 */
@Composable
private fun DirectMessageAvatar(
    agentMemberId: String?,
    agentStatusResolver: RaftAgentStatusResolver,
    avatarWireValue: String?,
    avatarLabel: String,
    cacheSubject: RaftAvatarCacheSubject.Member?,
    cacheServerId: String?,
    kind: RaftAvatarKind,
    avatarPending: Boolean = false,
) {
    val status = rememberDirectMessageAgentStatus(agentStatusResolver, agentMemberId)
    val holdingReadiness = effectiveHoldingReadiness(status)
    val runtimeRetired =
        if (agentMemberId != null && holdingReadiness == null) {
            rememberAgentRuntimeRetiredState(status)
        } else {
            null
        }
    val signInResolution =
        if (agentMemberId != null && holdingReadiness == null && runtimeRetired == null) {
            rememberAgentRuntimeSignInResolution(status, fallbackName = avatarLabel)
        } else {
            AgentRuntimeSignInResolution(state = null, clearedByLiveLogin = false)
        }
    val signIn = signInResolution.state
    val effectiveStatus = status?.withoutClearedLoginRequiredAttention(signInResolution.clearedByLiveLogin)
    val attentionParts =
        if (agentMemberId != null && runtimeRetired == null && signIn == null) {
            rememberAgentAttentionParts(effectiveStatus)
        } else {
            null
        }
    val deliveryHold =
        if (agentMemberId != null && holdingReadiness == null && runtimeRetired == null && signIn == null && attentionParts == null) {
            rememberAgentDeliveryHoldView(effectiveStatus)
        } else {
            null
        }
    val workersBusyText =
        if (agentMemberId != null && holdingReadiness == null && runtimeRetired == null && signIn == null && attentionParts == null && deliveryHold == null) {
            val nowMs = currentRaftTimeContextProvider?.current?.nowEpochMillis ?: build.raft.app.data.defaultNowMillis()
            effectiveStatus?.busyThroughWorkers(nowMs = nowMs)?.localizedText()
        } else {
            null
        }
    RaftAvatarWithStatus(
        statusColor =
            when {
                holdingReadiness != null -> holdingReadiness.dotColor()
                runtimeRetired != null -> RaftColor.AccentOrange
                signIn != null && effectiveStatus?.external != true -> RaftColor.AccentOrange
                attentionParts != null -> RaftColor.AccentOrange
                deliveryHold != null -> RaftColor.AccentOrange
                else -> effectiveStatus?.color
            },
        statusDescription =
            runtimeRetired?.detail
                ?: signIn?.detail
                ?: attentionParts?.fullText
                ?: deliveryHold?.text
                ?: workersBusyText
                ?: effectiveStatus?.takeIf { it.moving }?.localizedMemberStatusLabel(),
        avatarSize = ChannelAvatarSize,
    ) {
        RaftAppAvatar(
            kind = kind,
            avatarWireValue = avatarWireValue,
            label = avatarLabel,
            modifier = Modifier.raftSlot("avatar"),
            cacheSubject = cacheSubject,
            cacheServerId = cacheServerId,
            avatarPending = avatarPending,
        )
    }
}

/**
 * Web `SidebarAgentMeta`: while the agent works, what it is doing (`rf-srow__meta--live`,
 * Grotesk 13/18 regular, foreground-muted); while a start waits for its runtime's sign-in
 * (slock #15282), "Sign-in needed" in Space Mono with the detail sentence in semantics; otherwise
 * its runtime name (`SidebarItemMeta`, Space Mono 12/16, foreground-hint). Sticker ink on the
 * selected row. One line with an ellipsis.
 */
@Composable
internal fun DirectMessageAgentMeta(
    agentMemberId: String?,
    agentStatusResolver: RaftAgentStatusResolver,
    selected: Boolean,
    agentName: String? = null,
    modifier: Modifier = Modifier
) {
    val status = rememberDirectMessageAgentStatus(agentStatusResolver, agentMemberId)
    val runtimeRetired =
        if (agentMemberId != null && status?.external != true) {
            rememberAgentRuntimeRetiredState(status)
        } else {
            null
        }
    if (runtimeRetired != null) {
        Text(
            runtimeRetired.shortText,
            style = RaftType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = RaftMonoFamily),
            color = if (selected) RaftColor.StickerInk else RaftColor.ForegroundHint,
            modifier =
                modifier
                    .testTag(AgentRuntimeRetiredTestTags.SidebarShort)
                    .semantics { contentDescription = runtimeRetired.detail },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        return
    }
    val readinessCopy =
        if (agentMemberId != null && status?.external != true) {
            rememberAgentReadinessDisplayCopy(status)
        } else {
            null
        }
    if (readinessCopy != null) {
        Text(
            readinessCopy.step ?: readinessCopy.title,
            style = RaftType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = RaftMonoFamily),
            color = if (selected) RaftColor.StickerInk else RaftColor.ForegroundHint,
            modifier =
                modifier
                    .testTag(AgentReadinessTestTags.SidebarShort)
                    .semantics { contentDescription = readinessCopy.fullDetail },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        return
    }
    val signInResolution =
        if (agentMemberId != null && status?.external != true) {
            rememberAgentRuntimeSignInResolution(status, fallbackName = agentName)
        } else {
            AgentRuntimeSignInResolution(state = null, clearedByLiveLogin = false)
        }
    val signIn = signInResolution.state
    if (signIn != null) {
        Text(
            signIn.shortText,
            style = RaftType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = RaftMonoFamily),
            color = if (selected) RaftColor.StickerInk else RaftColor.ForegroundHint,
            modifier =
                modifier
                    .testTag(AgentRuntimeSignInTestTags.SidebarShort)
                    .semantics { contentDescription = signIn.detail },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        return
    }
    val effectiveStatus = status?.withoutClearedLoginRequiredAttention(signInResolution.clearedByLiveLogin)
    val attentionParts =
        if (agentMemberId != null && effectiveStatus?.external != true) {
            rememberAgentAttentionParts(effectiveStatus)
        } else {
            null
        }
    if (attentionParts != null) {
        Text(
            attentionParts.step,
            style = RaftType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = RaftMonoFamily),
            color = if (selected) RaftColor.StickerInk else RaftColor.ForegroundHint,
            modifier =
                modifier
                    .testTag(AgentAttentionTestTags.SidebarShort)
                    .semantics { contentDescription = attentionParts.detail.ifBlank { attentionParts.short } },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        return
    }
    val deliveryHold =
        if (agentMemberId != null && effectiveStatus?.external != true) {
            rememberAgentDeliveryHoldView(effectiveStatus)
        } else {
            null
        }
    if (deliveryHold != null) {
        Text(
            deliveryHold.shortText,
            style = RaftType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = RaftMonoFamily),
            color = if (selected) RaftColor.StickerInk else RaftColor.ForegroundHint,
            modifier =
                modifier
                    .testTag(AgentDeliveryHoldTestTags.SidebarShort)
                    .semantics { contentDescription = deliveryHold.text },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        return
    }
    // Web SidebarAgentMeta (#16819): busy only through its Workers says the short "Working…"
    // with the full sentence ("Working through 2 Workers") in semantics.
    val workersBusy =
        if (agentMemberId != null && effectiveStatus?.external != true) {
            val nowMs = currentRaftTimeContextProvider?.current?.nowEpochMillis ?: build.raft.app.data.defaultNowMillis()
            effectiveStatus?.busyThroughWorkers(nowMs = nowMs)
        } else {
            null
        }
    if (workersBusy != null) {
        val fullText = workersBusy.localizedText()
        Text(
            stringResource(Res.string.home_dm_agent_activity_working),
            style = RaftType.Footnote,
            color = if (selected) RaftColor.StickerInk else RaftColor.TextMuted,
            modifier =
                modifier
                    .testTag(AgentRunningWorkersTestTags.SidebarShort)
                    .semantics { contentDescription = fullText },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    // Web SidebarAgentMeta (botiverse/slock #19917): on its way to another computer, the word
    // replaces the runtime; while a two-pass move copies ahead and the agent still works, `moving`
    // stays false so its live activity shows below.
    if (agentMemberId != null && effectiveStatus?.external != true && effectiveStatus?.moving == true) {
        Text(
            stringResource(Res.string.activity_status_moving),
            style = RaftType.Footnote,
            color = if (selected) RaftColor.StickerInk else RaftColor.TextMuted,
            modifier = modifier.testTag(build.raft.app.agents.AgentMovingTestTags.SidebarMoving),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    build.raft.app.data.RaftRuntimeCatalogNames.observeCatalogs()
    val meta = raftHomeDmAgentMeta(effectiveStatus) ?: return
    val (text, style, color) =
        when (meta) {
            is RaftHomeDmAgentMeta.Live ->
                Triple(
                    meta.activity.localizedText(),
                    // Web SIDEBAR_AGENT_LIVE_META_CLASS: font-sans text-footnote font-normal (13/18 400).
                    RaftType.Footnote,
                    RaftColor.TextMuted
                )
            is RaftHomeDmAgentMeta.Runtime ->
                Triple(
                    meta.label,
                    RaftType.Caption.copy(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = RaftMonoFamily),
                    RaftColor.ForegroundHint
                )
        }
    Text(
        text,
        style = style,
        color = if (selected) RaftColor.StickerInk else color,
        modifier = modifier.clearAndSetSemantics {},
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

internal fun raftMemberAvatarCacheSubject(
    kind: MemberKind?,
    memberId: String?
): RaftAvatarCacheSubject.Member? {
    val cleanMemberId = memberId?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val cacheableKind = kind?.takeIf { it == MemberKind.Human || it == MemberKind.Agent } ?: return null
    return RaftAvatarCacheSubject.Member(cacheableKind, cleanMemberId)
}

internal data class RaftMemberAvatarCacheIdentity(
    val subject: RaftAvatarCacheSubject.Member,
    val serverId: String
)

internal fun raftMemberAvatarCacheIdentity(
    kind: MemberKind?,
    memberId: String?,
    serverId: String?
): RaftMemberAvatarCacheIdentity? {
    val cleanServerId = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val subject = raftMemberAvatarCacheSubject(kind, memberId) ?: return null
    return RaftMemberAvatarCacheIdentity(subject = subject, serverId = cleanServerId)
}

internal fun MemberProfile.raftAvatarCacheSubject(): RaftAvatarCacheSubject.Member? =
    raftMemberAvatarCacheSubject(kind, id.value)

internal fun MemberProfile.raftAvatarCacheIdentity(
    cacheServerId: String? = serverId?.value
): RaftMemberAvatarCacheIdentity? {
    val cleanCacheServerId = cacheServerId?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val profileServerId = serverId?.value?.trim()?.takeIf(String::isNotEmpty)
    if (profileServerId != null && profileServerId != cleanCacheServerId) return null
    return raftMemberAvatarCacheIdentity(kind, id.value, cleanCacheServerId)
}

/**
 * The one app avatar (web `AvatarSlot`'s face): [kind] decides the fallback, so a page passes the
 * wire value it has and never picks one ([RaftAvatarKind]). The face is, in order: a pixel avatar
 * (`pixel:<key>` / `pixel:random:<seed>`), an uploaded image (http(s)), else [kind]'s fallback,
 * which an image that fails to load also shows: an agent's default pixel robot, a person's
 * placeholder, a labeled face's initials of [label]. [label] is only read for [RaftAvatarKind.Labeled].
 */
@Composable
internal fun RaftAppAvatar(
    kind: RaftAvatarKind,
    avatarWireValue: String?,
    label: String,
    modifier: Modifier = Modifier,
    avatarSize: Dp = ChannelAvatarSize,
    // Unspecified: raft-ui's `border-[1.5px] border-sticker-ink` edge at every size;
    // 0 when the caller draws its own frame.
    borderWidth: Dp = Dp.Unspecified,
    diagnostics: RaftAvatarRowDiagnostics? = null,
    cacheSubject: RaftAvatarCacheSubject? = null,
    cacheServerId: String? = null,
    // The raft-ui step that sizes the fallback's initials and icon: the one nearest [avatarSize],
    // or the sticker's own when the face fills a [RaftAppAvatarSticker].
    step: RaftAvatarStep = RaftAvatarStep.nearest(avatarSize),
    // The sticker fill under a photo or the fallback: the kind's (raft-ui `type`). Only the
    // design-system specimens ([build.raft.app.components.RaftUiAvatar]) set it.
    fallbackFill: Color = kind.fill,
    // #proj-mobile:#290: true while an agent's real avatar has not yet been confirmed absent by
    // the server roster or joint-actor directory; keeps a neutral frame instead of flashing the
    // default pixel robot.
    avatarPending: Boolean = false,
) {
    // #192 trace scope extension: per-phase attribution for avatar rendering. The
    // avatar is rendered for every channel row in Home + every participant in
    // Thread — that's a lot of recompositions on scroll, so we want to know whether
    // it's the identify / http-fetch / render / fallback-default that's hot.
    // The kind's rule ([raftAvatarFaceWireValue]): a retired Gravatar value is none; an agent
    // without a face wears the default robot; a person shows only an avatar Raft stores.
    val pending = avatarPending && avatarWireValue.isNullOrBlank()
    val displayAvatarWireValue =
        remember(kind, avatarWireValue, pending) {
            if (pending) null else raftAvatarFaceWireValue(kind, avatarWireValue)
        }
    // Web `AgentAvatar` (`packages/web/src/components/agent/PixelAvatar.tsx` `ASSISTANT_AVATAR_URL`):
    // every personal assistant (`pixel:ottie`) renders the waving otter artwork (`otter/wave.webp`)
    // cropped to fill the frame instead of the 8×8 fallback sprite.
    val isAssistantOttie = remember(kind, displayAvatarWireValue) {
        kind == RaftAvatarKind.Agent &&
            displayAvatarWireValue?.trim().equals(AssistantOttieAvatarWireValue, ignoreCase = true)
    }
    val httpAvatarSource = remember(displayAvatarWireValue) {
        displayAvatarWireValue?.takeIf {
            it.startsWith("http://") || it.startsWith("https://") || it.isRelativeAppAvatarPath()
        }
    }
    val isPixelWire = remember(displayAvatarWireValue, isAssistantOttie) {
        !isAssistantOttie && displayAvatarWireValue?.trim()?.startsWith(PixelAvatarProtocolPrefix) == true
    }
    val pixelAvatarData = if (isPixelWire) RaftPixelAvatarRuntime.observeCurrent() else null
    val pixelSpec = remember(displayAvatarWireValue, pixelAvatarData, isAssistantOttie) {
        if (isAssistantOttie) {
            null
        } else {
            traceMarkdownSectionNonComposable(RaftAvatarTraceNames.IDENTIFY) {
                displayAvatarWireValue?.toPixelAvatarSpec()
            }
        }
    }
    val fill = fallbackFill
    when {
        pending -> RaftAppAvatarFrame(modifier, avatarSize, borderWidth, fill) {}
        isAssistantOttie -> traceMarkdownSection(RaftAvatarTraceNames.RENDER, displayAvatarWireValue?.length ?: 0) {
            RaftAppAvatarFrame(modifier, avatarSize, borderWidth, fill) {
                Image(
                    painter = painterResource(Res.drawable.assistant_otter_wave),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        pixelSpec != null -> traceMarkdownSection(RaftAvatarTraceNames.RENDER, displayAvatarWireValue?.length ?: 0) {
            RaftPixelAvatarDrawCache.onCompose()
            RaftAppAvatarFrame(modifier, avatarSize, borderWidth, pixelSpec.background) {
                RaftNativePixelAvatar(pixelSpec)
            }
        }
        httpAvatarSource != null -> RaftAppAvatarFrame(modifier, avatarSize, borderWidth, fill) {
            // task #343: an uploaded avatar must not flash the fallback while its cached
            // bytes are still being resolved (cold start reads them from SQLite + native). Keep
            // the neutral background until the load settles; draw the fallback only on a
            // definitive failure.
            RaftAvatarHttpImage(
                source = httpAvatarSource,
                modifier = Modifier.fillMaxSize(),
                diagnostics = diagnostics,
                cacheSubject = cacheSubject,
                cacheServerId = cacheServerId,
                fallback = { RaftAppAvatarFallback(kind, label, step) }
            )
        }
        else -> traceMarkdownSection(RaftAvatarTraceNames.FALLBACK_DEFAULT, displayAvatarWireValue?.length ?: 0) {
            RaftAppAvatarFrame(modifier, avatarSize, borderWidth, fill) {
                RaftAppAvatarFallback(kind, label, step)
            }
        }
    }
}

/**
 * [RaftAppAvatar] in the design system's sticker ([RaftAvatar] at [size], with its [presence]
 * light): the face fills the inside of the 1.5dp edge. Use it where a page lays out raft-ui
 * Avatar steps; the face and its fallback are [RaftAppAvatar]'s, never the page's.
 */
@Composable
internal fun RaftAppAvatarSticker(
    kind: RaftAvatarKind,
    avatarWireValue: String?,
    label: String,
    size: RaftAvatarSize,
    modifier: Modifier = Modifier,
    presence: RaftPresence? = null,
    cacheSubject: RaftAvatarCacheSubject? = null,
    cacheServerId: String? = null,
) {
    RaftAvatar(
        type = kind.stickerType,
        size = size,
        modifier = modifier,
        presence = presence,
        image = {
            RaftAppAvatar(
                kind = kind,
                avatarWireValue = avatarWireValue,
                label = label,
                avatarSize = size.edge - RaftAppStroke.Control * 2,
                borderWidth = 0.dp,
                cacheSubject = cacheSubject,
                cacheServerId = cacheServerId,
                step = RaftAvatarStep.of(size),
            )
        },
    )
}

/**
 * raft-ui Avatar's die-cut edge, `shadow-[0_0_0_1.5px_var(--sticker-edge)]`: a 1.5dp band of
 * [color] outside the box whose corners follow the sticker radius (transparent in light, the
 * paper edge in dark). It takes no layout space; chain it before any clip. A labeled sticker
 * under 24dp passes [RaftStroke.StickerLabel] as [width] (raft-design #1500).
 */
internal fun Modifier.raftAppStickerDieCutEdge(color: Color, width: Dp = RaftAppStroke.Control): Modifier =
    if (color.alpha > 0f) {
        drawBehind {
            val ring = width.toPx()
            val outset = ring / 2f
            drawRoundRect(
                color = color,
                topLeft = Offset(-outset, -outset),
                size = Size(size.width + outset * 2f, size.height + outset * 2f),
                cornerRadius = CornerRadius(RaftAppRadius.Sticker.toPx() + outset),
                style = Stroke(width = ring)
            )
        }
    } else {
        this
    }

/**
 * raft-ui Avatar root + image slot: an [avatarSize] square sticker (`rounded-sticker`, 4dp)
 * on [fill], with a [borderWidth] `sticker-ink` edge and, outside it, the 1.5dp
 * `sticker-edge` ring (transparent in light, the die-cut edge in dark; it takes no layout
 * space). The [face] fills the inside of the edge with 2dp corners (`rounded-[2px]`), so a
 * photo or pixel face is never painted under the ink. An unspecified [borderWidth] takes the
 * raft-ui 1.5dp edge.
 *
 * A 0 [borderWidth] is a face inside the caller's own frame ([RaftAppAvatarSticker] in raft-ui
 * Avatar's image slot): it is that slot, so it rounds as the slot does (`rounded-[2px]`). At the
 * sticker's 4dp the face's corners came out rounder than the slot's, and the frame's fill showed
 * in the four inner corners, against the ink edge.
 */
@Composable
internal fun RaftAppAvatarFrame(
    modifier: Modifier,
    avatarSize: Dp,
    borderWidth: Dp,
    fill: Color,
    face: @Composable BoxScope.() -> Unit
) {
    val edge = if (borderWidth != Dp.Unspecified) borderWidth else RaftAppStroke.Control
    val ringColor = if (edge > 0.dp) RaftColor.StickerEdge else Color.Transparent
    Box(
        modifier =
            modifier
                .raftAppStickerDieCutEdge(ringColor)
                .size(width = avatarSize, height = avatarSize)
                .clip(if (edge > 0.dp) RaftAvatarStickerShape else RaftAvatarFaceShape)
                .background(fill)
                .then(if (edge > 0.dp) Modifier.border(edge, RaftColor.StickerInk, RaftAvatarStickerShape) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(edge)
                    .clip(RaftAvatarFaceShape)
                    // A 0 edge is a face in RaftAvatar's slot, which has the overlay itself.
                    .then(if (edge > 0.dp) raftAvatarTriggerFace() else Modifier),
            contentAlignment = Alignment.Center,
            content = face
        )
    }
}

// raft-ui Avatar root: `rounded-sticker` (4dp).
private val RaftAvatarStickerShape = RoundedCornerShape(RaftAppRadius.Sticker)

// raft-ui `image` / `fallback` slots: `rounded-[2px]` inside the 1.5dp ink edge.
private val RaftAvatarFaceShape = RoundedCornerShape(2.dp)

/**
 * [kind]'s face when there is no image or it failed ([raftAvatarFallbackFace]): an agent's default
 * pixel robot; the placeholder person; or, for a labeled face, raft-ui AvatarFallback's initials
 * (Space Grotesk bold, `leading-none`, -0.01em, `sticker-ink`, sized per avatar step: 40 / 22 /
 * 15 / 13 / 11 / 8), the placeholder when the label has no letter. The initials are decoration:
 * the row or header around the avatar names the face, so they are hidden from accessibility services.
 */
@Composable
private fun RaftAppAvatarFallback(kind: RaftAvatarKind, label: String, step: RaftAvatarStep) {
    val initials = remember(kind, label, step) { if (kind == RaftAvatarKind.Labeled) raftAppAvatarInitials(label, step) else "" }
    when (raftAvatarFallbackFace(kind, initials)) {
        RaftAvatarFallbackFace.DefaultPixel -> {
            val pixelAvatarData = RaftPixelAvatarRuntime.observeCurrent()
            val spec = remember(pixelAvatarData) { pixelAvatarSpecForWireValue(agentAvatarFallbackWireValue("")) }
            if (spec != null) RaftNativePixelAvatar(spec)
        }
        RaftAvatarFallbackFace.Placeholder ->
            RaftLucideIcon(
                RaftLucideIconName.User,
                modifier = Modifier.size(step.iconSize),
                color = raftArgbHex(RaftColor.StickerInk)
            )
        RaftAvatarFallbackFace.Initials ->
            Text(
                text = initials,
                modifier = Modifier.clearAndSetSemantics {},
                style =
                    RaftType.Body
                        .withRaftFontWeight(FontWeight.Bold)
                        .copy(
                            fontSize = step.initialsSize,
                            lineHeight = step.initialsSize,
                            letterSpacing = (-0.01).em,
                            textAlign = TextAlign.Center
                        ),
                color = RaftColor.StickerInk,
                maxLines = 1,
                softWrap = false
            )
    }
}

/**
 * The name a member's avatar takes its initials from: the display name, else the handle,
 * never the member id the profiles fall back to; then the stored [MemberProfile.avatarLabel].
 */
internal fun MemberProfile.raftAvatarName(): String =
    listOf(displayName, handle).map(String::trim).firstOrNull { it.isNotEmpty() && it != id.value }
        ?: avatarLabel

private val RaftAppPresence.homeRowColor: Color
    get() = when (this) { RaftAppPresence.Online -> RaftColor.AccentLime; RaftAppPresence.Offline -> RaftColor.PresenceOffline; RaftAppPresence.Unknown -> RaftColor.BrandYellow }

internal fun pixelAvatarGridEdge(index: Int, extent: Float): Float =
    when {
        index <= 0 -> 0f
        index >= PixelAvatarGridCellCount -> extent
        else -> (extent * index / PixelAvatarGridCellCount).roundToInt().toFloat()
    }

internal data class PixelAvatarSpec(
    val background: Color,
    val grid: List<String>,
    // Palette lookups resolved at construction. Defaults are the generated bundled table
    // (safe during RaftPixelAvatarDataKt class init: they are that file's own fields);
    // RaftPixelAvatarRuntime passes the downloaded document's own palette instead.
    val palette: Map<Char, Color> = PixelAvatarPalette,
    val paletteArgb: Map<Char, String> = PixelAvatarPaletteArgb,
    // Null means "use the bundled PixelAvatarKnownBackgroundArgb" — resolved lazily below,
    // NOT as a default argument, which would re-enter RaftHomeComponentsKt mid-init.
    val backgroundArgbLookup: Map<Color, String>? = null
) {
    val spans: List<PixelAvatarSpan> =
        buildList {
            grid.forEachIndexed { rowIndex, row ->
                var spanColor: Color? = null
                var spanColorArgb: String? = null
                var spanStart = 0
                var spanLength = 0
                fun flushSpan() {
                    val color = spanColor ?: return
                    add(
                        PixelAvatarSpan(
                            rowIndex = rowIndex,
                            startColumnIndex = spanStart,
                            columnCount = spanLength,
                            color = color,
                            colorArgb = spanColorArgb ?: raftArgbHex(RaftColor.StickerInk)
                        )
                    )
                    spanColor = null
                    spanColorArgb = null
                    spanLength = 0
                }
                row.forEachIndexed { columnIndex, key ->
                    val color = palette[key] ?: Color.Transparent
                    val colorArgb = paletteArgb[key]
                    when {
                        color == Color.Transparent -> flushSpan()
                        color == spanColor -> spanLength += 1
                        else -> {
                            flushSpan()
                            spanColor = color
                            spanColorArgb = colorArgb
                            spanStart = columnIndex
                            spanLength = 1
                        }
                    }
                }
                flushSpan()
            }
        }

    // Lazy: PixelAvatarFixedSpecs (generated file) constructs specs during its
    // class init, which RaftHomeComponentsKt's own init triggers — an eager
    // read here hits PixelAvatarKnownBackgroundArgb before it is assigned
    // (init cycle -> NPE in every unit test touching this file).
    val backgroundArgb: String by lazy(LazyThreadSafetyMode.NONE) {
        (backgroundArgbLookup ?: PixelAvatarKnownBackgroundArgb)[background] ?: RaftColor.BrandYellowArgb
    }

    val nativeSpanPayload: String =
        spans.joinToString(separator = ";") { span ->
            "${span.rowIndex},${span.startColumnIndex},${span.columnCount},${span.colorArgb}"
        }

    // Lazy for the same reason: its template reads backgroundArgb, which would
    // force that lazy right back during the generated file's class init.
    val nativeCacheKey: String by lazy(LazyThreadSafetyMode.NONE) {
        "$backgroundArgb|${grid.joinToString(separator = "/")}"
    }
}

internal data class PixelAvatarSpan(
    val rowIndex: Int,
    val startColumnIndex: Int,
    val columnCount: Int,
    val color: Color,
    val colorArgb: String
)
private const val PixelAvatarGridCellCount = 8
private const val PixelAvatarProtocolPrefix = "pixel:"
private const val PixelAvatarRandomPrefix = "random:"
/** Web `ASSISTANT_AVATAR_URL`: every personal assistant's fixed server-assigned avatar. */
internal const val AssistantOttieAvatarWireValue = "pixel:ottie"
// PixelAvatarDefaultKey / PixelAvatarReservedKeys / PixelAvatarPalette(Argb) /
// PixelAvatarFixedSpecs are GENERATED from the canonical web pixelAvatars.json —
// see RaftPixelAvatarData.kt (scripts/generate_pixel_avatars.mjs, task #352).

/**
 * #195/#199 diagnostic counter retained for avatar render churn. Android now routes pixel
 * avatars through a host bitmap cache; non-Android hosts keep the shared Canvas fallback.
 * Logging remains aggregate-only and does not include avatar content.
 */
private object RaftPixelAvatarDrawCache {
    private var composeCount: Int = 0
    private var rebuildCount: Int = 0

    fun onCompose() {
        composeCount += 1
        maybeLog()
    }

    fun onRebuild() {
        rebuildCount += 1
        maybeLog()
    }

    private var lastLogAtCompose: Int = 0

    private fun maybeLog() {
        // Log every 64 composes (~one screen worth of avatar rows). Avoid spamming logcat.
        if (composeCount - lastLogAtCompose < 64) return
        lastLogAtCompose = composeCount
        val hitRate =
            if (composeCount == 0) 0.0
            else 1.0 - rebuildCount.toDouble() / composeCount.toDouble()
        // Debug-only log; intentionally keep at info level so it's easy to grep in logcat.
        // iOS / JS see the side effect of counters updating but no log line is emitted
        // (the android.util.Log call is platform-conditional below).
        // Note: avoid String.format for cross-platform compat (not in Kotlin/Native stdlib);
        // manual integer-truncation to two decimals is fine for diagnostic purposes.
        val hitRatePct = (hitRate * 100.0).toInt()
        logPixelAvatarDrawCache("composes=$composeCount rebuilds=$rebuildCount hitRatePct=$hitRatePct%")
    }

    fun snapshot(): Pair<Int, Int> = composeCount to rebuildCount

    fun resetForTest() {
        composeCount = 0
        rebuildCount = 0
        lastLogAtCompose = 0
    }
}

internal expect fun logPixelAvatarDrawCache(message: String)
private val PixelAvatarKnownBackgroundArgb: Map<Color, String> =
    pixelAvatarKnownBackgroundArgb(
        palette = PixelAvatarPalette,
        paletteArgb = PixelAvatarPaletteArgb,
        literalBackgroundArgb = PixelAvatarLiteralBackgroundArgb
    )
private val PixelAvatarRandomOptions = listOf(
    PixelAvatarPalette.getValue('C') to 'K',
    PixelAvatarPalette.getValue('Y') to 'K',
    PixelAvatarPalette.getValue('L') to 'K',
    PixelAvatarPalette.getValue('P') to 'W',
    PixelAvatarPalette.getValue('V') to 'K',
    Color(0xFF1E1E1C) to 'C', // raft-color: pixel-art avatar palette
    Color(0xFF1E1E1C) to 'G', // raft-color: pixel-art avatar palette
    Color(0xFF1E1E1C) to 'P', // raft-color: pixel-art avatar palette
    Color(0xFF1E1E1C) to 'Y', // raft-color: pixel-art avatar palette
    Color(0xFF1E1E1C) to 'V', // raft-color: pixel-art avatar palette
    PixelAvatarPalette.getValue('O') to 'K',
    PixelAvatarPalette.getValue('C') to 'W'
)
private fun String.toPixelAvatarSpec(): PixelAvatarSpec? =
    pixelAvatarSpecForWireValue(this)

internal fun pixelAvatarSpecForWireValue(value: String): PixelAvatarSpec? {
    val normalized = value.trim().takeIf { it.isNotBlank() } ?: return null
    normalized.removePrefixOrNull(PixelAvatarProtocolPrefix)?.let { key ->
        key.removePrefixOrNull(PixelAvatarRandomPrefix)?.let { seed ->
            return seed.takeIf { it.isNotBlank() }?.let(::randomPixelAvatar)
        }
        return RaftPixelAvatarRuntime.current.let { data ->
            data.specs[key] ?: data.specs.getValue(data.defaultKey)
        }
    }
    return null
}

/**
 * Returns the picker keys in display order, mirroring React
 * `AVATAR_KEYS = Object.keys(AVATARS).filter(k => !RESERVED_AVATAR_KEYS.includes(k))`.
 * Includes the default key (`robot`) — React renders the default as a separate
 * second button in the picker (`title="Default (robot)"`) so callers prepend
 * the Upload cell and use this list directly for the remaining keys.
 * Used by the avatar picker modal grid in `MembersAgentProfileTab`.
 */
internal val PixelAvatarPickerKeys: List<String>
    get() = RaftPixelAvatarRuntime.current.let { data -> data.specs.keys.filterNot { it in data.reservedKeys } }
private fun String.removePrefixOrNull(prefix: String): String? = takeIf { it.startsWith(prefix) }?.substring(prefix.length)
private fun randomPixelAvatar(seed: String): PixelAvatarSpec {
    val random = PixelAvatarRandom(pixelHash(seed))
    val (background, fill) = PixelAvatarRandomOptions[(random.next() * PixelAvatarRandomOptions.size).toInt()]
    val grid = List(8) { val left = List(4) { if (random.next() < 0.45) fill else '_' }; (left + left.asReversed()).joinToString("") }
    return PixelAvatarSpec(background, grid)
}
private fun pixelHash(value: String): Int { var hash = 0; value.forEach { hash = (hash shl 5) - hash + it.code }; return hash }
private class PixelAvatarRandom(seed: Int) { private var value = seed; fun next(): Double { value += 1831565813; var mixed = (value xor (value ushr 15)) * (1 or value); mixed = (mixed + ((mixed xor (mixed ushr 7)) * (61 or mixed))) xor mixed; val unsigned = (mixed xor (mixed ushr 14)).toLong() and 0xffffffffL; return unsigned.toDouble() / 4294967296.0 } }
