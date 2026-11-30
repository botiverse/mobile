package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/*
 * Persisted sort choice for the Move Agent dialog's target computer list
 * (web `targetOrder.ts` `SORT_STORAGE_KEY = "raft_move_target_sort"`, botiverse/slock #17635).
 * Per device, not per account or server.
 */

/** Web `TargetSort`: order of target computers within each group. */
@RaftCoreInternalApi enum class AgentMigrationTargetSort(val storageKey: String) {
    Recommended("recommended"),
    Usage("usage"),
    Agents("agents"),
    Name("name");

    companion object {
        val Default: AgentMigrationTargetSort = Recommended

        fun fromStorageKey(value: String?): AgentMigrationTargetSort =
            entries.firstOrNull { it.storageKey == value } ?: Default
    }
}

@RaftCoreInternalApi class KeyValueAgentMigrationTargetPreferenceRepository(
    private val store: SharedPreferenceStore,
) {
    fun readSort(): AgentMigrationTargetSort =
        AgentMigrationTargetSort.fromStorageKey(runCatching { store.getString(KEY_SORT) }.getOrNull())

    fun writeSort(sort: AgentMigrationTargetSort) {
        runCatching { store.putString(KEY_SORT, sort.storageKey) }
    }

    @RaftCoreInternalApi companion object {
        const val KEY_SORT = "raft_move_target_sort"
    }
}
