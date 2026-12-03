package build.raft.app

import build.raft.app.data.HomeChannelRow
import build.raft.app.data.RaftAgentLounge
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.agentLoungeSlug
import build.raft.app.data.isAgentLoungeSlug
import build.raft.app.data.loungeSlugAgent
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadId
import build.raft.app.thread.RaftForwardTargetVisualKind
import build.raft.app.thread.threadActionCardFormCandidates
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for Agent Lounge selection in Tasks filter, Create Task, and ActionCard ChannelPicker
 * (`#wg-mobile-sync:#434`, `botiverse/slock#18141`).
 */
class AgentLoungePickersParityTest {
    private val serverId = "srv-1"

    private fun agent(id: String, name: String, handle: String = name.lowercase()): MemberProfile =
        MemberProfile(
            id = MemberId(id),
            displayName = name,
            handle = "@$handle",
            kind = MemberKind.Agent,
        )

    private fun task(
        id: String,
        channelId: String,
        channelName: String?,
        channelType: String = "channel",
    ): TaskSummary =
        TaskSummary(
            id = TaskId(id),
            title = "Task $id",
            status = TaskStatus.Todo,
            taskNumber = 1,
            updatedAtLabel = "2026-12-03T12:00:00Z",
            channelId = ChannelId(channelId),
            channelName = channelName,
            channelType = channelType,
        )

    private fun testLoungeTitle(agentName: String?): String =
        agentName?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it's Lounge" } ?: "Lounge"

    private fun testLoungeTwin(title: String, idPrefix: String): String = "$title ($idPrefix)"

    @Test
    fun loungeSlugGenerationAndReverseLookupMatchesWebContract() {
        assertEquals("_lounge-kate-1234", agentLoungeSlug("Kate", "1234-5678-90ab"))
        assertEquals("_lounge-agent-abcd", agentLoungeSlug("!!!", "abcd-0000"))
        assertTrue(isAgentLoungeSlug("_lounge-kate-1234"))
        assertTrue(isAgentLoungeSlug("  _LOUNGE-kate-1234 "))
        assertFalse(isAgentLoungeSlug("general"))
        assertFalse(isAgentLoungeSlug(null))

        val kate = agent("1234-5678-90ab", "Kate Renamed", handle = "kate")
        val exact = loungeSlugAgent("_lounge-kate-1234", listOf(kate))
        assertEquals("1234-5678-90ab", exact?.agentId)
        assertEquals("kate", exact?.slugName)

        // Renamed agent still resolves uniquely via id prefix fallback.
        val renamed = agent("1234-5678-90ab", "Katherine", handle = "katherine")
        val byId = loungeSlugAgent("_lounge-kate-1234", listOf(renamed))
        assertEquals("1234-5678-90ab", byId?.agentId)
        assertEquals("kate", byId?.slugName)

        // Deleted/missing agent keeps slugName so label is never a bare "Lounge".
        val missing = loungeSlugAgent("_lounge-gone-f111", emptyList())
        assertNull(missing?.agentId)
        assertEquals("gone", missing?.slugName)
        assertNull(loungeSlugAgent("general", listOf(kate)))
    }

