package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadActivityOpenSeedSource
import build.raft.app.thread.ThreadAuthorTapAction
import build.raft.app.thread.activitySeedAuthorName
import build.raft.app.thread.isExternalThreadAuthor
import build.raft.app.thread.isRetracted
import build.raft.app.thread.isSystemMessage
import build.raft.app.thread.key
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.thread.threadActivityOpenSeedMessages
import build.raft.app.thread.threadAuthorTapAction
import build.raft.app.thread.threadOlderMessagesStatusSpec
import build.raft.app.thread.withActivityOpenSeed
import build.raft.app.thread.withDurableTimelineOverlay
import build.raft.app.data.InboxItem
import build.raft.app.data.parseSharedInboxRow
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.resolveThreadRouteIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Task #80 (artin, 1.15.5 on Android): the rows a page opened from Activity shows before its load
 * answers. A human sender showed as a raw id ("when it's a person it shows the ID, not the name"),
 * and "@Jasper joined this channel." showed as a chat message from "system" with an "S" face.
 */
class ThreadActivityOpenSeedIdentityTest {
    @Test
    fun aSeedAuthorIsTheBestKnownNameNeverTheRawId() {
        // The member directory first, then Activity's own sender names, then what the row carried.
        assertEquals("Artin", activitySeedAuthorName("u1", mapOf("u1" to "Artin"), mapOf("u1" to "artin-old"), listOf("row name")))
        assertEquals("artin", activitySeedAuthorName("u1", emptyMap(), mapOf("u1" to "artin"), listOf("row name")))
        assertEquals("row name", activitySeedAuthorName("u1", emptyMap(), emptyMap(), listOf(null, " ", "row name")))
        // A carried name that is only the id is no name; with nothing known the name is blank (the row
        // shows its neutral "Unknown"), never the id.
        assertEquals("", activitySeedAuthorName("u1", emptyMap(), emptyMap(), listOf("u1", null)))
        assertEquals("", activitySeedAuthorName("u1", mapOf("u1" to "u1"), emptyMap(), emptyList()))
    }

    @Test
    fun aMembershipNoteIsASystemRowLikeTheWeb() {
        // The server stores "@Jasper joined this channel." as sender type `user`, sender id `system`,
        // message type `system`; the Activity row keeps only the sender type and id.
        val row =
            InboxItem(
                key = "channel-proj-mobile",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("channel-1"),
                channelName = "proj-mobile",
                lastMessageId = MessageId("sys-1"),
                lastMessagePreview = "@Jasper joined this channel.",
                lastMessageAt = "2026-10-24T07:13:00Z",
                lastMessageSenderId = "system",
                lastMessageSenderName = null,
                lastMessageSenderKind = MemberKind.Human,
            )
        val seeded = seed(source(row), channelRoute()).single()
        assertTrue(seeded.isSystemMessage(), "rendered by the system row, not as a chat message")
        assertEquals("system", seeded.authorKind)
        assertEquals("System", seeded.authorName)
        assertFalse(seeded.isOwn)
        assertEquals(null, seeded.avatarWireValue)

        // A system-kind sender too, and a reply window entry from the system sender.
        val kindRow = row.copy(lastMessageSenderId = "system-x", lastMessageSenderKind = MemberKind.System)
        assertTrue(seed(source(kindRow), channelRoute()).single().isSystemMessage())
        val systemReply =
            threadRow(senderId = "u-jasper", senderKind = MemberKind.Human).copy(
                latestActivityMessageId = null,
                latestReplies = listOf(reply("r-sys", senderId = "system", senderType = "user", name = "User")),
            )
        val replySeed = seed(source(systemReply), replyRoute()).single()
        assertTrue(replySeed.isSystemMessage())
        assertEquals("System", replySeed.authorName)

        // Positive control: a person's message stays a chat row.
        val human = row.copy(lastMessageSenderId = "u-jasper", lastMessageSenderName = "Jasper")
        val chat = seed(source(human), channelRoute()).single()
        assertFalse(chat.isSystemMessage())
        assertEquals("Jasper", chat.authorName)
    }

