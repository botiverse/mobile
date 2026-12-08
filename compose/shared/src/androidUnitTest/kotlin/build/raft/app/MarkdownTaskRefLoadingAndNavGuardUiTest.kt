package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftTasksApi
import build.raft.app.data.SharedReferenceResolver
import build.raft.app.data.SharedTasksDataSource
import build.raft.app.data.SharedTasksDataStore
import build.raft.app.data.SharedTasksScope
import build.raft.app.data.clearRaftHostVisibilityForTests
import build.raft.app.data.isRaftHostVisible
import build.raft.app.data.updateRaftHostVisibility
import build.raft.app.markdown.LocalRaftMarkdownTaskRefStatuses
import build.raft.app.markdown.LocalRaftMarkdownTaskStatuses
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.markdown.RaftMarkdownInlineTokenRegistry
import build.raft.app.markdown.ThreadMarkdownTag
import build.raft.app.markdown.ThreadMarkdownTagKind
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.data.TaskSnapshot
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.thread.MarkdownTaskNumberOpenRequestGate
import build.raft.app.thread.MarkdownTaskNumberOpenResult
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadMarkdownRefCancelReason
import build.raft.app.thread.ThreadMarkdownRefOpenStore
import build.raft.app.thread.openMarkdownTaskNumberPayload
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.theme.LocalRaftStrings
import com.tencent.kuiklybase.markdown.model.MarkdownParserContent
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Hands f69f1a4f:
 * 1. Tapping a qualified task ref (`#wg-live:#71`) inside an ordered-list bold item must show the
 *    busy inline spinner ONLY on that occurrence while `POST /tasks/:id/conversation` is in flight,
 *    and clear it immediately when the open finishes or is cancelled.
 * 2. Until loading completes and the user is still on the foreground interactive route, pausing to
 *    a photo picker, starting an attachment pick, or interacting with the composer must cancel the
 *    in-flight open so the late 200 response never mutates or hijacks navigation.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h800dp")
