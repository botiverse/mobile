package build.raft.app.members

import androidx.compose.runtime.Composable
import build.raft.app.data.AgentWorkerDoing
import build.raft.app.data.AgentWorkerOutputKind
import build.raft.app.data.AgentWorkerRow
import build.raft.app.data.AgentWorkersComputerSnapshot
import build.raft.app.resources.*
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Under 2 minutes, a last output reads "just now" (matches `workerObservabilityText.ts` & `raft worker list`). */
internal const val WORKER_OUTPUT_JUST_NOW_MS: Long = 2L * 60_000L

/** Pure representation of a Worker row's observed output state (testable without Compose). */
internal sealed interface AgentWorkerObservedOutput {
    val warning: Boolean

    data class NoOutputThisTurn(override val warning: Boolean) : AgentWorkerObservedOutput

    data class LastOutputJustNow(
        val kind: AgentWorkerOutputKind?,
        override val warning: Boolean,
    ) : AgentWorkerObservedOutput

    data class LastOutputAgo(
        val elapsedMs: Long,
        val kind: AgentWorkerOutputKind?,
        override val warning: Boolean,
    ) : AgentWorkerObservedOutput
}

/** Pure representation of a Worker row's observed last action (suppressed while `doing == Tool`). */
internal data class AgentWorkerObservedAction(
    val ageMs: Long,
    val tool: String?,
    /** True when there is no output part, so this action starts the line (capitalized in en). */
    val startsLine: Boolean,
)

internal data class AgentWorkerObservedSummary(
    val output: AgentWorkerObservedOutput?,
    val action: AgentWorkerObservedAction?,
)

/** True iff the daemon reported any `machine:worker-observed-v1` field for this row. */
internal fun AgentWorkerRow.isObservedByDaemon(): Boolean =
    lastOutputAt != null || cpuPct != null || rssBytes != null || steps != null || noOutputAfterMs != null

/**
 * Computes the observed output + last-action summary for a live Worker row (`slock#18270` / `#18277`,
 * parity with `workerObservabilityText.ts:workerObservedLine`).
 *
 * Fail-quiet contract:
 * - Returns null when [stale] is true or when the daemon sends none of the observed fields.
 * - Absent fields never produce a warning; `noOutputAfterMs == 0L` means off (never warns).
 * - `action` is suppressed whenever `doing == AgentWorkerDoing.Tool`.
 */
internal fun resolveAgentWorkerObservedSummary(
    row: AgentWorkerRow,
    stale: Boolean,
    nowMillis: Long,
    readAtMillis: Long,
): AgentWorkerObservedSummary? {
    if (stale || !row.isObservedByDaemon()) return null
    val sinceRead = maxOf(0L, nowMillis - readAtMillis)
    val turnStartMs = row.turnStartedAtEpochMillis
    val turnRunning = turnStartMs != null
    val lastOutputMs = row.lastOutputAtEpochMillis
    val baseNoOutputMs = row.noOutputForMs
    val output: AgentWorkerObservedOutput? =
        if (lastOutputMs != null && baseNoOutputMs != null) {
            val noOutputMs = baseNoOutputMs + sinceRead
            val beforeTurn = turnRunning && lastOutputMs < turnStartMs
            val stretchMs =
                if (beforeTurn) maxOf(0L, noOutputMs - (turnStartMs - lastOutputMs))
                else noOutputMs
            val threshold = row.noOutputAfterMs
            val warning = turnRunning && threshold != null && threshold > 0L && stretchMs >= threshold
            when {
                beforeTurn -> AgentWorkerObservedOutput.NoOutputThisTurn(warning = warning)
                noOutputMs < WORKER_OUTPUT_JUST_NOW_MS ->
                    AgentWorkerObservedOutput.LastOutputJustNow(kind = row.outputKind, warning = warning)
                else ->
                    AgentWorkerObservedOutput.LastOutputAgo(
                        elapsedMs = noOutputMs,
                        kind = row.outputKind,
                        warning = warning,
                    )
            }
        } else {
            null
        }

    val lastEventMs = row.lastEventAtEpochMillis
    val action: AgentWorkerObservedAction? =
        if (row.doing != AgentWorkerDoing.Tool && lastEventMs != null) {
            val tool = row.steps?.firstOrNull()?.tool ?: row.tool
            AgentWorkerObservedAction(
                ageMs = maxOf(0L, nowMillis - lastEventMs),
                tool = tool,
                startsLine = output == null,
            )
        } else {
            null
        }

    return if (output != null || action != null) {
        AgentWorkerObservedSummary(output = output, action = action)
    } else {
        null
    }
}

/** Formats a non-negative Double to 1 decimal place cleanly across KMP targets (e.g. `7.8`, `1.4`). */
internal fun formatWorkerOneDecimal(value: Double): String {
    val tenths = (value.coerceAtLeast(0.0) * 10.0).roundToLong()
    val whole = tenths / 10L
    val frac = tenths % 10L
    return "$whole.$frac"
}

internal sealed interface AgentWorkerMemoryDisplay {
    data class Gigabytes(val formatted: String) : AgentWorkerMemoryDisplay

    data class Megabytes(val mb: Int) : AgentWorkerMemoryDisplay
}

private const val BYTES_PER_MIB: Double = 1024.0 * 1024.0
private const val BYTES_PER_GIB: Double = 1024.0 * 1024.0 * 1024.0

