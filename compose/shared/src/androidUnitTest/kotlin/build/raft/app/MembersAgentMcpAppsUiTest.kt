package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.AgentAppGrantRevokeOutcome
import build.raft.app.data.AgentAppGrantsRevokeStore
import build.raft.app.data.AgentAppLoginLoadState
import build.raft.app.data.AgentAppLoginSnapshot
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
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
import build.raft.app.data.McpOAuthAttemptResult
import build.raft.app.data.McpOAuthAttemptStatus
import build.raft.app.data.McpOAuthStartResult
import build.raft.app.data.McpPersonalAccountOptions
import build.raft.app.data.McpSharedAccountOption
import build.raft.app.data.McpSharedAccountOptions
import build.raft.app.members.MembersAgentAppAccessBinding
import build.raft.app.members.MembersAgentAppsTab
import build.raft.app.members.MembersAgentMcpAppsHost
import build.raft.app.members.MembersAgentMcpDialogAdminsPinTag
import build.raft.app.members.MembersAgentMcpDialogCurrentTag
import build.raft.app.members.MembersAgentMcpDialogOwnerOnlyTag
import build.raft.app.members.MembersAgentMcpDialogSaveTag
import build.raft.app.members.membersAgentMcpBehaviorTag
import build.raft.app.members.membersAgentMcpChangeTag
import build.raft.app.members.membersAgentMcpChoiceTag
import build.raft.app.members.membersAgentMcpReasonTag
import build.raft.app.members.membersAgentMcpRevokeTag
import build.raft.app.members.membersAgentMcpRowTag
import build.raft.app.members.membersAgentMcpSubtitleTag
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
 * Robolectric UI tests for Agent Apps drawer MCP App rows and account picker dialog
 * (`#wg-mobile-sync:#239`, RFC 087 W6, parity with `botiverse/slock` `#16234`, `#16240`, `#16243`).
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

    private fun detailSnapshot(): AgentDetailSnapshot =
        AgentDetailSnapshot(
            agentId = agentId,
            summary = AgentDetailSummary(id = agentId.value, name = "penny", displayName = "Penny"),
            directMessages = emptyList(),
            reminders = emptyList(),
            activity = emptyList(),
            appLogins = AgentAppLoginSnapshot(agentId = agentId, loadState = AgentAppLoginLoadState.Content, items = emptyList()),
        )

    private class FakeMcpAppsHost(
        override val viewerUserId: String? = "u-ada",
        var apps: List<McpAgentAppView>,
        var authView: McpConnectionAuthorizationView? = null,
    ) : MembersAgentMcpAppsHost {
        val enabledCalls = mutableListOf<Triple<String, String, Boolean>>()
        val stepCalls = mutableListOf<List<McpAgentAccountStep>>()
        var lastUndoToast: Pair<String, () -> Unit>? = null

        override suspend fun loadAgentMcpApps(agentId: MemberId): DataResult<List<McpAgentAppView>> = DataResult.Content(apps)

        override suspend fun setMcpAppEnabled(agentId: MemberId, appId: String, enabled: Boolean): DataResult<Unit> {
            enabledCalls += Triple(agentId.value, appId, enabled)
            if (!enabled) {
                apps = apps.filterNot { it.id == appId }
            }
            return DataResult.Content(Unit)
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
            lastUndoToast = message to onUndo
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
    fun mcpAppRowsRespectAccountVisibilityAndHideSharedHintForPersonalAccount() = runRobolectricComposeUiTest {
        val host =
            FakeMcpAppsHost(
                viewerUserId = viewerId,
                apps =
                    listOf(
                        McpAgentAppView(
                            id = "mcp-notion",
                            name = "Notion",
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
                                    // Observer view: connectionId absent -> must show only "Bob's account", NEVER leak connectionName.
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
                    ),
            )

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
                        appAccess = MembersAgentAppAccessBinding(store = revokeStore(), canManage = { true }, mcpApps = host),
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(membersAgentMcpSubtitleTag("mcp-notion")).assertTextContains("Your account · ada@acme.com")
        onNodeWithTag(membersAgentMcpBehaviorTag("mcp-notion")).assertDoesNotExist()

        onNodeWithTag(membersAgentMcpSubtitleTag("mcp-linear")).assertTextContains("Bob's account")
        onNodeWithText("Secret Name", substring = true).assertDoesNotExist()

        onNodeWithTag(membersAgentMcpSubtitleTag("mcp-github")).performScrollTo().assertTextContains("Team account · team@acme.com")
        onNodeWithTag(membersAgentMcpBehaviorTag("mcp-github")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun adminChangesPersonalAccountToTeamDefaultAndRevokeTriggersUndoToast() = runRobolectricComposeUiTest {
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

        // Revoke removes row and posts Undo toast.
        onNodeWithTag(membersAgentMcpRevokeTag("mcp-notion")).performClick()
        waitForIdle()
        assertEquals(listOf(Triple(agentId.value, "mcp-notion", false)), host.enabledCalls)
        onNodeWithTag(membersAgentMcpRowTag("mcp-notion")).assertDoesNotExist()
        assertEquals("Revoked Notion for this agent", host.lastUndoToast?.first)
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
}
