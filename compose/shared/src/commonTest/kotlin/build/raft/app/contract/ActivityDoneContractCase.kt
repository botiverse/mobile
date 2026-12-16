package build.raft.app.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * botiverse/slock's shared Activity Done contract cases (`packages/shared/contract-cases/activity-done/`,
 * format in its README; Sync Core 1A, #raft-architecture:#60), vendored at
 * `src/commonTest/resources/contract-cases/activity-done/` by `scripts/sync_slock_contract_cases.py`.
 *
 * Three rules:
 * - `done_request`: the HTTP write a Done sends for a row (storage frontier, legacy omission, or nothing).
 * - `remote_done`: a `GET /api/sync/changes` conversation change saying another device marked Done.
 * - `done_frontier_hold`: a Done on a row with no read-state marker (exact frontier + message id equality,
 *   10 s inclusive cap from the successful write, quiet vs live messages, failed write).
 *
 * Lenient per case, like [decodeActivityRowContractCase]: an unknown `formatVersion`, `rule`, `act`,
 * `hold`, `outcome` or field skips and reports that one case (never fails the suite, never passes it).
 */
internal const val ActivityDoneContractFormatVersion = 1

@Serializable
internal data class ActivityDoneContractCase(
    val formatVersion: Int,
    val id: String,
    val rule: String,
    val title: String,
    val why: String? = null,
    val status: String,
    val sources: JsonObject? = null,
    val knownGaps: List<ActivityDoneKnownGap> = emptyList(),
    val given: ActivityDoneGiven,
    val steps: List<ActivityDoneStep>,
    val checkpoints: List<ActivityDoneCheckpoint> = emptyList(),
    val expect: ActivityDoneExpectation? = null,
    val decision: ActivityDoneDecision? = null,
)

@Serializable
internal data class ActivityDoneKnownGap(val client: String, val reason: String, val followUp: String? = null)

@Serializable
internal enum class ActivityDoneRowKind {
    @SerialName("channel") Channel,
    @SerialName("dm") Dm,
    @SerialName("thread") Thread,
}

@Serializable
internal data class ActivityDoneGiven(
    /** `done_request` and `done_frontier_hold`: the listed row Done is pressed on. */
    val row: ActivityDoneGivenRow? = null,
    /** `remote_done`: the rows held here for the conversation the sync change is about. */
    val rows: List<ActivityDoneRemoteRow>? = null,
)

/**
 * Combined shape of `requestGiven.row` and `holdGiven.row`.
 * An absent `doneFrontierSeq` (older server) and JSON `null` (present, unusable) mean different things;
 * [doneFrontierSeqPresent] is populated from the raw JSON object during decoding.
 */
@Serializable
internal data class ActivityDoneGivenRow(
    val kind: ActivityDoneRowKind,
    val id: String? = null,
    val marker: String? = null,
    val doneFrontierSeq: String? = null,
    val latestMessageId: String? = null,
    @Transient val doneFrontierSeqPresent: Boolean = false,
)

@Serializable
internal data class ActivityDoneRemoteRow(
    val kind: ActivityDoneRowKind,
    val latestActivitySeq: String? = null,
    val joint: Boolean = false,
)

@Serializable
internal data class ActivityDoneHoldRow(
    val marker: String? = null,
    val doneFrontierSeq: String? = null,
    val latestMessageId: String,
    @Transient val doneFrontierSeqPresent: Boolean = false,
)

@Serializable
internal data class ActivityDoneSyncDone(
    val done: Boolean,
    val doneFrontierSeq: String? = null,
)

@Serializable
internal data class ActivityDoneSyncFollow(
    val followed: Boolean,
    val threadDone: Boolean,
)

/** One act; `act` is the class discriminator. */
@Serializable
internal sealed interface ActivityDoneStep {
    @Serializable
    @SerialName("syncConversation")
    data class SyncConversation(
        val done: ActivityDoneSyncDone? = null,
        val follow: ActivityDoneSyncFollow? = null,
    ) : ActivityDoneStep

    @Serializable
    @SerialName("markDone")
    data class MarkDone(val atMs: Long) : ActivityDoneStep

    @Serializable
    @SerialName("writeCommits")
    data class WriteCommits(val atMs: Long) : ActivityDoneStep

    @Serializable
    @SerialName("writeFails")
    data class WriteFails(val atMs: Long) : ActivityDoneStep

    @Serializable
    @SerialName("answer")
    data class Answer(val atMs: Long, val row: ActivityDoneHoldRow) : ActivityDoneStep

    @Serializable
    @SerialName("liveMessage")
    data class LiveMessage(val atMs: Long, val quiet: Boolean) : ActivityDoneStep
}

@Serializable
internal data class ActivityDoneCheckpoint(
    val afterStep: Int,
    val shown: Boolean? = null,
    val hold: String? = null,
)

@Serializable
internal data class ActivityDoneExpectedRequest(
    val method: String,
    val path: String,
    val body: JsonObject,
)

@Serializable
internal data class ActivityDoneExpectation(
    val request: ActivityDoneExpectedRequest? = null,
    val outcome: String? = null,
    val shown: Boolean? = null,
    val hold: String? = null,
    /** Whether `"request"` was present in `expect` (distinguishes `request: null` from omitted). */
    @Transient val requestPresent: Boolean = false,
)

