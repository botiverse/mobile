package build.raft.app

import androidx.compose.foundation.background
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ChannelAnnouncementChangeKind
import build.raft.app.data.ChannelAnnouncementNotice
import build.raft.app.data.ChannelAnnouncementSlice
import build.raft.app.data.ConversationArtifact
import build.raft.app.data.RaftChannelAnnouncement
import build.raft.app.data.ScreenError
import build.raft.app.markdown.lucideIcon
import build.raft.app.resources.*
import build.raft.app.thread.icon
import build.raft.designsystem.components.LocalRaftListRowInks
import build.raft.designsystem.components.LocalRaftListSkeletonDelayMillis
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftChoiceList
import build.raft.designsystem.components.RaftChoiceListGroup
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftChoiceListItem
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowChevron
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftRowTone
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftSkeletonVariant
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusVariant
import build.raft.designsystem.components.rememberRaftSkeletonDelayPassed
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.theme.RaftScale
import androidx.compose.ui.unit.Dp

/*
 * Channel announcements' UI (#proj-chat:#29, flag channel_announcement_v0), as the web draws them
 * (botiverse/slock 6a848d0a: `components/channel/ChannelAnnouncementStrip.tsx`,
 * `ChannelAnnouncementField.tsx`, `channelAnnouncementNotice.ts`; raft-design
 * products/raft-chat/channel.md "The announcement"). The state is SharedChannelAnnouncementStore's.
 */

/** Test tags: the web's `data-testid`s. */
internal object ChannelAnnouncementTestTags {
    const val Strip = "channel-announcement-strip"
    const val StripPlaceholder = "channel-announcement-strip-placeholder"
    const val StripPlaceholderSkeleton = "channel-announcement-strip-placeholder-skeleton"
    const val StripLink = "channel-announcement-strip-link"
    const val StripLine = "channel-announcement-strip-line"
    const val StripDot = "channel-announcement-strip-dot"
    const val StripTime = "channel-announcement-strip-time"
    const val StripOptions = "channel-announcement-strip-options"
    const val StripCopyLink = "channel-announcement-strip-copy-link"
    const val StripSettings = "channel-announcement-strip-settings"
    const val Details = "channel-settings-announcement"
    const val DetailsItem = "channel-settings-announcement-item"
    const val DetailsMeta = "channel-settings-announcement-meta"
    const val DetailsMetaName = "channel-settings-announcement-meta-name"
    const val DetailsMetaTime = "channel-settings-announcement-meta-time"
    const val DetailsEmpty = "channel-settings-announcement-empty"
    const val DetailsUnavailable = "channel-settings-announcement-unavailable"
    const val DetailsSet = "channel-settings-announcement-set"
    const val DetailsReplace = "channel-settings-announcement-replace"
    const val DetailsRemove = "channel-settings-announcement-remove"
    const val DetailsActions = "channel-settings-announcement-actions"
    const val PickerConfirm = "channel-settings-announcement-picker-confirm"
    const val ReplaceConfirm = "channel-settings-announcement-replace-confirm"
    const val RemoveConfirm = "channel-settings-announcement-remove-confirm"
}

/**
 * A strip under a conversation's head (web `PaneRow phone="line"`, slock #18359, #triage:#779): its
 * box, seam included, is one 40dp line on a phone, where nothing sits beside it, and the head
 * height every pane shares on a wide window ([build.raft.designsystem.theme.RaftControlMetrics.headHeight]:
 * 48 by touch, 44 with a mouse, as web's `h-panel-header`), so in a split view its seam joins the
 * head of the pane beside it (an Artifact's version row). The announcement strip, its placeholder
 * and the conversion strip all take it.
 */
internal val channelPaneRowHeight: Dp
    @Composable
    get() = if (RaftTheme.scale == RaftScale.Wide) RaftTheme.controls.headHeight else 40.dp

/** Below the web's `md` (768px) the strip drops the updater's avatar and the time (Kirby, #14069). */
private val ChannelAnnouncementStripWideFrom = 768.dp

/** Who made the announcement's current version, as people read them; "Someone" when unknown. */
@Composable
internal fun channelAnnouncementAuthorName(name: String?): String =
    name?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.channel_announcement_someone)

/**
 * The strip's sentence (web `line`): unseen, who updated it (with the version's note when it has
 * one); seen, the first line of the text, else who updated it.
 */
