package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import build.raft.app.data.ACTIVITY_REPLY_LINE_COUNT_CAP
import build.raft.app.data.ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY
import build.raft.app.data.ACTIVITY_REPLY_TIERS_FEATURE_FLAG_KEY
import build.raft.app.data.ActivityReplyLayout
import build.raft.app.data.LatestMessageReplies
import build.raft.app.data.LatestMessageReplierRef
import build.raft.app.data.LatestMessageReplierType
import build.raft.app.data.SharedActivitySenderProfile
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.InboxItem
import build.raft.app.data.latestRepliesUnread
import build.raft.app.data.resolveEffectiveActivityReplyLayout
import build.raft.app.data.resolveEffectiveActivityReplyLineFlag
import build.raft.app.data.resolveEffectiveActivityReplyTiersFlag
import build.raft.app.data.shownLatestReplies
import build.raft.app.markdown.RaftMarkdownPreview
import build.raft.app.markdown.markdownToPreview
import build.raft.app.markdown.toAnnotatedString
import build.raft.app.members.rememberRaftJointActor
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.app.resources.*
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius

internal const val ActivityReplyLineTag = "conversation-card-replies"
internal const val ActivityReplyLineRepliersTag = "conversation-card-repliers"
internal const val ActivityReplyLineTextTag = "conversation-card-reply-text"

internal val ActivityReplyLineUnreadKey = SemanticsPropertyKey<Boolean>("ActivityReplyLineUnread")
private var SemanticsPropertyReceiver.activityReplyLineUnread by ActivityReplyLineUnreadKey

internal val ActivityReplyLineCountKey = SemanticsPropertyKey<String>("ActivityReplyLineCount")
private var SemanticsPropertyReceiver.activityReplyLineCount by ActivityReplyLineCountKey

internal val ActivityReplyLineLatestKey = SemanticsPropertyKey<String>("ActivityReplyLineLatest")
private var SemanticsPropertyReceiver.activityReplyLineLatest by ActivityReplyLineLatestKey

internal val ActivityReplyLineLineCountKey = SemanticsPropertyKey<Int>("ActivityReplyLineLineCount")
private var SemanticsPropertyReceiver.activityReplyLineLineCount by ActivityReplyLineLineCountKey

private const val ActivityReplyLineGapInlineId = "activity-reply-line-gap"
private val ActivityReplyLineTopGap = 2.dp
private val ActivityReplyLineMinHeight = 20.dp
private val ActivityReplyLineContentGap = 6.dp
private val ActivityReplyLineFaceSize = 16.dp
private val ActivityReplyLineFaceOverlap = (-4).dp
private val ActivityReplyLineFaceRing = 1.5.dp

/**
 * Read-only evaluation of [ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY] for [serverId] + diagnostics
 * override [registry]. Safe to call in composition (never writes registry state).
 */
internal fun resolveActivityReplyLineFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean =
    resolveEffectiveActivityReplyLineFlag(
        serverFeatureFlags = serverFeatureFlags,
        registry = registry,
        serverId = serverId,
    )

/** Records the diagnostics override decision off composition when diagnostics are entitled. */
internal fun recordActivityReplyLineFlagDecision(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    environmentId: String,
    accountId: String,
    serverId: String,
) {
    val scope =
        DiagnosticFeatureFlagScope(
            environmentId = environmentId.trim().trimEnd('/'),
            accountId = accountId.trim(),
            serverId = serverId.trim(),
        )
    if (!scope.isValidFor(DiagnosticFeatureFlagScopeKind.ServerExact)) return
    if (!registry.snapshot(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isActivityReplyLineEnabled(ServerId(scope.serverId)) == true
    registry.decide(key = ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}

/**
 * Observes [ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY] for [serverId] plus local diagnostics overrides,
 * without triggering any extra network fetch (web `useServerFeatureFlag(..., { prefetch: false })`).
 */
@Composable
internal fun rememberActivityReplyLineFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    environmentId: String,
    accountId: String,
    serverId: String?,
): Boolean {
    val flagRevision = serverFeatureFlags?.snapshotRevision?.collectAsState()?.value ?: 0L
    val overrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY) }
    val overrideRevision by overrideRevisions.collectAsState()
    val normalizedServerId = serverId?.trim().orEmpty()
    LaunchedEffect(serverFeatureFlags, environmentId, accountId, normalizedServerId, flagRevision) {
        if (normalizedServerId.isNotEmpty()) {
            recordActivityReplyLineFlagDecision(
                serverFeatureFlags = serverFeatureFlags,
                registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                environmentId = environmentId,
                accountId = accountId,
                serverId = normalizedServerId,
            )
        }
    }
    return remember(serverFeatureFlags, normalizedServerId, flagRevision, overrideRevision) {
        resolveActivityReplyLineFlag(
            serverFeatureFlags = serverFeatureFlags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            serverId = normalizedServerId,
        )
    }
}

