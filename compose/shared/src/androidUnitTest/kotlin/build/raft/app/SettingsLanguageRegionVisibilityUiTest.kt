package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsLanguageRegionSnapshot
import build.raft.app.data.SettingsMobileSelectionOptionSnapshot
import build.raft.app.data.SettingsMobileSelectionSnapshot
import build.raft.app.data.SettingsMobileToggleSnapshot
import build.raft.app.settings.SettingsLanguageRegionContent
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsLanguageRegionVisibilityUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun hidesTranslationCardWhenProviderUnavailable() = runRobolectricComposeUiTest {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    SettingsLanguageRegionContent(
                        state = ScreenLoadState.Content(sampleSnapshot(translationAvailable = false)),
                        mobileState = ScreenLoadState.Loading,
                        actionState = null,
                        pick = null,
                        bottomContentPadding = 16.dp,
                        onPick = {},
                        onServerTranslationChange = {},
                        onLocaleChange = {},
                        onRetry = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("Date & time").assertIsDisplayed()
        onNodeWithText("Translation mode").assertDoesNotExist()
        onNodeWithText("Translation target").assertDoesNotExist()
        onNodeWithText("Default view").assertDoesNotExist()
    }

    @Test
    fun showsTranslationCardWhenProviderAvailable() = runRobolectricComposeUiTest {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    SettingsLanguageRegionContent(
                        state = ScreenLoadState.Content(sampleSnapshot(translationAvailable = true)),
                        mobileState = ScreenLoadState.Loading,
                        actionState = null,
                        pick = null,
                        bottomContentPadding = 16.dp,
                        onPick = {},
                        onServerTranslationChange = {},
                        onLocaleChange = {},
                        onRetry = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("Translation mode").assertIsDisplayed()
        onNodeWithText("Translation target").assertExists()
        onNodeWithText("Default view").assertExists()
    }

    private fun sampleSnapshot(translationAvailable: Boolean): SettingsLanguageRegionSnapshot =
        SettingsLanguageRegionSnapshot(
            serverTranslation =
                SettingsMobileToggleSnapshot(
                    enabled = translationAvailable,
                    available = translationAvailable,
                    statusLabel = if (translationAvailable) "Enabled" else "Unavailable",
                    detail = "",
                ),
            autoTranslation =
                SettingsMobileToggleSnapshot(
                    enabled = translationAvailable,
                    available = translationAvailable,
                    statusLabel = if (translationAvailable) "Enabled" else "Provider unavailable",
                    detail = "",
                ),
            browserLanguage =
                SettingsMobileSelectionSnapshot(
                    selectedKey = "en",
                    selectedLabel = "English",
                    statusLabel = "English",
                    detail = "",
                    options = listOf(SettingsMobileSelectionOptionSnapshot("en", "English")),
                ),
            timezone =
                SettingsMobileSelectionSnapshot(
                    selectedKey = "UTC",
                    selectedLabel = "UTC",
                    statusLabel = "UTC",
                    detail = "",
                    options = listOf(SettingsMobileSelectionOptionSnapshot("UTC", "UTC")),
                ),
            timeFormat =
                SettingsMobileSelectionSnapshot(
                    selectedKey = "24h",
                    selectedLabel = "24-hour",
                    statusLabel = "24-hour",
                    detail = "",
                    options =
                        listOf(
                            SettingsMobileSelectionOptionSnapshot("12h", "12-hour"),
                            SettingsMobileSelectionOptionSnapshot("24h", "24-hour"),
                        ),
                ),
            translationAvailable = translationAvailable,
        )
}
