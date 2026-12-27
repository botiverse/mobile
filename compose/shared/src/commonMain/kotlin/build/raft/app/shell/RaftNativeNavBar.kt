package build.raft.app.shell

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.MutatePriority
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import build.raft.app.AgentLoungeSystemSymbol
import build.raft.app.RaftAvatarKind
import build.raft.app.RaftChannelKindGlyph
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIconName
import build.raft.app.available
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.launch
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.fill
import build.raft.app.get
import build.raft.app.iconName
import build.raft.app.members.iconName
import build.raft.app.raftArgbHex
import build.raft.app.raftChannelKindGlyph
import build.raft.app.settings.iconName
import build.raft.app.thread.ADD_TASK_DEPENDENCY_MENU_ITEM_ID
import build.raft.app.thread.DELETE_TASK_MENU_ITEM_ID
import build.raft.app.thread.FOCUS_MODE_MENU_ITEM_ID
import build.raft.app.thread.FOLLOW_THREAD_MENU_ITEM_ID
import build.raft.app.thread.MARK_THREAD_UNREAD_MENU_ITEM_ID
import build.raft.app.thread.PIN_ACTIVITY_MENU_ITEM_ID
import build.raft.app.thread.PhoneConversationHeaderPrimaryConfig
import build.raft.app.thread.SEARCH_IN_TASK_MENU_ITEM_ID
import build.raft.app.thread.THREAD_FOLLOWERS_MENU_ITEM_ID
import build.raft.app.thread.THREAD_TIMELINE_MENU_ITEM_ID
import build.raft.app.thread.VIEW_TASK_IN_CHANNEL_MENU_ITEM_ID
import build.raft.app.thread.icon
import build.raft.app.thread.splitPhoneConversationHeaderActions
import build.raft.app.toJson
import build.raft.app.toJsonArray
import build.raft.app.wireChannelKind
import build.raft.designsystem.components.RaftSideAction

/*
 * iOS native navigation (mobile_ios_native_nav_v1, default off): the page's top bar drawn by the
 * host's real UINavigationBar instead of a Compose header.
 *
 * A host opts a page in like the native tab bar: it registers a [RaftNativeNavBarBridge] in
 * [RaftNativeNavBarRegistry] and passes the id in pageData under [RaftNativeNavBarHostIdPageDataKey].
 * [RaftTopPageHeader] (and so every head built on it, the conversation head included) then
 * publishes its title, subtitle, actions and title extras to the bridge and draws only a spacer
 * for the host bar's height. Without a bridge (Android, desktop, any page the host does not opt
 * in) nothing changes.
 *
 * Large-title collapse (phase 1): Compose lists are not UIScrollViews, so UIKit cannot see them
 * scroll. The host puts a hidden UIScrollView (the "mirror") behind the page and makes it the
 * navigation controller's content scroll view; the page's primary list
 * ([raftNativeNavBarPrimaryList]) reports its scroll position, which the host writes into the
 * mirror's contentOffset, so UIKit collapses / expands the large title as the list scrolls.
 * To keep content from jumping while the bar changes height, the page does not follow the live
 * safe area during the collapse: a nested-scroll connection consumes the first
 * [RaftNativeNavBarBridge.collapseRange] points of an upward scroll as "collapse" (the list stays
 * put, the head's spacer shrinks by exactly that amount, the bar shrinks by the same amount),
 * and gives them back on the way down once the list is at its top — UIKit's own large-title
 * behaviour. A release in between snaps to collapsed / expanded, like UIKit.
 */

/** pageData key carrying the id of the host's registered [RaftNativeNavBarBridge]. */
const val RaftNativeNavBarHostIdPageDataKey = "slockNativeNavBarHostId"

/** Where a bar button goes. */
enum class RaftNativeNavBarPlacement { Leading, Trailing, Overflow }

/**
 * One bar button (or ⋯ / title-menu row): [icon] is the design-system (Lucide) glyph the Compose
 * head draws for it, which the host draws from its asset catalog (`lucide-<name>`, see
 * [raftNativeNavBarImageAssetName]); [systemSymbol] is the SF Symbol the host falls back to when
 * there is no [icon] or its asset is missing (both null: a text button, or a menu row without an
 * image); [badge] an unread-style count on the button (the system's red badge); [count] a plain
 * count beside the glyph that is not unread (the channel's members: the web header's member
 * count, a quiet number, no red fill); [attention] the "new" dot (the bell); [checked] a menu
 * row's checkmark (the current server); [children] makes it a submenu (a button whose tap opens
 * the menu).
 */
data class RaftNativeNavBarAction(
    val id: String,
    val label: String,
    val systemSymbol: String?,
    val onClick: () -> Unit,
    val badge: Int? = null,
    /** Display text, already capped ("99+"): see [raftNativeNavBarCountText]. */
    val count: String? = null,
    val attention: Boolean = false,
    val enabled: Boolean = true,
    val checked: Boolean = false,
    val destructive: Boolean = false,
    val placement: RaftNativeNavBarPlacement = RaftNativeNavBarPlacement.Trailing,
    val children: List<RaftNativeNavBarAction> = emptyList(),
    /** Ranks for the trailing buttons: the higher stay out of the ⋯ longer (Duo column rule). */
    val priority: Int = 0,
    val icon: RaftLucideIconName? = null,
    /** Secondary line for a native UIMenu row (iOS 16+ `UIAction.subtitle`, e.g. Lounge audience). */
    val subtitle: String? = null,
    /** Starts a new inline menu section before this row (native `UIMenu` separator). */
    val dividerBefore: Boolean = false,
)