/**
 * Read-only evaluation of [ACTIVITY_REPLY_TIERS_FEATURE_FLAG_KEY] for [serverId] + diagnostics
 * override [registry]. Safe to call in composition (never writes registry state).
 */
internal fun resolveActivityReplyTiersFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean =
    resolveEffectiveActivityReplyTiersFlag(
        serverFeatureFlags = serverFeatureFlags,
        registry = registry,
        serverId = serverId,
    )

/** Records the diagnostics override decision for `activity_reply_tiers_v0` off composition when entitled. */
internal fun recordActivityReplyTiersFlagDecision(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    environmentId: String,
    accountId: String,
    serverId: String,
) {
    val scope =
        DiagnosticFeatureFlagScope(
            environmentId = environmentId.trim().trimEnd('/'),
            accountId = accountId.trim(),
            serverId = serverId.trim(),
        )
    if (!scope.isValidFor(DiagnosticFeatureFlagScopeKind.ServerExact)) return
    if (!registry.snapshot(ACTIVITY_REPLY_TIERS_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isActivityReplyTiersEnabled(ServerId(scope.serverId)) == true
    registry.decide(key = ACTIVITY_REPLY_TIERS_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}

/**
 * Observes both [ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY] and [ACTIVITY_REPLY_TIERS_FEATURE_FLAG_KEY]
 * for [serverId] plus local diagnostics overrides, returning the effective [ActivityReplyLayout]
 * without triggering any extra network fetch (web `useRowLatestReplies` / `activityReplyLayoutOf`).
 */
@Composable
internal fun rememberActivityReplyLayout(
    serverFeatureFlags: SharedServerFeatureFlags?,
    environmentId: String,
    accountId: String,
    serverId: String?,
): ActivityReplyLayout? {
    val flagRevision = serverFeatureFlags?.snapshotRevision?.collectAsState()?.value ?: 0L
    val lineOverrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY) }
    val tiersOverrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(ACTIVITY_REPLY_TIERS_FEATURE_FLAG_KEY) }
    val lineOverrideRevision by lineOverrideRevisions.collectAsState()
    val tiersOverrideRevision by tiersOverrideRevisions.collectAsState()
    val normalizedServerId = serverId?.trim().orEmpty()
    LaunchedEffect(serverFeatureFlags, environmentId, accountId, normalizedServerId, flagRevision) {
        if (normalizedServerId.isNotEmpty()) {
            recordActivityReplyLineFlagDecision(
                serverFeatureFlags = serverFeatureFlags,
                registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                environmentId = environmentId,
                accountId = accountId,
                serverId = normalizedServerId,
            )
            recordActivityReplyTiersFlagDecision(
                serverFeatureFlags = serverFeatureFlags,
                registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                environmentId = environmentId,
                accountId = accountId,
                serverId = normalizedServerId,
            )
        }
    }
    return remember(serverFeatureFlags, normalizedServerId, flagRevision, lineOverrideRevision, tiersOverrideRevision) {
        resolveEffectiveActivityReplyLayout(
            serverFeatureFlags = serverFeatureFlags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            serverId = normalizedServerId,
        )
    }
}

/** One replier face rendered in the Activity reply line's avatar stack. */
@Immutable
internal data class ActivityConversationReplierFace(
    val key: String,
    val avatarIdentity: ActivitySenderAvatarIdentity,
)

