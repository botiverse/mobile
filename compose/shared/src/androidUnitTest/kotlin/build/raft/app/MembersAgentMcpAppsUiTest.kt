package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.AgentAppGrantRevokeOutcome
import build.raft.app.data.AgentAppGrantsRevokeStore
import build.raft.app.data.AgentAppLoginItem
import build.raft.app.data.AgentAppLoginLoadState
import build.raft.app.data.AgentAppLoginSnapshot
import build.raft.app.data.AgentAppLoginType
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.MCP_ACCOUNT_MODEL_OFF_CODE
import build.raft.app.data.MCP_EXCLUSION_FORBIDDEN_CODE
import build.raft.app.data.McpAccountKind
import build.raft.app.data.McpAccountOption
import build.raft.app.data.McpAgentAccountStep
import build.raft.app.data.McpAgentAppConnectionView
import build.raft.app.data.McpAgentAppView
import build.raft.app.data.McpAgentConnectionMode
import build.raft.app.data.McpAgentConnectionStatus
import build.raft.app.data.McpAgentGrantKind
import build.raft.app.data.McpConnectionAuthKind
import build.raft.app.data.McpConnectionAuthorizationApp
import build.raft.app.data.McpConnectionAuthorizationOptions
import build.raft.app.data.McpConnectionAuthorizationView
import build.raft.app.data.McpConnectionBinding
import build.raft.app.data.McpConnectionCandidate
import build.raft.app.data.McpConnectionStatus
import build.raft.app.data.McpConnectionViewerRole
import build.raft.app.data.McpCurrentAccountSummary
import build.raft.app.data.McpExclusionSetBy
import build.raft.app.data.McpModelAgentApp
import build.raft.app.data.McpModelAgentAppRef
import build.raft.app.data.McpModelAgentAppStatus
import build.raft.app.data.McpModelAgentUses
import build.raft.app.data.McpOAuthAttemptResult
import build.raft.app.data.McpOAuthAttemptStatus
import build.raft.app.data.McpOAuthStartResult
import build.raft.app.data.McpPersonalAccountOptions
import build.raft.app.data.McpSharedAccountOption
import build.raft.app.data.McpSharedAccountOptions
import build.raft.app.data.ScreenError
import build.raft.app.members.MembersAgentAppAccessBinding
import build.raft.app.members.MembersAgentAppsTab
import build.raft.app.members.MembersAgentAppsTitleTag
import build.raft.app.members.MembersAgentGrantAccessButtonTag
import build.raft.app.members.MembersAgentMcpAppsHost
import build.raft.app.members.MembersAgentMcpDialogAdminsPinTag
import build.raft.app.members.MembersAgentMcpDialogCurrentTag
import build.raft.app.members.MembersAgentMcpDialogOwnerOnlyTag
import build.raft.app.members.MembersAgentMcpDialogSaveTag
import build.raft.app.members.MembersAgentMcpModelLoadFailedTag
import build.raft.app.members.MembersAgentMcpModelRetryTag
import build.raft.app.members.MembersAgentMcpRevokeConfirmTag
import build.raft.app.members.MembersAgentMcpRevokeErrorTag
import build.raft.app.members.membersAgentAppAccountLineTag
import build.raft.app.members.membersAgentAppAccountTag
import build.raft.app.members.membersAgentAppAttentionTag
import build.raft.app.members.membersAgentAppRevokeTag
import build.raft.app.members.membersAgentAppRowNameTag
import build.raft.app.members.membersAgentAppRowTag
import build.raft.app.members.membersAgentMcpChangeTag
import build.raft.app.members.membersAgentMcpChoiceTag
import build.raft.app.members.membersAgentMcpModelFailedTag
import build.raft.app.members.membersAgentMcpModelOpenTag
import build.raft.app.members.membersAgentMcpModelRowTag
import build.raft.app.members.membersAgentMcpModelSwitchTag
import build.raft.app.members.membersAgentMcpReasonTag
import build.raft.app.members.membersAgentMcpRevokeTag
import build.raft.app.members.membersAgentMcpRowTag
import build.raft.app.model.MemberId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric UI tests for Agent Apps tab v33 D2 compact account table, MCP Revoke confirmation
 * dialog, and account picker dialog (`#wg-apps-ux:#45`, RFC 087 W6, parity with
 * `botiverse/slock#16234/#16240/#16243/#17617`).
 */
