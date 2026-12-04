package build.raft.designsystem.haptics

import androidx.compose.runtime.Composable
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode

@Composable
actual fun rememberRaftHaptics(): RaftHaptics = RaftNoHaptics

internal actual fun CompositionLocalConsumerModifierNode.raftNodeHaptics(): RaftHaptics = RaftNoHaptics

private object RaftNoHaptics : RaftHaptics {
    override fun longPress() {}

    override fun threshold() {}

    override fun tick() {}

    override fun result(success: Boolean) {}
}

internal actual val raftSwitchTicks: Boolean = false