/**
 * Projected 1-line reply preview rendered under a channel or DM row's latest message when
 * `activity_reply_line_v0` is enabled (`#wg-mobile-sync:#556`, slock `#19378`/`#19381`/`#19390`/`#19397`).
 */
@Immutable
internal data class ActivityConversationReplyLine(
    val replies: LatestMessageReplies,
    /** Bold count + full-ink line: true only when replies are unread AND the row is not muted. */
    val unread: Boolean,
    val joint: Boolean,
    val repliers: List<ActivityConversationReplierFace>,
    /** Directory-resolved sender display name (takes precedence over wire `senderName`). */
    val directorySenderName: String?,
    val preview: RaftMarkdownPreview?,
    val retracted: Boolean,
    val hiddenForMe: Boolean,
)

/**
 * Formats the latest reply sender prefix matching line 2 (`activityConversationBodyText`) and
 * `botiverse/slock#19381` (`"{name}: "` with ASCII colon + space in every locale including zh/ja).
 * Attachment-only replies (`hasBody == false`) omit the colon and name the sender alone.
 */
internal fun formatActivityReplyLineSenderPrefix(senderName: String, hasBody: Boolean): String =
    if (hasBody) "$senderName: " else senderName

/**
 * Builds the single-line `AnnotatedString` for `"N replies  Sender: text"` so the entire line
 * clamps to one line with an ellipsis (including in narrow <380dp lists, `botiverse/slock#19390`).
 */
internal fun buildActivityReplyLineText(
    countText: String,
    unread: Boolean,
    senderName: String?,
    replyText: AnnotatedString?,
): AnnotatedString =
    buildAnnotatedString {
        withStyle(SpanStyle(fontWeight = if (unread) FontWeight.Bold else FontWeight.SemiBold)) {
            append(countText)
        }
        val cleanSender = senderName?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSender != null || replyText != null) {
            appendInlineContent(ActivityReplyLineGapInlineId, alternateText = " ")
            if (cleanSender != null) {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                    append(formatActivityReplyLineSenderPrefix(cleanSender, hasBody = replyText != null))
                }
            }
            if (replyText != null) {
                append(replyText)
            }
        }
    }

/**
 * Plain-text representation of the latest-reply segment (`"Sender: text"` or `"Sender"` or
 * `"This message was retracted."` / deleted-for-you line) for semantics & test assertions.
 */
internal fun formatActivityReplyLineLatestSegment(
    senderName: String?,
    replyText: String?,
): String {
    val cleanSender = senderName?.trim()?.takeIf { it.isNotEmpty() }
    val cleanBody = replyText?.takeIf { it.isNotEmpty() }
    return buildString {
        if (cleanSender != null) {
            append(formatActivityReplyLineSenderPrefix(cleanSender, hasBody = cleanBody != null))
        }
        if (cleanBody != null) {
            append(cleanBody)
        }
    }
}

/**
 * Projects [LatestMessageReplies] for a channel or DM row into [ActivityConversationReplyLine], or
 * returns null when `activity_reply_line_v0` is OFF, the row is not a channel/DM row, its latest
 * message is deleted-for-me, or it has no replies under its current `lastMessageId`.
 */