    @Test
    fun aStandInWhoseLoadIsRunningSaysOlderMessagesAreLoading() {
        val loading = requireNotNull(threadOlderMessagesStatusSpec(canLoadMoreBefore = false, durableLastKnown = true, mainLoadFailed = false))
        assertEquals(Res.string.thread_state_loading_older.desc(), loading.label)
        assertTrue(loading.loading)
        // Only a failed load makes "not available offline" true.
        val offline = requireNotNull(threadOlderMessagesStatusSpec(canLoadMoreBefore = false, durableLastKnown = true, mainLoadFailed = true))
        assertEquals(Res.string.thread_offline_older_unavailable.desc(), offline.label)
        assertFalse(offline.loading)
        // A canonical frame, and a stand-in that reaches the start, are unchanged.
        assertFalse(requireNotNull(threadOlderMessagesStatusSpec(canLoadMoreBefore = false)).loading)
        assertEquals(
            Res.string.thread_state_beginning_conversation.desc(),
            threadOlderMessagesStatusSpec(canLoadMoreBefore = false, durableLastKnown = true, durableReachedOldest = true)?.label,
        )
        // The seeded first frame itself (the Activity row's message, its load running).
        val seeded =
            channelRoute().copy(status = "loading").withActivityOpenSeed(
                listOf(RaftThreadMessageItem(id = "m1", authorId = "u1", authorName = "Artin", body = "hi", timestampLabel = "2026-10-24T07:13:00Z"))
            )
        assertTrue(requireNotNull(threadOlderMessagesStatusSpec(seeded)).loading)
        assertFalse(requireNotNull(threadOlderMessagesStatusSpec(seeded.copy(mainLoadFailed = true))).loading)
    }

    @Test
    fun aRetractedLatestMessageSeedsAsRetracted() {
        // RFC 077 PR 2b: the row's `latestRetracted` (messageService.ts `withLatestMessageFacts`) names
        // the thread row's latest reply; its reply-window entry and its row copy both seed retracted,
        // another reply in the window does not.
        val thread =
            threadRow(senderId = "u-jasper", senderKind = MemberKind.Human).copy(
                latestRetracted = true,
                latestReplies = listOf(reply("r8", "u-jasper", "user", "Jasper"), reply("r9", "u-jasper", "user", "Jasper")),
            )
        val seeded = seed(source(thread), replyRoute()).associateBy { it.id }
        assertTrue(seeded.getValue("r9").isRetracted, "the latest reply")
        assertFalse(seeded.getValue("r8").isRetracted, "another reply")
        assertFalse(seed(source(thread.copy(latestRetracted = false)), replyRoute()).any { it.isRetracted })

        // A channel row names its `lastMessageId`.
        val channel =
            InboxItem(
                key = "channel-proj-mobile",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("channel-1"),
                channelName = "proj-mobile",
                lastMessageId = MessageId("m1"),
                lastMessagePreview = "This message was retracted by its sender.",
                lastMessageAt = "2026-10-24T07:13:00Z",
                lastMessageSenderId = "u-jasper",
                lastMessageSenderKind = MemberKind.Human,
                latestRetracted = true,
            )
        assertTrue(seed(source(channel), channelRoute()).single().isRetracted)
    }

