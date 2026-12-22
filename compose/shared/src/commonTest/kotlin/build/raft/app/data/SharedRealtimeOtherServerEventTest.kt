package build.raft.app.data

import build.raft.app.data.realtime.otherServerIdOrNull
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageConversationContext
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * slock#19646: `dm:new` and a private thread's / task's `message:new` reach the person's `user:<id>` room, which spans
 * their servers. One that names another server than the connection's creates no DM, unread or reply on this server;
 * one that names this server, or none (an older server), is taken as before (web `isFromAnotherServer`).
 */
class SharedRealtimeOtherServerEventTest {

    @Test
    fun otherServerIdIsTheNamedServerOnlyWhenItIsNotTheConnections() {
        assertEquals("server-b", dmNew(serverId = "server-b").otherServerIdOrNull("server-a"))
        assertNull(dmNew(serverId = "server-a").otherServerIdOrNull("server-a"))
        assertNull(dmNew(serverId = null).otherServerIdOrNull("server-a"))
        assertNull(dmNew(serverId = "  ").otherServerIdOrNull("server-a"))

        assertEquals("server-b", privateReply(serverId = "server-b").otherServerIdOrNull("server-a"))
        assertEquals("server-b", taskReply(serverId = "server-b").otherServerIdOrNull("server-a"))
        assertNull(privateReply(serverId = "server-a").otherServerIdOrNull("server-a"))
        assertNull(privateReply(serverId = null).otherServerIdOrNull("server-a"))
        // No connection server to compare with: taken as before.
        assertNull(privateReply(serverId = "server-b").otherServerIdOrNull(""))
    }

    @Test
    fun anotherServersDmNewMakesNoDmRowAndJoinsNoRoom() {
        val harness = LegacyHarness()

        harness.owner.accept("server-a", dmNew(serverId = "server-b"), source = "test")

        assertEquals(emptyList(), harness.homeEvents)
        assertEquals(emptyList(), harness.joinedChannels)
        assertTrue(harness.logs.any { it.contains("reason=other_server") && it.contains("eventServerId=server-b") })
    }

    @Test
    fun thisServersAndUnnamedDmNewAreKept() {
        val harness = LegacyHarness()
        val named = DirectMessageCreated(ChannelId("dm-1"), ServerId("server-a"))
        val unnamed = DirectMessageCreated(ChannelId("dm-2"))

        harness.owner.accept("server-a", named, source = "test")
        harness.owner.accept("server-a", unnamed, source = "test")

        assertEquals(listOf<RealtimeEvent>(named, unnamed), harness.homeEvents.map { it.second })
        assertEquals(listOf("dm-1", "dm-2"), harness.joinedChannels)
    }

    @Test
    fun anotherServersPrivateThreadAndTaskRepliesReachNoSinkOfThisServer() {
        val harness = LegacyHarness()

        harness.owner.accept("server-a", privateReply(serverId = "server-b", id = "m-1"), source = "test")
        harness.owner.accept("server-a", taskReply(serverId = "server-b", id = "m-2"), source = "test")
        harness.owner.acceptHomeUnreadProjection("server-c", privateReply(serverId = "server-b", id = "m-3"), source = "test")

        assertEquals(emptyList(), harness.homeEvents)
        assertEquals(emptyList(), harness.homeUnreadEvents)
        assertEquals(emptyList(), harness.threadEvents)
    }

    @Test
    fun thisServersAndUnnamedRepliesAreKept() {
        val harness = LegacyHarness()
        val same = privateReply(serverId = "server-a", id = "m-1")
        val unnamed = privateReply(serverId = null, id = "m-2")
        val task = taskReply(serverId = "server-a", id = "m-3")

        harness.owner.accept("server-a", same, source = "test")
        harness.owner.accept("server-a", unnamed, source = "test")
        harness.owner.accept("server-a", task, source = "test")

        assertEquals(listOf<RealtimeEvent>(same, unnamed, task), harness.homeEvents.map { it.second })
        assertEquals(listOf<RealtimeEvent>(same, unnamed, task), harness.threadEvents)
    }

