package build.raft.app.settings

import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import kotlin.test.Test
import kotlin.test.assertEquals

class SharedMembersRealtimeRosterTest {
    private fun member(id: String, kind: MemberKind = MemberKind.Human): MemberProfile =
        MemberProfile(
            id = MemberId(id),
            displayName = id,
            handle = id,
            kind = kind,
            presence = Presence.Active,
        )

    @Test
    fun resolveSharedMembersLiveRosterPrefersLoadedStoreAndFiltersArchived() {
        val cached = listOf(member("h-1"), member("a-old", MemberKind.Agent))
        val entry =
            SharedServerMembersEntry(
                serverId = "server-1",
                members = listOf(member("h-1"), member("a-old", MemberKind.Agent), member("a-new", MemberKind.Agent)),
                status = SharedServerMembersLoadStatus.Loaded,
            )

        val resolved =
            resolveSharedMembersLiveRoster(
                serverId = "server-1",
                cachedMembers = cached,
                entry = entry,
                optimisticMembers = listOf(member("a-pending", MemberKind.Agent), member("a-new", MemberKind.Agent)),
                archivedAgentIds = setOf("a-old"),
            )

        assertEquals(listOf("h-1", "a-new", "a-pending"), resolved.map { it.id.value })
    }

    @Test
    fun resolveSharedMembersLiveRosterFallsBackToCachedWhenStoreNotYetLoadedForServer() {
        val cached = listOf(member("h-1"), member("a-1", MemberKind.Agent))
        val idleEntry = SharedServerMembersEntry(serverId = "server-1", status = SharedServerMembersLoadStatus.Idle)

        val resolved =
            resolveSharedMembersLiveRoster(
                serverId = "server-1",
                cachedMembers = cached,
                entry = idleEntry,
                archivedAgentIds = setOf("a-1"),
            )

        assertEquals(listOf("h-1"), resolved.map { it.id.value })
    }

    @Test
    fun resolveSharedMembersLiveRosterHonorsEmptyLoadedStore() {
        val cached = listOf(member("h-1"))
        val emptyLoaded =
            SharedServerMembersEntry(
                serverId = "server-1",
                members = emptyList(),
                status = SharedServerMembersLoadStatus.Loaded,
            )

        val resolved =
            resolveSharedMembersLiveRoster(
                serverId = "server-1",
                cachedMembers = cached,
                entry = emptyLoaded,
            )

        assertEquals(emptyList(), resolved)
    }
}
