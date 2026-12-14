package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AppLocale
import build.raft.app.data.SharedServerMemberStatus
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentProfileHeader
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.resources.StringDesc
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
 * The agent page's status when the server refuses the agent's Raft credential and its Computer
 * could not get it a new one, on a real composition (AGENTS.md "Compose UI tests"), against web
 * agentRuntimeSignInNeeded.behavior.test.tsx (botiverse/slock #18895): "Raft credential invalid"
 * with the error light instead of Online, Retry for whoever may restart it.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class AgentRaftCredentialRefusedUiTest {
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

    private companion object {
        const val OldDaemonText =
            "Can't reach Raft: this agent's Raft credential was revoked, and this Computer could not get it a new one. Restart the agent."
        const val DetailText = "Raft credential invalid: this Computer couldn't get it a new one. Restart the agent."
        const val ShortText = "Raft credential invalid"
    }

    private val agent = MemberProfile(id = MemberId("agent-1"), displayName = "Ruby", handle = "ruby", kind = MemberKind.Agent)

    private val live: RaftAgentStatusIndicatorState =
        SharedServerMemberStatus(
            status = AgentStatus.Online,
            presence = AgentStatus.Online.presence,
            statusLabel = OldDaemonText,
            detailKind = "idle",
            runtime = "claude",
            external = false,
        ).toRaftAgentStatusIndicatorState()

    private fun summary(refused: Boolean) =
        AgentDetailSummary(
            id = "agent-1",
            name = "ruby",
            runtime = "claude",
            activity = "online",
            activityDetail = OldDaemonText,
            activityDetailKind = "idle",
            raftCredentialRefused = refused,
        )

    private fun ComposeUiTest.showHero(refused: Boolean, onRetry: (() -> Unit)?, showActivityDetail: Boolean) {
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize()) {
                    MembersAgentProfileHeader(
                        member = agent,
                        summary = summary(refused),
                        canEdit = false,
                        agentStatusObservedState = live,
                        agentStatusIndicatorState = live,
                        onChangeAvatar = {},
                        showActivityDetail = showActivityDetail,
                        onRetry = onRetry,
                    )
                }
            }
        }
    }

    @Test
    fun theTypedHoldShowsTheReasonAndRetryForWhoeverMayRestart() =
        runRobolectricComposeUiTest {
            var retries = 0
            showHero(refused = true, onRetry = { retries += 1 }, showActivityDetail = true)
            onNodeWithText(DetailText).assertExists()
            onAllNodesWithText("Online").assertCountEquals(0)
            onAllNodesWithTag(AgentStatusRetryTestTags.Retry).assertCountEquals(1)
            onNodeWithTag(AgentStatusRetryTestTags.Retry).performClick()
            waitForIdle()
            assertEquals(1, retries)
        }

    @Test
    fun aMemberWhoMayNotRestartSeesTheShortTitleWithoutRetry() =
        runRobolectricComposeUiTest {
            showHero(refused = true, onRetry = null, showActivityDetail = false)
            onNodeWithText(ShortText).assertExists()
            onAllNodesWithTag(AgentStatusRetryTestTags.Retry).assertCountEquals(0)
        }

    @Test
    fun anOlderDaemonWithoutTheTypedHoldKeepsThePlainStatus() =
        runRobolectricComposeUiTest {
            showHero(refused = false, onRetry = {}, showActivityDetail = false)
            onAllNodesWithText(ShortText, substring = true).assertCountEquals(0)
            onAllNodesWithTag(AgentStatusRetryTestTags.Retry).assertCountEquals(0)
        }

    @Test
    fun theTitleIsLocalized() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            showHero(refused = true, onRetry = null, showActivityDetail = false)
            onNodeWithText("Raft 凭据已失效").assertExists()
        }
}
