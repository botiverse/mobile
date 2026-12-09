package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AddComputerCodeState
import build.raft.app.data.AddComputerCodeStep
import build.raft.app.data.AddComputerDialogState
import build.raft.app.data.AddComputerPairingState
import build.raft.app.data.ComputerPairing
import build.raft.app.data.DeviceLoginGrant
import build.raft.app.data.DeviceLoginGrantKind
import build.raft.app.data.DeviceLoginRequest
import build.raft.app.data.DeviceLoginServer
import build.raft.app.data.AddComputerStep
import build.raft.app.data.SettingsComputerCommandContext
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.designsystem.components.RaftDialogSheetDefaults
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * JVM screenshots of the Add Computer phone sheet (`settings.add-computer.*`): the sheet's surface
 * (no window) at 90% of a phone's height for each step, light and dark. Reports land in
 * `build/reports/home-screenshots/` (CI artifact `shared-home-screenshots`); verify / record as
 * [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AddComputerSheetScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val type = AddComputerDialogState(step = AddComputerStep.Type, name = "my-computer")
    private val waiting =
        AddComputerDialogState(
            step = AddComputerStep.Waiting,
            commandContext = SettingsComputerCommandContext(serverSlug = "acme", deploymentEnv = "production"),
        )
    private val connected =
        AddComputerDialogState(
            step = AddComputerStep.Connected,
            name = "builder.local",
            machineId = "computer-1",
            registeredMachineId = "machine-new",
            connectedDetail = "builder.local — darwin",
            connectedHostname = "builder.local",
            connectedRuntimes = listOf("claude", "codex"),
            requiresConfirmation = true,
        )

    @Test
    fun typeLight() = capture("settings.add-computer.type", RaftAppAppearance.Light, type)

    @Test
    fun typeDark() = capture("settings.add-computer.type.dark", RaftAppAppearance.Dark, type)

    @Test
    fun waitingLight() = capture("settings.add-computer.waiting", RaftAppAppearance.Light, waiting)

    @Test
    fun connectedLight() = capture("settings.add-computer.connected", RaftAppAppearance.Light, connected)

    // The Computer the copied command started, shown through the sheet's pairing (no code typed:
    // no "Enter a different code"), on a fixed clock two minutes after it started.
    private val server = DeviceLoginServer("server-1", "acme", "Acme")
    private val pairedRequest =
        DeviceLoginRequest(
            userCode = "VSWA-7M58",
            clientName = "raft-computer",
            requestedAt = "2026-11-21T10:00:00.000Z",
            requesterIp = "203.0.113.7",
            requesterLocation = "Frankfurt, DE",
            approvalTicket = "ticket-1",
            grant =
                DeviceLoginGrant(
                    kind = DeviceLoginGrantKind.ComputerAttach,
                    kindWireName = "computer_attach",
                    machineName = "mac-mini",
                    hostname = "mac-mini.lan",
                    os = "Linux x64",
                    servers = listOf(server),
                ),
        )
    private val pairedConfirm =
        waiting.copy(
            code = AddComputerCodeState(step = AddComputerCodeStep.Confirm(pairedRequest, server, pairingRef = "pairing-row-1")),
            pairing = AddComputerPairingState(current = ComputerPairing("pair_fixture", "pairing-row-1")),
        )
    private val pairedClock =
        RaftTimeContext(
            localOffsetMinutes = 8 * 60,
            todayEpochDay = raftEpochDayForDate(2026, 11, 21),
            nowEpochMillis = 1_795_255_320_000L,
        )

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-xxhdpi")
    fun pairedConfirmChinese() = capture("settings.add-computer.paired-confirm.zh", RaftAppAppearance.Light, pairedConfirm, pairedClock)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-xxhdpi")
    fun pairedConfirmChineseDark() = capture("settings.add-computer.paired-confirm.zh.dark", RaftAppAppearance.Dark, pairedConfirm, pairedClock)

    private fun capture(name: String, appearance: RaftAppAppearance, state: AddComputerDialogState, clock: RaftTimeContext? = null) {
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                    }
                }
            val sheet: @Composable () -> Unit = {
                RaftDesignSystemTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                        AddComputerSheetSurfaceForFixture(state, Modifier.fillMaxHeight(RaftDialogSheetDefaults.HeightFraction).wrapContentHeight(Alignment.Bottom))
                    }
                }
            }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                if (clock != null) {
                    CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(clock)) { sheet() }
                } else {
                    sheet()
                }
            }
        }
    }
}
