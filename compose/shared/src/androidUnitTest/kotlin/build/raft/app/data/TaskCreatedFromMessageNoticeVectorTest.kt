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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Runs every case of the vendored shared task-created-from-message.v1 vector (botiverse/slock
 * 75955ca1, #19394, `packages/shared/src/taskCreatedFromMessageNotice.v1.vector.json`, pinned by
 * scripts/check_task_created_from_message_notice_v1_vector.sh and verified by SHA-256 directly
 * below) through the App's reader ([readTaskCreatedFromMessageNotice]), English record formatter
 * ([taskCreatedFromMessageNoticeEnglish]) and the path a row takes from the wire to the timeline
 * (`actionMetadata` -> [WireActionCardMetadata] -> projected metadata ->
 * [taskCreatedFromMessageNoticeOf]).
 */
class TaskCreatedFromMessageNoticeVectorTest {
    private val vectorBytes by lazy { resource("/taskcreatedfrommessagenotice/taskCreatedFromMessageNotice.v1.vector.json") }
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
        assertEquals(EXPECTED_VECTOR_SHA256, digest, "taskCreatedFromMessageNotice.v1.vector.json drifted from pinned SHA-256")
        val recorded =
            resource("/taskcreatedfrommessagenotice/taskCreatedFromMessageNotice.v1.vector.sha256")
                .decodeToString()
                .trim()
                .split(Regex("\\s+"))
        assertEquals(2, recorded.size)
        assertEquals(EXPECTED_VECTOR_SHA256, recorded[0])
        assertEquals("taskCreatedFromMessageNotice.v1.vector.json", recorded[1])

