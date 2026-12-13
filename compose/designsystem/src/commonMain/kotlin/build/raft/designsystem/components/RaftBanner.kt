package build.raft.designsystem.components

import androidx.compose.foundation.background
import build.raft.designsystem.theme.LocalRaftStrings
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.LocalRaftSurfaceColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiThemeColors

/** raft-ui Banner `status`: the tint, and the one icon of each intent. */
enum class RaftBannerStatus(internal val glyph: RaftGlyph?) {
    /** Information and limits: `info-soft` (cyan, never yellow). */
    Info(RaftGlyph.Info),

    /** Something to watch that can be recovered from, including errors. */
    Warning(RaftGlyph.TriangleAlert),

    /** A consequence that cannot be undone, usually in a delete confirmation. */
    Destructive(RaftGlyph.OctagonAlert),

    /** Something finished or saved. */
    Success(RaftGlyph.CircleCheck),

    /** raft-ui's neutral `fill-muted` banner; prefer one of the four intents. */
    Default(null),
}

/** raft-ui Banner `size`. */
enum class RaftBannerSize {
    /** 12/8 padding, 8 gap, 14/20 text, 16dp icon: under a radio list, in a dense form. */
    Sm,

    /** 14/12 padding, 10 gap, 14/20 text, 20dp icon. */
    Md,

    /** 16/14 padding, otherwise [Md]. */
    Lg,
}

internal fun raftBannerFill(status: RaftBannerStatus, colors: RaftUiThemeColors): Color =
    when (status) {
        RaftBannerStatus.Info -> colors.infoSoft
        RaftBannerStatus.Warning -> colors.warningSoft
        RaftBannerStatus.Destructive -> colors.dangerSoft
        RaftBannerStatus.Success -> colors.successSoft
        RaftBannerStatus.Default -> colors.fillMuted
    }

@Immutable
internal data class RaftBannerMetrics(val paddingX: Dp, val paddingY: Dp, val gap: Dp, val icon: Dp, val iconTop: Dp)

internal fun raftBannerMetrics(size: RaftBannerSize): RaftBannerMetrics =
    when (size) {
        // `[&>svg]:mt-[calc((1lh-16px)/2)]`: the 16dp icon centred on the 20dp first line.
        RaftBannerSize.Sm -> RaftBannerMetrics(12.dp, 8.dp, 8.dp, 16.dp, 2.dp)
        RaftBannerSize.Md -> RaftBannerMetrics(14.dp, 12.dp, 10.dp, 20.dp, 0.dp)
        RaftBannerSize.Lg -> RaftBannerMetrics(16.dp, 14.dp, 10.dp, 20.dp, 0.dp)
    }

/**
 * raft-ui 0.25 (#677) `sm` compound: with a × the banner keeps
 * `py-[calc((--spacing(8)-1lh)/2+--spacing(1))]`, (32 - 20) / 2 + 4 = 10dp above and below, so
 * the ×'s 32dp pressed fill (overhanging the first line by 6dp) stays 4dp inside the edges.
 */
internal fun raftBannerPaddingY(size: RaftBannerSize, metrics: RaftBannerMetrics, closable: Boolean): Dp =
    if (size == RaftBannerSize.Sm && closable) RaftBannerSmClosablePaddingY else metrics.paddingY

private val RaftBannerSmClosablePaddingY = 10.dp

