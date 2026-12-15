@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.app.data

import build.raft.app.model.ServerId
import build.raft.app.network.updateRaftProcessNetworkVisibility
import build.raft.dictation.core.DictationPermit
import build.raft.dictation.core.DictationPermitResult
import build.raft.dictation.core.DictationReusablePool
import build.raft.dictation.core.DictationSocketEvent
import build.raft.dictation.core.DictationStreamSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Shared-data tests for Dictation v3 reusable 1-hour tokens (`#wg-live:#62`, `#wg-live:#63`):
 * - Strict `{"v":2,"reusable":true}` permit request encoding & fail-closed parsing (`requireReusable`).
 * - `404 voice_dictation_reusable_disabled` refusal classification (distinct from `voice_dictation_disabled`).
 * - `VoiceDictationReusablePoolManager` collision-free scope keys & user/server/warm/global invalidation.
 * - `SharedServerFeatureFlags` registration of `dictation_reusable_permit_v0` & immediate flag-off eviction
 *   (without evicting on transient fetch failure).
 */
class VoiceDictationReusablePoolTest {
    private val validReusablePermitJson =
        """
        {
          "permit": "hv2.k1.reusable_secret_token_abc",
          "url": "wss://live.holt.botiverse.build/v1/stream",
          "expiresAt": "2026-12-06T20:00:00.000Z",
          "maxDurationSeconds": 600,
          "reusable": true,
          "ttlMs": 3600000,
          "clientPolicy": {
            "reusablePermit": true,
            "audioCodecs": ["opus", "pcm16"]
          },
          "quota": {
            "usedSeconds": 0,
            "limitSeconds": 7200,
            "remainingSeconds": 7200,
            "resetsAt": "2026-12-07T00:00:00.000Z"
          }
        }
        """.trimIndent()

    @AfterTest
    fun tearDown() {
        VoiceDictationReusablePoolRegistry.clearAll("test_teardown")
    }

    private class FakeCoreSocket : DictationStreamSocket {
        private val incoming = Channel<DictationSocketEvent>(Channel.UNLIMITED)
        override val events: Flow<DictationSocketEvent> = incoming.receiveAsFlow()
        var closed = false

        override suspend fun sendText(text: String): Boolean = !closed
        override suspend fun sendBinary(bytes: ByteArray): Boolean = !closed
        override suspend fun close(code: Int, reason: String) {
            closed = true
            incoming.close()
        }
    }

    @Test
    fun reusablePermitRequestBodyIsStrictAndParserFailsClosedWithoutReusableTrue() {
        val body =
            buildVoiceDictationV2PermitRequestBody(
                language = "zh-CN",
                channelId = "550e8400-e29b-41d4-a716-446655440000",
                draftBefore = "Draft before",
                draftAfter = "Draft after",
                contactHints = listOf("Tenny"),
                reusable = true,
            )
        val obj = Json.parseToJsonElement(body).jsonObject
        assertEquals(setOf("v", "reusable"), obj.keys)
        assertEquals(2, obj["v"]?.jsonPrimitive?.int)
        assertEquals(true, obj["reusable"]?.jsonPrimitive?.boolean)

        val parsed = assertNotNull(parseVoiceDictationV2Permit(validReusablePermitJson, requireReusable = true))
        assertTrue(parsed.reusable)
        assertEquals(3_600_000L, parsed.ttlMs)
        assertTrue(parsed.clientPolicy.reusablePermit)
        assertFalse(parsed.permit in parsed.toString(), "VoiceDictationV2Permit.toString() must redact raw token")

        // Fail closed when server omits `reusable: true` or sets `reusable: false`.
        val nonReusableJson = validReusablePermitJson.replace("\"reusable\": true,", "")
        assertNull(parseVoiceDictationV2Permit(nonReusableJson, requireReusable = true))
        val parsedSingleUse = assertNotNull(parseVoiceDictationV2Permit(nonReusableJson, requireReusable = false))
        assertFalse(parsedSingleUse.reusable)
    }

