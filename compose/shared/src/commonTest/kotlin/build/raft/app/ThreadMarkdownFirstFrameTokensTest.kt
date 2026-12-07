package build.raft.app

import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.markdown.MarkdownInlineTokenKind
import build.raft.app.markdown.MarkdownInlineTokenPlan
import build.raft.app.markdown.RaftMarkdownInlineTokenPlanner
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.ThreadRepliesReadModel
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.isKnownThreadMarkdownTag
import build.raft.app.thread.resolveThreadMarkdownTagDisplayLabel
import build.raft.app.thread.threadInlineReplyParticipantsById
import build.raft.app.thread.threadInlineReplySenderIds
import build.raft.app.thread.threadMarkdownMentionDisplayLabels
import build.raft.app.thread.threadMembersProjection
import build.raft.app.thread.toKnownMarkdownChannelNameSet
import build.raft.app.thread.toKnownMarkdownDirectMessagePeerNameSet
import build.raft.app.thread.toKnownMarkdownMentionNameSet
import build.raft.app.thread.toMarkdownLoungeRefAgents
import build.raft.app.thread.withThreadMembersProjection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * artin 11-03 (Compose 版, 「at 渲染成真实 at 这些也会影响」): in the recording a task conversation's
 * first content frame painted `@artin` as plain text, and a few frames later as a mention chip,
 * re-laying the rows out. The member directory was keyed on the session's server, which the page
 * captures a few frames after composing, so the first frames had no members. Here the inline
 * token plan a body gets on its first frame (directory already in memory, rows on screen, Home
 * snapshot) must be the plan it keeps once the canonical member/channel data arrives, so a chip
 * never pops in and its label never changes size.
 */
class ThreadMarkdownFirstFrameTokensTest {
    private val serverId = ServerId("srv-1")
    private val artin =
        MemberProfile(id = MemberId("u-artin"), displayName = "artin", handle = "artin", kind = MemberKind.Human, presence = Presence.Active)
    private val body = "@artin 好，按 1 做 #proj-raft-ui"

    @Test
    fun aMentionIsAChipWithItsNameOnTheFirstFrameFromTheDirectoryInMemory() {
        // First frame: the route payload has no members yet; the server directory is in memory.
        val firstFrame =
            RaftThreadScreenPayload(status = "loading").projected(
                SharedServerMembersEntry(serverId = serverId.value, members = listOf(artin))
            )
        // Later: the canonical refresh brings the channel's members.
        val resolved =
            RaftThreadScreenPayload(
                status = "content",
                members = listOf(RaftThreadMemberItem(id = "u-artin", displayName = "artin", handle = "artin"))
            ).projected(SharedServerMembersEntry(serverId = serverId.value, members = listOf(artin)))

        val first = plan(firstFrame)
        assertEquals(1, first.tokens.count { it.kind == MarkdownInlineTokenKind.UserMention }, "the mention is a chip on frame 1")
        assertEquals(first.tokens, plan(resolved).tokens)
    }

    @Test
    fun lazyMemberCandidatesSkipServerConversionWhileDirectServerMembersResolveMentionsAndLoungeAgents() {
        val agent =
            MemberProfile(
                id = MemberId("agent-lagoon"),
                displayName = "Lagoon",
                handle = "lagoon",
                kind = MemberKind.Agent,
                presence = Presence.Active,
                serverId = serverId,
            )
        val entry = SharedServerMembersEntry(serverId = serverId.value, members = listOf(artin, agent))
        val projection =
            threadMembersProjection(
                basePayload = RaftThreadScreenPayload(status = "content"),
                channelMembersSlice = SharedServerChannelMembersSlice(serverId = serverId.value, channelId = "c1"),
                serverMembersEntry = entry,
                serverId = serverId,
                includeMemberCandidates = false,
            )
        assertTrue(projection.memberCandidates.isEmpty())

        val payload = RaftThreadScreenPayload(status = "content").withThreadMembersProjection(projection)
        val knownMentions = payload.toKnownMarkdownMentionNameSet(serverMembers = entry.members)
        assertTrue("artin" in knownMentions)
        val labels = threadMarkdownMentionDisplayLabels(payload.members, payload.memberCandidates, entry.members)
        val tokenPlan =
            RaftMarkdownInlineTokenPlanner().plan(
                content = body,
                isTagValid = { tag -> tag.isKnownThreadMarkdownTag(emptySet(), knownMentions, emptySet()) },
                resolveTagLabel = { tag -> resolveThreadMarkdownTagDisplayLabel(tag, labels) },
            )
        assertEquals(1, tokenPlan.tokens.count { it.kind == MarkdownInlineTokenKind.UserMention })

        val loungeAgents = payload.toMarkdownLoungeRefAgents(serverMembers = entry.members, viewerServerId = serverId.value)
        assertEquals(listOf("agent-lagoon"), loungeAgents.map { it.id })
    }

    @Test
    fun inlineReplyParticipantsIndexOnlyActiveReplySendersAndSkipWhenNoneExist() {
        val plainMessage = RaftThreadMessageItem(id = "m-1", authorId = "u-1", authorName = "Alice")
        assertTrue(threadInlineReplySenderIds(listOf(plainMessage), originMessage = null).isEmpty())

        val messageWithReply =
            RaftThreadMessageItem(
                id = "m-2",
                authorId = "u-1",
                authorName = "Alice",
                inlineReplies =
                    ThreadRepliesReadModel(
                        replies =
                            listOf(
                                ReplyPreview(
                                    messageId = "r-1",
                                    seq = 2L,
                                    content = "hi",
                                    senderId = artin.id.value,
                                    senderType = "user",
                                    senderName = "artin",
                                    createdAt = "2026-12-07T00:00:00Z",
                                )
                            ),
                        replyCount = 1,
                        snapshotSeq = 2L,
                    ),
            )
        val senderIds = threadInlineReplySenderIds(listOf(plainMessage, messageWithReply), originMessage = null)
        assertEquals(setOf(artin.id.value), senderIds)
        val participants =
            threadInlineReplyParticipantsById(
                senderIds = senderIds,
                members = listOf(RaftThreadMemberItem(id = "u-unused", displayName = "Unused", handle = "unused")),
                memberCandidates = emptyList(),
                serverMembers = listOf(artin),
            )
        assertEquals(setOf(artin.id.value), participants.keys)
        assertEquals("artin", participants.getValue(artin.id.value).displayName)
    }

    private fun RaftThreadScreenPayload.projected(entry: SharedServerMembersEntry): RaftThreadScreenPayload =
        withThreadMembersProjection(
            threadMembersProjection(
                basePayload = this,
                channelMembersSlice = SharedServerChannelMembersSlice(serverId = serverId.value, channelId = "c1"),
                serverMembersEntry = entry,
                serverId = serverId
            )
        )

    /** The plan ThreadPage gives [body] for [payload]'s known names and labels. */
    private fun plan(payload: RaftThreadScreenPayload): MarkdownInlineTokenPlan {
        val knownChannels = payload.knownMarkdownChannelNames.toKnownMarkdownChannelNameSet()
        val knownMentions = payload.toKnownMarkdownMentionNameSet()
        val knownPeers = payload.toKnownMarkdownDirectMessagePeerNameSet()
        val labels = threadMarkdownMentionDisplayLabels(payload.members, payload.memberCandidates)
        return RaftMarkdownInlineTokenPlanner().plan(
            content = body,
            isTagValid = { tag -> tag.isKnownThreadMarkdownTag(knownChannels, knownMentions, knownPeers) },
            resolveTagLabel = { tag -> resolveThreadMarkdownTagDisplayLabel(tag, labels) }
        )
    }
}
