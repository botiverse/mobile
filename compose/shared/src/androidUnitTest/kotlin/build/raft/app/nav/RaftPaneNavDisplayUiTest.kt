package build.raft.app.nav

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.app.AGENT_MIGRATION_LOG_PAGE
import build.raft.app.LOGIN_PAGE
import build.raft.app.RAFT_FILE_PREVIEW_PAGE
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.SETTINGS_COMPUTERS_PAGE
import build.raft.app.SETTINGS_COMPUTER_ID
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.LocalRaftHost
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.settings.SETTINGS_ACCOUNT_PAGE
import build.raft.app.settings.SETTINGS_FEEDBACK_TICKETS_PAGE
import build.raft.app.settings.SETTINGS_HANDS_FEEDBACK_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE
import build.raft.app.settings.SettingsDetailShell
import build.raft.app.settings.SettingsDestinationHandsFeedback
import build.raft.app.settings.SettingsNativeDetailPage
import build.raft.app.settings.SettingsWidePaneHost
import build.raft.app.settings.appShellSettingsHomePayload
import build.raft.app.settings.settingsWideSectionPage
import build.raft.app.shell.RaftListPaneWidths
import build.raft.designsystem.components.LocalRaftPaneGridColumnShown
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.text.RaftText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Compose UI verification of [RaftPaneNavDisplay] and [SettingsWidePaneHost] (#proj-mobile:#774 PR 4):
 * - Wide Settings Feedback renders in the right pane (`depth = 1`, no `‹`, no `×`, sidebar stays visible)
 * - Pushing Submit Feedback pushes in-pane (`depth = 2`, `‹` only, no `×`, sidebar stays visible)
 *   and tapping `‹` or system Back pops cleanly back to Feedback Tickets (`depth = 1`)
 * - Computers -> Machine Detail -> Agent Migration Log pushes `1 -> 2 -> 3` in-pane and pops `3 -> 2 -> 1`
 * - Switching Settings sidebar items resets the right-pane sub-stack to `depth = 1`
 * - Hidden row-tab columns (`LocalRaftPaneGridColumnShown provides false`) do NOT intercept Back
 * - `FullWindow` / `DialogLightbox` routes escape cleanly to the outer navigator
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h1200dp-mdpi")
class RaftPaneNavDisplayUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun wideSettingsFeedbackOpensInRightPanePushesSubmitFeedbackAndPopsCleanly() =
        runRobolectricComposeUiTest {
            val scope = RaftShellStoreScope.create("ui-test-wide-settings")
            val paneStack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
            val outerOpens = mutableListOf<String>()
            var picked by mutableStateOf<String?>(null)
            lateinit var dispatcher: OnBackPressedDispatcher

            setContent {
                val activity = LocalContext.current.componentActivity()
                remember {
                    dispatcher = activity.onBackPressedDispatcher
                    true
                }
                WideTestHost(outerOpens = outerOpens) {
                    SettingsWidePaneHost(
                        payload =
                            appShellSettingsHomePayload(
                                session = null,
                                imBridgesEnabled = false,
                                serverRole = "owner",
                            ),
                        widths = remember { RaftListPaneWidths(store = null) },
                        active = true,
                        picked = picked,
                        onPick = { key ->
                            if (key == picked) {
                                paneStack.popToRoot()
                            } else {
                                picked = key
                            }
                        },
                        onBackToDefault = { picked = null },
                        detailBottomInset = 0.dp,
                        bottomContentPadding = 0.dp,
                        paneStack = paneStack,
                        rootPage = { key -> settingsWideSectionPage(key, scope) },
                        pageContent = { page -> FakeSettingsPanePage(page) },
                    )
                }
            }

            // Default section is Account at depth 1 (no Back, no Close), sidebar visible.
            onNodeWithTag("pane:${SETTINGS_ACCOUNT_PAGE}:depth=1").assertIsDisplayed()
            onNodeWithText("Feedback").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertDoesNotExist()

            // Click Feedback in the left Settings sidebar -> renders Feedback Tickets in right pane (depth = 1).
            onNodeWithText("Feedback").performClick()
            waitForIdle()
            onNodeWithTag("pane:${SETTINGS_FEEDBACK_TICKETS_PAGE}:depth=1").assertIsDisplayed()
            // Left Settings sidebar stays visible alongside the right pane.
            onNodeWithText("Account").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertDoesNotExist()
            assertTrue(outerOpens.isEmpty())

            // Open Submit Feedback from Feedback Tickets -> pushes onto right-pane sub-stack (depth = 2).
            onNodeWithTag("open_submit_feedback").performClick()
            waitForIdle()
            onNodeWithTag("pane:${SETTINGS_HANDS_FEEDBACK_PAGE}:depth=2").assertIsDisplayed()
            // Left Settings sidebar STILL visible; top bar shows ‹ only, never ×.
            onNodeWithText("Account").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertIsDisplayed()
            onNodeWithContentDescription("Close").assertDoesNotExist()
            assertEquals(2, paneStack.depth)
            assertTrue(outerOpens.isEmpty())

            // Tap ‹ in header -> pops back to Feedback Tickets (depth = 1, no ‹, no ×).
            onNodeWithContentDescription("Back").performClick()
            waitForIdle()
            onNodeWithTag("pane:${SETTINGS_FEEDBACK_TICKETS_PAGE}:depth=1").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertDoesNotExist()
            assertEquals(1, paneStack.depth)

            // Push Submit Feedback again and test system Back popping 2 -> 1 -> default Account.
            onNodeWithTag("open_submit_feedback").performClick()
            waitForIdle()
            assertEquals(2, paneStack.depth)

            runOnIdle { dispatcher.onBackPressed() }
            waitForIdle()
            assertEquals(1, paneStack.depth)
            onNodeWithTag("pane:${SETTINGS_FEEDBACK_TICKETS_PAGE}:depth=1").assertIsDisplayed()

            runOnIdle { dispatcher.onBackPressed() }
            waitForIdle()
            assertEquals(null, picked)
            onNodeWithTag("pane:${SETTINGS_ACCOUNT_PAGE}:depth=1").assertIsDisplayed()
        }

    @Test
    fun switchingSettingsItemResetsRightPaneSubStackCleanlyToDepthOne() =
        runRobolectricComposeUiTest {
            val scope = RaftShellStoreScope.create("ui-test-switch-reset")
            val paneStack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
            var picked by mutableStateOf<String?>(SettingsDestinationHandsFeedback)

            setContent {
                WideTestHost(outerOpens = mutableListOf()) {
                    SettingsWidePaneHost(
                        payload =
                            appShellSettingsHomePayload(
                                session = null,
                                imBridgesEnabled = false,
                                serverRole = "owner",
                            ),
                        widths = remember { RaftListPaneWidths(store = null) },
                        active = true,
                        picked = picked,
                        onPick = { key -> picked = key },
                        onBackToDefault = { picked = null },
                        detailBottomInset = 0.dp,
                        bottomContentPadding = 0.dp,
                        paneStack = paneStack,
                        rootPage = { key -> settingsWideSectionPage(key, scope) },
                        pageContent = { page -> FakeSettingsPanePage(page) },
                    )
                }
            }

            // Push depth 2 under Feedback.
            onNodeWithTag("open_submit_feedback").performClick()
            waitForIdle()
            assertEquals(2, paneStack.depth)
            onNodeWithContentDescription("Back").assertIsDisplayed()

            // Switch to Appearance in left sidebar -> stack resets cleanly to depth 1.
            runOnIdle { picked = SettingsNativeDetailPage.Appearance.key }
            waitForIdle()
            assertEquals(1, paneStack.depth)
            onNodeWithTag("pane:${SETTINGS_NATIVE_DETAIL_PAGE}:depth=1").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertDoesNotExist()
        }

    @Test
    fun computersSubStackPushesMachineDetailAndMigrationLogAndPausesCoveredEntries() =
        runRobolectricComposeUiTest {
            val paneStack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
            paneStack.setRoot(SETTINGS_COMPUTERS_PAGE)
            val outerOpens = mutableListOf<String>()
            var computersListActive = true
            var computersListLifecycle: Lifecycle? = null
            lateinit var dispatcher: OnBackPressedDispatcher

            setContent {
                val activity = LocalContext.current.componentActivity()
                remember {
                    dispatcher = activity.onBackPressedDispatcher
                    true
                }
                WideTestHost(outerOpens = outerOpens) {
                    RaftPaneNavDisplay(
                        stack = paneStack,
                        modifier = Modifier.fillMaxSize(),
                        active = true,
                        topBarCleared = true,
                    ) { page ->
                        val depth = LocalRaftPaneContext.current.depth
                        val nav = LocalRaftHost.current.navigator
                        if (page.args.pageName == SETTINGS_COMPUTERS_PAGE && page.key.pageData[SETTINGS_COMPUTER_ID] == null) {
                            computersListActive = LocalRaftPageActive.current
                            computersListLifecycle = LocalLifecycleOwner.current.lifecycle
                            SettingsDetailShell(title = "Computers", subtitle = "", onBack = { nav.closePage() }) {
                                Column(Modifier.testTag("computers_list:depth=$depth")) {
                                    RaftButton(
                                        text = "Open Machine",
                                        onClick = {
                                            nav.openPage(
                                                SETTINGS_COMPUTERS_PAGE,
                                                JsonObject(mapOf(SETTINGS_COMPUTER_ID to JsonPrimitive("m-1"))),
                                            )
                                        },
                                        modifier = Modifier.testTag("open_machine"),
                                    )
                                }
                            }
                        } else if (page.args.pageName == SETTINGS_COMPUTERS_PAGE) {
                            SettingsDetailShell(title = "Machine m-1", subtitle = "", onBack = { nav.closePage() }) {
                                Column(Modifier.testTag("computer_detail:depth=$depth")) {
                                    RaftButton(
                                        text = "Migration Log",
                                        onClick = { nav.openPage(AGENT_MIGRATION_LOG_PAGE, JsonObject(emptyMap())) },
                                        modifier = Modifier.testTag("open_migration_log"),
                                    )
                                }
                            }
                        } else {
                            SettingsDetailShell(title = "Migration Log", subtitle = "", onBack = { nav.closePage() }) {
                                RaftText("Log entries", modifier = Modifier.testTag("migration_log:depth=$depth"))
                            }
                        }
                    }
                }
            }

            // Depth 1: Computers list (no Back, no Close).
            onNodeWithTag("computers_list:depth=1").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertDoesNotExist()
            assertTrue(computersListActive)

            // Depth 2: Machine detail (Back only, no Close); covered Computers list paused.
            onNodeWithTag("open_machine").performClick()
            waitForIdle()
            onNodeWithTag("computer_detail:depth=2").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertIsDisplayed()
            onNodeWithContentDescription("Close").assertDoesNotExist()
            assertFalse(computersListActive)
            assertEquals(Lifecycle.State.CREATED, computersListLifecycle?.currentState)

            // Depth 3: Agent Migration Log (Back only, no Close).
            onNodeWithTag("open_migration_log").performClick()
            waitForIdle()
            onNodeWithTag("migration_log:depth=3").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertIsDisplayed()
            onNodeWithContentDescription("Close").assertDoesNotExist()
            assertEquals(3, paneStack.depth)

            // System Back pops 3 -> 2 -> 1 cleanly.
            runOnIdle { dispatcher.onBackPressed() }
            waitForIdle()
            assertEquals(2, paneStack.depth)
            onNodeWithTag("computer_detail:depth=2").assertIsDisplayed()

            runOnIdle { dispatcher.onBackPressed() }
            waitForIdle()
            assertEquals(1, paneStack.depth)
            onNodeWithTag("computers_list:depth=1").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            assertTrue(computersListActive)
            assertTrue(outerOpens.isEmpty())
        }

    @Test
    fun hiddenRowTabColumnDoesNotInterceptSystemBack() =
        runRobolectricComposeUiTest {
            val paneStack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
            paneStack.setRoot(SETTINGS_FEEDBACK_TICKETS_PAGE)
            paneStack.push(SETTINGS_HANDS_FEEDBACK_PAGE)
            var columnShown by mutableStateOf(false)
            var outerBacks = 0
            lateinit var dispatcher: OnBackPressedDispatcher

            setContent {
                val activity = LocalContext.current.componentActivity()
                remember {
                    dispatcher = activity.onBackPressedDispatcher
                    activity.onBackPressedDispatcher.addCallback(
                        object : OnBackPressedCallback(true) {
                            override fun handleOnBackPressed() {
                                outerBacks += 1
                            }
                        },
                    )
                }
                WideTestHost(outerOpens = mutableListOf()) {
                    CompositionLocalProvider(LocalRaftPaneGridColumnShown provides columnShown) {
                        RaftPaneNavDisplay(
                            stack = paneStack,
                            modifier = Modifier.fillMaxSize(),
                            active = true,
                            topBarCleared = true,
                        ) { page -> FakeSettingsPanePage(page) }
                    }
                }
            }

            // While hidden behind a RaftPaneGrid row tab, Back MUST NOT be intercepted by this pane.
            runOnIdle { dispatcher.onBackPressed() }
            waitForIdle()
            assertEquals(1, outerBacks)
            assertEquals(2, paneStack.depth)

            // Once the row tab becomes visible, Back pops the sub-stack cleanly.
            runOnIdle { columnShown = true }
            waitForIdle()
            runOnIdle { dispatcher.onBackPressed() }
            waitForIdle()
            assertEquals(1, outerBacks)
            assertEquals(1, paneStack.depth)
        }

    @Test
    fun fullWindowAndLightboxRoutesEscapeFromPaneNavDisplayToOuterNavigator() =
        runRobolectricComposeUiTest {
            val paneStack = RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack)
            paneStack.setRoot(SETTINGS_ACCOUNT_PAGE)
            val outerOpens = mutableListOf<String>()

            setContent {
                WideTestHost(outerOpens = outerOpens) {
                    RaftPaneNavDisplay(
                        stack = paneStack,
                        modifier = Modifier.fillMaxSize(),
                        active = true,
                        topBarCleared = true,
                    ) { page ->
                        val nav = LocalRaftHost.current.navigator
                        SettingsDetailShell(title = "Account", subtitle = "", onBack = { nav.closePage() }) {
                            Column {
                                RaftButton(
                                    text = "Sign Out",
                                    onClick = {
                                        nav.openPage(
                                            LOGIN_PAGE,
                                            JsonObject(mapOf(RAFT_REPLACE_CURRENT_PAGE to JsonPrimitive(true))),
                                        )
                                    },
                                    modifier = Modifier.testTag("escape_login"),
                                )
                                RaftButton(
                                    text = "Preview File",
                                    onClick = { nav.openPage(RAFT_FILE_PREVIEW_PAGE, JsonObject(emptyMap())) },
                                    modifier = Modifier.testTag("escape_preview"),
                                )
                            }
                        }
                    }
                }
            }

            onNodeWithTag("escape_login").performClick()
            onNodeWithTag("escape_preview").performClick()
            waitForIdle()
            assertEquals(1, paneStack.depth)
            assertEquals(listOf(LOGIN_PAGE, RAFT_FILE_PREVIEW_PAGE), outerOpens)
        }
}

