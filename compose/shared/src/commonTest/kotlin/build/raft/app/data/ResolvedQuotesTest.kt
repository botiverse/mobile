package build.raft.app.data

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageUpdated
import build.raft.app.model.QuoteBlockStatus
import build.raft.app.model.QuoteBlockStatusKind
import build.raft.app.model.ResolvedInlineQuote
import build.raft.app.model.ThreadId
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.mergeRealtimeUpdate
import build.raft.app.thread.toMessage
import build.raft.app.thread.toRaftThreadMessageItem
import build.raft.app.thread.withLocalEdit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * Quote replies' `resolvedQuotes` and `quoteStatuses` as botiverse/slock sends them (#15536,
 * #18101, #18122): REST page rows, sync rows, realtime broadcasts, mapping/cache merges, and
 * `GET /messages/:messageId/resolved-quotes` hydration + live refresh.
 */
class ResolvedQuotesTest {
    private val quotedId = "54a733de-0001-4000-8000-000000000001"
    private val replyId = "91c2b8aa-2222-4222-8222-222222222222"
    private val otherReplyId = "aa11bb22-3333-4333-8333-333333333333"
    private val content = "> keep quote replies in the same conversation\n> msg=54a733de\n\nAgreed on point 1."
    private val broadcastContent = "> (quoted message unavailable)\n> msg=54a733de\n\nAgreed on point 1."
    private val quoteEntry =
        """{"messageId":"$quotedId","shortId":"54a733de","author":{"name":"Alice","type":"user"},""" +
            """"createdAt":"2026-11-22T08:00:00.000Z","isPartial":true}"""

    private fun row(
        id: String,
        resolvedQuotes: String? = null,
        quoteStatuses: String? = null,
        body: String = "> keep quote replies in the same conversation\\n> msg=54a733de\\n\\nAgreed on point 1.",
    ): String =
        """{"id":"$id","seq":7,"channelId":"channel-1","senderType":"user","senderId":"u-bob","senderName":"Bob",""" +
            """"messageType":"chat","content":"$body",""" +
            """"createdAt":"2026-11-22T08:01:00.000Z"""" +
            (resolvedQuotes?.let { ""","resolvedQuotes":$it""" } ?: "") +
            (quoteStatuses?.let { ""","quoteStatuses":$it""" } ?: "") +
            "}"

    @Test
    fun aPageRowCarriesItsQuotesAndStatusesAndDropsMalformedEntriesIndividually() {
        val statusesJson =
            """{
                "0":{"index":0,"msgId":"54a733de","status":"deleted"},
                "1":{"index":1,"msgId":"6b2f1d4e","status":"edited"},
                "2":{"index":2,"msgId":"7c3a2e5f","status":"unavailable"},
                "3":{"index":3,"msgId":"8d4b3f6a","status":"hidden"},
                "4":{"index":5,"msgId":"9e5c4a7b","status":"deleted"},
                "6":{"index":6,"msgId":"","status":"deleted"},
                "7":{"index":7,"msgId":"0f6d5b8c","status":"gone"},
                "8":{"index":"8","msgId":"0f6d5b8c","status":"deleted"}
            }"""
        val quotedRow = row(
            id = replyId,
            resolvedQuotes = """{"0":$quoteEntry,"x":{"messageId":"$quotedId"},"1":{"shortId":"deadbeef"}}""",
            quoteStatuses = statusesJson,
        )
        val page =
            parseSharedChannelMessages(
                """{"messages":[$quotedRow,${row("m-degraded")}]}""",
                fallbackThreadId = ThreadId("channel-1"),
                diagnostics = {},
            )
        val quotes = assertNotNull(page.messages[0].resolvedQuotes)
        // An entry that doesn't read (no block index, no quoted message) drops alone, never the row.
        assertEquals(setOf("0"), quotes.keys)
        val quote = quotes.getValue("0")
        assertEquals(quotedId, quote.messageId)
        assertEquals("54a733de", quote.shortId)
        assertEquals("Alice", quote.authorName)
        assertEquals("user", quote.authorType)
        assertEquals("2026-11-22T08:00:00.000Z", quote.createdAt)
        assertEquals(true, quote.isPartial)

        val statuses = assertNotNull(page.messages[0].quoteStatuses)
        assertEquals(
            mapOf(
                "0" to QuoteBlockStatus(index = 0, msgId = "54a733de", status = QuoteBlockStatusKind.Deleted),
                "1" to QuoteBlockStatus(index = 1, msgId = "6b2f1d4e", status = QuoteBlockStatusKind.Edited),
                "2" to QuoteBlockStatus(index = 2, msgId = "7c3a2e5f", status = QuoteBlockStatusKind.Unavailable),
                "3" to QuoteBlockStatus(index = 3, msgId = "8d4b3f6a", status = QuoteBlockStatusKind.Deleted),
            ),
            statuses,
        )
        // The read attaches them whenever present: without them, emptyMap (known none).
        assertEquals(0, page.messages[1].resolvedQuotes?.size)
        assertEquals(0, page.messages[1].quoteStatuses?.size)
        // The sync log's copy never carries them: unknown (null), read on their own.
        val synced = assertNotNull(parseSharedMessageRow(Json.parseToJsonElement(row(replyId)).jsonObject, diagnostics = {}))
        assertNull(synced.resolvedQuotes)
        assertNull(synced.quoteStatuses)
    }

