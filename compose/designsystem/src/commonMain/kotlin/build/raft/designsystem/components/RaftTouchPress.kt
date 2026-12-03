package build.raft.designsystem.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** raft-ui `TOUCH_PRESS_SLOP_PX` (lib/touch-press.ts, the tap's slop): past it a touch is a scroll. */
internal val RaftTouchPressSlop = 10.dp

/**
 * A finger's press from the moment it lands (raft-ui 0.112.1 `useTouchPress`, raft-design #1588):
 * inside a scrolling list or a sheet, `clickable` reports a press only after the tap timeout
 * (about 100ms), so a quick tap showed nothing until the sheet closed. This watches touch and
 * stylus pointers on [PointerEventPass.Initial] without consuming them, so the scroll and the
 * click stay theirs, and calls [onPressedChange]: true on touch-down, false once the finger moves
 * more than [RaftTouchPressSlop] from where it landed (a scroll, a sheet's swipe), lifts or is
 * cancelled. A mouse is left to `clickable`, which presses at once. On a tap the clickable's own
 * press (held at least [RaftPressMinimumMillis]) takes over on the lift, so the fill doesn't blink.
 */
internal fun Modifier.raftTouchPress(enabled: Boolean, onPressedChange: (Boolean) -> Unit): Modifier =
    if (!enabled) {
        this
    } else {
        pointerInput(Unit) {
            val slop = RaftTouchPressSlop.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (down.type == PointerType.Mouse) return@awaitEachGesture
                onPressedChange(true)
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if ((change.position - down.position).getDistance() > slop) break
                    }
                } finally {
                    onPressedChange(false)
                }
            }
        }
    }
