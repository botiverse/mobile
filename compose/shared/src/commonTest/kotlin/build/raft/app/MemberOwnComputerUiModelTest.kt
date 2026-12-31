package build.raft.app

import build.raft.app.data.ComputerPrivateNetworkGrant
import build.raft.app.data.ComputerPrivateNetworkGrants
import build.raft.app.data.ComputersRackGroupBy
import build.raft.app.data.SettingsComputerCreatorSnapshot
import build.raft.app.data.SettingsComputerSnapshot
import build.raft.app.data.isOwnMemberComputer
import build.raft.app.data.settingsComputerOwnerPermissions
import build.raft.app.data.settingsComputerPermissions
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure model tests for #wg-mobile-sync:#643 Part 2 (`botiverse/slock#20326`):
 * - `isOwnMemberComputer` & revoked member-Computer management permission;
 * - Computers rack `Whose` grouping (`Mine` / `Shared` / `Members'`, heading suppressed for 1 group);
 * - `raftComputerAudiencePresentation` (`OnlyYou` badge vs deduplicated `Faces` with attacher first);
 * - Member-owned Computer detail gates (no owner transfer/claim, no private-network grants,
 *   card menu `canCreateAgents` gate);
 * - Member `canCreateAgentsOnServer` and `createAgentPickerMachines` filtering.
 */
class MemberOwnComputerUiModelTest {
    private fun computer(
        id: String,
        name: String = id,
        online: Boolean = true,
        isComputer: Boolean = true,
        attachedByCurrentUser: Boolean = false,
        ownerUserId: String? = null,
        creatorUserId: String? = null,
        creator: SettingsComputerCreatorSnapshot? = null,
        placementEditor: String? = null,
        allowedUserIds: List<String>? = null,
        canCreateAgents: Boolean? = null,
        canManage: Boolean = true,
    ) =
        SettingsComputerSnapshot(
            id = id,
            name = name,
            daemonVersion = "",
            computerVersion = "1.0.53",
            isComputer = isComputer,
            online = online,
            latestComputerVersion = "1.0.53",
            attachedByCurrentUser = attachedByCurrentUser,
            ownerUserId = ownerUserId,
            creatorUserId = creatorUserId,
            creator = creator,
            placementEditor = placementEditor,
            allowedUserIds = allowedUserIds,
            canCreateAgents = canCreateAgents,
            canManage = canManage,
        )

    private fun human(id: String, handle: String, displayName: String = handle) =
        MemberProfile(
            id = MemberId(id),
            kind = MemberKind.Human,
            handle = handle,
            displayName = displayName,
        )

    @Test
    fun isOwnMemberComputerAndRevokedPermissionFollowAttacherRule() {
        val attached = computer("m-1", placementEditor = "attacher", attachedByCurrentUser = true)
        assertTrue(attached.isOwnMemberComputer("u-lin"))

        // Revoked (no live creator), falls back to creatorUserId matching viewer.
        val revokedMine = computer("m-2", placementEditor = "attacher", attachedByCurrentUser = false, creator = null, creatorUserId = "u-lin")
        assertTrue(revokedMine.isOwnMemberComputer("u-lin"))
        assertFalse(revokedMine.isOwnMemberComputer("u-other"))
        assertTrue(settingsComputerPermissions(serverRole = "member", currentUserId = "u-lin", computer = revokedMine).canEdit)

        // Live creator is someone else -> not viewer's own member Computer even if creatorUserId matched.
        val adoptedByOther =
            computer(
                "m-3",
                placementEditor = "attacher",
                attachedByCurrentUser = false,
                creator = SettingsComputerCreatorSnapshot(id = "u-bob", name = "bob"),
                creatorUserId = "u-lin",
            )
        assertFalse(adoptedByOther.isOwnMemberComputer("u-lin"))

        // Non-member Computer never matches isOwnMemberComputer.
        val adminComputer = computer("m-4", placementEditor = "admins", attachedByCurrentUser = true)
        assertFalse(adminComputer.isOwnMemberComputer("u-lin"))
    }

