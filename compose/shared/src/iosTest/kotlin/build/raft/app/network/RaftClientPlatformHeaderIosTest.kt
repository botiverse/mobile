package build.raft.app.network

import build.raft.app.network.RaftClientPlatformHeaderProbe.ClientHeaders
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * botiverse/slock `signupClientPlatform` reads `X-Raft-Client-Platform: ios` as the iOS app; the
 * signed-in devices list (`GET /api/me/sessions`) shows it with `X-Raft-Client-Version`, the version name.
 * Sign-in and token refresh carry both: those requests are what stamp the session.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RaftClientPlatformHeaderIosTest {
    @Test
    fun apiRequestsNameTheIosAppAndItsVersion() = runTest {
        // Inject the test scheduler's dispatcher instead of Dispatchers.Default
        // (DarwinGlobalQueueDispatcher): earlier WKWebView iosTests leave BrowserEngineKit tasks
        // blocked in LaunchServices inside the headless `simctl spawn test.kexe` process, starving
        // GCD global queues on the 3-vCPU CI simulator (#proj-mobile:#513).
        val byPath =
            RaftClientPlatformHeaderProbe.clientHeadersByPath(
                dispatcher = UnconfinedTestDispatcher(testScheduler),
            )

        assertEquals(RaftClientPlatformHeaderProbe.expectedPaths, byPath.keys)
        assertEquals(
            RaftClientPlatformHeaderProbe.expectedPaths.associateWith {
                ClientHeaders(platform = "ios", version = RaftClientPlatformHeaderProbe.VERSION_NAME)
            },
            byPath,
        )
    }
}
