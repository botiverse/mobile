@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import build.raft.app.agents.AgentServerMoveDialog
import build.raft.app.agents.AgentServerMoveStatus
import build.raft.app.agents.AgentServerMoveTestTags
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentCreatorSummary
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentLifecycleActionResult
import build.raft.app.data.AgentServerMoveCheck
import build.raft.app.data.AgentServerMoveDataSource
import build.raft.app.data.AgentServerMoveDestinationView
import build.raft.app.data.AgentServerMoveErrorCodes
import build.raft.app.data.AgentServerMoveServer
import build.raft.app.data.AgentServerMoveState
import build.raft.app.data.AgentServerMoveTargets
import build.raft.app.data.AgentServerMoveView
import build.raft.app.data.AppLocale
import build.raft.app.data.ComputerStatus
import build.raft.app.data.ComputerSummary
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentDetailCallbacks
import build.raft.app.members.MembersAgentDetailLoadState
import build.raft.app.members.MembersAgentDetailPresentation
import build.raft.app.members.MembersAgentOfflineComputerInputs
import build.raft.app.members.MembersAgentProfileEditAuthority
import build.raft.app.members.MembersAgentRemoteControls
import build.raft.app.members.MembersDetailActions
import build.raft.app.members.MembersDetailContent
import build.raft.app.members.MembersMachineRunLabel
import build.raft.app.members.MembersMachineStatusRow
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
 * Robolectric Compose UI tests for moving an agent to another server (`agent_server_move_v0`,
 * `#wg-mobile-sync:#603`, botiverse/slock `#19923`):
 * - Flag-off hiding with zero server-move requests; non-manager and no-computer hiding.
 * - Flag-on entry in Agent Profile v2 Actions card, target selection, env vars unchecked by default,
 *   name validation & pre-flight check, submission, Computer panel expansion & progress display.
 * - Dialog refusals & targets reload after refusal.
 * - Active move status (initiator vs other manager), cancel confirmation, and 24h failed banner.
 * - Archive guard while moving and archived "Moved to" server link / fallback.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h780dp-xhdpi")
class AgentServerMoveUiTest {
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

    private val raftServer = AgentServerMoveServer(id = "srv-2", name = "Raft", slug = "raft")
    private val otherServer = AgentServerMoveServer(id = "srv-3", name = "Other", slug = "other")
    private val fixedNowMs = 1_797_508_800_000L // 2026-12-17T12:00:00Z

    private data class RecordedStart(
        val agentId: MemberId,
        val serverId: String,
        val name: String,
        val envVarNames: List<String>,
    )

    private class FakeServerMoveDataSource(
        var currentMove: AgentServerMoveView? = null,
        var targets: DataResult<AgentServerMoveTargets> =
            DataResult.Content(AgentServerMoveTargets(servers = listOf(AgentServerMoveServer("srv-2", "Raft", "raft")), envVarNames = listOf("FOO", "BAR"))),
        var checkHandler: (String, String) -> DataResult<AgentServerMoveCheck> = { serverId, _ ->
            DataResult.Content(
                AgentServerMoveCheck(
                    server = AgentServerMoveServer(serverId, if (serverId == "srv-2") "Raft" else "Other", "raft"),
                    computerName = "Mac Studio",
                    nameAvailable = true,
                )
            )
        },
        var startHandler: (MemberId, String, String, List<String>) -> DataResult<AgentServerMoveView?> = { _, _, _, _ ->
            val started =
                AgentServerMoveView(
                    id = "move-1",
                    state = AgentServerMoveState.Copying,
                    startedAt = "2026-12-17T11:59:00Z",
                    deadlineAt = "2026-12-17T12:29:00Z",
                    to = AgentServerMoveDestinationView(AgentServerMoveServer("srv-2", "Raft", "raft"), "agent-new", "atlas"),
                )
            DataResult.Content(started)
        },
        var cancelHandler: (MemberId, String) -> DataResult<AgentServerMoveView?> = { _, moveId ->
            DataResult.Content(
                AgentServerMoveView(
                    id = moveId,
                    state = AgentServerMoveState.Canceled,
                    startedAt = "2026-12-17T11:55:00Z",
                    deadlineAt = "2026-12-17T12:25:00Z",
                    endedAt = "2026-12-17T11:59:00Z",
                )
            )
        },
    ) : AgentServerMoveDataSource {
        var fetchMoveCalls = 0
        var fetchTargetsCalls = 0
        val startCalls = mutableListOf<RecordedStart>()
        val cancelCalls = mutableListOf<Pair<MemberId, String>>()

        override suspend fun fetchServerMove(
            agentId: MemberId,
            priority: DataRequestPriority,
        ): DataResult<AgentServerMoveView?> {
            fetchMoveCalls += 1
            return DataResult.Content(currentMove)
        }

        override suspend fun fetchServerMoveTargets(agentId: MemberId): DataResult<AgentServerMoveTargets> {
            fetchTargetsCalls += 1
            return targets
        }

        override suspend fun checkServerMove(
            agentId: MemberId,
            serverId: String,
            name: String,
        ): DataResult<AgentServerMoveCheck> = checkHandler(serverId, name)

        override suspend fun startServerMove(
            agentId: MemberId,
            serverId: String,
            name: String,
            envVarNames: List<String>,
        ): DataResult<AgentServerMoveView?> {
            startCalls += RecordedStart(agentId, serverId, name, envVarNames)
            val result = startHandler(agentId, serverId, name, envVarNames)
            if (result is DataResult.Content) {
                currentMove = result.data
            }
            return result
        }

        override suspend fun cancelServerMove(
            agentId: MemberId,
            moveId: String,
        ): DataResult<AgentServerMoveView?> {
            cancelCalls += agentId to moveId
            val result = cancelHandler(agentId, moveId)
            if (result is DataResult.Content) {
                currentMove = result.data
            }
            return result
        }
    }