    @Test
    fun whoseGroupingSplitsMineSharedAndMembersAndHidesSingleGroupHeading() {
        val mineAdmin = computer("mine-admin", ownerUserId = "u-admin")
        val sharedAdmin = computer("shared-admin", ownerUserId = "u-other")
        val mineMember = computer("mine-member", placementEditor = "attacher", attachedByCurrentUser = true)
        val otherMember =
            computer(
                "other-member",
                placementEditor = "attacher",
                attachedByCurrentUser = false,
                creator = SettingsComputerCreatorSnapshot(id = "u-lin", name = "lin"),
            )
        val labels = RaftRackGroupLabels(personal = "Personal computers", other = "Other", mine = "Mine", shared = "Shared", members = "Members'")
        val fleet = listOf(otherMember, sharedAdmin, mineMember, mineAdmin)

        // Owner/admin (`seesMembers = true`): Mine, Shared, Members'.
        val adminGroups = raftGroupRackComputersByWhose(fleet, labels, userId = "u-admin", seesMembers = true)
        assertEquals(listOf("whose:mine", "whose:shared", "whose:members"), adminGroups.map { it.key })
        assertEquals(listOf("mine-member", "mine-admin"), adminGroups[0].computers.map { it.id })
        assertEquals(listOf("shared-admin"), adminGroups[1].computers.map { it.id })
        assertEquals(listOf("other-member"), adminGroups[2].computers.map { it.id })

        // Regular member (`seesMembers = false`): another member's Computer shared with them falls in Shared.
        val memberGroups = raftGroupRackComputersByWhose(fleet, labels, userId = "u-admin", seesMembers = false)
        assertEquals(listOf("whose:mine", "whose:shared"), memberGroups.map { it.key })
        assertEquals(listOf("other-member", "shared-admin"), memberGroups[1].computers.map { it.id })

        // Single group under Whose suppresses its heading; multiple groups show headings.
        val singleLayout = RaftComputersRackLayout(groups = listOf(adminGroups[1]), offline = emptyList())
        assertFalse(singleLayout.showsGroupHeadings(ComputersRackGroupBy.Whose))
        assertTrue(singleLayout.showsGroupHeadings(ComputersRackGroupBy.Provider))
        val multiLayout = RaftComputersRackLayout(groups = adminGroups, offline = emptyList())
        assertTrue(multiLayout.showsGroupHeadings(ComputersRackGroupBy.Whose))
    }

    @Test
    fun computerAudienceShowsOnlyYouOrDeduplicatedFacesAndSkipsNonMemberOrOpenComputers() {
        val creator = SettingsComputerCreatorSnapshot(id = "u-lin", name = "lin", displayName = "Lin")
        val members = listOf(human("u-lin", "lin", "Lin"), human("u-ada", "ada", "Ada"))

        // Non-member Computer or open Computer (allowedUserIds == null) -> null.
        assertNull(
            raftComputerAudiencePresentation(
                isMemberOwnComputer = false,
                allowedUserIds = listOf("u-lin"),
                creator = creator,
                creatorUserId = "u-lin",
                members = members,
                viewerUserId = "u-lin",
            )
        )
        assertNull(
            raftComputerAudiencePresentation(
                isMemberOwnComputer = true,
                allowedUserIds = null,
                creator = creator,
                creatorUserId = "u-lin",
                members = members,
                viewerUserId = "u-lin",
            )
        )

        // Solo viewer -> OnlyYou.
        assertEquals(
            RaftComputerAudiencePresentation.OnlyYou,
            raftComputerAudiencePresentation(
                isMemberOwnComputer = true,
                allowedUserIds = listOf("u-lin"),
                creator = creator,
                creatorUserId = "u-lin",
                members = members,
                viewerUserId = "u-lin",
            ),
        )

        // Solo attacher viewed by another person -> Faces with just the attacher (not OnlyYou).
        val soloOther =
            assertIs<RaftComputerAudiencePresentation.Faces>(
                raftComputerAudiencePresentation(
                    isMemberOwnComputer = true,
                    allowedUserIds = emptyList(),
                    creator = creator,
                    creatorUserId = "u-lin",
                    members = members,
                    viewerUserId = "u-admin",
                )
            )
        assertEquals(listOf("u-lin"), soloOther.people.map { it.id })
        assertEquals(listOf("Lin"), soloOther.people.map { it.name })

        // Multiple people: attacher first, deduplicated, unknown member keeps null name for unnamed count.
        val multi =
            assertIs<RaftComputerAudiencePresentation.Faces>(
                raftComputerAudiencePresentation(
                    isMemberOwnComputer = true,
                    allowedUserIds = listOf("u-ada", "u-lin", "u-hidden"),
                    creator = creator,
                    creatorUserId = "u-lin",
                    members = members,
                    viewerUserId = "u-lin",
                )
            )
        assertEquals(listOf("u-lin", "u-ada", "u-hidden"), multi.people.map { it.id })
        assertEquals(listOf("Lin", "Ada", null), multi.people.map { it.name })
    }

