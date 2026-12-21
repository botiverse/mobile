package build.raft.app.contract

import build.raft.app.data.ActivityRowAnswer
import build.raft.app.data.activityRowDisplayPosition
import build.raft.app.data.activityRowFromAnswer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The `reference` driver for the `sync_inbox_pull` / `sync_inbox_stream_only` cases: the case's given session through
 * [reduceInboxRowsPullReference] (the test-only port of slock's `reduceInboxRowsPull`), the session expectations after
 * each step, exactly as slock's runner does it (`runPullCase` / `assertSession` in
 * `packages/shared/src/activityRowContractCaseRunner.ts`): only the keys an expectation lists are asserted, `rows` as
 * the exact set held, `checks` and `excludedReads` as the last step's, `next` without `afterMs` when the case leaves it out.
 *
 * Returns the mismatches; empty = the case holds. It drives no app code: the App has no inbox_row.v2 consumer yet.
 */
internal fun runActivityRowSessionCaseOnReference(case: ActivityRowContractCase): List<String> {
    val expect = case.expect ?: return listOf("an agreed case has no expect")
    val given = case.given.session ?: return listOf("a ${case.rule} case has given.session")
    val failures = mutableListOf<String>()
    case.checkpoints.filter { it.afterStep !in 1..case.steps.size }.forEach {
        failures += "checkpoint after step ${it.afterStep} is out of range (${case.steps.size} steps)"
    }
    val acts = if (case.rule == "sync_inbox_stream_only") ActivityRowStreamOnlyActs else ActivityRowSyncInboxPullActs
    var state =
        initialInboxPullState(
            cursor = given.cursor,
            rows = given.rows.map { it.served().let { served -> InboxPullRow(served.id, served.kind, served.activityAt, served.group, activityRowFromAnswer(served.row)) } },
            totals = given.totals,
            streamOnly = given.streamOnly,
            loadedThrough = given.loadedThrough,
            received = given.received,
            logCursor = given.logCursor,
        )
    var next = InboxPullNext("none", 0)
    var checks: List<InboxRowCheck> = emptyList()
    var excludedReads = InboxNoExcludedReads
    for ((index, step) in case.steps.withIndex()) {
        val act = sessionActName(step)
        if (act == null || act !in acts) return failures + "step ${index + 1}: ${step::class.simpleName} is not a ${case.rule} act"
        val result =
            try {
                reduceInboxRowsPullReference(state, step.toPullEvent())
            } catch (error: RuntimeException) {
                return failures + "step ${index + 1} ($act): the reference reducer threw $error"
            }
        state = result.state
        next = result.next
        checks = result.checks ?: emptyList()
        excludedReads = result.excludedReads ?: InboxNoExcludedReads
        case.checkpoints.filter { it.afterStep == index + 1 }.forEach { checkpoint ->
            failures += sessionMismatches(state, next, checks, excludedReads, checkpoint.session, "after step ${index + 1}")
        }
    }
    failures += sessionMismatches(state, next, checks, excludedReads, expect.session, "at the end")
    return failures
}

private fun sessionActName(step: ActivityRowStep): String? =
    when (step) {
        is ActivityRowStep.Wait -> "wait"
        is ActivityRowSessionStep.Pull -> "pull"
        is ActivityRowSessionStep.Snapshot -> "snapshot"
        ActivityRowSessionStep.SnapshotFailed -> "snapshotFailed"
        ActivityRowSessionStep.SnapshotSent -> "snapshotSent"
        is ActivityRowSessionStep.LogPull -> "logPull"
        is ActivityRowSessionStep.KnownRead -> "knownRead"
        is ActivityRowSessionStep.ExcludedRow -> "excludedRow"
        ActivityRowSessionStep.PullSent -> "pullSent"
        is ActivityRowSessionStep.Page -> "page"
        is ActivityRowSessionStep.Trigger -> "trigger"
        ActivityRowSessionStep.PullFailed -> "pullFailed"
        is ActivityRowSessionStep.LiveUnread -> "liveUnread"
        is ActivityRowSessionStep.OwnAction -> "ownAction"
        is ActivityRowSessionStep.OwnActionAccepted -> "ownActionAccepted"
        is ActivityRowSessionStep.OwnActionFailed -> "ownActionFailed"
        is ActivityRowSessionStep.FilteredList -> "filteredList"
        ActivityRowSessionStep.LeaveFilteredView -> "leaveFilteredView"
        else -> null
    }

