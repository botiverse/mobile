package build.raft.app

import build.raft.app.data.DataResult
import build.raft.app.data.HomeChannelBridgeOutboundWireDto
import build.raft.app.data.HomeChannelBridgeWireDto
import build.raft.app.data.HomeChannelWireDto
import build.raft.app.data.HomeNetworkPayload
import build.raft.app.data.RaftBridgeSyncState
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.bridgeSyncProblemOrNull
import build.raft.app.data.bridgeSyncStateOrNull
import build.raft.app.data.feishuSyncStateOrNull
import build.raft.app.data.parseRaftChannelDetail
import build.raft.app.data.parseRaftHome
import build.raft.app.data.toConversationSummary
import build.raft.app.data.toHomeChannelRow
import build.raft.app.data.toSharedConversationDirectoryProjection
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.model.ServerId
import build.raft.app.settings.SharedHomeConversationRowProjector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A Slack channel's `channel.bridge` (task #396; botiverse/slock e60211734 #16042): the provider makes it
 * a Slack channel (its glyph, its External section, no "Slack" label), and the rest says whether its sync
 * stopped, the warning Badge on its header and sidebar row (web slackSyncHeaderState.ts,
 * ChannelSlackSyncBadge.tsx). Both reach the Home row, the Home item, the directory and the header.
 */
class RaftSlackChannelBridgeTest {
    @Test
    fun channelListCarriesSlackBridgeProviderAndOmitsItWithoutBridge() {
        val result =
            parseRaftHome(
                payload =
                    HomeNetworkPayload(
                        serverId = ServerId("server-1"),
                        channels =
                            listOf(
                                HomeChannelWireDto(
                                    id = "bridged-1",
                                    name = "slack-sync",
                                    type = "channel",
                                    bridge =
                                        HomeChannelBridgeWireDto(
                                            provider = "slack",
                                            providerConversationId = "C0123",
                                            state = "active"
                                        )
                                ),
                                HomeChannelWireDto(id = "plain-1", name = "general", type = "channel")
                            ),
                        directMessages = emptyList(),
                        unreadCounts = emptyMap(),
                        serverUnreadSummary = emptyList()
                    ),
                session = sampleSession()
            )

        assertTrue(result is DataResult.Content)
        val bridged = result.data.channels.first { it.channelId?.value == "bridged-1" }
        val plain = result.data.channels.first { it.channelId?.value == "plain-1" }
        assertEquals("slack", bridged.bridgeProvider)
        assertNull(bridged.bridgeSyncProblem)
        assertNull(plain.bridgeProvider)
    }

    @Test
    fun channelDetailDecodesServerBridgeShapeAndToleratesMissingOrBlankProvider() {
        val bridged =
            parseRaftChannelDetail(
                """{"id":"c1","name":"sync","type":"channel",""" +
                    """"bridge":{"provider":"slack","providerConversationId":"C0123","state":"paused"}}"""
            )
        val absent = parseRaftChannelDetail("""{"id":"c2","name":"general","type":"channel"}""")
        val nullBridge = parseRaftChannelDetail("""{"id":"c3","name":"general","type":"channel","bridge":null}""")
        val blank = parseRaftChannelDetail("""{"id":"c4","name":"general","type":"channel","bridge":{"provider":" "}}""")

        assertEquals("slack", bridged?.bridgeProvider)
        // Paused with no reason is a pair still being set up: no badge (web slackSyncHeaderState).
        assertNull(bridged?.bridgeSyncProblem)
        assertNull(absent?.bridgeProvider)
        assertNull(nullBridge?.bridgeProvider)
        assertNull(blank?.bridgeProvider)
    }

    private data class SyncCase(val name: String, val bridge: HomeChannelBridgeWireDto?, val problem: RaftBridgeSyncProblem?)

    @Test
    fun theSyncBadgeFollowsTheWebHeaderState() {
        val slack = HomeChannelBridgeWireDto(provider = "slack", providerConversationId = "C_PRODUCTION_GENERAL", state = "active")
        val cases =
            listOf(
                SyncCase("syncing", slack, null),
                SyncCase("not connected", null, null),
                // botiverse/slock e60211734 packages/server/src/services/slackBridgeProductionComposition.test.ts:
                // an installation waiting for reauthorization stops every pair it carries.
                SyncCase("install reauth", slack.copy(installState = "reauth_required"), RaftBridgeSyncProblem.Paused),
                SyncCase("install revoked", slack.copy(installState = "revoked"), RaftBridgeSyncProblem.Paused),
                SyncCase("quarantined", slack.copy(state = "quarantined"), RaftBridgeSyncProblem.Paused),
                SyncCase(
                    "slack channel archived",
                    slack.copy(state = "paused", stateReason = "provider_channel_archived"),
                    RaftBridgeSyncProblem.Paused,
                ),
                SyncCase("pair being set up", slack.copy(state = "paused", stateReason = "provisioning_preflight_pending"), null),
                SyncCase("paused without a reason", slack.copy(state = "paused"), null),
                SyncCase(
                    "held for Slack",
                    slack.copy(outbound = HomeChannelBridgeOutboundWireDto(status = "waiting", reason = "invite_app", since = "2026-11-21T10:00:00.000Z")),
                    RaftBridgeSyncProblem.Waiting,
                ),
                SyncCase(
                    "held too long",
                    slack.copy(outbound = HomeChannelBridgeOutboundWireDto(status = "stalled", since = "2026-11-21T10:00:00.000Z")),
                    RaftBridgeSyncProblem.Stalled,
                ),
                // A status the app does not know draws no badge (logged), as the web draws none.
                SyncCase("unknown hold", slack.copy(outbound = HomeChannelBridgeOutboundWireDto(status = "parked")), null),
                SyncCase("another provider", slack.copy(provider = "discord", installState = "revoked"), null),
            )
        for (case in cases) {
            assertEquals(case.problem, case.bridge.bridgeSyncProblemOrNull(), case.name)
        }
    }

