package build.raft.app.thread

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.LocalThreadComposerFloatStack
import build.raft.app.RaftLiveRootAnchorRef
import build.raft.app.RaftPopoverAnchorResolver
import build.raft.app.RaftPopoverLocalPoint
import build.raft.app.RaftWorkingFaces
import build.raft.app.RaftWorkingNowPopover
import build.raft.app.data.FailedTurnActionKind
import build.raft.app.data.RaftLiveAgentActivityItem
import build.raft.app.data.formatAgentTypingSentence
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.model.MemberKind
import build.raft.app.raftCaptureLiveRootAnchor
import build.raft.app.resolveCurrentPlacement
import build.raft.app.toRaftAvatarLabel
import build.raft.app.raftWorkingNowSummaryText
import build.raft.app.workingNowFaces
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius

/**
 * Agent status chips above the composer (#proj-mobile:#640, option C, behind `agent_status_chips_v0`;
 * web `AgentTypingLine.tsx` under the same key): one [ThreadAgentStatusRowHeight] row with one or two
 * chips, its start on the composer's frame. The failure chip (warning soft fill, muted border, strong
 * SemiBold text) comes first; the working chip (subtle fill, hairline, muted text) after it. Each
 * chip is [ThreadAgentStatusChipHeight] tall and takes taps 44dp tall ([raftClickable]'s touch
 * target).
 *
 * Off, the conversation keeps the text line ([ThreadFailedTurnLine] / [ThreadAgentTypingLine])
 * exactly as before.
 */
internal val LocalThreadAgentStatusChips = compositionLocalOf { false }

/**
 * The chips' row (web `AgentTypingLine` status row, raft-design working-agents "Status row"): 32, the
 * 28 chips' taps reaching 44 past it. The row floats over the list's end, and the list's bottom
 * spacer grows dynamically only while a bottom status row (status chips or typing/worker/failed
 * line) is active ([threadListEndLine]), so idle conversations keep the normal 16dp bottom padding,
 * the newest message stays scrollable clear above the status row, and reading history stays
 * stationary. Floating mention prompt cards do not add list bottom clearance.
 */
internal val ThreadAgentStatusRowHeight = 32.dp

/** A chip: raft-ui's 28 control height, whose radius is `radius-chip`. */
internal val ThreadAgentStatusChipHeight = 28.dp

/** The composer frame's inset from the list's edges: the chips start on it. */
private val ThreadAgentStatusRowEdge = 8.dp
private val ThreadAgentStatusChipGap = 6.dp
private val ThreadAgentStatusChipPaddingStart = 6.dp
private val ThreadAgentStatusChipPaddingEnd = 9.dp
private val ThreadAgentStatusChipContentGap = 6.dp
private val ThreadAgentStatusChipShape = RoundedCornerShape(RaftRadius.Chip)
private const val ThreadAgentStatusFaceStep = 14 // 19dp faces, 5dp overlap (RaftWorkingFaces)
private const val ThreadAgentStatusFaceSize = 19

/**
 * Tells the page's [build.raft.app.ThreadComposerFloatStack] how far above the composer frame's top
 * edge the bottom status overlay reaches (its laid-out height plus any dock top padding between the
 * list and composer), so bottom jump controls and Option A bottom clearance know its measured height;
 * back to 0 when this overlay leaves without clobbering a replacement line.
 */
@Composable
internal fun Modifier.threadAgentStatusOccupiesAboveComposer(): Modifier {
    val stack = LocalThreadComposerFloatStack.current ?: return this
    val density = LocalDensity.current
    val owner = remember { Any() }
    var measuredHeight by remember { mutableStateOf(0.dp) }
    val dockTopPadding = stack.dockTopPadding
    if (measuredHeight > 0.dp) {
        androidx.compose.runtime.SideEffect {
            stack.bottomLineOwner = owner
            stack.occupiedAboveComposer = measuredHeight + dockTopPadding
        }
    }
    DisposableEffect(stack, owner) {
        onDispose {
            if (stack.bottomLineOwner === owner) {
                stack.bottomLineOwner = null
                stack.occupiedAboveComposer = 0.dp
            }
        }
    }
    return this.onSizeChanged { size ->
        val nextHeight = with(density) { size.height.toDp() }
        measuredHeight = nextHeight
        stack.bottomLineOwner = owner
        stack.occupiedAboveComposer = if (nextHeight > 0.dp) nextHeight + stack.dockTopPadding else 0.dp
    }
}

/** What sits above the composer. */
internal enum class ThreadBottomLine { None, StatusChips, FailedTurnLine, TypingLine, WorkerLine }

