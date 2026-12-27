package build.raft.app.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import build.raft.app.RaftBackHandler
import build.raft.app.compat.pager.RaftPageRegistry
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.LocalRaftNativeNavBarScript
import build.raft.app.shell.LocalRaftSidePanePage
import build.raft.app.shell.raftWindowWide
import build.raft.designsystem.components.LocalRaftStatusBarBackdrop
import build.raft.designsystem.components.raftTapSink
import build.raft.designsystem.components.rememberRaftStableWindowInsets
import build.raft.designsystem.focus.RaftFocusRegion
import build.raft.designsystem.focus.RaftFocusRegionHost
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius

/** Test tag of the full-window dark translucent scrim behind a wide [RaftOverlayScene] lightbox. */
const val RAFT_OVERLAY_SCRIM_TEST_TAG = "raftOverlayLightboxScrim"

/** Test tag of the bounded lightbox card container rendered by [RaftOverlayScene]. */
const val RAFT_OVERLAY_CARD_TEST_TAG = "raftOverlayLightboxCard"

private val RaftOverlayEdgeInset = 24.dp
private val RaftOverlayMaxWidth = 1120.dp
private val RaftOverlayMaxHeight = 860.dp
private val RaftOverlayCardShadowElevation = 24.dp

/**
 * Whether the top window-stack entry should be hosted as a wide [RaftOverlayScene] lightbox
 * instead of a full-window scene (#proj-mobile:#774 PR 6).
 *
 * Requires:
 * - wide window (`[wide] == true`), so narrow phone screens keep full-window presentation untouched;
 * - at least one underlying entry (`[entryCount] > 1`), satisfying Navigation 3's non-empty
 *   [OverlayScene.overlaidEntries] contract;
 * - [topPresentation] is [RaftPagePresentation.DialogLightbox] (e.g., `compose_file_preview`).
 */
fun raftOverlaySceneApplies(
    wide: Boolean,
    entryCount: Int,
    topPresentation: RaftPagePresentation,
): Boolean = wide && entryCount > 1 && topPresentation == RaftPagePresentation.DialogLightbox

/**
 * Whether the current window width meets the wide breakpoint for [RaftOverlaySceneStrategy].
 * Exposed publicly so platform hosts (e.g. Android dark system-bar coordination) share the exact
 * same breakpoint decision as [RaftPageStackDisplay] and [RaftMobilePageStackDisplay].
 */
@Composable
@ReadOnlyComposable
fun raftOverlaySceneWindowWide(): Boolean = raftWindowWide()

/**
 * True when [pages]'s top entry is rendered as an in-window [RaftOverlayScene] lightbox at [wide].
 */
fun raftStackTopIsOverlay(
    pages: List<RaftStackPage>,
    wide: Boolean,
    presentationOf: (RaftStackPage) -> RaftPagePresentation = {
        RaftPageRegistry.presentation(it.args.pageName, it.key.pageData)
    },
): Boolean {
    val top = pages.lastOrNull() ?: return false
    return raftOverlaySceneApplies(
        wide = wide,
        entryCount = pages.size,
        topPresentation = presentationOf(top),
    )
}

/**
 * Index of the top-most non-overlay entry visible beneath an active [RaftOverlayScene] lightbox,
 * or `-1` when no overlay is active on top of [pages].
 */
fun raftStackOverlaidTopIndex(
    pages: List<RaftStackPage>,
    wide: Boolean,
    presentationOf: (RaftStackPage) -> RaftPagePresentation = {
        RaftPageRegistry.presentation(it.args.pageName, it.key.pageData)
    },
): Int {
    if (!raftStackTopIsOverlay(pages, wide, presentationOf)) return -1
    var index = pages.lastIndex
    while (index > 0 && presentationOf(pages[index]) == RaftPagePresentation.DialogLightbox) {
        index--
    }
    return index
}

/**
 * Navigation 3 [OverlayScene] for wide-screen [RaftPagePresentation.DialogLightbox] pages such as
 * `compose_file_preview` (#proj-mobile:#774 PR 6).
 *
 * Renders a full-window translucent dark scrim and centered bounded lightbox card ABOVE the live
 * underlying workspace scene (`[overlaidEntries]`), keeping the underlying multi-pane workspace
 * mounted and visible underneath without collapsing panes or dropping state.
 *
 * Provides [LocalRaftPaneContext] with [RaftPanePlacement.DialogLightbox] (`depth = 1`,
 * `topBarCleared = true`, `onClosePane = onBack`), clears [LocalRaftSidePanePage],
 * [LocalRaftStatusBarBackdrop], and iOS native nav bar locals so the lightbox owns its own header
 * chrome, and scopes keyboard focus traversal to [RaftFocusRegion.Modal].
 */
