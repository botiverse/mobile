package build.raft.app

import androidx.compose.foundation.background
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.isAgentLoungeSlug
import build.raft.app.data.ArtifactSettled
import build.raft.app.data.ArtifactsHomeActor
import build.raft.app.data.ArtifactsHomeDateGroupLabel
import build.raft.app.data.ArtifactsHomeNews
import build.raft.app.data.ArtifactsHomeRow
import build.raft.app.data.ArtifactsHomeScope
import build.raft.app.data.ArtifactsHomeStatusFilter
import build.raft.app.data.ArtifactsHomeView
import build.raft.app.data.artifactDateTimestamp
import build.raft.app.data.canToggleFollow
import build.raft.app.data.isOpenableArtifactActor
import build.raft.app.markdown.lucideIcon
import build.raft.app.model.civilDateFromEpochDay
import build.raft.app.model.floorMod
import build.raft.app.resources.*
import build.raft.app.thread.ArtifactMetaLine
import build.raft.app.thread.ArtifactMetaPlace
import build.raft.app.thread.ArtifactTypeMark
import build.raft.app.thread.artifactCardTitleStyle
import build.raft.app.thread.ArtifactSettledTag
import build.raft.app.thread.artifactCardLongPressPointer
import build.raft.app.thread.artifactCardOpensContextMenuForPointer
import build.raft.app.thread.artifactCardPointerMenuAnchorPx
import build.raft.app.thread.icon
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowText
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftSkeletonVariant
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftTextLinkVariant
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.ProvideRaftCoverStateOverlay
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.rememberRaftStateOverlay
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.components.rememberRaftInteractionSource

/*
 * Compact grid tiles, thumbnail list rows, group headings, settled strip, badges, skeleton, and
 * context menu for the Artifacts home page (web `ArtifactTile.tsx`, `ArtifactDashboardRows.tsx`,
 * `ArtifactCardBadges.tsx`, `ArtifactHomeGroupHeads.tsx`, `ArtifactDashboardSkeleton.tsx`,
 * `ArtifactHomeMenu.tsx`; botiverse/slock #15654, #16137, #16182, #16290).
 */

/** Shared grayscale filter for cover/thumbnail images of dimmed settled cards. */
internal val ArtifactsHomeGrayscaleFilter: ColorFilter =
    ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

/** web `ArtifactListRow` thumbnail width (`w-[76px]`, 16:10 aspect ratio). */
internal val ArtifactsHomeThumbnailWidth: Dp = 76.dp

/**
 * Collapsible "For you" section heading (web `ArtifactForYouHead`, slock #16290):
 * regular section heading (`footnote` bold `foregroundHint`) with an accent count `RaftBadge` and
 * chevron, aligned on the page's column margin — no bordered container box, no helper tagline.
 */
@Composable
internal fun ArtifactForYouHead(
    count: Int,
    open: Boolean,
    onToggle: () -> Unit,
    horizontalPadding: Dp,
) {
    val shownCount = if (count > 99) "99+" else "$count"
    val forYouLabel = stringResource(Res.string.artifacts_dashboard_group_for_you)
    val toggleLabel = stringResource(if (open) Res.string.thread_side_card_collapse else Res.string.thread_side_card_expand, forYouLabel)
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .raftSafeAreaHorizontalPadding()
                .padding(start = horizontalPadding, end = horizontalPadding, top = 12.dp, bottom = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier
                    .heightIn(min = 24.dp)
                    .clip(RoundedCornerShape(RaftRadius.Sticker))
                    .raftClickable(onClick = onToggle, role = Role.Button)
                    .testTag(ArtifactsHomeTags.ForYouHead)
                    .semantics {
                        heading()
                        stateDescription = toggleLabel
                    },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftText(
                forYouLabel,
                style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold),
                color = RaftTheme.colors.foregroundHint,
                maxLines = 1,
            )
            RaftBadge(
                text = shownCount,
                variant = RaftBadgeVariant.Accent,
                modifier = Modifier.testTag(ArtifactsHomeTags.ForYouCount),
            )
            RaftLucideIcon(
                if (open) RaftLucideIconName.ChevronDown else RaftLucideIconName.ChevronRight,
                modifier = Modifier.size(14.dp),
                color = raftArgbHex(RaftTheme.colors.foregroundHint),
            )
        }
    }
}

