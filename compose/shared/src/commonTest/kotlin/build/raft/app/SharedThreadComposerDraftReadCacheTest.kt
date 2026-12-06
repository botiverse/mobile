package build.raft.app

import build.raft.app.data.SharedPreferenceStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedThreadComposerDraftReadCacheTest {
    private val accountA = SharedThreadComposerDraftAccount("https://api.raft.build", "user-a")
    private val accountB = SharedThreadComposerDraftAccount("https://api.raft.build", "user-b")

    private class CountingStore : SharedPreferenceStore {
        private val data = LinkedHashMap<String, String>()
        var readCount: Int = 0
            private set
        var readKeys = mutableListOf<String>()
        var failNextPutKey: String? = null

        fun resetReadCounters() {
            readCount = 0
            readKeys.clear()
        }

        fun setRaw(key: String, value: String?) {
            if (value == null) data.remove(key) else data[key] = value
        }

        override fun getString(key: String): String? {
            readCount += 1
            readKeys += key
            return data[key]
        }

        override fun putString(key: String, value: String?) {
            if (failNextPutKey == key) {
                failNextPutKey = null
                throw IllegalStateException("simulated write failure for $key")
            }
            if (value == null) data.remove(key) else data[key] = value
        }
    }

    @Test
    fun readWithReplyFallbackSkipsUnrelatedActiveDraftRows() {
        val base = CountingStore()
        val persistence = SharedThreadComposerDraftPersistence(base)

        for (i in 1..5) {
            persistence.save(
                key = "send=unrelated-$i|parent=_|mention=unrelated-$i",
                text = "draft $i",
                asTask = false,
            )
        }
        val siblingKey = "send=thread-9|parent=parent-9|mention=channel-9"
        persistence.save(
            key = siblingKey,
            text = "reply draft",
            asTask = false,
        )

        // Opening a channel with no draft and no matching sibling must NOT touch unrelated drafts.
        base.resetReadCounters()
        val missing = persistence.readWithReplyFallback("send=target-channel|parent=_|mention=target-channel")
        assertNull(missing)
        assertEquals(
            2,
            base.readCount,
            "expected only target textKey + active index read, got keys=${base.readKeys}",
        )
        assertTrue(
            base.readKeys.none { it.contains("unrelated-") || it.contains("thread-9") },
            "unrelated draft rows must not be read: ${base.readKeys}",
        )

        // Opening the reply thread with the matching sibling still resolves the fallback draft
        // without reading the 5 unrelated channel drafts.
        base.resetReadCounters()
        val fallback = persistence.readWithReplyFallback("send=channel-9|parent=parent-9|mention=channel-9")
        assertNotNull(fallback)
        assertEquals(siblingKey, fallback.first)
        assertEquals("reply draft", fallback.second.text)
        assertTrue(
            base.readKeys.none { it.contains("unrelated-") },
            "unrelated drafts must not be read during sibling fallback: ${base.readKeys}",
        )
    }

    @Test
    fun accountStoreCachesReadsInMemoryAndClearsOnRebindAndFailedWrite() {
        val base = CountingStore()
        var live: SharedThreadComposerDraftAccount? = accountA
        val store = SharedThreadComposerDraftAccountStore(base, liveAccount = { live })
        val key = "${SharedThreadComposerDraftPersistence.DraftStoragePrefix}send=ch-1|parent=_|mention=ch-1:text"

        // First read populates the cache (binds accountA + checks legacy index once + reads scoped key).
        assertNull(store.getString(key))
        base.resetReadCounters()

        // Repeated read of the same key (even null) hits RAM with 0 base reads.
        assertNull(store.getString(key))
        assertEquals(0, base.readCount)

        // Writing through putString updates the RAM cache so the next read hits RAM.
        store.putString(key, "hello")
        base.resetReadCounters()
        assertEquals("hello", store.getString(key))
        assertEquals(0, base.readCount)

        // Rebinding to another account clears the cache and isolates reads.
        live = accountB
        store.rebind(accountB)
        base.resetReadCounters()
        assertNull(store.getString(key))
        assertTrue(base.readCount > 0, "first read after rebind must query base store")

        // Rebinding back to accountA re-reads from base store and recovers the persisted draft.
        live = accountA
        store.rebind(accountA)
        base.resetReadCounters()
        assertEquals("hello", store.getString(key))
        assertTrue(base.readCount > 0, "first read after rebind back must query base store")

        // A failed base.putString evicts the cache entry rather than leaving stale data cached.
        val scopedKey = SharedThreadComposerDraftAccountKeys.scopedKey(accountA, key)
        base.failNextPutKey = scopedKey
        assertFailsWith<IllegalStateException> {
            store.putString(key, "should-fail")
        }
        base.setRaw(scopedKey, "recovered")
        base.resetReadCounters()
        assertEquals("recovered", store.getString(key))
        assertEquals(1, base.readCount)
    }
}
