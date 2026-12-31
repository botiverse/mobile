package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * How the Computers page shows its list on this device, kept like the List / Cards choice
 * ([ComputersRackView]): the grouping (web `store/computersRackFilterPreference.ts`
 * `raft_computers_rack_group`) and the sort (web `store/computersRackSortPreference.ts`
 * `raft_computers_rack_sort`). Per device, not per account or server. The search and the Status
 * and Runtime filters are what someone looks for now, so they are never stored (see
 * `RaftComputersRackToolbarStore`).
 */

/** Web `ComputersRackGroupBy`, in the menu's order (`COMPUTERS_RACK_GROUP_BYS`: whose, none, prefix, provider). */
@RaftCoreInternalApi enum class ComputersRackGroupBy(val storageKey: String) {
    Whose("whose"),
    None("none"),
    Prefix("prefix"),
    Provider("provider");

    companion object {
        /** Web `DEFAULT_COMPUTERS_RACK_GROUP_BY` (slock #20326): whose computer, until the person picks another. */
        val Default: ComputersRackGroupBy = Whose

        /** Web `readStoredGroup`: one of the choices, else [Default]. */
        fun fromStorageKey(value: String?): ComputersRackGroupBy = entries.firstOrNull { it.storageKey == value } ?: Default
    }
}

/** Web `ComputersRackSortDirection`. */
@RaftCoreInternalApi enum class ComputersRackSortDirection(val wire: String) {
    Asc("asc"),
    Desc("desc"),
}

/** Web `ComputersRackSortKey`: `name`, `disk`, `memory` or `remaining:<provider>`. */
@RaftCoreInternalApi sealed interface ComputersRackSortKey {
    val wire: String

    data object Name : ComputersRackSortKey {
        override val wire = "name"
    }

    data object Disk : ComputersRackSortKey {
        override val wire = "disk"
    }

    data object Memory : ComputersRackSortKey {
        override val wire = "memory"
    }

    /** What [provider]'s accounts have left (web `remainingSortKey`). */
    data class Remaining(val provider: RuntimeAccountUsageProvider) : ComputersRackSortKey {
        override val wire: String get() = "remaining:${provider.wire}"
    }

    companion object {
        /** Web `isSortKey`: one of the keys this build knows, else null. */
        fun fromWire(value: String?): ComputersRackSortKey? =
            when (value) {
                Name.wire -> Name
                Disk.wire -> Disk
                Memory.wire -> Memory
                else -> RuntimeAccountUsageProvider.entries.firstOrNull { value == "remaining:${it.wire}" }?.let(::Remaining)
            }
    }
}

/** Web `ComputersRackSort`. */
@RaftCoreInternalApi data class ComputersRackSort(val key: ComputersRackSortKey, val direction: ComputersRackSortDirection)

private val rackSortJson = Json { ignoreUnknownKeys = true }

/** Web `JSON.stringify(sort)`: `{"key":"disk","direction":"asc"}`. */
@RaftCoreInternalApi fun ComputersRackSort.toStorageValue(): String =
    buildJsonObject {
        put("key", key.wire)
        put("direction", direction.wire)
    }.toString()

/** Web `computersRackSortPreference.ts` `parse`: an old, hand-edited or unknown value reads as no sort (null). */
@RaftCoreInternalApi fun parseComputersRackSort(raw: String?): ComputersRackSort? {
    if (raw.isNullOrEmpty()) return null
    val value = runCatching { rackSortJson.parseToJsonElement(raw) }.getOrNull() as? JsonObject ?: return null
    val key = ComputersRackSortKey.fromWire((value["key"] as? JsonPrimitive)?.takeIf { it.isString }?.content) ?: return null
    val direction =
        ComputersRackSortDirection.entries.firstOrNull {
            it.wire == (value["direction"] as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.content
        } ?: return null
    return ComputersRackSort(key, direction)
}

/**
 * The Computers page's stored choices: Group, Sort and (through [KeyValueComputersRackViewPreferenceRepository],
 * the same key the page already uses) View. Storage that fails to read reads as the defaults;
 * storage that fails to write keeps the choice for this session only (the toolbar store holds it).
 */
@RaftCoreInternalApi class KeyValueComputersRackPreferenceRepository(
    private val store: SharedPreferenceStore,
) : ComputersRackViewPreferenceRepository by KeyValueComputersRackViewPreferenceRepository(store) {
    fun readGroupBy(): ComputersRackGroupBy =
        ComputersRackGroupBy.fromStorageKey(runCatching { store.getString(KEY_GROUP) }.getOrNull())

    fun writeGroupBy(groupBy: ComputersRackGroupBy) {
        runCatching { store.putString(KEY_GROUP, groupBy.storageKey) }
    }

    /**
     * The stored sort, or null for the default: no sort, Mine first (`raftRackEffectiveSort`). A
     * sort someone chose before Mine first became the default (Name A to Z included) is kept as is.
     */
    fun readSort(): ComputersRackSort? = parseComputersRackSort(runCatching { store.getString(KEY_SORT) }.getOrNull())

    /** Keeps [sort]; null (Mine first) forgets the choice (web `writeComputersRackSort(null)`). */
    fun writeSort(sort: ComputersRackSort?) {
        runCatching { store.putString(KEY_SORT, sort?.toStorageValue()) }
    }

    @RaftCoreInternalApi companion object {
        const val KEY_GROUP = "computers:rackGroup"
        const val KEY_SORT = "computers:rackSort"
    }
}
