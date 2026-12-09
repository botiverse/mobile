package build.raft.app

import build.raft.app.data.SIDEBAR_SECTION_ITEM_KIND_AGENT
import build.raft.app.data.SIDEBAR_SECTION_ITEM_KIND_CHANNEL
import build.raft.app.data.SettingsServerSidebarCustomSection
import build.raft.app.data.SettingsServerSidebarPinnedItem
import build.raft.app.data.SettingsServerSidebarSectionPlacement
import build.raft.app.data.SidebarBulkMoveState
import build.raft.app.data.SidebarBulkMoveTarget
import build.raft.app.data.SidebarSectionAddCandidatePlace
import build.raft.app.data.newChannelSidebarPlacementUpdate
import build.raft.app.data.sectionAddCandidatesFor
import build.raft.app.data.sidebarConversationSectionKey
import build.raft.app.model.serverPermissionsForRole
import build.raft.app.model.serverRoleCanCreateChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mirrors web `packages/web/tests/sidebarCustomSectionAdd.test.ts` (slock#18661 / #triage:#589):
 * Create channel's "Place in sidebar", custom section's `+` menu, and standalone
 * "Add conversations" candidate filtering + current-section lookup.
 */
class SidebarCustomSectionAddTest {
    private val sections =
        listOf(
            SettingsServerSidebarCustomSection(id = "mobile", name = "Mobile", emoji = null, sortMode = "manual"),
            SettingsServerSidebarCustomSection(id = "design", name = "Design", emoji = null, sortMode = "manual"),
        )

    private val baseState =
        SidebarBulkMoveState(
            sectionPlacements =
                listOf(
                    SettingsServerSidebarSectionPlacement(
                        kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL,
                        id = "raft-ui",
                        sectionId = "design",
                        position = 0,
                    )
                ),
            pinned = listOf(SettingsServerSidebarPinnedItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = "general")),
        )

    @Test
    fun newChannelCreatedFromCustomSectionIsPlacedLastInIt() {
        val update =
            newChannelSidebarPlacementUpdate(
                state = baseState,
                customSections = sections,
                channelId = "new-ch",
                target = SidebarBulkMoveTarget.Custom("design"),
            )
        assertNotNull(update)
        assertEquals(
            listOf("raft-ui", "new-ch"),
            update.sectionPlacements.filter { it.sectionId == "design" }.sortedBy { it.position }.map { it.id },
        )
        assertEquals(baseState.pinned, update.pinned)
    }

    @Test
    fun newChannelPinnedPinsItWhileHomeAndDeletedSectionWriteNothing() {
        val pinned =
            newChannelSidebarPlacementUpdate(
                state = baseState,
                customSections = sections,
                channelId = "new-ch",
                target = SidebarBulkMoveTarget.Pinned,
            )
        assertNotNull(pinned)
        assertEquals(listOf("general", "new-ch"), pinned.pinned.map { it.id })
        assertNull(
            newChannelSidebarPlacementUpdate(
                state = baseState,
                customSections = sections,
                channelId = "new-ch",
                target = SidebarBulkMoveTarget.Home,
            )
        )
        assertNull(
            newChannelSidebarPlacementUpdate(
                state = baseState,
                customSections = sections,
                channelId = "new-ch",
                target = SidebarBulkMoveTarget.Custom("gone"),
            )
        )
    }

    @Test
    fun sectionAddCandidatesExcludesTargetSectionAndAnnotatesCurrentSection() {
        data class Item(val id: String, val where: String? = null)
        val places =
            mapOf(
                "general" to SidebarSectionAddCandidatePlace("system:pinned", "Pinned"),
                "raft-ui" to SidebarSectionAddCandidatePlace("design", "Design"),
                "random" to SidebarSectionAddCandidatePlace("system:channels", "Channels"),
                "unknown" to null,
            )
        val out =
            sectionAddCandidatesFor(
                candidates = listOf("general", "raft-ui", "random", "unknown").map { Item(it) },
                sectionId = "design",
                placeOf = { places[it.id] },
                withWhere = { item, where -> item.copy(where = where) },
            )
        assertEquals(
            listOf(
                "general" to "Pinned",
                "random" to "Channels",
                "unknown" to null,
            ),
            out.map { it.id to it.where },
        )
    }

    @Test
    fun conversationSectionKeyMatchesSidebarPlacementRulesIncludingAgentDms() {
        assertEquals(
            "system:pinned",
            sidebarConversationSectionKey(
                channelId = "general",
                homeKey = "system:channels",
                pinnedRef = SettingsServerSidebarPinnedItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = "general"),
                agentPeerId = null,
                pinnedRefs = baseState.pinned,
                sectionPlacements = baseState.sectionPlacements,
                customSections = sections,
            ),
        )
        assertEquals(
            "design",
            sidebarConversationSectionKey(
                channelId = "raft-ui",
                homeKey = "system:channels",
                pinnedRef = SettingsServerSidebarPinnedItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = "raft-ui"),
                agentPeerId = null,
                pinnedRefs = baseState.pinned,
                sectionPlacements = baseState.sectionPlacements,
                customSections = sections,
            ),
        )
        assertEquals(
            "system:joint",
            sidebarConversationSectionKey(
                channelId = "ext",
                homeKey = "system:joint",
                pinnedRef = SettingsServerSidebarPinnedItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = "ext"),
                agentPeerId = null,
                pinnedRefs = baseState.pinned,
                sectionPlacements = baseState.sectionPlacements,
                customSections = sections,
            ),
        )
        // A placement in a deleted section falls back to home.
        assertEquals(
            "system:channels",
            sidebarConversationSectionKey(
                channelId = "x",
                homeKey = "system:channels",
                pinnedRef = null,
                agentPeerId = null,
                pinnedRefs = baseState.pinned,
                sectionPlacements =
                    listOf(
                        SettingsServerSidebarSectionPlacement(
                            kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL,
                            id = "x",
                            sectionId = "gone",
                            position = 0,
                        )
                    ),
                customSections = sections,
            ),
        )
        // A DM is pinned by its peer, never by a legacy pin of its channel id.
        val dmPinnedRef = SettingsServerSidebarPinnedItem(kind = SIDEBAR_SECTION_ITEM_KIND_AGENT, id = "agent-1")
        assertEquals(
            "system:dms",
            sidebarConversationSectionKey(
                channelId = "dm-1",
                homeKey = "system:dms",
                pinnedRef = dmPinnedRef,
                agentPeerId = "agent-1",
                pinnedRefs = listOf(SettingsServerSidebarPinnedItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = "dm-1")),
                sectionPlacements = emptyList(),
                customSections = sections,
            ),
        )
        assertEquals(
            "system:pinned",
            sidebarConversationSectionKey(
                channelId = "dm-1",
                homeKey = "system:dms",
                pinnedRef = dmPinnedRef,
                agentPeerId = "agent-1",
                pinnedRefs = listOf(dmPinnedRef),
                sectionPlacements = emptyList(),
                customSections = sections,
            ),
        )
        // An agent DM placed as its agent counts as being in that custom section.
        assertEquals(
            "mobile",
            sidebarConversationSectionKey(
                channelId = "dm-1",
                homeKey = "system:dms",
                pinnedRef = dmPinnedRef,
                agentPeerId = "agent-1",
                pinnedRefs = emptyList(),
                sectionPlacements =
                    listOf(
                        SettingsServerSidebarSectionPlacement(
                            kind = SIDEBAR_SECTION_ITEM_KIND_AGENT,
                            id = "agent-1",
                            sectionId = "mobile",
                            position = 0,
                        )
                    ),
                customSections = sections,
            ),
        )
    }

    @Test
    fun buildHomeSectionAddCandidatesFiltersOutTargetAndAnnotatesAllSections() {
        val channels =
            listOf(
                RaftHomeConversationItem(id = "ch-pinned", name = "general", kind = "channel"),
                RaftHomeConversationItem(id = "ch-design", name = "raft-ui", kind = "channel"),
                RaftHomeConversationItem(id = "ch-home", name = "random", kind = "channel"),
                RaftHomeConversationItem(id = "ch-ext", name = "partner", kind = "channel", channelType = "joint"),
            )
        val dms =
            listOf(
                RaftHomeConversationItem(
                    id = "dm-agent-in-mobile",
                    name = "Reef",
                    kind = "direct_message",
                    peerType = "agent",
                    presenceMemberId = "agent-reef",
                ),
                RaftHomeConversationItem(
                    id = "dm-agent-in-design",
                    name = "Lagoon",
                    kind = "direct_message",
                    peerType = "agent",
                    presenceMemberId = "agent-lagoon",
                ),
                RaftHomeConversationItem(
                    id = "dm-hidden",
                    name = "ClosedPeer",
                    kind = "direct_message",
                    peerType = "human",
                    presenceMemberId = "human-1",
                ),
                RaftHomeConversationItem(
                    id = "dm-human",
                    name = "Alice",
                    kind = "direct_message",
                    peerType = "human",
                    presenceMemberId = "human-2",
                ),
            )
        val placements =
            listOf(
                SettingsServerSidebarSectionPlacement(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "ch-design", "design", 0),
                SettingsServerSidebarSectionPlacement(SIDEBAR_SECTION_ITEM_KIND_AGENT, "agent-lagoon", "design", 1),
                SettingsServerSidebarSectionPlacement(SIDEBAR_SECTION_ITEM_KIND_AGENT, "agent-reef", "mobile", 0),
            )
        val pinned = listOf(SettingsServerSidebarPinnedItem(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "ch-pinned"))

        val candidates =
            buildHomeSectionAddCandidates(
                targetSectionId = "design",
                channels = channels,
                directMessages = dms,
                hiddenDmIds = setOf("dm-hidden"),
                pinnedItems = pinned,
                sectionPlacements = placements,
                customSections = sections,
                joinedChannelsOnly = false,
                serverPublicPageLive = false,
                labels = RaftHomeShellLabels(),
            )
        assertEquals(
            listOf(
                "ch-pinned" to "Pinned",
                "ch-home" to "Channels",
                "ch-ext" to "External",
                "dm-agent-in-mobile" to "Mobile",
                "dm-human" to "Direct Messages",
            ),
            candidates.map { it.id to it.where },
        )
    }

    @Test
    fun customSectionAddMenuAndCreateChannelRoleGatingMatchWeb() {
        val full = raftHomeCustomSectionAddMenuItems(canCreateChannel = true)
        assertEquals(listOf("add-conversations", "create-channel"), full.map { it.id })
        assertEquals(listOf(RaftLucideIconName.ListPlus, RaftLucideIconName.Hash), full.map { it.icon })

        val noCreate = raftHomeCustomSectionAddMenuItems(canCreateChannel = false)
        assertEquals(listOf("add-conversations"), noCreate.map { it.id })

        assertTrue(serverRoleCanCreateChannel("owner"))
        assertTrue(serverRoleCanCreateChannel("admin"))
        assertTrue(serverRoleCanCreateChannel("member"))
        assertFalse(serverRoleCanCreateChannel("guest"))
        assertFalse(serverRoleCanCreateChannel(null))
        assertFalse(serverPermissionsForRole("guest").canCreateChannel)
        assertTrue(serverPermissionsForRole("member").canCreateChannel)
    }
}
