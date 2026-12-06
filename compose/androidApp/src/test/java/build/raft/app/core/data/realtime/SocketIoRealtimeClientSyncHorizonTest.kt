package build.raft.app.core.data.realtime

import build.raft.app.data.realtime.SocketIoRealtimeClient
import build.raft.app.data.realtime.RealtimeAuth
import build.raft.app.data.realtime.RealtimeConnectRequest
import build.raft.app.data.realtime.RealtimeLocalEvents
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.data.realtime.RealtimeSyncHorizon
import build.raft.app.model.ChannelId
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exact catch-up after reconnect (botiverse/slock #10982, pinned a476332d1fe6addab21bc92e1edd2d3fa96a553b:
 * `socket/syncResume.ts`): the socket asks `sync:horizon` on connect without waiting for it, uses that
 * starting horizon only if its ack beat every baseline history request, sends the held horizon as
 * `sinceHorizon`, and takes each `sync:resume:response`'s horizon for the next round.
 */
class SocketIoRealtimeClientSyncHorizonTest {
    private class Harness {
        val transport = FakeRealtimeSocketTransport().apply { supportsAck = true }
        var historySent = false
        val client =
            SocketIoRealtimeClient(
                transport,
                clockMillis = { 1_000L },
                watchdogScheduler = { {} },
                baselineHistorySent = { historySent },
            )
        val events = mutableListOf<RealtimeEvent>()
        val raw = mutableListOf<Pair<String, Any?>>()

        init {
            client.observeEvents { events += it }
            client.observeRawEvents { _, eventName, payload -> raw += eventName to payload }
        }

        fun connect(serverId: String = "server-1", lastSeq: Long = 0L) {
            client.connect(
                RealtimeConnectRequest(
                    auth = RealtimeAuth(token = "sample-access", serverId = ServerId(serverId)),
                    lastSeq = lastSeq,
                )
            )
            transport.receive(RealtimeSocketEvents.Connect)
        }

        fun receiveMessage(seq: Long) {
            transport.receive(
                RealtimeSocketEvents.MessageNew,
                mapOf(
                    "id" to "message-$seq",
                    "threadId" to "channel-1",
                    "channelId" to "channel-1",
                    "seq" to seq,
                    "content" to "Realtime body",
                    "messageType" to "chat",
                    "senderType" to "user",
                    "senderId" to "user-1",
                    "senderName" to "Artin",
                )
            )
        }

        /** The wire shape of `sync:resume:response` (socket/syncResume.ts); [horizon] null = an older server. */
        fun receiveResume(currentSeq: Long, horizon: String?, horizonReset: Boolean = false, hasMore: Boolean = false) {
            val payload = JSONObject().put("messages", org.json.JSONArray()).put("currentSeq", currentSeq).put("hasMore", hasMore)
            if (horizon != null) payload.put("horizon", horizon).put("horizonReset", horizonReset)
            transport.receive(RealtimeSocketEvents.SyncResumeResponse, payload)
        }

        fun reconnect() {
            transport.receive(RealtimeSocketEvents.Reconnect)
            transport.receive(RealtimeSocketEvents.RoomsJoined)
        }

        fun resumes(): List<Map<String, Any>> =
            transport.emitted.filter { it.first == RealtimeSocketEvents.SyncResume }.map { it.second }

        fun emittedNames(): List<String> = transport.emitted.map { it.first }
    }

    @Test
    fun ackBeforeAnyHistoryRequestIsUsedOnTheFirstReconnect() {
        val harness = Harness()
        harness.connect()
        harness.transport.answerAck(RealtimeSocketEvents.SyncHorizon, JSONObject().put("horizon", "752"))
        harness.historySent = true // the history load starts after the ack
        harness.receiveMessage(seq = 89L)

        harness.reconnect()

        assertEquals(listOf(mapOf<String, Any>("lastSeq" to 89L, "sinceHorizon" to "752", "catchUp" to "refresh")), harness.resumes())
    }