    @Test
    fun memberOwnComputerBlocksOwnerTransferClaimPrivateNetworkAndRespectsCardCreateAgentGate() {
        val memberComputer =
            computer(
                id = "m-1",
                placementEditor = "attacher",
                attachedByCurrentUser = true,
                ownerUserId = null,
                canCreateAgents = false,
            )
        val ownerPerms = settingsComputerOwnerPermissions(serverRole = "owner", currentUserId = "u-1", computer = memberComputer)
        assertFalse(ownerPerms.canTransfer)
        assertFalse(ownerPerms.canClaim)

        val grants =
            ComputerPrivateNetworkGrants(
                grants =
                    listOf(
                        ComputerPrivateNetworkGrant(
                            appId = "app-1",
                            appName = "Internal App",
                            origin = "http://10.0.0.5:8080",
                            addressRanges = listOf("10.0.0.0/8"),
                            updatedAt = "2026-12-30T00:00:00Z",
                            updatedBy = null,
                        )
                    ),
                appliesToComputer = true,
            )
        assertTrue(shouldShowComputerPrivateNetworkSection(isComputer = true, grants = grants, isMemberOwnComputer = false))
        assertFalse(shouldShowComputerPrivateNetworkSection(isComputer = true, grants = grants, isMemberOwnComputer = true))

        val upgrade = raftComputerUpgradeModel(memberComputer, build.raft.app.data.SettingsComputerControlState(), nowMillis = 0L)
        val menuNoCreate =
            assertNotNull(
                raftComputerCardMenu(
                    computer = memberComputer,
                    upgrade = upgrade,
                    restart = null,
                    createAgentAvailable = true,
                )
            )
        assertFalse(menuNoCreate.createAgent)

        val menuAllowCreate =
            assertNotNull(
                raftComputerCardMenu(
                    computer = memberComputer.copy(canCreateAgents = true),
                    upgrade = upgrade,
                    restart = null,
                    createAgentAvailable = true,
                )
            )
        assertTrue(menuAllowCreate.createAgent)
    }

    @Test
    fun memberCreateAgentAccessAndPickerFilteringFollowServerHints() {
        val allowed = SharedCreateAgentMachineOption(id = "m-1", name = "Lin Mac", status = "online", canCreateAgents = true, isMemberOwnComputer = true)
        val refused = SharedCreateAgentMachineOption(id = "m-2", name = "Shared Box", status = "online", canCreateAgents = false, canPlaceAgents = false)
        val legacy = SharedCreateAgentMachineOption(id = "m-3", name = "Legacy Box", status = "online", canCreateAgents = null)

        assertTrue(canCreateAgentsOnServer(canCreateAgentsByRole = false, machines = listOf(refused, allowed)))
        assertFalse(canCreateAgentsOnServer(canCreateAgentsByRole = false, machines = listOf(refused, legacy)))
        assertTrue(canCreateAgentsOnServer(canCreateAgentsByRole = true, machines = emptyList()))

        assertEquals(
            listOf("m-1", "m-3"),
            createAgentPickerMachines(listOf(allowed, refused, legacy), canCreateAgentsByRole = false).map { it.id },
        )
        assertEquals(
            listOf("m-1", "m-2", "m-3"),
            createAgentPickerMachines(listOf(allowed, refused, legacy), canCreateAgentsByRole = true).map { it.id },
        )
    }
}
