package build.raft.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import java.util.WeakHashMap

/**
 * Android landscape lock (#proj-workspace:#512): `SENSOR_LANDSCAPE` (either landscape side, as the
 * video fullscreen uses for a wide video), and on unlock the Activity's own `requestedOrientation`
 * from before the lock (unspecified for the app: the user's auto-rotate setting decides). The
 * Activity handles orientation config changes itself (manifest `configChanges`), so the rotation
 * re-lays out Compose without recreating the host or dropping the open page.
 */
@Composable
internal actual fun rememberRaftLandscapeLockApplier(): RaftLandscapeLockApplier {
    val context = LocalContext.current
    return remember(context) {
        RaftLandscapeLockApplier { landscape ->
            val activity = context.raftOrientationActivity() ?: return@RaftLandscapeLockApplier
            raftAndroidApplyLandscapeLock(activity, landscape)
        }
    }
}

/** The orientation each locked Activity had before its lock, restored on unlock. */
private val raftAndroidOrientationBeforeLock = WeakHashMap<Activity, Int>()

internal fun raftAndroidApplyLandscapeLock(activity: Activity, landscape: Boolean) {
    if (landscape) {
        if (!raftAndroidOrientationBeforeLock.containsKey(activity)) {
            raftAndroidOrientationBeforeLock[activity] = activity.requestedOrientation
        }
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    } else {
        val before = raftAndroidOrientationBeforeLock.remove(activity) ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity.requestedOrientation = raftAndroidOrientationAfterUnlock(before)
    }
}

/** Never restore a landscape lock as "the app's default" (a stale value saved mid-lock). */
internal fun raftAndroidOrientationAfterUnlock(before: Int): Int =
    if (before == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else before

private tailrec fun Context.raftOrientationActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.raftOrientationActivity()
        else -> null
    }
