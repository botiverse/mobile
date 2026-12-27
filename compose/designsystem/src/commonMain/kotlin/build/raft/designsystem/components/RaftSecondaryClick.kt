package build.raft.designsystem.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo

/**
 * Whether a pointer press is a context / secondary click (right mouse button, two-finger trackpad
 * click, stylus secondary button). Fingers have no secondary button and keep long-press.
 */
internal fun raftIsSecondaryClickEvent(
    pointerType: PointerType,
    secondaryButtonPressed: Boolean,
    pressStarted: Boolean,
): Boolean = pointerType != PointerType.Touch && secondaryButtonPressed && pressStarted

/**
 * Invokes [onSecondaryClick] when the user right-clicks (secondary mouse/stylus button) on this
 * element, consuming the secondary press and its release so:
 * - nested clickables do not misread the press;
 * - Android does not synthesize `KEYCODE_BACK` from an unconsumed secondary mouse button event;
 * - nested children with their own [raftSecondaryClick] win first on [PointerEventPass.Main].
 *
 * Chain this after `clickable` / `combinedClickable` so it runs ahead of them on the Main pass.
 */
fun Modifier.raftSecondaryClick(
    enabled: Boolean = true,
    onSecondaryClick: () -> Unit,
): Modifier = this.then(RaftSecondaryClickElement(enabled = enabled, onSecondaryClick = onSecondaryClick))

internal data class RaftSecondaryClickElement(
    val enabled: Boolean,
    val onSecondaryClick: () -> Unit,
) : ModifierNodeElement<RaftSecondaryClickNode>() {
    override fun create(): RaftSecondaryClickNode = RaftSecondaryClickNode(enabled, onSecondaryClick)

    override fun update(node: RaftSecondaryClickNode) {
        node.enabled = enabled
        node.onSecondaryClick = onSecondaryClick
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "raftSecondaryClick"
        properties["enabled"] = enabled
        properties["onSecondaryClick"] = onSecondaryClick
    }
}

internal class RaftSecondaryClickNode(
    var enabled: Boolean,
    var onSecondaryClick: () -> Unit,
) : DelegatingNode() {
    override val shouldAutoInvalidate: Boolean get() = false

    @Suppress("unused")
    private val pointerInput =
        delegate(
            SuspendingPointerInputModifierNode {
                awaitEachGesture {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    if (!enabled) return@awaitEachGesture
                    val press = event.changes.firstOrNull() ?: return@awaitEachGesture
                    if (
                        !raftIsSecondaryClickEvent(
                            pointerType = press.type,
                            secondaryButtonPressed = event.buttons.isSecondaryPressed,
                            pressStarted = event.changes.all { it.changedToDown() },
                        )
                    ) {
                        return@awaitEachGesture
                    }
                    event.changes.forEach { it.consume() }
                    onSecondaryClick()
                    while (true) {
                        val next = awaitPointerEvent(PointerEventPass.Main)
                        if (next.changes.any { it.changedToDownIgnoreConsumed() }) break
                        next.changes.forEach { it.consume() }
                        if (next.changes.none { it.pressed }) break
                    }
                }
            },
        )
}