class RaftOverlayScene<T : Any>(
    val entry: NavEntry<T>,
    override val overlaidEntries: List<NavEntry<T>>,
    override val previousEntries: List<NavEntry<T>>,
    private val onBack: () -> Unit,
) : OverlayScene<T> {
    init {
        require(overlaidEntries.isNotEmpty()) { "RaftOverlayScene needs at least one overlaid entry" }
    }

    override val key: Any = entry.contentKey

    override val entries: List<NavEntry<T>> = listOf(entry)

    override val content: @Composable () -> Unit = {
        val currentOnBack by rememberUpdatedState(onBack)
        // Registered BEFORE entry.Content() so in-page steps (e.g. image editor) dismiss first,
        // and the next Back / Escape / Cmd+[ pops ONLY this lightbox overlay cleanly.
        RaftBackHandler(
            enabled = true,
            label = "raft_overlay_lightbox",
            blocksBackSwipe = true,
        ) {
            currentOnBack()
        }
        val shape = RoundedCornerShape(RaftRadius.Dialog)
        val paneContext =
            remember {
                RaftPaneContext(
                    placement = RaftPanePlacement.DialogLightbox,
                    depth = 1,
                    topBarCleared = true,
                    onNavigateBack = null,
                    onClosePane = { currentOnBack() },
                )
            }
        Box(Modifier.fillMaxSize()) {
            // Full-bleed dark translucent scrim behind the lightbox card: taps outside the card
            // dismiss the lightbox, and stray drags/scrolls are consumed so nothing reaches the
            // live underlying workspace.
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(RaftTheme.scrim)
                        .testTag(RAFT_OVERLAY_SCRIM_TEST_TAG)
                        // raw-click: lightbox scrim dismiss over live workspace
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { currentOnBack() },
                        )
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent(PointerEventPass.Final).changes.forEach { it.consume() }
                                }
                            }
                        },
            )
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(rememberRaftStableWindowInsets(WindowInsets.safeDrawing))
                        .padding(RaftOverlayEdgeInset),
                contentAlignment = Alignment.Center,
            ) {
                RaftFocusRegionHost(
                    region = RaftFocusRegion.Modal,
                    modifier =
                        Modifier
                            .widthIn(max = RaftOverlayMaxWidth)
                            .heightIn(max = RaftOverlayMaxHeight)
                            .fillMaxSize()
                            .shadow(RaftOverlayCardShadowElevation, shape)
                            .clip(shape)
                            .raftTapSink()
                            .testTag(RAFT_OVERLAY_CARD_TEST_TAG),
                ) {
                    CompositionLocalProvider(
                        LocalRaftPaneContext provides paneContext,
                        LocalRaftSidePanePage provides null,
                        LocalRaftStatusBarBackdrop provides null,
                        LocalRaftNativeNavBar provides null,
                        LocalRaftNativeNavBarScript provides null,
                    ) {
                        entry.Content()
                    }
                }
            }
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is RaftOverlayScene<*> &&
                    key == other.key &&
                    entry == other.entry &&
                    overlaidEntries == other.overlaidEntries &&
                    previousEntries == other.previousEntries
                )

    override fun hashCode(): Int {
        var result = key.hashCode()
        result = 31 * result + entry.hashCode()
        result = 31 * result + overlaidEntries.hashCode()
        result = 31 * result + previousEntries.hashCode()
        return result
    }

    override fun toString(): String =
        "RaftOverlayScene(key=$key, overlaidEntries=${overlaidEntries.map { it.contentKey }})"
}

/**
 * Navigation 3 [SceneStrategy] that presents a wide-screen [RaftPagePresentation.DialogLightbox]
 * top entry (such as `compose_file_preview`) as a [RaftOverlayScene] over the live underlying
 * workspace scene.
 *
 * Returns `null` when [enabled] is false (narrow phone screens), when only the root entry is on
 * the stack, or when the top entry's presentation is not [RaftPagePresentation.DialogLightbox]
 * (e.g. a full-window page pushed on top of a lightbox), delegating cleanly to the next strategy.
 */
class RaftOverlaySceneStrategy<T : Any>(
    val enabled: Boolean = true,
) : SceneStrategy<T> {
    override fun SceneStrategyScope<T>.calculateScene(entries: List<NavEntry<T>>): Scene<T>? =
        calculateOverlayScene(entries = entries, onBack = onBack)

    internal fun calculateOverlayScene(
        entries: List<NavEntry<T>>,
        onBack: () -> Unit = {},
    ): Scene<T>? {
        val top = entries.lastOrNull() ?: return null
        if (!raftOverlaySceneApplies(wide = enabled, entryCount = entries.size, topPresentation = top.raftPagePresentation())) {
            return null
        }
        val underlying = entries.dropLast(1)
        return RaftOverlayScene(
            entry = top,
            overlaidEntries = underlying,
            previousEntries = underlying,
            onBack = onBack,
        )
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is RaftOverlaySceneStrategy<*> && enabled == other.enabled)

    override fun hashCode(): Int = enabled.hashCode()

    override fun toString(): String = "RaftOverlaySceneStrategy(enabled=$enabled)"
}