/**
 * iOS asset-catalog name of a design-system glyph (`Assets.xcassets/lucide-<wire name>.imageset`,
 * generated with the Compose catalog by scripts/generate_lucide_icons.py, template rendering), the
 * same names the native tab bar uses.
 */
internal fun raftNativeNavBarImageAssetName(icon: RaftLucideIconName): String = raftNativeTabBarImageAssetName(icon)

/** [RaftNativeNavBarAction.count]'s text: null at 0, capped at "99+" as the web header's member count. */
internal fun raftNativeNavBarCountText(count: Int): String? =
    when {
        count <= 0 -> null
        count > 99 -> "99+"
        else -> count.toString()
    }

/** At most this many trailing buttons beside the ⋯ (the Duo column's two-action rule). */
internal const val RaftNativeNavBarMaxTrailing = 2

/**
 * The trailing buttons as the bar shows them: up to [RaftNativeNavBarMaxTrailing] buttons by
 * [RaftNativeNavBarAction.priority] (ties: the one listed first), the rest in the ⋯, both in listed
 * order. Leading and explicit ⋯ rows keep their placement.
 */
internal fun raftNativeNavBarSplit(actions: List<RaftNativeNavBarAction>): List<RaftNativeNavBarAction> {
    val trailing = actions.withIndex().filter { it.value.placement == RaftNativeNavBarPlacement.Trailing }
    val forcedOverflow = actions.any { it.placement == RaftNativeNavBarPlacement.Overflow }
    val room = if (forcedOverflow || trailing.size > RaftNativeNavBarMaxTrailing) RaftNativeNavBarMaxTrailing else trailing.size
    val kept =
        trailing.sortedWith(compareByDescending<IndexedValue<RaftNativeNavBarAction>> { it.value.priority }.thenBy { it.index })
            .take(room)
            .map { it.index }
            .toSet()
    return actions.mapIndexed { index, action ->
        if (action.placement == RaftNativeNavBarPlacement.Trailing && index !in kept) {
            action.copy(placement = RaftNativeNavBarPlacement.Overflow)
        } else {
            action
        }
    }
}

/**
 * Phone conversation header fold (`botiverse/slock#16464`, `#proj-chat:#45`, `#wg-mobile-sync:#13`):
 * on a phone every top-level conversation head shows at most two buttons on the right — the
 * server-selected primary action (default `Search`) and `⋯` — folding all other actions into `⋯`
 * in canonical head order. When [primaryConfig] resolves to `none`, all actions fold into `⋯`.
 * A head with at most two trailing buttons and no pre-existing overflow items keeps both on the bar
 * unless `none` was explicitly selected.
 */
internal fun foldPhoneConversationNativeNavBarActions(
    actions: List<RaftNativeNavBarAction>,
    foldForPhone: Boolean,
    primaryConfig: PhoneConversationHeaderPrimaryConfig = PhoneConversationHeaderPrimaryConfig.Default,
): List<RaftNativeNavBarAction> {
    if (!foldForPhone) return actions
    val trailing = actions.withIndex().filter { it.value.placement == RaftNativeNavBarPlacement.Trailing }
    val hasExplicitOverflow = actions.any { it.placement == RaftNativeNavBarPlacement.Overflow }
    val split =
        splitPhoneConversationHeaderActions(
            actions = trailing,
            idOf = { it.value.id },
            existingMenuItems = hasExplicitOverflow,
            config = primaryConfig,
        )
    if (split.folded.isEmpty()) return actions
    val keptIndices = split.visible.map { it.index }.toSet()
    return actions.mapIndexed { index, action ->
        if (action.placement == RaftNativeNavBarPlacement.Trailing && index !in keptIndices) {
            action.copy(placement = RaftNativeNavBarPlacement.Overflow)
        } else {
            action
        }
    }
}

/** The leading image of the host's title view. */
sealed interface RaftNativeNavBarTitleLeading {
    /**
     * The conversation's channel glyph tile, from the one chooser ([raftChannelKindGlyph]): `#`, lock,
     * joint branch, the public page's globe, two people or the Slack mark (with the corner lock
     * when private).
     */
    data class Channel(val glyph: RaftChannelKindGlyph) : RaftNativeNavBarTitleLeading {
        constructor(channelKind: String?, onPublicPage: Boolean) : this(raftChannelKindGlyph(channelKind, onPublicPage))
    }

    /**
     * A DM peer's avatar, drawn by [RaftAppAvatar] of [kind] (an uploaded photo, a pixel avatar,
     * else the kind's fallback: an agent's robot, a person's placeholder). The app draws it and hands
     * the host the pixels ([RaftNativeNavBarTitleImageCapture]); until they arrive the host draws
     * the kind's fill, with [label]'s initials only for a [RaftAvatarKind.Labeled] face (an agent or
     * a person never shows letters).
     */
    data class Avatar(
        val label: String,
        val avatarWireValue: String?,
        val kind: RaftAvatarKind,
    ) : RaftNativeNavBarTitleLeading

    /**
     * A server's avatar (raft-ui `type="server"`, the web switcher trigger's): [imageUrl] when it
     * is a plain http(s) image, else [label]'s initial in brand yellow on the sticker-ink tile.
     * [hasOtherServerUnread] renders the other-server unread attention dot on the top-right corner.
     */
    data class Server(
        val label: String,
        val imageUrl: String?,
        val hasOtherServerUnread: Boolean = false,
    ) : RaftNativeNavBarTitleLeading

