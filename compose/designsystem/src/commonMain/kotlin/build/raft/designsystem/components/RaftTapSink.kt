package build.raft.designsystem.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo

/**
 * A tap sink: a tap on this element's own blank space stops here instead of reaching what is
 * under it (a popover's or a sheet's body over the dismiss barrier, a full-screen surface over
 * the shell, a panel over the composer). It is not a control, so it has no click semantics
 * (TalkBack / VoiceOver do not call it a button and do not merge its children into one), no
 * press or hover, and no focus stop.
 *
 * It consumes the first finger's down and, when the gesture stays a tap, its up, as `clickable`
 * does: children see the touch first, so their buttons, rows and fields work as before, and a
 * down they consumed is left alone. Moves are never consumed, so a drag, a scroll or a back swipe
 * that a parent or a child drives goes on; once a move is consumed (by a scroll, a drag) or the
 * finger leaves, the up is not consumed either, so that gesture ends normally rather than
 * cancelled. Other fingers pass through (a parent's pinch).
 *
 * Use it in place of `clickable(onClick = {})` / `detectTapGestures {}` on blank space. A scrim
 * that dismisses on a tap is a different thing (it has an action).
 */
fun Modifier.raftTapSink(): Modifier = this then RaftTapSinkElement

private data object RaftTapSinkElement : ModifierNodeElement<RaftTapSinkNode>() {
    override fun create() = RaftTapSinkNode().also { RaftModifierCounters.created(RaftModifierCounters.Component.TapSink) }

    // Every raftTapSink() is equal, so a recomposition never gets here.
    override fun update(node: RaftTapSinkNode) = RaftModifierCounters.updated(RaftModifierCounters.Component.TapSink)

    override fun InspectorInfo.inspectableProperties() {
        name = "raftTapSink"
    }
}

internal class RaftTapSinkNode : DelegatingNode() {
    init {
        delegate(
            SuspendingPointerInputModifierNode {
                awaitEachGesture {
                    // The same tap as clickable's (detectTapAndPress), with nothing done on it.
                    awaitFirstDown().consume()
                    waitForUpOrCancellation()?.consume()
                }
            },
        )
    }
}