/**
 * Which line draws over the list's end. Failed turns win, then typing / working, then the Worker
 * line. With [chipsEnabled] a failure or a channel's working line ([channelWorking]) becomes the
 * chip row; who is typing in a DM or a thread, with no failure, stays the text line.
 */
internal fun threadBottomLine(
    chipsEnabled: Boolean,
    hasFailedTurns: Boolean,
    hasTyping: Boolean,
    channelWorking: Boolean,
    hasWorkerLine: Boolean,
): ThreadBottomLine =
    when {
        hasFailedTurns -> if (chipsEnabled) ThreadBottomLine.StatusChips else ThreadBottomLine.FailedTurnLine
        hasTyping -> if (chipsEnabled && channelWorking) ThreadBottomLine.StatusChips else ThreadBottomLine.TypingLine
        hasWorkerLine -> ThreadBottomLine.WorkerLine
        else -> ThreadBottomLine.None
    }

/** The slot the list's end keeps for the line above the composer: whether it is there, and how tall the line is. */
internal data class ThreadListEndLine(val shown: Boolean, val height: Dp)

/**
 * Option A (`dm:@artin:#234`, `#proj-mobile:#665`): the list's end keeps its normal idle 16dp
 * spacer when no bottom status row is active (zero permanent reserve regardless of [chipsEnabled]).
 * Whenever a bottom status row is active — status chips (`agent_status_chips_v0`), typing,
 * worker, or failed-turn line — the list's scrollable bottom clearance dynamically includes ONLY
 * the status row's height so the newest message can always rest cleanly above it.
 *
 * Floating mention prompt cards ([mentionCardHeight]) are pure floating overlays pinned directly
 * above the composer that cover the status row / last message without adding any list bottom
 * clearance; passing a non-zero [mentionCardHeight] therefore has no effect here.
 */
@Suppress("UNUSED_PARAMETER")
internal fun threadListEndLine(
    chipsEnabled: Boolean,
    lineShown: Boolean,
    lineHeight: Dp,
    mentionCardHeight: Dp = 0.dp,
    dockTopPadding: Dp = 0.dp,
): ThreadListEndLine {
    val statusHeight = if (lineShown) lineHeight.coerceAtLeast(0.dp) else 0.dp
    return ThreadListEndLine(shown = statusHeight > 0.dp, height = statusHeight)
}

/** How the working chip says it (option C): the full sentence, the short summary, or faces + count. */
internal enum class ThreadAgentStatusWorkingStep { Full, Short, Count }

/**
 * The working chip's form in [available] px: alone it says the full sentence (ellipsized if need be).
 * Next to a failure chip of natural width [failure] it says the short summary when both fit with
 * [gap] between them, else only faces + count, and the failure's label ellipsizes instead: faces +
 * count never shrink.
 */
internal fun threadAgentStatusWorkingStep(
    available: Int,
    failure: Int?,
    gap: Int,
    short: Int,
): ThreadAgentStatusWorkingStep =
    when {
        failure == null -> ThreadAgentStatusWorkingStep.Full
        failure + gap + short <= available -> ThreadAgentStatusWorkingStep.Short
        else -> ThreadAgentStatusWorkingStep.Count
    }

/** The failure chip: one agent (sentence + fix) or several (faces + count, opens the list). */
@Immutable
internal sealed interface ThreadAgentStatusFailure {
    /**
     * One agent: its face, the reason sentence and, when there is one, the fix after a divider. The
     * sentence opens [onOpenDetail]: its one list row, above the chips in the overlay (so a cut
     * sentence reads whole); that row opens the detail.
     */
    data class Single(
        val serverId: String,
        val row: ThreadFailedTurnRow,
        val onOpenDetail: () -> Unit,
        val onAction: (FailedTurnActionKind) -> Unit,
        /** "Dismiss {agent}'s notice" for the trailing × (shown only when the notice has `canDismiss`). */
        val dismissLabel: String = "",
        val onDismiss: () -> Unit = {},
    ) : ThreadAgentStatusFailure

    /** Several: their faces and "N agents couldn't reply" with a chevron, opening the list sheet. */
    data class Multiple(
        val faces: List<RaftLiveAgentActivityItem>,
        val label: String,
        val onOpenList: () -> Unit,
    ) : ThreadAgentStatusFailure
}

/** The working chip: faces, the three forms of its text, and the Working now toggle (a channel only). */
@Immutable
internal data class ThreadAgentStatusWorking(
    val faces: List<RaftLiveAgentActivityItem>,
    val count: Int,
    val full: String,
    val short: String,
    val onClick: (() -> Unit)?,
    val anchorRef: RaftLiveRootAnchorRef?,
)

