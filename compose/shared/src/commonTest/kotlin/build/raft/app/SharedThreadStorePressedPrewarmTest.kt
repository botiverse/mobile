package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.conversationSummary
import build.raft.app.SharedThreadStoreTest.Companion.message
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.Companion.threadSnapshot
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.SharedThreadStoreTestFakes.FakeConversationRepository
import build.raft.app.SharedThreadStoreTestFixtures.contentPayloadForRoute
import build.raft.app.SharedThreadStoreTestFixtures.replyPayload
import build.raft.app.data.ActivityReplyThreadPrewarmKey
import build.raft.app.data.ActivityReplyThreadPrewarmMarker
import build.raft.app.data.DataResult
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.RaftRateLimitNote
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SelectedServerStore
import build.raft.app.data.ThreadReplyCacheIdentitySnapshot
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadConversation
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadMessageStore
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.takeUnlessWarmedConversationMisses
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** #proj-mobile:#743: an Activity row's early load, its press and its open are one request, on one server. */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedThreadStorePressedPrewarmTest {
    private val repository = FakeConversationRepository(threadResult = reply("full message"))
    private var identity = identity("server-1", selectionGeneration = 1L)

    private val requests: Int
        get() = repository.getReplyThreadRequests.size + repository.getThreadRequests.size

    @Test
    fun aPressAndAnOpenDuringTheEarlyLoadMakeNoExtraRequest() = runTest {
        val dataSource = dataSource()
        val release = CompletableDeferred<Unit>()
        repository.releaseGetReplyThread = release
        val visible = async { dataSource.prewarmReplyThread(marker) }
        runCurrent()
        assertEquals(1, requests)

        val pressed = async { dataSource.prewarmReplyThread(marker.copy(pressed = true)) }
        val opened = async { open(dataSource) }
        runCurrent()
        assertEquals(1, requests)
        release.complete(Unit)

        assertIs<DataResult.Content<Unit>>(visible.await())
        assertIs<DataResult.Content<Unit>>(pressed.await())
        assertEquals(listOf("full message"), opened.await().bodies())
        assertEquals(1, requests)
    }

    /** A joint channel's message is read differently on each of its servers, so an answer never crosses over. */
    @Test
    fun anEarlyLoadOnOneServerIsNotUsedByAnOpenOnAnother() = runTest {
        val dataSource = dataSource()
        val releaseA = CompletableDeferred<Unit>()
        repository.releaseGetReplyThread = releaseA
        val onServerA = async { dataSource.prewarmReplyThread(marker) }
        runCurrent()
        assertEquals(1, requests)

        identity = identity("server-2", selectionGeneration = 2L)
        repository.releaseGetReplyThread = null
        repository.threadResult = reply("as server B shows it")
        val openedOnB = async { open(dataSource) }
        runCurrent()

        assertTrue(openedOnB.isCompleted, "B does not wait for A's request")
        assertEquals(listOf("as server B shows it"), openedOnB.await().bodies())
        assertEquals(2, requests)

        repository.threadResult = reply("as server A shows it")
        releaseA.complete(Unit)
        onServerA.await()
        repository.threadResult = reply("as server B shows it")
        assertEquals(listOf("as server B shows it"), open(dataSource).bodies())
    }

    @Test
    fun a429OfOneRequestHoldsTheNextLoadsThoughTheLoadSucceeds() = runTest {
        val dataSource = dataSource()
        // The parent message is looked up beside the replies, on the message store's own scope.
        repository.onGetMessageContext = { answer429("messages/context/m1") }

        assertIs<DataResult.Content<Unit>>(dataSource.prewarmReplyThread(marker))
        assertTrue(pausedFor("u1", "server-1"))
        assertEquals(1, requests)

        assertIs<DataResult.Error>(dataSource.prewarmReplyThread(markerOf("m2")))
        assertIs<DataResult.Error>(dataSource.prewarmReplyThread(markerOf("m3").copy(pressed = true)))
        assertEquals(1, requests, "neither a visible nor a pressed row asks")
        assertTrue(pausedFor("u1", "server-2"), "that limit counts the person, not the server")
        assertFalse(pausedFor("u2", "server-1"))
        assertFalse(pausedFor("u1", "server-1", environmentId = "https://staging.example.test"))

        identity = identity("server-2", selectionGeneration = 2L)
        val onServerB = marker.copy(key = marker.key.copy(serverId = "server-2"))
        val serverB = dataSource(serverId = "server-2", payloads = payloadStore)
        val held = assertIs<DataResult.Error>(serverB.prewarmReplyThread(onServerB))
        assertEquals("thread_prewarm_rate_limited", held.error.code)
        assertEquals(1, requests, "nor does a row on another server")

        payloadStore.prewarmRateLimitPause.clear()
        repository.onGetMessageContext = null
        assertIs<DataResult.Content<Unit>>(serverB.prewarmReplyThread(onServerB))
        assertEquals(2, requests)
    }

    @Test
    fun a429OfALoadWhoseRowLeftStillHoldsTheNextLoads() = runTest {
        val dataSource = dataSource()
        val release = CompletableDeferred<Unit>()
        repository.releaseGetReplyThread = release
        repository.onGetReplyThread = { answer429("messages/channel/thread-m1") }
        val row = backgroundScope.launch { dataSource.prewarmReplyThread(marker) }
        runCurrent()
        row.cancel()
        runCurrent()
        assertFalse(pausedFor("u1", "server-1"))

        release.complete(Unit)
        runCurrent()

        assertTrue(pausedFor("u1", "server-1"))
        assertFalse(pausedFor("u1", "server-2"), "a 429 of another request holds its own server only")
        payloadStore.prewarmRateLimitPause.clear()
        assertFalse(pausedFor("u1", "server-1"), "gone with the account")
    }

    /** The latest replies do not hold the older one the row opens at: the open reads around that one itself. */
    @Test
    fun anOpenAtAnOlderReplyDoesNotTakeTheLatestPage() = runTest {
        val dataSource = dataSource()
        dataSource.prewarmReplyThread(marker)
        val contextsBefore = repository.getMessageContextRequests.toList()

        dataSource.fetchThreadPayload(
            basePayload = replyPayload(parentMessageId = "m1", threadId = "thread-m1").copy(focusedMessageId = "reply-old"),
            reusePrewarm = true,
        )

        assertEquals(listOf(MessageId("reply-old")), repository.getMessageContextRequests.drop(contextsBefore.size).take(1))
    }

    @Test
    fun aPageLoadedForAnotherRowOpensAtThisRowsMessage() {
        val channel = basePayload().copy(surfaceKind = RaftThreadSurfaceKind.Channel, channelKind = RaftThreadSurfaceKind.Channel)
        val page = contentPayloadForRoute(base = channel, body = "both rows' page", id = "second", channelId = "channel-1")
        val loadedForFirst: DataResult<RaftThreadScreenPayload> =
            DataResult.Content(page.copy(focusedMessageId = "first", focusedMessageRequestNonce = 1))
        val second = channel.copy(focusedMessageId = "second", focusedMessageRequestNonce = 2)

        val taken = assertIs<DataResult.Content<RaftThreadScreenPayload>>(loadedForFirst.takeUnlessWarmedConversationMisses(second)).data

        assertEquals("second", taken.focusedMessageId)
        assertEquals(2, taken.focusedMessageRequestNonce)
        assertNull(loadedForFirst.takeUnlessWarmedConversationMisses(channel.copy(focusedMessageId = "third")))
    }

    private suspend fun answer429(path: String) {
        currentCoroutineContext()[RaftRateLimitNote]?.noteAnswer(path, 429, 30_000L)
    }

    private fun pausedFor(
        accountId: String,
        serverId: String,
        environmentId: String = "https://prod.example.test",
    ): Boolean = payloadStore.prewarmRateLimitPause.remainingMillis(accountId, environmentId, serverId) > 0L

    private fun markerOf(parentMessageId: String) =
        marker.copy(
            key = marker.key.copy(parentMessageId = parentMessageId, threadChannelId = "thread-$parentMessageId")
        )

    private lateinit var payloadStore: SharedThreadPayloadStore

    private val marker =
        ActivityReplyThreadPrewarmMarker(
            key =
                ActivityReplyThreadPrewarmKey(
                    serverId = "server-1",
                    parentChannelId = "channel-1",
                    parentMessageId = "m1",
                    threadChannelId = "thread-m1",
                )
        )

    private suspend fun open(dataSource: SharedThreadDataSource): DataResult<RaftThreadScreenPayload> =
        dataSource.fetchThreadPayload(
            basePayload = replyPayload(parentMessageId = "m1", threadId = "thread-m1"),
            reusePrewarm = true,
        )

    private fun DataResult<RaftThreadScreenPayload>.bodies(): List<String> =
        assertIs<DataResult.Content<RaftThreadScreenPayload>>(this).data.messages.map { it.body }

    private fun TestScope.dataSource(
        serverId: String = "server-1",
        payloads: SharedThreadPayloadStore = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L),
    ) =
        SharedThreadDataSource(
            threadParseDispatcher = backgroundScope.testDispatcher(),
            messageStore = SharedThreadMessageStore(scope = backgroundScope),
            networkApi = FakeThreadApi(),
            sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
            cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            selectedServerStore = SelectedServerStore(RaftShellStoreScope.create("pressed-prewarm", serverId)),
            conversationRepository = repository,
            payloadStore = payloads.also { payloadStore = it },
            replyCacheIdentityAuthority = { identity },
        )

    private fun identity(serverId: String, selectionGeneration: Long) =
        ThreadReplyCacheIdentitySnapshot(
            session = sampleSession().copy(selectedServerId = serverId),
            environmentId = "https://prod.example.test",
            principalId = "u1",
            serverId = serverId,
            authGeneration = 1L,
            selectionGeneration = selectionGeneration,
        )

    private fun reply(body: String) =
        DataResult.Content(
            threadSnapshot(
                threadId = "thread-m1",
                messages = listOf(message(threadId = "thread-m1", id = "reply-1", seq = 2, body = body)),
                parentMessage = message(threadId = "channel-1", id = "m1", seq = 1, body = "parent"),
                conversation =
                    conversationSummary("thread-m1").copy(
                        kind = ConversationKind.Thread,
                        channelId = ChannelId("thread-m1"),
                        thread =
                            ThreadConversation(
                                parentChannelId = ChannelId("channel-1"),
                                parentMessageId = MessageId("m1"),
                                streamChannelId = ChannelId("thread-m1"),
                            ),
                    ),
            )
        )
}