/** slock runner `servedRow`: unread inputs absent are 0 / false (the case's defaults). */
private fun ActivityRowPullRow.served() =
    InboxPullServedRow(id, kind, activityAt, group, ActivityRowAnswer(unreadCount, hasMention, position, mentionOnly))

/** slock runner `casePullEvent`. */
private fun ActivityRowStep.toPullEvent(): InboxPullEvent =
    when (this) {
        is ActivityRowStep.Wait -> InboxPullEvent.Wait(ms)
        is ActivityRowSessionStep.Pull ->
            InboxPullEvent.Pull(
                InboxPullAnswer(
                    cursor = cursor,
                    logSeq = logSeq,
                    inboxRows = inboxRows,
                    changes =
                        changes.map { change ->
                            when (change) {
                                is ActivityRowPullChange.Upsert -> InboxPullChange.Upsert(change.asRow().served())
                                is ActivityRowPullChange.Delete -> InboxPullChange.Delete(change.id, change.position, change.reason)
                            }
                        },
                    inboxReset = inboxReset?.reason,
                    retryAfterMs = retryAfterMs,
                    historyCutoff = historyCutoff,
                    inboxTotals = inboxTotals,
                    totalsPending = totalsPending,
                )
            )
        is ActivityRowSessionStep.Snapshot -> InboxPullEvent.Snapshot(syncCursor, retryAfterMs, rows.map { it.served() }, totals, hasMore)
        ActivityRowSessionStep.SnapshotFailed -> InboxPullEvent.SnapshotFailed
        ActivityRowSessionStep.SnapshotSent -> InboxPullEvent.SnapshotSent
        is ActivityRowSessionStep.LogPull -> InboxPullEvent.LogPull(cursor, changes)
        is ActivityRowSessionStep.KnownRead -> InboxPullEvent.KnownRead(id, seq)
        is ActivityRowSessionStep.ExcludedRow -> InboxPullEvent.ExcludedRow(id, row?.served())
        ActivityRowSessionStep.PullSent -> InboxPullEvent.PullSent
        is ActivityRowSessionStep.Page -> InboxPullEvent.Page(rows.map { it.served() }, hasMore)
        is ActivityRowSessionStep.Trigger -> InboxPullEvent.Trigger(trigger)
        ActivityRowSessionStep.PullFailed -> InboxPullEvent.PullFailed
        is ActivityRowSessionStep.LiveUnread -> InboxPullEvent.LiveUnread(id, seq, kind, counts, mentionsViewer, moves, at)
        is ActivityRowSessionStep.OwnAction -> InboxPullEvent.OwnAction(action, id)
        is ActivityRowSessionStep.OwnActionAccepted -> InboxPullEvent.OwnActionAccepted(action, id)
        is ActivityRowSessionStep.OwnActionFailed -> InboxPullEvent.OwnActionFailed(action, id)
        is ActivityRowSessionStep.FilteredList -> InboxPullEvent.FilteredList(ids)
        ActivityRowSessionStep.LeaveFilteredView -> InboxPullEvent.LeaveFilteredView
        else -> error("${this::class.simpleName} is not a session act")
    }

private val ActivityRowExcludedKind.wire: String
    get() =
        when (this) {
            ActivityRowExcludedKind.Joint -> "joint"
            ActivityRowExcludedKind.Object -> "object"
        }

private fun InboxRowCheck.toJson(): JsonObject =
    JsonObject(
        buildMap {
            put("id", JsonPrimitive(id))
            put("result", JsonPrimitive(result))
            put("outcome", JsonPrimitive(outcome))
            put("answerBehind", JsonPrimitive(answerBehind))
            merged?.let { put("merged", JsonObject(mapOf("unreadCount" to JsonPrimitive(it.unreadCount), "position" to JsonPrimitive(it.position)))) }
            put("afterUpToAnswer", JsonPrimitive(afterUpToAnswer))
            put("reported", JsonPrimitive(reported))
        }
    )

private fun InboxExcludedReads.toJson(): JsonObject =
    JsonObject(mapOf("joint" to JsonPrimitive(joint), "ids" to JsonArray(ids.map { JsonPrimitive(it) }), "objects" to JsonPrimitive(objects)))

private fun sortedStrings(element: JsonElement): List<String?> = (element as? JsonArray)?.map { it.jsonPrimitive.contentOrNull }?.sortedBy { it } ?: listOf("<not a list: $element>")