/** Date group heading ("Today", "Yesterday", "This week", "Last week", "Earlier", or weekday + date). */
@Composable
internal fun ArtifactDateGroupHead(
    label: ArtifactsHomeDateGroupLabel,
    horizontalPadding: Dp,
) {
    RaftText(
        text = artifactsHomeDateGroupLabelText(label),
        modifier =
            Modifier
                .fillMaxWidth()
                .raftSafeAreaHorizontalPadding()
                .padding(start = horizontalPadding, end = horizontalPadding, top = 12.dp, bottom = 0.dp)
                .testTag(ArtifactsHomeTags.DateGroupHeading)
                .semantics { heading() },
        style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold),
        color = RaftTheme.colors.foregroundHint,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun artifactsHomeDateGroupLabelText(label: ArtifactsHomeDateGroupLabel): String =
    when (label) {
        ArtifactsHomeDateGroupLabel.Today -> stringResource(Res.string.artifacts_dashboard_group_today)
        ArtifactsHomeDateGroupLabel.Yesterday -> stringResource(Res.string.artifacts_dashboard_group_yesterday)
        ArtifactsHomeDateGroupLabel.ThisWeek -> stringResource(Res.string.artifacts_dashboard_group_this_week)
        ArtifactsHomeDateGroupLabel.LastWeek -> stringResource(Res.string.artifacts_dashboard_group_last_week)
        ArtifactsHomeDateGroupLabel.Earlier -> stringResource(Res.string.artifacts_dashboard_group_earlier)
        is ArtifactsHomeDateGroupLabel.WeekdayDate -> {
            val date = civilDateFromEpochDay(label.epochDay)
            val weekday = stringResource(artifactsHomeShortWeekdayResource(label.epochDay))
            val monthDay = stringResource(Res.string.settings_compact_month_day, raftLocalizedShortMonth(date.month), date.day)
            stringResource(Res.string.artifacts_dashboard_group_weekday_date, weekday, monthDay)
        }
    }

private fun artifactsHomeShortWeekdayResource(epochDay: Long) =
    ArtifactsHomeShortWeekdays[floorMod(epochDay + 4L, 7L).toInt()]

private val ArtifactsHomeShortWeekdays =
    listOf(
        Res.string.agent_usage_weekday_short_sun,
        Res.string.agent_usage_weekday_short_mon,
        Res.string.agent_usage_weekday_short_tue,
        Res.string.agent_usage_weekday_short_wed,
        Res.string.agent_usage_weekday_short_thu,
        Res.string.agent_usage_weekday_short_fri,
        Res.string.agent_usage_weekday_short_sat,
    )

private const val SettledStripSentinel = "\u0000"

/**
 * Inline quiet settled strip (web `ArtifactSettledStrip`, slock #16137):
 * `{count} settled hidden · Show` (switches status to All) or
 * `{count} settled shown dimmed · Hide` (switches status back to Unsettled).
 * Omitted when settled is off, count is 0, or status is Settled.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArtifactSettledStrip(
    status: ArtifactsHomeStatusFilter,
    hiddenCount: Int,
    dimmedCount: Int,
    horizontalPadding: Dp,
    onStatusChange: (ArtifactsHomeStatusFilter) -> Unit,
) {
    val mode =
        when {
            status == ArtifactsHomeStatusFilter.Unsettled && hiddenCount > 0 -> "hidden"
            status == ArtifactsHomeStatusFilter.All && dimmedCount > 0 -> "dimmed"
            else -> return
        }
    val template =
        if (mode == "hidden") {
            stringResource(Res.string.artifacts_dashboard_settled_hidden_note, hiddenCount, SettledStripSentinel)
        } else {
            stringResource(Res.string.artifacts_dashboard_settled_dimmed_note, dimmedCount, SettledStripSentinel)
        }
    val actionLabel =
        stringResource(
            if (mode == "hidden") Res.string.artifacts_dashboard_settled_hidden_action else Res.string.artifacts_dashboard_settled_dimmed_action,
        )
    val nextStatus = if (mode == "hidden") ArtifactsHomeStatusFilter.All else ArtifactsHomeStatusFilter.Unsettled
    val parts = template.split(SettledStripSentinel, limit = 2)
    val before = parts.getOrElse(0) { template }
    val after = parts.getOrElse(1) { "" }
    val style = RaftTheme.typography.caption
    val colors = RaftTheme.colors
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .raftSafeAreaHorizontalPadding()
                .padding(start = horizontalPadding, end = horizontalPadding, top = 8.dp, bottom = 0.dp)
                .testTag(ArtifactsHomeTags.SettledStrip),
        verticalArrangement = Arrangement.Center,
    ) {
        if (before.isNotEmpty()) {
            RaftText(before, style = style, color = colors.foregroundHint)
        }
        RaftTextLink(
            text = actionLabel,
            onClick = { onStatusChange(nextStatus) },
            modifier = Modifier.testTag(ArtifactsHomeTags.SettledStripAction),
            variant = RaftTextLinkVariant.Strong,
            style = style.copy(color = colors.foregroundLink, fontWeight = FontWeight.Medium),
        )
        if (after.isNotEmpty()) {
            RaftText(after, style = style, color = colors.foregroundHint)
        }
    }
}

/**
 * Compact grid tile (web `ArtifactTile`, slock #16137, #16357, #16418, #16751, #17371):
 * - 16:10 cover with overlays: top-right Unfollowed (under Relevant to me) + Settled, bottom-left
 *   Mentions you / Updated pills, bottom-right combined comment badge (public is said once, by the
 *   meta line's place, raft-design `artifact-in-lists.md`). The top-right group is passed to [cover] as its `corner`: over a screenshot or
 *   placeholder it sits overlaid at top-right (`6.dp` inset); on a Markdown excerpt the first lines
 *   wrap around it at the exact same position.
 * - Below cover: the type and the 2-line title ([ArtifactsHomeTitleLine]), then the one meta line
 *   ([ArtifactMetaLine]): the author and where it lives; no time (the date group says it), no
 *   version (the home page lists the latest), no count (the cover's badge says it).
 * - Settled tiles under All and unfollowed tiles under Relevant to me are visually dimmed
 *   (grayscale image + `opacityDimmed`).
 * - The tile open in the wide split viewer shows the selected cell fill and strong hairline border.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArtifactsHomeTile(
    row: ArtifactsHomeRow,
    readerId: String?,
    serverName: String?,
    byOpened: Boolean,
    dimmed: Boolean,
    settledEnabled: Boolean,
    settling: Boolean,
    onOpen: () -> Unit,
    onCopyLink: (() -> Unit)?,
    onSetSettled: ((Boolean) -> Unit)?,
    onOpenInNewWindow: (() -> Unit)? = null,
    current: Boolean = false,
    unfollowed: Boolean = false,
    followingPending: Boolean = false,
    onSetFollowing: ((Boolean) -> Unit)? = null,
    onOpenAuthor: (() -> Unit)? = null,
    fillHeight: Boolean = false,
    modifier: Modifier = Modifier,
    cover: @Composable (ArtifactsHomeRow, Boolean, (@Composable () -> Unit)?) -> Unit,
) {
    val colors = RaftTheme.colors
    val label = artifactsHomeOpenLabel(row, readerId, serverName, byOpened)
    val shape = RoundedCornerShape(RaftRadius.Container)
    val innerShape = RoundedCornerShape((RaftRadius.Container - RaftStroke.Hairline).coerceAtLeast(0.dp))
    val borderColor = if (current) colors.lineStrong else colors.lineHairline
    var menuAnchor by remember { mutableStateOf<IntOffset?>(null) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    // One source for the tile's press: raftClickable draws it behind the title and meta rows, and
    // the cover (opaque: a screenshot, an excerpt on its own fill) draws the same overlay on top.
    val pressSource = rememberRaftInteractionSource()
    // An interactive MessageEmbed's tier (slock #18020): hover `overlay-subtle`, press `overlay-medium`.
    val coverOverlay = rememberRaftStateOverlay(pressSource, RaftHoverTier.Subtle)
    val hasTopRight = unfollowed || row.summary.settled != null
    val hasBottomLeft = row.news.mentioned || row.news.newerVersion
    val hasBottomRight = row.summary.commentCount > 0 || row.news.newComments > 0
    val corner: (@Composable () -> Unit)? =
        if (hasTopRight) {
            {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (unfollowed) ArtifactUnfollowedBadge(onCover = true)
                    row.summary.settled?.let { ArtifactCoverSettledBadge(it, readerId) }
                }
            }
        } else {
            null
        }

    Box(
        modifier
            .fillMaxWidth()
            .then(if (fillHeight) Modifier.fillMaxHeight() else Modifier)
            .onGloballyPositioned { boxSize = it.size }
            .artifactHomeContextMenuGestures(
                enabled = true,
                cardSize = { boxSize },
                onOpenMenu = { menuAnchor = it },
            ),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (fillHeight) Modifier.fillMaxHeight() else Modifier)
                .then(if (dimmed) Modifier.alpha(RaftTheme.sizes.opacityDimmed) else Modifier)
                .clip(shape)
                .background(if (current) colors.fillCellSelected else colors.layerCard, shape)
                .testTag(ArtifactsHomeTags.Tile)
                .raftClickable(onClick = onOpen, interactionSource = pressSource, tier = RaftHoverTier.Subtle)
                .semantics {
                    contentDescription = label
                    role = Role.Button
                    selected = current
                    onClick {
                        onOpen()
                        true
                    }
                }
                .border(RaftStroke.Hairline, borderColor, shape)
                // CSS `border`: the 1dp edge takes layout room and clips children to the inner radius.
                .padding(RaftStroke.Hairline)
                .clip(innerShape),
        ) {
            Box(Modifier.fillMaxWidth()) {
                ProvideRaftCoverStateOverlay(coverOverlay) { cover(row, dimmed, corner) }
                if (hasBottomLeft || hasBottomRight) {
                    Box(Modifier.matchParentSize()) {
                        if (hasBottomLeft) {
                            FlowRow(
                                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                ArtifactNewsPills(row.news)
                            }
                        }
                        if (hasBottomRight) {
                            Box(Modifier.align(Alignment.BottomEnd).padding(6.dp)) {
                                ArtifactCombinedCommentBadge(
                                    commentCount = row.summary.commentCount,
                                    newComments = row.news.newComments,
                                    onCover = true,
                                )
                            }
                        }
                    }
                }
            }
            // Matches web MessageEmbedHeader (px-3 pt-2 pb-1) + MessageEmbedFooter (mt-auto px-3 pt-0.5 pb-2):
            // 12dp horizontal, 8dp top/bottom, 6dp minimum gap, and bottom-pinned meta row when equalized.
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (fillHeight) Modifier.weight(1f) else Modifier)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                // web `ArtifactTitleLine`: the type, then the title (2 lines), as every Artifact card says it.
                ArtifactsHomeTitleLine(row, maxLines = 2, modifier = Modifier.testTag(ArtifactsHomeTags.TileTitle))
                Spacer(Modifier.height(6.dp))
                if (fillHeight) {
                    Spacer(Modifier.weight(1f))
                }
                // web `ArtifactMetaLine location time={false} comments={false} version={false}`: the author and
                // where it lives (the home page mixes places); no time (the date group says it), no version
                // (the home page lists the latest), no count (the cover's badge says it with what is new).
                val (authorName, authorBehalf) = artifactsHomeAuthorText(row.author, readerId)
                ArtifactMetaLine(
                    author = authorName,
                    authorBehalf = authorBehalf,
                    onOpenAuthor = onOpenAuthor?.takeIf { isOpenableArtifactActor(row.author) },
                    place = ArtifactMetaPlace(row.summary.home, row.fromAnotherServer, serverName),
                    modifier = Modifier.testTag(ArtifactsHomeTags.TileMeta),
                )
            }
        }
        if (menuAnchor != null) {
            ArtifactsHomeRowMenu(
                anchor = menuAnchor!!,
                summary = row.summary,
                following = row.summary.following,
                showFollow = row.summary.canToggleFollow() && onSetFollowing != null,
                followingPending = followingPending,
                settled = row.summary.settled != null,
                showSettle = settledEnabled && row.summary.settledShown && onSetSettled != null,
                settling = settling,
                onDismiss = { menuAnchor = null },
                onOpen = onOpen,
                onOpenInNewWindow = onOpenInNewWindow,
                onCopyLink = onCopyLink,
                onSetFollowing = onSetFollowing,
                onSetSettled = onSetSettled,
            )
        }
    }
}

/**
 * Thumbnail list row (web `ArtifactListRow`, slock #16137 + #16290 + #16357 + #16418):
 * - Built on [RaftListRow] (`variant = Entry`, `divider = false`, full-row hit target, 16dp edge,
 *   `selected = current` when open in the wide split viewer).
 * - 76dp 16:10 thumbnail (cover image, scaled excerpt, or kind glyph placeholder).
 * - The type ([ArtifactTypeMark]) and the one-line title, then the one meta line ([ArtifactMetaLine],
 *   web slock #17371): the author, where it lives and when (changed, or opened when sorted so); no
 *   version (the home page lists the latest).
 * - Badges: Unfollowed (under Relevant to me), Mentions you / Updated, combined comment badge,
 *   Settled — trailing on wide containers, wrapped under the meta line on narrower containers.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ArtifactsHomeListRow(
    row: ArtifactsHomeRow,
    readerId: String?,
    serverName: String?,
    byOpened: Boolean,
    wide: Boolean,
    dimmed: Boolean,
    settledEnabled: Boolean,
    settling: Boolean,
    onOpen: () -> Unit,
    onCopyLink: (() -> Unit)?,
    onSetSettled: ((Boolean) -> Unit)?,
    onOpenInNewWindow: (() -> Unit)? = null,
    current: Boolean = false,
    unfollowed: Boolean = false,
    followingPending: Boolean = false,
    onSetFollowing: ((Boolean) -> Unit)? = null,
    onOpenAuthor: (() -> Unit)? = null,
    thumbnail: @Composable (ArtifactsHomeRow, Boolean) -> Unit,
) {
    val colors = RaftTheme.colors
    val label = artifactsHomeOpenLabel(row, readerId, serverName, byOpened)
    val time = raftRelativeTimestampLabel(artifactDateTimestamp(row, byOpened))
    val hasBadges =
        unfollowed ||
            row.news.mentioned ||
            row.news.newerVersion ||
            row.summary.commentCount > 0 ||
            row.news.newComments > 0 ||
            row.summary.settled != null
    var menuAnchor by remember { mutableStateOf<IntOffset?>(null) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    val badgesContent: @Composable () -> Unit = {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.testTag(ArtifactsHomeTags.ListBadges),
        ) {
            if (unfollowed) ArtifactUnfollowedBadge(onCover = false)
            ArtifactNewsPills(row.news)
            ArtifactCombinedCommentBadge(
                commentCount = row.summary.commentCount,
                newComments = row.news.newComments,
                onCover = false,
            )
            row.summary.settled?.let { ArtifactSettledTag(it, readerId) }
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { boxSize = it.size }
            .artifactHomeContextMenuGestures(
                enabled = true,
                cardSize = { boxSize },
                onOpenMenu = { menuAnchor = it },
            ),
    ) {
        RaftListRow(
            title = artifactsHomeShownTitle(row.summary.title),
            modifier =
                Modifier
                    .then(if (dimmed) Modifier.alpha(RaftTheme.sizes.opacityDimmed) else Modifier)
                    .testTag(ArtifactsHomeTags.Row)
                    .semantics { contentDescription = label },
            onClick = onOpen,
            variant = RaftListRowVariant.Entry,
            divider = false,
            selected = current,
            menuOpen = menuAnchor != null,
            text = RaftListRowText.Member,
            leading = { thumbnail(row, dimmed) },
            // web `ArtifactTitleLine`: the type before the one-line title.
            titleLeading = {
                val lineHeight = with(LocalDensity.current) { RaftTheme.typography.subhead.lineHeight.toDp() }
                ArtifactTypeMark(row.summary.kind.badge, lineHeight)
            },
            subtitleContent = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // web `ArtifactMetaLine location time comments={false} version={false}`: the author, where it
                    // lives (the home page mixes places) and when (changed, or opened when sorted so); no
                    // version (the home page lists the latest); the count is the badge with what is new.
                    val (authorName, authorBehalf) = artifactsHomeAuthorText(row.author, readerId)
                    ArtifactMetaLine(
                        author = authorName,
                        authorBehalf = authorBehalf,
                        onOpenAuthor = onOpenAuthor?.takeIf { isOpenableArtifactActor(row.author) },
                        place = ArtifactMetaPlace(row.summary.home, row.fromAnotherServer, serverName),
                        time = time.takeIf { it.isNotBlank() },
                        modifier = Modifier.testTag(ArtifactsHomeTags.ListMeta),
                    )
                    if (!wide && hasBadges) badgesContent()
                }
            },
            trailing = if (wide && hasBadges) { { badgesContent() } } else null,
        )
        if (menuAnchor != null) {
            ArtifactsHomeRowMenu(
                anchor = menuAnchor!!,
                summary = row.summary,
                following = row.summary.following,
                showFollow = row.summary.canToggleFollow() && onSetFollowing != null,
                followingPending = followingPending,
                settled = row.summary.settled != null,
                showSettle = settledEnabled && row.summary.settledShown && onSetSettled != null,
                settling = settling,
                onDismiss = { menuAnchor = null },
                onOpen = onOpen,
                onOpenInNewWindow = onOpenInNewWindow,
                onCopyLink = onCopyLink,
                onSetFollowing = onSetFollowing,
                onSetSettled = onSetSettled,
            )
        }
    }
}

/** web `artifactAuthorText` as one run of words: "You", "Ottie for you", "Kirby". */
@Composable
internal fun artifactsHomeAuthorWords(actor: ArtifactsHomeActor, readerId: String?): String {
    val (name, behalf) = artifactsHomeAuthorText(actor, readerId)
    return if (behalf != null) "$name $behalf" else name
}

/**
 * A home tile's title line (web `ArtifactTitleLine` with `ARTIFACT_TITLE_CLASS`, slock #17371): the
 * type ([ArtifactTypeMark]: "MD", "HTML", or the Artifact icon) on the title's first line, 8dp
 * before the title in the card's title type, up to [maxLines] lines.
 */
@Composable
internal fun ArtifactsHomeTitleLine(row: ArtifactsHomeRow, maxLines: Int, modifier: Modifier = Modifier) {
    val style = artifactCardTitleStyle()
    val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        ArtifactTypeMark(row.summary.kind.badge, lineHeight)
        RaftText(
            artifactsHomeShownTitle(row.summary.title),
            modifier = Modifier.weight(1f),
            style = style,
            color = RaftTheme.colors.foreground,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Pink accent pills for unread mentions and newer versions (comment counts live in [ArtifactCombinedCommentBadge]). */
@Composable
internal fun ArtifactNewsPills(news: ArtifactsHomeNews) {
    if (news.mentioned) {
        RaftBadge(
            text = stringResource(Res.string.artifacts_dashboard_mentioned),
            variant = RaftBadgeVariant.Accent,
            modifier = Modifier.testTag(ArtifactsHomeTags.MentionedPill),
        )
    }
    if (news.newerVersion) {
        RaftBadge(
            text = stringResource(Res.string.artifacts_dashboard_new_version),
            variant = RaftBadgeVariant.Accent,
            modifier = Modifier.testTag(ArtifactsHomeTags.NewVersionPill),
        )
    }
}

/** Outline muted "Unfollowed" badge shown on unfollowed items under "Relevant to me" (web #16357). */
@Composable
internal fun ArtifactUnfollowedBadge(onCover: Boolean = false) {
    val shape = RoundedCornerShape(RaftRadius.Chip)
    val badge: @Composable () -> Unit = {
        RaftBadge(
            text = stringResource(Res.string.artifacts_follow_unfollowed),
            appearance = RaftBadgeAppearance.Outline,
            variant = RaftBadgeVariant.Muted,
            modifier = Modifier.testTag(ArtifactsHomeTags.UnfollowedTag),
        )
    }
    if (onCover) {
        Box(Modifier.background(RaftTheme.colors.layerCard, shape)) { badge() }
    } else {
        badge()
    }
}

/** Settled badge wrapper with opaque `layerCard` backing over cover images (web `ArtifactCoverSettledBadge`). */
@Composable
private fun ArtifactCoverSettledBadge(settled: ArtifactSettled, readerId: String?) {
    Box(Modifier.background(RaftTheme.colors.layerCard, RoundedCornerShape(RaftRadius.Chip))) {
        ArtifactSettledTag(settled, readerId)
    }
}

/**
 * Combined comment badge (web `ArtifactCombinedCommentBadge`, slock #16137):
 * - omitted when both `commentCount` and `newComments` are 0
 * - pink accent `💬 N · M new` when `newComments > 0`
 * - dark HUD pill on cover, muted inline count in list row when `newComments == 0`
 */
@Composable
internal fun ArtifactCombinedCommentBadge(
    commentCount: Int,
    newComments: Int,
    onCover: Boolean,
) {
    val total = maxOf(commentCount, newComments)
    if (total == 0) return
    val colors = RaftTheme.colors
    val totalLabel =
        if (total == 1) stringResource(Res.string.artifacts_card_comments_one) else stringResource(Res.string.artifacts_card_comments_many, total)
    if (newComments > 0) {
        val newLabel =
            if (newComments == 1) {
                stringResource(Res.string.artifacts_dashboard_new_comments_one, newComments)
            } else {
                stringResource(Res.string.artifacts_dashboard_new_comments_many, newComments)
            }
        val desc = stringResource(Res.string.artifacts_dashboard_comment_badge_new_label, totalLabel, newLabel)
        RaftBadge(
            text = stringResource(Res.string.artifacts_dashboard_comment_badge_new, total, newComments),
            variant = RaftBadgeVariant.Accent,
            icon = { RaftLucideIcon(RaftLucideIconName.Comment, Modifier.fillMaxSize(), color = raftArgbHex(LocalRaftContentColor.current)) },
            modifier = Modifier.testTag(ArtifactsHomeTags.CommentBadge).semantics { contentDescription = desc },
        )
        return
    }
    if (onCover) {
        Row(
            modifier =
                Modifier
                    .background(colors.layerHud.copy(alpha = 0.8f), RoundedCornerShape(RaftRadius.Sticker))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
                    .testTag(ArtifactsHomeTags.CommentBadge)
                    .semantics(mergeDescendants = true) { contentDescription = totalLabel },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftLucideIcon(RaftLucideIconName.Comment, Modifier.size(12.dp), color = raftArgbHex(colors.foregroundOnHud))
            RaftText("$total", style = RaftTheme.typography.monoMeta, color = colors.foregroundOnHud, maxLines = 1)
        }
    } else {
        Row(
            modifier =
                Modifier
                    .padding(horizontal = 2.dp)
                    .testTag(ArtifactsHomeTags.CommentBadge)
                    .semantics(mergeDescendants = true) { contentDescription = totalLabel },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftLucideIcon(RaftLucideIconName.Comment, Modifier.size(12.dp), color = raftArgbHex(colors.foregroundMuted))
            RaftText("$total", style = RaftTheme.typography.monoMeta, color = colors.foregroundMuted, maxLines = 1)
        }
    }
}

/**
 * Where an Artifact lives (web `ArtifactHomeInline`, slock #17371; info kind 6 of raft-design
 * `products/raft-chat/artifact-in-lists.md`): its home's icon and name, `[#] growth`, `[lock] design`,
 * `[globe] Anyone with the link`, the icon 12dp in the words' ink. Drawn only in lists that mix places
 * (the Artifacts home page's meta line, [ArtifactMetaLine], and a search hit's line).
 */
internal fun artifactHomeInlineIcon(home: ArtifactHome): RaftLucideIconName =
    when (home) {
        ArtifactHome.Server -> RaftLucideIconName.Users
        ArtifactHome.Public -> RaftLucideIconName.Globe
        is ArtifactHome.Conversation ->
            when {
                home.loungeAgent != null || (!home.dm && !home.joint && isAgentLoungeSlug(home.name)) -> AgentLoungeIcon
                home.private -> RaftLucideIconName.Private
                home.dm -> RaftLucideIconName.DirectMessage
                else -> RaftLucideIconName.Hash
            }
    }

/**
 * Live `agentId -> displayName` map provided by `ArtifactsHomePage` from the live server-members
 * and Lounge stores, so Lounge titles on Artifact cards and filter rows follow agent renames
 * immediately instead of sticking to a stale `loungeAgent` payload snapshot (slock #18506).
 */
internal val LocalArtifactsLiveAgentNames = compositionLocalOf<Map<String, String>> { emptyMap() }

/** Current server id for Artifact home rows/cards so [ArtifactHomeInline] can subscribe narrowly to [LocalChannelEntityStore]. */
internal val LocalArtifactsHomeServerId = compositionLocalOf<String?> { null }

@Composable
internal fun ArtifactHomeInline(
    home: ArtifactHome,
    fromAnotherServer: Boolean,
    serverName: String?,
    modifier: Modifier = Modifier,
    style: TextStyle = RaftTheme.typography.caption,
    color: Color = RaftTheme.colors.foregroundMuted,
    serverId: String? = null,
) {
    val liveAgentNames = LocalArtifactsLiveAgentNames.current
    val effectiveServerId = serverId ?: LocalArtifactsHomeServerId.current
    val knownLounges by RaftAgentLounges.lounges.collectAsState()
    val effectiveHome =
        if (
            home is ArtifactHome.Conversation &&
            !home.dm &&
            home.loungeAgent == null &&
            !home.sharedChannelWithoutCopy &&
            !fromAnotherServer &&
            !(!home.joint && isAgentLoungeSlug(home.name)) &&
            !home.channelId.isNullOrBlank()
        ) {
            val fallbackType =
                when {
                    home.joint -> "joint"
                    home.private -> "private"
                    else -> "channel"
                }
            val display =
                rememberChannelDisplay(
                    serverId = effectiveServerId,
                    channelId = home.channelId,
                    fallbackName = home.name,
                    fallbackType = fallbackType,
                    fallbackArchived = home.archived,
                )
            val nextName = display.name.takeIf { it.isNotBlank() && !isAgentLoungeSlug(it) } ?: home.name
            val typeChanged = display.isCanonicalLoaded || display.channelType != fallbackType
            val nextPrivate = if (typeChanged) display.isPrivate else home.private
            val nextJoint = if (typeChanged) display.isJoint else home.joint
            val nextArchived = if (display.isCanonicalLoaded) display.archived else home.archived
            if (
                nextName != home.name ||
                nextPrivate != home.private ||
                nextJoint != home.joint ||
                nextArchived != home.archived
            ) {
                home.copy(
                    name = nextName,
                    private = nextPrivate,
                    joint = nextJoint,
                    archived = nextArchived,
                )
            } else {
                home
            }
        } else {
            home
        }
    val icon = artifactHomeInlineIcon(effectiveHome)
    val text =
        when (effectiveHome) {
            ArtifactHome.Server -> artifactsHomeScopeLabel(ArtifactsHomeScope.Server, serverName)
            ArtifactHome.Public ->
                if (fromAnotherServer) {
                    stringResource(Res.string.artifacts_dashboard_public_from_another_server)
                } else {
                    stringResource(Res.string.artifacts_scope_public)
                }
            is ArtifactHome.Conversation ->
                when {
                    effectiveHome.loungeAgent != null ->
                        agentLoungeTitle(
                            effectiveHome.loungeAgent?.resolveLiveDisplayName { agentId ->
                                liveAgentNames[agentId]
                                    ?: knownLounges.values.firstNotNullOfOrNull { byChannel ->
                                        byChannel.values.firstOrNull { it.agentId == agentId }?.displayAgentName
                                    }
                            },
                        )
                    !effectiveHome.dm && !effectiveHome.joint && isAgentLoungeSlug(effectiveHome.name) -> agentLoungeTitle(null)
                    effectiveHome.sharedChannelWithoutCopy -> stringResource(Res.string.artifacts_scope_shared_channel)
                    effectiveHome.dm -> (effectiveHome.peerDisplayName ?: effectiveHome.name).ifBlank { "#" }
                    else -> effectiveHome.name.ifBlank { "#" }
                }
        }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        RaftLucideIcon(icon, Modifier.size(12.dp), color = raftArgbHex(color))
        RaftText(
            text,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 76dp 16:10 thumbnail placeholder (web `ArtifactCoverPicture` `variant="thumbnail"`). */
@Composable
internal fun ArtifactsHomeRowThumbnailPlaceholder(kind: ArtifactKind) {
    val colors = RaftTheme.colors
    ArtifactsHomeRowThumbnailFrame {
        RaftLucideIcon(kind.lucideIcon(), Modifier.size(18.dp), color = raftArgbHex(colors.foregroundMuted))
    }
}

@Composable
internal fun ArtifactsHomeRowThumbnailFrame(
    alignment: Alignment = Alignment.Center,
    content: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Chip)
    Box(
        modifier =
            Modifier
                .width(ArtifactsHomeThumbnailWidth)
                .aspectRatio(16f / 10f)
                .clip(shape)
                .background(colors.fillMuted, shape)
                .border(RaftStroke.Hairline, colors.lineHairline, shape),
        contentAlignment = alignment,
    ) {
        content()
    }
}

/** Loading skeleton matching either the compact grid tiles or thumbnail list rows (web `ArtifactDashboardSkeleton`). */
@Composable
internal fun ArtifactsHomeSkeleton(
    view: ArtifactsHomeView,
    wide: Boolean,
    grouped: Boolean,
    horizontalPadding: Dp,
    animated: Boolean = true,
) {
    val colors = RaftTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .raftSafeAreaHorizontalPadding()
            .padding(vertical = 4.dp)
            .testTag(ArtifactsHomeTags.Skeleton),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (grouped) {
            Box(Modifier.padding(start = horizontalPadding, end = horizontalPadding, top = 8.dp)) {
                RaftSkeleton(Modifier.width(80.dp), variant = RaftSkeletonVariant.Line, animated = animated)
            }
        }
        if (view == ArtifactsHomeView.Grid) {
            val columns = if (wide) 3 else 2
            val count = if (wide) 6 else 4
            val gap = if (wide) 12.dp else 8.dp
            val shape = RoundedCornerShape(RaftRadius.Container)
            val innerShape = RoundedCornerShape((RaftRadius.Container - RaftStroke.Hairline).coerceAtLeast(0.dp))
            Column(
                Modifier.fillMaxWidth().padding(horizontal = horizontalPadding),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                for (rowStart in 0 until count step columns) {
                    Row(
                        Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        for (col in 0 until columns) {
                            Column(
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(shape)
                                    .background(colors.layerCard, shape)
                                    .border(RaftStroke.Hairline, colors.lineHairline, shape)
                                    // CSS `border`: the 1dp edge takes layout room and clips children to the inner radius.
                                    .padding(RaftStroke.Hairline)
                                    .clip(innerShape),
                            ) {
                                Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f).background(colors.fillMuted))
                                Box(Modifier.fillMaxWidth().height(RaftStroke.Hairline).background(colors.lineHairline))
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    RaftSkeleton(Modifier.fillMaxWidth(0.75f), variant = RaftSkeletonVariant.Line, animated = animated)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        RaftSkeleton(Modifier.size(16.dp), variant = RaftSkeletonVariant.Circle, animated = animated)
                                        RaftSkeleton(Modifier.width(96.dp), variant = RaftSkeletonVariant.Line, animated = animated)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val rows = if (wide) 6 else 4
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                repeat(rows) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = horizontalPadding, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RaftSkeleton(
                            Modifier.width(ArtifactsHomeThumbnailWidth).aspectRatio(16f / 10f).clip(RoundedCornerShape(RaftRadius.Chip)),
                            animated = animated,
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            RaftSkeleton(Modifier.fillMaxWidth(0.6f), variant = RaftSkeletonVariant.Line, animated = animated)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                RaftSkeleton(Modifier.size(16.dp), variant = RaftSkeletonVariant.Circle, animated = animated)
                                RaftSkeleton(Modifier.fillMaxWidth(0.45f), variant = RaftSkeletonVariant.Line, animated = animated)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Context menu on a home tile or list row (web `ArtifactHomeMenu`, slock #16357 + #20025: Open, Copy link, Follow/Unfollow, Settle/Unsettle, Pin/Unpin). */
@Composable
private fun ArtifactsHomeRowMenu(
    anchor: IntOffset,
    summary: ArtifactSummary,
    following: Boolean?,
    showFollow: Boolean,
    followingPending: Boolean,
    settled: Boolean,
    showSettle: Boolean,
    settling: Boolean,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onOpenInNewWindow: (() -> Unit)? = null,
    onCopyLink: (() -> Unit)?,
    onSetFollowing: ((Boolean) -> Unit)?,
    onSetSettled: ((Boolean) -> Unit)?,
) {
    val canFollow = showFollow && following != null && onSetFollowing != null
    val hasSettle = showSettle && onSetSettled != null
    val pinHost = LocalArtifactPinHost.current
    if (pinHost != null) {
        LaunchedEffect(pinHost, summary.id) {
            pinHost.onMenuOpened(summary)
        }
    }
    val pinOffer = pinHost?.rememberOffer(summary)
    Box(Modifier.offset { anchor }.size(1.dp)) {
        RaftDropdownMenu(
            expanded = true,
            onDismissRequest = onDismiss,
            modifier = Modifier.testTag(ArtifactsHomeTags.HomeMenu),
            minWidth = 192.dp,
            offset = 0.dp,
        ) {
            RaftMenuItem(
                text = stringResource(Res.string.common_open),
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.PanelRightOpen) },
                modifier = Modifier.testTag(ArtifactsHomeTags.HomeMenuOpen),
                onClick = {
                    onDismiss()
                    onOpen()
                },
            )
            if (onOpenInNewWindow != null) {
                RaftMenuItem(
                    text = stringResource(Res.string.artifacts_card_open_in_new_window),
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.ExternalLink) },
                    modifier = Modifier.testTag(ArtifactsHomeTags.HomeMenuOpenInNewWindow),
                    onClick = {
                        onDismiss()
                        onOpenInNewWindow()
                    },
                )
            }
            if (onCopyLink != null || canFollow) {
                RaftMenuSeparator()
            }
            if (onCopyLink != null) {
                RaftMenuItem(
                    text = stringResource(Res.string.artifacts_menu_copy_link),
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Link) },
                    modifier = Modifier.testTag(ArtifactsHomeTags.HomeMenuCopyLink),
                    onClick = {
                        onDismiss()
                        onCopyLink()
                    },
                )
            }
            if (canFollow) {
                RaftMenuItem(
                    text = stringResource(if (following == true) Res.string.artifacts_menu_unfollow else Res.string.artifacts_menu_follow),
                    leadingIcon = {
                        RaftSlotIcon(if (following == true) RaftLucideIconName.UnfollowArtifact else RaftLucideIconName.FollowArtifact)
                    },
                    enabled = !followingPending,
                    modifier = Modifier.testTag(ArtifactsHomeTags.HomeMenuFollow),
                    onClick = {
                        onDismiss()
                        onSetFollowing(following != true)
                    },
                )
            }
            // Web `ArtifactMenuChangeGroup` (slock #20025): Settle/Unsettle and Pin/Unpin share one
            // separator before the change group.
            if (hasSettle || pinOffer != null) {
                RaftMenuSeparator()
            }
            if (hasSettle && onSetSettled != null) {
                RaftMenuItem(
                    text = stringResource(if (settled) Res.string.artifacts_settled_unsettle else Res.string.artifacts_settled_settle),
                    leadingIcon = { RaftSlotIcon(if (settled) RaftLucideIconName.Undo2 else RaftLucideIconName.CircleCheck) },
                    enabled = !settling,
                    modifier = Modifier.testTag(ArtifactsHomeTags.HomeMenuSettle),
                    onClick = {
                        onDismiss()
                        onSetSettled(!settled)
                    },
                )
            }
            if (pinOffer != null && pinHost != null) {
                RaftMenuItem(
                    text = pinOffer.label,
                    leadingIcon = {
                        RaftSlotIcon(if (pinOffer.pinned) RaftLucideIconName.PinOff else RaftLucideIconName.Pin)
                    },
                    modifier = Modifier.testTag(ArtifactsHomeTags.HomeMenuPin),
                    onClick = {
                        onDismiss()
                        pinHost.startChange(summary, unpin = pinOffer.pinned)
                    },
                )
            }
        }
    }
}

/**
 * Opens the tile/row context menu on secondary click (mouse/trackpad/stylus) or touch long-press
 * without interfering with normal click / [RaftListRow] hover/press/focus.
 */
@Composable
private fun Modifier.artifactHomeContextMenuGestures(
    enabled: Boolean,
    cardSize: () -> IntSize,
    onOpenMenu: (IntOffset) -> Unit,
): Modifier {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentCardSize by rememberUpdatedState(cardSize)
    val currentOnOpenMenu by rememberUpdatedState(onOpenMenu)
    return pointerInput(Unit) {
        awaitPointerEventScope {
            var pending: PointerEvent? = null
            while (true) {
                val event = pending ?: awaitPointerEvent(PointerEventPass.Initial)
                pending = null
                if (!currentEnabled) continue
                val press = event.changes.firstOrNull() ?: continue
                if (!event.changes.all { it.changedToDownIgnoreConsumed() }) continue
                if (
                    artifactCardOpensContextMenuForPointer(
                        pointerType = press.type,
                        secondaryButtonPressed = event.buttons.isSecondaryPressed,
                        pressStarted = true,
                        menuEnabled = true,
                    )
                ) {
                    event.changes.forEach { it.consume() }
                    currentOnOpenMenu(artifactCardPointerMenuAnchorPx(press.position, currentCardSize()))
                    while (true) {
                        val next = awaitPointerEvent(PointerEventPass.Initial)
                        if (next.changes.any { it.changedToDownIgnoreConsumed() }) {
                            pending = next
                            break
                        }
                        next.changes.forEach { it.consume() }
                        if (next.changes.none { it.pressed }) break
                    }
                    continue
                }
                if (event.buttons.isSecondaryPressed || event.changes.size != 1 || !artifactCardLongPressPointer(press.type)) {
                    continue
                }
                val touchSlop = viewConfiguration.touchSlop
                val endedEarly =
                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        var ended = false
                        while (!ended) {
                            val next = awaitPointerEvent(PointerEventPass.Initial)
                            val change = next.changes.firstOrNull { it.id == press.id }
                            ended =
                                next.changes.size > 1 ||
                                    change == null ||
                                    !change.pressed ||
                                    (change.position - press.position).getDistance() > touchSlop
                        }
                        true
                    }
                if (endedEarly != null) continue
                currentOnOpenMenu(artifactCardPointerMenuAnchorPx(press.position, currentCardSize()))
                while (true) {
                    val next = awaitPointerEvent(PointerEventPass.Initial)
                    if (next.changes.any { it.changedToDownIgnoreConsumed() }) {
                        pending = next
                        break
                    }
                    next.changes.forEach { it.consume() }
                    if (next.changes.none { it.pressed }) break
                }
            }
        }
    }
}
