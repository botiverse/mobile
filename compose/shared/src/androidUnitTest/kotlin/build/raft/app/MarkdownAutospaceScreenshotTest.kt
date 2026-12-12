package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftAppTextAutospace
import build.raft.app.components.RaftAppTextAutospaceChinese
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.designsystem.text.LocalRaftTextAutospace
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #proj-mobile:#625: CJK/Latin auto spacing, before and after. The same title (RaftText) and
 * message (markdown: inline code, a link, Japanese and Korean) drawn with auto spacing off and on.
 * On, a 1/8 em gap shows where Chinese, kana or Hangul meets a Latin letter or a digit; none beside
 * punctuation or a typed space, and none inside the inline code. CJK goldens: record them on CI
 * (AGENTS.md "Screenshot tests"); verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkdownAutospaceScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h420dp-xxhdpi")
    fun mixedTextWithoutAutospace() =
        RaftRobolectricScreenshot.capture("markdown.autospace.off", RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            MixedMessage(autospace = false)
        }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h420dp-xxhdpi")
    fun mixedTextWithAutospace() =
        RaftRobolectricScreenshot.capture("markdown.autospace.on", RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            MixedMessage(autospace = true)
        }

    /**
     * A Chinese UI: as Chrome under the web's `lang="zh-CN"`, narrow punctuation (`,` `!` `:`)
     * beside an ideograph gets the gap too (UTR #59 "Conditional"); full-width punctuation none.
     */
    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h420dp-xxhdpi")
    fun mixedTextWithAutospaceInAChineseUi() =
        RaftRobolectricScreenshot.capture("markdown.autospace.on.zh", RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            MixedMessage(autospace = true, chinese = true)
        }

    @Composable
    private fun MixedMessage(autospace: Boolean, chinese: Boolean = false) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
        val spacing =
            when {
                !autospace -> null
                chinese -> RaftAppTextAutospaceChinese
                else -> RaftAppTextAutospace
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalRaftTextAutospace provides spacing) {
                    Column(
                        Modifier.fillMaxSize().background(RaftColor.Canvas).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RaftText(Title, style = RaftTheme.typography.headline)
                        RaftMarkdownBody(
                            body = if (chinese) Body + ChineseUiLine else Body,
                            modifier = Modifier.fillMaxWidth(),
                            isTagValid = { true },
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val Title = "Raft 1.40版本：iOS和Android"
        const val Body =
            "用AI修了3个bug，iOS和Android都发布了1.40版本。\n\n" +
                "运行`npm test`再看[文档](https://raft.build)里的Raft说明。\n\n" +
                "かなとEnglishの間、한글과Latin 사이, 中文 English（已有空格）。"
        const val ChineseUiLine = "\n\n完成率100%!见附件:好,下周发。全角，不加。"
    }
}
