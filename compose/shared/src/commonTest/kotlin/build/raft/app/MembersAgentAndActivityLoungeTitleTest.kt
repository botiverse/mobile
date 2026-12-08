package build.raft.app

import build.raft.app.data.ActivityObjectRow
import build.raft.app.data.AgentChannelSummary
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactsHomeFilters
import build.raft.app.data.ArtifactsHomePlace
import build.raft.app.data.ChannelLoungeAgent
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.SharedActivitySenderProfile
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.encodeStoredArtifactsHomeFilters
import build.raft.app.data.parseActivityObjectInboxItem
import build.raft.app.data.parseArtifactsHomeConversations
import build.raft.app.data.parseArtifactsHomePage
import build.raft.app.data.parseSharedAgentChannels
import build.raft.app.data.parseSharedInboxRow
import build.raft.app.data.parseSharedInboxSnapshot
import build.raft.app.data.parseStoredArtifactsHomeFilters
import build.raft.app.data.withServedLoungeAgent
import build.raft.app.members.membersAgentChannelRowIcon
import build.raft.app.members.membersAgentChannelRowTitleNow
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.thread.ArtifactMetaPlace
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * #triage:#789 step 1: agent lounges never render their internal `_lounge-...` slug or a `#` prefix
 * in the agent profile's Channels list or in Activity object rows.
 */
class MembersAgentAndActivityLoungeTitleTest {
    private fun testLoungeTitle(agentName: String?): String =
        agentName?.trim()?.takeIf(String::isNotEmpty)?.let { "$it's Lounge" } ?: "Lounge"

    @AfterTest
    fun tearDown() {
        RaftAgentLounges.clear()
    }

    @Test
    fun agentProfileChannelListFormatsOwnAndOtherAgentLoungesWithoutInternalSlug() {
        val serverId = "server-a"
        val ivy =
            MemberProfile(
                id = MemberId("agent-ivy"),
                displayName = "Ivy",
                handle = "ivy",
                kind = MemberKind.Agent,
                serverId = ServerId(serverId),
            )
        val nova =
            MemberProfile(
                id = MemberId("agent-nova"),
                displayName = "Nova",
                handle = "nova",
                kind = MemberKind.Agent,
                serverId = ServerId(serverId),
            )
        val membersState =
            SharedServerMembersState(
                entriesByServerId =
                    mapOf(
                        serverId to
                            SharedServerMembersEntry(
                                serverId = serverId,
                                members = listOf(ivy, nova),
                            )
                    )
            )
        val detail =
            AgentDetailSnapshot(
                agentId = MemberId("agent-ivy"),
                summary = AgentDetailSummary(id = "agent-ivy", name = "ivy", displayName = "Ivy"),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
            )

        val ownLounge = AgentChannelSummary(id = "ch-ivy", name = "_lounge-ivy-21a0", loungeAgentId = "agent-ivy")
        val otherLounge = AgentChannelSummary(id = "ch-nova", name = "_lounge-nova-9b12", loungeAgentId = "agent-nova")
        val unknownLounge = AgentChannelSummary(id = "ch-unknown", name = "_lounge-ghost-0001", loungeAgentId = "agent-ghost")
        val regularChannel = AgentChannelSummary(id = "ch-general", name = "general", loungeAgentId = null)

        assertEquals(AgentLoungeIcon, membersAgentChannelRowIcon(ownLounge))
        assertEquals(
            "Ivy's Lounge",
            membersAgentChannelRowTitleNow(ownLounge, detail, serverId, membersState, ::testLoungeTitle),
        )
        assertFalse(
            membersAgentChannelRowTitleNow(ownLounge, detail, serverId, membersState, ::testLoungeTitle)
                .contains("_lounge-")
        )

        assertEquals(AgentLoungeIcon, membersAgentChannelRowIcon(otherLounge))
        assertEquals(
            "Nova's Lounge",
            membersAgentChannelRowTitleNow(otherLounge, detail, serverId, membersState, ::testLoungeTitle),
        )

        // Unknown agent falls back to bare Lounge, never the internal slug.
        assertEquals(
            "Lounge",
            membersAgentChannelRowTitleNow(unknownLounge, detail, serverId, membersState, ::testLoungeTitle),
        )
        assertFalse(
            membersAgentChannelRowTitleNow(unknownLounge, detail, serverId, membersState, ::testLoungeTitle)
                .contains("_lounge-")
        )

        // Regular channels stay unchanged.
        assertEquals(
            "general",
            membersAgentChannelRowTitleNow(regularChannel, detail, serverId, membersState, ::testLoungeTitle),
        )
    }

