package build.raft.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AgentCardOrigin
import build.raft.app.data.AgentCardOriginLoginState
import build.raft.app.data.AppLocale
import build.raft.app.data.ExternalAgentLoginCancelOutcome
import build.raft.app.data.ExternalAgentLoginCancelRefusal
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentCardOriginRow
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.StringDesc
import build.raft.designsystem.components.RaftDescriptionList
import build.raft.designsystem.components.RaftDescriptionListDirection
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MembersAgentCardOriginUiTest {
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

    private val roster =
        mapOf(
            "agent-scout" to MemberProfile(MemberId("agent-scout"), "Scout", "scout", MemberKind.Agent),
            "user-ada" to MemberProfile(MemberId("user-ada"), "Ada Lovelace", "ada", MemberKind.Human),
        )

    private val waiting =
        AgentCardOrigin(
            proposedByAgentId = "agent-scout",
            runByAgentId = "agent-scout",
            confirmedByUserId = "user-ada",
            loginState = AgentCardOriginLoginState.Waiting,
            loginClaimExpiresAt = "2026-12-11T08:00:00.000Z",
            canCancelLogin = true,
        )

    private val timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = 20_797, nowEpochMillis = 1_796_900_000_000L)

    private fun androidx.compose.ui.test.ComposeUiTest.row(
        origin: AgentCardOrigin?,
        cancel: (suspend (MemberId) -> ExternalAgentLoginCancelOutcome)?,
    ) = setContent {
        RaftTheme(appearance = RaftAppearance.Light) {
            RaftDescriptionList(Modifier.fillMaxWidth(), RaftDescriptionListDirection.Horizontal) {
                MembersAgentCardOriginRow(
                    agentId = MemberId("agent-new"),
                    agentName = "deploy-bot",
                    origin = origin,
                    memberById = { roster[it] },
                    cancelLogin = cancel,
                    timeContext = timeContext,
                )
            }
        }
    }

    @Test
    fun noOriginShowsNothing() = runRobolectricComposeUiTest {
        row(null) { ExternalAgentLoginCancelOutcome.Cancelled(false) }
        waitForIdle()
        onNodeWithTag("agent-card-origin").assertDoesNotExist()
    }

    @Test
    fun aWaitingLoginAsksThenCancelsByTheAgentAndSaysCancelled() = runRobolectricComposeUiTest {
        val cancelled = mutableListOf<MemberId>()
        row(waiting) { id ->
            cancelled += id
            ExternalAgentLoginCancelOutcome.Cancelled(alreadyCancelled = false)
        }
        waitForIdle()
        onNodeWithText("Origin").assertExists()
        onNodeWithText("Confirmed by Ada Lovelace, proposed by @scout, run by @scout").assertExists()
        onNodeWithText("Login waiting for @scout to claim it, until", substring = true).assertExists()
        onNodeWithTag("agent-card-origin-cancel-login").performClick()
        waitForIdle()
        // It asks first: nothing is sent until Cancel login is confirmed.
        onNodeWithText("Cancel this login?").assertExists()
        assertEquals(emptyList(), cancelled)
        onNodeWithTag("external-agent-cancel-login-confirm").performClick()
        waitForIdle()
        assertEquals(listOf(MemberId("agent-new")), cancelled)
        onNodeWithText("Login cancelled: sign it in from this page if it’s still needed").assertExists()
        onNodeWithTag("agent-card-origin-cancel-login").assertDoesNotExist()
    }

    @Test
    fun aRefusalIsSaidInTheDialogAndTheLoginStaysWaiting() = runRobolectricComposeUiTest {
        row(waiting) { ExternalAgentLoginCancelOutcome.Refused(ExternalAgentLoginCancelRefusal.Claimed, null, null) }
        waitForIdle()
        onNodeWithTag("agent-card-origin-cancel-login").performClick()
        waitForIdle()
        onNodeWithTag("external-agent-cancel-login-confirm").performClick()
        waitForIdle()
        onNodeWithTag("external-agent-cancel-login-error").assertExists()
        onNodeWithText("Keep waiting").performClick()
        waitForIdle()
        onNodeWithTag("agent-card-origin-cancel-login").assertExists()
        onNodeWithText("Login waiting for @scout to claim it, until", substring = true).assertExists()
    }

    @Test
    fun noCancelWhenTheServerSaysThisViewerMayNot() = runRobolectricComposeUiTest {
        row(waiting.copy(canCancelLogin = false)) { ExternalAgentLoginCancelOutcome.Cancelled(false) }
        waitForIdle()
        onNodeWithText("Login waiting for @scout to claim it, until", substring = true).assertExists()
        onNodeWithTag("agent-card-origin-cancel-login").assertDoesNotExist()
    }

    @Test
    fun aPersonSignedAgentHasNoLoginLineAndAClaimedOneNoCancel() = runRobolectricComposeUiTest {
        row(
            AgentCardOrigin(proposedByAgentId = "agent-gone", confirmedByUserId = "user-ada", loginState = AgentCardOriginLoginState.Waiting, canCancelLogin = true),
        ) { ExternalAgentLoginCancelOutcome.Cancelled(false) }
        waitForIdle()
        onNodeWithText("Confirmed by Ada Lovelace, proposed by a removed agent, signed in by a person").assertExists()
        onNodeWithTag("agent-card-origin-login").assertDoesNotExist()
        onNodeWithTag("agent-card-origin-cancel-login").assertDoesNotExist()
    }

    @Test
    fun aClaimedLoginSaysSoWithoutCancel() = runRobolectricComposeUiTest {
        row(waiting.copy(loginState = AgentCardOriginLoginState.Claimed, canCancelLogin = false)) { ExternalAgentLoginCancelOutcome.Cancelled(false) }
        waitForIdle()
        onNodeWithText("@scout claimed its login").assertExists()
        onNodeWithTag("agent-card-origin-cancel-login").assertDoesNotExist()
    }
}
