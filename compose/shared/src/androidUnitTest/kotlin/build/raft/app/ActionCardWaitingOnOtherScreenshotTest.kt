package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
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
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.thread.RaftActionCardFrameState
import build.raft.app.thread.RaftActionCardView
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A card addressed to someone else, as another member of the channel sees it (its buttons are
 * not theirs, so they are gone), at a 390dp phone width in English and Chinese: a short title and
 * name, then the staging case (#proj-raft-ui:7bc161cb, qa52-c's Notion request) with a long title
 * and a long name. Design B (artin, 2026-11-30, #proj-raft-ui:#337): the header's status is the
 * short "Waiting", so the title keeps its width; "Waiting on {name} to answer" (the name bold) is the card's last row,
 * where the buttons would be, with the whole name. The words around the name wrap whole (web
 * `keep-all`, slock #17680, #proj-raft-ui:#339): "回答" moves to the next line together, and a name
 * with no spaces at all still wraps inside the card. CJK goldens are recorded by CI
 * ([RaftRobolectricScreenshot]).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActionCardWaitingOnOtherScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h1100dp-xxhdpi")
    fun waitingOnOtherEnglish() = capture("thread.action-card.waiting-on-other", locale = "en")

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h1100dp-xxhdpi")
    fun waitingOnOtherChinese() = capture("thread.action-card.waiting-on-other.zh", locale = "zh-cn")

    private fun capture(name: String, locale: String) {
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    Column(
                        Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        WaitingCard(SHORT_CARD, "Martin", locale)
                        WaitingCard(LONG_CARD, "AppFather card test", locale)
                        WaitingCard(LONG_CARD, "Maximilian Alexander Hohenzollern-Wittelsbach", locale)
                        WaitingCard(LONG_CARD, "Maximilian_Alexander_Hohenzollern_Wittelsbach_von_Bayern", locale)
                    }
                }
            }
        }
    }
}

@Composable
private fun WaitingCard(json: String, name: String, locale: String) {
    val card = remember(json) { ActionCardSpecFixtures.cardFromJson(json) }
    RaftActionCardView(
        card = card,
        state = RaftActionCardFrameState(waitingOnName = name, onOpenWaitingOn = {}),
        entityName = { _, _ -> null },
        onAction = {},
        displayLocale = locale,
    )
}

private fun waitingCardJson(titleEn: String, titleZh: String, account: String): String = """
{"catalog":"action-card.v1","icon":"key",
 "title":{"key":"actionCard.text.raw","text":{"en":"$titleEn","zh-cn":"$titleZh"}},
 "spec":{"root":"root","elements":{
  "root":{"type":"Stack","props":{"direction":"column"},"children":["app","account"]},
  "app":{"type":"Field","props":{"label":{"key":"actionCard.field.app","text":{"en":"App","zh-cn":"应用"}},"value":"Notion"}},
  "account":{"type":"Field","props":{"label":{"key":"actionCard.field.account","text":{"en":"Account","zh-cn":"账号"}},"value":"$account"}}
 }}}
"""

private val SHORT_CARD = waitingCardJson("Use Martin's Notion account", "使用 Martin 的 Notion 账号", "Martin's Notion")

private val LONG_CARD =
    waitingCardJson(
        "qa52-c wants to use WA member's Notion account for the integration review",
        "qa52-c 想用 WA member 的 Notion 账号做季度集成评审",
        "WA member's Notion",
    )