    /**
     * B1 agent conversation switcher avatar (`botiverse/slock#16450`, `#17269`): the agent's avatar
     * carrying the Lounge Sofa or Private Lock corner mark and an optional opposite-side unread
     * count sticker (or dot fallback), paired with a native `UIMenu` (`titleMenu`) attached to the
     * avatar+chevron pill on iOS.
     */
    data class AgentConversation(
        val label: String,
        val avatarWireValue: String?,
        val isLounge: Boolean,
        val attention: Boolean = false,
        val otherSideUnreadCount: Int = 0,
        val agentId: String? = null,
        val cacheServerId: String? = null,
        val accessibilityLabel: String? = null,
    ) : RaftNativeNavBarTitleLeading
}

/** The chevron after a title that opens a menu the page draws itself (Home's server switcher). */
enum class RaftNativeNavBarTitleChevron(internal val wire: String) {
    /** The menu is closed: a tap opens it. */
    Down("down"),

    /** The menu is open: a tap closes it. */
    Up("up"),
}

/** What the old Compose head carried beside the title: drawn by the host's title view. */
data class RaftNativeNavBarTitleExtras(
    val leading: RaftNativeNavBarTitleLeading? = null,
    /** A count next to the title (the members page's roster count). */
    val badge: String? = null,
    /** The head's refresh spinner (legacy secondary pages without a header status title). */
    val refreshing: Boolean = false,
    /** In-place connection / sync status replacing the title text (#proj-mobile:#653). */
    val status: String? = null,
    /** The chevron of a title whose tap ([RaftNativeNavBarHead.onTitleClick]) opens a page-drawn menu. */
    val chevron: RaftNativeNavBarTitleChevron? = null,
    /** Text copied when the user long-presses the title (matching Compose `.raftCopyable`). */
    val copyText: String? = null,
)

/** Everything one head publishes to the host bar. */
internal data class RaftNativeNavBarHead(
    val title: String,
    val subtitle: String?,
    val actions: List<RaftNativeNavBarAction>,
    val extras: RaftNativeNavBarTitleExtras,
    /** The title's menu (Home's server switcher): a chevron beside the title opens it. */
    val titleMenu: List<RaftNativeNavBarAction> = emptyList(),
    /** The head's own Back (an in-page sub-view's); null: the stack's Back (or none at its root). */
    val onBack: (() -> Unit)? = null,
    /**
     * True when the page's primary head must intercept the pushed page's Back (e.g. closing an
     * open Tasks / Files cover on a phone before leaving the conversation). Causes the host to
     * bind the native back action to [onBack] and yield system swipe-back to the in-page cover.
     */
    val interceptsBack: Boolean = false,
    /** A tap on the title (scroll to top, the Settings developer unlock). */
    val onTitleClick: (() -> Unit)? = null,
    /** The title view's leading image as drawn by the app ([RaftNativeNavBarTitleImageCapture]); null until drawn. */
    val titleImage: RaftNativeTabBarAvatar? = null,
    /** A tap on the subtitle line (a reply thread's conversation name opens the parent message). */
    val onSubtitleClick: (() -> Unit)? = null,
    /** Called when the user long-presses the title to copy [RaftNativeNavBarTitleExtras.copyText]. */
    val onTitleCopy: ((String) -> Unit)? = null,
    /**
     * When true and [actions] is empty (e.g. a cold conversation's temporary LoadingShell before
     * FeatureSurfaces mounts), keeps any prefilled bar actions on screen so the buttons do not
     * disappear and pop back in mid-load.
     */
    val preservePrefilledActions: Boolean = false,
)

/** Implemented by the host (Swift). Called on the main thread. */
interface RaftNativeNavBarListener {
    /**
     * Show [title] / [subtitle], the bar buttons of [actionsJson] (`[{"id","label","systemSymbol",
     * "badge","count","attention","enabled","checked","destructive","placement":"leading"|"trailing"|
     * "overflow","children":[..]}]`, in order), the title view extras of [extrasJson]
     * (`{"leading":{"kind":"channel"|"avatar",..},"badge":..,"refreshing":..}`) and the title menu
     * rows of [titleMenuJson] (same row shape; `[]` for none). [hasBack]: the head has a Back of
     * its own (`actionTapped("back")`); [nested]: the head is not the page's first (an in-page
     * sub-view over it). A pushed page pops with the stack's Back unless the head is [nested] with
     * a Back; at the stack's root the host shows the head's Back as a leading button.
     * Buttons and rows carry `"imageAsset":"lucide-<name>"` (the design-system glyph, preferred)
     * and/or `"systemSymbol"` (the fallback). [titleImage]: the title view's leading tile / avatar
     * as the app draws it (non-premultiplied ARGB at the device scale, [RaftNativeNavBarTitleImageSize]
     * points square); null: draw the extras' fallback.
     */
    fun onNativeNavBarChanged(
        title: String,
        subtitle: String?,
        actionsJson: String,
        extrasJson: String,
        titleMenuJson: String,
        hasBack: Boolean,
        nested: Boolean,
        titleImage: RaftNativeTabBarAvatar?,
    )

    /** No head on screen publishes (a tab with its own Compose head): hide the bar. */
    fun onNativeNavBarCleared()