        assertEquals("task-created-from-message.v1", vector.getValue("contract").jsonPrimitive.content)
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
            val notice = readTaskCreatedFromMessageNotice(case.getValue("metadata"))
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
                    val actualEnglish = taskCreatedFromMessageNoticeEnglish(notice)
                    if (actualEnglish != expectedEnglish) {
                        failures += "$name: english '$actualEnglish' != '$expectedEnglish'"
                    }
                    val roundTripped = readTaskCreatedFromMessageNotice(Json.parseToJsonElement(notice.toJsonObject().toString()))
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
            val expected = readTaskCreatedFromMessageNotice(metadata)
            for ((label, json) in listOf(
                "coerce=true" to coercingWireJson,
                "coerce=false" to strictWireJson,
                "encodeDefaults=true" to defaultsWireJson,
            )) {
                val wire = json.decodeFromJsonElement(WireActionCardMetadata.serializer(), metadata)
                val projected = taskCreatedFromMessageNoticeOf(wire.toMessageItemMetadata())
                if (projected != expected) {
                    failures += "$name ($label): projected $projected != read $expected"
                }
                val reencoded = json.encodeToString(WireActionCardMetadata.serializer(), wire)
                if ("\"channelNamePresent\"" in reencoded || "\"previousAssigneePresent\"" in reencoded || "\"backlogReasonPresent\"" in reencoded) {
                    failures += "$name ($label): reencoded wire JSON leaked internal presence flag"
                }
                val redecoded = json.decodeFromString(WireActionCardMetadata.serializer(), reencoded)
                val reprojected = taskCreatedFromMessageNoticeOf(redecoded.toMessageItemMetadata())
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
        val astral500 = "😀".repeat(TASK_CREATED_FROM_MESSAGE_NOTICE_LIMITS.maxTitleLength)
        val astral501 = "😀".repeat(TASK_CREATED_FROM_MESSAGE_NOTICE_LIMITS.maxTitleLength + 1)
        val tasks50 = (1..TASK_CREATED_FROM_MESSAGE_NOTICE_LIMITS.maxTasks).joinToString(",") { """{"taskNumber":$it,"title":"Task $it"}""" }
        val tasks51 = (1..(TASK_CREATED_FROM_MESSAGE_NOTICE_LIMITS.maxTasks + 1)).joinToString(",") { """{"taskNumber":$it,"title":"Task $it"}""" }

        val validCases =
            listOf(
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"$astral500"},"channelName":"$astral500","tasks":[{"taskNumber":7,"title":"$astral500"}]}""",
                """{"kind":"task-created-from-message","version":1.0,"actor":{"kind":"agent","id":"$userId","fallback":"Reef","extra":true},"tasks":[$tasks50],"extra":"ignored"}""",
            )
        for (raw in validCases) {
            val element = Json.parseToJsonElement(raw)
            val direct = assertNotNull(readTaskCreatedFromMessageNotice(element), "expected accept for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertEquals(direct, taskCreatedFromMessageNoticeOf(wire.toMessageItemMetadata()), "projected mismatch for $raw")
            val reencoded = coercingWireJson.encodeToString(WireActionCardMetadata.serializer(), wire)
            assertFalse("\"channelNamePresent\"" in reencoded, "re-encoded wire must not leak channelNamePresent")
        }

        val invalidCases =
            listOf(
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"$astral501"},"channelName":"general","tasks":[{"taskNumber":1,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"channelName":"$astral501","tasks":[{"taskNumber":1,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"channelName":"general","tasks":[{"taskNumber":1,"title":"$astral501"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"channelName":null,"tasks":[{"taskNumber":1,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"channelName":"#general","tasks":[{"taskNumber":1,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"channelName":" #general","tasks":[{"taskNumber":1,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"tasks":[]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"tasks":[$tasks51]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"tasks":[{"taskNumber":0,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"tasks":[{"taskNumber":1.5,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"tasks":[{"taskNumber":"1","title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"tasks":[{"taskNumber":9007199254740992,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"tasks":[{"taskNumber":true,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"Alice"},"tasks":[{"taskNumber":1,"title":"one\u2028two"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","fallback":"\u00A0\u3000"},"tasks":[{"taskNumber":1,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":1,"actor":{"kind":"user","id":"$userId","serverId":null,"fallback":"Alice"},"tasks":[{"taskNumber":1,"title":"T"}]}""",
                """{"kind":"task-created-from-message","version":"1","actor":{"kind":"user","id":"$userId","fallback":"Alice"},"tasks":[{"taskNumber":1,"title":"T"}]}""",
            )
        for (raw in invalidCases) {
            val element = Json.parseToJsonElement(raw)
            assertNull(readTaskCreatedFromMessageNotice(element), "expected direct refusal for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertNull(taskCreatedFromMessageNoticeOf(wire.toMessageItemMetadata()), "expected projected refusal for $raw")
        }
    }

    @Test
    fun theProjectedMetadataAndShapeKeysAreLeftOutOfDetailsAndGroupAsTaskUpdate() {
        val notice = checkNotNull(readTaskCreatedFromMessageNotice(cases.first { it.string("verdict") == "accept" }.getValue("metadata")))
        val metadata = notice.toMessageMetadata()
        assertTrue(metadata.keys.all(::isTaskCreatedFromMessageNoticeMetadataKey))
        assertEquals(notice, taskCreatedFromMessageNoticeOf(metadata))
        assertNull(taskCreatedFromMessageNoticeOf(mapOf(metadata.keys.single() to "{not json")))

        val row =
            RaftThreadMessageItem(
                id = "s1",
                authorId = "system",
                authorName = "system",
                messageType = "system",
                metadata = metadata + mapOf("kind" to TASK_CREATED_FROM_MESSAGE_NOTICE_KIND, "version" to "1"),
                body = taskCreatedFromMessageNoticeEnglish(notice),
            )
        assertEquals("", row.expandedSystemDetails())
        assertEquals(ThreadSystemMessageCategory.TaskUpdate, row.threadSystemMessageCategory())
    }

    private fun resource(path: String): ByteArray = checkNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes()

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private companion object {
        const val EXPECTED_VECTOR_SHA256 = "c5ecfe51c3fcc36087a4aff3a0ac810e715f176542ab0d76a5bdafa3f2acc882"
    }
}
