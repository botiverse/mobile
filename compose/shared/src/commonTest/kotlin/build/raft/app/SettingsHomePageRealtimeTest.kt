package build.raft.app

import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.NotificationLevelChanged
import build.raft.app.model.NotificationPushReceived
import build.raft.app.model.NotificationRetracted
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.settings.AppShellPresenceTransportCursor
import build.raft.app.settings.ShellRealtimeDecodePipeline
import build.raft.app.settings.canRefreshRealtimeServer
import build.raft.app.settings.decodeSharedShellRealtimeEvent
import build.raft.app.settings.nextAppShellPresenceTransportCursor
import build.raft.app.settings.resolveSharedShellRealtimeServerId
import build.raft.app.settings.shouldProjectBackgroundServerUnread
import build.raft.app.settings.shouldRouteRealtimeEventToShell
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class SettingsHomePageRealtimeTest {
    @Test
    fun announcementRealtimeWithoutAnAuthoritativeServerFailsClosed() {
        val eventData =
            buildJsonObject {
                put("eventName", RealtimeSocketEvents.AnnouncementNew)
                put("rawPayload", "{}")
            }

        val event =
            assertIs<RealtimeRefreshRequired>(
                decodeSharedShellRealtimeEvent(eventData, RealtimeEventMapper()) {}
            )

        assertEquals(RealtimeRefreshScope.Announcements, event.scope)
        assertEquals(null, resolveSharedShellRealtimeServerId(eventData, event, sampleSession()))
    }

    @Test
    fun realtimeServerResolutionPrefersBridgeWrapperThenEventPayload() {
        val event =
            RealtimeRefreshRequired(
                scope = RealtimeRefreshScope.Home,
                reason = "channel:updated",
                serverId = ServerId("event-server")
            )

        assertEquals(
            "wrapper-server",
            resolveSharedShellRealtimeServerId(
                buildJsonObject { put("serverId", "wrapper-server") },
                event,
                sampleSession(),
            )
        )
        assertEquals(
            "event-server",
            resolveSharedShellRealtimeServerId(JsonObject(emptyMap()), event, sampleSession())
        )
    }

    @Test
    fun notificationAndReadStateEventsResolveServerIdFromPayloadWhenWrapperOmitsIt() {
        val emptyWrapper = JsonObject(emptyMap())
        val push =
            NotificationPushReceived(
                serverId = ServerId("server-2"),
                kind = ConversationKind.Channel,
                channelId = ChannelId("ch-1"),
                messageId = MessageId("m-1"),
                title = "#general",
                body = "ping",
                tag = "m-1",
            )
        val retract =
            NotificationRetracted(
                serverId = ServerId("server-2"),
                groupKey = "server-2:ch-1",
                conversationId = "ch-1",
                throughSeq = 12L,
            )
        val levelChanged =
            NotificationLevelChanged(
                serverId = ServerId("server-2"),
                scope = "server",
                scopeId = "server-2",
                level = "none",
                prefsVersion = 3L,
            )
        val readState =
            PerReceiverReadStateChanged(
                serverId = ServerId("server-2"),
                scopes = listOf(PerReceiverReadStateScope(ChannelId("ch-1"), maxReadSeq = 12L, readStateVersion = 2L)),
            )

        assertEquals("server-2", resolveSharedShellRealtimeServerId(emptyWrapper, push, sampleSession()))
        assertEquals("server-2", resolveSharedShellRealtimeServerId(emptyWrapper, retract, sampleSession()))
        assertEquals("server-2", resolveSharedShellRealtimeServerId(emptyWrapper, levelChanged, sampleSession()))
        assertEquals("server-2", resolveSharedShellRealtimeServerId(emptyWrapper, readState, sampleSession()))
    }

    @Test
    fun realtimeDeliveryRequiresExactShellServerMatch() {
        assertTrue(shouldRouteRealtimeEventToShell("server-a", "server-a"))
        assertFalse(shouldRouteRealtimeEventToShell("server-a", "server-b"))
        assertFalse(shouldRouteRealtimeEventToShell("server-a", null))
        assertFalse(shouldRouteRealtimeEventToShell(null, "server-a"))
    }

    @Test
    fun presenceTransportCursorAcceptsOnlyNewEpochWithinAConnectionFamily() {
        val first =
            nextAppShellPresenceTransportCursor(
                previous = null,
                connectionFamilyId = "family-1",
                transportEpoch = 3L
            )
        assertEquals(AppShellPresenceTransportCursor("family-1", 3L), first)
        assertEquals(
            null,
            nextAppShellPresenceTransportCursor(first, "family-1", transportEpoch = 3L)
        )
        assertEquals(
            null,
            nextAppShellPresenceTransportCursor(first, "family-1", transportEpoch = 2L)
        )
        assertEquals(
            AppShellPresenceTransportCursor("family-2", 1L),
            nextAppShellPresenceTransportCursor(first, "family-2", transportEpoch = 1L)
        )
    }

    @Test
    fun backgroundUnreadProjectionRequiresAnotherServerInTheAuthenticatedSession() {
        val session =
            sampleSession().copy(
                servers =
                    listOf(
                        StoredAuthServer(id = "server-1", name = "Raft"),
                        StoredAuthServer(id = "server-2", name = "Work")
                    )
            )

        assertTrue(shouldProjectBackgroundServerUnread(session, "server-1", "server-2"))
        assertFalse(shouldProjectBackgroundServerUnread(session, "server-1", "server-1"))
        assertFalse(shouldProjectBackgroundServerUnread(session, "server-1", "server-unknown"))
        assertFalse(shouldProjectBackgroundServerUnread(null, "server-1", "server-2"))
    }

    @Test
    fun realtimeAuthRefreshAcceptsAnyAuthenticatedServerNotOnlySelectedServer() {
        val session =
            sampleSession().copy(
                servers =
                    listOf(
                        StoredAuthServer(id = "server-1", name = "Selected"),
                        StoredAuthServer(id = "server-2", name = "Background"),
                    )
            )

        assertTrue(canRefreshRealtimeServer(session, "server-1"))
        assertTrue(canRefreshRealtimeServer(session, "server-2"))
        assertFalse(canRefreshRealtimeServer(session, "server-unknown"))
        assertFalse(canRefreshRealtimeServer(null, "server-1"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun shellRealtimeDecodePipelineDecodesOnDecodeDispatcherAndPreservesFifoOrder() = runTest {
        val decodeScheduler = TestCoroutineScheduler()
        val decodeDispatcher = StandardTestDispatcher(decodeScheduler)
        val deliverDispatcher = StandardTestDispatcher(testScheduler)
        val deliverScope = CoroutineScope(SupervisorJob() + deliverDispatcher)
        val delivered = mutableListOf<Pair<String, Boolean>>()
        val pipeline =
            ShellRealtimeDecodePipeline(
                deliverScope = deliverScope,
                decodeDispatcher = decodeDispatcher,
                mapper = RealtimeEventMapper(),
                log = {},
            ) { _, fromRawIngest, event ->
                val refresh = assertIs<RealtimeRefreshRequired>(event)
                delivered += refresh.reason to fromRawIngest
            }
        try {
            pipeline.submit(
                buildJsonObject {
                    put("eventName", RealtimeSocketEvents.AnnouncementNew)
                    put("rawPayload", "{}")
                },
                fromRawIngest = false,
            )
            // Unrecognized event should be skipped cleanly without breaking subsequent frames.
            pipeline.submit(
                buildJsonObject {
                    put("eventName", "unknown:noop")
                    put("rawPayload", "{}")
                },
                fromRawIngest = false,
            )
            pipeline.submit(
                buildJsonObject {
                    put("eventName", RealtimeSocketEvents.ChannelUpdated)
                    put("rawPayload", """{"serverId":"srv-1"}""")
                },
                fromRawIngest = true,
            )
            // Submit must not decode or deliver synchronously on the caller thread.
            assertTrue(delivered.isEmpty())

            // Advancing only the decode scheduler decodes off the deliver dispatcher without running onDecoded yet.
            decodeScheduler.advanceUntilIdle()
            assertTrue(delivered.isEmpty())

            // Advancing the deliver scheduler delivers decoded frames in strict FIFO arrival order.
            advanceUntilIdle()
            assertEquals(
                listOf(
                    RealtimeSocketEvents.AnnouncementNew to false,
                    RealtimeSocketEvents.ChannelUpdated to true,
                ),
                delivered,
            )
        } finally {
            pipeline.close()
            deliverScope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun shellRealtimeDecodePipelineCloseCancelsPendingAndQueuedDeliveries() = runTest {
        val decodeScheduler = TestCoroutineScheduler()
        val decodeDispatcher = StandardTestDispatcher(decodeScheduler)
        val deliverDispatcher = StandardTestDispatcher(testScheduler)
        val deliverScope = CoroutineScope(SupervisorJob() + deliverDispatcher)
        val delivered = mutableListOf<String>()
        val pipeline =
            ShellRealtimeDecodePipeline(
                deliverScope = deliverScope,
                decodeDispatcher = decodeDispatcher,
                mapper = RealtimeEventMapper(),
                log = {},
            ) { _, _, event ->
                delivered += event::class.simpleName.orEmpty()
            }
        try {
            pipeline.submit(
                buildJsonObject {
                    put("eventName", RealtimeSocketEvents.AnnouncementNew)
                    put("rawPayload", "{}")
                },
                fromRawIngest = false,
            )
            // Decode runs and queues delivery onto deliverScope, but deliverDispatcher has not run yet.
            decodeScheduler.advanceUntilIdle()
            assertTrue(delivered.isEmpty())

            // Closing must cancel already-queued deliveries on deliverScope and drop subsequent submits
            // even while deliverScope itself stays active.
            pipeline.close()
            pipeline.submit(
                buildJsonObject {
                    put("eventName", RealtimeSocketEvents.ChannelUpdated)
                    put("rawPayload", """{"serverId":"srv-1"}""")
                },
                fromRawIngest = true,
            )
            decodeScheduler.advanceUntilIdle()
            advanceUntilIdle()
            assertTrue(delivered.isEmpty(), "Expected no post-close deliveries, got $delivered")
        } finally {
            pipeline.close()
            deliverScope.cancel()
        }
    }

    private fun sampleSession(): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "artin@slock.ai", displayName = "Artin"),
            accessToken = "token",
            refreshToken = "refresh",
            selectedServerId = "server-1",
            servers = listOf(StoredAuthServer(id = "server-1", name = "Raft"))
        )
}
