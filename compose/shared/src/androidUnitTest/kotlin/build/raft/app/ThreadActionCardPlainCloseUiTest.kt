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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import build.raft.app.data.ActionCardCloseOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.thread.ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG
import build.raft.app.thread.ACTION_CARD_QUESTION_CLOSE_UNDO_ROW_TAG
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.QUESTION_SUBMIT_UNDO_MS
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecIntent
import build.raft.app.thread.ThreadActionCardSpecPress
import build.raft.app.thread.ThreadActionCardSpecState
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.dispatch
import build.raft.app.thread.threadActionCardSpecPress
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A plain card's Close (the server's `withPlainCardClose`: `kind: close`, label key
 * `actionCard.verb.closeCard`) drawn as the question card's header `×` (raft-design #1669,
 * #triage:#839): tapping it shows "Closed · Undo" for 1.5 s and sends nothing meanwhile; Undo sends
 * nothing ever; leaving the conversation or the app going to the background sends it at once.
 * Another `close` (an invite card's Not now) and a request card's Close stay in the button row.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadActionCardPlainCloseUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val undoMs = QUESTION_SUBMIT_UNDO_MS
    private val nowMillis = 1_794_218_580_000L // 2026-11-09 10:03 UTC

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    private fun specJson(closeKey: String = "actionCard.verb.closeCard", closeLabel: String = "Close") =
        """
        {"catalog":"action-card.v1","icon":"hash","title":{"key":"actionCard.test.t","text":{"en":"Create channel #launch"}},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{"direction":"column"},"children":["t","actions"]},
           "t":{"type":"Text","props":{"text":"Where we plan the launch."}},
           "actions":{"type":"Stack","props":{"direction":"row","wrap":true,"role":"actions"},"children":["go","closeCard"]},
           "go":{"type":"Button","props":{"label":{"key":"actionCard.verb.createChannel","text":{"en":"Create channel"}},"emphasis":"primary","action":{"kind":"execute"}}},
           "closeCard":{"type":"Button","props":{"label":{"key":"$closeKey","text":{"en":"$closeLabel"}},"emphasis":"secondary","action":{"kind":"close"}}}
         }}}
        """.trimIndent()

    private fun plainCard(state: String = "prepared", closeKey: String = "actionCard.verb.closeCard", closeLabel: String = "Close") =
        ThreadActionCard(
            type = "channel:create",
            state = state,
            name = "launch",
            sourceServerId = "s-1",
            presentationCardJson = specJson(closeKey, closeLabel),
        )

    private fun store(closeCalls: MutableList<String>, closed: ThreadActionCard? = null, applyCard: (ThreadActionCard) -> Unit = {}) =
        ThreadActionCardSpecStore(
            scope = CoroutineScope(Dispatchers.Unconfined),
            execute = { _, _, _ -> error("not used") },
            closeActionCard = { messageId, _ ->
                closeCalls += messageId
                DataResult.Content(ActionCardCloseOutcome.Closed(closed))
            },
            applyCard = { _, next -> applyCard(next) },
            nowMillis = { nowMillis },
        )

    /** Mounts the card as ThreadMessageCard does: a tapped Button goes through [threadActionCardSpecPress] to the store. */
    private fun ComposeUiTest.mountCard(
        cardState: () -> ThreadActionCard,
        store: ThreadActionCardSpecStore,
        visible: () -> Boolean = { true },
        owner: LifecycleOwner? = null,
        hostState: StateFlow<ThreadActionCardSpecState> = store.state,
    ) {
        val timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = raftEpochDayForDate(2026, 11, 9), nowEpochMillis = nowMillis)
        setContent {
            val lifecycleOwner = owner ?: LocalLifecycleOwner.current
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                if (!visible()) return@CompositionLocalProvider
                val current = cardState()
                val spec = assertNotNull(current.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES))
                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(
                        LocalThreadActionCardSpecHost provides
                            ThreadActionCardSpecHost(state = hostState, onIntent = store::dispatch, viewerUserId = "u-maya"),
                        LocalThreadViewerServerId provides "s-1",
                        LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
                    ) {
                        ThreadActionCardSpecView(
                            messageId = "m-plain",
                            card = current,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = null,
                            onAction = { elementId ->
                                if (threadActionCardSpecPress(current, spec, elementId, "s-1") == ThreadActionCardSpecPress.Store) {
                                    store.dispatch(ThreadActionCardSpecIntent.Press("m-plain", elementId, current, spec))
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    @Test
    fun closeCardIsTheHeaderXAndOtherClosesStayInTheRow() = runRobolectricComposeUiTest {
        var current by mutableStateOf(plainCard())
        mountCard(cardState = { current }, store = store(mutableListOf()))

        // The plain card's Close: the header × named Close, no Close button in the row.
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertExists().assertIsEnabled()
        onNodeWithContentDescription("Close").assertExists()
        onNodeWithText("Close").assertDoesNotExist()
        onNodeWithText("Create channel").assertIsEnabled()

        // Another close (an invite card's Not now) stays in the row, no ×.
        current = plainCard(closeKey = "actionCard.inviteExternal.decline", closeLabel = "Not now")
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertDoesNotExist()
        onNodeWithText("Not now").assertExists()

        // A close labelled Close under a key this build does not know stays in the row too.
        current = plainCard(closeKey = "actionCard.verb.somethingNew")
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertDoesNotExist()
        onNodeWithText("Close").assertExists()

        // A request card has its own refusal: no ×, its close stays in the row.
        current = plainCard().copy(type = "request:prepare", questionAddresseeUserId = "u-maya")
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertDoesNotExist()
        onNodeWithText("Close").assertExists()

        // An ended card has no ×.
        for (state in listOf("executed", "closed", "expired", "withdrawn")) {
            current = plainCard(state = state)
            waitForIdle()
            onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun tapWaitsOneAndAHalfSecondsWithUndoAndUndoSendsNothing() = runRobolectricComposeUiTest {
        val closeCalls = mutableListOf<String>()
        var current by mutableStateOf(plainCard())
        val store = store(closeCalls, closed = plainCard(state = "closed")) { current = it }
        mainClock.autoAdvance = false
        mountCard(cardState = { current }, store = store)
        advance(50)

        // Tap × -> "Closed · Undo" in its place, the row's buttons wait, nothing sent.
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).performClick()
        advance(50)
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_UNDO_ROW_TAG).assertExists()
        onNodeWithText("Closed").assertExists()
        onNodeWithText("Create channel").assertIsNotEnabled()
        advance(undoMs - 150)
        assertEquals(emptyList(), closeCalls, "nothing sent during the Undo window")

        // Undo -> the open card with its ×, nothing sent, ever.
        onNodeWithText("Undo").performClick()
        advance(50)
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_UNDO_ROW_TAG).assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertExists().assertIsEnabled()
        onNodeWithText("Create channel").assertIsEnabled()
        advance(undoMs * 3)
        assertEquals(emptyList(), closeCalls, "an undone close is never sent")

        // Tap again and wait the window out -> one close, the card settles as closed.
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).performClick()
        advance(undoMs - 100)
        assertEquals(emptyList(), closeCalls, "still waiting before 1.5 s")
        advance(200)
        assertEquals(listOf("m-plain"), closeCalls)
        advance(undoMs * 3)
        assertEquals(1, closeCalls.size, "sent once")
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertDoesNotExist()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_UNDO_ROW_TAG).assertDoesNotExist()
    }

    @Test
    fun leavingTheConversationWhileCloseWaitsSendsItAtOnce() = runRobolectricComposeUiTest {
        val closeCalls = mutableListOf<String>()
        var visible by mutableStateOf(true)
        mainClock.autoAdvance = false
        mountCard(cardState = { plainCard() }, store = store(closeCalls), visible = { visible })
        advance(50)

        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).performClick()
        advance(200)
        assertEquals(emptyList(), closeCalls)

        visible = false
        advance(50)
        assertEquals(listOf("m-plain"), closeCalls)
        advance(undoMs * 3)
        assertEquals(1, closeCalls.size, "sent once")
    }

    @Test
    fun goingToTheBackgroundWhileCloseWaitsSendsItAtOnce() = runRobolectricComposeUiTest {
        val closeCalls = mutableListOf<String>()
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        mainClock.autoAdvance = false
        mountCard(cardState = { plainCard() }, store = store(closeCalls), owner = owner)
        advance(50)

        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).performClick()
        advance(200)
        assertEquals(emptyList(), closeCalls)

        // ON_STOP (the app goes to the background) -> sent now, not after the window.
        runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        advance(50)
        assertEquals(listOf("m-plain"), closeCalls)
        advance(undoMs * 3)
        assertEquals(1, closeCalls.size, "sent once")
    }

    @Test
    fun whileAnotherPressOnTheCardRunsTheXStaysButIsDisabled() = runRobolectricComposeUiTest {
        val closeCalls = mutableListOf<String>()
        val hostState = MutableStateFlow(ThreadActionCardSpecState(busy = mapOf("m-plain" to "go")))
        mountCard(cardState = { plainCard() }, store = store(closeCalls), hostState = hostState)

        // Create channel's request is on its way: the × is still in the header, not pressable.
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertExists()
        onNodeWithContentDescription("Close").assertIsNotEnabled()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_UNDO_ROW_TAG).assertDoesNotExist()
        assertEquals(emptyList(), closeCalls)

        // Once it is done, the × can be pressed again.
        hostState.value = ThreadActionCardSpecState()
        waitForIdle()
        onNodeWithContentDescription("Close").assertIsEnabled()
    }

    @Test
    fun aFrozenCardKeepsItsXDisabledAndSendsNothing() = runRobolectricComposeUiTest {
        val closeCalls = mutableListOf<String>()
        var current by mutableStateOf(plainCard(state = "frozen"))
        mountCard(cardState = { current }, store = store(closeCalls))

        // Frozen by a membership change: the × stays in the header, greyed like the other buttons.
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).assertExists()
        onNodeWithContentDescription("Close").assertIsNotEnabled()
        onNodeWithText("Create channel").assertIsNotEnabled()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG).performClick()
        waitForIdle()
        onNodeWithTag(ACTION_CARD_QUESTION_CLOSE_UNDO_ROW_TAG).assertDoesNotExist()
        assertEquals(emptyList(), closeCalls)

        // Prepared again: pressable.
        current = plainCard()
        waitForIdle()
        onNodeWithContentDescription("Close").assertIsEnabled()
    }
}
