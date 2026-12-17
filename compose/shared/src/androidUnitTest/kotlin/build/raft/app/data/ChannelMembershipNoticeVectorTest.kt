package build.raft.app.data

import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadSystemMessageCategory
import build.raft.app.thread.expandedSystemDetails
import build.raft.app.thread.threadSystemMessageCategory
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Runs every case of the vendored shared channel-membership.v1 vector (botiverse/slock 55fa41de,
 * #19388, `packages/shared/src/channelMembershipNotice.v1.vector.json`, pinned by
 * scripts/check_channel_membership_notice_v1_vector.sh and verified by SHA-256 directly below)
 * through the App's reader ([readChannelMembershipNotice]), English record formatter
 * ([channelMembershipNoticeEnglish]) and the path a row takes from the wire to the timeline
 * (`actionMetadata` -> [WireActionCardMetadata] -> projected metadata -> [channelMembershipNoticeOf]),
 * including [WireActionCardMetadataSerializer] encode/decode round-trip of the string `"action"`
 * key alongside existing object-`"action"` cards.
 */
class ChannelMembershipNoticeVectorTest {
    private val vectorBytes by lazy { resource("/channelmembershipnotice/channelMembershipNotice.v1.vector.json") }
    private val vector by lazy { Json.parseToJsonElement(vectorBytes.decodeToString()).jsonObject }
    private val cases by lazy { vector.getValue("cases").jsonArray.map { it.jsonObject } }
    private val coercingWireJson =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    private val strictWireJson =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = false
        }
    private val defaultsWireJson =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    @Test
    fun theVectorMatchesPinnedSha256AndContract() {
        val digest = MessageDigest.getInstance("SHA-256").digest(vectorBytes).joinToString("") { "%02x".format(it) }
        assertEquals(EXPECTED_VECTOR_SHA256, digest, "channelMembershipNotice.v1.vector.json drifted from pinned SHA-256")
        val recorded =
            resource("/channelmembershipnotice/channelMembershipNotice.v1.vector.sha256")
                .decodeToString()
                .trim()
                .split(Regex("\\s+"))
        assertEquals(2, recorded.size)
        assertEquals(EXPECTED_VECTOR_SHA256, recorded[0])
        assertEquals("channelMembershipNotice.v1.vector.json", recorded[1])

        assertEquals("channel-membership.v1", vector.getValue("contract").jsonPrimitive.content)
        val names = cases.map { it.string("name") }
        assertEquals(names.toSet().size, names.size, "case names are unique")
        val acceptedActions =
            cases
                .filter { it.string("verdict") == "accept" }
                .map { it.getValue("parsed").jsonObject.string("action") }
                .toSet()
        assertEquals(CHANNEL_MEMBERSHIP_NOTICE_ACTIONS.toSet(), acceptedActions)
        assertTrue(cases.any { it.string("verdict") == "refuse" })
    }

    @Test
    fun everyCaseReadsFormatsEnglishAndRoundTripsAsTheSharedReader() {
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = case.string("name")
            val notice = readChannelMembershipNotice(case.getValue("metadata"))
            when (case.string("verdict")) {
                "accept" -> {
                    if (notice == null) {
                        failures += "$name: refused, the shared reader accepts it"
                        continue
                    }
                    val parsed = case.getValue("parsed")
                    if (notice.toJsonObject() != parsed) {
                        failures += "$name: parsed ${notice.toJsonObject()} != $parsed"
                    }
                    val expectedEnglish = case.string("english")
                    val actualEnglish = channelMembershipNoticeEnglish(notice)
                    if (actualEnglish != expectedEnglish) {
                        failures += "$name: english '$actualEnglish' != '$expectedEnglish'"
                    }
                    val roundTripped = readChannelMembershipNotice(Json.parseToJsonElement(notice.toJsonObject().toString()))
                    if (roundTripped != notice) {
                        failures += "$name: round-trip $roundTripped != $notice"
                    }
                }
                "refuse" -> if (notice != null) failures += "$name: accepted $notice, the shared reader refuses it"
                else -> failures += "$name: unknown verdict"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun everyCaseTakesTheSameDecisionThroughTheMessageProjectionAndWireRoundTrip() {
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = case.string("name")
            val metadata = case.getValue("metadata")
            val expected = readChannelMembershipNotice(metadata)
            for ((label, json) in listOf("coerce=true" to coercingWireJson, "coerce=false" to strictWireJson, "encodeDefaults" to defaultsWireJson)) {
                val wire = json.decodeFromJsonElement(WireActionCardMetadata.serializer(), metadata)
                val projected = channelMembershipNoticeOf(wire.toMessageItemMetadata())
                if (projected != expected) {
                    failures += "$name ($label): projected $projected != read $expected"
                }
                // Re-encoding WireActionCardMetadata must restore `"action"` (never emit `"noticeAction"`).
                val reencoded = json.encodeToString(WireActionCardMetadata.serializer(), wire)
                val reencodedObj = Json.parseToJsonElement(reencoded).jsonObject
                if ("noticeAction" in reencodedObj) {
                    failures += "$name ($label): serialized leaked internal noticeAction key: $reencoded"
                }
                val redecoded = json.decodeFromString(WireActionCardMetadata.serializer(), reencoded)
                val reprojected = channelMembershipNoticeOf(redecoded.toMessageItemMetadata())
                if (reprojected != expected) {
                    failures += "$name ($label): wire round-trip $reprojected != read $expected"
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun strictBoundsTypeRulesAndSpoofedNoticeActionKeyHoldAcrossDirectReadAndProjection() {
        val userId = "9b1d2c3e-4f5a-4b6c-8d7e-0f1a2b3c4d5e"
        val astral500 = "😀".repeat(CHANNEL_MEMBERSHIP_NOTICE_LIMITS.maxFallbackLength)
        val astral501 = "😀".repeat(CHANNEL_MEMBERSHIP_NOTICE_LIMITS.maxFallbackLength + 1)

        val validCases =
            listOf(
                """{"kind":"channel-membership","version":1,"action":"added","subject":{"kind":"user","id":"$userId","fallback":"$astral500"}}""",
                """{"kind":"channel-membership","version":1.0,"action":"joined","subject":{"kind":"agent","id":"$userId","fallback":"Reef","extra":true},"extra":"ignored"}""",
            )
        for (raw in validCases) {
            val element = Json.parseToJsonElement(raw)
            val direct = assertNotNull(readChannelMembershipNotice(element), "expected accept for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertEquals(direct, channelMembershipNoticeOf(wire.toMessageItemMetadata()), "projected mismatch for $raw")
        }

        val invalidCases =
            listOf(
                """{"kind":"channel-membership","version":1,"action":"added","subject":{"kind":"user","id":"$userId","fallback":"$astral501"}}""",
                """{"kind":"channel-membership","version":1,"action":"added","subject":{"kind":"user","id":"$userId","fallback":"@carol"}}""",
                """{"kind":"channel-membership","version":1,"action":"added","subject":{"kind":"user","id":"$userId","fallback":"  @carol"}}""",
                """{"kind":"channel-membership","version":1,"action":"added","subject":{"kind":"user","id":"$userId","fallback":"\u00A0\u3000"}}""",
                """{"kind":"channel-membership","version":1,"action":"added","subject":{"kind":"user","id":"$userId","fallback":"one\u2028two"}}""",
                """{"kind":"channel-membership","version":1,"action":"added","subject":{"kind":"user","id":"$userId","serverId":null,"fallback":"carol"}}""",
                """{"kind":"channel-membership","version":1,"action":"joined_as_guest","subject":{"kind":"agent","id":"$userId","fallback":"Reef"}}""",
                """{"kind":"channel-membership","version":1,"action":{},"subject":{"kind":"user","id":"$userId","fallback":"carol"}}""",
                """{"kind":"channel-membership","version":1,"action":null,"subject":{"kind":"user","id":"$userId","fallback":"carol"}}""",
                """{"kind":"channel-membership","version":1,"noticeAction":"added","subject":{"kind":"user","id":"$userId","fallback":"carol"}}""",
                """{"kind":"channel-membership","version":"1","action":"added","subject":{"kind":"user","id":"$userId","fallback":"carol"}}""",
            )
        for (raw in invalidCases) {
            val element = Json.parseToJsonElement(raw)
            assertNull(readChannelMembershipNotice(element), "expected direct refusal for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertNull(channelMembershipNoticeOf(wire.toMessageItemMetadata()), "expected projected refusal for $raw")
        }
    }

    @Test
    fun theProjectedMetadataAndShapeKeysAreLeftOutOfDetailsAndGroupAsSystem() {
        val notice = checkNotNull(readChannelMembershipNotice(cases.first { it.string("verdict") == "accept" }.getValue("metadata")))
        val metadata = notice.toMessageMetadata()
        assertTrue(metadata.keys.all(::isChannelMembershipNoticeMetadataKey))
        assertEquals(notice, channelMembershipNoticeOf(metadata))
        assertNull(channelMembershipNoticeOf(mapOf(metadata.keys.single() to "{not json")))

        val row =
            RaftThreadMessageItem(
                id = "s1",
                authorId = "system",
                authorName = "system",
                messageType = "system",
                metadata = metadata + mapOf("kind" to CHANNEL_MEMBERSHIP_NOTICE_KIND, "version" to "1"),
                body = channelMembershipNoticeEnglish(notice),
            )
        assertEquals("", row.expandedSystemDetails())
        assertEquals(ThreadSystemMessageCategory.System, row.threadSystemMessageCategory())
    }

    private fun resource(path: String): ByteArray = checkNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes()

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private companion object {
        const val EXPECTED_VECTOR_SHA256 = "f6b7714d5ca883c5706d5f093b22cc11f2a32746e3a5482ed9ea08c83d0660c3"
    }
}
