package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.data.ACTIVITY_REPLY_LINE_COUNT_CAP
import build.raft.app.data.InboxItem
import build.raft.app.data.LatestMessageReplies
import build.raft.app.data.LatestMessageReplierRef
import build.raft.app.data.LatestMessageReplierType
import build.raft.app.data.LatestMessageReplySummary
import build.raft.app.data.SharedActivitySenderProfile
import build.raft.app.data.latestRepliesUnread
import build.raft.app.data.replyUnread
import build.raft.app.data.shownLatestReplies
import build.raft.app.markdown.RaftMarkdownPreview
import build.raft.app.markdown.markdownToPreview
import build.raft.app.markdown.toAnnotatedString
import build.raft.app.members.rememberRaftJointActor
import build.raft.app.model.InboxItemKind
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.math.abs

internal const val ActivityReplyTiersTag = "conversation-card-reply-tiers"
internal const val ActivityReplyTiersMoreTag = "conversation-card-reply-more"
internal const val ActivityReplyTierTag = "conversation-card-reply-tier"
internal const val ActivityReplyTierTimeTag = "conversation-card-reply-tier-time"

internal val ActivityReplyTiersUnreadKey = SemanticsPropertyKey<Boolean>("ActivityReplyTiersUnread")
private var SemanticsPropertyReceiver.activityReplyTiersUnread by ActivityReplyTiersUnreadKey

internal val ActivityReplyTiersMoreTextKey = SemanticsPropertyKey<String>("ActivityReplyTiersMoreText")
private var SemanticsPropertyReceiver.activityReplyTiersMoreText by ActivityReplyTiersMoreTextKey

internal val ActivityReplyTierUnreadKey = SemanticsPropertyKey<Boolean>("ActivityReplyTierUnread")
private var SemanticsPropertyReceiver.activityReplyTierUnread by ActivityReplyTierUnreadKey

internal val ActivityReplyTierTextKey = SemanticsPropertyKey<String>("ActivityReplyTierText")
private var SemanticsPropertyReceiver.activityReplyTierText by ActivityReplyTierTextKey

internal val ActivityReplyTierLineCountKey = SemanticsPropertyKey<Int>("ActivityReplyTierLineCount")
private var SemanticsPropertyReceiver.activityReplyTierLineCount by ActivityReplyTierLineCountKey

internal val ActivityReplyTierTimeShownKey = SemanticsPropertyKey<String>("ActivityReplyTierTimeShown")
private var SemanticsPropertyReceiver.activityReplyTierTimeShown by ActivityReplyTierTimeShownKey

private const val ActivityReplyTierAvatarInlineId = "activity-reply-tier-avatar"
private val ActivityReplyTiersTopGap = 2.dp
// Line 2's inline sender face is 19dp (center 9.5dp); a 1.5dp guide starts at 9.5 - 0.75 = 8.75dp.
internal val ActivityReplyTiersStartInset = 8.75.dp
internal val ActivityReplyTierMinHeight = 22.dp
internal val ActivityReplyTierContentStartPad = 15.dp
internal val ActivityReplyTierGuideStroke = 1.5.dp
private val ActivityReplyTierGuideBranchWidth = 10.dp
private val ActivityReplyTierGuideTopOverlap = 2.dp
private val ActivityReplyTierGuideElbowRadius = 6.dp
internal val ActivityReplyTierFaceSize = 14.dp
internal val ActivityReplyTierFaceGap = 4.dp
internal val ActivityReplyTierTimeGap = 8.dp

/** "N earlier replies" spec above the reply tiers (`botiverse/slock#19414` `ActivityReplyTiers.tsx`). */
internal sealed interface ActivityReplyTiersMoreSpec {
    data class Exact(val count: Int) : ActivityReplyTiersMoreSpec

    data class Capped(val count: Int) : ActivityReplyTiersMoreSpec
}

internal fun activityReplyTiersMoreSpec(count: Int, hasPrevious: Boolean): ActivityReplyTiersMoreSpec? {
    val shown = if (hasPrevious) 2 else 1
    return when {
        count >= ACTIVITY_REPLY_LINE_COUNT_CAP -> ActivityReplyTiersMoreSpec.Capped(ACTIVITY_REPLY_LINE_COUNT_CAP - shown)
        count > shown -> ActivityReplyTiersMoreSpec.Exact(count - shown)
        else -> null
    }
}