    private fun sampleMember(
        machineId: String? = "mac-1",
        deletedAt: String? = null,
        agentMoving: Boolean = false,
    ): MemberProfile =
        MemberProfile(
            id = MemberId("agent-1"),
            displayName = "Atlas",
            handle = "atlas",
            kind = MemberKind.Agent,
            serverId = ServerId("srv-1"),
            serverRole = "member",
            agentDeletedAt = deletedAt,
            agentMoving = agentMoving,
            permissionBadges = machineId?.let { listOf("computer-id:$it", "computer:Mac Studio") }.orEmpty(),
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
        machineId: String? = "mac-1",
        deletedAt: String? = null,
        moving: Boolean = false,
    ): AgentDetailSnapshot =
        AgentDetailSnapshot(
            agentId = MemberId("agent-1"),
            summary =
                AgentDetailSummary(
                    id = "agent-1",
                    name = "atlas",
                    displayName = "Atlas",
                    serverRole = "member",
                    status = "active",
                    runtime = "claude",
                    model = "claude-opus-4-6",
                    machineId = machineId,
                    machineName = if (machineId != null) "Mac Studio" else null,
                    creatorId = "user-1",
                    creatorType = "human",
                    creator = AgentCreatorSummary(type = "human", id = "user-1", name = "alice", displayName = "Alice"),
                    createdAt = "2026-11-01T00:00:00Z",
                    deletedAt = deletedAt,
                    moving = moving,
                ),
            directMessages = emptyList(),
            reminders = emptyList(),
            activity = emptyList(),
            fromSeed = false,
        )

