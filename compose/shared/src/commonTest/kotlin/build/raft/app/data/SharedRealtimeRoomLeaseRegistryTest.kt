package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SharedRealtimeRoomLeaseRegistryTest {
    @Test
    fun joinsOnFirstOwnerAndLeavesAfterFinalOwnerOnly() {
        val registry = SharedRealtimeRoomLeaseRegistry("shell-a")
        val first = owner("list", generation = 1)
        val second = owner("detail", generation = 1)

        assertEquals(listOf(join("room-a")), registry.acquire(first, listOf("room-a")))
        assertTrue(registry.acquire(second, listOf("room-a")).isEmpty())
        assertEquals(2, registry.ownerCount("server-a", "room-a"))
        assertTrue(registry.release(first).isEmpty())
        assertEquals(listOf(leave("room-a")), registry.release(second))
    }

    @Test
    fun staleGenerationReleaseCannotEvictReplacementConsumer() {
        val registry = SharedRealtimeRoomLeaseRegistry("shell-a")
        val old = owner("detail", generation = 1)
        val replacement = owner("detail", generation = 2)

        registry.acquire(old, listOf("room-a"))
        assertTrue(registry.acquire(replacement, listOf("room-a")).isEmpty())
        assertTrue(registry.release(old).isEmpty())
        assertEquals(1, registry.ownerCount("server-a", "room-a"))
        assertEquals(listOf(leave("room-a")), registry.release(replacement))
    }

    @Test
    fun serverTeardownLeavesEachRoomOnceAndMakesOldLeasesInert() {
        val registry = SharedRealtimeRoomLeaseRegistry("shell-a")
        val first = owner("list", generation = 1)
        val second = owner("detail", generation = 1)
        registry.acquire(first, listOf("room-a", "room-b"))
        registry.acquire(second, listOf("room-a"))

        assertEquals(
            setOf(leave("room-a"), leave("room-b")),
            registry.clearServer("server-a").toSet(),
        )
        assertTrue(registry.release(first).isEmpty())
        assertTrue(registry.release(second).isEmpty())
    }

    @Test
    fun closingAMemberRoomKeepsTheServerSubscriptionAndAPublicRoomLeaves() {
        // The server subscribes the socket to every member channel on connect; leaving one would stop its
        // realtime messages and unread counts until the next reconnect.
        val registry = SharedRealtimeRoomLeaseRegistry("shell-a") { _, roomId -> roomId == "public-browsed" }
        val page = owner("thread-pager-1", generation = 1)

        assertEquals(
            listOf(join("member-channel"), join("public-browsed")),
            registry.acquire(page, listOf("member-channel", "public-browsed")),
        )
        assertEquals(listOf(leave("public-browsed")), registry.release(page))

        // Reopening still joins both: the lease state is released either way.
        assertEquals(
            listOf(join("member-channel"), join("public-browsed")),
            registry.acquire(page, listOf("member-channel", "public-browsed")),
        )
    }

    @Test
    fun aChannelTheUserJoinedFromThePageIsNeverLeft() {
        val registry = SharedRealtimeRoomLeaseRegistry("shell-a") { _, _ -> true }
        val page = owner("thread-pager-1", generation = 1)
        registry.acquire(page, listOf("public-browsed"))

        registry.markJoinedByUser("server-a", "public-browsed")

        assertTrue(registry.release(page).isEmpty())
    }

    @Test
    fun aChannelTheUserLeftAfterJoiningItIsLeftOnPageCloseAgain() {
        val registry = SharedRealtimeRoomLeaseRegistry("shell-a") { _, _ -> true }
        val page = owner("thread-pager-1", generation = 1)
        registry.acquire(page, listOf("public-browsed"))
        registry.markJoinedByUser("server-a", "public-browsed")

        registry.forgetJoinedByUser("server-a", "public-browsed")

        assertFalse(registry.isJoinedByUser("server-a", "public-browsed"))
        assertEquals(listOf(leave("public-browsed")), registry.release(page))
    }

    /**
     * Task #14c, paired: the same reply-thread page (thread room + parent channel, both "not a member" in the
     * directory) releases its lease. The thread room it marked stays joined; the parent channel is left as before.
     */
    @Test
    fun aReplyThreadRoomIsKeptOnPageCloseWhileItsParentChannelIsStillLeft() {
        val left = mutableListOf<String>()
        fun registry() = SharedRealtimeRoomLeaseRegistry("shell-a", onLeave = { _, roomId -> left += roomId }) { _, _ -> true }
        val page = owner("thread-pager-1", generation = 1)

        val marked = registry()
        marked.keepJoinedUntilClear("server-a", "thread-1")
        assertEquals(listOf(join("channel-1"), join("thread-1")), marked.acquire(page, listOf("channel-1", "thread-1")))
        assertEquals(listOf(leave("channel-1")), marked.release(page))
        assertEquals(listOf("channel-1"), left, "only the parent's leave reaches the offline cache")

        // Twin: the identical page without the mark leaves both rooms (today's rule for any non-member room).
        left.clear()
        val unmarked = registry()
        unmarked.acquire(page, listOf("channel-1", "thread-1"))
        assertEquals(listOf(leave("channel-1"), leave("thread-1")), unmarked.release(page))
        assertEquals(listOf("channel-1", "thread-1"), left)
    }

    @Test
    fun onlyAKnownNonMemberRoomMayBeLeft() {
        val directory = FakeDirectory(
            mapOf(
                "member-channel" to projection("member-channel", joined = true),
                "public-browsed" to projection("public-browsed", joined = false),
            ),
        )

        assertEquals(false, realtimeRoomLeaveAllowed(directory, "server-a", "member-channel"))
        assertEquals(true, realtimeRoomLeaveAllowed(directory, "server-a", "public-browsed"))
        assertEquals(false, realtimeRoomLeaveAllowed(directory, "server-a", "unknown-room"), "unknown = keep")
        assertEquals(false, realtimeRoomLeaveAllowed(null, "server-a", "public-browsed"), "no directory = keep")
    }

    @Test
    fun aDirectMessageFromTheHomeDirectoryIsNeverLeft() {
        // Built through the production row -> directory conversion: DM rows carry no joined field on the
        // wire, so the projection must still read as a member and the DM room must stay subscribed.
        val dm =
            HomeDirectMessageRow(
                threadId = ThreadId("dm-1"),
                channelId = ChannelId("dm-1"),
                name = "Alice",
            ).toSharedConversationDirectoryProjection(ServerId("server-a"))
        assertNotNull(dm)
        val directory = FakeDirectory(mapOf("dm-1" to dm))
        val registry =
            SharedRealtimeRoomLeaseRegistry("shell-a") { serverId, roomId ->
                realtimeRoomLeaveAllowed(directory, serverId, roomId)
            }
        val page = owner("thread-pager-1", generation = 1)
        registry.acquire(page, listOf("dm-1"))

        assertTrue(registry.release(page).isEmpty())
    }

    @Test
    fun activeLeasedRoomIdsAndOnActiveRoomsChangedExcludeRetainedMemberRooms() {
        val directory =
            FakeDirectory(
                mapOf(
                    "member-ch" to projection("member-ch", joined = true),
                    "preview-ch" to projection("preview-ch", joined = false),
                )
            )
        val updates = mutableListOf<Pair<String, List<String>>>()
        val registry =
            SharedRealtimeRoomLeaseRegistry(
                shellInstanceId = "shell-a",
                leaveAllowed = { serverId, roomId -> realtimeRoomLeaveAllowed(directory, serverId, roomId) },
                onActiveRoomsChanged = { serverId, roomIds -> updates += serverId to roomIds },
            )
        val page = owner("thread-pager-1", generation = 1)

        registry.acquire(page, listOf("member-ch", "preview-ch"))
        assertEquals(listOf("member-ch", "preview-ch"), registry.activeLeasedRoomIds("server-a"))

        // Releasing drops both from activeLeasedRoomIds even though member-ch stays subscribed in the socket.
        val transitions = registry.release(page)
        assertEquals(listOf(leave("preview-ch")), transitions)
        assertEquals(emptyList(), registry.activeLeasedRoomIds("server-a"))
        assertEquals(
            listOf(
                "server-a" to listOf("member-ch", "preview-ch"),
                "server-a" to emptyList(),
            ),
            updates,
        )

        // No-op release / clearServer when already empty must not emit spurious empty updates.
        registry.release(owner("unknown", generation = 1))
        registry.clearServer("server-a")
        assertEquals(2, updates.size)
    }

    private class FakeDirectory(
        private val rows: Map<String, SharedConversationDirectoryProjection>,
    ) : SharedConversationIdentityProvider {
        override fun observeServer(serverId: ServerId): Flow<SharedConversationDirectoryState> = emptyFlow()

        override fun projectionFlow(
            serverId: ServerId,
            ids: Collection<String>,
        ): Flow<Map<String, SharedConversationDirectoryProjection>> = emptyFlow()

        override fun resolveProjection(serverId: ServerId, id: String): SharedConversationDirectoryProjection? =
            rows[id]?.takeIf { it.serverId == serverId.value }
    }

    private fun projection(channelId: String, joined: Boolean): SharedConversationDirectoryProjection =
        SharedConversationDirectoryProjection(
            serverId = "server-a",
            canonicalChannelId = channelId,
            aliases = setOf(channelId),
            conversationKind = ConversationKind.Channel,
            surfaceKind = "channel",
            channelKind = "public",
            title = channelId,
            joined = joined,
        )

    private fun owner(consumer: String, generation: Long): RealtimeRoomLeaseOwner =
        RealtimeRoomLeaseOwner(
            shellInstanceId = "shell-a",
            serverId = "server-a",
            consumerId = consumer,
            generation = generation,
        )

    private fun join(roomId: String): RealtimeRoomTransition =
        RealtimeRoomTransition(RealtimeRoomTransitionAction.Join, "server-a", roomId)

    private fun leave(roomId: String): RealtimeRoomTransition =
        RealtimeRoomTransition(RealtimeRoomTransitionAction.Leave, "server-a", roomId)
}
