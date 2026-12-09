package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.SharedSettingsUpdateCheckSnapshot
import build.raft.app.data.SharedSettingsUpdateTransactionState
import build.raft.app.settings.AppUpdateSummary
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * artin 2026-12-09: the Android update page read "1.37.1 → -" while the Hands delta patch prepared,
 * because the check skips the network offer then. The page names the target the update transaction
 * recorded.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h640dp-mdpi")
class AppUpdateSummaryTargetUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun preparingUpdateShowsTheTransactionTargetVersion() =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    AppUpdateSummary(
                        snapshot =
                            SharedSettingsUpdateCheckSnapshot(
                                supported = true,
                                updateAvailable = true,
                                transactionState = SharedSettingsUpdateTransactionState.Patching,
                                transactionTargetVersionCode = 13_800_001L,
                                transactionTargetVersionLabel = "1.38.0",
                                currentVersionLabel = "1.37.1",
                                currentVersionCode = 13_701_002L,
                                // As the Android bridge sends it with no offer: the latest is the target.
                                latestVersionCode = 13_800_001L,
                                statusLabel = "Preparing",
                                actionLabel = "Preparing",
                            ),
                        loading = false,
                        actionRunning = false,
                        errorMessage = null,
                        onRetry = {},
                        onSkipVersion = {},
                        onAction = {},
                    )
                }
            }

            onNode(hasText("1.37.1 → 1.38.0")).assertExists()
            onNode(hasText("1.37.1 → -")).assertDoesNotExist()
        }
}
