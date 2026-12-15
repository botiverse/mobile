package build.raft.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Replays botiverse/slock's cross-platform `saved_message` sync golden vectors
 * (`packages/shared/src/testVectors/savedMessageSync.vectors.json`, `#raft-architecture:#84`,
 * `botiverse/slock#19179` @ `766c735f3cac`) against [SavedMessageSyncReducer] on every target.
 * Byte-exact parity with the vendored resource file is enforced by `SavedMessageSyncVectorCopyTest`.
 */
class SavedMessageSyncVectorsTest {
    private val vectors: JsonObject by lazy {
        Json.parseToJsonElement(SAVED_MESSAGE_SYNC_VECTORS_JSON).jsonObject
    }

    @Test
    fun portAndVectorsComeFromSameSlockCommit() {
        assertEquals(SAVED_MESSAGE_SYNC_VECTORS_SHA, SAVED_MESSAGE_SYNC_SLOCK_SHA)
    }

    @Test
    fun replaysAllSavedMessageSyncGoldenVectorsVerbatim() {
        val cases = vectors.getValue("cases").jsonArray.map { it.jsonObject }
        assertEquals(6, cases.size, "expected 6 saved_message sync golden vector cases")

        for (case in cases) {
            val caseId = case.getValue("id").jsonPrimitive.content
            val initialObj = case.getValue("initial").jsonObject
            val initialEntries = initialObj.getValue("entries").jsonArray.map { it.jsonObject.toSavedRow() }
            val initialNeedsSnapshot = initialObj.getValue("needsSnapshot").jsonPrimitive.boolean
            var state = createSavedMessageSyncState(initialEntries, initialNeedsSnapshot)
            var lastAction = SavedMessageSyncPullAction.None

            for (stepEl in case.getValue("steps").jsonArray) {
                val step = stepEl.jsonObject
                when (val kind = step.getValue("kind").jsonPrimitive.content) {
                    "snapshot" -> {
                        val rows = step.getValue("rows").jsonArray.map { it.jsonObject.toSavedRow() }
                        state = applySavedMessageSnapshot(state, rows)
                    }
                    "pull" -> {
                        val pullObj = step.getValue("pull").jsonObject
                        val reset =
                            pullObj["reset"]
                                ?.takeUnless { it is JsonNull }
                                ?.jsonObject
                                ?.let { RaftSyncReset(reason = it.getValue("reason").jsonPrimitive.content, snapshots = emptySet()) }
                        val savedReset =
                            pullObj["savedReset"]
                                ?.takeUnless { it is JsonNull }
                                ?.jsonObject
                                ?.let {
                                    RaftSyncSavedReset(
                                        reason = it.getValue("reason").jsonPrimitive.content,
                                        snapshots = it.getValue("snapshots").jsonArray.map { s -> s.jsonPrimitive.content },
                                    )
                                }
                        val changes =
                            pullObj.getValue("changes").jsonArray.map { changeEl ->
                                val changeObj = changeEl.jsonObject
                                val seq = changeObj.getValue("seq").jsonPrimitive.long
                                val id = changeObj.getValue("id").jsonPrimitive.content
                                when (val op = changeObj.getValue("op").jsonPrimitive.content) {
                                    "upsert" -> RaftSyncChange.SavedMessageUpsert(seq, id, changeObj.getValue("row").jsonObject.toSavedRow())
                                    "delete" -> RaftSyncChange.SavedMessageDelete(seq, id)
                                    else -> error("unexpected vector op=$op in $caseId")
                                }
                            }
                        val result =
                            applySavedMessageSyncPull(
                                state = state,
                                pull = SavedMessageSyncPullInput(reset = reset, savedReset = savedReset, changes = changes),
                            )
                        state = result.state
                        lastAction = result.action
                    }
                    "hydrate" -> {
                        val requestedIds = step.getValue("requestedIds").jsonArray.map { it.jsonPrimitive.content }
                        val returnedIds = step.getValue("returnedIds").jsonArray.mapTo(LinkedHashSet()) { it.jsonPrimitive.content }
                        state = applySavedHydrationResult(state, requestedIds, returnedIds)
                    }
                    else -> error("unexpected vector step kind=$kind in $caseId")
                }
            }

            case["hydration"]?.takeUnless { it is JsonNull }?.jsonObject?.let { hydration ->
                val cachedIds = hydration.getValue("cachedMessageIds").jsonArray.mapTo(LinkedHashSet()) { it.jsonPrimitive.content }
                val limit = hydration.getValue("limit").jsonPrimitive.int
                val expectedIds = hydration.getValue("expectedIds").jsonArray.map { it.jsonPrimitive.content }
                val actualIds = missingSavedHydrationIds(state, cachedIds, limit)
                assertEquals(expectedIds, actualIds, "hydration mismatch in case $caseId")
            }

            val expected = case.getValue("expected").jsonObject
            assertEquals(
                expected.getValue("needsSnapshot").jsonPrimitive.boolean,
                state.needsSnapshot,
                "needsSnapshot mismatch in case $caseId",
            )
            assertEquals(
                expected.getValue("lastAction").jsonPrimitive.content,
                lastAction.wireName,
                "lastAction mismatch in case $caseId",
            )
            val expectedOrderedIds = expected.getValue("orderedIds").jsonArray.map { it.jsonPrimitive.content }
            val actualOrderedIds = orderedSavedMessageRows(state).map { it.messageId }
            assertEquals(expectedOrderedIds, actualOrderedIds, "orderedIds mismatch in case $caseId")
        }
    }

    @Test
    fun missingSavedHydrationIdsClampsToMaxAndHandlesNonPositiveLimit() {
        val rows =
            (1..(SAVED_MESSAGE_IDS_MAX + 25)).map { index ->
                val padded = index.toString().padStart(4, '0')
                RaftSyncSavedMessageRow(
                    messageId = "00000000-0000-4000-8000-00000000$padded",
                    channelId = "ch-1",
                    savedAt = "2026-12-15T10:00:00.000Z",
                )
            }
        val state = createSavedMessageSyncState(rows, needsSnapshot = false)
        assertEquals(SAVED_MESSAGE_IDS_MAX, missingSavedHydrationIds(state, emptySet(), limit = 200).size)
        assertEquals(SAVED_MESSAGE_IDS_MAX, missingSavedHydrationIds(state, emptySet()).size)
        assertEquals(emptyList(), missingSavedHydrationIds(state, emptySet(), limit = 0))
        assertEquals(emptyList(), missingSavedHydrationIds(state, emptySet(), limit = -5))
    }

    private fun JsonObject.toSavedRow(): RaftSyncSavedMessageRow =
        RaftSyncSavedMessageRow(
            messageId = getValue("messageId").jsonPrimitive.content,
            channelId = getValue("channelId").jsonPrimitive.content,
            savedAt = getValue("savedAt").jsonPrimitive.content,
        )
}