/** One reply tier shown under a channel or DM row's latest message (`previous` or `latest`). */
@Immutable
internal data class ActivityConversationReplyTier(
    val reply: LatestMessageReplySummary,
    /** Full ink + bold sender: true only when this reply is unread AND the enclosing row is not muted. */
    val unread: Boolean,
    val avatarIdentity: ActivitySenderAvatarIdentity,
    /** Directory-resolved sender display name (takes precedence over wire `senderName`). */
    val directorySenderName: String?,
    val preview: RaftMarkdownPreview?,
    val retracted: Boolean,
    val hiddenForMe: Boolean,
)

/**
 * Projected 2-tier reply preview rendered under a channel or DM row's latest message when
 * `activity_reply_line_v0` is enabled (`#wg-mobile-sync:#561`, `#proj-workspace:#528`,
 * botiverse/slock `#19414`/`#19417`; the only layout since slock `#19536`).
 */
@Immutable
internal data class ActivityConversationReplyTiers(
    val replies: LatestMessageReplies,
    val joint: Boolean,
    /** Optional reply immediately before [latest], rendered above [latest]. */
    val previous: ActivityConversationReplyTier?,
    /** Newest reply, always rendered as the bottom tier. */
    val latest: ActivityConversationReplyTier,
) {
    val anyUnread: Boolean
        get() = latest.unread || (previous?.unread == true)
}

/**
 * Projects [LatestMessageReplies] for a channel or DM row into [ActivityConversationReplyTiers],
 * or returns null when [ActivityConversationListContext.activityReplyLineEnabled] is false, the row is not a
 * channel/DM row, its latest message is deleted-for-me, or it has no replies under its current `lastMessageId`.
 */
internal fun InboxItem.activityConversationReplyTiers(
    context: ActivityConversationListContext,
    senderProfiles: Map<String, SharedActivitySenderProfile>,
    muted: Boolean,
    latestHiddenForMe: Boolean,
    dmPeersByPeerId: Map<String, ActivityConversationDmPeer> = context.dmPeersByPeerId,
): ActivityConversationReplyTiers? {
    if (!context.activityReplyLineEnabled) return null
    if (kind != InboxItemKind.Channel && kind != InboxItemKind.DirectMessage) return null
    if (latestHiddenForMe) return null
    val lastId = lastMessageId ?: return null
    val state = context.latestRepliesState
    val shown = shownLatestReplies(this, state.liveByParentMessageId[lastId]) ?: return null
    val joint = channelType.equals("joint", ignoreCase = true) || channelId.value in context.jointChannelIds
    val seenAt = state.seenAtEpochMillisByParentMessageId[shown.parentMessageId]

    fun projectTier(summary: LatestMessageReplySummary, isUnread: Boolean): ActivityConversationReplyTier {
        val hiddenForMe = summary.messageId in state.hiddenForMeMessageIds
        val avatarIdentity =
            LatestMessageReplierRef(id = summary.senderId, type = summary.senderType)
                .toReplierAvatarIdentity(context, dmPeersByPeerId, joint)
        val directorySenderName =
            if (hiddenForMe) {
                null
            } else {
                resolveReplierDirectoryName(
                    senderId = summary.senderId,
                    senderType = summary.senderType,
                    context = context,
                    senderProfiles = senderProfiles,
                    dmPeersByPeerId = dmPeersByPeerId,
                )
            }
        val preview =
            if (hiddenForMe || summary.retracted) {
                null
            } else {
                summary.preview.trim().takeIf { it.isNotEmpty() }?.let(::markdownToPreview)?.takeIf { it.text.isNotBlank() }
            }
        return ActivityConversationReplyTier(
            reply = summary,
            unread = !muted && isUnread,
            avatarIdentity = avatarIdentity,
            directorySenderName = directorySenderName,
            preview = preview,
            retracted = summary.retracted,
            hiddenForMe = hiddenForMe,
        )
    }

    val latestTier =
        projectTier(
            summary = shown.latest,
            isUnread = latestRepliesUnread(shown, seenAt),
        )
    val previousTier =
        shown.previous?.let { prev ->
            projectTier(
                summary = prev.reply,
                isUnread = replyUnread(prev.unread, prev.reply.createdAt, seenAt),
            )
        }
    return ActivityConversationReplyTiers(
        replies = shown,
        joint = joint,
        previous = previousTier,
        latest = latestTier,
    )
}

/**
 * Builds the single-line `AnnotatedString` for one reply tier: optional inline 14dp face placeholder,
 * optional `"Sender: "` (bold when unread, semibold when read; bare `"Sender"` when attachment-only),
 * and the reply body.
 */
