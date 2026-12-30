package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import build.raft.app.data.ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY
import build.raft.app.data.ActivityObjectEventVerb
import build.raft.app.data.ActivityObjectRow
import build.raft.app.data.ArtifactKind
import build.raft.app.data.InboxItem
import build.raft.app.data.SharedActivitySenderProfile
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.activityArtifactCommentExcerpt
import build.raft.app.data.activityItemSortTimestamp
import build.raft.app.data.countedReviewCommentsOrNull
import build.raft.app.data.eventVerb
import build.raft.app.data.resolveEffectiveActivityArtifactTreeFlag
import build.raft.app.markdown.lucideIcon
import build.raft.app.markdown.markdownToPreview
import build.raft.app.markdown.toAnnotatedString
import build.raft.app.members.rememberRaftJointActor
import build.raft.app.model.MemberKind
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftPointerHover
import build.raft.designsystem.components.raftStateOverlay
import build.raft.designsystem.components.rememberRaftInteractionSource
import build.raft.designsystem.components.rememberRaftStateOverlay
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import org.jetbrains.compose.resources.stringResource

internal const val ActivityArtifactTiersTag = "activity-artifact-tiers"
internal const val ActivityArtifactTiersMoreTag = "activity-artifact-tiers-more"
internal const val ActivityArtifactTierTimeTag = "activity-artifact-tier-time"

private val ActivityArtifactTierShape = RoundedCornerShape(RaftRadius.Chip)
private val ActivityArtifactIconSize = 14.dp
private val ActivityArtifactIconGap = 4.dp
private const val ActivityArtifactTitleBudgetSample = "0000000000000000"

/**
 * Read-only evaluation of [ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY] for [serverId] + diagnostics
 * override [registry]. Safe to call in composition.
 */
internal fun resolveActivityArtifactTreeFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean =
    resolveEffectiveActivityArtifactTreeFlag(
        serverFeatureFlags = serverFeatureFlags,
        registry = registry,
        serverId = serverId,
    )

/** Records the diagnostics override decision off composition when diagnostics are entitled. */
internal fun recordActivityArtifactTreeFlagDecision(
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
    if (!registry.snapshot(ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isActivityArtifactTreeEnabled(ServerId(scope.serverId)) == true
    registry.decide(key = ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}

/**
 * Observes [ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY] for [serverId] plus local diagnostics overrides
 * without triggering any extra network fetch.
 */
@Composable
internal fun rememberActivityArtifactTreeFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    environmentId: String,
    accountId: String,
    serverId: String?,
): Boolean {
    val flagRevision = serverFeatureFlags?.snapshotRevision?.collectAsState()?.value ?: 0L
    val overrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY) }
    val overrideRevision by overrideRevisions.collectAsState()
    val normalizedServerId = serverId?.trim().orEmpty()
    LaunchedEffect(serverFeatureFlags, environmentId, accountId, normalizedServerId, flagRevision) {
        if (normalizedServerId.isNotEmpty()) {
            recordActivityArtifactTreeFlagDecision(
                serverFeatureFlags = serverFeatureFlags,
                registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                environmentId = environmentId,
                accountId = accountId,
                serverId = normalizedServerId,
            )
        }
    }
    return remember(serverFeatureFlags, normalizedServerId, flagRevision, overrideRevision) {
        resolveActivityArtifactTreeFlag(
            serverFeatureFlags = serverFeatureFlags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            serverId = normalizedServerId,
        )
    }
}

/** Who sent the parent row's latest message (or DM peer on a header-only row), for actor-name omission. */
internal data class ArtifactTierParentSender(
    val id: String?,
    val name: String?,
)

