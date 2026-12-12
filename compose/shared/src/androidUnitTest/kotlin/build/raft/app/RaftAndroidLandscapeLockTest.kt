package build.raft.app

import android.app.Activity
import android.content.pm.ActivityInfo
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** #proj-workspace:#512: Android side of the Artifact viewer's landscape lock and its RaftHost. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaftAndroidLandscapeLockTest {
    @Test
    fun lockIsSensorLandscapeAndUnlockRestoresTheActivitysOwnOrientation() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
        raftAndroidApplyLandscapeLock(activity, landscape = true)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
        // A repeated lock keeps the first saved value.
        raftAndroidApplyLandscapeLock(activity, landscape = true)
        raftAndroidApplyLandscapeLock(activity, landscape = false)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
    }

    @Test
    fun unlockKeepsANonDefaultOrientationTheActivityHadBefore() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
        raftAndroidApplyLandscapeLock(activity, landscape = true)
        raftAndroidApplyLandscapeLock(activity, landscape = false)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT, activity.requestedOrientation)
        // Never restores a landscape lock as the default.
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            raftAndroidOrientationAfterUnlock(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
        )
    }

    @Test
    fun bridgeScriptAdvertisesTheConfiguredCapabilities() {
        val viewer = raftAndroidHostBridgeScript(raftArtifactViewerHostCapabilities(isPhone = true))
        assertTrue("capabilities: ['viewport:orientation','navigation:back-intercept']" in viewer, viewer)
        assertFalse("raft-feedback-v1" in viewer)
        val others = raftAndroidHostBridgeScript(RAFT_HOST_DEFAULT_CAPABILITIES)
        assertTrue("capabilities: ['raft-feedback-v1']" in others, others)
        assertTrue("Object.defineProperty(window, 'RaftHost'" in others)
    }
}