internal fun buildActivityReplyTierText(
    hasAvatar: Boolean,
    senderName: String?,
    unread: Boolean,
    replyText: AnnotatedString?,
): AnnotatedString =
    buildAnnotatedString {
        if (hasAvatar) {
            appendInlineContent(ActivityReplyTierAvatarInlineId, alternateText = " ")
        }
        val cleanSender = senderName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSender != null) {
            withStyle(SpanStyle(fontWeight = if (unread) FontWeight.Bold else FontWeight.SemiBold)) {
                append(formatActivityReplyLineSenderPrefix(cleanSender, hasBody = replyText != null))
            }
        }
        if (replyText != null) {
            append(replyText)
        }
    }

/**
/**
 * Shared 3-line budget for replies + Artifacts under a channel/DM row (`raft-design#1747` / `#533`):
 * - 0 Artifacts: up to 2 replies + optional "N earlier replies"
 * - 1 Artifact + <= 2 replies: 2 replies + 1 Artifact (no "1 earlier reply" line!)
 * - 1 Artifact + >= 3 replies: "N earlier replies" + newest reply + 1 Artifact
 * - >= 2 Artifacts: newest reply + "N more Artifacts updated" + newest Artifact (hide reply-more)
 */
internal data class ActivityReplyArtifactBudget(
    val maxReplies: Int,
    val hideReplyMoreLine: Boolean,
)

internal fun activityReplyAndArtifactBudget(
    replyCount: Int,
    artifactCount: Int,
): ActivityReplyArtifactBudget =
    when {
        artifactCount <= 0 -> ActivityReplyArtifactBudget(maxReplies = 2, hideReplyMoreLine = false)
        artifactCount == 1 && replyCount <= 2 -> ActivityReplyArtifactBudget(maxReplies = 2, hideReplyMoreLine = false)
        artifactCount == 1 -> ActivityReplyArtifactBudget(maxReplies = 1, hideReplyMoreLine = false)
        else -> ActivityReplyArtifactBudget(maxReplies = 1, hideReplyMoreLine = true)
    }

/**
 * Draws the tree guide down the leading edge of a reply-tier or Artifact-tier node (`botiverse/slock#19414`,
 * `#20319`):
 * - Non-last nodes (or last node when [continueBelow] is true) draw a full vertical spine + a
 *   horizontal 10dp branch at midY.
 * - The last node (when [continueBelow] is false) draws a single rounded L-elbow (6dp corner radius)
 *   from top to midY -> 10dp branch.
 * Only the [isFirst] node reaches 2dp up to meet the row above, and spine + branch are one path
 * stroked once so translucent strokes never double-paint at the junction.
 */
internal fun Modifier.drawActivityTreeGuide(
    color: Color,
    isFirst: Boolean,
    isLast: Boolean,
    continueBelow: Boolean = false,
): Modifier =
    drawWithCache {
        val strokePx = ActivityReplyTierGuideStroke.toPx()
        val topY = if (isFirst) -ActivityReplyTierGuideTopOverlap.toPx() else 0f
        val branchWidth = ActivityReplyTierGuideBranchWidth.toPx()
        val midY = size.height / 2f
        val isRtl = layoutDirection == LayoutDirection.Rtl
        val lineX = if (isRtl) size.width - strokePx / 2f else strokePx / 2f
        val branchEnd = if (isRtl) size.width - branchWidth else branchWidth
        if (isLast && !continueBelow) {
            val radius = minOf(
                ActivityReplyTierGuideElbowRadius.toPx(),
                abs(branchEnd - lineX),
                (midY - topY).coerceAtLeast(0f),
            )
            val horizontalDir = if (branchEnd >= lineX) 1f else -1f
            val elbowPath =
                Path().apply {
                    moveTo(lineX, topY)
                    lineTo(lineX, midY - radius)
                    quadraticTo(lineX, midY, lineX + horizontalDir * radius, midY)
                    lineTo(branchEnd, midY)
                }
            val stroke = Stroke(width = strokePx, cap = StrokeCap.Butt)
            onDrawBehind {
                drawPath(path = elbowPath, color = color, style = stroke)
            }
        } else {
            val guidePath =
                Path().apply {
                    moveTo(lineX, topY)
                    lineTo(lineX, size.height)
                    moveTo(lineX, midY)
                    lineTo(branchEnd, midY)
                }
            val stroke = Stroke(width = strokePx, cap = StrokeCap.Butt)
            onDrawBehind {
                drawPath(path = guidePath, color = color, style = stroke)
            }
        }
    }

/**
 * Draws a straight vertical tree spine with no branch (used on "N more Artifacts updated" when a
 * guided Artifact line sits directly below it, `raft-design#1747`).
 */
