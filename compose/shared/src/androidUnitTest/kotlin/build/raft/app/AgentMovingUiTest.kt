package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.agents.AgentMovingTestTags
import build.raft.app.agents.AgentRevealMoveEffect
import build.raft.app.agents.AgentRevealMoveSignals
import build.raft.app.agents.LocalAgentMigrationNoticeOverride
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentActivityDetailKindWakeCrashLoopBlocked
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentMigrationNotice
import build.raft.app.data.AgentMigrationTransferProgress
import build.raft.app.data.AppLocale
import build.raft.app.data.SharedServerMemberStatus
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentProfileHeader
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentReadiness
import build.raft.app.model.AgentReadinessFact
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ThreadDmAgentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for `#wg-mobile-sync:#606` (`botiverse/slock#19917`):
 * - Sidebar DM row shows "Moving" while moving, and switches back to runtime/activity on two-pass work.
 * - DM header shows "Moving" / "Moving 43%" as a clickable link that requests revealing the move.
 * - Profile status badge shows "Moving 43%" with no Retry beside it, reveals move on tap when
 *   authorized, is non-clickable when viewer lacks detail/migration access, and lets paused wakes
 *   keep their own offline words + Retry.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class AgentMovingUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setup() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        AgentRevealMoveSignals.clear()
    }

    @AfterTest
    fun tearDown() {
        AgentRevealMoveSignals.clear()
        StringDesc.localeType = previousLocale
    }

    private val agent = MemberProfile(id = MemberId("agent-1"), displayName = "Ruby", handle = "ruby", kind = MemberKind.Agent)

    private fun indicator(
        status: AgentStatus? = AgentStatus.Online,
        moving: Boolean = true,
        detailKind: String? = null,
    ): RaftAgentStatusIndicatorState =
        SharedServerMemberStatus(
            status = status,
            presence = status?.presence ?: Presence.Offline,
            detailKind = detailKind,
            runtime = "codex",
            external = false,
            moving = moving,
            agentMoving = moving || detailKind != null,
        ).toRaftAgentStatusIndicatorState()

    private fun notice(received: Long? = 43L, total: Long? = 100L): AgentMigrationNotice =
        AgentMigrationNotice(
            agentId = "agent-1",
            migrationRef = "mig_1",
            state = "ready",
            revision = 2,
            transferProgress =
                if (received != null && total != null) {
                    AgentMigrationTransferProgress(receivedBytes = received, totalBytes = total, receivedChunks = 4, totalChunks = 10)
                } else {
                    null
                },
        )

    @Test
    fun sidebarDmRowShowsMovingAndYieldsToTwoPassWorking() = runRobolectricComposeUiTest {
        val stateFlow = MutableStateFlow<RaftAgentStatusIndicatorState?>(indicator(status = AgentStatus.Online, moving = true))
        val resolver: RaftAgentStatusResolver = { memberId ->
            if (memberId == "agent-1") stateFlow else flowOf(null)
        }
        setContent {
            RaftDesignSystemTheme {
                DirectMessageAgentMeta(
                    agentMemberId = "agent-1",
                    agentStatusResolver = resolver,
                    selected = false,
                    agentName = "Ruby",
                )
            }
        }
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.SidebarMoving).assertIsDisplayed()
        onNodeWithText("Moving").assertIsDisplayed()

        // Two-pass move while agent is working: moving=false, status=Working -> "Moving" disappears.
        stateFlow.value = indicator(status = AgentStatus.Working, moving = false)
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.SidebarMoving).assertDoesNotExist()
    }

    @Test
    fun dmHeaderShowsMovingAndPercentAndTappingOpensMove() = runRobolectricComposeUiTest {
        var currentNotice by mutableStateOf<AgentMigrationNotice?>(notice(received = null, total = null))
        var opened = 0
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(
                    LocalAgentMigrationNoticeOverride provides { id -> if (id == "agent-1") currentNotice else null },
                ) {
                    ThreadDmAgentActivity(
                        state = indicator(status = AgentStatus.Online, moving = true),
                        agentName = "Ruby",
                        serverId = "srv-1",
                        agentId = "agent-1",
                        onOpenAgentMove = {
                            AgentRevealMoveSignals.requestRevealMove("agent-1")
                            opened += 1
                        },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.DmHeaderMoving).assertIsDisplayed()
        onNodeWithText("Moving").assertIsDisplayed()

        // Once download progress arrives, header updates to "Moving 43%".
        currentNotice = notice(received = 43L, total = 100L)
        waitForIdle()
        onNodeWithText("Moving 43%").assertIsDisplayed()

        // Tapping triggers reveal signal and opens profile.
        onNodeWithTag(AgentMovingTestTags.DmHeaderMoving).performClick()
        waitForIdle()
        assertEquals(1, opened)
        assertEquals("agent-1", AgentRevealMoveSignals.request.value?.agentId)
    }

    @Test
    fun profileBadgeShowsMovingPercentRevealsMoveHidesRetryAndRespectsPausedWakes() = runRobolectricComposeUiTest {
        var revealed = 0
        var showDetail by mutableStateOf(true)
        var currentIndicator by mutableStateOf(indicator(status = AgentStatus.Offline, moving = true))
        setContent {
            RaftDesignSystemTheme {
                AgentRevealMoveEffect(agentId = "agent-1", ready = true) {
                    revealed += 1
                }
                Column(Modifier.fillMaxSize()) {
                    MembersAgentProfileHeader(
                        member = agent,
                        summary = AgentDetailSummary(id = "agent-1", name = "ruby", runtime = "codex"),
                        canEdit = false,
                        agentStatusObservedState = currentIndicator,
                        agentStatusIndicatorState = currentIndicator,
                        onChangeAvatar = {},
                        showActivityDetail = showDetail,
                        onRetry = {},
                        movingServerId = "srv-1",
                        migrationNotice = notice(received = 43L, total = 100L),
                        onRevealMove = { AgentRevealMoveSignals.requestRevealMove("agent-1") },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.ProfileStatusMoving).assertIsDisplayed().assertHasClickAction()
        onNodeWithText("Moving 43%").assertIsDisplayed()
        onNodeWithTag(AgentStatusRetryTestTags.Retry).assertDoesNotExist()

        // Clicking badge fires reveal signal consumed by AgentRevealMoveEffect.
        onNodeWithTag(AgentMovingTestTags.ProfileStatusMoving).performClick()
        waitForIdle()
        assertEquals(1, revealed)

        // Viewer without private/migration detail sees non-clickable chip (no click action).
        showDetail = false
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.ProfileStatusMoving).assertDoesNotExist()
        onNodeWithTag(AgentReadinessTestTags.ProfileChip).assertIsDisplayed().assertHasNoClickAction()
        onNodeWithText("Moving 43%").assertIsDisplayed()

        // Paused wakes (keepsOwnOfflineWords) stays offline with Retry instead of Moving.
        showDetail = true
        currentIndicator =
            indicator(
                status = AgentStatus.Offline,
                moving = false,
                detailKind = AgentActivityDetailKindWakeCrashLoopBlocked,
            )
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.ProfileStatusMoving).assertDoesNotExist()
        onNodeWithText("Moving 43%").assertDoesNotExist()
        onNodeWithTag(AgentStatusRetryTestTags.Retry).assertIsDisplayed()
    }

    @Test
    fun profileBadgeYieldsToSummaryWorkingAndComputerOfflineWhenPresenceFactAbsent() = runRobolectricComposeUiTest {
        val noPresenceMovingIndicator =
            SharedServerMemberStatus(
                status = null,
                presence = Presence.Offline,
                statusLabel = "Moving",
                runtime = "codex",
                external = false,
                moving = true,
                agentMoving = true,
            ).toRaftAgentStatusIndicatorState()
        var currentSummary by mutableStateOf(
            AgentDetailSummary(
                id = "agent-1",
                name = "ruby",
                runtime = "codex",
                status = "active",
                activity = "working",
                moving = true,
            ),
        )
        var currentMember by mutableStateOf(agent)
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize()) {
                    MembersAgentProfileHeader(
                        member = currentMember,
                        summary = currentSummary,
                        canEdit = false,
                        agentStatusObservedState = noPresenceMovingIndicator,
                        agentStatusIndicatorState = noPresenceMovingIndicator,
                        onChangeAvatar = {},
                        showActivityDetail = true,
                        movingServerId = "srv-1",
                        migrationNotice = notice(received = 43L, total = 100L),
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.ProfileStatusMoving).assertDoesNotExist()
        onNodeWithText("Moving 43%").assertDoesNotExist()
        onNodeWithText("Working…").assertIsDisplayed()

        // Computer offline readiness on the agent profile beats Moving even when summary is idle.
        currentSummary = AgentDetailSummary(id = "agent-1", name = "ruby", runtime = "codex", status = "active", activity = "offline", moving = true)
        currentMember =
            agent.copy(
                agentReadiness =
                    AgentReadiness(
                        state = "blocked",
                        primary = AgentReadinessFact(code = "computer_offline"),
                    ),
            )
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.ProfileStatusMoving).assertDoesNotExist()
        onNodeWithText("Computer offline").assertIsDisplayed()
    }

    @Test
    fun profileBadgeYieldsToSummaryDeliveryHoldAndOfflineWakePauseWhenIndicatorMarkedMoving() = runRobolectricComposeUiTest {
        val noPresenceMovingIndicator =
            SharedServerMemberStatus(
                status = null,
                presence = Presence.Offline,
                statusLabel = "Moving",
                runtime = "codex",
                external = false,
                moving = true,
                agentMoving = true,
            ).toRaftAgentStatusIndicatorState()
        var currentIndicator by mutableStateOf(noPresenceMovingIndicator)
        var currentSummary by mutableStateOf(
            AgentDetailSummary(
                id = "agent-1",
                name = "ruby",
                runtime = "codex",
                status = "active",
                activity = "online",
                deliveryHold = AgentDeliveryHold(reason = AgentDeliveryHoldReason.ProviderLimit, since = 1_000L),
                moving = true,
            ),
        )
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize()) {
                    MembersAgentProfileHeader(
                        member = agent,
                        summary = currentSummary,
                        canEdit = false,
                        agentStatusObservedState = currentIndicator,
                        agentStatusIndicatorState = currentIndicator,
                        onChangeAvatar = {},
                        showActivityDetail = true,
                        onRetry = {},
                        movingServerId = "srv-1",
                        migrationNotice = notice(received = 43L, total = 100L),
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.ProfileStatusMoving).assertDoesNotExist()
        onNodeWithText("Moving", substring = true).assertDoesNotExist()
        onNodeWithText("Can't respond", substring = true).assertIsDisplayed()

        // Non-null Offline indicator with stale moving=true & label="Moving" yielding to summary wake pause.
        currentIndicator = indicator(status = AgentStatus.Offline, moving = true)
        currentSummary =
            AgentDetailSummary(
                id = "agent-1",
                name = "ruby",
                runtime = "codex",
                status = "stopped",
                activity = "offline",
                activityDetailKind = AgentActivityDetailKindWakeCrashLoopBlocked,
                moving = true,
            )
        waitForIdle()
        onNodeWithTag(AgentMovingTestTags.ProfileStatusMoving).assertDoesNotExist()
        onNodeWithText("Moving", substring = true).assertDoesNotExist()
        onNodeWithText("Offline").assertIsDisplayed()
        onNodeWithTag(AgentStatusRetryTestTags.Retry).assertIsDisplayed()
    }
}
