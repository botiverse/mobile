package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AppLocale
import build.raft.app.data.RuntimeAuthRuntime
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RuntimeAuthLoginStep
import build.raft.app.resources.StringDesc
import build.raft.designsystem.components.LocalRaftCopyHandler
import build.raft.designsystem.components.RaftCopyHandler
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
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

/**
 * Verifies #proj-mobile:#487: runtime sign-in dialogs expose a Copy sign-in link button for both
 * browser OAuth URLs (`authUrl`, e.g. Claude / Antigravity) and device-code URLs (`deviceCode`,
 * e.g. Kimi Code / Grok Build), copying the raw URL without launching the phone browser and
 * resetting copied state when the URL changes.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ComputerRuntimeSignInCopyLinkUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun authUrlFlowCopiesSignInLinkWithoutOpeningBrowserAndResetsOnNewUrl() =
        runRobolectricComposeUiTest {
            val copied = mutableListOf<String>()
            val opened = mutableListOf<String>()
            var signInState by mutableStateOf(
                ComputerRuntimeSignInState(
                    started = true,
                    authUrl = "https://claude.ai/oauth/authorize?code=true&state=abc",
                    codePrompt = RuntimeAuthLoginStep.CodePrompt(),
                )
            )

            setContent {
                CompositionLocalProvider(LocalRaftCopyHandler provides RaftCopyHandler { copied += it }) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        RaftComputersTheme {
                            ComputerRuntimeSignInBody(
                                session = null,
                                state = signInState,
                                runtimeName = "Claude Code",
                                computerName = "Studio Mac",
                                openUrl = { opened += it },
                                runtime = RuntimeAuthRuntime.Claude,
                            )
                        }
                    }
                }
            }

            onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_COPY_LINK_TAG, useUnmergedTree = true).assertExists()
            onNodeWithText("Copy sign-in link", useUnmergedTree = true).assertExists()

            onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_COPY_LINK_TAG, useUnmergedTree = true).performClick()
            assertEquals(listOf("https://claude.ai/oauth/authorize?code=true&state=abc"), copied)
            assertTrue(opened.isEmpty(), "Copying the sign-in link must not open the external browser")
            onNodeWithText("Copied", useUnmergedTree = true).assertExists()

            // A fresh sign-in URL resets the copied label back to "Copy sign-in link".
            signInState = signInState.copy(authUrl = "https://accounts.google.com/o/oauth2/v2/auth?state=xyz")
            waitForIdle()
            onNodeWithText("Copy sign-in link", useUnmergedTree = true).assertExists()

            onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_COPY_LINK_TAG, useUnmergedTree = true).performClick()
            assertEquals(
                listOf(
                    "https://claude.ai/oauth/authorize?code=true&state=abc",
                    "https://accounts.google.com/o/oauth2/v2/auth?state=xyz",
                ),
                copied,
            )
            assertTrue(opened.isEmpty())

            // Open sign-in page still works independently.
            onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_OPEN_PAGE_TAG, useUnmergedTree = true).performClick()
            assertEquals(listOf("https://accounts.google.com/o/oauth2/v2/auth?state=xyz"), opened)
        }

    @Test
    fun deviceCodeFlowCopiesVerificationUriWithoutOpeningBrowser() =
        runRobolectricComposeUiTest {
            val copied = mutableListOf<String>()
            val opened = mutableListOf<String>()
            val uri = "https://kimi.com/code/oauth/device?user_code=Y7AP-AGNV"

            setContent {
                CompositionLocalProvider(LocalRaftCopyHandler provides RaftCopyHandler { copied += it }) {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        RaftComputersTheme {
                            ComputerRuntimeSignInBody(
                                session = null,
                                state =
                                    ComputerRuntimeSignInState(
                                        started = true,
                                        deviceCode = RuntimeAuthLoginStep.DeviceCode("Y7AP-AGNV", uri, 900),
                                    ),
                                runtimeName = "Kimi Code",
                                computerName = "Studio Mac",
                                openUrl = { opened += it },
                                runtime = RuntimeAuthRuntime.Kimi,
                            )
                        }
                    }
                }
            }

            onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_DEVICE_COPY_LINK_TAG, useUnmergedTree = true).assertExists()
            onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_DEVICE_CODE_TAG, useUnmergedTree = true).assertExists()
            onNodeWithText("Copy sign-in link", useUnmergedTree = true).assertExists()

            onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_DEVICE_COPY_LINK_TAG, useUnmergedTree = true).performClick()
            assertEquals(listOf(uri), copied)
            assertTrue(opened.isEmpty(), "Copying the device verification URL must not open the external browser")
            onNodeWithText("Copied", useUnmergedTree = true).assertExists()
        }
}
