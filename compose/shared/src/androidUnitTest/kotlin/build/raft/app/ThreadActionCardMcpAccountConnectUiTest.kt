package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecMsgParam
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.AppLocale
import build.raft.app.data.CardStack
import build.raft.app.data.CardStackDirection
import build.raft.app.data.CardStackRole
import build.raft.app.data.ConnectMcpActionCardType
import build.raft.app.data.DataResult
import build.raft.app.data.MCP_ACCOUNT_EXISTS_CODE
import build.raft.app.data.McpAccountKind
import build.raft.app.data.McpCardAccountChoice
import build.raft.app.data.McpConnectionAuthorizationView
import build.raft.app.data.McpGiveOutcome
import build.raft.app.data.McpModelAccountAgentRow
import build.raft.app.data.McpModelAccountsCan
import build.raft.app.data.McpModelAccountsView
import build.raft.app.data.McpModelAppProfile
import build.raft.app.data.McpModelCreateAccountResult
import build.raft.app.data.McpModelGivenAgent
import build.raft.app.data.McpModelPersonalAccount
import build.raft.app.data.McpModelUserRef
import build.raft.app.data.McpOAuthAttemptResult
import build.raft.app.data.McpOAuthAttemptStatus
import build.raft.app.data.McpOAuthStartResult
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardBlockedReason
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.McpModelConnectDialogTag
import build.raft.app.thread.McpModelDialogErrorTag
import build.raft.app.thread.McpModelGiveDialogTag
import build.raft.app.thread.McpModelKindSharedTag
import build.raft.app.thread.ThreadActionCardMcpAccountConnectGoneTag
import build.raft.app.thread.ThreadActionCardMcpModelCardSeamTag
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardServerSummary
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadActionCardSpecPress
import build.raft.app.thread.ThreadActionCardSpecState
import build.raft.app.thread.ThreadActionCardSpecView
import build.raft.app.thread.ThreadMcpConnectCardHost
import build.raft.app.thread.ThreadMcpConnectFinishOutcome
import build.raft.app.thread.mcpModelAgentRowTag
import build.raft.app.thread.threadActionCardSpecPress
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
 * Robolectric Compose UI tests for `intent.mcp_account_connect` (`slock#18291`, `#wg-apps-ux:#63`).
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp")
class ThreadActionCardMcpAccountConnectUiTest {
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

    private val appId = "app-linear"
    private val atlasId = "ag-atlas"
    private val junoId = "ag-juno"
    private val viewerId = "u-viewer"
    private val addresseeId = "u-ava"

    private val serverAgents =
        listOf(
            MemberProfile(id = MemberId(atlasId), displayName = "Atlas", handle = "@atlas", kind = MemberKind.Agent),
            MemberProfile(id = MemberId(junoId), displayName = "Juno", handle = "@juno", kind = MemberKind.Agent),
        )

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    private fun connectSpec(appName: String? = "Linear"): ActionCardSpecCard =
        ActionCardSpecCard(
            title =
                ActionCardSpecMsg(
                    key = "actionCard.mcpAccountRequest.title",
                    text = mapOf("en" to if (appName != null) "Atlas wants to use your {app} account" else "Atlas wants to use your account"),
                    params = appName?.let { mapOf("app" to ActionCardSpecMsgParam.Text(it)) },
                ),
            spec =
                ActionCardSpecTree(
                    root = "root",
                    elements =
                        mapOf(
                            "root" to CardStack(children = listOf("summary", "actions")),
                            "summary" to ActionCardSpecDisplayElement.Text(ActionCardSpecContent.Plain("Needs account access")),
                            "actions" to CardStack(direction = CardStackDirection.Row, role = CardStackRole.Actions, children = listOf("connect")),
                            "connect" to
                                ActionCardSpecButton(
                                    label = ActionCardSpecMsg(key = "actionCard.verb.connectMyAccount", text = mapOf("en" to "Connect my account")),
                                    action = ActionCardSpecAction.Open(ActionCardSpecIntent.McpAccountConnect),
                                ),
                        ),
                ),
        )

