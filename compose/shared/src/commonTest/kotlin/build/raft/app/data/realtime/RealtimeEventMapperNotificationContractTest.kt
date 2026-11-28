package build.raft.app.data.realtime

import build.raft.app.data.RaftNotificationRoute
import build.raft.app.data.parseRaftNotificationRoute
import build.raft.app.model.ChannelId
import build.raft.app.model.NotificationAccountSettingsChanged
import build.raft.app.model.NotificationBadgeUpdated
import build.raft.app.model.NotificationLevelChanged
import build.raft.app.model.NotificationNoticeReceived
import build.raft.app.model.NotificationPushReceived
import build.raft.app.model.NotificationRetracted
import build.raft.app.model.PerReceiverNotificationPrefsChanged
import build.raft.app.model.ServerNotificationPreferencesChanged
import build.raft.app.model.ThreadUpdated
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Socket payloads of the unified notification contract (botiverse/slock
 * `docs/contracts/notifications.md` §2.3, §4.1, §5; pinned SHA in
 * `contract-cases/notification-levels/SOURCE_SHA`).
 */
class RealtimeEventMapperNotificationContractTest {
    private val mapper = RealtimeEventMapper()

    @Test
    fun notificationPushCarriesTheEnvelope() {
        val push =
            assertIs<NotificationPushReceived>(
                mapper.map(
                    RealtimeSocketEvents.NotificationPush,
                    """
                    {
                      "serverId": "server-2", "kind": "dm", "channelId": "dm-1", "messageId": "m-9",
                      "title": "Ada", "body": "hello", "tag": "server-2:dm-1",
                      "id": "message:m-9", "category": "dm", "priority": "high", "seq": 41,
                      "groupKey": "server-2:dm-1", "conversationId": "dm-1",
                      "route": {"type": "dm", "serverId": "server-2", "channelId": "dm-1", "messageId": "m-9"},
                      "routeUrl": "/s/acme/dm/dm-1?msg=m-9", "silent": true, "previewMode": "full",
                      "deliveryId": "550e8400-e29b-41d4-a716-446655440000", "phoneAlert": true
                    }
                    """.trimIndent()
                )
            )
        assertEquals("message:m-9", push.notificationId)
        assertEquals("dm", push.category)
        assertEquals(41L, push.seq)
        assertEquals("server-2:dm-1", push.groupKey)
        assertEquals("dm-1", push.conversationId)
        assertEquals(true, push.silent)
        assertEquals("550e8400-e29b-41d4-a716-446655440000", push.deliveryId)
        assertEquals(true, push.phoneAlert)
        assertEquals(RaftNotificationRoute.DirectMessage("server-2", "dm-1", "m-9"), parseRaftNotificationRoute(push.routeJson))
    }

    @Test
    fun notificationPushFromAnOlderServerStillMaps() {
        val push =
            assertIs<NotificationPushReceived>(
                mapper.map(
                    RealtimeSocketEvents.NotificationPush,
                    """{"serverId":"s1","kind":"channel","channelId":"c1","messageId":"m1","title":"#a","body":"b","tag":"t"}"""
                )
            )
        assertNull(push.category)
        assertNull(push.seq)
        assertNull(push.routeJson)
        assertNull(push.deliveryId)
        assertNull(push.phoneAlert)
    }

    @Test
    fun anEventWithoutAMessageMapsToANotice() {
        // Contract §4.1: reminder / system_notice / test carry null identity fields and a groupKey.
        val notice =
            assertIs<NotificationNoticeReceived>(
                mapper.map(
                    RealtimeSocketEvents.NotificationPush,
                    """
                    {"serverId":"s1","kind":null,"channelId":null,"threadId":null,"parentChannelId":null,
                     "parentMessageId":null,"messageId":null,"seq":null,"conversationId":null,
                     "title":"Reminder","body":"Standup","tag":"s1:reminder","id":"reminder:r1:2026-10-30T09:00:00.000Z",
                     "category":"reminder","priority":"high","groupKey":"s1:reminder","route":null,
                     "routeUrl":"/s/acme/activity","silent":false,
                     "deliveryId":"660e8400-e29b-41d4-a716-446655440001","phoneAlert":false}
                    """.trimIndent()
                )
            )
        assertEquals("reminder", notice.category)
        assertEquals("s1:reminder", notice.groupKey)
        assertEquals("reminder:r1:2026-10-30T09:00:00.000Z", notice.notificationId)
        assertEquals("660e8400-e29b-41d4-a716-446655440001", notice.deliveryId)
        assertEquals(false, notice.phoneAlert)
        assertNull(notice.routeJson)
        // Without a category and groupKey a message-less payload stays dropped.
        assertNull(
            mapper.map(
                RealtimeSocketEvents.NotificationPush,
                """{"serverId":"s1","messageId":null,"title":"x","body":"y","tag":"t"}"""
            )
        )
    }

    @Test
    fun retractMapsWithNumberOrNullThroughSeq() {
        val partial =
            assertIs<NotificationRetracted>(
                mapper.map(
                    RealtimeSocketEvents.NotificationRetract,
                    """{"serverId":"s1","groupKey":"s1:c1","conversationId":"c1","throughSeq":12}"""
                )
            )
        assertEquals(12L, partial.throughSeq)
        assertEquals("s1:c1", partial.groupKey)
        val all =
            assertIs<NotificationRetracted>(
                mapper.map(
                    RealtimeSocketEvents.NotificationRetract,
                    """{"serverId":"s1","groupKey":"s1:c1","conversationId":"c1","throughSeq":null}"""
                )
            )
        assertNull(all.throughSeq)
        assertNull(mapper.map(RealtimeSocketEvents.NotificationRetract, """{"serverId":"s1","conversationId":"c1"}"""))
    }

