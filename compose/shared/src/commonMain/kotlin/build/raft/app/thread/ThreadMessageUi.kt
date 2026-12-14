package build.raft.app.thread

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.RaftCoreInternalApi
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.data.MessageUiChartFormat
import build.raft.app.data.MessageUiChartRead
import build.raft.app.data.MessageUiChartSpec
import build.raft.app.data.MessageUiChartType
import build.raft.app.data.MessageUiControlProps
import build.raft.app.data.MessageUiFlexDirection
import build.raft.app.data.MessageUiHtmlTag
import build.raft.app.data.MessageUiLayoutDisplay
import build.raft.app.data.MessageUiSafeStyle
import build.raft.app.data.MessageUiTextAlign
import build.raft.app.data.ResolvedMessageUi
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.ValidatedMessageUiNode
import build.raft.app.data.hasMessageUiMetadata
import build.raft.app.data.messageUiChartDomain
import build.raft.app.data.resolveMessageUiFromMetadata
import build.raft.app.model.ServerId
import build.raft.app.raftArgbHex
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCodeBlock
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftMessageEmbed
import build.raft.designsystem.components.RaftMessageEmbedContent
import build.raft.designsystem.components.RaftMessageEmbedDefaults
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftScrollbar
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal const val MessageUiFrameTestTag = "thread_message_ui_frame"
internal const val MessageUiViewBoxTestTag = "thread_message_ui_view_box"
internal const val MessageUiViewSourceButtonTestTag = "thread_message_ui_view_source"
internal const val MessageUiSourceDialogTestTag = "thread_message_ui_source_dialog"
internal const val MessageUiSourceCodeTestTag = "thread_message_ui_source_code"
internal const val MessageUiInteractiveHintTestTag = "thread_message_ui_interactive_hint"
internal const val MessageUiUnsupportedNoticeTestTag = "thread_message_ui_notice_unsupported"
internal const val MessageUiFailedNoticeTestTag = "thread_message_ui_notice_failed"
internal const val MessageUiChartInvalidTestTag = "thread_message_ui_chart_invalid"
internal const val MessageUiChartLegendTestTag = "thread_message_ui_chart_legend"
internal const val MessageUiChartTruncatedTestTag = "thread_message_ui_chart_truncated"

private val MessageUiMaxViewHeight: Dp = 420.dp

/**
 * Server-scoped feature gate (`message_gen_ui_v0`, `#wg-mobile-sync:#524`,
 * `docs/contracts/message-gen-ui.md`): defaults to `false` so any surface or server where the flag
 * is off or unresolved renders the message's text only, exactly as before.
 */
internal val LocalThreadMessageGenUiEnabled = compositionLocalOf { false }

@OptIn(RaftCoreInternalApi::class)
internal fun threadMessageHasUiMetadata(metadata: Map<String, String>): Boolean =
    hasMessageUiMetadata(metadata)

@OptIn(RaftCoreInternalApi::class)
@Composable
internal fun rememberThreadMessageGenUiEnabled(
    flags: SharedServerFeatureFlags,
    serverId: ServerId?,
): Boolean {
    val revision by key(flags) { flags.snapshotRevision.collectAsState() }
    return remember(flags, serverId, revision) {
        flags.isMessageGenUiEnabled(serverId)
    }
}

/**
 * Generated view slot drawn under a message's normal Markdown text (web `MessageUiSlot.tsx`).
 *
 * When [LocalThreadMessageGenUiEnabled] is `false`, returns immediately without reading metadata or
 * emitting any layout nodes; flipping the flag off dynamically tears down any mounted view.
 */
@OptIn(RaftCoreInternalApi::class)
@Composable
internal fun ThreadMessageUiSlot(
    messageId: String,
    metadata: Map<String, String>,
    agentName: String,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!LocalThreadMessageGenUiEnabled.current) return
    val resolved = remember(metadata) { resolveMessageUiFromMetadata(metadata) } ?: return
    when (resolved) {
        ResolvedMessageUi.Unsupported ->
            MessageUiNotice(
                kind = MessageUiNoticeKind.Unsupported,
                modifier = modifier.threadMessageInlineControl(role = "message_ui"),
            )
        ResolvedMessageUi.Failed ->
            MessageUiNotice(
                kind = MessageUiNoticeKind.Failed,
                modifier = modifier.threadMessageInlineControl(role = "message_ui"),
            )
        is ResolvedMessageUi.Ready ->
            key("$messageId:${resolved.metadata.sourceHash}") {
                MessageUiFrame(
                    agentName = agentName,
                    source = resolved.metadata.source,
                    hasInteractiveEvents = resolved.tree.hasInteractiveEvents,
                    modifier = modifier.threadMessageInlineControl(role = "message_ui"),
                ) {
                    MessageUiSnapshotView(
                        root = resolved.tree.root,
                        onOpenUrl = onOpenUrl,
                    )
                }
            }
    }
}

internal enum class MessageUiNoticeKind {
    Unsupported,
    Failed,
}

/** One-line muted notice under a message's text when its generated view cannot be drawn (web `MessageUiNotice.tsx`). */
@Composable
internal fun MessageUiNotice(
    kind: MessageUiNoticeKind,
    modifier: Modifier = Modifier,
) {
    val text =
        when (kind) {
            MessageUiNoticeKind.Unsupported -> stringResource(Res.string.message_ui_unsupported)
            MessageUiNoticeKind.Failed -> stringResource(Res.string.message_ui_failed)
        }
    val tag =
        when (kind) {
            MessageUiNoticeKind.Unsupported -> MessageUiUnsupportedNoticeTestTag
            MessageUiNoticeKind.Failed -> MessageUiFailedNoticeTestTag
        }
    RaftText(
        text = text,
        style = RaftTheme.typography.caption,
        color = RaftTheme.colors.foregroundMuted,
        modifier = modifier.padding(top = 2.dp).testTag(tag),
    )
}

/**
 * Raft's trusted host frame around an agent-generated view (web `MessageUiFrame.tsx`):
 * - Host header band outside the clipped view box (`Generated view` · `by {agent}` · `View source`).
 * - Bounded, scrollable view box (`maxHeight = 420.dp`) clipped to its own bounds so view content
 *   can never overlap or spoof the host header.
 * - Optional 1-line muted interactive hint when the snapshot declares interactive event handlers.
 * - `View source` modal dialog displaying `metadata.source` in monospace inside `SelectionContainer`.
 */