    @Test
    fun activityOpenSeedEnrichesExistingPreviewStubMissingAuthorMetadata() {
        val blankStub =
            RaftThreadMessageItem(
                id = "m-reply-1",
                authorId = "u-lagoon",
                authorName = "",
                authorHandle = "",
                authorKind = "human",
                body = "Reply preview",
                timestampLabel = "2026-12-05T06:50:00Z",
                activityPreviewSeed = true,
            )
        val namedSeed =
            RaftThreadMessageItem(
                id = "m-reply-1",
                authorId = "u-lagoon",
                authorName = "Lagoon",
                authorHandle = "Lagoon",
                authorKind = "agent",
                avatarWireValue = "pixel:lagoon",
                seq = 12L,
                body = "Reply preview",
                timestampLabel = "2026-12-05T06:50:00Z",
                activityPreviewSeed = true,
            )
        val merged =
            replyRoute().copy(status = "content", messages = listOf(blankStub))
                .withActivityOpenSeed(listOf(namedSeed))
        val item = merged.messages.single()
        assertEquals("Lagoon", item.authorName)
        assertEquals("agent", item.authorKind)
        assertEquals("pixel:lagoon", item.avatarWireValue)
        assertEquals(12L, item.seq)
    }

    @Test
    fun durableTimelineOverlayMergesSparseUnprovenLooseTailWithoutCollapsingHistory() {
        // Reproduces Hands f8ac7fc2: Frame 1 holds 35 memory messages (seq 1..35); SQLite returns
        // a 1-message unproven loose realtime island at seq 40 (durableReachedOldest=false,
        // durableHasOlderStored=false). Overlay MUST merge into 36 messages instead of collapsing
        // 35 -> 1 -> 30.
        val existingMessages =
            (1L..35L).map { seq ->
                RaftThreadMessageItem(
                    id = "m-$seq",
                    seq = seq,
                    authorId = "u-a",
                    authorName = "Artin",
                    body = "Message $seq",
                    timestampLabel = "2026-12-05T06:00:${seq.toString().padStart(2, '0')}Z",
                )
            }
        val livePayload =
            replyRoute().copy(
                status = "content",
                messages = existingMessages,
                canLoadMoreBefore = true,
                durableReachedOldest = false,
            )
        val looseDurable =
            replyRoute().copy(
                status = "content",
                durableLastKnown = true,
                durableReachedOldest = false,
                durableHasOlderStored = false,
                canLoadMoreBefore = true,
                messages = listOf(
                    RaftThreadMessageItem(
                        id = "m-40",
                        seq = 40L,
                        authorId = "u-b",
                        authorName = "Tenny",
                        body = "Loose realtime reply",
                        timestampLabel = "2026-12-05T06:01:00Z",
                    ),
                ),
            )

        val merged = livePayload.withDurableTimelineOverlay(looseDurable)
        assertEquals(36, merged.messages.size)
        assertEquals((1L..35L).toList() + 40L, merged.messages.map { it.seq })
        assertTrue(merged.canLoadMoreBefore)
        assertFalse(merged.durableHasOlderStored)

        // When livePayload already carried an Activity preview stub for m-40, overlay upgrades m-40
        // to canonical while retaining all 35 older messages.
        val liveWithSeed =
            livePayload.copy(
                messages = existingMessages + RaftThreadMessageItem(
                    id = "m-40",
                    seq = 40L,
                    authorId = "u-b",
                    authorName = "",
                    body = "Loose realtime reply",
                    timestampLabel = "2026-12-05T06:01:00Z",
                    activityPreviewSeed = true,
                ),
            )
        val upgraded = liveWithSeed.withDurableTimelineOverlay(looseDurable)
        assertEquals(36, upgraded.messages.size)
        assertFalse(upgraded.messages.last().activityPreviewSeed)
        assertEquals("Tenny", upgraded.messages.last().authorName)

        // Strictly older disjoint historical jump STILL replaces the timeline cleanly.
        val newerLive =
            replyRoute().copy(
                status = "content",
                messages = (90L..120L).map { seq ->
                    RaftThreadMessageItem(
                        id = "m-$seq",
                        seq = seq,
                        authorId = "u-a",
                        authorName = "Artin",
                        body = "Recent $seq",
                        timestampLabel = "2026-12-05T06:02:00Z",
                    )
                },
            )
        val olderJump =
            replyRoute().copy(
                status = "content",
                durableLastKnown = true,
                durableReachedOldest = false,
                durableHasOlderStored = false,
                messages = listOf(
                    RaftThreadMessageItem(
                        id = "m-15",
                        seq = 15L,
                        authorId = "u-a",
                        authorName = "Artin",
                        body = "Historical anchor",
                        timestampLabel = "2026-12-05T05:00:00Z",
                    ),
                ),
            )
        val jumped = newerLive.withDurableTimelineOverlay(olderJump)
        assertEquals(listOf("m-15"), jumped.messages.map { it.id })
    }

