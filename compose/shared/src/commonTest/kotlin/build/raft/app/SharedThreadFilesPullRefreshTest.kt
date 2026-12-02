package build.raft.app

import build.raft.app.data.ChannelFileItem
import build.raft.app.data.ChannelFilesSnapshot
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.RaftConversationArtifactsApi
import build.raft.app.data.RaftFreshnessEvent
import build.raft.app.data.RaftFreshnessTrigger
import build.raft.app.data.ScreenError
import build.raft.app.data.authSessionFixture
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelId
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadFilesIntent
import build.raft.app.thread.SharedThreadFilesStore
import build.raft.app.thread.ThreadFilesArtifactsScope
import build.raft.app.thread.dispatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Pull-to-refresh of the channel / thread Files tab ([SharedThreadFilesIntent.PullRefresh]). */
class SharedThreadFilesPullRefreshTest {
    private val route = RaftThreadScreenPayload(instanceId = "files-route", sourceThreadId = "channel-1")

    @Test
    fun pullRefreshKeepsTheListWhileItRunsAndAfterAFailure() = runTest {
        // Each case: the reload's answer, then the rows, status and error left on screen.
        data class Case(
            val label: String,
            val answer: DataResult<ChannelFilesSnapshot>,
            val ids: List<String>,
            val status: String,
            val errorCode: String?,
        )
        val cases =
            listOf(
                Case("content", files("a-2", "a-1"), listOf("a-2", "a-1"), "content", null),
                Case("error", DataResult.Error(ScreenError("thread_files_network", retryable = true)), listOf("a-1"), "content", "thread_files_network"),
            )
        cases.forEach { case ->
            val repository = recorder(files("a-1"))
            val store = loadedStore(repository)
            val release = CompletableDeferred<Unit>()
            repository.releaseChannelFiles = release
            repository.channelFilesResults += case.answer

            store.dispatch(SharedThreadFilesIntent.PullRefresh)
            runCurrent()
            store.dispatch(SharedThreadFilesIntent.PullRefresh)
            runCurrent()
            assertEquals(true, store.state.value.refreshing, case.label)
            assertEquals("content", store.state.value.payload.status, "${case.label}: no loading state over the list")
            assertEquals(listOf("a-1"), ids(store), case.label)
            assertEquals(2, repository.channelFilesRequests.size, "${case.label}: single-flight")
            assertEquals(ChannelId("channel-1") to null, repository.channelFilesRequests.last(), "${case.label}: first page")

            release.complete(Unit)
            runCurrent()
            assertEquals(false, store.state.value.refreshing, case.label)
            assertEquals(case.ids, ids(store), case.label)
            assertEquals(case.status, store.state.value.payload.status, case.label)
            assertEquals(case.errorCode, store.state.value.payload.errorCode, case.label)
            store.clear()
        }
    }

