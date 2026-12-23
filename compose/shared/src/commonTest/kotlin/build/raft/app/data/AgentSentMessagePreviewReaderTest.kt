package build.raft.app.data

import build.raft.app.model.MessageId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * Unit tests for Agent Profile Now Card sent-message previews (`botiverse/slock#19515` + `#19525`):
 * - [AgentActivityTurn.lastSentMessageId] prefers `sentMessageIds.lastOrNull()` (returning null on explicit empty list) and falls back to `lastReplyMessageId` only when `sentMessageIds == null`.
 * - [AgentSentMessagePreviewReader] 30s re-read window, makeup timer before idle, copy generation fencing, live edit / retraction handling, and transient error retention.
 * - [resolveSentMessagePlace] local/remote lookup and thread/task parent unwrapping.
 * - [RaftLocalMessageDeleteOverlay] immediate hide + Undo restore.
 */
class AgentSentMessagePreviewReaderTest {
    private fun turn(
        id: String,
        sentMessageIds: List<MessageId>? = null,
        lastReplyMessageId: MessageId? = null,
        served: List<AgentActivitySentMessagePreview> = emptyList(),
    ): AgentActivityTurn =
        AgentActivityTurn(
            id = id,
            startedAtEpochMillis = 1_000_000L,
            endedAtEpochMillis = 1_005_000L,
            outcome = AgentActivityTurnOutcome.Completed,
            trigger = null,
            actions = listOf(AgentActivityActionCount(AgentActivityActionKind.RunCommand, 1)),
            toolCalls = 1,
            problems = emptyList(),
            problemCount = 0,
            messagesSent = sentMessageIds?.size ?: if (lastReplyMessageId != null) 1 else 0,
            lastReplyMessageId = lastReplyMessageId,
            sentMessageIds = sentMessageIds,
            sentMessagePreviews = served,
        )

    @Test
    fun lastSentMessageIdRespectsExplicitEmptySentMessageIdsAndFallsBackOnLegacyNull() {
        val explicit = turn("t1", sentMessageIds = listOf(MessageId("m1"), MessageId("m2")), lastReplyMessageId = MessageId("m1"))
        assertEquals(MessageId("m2"), explicit.lastSentMessageId)

        // Newer server sent empty list (e.g. every message hidden from viewer): must NOT fall back.
        val hiddenAll = turn("t2", sentMessageIds = emptyList(), lastReplyMessageId = MessageId("m-legacy"))
        assertNull(hiddenAll.lastSentMessageId)

        // Older server omitted sentMessageIds: fall back to lastReplyMessageId.
        val legacy = turn("t3", sentMessageIds = null, lastReplyMessageId = MessageId("m-legacy"))
        assertEquals(MessageId("m-legacy"), legacy.lastSentMessageId)
    }

    @Test
    fun readerRereadsAtThirtySecondsSchedulesMakeupTimerAndFencesOverlappingCopies() = runTest {
        var now = 100_000L
        val loads = mutableListOf<MessageId>()
        val firstGate = CompletableDeferred<AgentActivityTurnReply>()
        val secondGate = CompletableDeferred<AgentActivityTurnReply>()
        var loadIndex = 0
        val reader =
            AgentSentMessagePreviewReader(
                scope = backgroundScope,
                loadReply = { id ->
                    loads += id
                    loadIndex += 1
                    when (loadIndex) {
                        1 -> firstGate.await()
                        2 -> secondGate.await()
                        else -> AgentActivityTurnReply.Loaded(content = "Fresh reply", createdAtEpochMillis = null, channelId = "ch-1")
                    }
                },
                resolvePlace = { SentMessagePlace.Channel("ch-1", "triage") },
                nowMillis = { now },
            )
        val m1 = MessageId("m1")
        val t1 = listOf(turn("t1", sentMessageIds = listOf(m1)))

        reader.follow(t1)
        runCurrent()
        assertEquals(listOf(m1), loads)

        // Live edit lands while the first read is still in flight -> triggers immediate second read.
        reader.onMessageChanged(m1, content = "Edited while loading")
        runCurrent()
        assertEquals(listOf(m1, m1), loads)

        // Newer read finishes first, then older first read lands late -> older copy must be ignored.
        secondGate.complete(AgentActivityTurnReply.Loaded(content = "**Updated** reply", createdAtEpochMillis = null, channelId = "ch-1"))
        runCurrent()
        assertEquals(SentMessagePreview("Updated reply", SentMessagePlace.Channel("ch-1", "triage")), reader.previews.value[m1])

        firstGate.complete(AgentActivityTurnReply.Loaded(content = "Stale older reply", createdAtEpochMillis = null, channelId = "ch-1"))
        runCurrent()
        assertEquals("Updated reply", reader.previews.value[m1]?.plainText)

        // Reload 10 s later (before 30 s window): does not read right away, schedules a 20 s makeup timer.
        now += 10_000L
        reader.follow(t1)
        runCurrent()
        assertEquals(2, loads.size)

        // Makeup timer fires 20 s later (at t = 130_000): re-reads once.
        now += 20_000L
        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(3, loads.size)
        assertEquals("Fresh reply", reader.previews.value[m1]?.plainText)

        reader.clear()
    }

