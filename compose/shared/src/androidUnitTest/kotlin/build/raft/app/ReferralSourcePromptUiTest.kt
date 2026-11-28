package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import build.raft.app.data.AppLocale
import build.raft.app.data.ReferralSourceOption
import build.raft.app.data.ReferralSourcePromptAction
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h900dp")
class ReferralSourcePromptUiTest {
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

    @Test
    fun submitDisabledUntilSelectionRevealsOtherInputAndTriggersActions() = runRobolectricComposeUiTest {
        val submitted = mutableListOf<Pair<ReferralSourceOption, String?>>()
        var skipped = 0
        var dismissed = 0

        setContent {
            MigrationFixtureHost {
                ReferralSourcePromptCard(
                    activeAction = null,
                    saveFailed = false,
                    isWideLayout = false,
                    onNotNow = { dismissed++ },
                    onSkip = { skipped++ },
                    onSubmit = { src, text -> submitted += src to text },
                )
            }
        }

        onNodeWithTag(ReferralSourcePromptTags.Card).assertIsDisplayed()
        onNodeWithText("How did you hear about Raft?").assertIsDisplayed()
        onNodeWithTag(ReferralSourcePromptTags.Submit).assertIsNotEnabled()
        onAllNodesWithTag(ReferralSourcePromptTags.OtherInput).assertCountEquals(0)

        onNodeWithTag(ReferralSourcePromptTags.option(ReferralSourceOption.Other)).performClick()
        onNodeWithTag(ReferralSourcePromptTags.OtherInput).assertIsDisplayed().performTextInput("Meetup")
        onNodeWithTag(ReferralSourcePromptTags.Submit).assertIsEnabled().performClick()
        onNodeWithTag(ReferralSourcePromptTags.Skip).performClick()
        onNodeWithTag(ReferralSourcePromptTags.Close).performClick()

        runOnIdle {
            assertEquals(listOf<Pair<ReferralSourceOption, String?>>(ReferralSourceOption.Other to "Meetup"), submitted)
            assertEquals(1, skipped)
            assertEquals(1, dismissed)
        }
    }

    @Test
    fun savingStateDisablesSubmitAndSkipKeepsNotNowEnabledAndClearsFailureOnNewChoice() = runRobolectricComposeUiTest {
        var clearedFailure = 0
        var dismissed = 0

        setContent {
            MigrationFixtureHost {
                ReferralSourcePromptCard(
                    activeAction = ReferralSourcePromptAction.Submitting,
                    saveFailed = true,
                    isWideLayout = true,
                    onClearSaveFailure = { clearedFailure++ },
                    onNotNow = { dismissed++ },
                    onSkip = {},
                    onSubmit = { _, _ -> },
                )
            }
        }

        onNodeWithTag(ReferralSourcePromptTags.ErrorBanner).assertIsDisplayed()
        onNodeWithText("Couldn't save your answers. Try again.").assertIsDisplayed()
        onNodeWithText("Saving…").assertIsDisplayed()
        onNodeWithTag(ReferralSourcePromptTags.Submit).assertIsNotEnabled()
        onNodeWithTag(ReferralSourcePromptTags.Skip).assertIsNotEnabled()
        onNodeWithTag(ReferralSourcePromptTags.Close).assertIsEnabled().performClick()

        runOnIdle {
            assertEquals(1, dismissed)
            assertEquals(0, clearedFailure)
        }
    }

    @Test
    fun selectingNewOptionAfterFailureClearsWarningBannerCallback() = runRobolectricComposeUiTest {
        var clearedFailure = 0

        setContent {
            MigrationFixtureHost {
                ReferralSourcePromptCard(
                    activeAction = null,
                    saveFailed = true,
                    isWideLayout = false,
                    onClearSaveFailure = { clearedFailure++ },
                    onNotNow = {},
                    onSkip = {},
                    onSubmit = { _, _ -> },
                )
            }
        }

        onNodeWithTag(ReferralSourcePromptTags.ErrorBanner).assertIsDisplayed()
        onNodeWithTag(ReferralSourcePromptTags.option(ReferralSourceOption.Search)).performClick()
        runOnIdle { assertEquals(1, clearedFailure) }
    }
}
