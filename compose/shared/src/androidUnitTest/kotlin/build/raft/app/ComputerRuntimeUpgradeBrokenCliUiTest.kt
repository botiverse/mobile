package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftComputersApi
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.RuntimeAuthAvailability
import build.raft.app.data.RuntimeAuthRuntime
import build.raft.app.data.RuntimeAuthStatus
import build.raft.app.data.RuntimeAuthUnavailableReason
import build.raft.app.data.RuntimeAuthView
import build.raft.app.data.RuntimeOperationErrorCode
import build.raft.app.data.RuntimeUpdateCheck
import build.raft.app.data.RuntimeUpgradeResult
import build.raft.app.data.SharedComputersOwner
import build.raft.app.data.SharedRuntimeAccountUsageStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI tests for `#wg-mobile-sync:#425` (`botiverse/slock` `#18017` & `#18028`):
 * - Upgradeable card vs capability-gated non-upgradeable card
 * - Broken-CLI reinstall guidance on the Computer runtime card (with Upgrade hidden and install
 *   command shown even if status is still `version_unsupported` during the async rescan window)
 * - Retryable failure when `offered` flips false keeps outcome visible without a clickable Upgrade
 * - Chips-level broken-upgrade persistence ([ComputerRuntimeBrokenUpgradeOutcomes]) after rescan
 *   removes the broken runtime chip, clearing once the runtime is reinstalled
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1200dp")
class ComputerRuntimeUpgradeBrokenCliUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun cardShowsNormalUpgradeableNonUpgradeableBrokenReinstallAndDroppedOfferStates() = runRobolectricComposeUiTest {
        val checkedAtMillis = Instant.parse("2026-11-18T10:00:00.000Z").toEpochMilliseconds()
        val baseView =
            RuntimeAuthView(
                canAct = true,
                availability = RuntimeAuthAvailability.Ok,
                status = mapOf(RuntimeAuthRuntime.Claude to RuntimeAuthStatus.LoggedIn()),
                runtimes = listOf(RuntimeAuthRuntime.Claude),
                upgradableRuntimes = listOf(RuntimeAuthRuntime.Claude),
            )
        var upgradeClicks = 0
        var cardState by mutableStateOf(
            ComputerRuntimeAuthCardState(
                raftRuntimeId = "claude",
                runtime = RuntimeAuthRuntime.Claude,
                view = baseView,
                upgrade = ComputerRuntimeUpgradeOffer(ComputerRuntimeUpgradeState.Idle, onUpgrade = { upgradeClicks += 1 }, offered = true),
                update = RuntimeUpdateCheck.Ok("1.5.10", "1.5.11", updateAvailable = true, checkedAtMillis = checkedAtMillis),
            )
        )

        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftComputersTheme {
                    Column(Modifier.fillMaxWidth()) {
                        ComputerRuntimeAuthOnlyCard(
                            runtimeName = "Claude Code",
                            runtimeVersion = "1.5.10",
                            auth = cardState,
                            onClose = null,
                            onSignIn = {},
                            onSignOut = {},
                            onSignOutProvider = {},
                        )
                    }
                }
            }
        }

        // 1. Normal upgradeable state: shows update check + clickable Upgrade link.
        waitForIdle()
        onNodeWithTag(COMPUTER_RUNTIME_UPDATE_CHECK_TAG).assertIsDisplayed()
        onNodeWithTag(COMPUTER_RUNTIME_UPGRADE_TAG).assertIsDisplayed().performClick()
        assertEquals(1, upgradeClicks)

        // 2. Non-upgradeable state (older Computer lacking broken-check capability, #18028): bare version, no Upgrade.
        cardState =
            ComputerRuntimeAuthCardState(
                raftRuntimeId = "claude",
                runtime = RuntimeAuthRuntime.Claude,
                view = baseView.copy(upgradableRuntimes = null),
                upgrade = null,
                update = null,
            )
        waitForIdle()
        onNodeWithText("1.5.10").assertIsDisplayed()
        onAllNodesWithTag(COMPUTER_RUNTIME_UPGRADE_TAG).assertCountEquals(0)
        onAllNodesWithTag(COMPUTER_RUNTIME_OPERATION_OUTCOME_TAG).assertCountEquals(0)

        // 3. Broken outcome during stale async window (still VersionUnsupported + offered=true):
        // shows reinstall guidance, hides Upgrade link, and exposes copyable install command instead of too-old-only text.
        cardState =
            ComputerRuntimeAuthCardState(
                raftRuntimeId = "claude",
                runtime = RuntimeAuthRuntime.Claude,
                view = baseView.copy(status = mapOf(RuntimeAuthRuntime.Claude to RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.VersionUnsupported))),
                upgrade = ComputerRuntimeUpgradeOffer(ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Broken(null)), onUpgrade = {}, offered = true),
                update = null,
            )
        waitForIdle()
        onNodeWithTag(COMPUTER_RUNTIME_OPERATION_OUTCOME_TAG).assertIsDisplayed()
        onNodeWithText("Claude Code's updater failed and Claude Code can no longer run. Reinstall Claude Code on this Computer.").assertIsDisplayed()
        onAllNodesWithTag(COMPUTER_RUNTIME_UPGRADE_TAG).assertCountEquals(0)
        onNodeWithTag(COMPUTER_RUNTIME_AUTH_INSTALL_LINE_TAG).assertIsDisplayed()
        onNodeWithText("This runtime's command-line tool is too old to sign in from here.").assertDoesNotExist()

        // 4. Retryable failure (error/internal) once offered flips false: outcome stays visible without Upgrade link.
        cardState =
            ComputerRuntimeAuthCardState(
                raftRuntimeId = "claude",
                runtime = RuntimeAuthRuntime.Claude,
                view = baseView.copy(upgradableRuntimes = emptyList()),
                upgrade =
                    ComputerRuntimeUpgradeOffer(
                        state = ComputerRuntimeUpgradeState.Done(RuntimeUpgradeResult.Error(RuntimeOperationErrorCode.Internal)),
                        onUpgrade = {},
                        offered = false,
                    ),
                update = null,
            )
        waitForIdle()
        onNodeWithTag(COMPUTER_RUNTIME_OPERATION_OUTCOME_TAG).assertIsDisplayed()
        onNodeWithText("Couldn't upgrade Claude Code. Try again.").assertIsDisplayed()
        onAllNodesWithTag(COMPUTER_RUNTIME_UPGRADE_TAG).assertCountEquals(0)
    }

    @Test
    fun chipsLevelBrokenUpgradeOutcomePersistsAfterRescanRemovesRuntimeAndClearsOnReinstall() = runRobolectricComposeUiTest {
        val owner = SharedComputersOwner(environmentId = "https://raft.example", accountId = "user-1", sessionGeneration = "gen-1")
        val api =
            object : RaftComputersApi {
                override suspend fun runtimeOperation(
                    serverId: ServerId,
                    machineId: String,
                    runtime: String,
                    operation: String,
                    body: String,
                ): HomeNetworkResponse = HomeNetworkResponse(code = 200, bodyText = """{"result":{"kind":"broken","exitCode":null}}""")

                override suspend fun machines(serverId: ServerId): HomeNetworkResponse = error("unexpected")
                override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unexpected")
                override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unexpected")
                override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unexpected")
                override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unexpected")
                override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unexpected")
                override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = error("unexpected")
                override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse = error("unexpected")
            }
        val store = SharedRuntimeAccountUsageStore(client = RaftComputersApiClient(api), currentIdentity = { owner })
        runBlocking {
            store.upgradeRuntime(owner, serverId = "s1", machineId = "m1", runtime = RuntimeAuthRuntime.Claude)
        }
        val access =
            MembersRuntimeAccountUsageAccess(
                store = store,
                owner = owner,
                serverId = "s1",
            )
        var detectedRuntimes by mutableStateOf(listOf("codex"))

        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftComputersTheme {
                    Column(Modifier.fillMaxWidth()) {
                        ComputerRuntimeBrokenUpgradeOutcomes(
                            access = access,
                            machineId = "m1",
                            detectedRuntimeIds = detectedRuntimes,
                        )
                    }
                }
            }
        }

        // Rescan removed "claude" from detected runtimes -> chips-level reinstall warning stays visible.
        waitForIdle()
        onNodeWithTag(COMPUTER_RUNTIME_OPERATION_OUTCOME_TAG).assertIsDisplayed()
        onNodeWithText("Claude Code's updater failed and Claude Code can no longer run. Reinstall Claude Code on this Computer.").assertIsDisplayed()

        // Once Claude Code is reinstalled and reappears in detected runtimes, the chips-level warning clears.
        detectedRuntimes = listOf("claude", "codex")
        waitForIdle()
        onAllNodesWithTag(COMPUTER_RUNTIME_OPERATION_OUTCOME_TAG).assertCountEquals(0)
    }
}
