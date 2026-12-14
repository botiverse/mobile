package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentMigrationActionError
import build.raft.app.data.AgentMigrationErrorCodes
import build.raft.app.data.AppLocale
import build.raft.app.data.ComputerRuntimeRescanResult
import build.raft.app.data.MigrationErrorContext
import build.raft.app.data.MigrationTargetRuntimeDetectionIncomplete
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputerDetailSnapshot
import build.raft.app.data.SettingsComputerRuntimeDetection
import build.raft.app.data.SettingsComputerRuntimeDetectionStatus
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.runtimeform.v2.CODEX_V3_EDIT_JSON
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Loaded
import build.raft.app.data.runtimeform.v2.parseRuntimeFormV2
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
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
import org.robolectric.annotation.Config

/**
 * Runtime rescan (web slock#18922, `#proj-mobile:#626`; copy aligned in slock#18924 / #19061) on screen:
 * - the Computer page: Check again beside "Detected runtimes" for an online Computer the viewer may
 *   rescan; once pressed the detection line takes over ("Detecting runtimes…") until the Computer
 *   answers, then Check again comes back; none offline or without the right;
 * - the agent forms' runtime field (create and Edit runtime config share it): the ↻ for the
 *   Computer's controller or an editMachines viewer, busy while the Computer detects, and the model
 *   list asked again (with refresh) only once detection is complete;
 * - the migration incomplete-detection error banner names Check again / 「重新检查」.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp")
class RuntimeRescanUiTest {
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

    private val fixedTimeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 12, 12),
            nowEpochMillis = 1_797_048_000_000L,
        )

    private fun detection(status: SettingsComputerRuntimeDetectionStatus, at: Long) =
        SettingsComputerRuntimeDetection(status = status, updatedAtMs = at)

    private fun detailSnapshot(online: Boolean, canEdit: Boolean, detection: SettingsComputerRuntimeDetection?) =
        SettingsComputerDetailSnapshot(
            computer =
                SettingsComputerSnapshot(
                    id = "m-1",
                    name = "studio-mac",
                    daemonVersion = "",
                    computerVersion = "1.0.60",
                    isComputer = true,
                    online = online,
                    statusVersion = if (online) 2L else 3L,
                    runtimeDetection = detection,
                    canManage = canEdit,
                ),
            workspaces = emptyList(),
            agents = emptyList(),
            sections = emptyList(),
            canManageMachines = canEdit,
            canEditMachine = canEdit,
            currentUserId = "u1",
        )

    @Composable
    private fun ComputerDetail(snapshot: SettingsComputerDetailSnapshot, onRescan: (suspend () -> ComputerRuntimeRescanResult)?) {
        val model =
            raftComputerDetailModel(
                ScreenLoadState.Content(snapshot),
                machineId = "m-1",
                targetServerId = null,
                currentServerId = "server-1",
            )
        CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftComputersTheme {
                    RaftSettingsComputerDetailContent(
                        model = model,
                        actionState = null,
                        onRetry = {},
                        onIntent = {},
                        onOpenAgent = {},
                        onRescanRuntimes = onRescan,
                    )
                }
            }
        }
    }

    private fun count(tag: String, ui: ComposeUiTest): Int =
        ui.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun computerPageRescanRunsUntilTheComputerAnswersThenComesBack() = runRobolectricComposeUiTest {
        var snapshot by mutableStateOf(detailSnapshot(online = true, canEdit = true, detection = detection(SettingsComputerRuntimeDetectionStatus.Complete, 100L)))
        var rescans = 0
        setContent {
            ComputerDetail(snapshot) {
                rescans += 1
                ComputerRuntimeRescanResult.Accepted
            }
        }
        waitForIdle()
        assertEquals(1, count(COMPUTER_RUNTIME_RESCAN_TAG, this), "Check again beside Detected runtimes")
        onNodeWithTag(COMPUTER_RUNTIME_RESCAN_TAG).assertTextEquals("Check again")
        assertEquals(0, count(COMPUTER_RUNTIME_DETECTION_TAG, this), "no detection line after a complete detection")

        onNodeWithTag(COMPUTER_RUNTIME_RESCAN_TAG, useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(1, rescans, "POST …/runtimes/rescan once")
        assertEquals(0, count(COMPUTER_RUNTIME_RESCAN_TAG, this), "the detection line takes over")
        onNodeWithText("Detecting runtimes… the list below is the last confirmed one.", useUnmergedTree = true).assertExists()

        // The 200 was not the answer; the Computer's detection report is: pending, then complete.
        snapshot = detailSnapshot(online = true, canEdit = true, detection = detection(SettingsComputerRuntimeDetectionStatus.Pending, 200L))
        waitForIdle()
        onNodeWithText("Detecting runtimes… the list below is the last confirmed one.", useUnmergedTree = true).assertExists()
        assertEquals(0, count(COMPUTER_RUNTIME_RESCAN_TAG, this))

        snapshot = detailSnapshot(online = true, canEdit = true, detection = detection(SettingsComputerRuntimeDetectionStatus.Complete, 300L))
        waitForIdle()
        assertEquals(0, count(COMPUTER_RUNTIME_DETECTION_TAG, this))
        assertEquals(1, count(COMPUTER_RUNTIME_RESCAN_TAG, this), "Check again is back once the Computer answered")
    }

    @Test
    fun computerPageRescanThatTheServerRefusesSaysWhyOnTheDetectionLine() = runRobolectricComposeUiTest {
        setContent {
            ComputerDetail(detailSnapshot(online = true, canEdit = true, detection = detection(SettingsComputerRuntimeDetectionStatus.Complete, 100L))) {
                ComputerRuntimeRescanResult.Forbidden
            }
        }
        waitForIdle()
        onNodeWithTag(COMPUTER_RUNTIME_RESCAN_TAG, useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag(COMPUTER_RUNTIME_DETECTION_ERROR_TAG, useUnmergedTree = true).assertExists()
        onNodeWithText("Ask the Computer's creator, or a server owner or admin, to retry.", useUnmergedTree = true).assertExists()
        assertEquals(0, count(COMPUTER_RUNTIME_RESCAN_TAG, this))
        assertEquals(0, count(COMPUTER_RUNTIME_DETECTION_RETRY_TAG, this), "no Retry after a 403")
    }

    @Test
    fun computerPageOffersNoRescanOfflineOrWithoutTheRight() = runRobolectricComposeUiTest {
        var snapshot by mutableStateOf(detailSnapshot(online = false, canEdit = true, detection = detection(SettingsComputerRuntimeDetectionStatus.Complete, 100L)))
        setContent { ComputerDetail(snapshot) { ComputerRuntimeRescanResult.Accepted } }
        waitForIdle()
        assertEquals(0, count(COMPUTER_RUNTIME_RESCAN_TAG, this), "offline")

        snapshot = detailSnapshot(online = true, canEdit = false, detection = detection(SettingsComputerRuntimeDetectionStatus.Complete, 100L))
        waitForIdle()
        assertEquals(0, count(COMPUTER_RUNTIME_RESCAN_TAG, this), "neither its controller nor editMachines")

        snapshot = detailSnapshot(online = true, canEdit = true, detection = null)
        waitForIdle()
        assertEquals(1, count(COMPUTER_RUNTIME_RESCAN_TAG, this), "an older Computer without detection reports still gets Check again")
    }

    // --- The runtime field's ↻ (create and Edit runtime config) ---------------------------------

    private class RefreshRecorder {
        val refreshed = mutableListOf<String>()
        val refresh = RuntimeFormV2SourceRefresh(refreshing = emptySet(), failed = emptySet()) { sourceId -> refreshed += sourceId }
    }

    @Composable
    private fun RuntimeField(
        machine: RuntimeRescanMachine?,
        canEditMachines: Boolean,
        loaded: RuntimeFormV2Loaded?,
        recorder: RefreshRecorder,
        onRequest: suspend (String) -> ComputerRuntimeRescanResult,
    ) {
        RaftDesignSystemTheme {
            val rescan =
                rememberRuntimeFieldRescan(
                    machine = machine,
                    canEditMachines = canEditMachines,
                    request = onRequest,
                    loaded = loaded,
                    sourceRefresh = recorder.refresh,
                )
            RuntimeFormV2RuntimeSection(
                runtime = "codex",
                onRuntimeChange = {},
                machineRuntimeIds = listOf("codex"),
                runtimeAvailabilityError = null,
                enabled = true,
                rescan = rescan,
            ) {}
        }
    }

    @Test
    fun runtimeFieldRescanWaitsForDetectionThenAsksForTheModelsAgain() = runRobolectricComposeUiTest {
        val loaded = RuntimeFormV2Loaded(form = checkNotNull(parseRuntimeFormV2(CODEX_V3_EDIT_JSON)), sources = emptyMap())
        var machine by mutableStateOf(
            RuntimeRescanMachine("m-1", online = true, runtimeDetection = detection(SettingsComputerRuntimeDetectionStatus.Complete, 100L), controller = true)
        )
        val recorder = RefreshRecorder()
        val requests = mutableListOf<String>()
        setContent {
            RuntimeField(machine, canEditMachines = false, loaded = loaded, recorder = recorder) { machineId ->
                requests += machineId
                ComputerRuntimeRescanResult.Accepted
            }
        }
        waitForIdle()
        onNodeWithTag(RUNTIME_FIELD_RESCAN_TAG, useUnmergedTree = true)
            .assertContentDescriptionEquals("Check this computer's runtimes again")
            .assertIsEnabled()
            .performClick()
        waitForIdle()
        assertEquals(listOf("m-1"), requests)
        onNodeWithTag(RUNTIME_FIELD_RESCAN_TAG, useUnmergedTree = true).assertIsNotEnabled()
        assertEquals(emptyList(), recorder.refreshed, "not on the 200")

        machine = machine.copy(runtimeDetection = detection(SettingsComputerRuntimeDetectionStatus.Pending, 200L))
        waitForIdle()
        onNodeWithTag(RUNTIME_FIELD_RESCAN_TAG, useUnmergedTree = true).assertIsNotEnabled()
        assertEquals(emptyList(), recorder.refreshed, "not while the Computer is still detecting")

        machine = machine.copy(runtimeDetection = detection(SettingsComputerRuntimeDetectionStatus.Complete, 300L))
        waitForIdle()
        assertEquals(listOf("model"), recorder.refreshed, "the model source, once (its dependents follow it)")
        onNodeWithTag(RUNTIME_FIELD_RESCAN_TAG, useUnmergedTree = true).assertIsEnabled()
    }

    @Test
    fun runtimeFieldRescanIsOfferedOnlyOnlineToTheControllerOrEditMachines() = runRobolectricComposeUiTest {
        val complete = detection(SettingsComputerRuntimeDetectionStatus.Complete, 100L)
        var machine by mutableStateOf<RuntimeRescanMachine?>(RuntimeRescanMachine("m-1", online = true, runtimeDetection = complete, controller = false))
        var canEditMachines by mutableStateOf(false)
        setContent {
            RuntimeField(machine, canEditMachines, loaded = null, recorder = RefreshRecorder()) { ComputerRuntimeRescanResult.Accepted }
        }
        waitForIdle()
        assertEquals(0, count(RUNTIME_FIELD_RESCAN_TAG, this), "a member who does not control the Computer")

        canEditMachines = true
        waitForIdle()
        assertEquals(1, count(RUNTIME_FIELD_RESCAN_TAG, this), "editMachines")

        machine = RuntimeRescanMachine("m-1", online = false, runtimeDetection = complete, controller = true)
        waitForIdle()
        assertEquals(0, count(RUNTIME_FIELD_RESCAN_TAG, this), "never offline")

        machine = null
        waitForIdle()
        assertEquals(0, count(RUNTIME_FIELD_RESCAN_TAG, this), "no Computer")
    }

    @Test
    fun runtimeFieldRescanRefusedByTheServerAsksForNoModels() = runRobolectricComposeUiTest {
        val loaded = RuntimeFormV2Loaded(form = checkNotNull(parseRuntimeFormV2(CODEX_V3_EDIT_JSON)), sources = emptyMap())
        val recorder = RefreshRecorder()
        setContent {
            RuntimeField(
                RuntimeRescanMachine("m-1", online = true, runtimeDetection = detection(SettingsComputerRuntimeDetectionStatus.Complete, 100L), controller = true),
                canEditMachines = false,
                loaded = loaded,
                recorder = recorder,
            ) { ComputerRuntimeRescanResult.Offline }
        }
        waitForIdle()
        onNodeWithTag(RUNTIME_FIELD_RESCAN_TAG, useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag(RUNTIME_FIELD_RESCAN_TAG, useUnmergedTree = true).assertIsEnabled()
        assertEquals(emptyList(), recorder.refreshed)
    }

    @Test
    fun migrationIncompleteDetectionErrorNamesCheckAgainInEnglish() = runRobolectricComposeUiTest {
        val incompleteError =
            AgentMigrationActionError(
                code = AgentMigrationErrorCodes.TargetRuntimeDetectionPending,
                targetRuntimeDetectionIncomplete = MigrationTargetRuntimeDetectionIncomplete("codex"),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentMigrationActionErrorBanner(
                    error = incompleteError,
                    context = MigrationErrorContext.Start,
                )
            }
        }
        waitForIdle()
        onNodeWithText(
            "The target computer's last runtime detection did not finish for Codex CLI. Choose Check again on its Computer page, then try again.",
            useUnmergedTree = true,
        ).assertExists()
    }

    @Test
    fun migrationIncompleteDetectionErrorNamesCheckAgainInChinese() = runRobolectricComposeUiTest {
        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
        val incompleteError =
            AgentMigrationActionError(
                code = AgentMigrationErrorCodes.TargetRuntimeDetectionPending,
                targetRuntimeDetectionIncomplete = MigrationTargetRuntimeDetectionIncomplete("codex"),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                AgentMigrationActionErrorBanner(
                    error = incompleteError,
                    context = MigrationErrorContext.Start,
                )
            }
        }
        waitForIdle()
        onNodeWithText(
            "目标计算机上一次运行时检测没有完成 Codex CLI 的检测。请在该计算机页面选择「重新检查」，然后再试一次。",
            useUnmergedTree = true,
        ).assertExists()
    }
}
