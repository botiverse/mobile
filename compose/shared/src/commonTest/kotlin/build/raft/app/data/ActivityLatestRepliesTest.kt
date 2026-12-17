@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import build.raft.app.ActivityConversationDmPeer
import build.raft.app.ActivityConversationListContext
import build.raft.app.activityConversationReplyLine
import build.raft.app.buildActivityDmPeersByPeerId
import build.raft.app.formatActivityReplyLineLatestSegment
import build.raft.app.formatActivityReplyLineSenderPrefix
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageHidden
import build.raft.app.model.MessageId
import build.raft.app.model.MessageType
import build.raft.app.model.MessageUpdated
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.resolveActivityReplyLineFlag
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityLatestRepliesTest {

    private class FakeFeatureFlagsApi(private val response: HomeNetworkResponse) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse = response
    }

    private fun ok(body: String): HomeNetworkResponse = HomeNetworkResponse(code = 200, bodyText = body)

    private fun sampleReplies(
        parentMessageId: String = "m1",
        threadChannelId: String = "thread-m1",
        count: Int = 3,
        repliers: List<LatestMessageReplierRef> =
            listOf(
                LatestMessageReplierRef("user-artin", LatestMessageReplierType.User),
                LatestMessageReplierRef("agent-1", LatestMessageReplierType.Agent),
                LatestMessageReplierRef("user-ray", LatestMessageReplierType.User),
            ),
        latestMessageId: String = "r3",
        senderType: LatestMessageReplierType = LatestMessageReplierType.User,
        senderId: String = "user-artin",
        senderName: String? = "artin",
        preview: String = "can **ex63** log in today?",
        createdAt: String = "2026-07-01T00:05:00.000Z",
        retracted: Boolean = false,
        unread: Boolean = true,
    ): LatestMessageReplies =
        LatestMessageReplies(
            parentMessageId = MessageId(parentMessageId),
            threadChannelId = ChannelId(threadChannelId),
            count = count,
            repliers = repliers,
            latest =
                LatestMessageReplySummary(
                    messageId = MessageId(latestMessageId),
                    senderType = senderType,
                    senderId = senderId,
                    senderName = senderName,
                    preview = preview,
                    createdAt = createdAt,
                    retracted = retracted,
                ),
            unread = unread,
        )

    private fun channelRow(
        channelId: String = "ch-1",
        lastMessageId: String = "m1",
        latestMessageReplies: LatestMessageReplies? = null,
    ): InboxItem =
        InboxItem(
            key = "channel:$channelId",
            kind = InboxItemKind.Channel,
            channelId = ChannelId(channelId),
            channelName = "general",
            lastMessageId = MessageId(lastMessageId),
            lastMessagePreview = "ship it",
            lastMessageAt = "2026-07-01T00:00:00.000Z",
            unreadCount = 1,
            latestMessageReplies = latestMessageReplies,
        )

    @Test
    fun activityReplyLineFlagDefaultsOffAndSupportsServerAndDiagnosticsOverrides() = runTest {
        val server = ServerId("s1")
        assertEquals("activity_reply_line_v0", ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY)
        assertTrue(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val enabled =
            SharedServerFeatureFlags(
                FakeFeatureFlagsApi(
                    ok("""{"evaluations":[{"key":"$ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""")
                )
            )
        assertFalse(enabled.isActivityReplyLineEnabled(null))
        assertFalse(enabled.isActivityReplyLineEnabled(server), "unresolved defaults OFF")
        enabled.prefetch(server)
        assertTrue(enabled.isActivityReplyLineEnabled(server))
        assertFalse(enabled.isActivityReplyLineEnabled(ServerId("s2")), "other server stays OFF")

        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { 1000L },
                readStateController = ReadStateV1DiagnosticOverrideController(nowMillis = { 1000L }),
            )
        assertTrue(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY in registry.supportedKeys)
        registry.configureEntitlement(true)

        registry.setMode(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        assertFalse(resolveActivityReplyLineFlag(enabled, registry, server.value))

        registry.setMode(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertTrue(resolveActivityReplyLineFlag(enabled, registry, "s2"))

        registry.setMode(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server)
        assertTrue(resolveActivityReplyLineFlag(enabled, registry, server.value))
        assertFalse(resolveActivityReplyLineFlag(enabled, registry, "s2"))
    }

    @Test
    fun inboxParserParsesValidLatestMessageRepliesAndFailsClosedOnMalformedPayloads() {
        val validJson =
            """
            {
              "items": [
                {
                  "kind": "channel",
                  "channelId": "c-1",
                  "channelName": "launch",
                  "lastMessageId": "m-1",
                  "lastMessagePreview": "Ready to ship",
                  "lastMessageAt": "2026-07-01T00:00:00.000Z",
                  "unreadCount": 2,
                  "latestMessageReplies": {
                    "parentMessageId": "m-1",
                    "threadChannelId": "t-1",
                    "count": 1000,
                    "repliers": [
                      {"id": "u-1", "type": "user"},
                      {"id": "a-1", "type": "agent"},
                      {"id": "ext-1", "type": "external_projection"},
                      {"id": "u-4", "type": "user"}
                    ],
                    "latest": {
                      "messageId": "r-9",
                      "senderType": "external_projection",
                      "senderId": "ext-1",
                      "senderName": "BridgeUser",
                      "preview": "looks good",
                      "bodyRevision": "42",
                      "createdAt": "2026-07-01T00:10:00.000Z",
                      "retracted": false
                    },
                    "unread": true
                  }
                },
                {
                  "kind": "dm",
                  "channelId": "dm-1",
                  "channelName": "Artin",
                  "lastMessageId": "m-2",
                  "lastMessagePreview": "ping",
                  "lastMessageAt": "2026-07-01T00:00:00.000Z",
                  "latestMessageReplies": {
                    "parentMessageId": "m-2",
                    "threadChannelId": "t-2",
                    "count": 1,
                    "repliers": [{"id": "u-2", "type": "user"}],
                    "latest": {
                      "messageId": "r-10",
                      "senderType": "user",
                      "senderId": "u-2",
                      "senderName": "Artin",
                      "preview": "should be cleared on retract",
                      "createdAt": "2026-07-01T00:11:00.000Z",
                      "retracted": true
                    },
                    "unread": false
                  }
                },
                {
                  "kind": "channel",
                  "channelId": "c-bad",
                  "channelName": "malformed",
                  "lastMessageId": "m-bad",
                  "lastMessagePreview": "still kept",
                  "lastMessageAt": "2026-07-01T00:00:00.000Z",
                  "latestMessageReplies": {
                    "parentMessageId": "m-bad",
                    "count": 0,
                    "repliers": [],
                    "latest": {
                      "messageId": "r-bad",
                      "senderType": "invalid_kind",
                      "senderId": "u-1",
                      "preview": "nope",
                      "createdAt": "not-a-timestamp",
                      "retracted": false
                    },
                    "unread": true
                  }
                },
                {
                  "kind": "thread",
                  "threadChannelId": "t-row",
                  "parentChannelId": "c-1",
                  "parentChannelName": "launch",
                  "parentMessageId": "m-root",
                  "parentMessagePreview": "root",
                  "latestActivityPreview": "reply",
                  "lastActivityAt": "2026-07-01T00:12:00.000Z",
                  "latestMessageReplies": {
                    "parentMessageId": "m-root",
                    "threadChannelId": "t-row",
                    "count": 2,
                    "repliers": [{"id": "u-1", "type": "user"}],
                    "latest": {
                      "messageId": "r-row",
                      "senderType": "user",
                      "senderId": "u-1",
                      "senderName": "Artin",
                      "preview": "ignored on thread rows",
                      "createdAt": "2026-07-01T00:12:00.000Z",
                      "retracted": false
                    },
                    "unread": true
                  }
                }
              ],
              "totalCount": 4,
              "totalUnreadCount": 2,
              "hasMore": false
            }
            """.trimIndent()

        val parsed = assertNotNull(parseSharedInboxSnapshot(validJson))
        assertEquals(4, parsed.items.size)

        val channel = parsed.items[0]
        val replies = assertNotNull(channel.latestMessageReplies)
        assertEquals(MessageId("m-1"), replies.parentMessageId)
        assertEquals(ChannelId("t-1"), replies.threadChannelId)
        assertEquals(1000, replies.count)
        assertEquals(3, replies.repliers.size, "capped to 3 repliers")
        assertEquals(LatestMessageReplierType.ExternalProjection, replies.repliers[2].type)
        assertEquals("BridgeUser", replies.latest.senderName)
        assertEquals("looks good", replies.latest.preview)
        assertEquals("42", replies.latest.bodyRevision)
        assertTrue(replies.unread)

        val dm = parsed.items[1]
        val dmReplies = assertNotNull(dm.latestMessageReplies)
        assertTrue(dmReplies.latest.retracted)
        assertEquals("", dmReplies.latest.preview, "retracted preview must be empty")
        assertFalse(dmReplies.unread)

        val malformed = parsed.items[2]
        assertEquals("channel:c-bad", malformed.key, "malformed latestMessageReplies must not drop the row")
        assertNull(malformed.latestMessageReplies)

        val thread = parsed.items[3]
        assertNull(thread.latestMessageReplies, "thread rows never carry latestMessageReplies")
    }

    @Test
    fun shownRepliesAndLiveTransitionsMatchWebSemantics() {
        val served = sampleReplies(count = 1, latestMessageId = "r1", createdAt = "2026-07-01T00:01:00.000Z", unread = false)
        val row = channelRow(lastMessageId = "m1", latestMessageReplies = served)

        // Mismatched parentMessageId hides the line.
        val staleRow = channelRow(lastMessageId = "m2", latestMessageReplies = served)
        assertNull(shownLatestReplies(staleRow, served))

        // Live reply moves the line on and prepends its sender (deduped, max 3).
        val frame =
            ThreadUpdated(
                parentMessageId = MessageId("m1"),
                threadChannelId = ChannelId("thread-m1"),
                replyCount = 2,
                lastReplyAt = "2026-07-01T00:06:00.000Z",
                participantIds = emptyList(),
                latestReply =
                    ReplyPreview(
                        messageId = "r2",
                        seq = 2L,
                        content = "done, thanks",
                        senderId = "user-new",
                        senderType = "user",
                        senderName = "NewUser",
                        createdAt = "2026-07-01T00:06:00.000Z",
                    ),
            )
        var state = ActivityLatestRepliesState().applyThreadUpdated(listOf(row), frame, unread = true)
        val afterLive = assertNotNull(shownLatestReplies(row, state.liveByParentMessageId[MessageId("m1")]))
        assertEquals(2, afterLive.count)
        assertEquals("done, thanks", afterLive.latest.preview)
        assertEquals("user-new", afterLive.repliers.first().id)
        assertEquals(3, afterLive.repliers.size)
        assertTrue(latestRepliesUnread(afterLive, state.seenAtEpochMillisByParentMessageId[MessageId("m1")]))

        // A stale served row without latestMessageReplies does not drop the live line.
        val rowWithoutServed = channelRow(lastMessageId = "m1", latestMessageReplies = null)
        assertEquals(afterLive, shownLatestReplies(rowWithoutServed, state.liveByParentMessageId[MessageId("m1")]))

        // System reply updates count only without overwriting latest reply preview or sender.
        val systemFrame =
            ThreadUpdated(
                parentMessageId = MessageId("m1"),
                threadChannelId = ChannelId("thread-m1"),
                replyCount = 3,
                lastReplyAt = "2026-07-01T00:07:00.000Z",
                participantIds = emptyList(),
                latestReply =
                    ReplyPreview(
                        messageId = "sys-1",
                        seq = 3L,
                        content = "system notice",
                        senderId = "system",
                        senderType = "system",
                        senderName = "System",
                        createdAt = "2026-07-01T00:07:00.000Z",
                    ),
                latestReplyMessageType = MessageType.System,
            )
        state = state.applyThreadUpdated(listOf(row), systemFrame, unread = true)
        val afterSystem = assertNotNull(shownLatestReplies(row, state.liveByParentMessageId[MessageId("m1")]))
        assertEquals(3, afterSystem.count)
        assertEquals("done, thanks", afterSystem.latest.preview)

        // Retraction drops preview words and keeps count.
        state = state.applyMessageRetracted(listOf(row), MessageId("r2"))
        val afterRetract = assertNotNull(shownLatestReplies(row, state.liveByParentMessageId[MessageId("m1")]))
        assertTrue(afterRetract.latest.retracted)
        assertEquals("", afterRetract.latest.preview)
        assertEquals(3, afterRetract.count)

        // Reading the thread channel settles unread up to r2; a newer reply becomes unread again.
        state = state.markSeenForChannel(listOf(row), ChannelId("thread-m1"))
        assertFalse(latestRepliesUnread(afterRetract, state.seenAtEpochMillisByParentMessageId[MessageId("m1")]))

        val laterFrame =
            ThreadUpdated(
                parentMessageId = MessageId("m1"),
                threadChannelId = ChannelId("thread-m1"),
                replyCount = 4,
                lastReplyAt = "2026-07-01T00:09:00.000Z",
                participantIds = emptyList(),
                latestReply =
                    ReplyPreview(
                        messageId = "r4",
                        seq = 4L,
                        content = "one more",
                        senderId = "user-artin",
                        senderType = "user",
                        senderName = "artin",
                        createdAt = "2026-07-01T00:09:00.000Z",
                    ),
            )
        state = state.applyThreadUpdated(listOf(row), laterFrame, unread = true)
        val afterLater = assertNotNull(shownLatestReplies(row, state.liveByParentMessageId[MessageId("m1")]))
        assertTrue(latestRepliesUnread(afterLater, state.seenAtEpochMillisByParentMessageId[MessageId("m1")]))
    }

    @Test
    fun storeDoesZeroReplyLineWorkWhenFlagOffAndTracksLiveEventsWhenFlagOn() = runTest {
        val initialRow = channelRow(channelId = "ch-1", lastMessageId = "m1", latestMessageReplies = sampleReplies(count = 1, latestMessageId = "r1", createdAt = "2026-07-01T00:01:00.000Z", unread = false))
        val replyFrame =
            ThreadUpdated(
                parentMessageId = MessageId("m1"),
                threadChannelId = ChannelId("thread-m1"),
                replyCount = 2,
                lastReplyAt = "2026-07-01T00:06:00.000Z",
                participantIds = emptyList(),
                latestReply =
                    ReplyPreview(
                        messageId = "r2",
                        seq = 2L,
                        content = "live update",
                        senderId = "user-artin",
                        senderType = "user",
                        senderName = "artin",
                        createdAt = "2026-07-01T00:06:00.000Z",
                    ),
            )

        // Flag OFF: zero mutations to latestRepliesState on live events, retractions, hides, or opens.
        val storeOff =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(initialRow)))),
                activityReplyLineEnabled = { false },
            )
        storeOff.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        storeOff.dispatch(SharedActivityIntent.ApplyRealtimeEvent(replyFrame))
        storeOff.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageHidden(MessageId("r2"), ChannelId("thread-m1"))))
        storeOff.dispatch(SharedActivityIntent.RowOpened(initialRow))
        runCurrent()
        assertEquals(ActivityLatestRepliesState(), storeOff.state.value.latestRepliesState)

        // Flag ON: live replies, retractions, delete-for-me, and read/open settlement all apply.
        val storeOn =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(initialRow)))),
                activityReplyLineEnabled = { true },
            )
        storeOn.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        storeOn.dispatch(SharedActivityIntent.ApplyRealtimeEvent(replyFrame))
        runCurrent()
        val live = assertNotNull(storeOn.state.value.latestRepliesState.liveByParentMessageId[MessageId("m1")])
        assertEquals(2, live.count)
        assertEquals("live update", live.latest.preview)
        assertTrue(live.unread)

        // Retracting r2 drops its preview words.
        val retractedMessage =
            Message(
                id = MessageId("r2"),
                threadId = ThreadId("thread-m1"),
                channelId = ChannelId("thread-m1"),
                author = MemberProfile(MemberId("user-artin"), "artin", "artin", MemberKind.Human),
                body = "This message was retracted.",
                timestampLabel = "2026-07-01T00:06:00.000Z",
                deletedAt = "2026-07-01T00:07:00.000Z",
            )
        storeOn.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageUpdated(retractedMessage)))
        runCurrent()
        val afterRetract = assertNotNull(storeOn.state.value.latestRepliesState.liveByParentMessageId[MessageId("m1")])
        assertTrue(afterRetract.latest.retracted)
        assertEquals("", afterRetract.latest.preview)

        // Opening the row marks its replies seen.
        storeOn.dispatch(SharedActivityIntent.RowOpened(initialRow))
        runCurrent()
        assertFalse(
            latestRepliesUnread(
                afterRetract,
                storeOn.state.value.latestRepliesState.seenAtEpochMillisByParentMessageId[MessageId("m1")],
            )
        )

        // Delete-for-me records hidden reply message id.
        storeOn.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageHidden(MessageId("r2"), ChannelId("thread-m1"))))
        runCurrent()
        assertTrue(MessageId("r2") in storeOn.state.value.latestRepliesState.hiddenForMeMessageIds)

        // Remote read of thread channel settles a newer unread reply.
        val newerReply =
            replyFrame.copy(
                replyCount = 3,
                lastReplyAt = "2026-07-01T00:10:00.000Z",
                latestReply = replyFrame.latestReply!!.copy(messageId = "r3", seq = 3L, createdAt = "2026-07-01T00:10:00.000Z"),
            )
        storeOn.dispatch(SharedActivityIntent.ApplyRealtimeEvent(newerReply))
        runCurrent()
        val afterNewer = assertNotNull(storeOn.state.value.latestRepliesState.liveByParentMessageId[MessageId("m1")])
        assertTrue(
            latestRepliesUnread(
                afterNewer,
                storeOn.state.value.latestRepliesState.seenAtEpochMillisByParentMessageId[MessageId("m1")],
            )
        )
        storeOn.dispatch(
            SharedActivityIntent.ApplyRealtimeEvent(
                PerReceiverReadStateChanged(
                    serverId = ServerId("server-1"),
                    scopes = listOf(PerReceiverReadStateScope(scopeId = ChannelId("thread-m1"), readStateVersion = 1L, maxReadSeq = 3L)),
                )
            )
        )
        runCurrent()
        assertFalse(
            latestRepliesUnread(
                afterNewer,
                storeOn.state.value.latestRepliesState.seenAtEpochMillisByParentMessageId[MessageId("m1")],
            )
        )
    }

    @Test
    fun senderPrefixUsesAsciiColonWhenBodyPresentAndOmitsColonForAttachmentOnlyReplies() {
        assertEquals("artin: ", formatActivityReplyLineSenderPrefix("artin", hasBody = true))
        assertEquals("小明: ", formatActivityReplyLineSenderPrefix("小明", hasBody = true))
        assertEquals("太郎: ", formatActivityReplyLineSenderPrefix("太郎", hasBody = true))
        assertEquals("artin", formatActivityReplyLineSenderPrefix("artin", hasBody = false))
        assertEquals("artin: hello", formatActivityReplyLineLatestSegment("artin", "hello"))
        assertEquals("artin", formatActivityReplyLineLatestSegment("artin", null))
        assertEquals("You deleted this message (only for you)", formatActivityReplyLineLatestSegment(null, "You deleted this message (only for you)"))
    }

    @Test
    fun storeRespectsDiagnosticFeatureFlagOverridesForActivityReplyLine() = runTest {
        val serverId = ServerId("server-1")
        val initialRow =
            channelRow(
                lastMessageId = "m1",
                latestMessageReplies = sampleReplies(parentMessageId = "m1", count = 1, latestMessageId = "r1", preview = "first"),
            )
        val replyFrame =
            ThreadUpdated(
                threadChannelId = ChannelId("thread-m1"),
                parentChannelId = ChannelId("ch-1"),
                parentMessageId = MessageId("m1"),
                replyCount = 2,
                lastReplyAt = "2026-07-01T00:06:00.000Z",
                participantIds = emptyList(),
                latestReply =
                    ReplyPreview(
                        messageId = "r2",
                        seq = 2L,
                        content = "forced live update",
                        senderId = "user-artin",
                        senderType = "user",
                        senderName = "artin",
                        createdAt = "2026-07-01T00:06:00.000Z",
                    ),
            )
        val retractedMessage =
            Message(
                id = MessageId("r2"),
                threadId = ThreadId("thread-m1"),
                channelId = ChannelId("thread-m1"),
                author = MemberProfile(MemberId("user-artin"), "artin", "artin", MemberKind.Human),
                body = "This message was retracted.",
                timestampLabel = "2026-07-01T00:06:00.000Z",
                deletedAt = "2026-07-01T00:07:00.000Z",
            )
        val hiddenEvent = MessageHidden(MessageId("r2"), ChannelId("thread-m1"))

        // Case 1: server flag is OFF, Diagnostics ForceOn enables live thread/retract/hide updates.
        val serverFlagsOff =
            SharedServerFeatureFlags(
                FakeFeatureFlagsApi(
                    ok("""{"evaluations":[{"key":"$ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY","enabled":false,"reason":"server_rule"}]}""")
                )
            )
        serverFlagsOff.prefetch(serverId)
        assertFalse(serverFlagsOff.isActivityReplyLineEnabled(serverId))

        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { 1000L },
                readStateController = ReadStateV1DiagnosticOverrideController(nowMillis = { 1000L }),
            )
        registry.configureEntitlement(true)

        val storeServerOff =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(initialRow)))),
                activityReplyLineEnabled = { sid -> resolveEffectiveActivityReplyLineFlag(serverFlagsOff, registry, sid) },
            )
        storeServerOff.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        // Mode = Server (server flag OFF) -> zero mutations.
        storeServerOff.dispatch(SharedActivityIntent.ApplyRealtimeEvent(replyFrame))
        runCurrent()
        assertEquals(ActivityLatestRepliesState(), storeServerOff.state.value.latestRepliesState)

        // Mode = ForceOn -> store processes thread:updated, message:updated (retract), and message:hidden.
        registry.setMode(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        storeServerOff.dispatch(SharedActivityIntent.ApplyRealtimeEvent(replyFrame))
        runCurrent()
        val forcedLive = assertNotNull(storeServerOff.state.value.latestRepliesState.liveByParentMessageId[MessageId("m1")])
        assertEquals(2, forcedLive.count)
        assertEquals("forced live update", forcedLive.latest.preview)

        storeServerOff.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageUpdated(retractedMessage)))
        runCurrent()
        val forcedRetracted = assertNotNull(storeServerOff.state.value.latestRepliesState.liveByParentMessageId[MessageId("m1")])
        assertTrue(forcedRetracted.latest.retracted)
        assertEquals("", forcedRetracted.latest.preview)

        storeServerOff.dispatch(SharedActivityIntent.ApplyRealtimeEvent(hiddenEvent))
        runCurrent()
        assertTrue(MessageId("r2") in storeServerOff.state.value.latestRepliesState.hiddenForMeMessageIds)

        // Case 2: server flag is ON, Diagnostics ForceOff suppresses all live transitions.
        val serverFlagsOn =
            SharedServerFeatureFlags(
                FakeFeatureFlagsApi(
                    ok("""{"evaluations":[{"key":"$ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""")
                )
            )
        serverFlagsOn.prefetch(serverId)
        assertTrue(serverFlagsOn.isActivityReplyLineEnabled(serverId))

        registry.setMode(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        val storeServerOn =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(initialRow)))),
                activityReplyLineEnabled = { sid -> resolveEffectiveActivityReplyLineFlag(serverFlagsOn, registry, sid) },
            )
        storeServerOn.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()

        storeServerOn.dispatch(SharedActivityIntent.ApplyRealtimeEvent(replyFrame))
        storeServerOn.dispatch(SharedActivityIntent.ApplyRealtimeEvent(MessageUpdated(retractedMessage)))
        storeServerOn.dispatch(SharedActivityIntent.ApplyRealtimeEvent(hiddenEvent))
        runCurrent()
        assertEquals(ActivityLatestRepliesState(), storeServerOn.state.value.latestRepliesState)

        // Returning to Server mode re-enables live updates when server flag is ON.
        registry.setMode(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server)
        storeServerOn.dispatch(SharedActivityIntent.ApplyRealtimeEvent(replyFrame))
        runCurrent()
        assertEquals(
            2,
            assertNotNull(storeServerOn.state.value.latestRepliesState.liveByParentMessageId[MessageId("m1")]).count,
        )
    }

    @Test
    fun replierAvatarAndNameUseIndexedDmPeersByPeerId() {
        val primaryArtin =
            ActivityConversationDmPeer(
                peerId = "user-artin",
                peerIsAgent = false,
                avatarWireValue = "https://cdn.example/artin-primary.png",
                displayName = "Artin Primary",
                activityMuted = false,
            )
        val duplicateArtin =
            ActivityConversationDmPeer(
                peerId = "user-artin",
                peerIsAgent = false,
                avatarWireValue = "https://cdn.example/artin-dup.png",
                displayName = "Artin Duplicate",
                activityMuted = false,
            )
        val agentPeer =
            ActivityConversationDmPeer(
                peerId = "agent-1",
                peerIsAgent = true,
                avatarWireValue = "https://cdn.example/agent-dm.png",
                displayName = "Agent From DM",
                activityMuted = false,
            )
        val blankPeer =
            ActivityConversationDmPeer(
                peerId = "",
                peerIsAgent = false,
                avatarWireValue = "https://cdn.example/blank.png",
                displayName = "Ignored",
                activityMuted = false,
            )
        val dmPeersByChannelId =
            linkedMapOf(
                "dm-1" to primaryArtin,
                "dm-2" to duplicateArtin,
                "dm-agent" to agentPeer,
                "dm-blank" to blankPeer,
            )

        val indexed = buildActivityDmPeersByPeerId(dmPeersByChannelId)
        assertEquals(setOf("user-artin", "agent-1"), indexed.keys)
        assertEquals(primaryArtin, indexed["user-artin"])
        assertEquals(agentPeer, indexed["agent-1"])

        val context =
            ActivityConversationListContext(
                dmPeersByChannelId = dmPeersByChannelId,
                activityReplyLineEnabled = true,
            )
        assertEquals(indexed, context.dmPeersByPeerId)

        val row =
            channelRow(
                lastMessageId = "m1",
                latestMessageReplies =
                    sampleReplies(
                        parentMessageId = "m1",
                        repliers =
                            listOf(
                                LatestMessageReplierRef("user-artin", LatestMessageReplierType.User),
                                LatestMessageReplierRef("agent-1", LatestMessageReplierType.Agent),
                            ),
                        senderType = LatestMessageReplierType.User,
                        senderId = "user-artin",
                        senderName = "wire-artin",
                    ),
            )
        val projected =
            assertNotNull(
                row.activityConversationReplyLine(
                    context = context,
                    senderProfiles = emptyMap(),
                    muted = false,
                    latestHiddenForMe = false,
                    dmPeersByPeerId = indexed,
                )
            )
        assertEquals("Artin Primary", projected.directorySenderName)
        assertEquals("https://cdn.example/artin-primary.png", projected.repliers[0].avatarIdentity.avatarWireValue)
        assertEquals("https://cdn.example/agent-dm.png", projected.repliers[1].avatarIdentity.avatarWireValue)
    }
}
