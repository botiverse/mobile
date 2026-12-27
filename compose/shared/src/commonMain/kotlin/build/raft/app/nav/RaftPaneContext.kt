package build.raft.app.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import build.raft.app.shell.LocalRaftSidePanePage
import build.raft.app.shell.RaftSidePanePage

/**
 * Unified pane-hosting context supplied to every page by its enclosing Navigation 3 stack or
 * wide-screen pane host (#proj-mobile:#774).
 *
 * Pages and shared top-bar components read [LocalRaftPaneContext] rather than branching on ad-hoc
 * `inColumn` booleans or individual split-pane locals.
 */
@Immutable
data class RaftPaneContext(
    val placement: RaftPanePlacement = RaftPanePlacement.FullWindow,
    /** 1-based depth in the hosting pane/stack (`1` = root page in that pane, `> 1` = pushed child). */
    val depth: Int = 1,
    /** True when an outer shell bar already cleared the window's top status-bar safe area. */
    val topBarCleared: Boolean = false,
    /** Pops one page within the current pane/stack; null if the host handles back externally or cannot pop. */
    val onNavigateBack: (() -> Unit)? = null,
    /** Collapses/closes the entire pane (Supporting / DialogLightbox); always null for [RaftPanePlacement.DetailSubStack]. */
    val onClosePane: (() -> Unit)? = null,
) {
    /** True when hosted inside a wide-screen detail or supporting pane rather than full-window/modal. */
    val isEmbeddedInWidePane: Boolean
        get() = placement == RaftPanePlacement.DetailSubStack || placement == RaftPanePlacement.Supporting

    /** Derives deterministic top-bar button visibility and `RaftPaneGridColumnHead.leadButtons`. */
    fun headChrome(hasCollapseButton: Boolean = false): RaftPaneHeadChrome =
        raftPaneHeadChrome(
            placement = placement,
            depth = depth,
            hasCollapseButton = hasCollapseButton,
        )

    /**
     * Resolves the effective leading Back (`‹`) action for a top bar in this pane context:
     * returns `null` when [RaftPaneHeadChrome.showBack] is false (root of Supporting,
     * DetailSubStack, or DialogLightbox); otherwise prefers the page's [pageOnBack] (so in-page
     * sub-steps and keyboard dismissal run first) and falls back to [onNavigateBack].
     */
    fun resolveBackAction(pageOnBack: (() -> Unit)? = null): (() -> Unit)? {
        if (!headChrome().showBack) return null
        return pageOnBack ?: onNavigateBack
    }

    /**
     * Resolves the effective trailing Close (`×`) action for a top bar in this pane context:
     * returns `null` when [RaftPaneHeadChrome.showClose] is false (FullWindow / DetailSubStack —
     * Settings and Computers main detail panes cannot be closed); otherwise prefers [onClosePane]
     * and falls back to [fallbackOnClose].
     */
    fun resolveCloseAction(fallbackOnClose: (() -> Unit)? = null): (() -> Unit)? {
        if (!headChrome().showClose) return null
        return onClosePane ?: fallbackOnClose
    }

    /**
     * Returns a child context with [depth] incremented by 1 (for an in-page sub-step such as
     * Add Member or WebView history back), preserving [placement], [topBarCleared], and [onClosePane].
     */
    fun withPushedDepth(onNavigateBack: (() -> Unit)? = this.onNavigateBack): RaftPaneContext =
        copy(depth = depth.coerceAtLeast(1) + 1, onNavigateBack = onNavigateBack)

    companion object {
        val Default: RaftPaneContext = RaftPaneContext()
    }
}

/**
 * Current pane hosting context; defaults to [RaftPaneContext.Default] ([RaftPanePlacement.FullWindow], `depth = 1`).
 */
val LocalRaftPaneContext = compositionLocalOf { RaftPaneContext.Default }

/**
 * Deterministic top-bar chrome visibility and leading-button count derived from [RaftPaneContext]
 * and an optional column collapse chevron (#proj-mobile:#774 design-system contract).
 *
 * Rules:
 * - [RaftPanePlacement.Supporting]:
 *   - `depth <= 1`: Close (`×`) only; no Back (`‹`).
 *   - `depth > 1`: Back (`‹`) leading + Close (`×`) trailing.
 * - [RaftPanePlacement.DetailSubStack] (Settings / Computers main detail area — cannot be closed):
 *   - `depth <= 1`: neither `‹` nor `×`.
 *   - `depth > 1`: Back (`‹`) leading only; never `×`.
 * - [RaftPanePlacement.FullWindow]: standard leading Back (`‹`); never `×`.
 * - [RaftPanePlacement.DialogLightbox]: Close (`×`) trailing, plus Back (`‹`) leading if `depth > 1`.
 * - [leadButtons]: exact count of leading bar buttons in `RaftPaneGridColumnHead`'s `lead` slot
 *   (`2` whenever both a collapse arrow and Back `‹` are present so narrow-pane head-fit math stays accurate).
 */
@Immutable
data class RaftPaneHeadChrome(
    val showBack: Boolean,
    val showClose: Boolean,
    val leadButtons: Int,
)

/**
 * Computes [RaftPaneHeadChrome] purely from [placement], [depth], and [hasCollapseButton].
 */