    /**
     * The primary list scrolled: [offset] points from the expanded top (collapse first, then the
     * list's own offset), [contentHeight] the list's estimated content height in points.
     */
    fun onNativeNavBarScroll(offset: Double, contentHeight: Double, dragging: Boolean)
}

class RaftNativeNavBarBridge {
    /**
     * False: the host does not draw the bar (the prototype switched off) and registered the
     * bridge only so the capture script can scroll the page's primary list the same way in both
     * modes. Set before the page is created.
     */
    var hostDrawsBar: Boolean = true

    /** One publishing head; the one activated last that is still on screen is the bar's. */
    internal class Entry {
        var head: RaftNativeNavBarHead? = null

        /** A head that draws itself (not mapped to the bar): on top, it hides the bar. */
        var declined: Boolean = false

        internal val shown: Boolean get() = head != null || declined
    }

    private val entries = mutableListOf<Entry>()
    private var prefill: RaftNativeNavBarHead? = null
    private var prefilledActions: List<RaftNativeNavBarAction> = emptyList()
    private var liveHeadSeen: Boolean = false
    private var listener: RaftNativeNavBarListener? = null
    private var lastWire: List<Any?>? = null
    private var handlers: Map<String, () -> Unit> = emptyMap()

    /**
     * Populates the host bar synchronously before the page's first Compose frame (e.g. from the
     * route payload before `UINavigationController.pushViewController`). Retired permanently as
     * soon as any live Compose head activates or publishes.
     */
    internal fun prefill(head: RaftNativeNavBarHead) {
        if (liveHeadSeen || entries.any { it.shown }) return
        prefill = head
        prefilledActions = head.actions
        if (listener != null) send()
    }

    /** Sets the single host listener and replays what the page published (or prefilled) so far. */
    fun attachListener(listener: RaftNativeNavBarListener) {
        this.listener = listener
        lastWire = null
        // Nothing published or prefilled yet: the host keeps its bar until the page's head arrives.
        if (entries.any { it.shown } || prefill != null) send()
        reportScroll()
    }

    fun detachListener() {
        listener = null
    }

    /** Host -> page: the bar button / menu row [id] (or `back`) was tapped. False when there is none. */
    fun actionTapped(id: String): Boolean {
        val handler = handlers[id] ?: return false
        handler()
        return true
    }

    internal fun activate(entry: Entry) {
        entries.remove(entry)
        entries.add(entry)
        // A head that has not published yet sends from its first publish.
        if (entry.shown) {
            liveHeadSeen = true
            prefill = null
            send()
        }
    }

    internal fun deactivate(entry: Entry) {
        if (!entries.remove(entry)) return
        send()
    }

    internal fun publish(entry: Entry, head: RaftNativeNavBarHead) {
        entry.head = head
        if (entry in entries) {
            liveHeadSeen = true
            prefill = null
            if (entries.lastOrNull { it.shown } === entry) send()
        }
    }

    private fun send() {
        val entry = entries.lastOrNull { it.shown }
        // A declined head on top: no bar (its Compose head draws instead).
        val head = if (entry != null) entry.head else if (!liveHeadSeen) prefill else null
        if (head == null) {
            prefilledActions = emptyList()
            handlers = emptyMap()
            if (lastWire != null && lastWire?.isEmpty() == true) return
            lastWire = emptyList()
            listener?.onNativeNavBarCleared()
            return
        }
        val effectiveActions =
            if (entry != null && head.preservePrefilledActions && head.actions.isEmpty() && prefilledActions.isNotEmpty()) {
                prefilledActions
            } else {
                if (entry != null) prefilledActions = emptyList()
                head.actions
            }
        val actions = raftNativeNavBarSplit(effectiveActions)
        val hasBack = head.onBack != null
        val nested = head.interceptsBack || (entry != null && entries.firstOrNull { it.head != null } !== entry)
        handlers =
            buildMap {
                fun addAll(list: List<RaftNativeNavBarAction>) {
                    list.forEach { action ->
                        put(action.id, action.onClick)
                        addAll(action.children)
                    }
                }
                addAll(actions)
                addAll(head.titleMenu)
                head.onBack?.let { put(RaftNativeNavBarBackId, it) }
                head.onTitleClick?.let { put(RaftNativeNavBarTitleId, it) }
                head.onSubtitleClick?.takeUnless { head.subtitle.isNullOrBlank() }?.let { put(RaftNativeNavBarSubtitleId, it) }
                val copyText = head.extras.copyText?.takeIf { it.isNotBlank() }
                val onTitleCopy = head.onTitleCopy
                if (copyText != null && onTitleCopy != null) {
                    put(RaftNativeNavBarTitleCopyId) { onTitleCopy(copyText) }
                }
            }
        val actionsJson = actions.toJsonArray().toString()
        val titleMenuJson = head.titleMenu.toJsonArray().toString()
        val extrasJson = head.extrasJson().toString()
        val subtitle = head.subtitle?.takeIf { it.isNotBlank() }
        // The title image compares by identity: one instance per captured image.
        val wire = listOf(head.title, subtitle, actionsJson, extrasJson, titleMenuJson, hasBack, nested, head.titleImage)
        if (wire == lastWire) return
        lastWire = wire
        listener?.onNativeNavBarChanged(head.title, subtitle, actionsJson, extrasJson, titleMenuJson, hasBack, nested, head.titleImage)
    }

