package build.raft.app.components

import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS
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

/**
 * #proj-mobile:#678: iOS/iPadOS CMP native text input (`usingNativeTextInput(true)`) is gated
 * behind default-OFF `mobile_ios_native_text_input_v0` with process-local Diagnostics ForceOn/ForceOff.
 */
class RaftAppNativeTextInputTest {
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
                    """{"evaluations":[{"key":"$MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY","enabled":$enabled}]}"""
                }
            )
        )

    private fun flagOn(flags: SharedServerFeatureFlags?, serverId: String = server.value): Boolean =
        resolveRaftIosNativeTextInputFlag(serverFeatureFlags = flags, registry = registry, serverId = serverId)

    @Test
    fun keyIsRegisteredDefaultOffNonLastKnownAndLocallyOverridable() {
        assertEquals("mobile_ios_native_text_input_v0", MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertTrue(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY in registry.supportedKeys)
    }

    @Test
    fun unknownOrMissingFlagStaysOff() = runBlocking {
        assertFalse(flagOn(null))
        assertFalse(flagOn(flags(true), serverId = " "))
        assertFalse(flagOn(flags(true)))
        val missing = flags(null)
        missing.prefetch(server)
        assertFalse(flagOn(missing))
        val off = flags(false)
        off.prefetch(server)
        assertFalse(flagOn(off))
    }

    @Test
    fun serverFlagTurnsItOnPerServer() = runBlocking {
        val on = flags(true)
        on.prefetch(server)
        assertTrue(flagOn(on))
        assertFalse(flagOn(on, serverId = "s2"))
    }

    @Test
    fun diagnosticsOverrideWinsWhenEntitledAndIsIgnoredWhenNotEntitled() = runBlocking {
        val serverOff = flags(false)
        serverOff.prefetch(server)
        val serverOn = flags(true)
        serverOn.prefetch(server)

        // Not entitled: local override cannot be applied and server value decides.
        registry.configureEntitlement(false)
        registry.setMode(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertFalse(flagOn(serverOff))
        assertTrue(flagOn(serverOn))

        // Entitled: ForceOn / ForceOff override server evaluation; Server restores server value.
        registry.configureEntitlement(true)
        registry.setMode(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertTrue(flagOn(serverOff))
        registry.setMode(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        assertFalse(flagOn(serverOn))
        registry.setMode(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server)
        assertFalse(flagOn(serverOff))
        assertTrue(flagOn(serverOn))
    }

    @Test
    fun readingTheFlagNeverBumpsItsRevision() = runBlocking {
        registry.configureEntitlement(true)
        val serverOff = flags(false)
        serverOff.prefetch(server)
        val revision = registry.revisionFor(MOBILE_IOS_NATIVE_TEXT_INPUT_FEATURE_FLAG_KEY)
        val before = revision.value
        repeat(3) {
            flagOn(serverOff)
            flagOn(serverOff, serverId = "")
            recordRaftIosNativeTextInputFlagDecision(serverOff, registry, environmentId = "", accountId = "", serverId = "")
        }
        assertEquals(before, revision.value)
        recordRaftIosNativeTextInputFlagDecision(serverOff, registry, "https://api.example/", "account-a", server.value)
        val recorded = revision.value
        recordRaftIosNativeTextInputFlagDecision(serverOff, registry, "https://api.example/", "account-a", server.value)
        assertEquals(recorded, revision.value)
    }
}
