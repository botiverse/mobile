package build.raft.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.UIKit.UIScreen

/** A touch screen until a mouse or trackpad is used ([raftTrackPointerInput]). */
actual fun raftPlatformInitialPointerInput(): RaftPointerInput = RaftPointerInput.Touch

/** The screen's width in points (orientation aware), which Compose on iOS lays out 1:1 as dp. */
@OptIn(ExperimentalForeignApi::class)
internal actual fun raftPlatformUnmeasuredWindowWidth(): Dp? =
    UIScreen.mainScreen.bounds.useContents { size.width }.takeIf { it > 0.0 }?.dp

/**
 * The screen's size in points (orientation aware, 1:1 with dp on iOS). Reads
 * [LocalWindowInfo.current]'s `containerSize` so orientation changes trigger recomposition.
 */
@Composable
@ReadOnlyComposable
@OptIn(ExperimentalForeignApi::class)
internal actual fun raftPlatformScreenSize(): DpSize? {
    LocalWindowInfo.current.containerSize
    return UIScreen.mainScreen.bounds.useContents {
        if (size.width > 0.0 && size.height > 0.0) DpSize(size.width.dp, size.height.dp) else null
    }
}
