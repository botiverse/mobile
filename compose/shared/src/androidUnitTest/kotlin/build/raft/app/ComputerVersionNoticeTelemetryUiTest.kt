package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftComputerVersionNoticeTrace
import build.raft.app.data.RaftComputerVersionNoticeTraceName
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputerCommandContext
import build.raft.app.data.SettingsComputerDetailSnapshot
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SettingsComputerVersionGateSnapshot
import build.raft.app.data.SharedSettingsIntent
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat24Hour
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Compose UI telemetry tests for `slock.computer.version_notice` (botiverse/slock #18135).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp")
class ComputerVersionNoticeTelemetryUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private data class CapturedTrace(
        val serverId: String,
        val name: String,
        val attrs: JsonObject,
    )

    private var previousLocale = StringDesc.localeType
    private val captured = mutableListOf<CapturedTrace>()

    private val refusedMachineId = "0b7c4a52-6d1e-4f3a-9a51-2f7e8c3d1a90"
    private val otherMachineId = "7f9e3c21-0a4b-4c8d-b6e2-91d0f5a3c7b4"

    private val fixedTimeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 11, 24),
            nowEpochMillis = 1_795_521_600_000L,
            timeFormat = RaftTimeFormat24Hour,
        )

    private val commandContext =
        SettingsComputerCommandContext(
            serverSlug = "acme",
            deploymentEnv = "production",
            serverUrl = "https://api.raft.build",
        )

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        captured.clear()
        RaftComputerVersionNoticeTrace.resetShown()
        RaftComputerVersionNoticeTrace.setEmitterForTest { serverId, name, attrs ->
            if (name == RaftComputerVersionNoticeTraceName) {
                captured += CapturedTrace(serverId, name, attrs)
            }
        }
    }

    @AfterTest
    fun tearDown() {
        RaftComputerVersionNoticeTrace.setEmitterForTest(null)
        RaftComputerVersionNoticeTrace.resetShown()
        captured.clear()
        StringDesc.localeType = previousLocale
    }

    private fun refusedDetail(
        machineId: String = refusedMachineId,
        computerVersion: String? = "1.0.40",
        refusedComputerVersion: String? = null,
        versionRefusedAt: String? = null,
        canManage: Boolean = true,
    ) = SettingsComputerDetailSnapshot(
        computer =
            SettingsComputerSnapshot(
                id = machineId,
                name = "Old Box",
                daemonVersion = "",
                computerVersion = computerVersion,
                isComputer = true,
                online = false,
                platform = "darwin arm64",
                refusedComputerVersion = refusedComputerVersion,
                versionRefusedAt = versionRefusedAt,
                versionGate =
                    SettingsComputerVersionGateSnapshot(
                        reason = "computer_version_unsupported",
                        minVersion = "1.0.53",
                        enforcedAt = null,
                        enforced = true,
                    ),
            ),
        workspaces = emptyList(),
        agents = emptyList(),
        sections = emptyList(),
        canManageMachines = canManage,
        canEditMachine = canManage,
        commandContext = commandContext,
    )

    private fun upgradeManualDetail(machineId: String = refusedMachineId) =
        SettingsComputerDetailSnapshot(
            computer =
                SettingsComputerSnapshot(
                    id = machineId,
                    name = "Upgrade Box",
                    daemonVersion = "",
                    computerVersion = "1.30.0",
                    latestComputerVersion = "1.40.0",
                    isComputer = true,
                    online = true,
                    platform = "darwin arm64",
                    remoteUpgradeSupported = false,
                    versionGate =
                        SettingsComputerVersionGateSnapshot(
                            reason = "computer_version_unsupported",
                            minVersion = "1.40.0",
                            enforcedAt = null,
                            enforced = false,
                        ),
                ),
            workspaces = emptyList(),
            agents = emptyList(),
            sections = emptyList(),
            canManageMachines = true,
            canEditMachine = true,
            commandContext = commandContext,
        )

    private fun detailModel(snapshot: SettingsComputerDetailSnapshot): RaftComputerDetailModel =
        raftComputerDetailModel(
            state = ScreenLoadState.Content(snapshot),
            machineId = snapshot.computer.id,
            targetServerId = null,
            currentServerId = "server-1",
        )

    @Test
    fun reinstallNoticeEmitsShownOnceAcrossRecompositionsAndRemountPerComputer() = runRobolectricComposeUiTest {
        var tick by mutableIntStateOf(0)
        var visible by mutableStateOf(true)
        var snapshot by mutableStateOf(refusedDetail(machineId = refusedMachineId, canManage = true))

        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                    RaftComputersTheme {
                        val currentTick = tick
                        if (visible && currentTick >= 0) {
                            RaftSettingsComputerDetailContent(
                                model = detailModel(snapshot),
                                actionState = null,
                                onRetry = {},
                                onIntent = {},
                                onOpenAgent = {},
                                serverId = "server-1",
                            )
                        }
                    }
                }
            }
        }
        waitForIdle()
        assertEquals(1, captured.size)

        // Recomposing and unmounting/remounting the same Computer does not emit shown again.
        tick = 1
        waitForIdle()
        visible = false
        waitForIdle()
        visible = true
        waitForIdle()
        assertEquals(1, captured.size)
        val first = captured.single()
        assertEquals("server-1", first.serverId)
        assertEquals("shown", first.attrs["step"]?.jsonPrimitive?.content)
        assertEquals(refusedMachineId, first.attrs["machine_id"]?.jsonPrimitive?.content)
        assertEquals("1.0.40", first.attrs["computer_version"]?.jsonPrimitive?.content)
        assertEquals("computer_version_unsupported", first.attrs["reason"]?.jsonPrimitive?.content)
        assertEquals(true, first.attrs["can_manage"]?.jsonPrimitive?.boolean)

        // Switching to another Computer emits its own shown event.
        snapshot = refusedDetail(machineId = otherMachineId, canManage = false)
        waitForIdle()
        assertEquals(2, captured.size)
        assertEquals(otherMachineId, captured[1].attrs["machine_id"]?.jsonPrimitive?.content)
        assertEquals(false, captured[1].attrs["can_manage"]?.jsonPrimitive?.boolean)
    }

    @Test
    fun reinstallNoticeEmitsActionsOnSuccessfulCopyAndInstallGuideAndSkipsFailedCopy() = runRobolectricComposeUiTest {
        var copyShouldSucceed = true
        val copiedCommands = mutableListOf<String>()
        var guideOpens = 0

        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                    RaftComputersTheme {
                        RaftSettingsComputerDetailContent(
                            model = detailModel(refusedDetail()),
                            actionState = null,
                            onRetry = {},
                            onIntent = { intent ->
                                if (intent == SharedSettingsIntent.OpenComputerInstallGuide) {
                                    guideOpens += 1
                                }
                            },
                            onOpenAgent = {},
                            serverId = "server-1",
                            onCopyCommand = { cmd ->
                                copiedCommands += cmd
                                copyShouldSucceed
                            },
                        )
                    }
                }
            }
        }
        waitForIdle()
        assertEquals(1, captured.size)

        onNodeWithTag("computer-version-notice-reinstall-copy", useUnmergedTree = true).assertExists().performClick()
        waitForIdle()
        assertEquals(1, copiedCommands.size)

        // Failed clipboard write must not emit copy_command.
        copyShouldSucceed = false
        onNodeWithTag("computer-version-notice-reinstall-copy", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(2, copiedCommands.size)

        onNodeWithTag("computer-version-notice-reinstall-docs", useUnmergedTree = true).assertExists().performClick()
        waitForIdle()
        assertEquals(1, guideOpens)

        val actions = captured.filter { it.attrs["step"]?.jsonPrimitive?.content == "action" }
        assertEquals(2, actions.size)
        assertEquals("copy_command", actions[0].attrs["action"]?.jsonPrimitive?.content)
        assertEquals(refusedMachineId, actions[0].attrs["machine_id"]?.jsonPrimitive?.content)
        assertEquals("1.0.40", actions[0].attrs["computer_version"]?.jsonPrimitive?.content)
        assertEquals("install_guide", actions[1].attrs["action"]?.jsonPrimitive?.content)
        assertEquals(refusedMachineId, actions[1].attrs["machine_id"]?.jsonPrimitive?.content)
    }

    @Test
    fun nonUuidMachineIdOmitsMachineIdAndRefusedVersionFallbackIsReported() = runRobolectricComposeUiTest {
        val snapshot =
            refusedDetail(
                machineId = "not-a-uuid",
                computerVersion = null,
                refusedComputerVersion = "1.0.40",
                versionRefusedAt = "2026-11-23T12:00:00.000Z",
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                    RaftComputersTheme {
                        RaftSettingsComputerDetailContent(
                            model = detailModel(snapshot),
                            actionState = null,
                            onRetry = {},
                            onIntent = {},
                            onOpenAgent = {},
                            serverId = "server-1",
                        )
                    }
                }
            }
        }
        waitForIdle()
        assertEquals(1, captured.size)
        val attrs = captured.single().attrs
        assertFalse("machine_id" in attrs)
        assertEquals("1.0.40", attrs["computer_version"]?.jsonPrimitive?.content)
        assertEquals("computer_version_unsupported", attrs["reason"]?.jsonPrimitive?.content)
    }

    @Test
    fun upgradeTierManualInstallEmitsNothingOnShowCopyOrInstallGuide() = runRobolectricComposeUiTest {
        var copied = false
        var openedGuide = false

        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                    RaftComputersTheme {
                        RaftSettingsComputerDetailContent(
                            model = detailModel(upgradeManualDetail()),
                            actionState = null,
                            onRetry = {},
                            onIntent = { intent ->
                                if (intent == SharedSettingsIntent.OpenComputerInstallGuide) {
                                    openedGuide = true
                                }
                            },
                            onOpenAgent = {},
                            serverId = "server-1",
                            onCopyCommand = {
                                copied = true
                                true
                            },
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("computer-version-notice-reinstall", useUnmergedTree = true).assertExists()
        onNodeWithTag("computer-version-notice-reinstall-copy", useUnmergedTree = true).assertExists().performClick()
        onNodeWithTag("computer-version-notice-reinstall-docs", useUnmergedTree = true).assertExists().performClick()
        waitForIdle()

        assertTrue(copied)
        assertTrue(openedGuide)
        assertEquals(0, captured.size)
    }
}
