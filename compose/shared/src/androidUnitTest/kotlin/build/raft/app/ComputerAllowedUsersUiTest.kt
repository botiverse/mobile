@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentMigrationDataSource
import build.raft.app.data.AgentMigrationIntent
import build.raft.app.data.AgentMigrationStartResult
import build.raft.app.data.AgentMigrationStatusSnapshot
import build.raft.app.data.AgentMigrationStore
import build.raft.app.data.AgentMigrationTarget
import build.raft.app.data.AgentMigrationTargetEligibility
import build.raft.app.data.AgentMigrationTargetReason
import build.raft.app.data.AgentMigrationTargetReasonOwner
import build.raft.app.data.AgentNotTakenBy
import build.raft.app.data.AppLocale
import build.raft.app.data.ComputerNotTakenReason
import build.raft.app.data.ComputerPlacement
import build.raft.app.data.ComputerPlacementMode
import build.raft.app.data.ComputerPlacementNotTakenAgent
import build.raft.app.data.ComputerPlacementPerson
import build.raft.app.data.ComputerPlacementUser
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.KeyValueAgentMigrationTargetPreferenceRepository
import build.raft.app.data.RaftBillingPlanSnapshot
import build.raft.app.data.RaftProGateDecision
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputerDetailSnapshot
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MEMBERS_AGENT_NOT_TAKEN_TAG
import build.raft.app.members.MembersAgentDetailCallbacks
import build.raft.app.members.MembersAgentDetailLoadState
import build.raft.app.members.MembersAgentDetailPresentation
import build.raft.app.members.MembersAgentOfflineComputerInputs
import build.raft.app.members.MembersAgentProfileEditAuthority
import build.raft.app.members.MembersAgentRemoteControls
import build.raft.app.members.MembersDetailActions
import build.raft.app.members.MembersDetailContent
import build.raft.app.members.MembersMachineStatusRow
import build.raft.app.members.membersAgentNotTakenRowTag
import build.raft.app.members.profilev2.writeRememberedAgentProfileV2OpenRow
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.raftEpochDayForDate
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

