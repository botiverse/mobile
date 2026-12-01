package build.raft.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * Hands 6134cf15 (artin): right after a network outage, the cold-start auth/me of the cached-ready
 * restore hung while other requests already went through, so the gate sat in CachedRestorePending
 * and every Home tap was dropped until the app was restarted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedAuthGateStoreSlowRestoreTest {
    @Test
    fun hungAuthMeStopsGatingAfterTheDeadlineAndItsLateAnswerStillLands() = runTest {
        val cached = session()
        val restored = cached.copy(accessToken = "access-token-2")
        val hanging = CompletableDeferred<SharedAuthResult<StoredAuthSession>>()
        val logs = mutableListOf<String>()
        val store =
            SharedAuthGateStore(
                restoreSession = { hanging.await() },
                cachedSession = { cached },
                scope = backgroundScope,
                diagnosticsLogger = logs::add,
            )

        store.dispatch(SharedAuthGateIntent.Restore)
        runCurrent()
        assertEquals(SharedAuthGateState.Ready(cached, SharedAuthReadyPhase.CachedRestorePending), store.state.value)

        advanceTimeBy(CachedRestoreConfirmDeadlineMs - 1)
        runCurrent()
        assertEquals(SharedAuthReadyPhase.CachedRestorePending, (store.state.value as SharedAuthGateState.Ready).phase)

        advanceTimeBy(2)
        runCurrent()
        assertEquals(SharedAuthGateState.Ready(cached, SharedAuthReadyPhase.CachedRestoreCompleted), store.state.value)
        assertContains(logs, "auth_gate_restore_background_deadline deadlineMs=$CachedRestoreConfirmDeadlineMs keeping_ready=true")

        // The network comes back: the same request answers and confirms the session.
        hanging.complete(SharedAuthResult.Success(restored))
        runCurrent()
        assertEquals(SharedAuthGateState.Ready(restored, SharedAuthReadyPhase.CachedRestoreCompleted), store.state.value)
        assertContains(logs, "auth_gate_state source=restore_background_result state=ready selectedServer=true")
    }

    @Test
    fun failedCachedRestoreRetriesWithBackoffUntilTheNetworkIsBack() = runTest {
        val cached = session()
        val restored = cached.copy(accessToken = "access-token-2")
        val answers =
            ArrayDeque(
                listOf<SharedAuthResult<StoredAuthSession>>(
                    SharedAuthResult.Failure(SharedAuthErrorCode.Network, "offline"),
                    SharedAuthResult.Failure(SharedAuthErrorCode.Network, "offline"),
                    SharedAuthResult.Success(restored),
                )
            )
        var calls = 0
        val logs = mutableListOf<String>()
        val store =
            SharedAuthGateStore(
                restoreSession = {
                    calls += 1
                    answers.removeFirst()
                },
                cachedSession = { cached },
                scope = backgroundScope,
                diagnosticsLogger = logs::add,
                cachedRestoreRetryDelaysMs = listOf(1_000L, 3_000L, 10_000L),
            )

        store.accept(SharedAuthGateIntent.Restore)
        assertEquals(SharedAuthGateState.Ready(cached, SharedAuthReadyPhase.CachedRestoreCompleted), store.state.value)
        assertEquals(1, calls)

        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(2, calls)
        // A failed retry leaves the usable Ready state alone.
        assertEquals(SharedAuthGateState.Ready(cached, SharedAuthReadyPhase.CachedRestoreCompleted), store.state.value)

        advanceTimeBy(3_001)
        runCurrent()
        assertEquals(3, calls)
        assertEquals(SharedAuthGateState.Ready(restored, SharedAuthReadyPhase.CachedRestoreCompleted), store.state.value)
        assertContains(logs, "auth_gate_state source=restore_background_retry_result state=ready selectedServer=true")

        // Confirmed: no further retries.
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(3, calls)
    }

    @Test
    fun signOutCancelsPendingRetries() = runTest {
        val cached = session()
        var calls = 0
        val store =
            SharedAuthGateStore(
                restoreSession = {
                    calls += 1
                    SharedAuthResult.Failure(SharedAuthErrorCode.Network, "offline")
                },
                cachedSession = { cached },
                scope = backgroundScope,
                cachedRestoreRetryDelaysMs = listOf(1_000L, 1_000L),
            )

        store.accept(SharedAuthGateIntent.Restore)
        store.dispatch(SharedAuthGateIntent.SignedOut)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(SharedAuthGateState.AuthRequired, store.state.value)
    }

    private fun session(): StoredAuthSession =
        StoredAuthSession(
            user =
                StoredAuthUser(
                    id = "user-1",
                    email = "user@slock.ai",
                    displayName = "Artin",
                    profileSetupCompletedAt = "legacy_complete"
                ),
            accessToken = "access-token",
            refreshToken = "refresh-token",
            selectedServerId = "server-1",
            selectedServerSlug = "slock",
            servers = listOf(StoredAuthServer(id = "server-1", name = "Slock", slug = "slock"))
        )
}