    @Test
    fun notificationBadgeMapsValidFullSnapshotAndRejectsMalformedPayloads() {
        val mapped =
            assertIs<NotificationBadgeUpdated>(
                mapper.map(
                    RealtimeSocketEvents.NotificationBadge,
                    """{"computedAt":1700000001234,"total":5,"byServer":[{"serverId":"s1","count":2,"readSeq":10},{"serverId":"s2","count":3,"readSeq":0}]}"""
                )
            )
        assertEquals(1700000001234L, mapped.snapshot.computedAt)
        assertEquals(5, mapped.snapshot.total)
        assertEquals(2, mapped.snapshot.byServer.size)
        assertEquals("s1", mapped.snapshot.byServer[0].serverId)
        assertEquals(2, mapped.snapshot.byServer[0].count)
        assertEquals(10L, mapped.snapshot.byServer[0].readSeq)

        // Malformed payloads fail closed.
        assertNull(mapper.map(RealtimeSocketEvents.NotificationBadge, """{"computedAt":"1700000001234","total":5,"byServer":[]}"""))
        assertNull(mapper.map(RealtimeSocketEvents.NotificationBadge, """{"computedAt":1700000001234,"total":-1,"byServer":[]}"""))
        assertNull(mapper.map(RealtimeSocketEvents.NotificationBadge, """{"computedAt":1700000001234,"total":1,"byServer":[{"serverId":"s1","count":1.5,"readSeq":0}]}"""))
        assertNull(mapper.map(RealtimeSocketEvents.NotificationBadge, """{"computedAt":1700000001234,"total":1}"""))
    }

    @Test
    fun prefsUpdatedTypesMapToTheirEvents() {
        val channel =
            assertIs<NotificationLevelChanged>(
                mapper.map(
                    RealtimeSocketEvents.NotificationPrefsUpdated,
                    """{"type":"channel","serverId":"s1","scopeId":"c1","level":"none","prefsVersion":2}"""
                )
            )
        assertEquals("channel", channel.scope)
        assertEquals("none", channel.level)
        assertEquals(2L, channel.prefsVersion)
        val thread =
            assertIs<NotificationLevelChanged>(
                mapper.map(
                    RealtimeSocketEvents.NotificationPrefsUpdated,
                    """{"type":"thread","serverId":"s1","scopeId":"t1","level":"default","prefsVersion":1}"""
                )
            )
        assertEquals("default", thread.level)
        val server =
            assertIs<ServerNotificationPreferencesChanged>(
                mapper.map(
                    RealtimeSocketEvents.NotificationPrefsUpdated,
                    """{"type":"server","serverId":"s1","scopeId":"s1","level":"mentions","prefs":{"serverPushMode":"mentions"},"prefsVersion":4}"""
                )
            )
        assertEquals("mentions", server.serverPushMode)
        val account =
            assertIs<NotificationAccountSettingsChanged>(
                mapper.map(
                    RealtimeSocketEvents.NotificationPrefsUpdated,
                    """
                    {"type":"account","settings":{"pausedUntil":null,
                      "quietHours":{"enabled":true,"startMinute":1320,"endMinute":480,"timeZone":"Europe/Berlin"},
                      "previewMode":"sender_only","sound":false,"version":3}}
                    """.trimIndent()
                )
            )
        assertEquals(3, account.settings.version)
        assertEquals(false, account.settings.sound)
        assertTrue(account.settings.quietHours.enabled)
        assertEquals("Europe/Berlin", account.settings.quietHours.timeZone)
    }

    @Test
    fun aChannelMuteKeepsItsOriginalShape() {
        assertIs<PerReceiverNotificationPrefsChanged>(
            mapper.map(
                RealtimeSocketEvents.NotificationPrefsUpdated,
                """{"serverId":"s1","scopeId":"c1","prefs":{"activityMuted":true,"muteFromSeq":5},"prefsVersion":3}"""
            )
        )
        assertNull(
            mapper.map(
                RealtimeSocketEvents.NotificationPrefsUpdated,
                """{"type":"channel","serverId":"s1","scopeId":"c1","level":"loud","prefsVersion":2}"""
            ),
            "an unknown level is rejected"
        )
    }

    @Test
    fun threadUpdatedExtractsParentChannelIdFromLatestReplyConversationContext() {
        val fromContext =
            assertIs<ThreadUpdated>(
                mapper.map(
                    RealtimeSocketEvents.ThreadUpdated,
                    """
                    {
                      "parentMessageId": "pm-1",
                      "threadChannelId": "th-1",
                      "replyCount": 2,
                      "lastReplyAt": "2026-11-24T06:00:00Z",
                      "participantIds": ["u-2"],
                      "latestReply": {
                        "id": "m-2",
                        "seq": 9,
                        "content": "hi",
                        "senderId": "u-2",
                        "senderType": "user",
                        "senderName": "Cindy",
                        "createdAt": "2026-11-24T06:00:00Z",
                        "conversationContext": {
                          "channelId": "th-1",
                          "channelType": "thread",
                          "parentChannelId": "lounge-bugen",
                          "parentChannelType": "channel",
                          "parentMessageId": "pm-1"
                        }
                      }
                    }
                    """.trimIndent(),
                )
            )
        assertEquals(ChannelId("lounge-bugen"), fromContext.parentChannelId)
    }
}
