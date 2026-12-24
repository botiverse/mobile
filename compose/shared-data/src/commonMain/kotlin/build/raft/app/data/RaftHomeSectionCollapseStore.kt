package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/**
 * Which Home list sections the signed-in person collapsed, remembered on this device.
 *
 * Mirrors web's `sidebarCollapsedSections.ts`: one
 * `slock:sidebarCollapsed:<userId>:<section>` entry per section, read as `"true" === collapsed`.
 * It is per user, not per server. A custom section is stored by its server id, so renaming or
 * reordering it keeps the choice.
 */
@RaftCoreInternalApi interface RaftHomeSectionCollapseStore {
    fun isCollapsed(section: String): Boolean
    fun setCollapsed(section: String, collapsed: Boolean)
}

/** Web `STORAGE_SECTION_IDS`. */
@RaftCoreInternalApi object RaftHomeSectionCollapseKey {
    const val Pinned = "pinned"
    const val JointChannels = "joint-channels"
    const val Channels = "channels"
    const val DirectMessages = "direct-messages"

    fun custom(sectionId: String): String = "custom:$sectionId"
}

@RaftCoreInternalApi class KeyValueRaftHomeSectionCollapseStore(
    private val store: SharedPreferenceStore,
    userId: String,
) : RaftHomeSectionCollapseStore {
    private val user = userId.trim()

    override fun isCollapsed(section: String): Boolean {
        val key = storageKey(section) ?: return false
        return runCatching { store.getString(key) == "true" }.getOrDefault(false)
    }

    override fun setCollapsed(section: String, collapsed: Boolean) {
        val key = storageKey(section) ?: return
        runCatching { store.putString(key, collapsed.toString()) }
    }

    private fun storageKey(section: String): String? =
        if (user.isEmpty()) null else "slock:sidebarCollapsed:$user:$section"
}
