package build.raft.app.members

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentCardOrigin
import build.raft.app.data.AgentCardOriginLoginState
import build.raft.app.data.ExternalAgentLoginCancelOutcome
import build.raft.app.model.MemberId
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.raftLocalizedMediumDateTime
import build.raft.app.resources.*
import build.raft.app.thread.ThreadCancelExternalAgentLoginDialogContent
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDescriptionListScope
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import org.jetbrains.compose.resources.stringResource

/** What the Origin row needs from the page: the roster lookup for the names, and the cancel call (null: none). */
internal class MembersAgentCardOriginInputs(
    val memberById: (String) -> MemberProfile? = { null },
    val cancelLogin: (suspend (MemberId) -> ExternalAgentLoginCancelOutcome)? = null,
)

/**
 * Where the login handed to the agent that runs the external agent stands (web `ExternalAgentCardOriginRow`):
 * only when a proposer-run agent got it (`runByAgentId`); a person's own sign-in has no handoff. Cancelled here
 * is said at once ([cancelledHere]), before the next read of the agent says so too.
 */
internal fun membersAgentCardOriginLoginState(
    origin: AgentCardOrigin,
    cancelledHere: Boolean,
): AgentCardOriginLoginState? =
    if (cancelledHere) AgentCardOriginLoginState.Cancelled else origin.runByAgentId?.let { origin.loginState }

/** Cancel login is offered while the login waits and the server says this viewer may (`canCancelLogin`). */
internal fun membersAgentCardOriginCanCancel(loginState: AgentCardOriginLoginState?, origin: AgentCardOrigin): Boolean =
    loginState == AgentCardOriginLoginState.Waiting && origin.canCancelLogin

/**
 * The agent page's Origin row for an agent made from an `agent:create_external` card: "Confirmed by A,
 * proposed by @X, run by @X" (or "signed in by a person"), the login's state, and Cancel login (asks first,
 * then `POST /agents/:id/external-agent-login/cancel`) while it waits. Nothing for any other agent.
 */
@Composable
internal fun RaftDescriptionListScope.MembersAgentCardOriginRow(
    agentId: MemberId,
    agentName: String,
    origin: AgentCardOrigin?,
    memberById: (String) -> MemberProfile?,
    cancelLogin: (suspend (MemberId) -> ExternalAgentLoginCancelOutcome)?,
    timeContext: RaftTimeContext,
) {
    if (origin == null) return
    var cancelledHere by remember(agentId.value) { mutableStateOf(false) }
    var asking by remember(agentId.value) { mutableStateOf(false) }
    val someone = stringResource(Res.string.member_origin_someone)
    val removedAgent = stringResource(Res.string.member_origin_removed_agent)
    fun agentLabel(id: String?): String =
        when {
            id == null -> someone
            else -> memberById(id)?.let { "@${it.detailHandle.removePrefix("@")}" } ?: removedAgent
        }
    val confirmer = origin.confirmedByUserId?.let { memberById(it)?.displayName?.takeIf { name -> name.isNotBlank() } } ?: someone
    val proposer = agentLabel(origin.proposedByAgentId)
    val runner = agentLabel(origin.runByAgentId)
    val loginState = membersAgentCardOriginLoginState(origin, cancelledHere)
    val deadline = origin.loginClaimExpiresAt?.let { raftLocalizedMediumDateTime(it, timeContext) }
    val summary =
        if (origin.runByAgentId != null) {
            stringResource(Res.string.member_origin_run_by_agent, confirmer, proposer, runner)
        } else {
            stringResource(Res.string.member_origin_run_by_person, confirmer, proposer)
        }
    val loginLine =
        when (loginState) {
            AgentCardOriginLoginState.Waiting ->
                if (deadline != null) {
                    stringResource(Res.string.member_origin_login_waiting, runner, deadline)
                } else {
                    stringResource(Res.string.member_origin_login_waiting_no_deadline, runner)
                }
            AgentCardOriginLoginState.Claimed -> stringResource(Res.string.member_origin_login_claimed, runner)
            AgentCardOriginLoginState.Cancelled -> stringResource(Res.string.member_origin_login_cancelled)
            AgentCardOriginLoginState.Expired -> stringResource(Res.string.member_origin_login_expired, runner)
            null -> null
        }
    val canCancel = cancelLogin != null && membersAgentCardOriginCanCancel(loginState, origin)
    MembersAgentInfoField(label = stringResource(Res.string.member_origin_label)) {
        Column(
            modifier = Modifier.testTag("agent-card-origin"),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            RaftText(text = summary, style = membersInfoValueStyle(), color = RaftTheme.colors.foreground)
            if (loginLine != null) {
                RaftText(
                    text = loginLine,
                    style = membersInfoValueStyle(),
                    color = RaftTheme.colors.foreground,
                    modifier = Modifier.testTag("agent-card-origin-login"),
                )
            }
            if (canCancel) {
                RaftButton(
                    text = stringResource(Res.string.external_agent_from_card_cancel_login),
                    onClick = { asking = true },
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    modifier = Modifier.testTag("agent-card-origin-cancel-login"),
                )
            }
        }
    }
    if (asking && cancelLogin != null) {
        ThreadCancelExternalAgentLoginDialogContent(
            proposerName = runner,
            agentName = agentName,
            cancel = {
                cancelLogin(agentId).also { outcome ->
                    if (outcome is ExternalAgentLoginCancelOutcome.Cancelled) cancelledHere = true
                }
            },
            onDismiss = { asking = false },
        )
    }
}