/** slock runner `assertSession`: every key [expected] lists, against the reference's state after the step. */
private fun sessionMismatches(
    state: InboxPullState,
    next: InboxPullNext,
    checks: List<InboxRowCheck>,
    excludedReads: InboxExcludedReads,
    expected: JsonObject?,
    where: String,
): List<String> {
    if (expected == null) return emptyList()
    val failures = mutableListOf<String>()
    fun compare(key: String, actual: Any?, wanted: Any?) {
        if (actual != wanted) failures += "$key $where: expected $wanted, got $actual"
    }
    expected["cursor"]?.let { compare("cursor", JsonPrimitive(state.cursor), it) }
    expected["logCursor"]?.let { compare("logCursor", JsonPrimitive(state.logCursor), it) }
    expected["checks"]?.let { compare("checks", JsonArray(checks.map { check -> check.toJson() }), it) }
    expected["excludedReads"]?.let { compare("excludedReads", excludedReads.toJson(), it) }
    expected["order"]?.let {
        // The All list as shown: newest activity first.
        val shown = state.rows.values.filter { row -> inboxPullRowShown(state, row) }.sortedByDescending { row -> inboxTimeMs(row.activityAt) }
        compare("order", JsonArray(shown.map { row -> JsonPrimitive(row.id) }), it)
    }
    expected["mode"]?.let { compare("mode", JsonPrimitive(state.mode), it) }
    expected["excludes"]?.let { compare("excludes", state.excludes.map { kind -> kind.wire }.sorted(), sortedStrings(it)) }
    (expected["next"] as? JsonObject)?.let { wanted ->
        val actual =
            buildMap<String, JsonElement> {
                put("request", JsonPrimitive(next.request))
                if ("afterMs" in wanted) put("afterMs", JsonPrimitive(next.afterMs))
                next.since?.let { put("since", JsonPrimitive(it)) }
                next.totalsFrom?.let { put("totalsFrom", JsonPrimitive(it)) }
            }
        compare("next", JsonObject(actual), wanted)
    }
    expected["totals"]?.let {
        compare("totals", state.totals?.let { totals -> Json.encodeToJsonElement(ActivityRowInboxTotals.serializer(), totals) } ?: JsonNull, it)
    }
    expected["streamOnly"]?.let { compare("streamOnly", JsonPrimitive(inboxStreamOnly(state)), it) }
    expected["caughtUp"]?.let { compare("caughtUp", JsonPrimitive(inboxPullCaughtUp(state)), it) }
    expected["loadedThrough"]?.let { compare("loadedThrough", JsonPrimitive(state.loadedThrough), it) }
    expected["filteredView"]?.let { wanted ->
        val view = state.filteredView
        if (wanted is JsonNull) {
            compare("filteredView", view, null)
        } else if (view == null) {
            failures += "$where: a filtered view is open (expected $wanted, got none)"
        } else {
            val shape = wanted as JsonObject
            shape["ids"]?.let { compare("filteredView.ids", view.ids.sorted(), sortedStrings(it)) }
            shape["rereadAfterMs"]?.let {
                val after = view.rereadAtMs?.let { at -> maxOf(0L, at - state.nowMs) }
                compare("filteredView.rereadAfterMs", JsonPrimitive(after), it)
            }
        }
    }
    (expected["rows"] as? JsonArray)?.let { wantedRows ->
        // Each held row with only the keys its expectation lists.
        val byId = wantedRows.filterIsInstance<JsonObject>().associateBy { (it["id"] as? JsonPrimitive)?.contentOrNull }
        val picked =
            state.rows.values.map { row ->
                val keys = byId[row.id]?.keys ?: setOf("id")
                JsonObject(
                    keys.associateWith { key ->
                        when (key) {
                            "id" -> JsonPrimitive(row.id)
                            "position" -> JsonPrimitive(activityRowDisplayPosition(row.row))
                            "unreadCount" -> JsonPrimitive(row.row.unreadCount)
                            "hasMention" -> JsonPrimitive(row.row.hasMention)
                            "activityAt" -> JsonPrimitive(row.activityAt)
                            "shown" -> JsonPrimitive(inboxPullRowShown(state, row))
                            else -> JsonPrimitive("<unknown row key $key>")
                        }
                    }
                )
            }
        fun JsonObject.id() = (this["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        compare("rows", picked.sortedBy { it.id() }, wantedRows.filterIsInstance<JsonObject>().sortedBy { it.id() })
    }
    return failures
}
