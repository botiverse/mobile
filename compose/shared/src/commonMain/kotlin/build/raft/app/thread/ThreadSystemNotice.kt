package build.raft.app.thread

import androidx.compose.runtime.Composable
import build.raft.app.data.SystemNotice
import build.raft.app.data.SystemNoticeDurationParts
import build.raft.app.data.SystemNoticeSegment
import build.raft.app.data.actionCardDisplayLocale
import build.raft.app.data.renderSystemNoticeLine
import build.raft.app.data.systemNoticeDurationParts
import build.raft.app.data.systemNoticeOf
import build.raft.app.raftLocalizedShortDateTime
import build.raft.app.resources.*

/*
 * A generic system notice (`actionMetadata.kind: "system-notice"`, botiverse/slock #19029, web
 * `SystemNoticeText.tsx`) in the reader's language: each line's template in the App's UI language
 * (else English) with its params filled in. Entities are named as the reader knows them, else by
 * their fallback; a duration and a time are formatted here. The row's stored English text is
 * shown instead for anything the App can't read (SystemNotice.kt).
 */

/** The generic system notice [this] system line carries; null for any other line. */
internal fun RaftThreadMessageItem.systemNotice(): SystemNotice? = if (isSystemMessage()) systemNoticeOf(metadata) else null

/** The notice's lines in the reader's language, one per line (web `SystemNoticeText`). */
@Composable
internal fun systemNoticeText(
    notice: SystemNotice,
    displayLocale: String = actionCardDisplayLocale(rememberRaftUiLocaleTag()),
): String {
    val names = LocalThreadActionCardNames.current
    val viewerServerId = LocalThreadViewerServerId.current
    val text = StringBuilder()
    for ((index, line) in notice.lines.withIndex()) {
        if (index > 0) text.append('\n')
        for (segment in renderSystemNoticeLine(line, displayLocale)) {
            when (segment) {
                is SystemNoticeSegment.Text -> text.append(segment.text)
                is SystemNoticeSegment.Ref ->
                    text.append(names.actionCardSpecEntityName(segment.ref, segment.ref.serverId, viewerServerId)?.takeIf { it.isNotBlank() } ?: segment.ref.fallback)
                is SystemNoticeSegment.Duration -> text.append(systemNoticeDurationText(segment.ms))
                is SystemNoticeSegment.Time -> text.append(raftLocalizedShortDateTime(segment.epochMs))
            }
        }
    }
    return text.toString()
}

/** Web `formatSystemNoticeDuration`: seconds under a minute, minutes under 90, else hours to one decimal. */
@Composable
internal fun systemNoticeDurationText(ms: Long): String =
    when (val parts = systemNoticeDurationParts(ms)) {
        is SystemNoticeDurationParts.Seconds ->
            stringResource(
                if (parts.count == 1L) Res.string.system_notice_duration_seconds_one else Res.string.system_notice_duration_seconds_other,
                parts.count.toInt(),
            )
        is SystemNoticeDurationParts.Minutes ->
            stringResource(
                if (parts.count == 1L) Res.string.system_notice_duration_minutes_one else Res.string.system_notice_duration_minutes_other,
                parts.count.toInt(),
            )
        is SystemNoticeDurationParts.Hours -> {
            val whole = (parts.tenths / 10).toInt()
            val tenth = (parts.tenths % 10).toInt()
            when {
                tenth != 0 -> stringResource(Res.string.system_notice_duration_hours_fraction, whole, tenth)
                whole == 1 -> stringResource(Res.string.system_notice_duration_hours_one, whole)
                else -> stringResource(Res.string.system_notice_duration_hours_other, whole)
            }
        }
    }