@Composable
internal fun channelAnnouncementStripLine(announcement: RaftChannelAnnouncement, authorName: String): String {
    val note = announcement.note
    val excerpt = announcement.excerpt
    return when {
        !announcement.seen && note != null ->
            stringResource(Res.string.channel_announcement_strip_updated_with_note, authorName, note)
        !announcement.seen -> stringResource(Res.string.channel_announcement_strip_updated, authorName)
        excerpt != null -> excerpt
        else -> stringResource(Res.string.channel_announcement_strip_updated_by, authorName)
    }
}

/**
 * Reserved placeholder, as tall as the strip ([channelPaneRowHeight]), for a pinned announcement whose full payload is still loading
 * (web `ChannelAnnouncementStripPlaceholder`, slock #17116): blank for the first [delayMillis]
 * (1000ms by default) so fast loads never flash, then paints quiet skeleton bars matching the
 * strip's layout without an options button.
 */
@Composable
internal fun ChannelAnnouncementStripPlaceholder(
    modifier: Modifier = Modifier,
    delayMillis: Long = LocalRaftListSkeletonDelayMillis.current,
) {
    val stripHeight = channelPaneRowHeight
    val colors = RaftTheme.colors
    val seam = colors.lineSeam
    val shown = rememberRaftSkeletonDelayPassed(delayMillis = delayMillis)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(stripHeight)
            .background(colors.layerCanvas)
            .drawBehind {
                val y = size.height - 0.5.dp.toPx()
                drawLine(seam, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
            }
            .clearAndSetSemantics {
                testTag = ChannelAnnouncementTestTags.StripPlaceholder
            },
    ) {
        val wide = maxWidth >= ChannelAnnouncementStripWideFrom
        Row(
            Modifier
                .fillMaxWidth()
                .height(stripHeight)
                .raftSafeAreaHorizontalPadding()
                .padding(start = if (wide) 20.dp else 16.dp, end = if (wide) 12.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (shown) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .testTag(ChannelAnnouncementTestTags.StripPlaceholderSkeleton),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftSkeleton(Modifier.size(16.dp), variant = RaftSkeletonVariant.Block)
                    BoxWithConstraints(Modifier.weight(1f)) {
                        val titleWidth = minOf(112.dp, maxWidth * 0.4f)
                        val excerptWidth = minOf(176.dp, (maxWidth - titleWidth - 8.dp).coerceAtLeast(0.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RaftSkeleton(Modifier.width(titleWidth), variant = RaftSkeletonVariant.Line)
                            if (excerptWidth > 0.dp) {
                                RaftSkeleton(Modifier.width(excerptWidth), variant = RaftSkeletonVariant.Line)
                            }
                        }
                    }
                    if (wide) {
                        RaftSkeleton(Modifier.width(40.dp), variant = RaftSkeletonVariant.Line)
                    }
                }
            }
        }
    }
}

/**
 * The strip above the timeline: megaphone, the title (bold while the current version is unseen,
 * at most 55% of the text), one sentence, the attention dot while unseen, the time (wide only),
 * and ⋯. One line at every width, [channelPaneRowHeight] tall, on paper with one seam under it. The whole row opens the
 * announcement; ⋯ is a button of its own (Copy link; Announcement settings for who may change
 * it). It can't be hidden.
 */