    @Test
    fun slackBridgedThreadRepliesFromActivitySeedImmediatelyOnFrameOne() {
        // #proj-mobile:#82: Slack-bridged replies arrive in Activity's `latestReplies` with
        // `senderType = "external_projection"` (and external apps as `third_party_app`). Dropping
        // them left the thread timeline blank until the canonical HTTP fetch returned.
        val diagnostics = mutableListOf<String>()
        val rawInboxRow =
            Json.parseToJsonElement(
                """
                {
                  "kind": "thread",
                  "channelId": "thread-1",
                  "channelName": "slack-ops",
                  "threadChannelId": "thread-1",
                  "parentChannelId": "channel-1",
                  "parentMessageId": "p1",
                  "parentMessagePreview": "Slack root post",
                  "parentMessageSenderId": "ext-root-1",
                  "parentMessageSenderType": "external_projection",
                  "latestActivityMessageId": "r-slack-2",
                  "latestActivityPreview": "Second reply from Slack",
                  "lastActivityAt": "2026-12-17T06:02:00Z",
                  "latestActivitySenderId": "",
                  "latestActivitySenderName": "Bob (Slack)",
                  "latestActivitySenderType": "external_projection",
                  "replyCount": 2,
                  "latestReplies": [
                    {
                      "messageId": "r-slack-1",
                      "seq": 10,
                      "preview": "First reply from Slack",
                      "senderId": "ext-u1",
                      "senderType": "external_projection",
                      "senderName": "Alice",
                      "senderDisplayName": "Alice (Slack)",
                      "senderAvatarUrl": "https://cdn.example/alice.png",
                      "createdAt": "2026-12-17T06:01:00Z"
                    },
                    {
                      "messageId": "r-slack-2",
                      "seq": 11,
                      "preview": "Second reply from Slack",
                      "senderId": "",
                      "senderType": "external_projection",
                      "senderName": "Bob (Slack)",
                      "createdAt": "2026-12-17T06:02:00Z"
                    },
                    {
                      "messageId": "r-app-3",
                      "seq": 12,
                      "preview": "Alert from PagerDuty",
                      "senderId": "u-a",
                      "senderType": "third_party_app",
                      "senderName": "PagerDuty",
                      "createdAt": "2026-12-17T06:03:00Z"
                    }
                  ]
                }
                """.trimIndent()
            ).jsonObject

        val parsed = requireNotNull(parseSharedInboxRow(rawInboxRow, diagnostics::add))
        assertTrue(diagnostics.isEmpty(), "external_projection must not log unknown-type diagnostics: $diagnostics")
        assertEquals(MemberKind.External, parsed.parentMessageSenderKind)
        assertEquals(MemberKind.External, parsed.latestActivitySenderKind)
        assertEquals(listOf("r-slack-1", "r-slack-2", "r-app-3"), parsed.latestReplies.map { it.messageId })

        // Even when Raft member/activity name tables contain a colliding id (or blank key), external
        // replies keep their carried external display name and never get marked `isOwn = true`.
        val seeded =
            seed(
                source(parsed, senderNames = mapOf("ext-u1" to "Wrong Raft User", "u-a" to "Me", "" to "Blank Collision")),
                replyRoute(),
                memberNames = mapOf("ext-u1" to "Wrong Member", "u-a" to "Artin", "" to "Blank Member"),
            )
        assertEquals(listOf("r-slack-1", "r-slack-2", "r-app-3"), seeded.map { it.id })
        assertEquals("external", seeded[0].authorKind)
        assertEquals("Alice (Slack)", seeded[0].authorName)
        assertEquals("https://cdn.example/alice.png", seeded[0].avatarWireValue)
        assertFalse(seeded[0].isOwn)
        assertTrue(seeded[0].isExternalThreadAuthor())
        assertEquals(ThreadAuthorTapAction.ExternalHint, seeded[0].threadAuthorTapAction())

        // Blank external senderId stays empty (never a synthetic id) so canonical merge hydrates cleanly.
        assertEquals("external", seeded[1].authorKind)
        assertEquals("", seeded[1].authorId)
        assertEquals("Bob (Slack)", seeded[1].authorName)
        assertFalse(seeded[1].isOwn)
        assertTrue(seeded[1].isExternalThreadAuthor())
        assertEquals(ThreadAuthorTapAction.ExternalHint, seeded[1].threadAuthorTapAction())

        // Third-party app replies parsed through InboxParser also seed as external, keeping carried name.
        assertEquals("external", seeded[2].authorKind)
        assertEquals("PagerDuty", seeded[2].authorName)
        assertFalse(seeded[2].isOwn)

        // External latest-activity row whose senderId collides with principalId also stays external & not own.
        val externalLatestRow =
            threadRow(senderId = "u-a", senderKind = MemberKind.External).copy(
                latestActivitySenderName = "Slack App",
                latestReplies = emptyList(),
            )
        val latestSeed = seed(source(externalLatestRow), replyRoute(), memberNames = mapOf("u-a" to "Artin")).single()
        assertEquals("external", latestSeed.authorKind)
        assertEquals("Slack App", latestSeed.authorName)
        assertFalse(latestSeed.isOwn)
    }

