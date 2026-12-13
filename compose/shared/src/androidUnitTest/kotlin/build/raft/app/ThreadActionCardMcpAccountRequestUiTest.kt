package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AppLocale
import build.raft.app.data.ConnectMcpActionCardType
import build.raft.app.data.DataResult
import build.raft.app.data.MCP_ACCOUNT_REQUEST_APP_DISABLED_CODE
import build.raft.app.data.McpAccountKind
import build.raft.app.data.McpAccountRequestAccount
import build.raft.app.data.McpAccountRequestAgentOwner
import build.raft.app.data.McpAccountRequestAgentRef
import build.raft.app.data.McpAccountRequestAnswerKind
import build.raft.app.data.McpAccountRequestAppRef
import build.raft.app.data.McpAccountRequestCallResult
import build.raft.app.data.McpAccountRequestSubject
import build.raft.app.data.McpAccountRequestUseOutcome
import build.raft.app.data.McpAccountRequestView
import build.raft.app.data.McpCardAccountChoice
import build.raft.app.data.McpConnectionAuthorizationView
import build.raft.app.data.McpOAuthAttemptResult
import build.raft.app.data.McpOAuthStartResult
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.QUESTION_SUBMIT_UNDO_MS
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardMcpAccountRequestConfirmBodyTag
import build.raft.app.thread.ThreadActionCardMcpAccountRequestConfirmSheetTag
import build.raft.app.thread.ThreadActionCardMcpAccountRequestErrorTag
import build.raft.app.thread.ThreadActionCardMcpAccountRequestLineTag
import build.raft.app.thread.ThreadActionCardMcpAccountRequestNotGivenTag
import build.raft.app.thread.ThreadActionCardMcpAccountRequestNotNowTag
import build.raft.app.thread.ThreadActionCardMcpAccountRequestStopAskingTag
import build.raft.app.thread.ThreadActionCardMcpAccountRequestUndoTag
import build.raft.app.thread.ThreadActionCardMcpAccountRequestUseTag
import build.raft.app.thread.ThreadActionCardMcpModelCardSeamOpenTag
import build.raft.app.thread.ThreadActionCardMcpModelCardSeamTag
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecState
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.ThreadMcpConnectCardHost
import build.raft.app.thread.ThreadMcpConnectFinishOutcome
import build.raft.app.thread.actionCardSpecToRender
import build.raft.app.thread.threadActionCardMcpAccountRequestAccountTag
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for `#wg-apps-ux:#46` (`mobile-08`, addressed
 * `integration:connect_mcp` account-request chat card, parity with `botiverse/slock#17657`).
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp")
class ThreadActionCardMcpAccountRequestUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val originalLocaleType = StringDesc.localeType

    @BeforeTest
    fun useEnglishLocale() {
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = originalLocaleType
    }

    private val nowMillis = 1_795_948_800_000L // 2026-11-29T10:40:00Z
    private val futureDeadline = "2026-11-30T10:40:00.000Z"
    private val pastDeadline = "2026-11-28T10:40:00.000Z"

    private val scoutAgentId = "00000000-0000-4000-8000-000000000001"
    private val avaUserId = "00000000-0000-4000-8000-000000000002"
    private val wendyUserId = "00000000-0000-4000-8000-000000000003"

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    private val names =
        ThreadActionCardNameLookup { kind, id ->
            when {
                kind == ThreadActionCardEntityKind.Agent && id == scoutAgentId -> "Scout"
                kind == ThreadActionCardEntityKind.Human && id == avaUserId -> "Ava"
                kind == ThreadActionCardEntityKind.Human && id == wendyUserId -> "Wendy"
                else -> null
            }
        }

    private val otherSubject =
        McpAccountRequestSubject(
            app = McpAccountRequestAppRef(id = "app-notion", name = "Notion"),
            agent = McpAccountRequestAgentRef(id = scoutAgentId, name = "Scout"),
            agentIsYours = false,
            agentOwner = McpAccountRequestAgentOwner(userId = wendyUserId, displayName = "Wendy"),
        )

    private val ownSubject =
        otherSubject.copy(
            agentIsYours = true,
            agentOwner = McpAccountRequestAgentOwner(userId = avaUserId, displayName = "Ava"),
        )

    private val avaPersonal = McpAccountRequestAccount(connectionId = "conn-1", name = "Notion", label = "ava@acme.com")
    private val avaWork = McpAccountRequestAccount(connectionId = "conn-2", name = "Notion", label = "ava@work.example")

    private fun accountRequestSpecJson(): String =
        """
        {"catalog":"action-card.v1","icon":"plug",
         "title":{"key":"actionCard.mcpAccountRequest.title","text":{"en":"{agent} wants to use your {app} account"},"params":{"agent":{"kind":"agent","id":"$scoutAgentId","fallback":"Scout"},"app":"Notion"}},
         "spec":{"root":"root","elements":{
           "root":{"type":"Stack","props":{"direction":"column","wrap":false},"children":["askedOf"]},
           "askedOf":{"type":"Text","props":{"tone":"muted","text":{"key":"actionCard.mcpAccountRequest.askedOf","text":{"en":"Asked of {person}"},"params":{"person":{"kind":"user","id":"$avaUserId","fallback":"Ava"}}}}}
         }}}
        """.trimIndent()

    private fun accountRequestCard(
        state: String = "prepared",
        expiresAt: String = futureDeadline,
        executedByUserName: String? = null,
    ) = ThreadActionCard(
        type = ConnectMcpActionCardType,
        state = state,
        mcpServerId = "app-notion",
        agentId = scoutAgentId,
        agentName = "Scout",
        sourceServerId = "srv-1",
        questionAddresseeUserId = avaUserId,
        questionAddresseeHandle = "ava",
        expiresAt = expiresAt,
        executedByUserName = executedByUserName,
        presentationCardJson = accountRequestSpecJson(),
    )

    private class FakeAccountRequestHost(
        var onGet: suspend (String) -> McpAccountRequestCallResult<McpAccountRequestView> = {
            McpAccountRequestCallResult.Success(
                McpAccountRequestView(
                    subject =
                        McpAccountRequestSubject(
                            app = McpAccountRequestAppRef("app-notion", "Notion"),
                            agent = McpAccountRequestAgentRef("00000000-0000-4000-8000-000000000001", "Scout"),
                            agentIsYours = true,
                            agentOwner = McpAccountRequestAgentOwner("00000000-0000-4000-8000-000000000002", "Ava"),
                        ),
                    myAnswer = null,
                    account = null,
                    stopAsking = false,
                )
            )
        },
        var onUse: suspend (String, String?, Boolean) -> McpAccountRequestCallResult<McpAccountRequestUseOutcome> = { _, _, _ ->
            McpAccountRequestCallResult.Error(ScreenError(code = "http_500"))
        },
        var onDecline: suspend (String, Boolean) -> McpAccountRequestCallResult<Unit> = { _, _ ->
            McpAccountRequestCallResult.Success(Unit)
        },
        override val supportsNativeOAuthStart: Boolean = false,
    ) : ThreadMcpConnectCardHost {
        var getCalls = 0
        val useCalls = mutableListOf<Pair<String?, Boolean>>()
        val declineCalls = mutableListOf<Boolean>()

        override suspend fun loadAuthorization(appId: String, agentId: String, sourceServerId: String?): DataResult<McpConnectionAuthorizationView> =
            DataResult.Error(ScreenError(code = "unused"))

        override suspend fun grantExistingAccount(
            messageId: String,
            card: ThreadActionCard,
            appId: String,
            agentId: String,
            choice: McpCardAccountChoice.Existing,
        ): DataResult<ThreadMcpConnectFinishOutcome> = DataResult.Error(ScreenError(code = "unused"))

        override suspend fun startNewOAuth(
            messageId: String,
            card: ThreadActionCard,
            appId: String,
            agentId: String,
            kind: McpAccountKind,
            connectionName: String,
        ): DataResult<McpOAuthStartResult> = DataResult.Error(ScreenError(code = "unused"))

        override suspend fun pollOAuthAttempt(attemptId: String, sourceServerId: String?): DataResult<McpOAuthAttemptResult> =
            DataResult.Error(ScreenError(code = "unused"))

        override suspend fun finishOAuthSignIn(
            messageId: String,
            card: ThreadActionCard,
            appId: String,
            agentId: String,
            kind: McpAccountKind,
        ): DataResult<ThreadMcpConnectFinishOutcome> = DataResult.Error(ScreenError(code = "unused"))

        override fun openAuthorizationUrl(url: String) = Unit

        override suspend fun getAccountRequest(
            messageId: String,
            sourceServerId: String?,
        ): McpAccountRequestCallResult<McpAccountRequestView> {
            getCalls++
            return onGet(messageId)
        }

        override suspend fun useAccountRequest(
            messageId: String,
            connectionId: String?,
            confirmed: Boolean,
            sourceServerId: String?,
        ): McpAccountRequestCallResult<McpAccountRequestUseOutcome> {
            useCalls += connectionId to confirmed
            return onUse(messageId, connectionId, confirmed)
        }

        override suspend fun declineAccountRequest(
            messageId: String,
            stopAsking: Boolean,
            sourceServerId: String?,
        ): McpAccountRequestCallResult<Unit> {
            declineCalls += stopAsking
            return onDecline(messageId, stopAsking)
        }
    }

    private fun ComposeUiTest.renderAccountRequestCard(
        card: ThreadActionCard,
        viewerUserId: String,
        host: FakeAccountRequestHost,
        blockedReason: ThreadActionCardBlockedReason? = null,
        mcpAccountModelEnabled: Boolean = false,
        onOpenMcpAppAccounts: (String?) -> Unit = {},
        onOpenInWeb: () -> Unit = {},
        onToast: (String) -> Unit = {},
    ) {
        val spec = requireNotNull(card.actionCardSpecToRender(RAFT_APP_ACTION_CARD_CAPABILITIES))
        val timeContext =
            RaftTimeContext(
                nowEpochMillis = nowMillis,
                todayEpochDay = raftEpochDayForDate(2026, 11, 29),
                localOffsetMinutes = 0,
            )
        val specHost =
            ThreadActionCardSpecHost(
                state = MutableStateFlow(ThreadActionCardSpecState()),
                viewerUserId = viewerUserId,
                evaluateCardAccess = { blockedReason },
                mcpAccountModelEnabled = mcpAccountModelEnabled,
                onOpenMcpAppAccounts = onOpenMcpAppAccounts,
                mcpConnectCardHost = host,
                openInWeb = { onOpenInWeb() },
                onShowToast = onToast,
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(
                    LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
                    LocalThreadViewerServerId provides "srv-1",
                    LocalThreadActionCardNames provides names,
                    LocalThreadActionCardSpecHost provides specHost,
                ) {
                    Column {
                        ThreadActionCardSpecView(
                            messageId = "msg-req-1",
                            card = card,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = "10:40",
                            onAction = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun addresseeOpenCardShowsLineButtonsAndOneTapGrantFoldsAsAnswered() = runRobolectricComposeUiTest {
        var viewAnswer: McpAccountRequestAnswerKind? = null
        var viewAccount: McpAccountRequestAccount? = null
        val host =
            FakeAccountRequestHost(
                onGet = {
                    McpAccountRequestCallResult.Success(
                        McpAccountRequestView(ownSubject, viewAnswer, viewAccount, stopAsking = false)
                    )
                },
                onUse = { _, _, _ ->
                    viewAnswer = McpAccountRequestAnswerKind.Granted
                    viewAccount = avaPersonal
                    McpAccountRequestCallResult.Success(McpAccountRequestUseOutcome.Granted(ownSubject, avaPersonal))
                },
            )
        renderAccountRequestCard(accountRequestCard(), viewerUserId = avaUserId, host = host)

        onNodeWithText("Scout wants to use your Notion account").assertExists()
        onNodeWithText("Asked of Ava", substring = true).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountRequestLineTag).assertExists()
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotNowTag).assertExists()
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).assertExists()

        // Use my account fires immediately (no Undo wait) and folds to Answered + private grant line.
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()

        assertEquals(listOf<Pair<String?, Boolean>>(null to false), host.useCalls)
        onNodeWithText("Answered").assertExists()
        onNodeWithText("You gave Scout your ava@acme.com account").assertExists()
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).assertDoesNotExist()
    }

    @Test
    fun nonAddresseeSeesRewrittenTitleWaitingStatusAndNeverCallsPrivateEndpoint() = runRobolectricComposeUiTest {
        val host = FakeAccountRequestHost()
        renderAccountRequestCard(
            card = accountRequestCard(),
            viewerUserId = wendyUserId,
            host = host,
            blockedReason = ThreadActionCardBlockedReason.McpAccountRequestWaiting("Ava"),
        )

        assertEquals(0, host.getCalls)
        onNodeWithText("Scout wants to use Ava’s Notion account").assertExists()
        // Design B (#proj-raft-ui:#337): "Waiting" in the header, "Waiting on Ava to answer" where the buttons were.
        onNodeWithText("Waiting").assertExists()
        onNodeWithText("Waiting\u00A0on Ava to\u00A0answer").assertExists()
        onNodeWithText("Asked of Ava", substring = true).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotNowTag).assertDoesNotExist()
    }

    @Test
    fun confirmSheetForOtherOwnerAgentShowsOwnerAccountTotalToolsAndSubmitsChoice() = runRobolectricComposeUiTest {
        var viewAnswer: McpAccountRequestAnswerKind? = null
        val host =
            FakeAccountRequestHost(
                onGet = {
                    McpAccountRequestCallResult.Success(
                        McpAccountRequestView(otherSubject, viewAnswer, avaPersonal.takeIf { viewAnswer != null }, stopAsking = false)
                    )
                },
                onUse = { _, connectionId, _ ->
                    if (connectionId == null) {
                        McpAccountRequestCallResult.Success(
                            McpAccountRequestUseOutcome.Confirm(otherSubject, listOf(avaPersonal), toolCount = 14)
                        )
                    } else {
                        viewAnswer = McpAccountRequestAnswerKind.Granted
                        McpAccountRequestCallResult.Success(McpAccountRequestUseOutcome.Granted(otherSubject, avaPersonal))
                    }
                },
            )
        renderAccountRequestCard(accountRequestCard(), viewerUserId = avaUserId, host = host)

        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()

        onNodeWithTag(ThreadActionCardMcpAccountRequestConfirmBodyTag).assertExists()
        onNodeWithText("Let Scout use your Notion account?").assertExists()
        onNodeWithText("Scout belongs to Wendy.").assertExists()
        onNodeWithText("Your account: ava@acme.com").assertExists()
        onNodeWithText("Its 14 tools can all use Notion as you.").assertExists()
        onNodeWithText("You can take it back anytime in Settings › App authorizations.").assertExists()

        // Confirm commit button submits the preselected single account.
        val dialogCommitMatcher =
            hasAnyAncestor(hasTestTag(ThreadActionCardMcpAccountRequestConfirmSheetTag)) and hasText("Use my account") and hasClickAction()
        onNode(dialogCommitMatcher).assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(listOf(null to false, "conn-1" to false), host.useCalls)
        onNodeWithText("Answered").assertExists()
        onNodeWithText("You gave Scout your ava@acme.com account").assertExists()
    }

    @Test
    fun confirmSheetForOwnAgentWithTwoAccountsRequiresSelection() = runRobolectricComposeUiTest {
        var viewAnswer: McpAccountRequestAnswerKind? = null
        var viewAccount: McpAccountRequestAccount? = null
        val host =
            FakeAccountRequestHost(
                onGet = {
                    McpAccountRequestCallResult.Success(
                        McpAccountRequestView(ownSubject, viewAnswer, viewAccount, stopAsking = false)
                    )
                },
                onUse = { _, connectionId, _ ->
                    if (connectionId == null) {
                        McpAccountRequestCallResult.Success(
                            McpAccountRequestUseOutcome.Confirm(ownSubject, listOf(avaPersonal, avaWork), toolCount = 1)
                        )
                    } else {
                        viewAnswer = McpAccountRequestAnswerKind.Granted
                        viewAccount = avaWork
                        McpAccountRequestCallResult.Success(McpAccountRequestUseOutcome.Granted(ownSubject, avaWork))
                    }
                },
            )
        renderAccountRequestCard(accountRequestCard(), viewerUserId = avaUserId, host = host)

        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()

        onNodeWithText("Choose an account for Scout").assertExists()
        onNodeWithText("Its 1 tool can use Notion as you.").assertExists()
        val dialogCommitMatcher =
            hasAnyAncestor(hasTestTag(ThreadActionCardMcpAccountRequestConfirmSheetTag)) and hasText("Use my account") and hasClickAction()
        onNode(dialogCommitMatcher).assertIsNotEnabled()

        onNodeWithTag(threadActionCardMcpAccountRequestAccountTag("conn-2")).performClick()
        waitForIdle()

        onNode(dialogCommitMatcher).assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(listOf(null to false, "conn-2" to false), host.useCalls)
        onNodeWithText("You gave Scout your ava@work.example account").assertExists()
    }

    @Test
    fun confirmSheetWithNoAccountsAndNoOwnerConfirmsThenOpensWebWhenNativeOAuthUnsupported() = runRobolectricComposeUiTest {
        val noOwnerSubject = otherSubject.copy(agentOwner = null)
        var openedInWeb = 0
        val host =
            FakeAccountRequestHost(
                onUse = { _, _, confirmed ->
                    if (!confirmed) {
                        McpAccountRequestCallResult.Success(
                            McpAccountRequestUseOutcome.Confirm(noOwnerSubject, emptyList(), toolCount = 3)
                        )
                    } else {
                        McpAccountRequestCallResult.Success(McpAccountRequestUseOutcome.SignIn(noOwnerSubject))
                    }
                },
                supportsNativeOAuthStart = false,
            )
        renderAccountRequestCard(
            card = accountRequestCard(),
            viewerUserId = avaUserId,
            host = host,
            onOpenInWeb = { openedInWeb++ },
        )

        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()

        onNodeWithText("This agent has no owner on this server.").assertExists()
        onNodeWithText("Sign in with Notion").assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(listOf<Pair<String?, Boolean>>(null to false, null to true), host.useCalls)
        assertEquals(1, openedInWeb)
    }

    @Test
    fun notNowWaitsUndoThenDeclinesAndDontAskAgainSendsStopAsking() = runRobolectricComposeUiTest {
        var viewAnswer: McpAccountRequestAnswerKind? = null
        var stopAskingState = false
        val host =
            FakeAccountRequestHost(
                onGet = {
                    McpAccountRequestCallResult.Success(
                        McpAccountRequestView(ownSubject, viewAnswer, null, stopAsking = stopAskingState)
                    )
                },
                onDecline = { _, stop ->
                    viewAnswer = McpAccountRequestAnswerKind.Declined
                    if (stop) stopAskingState = true
                    McpAccountRequestCallResult.Success(Unit)
                },
            )
        renderAccountRequestCard(accountRequestCard(), viewerUserId = avaUserId, host = host)

        mainClock.autoAdvance = false
        // Tap Not now -> "Skipped" + outline Undo; Undo cancels before sending.
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotNowTag).performClick()
        advance(50L)
        onNodeWithText("Skipped").assertExists()
        onNodeWithTag(ThreadActionCardMcpAccountRequestUndoTag).assertExists().performClick()
        advance(50L)
        advance(QUESTION_SUBMIT_UNDO_MS + 100L)
        assertTrue(host.declineCalls.isEmpty())

        // Tap Not now again and let the 1.5s undo timer elapse.
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotNowTag).performClick()
        advance(50L)
        advance(QUESTION_SUBMIT_UNDO_MS + 100L)
        mainClock.autoAdvance = true
        waitForIdle()

        assertEquals(listOf(false), host.declineCalls)
        onNodeWithText("Answered").assertExists()
        onNodeWithTag(ThreadActionCardMcpAccountRequestStopAskingTag).assertExists()

        // Tapping the inline "Don’t ask again" link sends stopAsking=true.
        onNodeWithText("Don’t ask again").performClick()
        waitForIdle()

        assertEquals(listOf(false, true), host.declineCalls)
        onNodeWithText("Skipped · won’t ask again").assertExists()
    }

    @Test
    fun settledCardShowsAnsweredByToOthersAndExpiredCardHidesButtons() = runRobolectricComposeUiTest {
        val host = FakeAccountRequestHost()
        renderAccountRequestCard(
            card = accountRequestCard(state = "executed", executedByUserName = "Ava"),
            viewerUserId = wendyUserId,
            host = host,
        )

        assertEquals(0, host.getCalls)
        onNodeWithText("Scout wants to use Ava’s Notion account").assertExists()
        onNodeWithText("Answered").assertExists()
        onNodeWithText("Answered by Ava\u00A0·\u00A010:40").assertExists()
    }

    @Test
    fun pastDeadlineRendersExpiredAnd410TransitionsOpenCardToExpired() = runRobolectricComposeUiTest {
        val host =
            FakeAccountRequestHost(
                onUse = { _, _, _ -> McpAccountRequestCallResult.Expired },
            )
        renderAccountRequestCard(accountRequestCard(), viewerUserId = avaUserId, host = host)

        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()

        onNodeWithText("Expired").assertExists()
        onNodeWithText("This request has expired").assertExists()
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).assertDoesNotExist()
    }

    @Test
    fun pastDeadlineDeclinedCardHidesDontAskAgainLink() = runRobolectricComposeUiTest {
        val host =
            FakeAccountRequestHost(
                onGet = {
                    McpAccountRequestCallResult.Success(
                        McpAccountRequestView(ownSubject, McpAccountRequestAnswerKind.Declined, null, stopAsking = false)
                    )
                },
            )
        renderAccountRequestCard(
            card = accountRequestCard(state = "executed", expiresAt = pastDeadline, executedByUserName = "Ava"),
            viewerUserId = avaUserId,
            host = host,
        )

        onNodeWithText("Answered").assertExists()
        onNodeWithText("Skipped").assertExists()
        onNodeWithTag(ThreadActionCardMcpAccountRequestStopAskingTag).assertDoesNotExist()
    }

    @Test
    fun conflictAppDisabledShowsLocalizedWordsAnd404RemovesButtons() = runRobolectricComposeUiTest {
        var nextUse: McpAccountRequestCallResult<McpAccountRequestUseOutcome> =
            McpAccountRequestCallResult.Conflict(
                serverCode = MCP_ACCOUNT_REQUEST_APP_DISABLED_CODE,
                error = ScreenError(code = "http_409", serverCode = MCP_ACCOUNT_REQUEST_APP_DISABLED_CODE, serverMessage = "raw"),
            )
        val host =
            FakeAccountRequestHost(
                onGet = { McpAccountRequestCallResult.Success(McpAccountRequestView(ownSubject, null, null, stopAsking = false)) },
                onUse = { _, _, _ -> nextUse },
            )
        renderAccountRequestCard(accountRequestCard(), viewerUserId = avaUserId, host = host)

        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()
        onNodeWithTag(ThreadActionCardMcpAccountRequestErrorTag).assertExists()
        onNodeWithText("Notion has been turned off").assertExists()

        nextUse = McpAccountRequestCallResult.NotAddressee
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotNowTag).assertDoesNotExist()
    }

    @Test
    fun notGivenFromDirectPressShowsNeutralNoteAndClearsOnNextPress() = runRobolectricComposeUiTest {
        var nextReason = "uses_another_personal_account"
        val host =
            FakeAccountRequestHost(
                onGet = { McpAccountRequestCallResult.Success(McpAccountRequestView(ownSubject, null, null, stopAsking = false)) },
                onUse = { _, _, _ ->
                    McpAccountRequestCallResult.Success(McpAccountRequestUseOutcome.NotGiven(ownSubject, nextReason))
                },
            )
        renderAccountRequestCard(accountRequestCard(), viewerUserId = avaUserId, host = host)

        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()

        onNodeWithTag(ThreadActionCardMcpAccountRequestErrorTag).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotGivenTag).assertExists()
        onNodeWithText("Scout already uses another member’s own account. To give it yours, that member, an admin or Scout’s creator takes it back first.")
            .assertExists()
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).assertIsEnabled()
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotNowTag).assertIsEnabled()

        nextReason = "excluded_by_admin"
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()
        onNodeWithText("An admin excluded Scout from this App.").assertExists()

        nextReason = "unknown_future_reason"
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()
        onNodeWithText("Your account wasn’t given to Scout.").assertExists()

        // Pressing Not now clears the neutral note while waiting for Undo.
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotNowTag).performClick()
        waitForIdle()
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotGivenTag).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountRequestUndoTag).performClick()
        waitForIdle()
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotGivenTag).assertDoesNotExist()
    }

    @Test
    fun notGivenFromConfirmSheetClosesSheetAndShowsNoteOnOpenCard() = runRobolectricComposeUiTest {
        val host =
            FakeAccountRequestHost(
                onGet = { McpAccountRequestCallResult.Success(McpAccountRequestView(otherSubject, null, null, stopAsking = false)) },
                onUse = { _, connectionId, _ ->
                    if (connectionId == null) {
                        McpAccountRequestCallResult.Success(
                            McpAccountRequestUseOutcome.Confirm(
                                subject = otherSubject,
                                accounts = listOf(avaPersonal, avaWork),
                                toolCount = 4,
                            )
                        )
                    } else {
                        McpAccountRequestCallResult.Success(
                            McpAccountRequestUseOutcome.NotGiven(otherSubject, "app_off_for_agent")
                        )
                    }
                },
            )
        renderAccountRequestCard(accountRequestCard(), viewerUserId = avaUserId, host = host)

        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).performClick()
        waitForIdle()
        onNodeWithTag(ThreadActionCardMcpAccountRequestConfirmSheetTag).assertExists()

        onNodeWithTag(threadActionCardMcpAccountRequestAccountTag(avaPersonal.connectionId)).performClick()
        waitForIdle()
        onNode(
            hasText("Use my account") and
                hasClickAction() and
                hasAnyAncestor(hasTestTag(ThreadActionCardMcpAccountRequestConfirmSheetTag))
        ).performClick()
        waitForIdle()

        onNodeWithTag(ThreadActionCardMcpAccountRequestConfirmSheetTag).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountRequestErrorTag).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotGivenTag).assertExists()
        onNodeWithText("Scout doesn’t have this App turned on.").assertExists()
    }

    @Test
    fun mcpAccountModelReplacesAddressedRequestCardWithRetiredSeam() = runRobolectricComposeUiTest {
        val openedApps = mutableListOf<String?>()
        val host = FakeAccountRequestHost()
        renderAccountRequestCard(
            card = accountRequestCard(),
            viewerUserId = avaUserId,
            host = host,
            mcpAccountModelEnabled = true,
            onOpenMcpAppAccounts = { openedApps += it },
        )

        assertEquals(0, host.getCalls)
        onNodeWithTag(ThreadActionCardMcpAccountRequestUseTag).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountRequestNotNowTag).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpModelCardSeamTag).assertExists()
        onNodeWithTag(ThreadActionCardMcpModelCardSeamOpenTag).performClick()
        waitForIdle()
        assertEquals(listOf<String?>("app-notion"), openedApps)
    }
}