@Serializable
internal data class ActivityDoneDecisionCandidate(
    val id: String,
    val summary: String,
    val currentBehaviourOf: List<String>,
    val checkpoints: List<ActivityDoneCheckpoint> = emptyList(),
    val expect: ActivityDoneExpectation,
)

@Serializable
internal data class ActivityDoneDecision(
    val question: String,
    val owner: String,
    val candidates: List<ActivityDoneDecisionCandidate>,
)

private val ActivityDoneRules = setOf("done_request", "remote_done", "done_frontier_hold")
private val ActivityDoneActs = setOf("syncConversation", "markDone", "writeCommits", "writeFails", "answer", "liveMessage")
private val ActivityDoneOutcomes = setOf("removed", "keptNewerActivity", "cannotTell")
private val ActivityDoneHolds = setOf("marker", "frontier", "none")

/** Strict: an unknown field in a known act, `given` or `expect` is a case this code cannot read. */
private val activityDoneCaseJson = Json { classDiscriminator = "act" }

internal sealed interface ActivityDoneCaseDecoding {
    val fileId: String

    data class Decoded(override val fileId: String, val case: ActivityDoneContractCase) : ActivityDoneCaseDecoding

    /** Skipped and reported: this loader cannot read the case (a copy newer than the code). */
    data class Unreadable(override val fileId: String, val reason: String) : ActivityDoneCaseDecoding
}

internal fun decodeActivityDoneContractCase(fileId: String, text: String): ActivityDoneCaseDecoding {
    val root =
        try {
            Json.parseToJsonElement(text).jsonObject
        } catch (error: IllegalArgumentException) {
            return ActivityDoneCaseDecoding.Unreadable(fileId, "not a JSON object: ${error.message?.lineSequence()?.first()}")
        }
    val version = (root["formatVersion"] as? JsonPrimitive)?.intOrNull
    if (version != ActivityDoneContractFormatVersion) {
        return ActivityDoneCaseDecoding.Unreadable(
            fileId,
            "formatVersion $version is not one this loader knows ($ActivityDoneContractFormatVersion)",
        )
    }
    val rule = (root["rule"] as? JsonPrimitive)?.contentOrNull
    if (rule !in ActivityDoneRules) {
        return ActivityDoneCaseDecoding.Unreadable(fileId, "unknown rule '$rule' (the vendored copy is newer than this loader)")
    }
    val rawSteps =
        runCatching { root["steps"]?.jsonArray?.map { it.jsonObject } }.getOrNull()
            ?: return ActivityDoneCaseDecoding.Unreadable(fileId, "steps is not a list of acts")
    rawSteps.map { it["act"]?.jsonPrimitive?.contentOrNull }.firstOrNull { it !in ActivityDoneActs }?.let { act ->
        return ActivityDoneCaseDecoding.Unreadable(fileId, "unknown act '$act' (the vendored copy is newer than this loader)")
    }
    val givenRowObj = (root["given"] as? JsonObject)?.get("row") as? JsonObject
    val givenHasFrontier = givenRowObj?.containsKey("doneFrontierSeq") == true
    val expectObj = root["expect"] as? JsonObject
    val expectHasRequest = expectObj?.containsKey("request") == true
    val answerFrontierFlags =
        rawSteps.map { stepObj ->
            ((stepObj["row"] as? JsonObject)?.containsKey("doneFrontierSeq") == true)
        }
    return try {
        val decoded = activityDoneCaseJson.decodeFromJsonElement(ActivityDoneContractCase.serializer(), root)
        decoded.expect?.outcome?.let { outcome ->
            if (outcome !in ActivityDoneOutcomes) {
                return ActivityDoneCaseDecoding.Unreadable(fileId, "unknown outcome '$outcome'")
            }
        }
        val holds =
            buildList {
                decoded.expect?.hold?.let(::add)
                decoded.checkpoints.mapNotNullTo(this) { it.hold }
            }
        holds.firstOrNull { it !in ActivityDoneHolds }?.let { hold ->
            return ActivityDoneCaseDecoding.Unreadable(fileId, "unknown hold '$hold'")
        }
        val fixedGiven =
            decoded.given.copy(
                row = decoded.given.row?.copy(doneFrontierSeqPresent = givenHasFrontier),
            )
        val fixedSteps =
            decoded.steps.mapIndexed { index, step ->
                if (step is ActivityDoneStep.Answer) {
                    step.copy(row = step.row.copy(doneFrontierSeqPresent = answerFrontierFlags[index]))
                } else {
                    step
                }
            }
        val fixedExpect = decoded.expect?.copy(requestPresent = expectHasRequest)
        ActivityDoneCaseDecoding.Decoded(
            fileId,
            decoded.copy(given = fixedGiven, steps = fixedSteps, expect = fixedExpect),
        )
    } catch (error: SerializationException) {
        ActivityDoneCaseDecoding.Unreadable(fileId, "cannot decode with this loader: ${error.message?.lineSequence()?.first()}")
    } catch (error: IllegalArgumentException) {
        ActivityDoneCaseDecoding.Unreadable(fileId, "cannot decode with this loader: ${error.message?.lineSequence()?.first()}")
    }
}
