package build.raft.app.markdown

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import build.raft.app.RaftAppRadius
import build.raft.app.RaftAppThemeState
import build.raft.app.designtokens.RaftUiPalette
import build.raft.app.designtokens.RaftUiThemeColors
import build.raft.app.model.TaskStatus
import build.raft.app.raftSpanStyleForWeight
import build.raft.app.strictTaskStatusOrNull
import build.raft.designsystem.tokens.RaftOpacity
import build.raft.designsystem.tokens.RaftStroke

/**
 * Status of every task the current surface knows, keyed by task number, for inline `#N` task
 * refs in Markdown. Mirrors web `taskByNumber` (MessageItem.tsx): the surface provides server
 * tasks overlaid by channel tasks (channel wins); [RaftMarkdownOwnTaskStatusScope] then layers the
 * message's own linked task on top for that message's body only.
 *
 * `null` means the surface has no task source at all (search previews, fixtures, …): task refs keep
 * the legacy uniform chip there. A non-null map switches to web parity: a known task renders the
 * raft-ui inline `TaskChip` in its status colours; an unknown one renders the neutral muted badge
 * that claims no status.
 */
internal val LocalRaftMarkdownTaskStatuses = compositionLocalOf<Map<Int, TaskStatus>?> { null }

/**
 * Status of every task the surface knows by its conversation, keyed by [raftMarkdownTaskRefStatusKey]
 * (`#proj:#7`, `dm:@peer:#7`), for conversation-qualified task refs. A qualified ref never reads the
 * by-number map: task numbers are unique only inside their conversation. Read only where
 * [LocalRaftMarkdownTaskStatuses] is non-null (a surface with a task source).
 */
internal val LocalRaftMarkdownTaskRefStatuses = compositionLocalOf<Map<String, TaskStatus>> { emptyMap() }

/**
 * True while the surface's task source is still loading ([LocalRaftMarkdownTaskStatuses] is null
 * only for that reason). Task refs then draw the status chip in its neutral look, so the status
 * arriving changes only its colours, never its size (artin 11-20).
 */
internal val LocalRaftMarkdownTaskStatusesPending = compositionLocalOf { false }

/**
 * The status map with a message's own linked task layered on top (web: "the message's own linked
 * task is always the freshest source for a ref in that message's body"). A `null` base stays
 * `null`: the surface has no (loaded) task source, so refs keep the legacy chip.
 */
internal fun Map<Int, TaskStatus>?.withRaftMarkdownOwnTaskStatus(
    taskNumber: Int?,
    taskStatus: TaskStatus?,
): Map<Int, TaskStatus>? {
    val base = this ?: return null
    val number = taskNumber?.takeIf { it > 0 } ?: return base
    val status = taskStatus ?: return base
    if (base[number] == status) return base
    return base + (number to status)
}

/**
 * [isTagValid] that also knows the message's own linked task [taskNumber] (web MessageItem
 * `taskByChannelNumber` holds the message's `linkedTask`), so a bare `#N` naming it chips even when
 * the conversation's task list has not loaded it. No own task: [isTagValid] itself.
 */
internal fun ((ThreadMarkdownTag) -> Boolean).withRaftMarkdownOwnTaskNumber(
    taskNumber: Int?,
): (ThreadMarkdownTag) -> Boolean {
    val number = taskNumber?.takeIf { it > 0 } ?: return this
    val base = this
    return { tag ->
        tag.isBareRaftMarkdownTaskRef(number) || base(tag)
    }
}

private fun ThreadMarkdownTag.isBareRaftMarkdownTaskRef(taskNumber: Int): Boolean =
    kind == ThreadMarkdownTagKind.Task &&
        channelName == null &&
        directMessagePeerName == null &&
        loungeAgentName == null &&
        label.removePrefix("#").trim().toIntOrNull() == taskNumber

/**
 * Overrides [LocalRaftMarkdownTaskStatuses] with the message's own linked task for [content], and
 * hands [content] the tag validity that knows that task ([withRaftMarkdownOwnTaskNumber]).
 */
@Composable
internal fun RaftMarkdownOwnTaskStatusScope(
    taskNumber: Int?,
    taskStatus: String?,
    isTagValid: (ThreadMarkdownTag) -> Boolean,
    content: @Composable (isTagValid: (ThreadMarkdownTag) -> Boolean) -> Unit,
) {
    val base = LocalRaftMarkdownTaskStatuses.current
    val statuses =
        remember(base, taskNumber, taskStatus) {
            base.withRaftMarkdownOwnTaskStatus(taskNumber, taskStatus.strictTaskStatusOrNull("markdown_own_task", diagnostics = {}))
        }
    val ownTaskTagValid = remember(isTagValid, taskNumber) { isTagValid.withRaftMarkdownOwnTaskNumber(taskNumber) }
    if (statuses === base) {
        content(ownTaskTagValid)
    } else {
        CompositionLocalProvider(LocalRaftMarkdownTaskStatuses provides statuses) { content(ownTaskTagValid) }
    }
}

