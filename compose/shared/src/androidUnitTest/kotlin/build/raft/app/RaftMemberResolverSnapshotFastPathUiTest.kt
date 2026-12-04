package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.data.ActorResolveOutcome
import build.raft.app.data.MemberSnapshot
import build.raft.app.data.PresenceNoopMemberRepository
import build.raft.app.data.RaftModelLabelCatalogs
import build.raft.app.data.ResolvedActor
import build.raft.app.data.ServerModelLabelCatalog
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.LocalRaftMemberAppBotResolver
import build.raft.app.members.RaftAppBotIdentity
import build.raft.app.members.RaftMemberAppBotResolver
import build.raft.app.members.RaftMemberAppBotSnapshotSource
import build.raft.app.members.RaftMemberAuthorFacts
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.RaftMemberAvatarSnapshotSource
import build.raft.app.members.RaftMemberModelLabelResolver
import build.raft.app.members.RaftMemberModelLabelSnapshotSource
import build.raft.app.members.rememberRaftJointActor
import build.raft.app.members.rememberRaftMemberAppBot
import build.raft.app.members.rememberRaftMemberAppBotResolver
import build.raft.app.members.rememberRaftMemberAuthorFacts
import build.raft.app.members.rememberRaftMemberAvatarPending
import build.raft.app.members.rememberRaftMemberAvatarResolver
import build.raft.app.members.rememberRaftMemberAvatarWireValue
import build.raft.app.members.rememberRaftMemberModelLabel
import build.raft.app.members.rememberRaftMemberModelLabelResolver
import build.raft.app.model.AgentStatus
import build.raft.app.model.AvatarReference
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies #proj-mobile:#553: snapshot-backed member resolvers read via Compose `derivedStateOf`
 * with zero per-row `StateFlow`/`combine` coroutine subscriptions while reacting to store updates
 * and preserving member-switch frame safety.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaftMemberResolverSnapshotFastPathUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @AfterTest
    fun tearDown() {
        RaftModelLabelCatalogs.clear()
    }

    @Test
    fun snapshotBackedAvatarResolverNeverInvokesPerRowFlowsAndReactsToStoreAndJointUpdates() =
        runRobolectricComposeUiTest {
            val serverId = ServerId(SERVER_ID)
            val remoteAgentId = "0b6f7d1e-0000-4e4e-9b9b-000000000553"
            val store =
                SharedServerMembersStore(
                    memberRepository = PresenceNoopMemberRepository,
                    actorResolve = { _, _ -> ActorResolveOutcome.Resolved(emptyList()) },
                    actorResolveScope = CoroutineScope(SupervisorJob()),
                )
            var avatarFlowCalls = 0
            var pendingFlowCalls = 0
            var jointFlowCalls = 0

            var localAvatar: String? = null
            var localPending = false
            var remoteJointActor: ResolvedActor? = null
            var remoteAvatar: String? = null

            setContent {
                val membersSnapshotState =
                    remember(store, serverId) { store.serverMembersProfileSnapshotFlow(serverId) }
                        .collectAsState(store.currentServerMembersProfileSnapshot(serverId))
                val jointActors = store.jointActors
                val jointSnapshotState =
                    if (jointActors != null) {
                        remember(jointActors, serverId) { jointActors.serverSnapshotFlow(serverId) }
                            .collectAsState(jointActors.currentServerSnapshot(serverId))
                    } else {
                        null
                    }
                val resolver =
                    remember(store, serverId, membersSnapshotState, jointSnapshotState) {
                        RaftMemberAvatarResolver(
                            currentAvatar = { null },
                            avatarFlow = {
                                avatarFlowCalls += 1
                                flowOf(null)
                            },
                            jointActorRead = { _, _ ->
                                jointFlowCalls += 1
                                flowOf(null)
                            },
                            jointSurface = true,
                            agentPendingFlow = { _, _ ->
                                pendingFlowCalls += 1
                                flowOf(false)
                            },
                            snapshotSource =
                                RaftMemberAvatarSnapshotSource(
                                    serverMembersStore = store,
                                    serverId = serverId,
                                    membersSnapshotState = membersSnapshotState,
                                    jointSnapshotState = jointSnapshotState,
                                ),
                        )
                    }
                localAvatar = rememberRaftMemberAvatarWireValue(resolver, LOCAL_AGENT_ID)
                localPending = rememberRaftMemberAvatarPending(resolver, MemberKind.Agent, LOCAL_AGENT_ID)
                remoteJointActor =
                    rememberRaftJointActor(
                        memberAvatarResolver = resolver,
                        kind = MemberKind.Agent,
                        memberId = remoteAgentId,
                        enabled = true,
                    )
                remoteAvatar = rememberRaftMemberAvatarWireValue(resolver, remoteAgentId)
            }

            waitForIdle()
            assertEquals(0, avatarFlowCalls, "snapshot fast path must not subscribe per-row avatarFlow")
            assertEquals(0, pendingFlowCalls, "snapshot fast path must not subscribe per-row agentPendingFlow")
            assertEquals(0, jointFlowCalls, "snapshot fast path must not subscribe per-row jointActorRead")
            assertNull(localAvatar)
            assertTrue(localPending, "unseeded agent avatar should start pending before roster settles")
            assertNull(remoteJointActor)

            val uploadedAvatar = "https://cdn.raft.build/avatars/agents/553a.webp"
            runOnIdle {
                store.seed(
                    MemberSnapshot(
                        server = ServerSummary(id = serverId, name = "Raft"),
                        members =
                            listOf(
                                MemberProfile(
                                    id = MemberId(LOCAL_AGENT_ID),
                                    displayName = "Lagoon",
                                    handle = "lagoon",
                                    kind = MemberKind.Agent,
                                    avatar = AvatarReference.fromWireValue(uploadedAvatar),
                                    serverId = serverId,
                                ),
                            ),
                    )
                )
            }
            waitForIdle()
            assertEquals(uploadedAvatar, localAvatar)
            assertFalse(localPending)

            val jointAvatar = "https://cdn.raft.build/avatars/agents/553b.webp"
            runOnIdle {
                store.jointActors?.applyActorUpdated(
                    serverId,
                    ResolvedActor(
                        kind = MemberKind.Agent,
                        id = remoteAgentId,
                        homeServerId = "server-peer",
                        name = "peer-bot",
                        displayName = "Peer Bot",
                        avatarUrl = jointAvatar,
                        gravatarHash = null,
                    ),
                )
            }
            waitForIdle()
            assertEquals(jointAvatar, remoteJointActor?.avatarUrl)
            assertEquals(jointAvatar, remoteAvatar)
            assertEquals(0, avatarFlowCalls)
            assertEquals(0, pendingFlowCalls)
            assertEquals(0, jointFlowCalls)
        }

    @Test
    fun rememberRaftJointActorShortCircuitsWithoutSubscribingWhenDisabled() =
        runRobolectricComposeUiTest {
            var jointFlowCalls = 0
            var resolved: ResolvedActor? =
                ResolvedActor(
                    kind = MemberKind.Agent,
                    id = LOCAL_AGENT_ID,
                    homeServerId = "server-peer",
                    name = "unexpected",
                    displayName = "Unexpected",
                    avatarUrl = null,
                    gravatarHash = null,
                )
            val resolver =
                RaftMemberAvatarResolver(
                    currentAvatar = { null },
                    avatarFlow = { flowOf(null) },
                    jointActorRead = { _, _ ->
                        jointFlowCalls += 1
                        flowOf(null)
                    },
                )

            setContent {
                resolved =
                    rememberRaftJointActor(
                        memberAvatarResolver = resolver,
                        kind = MemberKind.Agent,
                        memberId = LOCAL_AGENT_ID,
                        enabled = false,
                    )
            }

            waitForIdle()
            assertNull(resolved)
            assertEquals(0, jointFlowCalls, "disabled rememberRaftJointActor must return null without subscribing")
        }

    @Test
    fun snapshotBackedAvatarResolverNeverPaintsPreviousSenderOnMemberSwitch() =
        runRobolectricComposeUiTest {
            val serverId = ServerId(SERVER_ID)
            val store = SharedServerMembersStore(PresenceNoopMemberRepository)
            val avatarA = "https://cdn.raft.build/avatars/users/a.webp"
            val avatarB = "https://cdn.raft.build/avatars/agents/b.webp"
            store.seed(
                MemberSnapshot(
                    server = ServerSummary(id = serverId, name = "Raft"),
                    members =
                        listOf(
                            MemberProfile(
                                id = MemberId("member-a"),
                                displayName = "Member A",
                                handle = "member-a",
                                kind = MemberKind.Human,
                                avatar = AvatarReference.fromWireValue(avatarA),
                                serverId = serverId,
                            ),
                            MemberProfile(
                                id = MemberId("member-b"),
                                displayName = "Member B",
                                handle = "member-b",
                                kind = MemberKind.Agent,
                                avatar = AvatarReference.fromWireValue(avatarB),
                                serverId = serverId,
                            ),
                        ),
                )
            )
            var activeMemberId by mutableStateOf("member-a")
            val committed = mutableListOf<Pair<String, String?>>()

            setContent {
                val resolver = rememberRaftMemberAvatarResolver(SERVER_ID, store)
                val id = activeMemberId
                val avatar = rememberRaftMemberAvatarWireValue(resolver, id)
                SideEffect { committed += id to avatar }
            }

            runOnIdle { activeMemberId = "member-b" }
            waitForIdle()

            assertEquals(setOf("member-a", "member-b"), committed.map { it.first }.toSet())
            val expected = mapOf("member-a" to avatarA, "member-b" to avatarB)
            committed.forEach { (id, value) ->
                assertEquals(expected[id], value, "frame for $id painted stale sender avatar: $committed")
            }
        }

    @Test
    fun snapshotBackedModelLabelAndAuthorFactsNeverInvokePerRowFlowsAndReactToCatalogUpdates() =
        runRobolectricComposeUiTest {
            val serverId = ServerId(SERVER_ID)
            val store = SharedServerMembersStore(PresenceNoopMemberRepository)
            var labelFlowCalls = 0
            var factsFlowCalls = 0
            var observedLabel: String? = null
            var observedFacts: RaftMemberAuthorFacts? = null

            setContent {
                val membersSnapshotState =
                    remember(store, serverId) { store.serverMembersProfileSnapshotFlow(serverId) }
                        .collectAsState(store.currentServerMembersProfileSnapshot(serverId))
                val catalogState =
                    remember(serverId) { RaftModelLabelCatalogs.catalogFlow(serverId.value) }
                        .collectAsState(RaftModelLabelCatalogs.currentCatalog(serverId.value))
                val resolver =
                    remember(store, serverId, membersSnapshotState, catalogState) {
                        RaftMemberModelLabelResolver(
                            currentLabel = { null },
                            labelFlow = {
                                labelFlowCalls += 1
                                flowOf(null)
                            },
                            currentAuthorFacts = { null },
                            authorFactsFlow = {
                                factsFlowCalls += 1
                                flowOf(null)
                            },
                            serverId = serverId.value,
                            snapshotSource =
                                RaftMemberModelLabelSnapshotSource(
                                    serverMembersStore = store,
                                    serverId = serverId,
                                    knownServers = emptyList(),
                                    membersSnapshotState = membersSnapshotState,
                                    catalogState = catalogState,
                                ),
                        )
                    }
                observedLabel =
                    rememberRaftMemberModelLabel(
                        modelLabelResolver = resolver,
                        memberId = LOCAL_AGENT_ID,
                        hoistedShowAgentModelName = true,
                        ensureCatalog = false,
                    )
                observedFacts = rememberRaftMemberAuthorFacts(resolver, LOCAL_AGENT_ID)
            }

            waitForIdle()
            assertEquals(0, labelFlowCalls, "snapshot fast path must not subscribe per-row labelFlow")
            assertEquals(0, factsFlowCalls, "snapshot fast path must not subscribe per-row authorFactsFlow")
            assertNull(observedLabel)
            assertNull(observedFacts)

            runOnIdle {
                store.seed(
                    MemberSnapshot(
                        server = ServerSummary(id = serverId, name = "Raft"),
                        members =
                            listOf(
                                MemberProfile(
                                    id = MemberId(LOCAL_AGENT_ID),
                                    displayName = "Lagoon",
                                    handle = "lagoon",
                                    kind = MemberKind.Agent,
                                    description = "Mobile DRI",
                                    roleDescription = "claude",
                                    model = "custom-model-553",
                                    permissionBadges = listOf("computer-id:machine-553"),
                                    serverId = serverId,
                                ),
                            ),
                    )
                )
            }
            waitForIdle()
            assertEquals("Mobile DRI", observedFacts?.description)
            assertEquals("custom-model-553", observedLabel)

            runOnIdle {
                RaftModelLabelCatalogs.publish(
                    SERVER_ID,
                    ServerModelLabelCatalog(
                        machines = mapOf("machine-553" to mapOf("claude" to mapOf("custom-model-553" to "Fable 5.5")))
                    ),
                )
            }
            waitForIdle()
            assertEquals("Fable 5.5", observedLabel)
            assertEquals(0, labelFlowCalls)
            assertEquals(0, factsFlowCalls)
        }

    @Test
    fun snapshotBackedAppBotAndAgentStatusResolversReactWithoutPerRowFlows() =
        runRobolectricComposeUiTest {
            val serverId = ServerId(SERVER_ID)
            val store = SharedServerMembersStore(PresenceNoopMemberRepository)
            var appBotFlowCalls = 0
            var statusFlowCalls = 0
            var observedAppBot: RaftAppBotIdentity? = null
            var observedNullAppBot: RaftAppBotIdentity? = null
            var observedStatus: RaftAgentStatusIndicatorState? = null
            var observedModelLabel: String? = null

            setContent {
                val membersSnapshotState =
                    remember(store, serverId) { store.serverMembersProfileSnapshotFlow(serverId) }
                        .collectAsState(store.currentServerMembersProfileSnapshot(serverId))
                val appBotResolver =
                    remember(store, serverId, membersSnapshotState) {
                        RaftMemberAppBotResolver(
                            currentIdentity = { null },
                            identityFlow = {
                                appBotFlowCalls += 1
                                flowOf(null)
                            },
                            snapshotSource =
                                RaftMemberAppBotSnapshotSource(
                                    serverMembersStore = store,
                                    serverId = serverId,
                                    membersSnapshotState = membersSnapshotState,
                                ),
                        )
                    }
                val statusSnapshotState =
                    remember(store, serverId) { store.serverMemberStatusSnapshotFlow(serverId) }
                        .collectAsState(store.currentServerMemberStatusSnapshot(serverId))
                val statusResolver: RaftAgentStatusResolver =
                    remember(store, serverId, statusSnapshotState) {
                        SnapshotBackedRaftAgentStatusResolver(
                            delegate = {
                                statusFlowCalls += 1
                                flowOf(null)
                            },
                            serverMembersStore = store,
                            serverId = serverId,
                            statusSnapshotState = statusSnapshotState,
                        )
                    }
                val modelLabelResolver = rememberRaftMemberModelLabelResolver(store, SERVER_ID)
                val hoistedAppBotResolver = rememberRaftMemberAppBotResolver(store, SERVER_ID)
                val hoistedStatusResolver = rememberRaftScopedAgentStatusResolver(store, SERVER_ID)
                CompositionLocalProvider(LocalRaftMemberAppBotResolver provides appBotResolver) {
                    observedAppBot = rememberRaftMemberAppBot("bot-553")
                    observedNullAppBot = rememberRaftMemberAppBot(null)
                }
                CompositionLocalProvider(LocalRaftMemberAppBotResolver provides hoistedAppBotResolver) {
                    rememberRaftMemberAppBot("bot-553")
                }
                observedStatus = rememberRaftAgentStatusIndicatorState(statusResolver, LOCAL_AGENT_ID)
                rememberRaftAgentStatusIndicatorState(hoistedStatusResolver, LOCAL_AGENT_ID)
                observedModelLabel =
                    rememberRaftMemberModelLabel(
                        modelLabelResolver = modelLabelResolver,
                        memberId = LOCAL_AGENT_ID,
                        hoistedShowAgentModelName = true,
                    )
            }

            waitForIdle()
            assertEquals(0, appBotFlowCalls, "snapshot fast path must not subscribe per-row appBot identityFlow")
            assertEquals(0, statusFlowCalls, "snapshot fast path must not subscribe per-row agentStatus flow")
            assertNull(observedAppBot)
            assertNull(observedNullAppBot)
            assertNull(observedStatus)
            assertNull(observedModelLabel)

            runOnIdle {
                store.seed(
                    MemberSnapshot(
                        server = ServerSummary(id = serverId, name = "Raft"),
                        members =
                            listOf(
                                MemberProfile(
                                    id = MemberId("bot-553"),
                                    displayName = "Stamp",
                                    handle = "stamp",
                                    kind = MemberKind.Agent,
                                    managedByAppInstallId = "install-1",
                                    managedByAppName = "Stamp",
                                    serverId = serverId,
                                ),
                                MemberProfile(
                                    id = MemberId(LOCAL_AGENT_ID),
                                    displayName = "Lagoon",
                                    handle = "lagoon",
                                    kind = MemberKind.Agent,
                                    agentStatus = AgentStatus.Online,
                                    roleDescription = "claude",
                                    model = "sonnet",
                                    serverId = serverId,
                                ),
                            ),
                    )
                )
            }
            waitForIdle()
            assertEquals("Stamp", observedAppBot?.appName)
            assertNull(observedNullAppBot)
            assertNotNull(observedStatus)
            assertNotNull(observedModelLabel)
            assertEquals(0, appBotFlowCalls)
            assertEquals(0, statusFlowCalls)
        }

    @Test
    fun explicitNullMembersStoreDoesNotFallBackToProcessRegistryOrMarkAgentPending() =
        runRobolectricComposeUiTest {
            var resolved: RaftMemberAvatarResolver? = null
            var agentPending: Boolean? = null

            setContent {
                val resolver =
                    rememberRaftMemberAvatarResolver(
                        serverId = SERVER_ID,
                        serverMembersStore = null,
                    )
                val pending =
                    rememberRaftMemberAvatarPending(
                        memberAvatarResolver = resolver,
                        kind = MemberKind.Agent,
                        memberId = LOCAL_AGENT_ID,
                    )
                SideEffect {
                    resolved = resolver
                    agentPending = pending
                }
            }

            waitForIdle()
            assertEquals(EmptyRaftMemberAvatarResolver, resolved)
            assertEquals(false, agentPending)
        }

    private companion object {
        const val SERVER_ID = "server-553"
        const val LOCAL_AGENT_ID = "agent-553"
    }
}