    @Test
    fun reusableDisabledRefusalIsClassifiedDistinctFromVoiceDictationDisabled() {
        val refusal =
            parseVoiceDictationV2PermitRefusal(
                HomeNetworkResponse(
                    code = 404,
                    bodyText = null,
                    errorBodyText = """{"code":"voice_dictation_reusable_disabled","error":"Reusable permits disabled"}""",
                ),
            )
        assertIs<VoiceDictationV2PermitFailure.Failed>(refusal)
        assertTrue(isVoiceDictationReusableDisabled(refusal))
        assertEquals(VOICE_DICTATION_REUSABLE_DISABLED_CODE, refusal.code)
        assertFalse(refusal is VoiceDictationV2PermitFailure.Disabled)
    }

    @Test
    fun poolManagerScopeKeysAreCollisionFreeAndSelectiveInvalidationWorks() = runTest {
        assertNotEquals(
            buildVoiceDictationReusableScopeKey("a:b", "c"),
            buildVoiceDictationReusableScopeKey("a", "b:c"),
        )

        val pool = DictationReusablePool(clock = { testScheduler.currentTime }, scope = backgroundScope)
        val manager = VoiceDictationReusablePoolManager(pool)
        val sockets = mutableListOf<FakeCoreSocket>()
        val permit =
            DictationPermit(
                token = "hv2.k1.reusable.tok",
                url = "wss://live.example.test/v1/stream",
                expiresAtMs = 3_600_000L,
                maxDurationSeconds = 600,
                reusable = true,
                ttlMs = 3_600_000L,
            )

        val s1u1 = assertNotNull(manager.trackScope("srv-1", "u-1"))
        val s2u1 = assertNotNull(manager.trackScope("srv-2", "u-1"))
        val s1u2 = assertNotNull(manager.trackScope("srv-1", "u-2"))

        for ((scopeKey, serverId) in listOf(s1u1 to "srv-1", s2u1 to "srv-2", s1u2 to "srv-1")) {
            assertTrue(
                pool.prewarm(
                    scopeKey = scopeKey,
                    serverScopeKey = serverId,
                    permitProvider = { DictationPermitResult.Issued(permit) },
                    streamTransport = { _, _ -> FakeCoreSocket().also { sockets += it } },
                    openWarmStream = true,
                ),
            )
        }

        // invalidateUser evicts only u-1's scopes across all servers.
        manager.invalidateUser("u-1", "dictionary_updated")
        runCurrent()
        assertFalse(pool.hasCachedPermit(s1u1))
        assertFalse(pool.hasCachedPermit(s2u1))
        assertTrue(pool.hasCachedPermit(s1u2))
        assertTrue(pool.hasWarmStream(s1u2))

        // invalidateServer evicts srv-1's remaining scope (u-2).
        manager.invalidateServer("srv-1", "server_left")
        runCurrent()
        assertFalse(pool.hasCachedPermit(s1u2))
        assertTrue(sockets.all { it.closed })
    }