internal fun artifactTierShouldOmitActorName(
    actorId: String?,
    actorName: String?,
    parentSender: ArtifactTierParentSender?,
): Boolean {
    if (parentSender == null) return false
    val cleanActorId = actorId?.trim().orEmpty()
    val cleanParentId = parentSender.id?.trim().orEmpty()
    if (cleanActorId.isNotEmpty() && cleanParentId.isNotEmpty()) {
        return cleanActorId == cleanParentId
    }
    val cleanActorName = actorName?.trim()?.lowercase().orEmpty()
    val cleanParentName = parentSender.name?.trim()?.lowercase().orEmpty()
    return cleanActorName.isNotEmpty() && cleanParentName.isNotEmpty() && cleanActorName == cleanParentName
}

/**
 * Pixel width allocation for a single-line Artifact child tier with a comment excerpt, implementing
 * Kirby's `raft-design#1751` / Remy's `slock#20337` rule (`basis-[min(16ch,50%)]` title floor):
 * - Both fit: both take their intrinsic widths (no gap after a short title).
 * - Long title + short comment: comment takes its full width, title takes the rest.
 * - Short title + long comment: title takes its intrinsic width, comment takes the rest.
 * - Both long: title shrinks to `min(titleMinBudgetPx, availablePx / 2)` (~16 Latin / 8 CJK chars),
 *   and comment takes all remaining width and ends in an ellipsis.
 */
internal data class ArtifactCommentLineWidths(
    val titleMaxPx: Int,
    val commentMaxPx: Int,
)

internal fun allocateArtifactCommentLineWidths(
    availablePx: Int,
    titleIntrinsicPx: Int,
    commentIntrinsicPx: Int,
    titleMinBudgetPx: Int,
): ArtifactCommentLineWidths {
    val budget = availablePx.coerceAtLeast(0)
    val titleWant = titleIntrinsicPx.coerceAtLeast(0)
    val commentWant = commentIntrinsicPx.coerceAtLeast(0)
    if (titleWant + commentWant <= budget) {
        return ArtifactCommentLineWidths(titleMaxPx = titleWant, commentMaxPx = commentWant)
    }
    val titleFloor = minOf(minOf(titleMinBudgetPx.coerceAtLeast(0), budget / 2), titleWant)
    return if (commentWant <= budget - titleFloor) {
        val titleRoom = (budget - commentWant).coerceIn(0, titleWant)
        ArtifactCommentLineWidths(titleMaxPx = titleRoom, commentMaxPx = commentWant)
    } else {
        ArtifactCommentLineWidths(titleMaxPx = titleFloor, commentMaxPx = (budget - titleFloor).coerceAtLeast(0))
    }
}

private data class ArtifactCompactTierCopy(
    val title: String,
    val shortEvent: String?,
    val commentActor: String?,
    val commentBody: AnnotatedString?,
    val plainEvent: String,
)

