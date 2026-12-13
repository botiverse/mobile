package build.raft.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Runs every case of the vendored shared system-notice.v1 vector (botiverse/slock 5310d009, #19029,
 * `packages/shared/src/systemNotice.v1.vector.json`, pinned by
 * scripts/check_system_notice_v1_vector.sh) through the App's reader ([readSystemNotice]), its line
 * renderer ([renderSystemNoticeLine]) and the path a row takes from the wire to the timeline
 * (`actionMetadata` -> [WireActionCardMetadata] -> projected metadata -> [systemNoticeOf]).
 * Compared as JSON values. Duration and time formatting is the client's and is not pinned.
 */
class SystemNoticeVectorTest {
    private val vector by lazy { Json.parseToJsonElement(resource("/systemnotice/systemNotice.v1.vector.json").decodeToString()).jsonObject }
    private val cases by lazy { vector.getValue("cases").jsonArray.map { it.jsonObject } }
    private val wireJson =
        Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

    @Test
    fun theVectorIsTheSystemNoticeContract() {
        assertEquals("system-notice.v1", vector.getValue("contract").jsonPrimitive.content)
        assertTrue(cases.count { it.string("verdict") == "accept" } > 0)
        assertTrue(cases.count { it.string("verdict") == "refuse" } > 0)
    }

    @Test
    fun everyCaseReadsAsTheSharedReader() {
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = case.string("name")
            val notice = readSystemNotice(case.getValue("metadata"))
            when (case.string("verdict")) {
                "accept" -> {
                    if (notice == null) {
                        failures += "$name: refused, the shared reader accepts it"
                        continue
                    }
                    val parsed = case.getValue("parsed")
                    if (notice.toJsonObject() != parsed) failures += "$name: parsed ${notice.toJsonObject()} != $parsed"
                }
                "refuse" -> if (notice != null) failures += "$name: accepted, the shared reader refuses it"
                else -> failures += "$name: unknown verdict"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun everyAcceptedCaseRendersItsSegmentsPerLocale() {
        val failures = mutableListOf<String>()
        var checked = 0
        for (case in cases.filter { it.string("verdict") == "accept" }) {
            val name = case.string("name")
            val notice = readSystemNotice(case.getValue("metadata")) ?: continue
            for ((locale, expected) in case.getValue("rendered").jsonObject) {
                val actual = JsonArray(notice.lines.map { line -> JsonArray(renderSystemNoticeLine(line, locale).map { it.toJson() }) })
                if (actual != expected) failures += "$name[$locale]: $actual != $expected" else checked++
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        assertTrue(checked > 0)
    }

    @Test
    fun everyCaseTakesTheSameDecisionThroughTheMessageProjection() {
        val failures = mutableListOf<String>()
        for (case in cases) {
            val name = case.string("name")
            val wire = wireJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), case.getValue("metadata"))
            val projected = systemNoticeOf(wire.toMessageItemMetadata())
            val expected = readSystemNotice(case.getValue("metadata"))
            if (projected != expected) failures += "$name: projected $projected != read $expected"
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun durationsPickTheSharedUnit() {
        assertEquals(SystemNoticeDurationParts.Seconds(1), systemNoticeDurationParts(0))
        assertEquals(SystemNoticeDurationParts.Seconds(1), systemNoticeDurationParts(400))
        assertEquals(SystemNoticeDurationParts.Seconds(45), systemNoticeDurationParts(45_000))
        assertEquals(SystemNoticeDurationParts.Seconds(60), systemNoticeDurationParts(59_600))
        assertEquals(SystemNoticeDurationParts.Minutes(1), systemNoticeDurationParts(60_000))
        assertEquals(SystemNoticeDurationParts.Minutes(16), systemNoticeDurationParts(960_000))
        assertEquals(SystemNoticeDurationParts.Minutes(89), systemNoticeDurationParts(89 * 60_000L))
        assertEquals(SystemNoticeDurationParts.Hours(15), systemNoticeDurationParts(90 * 60_000L))
        assertEquals(SystemNoticeDurationParts.Hours(25), systemNoticeDurationParts(150 * 60_000L))
        assertEquals(SystemNoticeDurationParts.Hours(20), systemNoticeDurationParts(120 * 60_000L))
    }

    @Test
    fun theProjectedMetadataIsLeftOutOfTheDetails() {
        val notice = checkNotNull(readSystemNotice(cases.first { it.string("verdict") == "accept" }.getValue("metadata")))
        val metadata = notice.toMessageMetadata()
        assertTrue(metadata.keys.all(::isSystemNoticeMetadataKey))
        assertEquals(notice, systemNoticeOf(metadata))
        assertEquals(null, systemNoticeOf(mapOf(metadata.keys.single() to "{not json")))
    }

    private fun SystemNoticeSegment.toJson(): JsonElement =
        when (this) {
            is SystemNoticeSegment.Text -> JsonObject(mapOf("text" to JsonPrimitive(text)))
            is SystemNoticeSegment.Ref -> JsonObject(mapOf("ref" to ref.toSystemNoticeJson()))
            is SystemNoticeSegment.Duration -> JsonObject(mapOf("value" to SystemNoticeParam.Duration(ms).toJson()))
            is SystemNoticeSegment.Time -> JsonObject(mapOf("value" to SystemNoticeParam.Time(epochMs).toJson()))
        }

    private fun resource(path: String): ByteArray = checkNotNull(javaClass.getResourceAsStream(path)) { "missing $path" }.readBytes()

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
}
