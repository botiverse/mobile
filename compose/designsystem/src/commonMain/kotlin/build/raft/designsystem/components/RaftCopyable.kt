package build.raft.designsystem.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.AnnotatedString
import build.raft.designsystem.haptics.RaftHaptics
import build.raft.designsystem.haptics.raftNodeHaptics
import build.raft.designsystem.theme.LocalRaftStrings
import build.raft.designsystem.theme.RaftStrings
import kotlinx.coroutines.launch

/**
 * What a long-press copy ([raftCopyable]) does with the text: put it on the clipboard and
 * tell the person it worked ("Copied"). The design system has no toast host, so an app
 * provides one round its screens through [LocalRaftCopyHandler] (Raft: the host pasteboard
 * plus the host toast). Without one the text goes to Compose's clipboard, unconfirmed.
 */
fun interface RaftCopyHandler {
    fun copy(text: String)
}

/** The enclosing [RaftCopyHandler]; null copies to the Compose clipboard with no confirmation. */
val LocalRaftCopyHandler = staticCompositionLocalOf<RaftCopyHandler?> { null }

/**
 * The enclosing copy action: [LocalRaftCopyHandler], else the Compose clipboard.
 * For a component's own Copy action (menu item, button) that should behave like [raftCopyable].
 */
@Composable
fun rememberRaftCopyAction(): (String) -> Unit {
    val handler = LocalRaftCopyHandler.current

    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    return remember(handler, clipboard) {
        { text -> handler?.copy(text) ?: clipboard.setText(AnnotatedString(text)) }
    }
}

/**
 * Long-press to copy an identifier value (a computer, agent or model name, a handle, an ID):
 * the long press gives the `LongPress` haptic and copies [text] (the raw value, not the label
 * or a status suffix) through [rememberRaftCopyAction]. Screen readers get a "Copy" custom
 * action ([build.raft.designsystem.theme.RaftStrings.copy]).
 *
 * - [onClick]: a value that is also a link (a computer name opening the computer) keeps its
 *   tap and its press ink (the ambient indication, as `clickable`); the long press copies.
 * - No [onClick]: the value stays plain text, with no press look and no click action, so a
 *   fact that can't be changed still doesn't look clickable.
 * - [enabled] false or empty [text]: no copy; [onClick] still taps.
 *
 * Not for message bodies (they have their own long-press menu), buttons or status words.
 */
fun Modifier.raftCopyable(
    text: String?,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    onClick: (() -> Unit)? = null,
): Modifier {
    if (!enabled || text.isNullOrEmpty()) {
        return if (onClick != null) this.clickable(onClickLabel = onClickLabel, onClick = onClick) else this
    }
    return this then RaftCopyableElement(text = text, onClickLabel = onClickLabel, onClick = onClick)
}

/** [raftCopyable] while it copies: a Modifier.Node, equal for the same arguments (#proj-mobile:#547). */
internal data class RaftCopyableElement(
    val text: String,
    val onClickLabel: String?,
    val onClick: (() -> Unit)?,
) : ModifierNodeElement<RaftCopyableNode>() {
    override fun create() = RaftCopyableNode(this).also { RaftModifierCounters.created(RaftModifierCounters.Component.Copyable) }

    override fun update(node: RaftCopyableNode) {
        RaftModifierCounters.updated(RaftModifierCounters.Component.Copyable)
        node.update(this)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "raftCopyable"
        properties["text"] = text
        properties["onClick"] = onClick
    }
}

internal class RaftCopyableNode(private var args: RaftCopyableElement) : DelegatingNode() {
    // Not a semantics, pointer or locals node itself: that would hide its delegates of the
    // same kind from dispatch (combinedClickable is all three). Locals go through [semantics].
    override val shouldAutoInvalidate: Boolean get() = false

    private var haptics: RaftHaptics? = null

    /** The long press: the LongPress haptic, then the copy (the haptic is ours, so it buzzes once). */
    private val longPressCopy: () -> Unit = {
        if (isAttached) {
            val h = haptics ?: semantics.raftNodeHaptics().also { haptics = it }
            h.longPress()
            copy()
        }
    }

    private val semantics = delegate(CopySemanticsNode())
    private var gestureIsClick = args.onClick != null
    private var gestures: Modifier.Node = delegate(gestureNode())

    private fun gestureNode(): Modifier.Node {
        val onClick = args.onClick ?: return longPressNode()
        return clickElement(onClick).create()
    }

    /** The long-press label the click was last built with. */
    private var clickLabel: String? = null

    @OptIn(ExperimentalFoundationApi::class)
    private fun clickElement(onClick: () -> Unit): ModifierNodeElement<Modifier.Node> =
        Modifier.combinedClickable(
            onClickLabel = args.onClickLabel,
            onLongClickLabel = semantics.copyLabel().also { clickLabel = it },
            // The haptic is ours (longPressCopy), so a copy buzzes once either way.
            hapticFeedbackEnabled = false,
            onLongClick = longPressCopy,
            onClick = onClick,
        ).asNodeElement()

    // Consumes nothing until the press turns long, so a tap still reaches a clickable parent (a
    // whole tappable row). Screen readers get the Copy custom action ([CopySemanticsNode]).
    // The factory's type is the interface; its node is a Modifier.Node, which update() needs (a
    // delegate's `node` is the delegating owner, not the delegate).
    private fun longPressNode(): Modifier.Node =
        SuspendingPointerInputModifierNode {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                longPress.consume()
                longPressCopy()
                do {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        } as Modifier.Node

    fun update(args: RaftCopyableElement) {
        this.args = args
        val isClick = args.onClick != null
        if (isClick != gestureIsClick) {
            undelegate(gestures)
            gestureIsClick = isClick
            gestures = delegate(gestureNode())
        } else if (args.onClick != null) {
            clickElement(args.onClick).update(gestures)
        }
    }

    override fun onAttach() = refreshClickLabel()

    override fun onDetach() {
        haptics = null
    }

    /** The click was built before the node could read [LocalRaftStrings]: give it the real "Copy". */
    private fun refreshClickLabel() {
        val onClick = args.onClick ?: return
        if (isAttached) clickElement(onClick).update(gestures)
    }

    private fun copy() {
        semantics.copy(args.text)
    }

    /** "Copy" as a custom action (a long press isn't obvious under TalkBack), and the locals. */
    private inner class CopySemanticsNode : Modifier.Node(), SemanticsModifierNode, CompositionLocalConsumerModifierNode {
        // Before attach (the click is built in the node's constructor) the default string; the
        // outer node's onAttach rebuilds the click with the provided one.
        fun copyLabel(): String = if (isAttached) currentValueOf(LocalRaftStrings).copy else RaftStrings().copy

        /** [rememberRaftCopyAction] from a node: the provided handler, else the Compose clipboard. */
        fun copy(text: String) {
            if (!isAttached) return
            val handler = currentValueOf(LocalRaftCopyHandler)
            if (handler != null) {
                handler.copy(text)
            } else {
                @Suppress("DEPRECATION")
                currentValueOf(LocalClipboardManager).setText(AnnotatedString(text))
            }
        }

        override fun SemanticsPropertyReceiver.applySemantics() {
            val label = copyLabel()
            // LocalRaftStrings is static: a new language re-runs this (the node reads locals) but
            // updates no element, so the click's long-press label follows from here, after this pass.
            if (args.onClick != null && label != clickLabel) coroutineScope.launch { refreshClickLabel() }
            customActions =
                listOf(
                    CustomAccessibilityAction(label) {
                        copy()
                        true
                    },
                )
        }
    }
}
