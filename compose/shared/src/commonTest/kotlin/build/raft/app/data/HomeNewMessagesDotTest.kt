package build.raft.app.data

import build.raft.app.homeChannelRowMarks
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.settings.SharedHomeConversationRowProjector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unread contract R10 end to end on the app side: the unread summary's `hasNew` for a channel the
 * person has not joined reaches its Home row as the quiet new dot, and a read of the row clears it
 * (web `newFlags`, cleared when the read state projects no unread).
 */
class HomeNewMessagesDotTest {

    @Test
    fun summaryHasNewLightsTheNotJoinedRowAndAReadClearsIt() {
        val summary =
            parseChannelUnreadSummary(
                """
                {"channels":{"lobby":{"unreadCount":0,"hasMention":false,"hasAnyMention":false,"hasNew":true},
                             "general":{"unreadCount":0,"hasMention":false,"hasAnyMention":false}},
                 "threadUnread":{}}
                """.trimIndent()
            ) ?: error("summary did not parse")
        assertEquals(setOf("lobby"), summary.newMessageIds)

        val snapshot = sampleHome().copy(newMessageIds = summary.newMessageIds)
        val projector = SharedHomeConversationRowProjector(newMessageIds = snapshot.newMessageIds)
        val lobby = projector.project(snapshot.channels.first { it.channelId.value == "lobby" })
        assertTrue(lobby.hasNew)
        assertFalse(lobby.joined)
        assertTrue(rowMarks(lobby.joined, lobby.hasNew).newDot, "a not-joined row with hasNew shows the new dot")
        assertFalse(projector.project(snapshot.channels.first { it.channelId.value == "general" }).hasNew)

        val read = snapshot.withConversationUnread("lobby", 0)
        assertEquals(emptySet(), read.newMessageIds, "a read of the row clears its new dot")
    }

    private fun rowMarks(joined: Boolean, hasNew: Boolean) =
        homeChannelRowMarks(
            unreadCount = 0,
            followedThreadUnreadCount = 0,
            mentioned = false,
            joined = joined,
            muted = false,
            hasDraft = false,
            hasNew = hasNew,
        )

    private fun sampleHome() =
        HomeSnapshot(
            server = ServerSummary(ServerId("server-1"), "Slock"),
            currentMember =
                MemberProfile(
                    id = MemberId("user-1"),
                    displayName = "User One",
                    handle = "user-1",
                    kind = MemberKind.Human,
                    presence = Presence.Active,
                ),
            channels =
                listOf(
                    HomeChannelRow(threadId = ThreadId("general"), channelId = ChannelId("general"), name = "general"),
                    HomeChannelRow(threadId = ThreadId("lobby"), channelId = ChannelId("lobby"), name = "lobby", joined = false),
                ),
            directMessages = emptyList(),
            unreadTotal = 0,
        )
}
