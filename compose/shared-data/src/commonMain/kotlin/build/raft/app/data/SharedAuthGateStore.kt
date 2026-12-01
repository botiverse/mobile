package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import build.raft.app.resources.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SharedAuthGateStore(
    private val restoreSession: suspend () -> SharedAuthResult<StoredAuthSession>,
    private val cachedSession: suspend () -> StoredAuthSession? = { null },
    private val scope: CoroutineScope,
    private val diagnosticsLogger: (String) -> Unit = {},
    /**
     * Hands 6134cf15: how long the cached-ready launch waits for auth/me before it stops gating Home
     * on it. The request keeps running and still lands its result; only the wait is bounded, so a
     * hung request on a recovering network cannot keep every Home tap blocked.
     */
    private val cachedRestoreConfirmDeadlineMs: Long = CachedRestoreConfirmDeadlineMs,
    /** Backoff between background re-confirmations after a failed cached-ready restore. */
    private val cachedRestoreRetryDelaysMs: List<Long> = CachedRestoreRetryDelaysMs,
) {
    private val _state = MutableStateFlow<SharedAuthGateState>(SharedAuthGateState.Restoring)
    val state: StateFlow<SharedAuthGateState> = _state.asStateFlow()

    private var restoreJob: Job? = null
    private var retryJob: Job? = null

    fun dispatch(intent: SharedAuthGateIntent) {
        when (intent) {
            SharedAuthGateIntent.Restore,
            SharedAuthGateIntent.Retry -> {
                restoreJob?.cancel()
                restoreJob =
                    scope.launch {
                        restore()
                    }
            }
            SharedAuthGateIntent.RefreshSilently -> {
                // A same-account session change (typically the token rotation done by the restore that is
                // running) must not cancel that restore and start over: the running one re-reads the latest
                // session and already lands the result. Restarting doubled every request of a cold start
                // (Hands 79db9fe6: a second auth/me + /servers after the refresh).
                if (restoreJob?.isActive == true) {
                    diagnosticsLogger("auth_gate_refresh_silently_joined reason=restore_in_flight")
                    return
                }
                restoreJob =
                    scope.launch {
                        refreshSilently()
                    }
            }
            is SharedAuthGateIntent.SignedIn ->
                setExplicitGateState(intent.session.asGateState(), source = "signed_in")
            is SharedAuthGateIntent.ServerReady ->
                setExplicitGateState(SharedAuthGateState.Ready(intent.session), source = "server_ready")
            is SharedAuthGateIntent.ResumeQaBootstrap ->
                setExplicitGateState(SharedAuthGateState.Ready(intent.session.copy(qaBootstrapLaunchAuthorized = true)), source = "qa_bootstrap_resume")
            SharedAuthGateIntent.ShowSignIn ->
                setExplicitGateState(SharedAuthGateState.AuthRequired, source = "show_sign_in")
            SharedAuthGateIntent.SignedOut ->
                setExplicitGateState(SharedAuthGateState.AuthRequired, source = "signed_out")
        }
    }

    fun clear() {
        restoreJob?.cancel()
        restoreJob = null
        cancelCachedRestoreRetry()
    }

    suspend fun accept(intent: SharedAuthGateIntent) {
        when (intent) {
            SharedAuthGateIntent.Restore,
            SharedAuthGateIntent.Retry -> restore()
            SharedAuthGateIntent.RefreshSilently -> refreshSilently()
            is SharedAuthGateIntent.SignedIn ->
                setExplicitGateState(intent.session.asGateState(), source = "signed_in")
            is SharedAuthGateIntent.ServerReady ->
                setExplicitGateState(SharedAuthGateState.Ready(intent.session), source = "server_ready")
            is SharedAuthGateIntent.ResumeQaBootstrap ->
                setExplicitGateState(SharedAuthGateState.Ready(intent.session.copy(qaBootstrapLaunchAuthorized = true)), source = "qa_bootstrap_resume")
            SharedAuthGateIntent.ShowSignIn,
            SharedAuthGateIntent.SignedOut ->
                setExplicitGateState(SharedAuthGateState.AuthRequired, source = intent.logSource)
        }
    }

    private suspend fun restore() {
        cancelCachedRestoreRetry()
        setGateState(SharedAuthGateState.Restoring, source = "restore_start")
        val cachedReady =
            runCatchingPreservingCancellation { cachedSession()?.takeIf { it.isColdStartCachedReadyEligible() } }
                .getOrElse { throwable ->
                    diagnosticsLogger(
                        "auth_gate_cached_ready_exception errorType=${throwable.safeAuthGateDiagnosticsType()} fallback=restore"
                    )
                    null
                }
        if (cachedReady != null) {
            setGateState(
                SharedAuthGateState.Ready(
                    session = cachedReady,
                    phase = SharedAuthReadyPhase.CachedRestorePending
                ),
                source = "restore_cached_ready"
            )
            restoreAfterCachedReady(cachedReady)
            return
        }
        restoreCold()
    }

    private suspend fun restoreCold() {
        try {
            setGateState(
                when (val result = restoreSession()) {
                    is SharedAuthResult.Success -> result.data.asGateState()
                    SharedAuthResult.Unauthenticated -> SharedAuthGateState.AuthRequired
                    is SharedAuthResult.Failure -> SharedAuthGateState.Error(result.userMessage)
                },
                source = "restore_result"
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            diagnosticsLogger(
                "auth_gate_restore_exception errorType=${throwable.safeAuthGateDiagnosticsType()} mapped=restore_error"
            )
            setGateState(
                SharedAuthGateState.Error(Res.string.auth_error_restore_session.desc()),
                source = "restore_exception"
            )
        }
    }

    private suspend fun restoreAfterCachedReady(previousReady: StoredAuthSession) {
        // Launched in the store scope, not as a child: the restore job must finish the moment its
        // result lands, or a silent refresh dispatched right after would be joined to it and lost.
        val deadline =
            scope.launch {
                delay(cachedRestoreConfirmDeadlineMs)
                val current = _state.value
                if (
                    current is SharedAuthGateState.Ready &&
                    current.phase == SharedAuthReadyPhase.CachedRestorePending &&
                    current.session.user.id == previousReady.user.id
                ) {
                    diagnosticsLogger(
                        "auth_gate_restore_background_deadline deadlineMs=$cachedRestoreConfirmDeadlineMs keeping_ready=true"
                    )
                    setGateState(
                        current.copy(phase = SharedAuthReadyPhase.CachedRestoreCompleted),
                        source = "restore_background_deadline_keep_ready"
                    )
                }
            }
        try {
            if (!restoreAfterCachedReadyAttempt(previousReady, retry = 0)) {
                scheduleCachedRestoreRetry(previousReady)
            }
        } finally {
            deadline.cancel()
        }
    }

    /**
     * After a failed cached-ready confirmation, keep re-confirming in the background with backoff so
     * the session is confirmed once the network is back, without holding the caller of the restore.
     */
    private fun scheduleCachedRestoreRetry(previousReady: StoredAuthSession) {
        retryJob?.cancel()
        retryJob =
            scope.launch {
                for ((index, delayMs) in cachedRestoreRetryDelaysMs.withIndex()) {
                    val retry = index + 1
                    diagnosticsLogger("auth_gate_restore_background_retry_scheduled retry=$retry delayMs=$delayMs")
                    delay(delayMs)
                    val current = _state.value
                    if (current !is SharedAuthGateState.Ready || current.session.user.id != previousReady.user.id) {
                        diagnosticsLogger("auth_gate_restore_background_retry_abandoned reason=state_changed")
                        return@launch
                    }
                    if (restoreAfterCachedReadyAttempt(previousReady, retry)) return@launch
                }
                diagnosticsLogger("auth_gate_restore_background_retry_exhausted retries=${cachedRestoreRetryDelaysMs.size}")
            }
    }

    private fun cancelCachedRestoreRetry() {
        retryJob?.cancel()
        retryJob = null
    }

    /** One cached-ready confirmation; true once it settled (confirmed or signed out), false to retry. */
    private suspend fun restoreAfterCachedReadyAttempt(previousReady: StoredAuthSession, retry: Int): Boolean {
        val source = if (retry == 0) "restore_background_result" else "restore_background_retry_result"
        try {
            when (val result = restoreSession()) {
                is SharedAuthResult.Success -> {
                    setGateState(result.data.asGateState().withCompletedCachedRestore(), source = source)
                    return true
                }
                SharedAuthResult.Unauthenticated -> {
                    setGateState(SharedAuthGateState.AuthRequired, source = source)
                    return true
                }
                is SharedAuthResult.Failure -> {
                    diagnosticsLogger(
                        "auth_gate_restore_background_failure code=${result.code} message=${result.message.authGateDiagnosticsToken()} keeping_ready=true"
                    )
                    // A retry that fails again leaves the (already completed) Ready state as it is.
                    if (retry == 0) setGateState(
                        SharedAuthGateState.Ready(
                            session = previousReady,
                            phase = SharedAuthReadyPhase.CachedRestoreCompleted
                        ),
                        source = "restore_background_keep_ready"
                    )
                    return false
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            diagnosticsLogger(
                "auth_gate_restore_background_exception errorType=${throwable.safeAuthGateDiagnosticsType()} keeping_ready=true"
            )
            // A retry that fails again leaves the (already completed) Ready state as it is.
            if (retry == 0) setGateState(
                SharedAuthGateState.Ready(
                    session = previousReady,
                    phase = SharedAuthReadyPhase.CachedRestoreCompleted
                ),
                source = "restore_background_exception_keep_ready"
            )
            return false
        }
    }

    private suspend fun refreshSilently() {
        val previousReady = _state.value as? SharedAuthGateState.Ready
        if (previousReady == null) {
            restore()
            return
        }
        try {
            when (val result = restoreSession()) {
                is SharedAuthResult.Success ->
                    setGateState(result.data.asGateState(), source = "silent_refresh_result")
                SharedAuthResult.Unauthenticated ->
                    setGateState(SharedAuthGateState.AuthRequired, source = "silent_refresh_result")
                is SharedAuthResult.Failure -> {
                    diagnosticsLogger(
                        "auth_gate_silent_refresh_failure code=${result.code} message=${result.message.authGateDiagnosticsToken()} keeping_ready=true"
                    )
                    setGateState(
                        previousReady.completedAfterCachedRestore(),
                        source = "silent_refresh_keep_ready"
                    )
                }
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (throwable: Throwable) {
            diagnosticsLogger(
                "auth_gate_silent_refresh_exception errorType=${throwable.safeAuthGateDiagnosticsType()} keeping_ready=true"
            )
            setGateState(
                previousReady.completedAfterCachedRestore(),
                source = "silent_refresh_exception_keep_ready"
            )
        }
    }

    private fun setGateState(nextState: SharedAuthGateState, source: String) {
        _state.value = nextState
        diagnosticsLogger(
            "auth_gate_state source=$source state=${nextState.diagnosticsName()} selectedServer=${nextState.hasSelectedServer()}"
        )
    }

    private fun setExplicitGateState(nextState: SharedAuthGateState, source: String) {
        restoreJob?.cancel()
        restoreJob = null
        cancelCachedRestoreRetry()
        setGateState(nextState, source)
    }

}

class SharedAuthGateViewModel(
    private val authDataSource: SharedAuthDataSource
) : ViewModel() {
    private val storeDelegate =
        lazy {
            SharedAuthGateStore(
                restoreSession = { authDataSource.restoreSession() },
                cachedSession = {
                    (authDataSource.currentSession() as? SharedAuthResult.Success)?.data
                },
                scope = viewModelScope,
                diagnosticsLogger = { message -> authDataSource.logDiagnostics(message) }
            )
        }
    private val store: SharedAuthGateStore by storeDelegate
    val state: StateFlow<SharedAuthGateState>
        get() = store.state

    fun dispatch(intent: SharedAuthGateIntent) {
        store.dispatch(intent)
    }

    suspend fun accept(intent: SharedAuthGateIntent) {
        store.accept(intent)
    }

    override fun onCleared() {
        if (storeDelegate.isInitialized()) {
            store.clear()
        }
        super.onCleared()
    }
}

sealed interface SharedAuthGateIntent {
    data object Restore : SharedAuthGateIntent
    data object Retry : SharedAuthGateIntent
    data object RefreshSilently : SharedAuthGateIntent
    data object ShowSignIn : SharedAuthGateIntent
    data object SignedOut : SharedAuthGateIntent
    data class SignedIn(val session: StoredAuthSession) : SharedAuthGateIntent
    data class ServerReady(val session: StoredAuthSession) : SharedAuthGateIntent
    data class ResumeQaBootstrap(val session: StoredAuthSession) : SharedAuthGateIntent
}

sealed interface SharedAuthGateState {
    data object Restoring : SharedAuthGateState
    data object AuthRequired : SharedAuthGateState
    data class EmailVerificationRequired(val session: StoredAuthSession) : SharedAuthGateState
    data class ProfileSetupRequired(val session: StoredAuthSession) : SharedAuthGateState
    data class ServerRequired(val session: StoredAuthSession) : SharedAuthGateState
    data class Ready(
        val session: StoredAuthSession,
        val phase: SharedAuthReadyPhase = SharedAuthReadyPhase.Confirmed
    ) : SharedAuthGateState
    data class BootstrapRecoveryRequired(val session: StoredAuthSession) : SharedAuthGateState
    /** Restore failed; [message] is what the error page says, in the app language. */
    data class Error(val message: StringDesc) : SharedAuthGateState
}

/** See [SharedAuthGateStore]'s `cachedRestoreConfirmDeadlineMs`. */
const val CachedRestoreConfirmDeadlineMs: Long = 8_000L

/** Background re-confirmation backoff after a failed cached-ready restore (then it stops). */
val CachedRestoreRetryDelaysMs: List<Long> = listOf(2_000L, 5_000L, 15_000L, 30_000L, 60_000L)

enum class SharedAuthReadyPhase {
    Confirmed,
    CachedRestorePending,
    CachedRestoreCompleted
}

private fun SharedAuthGateState.withCompletedCachedRestore(): SharedAuthGateState =
    if (this is SharedAuthGateState.Ready) {
        copy(phase = SharedAuthReadyPhase.CachedRestoreCompleted)
    } else {
        this
    }

private fun SharedAuthGateState.Ready.completedAfterCachedRestore(): SharedAuthGateState.Ready =
    if (phase == SharedAuthReadyPhase.CachedRestorePending) {
        copy(phase = SharedAuthReadyPhase.CachedRestoreCompleted)
    } else {
        this
    }

private fun StoredAuthSession.asGateState(): SharedAuthGateState =
    if (qaBootstrap != null && !qaBootstrapLaunchAuthorized) {
        SharedAuthGateState.BootstrapRecoveryRequired(this)
    } else if (user.emailVerified == false) {
        SharedAuthGateState.EmailVerificationRequired(this)
    } else if (user.requiresProfileSetup) {
        SharedAuthGateState.ProfileSetupRequired(this)
    } else if (selectedServerId.isNullOrBlank()) {
        SharedAuthGateState.ServerRequired(this)
    } else {
        SharedAuthGateState.Ready(this)
    }

@RaftCoreInternalApi fun StoredAuthSession.isColdStartCachedReadyEligible(): Boolean =
    qaBootstrap == null &&
    user.id.isNotBlank() &&
        accessToken.isNotBlank() &&
        !selectedServerId.isNullOrBlank() &&
        servers.any { it.id == selectedServerId } &&
        asGateState() is SharedAuthGateState.Ready

private val SharedAuthGateIntent.logSource: String
    get() =
        when (this) {
            SharedAuthGateIntent.Restore -> "restore"
            SharedAuthGateIntent.Retry -> "retry"
            SharedAuthGateIntent.RefreshSilently -> "refresh_silently"
            SharedAuthGateIntent.ShowSignIn -> "show_sign_in"
            SharedAuthGateIntent.SignedOut -> "signed_out"
            is SharedAuthGateIntent.SignedIn -> "signed_in"
            is SharedAuthGateIntent.ServerReady -> "server_ready"
            is SharedAuthGateIntent.ResumeQaBootstrap -> "qa_bootstrap_resume"
        }

private fun SharedAuthGateState.diagnosticsName(): String =
    when (this) {
        SharedAuthGateState.Restoring -> "restoring"
        SharedAuthGateState.AuthRequired -> "auth_required"
        is SharedAuthGateState.EmailVerificationRequired -> "email_verification_required"
        is SharedAuthGateState.ProfileSetupRequired -> "profile_setup_required"
        is SharedAuthGateState.ServerRequired -> "server_required"
        is SharedAuthGateState.Ready -> "ready"
        is SharedAuthGateState.BootstrapRecoveryRequired -> "qa_bootstrap_recovery"
        is SharedAuthGateState.Error -> "error"
    }

private fun SharedAuthGateState.hasSelectedServer(): Boolean =
    when (this) {
        is SharedAuthGateState.Ready -> !session.selectedServerId.isNullOrBlank()
        is SharedAuthGateState.ServerRequired -> !session.selectedServerId.isNullOrBlank()
        is SharedAuthGateState.EmailVerificationRequired -> !session.selectedServerId.isNullOrBlank()
        is SharedAuthGateState.ProfileSetupRequired -> !session.selectedServerId.isNullOrBlank()
        is SharedAuthGateState.BootstrapRecoveryRequired -> false
        SharedAuthGateState.AuthRequired,
        is SharedAuthGateState.Error,
        SharedAuthGateState.Restoring -> false
    }

private fun Throwable.safeAuthGateDiagnosticsType(): String =
    this::class.simpleName?.takeIf { it.isNotBlank() } ?: "Throwable"

private fun String.authGateDiagnosticsToken(): String =
    trim()
        .replace(Regex("\\s+"), "_")
        .take(64)
        .ifBlank { "blank" }
