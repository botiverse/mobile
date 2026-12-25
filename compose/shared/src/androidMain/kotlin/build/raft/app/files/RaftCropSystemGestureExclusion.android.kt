package build.raft.app

import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.ui.Modifier

internal actual fun Modifier.raftCropSystemGestureExclusion(enabled: Boolean): Modifier =
    if (enabled) this.systemGestureExclusion() else this
