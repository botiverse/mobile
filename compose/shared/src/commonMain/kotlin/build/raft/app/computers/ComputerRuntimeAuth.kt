package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import build.raft.app.data.ResolvedServerRefusal
import build.raft.app.data.RuntimeAuthCall
import build.raft.app.data.RuntimeAuthLoginRegion
import build.raft.app.data.RuntimeAuthLogoutResult
import build.raft.app.data.RuntimeAuthProvider
import build.raft.app.data.RuntimeAuthProviderConnectResult
import build.raft.app.data.RuntimeAuthProviderEndpoint
import build.raft.app.data.RuntimeAuthProviderKeyEntry
import build.raft.app.data.RuntimeAuthProviderOAuthFlow
import build.raft.app.data.RuntimeAuthProvidersResult
import build.raft.app.data.RuntimeAuthRequestError
import build.raft.app.data.RuntimeAuthRuntime
import build.raft.app.data.RuntimeAuthSignedInProvider
import build.raft.app.data.RuntimeAuthStatus
import build.raft.app.data.RuntimeAuthUnavailableReason
import build.raft.app.data.RuntimeAuthView
import build.raft.app.data.RuntimeUpdateCheck
import build.raft.app.data.RuntimeUpgradeResult
import build.raft.app.data.ServerRefusalInput
import build.raft.app.data.SharedComputersOwner
import build.raft.app.data.SharedRealtimeDomainEventOwner
import build.raft.app.data.SharedRuntimeAccountUsageStore
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.oauthMethods
import build.raft.app.data.isRuntimeAuthPastedCode
import build.raft.app.data.resolveServerRefusal
import build.raft.app.diagnosticsLabel
import build.raft.app.members.diagnosticsLabel
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.RuntimeAuthAccountLabel
import build.raft.app.model.RuntimeAuthLoginEventPushed
import build.raft.app.model.RuntimeAuthLoginOutcome
import build.raft.app.model.RuntimeAuthLoginResultPushed
import build.raft.app.model.RuntimeAuthLoginStep
import build.raft.app.model.RuntimeAuthUpdated
import build.raft.app.thread.key
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/*
 * Signing a Computer's runtimes in and out from its runtime cards, as the web does (botiverse/slock
 * staging 853c6998bcef45df5c25e63b1035e2388608721d: packages/web/src/components/machine/
 * RuntimeAccountUsageChip.tsx + RuntimeUsageSurface.tsx, features/computer/RuntimeSignInDialog.tsx,
 * RuntimeSignOutDialog.tsx, PiSignInDialog.tsx, providerConnectFailure.ts; contract
 * docs/contracts/runtime-auth.md). The login runs on the Computer; the app only shows its link or
 * device code, relays a pasted code, and reads the result from this person's sockets. Qwen Code
 * connects a model provider with an API key (plus endpoint or model when required) via
 * `ComputerRuntimeProviderConnectSession`.
 */

/** What the runtime cards need from the shell to sign runtimes in: the socket's events and a browser. */
internal class ComputerRuntimeAuthHost(
    /** Where `machine:runtime_auth:updated` and this person's login pushes arrive; null shows no live updates. */
    val realtime: SharedRealtimeDomainEventOwner?,
    /** Opens a sign-in page in the browser. */
    val openUrl: (String) -> Unit,
)

/** The runtime-auth calls of one Computer for one signed-in person (the store, bound). */
internal interface ComputerRuntimeAuthOps {
    suspend fun view(force: Boolean): RuntimeAuthView?

    suspend fun invalidate()

    suspend fun startLogin(
        runtime: RuntimeAuthRuntime,
        region: RuntimeAuthLoginRegion?,
        providerId: String?,
        oauthMethod: String? = null,
    ): RuntimeAuthCall<String>

    suspend fun submitCode(runtime: RuntimeAuthRuntime, loginId: String, code: String): RuntimeAuthCall<Unit>

    /**
     * Ends a running login on the Computer from a scope that outlives the card (the store's): the
     * card's own scope may already be cancelled when it asks (it is leaving composition).
     */
    fun cancelLogin(runtime: RuntimeAuthRuntime, loginId: String)

    suspend fun logout(runtime: RuntimeAuthRuntime, providerId: String?): RuntimeAuthCall<RuntimeAuthLogoutResult>

    suspend fun providers(runtime: RuntimeAuthRuntime): RuntimeAuthCall<RuntimeAuthProvidersResult>

    suspend fun connect(
        runtime: RuntimeAuthRuntime,
        providerId: String,
        apiKey: String,
        baseUrl: String? = null,
        modelIds: List<String>? = null,
    ): RuntimeAuthCall<RuntimeAuthProviderConnectResult>

    /** Runs the runtime's own updater on the Computer (slock #15117); the cached view is dropped. */
    suspend fun upgrade(runtime: RuntimeAuthRuntime): RuntimeAuthCall<RuntimeUpgradeResult> =
        RuntimeAuthCall.Refused(RuntimeAuthRequestError(status = null, code = null))
}

internal class StoreComputerRuntimeAuthOps(
    private val store: SharedRuntimeAccountUsageStore,
    private val owner: SharedComputersOwner,
    private val serverId: String,
    private val machineId: String,
) : ComputerRuntimeAuthOps {
    override suspend fun view(force: Boolean) = store.runtimeAuthView(owner, serverId, machineId, force)

    override suspend fun invalidate() = store.invalidateRuntimeAuthView(machineId)

    override suspend fun startLogin(runtime: RuntimeAuthRuntime, region: RuntimeAuthLoginRegion?, providerId: String?, oauthMethod: String?) =
        store.startRuntimeLogin(owner, serverId, machineId, runtime, region, providerId, oauthMethod)

    override suspend fun submitCode(runtime: RuntimeAuthRuntime, loginId: String, code: String) =
        store.submitRuntimeLoginCode(owner, serverId, machineId, runtime, loginId, code)

    override fun cancelLogin(runtime: RuntimeAuthRuntime, loginId: String) =
        store.cancelRuntimeLoginDetached(owner, serverId, machineId, runtime, loginId)

    override suspend fun logout(runtime: RuntimeAuthRuntime, providerId: String?) =
        store.logoutRuntime(owner, serverId, machineId, runtime, providerId)

    override suspend fun providers(runtime: RuntimeAuthRuntime) = store.runtimeAuthProviders(owner, serverId, machineId, runtime)

    override suspend fun connect(
        runtime: RuntimeAuthRuntime,
        providerId: String,
        apiKey: String,
        baseUrl: String?,
        modelIds: List<String>?,
    ) = store.connectRuntimeProvider(owner, serverId, machineId, runtime, providerId, apiKey, baseUrl, modelIds)

    override suspend fun upgrade(runtime: RuntimeAuthRuntime) = store.upgradeRuntime(owner, serverId, machineId, runtime)
}

/** Install's calls of one Computer, through the same store (its runtime-auth read is shared with the cards). */
internal class StoreComputerRuntimeInstallOps(
    private val store: SharedRuntimeAccountUsageStore,
    private val owner: SharedComputersOwner,
    private val serverId: String,
    private val machineId: String,
) : ComputerRuntimeInstallOps {
    override suspend fun view(force: Boolean) = store.runtimeAuthView(owner, serverId, machineId, force)

    override suspend fun installPlan(runtime: RuntimeAuthRuntime) = store.runtimeInstallPlan(owner, serverId, machineId, runtime)

    override suspend fun install(runtime: RuntimeAuthRuntime) = store.installRuntime(owner, serverId, machineId, runtime)
}

