package build.raft.app.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftLucideIconName
import build.raft.app.components.RaftSlotIcon
import build.raft.app.currentRaftEffectiveDateTimeContext
import build.raft.app.data.VOICE_CALL_RECORD_TRANSCRIPT_FILENAME
import build.raft.app.data.VoiceCallRecordMetadata
import build.raft.app.data.formatVoiceCallDuration
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

internal const val ThreadVoiceCallRecordCardTagPrefix: String = "voice-call-record-card-"

/**
 * Resolve valid [VoiceCallRecordMetadata] for rendering a timeline row, or `null` when
 * rich content is disabled, an action card owns the row, the message is retracted, or metadata is absent/invalid.
 */
internal fun resolveThreadVoiceCallRecordMetadata(
    metadata: Map<String, String>,
    richContentEnabled: Boolean = true,
    hasActionCard: Boolean = false,
    isRetracted: Boolean = false,
): VoiceCallRecordMetadata? {
    if (!richContentEnabled || hasActionCard || isRetracted) return null
    return build.raft.app.data.readVoiceCallRecordMetadataFromMetadata(metadata)
}

/** True when a valid voice call record card owns this message and suppresses raw `call-transcript.txt` attachment chips. */
internal fun shouldSuppressVoiceCallRecordAttachments(
    metadata: Map<String, String>,
    richContentEnabled: Boolean = true,
    hasActionCard: Boolean = false,
    isRetracted: Boolean = false,
): Boolean =
    resolveThreadVoiceCallRecordMetadata(
        metadata = metadata,
        richContentEnabled = richContentEnabled,
        hasActionCard = hasActionCard,
        isRetracted = isRetracted,
    ) != null

/** Find the linked `call-transcript.txt` attachment on a thread message (web `findVoiceCallTranscriptAttachment`). */
internal fun findThreadVoiceCallTranscriptAttachment(
    attachments: List<RaftThreadAttachmentItem>,
): RaftThreadAttachmentItem? {
    if (attachments.isEmpty()) return null
    val exact = attachments.firstOrNull { it.name == VOICE_CALL_RECORD_TRANSCRIPT_FILENAME }
    if (exact != null) return exact
    return attachments.firstOrNull { it.mimeType.lowercase().startsWith("text/plain") }
}

/** Pure local clock range (`HH:mm – HH:mm` or 12-hour equivalent) for a call record card. */
internal fun formatVoiceCallLocalTimeRange(
    startedAt: String,
    endedAt: String,
    timeContext: RaftTimeContext,
): String {
    val startClock = timeContext.formatClock(startedAt)?.trim().orEmpty()
    val endClock = timeContext.formatClock(endedAt)?.trim().orEmpty()
    return when {
        startClock.isNotEmpty() && endClock.isNotEmpty() -> "$startClock – $endClock"
        startClock.isNotEmpty() -> startClock
        else -> endClock
    }
}

/**
 * Converged Option C voice call record card (`#wg-live:#80` / `#wg-live:#81`):
 * - Authored by the caller (`ThreadMessageCard` keeps the caller's own avatar, name, and
 *   timestamp; message grouping breaks around call records so they never merge).
 * - Hairline `FileRow`-style container (`layer-card`, 1dp `line-hairline`, container radius) with
 *   phone icon tile, localized title + duration (`Voice call · 4:18` / `Call interrupted · 4:18`),
 *   and local time range (no "N turns" count).
 * - Phone / narrow (`Compact`): unified card with NO horizontal divider line; "View full
 *   conversation ↗" sits cleanly beneath the time range.
 * - Tablet / wide (`Wide`): single horizontal row with right-aligned "View full conversation ↗".
 * - Zero-speech calls (`!hasTranscript || transcriptLocation == None`) or `readOnly` are
 *   non-clickable with no press/hover tint and omit the link.
 */