    @Test
    fun agentProfileLoungeFallsBackToSummaryWhenMembersRosterIsEmpty() {
        val detail =
            AgentDetailSnapshot(
                agentId = MemberId("agent-ivy"),
                summary = AgentDetailSummary(id = "agent-ivy", name = "ivy", displayName = "Ivy"),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
            )
        val ownLounge = AgentChannelSummary(id = "ch-ivy", name = "_lounge-ivy-21a0", loungeAgentId = "agent-ivy")
        assertEquals(
            "Ivy's Lounge",
            membersAgentChannelRowTitleNow(ownLounge, detail, "server-a", SharedServerMembersState(), ::testLoungeTitle),
        )
    }

    @Test
    fun activityObjectRowFormatsLoungeHomeWithoutHashOrInternalSlug() {
        val loungeChannelId = "ch-lounge-ivy"
        val objectRow =
            ActivityObjectRow(
                title = "Design spec",
                homeKind = "channel",
                homeChannelId = loungeChannelId,
                homeLabel = "_lounge-ivy-21a0",
                actorType = "agent",
                actorId = "agent-ivy",
                actorName = "Ivy",
                eventKind = "artifact.published",
            )
        val item =
            InboxItem(
                key = "obj-1",
                kind = InboxItemKind.Object,
                channelId = ChannelId(loungeChannelId),
                channelName = "_lounge-ivy-21a0",
                activityObject = objectRow,
            )

        // 1. Known in Activity context loungesByChannelId -> "{Name}'s Lounge", no '#'.
        val context =
            ActivityConversationListContext(
                loungesByChannelId =
                    mapOf(
                        loungeChannelId to ActivityConversationLounge(agentId = "agent-ivy", agentName = "Ivy")
                    )
            )
        val modelFromContext = item.activityConversationRowModel(context, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle)
        assertEquals("Ivy's Lounge", modelFromContext.objectLine?.home)
        assertFalse(modelFromContext.objectLine?.home.orEmpty().startsWith("#"))

        // 2. Known via RaftAgentLounges (used by InboxItem.channelLabel too).
        RaftAgentLounges.rememberRow(
            serverId = "server-a",
            row =
                HomeChannelRow(
                    threadId = ThreadId(loungeChannelId),
                    channelId = ChannelId(loungeChannelId),
                    name = "_lounge-ivy-21a0",
                    loungeAgentId = "agent-ivy",
                ),
            agentName = "Ivy",
        )
        assertEquals("Ivy's Lounge", item.channelLabel(formatLoungeTitle = ::testLoungeTitle))

        // 3. Unknown lounge with internal slug falls back to bare Lounge, never "#_lounge-ivy-21a0".
        RaftAgentLounges.clear()
        val unknownModel =
            item.activityConversationRowModel(
                ActivityConversationListContext.Empty,
                InboxFilter.All,
                formatLoungeTitle = ::testLoungeTitle,
            )
        assertEquals("Lounge", unknownModel.objectLine?.home)
        assertEquals("Lounge", item.channelLabel(formatLoungeTitle = ::testLoungeTitle))

        // 4. Ordinary channel and DM object homes keep `#` and `@`.
        val channelRow = objectRow.copy(homeChannelId = "ch-general", homeLabel = "general")
        assertEquals("#general", channelRow.displayHomeText(formatLoungeTitle = ::testLoungeTitle))
        val dmRow = objectRow.copy(homeKind = "dm", homeChannelId = "dm-1", homeLabel = "artin")
        assertEquals("@artin", dmRow.displayHomeText(formatLoungeTitle = ::testLoungeTitle))
    }

    @Test
    fun agentChannelsPayloadUsesServerLoungeAgentForLegacySoftDeletedAndGoneAgents() {
        val raw =
            """
            [
              {
                "id": "ch-legacy",
                "name": "tenny-lounge",
                "type": "channel",
                "loungeAgentId": "agent-tenny",
                "loungeAgent": { "id": "agent-tenny", "name": "tenny", "displayName": " Tenny CTO " }
              },
              {
                "id": "ch-handle-only",
                "name": "_lounge-scout-ab12",
                "type": "channel",
                "loungeAgentId": "agent-scout",
                "loungeAgent": { "id": "agent-scout", "name": "scout", "displayName": "   " }
              },
              {
                "id": "ch-gone",
                "name": "old-lounge",
                "type": "channel",
                "loungeAgentId": null,
                "loungeAgent": { "id": null, "name": null, "displayName": null }
              },
              {
                "id": "ch-general",
                "name": "general",
                "type": "channel"
              }
            ]
            """.trimIndent()
        val snapshot = assertNotNull(parseSharedAgentChannels(raw, MemberId("agent-tenny")))
        val emptyMembers = SharedServerMembersState()

        val legacy = snapshot.channels[0]
        assertEquals(AgentLoungeIcon, membersAgentChannelRowIcon(legacy))
        assertEquals(
            "Tenny CTO's Lounge",
            membersAgentChannelRowTitleNow(legacy, null, "server-a", emptyMembers, ::testLoungeTitle),
        )

        val handleOnly = snapshot.channels[1]
        assertEquals(AgentLoungeIcon, membersAgentChannelRowIcon(handleOnly))
        assertEquals(
            "scout's Lounge",
            membersAgentChannelRowTitleNow(handleOnly, null, "server-a", emptyMembers, ::testLoungeTitle),
        )

        val gone = snapshot.channels[2]
        assertEquals(AgentLoungeIcon, membersAgentChannelRowIcon(gone))
        assertEquals(
            "Lounge",
            membersAgentChannelRowTitleNow(gone, null, "server-a", emptyMembers, ::testLoungeTitle),
        )

        val general = snapshot.channels[3]
        assertNull(general.loungeAgent)
        assertEquals("general", membersAgentChannelRowTitleNow(general, null, "server-a", emptyMembers, ::testLoungeTitle))
    }

