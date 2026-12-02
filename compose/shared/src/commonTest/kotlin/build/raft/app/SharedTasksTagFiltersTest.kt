package build.raft.app

import build.raft.app.data.TasksUnassignedAssigneeFilterId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.designsystem.components.raftComboboxFilter
import kotlin.test.Test
import kotlin.test.assertEquals

class SharedTasksTagFiltersTest {
    private val artea =
        MemberProfile(
            id = MemberId("user-1"),
            displayName = "Artea",
            handle = "artea",
            kind = MemberKind.Human,
            presence = Presence.Active,
        )
    private val kirby =
        MemberProfile(
            id = MemberId("agent-2"),
            displayName = "Kirby",
            handle = "kbot",
            kind = MemberKind.Agent,
            presence = Presence.Active,
        )
    private val systemBot =
        MemberProfile(
            id = MemberId("sys-1"),
            displayName = "System",
            handle = "system",
            kind = MemberKind.System,
            presence = Presence.Offline,
        )

    @Test
    fun creatorOptionsLeadWithMeShortcutDropViewerDuplicateAndMatchNameOrHandle() {
        val options =
            tasksIdentityComboboxOptions(
                members = listOf(kirby, artea, systemBot),
                viewerUserId = "user-1",
                selfLabel = "Created by me",
                queryOnly = true,
            )

        assertEquals(listOf("user:user-1", "agent:agent-2"), options.map { it.value })
        assertEquals(listOf("Created by me", "Kirby"), options.map { it.label })
        assertEquals(listOf(null, ""), options.map { it.group })

        // Viewer's own name and @handle match the "Created by me" shortcut row.
        assertEquals(listOf("user:user-1"), raftComboboxFilter(options, "Artea").map { it.value })
        assertEquals(listOf("user:user-1"), raftComboboxFilter(options, "@artea").map { it.value })
        assertEquals(listOf("user:user-1"), raftComboboxFilter(options, "Created").map { it.value })

        // Other members match display name, handle, and @handle.
        assertEquals(listOf("agent:agent-2"), raftComboboxFilter(options, "@kbot").map { it.value })
        assertEquals(listOf("agent:agent-2"), raftComboboxFilter(options, "kbot").map { it.value })
        assertEquals(listOf("agent:agent-2"), raftComboboxFilter(options, "kir").map { it.value })
    }

    @Test
    fun assigneeOptionsLeadWithMeAndUnassignedThenPeopleAlphabetically() {
        val lagoon =
            MemberProfile(
                id = MemberId("agent-3"),
                displayName = "Lagoon",
                handle = "lagoon",
                kind = MemberKind.Agent,
                presence = Presence.Active,
            )
        val options =
            tasksIdentityComboboxOptions(
                members = listOf(lagoon, artea, kirby),
                viewerUserId = "user-1",
                selfLabel = "Assigned to me",
                unassignedLabel = "Unassigned",
                queryOnly = true,
            )

        assertEquals(
            listOf("user:user-1", TasksUnassignedAssigneeFilterId, "agent:agent-2", "agent:agent-3"),
            options.map { it.value },
        )
        assertEquals(
            listOf("Assigned to me", "Unassigned", "Kirby", "Lagoon"),
            options.map { it.label },
        )
        assertEquals(listOf(null, null, "", ""), options.map { it.group })
    }

    @Test
    fun channelOptionsPrefixChannelTagsAndMatchDmDisplayName() {
        val options =
            tasksChannelComboboxOptions(
                options =
                    listOf(
                        RaftFilterOption(id = "ch-design", label = "design", icon = RaftLucideIconName.Hash, group = "Channels"),
                        RaftFilterOption(id = "dm-martin", label = "@martin", icon = RaftLucideIconName.CircleUserRound, group = "Direct messages"),
                    ),
                dmDisplayNamesByChannelId = mapOf("dm-martin" to "Martin K"),
            )

        assertEquals("#design", options[0].triggerLabel)
        assertEquals("design", options[0].label)
        assertEquals(listOf("ch-design"), raftComboboxFilter(options, "#design").map { it.value })
        assertEquals(listOf("ch-design"), raftComboboxFilter(options, "design").map { it.value })

        assertEquals("@martin", options[1].label)
        assertEquals(listOf("dm-martin"), raftComboboxFilter(options, "Martin K").map { it.value })
        assertEquals(listOf("dm-martin"), raftComboboxFilter(options, "@martin").map { it.value })
    }

    @Test
    fun applyMultiSelectionDispatchesClearOrDiffToggles() {
        val toggles = mutableListOf<String>()
        var clears = 0

        tasksApplyMultiSelection(setOf("a", "b"), emptyList(), toggles::add) { clears++ }
        assertEquals(1, clears)
        assertEquals(emptyList(), toggles)

        tasksApplyMultiSelection(setOf("a", "b"), listOf("b", "c"), toggles::add) { clears++ }
        assertEquals(1, clears)
        assertEquals(listOf("a", "c"), toggles)
    }
}