/**
 * The sign-in or provider-connect runtime a runtime card offers for a Raft runtime (web
 * `runtimeAuthRuntimeFor`), or null.
 */
internal fun computerRuntimeCardAuthRuntime(raftRuntimeId: String): RuntimeAuthRuntime? =
    RuntimeAuthRuntime.forRaftRuntime(raftRuntimeId)

/** Why a sign-in, a sign-out or a provider step stopped, in the web's words (one message each). */
internal enum class ComputerRuntimeAuthProblem {
    ComputerOffline,
    UpgradeRequired,
    NotAttached,
    Busy,
    PiBusy,
    OpencodeBusy,
    /** OpenCode: the chosen sign-in needs a browser on the Computer itself; another way, not a retry. */
    LoopbackRequired,
    /** OpenCode 1: signing in from here needs OpenCode 2. */
    OpencodeVersionUnsupported,
    /** OpenCode: a sign-in holds its one server on that Computer (a sign-out or a key save waits for none). */
    SignInInProgress,
    RateLimited,
    Forbidden,
    NotFound,
    StartFailed,
    LoginGone,
    Cancelled,
    VersionUnsupported,
    NotInstalled,
    UnsupportedInstallation,
    TimedOut,
    Rejected,
    NotLoggedIn,
    /** Devin CLI: stale credentials or incomplete login; never auto-logout, offer explicit Sign out first (slock #19203). */
    DevinNotLoggedIn,
    InteractionFailed,
    ProcessFailed,
    SignOutStillLoggedIn,
    SignOutStillLoggedInAntigravity,
    SignOutStillLoggedInGrok,
    SignOutTimedOut,
    SignOutFailed,
    ProviderUpgradeRequired,
    ProviderNotAttached,
    ProviderForbidden,
    ProviderRateLimited,
    ProviderComputerTimeout,
    ProviderRequestFailed,
    ProviderInvalidInput,
    ProviderRejected,
    ProviderListTimedOut,
    ProviderConnectTimedOut,
    ProviderProcessFailed,
    ProviderInvalidResponse,
    ProviderUnsupported,
    ProviderBusy,
}

/** A stopped step: what to say, whether starting over can help, the failed request's trace id, and any scrubbed Tier 3 server message. */
internal data class ComputerRuntimeAuthFailure(
    val problem: ComputerRuntimeAuthProblem,
    val retryable: Boolean,
    val traceId: String? = null,
    val serverMessage: String? = null,
)

private fun RuntimeAuthRequestError.usableServerWordsOrNull(): String? {
    if (code == "malformed_response") return null
    val httpStatus = status?.takeIf { it > 0 } ?: return null
    val resolved =
        resolveServerRefusal(
            ServerRefusalInput(
                status = httpStatus,
                code = code,
                serverMessage = serverMessage,
                traceId = traceId,
            ),
        ) { _, _ -> null }
    return (resolved as? ResolvedServerRefusal.ServerWords)?.message
}

/** Web `startFailure`: the start request was refused. */
internal fun RuntimeAuthRequestError.signInStartFailure(runtime: RuntimeAuthRuntime): ComputerRuntimeAuthFailure {
    val (problem, retryable, knownCode) =
        when {
            code == "computer_offline" -> Triple(ComputerRuntimeAuthProblem.ComputerOffline, true, true)
            code == "computer_upgrade_required" -> Triple(ComputerRuntimeAuthProblem.UpgradeRequired, false, true)
            code == "computer_not_attached" -> Triple(ComputerRuntimeAuthProblem.NotAttached, false, true)
            code == "login_in_progress" -> Triple(runtime.busyProblem(), true, true)
            code == "rate_limited" || status == 429 -> Triple(ComputerRuntimeAuthProblem.RateLimited, true, true)
            status == 403 -> Triple(ComputerRuntimeAuthProblem.Forbidden, false, false)
            status == 404 -> Triple(ComputerRuntimeAuthProblem.NotFound, false, false)
            else -> Triple(ComputerRuntimeAuthProblem.StartFailed, true, false)
        }
    return ComputerRuntimeAuthFailure(
        problem = problem,
        retryable = retryable,
        traceId = traceId,
        serverMessage = if (knownCode) null else usableServerWordsOrNull(),
    )
}

/** Web `resultFailure`: the Computer ended the login without signing in. */
internal fun RuntimeAuthLoginOutcome.signInResultFailure(runtime: RuntimeAuthRuntime): ComputerRuntimeAuthFailure? =
    when (this) {
        is RuntimeAuthLoginOutcome.LoggedIn -> null
        RuntimeAuthLoginOutcome.Busy -> ComputerRuntimeAuthFailure(runtime.busyProblem(), true)
        RuntimeAuthLoginOutcome.Cancelled -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.Cancelled, true)
        is RuntimeAuthLoginOutcome.Unsupported ->
            ComputerRuntimeAuthFailure(RuntimeAuthUnavailableReason.fromWire(reason).unsupportedProblem(runtime), false)
        is RuntimeAuthLoginOutcome.Failed ->
            when (reason) {
                "timed_out" -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.TimedOut, true)
                "rejected" -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.Rejected, true)
                "not_logged_in" ->
                    ComputerRuntimeAuthFailure(
                        if (runtime == RuntimeAuthRuntime.Devin) ComputerRuntimeAuthProblem.DevinNotLoggedIn else ComputerRuntimeAuthProblem.NotLoggedIn,
                        true,
                    )
                "interaction_failed" -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.InteractionFailed, false)
                "loopback_required" -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.LoopbackRequired, false)
                else -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProcessFailed, true)
            }
    }

/** Web `failureMessageFor`: a per-provider runtime's busy names it (another of its sign-ins may be for another provider). */
private fun RuntimeAuthRuntime.busyProblem(): ComputerRuntimeAuthProblem =
    when (this) {
        RuntimeAuthRuntime.Pi -> ComputerRuntimeAuthProblem.PiBusy
        RuntimeAuthRuntime.Opencode -> ComputerRuntimeAuthProblem.OpencodeBusy
        else -> ComputerRuntimeAuthProblem.Busy
    }

private fun RuntimeAuthUnavailableReason?.unsupportedProblem(runtime: RuntimeAuthRuntime? = null): ComputerRuntimeAuthProblem =
    when (this) {
        RuntimeAuthUnavailableReason.VersionUnsupported ->
            if (runtime == RuntimeAuthRuntime.Opencode) ComputerRuntimeAuthProblem.OpencodeVersionUnsupported else ComputerRuntimeAuthProblem.VersionUnsupported
        RuntimeAuthUnavailableReason.NotInstalled -> ComputerRuntimeAuthProblem.NotInstalled
        else -> ComputerRuntimeAuthProblem.UnsupportedInstallation
    }

/** Web `logoutFailureMessageId`: still signed in after the logout is the Computer's to fix, never "try again". */
internal fun RuntimeAuthLogoutResult.signOutProblem(runtime: RuntimeAuthRuntime): ComputerRuntimeAuthProblem? =
    when (this) {
        RuntimeAuthLogoutResult.LoggedOut -> null
        is RuntimeAuthLogoutResult.Unsupported -> reason.unsupportedProblem(runtime)
        is RuntimeAuthLogoutResult.Failed ->
            when (reason) {
                "still_logged_in" ->
                    when (runtime) {
                        RuntimeAuthRuntime.Antigravity -> ComputerRuntimeAuthProblem.SignOutStillLoggedInAntigravity
                        RuntimeAuthRuntime.Grok -> ComputerRuntimeAuthProblem.SignOutStillLoggedInGrok
                        else -> ComputerRuntimeAuthProblem.SignOutStillLoggedIn
                    }
                "timed_out" -> ComputerRuntimeAuthProblem.SignOutTimedOut
                // OpenCode: a sign-in on that Computer holds its one OpenCode server until it ends.
                "busy" -> ComputerRuntimeAuthProblem.SignInInProgress
                else -> ComputerRuntimeAuthProblem.SignOutFailed
            }
    }

