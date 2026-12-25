package build.raft.app

import androidx.compose.runtime.Composable
import build.raft.app.data.AgentMigrationNotice
import build.raft.app.data.isHosted
import build.raft.app.format.RaftFormatLocale
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.*

/*
 * The sizes and percentages on the migration card while a move between computers (or the upload
 * to the cloud) runs, as the web writes them (botiverse/slock staging 6935917a0f and slock#19914,
 * web components/agentMigration/presentation.ts `migrationSourceStageMessage`,
 * `migrationStepProgress`, and `migrationDownloadStageMessage`):
 * - running step inline progress ([stepProgress]): the share the target has downloaded (`43%`)
 *   while downloading, or the size packed so far (`1.2 GiB`) while a computer move packs (no
 *   number while `scanning`, while a two-pass move copies ahead, on a cloud move whose step also
 *   uploads, or once all chunks have landed and the target unpacks);
 * - packing status line: the files packed so far (`sourceBuildProgress` when `phase != "scanning"`
 *   and `files > 0`, without repeating the packed byte size);
 * - downloading status line: `"received of total, compressed"` (`transferProgress`, without
 *   repeating the percentage).
 * Sizes use web `formatMigrationSize` (binary units, [formatAgentMigrationSize]).
 *
 * The times on that line (botiverse/slock staging 7a631c0ffe, the same two functions): before the
 * source stopped the agent, how long at most it still waits for it (owner status
 * `sourceDrainUntil`); once it stopped it and packs without reporting sizes yet, how long packing
 * has run (`sourceQuiescedAt`). Both against the caller's clock ([AgentMigrationSectionInputs.nowMillis]).
 */

private const val MinuteMillis = 60_000L

/**
 * What the running step says beside its title (web `MigrationStepProgress`, slock#19914): the
 * share the target has downloaded, or, while the source packs a computer move, the size packed so
 * far (the source reports no total, so there is no share to give).
 */
internal sealed interface AgentMigrationStepProgress {
    data class Percent(val percent: Int) : AgentMigrationStepProgress

    data class Size(val bytes: Long) : AgentMigrationStepProgress
}

internal fun AgentMigrationNotice.stepProgress(): AgentMigrationStepProgress? {
    if (state == "ready") {
        val progress = transferProgress
        if (progress == null || progress.totalBytes <= 0L || progress.receivedChunks >= progress.totalChunks) return null
        val received = progress.receivedBytes.coerceAtLeast(0L)
        // Floor, so it never reads 100% before the last chunk lands.
        val percent =
            when {
                received >= progress.totalBytes -> 99
                received > Long.MAX_VALUE / 100L -> ((received.toDouble() / progress.totalBytes.toDouble()) * 100.0).toInt().coerceIn(0, 99)
                else -> ((received * 100L) / progress.totalBytes).toInt().coerceIn(0, 99)
            }
        return AgentMigrationStepProgress.Percent(percent)
    }
    if ((state == "provisioning" || state == "prep") && sourceQuiescedAt != null && transportControlRegisteredAt == null) {
        // A move to the cloud packs and uploads in one step: the packed size there would read as uploaded.
        if (isHosted) return null
        val progress = sourceBuildProgress
        return if (progress != null && progress.phase != "scanning" && progress.bytes > 0L) {
            AgentMigrationStepProgress.Size(progress.bytes)
        } else {
            null
        }
    }
    return null
}

/** Locale-aware whole percent matching web `intl.formatNumber(percent / 100, { style: "percent" })`. */
internal fun formatAgentMigrationPercent(percent: Int, locale: RaftFormatLocale): String {
    val clamped = percent.coerceIn(0, 100)
    return when (locale) {
        RaftFormatLocale.Spanish,
        RaftFormatLocale.Russian -> "$clamped\u00A0%"
        else -> "$clamped%"
    }
}

/**
 * What the source says before it stopped the agent, when it did not say what it waits for
 * (`sourceDrain` null; web `migrationSourceStageMessage` without `sourceQuiescedAt`).
 */
internal sealed interface AgentMigrationStoppingLine {
    /** Web `agent.detail.migrationWaitingForAgent`: [minutes] at most, rounded up, at least 1. */
    data class Waiting(val minutes: Long) : AgentMigrationStoppingLine

    /** Web `agent.detail.migrationStoppingSource`: no wait (no `sourceDrainUntil`, unreadable, or passed). */
    data object Stopping : AgentMigrationStoppingLine
}

internal fun AgentMigrationNotice.stoppingLine(nowMillis: Long): AgentMigrationStoppingLine {
    // Web: `Date.parse(sourceDrainUntil) - currentTimeMs()`; NaN (absent or unreadable) is not > 0.
    val untilMs = parseRaftTimestampEpochMillisOrNull(sourceDrainUntil) ?: return AgentMigrationStoppingLine.Stopping
    val remainingMs = untilMs - nowMillis
    if (remainingMs <= 0L) return AgentMigrationStoppingLine.Stopping
    // Web `Math.max(1, Math.ceil(remainingMs / 60_000))`.
    return AgentMigrationStoppingLine.Waiting(maxOf(1L, (remainingMs + MinuteMillis - 1) / MinuteMillis))
}

