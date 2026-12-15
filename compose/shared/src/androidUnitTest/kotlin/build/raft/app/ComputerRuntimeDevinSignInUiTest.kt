package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AppLocale
import build.raft.app.data.RuntimeAuthCall
import build.raft.app.data.RuntimeAuthLoginRegion
import build.raft.app.data.RuntimeAuthLogoutResult
import build.raft.app.data.RuntimeAuthProviderConnectResult
import build.raft.app.data.RuntimeAuthProvidersResult
import build.raft.app.data.RuntimeAuthRequestError
import build.raft.app.data.RuntimeAuthRuntime
import build.raft.app.data.RuntimeAuthView
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RuntimeAuthLoginOutcome
import build.raft.app.model.RuntimeAuthLoginResultPushed
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Verifies #wg-mobile-sync:#538 (slock#19203): Devin CLI sign-in dialog renders the stale-credential
 * guidance and explicit Sign out button on `not_logged_in`, surfaces sign-out failure without hiding
 * the recovery button, and transitions to the signed-out info banner once Sign out succeeds.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ComputerRuntimeDevinSignInUiTest {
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
    fun notLoggedInShowsDevinGuidanceAndExplicitSignOutRecovery() =
        runRobolectricComposeUiTest {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            try {
                val ops =
                    FakeDevinOps(
                        logoutResults =
                            ArrayDeque(
                                listOf(
                                    RuntimeAuthCall.Refused(RuntimeAuthRequestError(status = 500, code = null)),
                                    RuntimeAuthCall.Done(RuntimeAuthLogoutResult.LoggedOut),
                                )
                            )
                    )
                val session =
                    ComputerRuntimeSignInSession(
                        serverId = "s1",
                        machineId = "m1",
                        runtime = RuntimeAuthRuntime.Devin,
                        provider = null,
                        ops = ops,
                        scope = scope,
                    )
                session.open()
                session.onRealtime(
                    RuntimeAuthLoginResultPushed(
                        serverId = "s1",
                        machineId = "m1",
                        runtime = "devin",
                        loginId = "rtl_devin_ui_0001",
                        result = RuntimeAuthLoginOutcome.Failed("not_logged_in"),
                    )
                )

                setContent {
                    RaftTheme(appearance = RaftAppearance.Light) {
                        RaftComputersTheme {
                            ComputerRuntimeSignInDialog(
                                session = session,
                                runtimeName = "Devin CLI",
                                computerName = "Studio Mac",
                                openUrl = {},
                                onClose = {},
                            )
                        }
                    }
                }

                waitForIdle()
                onNodeWithTag(COMPUTER_RUNTIME_AUTH_FAILURE_TAG, useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("Sign out first to clear the old account", substring = true, useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("Studio Mac", substring = true, useUnmergedTree = true).assertIsDisplayed()
                onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_EXPLICIT_SIGN_OUT_TAG, useUnmergedTree = true).assertIsDisplayed()
                assertEquals(0, ops.logoutCount, "must not auto-logout on not_logged_in")

                // First Sign out fails: warning caption appears and Sign out remains tappable.
                onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_EXPLICIT_SIGN_OUT_TAG, useUnmergedTree = true).performClick()
                waitForIdle()
                assertEquals(1, ops.logoutCount)
                onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_EXPLICIT_SIGN_OUT_FAILED_TAG, useUnmergedTree = true).assertIsDisplayed()
                onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_EXPLICIT_SIGN_OUT_TAG, useUnmergedTree = true).assertIsDisplayed()

                // Second Sign out succeeds: banner switches to signed-out retry copy and Sign out disappears.
                onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_EXPLICIT_SIGN_OUT_TAG, useUnmergedTree = true).performClick()
                waitForIdle()
                assertEquals(2, ops.logoutCount)
                onNodeWithText("Signed out of Devin CLI on Studio Mac", substring = true, useUnmergedTree = true).assertIsDisplayed()
                onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_EXPLICIT_SIGN_OUT_TAG, useUnmergedTree = true).assertDoesNotExist()
                onNodeWithTag(COMPUTER_RUNTIME_SIGN_IN_EXPLICIT_SIGN_OUT_FAILED_TAG, useUnmergedTree = true).assertDoesNotExist()
            } finally {
                scope.cancel()
            }
        }

    private class FakeDevinOps(
        private val logoutResults: ArrayDeque<RuntimeAuthCall<RuntimeAuthLogoutResult>>,
    ) : ComputerRuntimeAuthOps {
        var logoutCount = 0

        override suspend fun view(force: Boolean): RuntimeAuthView? = null

        override suspend fun invalidate() = Unit

        override suspend fun startLogin(
            runtime: RuntimeAuthRuntime,
            region: RuntimeAuthLoginRegion?,
            providerId: String?,
            oauthMethod: String?,
        ): RuntimeAuthCall<String> = RuntimeAuthCall.Done("rtl_devin_ui_0001")

        override suspend fun submitCode(runtime: RuntimeAuthRuntime, loginId: String, code: String): RuntimeAuthCall<Unit> =
            RuntimeAuthCall.Done(Unit)

        override fun cancelLogin(runtime: RuntimeAuthRuntime, loginId: String) = Unit

        override suspend fun logout(runtime: RuntimeAuthRuntime, providerId: String?): RuntimeAuthCall<RuntimeAuthLogoutResult> {
            logoutCount += 1
            return logoutResults.removeFirst()
        }

        override suspend fun providers(runtime: RuntimeAuthRuntime): RuntimeAuthCall<RuntimeAuthProvidersResult> =
            RuntimeAuthCall.Done(RuntimeAuthProvidersResult.Listed(emptyList()))

        override suspend fun connect(
            runtime: RuntimeAuthRuntime,
            providerId: String,
            apiKey: String,
            baseUrl: String?,
            modelIds: List<String>?,
        ): RuntimeAuthCall<RuntimeAuthProviderConnectResult> =
            RuntimeAuthCall.Done(RuntimeAuthProviderConnectResult.Connected)
    }
}
