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
 * Runs every case of the vendored shared channel-rename.v1 vector (botiverse/slock 55fa41de,
 * #19388, `packages/shared/src/channelRenameNotice.v1.vector.json`, pinned by
 * scripts/check_channel_rename_notice_v1_vector.sh and verified by SHA-256 directly below) through
 * the App's reader ([readChannelRenameNotice]), English record formatter
 * ([channelRenameNoticeEnglish]) and the path a row takes from the wire to the timeline
 * (`actionMetadata` -> [WireActionCardMetadata] -> projected metadata -> [channelRenameNoticeOf]).
 */
class ChannelRenameNoticeVectorTest {
    private val vectorBytes by lazy { resource("/channelrenamenotice/channelRenameNotice.v1.vector.json") }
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

    @Test
    fun theVectorMatchesPinnedSha256AndContract() {
        val digest = MessageDigest.getInstance("SHA-256").digest(vectorBytes).joinToString("") { "%02x".format(it) }
        assertEquals(EXPECTED_VECTOR_SHA256, digest, "channelRenameNotice.v1.vector.json drifted from pinned SHA-256")
        val recorded =
            resource("/channelrenamenotice/channelRenameNotice.v1.vector.sha256")
                .decodeToString()
                .trim()
                .split(Regex("\\s+"))
        assertEquals(2, recorded.size)
        assertEquals(EXPECTED_VECTOR_SHA256, recorded[0])
        assertEquals("channelRenameNotice.v1.vector.json", recorded[1])

        assertEquals("channel-rename.v1", vector.getValue("contract").jsonPrimitive.content)
        val names = cases.map { it.string("name") }
        assertEquals(names.toSet().size, names.size, "case names are unique")
        assertTrue(cases.any { it.string("verdict") == "accept" })
        assertTrue(cases.any { it.string("verdict") == "refuse" })
    }

    @Test
    fun everyCaseReadsFormatsEnglishAndRoundTripsAsTheSharedReader() {
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = case.string("name")
            val notice = readChannelRenameNotice(case.getValue("metadata"))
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
                    val actualEnglish = channelRenameNoticeEnglish(notice)
                    if (actualEnglish != expectedEnglish) {
                        failures += "$name: english '$actualEnglish' != '$expectedEnglish'"
                    }
                    val roundTripped = readChannelRenameNotice(Json.parseToJsonElement(notice.toJsonObject().toString()))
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
            val expected = readChannelRenameNotice(metadata)
            for ((label, json) in listOf("coerce=true" to coercingWireJson, "coerce=false" to strictWireJson)) {
                val wire = json.decodeFromJsonElement(WireActionCardMetadata.serializer(), metadata)
                val projected = channelRenameNoticeOf(wire.toMessageItemMetadata())
                if (projected != expected) {
                    failures += "$name ($label): projected $projected != read $expected"
                }
                val reencoded = json.encodeToString(WireActionCardMetadata.serializer(), wire)
                val redecoded = json.decodeFromString(WireActionCardMetadata.serializer(), reencoded)
                val reprojected = channelRenameNoticeOf(redecoded.toMessageItemMetadata())
                if (reprojected != expected) {
                    failures += "$name ($label): wire round-trip $reprojected != read $expected"
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun strictBoundsAndTypeRulesHoldAcrossDirectReadAndProjection() {
        val userId = "9b1d2c3e-4f5a-4b6c-8d7e-0f1a2b3c4d5e"
        val astral500 = "😀".repeat(CHANNEL_RENAME_NOTICE_LIMITS.maxChannelNameLength)
        val astral501 = "😀".repeat(CHANNEL_RENAME_NOTICE_LIMITS.maxChannelNameLength + 1)

        val validCases =
            listOf(
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"$astral500"},"oldName":"$astral500","newName":"new-channel"}""",
                """{"kind":"channel-rename","version":1.0,"actor":{"kind":"agent","id":"$userId","fallback":"Reef","extra":true},"oldName":"old","newName":"new","extra":"ignored"}""",
            )
        for (raw in validCases) {
            val element = Json.parseToJsonElement(raw)
            val direct = assertNotNull(readChannelRenameNotice(element), "expected accept for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertEquals(direct, channelRenameNoticeOf(wire.toMessageItemMetadata()), "projected mismatch for $raw")
        }

        val invalidCases =
            listOf(
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"$astral501"},"oldName":"old","newName":"new"}""",
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"alice"},"oldName":"$astral501","newName":"new"}""",
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"alice"},"oldName":"old","newName":"$astral501"}""",
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"@alice"},"oldName":"old","newName":"new"}""",
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"alice"},"oldName":"#old","newName":"new"}""",
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"alice"},"oldName":"old","newName":" #new"}""",
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"alice"},"oldName":"same","newName":"same"}""",
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"alice"},"oldName":"one\u2029two","newName":"new"}""",
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","fallback":"\u00A0\u3000"},"oldName":"old","newName":"new"}""",
                """{"kind":"channel-rename","version":1,"actor":{"kind":"user","id":"$userId","serverId":null,"fallback":"alice"},"oldName":"old","newName":"new"}""",
                """{"kind":"channel-rename","version":"1","actor":{"kind":"user","id":"$userId","fallback":"alice"},"oldName":"old","newName":"new"}""",
            )
        for (raw in invalidCases) {
            val element = Json.parseToJsonElement(raw)
            assertNull(readChannelRenameNotice(element), "expected direct refusal for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertNull(channelRenameNoticeOf(wire.toMessageItemMetadata()), "expected projected refusal for $raw")
        }
    }

    @Test
    fun theProjectedMetadataAndShapeKeysAreLeftOutOfDetailsAndGroupAsSystem() {
        val notice = checkNotNull(readChannelRenameNotice(cases.first { it.string("verdict") == "accept" }.getValue("metadata")))
        val metadata = notice.toMessageMetadata()
        assertTrue(metadata.keys.all(::isChannelRenameNoticeMetadataKey))
        assertEquals(notice, channelRenameNoticeOf(metadata))
        assertNull(channelRenameNoticeOf(mapOf(metadata.keys.single() to "{not json")))

        val row =
            RaftThreadMessageItem(
                id = "s1",
                authorId = "system",
                authorName = "system",
                messageType = "system",
                metadata = metadata + mapOf("kind" to CHANNEL_RENAME_NOTICE_KIND, "version" to "1"),
                body = channelRenameNoticeEnglish(notice),
            )
        assertEquals("", row.expandedSystemDetails())
        assertEquals(ThreadSystemMessageCategory.System, row.threadSystemMessageCategory())
    }

    private fun resource(path: String): ByteArray = checkNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes()

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private companion object {
        const val EXPECTED_VECTOR_SHA256 = "dc769e6ca6b7e361b4ff045b690296de0a9ee1c3992a254ad954098d90610031"
    }
}
