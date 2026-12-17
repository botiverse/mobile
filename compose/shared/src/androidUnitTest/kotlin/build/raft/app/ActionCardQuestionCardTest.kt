package build.raft.app

import androidx.compose.ui.text.font.FontWeight
import build.raft.app.data.ActionCardMsgPart
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecEntityKind
import build.raft.app.data.ActionCardSpecEntityRef
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecMsgParam
import build.raft.app.data.ACTION_CARD_SPEC_LOCALES
import build.raft.app.data.QUESTION_ANSWER_SUMMARY_ID
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.actionCardFromMessageMetadata
import build.raft.app.data.cardCodePoints
import build.raft.app.data.renderActionCardMsgParts
import build.raft.app.data.toMessageMetadata
import build.raft.app.data.toThreadActionCard
import build.raft.app.thread.QuestionCardLayout
import build.raft.app.thread.QuestionTimeLeft
import build.raft.app.thread.hasVisibleContent
import build.raft.app.thread.questionAnswerText
import build.raft.app.thread.questionAskerRef
import build.raft.app.thread.questionAsksViewer
import build.raft.app.thread.questionCardLayout
import build.raft.app.thread.questionReasonContent
import build.raft.app.thread.questionRecordLine
import build.raft.app.thread.questionTimeLeft
import build.raft.app.thread.singleQuestionText
import build.raft.app.thread.titleIsAgentText
import build.raft.app.thread.withoutQuestionFrameRows
import build.raft.app.thread.withoutQuestionRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

/**
 * The question-card redesign's rules (Jasper, 2026-11): which cards are C (a button row) and which
 * B (a slim card), who is asked, how much time is left, and what the card reads off the wire.
 */
class ActionCardQuestionCardTest {
    private fun card(state: String = "prepared", questions: List<ThreadActionCardQuestion> = emptyList()) =
        ThreadActionCard(type = "question:ask", state = state, questions = questions)

    private fun spec(json: String) = ActionCardSpecFixtures.cardFromJson(json)

