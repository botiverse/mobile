@file:OptIn(ExperimentalTestApi::class)

package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.shell.LocalRaftAppShellTopBar
import build.raft.app.shell.RaftAppShellTopBar
import build.raft.app.shell.RaftAppShellTopBarState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies the wide app shell top bar renders the trailing global notification bell when wired
 * with [RaftAppShellTopBarState] (`#proj-mobile:#475`, Web `AppTopBar` parity) and omits it when
 * `bell == null`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp")
class WideShellTopBarBellUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocaleType: StringDesc.LocaleType? = null

    @BeforeTest
    fun pinEnglishLocale() {
        previousLocaleType = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        previousLocaleType?.let { StringDesc.localeType = it }
    }

    @Test
    fun wideTopBarRendersNotificationBellAndTogglesOpenStateWhenWired() = runRobolectricComposeUiTest {
        val topBarState = RaftAppShellTopBarState()
        var toggleCallbacks = 0
        val server = RaftServerSwitcherItem(id = "srv-acme", name = "Acme", slug = "acme")

        setContent {
            CompositionLocalProvider(LocalRaftAppShellTopBar provides topBarState) {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxWidth()) {
                        RaftAppShellTopBar(
                            currentServer = server,
                            servers = listOf(server),
                            serverMenuOpen = false,
                            onWorkspaceClick = {},
                            onServerPick = {},
                            searchLabel = "Search",
                            onSearchClick = {},
                            windowWidth = 1280.dp,
                            bell = LocalRaftAppShellTopBar.current,
                            onBellToggle = { toggleCallbacks += 1 },
                        )
                    }
                }
            }
        }

        waitForIdle()
        assertFalse(topBarState.bellOpen.value)
        onNodeWithTag(HOME_NOTIFICATION_BELL_BUTTON_TAG).assertIsDisplayed().performClick()
        waitForIdle()
        assertTrue(topBarState.bellOpen.value)
        assertEquals(1, toggleCallbacks)

        onNodeWithTag(HOME_NOTIFICATION_BELL_BUTTON_TAG).performClick()
        waitForIdle()
        assertFalse(topBarState.bellOpen.value)
        assertEquals(2, toggleCallbacks)
    }

    @Test
    fun wideTopBarOmitsNotificationBellWhenBellStateIsNull() = runRobolectricComposeUiTest {
        val server = RaftServerSwitcherItem(id = "srv-acme", name = "Acme", slug = "acme")

        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxWidth()) {
                    RaftAppShellTopBar(
                        currentServer = server,
                        servers = listOf(server),
                        serverMenuOpen = false,
                        onWorkspaceClick = {},
                        onServerPick = {},
                        searchLabel = "Search",
                        onSearchClick = {},
                        windowWidth = 1280.dp,
                        bell = null,
                    )
                }
            }
        }

        waitForIdle()
        onNodeWithTag(HOME_NOTIFICATION_BELL_BUTTON_TAG).assertDoesNotExist()
    }
}
