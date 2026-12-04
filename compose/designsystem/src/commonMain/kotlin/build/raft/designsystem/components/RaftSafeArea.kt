package build.raft.designsystem.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The window's horizontal safe area on PHYSICAL edges: the sensor housing of an iPhone in
 * landscape, a side status bar, a host tab bar laid out along a side. Zero unless the app's page
 * host provides it (Android, previews and screenshot tests get zero).
 *
 * Apple's rule: backgrounds run edge to edge, content gets out of the way. A full-width bar or
 * row keeps its background (header frame, selection wash, composer surface) and its edge lines (a
 * toolbar's bottom line) on the full width and pads only its content with
 * [raftSafeAreaHorizontalPadding].
 */
@Immutable
data class RaftSafeAreaInsets(val left: Dp = 0.dp, val right: Dp = 0.dp) {
    val isZero: Boolean get() = left <= 0.dp && right <= 0.dp

    companion object {
        val Zero = RaftSafeAreaInsets()
    }
}

/** See [RaftSafeAreaInsets]. Provided by the page host (shared `RaftPageHorizontalSafeAreaShell`). */
val LocalRaftSafeAreaInsets = compositionLocalOf { RaftSafeAreaInsets.Zero }

/**
 * Pads the horizontal safe area ([LocalRaftSafeAreaInsets]) on the given [sides], minus what an
 * enclosing layout has already padded or consumed, and consumes it for the content: it works like
 * `windowInsetsPadding`, so a row inside a header, a list inside an inset card or an embedded page
 * inside a padded pane does not pad it twice. Put it after the background and before the
 * component's own content padding. A no-op where the safe area is zero.
 */
fun Modifier.raftSafeAreaHorizontalPadding(sides: WindowInsetsSides = WindowInsetsSides.Horizontal): Modifier =
    this then RaftSafeAreaElement(sides, pad = true)

/**
 * Marks the safe area on [sides] as handled without padding: for a container that is away from
 * that edge anyway (the inner side of a split pane, a centred card), so its rows do not pad.
 */
fun Modifier.raftConsumeSafeAreaHorizontal(sides: WindowInsetsSides = WindowInsetsSides.Horizontal): Modifier =
    this then RaftSafeAreaElement(sides, pad = false)

/**
 * [raftSafeAreaHorizontalPadding] ([pad]) and [raftConsumeSafeAreaHorizontal] as a Modifier.Node
 * (#proj-mobile:#547). The node keeps ONE insets object for its life and delegates foundation's
 * own `windowInsetsPadding` / `consumeWindowInsets` node over it, so a new safe area only
 * re-measures and foundation's update() never runs (see RaftStableWindowInsets.kt; Hands crash
 * 8da5d67f), as the composed version's remembered object did.
 */
private data class RaftSafeAreaElement(
    val sides: WindowInsetsSides,
    val pad: Boolean,
) : ModifierNodeElement<RaftSafeAreaNode>() {
    override fun create() = RaftSafeAreaNode(sides, pad).also { RaftModifierCounters.created(RaftModifierCounters.Component.SafeArea) }

    override fun update(node: RaftSafeAreaNode) {
        RaftModifierCounters.updated(RaftModifierCounters.Component.SafeArea)
        node.update(sides, pad)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = if (pad) "raftSafeAreaHorizontalPadding" else "raftConsumeSafeAreaHorizontal"
        properties["sides"] = sides
    }
}

private class RaftSafeAreaNode(
    private var sides: WindowInsetsSides,
    private var pad: Boolean,
) : DelegatingNode(), CompositionLocalConsumerModifierNode, ObserverModifierNode {
    // Foundation's insets nodes are layout and traversable nodes, never locals or observers, so
    // this node may be those without hiding them.
    private val insets = RaftStateWindowInsets(RaftSafeAreaInsets.Zero.asWindowInsets().only(sides))
    private var inner: DelegatableNode = delegate(insetsNode())

    private fun insetsNode(): DelegatableNode {
        val modifier = if (pad) Modifier.windowInsetsPadding(insets) else Modifier.consumeWindowInsets(insets)
        @Suppress("UNCHECKED_CAST")
        val element = checkNotNull(modifier as? ModifierNodeElement<Modifier.Node>) { "expected one element, got $modifier" }
        return element.create()
    }

    fun update(sides: WindowInsetsSides, pad: Boolean) {
        if (pad != this.pad) {
            this.pad = pad
            undelegate(inner)
            inner = delegate(insetsNode())
        }
        if (sides != this.sides) {
            this.sides = sides
            if (isAttached) readSafeArea()
        }
    }

    override fun onAttach() = readSafeArea()

    override fun onObservedReadsChanged() = readSafeArea()

    private fun readSafeArea() {
        var safeArea = RaftSafeAreaInsets.Zero
        observeReads { safeArea = currentValueOf(LocalRaftSafeAreaInsets) }
        insets.current = safeArea.asWindowInsets().only(sides)
    }
}

private fun RaftSafeAreaInsets.asWindowInsets(): WindowInsets =
    WindowInsets(left = left.coerceAtLeast(0.dp), right = right.coerceAtLeast(0.dp))
