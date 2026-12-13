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
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.parseActionCardSpec
import build.raft.app.data.stripActionCardSpec
import build.raft.app.thread.RaftActionCardFrameState
import build.raft.app.thread.RaftActionCardView
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlinx.serialization.json.Json
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * An `agent:create_external` card as slock builds it from schemaVersion 15 (slock#19025, the
 * vector's create_external_agent_execute_and_edit with the server's zh-cn copy): who runs it and
 * gets its login and where the login is stored above the buttons, primary Create agent (the card's
 * execute), secondary "Edit or sign in myself" (open create_external_agent, the App's native
 * dialog), no seat line, no Close. Stripped with the App's capabilities, in en and zh-cn.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ActionCardCreateExternalAgentScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test fun oneTapEnglish() = capture("thread.action-card.create-external-agent.v15") { OneTapCard("en") }

    @Test fun oneTapChinese() = capture("thread.action-card.create-external-agent.v15.zh") { OneTapCard("zh-cn") }

    private fun capture(name: String, content: @Composable () -> Unit) {
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    Column(
                        Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) { content() }
                }
            }
        }
    }
}

@Composable
private fun OneTapCard(locale: String) {
    val card =
        remember {
            val read = checkNotNull(parseActionCardSpec(Json.parseToJsonElement(CREATE_EXTERNAL_AGENT_V15)))
            checkNotNull(stripActionCardSpec(read, RAFT_APP_ACTION_CARD_CAPABILITIES))
        }
    RaftActionCardView(
        card = card,
        state = RaftActionCardFrameState(),
        entityName = { _, _ -> null },
        onAction = {},
        displayLocale = locale,
    )
}

private const val PROPOSER = """{"kind":"agent","id":"5d2c7a1e-3b4f-4c6d-8e9f-a0b1c2d3e4f5","fallback":"Tenny"}"""

/** slock#19025 `agentCreateExternal` (proposer-run), copy from its actionCardMessages.ts in en and zh-cn. */
private val CREATE_EXTERNAL_AGENT_V15 =
    """
    {"catalog":"action-card.v1","icon":"bot",
     "title":{"key":"actionCard.title.createExternalAgent","text":{"en":"Create external agent {name}","zh-cn":"创建外部 Agent {name}"},"params":{"name":"tenny-card-test"}},
     "spec":{"root":"root","elements":{
       "root":{"type":"Stack","props":{},"children":["consent","actions"]},
       "consent":{"type":"Stack","props":{},"children":["runBy","loginStoredOn"]},
       "runBy":{"type":"Field","props":{"label":{"key":"actionCard.field.runBy","text":{"en":"Run by","zh-cn":"运行方"}},
         "value":{"key":"actionCard.createExternalAgent.runByProposer","text":{"en":"{agent} will run and control this agent and will get its login","zh-cn":"{agent} 将运行并控制这个 Agent，会拿到它的登录"},"params":{"agent":$PROPOSER}}}},
       "loginStoredOn":{"type":"Text","props":{"text":{"key":"actionCard.createExternalAgent.loginStoredOn","text":{"en":"Its login will be stored on the machine where {agent} runs","zh-cn":"它的登录会保存在运行 {agent} 的机器上"},"params":{"agent":$PROPOSER}},"tone":"muted"}},
       "actions":{"type":"Stack","props":{"direction":"row","wrap":true,"role":"actions"},"children":["createExternalAgent","editExternalAgent"]},
       "createExternalAgent":{"type":"Button","props":{"label":{"key":"actionCard.verb.createAgent","text":{"en":"Create agent","zh-cn":"创建 Agent"}},"emphasis":"primary","action":{"kind":"execute"}}},
       "editExternalAgent":{"type":"Button","props":{"label":{"key":"actionCard.createExternalAgent.editOrSignIn","text":{"en":"Edit or sign in myself","zh-cn":"修改或由我登录"}},"emphasis":"secondary","action":{"kind":"open","intent":"create_external_agent"}}}
     }}}
    """.trimIndent()
