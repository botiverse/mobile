package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftBulkPlan
import build.raft.app.data.SettingsComputerControlState
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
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

    @Test
    fun bulkModelReviewNoticesRenderNewSessionLineForOneManyAndZero() =
        runRobolectricComposeUiTest {
            val previousLocale = StringDesc.localeType
            try {
                StringDesc.localeType = AppLocale.English.stringDescLocaleType
                var plan by mutableStateOf(
                    RaftBulkPlan(rows = emptyList(), applyCount = 1, restartCount = 0, runningChangeCount = 0, newSessionCount = 1)
                )
                setContent {
                    RaftDesignSystemTheme {
                        RaftBulkModelReviewNotices(plan)
                    }
                }
                waitForIdle()
                onNodeWithTag("bulk-model-new-session-line").assertIsDisplayed()
                onNodeWithText("1 agent starts a new session. It won't remember the conversation in progress. Its memory and files are kept.")
                    .assertIsDisplayed()

                plan = RaftBulkPlan(rows = emptyList(), applyCount = 2, restartCount = 0, runningChangeCount = 0, newSessionCount = 2)
                waitForIdle()
                onNodeWithText("2 agents start new sessions. They won't remember the conversations in progress. Their memory and files are kept.")
                    .assertIsDisplayed()

                plan = RaftBulkPlan(rows = emptyList(), applyCount = 1, restartCount = 0, runningChangeCount = 1, newSessionCount = 0)
                waitForIdle()
                assertEquals(0, onAllNodesWithTag("bulk-model-new-session-line").fetchSemanticsNodes().size)
            } finally {
                StringDesc.localeType = previousLocale
            }
        }

    @Test
    fun bulkModelReviewNoticesRenderRussianPluralForms() =
        runRobolectricComposeUiTest {
            val previousLocale = StringDesc.localeType
            try {
                // Russian CLDR one/few/many plural forms from files/plurals/ru.json (slock #19873).
                StringDesc.localeType = AppLocale.Russian.stringDescLocaleType
                var plan by mutableStateOf(
                    RaftBulkPlan(rows = emptyList(), applyCount = 1, restartCount = 0, runningChangeCount = 0, newSessionCount = 1)
                )
                setContent {
                    RaftDesignSystemTheme {
                        RaftBulkModelReviewNotices(plan)
                    }
                }
                waitForIdle()
                onNodeWithText("1 агент начнёт новый сеанс и не будет помнить текущий разговор. Его память и файлы сохранятся.")
                    .assertIsDisplayed()

                plan = RaftBulkPlan(rows = emptyList(), applyCount = 21, restartCount = 0, runningChangeCount = 0, newSessionCount = 21)
                waitForIdle()
                onNodeWithText("21 агент начнёт новый сеанс и не будет помнить текущий разговор. Его память и файлы сохранятся.")
                    .assertIsDisplayed()

                plan = RaftBulkPlan(rows = emptyList(), applyCount = 2, restartCount = 0, runningChangeCount = 0, newSessionCount = 2)
                waitForIdle()
                onNodeWithText("2 агента начнут новые сеансы и не будут помнить текущие разговоры. Их память и файлы сохранятся.")
                    .assertIsDisplayed()

                plan = RaftBulkPlan(rows = emptyList(), applyCount = 5, restartCount = 0, runningChangeCount = 0, newSessionCount = 5)
                waitForIdle()
                onNodeWithText("5 агентов начнут новые сеансы и не будут помнить текущие разговоры. Их память и файлы сохранятся.")
                    .assertIsDisplayed()
            } finally {
                StringDesc.localeType = previousLocale
            }
        }
}
