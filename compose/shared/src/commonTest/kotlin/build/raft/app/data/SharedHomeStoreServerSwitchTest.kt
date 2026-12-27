package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * artin 10-23 (dots.jpg): a server switch never finished — the target kept its pending marker
 * and the header spinner kept spinning. Every way a switch can end must clear the pending
 * server and stop the spinner; the ways that don't bring the server's Home count a failure
 * (the UI shows "Could not switch servers" once, web ServerSwitcherMenu `switchFailed`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedHomeStoreServerSwitchTest {
    @Test
    fun aSwitchThatLoadsClearsPendingWithoutAFailure() = runTest {
        val h = harness()
        h.store.accept(SharedHomeIntent.SelectServer("server-2"))
        assertEquals("server-2", h.serverId())
        assertNull(h.switch().pendingServerId)
        assertEquals(0, h.switch().failureCount, h.logs.joinToString("\n"))
        assertFalse(h.refreshing())
        h.close()
    }

    @Test
    fun aSwitchWhoseLoadFailsOrThrowsStopsWaitingAndCountsAFailure() = runTest {
        listOf(Outcome.Error, Outcome.Throw).forEach { outcome ->
            val h = harness()
            h.api.outcomes["server-2"] = outcome
            h.store.accept(SharedHomeIntent.SelectServer("server-2"))
            assertNull(h.switch().pendingServerId, "$outcome: the list stops waiting")
            assertEquals("server-2", h.switch().failedServerId, "$outcome")
            assertEquals(1, h.switch().failureCount, "$outcome: one failure to show")
            assertFalse(h.refreshing(), "$outcome: no spinner left")
            h.close()
        }
    }

    @Test
    fun aSwitchWhoseResultIsDroppedStopsWaiting() = runTest {
        // The root cause: the load's result was dropped (here the auth authority moved to
        // another server while the request was on the network) and nothing ended the switch.
        val h = harness()
        val gate = h.api.gate("server-2")
        val switching = launch { h.store.accept(SharedHomeIntent.SelectServer("server-2")) }
        runCurrent()
        assertEquals("server-2", h.switch().pendingServerId)
        h.auth.updateSelectedServer(serverId = "server-1", serverSlug = "one")
        gate.complete(Unit)
        switching.join()
        assertNull(h.switch().pendingServerId)
        assertEquals(1, h.switch().failureCount)
        assertFalse(h.refreshing())
        h.close()
    }

    @Test
    fun aHungSwitchTimesOutAndALateLoadStillLands() = runTest {
        val h = harness(timeoutMillis = 1_000L)
        val gate = h.api.gate("server-2")
        val switching = launch { h.store.accept(SharedHomeIntent.SelectServer("server-2")) }
        runCurrent()
        advanceTimeBy(999L)
        runCurrent()
        assertEquals("server-2", h.switch().pendingServerId, "still within the timeout")
        advanceTimeBy(2L)
        runCurrent()
        assertNull(h.switch().pendingServerId, "the timeout ends the wait")
        assertEquals(1, h.switch().failureCount)
        assertFalse(h.refreshing())

        gate.complete(Unit)
        switching.join()
        assertEquals("server-2", h.serverId(), "the late Home still lands")
        assertNull(h.switch().pendingServerId)
        assertEquals(1, h.switch().failureCount, "and doesn't count again")
        h.close()
    }

    @Test
    fun reselectingTheServerBeingSwitchedToKeepsWaitingForItsLoad() = runTest {
        // The photo's case: the cached Home of the target shows (it is "current", with the
        // spinner) while its load is out; tapping it again is a refresh of that server.
        val h = harness()
        h.store.accept(SharedHomeIntent.SelectServer("server-2"))
        h.store.accept(SharedHomeIntent.SelectServer("server-1"))
        val gate = h.api.gate("server-2")
        val first = launch { h.store.accept(SharedHomeIntent.SelectServer("server-2")) }
        runCurrent()
        assertEquals("server-2", h.serverId(), "the cached Home shows")
        assertTrue(h.refreshing())
        assertEquals("server-2", h.switch().pendingServerId)

        h.store.accept(SharedHomeIntent.SelectServer("server-2"))
        assertNull(h.switch().pendingServerId, "the re-select's own load brought the server")
        assertFalse(h.refreshing())

        gate.complete(Unit)
        first.join()
        assertNull(h.switch().pendingServerId)
        assertEquals(0, h.switch().failureCount, "the superseded first load fails nothing")
        h.close()
    }

    @Test
    fun switchingAgainMidSwitchWaitsForTheNewTargetOnly() = runTest {
        val h = harness()
        val gateTwo = h.api.gate("server-2")
        val first = launch { h.store.accept(SharedHomeIntent.SelectServer("server-2")) }
        runCurrent()
        val gateThree = h.api.gate("server-3")
        val second = launch { h.store.accept(SharedHomeIntent.SelectServer("server-3")) }
        runCurrent()
        assertEquals("server-3", h.switch().pendingServerId)

        gateTwo.complete(Unit)
        first.join()
        assertEquals("server-3", h.switch().pendingServerId, "the superseded load neither lands nor fails the new switch")
        assertEquals(0, h.switch().failureCount, h.logs.joinToString("\n"))

        gateThree.complete(Unit)
        second.join()
        assertEquals("server-3", h.serverId())
        assertNull(h.switch().pendingServerId)
        assertEquals(0, h.switch().failureCount, h.logs.joinToString("\n"))
        h.close()
    }

    @Test
    fun lifecycleRetiredDuringServerSwitchDoesNotCountFailureAndRecoversOnForeground() = runTest {
        // Hands a118ec6f: screen lock / backgrounding mid-server-switch retires in-flight
        // GET /api/channels/dm (or GET /api/channels) with code=0 + network_request_lifecycle_retired.
        // Unlock/foreground must land on the target server with its DM list loaded and ZERO failure toast.
        listOf(true, false).forEach { failDirectMessages ->
            val h = harness(timeoutMillis = 15_000L)
            val retiredResponse =
                HomeNetworkResponse(
                    code = 0,
                    bodyText = null,
                    errorBodyText = RAFT_NETWORK_LIFECYCLE_RETIRED_CODE,
                )
            if (failDirectMessages) {
                h.api.directMessagesResponses["server-2"] = retiredResponse
            } else {
                h.api.channelsResponses["server-2"] = retiredResponse
            }

            h.store.accept(SharedHomeIntent.SelectServer("server-2"))

            assertNull(h.switch().pendingServerId, "failDirectMessages=$failDirectMessages: pending cleared")
            assertEquals("server-2", h.switch().selectedServerId, "target server selection preserved")
            assertEquals("server-2", h.auth.readSession()?.currentServerId, "auth authority stays on target server")
            assertNull(h.switch().failedServerId, "lifecycle retirement is not a switch failure")
            assertEquals(0, h.switch().failureCount, "no failure toast count bump: ${h.logs.joinToString("\n")}")
            assertFalse(h.refreshing(), "no stuck spinner")
            assertTrue(
                h.logs.any { "home_server_switch_deferred reason=lifecycle_retired" in it },
                h.logs.joinToString("\n"),
            )

            // Phone stays locked for 76 seconds (well past the 15s switch watchdog timeout):
            // watchdog must have been cancelled so failureCount remains 0.
            advanceTimeBy(76_000L)
            runCurrent()
            assertEquals(0, h.switch().failureCount, "watchdog must not fire after lifecycle retirement")

            // User unlocks phone -> foreground reconcile loads target server cleanly with its DM list.
            h.api.directMessagesResponses.remove("server-2")
            h.api.channelsResponses.remove("server-2")
            h.store.accept(SharedHomeIntent.ForegroundRefresh)

            assertEquals("server-2", h.serverId(), "must land on target server after foreground reconcile")
            assertEquals(listOf("dm-server-2"), h.directMessageIds(), "target server DM list must be loaded")
            assertNull(h.switch().pendingServerId)
            assertNull(h.switch().failedServerId)
            assertEquals(0, h.switch().failureCount, "ZERO failure toast after recovery: ${h.logs.joinToString("\n")}")
            assertFalse(h.refreshing())
            h.close()
        }
    }

    @Test
    fun realNetworkErrorsDuringServerSwitchStillCountFailure() = runTest {
        val realFailures =
            listOf(
                "plain_http_0" to HomeNetworkResponse(code = 0, bodyText = null, errorBodyText = null),
                "timeout" to HomeNetworkResponse(code = 0, bodyText = null, errorBodyText = """{"error":"network_timeout"}"""),
                "mutation_unknown" to HomeNetworkResponse(code = 0, bodyText = null, errorBodyText = "network_request_mutation_outcome_unknown"),
                "http_500" to HomeNetworkResponse(code = 500, bodyText = null, errorBodyText = """{"error":"internal"}"""),
            )
        realFailures.forEach { (label, response) ->
            val h = harness()
            h.api.directMessagesResponses["server-2"] = response

            h.store.accept(SharedHomeIntent.SelectServer("server-2"))

            assertNull(h.switch().pendingServerId, "$label: pending cleared")
            assertEquals("server-2", h.switch().failedServerId, "$label: failed server recorded")
            assertEquals(1, h.switch().failureCount, "$label: real network error must still bump failureCount")
            assertFalse(h.refreshing(), "$label: no stuck spinner")
            h.close()
        }
    }

    @Test
    fun externallyCreatedServerAfterEarlierSwitchDoesNotRevertToOldServer() = runTest {
        // #proj-mobile:#407: user switched to server-2 earlier in this shell (leaving
        // serverSwitchState.selectedServerId = "server-2"), then created server-3 via
        // AuthChooseServerPage -> AuthDataSource.createServer (which committed server-3 into
        // authStore). Subsequent Start / Refresh / ForegroundRefresh in the reused SharedHomeStore
        // must land on server-3 rather than overwriting authStore back to server-2.
        val h = harness()
        h.store.accept(SharedHomeIntent.SelectServer("server-2"))
        assertEquals("server-2", h.serverId())
        assertEquals("server-2", h.switch().selectedServerId)

        h.auth.updateSelectedServer(serverId = "server-3", serverSlug = "three")
        h.store.accept(SharedHomeIntent.Start)

        assertEquals("server-3", h.auth.readSession()?.currentServerId, "Start must not revert authStore back to server-2")
        assertEquals("server-3", h.serverId(), "Home must render newly created server-3")
        assertEquals(listOf("dm-server-3"), h.directMessageIds(), "Home conversations must belong to server-3")
        assertEquals("server-3", h.switch().selectedServerId)
        assertNull(h.switch().pendingServerId)
        assertEquals(0, h.switch().failureCount)

        h.store.accept(SharedHomeIntent.Refresh)
        assertEquals("server-3", h.auth.readSession()?.currentServerId)
        assertEquals("server-3", h.serverId())

        h.store.accept(SharedHomeIntent.ForegroundRefresh)
        assertEquals("server-3", h.auth.readSession()?.currentServerId)
        assertEquals("server-3", h.serverId())
        h.close()
    }

    @Test
    fun lateOldServerRefreshCannotOverwriteNewlyCreatedServer() = runTest {
        // #proj-mobile:#407: if a refresh for server-2 was in flight when server-3 was created and
        // selected in authStore, Start loads server-3 and the late server-2 response is dropped.
        val h = harness()
        h.store.accept(SharedHomeIntent.SelectServer("server-2"))
        assertEquals("server-2", h.serverId())

        val staleGate = h.api.gate("server-2")
        val staleRefresh = launch { h.store.accept(SharedHomeIntent.Refresh) }
        runCurrent()

        h.auth.updateSelectedServer(serverId = "server-3", serverSlug = "three")
        h.store.accept(SharedHomeIntent.Start)
        assertEquals("server-3", h.serverId())
        assertEquals("server-3", h.auth.readSession()?.currentServerId)

        staleGate.complete(Unit)
        staleRefresh.join()

        assertEquals("server-3", h.serverId(), "late server-2 refresh must not overwrite server-3")
        assertEquals("server-3", h.auth.readSession()?.currentServerId)
        assertEquals(listOf("dm-server-3"), h.directMessageIds())
        h.close()
    }

    @Test
    fun selectServerDispatchLogsScopeActiveAndRecoversWhenScopeBecameInactive() = runTest {
        // Hands cb002af1: if SharedHomeStore's scope became inactive while the live UI still holds
        // the store, dispatch(SelectServer) logs scopeActive and recovers via recoverScope so the
        // switch completes instead of silently dropping every tap.
        var recoveredScope: CoroutineScope? = null
        val h =
            harness(
                captureAllLogs = true,
                recoverScope = {
                    CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler)).also {
                        recoveredScope = it
                    }
                },
            )
        assertEquals("server-1", h.serverId())

        h.scope.cancel()
        h.store.dispatch(SharedHomeIntent.SelectServer("server-2"))
        runCurrent()

        assertEquals("server-2", h.serverId(), "server switch must succeed on recovered scope")
        assertTrue(
            h.logs.any { "home_dispatch_inactive_scope" in it && "recovered=true" in it },
            h.logs.joinToString("\n"),
        )
        assertTrue(
            h.logs.any { "home_dispatch_launch_load" in it && "scopeActive=true" in it },
            h.logs.joinToString("\n"),
        )
        recoveredScope?.cancel()
        h.close()
    }

    @Test
    fun selectServerDispatchOnCancelledScopeWithoutRecoveryLogsScopeActiveFalseAndAvoidsStaleLoadJob() = runTest {
        val h = harness(captureAllLogs = true, recoverScope = null)
        h.scope.cancel()

        h.store.dispatch(SharedHomeIntent.SelectServer("server-2"))
        h.store.dispatch(SharedHomeIntent.SelectServer("server-2"))
        runCurrent()

        assertEquals("server-1", h.serverId())
        val launchLines = h.logs.filter { "home_dispatch_launch_load" in it }
        assertEquals(2, launchLines.size, h.logs.joinToString("\n"))
        assertTrue(
            launchLines.all { "scopeActive=false" in it && "cancelPrevious=false" in it },
            launchLines.joinToString("\n"),
        )
        assertTrue(
            h.logs.any { "home_dispatch_inactive_scope" in it && "recovered=false" in it },
            h.logs.joinToString("\n"),
        )
        h.close()
    }

    @Test
    fun nonLoadDispatchOnCancelledScopeDoesNotInvokeRecoverScope() = runTest {
        var recoverCalls = 0
        val h =
            harness(
                captureAllLogs = true,
                recoverScope = {
                    recoverCalls += 1
                    CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
                },
            )
        h.scope.cancel()

        // Passive non-load dispatches log once per inactive scope (no per-event log spam).
        h.store.dispatch(SharedHomeIntent.SelectConversation("channel-1"))
        h.store.dispatch(SharedHomeIntent.SelectConversation("channel-2"))
        runCurrent()

        assertEquals(0, recoverCalls, "passive non-load dispatches must not resurrect a cancelled scope")
        assertEquals(
            1,
            h.logs.count { "home_dispatch_inactive_scope" in it && "loadsHome=false" in it && "recovered=false" in it },
            h.logs.joinToString("\n"),
        )
        h.close()
    }

    @Test
    fun ownedShellStoreScopeRecoveryBlocksReleasedAndSupersededStoresAndRestartsLiveOwner() = runTest {
        // Production ownership contract (recoverOwnedShellStoreScope + releaseOwnedShellStoreScope):
        // 1) A live registered owner recovers atomically when its scope became inactive, and its
        //    followAppLifecycle collector restarts on the replacement scope.
        // 2) Once released (removed from stores), late dispatches on the retired store NEVER resurrect
        //    the shell or re-insert a zombie scope.
        // 3) Once a successor store owns the slot, a stale store NEVER recovers or hijacks the
        //    successor's active scope.
        val stores = RaftShellScopedStoreCache<SharedHomeStore>()
        val scopes = RaftShellScopedStoreCache<CoroutineScope>()
        val shellKey = RaftShellStoreScope.create("android-default-app-shell")
        val appForeground = kotlinx.coroutines.flow.MutableStateFlow(true)
        var createdScopes = 0
        val newTestScope = {
            createdScopes += 1
            CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        }

        val initialScope = scopes.getOrReplaceIf(shellKey, shouldReplace = { !it.isActive }, create = newTestScope)
        val h1 =
            harness(
                captureAllLogs = true,
                scopeOverride = initialScope,
                recoverScope = { owner ->
                    recoverOwnedShellStoreScope(shellKey, owner, stores, scopes, newTestScope)
                },
            )
        stores.getOrPut(shellKey) { h1.store }
        val initialLifecycleJob = h1.store.followAppLifecycle(appForeground)
        assertTrue(initialLifecycleJob.isActive)

        // Live registered owner recovers when its scope was cancelled without releasing the shell.
        initialScope.cancel()
        assertFalse(initialLifecycleJob.isActive)
        h1.store.dispatch(SharedHomeIntent.SelectServer("server-2"))
        runCurrent()
        assertEquals("server-2", h1.serverId())
        val recoveredScope = assertNotNull(scopes.get(shellKey))
        assertTrue(recoveredScope.isActive)
        assertEquals(2, createdScopes)

        // Releasing the shell atomically removes both store and scope; late dispatches on h1 must
        // NOT resurrect the shell or allocate a new scope.
        val (removedStore, removedScope) = releaseOwnedShellStoreScope(shellKey, stores, scopes)
        assertEquals(h1.store, removedStore)
        assertEquals(recoveredScope, removedScope)
        removedStore?.clear()
        removedScope?.cancel()
        assertNull(stores.get(shellKey))
        assertNull(scopes.get(shellKey))

        h1.store.dispatch(SharedHomeIntent.SelectServer("server-3"))
        runCurrent()
        assertEquals("server-2", h1.serverId(), "released shell store must not resurrect on late dispatch")
        assertNull(stores.get(shellKey), "released shell must remain absent from stores")
        assertNull(scopes.get(shellKey), "released shell must not leak a new scope")
        assertEquals(2, createdScopes)

        // Successor store h2 takes over shellKey; stale h1 must NOT hijack h2's active scope.
        val successorScope = scopes.getOrReplaceIf(shellKey, shouldReplace = { !it.isActive }, create = newTestScope)
        val h2 =
            harness(
                captureAllLogs = true,
                scopeOverride = successorScope,
                recoverScope = { owner ->
                    recoverOwnedShellStoreScope(shellKey, owner, stores, scopes, newTestScope)
                },
            )
        stores.getOrPut(shellKey) { h2.store }
        h1.store.dispatch(SharedHomeIntent.SelectServer("server-3"))
        runCurrent()
        assertEquals("server-2", h1.serverId(), "stale store must not run on successor's active scope")
        assertEquals(h2.store, stores.get(shellKey))
        assertEquals(successorScope, scopes.get(shellKey))
        assertEquals(3, createdScopes)

        // Successor h2 works normally.
        h2.store.dispatch(SharedHomeIntent.SelectServer("server-3"))
        runCurrent()
        assertEquals("server-3", h2.serverId())

        successorScope.cancel()
        h1.close()
        h2.close()
    }

    @Test
    fun shellScopedStoreCacheReplacesInactiveScopeAtomically() {
        val cache = RaftShellScopedStoreCache<CoroutineScope>()
        val scopeKey = RaftShellStoreScope.create("android-default-app-shell")
        val first = CoroutineScope(SupervisorJob())
        val kept = cache.getOrReplaceIf(scopeKey, shouldReplace = { !it.isActive }) { first }
        assertEquals(first, kept)

        val stillActive = cache.getOrReplaceIf(scopeKey, shouldReplace = { !it.isActive }) { CoroutineScope(SupervisorJob()) }
        assertEquals(first, stillActive)

        first.cancel()
        val replacement = CoroutineScope(SupervisorJob())
        val replaced = cache.getOrReplaceIf(scopeKey, shouldReplace = { !it.isActive }) { replacement }
        assertEquals(replacement, replaced)
        assertEquals(replacement, cache.get(scopeKey))
        replacement.cancel()
    }

    private enum class Outcome { Content, Error, Throw }

    /** Home API per server: answers, fails, throws, or waits on a gate. */
    private class SwitchHomeApi : RaftHomeApi {
        val outcomes = mutableMapOf<String, Outcome>()
        val channelsResponses = mutableMapOf<String, HomeNetworkResponse>()
        val directMessagesResponses = mutableMapOf<String, HomeNetworkResponse>()
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        fun gate(serverId: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gates[serverId] = it }

        override suspend fun channels(priority: DataRequestPriority): HomeNetworkResponse = RootEmptyHomeApi.channels(priority)

        override suspend fun directMessages(priority: DataRequestPriority): HomeNetworkResponse =
            RootEmptyHomeApi.directMessages(priority)

        override suspend fun channelUnreadCounts(priority: DataRequestPriority): HomeNetworkResponse =
            RootEmptyHomeApi.channelUnreadCounts(priority)

        override suspend fun serverUnreadSummary(priority: DataRequestPriority): HomeNetworkResponse =
            RootEmptyHomeApi.serverUnreadSummary(priority)

        override suspend fun channels(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse {
            gates.remove(serverId.value)?.await()
            if (outcomes[serverId.value] == Outcome.Throw) throw IllegalStateException("server unreachable")
            return channelsResponses[serverId.value] ?: RootEmptyHomeApi.channels(priority)
        }

        override suspend fun directMessages(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
            directMessagesResponses[serverId.value] ?: RootEmptyHomeApi.directMessages(priority)

        override suspend fun channelUnreadCounts(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
            RootEmptyHomeApi.channelUnreadCounts(priority)

        override suspend fun serverUnreadSummary(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
            RootEmptyHomeApi.serverUnreadSummary(priority)
    }

    private class Harness(
        val scope: CoroutineScope,
        val store: SharedHomeStore,
        val auth: InMemoryRaftAuthSessionStore,
        val api: SwitchHomeApi,
        val logs: List<String>,
    ) {
        fun switch(): HomeServerSwitchState = store.state.value.serverSwitchState

        fun serverId(): String? = (store.state.value.content as? SharedHomeContentState.Content)?.snapshot?.server?.id?.value

        fun directMessageIds(): List<String> =
            (store.state.value.content as? SharedHomeContentState.Content)
                ?.snapshot
                ?.directMessages
                ?.map { it.channelId.value }
                .orEmpty()

        fun refreshing(): Boolean = (store.state.value.content as? SharedHomeContentState.Content)?.contentRefreshing == true

        fun close() = scope.cancel()
    }

    private suspend fun TestScope.harness(
        timeoutMillis: Long = 3_600_000L,
        captureAllLogs: Boolean = false,
        scopeOverride: CoroutineScope? = null,
        recoverScope: ((SharedHomeStore) -> CoroutineScope?)? = null,
    ): Harness {
        val scope = scopeOverride ?: CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val servers = authServerFixtures() + StoredAuthServer(id = "server-3", name = "Three", slug = "three")
        val auth = InMemoryRaftAuthSessionStore(authSessionFixture(servers = servers))
        val api = SwitchHomeApi()
        val logs = mutableListOf<String>()
        val store =
            SharedHomeStore(
                authStore = auth,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = auth,
                        api = api,
                        // No real parse thread: an idle test scheduler would skip virtual time ahead.
                        parseDispatcher = Dispatchers.Unconfined,
                        parseHome = { payload, _ ->
                            if (api.outcomes[payload.serverId.value] == Outcome.Error) {
                                DataResult.Error(ScreenError(code = "home_network", retryable = true))
                            } else {
                                DataResult.Content(home(payload.serverId))
                            }
                        }
                    ),
                scope = scope,
                diagnosticsLogger = { line ->
                    if (captureAllLogs || "switch" in line || "drop" in line || "retired" in line) logs += line
                },
                serverSwitchTimeoutMillis = timeoutMillis,
                recoverScope = recoverScope,
            )
        store.accept(SharedHomeIntent.Start)
        return Harness(scope, store, auth, api, logs)
    }

    private fun home(serverId: ServerId): HomeSnapshot =
        HomeSnapshot(
            server = ServerSummary(serverId, serverId.value),
            currentMember =
                MemberProfile(
                    id = MemberId("user-1"),
                    displayName = "Me",
                    handle = "user-1@example.com",
                    kind = MemberKind.Human,
                    presence = Presence.Active
                ),
            channels = emptyList(),
            directMessages =
                listOf(
                    ConversationSummary(
                        threadId = ThreadId("dm-${serverId.value}"),
                        channelId = ChannelId("dm-${serverId.value}"),
                        kind = ConversationKind.DirectMessage,
                        name = "Peer ${serverId.value}",
                    ).toHomeDirectMessageRow()
                ),
            unreadTotal = 0
        )
}