    @Test
    fun featureFlagIsRegisteredDefaultOffAndEvictsPoolOnlyOnConfirmedFlagOff() = runTest {
        assertEquals("dictation_reusable_permit_v0", VOICE_DICTATION_REUSABLE_PERMIT_FEATURE_FLAG_KEY)
        assertTrue(VOICE_DICTATION_REUSABLE_PERMIT_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(VOICE_DICTATION_REUSABLE_PERMIT_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(VOICE_DICTATION_REUSABLE_PERMIT_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val server1 = ServerId("srv-reusable-1")
        val server2 = ServerId("srv-reusable-2")
        var responseByServer =
            mutableMapOf(
                server1.value to
                    HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"evaluations":[{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":true},{"key":"$VOICE_DICTATION_REUSABLE_PERMIT_FEATURE_FLAG_KEY","enabled":true}]}""",
                    ),
                server2.value to
                    HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"evaluations":[{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":true},{"key":"$VOICE_DICTATION_REUSABLE_PERMIT_FEATURE_FLAG_KEY","enabled":true}]}""",
                    ),
            )
        val flags =
            SharedServerFeatureFlags(
                api =
                    object : RaftFeatureFlagsApi {
                        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                            responseByServer[serverId.value] ?: HomeNetworkResponse(code = 500, bodyText = null)
                    },
            )
        assertFalse(flags.isVoiceDictationReusablePermitEnabled(server1))

        flags.prefetch(server1)
        flags.prefetch(server2)
        assertTrue(flags.isVoiceDictationReusablePermitEnabled(server1))
        assertTrue(flags.isVoiceDictationReusablePermitEnabled(server2))

        // Populate process registry for both servers.
        val permit =
            DictationPermit(
                token = "hv2.k1.reusable.live",
                url = "wss://live.example.test/v1/stream",
                expiresAtMs = kotlin.time.Clock.System.now().toEpochMilliseconds() + 3_600_000L,
                maxDurationSeconds = 600,
                reusable = true,
                ttlMs = 3_600_000L,
            )
        val key1 = assertNotNull(VoiceDictationReusablePoolRegistry.trackScope(server1.value, "u-1"))
        val key2 = assertNotNull(VoiceDictationReusablePoolRegistry.trackScope(server2.value, "u-1"))
        assertTrue(
            VoiceDictationReusablePoolRegistry.pool.prewarm(
                scopeKey = key1,
                serverScopeKey = server1.value,
                permitProvider = { DictationPermitResult.Issued(permit) },
                streamTransport = { _, _ -> FakeCoreSocket() },
                openWarmStream = false,
            ),
        )
        assertTrue(
            VoiceDictationReusablePoolRegistry.pool.prewarm(
                scopeKey = key2,
                serverScopeKey = server2.value,
                permitProvider = { DictationPermitResult.Issued(permit) },
                streamTransport = { _, _ -> FakeCoreSocket() },
                openWarmStream = false,
            ),
        )
        assertTrue(VoiceDictationReusablePoolRegistry.pool.hasCachedPermit(key1))
        assertTrue(VoiceDictationReusablePoolRegistry.pool.hasCachedPermit(key2))

        // Transient fetch failure (500) must NOT evict cached reusable permits.
        responseByServer[server1.value] = HomeNetworkResponse(code = 500, bodyText = null)
        flags.prefetch(server1, forceRefresh = true)
        assertTrue(VoiceDictationReusablePoolRegistry.pool.hasCachedPermit(key1))

        // Confirmed flag flip OFF immediately evicts server1's scope while leaving server2 intact.
        responseByServer[server1.value] =
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"evaluations":[{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":true},{"key":"$VOICE_DICTATION_REUSABLE_PERMIT_FEATURE_FLAG_KEY","enabled":false}]}""",
            )
        flags.prefetch(server1, forceRefresh = true)
        assertFalse(flags.isVoiceDictationReusablePermitEnabled(server1))
        assertFalse(VoiceDictationReusablePoolRegistry.pool.hasCachedPermit(key1))
        assertTrue(VoiceDictationReusablePoolRegistry.pool.hasCachedPermit(key2))

        // Feature-flag store clearAll (sign-out / account switch) wipes remaining scopes.
        flags.clearAll()
        assertFalse(VoiceDictationReusablePoolRegistry.pool.hasCachedPermit(key2))
    }

    @Test
    fun processVisibilityBackgroundClosesWarmStreamsWhilePreservingCachedPermit() = runTest {
        val permit =
            DictationPermit(
                token = "hv2.k1.reusable.bg",
                url = "wss://live.example.test/v1/stream",
                expiresAtMs = kotlin.time.Clock.System.now().toEpochMilliseconds() + 3_600_000L,
                maxDurationSeconds = 600,
                reusable = true,
                ttlMs = 3_600_000L,
            )
        val socket = FakeCoreSocket()
        val key = assertNotNull(VoiceDictationReusablePoolRegistry.trackScope("srv-bg", "u-bg"))
        assertTrue(
            VoiceDictationReusablePoolRegistry.pool.prewarm(
                scopeKey = key,
                serverScopeKey = "srv-bg",
                permitProvider = { DictationPermitResult.Issued(permit) },
                streamTransport = { _, _ -> socket },
                openWarmStream = true,
            ),
        )
        assertTrue(VoiceDictationReusablePoolRegistry.pool.hasWarmStream(key))
        assertTrue(VoiceDictationReusablePoolRegistry.pool.hasCachedPermit(key))

        try {
            updateRaftProcessNetworkVisibility(foreground = false)
            assertFalse(
                VoiceDictationReusablePoolRegistry.pool.hasWarmStream(key),
                "background transition must close idle warm sockets",
            )
            assertTrue(
                VoiceDictationReusablePoolRegistry.pool.hasCachedPermit(key),
                "background transition must preserve valid 1-hour permit in memory",
            )
        } finally {
            updateRaftProcessNetworkVisibility(foreground = true)
        }
    }
}
