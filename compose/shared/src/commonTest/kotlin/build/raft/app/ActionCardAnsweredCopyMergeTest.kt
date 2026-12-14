package build.raft.app

import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.data.actionCardSpecToRender
import build.raft.app.data.isOlderActionCardCopy
import build.raft.app.data.toMessageMetadata
import build.raft.app.thread.QuestionCardLayout
import build.raft.app.thread.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadIncomingCopy
import build.raft.app.thread.mergeRealtimeUpdate
import build.raft.app.thread.mergedThroughSyncCore
import build.raft.app.thread.preserveStableTimelineFrom
import build.raft.app.thread.questionCardLayout
import build.raft.app.thread.threadActionCard
import build.raft.app.thread.withActionCard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Hands 2d3ecca4: after answering a question card the card folded, opened again, then folded to
 * its answered state. A copy of the card read before the answer (a refresh, a catch-up page, a
 * restored frame) or one without the answers (a card the client rebuilt after its own execute)
 * replaced the answered card, and the card's fold followed every copy. A copy only ever moves the
 * card forward.
 */
class ActionCardAnsweredCopyMergeTest {
    private val asked =
        """
        {"catalog":"action-card.v1","icon":"message",
         "title":{"key":"actionCard.text.raw","text":{"en":"{t}"},"params":{"t":"Which window?"}},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["reasonText"]},
           "reasonText":{"type":"Text","props":{"text":"Before I schedule it."}}}}
        """.trimIndent()
    private val askedJson = "$asked}"
    private val answeredJson =
        """
        $asked,
         "result":{"root":"root","elements":{
           "root":{"type":"Stack","props":{},"children":["summary"]},
           "summary":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredLine","text":{"en":"{user} answered {answer}"},"params":{"user":{"kind":"user","id":"11111111-1111-4111-8111-111111111111","fallback":"mei"},"answer":"Tue 10:00"}}}}}}}
        """.trimIndent()

    private fun card(state: String, json: String, executedAt: String? = null, confirmationVersion: Int? = 1) =
        ThreadActionCard(
            type = "question:ask",
            state = state,
            executedAt = executedAt,
            executedByUserName = executedAt?.let { "Mei Lin" },
            confirmationVersion = confirmationVersion,
            presentationCardJson = json,
        )

    private val open = card("prepared", askedJson)
    private val answered = card("executed", answeredJson, executedAt = "2026-12-12T02:23:07.000Z")
    private val rebuilt = open.copy(state = "executed")

    private fun row(card: ThreadActionCard, id: String = "m-question", seq: Long = 26570340) =
        RaftThreadMessageItem(
            id = id,
            authorId = "agent-scout",
            authorName = "Scout",
            authorKind = "agent",
            timestampLabel = "2026-12-12T02:22:00Z",
            seq = seq,
            body = "",
            metadata = card.toMessageMetadata(),
        )

    private fun payload(vararg messages: RaftThreadMessageItem, origin: RaftThreadMessageItem? = null) =
        RaftThreadScreenPayload(sourceThreadId = "thread-1", status = "content", messages = messages.toList(), originMessage = origin)

    private fun RaftThreadMessageItem.cardState(): String? = threadActionCard()?.state

    @Test
    fun anOlderCopyNeverReplacesTheAnsweredCard() {
        val held = answered.toMessageMetadata()
        assertTrue(isOlderActionCardCopy(held = held, incoming = open.toMessageMetadata()), "read before the answer")
        assertTrue(isOlderActionCardCopy(held = held, incoming = card("frozen", askedJson).toMessageMetadata()), "frozen before the answer")
        assertTrue(isOlderActionCardCopy(held = held, incoming = rebuilt.toMessageMetadata()), "rebuilt without executedAt")
        assertTrue(
            isOlderActionCardCopy(held = held, incoming = card("executed", askedJson, executedAt = "2026-12-12T02:23:07.000Z").toMessageMetadata()),
            "answered, without the answers",
        )
        // Forward, or the server's own word, always lands.
        assertFalse(isOlderActionCardCopy(held = open.toMessageMetadata(), incoming = held), "the answer")
        assertFalse(isOlderActionCardCopy(held = rebuilt.toMessageMetadata(), incoming = held), "the server's answered card")
        assertFalse(isOlderActionCardCopy(held = held, incoming = held), "the same copy")
        assertFalse(isOlderActionCardCopy(held = held, incoming = card("expired", askedJson).toMessageMetadata()), "another end")
        assertFalse(isOlderActionCardCopy(held = card("frozen", askedJson).toMessageMetadata(), incoming = open.toMessageMetadata()), "not ended")
        // A newer confirmation version may reopen it (message-sync-core `isRegressingActionCardState`).
        assertFalse(isOlderActionCardCopy(held = held, incoming = card("prepared", askedJson, confirmationVersion = 2).toMessageMetadata()))
    }

