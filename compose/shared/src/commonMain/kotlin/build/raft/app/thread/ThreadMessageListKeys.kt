package build.raft.app.thread

/**
 * The LazyColumn keys of one thread list's message rows, aligned with the messages they were built
 * for (forward, oldest-first order), and the message id behind each key.
 */
internal class ThreadMessageListKeys(
    private val keys: List<String>,
    val messageIdByKey: Map<String, String>,
    /** Rows whose key is not the one their current fields give ([messageListItemKey]): re-keys held off. */
    val heldKeyRows: Int = 0,
) {
    val size: Int
        get() = keys.size

    /** The key of the message at forward index [index]. */
    fun keyAt(index: Int): String = keys[index]

    companion object {
        val Empty = ThreadMessageListKeys(emptyList(), emptyMap())
    }
}

/**
 * Stable message-row identity for one thread list instance (#proj-mobile:#601).
 *
 * A row's default key ([messageListItemKey]) is its `randomId` when it has one, else its id. The
 * same message does not always arrive with the same fields: a `sync:resume` row never carries
 * `randomId` (RealtimeEventMapper), activity-seed and preview stubs have none either, and the
 * network page that replaces them does. Keyed by the default alone, that message changed key in
 * place: LazyColumn disposed the row and composed a new one (media, cards and markdown measured
 * again), and when every visible row flipped at once the open trace saw a full-viewport
 * `content_mutation:replace` although nothing moved.
 *
 * The registry remembers, per list instance, the key each message was first shown with, under
 * both of its aliases (id and randomId). A later copy of the message that has either alias gets
 * that key back, whatever fields it carries now. Lookup is id first, then randomId, so:
 * - a resume row (id only) later re-delivered with its randomId keeps its id key, and the reverse;
 * - a local pending row replaced by its server echo (new id, same randomId) keeps the pending
 *   row's key, as the default key already did.
 *
 * Keys stay unique within one list: a key already taken by an earlier row of the same list falls
 * back to the default key, then to an id key, then to an index-suffixed id key (LazyColumn throws
 * on a repeated key). [withUniqueMessageListKeys] has already dropped rows whose default keys repeat.
 *
 * Not thread-safe: read from composition only (one list instance, the main thread).
 */
internal class ThreadMessageListKeyRegistry(
    private val maxAliases: Int = ThreadMessageListKeyRegistryMaxAliases,
) {
    // alias ("id:<id>" / "rid:<randomId>") -> key; insertion order is the eviction order.
    private val keyByAlias = LinkedHashMap<String, String>()

    fun keysFor(messages: List<RaftThreadMessageItem>): ThreadMessageListKeys {
        if (messages.isEmpty()) return ThreadMessageListKeys.Empty
        val duplicateRandomIds = messages.threadDuplicateRandomIds()
        val keys = ArrayList<String>(messages.size)
        val used = HashSet<String>(messages.size * 2)
        val messageIdByKey = HashMap<String, String>(messages.size * 2)
        var held = 0
        messages.forEachIndexed { index, message ->
            val defaultKey = message.messageListItemKey(duplicateRandomIds)
            val cleanRandomId = message.randomId?.trim()?.takeIf { it.isNotBlank() }
            // A repeated randomId names two rows (a pending row beside its echo): it identifies neither.
            val randomAlias = cleanRandomId?.takeIf { it !in duplicateRandomIds }?.let { "$RandomAliasPrefix$it" }
            val idAlias = "$IdAliasPrefix${message.id}"
            val remembered = keyByAlias[idAlias] ?: randomAlias?.let(keyByAlias::get)
            val key =
                when {
                    remembered != null && remembered !in used -> remembered
                    defaultKey !in used -> defaultKey
                    "$ThreadMessageListItemKeyPrefix${message.id}" !in used -> "$ThreadMessageListItemKeyPrefix${message.id}"
                    else -> "$ThreadMessageListItemKeyPrefix${message.id}#$index"
                }
            if (remembered != null && key == remembered && key != defaultKey) held += 1
            used += key
            keys += key
            messageIdByKey[key] = message.id
            record(idAlias, key)
            randomAlias?.let { record(it, key) }
        }
        return ThreadMessageListKeys(keys, messageIdByKey, held)
    }

    private fun record(alias: String, key: String) {
        if (keyByAlias[alias] == key) return
        keyByAlias.remove(alias)
        keyByAlias[alias] = key
        while (keyByAlias.size > maxAliases) {
            val eldest = keyByAlias.keys.iterator()
            eldest.next()
            eldest.remove()
        }
    }

    private companion object {
        const val IdAliasPrefix = "id:"
        const val RandomAliasPrefix = "rid:"
    }
}

/** Aliases one list remembers (two per message): far more rows than a thread list pages in. */
internal const val ThreadMessageListKeyRegistryMaxAliases = 8_192

internal const val ThreadMessageListItemKeyPrefix = "thread-page:"