internal fun resolveWorkerMemoryDisplay(rssBytes: Long?): AgentWorkerMemoryDisplay? {
    if (rssBytes == null || rssBytes <= 0L) return null
    val gb = rssBytes.toDouble() / BYTES_PER_GIB
    return if (gb >= 1.0) {
        AgentWorkerMemoryDisplay.Gigabytes(formatWorkerOneDecimal(gb))
    } else {
        AgentWorkerMemoryDisplay.Megabytes(maxOf(1, (rssBytes.toDouble() / BYTES_PER_MIB).roundToInt()))
    }
}

internal data class MembersAgentWorkerObservedText(
    val outputText: String?,
    val outputWarning: Boolean,
    val actionText: String?,
)

@Composable
private fun membersWorkerOutputKindText(kind: AgentWorkerOutputKind): String =
    when (kind) {
        AgentWorkerOutputKind.Commit -> stringResource(Res.string.member_activity_workers_observed_kind_commit)
        AgentWorkerOutputKind.Files -> stringResource(Res.string.member_activity_workers_observed_kind_files)
        AgentWorkerOutputKind.Message -> stringResource(Res.string.member_activity_workers_observed_kind_message)
        AgentWorkerOutputKind.Task -> stringResource(Res.string.member_activity_workers_observed_kind_task)
    }

@Composable
internal fun membersWorkerObservedOutputText(output: AgentWorkerObservedOutput): String =
    when (output) {
        is AgentWorkerObservedOutput.NoOutputThisTurn ->
            stringResource(Res.string.member_activity_workers_observed_no_output_this_turn)
        is AgentWorkerObservedOutput.LastOutputJustNow -> {
            val kind = output.kind
            if (kind != null) {
                stringResource(Res.string.member_activity_workers_observed_last_output_just_now, membersWorkerOutputKindText(kind))
            } else {
                stringResource(Res.string.member_activity_workers_observed_last_output_just_now_no_kind)
            }
        }
        is AgentWorkerObservedOutput.LastOutputAgo -> {
            val span = membersWorkerSpanText(output.elapsedMs)
            val kind = output.kind
            if (kind != null) {
                stringResource(Res.string.member_activity_workers_observed_last_output, span, membersWorkerOutputKindText(kind))
            } else {
                stringResource(Res.string.member_activity_workers_observed_last_output_no_kind, span)
            }
        }
    }

@Composable
private fun membersWorkerAgeText(ms: Long): String =
    if (ms < 60_000L) {
        val seconds = maxOf(0, (ms.toDouble() / 1000.0).roundToInt())
        stringResource(Res.string.member_activity_workers_span_seconds, seconds)
    } else {
        membersWorkerSpanText(ms)
    }

@Composable
internal fun membersAgentWorkerObservedLine(
    row: AgentWorkerRow,
    stale: Boolean,
    nowMillis: Long,
    readAtMillis: Long,
): MembersAgentWorkerObservedText? {
    val summary = resolveAgentWorkerObservedSummary(row = row, stale = stale, nowMillis = nowMillis, readAtMillis = readAtMillis) ?: return null
    val outputText = summary.output?.let { membersWorkerObservedOutputText(it) }
    val actionText =
        summary.action?.let { act ->
            val span = membersWorkerAgeText(act.ageMs)
            val tool = act.tool
            when {
                act.startsLine && tool != null ->
                    stringResource(Res.string.member_activity_workers_observed_last_action_start, span, tool)
                act.startsLine ->
                    stringResource(Res.string.member_activity_workers_observed_last_action_no_tool_start, span)
                tool != null ->
                    stringResource(Res.string.member_activity_workers_observed_last_action, span, tool)
                else ->
                    stringResource(Res.string.member_activity_workers_observed_last_action_no_tool, span)
            }
        }
    return MembersAgentWorkerObservedText(
        outputText = outputText,
        outputWarning = summary.output?.warning == true,
        actionText = actionText,
    )
}

@Composable
internal fun membersAgentWorkerProcessText(row: AgentWorkerRow): String? {
    val parts = mutableListOf<String>()
    row.cpuPct?.let { pct ->
        parts += stringResource(Res.string.member_activity_workers_observed_cpu, "$pct%")
    }
    when (val mem = resolveWorkerMemoryDisplay(row.rssBytes)) {
        is AgentWorkerMemoryDisplay.Gigabytes ->
            parts += stringResource(Res.string.member_activity_workers_observed_memory_gb, mem.formatted)
        is AgentWorkerMemoryDisplay.Megabytes ->
            parts += stringResource(Res.string.member_activity_workers_observed_memory_mb, mem.mb)
        null -> Unit
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
internal fun membersAgentWorkerComputerText(computer: AgentWorkersComputerSnapshot): String {
    val load1 = computer.load1
    return if (load1 != null) {
        val formattedLoad = formatWorkerOneDecimal(load1)
        if (computer.cores == 1) {
            stringResource(Res.string.member_activity_workers_detail_computer_load_one, formattedLoad)
        } else {
            stringResource(Res.string.member_activity_workers_detail_computer_load_other, formattedLoad, computer.cores)
        }
    } else {
        if (computer.cores == 1) {
            stringResource(Res.string.member_activity_workers_detail_computer_cores_one)
        } else {
            stringResource(Res.string.member_activity_workers_detail_computer_cores_other, computer.cores)
        }
    }
}