internal fun InboxItem.activityConversationReplyLine(
    context: ActivityConversationListContext,
    senderProfiles: Map<String, SharedActivitySenderProfile>,
    muted: Boolean,
    latestHiddenForMe: Boolean,
    dmPeersByPeerId: Map<String, ActivityConversationDmPeer> = context.dmPeersByPeerId,
): ActivityConversationReplyLine? {
    if (context.activityReplyLayout != ActivityReplyLayout.Line) return null
    if (kind != InboxItemKind.Channel && kind != InboxItemKind.DirectMessage) return null
    if (latestHiddenForMe) return null
    val lastId = lastMessageId ?: return null
    val state = context.latestRepliesState
    val shown = shownLatestReplies(this, state.liveByParentMessageId[lastId]) ?: return null
    val joint = channelType.equals("joint", ignoreCase = true) || channelId.value in context.jointChannelIds
    val seenAt = state.seenAtEpochMillisByParentMessageId[shown.parentMessageId]
    val unread = !muted && latestRepliesUnread(shown, seenAt)
    val replyHiddenForMe = shown.latest.messageId in state.hiddenForMeMessageIds
    val repliers =
        shown.repliers.map { ref ->
            ActivityConversationReplierFace(
                key = "${ref.type.wireValue}:${ref.id}",
                avatarIdentity = ref.toReplierAvatarIdentity(context, dmPeersByPeerId, joint),
            )
        }
    val directorySenderName =
        if (replyHiddenForMe) {
            null
        } else {
            resolveReplierDirectoryName(
                senderId = shown.latest.senderId,
                senderType = shown.latest.senderType,
                context = context,
                senderProfiles = senderProfiles,
                dmPeersByPeerId = dmPeersByPeerId,
            )
        }
    val preview =
        if (replyHiddenForMe || shown.latest.retracted) {
            null
        } else {
            shown.latest.preview.trim().takeIf { it.isNotEmpty() }?.let(::markdownToPreview)?.takeIf { it.text.isNotBlank() }
        }
    return ActivityConversationReplyLine(
        replies = shown,
        unread = unread,
        joint = joint,
        repliers = repliers,
        directorySenderName = directorySenderName,
        preview = preview,
        retracted = shown.latest.retracted,
        hiddenForMe = replyHiddenForMe,
    )
}

internal fun LatestMessageReplierRef.toReplierAvatarIdentity(
    context: ActivityConversationListContext,
    dmPeersByPeerId: Map<String, ActivityConversationDmPeer>,
    joint: Boolean,
): ActivitySenderAvatarIdentity {
    if (type == LatestMessageReplierType.ExternalProjection) {
        // External IM bridge author: keep neutral human placeholder (web `humanPlaceholder={true}`).
        return ActivitySenderAvatarIdentity(
            senderKind = MemberKind.Human,
            avatarWireValue = null,
            label = "",
            senderId = null,
            jointSurface = false,
        )
    }
    val avatar =
        when (type) {
            LatestMessageReplierType.Agent ->
                context.liveAgentAvatarsById[id]
                    ?: dmPeersByPeerId[id]?.avatarWireValue
            LatestMessageReplierType.User ->
                dmPeersByPeerId[id]?.avatarWireValue
            LatestMessageReplierType.ExternalProjection -> null
        }
    return ActivitySenderAvatarIdentity(
        senderKind = type.toMemberKind(),
        avatarWireValue = avatar,
        label = "",
        senderId = id,
        jointSurface = joint,
    )
}

