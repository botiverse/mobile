package build.raft.app.tasks

import build.raft.app.data.AgentActivitySnapshot
import build.raft.app.data.AgentArchiveWorkspaceChoice
import build.raft.app.data.AgentAvatarUploadRequest
import build.raft.app.data.AgentChannelSnapshot
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDmSnapshot
import build.raft.app.data.AgentLifecycleActionResult
import build.raft.app.data.AgentMachineAssignmentRequest
import build.raft.app.data.AgentProfileUpdateRequest
import build.raft.app.data.AgentReminderSnapshot
import build.raft.app.data.AgentResetRequest
import build.raft.app.data.AgentSkillsSnapshot
import build.raft.app.data.AgentWorkspaceChildrenSnapshot
import build.raft.app.data.AgentWorkspaceFilePreviewSnapshot
import build.raft.app.data.AgentWorkspaceSnapshot
import build.raft.app.data.AgentWorkspaceTreeSnapshot
import build.raft.app.data.AddChannelMemberRequest
import build.raft.app.data.ChannelMemberActionResult
import build.raft.app.data.ChannelMemberSnapshot
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.MemberRepository
import build.raft.app.data.MemberSnapshot
import build.raft.app.data.RemoveChannelMemberRequest
import build.raft.app.data.ResolvedActor
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.SharedSyncedAgentRow
import build.raft.app.data.parseSharedAgentRow
import build.raft.app.data.parseSharedSettingsAgentsAsMembers
import build.raft.app.data.parseSharedSettingsAgentsPartitioned
import build.raft.app.isTaskAssigneeDeletedAgent
import build.raft.app.members.raftMemberAvatarResolver
import build.raft.app.model.AvatarReference
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.resolveTaskAssigneeDisplayName
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TaskAssigneeDeletedAgentTest {
    @Test
    fun parseSharedSettingsAgentsPartitionedKeepsDeletedAgentsOutOfActiveList() {
        val body =
            """
            {
              "agents": [
                {
                  "id": "agent-live",
                  "name": "live-bot",
                  "displayName": "Live Bot",
                  "avatarUrl": "https://cdn.raft.build/avatars/agents/live.webp",
                  "status": "active"
                },
                {
                  "id": "agent-gone",
                  "name": "retired-bot",
                  "displayName": "Retired Bot",
                  "avatarUrl": "https://cdn.raft.build/avatars/agents/gone.webp",
                  "status": "inactive",
                  "deletedAt": "2026-12-17T08:00:00.000Z"
                }
              ]
            }
            """.trimIndent()

        val partitioned = assertNotNull(parseSharedSettingsAgentsPartitioned(body))
        assertEquals(listOf("agent-live"), partitioned.active.map { it.id.value })
        assertEquals(listOf("agent-gone"), partitioned.deleted.map { it.id.value })
        assertEquals("2026-12-17T08:00:00.000Z", partitioned.deleted.single().agentDeletedAt)
        assertEquals(
            "https://cdn.raft.build/avatars/agents/gone.webp",
            partitioned.deleted.single().avatar?.wireValue,
        )

        // Backwards-compatible active-only parser still excludes deleted agents.
        val activeOnly = assertNotNull(parseSharedSettingsAgentsAsMembers(body))
        assertEquals(listOf("agent-live"), activeOnly.map { it.id.value })
    }

    @Test
    fun parseSharedAgentRowRetainsDeletedProfileForIdentityAndAvatar() {
        val row =
            Json.parseToJsonElement(
                """
                {
                  "id": "agent-sync-gone",
                  "name": "old-sync-bot",
                  "displayName": "Old Sync Bot",
                  "avatarUrl": "https://cdn.raft.build/avatars/agents/sync-gone.webp",
                  "status": "inactive",
                  "deletedAt": "2026-12-17T09:00:00.000Z"
                }
                """.trimIndent(),
            ).jsonObject

        val parsed = assertIs<SharedSyncedAgentRow.Deleted>(parseSharedAgentRow(row))
        assertEquals("agent-sync-gone", parsed.profile.id.value)
        assertEquals("2026-12-17T09:00:00.000Z", parsed.profile.agentDeletedAt)
        assertEquals(
            "https://cdn.raft.build/avatars/agents/sync-gone.webp",
            parsed.profile.avatar?.wireValue,
        )
    }

    @Test
    fun storeTracksDeletedAgentsFromRosterSyncRefreshAndInProcessDeleteWithoutPollutingActiveRoster() = runBlocking {
        val serverId = ServerId("server-1")
        val human = MemberProfile(id = MemberId("user-1"), displayName = "Alice", handle = "alice", kind = MemberKind.Human)
        val liveAgent =
            MemberProfile(
                id = MemberId("agent-live"),
                displayName = "Live Bot",
                handle = "live-bot",
                kind = MemberKind.Agent,
                avatar = AvatarReference.fromWireValue("https://cdn.raft.build/avatars/agents/live.webp"),
            )
        val rosterDeletedAgent =
            MemberProfile(
                id = MemberId("agent-deleted"),
                displayName = "Retired Bot",
                handle = "retired-bot",
                kind = MemberKind.Agent,
                avatar = AvatarReference.fromWireValue("https://cdn.raft.build/avatars/agents/retired.webp"),
                agentDeletedAt = "2026-12-17T08:00:00.000Z",
                membershipStatus = "deleted",
            )
        val repo =
            FakeDeletedAgentMemberRepository(
                membersSnapshot =
                    MemberSnapshot(
                        server = ServerSummary(id = serverId, name = "Workspace", slug = "workspace"),
                        members = listOf(human, liveAgent),
                        deletedAgents = listOf(rosterDeletedAgent),
                    ),
            )
        val store = SharedServerMembersStore(repo)
        store.refreshMembers(serverId)

        // Active roster & memberProfile stay clean of deleted agents.
        assertEquals(listOf("user-1", "agent-live"), store.currentServerMembers(serverId).map { it.id.value })
        assertNull(store.memberProfile(serverId, "agent-deleted"))

        // Deleted-agent lookup + avatar resolution know the deleted agent and keep its face.
        assertTrue(store.isDeletedAgent(serverId, "agent-deleted"))
        assertFalse(store.isDeletedAgent(serverId, "agent-live"))
        assertFalse(store.isDeletedAgent(serverId, "user-1"))
        val resolver = raftMemberAvatarResolver(store, serverId.value)
        assertTrue(resolver.isDeletedAgent("agent-deleted"))
        assertTrue(resolver.isDeletedAgentFlow("agent-deleted").first())
        assertFalse(resolver.isAgentAvatarPending("agent-deleted"))
        assertEquals("https://cdn.raft.build/avatars/agents/retired.webp", resolver.current("agent-deleted"))

        // Message-author candidate seeding must never re-introduce a cold-start deleted agent into active profile lookups.
        store.seedProfileCandidates(
            serverId,
            listOf(
                MemberProfile(
                    id = MemberId("agent-deleted"),
                    displayName = "Stale Seed",
                    handle = "retired-bot",
                    kind = MemberKind.Agent,
                ),
            ),
        )
        assertNull(store.memberProfile(serverId, "agent-deleted"))

        // Incremental sync records deleted agents without adding them to the active roster.
        val syncedDeleted =
            MemberProfile(
                id = MemberId("agent-synced-gone"),
                displayName = "Synced Gone",
                handle = "synced-gone",
                kind = MemberKind.Agent,
                avatar = AvatarReference.fromWireValue("https://cdn.raft.build/avatars/agents/synced-gone.webp"),
                agentDeletedAt = "2026-12-17T09:15:00.000Z",
            )
        store.recordDeletedAgents(serverId, listOf(syncedDeleted))
        assertTrue(store.isDeletedAgent(serverId, "agent-synced-gone"))
        assertEquals("https://cdn.raft.build/avatars/agents/synced-gone.webp", resolver.current("agent-synced-gone"))
        assertEquals(listOf("user-1", "agent-live"), store.currentServerMembers(serverId).map { it.id.value })

        // Remote deletion via refreshAgents evicts a previously live & cached agent from memberProfile/profileCache
        // while keeping its deleted avatar and marking it deleted.
        val remoteDeletedLive =
            liveAgent.copy(
                avatar = AvatarReference.fromWireValue("https://cdn.raft.build/avatars/agents/live-archived.webp"),
                agentDeletedAt = "2026-12-17T09:30:00.000Z",
                membershipStatus = "deleted",
            )
        repo.serverAgentsResult = DataResult.Content(listOf(remoteDeletedLive))
        store.refreshAgents(serverId, reason = "test_remote_delete")
        assertEquals(listOf("user-1"), store.currentServerMembers(serverId).map { it.id.value })
        assertNull(store.memberProfile(serverId, "agent-live"))
        assertTrue(store.isDeletedAgent(serverId, "agent-live"))
        assertEquals("https://cdn.raft.build/avatars/agents/live-archived.webp", resolver.current("agent-live"))

        // In-process deletion captures the prior avatar before evicting from active roster.
        val secondLive =
            MemberProfile(
                id = MemberId("agent-live-2"),
                displayName = "Live Bot 2",
                handle = "live-bot-2",
                kind = MemberKind.Agent,
                avatar = AvatarReference.fromWireValue("https://cdn.raft.build/avatars/agents/live-2.webp"),
            )
        repo.serverAgentsResult = DataResult.Content(listOf(secondLive))
        store.refreshAgents(serverId, reason = "test_add_second_live")
        assertNotNull(store.memberProfile(serverId, "agent-live-2"))
        assertTrue(store.markAgentDeleted(serverId, MemberId("agent-live-2")))
        assertNull(store.memberProfile(serverId, "agent-live-2"))
        assertTrue(store.isDeletedAgent(serverId, "agent-live-2"))
        assertEquals("https://cdn.raft.build/avatars/agents/live-2.webp", resolver.current("agent-live-2"))

        // Refreshing /api/agents partitions deleted agents out of the active roster while recording them.
        val refreshedDeleted =
            MemberProfile(
                id = MemberId("agent-refresh-gone"),
                displayName = "Refresh Gone",
                handle = "refresh-gone",
                kind = MemberKind.Agent,
                avatar = AvatarReference.fromWireValue("https://cdn.raft.build/avatars/agents/refresh-gone.webp"),
                agentDeletedAt = "2026-12-17T10:00:00.000Z",
            )
        repo.serverAgentsResult = DataResult.Content(listOf(refreshedDeleted))
        store.refreshAgents(serverId, reason = "test_refresh_deleted")
        assertEquals(listOf("user-1"), store.currentServerMembers(serverId).map { it.id.value })
        assertTrue(store.isDeletedAgent(serverId, "agent-refresh-gone"))
        assertEquals("https://cdn.raft.build/avatars/agents/refresh-gone.webp", resolver.current("agent-refresh-gone"))

        // Dropping the server clears deleted-agent records cleanly.
        store.dropServer(serverId)
        assertFalse(store.isDeletedAgent(serverId, "agent-deleted"))
        assertFalse(store.isDeletedAgent(serverId, "agent-live"))
        assertFalse(store.isDeletedAgent(serverId, "agent-live-2"))
        assertFalse(store.isDeletedAgent(serverId, "agent-synced-gone"))
        assertFalse(store.isDeletedAgent(serverId, "agent-refresh-gone"))
    }

    @Test
    fun pureDeletedAgentDetectionAndDisplayNameRulesMatchWebContract() {
        assertTrue(
            isTaskAssigneeDeletedAgent(
                assigneeKind = MemberKind.Agent,
                inDeletedDirectory = true,
            ),
        )
        assertTrue(
            isTaskAssigneeDeletedAgent(
                assigneeKind = MemberKind.Agent,
                jointActorDeletedAt = "2026-12-17T08:00:00.000Z",
            ),
        )
        // Human assignees are never labeled "Deleted agent".
        assertFalse(
            isTaskAssigneeDeletedAgent(
                assigneeKind = MemberKind.Human,
                carriedDeletedAt = "2026-12-17T08:00:00.000Z",
                jointActorDeletedAt = "2026-12-17T08:00:00.000Z",
                inDeletedDirectory = true,
            ),
        )

        val remoteDeletedActor =
            ResolvedActor(
                id = "remote-agent-1",
                kind = MemberKind.Agent,
                name = "partner-bot",
                displayName = "Partner Bot",
                avatarUrl = "https://partner.raft.build/avatars/agents/partner.webp",
                gravatarHash = null,
                homeServerId = "server-partner",
                deletedAt = "2026-12-17T08:30:00.000Z",
            )
        assertEquals(
            "Deleted agent",
            resolveTaskAssigneeDisplayName(
                assigneeIsViewer = false,
                viewerLabel = "You",
                isDeletedAgent = true,
                deletedAgentLabel = "Deleted agent",
                assigneeName = "partner-bot",
                jointActor = remoteDeletedActor,
            ),
        )
        assertEquals(
            "You",
            resolveTaskAssigneeDisplayName(
                assigneeIsViewer = true,
                viewerLabel = "You",
                isDeletedAgent = false,
                deletedAgentLabel = "Deleted agent",
                assigneeName = "Alice",
                jointActor = null,
            ),
        )
        val remoteLiveActor = remoteDeletedActor.copy(deletedAt = null)
        assertEquals(
            "Partner Bot",
            resolveTaskAssigneeDisplayName(
                assigneeIsViewer = false,
                viewerLabel = "You",
                isDeletedAgent = false,
                deletedAgentLabel = "Deleted agent",
                assigneeName = "partner-bot",
                jointActor = remoteLiveActor,
            ),
        )
    }

    private class FakeDeletedAgentMemberRepository(
        private val membersSnapshot: MemberSnapshot,
        var serverAgentsResult: DataResult<List<MemberProfile>> = DataResult.Content(emptyList()),
    ) : MemberRepository {
        override suspend fun getMembers(priority: DataRequestPriority, serverId: ServerId): DataResult<MemberSnapshot> =
            DataResult.Content(membersSnapshot)

        override suspend fun getServerAgents(priority: DataRequestPriority, serverId: ServerId): DataResult<List<MemberProfile>> =
            serverAgentsResult

        override suspend fun getMemberProfile(priority: DataRequestPriority, memberId: MemberId, serverId: ServerId?): DataResult<MemberProfile> = error("unused")
        override suspend fun updateAgentProfile(priority: DataRequestPriority, request: AgentProfileUpdateRequest): DataResult<MemberProfile> = error("unused")
        override suspend fun uploadAgentAvatar(priority: DataRequestPriority, request: AgentAvatarUploadRequest): DataResult<MemberProfile> = error("unused")
        override suspend fun getAgentDetail(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentDetailSnapshot> = error("unused")
        override suspend fun getAgentDirectMessages(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentDmSnapshot> = error("unused")
        override suspend fun getAgentReminders(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentReminderSnapshot> = error("unused")
        override suspend fun getAgentActivity(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentActivitySnapshot> = error("unused")
        override suspend fun getAgentWorkspaces(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentWorkspaceSnapshot> = error("unused")
        override suspend fun getAgentWorkspaceTree(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentWorkspaceTreeSnapshot> = error("unused")
        override suspend fun getAgentWorkspaceChildren(priority: DataRequestPriority, agentId: MemberId, dirPath: String): DataResult<AgentWorkspaceChildrenSnapshot> = error("unused")
        override suspend fun readAgentWorkspaceFile(priority: DataRequestPriority, agentId: MemberId, path: String): DataResult<AgentWorkspaceFilePreviewSnapshot> = error("unused")
        override suspend fun getAgentSkills(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentSkillsSnapshot> = error("unused")
        override suspend fun startAgent(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentLifecycleActionResult> = error("unused")
        override suspend fun stopAgent(priority: DataRequestPriority, agentId: MemberId): DataResult<AgentLifecycleActionResult> = error("unused")
        override suspend fun resetAgent(priority: DataRequestPriority, request: AgentResetRequest): DataResult<AgentLifecycleActionResult> = error("unused")
        override suspend fun deleteAgent(priority: DataRequestPriority, agentId: MemberId, workspaceChoice: AgentArchiveWorkspaceChoice): DataResult<AgentLifecycleActionResult> = error("unused")
        override suspend fun assignAgentMachine(priority: DataRequestPriority, request: AgentMachineAssignmentRequest): DataResult<AgentLifecycleActionResult> = error("unused")
        override suspend fun getChannelMembers(priority: DataRequestPriority, channelId: ChannelId): DataResult<ChannelMemberSnapshot> = error("unused")
        override suspend fun addChannelMember(priority: DataRequestPriority, request: AddChannelMemberRequest): DataResult<ChannelMemberActionResult> = error("unused")
        override suspend fun removeChannelMember(priority: DataRequestPriority, request: RemoveChannelMemberRequest): DataResult<ChannelMemberActionResult> = error("unused")
    }
}