    @Test
    fun readerDropsRetractedAndWordlessPermanentlyWhileRetainingPreviewOnTransientFailure() = runTest {
        var now = 200_000L
        val loads = mutableListOf<MessageId>()
        var nextReply: (MessageId) -> AgentActivityTurnReply = { id ->
            when (id.value) {
                "m-ok" -> AgentActivityTurnReply.Loaded(content = "Shipped **PR**", createdAtEpochMillis = null, channelId = "ch-dm")
                "m-img" -> AgentActivityTurnReply.Loaded(content = "![](https://example.com/a.png)", createdAtEpochMillis = null, channelId = "ch-dm")
                else -> AgentActivityTurnReply.Unavailable
            }
        }
        val reader =
            AgentSentMessagePreviewReader(
                scope = backgroundScope,
                loadReply = { id ->
                    loads += id
                    nextReply(id)
                },
                resolvePlace = { SentMessagePlace.Dm },
                nowMillis = { now },
            )
        val mOk = MessageId("m-ok")
        val mImg = MessageId("m-img")
        val mGone = MessageId("m-gone")
        val turns = listOf(
            turn("t1", sentMessageIds = listOf(mOk)),
            turn("t2", sentMessageIds = listOf(mImg)),
            turn("t3", sentMessageIds = listOf(mGone)),
        )

        reader.follow(turns)
        runCurrent()
        assertEquals(setOf(mOk), reader.previews.value.keys)
        assertEquals(SentMessagePreview("Shipped PR", SentMessagePlace.Dm), reader.previews.value[mOk])
        assertEquals(3, loads.size)

        // After 30 s, only m-ok is re-read; m-img (wordless) & m-gone (4xx/retracted) are permanently skipped.
        now += AGENT_NOW_SENT_PREVIEW_REREAD_MS
        nextReply = { AgentActivityTurnReply.Failed }
        reader.follow(turns)
        runCurrent()
        assertEquals(listOf(mOk, mImg, mGone, mOk), loads)
        // Transient Failed keeps the already-shown preview and allows immediate retry on next reload.
        assertEquals("Shipped PR", reader.previews.value[mOk]?.plainText)

        nextReply = { _ -> AgentActivityTurnReply.Loaded(content = "After retry", createdAtEpochMillis = null, channelId = "ch-dm") }
        reader.follow(turns)
        runCurrent()
        assertEquals(5, loads.size)
        assertEquals("After retry", reader.previews.value[mOk]?.plainText)

        // Live edit turns m-ok wordless -> drops immediately and permanently.
        reader.onMessageChanged(mOk, content = "---")
        assertNull(reader.previews.value[mOk])
        now += AGENT_NOW_SENT_PREVIEW_REREAD_MS
        reader.follow(turns)
        runCurrent()
        assertEquals(5, loads.size)

        // Live edit gives previously wordless m-img real words -> re-reads immediately.
        nextReply = { _ -> AgentActivityTurnReply.Loaded(content = "Now has text", createdAtEpochMillis = null, channelId = "ch-dm") }
        reader.onMessageChanged(mImg, content = "Now has text")
        runCurrent()
        assertEquals(6, loads.size)
        assertEquals("Now has text", reader.previews.value[mImg]?.plainText)

        // Live retraction drops m-img immediately.
        reader.onMessageChanged(mImg, content = null, retracted = true)
        assertNull(reader.previews.value[mImg])

        reader.clear()
    }