    @Test
    fun activityObjectRowParsesAndFormatsServerHomeLoungeAgentWithoutLocalCache() {
        fun itemJson(homeJson: String): String =
            """
            {
              "kind": "object",
              "objectKind": "artifact",
              "objectId": "art-1",
              "home": $homeJson,
              "latestEvent": {
                "eventKind": "version",
                "reason": "following",
                "actor": { "type": "agent", "id": "agent-1", "name": "Scout" },
                "at": "2026-12-07T03:00:00.000Z"
              },
              "unreadCount": 1,
              "hasMention": false,
              "isFollowing": true,
              "lastActivityAt": "2026-12-07T03:00:00.000Z",
              "doneFrontierSeq": "10"
            }
            """.trimIndent()

        val liveItem =
            assertNotNull(
                parseActivityObjectInboxItem(
                    Json.parseToJsonElement(
                        itemJson(
                            """{ "kind": "channel", "label": "tenny-lounge", "channelId": "ch-legacy", "loungeAgent": { "id": "a-1", "name": "tenny", "displayName": "Tenny" } }"""
                        )
                    )
                )
            )
        assertEquals(
            "Tenny's Lounge",
            liveItem.activityObject?.displayHomeText(formatLoungeTitle = ::testLoungeTitle),
        )
        assertEquals(
            "Tenny's Lounge",
            liveItem.activityConversationRowModel(
                ActivityConversationListContext.Empty,
                InboxFilter.All,
                formatLoungeTitle = ::testLoungeTitle,
            ).objectLine?.home,
        )

        val goneItem =
            assertNotNull(
                parseActivityObjectInboxItem(
                    Json.parseToJsonElement(
                        itemJson(
                            """{ "kind": "channel", "label": "old-lounge", "channelId": "ch-gone", "loungeAgent": { "id": null, "name": null, "displayName": null } }"""
                        )
                    )
                )
            )
        assertEquals("Lounge", goneItem.activityObject?.displayHomeText(formatLoungeTitle = ::testLoungeTitle))

        val plainItem =
            assertNotNull(
                parseActivityObjectInboxItem(
                    Json.parseToJsonElement(
                        itemJson("""{ "kind": "channel", "label": "general", "channelId": "ch-gen" }""")
                    )
                )
            )
        assertNull(plainItem.activityObject?.homeLoungeAgent)
        assertEquals("#general", plainItem.activityObject?.displayHomeText(formatLoungeTitle = ::testLoungeTitle))
    }