/**
 * raft-ui 0.8.0 Banner: a notice people read before they act, inside a dialog or a form.
 * A soft tint of its [status] with a 1dp inset `line-hairline` ring and the container
 * radius; never an ink border. The status icon (20dp, 16dp at [RaftBannerSize.Sm]) leads,
 * in `foreground`; [title] is a bold first line, [description] the message in
 * `text-callout` at every size (raft-ui 0.22, #718), never capped in lines. [action] holds at most one
 * 32dp `Default` button (never pink), with a ghost Dismiss before it when the banner can be
 * dismissed: at the end of the last line while the text fits beside it in a wide banner,
 * otherwise on its own line under the text, aligned to the end (raft-ui 0.19). [onDismiss]
 * adds the frameless × of a banner with no [action] (raft-ui `BannerClose`), labelled
 * [dismissLabel] (raft-ui `closeLabel`; the shared "Dismiss" when null).
 *
 * [pending] (raft-ui 0.22, #709): while something is still pending, such as a computer that
 * hasn't connected yet, a spinner takes the icon's place, centred in the icon's column on
 * the first line. Use it in an [RaftBannerStatus.Info] banner: waiting is not a problem.
 *
 * Destructive banners are announced assertively, the others politely (`role="alert"` /
 * `"status"`); [live] false announces none, for a banner that is part of the page rather than
 * news (web Banner `live={false}`). Show at most one banner in one place.
 */