@Composable
internal fun ChannelAnnouncementStrip(
    announcement: RaftChannelAnnouncement,
    authorName: String,
    onOpen: () -> Unit,
    onCopyLink: () -> Unit,
    /** Opens the channel details; null for people who may not change the announcement. */
    onOpenSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onOpenMenu: (() -> Unit)? = null,
) {
    val stripHeight = channelPaneRowHeight
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val unread = !announcement.seen
    val line = channelAnnouncementStripLine(announcement, authorName)
    val linkName = stringResource(Res.string.channel_announcement_strip_link_name, announcement.title)
    val seam = colors.lineSeam
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(stripHeight)
            .background(colors.layerCanvas)
            .drawBehind {
                val y = size.height - 0.5.dp.toPx()
                drawLine(seam, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
            }
            .testTag(ChannelAnnouncementTestTags.Strip),
    ) {
        val wide = maxWidth >= ChannelAnnouncementStripWideFrom
        // The row opens it; ⋯ is a button of its own beside it, never inside the row's target.
        Row(
            Modifier.fillMaxWidth().height(stripHeight).raftSafeAreaHorizontalPadding().padding(end = if (wide) 12.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        Row(
            Modifier
                .weight(1f)
                .height(stripHeight)
                // Hover lays `fill-subtle` over the row, as the web strip's `hover:bg-fill-subtle`.
                .raftClickable(onClick = onOpen, onClickLabel = linkName, tier = RaftHoverTier.Subtle)
                .padding(start = if (wide) 20.dp else 16.dp, end = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftLucideIcon(RaftLucideIconName.Megaphone, Modifier.size(16.dp), color = raftArgbHex(colors.foregroundMuted))
            BoxWithConstraints(Modifier.weight(1f)) {
                val titleMax = maxWidth * 0.55f
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RaftText(
                        announcement.title,
                        Modifier.widthIn(max = titleMax).alignByBaseline().testTag(ChannelAnnouncementTestTags.StripLink),
                        style = typography.callout.copy(fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal),
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RaftText(
                        line,
                        Modifier.weight(1f, fill = false).alignByBaseline().testTag(ChannelAnnouncementTestTags.StripLine),
                        style = typography.footnote,
                        color = colors.foregroundMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (unread) {
                RaftStatusDot(
                    Modifier.testTag(ChannelAnnouncementTestTags.StripDot),
                    variant = RaftStatusVariant.Accent,
                    contentDescription = stringResource(Res.string.channel_announcement_strip_new_dot),
                )
            }
            if (wide) {
                RaftText(
                    raftRelativeTimestampLabel(announcement.updatedAt),
                    Modifier.testTag(ChannelAnnouncementTestTags.StripTime),
                    style = typography.monoMeta,
                    color = colors.foregroundHint,
                    maxLines = 1,
                )
            }
        }
            ChannelAnnouncementStripMenu(onCopyLink = onCopyLink, onOpenSettings = onOpenSettings, onOpenMenu = onOpenMenu)
        }
    }
}

@Composable
private fun ChannelAnnouncementStripMenu(
    onCopyLink: () -> Unit,
    onOpenSettings: (() -> Unit)?,
    onOpenMenu: (() -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    var open by remember { mutableStateOf(false) }
    Box {
        RaftIconButton(
            onClick = {
                if (!open) onOpenMenu?.invoke()
                open = true
            },
            tooltip = stringResource(Res.string.channel_announcement_strip_options),
            modifier = Modifier.testTag(ChannelAnnouncementTestTags.StripOptions),
            variant = RaftButtonVariant.Ghost,
        ) {
            RaftLucideIcon(RaftLucideIconName.EllipsisVertical, Modifier.size(16.dp), color = raftArgbHex(colors.foregroundMuted))
        }
        RaftDropdownMenu(expanded = open, onDismissRequest = { open = false }, alignEnd = true) {
            RaftMenuItem(
                text = stringResource(Res.string.channel_announcement_strip_copy_link),
                onClick = {
                    open = false
                    onCopyLink()
                },
                modifier = Modifier.testTag(ChannelAnnouncementTestTags.StripCopyLink),
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.Link) },
            )
            if (onOpenSettings != null) {
                RaftMenuSeparator()
                RaftMenuItem(
                    text = stringResource(Res.string.channel_announcement_strip_settings),
                    onClick = {
                        open = false
                        onOpenSettings()
                    },
                    modifier = Modifier.testTag(ChannelAnnouncementTestTags.StripSettings),
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Settings) },
                )
            }
        }
    }
}

/** The change line in the reader's language (web `channelAnnouncementNoticeLine`). */
@Composable
internal fun channelAnnouncementNoticeLine(
    notice: ChannelAnnouncementNotice,
    isDm: Boolean = false,
): String {
    val name = channelAnnouncementAuthorName(notice.actor.name)
    val title = notice.title
    return if (title == null) {
        when (notice.change) {
            ChannelAnnouncementChangeKind.Set ->
                stringResource(
                    if (isDm) Res.string.channel_announcement_event_set_untitled_dm else Res.string.channel_announcement_event_set_untitled,
                    name,
                )
            ChannelAnnouncementChangeKind.Replaced ->
                stringResource(
                    if (isDm) Res.string.channel_announcement_event_replaced_untitled_dm else Res.string.channel_announcement_event_replaced_untitled,
                    name,
                )
            ChannelAnnouncementChangeKind.Removed ->
                stringResource(
                    if (isDm) Res.string.channel_announcement_event_removed_untitled_dm else Res.string.channel_announcement_event_removed_untitled,
                    name,
                )
        }
    } else {
        when (notice.change) {
            ChannelAnnouncementChangeKind.Set -> stringResource(Res.string.channel_announcement_event_set, name, title)
            ChannelAnnouncementChangeKind.Replaced -> stringResource(Res.string.channel_announcement_event_replaced, name, title)
            ChannelAnnouncementChangeKind.Removed -> stringResource(Res.string.channel_announcement_event_removed, name, title)
        }
    }
}

/** Replace confirmation body copy, worded for a DM or a channel (web `ChannelAnnouncementField`). */
@Composable
internal fun channelAnnouncementReplaceBody(
    nextTitle: String,
    currentTitle: String,
    channelName: String,
    isDm: Boolean = false,
): String =
    if (isDm) {
        stringResource(Res.string.channel_announcement_replace_dm_body, nextTitle, currentTitle)
    } else {
        stringResource(Res.string.channel_announcement_replace_body, nextTitle, currentTitle, channelName)
    }

/** Remove confirmation body copy, worded for a DM or a channel (web `ChannelAnnouncementField`). */
@Composable
internal fun channelAnnouncementRemoveBody(
    currentTitle: String,
    channelName: String,
    isDm: Boolean = false,
): String =
    if (isDm) {
        stringResource(Res.string.channel_announcement_remove_dm_body, currentTitle)
    } else {
        stringResource(Res.string.channel_announcement_remove_body, currentTitle, channelName)
    }

// ---- Channel details › Pinned content ------------------------------------------------------------

/** One of the channel's Artifacts, as the picker lists it. */
internal data class ChannelAnnouncementChoice(
    val artifactId: String,
    val title: String,
    val meta: String,
    val kind: ArtifactKind = ArtifactKind.Markdown,
)

/**
 * One of the channel's Artifacts as the pin picker lists it (web `AnnouncementPicker`, slock
 * #17371): its kind's icon, its title, and when it changed. No version: a pin shows the latest,
 * which says nothing about its version (raft-design `artifact-in-lists.md`).
 */
@Composable
internal fun channelAnnouncementChoice(artifact: ConversationArtifact): ChannelAnnouncementChoice =
    ChannelAnnouncementChoice(
        artifactId = artifact.summary.id,
        title = artifact.summary.title,
        meta = raftRelativeTimestampLabel(artifact.updatedAt),
        kind = artifact.summary.kind,
    )

/** What the picker shows. */
internal sealed interface ChannelAnnouncementPickerView {
    data object Loading : ChannelAnnouncementPickerView

    data object Failed : ChannelAnnouncementPickerView

    data class Ready(val choices: List<ChannelAnnouncementChoice>, val hasMore: Boolean, val loadingMore: Boolean) : ChannelAnnouncementPickerView
}

internal sealed interface ChannelAnnouncementMetaPart {
    data class Literal(val text: String) : ChannelAnnouncementMetaPart

    data object Name : ChannelAnnouncementMetaPart

    data object Time : ChannelAnnouncementMetaPart
}

private const val ChannelAnnouncementMetaNameToken = "\u0001"
private const val ChannelAnnouncementMetaTimeToken = "\u0002"

/**
 * Splits the localized `"Updated by {name} · {time}"` template into literal runs and the name /
 * time slots so ONLY the updater name truncates on a narrow row while the relative time stays
 * whole across every locale's word order (botiverse/slock #15693).
 */
internal fun splitChannelAnnouncementMetaTemplate(
    template: String,
    nameToken: String = ChannelAnnouncementMetaNameToken,
    timeToken: String = ChannelAnnouncementMetaTimeToken,
): List<ChannelAnnouncementMetaPart> {
    val parts = mutableListOf<ChannelAnnouncementMetaPart>()
    var cursor = 0
    while (cursor < template.length) {
        val nextName = template.indexOf(nameToken, cursor)
        val nextTime = template.indexOf(timeToken, cursor)
        val (matchIndex, tokenLength, part) =
            when {
                nextName >= 0 && (nextTime < 0 || nextName < nextTime) ->
                    Triple(nextName, nameToken.length, ChannelAnnouncementMetaPart.Name)
                nextTime >= 0 ->
                    Triple(nextTime, timeToken.length, ChannelAnnouncementMetaPart.Time)
                else -> {
                    parts += ChannelAnnouncementMetaPart.Literal(template.substring(cursor))
                    break
                }
            }
        if (matchIndex > cursor) {
            parts += ChannelAnnouncementMetaPart.Literal(template.substring(cursor, matchIndex))
        }
        parts += part
        cursor = matchIndex + tokenLength
    }
    return parts
}

@Composable
private fun ChannelAnnouncementDetailsMetaSubtitle(
    authorName: String,
    timeLabel: String,
) {
    val template =
        stringResource(
            Res.string.channel_announcement_details_meta,
            ChannelAnnouncementMetaNameToken,
            ChannelAnnouncementMetaTimeToken,
        )
    val parts = remember(template) { splitChannelAnnouncementMetaTemplate(template) }
    val activeParts =
        remember(parts, timeLabel) {
            if (timeLabel.isNotBlank()) {
                parts
            } else {
                parts.filterNot { part ->
                    part == ChannelAnnouncementMetaPart.Time ||
                        (part is ChannelAnnouncementMetaPart.Literal && part.text.contains('·'))
                }
            }
        }
    val style = RaftTheme.typography.monoMeta
    val color = LocalRaftListRowInks.current?.ink2 ?: RaftTheme.colors.foregroundMuted
    // Measure Time first so the relative timestamp always stays whole, then reserve literals,
    // and let Name take the remaining width with ellipsis (botiverse/slock #15693).
    Layout(
        modifier = Modifier.fillMaxWidth().testTag(ChannelAnnouncementTestTags.DetailsMeta),
        content = {
            activeParts.forEach { part ->
                when (part) {
                    is ChannelAnnouncementMetaPart.Literal ->
                        RaftText(
                            text = part.text,
                            style = style,
                            color = color,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    ChannelAnnouncementMetaPart.Name ->
                        RaftText(
                            text = authorName,
                            modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsMetaName),
                            style = style,
                            color = color,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    ChannelAnnouncementMetaPart.Time ->
                        RaftText(
                            text = timeLabel,
                            modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsMetaTime),
                            style = style,
                            color = color,
                            maxLines = 1,
                            softWrap = false,
                        )
                }
            }
        },
    ) { measurables, constraints ->
        val maxWidth = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = arrayOfNulls<androidx.compose.ui.layout.Placeable>(measurables.size)
        var remaining = maxWidth
        // 1. Measure Time first at full width so it is never clipped.
        activeParts.forEachIndexed { index, part ->
            if (part == ChannelAnnouncementMetaPart.Time) {
                val p = measurables[index].measure(loose)
                placeables[index] = p
                remaining = (remaining - p.width).coerceAtLeast(0)
            }
        }
        // 2. Measure separator ("·") literals next so they stay intact beside Time.
        activeParts.forEachIndexed { index, part ->
            if (part is ChannelAnnouncementMetaPart.Literal && part.text.contains('·')) {
                val p = measurables[index].measure(loose.copy(maxWidth = remaining))
                placeables[index] = p
                remaining = (remaining - p.width).coerceAtLeast(0)
            }
        }
        // 3. Measure remaining literals, keeping at least a small reserve for Name on ultra-narrow rows.
        val hasName = activeParts.any { it == ChannelAnnouncementMetaPart.Name }
        val minNameReserve = if (hasName) 32.dp.roundToPx() else 0
        activeParts.forEachIndexed { index, part ->
            if (placeables[index] == null && part is ChannelAnnouncementMetaPart.Literal) {
                val cap = if (remaining > minNameReserve) remaining - minNameReserve else remaining
                val p = measurables[index].measure(loose.copy(maxWidth = cap.coerceAtLeast(0)))
                placeables[index] = p
                remaining = (remaining - p.width).coerceAtLeast(0)
            }
        }
        // 4. Measure Name in whatever width remains (truncates with ellipsis).
        activeParts.forEachIndexed { index, part ->
            if (placeables[index] == null && part == ChannelAnnouncementMetaPart.Name) {
                val p = measurables[index].measure(loose.copy(maxWidth = remaining))
                placeables[index] = p
                remaining = (remaining - p.width).coerceAtLeast(0)
            }
        }
        val measured = placeables.map { requireNotNull(it) }
        val totalWidth = measured.sumOf { it.width }.coerceIn(constraints.minWidth, maxWidth)
        val totalHeight = (measured.maxOfOrNull { it.height } ?: 0).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(totalWidth, totalHeight) {
            var x = 0
            measured.forEach { placeable ->
                placeable.placeRelative(x, (totalHeight - placeable.height) / 2)
                x += placeable.width
            }
        }
    }
}

/**
 * Channel details › Pinned content, after the members (web `ChannelAnnouncementField` +
 * `PinnedArtifactRow`, botiverse/slock #15659 #15693):
 * a section heading with the pin icon above one box:
 * - pinned: one clickable row with the Artifact kind's 16dp icon, title on one line,
 *   "Updated by {name} · {time}" (only the name truncates), and chevron (for editors, ⋯ with
 *   Replace pin and Unpin sits before the chevron);
 * - nothing pinned: for editors, one row with muted "Nothing pinned" and "Pin an Artifact";
 *   nothing at all for anyone else, nor before the first read.
 */
@Composable
internal fun ChannelAnnouncementDetailsRow(
    slice: ChannelAnnouncementSlice,
    canEdit: Boolean,
    onOpen: () -> Unit,
    onSet: () -> Unit,
    onReplace: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    artifactKind: ArtifactKind = ArtifactKind.Markdown,
) {
    if (!slice.read) return
    val announcement = slice.announcement
    if (announcement == null && !canEdit) return
    Column(
        modifier = modifier.fillMaxWidth().testTag(ChannelAnnouncementTestTags.Details),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RaftSectionEyebrow(
            text = stringResource(Res.string.channel_announcement_label),
            icon = { RaftComputersIcon(RaftLucideIconName.Pin, size = 16.dp) },
        )
        RaftListRowGroup(Modifier.fillMaxWidth()) {
            if (announcement != null) {
                val authorName = channelAnnouncementAuthorName(announcement.updatedBy.name)
                val timeLabel = raftShortRelativeTimestampLabel(announcement.updatedAt)
                if (canEdit) {
                    ChannelAnnouncementDetailsItemWithActions(
                        title = announcement.title,
                        authorName = authorName,
                        timeLabel = timeLabel,
                        artifactKind = artifactKind,
                        onOpen = onOpen,
                        onReplace = onReplace,
                        onRemove = onRemove,
                    )
                } else {
                    RaftListRow(
                        title = announcement.title,
                        modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsItem),
                        onClick = onOpen,
                        variant = RaftListRowVariant.Plain,
                        subtitleContent = {
                            ChannelAnnouncementDetailsMetaSubtitle(authorName = authorName, timeLabel = timeLabel)
                        },
                        leading = { RaftSlotIcon(artifactKind.lucideIcon(), size = 16.dp) },
                        trailing = { RaftListRowChevron() },
                    )
                }
            } else if (slice.unavailable != null) {
                // Web PinnedUnavailableRow (slock #16305): joint channel where a sharing server has
                // pinning off — show why instead of offering Pin an Artifact.
                RaftListRow(
                    title = stringResource(Res.string.channel_announcement_details_empty_title),
                    modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsUnavailable),
                    variant = RaftListRowVariant.Plain,
                    tone = RaftRowTone.Muted,
                    titleMaxLines = Int.MAX_VALUE,
                    description = stringResource(Res.string.channel_announcement_details_unavailable_joint),
                    wrapDescription = true,
                )
            } else {
                RaftListRow(
                    title = stringResource(Res.string.channel_announcement_details_empty_title),
                    modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsEmpty),
                    variant = RaftListRowVariant.Plain,
                    tone = RaftRowTone.Muted,
                    titleMaxLines = Int.MAX_VALUE,
                    trailing = {
                        RaftButton(
                            text = stringResource(Res.string.channel_announcement_details_set),
                            onClick = onSet,
                            modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsSet),
                            variant = RaftButtonVariant.Default,
                            size = RaftButtonSize.Md,
                        )
                    },
                )
            }
        }
    }
}

