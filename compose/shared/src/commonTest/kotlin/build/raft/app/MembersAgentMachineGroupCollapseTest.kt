package build.raft.app

import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.KeyValueMembersAgentMachineGroupCollapseStore
import build.raft.app.data.MembersAgentMachineGroupNoMachineKey
import build.raft.app.data.MembersAgentsGrouping
import build.raft.app.data.effectiveMembersAgentsGrouping
import build.raft.app.data.membersAgentsGroupingOptions
import build.raft.app.members.MembersAgentCreatorGroupNoCreatorKey
import build.raft.app.members.RaftMembersPayload
import build.raft.app.members.forMembersRoute
import build.raft.app.members.groupedAgentMembers
import build.raft.app.members.groupedAgentMembersByCreator
import build.raft.app.members.membersHiddenComputerGroupLabel
import build.raft.app.members.membersNoComputerGroupLabel
import build.raft.app.members.membersNoKnownCreatorGroupLabel
import build.raft.app.members.resolveAgentGroupCollapseToggle
import build.raft.app.members.resolveAgentGroupCollapsed
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.settings.buildHostMembersPayload
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Task #409: members-page agent machine groups collapse per computer row, and
 * the state is remembered on this machine under the same key family web uses
 * (`slock:sidebarCollapsed:<userId>:agent-machine-group:<machineKey>`).
 */
class MembersAgentMachineGroupCollapseTest {

    @Test
    fun theStandaloneMembersRouteShowsGuestsToOwnersAndAdminsOnly() {
        // web MembersPage `showGuests` (slock #13127); the route's payload fails closed.
        assertFalse(RaftMembersPayload().showGuests)
        fun payloadFor(role: String?) =
            RaftMembersPayload().forMembersRoute(
                members = emptyList(),
                agentPanelTabOrder = emptyList(),
                server = role?.let { build.raft.app.model.ServerSummary(build.raft.app.model.ServerId("server-1"), "Raft", role = it) },
            )
        assertTrue(payloadFor("owner").showGuests)
        assertTrue(payloadFor("admin").showGuests)
        assertFalse(payloadFor("member").showGuests)
        assertFalse(payloadFor("guest").showGuests)
        assertFalse(payloadFor(null).showGuests)
    }

    @Test
    fun hostMembersPayloadRespectsHideHumansFromMembersForViewer() {
        fun hostPayload(role: String, hideHumans: Boolean) =
            buildHostMembersPayload(
                server =
                    build.raft.app.model.ServerSummary(
                        id = build.raft.app.model.ServerId("server-1"),
                        name = "Raft",
                        role = role,
                        hideHumansFromMembers = hideHumans,
                    ),
                timeContext = null,
            )
        assertFalse(hostPayload(role = "member", hideHumans = true).showHumanDirectory)
        assertTrue(hostPayload(role = "member", hideHumans = false).showHumanDirectory)
        assertTrue(hostPayload(role = "owner", hideHumans = true).showHumanDirectory)
        assertTrue(hostPayload(role = "admin", hideHumans = true).showHumanDirectory)
    }

    @Test
    fun agentsAreUngroupedUntilTheReaderPicksAGroupingWhichIsKeptPerUser() {
        // slock #14068: No grouping is the default; a choice is kept (web localStorage
        // `raft_members_agents_grouping`; here per signed-in user).
        val store = KeyValueMembersAgentMachineGroupCollapseStore(InMemoryRaftKeyValueStore())
        assertEquals(MembersAgentsGrouping.None, store.agentsGrouping("user-1"))

        store.setAgentsGrouping("user-1", MembersAgentsGrouping.Computer)
        assertEquals(MembersAgentsGrouping.Computer, store.agentsGrouping("user-1"))
        assertEquals(MembersAgentsGrouping.None, store.agentsGrouping("user-2"))

        store.setAgentsGrouping("user-1", MembersAgentsGrouping.Creator)
        assertEquals(MembersAgentsGrouping.Creator, store.agentsGrouping("user-1"))
        assertEquals(MembersAgentsGrouping.Creator, MembersAgentsGrouping.fromStorageValue("creator"))
        // An unknown value from a future build falls back to the default.
        assertEquals(MembersAgentsGrouping.None, MembersAgentsGrouping.fromStorageValue("future_grouping"))
    }

