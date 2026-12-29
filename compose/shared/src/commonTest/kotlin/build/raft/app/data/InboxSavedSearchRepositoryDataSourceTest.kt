package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.resolveInboxAnchorMessageId
import build.raft.app.settings.sharedHomeSavedPermalink
import build.raft.app.thread.toConversationOpenSourceMessageIdentity
import build.raft.app.toTaskConversationOpenRequestOrNull
import build.raft.app.toConversationOpenSourceMessageIdentity
import build.raft.app.model.ChannelId
import build.raft.app.model.TaskStatus
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InboxSavedSearchRepositoryDataSourceTest {

    @Test
    fun inboxRepositoryMapsPagingMetadataAndStableThreadKeys() = runBlocking {
        val network =
            FakeInboxNetworkClient(
                inboxJson = """
                    {
                      "items": [
                        {"kind":"thread","channelId":"thread-1","channelName":"Thread","threadChannelId":"thread-1","parentChannelId":"channel-1","parentChannelName":"android-dev","unreadCount":4,"replyCount":7,"taskStatus":"in_review"}
                      ],
                      "hasMore": true,
                      "totalCount": 12,
                      "totalUnreadCount": 4
                    }
                """.trimIndent()
            )
        val repository = RealInboxRepository(sampleStore(), network)

        val result = repository.loadMore(ServerId("server-1"), InboxFilter.Unread, offset = 30, limit = 30)

        assertTrue(result is DataResult.Content)
        val snapshot = result.data
        assertEquals(true, snapshot.hasMore)
        assertEquals(31, snapshot.nextOffset)
        assertEquals(12, snapshot.totalCount)
        assertEquals(4, snapshot.totalUnreadCount)
        assertEquals("thread:thread-1", snapshot.items.single().key)
        assertEquals(InboxItemKind.Thread, snapshot.items.single().kind)
        assertEquals(
            listOf(InboxCall(filter = "unread", limit = 30, offset = 30)),
            network.inboxCalls
        )
    }

    @Test
    fun inboxRepositoryMapsRealThreadItemShape() = runBlocking {
        val repository =
            RealInboxRepository(
                sampleStore(),
                FakeInboxNetworkClient(
                    inboxJson = """
                        {
                          "items": [
                            {
                              "kind": "thread",
                              "threadChannelId": "thread-1",
                              "parentMessageId": "parent-message-1",
                              "parentChannelId": "channel-1",
                              "parentChannelName": "mardown专修",
                              "parentChannelType": "channel",
                              "parentMessagePreview": "inline code 也有这个问题",
                              "parentMessageSenderType": "user",
                              "parentMessageSenderId": "user-1",
                              "latestActivityPreview": "收到，我会修 inline code",
                              "latestActivitySenderType": "agent",
                              "latestActivitySenderId": "agent-1",
                              "latestActivityMessageId": "reply-message-1",
                              "firstUnreadMessageId": null,
                              "lastActivityAt": "2026-05-10T21:26:00+08:00",
                              "lastReplyAt": "2026-05-10T21:26:00+08:00",
                              "replyCount": 8,
                              "unreadCount": 1,
                              "taskNumber": null,
                              "taskStatus": null
                            }
                          ],
                          "hasMore": true,
                          "totalCount": 30,
                          "totalUnreadCount": 4
                        }
                    """.trimIndent()
                )
            )

        val result = repository.loadInitial(ServerId("server-1"))

        assertTrue(result is DataResult.Content)
        val item = result.data.items.single()
        assertEquals(InboxItemKind.Thread, item.kind)
        assertEquals("thread-1", item.threadChannelId?.value)
        assertEquals("channel-1", item.parentChannelId?.value)
        assertEquals(ConversationKind.Channel, item.parentChannelKind)
        assertEquals("inline code 也有这个问题", item.parentMessagePreview)
        assertEquals("user-1", item.parentMessageSenderId)
        assertEquals(MemberKind.Human, item.parentMessageSenderKind)
        assertEquals("收到，我会修 inline code", item.latestActivityPreview)
        assertEquals("2026-05-10T21:26:00+08:00", item.latestActivityAt)
        assertEquals("agent-1", item.latestActivitySenderId)
        assertEquals(MemberKind.Agent, item.latestActivitySenderKind)
        assertEquals(8, item.replyCount)
    }

    @Test
    fun inboxRepositoryUsesServerIsFollowingToRetainUnfollowedRowsWithoutAttention() = runBlocking {
        val repository =
            RealInboxRepository(
                sampleStore(),
                FakeInboxNetworkClient(
                    inboxJson =
                        """
                        {
                          "items": [
                            {
                              "kind": "thread",
                              "threadChannelId": "thread-unfollowed",
                              "parentMessageId": "parent-1",
                              "parentChannelId": "channel-1",
                              "parentChannelName": "general",
                              "parentChannelType": "channel",
                              "parentMessagePreview": "parent",
                              "latestActivityPreview": "reply",
                              "latestActivityMessageId": "reply-1",
                              "lastActivityAt": "2026-09-01T00:00:00Z",
                              "replyCount": 1,
                              "unreadCount": 7,
                              "hasMention": true,
                              "firstUnreadMessageId": "reply-1",
                              "isFollowing": false
                            }
                          ],
                          "totalCount": 1,
                          "totalUnreadCount": 7
                        }
                        """.trimIndent()
                )
            )

        val result = repository.loadInitial(ServerId("server-1"), InboxFilter.All)

        assertTrue(result is DataResult.Content)
        val snapshot = result.data
        val item = snapshot.items.single()
        assertEquals(false, item.isFollowing)
        assertEquals(0, item.unreadCount)
        assertEquals(false, item.hasMention)
        assertNull(item.firstUnreadMessageId)
        assertEquals(1, snapshot.totalCount)
        // The aggregate is the server's as-is (web parity); a compliant server
        // already zeroes unfollowed rows, the row guard above is only a guard.
        assertEquals(7, snapshot.totalUnreadCount)
    }

    @Test
    fun pinnedFilterAsksForTheAllFilterScopedToPinnedOnEveryPage() = runBlocking {
        // slock #10785 (routes/channels.ts parseInboxScopeParam): Pinned is a scope over All,
        // `filter=all&scope=pinned`, on the first page and on every page after it.
        val network =
            FakeInboxNetworkClient(
                inboxJson =
                    """
                    {
                      "items": [
                        {
                          "kind": "thread",
                          "threadChannelId": "thread-unfollowed",
                          "parentMessageId": "parent-1",
                          "parentChannelId": "channel-pinned",
                          "parentChannelName": "pinned",
                          "parentChannelType": "channel",
                          "replyCount": 1,
                          "unreadCount": 0,
                          "isFollowing": false
                        }
                      ],
                      "hasMore": true,
                      "totalCount": 3,
                      "totalUnreadCount": 0
                    }
                    """.trimIndent()
            )
        val repository = RealInboxRepository(sampleStore(), network)

        val first = repository.loadInitial(ServerId("server-1"), InboxFilter.Pinned)
        repository.loadMore(ServerId("server-1"), InboxFilter.Pinned, offset = 30)
        repository.loadInitial(ServerId("server-1"), InboxFilter.All)
        repository.loadInitial(ServerId("server-1"), InboxFilter.Unread)

        assertEquals(
            listOf(
                InboxCall(filter = "all", limit = 30, offset = 0, scope = "pinned"),
                InboxCall(filter = "all", limit = 30, offset = 30, scope = "pinned"),
                InboxCall(filter = "all", limit = 30, offset = 0),
                InboxCall(filter = "unread", limit = 30, offset = 0),
            ),
            network.inboxCalls
        )
        // Like All, Pinned keeps an unfollowed, not-Done thread under a pinned conversation.
        assertTrue(first is DataResult.Content)
        assertEquals("thread-unfollowed", first.data.items.single().threadChannelId?.value)
        assertEquals(3, first.data.totalCount)
    }

    @Test
    fun tasksFilterAsksForTheAllFilterScopedToTasksOnEveryPage() = runBlocking {
        // slock #16990 (#proj-workspace:#444): Tasks is a scope over All,
        // `filter=all&scope=tasks`, on the first page and every subsequent page.
        val network =
            FakeInboxNetworkClient(
                inboxJson =
                    """
                    {
                      "items": [
                        {
                          "kind": "task",
                          "threadChannelId": "task-conv-1",
                          "parentChannelId": "channel-eng",
                          "parentChannelName": "engineering",
                          "parentChannelType": "channel",
                          "taskId": "task-1",
                          "taskNumber": 444,
                          "taskTitle": "Add Tasks filter",
                          "replyCount": 2,
                          "unreadCount": 1,
                          "isFollowing": true
                        },
                        {
                          "kind": "task",
                          "threadChannelId": "task-conv-unfollowed",
                          "parentChannelId": "channel-eng",
                          "parentChannelName": "engineering",
                          "parentChannelType": "channel",
                          "taskId": "task-2",
                          "taskNumber": 445,
                          "taskTitle": "Unfollowed task",
                          "replyCount": 1,
                          "unreadCount": 0,
                          "isFollowing": false
                        }
                      ],
                      "hasMore": true,
                      "totalCount": 5,
                      "totalUnreadCount": 1
                    }
                    """.trimIndent()
            )
        val repository = RealInboxRepository(sampleStore(), network)

        val first = repository.loadInitial(ServerId("server-1"), InboxFilter.Tasks)
        repository.loadMore(ServerId("server-1"), InboxFilter.Tasks, offset = 30)

        assertEquals(
            listOf(
                InboxCall(filter = "all", limit = 30, offset = 0, scope = "tasks"),
                InboxCall(filter = "all", limit = 30, offset = 30, scope = "tasks"),
            ),
            network.inboxCalls
        )
        assertTrue(first is DataResult.Content)
        assertEquals(
            listOf("thread:task-conv-1", "thread:task-conv-unfollowed"),
            first.data.items.map(InboxItem::key)
        )
        assertTrue(first.data.items.all { it.isTaskConversation })
        assertEquals(5, first.data.totalCount)
        assertEquals(1, first.data.totalUnreadCount)
    }

    @Test
    fun tasksFilterDefensivelyDropsNonTaskRowsFromOlderServers() = runBlocking {
        // Pre-#16990 servers ignore unknown `scope=tasks` and answer with unscoped All rows.
        // Client-side projection keeps only task conversations and strips object counts.
        val network =
            FakeInboxNetworkClient(
                inboxJson =
                    """
                    {
                      "items": [
                        {
                          "kind": "channel",
                          "channelId": "channel-1",
                          "channelName": "general",
                          "unreadCount": 3
                        },
                        {
                          "kind": "dm",
                          "channelId": "dm-1",
                          "channelName": "remy",
                          "unreadCount": 2
                        },
                        {
                          "kind": "thread",
                          "threadChannelId": "thread-1",
                          "parentMessageId": "parent-1",
                          "parentChannelId": "channel-1",
                          "parentChannelName": "general",
                          "parentChannelType": "channel",
                          "replyCount": 1,
                          "unreadCount": 1,
                          "isFollowing": true
                        },
                        {
                          "kind": "task",
                          "threadChannelId": "task-conv-1",
                          "parentChannelId": "channel-1",
                          "parentChannelName": "general",
                          "parentChannelType": "channel",
                          "taskId": "task-1",
                          "taskNumber": 7,
                          "taskTitle": "Ship scope=tasks",
                          "replyCount": 3,
                          "unreadCount": 4,
                          "isFollowing": true
                        },
                        {
                          "kind": "object",
                          "objectKind": "artifact",
                          "objectId": "00000000-0000-0000-0000-000000000001",
                          "home": {"kind": "channel", "channelId": "channel-1", "label": "general"},
                          "latestEvent": {"eventKind": "comment", "reason": "following", "actor": {"type": "user", "id": "user-1", "name": "Remy"}, "at": "2026-11-26T00:00:00Z"},
                          "unreadCount": 1,
                          "hasMention": false,
                          "isFollowing": true,
                          "lastActivityAt": "2026-11-26T00:00:00Z",
                          "doneFrontierSeq": "1"
                        }
                      ],
                      "hasMore": false,
                      "totalCount": 4,
                      "totalUnreadCount": 10,
                      "objectCount": 1,
                      "objectUnreadCount": 1,
                      "objectMentionUnreadCount": 0
                    }
                    """.trimIndent()
            )
        val repository = RealInboxRepository(sampleStore(), network)

        val result = repository.loadInitial(ServerId("server-1"), InboxFilter.Tasks)

        assertTrue(result is DataResult.Content)
        assertEquals(listOf("thread:task-conv-1"), result.data.items.map(InboxItem::key))
        assertEquals(1, result.data.totalCount)
        assertEquals(4, result.data.totalUnreadCount)
        assertNull(result.data.objectCounts)
    }

    @Test
    fun attentionFiltersNeverExposeAnUnfollowedThreadRow() = runBlocking {
        val repository =
            RealInboxRepository(
                sampleStore(),
                FakeInboxNetworkClient(
                    inboxJson =
                        """
                        {
                          "items": [
                            {
                              "kind": "thread",
                              "threadChannelId": "thread-unfollowed",
                              "parentMessageId": "parent-1",
                              "parentChannelId": "channel-1",
                              "parentChannelName": "general",
                              "parentChannelType": "channel",
                              "replyCount": 1,
                              "unreadCount": 3,
                              "hasMention": true,
                              "isFollowing": false
                            }
                          ],
                          "totalCount": 1,
                          "totalUnreadCount": 3
                        }
                        """.trimIndent()
                )
            )

        val result = repository.loadInitial(ServerId("server-1"), InboxFilter.Unread)

        when (result) {
            is DataResult.Empty -> assertEquals(EmptyReason.NoInboxItems, result.reason)
            is DataResult.Content -> {
                assertTrue(result.data.items.isEmpty())
                assertEquals(0, result.data.totalCount)
                assertEquals(0, result.data.totalUnreadCount)
            }
            is DataResult.Error,
            is DataResult.NoPermission -> error("attention filter should not fail: $result")
        }
    }

    @OptIn(RaftCoreInternalApi::class)
    @Test
    fun emptyUnreadPageWithReadAllIncludedHeaderStaysContentAndEchoesPositionToken() = runBlocking {
        val registry = ActivityReadAllPositionRegistry(nowMillis = { 1_000L })
        registry.record(accountId = "user-1", serverId = "server-1", position = "r1.500")
        val network =
            FakeInboxNetworkClient(
                inboxJson = """{"items":[],"hasMore":false,"totalCount":0,"totalUnreadCount":0}""",
                inboxResponseHeaders = mapOf(RaftReadAllIncludedHeader to listOf("included")),
            )
        val repository =
            RealInboxRepository(
                sessionStore = sampleStore(),
                networkClient = network,
                readAllPositionRegistry = registry,
            )

        val result = repository.loadInitial(ServerId("server-1"), InboxFilter.Unread)

        assertTrue(result is DataResult.Content, "empty page carrying X-Raft-Read-All-Included must stay Content, got $result")
        assertTrue(result.data.items.isEmpty())
        assertEquals(ReadAllIncludedAnswer.Included, result.data.readAllIncluded)
        assertEquals("r1.500", result.data.readAllPositionSent)
        assertEquals("r1.500", network.inboxHeaders.single()[RaftReadAllPositionHeader])
    }

    @Test
    fun projectedAttentionPageAdvancesByRawServerRowsWhenEveryRowIsSuppressed() = runBlocking {
        val repository =
            RealInboxRepository(
                sampleStore(),
                FakeInboxNetworkClient(
                    inboxJson =
                        """
                        {
                          "items": [
                            {
                              "kind": "thread",
                              "threadChannelId": "thread-unfollowed",
                              "parentMessageId": "parent-1",
                              "parentChannelId": "channel-1",
                              "parentChannelName": "general",
                              "parentChannelType": "channel",
                              "replyCount": 1,
                              "unreadCount": 4,
                              "hasMention": true,
                              "isFollowing": false
                            }
                          ],
                          "hasMore": true,
                          "totalCount": 2,
                          "totalUnreadCount": 4
                        }
                        """.trimIndent()
                )
            )

        val result = repository.loadMore(ServerId("server-1"), InboxFilter.Unread, offset = 30, limit = 30)

        assertTrue(result is DataResult.Content)
        assertTrue(result.data.items.isEmpty())
        assertEquals(true, result.data.hasMore)
        assertEquals(31, result.data.nextOffset)
        assertEquals(4, result.data.totalUnreadCount, "server aggregate is not re-derived locally")
    }

    @Test
    fun inboxRepositoryMapsBoundedReplyPreviewIdentityWithoutChangingAuthoritativeCount() = runBlocking {
        val repository =
            RealInboxRepository(
                sampleStore(),
                FakeInboxNetworkClient(
                    inboxJson =
                        """
                        {
                          "items": [
                            {
                              "kind": "thread",
                              "threadChannelId": "thread-1",
                              "parentMessageId": "parent-1",
                              "parentChannelId": "channel-1",
                              "replyCount": 8,
                              "latestReplies": [
                                {
                                  "messageId": "reply-7",
                                  "seq": 7,
                                  "preview": "hello",
                                  "senderId": "agent-1",
                                  "senderType": "agent",
                                  "senderName": "MingQi",
                                  "senderDisplayName": "明启",
                                  "senderAvatarUrl": "/avatar.webp",
                                  "createdAt": "2026-07-24T08:00:00Z"
                                },
                                {
                                  "messageId": "reply-8",
                                  "seq": 8,
                                  "preview": "joined",
                                  "senderId": "system",
                                  "senderType": "system",
                                  "senderName": "System",
                                  "createdAt": "2026-07-24T08:01:00Z"
                                }
                              ]
                            }
                          ]
                        }
                        """.trimIndent()
                )
            )

        val result = repository.loadInitial(ServerId("server-1"))

        assertTrue(result is DataResult.Content)
        val item = result.data.items.single()
        assertEquals(8, item.replyCount)
        assertEquals(listOf("reply-7", "reply-8"), item.latestReplies.map { it.messageId })
        assertEquals("MingQi", item.latestReplies.first().senderName)
        assertEquals("明启", item.latestReplies.first().senderDisplayName)
    }

    @Test
    fun inboxRepositoryMapsMentionsFilterAndHasMentionFlag() = runBlocking {
        val network =
            FakeInboxNetworkClient(
                inboxJson = """
                    {
                      "items": [
                        {
                          "kind": "channel",
                          "channelId": "channel-mention-1",
                          "channelName": "android-dev",
                          "unreadCount": 2,
                          "hasMention": true,
                          "lastMessagePreview": "@artin can you check this?"
                        }
                      ]
                    }
                """.trimIndent()
            )
        val repository = RealInboxRepository(sampleStore(), network)

        val result = repository.loadInitial(ServerId("server-1"), filter = InboxFilter.Mentions)

        assertTrue(result is DataResult.Content)
        val item = result.data.items.single()
        assertEquals("channel-mention-1", item.channelId.value)
        assertTrue(item.hasMention)
        assertEquals("mentions", network.inboxCalls.single().filter)
    }

    @Test
    fun inboxRepositoryIgnoresWebLocalMentionActionRows() = runBlocking {
        val network =
            FakeInboxNetworkClient(
                inboxJson = """
                    {
                      "items": [
                        {
                          "kind": "mention_action",
                          "id": "resolution-1",
                          "channelId": "channel-1",
                          "channelName": "android-dev",
                          "channelType": "channel",
                          "messageId": "message-1",
                          "messagePreview": "Can someone ping @missing-human?",
                          "createdAt": "2026-06-26T02:40:00Z",
                          "unreadCount": 9,
                          "hasMention": true,
                          "pendingMentionActions": [
                            {
                              "resolutionId": "resolution-1",
                              "messageId": "message-1",
                              "channelId": "channel-1",
                              "channelName": "android-dev",
                              "targetType": "agent",
                              "targetHandle": "missing-agent",
                              "targetAvatarUrl": "https://cdn.slock.ai/avatars/agents/missing-agent.webp",
                              "reason": "Mention target was not notified at send time.",
                              "availableActions": ["notify", "invite"],
                              "expiresAt": "2026-06-27T02:40:00Z"
                            }
                          ]
                        }
                      ],
                      "hasMore": false,
                      "totalCount": 1,
                      "totalUnreadCount": 0
                    }
                """.trimIndent()
            )
        val repository = RealInboxRepository(sampleStore(), network)

        val result = repository.loadInitial(ServerId("server-1"))

        // `mention_action` is web-local; GET /channels/inbox never emits it
        // (channelService.ts InboxItem union @ slock 1bb70cbeb). It is not a row.
        assertTrue(result is DataResult.Empty, "result=$result")
    }

    @Test
    fun savedAndSearchMapItems() = runBlocking {
        val network =
            FakeInboxNetworkClient(
                savedJson = """{"saved":[{"messageId":"message-1","channelId":"channel-1","channelName":"android-dev","channelType":"channel","content":"Saved note","senderType":"user","senderId":"user-1","senderName":"Artin","createdAt":"2026-05-01T00:00:00Z","savedAt":"2026-05-02T00:00:00Z"}],"hasMore":false}""",
                searchJson = """{"results":[{"id":"message-2","seq":1,"channelId":"channel-2","channelName":"product","channelType":"channel","parentChannelId":"channel-2","parentChannelName":"product","parentChannelType":"channel","senderId":"user-1","senderType":"user","senderName":"Artin","content":"Search hit","snippet":"Search hit","createdAt":"2026-05-01T00:00:00Z"}],"hasMore":false}"""
            )
        val store = sampleStore()

        val saved = RealSavedRepository(store, network).loadInitial(ServerId("server-1"))
        val search = RealSearchRepository(store, network).search(ServerId("server-1"), "query")

        assertTrue(saved is DataResult.Content)
        assertEquals("Saved note", saved.data.items.single().lastMessagePreview)
        assertEquals("user-1", saved.data.items.single().lastMessageSenderId)
        assertEquals(MemberKind.Human, saved.data.items.single().lastMessageSenderKind)
        assertTrue(search is DataResult.Content)
        assertEquals("Search hit", search.data.items.single().lastMessagePreview)
        assertEquals("user-1", search.data.items.single().lastMessageSenderId)
        assertEquals(MemberKind.Human, search.data.items.single().lastMessageSenderKind)
    }

    @Test
    fun savedReplyProjectionKeepsDeleteIdentityInCanonicalSavedKey() = runBlocking {
        val network =
            FakeInboxNetworkClient(
                savedJson =
                    """
                    {
                      "saved": [{
                        "messageId": "reply-message-1",
                        "channelId": "thread-channel-1",
                        "channelName": "thread-stream",
                        "channelType": "thread",
                        "content": "Saved reply",
                        "senderType": "user",
                        "senderId": "user-1",
                        "senderName": "Artin",
                        "createdAt": "2026-05-01T00:00:00Z",
                        "savedAt": "2026-05-02T00:00:00Z",
                        "parentChannelId": "channel-1",
                        "parentChannelName": "general",
                        "parentChannelType": "channel",
                        "parentMessageId": "parent-message-1"
                      }],
                      "hasMore": false
                    }
                    """.trimIndent(),
                searchJson = """{"results":[],"hasMore":false}"""
            )
        val repository = RealSavedRepository(sampleStore(), network)

        val loaded = repository.loadInitial(ServerId("server-1"))

        assertTrue(loaded is DataResult.Content)
        val reply = loaded.data.items.single()
        assertEquals(InboxItemKind.Thread, reply.kind)
        assertEquals("saved:reply-message-1", reply.key)
        // task #231: the saved reply itself is the row's open anchor. (This
        // line previously pinned null — an incidental observation from the
        // pre-#231 mapping, not a contract; the anchor contract lives in
        // savedAndSearchThreadRowsAnchorOnTheirOwnMessage.)
        assertEquals(MessageId("reply-message-1"), reply.resolveInboxAnchorMessageId())
        assertEquals(MessageId("reply-message-1"), reply.savedMessageIdOrNull())

        repository.unsaveMessage(ServerId("server-1"), assertNotNull(reply.savedMessageIdOrNull()))

        assertEquals(listOf("reply-message-1"), network.unsavedMessageIds)
    }

    @Test
    fun inboxAcceptsSystemFactsRejectsCrossDialectHumanAndKeepsUnknownTaskStatus() {
        val diagnostics = mutableListOf<String>()
        val snapshot =
            parseSharedInboxSnapshot(
                bodyText =
                    """
                    {
                      "items": [
                        {
                          "kind": "thread",
                          "threadChannelId": "thread-1",
                          "parentMessageSenderType": "system",
                          "parentMessageSenderId": "system",
                          "latestActivitySenderType": "human",
                          "latestActivitySenderId": "user-1",
                          "taskStatus": "future-status"
                        }
                      ]
                    }
                    """.trimIndent(),
                diagnostics = diagnostics::add,
            )

        val item = assertNotNull(snapshot).items.single()
        assertEquals(MemberKind.System, item.parentMessageSenderKind)
        assertNull(item.latestActivitySenderKind)
        assertEquals(TaskStatus.Unknown, item.taskStatus)
        assertEquals(
            listOf(
                "projection_value_rejected source=inbox_latest_activity_sender " +
                    "field=member_kind value=human",
                "projection_value_unknown source=inbox_task field=task_status value=future-status",
            ),
            diagnostics,
        )
    }

    @Test
    fun savedShowsUnknownChannelTypeAsGenericChannelRowAndKeepsCanonicalDirectKind() = runBlocking {
        val network =
            FakeInboxNetworkClient(
                savedJson = """
                    {
                      "saved": [
                        {"messageId":"message-dm","channelId":"dm-1","channelName":"Artin","channelType":"direct","content":"Saved dm","senderType":"user","senderId":"user-1","senderName":"Artin","createdAt":"2026-05-01T00:00:00Z","savedAt":"2026-05-02T00:00:00Z"},
                        {"messageId":"message-weird","channelId":"weird-1","channelName":"Mystery","channelType":"mystery","content":"Dropped","senderType":"user","senderId":"user-1","senderName":"Artin","createdAt":"2026-05-01T00:00:00Z","savedAt":"2026-05-02T00:00:00Z"}
                      ],
                      "hasMore": false
                    }
                """.trimIndent(),
                searchJson = """{"results":[],"hasMore":false}"""
            )

        val saved = RealSavedRepository(sampleStore(), network).loadInitial(ServerId("server-1"))

        assertTrue(saved is DataResult.Content)
        assertEquals(listOf("saved:message-dm", "saved:message-weird"), saved.data.items.map { it.key })
        val dm = saved.data.items.first()
        assertEquals(InboxItemKind.DirectMessage, dm.kind)
        assertEquals(ConversationKind.DirectMessage, dm.channelKind)
        // A channel type this client doesn't know is not dropped: a generic channel row that opens
        // its channel, keeping the raw type.
        val weird = saved.data.items.last()
        assertEquals(InboxItemKind.Channel, weird.kind)
        assertEquals(null, weird.channelKind)
        assertEquals("mystery", weird.channelType)
        assertEquals("weird-1", weird.channelId.value)
    }

    @Test
    fun savedAndSearchThreadRowsAnchorOnTheirOwnMessage() {
        // task #231: tapping a Saved/Search row goes through the same open
        // resolver as Activity rows (source=ActivityRow). Thread rows anchor
        // ONLY via latestActivityMessageId — resolveInboxAnchorMessageId
        // deliberately never falls back to lastMessageId for threads — so the
        // saved/matched message id must ride that field or the thread opens
        // unanchored at the bottom (artin's report).
        val saved =
            assertNotNull(
                parseSharedSavedItems(
                    """{"saved":[{"messageId":"reply-message-1","channelId":"thread-channel-1","channelName":"thread-stream","channelType":"thread","content":"Saved reply","senderType":"user","senderId":"user-1","senderName":"Artin","createdAt":"2026-05-01T00:00:00Z","savedAt":"2026-05-02T00:00:00Z","parentChannelId":"channel-1","parentChannelName":"general","parentChannelType":"channel","parentMessageId":"parent-message-1"}],"hasMore":false}""",
                ),
            ).items.single()
        assertEquals(InboxItemKind.Thread, saved.kind)
        assertEquals(MessageId("reply-message-1"), saved.resolveInboxAnchorMessageId())
        assertEquals(
            "reply-message-1",
            saved.toConversationOpenSourceMessageIdentity().messageId,
        )

        val searchHit =
            assertNotNull(
                parseSharedSearchItems(
                    """{"results":[{"id":"reply-message-2","channelId":"thread-channel-2","channelName":"thread-stream","channelType":"thread","parentChannelId":"channel-1","parentChannelName":"general","parentChannelType":"channel","parentMessageId":"parent-message-2","senderId":"user-1","senderType":"user","senderName":"Artin","content":"Search reply","snippet":"Search reply","createdAt":"2026-05-01T00:00:00Z"}],"hasMore":false}""",
                ),
            ).items.single()
        assertEquals(InboxItemKind.Thread, searchHit.kind)
        assertEquals(MessageId("reply-message-2"), searchHit.resolveInboxAnchorMessageId())
        assertEquals(
            "reply-message-2",
            searchHit.toConversationOpenSourceMessageIdentity().messageId,
        )

        // Channel rows already anchored via the lastMessageId fallback; the
        // new field must agree with it, not change the picked anchor.
        val savedChannelRow =
            assertNotNull(
                parseSharedSavedItems(
                    """{"saved":[{"messageId":"message-3","channelId":"channel-9","channelName":"android-dev","channelType":"channel","content":"Saved note","senderType":"user","senderId":"user-1","senderName":"Artin","createdAt":"2026-05-01T00:00:00Z","savedAt":"2026-05-02T00:00:00Z"}],"hasMore":false}""",
                ),
            ).items.single()
        assertEquals(InboxItemKind.Channel, savedChannelRow.kind)
        assertEquals(MessageId("message-3"), savedChannelRow.resolveInboxAnchorMessageId())
    }

    @Test
    fun savedAndSearchKeepTaskConversationMessagesAndOpenTheTaskConversation() = runBlocking {
        // artin (1.25): Saved could not show saved task messages. The server lists a message saved in
        // a task v2 conversation as `channelType: "task"` (slock savedService.ts `SavedEntry`: the
        // task conversation is `channelId`, its channel is `parentChannel*`, no `parentMessageId`,
        // plus `taskId` / `taskNumber` / `taskTitle`); the app mapped `task` to no row kind and
        // silently dropped it, so the row never reached the list (and the page offset skewed).
        val taskSaved =
            """{"messageId":"task-message-1","channelId":"task-conv-7","channelName":"task-7","channelType":"task","content":"Saved task note","senderType":"agent","senderId":"agent-1","senderName":"Lagoon","senderAvatarUrl":null,"createdAt":"2026-11-01T00:00:00Z","savedAt":"2026-11-02T00:00:00Z","parentChannelId":"channel-1","parentChannelName":"general","parentChannelType":"channel","parentMessageId":null,"parentMessagePreview":null,"parentMessageSenderType":null,"parentMessageSenderId":null,"replyCount":3,"taskId":"task-7","taskNumber":7,"taskTitle":"Ship saved tasks"}"""
        val channelSaved =
            """{"messageId":"message-1","channelId":"channel-1","channelName":"general","channelType":"channel","content":"Saved note","senderType":"user","senderId":"user-1","senderName":"Artin","senderAvatarUrl":null,"createdAt":"2026-11-01T00:00:00Z","savedAt":"2026-11-01T00:00:00Z","parentChannelId":null,"parentChannelName":null,"parentChannelType":null,"parentMessageId":null,"parentMessagePreview":null,"parentMessageSenderType":null,"parentMessageSenderId":null,"replyCount":0}"""
        val network =
            FakeInboxNetworkClient(
                savedJson = """{"saved":[$taskSaved,$channelSaved],"hasMore":true,"total":5,"globalTotal":5}""",
                searchJson = """{"results":[{"id":"task-message-2","seq":4,"channelId":"task-conv-7","threadId":null,"parentMessageId":null,"parentMessageContent":null,"parentChannelId":"channel-1","parentChannelName":"general","parentChannelType":"channel","senderId":"user-1","senderType":"user","senderName":"Artin","channelName":"task-7","channelType":"task","content":"Task hit","snippet":"Task hit","createdAt":"2026-11-01T00:00:00Z","taskId":"task-7","taskNumber":7,"taskTitle":"Ship saved tasks"}],"hasMore":false}"""
            )

        val saved = RealSavedRepository(sampleStore(), network).loadInitial(ServerId("server-1"))

        assertTrue(saved is DataResult.Content, "result=$saved")
        assertEquals(listOf("saved:task-message-1", "saved:message-1"), saved.data.items.map { it.key })
        assertEquals(2, saved.data.nextOffset)
        val task = saved.data.items.first()
        assertEquals("Saved task note", task.lastMessagePreview)
        assertEquals(InboxItemKind.Thread, task.kind)
        assertTrue(task.isTaskConversation)
        assertEquals(TaskId("task-7"), task.taskConversation?.taskId)
        assertEquals("#general:#7 Ship saved tasks", task.parentMessagePreview)
        assertEquals(ChannelId("task-conv-7"), task.threadChannelId)
        assertNull(task.parentMessageId)
        assertEquals(MessageId("task-message-1"), task.savedMessageIdOrNull())
        // Opening lands on the task conversation (not a parentless reply thread), on the saved message.
        val open = assertNotNull(task.toTaskConversationOpenRequestOrNull())
        assertEquals(ConversationKind.Task, open.conversationIdentity.kind)
        assertEquals(ChannelId("task-conv-7"), open.conversationIdentity.channelId)
        assertEquals("task-message-1", open.anchorMessageId)
        assertEquals(
            "https://raft.build/s/team/channel/task-conv-7?msg=task-message-1",
            sharedHomeSavedPermalink(task, "team", "https://raft.build"),
        )

        val search = RealSearchRepository(sampleStore(), network).search(ServerId("server-1"), "task")

        assertTrue(search is DataResult.Content, "result=$search")
        val hit = search.data.items.single()
        assertTrue(hit.isTaskConversation)
        assertEquals("task-message-2", hit.toTaskConversationOpenRequestOrNull()?.anchorMessageId)
    }

    @Test
    fun savedTotalComesFromServerTotalNotLoadedPageLength() {
        val parsed =
            assertNotNull(
                parseSharedSavedItems(
                    """{"saved":[{"messageId":"message-1","channelId":"channel-1","channelName":"android-dev","channelType":"channel","content":"Saved note","senderType":"user","senderId":"user-1","senderName":"Artin","createdAt":"2026-05-01T00:00:00Z","savedAt":"2026-05-02T00:00:00Z"}],"hasMore":true,"total":60,"globalTotal":60}""",
                ),
            )

        assertEquals(60, parsed.totalCount)
        assertTrue(parsed.hasMore)
    }

    @Test
    fun savedRepositoryKeepsMultipleMessagesFromSameChannel() = runBlocking {
        val network =
            FakeInboxNetworkClient(
                savedJson = """
                    {
                      "saved": [
                        {"messageId":"message-1","channelId":"channel-1","channelName":"android-dev","channelType":"channel","content":"First saved note","senderType":"user","senderId":"user-1","senderName":"Artin","createdAt":"2026-05-01T00:00:00Z","savedAt":"2026-05-02T00:00:00Z"},
                        {"messageId":"message-2","channelId":"channel-1","channelName":"android-dev","channelType":"channel","content":"Second saved note","senderType":"agent","senderId":"agent-1","senderName":"Android Dev","createdAt":"2026-05-03T00:00:00Z","savedAt":"2026-05-04T00:00:00Z"}
                      ],
                      "hasMore": false
                    }
                """.trimIndent()
            )

        val saved = RealSavedRepository(sampleStore(), network).loadInitial(ServerId("server-1"))

        assertTrue(saved is DataResult.Content)
        assertEquals(listOf("saved:message-1", "saved:message-2"), saved.data.items.map { it.key })
        assertEquals(listOf("message-1", "message-2"), saved.data.items.map { it.lastMessageId?.value })
        assertEquals(2, saved.data.totalCount)
    }

    @Test
    fun blankSearchWithFiltersCallsMessagesSearch() = runBlocking {
        val network = FakeInboxNetworkClient(searchJson = """{"results":[]}""")

        val result =
            RealSearchRepository(sampleStore(), network).search(
                serverId = ServerId("server-1"),
                query = " ",
                options =
                    SearchQueryOptions(
                        senderId = "user-1",
                        channelId = ChannelId("channel-1"),
                        afterIso = "2026-05-14T16:00:00.000Z"
                    )
            )

        assertTrue(result is DataResult.Empty)
        assertEquals(
            listOf(
                SearchCall(
                    query = "",
                    limit = 30,
                    offset = 0,
                    sort = null,
                    senderIds = listOf("user-1"),
                    channelId = "channel-1",
                    after = "2026-05-14T16:00:00.000Z",
                    before = null
                )
            ),
            network.searchCalls
        )
    }

    @Test
    fun searchRepositoryForwardsWebSearchFilterParams() = runBlocking {
        val network = FakeInboxNetworkClient(searchJson = """{"results":[]}""")
        val repository = RealSearchRepository(sampleStore(), network)

        repository.search(
            serverId = ServerId("server-1"),
            query = " query ",
            offset = 20,
            limit = 20,
            options =
                SearchQueryOptions(
                    sort = SearchSort.Recent,
                    senderId = " agent-1 ",
                    channelId = ChannelId("channel-1"),
                    afterIso = "2026-05-14T16:00:00.000Z",
                    beforeIso = "2026-05-15T15:04:43.904Z"
                )
        )

        assertEquals(
            listOf(
                SearchCall(
                    query = "query",
                    limit = 20,
                    offset = 20,
                    sort = "recent",
                    // One senderId at most: the route drops a repeated one.
                    senderIds = listOf("agent-1"),
                    channelId = "channel-1",
                    after = "2026-05-14T16:00:00.000Z",
                    before = "2026-05-15T15:04:43.904Z"
                )
            ),
            network.searchCalls
        )
    }

    @Test
    fun searchPagesByServerCursorForAnyTextSearchElseByOffset() = runBlocking {
        val cases =
            listOf(
                // query + sort=recent: the cursor replaces the offset (web loadMoreResults).
                Triple("release", SearchQueryOptions(sort = SearchSort.Recent), (null as Int?) to SearchWalkCursorVector),
                // query + relevance (no sort param): the previous page was answered newest first
                // (relevanceFallback) and sent a cursor; the server continues that walk from it.
                Triple("release", SearchQueryOptions(sort = SearchSort.Relevance), (null as Int?) to SearchWalkCursorVector),
                // No query: offset, as before.
                Triple(" ", SearchQueryOptions(sort = SearchSort.Recent, channelId = ChannelId("channel-1")), 30 to null),
            )
        for ((query, options, expected) in cases) {
            val network = FakeInboxNetworkClient(searchJson = """{"results":[]}""")
            RealSearchRepository(sampleStore(), network)
                .search(ServerId("server-1"), query, offset = 30, options = options, cursor = SearchWalkCursorVector)
            val call = network.searchCalls.single()
            assertEquals(expected, call.offset to call.cursor, "query='$query' sort=${options.sort}")
        }
    }

    @Test
    fun aRelevanceCursorPageKeepsTheChannelAndEveryFilter() = runBlocking {
        val query =
            searchRequestQuery(
                query = "release",
                limit = 30,
                offset = 30,
                cursor = SearchWalkCursorVector,
                options =
                    SearchQueryOptions(
                        sort = SearchSort.Relevance,
                        senderId = "agent-1",
                        scopes = listOf(SearchScope.Mentioned, SearchScope.Agents),
                        channelId = ChannelId("channel-1"),
                        afterIso = "2026-05-14T16:00:00.000Z",
                        beforeIso = "2026-05-15T15:04:43.904Z"
                    )
            )
        assertEquals(
            listOf(
                "q" to "release",
                "limit" to "30",
                "cursor" to SearchWalkCursorVector,
                "senderId" to "agent-1",
                "mentionTarget" to "self",
                "senderType" to "agent",
                "channelId" to "channel-1",
                "after" to "2026-05-14T16:00:00.000Z",
                "before" to "2026-05-15T15:04:43.904Z",
            ),
            query
        )
        // Relevance is the default sort: no `sort` param, and no offset beside the cursor.
        assertEquals(null to null, query.firstValue("sort") to query.firstValue("offset"))
    }

    @Test
    fun anIncompleteRelevanceAnswerIsHonouredWithOrWithoutFallback() = runBlocking {
        // slock searchService: a too-broad relevance search answers newest first
        // (relevanceFallback) and that walk can stop at its scan budget (incomplete + nextCursor).
        for (fallback in listOf(""","relevanceFallback":"too_broad"""", "")) {
            val network =
                FakeInboxNetworkClient(
                    searchJson = """{"results":[],"hasMore":false,"incomplete":true,"nextCursor":"$SearchWalkCursorVector","searchedThrough":"2026-09-30T08:00:00.000Z","searchedMessages":10000,"historyLimited":false$fallback}"""
                )
            val page =
                RealSearchRepository(sampleStore(), network)
                    .search(ServerId("server-1"), "release", options = SearchQueryOptions(channelId = ChannelId("channel-1")))

            assertTrue(page is DataResult.Content, "an incomplete relevance page is not 'no results': $page")
            assertEquals(emptyList(), page.data.items)
            assertEquals(listOf(true, true, fallback.isNotEmpty()), listOf(page.data.hasMore, page.data.incomplete, page.data.relevanceFallback))
            assertEquals(SearchWalkCursorVector to "2026-09-30T08:00:00.000Z", page.data.nextCursor to page.data.searchedThrough)
        }
    }

    @Test
    fun everySearchRequestDeclaresTheIncompleteRelevanceCapability() = runBlocking {
        val network = FakeInboxNetworkClient(searchJson = """{"results":[]}""")
        val repository = RealSearchRepository(sampleStore(), network)
        repository.search(ServerId("server-1"), "release")
        repository.search(ServerId("server-1"), "release", options = SearchQueryOptions(sort = SearchSort.Recent), cursor = SearchWalkCursorVector)

        assertEquals(2, network.searchHeaders.size)
        for (headers in network.searchHeaders) {
            assertEquals("search-incomplete-relevance@1", headers[RAFT_CLIENT_CAPABILITIES_HEADER])
        }
        assertEquals("X-Raft-Client-Capabilities", RAFT_CLIENT_CAPABILITIES_HEADER)
    }

    @Test
    fun anIncompleteEmptySearchPageStaysContentWithItsCursor() = runBlocking {
        // web SearchNoResultsState: no hit yet from a walk that stopped part way is "No matches
        // yet / Continue searching", so the empty page must keep its cursor and note.
        val network =
            FakeInboxNetworkClient(
                searchJson = """{"results":[],"hasMore":false,"incomplete":true,"nextCursor":"$SearchWalkCursorVector","searchedThrough":"2026-09-30T08:00:00.000Z","searchedMessages":10000,"historyLimited":false}"""
            )
        val page =
            RealSearchRepository(sampleStore(), network)
                .search(ServerId("server-1"), "release", options = SearchQueryOptions(sort = SearchSort.Recent))

        assertTrue(page is DataResult.Content, "an incomplete empty page is not 'no results': $page")
        assertEquals(emptyList(), page.data.items)
        assertEquals(
            listOf(true, true),
            listOf(page.data.hasMore, page.data.incomplete),
        )
        assertEquals(SearchWalkCursorVector to "2026-09-30T08:00:00.000Z", page.data.nextCursor to page.data.searchedThrough)
    }

    @Test
    fun searchOffsetAdvancesByRowsTheServerSentNotRowsKept() = runBlocking {
        // Two server rows, one an unknown channel type (now a generic channel row): the next offset
        // skips both server rows, or the next page would start on a row already returned (web: results.length).
        val network =
            FakeInboxNetworkClient(
                searchJson = """
                    {"results":[
                      {"id":"message-1","seq":1,"channelId":"channel-1","channelName":"general","channelType":"channel","parentChannelId":"channel-1","parentChannelName":"general","parentChannelType":"channel","senderId":"user-1","senderType":"user","senderName":"Artin","content":"a","snippet":"a","createdAt":"2026-10-01T00:00:00Z"},
                      {"id":"message-2","seq":2,"channelId":"weird-1","channelName":"Mystery","channelType":"mystery","parentChannelId":"weird-1","parentChannelName":"Mystery","parentChannelType":"mystery","senderId":"user-1","senderType":"user","senderName":"Artin","content":"b","snippet":"b","createdAt":"2026-10-01T00:00:00Z"}
                    ],"hasMore":true}
                """.trimIndent()
            )

        val page = RealSearchRepository(sampleStore(), network).search(ServerId("server-1"), "release", offset = 30)

        assertTrue(page is DataResult.Content)
        assertEquals(2 to 32, page.data.items.size to page.data.nextOffset)
    }

    @Test
    fun repositoriesRequireSelectedSessionServer() = runBlocking {
        val repository = RealInboxRepository(sampleStore(), FakeInboxNetworkClient())

        val result = repository.loadInitial(ServerId("other-server"))

        assertTrue(result is DataResult.NoPermission)
    }

    @Test
    fun savedMutationsBuildSharedDtoBodies() = runBlocking {
        val network = FakeInboxNetworkClient()
        val repository = RealSavedRepository(sampleStore(), network)

        val saved = repository.saveMessage(ServerId("server-1"), build.raft.app.model.MessageId("message-1"))
        val unsaved = repository.unsaveMessage(ServerId("server-1"), build.raft.app.model.MessageId("message-2"))

        assertTrue(saved is DataResult.Content)
        assertTrue(unsaved is DataResult.Content)
        assertEquals(listOf("""{"messageId":"message-1"}"""), network.saveBodies)
        assertEquals(listOf("message-2"), network.unsavedMessageIds)
    }

    @Test
    fun inboxDoneUsesSharedDtoBody() = runBlocking {
        val network = FakeInboxNetworkClient()
        val repository = RealInboxRepository(sampleStore(), network)

        val result = repository.markDone(ChannelId("channel-1"))

        assertTrue(result is DataResult.Content)
        assertEquals(listOf("""{"channelId":"channel-1"}"""), network.inboxDoneBodies)
    }

    @Test
    fun savedCheckUsesBatchStatusContract() = runBlocking {
        val network = FakeInboxNetworkClient(savedCheckJson = """{"savedIds":["message-1","message-3"]}""")
        val repository = RealSavedRepository(sampleStore(), network)

        val checked =
            repository.checkSavedMessages(
                ServerId("server-1"),
                listOf(build.raft.app.model.MessageId("message-1"), build.raft.app.model.MessageId("message-2"), build.raft.app.model.MessageId("message-3"))
            )

        assertTrue(checked is DataResult.Content)
        assertEquals(setOf("message-1", "message-3"), checked.data.savedIds.map { it.value }.toSet())
        assertEquals(listOf("""{"messageIds":["message-1","message-2","message-3"]}"""), network.savedCheckBodies)
    }

    @Test
    fun savedCheckChunksRequestsAtServer200MessageCapAndMergesResults() = runBlocking {
        val network =
            FakeInboxNetworkClient(
                savedCheckResponder = { body ->
                    val parsed =
                        kotlinx.serialization.json.Json.parseToJsonElement(body.orEmpty()) as kotlinx.serialization.json.JsonObject
                    val ids =
                        (parsed["messageIds"] as kotlinx.serialization.json.JsonArray)
                            .map { (it as kotlinx.serialization.json.JsonPrimitive).content }
                    assertTrue(ids.size <= SAVED_MESSAGE_CHECK_MAX_BATCH_SIZE)
                    val matched = ids.filter { it == "msg-1" || it == "msg-201" || it == "msg-450" }
                    val json = """{"savedIds":[${matched.joinToString(",") { "\"$it\"" }}]}"""
                    HomeNetworkResponse(code = 200, bodyText = json)
                }
            )
        val repository = RealSavedRepository(sampleStore(), network)
        val allIds = (1..450).map { build.raft.app.model.MessageId("msg-$it") }

        val checked = repository.checkSavedMessages(ServerId("server-1"), allIds)

        assertTrue(checked is DataResult.Content)
        assertEquals(3, network.savedCheckBodies.size)
        assertEquals(setOf("msg-1", "msg-201", "msg-450"), checked.data.savedIds.map { it.value }.toSet())
    }

    private fun sampleStore(): RaftAuthSessionStore =
        InMemoryRaftAuthSessionStore(
            StoredAuthSession(
                user =
                    StoredAuthUser(
                        id = "user-1",
                        email = "artin@slock.ai",
                        displayName = "Artin"
                    ),
                accessToken = "token-a",
                refreshToken = "token-r",
                selectedServerId = "server-1",
                servers =
                    listOf(
                        StoredAuthServer(
                            id = "server-1",
                            name = "Slock Android",
                            slug = "android"
                        )
                    )
            )
        )

    private class FakeInboxNetworkClient(
        var inboxJson: String = """{"items":[]}""",
        var inboxResponseHeaders: Map<String, List<String>> = emptyMap(),
        var savedJson: String = """{"saved":[]}""",
        var searchJson: String = """{"results":[]}""",
        var savedCheckJson: String = """{"savedIds":[]}""",
        var savedCheckResponder: ((String?) -> HomeNetworkResponse)? = null
    ) : RaftNetworkClient {
        val inboxCalls = mutableListOf<InboxCall>()
        val inboxHeaders = mutableListOf<Map<String, String>>()
        val searchCalls = mutableListOf<SearchCall>()
        val searchHeaders = mutableListOf<Map<String, String>>()
        val saveBodies = mutableListOf<String>()
        val savedCheckBodies = mutableListOf<String>()
        val inboxDoneBodies = mutableListOf<String>()
        val unsavedMessageIds = mutableListOf<String>()

        override suspend fun requestWithHeaders(
            priority: DataRequestPriority,
            path: String,
            headers: Map<String, String>,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            val normalized = path.trim('/')
            if (normalized == "channels/inbox") inboxHeaders += headers
            if (normalized == "messages/search") searchHeaders += headers
            return request(priority, path, method, query, serverIdOverride, bodyText)
        }

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            val normalized = path.trim('/')
            return when {
                normalized == "channels/inbox" && method == "GET" -> {
                    inboxCalls +=
                        InboxCall(
                            filter = query.firstValue("filter") ?: "all",
                            limit = query.firstValue("limit")?.toIntOrNull() ?: 30,
                            offset = query.firstValue("offset")?.toIntOrNull() ?: 0,
                            priority = priority,
                            serverId = serverIdOverride?.value,
                            scope = query.firstValue("scope")
                        )
                    HomeNetworkResponse(code = 200, bodyText = inboxJson, responseHeaders = inboxResponseHeaders)
                }
                normalized == "channels/saved" && method == "GET" ->
                    ok(savedJson)
                normalized == "channels/saved" && method == "POST" -> {
                    saveBodies += bodyText.orEmpty()
                    ok("""{"ok":true}""")
                }
                normalized == "channels/saved/check" && method == "POST" -> {
                    savedCheckBodies += bodyText.orEmpty()
                    savedCheckResponder?.invoke(bodyText) ?: ok(savedCheckJson)
                }
                normalized == "channels/inbox/done" && method == "POST" -> {
                    inboxDoneBodies += bodyText.orEmpty()
                    ok("""{"ok":true}""")
                }
                normalized.startsWith("channels/saved/") && method == "DELETE" -> {
                    unsavedMessageIds += normalized.removePrefix("channels/saved/")
                    ok("""{"ok":true}""")
                }
                normalized == "messages/search" && method == "GET" -> {
                    searchCalls +=
                        SearchCall(
                            query = query.firstValue("q").orEmpty(),
                            limit = query.firstValue("limit")?.toIntOrNull() ?: 30,
                            // Absent when the page continues from a cursor.
                            offset = query.firstValue("offset")?.toIntOrNull(),
                            cursor = query.firstValue("cursor"),
                            sort = query.firstValue("sort"),
                            senderIds = query.values("senderId"),
                            mentionTarget = query.firstValue("mentionTarget"),
                            senderType = query.firstValue("senderType"),
                            channelId = query.firstValue("channelId"),
                            after = query.firstValue("after"),
                            before = query.firstValue("before")
                        )
                    ok(searchJson)
                }
                else -> error("Unhandled request $method $normalized")
            }
        }

        private fun ok(body: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = body)
    }

    private data class InboxCall(
        val filter: String,
        val limit: Int,
        val offset: Int,
        val priority: DataRequestPriority = DataRequestPriority.Visible,
        val serverId: String? = "server-1",
        val scope: String? = null
    )

    private data class SearchCall(
        val query: String,
        val limit: Int,
        val offset: Int?,
        val cursor: String? = null,
        val sort: String?,
        val senderIds: List<String>,
        val mentionTarget: String? = null,
        val senderType: String? = null,
        val channelId: String?,
        val after: String?,
        val before: String?
    )
}

private fun List<Pair<String, String>>.firstValue(name: String): String? =
    firstOrNull { it.first == name }?.second

private fun List<Pair<String, String>>.values(name: String): List<String> =
    filter { it.first == name }.map { it.second }

/**
 * A walk cursor in the server's shape (searchService.ts `encodeMessageSearchWalkCursor`:
 * base64url of `{"t":"<UTC micros>","i":"<message uuid>"}`); the client passes it back opaquely.
 */
private const val SearchWalkCursorVector =
    "eyJ0IjoiMjAyNi0xMC0wMVQwMDowMDowMC4xMjM0NTZaIiwiaSI6IjBiOGYzYzJlLTZkMWEtNGY3ZS05YzNiLTVhMmQxZTBmNGI2YyJ9"