    // --- Large-title collapse -------------------------------------------------------------------

    /** Host: the page's top safe area (points) with the large title expanded; 0 = unknown. */
    internal var expandedTop by mutableFloatStateOf(0f)
        private set

    /** Host: how many points the large title collapses by; 0 = no large title (inline). */
    internal var collapseRange by mutableFloatStateOf(0f)
        private set

    /** Page: how far the large title is collapsed (0..[collapseRange]), in points. */
    internal var collapse by mutableFloatStateOf(0f)

    /** Page: the primary list's own offset past the top and its estimated content height (points). */
    internal var listOffset = 0f
    internal var listContentHeight = 0f

    /** Page: a finger (or the capture script) is on the list, or its fling / snap is running. */
    internal var dragging = false

    internal val collapseActive: Boolean get() = expandedTop > 0f && collapseRange > 0f

    /**
     * Host -> page: the large-title geometry, measured on the host with the title expanded.
     * [collapseRange] 0 switches the collapse off (the page then follows the live safe area).
     */
    fun setLargeTitleMetrics(expandedTop: Double, collapseRange: Double) {
        this.expandedTop = expandedTop.toFloat().coerceAtLeast(0f)
        this.collapseRange = collapseRange.toFloat().coerceAtLeast(0f)
        collapse = collapse.coerceIn(0f, this.collapseRange)
        reportScroll()
    }

    internal fun reportScroll() {
        listener?.onNativeNavBarScroll((collapse + listOffset).toDouble(), listContentHeight.toDouble(), dragging)
    }

    internal var scriptedScrollHandler: ((Float) -> Unit)? = null
    internal var scriptedScrollEndHandler: (() -> Unit)? = null

    /**
     * Capture script only: scrolls the primary list by [dy] points (positive = the finger moves up)
     * through the same nested-scroll chain a drag uses. False when the page has no primary list.
     */
    fun scriptedScroll(dy: Double): Boolean {
        val handler = scriptedScrollHandler ?: return false
        handler(dy.toFloat())
        return true
    }

    /** Capture script only: the scripted drag was released (zero velocity: a mid-collapse snaps). */
    fun scriptedScrollEnd() {
        scriptedScrollEndHandler?.invoke()
    }
}

private fun RaftNativeNavBarTitleExtras.toJson(): JsonObject =
    buildJsonObject {
        when (val lead = leading) {
            is RaftNativeNavBarTitleLeading.Channel ->
                put(
                    "leading",
                    buildJsonObject {
                        put("kind", "channel")
                        put("channelKind", lead.glyph.wireChannelKind())
                        put("publicPage", lead.glyph == RaftChannelKindGlyph.PublicPage)
                        put("tileArgb", raftArgbHex(RaftColor.Brand))
                        put("inkArgb", raftArgbHex(RaftColor.StickerInk))
                        // The Compose tile's glyph, the same icon in the asset catalog.
                        put(
                            "imageAsset",
                            raftNativeNavBarImageAssetName(
                                lead.glyph.iconName
                            )
                        )
                    }
                )
            is RaftNativeNavBarTitleLeading.Avatar ->
                put(
                    "leading",
                    buildJsonObject {
                        put("kind", "avatar")
                        // The host's stand-in writes these initials; an agent or a person has none.
                        put("label", if (lead.kind == RaftAvatarKind.Labeled) lead.label else "")
                        put("fillArgb", raftArgbHex(lead.kind.fill))
                        put("inkArgb", raftArgbHex(RaftColor.StickerInk))
                    }
                )
            is RaftNativeNavBarTitleLeading.Server ->
                put(
                    "leading",
                    buildJsonObject {
                        put("kind", "server")
                        put("label", lead.label)
                        lead.imageUrl?.let { put("imageUrl", it) }
                        if (lead.hasOtherServerUnread) put("attention", true)
                        put("fillArgb", raftArgbHex(RaftColor.StickerInk))
                        put("inkArgb", raftArgbHex(RaftColor.BrandYellow))
                    }
                )
            is RaftNativeNavBarTitleLeading.AgentConversation ->
                put(
                    "leading",
                    buildJsonObject {
                        put("kind", "agent_conversation")
                        put("label", "")
                        put("side", if (lead.isLounge) "lounge" else "private")
                        if (lead.attention) put("attention", true)
                        if (lead.otherSideUnreadCount > 0) put("otherSideUnreadCount", lead.otherSideUnreadCount)
                        lead.accessibilityLabel?.takeIf { it.isNotBlank() }?.let { put("accessibilityLabel", it) }
                        put("fillArgb", raftArgbHex(RaftAvatarKind.Agent.fill))
                        put("inkArgb", raftArgbHex(RaftColor.StickerInk))
                    }
                )
            null -> Unit
        }
        badge?.let { put("badge", it) }
        if (refreshing) put("refreshing", true)
        status?.takeIf { it.isNotBlank() }?.let { put("status", it) }
        chevron?.let { put("chevron", it.wire) }
        copyText?.takeIf { it.isNotBlank() }?.let { put("copyText", it) }
    }

/** The handler id of a head's own Back ([RaftNativeNavBarHead.onBack]). */
internal const val RaftNativeNavBarBackId = "back"

/** The handler id of a title tap ([RaftNativeNavBarHead.onTitleClick]); extras carry `"titleTap":true`. */
internal const val RaftNativeNavBarTitleId = "title"

