package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ResolvedActor
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.model.AgentStatus
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ThreadMessageSourceTaskItem
import build.raft.app.thread.ThreadMessageSourceTaskList
import build.raft.app.thread.ThreadTaskDetailDialog
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Web parity (`slock#19382` / `#triage:#900`): a done or closed task whose assignee is a deleted
 * agent (from this server's agent directory or from another server via `POST /api/actors/resolve`
 * on a joint channel) displays localized "Deleted agent" beside a greyed avatar, with no presence
 * light and no profile button, across task rows, the conversation bar, the Assignee property, and
 * legacy/chip surfaces.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class TaskAssigneeDeletedAgentUiTest {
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

    private fun deletedDirectoryResolver(
        deletedIds: Set<String> = emptySet(),
        jointActors: Map<String, ResolvedActor> = emptyMap(),
        jointSurface: Boolean = false,
    ): RaftMemberAvatarResolver =
        RaftMemberAvatarResolver(
            currentAvatar = { null },
            avatarFlow = { flowOf(null) },
            currentJointActorRead = { kind, id -> jointActors[id]?.takeIf { it.kind == kind } },
            jointActorRead = { kind, id -> flowOf(jointActors[id]?.takeIf { it.kind == kind }) },
            jointSurface = jointSurface,
            currentIsDeletedAgent = { id -> id != null && id in deletedIds },
            isDeletedAgentFlowRead = { id -> flowOf(id != null && id in deletedIds) },
        )

    private fun spyOnlineStatusResolver(requestedIds: MutableList<String?>): RaftAgentStatusResolver = { memberId ->
        requestedIds += memberId
        flowOf(
            RaftAgentStatusIndicatorState(
                status = AgentStatus.Online,
                color = Color(0xFF22C55E),
                label = "Online",
                external = false,
            ),
        )
    }

    private fun agentTask(
        id: String = "task-1",
        taskNumber: Int = 7,
        agentId: String = "agent-gone",
        oldName: String = "retired-bot",
        channelType: String = "channel",
        status: TaskStatus = TaskStatus.Done,
    ): TaskSummary =
        TaskSummary(
            id = TaskId(id),
            title = "Ship release notes",
            status = status,
            taskNumber = taskNumber,
            channelId = ChannelId("channel-1"),
            channelName = "general",
            channelType = channelType,
            assignee =
                MemberProfile(
                    id = MemberId(agentId),
                    displayName = oldName,
                    handle = oldName,
                    kind = MemberKind.Agent,
                ),
            updatedAtLabel = "2026-12-17T08:00:00.000Z",
        )

    @Test
    fun compactTaskRowShowsDeletedAgentWithoutPresenceDotForLocalAndJointDeletedAgents() =
        runRobolectricComposeUiTest {
            val statusRequests = mutableListOf<String?>()
            val remoteDeletedActor =
                ResolvedActor(
                    id = "remote-gone",
                    kind = MemberKind.Agent,
                    name = "partner-bot",
                    displayName = "Partner Bot",
                    avatarUrl = null,
                    gravatarHash = null,
                    homeServerId = "server-partner",
                    deletedAt = "2026-12-17T08:30:00.000Z",
                )
            val resolver =
                deletedDirectoryResolver(
                    deletedIds = setOf("agent-gone"),
                    jointActors = mapOf("remote-gone" to remoteDeletedActor),
                )

            setContent {
                Host {
                    Column {
                        SharedTasksCompactRow(
                            task = agentTask(id = "task-local", taskNumber = 7, agentId = "agent-gone", oldName = "retired-bot"),
                            variant = SharedTasksCompactRowVariant.Page,
                            narrow = false,
                            firstInGroup = true,
                            lastInGroup = false,
                            onClick = {},
                            memberAvatarResolver = resolver,
                            agentStatusResolver = spyOnlineStatusResolver(statusRequests),
                        )
                        SharedTasksCompactRow(
                            task =
                                agentTask(
                                    id = "task-joint",
                                    taskNumber = 8,
                                    agentId = "remote-gone",
                                    oldName = "partner-bot",
                                    channelType = "joint",
                                ),
                            variant = SharedTasksCompactRowVariant.Plain,
                            narrow = false,
                            firstInGroup = false,
                            lastInGroup = true,
                            onClick = {},
                            memberAvatarResolver = resolver,
                            agentStatusResolver = spyOnlineStatusResolver(statusRequests),
                        )
                    }
                }
            }
            waitForIdle()

            onAllNodesWithText("Deleted agent", useUnmergedTree = true).assertCountEquals(2)
            onNodeWithText("retired-bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("partner-bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("Partner Bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
            assertEquals(emptyList(), statusRequests, "Deleted agent rows must not read/show presence status lights")
        }

    @Test
    fun messageSourceTaskListShowsDeletedAgentAndSkipsPresenceLight() =
        runRobolectricComposeUiTest {
            val statusRequests = mutableListOf<String?>()
            val resolver = deletedDirectoryResolver(deletedIds = setOf("agent-gone"))
            val item =
                ThreadMessageSourceTaskItem(
                    taskId = "task-9",
                    taskNumber = 9,
                    title = "Verify migration",
                    status = TaskStatus.Closed,
                    replyCount = 2,
                    assigneeId = "agent-gone",
                    assigneeKind = MemberKind.Agent,
                    assigneeName = "retired-bot",
                    assigneeIsViewer = false,
                )

            setContent {
                Host {
                    ThreadMessageSourceTaskList(
                        tasks = listOf(item),
                        memberAvatarResolver = resolver,
                        agentStatusResolver = spyOnlineStatusResolver(statusRequests),
                        onOpenTask = {},
                    )
                }
            }
            waitForIdle()

            onNodeWithText("Deleted agent", useUnmergedTree = true).assertExists()
            onNodeWithText("retired-bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
            assertEquals(emptyList(), statusRequests, "Deleted agent source task row must not show presence light")
        }

    @Test
    fun taskHeadAssigneeDisablesProfileTapAndPresenceDotForDeletedAgentWhileKeepingLiveAgentInteractive() =
        runRobolectricComposeUiTest {
            val statusRequests = mutableListOf<String?>()
            val openedProfiles = mutableListOf<String>()
            var assigneePickerOpened = 0
            val resolver = deletedDirectoryResolver(deletedIds = setOf("agent-gone"))
            // Closed tasks keep deleted-agent assignees and keep assigneeEditable = true so the user can reassign.
            val deletedTask =
                agentTask(
                    id = "task-11",
                    taskNumber = 11,
                    agentId = "agent-gone",
                    oldName = "retired-bot",
                    status = TaskStatus.Closed,
                )
            val deletedModel =
                deletedTask.taskConversationHeadModel(
                    state = TaskConversationHeaderState(ChannelId("conv-11")),
                    details = TaskConversationDetailsState(),
                    statusUpdating = false,
                    members = emptyList(),
                    timeContext = null,
                    editable = true,
                    serverId = "server-1",
                )

            setContent {
                Host {
                    TaskHeadContent(
                        model = deletedModel,
                        onOpenAssignee = { assigneePickerOpened += 1 },
                        onOpenAssigneeProfile = { person -> openedProfiles += person.id },
                        agentStatusResolver = spyOnlineStatusResolver(statusRequests),
                        memberAvatarResolver = resolver,
                    )
                }
            }
            waitForIdle()

            onNodeWithText("Deleted agent", useUnmergedTree = true).assertExists()
            onNodeWithText("retired-bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Open retired-bot profile", substring = true, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Open Deleted agent profile", substring = true, useUnmergedTree = true).assertDoesNotExist()
            assertEquals(emptyList(), statusRequests, "Deleted agent Assignee property must not render presence light")

            // Tapping the avatar must NOT open a stale profile; tapping the Assignee trigger still opens the picker.
            onNodeWithTag(TaskHeadAssigneeAvatarTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(emptyList(), openedProfiles)

            onNodeWithTag(TaskHeadAssigneeTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(1, assigneePickerOpened)
        }

    @Test
    fun taskHeadAssigneeKeepsProfileTapAndPresenceDotForLiveAgent() =
        runRobolectricComposeUiTest {
            val statusRequests = mutableListOf<String?>()
            val openedProfiles = mutableListOf<String>()
            val resolver = deletedDirectoryResolver(deletedIds = emptySet())
            val liveTask = agentTask(id = "task-12", taskNumber = 12, agentId = "agent-live", oldName = "Live Bot")
            val liveModel =
                liveTask.taskConversationHeadModel(
                    state = TaskConversationHeaderState(ChannelId("conv-12")),
                    details = TaskConversationDetailsState(),
                    statusUpdating = false,
                    members = emptyList(),
                    timeContext = null,
                    editable = true,
                    serverId = "server-1",
                )

            setContent {
                Host {
                    TaskHeadContent(
                        model = liveModel,
                        onOpenAssigneeProfile = { person -> openedProfiles += person.id },
                        agentStatusResolver = spyOnlineStatusResolver(statusRequests),
                        memberAvatarResolver = resolver,
                    )
                }
            }
            waitForIdle()

            onNodeWithText("Live Bot", useUnmergedTree = true).assertExists()
            onNodeWithTag(TaskHeadAssigneeAvatarTestTag, useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf("agent-live"), openedProfiles)
            assertTrue(statusRequests.contains("agent-live"), "Live agent Assignee property keeps its presence light")
        }

    @Test
    fun collapsedTaskConversationBarUsesDeletedAgentContentDescription() =
        runRobolectricComposeUiTest {
            val resolver = deletedDirectoryResolver(deletedIds = setOf("agent-gone"))
            val chrome =
                TaskConversationHeaderChrome(
                    ref = "#general:#21",
                    taskNumber = 21,
                    status = TaskStatus.Done,
                    assigneeName = "retired-bot",
                    assigneeKind = MemberKind.Agent,
                    assigneeId = "agent-gone",
                    avatarServerId = "server-1",
                    summarized = true,
                    followed = true,
                    onToggleHeadFloat = {},
                    onViewInChannel = {},
                    onToggleFollow = {},
                )

            setContent {
                Host {
                    TaskConversationBarTitle(
                        chrome = chrome,
                        memberAvatarResolver = resolver,
                    )
                }
            }
            waitForIdle()

            onNodeWithContentDescription("Deleted agent", useUnmergedTree = true).assertExists()
            onNodeWithContentDescription("retired-bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun legacyTaskPanelShowsLocalizedDeletedAgentWithoutAtPrefix() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val resolver = deletedDirectoryResolver(deletedIds = setOf("agent-gone"))
            val task = agentTask(id = "task-legacy", taskNumber = 30, agentId = "agent-gone", oldName = "retired-bot")

            setContent {
                Host {
                    TaskLegacyPanelBody(
                        task = task,
                        serverId = "server-1",
                        memberAvatarResolver = resolver,
                    )
                }
            }
            waitForIdle()

            onNodeWithText("已删除的 Agent", useUnmergedTree = true).assertExists()
            onNodeWithText("@retired-bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("retired-bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun threadTaskDetailDialogShowsLocalizedDeletedAgentWithoutAtPrefix() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            val resolver = deletedDirectoryResolver(deletedIds = setOf("agent-gone"))
            val task = agentTask(id = "task-chip", taskNumber = 31, agentId = "agent-gone", oldName = "retired-bot")

            setContent {
                Host {
                    ThreadTaskDetailDialog(
                        task = task,
                        assigneeOptions = emptyList(),
                        serverId = "server-1",
                        memberAvatarResolver = resolver,
                        onDismiss = {},
                        onStatusSelect = {},
                        onAssigneeSelect = {},
                    )
                }
            }
            waitForIdle()

            onNodeWithText("已删除的 Agent", useUnmergedTree = true).assertExists()
            onNodeWithText("@retired-bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("retired-bot", substring = true, useUnmergedTree = true).assertDoesNotExist()
        }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
        val activity = remember { RaftPageActivity(pager) }
        CompositionLocalProvider(LocalActivity provides activity) {
            RaftDesignSystemTheme { content() }
        }
    }
}
