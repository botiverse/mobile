package build.raft.app.data

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.network.RaftFailedRequestTraceIds
import build.raft.app.settings.handleServerMembersRealtimeRefresh
import build.raft.app.settings.shouldDispatchReloadedSessionServerReady
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuestRoleRecoveryTest {
    @Test
    fun serverMemberUpdatedForCurrentUserReloadsServersThenLoadsMembersAndComputers() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val eventsLog = mutableListOf<String>()
            val authStore = InMemoryRaftAuthSessionStore(guestSession(role = "guest"))
            val authApi =
                FakeGuestRecoveryAuthApi(eventsLog).apply {
                    serversToReturn = listOf(storedServer(role = "member"))
                }
            val authDataSource = SharedAuthDataSource(api = authApi, sessionStore = authStore)
            val network = FakeGuestRecoveryNetworkClient(eventsLog)
            val memberRepo = RealMemberRepository(authStore, network)
            val membersStore = SharedServerMembersStore(memberRepository = memberRepo)
            val computersApi = FakeGuestRecoveryComputersApi(eventsLog)
            val computersStore =
                SharedComputersStore(
                    computersApiClient = RaftComputersApiClient(computersApi),
                    scope = scope,
                    serverRole = { serverId -> authStore.readSession().serverRoleFor(serverId) },
                )
            val coalescer = RaftRecentServerRefreshCoalescer(scope)

            // Initial guest load skips both members and machines without calling GET /servers.
            assertIs<DataResult.NoPermission>(
                membersStore.refreshMembers(ServerId("server-1"), DataRequestPriority.Visible, force = true)
            )
            assertIs<DataResult.NoPermission>(
                computersStore.reloadMachinesForSync("server-1")
            )
            assertEquals(emptyList(), eventsLog)

            // Another user's server:member-updated must NOT reload /servers or refresh machines.
            val mapper = RealtimeEventMapper()
            val otherUserEvent =
                assertIs<RealtimeRefreshRequired>(
                    mapper.map(
                        RealtimeSocketEvents.ServerMemberUpdated,
                        """{"serverId":"server-1","userId":"user-2","previousRole":"guest","role":"member"}""",
                    )
                )
            val reloadedSessions = mutableListOf<StoredAuthSession>()
            handleServerMembersRealtimeRefresh(
                serverId = "server-1",
                event = otherUserEvent,
                currentUserId = { authStore.readSession()?.user?.id },
                reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
                onServersReloaded = { reloadedSessions += it },
                refreshMembers = { sid, force, reason ->
                    membersStore.refreshMembers(sid, DataRequestPriority.Background, force = force, reason = reason)
                },
                refreshMachines = { sid, reason ->
                    refreshMachinesForSyncIfPermitted(
                        serverId = sid,
                        reason = reason,
                        isGuest = { isGuestServerRole(authStore.readSession().serverRoleFor(it)) },
                        coalescer = coalescer,
                        logger = {},
                        onGuestSkipped = { computersStore.ensureComputerPickerForServer(sid) },
                        refresh = { computersStore.reloadMachinesForSync(sid) is DataResult.Content },
                    )
                },
            )
            assertEquals(0, authApi.serversCalls)
            assertEquals("guest", authStore.readSession().serverRoleFor("server-1"))
            assertTrue(reloadedSessions.isEmpty())
            assertEquals(emptyList(), eventsLog)

            // Current user's server:member-updated reloads /servers FIRST, then loads members & computers.
            val ownPromotedEvent =
                assertIs<RealtimeRefreshRequired>(
                    mapper.map(
                        RealtimeSocketEvents.ServerMemberUpdated,
                        """{"serverId":"server-1","userId":"user-1","previousRole":"guest","role":"member"}""",
                    )
                )
            handleServerMembersRealtimeRefresh(
                serverId = "server-1",
                event = ownPromotedEvent,
                currentUserId = { authStore.readSession()?.user?.id },
                reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
                onServersReloaded = { reloadedSessions += it },
                refreshMembers = { sid, force, reason ->
                    membersStore.refreshMembers(sid, DataRequestPriority.Background, force = force, reason = reason)
                },
                refreshMachines = { sid, reason ->
                    refreshMachinesForSyncIfPermitted(
                        serverId = sid,
                        reason = reason,
                        isGuest = { isGuestServerRole(authStore.readSession().serverRoleFor(it)) },
                        coalescer = coalescer,
                        logger = {},
                        onGuestSkipped = { computersStore.ensureComputerPickerForServer(sid) },
                        refresh = { computersStore.reloadMachinesForSync(sid) is DataResult.Content },
                    )
                },
            )

            assertEquals(1, authApi.serversCalls)
            assertEquals("member", authStore.readSession().serverRoleFor("server-1"))
            assertEquals("member", reloadedSessions.single().serverRoleFor("server-1"))
            assertEquals("GET /servers", eventsLog.first())
            assertTrue(eventsLog.indexOf("GET /servers") < eventsLog.indexOf("GET servers/server-1/members"))
            assertTrue(eventsLog.indexOf("GET /servers") < eventsLog.indexOf("GET servers/server-1/machines"))

            val membersEntry = membersStore.currentServerMembersEntry(ServerId("server-1"))
            assertEquals(SharedServerMembersLoadStatus.Loaded, membersEntry.status)
            assertEquals(setOf("user-1", "agent-1"), membersEntry.members.map { it.id.value }.toSet())

            val computersSlice = computersStore.state.value.selectComputerServerSlice("server-1")
            assertEquals(SharedComputersLoadStatus.Loaded, computersSlice.status)
            assertEquals(listOf("machine-1"), computersSlice.machines.map { it.id })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun serverMemberUpdatedDemotionToGuestReloadsServersAndEvictsCachedDataWithout403() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val eventsLog = mutableListOf<String>()
            val authStore = InMemoryRaftAuthSessionStore(guestSession(role = "member"))
            val authApi =
                FakeGuestRecoveryAuthApi(eventsLog).apply {
                    serversToReturn = listOf(storedServer(role = "guest"))
                }
            val authDataSource = SharedAuthDataSource(api = authApi, sessionStore = authStore)
            val network = FakeGuestRecoveryNetworkClient(eventsLog)
            val memberRepo = RealMemberRepository(authStore, network)
            val membersStore = SharedServerMembersStore(memberRepository = memberRepo)
            val computersApi = FakeGuestRecoveryComputersApi(eventsLog)
            val computersStore =
                SharedComputersStore(
                    computersApiClient = RaftComputersApiClient(computersApi),
                    scope = scope,
                    serverRole = { serverId -> authStore.readSession().serverRoleFor(serverId) },
                )
            val coalescer = RaftRecentServerRefreshCoalescer(scope)

            assertIs<DataResult.Content<Unit>>(
                membersStore.refreshMembers(ServerId("server-1"), DataRequestPriority.Visible, force = true)
            )
            assertIs<DataResult.Content<SettingsComputersSnapshot>>(
                computersStore.reloadMachinesForSync("server-1")
            )
            assertEquals(SharedComputersLoadStatus.Loaded, computersStore.state.value.selectComputerServerSlice("server-1").status)
            eventsLog.clear()

            val ownDemotedEvent =
                assertIs<RealtimeRefreshRequired>(
                    RealtimeEventMapper().map(
                        RealtimeSocketEvents.ServerMemberUpdated,
                        """{"serverId":"server-1","userId":"user-1","previousRole":"member","role":"guest"}""",
                    )
                )
            handleServerMembersRealtimeRefresh(
                serverId = "server-1",
                event = ownDemotedEvent,
                currentUserId = { authStore.readSession()?.user?.id },
                reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
                refreshMembers = { sid, force, reason ->
                    membersStore.refreshMembers(sid, DataRequestPriority.Background, force = force, reason = reason)
                },
                refreshMachines = { sid, reason ->
                    refreshMachinesForSyncIfPermitted(
                        serverId = sid,
                        reason = reason,
                        isGuest = { isGuestServerRole(authStore.readSession().serverRoleFor(it)) },
                        coalescer = coalescer,
                        logger = {},
                        onGuestSkipped = { computersStore.ensureComputerPickerForServer(sid) },
                        refresh = { computersStore.reloadMachinesForSync(sid) is DataResult.Content },
                    )
                },
            )

            assertEquals("guest", authStore.readSession().serverRoleFor("server-1"))
            assertTrue(eventsLog.none { it.contains("servers/server-1/members") || it.contains("servers/server-1/machines") })
            val demotedComputersSlice = computersStore.state.value.selectComputerServerSlice("server-1")
            assertEquals(SharedComputersLoadStatus.Error, demotedComputersSlice.status)
            assertEquals(emptyList(), demotedComputersSlice.machines)
            assertNull(demotedComputersSlice.error?.traceId)
            val demotedMembersEntry = membersStore.currentServerMembersEntry(ServerId("server-1"))
            assertEquals(SharedServerMembersLoadStatus.Idle, demotedMembersEntry.status)
            assertEquals(emptyList(), demotedMembersEntry.members)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun membersPullToRefreshAndSilentPullRecoverGuestPromotionWithoutExtraCallsForMembersOrStillGuest() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val eventsLog = mutableListOf<String>()
            val authStore = InMemoryRaftAuthSessionStore(guestSession(role = "guest"))
            val authApi =
                FakeGuestRecoveryAuthApi(eventsLog).apply {
                    serversToReturn = listOf(storedServer(role = "guest"))
                }
            val authDataSource = SharedAuthDataSource(api = authApi, sessionStore = authStore)
            val network = FakeGuestRecoveryNetworkClient(eventsLog)
            val memberRepo = RealMemberRepository(authStore, network)
            val membersStore = SharedServerMembersStore(memberRepository = memberRepo)
            val computersApi = FakeGuestRecoveryComputersApi(eventsLog)
            val computersStore =
                SharedComputersStore(
                    computersApiClient = RaftComputersApiClient(computersApi),
                    scope = scope,
                    serverRole = { serverId -> authStore.readSession().serverRoleFor(serverId) },
                )
            val refreshIfGuest: suspend (String) -> StoredAuthSession? = { sid ->
                refreshServerRoleIfGuest(
                    serverId = sid,
                    currentRole = { authStore.readSession().serverRoleFor(it) },
                    reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
                )
            }

            // 1. Background refresh never reloads /servers.
            val bgResult = membersStore.refreshMembers(ServerId("server-1"), DataRequestPriority.Background, force = false)
            assertIs<DataResult.NoPermission>(bgResult)
            assertNull(bgResult.blocker.traceId)
            assertEquals(0, authApi.serversCalls)
            assertEquals(emptyList(), eventsLog)

            // 2. Pull-to-refresh while server STILL says guest reloads /servers once and skips /members + /machines.
            val stillGuestResult =
                pullToRefreshMembers(
                    serverId = "server-1",
                    priority = DataRequestPriority.Visible,
                    reason = "members_retry",
                    refreshServerRoleIfGuest = refreshIfGuest,
                    refreshMembers = { sid, prio, force, reason ->
                        membersStore.refreshMembers(sid, prio, force = force, reason = reason)
                    },
                    refreshComputers = { sid ->
                        computersStore.ensureComputerPickerForServer(sid, force = true, priority = DataRequestPriority.Visible)
                    },
                )
            assertIs<DataResult.NoPermission>(stillGuestResult)
            assertNull(stillGuestResult.blocker.traceId)
            assertEquals(1, authApi.serversCalls)
            assertTrue(eventsLog.none { it.contains("servers/server-1/members") || it.contains("servers/server-1/machines") })

            // 3. Server promotes user to member -> user pull-to-refresh reloads /servers and reads roster + computers.
            eventsLog.clear()
            authApi.serversToReturn = listOf(storedServer(role = "member"))
            val reloadedSessions = mutableListOf<StoredAuthSession>()
            val promotedResult =
                pullToRefreshMembers(
                    serverId = "server-1",
                    priority = DataRequestPriority.Visible,
                    reason = "members_retry",
                    refreshServerRoleIfGuest = refreshIfGuest,
                    onServersReloaded = { reloadedSessions += it },
                    refreshMembers = { sid, prio, force, reason ->
                        membersStore.refreshMembers(sid, prio, force = force, reason = reason)
                    },
                    refreshComputers = { sid ->
                        computersStore.ensureComputerPickerForServer(sid, force = true, priority = DataRequestPriority.Visible)
                    },
                )
            assertIs<DataResult.Content<Unit>>(promotedResult)
            assertEquals(2, authApi.serversCalls)
            assertEquals("member", authStore.readSession().serverRoleFor("server-1"))
            assertEquals("member", reloadedSessions.single().serverRoleFor("server-1"))
            assertEquals("GET /servers", eventsLog.first())
            assertEquals(SharedServerMembersLoadStatus.Loaded, membersStore.currentServerMembersEntry(ServerId("server-1")).status)
            assertEquals(setOf("user-1", "agent-1"), membersStore.currentServerMembersEntry(ServerId("server-1")).members.map { it.id.value }.toSet())
            assertEquals(SharedComputersLoadStatus.Loaded, computersStore.state.value.selectComputerPickerSlice("server-1").status)
            assertEquals(listOf("machine-1"), computersStore.state.value.selectComputerPickerSlice("server-1").machines.map { it.id })

            // 4. Pull-to-refresh when already member does NOT call GET /servers again.
            val againResult =
                pullToRefreshMembers(
                    serverId = "server-1",
                    priority = DataRequestPriority.Visible,
                    reason = "members_retry",
                    refreshServerRoleIfGuest = refreshIfGuest,
                    refreshMembers = { sid, prio, force, reason ->
                        membersStore.refreshMembers(sid, prio, force = force, reason = reason)
                    },
                )
            assertIs<DataResult.Content<Unit>>(againResult)
            assertEquals(2, authApi.serversCalls)

            // 5. Silent pull on realtime Members page also recovers from guest -> member.
            authStore.saveSession(guestSession(role = "guest"))
            val silentMembersStore = SharedServerMembersStore(memberRepository = memberRepo)
            val silentComputersStore =
                SharedComputersStore(
                    computersApiClient = RaftComputersApiClient(computersApi),
                    scope = scope,
                    serverRole = { serverId -> authStore.readSession().serverRoleFor(serverId) },
                )
            val silentPullDone = CompletableDeferred<Unit>()
            silentMembersStore.requestServerMembersSilentPull(
                serverId = ServerId("server-1"),
                scope = scope,
                nowMillis = { 100_000L },
                beforeRefresh = { refreshIfGuest("server-1") },
                afterRefresh = {
                    silentComputersStore.ensureComputerPickerForServer("server-1", force = true, priority = DataRequestPriority.Visible)
                    silentPullDone.complete(Unit)
                },
            )
            withTimeout(2_000L) { silentPullDone.await() }
            assertEquals(3, authApi.serversCalls)
            assertEquals("member", authStore.readSession().serverRoleFor("server-1"))
            assertEquals(SharedServerMembersLoadStatus.Loaded, silentMembersStore.currentServerMembersEntry(ServerId("server-1")).status)
            assertEquals(listOf("machine-1"), silentComputersStore.state.value.selectComputerPickerSlice("server-1").machines.map { it.id })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun settingsPullToRefreshRecoversGuestPromotionWhileBackgroundCatchUpStaysSkipped() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val eventsLog = mutableListOf<String>()
            val authStore = InMemoryRaftAuthSessionStore(guestSession(role = "guest"))
            val authApi =
                FakeGuestRecoveryAuthApi(eventsLog).apply {
                    serversToReturn = listOf(storedServer(role = "member"))
                }
            val authDataSource = SharedAuthDataSource(api = authApi, sessionStore = authStore)
            val network = FakeGuestRecoveryNetworkClient(eventsLog)
            val settingsRepo = RealSettingsRepository(authStore, network)
            val computersApi = FakeGuestRecoveryComputersApi(eventsLog)
            val computersStore =
                SharedComputersStore(
                    computersApiClient = RaftComputersApiClient(computersApi),
                    scope = scope,
                    serverRole = { serverId -> authStore.readSession().serverRoleFor(serverId) },
                )
            val settingsDataSource =
                SharedSettingsDataSource(
                    sessionStore = authStore,
                    settingsRepository = settingsRepo,
                    computersSource = computersStore,
                    reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
                )
            val settingsStore = SharedSettingsStore(dataSource = settingsDataSource, scope = scope)

            // Open Computers as guest -> forbidden Error (from live ComputersStore slice) with 0 /servers and 0 /machines calls.
            settingsStore.accept(SharedSettingsIntent.LoadPageContent(SharedSettingsDestination.Computers))
            val deniedComputers = assertIs<ScreenLoadState.Error>(settingsStore.state.value.computers)
            assertEquals("server_forbidden", deniedComputers.error.code)
            assertNull(deniedComputers.error.traceId)
            assertEquals(0, authApi.serversCalls)
            assertEquals(emptyList(), eventsLog)

            // Background CatchUpComputers must NOT call GET /servers or GET /machines.
            settingsStore.accept(SharedSettingsIntent.CatchUpComputers)
            assertEquals(0, authApi.serversCalls)
            assertEquals(emptyList(), eventsLog)

            // User pull-to-refresh on Computers calls GET /servers first, then loads machines.
            settingsStore.accept(SharedSettingsIntent.RefreshComputers)
            assertEquals(1, authApi.serversCalls)
            assertEquals("member", authStore.readSession().serverRoleFor("server-1"))
            val loadedComputers = assertIs<ScreenLoadState.Content<SettingsComputersSnapshot>>(settingsStore.state.value.computers)
            assertEquals(listOf("machine-1"), loadedComputers.data.computers.map { it.id })

            // Subsequent RefreshComputers when already member must NOT call GET /servers again.
            settingsStore.accept(SharedSettingsIntent.RefreshComputers)
            assertEquals(1, authApi.serversCalls)

            // Server settings: reset to guest, verify open skips /members, user Refresh reloads /servers -> loads admins.
            authStore.saveSession(guestSession(role = "guest"))
            eventsLog.clear()
            settingsStore.accept(SharedSettingsIntent.LoadPageContent(SharedSettingsDestination.Server))
            assertTrue(eventsLog.none { it.contains("servers/server-1/members") })
            assertEquals(1, authApi.serversCalls)

            settingsStore.accept(SharedSettingsIntent.Refresh)
            assertEquals(2, authApi.serversCalls)
            assertEquals("member", authStore.readSession().serverRoleFor("server-1"))
            assertTrue(eventsLog.any { it == "GET servers/server-1/members" })

            // Subsequent Server Refresh when already member must NOT call GET /servers again.
            settingsStore.accept(SharedSettingsIntent.Refresh)
            assertEquals(2, authApi.serversCalls)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun settingsComputerDetailNoPermissionRecoversOnLiveComputersPromotion() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val eventsLog = mutableListOf<String>()
            val authStore = InMemoryRaftAuthSessionStore(guestSession(role = "guest"))
            val authApi =
                FakeGuestRecoveryAuthApi(eventsLog).apply {
                    serversToReturn = listOf(storedServer(role = "member"))
                }
            val authDataSource = SharedAuthDataSource(api = authApi, sessionStore = authStore)
            val network = FakeGuestRecoveryNetworkClient(eventsLog)
            val settingsRepo = RealSettingsRepository(authStore, network)
            val computersApi = FakeGuestRecoveryComputersApi(eventsLog)
            val computersStore =
                SharedComputersStore(
                    computersApiClient = RaftComputersApiClient(computersApi),
                    scope = scope,
                    serverRole = { serverId -> authStore.readSession().serverRoleFor(serverId) },
                )
            val settingsDataSource =
                SharedSettingsDataSource(
                    sessionStore = authStore,
                    settingsRepository = settingsRepo,
                    computersSource = computersStore,
                    reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
                )
            val settingsStore = SharedSettingsStore(dataSource = settingsDataSource, scope = scope)

            settingsStore.accept(SharedSettingsIntent.LoadPageContent(SharedSettingsDestination.ComputerDetail, itemId = "machine-1"))
            val deniedDetail = assertIs<ScreenLoadState.Error>(settingsStore.state.value.computerDetail)
            assertEquals("server_forbidden", deniedDetail.error.code)
            assertNull(deniedDetail.error.traceId)
            assertEquals(emptyList(), eventsLog)

            // Promote via GET /servers + reload SharedComputersStore -> live observer recovers ComputerDetail.
            assertIs<SharedAuthResult.Success<StoredAuthSession>>(authDataSource.loadServers())
            assertIs<DataResult.Content<SettingsComputersSnapshot>>(computersStore.reloadMachinesForSync("server-1"))
            val recoveredState =
                withTimeout(2_000L) {
                    settingsStore.state.first { it.computerDetail is ScreenLoadState.Content }
                }
            val recovered = assertIs<ScreenLoadState.Content<SettingsComputerDetailSnapshot>>(recoveredState.computerDetail)
            assertEquals("machine-1", recovered.data.computer.id)

            // Also verify direct ScreenLoadState.NoPermission -> Content recovery via live update and Refresh.
            authStore.saveSession(guestSession(role = "guest"))
            eventsLog.clear()
            val liveUpdates = kotlinx.coroutines.flow.MutableSharedFlow<SettingsComputersLiveUpdate>(extraBufferCapacity = 1)
            val liveComputersSource =
                object : SharedSettingsComputersSource {
                    override suspend fun loadSettingsComputersForServer(serverId: String, force: Boolean): DataResult<SettingsComputersSnapshot> =
                        settingsRepo.getComputers()

                    override suspend fun loadSettingsComputerSnapshotForServer(
                        serverId: String,
                        machineId: String,
                        force: Boolean,
                    ): DataResult<SettingsComputerSnapshot> =
                        when (val detail = settingsRepo.getComputerDetail(machineId)) {
                            is DataResult.Content -> DataResult.Content(detail.data.computer)
                            is DataResult.NoPermission -> detail
                            is DataResult.Error -> detail
                            is DataResult.Empty -> detail
                        }

                    override fun observeSettingsComputersForServer(serverId: String) = liveUpdates
                }
            val directStore =
                SharedSettingsStore(
                    dataSource =
                        SharedSettingsDataSource(
                            sessionStore = authStore,
                            settingsRepository = settingsRepo,
                            computersSource = liveComputersSource,
                            reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
                        ),
                    scope = scope,
                )
            directStore.accept(SharedSettingsIntent.LoadPageContent(SharedSettingsDestination.ComputerDetail, itemId = "machine-1"))
            val noPermissionDetail = assertIs<ScreenLoadState.NoPermission>(directStore.state.value.computerDetail)
            assertNull(noPermissionDetail.blocker.traceId)
            assertTrue(eventsLog.isEmpty())

            // Promote in authStore and emit confirmedFresh live snapshot -> recovers directly from ScreenLoadState.NoPermission.
            assertIs<SharedAuthResult.Success<StoredAuthSession>>(authDataSource.loadServers())
            val liveComputers = assertIs<DataResult.Content<SettingsComputersSnapshot>>(settingsRepo.getComputers()).data
            liveUpdates.tryEmit(
                SettingsComputersLiveUpdate(
                    serverId = "server-1",
                    hasSnapshot = true,
                    snapshot = liveComputers,
                    refreshing = false,
                    error = null,
                    seededFromDurable = false,
                )
            )
            val recoveredFromNoPermissionState =
                withTimeout(2_000L) {
                    directStore.state.first { it.computerDetail is ScreenLoadState.Content }
                }
            val recoveredFromNoPermission =
                assertIs<ScreenLoadState.Content<SettingsComputerDetailSnapshot>>(recoveredFromNoPermissionState.computerDetail)
            assertEquals("machine-1", recoveredFromNoPermission.data.computer.id)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun computersSilentPullCoordinatorRecoversGuestPromotionWhileBackgroundFreshnessSkips() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val eventsLog = mutableListOf<String>()
            val authStore = InMemoryRaftAuthSessionStore(guestSession(role = "guest"))
            val authApi =
                FakeGuestRecoveryAuthApi(eventsLog).apply {
                    serversToReturn = listOf(storedServer(role = "member"))
                }
            val authDataSource = SharedAuthDataSource(api = authApi, sessionStore = authStore)
            val computersApi = FakeGuestRecoveryComputersApi(eventsLog)
            val computersStore =
                SharedComputersStore(
                    computersApiClient = RaftComputersApiClient(computersApi),
                    scope = scope,
                    serverRole = { serverId -> authStore.readSession().serverRoleFor(serverId) },
                )
            var syncPullCalls = 0
            var syncAllowed = true
            var nowMs = 100_000L
            val coordinator =
                ComputersLiveRefreshCoordinator(
                    scope = scope,
                    loadedOrObservedServerIds = { setOf("server-1") },
                    hasLoadedOrObservedServer = { it == "server-1" },
                    hasActiveObservers = { it == "server-1" },
                    refreshMachines = { sid, _, _, _ ->
                        computersStore.reloadMachinesForSync(sid) is DataResult.Content
                    },
                    syncChangesPullAllowed = { syncAllowed },
                    pullSyncChanges = { _, _ ->
                        syncPullCalls += 1
                        true
                    },
                    onSilentPullCheckGuestRole = { sid ->
                        val reloaded =
                            refreshServerRoleIfGuest(
                                serverId = sid,
                                currentRole = { authStore.readSession().serverRoleFor(it) },
                                reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
                            )
                        reloaded != null && !isGuestServerRole(reloaded.serverRoleFor(sid))
                    },
                    nowMillis = { nowMs },
                )

            // Automatic foreground freshness (sync on) and NetworkRestored (sync on) do NOT call GET /servers.
            coordinator.onFreshnessEvent(RaftFreshnessEvent(trigger = RaftFreshnessTrigger.Foreground))
            coordinator.onFreshnessEvent(RaftFreshnessEvent(trigger = RaftFreshnessTrigger.NetworkRestored))
            assertEquals(0, authApi.serversCalls)
            assertEquals(0, computersApi.calls)
            assertEquals(1, syncPullCalls)

            // Automatic foreground freshness (sync off) also does NOT call GET /servers or GET /machines.
            syncAllowed = false
            nowMs += 30_000L
            coordinator.onFreshnessEvent(RaftFreshnessEvent(trigger = RaftFreshnessTrigger.Foreground))
            assertEquals(0, authApi.serversCalls)
            assertEquals(0, computersApi.calls)

            // Explicit silent pull (with sync on again) reloads /servers, detects promotion, bypasses sync/changes and loads /machines.
            syncAllowed = true
            syncPullCalls = 0
            nowMs += 30_000L
            coordinator.requestSilentPull("server-1")
            assertEquals(1, authApi.serversCalls)
            assertEquals("member", authStore.readSession().serverRoleFor("server-1"))
            assertEquals(0, syncPullCalls)
            assertEquals(1, computersApi.calls)
            assertEquals(
                listOf("machine-1"),
                computersStore.state.value.selectComputerServerSlice("server-1").machines.map { it.id },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun homePullToRefreshAndSilentPullUpdateSessionRoleWhileForegroundRefreshDoesNot() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val eventsLog = mutableListOf<String>()
            val authStore = InMemoryRaftAuthSessionStore(guestSession(role = "guest"))
            val authApi =
                FakeGuestRecoveryAuthApi(eventsLog).apply {
                    serversToReturn = listOf(storedServer(role = "member"))
                }
            val authDataSource = SharedAuthDataSource(api = authApi, sessionStore = authStore)
            val snapshot =
                HomeSnapshot(
                    server = storedServer(role = "guest").toServerSummary(),
                    currentMember =
                        MemberProfile(
                            id = MemberId("user-1"),
                            handle = "guest",
                            displayName = "Guest User",
                            kind = MemberKind.Human,
                            presence = Presence.Active,
                        ),
                    channels = emptyList(),
                    directMessages = emptyList(),
                    unreadTotal = 0,
                )
            val homeDataSource =
                SharedHomeDataSource(
                    sessionStore = authStore,
                    api = FakeGuestRecoveryHomeApi(),
                    parseHome = { payload, session ->
                        val liveServer =
                            session.servers.firstOrNull { it.id == payload.serverId.value }?.toServerSummary()
                                ?: snapshot.server
                        DataResult.Content(snapshot.copy(server = liveServer))
                    },
                    parseDispatcher = Dispatchers.Unconfined,
                )
            val refreshIfGuest: suspend (String) -> StoredAuthSession? = { sid ->
                refreshServerRoleIfGuest(
                    serverId = sid,
                    currentRole = { authStore.readSession().serverRoleFor(it) },
                    reloadServers = { (authDataSource.loadServers() as? SharedAuthResult.Success)?.data },
                )
            }
            val homeStore =
                SharedHomeStore(
                    authStore = authStore,
                    dataSource = homeDataSource,
                    scope = scope,
                    refreshServerRoleIfGuest = refreshIfGuest,
                )
            homeStore.accept(SharedHomeIntent.Start)
            val startedServer = assertIs<SharedHomeContentState.Content>(homeStore.state.value.content).snapshot.server
            assertEquals("guest", startedServer.role)
            assertFalse(startedServer.permissions.canCreateChannel)

            // Automatic ForegroundRefresh must NOT call GET /servers.
            homeStore.accept(SharedHomeIntent.ForegroundRefresh)
            assertEquals(0, authApi.serversCalls)
            assertEquals(
                "guest",
                assertIs<SharedHomeContentState.Content>(homeStore.state.value.content).snapshot.server.role,
            )

            // Explicit Home pull-to-refresh reloads /servers and updates snapshot.server.role + permissions to member.
            homeStore.accept(SharedHomeIntent.Refresh)
            assertEquals(1, authApi.serversCalls)
            assertEquals("member", authStore.readSession().serverRoleFor("server-1"))
            val refreshedServer = assertIs<SharedHomeContentState.Content>(homeStore.state.value.content).snapshot.server
            assertEquals("member", refreshedServer.role)
            assertTrue(refreshedServer.permissions.canCreateChannel)

            // Reset to guest and verify Home silent pull via SharedHomeShellStore also updates role + permissions.
            authStore.saveSession(guestSession(role = "guest"))
            homeStore.accept(SharedHomeIntent.SyncSessionServers)
            val resetServer = assertIs<SharedHomeContentState.Content>(homeStore.state.value.content).snapshot.server
            assertEquals("guest", resetServer.role)
            assertFalse(resetServer.permissions.canCreateChannel)
            val shellStore =
                SharedHomeShellStore(
                    homeState = homeStore.state,
                    activityState = MutableStateFlow(SharedActivityState()),
                    searchSavedState = MutableStateFlow(SharedHomeSearchSavedState()),
                    dispatchHome = { homeStore.dispatch(it) },
                    acceptHome = { homeStore.accept(it) },
                    dispatchActivity = {},
                    dispatchSearchSaved = {},
                    refreshActivitySummary = { _, _ -> },
                    scope = scope,
                    refreshHomeForFreshness = { true },
                    refreshServerRoleIfGuestOnSilentPull = { sid -> refreshIfGuest(sid) != null },
                    freshnessNowMillis = { 100_000L },
                )
            shellStore.setFreshnessScope(serverId = "server-1", visible = true)
            shellStore.requestSilentPull()
            assertEquals(2, authApi.serversCalls)
            assertEquals("member", authStore.readSession().serverRoleFor("server-1"))
            val silentPullServer = assertIs<SharedHomeContentState.Content>(homeStore.state.value.content).snapshot.server
            assertEquals("member", silentPullServer.role)
            assertTrue(silentPullServer.permissions.canCreateChannel)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun localGuestNoPermissionNeverLeaksRecentFailedRequestTraceId() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val unrelatedTraceId = "abcdef0123456789abcdef0123456789"
        RaftFailedRequestTraceIds.recordResponse(
            code = 500,
            responseHeaders = mapOf("X-Trace-Id" to listOf(unrelatedTraceId)),
        )
        try {
            assertEquals(unrelatedTraceId, RaftFailedRequestTraceIds.recent())

            val eventsLog = mutableListOf<String>()
            val authStore = InMemoryRaftAuthSessionStore(guestSession(role = "guest"))
            val network = FakeGuestRecoveryNetworkClient(eventsLog)
            val memberRepo = RealMemberRepository(authStore, network)
            val settingsRepo = RealSettingsRepository(authStore, network)
            val computersApi = FakeGuestRecoveryComputersApi(eventsLog)
            val computersStore =
                SharedComputersStore(
                    computersApiClient = RaftComputersApiClient(computersApi),
                    scope = scope,
                    serverRole = { serverId -> authStore.readSession().serverRoleFor(serverId) },
                )

            val membersResult =
                assertIs<DataResult.NoPermission>(
                    memberRepo.getMembers(DataRequestPriority.Visible, ServerId("server-1"))
                )
            assertNull(membersResult.blocker.traceId)

            val computersSyncResult =
                assertIs<DataResult.NoPermission>(
                    computersStore.reloadMachinesForSync("server-1")
                )
            assertNull(computersSyncResult.blocker.traceId)
            computersStore.ensureComputerPickerForServer("server-1", force = true, priority = DataRequestPriority.Visible)
            val computersSliceError =
                assertNotNull(computersStore.state.value.selectComputerServerSlice("server-1").error)
            assertEquals("server_forbidden", computersSliceError.code)
            assertNull(computersSliceError.traceId)

            val settingsComputersResult = assertIs<DataResult.NoPermission>(settingsRepo.getComputers())
            assertNull(settingsComputersResult.blocker.traceId)

            val settingsComputerDetailResult = assertIs<DataResult.NoPermission>(settingsRepo.getComputerDetail("machine-1"))
            assertNull(settingsComputerDetailResult.blocker.traceId)

            val serverSettingsResult = assertIs<DataResult.Content<SettingsServerSnapshot>>(settingsRepo.getServerSettings())
            assertEquals(emptyList(), serverSettingsResult.data.admins)
            val adminsSection = assertNotNull(serverSettingsResult.data.sections.firstOrNull { it.key == "admins" })
            assertNull(adminsSection.errorPresentation?.traceId)
            assertTrue(eventsLog.none { it.contains("servers/server-1/members") || it.contains("servers/server-1/machines") })

            val missingServerPullResult =
                assertIs<DataResult.Error>(
                    pullToRefreshMembers(
                        serverId = "   ",
                        priority = DataRequestPriority.Visible,
                        reason = "members_retry",
                        refreshServerRoleIfGuest = { null },
                        refreshMembers = { _, _, _, _ -> error("must not run") },
                    )
                )
            assertEquals("server_missing", missingServerPullResult.error.code)
            assertNull(missingServerPullResult.error.traceId)
        } finally {
            RaftFailedRequestTraceIds.clear()
            scope.cancel()
        }
    }

    @Test
    fun reloadedSessionServerReadyGuardBlocksSignedOutPendingRestoreAndMismatchedUser() {
        val currentSession = guestSession(role = "guest")
        val reloaded = guestSession(role = "member")
        val otherUserReloaded = reloaded.copy(user = reloaded.user.copy(id = "user-other"))
        val missingSelectionReloaded = reloaded.copy(selectedServerId = "server-missing")

        assertTrue(
            shouldDispatchReloadedSessionServerReady(
                reloaded = reloaded,
                latestReadySession = currentSession,
                currentGateState = SharedAuthGateState.Ready(currentSession, SharedAuthReadyPhase.Confirmed),
            )
        )
        assertTrue(
            shouldDispatchReloadedSessionServerReady(
                reloaded = reloaded,
                latestReadySession = currentSession,
                currentGateState = SharedAuthGateState.Ready(currentSession, SharedAuthReadyPhase.CachedRestoreCompleted),
            )
        )
        // Must NEVER cancel cold-start /auth/me verification while CachedRestorePending.
        assertFalse(
            shouldDispatchReloadedSessionServerReady(
                reloaded = reloaded,
                latestReadySession = currentSession,
                currentGateState = SharedAuthGateState.Ready(currentSession, SharedAuthReadyPhase.CachedRestorePending),
            )
        )
        // Must NEVER revive a signed-out session when latestReadySession is null.
        assertFalse(
            shouldDispatchReloadedSessionServerReady(
                reloaded = reloaded,
                latestReadySession = null,
                currentGateState = SharedAuthGateState.AuthRequired,
            )
        )
        // Must NEVER apply another account's session or an unselectable server.
        assertFalse(
            shouldDispatchReloadedSessionServerReady(
                reloaded = otherUserReloaded,
                latestReadySession = currentSession,
                currentGateState = SharedAuthGateState.Ready(currentSession, SharedAuthReadyPhase.Confirmed),
            )
        )
        assertFalse(
            shouldDispatchReloadedSessionServerReady(
                reloaded = missingSelectionReloaded,
                latestReadySession = currentSession,
                currentGateState = SharedAuthGateState.Ready(currentSession, SharedAuthReadyPhase.Confirmed),
            )
        )
    }

    private fun storedServer(role: String?): StoredAuthServer =
        StoredAuthServer(
            id = "server-1",
            name = "Slock",
            slug = "slock",
            role = role,
        )

    private fun guestSession(role: String?): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "guest@slock.ai", displayName = "Guest User"),
            accessToken = "access-token",
            refreshToken = "refresh-token",
            selectedServerId = "server-1",
            selectedServerSlug = "slock",
            servers = listOf(storedServer(role = role)),
        )

    private class FakeGuestRecoveryAuthApi(
        private val eventsLog: MutableList<String>,
    ) : RaftAuthApi {
        var serversCalls: Int = 0
            private set
        var serversToReturn: List<StoredAuthServer> = emptyList()

        override suspend fun servers(authorization: String): AuthApiResult<List<StoredAuthServer>> {
            serversCalls += 1
            eventsLog += "GET /servers"
            return AuthApiResult.Success(serversToReturn)
        }

        override suspend fun serverOrder(authorization: String): AuthApiResult<ServerSwitcherOrderPreference> =
            AuthApiResult.Success(ServerSwitcherOrderPreference(serverOrder = serversToReturn.map { it.id }))

        override suspend fun login(email: String, password: String): AuthApiResult<AuthLoginResponse> = error("unused")
        override suspend fun completeSocialLogin(provider: String, bodyText: String): AuthApiResult<AuthSocialCompleteResponse> = error("unused")
        override suspend fun fetchSocialAuthProviders(platform: String): AuthApiResult<Set<String>> = error("unused")
        override suspend fun startMobileOAuthLink(provider: String, returnUri: String, codeChallenge: String, authorization: String): AuthApiResult<AuthMobileOAuthStartResponse> = error("unused")
        override suspend fun completeMobileOAuthLink(provider: String, code: String, codeVerifier: String, authorization: String): AuthApiResult<AuthMobileOAuthLinkCompleteResponse> = error("unused")
        override suspend fun resendVerification(authorization: String): AuthApiResult<Unit> = error("unused")
        override suspend fun verifyEmail(token: String): AuthApiResult<Unit> = error("unused")
        override suspend fun refresh(refreshToken: String): AuthApiResult<AuthRefreshResponse> = error("unused")
        override suspend fun currentUser(authorization: String): AuthApiResult<StoredAuthUser> = error("unused")
        override suspend fun logout(refreshToken: String, authorization: String?): AuthApiResult<Unit> = error("unused")
        override suspend fun createServer(authorization: String, bodyText: String): AuthApiResult<StoredAuthServer> = error("unused")
    }

    private class FakeGuestRecoveryNetworkClient(
        private val eventsLog: MutableList<String>,
    ) : RaftNetworkClient {
        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            eventsLog += "$method $path"
            return when (path) {
                "servers/server-1/members" ->
                    HomeNetworkResponse(
                        200,
                        """[{"userId":"user-1","name":"guest","displayName":"Guest User","role":"member","joinedAt":"2026-01-01T00:00:00Z"}]""",
                    )
                "agents" ->
                    HomeNetworkResponse(
                        200,
                        """{"agents":[{"id":"agent-1","serverId":"server-1","name":"helper","displayName":"Helper","status":"active","activity":"idle"}]}""",
                    )
                "servers/server-1/machines" ->
                    HomeNetworkResponse(
                        200,
                        """{"machines":[{"id":"machine-1","name":"Mac Studio","status":"online","statusVersion":1,"runtimes":["codex"]}]}""",
                    )
                "servers/server-1" ->
                    HomeNetworkResponse(
                        200,
                        """{"id":"server-1","name":"Slock","slug":"slock","role":"member"}""",
                    )
                "servers/server-1/channels" -> HomeNetworkResponse(200, """[]""")
                "servers/server-1/invitations" -> HomeNetworkResponse(200, """[]""")
                else -> HomeNetworkResponse(200, """{}""")
            }
        }
    }

    private class FakeGuestRecoveryComputersApi(
        private val eventsLog: MutableList<String>,
    ) : RaftComputersApi {
        var calls: Int = 0
            private set

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse {
            calls += 1
            eventsLog += "GET servers/${serverId.value}/machines"
            return HomeNetworkResponse(
                200,
                """{"machines":[{"id":"machine-1","name":"Mac Studio","status":"online","statusVersion":1,"runtimes":["codex"]}]}""",
            )
        }

        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse = error("unused")
    }

    private class FakeGuestRecoveryHomeApi : RaftHomeApi {
        override suspend fun channels(priority: DataRequestPriority): HomeNetworkResponse = HomeNetworkResponse(200, "[]")
        override suspend fun directMessages(priority: DataRequestPriority): HomeNetworkResponse = HomeNetworkResponse(200, "[]")
        override suspend fun channelUnreadCounts(priority: DataRequestPriority): HomeNetworkResponse = HomeNetworkResponse(200, "{}")
        override suspend fun serverUnreadSummary(priority: DataRequestPriority): HomeNetworkResponse = HomeNetworkResponse(200, "[]")
    }
}