/** Web `logoutRequestMessageId`. */
internal fun RuntimeAuthRequestError.signOutProblem(): ComputerRuntimeAuthProblem =
    when {
        code == "computer_offline" -> ComputerRuntimeAuthProblem.ComputerOffline
        code == "computer_upgrade_required" -> ComputerRuntimeAuthProblem.UpgradeRequired
        code == "computer_not_attached" -> ComputerRuntimeAuthProblem.NotAttached
        code == "computer_timeout" || status == 504 -> ComputerRuntimeAuthProblem.SignOutTimedOut
        status == 403 -> ComputerRuntimeAuthProblem.Forbidden
        else -> ComputerRuntimeAuthProblem.SignOutFailed
    }

/** Scrubbed Tier 3 server refusal words for a sign-out request without a Tier 2 localized code. */
internal fun RuntimeAuthRequestError.signOutServerMessageOrNull(): String? =
    when {
        code == "computer_offline" ||
            code == "computer_upgrade_required" ||
            code == "computer_not_attached" ||
            code == "computer_timeout" ||
            status == 504 -> null
        else -> usableServerWordsOrNull()
    }

/** Which field on a provider-connect form the server refused (web `ProviderField`). */
internal enum class ComputerRuntimeProviderField { ApiKey, BaseUrl, Model }

/** Web `providerRequestFailure` field branch: a 400 validation code that belongs under one input. */
internal fun RuntimeAuthRequestError.providerFieldError(): ComputerRuntimeProviderField? =
    when (code) {
        "invalid_api_key" -> ComputerRuntimeProviderField.ApiKey
        "invalid_base_url" -> ComputerRuntimeProviderField.BaseUrl
        "invalid_model" -> ComputerRuntimeProviderField.Model
        else -> null
    }

/** Web `providerRequestFailure`: null for a refused field (the field says so instead). */
internal fun RuntimeAuthRequestError.providerFailure(connect: Boolean): ComputerRuntimeAuthFailure? {
    val (problem, retryable, knownCode) =
        when {
            connect && providerFieldError() != null -> return null
            code == "invalid_api_key" -> return null
            code == "computer_offline" -> Triple(ComputerRuntimeAuthProblem.ComputerOffline, true, true)
            code == "computer_upgrade_required" -> Triple(ComputerRuntimeAuthProblem.ProviderUpgradeRequired, false, true)
            code == "computer_not_attached" -> Triple(ComputerRuntimeAuthProblem.ProviderNotAttached, false, true)
            code == "computer_timeout" || status == 504 ->
                Triple(
                    if (connect) ComputerRuntimeAuthProblem.ProviderConnectTimedOut else ComputerRuntimeAuthProblem.ProviderComputerTimeout,
                    true,
                    true,
                )
            code == "rate_limited" || status == 429 -> Triple(ComputerRuntimeAuthProblem.ProviderRateLimited, true, true)
            status == 400 -> Triple(ComputerRuntimeAuthProblem.ProviderInvalidInput, true, false)
            status == 403 -> Triple(ComputerRuntimeAuthProblem.ProviderForbidden, false, false)
            status == 404 -> Triple(ComputerRuntimeAuthProblem.NotFound, false, false)
            else -> Triple(ComputerRuntimeAuthProblem.ProviderRequestFailed, true, false)
        }
    return ComputerRuntimeAuthFailure(
        problem = problem,
        retryable = retryable,
        traceId = traceId,
        serverMessage = if (knownCode) null else usableServerWordsOrNull(),
    )
}

/** Web `providerResultFailure`: the Computer answered without a list or a save. */
internal fun providerResultFailure(
    failedReason: String?,
    unsupported: RuntimeAuthUnavailableReason?,
    busy: Boolean,
    connect: Boolean,
): ComputerRuntimeAuthFailure =
    when {
        busy -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProviderBusy, true)
        unsupported == RuntimeAuthUnavailableReason.NotInstalled -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.NotInstalled, false)
        unsupported != null -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProviderUnsupported, false)
        failedReason == "rejected" -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProviderRejected, true)
        failedReason == "timed_out" ->
            ComputerRuntimeAuthFailure(if (connect) ComputerRuntimeAuthProblem.ProviderConnectTimedOut else ComputerRuntimeAuthProblem.ProviderListTimedOut, true)
        failedReason == "process_failed" -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProviderProcessFailed, true)
        failedReason == "invalid_response" -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProviderInvalidResponse, false)
        else -> ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProviderRequestFailed, true)
    }

/** The Pi provider a sign-in is for: named after its account sign-in, and what its paste step takes. */
internal data class ComputerRuntimeSignInProvider(
    val id: String,
    val label: String,
    /** `paste_code` / `paste_address`: what the code field asks for; null for a device code. */
    val pastesAddress: Boolean = false,
    /** OpenCode: the OAuth sign-in chosen, by its label, named on the login start. */
    val oauthMethod: String? = null,
)

/**
 * Web `loopbackRequiredMethods`: OpenCode sign-ins seen to end as `loopback_required` (only a browser
 * on the Computer itself could finish them), per Computer, runtime, provider and method, for this
 * process: Add Provider greys them out with why. Memory only.
 */
internal object ComputerRuntimeLoopbackRequired {
    private val seen = mutableSetOf<List<String>>()

    fun remember(machineId: String, runtime: RuntimeAuthRuntime, providerId: String, method: String) {
        seen += listOf(machineId, runtime.wire, providerId, method)
    }

    fun contains(machineId: String, runtime: RuntimeAuthRuntime, providerId: String, method: String): Boolean =
        listOf(machineId, runtime.wire, providerId, method) in seen

    fun clearForTests() = seen.clear()
}

/** Web `CodeState`: `Invalid` the server refused the value; `SendFailed` it never got there (kept to resend). */
internal enum class ComputerRuntimeSignInCodeState { Idle, Submitting, Sent, Invalid, SendFailed }

/** Web `RuntimeSignInDialog` `explicitSignOut` state for Devin CLI stale-credential recovery (slock #19203). */
internal enum class ComputerRuntimeSignInExplicitSignOutState { Idle, Busy, Done, Failed }