    @Test
    fun heldForSlackSaysWhyLikeTheWeb() {
        // botiverse/slock #12616 slackPairWaitingReasonId: a hold with a `detail` is one Raft can't confirm
        // yet, whatever its `reason` (still "configuration" for older clients); otherwise the reason.
        val slack = HomeChannelBridgeWireDto(provider = "slack", providerConversationId = "C1", state = "active")
        fun held(reason: String?, detail: String? = null) =
            slack.copy(outbound = HomeChannelBridgeOutboundWireDto(status = "waiting", reason = reason, detail = detail))
                .bridgeSyncStateOrNull()
        assertEquals(
            RaftBridgeSyncState(RaftBridgeSyncProblem.Waiting, RaftBridgeSyncReason.SlackWaitingConfirming),
            held("configuration", detail = "history_limited"),
        )
        assertEquals(RaftBridgeSyncReason.SlackWaitingConfirming, held("configuration", detail = "marker_unconfirmed")?.reason)
        assertEquals(RaftBridgeSyncReason.SlackWaitingConfiguration, held("configuration")?.reason)
        assertEquals(RaftBridgeSyncReason.SlackWaitingInviteApp, held("invite_app")?.reason)
        // A reason the app does not know keeps the badge and the generic tooltip.
        assertEquals(RaftBridgeSyncState(RaftBridgeSyncProblem.Waiting, RaftBridgeSyncReason.SlackWaiting), held("new_reason"))
    }

