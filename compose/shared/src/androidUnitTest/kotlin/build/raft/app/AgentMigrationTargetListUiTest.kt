package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import build.raft.designsystem.text.RaftText
import build.raft.app.data.RuntimeQuotaLinePart
import androidx.compose.ui.text.TextLayoutResult
import build.raft.designsystem.theme.RaftTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftComputersApi
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.RuntimeAccountUsageViewer
import build.raft.app.data.SharedComputersOwner
import build.raft.app.data.SharedRuntimeAccountUsageStore
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.model.ServerId
import kotlin.math.abs
import build.raft.app.data.AgentMigrationDataSource
import build.raft.app.data.AgentMigrationIntent
import build.raft.app.data.AgentMigrationStartResult
import build.raft.app.data.AgentMigrationStatusSnapshot
import build.raft.app.data.AgentMigrationStore
import build.raft.app.data.AgentMigrationTarget
import build.raft.app.data.AgentMigrationTargetCapabilityDetail
import build.raft.app.data.AgentMigrationTargetEligibility
import build.raft.app.data.AgentMigrationTargetNotReadyDetail
import build.raft.app.data.AgentMigrationTargetReason
import build.raft.app.data.AgentMigrationTargetReasonOwner
import build.raft.app.data.AgentMigrationTargetSort
import build.raft.app.data.AppLocale
import build.raft.app.data.ComputerReadinessAction
import build.raft.app.data.ComputerReadinessBehaviour
import build.raft.app.data.ComputerReadinessEntry
import build.raft.app.data.ComputerReadinessFact
import build.raft.app.data.ComputerReadinessResource
import build.raft.app.data.ComputerReadinessSnapshot
import build.raft.app.data.ComputerReadinessState
import build.raft.app.data.ComputerSizeStatus
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.KeyValueAgentMigrationTargetPreferenceRepository
import build.raft.app.data.RaftBillingPlanSnapshot
import build.raft.app.data.RaftProGateDecision
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.MemberId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.StringDesc
import build.raft.designsystem.components.RaftChoiceListMetaLine
import build.raft.designsystem.components.RaftChoiceListMetaTestTags
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests matching `botiverse/slock`
 * `packages/web/tests/migrationTargetList.behavior.test.tsx` (#17635):
 * grouped sections (`Your computers`, `Other people's computers`, cloud, `Can't move here`),
 * persisted sort menu & Recommended caption, runtime filter checklist & empty recovery,
 * owner names, signed-out runtime marks, server eligibility vs 404 local fallback, and
 * selection holding across sort/filter changes.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1500dp")
class AgentMigrationTargetListUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private class MapPreferenceStore : SharedPreferenceStore {
        private val values = mutableMapOf<String, String>()
        override fun getString(key: String): String? = values[key]
        override fun putString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class FakeDataSource(
        private val eligibility: Map<String, AgentMigrationTargetEligibility>? = null,
    ) : AgentMigrationDataSource {
        val starts = mutableListOf<AgentMigrationTarget>()
        var migrationTargetsCalls = 0
        override suspend fun migrationStatus(agentId: MemberId, priority: DataRequestPriority) =
            DataResult.Content(AgentMigrationStatusSnapshot(null))
        override suspend fun startMigration(
            agentId: MemberId,
            target: AgentMigrationTarget,
            preflightOverride: Boolean,
            leaveOut: List<String>,
        ): DataResult<AgentMigrationStartResult> {
            starts += target
            return DataResult.Content(
                AgentMigrationStartResult(
                    migrationRef = "mig_1",
                    targetMachineId = (target as? AgentMigrationTarget.Computer)?.machineId,
                )
            )
        }
        override suspend fun cancelMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int) = DataResult.Content(Unit)
        override suspend fun confirmHostedMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int) = DataResult.Content(Unit)
        override suspend fun dismissMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int) = DataResult.Content(Unit)
        override suspend fun billingPlan() = DataResult.Content(RaftBillingPlanSnapshot("pro"))
        override suspend fun migrationTargets(agentId: MemberId): DataResult<Map<String, AgentMigrationTargetEligibility>?> {
            migrationTargetsCalls += 1
            return DataResult.Content(eligibility)
        }
    }

    private val agentId = MemberId("9f1c3b0e-1a2b-4c3d-8e9f-0a1b2c3d4e5f")
    private val sourceId = "m-source"
    private val now = requireNotNull(parseRaftTimestampEpochMillisOrNull("2026-10-23T12:00:00.000Z"))

    private fun signedOutClaudeReadiness(): ComputerReadinessSnapshot =
        ComputerReadinessSnapshot(
            own = ComputerReadinessEntry(state = ComputerReadinessState.Ready),
            runtimes =
                mapOf(
                    "claude" to
                        ComputerReadinessEntry(
                            state = ComputerReadinessState.Blocked,
                            action = ComputerReadinessAction.SignIn,
                            primary =
                                ComputerReadinessFact(
                                    resource = ComputerReadinessResource.Login("shared:claude"),
                                    code = "signed_out",
                                    behaviour = ComputerReadinessBehaviour.Blocked,
                                    sinceMs = 1L,
                                ),
                        ),
                ),
        )

    @Test
    fun groupsEligibilityOwnerMarksSortPersistenceAndRuntimeFilterWorkEndToEnd() =
        runRobolectricComposeUiTest {
            val prefsStore = MapPreferenceStore()
            val prefs = KeyValueAgentMigrationTargetPreferenceRepository(prefsStore)
            val computers =
                listOf(
                    AgentMigrationComputer(id = sourceId, name = "Source", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                    AgentMigrationComputer(
                        id = "m-mine",
                        name = "Studio Mac",
                        isComputer = true,
                        online = true,
                        mine = true,
                        isThisDevice = true,
                        agentCount = 2,
                        runtimes = listOf("claude", "codex"),
                        readiness = signedOutClaudeReadiness(),
                    ),
                    AgentMigrationComputer(
                        id = "m-other",
                        name = "Lab Box",
                        isComputer = true,
                        online = true,
                        mine = false,
                        ownerName = "Tao",
                        agentCount = 1,
                        runtimes = listOf("claude"),
                    ),
                    AgentMigrationComputer(
                        id = "m-blocked",
                        name = "Old Box",
                        isComputer = true,
                        online = true,
                        mine = false,
                        ownerName = "Jin",
                        agentCount = 0,
                        runtimes = listOf("claude"),
                    ),
                    AgentMigrationComputer(
                        id = "m-codex-only",
                        name = "Codex Box",
                        isComputer = true,
                        online = true,
                        mine = true,
                        agentCount = 0,
                        runtimes = listOf("codex"),
                    ),
                )
            val eligibility =
                mapOf(
                    "m-mine" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                    "m-other" to
                        AgentMigrationTargetEligibility(
                            ok = true,
                            reasons =
                                listOf(
                                    AgentMigrationTargetReason.TargetRuntimeNotReady(
                                        detail = AgentMigrationTargetNotReadyDetail.SignedOut,
                                        owner = AgentMigrationTargetReasonOwner.MachineOwner("u-tao", "Tao"),
                                    )
                                ),
                        ),
                    "m-blocked" to
                        AgentMigrationTargetEligibility(
                            ok = false,
                            reasons =
                                listOf(
                                    AgentMigrationTargetReason.ComputerCapabilityInsufficient(
                                        detail = AgentMigrationTargetCapabilityDetail.ComputerTooOld,
                                        owner = AgentMigrationTargetReasonOwner.MachineOwner("u-jin", "Jin"),
                                    )
                                ),
                        ),
                    "m-codex-only" to
                        AgentMigrationTargetEligibility(
                            ok = false,
                            reasons =
                                listOf(
                                    AgentMigrationTargetReason.ComputerCapabilityInsufficient(
                                        detail = AgentMigrationTargetCapabilityDetail.RuntimeMissing,
                                        owner = AgentMigrationTargetReasonOwner.MachineOwner("u-noel", "Noel"),
                                    )
                                ),
                        ),
                )
            val dataSource = FakeDataSource(eligibility)

            setContent {
                MigrationFixtureHost {
                    CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(RaftTimeContext(0, now))) {
                        val scope = rememberCoroutineScope()
                        val store =
                            remember {
                                AgentMigrationStore(dataSource, scope).also {
                                    it.dispatch(AgentMigrationIntent.PrepareStart(agentId, checkPlan = false))
                                }
                            }
                        val state by store.state.collectAsState()
                        val inputs =
                            AgentMigrationSectionInputs(
                                sourceMachineId = sourceId,
                                computers = computers,
                                hostedAvailable = true,
                                proGate = RaftProGateDecision.Allowed,
                                proGateChecking = false,
                                onIntent = store::dispatch,
                                onOpenBilling = {},
                                onCopy = {},
                                formatTimestamp = { it },
                                onAgentPlacementChanged = {},
                                agentRuntime = "claude",
                                agentName = "Atlas",
                                nowMillis = { now },
                            )
                        AgentMigrationStartDialog(
                            state = state,
                            inputs = inputs,
                            initialTarget = null,
                            onStart = { target, override, leaveOut ->
                                store.dispatch(AgentMigrationIntent.Start(target, preflightOverride = override, leaveOut = leaveOut))
                            },
                            onDismiss = {},
                            sortPreferences = prefs,
                        )
                    }
                }
            }

            waitForIdle()

            // Groups rendered in order + Recommended caption + This device badge + owner name.
            onNodeWithTag(AgentMigrationTargetTestTags.OrderCaption).assertIsDisplayed()
            onNodeWithTag(AgentMigrationTargetTestTags.groupHeading(AgentMigrationTargetGroup.Mine)).assertExists()
            onNodeWithTag(AgentMigrationTargetTestTags.groupHeading(AgentMigrationTargetGroup.Others)).assertExists()
            onNodeWithTag(AgentMigrationTargetTestTags.groupHeading(AgentMigrationTargetGroup.CantMove)).assertExists()
            onNodeWithTag(AgentMigrationTargetTestTags.ThisDeviceBadge, useUnmergedTree = true).assertExists()
            onNodeWithTag(AgentMigrationTargetTestTags.owner("m-other"), useUnmergedTree = true).assertTextContains("Tao")
            onNodeWithTag(AgentMigrationTargetTestTags.warning("m-other"), useUnmergedTree = true).assertTextContains("Claude", substring = true)
            onNodeWithTag(AgentMigrationTargetTestTags.reason("m-blocked"), useUnmergedTree = true).assertTextContains("Jin", substring = true)

            // Signed-out runtime mark exposes "(signed out)" in spoken description.
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeMarks("m-mine"), useUnmergedTree = true)
                .assertContentDescriptionEquals("Claude Code (signed out), Codex CLI")

            // Codex-only computer is listed by default (runtime filter off), disabled with its reason (slock#19230).
            onNodeWithText("Codex Box").assertExists().assertIsNotEnabled()
            onNodeWithTag(AgentMigrationTargetTestTags.reason("m-codex-only"), useUnmergedTree = true)
                .assertTextContains("Noel", substring = true)
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterOff, useUnmergedTree = true).assertExists()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).assertContentDescriptionEquals("Runtime")
            onAllNodesWithTag(AgentMigrationTargetTestTags.RuntimeClearButton).assertCountEquals(0)

            // Open runtime filter: Claude row is unchecked and enabled; ticking Codex hides Lab Box (Claude-only)
            // and reveals the clear button; unticking the last checked runtime turns the filter off again.
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption("claude")).assertIsEnabled()
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption("codex")).performClick()
            waitForIdle()
            // Close the multi-select dropdown popup before inspecting list & sibling toolbar controls.
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithText("Lab Box").assertDoesNotExist()
            onNodeWithText("Codex Box").assertExists()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).assertContentDescriptionEquals("Runtime: Codex CLI")
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeClearButton).assertExists()

            // Unticking the last runtime turns the filter off and restores every computer.
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption("codex")).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithText("Lab Box").assertExists()
            onNodeWithText("Codex Box").assertExists()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterOff, useUnmergedTree = true).assertExists()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).assertContentDescriptionEquals("Runtime")
            onAllNodesWithTag(AgentMigrationTargetTestTags.RuntimeClearButton).assertCountEquals(0)

            // Ticking Codex and clicking Clear restores every computer and hides Clear.
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption("codex")).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithText("Lab Box").assertDoesNotExist()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeClearButton).assertExists().performClick()
            waitForIdle()
            onNodeWithText("Lab Box").assertExists()
            onNodeWithText("Codex Box").assertExists()
            onAllNodesWithTag(AgentMigrationTargetTestTags.RuntimeClearButton).assertCountEquals(0)

            // Open sort menu, switch to Name: persists choice and hides Recommended caption.
            onNodeWithTag(AgentMigrationTargetTestTags.SortButton).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.sortOption(AgentMigrationTargetSort.Name)).performClick()
            waitForIdle()
            assertEquals(AgentMigrationTargetSort.Name, prefs.readSort())
            onAllNodesWithTag(AgentMigrationTargetTestTags.OrderCaption).assertCountEquals(0)

            // Warned target (m-other) remains selectable and submits cleanly.
            onNodeWithText("Lab Box").performScrollTo().performClick()
            waitForIdle()
            onNodeWithText("Move to another computer").performClick()
            waitForIdle()
            assertEquals(listOf<AgentMigrationTarget>(AgentMigrationTarget.Computer("m-other")), dataSource.starts)
        }

    @Test
    fun noComputerWithAgentRuntimeListsEveryComputerWithReasonAndFilterEmptyOffersClear() =
        runRobolectricComposeUiTest {
            val prefs = KeyValueAgentMigrationTargetPreferenceRepository(MapPreferenceStore())
            val computers =
                listOf(
                    AgentMigrationComputer(id = sourceId, name = "Source", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                    AgentMigrationComputer(id = "m-codex", name = "Codex Mini", isComputer = true, online = true, mine = true, runtimes = listOf("codex")),
                    AgentMigrationComputer(id = "m-codex-lab", name = "Codex Lab", isComputer = true, online = true, mine = false, ownerName = "Noel", runtimes = listOf("codex")),
                )
            val dataSource = FakeDataSource(eligibility = null)

            setContent {
                MigrationFixtureHost {
                    val scope = rememberCoroutineScope()
                    val store =
                        remember {
                            AgentMigrationStore(dataSource, scope).also {
                                it.dispatch(AgentMigrationIntent.PrepareStart(agentId, checkPlan = false))
                            }
                        }
                    val state by store.state.collectAsState()
                    val inputs =
                        AgentMigrationSectionInputs(
                            sourceMachineId = sourceId,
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
                            nowMillis = { now },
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

            waitForIdle()
            // Filter is off by default: every computer is listed dimmed in its own group with its reason; no Show all.
            onNodeWithText("Codex Mini").assertExists().assertIsNotEnabled()
            onNodeWithText("Codex Lab").assertExists().assertIsNotEnabled()
            onNodeWithTag(AgentMigrationTargetTestTags.reason("m-codex"), useUnmergedTree = true).assertTextContains("Claude", substring = true)
            onAllNodesWithTag(AgentMigrationTargetTestTags.FilterEmpty).assertCountEquals(0)

            // Ticking Claude Code leaves no rows and offers Clear filter, which restores every computer.
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption("claude")).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.FilterEmpty).assertExists()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeReset).assertExists().performClick()
            waitForIdle()
            onNodeWithText("Codex Mini").assertExists()
            onAllNodesWithTag(AgentMigrationTargetTestTags.FilterEmpty).assertCountEquals(0)
        }

    @Test
    fun chosenTargetHiddenByRuntimeFilterIsNotSentAndRestoresWhenCleared() =
        runRobolectricComposeUiTest {
            val prefs = KeyValueAgentMigrationTargetPreferenceRepository(MapPreferenceStore())
            val computers =
                listOf(
                    AgentMigrationComputer(id = sourceId, name = "Source", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                    AgentMigrationComputer(id = "m-claude-1", name = "Claude One", isComputer = true, online = true, mine = true, agentCount = 1, runtimes = listOf("claude")),
                    AgentMigrationComputer(id = "m-claude-2", name = "Claude Two", isComputer = true, online = true, mine = true, agentCount = 2, runtimes = listOf("claude")),
                    AgentMigrationComputer(id = "m-codex", name = "Codex Only", isComputer = true, online = true, mine = false, ownerName = "Noel", runtimes = listOf("codex")),
                )
            val eligibility =
                mapOf(
                    "m-claude-1" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                    "m-claude-2" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                    "m-codex" to
                        AgentMigrationTargetEligibility(
                            ok = false,
                            reasons =
                                listOf(
                                    AgentMigrationTargetReason.ComputerCapabilityInsufficient(
                                        detail = AgentMigrationTargetCapabilityDetail.RuntimeMissing,
                                        owner = AgentMigrationTargetReasonOwner.MachineOwner("u-noel", "Noel"),
                                    )
                                ),
                        ),
                )
            val dataSource = FakeDataSource(eligibility)

            setContent {
                MigrationFixtureHost {
                    val scope = rememberCoroutineScope()
                    val store =
                        remember {
                            AgentMigrationStore(dataSource, scope).also {
                                it.dispatch(AgentMigrationIntent.PrepareStart(agentId, checkPlan = false))
                            }
                        }
                    val state by store.state.collectAsState()
                    val inputs =
                        AgentMigrationSectionInputs(
                            sourceMachineId = sourceId,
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
                            nowMillis = { now },
                        )
                    AgentMigrationStartDialog(
                        state = state,
                        inputs = inputs,
                        initialTarget = null,
                        onStart = { target, override, leaveOut ->
                            store.dispatch(AgentMigrationIntent.Start(target, preflightOverride = override, leaveOut = leaveOut))
                        },
                        onDismiss = {},
                        sortPreferences = prefs,
                    )
                }
            }

            waitForIdle()
            onNodeWithText("Claude Two").performScrollTo().performClick()
            waitForIdle()

            // Filter to Codex only: Claude Two disappears and only unchoosable Codex Only remains, so commit is disabled.
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption("codex")).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithText("Claude Two").assertDoesNotExist()
            onNodeWithText("Move").assertIsNotEnabled()

            // Clearing the filter brings Claude Two back selected and submits it.
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeClearButton).performClick()
            waitForIdle()
            onNodeWithText("Claude Two").assertExists()
            onNodeWithText("Move").assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf<AgentMigrationTarget>(AgentMigrationTarget.Computer("m-claude-2")), dataSource.starts)
        }

    @Test
    fun piDeduplicationPublicOwnerChipCapAndWrappingToolbarMatchSlock17656() =
        runRobolectricComposeUiTest {
            val targets =
                listOf(
                    AgentMigrationComputer(id = "m-pi", name = "My Public Pi", isComputer = true, online = true, mine = true, isPublic = true, runtimes = listOf("pi")),
                    AgentMigrationComputer(id = "m-listed", name = "My Listed Pi", isComputer = true, online = true, mine = true, isPublic = true, hasAllowedUsersList = true, runtimes = listOf("pi")),
                    AgentMigrationComputer(id = "m-both", name = "Other Public Both", isComputer = true, online = true, mine = false, isPublic = true, ownerName = null, runtimes = listOf("pi", "pi-sdk")),
                    AgentMigrationComputer(id = "m-other-listed", name = "Other Listed Pi", isComputer = true, online = true, mine = false, isPublic = true, hasAllowedUsersList = true, ownerName = null, runtimes = listOf("pi")),
                    AgentMigrationComputer(id = "m-sdk", name = "SDK Box", isComputer = true, online = true, mine = false, ownerName = "Tao", runtimes = listOf("pi-sdk")),
                    AgentMigrationComputer(id = "m-multi", name = "Multi Box", isComputer = true, online = true, mine = false, ownerName = "Lin", runtimes = listOf("claude", "codex", "gemini", "opencode", "cursor")),
                )

            setContent {
                MigrationFixtureHost {
                    var selected by remember { mutableStateOf<String?>("m-pi") }
                    var chosen by remember { mutableStateOf<List<String>>(emptyList()) }
                    Box(Modifier.width(240.dp)) {
                        AgentMigrationTargetList(
                            targets = targets,
                            hostedOption = "Cloud",
                            selected = selected,
                            enabled = true,
                            agentRuntime = "pi-sdk",
                            agentName = "Atlas",
                            usage = null,
                            onSelect = { selected = it },
                            runtimeFilter = chosen,
                            onToggleRuntime = { rt ->
                                chosen = if (rt in chosen) chosen - rt else chosen + rt
                            },
                            onResetRuntimes = { chosen = emptyList() },
                        )
                    }
                }
            }
            waitForIdle()

            // Public computers show "Public (no owner)", while Computers limited to an allowed-users list show "No owner" (slock #20374).
            onNodeWithTag(AgentMigrationTargetTestTags.owner("m-pi"), useUnmergedTree = true).assertTextEquals("Public (no owner)")
            onNodeWithTag(AgentMigrationTargetTestTags.owner("m-listed"), useUnmergedTree = true).assertTextEquals("No owner")
            onNodeWithTag(AgentMigrationTargetTestTags.owner("m-both"), useUnmergedTree = true).assertTextEquals("Public (no owner)")
            onNodeWithTag(AgentMigrationTargetTestTags.owner("m-other-listed"), useUnmergedTree = true).assertTextEquals("No owner")
            onNodeWithTag(AgentMigrationTargetTestTags.owner("m-sdk"), useUnmergedTree = true).assertTextEquals("Tao")
            // Filter is off by default: Multi Box (no pi/pi-sdk) is listed disabled, and Cloud is offered.
            onNodeWithText("Multi Box").assertExists().assertIsNotEnabled()
            onNodeWithText("Cloud").assertExists()

            // Phase 3 (slock #17309): runtime menu distinguishes "Pi (Legacy SDK)" (marked "Atlas uses")
            // from external "Pi" CLI; ticking pi-sdk hides Multi Box while keeping legacy pi & Cloud.
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption("pi-sdk")).assertExists().assertTextContains("Atlas uses", substring = true)
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption("pi")).assertExists().assertTextContains("Pi", substring = true)
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption("pi-sdk")).performClick()
            waitForIdle()
            onNodeWithText("Multi Box").assertDoesNotExist()
            onNodeWithText("My Public Pi").assertExists()
            onNodeWithText("Cloud").assertExists()

            // Select 5 more runtimes -> 6 total: chip caps at 2 marks + "+4" and accessible name lists every runtime.
            for (rt in listOf("claude", "codex", "gemini", "opencode", "cursor")) {
                onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption(rt)).performClick()
                waitForIdle()
            }
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()

            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeMore, useUnmergedTree = true)
                .assertIsDisplayed()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton)
                .assertContentDescriptionEquals("Runtime: Pi (Legacy SDK), Cursor, Claude Code, Codex CLI, Gemini CLI, and OpenCode")

            // Narrow 240dp width with 2-mark "+4" chip + clear button wraps controls below search.
            val searchBounds = onNodeWithText("Search computers", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val controlsBounds = onNodeWithTag(AgentMigrationTargetTestTags.ControlsRow).fetchSemanticsNode().boundsInRoot
            assertTrue(
                controlsBounds.top >= searchBounds.bottom,
                "Narrow toolbar should wrap controls ($controlsBounds) below search ($searchBounds)",
            )

            // Untick down to 2 runtimes (Pi (Legacy SDK) + Cursor): "+N" badge disappears and accessible name updates cleanly.
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()
            for (rt in listOf("claude", "codex", "gemini", "opencode")) {
                onNodeWithTag(AgentMigrationTargetTestTags.runtimeOption(rt)).performClick()
                waitForIdle()
            }
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton).performClick()
            waitForIdle()

            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeMore, useUnmergedTree = true)
                .assertDoesNotExist()
            onNodeWithTag(AgentMigrationTargetTestTags.RuntimeFilterButton)
                .assertContentDescriptionEquals("Runtime: Pi (Legacy SDK) and Cursor")
        }

    @Test
    fun targetRowDeduplicatesMarksHidesDeprecatedShowsEveryMarkAndWrapsInfoWhole() =
        runRobolectricComposeUiTest {
            val gb = 1024.0 * 1024.0 * 1024.0
            val memory = ComputerSizeStatus(12 * gb, 32 * gb)
            val disk = ComputerSizeStatus(120 * gb, 500 * gb)
            val targets =
                listOf(
                    // Fits inline: 1 mark + short info.
                    AgentMigrationComputer(
                        id = "m-inline",
                        name = "Inline Box",
                        isComputer = true,
                        online = true,
                        mine = true,
                        agentCount = 1,
                        runtimes = listOf("claude", "gemini", "copilot", "kimi", "pi-sdk"),
                    ),
                    // Dedup + wrap: 12 raw runtimes -> 4 deprecated hidden (kimi/copilot/gemini/pi-sdk),
                    // pi + builtin collapse to 1 Pi mark -> all 7 distinct marks shown, no "+N" (#proj-mobile:#572),
                    // and full "3 agents · RAM 63% used · Disk 76% used" drops cleanly onto line 2 without ellipsis.
                    AgentMigrationComputer(
                        id = "m-many",
                        name = "Many Box",
                        isComputer = true,
                        online = true,
                        mine = true,
                        agentCount = 3,
                        // #proj-mobile 2786f208: with an owner's note above them, the marks still keep their own line.
                        description = "claude dev@example.com",
                        memoryStatus = memory,
                        diskStatus = disk,
                        runtimes =
                            listOf(
                                "claude",
                                "codex",
                                "grok",
                                "pi",
                                "builtin",
                                "pi-sdk",
                                "antigravity",
                                "kimi",
                                "kimi-sdk",
                                "copilot",
                                "gemini",
                                "opencode",
                            ),
                    ),
                )

            setContent {
                MigrationFixtureHost {
                    Box(Modifier.width(360.dp)) {
                        AgentMigrationTargetList(
                            targets = targets,
                            hostedOption = null,
                            selected = "m-inline",
                            enabled = true,
                            agentRuntime = "claude",
                            agentName = "Atlas",
                            usage = null,
                            onSelect = {},
                            runtimeFilter = listOf("claude"),
                        )
                    }
                }
            }
            waitForIdle()

            // Inline Box: deprecated runtimes (gemini, copilot, kimi, pi-sdk) hidden; only Claude remains.
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeMarks("m-inline"), useUnmergedTree = true)
                .assertContentDescriptionEquals("Claude Code")
            onAllNodesWithTag(AgentMigrationTargetTestTags.runtimeMarkItem("m-inline", "claude"), useUnmergedTree = true)
                .assertCountEquals(1)
            onAllNodesWithTag(AgentMigrationTargetTestTags.runtimeMarkItem("m-inline", "pi"), useUnmergedTree = true)
                .assertCountEquals(0)
            val inlineMarksBounds = onNodeWithTag(AgentMigrationTargetTestTags.runtimeMarks("m-inline"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val inlineInfoBounds = onNodeWithTag(AgentMigrationTargetTestTags.info("m-inline"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(
                inlineMarksBounds.top < inlineInfoBounds.bottom && inlineInfoBounds.top < inlineMarksBounds.bottom,
                "Short info should stay inline beside marks (marks=$inlineMarksBounds, info=$inlineInfoBounds)",
            )
            assertEquals(1, placedFactsSeparators("m-inline"), "the \"·\" between the marks and the info shows")

            // Many Box: every distinct mark (claude, codex, grok, pi, antigravity, kimi-sdk, opencode),
            // pi + builtin collapsed to a single Pi mark, and deprecated runtimes excluded; no "+N".
            for (markKey in listOf("claude", "codex", "grok", "pi", "antigravity", "kimi", "opencode")) {
                onAllNodesWithTag(AgentMigrationTargetTestTags.runtimeMarkItem("m-many", markKey), useUnmergedTree = true)
                    .assertCountEquals(1)
            }
            onNodeWithText("+", substring = true, useUnmergedTree = true).assertDoesNotExist()
            // Spoken label lists every non-deprecated runtime.
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeMarks("m-many"), useUnmergedTree = true)
                .assertContentDescriptionEquals("Claude Code, Codex CLI, Grok Build, Pi, Built-in Pi, Antigravity CLI, Kimi Code, OpenCode")
            // Info line drops as a whole onto line 2 without the inline separator dot.
            val manyMarksBounds = onNodeWithTag(AgentMigrationTargetTestTags.runtimeMarks("m-many"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val manyInfoBounds = onNodeWithTag(AgentMigrationTargetTestTags.info("m-many"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(
                manyInfoBounds.top >= manyMarksBounds.bottom,
                "Overflowing info should wrap whole below marks (marks=$manyMarksBounds, info=$manyInfoBounds)",
            )
            assertEquals(0, placedFactsSeparators("m-many"), "no \"·\" at the start of the wrapped line")
            val manyDescriptionBounds =
                onNodeWithTag(AgentMigrationTargetTestTags.description("m-many"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(manyMarksBounds.top >= manyDescriptionBounds.bottom, "the marks sit under the note (note=$manyDescriptionBounds, marks=$manyMarksBounds)")
            val mark = onNodeWithTag(AgentMigrationTargetTestTags.runtimeMarkItem("m-many", "claude"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue(mark.height > 0f && mark.bottom <= manyInfoBounds.top, "a mark is drawn whole above the facts (mark=$mark, info=$manyInfoBounds)")
            // Each fact is its own, whole (RaftChoiceListMetaLine facts, slock#18260).
            assertEquals(listOf("3 agents", "RAM 63% used", "Disk 76% used"), infoFacts("m-many"))
        }

    /** #proj-mobile:#572 (Jasper, 2786f208 b88ea302; web slock #18348): the quota line is shown whole, never breaking inside a window. */
    @Test
    fun usageLineWrapsBetweenPartsAndNeverInsideAWindow() =
        runRobolectricComposeUiTest {
            val parts =
                listOf(
                    RuntimeQuotaLinePart("Claude Max 20x Team Premium seat, annual billing"),
                    RuntimeQuotaLinePart("5 小时 已用 30%"),
                    RuntimeQuotaLinePart("本周 已用完 · 3 天后", usedUp = true),
                )
            val line = agentMigrationQuotaLine(parts, Color.Red)
            var layout: TextLayoutResult? = null
            setContent {
                MigrationFixtureHost {
                    Box(Modifier.width(150.dp)) {
                        RaftText(line, style = RaftTheme.typography.footnote, color = Color.Black, onTextLayout = { layout = it })
                    }
                }
            }
            waitForIdle()

            val result = checkNotNull(layout)
            assertTrue(!result.hasVisualOverflow, "nothing is cut")
            val text = line.text
            val planEnd = text.indexOf('\u00A0')
            assertTrue(result.getLineForOffset(planEnd - 1) > 0, "the plan, wider than the row alone, breaks inside itself")
            var start = planEnd
            parts.drop(1).forEach { part ->
                val from = text.indexOf(part.text.first(), start)
                val to = from + keepRunWhole(part.text).length - 1
                assertEquals(result.getLineForOffset(from), result.getLineForOffset(to), "\"${part.text}\" stays on one line")
                start = to + 1
            }
            (0 until result.lineCount).forEach { lineIndex ->
                val lineText = text.substring(result.getLineStart(lineIndex), result.getLineEnd(lineIndex)).trimStart()
                assertTrue(!lineText.startsWith("·"), "no line starts with the \"·\": \"$lineText\"")
            }
            // The used-up window keeps the warning colour.
            assertTrue(line.spanStyles.any { it.item.color == Color.Red && text.substring(it.start, it.end).startsWith("本") })
        }

    /** #proj-mobile:#572 (Kirby, 2786f208 c51020b3): marks wider than the row wrap only between two marks, none cut. */
    @Test
    fun runtimeMarksWiderThanTheRowWrapBetweenMarks() =
        runRobolectricComposeUiTest {
            val runtimes =
                listOf("claude", "codex", "grok", "pi", "antigravity", "kimi-sdk", "cursor", "opencode", "qwen")
                    .map { AgentMigrationTargetRuntimeMarkState(it, signedOut = false) }
            setContent {
                MigrationFixtureHost {
                    // 14dp marks, 6dp apart: three fit in 60dp.
                    Box(Modifier.width(60.dp).testTag("marks-frame")) {
                        AgentMigrationTargetRuntimeMarks(machineId = "m-wrap", runtimes = runtimes, color = Color.Black)
                    }
                }
            }
            waitForIdle()

            val frame = onNodeWithTag("marks-frame").fetchSemanticsNode().boundsInRoot
            val keys = listOf("claude", "codex", "grok", "pi", "antigravity", "kimi", "cursor", "opencode", "qwen")
            val marks =
                keys.map { key ->
                    onNodeWithTag(AgentMigrationTargetTestTags.runtimeMarkItem("m-wrap", key), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                }
            marks.forEachIndexed { index, mark ->
                assertTrue(mark.left >= frame.left && mark.right <= frame.right + 0.5f, "mark ${keys[index]} is whole inside the row ($mark, row $frame)")
                assertEquals(marks[0].width, mark.width, 0.5f, "mark ${keys[index]} is not cut")
            }
            val lineTops = marks.map { it.top }.distinct()
            assertEquals(3, lineTops.size, "nine marks wrap onto three lines of three: $marks")
            onNodeWithText("+", substring = true, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun deprecatedRuntimeStaysVisibleWhenMigratingAgentRunsOnIt() =
        runRobolectricComposeUiTest {
            val targets =
                listOf(
                    AgentMigrationComputer(
                        id = "m-gem",
                        name = "Gemini Host",
                        isComputer = true,
                        online = true,
                        mine = true,
                        agentCount = 1,
                        runtimes = listOf("claude", "gemini", "copilot"),
                    ),
                    AgentMigrationComputer(
                        id = "m-only-dep",
                        name = "Legacy Only Host",
                        isComputer = true,
                        online = true,
                        mine = true,
                        agentCount = 2,
                        runtimes = listOf("copilot"),
                    ),
                )

            val eligibility =
                mapOf(
                    "m-gem" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                    "m-only-dep" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                )

            setContent {
                MigrationFixtureHost {
                    AgentMigrationTargetList(
                        targets = targets,
                        hostedOption = null,
                        selected = "m-gem",
                        enabled = true,
                        agentRuntime = "gemini",
                        agentName = "Gem",
                        usage = null,
                        eligibility = eligibility,
                        onSelect = {},
                        runtimeFilter = listOf("gemini", "copilot"),
                    )
                }
            }
            waitForIdle()

            // Migrating a Gemini CLI agent keeps Gemini visible while still hiding other deprecated runtimes (Copilot).
            onNodeWithTag(AgentMigrationTargetTestTags.runtimeMarks("m-gem"), useUnmergedTree = true)
                .assertContentDescriptionEquals("Claude Code, Gemini CLI")
            onAllNodesWithTag(AgentMigrationTargetTestTags.runtimeMarkItem("m-gem", "gemini"), useUnmergedTree = true)
                .assertCountEquals(1)
            onAllNodesWithTag(AgentMigrationTargetTestTags.runtimeMarkItem("m-gem", "copilot"), useUnmergedTree = true)
                .assertCountEquals(0)

            // A computer whose reported runtimes are all deprecated (and not the agent's runtime) omits marks & dot,
            // leaving its info line cleanly visible on its own.
            onAllNodesWithTag(AgentMigrationTargetTestTags.runtimeMarks("m-only-dep"), useUnmergedTree = true)
                .assertCountEquals(0)
            assertEquals(0, placedFactsSeparators("m-only-dep"))
            onNodeWithTag(AgentMigrationTargetTestTags.info("m-only-dep"), useUnmergedTree = true)
                .assertIsDisplayed()
            assertEquals(listOf("2 agents"), infoFacts("m-only-dep"))
        }

    @Test
    fun centerScrollOffsetCalculatesClampedCenter() {
        // Exact centering in the middle of the scrollable range.
        assertEquals(
            280,
            agentMigrationTargetCenterScrollOffset(
                rowTopPx = 400f,
                rowHeightPx = 60,
                viewportHeightPx = 300,
                maxScrollPx = 800,
            ),
        )
        // Clamped to 0 when the row is already near the top.
        assertEquals(
            0,
            agentMigrationTargetCenterScrollOffset(
                rowTopPx = 10f,
                rowHeightPx = 60,
                viewportHeightPx = 300,
                maxScrollPx = 800,
            ),
        )
        // Clamped to maxScrollPx when the row is near the bottom.
        assertEquals(
            800,
            agentMigrationTargetCenterScrollOffset(
                rowTopPx = 1040f,
                rowHeightPx = 60,
                viewportHeightPx = 300,
                maxScrollPx = 800,
            ),
        )
        // Returns 0 when content fits inside viewport or viewport is not measured.
        assertEquals(
            0,
            agentMigrationTargetCenterScrollOffset(
                rowTopPx = 120f,
                rowHeightPx = 60,
                viewportHeightPx = 300,
                maxScrollPx = 0,
            ),
        )
        assertEquals(
            0,
            agentMigrationTargetCenterScrollOffset(
                rowTopPx = 120f,
                rowHeightPx = 60,
                viewportHeightPx = 0,
                maxScrollPx = 400,
            ),
        )
    }

    @Test
    fun preselectedTargetBelowFoldScrollsToCenterOnOpen() =
        runRobolectricComposeUiTest {
            val prefs = KeyValueAgentMigrationTargetPreferenceRepository(MapPreferenceStore())
            val computers =
                listOf(
                    AgentMigrationComputer(id = sourceId, name = "Source", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                ) +
                    (1..16).map { index ->
                        AgentMigrationComputer(
                            id = "m-$index",
                            name = "Computer ${index.toString().padStart(2, '0')}",
                            isComputer = true,
                            online = true,
                            mine = index <= 8,
                            ownerName = if (index <= 8) null else "Tao",
                            agentCount = index,
                            runtimes = listOf("claude"),
                        )
                    }
            val eligibility = (1..16).associate { index -> "m-$index" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()) }
            val dataSource = FakeDataSource(eligibility)

            setContent {
                MigrationFixtureHost {
                    CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(RaftTimeContext(0, now))) {
                        val scope = rememberCoroutineScope()
                        val store =
                            remember {
                                AgentMigrationStore(dataSource, scope).also {
                                    it.dispatch(AgentMigrationIntent.PrepareStart(agentId, checkPlan = false))
                                }
                            }
                        val state by store.state.collectAsState()
                        val inputs =
                            AgentMigrationSectionInputs(
                                sourceMachineId = sourceId,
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
                                nowMillis = { now },
                            )
                        AgentMigrationStartDialog(
                            state = state,
                            inputs = inputs,
                            initialTarget = "m-11",
                            onStart = { _, _, _ -> },
                            onDismiss = {},
                            sortPreferences = prefs,
                        )
                    }
                }
            }

            waitForIdle()

            val viewport = onNodeWithTag(AgentMigrationTargetTestTags.ScrollList).fetchSemanticsNode().boundsInRoot
            val selectedRow = onNodeWithTag(AgentMigrationTargetTestTags.row("m-11"), useUnmergedTree = true).fetchSemanticsNode()
            val firstRow = onNodeWithTag(AgentMigrationTargetTestTags.row("m-1"), useUnmergedTree = true).fetchSemanticsNode()
            val viewportCenterY = (viewport.top + viewport.bottom) / 2f
            val selectedCenterY = selectedRow.positionInRoot.y + selectedRow.size.height / 2f
            val firstRowBottom = firstRow.positionInRoot.y + firstRow.size.height
            assertTrue(
                firstRowBottom <= viewport.top + 1f,
                "Expected list to scroll past first row (firstBottom=$firstRowBottom, viewport=$viewport)",
            )
            assertTrue(
                abs(selectedCenterY - viewportCenterY) <= 2f,
                "Expected preselected row to be centered in viewport (selectedCenterY=$selectedCenterY, viewport=$viewport)",
            )
        }

    @Test
    fun preselectedTargetStaysCenteredWhenOptionsReorderDuringSettling() =
        runRobolectricComposeUiTest {
            var settled by mutableStateOf(false)
            var targets by mutableStateOf(
                (1..16).map { index ->
                    AgentMigrationComputer(
                        id = "m-$index",
                        name = "Computer ${index.toString().padStart(2, '0')}",
                        isComputer = true,
                        online = true,
                        mine = true,
                        agentCount = index,
                        runtimes = listOf("claude"),
                    )
                },
            )

            setContent {
                MigrationFixtureHost {
                    AgentMigrationTargetList(
                        targets = targets,
                        hostedOption = null,
                        selected = "m-12",
                        enabled = true,
                        agentRuntime = "claude",
                        agentName = "Atlas",
                        usage = null,
                        onSelect = {},
                        sort = AgentMigrationTargetSort.Agents,
                        runtimeFilter = listOf("claude"),
                        listSettled = settled,
                    )
                }
            }

            waitForIdle()

            val viewportBefore = onNodeWithTag(AgentMigrationTargetTestTags.ScrollList).fetchSemanticsNode().boundsInRoot
            val rowBefore = onNodeWithTag(AgentMigrationTargetTestTags.row("m-12"), useUnmergedTree = true).fetchSemanticsNode()
            val firstTopBefore = onNodeWithTag(AgentMigrationTargetTestTags.row("m-1"), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
            val rowBeforeCenterY = rowBefore.positionInRoot.y + rowBefore.size.height / 2f
            assertTrue(
                abs(rowBeforeCenterY - (viewportBefore.top + viewportBefore.bottom) / 2f) <= 2f,
                "Expected initial preselected row centered before settling (rowCenterY=$rowBeforeCenterY, viewport=$viewportBefore)",
            )

            // Reorder during load settling: m-12 moves from index 11 up to index 6 as load finishes.
            targets =
                targets.map { computer ->
                    when (computer.id) {
                        "m-12" -> computer.copy(agentCount = 6)
                        else -> {
                            val idx = computer.id.removePrefix("m-").toInt()
                            computer.copy(agentCount = if (idx >= 6) idx + 1 else idx)
                        }
                    }
                }
            settled = true
            waitForIdle()

            val viewportAfter = onNodeWithTag(AgentMigrationTargetTestTags.ScrollList).fetchSemanticsNode().boundsInRoot
            val rowAfter = onNodeWithTag(AgentMigrationTargetTestTags.row("m-12"), useUnmergedTree = true).fetchSemanticsNode()
            val firstTopAfter = onNodeWithTag(AgentMigrationTargetTestTags.row("m-1"), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
            val rowAfterCenterY = rowAfter.positionInRoot.y + rowAfter.size.height / 2f
            assertTrue(
                firstTopAfter > firstTopBefore + 10f,
                "Expected scroll offset to adjust upward after reorder (firstTopBefore=$firstTopBefore, firstTopAfter=$firstTopAfter)",
            )
            assertTrue(
                abs(rowAfterCenterY - (viewportAfter.top + viewportAfter.bottom) / 2f) <= 2f,
                "Expected preselected row to remain centered after settling reorder (rowCenterY=$rowAfterCenterY, viewport=$viewportAfter)",
            )
        }

    /**
     * dm:@artin:#219 (feedback 3f745acd): while the list settles, each usage / eligibility reply
     * reorders rows; the list must hold its scroll position through those replies (no one-frame-late
     * re-center per reply) and center the selected row once more only when it settles.
     */
    @Test
    fun settlingRepliesDoNotScrollTheListUntilItSettles() =
        runRobolectricComposeUiTest {
            var settled by mutableStateOf(false)
            var targets by mutableStateOf(
                (1..16).map { index ->
                    AgentMigrationComputer(
                        id = "m-$index",
                        name = "Computer ${index.toString().padStart(2, '0')}",
                        isComputer = true,
                        online = true,
                        mine = true,
                        agentCount = index,
                        runtimes = listOf("claude"),
                    )
                },
            )

            setContent {
                MigrationFixtureHost {
                    AgentMigrationTargetList(
                        targets = targets,
                        hostedOption = null,
                        selected = "m-12",
                        enabled = true,
                        agentRuntime = "claude",
                        agentName = "Atlas",
                        usage = null,
                        onSelect = {},
                        sort = AgentMigrationTargetSort.Agents,
                        runtimeFilter = listOf("claude"),
                        listSettled = settled,
                    )
                }
            }

            waitForIdle()

            fun firstRowTop(): Float =
                onNodeWithTag(AgentMigrationTargetTestTags.row("m-1"), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
            fun selectedCenterOffset(): Float {
                val viewport = onNodeWithTag(AgentMigrationTargetTestTags.ScrollList).fetchSemanticsNode().boundsInRoot
                val row = onNodeWithTag(AgentMigrationTargetTestTags.row("m-12"), useUnmergedTree = true).fetchSemanticsNode()
                return row.positionInRoot.y + row.size.height / 2f - (viewport.top + viewport.bottom) / 2f
            }

            assertTrue(abs(selectedCenterOffset()) <= 2f, "Expected m-12 centered on open (offset=${selectedCenterOffset()})")
            val openTop = firstRowTop()

            // Three replies arrive while settling, each moving m-12 to another place in the list.
            listOf(2, 4, 9).forEach { rank ->
                targets =
                    targets.map { computer ->
                        val idx = computer.id.removePrefix("m-").toInt()
                        when {
                            computer.id == "m-12" -> computer.copy(agentCount = rank)
                            idx >= rank -> computer.copy(agentCount = idx + 1)
                            else -> computer.copy(agentCount = idx)
                        }
                    }
                waitForIdle()
                assertTrue(
                    abs(firstRowTop() - openTop) <= 1f,
                    "A reply while settling must not scroll the list (rank=$rank, openTop=$openTop, now=${firstRowTop()})",
                )
            }

            settled = true
            waitForIdle()
            assertTrue(
                abs(selectedCenterOffset()) <= 2f,
                "Expected m-12 centered once the list settles (offset=${selectedCenterOffset()})",
            )
            val settledTop = firstRowTop()

            // After settling, later replies (an eligibility reload, a Computer going online) keep the position.
            targets = targets.map { if (it.id == "m-12") it.copy(agentCount = 15) else it }
            waitForIdle()
            assertTrue(
                abs(firstRowTop() - settledTop) <= 1f,
                "A reply after settling must not scroll the list (settledTop=$settledTop, now=${firstRowTop()})",
            )
        }

    @Test
    fun autoCenterIsDueOnOpenAndOnSettleOnly() {
        // Open: the first centering is due even before the list settles.
        assertTrue(agentMigrationTargetAutoCenterDue(autoCenterDisabled = false, autoCenterComplete = false, openCenterDone = false, listSettled = false))
        // Settling replies after the open's centering: nothing scrolls.
        assertFalse(agentMigrationTargetAutoCenterDue(autoCenterDisabled = false, autoCenterComplete = false, openCenterDone = true, listSettled = false))
        // Settled: one more centering.
        assertTrue(agentMigrationTargetAutoCenterDue(autoCenterDisabled = false, autoCenterComplete = false, openCenterDone = true, listSettled = true))
        // Done, or the person took over: never again.
        assertFalse(agentMigrationTargetAutoCenterDue(autoCenterDisabled = false, autoCenterComplete = true, openCenterDone = true, listSettled = true))
        assertFalse(agentMigrationTargetAutoCenterDue(autoCenterDisabled = true, autoCenterComplete = false, openCenterDone = false, listSettled = false))
    }

    @Test
    fun manualSelectionDoesNotReCenterList() =
        runRobolectricComposeUiTest {
            val targets =
                (1..16).map { index ->
                    AgentMigrationComputer(
                        id = "m-$index",
                        name = "Computer ${index.toString().padStart(2, '0')}",
                        isComputer = true,
                        online = true,
                        mine = true,
                        agentCount = index,
                        runtimes = listOf("claude"),
                    )
                }
            var selected by mutableStateOf<String?>("m-10")

            setContent {
                MigrationFixtureHost {
                    AgentMigrationTargetList(
                        targets = targets,
                        hostedOption = null,
                        selected = selected,
                        enabled = true,
                        agentRuntime = "claude",
                        agentName = "Atlas",
                        usage = null,
                        onSelect = { selected = it },
                        sort = AgentMigrationTargetSort.Agents,
                        runtimeFilter = listOf("claude"),
                        listSettled = true,
                    )
                }
            }

            waitForIdle()

            val viewport = onNodeWithTag(AgentMigrationTargetTestTags.ScrollList).fetchSemanticsNode().boundsInRoot
            val row10 = onNodeWithTag(AgentMigrationTargetTestTags.row("m-10"), useUnmergedTree = true).fetchSemanticsNode()
            val row10CenterY = row10.positionInRoot.y + row10.size.height / 2f
            assertTrue(
                abs(row10CenterY - (viewport.top + viewport.bottom) / 2f) <= 2f,
                "Expected preselected m-10 centered initially (row10CenterY=$row10CenterY, viewport=$viewport)",
            )

            // m-11 sits visible below m-10; tapping it must not auto-scroll/re-center the list.
            val row11TopBeforeClick = onNodeWithTag(AgentMigrationTargetTestTags.row("m-11"), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
            onNodeWithText("Computer 11").performClick()
            waitForIdle()

            assertEquals("m-11", selected)
            val row11TopAfterClick = onNodeWithTag(AgentMigrationTargetTestTags.row("m-11"), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
            assertTrue(
                abs(row11TopAfterClick - row11TopBeforeClick) <= 1f,
                "Manual selection must not jump scroll position (before=$row11TopBeforeClick, after=$row11TopAfterClick)",
            )
        }

    @Test
    fun manualScrollDisablesFurtherAutoCenteringDuringSettling() =
        runRobolectricComposeUiTest {
            var settled by mutableStateOf(false)
            var targets by mutableStateOf(
                (1..16).map { index ->
                    AgentMigrationComputer(
                        id = "m-$index",
                        name = "Computer ${index.toString().padStart(2, '0')}",
                        isComputer = true,
                        online = true,
                        mine = true,
                        agentCount = index,
                        runtimes = listOf("claude"),
                    )
                },
            )

            setContent {
                MigrationFixtureHost {
                    AgentMigrationTargetList(
                        targets = targets,
                        hostedOption = null,
                        selected = "m-12",
                        enabled = true,
                        agentRuntime = "claude",
                        agentName = "Atlas",
                        usage = null,
                        onSelect = {},
                        sort = AgentMigrationTargetSort.Agents,
                        runtimeFilter = listOf("claude"),
                        listSettled = settled,
                    )
                }
            }

            waitForIdle()

            // User manually scrolls upward before settling completes.
            onNodeWithTag(AgentMigrationTargetTestTags.ScrollList).performTouchInput { swipeDown() }
            waitForIdle()

            val viewport = onNodeWithTag(AgentMigrationTargetTestTags.ScrollList).fetchSemanticsNode().boundsInRoot
            val row12AfterSwipe = onNodeWithTag(AgentMigrationTargetTestTags.row("m-12"), useUnmergedTree = true).fetchSemanticsNode()
            val viewportCenterY = (viewport.top + viewport.bottom) / 2f
            val row12CenterAfterSwipe = row12AfterSwipe.positionInRoot.y + row12AfterSwipe.size.height / 2f
            assertTrue(
                abs(row12CenterAfterSwipe - viewportCenterY) > 20f,
                "Expected manual swipe to move m-12 away from viewport center (row12Center=$row12CenterAfterSwipe, viewport=$viewport)",
            )

            // Settling completes with m-12 moving near the bottom: scroll must NOT snap back to center m-12.
            targets =
                targets.map { computer ->
                    if (computer.id == "m-12") computer.copy(agentCount = 99) else computer
                }
            settled = true
            waitForIdle()

            val row12AfterSettle = onNodeWithTag(AgentMigrationTargetTestTags.row("m-12"), useUnmergedTree = true).fetchSemanticsNode()
            val row12CenterAfterSettle = row12AfterSettle.positionInRoot.y + row12AfterSettle.size.height / 2f
            assertTrue(
                abs(row12CenterAfterSettle - viewportCenterY) > 20f,
                "Settling must not override user's manual scroll (row12Center=$row12CenterAfterSettle, viewport=$viewport)",
            )
        }

    private class FakeCardUsageApi(
        var getAnswer: (machineId: String, provider: String) -> HomeNetworkResponse = { _, _ ->
            HomeNetworkResponse(code = 200, bodyText = """{"state":"missing","snapshot":null}""")
        },
        var refreshAnswer: (machineId: String, provider: String, body: String) -> HomeNetworkResponse = { _, _, _ ->
            HomeNetworkResponse(code = 200, bodyText = """{"accepted":false,"state":"timeout"}""")
        },
    ) : RaftComputersApi {
        val getCalls = mutableListOf<Pair<String, String>>()
        val refreshCalls = mutableListOf<Triple<String, String, String>>()

        override suspend fun runtimeAccountUsage(serverId: ServerId, machineId: String, provider: String): HomeNetworkResponse {
            getCalls += machineId to provider
            return getAnswer(machineId, provider)
        }

        override suspend fun refreshRuntimeAccountUsage(
            serverId: ServerId,
            machineId: String,
            provider: String,
            body: String,
            priority: DataRequestPriority,
        ): HomeNetworkResponse {
            refreshCalls += Triple(machineId, provider, body)
            return refreshAnswer(machineId, provider, body)
        }

        override suspend fun machines(serverId: ServerId): HomeNetworkResponse = error("unused")
        override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = error("unused")
        override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = error("unused")
        override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = error("unused")
        override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse =
            error("unused")
    }

    private fun cardUsageSnapshotJson(collectedAt: String, usedRatio: Double = 0.25): String =
        """
        {
          "protocolVersion": 2,
          "provider": "claude",
          "collectedAt": "$collectedAt",
          "staleAfter": "2099-01-01T00:00:00.000Z",
          "collectorVersion": "test",
          "accounts": [{
            "accountKey": "${"c".repeat(64)}",
            "planLabel": "max",
            "maskedLabel": "k****y@example.com",
            "health": "ok",
            "windows": [{
              "id": "five_hour",
              "label": "Current session",
              "status": "ok",
              "usedRatio": $usedRatio,
              "resetsAt": "2099-01-01T05:00:00.000Z"
            }]
          }]
        }
        """.trimIndent()

    @Test
    fun computerCardOpenTriggersFreshGetAndManualRefreshUpdatesCardRowAndEligibility() =
        runRobolectricComposeUiTest {
            val api = FakeCardUsageApi()
            val owner = SharedComputersOwner(environmentId = "https://raft.example", accountId = "u-1", sessionGeneration = "gen-1")
            val usageStore =
                SharedRuntimeAccountUsageStore(
                    client = RaftComputersApiClient(api),
                    currentIdentity = { owner },
                    clock = { now },
                )
            val usageAccess =
                MembersRuntimeAccountUsageAccess(
                    store = usageStore,
                    owner = owner,
                    serverId = "server-1",
                    viewer = RuntimeAccountUsageViewer(currentUserId = "u-1", canEditMachines = true),
                )
            val computers =
                listOf(
                    AgentMigrationComputer(id = sourceId, name = "Source", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                    AgentMigrationComputer(id = "m-south", name = "south", isComputer = true, online = true, mine = true, attachedByCurrentUser = true, runtimes = listOf("claude")),
                    AgentMigrationComputer(id = "m-offline", name = "attic", isComputer = true, online = false, offline = true, mine = true, attachedByCurrentUser = true, runtimes = listOf("claude")),
                )
            val dataSource =
                FakeDataSource(
                    mapOf(
                        "m-south" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                    ),
                )

            setContent {
                MigrationFixtureHost {
                    CompositionLocalProvider(
                        LocalRaftTimeContextProvider provides RaftTimeContextProvider(RaftTimeContext(0, now)),
                        LocalMembersRuntimeAccountUsageAccess provides usageAccess,
                    ) {
                        val scope = rememberCoroutineScope()
                        val store =
                            remember {
                                AgentMigrationStore(dataSource, scope).also {
                                    it.dispatch(AgentMigrationIntent.PrepareStart(agentId, checkPlan = false))
                                }
                            }
                        val state by store.state.collectAsState()
                        val inputs =
                            AgentMigrationSectionInputs(
                                sourceMachineId = sourceId,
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
                                agentName = "Kirby",
                                nowMillis = { now },
                            )
                        AgentMigrationStartDialog(
                            state = state,
                            inputs = inputs,
                            initialTarget = "m-south",
                            onStart = { _, _, _ -> },
                            onDismiss = {},
                        )
                    }
                }
            }

            waitUntil(timeoutMillis = 5_000L) { api.getCalls.any { it.first == "m-south" } && dataSource.migrationTargetsCalls >= 1 }
            val initialSouthGets = api.getCalls.count { it.first == "m-south" }
            val eligibilityBeforeOpen = dataSource.migrationTargetsCalls

            // Server has a fresh reading by the time the card opens: open-time GET reads past 60s cache (no POST).
            api.getAnswer = { machineId, _ ->
                if (machineId == "m-south") {
                    HomeNetworkResponse(
                        code = 200,
                        bodyText = """{"state":"fresh","snapshot":${cardUsageSnapshotJson("2026-10-23T11:55:00.000Z", 0.25)}}""",
                    )
                } else {
                    HomeNetworkResponse(code = 200, bodyText = """{"state":"missing","snapshot":null}""")
                }
            }

            onNodeWithTag(AgentMigrationTargetTestTags.detailsButton("m-south")).performClick()
            waitUntil(timeoutMillis = 5_000L) { api.getCalls.count { it.first == "m-south" } == initialSouthGets + 1 }
            waitForIdle()
            assertEquals(0, api.refreshCalls.size, "open-time read must never send POST /refresh")
            onNodeWithText("k****y@example.com").assertIsDisplayed()
            waitUntil(timeoutMillis = 5_000L) { dataSource.migrationTargetsCalls >= eligibilityBeforeOpen + 1 }

            // Manual refresh button sends POST /refresh with reason=manual, updates card & row, and re-reads eligibility.
            val eligibilityBeforeManual = dataSource.migrationTargetsCalls
            api.refreshAnswer = { _, _, _ ->
                HomeNetworkResponse(
                    code = 200,
                    bodyText = """{"accepted":true,"state":"fresh","snapshot":${cardUsageSnapshotJson("2026-10-23T11:59:00.000Z", 0.50)}}""",
                )
            }
            onNodeWithTag(AgentMigrationTargetTestTags.refreshUsage("m-south")).assertIsDisplayed().performClick()
            waitUntil(timeoutMillis = 5_000L) { api.refreshCalls.size == 1 && dataSource.migrationTargetsCalls >= eligibilityBeforeManual + 1 }
            waitForIdle()
            assertTrue(api.refreshCalls[0].third.contains("\"manual\""))
            onNodeWithText("50% used", substring = true).assertIsDisplayed()

            // Offline computer hides the Refresh usage button and renders plain title when onOpenComputer is null.
            onNodeWithTag(AgentMigrationTargetTestTags.openComputer("m-south")).assertDoesNotExist()
        }

    @Test
    fun offlineComputerHidesRefreshButtonAndFailurePreservesOldNumbers() =
        runRobolectricComposeUiTest {
            val api =
                FakeCardUsageApi(
                    getAnswer = { machineId, _ ->
                        if (machineId == "m-online") {
                            HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"state":"fresh","snapshot":${cardUsageSnapshotJson("2026-10-23T11:50:00.000Z", 0.25)}}""",
                            )
                        } else {
                            HomeNetworkResponse(code = 200, bodyText = """{"state":"missing","snapshot":null}""")
                        }
                    },
                    refreshAnswer = { _, _, _ ->
                        HomeNetworkResponse(code = 200, bodyText = """{"accepted":false,"state":"timeout"}""")
                    },
                )
            val owner = SharedComputersOwner(environmentId = "https://raft.example", accountId = "u-1", sessionGeneration = "gen-1")
            val usageAccess =
                MembersRuntimeAccountUsageAccess(
                    store =
                        SharedRuntimeAccountUsageStore(
                            client = RaftComputersApiClient(api),
                            currentIdentity = { owner },
                            clock = { now },
                        ),
                    owner = owner,
                    serverId = "server-1",
                    viewer = RuntimeAccountUsageViewer(currentUserId = "u-1", canEditMachines = true),
                )
            val targets =
                listOf(
                    AgentMigrationComputer(id = "m-online", name = "south", isComputer = true, online = true, mine = true, attachedByCurrentUser = true, runtimes = listOf("claude")),
                    AgentMigrationComputer(id = "m-offline", name = "attic", isComputer = true, online = false, offline = true, mine = true, attachedByCurrentUser = true, runtimes = listOf("claude")),
                )

            setContent {
                MigrationFixtureHost {
                    CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(RaftTimeContext(0, now))) {
                        AgentMigrationTargetList(
                            targets = targets,
                            hostedOption = null,
                            selected = "m-online",
                            enabled = true,
                            agentRuntime = "claude",
                            usage = usageAccess,
                            onSelect = {},
                        )
                    }
                }
            }

            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.detailsButton("m-online")).performClick()
            waitForIdle()
            onNodeWithText("25% used", substring = true).assertIsDisplayed()

            onNodeWithTag(AgentMigrationTargetTestTags.refreshUsage("m-online")).performClick()
            waitUntil(timeoutMillis = 5_000L) { api.refreshCalls.size == 1 }
            waitForIdle()
            // Old numbers stay while the Updated line reports the timeout.
            onNodeWithText("25% used", substring = true).assertIsDisplayed()
            onNodeWithText("This check timed out", substring = true).assertIsDisplayed()
        }

    @Test
    fun offlineComputerCardHasNoRefreshButton() =
        runRobolectricComposeUiTest {
            val api = FakeCardUsageApi()
            val owner = SharedComputersOwner(environmentId = "https://raft.example", accountId = "u-1", sessionGeneration = "gen-1")
            val usageAccess =
                MembersRuntimeAccountUsageAccess(
                    store =
                        SharedRuntimeAccountUsageStore(
                            client = RaftComputersApiClient(api),
                            currentIdentity = { owner },
                            clock = { now },
                        ),
                    owner = owner,
                    serverId = "server-1",
                    viewer = RuntimeAccountUsageViewer(currentUserId = "u-1", canEditMachines = true),
                )
            val targets =
                listOf(
                    AgentMigrationComputer(id = "m-offline", name = "attic", isComputer = true, online = false, offline = true, mine = true, attachedByCurrentUser = true, runtimes = listOf("claude")),
                )

            setContent {
                MigrationFixtureHost {
                    CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(RaftTimeContext(0, now))) {
                        AgentMigrationTargetList(
                            targets = targets,
                            hostedOption = null,
                            selected = null,
                            enabled = true,
                            agentRuntime = "claude",
                            usage = usageAccess,
                            onSelect = {},
                        )
                    }
                }
            }

            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.detailsButton("m-offline")).performClick()
            waitForIdle()
            onNodeWithText("No usage yet").assertIsDisplayed()
            onNodeWithTag(AgentMigrationTargetTestTags.refreshUsage("m-offline")).assertDoesNotExist()
            onNodeWithContentDescription("Refresh usage").assertDoesNotExist()
        }

    @Test
    fun clickingCardTitleOpensComputerAndReturningRestoresDialogWithSelectedTarget() =
        runRobolectricComposeUiTest {
            val openedComputers = mutableListOf<String>()
            var pageActive by mutableStateOf(true)
            val computers =
                listOf(
                    AgentMigrationComputer(id = sourceId, name = "Source", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                    AgentMigrationComputer(id = "m-north", name = "north", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                    AgentMigrationComputer(id = "m-south", name = "south", isComputer = true, online = true, mine = true, runtimes = listOf("claude")),
                )
            val dataSource =
                FakeDataSource(
                    mapOf(
                        "m-north" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                        "m-south" to AgentMigrationTargetEligibility(ok = true, reasons = emptyList()),
                    ),
                )

            setContent {
                MigrationFixtureHost {
                    CompositionLocalProvider(
                        LocalRaftTimeContextProvider provides RaftTimeContextProvider(RaftTimeContext(0, now)),
                        LocalRaftPageActive provides pageActive,
                    ) {
                        val scope = rememberCoroutineScope()
                        val store =
                            remember {
                                AgentMigrationStore(dataSource, scope).also {
                                    it.dispatch(AgentMigrationIntent.PrepareStart(agentId, checkPlan = false))
                                }
                            }
                        val state by store.state.collectAsState()
                        AgentMigrationSection(
                            state = state,
                            inputs =
                                AgentMigrationSectionInputs(
                                    sourceMachineId = sourceId,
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
                                    agentName = "Kirby",
                                    nowMillis = { now },
                                    onOpenComputer = { machineId ->
                                        openedComputers += machineId
                                        pageActive = false
                                    },
                                ),
                        )
                    }
                }
            }

            waitForIdle()
            // Open Move dialog from AgentMigrationSection.
            onNodeWithText("Move to another computer").performClick()
            waitForIdle()

            // Pick south, then inspect north's info card and click north's title.
            onNodeWithText("south").performClick()
            waitForIdle()
            onNodeWithText("south").assertIsSelected()
            onNodeWithTag(AgentMigrationTargetTestTags.detailsButton("m-north")).performClick()
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.openComputer("m-north")).assertIsDisplayed().performClick()
            waitForIdle()

            assertEquals(listOf("m-north"), openedComputers)
            // Dialog closed cleanly while on north's Computer page.
            onNodeWithTag(AgentMigrationTargetTestTags.ScrollList).assertDoesNotExist()

            // Return from Computer detail page -> Move dialog reopens with south still selected.
            pageActive = true
            waitForIdle()
            onNodeWithTag(AgentMigrationTargetTestTags.ScrollList).assertExists()
            onNodeWithText("south").assertIsSelected()

            // Submitting the reopened dialog starts migration to south (not the default north).
            onNodeWithText("Move").assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf<AgentMigrationTarget>(AgentMigrationTarget.Computer("m-south")), dataSource.starts)
        }

    /** The "·"s placed on [machineId]'s facts line (a [RaftChoiceListMetaLine]): none where a group starts a line. */
    private fun ComposeUiTest.placedFactsSeparators(machineId: String): Int =
        onAllNodes(
            hasTestTag(RaftChoiceListMetaTestTags.Separator) and
                hasAnyAncestor(hasTestTag(RaftChoiceListMetaTestTags.Line) and hasAnyDescendant(hasTestTag(AgentMigrationTargetTestTags.info(machineId)))),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().count { it.layoutInfo.isPlaced }

    /** The facts of [machineId]'s info group, one entry each. */
    private fun ComposeUiTest.infoFacts(machineId: String): List<String> =
        onAllNodes(
            hasTestTag(RaftChoiceListMetaTestTags.Fact) and hasAnyAncestor(hasTestTag(AgentMigrationTargetTestTags.info(machineId))),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().map { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } }
}
