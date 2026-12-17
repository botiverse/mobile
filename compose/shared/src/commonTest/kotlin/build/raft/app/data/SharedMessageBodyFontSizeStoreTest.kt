package build.raft.app.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SharedMessageBodyFontSizeStoreTest {
    @AfterTest
    fun tearDown() {
        RaftAppFontSizeRuntime.resetForTest(null)
    }

    @Test
    fun defaultsToMediumAndMultipliersMatchTiers() {
        assertEquals(RaftAppFontScaleMedium, raftAppFontScaleMultiplier("md"))
        assertEquals(1.0f, raftAppFontScaleMultiplier("md"))
        assertEquals(1.0f, raftAppFontScaleMultiplier(null))
        assertEquals(1.0f, raftAppFontScaleMultiplier("unknown"))
        assertTrue(raftAppFontScaleMultiplier("sm") < 1.0f)
        assertEquals(RaftAppFontScaleSmall, raftAppFontScaleMultiplier("sm"))
        assertTrue(raftAppFontScaleMultiplier("lg") > 1.0f)
        assertEquals(RaftAppFontScaleLarge, raftAppFontScaleMultiplier("lg"))
    }

    @Test
    fun localSelectionPersistsDeviceWideAcrossAccountsWithoutServerSync() = runBlocking {
        val disk = InMemoryRaftKeyValueStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = SharedMessageBodyFontSizeStore(scope = scope, localStore = AppFontSizeLocalStore(disk))

        assertEquals("md", store.state.value.selectedKey("env|user-1"))
        assertEquals("md", store.state.value.selectedKey("env|user-2"))

        store.select("lg")
        assertEquals("lg", store.state.value.selectedKey("env|user-1"))
        assertEquals("lg", store.state.value.selectedKey("env|user-2"))
        assertEquals("lg", disk.getString(RaftAppFontSizeStorageKey))
        scope.cancel()

        // Cold restart reads the single device-wide key regardless of active account.
        val restartScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val restarted = SharedMessageBodyFontSizeStore(scope = restartScope, localStore = AppFontSizeLocalStore(disk))
        assertEquals("lg", restarted.state.value.selectedKey("env|user-1"))
        assertEquals("lg", restarted.state.value.selectedKey("env|other-user"))
        restartScope.cancel()
    }

    @Test
    fun serverLoadAndAuthoritativeSnapshotNeverOverwriteLocalFontSize() = runBlocking {
        val disk = InMemoryRaftKeyValueStore()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = SharedMessageBodyFontSizeStore(scope = scope, localStore = AppFontSizeLocalStore(disk))
        store.select("sm")

        var serverCalls = 0
        store.ensureLoaded("env|user-1") {
            serverCalls += 1
            DataResult.Content("lg".toSettingsAppearanceSnapshot())
        }
        store.acceptAuthoritative("env|user-1", "lg".toSettingsAppearanceSnapshot())

        assertEquals(0, serverCalls, "ensureLoaded must never query the server for font size")
        assertEquals("sm", store.state.value.selectedKey("env|user-1"))
        assertEquals("sm", disk.getString(RaftAppFontSizeStorageKey))
        scope.cancel()
    }

    @Test
    fun migratesLegacyLastKnownLocalValueOnceWhenDeviceKeyUnset() = runBlocking {
        val disk = InMemoryRaftKeyValueStore()
        MessageBodyFontSizeLastKnownStore(disk).write("env|user-1", "lg")
        assertEquals(null, disk.getString(RaftAppFontSizeStorageKey))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store =
            SharedMessageBodyFontSizeStore(
                scope = scope,
                lastKnown = MessageBodyFontSizeLastKnownStore(disk),
            )
        assertEquals("lg", store.state.value.selectedKey("env|user-1"), "seeds from legacy local last-known value")
        assertEquals("lg", store.state.value.selectedKey("env|user-2"), "migrated value is device-wide")
        assertEquals("lg", disk.getString(RaftAppFontSizeStorageKey), "persists into new device-wide key")

        // Subsequent explicit local change takes precedence over legacy key on restart.
        store.select("sm")
        scope.cancel()

        val restartScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val restarted =
            SharedMessageBodyFontSizeStore(
                scope = restartScope,
                lastKnown = MessageBodyFontSizeLastKnownStore(disk),
            )
        assertEquals("sm", restarted.state.value.selectedKey("env|user-1"))
        restartScope.cancel()
    }

    @Test
    fun runtimeMigratesLegacyValueAndPersistsLocalChanges() {
        val disk = InMemoryRaftKeyValueStore()
        MessageBodyFontSizeLastKnownStore(disk).write("env|user-1", "sm")
        RaftAppFontSizeRuntime.resetForTest(disk)

        assertEquals("sm", RaftAppFontSizeRuntime.selectedKey)
        assertEquals(RaftAppFontScaleSmall, RaftAppFontSizeRuntime.fontScaleMultiplier)
        assertEquals("sm", disk.getString(RaftAppFontSizeStorageKey))

        RaftAppFontSizeRuntime.select("lg")
        assertEquals("lg", RaftAppFontSizeRuntime.selectedKey)
        assertEquals(RaftAppFontScaleLarge, RaftAppFontSizeRuntime.fontScaleMultiplier)
        assertEquals("lg", disk.getString(RaftAppFontSizeStorageKey))
        assertFalse(RaftAppFontSizeRuntime.fontScaleMultiplier == RaftAppFontScaleMedium)
    }
}
