package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.ChannelWorkingPlace
import build.raft.app.data.ChannelWorkingRow
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.markdown.markdownToUnformattedPreviewTextOrNull
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.rememberRaftMemberAvatarResolver
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.TaskSummary
import build.raft.app.model.avatarWireValueForRenderedAvatar
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftTaskCompactAssignee
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.raftSlot
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/** Test tags for the Channel Tasks **Working** tab (`channel_working_now_v0`, `botiverse/slock#20276`). */
internal object ChannelWorkingNowTags {
    const val List = "channel-working-now-list"
    const val Row = "channel-working-now-row"
    const val Leading = "channel-working-now-leading"
    const val Title = "channel-working-now-title"
    const val Agent = "channel-working-now-agent"
    const val Time = "channel-working-now-time"
    const val Empty = "channel-working-now-empty"
    const val Error = "channel-working-now-error"
}

/**
 * Normalizes a working thread's raw first-message text to a single-line plain preview:
 * applies card fallback (`messageNotificationText`), strips quote-reply prefixes
 * (`extractQuoteReplyPreviewText`), and renders unformatted inline Markdown via
 * [markdownToUnformattedPreviewTextOrNull] (matching web
 * `<InlineMarkdownPreview markdown={extractQuoteReplyPreviewText(messageCardFallbackText(title))} unformatted />`),
 * returning `null` when no visible characters remain so callers fall back to localized `"Thread"`.
 */