/** Web `SignInState`. */
internal data class ComputerRuntimeSignInState(
    /** A runtime whose login needs a region (Kimi, MiniMax Code) asks for it first; MiniMax Code preselects Global. */
    val choosingRegion: Boolean = false,
    val region: RuntimeAuthLoginRegion? = null,
    /** True once the Computer sent its first event; until then the dialog says it is starting. */
    val started: Boolean = false,
    val authUrl: String? = null,
    val deviceCode: RuntimeAuthLoginStep.DeviceCode? = null,
    val info: String? = null,
    val codePrompt: RuntimeAuthLoginStep.CodePrompt? = null,
    /** The pasted code, until it is sent or the login ends. Never logged. */
    val code: String = "",
    val codeState: ComputerRuntimeSignInCodeState = ComputerRuntimeSignInCodeState.Idle,
    /** Signed in; the account, when the Computer named one. */
    val done: Boolean = false,
    val account: RuntimeAuthAccountLabel? = null,
    val failure: ComputerRuntimeAuthFailure? = null,
    /** Explicit Sign out progress offered when Devin sign-in ends with `not_logged_in` (slock #19203). */
    val explicitSignOut: ComputerRuntimeSignInExplicitSignOutState = ComputerRuntimeSignInExplicitSignOutState.Idle,
) {
    val ended: Boolean
        get() = done || failure != null

    /**
     * Devin refuses to overwrite stale stored credentials automatically: when sign-in ends with
     * `not_logged_in`, offer an explicit Sign out button so the person can clear the rejected
     * credentials before retrying (web `RuntimeSignInDialog.tsx` `canExplicitSignOut`, slock #19203).
     */
    val canExplicitSignOut: Boolean
        get() =
            failure?.problem == ComputerRuntimeAuthProblem.DevinNotLoggedIn &&
                explicitSignOut != ComputerRuntimeSignInExplicitSignOutState.Done

    /** The runtime did not take the last code: the field says so until the person types again. */
    val codeRejected: Boolean
        get() =
            codeState == ComputerRuntimeSignInCodeState.Invalid ||
                (codeState == ComputerRuntimeSignInCodeState.Idle && codePrompt?.retry == true)

    /** Web: one pink button per screen; Open Sign-in Page leads until a code is pasted. */
    val codeEntered: Boolean
        get() = codePrompt != null && code.isNotBlank()

    fun withStep(step: RuntimeAuthLoginStep): ComputerRuntimeSignInState {
        if (ended) return this
        val next = copy(started = true)
        return when (step) {
            is RuntimeAuthLoginStep.AuthUrl -> next.copy(authUrl = step.url)
            is RuntimeAuthLoginStep.DeviceCode -> next.copy(deviceCode = step)
            is RuntimeAuthLoginStep.Info -> next.copy(info = step.message)
            // A new prompt (first, or after a code the runtime did not accept) asks again.
            is RuntimeAuthLoginStep.CodePrompt -> next.copy(codePrompt = step, codeState = ComputerRuntimeSignInCodeState.Idle)
        }
    }

    fun withOutcome(outcome: RuntimeAuthLoginOutcome, runtime: RuntimeAuthRuntime): ComputerRuntimeSignInState {
        if (ended) return this
        return if (outcome is RuntimeAuthLoginOutcome.LoggedIn) {
            copy(started = true, code = "", done = true, account = outcome.account)
        } else {
            copy(started = true, code = "", failure = outcome.signInResultFailure(runtime))
        }
    }
}

/** Keeps at most this many events that arrive before the start request answers (web `EARLY_EVENT_LIMIT`). */
internal const val COMPUTER_RUNTIME_SIGN_IN_EARLY_EVENT_LIMIT = 16

/**
 * One sign-in dialog (web `RuntimeSignInDialog`): starts the login once (and again from Try Again),
 * keeps the events that arrive before its id and replays only that login's, drops every other
 * login's, and cancels a running login when it closes — a login that started after it closed is
 * cancelled when its id arrives.
 */
internal class ComputerRuntimeSignInSession(
    val serverId: String,
    val machineId: String,
    val runtime: RuntimeAuthRuntime,
    /** Pi: the provider to sign in; null for every other runtime. */
    val provider: ComputerRuntimeSignInProvider?,
    private val ops: ComputerRuntimeAuthOps,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val onSuperseded: () -> Unit = {},
    /** The login ended signed in (its result arrived; web `RuntimeSignInDialog.onSignedIn`, slock #15786). */
    private val onSignedIn: () -> Unit = {},
    /** Sign-in dialog cleared credentials via explicit Sign out; refresh the card's view after cache invalidation. */
    private val onViewStale: () -> Unit = {},
) {
    var state by mutableStateOf(
        ComputerRuntimeSignInState(
            choosingRegion = runtime.regionChoices.isNotEmpty(),
            region = runtime.defaultRegion,
        )
    )
        private set

    private class Shown(val id: String, var running: Boolean)

    private var shown: Shown? = null
    private var early: MutableList<RealtimeEvent>? = null
    private var attempt = 0
    private var closed = false
    private var startedRegion: RuntimeAuthLoginRegion? = null

    /** Opens the dialog: a runtime that asks no region starts at once. */
    fun open() {
        if (attempt == 0 && runtime.regionChoices.isEmpty()) begin(null)
    }

    fun chooseRegion(region: RuntimeAuthLoginRegion) {
        if (state.choosingRegion && region in runtime.regionChoices) state = state.copy(region = region)
    }

    fun continueWithRegion() {
        val region = state.region ?: return
        if (!state.choosingRegion) return
        startedRegion = region
        state = ComputerRuntimeSignInState(region = region)
        begin(region)
    }

    /** Try Again starts over in the same region. */
    fun retry() {
        if (closed || state.explicitSignOut == ComputerRuntimeSignInExplicitSignOutState.Busy) return
        state = ComputerRuntimeSignInState(region = startedRegion)
        begin(startedRegion)
    }

    /**
     * Explicit Sign out offered when Devin sign-in ends with `not_logged_in` (web
     * `RuntimeSignInDialog.tsx` `handleExplicitSignOut`, slock #19203). Never runs automatically.
     */
    fun explicitSignOut() {
        if (closed || !state.canExplicitSignOut || state.explicitSignOut == ComputerRuntimeSignInExplicitSignOutState.Busy) return
        val current = attempt
        state = state.copy(explicitSignOut = ComputerRuntimeSignInExplicitSignOutState.Busy)
        scope.launch {
            val result = ops.logout(runtime, providerId = null)
            log("computer_runtime_sign_in_explicit_sign_out runtime=${runtime.wire} result=${result.diagnosticsLabel()}")
            if (result is RuntimeAuthCall.Done) {
                ops.invalidate()
                onViewStale()
            }
            if (closed || attempt != current) return@launch
            when (result) {
                is RuntimeAuthCall.Done ->
                    state =
                        state.copy(
                            explicitSignOut =
                                if (result.value is RuntimeAuthLogoutResult.LoggedOut) {
                                    ComputerRuntimeSignInExplicitSignOutState.Done
                                } else {
                                    ComputerRuntimeSignInExplicitSignOutState.Failed
                                }
                        )
                is RuntimeAuthCall.Refused ->
                    state = state.copy(explicitSignOut = ComputerRuntimeSignInExplicitSignOutState.Failed)
                RuntimeAuthCall.Superseded -> onSuperseded()
            }
        }
    }

    private fun begin(region: RuntimeAuthLoginRegion?) {
        val current = ++attempt
        shown = null
        early = mutableListOf()
        // Not cancelled with the card: the start finishes even if the card leaves meanwhile, so a
        // login it began is ended once its id arrives (below), not left to its 20 min TTL.
        scope.launch(NonCancellable) {
            val result = ops.startLogin(runtime, region, provider?.id, provider?.oauthMethod)
            if (!scope.isActive) closed = true
            if (attempt != current) return@launch
            val pending = early.orEmpty()
            early = null
            log("computer_runtime_sign_in_start runtime=${runtime.wire} result=${result.diagnosticsLabel()}")
            when (result) {
                is RuntimeAuthCall.Done -> {
                    val loginId = result.value
                    if (closed) {
                        // Closed while starting: the login began anyway, so end it.
                        ops.cancelLogin(runtime, loginId)
                        return@launch
                    }
                    shown = Shown(loginId, running = true)
                    pending.forEach(::route)
                }
                is RuntimeAuthCall.Refused ->
                    if (!closed) state = state.copy(code = "", failure = result.error.signInStartFailure(runtime))
                RuntimeAuthCall.Superseded -> onSuperseded()
            }
        }
    }

    /** A realtime push; only this login's are shown. */
    fun onRealtime(event: RealtimeEvent) {
        val (eventServer, eventMachine, eventRuntime) =
            when (event) {
                is RuntimeAuthLoginEventPushed -> Triple(event.serverId, event.machineId, event.runtime)
                is RuntimeAuthLoginResultPushed -> Triple(event.serverId, event.machineId, event.runtime)
                else -> return
            }
        if (eventServer != serverId || eventMachine != machineId || eventRuntime != runtime.wire) return
        if (shown == null) {
            early?.takeIf { it.size < COMPUTER_RUNTIME_SIGN_IN_EARLY_EVENT_LIMIT }?.add(event)
            return
        }
        route(event)
    }

    private fun route(event: RealtimeEvent) {
        val login = shown ?: return
        when (event) {
            is RuntimeAuthLoginEventPushed -> if (event.loginId == login.id) state = state.withStep(event.event)
            is RuntimeAuthLoginResultPushed ->
                if (event.loginId == login.id) {
                    login.running = false
                    state = state.withOutcome(event.result, runtime)
                    val method = provider?.oauthMethod
                    if (method != null && (event.result as? RuntimeAuthLoginOutcome.Failed)?.reason == "loopback_required") {
                        ComputerRuntimeLoopbackRequired.remember(machineId, runtime, provider.id, method)
                    }
                    log("computer_runtime_sign_in_result runtime=${runtime.wire} outcome=${event.result.diagnosticsLabel()}")
                    scope.launch { ops.invalidate() }
                    if (event.result is RuntimeAuthLoginOutcome.LoggedIn) onSignedIn()
                }
            else -> Unit
        }
    }

    fun codeChanged(code: String) {
        val current = state
        state =
            current.copy(
                code = code,
                codeState = if (current.codeState == ComputerRuntimeSignInCodeState.Submitting) current.codeState else ComputerRuntimeSignInCodeState.Idle,
            )
    }

    fun submitCode() {
        val trimmed = state.code.trim()
        val login = shown
        if (login == null || !login.running || trimmed.isEmpty() || state.codeState == ComputerRuntimeSignInCodeState.Submitting) return
        if (!isRuntimeAuthPastedCode(trimmed)) {
            state = state.copy(codeState = ComputerRuntimeSignInCodeState.Invalid)
            return
        }
        state = state.copy(codeState = ComputerRuntimeSignInCodeState.Submitting)
        scope.launch {
            when (val result = ops.submitCode(runtime, login.id, trimmed)) {
                // Sent: the code has left the app, so it is not kept.
                is RuntimeAuthCall.Done -> state = state.copy(codeState = ComputerRuntimeSignInCodeState.Sent, code = "")
                RuntimeAuthCall.Superseded -> onSuperseded()
                is RuntimeAuthCall.Refused -> {
                    // Only the status and the server's code are read: never the request or the value.
                    val error = result.error
                    when {
                        error.code == "invalid_code" || error.status == 400 ->
                            state = state.copy(codeState = ComputerRuntimeSignInCodeState.Invalid)
                        error.status == 404 -> {
                            login.running = false
                            state = state.copy(code = "", failure = ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.LoginGone, true, error.traceId))
                        }
                        error.code == "computer_offline" -> {
                            // An offline Computer has already ended the login on its side.
                            login.running = false
                            state = state.copy(code = "", failure = ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ComputerOffline, true, error.traceId))
                        }
                        else -> state = state.copy(codeState = ComputerRuntimeSignInCodeState.SendFailed)
                    }
                }
            }
        }
    }

    /** Closing it, by any route, cancels a running login. */
    fun close() {
        if (closed) return
        closed = true
        val login = shown
        if (login != null && login.running) {
            login.running = false
            ops.cancelLogin(runtime, login.id)
        }
    }
}

