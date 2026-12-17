package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.MessageQuoteSegment
import build.raft.app.data.RaftResolvedQuotesApi
import build.raft.app.data.SharedResolvedQuotesStore
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.parseMessageQuoteSegments
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.AvatarReference
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageUpdated
import build.raft.app.model.QuoteBlockStatus
import build.raft.app.model.QuoteBlockStatusKind
import build.raft.app.model.ResolvedInlineQuote
import build.raft.app.thread.QuoteChipAuthorAvatar
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadLocalMessageMutation
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadQuoteReplyBlock
import build.raft.app.thread.resolveHydratedMessageBody
import build.raft.app.thread.resolveQuoteAuthorAvatar
import build.raft.app.thread.threadMessageMenuPendingQuote
import build.raft.app.thread.threadMessageMenuQuote
import build.raft.app.thread.threadMessageSelectionSourceText
import build.raft.app.thread.threadQuoteReplyBareStatusTestTag
import build.raft.app.thread.threadQuoteReplyBlocks
import build.raft.app.thread.threadQuoteReplyStatusTestTag
import build.raft.app.thread.threadSelectTextSheetQuote
import build.raft.app.thread.threadSelectionQuote
import build.raft.app.thread.threadSelectionQuoteInsert
import build.raft.app.thread.threadShareMarkdown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Quote replies in the thread (web QuoteReplyBlocks, MessageItem's Quote, the selection quote): which
 * quote blocks become cards, and what Quote puts in the composer.
 */
class ThreadQuoteReplyTest {
    private val quoted =
        ResolvedInlineQuote(
            messageId = "54a733de-0001-4000-8000-000000000001",
            shortId = "54a733de",
            authorName = "Alice",
            authorType = "user",
            createdAt = "2026-11-22T08:00:00.000Z",
            isPartial = true,
        )
    private val sentId = "91c2b8aa-2222-4222-8222-222222222222"

    @Test
    fun aResolvedQuoteIsACardAndAnyOtherAPlainQuoteWithoutItsRef() {
        val body = "> first\n> msg=54a733de\n\nReply one.\n\n> second\n> msg=91c2b8aa\n\nReply two."
        assertEquals(
            listOf(
                ThreadQuoteReplyBlock.Card(blockIndex = 0, excerpt = "first", quote = quoted),
                ThreadQuoteReplyBlock.Markdown("Reply one.\n\n> second\n\nReply two."),
            ),
            threadQuoteReplyBlocks(parseMessageQuoteSegments(body), mapOf("0" to quoted)),
        )
    }

    @Test
    fun onlyTheFirstTenQuoteBlocksBecomeCards() {
        val body = (0 until 12).joinToString("\n\n") { "> point $it\n> msg=54a733de" }
        val segments = parseMessageQuoteSegments(body)
        assertEquals((0 until 12).toList(), segments.filterIsInstance<MessageQuoteSegment.QuoteBlock>().map { it.blockIndex })
        val blocks = threadQuoteReplyBlocks(segments, (0 until 12).associate { it.toString() to quoted })
        assertEquals((0 until 10).toList(), blocks.filterIsInstance<ThreadQuoteReplyBlock.Card>().map { it.blockIndex })
        // Past the cap they stay plain blockquotes, without their `msg=` lines.
        assertEquals(ThreadQuoteReplyBlock.Markdown("> point 10\n\n> point 11"), blocks.last())
    }

    @Test
    fun theMenuQuotesASentMessagesOwnOpeningLineWithItsRef() {
        val message =
            RaftThreadMessageItem(
                id = sentId,
                authorId = "user-ada",
                authorName = "Ada",
                body = "> an older quote\n> msg=54a733de\n\nShip the **sheet** today.\nMore below.",
            )
        assertEquals("> Ship the **sheet** today.…\n> msg=91c2b8aa", threadMessageMenuQuote(message))
        // A send still on its way has no message to point at: no Quote.
        assertNull(threadMessageMenuQuote(message.copy(id = "local-send-thread-abc-1", deliveryState = ThreadMessageDeliverySending)))
    }

    @Test
    fun aPickedPassageQuotesWithItsRefOnlyForASentMessage() {
        assertEquals("> the sheet\n> msg=91c2b8aa", threadSelectionQuote("  the sheet ", sentId))
        assertEquals("> the sheet", threadSelectionQuote("the sheet", "local-send-thread-abc-1"))
        // Select Text with nothing picked quotes the message's opening line.
        assertEquals(
            "> Ship it.…\n> msg=91c2b8aa",
            threadSelectTextSheetQuote(selectedText = "", markdown = "Ship it.\nToday.", quoteMessageId = sentId),
        )
    }

    @Test
    fun structuredMenuAndSelectionQuotesRespectQuotabilityAndWholeVsPartial() {
        val message =
            RaftThreadMessageItem(
                id = sentId,
                authorId = "agent-sage",
                authorName = "Sage",
                authorKind = "agent",
                timestampLabel = "2026-11-22T09:00:00Z",
                body = "First line.\nSecond line.",
            )
        val pending = threadMessageMenuPendingQuote(message)
        assertNotNull(pending)
        assertEquals(sentId, pending.messageId)
        assertEquals("Sage", pending.authorName)
        assertEquals("agent", pending.authorType)
        assertEquals("First line.…", pending.excerpt)
        assertFalse(pending.isPartial)

        val partialInsert =
            threadSelectionQuoteInsert(
                selectedText = "First",
                markdown = message.body,
                message = message,
            )
        assertNotNull(partialInsert.quote)
        assertEquals("First", partialInsert.quote?.excerpt)
        assertTrue(partialInsert.quote?.isPartial == true)

        val wholeInsert =
            threadSelectionQuoteInsert(
                selectedText = "",
                markdown = message.body,
                message = message,
            )
        assertNotNull(wholeInsert.quote)
        assertEquals("First line.…", wholeInsert.quote?.excerpt)
        assertFalse(wholeInsert.quote?.isPartial == true)

        // An unsent local message cannot be quoted by id and falls back to a plain blockquote.
        val unsentInsert =
            threadSelectionQuoteInsert(
                selectedText = "First",
                markdown = message.body,
                message = message.copy(id = "local-send-thread-abc-1", deliveryState = ThreadMessageDeliverySending),
            )
        assertNull(unsentInsert.quote)
        assertEquals("> First", unsentInsert.fallbackMarkdown)
    }

    @Test
    fun quoteChipAvatarResolutionMatchesLoadedMessageOrSingleUniqueNameAndNeverGuesses() {
        val aliceOne = MemberProfile(id = MemberId("u-alice-1"), displayName = "Alice", handle = "alice1", kind = MemberKind.Human, avatar = AvatarReference.Url("https://cdn/a1.png"))
        val aliceTwo = MemberProfile(id = MemberId("u-alice-2"), displayName = "Alice", handle = "alice2", kind = MemberKind.Human, avatar = AvatarReference.Url("https://cdn/a2.png"))
        val bob = MemberProfile(id = MemberId("u-bob"), displayName = "Bob", handle = "bob", kind = MemberKind.Human, avatar = AvatarReference.Url("https://cdn/bob.png"))
        val sage = MemberProfile(id = MemberId("a-sage"), displayName = "Sage", handle = "sage", kind = MemberKind.Agent, avatar = AvatarReference.Url("https://cdn/sage.png"))
        val selfUser = StoredAuthUser(id = "u-bob", email = "bob@example.com", name = "Bob", avatarUrl = "https://cdn/bob-self.png")

        // Ambiguous duplicate display name without loaded message -> null (never guess).
        assertNull(
            resolveQuoteAuthorAvatar(
                messageId = "aaaaaaaa-0000-4000-8000-000000000001",
                authorName = "Alice",
                authorType = "user",
                loadedMessages = emptyList(),
                members = listOf(aliceOne, aliceTwo, bob, sage),
                currentUser = selfUser,
            )
        )

        // Loaded message disambiguates by messageId even when two people share the name "Alice".
        val loadedAliceTwo =
            RaftThreadMessageItem(
                id = "aaaaaaaa-0000-4000-8000-000000000001",
                authorId = "u-alice-2",
                authorName = "Alice",
                authorKind = "human",
                avatarWireValue = "https://cdn/a2.png",
                body = "Hi",
            )
        val resolvedFromLoaded =
            resolveQuoteAuthorAvatar(
                messageId = "aaaaaaaa-0000-4000-8000-000000000001",
                authorName = "Alice",
                authorType = "user",
                loadedMessages = listOf(loadedAliceTwo),
                members = listOf(aliceOne, aliceTwo, bob, sage),
                currentUser = selfUser,
            )
        assertEquals(
            QuoteChipAuthorAvatar(kind = RaftAvatarKind.Human, avatarWireValue = "https://cdn/a2.png", label = "Alice"),
            resolvedFromLoaded,
        )

        // Unique name match works without a loaded message and prefers currentUser's own avatarUrl.
        val resolvedSelf =
            resolveQuoteAuthorAvatar(
                messageId = "bbbbbbbb-0000-4000-8000-000000000002",
                authorName = "Bob",
                authorType = "user",
                loadedMessages = emptyList(),
                members = listOf(aliceOne, aliceTwo, bob, sage),
                currentUser = selfUser,
            )
        assertEquals(
            QuoteChipAuthorAvatar(kind = RaftAvatarKind.Human, avatarWireValue = "https://cdn/bob-self.png", label = "Bob"),
            resolvedSelf,
        )

        // Agent lookup checks only agent members.
        val resolvedAgent =
            resolveQuoteAuthorAvatar(
                messageId = "cccccccc-0000-4000-8000-000000000003",
                authorName = "Sage",
                authorType = "agent",
                loadedMessages = emptyList(),
                members = listOf(aliceOne, bob, sage),
                currentUser = selfUser,
            )
        assertEquals(
            QuoteChipAuthorAvatar(kind = RaftAvatarKind.Agent, avatarWireValue = "https://cdn/sage.png", label = "Sage"),
            resolvedAgent,
        )

        // Unknown name -> null.
        assertNull(
            resolveQuoteAuthorAvatar(
                messageId = "dddddddd-0000-4000-8000-000000000004",
                authorName = "Ghost",
                authorType = "user",
                loadedMessages = emptyList(),
                members = listOf(aliceOne, bob, sage),
                currentUser = selfUser,
            )
        )
    }

    @Test
    fun quoteStatusesPlaceholdersWaitingAndBareRefsMapToExpectedBlocks() {
        val body =
            listOf(
                "> (quoted message deleted)",
                "> msg=54a733de",
                "",
                "> (quoted text was edited)",
                "> msg=91c2b8aa",
                "",
                "> (quoted message unavailable)",
                "> msg=0badc0de",
                "",
                "> a status naming another message",
                "> msg=1234abcd",
                "",
                "> msg=feedface",
                "",
                "My reply.",
            ).joinToString("\n")
        val statuses =
            mapOf(
                "0" to QuoteBlockStatus(index = 0, msgId = "54a733de", status = QuoteBlockStatusKind.Deleted),
                "1" to QuoteBlockStatus(index = 1, msgId = "91c2b8aa", status = QuoteBlockStatusKind.Edited),
                "2" to QuoteBlockStatus(index = 2, msgId = "0badc0de", status = QuoteBlockStatusKind.Unavailable),
                "3" to QuoteBlockStatus(index = 3, msgId = "ffff0000", status = QuoteBlockStatusKind.Deleted),
            )
        val blocks =
            threadQuoteReplyBlocks(
                segments = parseMessageQuoteSegments(body),
                resolvedQuotes = mapOf("1" to quoted),
                quoteStatuses = statuses,
            )
        assertEquals(
            listOf(
                ThreadQuoteReplyBlock.Status("status-0", threadQuoteReplyStatusTestTag(0), QuoteBlockStatusKind.Deleted, waiting = false),
                ThreadQuoteReplyBlock.Card(blockIndex = 1, excerpt = "(quoted text was edited)", quote = quoted, passageEdited = true),
                ThreadQuoteReplyBlock.Status("status-2", threadQuoteReplyStatusTestTag(2), QuoteBlockStatusKind.Unavailable, waiting = false),
                ThreadQuoteReplyBlock.Status("status-3", threadQuoteReplyStatusTestTag(3), QuoteBlockStatusKind.Unavailable, waiting = false),
                ThreadQuoteReplyBlock.Status("bare-4", threadQuoteReplyBareStatusTestTag(4), QuoteBlockStatusKind.Unavailable, waiting = false),
                ThreadQuoteReplyBlock.Markdown("My reply."),
            ),
            blocks,
        )

        // Unresolved edited status degrades to a muted status line instead of a plain blockquote.
        val editedUnresolved =
            threadQuoteReplyBlocks(
                segments = parseMessageQuoteSegments("> (quoted text was edited)\n> msg=91c2b8aa\n\nAfter."),
                resolvedQuotes = emptyMap(),
                quoteStatuses = mapOf("0" to QuoteBlockStatus(0, "91c2b8aa", QuoteBlockStatusKind.Edited)),
            )
        assertEquals(
            ThreadQuoteReplyBlock.Status("status-0", threadQuoteReplyStatusTestTag(0), QuoteBlockStatusKind.Edited, waiting = false),
            editedUnresolved.first(),
        )

        // Room broadcast placeholder while /resolved-quotes is pending renders an empty waiting box.
        val waitingBlocks =
            threadQuoteReplyBlocks(
                segments = parseMessageQuoteSegments("> (quoted message unavailable)\n> msg=54a733de\n\nLive."),
                resolvedQuotes = emptyMap(),
                quoteStatuses = null,
                hydrationPending = true,
            )
        assertEquals(
            ThreadQuoteReplyBlock.Status("status-0", threadQuoteReplyStatusTestTag(0), QuoteBlockStatusKind.Unavailable, waiting = true),
            waitingBlocks.first(),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun realtimeAndLocalEditOrDeleteRefreshLoadedRepliesQuotingChangedMessage() =
        runTest {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            try {
                val calls = mutableListOf<Pair<String, String>>()
                val quotesApi =
                    object : RaftResolvedQuotesApi {
                        override suspend fun resolvedQuotes(serverId: String, messageId: String): HomeNetworkResponse {
                            calls += serverId to messageId
                            return HomeNetworkResponse(200, """{"resolvedQuotes":{},"quoteStatuses":{"0":{"index":0,"msgId":"54a733de","status":"deleted"}}}""")
                        }
                    }
                val resolvedQuotesStore = SharedResolvedQuotesStore(api = quotesApi, scope = scope)
                val targetId = "54a733de-0001-4000-8000-000000000001"
                val replyId = "91c2b8aa-2222-4222-8222-222222222222"
                val unrelatedId = "aa11bb22-3333-4333-8333-333333333333"
                val initialPageJson =
                    """{"messages":[""" +
                        """{"id":"$targetId","seq":1,"channelId":"channel-1","senderType":"user","senderId":"u-alice","senderName":"Alice","messageType":"chat","content":"Original message","createdAt":"2026-11-22T08:00:00.000Z"},""" +
                        """{"id":"$replyId","seq":2,"channelId":"channel-1","senderType":"user","senderId":"u-bob","senderName":"Bob","messageType":"chat","content":"> Original message\n> msg=54a733de\n\nMy reply.","createdAt":"2026-11-22T08:01:00.000Z","resolvedQuotes":{"0":{"messageId":"$targetId","shortId":"54a733de","author":{"name":"Alice","type":"user"},"createdAt":"2026-11-22T08:00:00.000Z","isPartial":false}},"quoteStatuses":{}},""" +
                        """{"id":"$unrelatedId","seq":3,"channelId":"channel-1","senderType":"user","senderId":"u-bob","senderName":"Bob","messageType":"chat","content":"No quotes here.","createdAt":"2026-11-22T08:02:00.000Z"}""" +
                        """],"historyLimited":false}"""
                val dataSource =
                    testSharedThreadDataSource(
                        storeScope = backgroundScope,
                        networkApi = FakeThreadApi(bodyText = initialPageJson),
                        sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                        cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                    )
                val threadStore =
                    SharedThreadStore(
                        dataSource = dataSource,
                        scope = scope,
                        resolvedQuotesStore = resolvedQuotesStore,
                    )
                threadStore.accept(SharedThreadIntent.Start(basePayload()))
                runCurrent()
                assertEquals(3, threadStore.state.value.payload.messages.size)
                assertTrue(calls.isEmpty())

                // Realtime delete of the quoted message refreshes replyId and nothing else.
                val deleteFrame =
                    """{"id":"$targetId","seq":1,"channelId":"channel-1","senderType":"user","senderId":"u-alice","senderName":"Alice",""" +
                        """"messageType":"chat","content":"[This message was deleted]","createdAt":"2026-11-22T08:00:00.000Z",""" +
                        """"deletedAt":"2026-12-03T10:00:00.000Z","deletedBy":"author"}"""
                val deleteEvent =
                    assertIs<MessageUpdated>(
                        RealtimeEventMapper(diagnosticsLogger = {}).map(RealtimeSocketEvents.MessageUpdated, deleteFrame)
                    )
                threadStore.accept(SharedThreadIntent.ApplyRealtimeEvent(deleteEvent))
                runCurrent()
                assertEquals(listOf("server-1" to replyId), calls)
                assertEquals(
                    QuoteBlockStatusKind.Deleted,
                    resolvedQuotesStore.hydrationFor("server-1", replyId, "> Original message\n> msg=54a733de\n\nMy reply.")
                        .payload?.quoteStatuses?.get("0")?.status,
                )

                // Realtime update of an unrelated message triggers zero quote refreshes.
                val otherDeleteFrame =
                    """{"id":"$unrelatedId","seq":3,"channelId":"channel-1","senderType":"user","senderId":"u-bob","senderName":"Bob",""" +
                        """"messageType":"chat","content":"[This message was deleted]","createdAt":"2026-11-22T08:02:00.000Z",""" +
                        """"deletedAt":"2026-12-03T10:01:00.000Z","deletedBy":"author"}"""
                val otherEvent =
                    assertIs<MessageUpdated>(
                        RealtimeEventMapper(diagnosticsLogger = {}).map(RealtimeSocketEvents.MessageUpdated, otherDeleteFrame)
                    )
                threadStore.accept(SharedThreadIntent.ApplyRealtimeEvent(otherEvent))
                runCurrent()
                assertEquals(1, calls.size)

                // Local hide/edit/delete mutation also refreshes quoting replies immediately.
                threadStore.accept(SharedThreadIntent.ApplyLocalMessageMutation(ThreadLocalMessageMutation.Hidden(targetId)))
                runCurrent()
                assertEquals(2, calls.size)
                assertEquals("server-1" to replyId, calls.last())
            } finally {
                scope.cancel()
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun liveBroadcastHydratedBodyUsedByCopyInPlaceShareAndQuoteActions() =
        runTest {
            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            try {
                val replyId = "91c2b8aa-2222-4222-8222-222222222222"
                val quoteOnlyId = "91c2b8aa-3333-4333-8333-333333333333"
                val broadcastBody = "> (quoted message unavailable)\n> msg=54a733de\n\nLive reply."
                val hydratedBody = "> Original quoted words\n> msg=54a733de\n\nLive reply."
                val quoteOnlyBroadcast = "> (quoted message unavailable)\n> msg=54a733de"
                val quoteOnlyHydrated = "> Original quoted words\n> msg=54a733de"
                val api =
                    object : RaftResolvedQuotesApi {
                        override suspend fun resolvedQuotes(serverId: String, messageId: String): HomeNetworkResponse =
                            when (messageId) {
                                replyId ->
                                    HomeNetworkResponse(
                                        200,
                                        """{"resolvedQuotes":{"0":{"messageId":"54a733de-0001-4000-8000-000000000001","shortId":"54a733de","author":{"name":"Alice","type":"user"},"createdAt":"2026-11-22T08:00:00.000Z","isPartial":false}},"quoteStatuses":{},"content":"> Original quoted words\n> msg=54a733de\n\nLive reply."}""",
                                    )
                                quoteOnlyId ->
                                    HomeNetworkResponse(
                                        200,
                                        """{"resolvedQuotes":{"0":{"messageId":"54a733de-0001-4000-8000-000000000001","shortId":"54a733de","author":{"name":"Alice","type":"user"},"createdAt":"2026-11-22T08:00:00.000Z","isPartial":false}},"quoteStatuses":{},"content":"> Original quoted words\n> msg=54a733de"}""",
                                    )
                                else -> HomeNetworkResponse(404, """{"error":"Message not found"}""")
                            }
                    }
                val store = SharedResolvedQuotesStore(api = api, scope = scope)
                val liveReply =
                    RaftThreadMessageItem(
                        id = replyId,
                        authorId = "u-bob",
                        authorName = "Bob",
                        authorKind = "user",
                        seq = 2L,
                        body = broadcastBody,
                        timestampLabel = "2026-12-17T12:00:00.000Z",
                    )
                val quoteOnlyReply = liveReply.copy(id = quoteOnlyId, body = quoteOnlyBroadcast)
                val plainMessage = liveReply.copy(id = "aa11bb22-4444-4444-8444-444444444444", body = "Plain text without quotes")

                // Before hydration lands (or without store/serverId), raw message.body is preserved.
                assertEquals(broadcastBody, resolveHydratedMessageBody(liveReply, store, "server-1"))
                assertEquals(broadcastBody, resolveHydratedMessageBody(liveReply, null, "server-1"))
                assertEquals(broadcastBody, resolveHydratedMessageBody(liveReply, store, null))
                assertEquals(broadcastBody, threadMessageSelectionSourceText(liveReply, store, "server-1"))
                assertEquals("**Bob**: $broadcastBody", listOf(liveReply).threadShareMarkdown(store, "server-1"))

                // Hydrate both live broadcast messages.
                store.request("server-1", replyId, broadcastBody)
                store.request("server-1", quoteOnlyId, quoteOnlyBroadcast)
                runCurrent()

                // Copy Markdown + whole-message in-place copy + multi-select Copy Markdown use hydrated words.
                assertEquals(hydratedBody, resolveHydratedMessageBody(liveReply, store, "server-1"))
                assertEquals(hydratedBody, threadMessageSelectionSourceText(liveReply, store, "server-1"))
                assertEquals(
                    "**Bob**: $hydratedBody\n\n**Bob**: Plain text without quotes",
                    listOf(liveReply, plainMessage).threadShareMarkdown(store, "server-1"),
                )
                assertFalse(resolveHydratedMessageBody(liveReply, store, "server-1").contains("(quoted message unavailable)"))

                // Different server falls back cleanly to raw message.body.
                assertEquals(broadcastBody, resolveHydratedMessageBody(liveReply, store, "server-2"))
                assertEquals("Plain text without quotes", resolveHydratedMessageBody(plainMessage, store, "server-1"))

                // Quote actions (whole-message menu quote, pending composer quote, selection quote) use hydrated words.
                val resolvedQuoteOnly = resolveHydratedMessageBody(quoteOnlyReply, store, "server-1")
                assertEquals(quoteOnlyHydrated, resolvedQuoteOnly)
                val pendingQuote = assertNotNull(threadMessageMenuPendingQuote(quoteOnlyReply, "Bob", resolvedBody = resolvedQuoteOnly))
                assertTrue(pendingQuote.excerpt.contains("Original quoted words"), "excerpt=${pendingQuote.excerpt}")
                assertFalse(pendingQuote.excerpt.contains("(quoted message unavailable)"))
                val menuQuote = assertNotNull(threadMessageMenuQuote(quoteOnlyReply, resolvedBody = resolvedQuoteOnly))
                assertTrue(menuQuote.contains("Original quoted words"), "menuQuote=$menuQuote")
                assertFalse(menuQuote.contains("(quoted message unavailable)"))
                val selectionQuote =
                    threadSelectionQuoteInsert(
                        selectedText = "",
                        markdown = resolvedQuoteOnly,
                        message = quoteOnlyReply,
                        authorName = "Bob",
                    )
                val structuredExcerpt = assertNotNull(selectionQuote.quote).excerpt
                assertTrue(structuredExcerpt.contains("Original quoted words"), "structuredExcerpt=$structuredExcerpt")
                assertFalse(structuredExcerpt.contains("(quoted message unavailable)"))
            } finally {
                scope.cancel()
            }
        }
}
