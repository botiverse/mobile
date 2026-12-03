package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.SharedServerMemberStatus
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MEMBERS_RUNTIME_REASONING_FALLBACK_HINT_TAG
import build.raft.app.members.MembersAgentRuntimeConfigResolution
import build.raft.app.members.MembersAgentRuntimeConfigRows
import build.raft.app.members.MembersListContent
import build.raft.app.members.MembersTab
import build.raft.app.members.RaftMembersPayload
import build.raft.app.members.RaftProfilePreviewCardContent
import build.raft.app.members.raftProfilePreviewCardModel
import build.raft.app.model.AgentReasoningSetting
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.RuntimeConfig
import build.raft.app.model.RuntimeModeConfig
import build.raft.app.model.RuntimeModelConfig
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Verifies live `appliedReasoningEffort` rendering across Agent profile (`MembersAgentRuntimeConfigRows`),
 * Profile preview card (`RaftProfilePreviewCardContent`), and Members list (`MembersListContent`)
 * (botiverse/slock #18001).
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class AgentAppliedReasoningEffortUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setEnglishLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                content()
            }
        }
    }

    private fun claudeConfig(reasoningEffort: String?) =
        MembersAgentRuntimeConfigResolution.Content(
            RuntimeConfig(
                runtime = "claude",
                provider = null,
                model = RuntimeModelConfig.Preset("claude-opus-4-6"),
                mode = RuntimeModeConfig.Default,
                reasoningEffort = reasoningEffort,
                envVars = null,
            )
        )

    @Test
    fun agentProfileShowsLoweredAppliedEffortWithMutedFallbackHint() =
        runRobolectricComposeUiTest {
            setContent {
                Host {
                    MembersAgentRuntimeConfigRows(
                        resolution = claudeConfig("high"),
                        runtimeModelsCatalog = null,
                        machineId = null,
                        serverId = "srv-effort",
                        liveActivityStatus = AgentStatus.Online,
                        liveAppliedReasoningEffort = "medium",
                    )
                }
            }
            waitForIdle()

            onNodeWithText("Medium").assertIsDisplayed()
            onNodeWithTag(MEMBERS_RUNTIME_REASONING_FALLBACK_HINT_TAG, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Configured as High; lowered for this session").assertIsDisplayed()
        }

    @Test
    fun agentProfileOmitsFallbackHintWhenEffortMatchesUpwardOfflineOrDefaultConfigured() =
        runRobolectricComposeUiTest {
            setContent {
                Host {
                    Column {
                        // Matching live effort: shows High, no fallback hint.
                        MembersAgentRuntimeConfigRows(
                            resolution = claudeConfig("high"),
                            runtimeModelsCatalog = null,
                            machineId = null,
                            serverId = "srv-effort",
                            liveActivityStatus = AgentStatus.Online,
                            liveAppliedReasoningEffort = "high",
                        )
                        // Upward mismatch: shows Extra high, no fallback hint.
                        MembersAgentRuntimeConfigRows(
                            resolution = claudeConfig("high"),
                            runtimeModelsCatalog = null,
                            machineId = null,
                            serverId = "srv-effort",
                            liveActivityStatus = AgentStatus.Working,
                            liveAppliedReasoningEffort = "xhigh",
                        )
                        // Offline with stale applied effort: shows configured High, no fallback hint.
                        MembersAgentRuntimeConfigRows(
                            resolution = claudeConfig("high"),
                            runtimeModelsCatalog = null,
                            machineId = null,
                            serverId = "srv-effort",
                            liveActivityStatus = AgentStatus.Offline,
                            liveAppliedReasoningEffort = "low",
                        )
                        // Default configured with live medium: shows Medium, no fallback hint.
                        MembersAgentRuntimeConfigRows(
                            resolution = claudeConfig(null),
                            runtimeModelsCatalog = null,
                            machineId = null,
                            serverId = "srv-effort",
                            liveActivityStatus = AgentStatus.Online,
                            liveAppliedReasoningEffort = "medium",
                        )
                    }
                }
            }
            waitForIdle()

            onNodeWithText("Extra high").assertIsDisplayed()
            onNodeWithText("Medium").assertIsDisplayed()
            onNodeWithTag(MEMBERS_RUNTIME_REASONING_FALLBACK_HINT_TAG, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun profilePreviewCardAndMembersListSurfaceLiveAppliedReasoningEffort() =
        runRobolectricComposeUiTest {
            val agentProfile =
                MemberProfile(
                    id = MemberId("agent-claude"),
                    displayName = "Claude",
                    handle = "claude",
                    kind = MemberKind.Agent,
                    roleDescription = "claude",
                    model = "claude-opus-4-6",
                    agentReasoning = AgentReasoningSetting("claude", "high"),
                    permissionBadges = listOf("claude", "computer:Studio Mac", "computer-id:m-1"),
                )
            val liveStatusFlow =
                MutableStateFlow<RaftAgentStatusIndicatorState?>(
                    SharedServerMemberStatus(
                        status = AgentStatus.Working,
                        presence = Presence.Active,
                        runtime = "claude",
                        external = false,
                        appliedReasoningEffort = "medium",
                    ).toRaftAgentStatusIndicatorState()
                )
            val offlineStatus =
                SharedServerMemberStatus(
                    status = AgentStatus.Offline,
                    presence = Presence.Offline,
                    runtime = "claude",
                    external = false,
                    appliedReasoningEffort = "medium",
                ).toRaftAgentStatusIndicatorState()
            val resolver: RaftAgentStatusResolver = { id ->
                if (id == "agent-claude") liveStatusFlow else flowOf(null)
            }

            setContent {
                Host {
                    Column {
                        RaftProfilePreviewCardContent(
                            raftProfilePreviewCardModel(
                                profile = agentProfile,
                                status = liveStatusFlow.value,
                            )
                        )
                        RaftProfilePreviewCardContent(
                            raftProfilePreviewCardModel(
                                profile = agentProfile.copy(id = MemberId("agent-offline"), displayName = "ClaudeOffline", handle = "claude_offline"),
                                status = offlineStatus,
                            )
                        )
                        MembersListContent(
                            payload =
                                RaftMembersPayload(
                                    instanceId = "members-applied-effort-ui-test",
                                    members = listOf(agentProfile),
                                ),
                            onAddHuman = {},
                            onOpenMember = {},
                            agentStatusResolver = resolver,
                            initialTab = MembersTab.Agents,
                        )
                    }
                }
            }
            waitForIdle()

            // Preview cards: live agent shows Medium, offline agent reverts to High.
            onNodeWithText("Medium").assertIsDisplayed()
            onNodeWithText("High").assertIsDisplayed()
            // Members list row shows live lowered effort.
            onNodeWithText("Reasoning: Medium", substring = true).assertIsDisplayed()

            // Going offline clears live applied effort on the Members list row back to configured High.
            liveStatusFlow.value = offlineStatus
            waitForIdle()
            onNodeWithText("Reasoning: High", substring = true).assertIsDisplayed()
        }
}
