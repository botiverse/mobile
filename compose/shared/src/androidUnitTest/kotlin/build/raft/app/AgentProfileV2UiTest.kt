@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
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
import build.raft.app.data.AgentAppLoginItem
import build.raft.app.data.AgentAppLoginLoadState
import build.raft.app.data.AgentAppLoginSnapshot
import build.raft.app.data.AgentAppLoginType
import build.raft.app.data.AgentChannelSummary
import build.raft.app.data.AgentCreatorSummary
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentDmSummary
import build.raft.app.data.AgentMigrationState
import build.raft.app.data.AgentProfileUpdateRequest
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.AgentSkillGroup
import build.raft.app.data.AgentSkillPathGroup
import build.raft.app.data.AgentSkillSummary
import build.raft.app.data.AgentSkillsSnapshot
import build.raft.app.data.AgentSkillsState
import build.raft.app.data.AppLocale
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.DataResult
import build.raft.app.data.RaftProGateDecision
import build.raft.app.data.RuntimeAccountUsageWindow
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentCardOriginInputs
import build.raft.app.members.MembersAgentDetailCallbacks
import build.raft.app.members.MembersAgentDetailLoadState
import build.raft.app.members.MembersAgentDetailPresentation
import build.raft.app.members.MembersAgentOfflineComputerInputs
import build.raft.app.members.MembersAgentProfileEditAuthority
import build.raft.app.members.MembersAgentRuntimeModelInputs
import build.raft.app.members.MembersDetailActions
import build.raft.app.members.MembersDetailContent
import build.raft.app.members.MembersMachineRunLabel
import build.raft.app.members.MembersMachineStatusRow
import build.raft.app.members.profilev2.AgentProfileV2AccountUsage
import build.raft.app.members.profilev2.AgentProfileV2ExpandingRow
import build.raft.app.members.profilev2.AgentProfileV2RunsOnCard
import build.raft.app.members.profilev2.writeRememberedAgentProfileV2OpenRow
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
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for grouped Agent Profile v2 behind `agent_profile_v2`
 * (`#wg-mobile-sync:#557`, botiverse/slock `#19341`/`#19353`/`#19358`/`#19365`/`#19389`/`#19395`):
 * - Flag OFF keeps existing v1 tabbed profile untouched.
 * - Flag ON renders grouped sections (Runs on, Works in, About, Actions), inline description
 *   with 4-line fold/expand and "Add a description", sticky header identity on scroll, in-row
 *   Role selector, in-place expanding Computer panel (2-column facts, Open link, inset Move) and
 *   Runtime & model panel (with Account windows), Usage row, and Activity push navigation.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h780dp-xhdpi")
