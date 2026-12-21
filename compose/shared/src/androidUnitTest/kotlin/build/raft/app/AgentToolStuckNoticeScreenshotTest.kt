package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.AgentToolStuck
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * JVM screenshot of the agent profile's stuck-tool notice (web AgentToolStuckNotice, botiverse/slock
 * #17570, #19639): up to two lines, the warning text first and Stop Current Turn right after it as
 * the status row's chip-height outline button. A long tool name wraps up to two lines and then
 * shortens ("…"); the button keeps its width and never drops to its own line. Verify / record as
 * [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h360dp-xxhdpi")
class AgentToolStuckNoticeScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun stuckLight() =
        RaftRobolectricScreenshot.capture(
            "members.agent-profile.tool-stuck",
            RaftAppAppearance.Light,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            RaftDesignSystemTheme {
                Column(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(RaftTheme.colors.layerCanvas)
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    AgentToolStuckNotice(toolStuck = stuck("bash", queuedMessages = 0), onStopTurn = {})
                    AgentToolStuckNotice(toolStuck = stuck("bash", queuedMessages = 3), onStopTurn = {})
                    AgentToolStuckNotice(
                        toolStuck = stuck("a_really_long_mcp_server__with_an_even_longer_tool_name", queuedMessages = 2),
                        onStopTurn = {},
                    )
                    AgentToolStuckNotice(toolStuck = stuck("bash", queuedMessages = 1), onStopTurn = null)
                }
            }
        }
}

// Quiet 0 ms at a frame received "in the future": the shown minutes are the 12-minute threshold
// whatever the test machine's clock says.
private fun stuck(toolName: String, queuedMessages: Int) =
    AgentToolStuck(
        toolName = toolName,
        toolDetailKind = "running_command",
        quietSinceMs = 0L,
        thresholdMs = 12 * 60_000L,
        queuedMessages = queuedMessages,
        quietMillisAtFrame = 0L,
        receivedAtMs = Long.MAX_VALUE / 2,
    )
