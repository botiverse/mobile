package build.raft.app

import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.dmPeerLabel
import build.raft.app.data.taskConversationDisplayTitle
import build.raft.app.data.tasksSourceLabel
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Unit tests for DM tasks on the Tasks page (`#proj-mobile:#493`, `botiverse/slock#17709` + `#17714`):
 * - DM task labels render `@peer` on board cards & narrow rows and `dm:@peer:#N` on wide list rows,
 *   preferring the viewer's local DM list peer name over the internal DM `channelName` and falling
 *   back to `@<channelName>` when absent.
 * - "Channels & DMs" filter lists channels first (`#`) then the viewer's own DMs (`@peer`),
 *   choosing `Bot` vs `CircleUserRound` icons by peer kind and falling back to loaded DM tasks.
 * - Tapping a DM task still opens its own task conversation directly (`TaskOpenTarget.Conversation`).
 */
class TasksDmPeerLabelTest {
    private val serverId = "srv-1"

    private fun dmTask(
        channelId: String = "dm-1",
        channelName: String? = "internal-creator-name",
        number: Int = 7,
        conversationChannelId: String? = "task-conv-7",
    ): TaskSummary =
        TaskSummary(
            id = TaskId("task-$number"),
            title = "Follow up on DM task",
            status = TaskStatus.Todo,
            taskNumber = number,
            updatedAtLabel = "2026-12-01T12:00:00Z",
            channelId = ChannelId(channelId),
            channelName = channelName,
            channelType = "dm",
            conversationChannelId = conversationChannelId?.let(::ChannelId),
        )

    @Test
    fun dmTaskLabelsUseResolvedPeerAndFallbackToChannelName() {
        val task = dmTask()
        assertEquals("@Martin", dmPeerLabel("Martin"))
        assertEquals("@Martin", dmPeerLabel("@Martin"))
        assertEquals("@Martin", task.tasksSourceLabel(dmPeerName = "Martin"))
        assertEquals("@internal-creator-name", task.tasksSourceLabel(dmPeerName = null))
        assertEquals("@internal-creator-name", task.tasksSourceLabel(dmPeerName = "   "))
        assertEquals("dm:@Martin:#7", task.tasksCompactLeadingRef(showChannel = true, narrow = false, dmPeerName = "Martin"))
        assertEquals("dm:@internal-creator-name:#7", task.tasksCompactLeadingRef(showChannel = true, narrow = false, dmPeerName = "   "))
        assertEquals("#7", task.tasksCompactLeadingRef(showChannel = false, narrow = false, dmPeerName = "Martin"))
        assertEquals("#7", task.tasksCompactLeadingRef(showChannel = true, narrow = true, dmPeerName = "Martin"))
        assertEquals("@Martin", task.tasksCompactChannelTag(showChannel = true, narrow = true, dmPeerName = "Martin"))
        assertEquals(null, task.tasksCompactChannelTag(showChannel = false, narrow = true, dmPeerName = "Martin"))
        assertEquals(null, task.tasksCompactChannelTag(showChannel = true, narrow = false, dmPeerName = "Martin"))
        assertEquals("dm:@internal-creator-name:#7 Follow up on DM task", taskConversationDisplayTitle(parent = null, task = task))
        assertEquals(TaskOpenTarget.Conversation(ChannelId("task-conv-7")), task.taskOpenTarget())
        val chrome =
            task.taskConversationHeaderChrome(
                state = task.taskPendingHeaderState(),
                summarized = false,
                headFloatOpen = false,
                onToggleHeadFloat = {},
                onViewInChannel = {},
                onToggleFollow = {},
                dmPeerName = "Martin",
            )
        assertEquals("dm:@Martin:#7", chrome.ref)
        val blankPeerChrome =
            task.taskConversationHeaderChrome(
                state = task.taskPendingHeaderState(),
                summarized = false,
                headFloatOpen = false,
                onToggleHeadFloat = {},
                onViewInChannel = {},
                onToggleFollow = {},
                dmPeerName = "   ",
            )
        assertEquals("dm:@internal-creator-name:#7", blankPeerChrome.ref)
    }

    @Test
    fun channelTaskLabelsKeepHashPrefix() {
        val task =
            TaskSummary(
                id = TaskId("task-12"),
                title = "Fix layout",
                status = TaskStatus.InProgress,
                taskNumber = 12,
                updatedAtLabel = "2026-12-01T12:00:00Z",
                channelId = ChannelId("ch-eng"),
                channelName = "engineering",
                channelType = "channel",
                conversationChannelId = ChannelId("task-conv-12"),
            )
        assertEquals("#engineering", task.tasksSourceLabel(dmPeerName = "ignored"))
        assertEquals("#engineering:#12", task.tasksCompactLeadingRef(showChannel = true, narrow = false, dmPeerName = "ignored"))
        assertEquals("#engineering", task.tasksCompactChannelTag(showChannel = true, narrow = true, dmPeerName = "ignored"))
    }

