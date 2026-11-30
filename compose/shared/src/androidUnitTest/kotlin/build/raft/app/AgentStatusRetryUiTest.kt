package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentMigrationIntent
import build.raft.app.data.AgentMigrationState
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftProGateDecision
import build.raft.app.data.SharedServerMemberStatus
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentProfileHeader
import build.raft.app.model.AgentReadiness
import build.raft.app.model.AgentReadinessFact
import build.raft.app.model.AgentReadinessResource
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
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
 * The agent page's status on a real composition (AGENTS.md "Compose UI tests"), against the web
 * behaviour tests: botiverse/slock #13345 agentRuntimeErrorBanner.behavior.test.tsx (Retry on
 * every status that needs a manual restart, `agent-status-retry`), #13575 (a revoked Computer's
 * agent reads "Computer access revoked: move the agent…", and Move places it without the Pro
 * gate) and #13604 (its workspace says so, without Retry).
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class AgentStatusRetryUiTest {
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

    private val agent = MemberProfile(id = MemberId("agent-1"), displayName = "Ruby", handle = "ruby", kind = MemberKind.Agent)

    private fun status(status: AgentStatus, detailKind: String? = null): RaftAgentStatusIndicatorState =
        SharedServerMemberStatus(
            status = status,
            presence = status.presence,
            detailKind = detailKind,
            runtime = "codex",
            external = false
        ).toRaftAgentStatusIndicatorState()

    private fun ComposeUiTest.showHero(
        state: RaftAgentStatusIndicatorState,
        summary: AgentDetailSummary = AgentDetailSummary(id = "agent-1", name = "ruby", runtime = "codex"),
        member: MemberProfile = agent,
        onRetry: (() -> Unit)?,
        retryInProgress: Boolean = false,
    ) {
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize()) {
                    MembersAgentProfileHeader(
                        member = member,
                        summary = summary,
                        canEdit = false,
                        agentStatusObservedState = state,
                        agentStatusIndicatorState = state,
                        onChangeAvatar = {},
                        showActivityDetail = true,
                        onRetry = onRetry,
                        retryInProgress = retryInProgress,
                    )
                }
            }
        }
    }

    @Test
    fun whileTheRestartRunsItShowsSpinnerAndIsDisabled() =
        runRobolectricComposeUiTest {
            var retries = 0
            showHero(status(AgentStatus.Error), onRetry = { retries += 1 }, retryInProgress = true)
            onNodeWithContentDescription("Restarting…", useUnmergedTree = true).assertExists()
            onNodeWithTag(AgentStatusRetryTestTags.Retry).assertIsNotEnabled()
            onNodeWithTag(AgentStatusRetryTestTags.Retry).performClick()
            waitForIdle()
            assertEquals(0, retries, "tapping Retry while restarting must not trigger a second restart")
        }

    @Test
    fun longStatusChipShrinksOnSameLineAsRetryOnNarrowWidth() =
        runRobolectricComposeUiTest {
            val state =
                SharedServerMemberStatus(
                    status = AgentStatus.Error,
                    presence = AgentStatus.Error.presence,
                    runtime = "codex",
                    external = false,
                    deliveryHold =
                        build.raft.app.model.AgentDeliveryHold(
                            reason = build.raft.app.model.AgentDeliveryHoldReason.ProviderLimit,
                            providerLimitDetail = build.raft.app.model.AgentProviderLimitHoldKind.QuotaExhausted,
                            since = 1_000L,
                        ),
                ).toRaftAgentStatusIndicatorState()
            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.width(190.dp)) {
                        MembersAgentProfileHeader(
                            member = agent,
                            summary = AgentDetailSummary(id = "agent-1", name = "ruby", runtime = "codex"),
                            canEdit = false,
                            agentStatusObservedState = state,
                            agentStatusIndicatorState = state,
                            onChangeAvatar = {},
                            showActivityDetail = true,
                            onRetry = {},
                            retryInProgress = false,
                        )
                    }
                }
            }
            waitForIdle()
            onNode(
                hasAnyAncestor(hasTestTag(AgentStatusRetryTestTags.Row)) and hasTestTag(AgentStatusRetryTestTags.Retry),
                useUnmergedTree = true,
            ).assertExists()
            val chipBounds = onNodeWithTag(AgentReadinessTestTags.ProfileChip).getUnclippedBoundsInRoot()
            val retryBounds = onNodeWithTag(AgentStatusRetryTestTags.Retry).getUnclippedBoundsInRoot()
            assertTrue(
                retryBounds.top < chipBounds.bottom && chipBounds.top < retryBounds.bottom,
                "Expected Retry ($retryBounds) to stay on the same line as shrinking chip ($chipBounds) on narrow width",
            )
            assertTrue(
                retryBounds.left >= chipBounds.right,
                "Expected Retry ($retryBounds) to sit after the status chip ($chipBounds)",
            )
            assertTrue(
                retryBounds.right <= 190.dp,
                "Expected Retry ($retryBounds) to stay whole within container width 190.dp",
            )
        }

    @Test
    fun readinessVerificationRequiredKeepsRetryInStatusRowAndMovesLinkToDetailSentence() =
        runRobolectricComposeUiTest {
            val readiness =
                AgentReadiness(
                    state = "blocked",
                    primary =
                        AgentReadinessFact(
                            resource = AgentReadinessResource(kind = "login", key = "shared:claude"),
                            code = "verification_required",
                            behaviour = "blocked",
                            since = 1_000L,
                        ),
                    scope = "computer",
                    actor = "computer_owner",
                )
            val state =
                SharedServerMemberStatus(
                    status = AgentStatus.Error,
                    presence = AgentStatus.Error.presence,
                    runtime = "claude",
                    external = false,
                    readiness = readiness,
                ).toRaftAgentStatusIndicatorState()
            showHero(
                state = state,
                summary = AgentDetailSummary(id = "agent-1", name = "ruby", runtime = "claude"),
                member = agent.copy(agentReadiness = readiness),
                onRetry = {},
                retryInProgress = false,
            )
            onNode(
                hasAnyAncestor(hasTestTag(AgentStatusRetryTestTags.Row)) and hasTestTag(AgentStatusRetryTestTags.Retry),
                useUnmergedTree = true,
            ).assertExists()
            onAllNodes(
                hasAnyAncestor(hasTestTag(AgentStatusRetryTestTags.Row)) and hasText("Open the Anthropic verification portal", substring = true),
                useUnmergedTree = true,
            ).assertCountEquals(0)
            onNode(
                hasAnyAncestor(hasTestTag(AgentReadinessTestTags.ProfileDetail)) and
                    hasText("Open the Anthropic verification portal") and
                    hasClickAction(),
                useUnmergedTree = true,
            ).assertExists()
        }

    @Test
    fun moveFromARevokedComputerSkipsTheProGateAndTheCloud() =
        runRobolectricComposeUiTest {
            val intents = mutableListOf<AgentMigrationIntent>()
            var billingOpened = 0
            setContent {
                MigrationFixtureHost {
                    AgentMigrationSection(
                        AgentMigrationState(agentId = agent.id, loaded = true),
                        AgentMigrationSectionInputs(
                            sourceMachineId = "m-revoked",
                            computers = listOf(AgentMigrationComputer("m-target", "KopiC", isComputer = true)),
                            hostedAvailable = true,
                            proGate = RaftProGateDecision.UpgradeRequired,
                            proGateChecking = false,
                            onIntent = { intents += it },
                            onOpenBilling = { billingOpened++ },
                            onCopy = {},
                            formatTimestamp = { null },
                            onAgentPlacementChanged = {},
                            placesWithoutSource = true,
                        ),
                    )
                }
            }
            // No cloud entry ("Move agent"): the plain computer move.
            onAllNodesWithText("Move agent").assertCountEquals(0)
            onNodeWithText("Move to another computer").performClick()
            waitForIdle()
            assertEquals(0, billingOpened, "placing is not a Pro migration")
            assertTrue(AgentMigrationIntent.ClearStartError in intents, "the start dialog opened")
            // The dialog says nothing can be brought over (web `agent-migration-place-note`).
            onNodeWithTag(AgentMigrationSectionTestTags.PlaceNote).assertExists()
            onNodeWithText("This agent's Computer lost its access to the server", substring = true).assertExists()
        }
}