    @Test
    fun guardedFinalDeliveryDropsAnotherServersEventsAndKeepsThisServers() = runBlocking {
        val owner = SharedRealtimeDomainEventOwner()
        val home = mutableListOf<Pair<String, RealtimeEvent>>()
        val unread = mutableListOf<Pair<String, RealtimeEvent>>()
        val joined = mutableListOf<String>()
        val sinks =
            RealtimeGuardedDomainEventSinks(
                applyHomeShell = { serverId, event -> home += serverId to event },
                applyHomeUnreadProjection = { serverId, event -> unread += serverId to event },
                joinChannel = { channelId -> joined += channelId },
            )
        val otherDm = dmNew(serverId = "server-b")
        val otherReply = privateReply(serverId = "server-b", id = "m-1")
        val sameDm = DirectMessageCreated(ChannelId("dm-2"), ServerId("server-a"))
        val unnamedReply = privateReply(serverId = null, id = "m-2")

        owner.deliverGuardedAppShellDomainFinal(sinks, "server-a", otherDm)
        owner.deliverGuardedAppShellDomainFinal(sinks, "server-a", otherReply)
        owner.deliverGuardedAppShellHomeUnreadFinal(sinks, "server-c", otherReply)
        owner.deliverGuardedAppShellDomainFinal(sinks, "server-a", sameDm)
        owner.deliverGuardedAppShellDomainFinal(sinks, "server-a", unnamedReply)
        owner.deliverGuardedAppShellHomeUnreadFinal(sinks, "server-c", unnamedReply)

        assertEquals(listOf<Pair<String, RealtimeEvent>>("server-a" to sameDm, "server-a" to unnamedReply), home)
        assertEquals(listOf<Pair<String, RealtimeEvent>>("server-c" to unnamedReply), unread)
        assertEquals(listOf("dm-2"), joined)
    }

    private class LegacyHarness {
        val owner = SharedRealtimeDomainEventOwner()
        val homeEvents = mutableListOf<Pair<String, RealtimeEvent>>()
        val homeUnreadEvents = mutableListOf<Pair<String, RealtimeEvent>>()
        val threadEvents = mutableListOf<RealtimeEvent>()
        val joinedChannels = mutableListOf<String>()
        val logs = mutableListOf<String>()

        init {
            owner.registerSinks(
                RealtimeDomainEventSinks(
                    applyHomeShell = { serverId, event -> homeEvents += serverId to event },
                    applyHomeUnreadProjection = { serverId, event -> homeUnreadEvents += serverId to event },
                    joinChannel = { channelId -> joinedChannels += channelId },
                    log = { line -> logs += line },
                )
            )
            owner.registerActiveThreadSink(RealtimeActiveThreadSink { _, event -> threadEvents += event })
        }
    }

    private fun dmNew(serverId: String?): DirectMessageCreated =
        DirectMessageCreated(ChannelId("dm-1"), serverId?.let(::ServerId))

    private fun privateReply(serverId: String?, id: String = "m-1"): MessageNew =
        reply(
            id = id,
            context =
                MessageConversationContext(
                    channelKind = ConversationKind.Thread,
                    parentMessageId = MessageId("root-1"),
                    parentChannelId = ChannelId("private-1"),
                    parentChannelKind = ConversationKind.Channel,
                    serverId = serverId?.let(::ServerId),
                ),
        )

    private fun taskReply(serverId: String?, id: String = "m-1"): MessageNew =
        reply(
            id = id,
            context =
                MessageConversationContext(
                    channelKind = ConversationKind.Task,
                    parentChannelId = ChannelId("dm-host-1"),
                    parentChannelKind = ConversationKind.DirectMessage,
                    serverId = serverId?.let(::ServerId),
                ),
        )

    private fun reply(id: String, context: MessageConversationContext): MessageNew =
        MessageNew(
            Message(
                id = MessageId(id),
                threadId = ThreadId("thread-channel-1"),
                channelId = ChannelId("thread-channel-1"),
                author = MemberProfile(MemberId("u1"), "Artin", "artin", MemberKind.Human),
                timestampLabel = "now",
                body = "reply",
                conversationContext = context,
            )
        )
}