    @Test
    fun tasksFilterAddsLoungesGroupDisambiguatesTwinsAndNeverLeaksRawSlugs() {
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
                        "lounge-held" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "lounge-held",
                                aliases = setOf("lounge-held"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "channel",
                                title = "_lounge-alpha-aaaa",
                                loungeAgentId = "aaaa-0001",
                            ),
                    ),
            )
        val alpha = agent("aaaa-0001", "Alpha")
        val kate = agent("1234-5678", "Kate")
        val heldAlpha =
            RaftAgentLounge(
                channelId = ChannelId("lounge-held"),
                agentId = "aaaa-0001",
                agentName = "Alpha",
                channelName = "_lounge-alpha-aaaa",
            )
        val tasks =
            sequenceOf(
                task("t1", "lounge-kate", "_lounge-kate-1234"),
                task("t2", "f111-channel", "_lounge-gone-9991"),
                task("t3", "f222-channel", "_lounge-gone-9992"),
            )

        // Flag off: Lounges are omitted and raw `_lounge-...` slugs must NOT leak into Channels.
        val disabled =
            tasksQueryChannelFilterOptions(
                directory = directory,
                serverId = serverId,
                members = listOf(alpha, kate),
                dmPeerNamesByChannelId = emptyMap(),
                tasks = tasks,
                channelsGroupLabel = "Channels",
                dmsGroupLabel = "Direct messages",
                selectedChannelIds = setOf("lounge-held"),
                loungesEnabled = false,
                knownLounges = listOf(heldAlpha),
                loungesGroupLabel = "Lounges",
                formatLoungeTitle = ::testLoungeTitle,
                formatLoungeTwin = ::testLoungeTwin,
            )
        assertEquals(listOf("ch-general"), disabled.map { it.id })

        // Flag on: Channels first, then Lounges (held selected + unheld from tasks + twin disambiguation).
        val enabled =
            tasksQueryChannelFilterOptions(
                directory = directory,
                serverId = serverId,
                members = listOf(alpha, kate),
                dmPeerNamesByChannelId = emptyMap(),
                tasks = tasks,
                channelsGroupLabel = "Channels",
                dmsGroupLabel = "Direct messages",
                selectedChannelIds = setOf("lounge-held"),
                loungesEnabled = true,
                knownLounges = listOf(heldAlpha),
                loungesGroupLabel = "Lounges",
                formatLoungeTitle = ::testLoungeTitle,
                formatLoungeTwin = ::testLoungeTwin,
            )
        assertEquals(
            listOf("ch-general", "lounge-held", "f111-channel", "f222-channel", "lounge-kate"),
            enabled.map { it.id },
        )
        val loungeOptions = enabled.filter { it.isLounge }
        assertEquals(
            listOf("Alpha's Lounge", "gone's Lounge (f111)", "gone's Lounge (f222)", "Kate's Lounge"),
            loungeOptions.map { it.label },
        )
        assertEquals(listOf("aaaa-0001", null, null, "1234-5678"), loungeOptions.map { it.loungeAgentId })
        assertTrue(loungeOptions.all { it.group == "Lounges" })

        val combobox = tasksChannelComboboxOptions(enabled)
        val kateCombo = combobox.first { it.value == "lounge-kate" }
        assertEquals("Kate's Lounge", kateCombo.label)
        assertEquals("Kate's Lounge", kateCombo.triggerLabel)
        assertEquals("Lounges", kateCombo.group)
    }

    @Test
    fun createTaskPickerAppendsWritableHeldLoungesAfterRegularChannels() {
        val directory =
            SharedConversationDirectoryState(
                projectionsByCanonicalId =
                    mapOf(
                        "ch-zeta" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "ch-zeta",
                                aliases = setOf("ch-zeta"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "channel",
                                title = "zeta",
                                joined = true,
                            ),
                        "ch-alpha" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "ch-alpha",
                                aliases = setOf("ch-alpha"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "private",
                                title = "alpha",
                                joined = true,
                            ),
                        // Also present in directory without canPost=false / archived=true: must not
                        // resurrect known read-only or archived Lounges from knownLounges.
                        "l-readonly" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "l-readonly",
                                aliases = setOf("l-readonly"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "channel",
                                title = "_lounge-readonly-0001",
                                joined = true,
                                loungeAgentId = "a-ro",
                            ),
                        "l-archived" to
                            SharedConversationDirectoryProjection(
                                serverId = serverId,
                                canonicalChannelId = "l-archived",
                                aliases = setOf("l-archived"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = "channel",
                                channelKind = "channel",
                                title = "_lounge-archived-0002",
                                joined = true,
                                loungeAgentId = "a-arch",
                            ),
                    ),
            )
        val members = listOf(agent("a-kate", "Kate Live"))
        val lounges =
            listOf(
                RaftAgentLounge(ChannelId("l-kate"), "a-kate", agentName = "Kate Old", canPost = true, archived = false),
                RaftAgentLounge(ChannelId("l-readonly"), "a-ro", agentName = "ReadOnly", canPost = false, archived = false),
                RaftAgentLounge(ChannelId("l-archived"), "a-arch", agentName = "Archived", canPost = true, archived = true),
                RaftAgentLounge(ChannelId("l-beta"), "a-beta", agentName = "Beta", canPost = null, archived = false),
            )

        val off =
            writableTaskCreateChannels(
                directory = directory,
                serverId = serverId,
                loungesEnabled = false,
                knownLounges = lounges,
                members = members,
                formatLoungeTitle = ::testLoungeTitle,
            )
        assertEquals(listOf("#alpha", "#zeta"), off.map { it.label })

        val on =
            writableTaskCreateChannels(
                directory = directory,
                serverId = serverId,
                loungesEnabled = true,
                knownLounges = lounges,
                members = members,
                formatLoungeTitle = ::testLoungeTitle,
            )
        assertEquals(listOf("#alpha", "#zeta", "Beta's Lounge", "Kate Live's Lounge"), on.map { it.label })
        assertEquals(
            listOf(ChannelId("ch-alpha"), ChannelId("ch-zeta"), ChannelId("l-beta"), ChannelId("l-kate")),
            on.map { it.id },
        )
    }

    @Test
    fun actionCardChannelPickerIncludesHeldLoungesWithJoinedVsVisiblePostabilityRules() {
        val channels =
            listOf(
                HomeChannelRow(
                    threadId = ThreadId("ch-1"),
                    channelId = ChannelId("ch-1"),
                    name = "general",
                    joined = true,
                ),
                HomeChannelRow(
                    threadId = ThreadId("ch-2"),
                    channelId = ChannelId("ch-2"),
                    name = "unjoined",
                    joined = false,
                ),
                HomeChannelRow(
                    threadId = ThreadId("ch-arch"),
                    channelId = ChannelId("ch-arch"),
                    name = "old-room",
                    joined = true,
                    archived = true,
                ),
                HomeChannelRow(
                    threadId = ThreadId("l-open"),
                    channelId = ChannelId("l-open"),
                    name = "_lounge-openagent-0001",
                    joined = true,
                    loungeAgentId = "a-open",
                ),
            )
        val lounges =
            listOf(
                RaftAgentLounge(ChannelId("l-open"), "a-open", agentName = "OpenAgent", canPost = true, archived = false),
                RaftAgentLounge(ChannelId("l-ro"), "a-ro", agentName = "ReadOnlyAgent", canPost = false, archived = false),
                RaftAgentLounge(ChannelId("l-arch"), "a-arch", agentName = "ArchAgent", canPost = true, archived = true),
            )
        val off =
            threadActionCardFormCandidates(
                serverMembers = emptyList(),
                channelMembers = emptyList(),
                channels = channels,
                loungesEnabled = false,
                knownLounges = lounges,
                serverId = serverId,
                formatLoungeTitle = ::testLoungeTitle,
            )
        assertEquals(listOf("ch-1"), off.joinedChannels.map { it.payload })
        assertEquals(listOf("ch-1", "ch-2"), off.visibleChannels.map { it.payload })

        val on =
            threadActionCardFormCandidates(
                serverMembers = listOf(agent("a-open", "OpenAgent Live")),
                channelMembers = emptyList(),
                channels = channels,
                loungesEnabled = true,
                knownLounges = lounges,
                serverId = serverId,
                formatLoungeTitle = ::testLoungeTitle,
            )
        assertEquals(listOf("ch-1", "l-open"), on.joinedChannels.map { it.payload })
        assertEquals(listOf("ch-1", "ch-2", "l-open", "l-ro"), on.visibleChannels.map { it.payload })
        val openItem = on.joinedChannels.last()
        assertEquals("OpenAgent Live's Lounge", openItem.title)
        assertEquals(RaftForwardTargetVisualKind.AgentLounge, openItem.visualKind)
        assertNull(openItem.agentSide)
    }
}
