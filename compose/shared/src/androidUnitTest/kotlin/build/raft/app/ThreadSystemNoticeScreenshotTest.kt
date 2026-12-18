package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadSystemMessageRow
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Generic system notices (botiverse/slock #19029) in the timeline, English and Chinese, light and
 * dark: a completed migration (agent, duration, support ref), a failed one (three lines), a time
 * param, and a notice of another version that shows its stored English text. Rows wrap centered
 * rather than clipping at one line (botiverse/slock #19499). CJK goldens are recorded by CI
 * ([RaftRobolectricScreenshot]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThreadSystemNoticeScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
    fun englishLight() = capture("thread.system-notice", RaftAppAppearance.Light)

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
    fun englishDark() = capture("thread.system-notice.dark", RaftAppAppearance.Dark)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h900dp-xxhdpi")
    fun chineseLight() = capture("thread.system-notice.zh", RaftAppAppearance.Light)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h900dp-xxhdpi")
    fun chineseDark() = capture("thread.system-notice.zh.dark", RaftAppAppearance.Dark)

    private fun capture(name: String, appearance: RaftAppAppearance) {
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = null),
            ) {
                RaftDesignSystemTheme {
                    ThreadTaskHandoffFixtures.WithTime {
                        Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
                            val lines = SystemNoticeFixtures.all
                            lines.forEach { ThreadSystemMessageRow(message = it, timestampValue = it.timestampLabel, timeline = lines) }
                        }
                    }
                }
            }
        }
    }
}