/** The one-agent chip's label: the reason sentence without its closing stop (the divider ends it). */
internal fun threadAgentStatusSentenceLabel(sentence: String): String = sentence.trimEnd().trimEnd('.', '。', '．', '!', '！')

@Composable
internal fun ThreadAgentStatusChipRow(
    failure: ThreadAgentStatusFailure?,
    working: ThreadAgentStatusWorking?,
    modifier: Modifier = Modifier,
) {
    val footnote = RaftTheme.typography.footnote
    val strong = footnote.copy(fontWeight = FontWeight.SemiBold)
    val medium = footnote.copy(fontWeight = FontWeight.Medium)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .height(ThreadAgentStatusRowHeight)
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = ThreadAgentStatusRowEdge)
                .testTag("agent-status-row"),
    ) {
        val available = constraints.maxWidth
        fun textPx(text: String, style: TextStyle): Int =
            measurer.measure(text, style, maxLines = 1, softWrap = false).size.width
        fun dpPx(dp: Dp): Int = with(density) { dp.roundToPx() }
        fun facesPx(count: Int): Int =
            if (count <= 0) 0 else dpPx((ThreadAgentStatusFaceSize + ThreadAgentStatusFaceStep * (count.coerceAtMost(3) - 1)).dp)
        val chipChrome = dpPx(ThreadAgentStatusChipPaddingStart + ThreadAgentStatusChipPaddingEnd)
        val contentGap = dpPx(ThreadAgentStatusChipContentGap)
        val step =
            if (working == null) {
                ThreadAgentStatusWorkingStep.Full
            } else {
                val failurePx =
                    when (failure) {
                        null -> null
                        is ThreadAgentStatusFailure.Single -> {
                            val label = textPx(threadAgentStatusSentenceLabel(failure.row.formatted.sentence), medium)
                            val actionLabel = failure.row.formatted.actionLabel.takeIf { failure.row.formatted.action != null }
                            val tail =
                                if (actionLabel != null) {
                                    dpPx(FailureActionLeading) + textPx(actionLabel, strong)
                                } else {
                                    contentGap + textPx(ChevronText, footnote)
                                }
                            val dismiss = if (failure.row.notice.canDismiss) dpPx(FailureDismissWidth) else 0
                            chipChrome + facesPx(1) + contentGap + label + tail + dismiss
                        }
                        is ThreadAgentStatusFailure.Multiple ->
                            chipChrome + facesPx(failure.faces.size) + contentGap + textPx(failure.label, strong) +
                                contentGap + textPx(ChevronText, footnote)
                    }
                val shortPx = chipChrome + facesPx(working.faces.size) + contentGap + textPx(working.short, footnote)
                threadAgentStatusWorkingStep(available, failurePx, dpPx(ThreadAgentStatusChipGap), shortPx)
            }
        Row(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(),
            horizontalArrangement = Arrangement.spacedBy(ThreadAgentStatusChipGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (failure) {
                is ThreadAgentStatusFailure.Single -> SingleFailureChip(failure, medium, strong)
                is ThreadAgentStatusFailure.Multiple -> MultipleFailureChip(failure, strong)
                null -> Unit
            }
            if (working != null) WorkingChip(working, step, footnote, strong)
        }
    }
}

private const val ChevronText = "›"

/** The fix after the sentence: 2dp, the divider, 8dp. */
private val FailureActionLeading = 11.dp

/** The trailing × ([FailedTurnDismissButton]): the row-action button, as tall as the chip. */
private val FailureDismissWidth = 28.dp

