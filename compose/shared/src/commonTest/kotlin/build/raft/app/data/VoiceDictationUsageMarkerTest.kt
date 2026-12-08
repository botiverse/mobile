@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * Unit tests for [VoiceDictationUsageMarkerRepository] (`#wg-live:#69`, parity with Web
 * `voiceDictationUsageMarker.ts`).
 */
class VoiceDictationUsageMarkerTest {
    private class CountingPreferenceStore(
        initial: Map<String, String> = emptyMap(),
        private val throwOnRead: Boolean = false,
        private val throwOnWrite: Boolean = false,
    ) : SharedPreferenceStore {
        val data = initial.toMutableMap()
        var readCalls = 0
        var writeCalls = 0

        override fun getString(key: String): String? {
            readCalls += 1
            if (throwOnRead) throw IllegalStateException("storage read disabled")
            return data[key]
        }

        override fun putString(key: String, value: String?) {
            writeCalls += 1
            if (throwOnWrite) throw IllegalStateException("storage write disabled")
            if (value == null) {
                data.remove(key)
            } else {
                data[key] = value
            }
        }
    }

    @Test
    fun unusedStoreReturnsFalseAndMarksAsyncOffMainThreadWithoutPii() = runTest {
        assertEquals("raft:voice-dictation:used:v1", VOICE_DICTATION_USED_STORAGE_KEY)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = CountingPreferenceStore()
        val repo =
            VoiceDictationUsageMarkerRepository(
                storeProvider = { store },
                ioDispatcher = dispatcher,
                persistScope = backgroundScope,
            )

        assertFalse(repo.hasUsedCached())
        assertFalse(repo.hasUsedFlow.value)
        assertFalse(repo.ensureLoaded())
        assertEquals(1, store.readCalls)
        // Cached after first hydration: second read does not touch storage.
        assertFalse(repo.ensureLoaded())
        assertEquals(1, store.readCalls)

        // markUsed updates in-memory state immediately and dispatches persistence off main thread.
        assertTrue(repo.markUsed())
        assertTrue(repo.hasUsedCached())
        assertTrue(repo.hasUsedFlow.value)
        assertEquals(0, store.writeCalls, "markUsed must not write synchronously on caller thread")

        advanceUntilIdle()
        assertEquals(1, store.writeCalls)
        assertEquals(mapOf(VOICE_DICTATION_USED_STORAGE_KEY to "1"), store.data)

        // Repeat markUsed is a no-op with no extra disk writes.
        assertFalse(repo.markUsed())
        advanceUntilIdle()
        assertEquals(1, store.writeCalls)
    }

    @Test
    fun persistedMarkerSurvivesFreshRepositoryAndCachesRead() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = CountingPreferenceStore(initial = mapOf(VOICE_DICTATION_USED_STORAGE_KEY to "1"))
        val repo =
            VoiceDictationUsageMarkerRepository(
                storeProvider = { store },
                ioDispatcher = dispatcher,
                persistScope = backgroundScope,
            )

        assertFalse(repo.hasUsedCached(), "cold instance must not block constructor on disk read")
        assertTrue(repo.ensureLoaded())
        assertTrue(repo.hasUsedCached())
        assertTrue(repo.hasUsedFlow.value)
        assertEquals(1, store.readCalls)

        assertTrue(repo.ensureLoaded())
        assertEquals(1, store.readCalls)

        repo.clearForTests()
        assertFalse(repo.hasUsedCached())
        assertFalse(repo.hasUsedFlow.value)
        assertNull(store.data[VOICE_DICTATION_USED_STORAGE_KEY])
    }

    @Test
    fun missingThrowingOrUnexpectedValuesFailClosedWithoutThrowing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        // 1. Unavailable store (`null`): fails closed to false, keeps in-memory fallback on markUsed.
        val missingRepo =
            VoiceDictationUsageMarkerRepository(
                storeProvider = { null },
                ioDispatcher = dispatcher,
                persistScope = backgroundScope,
            )
        assertFalse(missingRepo.ensureLoaded())
        assertTrue(missingRepo.markUsed())
        advanceUntilIdle()
        assertTrue(missingRepo.hasUsedCached())
        assertTrue(missingRepo.ensureLoaded())

        // 2. Throwing store: fails closed on read, never throws on write, keeps in-memory fallback.
        val throwingStore = CountingPreferenceStore(throwOnRead = true, throwOnWrite = true)
        val throwingRepo =
            VoiceDictationUsageMarkerRepository(
                storeProvider = { throwingStore },
                ioDispatcher = dispatcher,
                persistScope = backgroundScope,
            )
        assertFalse(throwingRepo.ensureLoaded())
        assertTrue(throwingRepo.markUsed())
        advanceUntilIdle()
        assertTrue(throwingRepo.hasUsedCached())
        assertTrue(throwingRepo.ensureLoaded())

        // 3. Unexpected stored values fail closed (strictly requires "1").
        for (badValue in listOf("", "0", "true", "false", "yes", "2")) {
            val badStore = CountingPreferenceStore(initial = mapOf(VOICE_DICTATION_USED_STORAGE_KEY to badValue))
            val badRepo =
                VoiceDictationUsageMarkerRepository(
                    storeProvider = { badStore },
                    ioDispatcher = dispatcher,
                    persistScope = backgroundScope,
                )
            assertFalse(badRepo.ensureLoaded(), "value '$badValue' must fail closed to false")
        }
    }
}