class AgentProfileV2UiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        writeRememberedAgentProfileV2OpenRow(null)
    }

    @AfterTest
    fun tearDown() {
        writeRememberedAgentProfileV2OpenRow(null)
        StringDesc.localeType = previousLocale
    }

    private fun sampleMember(
        description: String? = "Line 1\nLine 2\nLine 3\nLine 4\nLine 5 extra detail",
        serverRole: String = "member",
    ): MemberProfile =
        MemberProfile(
            id = MemberId("agent-1"),
            displayName = "Atlas",
            handle = "atlas",
            kind = MemberKind.Agent,
            serverId = ServerId("srv-1"),
            serverRole = serverRole,
            description = description,
            permissionBadges = listOf("computer-id:mac-1", "computer:Mac Studio"),
        )

    private fun sampleComputer(): ComputerSummary =
        ComputerSummary(
            id = "mac-1",
            name = "Mac Studio",
            status = ComputerStatus.Online,
            statusVersion = 1L,
            apiKeyPrefix = "rk_live",
            runtimes = listOf("claude"),
            daemonVersion = null,
            computerVersion = "1.4.2",
            isComputer = true,
            hostname = "mac-studio.local",
            os = "darwin arm64",
            description = null,
            lastHeartbeat = "2026-12-17T12:00:00Z",
            createdAt = "2026-11-01T00:00:00Z",
        )

    private fun sampleDetail(
        description: String? = "Line 1\nLine 2\nLine 3\nLine 4\nLine 5 extra detail",
        serverRole: String = "member",
        runtime: String = "claude",
    ): AgentDetailSnapshot =
        AgentDetailSnapshot(
            agentId = MemberId("agent-1"),
            summary =
                AgentDetailSummary(
                    id = "agent-1",
                    name = "atlas",
                    displayName = "Atlas",
                    description = description,
                    serverRole = serverRole,
                    status = "active",
                    runtime = runtime,
                    model = "claude-opus-4-6",
                    reasoning = "high",
                    machineId = "mac-1",
                    machineName = "Mac Studio",
                    creatorId = "user-1",
                    creatorType = "human",
                    creator = AgentCreatorSummary(type = "human", id = "user-1", name = "alice", displayName = "Alice"),
                    createdAt = "2026-11-01T00:00:00Z",
                ),
            channels = listOf(AgentChannelSummary(id = "ch-1", name = "general")),
            directMessages = listOf(AgentDmSummary(id = "dm-1", peerId = "user-1", peerName = "Alice")),
            reminders = listOf(AgentReminderSummary(id = "rem-1", title = "Daily triage")),
            activity = emptyList(),
            skills =
                AgentSkillsSnapshot(
                    agentId = MemberId("agent-1"),
                    state = AgentSkillsState.Ok,
                    groups =
                        listOf(
                            AgentSkillGroup(
                                title = "Global",
                                paths =
                                    listOf(
                                        AgentSkillPathGroup(
                                            path = "/skills",
                                            skills = listOf(AgentSkillSummary("deploy", "Deploy helper")),
                                        )
                                    ),
                            )
                        ),
                ),
            appLogins =
                AgentAppLoginSnapshot(
                    agentId = MemberId("agent-1"),
                    loadState = AgentAppLoginLoadState.Content,
                    items =
                        listOf(
                            AgentAppLoginItem(
                                id = "grant-1",
                                type = AgentAppLoginType.Active,
                                clientId = "github",
                                clientName = "GitHub",
                            )
                        ),
                ),
            fromSeed = false,
        )

    @Composable
    private fun ProfileHost(
        agentProfileV2Enabled: Boolean,
        member: MemberProfile = sampleMember(),
        detail: AgentDetailSnapshot = sampleDetail(),
        canManage: Boolean = true,
        canViewPrivate: Boolean = true,
        onOpenComputer: () -> Unit = {},
        onUpdateAgentProfile: (suspend (AgentProfileUpdateRequest) -> DataResult<MemberProfile>)? = null,
    ) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        val otherAgent =
            MemberProfile(
                id = MemberId("agent-2"),
                displayName = "Beacon",
                handle = "beacon",
                kind = MemberKind.Agent,
                serverId = ServerId("srv-1"),
                permissionBadges = listOf("computer-id:mac-1"),
            )
        val serverMembers =
            SharedServerMembersState(
                entriesByServerId =
                    mapOf(
                        "srv-1" to SharedServerMembersEntry(serverId = "srv-1", members = listOf(member, otherAgent))
                    )
            )
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                MembersDetailContent(
                    member = member,
                    currentUserId = "user-1",
                    currentServerId = "srv-1",
                    serverMembersState = serverMembers,
                    agentDetailState = MembersAgentDetailLoadState.Content(detail),
                    agentProfileEditAuthority =
                        MembersAgentProfileEditAuthority(
                            memberId = member.id,
                            environmentId = "https://raft.example",
                            accountId = "user-1",
                            serverId = ServerId("srv-1"),
                            profileGeneration = 1L,
                        ),
                    canViewPrivateAgentSurfaces = { _, _ -> canViewPrivate },
                    canManageAgent = { _, _ -> canManage },
                    machineStatusRow = {
                        MembersMachineStatusRow.Machine(
                            online = true,
                            runLabel = MembersMachineRunLabel.ComputerVersion("1.4.2"),
                        )
                    },
                    offlineComputerInputs = MembersAgentOfflineComputerInputs(machines = listOf(sampleComputer())),
                    actions =
                        MembersDetailActions(
                            onBack = {},
                            onOpenDirectMessage = {},
                            onOpenComputer = onOpenComputer,
                            onCopyMemberId = {},
                            onOpenUrl = {},
                            onUnavailableAction = {},
                        ),
                    agentCallbacks =
                        MembersAgentDetailCallbacks(
                            onUpdateAgentProfile = onUpdateAgentProfile,
                            onUploadAgentAvatar = null,
                            onAgentLifecycleAction = null,
                            agentWorkspaceTreeLoader = null,
                            agentWorkspaceChildrenLoader = null,
                            onCopyAgentDiagnostics = {},
                            onReportAgentIssue = null,
                        ),
                    timeContext = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = 1_797_508_800_000L),
                    presentation =
                        MembersAgentDetailPresentation(
                            agentProfileV2Enabled = agentProfileV2Enabled,
                            stableVisualCapture = true,
                        ),
                )
            }
        }
    }

    @Test
    fun flagOffKeepsV1TabbedProfileUntouched() = runRobolectricComposeUiTest {
        setContent {
            ProfileHost(agentProfileV2Enabled = false)
        }
        waitForIdle()

        onNodeWithTag("agent-profile-v2").assertDoesNotExist()
        onNodeWithTag("agent-profile-group-runs-on").assertDoesNotExist()
        onNodeWithTag("agent-profile-footer").assertDoesNotExist()
        onAllNodesWithText("Atlas").onFirst().assertIsDisplayed()
    }

    @Test
    fun flagOnRendersGroupedSectionsInlineDescriptionAndHeaderIdentity() = runRobolectricComposeUiTest {
        setContent {
            ProfileHost(agentProfileV2Enabled = true)
        }
        waitForIdle()

        onNodeWithTag("agent-profile-v2").assertIsDisplayed()
        onNodeWithTag("agent-profile-head").assertIsDisplayed()
        onNodeWithTag("agent-profile-description").assertIsDisplayed()
        onNodeWithTag("agent-profile-description-toggle").assertIsDisplayed()
        onNodeWithText("Show more").assertIsDisplayed()
        onNodeWithTag("agent-profile-description-toggle").performClick()
        waitForIdle()
        onNodeWithText("Collapse").assertIsDisplayed()

        // slock #19555: the header names the agent at the top too, above the head block.
        onNodeWithTag("agent-profile-v2-identity").assertIsDisplayed()
        onNodeWithTag("agent-profile-v2-header-avatar").assertIsDisplayed()
        onNodeWithTag("agent-profile-v2-header-name", useUnmergedTree = true).assertTextEquals("Atlas")
        onNodeWithTag("agent-profile-v2-header-meta", useUnmergedTree = true).assertTextEquals("@atlas")

        // And still after scrolling.
        onNodeWithTag("agent-profile-root-scroll").performScrollToNode(hasTestTag("agent-actions-group"))
        waitForIdle()
        onNodeWithTag("agent-profile-v2-identity").assertIsDisplayed()
        onNodeWithTag("agent-profile-footer").assertIsDisplayed()
    }

    @Test
    fun headerKeepsMessageAndFoldsRestartResetIntoOverflowOnAPhone() = runRobolectricComposeUiTest {
        setContent {
            ProfileHost(agentProfileV2Enabled = true)
        }
        waitForIdle()

        // Message is its own button in the header, beside the footer's.
        onNodeWithTag("agent-profile-message").assertIsDisplayed()
        // 390dp is under web's 480px container: the runtime controls sit in ⋯, not inline.
        onNodeWithTag("agent-profile-inline-actions").assertDoesNotExist()
        onNodeWithTag("agent-profile-overflow-trigger").performClick()
        waitForIdle()
        // The Actions group below names it too, so read the label off the menu item itself.
        onNodeWithTag("agent-profile-overflow-restart-reset").assertIsDisplayed().assertTextContains("Restart / reset")
        // Presence not resolved in this host: neither Start nor Stop is offered.
        onNodeWithTag("agent-profile-overflow-start-stop").assertDoesNotExist()
    }

    @Test
    fun headerOffersOnlyWhatTheViewerAndTheAgentAllow() = runRobolectricComposeUiTest {
        var canManage by mutableStateOf(false)
        var appManaged by mutableStateOf(false)
        setContent {
            ProfileHost(
                agentProfileV2Enabled = true,
                member = if (appManaged) sampleMember().copy(managedByAppInstallId = "install-1") else sampleMember(),
                canManage = canManage,
            )
        }
        waitForIdle()

        // Not a manager: Message only, nothing to fold.
        onNodeWithTag("agent-profile-message").assertIsDisplayed()
        onNodeWithTag("agent-profile-overflow-trigger").assertDoesNotExist()

        // An App's identity is the App's to run: still Message, no runtime controls.
        canManage = true
        appManaged = true
        waitForIdle()
        onNodeWithTag("agent-profile-v2-identity").assertIsDisplayed()
        onNodeWithTag("agent-profile-message").assertIsDisplayed()
        onNodeWithTag("agent-profile-overflow-trigger").assertDoesNotExist()
    }

    @Test
    fun emptyDescriptionOffersAddDescriptionLinkForManagers() = runRobolectricComposeUiTest {
        setContent {
            ProfileHost(
                agentProfileV2Enabled = true,
                member = sampleMember(description = null),
                detail = sampleDetail(description = null),
                canManage = true,
            )
        }
        waitForIdle()

        onNodeWithTag("agent-profile-add-description").assertIsDisplayed()
        onNodeWithText("Add a description").assertIsDisplayed()
    }

    @Test
    fun inRowRoleSelectorSavesRoleChangeImmediately() = runRobolectricComposeUiTest {
        val captured = mutableListOf<AgentProfileUpdateRequest>()
        setContent {
            ProfileHost(
                agentProfileV2Enabled = true,
                onUpdateAgentProfile = { req ->
                    captured += req
                    DataResult.Content(sampleMember(serverRole = req.serverRole ?: "member"))
                },
            )
        }
        waitForIdle()

        onNodeWithTag("agent-profile-root-scroll").performScrollToNode(hasTestTag("agent-profile-group-about"))
        waitForIdle()
        onNodeWithTag("agent-profile-role-select").performClick()
        waitForIdle()
        onNodeWithTag("agent-profile-role-option-admin").performClick()
        waitForIdle()

        assertEquals(1, captured.size)
        assertTrue(captured.single().includeServerRole)
        assertEquals("admin", captured.single().serverRole)
    }

    @Test
    fun runsOnComputerPanelExpandsInPlaceWithFactsOpenLinkAndInsetMove() = runRobolectricComposeUiTest {
        var openComputerCount = 0
        var editRuntimeCount = 0
        setContent {
            var openRow by remember { mutableStateOf<AgentProfileV2ExpandingRow?>(null) }
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize()) {
                    AgentProfileV2RunsOnCard(
                        member = sampleMember(),
                        summary = sampleDetail().summary,
                        isExternalAgent = false,
                        machineStatusRow =
                            MembersMachineStatusRow.Machine(
                                online = true,
                                runLabel = MembersMachineRunLabel.ComputerVersion("1.4.2"),
                            ),
                        computer = sampleComputer(),
                        agentsOnComputerCount = 2,
                        onOpenComputer = { openComputerCount += 1 },
                        cardOrigin = MembersAgentCardOriginInputs(),
                        runtimeModels = MembersAgentRuntimeModelInputs(),
                        agentStatusIndicatorState = null,
                        serverId = "srv-1",
                        timeContext = RaftTimeContext(localOffsetMinutes = 0),
                        accountUsage =
                            AgentProfileV2AccountUsage.Windows(
                                windows =
                                    listOf(
                                        RuntimeAccountUsageWindow(
                                            id = "w5h",
                                            label = "5-hour",
                                            status = RuntimeAccountUsageWindowStatus.Ok,
                                            usedRatio = 0.85,
                                            resetsAt = null,
                                        )
                                    ),
                                warn = true,
                            ),
                        openRow = openRow,
                        onToggleRow = { tapped ->
                            openRow = if (openRow == tapped) null else tapped
                        },
                        onEditRuntime = { editRuntimeCount += 1 },
                        hasMigration = true,
                        migrationContent = { expanded ->
                            AgentMigrationSection(
                                state = AgentMigrationState(agentId = MemberId("agent-1"), loaded = true),
                                inputs =
                                    AgentMigrationSectionInputs(
                                        sourceMachineId = "mac-1",
                                        computers = emptyList(),
                                        hostedAvailable = false,
                                        proGate = RaftProGateDecision.Allowed,
                                        proGateChecking = false,
                                        onIntent = {},
                                        onOpenBilling = {},
                                        onCopy = {},
                                        formatTimestamp = { null },
                                        onAgentPlacementChanged = {},
                                    ),
                                inPanel = true,
                                visible = expanded,
                            )
                        },
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag("agent-profile-computer-panel").assertDoesNotExist()
        onNodeWithTag("agent-profile-row-computer").performClick()
        waitForIdle()

        onNodeWithTag("agent-profile-computer-panel").assertIsDisplayed()
        onNodeWithTag("agent-computer-connection", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("macOS arm64", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("v1.4.2", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("agent-computer-agents", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("agent-profile-computer-open").performClick()
        assertEquals(1, openComputerCount)
        onNodeWithTag("agent-profile-computer-move").assertIsDisplayed()

        // Expanding Runtime & model collapses Computer in place and shows Account windows + Edit.
        onNodeWithTag("agent-profile-row-runtime").performClick()
        waitForIdle()
        onNodeWithTag("agent-profile-computer-panel").assertDoesNotExist()
        onNodeWithTag("agent-profile-runtime-panel").assertIsDisplayed()
        onNodeWithTag("agent-profile-account").assertIsDisplayed()
        onNodeWithText("85% used").assertIsDisplayed()
        onNodeWithTag("agent-profile-runtime-change").performClick()
        assertEquals(1, editRuntimeCount)
    }

    @Test
    fun nowCardNavigatesToActivityAndUsageRowNavigatesToUsageSubPage() = runRobolectricComposeUiTest {
        setContent {
            ProfileHost(agentProfileV2Enabled = true)
        }
        waitForIdle()

        onNodeWithTag("agent-profile-now").performClick()
        waitForIdle()
        onNodeWithTag("agent-profile-page-activity").assertIsDisplayed()
        onNodeWithText("Activity").assertIsDisplayed()

        onNodeWithTag("agent-profile-v2-pushed-back").performClick()
        waitForIdle()
        onNodeWithTag("agent-profile-head").assertIsDisplayed()

        onNodeWithTag("agent-profile-root-scroll").performScrollToNode(hasTestTag("agent-profile-row-usage"))
        waitForIdle()
        onNodeWithTag("agent-profile-row-usage").performClick()
        waitForIdle()
        onNodeWithTag("agent-profile-page-usage").assertIsDisplayed()
        onNodeWithText("Usage").assertIsDisplayed()
    }
}