    private fun card(
        state: String = "prepared",
        executed: Boolean = false,
        mcpServerId: String? = appId,
        agentId: String? = atlasId,
        sourceServerId: String? = "srv-1",
        targetServerName: String? = null,
    ) = ThreadActionCard(
        type = ConnectMcpActionCardType,
        state = if (executed) "executed" else state,
        mcpServerId = mcpServerId,
        agentId = agentId,
        questionAddresseeUserId = addresseeId,
        questionAddresseeHandle = "@ava",
        sourceServerId = sourceServerId,
        targetServerName = targetServerName,
    )

    private fun accountsView(
        membersCanConnect: Boolean = true,
        canConnectPersonal: Boolean = true,
        canConnectShared: Boolean = false,
        mine: McpModelPersonalAccount? = null,
        agentIds: List<String> = listOf(junoId, atlasId),
    ) = McpModelAccountsView(
        appId = appId,
        authMode = "oauth",
        membersCanConnect = membersCanConnect,
        can = McpModelAccountsCan(connectShared = canConnectShared, connectPersonal = canConnectPersonal),
        personal = listOfNotNull(mine),
        agents = agentIds.map { McpModelAccountAgentRow(agentId = it) },
    )

    private class FakeConnectHost(
        var accountsResult: DataResult<McpModelAccountsView>,
        var profileResult: DataResult<McpModelAppProfile> = DataResult.Content(McpModelAppProfile("app-linear", "Linear", null)),
        var createResult: DataResult<McpModelCreateAccountResult> =
            DataResult.Content(McpModelCreateAccountResult.SignInStart("att-1", "https://auth.example/linear")),
        var pollResult: DataResult<McpOAuthAttemptResult> =
            DataResult.Content(McpOAuthAttemptResult("att-1", McpOAuthAttemptStatus.Connected, "c-1", McpGiveOutcome(given = listOf("ag-atlas")))),
        var putAgentsResult: DataResult<McpGiveOutcome> =
            DataResult.Content(McpGiveOutcome(given = listOf("ag-juno", "ag-atlas"))),
        override val supportsNativeOAuthStart: Boolean = true,
    ) : ThreadMcpConnectCardHost {
        var accountsCalls = 0
        var createCalls = mutableListOf<Pair<McpAccountKind, List<String>?>>()
        var putAgentsCalls = mutableListOf<Pair<String, List<String>>>()
        var openedAuthUrls = mutableListOf<String>()

        override val pollIntervalMillis: Long = 50L
        override val pollTimeoutMillis: Long = 5_000L

        override suspend fun loadAuthorization(appId: String, agentId: String, sourceServerId: String?): DataResult<McpConnectionAuthorizationView> =
            DataResult.Error(ScreenError(code = "unused"))

        override suspend fun grantExistingAccount(messageId: String, card: ThreadActionCard, appId: String, agentId: String, choice: McpCardAccountChoice.Existing): DataResult<ThreadMcpConnectFinishOutcome> =
            DataResult.Error(ScreenError(code = "unused"))

        override suspend fun startNewOAuth(messageId: String, card: ThreadActionCard, appId: String, agentId: String, kind: McpAccountKind, connectionName: String): DataResult<McpOAuthStartResult> =
            DataResult.Error(ScreenError(code = "unused"))

        override suspend fun pollOAuthAttempt(attemptId: String, sourceServerId: String?): DataResult<McpOAuthAttemptResult> = pollResult

        override suspend fun finishOAuthSignIn(messageId: String, card: ThreadActionCard, appId: String, agentId: String, kind: McpAccountKind): DataResult<ThreadMcpConnectFinishOutcome> =
            DataResult.Error(ScreenError(code = "unused"))

        override fun openAuthorizationUrl(url: String) {
            openedAuthUrls += url
        }

        override suspend fun getMcpModelAccounts(appId: String, sourceServerId: String?): DataResult<McpModelAccountsView> {
            accountsCalls += 1
            return accountsResult
        }

        override suspend fun getMcpAppProfile(appId: String, sourceServerId: String?): DataResult<McpModelAppProfile> = profileResult

        override suspend fun createMcpModelAccount(appId: String, kind: McpAccountKind, agentIds: List<String>?, add: Boolean, sourceServerId: String?): DataResult<McpModelCreateAccountResult> {
            createCalls += kind to agentIds
            return createResult
        }

        override suspend fun putMcpModelAccountAgents(accountId: String, agentIds: List<String>, sourceServerId: String?): DataResult<McpGiveOutcome> {
            putAgentsCalls += accountId to agentIds
            return putAgentsResult
        }
    }

