package build.raft.app.network.sync

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ConversationKind
import build.raft.app.model.Message
import build.raft.app.model.MessageConversationContext
import build.raft.app.model.MessageNew
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncCoreMessageShadowTelemetryTest {

    private data class Sent(val serverId: String, val name: String, val attrs: JsonObject)

    private val secret = "top secret body text"

    private val payload = buildJsonObject {
        put("id", "m-1")
        put("seq", 7L)
        put("channelId", "c-1")
        put("senderType", "user")
        put("senderId", "u-1")
        put("senderName", "Private Person")
        put("content", secret)
        put("messageType", "chat")
        put("randomId", JsonNull)
        put("threadId", JsonNull)
        put("createdAt", "2026-07-11T20:00:00Z")
    }

    private val message: Message =
        (RealtimeEventMapper().map(RealtimeSocketEvents.MessageNew, payload) as MessageNew).message

    private var now = 1_000L
    private var server: String? = "server-a"
    private val sent = mutableListOf<Sent>()

    private fun telemetry(
        maxPerSignature: Int = SyncCoreShadowMaxPerSignature,
        maxEventsPerWindow: Int = SyncCoreShadowMaxEventsPerWindow,
    ) = SyncCoreMessageShadowTelemetry(
        currentServerId = { server },
        emit = { serverId, name, attrs -> sent += Sent(serverId, name, attrs) },
        nowMillis = { now },
        maxPerSignature = maxPerSignature,
        maxEventsPerWindow = maxEventsPerWindow,
    )

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content

    private fun JsonObject.num(key: String): Long? = this[key]?.jsonPrimitive?.long

    private val shadowEvents get() = sent.filter { it.name == "slock.web.message_merge_shadow" }

    private val transitions get() = sent.filter { it.name == "slock.state.transition" }

    private fun outcomes(): List<String?> = shadowEvents.map { it.attrs.str("outcome") }

    private fun JsonObject.obj(key: String): JsonObject = this[key] as JsonObject

    private val divergent = MessageShadowOutcome.Divergent(ProductionFace.MessageNew, listOf("body", "author"))

    @Test
    fun parityIsCountedNotSentAndTheSummaryCarriesTheCounts() {
        val t = telemetry()
        repeat(10) { t.record(MessageShadowOutcome.Parity, message) }
        t.record(divergent, message)
        t.record(MessageShadowOutcome.DecodeFailed(ProductionFace.MessageNew, setOf("seq")), message)
        t.record(MessageShadowOutcome.ProjectionRejected(ProductionFace.EnrichedUpdated), message)

        // One `active`, then one event per non-parity result: no per-message parity event.
        assertEquals(listOf("active", "diverged", "error", "error"), outcomes())
        assertTrue(sent.all { it.serverId == "server-a" })
        // Each sent non-parity result also names its message on a state transition.
        assertEquals(3, transitions.size)

        now += 5_000L
        t.flushSummary()
        val summary = sent.last().attrs
        assertEquals("summary", summary.str("outcome"))
        assertEquals(10L, summary.num("match_count"))
        assertEquals(1L, summary.num("diverged_count"))
        assertEquals(2L, summary.num("error_count"))
        assertEquals(13L, summary.num("compared_count"))
        assertEquals(0L, summary.num("dropped_count"))
        assertEquals(0L, summary.num("suppressed_count"))
        assertEquals(1L, summary.num("sample_rate"))
        assertEquals(5_000L, summary.num("window_ms"))
        assertEquals("background", summary.str("summary_reason"))
        assertEquals(SyncCoreShadowCompareKind, summary.str("compare_kind"))

        // A window holds its own counts: the next summary starts again from zero, and an empty one is not sent.
        val before = sent.size
        t.flushSummary()
        assertEquals(before, sent.size)
        t.record(MessageShadowOutcome.Parity, message)
        t.flushSummary()
        assertEquals(1L, sent.last().attrs.num("match_count"))
        assertEquals(1L, sent.last().attrs.num("compared_count"))
        assertEquals(1, outcomes().count { it == "active" }, "active is sent once per process")
    }

    @Test
    fun anOldWindowIsSummarizedAtTheNextCompare() {
        val t = telemetry()
        t.record(MessageShadowOutcome.Parity, message)
        now += SyncCoreShadowSummaryIntervalMillis
        t.record(MessageShadowOutcome.Parity, message)
        val summary = shadowEvents.single { it.attrs.str("outcome") == "summary" }.attrs
        assertEquals("interval", summary.str("summary_reason"))
        assertEquals(1L, summary.num("match_count"))
    }

    @Test
    fun divergenceEventsCarryTypeMessageIdAndConversationKind() {
        val t = telemetry()
        t.record(divergent, message.copy(conversationContext = MessageConversationContext(channelKind = ConversationKind.DirectMessage)))
        t.record(MessageShadowOutcome.DecodeFailed(ProductionFace.EnrichedUpdated, setOf("seq", "id")), message)

        val diverged = sent.single { it.attrs.str("outcome") == "diverged" }.attrs
        assertEquals("divergent", diverged.str("shadow_result"))
        assertEquals("message_new", diverged.str("face"))
        assertEquals("author,body", diverged.str("diff_fields"))
        assertEquals(2L, diverged.num("diff_count"))
        assertNull(diverged["message_id"], "the shadow event carries no ids")
        assertEquals("dm", diverged.str("conversation_kind"))
        assertEquals(1L, diverged.num("signature_seen"))
        assertEquals(1L, diverged.num("compared_count"))

        val error = sent.single { it.attrs.str("outcome") == "error" }.attrs
        assertEquals("decode_failed", error.str("error_name"))
        assertEquals("decode_failed", error.str("shadow_result"))
        assertEquals("enriched_updated", error.str("face"))
        assertEquals("id,seq", error.str("missing_fields"))
        assertNull(error["message_id"])
        assertEquals("unknown", error.str("conversation_kind"))
        assertNull(error["diff_fields"])

        // The id goes on `slock.state.transition`, in the web's key / meta shape.
        assertEquals(2, transitions.size)
        val first = transitions[0].attrs
        assertEquals("messages", first.obj("key").str("domain"))
        assertEquals("messages:sync_core_shadow", first.obj("key").str("event"))
        assertEquals("conflict", first.obj("key").str("outcome"))
        assertEquals("m-1", first.obj("key").str("entityId"))
        assertEquals(
            "result=divergent;face=message_new;fields=author,body;signature_seen=1;compare_kind=realtime_decode",
            first.obj("meta").str("outcomeDetail"),
        )
        assertEquals(1L, first.obj("meta").num("touched"))
        assertEquals(
            "result=decode_failed;face=enriched_updated;fields=id,seq;signature_seen=1;compare_kind=realtime_decode",
            transitions[1].attrs.obj("meta").str("outcomeDetail"),
        )
    }

    @Test
    fun eachSignatureIsSentAtMostItsCapAndTheRestAreCounted() {
        val t = telemetry(maxPerSignature = 2)
        repeat(5) { t.record(divergent, message) }
        // Another field set is another signature.
        t.record(MessageShadowOutcome.Divergent(ProductionFace.MessageNew, listOf("seq")), message)

        val diverged = shadowEvents.filter { it.attrs.str("outcome") == "diverged" }
        assertEquals(3, diverged.size)
        assertEquals(3, transitions.size, "the state transition follows the same caps")
        assertEquals(listOf(1L, 2L, 1L), diverged.map { it.attrs.num("signature_seen") })

        t.flushSummary()
        assertEquals(6L, sent.last().attrs.num("diverged_count"))
        assertEquals(3L, sent.last().attrs.num("suppressed_count"))

        // The caps start again with the next window.
        t.record(divergent, message)
        assertEquals("diverged", shadowEvents.last().attrs.str("outcome"))
        assertEquals(1L, shadowEvents.last().attrs.num("signature_seen"))
    }

    @Test
    fun aWindowSendsAtMostItsEventCap() {
        val t = telemetry(maxEventsPerWindow = 3)
        repeat(10) { i -> t.record(MessageShadowOutcome.Divergent(ProductionFace.MessageNew, listOf("f$i")), message) }
        assertEquals(3, outcomes().count { it == "diverged" })
        assertEquals(3, transitions.size)
        t.flushSummary()
        assertEquals(10L, sent.last().attrs.num("diverged_count"))
        assertEquals(7L, sent.last().attrs.num("suppressed_count"))
    }

    @Test
    fun withoutAServerNothingIsSentAndTheCountsWait() {
        server = null
        val t = telemetry()
        t.record(MessageShadowOutcome.Parity, message)
        t.record(divergent, message)
        t.flushSummary()
        assertTrue(sent.isEmpty())

        server = "server-b"
        t.flushSummary()
        val summary = sent.single().attrs
        assertEquals("server-b", sent.single().serverId)
        assertEquals(1L, summary.num("match_count"))
        assertEquals(1L, summary.num("diverged_count"))
        assertEquals(1L, summary.num("suppressed_count"))
    }

    @Test
    fun aFailingEmitterNeverThrows() {
        val t = SyncCoreMessageShadowTelemetry(
            currentServerId = { "server-a" },
            emit = { _, _, _ -> error("boom") },
            nowMillis = { now },
        )
        t.record(divergent, message)
        t.flushSummary()
    }

    @Test
    fun noEventCarriesMessageContentOrNames() {
        val observer = SyncCoreMessageShadowObserver(
            // Fails the decode: the observer reports `decode_failed` for this message.
            decodeWire = { _, _, onViolation ->
                onViolation(MessageWireCanonicalViolation(ProductionFace.MessageNew, setOf("seq")))
                null
            },
            telemetry = telemetry(),
        )
        observer.observe(RealtimeSocketEvents.MessageNew, payload, message)
        val t = telemetry()
        t.record(divergent, message)
        t.record(MessageShadowOutcome.EnvelopeRoundTripDivergent(ProductionFace.MessageNew, listOf("content")), message)
        t.record(MessageShadowOutcome.EnvelopeDecodeFailed(ProductionFace.MessageNew), message)
        t.flushSummary()

        assertTrue(sent.any { it.attrs.str("error_name") == "decode_failed" }, "the observer reports through the telemetry")
        val allowed = setOf(
            "outcome", "shadow_result", "face", "diff_fields", "diff_count", "error_name", "missing_fields",
            "conversation_kind", "signature_seen", "sample_rate", "compare_kind", "compared_count",
            "dropped_count", "match_count", "diverged_count", "error_count", "suppressed_count", "window_ms",
            "summary_reason",
        )
        for (event in shadowEvents) {
            assertTrue(allowed.containsAll(event.attrs.keys), "unexpected keys ${event.attrs.keys - allowed}")
        }
        for (event in transitions) {
            assertEquals(setOf("key", "meta"), event.attrs.keys)
            assertEquals(setOf("domain", "event", "outcome", "entityId"), event.attrs.obj("key").keys)
            assertEquals(setOf("outcomeDetail", "touched", "timestamp"), event.attrs.obj("meta").keys)
        }
        for (event in sent) {
            val values = event.attrs.values.flatMap { (it as? JsonObject)?.values ?: listOf(it) }
            for (value in values) {
                val text = (value as JsonPrimitive).content
                assertFalse(text.contains(secret), "${event.name} carries the message content")
                assertFalse(text.contains("Private Person"), "${event.name} carries the sender name")
                assertFalse(text.contains("u-1"), "${event.name} carries the sender id")
            }
        }
    }
}