/** The handler id of a subtitle tap ([RaftNativeNavBarHead.onSubtitleClick]); extras carry `"subtitleTap":true`. */
internal const val RaftNativeNavBarSubtitleId = "subtitle"

/** The handler id of a title long-press copy ([RaftNativeNavBarHead.onTitleCopy]); extras carry `"copyText"`. */
internal const val RaftNativeNavBarTitleCopyId = "title-copy"

/** The title view extras the host reads, with the title / subtitle taps it should wire. */
internal fun RaftNativeNavBarHead.extrasJson(): JsonObject {
    val taps =
        buildMap {
            if (onTitleClick != null) put("titleTap", kotlinx.serialization.json.JsonPrimitive(true))
            if (onSubtitleClick != null && !subtitle.isNullOrBlank()) put("subtitleTap", kotlinx.serialization.json.JsonPrimitive(true))
        }
    val base = extras.toJson()
    return if (taps.isEmpty()) base else JsonObject(base + taps)
}

private fun List<RaftNativeNavBarAction>.toJsonArray(): kotlinx.serialization.json.JsonArray =
    buildJsonArray {
        forEach { action ->
            addJsonObject {
                put("id", action.id)
                put("label", action.label)
                action.icon?.let { put("imageAsset", raftNativeNavBarImageAssetName(it)) }
                action.systemSymbol?.let { put("systemSymbol", it) }
                action.subtitle?.takeIf { it.isNotBlank() }?.let { put("subtitle", it) }
                action.badge?.let { put("badge", it) }
                action.count?.let { put("count", it) }
                if (action.attention) put("attention", true)
                if (!action.enabled) put("enabled", false)
                if (action.checked) put("checked", true)
                if (action.destructive) put("destructive", true)
                if (action.dividerBefore) put("dividerBefore", true)
                put("placement", action.placement.name.lowercase())
                if (action.children.isNotEmpty()) put("children", action.children.toJsonArray())
            }
        }
    }

/** Host-owned bridges by host id. Exported to Swift as `RaftNativeNavBarRegistry.shared`. */
object RaftNativeNavBarRegistry {
    private val bridges = mutableMapOf<String, RaftNativeNavBarBridge>()

    fun register(hostId: String, bridge: RaftNativeNavBarBridge) {
        if (hostId.isBlank()) return
        bridges[hostId] = bridge
    }

    fun unregister(hostId: String, bridge: RaftNativeNavBarBridge) {
        if (bridges[hostId] === bridge) bridges.remove(hostId)
    }

    internal fun bridgeFor(hostId: String?): RaftNativeNavBarBridge? =
        hostId?.takeIf { it.isNotBlank() }?.let { bridges[it] }
}

/** The host bar of the current page, if the host draws one (null: the page draws its head). */
val LocalRaftNativeNavBar = staticCompositionLocalOf<RaftNativeNavBarBridge?> { null }

/** The page's registered bridge even when the host does not draw the bar (capture scripting). */
val LocalRaftNativeNavBarScript = staticCompositionLocalOf<RaftNativeNavBarBridge?> { null }

/**
 * The head of a page on the host bar that draws itself instead ([raftNativeNavBarHeadMapped] false):
 * while it is the top head, the host hides its bar, so the page's Compose head is the only one.
 */
@Composable
internal fun RaftNativeNavBarDecline() {
    val bridge = LocalRaftNativeNavBar.current ?: return
    val active = LocalRaftPageActive.current
    val entry = remember(bridge) { RaftNativeNavBarBridge.Entry().also { it.declined = true } }
    DisposableEffect(bridge, entry, active) {
        if (active) bridge.activate(entry)
        onDispose { bridge.deactivate(entry) }
    }
}

/**
 * A head may go on the host bar only when everything it shows is mapped: Compose trailing buttons
 * ([hasComposeTrailing]) need bar buttons ([nativeActions]), else the head keeps drawing itself (a
 * page moved to the main stack before its head was mapped must not lose its buttons).
 */
internal fun raftNativeNavBarHeadMapped(hasComposeTrailing: Boolean, nativeActions: List<RaftNativeNavBarAction>): Boolean =
    !hasComposeTrailing || nativeActions.isNotEmpty()

/**
 * Publishes the head to the host bar when there is one. True when the host draws it (the caller
 * then draws only [RaftNativeNavBarHeadSpacer]). Only while the enclosing page is active (a
 * kept-alive shell tab publishes when it is selected); the head published last that is still on
 * screen is the bar's, so an in-page sub-view's head covers its page's and gives it back.
 */
@Composable
internal fun raftNativeNavBarPublish(
    title: String,
    subtitle: String?,
    actions: List<RaftNativeNavBarAction>,
    extras: RaftNativeNavBarTitleExtras = RaftNativeNavBarTitleExtras(),
    titleMenu: List<RaftNativeNavBarAction> = emptyList(),
    onBack: (() -> Unit)? = null,
    interceptsBack: Boolean = false,
    onTitleClick: (() -> Unit)? = null,
    titleImage: RaftNativeTabBarAvatar? = null,
    onSubtitleClick: (() -> Unit)? = null,
    onTitleCopy: ((String) -> Unit)? = null,
    preservePrefilledActions: Boolean = false,
): Boolean {
    val drawn = LocalRaftNativeNavBar.current
    // Capture only: with the prototype off the page still registers its actions in the script
    // bridge (nothing is drawn by the host), so one capture script drives both modes alike.
    val bridge = drawn ?: LocalRaftNativeNavBarScript.current ?: return false
    val active = LocalRaftPageActive.current
    val entry = remember(bridge) { RaftNativeNavBarBridge.Entry() }
    DisposableEffect(bridge, entry, active) {
        if (active) bridge.activate(entry)
        onDispose { bridge.deactivate(entry) }
    }
    val head =
        RaftNativeNavBarHead(
            title = title,
            subtitle = subtitle,
            actions = actions,
            extras = extras,
            titleMenu = titleMenu,
            onBack = onBack,
            interceptsBack = interceptsBack,
            onTitleClick = onTitleClick,
            titleImage = titleImage,
            onSubtitleClick = onSubtitleClick,
            onTitleCopy = onTitleCopy,
            preservePrefilledActions = preservePrefilledActions,
        )
    SideEffect { if (active) bridge.publish(entry, head) }
    return drawn != null
}

