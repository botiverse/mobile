package build.raft.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import java.awt.GraphicsEnvironment

/**
 * The desktop app: a mouse or trackpad. A headless JVM (the designsystem's desktopTest sets
 * `java.awt.headless`) has no pointer, so tests keep 44dp controls unless they pin one.
 */
actual fun raftPlatformInitialPointerInput(): RaftPointerInput =
    if (GraphicsEnvironment.isHeadless()) RaftPointerInput.Touch else RaftPointerInput.Fine

/** A desktop window always has a size before it composes; no guess. */
internal actual fun raftPlatformUnmeasuredWindowWidth(): Dp? = null

/** Desktop does not apply the phone head rule. */
@Composable
@ReadOnlyComposable
internal actual fun raftPlatformScreenSize(): DpSize? = null