    @Test
    fun directoryResolvesPeerHandlesAndBuildsChannelsThenDmsFilterOptions() {
        val directory =
            SharedConversationDirectoryState(
                projectionsByCanonicalId =
                    mapOf(
                        "ch-general" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "ch-general",
                                aliases = setOf("ch-general"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "channel",
                                title = "general",
                            ),
                        "ch-design" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "ch-design",
                                aliases = setOf("ch-design"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "private",
                                title = "design",
                            ),
                        "ch-lounge" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "ch-lounge",
                                aliases = setOf("ch-lounge"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "channel",
                                title = "reef-lounge",
                                loungeAgentId = "agent-reef",
                            ),
                        "ch-archived" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "ch-archived",
                                aliases = setOf("ch-archived"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "channel",
                                title = "old-channel",
                                archived = true,
                            ),
                        "ch-other-server" to
                            SharedConversationDirectoryProjection(
                                serverId = "srv-other",
                                canonicalChannelId = "ch-other-server",
                                aliases = setOf("ch-other-server"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "channel",
                                title = "other-general",
                            ),
                        "dm-other-server" to
                            SharedConversationDirectoryProjection(
                                serverId = "srv-other",
                                canonicalChannelId = "dm-other-server",
                                aliases = setOf("dm-other-server"),
                                conversationKind = ConversationKind.DirectMessage,
                                surfaceKind = "dm",
                                channelKind = "dm",
                                title = "OtherPeer",
                            ),
                        "dm-id-title" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "dm-id-title",
                                aliases = setOf("dm-id-title"),
                                conversationKind = ConversationKind.DirectMessage,
                                surfaceKind = "dm",
                                channelKind = "dm",
                                title = "dm-id-title",
                            ),
                        "dm-human" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "dm-human",
                                aliases = setOf("dm-human"),
                                conversationKind = ConversationKind.DirectMessage,
                                surfaceKind = "dm",
                                channelKind = "dm",
                                title = "Martin Display",
                                peerIdentity = MemberDetailIdentity(MemberId("user-martin"), MemberKind.Human, ServerId(serverId)),
                            ),
                        "dm-agent" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "dm-agent",
                                aliases = setOf("dm-agent"),
                                conversationKind = ConversationKind.DirectMessage,
                                surfaceKind = "dm",
                                channelKind = "dm",
                                title = "Reef",
                                peerIdentity = MemberDetailIdentity(MemberId("agent-reef"), MemberKind.Agent, ServerId(serverId)),
                            ),
                    ),
            )
        val members =
            listOf(
                MemberProfile(
                    id = MemberId("user-martin"),
                    displayName = "Martin Display",
                    handle = "martin",
                    kind = MemberKind.Human,
                ),
                MemberProfile(
                    id = MemberId("agent-reef"),
                    displayName = "Reef",
                    handle = "Reef",
                    kind = MemberKind.Agent,
                ),
            )

        val peerNames = tasksDmPeerNamesByChannelId(directory, serverId, members)
        assertEquals(mapOf(ChannelId("dm-human") to "martin", ChannelId("dm-agent") to "Reef"), peerNames)
        // Without members, falls back to projection.title and still ignores title == canonicalChannelId and other servers.
        assertEquals(
            mapOf(ChannelId("dm-human") to "Martin Display", ChannelId("dm-agent") to "Reef"),
            tasksDmPeerNamesByChannelId(directory, serverId, emptyList()),
        )
        assertEquals(
            "martin",
            resolveTaskDmPeerName(dmTask(channelId = "dm-human"), serverId, directory, members),
        )
        assertEquals(
            null,
            resolveTaskDmPeerName(dmTask(channelId = "dm-other-server"), serverId, directory, members),
        )

        val unloadedDmTask = dmTask(channelId = "dm-unloaded", channelName = "scout", number = 9)
        val blankNameDmTask = dmTask(channelId = "dm-blank", channelName = "   ", number = 10)
        val options =
            tasksQueryChannelFilterOptions(
                directory = directory,
                serverId = serverId,
                members = members,
                dmPeerNamesByChannelId = peerNames,
                tasks = sequenceOf(unloadedDmTask, blankNameDmTask),
                channelsGroupLabel = "Channels",
                dmsGroupLabel = "Direct messages",
            )
        // Channels first alphabetically under "Channels" (excluding lounge, archived, and other servers),
        // then DMs alphabetically by peer under "Direct messages" (slock#17823).
        assertEquals(
            listOf(
                RaftFilterOption(id = "ch-design", label = "design", icon = RaftLucideIconName.Hash, group = "Channels"),
                RaftFilterOption(id = "ch-general", label = "general", icon = RaftLucideIconName.Hash, group = "Channels"),
                RaftFilterOption(id = "dm-blank", label = "@dm-blank", icon = RaftLucideIconName.CircleUserRound, group = "Direct messages"),
                RaftFilterOption(id = "dm-human", label = "@martin", icon = RaftLucideIconName.CircleUserRound, group = "Direct messages"),
                RaftFilterOption(id = "dm-agent", label = "@Reef", icon = RaftLucideIconName.Bot, group = "Direct messages"),
                RaftFilterOption(id = "dm-unloaded", label = "@scout", icon = RaftLucideIconName.CircleUserRound, group = "Direct messages"),
            ),
            options,
        )
    }
}
