package build.raft.app.data

import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadSystemMessageCategory
import build.raft.app.thread.ThreadSystemMessageFold
import build.raft.app.thread.expandedSystemDetails
import build.raft.app.thread.threadSystemMessageCategory
import build.raft.app.thread.threadSystemMessageFolds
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
 * Runs every case of the vendored shared task-status.v1 vector (botiverse/slock 2916eba4, #19041,
 * `packages/shared/src/taskStatusNotice.v1.vector.json`, pinned by
 * scripts/check_task_status_notice_v1_vector.sh and verified by SHA-256 directly below) through the
 * App's reader ([readTaskStatusNotice]), English record formatter ([taskStatusNoticeEnglish]),
 * glyph lookup ([taskStatusNoticeGlyph]) and the path a row takes from the wire to the timeline
 * (`actionMetadata` -> [WireActionCardMetadata] -> projected metadata -> [taskStatusNoticeOf]).
 */
class TaskStatusNoticeVectorTest {
    private val vectorBytes by lazy { resource("/taskstatusnotice/taskStatusNotice.v1.vector.json") }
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
        assertEquals(EXPECTED_VECTOR_SHA256, digest, "taskStatusNotice.v1.vector.json drifted from pinned SHA-256")
        val recorded = resource("/taskstatusnotice/taskStatusNotice.v1.vector.sha256").decodeToString().trim().split(Regex("\\s+"))
        assertEquals(2, recorded.size)
        assertEquals(EXPECTED_VECTOR_SHA256, recorded[0])
        assertEquals("taskStatusNotice.v1.vector.json", recorded[1])