    @Test
    fun oneInlineSingleChoiceWithFourOptionsAtMostIsTheButtonRow() {
        assertEquals(QuestionCardLayout.ButtonRow, card().questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson())))
        assertEquals(
            QuestionCardLayout.ButtonRow,
            card().questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson(options = listOf("A", "B", "C", "D")))),
        )
    }

    @Test
    fun everyOtherQuestionCardIsTheSlimCard() {
        // Five options, a multiple choice, the sheet's placement, several questions.
        assertEquals(
            QuestionCardLayout.SlimCard,
            card().questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson(options = listOf("A", "B", "C", "D", "E")))),
        )
        assertEquals(QuestionCardLayout.SlimCard, card().questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson(multiple = true))))
        assertEquals(QuestionCardLayout.SlimCard, card().questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson(inline = false))))
        assertEquals(QuestionCardLayout.SlimCard, card().questionCardLayout(ActionCardSpecFixtures.card("question_card")))
        // A card waiting on Confirm again is B.
        assertEquals(
            QuestionCardLayout.SlimCard,
            card(state = "reconfirm_required", questions = listOf(ThreadActionCardQuestion("single", 3, widestOptionColumns = 10)))
                .questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson())),
        )
    }

    @Test
    fun expiredAndWithdrawnCardsKeepTheShapeTheyHadWhenAskedFromTheStoredQuestions() {
        val short = listOf(ThreadActionCardQuestion("single", 3, widestOptionColumns = 26))
        for (state in listOf("expired", "withdrawn")) {
            // The stored questions decide, as for an answered card, whatever the spec still holds.
            assertEquals(QuestionCardLayout.ButtonRow, card(state, short).questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson())), state)
            assertEquals(QuestionCardLayout.ButtonRow, card(state, short).questionCardLayout(spec(ActionCardSpecFixtures.questionCardAnsweredJson())), state)
            assertEquals(QuestionCardLayout.SlimCard, card(state, listOf(ThreadActionCardQuestion("single", 5, widestOptionColumns = 10))).questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson())), state)
            assertEquals(QuestionCardLayout.SlimCard, card(state, listOf(ThreadActionCardQuestion("single", 3, widestOptionColumns = 33))).questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson())), state)
            assertEquals(QuestionCardLayout.SlimCard, card(state, listOf(ThreadActionCardQuestion("multiple", 3, widestOptionColumns = 10))).questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson())), state)
            assertEquals(QuestionCardLayout.SlimCard, card(state, short + short).questionCardLayout(ActionCardSpecFixtures.card("question_card")), state)
            assertEquals(QuestionCardLayout.SlimCard, card(state).questionCardLayout(spec(ActionCardSpecFixtures.questionCardJson())), "$state without stored questions")
        }
    }

    @Test
    fun theAddresseeIsAskedAnyoneMeansEveryoneAndNoAddresseeLeavesItToTheServer() {
        val maya = ThreadActionCard(type = "question:ask", questionAddresseeUserId = "U-MAYA")
        assertTrue(maya.questionAsksViewer("u-maya"))
        assertFalse(maya.questionAsksViewer("u-ada"))
        assertFalse(maya.questionAsksViewer(null))
        assertTrue(ThreadActionCard(type = "question:ask", questionAsksAnyone = true).questionAsksViewer("u-ada"))
        assertTrue(ThreadActionCard(type = "question:ask").questionAsksViewer("u-ada"))
    }

    @Test
    fun timeLeftCountsDaysThenHoursThenLessThanAnHour() {
        val now = 1_800_000_000_000L
        val hour = 3_600_000L
        val day = 24 * hour
        assertEquals(QuestionTimeLeft.Days(7), questionTimeLeft(now + 7 * day - 5 * 60_000, now), "a 7-day card just asked")
        assertEquals(QuestionTimeLeft.Days(2), questionTimeLeft(now + day + 13 * hour, now))
        assertEquals(QuestionTimeLeft.Days(1), questionTimeLeft(now + day + 1, now))
        assertEquals(QuestionTimeLeft.Hours(24), questionTimeLeft(now + day, now))
        assertEquals(QuestionTimeLeft.Hours(23), questionTimeLeft(now + day - 1, now))
        assertEquals(QuestionTimeLeft.Hours(1), questionTimeLeft(now + hour, now))
        assertEquals(QuestionTimeLeft.UnderAnHour, questionTimeLeft(now + hour - 1, now))
        assertEquals(QuestionTimeLeft.UnderAnHour, questionTimeLeft(now + 1, now))
        assertNull(questionTimeLeft(now, now), "expired: the existing expired state")
        assertNull(questionTimeLeft(now - day, now))
        assertNull(questionTimeLeft(null, now))
    }

    @Test
    fun theQuestionAndTheAnswerAreReadFromTheFormOrTheRecord() {
        val open = spec(ActionCardSpecFixtures.questionCardJson())
        assertEquals("How should I go about them?", open.singleQuestionText("en"))
        assertNull(open.questionAnswerText("en"))
        assertEquals("fixer", open.questionAskerRef()?.fallback)
        val answered = spec(ActionCardSpecFixtures.questionCardAnsweredJson())
        assertEquals("How should I go about them?", answered.singleQuestionText("en"))
        assertEquals("Fix all 4 on a branch", answered.questionAnswerText("en"))
        assertNull(ActionCardSpecFixtures.card("question_card").singleQuestionText("en"))
    }

    @Test
    fun theWireAddresseeAndQuestionsAreReadAndSurviveTheMessageMetadata() {
        val json = Json { ignoreUnknownKeys = true }
        val user =
            assertNotNull(
                json.decodeFromString(
                    WireActionCardMetadata.serializer(),
                    """
                    {"kind":"action-card","state":"prepared","expiresAt":"2026-11-16T10:03:00.000Z",
                     "action":{"type":"question:ask","to":"maya","addressee":{"kind":"user","userId":"u-maya","handle":"Maya"},
                       "questions":[{"id":"how","kind":"single","text":"How?","options":[{"value":"a","label":"A"},{"value":"b","label":"B"}]}],
                       "expiresInMinutes":4320,"expiresAt":"2026-11-16T10:03:00.000Z"}}
                    """.trimIndent(),
                ).toThreadActionCard(),
            )
        assertEquals("u-maya", user.questionAddresseeUserId)
        assertEquals("Maya", user.questionAddresseeHandle)
        assertFalse(user.questionAsksAnyone)
        assertEquals(listOf(ThreadActionCardQuestion("single", 2, widestOptionColumns = 1)), user.questions)
        assertEquals("2026-11-16T10:03:00.000Z", user.expiresAt)
        assertEquals(4_320, user.questionExpiresInMinutes)
        assertFalse(user.questionHasPages)
        assertEquals(user, actionCardFromMessageMetadata(user.toMessageMetadata()))

        val anyone =
            assertNotNull(
                json.decodeFromString(
                    WireActionCardMetadata.serializer(),
                    """{"kind":"action-card","action":{"type":"question:ask","addressee":{"kind":"anyone"},"questions":[{"id":"n","kind":"text","text":"Notes?"}]}}""",
                ).toThreadActionCard(),
            )
        assertTrue(anyone.questionAsksAnyone)
        assertNull(anyone.questionAddresseeUserId)
        assertEquals(listOf(ThreadActionCardQuestion("text", 0)), anyone.questions)
        assertEquals(anyone, actionCardFromMessageMetadata(anyone.toMessageMetadata()))

        val paged =
            assertNotNull(
                json.decodeFromString(
                    WireActionCardMetadata.serializer(),
                    """{"kind":"action-card","action":{"type":"question:ask","questions":[{"id":"a","kind":"single","text":"A?","options":[{"value":"x","label":"部署"}]}],"pages":[["a"]]}}""",
                ).toThreadActionCard(),
            )
        assertTrue(paged.questionHasPages)
        assertEquals(listOf(ThreadActionCardQuestion("single", 1, widestOptionColumns = 4)), paged.questions)
        assertEquals(paged, actionCardFromMessageMetadata(paged.toMessageMetadata()))
    }

    @Test
    fun answerLineTextBoldsOnlyChosenOptionAndLeavesPersonAndTypedWordsPlain() {
        val mei = ActionCardSpecEntityRef(ActionCardSpecEntityKind.User, "11111111-1111-4111-8111-111111111111", fallback = "mei")
        val ctx = RaftCardTreeContext(displayLocale = "en", entityName = { if (it.id == mei.id) "Mei Lin" else null })

        val answered =
            ActionCardSpecMsg(
                key = "actionCard.question.answeredLine",
                text = mapOf("en" to "{user} answered {answer}"),
                params = mapOf("user" to ActionCardSpecMsgParam.Entity(mei), "answer" to ActionCardSpecMsgParam.Text("Tue 10:00")),
            )
        val answeredParts = renderActionCardMsgParts(answered, "en")
        assertEquals(
            listOf(
                ActionCardMsgPart.Ref(mei, "user"),
                ActionCardMsgPart.Text(" answered ", null),
                ActionCardMsgPart.Text("Tue 10:00", "answer"),
            ),
            answeredParts,
        )
        val answeredStyled = actionCardMsgText(answered, ctx)
        assertEquals("Mei Lin answered Tue 10:00", answeredStyled.text)
        assertEquals(
            listOf("Tue 10:00"),
            answeredStyled.spanStyles.filter { it.item.fontWeight == FontWeight.SemiBold }.map { answeredStyled.text.substring(it.start, it.end) },
        )

        val answeredMore =
            ActionCardSpecMsg(
                key = "actionCard.question.answeredMore",
                text = mapOf("en" to "{user} answered {answer} +{count}"),
                params = mapOf(
                    "user" to ActionCardSpecMsgParam.Entity(mei),
                    "answer" to ActionCardSpecMsgParam.Text("Tue 10:00"),
                    "count" to ActionCardSpecMsgParam.Integer(2),
                ),
            )
        val moreStyled = actionCardMsgText(answeredMore, ctx)
        assertEquals("Mei Lin answered Tue 10:00 +2", moreStyled.text)
        assertEquals(
            listOf("Tue 10:00"),
            moreStyled.spanStyles.filter { it.item.fontWeight == FontWeight.SemiBold }.map { moreStyled.text.substring(it.start, it.end) },
        )

        val wrote =
            ActionCardSpecMsg(
                key = "actionCard.question.wroteLine",
                text = mapOf("en" to "{user} wrote: {text}"),
                params = mapOf("user" to ActionCardSpecMsgParam.Entity(mei), "text" to ActionCardSpecMsgParam.Text("Use the company card.")),
            )
        val wroteStyled = actionCardMsgText(wrote, ctx)
        assertEquals("Mei Lin wrote: Use the company card.", wroteStyled.text)
        assertTrue(wroteStyled.spanStyles.isEmpty(), "typed words and name stay plain")

        val skipped =
            ActionCardSpecMsg(
                key = "actionCard.question.skippedLine",
                text = mapOf("en" to "{user} didn't answer"),
                params = mapOf("user" to ActionCardSpecMsgParam.Entity(mei)),
            )
        val skippedStyled = actionCardMsgText(skipped, ctx)
        assertEquals("Mei Lin didn't answer", skippedStyled.text)
        assertTrue(skippedStyled.spanStyles.isEmpty(), "skipped line stays plain")
    }

    @Test
    fun answerLineFromAnotherServerRendersAllFourKeysAllEightLocalesAndClipsServerTo80CodePoints() {
        val remi = ActionCardSpecEntityRef(ActionCardSpecEntityKind.User, "44444444-4444-4444-8444-444444444444", fallback = "remi")
        val unknownUserCtx = { locale: String -> RaftCardTreeContext(displayLocale = locale, entityName = { null }) }

        val answeredLineFromText =
            mapOf(
                "en" to "{user} · from {server} answered {answer}",
                "es" to "{user} · de {server} respondió {answer}",
                "pt-br" to "{user} · de {server} respondeu {answer}",
                "ru" to "{user} · из {server} ответил(а) {answer}",
                "ko" to "{user}({server} 소속) 님이 {answer}(이)라고 답함",
                "ja" to "{user}（{server} から）が {answer} と回答",
                "zh-cn" to "来自 {server} 的 {user} 回答了 {answer}",
                "zh-tw" to "來自 {server} 的 {user} 回答了 {answer}",
            )
        val answeredMoreFromText =
            mapOf(
                "en" to "{user} · from {server} answered {answer} +{count}",
                "es" to "{user} · de {server} respondió {answer} +{count}",
                "pt-br" to "{user} · de {server} respondeu {answer} +{count}",
                "ru" to "{user} · из {server} ответил(а) {answer} +{count}",
                "ko" to "{user}({server} 소속) 님이 {answer}(이)라고 답함 +{count}",
                "ja" to "{user}（{server} から）が {answer} と回答 +{count}",
                "zh-cn" to "来自 {server} 的 {user} 回答了 {answer}，另有 {count} 项",
                "zh-tw" to "來自 {server} 的 {user} 回答了 {answer}，另有 {count} 項",
            )
        val wroteLineFromText =
            mapOf(
                "en" to "{user} · from {server} wrote: {text}",
                "es" to "{user} · de {server} escribió: {text}",
                "pt-br" to "{user} · de {server} escreveu: {text}",
                "ru" to "{user} · из {server} написал(а): {text}",
                "ko" to "{user}({server} 소속) 님이 작성: {text}",
                "ja" to "{user}（{server} から）の記入: {text}",
                "zh-cn" to "来自 {server} 的 {user} 写道：{text}",
                "zh-tw" to "來自 {server} 的 {user} 寫道：{text}",
            )
        val skippedLineFromText =
            mapOf(
                "en" to "{user} · from {server} didn't answer",
                "es" to "{user} · de {server} no respondió",
                "pt-br" to "{user} · de {server} não respondeu",
                "ru" to "{user} · из {server} не ответил(а)",
                "ko" to "{user}({server} 소속) 님이 답하지 않음",
                "ja" to "{user}（{server} から）は未回答",
                "zh-cn" to "来自 {server} 的 {user} 未作答",
                "zh-tw" to "來自 {server} 的 {user} 未作答",
            )

        val answeredFrom =
            ActionCardSpecMsg(
                key = "actionCard.question.answeredLineFrom",
                text = answeredLineFromText,
                params =
                    mapOf(
                        "user" to ActionCardSpecMsgParam.Entity(remi),
                        "server" to ActionCardSpecMsgParam.Text("Lumen Labs"),
                        "answer" to ActionCardSpecMsgParam.Text("Tue 10:00"),
                    ),
            )
        val answeredMoreFrom =
            ActionCardSpecMsg(
                key = "actionCard.question.answeredMoreFrom",
                text = answeredMoreFromText,
                params =
                    mapOf(
                        "user" to ActionCardSpecMsgParam.Entity(remi),
                        "server" to ActionCardSpecMsgParam.Text("Lumen Labs"),
                        "answer" to ActionCardSpecMsgParam.Text("Tue 10:00"),
                        "count" to ActionCardSpecMsgParam.Integer(2),
                    ),
            )
        val wroteFrom =
            ActionCardSpecMsg(
                key = "actionCard.question.wroteLineFrom",
                text = wroteLineFromText,
                params =
                    mapOf(
                        "user" to ActionCardSpecMsgParam.Entity(remi),
                        "server" to ActionCardSpecMsgParam.Text("Lumen Labs"),
                        "text" to ActionCardSpecMsgParam.Text("Fri"),
                    ),
            )
        val skippedFrom =
            ActionCardSpecMsg(
                key = "actionCard.question.skippedLineFrom",
                text = skippedLineFromText,
                params =
                    mapOf(
                        "user" to ActionCardSpecMsgParam.Entity(remi),
                        "server" to ActionCardSpecMsgParam.Text("Lumen Labs"),
                    ),
            )

        assertEquals(ACTION_CARD_SPEC_LOCALES.toSet(), answeredLineFromText.keys)
        for (locale in ACTION_CARD_SPEC_LOCALES) {
            val ctx = unknownUserCtx(locale)
            for (render in listOf(::actionCardMsgText, ::actionCardMsgRichText)) {
                val answeredStyled = render(answeredFrom, ctx)
                assertTrue("remi" in answeredStyled.text && "Lumen Labs" in answeredStyled.text && "Tue 10:00" in answeredStyled.text, "$locale: ${answeredStyled.text}")
                assertEquals(
                    listOf("Tue 10:00"),
                    answeredStyled.spanStyles.filter { it.item.fontWeight == FontWeight.SemiBold }.map { answeredStyled.text.substring(it.start, it.end) },
                    "$locale: only answer bold in answeredLineFrom",
                )
                assertEquals(1, answeredStyled.spanStyles.size, "$locale: user and server stay plain in answeredLineFrom")

                val moreStyled = render(answeredMoreFrom, ctx)
                assertTrue("remi" in moreStyled.text && "Lumen Labs" in moreStyled.text && "Tue 10:00" in moreStyled.text && "2" in moreStyled.text, "$locale: ${moreStyled.text}")
                assertEquals(
                    listOf("Tue 10:00"),
                    moreStyled.spanStyles.filter { it.item.fontWeight == FontWeight.SemiBold }.map { moreStyled.text.substring(it.start, it.end) },
                    "$locale: only answer bold in answeredMoreFrom",
                )
                assertEquals(1, moreStyled.spanStyles.size, "$locale: user, server, and count stay plain in answeredMoreFrom")

                val wroteStyled = render(wroteFrom, ctx)
                assertTrue("remi" in wroteStyled.text && "Lumen Labs" in wroteStyled.text && "Fri" in wroteStyled.text, "$locale: ${wroteStyled.text}")
                assertTrue(wroteStyled.spanStyles.isEmpty(), "$locale: wroteLineFrom stays plain")

                val skippedStyled = render(skippedFrom, ctx)
                assertTrue("remi" in skippedStyled.text && "Lumen Labs" in skippedStyled.text, "$locale: ${skippedStyled.text}")
                assertTrue(skippedStyled.spanStyles.isEmpty(), "$locale: skippedLineFrom stays plain")
            }
        }

        // Exact English lines match slock#19400 verbatim.
        val enCtx = unknownUserCtx("en")
        assertEquals("remi · from Lumen Labs answered Tue 10:00", actionCardMsgText(answeredFrom, enCtx).text)
        assertEquals("remi · from Lumen Labs answered Tue 10:00 +2", actionCardMsgText(answeredMoreFrom, enCtx).text)
        assertEquals("remi · from Lumen Labs wrote: Fri", actionCardMsgText(wroteFrom, enCtx).text)
        assertEquals("remi · from Lumen Labs didn't answer", actionCardMsgText(skippedFrom, enCtx).text)

        // Even when the server name equals the chosen option, only the {answer} param is semibold.
        val sameWordMsg =
            ActionCardSpecMsg(
                key = "actionCard.question.answeredLineFrom",
                text = mapOf("en" to "{user} · from {server} answered {answer}"),
                params =
                    mapOf(
                        "user" to ActionCardSpecMsgParam.Entity(remi),
                        "server" to ActionCardSpecMsgParam.Text("Lumen"),
                        "answer" to ActionCardSpecMsgParam.Text("Lumen"),
                    ),
            )
        val sameWordStyled = actionCardMsgText(sameWordMsg, enCtx)
        assertEquals("remi · from Lumen answered Lumen", sameWordStyled.text)
        assertEquals(1, sameWordStyled.spanStyles.size)
        val boldSpan = sameWordStyled.spanStyles.single()
        assertEquals(sameWordStyled.text.lastIndexOf("Lumen"), boldSpan.start)
        assertEquals(sameWordStyled.text.length, boldSpan.end)

        // {server} clipping matches slock's clip(server, 80): <=80 unchanged, >80 cut to 79 code points + "…".
        val exact80 = "s".repeat(80)
        assertEquals(exact80, clipActionCardCodePoints(exact80, ACTION_CARD_QUESTION_ANSWER_SERVER_MAX_CODE_POINTS))
        val clipped200 = clipActionCardCodePoints("x".repeat(200), ACTION_CARD_QUESTION_ANSWER_SERVER_MAX_CODE_POINTS)
        assertEquals(80, cardCodePoints(clipped200))
        assertEquals("x".repeat(79) + "…", clipped200)
        val clippedEmoji = clipActionCardCodePoints("🏢".repeat(90), ACTION_CARD_QUESTION_ANSWER_SERVER_MAX_CODE_POINTS)
        assertEquals(80, cardCodePoints(clippedEmoji))
        assertEquals("🏢".repeat(79) + "…", clippedEmoji)

        val longServerMsg =
            ActionCardSpecMsg(
                key = "actionCard.question.answeredLineFrom",
                text = mapOf("en" to "{user} · from {server} answered {answer}"),
                params =
                    mapOf(
                        "user" to ActionCardSpecMsgParam.Entity(remi),
                        "server" to ActionCardSpecMsgParam.Text("x".repeat(200)),
                        "answer" to ActionCardSpecMsgParam.Text("Tue 10:00"),
                    ),
            )
        val longStyled = actionCardMsgText(longServerMsg, enCtx)
        assertEquals("remi · from ${"x".repeat(79)}… answered Tue 10:00", longStyled.text)
        assertEquals(
            listOf("Tue 10:00"),
            longStyled.spanStyles.filter { it.item.fontWeight == FontWeight.SemiBold }.map { longStyled.text.substring(it.start, it.end) },
        )
    }

    @Test
    fun frameRowStrippingExtractsReasonDropsForAndWithoutQuestionRecordHandlesSingleAndMany() {
        val multiCard = ActionCardSpecFixtures.card("question_card")
        assertEquals(
            ActionCardSpecContent.Plain("我在准备本周的部署，开始之前需要你拍板。"),
            multiCard.spec.questionReasonContent(),
        )
        val stripped = multiCard.spec.withoutQuestionFrameRows(singleQuestion = false)
        assertFalse("for" in stripped.elements)
        assertFalse("reason" in stripped.elements)
        assertNull(stripped.questionReasonContent())
        assertTrue(stripped.hasVisibleContent())

        val singleAnswered =
            spec(
                """
                {"catalog":"action-card.v1","icon":"message",
                 "title":{"key":"actionCard.text.raw","text":{"en":"{t}"},"params":{"t":"Which window?"}},
                 "spec":{"root":"root","elements":{
                   "root":{"type":"Stack","props":{},"children":["properties","reason"]},
                   "properties":{"type":"Stack","props":{},"children":["for"]},
                   "for":{"type":"Field","props":{"label":{"key":"actionCard.question.for","text":{"en":"For"}},"value":[{"kind":"user","id":"11111111-1111-4111-8111-111111111111","fallback":"mei"}]}},
                   "reason":{"type":"Stack","props":{"role":"reason"},"children":["reasonLabel","reasonText"]},
                   "reasonLabel":{"type":"Text","props":{"text":{"key":"actionCard.reason","text":{"en":"Reason"}},"tone":"muted"}},
                   "reasonText":{"type":"Text","props":{"text":"Before I schedule it."}}}},
                 "result":{"root":"root","elements":{
                   "root":{"type":"Stack","props":{},"children":["summary"]},
                   "summary":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredLine","text":{"en":"{user} answered {answer}"},"params":{"user":{"kind":"user","id":"11111111-1111-4111-8111-111111111111","fallback":"mei"},"answer":"Tue 10:00"}}}}}}}
                """.trimIndent(),
            )
        assertTrue(singleAnswered.titleIsAgentText())
        assertEquals("Which window?", singleAnswered.singleQuestionText("en"))
        assertEquals(ActionCardSpecContent.Plain("Before I schedule it."), singleAnswered.spec.questionReasonContent())
        assertFalse(singleAnswered.spec.withoutQuestionFrameRows(singleQuestion = true).hasVisibleContent())
        assertNotNull(singleAnswered.result?.questionRecordLine())
        // Single question keeps `summary` in open result so the answer appears once.
        assertTrue(QUESTION_ANSWER_SUMMARY_ID in singleAnswered.result!!.withoutQuestionRecord().elements)

        val manyAnswered =
            spec(
                """
                {"catalog":"action-card.v1","icon":"message",
                 "title":{"key":"actionCard.question.titleMany.other","text":{"en":"{agent} has {count} questions"},"params":{"agent":{"kind":"agent","id":"33333333-3333-4333-8333-333333333333","fallback":"Scout"},"count":2}},
                 "spec":{"root":"root","elements":{"root":{"type":"Stack","props":{},"children":[]}}},
                 "result":{"root":"root","elements":{
                   "root":{"type":"Stack","props":{},"children":["summary","a_window","a_notes"]},
                   "summary":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredMore","text":{"en":"{user} answered {answer} +{count}"},"params":{"user":{"kind":"user","id":"11111111-1111-4111-8111-111111111111","fallback":"mei"},"answer":"Tue 10:00","count":1}}}},
                   "a_window":{"type":"Stack","props":{},"children":["q_window","a_window-0"]},
                   "q_window":{"type":"Text","props":{"text":"Which window?"}},
                   "a_window-0":{"type":"Text","props":{"text":{"key":"actionCard.question.answeredLine","text":{"en":"{user} answered {answer}"},"params":{"user":{"kind":"user","id":"11111111-1111-4111-8111-111111111111","fallback":"mei"},"answer":"Tue 10:00"}}}},
                   "a_notes":{"type":"Stack","props":{},"children":["q_notes","a_notes-0"]},
                   "q_notes":{"type":"Text","props":{"text":"Anything else?"}},
                   "a_notes-0":{"type":"Text","props":{"text":{"key":"actionCard.question.wroteLine","text":{"en":"{user} wrote: {text}"},"params":{"user":{"kind":"user","id":"11111111-1111-4111-8111-111111111111","fallback":"mei"},"text":"Use the company card."}}}}}}}
                """.trimIndent(),
            )
        assertNotNull(manyAnswered.result?.questionRecordLine())
        val openMany = manyAnswered.result!!.withoutQuestionRecord()
        assertFalse(QUESTION_ANSWER_SUMMARY_ID in openMany.elements, "multi-question open body drops summary")
        assertTrue("a_window" in openMany.elements && "a_notes" in openMany.elements)
    }
}
