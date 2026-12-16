package build.raft.app

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ProcessRaftHostNetworkState
import build.raft.app.data.RaftHeaderSyncStatus
import build.raft.app.data.realtime.ProcessRaftSocketDowntime
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.shell.rememberRaftHeaderSyncStatusUi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeaderSyncStatusRecompositionUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        ProcessRaftHostNetworkState.resetForTests()
        ProcessRaftSocketDowntime.resetForTests()
    }

    @AfterTest
    fun tearDown() {
        ProcessRaftHostNetworkState.resetForTests()
        ProcessRaftSocketDowntime.resetForTests()
        StringDesc.localeType = previousLocale
    }

    @Test
    fun backgroundServerReconnectDoesNotRecomposeCurrentServerHeaderStatus() =
        runRobolectricComposeUiTest {
            var recompositions = 0
            var latestStatus: RaftHeaderSyncStatus? = null
            setContent {
                RaftDesignSystemTheme(forceDark = false, shortHead = false) {
                    val statusUi = rememberRaftHeaderSyncStatusUi(serverId = "srv-1", updating = false)
                    SideEffect {
                        recompositions += 1
                        latestStatus = statusUi.status
                    }
                }
            }
            waitForIdle()
            val baseline = recompositions
            assertEquals(null, latestStatus)

            // Disconnect unrelated background servers and settle before reconnecting so StateFlow
            // actually delivers each distinct set rather than conflating back to emptySet().
            runOnIdle {
                ProcessRaftSocketDowntime.noteNotConnected("srv-2")
                ProcessRaftSocketDowntime.noteNotConnected("srv-3")
            }
            waitForIdle()
            assertEquals(baseline, recompositions)
            assertEquals(null, latestStatus)

            runOnIdle {
                ProcessRaftSocketDowntime.noteConnected("srv-2")
                ProcessRaftSocketDowntime.noteConnected("srv-3")
            }
            waitForIdle()
            assertEquals(baseline, recompositions)
            assertEquals(null, latestStatus)

            // The selected server itself transitioning still updates as expected.
            runOnIdle { ProcessRaftSocketDowntime.noteNotConnected("srv-1") }
            waitForIdle()
            assertEquals(RaftHeaderSyncStatus.Connecting, latestStatus)

            runOnIdle { ProcessRaftSocketDowntime.noteConnected("srv-1") }
            waitForIdle()
            assertEquals(null, latestStatus)
        }

    @Test
    fun switchingServerAdoptsTargetServerSocketStateOnFirstCompositionWithoutStaleBleed() =
        runRobolectricComposeUiTest {
            ProcessRaftSocketDowntime.noteNotConnected("srv-1")
            var activeServerId by mutableStateOf("srv-1")
            val observedForTarget = mutableListOf<RaftHeaderSyncStatus?>()
            setContent {
                RaftDesignSystemTheme(forceDark = false, shortHead = false) {
                    val serverId = activeServerId
                    val statusUi = rememberRaftHeaderSyncStatusUi(serverId = serverId, updating = false)
                    SideEffect {
                        if (serverId == "srv-2") {
                            observedForTarget += statusUi.status
                        }
                    }
                }
            }
            waitForIdle()

            // Switching from disconnected srv-1 to connected srv-2 must immediately read srv-2's
            // initial connected state (null), never flashing srv-1's Connecting for a frame.
            runOnIdle { activeServerId = "srv-2" }
            waitForIdle()
            assertEquals(listOf<RaftHeaderSyncStatus?>(null), observedForTarget)
        }
}
