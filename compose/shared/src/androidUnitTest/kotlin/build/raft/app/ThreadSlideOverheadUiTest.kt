package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import build.raft.app.agents.LocalAgentVoiceCallHostMounted
import build.raft.app.agents.StandaloneAgentVoiceCallOverlay
import build.raft.app.agents.rememberThreadDmAgentVoiceCallActionForPayload
import build.raft.app.data.AgentCodexRealtimeApi
import build.raft.app.data.AgentCodexRealtimeStartOutcome
import build.raft.app.data.AgentVoiceCallEventSource
import build.raft.app.data.AgentVoiceCallee
import build.raft.app.data.CodexRealtimeIceServer
import build.raft.app.data.CodexRealtimeTransport
import build.raft.app.data.CodexRealtimeTransportConfig
import build.raft.app.data.CodexRealtimeTransportListener
import build.raft.app.data.CodexRealtimeTransportSession
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.SharedAgentVoiceCallStore
import build.raft.app.data.SharedComputersServerSlice
import build.raft.app.data.SharedComputersState
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersState
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.nav.LocalRaftStackPageInMotion
import build.raft.app.thread.LocalThreadSyncCorePrefetchGate
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.ThreadListViewport
import build.raft.app.thread.ThreadSyncCorePrefetchGate
import build.raft.app.thread.ThreadSyncCorePrefetchRefreshEffect
import build.raft.app.thread.ThreadSyncCorePrefetchViewportAction
import build.raft.app.thread.ThreadSyncCorePrefetchViewportEffect
import build.raft.app.thread.ThreadSyncCorePrefetchViewportMemory
import build.raft.app.thread.decodeThreadSyncCorePrefetchViewport
import build.raft.app.thread.firstMessageListItemIndex
import build.raft.app.thread.toThreadTimelineSlice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #proj-mobile:#637: verifies the three thread-open hot-path guards:
 * 1. Voice-call header entry never subscribes to members, computers, avatar or feature-flag stores
 *    for non-Agent-DM surfaces, and isolates Agent-DM subscriptions inside its own child scope.
 * 2. StandaloneAgentVoiceCallOverlay does not subscribe/mount while idle during a push slide, stays
 *    unmounted while idle after settle, and mounts immediately when a call is active.
 * 3. ThreadSyncCorePrefetchViewportEffect does not run while the page is in motion or the flag is
 *    off, and reports visible message IDs once settled with the flag enabled.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class ThreadSlideOverheadUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val serverId = "srv-1"
    private val agentId = "agent-codex"
    private val machineId = "machine-1"

    private fun eligibleMembersState(displayName: String = "Codex Agent"): SharedServerMembersState =
        SharedServerMembersState(
            entriesByServerId =
                mapOf(
                    serverId to
                        SharedServerMembersEntry(
                            serverId = serverId,
                            members =
                                listOf(
                                    MemberProfile(
                                        id = MemberId(agentId),
                                        displayName = displayName,
                                        handle = "codex",
                                        kind = MemberKind.Agent,
                                        roleDescription = "codex",
                                        agentLifecycleStatus = "active",
                                        permissionBadges = listOf("computer-id:$machineId"),
                                    ),
                                ),
                        ),
                ),
        )

    private fun eligibleComputersState(codexRealtimeVoice: Boolean = true): SharedComputersState =
        SharedComputersState(
            serverSlices =
                mapOf(
                    serverId to
                        SharedComputersServerSlice(
                            machines =
                                listOf(
                                    ComputerSummary(
                                        id = machineId,
                                        name = "box-1",
                                        status = ComputerStatus.Online,
                                        statusVersion = 1L,
                                        apiKeyPrefix = null,
                                        runtimes = emptyList(),
                                        daemonVersion = null,
                                        computerVersion = null,
                                        isComputer = true,
                                        hostname = null,
                                        os = null,
                                        description = null,
                                        lastHeartbeat = null,
                                        createdAt = null,
                                        codexRealtimeVoice = codexRealtimeVoice,
                                    ),
                                ),
                        ),
                ),
        )

    private fun nonAgentDmPayloads(): List<Pair<String, RaftThreadScreenPayload>> =
        listOf(
            "channel" to
                RaftThreadScreenPayload(
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    sourceThreadId = "ch-1",
                    streamChannelId = "ch-1",
                    title = "#general",
                ),
            "human_dm" to
                RaftThreadScreenPayload(
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-human",
                    streamChannelId = "dm-human",
                    title = "Artin",
                    dmPeerIdentity = MemberDetailIdentity(MemberId("u-human"), MemberKind.Human, ServerId(serverId)),
                ),
            "reply_thread" to
                RaftThreadScreenPayload(
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    sourceThreadId = "reply-1",
                    streamChannelId = "reply-1",
                    title = "Reply",
                ),
            "task_conversation" to
                RaftThreadScreenPayload(
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = "task",
                    sourceThreadId = "task-1",
                    streamChannelId = "task-1",
                    title = "Task #1",
                ),
        )

    @Test
    fun nonAgentDmSurfacesNeverSubscribeToVoiceCallStores() =
        runRobolectricComposeUiTest {
            val membersFlow = MutableStateFlow(eligibleMembersState())
            val computersFlow = MutableStateFlow(eligibleComputersState())
            var computersProviderCalls = 0
            var avatarFlowCalls = 0
            var featureFlagChecks = 0
            val avatarResolver =
                RaftMemberAvatarResolver(
                    currentAvatar = { null },
                    avatarFlow = {
                        avatarFlowCalls += 1
                        flowOf(null)
                    },
                )
            val payloads = nonAgentDmPayloads()
            var payloadIndex by mutableStateOf(0)
            var recompositions = 0
            var resolvedAction: (() -> Unit)? = { error("not updated") }

            setContent {
                val payload = payloads[payloadIndex].second
                SideEffect { recompositions += 1 }
                resolvedAction =
                    rememberThreadDmAgentVoiceCallActionForPayload(
                        payload = payload,
                        serverId = serverId,
                        serverRole = "owner",
                        viewerUserId = "u-1",
                        membersStateFlow = membersFlow,
                        computersStateFlow = {
                            computersProviderCalls += 1
                            computersFlow
                        },
                        memberAvatarResolver = avatarResolver,
                        featureEnabled = {
                            featureFlagChecks += 1
                            true
                        },
                        transportSupported = true,
                        startCallFactory = { _, _, _, _ -> {} },
                    )
            }

            payloads.forEachIndexed { index, (label, _) ->
                payloadIndex = index
                waitForIdle()
                val recompsBeforeMutation = recompositions
                assertNull(resolvedAction, "$label must not resolve a voice call action")
                assertEquals(0, membersFlow.subscriptionCount.value, "$label must not subscribe to members store")
                assertEquals(0, computersFlow.subscriptionCount.value, "$label must not subscribe to computers store")
                assertEquals(0, computersProviderCalls, "$label must not touch computersStore")
                assertEquals(0, avatarFlowCalls, "$label must not query avatar flow")
                assertEquals(0, featureFlagChecks, "$label must not read voice feature flag")

                membersFlow.value = eligibleMembersState("Renamed-$index")
                computersFlow.value = eligibleComputersState(codexRealtimeVoice = index % 2 == 0)
                waitForIdle()
                assertEquals(
                    recompsBeforeMutation,
                    recompositions,
                    "$label must not recompose when members or computers emit",
                )
            }
        }

    @Composable
    private fun IsolatedVoiceCallHeaderSlot(
        payload: RaftThreadScreenPayload,
        membersStateFlow: StateFlow<SharedServerMembersState>,
        computersStateFlow: StateFlow<SharedComputersState>,
        memberAvatarResolver: RaftMemberAvatarResolver,
        onComposed: () -> Unit,
        onResolved: ((() -> Unit)?) -> Unit,
        onStarted: () -> Unit,
    ) {
        SideEffect(onComposed)
        val action =
            rememberThreadDmAgentVoiceCallActionForPayload(
                payload = payload,
                serverId = serverId,
                serverRole = "owner",
                viewerUserId = "u-1",
                membersStateFlow = membersStateFlow,
                computersStateFlow = { computersStateFlow },
                memberAvatarResolver = memberAvatarResolver,
                featureEnabled = { true },
                transportSupported = true,
                startCallFactory = { _, _, _, _ -> onStarted },
            )
        SideEffect { onResolved(action) }
    }

    @Test
    fun agentDmSubscribesInsideIsolatedChildWithoutRecomposingParent() =
        runRobolectricComposeUiTest {
            val membersFlow = MutableStateFlow(eligibleMembersState())
            val computersFlow = MutableStateFlow(eligibleComputersState(codexRealtimeVoice = true))
            val avatarResolver = RaftMemberAvatarResolver(currentAvatar = { null }, avatarFlow = { flowOf(null) })
            val agentDmPayload =
                RaftThreadScreenPayload(
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-agent",
                    streamChannelId = "dm-agent",
                    title = "@codex",
                    dmPeerIdentity = MemberDetailIdentity(MemberId(agentId), MemberKind.Agent, ServerId(serverId)),
                )
            var parentRecompositions = 0
            var headerRecompositions = 0
            var resolvedAction: (() -> Unit)? = null
            var startedCount = 0

            setContent {
                SideEffect { parentRecompositions += 1 }
                IsolatedVoiceCallHeaderSlot(
                    payload = agentDmPayload,
                    membersStateFlow = membersFlow,
                    computersStateFlow = computersFlow,
                    memberAvatarResolver = avatarResolver,
                    onComposed = { headerRecompositions += 1 },
                    onResolved = { resolvedAction = it },
                    onStarted = { startedCount += 1 },
                )
            }
            waitForIdle()

            assertEquals(1, membersFlow.subscriptionCount.value)
            assertEquals(1, computersFlow.subscriptionCount.value)
            assertNotNull(resolvedAction, "eligible 1:1 agent DM must expose Call action")
            resolvedAction!!.invoke()
            assertEquals(1, startedCount)

            val parentBefore = parentRecompositions
            val headerBefore = headerRecompositions
            computersFlow.value = eligibleComputersState(codexRealtimeVoice = false)
            waitForIdle()

            assertNull(resolvedAction, "Call action hides when computer disables codexRealtimeVoice")
            assertTrue(headerRecompositions > headerBefore, "isolated header slot reacts to computers update")
            assertEquals(parentBefore, parentRecompositions, "enclosing thread parent must not recompose")
        }

    private fun testVoiceCallStore(scope: CoroutineScope): SharedAgentVoiceCallStore {
        val fakeApi =
            object : AgentCodexRealtimeApi {
                override suspend fun start(serverId: String, agentId: String, offerSdp: String): AgentCodexRealtimeStartOutcome =
                    CompletableDeferred<AgentCodexRealtimeStartOutcome>().await()

                override suspend fun stop(serverId: String, agentId: String, callId: String): Boolean = true
            }
        val fakeTransport =
            object : CodexRealtimeTransport {
                override val isSupported: Boolean = true

                override fun open(
                    config: CodexRealtimeTransportConfig,
                    listener: CodexRealtimeTransportListener,
                ): CodexRealtimeTransportSession =
                    object : CodexRealtimeTransportSession {
                        override fun createOffer(iceServers: List<CodexRealtimeIceServer>, iceGatherTimeoutMs: Long) = Unit

                        override fun applyAnswer(sdp: String) = Unit

                        override fun setMuted(muted: Boolean) = Unit

                        override fun setSpeakerOn(on: Boolean) = Unit

                        override fun close() = Unit
                    }
            }
        return SharedAgentVoiceCallStore(
            api = fakeApi,
            scope = scope,
            transportProvider = { fakeTransport },
        )
    }

    private val noopVoiceEvents =
        object : AgentVoiceCallEventSource {
            override fun subscribe(sink: (RealtimeEvent) -> Unit): () -> Unit = {}
        }

    @Test
    fun standaloneOverlaySkipsMountWhileIdleDuringAndAfterMotionUntilCallStarts() =
        runRobolectricComposeUiTest {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val store = testVoiceCallStore(scope)
                var inMotion by mutableStateOf(true)
                var hostMounted by mutableStateOf(false)
                var overlayMounted = false

                setContent {
                    CompositionLocalProvider(
                        LocalRaftStackPageInMotion provides inMotion,
                        LocalAgentVoiceCallHostMounted provides hostMounted,
                    ) {
                        StandaloneAgentVoiceCallOverlay(
                            store = store,
                            overlayContent = {
                                DisposableEffect(Unit) {
                                    overlayMounted = true
                                    onDispose { overlayMounted = false }
                                }
                            },
                        )
                    }
                }
                waitForIdle()
                assertFalse(overlayMounted, "idle overlay must not mount during push slide")

                inMotion = false
                waitForIdle()
                assertFalse(overlayMounted, "idle overlay stays unmounted after settle until a call exists")

                store.startCall(AgentVoiceCallee(id = agentId, name = "Codex"), serverId, noopVoiceEvents)
                waitForIdle()
                assertTrue(overlayMounted, "overlay mounts immediately when a call starts")

                // Closing the call even as motion restarts must keep the host mounted for cleanup.
                store.hangUp()
                store.close()
                inMotion = true
                waitForIdle()
                assertNull(store.call.value)
                assertTrue(overlayMounted, "overlay stays mounted through close cleanup even during motion")

                hostMounted = true
                waitForIdle()
                assertFalse(overlayMounted, "host-mounted ancestor disposes standalone overlay")
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun standaloneOverlayMountsImmediatelyDuringMotionWhenCallIsAlreadyActive() =
        runRobolectricComposeUiTest {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val store = testVoiceCallStore(scope)
                store.startCall(AgentVoiceCallee(id = agentId, name = "Codex"), serverId, noopVoiceEvents)
                assertNotNull(store.call.value)
                var overlayMounted = false

                setContent {
                    CompositionLocalProvider(LocalRaftStackPageInMotion provides true) {
                        StandaloneAgentVoiceCallOverlay(
                            store = store,
                            overlayContent = {
                                DisposableEffect(Unit) {
                                    overlayMounted = true
                                    onDispose { overlayMounted = false }
                                }
                            },
                        )
                    }
                }
                waitForIdle()
                assertTrue(overlayMounted, "active call card must remain visible during push slide")
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun syncCorePrefetchWaitsForFlagAndMotionSettleBeforeReportingViewport() =
        runRobolectricComposeUiTest {
            val flagRevision = MutableStateFlow(0L)
            var flagEnabled = false
            var inMotion by mutableStateOf(true)
            val reportedViewports = mutableListOf<List<String>>()
            val messages =
                listOf(
                    RaftThreadMessageItem(id = "m1", authorId = "u1", authorName = "A", threadChannelId = "t1", replyCount = 2),
                    RaftThreadMessageItem(id = "m2", authorId = "u1", authorName = "A", threadChannelId = "t2", replyCount = 1),
                )
            val slice =
                RaftThreadScreenPayload(
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    messages = messages,
                ).toThreadTimelineSlice()
            val gate =
                ThreadSyncCorePrefetchGate(
                    flagRevision = flagRevision,
                    isEnabled = { flagEnabled },
                )

            setContent {
                val rawListState = rememberLazyListState()
                val viewport = remember(rawListState) { ThreadListViewport(raw = rawListState, reverse = false) }
                CompositionLocalProvider(
                    LocalRaftStackPageInMotion provides inMotion,
                    LocalThreadSyncCorePrefetchGate provides gate,
                ) {
                    LazyColumn(state = rawListState, modifier = Modifier.fillMaxSize()) {
                        repeat(slice.firstMessageListItemIndex()) { headerIndex ->
                            item(key = "header-$headerIndex") { Box(Modifier.height(10.dp)) }
                        }
                        items(messages, key = { it.id }) {
                            Box(Modifier.height(40.dp))
                        }
                    }
                    ThreadSyncCorePrefetchViewportEffect(
                        threadInstanceKey = "thread-prefetch-test",
                        renderPayload = slice,
                        listState = viewport,
                        onThreadEvent =
                            ThreadEventHandler { action, itemId, _, _, _, _ ->
                                if (action == ThreadSyncCorePrefetchViewportAction) {
                                    reportedViewports += decodeThreadSyncCorePrefetchViewport(itemId)
                                }
                            },
                    )
                }
            }

            // 1. Flag off + inMotion = true -> nothing reported.
            waitForIdle()
            assertEquals(emptyList(), reportedViewports, "flag off during motion must report nothing")

            // 2. Flag on + still inMotion = true -> still nothing reported during slide.
            flagEnabled = true
            flagRevision.value = 1L
            waitForIdle()
            assertEquals(emptyList(), reportedViewports, "flag on during motion must not report viewport mid-slide")

            // 3. Motion settles -> visible message IDs reported immediately.
            inMotion = false
            waitForIdle()
            assertEquals(listOf(listOf("m1", "m2")), reportedViewports, "settled page with flag on must report viewport")
        }

    @Test
    fun syncCorePrefetchStaysSilentWhenSettledWithFlagOffThenReportsWhenFlagTurnsOn() =
        runRobolectricComposeUiTest {
            val flagRevision = MutableStateFlow(0L)
            var flagEnabled = false
            val reportedViewports = mutableListOf<List<String>>()
            val messages =
                listOf(
                    RaftThreadMessageItem(id = "m10", authorId = "u1", authorName = "A", threadChannelId = "t10", replyCount = 3),
                )
            val slice =
                RaftThreadScreenPayload(
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    messages = messages,
                ).toThreadTimelineSlice()
            val gate =
                ThreadSyncCorePrefetchGate(
                    flagRevision = flagRevision,
                    isEnabled = { flagEnabled },
                )

            setContent {
                val rawListState = rememberLazyListState()
                val viewport = remember(rawListState) { ThreadListViewport(raw = rawListState, reverse = false) }
                CompositionLocalProvider(
                    LocalRaftStackPageInMotion provides false,
                    LocalThreadSyncCorePrefetchGate provides gate,
                ) {
                    LazyColumn(state = rawListState, modifier = Modifier.fillMaxSize()) {
                        repeat(slice.firstMessageListItemIndex()) { headerIndex ->
                            item(key = "header-$headerIndex") { Box(Modifier.height(10.dp)) }
                        }
                        items(messages, key = { it.id }) {
                            Box(Modifier.height(40.dp))
                        }
                    }
                    ThreadSyncCorePrefetchViewportEffect(
                        threadInstanceKey = "thread-prefetch-flag-toggle",
                        renderPayload = slice,
                        listState = viewport,
                        onThreadEvent =
                            ThreadEventHandler { action, itemId, _, _, _, _ ->
                                if (action == ThreadSyncCorePrefetchViewportAction) {
                                    reportedViewports += decodeThreadSyncCorePrefetchViewport(itemId)
                                }
                            },
                    )
                }
            }

            waitForIdle()
            assertEquals(emptyList(), reportedViewports, "settled page with flag off must not report viewport")

            flagEnabled = true
            flagRevision.value = 1L
            waitForIdle()
            assertEquals(listOf(listOf("m10")), reportedViewports, "turning flag on while settled must report without scrolling")
        }

    @Test
    fun syncCorePrefetchRefreshEffectRespectsMotionAndFlagThenRefreshesOnLinkedTasksChange() =
        runRobolectricComposeUiTest {
            val flagRevision = MutableStateFlow(0L)
            var flagEnabled = false
            var inMotion by mutableStateOf(true)
            var linkedTasks by mutableStateOf(ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()))
            val memory = ThreadSyncCorePrefetchViewportMemory().apply { visibleMessageIds = listOf("m1", "m2") }
            val refreshes = mutableListOf<List<String>>()

            setContent {
                CompositionLocalProvider(LocalRaftStackPageInMotion provides inMotion) {
                    ThreadSyncCorePrefetchRefreshEffect(
                        flagRevision = flagRevision,
                        linkedTasks = linkedTasks,
                        memory = memory,
                        serverId = serverId,
                        enabled = { flagEnabled },
                        onReportViewport = { ids -> refreshes += ids },
                    )
                }
            }

            // 1. Flag off + inMotion -> no refresh on linkedTasks update.
            waitForIdle()
            val taskA =
                TaskSummary(
                    id = TaskId("t1"),
                    title = "Task 1",
                    status = TaskStatus.InProgress,
                    updatedAtLabel = "now",
                    conversationChannelId = ChannelId("task-conv-1"),
                )
            linkedTasks = ThreadLinkedTasksProjection(authoritative = true, lookup = mapOf("m1" to taskA))
            waitForIdle()
            assertEquals(emptyList(), refreshes, "must not refresh when flag off and in motion")

            // 2. Flag on + still inMotion -> still no refresh.
            flagEnabled = true
            flagRevision.value = 1L
            waitForIdle()
            assertEquals(emptyList(), refreshes, "must not refresh while page is in motion")

            // 3. Motion settles with flag on -> subsequent linkedTasks update triggers refresh.
            inMotion = false
            waitForIdle()
            assertEquals(emptyList(), refreshes, "initial settled composition drops baseline emission")

            val taskB = taskA.copy(id = TaskId("t2"), conversationChannelId = ChannelId("task-conv-2"))
            linkedTasks = ThreadLinkedTasksProjection(authoritative = true, lookup = mapOf("m1" to taskA, "m2" to taskB))
            waitForIdle()
            assertEquals(listOf(listOf("m1", "m2")), refreshes, "settled page with flag on refreshes on linkedTasks update")
        }
}