    @Test
    fun aThreadPageRowAndMappingAndRealtimeMergePreserveOrClearQuoteStatuses() {
        val statusJson = """{"0":{"index":0,"msgId":"54a733de","status":"deleted"}}"""
        val wire = Json { ignoreUnknownKeys = true }.decodeFromString(
            WireMessage.serializer(),
            row(replyId, """{"0":$quoteEntry}""", statusJson),
        )
        val rendered =
            buildSharedThreadPayloadFromMessagesPage(
                basePayload = RaftThreadScreenPayload(instanceId = "thread-channel-1", sourceThreadId = "channel-1", status = "loading"),
                page = ThreadMessagesPage(messages = listOf(wire), canLoadMoreBefore = false, canLoadMoreAfter = false),
                session = null,
            )
        val item = rendered.messages.single()
        assertEquals(quotedId, item.resolvedQuotes?.get("0")?.messageId)
        assertEquals(QuoteBlockStatusKind.Deleted, item.quoteStatuses?.get("0")?.status)

        // Round-trip RaftThreadMessageItem -> Message -> RaftThreadMessageItem preserves quoteStatuses.
        val domain = assertNotNull(item.toMessage(ThreadId("channel-1"), ChannelId("channel-1")))
        assertEquals(item.quoteStatuses, domain.quoteStatuses)
        assertEquals(item.quoteStatuses, domain.toRaftThreadMessageItem(currentUserId = null).quoteStatuses)

        // Sparse realtime update keeping the same body preserves quoteStatuses.
        val sparsePatch = RaftThreadMessageItem(id = replyId, authorId = "u-bob", authorName = "Bob", body = "")
        assertEquals(item.quoteStatuses, item.mergeRealtimeUpdate(sparsePatch).quoteStatuses)

        // Broadcast body change (or edit) without quoteStatuses clears stale statuses for re-hydration.
        val bodyChanged = RaftThreadMessageItem(id = replyId, authorId = "u-bob", authorName = "Bob", body = broadcastContent)
        assertNull(item.mergeRealtimeUpdate(bodyChanged).quoteStatuses)
        assertNull(item.mergeRealtimeUpdate(bodyChanged).resolvedQuotes)

        // Local edit clears quoteStatuses alongside resolvedQuotes.
        val locallyEdited = item.withLocalEdit("edited body", bodyRevision = 2L, editedAt = "2026-12-03T10:00:00Z")
        assertNull(locallyEdited.quoteStatuses)
        assertNull(locallyEdited.resolvedQuotes)

        // Stale revision realtime echo does not overwrite held quoteStatuses.
        val itemAtRev3 = item.copy(bodyRevision = 3L)
        val staleEcho = bodyChanged.copy(bodyRevision = 2L)
        assertEquals(item.quoteStatuses, itemAtRev3.mergeRealtimeUpdate(staleEcho).quoteStatuses)
    }