    @Test
    fun creatorGroupingOptionsAndFallbackRespectHiddenHumans() {
        assertEquals(
            listOf(MembersAgentsGrouping.None, MembersAgentsGrouping.Creator, MembersAgentsGrouping.Computer),
            membersAgentsGroupingOptions(creatorsHidden = false),
        )
        assertEquals(
            listOf(MembersAgentsGrouping.None, MembersAgentsGrouping.Computer),
            membersAgentsGroupingOptions(creatorsHidden = true),
        )
        assertEquals(MembersAgentsGrouping.Creator, effectiveMembersAgentsGrouping(MembersAgentsGrouping.Creator, creatorsHidden = false))
        assertEquals(MembersAgentsGrouping.Computer, effectiveMembersAgentsGrouping(MembersAgentsGrouping.Creator, creatorsHidden = true))
        assertEquals(MembersAgentsGrouping.None, effectiveMembersAgentsGrouping(MembersAgentsGrouping.None, creatorsHidden = true))
        assertEquals(MembersAgentsGrouping.Computer, effectiveMembersAgentsGrouping(MembersAgentsGrouping.Computer, creatorsHidden = true))
    }

    @Test
    fun groupedAgentMembersByCreatorOrdersSelfFirstThenAlphabeticalThenUnknown() {
        fun agent(
            id: String,
            creatorType: String? = null,
            creatorId: String? = null,
            creatorName: String? = null,
            creatorUserId: String? = null,
        ) = MemberProfile(
            id = MemberId(id),
            displayName = id,
            handle = id,
            kind = MemberKind.Agent,
            agentCreatorType = creatorType,
            agentCreatorId = creatorId,
            agentCreatorName = creatorName,
            agentCreatorUserId = creatorUserId,
        )

        val agents =
            listOf(
                agent("a-unknown"),
                agent("a-zoe", creatorType = "human", creatorId = "u-zoe", creatorName = "Zoe"),
                agent("a-bot-creator", creatorType = "agent", creatorId = "ag-artin", creatorName = "artin"),
                agent("a-lookup-human", creatorType = "user", creatorId = "u-alice"),
                agent("a-mine-1", creatorType = "human", creatorId = "u-self", creatorName = "artin"),
                agent("a-mine-2", creatorUserId = "u-self"),
                agent("a-lookup-agent", creatorType = "agent", creatorId = "ag-helper"),
                agent("a-missing-lookup", creatorType = "human", creatorId = "u-departed"),
            )
        val lookup: (String, String) -> String? = { type, id ->
            when (type to id) {
                "human" to "u-alice" -> "Alice"
                "human" to "u-self" -> "artin"
                "agent" to "ag-helper" -> "Helper"
                else -> null
            }
        }

        val groups = groupedAgentMembersByCreator(agents, selfUserId = "u-self", creatorNameLookup = lookup)
        assertEquals(
            listOf(
                "creator:human:u-self",
                "creator:human:u-alice",
                "creator:agent:ag-artin",
                "creator:agent:ag-helper",
                "creator:human:u-zoe",
                MembersAgentCreatorGroupNoCreatorKey,
            ),
            groups.map { it.key },
        )

        val selfGroup = groups[0]
        assertEquals("artin", selfGroup.label)
        assertTrue(selfGroup.self)
        assertFalse(selfGroup.agentCreator)
        assertEquals(listOf("a-mine-1", "a-mine-2"), selfGroup.members.map { it.id.value })

        val agentArtin = groups[2]
        assertEquals("artin", agentArtin.label)
        assertFalse(agentArtin.self)
        assertTrue(agentArtin.agentCreator)
        assertEquals(listOf("a-bot-creator"), agentArtin.members.map { it.id.value })

        val unknownGroup = groups.last()
        assertEquals(membersNoKnownCreatorGroupLabel, unknownGroup.label)
        assertFalse(unknownGroup.self)
        assertFalse(unknownGroup.agentCreator)
        assertEquals(listOf("a-unknown", "a-missing-lookup"), unknownGroup.members.map { it.id.value })
    }