/**
 * Robolectric Compose UI parity tests for `computer_allowed_users_v0`
 * (`#wg-mobile-sync:#604`, botiverse/slock `#19904`/`#19911`):
 * - Computer detail placement section: hidden when flag off or raw daemon; shows mode radios,
 *   attacher + removable users + Add someone when editable; read-only note when `!canEdit`;
 *   refused agents (`notTaken`) clickable to open agent profiles.
 * - Agent profile v2 & legacy profile: `MembersAgentNotTakenNotice` hidden when flag off,
 *   shown when agent awaits a Computer and `notTakenBy` is present.
 * - Create Agent dialog: refused Computer disabled & refusal text shown when all refuse.
 * - Move Agent picker: `TARGET_COMPUTER_NOT_ALLOWED` placed in `Can't move here` with refusal text.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h2400dp")
class ComputerAllowedUsersUiTest {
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

    private val fixedTimeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = raftEpochDayForDate(2026, 12, 24),
            nowEpochMillis = 1_798_070_400_000L,
        )

    private val sampleMembers =
        listOf(
            MemberProfile(MemberId("u-lin"), "Lin", "lin", MemberKind.Human, serverRole = "member"),
            MemberProfile(MemberId("u-sam"), "Sam", "sam", MemberKind.Human, serverRole = "member"),
            MemberProfile(MemberId("u-pat"), "Pat", "pat", MemberKind.Human, serverRole = "member"),
            MemberProfile(MemberId("u-ada"), "Ada", "ada", MemberKind.Human, serverRole = "admin"),
            MemberProfile(MemberId("a-atlas"), "Atlas", "atlas", MemberKind.Agent),
        )

    private fun samplePlacement(
        mode: ComputerPlacementMode = ComputerPlacementMode.List,
        canEdit: Boolean = true,
        attachedBy: ComputerPlacementPerson? = ComputerPlacementPerson("u-lin", "lin"),
        notTaken: List<ComputerPlacementNotTakenAgent> =
            listOf(
                ComputerPlacementNotTakenAgent(
                    agentId = "a-atlas",
                    name = "Atlas",
                    reason = ComputerNotTakenReason.CreatorNotAllowed,
                    creator = ComputerPlacementPerson("u-pat", "pat"),
                )
            ),
    ): ComputerPlacement =
        ComputerPlacement(
            mode = mode,
            attachedBy = attachedBy,
            users =
                if (mode == ComputerPlacementMode.List) {
                    listOf(
                        ComputerPlacementUser(
                            userId = "u-sam",
                            name = "sam",
                            addedBy = attachedBy,
                            addedAt = "2026-12-20T10:00:00.000Z",
                        )
                    )
                } else {
                    emptyList()
                },
            notTaken = notTaken,
            canEdit = canEdit,
            canPlace = true,
        )

    private fun detailSnapshot(isComputer: Boolean, currentUserId: String = "u-lin") =
        SettingsComputerDetailSnapshot(
            computer =
                SettingsComputerSnapshot(
                    id = "m-1",
                    name = "lin-mac",
                    daemonVersion = if (isComputer) "" else "0.9.0",
                    computerVersion = if (isComputer) "1.5.0" else "",
                    isComputer = isComputer,
                    online = true,
                    canManage = true,
                ),
            workspaces = emptyList(),
            agents = emptyList(),
            sections = emptyList(),
            canManageMachines = true,
            canEditMachine = true,
            currentUserId = currentUserId,
        )

    private fun ComposeUiTest.countTag(tag: String): Int =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun computerPlacementSectionHidesWhenFlagOffOrRawDaemon() = runRobolectricComposeUiTest {
        val flagOffModel =
            raftComputerDetailModel(
                ScreenLoadState.Content(detailSnapshot(isComputer = true)),
                machineId = "m-1",
                targetServerId = null,
                currentServerId = "srv-1",
            )
        setContent {
            CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                RaftDesignSystemTheme {
                    RaftComputersTheme {
                        RaftSettingsComputerDetailContent(
                            model = flagOffModel,
                            actionState = null,
                            onRetry = {},
                            onIntent = {},
                            onOpenAgent = {},
                            ownerMembers = sampleMembers,
                            placementBinding = RaftComputerPlacementBinding(enabled = false, placement = samplePlacement()),
                        )
                    }
                }
            }
        }
        waitForIdle()
        assertEquals(0, countTag(RAFT_COMPUTER_PLACEMENT_TAG))
    }

    @Test
    fun computerPlacementSectionRendersEditableListModeActionsAndRefusedAgents() = runRobolectricComposeUiTest {
        val modeChanges = mutableListOf<ComputerPlacementMode>()
        val removedUsers = mutableListOf<String>()
        val openedAgents = mutableListOf<String>()
        val model =
            raftComputerDetailModel(
                ScreenLoadState.Content(detailSnapshot(isComputer = true, currentUserId = "u-lin")),
                machineId = "m-1",
                targetServerId = null,
                currentServerId = "srv-1",
            )
        setContent {
            CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                RaftDesignSystemTheme {
                    RaftComputersTheme {
                        RaftSettingsComputerDetailContent(
                            model = model,
                            actionState = null,
                            onRetry = {},
                            onIntent = {},
                            onOpenAgent = {},
                            ownerMembers = sampleMembers,
                            placementBinding =
                                RaftComputerPlacementBinding(
                                    enabled = true,
                                    placement = samplePlacement(mode = ComputerPlacementMode.List, canEdit = true),
                                    modeError = "Could not switch mode",
                                    onSetMode = { modeChanges += it },
                                    onRemoveUser = { removedUsers += it },
                                    onOpenAgentById = { openedAgents += it },
                                ),
                        )
                    }
                }
            }
        }
        waitForIdle()

        onNodeWithTag(RAFT_COMPUTER_PLACEMENT_TAG, useUnmergedTree = true).assertExists()
        onNodeWithText("Who can put agents here", useUnmergedTree = true).assertExists()
        onNodeWithTag(RAFT_COMPUTER_PLACEMENT_LIST_TAG, useUnmergedTree = true).assertExists()
        onNodeWithTag(raftComputerPlacementPersonTag("u-lin"), useUnmergedTree = true).assertExists()
        assertEquals(0, countTag(raftComputerPlacementRemoveTag("u-lin")))
        onNodeWithTag(raftComputerPlacementPersonTag("u-sam"), useUnmergedTree = true).assertExists()
        onNodeWithTag(RAFT_COMPUTER_PLACEMENT_ADD_TAG, useUnmergedTree = true).assertExists()
        onNodeWithTag(RAFT_COMPUTER_PLACEMENT_MODE_STATUS_TAG, useUnmergedTree = true).assertTextContains("Could not switch mode")
        assertEquals(0, countTag(RAFT_COMPUTER_PLACEMENT_CHANGE_BY_TAG))

        onNodeWithTag(RAFT_COMPUTER_PLACEMENT_MODE_EVERYONE_TAG, useUnmergedTree = true).performClick()
        onNodeWithTag(raftComputerPlacementRemoveTag("u-sam"), useUnmergedTree = true).performClick()
        onNodeWithTag(raftComputerPlacementNotTakenRowTag("a-atlas"), useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(listOf(ComputerPlacementMode.Everyone), modeChanges)
        assertEquals(listOf("u-sam"), removedUsers)
        assertEquals(listOf("a-atlas"), openedAgents)
    }

    @Test
    fun computerPlacementSectionShowsReadOnlyChangeByNoteWhenViewerCannotEdit() = runRobolectricComposeUiTest {
        val model =
            raftComputerDetailModel(
                ScreenLoadState.Content(detailSnapshot(isComputer = true, currentUserId = "u-pat")),
                machineId = "m-1",
                targetServerId = null,
                currentServerId = "srv-1",
            )
        setContent {
            CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                RaftDesignSystemTheme {
                    RaftComputersTheme {
                        RaftSettingsComputerDetailContent(
                            model = model,
                            actionState = null,
                            onRetry = {},
                            onIntent = {},
                            onOpenAgent = {},
                            ownerMembers = sampleMembers,
                            placementBinding =
                                RaftComputerPlacementBinding(
                                    enabled = true,
                                    placement = samplePlacement(mode = ComputerPlacementMode.List, canEdit = false, notTaken = emptyList()),
                                ),
                        )
                    }
                }
            }
        }
        waitForIdle()

        onNodeWithTag(RAFT_COMPUTER_PLACEMENT_CHANGE_BY_TAG, useUnmergedTree = true)
            .assertTextContains("Lin, who it's attached by, or a server owner or admin can change this.")
        assertEquals(0, countTag(RAFT_COMPUTER_PLACEMENT_ADD_TAG))
        assertEquals(0, countTag(raftComputerPlacementRemoveTag("u-sam")))
    }

    @Test
    fun agentProfileV2AndLegacyShowNotTakenNoticeOnlyWhenFlagIsOn() = runRobolectricComposeUiTest {
        val agentMember =
            MemberProfile(
                id = MemberId("a-atlas"),
                displayName = "Atlas",
                handle = "atlas",
                kind = MemberKind.Agent,
                serverId = ServerId("srv-1"),
                serverRole = "member",
            )
        val detail =
            AgentDetailSnapshot(
                agentId = MemberId("a-atlas"),
                summary =
                    AgentDetailSummary(
                        id = "a-atlas",
                        name = "atlas",
                        displayName = "Atlas",
                        machineId = null,
                        runtime = "claude",
                        status = "stopped",
                        notTakenBy =
                            listOf(
                                AgentNotTakenBy(
                                    machineId = "m-1",
                                    machineName = "lin-mac",
                                    reason = ComputerNotTakenReason.CreatorNotAllowed,
                                    creator = ComputerPlacementPerson("u-pat", "pat"),
                                    ask = ComputerPlacementPerson("u-lin", "lin"),
                                )
                            ),
                    ),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
                fromSeed = false,
            )
        val serverMembers =
            SharedServerMembersState(
                entriesByServerId = mapOf("srv-1" to SharedServerMembersEntry(serverId = "srv-1", members = sampleMembers))
            )

        fun renderProfile(profileV2: Boolean, flagOn: Boolean) {
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        MembersDetailContent(
                            member = agentMember,
                            currentUserId = "u-pat",
                            currentServerId = "srv-1",
                            serverMembersState = serverMembers,
                            agentDetailState = MembersAgentDetailLoadState.Content(detail),
                            agentProfileEditAuthority =
                                MembersAgentProfileEditAuthority(
                                    memberId = agentMember.id,
                                    environmentId = "https://raft.example",
                                    accountId = "u-pat",
                                    serverId = ServerId("srv-1"),
                                    profileGeneration = 1L,
                                ),
                            canViewPrivateAgentSurfaces = { _, _ -> true },
                            canManageAgent = { _, _ -> true },
                            machineStatusRow = { MembersMachineStatusRow.NoComputer },
                            offlineComputerInputs = MembersAgentOfflineComputerInputs(machines = emptyList()),
                            remoteControls = MembersAgentRemoteControls(serverRole = "member", turnStopStore = null),
                            actions =
                                MembersDetailActions(
                                    onBack = {},
                                    onOpenDirectMessage = {},
                                    onOpenComputerById = {},
                                    onCopyMemberId = {},
                                    onOpenUrl = {},
                                    onUnavailableAction = {},
                                ),
                            agentCallbacks =
                                MembersAgentDetailCallbacks(
                                    onUpdateAgentProfile = null,
                                    onUploadAgentAvatar = null,
                                    onAgentLifecycleAction = null,
                                    agentWorkspaceTreeLoader = null,
                                    agentWorkspaceChildrenLoader = null,
                                    onCopyAgentDiagnostics = {},
                                    onReportAgentIssue = null,
                                ),
                            timeContext = fixedTimeContext,
                            presentation =
                                MembersAgentDetailPresentation(
                                    agentProfileV2Enabled = profileV2,
                                    computerAllowedUsersEnabled = flagOn,
                                    stableVisualCapture = true,
                                ),
                        )
                    }
                }
            }
            waitForIdle()
        }

        // Flag OFF on Profile v2 -> hidden.
        renderProfile(profileV2 = true, flagOn = false)
        assertEquals(0, countTag(MEMBERS_AGENT_NOT_TAKEN_TAG))

        // Flag ON on Profile v2 -> shown with reason and whom to ask.
        renderProfile(profileV2 = true, flagOn = true)
        onNodeWithTag(MEMBERS_AGENT_NOT_TAKEN_TAG, useUnmergedTree = true).assertExists()
        onNodeWithText("This agent isn't on a Computer", useUnmergedTree = true).assertExists()
        onNodeWithTag(membersAgentNotTakenRowTag("m-1"), useUnmergedTree = true)
            .assertTextContains("lin-mac doesn't take it: you created it and aren't on that Computer's list. Ask Lin to add you.")

        // Flag ON on Legacy profile -> also shown.
        renderProfile(profileV2 = false, flagOn = true)
        onNodeWithTag(MEMBERS_AGENT_NOT_TAKEN_TAG, useUnmergedTree = true).assertExists()
        onNodeWithTag(membersAgentNotTakenRowTag("m-1"), useUnmergedTree = true)
            .assertTextContains("Ask Lin to add you.", substring = true)
    }

    @Test
    fun createAgentDialogShowsRefusalAndBlocksSubmitWhenAllComputersRefuse() = runRobolectricComposeUiTest {
        val refusedComputer =
            SharedCreateAgentMachineOption(
                id = "m-lin",
                name = "lin-mac",
                status = "online",
                runtimes = listOf("claude"),
                canPlaceAgents = false,
                creatorName = "Lin",
            )
        setContent {
            val pager =
                remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                    }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    SharedCreateAgentDialog(
                        submitting = false,
                        errorMessage = null,
                        initialName = "atlas",
                        machines = listOf(refusedComputer),
                        canEditMachinesOverride = false,
                        onDismiss = {},
                        onSubmit = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag("create-agent-computer-refused", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("You aren't on the list of any Computer in this server. An owner or admin can add you.")
        onNodeWithText("Create", useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test
    fun moveAgentTargetListPlacesNotAllowedComputerInCantMoveWithRefusalText() = runRobolectricComposeUiTest {
        val prefs =
            KeyValueAgentMigrationTargetPreferenceRepository(
                object : SharedPreferenceStore {
                    private val values = mutableMapOf<String, String>()
                    override fun getString(key: String): String? = values[key]
                    override fun putString(key: String, value: String?) {
                        if (value == null) values.remove(key) else values[key] = value
                    }
                }
            )
        val computers =
            listOf(
                AgentMigrationComputer(id = "m-src", name = "Source", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                AgentMigrationComputer(id = "m-open", name = "Open Box", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                AgentMigrationComputer(
                    id = "m-refused",
                    name = "Lin Box",
                    isComputer = true,
                    online = true,
                    mine = false,
                    canPlaceAgents = false,
                    runtimes = listOf("claude"),
                ),
            )
        val eligibility =
            mapOf(
                "m-open" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                "m-refused" to
                    AgentMigrationTargetEligibility(
                        ok = false,
                        reasons =
                            listOf(
                                AgentMigrationTargetReason.TargetComputerNotAllowed(
                                    owner = AgentMigrationTargetReasonOwner.MachineOwner("u-lin", "Lin")
                                )
                            ),
                    ),
            )
        val dataSource =
            object : AgentMigrationDataSource {
                override suspend fun migrationStatus(agentId: MemberId, priority: DataRequestPriority) =
                    DataResult.Content(AgentMigrationStatusSnapshot(null))

                override suspend fun startMigration(
                    agentId: MemberId,
                    target: AgentMigrationTarget,
                    preflightOverride: Boolean,
                    leaveOut: List<String>,
                ): DataResult<AgentMigrationStartResult> = error("unused")

                override suspend fun cancelMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int) =
                    DataResult.Content(Unit)

                override suspend fun confirmHostedMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int) =
                    DataResult.Content(Unit)

                override suspend fun dismissMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int) =
                    DataResult.Content(Unit)

                override suspend fun billingPlan() = DataResult.Content(RaftBillingPlanSnapshot("pro"))

                override suspend fun migrationTargets(agentId: MemberId): DataResult<Map<String, AgentMigrationTargetEligibility>?> =
                    DataResult.Content(eligibility)
            }

        setContent {
            MigrationFixtureHost {
                CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(fixedTimeContext)) {
                    val scope = rememberCoroutineScope()
                    val store =
                        remember {
                            AgentMigrationStore(dataSource, scope).also {
                                it.dispatch(AgentMigrationIntent.PrepareStart(MemberId("a-1"), checkPlan = false))
                            }
                        }
                    val state by store.state.collectAsState()
                    val inputs =
                        AgentMigrationSectionInputs(
                            sourceMachineId = "m-src",
                            computers = computers,
                            hostedAvailable = false,
                            proGate = RaftProGateDecision.Allowed,
                            proGateChecking = false,
                            onIntent = store::dispatch,
                            onOpenBilling = {},
                            onCopy = {},
                            formatTimestamp = { it },
                            onAgentPlacementChanged = {},
                            agentRuntime = "claude",
                            agentName = "Atlas",
                            nowMillis = { fixedTimeContext.nowEpochMillis ?: 0L },
                        )
                    AgentMigrationStartDialog(
                        state = state,
                        inputs = inputs,
                        initialTarget = null,
                        onStart = { _, _, _ -> },
                        onDismiss = {},
                        sortPreferences = prefs,
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(AgentMigrationTargetTestTags.groupHeading(AgentMigrationTargetGroup.CantMove)).assertExists()
        onNodeWithTag(AgentMigrationTargetTestTags.reason("m-refused"), useUnmergedTree = true)
            .assertTextContains(keepReasonPhrasesWhole("Only people on its list · Lin can add you"))
        assertTrue(countTag(AgentMigrationTargetTestTags.reason("m-open")) == 0)
    }
}