/**
 * The pinned Artifact row for who may change it (web `PinnedArtifactRow` with `actions`, slock
 * #15659): the whole row opens the Artifact; ⋯ (Replace pin, Unpin) sits right before the chevron
 * as a sibling button layered above the row, never inside the row's click target. The row reserves
 * space for ⋯ before the chevron so text never runs under it, and keeps its hover fill while the
 * menu is open.
 */
@Composable
private fun ChannelAnnouncementDetailsItemWithActions(
    title: String,
    authorName: String,
    timeLabel: String,
    artifactKind: ArtifactKind,
    onOpen: () -> Unit,
    onReplace: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = RaftTheme.colors
    val actionsRoom = ChannelAnnouncementActionsRoom
    var open by remember { mutableStateOf(false) }
    val actionsLabel = stringResource(Res.string.channel_announcement_details_actions)
    Box(Modifier.fillMaxWidth()) {
        RaftListRow(
            title = title,
            modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsItem),
            onClick = onOpen,
            variant = RaftListRowVariant.Plain,
            subtitleContent = {
                ChannelAnnouncementDetailsMetaSubtitle(authorName = authorName, timeLabel = timeLabel)
            },
            leading = { RaftSlotIcon(artifactKind.lucideIcon(), size = 16.dp) },
            // Reserve room for ⋯ before the chevron so title and subtitle end before it.
            trailing = {
                Spacer(Modifier.width(actionsRoom))
                RaftListRowChevron()
            },
            menuOpen = open,
        )
        Box(Modifier.align(Alignment.CenterEnd).padding(end = ChannelAnnouncementActionsEndOffset)) {
            RaftIconButton(
                onClick = { open = true },
                tooltip = actionsLabel,
                modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsActions),
                variant = RaftButtonVariant.Ghost,
                // Web `size="icon-sm"`: the row action, 28dp on every platform (raft-ui 0.103).
                size = RaftIconButtonSize.Sm,
            ) {
                RaftLucideIcon(RaftLucideIconName.Ellipsis, Modifier.size(16.dp), color = raftArgbHex(colors.foregroundMuted))
            }
            RaftDropdownMenu(expanded = open, onDismissRequest = { open = false }, alignEnd = true) {
                RaftMenuItem(
                    text = stringResource(Res.string.channel_announcement_details_replace),
                    onClick = {
                        open = false
                        onReplace()
                    },
                    modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsReplace),
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Replace) },
                )
                RaftMenuItem(
                    text = stringResource(Res.string.channel_announcement_details_remove),
                    onClick = {
                        open = false
                        onRemove()
                    },
                    modifier = Modifier.testTag(ChannelAnnouncementTestTags.DetailsRemove),
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.PinOff) },
                )
            }
        }
    }
}