    @Test
    fun groupKeyPrefersComputerIdSoRenamesKeepTheCollapsedEntry() {
        val agents =
            listOf(
                member("a1", "computer:MacBook Pro", "computer-id:machine-1"),
                member("a2", "computer:Office Mini", "computer-id:machine-2"),
                member("a3", "computer:MacBook Pro", "computer-id:machine-1")
            )
        val groups = groupedAgentMembers(agents)
        assertEquals(2, groups.size)
        val machineOne = groups.single { it.key == "machine-1" }
        assertEquals("MacBook Pro", machineOne.label)
        assertEquals(listOf("a1", "a3"), machineOne.members.map { it.id.value })
    }

    @Test
    fun groupsFollowTheComputersListWithNoComputerLast() {
        // artin task #53: the agent groups follow the Computers list (mine first); a computer the
        // list doesn't show comes after the known ones, the group without a computer last.
        val agents =
            listOf(
                member("none"),
                member("a1", "computer:Old Box", "computer-id:machine-1"),
                member("a2", "computer:Hidden", "computer-id:machine-9"),
                member("a3", "computer:My Mac", "computer-id:machine-3")
            )
        val groups = groupedAgentMembers(agents, machineOrder = listOf("machine-3", "machine-1"))
        assertEquals(listOf("machine-3", "machine-1", "machine-9", MembersAgentMachineGroupNoMachineKey), groups.map { it.key })
    }

    @Test
    fun anAgentWithAMachineIdButNoNameIsNeverListedUnderNoComputer() {
        // Task #148: the list row carries machineId; the name is null until the agent first runs.
        val agents =
            listOf(
                member("fresh", "computer-id:machine-9"),
                member("other", "computer:Office Mini", "computer-id:machine-2"),
                member("none")
            )

        val named = groupedAgentMembers(agents) { id -> mapOf("machine-9" to "daybed-earth")[id] }
        assertEquals("daybed-earth", named.single { it.key == "machine-9" }.label, "named from the computer list")
        assertEquals("Office Mini", named.single { it.key == "machine-2" }.label)
        assertEquals(membersNoComputerGroupLabel, named.single { it.key == MembersAgentMachineGroupNoMachineKey }.label)

        val unloaded = groupedAgentMembers(agents)
        assertEquals("machine-9", unloaded.single { it.key == "machine-9" }.label, "computer list not loaded: show the id")
        assertEquals(1, unloaded.count { it.label == membersNoComputerGroupLabel }, "only the agent without a machine")

        val renamed = groupedAgentMembers(agents) { id -> mapOf("machine-2" to "Office Studio")[id] }
        assertEquals("Office Studio", renamed.single { it.key == "machine-2" }.label, "the computer list wins over a stale row name")
    }

    @Test
    fun hiddenComputerAgentsGroupBeforeNoComputerAndPreviewShowsHidden() {
        val visible = member("a-visible", "computer:Studio", "computer-id:machine-1")
        val hidden =
            member("a-hidden").copy(
                agentComputerHidden = true,
                roleDescription = "claude",
                model = "claude-sonnet-4-6",
            )
        val unplaced = member("a-none")

        val groups =
            groupedAgentMembers(
                members = listOf(unplaced, hidden, visible),
                machineOrder = listOf("machine-1"),
            )
        assertEquals(
            listOf(
                "machine-1",
                build.raft.app.data.MembersAgentMachineGroupHiddenMachineKey,
                MembersAgentMachineGroupNoMachineKey,
            ),
            groups.map { it.key },
        )
        assertEquals(
            membersHiddenComputerGroupLabel,
            groups.single { it.key == build.raft.app.data.MembersAgentMachineGroupHiddenMachineKey }.label,
        )

        val preview = build.raft.app.members.raftProfilePreviewCardModel(profile = hidden)
        assertEquals(build.raft.app.members.RaftProfilePreviewComputer.Hidden, preview.computer)
    }