internal fun Modifier.drawActivityTreeVerticalPass(
    color: Color,
    isFirst: Boolean,
): Modifier =
    drawWithCache {
        val strokePx = ActivityReplyTierGuideStroke.toPx()
        val topY = if (isFirst) -ActivityReplyTierGuideTopOverlap.toPx() else 0f
        val isRtl = layoutDirection == LayoutDirection.Rtl
        val lineX = if (isRtl) size.width - strokePx / 2f else strokePx / 2f
        val passPath =
            Path().apply {
                moveTo(lineX, topY)
                lineTo(lineX, size.height)
            }
        val stroke = Stroke(width = strokePx, cap = StrokeCap.Butt)
        onDrawBehind {
            drawPath(path = passPath, color = color, style = stroke)
        }
    }

/**
 * The tiered replies under a channel or DM row's latest message (`#wg-mobile-sync:#561`,
 * `#proj-workspace:#528`, `botiverse/slock#19414`/`#19417`/`#20319`): optional `"N earlier replies"`
 * node, optional `previous` reply tier, and the `latest` reply tier, joined to line 2's sender face
 * by a 1.5dp tree guide with a rounded elbow on the last tier (or continuing straight down into
 * linked Artifacts when [continueGuide] is true).
 */
@Composable
internal fun ActivityReplyTiers(
    replyTiers: ActivityConversationReplyTiers,
    timeContext: RaftTimeContext?,
    dated: Boolean = false,
    rowTime: String? = null,
    maxReplies: Int = 2,
    hideMoreLine: Boolean = false,
    continueGuide: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val showPrevious = maxReplies >= 2 && replyTiers.previous != null
    val moreSpec =
        remember(replyTiers.replies.count, showPrevious, hideMoreLine) {
            if (hideMoreLine) {
                null
            } else {
                activityReplyTiersMoreSpec(
                    count = replyTiers.replies.count,
                    hasPrevious = showPrevious,
                )
            }
        }
    val moreText =
        when (moreSpec) {
            null -> null
            is ActivityReplyTiersMoreSpec.Capped ->
                stringResource(Res.string.activity_reply_tiers_more_capped, moreSpec.count)
            is ActivityReplyTiersMoreSpec.Exact ->
                if (moreSpec.count == 1) {
                    stringResource(Res.string.activity_reply_tiers_more_one)
                } else {
                    stringResource(Res.string.activity_reply_tiers_more_many, moreSpec.count)
                }
        }
    val anyShownUnread = replyTiers.latest.unread || (showPrevious && replyTiers.previous?.unread == true)
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(top = ActivityReplyTiersTopGap, start = ActivityReplyTiersStartInset)
                .testTag(ActivityReplyTiersTag)
                .semantics {
                    activityReplyTiersUnread = anyShownUnread
                    if (moreText != null) activityReplyTiersMoreText = moreText
                },
    ) {
        if (moreText != null) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = ActivityReplyTierMinHeight)
                        .drawActivityTreeGuide(color = colors.lineSeam, isFirst = true, isLast = false, continueBelow = continueGuide)
                        .padding(start = ActivityReplyTierContentStartPad)
                        .testTag(ActivityReplyTiersMoreTag),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText(
                    text = moreText,
                    modifier = Modifier.weight(1f),
                    style = typography.footnote.copy(
                        lineHeight = typography.callout.lineHeight,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (showPrevious) {
            replyTiers.previous?.let { previousTier ->
                ActivityReplyTierRow(
                    tier = previousTier,
                    joint = replyTiers.joint,
                    isFirst = moreText == null,
                    isLast = false,
                    continueBelow = continueGuide,
                    timeContext = timeContext,
                    dated = dated,
                    rowTime = rowTime,
                )
            }
        }
        ActivityReplyTierRow(
            tier = replyTiers.latest,
            joint = replyTiers.joint,
            isFirst = moreText == null && !showPrevious,
            isLast = true,
            continueBelow = continueGuide,
            timeContext = timeContext,
            dated = dated,
            rowTime = rowTime,
        )
    }
}

