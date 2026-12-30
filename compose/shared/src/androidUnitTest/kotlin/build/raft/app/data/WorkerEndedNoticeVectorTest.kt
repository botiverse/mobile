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
 * Runs every case of the vendored shared worker-ended.v1 vector (botiverse/slock 625b6d51,
 * #19399 / #19954, `packages/shared/src/workerEndedNotice.v1.vector.json`, pinned by
 * scripts/check_worker_ended_notice_v1_vector.sh and verified by SHA-256 directly below) through
 * the App's reader ([readWorkerEndedNotice]), English record formatter ([workerEndedNoticeEnglish])
 * and the path a row takes from the wire to the timeline (`actionMetadata` ->
 * [WireActionCardMetadata] -> projected metadata -> [workerEndedNoticeOf]).
 */
class WorkerEndedNoticeVectorTest {
    private val vectorBytes by lazy { resource("/workerendednotice/workerEndedNotice.v1.vector.json") }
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
            coerceInputValues = true
            encodeDefaults = true
        }

    @Test
    fun theVectorMatchesPinnedSha256AndContract() {
        val digest = MessageDigest.getInstance("SHA-256").digest(vectorBytes).joinToString("") { "%02x".format(it) }
        assertEquals(EXPECTED_VECTOR_SHA256, digest, "workerEndedNotice.v1.vector.json drifted from pinned SHA-256")
        val recorded =
            resource("/workerendednotice/workerEndedNotice.v1.vector.sha256")
                .decodeToString()
                .trim()
                .split(Regex("\\s+"))
        assertEquals(2, recorded.size)
        assertEquals(EXPECTED_VECTOR_SHA256, recorded[0])
        assertEquals("workerEndedNotice.v1.vector.json", recorded[1])

        assertEquals("worker-ended.v1", vector.getValue("contract").jsonPrimitive.content)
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
            val notice = readWorkerEndedNotice(case.getValue("metadata"))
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
                    val actualEnglish = workerEndedNoticeEnglish(notice)
                    if (actualEnglish != expectedEnglish) {
                        failures += "$name: english '$actualEnglish' != '$expectedEnglish'"
                    }
                    val roundTripped = readWorkerEndedNotice(Json.parseToJsonElement(notice.toJsonObject().toString()))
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
        val forbiddenInternalFlags =
            listOf(
                "\"previousAssigneePresent\"",
                "\"backlogReasonPresent\"",
                "\"channelNamePresent\"",
                "\"stoppedByPresent\"",
                "\"waitingOnPresent\"",
                "\"notePresent\"",
                "\"noteTruncatedPresent\"",
                "\"heldMsPresent\"",
                "\"failureClassPresent\"",
                "\"refusalCategoryPresent\"",
            )
        for (case in cases) {
            val name = case.string("name")
            val metadata = case.getValue("metadata")
            val expected = readWorkerEndedNotice(metadata)
            for ((label, json) in listOf(
                "coerce=true" to coercingWireJson,
                "coerce=false" to strictWireJson,
                "encodeDefaults=true" to defaultsWireJson,
            )) {
                val wire = json.decodeFromJsonElement(WireActionCardMetadata.serializer(), metadata)
                val projected = workerEndedNoticeOf(wire.toMessageItemMetadata())
                if (projected != expected) {
                    failures += "$name ($label): projected $projected != read $expected"
                }
                val reencoded = json.encodeToString(WireActionCardMetadata.serializer(), wire)
                val leaked = forbiddenInternalFlags.firstOrNull { it in reencoded }
                if (leaked != null) {
                    failures += "$name ($label): reencoded wire JSON leaked internal flag $leaked"
                }
                val redecoded = json.decodeFromString(WireActionCardMetadata.serializer(), reencoded)
                val reprojected = workerEndedNoticeOf(redecoded.toMessageItemMetadata())
                if (reprojected != expected) {
                    failures += "$name ($label): wire round-trip $reprojected != read $expected"
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun strictBoundsNullsAndTypeRulesHoldAcrossDirectReadAndProjection() {
        val agentId = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
        val worker64 = "😀".repeat(WORKER_ENDED_NOTICE_LIMITS.maxWorkerLength)
        val worker65 = "😀".repeat(WORKER_ENDED_NOTICE_LIMITS.maxWorkerLength + 1)
        val handle500 = "😀".repeat(WORKER_ENDED_NOTICE_LIMITS.maxHandleLength)
        val handle501 = "😀".repeat(WORKER_ENDED_NOTICE_LIMITS.maxHandleLength + 1)
        val note500 = "😀".repeat(WORKER_ENDED_NOTICE_LIMITS.maxNoteLength)
        val note501 = "😀".repeat(WORKER_ENDED_NOTICE_LIMITS.maxNoteLength + 1)

        val validCases =
            listOf(
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"$worker64","parent":{"kind":"agent","id":"$agentId","fallback":"$handle500"},"reason":"done","durationMs":0,"note":"$note500","noteTruncated":true,"handedBack":0}""",
                """{"kind":"worker-ended","version":1.0,"event":"undelegated","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef","extra":true},"heldMs":0,"extra":"ignored"}""",
            )
        for (raw in validCases) {
            val element = Json.parseToJsonElement(raw)
            val direct = assertNotNull(readWorkerEndedNotice(element), "expected accept for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertEquals(direct, workerEndedNoticeOf(wire.toMessageItemMetadata()), "projected mismatch for $raw")
        }

        val invalidCases =
            listOf(
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"$worker65","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w 1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1\u0000","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"$handle501"},"reason":"done","durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef\u0000"},"reason":"done","durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"@Reef"},"reason":"done","durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"note":"$note501","handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"note":"bad\u0000note","handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"note":null,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"note":"ok","noteTruncated":null,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"note":"ok","noteTruncated":false,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"stopped_by","stoppedBy":null,"durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"waiting_on","waitingOn":null,"durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"undelegated","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"heldMs":null}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":9007199254740992,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"handedBack":true}""",
                """{"kind":"worker-ended","version":"1","event":"ended","worker":"w1","parent":{"kind":"agent","id":"$agentId","fallback":"Reef"},"reason":"done","durationMs":60000,"handedBack":0}""",
            )
        for (raw in invalidCases) {
            val element = Json.parseToJsonElement(raw)
            assertNull(readWorkerEndedNotice(element), "expected direct refusal for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertNull(workerEndedNoticeOf(wire.toMessageItemMetadata()), "expected projected refusal for $raw")
        }
    }

    @Test
    fun theProjectedMetadataAndShapeKeysAreLeftOutOfDetailsAndGroupAsSystem() {
        val notice = checkNotNull(readWorkerEndedNotice(cases.first { it.string("verdict") == "accept" }.getValue("metadata")))
        val metadata = notice.toMessageMetadata()
        assertTrue(metadata.keys.all(::isWorkerEndedNoticeMetadataKey))
        assertEquals(notice, workerEndedNoticeOf(metadata))
        assertNull(workerEndedNoticeOf(mapOf(metadata.keys.single() to "{not json")))

        val row =
            RaftThreadMessageItem(
                id = "s1",
                authorId = "system",
                authorName = "system",
                messageType = "system",
                systemSubtype = WORKER_ENDED_RECORD_SUBTYPE,
                metadata = metadata + mapOf("kind" to WORKER_ENDED_NOTICE_KIND, "version" to "1"),
                body = workerEndedNoticeEnglish(notice),
            )
        assertEquals("", row.expandedSystemDetails())
        assertEquals(ThreadSystemMessageCategory.System, row.threadSystemMessageCategory())
    }

    @Test
    fun modelRefusedWorkerEndedFieldsParseFormatAndValidateAcrossDirectAndWire() {
        val agentId = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
        val cases =
            listOf(
                Triple(
                    """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":{"kind":"agent","id":"$agentId","fallback":"Sage"},"reason":"turn_failed","failureClass":"ModelRefusedError","durationMs":720000,"handedBack":0}""",
                    null,
                    "Worker w6 of @Sage stopped (blocked by a safety check) after 12m: no note",
                ),
                Triple(
                    """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":{"kind":"agent","id":"$agentId","fallback":"Sage"},"reason":"turn_failed","failureClass":"ModelRefusedError","refusalCategory":"cyber","durationMs":720000,"handedBack":0}""",
                    build.raft.app.model.AgentFailedTurnRefusalCategory.Cyber,
                    "Worker w6 of @Sage stopped (blocked by a cybersecurity safety check) after 12m: no note",
                ),
                Triple(
                    """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":{"kind":"agent","id":"$agentId","fallback":"Sage"},"reason":"turn_failed","failureClass":"ModelRefusedError","refusalCategory":"bio","durationMs":720000,"handedBack":0}""",
                    build.raft.app.model.AgentFailedTurnRefusalCategory.Bio,
                    "Worker w6 of @Sage stopped (blocked by a biosecurity safety check) after 12m: no note",
                ),
            )
        for ((raw, expectedCategory, expectedEnglish) in cases) {
            val element = Json.parseToJsonElement(raw)
            val direct = assertNotNull(readWorkerEndedNotice(element) as? WorkerEndedNotice.Ended, "expected accept for $raw")
            assertEquals("ModelRefusedError", direct.failureClass)
            assertEquals(expectedCategory, direct.refusalCategory)
            assertEquals(expectedEnglish, workerEndedNoticeEnglish(direct))
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertEquals(direct, workerEndedNoticeOf(wire.toMessageItemMetadata()))
            assertEquals(direct, readWorkerEndedNotice(direct.toJsonObject()))
        }

        val invalidRefusalPayloads =
            listOf(
                // failureClass is only valid when reason == turn_failed
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":{"kind":"agent","id":"$agentId","fallback":"Sage"},"reason":"exited","failureClass":"ModelRefusedError","durationMs":60000,"handedBack":0}""",
                // refusalCategory requires failureClass == ModelRefusedError
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":{"kind":"agent","id":"$agentId","fallback":"Sage"},"reason":"turn_failed","refusalCategory":"cyber","durationMs":60000,"handedBack":0}""",
                // unknown failureClass or refusalCategory
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":{"kind":"agent","id":"$agentId","fallback":"Sage"},"reason":"turn_failed","failureClass":"RuntimeError","durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":{"kind":"agent","id":"$agentId","fallback":"Sage"},"reason":"turn_failed","failureClass":"ModelRefusedError","refusalCategory":"other","durationMs":60000,"handedBack":0}""",
                // explicit nulls are refused
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":{"kind":"agent","id":"$agentId","fallback":"Sage"},"reason":"turn_failed","failureClass":null,"durationMs":60000,"handedBack":0}""",
                """{"kind":"worker-ended","version":1,"event":"ended","worker":"w6","parent":{"kind":"agent","id":"$agentId","fallback":"Sage"},"reason":"turn_failed","failureClass":"ModelRefusedError","refusalCategory":null,"durationMs":60000,"handedBack":0}""",
            )
        for (raw in invalidRefusalPayloads) {
            val element = Json.parseToJsonElement(raw)
            assertNull(readWorkerEndedNotice(element), "expected direct refusal for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertNull(workerEndedNoticeOf(wire.toMessageItemMetadata()), "expected projected refusal for $raw")
        }
    }

    private fun resource(path: String): ByteArray = checkNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes()

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private companion object {
        const val EXPECTED_VECTOR_SHA256 = "4cbce28732599a67f2748d403f247cbfa3d33bd5b408e776c7cc084c7a91b99a"
    }
}
