package build.raft.messagesync.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull

/**
 * Replays every language-agnostic Phase 2a JSON test vector (`message-sync-phase2a.vectors.json`)
 * against `:message-sync-core` on every target (Android host JVM & iOS simulator).
 */
class MessageSyncPhase2aVectorsTest {
    private val json = Json { ignoreUnknownKeys = false }

    private fun JsonObject.strOrNull(key: String): String? =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private fun JsonObject.boolOrDefault(key: String, default: Boolean = false): Boolean =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull ?: default

    private fun JsonObject.intOrNull(key: String): Int? =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.intOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.longOrNull

    private fun JsonObject.toSegment(): SyncMessageSegment =
        SyncMessageSegment(
            lowSeq = getValue("lowSeq").jsonPrimitive.long,
            highSeq = getValue("highSeq").jsonPrimitive.long,
            reachesOldest = getValue("reachesOldest").jsonPrimitive.boolean,
            headAtVerify = getValue("headAtVerify").jsonPrimitive.boolean,
        )

    private fun rootVector(): JsonObject {
        val raw = assertNotNull(
            MESSAGE_SYNC_VECTOR_FILES["message-sync-phase2a.vectors.json"],
            "message-sync-phase2a.vectors.json missing",
        )
        val root = json.parseToJsonElement(raw).jsonObject
        assertEquals(1, root.getValue("schemaVersion").jsonPrimitive.int)
        return root
    }

    @Test
    fun replaySegmentMergeVectors() {
        val cases = rootVector().getValue("segmentMergeCases").jsonArray
        assertTrue(cases.isNotEmpty())
        cases.forEach { elem ->
            val obj = elem.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val existing = obj.getValue("existing").jsonArray.map { it.jsonObject.toSegment() }
            val incoming = obj.getValue("incoming").jsonObject.toSegment()
            val expected = obj.getValue("expected").jsonArray.map { it.jsonObject.toSegment() }

            val actual = mergeSyncSegments(existing = existing, incoming = incoming)
            assertEquals(expected, actual, "$id: merged segments")
        }
    }

    @Test
    fun replayCoverageSummaryVectors() {
        val cases = rootVector().getValue("coverageSummaryCases").jsonArray
        assertTrue(cases.isNotEmpty())
        cases.forEach { elem ->
            val obj = elem.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val segments = obj.getValue("segments").jsonArray.map { it.jsonObject.toSegment() }
            val expected = obj.getValue("expected").jsonObject

            val actual =
                deriveScopeCoverageSummary(
                    segments = segments,
                    localCanonicalCount = obj.getValue("localCanonicalCount").jsonPrimitive.int,
                    localPreviewCount = obj.getValue("localPreviewCount").jsonPrimitive.int,
                    knownReplyCount = obj.intOrNull("knownReplyCount"),
                    historyLimited = obj.getValue("historyLimited").jsonPrimitive.boolean,
                )

            assertEquals(expected.getValue("reachesOldest").jsonPrimitive.boolean, actual.reachesOldest, "$id: reachesOldest")
            assertEquals(expected.getValue("headAtVerify").jsonPrimitive.boolean, actual.headAtVerify, "$id: headAtVerify")
            assertEquals(expected.longOrNull("highestCoveredSeq"), actual.highestCoveredSeq, "$id: highestCoveredSeq")
            assertEquals(expected.longOrNull("lowestCoveredSeq"), actual.lowestCoveredSeq, "$id: lowestCoveredSeq")
            assertEquals(expected.getValue("hasOlderGap").jsonPrimitive.boolean, actual.hasOlderGap, "$id: hasOlderGap")
            assertEquals(expected.getValue("hasNewerGap").jsonPrimitive.boolean, actual.hasNewerGap, "$id: hasNewerGap")
            assertEquals(expected.getValue("segmentCount").jsonPrimitive.int, actual.segmentCount, "$id: segmentCount")
            assertEquals(expected.getValue("hasLocalCoverage").jsonPrimitive.boolean, actual.hasLocalCoverage, "$id: hasLocalCoverage")
        }
    }

    @Test
    fun replayGapFetchPlanVectors() {
        val cases = rootVector().getValue("gapFetchPlanCases").jsonArray
        assertTrue(cases.isNotEmpty())
        cases.forEach { elem ->
            val obj = elem.jsonObject
            val id = obj.getValue("id").jsonPrimitive.content
            val segments = obj.getValue("segments").jsonArray.map { it.jsonObject.toSegment() }
            val reqObj = obj.getValue("request").jsonObject
            val request =
                when (val reqType = reqObj.getValue("type").jsonPrimitive.content) {
                    "latest" -> ViewportGapRequest.Latest
                    "older" -> ViewportGapRequest.Older(oldestLoadedSeq = reqObj.getValue("oldestLoadedSeq").jsonPrimitive.long)
                    "newer" -> ViewportGapRequest.Newer(newestLoadedSeq = reqObj.getValue("newestLoadedSeq").jsonPrimitive.long)
                    "anchor" ->
                        ViewportGapRequest.Anchor(
                            anchorMessageId = reqObj.getValue("anchorMessageId").jsonPrimitive.content,
                            anchorSeq = reqObj.longOrNull("anchorSeq"),
                        )
                    else -> error("Unknown request type $reqType in $id")
                }

            val actual =
                planScopeGapFetch(
                    ScopeGapPlanInput(
                        segments = segments,
                        request = request,
                        localCanonicalCount = obj.intOrNull("localCanonicalCount") ?: 0,
                        localPreviewCount = obj.intOrNull("localPreviewCount") ?: 0,
                        knownReplyCount = obj.intOrNull("knownReplyCount"),
                        historyLimited = obj.boolOrDefault("historyLimited", false),
                        hasPendingNewerHint = obj.boolOrDefault("hasPendingNewerHint", false),
                    ),
                )

            val expObj = obj.getValue("expected").jsonObject
            val expected =
                when (val expType = expObj.getValue("type").jsonPrimitive.content) {
                    "covered_locally" -> ScopeGapFetchPlan.CoveredLocally
                    "fetch_latest" ->
                        ScopeGapFetchPlan.FetchLatest(
                            silentCalibration = expObj.getValue("silentCalibration").jsonPrimitive.boolean,
                        )
                    "fetch_before" ->
                        ScopeGapFetchPlan.FetchBefore(
                            beforeSeq = expObj.getValue("beforeSeq").jsonPrimitive.long,
                            targetStopSeq = expObj.longOrNull("targetStopSeq"),
                        )
                    "fetch_after" ->
                        ScopeGapFetchPlan.FetchAfter(
                            afterSeq = expObj.getValue("afterSeq").jsonPrimitive.long,
                            targetStopSeq = expObj.longOrNull("targetStopSeq"),
                        )
                    "fetch_context" ->
                        ScopeGapFetchPlan.FetchContext(
                            anchorMessageId = expObj.getValue("anchorMessageId").jsonPrimitive.content,
                        )
                    else -> error("Unknown expected type $expType in $id")
                }
            assertEquals(expected, actual, "$id: planScopeGapFetch")
        }
    }
}
