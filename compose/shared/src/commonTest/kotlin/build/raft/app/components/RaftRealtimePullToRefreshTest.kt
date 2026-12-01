package build.raft.app.components

import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** #proj-mobile:#501: the flag that turns pull-to-refresh off on realtime pages, default off. */
class RaftRealtimePullToRefreshTest {
    private var now = 1_000L
    private val registry = DiagnosticFeatureFlagOverrideRegistry({ now }, ReadStateV1DiagnosticOverrideController { now })
    private val server = ServerId("s1")

    private class FakeApi(private val body: String) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = body)
    }

    private fun flags(enabled: Boolean?): SharedServerFeatureFlags =
        SharedServerFeatureFlags(
            FakeApi(
                if (enabled == null) {
                    """{"evaluations":[]}"""
                } else {
                    """{"evaluations":[{"key":"$MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY","enabled":$enabled}]}"""
                }
            )
        )

    private fun off(flags: SharedServerFeatureFlags?, serverId: String = server.value): Boolean =
        resolveRaftRealtimePullToRefreshOff(
            serverFeatureFlags = flags,
            registry = registry,
            environmentId = "https://api.example/",
            accountId = "account-a",
            serverId = serverId,
        )

    @Test
    fun keyIsRegisteredDefaultOffAndLocallyOverridable() {
        assertEquals("mobile_realtime_pull_refresh_off_v0", MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertTrue(MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY in registry.supportedKeys)
    }

    @Test
    fun unknownOrMissingFlagKeepsPullToRefresh() = runBlocking {
        assertFalse(off(null))
        assertFalse(off(flags(true), serverId = " "))
        val unresolved = flags(true)
        assertFalse(off(unresolved)) // not evaluated yet
        val missing = flags(null)
        missing.prefetch(server)
        assertFalse(off(missing)) // absent from the evaluation
    }

    @Test
    fun serverFlagTurnsPullToRefreshOffOnlyWhenOn() = runBlocking {
        val on = flags(true)
        on.prefetch(server)
        assertTrue(off(on))
        assertFalse(off(on, serverId = "s2")) // per server
        val offFlag = flags(false)
        offFlag.prefetch(server)
        assertFalse(off(offFlag))
    }

    @Test
    fun diagnosticsOverrideWinsWhenEntitled() = runBlocking {
        registry.configureEntitlement(true)
        val serverOff = flags(false)
        serverOff.prefetch(server)
        registry.setMode(MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertTrue(off(serverOff))
        val serverOn = flags(true)
        serverOn.prefetch(server)
        registry.setMode(MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        assertFalse(off(serverOn))
        registry.setMode(MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server)
        assertTrue(off(serverOn))
    }
}