@Composable
internal fun MessageUiFrame(
    agentName: String,
    source: String,
    hasInteractiveEvents: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    var sourceOpen by remember { mutableStateOf(false) }
    val frameDescription = stringResource(Res.string.message_ui_frame_description, agentName)

    RaftMessageEmbed(
        modifier =
            modifier
                .padding(top = 2.dp)
                .semantics { contentDescription = frameDescription }
                .testTag(MessageUiFrameTestTag),
        maxWidth = RaftMessageEmbedDefaults.ContentMaxWidth,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(colors.fillSubtle)
                    .padding(horizontal = RaftMessageEmbedDefaults.Inset, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftLucideIcon(
                name = RaftLucideIconName.Sparkles,
                color = raftArgbHex(colors.foregroundMuted),
                modifier = Modifier.size(14.dp).clearAndSetSemantics {},
            )
            RaftText(
                text = stringResource(Res.string.message_ui_frame_label),
                style = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
                maxLines = 1,
            )
            RaftText(
                text = stringResource(Res.string.message_ui_frame_by, agentName),
                style = typography.caption,
                color = colors.foregroundMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            RaftButton(
                text = stringResource(Res.string.message_ui_view_source),
                onClick = { sourceOpen = true },
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Compact,
                modifier = Modifier.testTag(MessageUiViewSourceButtonTestTag),
            )
        }
        RaftSeparator()
        RaftMessageEmbedContent {
            val viewScroll = rememberScrollState()
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = MessageUiMaxViewHeight)
                        .clipToBounds()
                        .raftScrollbar(viewScroll)
                        .verticalScroll(viewScroll)
                        .padding(RaftMessageEmbedDefaults.Inset)
                        .testTag(MessageUiViewBoxTestTag),
            ) {
                content()
            }
        }
        if (hasInteractiveEvents) {
            RaftSeparator()
            RaftText(
                text = stringResource(Res.string.message_ui_interactive_hint),
                style = typography.caption,
                color = colors.foregroundMuted,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(colors.fillSubtle)
                        .padding(horizontal = RaftMessageEmbedDefaults.Inset, vertical = 6.dp)
                        .testTag(MessageUiInteractiveHintTestTag),
            )
        }
    }

    if (sourceOpen) {
        val sourceTitle = stringResource(Res.string.message_ui_source_title, agentName)
        val sourceLabel = stringResource(Res.string.message_ui_source_label)
        RaftDialog(
            onDismissRequest = { sourceOpen = false },
            title = sourceTitle,
            size = RaftDialogSize.Lg,
            showClose = true,
            modifier = Modifier.testTag(MessageUiSourceDialogTestTag),
        ) {
            SelectionContainer {
                RaftCodeBlock(
                    text = source,
                    wrap = true,
                    containerRadius = true,
                    modifier =
                        Modifier
                            .semantics { contentDescription = sourceLabel }
                            .testTag(MessageUiSourceCodeTestTag),
                )
            }
        }
    }
}

// ============================================================================
// Pure Compose Validated Snapshot Renderer (Phase 1 Option 2 — Zero WebView/HTML)
// ============================================================================

@OptIn(RaftCoreInternalApi::class)
@Composable
internal fun MessageUiSnapshotView(
    root: ValidatedMessageUiNode?,
    onOpenUrl: (String) -> Unit,
) {
    if (root == null) return
    MessageUiNodeView(
        node = root,
        baseStyle = RaftTheme.typography.callout,
        baseColor = RaftTheme.colors.foreground,
        onOpenUrl = onOpenUrl,
    )
}

