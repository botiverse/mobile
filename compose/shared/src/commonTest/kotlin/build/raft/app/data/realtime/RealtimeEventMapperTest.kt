package build.raft.app.data.realtime

import build.raft.app.data.SettingsServerSidebarPinnedItem
import build.raft.app.data.TaskWireDto
import build.raft.app.data.toTaskSummary
import build.raft.app.model.ActivityPinsUpdated
import build.raft.app.model.AgentActivitySubscribed
import build.raft.app.model.ChannelAuthorityUpdated
import build.raft.app.model.ProductFeedbackUnreadUpdated
import build.raft.app.model.TaskStatus
import build.raft.app.model.AgentStatus
import build.raft.app.model.ComputerPairingChangeKind
import build.raft.app.model.ComputerPairingChanged
import build.raft.app.model.ComputerRestartDone
import build.raft.app.model.ConversationKind
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.Heartbeat
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageSystemProvenance
import build.raft.app.model.MessageType
import build.raft.app.model.MessageUpdated
import build.raft.app.model.NotificationPushReceived
import build.raft.app.model.PerReceiverNotificationPrefsChanged
import build.raft.app.model.PerReceiverPinnedChanged
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.Presence
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerNotificationPreferencesChanged
import build.raft.app.model.TaskCreated
import build.raft.app.model.TaskUpdated
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import build.raft.app.model.ToAnswerChangeKind
import build.raft.app.model.ToAnswerChanged
import build.raft.app.data.isAgentCreatedRefresh
import build.raft.app.data.isAgentProfileUpdate
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RealtimeEventMapperTest {
    @Test
    fun syncResumeRejectsWholeBatchAndSelectsGapRecoveryWhenOneMessageIsInvalid() {
        val logs = mutableListOf<String>()
        val event =
            RealtimeEventMapper(diagnosticsLogger = logs::add).map(
                RealtimeSocketEvents.SyncResumeResponse,
                """
                {
                  "currentSeq": 12,
                  "hasMore": false,
                  "messages": [
                    {
                      "id": "message-valid",
                      "seq": 11,
                      "channelId": "channel-1",
                      "threadId": "thread-1",
                      "content": "valid",
                      "messageType": "chat",
                      "senderType": "user",
                      "senderId": "user-1",
                      "senderName": "Artin"
                    },
                    {
                      "id": "message-invalid",
                      "seq": 12,
                      "channelId": "channel-1",
                      "threadId": "thread-1",
                      "content": "invalid",
                      "messageType": "chat",
                      "senderType": "system",
                      "senderId": "system",
                      "senderName": "System"
                    }
                  ]
                }
                """.trimIndent(),
            )

        val recovery = assertIs<Heartbeat>(event)
        assertEquals(12L, recovery.seq)
        assertTrue(logs.any { it == "sync_resume_projection_rejected recovery=heartbeat currentSeq=12" })
    }

    @Test
    fun messageUpdatedMapsReactionPayload() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageUpdated,
                """
                {
                  "id": "message-1",
                  "channelId": "channel-1",
                  "senderType": "user",
                  "messageType": "chat",
                  "senderId": "u1",
                  "senderName": "Artin",
                  "content": "hello",
                  "reactions": [
                    {
                      "emoji": "👀",
                      "count": 1,
                      "reactorIds": ["u2"],
                      "reactorNames": ["Cindy"]
                    }
                  ]
                }
                """.trimIndent()
            )

        val updated = assertIs<MessageUpdated>(event)
        val reaction = updated.message.reactions?.single()
        assertEquals("👀", reaction?.emoji)
        assertEquals(1, reaction?.count)
        assertEquals(listOf("u2"), reaction?.reactorIds)
        assertEquals(listOf("Cindy"), reaction?.reactorNames)
    }

    @Test
    fun messageUpdatedKeepsCreationTimeAsTimelineTimestamp() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageUpdated,
                """
                {
                  "id": "message-1",
                  "seq": 30,
                  "channelId": "channel-1",
                  "senderType": "agent",
                  "messageType": "chat",
                  "senderId": "agent-1",
                  "senderName": "Argus",
                  "content": "task state changed",
                  "createdAt": "2026-07-28T19:30:35+08:00",
                  "updatedAt": "2026-07-28T19:32:09+08:00"
                }
                """.trimIndent()
            )

        val updated = assertIs<MessageUpdated>(event)
        assertEquals("2026-07-28T19:30:35+08:00", updated.message.timestampLabel)
        assertEquals("2026-07-28T19:32:09+08:00", updated.message.updatedAtLabel)
    }

    @Test
    fun messageUpdatedTreatsExplicitNullReactionsAsCleared() {
        // A web-side "remove last reaction" emits `reactions: null`; realtime must clear
        // it, not preserve the stale reaction. Explicit JSON null maps to an empty list
        // so the store's realtime merge drops the removed reaction.
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageUpdated,
                """
                {
                  "id": "message-1",
                  "channelId": "channel-1",
                  "senderType": "user",
                  "messageType": "chat",
                  "senderId": "u1",
                  "senderName": "Artin",
                  "content": "hello",
                  "reactions": null
                }
                """.trimIndent()
            )

        val updated = assertIs<MessageUpdated>(event)
        assertEquals(emptyList(), updated.message.reactions)
    }

    @Test
    fun messageUpdatedKeepsReactionsNullWhenFieldAbsent() {
        // A content-only `message:updated` omits `reactions`; it must stay null so the
        // realtime merge preserves the message's existing reactions instead of wiping
        // them on an unrelated edit.
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageUpdated,
                """
                {
                  "id": "message-1",
                  "channelId": "channel-1",
                  "senderType": "user",
                  "messageType": "chat",
                  "senderId": "u1",
                  "senderName": "Artin",
                  "content": "edited body"
                }
                """.trimIndent()
            )

        val updated = assertIs<MessageUpdated>(event)
        assertNull(updated.message.reactions)
    }

    @Test
    fun messageUpdatedPrefersChannelIdForTimelineIdentityWhenThreadIdIsReplyStream() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageUpdated,
                """
                {
                  "id": "parent-message-1",
                  "threadId": "reply-stream-1",
                  "channelId": "parent-channel-1",
                  "senderType": "user",
                  "messageType": "chat",
                  "senderId": "u1",
                  "senderName": "Artin",
                  "content": "parent edited"
                }
                """.trimIndent()
            )

        val updated = assertIs<MessageUpdated>(event)
        assertEquals("parent-channel-1", updated.message.threadId.value)
        assertEquals("parent-channel-1", updated.message.channelId?.value)
        assertNull(updated.message.threadChannelId)
    }

    @Test
    fun messageNewRawPayloadMapsWithFullFields() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageNew,
                """
                {
                  "id": "msg-1",
                  "channelId": "ch-1",
                  "senderType": "user",
                  "messageType": "chat",
                  "senderId": "u1",
                  "senderName": "Artin",
                  "senderMembershipStatus": "active",
                  "content": "hello world",
                  "randomId": "rid-realtime-1",
                  "attachments": [
                    {
                      "id": "att-1",
                      "filename": "photo.png",
                      "mimeType": "image/png",
                      "sizeBytes": 1024,
                      "width": 800,
                      "height": 600,
                      "thumbnailUrl": "https://example.com/thumb.png"
                    }
                  ],
                  "reactions": [
                    { "emoji": "👍", "count": 2, "reactorIds": ["u2"], "reactorNames": ["Bob"] }
                  ]
                }
                """.trimIndent()
            )

        val messageNew = assertIs<MessageNew>(event)
        val message = messageNew.message
        assertEquals("msg-1", message.id.value)
        assertEquals("Artin", message.author.displayName)
        assertEquals("active", message.senderMembershipStatus)
        assertEquals("hello world", message.body)
        assertEquals("rid-realtime-1", message.randomId)

        val attachment = message.attachments.single()
        assertEquals("att-1", attachment.id.value)
        assertEquals("photo.png", attachment.name)
        assertEquals("image/png", attachment.mimeType)
        assertEquals(1024, attachment.sizeBytes)
        assertEquals("", attachment.sizeLabel)
        assertEquals(800, attachment.width)
        assertEquals(600, attachment.height)
        assertEquals("https://example.com/thumb.png", attachment.thumbnailUrl)

        val reaction = message.reactions?.single()
        assertEquals("👍", reaction?.emoji)
        assertEquals(2, reaction?.count)
        assertEquals(listOf("u2"), reaction?.reactorIds)
    }

    @Test
    fun messageNewPreservesThreadSystemMessageType() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageNew,
                """
                {
                  "id": "sys-done-1",
                  "channelId": "thread-1",
                  "senderType": "user",
                  "senderId": "system",
                  "senderName": "System",
                  "messageType": "system",
                  "content": "✅ artin moved #252 \"Implement Thread timeline system-message rendering\" to Done",
                  "createdAt": "2026-06-13T01:00:00Z",
                  "seq": 44
                }
                """.trimIndent()
            )

        val message = assertIs<MessageNew>(event).message
        assertEquals("sys-done-1", message.id.value)
        assertEquals("thread-1", message.channelId?.value)
        assertEquals(MessageType.System, message.messageType)
        assertEquals(MemberKind.System, message.author.kind)
        assertEquals(1_781_312_400_000L, message.createdAtEpochMillis)
        assertEquals("✅ artin moved #252 \"Implement Thread timeline system-message rendering\" to Done", message.body)
    }

    @Test
    fun messageEventsRejectUnknownSenderKindAndMessageTypeWithPayloadFreeDiagnostics() {
        val logs = mutableListOf<String>()
        val mapper = RealtimeEventMapper(diagnosticsLogger = logs::add)

        val unknownSender =
            mapper.map(
                RealtimeSocketEvents.MessageNew,
                """
                {
                  "id": "secret-message-id",
                  "channelId": "channel-1",
                  "senderType": "future-member",
                  "senderId": "secret-sender-id",
                  "senderName": "Secret Sender",
                  "messageType": "chat",
                  "content": "private body",
                  "createdAt": "2026-06-13T01:00:00Z"
                }
                """.trimIndent(),
            )
        val unknownMessageType =
            mapper.map(
                RealtimeSocketEvents.MessageUpdated,
                """
                {
                  "id": "secret-message-id-2",
                  "channelId": "channel-1",
                  "senderType": "user",
                  "senderId": "secret-sender-id-2",
                  "senderName": "Secret Sender Two",
                  "messageType": "future-message",
                  "content": "another private body",
                  "createdAt": "2026-06-13T01:00:00Z"
                }
                """.trimIndent(),
            )

        assertNull(unknownSender)
        assertNull(unknownMessageType)
        assertTrue(logs.any { it == "projection_value_rejected source=realtime_message_sender field=member_kind value=future-member" })
        assertTrue(logs.any { it == "projection_value_rejected source=realtime_message_type field=message_type value=future-message" })
        assertTrue(
            logs.none {
                "secret-message-id" in it || "secret-sender-id" in it || "private body" in it || "Secret Sender" in it
            },
        )
    }

    @Test
    fun taskCreatedKeepsUnknownStatusTaskAsUnknownBesideValidSibling() {
        val logs = mutableListOf<String>()
        val event =
            RealtimeEventMapper(diagnosticsLogger = logs::add).map(
                RealtimeSocketEvents.TaskCreated,
                """
                {
                  "channelId": "channel-3",
                  "tasks": [
                    {
                      "id": "task-invalid",
                      "messageId": "m-invalid",
                      "title": "Must not become Todo",
                      "status": "future-status"
                    },
                    {
                      "id": "task-valid",
                      "messageId": "m-valid",
                      "title": "Keep valid",
                      "status": "in_review"
                    }
                  ]
                }
                """.trimIndent(),
            )

        val created = assertIs<TaskCreated>(event)
        assertEquals(listOf("task-invalid", "task-valid"), created.tasks.map { it.id.value })
        assertEquals(listOf(TaskStatus.Unknown, TaskStatus.InReview), created.tasks.map { it.status })
        assertEquals(
            "projection_value_unknown source=realtime_task field=task_status value=future-status",
            logs.first { it.startsWith("projection_value_") },
        )
    }

    @Test
    fun taskUpdatedUsesEnvelopeChannelIdWhenTaskOmitsChannelId() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.TaskUpdated,
                """
                {
                  "channelId": "channel-2",
                  "task": {
                    "id": "task-2",
                    "revision": 42,
                    "messageId": "m2",
                    "taskNumber": 2,
                    "title": "Update channel two",
                    "status": "in_review",
                    "updatedAt": "2026-06-25T06:10:00Z"
                  }
                }
                """.trimIndent()
            )

        val updated = assertIs<TaskUpdated>(event)
        assertEquals("task-2", updated.task.id.value)
        assertEquals("channel-2", updated.task.channelId?.value)
        assertEquals("m2", updated.task.messageId?.value)
        assertEquals("m2", updated.task.parentMessageId?.value)
        assertEquals(42L, updated.task.revision)
    }

    @Test
    fun realtimeAndHttpTaskShapesProduceTheSameCanonicalFactAtOneRevision() {
        val http =
            TaskWireDto(
                id = "task-2",
                revision = 42L,
                messageId = "m2",
                channelId = "channel-http",
                channelName = "joint",
                taskNumber = 2,
                title = "Canonical task",
                status = "in_review",
                updatedAt = "2026-06-25T06:10:00Z"
            ).toTaskSummary()
        val realtime =
            assertIs<TaskUpdated>(
                RealtimeEventMapper().map(
                    RealtimeSocketEvents.TaskUpdated,
                    """
                    {
                      "channelId": "channel-realtime",
                      "task": {
                        "id": "task-2",
                        "revision": 42,
                        "messageId": "m2",
                        "channelName": "joint",
                        "taskNumber": 2,
                        "title": "Canonical task",
                        "status": "in_review",
                        "updatedAt": "2026-06-25T06:10:00Z"
                      }
                    }
                    """.trimIndent()
                )
            ).task

        assertEquals(
            http?.copy(channelId = null, channelName = null),
            realtime.copy(channelId = null, channelName = null)
        )
    }

    @Test
    fun directMessageNewOnlyMapsChannelCreatedPayload() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.DirectMessageNew,
                """{"channelId":"dm-1"}"""
            )

        val created = assertIs<DirectMessageCreated>(event)
        assertEquals("dm-1", created.channelId.value)
    }

    @Test
    fun directMessageNewKeepsItsServerIdAndOlderPayloadsHaveNone() {
        // slock#19646: `dm:new` names the DM's server; an older server sends `{ channelId }` only.
        val named =
            RealtimeEventMapper().map(RealtimeSocketEvents.DirectMessageNew, """{"channelId":"dm-1","serverId":"server-b"}""")
        assertEquals("server-b", assertIs<DirectMessageCreated>(named).serverId?.value)

        val unnamed = RealtimeEventMapper().map(RealtimeSocketEvents.DirectMessageNew, """{"channelId":"dm-1"}""")
        assertNull(assertIs<DirectMessageCreated>(unnamed).serverId)
    }

    @Test
    fun threadUpdatedAcceptsChannelIdFallbackAndUnreadMetadata() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ThreadUpdated,
                """
                {
                  "parentMessageId": "dm-parent-1",
                  "channelId": "dm-thread-1",
                  "replyCount": 1,
                  "unreadCount": 1,
                  "firstUnreadMessageId": "dm-reply-1",
                  "participantIds": ["u1", "agent-1"],
                  "latestReply": {
                    "id": "dm-reply-1",
                    "seq": 8,
                    "content": "hello",
                    "senderId": "agent-1",
                    "senderType": "agent",
                    "senderName": "MingQi",
                    "senderDisplayName": "明启",
                    "senderAvatarUrl": "/agent.webp",
                    "createdAt": "2026-07-24T08:00:00Z"
                  }
                }
                """.trimIndent()
            )

        val updated = assertIs<ThreadUpdated>(event)
        assertEquals("dm-parent-1", updated.parentMessageId.value)
        assertEquals("dm-thread-1", updated.threadChannelId.value)
        assertEquals(1, updated.replyCount)
        assertEquals(1, updated.unreadCount)
        assertEquals("dm-reply-1", updated.firstUnreadMessageId?.value)
        assertEquals("dm-reply-1", updated.latestReply?.messageId)
        assertEquals("MingQi", updated.latestReply?.senderName)
        assertEquals("明启", updated.latestReply?.senderDisplayName)
    }

    @Test
    fun threadUpdatedKeepsSlackBridgeLatestReply() {
        // Task #73: slock `projectThreadLatestReplyPayload` sends a Slack thread reply as the enriched
        // message (`senderType: external_projection`, avatar from `externalAuthor`). A null latestReply
        // made the replies host reject the frame, so the reply never reached the inline rows.
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ThreadUpdated,
                """
                {
                  "parentMessageId": "parent-1",
                  "threadChannelId": "thread-1",
                  "replyCount": 1,
                  "latestReply": {
                    "id": "reply-1",
                    "seq": 3,
                    "content": "from slack",
                    "senderId": "projection-1",
                    "senderType": "external_projection",
                    "senderName": "Yezi",
                    "senderDisplayName": "Yezi",
                    "senderAvatarUrl": "https://example.test/slack-avatar.png",
                    "messageType": "chat",
                    "createdAt": "2026-07-24T08:00:00Z"
                  }
                }
                """.trimIndent()
            )

        val reply = assertNotNull(assertIs<ThreadUpdated>(event).latestReply)
        assertEquals("reply-1", reply.messageId)
        assertEquals("external_projection", reply.senderType)
        assertEquals("Yezi", reply.senderDisplayName)
        assertEquals("https://example.test/slack-avatar.png", reply.senderAvatarUrl)
    }

    @Test
    fun threadUpdatedLatestReplyCarriesItsAttachmentCount() {
        // botiverse/slock #17700: `latestReply.attachmentCount`; an older server sends only `attachments`.
        fun latestReply(fields: String) =
            assertNotNull(
                assertIs<ThreadUpdated>(
                    RealtimeEventMapper().map(
                        RealtimeSocketEvents.ThreadUpdated,
                        """
                        {
                          "parentMessageId": "parent-1",
                          "threadChannelId": "thread-1",
                          "replyCount": 1,
                          "latestReply": {
                            "id": "reply-1",
                            "seq": 3,
                            "content": "[1 attachment]",
                            "senderId": "u1",
                            "senderType": "user",
                            "senderName": "U",
                            "createdAt": "2026-12-01T08:00:00Z"$fields
                          }
                        }
                        """.trimIndent()
                    )
                ).latestReply
            )
        assertEquals(2, latestReply(""", "attachmentCount": 2""").attachmentCount)
        assertEquals(1, latestReply(""", "attachments": [{"id": "a1"}]""").attachmentCount)
        assertEquals(null, latestReply(""", "attachments": []""").attachmentCount)
        assertEquals(null, latestReply("").attachmentCount)
    }

    @Test
    fun threadReplyUpdatedMapsTheEditedReplyAndItsParent() {
        // slock `emitExternalLinkedMessageUpdateToFrontend`: the enriched reply + `conversationContext`.
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ThreadReplyUpdated,
                """
                {
                  "id": "reply-1",
                  "channelId": "thread-1",
                  "seq": 7,
                  "senderType": "external_projection",
                  "senderId": "projection-1",
                  "senderName": "Yezi",
                  "content": "edited in Slack",
                  "createdAt": "2026-10-21T09:00:00.000Z",
                  "updatedAt": "2026-10-21T09:05:00.000Z",
                  "conversationContext": {
                    "channelType": "thread",
                    "parentMessageId": "parent-1",
                    "parentChannelId": "channel-1",
                    "parentChannelType": "channel"
                  }
                }
                """.trimIndent()
            )

        val updated = assertIs<ThreadReplyUpdated>(event)
        assertEquals("parent-1", updated.parentMessageId.value)
        assertEquals("channel-1", updated.parentChannelId.value)
        assertEquals("channel", updated.parentChannelType)
        assertEquals("thread-1", updated.threadChannelId.value)
        assertEquals("reply-1", updated.messageId.value)
        assertEquals(7L, updated.seq)
        assertEquals("edited in Slack", updated.content)
        assertEquals("2026-10-21T09:05:00.000Z", updated.updatedAt)
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ThreadReplyUpdated,
                """{"id":"m-1","channelId":"c-1","seq":1,"content":"x","updatedAt":"2026-10-21T09:05:00.000Z","conversationContext":{"channelType":"channel"}}""",
            ),
            "a top-level message is never a thread reply update",
        )
    }

    @Test
    fun threadUpdatedDoesNotPromoteStableHandleIntoDisplayNameProjection() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ThreadUpdated,
                """
                {
                  "parentMessageId": "parent-1",
                  "threadChannelId": "thread-1",
                  "replyCount": 1,
                  "latestReply": {
                    "id": "reply-1",
                    "seq": 1,
                    "content": "hello",
                    "senderId": "agent-1",
                    "senderType": "agent",
                    "senderName": "MingQi",
                    "createdAt": "2026-07-24T08:00:00Z"
                  }
                }
                """.trimIndent()
            )

        val updated = assertIs<ThreadUpdated>(event)
        assertEquals("MingQi", updated.latestReply?.senderName)
        assertNull(updated.latestReply?.senderDisplayName)
    }

    @Test
    fun threadUpdatedProjectsExistingRepliesSyncCoreV1Envelope() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ThreadUpdated,
                """
                {
                  "parentMessageId": "parent-1",
                  "threadChannelId": "thread-1",
                  "replyCount": 1,
                  "syncCoreReplyWindow": {
                    "producer": "message-service.thread-replies-window.v1",
                    "discussion": {
                      "root": { "kind": "message", "serverId": "server-1", "id": "parent-1" },
                      "relation": { "kind": "replies" },
                      "parentScopeKey": {
                        "serverId": "server-1",
                        "scopeKind": "channel",
                        "scopeId": "channel-1"
                      },
                      "backing": "sync-scope"
                    },
                    "window": { "kind": "sync-scope-window", "scopeCursor": null, "epoch": null }
                  },
                  "latestReply": {
                    "id": "reply-1",
                    "seq": 1,
                    "content": "hello",
                    "senderId": "user-1",
                    "senderType": "user",
                    "senderName": "user-1",
                    "createdAt": "2026-07-25T00:00:00Z"
                  }
                }
                """.trimIndent(),
            )

        val envelope = assertIs<ThreadUpdated>(event).syncCoreReplyWindow
        assertEquals("message-service.thread-replies-window.v1", envelope?.producer)
        assertEquals("server-1", envelope?.rootServerId)
        assertEquals("parent-1", envelope?.rootMessageId)
        assertEquals("channel", envelope?.parentScopeKind)
        assertEquals("channel-1", envelope?.parentScopeId)
        assertNull(envelope?.scopeCursor)
        assertNull(envelope?.epoch)
    }

    @Test
    fun agentActivityPreservesServerSeq() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivity,
                """
                {
                  "agentId": "agent-1",
                  "activity": "thinking",
                  "detail": "Planning",
                  "serverSeq": 42
                }
                """.trimIndent()
            )

        val presence = assertIs<MemberPresenceUpdated>(event)
        assertEquals("agent-1", presence.memberId.value)
        assertEquals(Presence.Active, presence.presence)
        assertEquals(MemberKind.Agent, presence.kind)
        assertEquals(AgentStatus.Thinking, presence.agentStatus)
        assertEquals("Planning", presence.statusLabel)
        assertEquals(42L, presence.serverSeq)
    }

    /** botiverse/slock 968d102d `AgentActivityStatePayload`: the coarse state of every agent, for status dots. */
    @Test
    fun agentActivityStateMapsToACoarsePresenceFact() {
        // (state, activity) -> status: the detailed activity when it agrees with the state, else the state.
        val cases =
            listOf(
                Triple("busy", "thinking", AgentStatus.Thinking),
                Triple("busy", "working", AgentStatus.Working),
                Triple("online", "online", AgentStatus.Online),
                Triple("online", "idle", AgentStatus.Online),
                Triple("offline", "offline", AgentStatus.Offline),
                Triple("error", "error", AgentStatus.Error),
            )
        cases.forEach { (state, activity, expected) ->
            val event =
                RealtimeEventMapper().map(
                    RealtimeSocketEvents.AgentActivityState,
                    """{"agentId":"agent-1","state":"$state","activity":"$activity","timestamp":1782367200000,"serverSeq":44}"""
                )
            val presence = assertIs<MemberPresenceUpdated>(event, "state=$state activity=$activity")
            assertEquals("agent-1", presence.memberId.value)
            assertEquals(MemberKind.Agent, presence.kind)
            assertEquals(expected, presence.agentStatus, "state=$state activity=$activity")
            assertEquals(expected.presence, presence.presence)
            assertEquals(44L, presence.serverSeq)
            assertTrue(presence.coarseState)
            assertNull(presence.statusLabel)
            assertTrue(presence.activityEntries.isEmpty())
        }
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivityState,
                """{"agentId":"agent-1","state":"sleeping","activity":"x","timestamp":1,"serverSeq":45}"""
            )
        )
        assertFalse(
            assertIs<MemberPresenceUpdated>(
                RealtimeEventMapper().map(
                    RealtimeSocketEvents.AgentActivity,
                    """{"agentId":"agent-1","activity":"online","serverSeq":46}"""
                )
            ).coarseState
        )
    }

    @Test
    fun agentActivitySubscribedCarriesTheJoinedIds() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivitySubscribed,
                """{"agentIds":["agent-1"," agent-2 ","","agent-1"]}"""
            )

        assertEquals(AgentActivitySubscribed(listOf("agent-1", "agent-2")), event)
        assertEquals(
            AgentActivitySubscribed(emptyList()),
            RealtimeEventMapper().map(RealtimeSocketEvents.AgentActivitySubscribed, """{"agentIds":[]}""")
        )
        assertTrue(RealtimeSocketEvents.AgentActivityState in RealtimeSocketEvents.ServerWireEvents)
        assertTrue(RealtimeSocketEvents.AgentActivitySubscribed in RealtimeSocketEvents.ServerWireEvents)
    }

    @Test
    fun agentActivityCompactionEntryProjectsWorkingStatus() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivity,
                """
                {
                  "agentId": "agent-1",
                  "activity": "online",
                  "detail": "",
                  "timestamp": 1782367200000,
                  "entries": [
                    { "kind": "compaction_started" }
                  ],
                  "serverSeq": 43
                }
                """.trimIndent()
            )

        val presence = assertIs<MemberPresenceUpdated>(event)
        assertEquals("agent-1", presence.memberId.value)
        assertEquals(Presence.Active, presence.presence)
        assertEquals(AgentStatus.Working, presence.agentStatus)
        assertEquals("Compacting context...", presence.statusLabel)
        assertEquals(43L, presence.serverSeq)
    }

    @Test
    fun agentActivityPreservesTrajectoryEntries() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivity,
                """
                {
                  "agentId": "agent-1",
                  "activity": "working",
                  "detail": "Running command",
                  "timestamp": 1782367200000,
                  "entries": [
                    {
                      "kind": "tool_start",
                      "toolName": "run_command",
                      "toolInput": {
                        "cmd": "echo hello",
                        "token": "secret"
                      },
                      "subagent": {
                        "parentToolUseId": "toolu-outer",
                        "subagentType": "Plan",
                        "phase": "active"
                      }
                    },
                    { "kind": "text", "text": "hello" },
                    { "kind": "status", "activity": "working", "detail": "Running command" }
                  ],
                  "serverSeq": 44
                }
                """.trimIndent()
            )

        val presence = assertIs<MemberPresenceUpdated>(event)
        assertEquals(AgentStatus.Working, presence.agentStatus)
        assertEquals("Running command", presence.statusLabel)
        val rows = presence.activityEntries
        assertEquals(3, rows.size)
        assertEquals("realtime:agent-1:seq:44:0:tool_start", rows[0].id)
        assertEquals("tool_start", rows[0].type)
        assertEquals("Running command", rows[0].title)
        assertEquals("Structured input: cmd", rows[0].body)
        assertEquals("run_command", rows[0].toolName)
        assertEquals(true, rows[0].isSubagent)
        assertEquals("Plan", rows[0].subagentType)
        assertEquals("1782367200000", rows[0].timestamp)
        assertEquals("Output", rows[1].title)
        assertEquals("hello", rows[1].body)
        assertEquals("Working", rows[2].title)
        assertEquals("Running command", rows[2].body)
        assertEquals("working", rows[2].statusActivity)
    }

    @Test
    fun agentActivityIgnoresInvalidPushedActivity() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivity,
                """
                {
                  "agentId": "agent-3",
                  "activity": "running_extension",
                  "detail": "Running extension"
                }
                """.trimIndent()
            )

        assertNull(event)
    }

    @Test
    fun agentActivityLifecycleActiveDoesNotProjectAsOnline() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivity,
                """
                {
                  "agentId": "agent-4",
                  "activity": "active",
                  "detail": ""
                }
                """.trimIndent()
            )

        assertNull(event)
    }

    @Test
    fun productFeedbackUnreadEventsMapWithTheirApp() {
        // botiverse/slock f0f773995 packages/shared/src/productFeedbackUnread.ts: both are subscribed.
        assertTrue(RealtimeSocketEvents.ProductFeedbackUnread in RealtimeSocketEvents.ServerWireEvents)
        assertTrue(RealtimeSocketEvents.ProductFeedbackAppUnread in RealtimeSocketEvents.ServerWireEvents)
        val mapper = RealtimeEventMapper()

        assertEquals(
            ProductFeedbackUnreadUpdated(source = "android", userId = null, unreadTotal = 3),
            mapper.map("product_feedback:app_unread", """{"source":"android","unreadTotal":3}"""),
        )
        assertEquals(
            ProductFeedbackUnreadUpdated(source = "web", userId = "user-1", unreadTotal = 0),
            mapper.map("product_feedback:unread", """{"userId":"user-1","unreadTotal":0}"""),
        )
        // Not a total: dropped.
        listOf(
            "product_feedback:app_unread" to """{"source":"ios","unreadTotal":-1}""",
            "product_feedback:app_unread" to """{"source":"","unreadTotal":1}""",
            "product_feedback:app_unread" to """{"source":"web","unreadTotal":1}""",
            "product_feedback:app_unread" to """{"source":"ios"}""",
            "product_feedback:unread" to """{"userId":" ","unreadTotal":1}""",
            "product_feedback:unread" to """{"unreadTotal":1}""",
        ).forEach { (name, payload) -> assertNull(mapper.map(name, payload), "$name $payload") }
    }

    @Test
    fun feedbackReportSessionRecordMapsTheComputersAnswer() {
        // botiverse/slock packages/shared/src/feedbackReportSessionRecord.ts, routes/servers.ts emit.
        assertTrue(RealtimeSocketEvents.FeedbackReportSessionRecord in RealtimeSocketEvents.ServerWireEvents)
        val mapper = RealtimeEventMapper()
        assertEquals(
            build.raft.app.model.FeedbackReportSessionRecord(feedbackReportId = "report-1", attached = true),
            mapper.map("feedback_report:session_record", """{"feedbackReportId":"report-1","sessionRecord":"attached"}"""),
        )
        assertEquals(
            build.raft.app.model.FeedbackReportSessionRecord(feedbackReportId = "report-2", attached = false),
            mapper.map("feedback_report:session_record", """{"feedbackReportId":"report-2","sessionRecord":"not_attached"}"""),
        )
        // Not one of the known answers (web sessionRecordAnswerFor): no answer.
        listOf(
            """{"feedbackReportId":"report-3","sessionRecord":"maybe"}""",
            """{"feedbackReportId":" ","sessionRecord":"attached"}""",
        ).forEach { payload -> assertNull(mapper.map("feedback_report:session_record", payload), payload) }
    }

    @Test
    fun actorUpdatedMapsAnAgentsExternalProjection() {
        // botiverse/slock actorResolveContract.ts actorUpdatedEventSchema.
        assertTrue(RealtimeSocketEvents.ActorUpdated in RealtimeSocketEvents.ServerWireEvents)
        val mapper = RealtimeEventMapper()
        assertEquals(
            build.raft.app.model.ActorUpdated(
                kind = build.raft.app.model.MemberKind.Agent,
                id = "agent-1",
                homeServerId = "server-b",
                name = "nova",
                displayName = "Nova",
                avatarUrl = "https://cdn.test/a.webp",
            ),
            mapper.map(
                "actor:updated",
                """{"kind":"agent","id":"agent-1","homeServerId":"server-b","name":"nova","displayName":"Nova","avatarUrl":"https://cdn.test/a.webp"}""",
            ),
        )
        // Only agents emit it; anything else is ignored, like web.
        assertNull(
            mapper.map("actor:updated", """{"kind":"human","id":"u-1","homeServerId":"server-b","name":"Ada","displayName":null,"avatarUrl":null}"""),
        )
    }

    @Test
    fun actorInvalidatedMapsValidRefsAndDropsMalformedEntries() {
        // botiverse/slock #18482 actorInvalidatedEventSchema.
        assertEquals("actor:invalidated", RealtimeSocketEvents.ActorInvalidated)
        assertTrue(RealtimeSocketEvents.ActorInvalidated in RealtimeSocketEvents.ServerWireEvents)
        val mapper = RealtimeEventMapper()
        assertEquals(
            build.raft.app.model.ActorInvalidated(
                actors =
                    listOf(
                        build.raft.app.model.ActorInvalidatedRef(build.raft.app.model.MemberKind.Agent, "agent-1"),
                        build.raft.app.model.ActorInvalidatedRef(build.raft.app.model.MemberKind.Human, "user-2"),
                    ),
            ),
            mapper.map(
                "actor:invalidated",
                """{"actors":[{"kind":"agent","id":"agent-1","extra":true},{"kind":"system","id":"sys-1"},{"kind":"human","id":"user-2"},{"kind":"agent","id":""}],"unknown":1}""",
            ),
        )
        assertNull(mapper.map("actor:invalidated", """{"actors":[]}"""))
        assertNull(mapper.map("actor:invalidated", """{"actors":[{"kind":"system","id":"sys-1"}]}"""))
    }

    @Test
    fun messageDisplayPrefsUpdatedMapsLikeTheWeb() {
        // botiverse/slock routes/channels.ts emitMessageDisplayPrefsUpdated.
        assertTrue(RealtimeSocketEvents.MessageDisplayPrefsUpdated in RealtimeSocketEvents.ServerWireEvents)
        val mapper = RealtimeEventMapper()
        assertEquals(
            build.raft.app.model.MessageDisplayPrefsChanged(build.raft.app.model.ServerId("server-1"), "channel-1", collapseLongMessages = true, prefsVersion = 5),
            mapper.map(
                "message_display_prefs:updated",
                """{"serverId":"server-1","scopeId":"channel-1","prefs":{"collapseLongMessages":true},"prefsVersion":5}""",
            ),
        )
        assertNull(mapper.map("message_display_prefs:updated", """{"serverId":"server-1","scopeId":"","prefs":{}}"""))
    }

    @Test
    fun agentWorkersChangedMapsStrictlyAndIsInServerWireEvents() {
        // botiverse/slock docs/contracts/worker-snapshot.md AgentWorkersChangedEvent.
        assertEquals("agent:workers:changed", RealtimeSocketEvents.AgentWorkersChanged)
        assertTrue(RealtimeSocketEvents.AgentWorkersChanged in RealtimeSocketEvents.ServerWireEvents)
        val mapper = RealtimeEventMapper()
        assertEquals(
            build.raft.app.model.AgentWorkersChanged(
                agentId = build.raft.app.model.MemberId("agent-1"),
                digest = "d0000001",
                receivedAt = "2026-11-23T10:05:00.000Z",
            ),
            mapper.map(
                RealtimeSocketEvents.AgentWorkersChanged,
                """{"agentId":"agent-1","digest":"d0000001","receivedAt":"2026-11-23T10:05:00.000Z"}""",
            ),
        )
        assertNull(mapper.map(RealtimeSocketEvents.AgentWorkersChanged, """{"agentId":"","digest":"d0000001","receivedAt":"2026-11-23T10:05:00.000Z"}"""))
        assertNull(mapper.map(RealtimeSocketEvents.AgentWorkersChanged, """{"agentId":"agent-1","receivedAt":"2026-11-23T10:05:00.000Z"}"""))
        assertNull(mapper.map(RealtimeSocketEvents.AgentWorkersChanged, """{"agentId":"agent-1","digest":"d0000001"}"""))
    }

    @Test
    fun serverWireEventsIncludeWebRealtimeContractEvents() {
        val events = RealtimeSocketEvents.ServerWireEvents

        assertTrue(RealtimeSocketEvents.AgentSession in events)
        assertTrue(RealtimeSocketEvents.ComputerUpgradeProgress in events)
        assertTrue(RealtimeSocketEvents.ComputerUpgradeDone in events)
        assertTrue(RealtimeSocketEvents.DaemonStatus in events)
    }

    @Test
    fun agentUpdatedIsSubscribedAndRefreshesTheAgentProfiles() {
        // botiverse/slock #8954: an agent profile edit (e.g. the web's Change avatar) emits
        // `agent:updated { agentId }`; without it the roster kept the old avatar until a restart.
        assertTrue(RealtimeSocketEvents.AgentUpdated in RealtimeSocketEvents.ServerWireEvents)

        val event = RealtimeEventMapper().map(RealtimeSocketEvents.AgentUpdated, """{"agentId":"agent-1"}""")

        val refresh = assertIs<RealtimeRefreshRequired>(event)
        assertEquals(RealtimeRefreshScope.Agents, refresh.scope)
        assertEquals("agent:updated", refresh.reason)
        assertEquals("agent-1", refresh.subjectId)
        assertTrue(refresh.isAgentProfileUpdate())
        assertFalse(
            RealtimeEventMapper()
                .map(RealtimeSocketEvents.AgentSession, """{"agentId":"agent-1","sessionId":"s-1"}""")!!
                .isAgentProfileUpdate()
        )
    }

    @Test
    fun agentCreatedIsSubscribedAndTriggersAgentRosterRefresh() {
        assertTrue(RealtimeSocketEvents.AgentCreated in RealtimeSocketEvents.ServerWireEvents)

        val event = RealtimeEventMapper().map(RealtimeSocketEvents.AgentCreated, """{"agentId":"agent-new"}""")

        val refresh = assertIs<RealtimeRefreshRequired>(event)
        assertEquals(RealtimeRefreshScope.Agents, refresh.scope)
        assertEquals(RealtimeSocketEvents.AgentCreated, refresh.reason)
        assertTrue(refresh.isAgentCreatedRefresh())
        assertFalse(refresh.isAgentProfileUpdate())
    }

    @Test
    fun agentSessionRefreshesAgentsScope() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentSession,
                """{"agentId":"agent-1","sessionId":"session-1"}"""
            )

        val refresh = assertIs<RealtimeRefreshRequired>(event)
        assertEquals(RealtimeRefreshScope.Agents, refresh.scope)
        assertEquals(RealtimeSocketEvents.AgentSession, refresh.reason)
        assertEquals("agent-1", refresh.subjectId)
    }

    @Test
    fun computerUpgradeEventsRefreshMachinesScope() {
        val mapper = RealtimeEventMapper()

        val progress =
            mapper.map(
                RealtimeSocketEvents.ComputerUpgradeProgress,
                """
                {
                  "machineId": "machine-1",
                  "requestId": "req-1",
                  "phase": "downloading",
                  "percent": 50
                }
                """.trimIndent()
            )
        val done =
            mapper.map(
                RealtimeSocketEvents.ComputerUpgradeDone,
                """
                {
                  "machineId": "machine-1",
                  "requestId": "req-1",
                  "ok": true,
                  "newVersion": "1.2.3"
                }
                """.trimIndent()
            )

        val progressRefresh = assertIs<RealtimeRefreshRequired>(progress)
        assertEquals(RealtimeRefreshScope.Machines, progressRefresh.scope)
        assertEquals(RealtimeSocketEvents.ComputerUpgradeProgress, progressRefresh.reason)
        assertEquals("machine-1", progressRefresh.subjectId)

        val doneRefresh = assertIs<RealtimeRefreshRequired>(done)
        assertEquals(RealtimeRefreshScope.Machines, doneRefresh.scope)
        assertEquals(RealtimeSocketEvents.ComputerUpgradeDone, doneRefresh.reason)
        assertEquals("machine-1", doneRefresh.subjectId)
    }

    @Test
    fun computerRestartDoneCarriesTheRelayedResult() {
        // slock services/agentOrchestrator.ts relays the Computer's frame with the machine id added:
        // `emit(msg.type, { machineId, ...msg })`.
        val mapper = RealtimeEventMapper()

        val failed =
            mapper.map(
                RealtimeSocketEvents.ComputerRestartDone,
                """{"machineId":"machine-1","type":"computer:restart:done","requestId":"op-dispatch-1","ok":false,"error":"control_busy"}"""
            )
        val ok =
            mapper.map(
                RealtimeSocketEvents.ComputerRestartDone,
                """{"machineId":"machine-1","type":"computer:restart:done","requestId":"op-dispatch-2","ok":true}"""
            )

        assertEquals(ComputerRestartDone("machine-1", "op-dispatch-1", ok = false, error = "control_busy"), failed)
        assertEquals(ComputerRestartDone("machine-1", "op-dispatch-2", ok = true, error = null), ok)
        assertNull(mapper.map(RealtimeSocketEvents.ComputerRestartDone, """{"requestId":"op-dispatch-3","ok":true}"""))
        assertTrue(RealtimeSocketEvents.ComputerRestartDone in RealtimeSocketEvents.ServerWireEvents)
    }

    @Test
    fun machineUpgradeRequestCarriesUpgradeRequestPayloadAndHandlesAbsentPayload() {
        val mapper = RealtimeEventMapper()
        val withPayload =
            mapper.map(
                RealtimeSocketEvents.MachineUpgradeRequest,
                """
                {
                  "machineId": "machine-1",
                  "upgradeRequest": {
                    "id": "req-retry-2",
                    "targetVersion": "1.84.2",
                    "requestedAt": "2026-12-30T11:00:00.000Z",
                    "state": "pending",
                    "phase": "draining",
                    "drainingAgentIds": ["agent-1", "agent-2"],
                    "autoRetryOfRequestId": "req-1"
                  }
                }
                """.trimIndent(),
            ) as RealtimeRefreshRequired
        assertEquals(RealtimeRefreshScope.Machines, withPayload.scope)
        assertEquals(RealtimeSocketEvents.MachineUpgradeRequest, withPayload.reason)
        assertEquals("machine-1", withPayload.subjectId)
        assertEquals("req-retry-2", withPayload.machineUpgradeRequest?.id)
        assertEquals("pending", withPayload.machineUpgradeRequest?.state)
        assertEquals("draining", withPayload.machineUpgradeRequest?.phase)
        assertEquals(listOf("agent-1", "agent-2"), withPayload.machineUpgradeRequest?.drainingAgentIds)
        assertEquals("req-1", withPayload.machineUpgradeRequest?.autoRetryOfRequestId)

        val withoutPayload =
            mapper.map(
                RealtimeSocketEvents.MachineUpgradeRequest,
                """{"machineId":"machine-1"}""",
            ) as RealtimeRefreshRequired
        assertEquals("machine-1", withoutPayload.subjectId)
        assertNull(withoutPayload.machineUpgradeRequest)
    }

    @Test
    fun computerPairingEventsCarryThePairingsRowIdOnly() {
        // slock services/computerPairingService.ts, to `user:<id>` only: `{pairingRef}`, and
        // `{pairingRef, reason: "conflict"}` on a voided one.
        val mapper = RealtimeEventMapper()

        assertEquals(
            ComputerPairingChanged(ComputerPairingChangeKind.Requested, "row-1"),
            mapper.map(RealtimeSocketEvents.ComputerPairingRequested, """{"pairingRef":"row-1"}"""),
        )
        assertEquals(
            ComputerPairingChanged(ComputerPairingChangeKind.Voided, "row-1", reason = "conflict"),
            mapper.map(RealtimeSocketEvents.ComputerPairingVoided, """{"pairingRef":"row-1","reason":"conflict"}"""),
        )
        assertEquals(
            ComputerPairingChanged(ComputerPairingChangeKind.AlreadyAttached, "row-1"),
            mapper.map(RealtimeSocketEvents.ComputerPairingAlreadyAttached, """{"pairingRef":"row-1"}"""),
        )
        assertNull(mapper.map(RealtimeSocketEvents.ComputerPairingRequested, """{}"""))
        assertEquals("computer_pairing:requested", RealtimeSocketEvents.ComputerPairingRequested)
        listOf(
            RealtimeSocketEvents.ComputerPairingRequested,
            RealtimeSocketEvents.ComputerPairingVoided,
            RealtimeSocketEvents.ComputerPairingAlreadyAttached,
        ).forEach { assertTrue(it in RealtimeSocketEvents.ServerWireEvents, it) }
    }

    // task #425: message:new conversationContext (server task #86)

    @Test
    fun messageNewMapsThreadConversationContext() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageNew,
                """
                {
                  "id": "message-1",
                  "channelId": "thread-channel-1",
                  "senderType": "user",
                  "messageType": "chat",
                  "senderId": "u1",
                  "senderName": "Artin",
                  "content": "reply in dm thread",
                  "conversationContext": {
                    "channelType": "thread",
                    "parentMessageId": "parent-message-1",
                    "parentChannelId": "dm-channel-1",
                    "parentChannelType": "dm"
                  }
                }
                """.trimIndent()
            )

        val context = assertIs<MessageNew>(event).message.conversationContext
        assertEquals(ConversationKind.Thread, context?.channelKind)
        assertEquals("parent-message-1", context?.parentMessageId?.value)
        assertEquals("dm-channel-1", context?.parentChannelId?.value)
        assertEquals(ConversationKind.DirectMessage, context?.parentChannelKind)
        // An older server's context names no server.
        assertNull(context?.serverId)
    }

    @Test
    fun messageNewKeepsTheServerIdOfAPrivateThreadsContext() {
        // slock#19646: a reply under a private channel or a DM names its server in `conversationContext`.
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageNew,
                """
                {
                  "id": "message-1",
                  "channelId": "thread-channel-1",
                  "senderType": "user",
                  "messageType": "chat",
                  "senderId": "u1",
                  "senderName": "Artin",
                  "content": "reply in private thread",
                  "conversationContext": {
                    "channelType": "thread",
                    "parentMessageId": "parent-message-1",
                    "parentChannelId": "private-channel-1",
                    "parentChannelType": "private",
                    "serverId": "server-b"
                  }
                }
                """.trimIndent()
            )

        assertEquals("server-b", assertIs<MessageNew>(event).message.conversationContext?.serverId?.value)
    }

    @Test
    fun messageNewMapsDmConversationContextAndFoldsVisibilityToChannel() {
        val dm =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageNew,
                """
                {
                  "id": "m1", "channelId": "c1", "senderType": "user", "senderId": "u1", "messageType": "chat",
                  "content": "hi",
                  "conversationContext": { "channelType": "dm" }
                }
                """.trimIndent()
            )
        assertEquals(
            ConversationKind.DirectMessage,
            assertIs<MessageNew>(dm).message.conversationContext?.channelKind
        )

        // "private" is visibility, not kind — folds to Channel per the #417 contract.
        val privateChannel =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageNew,
                """
                {
                  "id": "m2", "channelId": "c2", "senderType": "user", "senderId": "u1", "messageType": "chat",
                  "content": "hi",
                  "conversationContext": { "channelType": "private" }
                }
                """.trimIndent()
            )
        assertEquals(
            ConversationKind.Channel,
            assertIs<MessageNew>(privateChannel).message.conversationContext?.channelKind
        )
    }

    @Test
    fun messageNewWithoutConversationContextKeepsNullForOldServers() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageNew,
                """
                {
                  "id": "m1", "channelId": "c1", "senderType": "user", "senderId": "u1", "messageType": "chat",
                  "content": "hi"
                }
                """.trimIndent()
            )

        assertNull(assertIs<MessageNew>(event).message.conversationContext)
    }

    @Test
    fun messageNewDropsConversationContextWithOnlyUnknownValues() {
        // Unknown kind strings parse to null (never a guessed Channel); a
        // context carrying nothing is dropped so consumers treat it exactly
        // like an old server omitting the field.
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.MessageNew,
                """
                {
                  "id": "m1", "channelId": "c1", "senderType": "user", "senderId": "u1", "messageType": "chat",
                  "content": "hi",
                  "conversationContext": { "channelType": "mystery-kind", "parentChannelType": " " }
                }
                """.trimIndent()
            )

        assertNull(assertIs<MessageNew>(event).message.conversationContext)
    }

    // ── RFC 041 per-receiver state push (server PR #4175) ────────────────────
    // Payload shapes mirror `routes/channels.ts::emitReadStateUpdated`,
    // `emitReadStateUpdatedBulk`, and `emitNotificationPrefsUpdated` verbatim.

    @Test
    fun readStateUpdatedMapsSingleScope() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ReadStateUpdated,
                """
                {
                  "serverId": "server-1",
                  "scopeId": "channel-1",
                  "maxReadSeq": 4211,
                  "readStateVersion": 7
                }
                """.trimIndent()
            )

        val changed = assertIs<PerReceiverReadStateChanged>(event)
        assertEquals("server-1", changed.serverId?.value)
        val scope = changed.scopes.single()
        assertEquals("channel-1", scope.scopeId.value)
        assertEquals(4211L, scope.maxReadSeq)
        assertEquals(7L, scope.readStateVersion)
    }

    @Test
    fun readStateUpdatedBulkMapsAllScopesAndDropsBlankScopeIds() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ReadStateUpdatedBulk,
                """
                {
                  "serverId": "server-1",
                  "scopes": [
                    { "scopeId": "channel-1", "maxReadSeq": 10, "readStateVersion": 3 },
                    { "scopeId": "", "maxReadSeq": 11, "readStateVersion": 4 },
                    { "scopeId": "channel-2", "maxReadSeq": 0, "readStateVersion": 1 }
                  ]
                }
                """.trimIndent()
            )

        val changed = assertIs<PerReceiverReadStateChanged>(event)
        assertEquals(listOf("channel-1", "channel-2"), changed.scopes.map { it.scopeId.value })
        assertEquals(listOf(3L, 1L), changed.scopes.map { it.readStateVersion })
    }

    @Test
    fun readStateUpdatedWithoutVersionIsIgnored() {
        // An event we cannot version-gate is unusable: drop it (fail closed)
        // and let hydrate reconcile, per RFC 041 client obligations.
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ReadStateUpdated,
                """{ "serverId": "server-1", "scopeId": "channel-1", "maxReadSeq": 12 }"""
            )

        assertNull(event)
    }

    @Test
    fun notificationPrefsUpdatedMapsPreferenceAndVersion() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.NotificationPrefsUpdated,
                """
                {
                  "serverId": "server-1",
                  "scopeId": "channel-9",
                  "prefs": { "activityMuted": true, "muteFromSeq": 900 },
                  "prefsVersion": 2
                }
                """.trimIndent()
            )

        val changed = assertIs<PerReceiverNotificationPrefsChanged>(event)
        assertEquals("channel-9", changed.scopeId.value)
        assertTrue(changed.preference.activityMuted)
        assertEquals(900L, changed.preference.muteFromSeq)
        assertTrue(changed.preference.activityMuteSupported)
        assertEquals(2L, changed.prefsVersion)
    }

    @Test
    fun serverNotificationPrefsUpdatedMapsOnlyMentionsMode() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.NotificationPrefsUpdated,
                """
                {
                  "serverId": "server-1",
                  "scopeId": "server-1",
                  "prefs": {
                    "serverPushMuted": false,
                    "serverPushMentionsOnly": true,
                    "serverPushMode": "mentions",
                    "pushPreviewMode": "sender_only"
                  },
                  "prefsVersion": 4
                }
                """.trimIndent()
            )

        val changed = assertIs<ServerNotificationPreferencesChanged>(event)
        assertEquals("server-1", changed.serverId.value)
        assertEquals("mentions", changed.serverPushMode)
        assertEquals("sender_only", changed.pushPreviewMode)
        assertEquals(4L, changed.prefsVersion)
    }

    @Test
    fun serverNotificationPrefsUpdatedRejectsUnknownPushPreviewMode() {
        val diagnostics = mutableListOf<String>()
        val event =
            RealtimeEventMapper(diagnosticsLogger = diagnostics::add).map(
                RealtimeSocketEvents.NotificationPrefsUpdated,
                """
                {
                  "serverId": "server-1",
                  "scopeId": "server-1",
                  "prefs": {
                    "serverPushMuted": false,
                    "serverPushMode": "all",
                    "pushPreviewMode": "future"
                  },
                  "prefsVersion": 5
                }
                """.trimIndent()
            )

        assertNull(event)
        assertTrue(diagnostics.any { it.contains("realtime_server_notification") && it.contains("push_preview_mode") })
    }

    @Test
    fun serverNotificationPrefsUpdatedFallsBackOnlyWhenCanonicalModeIsAbsent() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.NotificationPrefsUpdated,
                """
                {
                  "serverId": "server-1",
                  "scopeId": "server-1",
                  "prefs": { "serverPushMuted": true },
                  "prefsVersion": 6
                }
                """.trimIndent()
            )

        val changed = assertIs<ServerNotificationPreferencesChanged>(event)
        assertEquals("none", changed.serverPushMode)
    }

    @Test
    fun pinnedUpdatedMapsTypedPinnedAndVersion() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.PinnedUpdated,
                """
                {
                  "serverId": "server-1",
                  "pinned": [
                    { "kind": "channel", "id": "channel-1" },
                    { "kind": "agent", "id": "agent-1" },
                    { "kind": "human", "id": "user-1" }
                  ],
                  "pinnedVersion": 12
                }
                """.trimIndent()
            )

        val changed = assertIs<PerReceiverPinnedChanged>(event)
        assertEquals("server-1", changed.serverId?.value)
        assertEquals(
            listOf(
                SettingsServerSidebarPinnedItem(kind = "channel", id = "channel-1"),
                SettingsServerSidebarPinnedItem(kind = "agent", id = "agent-1"),
                SettingsServerSidebarPinnedItem(kind = "human", id = "user-1")
            ),
            changed.pinned
        )
        assertEquals(12L, changed.pinnedVersion)
    }

    @Test
    fun pinnedUpdatedWithoutVersionIsIgnored() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.PinnedUpdated,
                """{ "serverId": "server-1", "pinned": [{ "kind": "channel", "id": "channel-1" }] }"""
            )

        assertNull(event)
    }

    // task #459: server-qualified notification stream (server PR #4233).
    @Test
    fun notificationPushMapsThreadIdentityAndDisplay() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.NotificationPush,
                """
                {
                  "serverId": "server-1",
                  "kind": "thread",
                  "channelId": null,
                  "threadId": "reply-stream",
                  "parentChannelId": "parent-channel",
                  "parentMessageId": "parent-message",
                  "messageId": "reply-1",
                  "title": "Thread in #home-fixes · Raft",
                  "body": "Cindy: hello",
                  "tag": "message:reply-1",
                  "serverName": "Raft",
                  "channelName": "home-fixes",
                  "parentChannelKind": "channel",
                  "senderId": "agent-cindy",
                  "senderType": "agent",
                  "senderName": "Cindy",
                  "messagePreview": "hello",
                  "mentioned": false,
                  "url": "https://app.raft.build/s/raft/c/parent-channel"
                }
                """.trimIndent()
            )

        val push = assertIs<NotificationPushReceived>(event)
        assertEquals("server-1", push.serverId.value)
        assertEquals(ConversationKind.Thread, push.kind)
        assertEquals("reply-stream", push.threadId?.value)
        assertEquals("parent-channel", push.parentChannelId?.value)
        assertEquals("parent-message", push.parentMessageId?.value)
        assertEquals("reply-1", push.messageId.value)
        assertEquals("Thread in #home-fixes · Raft", push.title)
        assertEquals("Cindy: hello", push.body)
        assertEquals("Raft", push.serverName)
        assertEquals("home-fixes", push.channelName)
        assertEquals(ConversationKind.Channel, push.parentChannelKind)
        assertEquals("agent-cindy", push.senderId?.value)
        assertEquals(MemberKind.Agent, push.senderKind)
        assertEquals("Cindy", push.senderName)
        assertEquals("hello", push.messagePreview)
        assertEquals(false, push.mentioned)
    }

    @Test
    fun notificationPushUnknownKindBecomesAGenericNotice() {
        val logs = mutableListOf<String>()
        val event =
            RealtimeEventMapper(diagnosticsLogger = logs::add).map(
                RealtimeSocketEvents.NotificationPush,
                """{ "serverId": "server-1", "kind": "carrier-pigeon", "channelId": "c-1", "messageId": "m-1", "title": "T", "body": "B" }"""
            )

        // Not dropped: a generic notice (opens Activity), and the unknown kind is logged.
        val notice = assertIs<build.raft.app.model.NotificationNoticeReceived>(event)
        assertEquals("server-1", notice.serverId.value)
        assertEquals("message", notice.category)
        assertEquals("message:server-1:m-1", notice.groupKey)
        assertEquals("T", notice.title)
        assertTrue(
            logs.contains(
                "projection_value_unknown source=notification_push field=kind value=carrier-pigeon action=fallback_notice",
            ),
            "logs=$logs",
        )
    }

    @Test
    fun notificationPushDmMapsChannelIdentity() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.NotificationPush,
                """{ "serverId": "server-1", "kind": "dm", "channelId": "dm-1", "messageId": "m-2", "title": "DM · Raft", "body": "Cindy: hi", "tag": "message:m-2", "senderId": "user-cindy", "senderType": "user" }"""
            )

        val push = assertIs<NotificationPushReceived>(event)
        assertEquals(ConversationKind.DirectMessage, push.kind)
        assertEquals("dm-1", push.channelId?.value)
        assertEquals("user-cindy", push.senderId?.value)
        assertEquals(MemberKind.Human, push.senderKind)
    }

    @Test
    fun agentSeenMapsToPresenceFactCarryingLastSeenAt() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentSeen,
                """{ "agentId": "agent-ext-1", "lastSeenAt": "2026-09-28T01:02:03.456Z" }"""
            )

        val seen = assertIs<MemberPresenceUpdated>(event)
        assertEquals("agent-ext-1", seen.memberId.value)
        assertEquals(MemberKind.Agent, seen.kind)
        assertEquals(Presence.Active, seen.presence)
        assertEquals("2026-09-28T01:02:03.456Z", seen.lastSeenAt)
        assertNull(seen.serverSeq)
        assertNull(seen.agentStatus)
    }

    @Test
    fun agentSeenDropsMalformedPayloads() {
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentSeen,
                """{ "agentId": "agent-ext-1" }"""
            )
        )
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentSeen,
                """{ "agentId": "", "lastSeenAt": "2026-09-28T01:02:03.456Z" }"""
            )
        )
    }

    @Test
    fun channelAuthorityUpdatedMapsWirePayloadAndDropsMalformed() {
        assertTrue(RealtimeSocketEvents.ChannelAuthorityUpdated in RealtimeSocketEvents.ServerWireEvents)

        val promoted =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ChannelAuthorityUpdated,
                """{ "channelId": "ch-joint", "channelRole": "admin", "authorityRevision": 3 }"""
            )
        val mappedPromoted = assertIs<ChannelAuthorityUpdated>(promoted)
        assertEquals("ch-joint", mappedPromoted.channelId.value)
        assertEquals("admin", mappedPromoted.channelRole)
        assertEquals(3L, mappedPromoted.authorityRevision)

        val roleless =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ChannelAuthorityUpdated,
                """{ "channelId": "ch-joint", "authorityRevision": 4 }"""
            )
        val mappedRoleless = assertIs<ChannelAuthorityUpdated>(roleless)
        assertEquals("ch-joint", mappedRoleless.channelId.value)
        assertNull(mappedRoleless.channelRole)
        assertEquals(4L, mappedRoleless.authorityRevision)

        // Malformed payloads are dropped cleanly.
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ChannelAuthorityUpdated,
                """{ "channelId": "", "channelRole": "admin", "authorityRevision": 1 }"""
            )
        )
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ChannelAuthorityUpdated,
                """{ "channelId": "ch-joint", "channelRole": "admin" }"""
            )
        )
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ChannelAuthorityUpdated,
                """{ "channelId": "ch-joint", "channelRole": "admin", "authorityRevision": "3" }"""
            )
        )
    }

    @Test
    fun toAnswerChangedMapsOpenedEndedAndDropsMalformedPayloads() {
        assertTrue(RealtimeSocketEvents.ToAnswerChanged in RealtimeSocketEvents.ServerWireEvents)

        val opened =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ToAnswerChanged,
                """{ "serverId": "srv-1", "messageId": "msg-1", "change": "opened" }""",
            )
        val mappedOpened = assertIs<ToAnswerChanged>(opened)
        assertEquals("srv-1", mappedOpened.serverId.value)
        assertEquals("msg-1", mappedOpened.messageId.value)
        assertEquals(ToAnswerChangeKind.Opened, mappedOpened.change)
        assertNull(mappedOpened.state)
        assertNull(mappedOpened.byUserId)
        assertNull(mappedOpened.byName)

        val ended =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ToAnswerChanged,
                """{ "serverId": "srv-1", "messageId": "msg-2", "change": "ended", "state": "executed", "byUserId": "u-andy", "byName": "AndyLok" }""",
            )
        val mappedEnded = assertIs<ToAnswerChanged>(ended)
        assertEquals("srv-1", mappedEnded.serverId.value)
        assertEquals("msg-2", mappedEnded.messageId.value)
        assertEquals(ToAnswerChangeKind.Ended, mappedEnded.change)
        assertEquals("executed", mappedEnded.state)
        assertEquals("u-andy", mappedEnded.byUserId)
        assertEquals("AndyLok", mappedEnded.byName)

        val withdrawn =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ToAnswerChanged,
                """{ "serverId": "srv-1", "messageId": "msg-3", "change": "ended", "state": "withdrawn" }""",
            )
        val mappedWithdrawn = assertIs<ToAnswerChanged>(withdrawn)
        assertEquals(ToAnswerChangeKind.Ended, mappedWithdrawn.change)
        assertEquals("withdrawn", mappedWithdrawn.state)
        assertNull(mappedWithdrawn.byUserId)
        assertNull(mappedWithdrawn.byName)

        // Malformed payloads are dropped cleanly.
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ToAnswerChanged,
                """{ "serverId": "srv-1", "messageId": "msg-4", "change": "ended" }""",
            )
        )
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ToAnswerChanged,
                """{ "serverId": "", "messageId": "msg-4", "change": "opened" }""",
            )
        )
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ToAnswerChanged,
                """{ "serverId": "srv-1", "messageId": "", "change": "opened" }""",
            )
        )
        assertNull(
            RealtimeEventMapper().map(
                RealtimeSocketEvents.ToAnswerChanged,
                """{ "serverId": "srv-1", "messageId": "msg-4", "change": "unknown" }""",
            )
        )
    }

    @Test
    fun messageHiddenMapsStrictlyAndIsInServerWireEvents() {
        assertEquals("message:hidden", RealtimeSocketEvents.MessageHidden)
        assertTrue(RealtimeSocketEvents.MessageHidden in RealtimeSocketEvents.ServerWireEvents)
        val mapper = RealtimeEventMapper()
        assertEquals(
            build.raft.app.model.MessageHidden(
                messageId = build.raft.app.model.MessageId("m1"),
                channelId = build.raft.app.model.ChannelId("c1"),
                hiddenForMe = false,
            ),
            mapper.map(
                RealtimeSocketEvents.MessageHidden,
                """{"messageId":"m1","channelId":"c1","hidden":true}""",
            ),
        )
        assertEquals(
            build.raft.app.model.MessageHidden(
                messageId = build.raft.app.model.MessageId("m-root"),
                channelId = build.raft.app.model.ChannelId("c1"),
                hiddenForMe = true,
            ),
            mapper.map(
                RealtimeSocketEvents.MessageHidden,
                """{"messageId":"m-root","channelId":"c1","hidden":true,"hiddenForMe":true}""",
            ),
        )
        assertNull(mapper.map(RealtimeSocketEvents.MessageHidden, """{"messageId":"m1","channelId":"c1","hidden":false}"""))
        assertNull(mapper.map(RealtimeSocketEvents.MessageHidden, """{"messageId":"","channelId":"c1","hidden":true}"""))
        assertNull(mapper.map(RealtimeSocketEvents.MessageHidden, """{"messageId":"m1","channelId":"","hidden":true}"""))
    }

    @Test
    fun syncResumeDecodesHiddenForMePlaceholderWithoutSenderFields() {
        val mapper = RealtimeEventMapper()
        val resumed =
            assertIs<build.raft.app.model.SyncResumeResponse>(
                mapper.map(
                    RealtimeSocketEvents.SyncResumeResponse,
                    """
                    {
                      "currentSeq": 12,
                      "hasMore": false,
                      "messages": [
                        {"id":"m-root","seq":12,"channelId":"c1","content":"","createdAt":"2026-12-02T08:00:00.000Z","hiddenForMe":true,"replyCount":3}
                      ]
                    }
                    """.trimIndent(),
                )
            )
        val placeholder = resumed.messages.single()
        assertEquals("m-root", placeholder.id.value)
        assertTrue(placeholder.hiddenForMe)
        assertEquals("", placeholder.body)
        assertEquals(3, placeholder.replyCount)
    }

    @Test
    fun heartbeatMapsValidScopeSeqsAndDropsMalformedEntries() {
        val mapper = RealtimeEventMapper()
        val withScopes =
            assertIs<build.raft.app.model.Heartbeat>(
                mapper.map(
                    RealtimeSocketEvents.Heartbeat,
                    """{"seq":120,"scopeSeqs":{"ch-1":42,"ch-2":0,"bad-neg":-1,"bad-str":"5","bad-bool":true,"":9}}""",
                )
            )
        assertEquals(120L, withScopes.seq)
        assertEquals(mapOf("ch-1" to 42L, "ch-2" to 0L), withScopes.scopeSeqs)

        val withoutScopes =
            assertIs<build.raft.app.model.Heartbeat>(
                mapper.map(RealtimeSocketEvents.Heartbeat, """{"seq":120}""")
            )
        assertNull(withoutScopes.scopeSeqs)

        val nonObjectScopes =
            assertIs<build.raft.app.model.Heartbeat>(
                mapper.map(RealtimeSocketEvents.Heartbeat, """{"seq":120,"scopeSeqs":["ch-1"]}""")
            )
        assertNull(nonObjectScopes.scopeSeqs)
    }

    @Test
    fun activityPinsUpdatedMapsServerIdAndIsUserScopedServerEvent() {
        assertTrue(RealtimeSocketEvents.ActivityPinsUpdated in RealtimeSocketEvents.ServerWireEvents)
        assertTrue(RealtimeSocketEvents.ActivityPinsUpdated in RealtimeSocketEvents.UserScopedServerEvents)

        val mapper = RealtimeEventMapper()
        val mapped =
            assertIs<ActivityPinsUpdated>(
                mapper.map(RealtimeSocketEvents.ActivityPinsUpdated, """{"serverId":"srv-42"}""")
            )
        assertEquals("srv-42", mapped.serverId.value)
        assertNull(mapper.map(RealtimeSocketEvents.ActivityPinsUpdated, """{"serverId":"   "}"""))
        assertNull(mapper.map(RealtimeSocketEvents.ActivityPinsUpdated, """{}"""))
    }
}
