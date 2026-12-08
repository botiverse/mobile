package build.raft.app

import build.raft.app.data.FEATURE_FLAG_EVALUATE_MAX_BATCH_SIZE
import build.raft.app.data.FEISHU_BRIDGE_FEATURE_FLAG_KEY
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.IM_BRIDGE_PROVIDER_FEISHU
import build.raft.app.data.IM_BRIDGE_PROVIDER_SLACK
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.model.ServerId
import build.raft.app.settings.ImBridgeConnectionSection
import build.raft.app.settings.SETTINGS_IM_BRIDGES_FEISHU_STATEMENT_ANCHOR
import build.raft.app.settings.SettingsDestinationAdministration
import build.raft.app.settings.SettingsDestinationComputers
import build.raft.app.settings.SettingsDestinationImBridges
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.settings.settingsHomeRowKeys
import build.raft.app.settings.settingsImBridgeProviderFromPageData
import build.raft.app.settings.settingsImBridgeSectionFromPageData
import build.raft.app.settings.settingsImBridgesEnabled
import build.raft.app.settings.settingsImBridgesEnabledProviders
import build.raft.app.settings.settingsImBridgesWebViewUrl
import build.raft.app.settings.settingsWebViewPageData
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings > IM Bridges: the web section `/settings/im-bridges` (botiverse/slock staging 82ec87f2
 * IMBridgesSettingsSection.tsx), shown while any IM provider is on for the server (web
 * `imBridgeProviders.ts`): `slack_bridge_v0` for everyone, `feishu_bridge_v0` for a non-Guest.
 */