    @Test
    fun realtimeEventMapperKeepsAbsentQuoteStatusesNullAndDecodesPresentOnes() {
        val mapper = RealtimeEventMapper(diagnosticsLogger = {})
        val broadcastEvent = assertIs<MessageNew>(mapper.map(RealtimeSocketEvents.MessageNew, row(replyId)))
        assertNull(broadcastEvent.message.resolvedQuotes)
        assertNull(broadcastEvent.message.quoteStatuses)

        val statusEvent =
            assertIs<MessageUpdated>(
                mapper.map(
                    RealtimeSocketEvents.MessageUpdated,
                    row(replyId, quoteStatuses = """{"0":{"index":0,"msgId":"54a733de","status":"hidden"}}"""),
                )
            )
        assertEquals(QuoteBlockStatusKind.Deleted, statusEvent.message.quoteStatuses?.get("0")?.status)
    }

    private class FakeApi(private val handler: suspend (String, String) -> HomeNetworkResponse) : RaftResolvedQuotesApi {
        constructor(answer: HomeNetworkResponse) : this({ _, _ -> answer })

        val calls = mutableListOf<Pair<String, String>>()

        override suspend fun resolvedQuotes(serverId: String, messageId: String): HomeNetworkResponse {
            calls += serverId to messageId
            return handler(serverId, messageId)
        }
    }

    @Test
    fun aLiveQuoteReplyReadsItsProjectedContentQuotesAndStatusesAndHandles404And500() =
        runTest {
            val gate = CompletableDeferred<HomeNetworkResponse>()
            val api = FakeApi { _, _ -> gate.await() }
            val store = SharedResolvedQuotesStore(api = api, scope = backgroundScope)

            store.request("server-1", replyId, broadcastContent)
            assertTrue(store.hydrationFor("server-1", replyId, broadcastContent).pending)
            assertNull(store.hydrationFor("server-1", replyId, broadcastContent).payload)

            gate.complete(
                HomeNetworkResponse(
                    200,
                    """{"resolvedQuotes":{"0":$quoteEntry},"quoteStatuses":{},"content":"> keep quote replies in the same conversation\n> msg=54a733de\n\nAgreed on point 1."}""",
                )
            )
            runCurrent()
            val hydrated = store.hydrationFor("server-1", replyId, broadcastContent)
            assertFalse(hydrated.pending)
            assertFalse(hydrated.failed)
            assertEquals(quotedId, hydrated.payload?.resolvedQuotes?.get("0")?.messageId)
            assertEquals(emptyMap(), hydrated.payload?.quoteStatuses)
            assertEquals(content, hydrated.payload?.content)
            assertEquals(listOf("server-1" to replyId), api.calls)

            // 404: not a message this viewer can see; caches empty payload so it never stays stuck pending.
            val hidden = SharedResolvedQuotesStore(api = FakeApi(HomeNetworkResponse(404, """{"error":"Message not found"}""")), scope = backgroundScope)
            hidden.request("server-1", replyId, broadcastContent)
            runCurrent()
            val hiddenSnap = hidden.hydrationFor("server-1", replyId, broadcastContent)
            assertFalse(hiddenSnap.pending)
            assertFalse(hiddenSnap.failed)
            assertEquals(0, hiddenSnap.payload?.resolvedQuotes?.size)

            // 500: marks failed so UI exits the empty waiting box cleanly.
            val failing = SharedResolvedQuotesStore(api = FakeApi(HomeNetworkResponse(500, """{"error":"boom"}""")), scope = backgroundScope)
            failing.request("server-1", replyId, broadcastContent)
            runCurrent()
            val failedSnap = failing.hydrationFor("server-1", replyId, broadcastContent)
            assertFalse(failedSnap.pending)
            assertTrue(failedSnap.failed)
            assertNull(failedSnap.payload)
        }