    @Test
    fun artifactHomesAndDashboardConversationsFormatServerLoungeAgentAndPersistInFilters() {
        val pageJson =
            """
            {
              "rows": [
                {
                  "card": {
                    "id": "pt_live",
                    "url": "https://app.raft.build/artifacts/pt_live",
                    "title": "Plan",
                    "kind": "document",
                    "version": 1,
                    "pinned": false,
                    "latestVersion": 1,
                    "author": { "type": "agent", "id": "a-1", "name": "tenny", "displayName": "Tenny" },
                    "createdAt": "2026-12-07T03:00:00.000Z",
                    "updatedAt": "2026-12-07T03:00:00.000Z",
                    "commentCount": 0,
                    "home": {
                      "kind": "conversation",
                      "conversation": {
                        "id": "ch-1",
                        "name": "tenny-lounge",
                        "type": "channel",
                        "loungeAgent": { "id": "a-1", "name": "tenny", "displayName": "Tenny" }
                      }
                    }
                  }
                },
                {
                  "card": {
                    "id": "pt_gone",
                    "url": "https://app.raft.build/artifacts/pt_gone",
                    "title": "Old",
                    "kind": "document",
                    "version": 1,
                    "pinned": false,
                    "latestVersion": 1,
                    "author": { "type": "user", "id": "u-1", "name": "artin", "displayName": "Artin" },
                    "createdAt": "2026-12-07T03:00:00.000Z",
                    "updatedAt": "2026-12-07T03:00:00.000Z",
                    "commentCount": 0,
                    "home": {
                      "kind": "conversation",
                      "conversation": {
                        "id": "ch-2",
                        "name": "",
                        "type": "channel",
                        "loungeAgent": { "id": null, "name": null, "displayName": null }
                      }
                    }
                  }
                }
              ],
              "nextCursor": null
            }
            """.trimIndent()
        val page = assertNotNull(parseArtifactsHomePage(pageJson))
        val liveHome = page.rows[0].summary.home as ArtifactHome.Conversation
        assertEquals(ChannelLoungeAgent(id = "a-1", name = "tenny", displayName = "Tenny"), liveHome.loungeAgent)
        assertEquals(AgentLoungeIcon, artifactHomeInlineIcon(liveHome))
        assertEquals("Tenny's Lounge", artifactHomeConversationLabelNow(liveHome, "Shared channel", ::testLoungeTitle))

        val goneHome = page.rows[1].summary.home as ArtifactHome.Conversation
        assertEquals(ChannelLoungeAgent(id = null, name = null, displayName = null), goneHome.loungeAgent)
        assertTrue(ArtifactMetaPlace(goneHome).shown)
        assertEquals(AgentLoungeIcon, artifactHomeInlineIcon(goneHome))
        assertEquals("Lounge", artifactHomeConversationLabelNow(goneHome, "Shared channel", ::testLoungeTitle))

        val conversations =
            assertNotNull(
                parseArtifactsHomeConversations(
                    """
                    {
                      "conversations": [
                        {
                          "id": "ch-1",
                          "name": "_lounge-tenny-ab12",
                          "type": "channel",
                          "count": 2,
                          "updatedAt": "2026-12-07T03:00:00.000Z",
                          "loungeAgent": { "id": "a-1", "name": "tenny", "displayName": "Tenny" }
                        },
                        {
                          "id": "ch-2",
                          "name": "legacy-lounge",
                          "type": "channel",
                          "count": 1,
                          "updatedAt": "2026-12-07T03:00:00.000Z",
                          "loungeAgent": { "id": null, "name": null, "displayName": null }
                        }
                      ]
                    }
                    """.trimIndent()
                )
            )
        assertEquals("Tenny's Lounge", artifactsHomeConversationLabelNow(conversations[0], ::testLoungeTitle))
        assertEquals("Lounge", artifactsHomeConversationLabelNow(conversations[1], ::testLoungeTitle))

        // Stored Artifacts home filter preserves loungeAgent across restarts.
        val encoded =
            encodeStoredArtifactsHomeFilters(
                ArtifactsHomeFilters(place = ArtifactsHomePlace.Conversation(conversations[0])),
                atMillis = 1_700_000_000_000L,
            )
        val restored = parseStoredArtifactsHomeFilters(encoded)
        val restoredPlace = restored.place as ArtifactsHomePlace.Conversation
        assertEquals(conversations[0].loungeAgent, restoredPlace.conversation.loungeAgent)
        assertEquals("Tenny's Lounge", artifactsHomeConversationLabelNow(restoredPlace.conversation, ::testLoungeTitle))
    }