@Composable
internal fun ThreadVoiceCallRecordCard(
    message: RaftThreadMessageItem,
    metadata: VoiceCallRecordMetadata,
    readOnly: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    timeContext: RaftTimeContext? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val isWide = RaftTheme.scale == RaftScale.Wide
    val effectiveTimeContext = currentRaftEffectiveDateTimeContext(timeContext)
    val durationText = formatVoiceCallDuration(metadata.durationSec)
    val titleText =
        if (metadata.interrupted) {
            stringResource(Res.string.voice_call_record_interrupted_title, durationText)
        } else {
            stringResource(Res.string.voice_call_record_title, durationText)
        }
    val timeRange = formatVoiceCallLocalTimeRange(metadata.startedAt, metadata.endedAt, effectiveTimeContext)
    val metaLine =
        when {
            !metadata.hasTranscript -> {
                val noTranscript = stringResource(Res.string.voice_call_record_no_transcript)
                if (timeRange.isNotEmpty()) "$timeRange · $noTranscript" else noTranscript
            }
            metadata.interrupted -> {
                val partialSaved = stringResource(Res.string.voice_call_record_partial_saved)
                if (timeRange.isNotEmpty()) "$timeRange · $partialSaved" else partialSaved
            }
            else -> timeRange
        }
    val canOpen = metadata.canOpenTranscript && !readOnly
    val viewConversationLabel = stringResource(Res.string.voice_call_record_view_conversation)

    val shape = RoundedCornerShape(RaftRadius.Container)
    val edge = colors.lineHairline.compositeOver(colors.layerCard)
    val baseCardModifier =
        modifier
            .padding(top = 4.dp)
            .widthIn(max = 440.dp)
            .fillMaxWidth()
            .testTag("$ThreadVoiceCallRecordCardTagPrefix${message.id}")
            .clip(shape)
            .background(colors.layerCard, shape)
            .border(RaftStroke.Hairline, edge, shape)
    val interactiveCardModifier =
        if (canOpen) {
            baseCardModifier
                .heightIn(min = 48.dp)
                .raftClickable(
                    onClick = onOpen,
                    role = Role.Button,
                    onClickLabel = viewConversationLabel,
                    shape = shape,
                    tier = RaftHoverTier.Subtle,
                )
        } else {
            baseCardModifier
        }

    Row(
        modifier = interactiveCardModifier.padding(start = 8.dp, top = 8.dp, end = 12.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = if (isWide) Alignment.CenterVertically else Alignment.Top,
    ) {
        Box(
            modifier =
                Modifier
                    .padding(top = if (isWide) 0.dp else 2.dp)
                    .size(32.dp)
                    .clip(RoundedCornerShape(RaftRadius.Chip))
                    .background(colors.fillSubtle),
            contentAlignment = Alignment.Center,
        ) {
            RaftSlotIcon(
                name = if (metadata.interrupted) RaftLucideIconName.PhoneOff else RaftLucideIconName.Phone,
                size = 16.dp,
                color = colors.foregroundMuted,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            RaftText(
                text = titleText,
                style = typography.footnote.copy(fontWeight = FontWeight.Medium),
                color = colors.foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (metaLine.isNotEmpty()) {
                RaftText(
                    text = metaLine,
                    style = typography.caption,
                    color = colors.foregroundHint,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (canOpen && !isWide) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = viewConversationLabel,
                        style = typography.caption.copy(fontWeight = FontWeight.Medium),
                        color = colors.foregroundMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RaftSlotIcon(
                        name = RaftLucideIconName.ArrowUpRight,
                        size = 14.dp,
                        color = colors.foregroundMuted,
                    )
                }
            }
        }
        if (canOpen && isWide) {
            Row(
                modifier = Modifier.padding(start = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText(
                    text = viewConversationLabel,
                    style = typography.caption.copy(fontWeight = FontWeight.Medium),
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    softWrap = false,
                )
                RaftSlotIcon(
                    name = RaftLucideIconName.ArrowUpRight,
                    size = 14.dp,
                    color = colors.foregroundMuted,
                )
            }
        }
    }
}
