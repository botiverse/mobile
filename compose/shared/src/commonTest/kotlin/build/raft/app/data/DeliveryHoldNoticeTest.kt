package build.raft.app.data

import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentProviderLimitHoldKind
import build.raft.app.model.AgentProviderLimitWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Mirrors `packages/shared/src/deliveryHoldNotice.test.ts` (botiverse/slock #17582) plus mobile
 * wire-metadata projection (`WireActionCardMetadata` -> `toMessageItemMetadata` -> `deliveryHoldNoticeOf`).
 */
class DeliveryHoldNoticeTest {
    private val lenientJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val strictJson = Json { ignoreUnknownKeys = true; coerceInputValues = false }

    @Test
    fun readsValidHeldLongAndRecoveredNotices() {
        val heldRaw =
            Json.parseToJsonElement(
                """
                {
                  "kind": "delivery-hold-notice",
                  "version": 1,
                  "notice": "held_long",
                  "computerName": "mac-mini",
                  "agents": [
                    { "id": "a1", "name": "alice", "runtime": "claude", "model": "claude-opus-4-6" },
                    { "id": "a2", "name": "bob", "runtime": "codex", "model": null }
                  ],
                  "reason": "provider_limit",
                  "detail": "quota_exhausted",
                  "window": "seven_day_opus",
                  "model": "Fable",
                  "untilMs": 1795534200000,
                  "futureField": "ignored"
                }
                """.trimIndent()
            )
        val held = readDeliveryHoldNotice(heldRaw)
        assertEquals(
            DeliveryHoldNotice.HeldLong(
                computerName = "mac-mini",
                agents =
                    listOf(
                        DeliveryHoldNoticeAgent("a1", "alice", "claude", "claude-opus-4-6"),
                        DeliveryHoldNoticeAgent("a2", "bob", "codex", null),
                    ),
                reason = AgentDeliveryHoldReason.ProviderLimit,
                credentialDetail = null,
                providerLimitDetail = AgentProviderLimitHoldKind.QuotaExhausted,
                window = AgentProviderLimitWindow.SevenDayOpus,
                model = "Fable",
                untilMs = 1795534200000L,
            ),
            held,
        )

        val recoveredRaw =
            Json.parseToJsonElement(
                """
                {
                  "kind": "delivery-hold-notice",
                  "version": 1,
                  "notice": "recovered",
                  "computerName": "mac-mini",
                  "agents": [
                    { "id": "a1", "name": "alice", "extra": 123 }
                  ],
                  "noticeAtMs": 1795543500000
                }
                """.trimIndent()
            )
        assertEquals(
            DeliveryHoldNotice.Recovered(
                computerName = "mac-mini",
                agents = listOf(DeliveryHoldNoticeAgentRef("a1", "alice")),
                noticeAtMs = 1795543500000L,
            ),
            readDeliveryHoldNotice(recoveredRaw),
        )
    }

    @Test
    fun rejectsMalformedOrUnsupportedNotices() {
        val cases =
            listOf(
                "null",
                "123",
                "[]",
                """{"kind":"channel-announcement","version":1}""",
                """{"kind":"action-card","version":1}""",
                // Wrong / missing / non-numeric version
                """{"kind":"delivery-hold-notice","notice":"recovered","computerName":"box","agents":[{"id":"a","name":"alice"}],"noticeAtMs":1000}""",
                """{"kind":"delivery-hold-notice","version":2,"notice":"recovered","computerName":"box","agents":[{"id":"a","name":"alice"}],"noticeAtMs":1000}""",
                """{"kind":"delivery-hold-notice","version":0,"notice":"recovered","computerName":"box","agents":[{"id":"a","name":"alice"}],"noticeAtMs":1000}""",
                """{"kind":"delivery-hold-notice","version":"1","notice":"recovered","computerName":"box","agents":[{"id":"a","name":"alice"}],"noticeAtMs":1000}""",
                """{"kind":"delivery-hold-notice","version":1.5,"notice":"recovered","computerName":"box","agents":[{"id":"a","name":"alice"}],"noticeAtMs":1000}""",
                // Unknown notice type / blank computerName / empty or invalid agents
                """{"kind":"delivery-hold-notice","version":1,"notice":"held_short","computerName":"box","agents":[{"id":"a","name":"alice","runtime":"claude"}],"reason":"provider_limit"}""",
                """{"kind":"delivery-hold-notice","version":1,"notice":"recovered","computerName":"   ","agents":[{"id":"a","name":"alice"}],"noticeAtMs":1000}""",
                """{"kind":"delivery-hold-notice","version":1,"notice":"recovered","computerName":"box","agents":[],"noticeAtMs":1000}""",
                """{"kind":"delivery-hold-notice","version":1,"notice":"recovered","computerName":"box","agents":"a","noticeAtMs":1000}""",
                // Missing runtime on held_long, unknown reason, missing/invalid noticeAtMs on recovered
                """{"kind":"delivery-hold-notice","version":1,"notice":"held_long","computerName":"box","agents":[{"id":"a","name":"alice"}],"reason":"provider_limit"}""",
                """{"kind":"delivery-hold-notice","version":1,"notice":"held_long","computerName":"box","agents":[{"id":"a","name":"alice","runtime":"claude"}],"reason":"over_budget"}""",
                """{"kind":"delivery-hold-notice","version":1,"notice":"recovered","computerName":"box","agents":[{"id":"a","name":"alice"}]}""",
                """{"kind":"delivery-hold-notice","version":1,"notice":"recovered","computerName":"box","agents":[{"id":"a","name":"alice"}],"noticeAtMs":"1000"}""",
                """{"kind":"delivery-hold-notice","version":1,"notice":"recovered","computerName":"box","agents":[{"id":"a","name":"alice"}],"noticeAtMs":-1}""",
            )
        cases.forEach { raw ->
            assertNull(readDeliveryHoldNotice(Json.parseToJsonElement(raw)), "expected null for $raw")
        }
    }

    @Test
    fun dropsUnknownOrMismatchedOptionalFieldsAndFiltersBadAgents() {
        val mismatchedProvider =
            readDeliveryHoldNotice(
                Json.parseToJsonElement(
                    """
                    {
                      "kind": "delivery-hold-notice",
                      "version": 1,
                      "notice": "held_long",
                      "computerName": "box",
                      "agents": [
                        { "id": "", "name": "bad", "runtime": "claude" },
                        { "id": "a1", "name": "alice", "runtime": "claude", "model": "   " }
                      ],
                      "reason": "provider_limit",
                      "detail": "billing",
                      "window": "thirty_day",
                      "model": "${"x".repeat(65)}",
                      "untilMs": -100
                    }
                    """.trimIndent()
                )
            )
        assertEquals(
            DeliveryHoldNotice.HeldLong(
                computerName = "box",
                agents = listOf(DeliveryHoldNoticeAgent("a1", "alice", "claude", null)),
                reason = AgentDeliveryHoldReason.ProviderLimit,
                credentialDetail = null,
                providerLimitDetail = null,
                window = null,
                model = null,
                untilMs = null,
            ),
            mismatchedProvider,
        )

        val credentialWithProviderExtras =
            readDeliveryHoldNotice(
                Json.parseToJsonElement(
                    """
                    {
                      "kind": "delivery-hold-notice",
                      "version": 1,
                      "notice": "held_long",
                      "computerName": "box",
                      "agents": [
                        { "id": "a1", "name": "alice", "runtime": "claude", "model": "opus" }
                      ],
                      "reason": "credential_invalid",
                      "detail": "user_reauth",
                      "window": "five_hour",
                      "model": "Fable",
                      "untilMs": 1795534200000
                    }
                    """.trimIndent()
                )
            )
        assertEquals(
            DeliveryHoldNotice.HeldLong(
                computerName = "box",
                agents = listOf(DeliveryHoldNoticeAgent("a1", "alice", "claude", "opus")),
                reason = AgentDeliveryHoldReason.CredentialInvalid,
                credentialDetail = AgentCredentialHoldReason.UserReauth,
                providerLimitDetail = null,
                window = null,
                model = null,
                untilMs = null,
            ),
            credentialWithProviderExtras,
        )

        val trimmedModel =
            readDeliveryHoldNotice(
                Json.parseToJsonElement(
                    """
                    {
                      "kind": "delivery-hold-notice",
                      "version": 1,
                      "notice": "held_long",
                      "computerName": "box",
                      "agents": [{ "id": "a1", "name": "alice", "runtime": "claude" }],
                      "reason": "provider_limit",
                      "detail": "quota_exhausted",
                      "model": "  ${"m".repeat(64)}  "
                    }
                    """.trimIndent()
                )
            ) as DeliveryHoldNotice.HeldLong
        assertEquals("m".repeat(64), trimmedModel.model)
    }

    @Test
    fun wireActionCardMetadataRoundTripsAndToleratesMalformedVersion() {
        val heldJson =
            """
            {
              "kind": "delivery-hold-notice",
              "version": 1,
              "notice": "held_long",
              "computerName": "mac-mini",
              "agents": [{ "id": "a1", "name": "alice", "runtime": "claude", "model": "opus" }],
              "reason": "provider_limit",
              "detail": "quota_exhausted",
              "window": "five_hour",
              "model": "Fable",
              "untilMs": 1795534200000,
              "unknownFutureKey": { "nested": true }
            }
            """.trimIndent()
        listOf(lenientJson, strictJson).forEach { codec ->
            val wire = codec.decodeFromString(WireActionCardMetadata.serializer(), heldJson)
            val metadata = wire.toMessageItemMetadata()
            assertTrue(metadata.isNotEmpty())
            assertTrue(metadata.keys.all(::isDeliveryHoldNoticeMetadataKey))
            assertFalse(isDeliveryHoldNoticeMetadataKey("otherKey"))
            val decoded = deliveryHoldNoticeOf(metadata)
            assertEquals(wire.deliveryHoldNotice(), decoded)
        }

        // Malformed non-integer version must NOT throw when decoding WireActionCardMetadata;
        // it cleanly produces empty metadata so the UI falls back to the stored English text.
        listOf(
            """{"kind":"delivery-hold-notice","version":"1","notice":"recovered","computerName":"box","agents":[{"id":"a1","name":"alice"}],"noticeAtMs":1000}""",
            """{"kind":"delivery-hold-notice","version":1.5,"notice":"recovered","computerName":"box","agents":[{"id":"a1","name":"alice"}],"noticeAtMs":1000}""",
            """{"kind":"delivery-hold-notice","version":2,"notice":"recovered","computerName":"box","agents":[{"id":"a1","name":"alice"}],"noticeAtMs":1000}""",
        ).forEach { bad ->
            listOf(lenientJson, strictJson).forEach { codec ->
                val wire = codec.decodeFromString(WireActionCardMetadata.serializer(), bad)
                assertNull(wire.deliveryHoldNotice(), "expected null notice for $bad")
                assertTrue(wire.toMessageItemMetadata().isEmpty(), "expected empty metadata for $bad")
            }
        }
    }

    @Test
    fun deliveryHoldNoticeOfReturnsNullForCorruptStoredJson() {
        assertNull(deliveryHoldNoticeOf(emptyMap()))
        assertNull(deliveryHoldNoticeOf(mapOf("deliveryHoldNotice.json" to "not-json")))
        assertNull(
            deliveryHoldNoticeOf(
                mapOf("deliveryHoldNotice.json" to JsonObject(mapOf("kind" to JsonPrimitive("other"))).toString())
            )
        )
    }
}
