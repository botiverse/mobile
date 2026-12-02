package build.raft.app

import build.raft.app.data.ForwardAgentConversationSide
import build.raft.app.data.ForwardLoungeCandidate
import build.raft.app.data.ForwardMessageTarget
import build.raft.app.data.ForwardMessageTargetKind
import build.raft.app.data.toForwardLoungeTarget
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.thread.RaftForwardDestinationFilter
import build.raft.app.thread.RaftForwardDestinationFilterLabel
import build.raft.app.thread.RaftForwardDestinationType
import build.raft.app.thread.RaftForwardPickerLoadState
import build.raft.app.thread.RaftForwardPickerSessionKey
import build.raft.app.thread.RaftForwardTargetPickerItem
import build.raft.app.thread.RaftForwardTargetPickerUiState
import build.raft.app.thread.RaftForwardTargetVisualKind
import build.raft.app.thread.filteredByDestination
import build.raft.app.thread.forwardDestinationFilterOptions
import build.raft.app.thread.forwardDestinationType
import build.raft.app.thread.forwardFilterNeedsNextPage
import build.raft.app.thread.label
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Forward picker destination filter (option A, 2026-12-02; web `forwardKinds.ts`, slock #17925). */
class RaftForwardDestinationFilterTest {
    private val serverId = ServerId("server-1")
    private val dm = RaftForwardDestinationType.DirectMessage
    private val channel = RaftForwardDestinationType.Channel
    private val threadOrTask = RaftForwardDestinationType.ThreadOrTask
    private val lounge = RaftForwardDestinationType.Lounge

    private fun target(
        kind: ForwardMessageTargetKind,
        id: String = kind.name,
        channelType: String? = null,
        channelKind: ConversationKind = ConversationKind.Channel,
        peerKind: String? = null,
        agentSide: ForwardAgentConversationSide? = null,
    ) = ForwardMessageTarget(
        serverId = serverId,
        kind = kind,
        id = id,
        title = id,
        channelId = ChannelId(id),
        channelKind = channelKind,
        channelType = channelType,
        memberId = MemberId("member-$id"),
        peerKind = peerKind,
        agentSide = agentSide,
    )

    private fun loungeTarget(agentId: String = "agent-1") =
        ForwardLoungeCandidate(
            channelId = ChannelId("lounge-$agentId"),
            agentId = agentId,
            agentName = "Tenny",
            listed = true,
        ).toForwardLoungeTarget(serverId)

    @Test
    fun everyTargetKindHasItsCategory() {
        val expected =
            mapOf(
                ForwardMessageTargetKind.RecentChannel to channel,
                ForwardMessageTargetKind.RecentDirectMessage to dm,
                ForwardMessageTargetKind.PublicChannelUnjoined to channel,
                ForwardMessageTargetKind.HumanDirectMessageCandidate to dm,
                ForwardMessageTargetKind.AgentDirectMessageCandidate to dm,
                ForwardMessageTargetKind.ConversationThread to threadOrTask,
                ForwardMessageTargetKind.ConversationTask to threadOrTask,
            )
        assertEquals(ForwardMessageTargetKind.entries.toSet(), expected.keys)
        expected.forEach { (kind, type) -> assertEquals(type, target(kind).forwardDestinationType(), kind.name) }
        // Private and joint channels are channels too.
        assertEquals(channel, target(ForwardMessageTargetKind.RecentChannel, channelType = "private").forwardDestinationType())
        assertEquals(channel, target(ForwardMessageTargetKind.RecentChannel, channelType = "joint", channelKind = ConversationKind.Joint).forwardDestinationType())
    }

    @Test
    fun everyVisualKindHasItsCategory() {
        val expected =
            mapOf(
                RaftForwardTargetVisualKind.DirectMessage to dm,
                RaftForwardTargetVisualKind.PublicChannel to channel,
                RaftForwardTargetVisualKind.PrivateChannel to channel,
                RaftForwardTargetVisualKind.JointChannel to channel,
                RaftForwardTargetVisualKind.Thread to threadOrTask,
                RaftForwardTargetVisualKind.Task to threadOrTask,
                RaftForwardTargetVisualKind.AgentLounge to lounge,
            )
        assertEquals(RaftForwardTargetVisualKind.entries.toSet(), expected.keys)
        expected.forEach { (kind, type) -> assertEquals(type, kind.forwardDestinationType(), kind.name) }
    }

    @Test
    fun loungeRowsAreLoungesEvenThoughTheyAreChannelsOnTheWire() {
        val row = loungeTarget()
        assertEquals(ForwardMessageTargetKind.RecentChannel, row.kind)
        assertEquals(lounge, row.forwardDestinationType())
    }

    @Test
    fun humanAndAgentDirectMessagesAreBothDirectMessages() {
        assertEquals(dm, target(ForwardMessageTargetKind.RecentDirectMessage, peerKind = "human").forwardDestinationType())
        assertEquals(dm, target(ForwardMessageTargetKind.RecentDirectMessage, peerKind = "agent").forwardDestinationType())
        // An agent's private DM while the Lounge is available (lock + "Private chat").
        assertEquals(
            dm,
            target(ForwardMessageTargetKind.RecentDirectMessage, peerKind = "agent", agentSide = ForwardAgentConversationSide.Private)
                .forwardDestinationType()
        )
        assertEquals(
            dm,
            target(ForwardMessageTargetKind.AgentDirectMessageCandidate, agentSide = ForwardAgentConversationSide.Private)
                .forwardDestinationType()
        )
        assertEquals(dm, target(ForwardMessageTargetKind.HumanDirectMessageCandidate).forwardDestinationType())
    }

    @Test
    fun loungeOptionOnlyWhileTheLoungeIsAvailable() {
        assertEquals(listOf(dm, channel, threadOrTask, lounge), forwardDestinationFilterOptions(loungeAvailable = true))
        assertEquals(listOf(dm, channel, threadOrTask), forwardDestinationFilterOptions(loungeAvailable = false))

        // A Lounge choice left over is not in force once the Lounge is not offered.
        val onlyLounge = RaftForwardDestinationFilter(setOf(lounge))
        assertTrue(onlyLounge.isActive(loungeAvailable = true))
        assertFalse(onlyLounge.isActive(loungeAvailable = false))
        assertEquals(RaftForwardDestinationFilterLabel.All, onlyLounge.label(loungeAvailable = false))
        assertTrue(onlyLounge.matches(channel, loungeAvailable = false))
    }

    @Test
    fun labelRule() {
        // None: the filter's name ("Destinations"); one: that type; more: how many ("Destinations 2").
        val none = RaftForwardDestinationFilter()
        assertEquals(RaftForwardDestinationFilterLabel.All, none.label(loungeAvailable = true))
        assertEquals(RaftForwardDestinationFilterLabel.One(channel), none.toggle(channel).label(loungeAvailable = true))
        assertEquals(RaftForwardDestinationFilterLabel.One(lounge), none.toggle(lounge).label(loungeAvailable = true))
        assertEquals(RaftForwardDestinationFilterLabel.Count(2), none.toggle(lounge).toggle(dm).label(loungeAvailable = true))
        assertEquals(
            RaftForwardDestinationFilterLabel.Count(3),
            none.toggle(dm).toggle(channel).toggle(threadOrTask).label(loungeAvailable = true)
        )
        assertEquals(
            RaftForwardDestinationFilterLabel.Count(4),
            RaftForwardDestinationFilter(RaftForwardDestinationType.entries.toSet()).label(loungeAvailable = true)
        )
        // A Lounge choice does not count once the Lounge is not offered.
        assertEquals(
            RaftForwardDestinationFilterLabel.One(dm),
            none.toggle(dm).toggle(lounge).label(loungeAvailable = false)
        )
        // Untick again: back to one name, then to the filter's name.
        assertEquals(
            RaftForwardDestinationFilterLabel.One(dm),
            none.toggle(dm).toggle(channel).toggle(channel).label(loungeAvailable = true)
        )
        assertEquals(RaftForwardDestinationFilterLabel.All, none.toggle(dm).cleared().label(loungeAvailable = true))
    }

    private fun item(id: String, kind: RaftForwardTargetVisualKind, agentSide: ForwardAgentConversationSide? = null) =
        RaftForwardTargetPickerItem(
            stableKey = id,
            title = id,
            subtitle = "",
            visualKind = kind,
            payload = id,
            agentSide = agentSide,
        )

    private val tennyDm = item("dm:tenny", RaftForwardTargetVisualKind.DirectMessage, ForwardAgentConversationSide.Private)
    private val tennyLounge = item("lounge:tenny", RaftForwardTargetVisualKind.AgentLounge, ForwardAgentConversationSide.Lounge)
    private val arteaDm = item("dm:artea", RaftForwardTargetVisualKind.DirectMessage)
    private val projChat = item("ch:proj-chat", RaftForwardTargetVisualKind.PublicChannel)
    private val secret = item("ch:secret", RaftForwardTargetVisualKind.PrivateChannel)
    private val thread = item("thread:copy", RaftForwardTargetVisualKind.Thread)
    private val task = item("task:7", RaftForwardTargetVisualKind.Task)

    private fun state(query: String = "", items: List<RaftForwardTargetPickerItem<String>>, selected: List<RaftForwardTargetPickerItem<String>> = emptyList()) =
        RaftForwardTargetPickerUiState(
            sessionKey = RaftForwardPickerSessionKey("thread-1", serverId.value, 1),
            query = query,
            items = items,
            conversationItems = listOf(thread, task),
            selectedItems = selected,
            loadState = RaftForwardPickerLoadState.Loaded,
        )

    @Test
    fun noTypeChosenShowsEveryRow() {
        val all = state(items = listOf(projChat, tennyDm, tennyLounge, arteaDm))
        assertSame(all, all.filteredByDestination(RaftForwardDestinationFilter(), loungeAvailable = true))
    }

    @Test
    fun filterKeepsOnlyTheChosenTypesInBothGroups() {
        val all = state(items = listOf(projChat, tennyDm, tennyLounge, arteaDm, secret))
        val dmsAndLounges = RaftForwardDestinationFilter(setOf(dm, lounge))
        val shown = all.filteredByDestination(dmsAndLounges, loungeAvailable = true)
        assertEquals(listOf(tennyDm, tennyLounge, arteaDm), shown.items)
        assertEquals(emptyList(), shown.conversationItems)

        val threads = all.filteredByDestination(RaftForwardDestinationFilter(setOf(threadOrTask)), loungeAvailable = true)
        assertEquals(emptyList(), threads.items)
        assertEquals(listOf(thread, task), threads.visibleConversationItems)

        val channels = all.filteredByDestination(RaftForwardDestinationFilter(setOf(channel)), loungeAvailable = true)
        assertEquals(listOf(projChat, secret), channels.items)
    }

    @Test
    fun searchFirstThenTheFilter() {
        // The search answered "tenny": the agent's DM and its Lounge, adjacent, DM first.
        val searched = state(query = "tenny", items = listOf(tennyDm, tennyLounge))
        val onlyLounges = searched.filteredByDestination(RaftForwardDestinationFilter(setOf(lounge)), loungeAvailable = true)
        assertEquals(listOf(tennyLounge), onlyLounges.items)
        assertEquals("tenny", onlyLounges.query)
        // Search mode has no "Threads & tasks" group, filtered or not.
        assertEquals(emptyList(), onlyLounges.visibleConversationItems)

        // Nothing of the chosen type among the search's rows: an empty list (the "No matches" state).
        val onlyChannels = searched.filteredByDestination(RaftForwardDestinationFilter(setOf(channel)), loungeAvailable = true)
        assertTrue(onlyChannels.items.isEmpty())
        assertFalse(searched.forwardFilterNeedsNextPage(onlyChannels))
    }

    @Test
    fun selectionSurvivesBeingFilteredOut() {
        val all = state(items = listOf(projChat, tennyDm, tennyLounge, arteaDm), selected = listOf(tennyLounge, projChat))
        val shown = all.filteredByDestination(RaftForwardDestinationFilter(setOf(dm)), loungeAvailable = true)
        assertEquals(listOf(tennyDm, arteaDm), shown.items)
        // Ticked rows the filter hides stay ticked and keep counting.
        assertEquals(listOf(tennyLounge, projChat), shown.selectedItems)
        assertEquals(setOf("lounge:tenny", "ch:proj-chat"), shown.selectedKeys)
        assertEquals(2, shown.selectedKeys.size)
        // And they are back when the filter is cleared.
        val cleared = all.filteredByDestination(RaftForwardDestinationFilter(setOf(dm)).cleared(), loungeAvailable = true)
        assertEquals(all.items, cleared.items)
    }

    @Test
    fun aFilterThatHidesTheWholePageAsksForTheNext() {
        val page = state(items = listOf(projChat, arteaDm)).copy(canLoadMore = true, conversationItems = emptyList())
        val shown = page.filteredByDestination(RaftForwardDestinationFilter(setOf(lounge)), loungeAvailable = true)
        assertTrue(page.forwardFilterNeedsNextPage(shown))
        assertFalse(page.copy(canLoadMore = false).forwardFilterNeedsNextPage(shown))
        assertFalse(page.copy(appending = true).forwardFilterNeedsNextPage(shown))
        assertFalse(page.copy(loadState = RaftForwardPickerLoadState.Loading).forwardFilterNeedsNextPage(shown))
    }
}