/**
 * The Duo side column's actions ([RaftSideAction], the one source of a head's buttons) as bar
 * buttons: the same ids, labels, glyphs ([RaftSideAction.iconName], the Lucide icon the column
 * draws), enabled / attention states and the same two-visible rule (a negative
 * [RaftSideAction.priority] goes to the ⋯ first). The SF Symbol fallback is the action's own, else
 * the one [raftNativeNavBarSymbolFor] knows for its id.
 */
internal fun List<RaftSideAction>.toRaftNativeNavBarActions(): List<RaftNativeNavBarAction> =
    map { action ->
        RaftNativeNavBarAction(
            id = action.id,
            label = action.label,
            systemSymbol = action.systemSymbol ?: raftNativeNavBarSymbolFor(action.id),
            onClick = action.onClick,
            attention = action.attention,
            enabled = action.enabled,
            priority = if (action.keepVisible) Int.MAX_VALUE else action.priority,
            icon = action.iconName?.let(::raftLucideIconNameForWire),
        )
    }

private val raftLucideIconNamesByWire: Map<String, RaftLucideIconName> by lazy {
    RaftLucideIconName.entries.associateBy { it.wireName }
}

internal fun raftLucideIconNameForWire(wireName: String): RaftLucideIconName? = raftLucideIconNamesByWire[wireName]

/** SF Symbols for the side-column action ids whose column draws a Lucide glyph (prototype table). */
internal fun raftNativeNavBarSymbolFor(id: String): String? =
    when (id) {
        "home-bell" -> "bell"
        "lounge" -> AgentLoungeSystemSymbol
        "thread-search", SEARCH_IN_TASK_MENU_ITEM_ID -> "magnifyingglass"
        "thread-call" -> "phone"
        "thread-side-card-tasks" -> "checklist"
        "thread-side-card-files" -> "paperclip"
        "thread-settings" -> "gearshape"
        "thread-open-in-channel", VIEW_TASK_IN_CHANNEL_MENU_ITEM_ID -> "mappin.and.ellipse"
        FOCUS_MODE_MENU_ITEM_ID -> "arrow.up.left.and.arrow.down.right"
        MARK_THREAD_UNREAD_MENU_ITEM_ID -> "message.badge"
        THREAD_TIMELINE_MENU_ITEM_ID -> "list.bullet"
        THREAD_FOLLOWERS_MENU_ITEM_ID -> "person.2"
        FOLLOW_THREAD_MENU_ITEM_ID -> "bell.badge"
        PIN_ACTIVITY_MENU_ITEM_ID -> "pin"
        ADD_TASK_DEPENDENCY_MENU_ITEM_ID -> "text.badge.plus"
        DELETE_TASK_MENU_ITEM_ID -> "trash"
        else -> null
    }

/**
 * The space the host bar takes above the page. With a collapsing large title it is the page's own
 * `expandedTop - collapse` (read at layout, so a scroll frame only re-lays the spacer out), never
 * the live safe area: the safe area follows the bar a frame later through the insets event, which
 * would make the content jump. Otherwise the live top safe area.
 */
@Composable
internal fun RaftNativeNavBarHeadSpacer(
    bridge: RaftNativeNavBarBridge,
    modifier: Modifier = Modifier,
    liveTop: Dp,
    // Never seen: an offscreen capture ([RaftNativeNavBarTitleImageCapture]) rides here.
    content: @Composable BoxScope.() -> Unit = {},
) {
    // A head at the top (liveTop > 0) keeps the host bar's real height, also when the status bar
    // is hidden (landscape iPhone), where the page's own top padding is a fixed 12dp.
    val hostTop = raftNativeNavBarLiveTop()
    @Suppress("NAME_SHADOWING")
    val liveTop = if (liveTop > 0.dp && hostTop != null) hostTop else liveTop
    androidx.compose.foundation.layout.Box(
        modifier =
            modifier.layout { measurable, constraints ->
                val heightPt = if (bridge.collapseActive) (bridge.expandedTop - bridge.collapse).coerceAtLeast(0f) else liveTop.value
                val height = heightPt.dp.roundToPx().coerceAtLeast(0)
                val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                layout(constraints.maxWidth, height) { placeable.place(0, 0) }
            },
        content = content,
    )
}

private fun LazyListState.isAtTop(): Boolean = firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0

