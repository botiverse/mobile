package build.raft.app

import build.raft.app.data.ActivityObjectRow
import build.raft.app.data.AgentChannelSummary
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxItemKind
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersState
import build.raft.app.members.membersAgentChannelRowIcon
import build.raft.app.members.membersAgentChannelRowTitleNow
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * #triage:#789 step 1: agent lounges never render their internal `_lounge-...` slug or a `#` prefix
 * in the agent profile's Channels list or in Activity object rows.
 */
class MembersAgentAndActivityLoungeTitleTest {
    @AfterTest
    fun tearDown() {
        RaftAgentLounges.clear()
    }

    @Test
    fun agentProfileChannelListFormatsOwnAndOtherAgentLoungesWithoutInternalSlug() {
        val serverId = "server-a"
        val ivy =
            MemberProfile(
                id = MemberId("agent-ivy"),
                displayName = "Ivy",
                handle = "ivy",
                kind = MemberKind.Agent,
                serverId = ServerId(serverId),
            )
        val nova =
            MemberProfile(
                id = MemberId("agent-nova"),
                displayName = "Nova",
                handle = "nova",
                kind = MemberKind.Agent,
                serverId = ServerId(serverId),
            )
        val membersState =
            SharedServerMembersState(
                entriesByServerId =
                    mapOf(
                        serverId to
                            SharedServerMembersEntry(
                                serverId = serverId,
                                members = listOf(ivy, nova),
                            )
                    )
            )
        val detail =
            AgentDetailSnapshot(
                agentId = MemberId("agent-ivy"),
                summary = AgentDetailSummary(id = "agent-ivy", name = "ivy", displayName = "Ivy"),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
            )

        val ownLounge = AgentChannelSummary(id = "ch-ivy", name = "_lounge-ivy-21a0", loungeAgentId = "agent-ivy")
        val otherLounge = AgentChannelSummary(id = "ch-nova", name = "_lounge-nova-9b12", loungeAgentId = "agent-nova")
        val unknownLounge = AgentChannelSummary(id = "ch-unknown", name = "_lounge-ghost-0001", loungeAgentId = "agent-ghost")
        val regularChannel = AgentChannelSummary(id = "ch-general", name = "general", loungeAgentId = null)

        assertEquals(AgentLoungeIcon, membersAgentChannelRowIcon(ownLounge))
        assertEquals(agentLoungeTitleNow("Ivy"), membersAgentChannelRowTitleNow(ownLounge, detail, serverId, membersState))
        assertFalse(membersAgentChannelRowTitleNow(ownLounge, detail, serverId, membersState).contains("_lounge-"))

        assertEquals(AgentLoungeIcon, membersAgentChannelRowIcon(otherLounge))
        assertEquals(agentLoungeTitleNow("Nova"), membersAgentChannelRowTitleNow(otherLounge, detail, serverId, membersState))

        // Unknown agent falls back to bare Lounge, never the internal slug.
        assertEquals(agentLoungeTitleNow(null), membersAgentChannelRowTitleNow(unknownLounge, detail, serverId, membersState))
        assertFalse(membersAgentChannelRowTitleNow(unknownLounge, detail, serverId, membersState).contains("_lounge-"))

        // Regular channels stay unchanged.
        assertEquals("general", membersAgentChannelRowTitleNow(regularChannel, detail, serverId, membersState))
    }

    @Test
    fun agentProfileLoungeFallsBackToSummaryWhenMembersRosterIsEmpty() {
        val detail =
            AgentDetailSnapshot(
                agentId = MemberId("agent-ivy"),
                summary = AgentDetailSummary(id = "agent-ivy", name = "ivy", displayName = "Ivy"),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
            )
        val ownLounge = AgentChannelSummary(id = "ch-ivy", name = "_lounge-ivy-21a0", loungeAgentId = "agent-ivy")
        assertEquals(
            agentLoungeTitleNow("Ivy"),
            membersAgentChannelRowTitleNow(ownLounge, detail, "server-a", SharedServerMembersState()),
        )
    }

    @Test
    fun activityObjectRowFormatsLoungeHomeWithoutHashOrInternalSlug() {
        val loungeChannelId = "ch-lounge-ivy"
        val objectRow =
            ActivityObjectRow(
                title = "Design spec",
                homeKind = "channel",
                homeChannelId = loungeChannelId,
                homeLabel = "_lounge-ivy-21a0",
                actorType = "agent",
                actorId = "agent-ivy",
                actorName = "Ivy",
                eventKind = "artifact.published",
            )
        val item =
            InboxItem(
                threadId = ThreadId("obj-1"),
                channelId = ChannelId(loungeChannelId),
                channelName = "_lounge-ivy-21a0",
                kind = InboxItemKind.Object,
                activityObject = objectRow,
            )

        // 1. Known in Activity context loungesByChannelId -> "{Name}'s Lounge", no '#'.
        val context =
            ActivityConversationListContext(
                loungesByChannelId =
                    mapOf(
                        loungeChannelId to ActivityConversationLounge(agentId = "agent-ivy", agentName = "Ivy")
                    )
            )
        val modelFromContext = item.activityConversationRowModel(context, InboxFilter.All)
        assertEquals(agentLoungeTitleNow("Ivy"), modelFromContext.objectLine?.home)
        assertFalse(modelFromContext.objectLine?.home.orEmpty().startsWith("#"))

        // 2. Known via RaftAgentLounges (used by InboxItem.channelLabel too).
        RaftAgentLounges.rememberRow(
            serverId = "server-a",
            row =
                HomeChannelRow(
                    threadId = ThreadId(loungeChannelId),
                    channelId = ChannelId(loungeChannelId),
                    name = "_lounge-ivy-21a0",
                    loungeAgentId = "agent-ivy",
                ),
            agentName = "Ivy",
        )
        assertEquals(agentLoungeTitleNow("Ivy"), item.channelLabel())

        // 3. Unknown lounge with internal slug falls back to bare Lounge, never "#_lounge-ivy-21a0".
        RaftAgentLounges.clear()
        val unknownModel = item.activityConversationRowModel(ActivityConversationListContext.Empty, InboxFilter.All)
        assertEquals(agentLoungeTitleNow(null), unknownModel.objectLine?.home)
        assertEquals(agentLoungeTitleNow(null), item.channelLabel())

        // 4. Ordinary channel and DM object homes keep `#` and `@`.
        val channelRow = objectRow.copy(homeChannelId = "ch-general", homeLabel = "general")
        assertEquals("#general", channelRow.displayHomeText())
        val dmRow = objectRow.copy(homeKind = "dm", homeChannelId = "dm-1", homeLabel = "artin")
        assertEquals("@artin", dmRow.displayHomeText())
    }
}