    @Test
    fun feishuSyncBadgeMatchesWebHeaderStateAndQueueSummary() {
        // botiverse/slock #17858 tests/externalBridgeProvider.test.ts: every Feishu pair reason,
        // outbound hold summary, quarantined, and never-synced provisioning_* exclusion.
        val feishu = HomeChannelBridgeWireDto(provider = "feishu", providerConversationId = "oc_1", state = "active")
        fun paused(reason: String?) = feishu.copy(state = "paused", stateReason = reason).feishuSyncStateOrNull()

        assertEquals(RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, RaftBridgeSyncReason.FeishuManagerPaused), paused("manager_paused"))
        assertEquals(RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, RaftBridgeSyncReason.FeishuBotRemoved), paused("provider_bot_removed"))
        assertEquals(RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, RaftBridgeSyncReason.FeishuDisbanded), paused("provider_channel_deleted"))
        assertEquals(RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, RaftBridgeSyncReason.FeishuExternal), paused("provider_conversation_external"))
        assertEquals(RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, RaftBridgeSyncReason.FeishuOther), paused("something_new"))
        assertNull(paused(null), "paused without a reason draws no badge")
        assertNull(paused("provisioning_preflight_pending"), "a pair waiting for its first enable is setup, not stopped")
        assertNull(
            feishu.copy(
                state = "paused",
                stateReason = "provisioning_preflight_pending",
                installState = "reauth_required",
            ).feishuSyncStateOrNull(),
            "never synced: refused credentials are Settings' to show, never a stopped-sync Badge (peng #74)",
        )
        assertNull(feishu.feishuSyncStateOrNull())
        assertEquals(
            RaftBridgeSyncState(RaftBridgeSyncProblem.Stalled, RaftBridgeSyncReason.FeishuStalled),
            feishu.copy(state = "quarantined").feishuSyncStateOrNull(),
        )
        assertEquals(
            RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, RaftBridgeSyncReason.FeishuReauthorize),
            feishu.copy(installState = "reauth_required").feishuSyncStateOrNull(),
        )
        assertEquals(
            RaftBridgeSyncState(RaftBridgeSyncProblem.Paused, RaftBridgeSyncReason.FeishuOther),
            feishu.copy(installState = "revoked").feishuSyncStateOrNull(),
        )
        assertEquals(
            RaftBridgeSyncState(RaftBridgeSyncProblem.Waiting, RaftBridgeSyncReason.FeishuWaiting),
            feishu.copy(outbound = HomeChannelBridgeOutboundWireDto(status = "waiting", reason = "connection", since = "2026-12-02T00:00:00Z")).feishuSyncStateOrNull(),
        )
        assertEquals(
            RaftBridgeSyncState(RaftBridgeSyncProblem.Stalled, RaftBridgeSyncReason.FeishuStalled),
            feishu.copy(outbound = HomeChannelBridgeOutboundWireDto(status = "stalled", since = "2026-12-02T00:00:00Z")).feishuSyncStateOrNull(),
        )
        assertNull(feishu.copy(outbound = HomeChannelBridgeOutboundWireDto(status = "parked")).feishuSyncStateOrNull())
        // Shared bridgeSyncStateOrNull routes both Slack and Feishu.
        assertEquals(
            feishu.copy(state = "paused", stateReason = "provider_bot_removed").feishuSyncStateOrNull(),
            feishu.copy(state = "paused", stateReason = "provider_bot_removed").bridgeSyncStateOrNull(),
        )
    }

    @Test
    fun aStoppedSyncReachesTheHomeRowTheItemAndTheDirectory() {
        val row =
            requireNotNull(
                parseRaftChannelDetail(
                    """{"id":"c1","name":"sync","type":"private","bridge":{"provider":"slack",""" +
                        """"providerConversationId":"C0123","state":"active","outbound":{"status":"stalled","since":"2026-11-21T10:00:00.000Z"}}}"""
                )
            )
        assertEquals(RaftBridgeSyncProblem.Stalled, row.bridgeSyncProblem)
        assertEquals(RaftBridgeSyncProblem.Stalled, row.toConversationSummary().toHomeChannelRow().bridgeSyncProblem)

        val item = SharedHomeConversationRowProjector().project(row)
        assertEquals(RaftBridgeSyncProblem.Stalled, item.bridgeSyncProblem)

        // The directory row is what the channel header reads (ThreadPayloadTest covers the header).
        val projection = requireNotNull(row.toSharedConversationDirectoryProjection(ServerId("server-1")))
        assertEquals(RaftBridgeSyncProblem.Stalled, projection.bridgeSyncProblem)
        assertEquals("slack", projection.bridgeProvider)

        // Feishu stopped sync & reason propagate through the exact same pipeline.
        val feishuRow =
            requireNotNull(
                parseRaftChannelDetail(
                    """{"id":"f1","name":"feishu-ops","type":"private","bridge":{"provider":"feishu",""" +
                        """"providerConversationId":"oc_1","state":"active","outbound":{"status":"waiting","reason":"connection","since":"2026-12-02T00:00:00.000Z"}}}"""
                )
            )
        assertEquals("feishu", feishuRow.bridgeProvider)
        assertEquals(RaftBridgeSyncProblem.Waiting, feishuRow.bridgeSyncProblem)
        assertEquals(RaftBridgeSyncReason.FeishuWaiting, feishuRow.bridgeSyncReason)
        val roundTripped = feishuRow.toConversationSummary().toHomeChannelRow()
        assertEquals(RaftBridgeSyncProblem.Waiting, roundTripped.bridgeSyncProblem)
        assertEquals(RaftBridgeSyncReason.FeishuWaiting, roundTripped.bridgeSyncReason)

        val feishuItem = SharedHomeConversationRowProjector().project(feishuRow)
        assertEquals("feishu", feishuItem.bridgeProvider)
        assertEquals(RaftBridgeSyncProblem.Waiting, feishuItem.bridgeSyncProblem)
        assertEquals(RaftBridgeSyncReason.FeishuWaiting, feishuItem.bridgeSyncReason)

        val feishuProjection = requireNotNull(feishuRow.toSharedConversationDirectoryProjection(ServerId("server-1")))
        assertEquals("feishu", feishuProjection.bridgeProvider)
        assertEquals(RaftBridgeSyncProblem.Waiting, feishuProjection.bridgeSyncProblem)
        assertEquals(RaftBridgeSyncReason.FeishuWaiting, feishuProjection.bridgeSyncReason)
    }

    @Test
    fun onlyTheSlackProviderMakesASlackChannel() {
        assertTrue(isRaftSlackChannel("slack"))
        assertTrue(isRaftSlackChannel("SLACK"))
        assertFalse(isRaftSlackChannel("feishu"))
        assertFalse(isRaftSlackChannel(null))
        assertFalse(isRaftSlackChannel(""))
        assertFalse(isRaftSlackChannel("discord"))
        assertTrue(isRaftFeishuChannel("feishu"))
        assertTrue(isRaftFeishuChannel("FEISHU"))
        assertFalse(isRaftFeishuChannel("slack"))
        assertFalse(isRaftFeishuChannel(null))
    }

    private fun sampleSession(): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "artin@slock.ai", displayName = "Artin"),
            accessToken = "token-a",
            refreshToken = "token-r",
            selectedServerId = "server-1",
            servers = listOf(StoredAuthServer(id = "server-1", name = "Slock Community"))
        )
}
