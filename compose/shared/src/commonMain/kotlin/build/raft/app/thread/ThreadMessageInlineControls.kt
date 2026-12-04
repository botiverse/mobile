package build.raft.app.thread

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The one rule for taps inside a message row (#proj-mobile #498): a tap opens the thread only
 * where the row has nothing of its own to tap.
 *
 * Every control inside a row (translation toggle, task chip, reactions, the replies badge, cards,
 * attachments, the "show more" toggle…) marks itself with [threadMessageInlineControl]. The row's
 * tap ([threadMessageLongPressActions]) asks [hitAt] where its finger came down before it opens the
 * thread:
 * - on a control: the control's, never the thread. A dead-on tap on its clickable never reaches
 *   the row (the clickable consumes it); one that does (on the control's padding, or a control
 *   that does not consume) runs the control's plain action (`onNearTap`);
 * - just outside a control smaller than a fingertip ([ThreadMessageInlineControlMinTouchTarget]),
 *   within its touch slop (at most [ThreadMessageInlineControlMaxSlop]; [threadMessageInlineControlDistance]):
 *   a near miss. A 16dp link like "Show translation" is smaller than a fingertip; a finger landing
 *   a few dp under it used to open the thread (Artea's recording, 1.32). The row hands the tap to
 *   the nearest such control (its `onNearTap`), or swallows it when that control has no plain
 *   action (a chip whose menu needs its own anchor).
 *
 * Links, mentions and code blocks inside the message text are spans, not layout nodes; their
 * callbacks claim the gesture with [ThreadMessageTapMovementGate.rejectChildAction] instead.
 * Only taps are decided here: long press, double tap elsewhere in the row and the row's
 * accessibility actions are unchanged.
 */
internal class ThreadMessageInlineControls {
    internal var rowCoordinates: LayoutCoordinates? = null

    private class Entry(
        val role: String,
        val coordinates: LayoutCoordinates,
        val onNearTap: (() -> Unit)?,
    )

    private val entries = mutableMapOf<Any, Entry>()

    fun register(key: Any, role: String, coordinates: LayoutCoordinates, onNearTap: (() -> Unit)?) {
        entries[key] = Entry(role, coordinates, onNearTap)
    }

    fun unregister(key: Any) {
        entries.remove(key)
    }

    /** The control at [rowOffset] (row-local px), or the nearest one whose touch slop covers it. */
    fun hitAt(rowOffset: Offset, minTouchTarget: Size, maxSlop: Float): ThreadMessageInlineControlHit? {
        val row = rowCoordinates?.takeIf { it.isAttached } ?: return null
        var near: Entry? = null
        var nearDistance = Float.MAX_VALUE
        for (entry in entries.values) {
            val child = entry.coordinates
            if (!child.isAttached) continue
            val width = child.size.width.toFloat()
            val height = child.size.height.toFloat()
            if (width <= 0f || height <= 0f) continue
            val local = child.localPositionOf(row, rowOffset)
            val distance =
                threadMessageInlineControlDistance(local, Size(width, height), minTouchTarget, maxSlop) ?: continue
            if (distance == 0f) {
                return ThreadMessageInlineControlHit(role = entry.role, direct = true, onNearTap = entry.onNearTap)
            }
            if (distance < nearDistance) {
                near = entry
                nearDistance = distance
            }
        }
        return near?.let { ThreadMessageInlineControlHit(role = it.role, direct = false, onNearTap = it.onNearTap) }
    }
}

internal data class ThreadMessageInlineControlHit(
    val role: String,
    /** The finger came down on the control itself (else in its minimum touch target around it). */
    val direct: Boolean,
    val onNearTap: (() -> Unit)?,
)

/**
 * How far [local] (control-local px) lies outside a control of [size]: 0 inside it, the distance
 * to its edge when it lies in the control's touch slop, null beyond. A control smaller than
 * [minTouchTarget] on either axis gets what it lacks (half on each side) as slop all around, at
 * most [maxSlop] ([ThreadMessageInlineControlMaxSlop]): a 16dp-tall link gets 8dp above, below
 * and beside it, so a finger landing just under or before it still reaches it, while the body
 * text a line away still opens the thread. A control at least that big on both axes (a card)
 * has none.
 */
internal fun threadMessageInlineControlDistance(local: Offset, size: Size, minTouchTarget: Size, maxSlop: Float): Float? {
    val dx = max(0f, max(-local.x, local.x - size.width))
    val dy = max(0f, max(-local.y, local.y - size.height))
    if (dx == 0f && dy == 0f) return 0f
    val slop =
        min(maxSlop, max(0f, max(minTouchTarget.width - size.width, minTouchTarget.height - size.height) / 2f))
    if (dx > slop || dy > slop) return null
    return sqrt(dx * dx + dy * dy)
}

/** The most a near miss may lie outside a small inline control and still be its tap. */
internal val ThreadMessageInlineControlMaxSlop = 8.dp

/**
 * A fingertip (Material / Android's 48dp). Fixed rather than read from the platform's
 * ViewConfiguration: Compose's own touch-target expansion did not catch Artea's tap on the device,
 * and this rule must not depend on it.
 */
internal val ThreadMessageInlineControlMinTouchTarget = DpSize(48.dp, 48.dp)

internal val LocalThreadMessageInlineControls =
    staticCompositionLocalOf<ThreadMessageInlineControls?> { null }

/**
 * Marks a control inside a message row (see [ThreadMessageInlineControls]): a tap on it, or a near
 * miss within its minimum touch target, never opens the thread. [onNearTap] is the control's plain
 * action, run for a near miss; leave it null where the control's action needs its own anchor.
 * Outside a message row it does nothing.
 */
internal fun Modifier.threadMessageInlineControl(role: String, onNearTap: (() -> Unit)? = null): Modifier =
    this then ThreadMessageInlineControlElement(role = role, onNearTap = onNearTap)

private data class ThreadMessageInlineControlElement(
    val role: String,
    val onNearTap: (() -> Unit)?,
) : ModifierNodeElement<ThreadMessageInlineControlNode>() {
    override fun create(): ThreadMessageInlineControlNode =
        ThreadMessageInlineControlNode(role = role, onNearTap = onNearTap)

    override fun update(node: ThreadMessageInlineControlNode) {
        node.update(role = role, onNearTap = onNearTap)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "threadMessageInlineControl"
        properties["role"] = role
    }
}

private class ThreadMessageInlineControlNode(
    var role: String,
    var onNearTap: (() -> Unit)?,
) : Modifier.Node(), CompositionLocalConsumerModifierNode, GlobalPositionAwareModifierNode {
    private var registeredControls: ThreadMessageInlineControls? = null
    private var lastCoordinates: LayoutCoordinates? = null
    private val forwardNearTap: () -> Unit = { onNearTap?.invoke() }

    private fun currentForward(): (() -> Unit)? = if (onNearTap != null) forwardNearTap else null

    fun update(role: String, onNearTap: (() -> Unit)?) {
        val roleChanged = this.role != role
        val presenceChanged = (this.onNearTap != null) != (onNearTap != null)
        this.role = role
        this.onNearTap = onNearTap
        if (isAttached) {
            val controls = currentValueOf(LocalThreadMessageInlineControls)
            val controlsChanged = registeredControls !== controls
            if (controlsChanged || roleChanged || presenceChanged) {
                lastCoordinates?.takeIf { it.isAttached }?.let { registerWithControls(controls, it) }
                    ?: if (controlsChanged) {
                        registeredControls?.unregister(this)
                        registeredControls = controls
                    } else {
                        Unit
                    }
            }
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        lastCoordinates = coordinates
        registerWithControls(currentValueOf(LocalThreadMessageInlineControls), coordinates)
    }

    override fun onDetach() {
        registeredControls?.unregister(this)
        registeredControls = null
        lastCoordinates = null
    }

    private fun registerWithControls(controls: ThreadMessageInlineControls?, coordinates: LayoutCoordinates) {
        if (registeredControls !== controls) {
            registeredControls?.unregister(this)
            registeredControls = controls
        }
        controls?.register(this, role, coordinates, currentForward())
    }
}

/**
 * [content] as one inline control of a message row ([threadMessageInlineControl]), at its own
 * size. [enabled] false (the control has no action here) leaves the row's tap alone over it.
 */
@Composable
internal fun ThreadMessageInlineControl(
    role: String,
    onNearTap: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(modifier = if (enabled) Modifier.threadMessageInlineControl(role, onNearTap) else Modifier) { content() }
}
