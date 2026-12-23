package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AppLocale
import build.raft.app.data.SharedSettingsUpdateTransactionState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.shell.LocalRaftAppShellBodyTopBanner
import build.raft.app.shell.RAFT_APP_UPDATE_BANNER_TAG
import build.raft.app.shell.RaftAppShellBodyTopBanner
import build.raft.app.shell.RaftAppShellNetworkStatus
import build.raft.app.shell.rememberRaftAppShellBodyNoticeSlot
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #proj-mobile:#735: the app shell shows the update line on every main tab, and nowhere below them. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class RaftAppUpdateNoticeTabsUiTest {
    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private fun ComposeUiTest.assertUpdateLines(count: Int) {
        waitForIdle()
        onAllNodesWithTag(RAFT_APP_UPDATE_BANNER_TAG).assertCountEquals(count)
    }

    private fun assertOneLineThatOpensTheUpdate(page: UpdateNoticePage) =
        runRobolectricComposeUiTest {
            var opened = 0
            val coordinator = updateNoticeCoordinator()
            setContent { UpdateNoticeShell(page, coordinator, onOpenAppUpdate = { opened += 1 }) }
            assertUpdateLines(1)
            onNodeWithText("App update available").assertExists()
            onNodeWithTag(RAFT_APP_UPDATE_BANNER_TAG).performClick()
            waitForIdle()
            assertEquals(1, opened)
        }

    @Test fun homeShowsTheUpdateLineOnce() = assertOneLineThatOpensTheUpdate(UpdateNoticePage.Home)

    @Test fun activityShowsTheUpdateLine() = assertOneLineThatOpensTheUpdate(UpdateNoticePage.Activity)

    @Test fun tasksShowsTheUpdateLine() = assertOneLineThatOpensTheUpdate(UpdateNoticePage.Tasks)

    @Test fun searchShowsTheUpdateLine() = assertOneLineThatOpensTheUpdate(UpdateNoticePage.Search)

    @Test fun settingsShowsTheUpdateLine() = assertOneLineThatOpensTheUpdate(UpdateNoticePage.Settings)

    @Test
    fun chatAndDetailPagesNeverShowTheUpdateLine() =
        runRobolectricComposeUiTest {
            val coordinator = updateNoticeCoordinator(SharedSettingsUpdateTransactionState.ReadyToInstall)
            var page by mutableStateOf(UpdateNoticePage.Chat)
            setContent { UpdateNoticeShell(page, coordinator) }
            assertUpdateLines(0)
            runOnIdle { page = UpdateNoticePage.SettingsDetail }
            assertUpdateLines(0)
            // The same shell and update on a main tab: the line is there to show.
            runOnIdle { page = UpdateNoticePage.Home }
            assertUpdateLines(1)
        }

    @Test
    fun theWideTopBarKeepsItsOwnUpdateButtonInsteadOfTheLine() =
        runRobolectricComposeUiTest {
            val coordinator = updateNoticeCoordinator()
            var topBar by mutableStateOf(true)
            val bar: @Composable () -> Unit = { Text("TopBar") }
            setContent { UpdateNoticeShell(UpdateNoticePage.Home, coordinator, topNavigation = bar.takeIf { topBar }) }
            assertUpdateLines(0)
            // A wide layout without the bar (iPhone Duo's inner screen) has the line.
            runOnIdle { topBar = false }
            assertUpdateLines(1)
        }

    @Test
    fun oneNoticeAtATimeByPriority() =
        runRobolectricComposeUiTest {
            val coordinator = updateNoticeCoordinator()
            var network by mutableStateOf(RaftAppShellNetworkStatus.Online)
            var kill by mutableStateOf(true)
            val killNotice: @Composable () -> Unit = { Text("Kill notice") }
            setContent {
                UpdateNoticeShell(
                    UpdateNoticePage.Activity,
                    coordinator,
                    networkStatus = network,
                    backgroundKillNotice = killNotice.takeIf { kill },
                )
            }
            // An ordinary update waits behind the background-kill notice.
            assertUpdateLines(0)
            onNodeWithText("Kill notice").assertExists()
            // A ready one goes before it.
            runOnIdle { coordinator.publishSnapshot(updateNoticeSnapshot(SharedSettingsUpdateTransactionState.ReadyToRestart)) }
            assertUpdateLines(1)
            onNodeWithText("Restart to update").assertExists()
            onAllNodesWithText("Kill notice").assertCountEquals(0)
            // Offline is said by the page heads, and nothing else shows here.
            runOnIdle { network = RaftAppShellNetworkStatus.Offline }
            assertUpdateLines(0)
            onAllNodesWithText("Kill notice").assertCountEquals(0)
            runOnIdle {
                network = RaftAppShellNetworkStatus.Online
                kill = false
            }
            assertUpdateLines(1)
        }

    @Test
    fun snoozingHidesAnOrdinaryUpdateButNotAReadyOne() =
        runRobolectricComposeUiTest {
            val coordinator = updateNoticeCoordinator()
            setContent { UpdateNoticeShell(UpdateNoticePage.Home, coordinator) }
            assertUpdateLines(1)
            runOnIdle { coordinator.snoozeCurrentUpdate() }
            assertUpdateLines(0)
            runOnIdle { coordinator.publishSnapshot(updateNoticeSnapshot(SharedSettingsUpdateTransactionState.ReadyToInstall)) }
            assertUpdateLines(1)
            onNodeWithText("Update ready to install").assertExists()
        }

    /** The phone draws Settings and Members on a page pushed over the shell, which hands its slot along. */
    @Test
    fun theSlotKeepsWorkingOnAPageOutsideTheShell() =
        runRobolectricComposeUiTest {
            val coordinator = updateNoticeCoordinator()
            var network by mutableStateOf(RaftAppShellNetworkStatus.Online)
            setContent {
                val slot = rememberRaftAppShellBodyNoticeSlot(network, backgroundKillNotice = null, onOpenAppUpdate = {}, coordinator = coordinator)
                Column {
                    CompositionLocalProvider(LocalRaftAppShellBodyTopBanner provides slot) {
                        RaftAppShellBodyTopBanner(topLevelPage = true)
                    }
                }
            }
            assertUpdateLines(1)
            runOnIdle { network = RaftAppShellNetworkStatus.Offline }
            assertUpdateLines(0)
        }
}
