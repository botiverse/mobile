package build.raft.app.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.rememberLifecycleOwner
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.get
import androidx.navigation3.runtime.metadata
import androidx.navigation3.ui.NavDisplay
import build.raft.app.shell.RAFT_OPEN_WITHOUT_ANIMATION
import build.raft.app.shell.raftPlacedWhen
import build.raft.app.compat.ui.RaftProvidePageActive
import build.raft.app.compat.ui.RaftProvideStackPageHostImeInsets
import build.raft.app.RaftProvidePixelAvatarData
import build.raft.app.resources.RaftProvideResourceEnvironment
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * [stack]'s `NavDisplay` on a phone window (Android app shell; iOS later): [RaftMobileStackScene]
 * (push / pop motion, the predictive back preview of the page below), a ViewModel store per page,
 * and only the top page active.
 *
 * Pages not on top are paused, as an Activity under another one is stopped: their lifecycle is
 * capped at CREATED (the shared page host sends them `viewDidDisappear`, lifecycle-aware collectors
 * stop) and they are inactive ([RaftProvidePageActive]: their back handlers do not register, so a
 * covered shell's handlers never take Back from the page on top). Laid out at 0x0, they draw nothing.
 *
 * The root page (the app shell) is composed once, outside `NavDisplay`, and drawn under it where the
 * scenes would draw it ([RaftMobileStackRootPage]); the pages over it are `NavDisplay`'s entries.
 *
 * Text focus: when the top page changes (a push or a pop), the window's text focus is cleared before
 * the new top page composes, so a covered chat's composer gives up the keyboard (an Activity
 * covered by a new one loses window focus the same way) and a page that focuses its field on open
 * (Search) still gets it.
 *
 * Back order: the top page's own back handlers (registered after this display's), then this
 * display pops the top page, then, with only the root page left (no previous scene, `NavDisplay`'s
 * handler off), the root page's handlers and the host's own fallback.
 *
 * [transitions] (optional) hears each push, pop and predictive back gesture from its start to its
 * settled motion ([RaftStackTransitionTracker]); the Android host measures their frames.
 */