    private fun seed(
        source: ThreadActivityOpenSeedSource,
        route: RaftThreadScreenPayload,
        memberNames: Map<String, String> = emptyMap(),
    ): List<RaftThreadMessageItem> =
        threadActivityOpenSeedMessages(
            source,
            route.resolveThreadRouteIdentity(),
            serverId = "server-1",
            principalId = "u-a",
            memberNames = memberNames,
        )

    private fun source(vararg items: InboxItem, senderNames: Map<String, String> = emptyMap()) =
        ThreadActivityOpenSeedSource(ownerServerId = "server-1", ownerUserId = "u-a", items = items.toList(), senderNames = senderNames)

    private fun threadRow(senderId: String, senderKind: MemberKind) =
        InboxItem(
            key = "thread-row",
            kind = InboxItemKind.Thread,
            channelId = ChannelId("thread-1"),
            channelName = "proj-mobile",
            threadChannelId = ChannelId("thread-1"),
            parentChannelId = ChannelId("channel-1"),
            parentMessageId = MessageId("p1"),
            latestActivityMessageId = MessageId("r9"),
            latestActivityPreview = "on it",
            latestActivityAt = "2026-10-24T07:20:00Z",
            latestActivitySenderId = senderId,
            latestActivitySenderName = null,
            latestActivitySenderKind = senderKind,
        )

    private fun reply(id: String, senderId: String, senderType: String, name: String) =
        ReplyPreview(
            messageId = id,
            seq = 3,
            content = "reply $id",
            senderId = senderId,
            senderType = senderType,
            senderName = name,
            createdAt = "2026-10-24T07:21:00Z",
        )

    private fun channelRoute() =
        RaftThreadScreenPayload(
            instanceId = "shared-shell-thread-channel-1",
            title = "proj-mobile",
            surfaceKind = RaftThreadSurfaceKind.Channel,
            sourceThreadId = "channel-1",
            status = "loading",
        )

    private fun replyRoute() =
        RaftThreadScreenPayload(
            instanceId = "shared-shell-reply-thread-1",
            surfaceKind = RaftThreadSurfaceKind.ReplyThread,
            sourceThreadId = "thread-1",
            streamChannelId = "thread-1",
            parentChannelId = "channel-1",
            parentMessageId = "p1",
            status = "loading",
        )
}