@Composable
fun RaftBanner(
    description: String,
    status: RaftBannerStatus,
    modifier: Modifier = Modifier,
    title: String? = null,
    size: RaftBannerSize = RaftBannerSize.Md,
    showIcon: Boolean = status.glyph != null,
    action: (@Composable RowScope.() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    pending: Boolean = false,
    dismissLabel: String? = null,
) = RaftBanner(
    AnnotatedString(description), status, modifier, title, size, showIcon, action, onDismiss, pending,
    dismissLabel = dismissLabel,
)

/**
 * [RaftBanner] whose [description] carries a text action inside the sentence: a strong
 * TextLink appended with [appendRaftTextLink] ("Remove an inactive machine before adding
 * another. Manage Machines"), not a button and not the [action] row.
 */
@Composable
fun RaftBanner(
    description: AnnotatedString,
    status: RaftBannerStatus,
    modifier: Modifier = Modifier,
    title: String? = null,
    size: RaftBannerSize = RaftBannerSize.Md,
    showIcon: Boolean = status.glyph != null,
    action: (@Composable RowScope.() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    pending: Boolean = false,
    dismissLabel: String? = null,
    live: Boolean = true,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val metrics = raftBannerMetrics(size)
    val text = typography.callout
    val shape = RoundedCornerShape(RaftRadius.Container)
    val glyph = status.glyph.takeIf { showIcon && !pending }
    Row(
        modifier
            .fillMaxWidth()
            .background(raftBannerFill(status, colors), shape)
            .border(RaftStroke.Hairline, colors.lineHairline, shape)
            .padding(horizontal = metrics.paddingX, vertical = raftBannerPaddingY(size, metrics, closable = onDismiss != null && action == null))
            .then(
                if (live) {
                    Modifier.semantics {
                        liveRegion = if (status == RaftBannerStatus.Destructive) LiveRegionMode.Assertive else LiveRegionMode.Polite
                    }
                } else {
                    Modifier
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(metrics.gap),
        verticalAlignment = Alignment.Top,
    ) {
        if (pending) {
            // `*:data-[slot=spinner]:h-lh justify-self-center`: the 12dp spinner centred in the
            // icon's column, one line tall; decorative (`aria-hidden`), the text says what waits.
            val line = with(LocalDensity.current) { text.lineHeight.toDp() }
            Box(Modifier.width(metrics.icon).height(line).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                RaftSpinner(color = colors.foreground)
            }
        } else if (glyph != null) {
            RaftGlyphIcon(glyph, Modifier.padding(top = metrics.iconTop), size = metrics.icon, color = colors.foreground)
        }
        val actionContent: (@Composable () -> Unit)? =
            action?.let { content ->
                {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompositionLocalProvider(
                            LocalRaftContentColor provides colors.foreground,
                            LocalRaftSurfaceColor provides raftBannerFill(status, colors).compositeOver(RaftTheme.surfaceColor),
                        ) { content() }
                    }
                }
            }
        RaftBannerBody(
            title = title?.let { { RaftText(it, style = text.copy(fontWeight = FontWeight.Bold), color = colors.foreground) } },
            description = description,
            textStyle = text,
            action = actionContent,
            modifier = Modifier.weight(1f),
            content =
                content?.let { block ->
                    {
                        CompositionLocalProvider(
                            LocalRaftContentColor provides colors.foreground,
                            LocalRaftSurfaceColor provides raftBannerFill(status, colors).compositeOver(RaftTheme.surfaceColor),
                        ) {
                            Column(Modifier.fillMaxWidth(), content = block)
                        }
                    }
                },
        )
        // raft-ui 0.19 BannerClose: a banner with no button may close with a frameless × at the
        // end of the first line (an action and a close never share a banner).
        if (onDismiss != null && action == null) {
            RaftIconButton(
                onClick = onDismiss,
                tooltip = dismissLabel ?: LocalRaftStrings.current.dismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Md,
                // banner.tsx `close`: `-my-[calc((--spacing(8)-1lh)/2)] -me-icon-inset`. Centred on
                // the first line and taking only that line's height, so a one-line banner stays as
                // tall as without it; its 16dp icon ends on the banner's padding, the 32dp box
                // overhanging it by the 8dp around the icon.
                modifier =
                    Modifier.layout { measurable, constraints ->
                        val line = text.lineHeight.roundToPx()
                        val inset = ((RaftIconButtonSize.Md.box - 16.dp) / 2).roundToPx()
                        val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        layout((placeable.width - inset).coerceAtLeast(0), line) {
                            placeable.place(0, (line - placeable.height) / 2)
                        }
                    },
            ) {
                RaftGlyphIcon(RaftGlyph.X, size = 16.dp)
            }
        }
    }
}

/**
 * raft-ui 0.19 BannerAction placement: the buttons sit at the end of the last line of text,
 * centred on it, while the text fits beside them on one line in a banner at least
 * [RaftBannerInlineActionMinWidth] wide; otherwise they take a line of their own under the
 * text, aligned to the end. (A phone banner is narrower than that, so its buttons always sit
 * on their own line at the end.)
 */
@Composable
private fun RaftBannerBody(
    title: (@Composable () -> Unit)?,
    description: AnnotatedString,
    textStyle: TextStyle,
    action: (@Composable () -> Unit)?,
    modifier: Modifier,
    content: (@Composable () -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    SubcomposeLayout(modifier) { constraints ->
        val width = constraints.maxWidth
        val loose = Constraints(maxWidth = width)
        val titlePlaceable = title?.let { subcompose("title", it).first().measure(loose) }
        val actionPlaceable = action?.let { subcompose("action", it).first().measure(Constraints()) }
        val gap = 8.dp.roundToPx()
        var lastLineCenter = 0f
        var lines = 1
        val inline =
            actionPlaceable != null &&
                width >= RaftBannerInlineActionMinWidth.roundToPx() &&
                run {
                    // Measured at the width left of the buttons: does the text fit there on one line?
                    subcompose("probe") {
                        RaftText(
                            description,
                            style = textStyle,
                            color = colors.foreground,
                            onTextLayout = { layout ->
                                lines = layout.lineCount
                                lastLineCenter = (layout.getLineTop(layout.lineCount - 1) + layout.getLineBottom(layout.lineCount - 1)) / 2f
                            },
                        )
                    }.first().measure(Constraints(maxWidth = (width - actionPlaceable.width - gap).coerceAtLeast(0)))
                    lines == 1
                }
        val descriptionPlaceable =
            subcompose("description") { RaftText(description, style = textStyle, color = colors.foreground) }
                .first()
                .measure(if (inline) Constraints(maxWidth = (width - actionPlaceable!!.width - gap).coerceAtLeast(0)) else loose)
        val titleHeight = titlePlaceable?.height ?: 0
        val textHeight = titleHeight + descriptionPlaceable.height
        val actionTop = 8.dp.roundToPx()
        val height =
            when {
                actionPlaceable == null -> textHeight
                inline -> maxOf(textHeight, titleHeight + lastLineCenter.toInt() + actionPlaceable.height / 2)
                else -> textHeight + actionTop + actionPlaceable.height
            }
        // A [content] block (a confirmation field) sits under everything, full width, `stack-y-4`.
        val contentPlaceable = content?.let { subcompose("content", it).first().measure(loose) }
        val contentGap = 16.dp.roundToPx()
        val totalHeight = height + (contentPlaceable?.let { contentGap + it.height } ?: 0)
        layout(width, totalHeight) {
            contentPlaceable?.place(0, height + contentGap)
            titlePlaceable?.place(0, 0)
            descriptionPlaceable.place(0, titleHeight)
            if (actionPlaceable != null) {
                if (inline) {
                    actionPlaceable.place(width - actionPlaceable.width, titleHeight + lastLineCenter.toInt() - actionPlaceable.height / 2)
                } else {
                    actionPlaceable.place(width - actionPlaceable.width, textHeight + actionTop)
                }
            }
        }
    }
}

/**
 * raft-ui: the narrowest notice whose actions sit beside its text. Below it a [RaftBanner]'s
 * buttons and a [RaftPanelNotice]'s actions take a line of their own under the text.
 */
internal val RaftNoticeInlineActionsMinWidth = 480.dp

/** [RaftNoticeInlineActionsMinWidth] as banner content: 452dp inside a `md` banner's 14dp sides. */
private val RaftBannerInlineActionMinWidth = RaftNoticeInlineActionsMinWidth - raftBannerMetrics(RaftBannerSize.Md).paddingX * 2

/**
 * raft-ui PanelNotice: something in one panel failed. A full-width strip directly under
 * the panel header, no radius, no hairline of its own: the panel header's seam is above
 * it and a `line-seam` below. The [status]'s icon (16dp, in `foreground`; none for
 * `Default`) leads the one message, centred on its first line (raft-ui 0.22, #709: a notice
 * never leads with a status light). The message is semibold `text-callout`, 16dp from the
 * sides on a phone, and always shown in full: a reason the system gives is never clamped
 * (#proj-mobile:#575).
 *
 * [actions] sit on the right, centred on the first line, in a notice at least
 * [RaftNoticeInlineActionsMinWidth] (480dp, where [RaftBanner]'s buttons also leave the text's
 * line). In a narrower notice, such as any on a phone, they take a line of their own under the
 * text, starting where the text starts (not under the icon), so the message keeps the full
 * width (#proj-mobile:#575, web #574; raft-design "Banner › Inside a panel"). [stackActions]
 * puts them there at every width. Either way they are read after the text. Only actions with a
 * label move (Retry, Copy + View logs): with [iconOnlyActions], such as a lone Copy icon button,
 * they stay at the end of the first line at every width, as a lone dismiss × does (raft-design
 * "Banner › Inside a panel", raft-ui 0.116.0).
 * [status] is [RaftBannerStatus.Warning] for something to fix, `Destructive` only for
 * what cannot be undone.
 *
 * [pending] (as [RaftBanner]'s, raft-ui 0.22 #709): while the panel waits on something that
 * resolves by itself, such as data that refreshes once the server recovers, the 12dp spinner
 * takes the icon's place, centred in the 16dp icon column on the first line. It is decorative;
 * the message says what waits. Use it with [RaftBannerStatus.Info]: waiting is not a problem.
 *
 * [details] are further lines under the message, in regular `text-callout` and
 * `foreground-muted` (slock's billing notice: a title, then `font-normal text-foreground-muted`
 * lines in the same PanelNoticeContent).
 */
@Composable
fun RaftPanelNotice(
    message: String,
    modifier: Modifier = Modifier,
    status: RaftBannerStatus = RaftBannerStatus.Warning,
    stackActions: Boolean = false,
    iconOnlyActions: Boolean = false,
    pending: Boolean = false,
    details: List<String> = emptyList(),
    actions: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = RaftTheme.colors
    val seam = colors.lineSeam
    val messageText: @Composable (Modifier) -> Unit = { textModifier ->
        val headline: @Composable (Modifier) -> Unit = { headlineModifier ->
            RaftText(
                message,
                modifier = headlineModifier,
                style = RaftTheme.typography.callout.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
            )
        }
        if (details.isEmpty()) {
            headline(textModifier)
        } else {
            Column(textModifier) {
                headline(Modifier)
                details.forEach { line ->
                    RaftText(
                        line,
                        style = RaftTheme.typography.callout,
                        color = colors.foregroundMuted,
                    )
                }
            }
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val stacked = stackActions || (!iconOnlyActions && maxWidth < RaftNoticeInlineActionsMinWidth)
        Row(
            Modifier
                .fillMaxWidth()
                .background(raftBannerFill(status, colors))
                .drawBehind {
                    val w = RaftStroke.Hairline.toPx()
                    drawLine(seam, Offset(0f, size.height - w / 2f), Offset(size.width, size.height - w / 2f), strokeWidth = w)
                }
                .heightIn(min = 40.dp)
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // `[&>svg]:lead-icon`: the 16dp icon centred on the 20dp first line.
            if (pending) {
                Box(Modifier.width(16.dp).height(20.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                    RaftSpinner(color = colors.foreground)
                }
            } else {
                status.glyph?.let { glyph ->
                    Box(Modifier.height(20.dp), contentAlignment = Alignment.Center) {
                        RaftGlyphIcon(glyph, size = 16.dp, color = colors.foreground)
                    }
                }
            }
            if (stacked && actions != null) {
                // Under the text (web PanelNotice, raft-ui 0.116.0): 10dp below it, a line one 20dp
                // line tall that 32dp controls overhang (`-my-1.5`), so the strip keeps 10dp under
                // it. The same 12dp between actions.
                val noticeRow = this
                Column(Modifier.weight(1f)) {
                    messageText(Modifier)
                    Box(Modifier.padding(top = 10.dp).height(20.dp), contentAlignment = Alignment.CenterStart) {
                        CompositionLocalProvider(LocalRaftSurfaceColor provides raftBannerFill(status, colors).compositeOver(RaftTheme.surfaceColor)) {
                            RaftPanelNoticeStackedActions(Modifier.wrapContentHeight(unbounded = true)) { noticeRow.actions() }
                        }
                    }
                }
                return@Row
            }
            messageText(Modifier.weight(1f))
            if (actions != null) {
                // `-my-1.5`: a 32dp button doesn't make the strip taller; it centres on the first line.
                Box(Modifier.height(20.dp), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalRaftSurfaceColor provides raftBannerFill(status, colors).compositeOver(RaftTheme.surfaceColor)) {
                        Row(
                            Modifier.wrapContentHeight(unbounded = true),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) { actions() }
                    }
                }
            }
        }
    }
}

/**
 * [RaftPanelNotice]'s actions on their own line: a row with 12dp between them, centred on
 * the line, whose first one is pulled out by what it declares ([raftLeadInset]) so what you
 * see starts with the text: a ghost text button's label (12dp, 10 with a leading icon), a ghost
 * icon button's icon box (7dp in the 32dp one); a TextLink declares nothing and starts there
 * itself (raft-ui 0.116.0 PanelNotice: the first frameless button by its `--icon-inset` or
 * `--label-inset`, raft-design #1628).
 */
@Composable
private fun RaftPanelNoticeStackedActions(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val gap = 12.dp.roundToPx()
        val pull = measurables.firstOrNull()?.raftLeadInset?.roundToPx() ?: 0
        var remaining = if (constraints.hasBoundedWidth) constraints.maxWidth else Constraints.Infinity
        val placeables =
            measurables.map { measurable ->
                measurable.measure(Constraints(maxWidth = remaining.coerceAtLeast(0))).also {
                    if (remaining != Constraints.Infinity) remaining -= it.width + gap
                }
            }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        val total = placeables.sumOf { it.width } + gap * (placeables.size - 1).coerceAtLeast(0)
        layout((total - pull).coerceIn(0, constraints.maxWidth), height) {
            var x = -pull
            placeables.forEach {
                it.placeRelative(x, (height - it.height) / 2)
                x += it.width + gap
            }
        }
    }
}
