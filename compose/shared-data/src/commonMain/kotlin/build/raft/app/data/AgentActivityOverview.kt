package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.reportProjectionRowDropped
import build.raft.app.reportUnknownTypeDropped
import build.raft.app.strictProjectionDiagnosticsLogger
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * Agent Activity tab "Overview" (slock task #17): one summary per finished agent turn.
 *
 * Wire contract, verified against botiverse/slock (see the parser test for the pinned SHA):
 * - `GET /agents/:id/activity-summaries?limit=N&before=<next>` (packages/server/src/routes/agents.ts)
 *   answers `{ summaries: ActivityTurnSummaryView[], next?: "<endedAtMs>:<row uuid>" }`, newest first,
 *   behind `canInspectAgentPrivateSurfaces` (same gate as `/activity-log`).
 * - A summary is packages/shared/src/activityTurnSummary.ts `ActivityTurnSummary` plus the stored row
 *   `id` (agentActivityLogService `StoredTurnSummary`). The server replaces a trigger the viewer cannot
 *   see with `{ hidden: "private_channel" | "dm" }` (packages/server/src/services/activityTurnSummaryView.ts),
 *   so per-channel access is already filtered: the client renders what comes back.
 * - `sentMessagePreviews` (`ActivityTurnSentMessagePreview`, botiverse/slock 3318798ac5 #19784 / #19786)
 *   brings a turn's newest 3 sent messages; a message it leaves out, or any on an older server,
 *   is read by id through `GET /messages/context/:messageId?before=0&after=0`, under
 *   the message's own visibility rules.
 * - Newer servers (botiverse/slock 24873fd5be37) add, all optional and additive: `current` on the
 *   first page (the running turn, `running: true`, no outcome), per turn `sentMessageIds` /
 *   `sentMessageCount` / `hiddenSentCount` and `appEvents` / `appEventCount`
 *   (`ActivityTurnAppEventView`), and on a visible trigger `display` (`ActivityTurnTriggerDisplay`,
 *   names from the server's own rows) and `appEvent`; a trigger the server cannot bear out comes
 *   back `{ unresolved: true }` (packages/server/src/services/activityTurnSummaryView.ts).
 * - A turn that ended on the runtime's provider usage limit carries `usageLimit: { resetsAt? }`
 *   (`ActivityTurnUsageLimit`, botiverse/slock f273c7d6ff #13050; the server keeps it as the
 *   daemon sent it, `readDaemonTurnSummary`). Turns from older Computers have none.
 * - Newer servers (botiverse/slock 2fa3909e58 #19440) also attach optional `recentSteps` on
 *   `current` (`ActivityRunningTurnStep[]`, newest first, at most 3): the running turn's latest
 *   tool calls as the raw Activity log titles them (`id`, `title`, optional `detail`, `startedAt`).
 *   Older servers omit it. A step carries `callId` when the runtime recorded one (32964a7e36 #19834).
 */

private val activityOverviewJson = Json {
    ignoreUnknownKeys = true
}

@Serializable
@RaftCoreInternalApi data class ActivityTurnSummaryPageWire(
    val summaries: List<kotlinx.serialization.json.JsonElement>,
    val next: String? = null,
    /** The running turn (`RunningActivityTurnSummary`), first page only. */
    val current: kotlinx.serialization.json.JsonElement? = null,
)

/** `ActivityTurnTriggerDisplay`: `channel` / `thread` with `channelName`, or `dm`. Handles without `@`. */
@Serializable
@RaftCoreInternalApi data class ActivityTurnTriggerDisplayWire(
    val kind: String,
    val channelName: String? = null,
    val senderName: String? = null,
    val peerName: String? = null,
)

/** `ActivityTurnTriggerAppEvent`. */
@Serializable
@RaftCoreInternalApi data class ActivityTurnTriggerAppEventWire(
    val appName: String,
    val summary: String,
)

/** `ActivityTurnTrigger` or the server's view of it (`{ hidden }`, `{ unresolved: true }`). */
@Serializable
@RaftCoreInternalApi data class ActivityTurnTriggerWire(
    val target: String? = null,
    val channelId: String? = null,
    val sender: String? = null,
    val messageId: String? = null,
    val hidden: String? = null,
    val unresolved: Boolean? = null,
    val display: ActivityTurnTriggerDisplayWire? = null,
    val appEvent: ActivityTurnTriggerAppEventWire? = null,
)

/** `ActivityTurnAppEventView`. */
@Serializable
@RaftCoreInternalApi data class ActivityTurnAppEventWire(
    val id: String,
    val appName: String,
    val clientKey: String,
    val logoUrl: String? = null,
    val summary: String,
    val deliveredAt: Long,
    val kind: String,
)

@Serializable
@RaftCoreInternalApi data class ActivityTurnActionCountWire(
    val kind: String,
    val count: Int,
)

@Serializable
@RaftCoreInternalApi data class ActivityTurnProblemWire(
    val kind: String,
    val reason: String,
    val exitCode: Int? = null,
    val at: Long,
)

/** `ActivityTurnUsageLimit`: when the runtime said the limit resets (epoch ms), if it said. */
@Serializable
@RaftCoreInternalApi data class ActivityTurnUsageLimitWire(
    val resetsAt: Long? = null,
)

/** `ActivityRunningTurnStep`: one recent tool call of the running turn (`current.recentSteps`). */
@Serializable
@RaftCoreInternalApi data class ActivityTurnRecentStepWire(
    val id: String,
    val title: String,
    val detail: String? = null,
    val startedAt: Long,
    /** The runtime's call id (botiverse/slock #19834), to match `liveWait.phase.callId`; absent when not recorded. */
    val callId: String? = null,
)

/** `ActivityTurnSentMessagePreview`: `channelId`, `content` and `sentAt` come with status `shown` only. */
@Serializable
@RaftCoreInternalApi data class ActivityTurnSentMessagePreviewWire(
    val id: String,
    val status: String,
    val channelId: String? = null,
    val content: String? = null,
    val sentAt: Long? = null,
)

@Serializable
@RaftCoreInternalApi data class ActivityTurnSummaryWire(
    /** Row id from the server (absent from older servers). */
    val id: String? = null,
    val v: Int = 1,
    val startedAt: Long,
    val endedAt: Long,
    /** Absent only on the running turn (`current`). */
    val outcome: String? = null,
    val running: Boolean? = null,
    val trigger: ActivityTurnTriggerWire? = null,
    val actions: List<ActivityTurnActionCountWire>,
    val toolCalls: Int,
    val problems: List<ActivityTurnProblemWire>,
    val problemCount: Int,
    val messagesSent: Int,
    val lastReplyMessageId: String? = null,
    val sentMessageIds: List<String>? = null,
    val sentMessageCount: Int? = null,
    val hiddenSentCount: Int? = null,
    /** The newest few sent messages with their words; decoded per element so one malformed entry never drops the turn. */
    val sentMessagePreviews: JsonElement? = null,
    val appEvents: List<ActivityTurnAppEventWire>? = null,
    val appEventCount: Int? = null,
    /** The last text the runtime output in the turn, sent to no one; the server drops it for viewers it should not reach. */
    val lastText: String? = null,
    /** The turn ended on the provider usage limit; absent otherwise and from older producers. */
    val usageLimit: ActivityTurnUsageLimitWire? = null,
    /** The running turn's newest tool calls (`current` only, newest first, max 3); decoded per-element so one malformed step never drops `current`. */
    val recentSteps: JsonElement? = null,
)

/** slock `ACTIVITY_TURN_OUTCOMES`. */
enum class AgentActivityTurnOutcome(val wireValue: String) {
    Completed("completed"),
    Failed("failed"),
    Interrupted("interrupted"),
    Unknown("unknown");

    companion object {
        /** A newer server's outcome reads as "ended, outcome unknown" rather than dropping the turn. */
        fun fromWire(value: String): AgentActivityTurnOutcome =
            entries.firstOrNull { it.wireValue == value } ?: Unknown
    }
}

/** slock `ACTIVITY_ACTION_KINDS`, in the shared order. */
enum class AgentActivityActionKind(val wireValue: String) {
    RunCommand("run_command"),
    ReadFile("read_file"),
    EditFile("edit_file"),
    Search("search"),
    Web("web"),
    Fetch("fetch"),
    Subagent("subagent"),
    Mcp("mcp"),
    Wait("wait"),
    Other("other"),
    SendMessage("send_message"),
    ReadMessages("read_messages"),
    RaftAction("raft_action"),
    VersionControl("version_control"),
    RunChecks("run_checks");

    companion object {
        /** A kind this client does not know yet is counted as "used a tool". */
        fun fromWire(value: String): AgentActivityActionKind =
            entries.firstOrNull { it.wireValue == value } ?: Other
    }
}

/** slock `ACTIVITY_PROBLEM_REASONS`. */
enum class AgentActivityProblemReason(val wireValue: String) {
    CallFailed("call_failed"),
    ExitNonzero("exit_nonzero"),
    SendHeld("send_held");

    companion object {
        fun fromWire(value: String): AgentActivityProblemReason =
            entries.firstOrNull { it.wireValue == value } ?: CallFailed
    }
}

data class AgentActivityActionCount(val kind: AgentActivityActionKind, val count: Int)

data class AgentActivityTurnProblem(
    val kind: AgentActivityActionKind,
    val reason: AgentActivityProblemReason,
    val exitCode: Int?,
    val atEpochMillis: Long,
) {
    /**
     * Web `countsAsProblem`: a command that exits non-zero (failing checks included) is ordinary
     * development, and a send held until newer messages are read is the normal flow. Only a tool
     * call that itself failed counts as a step that went wrong.
     */
    val countsAsProblem: Boolean
        get() = reason != AgentActivityProblemReason.ExitNonzero && !isRoutineHold

    /** Web `isRoutineHold`: neither shown nor counted (older summaries still record it). */
    val isRoutineHold: Boolean
        get() = reason == AgentActivityProblemReason.SendHeld
}

sealed interface AgentActivityTurnTrigger {
    data class Visible(
        val target: String?,
        val channelId: String?,
        val sender: String?,
        val messageId: String?,
        /** Place and sender as the server names them from its own rows; null from older servers. */
        val display: Display? = null,
        /** The app event that woke the turn (`agent-event:<id8>`), when the server resolved it. */
        val appEvent: AppEvent? = null,
    ) : AgentActivityTurnTrigger

    /** The viewer cannot see where the waking message came from: only the kind of place. */
    data class Hidden(val place: HiddenPlace) : AgentActivityTurnTrigger

    /** The server could not match the trigger to its channel and message: none of its text. */
    data object Unresolved : AgentActivityTurnTrigger

    enum class HiddenPlace { PrivateChannel, Dm }

    /** `ActivityTurnTriggerDisplay`; handles without `@`. */
    sealed interface Display {
        data class Channel(val channelName: String, val senderName: String?, val thread: Boolean) : Display
        data class Dm(val senderName: String?, val peerName: String?) : Display
    }

    data class AppEvent(val appName: String, val summary: String)
}

/**
 * The turn ended on the runtime's provider usage limit (a used-up quota, e.g. a weekly limit;
 * `ActivityTurnUsageLimit`). A run of such turns is the daemon retrying until the reset.
 */
data class AgentActivityTurnUsageLimit(
    /** When the runtime said the limit resets; null when it did not say. */
    val resetsAtEpochMillis: Long? = null,
)

/** One app notification delivered to the agent during a turn (`ActivityTurnAppEventView`). */
data class AgentActivityAppEvent(
    val id: String,
    val appName: String,
    val clientKey: String,
    val logoUrl: String?,
    val summary: String,
    val deliveredAtEpochMillis: Long,
)

/**
 * One step of the running turn (`ActivityRunningTurnStep`, botiverse/slock 2fa3909e58 #19440):
 * a tool call titled by its raw Activity log label (`title`), optional input (`detail`), and
 * start time (`startedAtEpochMillis`). Only populated on `current` (newest first, max 3).
 */
data class AgentActivityRecentStep(
    val id: String,
    val title: String,
    val detail: String? = null,
    val startedAtEpochMillis: Long,
    /** The runtime's call id (slock #19834): the step whose id `AgentLiveWaitPhase.Tool.callId` names is the open one. */
    val callId: String? = null,
)

/**
 * One message a turn sent, as the viewer may read it now (`ActivityTurnSentMessagePreview`,
 * botiverse/slock 3318798ac5 #19784 / #19786), so it needs no read by id.
 */
sealed interface AgentActivitySentMessagePreview {
    val id: MessageId

    data class Shown(
        override val id: MessageId,
        val channelId: String,
        /** The sender's own words as Markdown, cut by the server at 400 characters (and then "…"). */
        val content: String,
        val sentAtEpochMillis: Long,
    ) : AgentActivitySentMessagePreview

    /** Behind the plan's history window. */
    data class Older(override val id: MessageId) : AgentActivitySentMessagePreview

    /** Deleted, hidden by the viewer or not theirs to read. */
    data class Unavailable(override val id: MessageId) : AgentActivitySentMessagePreview
}

/** What a read of the message by id answers: both refusals are 4xx there, so both are unavailable. */
internal fun AgentActivitySentMessagePreview.toReply(): AgentActivityTurnReply =
    when (this) {
        is AgentActivitySentMessagePreview.Shown ->
            AgentActivityTurnReply.Loaded(content = content, createdAtEpochMillis = sentAtEpochMillis, channelId = channelId)
        is AgentActivitySentMessagePreview.Older,
        is AgentActivitySentMessagePreview.Unavailable -> AgentActivityTurnReply.Unavailable
    }

data class AgentActivityTurn(
    val id: String?,
    val startedAtEpochMillis: Long,
    /** For the running turn: when the server read it. */
    val endedAtEpochMillis: Long,
    /** [AgentActivityTurnOutcome.Unknown] while [running]. */
    val outcome: AgentActivityTurnOutcome,
    val trigger: AgentActivityTurnTrigger?,
    val actions: List<AgentActivityActionCount>,
    val toolCalls: Int,
    /** At most the server's problem limit, oldest first; [problemCount] is the full count. */
    val problems: List<AgentActivityTurnProblem>,
    val problemCount: Int,
    val messagesSent: Int,
    val lastReplyMessageId: MessageId?,
    /** Every message the turn sent that the viewer can see, in order (capped); null from older servers. */
    val sentMessageIds: List<MessageId>? = null,
    /** How many the viewer can see (the id list is capped). */
    val sentMessageCount: Int? = null,
    /** Sent where the viewer cannot see: counted, never named. */
    val hiddenSentCount: Int = 0,
    /** The newest few of [sentMessageIds], oldest first; a message with no entry (or an older server) is read by id. */
    val sentMessagePreviews: List<AgentActivitySentMessagePreview> = emptyList(),
    /** App notifications delivered in the turn, oldest first (capped). */
    val appEvents: List<AgentActivityAppEvent> = emptyList(),
    val appEventCount: Int? = null,
    /** The turn still running (the first page's `current`). */
    val running: Boolean = false,
    /** The last text the runtime output in the turn, sent to no one. */
    val lastText: String? = null,
    /** The turn ended on the provider usage limit; null otherwise and from older Computers. */
    val usageLimit: AgentActivityTurnUsageLimit? = null,
    /** The running turn's newest tool calls (`current.recentSteps`, newest first, max 3); empty on finished turns or older servers. */
    val recentSteps: List<AgentActivityRecentStep> = emptyList(),
) {
    /** Stable list key: the row id, or the time span for an older server; the running turn has its own. */
    val key: String
        get() = if (running) "running:${id ?: startedAtEpochMillis}" else id ?: "$startedAtEpochMillis-$endedAtEpochMillis"

    /**
     * Web `turnProblemCount`: listed steps that went wrong. What lies past the list's cap is of
     * unknown kind and not counted.
     */
    val problemStepCount: Int
        get() = problems.count { it.countsAsProblem }

    /**
     * Web `lastSentMessageId` (`useSentMessagePreviews.ts`, `slock#19515`): the last message this
     * turn sent that the viewer can read. When the server returns `sentMessageIds` (even empty),
     * trust that list; only fall back to [lastReplyMessageId] on older servers where `sentMessageIds`
     * is null.
     */
    val lastSentMessageId: MessageId?
        get() = if (sentMessageIds != null) sentMessageIds.lastOrNull() else lastReplyMessageId
}

data class AgentActivityTurnPage(
    /** Finished turns, newest first. */
    val turns: List<AgentActivityTurn>,
    /** Opaque cursor for the next (older) page; null on the last page. */
    val next: String?,
    /** The running turn, first page only (servers that fold it). */
    val current: AgentActivityTurn? = null,
)

/**
 * Web `isQuietFailure` (packages/web/src/components/agent/activityQuietFailures.ts, botiverse/slock
 * f273c7d6ff #13050): a turn that failed having done nothing, with no tool call, no message and
 * nothing gone wrong along the way. A runtime that cannot start (a used-up quota, a provider outage)
 * makes one of these per retry.
 */
val AgentActivityTurn.isQuietFailure: Boolean
    get() = outcome == AgentActivityTurnOutcome.Failed &&
        toolCalls == 0 &&
        messagesSent == 0 &&
        lastReplyMessageId == null &&
        sentMessageIds.isNullOrEmpty() &&
        hiddenSentCount == 0 &&
        problemCount == 0

/** One entry of the overview's turns (web `QuietFailureItem`): a turn, or a run of quiet failures. */
sealed interface AgentActivityQuietFailureItem {
    data class Turn(val turn: AgentActivityTurn) : AgentActivityQuietFailureItem

    /** Two or more quiet failures in a row, oldest first: all of them ended on the usage limit, or none. */
    data class Run(val turns: List<AgentActivityTurn>) : AgentActivityQuietFailureItem {
        /** The run is the daemon retrying until the usage limit resets (web: the last turn's `usageLimit`). */
        val endedOnUsageLimit: Boolean
            get() = turns.last().usageLimit != null

        /** The latest reset a turn of the run reported: a later retry may have heard a newer one (web). */
        val resetsAtEpochMillis: Long?
            get() = turns.asReversed().firstNotNullOfOrNull { it.usageLimit?.resetsAtEpochMillis }
    }
}

/**
 * Web `groupQuietFailures`: [turns] in their order, with each run of two or more quiet failures in a
 * row ([isQuietFailure]) as one [AgentActivityQuietFailureItem.Run]. Turns that ended on the usage
 * limit and turns that did not are never one run: they say different things. Turns from older
 * Computers carry no usage limit, so theirs fold as other failures.
 */
fun groupAgentActivityQuietFailures(turns: List<AgentActivityTurn>): List<AgentActivityQuietFailureItem> {
    val items = mutableListOf<AgentActivityQuietFailureItem>()
    val run = mutableListOf<AgentActivityTurn>()
    fun flush() {
        if (run.size >= 2) {
            items += AgentActivityQuietFailureItem.Run(run.toList())
        } else {
            run.forEach { items += AgentActivityQuietFailureItem.Turn(it) }
        }
        run.clear()
    }
    for (turn in turns) {
        if (!turn.isQuietFailure) {
            flush()
            items += AgentActivityQuietFailureItem.Turn(turn)
            continue
        }
        if (run.isNotEmpty() && (run.first().usageLimit != null) != (turn.usageLimit != null)) flush()
        run += turn
    }
    flush()
    return items
}

/**
 * Parses `GET /agents/:id/activity-summaries`. Returns null when the body is not the
 * `{ summaries: [...] }` envelope. A summary that does not decode is dropped (with the rest kept)
 * so one malformed row cannot blank the whole overview.
 */
fun parseSharedAgentActivityTurnPage(
    bodyText: String,
    droppedValueDiagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
    diagnostics: (String) -> Unit = {},
): AgentActivityTurnPage? {
    val root = runCatching { activityOverviewJson.parseToJsonElement(bodyText) }.getOrNull() as? JsonObject
        ?: return null
    if (root["summaries"] !is JsonArray) return null
    val page = runCatching {
        activityOverviewJson.decodeFromJsonElement(ActivityTurnSummaryPageWire.serializer(), root)
    }.getOrNull() ?: return null
    val turns = page.summaries.mapIndexedNotNull { index, element ->
        decodeTurnSummary(element)?.takeIf { it.outcome != null }?.toDomain(running = false, droppedValueDiagnostics = droppedValueDiagnostics)
            ?: run {
                diagnostics("activity_summaries_row_dropped index=$index")
                null
            }
    }
    val current = page.current?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.let { element ->
        decodeTurnSummary(element)
            ?.takeIf { it.running == true }
            ?.toDomain(running = true, diagnostics = diagnostics, droppedValueDiagnostics = droppedValueDiagnostics)
            ?: run {
                diagnostics("activity_summaries_current_dropped")
                null
            }
    }
    return AgentActivityTurnPage(turns = turns, next = page.next?.takeIf { it.isNotBlank() }, current = current)
}

private fun decodeTurnSummary(element: JsonElement): ActivityTurnSummaryWire? =
    runCatching { activityOverviewJson.decodeFromJsonElement(ActivityTurnSummaryWire.serializer(), element) }.getOrNull()

private fun parseRecentSteps(
    raw: JsonElement?,
    diagnostics: (String) -> Unit,
): List<AgentActivityRecentStep> {
    if (raw == null || raw is kotlinx.serialization.json.JsonNull) return emptyList()
    val array = raw as? JsonArray ?: run {
        diagnostics("activity_summaries_recent_steps_not_array")
        return emptyList()
    }
    return array.mapIndexedNotNull { index, element ->
        decodeRecentStep(element) ?: run {
            diagnostics("activity_summaries_recent_step_dropped index=$index")
            null
        }
    }
}

private fun decodeRecentStep(element: JsonElement): AgentActivityRecentStep? {
    val wire = runCatching {
        activityOverviewJson.decodeFromJsonElement(ActivityTurnRecentStepWire.serializer(), element)
    }.getOrNull() ?: return null
    val id = wire.id.takeIf { it.isNotBlank() } ?: return null
    val title = wire.title.takeIf { it.isNotBlank() } ?: return null
    return AgentActivityRecentStep(
        id = id,
        title = title,
        detail = wire.detail?.takeIf { it.isNotBlank() },
        startedAtEpochMillis = wire.startedAt,
        callId = wire.callId?.takeIf { it.isNotBlank() },
    )
}

/** An entry this client cannot use is reported and left out: that message is read by id. */
private fun parseSentMessagePreviews(
    raw: JsonElement?,
    diagnostics: (String) -> Unit,
): List<AgentActivitySentMessagePreview> {
    if (raw == null || raw is kotlinx.serialization.json.JsonNull) return emptyList()
    val source = "activity_sent_message_previews"
    val array = raw as? JsonArray ?: run {
        reportProjectionRowDropped(source, "not_array", diagnostics = diagnostics)
        return emptyList()
    }
    return array.mapIndexedNotNull { index, element ->
        val wire = runCatching {
            activityOverviewJson.decodeFromJsonElement(ActivityTurnSentMessagePreviewWire.serializer(), element)
        }.getOrNull()?.takeIf { it.id.isNotBlank() }
        if (wire == null) {
            reportProjectionRowDropped(source, "decode_failed", index, diagnostics)
            return@mapIndexedNotNull null
        }
        val id = MessageId(wire.id)
        when (wire.status) {
            "shown" -> {
                val channelId = wire.channelId?.takeIf { it.isNotBlank() }
                if (channelId == null || wire.content == null || wire.sentAt == null) {
                    reportProjectionRowDropped(source, "shown_incomplete", index, diagnostics)
                    null
                } else {
                    AgentActivitySentMessagePreview.Shown(id, channelId, wire.content, wire.sentAt)
                }
            }
            "older" -> AgentActivitySentMessagePreview.Older(id)
            "unavailable" -> AgentActivitySentMessagePreview.Unavailable(id)
            else -> {
                reportUnknownTypeDropped(source, "status", wire.status, fallback = "read_by_id", diagnostics = diagnostics)
                null
            }
        }
    }
}

private fun ActivityTurnSummaryWire.toDomain(
    running: Boolean,
    droppedValueDiagnostics: (String) -> Unit,
    diagnostics: (String) -> Unit = {},
): AgentActivityTurn =
    AgentActivityTurn(
        id = id?.takeIf { it.isNotBlank() },
        startedAtEpochMillis = startedAt,
        endedAtEpochMillis = endedAt,
        outcome = outcome?.let(AgentActivityTurnOutcome::fromWire) ?: AgentActivityTurnOutcome.Unknown,
        trigger = trigger?.toDomain(),
        actions = actions.map { AgentActivityActionCount(AgentActivityActionKind.fromWire(it.kind), it.count) },
        toolCalls = toolCalls,
        problems = problems.map {
            AgentActivityTurnProblem(
                kind = AgentActivityActionKind.fromWire(it.kind),
                reason = AgentActivityProblemReason.fromWire(it.reason),
                exitCode = it.exitCode,
                atEpochMillis = it.at,
            )
        },
        problemCount = problemCount,
        messagesSent = messagesSent,
        lastReplyMessageId = lastReplyMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        sentMessageIds = sentMessageIds?.filter { it.isNotBlank() }?.map(::MessageId),
        sentMessageCount = sentMessageCount,
        hiddenSentCount = (hiddenSentCount ?: 0).coerceAtLeast(0),
        sentMessagePreviews = parseSentMessagePreviews(sentMessagePreviews, droppedValueDiagnostics),
        appEvents = appEvents.orEmpty().map {
            AgentActivityAppEvent(
                id = it.id,
                appName = it.appName,
                clientKey = it.clientKey,
                logoUrl = it.logoUrl?.takeIf(String::isNotBlank),
                summary = it.summary,
                deliveredAtEpochMillis = it.deliveredAt,
            )
        },
        appEventCount = appEventCount,
        lastText = lastText?.takeIf { it.isNotBlank() },
        running = running,
        usageLimit = usageLimit?.let { AgentActivityTurnUsageLimit(resetsAtEpochMillis = it.resetsAt) },
        recentSteps = if (running) parseRecentSteps(recentSteps, diagnostics) else emptyList(),
    )

private fun ActivityTurnTriggerWire.toDomain(): AgentActivityTurnTrigger =
    when {
        hidden == "dm" -> AgentActivityTurnTrigger.Hidden(AgentActivityTurnTrigger.HiddenPlace.Dm)
        // "private_channel", or a hidden kind this client does not know: never show a name.
        hidden != null -> AgentActivityTurnTrigger.Hidden(AgentActivityTurnTrigger.HiddenPlace.PrivateChannel)
        unresolved == true -> AgentActivityTurnTrigger.Unresolved
        else ->
            AgentActivityTurnTrigger.Visible(
                target = target,
                channelId = channelId,
                sender = sender,
                messageId = messageId,
                display = display?.toDomain(),
                appEvent = appEvent?.let { AgentActivityTurnTrigger.AppEvent(it.appName, it.summary) },
            )
    }

/** A display kind this client does not know is no display: the trigger's own text is read. */
private fun ActivityTurnTriggerDisplayWire.toDomain(): AgentActivityTurnTrigger.Display? =
    when (kind) {
        "dm" -> AgentActivityTurnTrigger.Display.Dm(
            senderName = senderName?.takeIf(String::isNotBlank),
            peerName = peerName?.takeIf(String::isNotBlank),
        )
        "channel", "thread" -> channelName?.takeIf(String::isNotBlank)?.let {
            AgentActivityTurnTrigger.Display.Channel(
                channelName = it,
                senderName = senderName?.takeIf(String::isNotBlank),
                thread = kind == "thread",
            )
        }
        else -> null
    }

/** Who woke a turn, as web `formatTurnTrigger` words it (the caller picks the localized sentence). */
sealed interface AgentActivityTriggerDescription {
    data object HiddenDm : AgentActivityTriggerDescription
    data object HiddenPrivateChannel : AgentActivityTriggerDescription
    /** Web `activity.overview.trigger.unresolved`: "woken by a message". */
    data object Unresolved : AgentActivityTriggerDescription
    /** A DM whose other member is not named. */
    data object Dm : AgentActivityTriggerDescription
    data object AppEvent : AgentActivityTriggerDescription
    /** An app event the server named. */
    data class AppEventFrom(val app: String, val summary: String) : AgentActivityTriggerDescription
    /** [peer] keeps its `@`. */
    data class DmFrom(val peer: String) : AgentActivityTriggerDescription
    /** A waking message whose sender is unknown. [channel] is the target's channel part, e.g. `#proj`. */
    data class Target(val channel: String) : AgentActivityTriggerDescription
    /** [sender] carries `@`. */
    data class Message(val sender: String, val channel: String) : AgentActivityTriggerDescription
    data class Thread(val sender: String, val channel: String) : AgentActivityTriggerDescription
}

private val dmTargetPattern = Regex("^dm:(@[^:]+)")

fun AgentActivityTurnTrigger?.describe(): AgentActivityTriggerDescription? {
    when (this) {
        null -> return null
        is AgentActivityTurnTrigger.Hidden ->
            return when (place) {
                AgentActivityTurnTrigger.HiddenPlace.Dm -> AgentActivityTriggerDescription.HiddenDm
                AgentActivityTurnTrigger.HiddenPlace.PrivateChannel -> AgentActivityTriggerDescription.HiddenPrivateChannel
            }
        AgentActivityTurnTrigger.Unresolved -> return AgentActivityTriggerDescription.Unresolved
        is AgentActivityTurnTrigger.Visible -> {
            display?.let { return it.describe() }
            val target = target?.takeIf { it.isNotEmpty() } ?: return null
            if (target.startsWith("agent-event:")) {
                // Pruned or ambiguous events, and older servers, keep the generic sentence.
                return appEvent?.let { AgentActivityTriggerDescription.AppEventFrom(it.appName, it.summary) }
                    ?: AgentActivityTriggerDescription.AppEvent
            }
            dmTargetPattern.find(target)?.let { return AgentActivityTriggerDescription.DmFrom(it.groupValues[1]) }
            val parts = target.split(":")
            val channel = parts.firstOrNull() ?: target
            val threadShortId = parts.getOrNull(1)?.takeIf { it.isNotEmpty() }
            val senderHandle = sender?.takeIf { it.isNotEmpty() }?.let { "@$it" }
                ?: return AgentActivityTriggerDescription.Target(channel)
            return if (threadShortId != null) {
                AgentActivityTriggerDescription.Thread(senderHandle, channel)
            } else {
                AgentActivityTriggerDescription.Message(senderHandle, channel)
            }
        }
    }
}

/** Web `formatTriggerDisplay`: the sentence from the server's names. */
private fun AgentActivityTurnTrigger.Display.describe(): AgentActivityTriggerDescription =
    when (this) {
        is AgentActivityTurnTrigger.Display.Dm ->
            (senderName ?: peerName)?.let { AgentActivityTriggerDescription.DmFrom("@$it") }
                ?: AgentActivityTriggerDescription.Dm
        is AgentActivityTurnTrigger.Display.Channel -> {
            val channel = "#$channelName"
            val sender = senderName?.let { "@$it" }
            when {
                sender == null -> AgentActivityTriggerDescription.Target(channel)
                thread -> AgentActivityTriggerDescription.Thread(sender, channel)
                else -> AgentActivityTriggerDescription.Message(sender, channel)
            }
        }
    }

/**
 * The exact waking message, only where the viewer may see it (web `TriggerMessageLink`): a visible
 * trigger with both ids.
 */
fun AgentActivityTurnTrigger?.openableMessage(): Pair<String, MessageId>? {
    val visible = this as? AgentActivityTurnTrigger.Visible ?: return null
    val channelId = visible.channelId?.takeIf { it.isNotBlank() } ?: return null
    val messageId = visible.messageId?.takeIf { it.isNotBlank() } ?: return null
    return channelId to MessageId(messageId)
}

/** A turn's last reply, as far as the viewer may read it. */
sealed interface AgentActivityTurnReply {
    data class Loaded(
        val content: String,
        val createdAtEpochMillis: Long?,
        /** Where the message lives, for opening it (web `toMessage`). */
        val channelId: String? = null,
    ) : AgentActivityTurnReply

    /** Not found or not readable by this viewer: web shows one line for these (and for failures). */
    data object Unavailable : AgentActivityTurnReply

    /** The request failed for a passing reason (network, 5xx, empty body): worth asking again. */
    data object Failed : AgentActivityTurnReply

    /** 429: a passing failure too, but an automatic reader waits [retryAfterMillis] (`Retry-After`, null when absent) first. */
    data class RateLimited(val retryAfterMillis: Long?) : AgentActivityTurnReply
}

const val AGENT_ACTIVITY_OVERVIEW_PAGE_SIZE: Int = 30

/** Shared repository for the Activity overview, over the shared network boundary. */
interface AgentActivityOverviewRepository {
    suspend fun loadTurns(
        priority: DataRequestPriority,
        agentId: MemberId,
        before: String? = null,
        limit: Int = AGENT_ACTIVITY_OVERVIEW_PAGE_SIZE,
    ): DataResult<AgentActivityTurnPage>

    suspend fun loadReply(priority: DataRequestPriority, messageId: MessageId): AgentActivityTurnReply

    /**
     * `GET /agents/:id/operator-events` from [sinceEpochMillis] (all of them when null), newest
     * first (AgentOperatorEvents.kt).
     */
    suspend fun loadOperatorEvents(
        priority: DataRequestPriority,
        agentId: MemberId,
        sinceEpochMillis: Long?,
    ): DataResult<AgentOperatorEventsPage>
}

class RealAgentActivityOverviewRepository(
    private val networkClient: RaftNetworkClient,
    private val logger: (String) -> Unit = {},
    /** Message storage Phase 2c: where a loaded reply's context page is offered; it never changes the result. */
    private val contextPageSink: RaftMessageContextPageSink? = null,
    /** Explicit server scope for cross-surface readers (e.g. Working Now). */
    private val serverIdOverride: ServerId? = null,
) : AgentActivityOverviewRepository {
    override suspend fun loadTurns(
        priority: DataRequestPriority,
        agentId: MemberId,
        before: String?,
        limit: Int,
    ): DataResult<AgentActivityTurnPage> {
        val response = networkClient.request(
            priority = priority,
            path = "agents/${agentId.value}/activity-summaries",
            query = listOfNotNull("limit" to limit.toString(), before?.let { "before" to it }),
            serverIdOverride = serverIdOverride,
        )
        if (response.code == 401 || response.code == 403) {
            val envelope = response.parseHttpErrorEnvelope()
            return DataResult.NoPermission(
                PermissionBlocker(
                    code = "activity_summaries_${response.code}",
                    serverMessage = envelope?.serverMessage,
                    serverCode = envelope?.serverCode,
                    traceId = response.traceId,
                )
            )
        }
        if (!response.isSuccessful) {
            val envelope = response.parseHttpErrorEnvelope()
            return DataResult.Error(
                ScreenError(
                    code = "activity_summaries_${response.code}",
                    retryable = response.code == 0 || response.code == 408 || response.code == 429 || response.code >= 500,
                    serverMessage = envelope?.serverMessage,
                    serverCode = envelope?.serverCode,
                    traceId = response.traceId,
                    httpStatus = response.code.takeIf { it > 0 },
                )
            )
        }
        val page = response.bodyText?.let { body ->
            parseSharedAgentActivityTurnPage(body) { message -> logger("agent_activity_overview $message") }
        } ?: return DataResult.Error(ScreenError("activity_summaries_contract_mismatch", retryable = false, traceId = response.traceId))
        return DataResult.Content(page)
    }

    override suspend fun loadOperatorEvents(
        priority: DataRequestPriority,
        agentId: MemberId,
        sinceEpochMillis: Long?,
    ): DataResult<AgentOperatorEventsPage> {
        val response = networkClient.request(
            priority = priority,
            path = "agents/${agentId.value}/operator-events",
            query = listOfNotNull(sinceEpochMillis?.let { "since" to it.toString() }),
        )
        if (response.code == 401 || response.code == 403) {
            val envelope = response.parseHttpErrorEnvelope()
            return DataResult.NoPermission(
                PermissionBlocker(
                    code = "operator_events_${response.code}",
                    serverMessage = envelope?.serverMessage,
                    serverCode = envelope?.serverCode,
                    traceId = response.traceId,
                )
            )
        }
        if (!response.isSuccessful) {
            val envelope = response.parseHttpErrorEnvelope()
            return DataResult.Error(
                ScreenError(
                    code = "operator_events_${response.code}",
                    retryable = response.code == 0 || response.code >= 500,
                    serverMessage = envelope?.serverMessage,
                    serverCode = envelope?.serverCode,
                    traceId = response.traceId,
                )
            )
        }
        val page = response.bodyText?.let { parseSharedAgentOperatorEventsPage(it) }
            ?: return DataResult.Error(ScreenError("operator_events_contract_mismatch", retryable = false, traceId = response.traceId))
        return DataResult.Content(page)
    }

    override suspend fun loadReply(priority: DataRequestPriority, messageId: MessageId): AgentActivityTurnReply {
        // Before the request, which is bound to the same server: the page is stored under the server that answered it.
        val pendingContextPage = contextPageSink?.beginRequest(serverId = null)
        val response = networkClient.request(
            priority = priority,
            path = "messages/context/${messageId.value}",
            query = listOf("before" to "0", "after" to "0"),
            serverIdOverride = pendingContextPage?.serverId?.let(::ServerId),
        )
        if (response.code == 429) return AgentActivityTurnReply.RateLimited(response.raftRetryAfterMillis())
        if (response.code in 400..499 && response.code != 408) {
            return AgentActivityTurnReply.Unavailable
        }
        val body = response.bodyText?.takeIf { response.isSuccessful && it.isNotBlank() }
            ?: return AgentActivityTurnReply.Failed
        val payload = parseSharedMessageContext(body, fallbackThreadId = ThreadId(messageId.value))
        val targetId = payload.targetMessageId ?: messageId
        val message = payload.messages.firstOrNull { it.id == targetId } ?: return AgentActivityTurnReply.Unavailable
        if (!message.deletedAt.isNullOrBlank() || message.hiddenForMe) {
            return AgentActivityTurnReply.Unavailable
        }
        pendingContextPage?.offer(body)
        return AgentActivityTurnReply.Loaded(
            content = messageNotificationText(message.body, message.metadata),
            createdAtEpochMillis = message.createdAtEpochMillis,
            channelId = (message.channelId ?: payload.channelId)?.value?.takeIf { it.isNotBlank() },
        )
    }
}
