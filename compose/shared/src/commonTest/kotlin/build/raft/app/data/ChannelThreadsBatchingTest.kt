package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * `GET /channels/:id/threads` carries the parent ids in the address, and production answers 414 above
 * about 8 KB (#proj-mobile:#749): a conversation with 200+ loaded messages must ask in batches.
 */
@OptIn(ExperimentalCoroutinesApi::class, RaftCoreInternalApi::class)
class ChannelThreadsBatchingTest {

    @Test
    fun manyParentsAreAskedInBatchesAndTheAnswersAreJoined() = runTest {
        val ids = parentIds(CHANNEL_THREADS_PARENT_IDS_PER_REQUEST * 2 + 1)
        val network = ThreadsClient()

        val result = repository(network).getThreadReplySummaries(ThreadId("channel-1"), ids)

        assertEquals(listOf(150, 150, 1), network.batches.map { it.size })
        assertEquals(ids.map { it.value }, network.batches.flatten())
        val threads = assertIs<DataResult.Content<ThreadReplySummariesSnapshot>>(result).data.threads
        assertEquals(ids.map { it.value }.toSet(), threads.mapNotNull { it.parentMessageId?.value }.toSet())
    }

    @Test
    fun oneFullBatchIsOneRequestAndItsAddressFits() = runTest {
        val network = ThreadsClient()

        repository(network).getThreadReplySummaries(
            ThreadId("channel-1"),
            parentIds(CHANNEL_THREADS_PARENT_IDS_PER_REQUEST),
        )

        assertEquals(1, network.batches.size)
        // Each comma is sent as `%2C`.
        val addressBytes = network.batches.single().joinToString("%2C").length
        assertTrue(addressBytes < 7_000, "ids take $addressBytes bytes")
    }

    @Test
    fun aFailedBatchFailsTheReadInsteadOfLeavingParentsOut() = runTest {
        val network = ThreadsClient(failFromBatch = 2)

        val result =
            repository(network).getThreadReplySummaries(
                ThreadId("channel-1"),
                parentIds(CHANNEL_THREADS_PARENT_IDS_PER_REQUEST * 3),
            )

        assertEquals(2, network.batches.size)
        val snapshot = assertIs<DataResult.Content<ThreadReplySummariesSnapshot>>(result).data
        assertFalse(snapshot.channelSummariesAuthoritative, "a partial answer must not count as the whole one")
        assertTrue(snapshot.threads.isEmpty())
    }

    @Test
    fun aFailedBatchDoesNotRaceVirtualTimeJoinBudgetWithParseDispatcher() = runTest {
        val parseDispatcher = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val network = ThreadsClient(failFromBatch = 2)
        val repo =
            repository(network, parseDispatcher = parseDispatcher).apply {
                followedSummariesJoinBudgetMillis = 1L
            }

        val result =
            repo.getThreadReplySummaries(
                ThreadId("channel-1"),
                parentIds(CHANNEL_THREADS_PARENT_IDS_PER_REQUEST * 3),
            )

        assertEquals(2, network.batches.size)
        val snapshot = assertIs<DataResult.Content<ThreadReplySummariesSnapshot>>(result).data
        assertFalse(snapshot.channelSummariesAuthoritative)
        assertTrue(snapshot.threads.isEmpty())
        // Batch 1 record decode in `channelThreads` + followed-threads body decode in `executeConversation`.
        assertEquals(2, parseDispatcher.dispatches)
    }

    private fun TestScope.repository(
        network: RaftNetworkClient,
        parseDispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler),
    ) =
        RealConversationRepository(
            sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
            networkClient = network,
            parseDispatcher = parseDispatcher,
        )

    private class CountingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var dispatches: Int = 0
            private set

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = true

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches += 1
            delegate.dispatch(context, block)
        }
    }

    private fun parentIds(count: Int): List<MessageId> =
        (1..count).map { MessageId("00000000-0000-4000-8000-" + it.toString().padStart(12, '0')) }

    private class ThreadsClient(private val failFromBatch: Int = Int.MAX_VALUE) : RaftNetworkClient {
        val batches = mutableListOf<List<String>>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse = requestWithHeaders(priority, path, emptyMap(), method, query, serverIdOverride, bodyText)

        override suspend fun requestWithHeaders(
            priority: DataRequestPriority,
            path: String,
            headers: Map<String, String>,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            if (path == "channels/threads/followed") return HomeNetworkResponse(200, """{"threads":[]}""")
            check(path == "channels/channel-1/threads") { "unexpected $method $path" }
            val ids = query.single { it.first == "parentMessageIds" }.second.split(",")
            batches += ids
            if (batches.size >= failFromBatch) return HomeNetworkResponse(414, null)
            return HomeNetworkResponse(200, ids.joinToString(",", "{", "}") { "\"$it\":${summary(it)}" })
        }

        private fun summary(parentId: String) =
            """{"threadChannelId":"thread-$parentId","parentChannelId":"channel-1","replyCount":1}"""
    }
}
