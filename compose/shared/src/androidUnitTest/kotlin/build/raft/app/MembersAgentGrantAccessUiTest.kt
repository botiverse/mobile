@file:OptIn(ExperimentalTestApi::class, RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentAppGrantRevokeOutcome
import build.raft.app.data.AgentAppGrantsRevokeStore
import build.raft.app.data.AgentAppLoginLoadState
import build.raft.app.data.AgentAppLoginSnapshot
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentGrantableApp
import build.raft.app.data.AppLocale
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.McpAccountKind
import build.raft.app.data.McpAgentAccountStep
import build.raft.app.data.McpAgentAppConnectionView
import build.raft.app.data.McpAgentAppView
import build.raft.app.data.McpAgentConnectionMode
import build.raft.app.data.McpAgentConnectionStatus
import build.raft.app.data.McpAgentGrantKind
import build.raft.app.data.McpConnectionAuthKind
import build.raft.app.data.McpConnectionAuthorizationApp
import build.raft.app.data.McpConnectionAuthorizationView
import build.raft.app.data.McpConnectionCandidate
import build.raft.app.data.McpConnectionStatus
import build.raft.app.data.McpConnectionViewerRole
import build.raft.app.data.McpOAuthAttemptResult
import build.raft.app.data.McpOAuthAttemptStatus
import build.raft.app.data.McpOAuthStartResult
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentAppAccessBinding
import build.raft.app.members.MembersAgentAppsTab
import build.raft.app.members.MembersAgentGrantAccessButtonTag
import build.raft.app.members.MembersAgentGrantAccessCancelTag
import build.raft.app.members.MembersAgentGrantAccessConfirmTag
import build.raft.app.members.MembersAgentGrantAccessFormTag
import build.raft.app.members.MembersAgentGrantMcpConnectionTag
import build.raft.app.members.MembersAgentGrantMcpNoConnectionTag
import build.raft.app.members.MembersAgentMcpAppsHost
import build.raft.app.members.membersAgentGrantMcpCandidateTag
import build.raft.app.members.membersAgentGrantOptionTag
import build.raft.app.members.membersAgentGrantScopeTag
import build.raft.app.model.MemberId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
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
 * Robolectric UI tests for the Agent profile Apps tab inline "Grant access" flow
 * (`#proj-mobile:#477`, `mobile-06`, parity with `botiverse/slock#17616/#17617`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp")
class MembersAgentGrantAccessUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocaleType: StringDesc.LocaleType? = null
    private val agentId = MemberId("ag-penny")
    private val timeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 11, 30),
            nowEpochMillis = 1_796_030_000_000L,
        )

    @BeforeTest
    fun pinEnglishLocale() {
        previousLocaleType = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        previousLocaleType?.let { StringDesc.localeType = it }
    }

    private fun detailSnapshot(): AgentDetailSnapshot =
        AgentDetailSnapshot(
            agentId = agentId,
            summary = AgentDetailSummary(id = agentId.value, name = "penny", displayName = "Penny"),
            directMessages = emptyList(),
            reminders = emptyList(),
            activity = emptyList(),
            appLogins = AgentAppLoginSnapshot(agentId = agentId, loadState = AgentAppLoginLoadState.Content, items = emptyList()),
        )

    private fun revokeStore(): AgentAppGrantsRevokeStore =
        AgentAppGrantsRevokeStore(
            revokeGrant = { AgentAppGrantRevokeOutcome.Revoked },
            loadAppLogins = { DataResult.Content(AgentAppLoginSnapshot(agentId = agentId, loadState = AgentAppLoginLoadState.Content)) },
            applyToDetail = {},
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )

    private class FakeMcpHost(
        var apps: List<McpAgentAppView> = emptyList(),
        var authByAppId: Map<String, McpConnectionAuthorizationView> = emptyMap(),
    ) : MembersAgentMcpAppsHost {
        override val viewerUserId: String = "u-ada"
        val stepCalls = mutableListOf<Pair<String, List<McpAgentAccountStep>>>()

        override suspend fun loadAgentMcpApps(agentId: MemberId): DataResult<List<McpAgentAppView>> = DataResult.Content(apps)

        override suspend fun setMcpAppEnabled(agentId: MemberId, appId: String, enabled: Boolean): DataResult<Unit> =
            DataResult.Content(Unit)

        override suspend fun loadConnectionAuthorization(
            appId: String,
            agentId: MemberId,
        ): DataResult<McpConnectionAuthorizationView> =
            authByAppId[appId]?.let { DataResult.Content(it) } ?: DataResult.Empty(EmptyReason.NoSettingsAvailable)

        override suspend fun runAccountSteps(
            appId: String,
            agentId: MemberId,
            steps: List<McpAgentAccountStep>,
        ): DataResult<Unit> {
            stepCalls += appId to steps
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

        override fun showRevokedUndoToast(message: String, undoLabel: String, onUndo: () -> Unit) = Unit
    }

    @Test
    fun grantAccessButtonHiddenForNonManager() = runRobolectricComposeUiTest {
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess =
                            MembersAgentAppAccessBinding(
                                store = revokeStore(),
                                canManage = { false },
                                onLoadGrantableApps = { DataResult.Content(emptyList()) },
                                onGrantAppAccess = { _, _, _ -> DataResult.Content(Unit) },
                            ),
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(MembersAgentGrantAccessButtonTag).assertDoesNotExist()
    }

    @Test
    fun ordinaryAppGrantUsesPlainScopesRespectsEmptySelectionAndSubmitsExactScopes() = runRobolectricComposeUiTest {
        val grantedCalls = mutableListOf<Triple<MemberId, String, List<String>>>()
        val mcpHost =
            FakeMcpHost(
                apps =
                    listOf(
                        McpAgentAppView(
                            id = "mcp-already-granted",
                            name = "Already Granted MCP",
                            authKind = McpConnectionAuthKind.OAuth,
                            toolCount = 1,
                            agentConnection =
                                McpAgentAppConnectionView(
                                    mode = McpAgentConnectionMode.Default,
                                    status = McpAgentConnectionStatus.Ready,
                                    grant = McpAgentGrantKind.Person,
                                ),
                        ),
                        McpAgentAppView(
                            id = "mcp-revoked",
                            name = "Revoked MCP",
                            authKind = McpConnectionAuthKind.None,
                            toolCount = 2,
                            agentConnection =
                                McpAgentAppConnectionView(
                                    mode = McpAgentConnectionMode.Off,
                                    status = McpAgentConnectionStatus.Disabled,
                                    grant = McpAgentGrantKind.Revoked,
                                ),
                        ),
                    ),
            )
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess =
                            MembersAgentAppAccessBinding(
                                store = revokeStore(),
                                canManage = { true },
                                onLoadGrantableApps = {
                                    DataResult.Content(
                                        listOf(
                                            AgentGrantableApp(
                                                clientId = "cli-stamp",
                                                clientKey = "stamp",
                                                name = "Stamp",
                                                description = "PR gateway",
                                                scopes = listOf("openid", "agent:event:write"),
                                            ),
                                        ),
                                    )
                                },
                                onGrantAppAccess = { targetAgent, clientId, scopes ->
                                    grantedCalls += Triple(targetAgent, clientId, scopes)
                                    DataResult.Content(Unit)
                                },
                                mcpApps = mcpHost,
                            ),
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(MembersAgentGrantAccessButtonTag).assertIsDisplayed().performClick()
        waitForIdle()

        // Button hides while inline form is open; already-granted MCP app is excluded, revoked MCP app included.
        onNodeWithTag(MembersAgentGrantAccessButtonTag).assertDoesNotExist()
        onNodeWithTag(MembersAgentGrantAccessFormTag).assertIsDisplayed()
        onNodeWithTag(membersAgentGrantOptionTag("cli-stamp")).assertIsDisplayed()
        onNodeWithTag(membersAgentGrantOptionTag("mcp-revoked")).assertIsDisplayed()
        onNodeWithTag(membersAgentGrantOptionTag("mcp-already-granted")).assertDoesNotExist()
        onNodeWithTag(MembersAgentGrantAccessConfirmTag).assertIsNotEnabled()

        // Select Stamp -> plain-word scope text shown (never raw "agent:event:write").
        onNodeWithTag(membersAgentGrantOptionTag("cli-stamp")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Sends structured event messages to the one agent you authorize.").assertIsDisplayed()
        onNodeWithText("agent:event:write").assertDoesNotExist()
        onNodeWithTag(MembersAgentGrantAccessConfirmTag).assertIsEnabled()

        // Uncheck both scopes -> Confirm disabled; re-check one -> submits only checked scope.
        onNodeWithTag(membersAgentGrantScopeTag("openid")).performScrollTo().performClick()
        onNodeWithTag(membersAgentGrantScopeTag("agent:event:write")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentGrantAccessConfirmTag).assertIsNotEnabled()

        onNodeWithTag(membersAgentGrantScopeTag("agent:event:write")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentGrantAccessConfirmTag).performScrollTo().assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(listOf(Triple(agentId, "cli-stamp", listOf("agent:event:write"))), grantedCalls)
        onNodeWithTag(MembersAgentGrantAccessFormTag).assertDoesNotExist()
        onNodeWithTag(MembersAgentGrantAccessButtonTag).assertIsDisplayed()
    }

    @Test
    fun ordinaryAppGrantErrorKeepsFormOpenAndCancelRestoresButton() = runRobolectricComposeUiTest {
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess =
                            MembersAgentAppAccessBinding(
                                store = revokeStore(),
                                canManage = { true },
                                onLoadGrantableApps = {
                                    DataResult.Content(
                                        listOf(
                                            AgentGrantableApp(
                                                clientId = "cli-blocked",
                                                clientKey = "blocked",
                                                name = "Blocked App",
                                                scopes = listOf("openid"),
                                            ),
                                        ),
                                    )
                                },
                                onGrantAppAccess = { _, _, _ ->
                                    DataResult.NoPermission(
                                        PermissionBlocker(
                                            code = "server_admin_required",
                                            serverMessage = "Blocked by a server admin",
                                            traceId = "a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6",
                                        ),
                                    )
                                },
                            ),
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(MembersAgentGrantAccessButtonTag).performClick()
        waitForIdle()
        onNodeWithTag(membersAgentGrantOptionTag("cli-blocked")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentGrantAccessConfirmTag).performScrollTo().performClick()
        waitForIdle()

        onNodeWithText("Blocked by a server admin").assertIsDisplayed()
        onNodeWithTag(MembersAgentGrantAccessFormTag).assertIsDisplayed()

        onNodeWithTag(MembersAgentGrantAccessCancelTag).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentGrantAccessFormTag).assertDoesNotExist()
        onNodeWithTag(MembersAgentGrantAccessButtonTag).assertIsDisplayed()
    }

    @Test
    fun mcpAppGrantHandlesOAuthConnectionsNoReadyConnectionsAndAuthKindNone() = runRobolectricComposeUiTest {
        val oauthApp =
            McpAgentAppView(
                id = "mcp-oauth",
                name = "Notion",
                authKind = McpConnectionAuthKind.OAuth,
                toolCount = 3,
                agentConnection =
                    McpAgentAppConnectionView(
                        mode = McpAgentConnectionMode.Off,
                        status = McpAgentConnectionStatus.Disabled,
                        grant = McpAgentGrantKind.Revoked,
                    ),
            )
        val noConnApp =
            McpAgentAppView(
                id = "mcp-noconn",
                name = "Linear",
                authKind = McpConnectionAuthKind.OAuth,
                toolCount = 2,
                agentConnection =
                    McpAgentAppConnectionView(
                        mode = McpAgentConnectionMode.Off,
                        status = McpAgentConnectionStatus.Disabled,
                        grant = McpAgentGrantKind.Revoked,
                    ),
            )
        val openApp =
            McpAgentAppView(
                id = "mcp-open",
                name = "Weather",
                authKind = McpConnectionAuthKind.None,
                toolCount = 1,
                agentConnection =
                    McpAgentAppConnectionView(
                        mode = McpAgentConnectionMode.Off,
                        status = McpAgentConnectionStatus.Disabled,
                        grant = McpAgentGrantKind.Revoked,
                    ),
            )
        val mcpHost =
            FakeMcpHost(
                apps = listOf(oauthApp, noConnApp, openApp),
                authByAppId =
                    mapOf(
                        "mcp-oauth" to
                            McpConnectionAuthorizationView(
                                app = McpConnectionAuthorizationApp(name = "Notion", authKind = McpConnectionAuthKind.OAuth),
                                viewerRole = McpConnectionViewerRole.ServerManager,
                                candidates =
                                    listOf(
                                        McpConnectionCandidate(
                                            connectionId = "c-def",
                                            name = "Team Notion",
                                            isServerDefault = true,
                                            status = McpConnectionStatus.Ready,
                                        ),
                                        McpConnectionCandidate(
                                            connectionId = "c-pin",
                                            name = "Pinned Notion",
                                            isServerDefault = false,
                                            status = McpConnectionStatus.Ready,
                                        ),
                                        McpConnectionCandidate(
                                            connectionId = "c-exp",
                                            name = "Expired Notion",
                                            isServerDefault = false,
                                            status = McpConnectionStatus.Expired,
                                        ),
                                    ),
                            ),
                        "mcp-noconn" to
                            McpConnectionAuthorizationView(
                                app = McpConnectionAuthorizationApp(name = "Linear", authKind = McpConnectionAuthKind.OAuth),
                                viewerRole = McpConnectionViewerRole.ServerManager,
                                candidates = emptyList(),
                            ),
                        "mcp-open" to
                            McpConnectionAuthorizationView(
                                app = McpConnectionAuthorizationApp(name = "Weather", authKind = McpConnectionAuthKind.None),
                                viewerRole = McpConnectionViewerRole.ServerManager,
                                candidates = emptyList(),
                            ),
                    ),
            )

        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess =
                            MembersAgentAppAccessBinding(
                                store = revokeStore(),
                                canManage = { true },
                                onLoadGrantableApps = { DataResult.Content(emptyList()) },
                                onGrantAppAccess = { _, _, _ -> DataResult.Content(Unit) },
                                mcpApps = mcpHost,
                            ),
                    )
                }
            }
        }
        waitForIdle()

        // 1. OAuth app with ready server default + pinned + expired candidates -> pin c-pin.
        onNodeWithTag(MembersAgentGrantAccessButtonTag).performClick()
        waitForIdle()
        onNodeWithTag(membersAgentGrantOptionTag("mcp-oauth")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentGrantMcpConnectionTag).assertIsDisplayed()
        onNodeWithTag(membersAgentGrantMcpCandidateTag("c-exp")).performScrollTo().assertIsNotEnabled()
        onNodeWithTag(membersAgentGrantMcpCandidateTag("c-pin")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentGrantAccessConfirmTag).performScrollTo().assertIsEnabled().performClick()
        waitForIdle()

        // 2. OAuth app with no ready connections -> shows no-connection hint, Confirm stays enabled -> connectionId = null.
        onNodeWithTag(MembersAgentGrantAccessButtonTag).performClick()
        waitForIdle()
        onNodeWithTag(membersAgentGrantOptionTag("mcp-noconn")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentGrantMcpNoConnectionTag).performScrollTo().assertIsDisplayed()
        onNodeWithTag(MembersAgentGrantAccessConfirmTag).performScrollTo().assertIsEnabled().performClick()
        waitForIdle()

        // 3. authKind == None -> hides connection section and omits connectionId.
        onNodeWithTag(MembersAgentGrantAccessButtonTag).performClick()
        waitForIdle()
        onNodeWithTag(membersAgentGrantOptionTag("mcp-open")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentGrantMcpConnectionTag).assertDoesNotExist()
        onNodeWithTag(MembersAgentGrantAccessConfirmTag).performScrollTo().assertIsEnabled().performClick()
        waitForIdle()

        assertEquals<List<Pair<String, List<McpAgentAccountStep>>>>(
            listOf(
                "mcp-oauth" to listOf<McpAgentAccountStep>(McpAgentAccountStep.Assignment(includeConnectionId = true, connectionId = "c-pin", enabled = true)),
                "mcp-noconn" to listOf<McpAgentAccountStep>(McpAgentAccountStep.Assignment(includeConnectionId = true, connectionId = null, enabled = true)),
                "mcp-open" to listOf<McpAgentAccountStep>(McpAgentAccountStep.Assignment(includeConnectionId = false, connectionId = null, enabled = true)),
            ),
            mcpHost.stepCalls,
        )
    }

    @Test
    fun emptyGrantableStateShowsNoAppsCopy() = runRobolectricComposeUiTest {
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    MembersAgentAppsTab(
                        agentId = agentId,
                        detail = detailSnapshot(),
                        timeContext = timeContext,
                        onOpenUrl = {},
                        appEventsLoader = null,
                        appEventLoader = null,
                        appAccess =
                            MembersAgentAppAccessBinding(
                                store = revokeStore(),
                                canManage = { true },
                                onLoadGrantableApps = { DataResult.Content(emptyList()) },
                                onGrantAppAccess = { _, _, _ -> DataResult.Content(Unit) },
                            ),
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(MembersAgentGrantAccessButtonTag).performClick()
        waitForIdle()
        onNodeWithText("No apps on this server yet").assertIsDisplayed()
        onNodeWithTag(MembersAgentGrantAccessConfirmTag).assertIsNotEnabled()
    }
}