@OptIn(ExperimentalTestApi::class, RaftCoreInternalApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp")
class MembersAgentMcpAppsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val agentId = MemberId("ag-penny")
    private val viewerId = "u-ada"
    private val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 11, 29),
            nowEpochMillis = 1_795_970_000_000L,
        )

    private fun detailSnapshot(items: List<AgentAppLoginItem> = emptyList()): AgentDetailSnapshot =
        AgentDetailSnapshot(
            agentId = agentId,
            summary = AgentDetailSummary(id = agentId.value, name = "penny", displayName = "Penny"),
            directMessages = emptyList(),
            reminders = emptyList(),
            activity = emptyList(),
            appLogins = AgentAppLoginSnapshot(agentId = agentId, loadState = AgentAppLoginLoadState.Content, items = items),
        )

    private class FakeMcpAppsHost(
        override val viewerUserId: String? = "u-ada",
        override val mcpAccountModelEnabled: Boolean = false,
        var apps: List<McpAgentAppView> = emptyList(),
        var modelAppsResult: () -> DataResult<List<McpModelAgentApp>> = {
            DataResult.Error(ScreenError(code = "http_404", serverCode = MCP_ACCOUNT_MODEL_OFF_CODE))
        },
        var nextExclusionResults: ArrayDeque<DataResult<Unit>> = ArrayDeque(),
        var authView: McpConnectionAuthorizationView? = null,
        var nextRevokeResults: ArrayDeque<DataResult<Unit>> = ArrayDeque(),
    ) : MembersAgentMcpAppsHost {
        var legacyLoadCalls = 0
        var modelLoadCalls = 0
        val exclusionCalls = mutableListOf<Triple<String, String, Boolean>>()
        val openedAccounts = mutableListOf<Pair<String, String?>>()
        val enabledCalls = mutableListOf<Triple<String, String, Boolean>>()
        val stepCalls = mutableListOf<List<McpAgentAccountStep>>()
        var undoToastCount = 0

        override suspend fun loadAgentMcpApps(agentId: MemberId): DataResult<List<McpAgentAppView>> {
            legacyLoadCalls += 1
            return DataResult.Content(apps)
        }

        override suspend fun loadAgentMcpModelApps(agentId: MemberId): DataResult<List<McpModelAgentApp>> {
            modelLoadCalls += 1
            return modelAppsResult()
        }

        override suspend fun setMcpModelAgentExcluded(appId: String, agentId: MemberId, excluded: Boolean): DataResult<Unit> {
            exclusionCalls += Triple(appId, agentId.value, excluded)
            return nextExclusionResults.removeFirstOrNull() ?: DataResult.Content(Unit)
        }

        override fun openMcpAppAccounts(appId: String, accountParam: String?) {
            openedAccounts += appId to accountParam
        }

        override suspend fun setMcpAppEnabled(agentId: MemberId, appId: String, enabled: Boolean): DataResult<Unit> {
            enabledCalls += Triple(agentId.value, appId, enabled)
            val scripted = nextRevokeResults.removeFirstOrNull()
            if (scripted != null && scripted !is DataResult.Content) {
                return scripted
            }
            if (!enabled) {
                apps = apps.filterNot { it.id == appId }
            }
            return scripted ?: DataResult.Content(Unit)
        }

        override suspend fun loadConnectionAuthorization(appId: String, agentId: MemberId): DataResult<McpConnectionAuthorizationView> =
            authView?.let { DataResult.Content(it) } ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

        override suspend fun runAccountSteps(appId: String, agentId: MemberId, steps: List<McpAgentAccountStep>): DataResult<Unit> {
            stepCalls += steps
            return DataResult.Content(Unit)
        }

        override suspend fun startNewOAuth(
            appId: String,
            agentId: MemberId,
            kind: McpAccountKind,
            connectionName: String,
        ): DataResult<McpOAuthStartResult> = DataResult.Empty(EmptyReason.NoSettingsAvailable)

        override suspend fun pollOAuthAttempt(attemptId: String): DataResult<McpOAuthAttemptResult> =
            DataResult.Content(McpOAuthAttemptResult(attemptId, McpOAuthAttemptStatus.Pending, null))

        override fun openAuthorizationUrl(url: String) = Unit

        override fun showRevokedUndoToast(message: String, undoLabel: String, onUndo: () -> Unit) {
            undoToastCount += 1
        }
    }

    private fun revokeStore(): AgentAppGrantsRevokeStore =
        AgentAppGrantsRevokeStore(
            revokeGrant = { AgentAppGrantRevokeOutcome.Revoked },
            loadAppLogins = { DataResult.Content(AgentAppLoginSnapshot(agentId = agentId, loadState = AgentAppLoginLoadState.Content)) },
            applyToDetail = {},
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

    @Test
    fun compactAccountRowsRespectVisibilityAttentionBadgesAndRaftAppFormat() = runRobolectricComposeUiTest {
        val openedUrls = mutableListOf<String>()
        val host =
            FakeMcpAppsHost(
                viewerUserId = viewerId,
                apps =
                    listOf(
                        McpAgentAppView(
                            id = "mcp-notion",
                            name = "Notion",
                            description = "Docs and wiki",
                            homepageUrl = "https://notion.so",
                            authKind = McpConnectionAuthKind.OAuth,
                            toolCount = 3,
                            agentConnection =
                                McpAgentAppConnectionView(
                                    mode = McpAgentConnectionMode.Default,
                                    status = McpAgentConnectionStatus.Ready,
                                    grant = McpAgentGrantKind.Automatic,
                                    account = McpCurrentAccountSummary(McpAccountKind.Personal, "p-1", "Ada Notion", "ada@acme.com", viewerId, "Ada"),
                                ),
                        ),
                        McpAgentAppView(
                            id = "mcp-linear",
                            name = "Linear",
                            authKind = McpConnectionAuthKind.OAuth,
                            toolCount = 1,
                            agentConnection =
                                McpAgentAppConnectionView(
                                    mode = McpAgentConnectionMode.Default,
                                    status = McpAgentConnectionStatus.Ready,
                                    connectionName = "Secret Name",
                                    grant = McpAgentGrantKind.Person,
                                    // Observer view: connectionId/label absent -> shows "Bob's account" + "Bob gave it to Penny", NEVER leaks connectionName.
                                    account = McpCurrentAccountSummary(McpAccountKind.Personal, connectionId = null, name = "Secret Name", label = null, ownerUserId = "u-bob", ownerDisplayName = "Bob"),
                                ),
                        ),
                        McpAgentAppView(
                            id = "mcp-github",
                            name = "GitHub",
                            authKind = McpConnectionAuthKind.OAuth,
                            toolCount = 5,
                            agentConnection =
                                McpAgentAppConnectionView(
                                    mode = McpAgentConnectionMode.Default,
                                    status = McpAgentConnectionStatus.Ready,
                                    grant = McpAgentGrantKind.Automatic,
                                    account = McpCurrentAccountSummary(McpAccountKind.Shared, "s-1", "Team GH", "team@acme.com"),
                                ),
                        ),
                        McpAgentAppView(
                            id = "mcp-expired",
                            name = "Figma",
                            authKind = McpConnectionAuthKind.OAuth,
                            agentConnection =
                                McpAgentAppConnectionView(
                                    mode = McpAgentConnectionMode.Default,
                                    status = McpAgentConnectionStatus.AuthorizationExpired,
                                    grant = McpAgentGrantKind.Automatic,
                                    account = null,
                                    accountPresent = true,
                                ),
                        ),
                        McpAgentAppView(
                            id = "mcp-legacy",
                            name = "Jira",
                            authKind = McpConnectionAuthKind.OAuth,
                            agentConnection =
                                McpAgentAppConnectionView(
                                    mode = McpAgentConnectionMode.Default,
                                    status = McpAgentConnectionStatus.Ready,
                                    connectionName = "Team Jira",
                                    grant = McpAgentGrantKind.Automatic,
                                    account = null,
                                    accountPresent = false,
                                ),
                        ),
                    ),
            )
        val stampGrants =
            listOf(
                AgentAppLoginItem(
                    id = "g-1",
                    type = AgentAppLoginType.Active,
                    clientId = "stamp",
                    clientName = "Stamp",
                    clientDescription = "Code review",
                    clientHomepageUrl = "https://stamp.build",
                    scopes = listOf("openid", "profile", "agent:event:write"),
                    createdAt = "2026-11-20T00:00:00Z",
                    grantSource = "agent_login",
                ),
            )

        val store = revokeStore()
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(stampGrants),
                        timeContext = timeContext,
                        onOpenUrl = { openedUrls += it },
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess = MembersAgentAppAccessBinding(store = store, canManage = { true }, mcpApps = host),
                    )
                }
            }
        }
        waitForIdle()

        // v33 D2 head: "Apps Penny can use".
        onNodeWithTag(MembersAgentAppsTitleTag).assertTextContains("Apps Penny can use")

        // Personal own account: "Your account" + "ada@acme.com · You gave it to Penny", no Active badge, no description/tools/View service.
        onNodeWithTag(membersAgentAppAccountTag("mcp-notion")).assertTextContains("Your account")
        onNodeWithTag(membersAgentAppAccountLineTag("mcp-notion")).assertTextContains("ada@acme.com · You gave it to Penny")
        onNodeWithTag(membersAgentAppAttentionTag("mcp-notion")).assertDoesNotExist()
        onNodeWithTag(membersAgentMcpChangeTag("mcp-notion")).assertTextContains("Change account")
        onNodeWithTag(membersAgentMcpRevokeTag("mcp-notion")).assertTextContains("Revoke")
        onNodeWithText("Docs and wiki", substring = true).assertDoesNotExist()
        onNodeWithText("3 tools", substring = true).assertDoesNotExist()
        onNodeWithText("View service", substring = true).assertDoesNotExist()
        onNodeWithText("Active").assertDoesNotExist()

        // App name links directly to homepage.
        onNodeWithTag(membersAgentAppRowNameTag("mcp-notion")).performClick()
        assertEquals(listOf("https://notion.so"), openedUrls)

        // Observer personal account: never leaks connectionName.
        onNodeWithTag(membersAgentAppAccountTag("mcp-linear")).performScrollTo().assertTextContains("Bob's account")
        onNodeWithTag(membersAgentAppAccountLineTag("mcp-linear")).performScrollTo().assertTextContains("Bob gave it to Penny")
        onNodeWithText("Secret Name", substring = true).assertDoesNotExist()

        // Team account: "Team account" + "team@acme.com", no shared behavior hint.
        onNodeWithTag(membersAgentAppAccountTag("mcp-github")).performScrollTo().assertTextContains("Team account")
        onNodeWithTag(membersAgentAppAccountLineTag("mcp-github")).performScrollTo().assertTextContains("team@acme.com")
        onNodeWithText("Follows future changes", substring = true).assertDoesNotExist()

        // Explicit account=null + expired: "No account it can use" + "Sign-in expired" attention badge.
        onNodeWithTag(membersAgentAppAccountTag("mcp-expired")).performScrollTo().assertTextContains("No account it can use")
        onNodeWithTag(membersAgentAppAttentionTag("mcp-expired"))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Sign-in expired")))

        // Legacy server (account absent): legacy default line, no caption line, no badge.
        onNodeWithTag(membersAgentAppAccountTag("mcp-legacy")).performScrollTo().assertTextContains("Uses the server default · Team Jira")
        onNodeWithTag(membersAgentAppAccountLineTag("mcp-legacy")).assertDoesNotExist()
        onNodeWithTag(membersAgentAppAttentionTag("mcp-legacy")).assertDoesNotExist()

        // Ordinary Raft App: "Signs in as itself" / "Never with anyone's account", no description/grant source/scopes;
        // Revoke dialog uses "Revoke Stamp from Penny?" title with plain-word abilities only.
        onNodeWithTag(membersAgentAppRowTag("stamp")).performScrollTo().assertIsDisplayed()
        onNodeWithTag(membersAgentAppAccountTag("stamp")).performScrollTo().assertTextContains("Signs in as itself")
        onNodeWithTag(membersAgentAppAccountLineTag("stamp")).performScrollTo().assertTextContains("Never with anyone's account")
        onNodeWithText("Code review", substring = true).assertDoesNotExist()
        onNodeWithTag(membersAgentAppRevokeTag("stamp")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Revoke Stamp from Penny?").assertIsDisplayed()
        onNodeWithText("Send it events").assertIsDisplayed()
        onNodeWithText("agent:event:write", substring = true).assertDoesNotExist()
    }

    @Test
    fun adminChangesAccountAndMcpRevokeConfirmsKeepsFailureInDialogAndRetries() = runRobolectricComposeUiTest {
        val notion =
            McpAgentAppView(
                id = "mcp-notion",
                name = "Notion",
                authKind = McpConnectionAuthKind.OAuth,
                toolCount = 2,
                agentConnection =
                    McpAgentAppConnectionView(
                        mode = McpAgentConnectionMode.Default,
                        status = McpAgentConnectionStatus.Ready,
                        grant = McpAgentGrantKind.Automatic,
                        account = McpCurrentAccountSummary(McpAccountKind.Personal, "p-ada", "Ada Notion", "ada@acme.com", viewerId, "Ada"),
                    ),
            )
        val host =
            FakeMcpAppsHost(
                viewerUserId = viewerId,
                apps = listOf(notion),
                authView =
                    McpConnectionAuthorizationView(
                        viewerRole = McpConnectionViewerRole.ServerManager,
                        app = McpConnectionAuthorizationApp("Notion", McpConnectionAuthKind.OAuth),
                        options =
                            McpConnectionAuthorizationOptions(
                                personal = McpPersonalAccountOptions(listOf(McpAccountOption("p-ada", "Ada Notion", "ada@acme.com", McpConnectionStatus.Ready, listOf(agentId.value))), canConnectPersonal = true),
                                shared = McpSharedAccountOptions(listOf(McpSharedAccountOption("s-def", "Team", "team@acme.com", McpConnectionStatus.Ready, allAgents = true, signedInByDisplayName = "Admin", signedInByPresent = true)), canConnectShared = true),
                            ),
                        account = McpCurrentAccountSummary(McpAccountKind.Personal, "p-ada", "Ada Notion", "ada@acme.com", viewerId, "Ada"),
                    ),
                nextRevokeResults =
                    ArrayDeque(
                        listOf(
                            DataResult.Error(ScreenError(code = "mcp_revoke_failed", serverMessage = "The server is busy.", traceId = "tr-busy-1")),
                            DataResult.Content(Unit),
                        ),
                    ),
            )

        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                MembersAgentAppsTab(
                    agentId = agentId,
                    detail = detailSnapshot(),
                    timeContext = timeContext,
                    onOpenUrl = {},
                    appEventsLoader = null,
                    appEventLoader = null,
                    appAccess = MembersAgentAppAccessBinding(store = revokeStore(), canManage = { true }, mcpApps = host),
                )
            }
        }
        waitForIdle()

        // Open account picker dialog.
        onNodeWithTag(membersAgentMcpChangeTag("mcp-notion")).performClick()
        waitForIdle()

        onNodeWithText("Which Notion account should Penny use?").assertIsDisplayed()
        onNodeWithTag(MembersAgentMcpDialogCurrentTag).assertTextContains("Uses now: Your account · ada@acme.com")
        onNodeWithTag(MembersAgentMcpDialogSaveTag).assertIsNotEnabled()

        // Pick Team account (default) -> Save becomes enabled and writes Assignment then TakeBack.
        onNodeWithTag(membersAgentMcpChoiceTag("default")).performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentMcpDialogSaveTag).assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(
            listOf(
                listOf(
                    McpAgentAccountStep.Assignment(includeConnectionId = true, connectionId = null, enabled = true),
                    McpAgentAccountStep.TakeBack("p-ada"),
                ),
            ),
            host.stepCalls,
        )

        // Revoke asks first (no immediate API call, no Undo toast).
        onNodeWithTag(membersAgentMcpRevokeTag("mcp-notion")).performClick()
        waitForIdle()
        assertEquals(emptyList(), host.enabledCalls)
        onNodeWithText("Revoke Notion from Penny?").assertIsDisplayed()
        onNodeWithText("Penny can't use Notion until someone gives it access again.").assertIsDisplayed()

        // First confirm fails -> error stays inside dialog with trace ID so user can retry.
        onNodeWithTag(MembersAgentMcpRevokeConfirmTag).performClick()
        waitForIdle()
        assertEquals(1, host.enabledCalls.size)
        onNodeWithTag(MembersAgentMcpRevokeErrorTag)
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("The server is busy.", substring = true)))
        onNodeWithText("Revoke Notion from Penny?").assertIsDisplayed()

        // Retry succeeds -> dismisses dialog, removes row, never shows Undo toast.
        onNodeWithTag(MembersAgentMcpRevokeConfirmTag).performClick()
        waitForIdle()
        assertEquals(
            listOf(
                Triple(agentId.value, "mcp-notion", false),
                Triple(agentId.value, "mcp-notion", false),
            ),
            host.enabledCalls,
        )
        onNodeWithTag(membersAgentMcpRowTag("mcp-notion")).assertDoesNotExist()
        assertEquals(0, host.undoToastCount)
    }

    @Test
    fun otherMembersAccountBlocksSharedRowWithInlineOwnerFirstReason() = runRobolectricComposeUiTest {
        val linear =
            McpAgentAppView(
                id = "mcp-linear",
                name = "Linear",
                authKind = McpConnectionAuthKind.OAuth,
                toolCount = 1,
                agentConnection =
                    McpAgentAppConnectionView(
                        mode = McpAgentConnectionMode.Default,
                        status = McpAgentConnectionStatus.Ready,
                        grant = McpAgentGrantKind.Automatic,
                        account = McpCurrentAccountSummary(McpAccountKind.Personal, null, null, null, "u-bob", "Bob"),
                    ),
            )
        val host =
            FakeMcpAppsHost(
                viewerUserId = viewerId,
                apps = listOf(linear),
                authView =
                    McpConnectionAuthorizationView(
                        viewerRole = McpConnectionViewerRole.AgentManager,
                        app = McpConnectionAuthorizationApp("Linear", McpConnectionAuthKind.OAuth),
                        options =
                            McpConnectionAuthorizationOptions(
                                personal = McpPersonalAccountOptions(emptyList(), canConnectPersonal = true),
                                shared = null,
                            ),
                        account = McpCurrentAccountSummary(McpAccountKind.Personal, null, null, null, "u-bob", "Bob"),
                        candidates = listOf(McpConnectionCandidate("s-def", "Team", isServerDefault = true, status = McpConnectionStatus.Ready)),
                        binding = McpConnectionBinding(present = false),
                    ),
            )

        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                MembersAgentAppsTab(
                    agentId = agentId,
                    detail = detailSnapshot(),
                    timeContext = timeContext,
                    onOpenUrl = {},
                    appEventsLoader = null,
                    appEventLoader = null,
                    appAccess = MembersAgentAppAccessBinding(store = revokeStore(), canManage = { true }, mcpApps = host),
                )
            }
        }
        waitForIdle()

        onNodeWithTag(membersAgentMcpChangeTag("mcp-linear")).performClick()
        waitForIdle()

        onNodeWithTag(membersAgentMcpChoiceTag("shared")).assertIsNotEnabled()
        onNodeWithTag(membersAgentMcpReasonTag("shared")).assertTextContains("Bob's account comes first. Only Bob can take it back from Penny.")
        onNodeWithTag(MembersAgentMcpDialogOwnerOnlyTag).performScrollTo().assertIsDisplayed()
        onNodeWithTag(MembersAgentMcpDialogAdminsPinTag).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun attentionBadgesMatchSharedMcpStatusReasons() = runRobolectricComposeUiTest {
        val oauthNeedsSignIn =
            McpAgentAppView(
                id = "mcp-oauth-login",
                name = "Figma",
                authKind = McpConnectionAuthKind.OAuth,
                agentConnection =
                    McpAgentAppConnectionView(
                        mode = McpAgentConnectionMode.Default,
                        status = McpAgentConnectionStatus.LoginRequired,
                        grant = McpAgentGrantKind.Automatic,
                        account = null,
                        accountPresent = true,
                    ),
            )
        val headersNeedsApiKey =
            McpAgentAppView(
                id = "mcp-headers-key",
                name = "Stripe",
                authKind = McpConnectionAuthKind.Headers,
                agentConnection =
                    McpAgentAppConnectionView(
                        mode = McpAgentConnectionMode.Default,
                        status = McpAgentConnectionStatus.LoginRequired,
                        grant = McpAgentGrantKind.Automatic,
                        account = null,
                        accountPresent = true,
                    ),
            )
        val disabledApp =
            McpAgentAppView(
                id = "mcp-disabled",
                name = "Sentry",
                authKind = McpConnectionAuthKind.OAuth,
                agentConnection =
                    McpAgentAppConnectionView(
                        mode = McpAgentConnectionMode.Default,
                        status = McpAgentConnectionStatus.Disabled,
                        grant = McpAgentGrantKind.Automatic,
                        account = null,
                        accountPresent = true,
                    ),
            )
        val host = FakeMcpAppsHost(viewerUserId = viewerId, apps = listOf(oauthNeedsSignIn, headersNeedsApiKey, disabledApp))

        val store = revokeStore()
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess = MembersAgentAppAccessBinding(store = store, canManage = { false }, mcpApps = host),
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(membersAgentAppAttentionTag("mcp-oauth-login"))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Not signed in")))
        onNodeWithTag(membersAgentAppAttentionTag("mcp-headers-key"))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Needs an API key")))
        onNodeWithTag(membersAgentAppAttentionTag("mcp-disabled"))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Turned off")))
    }

    @Test
    fun mcpAccountModelRendersAccountRowsSwitchExclusionsAndDeepLinks() = runRobolectricComposeUiTest {
        var modelApps =
            listOf(
                McpModelAgentApp(
                    appId = "app-linear",
                    app = McpModelAgentAppRef("app-linear", "Linear", null),
                    uses = McpModelAgentUses.Shared(legacyPin = true),
                    status = McpModelAgentAppStatus.Ready,
                    excluded = false,
                    canExclude = true,
                    canUnexclude = false,
                ),
                McpModelAgentApp(
                    appId = "app-notion",
                    app = McpModelAgentAppRef("app-notion", "Notion", null),
                    uses = McpModelAgentUses.Personal("acc-mine", viewerId, "Ada"),
                    status = McpModelAgentAppStatus.Ready,
                ),
                McpModelAgentApp(
                    appId = "app-github",
                    app = McpModelAgentAppRef("app-github", "GitHub", null),
                    uses = McpModelAgentUses.Personal("acc-bob", "u-bob", "Bob"),
                    status = McpModelAgentAppStatus.NeedsSignIn,
                ),
                McpModelAgentApp(
                    appId = "app-creator-off",
                    app = McpModelAgentAppRef("app-creator-off", "Figma", null),
                    uses = McpModelAgentUses.None(reason = "excluded", setBy = McpExclusionSetBy.Creator),
                    status = McpModelAgentAppStatus.None,
                    excluded = true,
                    setBy = McpExclusionSetBy.Creator,
                    canExclude = false,
                    canUnexclude = true,
                ),
                McpModelAgentApp(
                    appId = "app-admin-off",
                    app = McpModelAgentAppRef("app-admin-off", "Jira", null),
                    uses = McpModelAgentUses.None(reason = "excluded", setBy = McpExclusionSetBy.Admin),
                    status = McpModelAgentAppStatus.None,
                    excluded = true,
                    setBy = McpExclusionSetBy.Admin,
                    canExclude = false,
                    canUnexclude = false,
                ),
                McpModelAgentApp(
                    appId = "app-disabled",
                    app = McpModelAgentAppRef("app-disabled", "Sentry", null),
                    uses = McpModelAgentUses.None(reason = "app_disabled"),
                    status = McpModelAgentAppStatus.None,
                ),
                McpModelAgentApp(
                    appId = "app-nosignin",
                    app = McpModelAgentAppRef("app-nosignin", "Docs", null),
                    uses = McpModelAgentUses.NoSignIn,
                    status = McpModelAgentAppStatus.Ready,
                ),
            )
        val host =
            FakeMcpAppsHost(
                viewerUserId = viewerId,
                mcpAccountModelEnabled = true,
                modelAppsResult = { DataResult.Content(modelApps) },
                nextExclusionResults =
                    ArrayDeque(
                        listOf(
                            // 1st toggle: succeeds -> re-read shows creator off
                            DataResult.Content(Unit),
                            // 2nd toggle: stale 403 -> silent re-read, no inline error
                            DataResult.Error(ScreenError(code = "http_403", serverCode = MCP_EXCLUSION_FORBIDDEN_CODE)),
                            // 3rd toggle: 500 -> inline save failed message
                            DataResult.Error(ScreenError(code = "http_500", traceId = "tr-excl-500")),
                        )
                    ),
            )

        val store = revokeStore()
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess = MembersAgentAppAccessBinding(store = store, canManage = { true }, mcpApps = host),
                    )
                }
            }
        }
        waitForIdle()

        // Never calls legacy GET /mcp/agents/:id; hides Grant access when there is no ordinary loader.
        assertEquals(0, host.legacyLoadCalls)
        assertEquals(1, host.modelLoadCalls)
        onNodeWithTag(MembersAgentGrantAccessButtonTag).assertDoesNotExist()

        fun assertRowHasText(appId: String, expected: String) {
            onNodeWithTag(membersAgentMcpModelRowTag(appId))
                .performScrollTo()
                .assert(hasText(expected, substring = true) or hasAnyDescendant(hasText(expected, substring = true)))
        }

        assertRowHasText("app-linear", "On the shared account")
        assertRowHasText("app-notion", "On my account")
        assertRowHasText("app-github", "On Bob's account · Not connected")
        onNodeWithTag(membersAgentMcpModelRowTag("app-github"))
            .assert((hasText("Sign-in expired", substring = true) or hasAnyDescendant(hasText("Sign-in expired", substring = true))).not())
        assertRowHasText("app-creator-off", "Turned off")
        assertRowHasText("app-admin-off", "An admin excluded Penny from this App.")
        onNodeWithTag(membersAgentMcpModelSwitchTag("app-admin-off")).assertDoesNotExist()
        assertRowHasText("app-disabled", "Can't use: App turned off")
        assertRowHasText("app-nosignin", "No sign-in needed")

        // Non-switchable row tap opens App accounts with exact mcp_account param.
        onNodeWithTag(membersAgentMcpModelRowTag("app-notion")).performScrollTo().performClick()
        waitForIdle()
        // Switchable row chevron tap opens App accounts with shared param.
        onNodeWithTag(membersAgentMcpModelOpenTag("app-linear")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf<Pair<String, String?>>("app-notion" to "acc-mine", "app-linear" to "shared"), host.openedAccounts)

        // Toggle Linear OFF -> PUT exclusion + re-read.
        modelApps =
            modelApps.map { app ->
                if (app.appId == "app-linear") {
                    app.copy(
                        uses = McpModelAgentUses.None("excluded", McpExclusionSetBy.Creator),
                        excluded = true,
                        setBy = McpExclusionSetBy.Creator,
                        canExclude = false,
                        canUnexclude = true,
                    )
                } else {
                    app
                }
            }
        onNodeWithTag(membersAgentMcpModelSwitchTag("app-linear")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf(Triple("app-linear", agentId.value, true)), host.exclusionCalls)
        assertEquals(2, host.modelLoadCalls)
        assertRowHasText("app-linear", "Turned off")

        // Toggle Figma ON with stale 403 -> silent re-read, no error line shown.
        onNodeWithTag(membersAgentMcpModelSwitchTag("app-creator-off")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(3, host.modelLoadCalls)
        onNodeWithTag(membersAgentMcpModelFailedTag("app-creator-off")).assertDoesNotExist()

        // Toggle Figma ON with 500 -> inline save-failed message shown.
        onNodeWithTag(membersAgentMcpModelSwitchTag("app-creator-off")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(membersAgentMcpModelFailedTag("app-creator-off")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun mcpAccountModelNamedSharedAccountLabelsDeepLinkAndLayeredCreatorOff() = runRobolectricComposeUiTest {
        val modelApps =
            listOf(
                McpModelAgentApp(
                    appId = "app-github",
                    app = McpModelAgentAppRef("app-github", "GitHub"),
                    uses = McpModelAgentUses.Shared(accountId = "sh-ops", isDefault = false, label = "ops@acme.com"),
                    status = McpModelAgentAppStatus.NeedsSignIn,
                    canExclude = true,
                ),
                McpModelAgentApp(
                    appId = "app-slack",
                    app = McpModelAgentAppRef("app-slack", "Slack"),
                    uses = McpModelAgentUses.Shared(accountId = "sh-api", isDefault = false, label = null),
                    status = McpModelAgentAppStatus.Ready,
                    canExclude = false,
                ),
                McpModelAgentApp(
                    appId = "app-layered",
                    app = McpModelAgentAppRef("app-layered", "Figma"),
                    uses = McpModelAgentUses.None("excluded", McpExclusionSetBy.Admin),
                    status = McpModelAgentAppStatus.None,
                    excluded = true,
                    setBy = McpExclusionSetBy.Admin,
                    creatorOff = true,
                    adminExcluded = true,
                    canUnexclude = true,
                ),
            )
        val host =
            FakeMcpAppsHost(
                viewerUserId = viewerId,
                mcpAccountModelEnabled = true,
                modelAppsResult = { DataResult.Content(modelApps) },
            )
        val store = revokeStore()
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess = MembersAgentAppAccessBinding(store = store, canManage = { true }, mcpApps = host),
                    )
                }
            }
        }
        waitForIdle()

        fun assertRowHasText(appId: String, expected: String) {
            onNodeWithTag(membersAgentMcpModelRowTag(appId))
                .performScrollTo()
                .assert(hasText(expected, substring = true) or hasAnyDescendant(hasText(expected, substring = true)))
        }

        assertRowHasText("app-github", "On the shared account (ops@acme.com) · Not connected")
        onNodeWithTag(membersAgentMcpModelRowTag("app-github"))
            .assert((hasText("Sign-in expired", substring = true) or hasAnyDescendant(hasText("Sign-in expired", substring = true))).not())
        assertRowHasText("app-slack", "On a shared account named for it")
        assertRowHasText("app-layered", "Turned off")

        onNodeWithTag(membersAgentMcpModelOpenTag("app-github")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(membersAgentMcpModelRowTag("app-slack")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf<Pair<String, String?>>("app-github" to "sh-ops", "app-slack" to "sh-api"), host.openedAccounts)
    }

    @Test
    fun mcpAccountModelFallsBackToLegacyRowsOn404ModelOff() = runRobolectricComposeUiTest {
        val legacyApp =
            McpAgentAppView(
                id = "mcp-notion",
                name = "Notion",
                authKind = McpConnectionAuthKind.OAuth,
                agentConnection =
                    McpAgentAppConnectionView(
                        mode = McpAgentConnectionMode.Default,
                        status = McpAgentConnectionStatus.Ready,
                        grant = McpAgentGrantKind.Automatic,
                        account = McpCurrentAccountSummary(McpAccountKind.Shared, "s-1", "Team", "team@acme.com"),
                    ),
            )
        val host =
            FakeMcpAppsHost(
                viewerUserId = viewerId,
                mcpAccountModelEnabled = true,
                apps = listOf(legacyApp),
                modelAppsResult = { DataResult.Error(ScreenError(code = "http_404", serverCode = MCP_ACCOUNT_MODEL_OFF_CODE)) },
            )

        val store = revokeStore()
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess = MembersAgentAppAccessBinding(store = store, canManage = { true }, mcpApps = host),
                    )
                }
            }
        }
        waitForIdle()

        assertEquals(1, host.modelLoadCalls)
        assertEquals(1, host.legacyLoadCalls)
        onNodeWithTag(membersAgentMcpRowTag("mcp-notion")).performScrollTo().assertIsDisplayed()
        onNodeWithTag(MembersAgentGrantAccessButtonTag).assertExists()
    }

    @Test
    fun mcpAccountModelLoadErrorShowsInlineRetryRow() = runRobolectricComposeUiTest {
        var shouldFail = true
        val loadedRow =
            McpModelAgentApp(
                appId = "app-linear",
                app = McpModelAgentAppRef("app-linear", "Linear", null),
                uses = McpModelAgentUses.Shared(),
                status = McpModelAgentAppStatus.Ready,
            )
        val host =
            FakeMcpAppsHost(
                viewerUserId = viewerId,
                mcpAccountModelEnabled = true,
                modelAppsResult = {
                    if (shouldFail) {
                        DataResult.Error(ScreenError(code = "http_500", traceId = "tr-load-500"))
                    } else {
                        DataResult.Content(listOf(loadedRow))
                    }
                },
            )

        val store = revokeStore()
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess = MembersAgentAppAccessBinding(store = store, canManage = { false }, mcpApps = host),
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(MembersAgentMcpModelLoadFailedTag).performScrollTo().assertIsDisplayed()
        shouldFail = false
        onNodeWithTag(MembersAgentMcpModelRetryTag).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentMcpModelLoadFailedTag).assertDoesNotExist()
        onNodeWithTag(membersAgentMcpModelRowTag("app-linear")).performScrollTo().assertIsDisplayed()
    }
}
