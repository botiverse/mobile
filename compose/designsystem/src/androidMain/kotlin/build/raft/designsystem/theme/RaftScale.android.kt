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
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

/** A touch screen until a mouse or trackpad is used ([raftTrackPointerInput]). */
actual fun raftPlatformInitialPointerInput(): RaftPointerInput = RaftPointerInput.Touch

/** The configuration's screen width ([android.content.res.Configuration.screenWidthDp]). */
internal actual fun raftPlatformUnmeasuredWindowWidth(): Dp? =
    Resources.getSystem().configuration.screenWidthDp.takeIf { it > 0 }?.dp

/**
 * The physical display size in dp (orientation aware, immune to status/navigation bars and IME).
 * Reads [LocalConfiguration] so orientation changes trigger recomposition. Uses the display's own
 * density (falling back to [LocalDensity]) so local density overrides in tests/subtrees cannot skew
 * the physical screen size, and guards [WindowManager] access for non-visual contexts (LayoutLib).
 */
@Composable
@ReadOnlyComposable
internal actual fun raftPlatformScreenSize(): DpSize? {
    val configuration = LocalConfiguration.current
    val context = LocalContext.current
    val fallbackDensity = LocalDensity.current.density
    val displayMetrics = context.resources.displayMetrics
    val displayDensity = displayMetrics.density.takeIf { it > 0f } ?: fallbackDensity
    if (displayDensity > 0f) {
        val wm = runCatching { context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager }.getOrNull()
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = runCatching { wm.maximumWindowMetrics.bounds }.getOrNull()
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return DpSize((bounds.width() / displayDensity).dp, (bounds.height() / displayDensity).dp)
                }
            } else {
                @Suppress("DEPRECATION")
                val realMetrics =
                    runCatching { DisplayMetrics().also { wm.defaultDisplay?.getRealMetrics(it) } }.getOrNull()
                if (realMetrics != null && realMetrics.widthPixels > 0 && realMetrics.heightPixels > 0) {
                    val realDensity = realMetrics.density.takeIf { it > 0f } ?: displayDensity
                    return DpSize((realMetrics.widthPixels / realDensity).dp, (realMetrics.heightPixels / realDensity).dp)
                }
            }
        }
        if (displayMetrics.widthPixels > 0 && displayMetrics.heightPixels > 0) {
            return DpSize((displayMetrics.widthPixels / displayDensity).dp, (displayMetrics.heightPixels / displayDensity).dp)
        }
    }
    val width = configuration.screenWidthDp
    val height = configuration.screenHeightDp
    return if (width > 0 && height > 0) DpSize(width.dp, height.dp) else null
}