    @Test
    fun inboxRowsAndSyncUpsertsConsumeServerLoungeAgentAcrossChannelsThreadsTasksAndDms() {
        val pageJson =
            """
            {
              "items": [
                {
                  "kind": "channel",
                  "channelId": "ch-lounge",
                  "channelName": "tenny-lounge",
                  "channelType": "channel",
                  "unreadCount": 1,
                  "hasMention": false,
                  "lastMessageAt": "2026-12-07T04:00:00.000Z",
                  "loungeAgent": { "id": "agent-tenny", "name": "tenny", "displayName": " Tenny CTO " }
                },
                {
                  "kind": "thread",
                  "threadChannelId": "th-lounge",
                  "parentChannelId": "ch-lounge",
                  "parentChannelName": "_lounge-tenny-ab12",
                  "parentChannelType": "channel",
                  "parentMessageId": "msg-1",
                  "parentMessagePreview": "Discuss roadmap",
                  "unreadCount": 1,
                  "hasMention": false,
                  "lastActivityAt": "2026-12-07T04:01:00.000Z",
                  "loungeAgent": { "id": "agent-tenny", "name": "tenny", "displayName": "Tenny" }
                },
                {
                  "kind": "task",
                  "threadChannelId": "task-lounge",
                  "parentChannelId": "ch-lounge",
                  "parentChannelName": "_lounge-tenny-ab12",
                  "parentChannelType": "channel",
                  "taskId": "task-7",
                  "taskNumber": 7,
                  "taskTitle": "Ship Step 3",
                  "taskStatus": "in_progress",
                  "unreadCount": 0,
                  "hasMention": false,
                  "lastActivityAt": "2026-12-07T04:02:00.000Z",
                  "loungeAgent": { "id": "agent-tenny", "name": "tenny", "displayName": "Tenny" }
                },
                {
                  "kind": "task",
                  "threadChannelId": "task-gone",
                  "parentChannelId": "ch-gone",
                  "parentChannelName": "_lounge-ghost-0001",
                  "parentChannelType": "channel",
                  "taskId": "task-9",
                  "taskNumber": 9,
                  "taskTitle": "Old task",
                  "taskStatus": "todo",
                  "unreadCount": 0,
                  "hasMention": false,
                  "lastActivityAt": "2026-12-07T04:02:30.000Z",
                  "loungeAgent": { "id": null, "name": null, "displayName": null }
                },
                {
                  "kind": "dm",
                  "channelId": "dm-1",
                  "channelName": "tenny",
                  "channelType": "dm",
                  "unreadCount": 0,
                  "hasMention": false,
                  "lastMessageAt": "2026-12-07T04:03:00.000Z",
                  "loungeAgent": { "id": "agent-tenny", "name": "tenny", "displayName": "Tenny" }
                },
                {
                  "kind": "thread",
                  "threadChannelId": "th-dm",
                  "parentChannelId": "dm-1",
                  "parentChannelName": "tenny",
                  "parentChannelType": "dm",
                  "parentMessageId": "msg-2",
                  "parentMessagePreview": "DM thread",
                  "unreadCount": 0,
                  "hasMention": false,
                  "lastActivityAt": "2026-12-07T04:04:00.000Z",
                  "loungeAgent": { "id": "agent-tenny", "name": "tenny", "displayName": "Tenny" }
                }
              ],
              "hasMore": false
            }
            """.trimIndent()
        val snapshot = assertNotNull(parseSharedInboxSnapshot(pageJson))
        assertEquals(6, snapshot.items.size)

        // 1. Channel lounge row: normalized loungeAgent; live local store name wins over stale payload while keeping avatar,
        // and unloaded agents fall back to the payload's preferredName (slock #18506).
        val channelRow = snapshot.items[0]
        assertEquals(
            ChannelLoungeAgent(id = "agent-tenny", name = "tenny", displayName = "Tenny CTO"),
            channelRow.loungeAgent,
        )
        val unloadedChannelModel =
            channelRow.activityConversationRowModel(
                ActivityConversationListContext.Empty,
                InboxFilter.All,
                formatLoungeTitle = ::testLoungeTitle,
            )
        assertEquals("Tenny CTO", unloadedChannelModel.lounge?.agentName)
        val liveContext =
            ActivityConversationListContext(
                loungesByChannelId =
                    mapOf(
                        "ch-lounge" to
                            ActivityConversationLounge(
                                agentId = "agent-tenny",
                                agentName = "Tenny Live",
                                avatarWireValue = "https://cdn.example/tenny.png",
                            )
                    )
            )
        val channelModel = channelRow.activityConversationRowModel(liveContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle)
        assertEquals("Tenny Live", channelModel.lounge?.agentName)
        assertEquals("https://cdn.example/tenny.png", channelModel.lounge?.avatarWireValue)
        assertEquals("Tenny CTO's Lounge", channelRow.channelLabel(formatLoungeTitle = ::testLoungeTitle))
        assertEquals("Tenny CTO's Lounge", channelRow.activitySwipeConversationLabel(formatLoungeTitle = ::testLoungeTitle))

        // 2. Thread in a Lounge: empty local context still resolves Lounge via server loungeAgent.
        val threadRow = snapshot.items[1]
        val threadModel =
            threadRow.activityConversationRowModel(ActivityConversationListContext.Empty, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle)
        assertEquals("agent-tenny", threadModel.lounge?.agentId)
        assertEquals("Tenny", threadModel.lounge?.agentName)
        assertEquals("Tenny's Lounge", threadRow.channelLabel(formatLoungeTitle = ::testLoungeTitle))
        assertEquals("Tenny's Lounge", threadRow.activitySwipeConversationLabel(formatLoungeTitle = ::testLoungeTitle))

        // 3. Task conversation in a Lounge uses lounge:@agent:#N instead of #_lounge-...:#N.
        val taskRow = snapshot.items[2]
        assertEquals("lounge:@tenny:#7 Ship Step 3", taskRow.parentMessagePreview)
        val taskModel =
            taskRow.activityConversationRowModel(ActivityConversationListContext.Empty, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle)
        assertEquals("lounge:@tenny:#7", taskModel.threadChannelLabel)
        assertEquals("Tenny", taskModel.lounge?.agentName)

        // 4. Task in a Lounge whose agent row is gone never leaks #_lounge-...:#N.
        val goneTaskRow = snapshot.items[3]
        assertEquals("#9 Old task", goneTaskRow.parentMessagePreview)
        val goneTaskModel =
            goneTaskRow.activityConversationRowModel(ActivityConversationListContext.Empty, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle)
        assertEquals("#9", goneTaskModel.threadChannelLabel)
        assertEquals("", goneTaskModel.lounge?.agentName)
        assertEquals("", goneTaskModel.lounge?.agentId)
        assertEquals("Lounge", goneTaskRow.channelLabel(formatLoungeTitle = ::testLoungeTitle))

        // 5. DM rows and DM threads never carry or render loungeAgent.
        val dmRow = snapshot.items[4]
        assertNull(dmRow.loungeAgent)
        assertNull(
            dmRow.activityConversationRowModel(
                ActivityConversationListContext.Empty,
                InboxFilter.All,
                formatLoungeTitle = ::testLoungeTitle,
            ).lounge
        )
        val dmThreadRow = snapshot.items[5]
        assertNull(dmThreadRow.loungeAgent)
        assertNull(
            dmThreadRow.activityConversationRowModel(
                ActivityConversationListContext.Empty,
                InboxFilter.All,
                formatLoungeTitle = ::testLoungeTitle,
            ).lounge
        )

        // 6. sync:changes inbox_row upsert parses identically and updates a kept row on rename without dropping on older server.
        val syncUpsertJson =
            """
            {
              "kind": "channel",
              "channelId": "ch-lounge",
              "channelName": "tenny-lounge",
              "channelType": "channel",
              "unreadCount": 2,
              "hasMention": false,
              "lastMessageAt": "2026-12-07T04:05:00.000Z",
              "loungeAgent": { "id": "agent-tenny", "name": "tenny", "displayName": "Tenny Renamed" }
            }
            """.trimIndent()
        val syncRow = assertNotNull(parseSharedInboxRow(Json.parseToJsonElement(syncUpsertJson).jsonObject))
        assertEquals(ChannelLoungeAgent(id = "agent-tenny", name = "tenny", displayName = "Tenny Renamed"), syncRow.loungeAgent)
        val updatedKept = channelRow.withServedLoungeAgent(syncRow)
        assertEquals("Tenny Renamed", updatedKept.loungeAgent?.preferredName)
        val olderServerRow = syncRow.copy(loungeAgent = null)
        assertEquals(updatedKept.loungeAgent, updatedKept.withServedLoungeAgent(olderServerRow).loungeAgent)
    }