@Composable
private fun rememberArtifactCompactTierCopy(
    item: InboxItem,
    row: ActivityObjectRow,
    actorName: String?,
    omitActorName: Boolean,
): ArtifactCompactTierCopy {
    val title = row.title?.trim()?.takeIf { it.isNotEmpty() } ?: stringResource(Res.string.artifacts_activity_untitled)
    val resolvedName = actorName?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.artifacts_activity_someone)
    val excerpt = remember(item) { item.activityArtifactCommentExcerpt() }
    if (excerpt != null) {
        val imagesOnly =
            if (excerpt.text.isEmpty() && excerpt.imagesCount > 0) {
                if (excerpt.imagesCount == 1) {
                    stringResource(Res.string.artifacts_activity_images_one)
                } else {
                    stringResource(Res.string.artifacts_activity_images_many, excerpt.imagesCount)
                }
            } else {
                null
            }
        val bodyAnnotated =
            remember(imagesOnly, excerpt.text) {
                if (imagesOnly != null) {
                    AnnotatedString(imagesOnly)
                } else {
                    markdownToPreview(excerpt.text).toAnnotatedString()
                }
            }
        val shownActor = if (omitActorName) null else resolvedName
        val plainEvent = if (shownActor != null) "$shownActor: ${bodyAnnotated.text}" else bodyAnnotated.text
        return ArtifactCompactTierCopy(
            title = title,
            shortEvent = null,
            commentActor = shownActor,
            commentBody = bodyAnnotated,
            plainEvent = plainEvent,
        )
    }

    val reviewComments = row.countedReviewCommentsOrNull()
    val (verb, version) = remember(row) { row.eventVerb() }
    val shortEvent =
        if (omitActorName) {
            if (reviewComments != null) {
                if (row.reason == "mentioned") {
                    if (reviewComments == 1) {
                        stringResource(Res.string.artifacts_activity_compact_mentioned_you_in_review_one)
                    } else {
                        stringResource(Res.string.artifacts_activity_compact_mentioned_you_in_review_many, reviewComments)
                    }
                } else {
                    if (reviewComments == 1) {
                        stringResource(Res.string.artifacts_activity_compact_reviewed_one)
                    } else {
                        stringResource(Res.string.artifacts_activity_compact_reviewed_many, reviewComments)
                    }
                }
            } else {
                when (verb) {
                    ActivityObjectEventVerb.MentionedYou -> stringResource(Res.string.artifacts_activity_compact_mentioned_you)
                    ActivityObjectEventVerb.Commented -> stringResource(Res.string.artifacts_activity_compact_commented)
                    ActivityObjectEventVerb.EditedComment -> stringResource(Res.string.artifacts_activity_compact_edited_comment)
                    ActivityObjectEventVerb.Settled -> stringResource(Res.string.artifacts_activity_compact_settled)
                    ActivityObjectEventVerb.Unsettled -> stringResource(Res.string.artifacts_activity_compact_unsettled)
                    ActivityObjectEventVerb.PublishedVersionSinceSettled,
                    ActivityObjectEventVerb.PublishedVersion ->
                        if (version != null) {
                            stringResource(Res.string.artifacts_activity_compact_published_version, version)
                        } else {
                            stringResource(Res.string.artifacts_activity_compact_published)
                        }
                    ActivityObjectEventVerb.Published -> stringResource(Res.string.artifacts_activity_compact_published)
                    ActivityObjectEventVerb.Updated -> stringResource(Res.string.artifacts_activity_compact_updated)
                }
            }
        } else {
            if (reviewComments != null) {
                if (row.reason == "mentioned") {
                    if (reviewComments == 1) {
                        stringResource(Res.string.artifacts_activity_mentioned_you_in_review_one, resolvedName)
                    } else {
                        stringResource(Res.string.artifacts_activity_mentioned_you_in_review_many, resolvedName, reviewComments)
                    }
                } else {
                    if (reviewComments == 1) {
                        stringResource(Res.string.artifacts_activity_reviewed_one, resolvedName)
                    } else {
                        stringResource(Res.string.artifacts_activity_reviewed_many, resolvedName, reviewComments)
                    }
                }
            } else {
                when (verb) {
                    ActivityObjectEventVerb.MentionedYou -> stringResource(Res.string.artifacts_activity_mentioned_you, resolvedName)
                    ActivityObjectEventVerb.Commented -> stringResource(Res.string.artifacts_activity_commented, resolvedName)
                    ActivityObjectEventVerb.EditedComment -> stringResource(Res.string.artifacts_activity_edited_comment, resolvedName)
                    ActivityObjectEventVerb.Settled -> stringResource(Res.string.artifacts_activity_settled, resolvedName)
                    ActivityObjectEventVerb.Unsettled -> stringResource(Res.string.artifacts_activity_unsettled, resolvedName)
                    ActivityObjectEventVerb.PublishedVersionSinceSettled,
                    ActivityObjectEventVerb.PublishedVersion ->
                        if (version != null) {
                            stringResource(Res.string.artifacts_activity_published_version, resolvedName, version)
                        } else {
                            stringResource(Res.string.artifacts_activity_published, resolvedName)
                        }
                    ActivityObjectEventVerb.Published -> stringResource(Res.string.artifacts_activity_published, resolvedName)
                    ActivityObjectEventVerb.Updated -> stringResource(Res.string.artifacts_activity_updated, resolvedName)
                }
            }
        }
    return ArtifactCompactTierCopy(
        title = title,
        shortEvent = shortEvent,
        commentActor = null,
        commentBody = null,
        plainEvent = shortEvent,
    )
}