@Composable
private fun RowScope.SingleFailureChip(
    failure: ThreadAgentStatusFailure.Single,
    labelStyle: TextStyle,
    actionStyle: TextStyle,
) {
    val colors = RaftTheme.colors
    val row = failure.row
    val action = row.formatted.action
    val actionLabel = row.formatted.actionLabel
    Row(
        modifier =
            Modifier
                .weight(1f, fill = false)
                .height(ThreadAgentStatusChipHeight)
                .background(colors.warningSoft, ThreadAgentStatusChipShape)
                .border(1.dp, colors.warningMuted, ThreadAgentStatusChipShape)
                .testTag("agent-failed-turn-single"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier =
                Modifier
                    .weight(1f, fill = false)
                    .fillMaxHeight()
                    .raftClickable(
                        onClick = failure.onOpenDetail,
                        shape = ThreadAgentStatusChipShape,
                        role = Role.Button,
                        tier = RaftHoverTier.Subtle,
                        clipToShape = false,
                    )
                    .padding(start = ThreadAgentStatusChipPaddingStart, end = if (action != null && actionLabel != null) 0.dp else ThreadAgentStatusChipPaddingEnd)
                    .testTag("agent-failed-turn-sentence"),
            horizontalArrangement = Arrangement.spacedBy(ThreadAgentStatusChipContentGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftMemberAvatar(
                identity = RaftMemberAvatarIdentity(MemberKind.Agent, row.agentId, failure.serverId),
                label = row.agentName.toRaftAvatarLabel(),
                avatarSize = ThreadAgentStatusFaceSize.dp,
                carriedAvatarWireValue = row.avatarWireValue,
            )
            RaftText(
                text = threadAgentStatusSentenceLabel(row.formatted.sentence),
                style = labelStyle,
                color = colors.warningStrong,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (action == null || actionLabel == null) {
                RaftText(text = ChevronText, style = RaftTheme.typography.footnote, color = colors.warningStrong.copy(alpha = 0.7f), maxLines = 1)
            }
        }
        if (action != null && actionLabel != null) {
            val enabled = action != FailedTurnActionKind.Retry || !row.retrying
            val actionSemantics = row.formatted.retryAriaLabel ?: actionLabel
            Box(Modifier.padding(start = 2.dp).width(1.dp).fillMaxHeight().background(colors.warningMuted))
            Box(
                modifier =
                    Modifier
                        .fillMaxHeight()
                        .raftClickable(
                            onClick = { failure.onAction(action) },
                            enabled = enabled,
                            shape = ThreadAgentStatusChipShape,
                            role = Role.Button,
                            tier = RaftHoverTier.Subtle,
                            clipToShape = false,
                        )
                        .semantics { contentDescription = actionSemantics }
                        .padding(start = 8.dp, end = ThreadAgentStatusChipPaddingEnd)
                        .testTag(
                            when (action) {
                                FailedTurnActionKind.Retry -> "failed-turn-retry-${row.agentId}"
                                FailedTurnActionKind.ViewLogs -> "failed-turn-view-logs-${row.agentId}"
                                else -> "failed-turn-action-${action.name.lowercase()}-${row.agentId}"
                            },
                        ),
                contentAlignment = Alignment.Center,
            ) {
                RaftText(
                    text = actionLabel,
                    style = actionStyle,
                    color = if (enabled) colors.warningStrong else colors.warningStrong.copy(alpha = 0.6f),
                    maxLines = 1,
                )
            }
        }
        // `#proj-runtime:#173`: inside the chip after the fix, in the chip's warning ink.
        FailedTurnDismissButton(
            row = row,
            label = failure.dismissLabel,
            onDismiss = failure.onDismiss,
            color = colors.warningStrong,
        )
    }
}

@Composable
private fun RowScope.MultipleFailureChip(failure: ThreadAgentStatusFailure.Multiple, labelStyle: TextStyle) {
    val colors = RaftTheme.colors
    Row(
        modifier =
            Modifier
                .weight(1f, fill = false)
                .height(ThreadAgentStatusChipHeight)
                .background(colors.warningSoft, ThreadAgentStatusChipShape)
                .border(1.dp, colors.warningMuted, ThreadAgentStatusChipShape)
                .raftClickable(
                    onClick = failure.onOpenList,
                    shape = ThreadAgentStatusChipShape,
                    role = Role.Button,
                    tier = RaftHoverTier.Subtle,
                    clipToShape = false,
                )
                .padding(start = ThreadAgentStatusChipPaddingStart, end = ThreadAgentStatusChipPaddingEnd)
                .testTag("agent-failed-turn-multiple"),
        horizontalArrangement = Arrangement.spacedBy(ThreadAgentStatusChipContentGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftWorkingFaces(failure.faces, still = true)
        RaftText(
            text = failure.label,
            style = labelStyle,
            color = colors.warningStrong,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).testTag("agent-failed-turn-trigger"),
        )
        RaftText(text = ChevronText, style = RaftTheme.typography.footnote, color = colors.warningStrong.copy(alpha = 0.7f), maxLines = 1)
    }
}

@Composable
private fun RowScope.WorkingChip(
    working: ThreadAgentStatusWorking,
    step: ThreadAgentStatusWorkingStep,
    textStyle: TextStyle,
    countStyle: TextStyle,
) {
    val colors = RaftTheme.colors
    val onClick = working.onClick
    val clickModifier =
        if (onClick != null) {
            Modifier
                .then(working.anchorRef?.let { Modifier.raftCaptureLiveRootAnchor(it) } ?: Modifier)
                .raftClickable(
                    onClick = onClick,
                    shape = ThreadAgentStatusChipShape,
                    role = Role.Button,
                    tier = RaftHoverTier.Subtle,
                    clipToShape = false,
                )
                .clearAndSetSemantics {
                    contentDescription = working.full
                    role = Role.Button
                    onClick {
                        onClick()
                        true
                    }
                }
        } else {
            Modifier.clearAndSetSemantics {}
        }
    Row(
        modifier =
            Modifier
                .then(if (step == ThreadAgentStatusWorkingStep.Count) Modifier else Modifier.weight(1f, fill = false))
                .height(ThreadAgentStatusChipHeight)
                .background(colors.fillSubtle, ThreadAgentStatusChipShape)
                .border(1.dp, colors.lineHairline, ThreadAgentStatusChipShape)
                .then(clickModifier)
                .padding(start = ThreadAgentStatusChipPaddingStart, end = ThreadAgentStatusChipPaddingEnd)
                .testTag("agent-status-working-chip"),
        horizontalArrangement = Arrangement.spacedBy(ThreadAgentStatusChipContentGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (working.faces.isNotEmpty()) RaftWorkingFaces(working.faces, still = true)
        when (step) {
            ThreadAgentStatusWorkingStep.Count ->
                RaftText(text = working.count.toString(), style = countStyle, color = colors.foregroundMuted, maxLines = 1)
            else ->
                RaftText(
                    text = if (step == ThreadAgentStatusWorkingStep.Full) working.full else working.short,
                    style = textStyle,
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
        }
    }
}

/**
 * The working chip's content for [typing]: in a channel ([ThreadAgentTypingUi.workingNow]) who works
 * here, typing included ([threadWorkingLine]); elsewhere who is typing. [full] is the line's sentence.
 */
@Composable
internal fun rememberThreadAgentStatusWorking(
    typing: ThreadAgentTypingUi,
    full: String,
    onClick: (() -> Unit)?,
    anchorRef: RaftLiveRootAnchorRef?,
): ThreadAgentStatusWorking {
    val line = remember(typing.agents, typing.working) { threadWorkingLine(typing.agents, typing.working) }
    val count = line.faces.size
    val short = if (typing.workingNow != null) raftWorkingNowSummaryText(count) else full
    return remember(line, count, full, short, onClick, anchorRef) {
        ThreadAgentStatusWorking(
            faces = line.faces.workingNowFaces(),
            count = count,
            full = full,
            short = short,
            onClick = onClick,
            anchorRef = anchorRef,
        )
    }
}

/**
 * The chip row when nobody's turn failed: a channel's working chip, which opens Working now upward
 * from the chip. The typing sentence is the live region, as on the text line.
 */
@Composable
internal fun ThreadAgentStatusWorkingRow(typing: ThreadAgentTypingUi, modifier: Modifier = Modifier) {
    val typingSentence = formatAgentTypingSentence(agentTypingSentenceTemplates(), typing.agents.map { it.name })
    val workingNow = typing.workingNow
    val line = remember(typing.agents, typing.working) { threadWorkingLine(typing.agents, typing.working) }
    val sentence = threadWorkingLineSentence(line, typingSentence)
    var open by remember { mutableStateOf(false) }
    val anchorRef = remember { RaftLiveRootAnchorRef(identity = "thread-working-line") }
    var anchorResolver by remember { mutableStateOf<RaftPopoverAnchorResolver?>(null) }
    val toggleAction: () -> Unit =
        remember(anchorRef) {
            {
                anchorResolver = anchorRef.resolver(RaftPopoverLocalPoint.Exact(Offset.Zero))
                open = !open
            }
        }
    val toggle = toggleAction.takeIf { workingNow != null }
    val working = rememberThreadAgentStatusWorking(typing, sentence, toggle, anchorRef.takeIf { toggle != null })
    Box(modifier = modifier.fillMaxWidth().height(ThreadAgentStatusRowHeight).threadAgentStatusOccupiesAboveComposer()) {
        if (typingSentence.isNotEmpty()) {
            Box(
                Modifier.matchParentSize().clearAndSetSemantics {
                    contentDescription = typingSentence
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        ThreadAgentStatusChipRow(failure = null, working = working)
    }
    if (open && workingNow != null) {
        val anchor = anchorResolver?.resolveCurrentPlacement()
        if (anchor == null) {
            LaunchedEffect(Unit) { open = false }
        } else {
            RaftWorkingNowPopover(
                anchor = anchor,
                items = line.faces,
                source = workingNow,
                onDismiss = { open = false },
                typingAgentIds = line.typingIds,
                upward = true,
            )
        }
    }
}
