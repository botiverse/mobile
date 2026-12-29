@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AppLocale
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftComputersApi
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.RuntimeAccountUsageViewer
import build.raft.app.data.SharedComputersOwner
import build.raft.app.data.SharedComputersServerSlice
import build.raft.app.data.SharedComputersState
import build.raft.app.data.SharedRuntimeAccountUsageStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.members.MembersAgentProfileEditInputs
import build.raft.app.members.MembersAgentRuntimeConfigSection
import build.raft.app.members.MembersAgentRuntimeModelInputs
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.members.membersAgentShouldLoadRuntimeModels
import build.raft.app.members.profilev2.AgentProfileV2AccountUsage
import build.raft.app.members.profilev2.rememberAgentProfileV2AccountUsage
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI regressions for Agent detail machine-level authorization
 * (`GET .../machines/:machineId/runtime-models/:runtime` and `.../runtime-account-usage`):
 * - [MembersAgentRuntimeConfigSection] sends zero `runtime-models` requests while
 *   `canLoadRuntimeModels` is false, and fires once when it flips true (e.g., once the computers
 *   snapshot confirms a non-admin viewer attached the Computer, or after a role promotion).
 * - [rememberAgentProfileV2AccountUsage] delegates to `membersAgentRuntimeUsageCanViewMachine`, so
 *   legacy `machines.userId` (`creatorUserId`) and stale cross-account `computersState` never issue
 *   403 `runtime-account-usage` probes, while live controllers and admins load cleanly.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MembersAgentRuntimeModelsGateUiTest {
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
    fun runtimeConfigSectionSkipsRuntimeModelsWhenUnauthorizedAndLoadsOnceAuthorized() =
        runRobolectricComposeUiTest {
            assertFalse(MembersAgentRuntimeModelInputs().canLoadRuntimeModels)

            val requested = mutableListOf<Triple<String, String, Boolean>>()
            var canLoad by mutableStateOf(false)
            var currentMachineId by mutableStateOf("mac-1")
            var simulateForbidden by mutableStateOf(false)
            val member =
                MemberProfile(
                    id = MemberId("agent-1"),
                    displayName = "Atlas",
                    handle = "atlas",
                    kind = MemberKind.Agent,
                    serverId = ServerId("srv-1"),
                    serverRole = "member",
                )

            setContent {
                val summary =
                    AgentDetailSummary(
                        id = "agent-1",
                        name = "atlas",
                        displayName = "Atlas",
                        runtime = "claude",
                        model = "claude-opus-4-6",
                        machineId = currentMachineId,
                        status = "active",
                    )
                var blockedKeys by remember(canLoad) { mutableStateOf(emptySet<Pair<String, String>>()) }
                RaftDesignSystemTheme {
                    val errorStrings = localizedErrorPresentationStrings()
                    MembersAgentRuntimeConfigSection(
                        member = member,
                        summary = summary,
                        agentStatusIndicatorState = null,
                        edit =
                            MembersAgentProfileEditInputs(
                                canEdit = true,
                                canManage = true,
                                agentProfileEditAuthority = null,
                                agentDetailActions = null,
                                onUpdateAgentProfile = null,
                                onApplyAgentProfileResult = {},
                                onUnavailableAction = {},
                                errorStrings = errorStrings,
                            ),
                        runtimeModels =
                            MembersAgentRuntimeModelInputs(
                                agentMachineRuntimes = listOf("claude"),
                                onAgentRuntimeModelsRequest = { runtime, force ->
                                    if (
                                        membersAgentShouldLoadRuntimeModels(
                                            canEditMachine = canLoad,
                                            serverId = "srv-1",
                                            machineId = currentMachineId,
                                            runtime = runtime,
                                            force = force,
                                            loadedKeys = emptySet(),
                                            inFlightKeys = emptySet(),
                                            blockedKeys = blockedKeys,
                                        )
                                    ) {
                                        requested += Triple(currentMachineId, runtime, force)
                                        if (simulateForbidden) {
                                            blockedKeys = blockedKeys + (currentMachineId to runtime)
                                        }
                                    }
                                },
                                canLoadRuntimeModels = canLoad,
                            ),
                        createAgentFormStore = null,
                        onApplyAgentRuntimeConfigProjection = { _, _, _ -> false },
                    )
                }
            }
            waitForIdle()
            assertEquals(emptyList(), requested)

            // Flipping authorized loads once for mac-1 (and records 403 into blockedKeys).
            simulateForbidden = true
            canLoad = true
            waitForIdle()
            assertEquals(listOf(Triple("mac-1", "claude", false)), requested)

            // Migrating the agent to mac-2 while authorized and keeping the same runtime triggers a
            // fresh load for mac-2.
            simulateForbidden = false
            currentMachineId = "mac-2"
            waitForIdle()
            assertEquals(
                listOf(Triple("mac-1", "claude", false), Triple("mac-2", "claude", false)),
                requested,
            )

            // Switching back to mac-1 while still in the same `canLoad = true` epoch stays blocked.
            currentMachineId = "mac-1"
            waitForIdle()
            assertEquals(
                listOf(Triple("mac-1", "claude", false), Triple("mac-2", "claude", false)),
                requested,
            )

            // Losing and regaining Computer control (`true -> false -> true`) clears blockedKeys and
            // reloads mac-1 cleanly.
            canLoad = false
            waitForIdle()
            assertEquals(
                listOf(Triple("mac-1", "claude", false), Triple("mac-2", "claude", false)),
                requested,
            )

            canLoad = true
            waitForIdle()
            assertEquals(
                listOf(
                    Triple("mac-1", "claude", false),
                    Triple("mac-2", "claude", false),
                    Triple("mac-1", "claude", false),
                ),
                requested,
            )
        }

    @Test
    fun profileV2AccountUsageRejectsLegacyCreatorUserIdAndStaleOwnerAndAllowsLiveController() =
        runRobolectricComposeUiTest {
            val owner = SharedComputersOwner("https://api.example", "user-1", "gen-1")
            val memberViewer = RuntimeAccountUsageViewer(currentUserId = "user-1", canEditMachines = false)
            val adminViewer = RuntimeAccountUsageViewer(currentUserId = "user-1", canEditMachines = true)
            val api = RecordingUsageComputersApi()
            val store =
                SharedRuntimeAccountUsageStore(
                    client = RaftComputersApiClient(api),
                    currentIdentity = { owner },
                    clock = { 1_000L },
                )

            val legacyRegistrantMachine =
                sampleComputer(
                    id = "mac-1",
                    attachedByCurrentUser = false,
                    creatorUserId = "user-1",
                    controlledByCurrentUser = null,
                )
            val attachedMachine =
                sampleComputer(
                    id = "mac-1",
                    attachedByCurrentUser = true,
                    creatorUserId = "user-other",
                    controlledByCurrentUser = null,
                )
            val controlledMachine =
                sampleComputer(
                    id = "mac-1",
                    attachedByCurrentUser = false,
                    creatorUserId = "user-other",
                    controlledByCurrentUser = true,
                )

            val computersFlow =
                MutableStateFlow(
                    SharedComputersState(
                        owner = owner,
                        serverSlices = mapOf("srv-1" to SharedComputersServerSlice(machines = listOf(legacyRegistrantMachine))),
                    )
                )
            var currentViewer by mutableStateOf(memberViewer)
            var currentComputer by mutableStateOf<ComputerSummary?>(legacyRegistrantMachine)
            var observedUsage: AgentProfileV2AccountUsage = AgentProfileV2AccountUsage.None

            setContent {
                val access =
                    MembersRuntimeAccountUsageAccess(
                        store = store,
                        owner = owner,
                        serverId = "srv-1",
                        viewer = currentViewer,
                        computersStateFlow = computersFlow,
                    )
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalMembersRuntimeAccountUsageAccess provides access) {
                        observedUsage =
                            rememberAgentProfileV2AccountUsage(
                                agentId = "agent-1",
                                runtimeId = "claude",
                                machineId = "mac-1",
                                computerOnline = true,
                                computer = currentComputer,
                                isExternalAgent = false,
                                enabled = true,
                            )
                    }
                }
            }

            // 1. Legacy machines.userId (`creatorUserId`) without live attachment must fail closed.
            waitForIdle()
            assertEquals(0, api.usageRequests.size)
            assertEquals(AgentProfileV2AccountUsage.None, observedUsage)

            // 2. Account-switch race: stale `computersState.owner` must fail closed even if `computer`
            //    has `attachedByCurrentUser = true`.
            computersFlow.value =
                SharedComputersState(
                    owner = owner.copy(accountId = "user-prev", sessionGeneration = "gen-prev"),
                    serverSlices = mapOf("srv-1" to SharedComputersServerSlice(machines = listOf(attachedMachine))),
                )
            currentComputer = attachedMachine
            waitForIdle()
            assertEquals(0, api.usageRequests.size)
            assertEquals(AgentProfileV2AccountUsage.None, observedUsage)

            // 3. Matching owner + server `controlledByCurrentUser = true` loads usage.
            computersFlow.value =
                SharedComputersState(
                    owner = owner,
                    serverSlices = mapOf("srv-1" to SharedComputersServerSlice(machines = listOf(controlledMachine))),
                )
            currentComputer = controlledMachine
            waitForIdle()
            assertEquals(listOf("srv-1/mac-1/claude"), api.usageRequests)
            assertIs<AgentProfileV2AccountUsage.Windows>(observedUsage)

            // 4. Server admin (`canEditMachines = true`) is allowed even when machine slice is empty.
            computersFlow.value = SharedComputersState(owner = owner, serverSlices = emptyMap())
            currentComputer = null
            currentViewer = adminViewer
            waitForIdle()
            assertIs<AgentProfileV2AccountUsage.Windows>(observedUsage)
        }

    private fun sampleComputer(
        id: String,
        attachedByCurrentUser: Boolean,
        creatorUserId: String?,
        controlledByCurrentUser: Boolean?,
    ): ComputerSummary =
        ComputerSummary(
            id = id,
            name = "Mac Studio",
            status = ComputerStatus.Online,
            statusVersion = 1L,
            apiKeyPrefix = null,
            runtimes = listOf("claude"),
            daemonVersion = "1.0.0",
            computerVersion = "1.4.2",
            isComputer = true,
            hostname = "mac-studio.local",
            os = "darwin",
            description = null,
            lastHeartbeat = null,
            createdAt = null,
            creatorUserId = creatorUserId,
            attachedByCurrentUser = attachedByCurrentUser,
            controlledByCurrentUser = controlledByCurrentUser,
        )

    private class RecordingUsageComputersApi : RaftComputersApi {
        val usageRequests = mutableListOf<String>()

        override suspend fun runtimeAccountUsage(
            serverId: ServerId,
            machineId: String,
            provider: String,
        ): HomeNetworkResponse {
            usageRequests += "${serverId.value}/$machineId/$provider"
            return HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"state":"fresh","snapshot":{"provider":"claude","accounts":[{"accountKey":"a","health":"ok","windows":[{"id":"w5h","label":"5h","status":"ok","usedRatio":0.4,"resetsAt":null}]}]}}""",
            )
        }

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse = error("unused")
        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse = error("unused")
    }
}
