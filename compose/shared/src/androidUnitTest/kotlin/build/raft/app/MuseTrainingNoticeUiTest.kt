package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.BundledRuntimeCatalog
import build.raft.app.data.RuntimeAuthAvailability
import build.raft.app.data.RuntimeAuthRuntime
import build.raft.app.data.RuntimeAuthStatus
import build.raft.app.data.RuntimeAuthView
import build.raft.app.data.RuntimeCatalogSource
import build.raft.app.data.bundledRuntimeEntry
import build.raft.app.model.RuntimeAuthAccountLabel
import build.raft.app.resources.Res
import build.raft.app.resources.runtime_muse_training_notice
import build.raft.app.resources.runtime_muse_training_notice_local_off
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI parity tests for Meta Muse Code (`botiverse/slock#18622`, `#wg-mobile-sync:#494`):
 * - `museTrainingNoticeResource` always selects the default Meta training notice for `null` / `true`
 *   and appends the local-off note only when `trainingOptIn == false`.
 * - `MuseTrainingNotice` renders in the runtime picker, sign-in dialog, and Computer runtime card
 *   whenever Muse Code is selected/inspected, and never for other runtimes.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h1400dp")
class MuseTrainingNoticeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun trainingNoticeResourceNeverHidesAndOnlyAppendsLocalOffWhenFalse() {
        assertEquals(Res.string.runtime_muse_training_notice, museTrainingNoticeResource(null))
        assertEquals(Res.string.runtime_muse_training_notice, museTrainingNoticeResource(true))
        assertEquals(Res.string.runtime_muse_training_notice_local_off, museTrainingNoticeResource(false))
    }

    @Test
    fun runtimePickerShowsMuseTrainingNoticeOnlyWhenMuseIsSelected() =
        runRobolectricComposeUiTest {
            val museEntry = checkNotNull(bundledRuntimeEntry("muse"))
            val catalog =
                BundledRuntimeCatalog.copy(
                    catalogVersion = 2,
                    runtimes = BundledRuntimeCatalog.runtimes + museEntry,
                    source = RuntimeCatalogSource.Server,
                )
            var selectedRuntime by mutableStateOf("muse")
            setContent {
                RaftDesignSystemTheme {
                    RuntimeFormV2RuntimeSection(
                        runtime = selectedRuntime,
                        onRuntimeChange = { selectedRuntime = it },
                        machineRuntimeIds = listOf("codex", "muse"),
                        runtimeAvailabilityError = null,
                        enabled = true,
                        catalog = catalog,
                    ) {}
                }
            }
            waitForIdle()
            onNodeWithTag(MUSE_TRAINING_NOTICE_TAG).assertIsDisplayed()
            onNode(
                hasAnyAncestor(hasTestTag(MUSE_TRAINING_NOTICE_TAG)) and
                    hasText("Meta uses your code and context for training", substring = true),
            ).assertIsDisplayed()
            onNodeWithText("turned off locally on this Computer", substring = true).assertDoesNotExist()

            runOnIdle { selectedRuntime = "codex" }
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(MUSE_TRAINING_NOTICE_TAG).fetchSemanticsNodes().size)
        }

    @Test
    fun signInDialogRendersMuseNoticeAndAppendsLocalOffWhenFalse() =
        runRobolectricComposeUiTest {
            var signInAccount by mutableStateOf<RuntimeAuthAccountLabel?>(null)
            var signInRuntime by mutableStateOf(RuntimeAuthRuntime.Muse)

            setContent {
                RaftDesignSystemTheme {
                    Column {
                        ComputerRuntimeSignInBody(
                            session = null,
                            state = ComputerRuntimeSignInState(done = signInAccount != null, account = signInAccount),
                            runtimeName = if (signInRuntime == RuntimeAuthRuntime.Muse) "Muse Code" else "Codex CLI",
                            computerName = "dev-box",
                            openUrl = {},
                            runtime = signInRuntime,
                            provider = null,
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithTag(MUSE_TRAINING_NOTICE_TAG).assertIsDisplayed()
            onNode(
                hasAnyAncestor(hasTestTag(MUSE_TRAINING_NOTICE_TAG)) and
                    hasText("Meta uses your code and context for training", substring = true),
            ).assertIsDisplayed()
            onNodeWithText("turned off locally on this Computer", substring = true).assertDoesNotExist()

            runOnIdle { signInAccount = RuntimeAuthAccountLabel(methodLabel = "accountLogin", trainingOptIn = false) }
            waitForIdle()
            onNodeWithTag(MUSE_TRAINING_NOTICE_TAG).assertIsDisplayed()
            onNode(
                hasAnyAncestor(hasTestTag(MUSE_TRAINING_NOTICE_TAG)) and
                    hasText("turned off locally on this Computer", substring = true),
            ).assertIsDisplayed()

            runOnIdle { signInRuntime = RuntimeAuthRuntime.Codex }
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(MUSE_TRAINING_NOTICE_TAG).fetchSemanticsNodes().size)
        }

    @Test
    fun computerCardRendersMuseNoticeAndAppendsLocalOffWhenFalse() =
        runRobolectricComposeUiTest {
            var cardRuntime by mutableStateOf(RuntimeAuthRuntime.Muse)
            var cardStatus by mutableStateOf<RuntimeAuthStatus>(RuntimeAuthStatus.LoggedOut())

            setContent {
                RaftDesignSystemTheme {
                    val view =
                        RuntimeAuthView(
                            canAct = true,
                            availability = RuntimeAuthAvailability.Ok,
                            status = mapOf(cardRuntime to cardStatus),
                            runtimes = listOf(cardRuntime),
                            logoutRuntimes = listOf(cardRuntime),
                        )
                    Column {
                        ComputerRuntimeAuthOnlyCard(
                            runtimeName = if (cardRuntime == RuntimeAuthRuntime.Muse) "Muse Code" else "Codex CLI",
                            runtimeVersion = "0.1.0",
                            auth = ComputerRuntimeAuthCardState(cardRuntime.wire, cardRuntime, view),
                            onClose = null,
                            onSignIn = {},
                            onSignOut = {},
                            onSignOutProvider = {},
                            runtimeId = cardRuntime.wire,
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithTag(MUSE_TRAINING_NOTICE_TAG).assertIsDisplayed()
            onNode(
                hasAnyAncestor(hasTestTag(MUSE_TRAINING_NOTICE_TAG)) and
                    hasText("Meta uses your code and context for training", substring = true),
            ).assertIsDisplayed()
            onNodeWithText("turned off locally on this Computer", substring = true).assertDoesNotExist()

            runOnIdle {
                cardStatus = RuntimeAuthStatus.LoggedIn(RuntimeAuthAccountLabel(methodLabel = "accountLogin", trainingOptIn = false))
            }
            waitForIdle()
            onNodeWithTag(MUSE_TRAINING_NOTICE_TAG).assertIsDisplayed()
            onNode(
                hasAnyAncestor(hasTestTag(MUSE_TRAINING_NOTICE_TAG)) and
                    hasText("turned off locally on this Computer", substring = true),
            ).assertIsDisplayed()

            runOnIdle {
                cardRuntime = RuntimeAuthRuntime.Codex
                cardStatus = RuntimeAuthStatus.LoggedOut()
            }
            waitForIdle()
            assertEquals(0, onAllNodesWithTag(MUSE_TRAINING_NOTICE_TAG).fetchSemanticsNodes().size)
        }
}
