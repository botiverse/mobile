package build.raft.app

import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The app-update line on the phone (#proj-mobile:#735): under the head of Home, Activity and Settings,
 * and not on a channel, with the same update available. A 390dp phone without its status bar strip.
 * Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h640dp-xhdpi")
class RaftAppUpdateNoticeTabsScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test fun home() = capture("app-update.notice.home", UpdateNoticePage.Home)

    @Test fun activity() = capture("app-update.notice.activity", UpdateNoticePage.Activity)

    @Test fun activityDark() = capture("app-update.notice.activity.dark", UpdateNoticePage.Activity, RaftAppAppearance.Dark)

    @Test fun settings() = capture("app-update.notice.settings", UpdateNoticePage.Settings)

    @Test fun channelHasNone() = capture("app-update.notice.channel-none", UpdateNoticePage.Chat)

    private fun capture(name: String, page: UpdateNoticePage, appearance: RaftAppAppearance = RaftAppAppearance.Light) {
        val coordinator = updateNoticeCoordinator()
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            UpdateNoticeShell(page, coordinator)
        }
    }
}
