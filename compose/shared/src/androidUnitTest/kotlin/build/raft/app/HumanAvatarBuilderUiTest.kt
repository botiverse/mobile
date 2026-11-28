package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.settings.HumanAvatarBuilderDialog
import build.raft.app.settings.HumanAvatarBuilderDialogTag
import build.raft.app.settings.HumanAvatarBuilderErrorTag
import build.raft.app.settings.HumanAvatarBuilderReplacesPhotoTag
import build.raft.app.settings.HumanAvatarBuilderShuffleTag
import build.raft.app.settings.HumanAvatarBuilderTab
import build.raft.app.settings.HumanAvatarEditTriggerTag
import build.raft.app.settings.RaftSettingsAccountPayload
import build.raft.app.settings.RaftSettingsAccountProfile
import build.raft.app.settings.SettingsAccountContent
import build.raft.app.settings.SettingsHumanAvatarBuilderUi
import build.raft.app.settings.humanAvatarBuilderOptionTag
import build.raft.app.settings.humanAvatarBuilderTabTag
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class HumanAvatarBuilderUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        build.raft.app.image.raftInstallImageLoader()
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun builderOpensOverStoredLookDisablesSaveUntilChangedAndPersistsChosenRecipe() = runRobolectricComposeUiTest {
        var open by mutableStateOf(true)
        var savedRecipe: RaftHumanPixelAvatarRecipe? = null
        var onSavedCalled = false
        val storedUrl = "pixel-human:v1:yellow.2.short.ink.wink.cap.none"

        setContent {
            RaftDesignSystemTheme {
                Box(Modifier.fillMaxSize()) {
                    if (open) {
                        HumanAvatarBuilderDialog(
                            avatarUrl = storedUrl,
                            onDismiss = { open = false },
                            onSave = { recipe ->
                                savedRecipe = recipe
                                true
                            },
                            onSaved = { onSavedCalled = true },
                        )
                    }
                }
            }
        }

        onNodeWithTag(HumanAvatarBuilderDialogTag).assertIsDisplayed()
        onNodeWithText("Save").assertIsNotEnabled()
        assertEquals(0, onAllNodesWithTag(HumanAvatarBuilderReplacesPhotoTag).fetchSemanticsNodes().size)

        onNodeWithTag(humanAvatarBuilderOptionTag(RaftHumanPixelAvatarField.Background, "sky")).performClick()
        onNodeWithTag(humanAvatarBuilderTabTag(HumanAvatarBuilderTab.Hair)).performClick()
        onNodeWithTag(humanAvatarBuilderOptionTag(RaftHumanPixelAvatarField.Hair, "curly")).performClick()
        onNodeWithTag(humanAvatarBuilderOptionTag(RaftHumanPixelAvatarField.HairColor, "ginger")).performClick()
        onNodeWithTag(humanAvatarBuilderTabTag(HumanAvatarBuilderTab.Accessories)).performClick()
        onNodeWithTag(humanAvatarBuilderOptionTag(RaftHumanPixelAvatarField.Face, "glasses")).performClick()

        onNodeWithText("Save").assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(
            RaftHumanPixelAvatarRecipe(
                background = "sky",
                skin = "2",
                hair = "curly",
                hairColor = "ginger",
                expression = "wink",
                head = "cap",
                face = "glasses",
            ),
            savedRecipe,
        )
        assertTrue(onSavedCalled)
        assertEquals(0, onAllNodesWithTag(HumanAvatarBuilderDialogTag).fetchSemanticsNodes().size)
    }

    @Test
    fun builderOverUploadedPhotoShowsReplacesBannerAndRecoversFromFailedSave() = runRobolectricComposeUiTest {
        var open by mutableStateOf(true)
        var failNextSave = true
        var attempts = 0
        val shuffledRecipe =
            RaftHumanPixelAvatarRecipe(
                background = "mint",
                skin = "4",
                hair = "bun",
                hairColor = "blonde",
                expression = "happy",
                head = "none",
                face = "glasses",
            )

        setContent {
            RaftDesignSystemTheme {
                Box(Modifier.fillMaxSize()) {
                    if (open) {
                        HumanAvatarBuilderDialog(
                            avatarUrl = "/api/avatars/users/0123456789abcdef.webp",
                            onDismiss = { open = false },
                            onSave = {
                                attempts += 1
                                !failNextSave
                            },
                            randomRecipe = { shuffledRecipe },
                        )
                    }
                }
            }
        }

        onNodeWithTag(HumanAvatarBuilderReplacesPhotoTag).assertIsDisplayed()
        onNodeWithText("Save").assertIsEnabled().performClick()
        waitForIdle()

        // Failed save keeps dialog open and surfaces warning banner.
        assertEquals(1, attempts)
        onNodeWithTag(HumanAvatarBuilderDialogTag).assertIsDisplayed()
        onNodeWithTag(HumanAvatarBuilderErrorTag).assertIsDisplayed()

        // Shuffling clears the failed-save banner.
        onNodeWithTag(HumanAvatarBuilderShuffleTag).performClick()
        waitForIdle()
        assertEquals(0, onAllNodesWithTag(HumanAvatarBuilderErrorTag).fetchSemanticsNodes().size)

        // Retrying save closes the dialog.
        failNextSave = false
        onNodeWithText("Save").performClick()
        waitForIdle()
        assertEquals(2, attempts)
        assertEquals(0, onAllNodesWithTag(HumanAvatarBuilderDialogTag).fetchSemanticsNodes().size)
    }

    @Test
    fun settingsAccountAvatarOpensEditMenuWithUploadAndBuildWhenFlagEnabled() = runRobolectricComposeUiTest {
        var uploaded = false
        var savedRecipe: RaftHumanPixelAvatarRecipe? = null
        val payload =
            RaftSettingsAccountPayload(
                instanceId = "test-account",
                profile =
                    RaftSettingsAccountProfile(
                        displayName = "Alice",
                        handle = "alice",
                        email = "alice@example.com",
                        avatarLabel = "AL",
                        avatarUrl = null,
                        verified = true,
                    ),
            )

        setContent {
            RaftDesignSystemTheme {
                SettingsAccountContent(
                    payload = payload,
                    applyTopSafeArea = false,
                    humanAvatarBuilder =
                        SettingsHumanAvatarBuilderUi(
                            onSaveRecipe = { recipe ->
                                savedRecipe = recipe
                                true
                            },
                        ),
                    onEvent = { action, _ ->
                        if (action == "uploadAvatar") uploaded = true
                    },
                )
            }
        }

        onNodeWithTag(HumanAvatarEditTriggerTag).assertIsDisplayed().performClick()
        onNodeWithText("Upload a photo").assertIsDisplayed()
        onNodeWithText("Build an avatar").assertIsDisplayed().performClick()

        onNodeWithTag(HumanAvatarBuilderDialogTag).assertIsDisplayed()
        onNodeWithText("Save").assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(DefaultRaftHumanPixelAvatarRecipe, savedRecipe)
        assertEquals(false, uploaded)
    }
}