    @Test
    fun readerTakesServedMessagesWithNoReadAndReadsOnlyTheOnesLeftOut() = runTest {
        val loads = mutableListOf<MessageId>()
        val reader =
            AgentSentMessagePreviewReader(
                scope = backgroundScope,
                loadReply = { id ->
                    loads += id
                    AgentActivityTurnReply.Loaded(content = "Read by id", createdAtEpochMillis = null, channelId = "ch-1")
                },
                resolvePlace = { id -> id?.let { SentMessagePlace.Channel(it, "triage") } },
                nowMillis = { testScheduler.currentTime },
            )
        val shown = MessageId("m-shown")
        val older = MessageId("m-older")
        val gone = MessageId("m-gone")
        val leftOut = MessageId("m-left-out")
        fun turns(words: String) = listOf(
            turn("t1", listOf(shown), served = listOf(AgentActivitySentMessagePreview.Shown(shown, "ch-9", words, 5L))),
            turn("t2", listOf(older), served = listOf(AgentActivitySentMessagePreview.Older(older))),
            turn("t3", listOf(gone), served = listOf(AgentActivitySentMessagePreview.Unavailable(gone))),
        )

        reader.follow(turns("**First** words…"))
        runCurrent()
        assertEquals(mapOf(shown to SentMessagePreview("First words…", SentMessagePlace.Channel("ch-9", "triage"))), reader.previews.value)

        // A fresh reload replaces the words at once, and time alone reads nothing.
        reader.follow(turns("Newer words"))
        advanceTimeBy(AGENT_NOW_SENT_PREVIEW_REREAD_MS * 2)
        runCurrent()
        assertEquals("Newer words", reader.previews.value[shown]?.plainText)
        assertEquals(emptyList(), loads)

        // An entry the server left out (or an older server) is read by id.
        reader.follow(turns("Newer words") + turn("t4", listOf(leftOut)))
        runCurrent()
        assertEquals(listOf(leftOut), loads)
        assertEquals("Read by id", reader.previews.value[leftOut]?.plainText)

        // After a live edit the turns may still bring the old words: the message is read by id instead.
        reader.onMessageChanged(shown, content = "Edited")
        assertEquals("Edited", reader.previews.value[shown]?.plainText)
        reader.follow(turns("Newer words"))
        runCurrent()
        assertEquals(listOf(leftOut, shown), loads)
        assertEquals("Read by id", reader.previews.value[shown]?.plainText)

        // A live delete stays gone whatever the turns bring.
        reader.onMessageChanged(shown, content = null, retracted = true)
        reader.follow(turns("Newer words"))
        runCurrent()
        assertNull(reader.previews.value[shown])
        assertEquals(2, loads.size)
        reader.clear()
    }

    @Test
    fun placeLoaderAsksForAConversationOnceInThirtySecondsEvenWhenItFailed() = runTest {
        var asked = 0
        val loader =
            AgentNowConversationPlaceLoader(
                scope = backgroundScope,
                fetchRemote = {
                    asked += 1
                    if (asked == 1) error("network down") else AgentNowConversationPlaceInfo(it, isDm = true, isSubConversation = false, name = null, parentChannelId = null)
                },
                nowMillis = { testScheduler.currentTime },
            )
        assertNull(loader.load("dm-1"))
        assertNull(loader.load("dm-1"))
        assertEquals(1, asked)
        advanceTimeBy(AGENT_NOW_SENT_PREVIEW_REREAD_MS)
        assertEquals("dm-1", loader.load("dm-1")?.id)
        assertEquals("dm-1", loader.load("dm-1")?.id)
        assertEquals(2, asked)
    }

    @Test
    fun readerLeavesARateLimitedMessageAloneUntilItsWaitIsOverAndKeepsItsPreview() = runTest {
        // Retry-After (ms) -> the wait: never under the 30 s re-read floor, a minute without one.
        for ((retryAfterMillis, wait) in listOf(90_000L to 90_000L, 5_000L to AGENT_NOW_SENT_PREVIEW_REREAD_MS, null to 60_000L)) {
            val start = testScheduler.currentTime
            val loads = mutableListOf<MessageId>()
            val limited = MessageId("m-limited")
            val other = MessageId("m-other")
            var limit = false
            val reader =
                AgentSentMessagePreviewReader(
                    scope = backgroundScope,
                    loadReply = { id ->
                        loads += id
                        if (limit && id == limited) {
                            AgentActivityTurnReply.RateLimited(retryAfterMillis)
                        } else {
                            AgentActivityTurnReply.Loaded(content = "Read ${loads.count { it == id }}", createdAtEpochMillis = null)
                        }
                    },
                    resolvePlace = { null },
                    nowMillis = { 1_000_000L + testScheduler.currentTime - start },
                )
            val turns = listOf(turn("t1", sentMessageIds = listOf(limited)), turn("t2", sentMessageIds = listOf(other)))
            fun limitedLoads() = loads.count { it == limited }

            reader.follow(turns)
            runCurrent()
            limit = true
            advanceTimeBy(AGENT_NOW_SENT_PREVIEW_REREAD_MS)
            reader.follow(turns)
            runCurrent()
            assertEquals(2, limitedLoads())

            // Reloads and an edit inside the wait show the edit and ask nothing.
            limit = false
            reader.follow(turns)
            reader.onMessageChanged(limited, content = "Edited")
            advanceTimeBy(wait - 1L)
            reader.follow(turns)
            runCurrent()
            assertEquals(2, limitedLoads(), "inside the wait, Retry-After=$retryAfterMillis")
            assertEquals("Edited", reader.previews.value[limited]?.plainText)
            // The other message's re-read is not held back by it.
            if (wait > AGENT_NOW_SENT_PREVIEW_REREAD_MS) assertTrue(loads.count { it == other } >= 3)

            // The last reload's makeup timer reads it once the wait is over.
            advanceTimeBy(1_001L)
            runCurrent()
            assertEquals(3, limitedLoads(), "after the wait, Retry-After=$retryAfterMillis")
            assertEquals("Read 3", reader.previews.value[limited]?.plainText)
            reader.clear()
        }
    }

