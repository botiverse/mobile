package build.raft.app.cmp

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import build.raft.designsystem.components.subscribeRaftDirectInteractionsOrNull
import build.raft.designsystem.tokens.RaftRadius
import kotlinx.coroutines.launch

/**
 * The app-wide default press feedback for a bare `clickable`: the raft-ui `fill-pressed` wash
 * (8% ink) over the pressed element while a finger is down. Without a provided
 * `LocalIndication`, Compose Multiplatform falls back to its debug indication, a 30% black
 * rectangle, which is what bare clickables showed after the switch from Kuikly. Components
 * with a designed press state (stickers, buttons, rows) pass `indication = null` and draw
 * their own overlay.
 *
 * An indication sees the element's size, not its outline, so the wash is a rounded rect at
 * `radius-sticker` (4dp), Raft's smallest surface radius: it matches an avatar's face (the bare
 * clickables that use it are avatars, `// raw-click:`) and stays inside any larger radius's
 * straight edges, and its corners never stick out as a hard square. It does not follow a
 * circle or a larger radius: a round or rounded element clips itself before its `clickable`
 * (`Modifier.clip(shape)`, which clips this wash too), or uses `Modifier.raftClickable(shape = …)`
 * or `RaftIconButton(shape = RaftIconButtonShape.Circle)`, whose press follows the shape.
 */
class RaftPressIndication(private val wash: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        RaftPressIndicationNode(interactionSource, wash)

    override fun equals(other: Any?): Boolean = other is RaftPressIndication && other.wash == wash

    override fun hashCode(): Int = wash.hashCode()
}

private class RaftPressIndicationNode(
    private val interactionSource: InteractionSource,
    private val wash: Color,
) : Modifier.Node(), DrawModifierNode {
    private val presses = mutableSetOf<PressInteraction.Press>()
    private var unsubscribeDirect: (() -> Unit)? = null

    override fun onAttach() {
        val onInteraction: (Interaction) -> Unit = { interaction ->
            val changed =
                when (interaction) {
                    is PressInteraction.Press -> presses.add(interaction)
                    is PressInteraction.Release -> presses.remove(interaction.press)
                    is PressInteraction.Cancel -> presses.remove(interaction.press)
                    else -> false
                }
            if (changed) invalidateDraw()
        }
        val directUnsubscribe = interactionSource.subscribeRaftDirectInteractionsOrNull(onInteraction)
        if (directUnsubscribe != null) {
            unsubscribeDirect = directUnsubscribe
        } else {
            coroutineScope.launch {
                interactionSource.interactions.collect { interaction ->
                    onInteraction(interaction)
                }
            }
        }
    }

    override fun onDetach() {
        unsubscribeDirect?.invoke()
        unsubscribeDirect = null
        presses.clear()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (presses.isNotEmpty() && wash.alpha > 0f) {
            val radius = RaftRadius.Sticker.toPx().coerceAtMost(size.minDimension / 2f)
            drawRoundRect(wash, cornerRadius = CornerRadius(radius))
        }
    }
}