class SettingsImBridgesTest {
    private class FakeApi(private val body: String) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = body)
    }

    private fun flags(enabled: Boolean) =
        SharedServerFeatureFlags(
            FakeApi("""{"evaluations":[{"key":"slack_bridge_v0","enabled":$enabled,"reason":"server_rule"}]}""")
        )

    private fun providerFlags(slack: Boolean, feishu: Boolean) =
        SharedServerFeatureFlags(
            FakeApi(
                """{"evaluations":[""" +
                    """{"key":"slack_bridge_v0","enabled":$slack,"reason":"server_rule"},""" +
                    """{"key":"feishu_bridge_v0","enabled":$feishu,"reason":"server_rule"}]}"""
            )
        )

    @Test
    fun rowFollowsAdministrationLikeTheWebNavWhenTheFlagIsOn() {
        val rows = settingsHomeRowKeys(hasThemeServer = true, imBridges = true)
        val at = rows.indexOf(SettingsDestinationImBridges)
        assertTrue(at > 0)
        assertEquals(SettingsDestinationAdministration, rows[at - 1])
        assertEquals(SettingsDestinationComputers, rows[at + 1])
        // Nothing else moves.
        assertEquals(settingsHomeRowKeys(hasThemeServer = true), rows - SettingsDestinationImBridges)
    }

    @Test
    fun gateIsTheServersSlackBridgeFlagResolvedOn() = runBlocking {
        val on = flags(enabled = true)
        // Unresolved: off (web `gate.resolved && gate.enabled`).
        assertFalse(settingsImBridgesEnabled(on, "s1"))
        on.prefetch(ServerId("s1"))
        assertTrue(settingsImBridgesEnabled(on, "s1"))
        // Per server, and never without one.
        assertFalse(settingsImBridgesEnabled(on, "s2"))
        assertFalse(settingsImBridgesEnabled(on, null))
        assertFalse(settingsImBridgesEnabled(on, " "))

        val off = flags(enabled = false)
        off.prefetch(ServerId("s1"))
        assertFalse(settingsImBridgesEnabled(off, "s1"))
    }

    @Test
    fun feishuFlagIsInTheEvaluateBatchWithinTheCap() {
        assertEquals("feishu_bridge_v0", FEISHU_BRIDGE_FEATURE_FLAG_KEY)
        assertTrue(FEISHU_BRIDGE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertEquals(REGISTERED_SERVER_FEATURE_FLAG_KEYS.distinct(), REGISTERED_SERVER_FEATURE_FLAG_KEYS)
    }

    @Test
    fun feishuAloneShowsTheRowForMembersButNeverForGuests() = runBlocking {
        val feishuOnly = providerFlags(slack = false, feishu = true)
        // Unresolved: off.
        assertFalse(settingsImBridgesEnabled(feishuOnly, "s1", "member"))
        feishuOnly.prefetch(ServerId("s1"))
        for (role in listOf("owner", "admin", "member", "Member")) {
            assertTrue(settingsImBridgesEnabled(feishuOnly, "s1", role), role)
        }
        // web `feishuBridgeGate`: a Guest never, and an unknown role waits (off).
        assertFalse(settingsImBridgesEnabled(feishuOnly, "s1", "guest"))
        assertFalse(settingsImBridgesEnabled(feishuOnly, "s1", "Guest"))
        assertFalse(settingsImBridgesEnabled(feishuOnly, "s1", null))
        assertFalse(settingsImBridgesEnabled(feishuOnly, "s1", " "))
        assertFalse(settingsImBridgesEnabled(feishuOnly, "s2", "member"))
    }

    @Test
    fun slackKeepsTheRowForEveryRoleWhateverFeishuSays() = runBlocking {
        val both = providerFlags(slack = true, feishu = true)
        both.prefetch(ServerId("s1"))
        assertTrue(settingsImBridgesEnabled(both, "s1", "guest"))
        assertTrue(settingsImBridgesEnabled(both, "s1", null))
        assertTrue(settingsImBridgesEnabled(both, "s1", "member"))

        val none = providerFlags(slack = false, feishu = false)
        none.prefetch(ServerId("s1"))
        assertFalse(settingsImBridgesEnabled(none, "s1", "owner"))
    }

    @Test
    fun enabledProvidersOrderAndDeepLinkUrlsMatchWebRoutes() = runBlocking {
        val both = providerFlags(slack = true, feishu = true)
        both.prefetch(ServerId("s1"))
        assertEquals(listOf(IM_BRIDGE_PROVIDER_SLACK, IM_BRIDGE_PROVIDER_FEISHU), settingsImBridgesEnabledProviders(both, "s1", "owner"))
        assertEquals(listOf(IM_BRIDGE_PROVIDER_SLACK), settingsImBridgesEnabledProviders(both, "s1", "guest"))

        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = "u1", email = "a@b.com", displayName = "A"),
                accessToken = "t",
                refreshToken = "r",
                selectedServerId = "s1",
                servers = listOf(StoredAuthServer(id = "s1", name = "Botiverse", slug = "botiverse")),
            )
        val baseUrl = settingsImBridgesWebViewUrl("https://raft.build", session, localeTag = "en")
        assertTrue(baseUrl.contains("/s/botiverse/settings/im-bridges"), baseUrl)
        assertFalse(baseUrl.contains("#"), baseUrl)

        val slackUrl =
            settingsImBridgesWebViewUrl(
                webBaseUrl = "https://raft.build",
                session = session,
                localeTag = "en",
                provider = IM_BRIDGE_PROVIDER_SLACK,
            )
        assertTrue(slackUrl.contains("/s/botiverse/settings/im-bridges/slack"), slackUrl)

        val feishuStatementUrl =
            settingsImBridgesWebViewUrl(
                webBaseUrl = "https://raft.build",
                session = session,
                localeTag = "zh-CN",
                provider = IM_BRIDGE_PROVIDER_FEISHU,
                section = ImBridgeConnectionSection.GroupMsgStatement,
            )
        assertTrue(feishuStatementUrl.contains("/s/botiverse/settings/im-bridges/feishu"), feishuStatementUrl)
        assertTrue(feishuStatementUrl.endsWith("#$SETTINGS_IM_BRIDGES_FEISHU_STATEMENT_ANCHOR"), feishuStatementUrl)

        val params =
            settingsWebViewPageData(
                surface = SettingsWebViewSurface.ImBridges,
                storeScope = RaftShellStoreScope.Legacy,
                imBridgeProvider = IM_BRIDGE_PROVIDER_FEISHU,
                imBridgeSection = ImBridgeConnectionSection.GroupMsgStatement.wireName,
            )
        assertEquals(IM_BRIDGE_PROVIDER_FEISHU, settingsImBridgeProviderFromPageData(params))
        assertEquals(ImBridgeConnectionSection.GroupMsgStatement, settingsImBridgeSectionFromPageData(params))

        val emptyParams = settingsWebViewPageData(SettingsWebViewSurface.ImBridges, RaftShellStoreScope.Legacy)
        assertNull(settingsImBridgeProviderFromPageData(emptyParams))
        assertNull(settingsImBridgeSectionFromPageData(emptyParams))
    }
}