@Composable
fun RaftMobilePageStackDisplay(
    stack: RaftPageStack,
    transitions: RaftStackTransitionListener? = null,
    rootSurface: (() -> String?)? = null,
    isWide: Boolean? = null,
    pageContent: @Composable (RaftStackPage) -> Unit,
) {
    // The root page never leaves the stack; guard NavDisplay's non-empty requirement anyway.
    if (stack.pages.isEmpty()) return
    val wide = isWide ?: raftOverlaySceneWindowWide()
    val motion = remember { RaftMobileStackMotion().apply { settledTop = stack.pages.last().contentKey } }
    val pagesSnapshot = stack.pages.toList()
    val overlaidTopIndex = raftStackOverlaidTopIndex(pagesSnapshot, wide = wide)
    val topIsOverlay = overlaidTopIndex >= 0
    val contentKeys = pagesSnapshot.map { it.contentKey }
    val rootKey = contentKeys.firstOrNull()
    val tracker = remember { RaftStackTransitionTracker() }
    tracker.listener = transitions
    tracker.liveSurfaceForKey =
        if (transitions != null && rootSurface != null && rootKey != null) {
            { key -> if (key == rootKey) rootSurface() else null }
        } else {
            null
        }
    // After the change is applied, before the scenes' motion reports (their effects run later).
    SideEffect {
        val surfacesByKey =
            if (transitions != null) {
                buildMap(pagesSnapshot.size) {
                    for (page in pagesSnapshot) {
                        val surface =
                            if (page === pagesSnapshot.firstOrNull()) {
                                rootSurface?.invoke() ?: page.traceSurface
                            } else {
                                page.traceSurface
                            }
                        surface?.let { put(page.contentKey, it) }
                    }
                }
            } else {
                emptyMap()
            }
        tracker.onStack(contentKeys, surfacesByKey)
    }

    val topOpensWithoutMotion =
        (stack.pages.last().key.pageData[RAFT_OPEN_WITHOUT_ANIMATION] as? JsonPrimitive)?.booleanOrNull == true
    motion.update(contentKeys, topOpensWithoutMotion = topOpensWithoutMotion)
    // A settle that never comes (a scene left mid motion) must not leave the top page inactive.
    // An active overlay lightbox has no slide motion: it settles immediately without overwriting
    // `motion.settledTop` (which tracks the underlying scene so dismissing the lightbox restores
    // the workspace as active on the very first frame).
    LaunchedEffect(contentKeys.last(), topIsOverlay) {
        if (topIsOverlay) {
            if (transitions != null) tracker.onSettled(contentKeys.last())
        } else {
            if (transitions != null && motion.settledTop == contentKeys.last()) {
                tracker.onSettled(contentKeys.last())
            }
            delay(RaftMobileStackSettleFallbackMillis)
            motion.settledTop = contentKeys.last()
        }
    }

    val currentTopIsOverlay by rememberUpdatedState(topIsOverlay)
    val currentOverlaidTopIndex by rememberUpdatedState(overlaidTopIndex)
    val mobileSceneStrategy =
        remember(motion, tracker, transitions != null) {
            RaftMobileStackSceneStrategy<RaftStackPage>(motion, tracker.takeIf { transitions != null })
        }
    val sceneStrategies =
        remember(wide, mobileSceneStrategy) {
            listOf(RaftOverlaySceneStrategy<RaftStackPage>(enabled = wide), mobileSceneStrategy)
        }
    val focusManager = LocalFocusManager.current
    // Before NavDisplay: its effects (the new top page's focus requests) run after this one.
    DisposableEffect(stack.pages.last().contentKey) {
        focusManager.clearFocus(force = true)
        onDispose {}
    }
    val saveableStateHolder = rememberSaveableStateHolder()
    val entryDecorators = remember(saveableStateHolder) { listOf(raftMobileStackSaveableDecorator<RaftStackPage>(saveableStateHolder)) }
    // Share one locale observer across the whole phone stack so every pushed page skips
    // per-string collectAsState coroutines; the Android host stack wraps this in
    // RaftReactionAtlasProvider so bitmap decoding stays out of headless navigation tests.
    RaftProvideResourceEnvironment {
    RaftProvidePixelAvatarData {
    Box(Modifier.fillMaxSize()) {
        NavDisplay(
            backStack = stack.pages,
            onBack = { if (stack.pages.size > 1) stack.back() },
            entryDecorators = entryDecorators,
            sceneStrategies = sceneStrategies,
            transitionSpec = { RaftMobileStackSceneTransform },
            popTransitionSpec = { RaftMobileStackSceneTransform },
            predictivePopTransitionSpec = { RaftMobileStackSceneTransform },
            entryProvider = { page ->
                if (page === stack.pages.firstOrNull()) {
                    // Drawn by RaftMobileStackRootPage below; the scenes keep an empty slot for it.
                    NavEntry(page, contentKey = page.contentKey, metadata = raftMobileStackEntryMetadata(page) + RaftMobileStackRootSlot) {}
                } else {
                    NavEntry(page, contentKey = page.contentKey, metadata = raftMobileStackEntryMetadata(page)) {
                        RaftStackPageViewModels {
                            val pageCover = remember(page) { RaftStackPageCover(stack, motion, page) }
                            val top = stack.pages.lastOrNull() === page
                            val isOverlayTop = top && currentTopIsOverlay
                            val coveredByOverlay = currentOverlaidTopIndex > 0 && stack.pages.getOrNull(currentOverlaidTopIndex) === page
                            val settled = isOverlayTop || motion.settledTop == page.contentKey
                            // Popped or replaced: still composed while it slides out, never shown again.
                            val leaving = stack.pages.none { it === page }
                            // On top: resumed at once (its content renders through the slide), active (back
                            // handlers, viewDidAppear: read state, realtime interest, loads) once settled.
                            // Until then it is in motion (LocalRaftStackPageInMotion): heavy first builds wait.
                            val hostImeActive =
                                raftStackPageHostImeActive(
                                    top = top,
                                    settled = settled,
                                    pushed = if (isOverlayTop) false else motion.isPushed(page.contentKey),
                                    pageName = page.args.pageName,
                                )
                            val maxLifecycle =
                                when {
                                    top -> Lifecycle.State.RESUMED
                                    coveredByOverlay -> Lifecycle.State.STARTED
                                    else -> Lifecycle.State.CREATED
                                }
                            CompositionLocalProvider(
                                LocalRaftStackPageInMotion provides (top && !settled),
                                LocalRaftStackPageLeaving provides leaving,
                                LocalRaftStackPageCover provides pageCover,
                            ) {
                                RaftProvideStackPageHostImeInsets(active = hostImeActive, diagPage = page.args.pageName) {
                                    RaftStackPageActivity(
                                        maxLifecycle = maxLifecycle,
                                        active = top && settled,
                                        toastAvoidActive = top,
                                        shown = (top && settled) || coveredByOverlay,
                                    ) {
                                        Box(
                                            if (coveredByOverlay) {
                                                Modifier.fillMaxSize().clearAndSetSemantics {}
                                            } else {
                                                Modifier.fillMaxSize()
                                            },
                                        ) {
                                            pageContent(page)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
        )
        // After NavDisplay: its back handler registers first, and this reads the target scene's
        // RaftMobileStackMotion.rootShown of this same composition.
        RaftMobileStackRootPage(
            stack = stack,
            motion = motion,
            coveredByOverlay = overlaidTopIndex == 0,
            modifier = Modifier.zIndex(-1f),
            pageContent = pageContent,
        )
    }
    }
    }
}

/**
 * The root page (the app shell), composed once, here, and never by NavDisplay (Hands 1dd76297,
 * 0ac26a92: "Key compose_slock_app_shell#0 was used multiple times", on a wide window as a page was
 * pushed over the shell). Navigation 3 renders each entry as movable content and moves it into the
 * scene of every push and pop; the root page is under every page, so the shell, with all it holds
 * (on the wide layout the conversation and its lists too), moved on every push and pop, and on a
 * wide window it was composed a second time while still composed. Here it stays where it is.
 *
 * Drawn under NavDisplay ([modifier] puts it below) where the scenes would have drawn it
 * ([RaftMobileStackMotion.rootShown]: on top, or covered by a push still sliding in; the scene's
 * slot for it takes the taps then), and measured at full size without placement while covered ([raftPlacedWhen]) so
 * kept-alive tabs never collapse to 0x0 and rebuild on gesture back. Lifecycle and activity match
 * a stack page's, and no higher than STARTED until its scene has settled, as NavDisplay's scene
 * lifecycle capped it.
 */
@Composable
private fun RaftMobileStackRootPage(
    stack: RaftPageStack,
    motion: RaftMobileStackMotion,
    coveredByOverlay: Boolean,
    modifier: Modifier,
    pageContent: @Composable (RaftStackPage) -> Unit,
) {
    val root = stack.pages.firstOrNull() ?: return
    // A stable key (not the page instance) so the root page's saved UI state comes back after a recreation.
    // Keep the root shell measured at full window constraints and skip placement while covered so
    // kept-alive tabs never collapse to 0x0 and rebuild their lists / toolbars from scratch when
    // gesture back reveals the shell. motion.rootShown is read in measure ([raftPlacedWhen]), not
    // in placement only: a placement-only flip replays the cached MeasureResult and can place a
    // child the shell dropped in the same pass (iOS "LayoutNode should be attached to an owner").
    val placedModifier = remember(motion) { Modifier.raftPlacedWhen { motion.rootShown } }
    val cover = remember(stack, motion) { RaftStackRootCover(stack, motion) }
    key(root.contentKey) {
        Box(
            modifier
                .fillMaxSize()
                .then(placedModifier)
                .then(if (coveredByOverlay) Modifier.clearAndSetSemantics {} else Modifier),
        ) {
            RaftStackPageViewModels {
                val top = stack.pages.lastOrNull() === root
                val settled = motion.settledTop == root.contentKey
                val coveredInPush =
                    !coveredByOverlay && raftStackRootCoveredInPush(top = top, settled = settled, rootShown = motion.rootShown)
                val maxLifecycle =
                    if (coveredByOverlay) {
                        Lifecycle.State.STARTED
                    } else {
                        raftStackRootMaxLifecycle(top = top, settled = settled, coveredInPush = coveredInPush)
                    }
                CompositionLocalProvider(
                    LocalRaftStackPageInMotion provides (top && !settled),
                    LocalRaftStackPageLeaving provides false,
                    LocalRaftStackRootCover provides cover,
                ) {
                    RaftProvideStackPageHostImeInsets(active = top, diagPage = root.args.pageName) {
                        RaftStackPageActivity(
                            maxLifecycle = maxLifecycle,
                            active = top && settled,
                            toastAvoidActive = top,
                            shown = (top && settled) || coveredInPush || coveredByOverlay,
                        ) { pageContent(root) }
                    }
                }
            }
        }
    }
}

/**
 * Whether the root page (the app shell) is drawn under a push that is still sliding in over it: it
 * was the settled top page when the push started, the push has not settled yet, and the scenes still
 * draw it. False once the push settles (the pushed page becomes the settled top page), when the push
 * is undone mid slide (the root page is on top again), and for a predictive back preview from a page
 * over it (that page, not the root, is the settled top page).
 */
internal fun raftStackRootCoveredInPush(top: Boolean, settled: Boolean, rootShown: Boolean): Boolean =
    !top && settled && rootShown

/**
 * The root page's lifecycle cap. A push covering it keeps the lifecycle it had (RESUMED: on
 * Android a page is visible from RESUMED, see raftPagerHostLifecycleVisible) until the push
 * settles, as an Activity is stopped only once the one opened over it is shown. Dropping it on the
 * push's first frame sent the whole shell `viewDidDisappear` and rebuilt it in the middle of the
 * slide (#proj-mobile:#603). A push undone mid slide therefore returns to the shell with no
 * CREATED / STARTED dip.
 */
internal fun raftStackRootMaxLifecycle(top: Boolean, settled: Boolean, coveredInPush: Boolean): Lifecycle.State =
    when {
        top && settled -> Lifecycle.State.RESUMED
        coveredInPush -> Lifecycle.State.RESUMED
        top -> Lifecycle.State.STARTED
        else -> Lifecycle.State.CREATED
    }

/**
 * The root page's view of the pushes over it, for work the root page starts as it pushes a page and
 * that must not change what it draws during the slide ([awaitPushSettled]). Provided to the root
 * page of the phone page stack only; null on every other host and page.
 */
@Stable
internal class RaftStackRootCover(
    private val stack: RaftPageStack,
    private val motion: RaftMobileStackMotion,
) {
    /** True while a push still slides in over the root page (see [raftStackRootCoveredInPush]). */
    val coveredInPush: Boolean
        get() {
            val root = stack.pages.firstOrNull() ?: return false
            return raftStackRootCoveredInPush(
                top = stack.pages.lastOrNull() === root,
                settled = motion.settledTop == root.contentKey,
                rootShown = motion.rootShown,
            )
        }

    /** True while the root page is the stack's top page (nothing is pushed over it, or no more). */
    val rootOnTop: Boolean
        get() {
            val root = stack.pages.firstOrNull() ?: return false
            return stack.pages.lastOrNull() === root
        }

    /**
     * Suspends until the push the root page just asked for has settled over it, or was undone mid
     * slide (back, or a pop to the root: [RaftStackRootPushOutcome.Undone]); returns
     * [RaftStackRootPushOutcome.NotStarted] when no push covers the root page within
     * [startWithinMillis] (the open was refused, or replaced the top page), and
     * [RaftStackRootPushOutcome.TimedOut] after [settleWithinMillis] once it started.
     */
    suspend fun awaitPushSettled(
        startWithinMillis: Long = RaftStackRootCoverStartMillis,
        settleWithinMillis: Long = RaftMobileStackSettleFallbackMillis,
    ): RaftStackRootPushOutcome {
        withTimeoutOrNull(startWithinMillis) { snapshotFlow { coveredInPush }.first { it } }
            // Nothing over the root page: the push went nowhere, or was taken back before its first frame.
            ?: return if (rootOnTop) RaftStackRootPushOutcome.Undone else RaftStackRootPushOutcome.NotStarted
        val ended = withTimeoutOrNull(settleWithinMillis) { snapshotFlow { coveredInPush }.first { !it } }
        return when {
            // The root page is on top again: the push was taken back before it settled.
            rootOnTop -> RaftStackRootPushOutcome.Undone
            ended == null -> RaftStackRootPushOutcome.TimedOut
            else -> RaftStackRootPushOutcome.Settled
        }
    }
}

/** How a push over the root page ended ([RaftStackRootCover.awaitPushSettled]). */
internal enum class RaftStackRootPushOutcome {
    /** The pushed page is the settled top page; the root page is covered. */
    Settled,

    /**
     * The root page is on top again before the push settled: back mid slide, a pop to the root, or
     * the push never reached the stack. Nothing is open over the shell.
     */
    Undone,

    /** No push started covering the root page in time, yet a page is over it (it replaced the top page). */
    NotStarted,

    /** The push started but did not settle in time. */
    TimedOut,
}

/** The root page's [RaftStackRootCover]; null outside the root page of the phone page stack. */
internal val LocalRaftStackRootCover = staticCompositionLocalOf<RaftStackRootCover?> { null }

/** Where a page of the phone page stack (not the root page) stands relative to the pushes over it. */
internal enum class RaftStackPageCoverState {
    /** The page is the stack's top page. */
    OnTop,

    /** A page pushed over it is still sliding in (its scene has not settled). */
    CoveredInPush,

    /** The pages over it have settled. */
    Covered,

    /** The page is no longer on the stack. */
    Gone,
}

/**
 * A stack page's view of the pushes over it ([RaftStackRootCover] for any page but the root), for
 * work a page starts as it pushes another one and that must not change what it draws during the
 * slide (#proj-mobile:#269: the reply parent's inline unread badge). Provided to every non-root page
 * of the phone page stack; null on every other host.
 */
@Stable
internal class RaftStackPageCover(
    private val stack: RaftPageStack,
    private val motion: RaftMobileStackMotion,
    private val page: RaftStackPage,
) {
    /** Snapshot-read: where [page] stands now. */
    val state: RaftStackPageCoverState
        get() {
            val pages = stack.pages
            val index = pages.indexOfFirst { it === page }
            return when {
                index < 0 -> RaftStackPageCoverState.Gone
                index == pages.lastIndex -> RaftStackPageCoverState.OnTop
                motion.settledTop == pages.last().contentKey -> RaftStackPageCoverState.Covered
                else -> RaftStackPageCoverState.CoveredInPush
            }
        }

    /**
     * Suspends until the push this page just asked for has settled over it
     * ([RaftStackRootPushOutcome.Settled]), was undone mid slide or took the page with it
     * ([RaftStackRootPushOutcome.Undone]); [RaftStackRootPushOutcome.NotStarted] when nothing covers
     * the page within [startWithinMillis] (the open was refused, or went elsewhere), and
     * [RaftStackRootPushOutcome.TimedOut] after [settleWithinMillis] once it started.
     */
    suspend fun awaitPushSettled(
        startWithinMillis: Long = RaftStackRootCoverStartMillis,
        settleWithinMillis: Long = RaftMobileStackSettleFallbackMillis,
    ): RaftStackRootPushOutcome {
        val started =
            withTimeoutOrNull(startWithinMillis) { snapshotFlow { state }.first { it != RaftStackPageCoverState.OnTop } }
                ?: return RaftStackRootPushOutcome.NotStarted
        val ended =
            if (started == RaftStackPageCoverState.CoveredInPush) {
                withTimeoutOrNull(settleWithinMillis) {
                    snapshotFlow { state }.first { it != RaftStackPageCoverState.CoveredInPush }
                } ?: return RaftStackRootPushOutcome.TimedOut
            } else {
                started
            }
        return if (ended == RaftStackPageCoverState.Covered) RaftStackRootPushOutcome.Settled else RaftStackRootPushOutcome.Undone
    }
}

/** The page's [RaftStackPageCover]; null outside the non-root pages of the phone page stack. */
internal val LocalRaftStackPageCover = staticCompositionLocalOf<RaftStackPageCover?> { null }

/** How long a push asked for by the root page may take to start covering it (its first frame). */
private const val RaftStackRootCoverStartMillis = 500L

/** Entry metadata of the root page's slot in the scenes ([RaftMobileStackRootPage] draws the page). */
internal data object RaftMobileStackRootSlotKey : NavMetadataKey<Boolean>

private val RaftMobileStackRootSlot: Map<String, Any> = metadata { put(RaftMobileStackRootSlotKey, true) }

/**
 * NavDisplay's saved UI state per entry (its default decorator), without a state of its own for the
 * root page's empty slot: the root page keeps its state where it is composed.
 */
internal fun <T : Any> raftMobileStackSaveableDecorator(holder: SaveableStateHolder): NavEntryDecorator<T> =
    NavEntryDecorator(
        onPop = { contentKey -> holder.removeState(contentKey) },
        decorate = { entry ->
            if (entry.metadata[RaftMobileStackRootSlotKey] == true) {
                entry.Content()
            } else {
                holder.SaveableStateProvider(entry.contentKey) { entry.Content() }
            }
        },
    )

private const val RaftMobileStackSettleFallbackMillis = 1_000L

/**
 * Whether a stack page's host IME proxy forwards live window IME progress frames.
 *
 * Covered pages stay inactive (`0px`). A newly pushed page that does not auto-focus an input on
 * open also stays at `0px` until its push slide settles so the departing page's keyboard-dismiss
 * animation (`focusManager.clearFocus`) does not resize the incoming page on every slide frame.
 * Pops and auto-focus pages (e.g. Search) connect immediately.
 */
internal fun raftStackPageHostImeActive(
    top: Boolean,
    settled: Boolean,
    pushed: Boolean,
    pageName: String,
): Boolean = top && (settled || !pushed || pageName in RaftStackAutoFocusImeOnPushPages)

/**
 * True while the enclosing stack page is the top page and its motion (the push slide, a pop landing
 * on it) has not settled yet; false once settled, under the top page, and on every host without a
 * mobile page stack (iOS, Compose desktop, the Android stack flag off), so reading it changes nothing
 * there. A page whose content is ready shows it during the slide (#proj-mobile:#171: never "Loading"
 * when there is something to show) and defers only work beyond the screen until this turns false; the
 * chat's message list opens its scroll-ahead window after the slide.
 */
val LocalRaftStackPageInMotion = compositionLocalOf { false }

/**
 * True once the enclosing stack page has left the stack (popped, or replaced by another page) while
 * it is still composed for its exit motion; a covered page is not leaving. False on every host
 * without a mobile page stack. Work that must not outlive the page, such as a programmatic scroll of
 * its message list (Hands 712d8386), stops here instead of waiting for the page's disposal.
 */
val LocalRaftStackPageLeaving = compositionLocalOf { false }

/**
 * A stack page's lifecycle cap and page activity: on top it is resumed at once (its content renders
 * through the slide) and [active] once its motion settled; under the top page stopped and inactive.
 */
@Composable
internal fun RaftStackPageActivity(
    resumed: Boolean,
    active: Boolean = resumed,
    toastAvoidActive: Boolean = active,
    content: @Composable () -> Unit,
) = RaftStackPageActivity(
    maxLifecycle = if (resumed) Lifecycle.State.RESUMED else Lifecycle.State.CREATED,
    active = active,
    toastAvoidActive = toastAvoidActive,
    content = content,
)

/** [RaftStackPageActivity] with its lifecycle cap given. */
@Composable
internal fun RaftStackPageActivity(
    maxLifecycle: Lifecycle.State,
    active: Boolean,
    toastAvoidActive: Boolean = active,
    shown: Boolean = active,
    content: @Composable () -> Unit,
) {
    val owner = rememberLifecycleOwner(maxLifecycle = maxLifecycle)
    CompositionLocalProvider(LocalLifecycleOwner provides owner) {
        RaftProvidePageActive(active = active, toastAvoidActive = toastAvoidActive, shown = shown, content = content)
    }
}

/** A page's entry metadata: its presentation plus the mobile scene's keys ([raftMobileStackMetadata]). */
internal fun raftMobileStackEntryMetadata(page: RaftStackPage): Map<String, Any> =
    raftPagePresentationMetadata(page.args.pageName, page.key.pageData) +
        raftMobileStackMetadata(
            coveredKeepsSize = page.args.pageName in RaftStackCoveredKeepsSizePages,
            opensWithoutMotion = (page.key.pageData[RAFT_OPEN_WITHOUT_ANIMATION] as? JsonPrimitive)?.booleanOrNull == true,
        )