    private fun TestScope.loadedStore(repository: ReplyThreadAccessConversationRepositoryRecorder): SharedThreadFilesStore {
        val store =
            SharedThreadFilesStore(
                dataSource =
                    testSharedThreadDataSource(
                        networkApi = ReplyThreadAccessNetworkApi,
                        sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = "u1")),
                        cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                        conversationRepository = repository,
                    ),
                scope = backgroundScope,
            )
        store.dispatch(SharedThreadFilesIntent.Start(route))
        store.dispatch(SharedThreadFilesIntent.Refresh("initial_tab"))
        runCurrent()
        assertEquals(listOf("a-1"), ids(store))
        return store
    }

    private fun recorder(first: DataResult<ChannelFilesSnapshot>) =
        ReplyThreadAccessConversationRepositoryRecorder(
            replyResult = DataResult.Error(ScreenError("unused", retryable = false))
        ).apply { channelFilesResults += first }

    private fun files(vararg ids: String): DataResult<ChannelFilesSnapshot> =
        DataResult.Content(
            ChannelFilesSnapshot(
                channelId = ChannelId("channel-1"),
                items =
                    ids.map { id ->
                        ChannelFileItem(
                            attachment = Attachment(id = AttachmentId(id), name = "$id.png", mimeType = "image/png", sizeLabel = "1 KB"),
                        )
                    },
            )
        )

    private fun ids(store: SharedThreadFilesStore) = store.state.value.payload.items.map { it.attachmentId }

    @Test
    fun freshnessCatchUpReloadsFilesAndArtifactsSilentlyAtBackgroundAndDrainsWhenVisible() = runTest {
        var nowMs = 1_000L
        val freshness = MutableSharedFlow<RaftFreshnessEvent>(extraBufferCapacity = 16)
        val repository =
            recorder(files("a-1")).apply {
                channelFilesResults += DataResult.Error(ScreenError("thread_files_network", retryable = true))
                channelFilesResults += files("a-2", "a-1")
                channelFilesResults += files("a-3", "a-2", "a-1")
            }
        val artifactPriorities = mutableListOf<DataRequestPriority>()
        val artifactsApi =
            object : RaftConversationArtifactsApi {
                override suspend fun conversationArtifacts(
                    serverId: String,
                    conversationId: String,
                    cursor: String?,
                ): HomeNetworkResponse = conversationArtifacts(serverId, conversationId, cursor, DataRequestPriority.Visible)

                override suspend fun conversationArtifacts(
                    serverId: String,
                    conversationId: String,
                    cursor: String?,
                    priority: DataRequestPriority,
                ): HomeNetworkResponse {
                    artifactPriorities += priority
                    return HomeNetworkResponse(code = 200, bodyText = """{"rows":[],"nextCursor":null}""")
                }
            }
        val store =
            SharedThreadFilesStore(
                dataSource =
                    testSharedThreadDataSource(
                        networkApi = ReplyThreadAccessNetworkApi,
                        sessionStore = InMemoryRaftAuthSessionStore(authSessionFixture(userId = "u1")),
                        cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                        conversationRepository = repository,
                    ),
                scope = backgroundScope,
                artifactsApi = artifactsApi,
                freshness = freshness,
                monotonicNowMillis = { nowMs },
                // Keep a live socket token non-null to verify non-realtime Files still catches up on Foreground after 10 s.
                liveConnectionToken = { 55L },
            )
        val observer = Any()
        store.dispatch(SharedThreadFilesIntent.ObserveFreshness(observer, serverId = "server-1", visible = true))
        store.dispatch(SharedThreadFilesIntent.Start(route, ThreadFilesArtifactsScope("server-1")))
        store.dispatch(SharedThreadFilesIntent.Refresh("initial_tab"))
        runCurrent()
        assertEquals(listOf("a-1"), ids(store))
        assertEquals(listOf(DataRequestPriority.Visible), repository.channelFilesPriorities)
        assertEquals(listOf(DataRequestPriority.Visible), artifactPriorities)

        // Past 10 s window: silent Foreground fails -> keeps loaded files with no spinner/error, does not consume window.
        nowMs = 20_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
        runCurrent()
        assertEquals(2, repository.channelFilesRequests.size)
        assertEquals(DataRequestPriority.Background, repository.channelFilesPriorities.last())
        assertEquals(DataRequestPriority.Background, artifactPriorities.last())
        assertEquals(false, store.state.value.refreshing)
        assertEquals("content", store.state.value.payload.status)
        assertEquals(null, store.state.value.payload.errorCode)
        assertEquals(listOf("a-1"), ids(store))

        // NetworkRestored 1 s later retries immediately and lands new files silently.
        nowMs = 21_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.NetworkRestored))
        runCurrent()
        assertEquals(3, repository.channelFilesRequests.size)
        assertEquals(DataRequestPriority.Background, repository.channelFilesPriorities.last())
        assertEquals(false, store.state.value.refreshing)
        assertEquals(listOf("a-2", "a-1"), ids(store))

        // Hidden tab holds Foreground past 10 s and drains silently when tab becomes visible again.
        store.dispatch(SharedThreadFilesIntent.ObserveFreshness(observer, serverId = "server-1", visible = false))
        nowMs = 40_000L
        freshness.tryEmit(RaftFreshnessEvent(RaftFreshnessTrigger.Foreground))
        runCurrent()
        assertEquals(3, repository.channelFilesRequests.size)

        store.dispatch(SharedThreadFilesIntent.ObserveFreshness(observer, serverId = "server-1", visible = true))
        runCurrent()
        assertEquals(4, repository.channelFilesRequests.size)
        assertEquals(DataRequestPriority.Background, repository.channelFilesPriorities.last())
        assertEquals(listOf("a-3", "a-2", "a-1"), ids(store))

        store.dispatch(SharedThreadFilesIntent.StopObservingFreshness(observer))
        store.clear()
    }
}