        assertEquals("task-status.v1", vector.getValue("contract").jsonPrimitive.content)
        val names = cases.map { it.string("name") }
        assertEquals(names.toSet().size, names.size, "case names are unique")
        val acceptedStatuses =
            cases
                .filter { it.string("verdict") == "accept" }
                .map { it.getValue("parsed").jsonObject.string("status") }
                .toSet()
        assertEquals(TASK_STATUS_NOTICE_STATUSES.toSet(), acceptedStatuses)
        assertTrue(cases.any { it.string("verdict") == "refuse" })
    }

    @Test
    fun everyCaseReadsFormatsEnglishAndRoundTripsAsTheSharedReader() {
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = case.string("name")
            val notice = readTaskStatusNotice(case.getValue("metadata"))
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
                    val actualEnglish = taskStatusNoticeEnglish(notice)
                    if (actualEnglish != expectedEnglish) {
                        failures += "$name: english '$actualEnglish' != '$expectedEnglish'"
                    }
                    val roundTripped = readTaskStatusNotice(Json.parseToJsonElement(notice.toJsonObject().toString()))
                    if (roundTripped != notice) {
                        failures += "$name: round-trip $roundTripped != $notice"
                    }
                    val glyph = taskStatusNoticeGlyph(notice.status)
                    if (glyph != taskStatusNoticeGlyph(notice.status.wire)) {
                        failures += "$name: enum glyph $glyph != wire glyph ${taskStatusNoticeGlyph(notice.status.wire)}"
                    }
                    if (notice.status == TaskStatusNoticeStatus.Backlog) {
                        if (glyph != null) failures += "$name: backlog must have null glyph, got $glyph"
                    } else if (glyph == null || !actualEnglish.startsWith("$glyph ${notice.actor.fallback} ")) {
                        failures += "$name: expected english '$actualEnglish' to start with glyph '$glyph'"
                    }
                }
                "refuse" -> if (notice != null) failures += "$name: accepted $notice, the shared reader refuses it"
                else -> failures += "$name: unknown verdict"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun everyCaseTakesTheSameDecisionThroughTheMessageProjection() {
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = case.string("name")
            val metadata = case.getValue("metadata")
            val expected = readTaskStatusNotice(metadata)
            for ((label, json) in listOf("coerce=true" to coercingWireJson, "coerce=false" to strictWireJson)) {
                val wire = json.decodeFromJsonElement(WireActionCardMetadata.serializer(), metadata)
                val projected = taskStatusNoticeOf(wire.toMessageItemMetadata())
                if (projected != expected) {
                    failures += "$name ($label): projected $projected != read $expected"
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun strictBoundsAndTypeRulesHoldAcrossDirectReadAndProjection() {
        val adaId = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
        val astral500 = "😀".repeat(TASK_STATUS_NOTICE_LIMITS.maxTitleLength)
        val astral501 = "😀".repeat(TASK_STATUS_NOTICE_LIMITS.maxTitleLength + 1)

        // Safe JS integer > Int.MAX_VALUE and astral bounds on fallback + backlogReason accept.
        val validCases =
            listOf(
                """{"kind":"task-status","version":1,"taskNumber":9007199254740991,"actor":{"kind":"agent","id":"$adaId","fallback":"$astral500"},"status":"backlog","title":"Ship it","backlogReason":"$astral500"}""",
                """{"kind":"task-status","version":1.0,"taskNumber":12.0,"actor":{"kind":"user","id":"$adaId","fallback":"Ada","extra":true},"status":"todo","title":"Ship it"}""",
            )
        for (raw in validCases) {
            val element = Json.parseToJsonElement(raw)
            val direct = assertNotNull(readTaskStatusNotice(element), "expected accept for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertEquals(direct, taskStatusNoticeOf(wire.toMessageItemMetadata()), "projected mismatch for $raw")
        }

        // Booleans, negative/unsafe integers, explicit nulls, non-ASCII blanks and Unicode line separators refuse.
        val invalidCases =
            listOf(
                """{"kind":"task-status","version":1,"taskNumber":-1,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"done","title":"Ship it"}""",
                """{"kind":"task-status","version":1,"taskNumber":true,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"done","title":"Ship it"}""",
                """{"kind":"task-status","version":1,"taskNumber":9007199254740992,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"done","title":"Ship it"}""",
                """{"kind":"task-status","version":"1","taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"done","title":"Ship it"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"backlog","title":"Ship it","backlogReason":null}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","serverId":null,"fallback":"Ada"},"status":"done","title":"Ship it"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","serverId":"0A1B2C3D-4E5F-4A6B-8C7D-9E0F1A2B3C4D","fallback":"Ada"},"status":"done","title":"Ship it"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"$astral501"},"status":"done","title":"Ship it"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"done","title":"$astral501"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"backlog","title":"Ship it","backlogReason":"$astral501"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"done","title":"one\rtwo"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"done","title":"one\u2028two"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"one\u0085two"},"status":"done","title":"Ship it"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"Ada"},"status":"backlog","title":"Ship it","backlogReason":"one\u2029two"}""",
                """{"kind":"task-status","version":1,"taskNumber":7,"actor":{"kind":"agent","id":"$adaId","fallback":"\u00A0\u3000"},"status":"done","title":"Ship it"}""",
            )
        for (raw in invalidCases) {
            val element = Json.parseToJsonElement(raw)
            assertNull(readTaskStatusNotice(element), "expected direct refusal for $raw")
            val wire = coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), element)
            assertNull(taskStatusNoticeOf(wire.toMessageItemMetadata()), "expected projected refusal for $raw")
        }
    }

    @Test
    fun systemMessageGroupingClassifiesStructuredStatusBeforeLegacyRegex() {
        val acceptedMetadata = cases.first { it.string("verdict") == "accept" }.getValue("metadata")
        val projectedMetadata =
            coercingWireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), acceptedMetadata).toMessageItemMetadata()
        val structured =
            RaftThreadMessageItem(
                id = "s1",
                authorId = "system",
                authorName = "system",
                messageType = "system",
                metadata = projectedMetadata,
                body = "anything without English moved pattern",
            )
        val legacy =
            RaftThreadMessageItem(
                id = "s2",
                authorId = "system",
                authorName = "system",
                messageType = "system",
                body = "Bob moved #8 to Backlog",
            )
        assertEquals(ThreadSystemMessageCategory.TaskUpdate, structured.threadSystemMessageCategory())
        val folds = threadSystemMessageFolds(listOf(structured, legacy))
        val summary = assertNotNull(folds[0] as? ThreadSystemMessageFold.Summary)
        assertEquals(listOf(ThreadSystemMessageCategory.TaskUpdate, ThreadSystemMessageCategory.TaskUpdate), summary.categories)
    }

    @Test
    fun theProjectedMetadataAndShapeKeysAreLeftOutOfDetails() {
        val notice = checkNotNull(readTaskStatusNotice(cases.first { it.string("verdict") == "accept" }.getValue("metadata")))
        val metadata = notice.toMessageMetadata()
        assertTrue(metadata.keys.all(::isTaskStatusNoticeMetadataKey))
        assertEquals(notice, taskStatusNoticeOf(metadata))
        assertNull(taskStatusNoticeOf(mapOf(metadata.keys.single() to "{not json")))

        val row =
            RaftThreadMessageItem(
                id = "s1",
                authorId = "system",
                authorName = "system",
                messageType = "system",
                metadata = metadata + mapOf("kind" to TASK_STATUS_NOTICE_KIND, "version" to "1"),
                body = taskStatusNoticeEnglish(notice),
            )
        assertEquals("", row.expandedSystemDetails())
    }

    private fun resource(path: String): ByteArray = checkNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes()

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private companion object {
        const val EXPECTED_VECTOR_SHA256 = "7ec69f24c685ec0501dd576ace76f23f28a65cb0ceffd006855ff4c0a72f8af3"
    }
}