/**
 * Child Artifact lines attached under a conversation row or header-only `ArtifactHome` row
 * (`activity_artifact_tree_v0`, `botiverse/slock#20319` + `#20337`, `raft-design#1747`/`#1751`).
 *
 * [artifacts] must be sorted oldest -> newest so `artifacts.last()` is always the newest item at
 * the bottom. When 2+ Artifacts are present, collapsed state shows `"N more Artifacts updated"` +
 * the newest Artifact; tapping expands the older ones in-place between the `"Hide the other N
 * Artifacts"` button and the newest Artifact.
 */
/**
 * Whether the `"N more Artifacts updated"` / `"Hide the other N Artifacts"` summary line runs a
 * vertical tree-guide bar past itself (web `ActivityArtifactTiers.tsx`): only when the newest
 * Artifact below is guided AND (collapsed OR every expanded older Artifact above it is guided), so
 * mixed unlinked/linked expansions never draw a split or dangling bar.
 */
internal fun activityArtifactMorePassesGuide(
    hiddenCount: Int,
    expanded: Boolean,
    newestGuided: Boolean,
    olderAllGuided: Boolean,
): Boolean = hiddenCount > 0 && newestGuided && (!expanded || olderAllGuided)

@Composable
internal fun ActivityArtifactTiers(
    artifacts: List<InboxItem>,
    allowGuide: Boolean,
    linkedIds: Set<String> = emptySet(),
    guideStartsFromReplies: Boolean,
    parentSender: ArtifactTierParentSender?,
    selectedArtifactKey: String?,
    senderProfiles: Map<String, SharedActivitySenderProfile>,
    jointChannelIds: Set<String>,
    timeContext: RaftTimeContext?,
    dated: Boolean = false,
    rowTime: String? = null,
    muted: Boolean = false,
    captureMenuAnchor: Boolean = true,
    onOpenArtifact: (InboxItem) -> Unit,
    onOpenArtifactMenu: (InboxItem, RaftPopoverAnchor) -> Unit,
    inlineMarks: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (artifacts.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(artifacts.size) {
        if (artifacts.size <= 1 && expanded) expanded = false
    }
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val hiddenCount = (artifacts.size - 1).coerceAtLeast(0)
    val newest = artifacts.last()
    val older = if (expanded && hiddenCount > 0) artifacts.dropLast(1) else emptyList()
    val shownList = if (older.isEmpty()) listOf(newest) else older + newest
    val guidedFlags =
        remember(shownList, allowGuide, linkedIds) {
            shownList.map { art ->
                allowGuide && (art.activityObject?.objectId?.let { it in linkedIds } == true)
            }
        }
    val newestGuided = guidedFlags.lastOrNull() == true
    val olderAllGuided = older.isNotEmpty() && guidedFlags.dropLast(1).all { it }
    val morePassGuide =
        activityArtifactMorePassesGuide(
            hiddenCount = hiddenCount,
            expanded = expanded,
            newestGuided = newestGuided,
            olderAllGuided = olderAllGuided,
        )
    val moreLabel =
        if (hiddenCount == 0) {
            null
        } else if (expanded) {
            if (hiddenCount == 1) {
                stringResource(Res.string.activity_artifact_tiers_hide_one)
            } else {
                stringResource(Res.string.activity_artifact_tiers_hide_many, hiddenCount)
            }
        } else {
            if (hiddenCount == 1) {
                stringResource(Res.string.activity_artifact_tiers_more_one)
            } else {
                stringResource(Res.string.activity_artifact_tiers_more_many, hiddenCount)
            }
        }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(top = if (guideStartsFromReplies) 0.dp else 2.dp)
                .testTag(ActivityArtifactTiersTag),
    ) {
        if (moreLabel != null) {
            val toggleModifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = ActivityReplyTierMinHeight)
                    .then(
                        if (morePassGuide) {
                            Modifier
                                .padding(start = ActivityReplyTiersStartInset)
                                .drawActivityTreeVerticalPass(
                                    color = colors.lineSeam,
                                    isFirst = !guideStartsFromReplies,
                                )
                                .padding(start = ActivityReplyTierContentStartPad)
                        } else {
                            Modifier
                        }
                    )
                    .clip(ActivityArtifactTierShape)
                    .raftClickable(
                        onClick = { expanded = !expanded },
                        shape = ActivityArtifactTierShape,
                        role = Role.Button,
                        tier = RaftHoverTier.Subtle,
                    )
                    .semantics {
                        stateDescription = if (expanded) "expanded" else "collapsed"
                    }
                    .testTag(ActivityArtifactTiersMoreTag)
            Row(
                modifier = toggleModifier,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftText(
                    text = moreLabel,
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

        shownList.forEachIndexed { index, art ->
            val isGuided = guidedFlags[index]
            val isNewest = index == shownList.lastIndex
            val startsFresh =
                if (index == 0) {
                    !guideStartsFromReplies && !morePassGuide
                } else {
                    !guidedFlags[index - 1]
                }
            val endsRun = index == shownList.lastIndex || !guidedFlags[index + 1]
            ActivityArtifactTierRow(
                item = art,
                guided = isGuided,
                isFirstGuided = isGuided && startsFresh,
                isLastGuided = isGuided && endsRun,
                parentSender = parentSender,
                selected = selectedArtifactKey != null && selectedArtifactKey == art.key,
                senderProfiles = senderProfiles,
                jointChannelIds = jointChannelIds,
                timeContext = timeContext,
                dated = dated,
                rowTime = rowTime,
                muted = muted,
                captureMenuAnchor = captureMenuAnchor,
                onOpen = { onOpenArtifact(art) },
                onOpenMenu = { anchor -> onOpenArtifactMenu(art, anchor) },
                inlineMarks = if (isNewest) inlineMarks else null,
            )
        }
    }
}

@Composable
private fun ActivityArtifactTierRow(
    item: InboxItem,
    guided: Boolean,
    isFirstGuided: Boolean,
    isLastGuided: Boolean,
    parentSender: ArtifactTierParentSender?,
    selected: Boolean,
    senderProfiles: Map<String, SharedActivitySenderProfile>,
    jointChannelIds: Set<String>,
    timeContext: RaftTimeContext?,
    dated: Boolean,
    rowTime: String?,
    muted: Boolean,
    captureMenuAnchor: Boolean,
    onOpen: () -> Unit,
    onOpenMenu: (RaftPopoverAnchor) -> Unit,
    inlineMarks: (@Composable () -> Unit)?,
) {
    val row = item.activityObject ?: return
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val excerpt = remember(item) { item.activityArtifactCommentExcerpt() }
    val actorId = excerpt?.authorId ?: row.actorId.takeIf { it.isNotBlank() }
    val actorType = excerpt?.authorType ?: row.actorType
    val wireActorName = excerpt?.authorName ?: row.actorName
    val localActorName = actorId?.let { senderProfiles[it]?.displayName?.takeIf { n -> n.isNotBlank() } }
    val actorKind = if (actorType == "agent") MemberKind.Agent else MemberKind.Human
    val jointSurface = row.homeChannelId?.let { it in jointChannelIds } == true
    val jointActor =
        rememberRaftJointActor(
            memberAvatarResolver = LocalActivityAvatarSource.current.memberAvatarResolver,
            kind = actorKind,
            memberId = actorId,
            enabled = jointSurface && localActorName == null && actorId != null,
        )
    val actorName = localActorName ?: activityJointSenderName(jointActor) ?: wireActorName?.takeIf { it.isNotBlank() }
    val omitActorName =
        remember(actorId, actorName, wireActorName, parentSender) {
            artifactTierShouldOmitActorName(actorId, actorName ?: wireActorName, parentSender)
        }
    val copy =
        rememberArtifactCompactTierCopy(
            item = item,
            row = row,
            actorName = actorName,
            omitActorName = omitActorName,
        )
    val unread = !muted && item.unreadCount > 0
    val itemTime = activityItemSortTimestamp(item)
    val effectiveContext = currentRaftTimeContext(timeContext)
    val parsedTime = activityRowTime(itemTime, effectiveContext)
    val timeWords = parsedTime?.words()
    val a11yLabel =
        if (timeWords != null && inlineMarks == null) {
            if (unread) {
                stringResource(Res.string.activity_artifact_tiers_a11y_unread, copy.title, copy.plainEvent, timeWords)
            } else {
                stringResource(Res.string.activity_artifact_tiers_a11y_read, copy.title, copy.plainEvent, timeWords)
            }
        } else {
            if (unread) {
                stringResource(Res.string.activity_artifact_tiers_a11y_unread_no_time, copy.title, copy.plainEvent)
            } else {
                stringResource(Res.string.activity_artifact_tiers_a11y_read_no_time, copy.title, copy.plainEvent)
            }
        }

    var pressed by remember(item.key) { mutableStateOf(false) }
    val hoverSource = rememberRaftInteractionSource()
    val hover =
        rememberRaftStateOverlay(
            hoverSource,
            RaftHoverTier.Cell,
            selected = selected || pressed,
        )

    val textColor = if (unread) colors.foreground else colors.foregroundMuted
    val titleStyle =
        typography.footnote.copy(
            lineHeight = typography.callout.lineHeight,
            fontWeight = if (unread) FontWeight.Bold else FontWeight.SemiBold,
        )
    val eventStyle = typography.footnote.copy(lineHeight = typography.callout.lineHeight)
    val iconColor = if (unread) colors.foreground else colors.foregroundMuted

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = ActivityReplyTierMinHeight)
                .then(
                    if (guided) {
                        Modifier
                            .padding(start = ActivityReplyTiersStartInset)
                            .drawActivityTreeGuide(
                                color = colors.lineSeam,
                                isFirst = isFirstGuided,
                                isLast = isLastGuided,
                                continueBelow = false,
                            )
                            .padding(start = ActivityReplyTierContentStartPad)
                    } else {
                        Modifier
                    }
                ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = ActivityReplyTierMinHeight)
                    .then(
                        when {
                            selected -> Modifier.background(colors.infoSoft, ActivityArtifactTierShape)
                            pressed -> Modifier.background(colors.fillMedium, ActivityArtifactTierShape)
                            else -> Modifier
                        }
                    )
                    .raftStateOverlay(hover, ActivityArtifactTierShape)
                    .raftPointerHover(hoverSource)
                    .activityRowGestures(
                        gestureKey = "artifact-tier:${item.key}",
                        captureMenuAnchor = captureMenuAnchor,
                        onClick = onOpen,
                        onOpenMenu = onOpenMenu,
                        onPressedChange = { down -> pressed = down },
                    )
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        contentDescription = a11yLabel
                    }
                    .padding(horizontal = 2.dp)
                    .testTag("activity-artifact-tier-${row.objectId}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftLucideIcon(
                name = ArtifactKind.fromWire(row.artifactKind).lucideIcon(),
                modifier = Modifier.padding(end = ActivityArtifactIconGap).size(ActivityArtifactIconSize),
                color = raftArgbHex(iconColor),
            )
            if (copy.commentBody != null) {
                ArtifactCommentRatioLine(
                    title = copy.title,
                    commentActor = copy.commentActor,
                    commentBody = copy.commentBody,
                    titleStyle = titleStyle,
                    eventStyle = eventStyle,
                    textColor = textColor,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = copy.title,
                        modifier = Modifier.weight(1f, fill = false),
                        style = titleStyle,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!copy.shortEvent.isNullOrEmpty()) {
                        RaftText(
                            text = " · ${copy.shortEvent}",
                            style = eventStyle,
                            color = textColor,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
            if (inlineMarks != null) {
                Box(modifier = Modifier.padding(start = ActivityReplyTierTimeGap)) {
                    inlineMarks()
                }
            } else if (itemTime.isNotBlank()) {
                ActivityReplyTierTime(
                    createdAt = itemTime,
                    timeContext = timeContext,
                    dated = dated,
                    rowTime = rowTime,
                    tag = ActivityArtifactTierTimeTag,
                    modifier = Modifier.padding(start = ActivityReplyTierTimeGap),
                )
            }
        }
    }
}

/**
 * Single-line `title · [Actor: ]comment` layout applying Kirby's `raft-design#1751` / `slock#20337`
 * truncation ratio via [allocateArtifactCommentLineWidths].
 */
@Composable
private fun ArtifactCommentRatioLine(
    title: String,
    commentActor: String?,
    commentBody: AnnotatedString,
    titleStyle: TextStyle,
    eventStyle: TextStyle,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val commentText =
        remember(commentActor, commentBody) {
            buildAnnotatedString {
                if (!commentActor.isNullOrBlank()) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) {
                        append("$commentActor: ")
                    }
                }
                append(commentBody)
            }
        }
    val titleMinBudgetPx =
        remember(textMeasurer, titleStyle) {
            textMeasurer.measure(
                text = AnnotatedString(ActivityArtifactTitleBudgetSample),
                style = titleStyle,
                maxLines = 1,
                softWrap = false,
            ).size.width
        }
    SubcomposeLayout(modifier = modifier) { constraints ->
        val totalWidth = constraints.maxWidth
        val sepPlaceable =
            subcompose("sep") {
                RaftText(
                    text = " · ",
                    style = eventStyle,
                    color = textColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }.first().measure(Constraints(maxWidth = totalWidth))

        val titleIntrinsic =
            textMeasurer.measure(
                text = AnnotatedString(title),
                style = titleStyle,
                maxLines = 1,
                softWrap = false,
            ).size.width
        val commentIntrinsic =
            textMeasurer.measure(
                text = commentText,
                style = eventStyle,
                maxLines = 1,
                softWrap = false,
            ).size.width

        val available = (totalWidth - sepPlaceable.width).coerceAtLeast(0)
        val widths =
            allocateArtifactCommentLineWidths(
                availablePx = available,
                titleIntrinsicPx = titleIntrinsic,
                commentIntrinsicPx = commentIntrinsic,
                titleMinBudgetPx = titleMinBudgetPx,
            )

        val titlePlaceable =
            subcompose("title") {
                RaftText(
                    text = title,
                    style = titleStyle,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }.first().measure(Constraints(maxWidth = widths.titleMaxPx))

        val commentPlaceable =
            subcompose("comment") {
                RaftText(
                    text = commentText,
                    style = eventStyle,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }.first().measure(Constraints(maxWidth = widths.commentMaxPx))

        val height = maxOf(titlePlaceable.height, sepPlaceable.height, commentPlaceable.height)
        val usedWidth = (titlePlaceable.width + sepPlaceable.width + commentPlaceable.width).coerceAtMost(totalWidth)
        layout(usedWidth, height) {
            var x = 0
            titlePlaceable.placeRelative(x, (height - titlePlaceable.height) / 2)
            x += titlePlaceable.width
            sepPlaceable.placeRelative(x, (height - sepPlaceable.height) / 2)
            x += sepPlaceable.width
            commentPlaceable.placeRelative(x, (height - commentPlaceable.height) / 2)
        }
    }
}