@OptIn(RaftCoreInternalApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageUiNodeView(
    node: ValidatedMessageUiNode,
    baseStyle: TextStyle,
    baseColor: Color,
    onOpenUrl: (String) -> Unit,
) {
    when (node) {
        is ValidatedMessageUiNode.Text -> {
            if (node.text.isNotEmpty()) {
                RaftText(text = node.text, style = baseStyle, color = baseColor)
            }
        }
        is ValidatedMessageUiNode.Chart -> {
            MessageUiChartView(chartRead = node.chart)
        }
        is ValidatedMessageUiNode.Element -> {
            if (node.style.display == MessageUiLayoutDisplay.None) return
            val styledBase = applySafeTextStyle(baseStyle, node.style)
            val padModifier =
                node.style.paddingDp?.takeIf { it > 0f }?.let { Modifier.padding(it.dp) } ?: Modifier
            when (node.tag) {
                MessageUiHtmlTag.Hr -> RaftSeparator(modifier = padModifier)
                MessageUiHtmlTag.Br -> Spacer(Modifier.height(4.dp))
                MessageUiHtmlTag.Pre -> {
                    val codeText = remember(node) { collectPlainText(node).trimEnd('\n') }
                    RaftCodeBlock(text = codeText, wrap = true, modifier = padModifier)
                }
                MessageUiHtmlTag.H1,
                MessageUiHtmlTag.H2,
                MessageUiHtmlTag.H3,
                MessageUiHtmlTag.H4,
                MessageUiHtmlTag.H5,
                MessageUiHtmlTag.H6,
                -> {
                    val headingStyle = headingTextStyleFor(node.tag)
                    Box(modifier = padModifier.semantics { heading() }) {
                        MessageUiChildrenLayout(
                            children = node.children,
                            style = node.style,
                            defaultGapDp = 4f,
                            baseStyle = applySafeTextStyle(headingStyle, node.style),
                            baseColor = RaftTheme.colors.foreground,
                            onOpenUrl = onOpenUrl,
                        )
                    }
                }
                MessageUiHtmlTag.Blockquote -> {
                    val colors = RaftTheme.colors
                    Row(
                        modifier = padModifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier
                                .width(RaftStroke.Strong)
                                .fillMaxHeight()
                                .background(colors.lineStrong),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy((node.style.gapDp ?: 6f).dp),
                        ) {
                            MessageUiChildrenLayout(
                                children = node.children,
                                style = node.style,
                                defaultGapDp = 6f,
                                baseStyle = styledBase,
                                baseColor = colors.foregroundMuted,
                                onOpenUrl = onOpenUrl,
                            )
                        }
                    }
                }
                MessageUiHtmlTag.Ul,
                MessageUiHtmlTag.Ol,
                -> {
                    MessageUiListView(
                        element = node,
                        ordered = node.tag == MessageUiHtmlTag.Ol,
                        baseStyle = styledBase,
                        baseColor = baseColor,
                        onOpenUrl = onOpenUrl,
                        modifier = padModifier,
                    )
                }
                MessageUiHtmlTag.Dl -> {
                    Column(
                        modifier = padModifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy((node.style.gapDp ?: 4f).dp),
                    ) {
                        node.children.forEach { child ->
                            if (child is ValidatedMessageUiNode.Element && child.tag == MessageUiHtmlTag.Dt) {
                                MessageUiChildrenLayout(
                                    children = child.children,
                                    style = child.style,
                                    defaultGapDp = 2f,
                                    baseStyle = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                                    baseColor = RaftTheme.colors.foregroundMuted,
                                    onOpenUrl = onOpenUrl,
                                )
                            } else if (child is ValidatedMessageUiNode.Element && child.tag == MessageUiHtmlTag.Dd) {
                                Box(Modifier.padding(bottom = 4.dp)) {
                                    MessageUiChildrenLayout(
                                        children = child.children,
                                        style = child.style,
                                        defaultGapDp = 4f,
                                        baseStyle = styledBase,
                                        baseColor = RaftTheme.colors.foreground,
                                        onOpenUrl = onOpenUrl,
                                    )
                                }
                            } else {
                                MessageUiNodeView(child, styledBase, baseColor, onOpenUrl)
                            }
                        }
                    }
                }
                MessageUiHtmlTag.Table -> {
                    MessageUiTableView(
                        table = node,
                        baseStyle = styledBase,
                        onOpenUrl = onOpenUrl,
                        modifier = padModifier,
                    )
                }
                MessageUiHtmlTag.A -> {
                    MessageUiAnchorView(
                        anchor = node,
                        baseStyle = styledBase,
                        baseColor = baseColor,
                        onOpenUrl = onOpenUrl,
                        modifier = padModifier,
                    )
                }
                MessageUiHtmlTag.Button -> {
                    MessageUiStaticButtonView(node, modifier = padModifier)
                }
                MessageUiHtmlTag.Input -> {
                    MessageUiStaticInputView(node.controlProps, modifier = padModifier)
                }
                MessageUiHtmlTag.Textarea -> {
                    MessageUiStaticTextareaView(node, modifier = padModifier)
                }
                MessageUiHtmlTag.Select -> {
                    MessageUiStaticSelectView(node, modifier = padModifier)
                }
                MessageUiHtmlTag.Progress,
                MessageUiHtmlTag.Meter,
                -> {
                    MessageUiStaticProgressView(node.controlProps?.progressFraction ?: 0f, modifier = padModifier)
                }
                else -> {
                    if (node.tag.isInline && node.children.all(::isPureInlineNode)) {
                        MessageUiInlineGroupView(
                            nodes = listOf(node),
                            baseStyle = baseStyle,
                            baseColor = baseColor,
                            onOpenUrl = onOpenUrl,
                            modifier = padModifier,
                        )
                    } else {
                        Box(modifier = padModifier) {
                            MessageUiChildrenLayout(
                                children = node.children,
                                style = node.style,
                                defaultGapDp = if (node.tag == MessageUiHtmlTag.P) 4f else 8f,
                                baseStyle = styledBase,
                                baseColor = baseColor,
                                onOpenUrl = onOpenUrl,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(RaftCoreInternalApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageUiChildrenLayout(
    children: List<ValidatedMessageUiNode>,
    style: MessageUiSafeStyle,
    defaultGapDp: Float,
    baseStyle: TextStyle,
    baseColor: Color,
    onOpenUrl: (String) -> Unit,
) {
    if (children.isEmpty()) return
    val isHorizontalFlex =
        style.display == MessageUiLayoutDisplay.Flex &&
            style.flexDirection != MessageUiFlexDirection.Column
    val gap = (style.gapDp ?: defaultGapDp).dp

    if (isHorizontalFlex) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            children.forEach { child ->
                MessageUiNodeView(
                    node = child,
                    baseStyle = baseStyle,
                    baseColor = baseColor,
                    onOpenUrl = onOpenUrl,
                )
            }
        }
        return
    }

    // Group consecutive inline children into rich inline runs while placing block children in a Column.
    if (children.all(::isPureInlineNode)) {
        MessageUiInlineGroupView(
            nodes = children,
            baseStyle = baseStyle,
            baseColor = baseColor,
            onOpenUrl = onOpenUrl,
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        var index = 0
        while (index < children.size) {
            val current = children[index]
            if (isPureInlineNode(current)) {
                val start = index
                while (index < children.size && isPureInlineNode(children[index])) {
                    index += 1
                }
                val inlineSlice = children.subList(start, index)
                if (inlineSlice.any(::hasVisibleInlineContent)) {
                    MessageUiInlineGroupView(
                        nodes = inlineSlice,
                        baseStyle = baseStyle,
                        baseColor = baseColor,
                        onOpenUrl = onOpenUrl,
                    )
                }
            } else {
                MessageUiNodeView(
                    node = current,
                    baseStyle = baseStyle,
                    baseColor = baseColor,
                    onOpenUrl = onOpenUrl,
                )
                index += 1
            }
        }
    }
}

@OptIn(RaftCoreInternalApi::class)
private fun isPureInlineNode(node: ValidatedMessageUiNode): Boolean =
    when (node) {
        is ValidatedMessageUiNode.Text -> true
        is ValidatedMessageUiNode.Chart -> false
        is ValidatedMessageUiNode.Element ->
            node.style.display != MessageUiLayoutDisplay.Flex &&
                node.style.display != MessageUiLayoutDisplay.Grid &&
                node.tag.isInline &&
                node.children.all(::isPureInlineNode)
    }

@OptIn(RaftCoreInternalApi::class)
private fun hasVisibleInlineContent(node: ValidatedMessageUiNode): Boolean =
    when (node) {
        is ValidatedMessageUiNode.Text -> node.text.isNotEmpty()
        is ValidatedMessageUiNode.Chart -> true
        is ValidatedMessageUiNode.Element ->
            node.style.display != MessageUiLayoutDisplay.None &&
                (node.tag == MessageUiHtmlTag.Br || node.children.any(::hasVisibleInlineContent))
    }

@OptIn(RaftCoreInternalApi::class)
private fun containsAnchorElement(nodes: List<ValidatedMessageUiNode>): Boolean =
    nodes.any { node ->
        when (node) {
            is ValidatedMessageUiNode.Element ->
                node.tag == MessageUiHtmlTag.A || containsAnchorElement(node.children)
            else -> false
        }
    }

private sealed interface InlineSegment {
    data class RichText(val text: AnnotatedString) : InlineSegment
    data class Anchor(
        val text: AnnotatedString,
        val safeHttpsHref: String?,
    ) : InlineSegment
}

@OptIn(RaftCoreInternalApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageUiInlineGroupView(
    nodes: List<ValidatedMessageUiNode>,
    baseStyle: TextStyle,
    baseColor: Color,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val monoFamily = RaftTheme.typography.monoCode.fontFamily
    if (!containsAnchorElement(nodes)) {
        val annotated =
            remember(nodes, colors.layerCode, monoFamily) {
                buildAnnotatedString {
                    nodes.forEach { appendInlineNode(it, colors.layerCode, monoFamily) }
                }
            }
        if (annotated.text.isNotEmpty()) {
            RaftText(
                text = annotated,
                style = baseStyle,
                color = baseColor,
                modifier = modifier,
            )
        }
        return
    }

    val segments =
        remember(nodes, colors.layerCode, monoFamily) {
            val out = mutableListOf<InlineSegment>()
            var currentBuilder: AnnotatedString.Builder? = null
            fun flushBuilder() {
                val built = currentBuilder?.toAnnotatedString()
                currentBuilder = null
                if (built != null && built.text.isNotEmpty()) {
                    out += InlineSegment.RichText(built)
                }
            }
            fun collectSegments(list: List<ValidatedMessageUiNode>, inheritedStyle: SpanStyle?) {
                for (node in list) {
                    when (node) {
                        is ValidatedMessageUiNode.Text -> {
                            if (node.text.isNotEmpty()) {
                                val b = currentBuilder ?: AnnotatedString.Builder().also { currentBuilder = it }
                                if (inheritedStyle != null) {
                                    b.withStyle(inheritedStyle) { append(node.text) }
                                } else {
                                    b.append(node.text)
                                }
                            }
                        }
                        is ValidatedMessageUiNode.Chart -> Unit
                        is ValidatedMessageUiNode.Element -> {
                            if (node.style.display == MessageUiLayoutDisplay.None) continue
                            if (node.tag == MessageUiHtmlTag.A) {
                                flushBuilder()
                                val anchorText =
                                    buildAnnotatedString {
                                        val span = spanStyleForInlineTag(node, colors.layerCode, monoFamily)
                                        val merged = inheritedStyle?.merge(span) ?: span
                                        if (merged != null) {
                                            withStyle(merged) {
                                                node.children.forEach { appendInlineNode(it, colors.layerCode, monoFamily) }
                                            }
                                        } else {
                                            node.children.forEach { appendInlineNode(it, colors.layerCode, monoFamily) }
                                        }
                                    }
                                if (anchorText.text.isNotEmpty()) {
                                    out += InlineSegment.Anchor(anchorText, node.safeHttpsHref)
                                }
                            } else if (node.tag == MessageUiHtmlTag.Br) {
                                val b = currentBuilder ?: AnnotatedString.Builder().also { currentBuilder = it }
                                b.append("\n")
                            } else {
                                val span = spanStyleForInlineTag(node, colors.layerCode, monoFamily)
                                val merged =
                                    when {
                                        inheritedStyle != null && span != null -> inheritedStyle.merge(span)
                                        else -> inheritedStyle ?: span
                                    }
                                collectSegments(node.children, merged)
                            }
                        }
                    }
                }
            }
            collectSegments(nodes, null)
            flushBuilder()
            out
        }

    if (segments.isEmpty()) return
    if (segments.size == 1 && segments[0] is InlineSegment.Anchor) {
        val anchor = segments[0] as InlineSegment.Anchor
        MessageUiAnchorText(
            text = anchor.text,
            safeHttpsHref = anchor.safeHttpsHref,
            baseStyle = baseStyle,
            baseColor = baseColor,
            onOpenUrl = onOpenUrl,
            modifier = modifier,
        )
        return
    }
    FlowRow(
        modifier = modifier,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEach { segment ->
            when (segment) {
                is InlineSegment.RichText ->
                    RaftText(text = segment.text, style = baseStyle, color = baseColor)
                is InlineSegment.Anchor ->
                    MessageUiAnchorText(
                        text = segment.text,
                        safeHttpsHref = segment.safeHttpsHref,
                        baseStyle = baseStyle,
                        baseColor = baseColor,
                        onOpenUrl = onOpenUrl,
                    )
            }
        }
    }
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiAnchorView(
    anchor: ValidatedMessageUiNode.Element,
    baseStyle: TextStyle,
    baseColor: Color,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val monoFamily = RaftTheme.typography.monoCode.fontFamily
    val label =
        remember(anchor, colors.layerCode, monoFamily) {
            buildAnnotatedString {
                anchor.children.forEach { appendInlineNode(it, colors.layerCode, monoFamily) }
            }
        }
    val textToShow =
        if (label.text.isNotEmpty()) {
            label
        } else {
            AnnotatedString(remember(anchor) { collectPlainText(anchor) })
        }
    if (textToShow.text.isEmpty()) return
    MessageUiAnchorText(
        text = textToShow,
        safeHttpsHref = anchor.safeHttpsHref,
        baseStyle = baseStyle,
        baseColor = baseColor,
        onOpenUrl = onOpenUrl,
        modifier = modifier,
    )
}

/**
 * Rule C (`https`-only links):
 * - Valid `https://` links render in `foregroundLink` with underline and invoke [onOpenUrl].
 * - Invalid or non-`https` links (`javascript:`, `data:`, `http://`, relative, missing `href`)
 *   have `safeHttpsHref == null` and render as plain literal text with NO click handler.
 */
@Composable
private fun MessageUiAnchorText(
    text: AnnotatedString,
    safeHttpsHref: String?,
    baseStyle: TextStyle,
    baseColor: Color,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (safeHttpsHref != null) {
        val linkColor = RaftTheme.colors.foregroundLink
        RaftText(
            text = text,
            style = baseStyle.copy(textDecoration = TextDecoration.Underline),
            color = linkColor,
            modifier =
                modifier.raftClickable(
                    role = Role.Button,
                    onClick = { onOpenUrl(safeHttpsHref) },
                ),
        )
    } else {
        RaftText(
            text = text,
            style = baseStyle,
            color = baseColor,
            modifier = modifier,
        )
    }
}

@OptIn(RaftCoreInternalApi::class)
private fun AnnotatedString.Builder.appendInlineNode(
    node: ValidatedMessageUiNode,
    codeBackground: Color,
    monoFamily: FontFamily?,
) {
    when (node) {
        is ValidatedMessageUiNode.Text -> append(node.text)
        is ValidatedMessageUiNode.Chart -> Unit
        is ValidatedMessageUiNode.Element -> {
            if (node.style.display == MessageUiLayoutDisplay.None) return
            if (node.tag == MessageUiHtmlTag.Br) {
                append("\n")
                return
            }
            val span = spanStyleForInlineTag(node, codeBackground, monoFamily)
            if (span != null) {
                withStyle(span) {
                    node.children.forEach { appendInlineNode(it, codeBackground, monoFamily) }
                }
            } else {
                node.children.forEach { appendInlineNode(it, codeBackground, monoFamily) }
            }
        }
    }
}

@OptIn(RaftCoreInternalApi::class)
private fun spanStyleForInlineTag(
    element: ValidatedMessageUiNode.Element,
    codeBackground: Color,
    monoFamily: FontFamily?,
): SpanStyle? {
    val style = element.style
    return when (element.tag) {
        MessageUiHtmlTag.Strong, MessageUiHtmlTag.B ->
            SpanStyle(
                fontWeight = FontWeight.Bold,
                fontStyle = if (style.italic) FontStyle.Italic else null,
                fontFamily = if (style.monospace) monoFamily else null,
            )
        MessageUiHtmlTag.Em, MessageUiHtmlTag.I ->
            SpanStyle(
                fontStyle = FontStyle.Italic,
                fontWeight = if (style.bold) FontWeight.SemiBold else null,
                fontFamily = if (style.monospace) monoFamily else null,
            )
        MessageUiHtmlTag.U ->
            SpanStyle(textDecoration = TextDecoration.Underline)
        MessageUiHtmlTag.S, MessageUiHtmlTag.Del ->
            SpanStyle(textDecoration = TextDecoration.LineThrough)
        MessageUiHtmlTag.Code, MessageUiHtmlTag.Kbd ->
            SpanStyle(
                fontFamily = monoFamily,
                fontSize = 12.5.sp,
                background = codeBackground,
            )
        MessageUiHtmlTag.Small ->
            SpanStyle(fontSize = 12.sp)
        MessageUiHtmlTag.Sub ->
            SpanStyle(fontSize = 11.sp, baselineShift = BaselineShift.Subscript)
        MessageUiHtmlTag.Sup ->
            SpanStyle(fontSize = 11.sp, baselineShift = BaselineShift.Superscript)
        else ->
            if (style.bold || style.italic || style.monospace) {
                SpanStyle(
                    fontWeight = if (style.bold) FontWeight.SemiBold else null,
                    fontStyle = if (style.italic) FontStyle.Italic else null,
                    fontFamily = if (style.monospace) monoFamily else null,
                )
            } else {
                null
            }
    }
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun headingTextStyleFor(tag: MessageUiHtmlTag): TextStyle {
    val typography = RaftTheme.typography
    return when (tag) {
        MessageUiHtmlTag.H1 -> typography.title
        MessageUiHtmlTag.H2 -> typography.headline
        MessageUiHtmlTag.H3 -> typography.cardTitle
        MessageUiHtmlTag.H4 -> typography.subhead.copy(fontWeight = FontWeight.SemiBold)
        MessageUiHtmlTag.H5, MessageUiHtmlTag.H6 -> typography.callout.copy(fontWeight = FontWeight.SemiBold)
        else -> typography.callout
    }
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun applySafeTextStyle(base: TextStyle, style: MessageUiSafeStyle): TextStyle {
    var result = base
    if (style.bold) result = result.copy(fontWeight = FontWeight.SemiBold)
    if (style.italic) result = result.copy(fontStyle = FontStyle.Italic)
    if (style.monospace) result = result.copy(fontFamily = RaftTheme.typography.monoCode.fontFamily)
    when (style.textAlign) {
        MessageUiTextAlign.Center -> result = result.copy(textAlign = TextAlign.Center)
        MessageUiTextAlign.End -> result = result.copy(textAlign = TextAlign.End)
        MessageUiTextAlign.Start -> result = result.copy(textAlign = TextAlign.Start)
        null -> Unit
    }
    return result
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiListView(
    element: ValidatedMessageUiNode.Element,
    ordered: Boolean,
    baseStyle: TextStyle,
    baseColor: Color,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy((element.style.gapDp ?: 4f).dp),
    ) {
        var itemIndex = 0
        element.children.forEach { child ->
            if (child is ValidatedMessageUiNode.Element && child.tag == MessageUiHtmlTag.Li) {
                if (child.style.display == MessageUiLayoutDisplay.None) return@forEach
                itemIndex += 1
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    RaftText(
                        text = if (ordered) "$itemIndex." else "•",
                        style = if (ordered) typography.monoMeta else baseStyle,
                        color = colors.foregroundMuted,
                    )
                    Box(Modifier.weight(1f)) {
                        MessageUiChildrenLayout(
                            children = child.children,
                            style = child.style,
                            defaultGapDp = 4f,
                            baseStyle = applySafeTextStyle(baseStyle, child.style),
                            baseColor = baseColor,
                            onOpenUrl = onOpenUrl,
                        )
                    }
                }
            } else {
                MessageUiNodeView(child, baseStyle, baseColor, onOpenUrl)
            }
        }
    }
}

private data class ParsedTableRow(
    val cells: List<ValidatedMessageUiNode.Element>,
    val isHeader: Boolean,
)

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiTableView(
    table: ValidatedMessageUiNode.Element,
    baseStyle: TextStyle,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val (captionNode, rows) =
        remember(table) {
            var caption: ValidatedMessageUiNode.Element? = null
            val collected = mutableListOf<ParsedTableRow>()
            fun collectTr(tr: ValidatedMessageUiNode.Element, defaultHeader: Boolean) {
                if (tr.style.display == MessageUiLayoutDisplay.None) return
                val cells =
                    tr.children.filterIsInstance<ValidatedMessageUiNode.Element>().filter {
                        (it.tag == MessageUiHtmlTag.Th || it.tag == MessageUiHtmlTag.Td) &&
                            it.style.display != MessageUiLayoutDisplay.None
                    }
                if (cells.isNotEmpty()) {
                    val headerRow = defaultHeader || cells.all { it.tag == MessageUiHtmlTag.Th }
                    collected += ParsedTableRow(cells = cells, isHeader = headerRow)
                }
            }
            for (child in table.children) {
                if (child !is ValidatedMessageUiNode.Element) continue
                if (child.style.display == MessageUiLayoutDisplay.None) continue
                when (child.tag) {
                    MessageUiHtmlTag.Caption -> if (caption == null) caption = child
                    MessageUiHtmlTag.Thead ->
                        child.children.filterIsInstance<ValidatedMessageUiNode.Element>()
                            .filter { it.tag == MessageUiHtmlTag.Tr }
                            .forEach { collectTr(it, defaultHeader = true) }
                    MessageUiHtmlTag.Tbody, MessageUiHtmlTag.Tfoot ->
                        child.children.filterIsInstance<ValidatedMessageUiNode.Element>()
                            .filter { it.tag == MessageUiHtmlTag.Tr }
                            .forEach { collectTr(it, defaultHeader = false) }
                    MessageUiHtmlTag.Tr -> collectTr(child, defaultHeader = false)
                    else -> Unit
                }
            }
            caption to collected
        }

    if (rows.isEmpty() && captionNode == null) return
    val columnCount = remember(rows) { rows.maxOfOrNull { it.cells.size } ?: 0 }
    val shape = RoundedCornerShape(RaftRadius.Control)
    val horizontalScroll = rememberScrollState()

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (captionNode != null) {
            MessageUiChildrenLayout(
                children = captionNode.children,
                style = captionNode.style,
                defaultGapDp = 2f,
                baseStyle = typography.caption.copy(fontWeight = FontWeight.SemiBold),
                baseColor = colors.foregroundMuted,
                onOpenUrl = onOpenUrl,
            )
        }
        if (columnCount > 0) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(horizontalScroll),
            ) {
                Column(
                    modifier =
                        Modifier
                            .clip(shape)
                            .border(RaftStroke.Hairline, colors.lineHairline, shape),
                ) {
                    rows.forEachIndexed { rowIndex, row ->
                        Row(
                            modifier =
                                Modifier
                                    .height(IntrinsicSize.Min)
                                    .background(if (row.isHeader) colors.fillSubtle else colors.layerCard),
                        ) {
                            for (colIndex in 0 until columnCount) {
                                val cell = row.cells.getOrNull(colIndex)
                                val isHeaderCell = row.isHeader || cell?.tag == MessageUiHtmlTag.Th
                                Box(
                                    modifier =
                                        Modifier
                                            .widthIn(min = 72.dp, max = 240.dp)
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    if (cell != null) {
                                        MessageUiChildrenLayout(
                                            children = cell.children,
                                            style = cell.style,
                                            defaultGapDp = 2f,
                                            baseStyle =
                                                if (isHeaderCell) {
                                                    applySafeTextStyle(
                                                        typography.footnote.copy(fontWeight = FontWeight.Bold),
                                                        cell.style,
                                                    )
                                                } else {
                                                    applySafeTextStyle(baseStyle, cell.style)
                                                },
                                            baseColor = if (isHeaderCell) colors.foregroundMuted else colors.foreground,
                                            onOpenUrl = onOpenUrl,
                                        )
                                    }
                                }
                                if (colIndex < columnCount - 1) {
                                    Box(
                                        Modifier
                                            .width(RaftStroke.Hairline)
                                            .fillMaxHeight()
                                            .background(colors.lineHairline),
                                    )
                                }
                            }
                        }
                        if (rowIndex < rows.lastIndex) {
                            RaftSeparator()
                        }
                    }
                }
            }
        }
    }
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiStaticButtonView(
    button: ValidatedMessageUiNode.Element,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val disabled = button.controlProps?.disabled == true
    val label = remember(button) { collectPlainText(button).trim() }
    val shape = RoundedCornerShape(RaftRadius.Control)
    Box(
        modifier =
            modifier
                .background(colors.layerCard, shape)
                .border(RaftStroke.Hairline, if (disabled) colors.lineHairline else colors.lineStrong, shape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        RaftText(
            text = label,
            style = typography.control.copy(fontWeight = FontWeight.SemiBold),
            color = if (disabled) colors.foregroundDisabled else colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiStaticInputView(
    props: MessageUiControlProps?,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val type = props?.inputType.orEmpty()
    if (type == "hidden") return
    when (type) {
        "checkbox" -> {
            val checked = props?.checked == true
            val shape = RoundedCornerShape(RaftRadius.Sticker)
            Box(
                modifier =
                    modifier
                        .size(16.dp)
                        .background(if (checked) colors.foreground else colors.layerCard, shape)
                        .border(RaftStroke.Hairline, if (checked) colors.foreground else colors.lineStrong, shape),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    RaftText(
                        text = "✓",
                        style = typography.label,
                        color = colors.layerCard,
                    )
                }
            }
        }
        "radio" -> {
            val checked = props?.checked == true
            Box(
                modifier =
                    modifier
                        .size(16.dp)
                        .background(colors.layerCard, CircleShape)
                        .border(RaftStroke.Hairline, if (checked) colors.foreground else colors.lineStrong, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Box(Modifier.size(8.dp).background(colors.foreground, CircleShape))
                }
            }
        }
        "range" -> {
            MessageUiStaticProgressView(
                fraction = props?.progressFraction ?: 0.5f,
                modifier = modifier,
            )
        }
        "button", "submit", "reset" -> {
            val label = props?.value.orEmpty()
            val shape = RoundedCornerShape(RaftRadius.Control)
            Box(
                modifier =
                    modifier
                        .background(colors.layerCard, shape)
                        .border(RaftStroke.Hairline, colors.lineStrong, shape)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                RaftText(
                    text = label,
                    style = typography.control.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground,
                    maxLines = 1,
                )
            }
        }
        else -> {
            val value = props?.value
            val placeholder = props?.placeholder
            val text = if (!value.isNullOrEmpty()) value else placeholder.orEmpty()
            val isPlaceholder = value.isNullOrEmpty() && !placeholder.isNullOrEmpty()
            val shape = RoundedCornerShape(RaftRadius.Control)
            Box(
                modifier =
                    modifier
                        .widthIn(min = 96.dp)
                        .background(colors.fillMuted, shape)
                        .border(RaftStroke.Hairline, colors.lineHairline, shape)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                RaftText(
                    text = text,
                    style = typography.callout,
                    color = if (isPlaceholder) colors.foregroundHint else colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiStaticTextareaView(
    textarea: ValidatedMessageUiNode.Element,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val value = textarea.controlProps?.value ?: remember(textarea) { collectPlainText(textarea) }.takeIf { it.isNotEmpty() }
    val placeholder = textarea.controlProps?.placeholder
    val text = value ?: placeholder.orEmpty()
    val isPlaceholder = value == null && !placeholder.isNullOrEmpty()
    val shape = RoundedCornerShape(RaftRadius.Control)
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .background(colors.fillMuted, shape)
                .border(RaftStroke.Hairline, colors.lineHairline, shape)
                .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        RaftText(
            text = text,
            style = typography.callout,
            color = if (isPlaceholder) colors.foregroundHint else colors.foreground,
        )
    }
}

@OptIn(RaftCoreInternalApi::class)
@Composable
private fun MessageUiStaticSelectView(
    select: ValidatedMessageUiNode.Element,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val selectedLabel =
        remember(select) {
            val options =
                select.children.filterIsInstance<ValidatedMessageUiNode.Element>()
                    .filter { it.tag == MessageUiHtmlTag.Option }
            val desiredValue = select.controlProps?.value
            val chosen =
                options.firstOrNull { it.controlProps?.selected == true }
                    ?: desiredValue?.let { target ->
                        options.firstOrNull { opt ->
                            (opt.controlProps?.value ?: collectPlainText(opt).trim()) == target
                        }
                    }
                    ?: options.firstOrNull()
            chosen?.let { collectPlainText(it).trim() }.orEmpty()
        }
    val shape = RoundedCornerShape(RaftRadius.Control)
    Row(
        modifier =
            modifier
                .background(colors.fillMuted, shape)
                .border(RaftStroke.Hairline, colors.lineHairline, shape)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            text = selectedLabel,
            style = typography.callout,
            color = colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        RaftText(
            text = "▾",
            style = typography.caption,
            color = colors.foregroundMuted,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
private fun MessageUiStaticProgressView(
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val clamped = fraction.coerceIn(0f, 1f)
    val shape = RoundedCornerShape(RaftRadius.Chip)
    Box(
        modifier =
            modifier
                .widthIn(min = 96.dp)
                .fillMaxWidth()
                .height(8.dp)
                .clip(shape)
                .background(colors.fillMuted, shape),
    ) {
        Box(
            Modifier
                .fillMaxWidth(clamped)
                .fillMaxHeight()
                .background(colors.infoStrong, shape),
        )
    }
}

@OptIn(RaftCoreInternalApi::class)
private fun collectPlainText(node: ValidatedMessageUiNode): String =
    buildString {
        fun visit(current: ValidatedMessageUiNode) {
            when (current) {
                is ValidatedMessageUiNode.Text -> append(current.text)
                is ValidatedMessageUiNode.Chart -> Unit
                is ValidatedMessageUiNode.Element -> {
                    if (current.style.display == MessageUiLayoutDisplay.None) return
                    if (current.tag == MessageUiHtmlTag.Br) {
                        append('\n')
                    } else {
                        current.children.forEach(::visit)
                    }
                }
            }
        }
        visit(node)
    }

// ============================================================================
// Native Compose `<Chart>` (`line` / `bar` / `area`) — `MessageUiChart.tsx`
// ============================================================================

private val MessageUiChartSeriesColors: List<Color> =
    listOf(
        RaftUiPalette.paletteLavender600,
        RaftUiPalette.paletteOrange600,
        RaftUiPalette.palettePink500,
        RaftUiPalette.paletteYellow600,
        RaftUiPalette.paletteCyan500,
        RaftUiPalette.paletteRed500,
    )

private const val CHART_TOP_DP = 8f
private const val CHART_RIGHT_DP = 8f
private const val CHART_BOTTOM_DP = 24f
private const val CHART_X_LABEL_SLOT_DP = 56f
private const val CHART_X_LABEL_MAX_CHARS = 9
private const val CHART_MARKERS_UP_TO_ROWS = 40

@OptIn(RaftCoreInternalApi::class)
@Composable
internal fun MessageUiChartView(
    chartRead: MessageUiChartRead,
    modifier: Modifier = Modifier,
) {
    when (chartRead) {
        is MessageUiChartRead.Invalid -> {
            RaftText(
                text = stringResource(Res.string.message_ui_chart_invalid, chartRead.reason),
                style = RaftTheme.typography.caption,
                color = RaftTheme.colors.foreground,
                modifier = modifier.testTag(MessageUiChartInvalidTestTag),
            )
        }
        is MessageUiChartRead.Valid -> {
            MessageUiChartPlot(spec = chartRead.spec, modifier = modifier)
        }
    }
}

@OptIn(RaftCoreInternalApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageUiChartPlot(
    spec: MessageUiChartSpec,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val localeTag = rememberRaftUiLocaleTag()

    val domain = remember(spec) { messageUiChartDomain(spec) }
    val tickLabels = remember(domain.ticks, spec.format) { domain.ticks.map { formatChartValue(it, spec.format) } }
    val tickStyle = typography.monoMeta.copy(fontSize = 11.sp, lineHeight = 14.sp)
    val xLabelStyle = typography.caption.copy(fontSize = 11.sp, lineHeight = 14.sp)

    val leftGutterDp =
        remember(tickLabels, tickStyle, density, measurer) {
            with(density) {
                val widestPx =
                    tickLabels.maxOfOrNull { label ->
                        measurer.measure(label, style = tickStyle, maxLines = 1, softWrap = false).size.width
                    } ?: 0
                (widestPx.toDp() + 10.dp).coerceIn(28.dp, 76.dp)
            }
        }

    val kindLabel =
        stringResource(
            when (spec.type) {
                MessageUiChartType.Line -> Res.string.message_ui_chart_kind_line
                MessageUiChartType.Bar -> Res.string.message_ui_chart_kind_bar
                MessageUiChartType.Area -> Res.string.message_ui_chart_kind_area
            },
        )
    val rows = spec.labels.size
    val seriesNames = remember(spec.series, localeTag) { formatChartSeriesList(spec.series.map { it.key }, localeTag) }
    val summary =
        stringResource(
            if (rows == 1) Res.string.message_ui_chart_summary_one else Res.string.message_ui_chart_summary_other,
            kindLabel,
            seriesNames,
            rows,
        )
    val a11yDescription = if (spec.title != null) "${spec.title}. $summary" else summary

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (spec.title != null) {
            RaftText(
                text = spec.title,
                style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
            )
        }
        if (spec.yLabel != null) {
            RaftText(
                text = spec.yLabel,
                style = typography.caption,
                color = colors.foregroundMuted,
            )
        }

        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(spec.height.dp)
                    .semantics { contentDescription = a11yDescription }
                    .testTag("thread_message_ui_chart_${spec.type.wire}"),
        ) {
            val totalWidthDp = maxWidth.value.coerceAtLeast(200f)
            val totalHeightDp = spec.height.toFloat()
            val leftDp = leftGutterDp.value
            val plotWidthDp = (totalWidthDp - leftDp - CHART_RIGHT_DP).coerceAtLeast(40f)
            val plotHeightDp = (totalHeightDp - CHART_TOP_DP - CHART_BOTTOM_DP).coerceAtLeast(40f)
            val span = (domain.high - domain.low).takeIf { it > 0.0 } ?: 1.0

            fun yDpOf(value: Double): Float =
                CHART_TOP_DP + plotHeightDp * (1.0 - (value - domain.low) / span).toFloat()

            val bandDp = plotWidthDp / rows.coerceAtLeast(1)
            fun xCenterDpOf(row: Int): Float = leftDp + bandDp * (row + 0.5f)

            val lineHairlineColor = colors.lineHairline
            val lineStrongColor = colors.lineStrong
            val cardSurfaceColor = colors.layerCard

            Canvas(modifier = Modifier.matchParentSize()) {
                val leftPx = leftDp.dp.toPx()
                val rightEdgePx = (totalWidthDp - CHART_RIGHT_DP).dp.toPx()
                val plotWidthPx = (rightEdgePx - leftPx).coerceAtLeast(1f)
                val topPx = CHART_TOP_DP.dp.toPx()
                val plotHeightPx = plotHeightDp.dp.toPx()
                val bandPx = plotWidthPx / rows.coerceAtLeast(1)

                fun yPxOf(value: Double): Float =
                    topPx + plotHeightPx * (1.0 - (value - domain.low) / span).toFloat()

                fun xPxOf(row: Int): Float = leftPx + bandPx * (row + 0.5f)

                val baselinePx = yPxOf(0.0.coerceIn(domain.low, domain.high))

                // Horizontal grid lines (`line-strong` on 0 baseline, `line-hairline` on other ticks).
                for (tick in domain.ticks) {
                    val y = floor(yPxOf(tick)) + 0.5f
                    drawLine(
                        color = if (tick == 0.0) lineStrongColor else lineHairlineColor,
                        start = Offset(leftPx, y),
                        end = Offset(rightEdgePx, y),
                        strokeWidth = 1.dp.toPx(),
                    )
                }

                if (spec.type == MessageUiChartType.Bar) {
                    val maxSinglePx = 40.dp.toPx()
                    val groupPx = min(bandPx * 0.72f, if (spec.stacked) maxSinglePx else maxSinglePx * spec.series.size)
                    val gapPx = if (!spec.stacked && groupPx / spec.series.size >= 5.dp.toPx()) 2.dp.toPx() else 0f
                    val barWidthPx =
                        if (spec.stacked) {
                            groupPx
                        } else {
                            max(1f, (groupPx - gapPx * (spec.series.size - 1)) / spec.series.size)
                        }
                    val maxRadiusPx = 4.dp.toPx()
                    val stackGapPx = 2.dp.toPx()

                    for (row in 0 until rows) {
                        var stackedTo = 0.0
                        spec.series.forEachIndexed { seriesIndex, one ->
                            val value = one.values[row] ?: return@forEachIndexed
                            val color = MessageUiChartSeriesColors[seriesIndex % MessageUiChartSeriesColors.size]
                            val x = xPxOf(row) - groupPx / 2f + if (spec.stacked) 0f else seriesIndex * (barWidthPx + gapPx)
                            val from = if (spec.stacked) yPxOf(stackedTo) else baselinePx
                            val to = if (spec.stacked) yPxOf(stackedTo + value) else yPxOf(value)
                            stackedTo += value
                            if (abs(from - to) < 0.5f) return@forEachIndexed

                            if (spec.stacked) {
                                val topY = min(from, to + stackGapPx)
                                val bottomY = max(from, topY)
                                if (bottomY > topY) {
                                    drawRect(
                                        color = color,
                                        topLeft = Offset(x, topY),
                                        size = Size(barWidthPx, bottomY - topY),
                                    )
                                }
                            } else {
                                val topY = min(from, to)
                                val bottomY = max(from, to)
                                val radius = min(maxRadiusPx, min(barWidthPx / 2f, bottomY - topY))
                                val roundRect =
                                    if (to < from) {
                                        RoundRect(
                                            rect = Rect(x, topY, x + barWidthPx, bottomY),
                                            topLeft = CornerRadius(radius, radius),
                                            topRight = CornerRadius(radius, radius),
                                        )
                                    } else {
                                        RoundRect(
                                            rect = Rect(x, topY, x + barWidthPx, bottomY),
                                            bottomLeft = CornerRadius(radius, radius),
                                            bottomRight = CornerRadius(radius, radius),
                                        )
                                    }
                                val path = Path().apply { addRoundRect(roundRect) }
                                drawPath(path = path, color = color)
                            }
                        }
                    }
                } else {
                    val floors = DoubleArray(rows)
                    val strokePx = 2.dp.toPx()
                    val pointRadiusPx = 3.dp.toPx()
                    val pointRingPx = 1.5.dp.toPx()

                    spec.series.forEachIndexed { seriesIndex, one ->
                        val color = MessageUiChartSeriesColors[seriesIndex % MessageUiChartSeriesColors.size]
                        val points: List<Offset?> =
                            List(rows) { row ->
                                val v = one.values[row]
                                if (spec.stacked) {
                                    Offset(xPxOf(row), yPxOf(floors[row] + (v ?: 0.0)))
                                } else if (v == null) {
                                    null
                                } else {
                                    Offset(xPxOf(row), yPxOf(v))
                                }
                            }

                        if (spec.type == MessageUiChartType.Area) {
                            val runRows = ArrayList<Int>()
                            fun flushAreaRun() {
                                if (runRows.isNotEmpty()) {
                                    val areaPath =
                                        Path().apply {
                                            val firstRow = runRows.first()
                                            val firstPt = points[firstRow]!!
                                            moveTo(firstPt.x, firstPt.y)
                                            for (i in 1 until runRows.size) {
                                                val pt = points[runRows[i]]!!
                                                lineTo(pt.x, pt.y)
                                            }
                                            for (i in runRows.indices.reversed()) {
                                                val r = runRows[i]
                                                val baseY = if (spec.stacked) yPxOf(floors[r]) else baselinePx
                                                lineTo(xPxOf(r), baseY)
                                            }
                                            close()
                                        }
                                    drawPath(
                                        path = areaPath,
                                        color = color.copy(alpha = if (spec.stacked) 0.45f else 0.18f),
                                    )
                                    runRows.clear()
                                }
                            }
                            for (row in 0 until rows) {
                                if (points[row] != null) runRows += row else flushAreaRun()
                            }
                            flushAreaRun()
                        }

                        val linePath = Path()
                        var drawing = false
                        for (pt in points) {
                            if (pt == null) {
                                drawing = false
                                continue
                            }
                            if (drawing) linePath.lineTo(pt.x, pt.y) else linePath.moveTo(pt.x, pt.y)
                            drawing = true
                        }
                        drawPath(
                            path = linePath,
                            color = color,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )

                        if (rows <= CHART_MARKERS_UP_TO_ROWS) {
                            for (row in 0 until rows) {
                                val pt = points[row] ?: continue
                                if (one.values[row] == null) continue
                                drawCircle(color = cardSurfaceColor, radius = pointRadiusPx + pointRingPx / 2f, center = pt)
                                drawCircle(color = color, radius = pointRadiusPx, center = pt)
                            }
                        }

                        if (spec.stacked) {
                            for (row in 0 until rows) {
                                floors[row] += one.values[row] ?: 0.0
                            }
                        }
                    }
                }
            }

            // Y-axis tick labels aligned to each grid line.
            domain.ticks.forEachIndexed { index, tick ->
                val yDp = (yDpOf(tick) - 7f).coerceAtLeast(0f)
                Box(
                    modifier =
                        Modifier
                            .width((leftDp - 6f).coerceAtLeast(16f).dp)
                            .offset { IntOffset(0, yDp.dp.roundToPx()) }
                            .clearAndSetSemantics {},
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    RaftText(
                        text = tickLabels[index],
                        style = tickStyle,
                        color = colors.foregroundMuted,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            // X-axis sampled category labels along the bottom strip.
            val maxSlots = max(1, floor(plotWidthDp / CHART_X_LABEL_SLOT_DP).toInt())
            val labelEvery = max(1, ceil(rows.toDouble() / maxSlots.toDouble()).toInt())
            val labelSlotWidthDp = min(bandDp * labelEvery, 72f).coerceAtLeast(24f)
            val bottomLabelYDp = (totalHeightDp - 18f).coerceAtLeast(0f)
            spec.labels.forEachIndexed { row, rawLabel ->
                if (row % labelEvery == 0 && rawLabel.isNotEmpty()) {
                    val shortLabel = truncateChartLabel(rawLabel, CHART_X_LABEL_MAX_CHARS)
                    val xStartDp = (xCenterDpOf(row) - labelSlotWidthDp / 2f).coerceIn(leftDp, (totalWidthDp - labelSlotWidthDp).coerceAtLeast(leftDp))
                    Box(
                        modifier =
                            Modifier
                                .width(labelSlotWidthDp.dp)
                                .offset { IntOffset(xStartDp.dp.roundToPx(), bottomLabelYDp.dp.roundToPx()) },
                        contentAlignment = Alignment.Center,
                    ) {
                        RaftText(
                            text = shortLabel,
                            style = xLabelStyle,
                            color = colors.foregroundMuted,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        if (spec.series.size > 1) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().testTag(MessageUiChartLegendTestTag),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                spec.series.forEachIndexed { index, one ->
                    val swatchColor = MessageUiChartSeriesColors[index % MessageUiChartSeriesColors.size]
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(10.dp)
                                .background(swatchColor, RoundedCornerShape(3.dp)),
                        )
                        RaftText(
                            text = one.key,
                            style = typography.caption,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (spec.totalRows > rows) {
            RaftText(
                text = stringResource(Res.string.message_ui_chart_truncated, rows, spec.totalRows),
                style = typography.caption,
                color = colors.foregroundMuted,
                modifier = Modifier.testTag(MessageUiChartTruncatedTestTag),
            )
        }
    }
}

private fun truncateChartLabel(text: String, maxChars: Int): String =
    if (text.length > maxChars) "${text.take(maxChars - 1)}…" else text

private fun formatChartValue(value: Double, format: MessageUiChartFormat): String {
    if (!value.isFinite()) return ""
    return when (format) {
        MessageUiChartFormat.Percent -> "${formatFixedDecimal(value, maxDecimals = 1)}%"
        MessageUiChartFormat.Compact -> formatCompactNumber(value)
        MessageUiChartFormat.Number -> formatFixedDecimal(value, maxDecimals = 2)
    }
}

private fun formatCompactNumber(value: Double): String {
    val absVal = abs(value)
    return when {
        absVal >= 1_000_000_000.0 -> "${formatFixedDecimal(value / 1_000_000_000.0, 1)}B"
        absVal >= 1_000_000.0 -> "${formatFixedDecimal(value / 1_000_000.0, 1)}M"
        absVal >= 1_000.0 -> "${formatFixedDecimal(value / 1_000.0, 1)}K"
        else -> formatFixedDecimal(value, 1)
    }
}

private fun formatFixedDecimal(value: Double, maxDecimals: Int): String {
    val clean = if (abs(value) < 1e-9) 0.0 else value
    val scale = if (maxDecimals == 1) 10L else 100L
    val scaled = (clean * scale).roundToLong()
    val sign = if (scaled < 0L) "-" else ""
    val absScaled = abs(scaled)
    val whole = absScaled / scale
    val frac = absScaled % scale
    if (frac == 0L) return "$sign$whole"
    return if (maxDecimals == 1) {
        "$sign$whole.$frac"
    } else {
        val twoDigits = frac.toString().padStart(2, '0').trimEnd('0')
        "$sign$whole.$twoDigits"
    }
}

private fun formatChartSeriesList(keys: List<String>, localeTag: String): String {
    if (keys.isEmpty()) return ""
    if (keys.size == 1) return keys[0]
    val lang = localeTag.lowercase()
    return when {
        lang.startsWith("zh") || lang.startsWith("ja") -> keys.joinToString("、")
        lang.startsWith("es") ->
            if (keys.size == 2) "${keys[0]} y ${keys[1]}" else "${keys.dropLast(1).joinToString(", ")} y ${keys.last()}"
        lang.startsWith("pt") ->
            if (keys.size == 2) "${keys[0]} e ${keys[1]}" else "${keys.dropLast(1).joinToString(", ")} e ${keys.last()}"
        lang.startsWith("ru") ->
            if (keys.size == 2) "${keys[0]} и ${keys[1]}" else "${keys.dropLast(1).joinToString(", ")} и ${keys.last()}"
        lang.startsWith("ko") -> keys.joinToString(", ")
        else ->
            if (keys.size == 2) "${keys[0]} and ${keys[1]}" else "${keys.dropLast(1).joinToString(", ")}, and ${keys.last()}"
    }
}