fun raftPaneHeadChrome(
    placement: RaftPanePlacement,
    depth: Int,
    hasCollapseButton: Boolean = false,
): RaftPaneHeadChrome {
    val showBack =
        when (placement) {
            RaftPanePlacement.FullWindow -> true
            RaftPanePlacement.DetailSubStack -> depth > 1
            RaftPanePlacement.Supporting -> depth > 1
            RaftPanePlacement.DialogLightbox -> depth > 1
        }
    val showClose =
        when (placement) {
            RaftPanePlacement.FullWindow -> false
            RaftPanePlacement.DetailSubStack -> false
            RaftPanePlacement.Supporting -> true
            RaftPanePlacement.DialogLightbox -> true
        }
    val leadButtons = (if (hasCollapseButton) 1 else 0) + (if (showBack) 1 else 0)
    return RaftPaneHeadChrome(
        showBack = showBack,
        showClose = showClose,
        leadButtons = leadButtons,
    )
}

/**
 * Resolved column-head button specification for `RaftPaneGridColumnHead`, combining
 * [raftPaneHeadChrome] with concrete [onBack] / [onClose] callbacks so [leadButtons] always matches
 * the exact number of rendered leading buttons in the `lead` slot.
 */
@Immutable
data class RaftPaneColumnHeadSpec(
    val showBack: Boolean,
    val showClose: Boolean,
    val leadButtons: Int,
    val onBack: (() -> Unit)?,
    val onClose: (() -> Unit)?,
)

/**
 * Derives a [RaftPaneColumnHeadSpec] from [paneContext], [hasCollapseButton], and optional
 * [pageOnBack] / [fallbackOnClose] callbacks without adding API surface to `RaftPaneGridColumnHead`.
 */
fun raftPaneColumnHeadSpec(
    paneContext: RaftPaneContext,
    hasCollapseButton: Boolean = false,
    pageOnBack: (() -> Unit)? = null,
    fallbackOnClose: (() -> Unit)? = null,
): RaftPaneColumnHeadSpec {
    val chrome = paneContext.headChrome(hasCollapseButton = hasCollapseButton)
    val resolvedBack = paneContext.resolveBackAction(pageOnBack)
    val resolvedClose = paneContext.resolveCloseAction(fallbackOnClose)
    val showBackButton = chrome.showBack && resolvedBack != null
    val showCloseButton = chrome.showClose && resolvedClose != null
    val leadButtons = (if (hasCollapseButton) 1 else 0) + (if (showBackButton) 1 else 0)
    return RaftPaneColumnHeadSpec(
        showBack = showBackButton,
        showClose = showCloseButton,
        leadButtons = leadButtons,
        onBack = resolvedBack.takeIf { showBackButton },
        onClose = resolvedClose.takeIf { showCloseButton },
    )
}

/**
 * Effective [RaftPaneContext] for the current composition: returns [LocalRaftPaneContext] when
 * explicitly provided (any non-[RaftPaneContext.Default] value), and bridges legacy
 * [LocalRaftSidePanePage] providers during the PR 2 -> PR 5 migration so existing wide side panes
 * and tests keep identical behavior without duplicating header logic.
 */
@Composable
@ReadOnlyComposable
internal fun raftEffectivePaneContext(): RaftPaneContext {
    val context = LocalRaftPaneContext.current
    if (context !== RaftPaneContext.Default) return context
    val legacySidePane = LocalRaftSidePanePage.current
    if (legacySidePane != null) {
        return RaftPaneContext(
            placement = RaftPanePlacement.Supporting,
            depth = legacySidePane.depth,
            topBarCleared = false,
            onClosePane = legacySidePane.close,
        )
    }
    return context
}

/**
 * Increments the active pane depth by 1 while [pushed] is true (for an in-page sub-step such as
 * Add Member or WebView history back), updating both [LocalRaftPaneContext] (via
 * [RaftPaneContext.withPushedDepth]) and legacy [LocalRaftSidePanePage] when present so `‹` and
 * `×` stay in sync whether the host provides [LocalRaftPaneContext], legacy [LocalRaftSidePanePage],
 * or both (#proj-mobile:#774 PR 2.5).
 */
@Composable
internal fun ProvideRaftPushedPaneDepth(
    pushed: Boolean,
    onNavigateBack: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val rawContext = LocalRaftPaneContext.current
    val effectiveContext = raftEffectivePaneContext()
    val legacySidePane = LocalRaftSidePanePage.current
    val targetContext =
        remember(pushed, rawContext, effectiveContext, onNavigateBack) {
            if (pushed) {
                effectiveContext.withPushedDepth(onNavigateBack = onNavigateBack ?: effectiveContext.onNavigateBack)
            } else {
                rawContext
            }
        }
    val targetLegacySidePane =
        remember(pushed, legacySidePane) {
            if (pushed && legacySidePane != null) {
                RaftSidePanePage(depth = legacySidePane.depth.coerceAtLeast(1) + 1, close = legacySidePane.close)
            } else {
                legacySidePane
            }
        }
    CompositionLocalProvider(
        LocalRaftPaneContext provides targetContext,
        LocalRaftSidePanePage provides targetLegacySidePane,
        content = content,
    )
}