    @Test
    fun refreshQuotesOfChangedMessageTargetsOnlyQuotingRepliesAndQueuesInFlightRerun() =
        runTest {
            val responses = ArrayDeque<CompletableDeferred<HomeNetworkResponse>>()
            val api =
                FakeApi { _, _ ->
                    val deferred = CompletableDeferred<HomeNetworkResponse>()
                    responses.addLast(deferred)
                    deferred.await()
                }
            val store = SharedResolvedQuotesStore(api = api, scope = backgroundScope)
            val loaded =
                listOf(
                    quotedId to "original text",
                    replyId to content,
                    otherReplyId to "> unrelated\n> msg=deadbeef\n\nother",
                )

            // First change (edit) triggers refresh ONLY for replyId, not quotedId or otherReplyId.
            store.refreshQuotesOfChangedMessage("server-1", quotedId, loaded)
            runCurrent()
            assertEquals(listOf("server-1" to replyId), api.calls)

            // Second change (delete) while first is still in flight queues exactly one follow-up fetch.
            store.refreshQuotesOfChangedMessage("server-1", quotedId, loaded)
            runCurrent()
            assertEquals(1, api.calls.size)

            responses.removeFirst().complete(
                HomeNetworkResponse(
                    200,
                    """{"resolvedQuotes":{"0":$quoteEntry},"quoteStatuses":{"0":{"index":0,"msgId":"54a733de","status":"edited"}},"content":"> (quoted text was edited)\n> msg=54a733de\n\nAgreed on point 1."}""",
                )
            )
            runCurrent()
            assertEquals(2, api.calls.size, "forced refresh during in-flight triggers one rerun")

            responses.removeFirst().complete(
                HomeNetworkResponse(
                    200,
                    """{"resolvedQuotes":{},"quoteStatuses":{"0":{"index":0,"msgId":"54a733de","status":"deleted"}},"content":"> (quoted message deleted)\n> msg=54a733de\n\nAgreed on point 1."}""",
                )
            )
            runCurrent()
            val finalPayload = assertNotNull(store.hydrationFor("server-1", replyId, content).payload)
            assertEquals(QuoteBlockStatusKind.Deleted, finalPayload.quoteStatuses["0"]?.status)
            assertTrue(finalPayload.resolvedQuotes.isEmpty())
        }

    @Test
    fun editingAReplysOwnWordsNeverShowsOldHydratedContentForNewWords() =
        runTest {
            val firstGate = CompletableDeferred<HomeNetworkResponse>()
            val secondGate = CompletableDeferred<HomeNetworkResponse>()
            var callIndex = 0
            val api =
                FakeApi { _, _ ->
                    if (callIndex++ == 0) firstGate.await() else secondGate.await()
                }
            val store = SharedResolvedQuotesStore(api = api, scope = backgroundScope)
            val before = "> (quoted message unavailable)\n> msg=54a733de\n\nfirst words"
            val after = "> (quoted message unavailable)\n> msg=54a733de\n\nsecond words"

            store.request("server-1", replyId, before)
            store.request("server-1", replyId, after)
            runCurrent()

            firstGate.complete(
                HomeNetworkResponse(
                    200,
                    """{"resolvedQuotes":{"0":$quoteEntry},"quoteStatuses":{},"content":"> real\n> msg=54a733de\n\nfirst words"}""",
                )
            )
            runCurrent()
            // Old words' answer never attaches to the new words' key.
            assertNull(store.hydrationFor("server-1", replyId, after).payload)
            assertTrue(store.hydrationFor("server-1", replyId, after).pending)

            secondGate.complete(
                HomeNetworkResponse(
                    200,
                    """{"resolvedQuotes":{"0":$quoteEntry},"quoteStatuses":{},"content":"> real\n> msg=54a733de\n\nsecond words"}""",
                )
            )
            runCurrent()
            assertEquals("> real\n> msg=54a733de\n\nsecond words", store.hydrationFor("server-1", replyId, after).payload?.content)
        }
}