    private fun ComposeUiTest.mountCard(
        card: ThreadActionCard,
        spec: ActionCardSpecCard = connectSpec(),
        mcpAccountModelEnabled: Boolean = true,
        viewerServerId: String = "srv-1",
        viewerServerRole: String? = "member",
        connectHost: FakeConnectHost? = null,
        cardServerLookup: (String) -> ThreadActionCardServerSummary? = { null },
        evaluateCardAccess: (ThreadActionCard) -> ThreadActionCardBlockedReason? = { null },
        toasts: MutableList<String> = mutableListOf(),
        warningToasts: MutableList<String> = mutableListOf(),
        openedInWeb: MutableList<String> = mutableListOf(),
    ) {
        val specHost =
            ThreadActionCardSpecHost(
                state = MutableStateFlow(ThreadActionCardSpecState()),
                viewerUserId = viewerId,
                viewerServerRole = viewerServerRole,
                mcpAccountModelEnabled = mcpAccountModelEnabled,
                mcpConnectCardHost = connectHost,
                cardServerLookup = cardServerLookup,
                serverAgentsProvider = { serverAgents },
                evaluateCardAccess = evaluateCardAccess,
                openInWeb = { openedInWeb += it },
                onShowToast = { toasts += it },
                onShowWarningToast = { warningToasts += it },
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                CompositionLocalProvider(
                    LocalThreadActionCardSpecHost provides specHost,
                    LocalThreadActionCardNames provides ThreadActionCardNameLookup { _, _ -> null },
                    LocalThreadViewerServerId provides viewerServerId,
                ) {
                    Column {
                        ThreadActionCardSpecView(
                            messageId = "msg-1",
                            card = card,
                            spec = spec,
                            commitEnabled = true,
                            typedPending = false,
                            executedTimeLabel = null,
                            onAction = { elementId ->
                                if (threadActionCardSpecPress(card, spec, elementId, viewerServerId) == ThreadActionCardSpecPress.OpenInWeb) {
                                    specHost.openInWeb("msg-1")
                                }
                            },
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun hidesButtonWhenFlagOffOrCardFinished() = runRobolectricComposeUiTest {
        mountCard(card = card(), mcpAccountModelEnabled = false)
        onNodeWithText("Connect my account").assertDoesNotExist()
        onNodeWithText("Open in web").assertDoesNotExist()
    }

    @Test
    fun hidesButtonWhenCardExecuted() = runRobolectricComposeUiTest {
        mountCard(card = card(executed = true), mcpAccountModelEnabled = true)
        onNodeWithText("Connect my account").assertDoesNotExist()
    }

    @Test
    fun opensConnectDialogCompletesOAuthAndToastsOutcomeWithoutSeam() = runRobolectricComposeUiTest {
        val host = FakeConnectHost(accountsResult = DataResult.Content(accountsView()))
        val toasts = mutableListOf<String>()
        mountCard(
            card = card(),
            connectHost = host,
            evaluateCardAccess = { ThreadActionCardBlockedReason.McpAccountRequestWaiting("Ava") },
            toasts = toasts,
        )
        onNodeWithTag(ThreadActionCardMcpModelCardSeamTag).assertDoesNotExist()
        onNodeWithText("Connect my account").assertIsEnabled().performClick()
        waitForIdle()

        onNodeWithTag(McpModelConnectDialogTag).assertIsDisplayed()
        onNodeWithText("Connect a Linear account").assertIsDisplayed()
        onNodeWithTag(mcpModelAgentRowTag(atlasId)).assertIsDisplayed()
        onNodeWithText("Sign in with Linear").assertIsEnabled().performClick()
        advance(100L)

        assertEquals<List<Pair<McpAccountKind, List<String>?>>>(listOf(McpAccountKind.Personal to listOf(atlasId)), host.createCalls)
        assertEquals(listOf("https://auth.example/linear"), host.openedAuthUrls)
        assertEquals(listOf("Given to Atlas."), toasts)
        onNodeWithTag(McpModelConnectDialogTag).assertDoesNotExist()
    }

    @Test
    fun opensGiveDialogWhenViewerAlreadyHasPersonalAccount() = runRobolectricComposeUiTest {
        val mine =
            McpModelPersonalAccount(
                accountId = "acc-mine",
                isMine = true,
                owner = McpModelUserRef(viewerId, "Viewer"),
                agents = listOf(McpModelGivenAgent(junoId)),
                canEdit = true,
            )
        val host = FakeConnectHost(accountsResult = DataResult.Content(accountsView(mine = mine)))
        val toasts = mutableListOf<String>()
        mountCard(card = card(), connectHost = host, toasts = toasts)

        onNodeWithText("Connect my account").performClick()
        waitForIdle()

        onNodeWithTag(McpModelGiveDialogTag).assertIsDisplayed()
        onNodeWithText("Agents that use my account").assertIsDisplayed()
        onNodeWithText("Save").performClick()
        waitForIdle()

        assertEquals(listOf("acc-mine" to listOf(atlasId, junoId)), host.putAgentsCalls)
        assertEquals(listOf("Given to Juno, Atlas."), toasts)
        onNodeWithTag(McpModelGiveDialogTag).assertDoesNotExist()
    }

    @Test
    fun missingAppIdFallsBackToOpenInWebWithZeroApiCalls() = runRobolectricComposeUiTest {
        val host = FakeConnectHost(accountsResult = DataResult.Content(accountsView()))
        val openedInWeb = mutableListOf<String>()
        mountCard(card = card(mcpServerId = null), connectHost = host, openedInWeb = openedInWeb)

        onNodeWithText("Connect my account").assertDoesNotExist()
        onNodeWithText("Open in web").assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(0, host.accountsCalls)
        assertEquals(listOf("msg-1"), openedInWeb)
    }

    @Test
    fun goneAppAndGoneAgentReplaceButtonWithGoneNoteWithoutSeam() = runRobolectricComposeUiTest {
        val host = FakeConnectHost(accountsResult = DataResult.Error(ScreenError(code = "http_404")))
        mountCard(card = card(), connectHost = host)

        onNodeWithText("Connect my account").performClick()
        waitForIdle()

        onNodeWithText("Connect my account").assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpModelCardSeamTag).assertDoesNotExist()
        onNodeWithTag(ThreadActionCardMcpAccountConnectGoneTag).assertIsDisplayed()
        onNodeWithText("This App is no longer installed here.").assertIsDisplayed()
    }

    @Test
    fun goneAgentShowsAgentGoneNote() = runRobolectricComposeUiTest {
        val host = FakeConnectHost(accountsResult = DataResult.Content(accountsView(agentIds = listOf(junoId))))
        mountCard(card = card(), connectHost = host)

        onNodeWithText("Connect my account").performClick()
        waitForIdle()

        onNodeWithText("Connect my account").assertDoesNotExist()
        onNodeWithText("This agent is no longer here, or isn’t one you can see.").assertIsDisplayed()
    }

    @Test
    fun membersCannotConnectShowsAdminHintForMemberAndGeneralLineForAdmin() = runRobolectricComposeUiTest {
        val host = FakeConnectHost(accountsResult = DataResult.Content(accountsView(membersCanConnect = false, canConnectPersonal = false)))
        mountCard(card = card(), viewerServerRole = "member", connectHost = host)

        onNodeWithText("Connect my account").performClick()
        waitForIdle()
        onNodeWithText("Linear doesn’t let members connect their own account. Ask an admin to turn on “Members can connect their own account”.").assertIsDisplayed()
    }

    @Test
    fun adminRefusalDoesNotTellAdminToAskAnAdmin() = runRobolectricComposeUiTest {
        val host = FakeConnectHost(accountsResult = DataResult.Content(accountsView(membersCanConnect = false, canConnectPersonal = false)))
        mountCard(card = card(), viewerServerRole = "admin", connectHost = host)

        onNodeWithText("Connect my account").performClick()
        waitForIdle()
        onNodeWithText("You can’t connect your own Linear account on this server.").assertIsDisplayed()
    }

    @Test
    fun otherServerAndGuestRefuseWithZeroApiCalls() = runRobolectricComposeUiTest {
        val host = FakeConnectHost(accountsResult = DataResult.Content(accountsView()))
        mountCard(
            card = card(sourceServerId = "srv-other", targetServerName = "Acme"),
            mcpAccountModelEnabled = false,
            connectHost = host,
            cardServerLookup = { ThreadActionCardServerSummary("srv-other", "Acme", "member") },
        )
        onNodeWithText("Connect my account").assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(0, host.accountsCalls)
        onNodeWithText("Switch to Acme to connect your account to its Apps.").assertIsDisplayed()
    }

    @Test
    fun guestOnCurrentServerRefusesWithZeroApiCalls() = runRobolectricComposeUiTest {
        val host = FakeConnectHost(accountsResult = DataResult.Content(accountsView()))
        mountCard(card = card(), viewerServerRole = "guest", connectHost = host)

        onNodeWithText("Connect my account").assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(0, host.accountsCalls)
        onNodeWithText("Guests can’t connect their own Linear account.").assertIsDisplayed()
    }

    @Test
    fun frozenAndReconfirmKeepButtonEnabledAndSharedRaceShowsWarningToast() = runRobolectricComposeUiTest {
        val host =
            FakeConnectHost(
                accountsResult = DataResult.Content(accountsView(canConnectShared = true, canConnectPersonal = true)),
                createResult = DataResult.Error(ScreenError(code = "http_409", serverCode = MCP_ACCOUNT_EXISTS_CODE)),
            )
        val warnings = mutableListOf<String>()
        mountCard(card = card(state = "reconfirm_required"), viewerServerRole = "admin", connectHost = host, warningToasts = warnings)

        onNodeWithText("Connect my account").assertIsEnabled().performClick()
        waitForIdle()
        onNodeWithTag(McpModelKindSharedTag).performClick()
        waitForIdle()
        onNodeWithText("Sign in with Linear").performClick()
        waitForIdle()

        assertEquals(listOf("Someone else just set up the shared account. The accounts are up to date now."), warnings)
        onNodeWithTag(McpModelConnectDialogTag).assertDoesNotExist()
    }

    @Test
    fun serverRefusalOnSignInDisplaysServerSentenceInDialog() = runRobolectricComposeUiTest {
        val host =
            FakeConnectHost(
                accountsResult = DataResult.Content(accountsView()),
                createResult = DataResult.Error(ScreenError(code = "http_403", serverCode = "managed_mcp_personal_not_member", serverMessage = "Only server members can connect.")),
            )
        mountCard(card = card(), connectHost = host)

        onNodeWithText("Connect my account").performClick()
        waitForIdle()
        onNodeWithText("Sign in with Linear").performClick()
        waitForIdle()

        onNodeWithTag(McpModelDialogErrorTag).assertIsDisplayed()
        onNodeWithText("Only server members can connect.").assertIsDisplayed()
    }

    @Test
    fun withoutNativeOAuthStartDialogOffersOpenOnWebAndHandsOffToBrowser() = runRobolectricComposeUiTest {
        val host = FakeConnectHost(accountsResult = DataResult.Content(accountsView()), supportsNativeOAuthStart = false)
        val openedInWeb = mutableListOf<String>()
        mountCard(card = card(), connectHost = host, openedInWeb = openedInWeb)

        onNodeWithText("Connect my account").performClick()
        waitForIdle()

        onNodeWithTag(McpModelConnectDialogTag).assertIsDisplayed()
        onNodeWithText("Open on the web").assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(emptyList<Pair<McpAccountKind, List<String>?>>(), host.createCalls)
        assertEquals(listOf("msg-1"), openedInWeb)
        onNodeWithTag(McpModelConnectDialogTag).assertDoesNotExist()
    }
}
