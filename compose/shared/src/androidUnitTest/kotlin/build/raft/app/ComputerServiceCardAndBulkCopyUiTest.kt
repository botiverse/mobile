package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.SettingsComputerControlState
import build.raft.app.data.SettingsComputerSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI parity tests for `botiverse/slock#18659` (`#wg-mobile-sync:#496`):
 * - An up-to-date Computer service card shows Restart without a disabled "Up to date" button.
 * - Bulk Restart / reset dialog renders the updated pluralised restart description.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h1400dp")
class ComputerServiceCardAndBulkCopyUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun upToDateServiceCardOmitsDisabledUpToDateButton() =
        runRobolectricComposeUiTest {
            val computer =
                SettingsComputerSnapshot(
                    id = "machine-1",
                    name = "Studio",
                    daemonVersion = "",
                    computerVersion = "1.53.0",
                    isComputer = true,
                    online = true,
                    latestComputerVersion = "1.53.0",
                    remoteUpgradeSupported = true,
                )
            val upgrade = raftComputerUpgradeModel(computer, SettingsComputerControlState(), nowMillis = 1_761_008_400_000L)
            assertEquals(RaftComputerCardState.UpToDate, upgrade.card)
            val context =
                RaftComputerControlsContext(
                    computer = computer,
                    upgrade = upgrade,
                    restart = null,
                    canManage = true,
                    commandContext = null,
                    onRestart = {},
                    onUpgrade = {},
                    onCopy = {},
                    onOpenInstallGuide = {},
                )
            setContent {
                RaftDesignSystemTheme {
                    RaftComputerServiceCard(context)
                }
            }
            waitForIdle()
            onNodeWithText("Restart").assertIsDisplayed()
            assertEquals(0, onAllNodesWithText("Up to date", ignoreCase = true).fetchSemanticsNodes().size)
        }

    @Test
    fun bulkResetDialogUsesUpdatedRestartDescriptionCopy() =
        runRobolectricComposeUiTest {
            val bulkState =
                RaftComputerAgentsBulkState().apply {
                    resetOptionsOpen = true
                    resetAction = RaftComputerBulkAction.Restart
                }
            setContent {
                RaftDesignSystemTheme {
                    RaftComputerBulkResetDialog(state = bulkState, count = 2, onConfirm = {})
                }
            }
            waitForIdle()
            onNodeWithText("They pick up where they left off.").assertIsDisplayed()
            assertEquals(
                0,
                onAllNodesWithText("Runtime sessions and workspace files are preserved.", substring = true).fetchSemanticsNodes().size,
            )
        }
}