    @Test
    fun loungeAgentLiveRenamePriorityFollowsLoadedStoresAcrossActivityMembersAndArtifacts() {
        val staleKirby = ChannelLoungeAgent(id = "agent-kirby", name = "kirby", displayName = "Kirby")
        val goneWithStaleNames = ChannelLoungeAgent(id = null, name = "kirby", displayName = "Kirby")

        // 1. Helper contract: live store wins when id != null; unloaded falls back to payload; id == null stays null.
        assertEquals("Nova", staleKirby.resolveLiveDisplayName { id -> if (id == "agent-kirby") "Nova" else null })
        assertEquals("Kirby", staleKirby.resolveLiveDisplayName { null })
        assertNull(goneWithStaleNames.resolveLiveDisplayName { "Nova" })

        // 2. Activity channel, thread, task, and object rows follow live store renames without holding the Lounge channel.
        val liveContext =
            ActivityConversationListContext(
                liveAgentNamesById = mapOf("agent-kirby" to "Nova"),
            )
        val channelRow =
            InboxItem(
                key = "ch:not-held",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ch-not-held"),
                channelName = "_lounge-kirby-ab12",
                loungeAgent = staleKirby,
            )
        val threadRow =
            InboxItem(
                key = "th:not-held",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("th-not-held"),
                channelName = "_lounge-kirby-ab12",
                parentChannelId = ChannelId("ch-not-held"),
                parentChannelName = "_lounge-kirby-ab12",
                parentMessagePreview = "Roadmap",
                loungeAgent = staleKirby,
            )
        val objectRow =
            InboxItem(
                key = "obj:not-held",
                kind = InboxItemKind.Object,
                channelId = ChannelId("ch-not-held"),
                channelName = "_lounge-kirby-ab12",
                activityObject =
                    ActivityObjectRow(
                        title = "Spec",
                        homeKind = "channel",
                        homeChannelId = "ch-not-held",
                        homeLabel = "_lounge-kirby-ab12",
                        homeLoungeAgent = staleKirby,
                        actorType = "agent",
                        actorId = "agent-kirby",
                        actorName = "Kirby",
                        eventKind = "version",
                    ),
            )

        // Unloaded agent: payload's preferredName renders.
        assertEquals(
            "Kirby",
            channelRow.activityConversationRowModel(ActivityConversationListContext.Empty, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).lounge?.agentName,
        )
        assertEquals(
            "Kirby's Lounge",
            threadRow.activityConversationRowModel(ActivityConversationListContext.Empty, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).threadChannelLabel,
        )
        assertEquals(
            "Kirby's Lounge",
            objectRow.activityConversationRowModel(ActivityConversationListContext.Empty, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).objectLine?.home,
        )

        // Loaded renamed agent in liveAgentNamesById (even though Lounge channel itself is not in loungesByChannelId): Nova wins.
        assertEquals(
            "Nova",
            channelRow.activityConversationRowModel(liveContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).lounge?.agentName,
        )
        assertEquals(
            "Nova's Lounge",
            threadRow.activityConversationRowModel(liveContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).threadChannelLabel,
        )
        assertEquals(
            "Nova's Lounge",
            objectRow.activityConversationRowModel(liveContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).objectLine?.home,
        )
        assertEquals(
            "Nova's Lounge",
            channelRow.channelLabel(formatLoungeTitle = ::testLoungeTitle, liveAgentNamesById = liveContext.liveAgentNamesById),
        )
        assertEquals(
            "Nova's Lounge",
            threadRow.activitySwipeConversationLabel(
                formatLoungeTitle = ::testLoungeTitle,
                senderProfiles = mapOf("agent-kirby" to SharedActivitySenderProfile(displayName = "Nova")),
            ),
        )

        // Gone agent (id == null) always stays bare Lounge even if stale names or live map exist.
        val goneChannelRow = channelRow.copy(loungeAgent = goneWithStaleNames)
        val goneObjectRow =
            objectRow.copy(activityObject = objectRow.activityObject?.copy(homeLoungeAgent = goneWithStaleNames))
        assertEquals(
            "",
            goneChannelRow.activityConversationRowModel(liveContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).lounge?.agentName,
        )
        assertEquals(
            "Lounge",
            goneObjectRow.activityConversationRowModel(liveContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).objectLine?.home,
        )
        assertEquals(
            "Lounge",
            goneChannelRow.channelLabel(formatLoungeTitle = ::testLoungeTitle, liveAgentNamesById = liveContext.liveAgentNamesById),
        )

        // Blank fromContext.agentName does not short-circuit live fallback to RaftAgentLounges.
        RaftAgentLounges.rememberRow(
            serverId = "server-a",
            row =
                HomeChannelRow(
                    threadId = ThreadId("ch-other-known"),
                    channelId = ChannelId("ch-other-known"),
                    name = "_lounge-kirby-ab12",
                    loungeAgentId = "agent-kirby",
                ),
            agentName = "Nova Registry",
        )
        val blankContext =
            ActivityConversationListContext(
                loungesByChannelId =
                    mapOf(
                        "ch-not-held" to ActivityConversationLounge(agentId = "agent-kirby", agentName = ""),
                    ),
            )
        assertEquals(
            "Nova Registry",
            channelRow.activityConversationRowModel(blankContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).lounge?.agentName,
        )
        assertEquals(
            "Nova Registry's Lounge",
            objectRow.activityConversationRowModel(blankContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle).objectLine?.home,
        )
        RaftAgentLounges.clear()

        // Task conversation row: live rename updates lounge.agentName while keeping handle ref; gone agent with stale names strips @handle.
        val taskSnapshot =
            assertNotNull(
                parseSharedInboxSnapshot(
                    """
                    {
                      "items": [
                        {
                          "kind": "task",
                          "threadChannelId": "task-live",
                          "parentChannelId": "ch-not-held",
                          "parentChannelName": "_lounge-kirby-ab12",
                          "parentChannelType": "channel",
                          "taskId": "task-7",
                          "taskNumber": 7,
                          "taskTitle": "Ship parity",
                          "taskStatus": "in_progress",
                          "unreadCount": 0,
                          "hasMention": false,
                          "lastActivityAt": "2026-12-07T04:02:00.000Z",
                          "loungeAgent": { "id": "agent-kirby", "name": "kirby", "displayName": "Kirby" }
                        },
                        {
                          "kind": "task",
                          "threadChannelId": "task-gone-stale",
                          "parentChannelId": "ch-gone",
                          "parentChannelName": "_lounge-kirby-ab12",
                          "parentChannelType": "channel",
                          "taskId": "task-8",
                          "taskNumber": 8,
                          "taskTitle": "Gone task",
                          "taskStatus": "todo",
                          "unreadCount": 0,
                          "hasMention": false,
                          "lastActivityAt": "2026-12-07T04:02:30.000Z",
                          "loungeAgent": { "id": null, "name": "kirby", "displayName": "Kirby" }
                        }
                      ],
                      "hasMore": false
                    }
                    """.trimIndent(),
                )
            )
        val liveTaskModel =
            taskSnapshot.items[0].activityConversationRowModel(liveContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle)
        assertEquals("Nova", liveTaskModel.lounge?.agentName)
        assertEquals("lounge:@kirby:#7", liveTaskModel.threadChannelLabel)

        val goneStaleTaskRow = taskSnapshot.items[1]
        assertEquals("#8 Gone task", goneStaleTaskRow.parentMessagePreview)
        val goneStaleTaskModel =
            goneStaleTaskRow.activityConversationRowModel(liveContext, InboxFilter.All, formatLoungeTitle = ::testLoungeTitle)
        assertEquals("#8", goneStaleTaskModel.threadChannelLabel)
        assertEquals("", goneStaleTaskModel.lounge?.agentName)

        // 3. Members agent profile channel rows prefer live serverMembersState over stale payload loungeAgent.
        val serverId = "server-a"
        val renamedMembersState =
            SharedServerMembersState(
                entriesByServerId =
                    mapOf(
                        serverId to
                            SharedServerMembersEntry(
                                serverId = serverId,
                                members =
                                    listOf(
                                        MemberProfile(
                                            id = MemberId("agent-kirby"),
                                            displayName = "Nova",
                                            handle = "kirby",
                                            kind = MemberKind.Agent,
                                            serverId = ServerId(serverId),
                                        )
                                    ),
                            )
                    )
            )
        val memberChannel =
            AgentChannelSummary(
                id = "ch-not-held",
                name = "_lounge-kirby-ab12",
                loungeAgentId = "agent-kirby",
                loungeAgent = staleKirby,
            )
        assertEquals(
            "Nova's Lounge",
            membersAgentChannelRowTitleNow(memberChannel, null, serverId, renamedMembersState, ::testLoungeTitle),
        )
        assertEquals(
            "Kirby's Lounge",
            membersAgentChannelRowTitleNow(memberChannel, null, serverId, SharedServerMembersState(), ::testLoungeTitle),
        )
        assertEquals(
            "Lounge",
            membersAgentChannelRowTitleNow(
                memberChannel.copy(loungeAgentId = null, loungeAgent = goneWithStaleNames),
                null,
                serverId,
                renamedMembersState,
                ::testLoungeTitle,
            ),
        )

        // 4. Artifacts home and conversation filter labels follow live agent renames.
        val artifactHome =
            ArtifactHome.Conversation(
                name = "_lounge-kirby-ab12",
                dm = false,
                private = false,
                loungeAgent = staleKirby,
            )
        assertEquals(
            "Nova's Lounge",
            artifactHomeConversationLabelNow(
                home = artifactHome,
                sharedChannelLabel = "Shared channel",
                formatLoungeTitle = ::testLoungeTitle,
                resolveLiveAgentName = { id -> if (id == "agent-kirby") "Nova" else null },
            ),
        )
        assertEquals(
            "Kirby's Lounge",
            artifactHomeConversationLabelNow(
                home = artifactHome,
                sharedChannelLabel = "Shared channel",
                formatLoungeTitle = ::testLoungeTitle,
            ),
        )
        assertEquals(
            "Lounge",
            artifactHomeConversationLabelNow(
                home = artifactHome.copy(loungeAgent = goneWithStaleNames),
                sharedChannelLabel = "Shared channel",
                formatLoungeTitle = ::testLoungeTitle,
                resolveLiveAgentName = { "Nova" },
            ),
        )
        val dashboardConversation =
            build.raft.app.data.ArtifactsHomeConversation(
                id = "ch-not-held",
                name = "_lounge-kirby-ab12",
                type = "channel",
                count = 1,
                loungeAgent = staleKirby,
            )
        assertEquals(
            "Nova's Lounge",
            artifactsHomeConversationLabelNow(
                conversation = dashboardConversation,
                formatLoungeTitle = ::testLoungeTitle,
                resolveLiveAgentName = { id -> if (id == "agent-kirby") "Nova" else null },
            ),
        )
        assertEquals(
            "Lounge",
            artifactsHomeConversationLabelNow(
                conversation = dashboardConversation.copy(loungeAgent = goneWithStaleNames),
                formatLoungeTitle = ::testLoungeTitle,
                resolveLiveAgentName = { "Nova" },
            ),
        )
    }
}
