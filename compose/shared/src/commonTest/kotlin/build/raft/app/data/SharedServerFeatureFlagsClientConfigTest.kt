@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.model.ServerId
import build.raft.app.network.RaftAppIdentity
import build.raft.app.network.RaftAppIdentityRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMutationResult
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedServerFeatureFlagsClientConfigTest {

    private val server = ServerId("11111111-1111-4111-8111-111111111111")

    private fun clientConfigResponse(
        body: String,
        etag: String? = null,
        code: Int = 200,
    ): HomeNetworkResponse =
        HomeNetworkResponse(
            code = code,
            bodyText = body,
            responseHeaders = etag?.let { mapOf("ETag" to listOf(it)) } ?: emptyMap(),
        )

    private fun notModifiedResponse(etag: String? = null): HomeNetworkResponse =
        HomeNetworkResponse(
            code = 304,
            bodyText = null,
            responseHeaders = etag?.let { mapOf("etag" to listOf(it)) } ?: emptyMap(),
        )

    @Test
    fun clientDefaultOnKeysMatchFrozenServerRegistryGuard() {
        val expectedFrozenSet = setOf("mobile_activity_inplace_v1")
        assertEquals(
            expectedFrozenSet,
            SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS,
            "SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS drifted from the server-registered " +
                "feature_flags.client_default_on set (#raft-feature-flag:#53). Client defaults are " +
                "immutable once shipped; register any new client-default-on flag in botiverse/slock first.",
        )
        for (key in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS) {
            assertTrue(
                key in REGISTERED_SERVER_FEATURE_FLAG_KEYS,
                "client-default-on key '$key' must also be in REGISTERED_SERVER_FEATURE_FLAG_KEYS",
            )
        }
    }

    @Test
    fun networkApiFetchClientConfigWireContractSendsPlatformFactsServerIdAndIfNoneMatch() = runTest {
        data class RecordedCall(
            val path: String,
            val method: String,
            val query: List<Pair<String, String>>,
            val headers: Map<String, String>,
            val serverIdOverride: ServerId?,
            val accountScoped: Boolean,
        )

        val calls = mutableListOf<RecordedCall>()
        val networkClient =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    calls += RecordedCall(path, method, query, emptyMap(), serverIdOverride, accountScoped = false)
                    return HomeNetworkResponse(code = 200, bodyText = """{"schemaVersion":1}""", responseHeaders = mapOf("etag" to listOf("""W/"cc1:abc"""")))
                }

                override suspend fun requestWithHeaders(
                    priority: DataRequestPriority,
                    path: String,
                    headers: Map<String, String>,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    calls += RecordedCall(path, method, query, headers, serverIdOverride, accountScoped = false)
                    return notModifiedResponse("""W/"cc1:abc"""")
                }

                override suspend fun requestAccountScoped(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    headers: Map<String, String>,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    calls += RecordedCall(path, method, query, headers, serverIdOverride = null, accountScoped = true)
                    return HomeNetworkResponse(code = 200, bodyText = """{"schemaVersion":1}""")
                }
            }

        val api =
            RaftFeatureFlagsNetworkApi(networkClient) {
                FeatureFlagClientContext(
                    os = "android",
                    appVersion = "1.35.0",
                    buildNumber = "13500001",
                    buildType = "release",
                )
            }

        val first = api.fetchClientConfig(serverId = server, ifNoneMatch = null)
        assertEquals("""W/"cc1:abc"""", first.responseEtagOrNull())
        val firstCall = calls[0]
        assertEquals("client-config", firstCall.path)
        assertEquals("GET", firstCall.method)
        assertEquals(server, firstCall.serverIdOverride)
        assertFalse(firstCall.accountScoped)
        assertEquals(
            listOf(
                "platform" to "mobile",
                "serverId" to server.value,
                "clientOs" to "android",
                "clientBuild" to "13500001",
                "clientBuildType" to "release",
            ),
            firstCall.query,
        )
        assertTrue(firstCall.headers.isEmpty())

        val second = api.fetchClientConfig(serverId = server, ifNoneMatch = """W/"cc1:abc"""")
        assertEquals(304, second.code)
        assertEquals("""W/"cc1:abc"""", second.responseEtagOrNull())
        val secondCall = calls[1]
        assertEquals(mapOf("If-None-Match" to """W/"cc1:abc""""), secondCall.headers)

        // User-scoped (serverId == null) omits serverId query parameter and uses account-scoped transport.
        api.fetchClientConfig(serverId = null, ifNoneMatch = """W/"cc1:user"""")
        val thirdCall = calls[2]
        assertTrue(thirdCall.accountScoped)
        assertNull(thirdCall.serverIdOverride)
        assertFalse(thirdCall.query.any { it.first == "serverId" })
        assertEquals(mapOf("If-None-Match" to """W/"cc1:user""""), thirdCall.headers)
    }

    @Test
    fun singleClientConfigFetchSatisfiesProductFlagsTraceSamplingAndLegacyDictationInOneCall() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        var clientConfigCalls = 0
        var evaluateCalls = 0

        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse {
                    clientConfigCalls += 1
                    started.complete(Unit)
                    gate.await()
                    return clientConfigResponse(
                        etag = """W/"cc1:0123456789abcdef"""",
                        body =
                            """{
                                "schemaVersion": 1,
                                "configVersion": 862,
                                "platform": "mobile",
                                "serverId": "${server.value}",
                                "flags": {
                                    "mobile_unified_message_store_v0": true,
                                    "workspace_artifacts_v0": true,
                                    "mobile_dictation_core_legacy_v0": true
                                },
                                "variants": {},
                                "traceSample": {
                                    "mobile.thread_open": 0.1,
                                    "mobile.http_error": 0.5,
                                    "mobile.ui_error": 0.0
                                }
                            }""",
                    )
                }

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
                    evaluateCalls += 1
                    return HomeNetworkResponse(code = 500, bodyText = null)
                }
            }

        val flags = SharedServerFeatureFlags(api)
        val productDeferred = async { flags.prefetch(server) }
        started.await()
        val traceDeferred = async { flags.prefetchTraceSampling(server) }
        gate.complete(Unit)

        val productSnap = productDeferred.await()
        val traceSnap = traceDeferred.await()
        assertTrue(productSnap.resolved)
        assertTrue(productSnap.fromClientConfig)
        assertEquals(productSnap, traceSnap)

        // Follow-up calls reuse the client-config snapshot with zero extra HTTP calls.
        val cachedTraceSnap = flags.prefetchTraceSampling(server)
        val cachedDictationSnap = flags.prefetchVoiceDictationCoreLegacy(server)
        assertEquals(productSnap, cachedTraceSnap)
        assertEquals(productSnap, cachedDictationSnap)

        assertEquals(1, clientConfigCalls, "concurrent + follow-up prefetches must share a single GET /api/client-config")
        assertEquals(0, evaluateCalls, "legacy POST /evaluate must not be called when /api/client-config succeeds")

        assertTrue(flags.isUnifiedMessageStoreEnabled(server))
        assertTrue(flags.isEnabled(server, WORKSPACE_ARTIFACTS_FEATURE_FLAG_KEY))
        assertTrue(flags.isVoiceDictationCoreLegacyEnabled(server))
        assertEquals(0.1, resolveActiveServerTraceSampleRate(server.value, MOBILE_THREAD_OPEN_TRACE_NAME, 1.0, flags = flags.traceSampleSnapshotFor(server)))
        assertEquals(0.5, resolveActiveServerTraceSampleRate(server.value, MOBILE_HTTP_ERROR_TRACE_NAME, 1.0, flags = flags.traceSampleSnapshotFor(server)))
        assertEquals(0.0, resolveActiveServerTraceSampleRate(server.value, MOBILE_UI_ERROR_TRACE_NAME, 1.0, flags = flags.traceSampleSnapshotFor(server)))
        assertEquals(0.02, resolveActiveServerTraceSampleRate(server.value, MOBILE_FRAMES_SCROLL_TRACE_NAME, 0.02, flags = flags.traceSampleSnapshotFor(server)))
    }

    @Test
    fun sparseNonDefaultSemanticsKillSwitchAndTinyTraceSampleRates() = runTest {
        var killed = false
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse =
                    if (!killed) {
                        clientConfigResponse(
                            etag = """W/"cc1:on"""",
                            body =
                                """{
                                    "schemaVersion": 1,
                                    "configVersion": 100,
                                    "platform": "mobile",
                                    "serverId": "${server.value}",
                                    "flags": {
                                        "mobile_unified_message_store_v0": true
                                    },
                                    "variants": {},
                                    "traceSample": {
                                        "mobile.thread_open": 0.00001,
                                        "mobile.web_container": 1.0,
                                        "mobile.webview": 0.0
                                    }
                                }""",
                        )
                    } else {
                        clientConfigResponse(
                            etag = """W/"cc1:killed"""",
                            body =
                                """{
                                    "schemaVersion": 1,
                                    "configVersion": 101,
                                    "platform": "mobile",
                                    "serverId": "${server.value}",
                                    "flags": {
                                        "mobile_activity_inplace_v1": false
                                    },
                                    "variants": {},
                                    "traceSample": {}
                                }""",
                        )
                    }

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    error("evaluate should not be called")
            }

        val flags = SharedServerFeatureFlags(api)
        flags.prefetch(server)

        // Omitted normal flag -> false; present normal flag -> true; omitted client-default-on -> true.
        assertTrue(flags.isUnifiedMessageStoreEnabled(server))
        assertFalse(flags.isEnabled(server, WORKER_V1_FEATURE_FLAG_KEY))
        assertFalse(flags.isEnabled(server, AGENT_LOUNGE_FEATURE_FLAG_KEY))
        assertTrue(flags.isActivityInPlaceEnabled(server), "omitted client-default-on flag evaluates true")

        // Tiny scientific-notation Double rate (1.0E-5), 1.0, 0.0, and absent trace fallback.
        val traceSnap = flags.traceSampleSnapshotFor(server)
        assertEquals(0.00001, resolveTraceSampleRate(MOBILE_THREAD_OPEN_TRACE_NAME, traceSnap.traceSampleEvaluations(MOBILE_THREAD_OPEN_TRACE_NAME), 0.1))
        assertEquals(1.0, resolveTraceSampleRate(MOBILE_WEB_CONTAINER_TRACE_NAME, traceSnap.traceSampleEvaluations(MOBILE_WEB_CONTAINER_TRACE_NAME), 0.5))
        assertEquals(0.0, resolveTraceSampleRate(MOBILE_WEBVIEW_TRACE_NAME, traceSnap.traceSampleEvaluations(MOBILE_WEBVIEW_TRACE_NAME), 0.5))
        assertEquals(0.5, resolveTraceSampleRate(MOBILE_HTTP_ERROR_TRACE_NAME, traceSnap.traceSampleEvaluations(MOBILE_HTTP_ERROR_TRACE_NAME), 0.5))

        // Explicit flags["mobile_activity_inplace_v1"] = false kills client-default-on immediately,
        // and omitting mobile_unified_message_store_v0 turns it OFF.
        killed = true
        flags.prefetch(server, forceRefresh = true)
        assertFalse(flags.isActivityInPlaceEnabled(server), "explicit false kills client-default-on flag")
        assertFalse(flags.isUnifiedMessageStoreEnabled(server), "omitted normal flag turns OFF")
        assertEquals(0.1, resolveTraceSampleRate(MOBILE_THREAD_OPEN_TRACE_NAME, flags.traceSampleSnapshotFor(server).traceSampleEvaluations(MOBILE_THREAD_OPEN_TRACE_NAME), 0.1))
    }

    @Test
    fun variantsParsingAndOnEvaluationNotifiesOnToOmittedOffTransition() = runTest {
        var phase = 0
        val observed = mutableMapOf<String, Pair<Boolean, String?>>()
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse =
                    if (phase == 0) {
                        clientConfigResponse(
                            etag = """W/"cc1:variants1"""",
                            body =
                                """{
                                    "schemaVersion": 1,
                                    "configVersion": 200,
                                    "platform": "mobile",
                                    "serverId": "${server.value}",
                                    "flags": {
                                        "mobile_min_build_android_v1": true,
                                        "mobile_thread_page_size_v0": true,
                                        "mobile_early_access_visible_v0": true,
                                        "mobile_phone_header_action_v0": true
                                    },
                                    "variants": {
                                        "mobile_min_build_android_v1": "13100000",
                                        "mobile_thread_page_size_v0": "35",
                                        "mobile_early_access_visible_v0": "canary",
                                        "mobile_phone_header_action_v0": " tasks,search "
                                    },
                                    "traceSample": {}
                                }""",
                        )
                    } else {
                        clientConfigResponse(
                            etag = """W/"cc1:variants2"""",
                            body =
                                """{
                                    "schemaVersion": 1,
                                    "configVersion": 201,
                                    "platform": "mobile",
                                    "serverId": "${server.value}",
                                    "flags": {},
                                    "variants": {},
                                    "traceSample": {}
                                }""",
                        )
                    }

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    error("evaluate should not be called")
            }

        val flags =
            SharedServerFeatureFlags(
                api = api,
                onEvaluation = { _, key, enabled, _, variant, _, _ ->
                    observed[key] = enabled to variant
                },
            )

        val snap1 = flags.prefetch(server)
        assertTrue(snap1.isEnabled(MOBILE_MIN_BUILD_ANDROID_V1_FEATURE_FLAG_KEY))
        assertEquals("13100000", snap1.variant(MOBILE_MIN_BUILD_ANDROID_V1_FEATURE_FLAG_KEY))
        assertEquals("35", snap1.variant(MOBILE_THREAD_PAGE_SIZE_FEATURE_FLAG_KEY))
        assertEquals("tasks,search", snap1.variant(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = true, defaultOn = false, channel = "canary"),
            flags.earlyAccessPolicy(listOf(server.value)),
        )
        assertEquals(true to "13100000", observed[MOBILE_MIN_BUILD_ANDROID_V1_FEATURE_FLAG_KEY])

        // Turning off on server omits keys from sparse payload; onEvaluation must still be notified
        // so observers like RaftMinBuildGate clear their threshold immediately.
        phase = 1
        observed.clear()
        val snap2 = flags.prefetch(server, forceRefresh = true)
        assertFalse(snap2.isEnabled(MOBILE_MIN_BUILD_ANDROID_V1_FEATURE_FLAG_KEY))
        assertNull(snap2.variant(MOBILE_MIN_BUILD_ANDROID_V1_FEATURE_FLAG_KEY))
        assertEquals(false to null, observed[MOBILE_MIN_BUILD_ANDROID_V1_FEATURE_FLAG_KEY])
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = false, defaultOn = false, channel = DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL),
            flags.earlyAccessPolicy(listOf(server.value)),
        )
    }

    @Test
    fun etagAnd304NotModifiedPreservesCachedSnapshotWithoutRevisionBump() = runTest {
        val sentEtags = mutableListOf<String?>()
        var call = 0
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse {
                    sentEtags += ifNoneMatch
                    call += 1
                    return when (call) {
                        1 ->
                            clientConfigResponse(
                                etag = """W/"cc1:aaaa1111bbbb2222"""",
                                body =
                                    """{
                                        "schemaVersion": 1,
                                        "configVersion": 300,
                                        "platform": "mobile",
                                        "serverId": "${server.value}",
                                        "flags": {
                                            "mobile_unified_message_store_v0": true,
                                            "mobile_thread_page_size_v0": true
                                        },
                                        "variants": {
                                            "mobile_thread_page_size_v0": "40"
                                        },
                                        "traceSample": {
                                            "mobile.thread_open": 0.25
                                        }
                                    }""",
                            )
                        2 -> notModifiedResponse("""W/"cc1:aaaa1111bbbb2222"""")
                        else ->
                            clientConfigResponse(
                                etag = """W/"cc1:cccc3333dddd4444"""",
                                body =
                                    """{
                                        "schemaVersion": 1,
                                        "configVersion": 301,
                                        "platform": "mobile",
                                        "serverId": "${server.value}",
                                        "flags": {},
                                        "variants": {},
                                        "traceSample": {
                                            "mobile.thread_open": 0.5
                                        }
                                    }""",
                            )
                    }
                }

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    error("evaluate should not be called")
            }

        val flags = SharedServerFeatureFlags(api)
        val first = flags.prefetch(server)
        val revAfterFirst = flags.snapshotRevision.value
        assertTrue(first.resolved)
        assertTrue(flags.isUnifiedMessageStoreEnabled(server))
        assertEquals("40", first.variant(MOBILE_THREAD_PAGE_SIZE_FEATURE_FLAG_KEY))
        assertEquals(0.25, resolveTraceSampleRate(MOBILE_THREAD_OPEN_TRACE_NAME, flags.traceSampleSnapshotFor(server).traceSampleEvaluations(MOBILE_THREAD_OPEN_TRACE_NAME), 1.0))

        // Second fetch sends previous ETag and receives 304: keeps snapshot intact with zero revision bump.
        val second = flags.prefetch(server, forceRefresh = true)
        assertEquals(first, second)
        assertEquals(revAfterFirst, flags.snapshotRevision.value, "warm 304 must not trigger unnecessary recomposition")
        assertTrue(flags.isUnifiedMessageStoreEnabled(server))
        assertEquals("40", flags.snapshotFor(server).variant(MOBILE_THREAD_PAGE_SIZE_FEATURE_FLAG_KEY))
        assertEquals(0.25, resolveTraceSampleRate(MOBILE_THREAD_OPEN_TRACE_NAME, flags.traceSampleSnapshotFor(server).traceSampleEvaluations(MOBILE_THREAD_OPEN_TRACE_NAME), 1.0))

        // Third fetch receives 200 with updated ETag and payload.
        val third = flags.prefetch(server, forceRefresh = true)
        assertTrue(flags.snapshotRevision.value > revAfterFirst)
        assertFalse(flags.isUnifiedMessageStoreEnabled(server))
        assertNull(third.variant(MOBILE_THREAD_PAGE_SIZE_FEATURE_FLAG_KEY))
        assertEquals(0.5, resolveTraceSampleRate(MOBILE_THREAD_OPEN_TRACE_NAME, flags.traceSampleSnapshotFor(server).traceSampleEvaluations(MOBILE_THREAD_OPEN_TRACE_NAME), 1.0))
        assertEquals(
            listOf(null, """W/"cc1:aaaa1111bbbb2222"""", """W/"cc1:aaaa1111bbbb2222""""),
            sentEtags,
        )
    }

    @Test
    fun persistedClientConfigCacheHydratesOnColdStart304WithoutLeakingOfflineOrAcrossAccountsOrBuilds() = runTest {
        val originalIdentity = RaftAppIdentityRegistry.current()
        try {
            RaftAppIdentityRegistry.install(
                RaftAppIdentity(name = "Raft", version = "1.35.0", buildNumber = "13500001", buildType = "release")
            )
            val disk = InMemoryRaftKeyValueStore()
            var binding = ServerFeatureFlagLastKnownBinding("https://api.example", "user-a")
            fun newStore() = ServerFeatureFlagLastKnownStore(store = disk, currentBinding = { binding })

            // Process 1: online 200 OK caches ETag + sparse snapshot on disk (and last-known keys).
            val process1 =
                SharedServerFeatureFlags(
                    api =
                        object : RaftFeatureFlagsApi {
                            override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse =
                                clientConfigResponse(
                                    etag = """W/"cc1:cold1234"""",
                                    body =
                                        """{
                                            "schemaVersion": 1,
                                            "configVersion": 400,
                                            "platform": "mobile",
                                            "serverId": "${server.value}",
                                            "flags": {
                                                "mobile_unified_message_store_v0": true,
                                                "mobile_web_container_v1": true,
                                                "mobile_activity_inplace_v1": false
                                            },
                                            "variants": {
                                                "mobile_min_build_android_v1": "13100000"
                                            },
                                            "traceSample": {
                                                "mobile.thread_open": 0.2
                                            }
                                        }""",
                                )

                            override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                                error("evaluate should not be called")
                        },
                    lastKnown = newStore(),
                )
            assertTrue(process1.prefetch(server).resolved)

            // Process 2 (cold start, same account + same build):
            // BEFORE online 304: non-last-known flag MUST remain OFF (security boundary preserved!),
            // while last-known keys (mobile_web_container_v1, mobile_activity_inplace_v1) still work offline.
            val coldSentEtags = mutableListOf<String?>()
            val process2 =
                SharedServerFeatureFlags(
                    api =
                        object : RaftFeatureFlagsApi {
                            override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse {
                                coldSentEtags += ifNoneMatch
                                return notModifiedResponse("""W/"cc1:cold1234"""")
                            }

                            override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                                error("evaluate should not be called")
                        },
                    lastKnown = newStore(),
                )
            assertFalse(process2.isUnifiedMessageStoreEnabled(server), "non-last-known flag must stay OFF before online verification")
            assertTrue(process2.isEnabled(server, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY), "last-known ON holds offline")
            assertFalse(process2.isActivityInPlaceEnabled(server), "last-known kill holds offline")

            // Once online 304 confirms the cached ETag, full snapshot hydrates cleanly!
            val hydrated = process2.prefetch(server)
            assertTrue(hydrated.resolved)
            assertEquals(listOf<String?>("""W/"cc1:cold1234""""), coldSentEtags)
            assertTrue(process2.isUnifiedMessageStoreEnabled(server))
            assertFalse(process2.isActivityInPlaceEnabled(server))
            assertEquals("13100000", hydrated.variant(MOBILE_MIN_BUILD_ANDROID_V1_FEATURE_FLAG_KEY))
            assertEquals(0.2, resolveTraceSampleRate(MOBILE_THREAD_OPEN_TRACE_NAME, process2.traceSampleSnapshotFor(server).traceSampleEvaluations(MOBILE_THREAD_OPEN_TRACE_NAME), 1.0))

            // Process 3 (app upgraded to new build): MUST NOT reuse previous build's ETag.
            RaftAppIdentityRegistry.install(
                RaftAppIdentity(name = "Raft", version = "1.35.1", buildNumber = "13501000", buildType = "release")
            )
            val upgradedBuildEtags = mutableListOf<String?>()
            val process3 =
                SharedServerFeatureFlags(
                    api =
                        object : RaftFeatureFlagsApi {
                            override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse {
                                upgradedBuildEtags += ifNoneMatch
                                return clientConfigResponse(body = """{"schemaVersion":1,"flags":{},"variants":{},"traceSample":{}}""")
                            }

                            override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                                error("evaluate should not be called")
                        },
                    lastKnown = newStore(),
                )
            process3.prefetch(server)
            assertEquals(listOf<String?>(null), upgradedBuildEtags, "new appBuild must not send prior build's ETag")

            // Process 4 (different account on original build): MUST NOT reuse user-a's ETag.
            RaftAppIdentityRegistry.install(
                RaftAppIdentity(name = "Raft", version = "1.35.0", buildNumber = "13500001", buildType = "release")
            )
            binding = ServerFeatureFlagLastKnownBinding("https://api.example", "user-b")
            val accountBEtags = mutableListOf<String?>()
            val process4 =
                SharedServerFeatureFlags(
                    api =
                        object : RaftFeatureFlagsApi {
                            override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse {
                                accountBEtags += ifNoneMatch
                                return clientConfigResponse(body = """{"schemaVersion":1,"flags":{},"variants":{},"traceSample":{}}""")
                            }

                            override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                                error("evaluate should not be called")
                        },
                    lastKnown = newStore(),
                )
            process4.prefetch(server)
            assertEquals(listOf<String?>(null), accountBEtags, "different account must never send prior account's ETag")
        } finally {
            RaftAppIdentityRegistry.install(originalIdentity)
        }
    }

    @Test
    fun http404FallsBackSeamlesslyToLegacyEvaluateAndNon404DoesNotFallBack() = runTest {
        var clientConfigCalls = 0
        val evaluateBatches = mutableListOf<List<String>>()
        val legacyApi =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse {
                    clientConfigCalls += 1
                    return HomeNetworkResponse(code = 404, bodyText = null)
                }

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
                    evaluateBatches += keys
                    return if (keys == REGISTERED_TRACE_SAMPLE_FEATURE_FLAG_KEYS) {
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"evaluations":[{"key":"trace_sample.mobile.thread_open","enabled":true,"reason":"platform_rule","variant":"0.3"}]}""",
                        )
                    } else {
                        HomeNetworkResponse(
                            code = 200,
                            bodyText = """{"evaluations":[{"key":"$AGENT_LOUNGE_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""",
                        )
                    }
                }
            }

        val flags = SharedServerFeatureFlags(legacyApi)
        val productSnap = flags.prefetch(server)
        assertTrue(productSnap.resolved)
        assertFalse(productSnap.fromClientConfig)
        assertTrue(flags.isEnabled(server, AGENT_LOUNGE_FEATURE_FLAG_KEY))

        val traceSnap = flags.prefetchTraceSampling(server)
        assertTrue(traceSnap.resolved)
        assertEquals(0.3, resolveTraceSampleRate(MOBILE_THREAD_OPEN_TRACE_NAME, flags.traceSampleSnapshotFor(server).traceSampleEvaluations(MOBILE_THREAD_OPEN_TRACE_NAME), 1.0))

        // Second prefetch on the same 404 server skips probing /api/client-config again.
        flags.prefetch(server, forceRefresh = true)
        assertEquals(1, clientConfigCalls, "404 server should only probe /api/client-config once until clearAll()")
        assertEquals(3, evaluateBatches.size)

        // Non-404 errors (e.g. 500) must NOT fall back to legacy /evaluate.
        var fallbackEvaluateCalls = 0
        val failing500Api =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse =
                    HomeNetworkResponse(code = 500, bodyText = null)

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
                    fallbackEvaluateCalls += 1
                    return HomeNetworkResponse(code = 200, bodyText = """{"evaluations":[]}""")
                }
            }
        val failingFlags = SharedServerFeatureFlags(failing500Api)
        assertFalse(failingFlags.prefetch(server).resolved)
        assertEquals(0, fallbackEvaluateCalls, "HTTP 500 must not fall back to POST /evaluate")
        assertTrue(failingFlags.isDecisionUndetermined(server, WORKER_V1_FEATURE_FLAG_KEY))
    }

    @Test
    fun clearAllClearsEtagsSnapshotsAndFencesInFlightClientConfigRequests(): Unit = runBlocking {
        val sentEtags = mutableListOf<String?>()
        val forceStarted = CompletableDeferred<Unit>()
        val releaseForce = CompletableDeferred<Unit>()
        val sharedStarted = CompletableDeferred<Unit>()
        val releaseShared = CompletableDeferred<Unit>()
        var phase = 0
        val observedKeys = mutableListOf<String>()

        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse {
                    sentEtags += ifNoneMatch
                    return when (phase) {
                        0 ->
                            clientConfigResponse(
                                etag = """W/"cc1:acct-a"""",
                                body =
                                    """{
                                        "schemaVersion": 1,
                                        "configVersion": 500,
                                        "platform": "mobile",
                                        "serverId": "${server.value}",
                                        "flags": {
                                            "mobile_unified_message_store_v0": true
                                        },
                                        "variants": {},
                                        "traceSample": {
                                            "mobile.thread_open": 0.4
                                        }
                                    }""",
                            )
                        1 -> {
                            forceStarted.complete(Unit)
                            releaseForce.await()
                            clientConfigResponse(
                                etag = """W/"cc1:stale-acct-a"""",
                                body =
                                    """{
                                        "schemaVersion": 1,
                                        "configVersion": 501,
                                        "platform": "mobile",
                                        "serverId": "${server.value}",
                                        "flags": {
                                            "mobile_unified_message_store_v0": true
                                        },
                                        "variants": {},
                                        "traceSample": {}
                                    }""",
                            )
                        }
                        2 -> {
                            sharedStarted.complete(Unit)
                            releaseShared.await()
                            clientConfigResponse(
                                etag = """W/"cc1:stale-shared-a"""",
                                body = """{"schemaVersion":1,"flags":{"mobile_unified_message_store_v0":true}}""",
                            )
                        }
                        else ->
                            clientConfigResponse(
                                etag = """W/"cc1:acct-b"""",
                                body =
                                    """{
                                        "schemaVersion": 1,
                                        "configVersion": 502,
                                        "platform": "mobile",
                                        "serverId": "${server.value}",
                                        "flags": {},
                                        "variants": {},
                                        "traceSample": {}
                                    }""",
                            )
                    }
                }

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    error("evaluate should not be called")
            }

        val flags =
            SharedServerFeatureFlags(
                api = api,
                onEvaluation = { _, key, _, _, _, _, _ -> observedKeys += key },
            )

        // Account A resolves client-config snapshot and caches ETag.
        assertTrue(flags.prefetch(server).resolved)
        assertTrue(flags.isUnifiedMessageStoreEnabled(server))
        assertTrue(flags.traceSampleSnapshotFor(server).resolved)

        // Start in-flight forceRefresh for Account A that finishes AFTER clearAll().
        phase = 1
        val staleForce = async { flags.prefetch(server, forceRefresh = true) }
        forceStarted.await()

        observedKeys.clear()
        flags.clearAll()
        assertFalse(flags.snapshotFor(server).resolved)
        assertFalse(flags.traceSampleSnapshotFor(server).resolved)
        assertFalse(flags.isUnifiedMessageStoreEnabled(server))

        releaseForce.complete(Unit)
        assertFalse(staleForce.await().resolved, "pre-clear in-flight client-config forceRefresh must be fenced")
        assertFalse(flags.isUnifiedMessageStoreEnabled(server))
        assertTrue(observedKeys.isEmpty(), "fenced client-config response must not invoke onEvaluation")

        // Verify clearAll() cancels a shared in-flight client-config request cleanly.
        phase = 2
        val staleShared = async { runCatching { flags.prefetch(server) } }
        sharedStarted.await()
        flags.clearAll()
        releaseShared.complete(Unit)
        val sharedResult = staleShared.await()
        assertTrue(sharedResult.isFailure && sharedResult.exceptionOrNull() is CancellationException)

        // Account B prefetches cleanly and MUST NOT send Account A's If-None-Match ETag.
        phase = 3
        assertTrue(flags.prefetch(server).resolved)
        assertFalse(flags.isUnifiedMessageStoreEnabled(server))
        assertEquals(
            listOf(null, """W/"cc1:acct-a"""", null, null),
            sentEtags,
            "Account B must never send Account A's ETag after clearAll()",
        )
    }

    @Test
    fun diagnosticOverrideAppliesForceOnAndForceOffOverClientConfigSnapshots() = runTest {
        var now = 1_000L
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        registry.configureEntitlement(true)

        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse =
                    clientConfigResponse(
                        etag = """W/"cc1:diag"""",
                        body =
                            """{
                                "schemaVersion": 1,
                                "configVersion": 600,
                                "platform": "mobile",
                                "serverId": "${server.value}",
                                "flags": {
                                    "mobile_unified_message_store_v0": true
                                },
                                "variants": {},
                                "traceSample": {}
                            }""",
                    )

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    error("evaluate should not be called")
            }

        val flags =
            SharedServerFeatureFlags(
                api = api,
                diagnosticOverride =
                    createServerFeatureFlagDiagnosticOverride(
                        registry = registry,
                        currentEnvironmentId = { "https://api-aws-staging.botiverse.dev/api/" },
                        currentAccountId = { "acct-qa1" },
                    ),
            )

        flags.prefetch(server)
        // Server ON -> ForceOff overrides to false while raw snapshot stays true.
        assertTrue(flags.isUnifiedMessageStoreEnabled(server))
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertFalse(flags.isUnifiedMessageStoreEnabled(server))
        assertTrue(flags.snapshotFor(server).isEnabled(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY))
        val decisionOff = registry.snapshot(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY).lastDecision
        assertNotNull(decisionOff)
        assertTrue(decisionOff.serverEffective)
        assertFalse(decisionOff.finalEffective)

        // Omitted normal flag (server OFF) -> ForceOn overrides to true via diagnosticOverride.
        val flagsWithOmittedOverride =
            SharedServerFeatureFlags(
                api =
                    object : RaftFeatureFlagsApi {
                        override suspend fun fetchClientConfig(serverId: ServerId?, ifNoneMatch: String?): HomeNetworkResponse =
                            clientConfigResponse(
                                etag = """W/"cc1:diag-off"""",
                                body = """{"schemaVersion":1,"serverId":"${server.value}","flags":{},"variants":{},"traceSample":{}}""",
                            )

                        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                            error("evaluate should not be called")
                    },
                diagnosticOverride =
                    createServerFeatureFlagDiagnosticOverride(
                        registry = registry,
                        currentEnvironmentId = { "https://api-aws-staging.botiverse.dev/api/" },
                        currentAccountId = { "acct-qa1" },
                    ),
            )
        flagsWithOmittedOverride.prefetch(server)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(flagsWithOmittedOverride.isUnifiedMessageStoreEnabled(server))
        assertFalse(flagsWithOmittedOverride.snapshotFor(server).isEnabled(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY))
        val decisionOn = registry.snapshot(MOBILE_UNIFIED_MESSAGE_STORE_V0_FEATURE_FLAG_KEY).lastDecision
        assertNotNull(decisionOn)
        assertFalse(decisionOn.serverEffective)
        assertTrue(decisionOn.finalEffective)
    }
}
