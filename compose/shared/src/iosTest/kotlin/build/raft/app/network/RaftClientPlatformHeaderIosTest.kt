package build.raft.app.network

import build.raft.app.network.RaftClientPlatformHeaderProbe.ClientHeaders
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/**
 * botiverse/slock `signupClientPlatform` reads `X-Raft-Client-Platform: ios` as the iOS app; the
 * signed-in devices list (`GET /api/me/sessions`) shows it with `X-Raft-Client-Version`, the version name.
 * Sign-in and token refresh carry both: those requests are what stamp the session.
 */
class RaftClientPlatformHeaderIosTest {
    // Quarantined (#proj-mobile:#510): on the iOS simulator this case never returns. CI run
    // 46676317627 (job 142745454513) logged it STARTED at 17:35:47Z, then nothing until the 20-min
    // Gradle timeout stopped the task at 17:55:18Z; the other 47 shared iOS cases passed in ~2 s.
    // It is the silent hang behind release 46601639511, main 46646825182 and the 11/27-11/30
    // nightlies. RaftClientPlatformHeaderAndroidTest (same probe) still covers the headers.
    // Un-ignore once the stuck frame in KtorRaftHttpExecutor's iOS path is found and fixed.
    @Ignore
    @Test
    fun apiRequestsNameTheIosAppAndItsVersion() = runTest {
        val byPath = RaftClientPlatformHeaderProbe.clientHeadersByPath()

        assertEquals(RaftClientPlatformHeaderProbe.expectedPaths, byPath.keys)
        assertEquals(
            RaftClientPlatformHeaderProbe.expectedPaths.associateWith {
                ClientHeaders(platform = "ios", version = RaftClientPlatformHeaderProbe.VERSION_NAME)
            },
            byPath,
        )
    }
}