    @Test
    fun ackAfterAHistoryRequestWasSentIsDiscarded() {
        val harness = Harness()
        harness.connect()
        harness.historySent = true
        harness.transport.answerAck(RealtimeSocketEvents.SyncHorizon, JSONObject().put("horizon", "752"))
        harness.receiveMessage(seq = 89L)

        harness.reconnect()

        assertEquals(listOf(mapOf<String, Any>("lastSeq" to 89L, "catchUp" to "refresh")), harness.resumes())
    }

    @Test
    fun horizonResetRequestsTheHomeAndActivityRefetchAfterApplyingTheResponse() {
        val harness = Harness()
        harness.connect()
        harness.transport.answerAck(RealtimeSocketEvents.SyncHorizon, JSONObject().put("horizon", "752"))
        harness.receiveMessage(seq = 89L)
        harness.reconnect()

        harness.receiveResume(currentSeq = 89L, horizon = "800", horizonReset = true)

        val refresh = harness.events.filterIsInstance<RealtimeRefreshRequired>().single()
        assertEquals(RealtimeRefreshScope.Home, refresh.scope)
        assertEquals(RealtimeSyncHorizon.ResetReason, refresh.reason)
        assertEquals(ServerId("server-1"), refresh.serverId)
        val rawNames = harness.raw.map { it.first }
        assertEquals(
            "the resume rows reach the stores before the re-fetch request",
            listOf(RealtimeSocketEvents.SyncResumeResponse, RealtimeLocalEvents.CatchUpRequired),
            rawNames.filter { it == RealtimeSocketEvents.SyncResumeResponse || it == RealtimeLocalEvents.CatchUpRequired },
        )
        val rawCatchUp = JSONObject(harness.raw.single { it.first == RealtimeLocalEvents.CatchUpRequired }.second as String)
        assertEquals(RealtimeSyncHorizon.ResetReason, rawCatchUp.getString("reason"))
        harness.reconnect()
        assertEquals("800", harness.resumes().last()["sinceHorizon"])
    }

    @Test
    fun hasMoreWithoutHorizonResetStillRequestsHomeAndActivityRefetchAfterApplyingResponse() {
        val harness = Harness()
        harness.connect()
        harness.receiveMessage(seq = 89L)
        harness.reconnect()

        harness.receiveResume(currentSeq = 500_000L, horizon = "900", horizonReset = false, hasMore = true)

        val refresh = harness.events.filterIsInstance<RealtimeRefreshRequired>().single()
        assertEquals(RealtimeRefreshScope.Home, refresh.scope)
        assertEquals(RealtimeSyncHorizon.HasMoreReason, refresh.reason)
        assertEquals(ServerId("server-1"), refresh.serverId)
        val rawNames = harness.raw.map { it.first }
        assertEquals(
            "the resume rows reach the stores before the re-fetch request",
            listOf(RealtimeSocketEvents.SyncResumeResponse, RealtimeLocalEvents.CatchUpRequired),
            rawNames.filter { it == RealtimeSocketEvents.SyncResumeResponse || it == RealtimeLocalEvents.CatchUpRequired },
        )
        val rawCatchUp = JSONObject(harness.raw.single { it.first == RealtimeLocalEvents.CatchUpRequired }.second as String)
        assertEquals(RealtimeSyncHorizon.HasMoreReason, rawCatchUp.getString("reason"))
        harness.reconnect()
        assertEquals(500_000L, harness.resumes().last()["lastSeq"])
        assertEquals("900", harness.resumes().last()["sinceHorizon"])
        assertEquals("refresh", harness.resumes().last()["catchUp"])
    }

    @Test
    fun olderServerWithoutHorizonBehavesExactlyAsBefore() {
        val harness = Harness()
        harness.connect()
        // An older server never answers `sync:horizon`, and its resumes carry no horizon.
        harness.receiveMessage(seq = 89L)
        harness.reconnect()
        harness.receiveResume(currentSeq = 95L, horizon = null)
        harness.reconnect()

        assertEquals(
            listOf(
                mapOf<String, Any>("lastSeq" to 89L, "catchUp" to "refresh"),
                mapOf<String, Any>("lastSeq" to 95L, "catchUp" to "refresh"),
            ),
            harness.resumes(),
        )
        assertTrue(harness.events.filterIsInstance<RealtimeRefreshRequired>().isEmpty())
    }