/** The open sign-out confirm (web `RuntimeSignOutDialog`): one runtime, or one Pi provider. */
internal data class ComputerRuntimeSignOutState(
    val provider: RuntimeAuthSignedInProvider? = null,
    val submitting: Boolean = false,
    val problem: ComputerRuntimeAuthProblem? = null,
    val traceId: String? = null,
    val serverMessage: String? = null,
)

/** Web `PiSignInDialog`'s list. */
internal sealed interface ComputerRuntimePiProviderList {
    data object Loading : ComputerRuntimePiProviderList

    data class Failed(val failure: ComputerRuntimeAuthFailure) : ComputerRuntimePiProviderList

    data class Listed(val providers: List<RuntimeAuthProvider>) : ComputerRuntimePiProviderList
}

/** A row of Pi's Add Provider: an account sign-in, or an API key, of one provider. */
internal data class ComputerRuntimePiChoice(
    val account: Boolean,
    val providerId: String,
    /** Which of the provider's OAuth sign-ins (OpenCode lists several; Pi has one). */
    val methodIndex: Int = 0,
)

internal enum class ComputerRuntimePiStep { Choose, Key, Done }

/**
 * Pi's Add Provider (web `PiSignInDialog`): every provider pi lists on the Computer, an account
 * (the sign-in dialog takes over) or an API key typed here. The key lives in [apiKey] until it is
 * sent, and is dropped once saved or when the dialog closes; it is never logged.
 */