/** Width of the ⋯ row action ([RaftIconButtonSize.Sm], 28dp) reserved inside `trailing` before the chevron. */
private val ChannelAnnouncementActionsRoom = 28.dp

/** End offset of ⋯: row end padding (16dp) + chevron (20dp) + trailing gap (6dp). */
private val ChannelAnnouncementActionsEndOffset = 42.dp

/** A refused or failed change, in the dialog: the server's sentence (else the generic one) and the trace id. */
@Composable
private fun ChannelAnnouncementErrorNote(error: ScreenError) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RaftBanner(
            description = error.serverMessage ?: stringResource(Res.string.error_generic),
            status = RaftBannerStatus.Warning,
        )
        RaftTraceIdNote(error.traceId)
    }
}

/**
 * Pin / Replace pin: one of the conversation's own Artifacts (a Dialog md with a ChoiceList), the
 * currently pinned Artifact left out. Pin confirms here; Replace pin goes on to its confirmation.
 */
@Composable
internal fun ChannelAnnouncementPickerDialog(
    replacing: Boolean,
    channelName: String,
    view: ChannelAnnouncementPickerView,
    running: Boolean,
    error: ScreenError?,
    onRetry: () -> Unit,
    onShowMore: () -> Unit,
    onConfirm: (ChannelAnnouncementChoice) -> Unit,
    onDismiss: () -> Unit,
    isDm: Boolean = false,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    var chosen by remember { mutableStateOf<String?>(null) }
    val choices = (view as? ChannelAnnouncementPickerView.Ready)?.choices.orEmpty()
    val chosenChoice = choices.firstOrNull { it.artifactId == chosen }
    val groupLabel =
        if (isDm) {
            stringResource(Res.string.channel_announcement_picker_dm_group)
        } else {
            stringResource(Res.string.channel_announcement_picker_group, channelName)
        }
    val listLabel =
        if (isDm) {
            stringResource(Res.string.channel_announcement_picker_dm_label, channelName)
        } else {
            stringResource(Res.string.channel_announcement_picker_label, channelName)
        }
    RaftDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title =
            stringResource(
                if (replacing) Res.string.channel_announcement_picker_replace_title else Res.string.channel_announcement_picker_set_title
            ),
        size = RaftDialogSize.Md,
        footer = {
            RaftButton(text = stringResource(Res.string.common_cancel), onClick = onDismiss, variant = RaftButtonVariant.Ghost, enabled = !running)
            RaftButton(
                text =
                    stringResource(
                        if (replacing) Res.string.channel_announcement_picker_next else Res.string.channel_announcement_details_set
                    ),
                onClick = { chosenChoice?.let(onConfirm) },
                modifier = Modifier.testTag(ChannelAnnouncementTestTags.PickerConfirm),
                variant = RaftButtonVariant.Primary,
                enabled = chosenChoice != null,
                loading = running,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftText(
                text =
                    if (isDm) {
                        stringResource(Res.string.channel_announcement_picker_dm_lead, channelName)
                    } else {
                        stringResource(Res.string.channel_announcement_picker_lead, channelName)
                    },
                style = typography.subhead,
                color = colors.foregroundMuted,
            )
            when (view) {
                ChannelAnnouncementPickerView.Loading ->
                    RaftText(stringResource(Res.string.channel_announcement_picker_loading), style = typography.callout, color = colors.foregroundHint)
                ChannelAnnouncementPickerView.Failed ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        RaftText(
                            text =
                                stringResource(
                                    if (isDm) Res.string.channel_announcement_picker_dm_failed else Res.string.channel_announcement_picker_failed
                                ),
                            style = typography.callout,
                            color = colors.foregroundMuted,
                        )
                        RaftButton(text = stringResource(Res.string.channel_announcement_picker_retry), onClick = onRetry, variant = RaftButtonVariant.Default)
                    }
                is ChannelAnnouncementPickerView.Ready -> {
                    RaftChoiceList(
                        items =
                            view.choices.map { choice ->
                                RaftChoiceListItem(
                                    value = choice.artifactId,
                                    label = choice.title,
                                    descriptions = listOf(androidx.compose.ui.text.AnnotatedString(choice.meta)),
                                    searchText = choice.title,
                                    group = "here",
                                    media = {
                                        RaftSlotIcon(
                                            choice.kind.lucideIcon(),
                                            size = 16.dp,
                                            color = if (running) colors.foregroundDisabled else colors.foregroundMuted,
                                        )
                                    },
                                )
                            },
                        value = chosen,
                        onValueChange = { chosen = it },
                        searchPlaceholder = stringResource(Res.string.channel_announcement_picker_search),
                        clearSearchLabel = stringResource(Res.string.channel_announcement_picker_clear_search),
                        noMatchLabel = stringResource(Res.string.channel_announcement_picker_no_match),
                        emptyLabel =
                            if (isDm) {
                                stringResource(Res.string.channel_announcement_picker_dm_empty)
                            } else {
                                stringResource(Res.string.channel_announcement_picker_empty, channelName)
                            },
                        modifier = Modifier.semantics { contentDescription = listLabel },
                        enabled = !running,
                        groups = listOf(RaftChoiceListGroup("here", groupLabel)),
                    )
                    if (view.hasMore) {
                        RaftButton(
                            text = stringResource(Res.string.thread_files_artifacts_show_more),
                            onClick = onShowMore,
                            variant = RaftButtonVariant.Ghost,
                            loading = view.loadingMore,
                        )
                    }
                }
            }
            error?.let { ChannelAnnouncementErrorNote(it) }
        }
    }
}

/**
 * Replace and Remove confirm in a Dialog sm, Cancel first, then the confirm at `primary` (not
 * `danger`: nothing is deleted, the Artifact stays in the channel and can be set again).
 */
@Composable
internal fun ChannelAnnouncementConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    confirmTag: String,
    running: Boolean,
    error: ScreenError?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    RaftDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = title,
        size = RaftDialogSize.Sm,
        footer = {
            RaftButton(text = stringResource(Res.string.common_cancel), onClick = onDismiss, variant = RaftButtonVariant.Ghost, enabled = !running)
            RaftButton(
                text = confirmLabel,
                onClick = onConfirm,
                modifier = Modifier.testTag(confirmTag),
                variant = RaftButtonVariant.Primary,
                loading = running,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftText(body, style = RaftTheme.typography.callout, color = RaftTheme.colors.foreground)
            error?.let { ChannelAnnouncementErrorNote(it) }
        }
    }
}
