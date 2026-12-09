package build.raft.app.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #proj-mobile:#604: the provider clears the background prefetch queue on sign-out, an account / environment /
 * auth generation change and a server switch ([syncCorePrefetchClearSignals]), not on the first reading.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncCorePrefetchClearSignalsTest {
    @Test
    fun clearsOnEveryOwnerChangeButNotOnTheFirstReading() = runTest {
        val binding = MutableStateFlow<Any?>(Triple("prod", "account-1", 1L))
        val server = MutableStateFlow<String?>("server-1")
        var clears = 0
        backgroundScope.launch { syncCorePrefetchClearSignals(binding, server).collect { clears += 1 } }
        runCurrent()
        assertEquals(0, clears, "the first reading is the owner the queue starts under")

        server.value = "server-2"
        runCurrent()
        assertEquals(1, clears, "server switch")

        binding.value = Triple("prod", "account-1", 2L)
        runCurrent()
        assertEquals(2, clears, "auth generation change")

        binding.value = Triple("prod", "account-1", 2L)
        runCurrent()
        assertEquals(2, clears, "the same owner again is no change")

        binding.value = null
        runCurrent()
        assertEquals(3, clears, "sign-out")
    }

    @Test
    fun aSignedOutStartClears() = runTest {
        var clears = 0
        backgroundScope.launch {
            syncCorePrefetchClearSignals(MutableStateFlow<Any?>(null), MutableStateFlow<String?>(null)).collect { clears += 1 }
        }
        runCurrent()
        assertEquals(1, clears)
    }
}