/** The pixel raft-ui draws for a status (`TaskStatusPixel`): a filled square with an ink edge. */
@Immutable
internal data class RaftTaskStatusPixelStyle(
    val fill: Color,
    val stroke: Color,
)

/**
 * Inline task-ref chip geometry and colours.
 *
 * Known status (raft-ui `TaskChip variant="inline"`, the inline chip box of `lib/inline-chip.ts`):
 * `bg-task-status-*-soft`, `rounded-sticker`, no edge, 4.5px at each end and 4px from the 10px
 * status pixel to the text, 0.875em `font-semibold text-foreground`.
 * Unknown task (web `<Badge variant="muted">`, solid appearance): `bg-inactive`, 1.5px sticker-ink
 * edge, `rounded-sticker`, `px-1.5`, bold sticker-ink text, no pixel.
 *
 * Horizontal padding is carried by glued spacers ([leadingGap], [trailingGap],
 * [appendRaftInlineSpacer]) inside the boxed range (the painter draws the pixel in the leading
 * one); the box's margin is reserved outside the chip by [withRaftInlineChipGaps].
 */
@Immutable
internal data class RaftMarkdownTaskChipStyle(
    val status: TaskStatus?,
    val box: RaftInlineBoxStyle,
    val pixel: RaftTaskStatusPixelStyle?,
    val textColor: Color,
    val fontWeight: FontWeight,
    val leadingGap: Dp,
    val trailingGap: Dp,
)

internal const val RaftMarkdownTaskChipWordJoiner = "\u2060"
internal val RaftMarkdownTaskChipPixelSize = 10.dp
private val RaftMarkdownTaskChipPixelStroke = 1.5.dp
private val RaftMarkdownTaskChipPixelRadius = 1.25.dp
// raft-ui inline chip with a leading mark: `px-[4.5px]`, `gap-1`.
private val RaftMarkdownTaskChipPaddingStart = 4.5.dp
private val RaftMarkdownTaskChipIconGap = 4.dp
internal val RaftMarkdownTaskChipSpinnerGap = RaftMarkdownTaskChipIconGap
private val RaftMarkdownTaskChipPaddingEnd = 4.5.dp
private val RaftMarkdownTaskBadgePaddingX = 6.dp
// A labeled sticker under 24dp: the 1dp ink edge (Kirby 9c4dcedf, ahead of raft-ui).
private val RaftMarkdownTaskBadgeEdge = RaftStroke.StickerLabel
private val RaftMarkdownTaskChipVerticalPadding = RaftRichTextInlineChipVerticalPaddingDp.dp
// Outer gap reserved by withRaftInlineChipGaps so adjacent chips / CJK punctuation never touch the
// chip (the chip padding itself lives in the lead/trail gaps). Shared with the reference chips.
private val RaftMarkdownTaskChipMargin = RaftRichTextInlineChipMarginDp.dp

internal fun raftMarkdownTaskChipStyle(
    status: TaskStatus?,
    colors: RaftUiThemeColors = RaftAppThemeState.colors,
): RaftMarkdownTaskChipStyle {
    if (status == null) {
        return RaftMarkdownTaskChipStyle(
            status = null,
            box =
                RaftInlineBoxStyle(
                    backgroundColor = RaftUiPalette.inactive,
                    borderColor = RaftUiPalette.stickerInk,
                    borderWidth = RaftMarkdownTaskBadgeEdge,
                    paddingTop = RaftMarkdownTaskChipVerticalPadding,
                    paddingBottom = RaftMarkdownTaskChipVerticalPadding,
                    cornerRadius = RaftAppRadius.Sticker,
                marginStart = RaftMarkdownTaskChipMargin,
                marginEnd = RaftMarkdownTaskChipMargin,
                ),
            pixel = null,
            textColor = RaftUiPalette.inactiveForeground,
            fontWeight = FontWeight.Bold,
            leadingGap = RaftMarkdownTaskBadgePaddingX,
            trailingGap = RaftMarkdownTaskBadgePaddingX,
        )
    }
    return RaftMarkdownTaskChipStyle(
        status = status,
        box =
            RaftInlineBoxStyle(
                backgroundColor = status.raftTaskStatusSoft(colors),
                borderColor = status.raftTaskStatusOutline(colors) ?: Color.Transparent,
                borderWidth = if (status.raftTaskStatusOutline(colors) != null) 1.dp else 0.dp,
                paddingTop = RaftMarkdownTaskChipVerticalPadding,
                paddingBottom = RaftMarkdownTaskChipVerticalPadding,
                cornerRadius = RaftAppRadius.Sticker,
                marginStart = RaftMarkdownTaskChipMargin,
                marginEnd = RaftMarkdownTaskChipMargin,
            ),
        pixel = status.raftTaskStatusPixelStyle(colors),
        textColor = colors.foreground,
        fontWeight = FontWeight.SemiBold,
        leadingGap = RaftMarkdownTaskChipPaddingStart + RaftMarkdownTaskChipPixelSize + RaftMarkdownTaskChipIconGap,
        trailingGap = RaftMarkdownTaskChipPaddingEnd,
    )
}

