package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.members.MembersAgentProfileActionsSection
import build.raft.app.members.MembersAgentProfileInset
import build.raft.app.members.MembersAgentRuntimeErrorBanner
import build.raft.app.model.AgentStatus
import build.raft.app.model.AvatarReference
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * JVM screenshots of an agent profile with a failed turn (#proj-mobile:#565), at phone width in
 * English and Chinese: the runtime error notice under the header (web AgentRuntimeErrorNotice: the
 * error, then its Copy info button and View logs link on the right of the first line) and the
 * actions card at the end of the profile (web AgentActionRows). Verify / record as
 * [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentProfileErrorNoticeActionsScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h520dp-xxhdpi")
    fun english() = capture("agent.profile.error-notice-actions")

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h520dp-xxhdpi")
    fun chinese() = capture("agent.profile.error-notice-actions.zh")

    private fun capture(name: String) {
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
                    MembersAgentRuntimeErrorBanner(
                        errorText = agentRuntimeErrorDisplayText(AgentRuntimeErrorDisplay.Raw(ErrorDetail)),
                        canViewPrivate = true,
                        showViewLogs = true,
                        onViewLogs = {},
                        onCopyInfo = {},
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MembersAgentProfileActionsSection(
                        member = Agent,
                        detail = null,
                        resolvedStatus = raftAgentStatusIndicatorState(AgentStatus.Error, AgentStatus.Error.presence, external = false),
                        canManage = true,
                        lifecycleInFlight = null,
                        diagnosticActionState = null,
                        onRunLifecycleAction = {},
                        onOpenRestartReset = {},
                        onCopyDiagnostics = {},
                        onReportIssue = {},
                        reportIssueOffered = true,
                        modifier = Modifier.padding(horizontal = MembersAgentProfileInset),
                    )
                }
            }
        }
    }
}

private const val ErrorDetail = "Claude Code turn failed: You've hit your weekly limit · resets 7am (UTC)"

private val Agent =
    MemberProfile(
        id = MemberId("agent-oscar"),
        displayName = "Oscar",
        handle = "@Oscar",
        kind = MemberKind.Agent,
        avatar = AvatarReference.Pixel("robot"),
        avatarLabel = "O",
        presence = Presence.Active,
        agentStatus = AgentStatus.Error,
    )
