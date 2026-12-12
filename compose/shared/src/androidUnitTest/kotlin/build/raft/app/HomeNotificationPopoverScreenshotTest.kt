package build.raft.app

import build.raft.app.components.RaftDesignSystemTheme
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The phone notification center (the Home bell's popover) with its fixture notifications, light
 * and dark: raft-ui 0.24 (#737) NotificationCenterPopup `viewport="mobile"`, the screen's width
 * less 8dp on each side (at most 480dp), 8dp from both screen edges.
 *
 * A 390dp-wide phone, the top 640dp. Goldens: `src/androidUnitTest/screenshots/<name>.png`;
 * record with `:shared:recordRoborazziDebug`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h640dp-xxhdpi")
class HomeNotificationPopoverScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test fun light() = capture("home.notification-popover", RaftAppAppearance.Light)

    @Test fun dark() = capture("home.notification-popover.dark", RaftAppAppearance.Dark)

    /** A pending two-step verification reset: the bell's shield, the reset first, no Dismiss (slock #12295). */
    @Test fun securityAlert() =
        RaftRobolectricScreenshot.capture("home.notification-popover.security", RaftAppAppearance.Light, reportDir = ReportDir, activities = activities) {
            // Cropped 640dp viewport of a standard 390dp phone (not a short phone screen).
            RaftDesignSystemTheme(forceDark = false, shortHead = false) { HomeNotificationCenterSecurityVisualScreen() }
        }

    /**
     * artin's 18 notices (#629), in Chinese as reported: at the top the second row's buttons reach
     * the popover's bottom edge and the list fades out there; scrolled to the end the last row
     * keeps the list's bottom padding over the border.
     */
    @Test @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h640dp-xxhdpi")
    fun many() = captureMany("home.notification-popover.many.zh-CN", scrolledToEnd = false)

    @Test @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h640dp-xxhdpi")
    fun manyScrolledToEnd() = captureMany("home.notification-popover.many-end.zh-CN", scrolledToEnd = true)

    private fun captureMany(name: String, scrolledToEnd: Boolean) =
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = ReportDir, activities = activities) {
            RaftDesignSystemTheme(forceDark = false, shortHead = false) { HomeNotificationCenterManyVisualScreen(scrolledToEnd) }
        }

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = ReportDir, activities = activities) {
            RaftDesignSystemTheme(forceDark = false, shortHead = false) { HomeNotificationCenterVisualScreen() }
        }

    private companion object {
        const val ReportDir = "build/reports/home-screenshots"
    }
}
