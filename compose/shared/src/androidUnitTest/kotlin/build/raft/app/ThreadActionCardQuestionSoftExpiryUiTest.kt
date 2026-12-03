package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.ActionCardCloseOutcome
import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.ExecuteActionFormBody
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardClosedBy
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.Res
import build.raft.app.resources.StringDesc
import build.raft.app.resources.action_card_question_past_deadline_line
import build.raft.app.resources.action_card_question_wait_days_one
import build.raft.app.resources.format
import build.raft.app.resources.resolve
import build.raft.app.thread.ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG
import build.raft.app.thread.ACTION_CARD_QUESTION_PAST_DEADLINE_TAG
import build.raft.app.thread.ACTION_CARD_QUESTION_STATUS_TAG
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.QUESTION_CHOICE_PICK_HIGHLIGHT_MS
import build.raft.app.thread.QUESTION_SUBMIT_UNDO_MS
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecState
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.dispatch
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * UI behavior for soft-expiry on `question:ask` cards (botiverse/slock #18039 / `#triage:#763`):
 * - `prepared` `question:ask` past `expiresAt` shows `"Expired"` and the past-deadline line while
 *   keeping answer options and close (`×`) enabled on both SlimCard (B) and ButtonRow (C).
 * - Another viewer sees `"Expired"`, the past-deadline line, and `"Waiting on Maya to answer"`.
 * - Stored `state == "expired"` `question:ask` stays hard-ended (no past-deadline line, controls hidden).
 * - Non-`question:ask` cards past `expiresAt` remain hard-ended (buttons hidden).
 * - All 8 locales match `slock#18039` `actionCard.question.pastDeadlineLine`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadActionCardQuestionSoftExpiryUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val originalLocaleType = StringDesc.localeType

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = originalLocaleType
    }

    private val nowMillis = 1_794_218_580_000L // 2026-11-09 10:03 UTC
    private val pastExpiresAt = "2026-11-09T09:03:00.000Z" // 1 hour ago
    private val names =
        ThreadActionCardNameLookup { kind, id ->
            when {
                kind == ThreadActionCardEntityKind.Human && id == "u-maya" -> "Maya"
                kind == ThreadActionCardEntityKind.Human && id == "u-ada" -> "Ada"
                else -> null
            }
        }

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    private fun slimQuestionCard(
        state: String = "prepared",
        expiresAt: String? = pastExpiresAt,
        expiresInMinutes: Int? = 1_440,
        answererCanClose: Boolean = true,
    ): ThreadActionCard {
        val fiveOptions = listOf("Fix all 4 on a branch", "One at a time", "Just list them", "Skip for now", "Ask Ada first")
        return ThreadActionCard(
            type = "question:ask",
            state = state,
            confirmationVersion = 3,
            presentationCardJson = ActionCardSpecFixtures.questionCardJson(options = fiveOptions),
            expiresAt = expiresAt,
            questionExpiresInMinutes = expiresInMinutes,
            sourceServerId = "s-1",
            questionAddresseeUserId = "u-maya",
            questionAddresseeHandle = "maya",
            questions = listOf(ThreadActionCardQuestion("single", 5)),
            answererCanClose = answererCanClose,
        )
    }

    private fun buttonRowQuestionCard(
        state: String = "prepared",
        expiresAt: String? = pastExpiresAt,
        expiresInMinutes: Int? = 1_440,
        answererCanClose: Boolean = true,
    ) = ThreadActionCard(
        type = "question:ask",
        state = state,
        confirmationVersion = 3,
        presentationCardJson = ActionCardSpecFixtures.questionCardJson(),
        expiresAt = expiresAt,
        questionExpiresInMinutes = expiresInMinutes,
        sourceServerId = "s-1",
        questionAddresseeUserId = "u-maya",
        questionAddresseeHandle = "maya",
        questions = listOf(ThreadActionCardQuestion("single", 3)),
        answererCanClose = answererCanClose,
    )

    private fun ComposeUiTest.mountCard(
        cardState: () -> ThreadActionCard,
        viewer: () -> String = { "u-maya" },
        store: ThreadActionCardSpecStore? = null,
    ) {
        val timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = raftEpochDayForDate(2026, 11, 9), nowEpochMillis = nowMillis)
        setContent {
            val current = cardState()
            val spec = assertNotNull(current.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES))
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(
                    LocalThreadActionCardSpecHost provides
                        ThreadActionCardSpecHost(
                            state = store?.state ?: MutableStateFlow(ThreadActionCardSpecState()),
                            onIntent = store?.let { it::dispatch } ?: {},
                            viewerUserId = viewer(),
                        ),
                    LocalThreadViewerServerId provides "s-1",
                    LocalThreadActionCardNames provides names,
                    LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
                ) {
                    ThreadActionCardSpecView(
                        messageId = "m-q",
                        card = current,
                        spec = spec,
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        askerName = "Scout",
                        onAction = {},
                    )
                }
            }
        }
    }

    @Test
    fun slimQuestionCardPastDeadlineShowsExpiredBadgeAndPastDeadlineLineWhileStayingAnswerableAndCloseable() = runRobolectricComposeUiTest {
        StringDesc.localeType = StringDesc.LocaleType.Custom("en")
        var current by mutableStateOf(slimQuestionCard())
        var viewer by mutableStateOf("u-maya")
        mountCard(cardState = { current }, viewer = { viewer })
        waitForIdle()

        // Viewer asked: Expired status, asking line + past-deadline line, inline options enabled, × close enabled.
        onNodeWithText("Expired", useUnmergedTree = true).assertExists()
        onNodeWithText("Scout is asking you", useUnmergedTree = true).assertExists()
        onNodeWithTag(ACTION_CARD_QUESTION_PAST_DEADLINE_TAG, useUnmergedTree = true).assertExists()
        onNodeWithText(
            "No answer within 1 day. It can still be answered, and Scout will get the answer.",
            useUnmergedTree = true,
        ).assertExists()
        onNodeWithText("Fix all 4 on a branch").assertExists().assertIsEnabled()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertExists().assertIsEnabled()

        // Another viewer: Expired status, past-deadline line, "Waiting on Maya to answer" row, options disabled, no ×.
        viewer = "u-ada"
        waitForIdle()
        onNodeWithText("Expired", useUnmergedTree = true).assertExists()
        onNodeWithTag(ACTION_CARD_QUESTION_PAST_DEADLINE_TAG, useUnmergedTree = true).assertExists()
        onNodeWithText("Waiting on Maya to answer", substring = true, useUnmergedTree = true).assertExists()
        onNodeWithText("Fix all 4 on a branch").assertExists().assertIsNotEnabled()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertDoesNotExist()

        // Stored state == "expired": hard-ended, no past-deadline line, shows ended line, options and × hidden.
        viewer = "u-maya"
        current = slimQuestionCard(state = "expired")
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_PAST_DEADLINE_TAG, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Maya didn't answer within 1 day. Scout was told.", useUnmergedTree = true).assertExists()
        onNodeWithText("Fix all 4 on a branch", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertDoesNotExist()
    }

    @Test
    fun buttonRowQuestionCardPastDeadlineShowsExpiredAllowsLateAnswerAndCloseWhileNonQuestionHardEnds() = runRobolectricComposeUiTest {
        StringDesc.localeType = StringDesc.LocaleType.Custom("en")
        val executeCalls = mutableListOf<Pair<String, ExecuteActionFormBody?>>()
        val closeCalls = mutableListOf<String>()
        var current by mutableStateOf(buttonRowQuestionCard())
        val answered =
            buttonRowQuestionCard(state = "executed", answererCanClose = false)
                .copy(
                    presentationCardJson = ActionCardSpecFixtures.questionCardAnsweredJson(),
                    executedByUserName = "Maya",
                )
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Unconfined),
                execute = { messageId, _, form ->
                    executeCalls += messageId to form
                    DataResult.Content(ActionCardExecuteOutcome.Executed(answered))
                },
                closeQuestion = { messageId, _ ->
                    closeCalls += messageId
                    DataResult.Content(
                        ActionCardCloseOutcome.Closed(
                            buttonRowQuestionCard(state = "expired", answererCanClose = false)
                                .copy(closedAt = "2026-11-09T10:05:00.000Z", closedBy = ThreadActionCardClosedBy("u-maya", "maya")),
                        ),
                    )
                },
                applyCard = { _, next -> current = next },
                nowMillis = { nowMillis },
            )
        mainClock.autoAdvance = false
        mountCard(cardState = { current }, store = store)
        advance(50)

        // ButtonRow past deadline: Expired status, past-deadline line, option buttons enabled, × enabled.
        onNodeWithTag(ACTION_CARD_QUESTION_STATUS_TAG, useUnmergedTree = true).assertExists()
        onNodeWithText("Expired", useUnmergedTree = true).assertExists()
        onNodeWithTag(ACTION_CARD_QUESTION_PAST_DEADLINE_TAG, useUnmergedTree = true).assertExists()
        onNodeWithText("Fix all 4 on a branch").assertExists().assertIsEnabled()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertExists().assertIsEnabled()

        // Tapping an option submits late answer after pick highlight + undo delay.
        onNodeWithText("Fix all 4 on a branch").performClick()
        advance(QUESTION_CHOICE_PICK_HIGHLIGHT_MS + QUESTION_SUBMIT_UNDO_MS + 100)
        assertEquals(1, executeCalls.size)
        assertEquals("m-q", executeCalls.single().first)
        onNodeWithText("Maya answered", substring = true).assertExists()

        // Reset to soft-expired card and verify late close also succeeds.
        current = buttonRowQuestionCard()
        advance(50)
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertExists().performClick()
        advance(QUESTION_SUBMIT_UNDO_MS + 100)
        assertEquals(listOf("m-q"), closeCalls)
        onNodeWithText("Maya closed this question.").assertExists()

        // Non-question card past expiresAt still hard-ends and hides its action button.
        current =
            ThreadActionCard(
                type = "channel:create",
                state = "prepared",
                name = "launch",
                sourceServerId = "s-1",
                expiresAt = pastExpiresAt,
                presentationCardJson = ActionCardSpecFixtures.CHANNEL_CREATE_V6,
            )
        advance(50)
        onNodeWithText("Expired", useUnmergedTree = true).assertExists()
        onNodeWithText("Create channel", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun allEightLocalesMatchSlockPastDeadlineLine() {
        val expected =
            mapOf(
                "en" to "No answer within 1 day. It can still be answered, and Scout will get the answer.",
                "zh-CN" to "1 天 内没有回答。仍可回答，Scout 会收到回答。",
                "zh-TW" to "1 天 內沒有回答。仍可回答，Scout 會收到回答。",
                "ja" to "1 日 以内に回答がありませんでした。まだ回答でき、回答は Scout に届きます。",
                "ko" to "1일 안에 답변이 없었어요. 지금도 답변할 수 있고, 답변은 Scout에게 전달돼요.",
                "es" to "Sin respuesta en 1 día. Aún se puede responder y Scout recibirá la respuesta.",
                "pt-BR" to "Sem resposta em 1 dia. Ainda é possível responder, e Scout receberá a resposta.",
                "ru" to "За 1 день ответа не было. Ответить ещё можно — агент Scout получит ответ.",
            )
        expected.forEach { (tag, expectedLine) ->
            StringDesc.localeType = StringDesc.LocaleType.Custom(tag)
            val oneDay = Res.string.action_card_question_wait_days_one.format(1).resolve()
            assertEquals(
                expectedLine,
                Res.string.action_card_question_past_deadline_line.format(oneDay, "Scout").resolve(),
                "$tag past_deadline_line",
            )
        }
    }
}
