package build.raft.app

import build.raft.app.data.RaftStoreThreading
import build.raft.app.data.raftStoreState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Verifies the iOS Debug-only `SlockKuiklyVerify` store-threading violation handler wiring
 * (`#wg-mobile-sync:#532`):
 * - Disabled (`debugBuild = false`) clears/omits the handler so Release builds pay zero overhead.
 * - Enabled (`debugBuild = true`) installs `RaftStoreThreading.violationHandler` idempotently and
 *   reports both `store_write_off_dispatcher` and `blocking_call_on_store_dispatcher`.
 */
class RaftIosDebugStoreThreadingVerificationIosTest {
    @BeforeTest
    fun setUp() {
        RaftIosHostHooks.installDebugStoreThreadingVerification(debugBuild = false)
    }

    @AfterTest
    fun tearDown() {
        RaftIosHostHooks.installDebugStoreThreadingVerification(debugBuild = false)
    }

    @Test
    fun releaseModeKeepsViolationHandlerNull() {
        RaftIosHostHooks.installDebugStoreThreadingVerification(debugBuild = false)
        assertNull(RaftStoreThreading.violationHandler)
    }

    @Test
    fun debugModeInstallsHandlerIdempotentlyAndDetectsBothViolationKinds() {
        RaftIosHostHooks.installDebugStoreThreadingVerification(debugBuild = true)
        val installed = RaftStoreThreading.violationHandler
        assertNotNull(installed)

        // Second call is idempotent and keeps the installed handler.
        RaftIosHostHooks.installDebugStoreThreadingVerification(debugBuild = true)
        assertEquals(installed, RaftStoreThreading.violationHandler)

        // Verify the violation string formats on iOS for both violation kinds.
        val recorded = mutableListOf<String>()
        RaftStoreThreading.installViolationHandler { violation -> recorded += violation.toString() }
        val state = raftStoreState(0, store = "TestIosStore")
        state.value = 1
        assertTrue(
            recorded.any { it.startsWith("store_write_off_dispatcher store=TestIosStore thread=") },
            "expected store_write_off_dispatcher violation, got $recorded",
        )

        runBlocking {
            withContext(RaftStoreThreading.dispatcher) {
                RaftStoreThreading.checkNotOnStoreDispatcher("sqlite_ios_blocking")
            }
        }
        assertTrue(
            recorded.any { it.startsWith("blocking_call_on_store_dispatcher operation=sqlite_ios_blocking thread=") },
            "expected blocking_call_on_store_dispatcher violation, got $recorded",
        )

        // Turning off clears the handler cleanly.
        RaftIosHostHooks.installDebugStoreThreadingVerification(debugBuild = false)
        assertNull(RaftStoreThreading.violationHandler)
    }
}