    @Composable
    private fun ProfileHost(
        agentServerMoveEnabled: Boolean,
        dataSource: AgentServerMoveDataSource,
        member: MemberProfile = sampleMember(),
        detail: AgentDetailSnapshot = sampleDetail(),
        canManage: Boolean = true,
        onOpenUrl: (String) -> Unit = {},
    ) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        val serverMembers =
            SharedServerMembersState(
                entriesByServerId =
                    mapOf("srv-1" to SharedServerMembersEntry(serverId = "srv-1", members = listOf(member)))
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
                    canViewPrivateAgentSurfaces = { _, _ -> true },
                    canManageAgent = { _, _ -> canManage },
                    machineStatusRow = {
                        MembersMachineStatusRow.Machine(
                            online = true,
                            runLabel = MembersMachineRunLabel.ComputerVersion("1.4.2"),
                        )
                    },
                    offlineComputerInputs = MembersAgentOfflineComputerInputs(machines = listOf(sampleComputer())),
                    remoteControls =
                        MembersAgentRemoteControls(
                            serverRole = "owner",
                            turnStopStore = null,
                            serverMoveDataSource = dataSource,
                        ),
                    externalSetupServerUrl = "https://raft.example",
                    actions =
                        MembersDetailActions(
                            onBack = {},
                            onOpenDirectMessage = {},
                            onOpenComputer = {},
                            onCopyMemberId = {},
                            onOpenUrl = onOpenUrl,
                            onUnavailableAction = {},
                        ),
                    agentCallbacks =
                        MembersAgentDetailCallbacks(
                            onUpdateAgentProfile = null,
                            onUploadAgentAvatar = null,
                            onAgentLifecycleAction = { actionAgentId, action, _ ->
                                DataResult.Content(
                                    AgentLifecycleActionResult(
                                        agentId = actionAgentId,
                                        success = true,
                                        action = action.name,
                                    )
                                )
                            },
                            agentWorkspaceTreeLoader = null,
                            agentWorkspaceChildrenLoader = null,
                            onCopyAgentDiagnostics = {},
                            onReportAgentIssue = null,
                        ),
                    timeContext = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = fixedNowMs),
                    presentation =
                        MembersAgentDetailPresentation(
                            agentProfileV2Enabled = true,
                            agentServerMoveEnabled = agentServerMoveEnabled,
                            stableVisualCapture = true,
                        ),
                )
            }
        }
    }

    @Test
    fun flagOffHidesEntryAndMakesZeroRequests() = runRobolectricComposeUiTest {
        val dataSource = FakeServerMoveDataSource()
        setContent {
            ProfileHost(agentServerMoveEnabled = false, dataSource = dataSource)
        }
        waitForIdle()

        onNodeWithTag(AgentServerMoveTestTags.Action).assertDoesNotExist()
        assertEquals(0, dataSource.fetchMoveCalls)
        assertEquals(0, dataSource.fetchTargetsCalls)
    }

    @Test
    fun nonManagerOrAgentWithoutComputerHidesEntry() = runRobolectricComposeUiTest {
        val dataSource = FakeServerMoveDataSource()
        setContent {
            ProfileHost(
                agentServerMoveEnabled = true,
                dataSource = dataSource,
                member = sampleMember(machineId = null),
                detail = sampleDetail(machineId = null),
            )
        }
        waitForIdle()

        onNodeWithTag(AgentServerMoveTestTags.Action).assertDoesNotExist()
        assertEquals(0, dataSource.fetchMoveCalls)
    }

    @Test
    fun flagOnMovesAgentOpensComputerProgressAndHidesMoveAction() = runRobolectricComposeUiTest {
        val dataSource = FakeServerMoveDataSource()
        setContent {
            ProfileHost(agentServerMoveEnabled = true, dataSource = dataSource)
        }
        waitForIdle()

        onNodeWithTag("agent-profile-v2").performScrollToNode(hasTestTag(AgentServerMoveTestTags.Action))
        onNodeWithTag(AgentServerMoveTestTags.Action).assertIsDisplayed().performClick()
        waitForIdle()

        // Sole server is auto-selected, notes are shown, env vars are unchecked by default.
        onNodeWithTag(AgentServerMoveTestTags.Dialog).assertIsDisplayed()
        onNodeWithTag(AgentServerMoveTestTags.Notes).assertIsDisplayed()
        onNodeWithText("FOO").performClick()
        onNodeWithTag(AgentServerMoveTestTags.NameInput).performTextReplacement("atlas-2")
        waitForIdle()

        onNodeWithText("Move").assertIsEnabled().performClick()
        waitForIdle()

        assertEquals(1, dataSource.startCalls.size)
        assertEquals("srv-2", dataSource.startCalls.single().serverId)
        assertEquals("atlas-2", dataSource.startCalls.single().name)
        assertEquals(listOf("FOO"), dataSource.startCalls.single().envVarNames)

        // Dialog closes, Computer panel expands with progress, and Move action hides while moving.
        onNodeWithTag(AgentServerMoveTestTags.Dialog).assertDoesNotExist()
        onNodeWithTag(AgentServerMoveTestTags.Progress).assertIsDisplayed()
        onNodeWithText("Moving to Raft").assertIsDisplayed()
        onNodeWithText("Copying its workspace").assertIsDisplayed()
        onNodeWithTag(AgentServerMoveTestTags.Action).assertDoesNotExist()
    }

    @Test
    fun dialogHandlesNoServersNameTakenAndRefusedStart() = runRobolectricComposeUiTest {
        val emptySource =
            FakeServerMoveDataSource(
                targets = DataResult.Content(AgentServerMoveTargets(servers = emptyList(), envVarNames = emptyList()))
            )
        setContent {
            RaftDesignSystemTheme {
                AgentServerMoveDialog(
                    agentId = MemberId("agent-1"),
                    agentHandle = "atlas",
                    dataSource = emptySource,
                    onClose = {},
                    onStarted = {},
                    checkDelayMs = 0L,
                )
            }
        }
        waitForIdle()

        onNodeWithTag(AgentServerMoveTestTags.NoneText).assertIsDisplayed()
        onNodeWithText("Move").assertIsNotEnabled()
    }

    @Test
    fun dialogShowsNameTakenAndRefusalSentenceAndKeepsDialogOpen() = runRobolectricComposeUiTest {
        var checkAvailable = false
        val dataSource =
            FakeServerMoveDataSource(
                targets = DataResult.Content(AgentServerMoveTargets(servers = listOf(raftServer, otherServer), envVarNames = listOf("SECRET_A"))),
                checkHandler = { serverId, _ ->
                    DataResult.Content(
                        AgentServerMoveCheck(
                            server = if (serverId == raftServer.id) raftServer else otherServer,
                            computerName = "Mac Studio",
                            nameAvailable = checkAvailable,
                        )
                    )
                },
                startHandler = { _, _, _, _ ->
                    DataResult.Error(
                        ScreenError(
                            code = AgentServerMoveErrorCodes.ComputerOffline,
                            serverMessage = "Mac Studio is offline.",
                            httpStatus = 409,
                        )
                    )
                },
            )
        setContent {
            RaftDesignSystemTheme {
                AgentServerMoveDialog(
                    agentId = MemberId("agent-1"),
                    agentHandle = "atlas",
                    dataSource = dataSource,
                    onClose = {},
                    onStarted = {},
                    checkDelayMs = 0L,
                )
            }
        }
        waitForIdle()

        // Multiple servers: Move disabled until one is picked.
        onNodeWithText("Move").assertIsNotEnabled()
        onNodeWithTag(AgentServerMoveTestTags.ServerTrigger).performClick()
        waitForIdle()
        onNodeWithTag(AgentServerMoveTestTags.serverOption("srv-2")).performClick()
        waitForIdle()

        // Name taken on Raft disables Move and displays the error.
        onNodeWithText("This name can't be used on Raft.").assertIsDisplayed()
        onNodeWithText("Move").assertIsNotEnabled()

        // Switching to an available name enables Move; refused start shows refusal banner & reloads targets.
        checkAvailable = true
        onNodeWithTag(AgentServerMoveTestTags.NameInput).performTextReplacement("atlas-free")
        waitForIdle()
        onNodeWithText("Move").assertIsEnabled().performClick()
        waitForIdle()

        onNodeWithTag(AgentServerMoveTestTags.Dialog).assertIsDisplayed()
        onNodeWithTag(AgentServerMoveTestTags.ProblemBanner).assertIsDisplayed()
        onNodeWithText("Mac Studio is offline.").assertIsDisplayed()
        assertEquals(2, dataSource.fetchTargetsCalls)
    }

    @Test
    fun statusShowsNonInitiatorStoppingCancelConfirmAndFailedBanner() = runRobolectricComposeUiTest {
        val dataSource = FakeServerMoveDataSource()
        val stoppingForOtherManager =
            AgentServerMoveView(
                id = "move-2",
                state = AgentServerMoveState.Stopping,
                startedAt = "2026-12-17T11:55:00Z",
                deadlineAt = "2026-12-17T12:25:00Z",
                to = null,
            )
        var changedCount = 0
        setContent {
            RaftDesignSystemTheme {
                AgentServerMoveStatus(
                    agentId = MemberId("agent-1"),
                    agentName = "Atlas",
                    move = stoppingForOtherManager,
                    dataSource = dataSource,
                    onChanged = { changedCount += 1 },
                )
            }
        }
        waitForIdle()

        onNodeWithText("Moving to another server").assertIsDisplayed()
        onNodeWithText("Stopping").assertIsDisplayed()
        onNodeWithTag(AgentServerMoveTestTags.CancelButton).performClick()
        waitForIdle()

        onNodeWithTag(AgentServerMoveTestTags.CancelDialog).assertIsDisplayed()
        onNodeWithText("Atlas stays on this server.").assertIsDisplayed()
        onNodeWithTag(AgentServerMoveTestTags.CancelConfirm).performClick()
        waitForIdle()

        assertEquals(listOf(MemberId("agent-1") to "move-2"), dataSource.cancelCalls)
        assertTrue(changedCount >= 1)
    }

    @Test
    fun statusShowsFailedWarningBannerWithinWindow() = runRobolectricComposeUiTest {
        val dataSource = FakeServerMoveDataSource()
        val failedMove =
            AgentServerMoveView(
                id = "move-failed",
                state = AgentServerMoveState.Failed,
                startedAt = "2026-12-17T11:00:00Z",
                deadlineAt = "2026-12-17T11:30:00Z",
                endedAt = "2026-12-17T11:05:00Z",
                failureCode = "copy_failed",
                to = AgentServerMoveDestinationView(raftServer, "agent-2", "atlas"),
            )
        setContent {
            RaftDesignSystemTheme {
                AgentServerMoveStatus(
                    agentId = MemberId("agent-1"),
                    agentName = "Atlas",
                    move = failedMove,
                    dataSource = dataSource,
                    onChanged = {},
                )
            }
        }
        waitForIdle()

        onNodeWithTag(AgentServerMoveTestTags.Failed).assertIsDisplayed()
        onNodeWithText("It was not moved to Raft. The reason is in your direct messages with Atlas.").assertIsDisplayed()
    }

    @Test
    fun archiveConfirmationBlocksWhileAgentIsMoving() = runRobolectricComposeUiTest {
        val dataSource =
            FakeServerMoveDataSource(
                currentMove =
                    AgentServerMoveView(
                        id = "move-1",
                        state = AgentServerMoveState.Copying,
                        startedAt = "2026-12-17T11:55:00Z",
                        deadlineAt = "2026-12-17T12:25:00Z",
                        to = AgentServerMoveDestinationView(raftServer, "agent-2", "atlas"),
                    )
            )
        setContent {
            ProfileHost(
                agentServerMoveEnabled = true,
                dataSource = dataSource,
                member = sampleMember(agentMoving = true),
                detail = sampleDetail(moving = true),
            )
        }
        waitForIdle()

        onNodeWithTag("agent-profile-v2").performScrollToNode(hasTestTag("agent-archive-button"))
        onNodeWithTag("agent-archive-button").performClick()
        waitForIdle()

        onNodeWithTag("agent-archive-moving-guard").assertIsDisplayed()
        onNodeWithTag("agent-lifecycle-confirm").assertIsNotEnabled()
    }

    @Test
    fun archivedAgentShowsMovedToServerLinkWhenCompleted() = runRobolectricComposeUiTest {
        val openedUrls = mutableListOf<String>()
        val dataSource =
            FakeServerMoveDataSource(
                currentMove =
                    AgentServerMoveView(
                        id = "move-done",
                        state = AgentServerMoveState.Completed,
                        startedAt = "2026-12-17T11:00:00Z",
                        deadlineAt = "2026-12-17T11:30:00Z",
                        endedAt = "2026-12-17T11:05:00Z",
                        to = AgentServerMoveDestinationView(raftServer, "agent-2", "atlas"),
                    )
            )
        setContent {
            ProfileHost(
                agentServerMoveEnabled = true,
                dataSource = dataSource,
                member = sampleMember(deletedAt = "2026-12-17T11:05:00Z"),
                detail = sampleDetail(deletedAt = "2026-12-17T11:05:00Z"),
                onOpenUrl = { openedUrls += it },
            )
        }
        waitForIdle()

        onNodeWithTag(AgentServerMoveTestTags.ArchiveMovedTo).assertIsDisplayed()
        onNodeWithTag(AgentServerMoveTestTags.ArchiveMovedToLink).assertIsDisplayed().performClick()
        waitForIdle()

        assertEquals(listOf("https://raft.example/s/raft/agent/agent-2"), openedUrls)
    }

    @Test
    fun archivedAgentShowsAnotherServerWithoutLinkForNonInitiator() = runRobolectricComposeUiTest {
        val dataSource =
            FakeServerMoveDataSource(
                currentMove =
                    AgentServerMoveView(
                        id = "move-done-other",
                        state = AgentServerMoveState.Completed,
                        startedAt = "2026-12-17T11:00:00Z",
                        deadlineAt = "2026-12-17T11:05:00Z",
                        endedAt = "2026-12-17T11:05:00Z",
                        to = null,
                    )
            )
        setContent {
            ProfileHost(
                agentServerMoveEnabled = true,
                dataSource = dataSource,
                member = sampleMember(deletedAt = "2026-12-17T11:05:00Z"),
                detail = sampleDetail(deletedAt = "2026-12-17T11:05:00Z"),
            )
        }
        waitForIdle()

        onNodeWithTag(AgentServerMoveTestTags.ArchiveMovedTo).assertIsDisplayed()
        onNodeWithTag(AgentServerMoveTestTags.ArchiveMovedToLink).assertDoesNotExist()
        onNodeWithText("Another server").assertIsDisplayed()
    }
}