internal fun channelWorkingThreadPreviewText(rawTitle: String?): String? {
    val trimmed = rawTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return markdownToUnformattedPreviewTextOrNull(trimmed)?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * Flat compact list of agents currently working in this channel (`#wg-task-v2:#47`,
 * `botiverse/slock#20276`, `raft-design#1746`): one row per agent, longest at it first, hairline
 * dividers, no status group headings. Tapping a row opens its task or thread.
 */
@Composable
internal fun ChannelWorkingNowList(
    rows: List<ChannelWorkingRow>,
    tasksById: Map<String, TaskSummary>,
    membersById: Map<String, MemberProfile>,
    narrow: Boolean,
    surfaceInset: Dp,
    bottomContentPadding: Dp,
    serverId: String?,
    timeContext: RaftTimeContext?,
    memberAvatarResolver: RaftMemberAvatarResolver?,
    agentStatusResolver: RaftAgentStatusResolver?,
    onOpenTask: (taskId: String, task: TaskSummary?) -> Unit,
    onOpenThread: (parentMessageId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val membersStore =
        if (memberAvatarResolver == null || agentStatusResolver == null) {
            remember { RaftSharedStoreRegistry.currentOrNull()?.serverMembersStore }
        } else {
            null
        }
    val resolvedAvatarResolver =
        memberAvatarResolver ?: rememberRaftMemberAvatarResolver(cleanServerId, membersStore)
    val resolvedAgentStatusResolver =
        agentStatusResolver ?: remember(membersStore, cleanServerId) {
            raftScopedAgentStatusResolver(membersStore, cleanServerId)
        }

    val distinctRows = remember(rows) { rows.distinctBy { it.agentId } }
    LazyColumn(
        modifier =
            modifier
                .fillMaxSize()
                .raftSafeAreaHorizontalPadding()
                .raftDismissKeyboardOnScroll()
                .testTag(ChannelWorkingNowTags.List),
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomContentPadding),
    ) {
        items(
            count = distinctRows.size,
            key = { index -> "working-now-${distinctRows[index].agentId}" },
        ) { index ->
            val row = distinctRows[index]
            val task = (row.place as? ChannelWorkingPlace.Task)?.let { tasksById[it.taskId] }
            val member =
                membersById[row.agentId]
                    ?: cleanServerId?.let { sid ->
                        membersStore?.currentMemberProfile(ServerId(sid), row.agentId)
                    }
            ChannelWorkingNowRow(
                row = row,
                task = task,
                member = member,
                narrow = narrow,
                firstInGroup = index == 0,
                lastInGroup = index == distinctRows.lastIndex,
                surfaceInset = surfaceInset,
                serverId = cleanServerId,
                timeContext = timeContext,
                memberAvatarResolver = resolvedAvatarResolver,
                agentStatusResolver = resolvedAgentStatusResolver,
                onClick = {
                    when (val place = row.place) {
                        is ChannelWorkingPlace.Task -> onOpenTask(place.taskId, task)
                        is ChannelWorkingPlace.Thread -> onOpenThread(place.parentMessageId)
                    }
                },
            )
        }
    }
}

@Composable
private fun ChannelWorkingNowRow(
    row: ChannelWorkingRow,
    task: TaskSummary?,
    member: MemberProfile?,
    narrow: Boolean,
    firstInGroup: Boolean,
    lastInGroup: Boolean,
    surfaceInset: Dp,
    serverId: String?,
    timeContext: RaftTimeContext?,
    memberAvatarResolver: RaftMemberAvatarResolver,
    agentStatusResolver: RaftAgentStatusResolver,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val density = LocalDensity.current
    val calloutLineHeightPx = with(density) { typography.callout.lineHeight.roundToPx() }
    val minHeightPx = with(density) { RaftTheme.sizes.controlHeight.roundToPx() }

    val place = row.place
    val leadingTaskNumber =
        if (place is ChannelWorkingPlace.Task) {
            task?.taskNumber?.let { "#$it" }
        } else {
            null
        }
    val hasLeadingRef = place is ChannelWorkingPlace.Thread || leadingTaskNumber != null
    val titleText =
        when (place) {
            is ChannelWorkingPlace.Task ->
                task?.tasksMeaningfulDisplayTitle()?.takeIf { it.isNotBlank() }
                    ?: stringResource(Res.string.tasks_side_panel_working_task)
            is ChannelWorkingPlace.Thread ->
                remember(place.title) { channelWorkingThreadPreviewText(place.title) }
                    ?: stringResource(Res.string.thread_reply_title)
        }
    val agentName =
        member?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: member?.handle?.trim()?.takeIf { it.isNotEmpty() }
            ?: ""
    val agentStatus = rememberRaftAgentStatusIndicatorState(agentStatusResolver, row.agentId)
    val avatarSize = RaftAvatarSize.Xs.edge
    val effectiveTimeContext = currentRaftTimeContext(timeContext)
    val elapsedLabel =
        row.since.takeIf { it.isNotBlank() }
            ?.let { raftElapsedRelativeTimestampLabel(it, effectiveTimeContext).takeIf { label -> label.isNotBlank() } }
    val spokenTimeLabel =
        row.since.takeIf { it.isNotBlank() }
            ?.let { raftShortRelativeTimestampLabel(it, effectiveTimeContext).takeIf { label -> label.isNotBlank() } }

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .raftSlot("channel-working-now-row"),
    ) {
        SharedTasksCompactRowLayout(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(ChannelWorkingNowTags.Row)
                    .raftClickable(
                        onClick = onClick,
                        role = Role.Button,
                        shape = RectangleShape,
                        tier = RaftHoverTier.Subtle,
                    )
                    .sharedTasksCompactRowBorders(
                        variant = SharedTasksCompactRowVariant.Plain,
                        firstInGroup = firstInGroup,
                        lastInGroup = lastInGroup,
                        hairline = colors.lineHairline,
                        dividerInset = surfaceInset,
                    )
                    .padding(horizontal = surfaceInset),
            narrow = narrow,
            wrapTitle = false,
            hasCheck = false,
            checkGapWidth = 10.dp,
            hasLeadingRef = hasLeadingRef,
            hasMeta = true,
            minHeightPx = minHeightPx,
            calloutLineHeightPx = calloutLineHeightPx,
            leadingCheck = {},
            leadingRef = {
                when (place) {
                    is ChannelWorkingPlace.Thread ->
                        RaftGlyphIcon(
                            RaftGlyph.Thread,
                            size = 14.dp,
                            color = colors.foregroundHint,
                            modifier = Modifier.testTag(ChannelWorkingNowTags.Leading),
                        )
                    is ChannelWorkingPlace.Task ->
                        if (leadingTaskNumber != null) {
                            RaftText(
                                text = leadingTaskNumber,
                                modifier = Modifier.testTag(ChannelWorkingNowTags.Leading),
                                style = typography.monoMeta,
                                color = colors.foregroundHint,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                }
            },
            titleGroup = {
                RaftText(
                    text = titleText,
                    modifier = Modifier.testTag(ChannelWorkingNowTags.Title),
                    style = typography.callout,
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            metaGroup = {
                SharedTasksCompactMetaRow(
                    assignee = {
                        RaftTaskCompactAssignee(
                            name = agentName,
                            viewer = false,
                            modifier = Modifier.testTag(ChannelWorkingNowTags.Agent),
                            avatar = {
                                RaftAvatarWithStatus(
                                    statusColor = agentStatus?.color,
                                    avatarSize = avatarSize,
                                    cutoutColor = colors.layerCanvas,
                                ) {
                                    RaftMemberAvatar(
                                        identity =
                                            RaftMemberAvatarIdentity(
                                                MemberKind.Agent,
                                                row.agentId,
                                                serverId = serverId,
                                            ),
                                        label = agentName,
                                        avatarSize = avatarSize,
                                        carriedAvatarWireValue = member?.avatarWireValueForRenderedAvatar(),
                                        resolver = memberAvatarResolver,
                                    )
                                }
                            },
                        )
                    },
                    time =
                        elapsedLabel?.let { label ->
                            {
                                val spoken = spokenTimeLabel?.takeIf { it != label }
                                RaftText(
                                    text = label,
                                    modifier =
                                        Modifier
                                            .testTag(ChannelWorkingNowTags.Time)
                                            .then(
                                                if (spoken != null) {
                                                    Modifier.semantics { contentDescription = spoken }
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                    style = typography.monoMeta,
                                    color = colors.foregroundHint,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        },
                )
            },
        )
    }
}