internal fun resolveReplierDirectoryName(
    senderId: String,
    senderType: LatestMessageReplierType,
    context: ActivityConversationListContext,
    senderProfiles: Map<String, SharedActivitySenderProfile>,
    dmPeersByPeerId: Map<String, ActivityConversationDmPeer>,
): String? {
    if (senderType == LatestMessageReplierType.ExternalProjection) return null
    val agentName =
        if (senderType == LatestMessageReplierType.Agent) {
            context.liveAgentNamesById[senderId]?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    val profileName = senderProfiles[senderId]?.displayName?.trim()?.takeIf { it.isNotEmpty() }
    val dmPeerName =
        dmPeersByPeerId[senderId]
            ?.displayName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    return agentName ?: profileName ?: dmPeerName
}

/**
 * The 1-line reply preview under a channel or DM row's latest message (`#wg-mobile-sync:#556`,
 * `botiverse/slock#19378`/`#19381`/`#19390`/`#19397`): up to 3 overlapping 16dp replier faces
 * with a 1.5dp canvas outline, `"N replies"` (bold while unread, `"999+"` at the cap), and the
 * latest reply as `"Sender: text"`, always clamped to 1 line with an ellipsis.
 */
@Composable
internal fun ActivityReplyLine(
    replyLine: ActivityConversationReplyLine,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val density = LocalDensity.current
    val replies = replyLine.replies
    val latest = replies.latest
    val jointSenderName =
        activityJointSenderName(
            rememberRaftJointActor(
                memberAvatarResolver = LocalActivityAvatarSource.current.memberAvatarResolver,
                kind = latest.senderType.toMemberKind(),
                memberId = latest.senderId,
                enabled =
                    replyLine.joint &&
                        !replyLine.hiddenForMe &&
                        replyLine.directorySenderName == null &&
                        latest.senderType != LatestMessageReplierType.ExternalProjection,
            )
        )
    val senderName =
        if (replyLine.hiddenForMe) {
            null
        } else {
            replyLine.directorySenderName ?: jointSenderName ?: latest.senderName
        }
    val countText =
        when {
            replies.count >= ACTIVITY_REPLY_LINE_COUNT_CAP ->
                stringResource(Res.string.thread_inline_reply_count_capped, ACTIVITY_REPLY_LINE_COUNT_CAP - 1)
            replies.count == 1 ->
                stringResource(Res.string.thread_inline_reply_count_one)
            else ->
                stringResource(Res.string.thread_inline_reply_count_many, replies.count)
        }
    val hiddenForMeText = if (replyLine.hiddenForMe) stringResource(Res.string.message_hidden_placeholder) else null
    val retractedText = if (!replyLine.hiddenForMe && replyLine.retracted) stringResource(Res.string.message_delegated_retracted) else null
    val replyBody: AnnotatedString? =
        when {
            hiddenForMeText != null -> AnnotatedString(hiddenForMeText)
            retractedText != null -> AnnotatedString(retractedText)
            replyLine.preview != null -> replyLine.preview.toAnnotatedString()
            else -> null
        }
    val lineText =
        remember(countText, replyLine.unread, senderName, replyBody) {
            buildActivityReplyLineText(
                countText = countText,
                unread = replyLine.unread,
                senderName = senderName,
                replyText = replyBody,
            )
        }
    val latestSegment =
        remember(senderName, replyBody) {
            formatActivityReplyLineLatestSegment(senderName = senderName, replyText = replyBody?.text)
        }
    val inlineGapContent =
        remember(density) {
            val gapWidth = with(density) { ActivityReplyLineContentGap.toSp() }
            val gapHeight = with(density) { 1.dp.toSp() }
            mapOf(
                ActivityReplyLineGapInlineId to
                    InlineTextContent(
                        Placeholder(gapWidth, gapHeight, PlaceholderVerticalAlign.TextCenter)
                    ) {
                        Box(Modifier.size(ActivityReplyLineContentGap, 1.dp))
                    }
            )
        }
    var laidOutLineCount by remember(lineText) { mutableIntStateOf(0) }
    val ringColor = colors.layerCanvas
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(top = ActivityReplyLineTopGap)
                .heightIn(min = ActivityReplyLineMinHeight)
                .testTag(ActivityReplyLineTag)
                .semantics {
                    activityReplyLineUnread = replyLine.unread
                    activityReplyLineCount = countText
                    activityReplyLineLatest = latestSegment
                    if (laidOutLineCount > 0) activityReplyLineLineCount = laidOutLineCount
                },
        horizontalArrangement = Arrangement.spacedBy(ActivityReplyLineContentGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (replyLine.repliers.isNotEmpty()) {
            Row(
                modifier = Modifier.testTag(ActivityReplyLineRepliersTag).clearAndSetSemantics {},
                horizontalArrangement = Arrangement.spacedBy(ActivityReplyLineFaceOverlap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                replyLine.repliers.forEach { replier ->
                    Box(
                        modifier =
                            Modifier.drawBehind {
                                val outset = ActivityReplyLineFaceRing.toPx()
                                val corner = RaftRadius.Sticker.toPx() + outset
                                drawRoundRect(
                                    color = ringColor,
                                    topLeft = Offset(-outset, -outset),
                                    size = Size(size.width + outset * 2f, size.height + outset * 2f),
                                    cornerRadius = CornerRadius(corner, corner),
                                )
                            }
                    ) {
                        ActivityMemberFace(
                            identity = replier.avatarIdentity,
                            avatarSize = ActivityReplyLineFaceSize,
                        )
                    }
                }
            }
        }
        RaftText(
            text = lineText,
            modifier = Modifier.weight(1f).testTag(ActivityReplyLineTextTag),
            style = typography.footnote.copy(lineHeight = typography.callout.lineHeight),
            color = if (replyLine.unread) colors.foreground else colors.foregroundMuted,
            inlineContent = inlineGapContent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result -> laidOutLineCount = result.lineCount },
        )
    }
}
