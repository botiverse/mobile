@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.model.ServerId
import build.raft.app.network.RaftAppIdentity
import build.raft.app.network.RaftAppIdentityRegistry
import build.raft.app.network.sync.DIAGNOSTIC_FEATURE_FLAG_OVERRIDE_TTL_MILLIS
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMutationResult
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedServerFeatureFlagsTest {

    private val server = ServerId("s1")

    private class FakeApi(private val response: HomeNetworkResponse) : RaftFeatureFlagsApi {
        var lastKeys: List<String>? = null
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
            lastKeys = keys
            return response
        }
    }

    private fun ok(body: String) = HomeNetworkResponse(code = 200, bodyText = body)

    @Test
    fun prefetchResolvesEnabledFlagAndDefaultsUnknownOff() = runBlocking {
        val api = FakeApi(ok("""{"evaluations":[{"key":"agent_lounge_v0","enabled":true}]}"""))
        val flags = SharedServerFeatureFlags(api)
        val snapshot = flags.prefetch(server)
        assertTrue(snapshot.resolved)
        assertTrue(flags.isEnabled(server, AGENT_LOUNGE_FEATURE_FLAG_KEY))
        assertFalse(flags.isEnabled(server, SERVER_LABS_UI_FEATURE_FLAG_KEY)) // absent from evaluations -> off
        assertFalse(flags.isEnabled(server, SYNC_CORE_READ_STATE_V1_FEATURE_FLAG_KEY))
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS, api.lastKeys) // batch: all registered product keys
        assertEquals(
            REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(),
            REGISTERED_SERVER_FEATURE_FLAG_KEYS,
            "product flag list must not contain duplicates (chunked by RaftFeatureFlagsNetworkApi at $FEATURE_FLAG_EVALUATE_MAX_BATCH_SIZE)",
        )
        assertTrue(
            REGISTERED_SERVER_FEATURE_FLAG_KEYS.none { it == TRACE_SAMPLE_FLAG_PREFIX || it.startsWith("$TRACE_SAMPLE_FLAG_PREFIX.") },
            "trace_sample.* keys must be evaluated separately from product flags",
        )
    }

    @Test
    fun activityInPlaceV1DefaultsOnAndHonorsRemoteOffSwitches() = runTest {
        assertEquals("mobile_activity_inplace_v1", MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertTrue(MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertTrue(MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        // Before evaluation (unresolved) and when server reports missing_flag: default ON.
        val missingFlags =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[
                            {"key":"$MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY","enabled":false,"reason":"missing_flag"}
                        ]}"""
                    )
                )
            )
        assertTrue(missingFlags.isActivityInPlaceEnabled(server), "unresolved defaults ON")
        missingFlags.prefetch(server)
        assertTrue(missingFlags.isActivityInPlaceEnabled(server), "missing_flag stays ON")

        // Explicit server off on mobile_activity_inplace_v1 (flag_disabled, kill_switch, server_rule, default) turns it OFF.
        for (reason in listOf("flag_disabled", "kill_switch", "server_rule", "default")) {
            val disabled =
                SharedServerFeatureFlags(
                    FakeApi(
                        ok(
                            """{"evaluations":[
                                {"key":"$MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY","enabled":false,"reason":"$reason"}
                            ]}"""
                        )
                    )
                )
            disabled.prefetch(server)
            assertFalse(disabled.isActivityInPlaceEnabled(server), "v1 off ($reason) disables path")
        }

        // Retired mobile_inbox_inplace_v0 kill_switch does NOT disable 1.30: mobile_activity_inplace_v1 is the sole off-switch.
        val legacyKilled =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[
                            {"key":"$MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY","enabled":false,"reason":"missing_flag"},
                            {"key":"mobile_inbox_inplace_v0","enabled":false,"reason":"kill_switch"}
                        ]}"""
                    )
                )
            )
        legacyKilled.prefetch(server)
        assertTrue(legacyKilled.isActivityInPlaceEnabled(server), "retired v0 kill_switch does not disable 1.30 path")

        // Local diagnostic override can force mobile_activity_inplace_v1 OFF.
        val overridden =
            SharedServerFeatureFlags(
                api = FakeApi(ok("""{"evaluations":[{"key":"$MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY","enabled":false,"reason":"missing_flag"}]}""")),
                diagnosticOverride = { _, key, eff -> if (key == MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY) false else eff },
            )
        overridden.prefetch(server)
        assertFalse(overridden.isActivityInPlaceEnabled(server), "diagnostic override force-off takes effect")

        // Explicit off on mobile_activity_inplace_v1 persists across offline cold start via lastKnown.
        val disk = InMemoryRaftKeyValueStore()
        val binding = ServerFeatureFlagLastKnownBinding("https://api.example", "user-a")
        fun process(api: RaftFeatureFlagsApi) =
            SharedServerFeatureFlags(
                api = api,
                lastKnown = ServerFeatureFlagLastKnownStore(store = disk, currentBinding = { binding }),
            )
        process(
            FakeApi(
                ok("""{"evaluations":[{"key":"$MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY","enabled":false,"reason":"flag_disabled"}]}""")
            )
        ).prefetch(server)
        val coldStart = process(FakeApi(HomeNetworkResponse(code = 0, bodyText = null)))
        assertFalse(coldStart.isActivityInPlaceEnabled(server), "persisted off-switch holds across offline cold start")
    }

    @Test
    fun diagnosticOverrideHookCanForceAServerEnabledFlagOff() = runBlocking {
        val api = FakeApi(ok("""{"evaluations":[{"key":"agent_lounge_v0","enabled":true}]}"""))
        val flags = SharedServerFeatureFlags(api, diagnosticOverride = { _, _, _ -> false })
        flags.prefetch(server)
        assertFalse(flags.isEnabled(server, AGENT_LOUNGE_FEATURE_FLAG_KEY))
        assertTrue(flags.snapshotFor(server).isEnabled(AGENT_LOUNGE_FEATURE_FLAG_KEY))
    }

    @Test
    fun ordinaryRegisteredFlagsRequireExplicitResolvedEnablement() = runTest {
        // Retired / graduated flags are no longer requested from the server.
        assertFalse("task_v2_conversations_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("drafts_section_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("agent_usage_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("sync_core_notification_prefs_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("mobile_inbox_inplace_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("mobile_inbox_inplace_v0" in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertFalse("inbox_row_position_v1" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("inbox_row_position_v1" in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertFalse("mobile_raft_sign_in_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("tab_bar_places_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("tab_bar_apps_v1" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("rail_places_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("mobile_unified_message_store_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("voice_dictation_dictionary_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("channel_announcement_v0" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("app_prompt_text_consent" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        // slock staging 82ec87f2 packages/shared/src/featureFlags.ts SLACK_BRIDGE_FEATURE_FLAG_KEYS.master.
        assertEquals("slack_bridge_v0", SLACK_BRIDGE_FEATURE_FLAG_KEY)
        // slock staging ee41b3f3 packages/server/src/services/featureFlagService.ts PERSONAL_ASSISTANT_FEATURE_FLAG_KEY.
        assertEquals("personal_assistant", PERSONAL_ASSISTANT_FEATURE_FLAG_KEY)
        // Retired in 1.34 (on for every server): no longer evaluated or kept as last-known.
        assertFalse("mobile_server_setup_v1" in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse("mobile_server_setup_v1" in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        // botiverse/slock packages/shared/src/featureFlags.ts SERVER_LABS_UI_FEATURE_FLAG_KEY (default off).
        assertEquals("server_labs_ui_v0", SERVER_LABS_UI_FEATURE_FLAG_KEY)
        // dm:@artin:#6 standalone cross-platform Hybrid WebView Container (default off, last-known persisted for cold start).
        assertEquals("mobile_web_container_v1", MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertTrue(MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertFalse(MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        // #proj-mobile:#379: Android silent FCM reachability probe + dual-engine fallback (default off).
        assertEquals("mobile_fcm_probe_v0", MOBILE_FCM_PROBE_FEATURE_FLAG_KEY)
        // botiverse/slock packages/shared/src/featureFlags.ts SERVER_DELETE_REFUND_FEATURE_FLAG_KEY (default off).
        assertEquals("server_delete_refund", SERVER_DELETE_REFUND_FEATURE_FLAG_KEY)
        assertFalse(SERVER_DELETE_REFUND_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(MOBILE_FCM_PROBE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        for (
            key in listOf(
                SLACK_BRIDGE_FEATURE_FLAG_KEY,
                PERSONAL_ASSISTANT_FEATURE_FLAG_KEY,
                SERVER_LABS_UI_FEATURE_FLAG_KEY,
                MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY,
                MOBILE_FCM_PROBE_FEATURE_FLAG_KEY,
                MESSAGE_EDIT_DELETE_V0_FEATURE_FLAG_KEY,
                SERVER_DELETE_REFUND_FEATURE_FLAG_KEY,
            )
        ) {
            assertTrue(key in REGISTERED_SERVER_FEATURE_FLAG_KEYS, key)
            val enabled = SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$key","enabled":true,"reason":"server_rule"}]}"""))
            )
            assertFalse(enabled.isEnabled(server, key), key)
            enabled.prefetch(server)
            assertTrue(enabled.isEnabled(server, key), key)
            // Per server: another server stays off until it is evaluated itself.
            assertFalse(enabled.isEnabled(ServerId("s2"), key), key)

            val missing = SharedServerFeatureFlags(FakeApi(ok("""{"evaluations":[]}""")))
            missing.prefetch(server)
            assertFalse(missing.isEnabled(server, key), key)

            val defaultOff = SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$key","enabled":false,"reason":"default"}]}"""))
            )
            defaultOff.prefetch(server)
            assertFalse(defaultOff.isEnabled(server, key), key)

            val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
            assertFalse(failed.prefetch(server).resolved, key)
            assertFalse(failed.isEnabled(server, key), key)
        }
    }

    @Test
    fun activityFlagsKeepTheirLastValueForAColdStart() = runTest {
        // #triage:#244 / #proj-mobile:#163: mobile_activity_inplace_v1 persists its last server
        // decision across offline cold starts and failed prefetches until the server updates it.
        assertEquals("mobile_activity_inplace_v1", MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertTrue(MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        val disk = InMemoryRaftKeyValueStore()
        val binding = ServerFeatureFlagLastKnownBinding("https://api.example", "user-a")
        fun process(api: RaftFeatureFlagsApi) =
            SharedServerFeatureFlags(
                api = api,
                lastKnown = ServerFeatureFlagLastKnownStore(store = disk, currentBinding = { binding }),
            )
        // A server-side kill is remembered across offline cold start and failed prefetch.
        process(
            FakeApi(
                ok("""{"evaluations":[{"key":"$MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY","enabled":false,"reason":"kill_switch"}]}""")
            )
        ).prefetch(server)
        val coldAfterKill = process(FakeApi(HomeNetworkResponse(code = 0, bodyText = null)))
        assertFalse(coldAfterKill.isEnabled(server, MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY), "before the evaluation")
        coldAfterKill.prefetch(server)
        assertFalse(coldAfterKill.isEnabled(server, MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY), "a failed evaluation keeps it")

        // Re-enabling on the server is followed and remembered across the next cold start.
        process(
            FakeApi(
                ok("""{"evaluations":[{"key":"$MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""")
            )
        ).prefetch(server)
        val coldAfterReenable = process(FakeApi(HomeNetworkResponse(code = 0, bodyText = null)))
        assertTrue(coldAfterReenable.isEnabled(server, MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY), "after re-enable")
    }

    @Test
    fun webContainerFlagPersistsInLastKnownStoreHonorsPerServerFalseOmittedKillAndSignOut() = runTest {
        val disk = InMemoryRaftKeyValueStore()
        val binding = ServerFeatureFlagLastKnownBinding("https://api.example", "user-a")
        val serverA = ServerId("server-a")
        val serverB = ServerId("server-b")
        fun newFlags(api: RaftFeatureFlagsApi) =
            SharedServerFeatureFlags(
                api = api,
                lastKnown = ServerFeatureFlagLastKnownStore(store = disk, currentBinding = { binding }),
            )

        assertFalse(ServerFeatureFlagLastKnownStore.readColdStartFlag(disk, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY))

        // Enable on serverA, explicitly disable on serverB.
        newFlags(
            FakeApi(ok("""{"evaluations":[{"key":"$MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY","enabled":true}]}"""))
        ).prefetch(serverA)
        newFlags(
            FakeApi(ok("""{"evaluations":[{"key":"$MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY","enabled":false}]}"""))
        ).prefetch(serverB)

        // Pre-auth-store cold start (preferredServerId = null) sees true because serverA has it on;
        // preferredServerId = serverB respects explicit false without falling through to serverA!
        assertTrue(ServerFeatureFlagLastKnownStore.readColdStartFlag(disk, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY))
        assertTrue(ServerFeatureFlagLastKnownStore.readColdStartFlag(disk, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY, "server-a"))
        assertFalse(ServerFeatureFlagLastKnownStore.readColdStartFlag(disk, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY, "server-b"))

        // Omitting the key from server evaluations overwrites stored value to false (never stuck true).
        newFlags(FakeApi(ok("""{"evaluations":[]}"""))).prefetch(serverA)
        assertFalse(ServerFeatureFlagLastKnownStore.readColdStartFlag(disk, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY, "server-a"))
        assertFalse(ServerFeatureFlagLastKnownStore.readColdStartFlag(disk, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY))

        // Sign-out clears persisted last-known storage completely.
        newFlags(
            FakeApi(ok("""{"evaluations":[{"key":"$MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY","enabled":true}]}"""))
        ).prefetch(serverA)
        assertTrue(ServerFeatureFlagLastKnownStore.readColdStartFlag(disk, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY))
        ServerFeatureFlagLastKnownStore(store = disk, currentBinding = { binding }).clearAll()
        assertFalse(ServerFeatureFlagLastKnownStore.readColdStartFlag(disk, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY))
    }

    @Test
    fun decisionStaysPendingUntilAnEvaluationSettlesOrALastKnownValueExists() = runTest {
        // A default-off flag; the cold-start part below keeps it on disk explicitly.
        val key = SERVER_LABS_UI_FEATURE_FLAG_KEY
        class ThrowingApi : RaftFeatureFlagsApi {
            override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                throw IllegalStateException("offline")
        }
        data class Case(val name: String, val api: RaftFeatureFlagsApi, val enabledAfter: Boolean)
        val cases =
            listOf(
                Case("accepted on", FakeApi(ok("""{"evaluations":[{"key":"$key","enabled":true}]}""")), enabledAfter = true),
                Case("accepted off", FakeApi(ok("""{"evaluations":[{"key":"$key","enabled":false}]}""")), enabledAfter = false),
                Case("http failure", FakeApi(HomeNetworkResponse(code = 500, bodyText = null)), enabledAfter = false),
                Case("malformed", FakeApi(ok("not json")), enabledAfter = false),
                Case("transport throws", ThrowingApi(), enabledAfter = false),
            )
        for (case in cases) {
            val flags = SharedServerFeatureFlags(case.api)
            assertTrue(flags.isDecisionPending(server, key), case.name)
            assertFalse(flags.isDecisionUndetermined(server, key), "pending is not undetermined: ${case.name}")
            runCatching { flags.prefetch(server) }
            assertFalse(flags.isDecisionPending(server, key), case.name)
            assertEquals(case.enabledAfter, flags.isEnabled(server, key), case.name)
            // A failed evaluation reads off but is not a known off (web `undetermined`).
            assertEquals(!case.name.startsWith("accepted"), flags.isDecisionUndetermined(server, key), case.name)
            // Per server: another server still waits for its own evaluation.
            assertTrue(flags.isDecisionPending(ServerId("s2"), key), case.name)
        }
        assertFalse(SharedServerFeatureFlags(FakeApi(ok("{}"))).isDecisionPending(ServerId(""), key))

        // Cold start: the value remembered from the last online session decides before any evaluation.
        val disk = InMemoryRaftKeyValueStore()
        val binding = ServerFeatureFlagLastKnownBinding("https://api.example", "user-a")
        fun process(api: RaftFeatureFlagsApi) =
            SharedServerFeatureFlags(
                api = api,
                lastKnown = ServerFeatureFlagLastKnownStore(store = disk, currentBinding = { binding }, keys = setOf(key)),
            )
        process(FakeApi(ok("""{"evaluations":[{"key":"$key","enabled":true}]}"""))).prefetch(server)
        val coldStart = process(FakeApi(HomeNetworkResponse(code = 0, bodyText = null)))
        assertFalse(coldStart.isDecisionPending(server, key))
        assertTrue(coldStart.isEnabled(server, key))
        // A failed evaluation with a stored value: the stored value is known, not undetermined.
        coldStart.prefetch(server)
        assertFalse(coldStart.isDecisionUndetermined(server, key))
    }

    @Test
    fun enabledThreadPageSizeFlagPreservesItsVariant() = runBlocking {
        val api =
            FakeApi(
                ok(
                    """{"evaluations":[{"key":"$MOBILE_THREAD_PAGE_SIZE_FEATURE_FLAG_KEY","enabled":true,"variant":"20"}]}"""
                )
            )
        val snapshot = SharedServerFeatureFlags(api).prefetch(server)

        assertTrue(snapshot.isEnabled(MOBILE_THREAD_PAGE_SIZE_FEATURE_FLAG_KEY))
        assertEquals("20", snapshot.variant(MOBILE_THREAD_PAGE_SIZE_FEATURE_FLAG_KEY))
    }

    @Test
    fun phoneHeaderActionFlagDefaultsOffAndPreservesVariantOnlyWhenEnabled() = runBlocking {
        assertEquals("mobile_phone_header_action_v0", MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY","enabled":true,"variant":" tasks,search "}]}"""
                    )
                )
            )
        assertFalse(enabled.isEnabled(server, MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))
        assertEquals(null, enabled.snapshotFor(server).variant(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))

        val enabledSnapshot = enabled.prefetch(server)
        assertTrue(enabledSnapshot.isEnabled(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))
        assertEquals("tasks,search", enabledSnapshot.variant(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))
        assertFalse(enabled.isEnabled(ServerId("s2"), MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))

        val disabledSnapshot =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY","enabled":false,"variant":"tasks,search"}]}"""
                    )
                )
            ).prefetch(server)
        assertFalse(disabledSnapshot.isEnabled(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))
        assertEquals(null, disabledSnapshot.variant(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))

        val blankSnapshot =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY","enabled":true,"variant":"   "}]}"""
                    )
                )
            ).prefetch(server)
        assertTrue(blankSnapshot.isEnabled(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))
        assertEquals(null, blankSnapshot.variant(MOBILE_PHONE_HEADER_ACTION_FEATURE_FLAG_KEY))
    }

    @Test
    fun selectedServerFeatureFlagsRefreshAgainWithoutASelectionChange() = runBlocking {
        var refreshCount = 0
        val waits = mutableListOf<Long>()

        var canceled = false
        try {
            refreshSelectedServerFeatureFlags(
                intervalMillis = 123L,
                wait = { interval ->
                    waits += interval
                    if (waits.size == 2) throw CancellationException("test complete")
                },
                refresh = { refreshCount += 1 }
            )
        } catch (_: CancellationException) {
            canceled = true
        }

        assertTrue(canceled)
        assertEquals(2, refreshCount)
        assertEquals(listOf(123L, 123L), waits)
    }

    @Test
    fun olderSameServerResponseCannotOverwriteSnapshotButStillCarriesGlobalGeneration() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var callCount = 0
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(
                    serverId: ServerId,
                    keys: List<String>
                ): HomeNetworkResponse =
                    when (++callCount) {
                        1 -> {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                            ok(
                                """{"evaluations":[{"key":"$SERVER_LABS_UI_FEATURE_FLAG_KEY","enabled":false,"reason":"kill_switch"}]}"""
                            )
                        }
                        else ->
                            ok(
                                """{"evaluations":[{"key":"$SERVER_LABS_UI_FEATURE_FLAG_KEY","enabled":true,"reason":"default"}]}"""
                            )
                    }
            }
        val evaluations = mutableListOf<Triple<Boolean, String?, Long>>()
        val diagnostics = mutableListOf<String>()
        val flags =
            SharedServerFeatureFlags(
                api = api,
                diagnosticsLogger = diagnostics::add,
                onEvaluation = { _, _, enabled, reason, _, _, generation ->
                    evaluations += Triple(enabled, reason, generation)
                }
            )

        val first = async { flags.prefetch(server, forceRefresh = true) }
        firstStarted.await()
        val second = async { flags.prefetch(server, forceRefresh = true) }
        second.await()
        releaseFirst.complete(Unit)
        first.await()

        assertTrue(flags.isEnabled(server, SERVER_LABS_UI_FEATURE_FLAG_KEY))
        assertEquals(listOf(true to "default", false to "kill_switch"), evaluations.map { it.first to it.second })
        assertTrue(evaluations[0].third > evaluations[1].third)
        assertTrue(diagnostics.any { it.contains("stale_ignored") })
    }

    @Test
    fun newerFailedRequestDoesNotDiscardAnOlderAuthoritativeResponse() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        var callCount = 0
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(
                    serverId: ServerId,
                    keys: List<String>
                ): HomeNetworkResponse =
                    when (++callCount) {
                        1 -> {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                            ok(
                                """{"evaluations":[{"key":"$SERVER_LABS_UI_FEATURE_FLAG_KEY","enabled":false,"reason":"kill_switch"}]}"""
                            )
                        }
                        else -> HomeNetworkResponse(code = 500, bodyText = null)
                    }
            }
        val evaluations = mutableListOf<Triple<Boolean, String?, Long>>()
        val flags =
            SharedServerFeatureFlags(api = api) { _, _, enabled, reason, _, _, generation ->
                evaluations += Triple(enabled, reason, generation)
            }

        val first = async { flags.prefetch(server, forceRefresh = true) }
        firstStarted.await()
        val second = async { flags.prefetch(server, forceRefresh = true) }
        second.await()
        releaseFirst.complete(Unit)
        first.await()

        assertFalse(flags.isEnabled(server, SERVER_LABS_UI_FEATURE_FLAG_KEY))
        assertEquals(listOf(false to "kill_switch"), evaluations.map { it.first to it.second })
        assertTrue(evaluations.single().third > 0L)
    }

    @Test
    fun failedFetchLeavesFlagsOffNeverThrows() = runBlocking {
        val flags = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        val snapshot = flags.prefetch(server)
        assertFalse(snapshot.resolved) // failed -> stays Unresolved, ordinary flags default off (feature stays dark)
        assertFalse(flags.isEnabled(server, SERVER_LABS_UI_FEATURE_FLAG_KEY))
    }

    @Test
    fun malformedBodyDoesNotThrow() = runBlocking {
        val flags = SharedServerFeatureFlags(FakeApi(ok("not-json")))
        assertFalse(flags.prefetch(server).resolved)
    }

    // Captures the raw request body the network API encodes, so we can assert the wire contract directly.
    private class BodyCapturingClient(private val response: HomeNetworkResponse) : RaftNetworkClient {
        var lastBody: String? = null
        var lastPath: String? = null
        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            lastPath = path
            lastBody = bodyText
            return response
        }
    }

    @Test
    fun networkApiSendsMobilePlatformInRequestBody() = runBlocking {
        // slock #186: the server evaluates a `platform` rule stage; the mobile client must report "mobile"
        // so a mobile-only rollout targets this client and not web.
        val client = BodyCapturingClient(ok("""{"evaluations":[]}"""))
        RaftFeatureFlagsNetworkApi(client).evaluate(server, REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        val body = client.lastBody ?: error("no request body captured")
        assertEquals("feature-flags/evaluate", client.lastPath)
        assertTrue(body.contains("\"platform\":\"mobile\""), "request must send platform=mobile, got: $body")
        assertTrue(body.contains("\"serverId\":\"s1\""), "request must send serverId, got: $body")
    }

    @Test
    fun networkApiSendsClientContextForOsAndBuildTargeting() = runBlocking {
        // task #1144: server rules can require an OS and a minimum build; the client reports both.
        val client = BodyCapturingClient(ok("""{"evaluations":[]}"""))
        RaftFeatureFlagsNetworkApi(client) {
            FeatureFlagClientContext(os = "android", appVersion = "1.12.0", buildNumber = "1120131", buildType = "alpha")
        }.evaluate(server, REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        val body = Json.parseToJsonElement(client.lastBody ?: error("no request body captured")).jsonObject
        assertEquals("android", body["os"]?.jsonPrimitive?.content)
        assertEquals("1.12.0", body["appVersion"]?.jsonPrimitive?.content)
        assertEquals("1120131", body["buildNumber"]?.jsonPrimitive?.content)
        assertEquals("alpha", body["buildType"]?.jsonPrimitive?.content)
        assertEquals("mobile", body["platform"]?.jsonPrimitive?.content)
    }

    @Test
    fun missingAppIdentityIsSentAsNullNotAsAGuess() = runBlocking {
        val client = BodyCapturingClient(ok("""{"evaluations":[]}"""))
        RaftFeatureFlagsNetworkApi(client) {
            FeatureFlagClientContext(os = "ios", appVersion = null, buildNumber = null, buildType = null)
        }.evaluate(server, REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        val body = Json.parseToJsonElement(client.lastBody ?: error("no request body captured")).jsonObject
        assertEquals("ios", body["os"]?.jsonPrimitive?.content)
        assertEquals(JsonNull, body["buildNumber"])
        assertEquals(JsonNull, body["appVersion"])
    }

    @Test
    fun networkApiSendsSingleRequestWhenWithinServerBatchLimit() = runBlocking {
        val capturedKeys = mutableListOf<List<String>>()
        val client =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?
                ): HomeNetworkResponse {
                    val obj = Json.parseToJsonElement(bodyText ?: error("missing body")).jsonObject
                    capturedKeys += obj["keys"]!!.jsonArray.map { it.jsonPrimitive.content }
                    return ok("""{"evaluations":[]}""")
                }
            }
        val exactLimitKeys = (1..FEATURE_FLAG_EVALUATE_MAX_BATCH_SIZE).map { "flag_$it" }
        val response = RaftFeatureFlagsNetworkApi(client).evaluate(server, exactLimitKeys)
        assertEquals(200, response.code)
        assertEquals(1, capturedKeys.size)
        assertEquals(exactLimitKeys, capturedKeys.single())
    }

    @Test
    fun networkApiChunksRequestsAtServerBatchLimitAndMergesEvaluations() = runBlocking {
        val lock = SynchronizedObject()
        val capturedBatches = mutableListOf<List<String>>()
        val capturedBodies = mutableListOf<String>()
        val client =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?
                ): HomeNetworkResponse {
                    if (path == CLIENT_CONFIG_PATH) {
                        return HomeNetworkResponse(code = 404, bodyText = null)
                    }
                    val raw = bodyText ?: error("missing body")
                    val obj = Json.parseToJsonElement(raw).jsonObject
                    val batchKeys = obj["keys"]!!.jsonArray.map { it.jsonPrimitive.content }
                    synchronized(lock) {
                        capturedBodies += raw
                        capturedBatches += batchKeys
                    }
                    assertTrue(batchKeys.size in 1..FEATURE_FLAG_EVALUATE_MAX_BATCH_SIZE, "batch exceeded 50 keys: ${batchKeys.size}")
                    val evals = batchKeys.joinToString(",") { key ->
                        val enabled = key == "flag_1" || key == "flag_75"
                        val variant = if (key == "flag_75") ""","variant":"v75"""" else ""
                        """{"key":"$key","enabled":$enabled,"reason":"server_rule"$variant}"""
                    }
                    return ok("""{"evaluations":[$evals]}""")
                }
            }
        val manyKeys = (1..75).map { "flag_$it" } + listOf("flag_1", "flag_75")
        val api =
            RaftFeatureFlagsNetworkApi(client) {
                FeatureFlagClientContext(os = "android", appVersion = "1.31.0", buildNumber = "13100002", buildType = "alpha")
            }
        val flags = SharedServerFeatureFlags(api = api, keys = manyKeys)
        val snapshot = flags.prefetch(server)

        assertTrue(snapshot.resolved)
        assertEquals(2, capturedBatches.size)
        assertEquals(listOf(25, 50), capturedBatches.map { it.size }.sorted())
        assertEquals(75, capturedBatches.flatten().size)
        assertEquals((1..75).map { "flag_$it" }.toSet(), capturedBatches.flatten().toSet())
        for (raw in capturedBodies) {
            val obj = Json.parseToJsonElement(raw).jsonObject
            assertEquals("mobile", obj["platform"]?.jsonPrimitive?.content)
            assertEquals("s1", obj["serverId"]?.jsonPrimitive?.content)
            assertEquals("android", obj["os"]?.jsonPrimitive?.content)
            assertEquals("1.31.0", obj["appVersion"]?.jsonPrimitive?.content)
            assertEquals("13100002", obj["buildNumber"]?.jsonPrimitive?.content)
            assertEquals("alpha", obj["buildType"]?.jsonPrimitive?.content)
        }
        assertTrue(flags.isEnabled(server, "flag_1"))
        assertFalse(flags.isEnabled(server, "flag_50"))
        assertTrue(flags.isEnabled(server, "flag_75"))
        assertEquals("v75", snapshot.variant("flag_75"))
    }

    @Test
    fun networkApiFailsClosedWhenAnyChunkFailsHttp() = runBlocking {
        val client =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?
                ): HomeNetworkResponse =
                    when {
                        path == CLIENT_CONFIG_PATH -> HomeNetworkResponse(code = 404, bodyText = null)
                        bodyText?.contains("\"flag_51\"") == true -> HomeNetworkResponse(code = 500, bodyText = null)
                        else -> ok("""{"evaluations":[{"key":"flag_1","enabled":true}]}""")
                    }
            }
        val keys = (1..60).map { "flag_$it" }
        val flags = SharedServerFeatureFlags(api = RaftFeatureFlagsNetworkApi(client), keys = keys)
        val snapshot = flags.prefetch(server)
        assertFalse(snapshot.resolved)
        assertFalse(flags.isEnabled(server, "flag_1"))
    }

    @Test
    fun networkApiFailsClosedWhenAnyChunkIsMalformedJson() = runBlocking {
        val client =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?
                ): HomeNetworkResponse =
                    when {
                        path == CLIENT_CONFIG_PATH -> HomeNetworkResponse(code = 404, bodyText = null)
                        bodyText?.contains("\"flag_51\"") == true -> ok("not-json")
                        else -> ok("""{"evaluations":[{"key":"flag_1","enabled":true}]}""")
                    }
            }
        val keys = (1..60).map { "flag_$it" }
        val flags = SharedServerFeatureFlags(api = RaftFeatureFlagsNetworkApi(client), keys = keys)
        val snapshot = flags.prefetch(server)
        assertFalse(snapshot.resolved)
        assertFalse(flags.isEnabled(server, "flag_1"))
    }

    @Test
    fun productionClientContextReadsTheUserAgentIdentity() {
        try {
            RaftAppIdentityRegistry.install(
                RaftAppIdentity(name = "Raft", version = " 1.12.0 ", buildNumber = "1120131", buildType = "")
            )
            val context = currentFeatureFlagClientContext()
            assertTrue(context.os in setOf("android", "ios", "ohos"), context.os)
            assertEquals("1.12.0", context.appVersion)
            assertEquals("1120131", context.buildNumber)
            assertEquals(null, context.buildType) // blank is unknown, not ""

            RaftAppIdentityRegistry.install(null)
            // Android installs no platform fallback, so the identity stays unknown; iOS reads its bundle.
            if (currentFeatureFlagClientContext().os == "android") {
                assertEquals(null, currentFeatureFlagClientContext().buildNumber)
            }
        } finally {
            RaftAppIdentityRegistry.resetForTest()
        }
    }

    @Test
    fun earlyAccessFlagsDefaultOffAggregateAcrossServersResolveVariantAndPersistLastKnown() = runBlocking {
        assertEquals("mobile_early_access_visible_v0", MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY)
        assertEquals("mobile_early_access_default_on_v0", MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY)
        assertEquals("beta", DEFAULT_MOBILE_EARLY_ACCESS_CHANNEL)
        assertTrue(MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertTrue(MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertTrue(MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertTrue(MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        // Variant normalization accepts valid release channel slugs and rejects production/retired/malformed values.
        assertEquals("beta", normalizeMobileEarlyAccessChannelVariant("beta"))
        assertEquals("beta", normalizeMobileEarlyAccessChannelVariant(" BETA "))
        assertEquals("canary", normalizeMobileEarlyAccessChannelVariant("canary"))
        assertEquals("canary-1", normalizeMobileEarlyAccessChannelVariant("canary-1"))
        assertEquals("alpha", normalizeMobileEarlyAccessChannelVariant("alpha"))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant(null))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant(""))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant("   "))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant("main"))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant("preview"))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant("debug"))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant("nightly"))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant("alpha-delta"))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant("../bad"))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant("bad/channel"))
        assertEquals(null, normalizeMobileEarlyAccessChannelVariant("bad_slug"))

        val disk = InMemoryRaftKeyValueStore()
        val binding = ServerFeatureFlagLastKnownBinding("https://api.raft.build", "user-1")
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    when (serverId.value) {
                        "srv-default-only" ->
                            ok(
                                """{"evaluations":[{"key":"$MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY","enabled":false},{"key":"$MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY","enabled":true,"variant":"canary"}]}"""
                            )
                        "srv-visible-only" ->
                            ok(
                                """{"evaluations":[{"key":"$MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY","enabled":true},{"key":"$MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY","enabled":false}]}"""
                            )
                        "srv-both" ->
                            ok(
                                """{"evaluations":[{"key":"$MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY","enabled":true,"variant":"beta"},{"key":"$MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY","enabled":true,"variant":"canary"}]}"""
                            )
                        "srv-canary-visible" ->
                            ok(
                                """{"evaluations":[{"key":"$MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY","enabled":true,"variant":"canary"},{"key":"$MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY","enabled":true}]}"""
                            )
                        "srv-canary-default-on" ->
                            ok(
                                """{"evaluations":[{"key":"$MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY","enabled":true,"variant":"../bad"},{"key":"$MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY","enabled":true,"variant":"canary"}]}"""
                            )
                        "srv-invalid-variants" ->
                            ok(
                                """{"evaluations":[{"key":"$MOBILE_EARLY_ACCESS_VISIBLE_FEATURE_FLAG_KEY","enabled":true,"variant":"main"},{"key":"$MOBILE_EARLY_ACCESS_DEFAULT_ON_FEATURE_FLAG_KEY","enabled":true,"variant":"../bad"}]}"""
                            )
                        else -> ok("""{"evaluations":[]}""")
                    }
            }

        val flags =
            SharedServerFeatureFlags(
                api = api,
                lastKnown = ServerFeatureFlagLastKnownStore(store = disk, currentBinding = { binding }),
            )
        assertEquals(RaftEarlyAccessFlagPolicy(), flags.earlyAccessPolicy(emptyList()))
        assertEquals(RaftEarlyAccessFlagPolicy(), flags.earlyAccessPolicy(listOf("srv-none")))

        // defaultOn without visible stays false/false with default fallback channel.
        flags.prefetch(ServerId("srv-default-only"))
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = false, defaultOn = false, channel = "beta"),
            flags.earlyAccessPolicy(listOf("srv-default-only"))
        )

        // visible-only without variant falls back to default "beta".
        flags.prefetch(ServerId("srv-visible-only"))
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = true, defaultOn = false, channel = "beta"),
            flags.earlyAccessPolicy(listOf("srv-none", "srv-visible-only"))
        )

        // Visible flag variant takes precedence over default-on flag variant.
        flags.prefetch(ServerId("srv-both"))
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = true, defaultOn = true, channel = "beta"),
            flags.earlyAccessPolicy(listOf("srv-none", "srv-both"))
        )

        // Custom channel variant ("canary") on visibility flag propagates cleanly.
        flags.prefetch(ServerId("srv-canary-visible"))
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = true, defaultOn = true, channel = "canary"),
            flags.earlyAccessPolicy(listOf("srv-none", "srv-canary-visible"))
        )

        // Invalid visibility variant falls through to valid default-on variant ("canary").
        flags.prefetch(ServerId("srv-canary-default-on"))
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = true, defaultOn = true, channel = "canary"),
            flags.earlyAccessPolicy(listOf("srv-canary-default-on"))
        )

        // Invalid variants on both flags safely fall back to "beta".
        flags.prefetch(ServerId("srv-invalid-variants"))
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = true, defaultOn = true, channel = "beta"),
            flags.earlyAccessPolicy(listOf("srv-invalid-variants"))
        )

        // Cold restart reads persisted last-known evaluations AND variants offline until refreshed.
        val coldStart =
            SharedServerFeatureFlags(
                api = FakeApi(HomeNetworkResponse(code = 0, bodyText = null)),
                lastKnown = ServerFeatureFlagLastKnownStore(store = disk, currentBinding = { binding }),
            )
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = true, defaultOn = true, channel = "canary"),
            coldStart.earlyAccessPolicy(listOf("srv-none", "srv-canary-visible"))
        )
        assertEquals(
            RaftEarlyAccessFlagPolicy(visible = true, defaultOn = true, channel = "beta"),
            coldStart.earlyAccessPolicy(listOf("srv-none", "srv-both"))
        )
    }

    @Test
    fun clientErrorAndWebViewTraceSampleFlagsAreEvaluatedSeparatelyFromProductFlags() = runTest {
        val expectedKeys =
            listOf(
                "trace_sample.mobile.http_error",
                "trace_sample.mobile.ui_error",
                "trace_sample.mobile.webview",
                "trace_sample.mobile.web_container",
                "trace_sample.mobile",
                "trace_sample",
            )
        for (key in expectedKeys) {
            assertTrue(key in REGISTERED_TRACE_SAMPLE_FEATURE_FLAG_KEYS, "missing trace-sample key: $key")
            assertFalse(key in REGISTERED_SERVER_FEATURE_FLAG_KEYS, "trace-sample key leaked into product batch: $key")
        }
        val requests = mutableListOf<List<String>>()
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
                    requests += keys
                    return if (keys == REGISTERED_TRACE_SAMPLE_FEATURE_FLAG_KEYS) {
                        ok(
                            """{"evaluations":[
                                {"key":"trace_sample.mobile.http_error","enabled":true,"reason":"platform_rule","variant":"0.5"},
                                {"key":"trace_sample.mobile.ui_error","enabled":false,"reason":"kill_switch"},
                                {"key":"trace_sample.mobile.webview","enabled":true,"reason":"platform_rule","variant":"0.2"},
                                {"key":"trace_sample.mobile.web_container","enabled":true,"reason":"platform_rule","variant":"0.75"}
                            ]}"""
                        )
                    } else {
                        ok("""{"evaluations":[{"key":"$AGENT_LOUNGE_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""")
                    }
                }
            }
        val flags = SharedServerFeatureFlags(api)
        val revisionBefore = flags.snapshotRevision.value
        val traceSnapshot = flags.prefetchTraceSampling(server)
        assertTrue(traceSnapshot.resolved)
        assertEquals(revisionBefore, flags.snapshotRevision.value, "trace sampling must not bump product snapshotRevision")
        assertFalse(flags.snapshotFor(server).resolved, "product snapshot stays independent of trace sampling")
        assertEquals(traceSnapshot, flags.traceSampleSnapshotFor(server))
        assertEquals(0.5, resolveActiveServerTraceSampleRate(server.value, MOBILE_HTTP_ERROR_TRACE_NAME, 1.0, flags = traceSnapshot))
        assertEquals(0.0, resolveActiveServerTraceSampleRate(server.value, MOBILE_UI_ERROR_TRACE_NAME, 1.0, flags = traceSnapshot))
        assertEquals(0.2, resolveActiveServerTraceSampleRate(server.value, MOBILE_WEBVIEW_TRACE_NAME, 0.1, flags = traceSnapshot))
        assertEquals(0.75, resolveActiveServerTraceSampleRate(server.value, MOBILE_WEB_CONTAINER_TRACE_NAME, 1.0, flags = traceSnapshot))

        val productSnapshot = flags.prefetch(server)
        assertTrue(productSnapshot.resolved)
        assertTrue(flags.isEnabled(server, AGENT_LOUNGE_FEATURE_FLAG_KEY))
        assertEquals(listOf(REGISTERED_TRACE_SAMPLE_FEATURE_FLAG_KEYS, REGISTERED_SERVER_FEATURE_FLAG_KEYS), requests)

        // Trace sampling failure never disturbs resolved product flags.
        val failingTraceApi =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    if (keys == REGISTERED_TRACE_SAMPLE_FEATURE_FLAG_KEYS) {
                        HomeNetworkResponse(code = 500, bodyText = null)
                    } else {
                        ok("""{"evaluations":[{"key":"$AGENT_LOUNGE_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""")
                    }
            }
        val isolated = SharedServerFeatureFlags(failingTraceApi)
        assertTrue(isolated.prefetch(server).resolved)
        assertFalse(isolated.prefetchTraceSampling(server).resolved)
        assertTrue(isolated.isEnabled(server, AGENT_LOUNGE_FEATURE_FLAG_KEY))
        assertFalse(isolated.traceSampleSnapshotFor(server).resolved)
    }

    @Test
    fun workerV1FlagDefaultsOffAndFollowsPerServerEvaluation() = runTest {
        assertEquals("worker_v1", WORKER_V1_FEATURE_FLAG_KEY)
        assertTrue(WORKER_V1_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(WORKER_V1_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(WORKER_V1_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$WORKER_V1_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}"""))
            )
        assertFalse(enabled.isWorkerV1Enabled(null))
        assertFalse(enabled.isWorkerV1Enabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isWorkerV1Enabled(server))
        assertFalse(enabled.isWorkerV1Enabled(ServerId("s2")), "other server stays OFF until evaluated")

        val missing = SharedServerFeatureFlags(FakeApi(ok("""{"evaluations":[]}""")))
        missing.prefetch(server)
        assertFalse(missing.isWorkerV1Enabled(server), "missing_flag stays OFF")

        val defaultOff =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$WORKER_V1_FEATURE_FLAG_KEY","enabled":false,"reason":"default"}]}"""))
            )
        defaultOff.prefetch(server)
        assertFalse(defaultOff.isWorkerV1Enabled(server))

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isWorkerV1Enabled(server))

        val overridden =
            SharedServerFeatureFlags(
                api = FakeApi(ok("""{"evaluations":[{"key":"$WORKER_V1_FEATURE_FLAG_KEY","enabled":true}]}""")),
                diagnosticOverride = { _, key, eff -> if (key == WORKER_V1_FEATURE_FLAG_KEY) false else eff },
            )
        overridden.prefetch(server)
        assertFalse(overridden.isWorkerV1Enabled(server))
    }

    @Test
    fun dmMainTimelineLabFlagDefaultsOffAndFollowsPerServerEvaluation() = runTest {
        assertEquals("dm_main_timeline_lab_v0", DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY)
        assertTrue(DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY","enabled":true,"reason":"lab"}]}"""))
            )
        assertFalse(enabled.isDmMainTimelineLabEnabled(null))
        assertFalse(enabled.isDmMainTimelineLabEnabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isDmMainTimelineLabEnabled(server))
        assertFalse(enabled.isDmMainTimelineLabEnabled(ServerId("s2")), "other server stays OFF until evaluated")

        val missing = SharedServerFeatureFlags(FakeApi(ok("""{"evaluations":[]}""")))
        missing.prefetch(server)
        assertFalse(missing.isDmMainTimelineLabEnabled(server), "missing_flag stays OFF")

        val defaultOff =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY","enabled":false,"reason":"default"}]}"""))
            )
        defaultOff.prefetch(server)
        assertFalse(defaultOff.isDmMainTimelineLabEnabled(server))

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isDmMainTimelineLabEnabled(server))

        val overridden =
            SharedServerFeatureFlags(
                api = FakeApi(ok("""{"evaluations":[{"key":"$DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY","enabled":true}]}""")),
                diagnosticOverride = { _, key, eff -> if (key == DM_MAIN_TIMELINE_LAB_FEATURE_FLAG_KEY) false else eff },
            )
        overridden.prefetch(server)
        assertFalse(overridden.isDmMainTimelineLabEnabled(server))
    }

    @Test
    fun peopleActivityRowsFlagDefaultsOffAndFollowsPerServerEvaluation() = runTest {
        assertEquals("people_activity_rows_v0", PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY)
        assertTrue(PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$PEOPLE_ACTIVITY_ROWS_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}"""))
            )
        assertFalse(enabled.isPeopleActivityRowsEnabled(null))
        assertFalse(enabled.isPeopleActivityRowsEnabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isPeopleActivityRowsEnabled(server))
        assertFalse(enabled.isPeopleActivityRowsEnabled(ServerId("s2")))
    }

    @Test
    fun dataExportV0FlagDefaultsOffAndFollowsPerServerAndAccountEvaluation() = runTest {
        assertEquals("data_export_v0", DATA_EXPORT_FEATURE_FLAG_KEY)
        assertTrue(DATA_EXPORT_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(DATA_EXPORT_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(DATA_EXPORT_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    when (serverId.value) {
                        "s1" ->
                            ok("""{"evaluations":[{"key":"$DATA_EXPORT_FEATURE_FLAG_KEY","enabled":false,"reason":"default"}]}""")
                        "s2" ->
                            ok("""{"evaluations":[{"key":"$DATA_EXPORT_FEATURE_FLAG_KEY","enabled":true,"reason":"user_rule"}]}""")
                        else -> ok("""{"evaluations":[]}""")
                    }
            }
        val flags = SharedServerFeatureFlags(api)

        assertFalse(flags.isDataExportEnabled(null))
        assertFalse(flags.isDataExportEnabled(ServerId("s1")), "unresolved defaults OFF")
        assertFalse(flags.isDataExportEnabledForAccount(emptyList()))
        assertFalse(flags.isDataExportEnabledForAccount(listOf("s1", "s2")), "unresolved account defaults OFF")

        flags.prefetch(ServerId("s1"))
        assertFalse(flags.isDataExportEnabled(ServerId("s1")))
        assertFalse(flags.isDataExportEnabledForAccount(listOf("s1", "s2")))

        flags.prefetch(ServerId("s2"))
        assertTrue(flags.isDataExportEnabled(ServerId("s2")))
        assertFalse(flags.isDataExportEnabled(ServerId("s1")))
        assertTrue(flags.isDataExportEnabledForAccount(listOf("s1", "s2")))
        assertTrue(flags.isDataExportEnabledForAccount(listOf("  s2  ", "")))

        val missing = SharedServerFeatureFlags(FakeApi(ok("""{"evaluations":[]}""")))
        missing.prefetch(server)
        assertFalse(missing.isDataExportEnabled(server), "missing_flag stays OFF")

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isDataExportEnabled(server))

        val overridden =
            SharedServerFeatureFlags(
                api = FakeApi(ok("""{"evaluations":[{"key":"$DATA_EXPORT_FEATURE_FLAG_KEY","enabled":true}]}""")),
                diagnosticOverride = { _, key, eff -> if (key == DATA_EXPORT_FEATURE_FLAG_KEY) false else eff },
            )
        overridden.prefetch(server)
        assertFalse(overridden.isDataExportEnabled(server))
    }

    @Test
    fun taskWaitingOnYouFlagDefaultsOffAndFollowsServerEvaluation() = runTest {
        assertEquals("task_waiting_on_you_v0", TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY)
        assertTrue(TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}"""))
            )
        assertFalse(enabled.isTaskWaitingOnYouEnabled(null))
        assertFalse(enabled.isTaskWaitingOnYouEnabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isTaskWaitingOnYouEnabled(server))
        assertFalse(enabled.isTaskWaitingOnYouEnabled(ServerId("s2")), "other server stays OFF until evaluated")

        val missing = SharedServerFeatureFlags(FakeApi(ok("""{"evaluations":[]}""")))
        missing.prefetch(server)
        assertFalse(missing.isTaskWaitingOnYouEnabled(server), "missing_flag stays OFF")

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isTaskWaitingOnYouEnabled(server))

        val overridden =
            SharedServerFeatureFlags(
                api = FakeApi(ok("""{"evaluations":[{"key":"$TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY","enabled":true}]}""")),
                diagnosticOverride = { _, key, eff -> if (key == TASK_WAITING_ON_YOU_FEATURE_FLAG_KEY) false else eff },
            )
        overridden.prefetch(server)
        assertFalse(overridden.isTaskWaitingOnYouEnabled(server))
    }

    @Test
    fun mcpPersonalAccountsDefaultsOffAndHonorsServerEvaluation() = runTest {
        assertEquals("mcp_personal_accounts", MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY)
        assertTrue(MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)

        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    when (serverId.value) {
                        "s1" ->
                            ok("""{"evaluations":[{"key":"$MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY","enabled":false,"reason":"default"}]}""")
                        "s2" ->
                            ok("""{"evaluations":[{"key":"$MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""")
                        else -> ok("""{"evaluations":[]}""")
                    }
            }
        val flags = SharedServerFeatureFlags(api)

        assertFalse(flags.isMcpPersonalAccountsEnabled(null))
        assertFalse(flags.isMcpPersonalAccountsEnabled(ServerId("s1")), "unresolved defaults OFF")

        flags.prefetch(ServerId("s1"))
        assertFalse(flags.isMcpPersonalAccountsEnabled(ServerId("s1")))

        flags.prefetch(ServerId("s2"))
        assertTrue(flags.isMcpPersonalAccountsEnabled(ServerId("s2")))
        assertFalse(flags.isMcpPersonalAccountsEnabled(ServerId("s1")))

        val missing = SharedServerFeatureFlags(FakeApi(ok("""{"evaluations":[]}""")))
        missing.prefetch(server)
        assertFalse(missing.isMcpPersonalAccountsEnabled(server), "missing_flag stays OFF")

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isMcpPersonalAccountsEnabled(server))

        val overridden =
            SharedServerFeatureFlags(
                api = FakeApi(ok("""{"evaluations":[{"key":"$MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY","enabled":true}]}""")),
                diagnosticOverride = { _, key, eff -> if (key == MCP_PERSONAL_ACCOUNTS_FEATURE_FLAG_KEY) false else eff },
            )
        overridden.prefetch(server)
        assertFalse(overridden.isMcpPersonalAccountsEnabled(server))
    }

    @Test
    fun voiceDictationV1FlagDefaultsOffAndFollowsPerServerEvaluation() = runTest {
        assertEquals("voice_dictation_v1", VOICE_DICTATION_V1_FEATURE_FLAG_KEY)
        assertTrue(VOICE_DICTATION_V1_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(VOICE_DICTATION_V1_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(VOICE_DICTATION_V1_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}"""))
            )
        assertFalse(enabled.isVoiceDictationEnabled(null))
        assertFalse(enabled.isVoiceDictationEnabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isVoiceDictationEnabled(server))
        assertFalse(enabled.isVoiceDictationEnabled(ServerId("s2")), "other server stays OFF until evaluated")

        val missing = SharedServerFeatureFlags(FakeApi(ok("""{"evaluations":[]}""")))
        missing.prefetch(server)
        assertFalse(missing.isVoiceDictationEnabled(server), "missing_flag stays OFF")

        val defaultOff =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":false,"reason":"default"}]}"""))
            )
        defaultOff.prefetch(server)
        assertFalse(defaultOff.isVoiceDictationEnabled(server))

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isVoiceDictationEnabled(server))

        val overriddenOff =
            SharedServerFeatureFlags(
                api = FakeApi(ok("""{"evaluations":[{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":true}]}""")),
                diagnosticOverride = { _, key, eff -> if (key == VOICE_DICTATION_V1_FEATURE_FLAG_KEY) false else eff },
            )
        overriddenOff.prefetch(server)
        assertFalse(overriddenOff.isVoiceDictationEnabled(server))

        val overriddenOn =
            SharedServerFeatureFlags(
                api = FakeApi(ok("""{"evaluations":[{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":false}]}""")),
                diagnosticOverride = { _, key, eff -> if (key == VOICE_DICTATION_V1_FEATURE_FLAG_KEY) true else eff },
            )
        overriddenOn.prefetch(server)
        assertTrue(overriddenOn.isVoiceDictationEnabled(server))
    }

    @Test
    fun referralSourcePromptFlagDefaultsOffAndFollowsPerServerEvaluation() = runTest {
        assertEquals("referral_source_prompt_v0", REFERRAL_SOURCE_PROMPT_FEATURE_FLAG_KEY)
        assertTrue(REFERRAL_SOURCE_PROMPT_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(REFERRAL_SOURCE_PROMPT_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(REFERRAL_SOURCE_PROMPT_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$REFERRAL_SOURCE_PROMPT_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}"""))
            )
        assertFalse(enabled.isReferralSourcePromptEnabled(null))
        assertFalse(enabled.isReferralSourcePromptEnabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isReferralSourcePromptEnabled(server))

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isReferralSourcePromptEnabled(server))
    }

    @Test
    fun toAnswerListFlagDefaultsOffAndFollowsPerServerEvaluation() = runTest {
        assertEquals("to_answer_list", TO_ANSWER_LIST_FEATURE_FLAG_KEY)
        assertTrue(TO_ANSWER_LIST_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(TO_ANSWER_LIST_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(TO_ANSWER_LIST_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$TO_ANSWER_LIST_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}"""))
            )
        assertFalse(enabled.isToAnswerListEnabled(null))
        assertFalse(enabled.isToAnswerListEnabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isToAnswerListEnabled(server))
        assertFalse(enabled.isToAnswerListEnabled(ServerId("s2")), "other server stays OFF until evaluated")

        val missing = SharedServerFeatureFlags(FakeApi(ok("""{"evaluations":[]}""")))
        missing.prefetch(server)
        assertFalse(missing.isToAnswerListEnabled(server), "missing_flag stays OFF")

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isToAnswerListEnabled(server))

        val overridden =
            SharedServerFeatureFlags(
                api = FakeApi(ok("""{"evaluations":[{"key":"$TO_ANSWER_LIST_FEATURE_FLAG_KEY","enabled":true}]}""")),
                diagnosticOverride = { _, key, eff -> if (key == TO_ANSWER_LIST_FEATURE_FLAG_KEY) false else eff },
            )
        overridden.prefetch(server)
        assertFalse(overridden.isToAnswerListEnabled(server))
    }

    @Test
    fun snapshotRevisionIsGloballyUniqueAcrossInstancesToAvoidCollectAsStateCollisions() = runTest {
        val offFlags =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":false,"reason":"rule"}]}""")),
            )
        val onFlags =
            SharedServerFeatureFlags(
                FakeApi(ok("""{"evaluations":[{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":true,"reason":"rule"}]}""")),
            )
        val offBefore = offFlags.snapshotRevision.value
        val onBefore = onFlags.snapshotRevision.value
        assertTrue(onBefore > offBefore)

        offFlags.prefetch(server)
        val offAfter = offFlags.snapshotRevision.value
        assertTrue(offAfter > offBefore)

        onFlags.prefetch(server)
        val onAfter = onFlags.snapshotRevision.value
        assertTrue(onAfter > onBefore)
        assertTrue(onAfter != offAfter, "separate SharedServerFeatureFlags instances must not emit colliding revisions")
    }

    @Test
    fun clearAllClearsSnapshotsChildStoresAndFencesInFlightEvaluations(): Unit = runBlocking {
        val serverB = ServerId("s2")
        val releaseForceRefresh = CompletableDeferred<Unit>()
        val forceRefreshStarted = CompletableDeferred<Unit>()
        val releaseSharedPrefetch = CompletableDeferred<Unit>()
        val sharedPrefetchStarted = CompletableDeferred<Unit>()
        var callPhase = 0
        val observedEvalKeys = mutableListOf<String>()

        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
                    if (serverId == serverB) {
                        return HomeNetworkResponse(code = 500, bodyText = null)
                    }
                    if (keys == REGISTERED_TRACE_SAMPLE_FEATURE_FLAG_KEYS) {
                        return ok("""{"evaluations":[{"key":"trace_sample.mobile.thread_open","enabled":true,"reason":"rule","variant":"0.5"}]}""")
                    }
                    if (keys == listOf(MOBILE_DICTATION_CORE_LEGACY_FEATURE_FLAG_KEY)) {
                        return ok("""{"evaluations":[{"key":"$MOBILE_DICTATION_CORE_LEGACY_FEATURE_FLAG_KEY","enabled":true,"reason":"rule"}]}""")
                    }
                    return when (callPhase) {
                        0 -> ok(
                            """{"evaluations":[
                                {"key":"$DATA_EXPORT_FEATURE_FLAG_KEY","enabled":true,"reason":"user_rule"},
                                {"key":"$WORKER_V1_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}
                            ]}""",
                        )
                        1 -> {
                            forceRefreshStarted.complete(Unit)
                            releaseForceRefresh.await()
                            ok("""{"evaluations":[{"key":"$DATA_EXPORT_FEATURE_FLAG_KEY","enabled":true,"reason":"stale_account_a"}]}""")
                        }
                        2 -> {
                            sharedPrefetchStarted.complete(Unit)
                            releaseSharedPrefetch.await()
                            ok("""{"evaluations":[{"key":"$DATA_EXPORT_FEATURE_FLAG_KEY","enabled":true,"reason":"stale_shared_a"}]}""")
                        }
                        else -> ok(
                            """{"evaluations":[{"key":"$DATA_EXPORT_FEATURE_FLAG_KEY","enabled":false,"reason":"account_b_rule"}]}""",
                        )
                    }
                }
            }

        val flags =
            SharedServerFeatureFlags(
                api = api,
                onEvaluation = { _, key, _, _, _, _, _ -> observedEvalKeys += key },
            )

        // Account A resolves product, trace-sampling, and legacy dictation flags; serverB settles failed.
        assertTrue(flags.prefetch(server).resolved)
        assertTrue(flags.prefetchTraceSampling(server).resolved)
        assertTrue(flags.prefetchVoiceDictationCoreLegacy(server).resolved)
        assertFalse(flags.prefetch(serverB).resolved)
        assertTrue(flags.isDataExportEnabled(server))
        assertTrue(flags.isDataExportEnabledForAccount(listOf(server.value)))
        assertTrue(flags.isWorkerV1Enabled(server))
        assertTrue(flags.traceSampleSnapshotFor(server).resolved)
        assertTrue(flags.isVoiceDictationCoreLegacyEnabled(server))
        assertTrue(flags.isDecisionUndetermined(serverB, WORKER_V1_FEATURE_FLAG_KEY))

        // Start an in-flight forceRefresh for Account A that will finish AFTER clearAll().
        callPhase = 1
        val staleForceRefresh = async { flags.prefetch(server, forceRefresh = true) }
        forceRefreshStarted.await()

        val revisionBeforeClear = flags.snapshotRevision.value
        observedEvalKeys.clear()
        flags.clearAll()

        assertTrue(flags.snapshotRevision.value > revisionBeforeClear, "clearAll must bump snapshotRevision")
        assertFalse(flags.snapshotFor(server).resolved, "product snapshot must be cleared")
        assertFalse(flags.isDataExportEnabled(server), "cleared data export flag defaults OFF")
        assertFalse(flags.isDataExportEnabledForAccount(listOf(server.value)), "account-level read must not see previous user")
        assertFalse(flags.isWorkerV1Enabled(server))
        assertFalse(flags.traceSampleSnapshotFor(server).resolved, "trace-sample child store must be cleared")
        assertFalse(flags.isVoiceDictationCoreLegacyEnabled(server), "dictation legacy child store must be cleared")
        assertFalse(flags.isDecisionUndetermined(serverB, WORKER_V1_FEATURE_FLAG_KEY))
        assertTrue(flags.isDecisionPending(serverB, WORKER_V1_FEATURE_FLAG_KEY))

        // Release Account A's stale forceRefresh response: clearEpoch fence must discard it.
        releaseForceRefresh.complete(Unit)
        val staleResult = staleForceRefresh.await()
        assertFalse(staleResult.resolved, "pre-clear in-flight forceRefresh must not publish after clearAll")
        assertFalse(flags.isDataExportEnabled(server))
        assertTrue(observedEvalKeys.isEmpty(), "fenced pre-clear response must not invoke onEvaluation")

        // Also verify clearAll cancels an in-flight shared prefetch.
        callPhase = 2
        val staleSharedPrefetch = async { runCatching { flags.prefetch(server) } }
        sharedPrefetchStarted.await()
        flags.clearAll()
        releaseSharedPrefetch.complete(Unit)
        val sharedOutcome = staleSharedPrefetch.await()
        assertTrue(sharedOutcome.isFailure && sharedOutcome.exceptionOrNull() is CancellationException)
        assertFalse(flags.snapshotFor(server).resolved)

        // Account B prefetches cleanly and observes its own OFF flag.
        callPhase = 3
        assertTrue(flags.prefetch(server).resolved)
        assertFalse(flags.isDataExportEnabled(server))
        assertFalse(flags.isDataExportEnabledForAccount(listOf(server.value)))
    }

    @Test
    fun clearAllFencesPreClearFailedForceRefreshAndCancelsUnstartedSharedPrefetchWithoutHanging(): Unit = runBlocking<Unit> {
        val failingStarted = CompletableDeferred<Unit>()
        val releaseFailing = CompletableDeferred<Unit>()
        val unstartedBlock = CompletableDeferred<Unit>()
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
                    if (serverId == ServerId("s-fail")) {
                        failingStarted.complete(Unit)
                        releaseFailing.await()
                        return HomeNetworkResponse(code = 500, bodyText = null)
                    }
                    unstartedBlock.await()
                    return ok("""{"evaluations":[{"key":"$DATA_EXPORT_FEATURE_FLAG_KEY","enabled":true}]}""")
                }
            }
        val flags = SharedServerFeatureFlags(api)

        // 1. Pre-clear failing forceRefresh arriving AFTER clearAll() must not mark post-clear server undetermined.
        val failServer = ServerId("s-fail")
        val inFlightFail = async { flags.prefetch(failServer, forceRefresh = true) }
        failingStarted.await()
        flags.clearAll()
        releaseFailing.complete(Unit)
        assertFalse(inFlightFail.await().resolved)
        assertFalse(flags.isDecisionUndetermined(failServer, WORKER_V1_FEATURE_FLAG_KEY))
        assertTrue(flags.isDecisionPending(failServer, WORKER_V1_FEATURE_FLAG_KEY))

        // 2. Cancelling shared prefetch immediately via clearAll() (even before ownerJob enters evaluate)
        // must cancel flight.result cleanly and never deadlock awaiters.
        repeat(16) { index ->
            val target = ServerId("s-race-$index")
            val waiter = async(start = CoroutineStart.UNDISPATCHED) { runCatching { flags.prefetch(target) } }
            flags.clearAll()
            val outcome = withTimeout(5_000L) { waiter.await() }
            assertTrue(
                outcome.isFailure && outcome.exceptionOrNull() is CancellationException,
                "shared prefetch cancelled by clearAll must fail with CancellationException rather than hang",
            )
            assertFalse(flags.snapshotFor(target).resolved)
        }
        unstartedBlock.complete(Unit)
    }

    @Test
    fun clearAllFencesClientConfig404BeforeLegacyFallback(): Unit = runBlocking {
        val forceStarted = CompletableDeferred<Unit>()
        val releaseForce = CompletableDeferred<Unit>()
        val sharedStarted = CompletableDeferred<Unit>()
        val releaseShared = CompletableDeferred<Unit>()
        var evaluateCalls = 0
        var phase = 0
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(
                    serverId: ServerId?,
                    ifNoneMatch: String?,
                ): HomeNetworkResponse {
                    when (phase) {
                        0 -> {
                            forceStarted.complete(Unit)
                            releaseForce.await()
                            return HomeNetworkResponse(code = 404, bodyText = null)
                        }
                        1 -> {
                            sharedStarted.complete(Unit)
                            releaseShared.await()
                            return HomeNetworkResponse(code = 404, bodyText = null)
                        }
                        else ->
                            return HomeNetworkResponse(
                                code = 200,
                                bodyText = """{"schemaVersion":1,"serverId":"${serverId?.value.orEmpty()}","flags":{"$WORKER_V1_FEATURE_FLAG_KEY":true},"variants":{},"traceSample":{}}""",
                            )
                    }
                }

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
                    evaluateCalls += 1
                    return ok("""{"evaluations":[{"key":"$WORKER_V1_FEATURE_FLAG_KEY","enabled":false}]}""")
                }
            }
        val flags = SharedServerFeatureFlags(api)

        // 1. forceRefresh hitting 404 after clearAll() must be fenced without calling legacy /evaluate or marking server unsupported.
        val inFlightForce = async { flags.prefetch(server, forceRefresh = true) }
        forceStarted.await()
        flags.clearAll()
        releaseForce.complete(Unit)
        assertFalse(inFlightForce.await().resolved)
        assertEquals(0, evaluateCalls, "fenced 404 forceRefresh must not fall through to legacy evaluate")

        // 2. Shared prefetch hitting 404 across clearAll() must cancel cleanly without calling legacy /evaluate.
        phase = 1
        val inFlightShared = async { runCatching { flags.prefetch(server) } }
        sharedStarted.await()
        flags.clearAll()
        releaseShared.complete(Unit)
        val sharedOutcome = withTimeout(5_000L) { inFlightShared.await() }
        assertTrue(
            sharedOutcome.isFailure && sharedOutcome.exceptionOrNull() is CancellationException,
            "shared prefetch across clearAll must fail with CancellationException",
        )
        assertEquals(0, evaluateCalls, "fenced 404 shared prefetch must not fall through to legacy evaluate")

        // 3. Post-clear epoch still uses /api/client-config (server was not poisoned as unsupported by pre-clear 404).
        phase = 2
        val fresh = flags.prefetch(server)
        assertTrue(fresh.resolved)
        assertTrue(fresh.isEnabled(WORKER_V1_FEATURE_FLAG_KEY))
        assertEquals(0, evaluateCalls)
    }

    @Test
    fun clearAllFencesConcurrentClientConfig404FallbackAndChildStorePrefetchesWithoutHanging(): Unit = runBlocking<Unit> {
        val gateLock = SynchronizedObject()
        var entered404 = CompletableDeferred<Unit>()
        val unstartedBlock = CompletableDeferred<Unit>()
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun fetchClientConfig(
                    serverId: ServerId?,
                    ifNoneMatch: String?,
                ): HomeNetworkResponse {
                    synchronized(gateLock) { entered404 }.complete(Unit)
                    return HomeNetworkResponse(code = 404, bodyText = null)
                }

                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
                    unstartedBlock.await()
                    return ok("""{"evaluations":[{"key":"$WORKER_V1_FEATURE_FLAG_KEY","enabled":true}]}""")
                }
            }
        val flags = SharedServerFeatureFlags(api)

        // Race clearAll() directly against the client-config 404 -> legacy/child-store fallback window
        // across all three prefetch entry points; none may register a post-clear flight and hang.
        try {
            repeat(64) { index ->
                val target = ServerId("s-fallback-race-$index")
                val gate = CompletableDeferred<Unit>()
                synchronized(gateLock) { entered404 = gate }
                val waiter =
                    async(Dispatchers.Default) {
                        runCatching {
                            when (index % 3) {
                                0 -> flags.prefetch(target)
                                1 -> flags.prefetchTraceSampling(target)
                                else -> flags.prefetchVoiceDictationCoreLegacy(target)
                            }
                        }
                    }
                gate.await()
                flags.clearAll()
                val outcome = withTimeout(5_000L) { waiter.await() }
                assertTrue(
                    outcome.isFailure && outcome.exceptionOrNull() is CancellationException,
                    "fallback race iteration $index must cancel cleanly rather than hang or resolve",
                )
                assertFalse(flags.snapshotFor(target).resolved)
                assertFalse(flags.traceSampleSnapshotFor(target).resolved)
                assertFalse(flags.isVoiceDictationCoreLegacyEnabled(target))
            }
        } finally {
            unstartedBlock.complete(Unit)
        }
    }

    @Test
    fun createServerFeatureFlagDiagnosticOverrideAppliesForceOffForceOnAndRecordsEvidenceOnlyForCentralKeys() = runTest {
        var now = 1_000L
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        assertEquals(
            setOf(
                ACTIVITY_PINS_FEATURE_FLAG_KEY,
                MENTION_NICKNAMES_FEATURE_FLAG_KEY,
                TASK_DEPENDENCIES_WRITE_FEATURE_FLAG_KEY,
                CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY,
            ),
            SERVER_FEATURE_FLAG_CENTRAL_DIAGNOSTIC_OVERRIDE_KEYS,
        )
        assertFalse("mobile_unified_message_store_v0" in registry.supportedKeys)
        val centralKey = MOBILE_REALTIME_PULL_REFRESH_OFF_FEATURE_FLAG_KEY
        var currentAccount: String? = "acct-qa1"
        var serverCentralEnabled = true
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    ok(
                        """{"evaluations":[
                            {"key":"$centralKey","enabled":$serverCentralEnabled,"reason":"server_rule"},
                            {"key":"$MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"},
                            {"key":"$SYNC_CORE_READ_STATE_V1_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}
                        ]}""",
                    )
            }
        val flags =
            SharedServerFeatureFlags(
                api = api,
                diagnosticOverride =
                    createServerFeatureFlagDiagnosticOverride(
                        registry = registry,
                        currentEnvironmentId = { "https://api-aws-staging.botiverse.dev/api/" },
                        currentAccountId = { currentAccount },
                        centralKeys = setOf(centralKey),
                    ),
            )

        // Unresolved (zero snapshots, serverId = null) + entitled ForceOn/ForceOff fallback.
        registry.configureEntitlement(true)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(centralKey, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(flags.isEnabled(null, centralKey))
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(centralKey, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertFalse(flags.isEnabled(null, centralKey))
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(centralKey, DiagnosticFeatureFlagOverrideMode.Server),
        )

        // When not entitled: valid scope still records observedScope/serverEffective and returns server value;
        // blank scope returns server value without overriding.
        registry.configureEntitlement(false)
        flags.prefetch(server)
        assertTrue(flags.isEnabled(server, centralKey))
        val unentitledObserved = registry.snapshot(centralKey)
        assertEquals(
            DiagnosticFeatureFlagScope("https://api-aws-staging.botiverse.dev/api", "acct-qa1", "s1"),
            unentitledObserved.observedScope,
        )
        assertTrue(unentitledObserved.lastDecision!!.serverEffective)
        assertTrue(unentitledObserved.lastDecision!!.finalEffective)
        currentAccount = null
        assertTrue(flags.isEnabled(server, centralKey))
        currentAccount = "acct-qa1"
        registry.configureEntitlement(true)

        // Mode Server: reads remote ON and records observedScope + Server effective evidence.
        assertTrue(flags.isEnabled(server, centralKey))
        val observedSnap = registry.snapshot(centralKey)
        assertEquals(
            DiagnosticFeatureFlagScope("https://api-aws-staging.botiverse.dev/api", "acct-qa1", "s1"),
            observedSnap.observedScope,
        )
        assertNotNull(observedSnap.lastDecision)
        assertTrue(observedSnap.lastDecision!!.serverEffective)
        assertTrue(observedSnap.lastDecision!!.finalEffective)

        // Force OFF immediately overrides both per-server and null-server reads
        // while preserving authentic serverEffective = true in consumer evidence.
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(centralKey, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertFalse(flags.isEnabled(server, centralKey))
        assertFalse(flags.isEnabled(null, centralKey))
        val forceOffSnap = registry.snapshot(centralKey)
        assertTrue(forceOffSnap.lastDecision!!.serverEffective)
        assertEquals(DiagnosticFeatureFlagOverrideMode.ForceOff, forceOffSnap.lastDecision!!.clientOverride)
        assertFalse(forceOffSnap.lastDecision!!.finalEffective)

        // Force ON overrides remote OFF.
        serverCentralEnabled = false
        flags.prefetch(server, forceRefresh = true)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(centralKey, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(flags.isEnabled(server, centralKey))
        val forceOnSnap = registry.snapshot(centralKey)
        assertFalse(forceOnSnap.lastDecision!!.serverEffective)
        assertTrue(forceOnSnap.lastDecision!!.finalEffective)

        // Blank-scope fallback (pre-auth): still applies entitled ForceOff / ForceOn without throwing.
        currentAccount = null
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(centralKey, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertFalse(flags.isEnabled(server, centralKey))
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(centralKey, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(flags.isEnabled(server, centralKey))

        // Consumer-wrapped keys (mobile_web_container_v1, sync_core_read_state_v1) MUST NOT be
        // intercepted here, so their dedicated consumers keep reading raw serverEffective and
        // channel-exact scopes are never polluted with a null channelId.
        currentAccount = "acct-qa1"
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(SYNC_CORE_READ_STATE_V1_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertTrue(flags.isEnabled(server, MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY))
        assertTrue(flags.isEnabled(server, SYNC_CORE_READ_STATE_V1_FEATURE_FLAG_KEY))
        assertNull(registry.snapshot(MOBILE_WEB_CONTAINER_V1_FEATURE_FLAG_KEY).lastDecision)
        assertNull(registry.snapshot(SYNC_CORE_READ_STATE_V1_FEATURE_FLAG_KEY).lastDecision)
    }

    @Test
    fun centralDiagnosticOverridesApplyToActivityPinsAndMentionNicknamesWithoutBumpingRevisionOnReads() = runTest {
        var now = 1_000L
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        val serverOff = ServerId("s-off")
        val serverOn = ServerId("s-on")
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse {
                    val enabled = serverId == serverOn
                    return ok(
                        """{"evaluations":[
                            {"key":"$ACTIVITY_PINS_FEATURE_FLAG_KEY","enabled":$enabled,"reason":"server_rule"},
                            {"key":"$MENTION_NICKNAMES_FEATURE_FLAG_KEY","enabled":$enabled,"reason":"server_rule"}
                        ]}""",
                    )
                }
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
        flags.prefetch(serverOff)
        flags.prefetch(serverOn)
        registry.configureEntitlement(true)

        // Default Server mode preserves per-server values and never bumps revisionFor when two
        // windows read different servers in composition.
        val mentionRevBefore = registry.revisionFor(MENTION_NICKNAMES_FEATURE_FLAG_KEY).value
        val pinsRevBefore = registry.revisionFor(ACTIVITY_PINS_FEATURE_FLAG_KEY).value
        repeat(3) {
            assertFalse(flags.isMentionNicknamesEnabled(serverOff))
            assertTrue(flags.isMentionNicknamesEnabled(serverOn))
            assertFalse(flags.isActivityPinsEnabled(serverOff))
            assertTrue(flags.isActivityPinsEnabled(serverOn))
        }
        assertEquals(mentionRevBefore, registry.revisionFor(MENTION_NICKNAMES_FEATURE_FLAG_KEY).value)
        assertEquals(pinsRevBefore, registry.revisionFor(ACTIVITY_PINS_FEATURE_FLAG_KEY).value)

        // Force ON overrides remote OFF and bumps revisionFor so Compose sites recompose immediately,
        // while subsequent alternating cross-server reads under the active override stay flat.
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(MENTION_NICKNAMES_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(ACTIVITY_PINS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        val mentionRevForceOn = registry.revisionFor(MENTION_NICKNAMES_FEATURE_FLAG_KEY).value
        val pinsRevForceOn = registry.revisionFor(ACTIVITY_PINS_FEATURE_FLAG_KEY).value
        assertTrue(mentionRevForceOn > mentionRevBefore)
        assertTrue(pinsRevForceOn > pinsRevBefore)
        repeat(3) {
            assertTrue(flags.isMentionNicknamesEnabled(serverOff))
            assertTrue(flags.isMentionNicknamesEnabled(serverOn))
            assertTrue(flags.isActivityPinsEnabled(serverOff))
            assertTrue(flags.isActivityPinsEnabled(serverOn))
        }
        assertEquals(mentionRevForceOn, registry.revisionFor(MENTION_NICKNAMES_FEATURE_FLAG_KEY).value)
        assertEquals(pinsRevForceOn, registry.revisionFor(ACTIVITY_PINS_FEATURE_FLAG_KEY).value)
        assertTrue(flags.isMentionNicknamesEnabled(serverOff))
        val mentionForceOnSnap = registry.snapshot(MENTION_NICKNAMES_FEATURE_FLAG_KEY)
        assertFalse(mentionForceOnSnap.lastDecision!!.serverEffective)
        assertTrue(mentionForceOnSnap.lastDecision!!.finalEffective)

        // Lazy TTL expiry inside decide() reverts to serverEffective, bumps revisionFor once,
        // and stays flat on subsequent reads.
        now += DIAGNOSTIC_FEATURE_FLAG_OVERRIDE_TTL_MILLIS
        assertFalse(flags.isMentionNicknamesEnabled(serverOff))
        assertFalse(flags.isActivityPinsEnabled(serverOff))
        val mentionRevAfterExpiry = registry.revisionFor(MENTION_NICKNAMES_FEATURE_FLAG_KEY).value
        val pinsRevAfterExpiry = registry.revisionFor(ACTIVITY_PINS_FEATURE_FLAG_KEY).value
        assertTrue(mentionRevAfterExpiry > mentionRevForceOn)
        assertTrue(pinsRevAfterExpiry > pinsRevForceOn)
        assertFalse(flags.isMentionNicknamesEnabled(serverOff))
        assertTrue(flags.isMentionNicknamesEnabled(serverOn))
        assertFalse(flags.isActivityPinsEnabled(serverOff))
        assertTrue(flags.isActivityPinsEnabled(serverOn))
        assertEquals(mentionRevAfterExpiry, registry.revisionFor(MENTION_NICKNAMES_FEATURE_FLAG_KEY).value)
        assertEquals(pinsRevAfterExpiry, registry.revisionFor(ACTIVITY_PINS_FEATURE_FLAG_KEY).value)

        // Force OFF overrides remote ON while keeping serverEffective = true in evidence,
        // and cross-server reads under Force OFF never bump revisionFor.
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(MENTION_NICKNAMES_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(ACTIVITY_PINS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        val mentionRevForceOff = registry.revisionFor(MENTION_NICKNAMES_FEATURE_FLAG_KEY).value
        val pinsRevForceOff = registry.revisionFor(ACTIVITY_PINS_FEATURE_FLAG_KEY).value
        repeat(2) {
            assertFalse(flags.isMentionNicknamesEnabled(serverOff))
            assertFalse(flags.isMentionNicknamesEnabled(serverOn))
            assertFalse(flags.isActivityPinsEnabled(serverOff))
            assertFalse(flags.isActivityPinsEnabled(serverOn))
        }
        assertEquals(mentionRevForceOff, registry.revisionFor(MENTION_NICKNAMES_FEATURE_FLAG_KEY).value)
        assertEquals(pinsRevForceOff, registry.revisionFor(ACTIVITY_PINS_FEATURE_FLAG_KEY).value)
        val pinsForceOffSnap = registry.snapshot(ACTIVITY_PINS_FEATURE_FLAG_KEY)
        assertTrue(pinsForceOffSnap.lastDecision!!.serverEffective)
        assertFalse(pinsForceOffSnap.lastDecision!!.finalEffective)

        // Returning to Server restores authentic per-server behavior.
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(MENTION_NICKNAMES_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server),
        )
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(ACTIVITY_PINS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server),
        )
        assertFalse(flags.isMentionNicknamesEnabled(serverOff))
        assertTrue(flags.isMentionNicknamesEnabled(serverOn))
        assertFalse(flags.isActivityPinsEnabled(serverOff))
        assertTrue(flags.isActivityPinsEnabled(serverOn))
    }

    @Test
    fun syncResumeRefreshFlagDefaultsOffAndFollowsPerServerEvaluation() = runTest {
        assertEquals("mobile_sync_resume_refresh_v0", MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY)
        assertTrue(MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}"""
                    )
                )
            )
        assertFalse(enabled.isSyncResumeRefreshEnabled(null))
        assertFalse(enabled.isSyncResumeRefreshEnabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isSyncResumeRefreshEnabled(server))
        assertFalse(enabled.isSyncResumeRefreshEnabled(ServerId("s2")), "other server stays OFF until evaluated")

        val missing = SharedServerFeatureFlags(FakeApi(ok("""{"evaluations":[]}""")))
        missing.prefetch(server)
        assertFalse(missing.isSyncResumeRefreshEnabled(server), "missing_flag stays OFF")

        val defaultOff =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$MOBILE_SYNC_RESUME_REFRESH_FEATURE_FLAG_KEY","enabled":false,"reason":"default"}]}"""
                    )
                )
            )
        defaultOff.prefetch(server)
        assertFalse(defaultOff.isSyncResumeRefreshEnabled(server))

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isSyncResumeRefreshEnabled(server))
    }

    @Test
    fun dictationVoiceProcessingFlagDefaultsOffRespectsServerRulesKillSwitchAndLocalOverride() = runTest {
        assertEquals("dictation_voice_processing_v0", DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY)
        assertTrue(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}"""
                    )
                )
            )
        assertFalse(enabled.isDictationVoiceProcessingEnabled(null))
        assertFalse(enabled.isDictationVoiceProcessingEnabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isDictationVoiceProcessingEnabled(server))
        assertFalse(enabled.isDictationVoiceProcessingEnabled(ServerId("s2")), "other server stays OFF until evaluated")

        val missing =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY","enabled":false,"reason":"$FEATURE_FLAG_REASON_MISSING_FLAG"}]}"""
                    )
                )
            )
        missing.prefetch(server)
        assertFalse(missing.isDictationVoiceProcessingEnabled(server), "missing_flag stays OFF")

        val killed =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY","enabled":false,"reason":"$FEATURE_FLAG_REASON_KILL_SWITCH"}]}"""
                    )
                )
            )
        killed.prefetch(server)
        assertFalse(killed.isDictationVoiceProcessingEnabled(server), "kill_switch forces OFF")

        val failed = SharedServerFeatureFlags(FakeApi(HomeNetworkResponse(code = 500, bodyText = null)))
        assertFalse(failed.prefetch(server).resolved)
        assertFalse(failed.isDictationVoiceProcessingEnabled(server))

        var now = 1_000L
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        val scope = DiagnosticFeatureFlagScope("https://api.example", "acct-1", server.value)
        assertTrue(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY in registry.supportedKeys)
        registry.configureEntitlement(true)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(registry.decide(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY, false, scope).finalEffective)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertFalse(registry.decide(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY, true, scope).finalEffective)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server),
        )
        assertTrue(registry.decide(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY, true, scope).finalEffective)
        assertFalse(registry.decide(DICTATION_VOICE_PROCESSING_V0_FEATURE_FLAG_KEY, false, scope).finalEffective)
    }

    @Test
    fun recap2026FlagDefaultsOffAndReadsFromClientConfigAndEvaluateFallback() = runTest {
        assertEquals("recap_2026_v0", RECAP_2026_FEATURE_FLAG_KEY)
        assertTrue(RECAP_2026_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(RECAP_2026_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(RECAP_2026_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        // Primary path: GET /api/client-config?platform=mobile returns flags.recap_2026_v0.
        val clientConfigApi =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    error("evaluate should not run when client-config succeeds")

                override suspend fun fetchClientConfig(
                    serverId: ServerId?,
                    ifNoneMatch: String?,
                ): HomeNetworkResponse =
                    ok(
                        """{"schemaVersion":1,"configVersion":1117,"platform":"mobile","serverId":"${server.value}","flags":{"$RECAP_2026_FEATURE_FLAG_KEY":true},"variants":{},"traceSample":{}}"""
                    )
            }
        val viaClientConfig = SharedServerFeatureFlags(clientConfigApi)
        assertFalse(viaClientConfig.isRecap2026Enabled(null))
        assertFalse(viaClientConfig.isRecap2026Enabled(server), "unresolved defaults OFF")
        viaClientConfig.prefetch(server)
        assertTrue(viaClientConfig.isRecap2026Enabled(server))

        // When the server omits the flag from client-config (disabled / turned off), it stays OFF.
        val clientConfigOffApi =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    error("evaluate should not run when client-config succeeds")

                override suspend fun fetchClientConfig(
                    serverId: ServerId?,
                    ifNoneMatch: String?,
                ): HomeNetworkResponse =
                    ok(
                        """{"schemaVersion":1,"configVersion":1118,"platform":"mobile","serverId":"${server.value}","flags":{},"variants":{},"traceSample":{}}"""
                    )
            }
        val viaClientConfigOff = SharedServerFeatureFlags(clientConfigOffApi)
        viaClientConfigOff.prefetch(server)
        assertFalse(viaClientConfigOff.isRecap2026Enabled(server))

        // Older-server fallback: POST /api/feature-flags/evaluate.
        val viaEvaluate =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$RECAP_2026_FEATURE_FLAG_KEY","enabled":true,"reason":"default"}]}"""
                    )
                )
            )
        viaEvaluate.prefetch(server)
        assertTrue(viaEvaluate.isRecap2026Enabled(server))
    }

    @Test
    fun activityPinsFlagDefaultsOffAndReadsFromClientConfigAndEvaluateAndOverride() = runTest {
        assertEquals("activity_pins_v0", ACTIVITY_PINS_FEATURE_FLAG_KEY)
        assertTrue(ACTIVITY_PINS_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(ACTIVITY_PINS_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(ACTIVITY_PINS_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val clientConfigApi =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    error("evaluate should not run when client-config succeeds")

                override suspend fun fetchClientConfig(
                    serverId: ServerId?,
                    ifNoneMatch: String?,
                ): HomeNetworkResponse =
                    ok(
                        """{"schemaVersion":1,"configVersion":1201,"platform":"mobile","serverId":"${server.value}","flags":{"$ACTIVITY_PINS_FEATURE_FLAG_KEY":true},"variants":{},"traceSample":{}}"""
                    )
            }
        val viaClientConfig = SharedServerFeatureFlags(clientConfigApi)
        assertFalse(viaClientConfig.isActivityPinsEnabled(null))
        assertFalse(viaClientConfig.isActivityPinsEnabled(server), "unresolved defaults OFF")
        viaClientConfig.prefetch(server)
        assertTrue(viaClientConfig.isActivityPinsEnabled(server))

        val viaEvaluate =
            SharedServerFeatureFlags(
                FakeApi(
                    ok(
                        """{"evaluations":[{"key":"$ACTIVITY_PINS_FEATURE_FLAG_KEY","enabled":true,"reason":"default"}]}"""
                    )
                )
            )
        viaEvaluate.prefetch(server)
        assertTrue(viaEvaluate.isActivityPinsEnabled(server))

        var now = 1_000L
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        val scope = DiagnosticFeatureFlagScope("https://api.example", "acct-1", server.value)
        assertTrue(ACTIVITY_PINS_FEATURE_FLAG_KEY in registry.supportedKeys)
        registry.configureEntitlement(true)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(ACTIVITY_PINS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(registry.decide(ACTIVITY_PINS_FEATURE_FLAG_KEY, false, scope).finalEffective)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(ACTIVITY_PINS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertFalse(registry.decide(ACTIVITY_PINS_FEATURE_FLAG_KEY, true, scope).finalEffective)
    }

    @Test
    fun channelWorkingNowFlagDefaultsOffAndSupportsServerAndDiagnosticOverrides() = runTest {
        assertEquals("channel_working_now_v0", CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY)
        assertTrue(CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)
        assertTrue(CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CENTRAL_DIAGNOSTIC_OVERRIDE_KEYS)

        var now = 1_000L
        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { now },
                readStateController = ReadStateV1DiagnosticOverrideController { now },
            )
        assertTrue(CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY in registry.supportedKeys)

        var serverEnabled = false
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    ok("""{"evaluations":[{"key":"$CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY","enabled":$serverEnabled,"reason":"server_rule"}]}""")
            }
        val flags =
            SharedServerFeatureFlags(
                api = api,
                diagnosticOverride =
                    createServerFeatureFlagDiagnosticOverride(
                        registry = registry,
                        currentEnvironmentId = { "https://api-aws-staging.botiverse.dev/api/" },
                        currentAccountId = { "acct-1" },
                    ),
            )

        // Fail-closed before prefetch and when server returns false.
        assertFalse(flags.isChannelWorkingNowEnabled(server))
        assertFalse(flags.isChannelWorkingNowEnabled(null))
        flags.prefetch(server)
        assertFalse(flags.isChannelWorkingNowEnabled(server))

        // Server turning the flag ON enables it.
        serverEnabled = true
        flags.prefetch(server)
        assertTrue(flags.isChannelWorkingNowEnabled(server))

        // Entitled Diagnostics override can force OFF or force ON locally.
        registry.configureEntitlement(true)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff),
        )
        assertFalse(flags.isChannelWorkingNowEnabled(server))
        serverEnabled = false
        flags.prefetch(server)
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn),
        )
        assertTrue(flags.isChannelWorkingNowEnabled(server))
        assertIs<DiagnosticFeatureFlagOverrideMutationResult.Applied>(
            registry.setMode(CHANNEL_WORKING_NOW_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server),
        )
        assertFalse(flags.isChannelWorkingNowEnabled(server))
    }
}