@Composable
private fun FakeSettingsPanePage(page: RaftStackPage) {
    val depth = LocalRaftPaneContext.current.depth
    val nav = LocalRaftHost.current.navigator
    val title =
        when (page.args.pageName) {
            SETTINGS_ACCOUNT_PAGE -> "Account Details"
            SETTINGS_FEEDBACK_TICKETS_PAGE -> "Feedback Tickets"
            SETTINGS_HANDS_FEEDBACK_PAGE -> "New Feedback"
            else -> page.args.pageName
        }
    SettingsDetailShell(
        title = title,
        subtitle = "",
        onBack = { nav.closePage() },
    ) {
        Column(Modifier.testTag("pane:${page.args.pageName}:depth=$depth")) {
            RaftText(text = "$title (depth=$depth)")
            if (page.args.pageName == SETTINGS_FEEDBACK_TICKETS_PAGE) {
                RaftButton(
                    text = "Compose Feedback",
                    onClick = { nav.openPage(SETTINGS_HANDS_FEEDBACK_PAGE, JsonObject(emptyMap())) },
                    modifier = Modifier.testTag("open_submit_feedback"),
                )
            }
        }
    }
}

@Composable
private fun WideTestHost(
    outerOpens: MutableList<String>,
    content: @Composable () -> Unit,
) {
    val pager =
        remember {
            object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
        }
    val host =
        remember(outerOpens) {
            val transport = HostBridgeTransport { _, _, callback -> callback?.invoke(null) }
            val navigator =
                object : RaftCmpNavigator {
                    override fun openPage(pageName: String, pageData: JsonObject) {
                        outerOpens += pageName
                    }

                    override fun closePage() = Unit
                }
            RaftCmpHost(
                capabilities = BridgeWireHostCapabilities(transport),
                navigator = navigator,
                bridgeTransport = transport,
            )
        }
    CompositionLocalProvider(
        LocalActivity provides RaftPageActivity(pager),
        LocalRaftHost provides host,
    ) {
        RaftDesignSystemTheme { content() }
    }
}

private tailrec fun Context.componentActivity(): ComponentActivity =
    when (this) {
        is ComponentActivity -> this
        is ContextWrapper -> baseContext.componentActivity()
        else -> error("No ComponentActivity in context $this")
    }
