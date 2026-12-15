package build.raft.app

import androidx.compose.ui.text.LinkAnnotation
import build.raft.app.data.PI_GOOGLE_AI_ULTRA_PROVIDER_ID
import build.raft.app.data.RUNTIME_AUTH_PASTED_CODE_MAX_LENGTH
import build.raft.app.data.RuntimeAuthAction
import build.raft.app.data.RuntimeAuthAvailability
import build.raft.app.data.RuntimeAuthCall
import build.raft.app.data.RuntimeAuthLoginRegion
import build.raft.app.data.RuntimeAuthLogoutResult
import build.raft.app.data.RuntimeAuthProvider
import build.raft.app.data.RuntimeAuthProviderConnectResult
import build.raft.app.data.RuntimeAuthProviderEndpoint
import build.raft.app.data.RuntimeAuthProviderEndpointOption
import build.raft.app.data.RuntimeAuthProviderGroup
import build.raft.app.data.RuntimeAuthProvidersResult
import build.raft.app.data.RuntimeAuthRequestError
import build.raft.app.data.RuntimeAuthRuntime
import build.raft.app.data.RuntimeAuthSignedInProvider
import build.raft.app.data.RuntimeAuthStatus
import build.raft.app.data.RuntimeAuthUnavailableReason
import build.raft.app.data.RuntimeAuthView
import build.raft.app.data.RUNTIME_INSTALL_COMMANDS
import build.raft.app.resources.Res
import build.raft.app.resources.settings_computers_runtime_auth_bottega_credentials
import build.raft.app.resources.settings_computers_runtime_auth_dsh_credentials
import build.raft.app.resources.settings_computers_runtime_auth_pi_method_account
import build.raft.app.resources.settings_computers_runtime_auth_pi_method_api_key
import build.raft.app.resources.settings_computers_runtime_auth_pi_method_subscription
import build.raft.app.resources.settings_computers_runtime_auth_pi_signed_in
import build.raft.app.resources.settings_computers_runtime_auth_pi_status_saved_unverified
import build.raft.app.resources.settings_computers_runtime_auth_region_international
import build.raft.app.resources.settings_computers_runtime_auth_region_mainland_china
import build.raft.app.resources.settings_computers_runtime_auth_region_minimax_china
import build.raft.app.resources.settings_computers_runtime_auth_region_minimax_global
import build.raft.app.resources.settings_computers_runtime_auth_signed_in
import build.raft.app.model.RuntimeAuthAccountLabel
import build.raft.app.model.RuntimeAuthLoginEventPushed
import build.raft.app.model.RuntimeAuthLoginOutcome
import build.raft.app.model.RuntimeAuthLoginResultPushed
import build.raft.app.model.RuntimeAuthLoginStep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The runtime card's sign-in, sign-out and Pi Add Provider against web RuntimeSignInDialog.tsx,
 * RuntimeSignOutDialog.tsx, PiSignInDialog.tsx and RuntimeUsageSurface.tsx `runtimeAuthAction`
 * (botiverse/slock staging 853c6998b).
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ComputerRuntimeAuthSessionTest {
    @Test
    fun eventsBeforeTheLoginIdAreReplayedOnlyForThatLogin() = runTest {
        val ops = FakeAuthOps()
        val session = signIn(RuntimeAuthRuntime.Codex, ops)
        session.open()
        runCurrent()
        assertEquals(listOf("start codex region=null provider=null"), ops.calls)
        // Arrive while the start request is still out.
        session.onRealtime(event(OTHER_LOGIN, RuntimeAuthLoginStep.Info("someone else's")))
        session.onRealtime(event(LOGIN, RuntimeAuthLoginStep.DeviceCode("ABCD-1234", "https://auth.openai.com/codex/device", 900)))
        session.onRealtime(event(LOGIN, RuntimeAuthLoginStep.Info("wrong computer"), machineId = "m2"))
        ops.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        val state = session.state
        assertTrue(state.started)
        assertEquals("ABCD-1234", state.deviceCode?.userCode)
        assertNull(state.info, "another login's and another Computer's events are dropped")
        session.onRealtime(result(LOGIN, RuntimeAuthLoginOutcome.LoggedIn(RuntimeAuthAccountLabel(maskedLabel = "a***@x.com"))))
        runCurrent()
        assertTrue(session.state.done)
        assertEquals("a***@x.com", session.state.account?.text)
        assertTrue("invalidate" in ops.calls, "the card reads the new status")
        session.close()
        runCurrent()
        assertTrue(ops.calls.none { it.startsWith("cancel") }, "an ended login is not cancelled")
    }

    @Test
    fun minimaxCodeSignInPreselectsGlobalRegionWhileKimiStartsUnselected() = runTest {
        val kimiOps = FakeAuthOps()
        val kimi = signIn(RuntimeAuthRuntime.Kimi, kimiOps)
        kimi.open()
        runCurrent()
        assertTrue(kimi.state.choosingRegion)
        assertNull(kimi.state.region, "Kimi has no preselected region")
        assertTrue(kimiOps.calls.isEmpty())

        val defaultOps = FakeAuthOps()
        val minimaxDefault = signIn(RuntimeAuthRuntime.MinimaxCode, defaultOps)
        minimaxDefault.open()
        runCurrent()
        assertTrue(minimaxDefault.state.choosingRegion)
        assertEquals(RuntimeAuthLoginRegion.Global, minimaxDefault.state.region, "MiniMax Code preselects Global")
        assertTrue(defaultOps.calls.isEmpty(), "does not start before Continue")
        minimaxDefault.continueWithRegion()
        runCurrent()
        assertEquals(listOf("start minimax-code region=global provider=null"), defaultOps.calls)
        defaultOps.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        minimaxDefault.close()
        runCurrent()

        val chinaOps = FakeAuthOps()
        val minimaxChina = signIn(RuntimeAuthRuntime.MinimaxCode, chinaOps)
        minimaxChina.open()
        minimaxChina.chooseRegion(RuntimeAuthLoginRegion.MainlandCn)
        assertEquals(RuntimeAuthLoginRegion.MainlandCn, minimaxChina.state.region)
        minimaxChina.continueWithRegion()
        runCurrent()
        assertEquals(listOf("start minimax-code region=mainland-cn provider=null"), chinaOps.calls)
        minimaxChina.retry()
        runCurrent()
        assertEquals(
            listOf("start minimax-code region=mainland-cn provider=null", "start minimax-code region=mainland-cn provider=null"),
            chinaOps.calls,
            "Try Again keeps the chosen region",
        )
        chinaOps.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        minimaxChina.close()
        runCurrent()
    }

    @Test
    fun closingCancelsARunningLoginAndOneThatStartsAfterward() = runTest {
        val ops = FakeAuthOps()
        val running = signIn(RuntimeAuthRuntime.Claude, ops)
        running.open()
        ops.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        running.close()
        runCurrent()
        assertEquals("cancel claude $LOGIN", ops.calls.last())

        val late = FakeAuthOps()
        val closedEarly = signIn(RuntimeAuthRuntime.Claude, late)
        closedEarly.open()
        runCurrent()
        closedEarly.close()
        late.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        assertEquals("cancel claude $LOGIN", late.calls.last(), "closed while starting: the login began anyway, so it ends")
    }

    /**
     * The card's scope is cancelled as it leaves composition (an account or server switch, the
     * activity recreated, the card scrolled away): the login still ends on the Computer, whether it
     * was running or still starting, instead of holding the runtime for the login's 20 min TTL.
     */
    @Test
    fun leavingThePageEndsTheLoginOnTheComputer() = runTest {
        val running = FakeAuthOps()
        val runningCard = CoroutineScope(coroutineContext + Job())
        val runningSession = ComputerRuntimeSignInSession("s1", "m1", RuntimeAuthRuntime.Codex, provider = null, ops = running, scope = runningCard)
        runningSession.open()
        running.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        runningCard.cancel()
        runningSession.close()
        runCurrent()
        assertEquals("cancel codex $LOGIN", running.calls.last(), "a running login")

        val starting = FakeAuthOps()
        val startingCard = CoroutineScope(coroutineContext + Job())
        val startingSession = ComputerRuntimeSignInSession("s1", "m1", RuntimeAuthRuntime.Codex, provider = null, ops = starting, scope = startingCard)
        startingSession.open()
        runCurrent()
        startingCard.cancel()
        startingSession.close()
        starting.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        assertEquals("cancel codex $LOGIN", starting.calls.last(), "a login whose id arrives after the card left")

        val disposed = FakeAuthOps()
        val disposedCard = CoroutineScope(coroutineContext + Job())
        val controller = ComputerRuntimeAuthController("s1", "m1", "grok", RuntimeAuthRuntime.Grok, disposed, disposedCard)
        controller.openSignIn()
        disposed.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        disposedCard.cancel()
        controller.dispose()
        runCurrent()
        assertEquals("cancel grok $LOGIN", disposed.calls.last(), "the controller's dispose")
    }

    @Test
    fun startRefusalsSayWhetherTryingAgainCanHelp() {
        fun failure(status: Int?, code: String?, runtime: RuntimeAuthRuntime = RuntimeAuthRuntime.Claude) =
            RuntimeAuthRequestError(status, code).signInStartFailure(runtime).let { it.problem to it.retryable }
        assertEquals(ComputerRuntimeAuthProblem.UpgradeRequired to false, failure(409, "computer_upgrade_required"))
        assertEquals(ComputerRuntimeAuthProblem.NotAttached to false, failure(409, "computer_not_attached"))
        assertEquals(ComputerRuntimeAuthProblem.Busy to true, failure(409, "login_in_progress"))
        assertEquals(ComputerRuntimeAuthProblem.PiBusy to true, failure(409, "login_in_progress", RuntimeAuthRuntime.Pi))
        assertEquals(ComputerRuntimeAuthProblem.OpencodeBusy to true, failure(409, "login_in_progress", RuntimeAuthRuntime.Opencode))
        assertEquals(ComputerRuntimeAuthProblem.RateLimited to true, failure(429, "rate_limited"))
        assertEquals(ComputerRuntimeAuthProblem.Forbidden to false, failure(403, null))
        assertEquals(ComputerRuntimeAuthProblem.NotFound to false, failure(404, "runtime_auth_not_offered"))
        assertEquals(ComputerRuntimeAuthProblem.StartFailed to true, failure(500, null))
        assertEquals(
            ComputerRuntimeAuthProblem.InteractionFailed to false,
            RuntimeAuthLoginOutcome.Failed("interaction_failed").signInResultFailure(RuntimeAuthRuntime.Claude)!!.let { it.problem to it.retryable },
        )
        assertEquals(
            ComputerRuntimeAuthProblem.VersionUnsupported,
            RuntimeAuthLoginOutcome.Unsupported("version_unsupported").signInResultFailure(RuntimeAuthRuntime.Claude)?.problem,
        )
        // OpenCode: another way, not a retry; OpenCode 1 says to upgrade to OpenCode 2.
        assertEquals(
            ComputerRuntimeAuthProblem.LoopbackRequired to false,
            RuntimeAuthLoginOutcome.Failed("loopback_required").signInResultFailure(RuntimeAuthRuntime.Opencode)!!.let { it.problem to it.retryable },
        )
        assertEquals(
            ComputerRuntimeAuthProblem.OpencodeVersionUnsupported,
            RuntimeAuthLoginOutcome.Unsupported("version_unsupported").signInResultFailure(RuntimeAuthRuntime.Opencode)?.problem,
        )
        assertEquals(ComputerRuntimeAuthProblem.SignInInProgress, RuntimeAuthLogoutResult.Failed("busy").signOutProblem(RuntimeAuthRuntime.Opencode))
    }

    @Test
    fun aPastedCodeIsSentOnceAndARefusedOneAskedAgain() = runTest {
        val ops = FakeAuthOps()
        val session = signIn(RuntimeAuthRuntime.Claude, ops)
        session.open()
        ops.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        session.onRealtime(event(LOGIN, RuntimeAuthLoginStep.Info("for Codex, not Claude")))
        assertNull(session.state.info, "another runtime's push is dropped")
        session.onRealtime(event(LOGIN, RuntimeAuthLoginStep.AuthUrl("https://claude.ai/oauth/authorize"), runtime = "claude"))
        session.onRealtime(event(LOGIN, RuntimeAuthLoginStep.CodePrompt(), runtime = "claude"))
        assertTrue(!session.state.codeEntered, "Open Sign-in Page leads until a code is pasted")
        session.codeChanged("  code#state \n")
        assertTrue(session.state.codeEntered)
        ops.code = RuntimeAuthCall.Refused(RuntimeAuthRequestError(400, "invalid_code"))
        session.submitCode()
        runCurrent()
        assertEquals(ComputerRuntimeSignInCodeState.Invalid, session.state.codeState)
        assertTrue(session.state.codeRejected)
        assertEquals("code claude $LOGIN code#state", ops.calls.last(), "trimmed")
        ops.code = RuntimeAuthCall.Done(Unit)
        session.submitCode()
        runCurrent()
        assertEquals(ComputerRuntimeSignInCodeState.Sent, session.state.codeState)
        assertEquals("", session.state.code, "a sent code is not kept")
        // The runtime did not take it: it prompts again, and the field says so.
        session.onRealtime(event(LOGIN, RuntimeAuthLoginStep.CodePrompt(retry = true), runtime = "claude"))
        assertTrue(session.state.codeRejected)
    }

    @Test
    fun theCardOffersWhatTheWebOffers() {
        fun action(runtime: RuntimeAuthRuntime, status: RuntimeAuthStatus?, view: RuntimeAuthView = VIEW) =
            ComputerRuntimeAuthCardState(runtime.wire, runtime, view.copy(status = listOfNotNull(status?.let { runtime to it }).toMap())).action()
        assertEquals(ComputerRuntimeAuthAction.SignIn, action(RuntimeAuthRuntime.Codex, null), "not reported yet")
        assertEquals(ComputerRuntimeAuthAction.SignIn, action(RuntimeAuthRuntime.Codex, RuntimeAuthStatus.Unknown))
        assertEquals(ComputerRuntimeAuthAction.SignOut, action(RuntimeAuthRuntime.Grok, RuntimeAuthStatus.LoggedIn()))
        assertNull(action(RuntimeAuthRuntime.Qoder, RuntimeAuthStatus.LoggedIn()), "Qoder has no sign-out")
        assertNull(action(RuntimeAuthRuntime.Antigravity, RuntimeAuthStatus.LoggedIn()), "a Computer that signs Antigravity in but not out")
        // DeepSeek Harness has no sign-in (slock #15549): a missing CLI as for any runtime, else how its key is set, for every viewer.
        val dshNote = ComputerRuntimeAuthAction.CredentialsNote(Res.string.settings_computers_runtime_auth_dsh_credentials)
        assertEquals(dshNote, action(RuntimeAuthRuntime.Dsh, RuntimeAuthStatus.Unknown))
        assertEquals(dshNote, action(RuntimeAuthRuntime.Dsh, null))
        assertEquals(dshNote, action(RuntimeAuthRuntime.Dsh, RuntimeAuthStatus.Unknown, VIEW.copy(canAct = false)), "not only a viewer who may act")
        assertEquals(dshNote, action(RuntimeAuthRuntime.Dsh, null, VIEW.copy(availability = RuntimeAuthAvailability.ComputerUpgradeRequired)), "no sign-in to upgrade for")
        assertEquals(
            ComputerRuntimeAuthAction.Unavailable(RuntimeAuthUnavailableReason.NotInstalled),
            action(RuntimeAuthRuntime.Dsh, RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.NotInstalled)),
        )
        assertTrue(RuntimeAuthRuntime.Dsh.statusOnly)
        assertEquals(RuntimeAuthRuntime.Dsh, RuntimeAuthRuntime.forRaftRuntime("dsh"))
        assertEquals("npm install -g @deepseek-ai/dsh", RUNTIME_INSTALL_COMMANDS["dsh"])
        // Bottega is status-only too (slock #17670): each agent's provider and key are its own, set by Raft.
        val bottegaNote = ComputerRuntimeAuthAction.CredentialsNote(Res.string.settings_computers_runtime_auth_bottega_credentials)
        assertEquals(bottegaNote, action(RuntimeAuthRuntime.Bottega, RuntimeAuthStatus.Unknown))
        assertEquals(bottegaNote, action(RuntimeAuthRuntime.Bottega, RuntimeAuthStatus.Unknown, VIEW.copy(canAct = false)), "not only a viewer who may act")
        assertEquals(
            ComputerRuntimeAuthAction.Unavailable(RuntimeAuthUnavailableReason.NotInstalled),
            action(RuntimeAuthRuntime.Bottega, RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.NotInstalled)),
        )
        assertEquals(
            ComputerRuntimeAuthAction.Unavailable(RuntimeAuthUnavailableReason.VersionUnsupported),
            action(RuntimeAuthRuntime.Bottega, RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.VersionUnsupported)),
        )
        assertTrue(RuntimeAuthRuntime.Bottega.statusOnly)
        assertEquals(RuntimeAuthRuntime.Bottega, RuntimeAuthRuntime.forRaftRuntime("bottega"))
        assertEquals(RuntimeAuthRuntime.Bottega, RuntimeAuthRuntime.fromWire("bottega"))
        // Muse Code (slock #18622): single sign-in + sign-out on the Computer.
        assertFalse(RuntimeAuthRuntime.Muse.statusOnly)
        assertTrue(RuntimeAuthRuntime.Muse.supports(RuntimeAuthAction.Login))
        assertTrue(RuntimeAuthRuntime.Muse.supports(RuntimeAuthAction.Logout))
        assertEquals(RuntimeAuthRuntime.Muse, RuntimeAuthRuntime.forRaftRuntime("muse"))
        assertEquals(RuntimeAuthRuntime.Muse, RuntimeAuthRuntime.fromWire("muse"))
        assertEquals(
            ComputerRuntimeAuthAction.SignIn,
            action(RuntimeAuthRuntime.Muse, RuntimeAuthStatus.LoggedOut(), VIEW.copy(runtimes = listOf(RuntimeAuthRuntime.Muse))),
        )
        assertEquals(
            ComputerRuntimeAuthAction.SignOut,
            action(
                RuntimeAuthRuntime.Muse,
                RuntimeAuthStatus.LoggedIn(RuntimeAuthAccountLabel(methodLabel = "accountLogin", trainingOptIn = false)),
                VIEW.copy(runtimes = listOf(RuntimeAuthRuntime.Muse), logoutRuntimes = listOf(RuntimeAuthRuntime.Muse)),
            ),
        )
        // Devin CLI (slock #19203, OAR 0.155+): app sign-in (auth_url + pasted manual_code) and explicit sign-out on Linux/macOS.
        val devinCapableView =
            VIEW.copy(
                runtimes = VIEW.runtimes.orEmpty() + RuntimeAuthRuntime.Devin,
                logoutRuntimes = VIEW.logoutRuntimes.orEmpty() + RuntimeAuthRuntime.Devin,
            )
        assertEquals(
            ComputerRuntimeAuthAction.SignOut,
            action(
                RuntimeAuthRuntime.Devin,
                RuntimeAuthStatus.LoggedIn(RuntimeAuthAccountLabel(maskedLabel = "a****@example.com", planLabel = "Pro", methodLabel = "Devin")),
                devinCapableView,
            ),
        )
        assertEquals(ComputerRuntimeAuthAction.SignIn, action(RuntimeAuthRuntime.Devin, RuntimeAuthStatus.LoggedOut(), devinCapableView))
        assertEquals(ComputerRuntimeAuthAction.SignIn, action(RuntimeAuthRuntime.Devin, RuntimeAuthStatus.Unknown, devinCapableView))
        assertNull(action(RuntimeAuthRuntime.Devin, RuntimeAuthStatus.Unknown, devinCapableView.copy(canAct = false)))
        assertEquals(
            ComputerRuntimeAuthAction.Caption(notAttached = false),
            action(RuntimeAuthRuntime.Devin, RuntimeAuthStatus.LoggedOut(), VIEW),
            "older Computer without Devin auth capability shows upgrade prompt",
        )
        assertEquals(
            ComputerRuntimeAuthAction.Unavailable(RuntimeAuthUnavailableReason.NotInstalled),
            action(RuntimeAuthRuntime.Devin, RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.NotInstalled), devinCapableView),
        )
        assertEquals(
            ComputerRuntimeAuthAction.Unavailable(RuntimeAuthUnavailableReason.VersionUnsupported),
            action(RuntimeAuthRuntime.Devin, RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.VersionUnsupported), devinCapableView),
        )
        assertNull(runtimeCredentialsNote(RuntimeAuthRuntime.Devin))
        assertFalse(RuntimeAuthRuntime.Devin.statusOnly)
        assertTrue(RuntimeAuthRuntime.Devin.supports(RuntimeAuthAction.Login))
        assertTrue(RuntimeAuthRuntime.Devin.supports(RuntimeAuthAction.Logout))
        assertEquals(RuntimeAuthRuntime.Devin, RuntimeAuthRuntime.forRaftRuntime("devin"))
        assertEquals(RuntimeAuthRuntime.Devin, RuntimeAuthRuntime.fromWire("devin"))
        assertEquals("curl -fsSL https://cli.devin.ai/install.sh | bash", RUNTIME_INSTALL_COMMANDS["devin"])
        // MiniMax Code (slock #18945, #18952): device-code login (Global preselected, or China), no logout, `unknown` once installed.
        assertEquals(
            ComputerRuntimeAuthAction.SignIn,
            action(
                RuntimeAuthRuntime.MinimaxCode,
                RuntimeAuthStatus.Unknown,
                VIEW.copy(runtimes = listOf(RuntimeAuthRuntime.MinimaxCode), logoutRuntimes = emptyList()),
            ),
        )
        assertNull(
            action(
                RuntimeAuthRuntime.MinimaxCode,
                RuntimeAuthStatus.LoggedIn(),
                VIEW.copy(runtimes = listOf(RuntimeAuthRuntime.MinimaxCode), logoutRuntimes = emptyList()),
            ),
            "MiniMax Code has no sign-out",
        )
        assertEquals(
            ComputerRuntimeAuthAction.Unavailable(RuntimeAuthUnavailableReason.NotInstalled),
            action(
                RuntimeAuthRuntime.MinimaxCode,
                RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.NotInstalled),
                VIEW.copy(runtimes = listOf(RuntimeAuthRuntime.MinimaxCode), logoutRuntimes = emptyList()),
            ),
        )
        assertEquals(
            Res.string.settings_computers_runtime_auth_region_minimax_global,
            runtimeAuthLoginRegionLabel(RuntimeAuthRuntime.MinimaxCode, RuntimeAuthLoginRegion.Global),
        )
        assertEquals(
            Res.string.settings_computers_runtime_auth_region_minimax_china,
            runtimeAuthLoginRegionLabel(RuntimeAuthRuntime.MinimaxCode, RuntimeAuthLoginRegion.MainlandCn),
        )
        assertEquals(
            Res.string.settings_computers_runtime_auth_region_mainland_china,
            runtimeAuthLoginRegionLabel(RuntimeAuthRuntime.Kimi, RuntimeAuthLoginRegion.MainlandCn),
        )
        assertEquals(
            Res.string.settings_computers_runtime_auth_region_international,
            runtimeAuthLoginRegionLabel(RuntimeAuthRuntime.Kimi, RuntimeAuthLoginRegion.Global),
        )
        assertEquals(
            ComputerRuntimeAuthAction.Unavailable(RuntimeAuthUnavailableReason.NotInstalled),
            action(RuntimeAuthRuntime.Claude, RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.NotInstalled)),
        )
        assertEquals(ComputerRuntimeAuthAction.AddProvider(primary = true), action(RuntimeAuthRuntime.Pi, RuntimeAuthStatus.LoggedOut()))
        assertEquals(ComputerRuntimeAuthAction.AddProvider(primary = false), action(RuntimeAuthRuntime.Pi, RuntimeAuthStatus.LoggedIn()))
        // Qwen Code: ConnectProvider (pink when unconfigured, quiet when configured), never orange chip, no sign-out.
        assertEquals(RuntimeAuthRuntime.Qwen, computerRuntimeCardAuthRuntime("qwen"))
        assertEquals(ComputerRuntimeAuthAction.ConnectProvider(primary = true), action(RuntimeAuthRuntime.Qwen, RuntimeAuthStatus.LoggedOut()))
        assertEquals(ComputerRuntimeAuthAction.ConnectProvider(primary = true), action(RuntimeAuthRuntime.Qwen, RuntimeAuthStatus.Unknown))
        assertEquals(ComputerRuntimeAuthAction.ConnectProvider(primary = true), action(RuntimeAuthRuntime.Qwen, null))
        assertEquals(ComputerRuntimeAuthAction.ConnectProvider(primary = false), action(RuntimeAuthRuntime.Qwen, RuntimeAuthStatus.LoggedIn()))
        assertEquals(
            ComputerRuntimeAuthAction.Unavailable(RuntimeAuthUnavailableReason.NotInstalled),
            action(RuntimeAuthRuntime.Qwen, RuntimeAuthStatus.Unavailable(RuntimeAuthUnavailableReason.NotInstalled)),
        )
        assertEquals(
            ComputerRuntimeAuthAction.Caption(notAttached = true),
            action(RuntimeAuthRuntime.Qwen, null, VIEW.copy(availability = RuntimeAuthAvailability.ComputerNotAttached)),
        )
        assertEquals(ComputerRuntimeAuthAction.Caption(notAttached = false), action(RuntimeAuthRuntime.Kimi, null), "a Computer that predates Kimi's sign-in")
        assertEquals(
            ComputerRuntimeAuthAction.Caption(notAttached = true),
            action(RuntimeAuthRuntime.Codex, null, VIEW.copy(availability = RuntimeAuthAvailability.ComputerNotAttached)),
        )
        assertNull(action(RuntimeAuthRuntime.Codex, null, VIEW.copy(availability = RuntimeAuthAvailability.ComputerOffline)))
        assertNull(action(RuntimeAuthRuntime.Codex, RuntimeAuthStatus.LoggedOut(), VIEW.copy(canAct = false)), "a viewer who may not act")
        // Signed out turns the chip orange; Pi and Qwen do not.
        assertTrue(ComputerRuntimeAuthCardState("codex", RuntimeAuthRuntime.Codex, VIEW.copy(status = mapOf(RuntimeAuthRuntime.Codex to RuntimeAuthStatus.LoggedOut()))).signedOut)
        assertTrue(!ComputerRuntimeAuthCardState("pi", RuntimeAuthRuntime.Pi, VIEW.copy(status = mapOf(RuntimeAuthRuntime.Pi to RuntimeAuthStatus.LoggedOut()))).signedOut)
        assertTrue(!ComputerRuntimeAuthCardState("qwen", RuntimeAuthRuntime.Qwen, VIEW.copy(status = mapOf(RuntimeAuthRuntime.Qwen to RuntimeAuthStatus.LoggedOut()))).signedOut)
    }

    @Test
    fun qwenProviderConnectSessionValidatesResetsOnBackMapsFieldErrorsAndRefreshesView() = runTest {
        val choiceProvider =
            RuntimeAuthProvider(
                id = "bailian",
                label = "Alibaba Cloud Model Studio",
                group = RuntimeAuthProviderGroup("alibaba", "Alibaba Cloud"),
                configured = true,
                endpoint =
                    RuntimeAuthProviderEndpoint.Choice(
                        listOf(
                            RuntimeAuthProviderEndpointOption("cn", "China", "https://dashscope.aliyuncs.com/compatible-mode/v1"),
                            RuntimeAuthProviderEndpointOption("intl", "International", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"),
                        )
                    ),
            )
        val customProvider =
            RuntimeAuthProvider(
                id = "custom-openai",
                label = "OpenAI-compatible",
                group = RuntimeAuthProviderGroup("custom"),
                endpoint = RuntimeAuthProviderEndpoint.Custom("https://api.example.com/v1"),
                needsModelIds = true,
            )
        val ops =
            FakeAuthOps(
                providers = RuntimeAuthCall.Done(RuntimeAuthProvidersResult.Listed(listOf(choiceProvider, customProvider))),
            )
        val controller = controller(RuntimeAuthRuntime.Qwen, ops)
        controller.openSignIn()
        runCurrent()
        val dialog = assertIs<ComputerRuntimeAuthDialog.ConnectProvider>(controller.dialog)
        val session = dialog.session
        assertEquals(ComputerRuntimeProviderConnectStep.Choose, session.step)
        assertEquals(2, assertIs<ComputerRuntimePiProviderList.Listed>(session.list).providers.size)

        // Choice endpoint provider requires endpoint + apiKey.
        session.choose("bailian")
        session.continueWithChoice()
        assertEquals(ComputerRuntimeProviderConnectStep.Details, session.step)
        assertTrue(!session.ready)
        session.apiKeyChanged("sk-secret-1")
        assertTrue(!session.ready, "choice endpoint still missing")
        session.endpointChanged("intl")
        assertTrue(session.ready)

        // Back resets form + key while keeping chosenId.
        session.back()
        assertEquals(ComputerRuntimeProviderConnectStep.Choose, session.step)
        assertEquals("bailian", session.chosenId)
        assertEquals("", session.apiKey)
        assertNull(session.endpointId)

        // Switch to custom provider requiring baseUrl + model + apiKey.
        session.choose("custom-openai")
        session.continueWithChoice()
        session.baseUrlChanged("bad-url")
        session.modelChanged("qwen3-coder")
        session.apiKeyChanged("sk-secret-2")
        assertTrue(session.ready)

        // 400 field errors map directly to their fields.
        ops.connectResult = RuntimeAuthCall.Refused(RuntimeAuthRequestError(400, "invalid_base_url", TRACE))
        session.connect()
        runCurrent()
        assertEquals(ComputerRuntimeProviderField.BaseUrl, session.fieldError)
        assertNull(session.failure)
        session.baseUrlChanged("https://api.example.com/v1")
        assertNull(session.fieldError)

        ops.connectResult = RuntimeAuthCall.Refused(RuntimeAuthRequestError(400, "invalid_model", TRACE))
        session.connect()
        runCurrent()
        assertEquals(ComputerRuntimeProviderField.Model, session.fieldError)
        session.modelChanged("qwen-coder-plus")
        assertNull(session.fieldError)

        ops.connectResult = RuntimeAuthCall.Refused(RuntimeAuthRequestError(400, "invalid_api_key", TRACE))
        session.connect()
        runCurrent()
        assertEquals(ComputerRuntimeProviderField.ApiKey, session.fieldError)
        session.apiKeyChanged("sk-valid-key")
        assertNull(session.fieldError)

        // Timed out triggers view refresh and shows warning banner.
        ops.connectResult = RuntimeAuthCall.Done(RuntimeAuthProviderConnectResult.Failed("timed_out"))
        val viewsBeforeTimeout = ops.calls.count { it == "view" }
        session.connect()
        runCurrent()
        assertEquals(ComputerRuntimeAuthProblem.ProviderConnectTimedOut, session.failure?.problem)
        assertEquals(viewsBeforeTimeout + 1, ops.calls.count { it == "view" })

        // Connected clears key, transitions to Done, and refreshes view.
        ops.connectResult = RuntimeAuthCall.Done(RuntimeAuthProviderConnectResult.Connected)
        session.connect()
        runCurrent()
        assertEquals(ComputerRuntimeProviderConnectStep.Done, session.step)
        assertEquals("", session.apiKey, "key cleared once saved")
        assertEquals(
            "connect qwen custom-openai baseUrl=https://api.example.com/v1 models=[qwen-coder-plus]",
            ops.calls.last { it.startsWith("connect ") },
        )
        assertTrue(ops.calls.none { "sk-valid-key" in it }, "key is never logged in call records")
        assertEquals(viewsBeforeTimeout + 2, ops.calls.count { it == "view" })

        controller.closeDialog()
        runCurrent()
        assertNull(controller.dialog)

        // Closing or disposing mid-entry clears apiKey immediately.
        controller.openSignIn()
        runCurrent()
        val midEntry = assertIs<ComputerRuntimeAuthDialog.ConnectProvider>(controller.dialog).session
        midEntry.choose("custom-openai")
        midEntry.continueWithChoice()
        midEntry.apiKeyChanged("sk-unsent-secret")
        controller.closeDialog()
        assertEquals("", midEntry.apiKey, "closing mid-entry drops unsent apiKey")

        controller.openSignIn()
        runCurrent()
        val disposedEntry = assertIs<ComputerRuntimeAuthDialog.ConnectProvider>(controller.dialog).session
        disposedEntry.choose("custom-openai")
        disposedEntry.continueWithChoice()
        disposedEntry.apiKeyChanged("sk-disposed-secret")
        controller.dispose()
        assertEquals("", disposedEntry.apiKey, "disposing mid-entry drops unsent apiKey")
    }

    @Test
    fun signOutKeepsTheDialogOpenWithWhyUntilItSignsOut() = runTest {
        val ops = FakeAuthOps(logout = RuntimeAuthCall.Done(RuntimeAuthLogoutResult.Failed("still_logged_in")))
        val controller = controller(RuntimeAuthRuntime.Grok, ops)
        controller.openSignOut()
        controller.confirmSignOut()
        runCurrent()
        val open = assertIs<ComputerRuntimeAuthDialog.SignOut>(controller.dialog)
        assertEquals(ComputerRuntimeAuthProblem.SignOutStillLoggedInGrok, open.state.problem, "the Computer's to fix, never \"try again\"")
        ops.logout = RuntimeAuthCall.Refused(RuntimeAuthRequestError(504, "computer_timeout", TRACE))
        controller.confirmSignOut()
        runCurrent()
        val timedOut = assertIs<ComputerRuntimeAuthDialog.SignOut>(controller.dialog).state
        assertEquals(ComputerRuntimeAuthProblem.SignOutTimedOut, timedOut.problem)
        assertEquals(TRACE, timedOut.traceId)
        ops.logout = RuntimeAuthCall.Done(RuntimeAuthLogoutResult.LoggedOut)
        controller.confirmSignOut()
        runCurrent()
        assertNull(controller.dialog)
        assertEquals(listOf("logout grok provider=null"), ops.calls.filter { it.startsWith("logout") }.distinct())
    }

    @Test
    fun aSignInThatSucceedsAsksTheCardToReadItsUsageAgain() = runTest {
        // Web `RuntimeSignInDialog onSignedIn` (slock #15786): only a login that ended signed in.
        val ops = FakeAuthOps()
        val controller = controller(RuntimeAuthRuntime.Codex, ops)
        var reads = 0
        controller.onSignedIn = { reads++ }
        controller.openSignIn()
        ops.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        controller.onRealtime(result(LOGIN, RuntimeAuthLoginOutcome.Failed("timed_out")))
        runCurrent()
        assertEquals(0, reads, "a failed sign-in leaves the usage as it is")
        assertIs<ComputerRuntimeAuthDialog.SignIn>(controller.dialog).session.retry()
        runCurrent()
        controller.onRealtime(result(LOGIN, RuntimeAuthLoginOutcome.LoggedIn()))
        runCurrent()
        assertEquals(1, reads)
        controller.onSignedIn = null
    }

    @Test
    fun reopeningSignInCancelsPreviousRunningLogin() = runTest {
        val ops = FakeAuthOps()
        val controller = controller(RuntimeAuthRuntime.Antigravity, ops)
        controller.openSignIn()
        runCurrent()
        ops.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()

        controller.openSignIn()
        assertTrue("cancel antigravity $LOGIN" in ops.calls)
    }

    @Test
    fun piGoogleAiUltraShowsSavedUnverifiedAndAcceptsLongCallbackAddressAndRendersInfoLinks() = runTest {
        // 1. Computer page per-provider row detail (RuntimeUsageSurface.tsx PerProviderRow, slock#18993).
        assertEquals(
            Res.string.settings_computers_runtime_auth_pi_status_saved_unverified,
            computerRuntimeAuthProviderRowDetailRes(
                RuntimeAuthSignedInProvider(id = PI_GOOGLE_AI_ULTRA_PROVIDER_ID, label = "Google AI Ultra plan", apiKey = false, subscription = true),
            ),
            "google-ai-ultra OAuth must show Saved locally (unverified) instead of Subscription",
        )
        assertEquals(
            Res.string.settings_computers_runtime_auth_pi_method_api_key,
            computerRuntimeAuthProviderRowDetailRes(
                RuntimeAuthSignedInProvider(id = PI_GOOGLE_AI_ULTRA_PROVIDER_ID, label = "Google AI Ultra plan", apiKey = true, subscription = false),
            ),
            "API key still shows API key even on google-ai-ultra",
        )
        assertEquals(
            Res.string.settings_computers_runtime_auth_pi_method_subscription,
            computerRuntimeAuthProviderRowDetailRes(
                RuntimeAuthSignedInProvider(id = "anthropic", label = "Anthropic", apiKey = false, subscription = true),
            ),
        )
        assertEquals(
            Res.string.settings_computers_runtime_auth_pi_method_account,
            computerRuntimeAuthProviderRowDetailRes(
                RuntimeAuthSignedInProvider(id = "openai", label = "OpenAI", apiKey = false, subscription = false),
            ),
        )
        assertEquals(
            Res.string.settings_computers_runtime_auth_signed_in,
            computerRuntimeAuthProviderRowDetailRes(
                RuntimeAuthSignedInProvider(id = "openai", label = "OpenAI", apiKey = false, subscription = null),
            ),
        )

        // 2. Pi sign-in dialog stored status label (PiSignInDialog.tsx, slock#18993).
        assertEquals(
            Res.string.settings_computers_runtime_auth_pi_status_saved_unverified,
            computerRuntimePiSignedInStatusRes(PI_GOOGLE_AI_ULTRA_PROVIDER_ID),
        )
        assertEquals(
            Res.string.settings_computers_runtime_auth_pi_signed_in,
            computerRuntimePiSignedInStatusRes("anthropic"),
        )

        // 3. Sign-in session accepts callback URLs longer than 1024 chars (up to 8192) and rejects >8192.
        val ops = FakeAuthOps()
        val session = signIn(RuntimeAuthRuntime.Pi, ops)
        session.open()
        runCurrent()
        ops.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        session.onRealtime(event(LOGIN, RuntimeAuthLoginStep.CodePrompt(), runtime = "pi"))
        val longAddress = "http://localhost:8085/oauth2callback?code=" + "x".repeat(2048)
        session.codeChanged(longAddress)
        session.submitCode()
        runCurrent()
        assertEquals(ComputerRuntimeSignInCodeState.Sent, session.state.codeState)
        assertTrue("code pi $LOGIN $longAddress" in ops.calls)

        val tooLongSession = signIn(RuntimeAuthRuntime.Pi, FakeAuthOps().also { it.start.complete(RuntimeAuthCall.Done(LOGIN)) })
        tooLongSession.open()
        runCurrent()
        tooLongSession.onRealtime(event(LOGIN, RuntimeAuthLoginStep.CodePrompt(), runtime = "pi"))
        tooLongSession.codeChanged("x".repeat(RUNTIME_AUTH_PASTED_CODE_MAX_LENGTH + 1))
        tooLongSession.submitCode()
        runCurrent()
        assertEquals(ComputerRuntimeSignInCodeState.Invalid, tooLongSession.state.codeState)

        // 4. Verbatim info disclosure preserves plain text/HTML/Markdown and links only valid https:// URLs.
        val opened = mutableListOf<String>()
        val notice =
            "Requests on the Google AI Ultra plan follow Google's <b>Unpaid</b> [terms](http://insecure.example).\n" +
                "  Unpaid Services terms: https://ai.google.dev/gemini-api/terms#unpaid-services and https://policies.google.com/privacy.\n" +
                "  Invalid: https:// https://example.com:badport https://example.com:99999 https://user@example.com https://foo..bar https://example.com\\evil"
        val annotated = runtimeSignInInfoAnnotatedString(notice) { opened += it }
        assertTrue(annotated.text.contains("<b>Unpaid</b>"), "HTML is preserved verbatim")
        assertTrue(annotated.text.contains("[terms](http://insecure.example)"), "Markdown and http:// links stay plain text")
        assertTrue(annotated.text.contains("https://example.com:badport"), "malformed URLs stay verbatim plain text")
        val links = annotated.getLinkAnnotations(0, annotated.length)
        assertEquals(2, links.size)
        links.forEach { range ->
            val clickable = assertIs<LinkAnnotation.Clickable>(range.item)
            clickable.linkInteractionListener?.onClick(clickable)
        }
        assertEquals(
            listOf(
                "https://ai.google.dev/gemini-api/terms#unpaid-services",
                "https://policies.google.com/privacy",
            ),
            opened,
        )
    }

    @Test
    fun devinSignInRelaysAuthUrlAndCodeAndOffersExplicitSignOutOnNotLoggedIn() = runTest {
        val ops = FakeAuthOps()
        val session = signIn(RuntimeAuthRuntime.Devin, ops)
        session.open()
        runCurrent()
        assertEquals(listOf("start devin region=null provider=null"), ops.calls)
        ops.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()

        session.onRealtime(event(LOGIN, RuntimeAuthLoginStep.AuthUrl("https://app.devin.ai/auth/cli/continue?state=s1"), runtime = "devin"))
        session.onRealtime(event(LOGIN, RuntimeAuthLoginStep.CodePrompt(), runtime = "devin"))
        assertEquals("https://app.devin.ai/auth/cli/continue?state=s1", session.state.authUrl)
        assertNotNull(session.state.codePrompt)

        session.codeChanged("DEVIN-CODE-99")
        session.submitCode()
        runCurrent()
        assertEquals(ComputerRuntimeSignInCodeState.Sent, session.state.codeState)
        assertTrue("code devin $LOGIN DEVIN-CODE-99" in ops.calls)

        // Stale/rejected credentials end with not_logged_in: never auto-log out, offer explicit Sign out.
        session.onRealtime(result(LOGIN, RuntimeAuthLoginOutcome.Failed("not_logged_in"), runtime = "devin"))
        runCurrent()
        assertEquals(ComputerRuntimeAuthProblem.DevinNotLoggedIn, session.state.failure?.problem)
        assertTrue(session.state.failure?.retryable == true)
        assertTrue(session.state.canExplicitSignOut)
        assertEquals(ComputerRuntimeSignInExplicitSignOutState.Idle, session.state.explicitSignOut)
        assertTrue(ops.calls.none { it.startsWith("logout") }, "must never auto-logout without explicit user action")

        // Non-Devin not_logged_in stays generic and does not offer explicit Sign out.
        assertEquals(
            ComputerRuntimeAuthProblem.NotLoggedIn,
            RuntimeAuthLoginOutcome.Failed("not_logged_in").signInResultFailure(RuntimeAuthRuntime.Claude)?.problem,
        )

        // Failed explicit sign-out (HTTP refusal) keeps Sign out available for retry without invalidating.
        ops.logout = RuntimeAuthCall.Refused(RuntimeAuthRequestError(status = 500, code = null))
        session.explicitSignOut()
        runCurrent()
        assertEquals(ComputerRuntimeSignInExplicitSignOutState.Failed, session.state.explicitSignOut)
        assertTrue(session.state.canExplicitSignOut)
        assertEquals(1, ops.calls.count { it == "invalidate" }, "HTTP refusal does not invalidate cache")

        // Non-LoggedOut logout result (still_logged_in) invalidates cache and keeps Sign out available.
        ops.logout = RuntimeAuthCall.Done(RuntimeAuthLogoutResult.Failed("still_logged_in"))
        session.explicitSignOut()
        runCurrent()
        assertEquals(ComputerRuntimeSignInExplicitSignOutState.Failed, session.state.explicitSignOut)
        assertTrue(session.state.canExplicitSignOut)
        assertEquals(2, ops.calls.count { it == "invalidate" }, "Done logout result invalidates cache")

        // While explicit sign-out is in flight, duplicate clicks and retry() are ignored.
        val pendingLogout = CompletableDeferred<RuntimeAuthCall<RuntimeAuthLogoutResult>>()
        ops.logoutDeferred = pendingLogout
        session.explicitSignOut()
        runCurrent()
        assertEquals(ComputerRuntimeSignInExplicitSignOutState.Busy, session.state.explicitSignOut)
        val callsWhileBusy = ops.calls.toList()
        session.explicitSignOut()
        session.retry()
        runCurrent()
        assertEquals(callsWhileBusy, ops.calls, "busy explicit sign-out ignores duplicate sign-out and retry")

        // Successful explicit sign-out transitions to Done, awaits invalidate, and hides Sign out.
        pendingLogout.complete(RuntimeAuthCall.Done(RuntimeAuthLogoutResult.LoggedOut))
        runCurrent()
        assertEquals(ComputerRuntimeSignInExplicitSignOutState.Done, session.state.explicitSignOut)
        assertFalse(session.state.canExplicitSignOut)
        assertEquals(3, ops.calls.count { it == "invalidate" }, "successful explicit sign-out invalidates cache")

        // Retry resets explicitSignOut back to Idle and starts a fresh login.
        session.retry()
        runCurrent()
        assertEquals(ComputerRuntimeSignInExplicitSignOutState.Idle, session.state.explicitSignOut)
        assertNull(session.state.failure)
        assertEquals(2, ops.calls.count { it == "start devin region=null provider=null" })
    }

    @Test
    fun devinExplicitSignOutSupersededAndBackgroundRefreshFlows() = runTest {
        // 1. Superseded explicit sign-out notifies onSuperseded without mutating explicitSignOut to Done/Failed.
        val supersededOps = FakeAuthOps(logout = RuntimeAuthCall.Superseded)
        var supersededCount = 0
        val supersededSession =
            ComputerRuntimeSignInSession(
                serverId = "s1",
                machineId = "m1",
                runtime = RuntimeAuthRuntime.Devin,
                provider = null,
                ops = supersededOps,
                scope = this,
                onSuperseded = { supersededCount += 1 },
            )
        supersededSession.open()
        supersededOps.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        supersededSession.onRealtime(result(LOGIN, RuntimeAuthLoginOutcome.Failed("not_logged_in"), runtime = "devin"))
        runCurrent()
        supersededSession.explicitSignOut()
        runCurrent()
        assertEquals(1, supersededCount)

        // 2. Closing while explicit sign-out is in flight still invalidates & refreshes controller view on completion.
        val closeWhileBusyOps = FakeAuthOps()
        val ctrl = controller(RuntimeAuthRuntime.Devin, closeWhileBusyOps)
        ctrl.openSignIn()
        closeWhileBusyOps.start.complete(RuntimeAuthCall.Done(LOGIN))
        runCurrent()
        ctrl.onRealtime(result(LOGIN, RuntimeAuthLoginOutcome.Failed("not_logged_in"), runtime = "devin"))
        runCurrent()
        val pendingLogout = CompletableDeferred<RuntimeAuthCall<RuntimeAuthLogoutResult>>()
        closeWhileBusyOps.logoutDeferred = pendingLogout
        val signInSession = assertIs<ComputerRuntimeAuthDialog.SignIn>(ctrl.dialog).session
        signInSession.explicitSignOut()
        runCurrent()
        val viewsBeforeClose = closeWhileBusyOps.calls.count { it == "view" }
        ctrl.closeDialog()
        runCurrent()
        assertNull(ctrl.dialog)
        pendingLogout.complete(RuntimeAuthCall.Done(RuntimeAuthLogoutResult.LoggedOut))
        runCurrent()
        val invalidateIndex = closeWhileBusyOps.calls.indexOfLast { it == "invalidate" }
        val viewIndex = closeWhileBusyOps.calls.indexOfLast { it == "view" }
        assertTrue(invalidateIndex in 0 until viewIndex, "invalidate completes before forced view refresh")
        assertEquals(viewsBeforeClose + 1, closeWhileBusyOps.calls.count { it == "view" })
        assertEquals(ComputerRuntimeSignInExplicitSignOutState.Busy, signInSession.state.explicitSignOut, "closed session state is not mutated")
    }

    private fun TestScope.signIn(runtime: RuntimeAuthRuntime, ops: FakeAuthOps) =
        ComputerRuntimeSignInSession("s1", "m1", runtime, provider = null, ops = ops, scope = this)

    private fun TestScope.controller(runtime: RuntimeAuthRuntime, ops: FakeAuthOps) =
        ComputerRuntimeAuthController("s1", "m1", runtime.wire, runtime, ops, this)

    private fun event(loginId: String, step: RuntimeAuthLoginStep, machineId: String = "m1", runtime: String = "codex") =
        RuntimeAuthLoginEventPushed("s1", machineId, runtime, loginId, step)

    private fun result(loginId: String, outcome: RuntimeAuthLoginOutcome, runtime: String = "codex") =
        RuntimeAuthLoginResultPushed("s1", "m1", runtime, loginId, outcome)

    private class FakeAuthOps(
        var logout: RuntimeAuthCall<RuntimeAuthLogoutResult> = RuntimeAuthCall.Done(RuntimeAuthLogoutResult.LoggedOut),
        val providers: RuntimeAuthCall<RuntimeAuthProvidersResult> = RuntimeAuthCall.Done(RuntimeAuthProvidersResult.Listed(emptyList())),
    ) : ComputerRuntimeAuthOps {
        val calls = mutableListOf<String>()
        val start = CompletableDeferred<RuntimeAuthCall<String>>()
        var logoutDeferred: CompletableDeferred<RuntimeAuthCall<RuntimeAuthLogoutResult>>? = null
        var code: RuntimeAuthCall<Unit> = RuntimeAuthCall.Done(Unit)
        var connectResult: RuntimeAuthCall<RuntimeAuthProviderConnectResult> = RuntimeAuthCall.Done(RuntimeAuthProviderConnectResult.Connected)

        override suspend fun view(force: Boolean): RuntimeAuthView {
            calls += "view"
            return VIEW.copy(status = mapOf(RuntimeAuthRuntime.Codex to RuntimeAuthStatus.LoggedOut()))
        }

        override suspend fun invalidate() {
            calls += "invalidate"
        }

        override suspend fun startLogin(runtime: RuntimeAuthRuntime, region: RuntimeAuthLoginRegion?, providerId: String?, oauthMethod: String?): RuntimeAuthCall<String> {
            calls += "start ${runtime.wire} region=${region?.wire} provider=$providerId" + (oauthMethod?.let { " method=$it" } ?: "")
            return start.await()
        }

        override suspend fun submitCode(runtime: RuntimeAuthRuntime, loginId: String, code: String): RuntimeAuthCall<Unit> {
            calls += "code ${runtime.wire} $loginId $code"
            return this.code
        }

        override fun cancelLogin(runtime: RuntimeAuthRuntime, loginId: String) {
            calls += "cancel ${runtime.wire} $loginId"
        }

        override suspend fun logout(runtime: RuntimeAuthRuntime, providerId: String?): RuntimeAuthCall<RuntimeAuthLogoutResult> {
            calls += "logout ${runtime.wire} provider=$providerId"
            return logoutDeferred?.also { logoutDeferred = null }?.await() ?: logout
        }

        override suspend fun providers(runtime: RuntimeAuthRuntime) = providers

        override suspend fun connect(
            runtime: RuntimeAuthRuntime,
            providerId: String,
            apiKey: String,
            baseUrl: String?,
            modelIds: List<String>?,
        ): RuntimeAuthCall<RuntimeAuthProviderConnectResult> {
            calls += "connect ${runtime.wire} $providerId" + (baseUrl?.let { " baseUrl=$it" } ?: "") + (modelIds?.let { " models=$it" } ?: "")
            return connectResult
        }
    }

    private companion object {
        const val LOGIN = "rtl_abcdefghijklmnop12"
        const val OTHER_LOGIN = "rtl_zzzzzzzzzzzzzzzz99"
        const val TRACE = "0123456789abcdef0123456789abcdef"
        val VIEW =
            RuntimeAuthView(
                canAct = true,
                availability = RuntimeAuthAvailability.Ok,
                runtimes =
                    listOf(
                        RuntimeAuthRuntime.Claude,
                        RuntimeAuthRuntime.Codex,
                        RuntimeAuthRuntime.Qoder,
                        RuntimeAuthRuntime.Qwen,
                        RuntimeAuthRuntime.Antigravity,
                        RuntimeAuthRuntime.Pi,
                        RuntimeAuthRuntime.Grok,
                    ),
                logoutRuntimes = listOf(RuntimeAuthRuntime.Claude, RuntimeAuthRuntime.Codex, RuntimeAuthRuntime.Pi, RuntimeAuthRuntime.Grok),
            )
    }
}