/** UIKit's large-title rule: collapse before the list scrolls up, expand once it is back at its top. */
private class RaftNativeNavBarCollapseConnection(
    private val bridge: RaftNativeNavBarBridge,
    private val state: LazyListState,
    private val density: Float,
) : NestedScrollConnection {
    private fun take(dyPt: Float): Float {
        // dyPt < 0: content moving up (collapse); > 0: moving down (expand).
        val before = bridge.collapse
        bridge.collapse = (before - dyPt).coerceIn(0f, bridge.collapseRange)
        val used = bridge.collapse - before
        if (used != 0f) bridge.reportScroll()
        return -used
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && !bridge.dragging) {
            bridge.dragging = true
            bridge.reportScroll()
        }
        if (!bridge.collapseActive) return Offset.Zero
        val dyPt = available.y / density
        val used =
            when {
                dyPt < 0f && bridge.collapse < bridge.collapseRange -> take(dyPt)
                dyPt > 0f && bridge.collapse > 0f && state.isAtTop() -> take(dyPt)
                else -> 0f
            }
        return Offset(0f, used * density)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (!bridge.collapseActive) return Offset.Zero
        val dyPt = available.y / density
        // The list reached its top within this delta: the rest expands the title.
        if (dyPt > 0f && bridge.collapse > 0f) return Offset(0f, take(dyPt) * density)
        return Offset.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        snap()
        if (bridge.dragging) {
            bridge.dragging = false
            bridge.reportScroll()
        }
        return Velocity.Zero
    }

    suspend fun snap() {
        val range = bridge.collapseRange
        val from = bridge.collapse
        if (!bridge.collapseActive || from <= 0f || from >= range) return
        val target = if (from > range / 2f) range else 0f
        animate(from, target, animationSpec = tween(durationMillis = 220)) { value, _ ->
            bridge.collapse = value
            bridge.reportScroll()
        }
    }
}

/**
 * Marks [state] as the page's primary list for the host bar: its scroll drives the large-title
 * collapse (see the file comment) and its offset is mirrored into the host's hidden scroll view.
 * No-op without a host bar (Android, desktop, pages the host does not opt in).
 */
@Composable
internal fun Modifier.raftNativeNavBarPrimaryList(state: LazyListState): Modifier {
    val bridge = LocalRaftNativeNavBarScript.current ?: return this
    val drawsBar = LocalRaftNativeNavBar.current != null
    val density = LocalDensity.current.density
    val connection = remember(bridge, state, density) { RaftNativeNavBarCollapseConnection(bridge, state, density) }
    val dispatcher = remember { NestedScrollDispatcher() }
    val scope = rememberCoroutineScope()
    val innerConnection = remember { object : NestedScrollConnection {} }
    DisposableEffect(bridge, state, dispatcher) {
        bridge.scriptedScrollHandler = { dyPt ->
            // What Compose's scrollable does for one drag delta, inside the list's scroll scope:
            // pre-scroll up the chain, the list takes what it can, post-scroll the rest.
            scope.launch {
                state.scroll(MutatePriority.UserInput) {
                    val delta = Offset(0f, -dyPt * density)
                    val pre = dispatcher.dispatchPreScroll(delta, NestedScrollSource.UserInput)
                    val left = delta - pre
                    var listConsumed = -scrollBy(-left.y)
                    if (listConsumed == 0f && left.y != 0f) {
                        // Capture diagnostics: the scope's scrollBy moved nothing; try the raw path.
                        listConsumed = -state.dispatchRawDelta(-left.y)
                    }
                    println(
                        "RAFT_PROTO_SCRIPT_SCROLL dy=$dyPt pre=${pre.y} left=${left.y} consumed=$listConsumed " +
                            "first=${state.firstVisibleItemIndex}/${state.firstVisibleItemScrollOffset} " +
                            "fwd=${state.canScrollForward} items=${state.layoutInfo.totalItemsCount} " +
                            "viewport=${state.layoutInfo.viewportSize}"
                    )
                    dispatcher.dispatchPostScroll(
                        Offset(0f, listConsumed),
                        Offset(0f, left.y - listConsumed),
                        NestedScrollSource.UserInput
                    )
                }
            }
        }
        bridge.scriptedScrollEndHandler = {
            // The release: a zero-velocity fling through the chain (a mid-collapse snaps).
            scope.launch {
                val pre = dispatcher.dispatchPreFling(Velocity.Zero)
                dispatcher.dispatchPostFling(Velocity.Zero - pre, Velocity.Zero)
            }
        }
        onDispose {
            bridge.scriptedScrollHandler = null
            bridge.scriptedScrollEndHandler = null
        }
    }
    if (!drawsBar) return this.nestedScroll(innerConnection, dispatcher)
    LaunchedEffect(bridge, state, density) {
        snapshotFlow {
            val info = state.layoutInfo
            val items = info.visibleItemsInfo
            val average = if (items.isEmpty()) 0f else items.sumOf { it.size }.toFloat() / items.size
            val offsetPx =
                if (state.firstVisibleItemIndex == 0) {
                    state.firstVisibleItemScrollOffset.toFloat()
                } else {
                    // Past the first item: an estimate is enough (UIKit only needs "scrolled").
                    state.firstVisibleItemIndex * average + state.firstVisibleItemScrollOffset
                }
            Pair(offsetPx / density, info.totalItemsCount * average / density)
        }.collect { (offset, height) ->
            bridge.listOffset = offset
            bridge.listContentHeight = height
            bridge.reportScroll()
        }
    }
    return this.nestedScroll(connection).nestedScroll(innerConnection, dispatcher)
}