    @Test
    fun resolveSentMessagePlaceUnwrapsThreadsAndTasksAndHandlesFallbacks() = runTest {
        val local =
            mapOf(
                "dm-1" to AgentNowConversationPlaceInfo("dm-1", isDm = true, isSubConversation = false, name = "DM", parentChannelId = null),
                "ch-1" to AgentNowConversationPlaceInfo("ch-1", isDm = false, isSubConversation = false, name = "triage", parentChannelId = null),
                "lounge-1" to AgentNowConversationPlaceInfo("lounge-1", isDm = false, isSubConversation = false, name = "_lounge-abc", parentChannelId = null, loungeAgentId = "agent-reef"),
                "thread-local" to AgentNowConversationPlaceInfo("thread-local", isDm = false, isSubConversation = true, name = null, parentChannelId = "ch-1"),
                "task-missing-parent" to AgentNowConversationPlaceInfo("task-missing-parent", isDm = false, isSubConversation = true, name = null, parentChannelId = null),
            )
        val remote =
            mapOf(
                "task-missing-parent" to AgentNowConversationPlaceInfo("task-missing-parent", isDm = false, isSubConversation = true, name = null, parentChannelId = "dm-remote"),
                "dm-remote" to AgentNowConversationPlaceInfo("dm-remote", isDm = true, isSubConversation = false, name = null, parentChannelId = null),
                "remote-ch" to AgentNowConversationPlaceInfo("remote-ch", isDm = false, isSubConversation = false, name = "engineering", parentChannelId = null),
            )

        assertEquals(SentMessagePlace.Dm, resolveSentMessagePlace("dm-1", local::get, remote::get))
        assertEquals(SentMessagePlace.Channel("ch-1", "triage"), resolveSentMessagePlace("ch-1", local::get, remote::get))
        assertEquals(
            SentMessagePlace.Channel("lounge-1", "_lounge-abc", loungeAgentId = "agent-reef"),
            resolveSentMessagePlace("lounge-1", local::get, remote::get),
        )
        assertEquals(SentMessagePlace.Channel("ch-1", "triage"), resolveSentMessagePlace("thread-local", local::get, remote::get))
        assertEquals(SentMessagePlace.Dm, resolveSentMessagePlace("task-missing-parent", local::get, remote::get))
        assertEquals(SentMessagePlace.Channel("remote-ch", "engineering"), resolveSentMessagePlace("remote-ch", local::get, remote::get))
        assertNull(resolveSentMessagePlace("unknown-id", local::get, remote::get))
        assertNull(resolveSentMessagePlace(null, local::get, remote::get))
        assertNull(
            resolveSentMessagePlace("boom", lookupLocal = { null }, fetchRemote = { error("network down") }),
        )
    }

    @Test
    fun parseAgentNowConversationPlaceInfoSupportsWrappedAndBarePayloads() {
        val wrapped =
            parseAgentNowConversationPlaceInfo(
                """{"channel":{"id":"c-1","type":"thread","name":"t","parentChannelId":"p-1","loungeAgentId":"a-1"}}""",
            )
        assertEquals(
            AgentNowConversationPlaceInfo(
                id = "c-1",
                isDm = false,
                isSubConversation = true,
                name = "t",
                parentChannelId = "p-1",
                loungeAgentId = "a-1",
            ),
            wrapped,
        )
        val bareDm = parseAgentNowConversationPlaceInfo("""{"id":"dm-9","type":"dm"}""")
        assertEquals(
            AgentNowConversationPlaceInfo(id = "dm-9", isDm = true, isSubConversation = false, name = null, parentChannelId = null),
            bareDm,
        )
        assertNull(parseAgentNowConversationPlaceInfo("not json"))
    }

    @Test
    fun localMessageDeleteOverlayMarksHidesAndRestoresOnUndo() {
        val overlay = RaftLocalMessageDeleteOverlay()
        assertFalse(overlay.state.value.isLocallyDeleted("m1"))

        overlay.markHiddenForMe("m1")
        assertTrue(overlay.state.value.isLocallyDeleted("m1"))

        overlay.markPendingForEveryone("m2")
        assertTrue(overlay.state.value.isLocallyDeleted("m2"))

        overlay.clearPending("m2")
        assertFalse(overlay.state.value.isLocallyDeleted("m2"))
        assertTrue(overlay.state.value.isLocallyDeleted("m1"))

        overlay.clearAll()
        assertFalse(overlay.state.value.isLocallyDeleted("m1"))
    }
}