internal class ComputerRuntimePiSession(
    val runtime: RuntimeAuthRuntime,
    val machineId: String,
    private val ops: ComputerRuntimeAuthOps,
    private val scope: CoroutineScope,
    private val onAccount: (ComputerRuntimeSignInProvider) -> Unit,
    private val log: (String) -> Unit = {},
    private val onSuperseded: () -> Unit = {},
) {
    var list by mutableStateOf<ComputerRuntimePiProviderList>(ComputerRuntimePiProviderList.Loading)
        private set
    var chosen by mutableStateOf<ComputerRuntimePiChoice?>(null)
        private set
    var step by mutableStateOf(ComputerRuntimePiStep.Choose)
        private set
    var apiKey by mutableStateOf("")
        private set
    var connecting by mutableStateOf(false)
        private set
    var failure by mutableStateOf<ComputerRuntimeAuthFailure?>(null)
        private set
    var keyRefusedByServer by mutableStateOf(false)
        private set
    private var listAttempt = 0
    private var closed = false

    /** Pi would run a key starting with ! and fill in a $ name: said at once, never sent. */
    val keyRefusedHere: Boolean
        get() = apiKey.trim().let { it.isNotEmpty() && !runtime.literalApiKeyFits(it) }

    val chosenProvider: RuntimeAuthProvider?
        get() = chosen?.let { choice -> (list as? ComputerRuntimePiProviderList.Listed)?.providers?.firstOrNull { it.id == choice.providerId } }

    fun load() {
        val attempt = ++listAttempt
        list = ComputerRuntimePiProviderList.Loading
        scope.launch {
            val result = ops.providers(runtime)
            if (closed || attempt != listAttempt) return@launch
            log("computer_runtime_pi_providers result=${result.diagnosticsLabel()}")
            list =
                when (result) {
                    is RuntimeAuthCall.Done ->
                        when (val value = result.value) {
                            is RuntimeAuthProvidersResult.Listed -> ComputerRuntimePiProviderList.Listed(value.providers)
                            is RuntimeAuthProvidersResult.Failed ->
                                ComputerRuntimePiProviderList.Failed(providerResultFailure(value.reason, null, busy = false, connect = false))
                            is RuntimeAuthProvidersResult.Unsupported ->
                                ComputerRuntimePiProviderList.Failed(providerResultFailure(null, value.reason, busy = false, connect = false))
                        }
                    is RuntimeAuthCall.Refused ->
                        ComputerRuntimePiProviderList.Failed(
                            result.error.providerFailure(connect = false)
                                ?: ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProviderInvalidInput, true, result.error.traceId)
                        )
                    RuntimeAuthCall.Superseded -> {
                        onSuperseded()
                        return@launch
                    }
                }
        }
    }

    fun choose(choice: ComputerRuntimePiChoice) {
        chosen = choice
    }

    fun continueWithChoice() {
        val choice = chosen ?: return
        val provider = chosenProvider ?: return
        failure = null
        keyRefusedByServer = false
        apiKey = ""
        if (choice.account) {
            val method = provider.oauthMethods.getOrNull(choice.methodIndex) ?: return
            if (method.flow == RuntimeAuthProviderOAuthFlow.ComputerOnly) return
            if (ComputerRuntimeLoopbackRequired.contains(machineId, runtime, provider.id, method.label)) return
            onAccount(
                ComputerRuntimeSignInProvider(
                    id = provider.id,
                    // Pi's sign-in names its provider ("Anthropic (Claude Pro/Max)"); OpenCode's method does not.
                    label = if (runtime.choosesOAuthMethod) provider.label else method.label,
                    pastesAddress = method.flow == RuntimeAuthProviderOAuthFlow.PasteAddress,
                    oauthMethod = method.label.takeIf { runtime.choosesOAuthMethod },
                )
            )
        } else {
            if (provider.apiKeyEntry != RuntimeAuthProviderKeyEntry.Key) return
            step = ComputerRuntimePiStep.Key
        }
    }

    fun back() {
        if (connecting) return
        failure = null
        keyRefusedByServer = false
        apiKey = ""
        step = ComputerRuntimePiStep.Choose
    }

    fun apiKeyChanged(value: String) {
        apiKey = value
        keyRefusedByServer = false
    }

    fun connect() {
        val choice = chosen ?: return
        val key = apiKey.trim()
        if (choice.account || key.isEmpty() || keyRefusedHere || connecting) return
        connecting = true
        failure = null
        keyRefusedByServer = false
        scope.launch {
            val result = ops.connect(runtime, choice.providerId, key)
            if (closed) return@launch
            connecting = false
            when (result) {
                is RuntimeAuthCall.Done ->
                    when (val value = result.value) {
                        RuntimeAuthProviderConnectResult.Connected -> {
                            apiKey = ""
                            step = ComputerRuntimePiStep.Done
                        }
                        RuntimeAuthProviderConnectResult.Busy ->
                            failure =
                                if (runtime == RuntimeAuthRuntime.Opencode) {
                                    // OpenCode's key save waits for no sign-in: one running or waiting makes it busy.
                                    ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.SignInInProgress, true)
                                } else {
                                    providerResultFailure(null, null, busy = true, connect = true)
                                }
                        is RuntimeAuthProviderConnectResult.Failed -> failure = providerResultFailure(value.reason, null, busy = false, connect = true)
                        is RuntimeAuthProviderConnectResult.Unsupported -> failure = providerResultFailure(null, value.reason, busy = false, connect = true)
                    }
                is RuntimeAuthCall.Refused -> {
                    val refused = result.error.providerFailure(connect = true)
                    if (refused == null) keyRefusedByServer = true else failure = refused
                }
                RuntimeAuthCall.Superseded -> onSuperseded()
            }
        }
    }

    /** The key goes with the dialog. */
    fun close() {
        closed = true
        apiKey = ""
    }
}

internal enum class ComputerRuntimeProviderConnectStep { Choose, Details, Done }

/**
 * Provider-key runtime connect flow (Qwen Code; web `RuntimeProviderConnectDialog`): read the
 * providers the Computer's Qwen offers, pick one, then fill in its endpoint or base URL, model
 * when required, and API key. The key lives in [apiKey] only while unsent and is cleared on save,
 * Back, or dialog close; it is never logged.
 */