/** What the source says once it stopped the agent and packs its workspace (web `migrationSourceStageMessage`). */
internal sealed interface AgentMigrationPackingLine {
    /** Web `agent.detail.migrationPackingProgress`: shown once the source is packing and reported files (size is on the step). */
    data class Progress(val files: Long) : AgentMigrationPackingLine

    /** Web `agent.detail.migrationPackingElapsed`: nothing packed reported yet, packing for [minutes] (floored, at least 1). */
    data class Elapsed(val minutes: Long) : AgentMigrationPackingLine

    /** Web `agent.detail.migrationPacking`: nothing packed reported yet, under a minute in (or no readable `sourceQuiescedAt`). */
    data object Plain : AgentMigrationPackingLine
}

internal fun AgentMigrationNotice.packingLine(nowMillis: Long): AgentMigrationPackingLine {
    // The size packed so far is on the step (stepProgress); listing files (`scanning`) is not packing.
    val progress = sourceBuildProgress
    if (progress != null && progress.phase != "scanning" && progress.files > 0L) {
        return AgentMigrationPackingLine.Progress(progress.files)
    }
    // Web `Math.floor((currentTimeMs() - Date.parse(sourceQuiescedAt)) / 60_000)`, shown from 1.
    val quiescedMs = parseRaftTimestampEpochMillisOrNull(sourceQuiescedAt) ?: return AgentMigrationPackingLine.Plain
    val elapsedMinutes = (nowMillis - quiescedMs).floorDiv(MinuteMillis)
    return if (elapsedMinutes >= 1L) AgentMigrationPackingLine.Elapsed(elapsedMinutes) else AgentMigrationPackingLine.Plain
}

/** State `ready`: the upload is done and the target downloads chunk by chunk (web `migrationDownloadStageMessage`). */
internal sealed interface AgentMigrationDownloadLine {
    /** Web `agent.detail.migrationReady`: no download progress reported yet. */
    data object Ready : AgentMigrationDownloadLine

    /** Web `agent.detail.migrationDownloading`: downloaded and total compressed sizes (percent is on the step). */
    data class Downloading(val receivedBytes: Long, val totalBytes: Long) : AgentMigrationDownloadLine

    /** Web `agent.detail.migrationUnpacking`: every chunk is in. */
    data object Unpacking : AgentMigrationDownloadLine
}

internal fun AgentMigrationNotice.downloadLine(): AgentMigrationDownloadLine {
    val progress = transferProgress
    if (progress == null || progress.totalChunks == 0L || progress.totalBytes <= 0L) return AgentMigrationDownloadLine.Ready
    if (progress.receivedChunks >= progress.totalChunks) return AgentMigrationDownloadLine.Unpacking
    return AgentMigrationDownloadLine.Downloading(progress.receivedBytes, progress.totalBytes)
}

@Composable
internal fun agentMigrationStoppingMessage(notice: AgentMigrationNotice, source: String, nowMillis: Long): String =
    when (val line = notice.stoppingLine(nowMillis)) {
        is AgentMigrationStoppingLine.Waiting ->
            stringResource(
                if (line.minutes == 1L) {
                    Res.string.agent_migration_detail_migration_waiting_for_agent_one
                } else {
                    Res.string.agent_migration_detail_migration_waiting_for_agent_other
                },
                source,
                line.minutes.toInt(),
            )
        AgentMigrationStoppingLine.Stopping -> stringResource(Res.string.agent_migration_detail_migration_stopping_source, source)
    }

@Composable
internal fun agentMigrationPackingMessage(notice: AgentMigrationNotice, source: String, nowMillis: Long): String =
    when (val line = notice.packingLine(nowMillis)) {
        is AgentMigrationPackingLine.Progress ->
            stringResource(
                Res.string.agent_migration_detail_migration_packing_progress,
                source,
                agentMigrationCount(line.files),
            )
        is AgentMigrationPackingLine.Elapsed ->
            stringResource(
                if (line.minutes == 1L) {
                    Res.string.agent_migration_detail_migration_packing_elapsed_one
                } else {
                    Res.string.agent_migration_detail_migration_packing_elapsed_other
                },
                source,
                line.minutes.toInt(),
            )
        AgentMigrationPackingLine.Plain -> stringResource(Res.string.agent_migration_detail_migration_packing, source)
    }

@Composable
internal fun agentMigrationDownloadMessage(notice: AgentMigrationNotice, source: String, target: String): String =
    when (val line = notice.downloadLine()) {
        AgentMigrationDownloadLine.Ready -> stringResource(Res.string.agent_migration_detail_migration_ready, source, target)
        AgentMigrationDownloadLine.Unpacking -> stringResource(Res.string.agent_migration_detail_migration_unpacking, source, target)
        is AgentMigrationDownloadLine.Downloading ->
            stringResource(
                Res.string.agent_migration_detail_migration_downloading,
                target,
                formatAgentMigrationSize(line.receivedBytes),
                formatAgentMigrationSize(line.totalBytes),
            )
    }