class MarkdownTaskRefLoadingAndNavGuardUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @AfterTest
    fun tearDown() {
        clearRaftHostVisibilityForTests()
    }

    @Test
    fun orderedListBoldTaskChipShowsInlineSpinnerDuringJointConversationResolveAndClearsOnCancel() =
        runRobolectricComposeUiTest {
            val body =
                "2. **语音听写「方案 A」对齐（#wg-live:#71）**：按你拍板的方案 A 完成了移动端实现，同步到 #wg-live:#71 。"
            val scopeKey = "dm-f69f1a4f-msg"
            val isTaskTag: (ThreadMarkdownTag) -> Boolean = { it.kind == ThreadMarkdownTagKind.Task }
            val plannedTaskTokens =
                RaftMarkdownInlineTokenRegistry.plan(
                    content = MarkdownParserContent.from(body).parserContent,
                    isTagValid = isTaskTag,
                    inlineContentScope = scopeKey,
                ).tagTokens().filter { it.tag?.kind == ThreadMarkdownTagKind.Task }
            assertEquals(2, plannedTaskTokens.size)
            val tappedActionId = plannedTaskTokens.first().id

            val resolver = SharedReferenceResolver()
            val conversationGate = CompletableDeferred<HomeNetworkResponse>()
            val tasksDataStore = seededJointTaskStore()
            val tasksDataSource = SharedTasksDataSource(SuspendingTaskConversationApi { conversationGate.await() })
            var loadingDescription = "Loading"
            lateinit var store: ThreadMarkdownRefOpenStore
            lateinit var composeScope: CoroutineScope

            setContent {
                composeScope = rememberCoroutineScope()
                store =
                    remember(resolver) {
                        ThreadMarkdownRefOpenStore(composeScope, fetches = resolver.inFlight, settleMillis = 600L)
                    }
                val pending by store.state.collectAsState()
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftSpinnerStillStep provides 0,
                    LocalRaftMarkdownTaskStatuses provides emptyMap(),
                    LocalRaftMarkdownTaskRefStatuses provides mapOf("#wg-live:#71" to TaskStatus.InProgress),
                ) {
                    RaftDesignSystemTheme {
                        loadingDescription = LocalRaftStrings.current.loading
                        Column(Modifier.fillMaxSize().background(RaftColor.Canvas).padding(16.dp)) {
                            RaftMarkdownBody(
                                body = body,
                                modifier = Modifier.width(360.dp),
                                isTagValid = isTaskTag,
                                inlineContentScope = scopeKey,
                                activeTagKey = pending.busyActionId,
                            )
                        }
                    }
                }
            }

            waitForIdle()
            assertEquals(0, onAllNodesWithContentDescription(loadingDescription, useUnmergedTree = true).fetchSemanticsNodes().size)

            // Begin the joint-channel task open: resolveSharedTaskReference hits LoadedChannel,
            // then POST /tasks/:id/conversation suspends inside referenceResolver.fetchPhase(actionId).
            val openedPayloads = mutableListOf<RaftThreadScreenPayload>()
            val token = assertNotNull(store.begin(tappedActionId))
            val startEpoch = token.epoch
            val resolveJob =
                composeScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        val resolved =
                            openMarkdownTaskNumberPayload(
                                serverId = ServerId("server-1"),
                                taskNumber = 71,
                                currentPayload = dmPayload(),
                                currentTaskChannelId = ChannelId("wg-live-channel"),
                                tasksDataSource = tasksDataSource,
                                tasksDataStore = tasksDataStore,
                                referenceResolver = resolver,
                                actionId = tappedActionId,
                            )
                        if (store.canDispatchNavigation(token = token, startEpoch = startEpoch, hostVisibleNow = true) &&
                            resolved is MarkdownTaskNumberOpenResult.Found
                        ) {
                            openedPayloads += resolved.payload
                        }
                    } finally {
                        store.finish(token)
                    }
                }
            store.attachJob(token, resolveJob)

            waitForIdle()
            assertEquals(tappedActionId, store.state.value.busyActionId)
            assertEquals(
                1,
                onAllNodesWithContentDescription(loadingDescription, useUnmergedTree = true).fetchSemanticsNodes().size,
                "exactly the tapped #wg-live:#71 occurrence must render the inline loading spinner",
            )
            // Repeat tap on the second occurrence is dropped while loading.
            assertNull(store.begin(plannedTaskTokens.last().id))

            // Host pauses (photo picker opens) while POST /tasks/:id/conversation is still in flight.
            assertTrue(store.updateRouteInteractive(routeActive = true, hostForeground = false))
            waitForIdle()
            assertNull(store.state.value.busyActionId)
            assertTrue(resolver.inFlight.value.isEmpty())
            assertEquals(
                0,
                onAllNodesWithContentDescription(loadingDescription, useUnmergedTree = true).fetchSemanticsNodes().size,
                "cancelling on host pause must remove the inline loading spinner immediately",
            )

            // Late 200 response after returning to foreground must NEVER push the destination.
            store.updateRouteInteractive(routeActive = true, hostForeground = true)
            conversationGate.complete(
                HomeNetworkResponse(code = 200, bodyText = """{"conversationChannelId":"dd879521-task-conv","canonicalConversationChannelId":"dd879521-task-conv","created":false}""")
            )
            waitForIdle()
            assertTrue(openedPayloads.isEmpty(), "late response after host pause must never navigate")
            store.dispose()
        }

    @Test
    fun backgroundPausePickerAndComposerCancelJointTaskOpenWhileUninterruptedForegroundNavigates() =
        runRobolectricComposeUiTest {
            val shellId = "android-test-shell-f69f1a4f"
            updateRaftHostVisibility(shellId, true)
            val tasksDataStore = seededJointTaskStore()
            lateinit var composeScope: CoroutineScope

            setContent {
                composeScope = rememberCoroutineScope()
            }
            waitForIdle()

            // Verify every interruption reason blocks navigation even when the network call later returns 200.
            listOf("host_pause", "attachment_picker", "composer_interaction").forEach { scenario ->
                val resolver = SharedReferenceResolver()
                val store = ThreadMarkdownRefOpenStore(composeScope, fetches = resolver.inFlight, settleMillis = 600L)
                val gate = MarkdownTaskNumberOpenRequestGate()
                val responseGate = CompletableDeferred<HomeNetworkResponse>()
                val tasksDataSource = SharedTasksDataSource(SuspendingTaskConversationApi { responseGate.await() })
                val navigated = mutableListOf<RaftThreadScreenPayload>()

                val actionId = "msg:$scenario:#71"
                val token = assertNotNull(store.begin(actionId))
                val startEpoch = token.epoch
                val generation = gate.nextRequest()
                val job =
                    composeScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            val resolved =
                                openMarkdownTaskNumberPayload(
                                    serverId = ServerId("server-1"),
                                    taskNumber = 71,
                                    currentPayload = dmPayload(),
                                    currentTaskChannelId = ChannelId("wg-live-channel"),
                                    tasksDataSource = tasksDataSource,
                                    tasksDataStore = tasksDataStore,
                                    referenceResolver = resolver,
                                    actionId = actionId,
                                )
                            if (!store.canDispatchNavigation(
                                    token = token,
                                    startEpoch = startEpoch,
                                    hostVisibleNow = isRaftHostVisible(shellId),
                                )
                            ) {
                                return@launch
                            }
                            val accepted = gate.accept(generation, resolved)
                            if (accepted is MarkdownTaskNumberOpenResult.Found) {
                                navigated += accepted.payload
                            }
                        } finally {
                            store.finish(token)
                        }
                    }
                store.attachJob(token, job)
                waitForIdle()
                assertEquals(actionId, store.state.value.busyActionId, "scenario=$scenario must enter busy state")

                when (scenario) {
                    "host_pause" -> {
                        updateRaftHostVisibility(shellId, false)
                        assertTrue(store.updateRouteInteractive(routeActive = true, hostForeground = false))
                        gate.nextRequest()
                    }
                    "attachment_picker" -> {
                        assertTrue(store.setAttachmentPickerActive(true))
                        gate.nextRequest()
                    }
                    "composer_interaction" -> {
                        assertTrue(store.cancel(ThreadMarkdownRefCancelReason.ComposerInteraction))
                        gate.nextRequest()
                    }
                }
                waitForIdle()
                assertTrue(job.isCancelled, "scenario=$scenario must cancel in-flight job")
                assertNull(store.state.value.busyActionId, "scenario=$scenario must clear busy state")
                assertTrue(resolver.inFlight.value.isEmpty(), "scenario=$scenario must exit fetchPhase")

                // Return to foreground/interactive and deliver the delayed 200 response.
                updateRaftHostVisibility(shellId, true)
                store.updateRouteInteractive(routeActive = true, hostForeground = true)
                store.setAttachmentPickerActive(false)
                responseGate.complete(
                    HomeNetworkResponse(code = 200, bodyText = """{"conversationChannelId":"dd879521-task-conv","canonicalConversationChannelId":"dd879521-task-conv","created":false}""")
                )
                waitForIdle()
                assertTrue(navigated.isEmpty(), "scenario=$scenario must never mutate/push navigation")
                assertFalse(store.canDispatchNavigation(token = token, startEpoch = startEpoch, hostVisibleNow = true))
                store.dispose()
            }

            // Control case: uninterrupted foreground interactive route completes and opens #wg-live:#71.
            val resolver = SharedReferenceResolver()
            val store = ThreadMarkdownRefOpenStore(composeScope, fetches = resolver.inFlight, settleMillis = 600L)
            val gate = MarkdownTaskNumberOpenRequestGate()
            val responseGate = CompletableDeferred<HomeNetworkResponse>()
            val tasksDataSource = SharedTasksDataSource(SuspendingTaskConversationApi { responseGate.await() })
            val navigated = mutableListOf<RaftThreadScreenPayload>()

            val token = assertNotNull(store.begin("msg:foreground:#71"))
            val startEpoch = token.epoch
            val generation = gate.nextRequest()
            val job =
                composeScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        val resolved =
                            openMarkdownTaskNumberPayload(
                                serverId = ServerId("server-1"),
                                taskNumber = 71,
                                currentPayload = dmPayload(),
                                currentTaskChannelId = ChannelId("wg-live-channel"),
                                tasksDataSource = tasksDataSource,
                                tasksDataStore = tasksDataStore,
                                referenceResolver = resolver,
                                actionId = "msg:foreground:#71",
                            )
                        if (store.canDispatchNavigation(
                                token = token,
                                startEpoch = startEpoch,
                                hostVisibleNow = isRaftHostVisible(shellId),
                            )
                        ) {
                            val accepted = gate.accept(generation, resolved)
                            if (accepted is MarkdownTaskNumberOpenResult.Found) {
                                navigated += accepted.payload
                            }
                        }
                    } finally {
                        store.finish(token)
                    }
                }
            store.attachJob(token, job)
            waitForIdle()
            assertEquals("msg:foreground:#71", store.state.value.busyActionId)

            responseGate.complete(
                HomeNetworkResponse(code = 200, bodyText = """{"conversationChannelId":"dd879521-task-conv","canonicalConversationChannelId":"dd879521-task-conv","created":false}""")
            )
            waitForIdle()
            assertEquals(1, navigated.size)
            assertEquals("dd879521-task-conv", navigated.single().streamChannelId)
            assertNull(store.state.value.busyActionId)
            store.dispose()
        }

    private fun dmPayload(): RaftThreadScreenPayload =
        RaftThreadScreenPayload(
            status = "content",
            surfaceKind = RaftThreadSurfaceKind.DirectMessage,
            channelKind = "dm",
            sourceThreadId = "dm-lagoon",
            streamChannelId = "dm-lagoon",
        )

    private fun seededJointTaskStore(): SharedTasksDataStore =
        SharedTasksDataStore().apply {
            publishSnapshot(
                serverId = "server-1",
                scope = SharedTasksScope.Channel(ChannelId("wg-live-channel")),
                snapshot =
                    TaskSnapshot(
                        tasks =
                            listOf(
                                TaskSummary(
                                    id = TaskId("745e1012-fed6-40e0-a75f-4f2ab1ddb935"),
                                    title = "语音听写「方案 A」对齐",
                                    status = TaskStatus.InProgress,
                                    taskNumber = 71,
                                    channelId = ChannelId("wg-live-channel"),
                                    messageId = MessageId("msg-task-71"),
                                    updatedAtLabel = "",
                                    channelType = "joint",
                                    conversationChannelId = ChannelId("remote-joint-conv-71"),
                                    conversationAnchored = true,
                                    isLegacy = false,
                                )
                            ),
                        summaryCounts = emptyMap(),
                    ),
            )
        }

    private class SuspendingTaskConversationApi(
        private val onOpenConversation: suspend () -> HomeNetworkResponse,
    ) : RaftTasksApi {
        override suspend fun openTaskConversation(serverId: ServerId, taskId: TaskId): HomeNetworkResponse =
            onOpenConversation()

        override suspend fun serverTasks(serverId: ServerId, priority: DataRequestPriority): HomeNetworkResponse =
            HomeNetworkResponse(code = 501, bodyText = null)

        override suspend fun taskByNumber(
            serverId: ServerId,
            channelId: ChannelId,
            taskNumber: Int,
            priority: DataRequestPriority,
        ): HomeNetworkResponse = HomeNetworkResponse(code = 404, bodyText = """{"error":"Task not found"}""")

        override suspend fun updateTaskStatus(taskId: TaskId, status: TaskStatus): HomeNetworkResponse =
            HomeNetworkResponse(code = 501, bodyText = null)
    }
}
