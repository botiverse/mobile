package build.raft.designsystem.theme

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A touch screen until a mouse or trackpad is used ([raftTrackPointerInput]). */
actual fun raftPlatformInitialPointerInput(): RaftPointerInput = RaftPointerInput.Touch

/** The configuration's screen width ([android.content.res.Configuration.screenWidthDp]). */
internal actual fun raftPlatformUnmeasuredWindowWidth(): Dp? =
    Resources.getSystem().configuration.screenWidthDp.takeIf { it > 0 }?.dp

/**
 * The physical display height in dp (orientation aware, immune to status/navigation bars and IME).
 * Reads [LocalConfiguration] so orientation changes trigger recomposition.
 */
@Composable
@ReadOnlyComposable
internal actual fun raftPlatformScreenHeight(): Dp? {
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val density = LocalDensity.current.density
    if (density > 0f) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val heightPx = wm.maximumWindowMetrics.bounds.height()
                if (heightPx > 0) return (heightPx / density).dp
            } else {
                @Suppress("DEPRECATION")
                val realMetrics = DisplayMetrics().also { wm.defaultDisplay?.getRealMetrics(it) }
                if (realMetrics.heightPixels > 0) return (realMetrics.heightPixels / density).dp
            }
        }
        val metrics = context.resources.displayMetrics
        if (metrics.heightPixels > 0) return (metrics.heightPixels / density).dp
    }
    return configuration.screenHeightDp.takeIf { it > 0 }?.dp
}
