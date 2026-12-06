package build.raft.designsystem.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ParentDataModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * How far a frameless control's visible content sits inside its edge: a ghost text button's
 * label (raft-ui 0.116.0 `--label-inset`: 12dp, 10dp with a leading icon) or a ghost icon
 * button's icon box (raft-ui `--icon-inset`, `(box - glyph) / 2`). A line that starts with
 * text pulls such a control out by it so what you see lines up with the text, not the
 * control's edge (raft-design alignment.md › a shape beside plain text). Only a layout that
 * asks reads it ([raftLeadInset] on a measurable); [RaftPanelNotice]'s stacked actions do.
 *
 * Set inside the caller's modifier, so a parent's own parent data (`Modifier.weight`) wins.
 */
internal fun Modifier.raftLeadInset(inset: Dp): Modifier = this then RaftLeadInsetElement(inset)

/** The inset a child declared with [raftLeadInset], 0 when it declared none (a TextLink). */
internal val Measurable.raftLeadInset: Dp
    get() = (parentData as? RaftLeadInsetNode)?.inset ?: 0.dp

private data class RaftLeadInsetElement(val inset: Dp) : ModifierNodeElement<RaftLeadInsetNode>() {
    override fun create() = RaftLeadInsetNode(inset)

    override fun update(node: RaftLeadInsetNode) {
        node.inset = inset
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "raftLeadInset"
        value = inset
    }
}

private class RaftLeadInsetNode(var inset: Dp) : Modifier.Node(), ParentDataModifierNode {
    override fun Density.modifyParentData(parentData: Any?): Any = this@RaftLeadInsetNode
}
