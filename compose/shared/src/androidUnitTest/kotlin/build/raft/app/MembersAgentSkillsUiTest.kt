package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentSkillGroup
import build.raft.app.data.AgentSkillPathGroup
import build.raft.app.data.AgentSkillSummary
import build.raft.app.data.AgentSkillsSnapshot
import build.raft.app.data.AgentSkillsState
import build.raft.app.members.MEMBERS_AGENT_SKILLS_ERROR_TAG
import build.raft.app.members.MEMBERS_AGENT_SKILLS_NO_COMPUTER_TAG
import build.raft.app.members.MEMBERS_AGENT_SKILLS_RETRY_TAG
import build.raft.app.members.MEMBERS_AGENT_SKILLS_STALE_TAG
import build.raft.app.members.MembersAgentSkillsSection
import build.raft.app.model.MemberId
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h1200dp")
class MembersAgentSkillsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val agentId = MemberId("agent-skills-1")

    @Test
    fun rendersBuiltinGlobalWorkspaceGroupsHidesBlankPathAndEmptyGroups() = runRobolectricComposeUiTest {
        val detail =
            AgentDetailSnapshot(
                agentId = agentId,
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
                skills =
                    AgentSkillsSnapshot(
                        agentId = agentId,
                        state = AgentSkillsState.Ok,
                        groups =
                            listOf(
                                AgentSkillGroup(
                                    title = "Builtin",
                                    count = 1,
                                    paths =
                                        listOf(
                                            AgentSkillPathGroup(
                                                path = "",
                                                count = 1,
                                                skills = listOf(AgentSkillSummary(name = "Simplify", detail = "Code cleanup", command = "simplify")),
                                            )
                                        ),
                                ),
                                AgentSkillGroup(
                                    title = "Global",
                                    count = 0,
                                    paths = emptyList(),
                                ),
                                AgentSkillGroup(
                                    title = "Workspace",
                                    count = 1,
                                    paths =
                                        listOf(
                                            AgentSkillPathGroup(
                                                path = ".agents/skills",
                                                count = 1,
                                                skills = listOf(AgentSkillSummary(name = "Deploy", detail = "Ship app", command = "deploy")),
                                            )
                                        ),
                                ),
                            ),
                    ),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                MembersAgentSkillsSection(detail = detail)
            }
        }
        waitForIdle()
        onNodeWithText("Built-in").assertIsDisplayed()
        onNodeWithText("Simplify").assertIsDisplayed()
        onNodeWithText("Workspace").assertIsDisplayed()
        onNodeWithText(".agents/skills").assertIsDisplayed()
        onNodeWithText("Deploy").assertIsDisplayed()
        onNodeWithText("Global").assertDoesNotExist()
        onNodeWithText("unknown").assertDoesNotExist()
    }

    @Test
    fun rendersLoadFailedUnavailableAndRetryingStatesWithRetryAction() = runRobolectricComposeUiTest {
        var retryClicks = 0
        var skillsState by mutableStateOf(AgentSkillsState.LoadFailed)
        var retrying by mutableStateOf(false)
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                MembersAgentSkillsSection(
                    detail =
                        AgentDetailSnapshot(
                            agentId = agentId,
                            directMessages = emptyList(),
                            reminders = emptyList(),
                            activity = emptyList(),
                            skills = AgentSkillsSnapshot(agentId = agentId, state = skillsState),
                        ),
                    skillsRetrying = retrying,
                    onRetrySkills = { retryClicks += 1 },
                )
            }
        }
        waitForIdle()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_ERROR_TAG).assertIsDisplayed()
        onNodeWithText("Failed to load skills").assertIsDisplayed()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_RETRY_TAG).performClick()
        assertEquals(1, retryClicks)

        skillsState = AgentSkillsState.Unavailable
        waitForIdle()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_ERROR_TAG).assertIsDisplayed()
        onNodeWithText("Could not load skills from this Computer in time. Try again later.").assertIsDisplayed()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_RETRY_TAG).performClick()
        assertEquals(2, retryClicks)

        retrying = true
        waitForIdle()
        onNodeWithText("Loading skills\u2026").assertIsDisplayed()
    }

    @Test
    fun rendersStaleBannerWithRetryAboveCachedSkills() = runRobolectricComposeUiTest {
        var retryClicks = 0
        val staleDetail =
            AgentDetailSnapshot(
                agentId = agentId,
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
                skills =
                    AgentSkillsSnapshot(
                        agentId = agentId,
                        state = AgentSkillsState.Stale,
                        groups =
                            listOf(
                                AgentSkillGroup(
                                    title = "Builtin",
                                    count = 1,
                                    paths =
                                        listOf(
                                            AgentSkillPathGroup(
                                                path = "",
                                                count = 1,
                                                skills = listOf(AgentSkillSummary(name = "CachedSkill")),
                                            )
                                        ),
                                )
                            ),
                    ),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                MembersAgentSkillsSection(
                    detail = staleDetail,
                    onRetrySkills = { retryClicks += 1 },
                )
            }
        }
        waitForIdle()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_STALE_TAG).assertIsDisplayed()
        onNodeWithText("CachedSkill").assertIsDisplayed()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_RETRY_TAG).performClick()
        assertEquals(1, retryClicks)
    }

    @Test
    fun rendersNoComputerNoteForExternalAndUnboundAgentsWithoutRetry() = runRobolectricComposeUiTest {
        var external by mutableStateOf(true)
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                MembersAgentSkillsSection(
                    detail =
                        AgentDetailSnapshot(
                            agentId = agentId,
                            summary =
                                AgentDetailSummary(
                                    id = agentId.value,
                                    name = "atlas",
                                    isExternal = external,
                                    machineId = null,
                                ),
                            directMessages = emptyList(),
                            reminders = emptyList(),
                            activity = emptyList(),
                            skills = AgentSkillsSnapshot(agentId = agentId, state = AgentSkillsState.LoadFailed),
                        ),
                    onRetrySkills = {},
                )
            }
        }
        waitForIdle()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_NO_COMPUTER_TAG).assertIsDisplayed()
        onNodeWithText("This agent doesn't run on a Raft Computer, so Raft can't list its skills. They're managed where it runs.").assertIsDisplayed()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_ERROR_TAG).assertDoesNotExist()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_RETRY_TAG).assertDoesNotExist()

        external = false
        waitForIdle()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_NO_COMPUTER_TAG).assertIsDisplayed()
        onNodeWithText("No Raft Computer assigned. Move this agent to a Computer to see its skills.").assertIsDisplayed()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_ERROR_TAG).assertDoesNotExist()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_RETRY_TAG).assertDoesNotExist()
    }

    @Test
    fun rendersComputerOfflineErrorWithRetry() = runRobolectricComposeUiTest {
        var retryClicks = 0
        setContent {
            RaftTheme(appearance = RaftAppearance.Light) {
                MembersAgentSkillsSection(
                    detail =
                        AgentDetailSnapshot(
                            agentId = agentId,
                            summary =
                                AgentDetailSummary(
                                    id = agentId.value,
                                    name = "atlas",
                                    isExternal = false,
                                    machineId = "machine-1",
                                ),
                            directMessages = emptyList(),
                            reminders = emptyList(),
                            activity = emptyList(),
                            skills = AgentSkillsSnapshot(agentId = agentId, state = AgentSkillsState.ComputerOffline),
                        ),
                    onRetrySkills = { retryClicks += 1 },
                )
            }
        }
        waitForIdle()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_ERROR_TAG).assertIsDisplayed()
        onNodeWithText("The agent's Computer is offline, so its skills can't be read right now.").assertIsDisplayed()
        onNodeWithTag(MEMBERS_AGENT_SKILLS_RETRY_TAG).performClick()
        assertEquals(1, retryClicks)
    }
}