internal class ComputerRuntimeProviderConnectSession(
    val runtime: RuntimeAuthRuntime,
    private val ops: ComputerRuntimeAuthOps,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val onSuperseded: () -> Unit = {},
    private val onViewStale: () -> Unit = {},
) {
    var list by mutableStateOf<ComputerRuntimePiProviderList>(ComputerRuntimePiProviderList.Loading)
        private set
    var step by mutableStateOf(ComputerRuntimeProviderConnectStep.Choose)
        private set
    var chosenId by mutableStateOf<String?>(null)
        private set
    var endpointId by mutableStateOf<String?>(null)
        private set
    var baseUrl by mutableStateOf("")
        private set
    var model by mutableStateOf("")
        private set
    var apiKey by mutableStateOf("")
        private set
    var connecting by mutableStateOf(false)
        private set
    var failure by mutableStateOf<ComputerRuntimeAuthFailure?>(null)
        private set
    var fieldError by mutableStateOf<ComputerRuntimeProviderField?>(null)
        private set
    private var detailsFor: String? = null
    private var listAttempt = 0
    private var closed = false

    val chosenProvider: RuntimeAuthProvider?
        get() = chosenId?.let { id -> (list as? ComputerRuntimePiProviderList.Listed)?.providers?.firstOrNull { it.id == id } }

    val needsEndpoint: Boolean
        get() = chosenProvider?.endpoint is RuntimeAuthProviderEndpoint.Choice

    val needsBaseUrl: Boolean
        get() = chosenProvider?.endpoint is RuntimeAuthProviderEndpoint.Custom

    val needsModel: Boolean
        get() = chosenProvider?.needsModelIds == true

    val ready: Boolean
        get() {
            val provider = chosenProvider ?: return false
            if (apiKey.isBlank()) return false
            if (provider.endpoint is RuntimeAuthProviderEndpoint.Choice && endpointId == null) return false
            if (provider.endpoint is RuntimeAuthProviderEndpoint.Custom && baseUrl.isBlank()) return false
            if (provider.needsModelIds && model.isBlank()) return false
            return true
        }

    fun load() {
        val attempt = ++listAttempt
        list = ComputerRuntimePiProviderList.Loading
        scope.launch {
            val result = ops.providers(runtime)
            if (closed || attempt != listAttempt) return@launch
            log("computer_runtime_connect_providers runtime=${runtime.wire} result=${result.diagnosticsLabel()}")
            list =
                when (result) {
                    is RuntimeAuthCall.Done ->
                        when (val value = result.value) {
                            is RuntimeAuthProvidersResult.Listed -> ComputerRuntimePiProviderList.Listed(value.providers)
                            is RuntimeAuthProvidersResult.Failed ->
                                ComputerRuntimePiProviderList.Failed(providerResultFailure(value.reason, null, busy = false, connect = false))
                            is RuntimeAuthProvidersResult.Unsupported ->
                                ComputerRuntimePiProviderList.Failed(providerResultFailure(null, value.reason, busy = false, connect = false))
                        }
                    is RuntimeAuthCall.Refused ->
                        ComputerRuntimePiProviderList.Failed(
                            result.error.providerFailure(connect = false)
                                ?: ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProviderInvalidInput, true, result.error.traceId)
                        )
                    RuntimeAuthCall.Superseded -> {
                        onSuperseded()
                        return@launch
                    }
                }
        }
    }

    fun choose(providerId: String) {
        chosenId = providerId
    }

    fun continueWithChoice() {
        val provider = chosenProvider ?: return
        if (detailsFor != provider.id) {
            detailsFor = provider.id
            endpointId = null
            baseUrl = ""
            model = ""
            apiKey = ""
        }
        failure = null
        fieldError = null
        step = ComputerRuntimeProviderConnectStep.Details
    }

    fun back() {
        if (connecting) return
        detailsFor = null
        endpointId = null
        baseUrl = ""
        model = ""
        apiKey = ""
        failure = null
        fieldError = null
        step = ComputerRuntimeProviderConnectStep.Choose
    }

    fun endpointChanged(id: String) {
        endpointId = id
    }

    fun baseUrlChanged(value: String) {
        baseUrl = value
        if (fieldError == ComputerRuntimeProviderField.BaseUrl) fieldError = null
    }

    fun modelChanged(value: String) {
        model = value
        if (fieldError == ComputerRuntimeProviderField.Model) fieldError = null
    }

    fun apiKeyChanged(value: String) {
        apiKey = value
        if (fieldError == ComputerRuntimeProviderField.ApiKey) fieldError = null
    }

    fun connect() {
        val provider = chosenProvider ?: return
        if (!ready || connecting) return
        val resolvedBaseUrl =
            when (val ep = provider.endpoint) {
                RuntimeAuthProviderEndpoint.Fixed -> null
                is RuntimeAuthProviderEndpoint.Choice -> ep.options.firstOrNull { it.id == endpointId }?.url ?: return
                is RuntimeAuthProviderEndpoint.Custom -> baseUrl.trim()
            }
        val resolvedModelIds = if (provider.needsModelIds) listOf(model.trim()) else null
        val key = apiKey.trim()
        connecting = true
        failure = null
        fieldError = null
        scope.launch {
            val result = ops.connect(runtime, provider.id, key, baseUrl = resolvedBaseUrl, modelIds = resolvedModelIds)
            val value = (result as? RuntimeAuthCall.Done)?.value
            if (value == RuntimeAuthProviderConnectResult.Connected || (value as? RuntimeAuthProviderConnectResult.Failed)?.reason == "timed_out") {
                onViewStale()
            }
            if (closed) return@launch
            connecting = false
            log("computer_runtime_connect_provider runtime=${runtime.wire} result=${result.diagnosticsLabel()}")
            when (result) {
                is RuntimeAuthCall.Done ->
                    when (val outcome = result.value) {
                        RuntimeAuthProviderConnectResult.Connected -> {
                            apiKey = ""
                            step = ComputerRuntimeProviderConnectStep.Done
                        }
                        RuntimeAuthProviderConnectResult.Busy -> failure = providerResultFailure(null, null, busy = true, connect = true)
                        is RuntimeAuthProviderConnectResult.Failed -> failure = providerResultFailure(outcome.reason, null, busy = false, connect = true)
                        is RuntimeAuthProviderConnectResult.Unsupported -> failure = providerResultFailure(null, outcome.reason, busy = false, connect = true)
                    }
                is RuntimeAuthCall.Refused -> {
                    val field = result.error.providerFieldError()
                    if (field != null) {
                        fieldError = field
                    } else {
                        failure =
                            result.error.providerFailure(connect = true)
                                ?: ComputerRuntimeAuthFailure(ComputerRuntimeAuthProblem.ProviderInvalidInput, true, result.error.traceId)
                    }
                }
                RuntimeAuthCall.Superseded -> onSuperseded()
            }
        }
    }

    /** The key goes with the dialog. */
    fun close() {
        closed = true
        apiKey = ""
    }
}

/** The card's open dialog. */
internal sealed interface ComputerRuntimeAuthDialog {
    data class SignIn(val session: ComputerRuntimeSignInSession) : ComputerRuntimeAuthDialog

    data class SignOut(val state: ComputerRuntimeSignOutState) : ComputerRuntimeAuthDialog

    data class AddProvider(val session: ComputerRuntimePiSession) : ComputerRuntimeAuthDialog

    data class ConnectProvider(val session: ComputerRuntimeProviderConnectSession) : ComputerRuntimeAuthDialog
}

/**
 * One runtime card's sign-in (web `useRuntimeUsageCard`'s auth half): the Computer's runtime-auth
 * view (read through the store's 30 s cache, again on `machine:runtime_auth:updated` and after a
 * login or logout; an older read that lands after a newer one started is dropped), this runtime's
 * status, and the open dialog.
 */
