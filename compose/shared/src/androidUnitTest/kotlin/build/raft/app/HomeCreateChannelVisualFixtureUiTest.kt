package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.settings.HomeCreateChannelDialogVisualContent
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies the visual-testing Create Channel fixture offers the External visibility segment to
 * server owners/admins (matching web `VisualTestingCases.tsx`) and hides it for regular members.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class HomeCreateChannelVisualFixtureUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUpLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    @Composable
    private fun VisualHost(content: @Composable () -> Unit) {
        val pager = remember {
            object : Pager() {}.apply {
                pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
            }
        }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                content()
            }
        }
    }

    @Test
    fun ownerSeesExternalVisibilitySegmentAndHint() = runRobolectricComposeUiTest {
        setContent {
            VisualHost {
                HomeCreateChannelDialogVisualContent(
                    viewerRole = "owner",
                    serverName = "Visual Server",
                )
            }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithText("Public").assertIsDisplayed().assertIsSelected()
        onNodeWithText("Private").assertIsDisplayed()
        onNodeWithText("External").assertIsDisplayed().performClick()
        waitForIdle()

        onNodeWithText(
            "Invite friends, clients, or partners to the same channel through email. External channels are always private."
        ).assertIsDisplayed()
    }

    @Test
    fun adminSeesExternalVisibilitySegment() = runRobolectricComposeUiTest {
        setContent {
            VisualHost {
                HomeCreateChannelDialogVisualContent(
                    viewerRole = "admin",
                    serverName = "Visual Server",
                )
            }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithText("Public").assertIsDisplayed().assertIsSelected()
        onNodeWithText("Private").assertIsDisplayed()
        onNodeWithText("External").assertIsDisplayed()
    }

    @Test
    fun memberDoesNotSeeExternalVisibilitySegment() = runRobolectricComposeUiTest {
        setContent {
            VisualHost {
                HomeCreateChannelDialogVisualContent(
                    viewerRole = "member",
                    serverName = "Visual Server",
                )
            }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()

        onNodeWithText("Public").assertIsDisplayed().assertIsSelected()
        onNodeWithText("Private").assertIsDisplayed()
        onNodeWithText("External").assertDoesNotExist()
    }
}