/** `--task-status-*`: the pixel fill. Backlog (and Unknown, drawn like it) has none: the pixel is hollow. */
internal fun TaskStatus.raftTaskStatusColor(colors: RaftUiThemeColors): Color =
    when (this) {
        TaskStatus.Backlog, TaskStatus.Unknown -> Color.Transparent
        TaskStatus.Todo -> colors.taskStatusTodo
        // `--task-status-in-progress` is one value in both themes, so it lives on the palette.
        TaskStatus.InProgress -> RaftUiPalette.taskStatusInProgress
        TaskStatus.InReview -> colors.taskStatusInReview
        TaskStatus.Done -> colors.taskStatusDone
        TaskStatus.Closed -> colors.taskStatusClosed
    }

/** `--task-status-*-soft`: the chip fill. Backlog has no tint: [raftTaskStatusOutline] stands in for it. */
internal fun TaskStatus.raftTaskStatusSoft(colors: RaftUiThemeColors): Color =
    when (this) {
        TaskStatus.Backlog, TaskStatus.Unknown -> Color.Transparent
        TaskStatus.Todo -> colors.taskStatusTodoSoft
        TaskStatus.InProgress -> colors.taskStatusInProgressSoft
        TaskStatus.InReview -> colors.taskStatusInReviewSoft
        TaskStatus.Done -> colors.taskStatusDoneSoft
        TaskStatus.Closed -> colors.taskStatusClosedSoft
    }

/** raft-ui `taskStatusSoft` backlog: a `line-hairline` outline in place of the tint; null for a tinted status. */
internal fun TaskStatus.raftTaskStatusOutline(colors: RaftUiThemeColors): Color? =
    if (isHollowTaskStatus()) colors.lineHairline else null

/**
 * raft-ui `TaskStatusPixel`: the status fill inside a sticker-ink edge; Backlog's is hollow with a
 * `line-strong` edge (sticker-ink would vanish on the dark canvas with nothing inside it).
 */
internal fun TaskStatus.raftTaskStatusPixelStyle(colors: RaftUiThemeColors): RaftTaskStatusPixelStyle =
    RaftTaskStatusPixelStyle(
        fill = raftTaskStatusColor(colors),
        stroke = if (isHollowTaskStatus()) colors.lineStrong else RaftUiPalette.stickerInk,
    )

/** Backlog has no colour (raft-design color.md#statuses); an Unknown status is drawn the same neutral way. */
private fun TaskStatus.isHollowTaskStatus(): Boolean = this == TaskStatus.Backlog || this == TaskStatus.Unknown

internal fun RaftMarkdownTaskChipStyle.raftBusyDimmed(): RaftMarkdownTaskChipStyle =
    copy(
        box = box.raftBusyDimmed(),
        pixel =
            pixel?.let { mark ->
                mark.copy(
                    fill = mark.fill.copy(alpha = mark.fill.alpha * RaftOpacity.Dimmed),
                    stroke = mark.stroke.copy(alpha = mark.stroke.alpha * RaftOpacity.Dimmed),
                )
            },
        textColor = textColor.copy(alpha = textColor.alpha * RaftOpacity.Dimmed),
    )

internal fun RaftMarkdownTaskChipStyle.textSpanStyle(): SpanStyle =
    raftSpanStyleForWeight(fontWeight).copy(color = textColor)

internal fun RaftMarkdownTaskChipStyle.linkStyles(busy: Boolean = false): TextLinkStyles =
    if (busy) {
        // A busy chip ignores taps, so it keeps its dimmed text without a press wash.
        raftChipLinkStyles(textSpanStyle())
    } else {
        raftChipLinkStyles(
            textSpanStyle(),
            // raft-ui `press-overlay` on the chip; the span wash stands in for it.
            pressed = textSpanStyle().copy(background = RaftAppThemeState.colors.fillMedium),
        )
    }

