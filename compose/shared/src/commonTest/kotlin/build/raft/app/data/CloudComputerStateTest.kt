@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.MembersAgentLifecycleAction
import build.raft.app.RaftComputerBulkAction
import build.raft.app.RaftComputerBulkAgentActions
import build.raft.app.RaftComputerCardFacts
import build.raft.app.SharedCreateAgentMachineOption
import build.raft.app.cardFacts
import build.raft.app.members.MembersRowAgentControls
import build.raft.app.members.buildMembersManagementMenuItems
import build.raft.app.members.membersRowAgentControls
import build.raft.app.members.membersRowComputerCloudPause
import build.raft.app.members.profilev2.AgentProfileV2HeaderControls
import build.raft.app.members.profilev2.agentProfileV2HeaderControls
import build.raft.app.members.resolveMembersAgentComputerOfflineCardState
import build.raft.app.model.AvatarReference
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.app.runPortableCoroutineTest
import build.raft.app.toRaftComputerRow
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CloudComputerStateTest {
    @AfterTest
    fun tearDown() {
        CloudComputerWakeAskedStore.resetForTests()
    }

    private fun computer(
        id: String = "cloud-1",
        status: ComputerStatus = ComputerStatus.Offline,
        cloudState: String? = null,
    ) = ComputerSummary(
        id = id,
        name = "Cloud Computer",
        status = status,
        statusVersion = 1L,
        apiKeyPrefix = null,
        runtimes = listOf("claude"),
        daemonVersion = null,
        computerVersion = "1.81.0",
        isComputer = true,
        hostname = "cloud-1",
        os = "linux",
        description = null,
        lastHeartbeat = "2026-12-26T00:00:00Z",
        createdAt = "2026-12-01T00:00:00Z",
        cloudState = cloudState,
    )

    private fun agentMember(
        id: String = "agent-1",
        machineId: String? = "cloud-1",
        lifecycleStatus: String? = "active",
        creatorUserId: String? = "user-1",
    ) = MemberProfile(
        id = MemberId(id),
        displayName = "Nova",
        handle = "@nova",
        kind = MemberKind.Agent,
        avatar = AvatarReference.Pixel("robot"),
        avatarLabel = "N",
        presence = Presence.Offline,
        agentLifecycleStatus = lifecycleStatus,
        agentCreatorUserId = creatorUserId,
        permissionBadges = listOfNotNull(machineId?.let { "computer-id:$it" }),
    )

    private fun sampleSessionStore(serverId: ServerId = ServerId("server-1")): RaftAuthSessionStore =
        InMemoryRaftAuthSessionStore(
            StoredAuthSession(
                user =
                    StoredAuthUser(
                        id = "user-1",
                        email = "user@raft.build",
                        name = "User",
                        displayName = "Raft User",
                        description = null,
                        avatarUrl = null,
                        emailVerified = true,
                    ),
                accessToken = "token-access",
                refreshToken = "token-refresh",
                selectedServerId = serverId.value,
                selectedServerSlug = "raft-test",
                servers =
                    listOf(
                        StoredAuthServer(
                            id = serverId.value,
                            name = "Raft Test",
                            slug = "raft-test",
                            ownerId = "user-1",
                            onboardingAgentId = "agent-1",
                            plan = "team",
                            planDowngradedAt = null,
                            role = "owner",
                            createdAt = "2026-05-06T00:00:00Z",
                        )
                    ),
            )
        )

    @Test
    fun machineCloudPauseOfReadsCloudStateBeforeConnectionAndUpgradesAsleepWhileWakeAsked() {
        val now = 1_000_000L
        assertEquals(MachineCloudPause.Asleep, machineCloudPauseOf(ComputerStatus.Offline, "asleep", null, now))
        assertEquals(MachineCloudPause.Waking, machineCloudPauseOf(ComputerStatus.Offline, "waking", null, now))
        assertEquals(MachineCloudPause.Error, machineCloudPauseOf(ComputerStatus.Offline, "error", null, now))

        // Running, provisioning, deleting, unknown, or absent while disconnected read as ordinary offline (null).
        for (state in listOf("running", "provisioning", "deleting", "something_new", "", "   ", null)) {
            assertNull(machineCloudPauseOf(ComputerStatus.Offline, state, now, now), "cloudState=$state")
        }

        // Connected again: pause is over regardless of cloudState or wakeAskedAtMs.
        assertNull(machineCloudPauseOf(ComputerStatus.Online, "asleep", now, now))
        assertNull(machineCloudPauseOf(ComputerStatus.Online, "waking", now, now))
        assertNull(machineCloudPauseOf(ComputerStatus.Online, "error", now, now))

        // A Start that asked the wake upgrades asleep -> waking for CLOUD_WAKE_ASKED_MS (6 minutes).
        assertEquals(MachineCloudPause.Waking, machineCloudPauseOf(ComputerStatus.Offline, "asleep", now - 1_000L, now))
        assertEquals(MachineCloudPause.Asleep, machineCloudPauseOf(ComputerStatus.Offline, "asleep", now - CLOUD_WAKE_ASKED_MS, now))
        // In error, wakeAskedAtMs does NOT turn error into waking.
        assertEquals(MachineCloudPause.Error, machineCloudPauseOf(ComputerStatus.Offline, "error", now - 1_000L, now))
    }

    @Test
    fun agentComputerHoldMapsPauseToDistinctLocalizedResources() {
        assertEquals(AgentComputerHold.None, agentComputerHold(computerOffline = false, cloudPause = MachineCloudPause.Asleep))
        assertNull(AgentComputerHold.None.statusLabelRes)

        assertEquals(AgentComputerHold.Asleep, agentComputerHold(computerOffline = true, cloudPause = MachineCloudPause.Asleep))
        assertSame(Res.string.agent_status_computer_asleep, AgentComputerHold.Asleep.statusLabelRes)

        assertEquals(AgentComputerHold.Waking, agentComputerHold(computerOffline = true, cloudPause = MachineCloudPause.Waking))
        assertSame(Res.string.agent_status_computer_waking, AgentComputerHold.Waking.statusLabelRes)

        assertEquals(AgentComputerHold.Offline, agentComputerHold(computerOffline = true, cloudPause = MachineCloudPause.Error))
        assertEquals(AgentComputerHold.Offline, agentComputerHold(computerOffline = true, cloudPause = null))
        assertSame(Res.string.agent_status_computer_offline, AgentComputerHold.Offline.statusLabelRes)
    }

    @Test
    fun agentRuntimeControlsMatchWebAcrossAllCloudAndOfflineStates() {
        fun controls(
            canControl: Boolean = true,
            canStop: Boolean = true,
            online: Boolean? = false,
            computerOffline: Boolean = true,
            stoppedByPerson: Boolean = false,
            cloudPause: MachineCloudPause? = null,
        ) = agentRuntimeControls(
            canControl = canControl,
            canStop = canStop,
            online = online,
            computerOffline = computerOffline,
            stoppedByPerson = stoppedByPerson,
            cloudPause = cloudPause,
        )

        // Asleep: Start shown & enabled, replaces Stop; Restart / Reset hidden.
        assertEquals(
            AgentRuntimeControls(start = true, startDisabled = false, stop = false, restartReset = false),
            controls(cloudPause = MachineCloudPause.Asleep),
        )
        // Waking (or startPending): Start shown & disabled, replaces Stop; Restart / Reset hidden.
        assertEquals(
            AgentRuntimeControls(start = true, startDisabled = true, stop = false, restartReset = false),
            controls(cloudPause = MachineCloudPause.Waking),
        )
        // Error: treated as ordinary offline Computer (no Start, Stop kept when !stoppedByPerson, no Restart / Reset).
        assertEquals(
            AgentRuntimeControls(start = false, startDisabled = false, stop = true, restartReset = false),
            controls(cloudPause = MachineCloudPause.Error),
        )
        assertEquals(
            AgentRuntimeControls(start = false, startDisabled = false, stop = false, restartReset = false),
            controls(cloudPause = MachineCloudPause.Error, stoppedByPerson = true),
        )
        // A person stopped it on an asleep Cloud Computer: Start still shown & enabled.
        assertEquals(
            AgentRuntimeControls(start = true, startDisabled = false, stop = false, restartReset = false),
            controls(stoppedByPerson = true, cloudPause = MachineCloudPause.Asleep),
        )
        // Ordinary offline Computer: unchanged.
        assertEquals(
            AgentRuntimeControls(start = false, startDisabled = false, stop = true, restartReset = false),
            controls(cloudPause = null),
        )
        // Viewer without control permission gets nothing.
        assertEquals(
            AgentRuntimeControls(start = false, startDisabled = false, stop = false, restartReset = false),
            controls(canControl = false, cloudPause = MachineCloudPause.Asleep),
        )
        // Viewer who can start but cannot stop still gets Start while asleep.
        assertEquals(
            AgentRuntimeControls(start = true, startDisabled = false, stop = false, restartReset = false),
            controls(canStop = false, cloudPause = MachineCloudPause.Asleep),
        )
        // Running agent on an asleep machine still offers Stop.
        assertEquals(
            AgentRuntimeControls(start = false, startDisabled = false, stop = true, restartReset = false),
            controls(online = true, cloudPause = MachineCloudPause.Asleep),
        )
        // Connected again: pause is ignored and Restart / Reset returns.
        assertEquals(
            AgentRuntimeControls(start = true, startDisabled = false, stop = false, restartReset = true),
            controls(computerOffline = false, cloudPause = MachineCloudPause.Waking),
        )
    }

    @Test
    fun headerRowMenuAndManagementMenuFollowCloudComputerControls() {
        assertEquals(
            AgentProfileV2HeaderControls(start = true, stop = false, restartReset = false, startDisabled = false),
            agentProfileV2HeaderControls(
                canManage = true,
                deleted = false,
                appManaged = false,
                isExternalAgent = false,
                online = false,
                computerOffline = true,
                stoppedByPerson = false,
                cloudPause = MachineCloudPause.Asleep,
            ),
        )
        assertEquals(
            AgentProfileV2HeaderControls(start = true, stop = false, restartReset = false, startDisabled = true),
            agentProfileV2HeaderControls(
                canManage = true,
                deleted = false,
                appManaged = false,
                isExternalAgent = false,
                online = false,
                computerOffline = true,
                stoppedByPerson = false,
                cloudPause = MachineCloudPause.Waking,
            ),
        )
        assertEquals(
            AgentProfileV2HeaderControls(start = false, stop = true, restartReset = false, startDisabled = false),
            agentProfileV2HeaderControls(
                canManage = true,
                deleted = false,
                appManaged = false,
                isExternalAgent = false,
                online = false,
                computerOffline = true,
                stoppedByPerson = false,
                cloudPause = MachineCloudPause.Error,
            ),
        )

        val member = agentMember()
        val now = 2_000_000L
        val asleepMachines = listOf(SharedCreateAgentMachineOption(id = "cloud-1", name = "Cloud", status = "offline", cloudState = "asleep"))
        assertEquals(
            MachineCloudPause.Asleep,
            membersRowComputerCloudPause(member, asleepMachines, wakeAskedAtMs = emptyMap(), nowMs = now),
        )
        assertEquals(
            MachineCloudPause.Waking,
            membersRowComputerCloudPause(member, asleepMachines, wakeAskedAtMs = mapOf("cloud-1" to now - 5_000L), nowMs = now),
        )
        assertEquals(
            MembersRowAgentControls(start = true, stop = false, restartReset = false, startDisabled = true),
            membersRowAgentControls(
                member = member,
                viewerRole = "member",
                currentUserId = "user-2",
                currentServerId = "server-1",
                online = false,
                computerOffline = true,
                cloudPause = MachineCloudPause.Waking,
            ),
        )

        // Legacy management menu: hides Restart/Reset while disconnected and disables Start with waking label.
        val wakingMenu =
            buildMembersManagementMenuItems(
                primaryAction = MembersAgentLifecycleAction.Start,
                canManage = true,
                deleted = false,
                inProgress = false,
                computerOffline = true,
                startDisabled = true,
            )
        assertEquals(1, wakingMenu.size)
        assertEquals(MembersAgentLifecycleAction.Start.actionKey, wakingMenu.single().id)
        assertFalse(wakingMenu.single().enabled)
    }

    @Test
    fun offlineCardIsSuppressedForAsleepAndWakingButKeptForErrorAndRegularOffline() {
        val now = 5_000_000L
        assertNull(
            resolveMembersAgentComputerOfflineCardState(
                machineId = "cloud-1",
                machines = listOf(computer(cloudState = "asleep")),
                nowMs = now,
            )
        )
        assertNull(
            resolveMembersAgentComputerOfflineCardState(
                machineId = "cloud-1",
                machines = listOf(computer(cloudState = "waking")),
                nowMs = now,
            )
        )
        assertNull(
            resolveMembersAgentComputerOfflineCardState(
                machineId = "cloud-1",
                machines = listOf(computer(cloudState = "asleep")),
                cloudWakeAskedAtMs = mapOf("cloud-1" to now - 1_000L),
                nowMs = now,
            )
        )
        assertNotNull(
            resolveMembersAgentComputerOfflineCardState(
                machineId = "cloud-1",
                machines = listOf(computer(cloudState = "error")),
                nowMs = now,
            )
        )
        assertNotNull(
            resolveMembersAgentComputerOfflineCardState(
                machineId = "cloud-1",
                machines = listOf(computer(cloudState = "running")),
                nowMs = now,
            )
        )
        assertNotNull(
            resolveMembersAgentComputerOfflineCardState(
                machineId = "cloud-1",
                machines = listOf(computer(cloudState = null)),
                nowMs = now,
            )
        )
    }

    @Test
    fun computerRowCardFactsPreserveCloudStateForListRendering() {
        val asleepSnapshot =
            SettingsComputerSnapshot(
                id = "cloud-1",
                name = "Cloud Computer",
                daemonVersion = "",
                computerVersion = "1.81.0",
                isComputer = true,
                online = false,
                hostname = "cloud-1",
                platform = "linux",
                description = null,
                lastSeenLabel = "2026-12-26T00:00:00Z",
                runtimes = listOf("claude"),
                createdAt = "2026-12-01T00:00:00Z",
                lastHeartbeat = "2026-12-26T00:00:00Z",
                apiKeyPrefix = null,
                statusVersion = 1L,
                cloudState = "asleep",
            )
        assertEquals(
            RaftComputerCardFacts.Offline(lastSeenAt = "2026-12-26T00:00:00Z", cloudState = "asleep"),
            asleepSnapshot.toRaftComputerRow().cardFacts(),
        )
        assertEquals(
            RaftComputerCardFacts.Offline(lastSeenAt = "2026-12-26T00:00:00Z", cloudState = "waking"),
            asleepSnapshot.copy(cloudState = "waking").toRaftComputerRow().cardFacts(),
        )
        assertEquals(
            RaftComputerCardFacts.Offline(lastSeenAt = "2026-12-26T00:00:00Z", cloudState = "error"),
            asleepSnapshot.copy(cloudState = "error").toRaftComputerRow().cardFacts(),
        )
    }

    @Test
    fun detailStoreTreatsStartPendingRefusalAsNeitherFailureNorPrematureSuccess() = runPortableCoroutineTest {
        val agentId = MemberId("agent-cloud")
        val store = SharedAgentDetailStore(logger = {})
        val pendingError =
            ScreenError(
                code = "http_409",
                serverCode = "machine_offline",
                serverMessage = "Machine is offline",
                httpStatus = 409,
                serverFields = mapOf(AGENT_START_PENDING_SERVER_FIELD to "true"),
            )
        val actions =
            object : SharedAgentDetailActions {
                override suspend fun runLifecycleAction(
                    agentId: MemberId,
                    action: MembersAgentLifecycleAction,
                    workspaceChoice: AgentArchiveWorkspaceChoice,
                ): DataResult<AgentLifecycleActionResult> = DataResult.Error(pendingError)

                override fun copyDiagnostics(diagnostics: String) = Unit
                override suspend fun reportIssue(request: SharedAgentIssueReportRequest): DataResult<AgentIssueReportResult> =
                    DataResult.Empty(EmptyReason.NoMembers)
                override suspend fun updateAgentProfile(request: AgentProfileUpdateRequest): DataResult<MemberProfile> =
                    DataResult.Empty(EmptyReason.NoMembers)
            }
        val returned = assertIs<DataResult.Error>(store.runLifecycleAction(agentId, MembersAgentLifecycleAction.Start, actions))
        assertTrue(returned.error.isStartPendingRefusal())
        assertNull(store.state.value.lastActionResult?.error)
        assertNull(store.state.value.lastActionResult?.successLabel)
    }

    @Test
    fun bulkStartTreatsStartPendingAsAcceptedWakeAndRecordsWakeAsked() = runPortableCoroutineTest {
        var nextResponse =
            HomeNetworkResponse(
                code = 409,
                bodyText = null,
                errorBodyText = """{"code":"machine_offline","error":"Machine is offline","startPending":true}""",
            )
        val network =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse = nextResponse
            }
        val repository =
            RealMemberRepository(
                sessionStore = sampleSessionStore(),
                networkClient = network,
                channelAuthorityStore = null,
            )
        val agentsApiClient = RaftAgentsApiClient(RaftAgentsNetworkApi(network))
        val computersApiClient = RaftComputersApiClient(RaftComputersNetworkApi(network))
        val coordinator = SharedCreateAgentCoordinator(agentsApiClient = agentsApiClient, computersApiClient = computersApiClient)
        val bulkActions =
            RaftComputerBulkAgentActions(
                memberRepository = repository,
                agentsApi = agentsApiClient,
                modelCatalog = coordinator,
                serverId = "server-1",
                machineId = "cloud-1",
            )

        assertNull(bulkActions.run("agent-1", RaftComputerBulkAction.Start))
        assertNotNull(CloudComputerWakeAskedStore.askedAtMs("cloud-1"))

        nextResponse =
            HomeNetworkResponse(
                code = 409,
                bodyText = null,
                errorBodyText = """{"code":"machine_offline","error":"Machine is offline"}""",
            )
        val plainFailure = bulkActions.run("agent-1", RaftComputerBulkAction.Start)
        assertNotNull(plainFailure)
        assertTrue(plainFailure.isMachineOfflineRefusal())
        assertFalse(plainFailure.isStartPendingRefusal())
    }
}
