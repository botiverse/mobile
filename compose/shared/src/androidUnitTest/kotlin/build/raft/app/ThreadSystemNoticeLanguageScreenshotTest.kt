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
import build.raft.app.thread.LocalThreadTaskTitlesByNumber
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadSystemMessageRow
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * System lines in the reader's language (#proj-mobile:#644, botiverse/slock #19078), English and
 * Chinese: a completed and a failed legacy migration starter notice (one sentence, then the
 * support ref under its label), then a task claim, a claim from someone, a release, and an
 * unassign. CJK goldens are recorded by CI ([RaftRobolectricScreenshot]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThreadSystemNoticeLanguageScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h900dp-xxhdpi")
    fun english() = capture("thread.system-notice-language")

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h900dp-xxhdpi")
    fun chinese() = capture("thread.system-notice-language.zh")

    private fun capture(name: String) {
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = null),
                LocalThreadTaskTitlesByNumber provides mapOf(51 to "Ship it"),
            ) {
                RaftDesignSystemTheme {
                    ThreadTaskHandoffFixtures.WithTime {
                        Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
                            val lines = SystemNoticeLanguageFixtures.all
                            lines.forEach { ThreadSystemMessageRow(message = it, timestampValue = it.timestampLabel, timeline = lines) }
                        }
                    }
                }
            }
        }
    }
}