@Composable
private fun ActivityReplyTierRow(
    tier: ActivityConversationReplyTier,
    joint: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    continueBelow: Boolean,
    timeContext: RaftTimeContext?,
    dated: Boolean = false,
    rowTime: String? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val density = LocalDensity.current
    val reply = tier.reply
    val jointSenderName =
        activityJointSenderName(
            rememberRaftJointActor(
                memberAvatarResolver = LocalActivityAvatarSource.current.memberAvatarResolver,
                kind = reply.senderType.toMemberKind(),
                memberId = reply.senderId,
                enabled =
                    joint &&
                        !tier.hiddenForMe &&
                        tier.directorySenderName == null &&
                        reply.senderType != LatestMessageReplierType.ExternalProjection,
            )
        )
    val senderName =
        if (tier.hiddenForMe) {
            null
        } else {
            tier.directorySenderName ?: jointSenderName ?: reply.senderName
        }
    val hiddenForMeText = if (tier.hiddenForMe) stringResource(Res.string.message_hidden_placeholder) else null
    val retractedText = if (!tier.hiddenForMe && tier.retracted) stringResource(Res.string.message_delegated_retracted) else null
    val replyBody: AnnotatedString? =
        when {
            hiddenForMeText != null -> AnnotatedString(hiddenForMeText)
            retractedText != null -> AnnotatedString(retractedText)
            tier.preview != null -> tier.preview.toAnnotatedString()
            else -> null
        }
    val hasAvatar = !tier.hiddenForMe
    val tierText =
        remember(hasAvatar, senderName, tier.unread, replyBody) {
            buildActivityReplyTierText(
                hasAvatar = hasAvatar,
                senderName = senderName,
                unread = tier.unread,
                replyText = replyBody,
            )
        }
    val plainSegment =
        remember(senderName, replyBody) {
            formatActivityReplyLineLatestSegment(senderName = senderName, replyText = replyBody?.text)
        }
    val inlineAvatarContent =
        remember(tier.avatarIdentity, hasAvatar, density) {
            if (!hasAvatar) {
                emptyMap()
            } else {
                val width = with(density) { (ActivityReplyTierFaceSize + ActivityReplyTierFaceGap).toSp() }
                val height = with(density) { ActivityReplyTierFaceSize.toSp() }
                mapOf(
                    ActivityReplyTierAvatarInlineId to
                        InlineTextContent(
                            Placeholder(width, height, PlaceholderVerticalAlign.TextCenter)
                        ) {
                            Box(Modifier.clearAndSetSemantics {}) {
                                ActivityMemberFace(
                                    identity = tier.avatarIdentity,
                                    avatarSize = ActivityReplyTierFaceSize,
                                    modifier = Modifier.padding(end = ActivityReplyTierFaceGap),
                                )
                            }
                        }
                )
            }
        }
    var laidOutLineCount by remember(tierText) { mutableIntStateOf(0) }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = ActivityReplyTierMinHeight)
                .drawActivityTreeGuide(color = colors.lineSeam, isFirst = isFirst, isLast = isLast, continueBelow = continueBelow)
                .padding(start = ActivityReplyTierContentStartPad)
                .testTag(ActivityReplyTierTag)
                .semantics {
                    activityReplyTierUnread = tier.unread
                    activityReplyTierText = plainSegment
                    if (laidOutLineCount > 0) activityReplyTierLineCount = laidOutLineCount
                },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            text = tierText,
            modifier = Modifier.weight(1f),
            style = typography.footnote.copy(lineHeight = typography.callout.lineHeight),
            color = if (tier.unread) colors.foreground else colors.foregroundMuted,
            inlineContent = inlineAvatarContent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result -> laidOutLineCount = result.lineCount },
        )
        ActivityReplyTierTime(
            createdAt = reply.createdAt,
            timeContext = timeContext,
            dated = dated,
            rowTime = rowTime,
            modifier = Modifier.padding(start = ActivityReplyTierTimeGap),
        )
    }
}

@Composable
internal fun ActivityReplyTierTime(
    createdAt: String,
    timeContext: RaftTimeContext?,
    dated: Boolean = false,
    rowTime: String? = null,
    tag: String = ActivityReplyTierTimeTag,
    modifier: Modifier = Modifier,
) {
    val effectiveContext = currentRaftTimeContext(timeContext)
    val rowTimeValue = activityRowTime(createdAt, effectiveContext) ?: return
    val effectiveDated =
        dated || (rowTime != null && !isSameActivityCalendarDay(createdAt, rowTime, effectiveContext))
    val shownLabel = rowTimeValue.shownLabel(dated = effectiveDated)
    val words = rowTimeValue.words()
    RaftText(
        text = shownLabel,
        modifier =
            modifier
                .widthIn(max = 96.dp)
                .testTag(tag)
                .clearAndSetSemantics {
                    contentDescription = words
                    activityReplyTierTimeShown = shownLabel
                },
        style =
            RaftTheme.typography.monoMeta.copy(
                fontSize = 11.sp,
                lineHeight = RaftTheme.typography.callout.lineHeight,
                fontFeatureSettings = "tnum",
            ),
        color = RaftTheme.colors.foregroundHint,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}
