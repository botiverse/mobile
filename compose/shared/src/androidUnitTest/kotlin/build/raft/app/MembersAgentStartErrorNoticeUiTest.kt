@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentArchiveWorkspaceChoice
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentLifecycleActionResult
import build.raft.app.data.AppLocale
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.DataResult
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentDetailCallbacks
import build.raft.app.members.MembersAgentDetailLoadState
import build.raft.app.members.MembersAgentDetailPresentation
import build.raft.app.members.MembersAgentDetailTab
import build.raft.app.members.MembersAgentOfflineComputerInputs
import build.raft.app.members.MembersAgentPanelNotice
import build.raft.app.members.MembersAgentPanelNoticeKind
import build.raft.app.members.MembersAgentStartErrorNoticeTestTags
import build.raft.app.members.MembersDetailActions
import build.raft.app.members.MembersDetailContent
import build.raft.app.members.MembersMachineRunLabel
import build.raft.app.members.MembersMachineStatusRow
import build.raft.app.members.reconciledFor
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for Agent Detail Start 504 reconciliation & panel notice behavior
 * (botiverse/slock #19512 / #triage:#922):
 * - Order 2 (504 settles before live online arrives): banner renders generic copy, auto-clears
 *   when live Online arrives, and stays gone if the agent later transitions back to Offline.
 * - Order 1 (live Working arrives before 504 settles): banner never flashes.
 * - Stop and Copy-diagnostics failures stay visible while the agent is Online/Working until
 *   explicitly dismissed.
 * - Explicit 403 refusal surfaces the server's human sentence.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h780dp-xhdpi")
class MembersAgentStartErrorNoticeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    private val agentId = MemberId("agent-504")

    private fun statusState(status: AgentStatus): RaftAgentStatusIndicatorState =
        RaftAgentStatusIndicatorState(
            status = status,
            color = Color.Gray,
            label = status.label,
            external = false,
        )

    private fun sampleMember(): MemberProfile =
        MemberProfile(
            id = agentId,
            displayName = "Atlas",
            handle = "atlas",
            kind = MemberKind.Agent,
            serverId = ServerId("srv-1"),
            agentCreatorUserId = "user-1",
            agentCreatorType = "human",
            permissionBadges = listOf("computer:Studio Mac", "computer-id:mac-1"),
        )

    private fun sampleDetail(): AgentDetailSnapshot =
        AgentDetailSnapshot(
            agentId = agentId,
            summary =
                AgentDetailSummary(
                    id = agentId.value,
                    name = "atlas",
                    displayName = "Atlas",
                    runtime = "codex",
                    model = "gpt-5.4",
                    status = "stopped",
                    activity = "offline",
                    machineId = "mac-1",
                    machineName = "Studio Mac",
                    creatorId = "user-1",
                    creatorType = "human",
                ),
            directMessages = emptyList(),
            reminders = emptyList(),
            activity = emptyList(),
        )

    @Composable
    private fun DetailHost(
        agentProfileV2Enabled: Boolean,
        statusFlow: MutableStateFlow<RaftAgentStatusIndicatorState?>,
        onLifecycleAction: suspend (MemberId, MembersAgentLifecycleAction, AgentArchiveWorkspaceChoice) -> DataResult<AgentLifecycleActionResult>,
        onCopyDiagnostics: (String) -> Unit = {},
    ) {
        val member = remember { sampleMember() }
        val detail = remember { sampleDetail() }
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        val serverMembers =
            remember {
                SharedServerMembersState(
                    entriesByServerId =
                        mapOf(
                            "srv-1" to SharedServerMembersEntry(serverId = "srv-1", members = listOf(member))
                        )
                )
            }
        val resolver: RaftAgentStatusResolver = remember(statusFlow) { { _ -> statusFlow } }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                MembersDetailContent(
                    member = member,
                    currentUserId = "user-1",
                    currentServerId = "srv-1",
                    serverMembersState = serverMembers,
                    agentDetailState = MembersAgentDetailLoadState.Content(detail),
                    canViewPrivateAgentSurfaces = { _, _ -> true },
                    canManageAgent = { _, _ -> true },
                    machineStatusRow = {
                        MembersMachineStatusRow.Machine(
                            online = true,
                            runLabel = MembersMachineRunLabel.ComputerVersion("1.4.2"),
                        )
                    },
                    offlineComputerInputs =
                        MembersAgentOfflineComputerInputs(
                            machines =
                                listOf(
                                    ComputerSummary(
                                        id = "mac-1",
                                        name = "Studio Mac",
                                        status = ComputerStatus.Online,
                                        statusVersion = 1L,
                                        apiKeyPrefix = "rk_live",
                                        runtimes = listOf("codex"),
                                        daemonVersion = null,
                                        computerVersion = "1.4.2",
                                        isComputer = true,
                                        hostname = "studio-mac.local",
                                        os = "darwin",
                                        description = null,
                                        lastHeartbeat = "2026-12-18T12:00:00Z",
                                        createdAt = "2026-11-01T00:00:00Z",
                                        agentCount = 1,
                                    )
                                )
                        ),
                    actions =
                        MembersDetailActions(
                            onBack = {},
                            onOpenDirectMessage = {},
                            onOpenComputer = {},
                            onCopyMemberId = {},
                            onOpenUrl = {},
                            onUnavailableAction = {},
                        ),
                    agentCallbacks =
                        MembersAgentDetailCallbacks(
                            onUpdateAgentProfile = null,
                            onUploadAgentAvatar = null,
                            onAgentLifecycleAction = onLifecycleAction,
                            agentWorkspaceTreeLoader = null,
                            agentWorkspaceChildrenLoader = null,
                            onCopyAgentDiagnostics = onCopyDiagnostics,
                            onReportAgentIssue = null,
                        ),
                    timeContext = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = 1_797_508_800_000L),
                    presentation =
                        MembersAgentDetailPresentation(
                            initialAgentTab = MembersAgentDetailTab.Profile,
                            agentProfileV2Enabled = agentProfileV2Enabled,
                            agentPanelTabOrderReady = true,
                        ),
                    agentStatusResolver = resolver,
                )
            }
        }
    }

    @Test
    fun purePanelNoticeReconciliationHandlesStartVsOtherAndAgentSwitch() {
        val startNotice = MembersAgentPanelNotice(agentId, MembersAgentPanelNoticeKind.Start, "Couldn't start the agent. Try again.")
        val stopNotice = MembersAgentPanelNotice(agentId, MembersAgentPanelNoticeKind.Other, "Failed to stop agent")

        assertEquals(startNotice, startNotice.reconciledFor(agentId, AgentStatus.Offline))
        assertEquals(startNotice, startNotice.reconciledFor(agentId, AgentStatus.Error))
        assertNull(startNotice.reconciledFor(agentId, AgentStatus.Online))
        assertNull(startNotice.reconciledFor(agentId, AgentStatus.Working))
        assertNull(startNotice.reconciledFor(agentId, AgentStatus.Thinking))
        assertNull(startNotice.reconciledFor(MemberId("other-agent"), AgentStatus.Offline))

        assertEquals(stopNotice, stopNotice.reconciledFor(agentId, AgentStatus.Online))
        assertEquals(stopNotice, stopNotice.reconciledFor(agentId, AgentStatus.Working))
        assertEquals(stopNotice, stopNotice.reconciledFor(agentId, AgentStatus.Thinking))
        assertNull(stopNotice.reconciledFor(MemberId("other-agent"), AgentStatus.Online))
    }

    @Test
    fun order2Start504ClearsAutomaticallyOnLiveOnlineAndDoesNotReappearWhenOfflineLater() = runRobolectricComposeUiTest {
        val statusFlow = MutableStateFlow<RaftAgentStatusIndicatorState?>(statusState(AgentStatus.Offline))
        setContent {
            DetailHost(
                agentProfileV2Enabled = true,
                statusFlow = statusFlow,
                onLifecycleAction = { _, _, _ ->
                    DataResult.Error(
                        ScreenError(
                            code = "server_unavailable",
                            serverCode = "machine_affinity_replay_timeout",
                            serverMessage = "Timed out routing request to machine owner replica",
                            httpStatus = 504,
                            traceId = null,
                        )
                    )
                },
            )
        }
        waitForIdle()

        onNodeWithTag("agent-profile-start").assertIsDisplayed().performClick()
        waitForIdle()

        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertIsDisplayed()
        onNodeWithText("Couldn't start the agent. Try again.").assertIsDisplayed()
        onNodeWithText("Timed out routing request to machine owner replica").assertDoesNotExist()

        // Live online arrives after the 504 -> stale Start banner clears automatically.
        statusFlow.value = statusState(AgentStatus.Online)
        waitForIdle()
        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertDoesNotExist()

        // If the agent later goes offline again, the cleared Start error MUST NOT reappear.
        statusFlow.value = statusState(AgentStatus.Offline)
        waitForIdle()
        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertDoesNotExist()
    }

    @Test
    fun order1Start504NeverShowsBannerWhenLiveWorkingArrivesBefore504Settles() = runRobolectricComposeUiTest {
        val statusFlow = MutableStateFlow<RaftAgentStatusIndicatorState?>(statusState(AgentStatus.Offline))
        val gate = CompletableDeferred<DataResult<AgentLifecycleActionResult>>()
        setContent {
            DetailHost(
                agentProfileV2Enabled = true,
                statusFlow = statusFlow,
                onLifecycleAction = { _, _, _ -> gate.await() },
            )
        }
        waitForIdle()

        onNodeWithTag("agent-profile-start").assertIsDisplayed().performClick()
        waitForIdle()

        // Live working arrives BEFORE the 504 settles.
        statusFlow.value = statusState(AgentStatus.Working)
        waitForIdle()

        gate.complete(
            DataResult.Error(
                ScreenError(
                    code = "server_unavailable",
                    serverCode = "machine_affinity_replay_timeout",
                    serverMessage = "Timed out routing request to machine owner replica",
                    httpStatus = 504,
                    traceId = null,
                )
            )
        )
        waitForIdle()

        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertDoesNotExist()
    }

    @Test
    fun stopFailureStaysVisibleWhileOnlineUntilDismissed() = runRobolectricComposeUiTest {
        val statusFlow = MutableStateFlow<RaftAgentStatusIndicatorState?>(statusState(AgentStatus.Online))
        setContent {
            DetailHost(
                agentProfileV2Enabled = true,
                statusFlow = statusFlow,
                onLifecycleAction = { _, _, _ ->
                    DataResult.Error(
                        ScreenError(
                            code = "server_unavailable",
                            serverMessage = "Internal error",
                            httpStatus = 500,
                            traceId = null,
                        )
                    )
                },
            )
        }
        waitForIdle()

        onNodeWithTag("agent-profile-root-scroll").performScrollToNode(hasTestTag("agent-stop-action"))
        onNodeWithTag("agent-stop-action").assertIsDisplayed().performClick()
        waitForIdle()

        // Confirm Stop in dialog.
        onNodeWithText("Stop").assertIsDisplayed().performClick()
        waitForIdle()

        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertIsDisplayed()
        onNodeWithText("Failed to stop agent").assertIsDisplayed()

        // Further online/working updates MUST NOT clear a Stop failure banner.
        statusFlow.value = statusState(AgentStatus.Working)
        waitForIdle()
        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertIsDisplayed()
        onNodeWithText("Failed to stop agent").assertIsDisplayed()

        // Explicit close dismisses it.
        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Dismiss).performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertDoesNotExist()
    }

    @Test
    fun copyDiagnosticsFailureStaysVisibleWhileOnlineAndExplicit403ShowsServerSentenceInV1() = runRobolectricComposeUiTest {
        val statusFlow = MutableStateFlow<RaftAgentStatusIndicatorState?>(statusState(AgentStatus.Offline))
        setContent {
            DetailHost(
                agentProfileV2Enabled = false,
                statusFlow = statusFlow,
                onLifecycleAction = { _, _, _ ->
                    DataResult.NoPermission(
                        PermissionBlocker(
                            code = "server_forbidden",
                            serverMessage = "Only the agent's owner can start it.",
                            traceId = null,
                        )
                    )
                },
                onCopyDiagnostics = { throw IllegalStateException("clipboard blocked") },
            )
        }
        waitForIdle()

        // Scroll to v1 Actions section and tap Start -> 403 refusal surfaces server's sentence.
        onNodeWithTag("member-detail-tab-scroll-profile").performScrollToNode(hasTestTag("agent-start-action"))
        onNodeWithTag("agent-start-action").assertIsDisplayed().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertIsDisplayed()
        onNodeWithText("Only the agent's owner can start it.").assertIsDisplayed()

        // Transitioning to Online clears the Start notice; copy failure afterwards stays visible while Online.
        statusFlow.value = statusState(AgentStatus.Online)
        waitForIdle()
        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertDoesNotExist()

        onNodeWithTag("member-detail-tab-scroll-profile").performScrollToNode(hasTestTag("agent-copy-diagnostic-action"))
        onNodeWithTag("agent-copy-diagnostic-action").assertIsDisplayed().performClick()
        waitForIdle()
        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertIsDisplayed()
        onNodeWithText("Failed to copy diagnostic info").assertIsDisplayed()

        statusFlow.value = statusState(AgentStatus.Working)
        waitForIdle()
        onNodeWithTag(MembersAgentStartErrorNoticeTestTags.Notice).assertIsDisplayed()
        onNodeWithText("Failed to copy diagnostic info").assertIsDisplayed()
    }
}