    @Test
    fun horizonNeverCrossesServersAndAStaleSocketsAckIsIgnored() {
        val harness = Harness()
        harness.connect("server-1")
        harness.receiveMessage(seq = 89L)
        harness.receiveResume(currentSeq = 89L, horizon = "800")

        harness.connect("server-2")
        // server-1's socket is gone: nothing it answers can reach server-2's cursor.
        harness.transport.answerAck(RealtimeSocketEvents.SyncHorizon, JSONObject().put("horizon", "752"))
        harness.receiveMessage(seq = 10L)
        harness.transport.answerAck(RealtimeSocketEvents.SyncHorizon, JSONObject().put("horizon", "999"))
        harness.reconnect()

        assertEquals(mapOf<String, Any>("lastSeq" to 10L, "sinceHorizon" to "999", "catchUp" to "refresh"), harness.resumes().last())
        assertFalse(harness.resumes().any { it["sinceHorizon"] == "800" || it["sinceHorizon"] == "752" })
    }

    @Test
    fun samePrincipalServerSwitchRestoresParkedSeqAndHorizonAndClearsOnPrincipalChange() {
        val harness = Harness()
        val user1 =
            build.raft.app.data.realtime.RealtimeConnectionWitnessToken(
                scopeLeaseId = "lease-1",
                principalId = "user-1",
                authGeneration = 1L,
                connectionFamilyId = "fam-1",
            )
        val user2 = user1.copy(principalId = "user-2")

        // Connect server-1, establish seq=89 and horizon="800".
        harness.client.connect(
            RealtimeConnectRequest(
                auth = RealtimeAuth(token = "tok-1", serverId = ServerId("server-1")),
                lastSeq = 0L,
                witness = user1,
            )
        )
        harness.transport.receive(RealtimeSocketEvents.Connect)
        harness.transport.receive(RealtimeSocketEvents.RoomsJoined)
        harness.receiveMessage(seq = 89L)
        harness.receiveResume(currentSeq = 89L, horizon = "800")

        // Switch to server-2 under the same principal: server-2 starts fresh at 0 with no server-1 horizon.
        harness.client.connect(
            RealtimeConnectRequest(
                auth = RealtimeAuth(token = "tok-1", serverId = ServerId("server-2")),
                lastSeq = 0L,
                witness = user1,
            )
        )
        harness.transport.receive(RealtimeSocketEvents.Connect)
        harness.transport.receive(RealtimeSocketEvents.RoomsJoined)
        assertTrue("fresh server-2 must not emit sync:resume with server-1's cursor", harness.resumes().isEmpty())

        // Switch back to server-1 under the same principal: restores (lastSeq=89, horizon="800") and emits sync:resume.
        harness.client.connect(
            RealtimeConnectRequest(
                auth = RealtimeAuth(token = "tok-1", serverId = ServerId("server-1")),
                lastSeq = 0L,
                witness = user1,
            )
        )
        harness.transport.receive(RealtimeSocketEvents.Connect)
        harness.transport.receive(RealtimeSocketEvents.RoomsJoined)
        assertEquals(
            listOf(mapOf<String, Any>("lastSeq" to 89L, "sinceHorizon" to "800", "catchUp" to "refresh")),
            harness.resumes(),
        )

        // Switching principal wipes parked server cursors so user-2 never sees user-1's seq/horizon.
        harness.client.connect(
            RealtimeConnectRequest(
                auth = RealtimeAuth(token = "tok-2", serverId = ServerId("server-1")),
                lastSeq = 0L,
                witness = user2,
            )
        )
        harness.transport.receive(RealtimeSocketEvents.Connect)
        harness.transport.receive(RealtimeSocketEvents.RoomsJoined)
        assertEquals(1, harness.resumes().size)
    }
}
