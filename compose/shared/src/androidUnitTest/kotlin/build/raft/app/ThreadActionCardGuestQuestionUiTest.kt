package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.ACTION_CARD_HTTP_STATUS_SERVER_FIELD
import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.DataResult
import build.raft.app.data.ExecuteActionFormBody
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardQuestion
import build.raft.app.data.evaluateThreadActionCardAccess
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecStore
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.preparedRequestAddressedToViewer
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End-to-end UI parity tests for `slock#19391` / `#proj-mobile:#710`: a `question:ask` card's
 * answer buttons are enabled for its named guest addressee (cross-server or local Guest) unless
 * the carrier channel is archived; other addressees, "anyone" cards, and non-question cards stay
 * blocked, and a 403 refusal (when server flag `question_card_guest_answer_v0` is off) surfaces
 * cleanly on the card.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadActionCardGuestQuestionUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val pickMs = 150L
    private val undoMs = 1_500L
    private val nowMillis = 1_794_218_580_000L
    private val expiresAt = "2026-11-16T10:03:00.000Z"
    private val hostServerId = "server-host"
    private val peerServerId = "server-peer"
    private val names =
        ThreadActionCardNameLookup { kind, id ->
            when {
                kind == ThreadActionCardEntityKind.Human && id.equals("u-maya", ignoreCase = true) -> "Maya"
                kind == ThreadActionCardEntityKind.Human && id.equals("u-other", ignoreCase = true) -> "Other Person"
                else -> null
            }
        }

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    private fun questionCard(
        sourceServerId: String? = hostServerId,
        addresseeUserId: String? = "u-maya",
        asksAnyone: Boolean = false,
    ): ThreadActionCard =
        ThreadActionCard(
            type = "question:ask",
            state = "prepared",
            confirmationVersion = 3,
            sourceServerId = sourceServerId,
            targetServerName = "Host Co",
            presentationCardJson = ActionCardSpecFixtures.questionCardJson(),
            expiresAt = expiresAt,
            questionAddresseeUserId = addresseeUserId,
            questionAddresseeHandle = if (addresseeUserId != null) "maya" else null,
            questionAsksAnyone = asksAnyone,
            questions = listOf(ThreadActionCardQuestion("single", 3)),
        )

    private fun ComposeUiTest.renderWithRealAccess(
        card: ThreadActionCard,
        viewerServerId: String,
        viewerUserId: String,
        viewerServerRole: String = "member",
        targetServerRole: String? = null,
        carrierArchived: Boolean = false,
        carrierJoined: Boolean = true,
        store: ThreadActionCardSpecStore,
    ) {
        val spec = assertNotNull(card.actionCardSpecToRender(capabilities = RAFT_APP_ACTION_CARD_CAPABILITIES))
        val timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = raftEpochDayForDate(2026, 11, 9), nowEpochMillis = nowMillis)
        val host =
            ThreadActionCardSpecHost(
                state = store.state,
                onIntent = store::dispatch,
                viewerUserId = viewerUserId,
                viewerServerRole = viewerServerRole,
                evaluateCardAccess = { candidate ->
                    evaluateThreadActionCardAccess(
                        card = candidate,
                        viewerServerId = viewerServerId,
                        viewerUserId = viewerUserId,
                        viewerServerRole = viewerServerRole,
                        carrierArchived = carrierArchived,
                        carrierJoined = carrierJoined,
                        carrierIsDirectMessage = false,
                        carrierIsLounge = false,
                        carrierChannelName = "joint-room",
                        canMigrateAgent = false,
                        migrateAgentName = null,
                        canFederateChannels = false,
                        preparedRequestAddressedToViewer = candidate.preparedRequestAddressedToViewer(viewerUserId),
                        preparedRequestAddresseeName = "Maya",
                        targetServerRole = targetServerRole,
                        carrierIsJoint = true,
                        carrierActiveJointServerIds = setOf(hostServerId, peerServerId),
                    )
                },
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(
                    LocalThreadViewerServerId provides viewerServerId,
                    LocalThreadActionCardSpecHost provides host,
                    LocalThreadActionCardNames provides names,
                    LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
                ) {
                    ThreadActionCardSpecView(
                        messageId = "m-guest-q",
                        card = card,
                        spec = spec,
                        commitEnabled = true,
                        typedPending = false,
                        executedTimeLabel = null,
                        askerName = "Fixer",
                        onAction = {},
                    )
                }
            }
        }
    }

    @Test
    fun crossServerNamedGuestCanTapOptionAndSubmitsAnswerCaseInsensitively() = runRobolectricComposeUiTest {
        val sent = mutableListOf<ExecuteActionFormBody?>()
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Unconfined),
                execute = { _, _, form ->
                    sent += form
                    DataResult.Content(ActionCardExecuteOutcome.Executed(null))
                },
                applyCard = { _, _ -> },
                nowMillis = { nowMillis },
            )
        mainClock.autoAdvance = false
        renderWithRealAccess(
            card = questionCard(sourceServerId = hostServerId, addresseeUserId = "u-maya"),
            viewerServerId = peerServerId,
            viewerUserId = "U-MAYA",
            viewerServerRole = "member",
            targetServerRole = null,
            store = store,
        )
        advance(100)

        onNodeWithText("View only", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Fix all 4 on a branch").assertIsEnabled().performClick()
        advance(pickMs + undoMs + 200)

        assertEquals(
            listOf<ExecuteActionFormBody?>(ExecuteActionFormBody("answers", mapOf("how" to ActionCardFormValue.Choice(listOf("o0"))))),
            sent,
        )
    }

    @Test
    fun sameServerLocalGuestNamedAddresseeCanTapOptionAndSubmitsAnswer() = runRobolectricComposeUiTest {
        val sent = mutableListOf<ExecuteActionFormBody?>()
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Unconfined),
                execute = { _, _, form ->
                    sent += form
                    DataResult.Content(ActionCardExecuteOutcome.Executed(null))
                },
                applyCard = { _, _ -> },
                nowMillis = { nowMillis },
            )
        mainClock.autoAdvance = false
        renderWithRealAccess(
            card = questionCard(sourceServerId = hostServerId, addresseeUserId = "u-maya"),
            viewerServerId = hostServerId,
            viewerUserId = "u-maya",
            viewerServerRole = "guest",
            targetServerRole = "guest",
            carrierJoined = false,
            store = store,
        )
        advance(100)

        onNodeWithText("View only", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("One at a time, ask me each").assertIsEnabled().performClick()
        advance(pickMs + undoMs + 200)

        assertEquals(
            listOf<ExecuteActionFormBody?>(ExecuteActionFormBody("answers", mapOf("how" to ActionCardFormValue.Choice(listOf("o1"))))),
            sent,
        )
    }

    @Test
    fun guestTapRefusedWith403SurfacesServerErrorCleanly() = runRobolectricComposeUiTest {
        val refusalMessage = "A Guest can't answer a question card"
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Unconfined),
                execute = { _, _, _ ->
                    DataResult.Error(
                        ScreenError(
                            code = "action_execute_contract_mismatch",
                            retryable = false,
                            serverMessage = refusalMessage,
                            serverCode = "NOT_ADDRESSEE",
                            serverFields = mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to "403"),
                        ),
                    )
                },
                applyCard = { _, _ -> },
                nowMillis = { nowMillis },
            )
        mainClock.autoAdvance = false
        renderWithRealAccess(
            card = questionCard(sourceServerId = hostServerId, addresseeUserId = "u-maya"),
            viewerServerId = peerServerId,
            viewerUserId = "u-maya",
            viewerServerRole = "member",
            targetServerRole = null,
            store = store,
        )
        advance(100)

        onNodeWithText("Fix all 4 on a branch").assertIsEnabled().performClick()
        advance(pickMs + undoMs + 200)

        onNodeWithText(refusalMessage, substring = true).assertExists()
        onNodeWithText("Fix all 4 on a branch").assertIsEnabled()
    }

    @Test
    fun archivedCarrierBlocksNamedGuestAddressee() = runRobolectricComposeUiTest {
        val sent = mutableListOf<ExecuteActionFormBody?>()
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Unconfined),
                execute = { _, _, form ->
                    sent += form
                    DataResult.Content(ActionCardExecuteOutcome.Executed(null))
                },
                applyCard = { _, _ -> },
                nowMillis = { nowMillis },
            )
        renderWithRealAccess(
            card = questionCard(sourceServerId = hostServerId, addresseeUserId = "u-maya"),
            viewerServerId = peerServerId,
            viewerUserId = "u-maya",
            viewerServerRole = "member",
            targetServerRole = null,
            carrierArchived = true,
            store = store,
        )
        waitForIdle()

        onNodeWithText("View only", useUnmergedTree = true).assertExists()
        onNodeWithText("Fix all 4 on a branch").assertDoesNotExist()
        assertEquals(emptyList(), sent)
    }

    @Test
    fun crossServerGuestStaysBlockedForDifferentAddresseeAndAnyoneCard() = runRobolectricComposeUiTest {
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Unconfined),
                execute = { _, _, _ -> DataResult.Content(ActionCardExecuteOutcome.Executed(null)) },
                applyCard = { _, _ -> },
                nowMillis = { nowMillis },
            )
        renderWithRealAccess(
            card = questionCard(sourceServerId = hostServerId, addresseeUserId = "u-other"),
            viewerServerId = peerServerId,
            viewerUserId = "u-maya",
            viewerServerRole = "member",
            targetServerRole = null,
            store = store,
        )
        waitForIdle()

        onNodeWithText("View only", useUnmergedTree = true).assertExists()
        onNodeWithText("Fix all 4 on a branch").assertDoesNotExist()
    }

    @Test
    fun crossServerGuestStaysBlockedForAnyoneQuestionCard() = runRobolectricComposeUiTest {
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Unconfined),
                execute = { _, _, _ -> DataResult.Content(ActionCardExecuteOutcome.Executed(null)) },
                applyCard = { _, _ -> },
                nowMillis = { nowMillis },
            )
        renderWithRealAccess(
            card = questionCard(sourceServerId = hostServerId, addresseeUserId = null, asksAnyone = true),
            viewerServerId = peerServerId,
            viewerUserId = "u-maya",
            viewerServerRole = "member",
            targetServerRole = null,
            store = store,
        )
        waitForIdle()

        onNodeWithText("View only", useUnmergedTree = true).assertExists()
        onNodeWithText("Fix all 4 on a branch").assertDoesNotExist()
    }

    @Test
    fun nonQuestionActionCardStaysBlockedForNamedGuest() = runRobolectricComposeUiTest {
        val store =
            ThreadActionCardSpecStore(
                scope = CoroutineScope(Dispatchers.Unconfined),
                execute = { _, _, _ -> DataResult.Content(ActionCardExecuteOutcome.Executed(null)) },
                applyCard = { _, _ -> },
                nowMillis = { nowMillis },
            )
        val nonQuestionCard =
            ThreadActionCard(
                type = "channel:create",
                state = "prepared",
                sourceServerId = hostServerId,
                targetServerName = "Host Co",
                questionAddresseeUserId = "u-maya",
                presentationCardJson = ActionCardSpecFixtures.CHANNEL_CREATE_V6,
                expiresAt = expiresAt,
            )
        renderWithRealAccess(
            card = nonQuestionCard,
            viewerServerId = peerServerId,
            viewerUserId = "u-maya",
            viewerServerRole = "member",
            targetServerRole = null,
            store = store,
        )
        waitForIdle()

        onNodeWithText("View only", useUnmergedTree = true).assertExists()
    }
}