internal fun taskNumberFromRefLabel(label: String): Int? =
    label.trim().removePrefix("#").toIntOrNull()?.takeIf { it > 0 }

/**
 * Appends one task-ref chip: `[lead/pixel] #N [trail]`, all inside the boxed range so the painted
 * chip covers its own padding. The caller wraps this in the link annotation.
 */
internal fun AnnotatedString.Builder.appendRaftMarkdownTaskChip(
    style: RaftMarkdownTaskChipStyle,
    label: String,
    spacerAsPlaceholder: Boolean = raftPlatformInlineSpacerIsPlaceholder(),
    trailing: AnnotatedString.Builder.() -> Unit = {},
) {
    // The lead (with the painted status pixel) and the trail are glued spacers in the form each
    // text engine honours (appendRaftInlineSpacer), so the chip keeps its padding (artin 10-30,
    // Android 15+) and never wraps between its pixel / padding and its number (artin 10-29, iOS).
    // The whole chip is set at the inline chip's 0.875em, so the painted box measures its own text.
    withRaftInlineBox(style.box) {
        withStyle(SpanStyle(fontSize = RAFT_RICHTEXT_INLINE_CHIP_FONT_SIZE_EM.em)) {
            appendRaftInlineSpacer(style.leadingGap, leading = true, mark = style.pixel?.toInlineMark(), asPlaceholder = spacerAsPlaceholder)
            // One box on the web (`inline-flex whitespace-nowrap`): keep qualified task labels
            // (`#wg-mobile-sync:#276`, `dm:@artin:#170`) intact instead of breaking after `-` or `:`.
            withStyle(style.textSpanStyle()) { append(label.withRaftInlineChipGlue()) }
            trailing()
            appendRaftInlineSpacer(style.trailingGap, leading = false, asPlaceholder = spacerAsPlaceholder)
        }
    }
}

/** The status pixel as the painter's mark: [RaftTaskStatusPixel]'s square, inset by the chip's start padding. */
internal fun RaftTaskStatusPixelStyle.toInlineMark(): RaftInlineMarkStyle =
    RaftInlineMarkStyle(
        fill = fill,
        stroke = stroke,
        inset = RaftMarkdownTaskChipPaddingStart,
        size = RaftMarkdownTaskChipPixelSize,
        strokeWidth = RaftMarkdownTaskChipPixelStroke,
        cornerRadius = RaftMarkdownTaskChipPixelRadius,
    )

/** raft-ui `TaskStatusPixel`: 8.5px rect, 1.5px sticker-ink stroke, 1.25px radius (10px outer, raft-design #722). */
@Composable
internal fun RaftTaskStatusPixel(
    style: RaftTaskStatusPixelStyle,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(RaftMarkdownTaskChipPixelSize)) {
        val strokePx = RaftMarkdownTaskChipPixelStroke.toPx()
        val inset = strokePx / 2f
        val rectSize = Size(size.width - strokePx, size.height - strokePx)
        val radius = CornerRadius(RaftMarkdownTaskChipPixelRadius.toPx())
        drawRoundRect(color = style.fill, topLeft = Offset(inset, inset), size = rectSize, cornerRadius = radius)
        drawRoundRect(
            color = style.stroke,
            topLeft = Offset(inset, inset),
            size = rectSize,
            cornerRadius = radius,
            style = Stroke(width = strokePx),
        )
    }
}

/**
 * Memo revision entries for the task chips of one document: the vendor AnnotatedString memo must
 * rebuild when a referenced task changes status or the theme flips (see annotationRevision in
 * RaftMarkdownBody).
 */
internal fun raftMarkdownTaskChipRevision(
    actions: List<RaftRichTextAction>,
    taskStatuses: Map<Int, TaskStatus>,
    dark: Boolean,
    taskRefStatuses: Map<String, TaskStatus> = emptyMap(),
): List<String> {
    val taskActions = actions.filter { action -> action.refKind == RaftRichTextRefKind.Task }
    if (taskActions.isEmpty()) return emptyList()
    return buildList {
        add("taskTheme:${if (dark) "dark" else "light"}")
        taskActions.forEach { action ->
            val status = raftMarkdownTaskChipStatus(action, taskStatuses, taskRefStatuses)
            add("task:${action.label}=${status?.toWireValue() ?: "unknown"}")
        }
    }
}