    @Test
    fun aRefreshOrCatchUpReadBeforeTheAnswerKeepsTheAnsweredCard() {
        val live = payload(row(answered), row(open, id = "m-next", seq = 26570488))
        val staleRead = payload(row(open), row(open, id = "m-next", seq = 26570488))

        val merged = staleRead.preserveStableTimelineFrom(live)

        assertEquals("executed", merged.messages.single { it.id == "m-question" }.cardState())
        assertNotNull(merged.messages.single { it.id == "m-question" }.threadActionCard()?.presentationCard?.result)
        // Another message's card is the refresh's.
        assertEquals("prepared", merged.messages.single { it.id == "m-next" }.cardState())
        // The answered copy over the open one lands as before.
        assertEquals("executed", live.preserveStableTimelineFrom(staleRead).messages.single { it.id == "m-question" }.cardState())
    }

    @Test
    fun theOriginMessageKeepsItsAnsweredCardToo() {
        val live = payload(origin = row(answered))
        val staleRead = payload(origin = row(open))

        assertEquals("executed", staleRead.preserveStableTimelineFrom(live).originMessage?.cardState())
    }

    @Test
    fun aLiveUpdateAndTheExecuteAnswerNeverTakeTheAnswersAway() {
        val withoutAnswers = card("executed", askedJson, executedAt = "2026-12-12T02:23:07.000Z")
        assertNotNull(row(answered).mergeRealtimeUpdate(row(withoutAnswers)).threadActionCard()?.presentationCard?.result)
        assertEquals("executed", row(answered).mergeRealtimeUpdate(row(open)).cardState())
        assertNotNull(row(open).mergeRealtimeUpdate(row(answered)).threadActionCard()?.presentationCard?.result)

        val applied = payload(row(answered)).withActionCard("m-question", rebuilt)
        assertNotNull(applied.messages.single().threadActionCard()?.presentationCard?.result, "the rebuilt card is dropped")
        val answeredOnScreen = payload(row(open)).withActionCard("m-question", answered)
        assertEquals("executed", answeredOnScreen.messages.single().cardState())
    }

    @Test
    fun anOlderCardCopyStillBringsItsOtherMetadata() {
        // Tenny on #6746: only the card is the held one's; every other key of the newer read lands.
        val staleWithMore = row(open).let { it.copy(metadata = it.metadata + ("pinnedBy" to "mei")) }

        val refreshed = payload(staleWithMore).preserveStableTimelineFrom(payload(row(answered))).messages.single()
        assertEquals("executed", refreshed.cardState())
        assertNotNull(refreshed.threadActionCard()?.presentationCard?.result)
        assertEquals("mei", refreshed.metadata["pinnedBy"])

        val live = row(answered).mergeRealtimeUpdate(staleWithMore)
        assertEquals("executed", live.cardState())
        assertEquals("mei", live.metadata["pinnedBy"])
    }

    @Test
    fun v2ProjectedOrRebuiltCopyWithoutQuestionsKeepsButtonRowQuestionLayout() {
        // Hands 4c92a239: CanonicalActionCardActionV2 omits `questions`, so a V2 reactive / durable
        // copy of an answered 1-question single-choice card has `questions = emptyList()`, which on
        // its own would flip `questionCardLayout` from frameless `ButtonRow` to bordered `SlimCard`.
        val singleChoiceQuestions = listOf(ThreadActionCardQuestion(kind = "single", options = 2, widestOptionColumns = 16))
        val answeredButtonRow = answered.copy(questions = singleChoiceQuestions)
        val openButtonRow = open.copy(questions = singleChoiceQuestions)
        val v2AnsweredWithoutQuestions = answered.copy(questions = emptyList())

        fun RaftThreadMessageItem.assertButtonRowLayout(context: String) {
            val resolvedCard = assertNotNull(threadActionCard(), context)
            assertEquals(singleChoiceQuestions, resolvedCard.questions, context)
            val spec = assertNotNull(resolvedCard.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES), context)
            assertEquals(QuestionCardLayout.ButtonRow, resolvedCard.questionCardLayout(spec), context)
        }

        payload(row(v2AnsweredWithoutQuestions))
            .preserveStableTimelineFrom(payload(row(answeredButtonRow)))
            .messages
            .single()
            .assertButtonRowLayout("refresh/catch-up V2 copy over answered ButtonRow")

        row(openButtonRow)
            .mergeRealtimeUpdate(row(v2AnsweredWithoutQuestions))
            .assertButtonRowLayout("realtime update omitting questions over open ButtonRow")

        payload(row(openButtonRow))
            .withActionCard("m-question", v2AnsweredWithoutQuestions)
            .messages
            .single()
            .assertButtonRowLayout("withActionCard omitting questions over open ButtonRow")

        row(openButtonRow)
            .mergedThroughSyncCore(row(v2AnsweredWithoutQuestions), ThreadIncomingCopy.FullRead)
            .assertButtonRowLayout("sync-core full read omitting questions over open ButtonRow")
    }
}