internal class ComputerRuntimeAuthController(
    val serverId: String,
    val machineId: String,
    val raftRuntimeId: String,
    val runtime: RuntimeAuthRuntime,
    private val ops: ComputerRuntimeAuthOps,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val onIdentityChanged: () -> Unit = {},
    /** Wall clock for the update check's age (web `currentTimeMs`). */
    private val nowEpochMillis: () -> Long = ::defaultNowMillis,
) {
    var view by mutableStateOf<RuntimeAuthView?>(null)
        private set
    var dialog by mutableStateOf<ComputerRuntimeAuthDialog?>(null)
        private set

    /**
     * A sign-in on this card just succeeded (web `useRuntimeUsageCard.handleSignedIn`, slock #15786):
     * the card's usage reads again at once rather than keep the signed-out reading. Bound by the card
     * that shows this runtime's usage; null where none does.
     */
    var onSignedIn: (() -> Unit)? = null

    /** What the last Upgrade on this card learned (web `useRuntimeUpgrade`). */
    var upgrade by mutableStateOf<ComputerRuntimeUpgradeState>(ComputerRuntimeUpgradeState.Idle)
        private set
    private var readSeq = 0

    /**
     * Upgrade where the server offers it for this runtime (web `useOfferedRuntimeUpgrade`,
     * botiverse/slock #18017): keeps a running or settled outcome visible even if the post-upgrade
     * rescan drops this runtime from `upgradableRuntimes` (e.g. a `broken` outcome); callers gate
     * retry/Upgrade actions on [ComputerRuntimeUpgradeOffer.offered].
     */
    val upgradeOffer: ComputerRuntimeUpgradeOffer?
        get() {
            val offered = view?.upgradeOffered(runtime) == true
            return if (offered || upgrade != ComputerRuntimeUpgradeState.Idle) {
                ComputerRuntimeUpgradeOffer(upgrade, ::startUpgrade, offered = offered)
            } else {
                null
            }
        }

    /**
     * The Computer's update check for this runtime where Upgrade is offered and the check is under a
     * day old (web `runtimeUpdateOf`, slock #15429); null: Upgrade as before.
     */
    val updateCheck: RuntimeUpdateCheck?
        get() = view?.updateCheckOf(runtime, nowEpochMillis())

    /** What the card draws from [view] (web `SurfaceAuth`); null until the Computer's sign-in state is read. */
    val cardState: ComputerRuntimeAuthCardState?
        get() = view?.let { ComputerRuntimeAuthCardState(raftRuntimeId, runtime, it, upgrade = upgradeOffer, update = updateCheck) }

    /**
     * Upgrade, only on the person's press: the Computer runs the runtime's own updater, then
     * re-detects its runtimes; the view is read again whatever the answer (web `finally invalidate`).
     */
    fun startUpgrade() {
        if (upgrade == ComputerRuntimeUpgradeState.Running) return
        upgrade = ComputerRuntimeUpgradeState.Running
        scope.launch {
            val result = ops.upgrade(runtime)
            log("computer_runtime_upgrade runtime=${runtime.wire} result=${result.operationLabel()}")
            when (result) {
                is RuntimeAuthCall.Done -> upgrade = ComputerRuntimeUpgradeState.Done(result.value)
                is RuntimeAuthCall.Refused -> {
                    val (reason, serverMessage) = result.error.toOperationRefusal()
                    upgrade = ComputerRuntimeUpgradeState.Refused(reason, result.error.traceId, serverMessage)
                }
                RuntimeAuthCall.Superseded -> {
                    upgrade = ComputerRuntimeUpgradeState.Idle
                    superseded()
                    return@launch
                }
            }
            read(force = true)
        }
    }

    val status: RuntimeAuthStatus?
        get() = view?.statusOf(runtime)

    /** Signed out on the Computer: Pi with no stored sign-in may still run on a key in the environment. */
    val signedOut: Boolean
        get() = status is RuntimeAuthStatus.LoggedOut && !runtime.perProvider && !runtime.hasProviderKey

    fun read(force: Boolean = false) {
        val seq = ++readSeq
        scope.launch {
            val next = ops.view(force)
            // Not allowed to see it, or the read failed: the card stays as it is.
            if (seq == readSeq && next != null) view = next
        }
    }

    /** `machine:runtime_auth:updated` for this Computer, and this person's login pushes. */
    fun onRealtime(event: RealtimeEvent) {
        when (event) {
            is RuntimeAuthUpdated ->
                if (event.machineId == machineId) {
                    scope.launch {
                        ops.invalidate()
                        read()
                    }
                }
            is RuntimeAuthLoginEventPushed, is RuntimeAuthLoginResultPushed -> {
                (dialog as? ComputerRuntimeAuthDialog.SignIn)?.session?.onRealtime(event)
                if (event is RuntimeAuthLoginResultPushed && event.machineId == machineId && event.serverId == serverId) read(force = true)
            }
            else -> Unit
        }
    }

    fun openSignIn() {
        dispose()
        dialog =
            when {
                runtime.perProvider -> {
                    val session =
                        ComputerRuntimePiSession(
                            runtime = runtime,
                            machineId = machineId,
                            ops = ops,
                            scope = scope,
                            onAccount = { provider -> openProviderSignIn(provider) },
                            log = log,
                            onSuperseded = ::superseded,
                        )
                    session.load()
                    ComputerRuntimeAuthDialog.AddProvider(session)
                }
                runtime.hasProviderKey -> {
                    val session =
                        ComputerRuntimeProviderConnectSession(
                            runtime = runtime,
                            ops = ops,
                            scope = scope,
                            log = log,
                            onSuperseded = ::superseded,
                            onViewStale = { read(force = true) },
                        )
                    session.load()
                    ComputerRuntimeAuthDialog.ConnectProvider(session)
                }
                else -> ComputerRuntimeAuthDialog.SignIn(newSignIn(null).also { it.open() })
            }
    }

    /** Pi's account: the sign-in dialog takes over, named after the provider's sign-in. */
    private fun openProviderSignIn(provider: ComputerRuntimeSignInProvider) {
        (dialog as? ComputerRuntimeAuthDialog.AddProvider)?.session?.close()
        dialog = ComputerRuntimeAuthDialog.SignIn(newSignIn(provider).also { it.open() })
    }

    private fun newSignIn(provider: ComputerRuntimeSignInProvider?) =
        ComputerRuntimeSignInSession(
            serverId = serverId,
            machineId = machineId,
            runtime = runtime,
            provider = provider,
            ops = ops,
            scope = scope,
            log = log,
            onSuperseded = ::superseded,
            onSignedIn = { onSignedIn?.invoke() },
            onViewStale = { read(force = true) },
        )

    fun openSignOut(provider: RuntimeAuthSignedInProvider? = null) {
        if (runtime.perProvider && provider == null) return
        dispose()
        dialog = ComputerRuntimeAuthDialog.SignOut(ComputerRuntimeSignOutState(provider = provider))
    }

    /** The confirmed Sign Out: a refusal or a result other than signed out keeps the dialog open saying why. */
    fun confirmSignOut() {
        val open = dialog as? ComputerRuntimeAuthDialog.SignOut ?: return
        if (open.state.submitting) return
        dialog = open.copy(state = open.state.copy(submitting = true, problem = null, traceId = null, serverMessage = null))
        scope.launch {
            val result = ops.logout(runtime, open.state.provider?.id)
            log("computer_runtime_sign_out runtime=${runtime.wire} result=${result.diagnosticsLabel()}")
            val current = dialog as? ComputerRuntimeAuthDialog.SignOut
            read(force = true)
            when (result) {
                RuntimeAuthCall.Superseded -> superseded()
                is RuntimeAuthCall.Refused ->
                    if (current != null) {
                        dialog =
                            current.copy(
                                state =
                                    current.state.copy(
                                        submitting = false,
                                        problem = result.error.signOutProblem(),
                                        traceId = result.error.traceId,
                                        serverMessage = result.error.signOutServerMessageOrNull(),
                                    )
                            )
                    }
                is RuntimeAuthCall.Done -> {
                    val problem = result.value.signOutProblem(runtime)
                    dialog =
                        when {
                            current == null -> dialog
                            problem == null -> null
                            else -> current.copy(state = current.state.copy(submitting = false, problem = problem, serverMessage = null))
                        }
                }
            }
        }
    }

    fun closeDialog() {
        when (val open = dialog) {
            is ComputerRuntimeAuthDialog.SignIn -> open.session.close()
            is ComputerRuntimeAuthDialog.AddProvider -> open.session.close()
            is ComputerRuntimeAuthDialog.ConnectProvider -> open.session.close()
            is ComputerRuntimeAuthDialog.SignOut -> if (open.state.submitting) return
            null -> Unit
        }
        val signedIn = (dialog as? ComputerRuntimeAuthDialog.SignIn)?.session?.state?.done == true
        val saved =
            (dialog as? ComputerRuntimeAuthDialog.AddProvider)?.session?.step == ComputerRuntimePiStep.Done ||
                (dialog as? ComputerRuntimeAuthDialog.ConnectProvider)?.session?.step == ComputerRuntimeProviderConnectStep.Done
        dialog = null
        if (signedIn || saved) read(force = true)
    }

    /** The page went away: a running login ends too. */
    fun dispose() {
        (dialog as? ComputerRuntimeAuthDialog.SignIn)?.session?.close()
        (dialog as? ComputerRuntimeAuthDialog.AddProvider)?.session?.close()
        (dialog as? ComputerRuntimeAuthDialog.ConnectProvider)?.session?.close()
    }

    private fun superseded() {
        dispose()
        dialog = null
        view = null
        onIdentityChanged()
    }
}

private fun RuntimeAuthCall<*>.diagnosticsLabel(): String =
    when (this) {
        is RuntimeAuthCall.Done -> "done"
        is RuntimeAuthCall.Refused -> "refused:${error.status ?: "none"}:${error.code ?: "none"}"
        RuntimeAuthCall.Superseded -> "superseded"
    }

private fun RuntimeAuthLoginOutcome.diagnosticsLabel(): String =
    when (this) {
        is RuntimeAuthLoginOutcome.LoggedIn -> "logged_in"
        is RuntimeAuthLoginOutcome.Failed -> "failed:$reason"
        RuntimeAuthLoginOutcome.Cancelled -> "cancelled"
        is RuntimeAuthLoginOutcome.Unsupported -> "unsupported:$reason"
        RuntimeAuthLoginOutcome.Busy -> "busy"
    }
