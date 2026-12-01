package build.raft.app.data

import build.raft.app.raftSha256Hex
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class MarketplaceInstallRecordApiTest {
    @Test
    fun parsesMarketplaceInstallRecordsWithRawNameHashDefaultScopesAndInstallability() {
        val rawName = "Linear\u200B  <result>App</result>"
        val body =
            """
            [
              {
                "id": "app-linear",
                "clientId": "linear",
                "appType": "third_party_global",
                "publishStatus": "published",
                "humanMarketplaceVisible": true,
                "name": "Linear\u200B  <result>App</result>",
                "description": "Issues and projects",
                "whenToUse": "Filing issues",
                "allowedScopes": ["openid", "agent:read"],
                "appNotificationGroups": ["agent"],
                "promptTextRevisionId": "rev-7",
                "agentAccessDefault": "selected",
                "bot": { "handle": "@linear-bot" }
              },
              {
                "id": "app-defaults",
                "clientId": "defaults",
                "appType": "third_party_global",
                "publishStatus": "unpublish_requested",
                "humanMarketplaceVisible": true,
                "name": "Defaults"
              },
              {
                "id": "app-private",
                "clientId": "private-app",
                "appType": "server_local",
                "publishStatus": "published",
                "humanMarketplaceVisible": true,
                "name": "Local"
              }
            ]
            """.trimIndent()

        val parsed = assertNotNull(parseMarketplaceInstallRecords(body))
        assertEquals(3, parsed.size)

        val linear = parsed[0]
        assertEquals("app-linear", linear.id)
        assertEquals("linear", linear.clientKey)
        assertEquals(rawName, linear.rawName)
        assertEquals("Linear &lt;result&gt;App&lt;/result&gt;", linear.displayName)
        assertEquals(raftSha256Hex(rawName.encodeToByteArray()).lowercase(), linear.rawNameSha256)
        assertEquals(listOf("openid", "agent:read"), linear.scopes)
        assertEquals(listOf("agent"), linear.groups)
        assertEquals("rev-7", linear.promptTextRevisionId)
        assertEquals(
            ThreadActionCardInstallText(
                name = rawName,
                description = "Issues and projects",
                whenToUse = "Filing issues",
            ),
            linear.promptText,
        )
        assertTrue(linear.installable)
        assertEquals(MarketplaceAppAgentAccessMode.Selected, linear.agentAccess)
        assertEquals("linear-bot", linear.botHandle)

        val defaults = parsed[1]
        assertEquals(RAFT_OAUTH_DEFAULT_ALLOWED_SCOPES, defaults.scopes)
        assertEquals(emptyList(), defaults.groups)
        assertNull(defaults.promptTextRevisionId)
        assertNull(defaults.promptText)
        assertTrue(defaults.installable)
        assertEquals(MarketplaceAppAgentAccessMode.All, defaults.agentAccess)
        assertNull(defaults.botHandle)

        val local = parsed[2]
        assertFalse(local.installable)

        assertNull(parseMarketplaceInstallRecords("{not-a-list}"))
    }

    @Test
    fun marketplaceRecordsCacheReusesCoalescesExpiresForgetsAndNeverCachesFailures() = runTest {
        var now = 1_000L
        val cache = RaftMarketplaceRecordsCache(reuseMs = 60_000L, nowMillis = { now })
        val recordA =
            MarketplaceInstallRecord(
                id = "app-1",
                clientKey = "linear",
                rawName = "Linear",
                displayName = "Linear",
                rawNameSha256 = raftSha256Hex("Linear".encodeToByteArray()).lowercase(),
                scopes = listOf("openid"),
                groups = emptyList(),
            )
        var calls = 0
        val gate = CompletableDeferred<DataResult<List<MarketplaceInstallRecord>>>()

        // Concurrent readers coalesce onto one in-flight request.
        val first = async { cache.read("srv-1") { calls++; gate.await() } }
        val second = async { cache.read("srv-1") { calls++; DataResult.Content(emptyList()) } }
        runCurrent()
        assertEquals(1, calls)
        gate.complete(DataResult.Content(listOf(recordA)))
        assertEquals(DataResult.Content(listOf(recordA)), first.await())
        assertEquals(DataResult.Content(listOf(recordA)), second.await())

        // Reused within 60s without hitting the server again.
        now += 30_000L
        val cached = cache.read("srv-1") { calls++; DataResult.Content(emptyList()) }
        assertEquals(DataResult.Content(listOf(recordA)), cached)
        assertEquals(1, calls)

        // fresh = true bypasses the 60s reuse window.
        val refreshed = cache.read("srv-1", fresh = true) { calls++; DataResult.Content(listOf(recordA.copy(displayName = "Linear 2"))) }
        assertEquals(2, calls)
        assertEquals("Linear 2", (refreshed as DataResult.Content).data.single().displayName)

        // forget(serverKey) drops only that server.
        cache.read("srv-2") { calls++; DataResult.Content(listOf(recordA)) }
        assertEquals(3, calls)
        cache.forget("srv-1")
        cache.read("srv-2") { calls++; DataResult.Content(emptyList()) }
        assertEquals(3, calls)
        cache.read("srv-1") { calls++; DataResult.Content(listOf(recordA)) }
        assertEquals(4, calls)

        // Past reuseMs expires the cached entry.
        now += 60_001L
        cache.read("srv-1") { calls++; DataResult.Content(listOf(recordA)) }
        assertEquals(5, calls)

        // Failures are never cached so the next open retries.
        cache.forget("srv-1")
        val failed = cache.read("srv-1") { calls++; DataResult.Error(ScreenError(code = "marketplace_http_500", retryable = true)) }
        assertTrue(failed is DataResult.Error)
        assertEquals(6, calls)
        val recovered = cache.read("srv-1") { calls++; DataResult.Content(listOf(recordA)) }
        assertEquals(7, calls)
        assertEquals(DataResult.Content(listOf(recordA)), recovered)
    }

    @Test
    fun clientNameSha256RoundTripsThroughActionCardMetadata() {
        val hash = raftSha256Hex("Linear".encodeToByteArray()).lowercase()
        val card =
            ThreadActionCard(
                type = InstallMarketplaceAppActionCardType,
                clientId = "app-linear",
                clientKey = "linear",
                clientName = "Linear",
                clientNameSha256 = hash,
                agentId = "agent-1",
                agentName = "lumen",
                installScopes = listOf("openid", "profile"),
                installGroups = listOf("agent"),
            )
        val metadata = card.toMessageMetadata()
        val restored = assertNotNull(actionCardFromMessageMetadata(metadata))
        assertEquals(hash, restored.clientNameSha256)
        assertEquals("app-linear", restored.clientId)
        assertEquals("linear", restored.clientKey)
    }

    @Test
    fun appPromptTextConsentFeatureFlagIsRegisteredAndReadsSnapshot() = runTest {
        assertTrue(APP_PROMPT_TEXT_CONSENT_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        val serverId = ServerId("srv-1")
        val api =
            object : RaftFeatureFlagsApi {
                override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
                    HomeNetworkResponse(
                        code = 200,
                        bodyText = """{"evaluations":[{"key":"$APP_PROMPT_TEXT_CONSENT_FEATURE_FLAG_KEY","enabled":true}]}""",
                    )
            }
        val store = SharedServerFeatureFlags(api)
        assertFalse(store.isAppPromptTextConsentEnabled(serverId))
        store.prefetch(serverId)
        assertTrue(store.isAppPromptTextConsentEnabled(serverId))
    }

    @Test
    fun appPrivacyLinesOrderDeduplicateOmitOpenIdAndPreserveUnknowns() {
        val sees =
            appPrivacySeesLines(
                listOf(
                    "custom:beta",
                    "agent:notification:write",
                    "openid",
                    "identity",
                    "agent:event:write",
                    "profile",
                    "custom:alpha",
                    "profile",
                )
            )
        assertEquals(
            listOf(
                AppPrivacyLine.KnownScope("scope:profile", AppPrivacyScopeLineKind.Profile),
                AppPrivacyLine.KnownScope("scope:identity", AppPrivacyScopeLineKind.Identity),
                AppPrivacyLine.KnownScope("scope:agent:event:write", AppPrivacyScopeLineKind.AgentMessaging),
                AppPrivacyLine.Unknown("scope:custom:beta", "custom:beta"),
                AppPrivacyLine.Unknown("scope:custom:alpha", "custom:alpha"),
            ),
            sees,
        )

        val reads = appPrivacyReadsLines(listOf("custom_group", "server_admins", "computer", "server", "agent_reminder_write", "server"))
        assertEquals(
            listOf(
                AppPrivacyLine.KnownGroup("group:server", AppPrivacyGroupLineKind.Server),
                AppPrivacyLine.KnownGroup("group:computer", AppPrivacyGroupLineKind.Computer),
                AppPrivacyLine.KnownGroup("group:agent_reminder_write", AppPrivacyGroupLineKind.AgentReminderWrite),
                AppPrivacyLine.KnownGroup("group:server_admins", AppPrivacyGroupLineKind.ServerAdmins),
                AppPrivacyLine.Unknown("group:custom_group", "custom_group"),
            ),
            reads,
        )
    }
}
