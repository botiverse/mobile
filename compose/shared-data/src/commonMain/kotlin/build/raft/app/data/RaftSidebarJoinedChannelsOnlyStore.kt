package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/**
 * Web "Display > Joined channels only" sidebar preference
 * (`packages/web/src/components/layout/sidebarChannelVisibility.ts`).
 *
 * Like web, this is a per-server, device-local preference — not synced through
 * the sidebar-order API — stored under web's localStorage key
 * `slock:sidebarJoinedChannelsOnly:<serverId>` and defaulting to `false`.
 */
const val RaftSidebarJoinedChannelsOnlyDefault: Boolean = false

@RaftCoreInternalApi const val RaftSidebarJoinedChannelsOnlyStoragePrefix = "slock:sidebarJoinedChannelsOnly"

@RaftCoreInternalApi fun raftSidebarJoinedChannelsOnlyStorageKey(serverId: String): String =
    "$RaftSidebarJoinedChannelsOnlyStoragePrefix:$serverId"

@RaftCoreInternalApi interface RaftSidebarJoinedChannelsOnlyStore {
    fun read(serverId: String): Boolean
    fun write(serverId: String, joinedOnly: Boolean)
}

@RaftCoreInternalApi class KeyValueRaftSidebarJoinedChannelsOnlyStore(
    private val store: SharedPreferenceStore
) : RaftSidebarJoinedChannelsOnlyStore {

    override fun read(serverId: String): Boolean {
        if (serverId.isBlank()) return RaftSidebarJoinedChannelsOnlyDefault
        return runCatching {
            store.getString(raftSidebarJoinedChannelsOnlyStorageKey(serverId)) == "true"
        }.getOrDefault(RaftSidebarJoinedChannelsOnlyDefault)
    }

    override fun write(serverId: String, joinedOnly: Boolean) {
        if (serverId.isBlank()) return
        runCatching {
            store.putString(raftSidebarJoinedChannelsOnlyStorageKey(serverId), joinedOnly.toString())
        }
    }
}
