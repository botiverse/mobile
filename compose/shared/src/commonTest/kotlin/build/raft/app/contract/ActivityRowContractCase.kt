package build.raft.app.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * botiverse/slock's shared Activity row contract cases (`packages/shared/contract-cases/activity-row/`,
 * format in its README; #triage:#244), vendored at
 * `src/commonTest/resources/contract-cases/activity-row/` by `scripts/sync_slock_contract_cases.py`.
 *
 * Four rules: `position` (a served row, then live messages / answers / reads, and whether the row is
 * re-read), `predicate` (does one live message count, and does it light the @), `sync_inbox_row`
 * (a `GET /api/sync/changes` `inbox_row` change on the held row: an upsert is an `answer` step, a
 * delete a `syncDelete` step; the row may end `removed`; slock #15312), and `read_state_fold`
 * (how accepted read-state versions fold into the row's read seq and Mark as Unread ceiling;
 * slock #15307 ↔ mobile #4924). Also `inplace_check` (#raft-architecture:#81): the
 * `activity:inplace_check` a row re-read's answer records, above all one behind the row
 * (`_up_to_answer`, `answer_behind=1`, then `after_up_to_answer=1` on the row's next full judgment).
 *
 * Also `sync_inbox_pull` / `sync_inbox_stream_only` (#raft-architecture:#67, #68): inbox_row.v2 answers and the
 * stream-only rule on the client's session (given.session, the pull acts, expect.session;
 * ActivityRowSessionContractCase.kt). No app driver runs them yet (stage 3): slock's reducer, ported as
 * [reduceInboxRowsPullReference], does.
 *
 * The decoder answers per case, like [decodeUnreadContractCase]: an unknown `act`, `formatVersion`, field or
 * expectation key makes that one case [ActivityRowCaseDecoding.Unreadable]. The suites FAIL on an unreadable case
 * unless its rule is on [ActivityRowUnreadableAllowList] (never silently skipped).
 */
internal const val ActivityRowContractFormatVersion = 1

@Serializable
internal data class ActivityRowContractCase(
    val formatVersion: Int,
    val id: String,
    val rule: String,
    val title: String,
    val why: String? = null,
    val status: String,
    val sources: JsonObject? = null,
    val knownGaps: List<ActivityRowKnownGap> = emptyList(),
    val given: ActivityRowGiven,
    val steps: List<ActivityRowStep>,
    val checkpoints: List<ActivityRowCheckpoint> = emptyList(),
    val expect: ActivityRowExpectation? = null,
    val decision: ActivityRowDecision? = null,
)

@Serializable
internal data class ActivityRowKnownGap(val client: String, val reason: String, val followUp: String? = null)

@Serializable
internal data class ActivityRowGiven(
    val row: ActivityRowServed? = null,
    val viewer: ActivityRowViewer? = null,
    val scope: ActivityRowScope? = null,
    val message: ActivityRowMessage? = null,
    /** `sync_inbox_pull` / `sync_inbox_stream_only`: the client before the steps (ActivityRowSessionContractCase.kt). */
    val session: ActivityRowSessionGiven? = null,
)

/**
 * A served row's unread inputs. [position] is a decimal seq string (exact; one case is above 2^53).
 * [readSeq] (optional, an answer's row): the read position served with it (its `maxReadSeq`).
 */
@Serializable
internal data class ActivityRowServed(
    val unreadCount: Int,
    val hasMention: Boolean,
    val position: String?,
    val mentionOnly: Boolean,
    val readSeq: String? = null,
    /** `joint_live` only: the row's latest message (a thread's `latestActivityMessageId`, a channel's `lastMessageId`). */
    val messageId: String? = null,
    /** `joint_live` only: that message's server-stored createdAt; null: unknown. */
    val messageAt: String? = null,
    /** `joint_live` only: a thread row's reply count; absent: a channel or DM row. */
    val replyCount: Int? = null,
)

@Serializable
internal data class ActivityRowViewer(val type: String, val id: String)

@Serializable
internal enum class ActivityRowKind {
    @SerialName("channel") Channel,
    @SerialName("dm") Dm,
    @SerialName("thread") Thread,
    @SerialName("task") Task,
}

@Serializable
internal data class ActivityRowScope(
    val rowKind: ActivityRowKind,
    val threadFollowed: Boolean? = null,
    val activityMuted: Boolean? = null,
    val readOnArrival: Boolean? = null,
)

@Serializable
internal data class ActivityRowMention(val type: String, val id: String)

/**
 * An absent `systemSubtype` (the event carried no system provenance) and JSON `null` (no subtype,
 * provenance carried) mean different things; the decoder can tell them apart only from the raw
 * JSON, so it sets [carriesSystemProvenance] from the key's presence.
 */
@Serializable
internal data class ActivityRowMessage(
    val senderType: String,
    val senderId: String,
    val messageType: String,
    val causalActorType: String? = null,
    val causalActorId: String? = null,
    val systemSubtype: String? = null,
    val countsUnread: Boolean? = null,
    val quietForPeople: Boolean? = null,
    val mentions: List<ActivityRowMention> = emptyList(),
    @Transient val carriesSystemProvenance: Boolean = false,
)

/** One act; `act` is the class discriminator. */
@Serializable
internal sealed interface ActivityRowStep {
    /** [counts] null: the predicate cannot judge it (re-read the row). */
    @Serializable
    @SerialName("liveMessage")
    data class LiveMessage(
        val seq: String,
        val counts: Boolean?,
        val mentionsViewer: Boolean,
        /** The predicate's `moves` (absent = true); false: past a channel or DM mute. */
        val moves: Boolean = true,
        /** `joint_live` only: the message's id and server-stored createdAt (null: the event has none). */
        val messageId: String? = null,
        val createdAt: String? = null,
    ) : ActivityRowStep

    @Serializable
    @SerialName("answer")
    data class Answer(val row: ActivityRowServed) : ActivityRowStep

    @Serializable
    @SerialName("read")
    data class Read(val seq: String) : ActivityRowStep

    /** The viewer marks the conversation unread (the read cursor moves back). */
    @Serializable
    @SerialName("markUnread")
    data object MarkUnread : ActivityRowStep

    /** `sync_inbox_row` only: an `inbox_row` delete arrives ([position] null: `left`). */
    @Serializable
    @SerialName("syncDelete")
    data class SyncDelete(val position: String?, val reason: String) : ActivityRowStep

    /** `read_state_fold` only: the read-state ledger is offered this read state, then the fold runs. */
    @Serializable
    @SerialName("readState")
    data class ReadState(
        val readStateVersion: Long,
        val maxReadSeq: String,
        val markedUnread: Boolean = false,
    ) : ActivityRowStep

    /** `read_state_fold` only: the ledger holds no read state for the conversation any more, then the fold runs. */
    @Serializable
    @SerialName("readStateGone")
    data object ReadStateGone : ActivityRowStep

    /** A read made here, not yet persisted (position: a local read hold through `seq`; `joint_live`: held by `messageId`). */
    @Serializable
    @SerialName("localRead")
    data class LocalRead(val seq: String, val messageId: String? = null) : ActivityRowStep

    /** `joint_live` here: time passes with nothing else happening (the cases' only clock). */
    @Serializable
    @SerialName("wait")
    data class Wait(val ms: Long) : ActivityRowStep

    /** `left_out` only: an answer that leaves the row out arrives (`firstWindow` or decisive `rowRead`). */
    @Serializable
    @SerialName("leftOut")
    data class LeftOut(val by: String) : ActivityRowStep

    /**
     * position only: a client re-counts the conversation from its loaded messages (web's read-state projection,
     * slock#19031). The app does not re-count from loaded messages, so its loaders skip it (Lagoon 6ddbf85a).
     */
    @Serializable
    @SerialName("recount")
    data class Recount(val seq: String, val throughSeq: String, val unreadCount: Int, val hasMention: Boolean) : ActivityRowStep
}

/**
 * `row` stays a [JsonObject]: only the listed keys are asserted, and `position: null` (asserted: no
 * position) must stay distinct from an absent `position` (not asserted).
 */
@Serializable
internal data class ActivityRowExpectation(
    val row: JsonObject? = null,
    val reread: Boolean? = null,
    /** `sync_inbox_row` only: the row is no longer held. */
    val removed: Boolean? = null,
    val verdict: ActivityRowVerdict? = null,
    val flagOn: ActivityRowFlagOnExpectations? = null,
    /** `inplace_check` only: the checks the last step recorded for the row, in order. */
    val checks: List<ActivityRowInPlaceCheck>? = null,
    /** `sync_inbox_pull` / `sync_inbox_stream_only`: the client at the end; only the listed keys are asserted. */
    val session: JsonObject? = null,
)

/**
 * `inplace_check`: one `activity:inplace_check` recorded for the row. [merged] with [answerBehind]
 * only (`;merged=<unreadCount>/<position>`); [reported] `always` (sample rate 1) or `sampled`.
 */
@Serializable
internal data class ActivityRowInPlaceCheck(
    val result: String,
    /** `not_judged` only: why (`read_model_behind`: the answer's readSeq is below the read this client sent). */
    val cause: String? = null,
    /** `noop` or `conflict` (every `_up_to_answer` check is `noop`). */
    val outcome: String,
    val answerBehind: Boolean,
    val merged: ActivityRowInPlaceMerged? = null,
    val afterUpToAnswer: Boolean,
    val reported: String,
)

@Serializable
internal data class ActivityRowInPlaceMerged(val unreadCount: Int, val position: String?)

@Serializable
internal data class ActivityRowFlagOnExpectations(
    @SerialName("people_activity_rows_v0")
    val peopleActivityRowsV0: ActivityRowVerdictContainer? = null,
)

@Serializable
internal data class ActivityRowVerdictContainer(val verdict: ActivityRowVerdict)

@Serializable
internal data class ActivityRowCheckpoint(
    val afterStep: Int,
    val row: JsonObject? = null,
    val reread: Boolean? = null,
    val removed: Boolean? = null,
    /** `read_state_fold` only: either a JSON array of `"markUnread"` / `"read"`, or `"forget"`. */
    val events: JsonElement? = null,
    /** `inplace_check` only: the checks this step recorded for the row, in order. */
    val checks: List<ActivityRowInPlaceCheck>? = null,
    /** `sync_inbox_pull` / `sync_inbox_stream_only`: the client after this step. */
    val session: JsonObject? = null,
)

@Serializable
internal data class ActivityRowVerdict(
    val counts: Boolean?,
    val mention: Boolean,
    /** It becomes the row's latest activity (false past a channel or DM mute, slock #15111); null: not stated. */
    val moves: Boolean? = null,
)

@Serializable
internal data class ActivityRowDecisionCandidate(
    val id: String,
    val summary: String,
    val currentBehaviourOf: List<String>,
    val checkpoints: List<ActivityRowCheckpoint> = emptyList(),
    val expect: ActivityRowExpectation,
)

@Serializable
internal data class ActivityRowDecision(
    val question: String,
    val owner: String,
    val candidates: List<ActivityRowDecisionCandidate>,
)

/** The `row` expectation keys of formatVersion 1 (README "Expectations"). */
internal val ActivityRowStateKeys = setOf("unreadCount", "hasMention", "position", "mentionOnly", "readSeq", "readSeqCeiling")

/** `joint_live` also asserts the row's latest message and a thread's reply count (README "The row"). */
internal val ActivityRowJointStateKeys = ActivityRowStateKeys + setOf("messageId", "messageAt", "replyCount")

private val ActivityRowActs = setOf("liveMessage", "answer", "read", "markUnread", "syncDelete", "readState", "readStateGone", "leftOut", "localRead", "recount")

/** `joint_live` acts beyond [ActivityRowActs] (`localRead` and `read` are also position acts, README "Acts"). */
private val ActivityRowJointActs = setOf("liveMessage", "answer", "localRead", "read", "wait")

private val ActivityRowRules =
    setOf("position", "predicate", "sync_inbox_row", "read_state_fold", "left_out", "joint_live", "inplace_check") + ActivityRowSessionRules

private val ActivityRowFoldEventNames = setOf("markUnread", "read")

private fun isKnownFoldEvents(element: JsonElement): Boolean =
    when (element) {
        is JsonPrimitive -> element.isString && element.content == "forget"
        is JsonArray -> element.all { it is JsonPrimitive && it.isString && it.content in ActivityRowFoldEventNames }
        else -> false
    }

/** Strict: an unknown field in a known act, `given` or `expect` is a case this code cannot read. */
private val activityRowCaseJson = Json { classDiscriminator = "act" }

internal sealed interface ActivityRowCaseDecoding {
    val fileId: String

    data class Decoded(override val fileId: String, val case: ActivityRowContractCase) : ActivityRowCaseDecoding

    /** Skipped and reported: this loader cannot read the case (a copy newer than the code). */
    data class Unreadable(override val fileId: String, val reason: String) : ActivityRowCaseDecoding
}

internal fun decodeActivityRowContractCase(fileId: String, text: String): ActivityRowCaseDecoding {
    val root =
        try {
            Json.parseToJsonElement(text).jsonObject
        } catch (error: IllegalArgumentException) {
            return ActivityRowCaseDecoding.Unreadable(fileId, "not a JSON object: ${error.message?.lineSequence()?.first()}")
        }
    val version = (root["formatVersion"] as? JsonPrimitive)?.intOrNull
    if (version != ActivityRowContractFormatVersion) {
        return ActivityRowCaseDecoding.Unreadable(
            fileId,
            "formatVersion $version is not one this loader knows ($ActivityRowContractFormatVersion)"
        )
    }
    val rule = (root["rule"] as? JsonPrimitive)?.contentOrNull
    if (rule !in ActivityRowRules) {
        return ActivityRowCaseDecoding.Unreadable(fileId, "unknown rule '$rule' (the vendored copy is newer than this loader)")
    }
    val acts =
        runCatching { root["steps"]?.jsonArray?.map { it.jsonObject["act"]?.jsonPrimitive?.contentOrNull } }.getOrNull()
            ?: return ActivityRowCaseDecoding.Unreadable(fileId, "steps is not a list of acts")
    val knownActs =
        when (rule) {
            "joint_live" -> ActivityRowJointActs
            "sync_inbox_pull" -> ActivityRowSyncInboxPullActs
            "sync_inbox_stream_only" -> ActivityRowStreamOnlyActs
            else -> ActivityRowActs
        }
    acts.firstOrNull { it !in knownActs }?.let { act ->
        return ActivityRowCaseDecoding.Unreadable(fileId, "unknown act '$act' (the vendored copy is newer than this loader)")
    }
    val candidateObjects =
        ((root["decision"] as? JsonObject)?.get("candidates") as? JsonArray)
            ?.filterIsInstance<JsonObject>()
            .orEmpty()
    val allCheckpoints =
        buildList {
            (root["checkpoints"] as? JsonArray)?.filterIsInstance<JsonObject>()?.let(::addAll)
            candidateObjects.forEach { candidate ->
                (candidate["checkpoints"] as? JsonArray)?.filterIsInstance<JsonObject>()?.let(::addAll)
            }
        }
    val rowKeys =
        buildList {
            (root["expect"] as? JsonObject)?.let { add(it["row"]) }
            candidateObjects.forEach { candidate -> (candidate["expect"] as? JsonObject)?.let { add(it["row"]) } }
            allCheckpoints.forEach { add(it["row"]) }
        }.filterIsInstance<JsonObject>().flatMap { it.keys }
    val knownRowKeys = if (rule == "joint_live") ActivityRowJointStateKeys else ActivityRowStateKeys
    rowKeys.firstOrNull { it !in knownRowKeys }?.let { key ->
        return ActivityRowCaseDecoding.Unreadable(fileId, "unknown row key '$key' (the vendored copy is newer than this loader)")
    }
    allCheckpoints.mapNotNull { it["events"] }.firstOrNull { !isKnownFoldEvents(it) }?.let { bad ->
        return ActivityRowCaseDecoding.Unreadable(fileId, "unknown fold events '$bad' (the vendored copy is newer than this loader)")
    }
    // A session expectation stays a JsonObject in the case; decoding it into its shape here makes an unknown key unreadable.
    val sessions =
        buildList {
            (root["expect"] as? JsonObject)?.let { add(it["session"]) }
            candidateObjects.forEach { candidate -> (candidate["expect"] as? JsonObject)?.let { add(it["session"]) } }
            allCheckpoints.forEach { add(it["session"]) }
        }.filterNotNull()
    for (session in sessions) {
        try {
            activityRowCaseJson.decodeFromJsonElement(ActivityRowSessionExpectationShape.serializer(), session)
        } catch (error: SerializationException) {
            return ActivityRowCaseDecoding.Unreadable(fileId, "cannot decode a session expectation with this loader: ${error.message?.lineSequence()?.first()}")
        } catch (error: IllegalArgumentException) {
            return ActivityRowCaseDecoding.Unreadable(fileId, "cannot decode a session expectation with this loader: ${error.message?.lineSequence()?.first()}")
        }
    }
    val carriesProvenance =
        ((root["given"] as? JsonObject)?.get("message") as? JsonObject)?.containsKey("systemSubtype") == true
    return try {
        val case = activityRowCaseJson.decodeFromJsonElement(ActivityRowContractCase.serializer(), root)
        val message = case.given.message?.copy(carriesSystemProvenance = carriesProvenance)
        ActivityRowCaseDecoding.Decoded(fileId, case.copy(given = case.given.copy(message = message)))
    } catch (error: SerializationException) {
        ActivityRowCaseDecoding.Unreadable(fileId, "cannot decode with this loader: ${error.message?.lineSequence()?.first()}")
    } catch (error: IllegalArgumentException) {
        ActivityRowCaseDecoding.Unreadable(fileId, "cannot decode with this loader: ${error.message?.lineSequence()?.first()}")
    }
}

/** What the app showed for the row, in the case's terms (`position` is the shown `latestActivitySeq`). */
internal data class ActivityRowObserved(
    val unreadCount: Int,
    val hasMention: Boolean,
    val position: String?,
    val readSeq: String? = null,
    val readSeqCeiling: String? = null,
    /** The reducer's `mentionOnly` for the row as the app holds it (default: nothing unread but the @). */
    val mentionOnly: Boolean = unreadCount == 0 && hasMention,
) {

    fun value(key: String): JsonElement =
        when (key) {
            "unreadCount" -> JsonPrimitive(unreadCount)
            "hasMention" -> JsonPrimitive(hasMention)
            "position" -> JsonPrimitive(position)
            "mentionOnly" -> JsonPrimitive(mentionOnly)
            "readSeq" -> JsonPrimitive(readSeq)
            "readSeqCeiling" -> JsonPrimitive(readSeqCeiling)
            else -> error("unknown row key $key")
        }
}

/** Expected vs actual for every key [expected] lists; [observed] null: the row is not shown at all. */
internal fun activityRowMismatches(where: String, expected: JsonObject, observed: ActivityRowObserved?): List<String> {
    if (observed == null) return listOf("$where: the row is not shown (expected $expected)")
    return expected.mapNotNull { (key, value) ->
        val actual = observed.value(key)
        if (actual == value) null else "$where: $key: expected $value, got $actual"
    }
}

/**
 * The rules whose unreadable cases are tolerated (skipped and reported, not failed), each with its reason and
 * follow-up. Every other unreadable case FAILS the activity-row suites: a re-sync that brings an act, field or rule
 * this loader cannot read turns red instead of skipping quietly. Empty: every vendored case at the pinned
 * SOURCE_SHA is readable (the session rules included, since #proj-mobile:#724). Add an entry only with a reason and
 * a follow-up link, and remove it when the loader learns the rule.
 */
internal val ActivityRowUnreadableAllowList: Map<String, String> = emptyMap()

/** The case's `rule` from its raw JSON (null: none readable), for an [ActivityRowCaseDecoding.Unreadable] case. */
internal fun activityRowCaseRawRule(text: String): String? =
    runCatching { (Json.parseToJsonElement(text).jsonObject["rule"] as? JsonPrimitive)?.contentOrNull }.getOrNull()

/** Why an unreadable case may be skipped ([ActivityRowUnreadableAllowList]), or null: it fails the suite. */
internal fun activityRowUnreadableAllowance(text: String): String? = activityRowCaseRawRule(text)?.let(ActivityRowUnreadableAllowList::get)
