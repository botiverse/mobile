package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftMessageDeliveryWarning
import build.raft.app.data.RaftMessageDeliveryWarningReason
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #wg-mobile-sync:#585 (slock #19639): web MessageInput's DM delivery-warning banner above the
 * composer (`agent_stopped`, `agent_stuck_on_tool`, and `outputUnreported`). Real composer; the ×
 * emits [ThreadComposerDismissDeliveryWarningsEvent].
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xhdpi")
class ThreadComposerDeliveryWarningsUiTest {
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
    fun dmComposerShowsStoppedWarningAndItsXDismissesIt() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val events = mutableListOf<String>()
            val stopped = RaftMessageDeliveryWarning(targetId = "a1", reason = RaftMessageDeliveryWarningReason.AgentStopped)
            setContent {
                var warnings by remember { mutableStateOf(listOf(stopped)) }
                Composer(ThreadComposerSurface(kind = RaftThreadSurfaceKind.DirectMessage, channelId = "dm1"), warnings) { event ->
                    events += event
                    if (event == ThreadComposerDismissDeliveryWarningsEvent) warnings = emptyList()
                }
            }

            onNodeWithText(STOPPED_COPY, useUnmergedTree = true).assertExists()
            onNodeWithContentDescription(DISMISS_LABEL, useUnmergedTree = true).performClick()
            waitForIdle()

            assertEquals(listOf(ThreadComposerDismissDeliveryWarningsEvent), events)
            onNodeWithText(STOPPED_COPY, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun dmComposerShowsStuckAndBusyOnToolCopyBasedOnOutputUnreported() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val stuck = RaftMessageDeliveryWarning(targetId = "a1", reason = RaftMessageDeliveryWarningReason.AgentStuckOnTool)
            val busy =
                RaftMessageDeliveryWarning(
                    targetId = "a1",
                    reason = RaftMessageDeliveryWarningReason.AgentStuckOnTool,
                    outputUnreported = true,
                )
            var currentWarnings by mutableStateOf(listOf(stuck))
            setContent {
                Composer(ThreadComposerSurface(kind = RaftThreadSurfaceKind.DirectMessage, channelId = "dm1"), currentWarnings) {}
            }

            onNodeWithText(STUCK_COPY, useUnmergedTree = true).assertExists()
            currentWarnings = listOf(busy)
            waitForIdle()
            onNodeWithText(BUSY_COPY, useUnmergedTree = true).assertExists()
            onNodeWithText(STUCK_COPY, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun channelAndReplyThreadComposersNeverShowDmDeliveryWarning() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val stopped = RaftMessageDeliveryWarning(targetId = "a1", reason = RaftMessageDeliveryWarningReason.AgentStopped)
            var surfaceKind by mutableStateOf(RaftThreadSurfaceKind.Channel)
            setContent {
                Composer(ThreadComposerSurface(kind = surfaceKind, channelId = "c1"), listOf(stopped)) {}
            }

            onNodeWithText(STOPPED_COPY, useUnmergedTree = true).assertDoesNotExist()
            surfaceKind = RaftThreadSurfaceKind.ReplyThread
            waitForIdle()
            onNodeWithText(STOPPED_COPY, useUnmergedTree = true).assertDoesNotExist()
        }

    @androidx.compose.runtime.Composable
    private fun Composer(
        surface: ThreadComposerSurface,
        warnings: List<RaftMessageDeliveryWarning>,
        onEvent: (String) -> Unit,
    ) {
        RaftTheme(appearance = RaftAppearance.Light) {
            val portal = remember { ThreadComposerSuggestionPortalState() }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                CompositionLocalProvider(LocalThreadComposerSuggestionPortal provides portal) {
                    ThreadComposerContent(
                        surface = surface,
                        state = ThreadComposerUiState(instanceId = "delivery-warnings", deliveryWarnings = warnings),
                        onEvent = { event, _, _, _ -> onEvent(event) },
                        onKeyboardHeightChange = {},
                        contentPaddingTop = 0.dp,
                        contentPaddingBottom = 0.dp,
                        attachmentPreviewEnabled = true,
                    )
                }
            }
            ThreadComposerSuggestionPortalHost(portal)
        }
    }

    private companion object {
        const val STOPPED_COPY = "Message sent, but this agent is stopped and was not notified."
        const val STUCK_COPY =
            "Message sent, but this agent is stuck on a command with no output. It will see the message once the command ends or the agent is restarted."
        const val BUSY_COPY =
            "Message sent, but this agent has been running one tool for a while. It will see the message once the tool finishes or its current turn is stopped."
        const val DISMISS_LABEL = "Dismiss delivery warning"
    }
}