    @Test
    fun collapseStoreRoundTripsOnlyUnderTheWebKeyFamily() {
        val backing = InMemoryRaftKeyValueStore()
        val store = KeyValueMembersAgentMachineGroupCollapseStore(backing)
        assertFalse(store.isCollapsed("user-1", "machine-1"))
        store.setCollapsed("user-1", "machine-1", true)
        assertTrue(store.isCollapsed("user-1", "machine-1"))
        // The exact key is the contract with the web sidebar's reader/writer.
        assertEquals(
            "true",
            backing.getString("slock:sidebarCollapsed:user-1:agent-machine-group:machine-1")
        )
        // Other user/machine rows are independent.
        assertFalse(store.isCollapsed("user-2", "machine-1"))
        assertFalse(store.isCollapsed("user-1", "machine-2"))
        store.setCollapsed("user-1", "machine-1", false)
        assertFalse(store.isCollapsed("user-1", "machine-1"))
        assertEquals(
            "false",
            backing.getString("slock:sidebarCollapsed:user-1:agent-machine-group:machine-1")
        )
    }

    @Test
    fun collapsedStateResolvesPerGroupSoLateArrivingMembersStillCollapse() {
        // Standalone members page: the session user id and the members list
        // both arrive asynchronously. If the user id resolves while the list
        // is still empty, no group exists to snapshot — the collapse state
        // must resolve per group when that group's row renders.
        val backing = InMemoryRaftKeyValueStore()
        val store = KeyValueMembersAgentMachineGroupCollapseStore(backing)
        store.setCollapsed("user-1", "machine-1", true)

        // The stored collapse applies when a group's row renders, whenever it
        // arrives — no snapshot of "which groups existed" is taken.
        assertTrue(resolveAgentGroupCollapsed("machine-1", emptyMap(), "user-1", store))
        assertFalse(resolveAgentGroupCollapsed("machine-2", emptyMap(), "user-1", store))
        // A tap this session overrides the stored default either way.
        assertFalse(
            resolveAgentGroupCollapsed(
                "machine-1",
                mapOf("machine-1" to false), // expand tap on a stored-collapsed group
                "user-1",
                store
            )
        )
        assertTrue(
            resolveAgentGroupCollapsed(
                "machine-2",
                mapOf("machine-2" to true), // collapse tap on a group with no stored state
                "user-1",
                store
            )
        )
        // Without a user id or store, groups render expanded.
        assertFalse(resolveAgentGroupCollapsed("machine-1", emptyMap(), "", store))
        assertFalse(resolveAgentGroupCollapsed("machine-1", emptyMap(), "user-1", null))
    }

    @Test
    fun `tap writes the inverted collapsed value so the row actually toggles`() {
        // Regression for the #409 no-op row: the handler must write the
        // inverted collapsed state (the current expanded value), not the
        // current collapsed value back into the slot.
        assertTrue(resolveAgentGroupCollapseToggle(false))  // expanded -> collapse
        assertFalse(resolveAgentGroupCollapseToggle(true))  // collapsed -> expand
        // The value written must differ from the resolved state for any input.
        for (collapsed in listOf(true, false)) {
            assertTrue(resolveAgentGroupCollapseToggle(collapsed) != collapsed)
        }
    }

    private fun member(
        id: String,
        vararg badges: String
    ): MemberProfile =
        MemberProfile(
            id = MemberId(id),
            displayName = id,
            handle = id,
            kind = MemberKind.Agent,
            permissionBadges = badges.toList()
        )
}
